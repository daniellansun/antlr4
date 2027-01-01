/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.util.Arrays;
import java.util.Objects;

/**
 * Opt-in bounded-memory {@link TokenStream} backed by a dynamic power-of-2 ring
 * of 256-slot {@link Token} pages with watermark-driven O(1) page eviction.
 *
 * <p>Unlike {@link CommonTokenStream}, which retains every token from index
 * {@code 0} through {@code EOF}, {@code SlidingWindowTokenStream} retains only
 * the pages needed to cover the current cursor and any active {@link #mark()}
 * regions. Whenever the watermark {@code min(currentIndex, minActiveMark)}
 * reaches the end of the oldest page, that page is dropped in O(1) without
 * shifting surviving tokens, and the page directory shrinks once live pages
 * fall below one quarter of its capacity.</p>
 *
 * <p><strong>Usage Contract:</strong></p>
 * <ul>
 *   <li>True {@code O(W)} total heap on very large ({@code 100 MiB+}) inputs
 *       requires {@link Parser#setBuildParseTree(boolean) setBuildParseTree(false)}
 *       and an {@link UnbufferedCharStream} (plus
 *       {@code new CommonTokenFactory(true)} if token text is read after
 *       matching). Full-input {@link CodePointCharStream} streams still benefit
 *       from bounded token-stream memory and fast frontier scanning.</li>
 *   <li>Incompatible with {@link Parser#parseTwoStage(java.util.function.Supplier)},
 *       which rewinds to the document start without holding a stream mark.</li>
 *   <li>{@link #size()}, {@link #get(int)} on an evicted index
 *       ({@code i < getBaseIndex()}), and {@link #seek(int)} before
 *       {@link #getBaseIndex()} throw {@link UnsupportedOperationException}.</li>
 * </ul>
 *
 * <p>Channel filtering defaults to {@link Token#DEFAULT_CHANNEL} with
 * {@code discardOffChannelTokens = true}.</p>
 *
 * @since 4.13.2.25
 */
public class SlidingWindowTokenStream implements TokenStream {
	static final int PAGE_SHIFT = 8;
	static final int PAGE_SIZE = 1 << PAGE_SHIFT;
	static final int PAGE_MASK = PAGE_SIZE - 1;
	static final int INITIAL_RING_CAPACITY = 4;
	static final int MAX_RING_CAPACITY = 1 << 22;
	private static final int INITIAL_MARK_CAPACITY = 16;
	static final int MAX_MARK_CAPACITY = Integer.MAX_VALUE - 8;

	@NotNull
	final TokenSource tokenSource;
	@Nullable
	final Lexer fastPackedLexer;
	final int channel;
	boolean discardOffChannelTokens;

	Token[][] ring = new Token[INITIAL_RING_CAPACITY][];
	int basePage;
	int headPage;
	int size;
	int currentIndex = -1;
	int maxBufferedTokens;
	@Nullable
	private Token cachedLT1;
	@Nullable
	private Token lastToken;
	@Nullable
	Token lastTokenAtBase;
	private boolean fetchedEOF;

	int[] markStack = new int[INITIAL_MARK_CAPACITY];
	Token[] markLastToken = new Token[INITIAL_MARK_CAPACITY];
	int markDepth;

	/**
	 * Constructs a sliding-window token stream over {@code tokenSource}
	 * filtering to {@link Token#DEFAULT_CHANNEL} and discarding off-channel
	 * tokens.
	 *
	 * @param tokenSource the underlying token source
	 * @throws NullPointerException if {@code tokenSource} is {@code null}
	 * @since 4.13.2.25
	 */
	public SlidingWindowTokenStream(@NotNull TokenSource tokenSource) {
		this(tokenSource, Token.DEFAULT_CHANNEL, true);
	}

	/**
	 * Constructs a sliding-window token stream over {@code tokenSource}
	 * filtering to {@code channel} and discarding off-channel tokens.
	 *
	 * @param tokenSource the underlying token source
	 * @param channel the token channel exposed via lookahead
	 * @throws NullPointerException if {@code tokenSource} is {@code null}
	 * @since 4.13.2.25
	 */
	public SlidingWindowTokenStream(@NotNull TokenSource tokenSource, int channel) {
		this(tokenSource, channel, true);
	}

	/**
	 * Constructs a sliding-window token stream with explicit channel and
	 * off-channel retention policy.
	 *
	 * @param tokenSource the underlying token source
	 * @param channel the token channel exposed via lookahead
	 * @param discardOffChannelTokens {@code true} to drop non-{@code channel}
	 *        tokens (other than {@link Token#EOF}) instead of retaining them
	 * @throws NullPointerException if {@code tokenSource} is {@code null}
	 * @since 4.13.2.25
	 */
	public SlidingWindowTokenStream(@NotNull TokenSource tokenSource, int channel, boolean discardOffChannelTokens) {
		this.tokenSource = Objects.requireNonNull(tokenSource, "tokenSource");
		this.channel = channel;
		this.discardOffChannelTokens = discardOffChannelTokens;
		this.fastPackedLexer = (tokenSource instanceof Lexer && ((Lexer) tokenSource).isDefaultPackedSubclass())
			? (Lexer) tokenSource
			: null;
	}

	/**
	 * Returns the channel exposed by lookahead operations.
	 *
	 * @return the active channel number
	 * @since 4.13.2.25
	 */
	public int getChannel() {
		return channel;
	}

	/**
	 * Returns whether off-channel tokens (other than {@link Token#EOF}) are
	 * discarded during fetching.
	 *
	 * @return {@code true} if off-channel tokens are discarded
	 * @since 4.13.2.25
	 */
	public boolean isDiscardOffChannelTokens() {
		return discardOffChannelTokens;
	}

	/**
	 * Configures whether off-channel tokens (other than {@link Token#EOF}) are
	 * discarded during fetching. Must be called before any token is fetched.
	 *
	 * @param discard {@code true} to discard off-channel tokens
	 * @throws IllegalStateException if tokens have already been fetched
	 * @since 4.13.2.25
	 */
	public void setDiscardOffChannelTokens(boolean discard) {
		if (size != 0) {
			throw new IllegalStateException("Cannot change discardOffChannelTokens after tokens have been fetched");
		}
		this.discardOffChannelTokens = discard;
	}

	/**
	 * Returns the lowest absolute token index currently retained in the window.
	 *
	 * @return the first non-evicted token index ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getBaseIndex() {
		return basePage << PAGE_SHIFT;
	}

	/**
	 * Returns the number of tokens currently retained in the active window.
	 *
	 * @return count of buffered tokens ({@code size - getBaseIndex()})
	 * @since 4.13.2.25
	 */
	public int getBufferedTokenCount() {
		return size - (basePage << PAGE_SHIFT);
	}

	/**
	 * Returns the maximum number of live buffered tokens permitted before
	 * failing fast with {@link ParseCancellationException}, or {@code 0} when
	 * unbounded.
	 *
	 * @return maximum buffered token cap ({@code >= 0}), or {@code 0} for unbounded
	 * @since 4.13.2.25
	 */
	public int getMaxBufferedTokens() {
		return maxBufferedTokens;
	}

	/**
	 * Configures an explicit backpressure cap on live buffered tokens retained
	 * in the sliding window. When set to a positive value, any fetch that would
	 * cause {@link #getBufferedTokenCount()} to exceed {@code maxBufferedTokens}
	 * throws {@link ParseCancellationException} strictly before allocating a
	 * new token page. Setting {@code 0} disables the cap (unbounded).
	 *
	 * @param maxBufferedTokens maximum live buffered tokens ({@code >= 0};
	 *        {@code 0} disables backpressure limiting)
	 * @throws IllegalArgumentException if {@code maxBufferedTokens < 0}
	 * @since 4.13.2.25
	 */
	public void setMaxBufferedTokens(int maxBufferedTokens) {
		if (maxBufferedTokens < 0) {
			throw new IllegalArgumentException("maxBufferedTokens must be >= 0: " + maxBufferedTokens);
		}
		this.maxBufferedTokens = maxBufferedTokens;
	}

	int ringCapacity() {
		return ring.length;
	}

	@Override
	/**
	 * Returns the token source passed to the constructor.
	 * @return the token source
	 * @since 4.13.2.25
	 */
	public TokenSource getTokenSource() {
		return tokenSource;
	}

	@NotNull
	@Override
	/**
	 * Returns the token source name, or {@link IntStream#UNKNOWN_SOURCE_NAME} when that name is missing.
	 * @return the source name
	 * @since 4.13.2.25
	 */
	public String getSourceName() {
		String name = tokenSource.getSourceName();
		return (name == null || name.isEmpty()) ? UNKNOWN_SOURCE_NAME : name;
	}

	@Override
	/**
	 * Returns the current absolute token index, or 0 before the first token is fetched.
	 * @return the cursor index
	 * @since 4.13.2.25
	 */
	public int index() {
		return currentIndex < 0 ? 0 : currentIndex;
	}

	@Override
	/**
	 * This stream does not know the total number of tokens.
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 * @since 4.13.2.25
	 */
	public int size() {
		throw new UnsupportedOperationException("SlidingWindowTokenStream cannot know its total size");
	}

	@Override
	/**
	 * Returns the type of {@link #LT(int)}.
	 * @param i lookahead offset
	 * @return the token type
	 * @since 4.13.2.25
	 */
	public int LA(int i) {
		return LT(i).getType();
	}

	@Override
	/**
	 * Returns the token at lookahead {@code k}. {@code 1} uses the cached token when it is set.
	 * @param k lookahead offset
	 * @return the token
	 * @since 4.13.2.25
	 */
	public Token LT(int k) {
		if (k == 1) {
			Token t = cachedLT1;
			if (t != null) {
				return t;
			}
			return ltOneSlow();
		}
		return ltSlow(k);
	}

	private Token ltOneSlow() {
		if (currentIndex < 0) {
			lazyInit();
			return cachedLT1;
		}
		SlidingWindowTokenSupport.fetchNext(this);
		Token t = tokenAt(currentIndex);
		cachedLT1 = t;
		return t;
	}

	private Token ltSlow(int k) {
		if (currentIndex < 0) {
			lazyInit();
		}
		if (k == 0) {
			return null;
		}
		if (k == -1) {
			return lastToken;
		}
		if (k < 0) {
			return SlidingWindowTokenSupport.lookbehind(this, -(long) k);
		}
		if (discardOffChannelTokens) {
			long target = (long) currentIndex + (long) k - 1L;
			if (target >= size && !fetchedEOF) {
				syncTo(target);
			}
			return tokenAt(target >= size ? size - 1 : (int) target);
		}
		int idx = currentIndex;
		if (tokenAt(idx).getType() == Token.EOF) {
			return tokenAt(idx);
		}
		for (int n = 1; n < k; n++) {
			idx = nextTokenOnChannel(idx + 1);
			if (tokenAt(idx).getType() == Token.EOF) {
				break;
			}
		}
		return tokenAt(idx);
	}

	@Override
	/**
	 * Advances to the next exposed token and drops pages that are no longer marked.
	 * @throws IllegalStateException when the current token is EOF
	 * @since 4.13.2.25
	 */
	public void consume() {
		Token current = cachedLT1;
		if (current == null) {
			current = ltOneSlow();
		}
		if (current.getType() == Token.EOF) {
			throw new IllegalStateException("cannot consume EOF");
		}
		lastToken = current;
		if (discardOffChannelTokens) {
			int next = currentIndex + 1;
			currentIndex = next;
			cachedLT1 = next < size ? tokenAt(next) : null;
		}
		else {
			int next = nextTokenOnChannel(currentIndex + 1);
			currentIndex = next;
			cachedLT1 = tokenAt(next);
		}
		evictIfReady();
	}

	@Override
	/**
	 * Marks the current index so earlier pages are kept until {@link #release(int)}.
	 * @return a negative marker equal to the new mark depth
	 * @since 4.13.2.25
	 */
	public int mark() {
		if (currentIndex < 0) {
			lazyInit();
		}
		int depth = markDepth;
		if (depth == markStack.length) {
			int newCap = SlidingWindowTokenSupport.doubledCapacity(depth, MAX_MARK_CAPACITY);
			markStack = Arrays.copyOf(markStack, newCap);
			markLastToken = Arrays.copyOf(markLastToken, newCap);
		}
		markStack[depth] = currentIndex;
		markLastToken[depth] = lastToken;
		markDepth = depth + 1;
		return -markDepth;
	}

	@Override
	/**
	 * Releases the most recent mark.
	 * @param marker marker returned by {@link #mark()}
	 * @throws IllegalStateException when {@code marker} is not the most recent mark
	 * @since 4.13.2.25
	 */
	public void release(int marker) {
		int depth = markDepth;
		if (depth == 0 || marker != -depth) {
			throw new IllegalStateException("release() called with an invalid marker.");
		}
		int nextDepth = depth - 1;
		markDepth = nextDepth;
		markLastToken[nextDepth] = null;
		evictIfReady();
	}

	@Override
	/**
	 * Moves the cursor to {@code index}, fetching forward when needed.
	 * An index past the end is clamped to the last buffered token.
	 * @param index absolute token index
	 * @throws IllegalArgumentException when {@code index} is negative
	 * @throws UnsupportedOperationException when {@code index} has been evicted
	 * @since 4.13.2.25
	 */
	public void seek(int index) {
		if (index < 0) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		if (currentIndex < 0) {
			lazyInit();
		}
		int base = basePage << PAGE_SHIFT;
		if (index < base) {
			throw new UnsupportedOperationException(
				"cannot seek to evicted token index " + index + " (baseIndex=" + base + ")");
		}
		int target = index;
		if (target >= size && !fetchedEOF) {
			syncTo(target);
		}
		if (target >= size) {
			target = size - 1;
		}
		if (!discardOffChannelTokens) {
			target = nextTokenOnChannel(target);
		}
		if (target == currentIndex) {
			if (cachedLT1 == null) {
				cachedLT1 = tokenAt(target);
			}
			return;
		}
		currentIndex = target;
		cachedLT1 = tokenAt(target);
		lastToken = SlidingWindowTokenSupport.recoverLastToken(this, target);
		evictIfReady();
	}

	@NotNull
	@Override
	/**
	 * Returns the retained token at absolute index {@code i}.
	 * @param i absolute token index
	 * @return the token
	 * @throws IllegalArgumentException when {@code i} is negative
	 * @throws UnsupportedOperationException when {@code i} has been evicted
	 * @throws IndexOutOfBoundsException when {@code i} is past the buffered window
	 * @since 4.13.2.25
	 */
	public Token get(int i) {
		if (i < 0) {
			throw new IllegalArgumentException("token index must be >= 0: " + i);
		}
		int base = basePage << PAGE_SHIFT;
		if (i < base) {
			throw new UnsupportedOperationException("token index " + i + " has been evicted (baseIndex=" + base + ")");
		}
		if (i >= size) {
			throw new IndexOutOfBoundsException("token index " + i + " outside buffered window " + base + ".." + (size - 1));
		}
		return tokenAt(i);
	}

	@NotNull
	@Override
	/**
	 * Returns an empty string. This stream does not retain the whole input.
	 * @return an empty string
	 * @since 4.13.2.25
	 */
	public String getText() {
		return "";
	}

	@NotNull
	@Override
	/**
	 * Returns the text of {@code ctx}'s source interval when those tokens are still retained.
	 * @param ctx context whose source interval is rendered
	 * @return the concatenated token text
	 * @since 4.13.2.25
	 */
	public String getText(@NotNull RuleContext ctx) {
		return getText(ctx.getSourceInterval());
	}

	@NotNull
	@Override
	/**
	 * Returns the text from {@code start} through {@code stop} when both are tokens.
	 * @param start first symbol
	 * @param stop last symbol
	 * @return the concatenated token text
	 * @throws UnsupportedOperationException when either symbol is not a {@link Token}
	 * @since 4.13.2.25
	 */
	public String getText(Object start, Object stop) {
		if (start instanceof Token && stop instanceof Token) {
			return getText(Interval.of(((Token) start).getTokenIndex(), ((Token) stop).getTokenIndex()));
		}
		throw new UnsupportedOperationException("The specified start and stop symbols are not supported.");
	}

	@NotNull
	@Override
	/**
	 * Returns the text of tokens in {@code interval} that are still retained.
	 * @param interval absolute token indexes
	 * @return the concatenated token text
	 * @throws NullPointerException when {@code interval} is {@code null}
	 * @since 4.13.2.25
	 */
	public String getText(@NotNull Interval interval) {
		return SlidingWindowTokenSupport.getTextInterval(this, Objects.requireNonNull(interval, "interval"));
	}

	private void lazyInit() {
		if (discardOffChannelTokens) {
			SlidingWindowTokenSupport.fetchNext(this);
			currentIndex = 0;
			cachedLT1 = tokenAt(0);
		}
		else {
			int first = nextTokenOnChannel(0);
			currentIndex = first;
			cachedLT1 = tokenAt(first);
			evictIfReady();
		}
	}

	private int nextTokenOnChannel(int startIndex) {
		int i = startIndex;
		while (true) {
			if (i >= size) {
				SlidingWindowTokenSupport.fetchNext(this);
			}
			Token t = tokenAt(i);
			if (t.getChannel() == channel || t.getType() == Token.EOF) {
				return i;
			}
			i++;
		}
	}

	private void syncTo(long targetIndex) {
		while (size <= targetIndex && !fetchedEOF) {
			SlidingWindowTokenSupport.fetchNext(this);
		}
	}

	/**
	 * Ensures room for one newly fetched token under {@link #maxBufferedTokens},
	 * evicting completed pages first and failing fast strictly before token
	 * consumption or page allocation ({@code <= 35 B} hot fast path).
	 */
	void reserveSlot() {
		int cap = maxBufferedTokens;
		if (cap > 0 && (size - (basePage << PAGE_SHIFT)) >= cap) {
			reserveSlotSlow(cap);
		}
	}

	private void reserveSlotSlow(int cap) {
		evictIfReady();
		if ((size - (basePage << PAGE_SHIFT)) >= cap) {
			throw new ParseCancellationException(
				"SlidingWindowTokenStream exceeded maxBufferedTokens=" + cap);
		}
	}

	void appendFetched(@NotNull Token t, boolean isEof) {
		int idx = size;
		int pageIdx = idx >>> PAGE_SHIFT;
		Token[][] dir = ring;
		if (pageIdx >= headPage) {
			if (headPage - basePage == dir.length) {
				dir = SlidingWindowTokenSupport.resizeRing(
					this, dir, SlidingWindowTokenSupport.doubledCapacity(dir.length, MAX_RING_CAPACITY));
			}
			dir[pageIdx & (dir.length - 1)] = new Token[PAGE_SIZE];
			headPage = pageIdx + 1;
		}
		dir[pageIdx & (dir.length - 1)][idx & PAGE_MASK] = t;
		size = idx + 1;
		if (isEof) {
			fetchedEOF = true;
		}
	}

	Token tokenAt(int absIndex) {
		Token[][] dir = ring;
		return dir[(absIndex >>> PAGE_SHIFT) & (dir.length - 1)][absIndex & PAGE_MASK];
	}

	private void evictIfReady() {
		if (basePage < headPage && ((long) (basePage + 1) << PAGE_SHIFT) <= currentIndex) {
			SlidingWindowTokenSupport.evictPagesSlow(this);
		}
	}
}
