/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * This class extends {@link BufferedTokenStream} with functionality to filter
 * token streams to tokens on a particular channel (tokens where
 * {@link Token#getChannel} returns a particular value).
 *
 * <p>
 * This token stream provides access to all tokens by index or when calling
 * methods like {@link #getText}. The channel filtering is only used for code
 * accessing tokens via the lookahead methods {@link #LA}, {@link #LT}, and
 * {@link #LB}.</p>
 *
 * <p>
 * By default, tokens are placed on the default channel
 * ({@link Token#DEFAULT_CHANNEL}), but may be reassigned by using the
 * {@code ->channel(HIDDEN)} lexer command, or by using an embedded action to
 * call {@link Lexer#setChannel}.
 * </p>
 *
 * <p>
 * Note: lexer rules which use the {@code ->skip} lexer command or call
 * {@link Lexer#skip} do not produce tokens at all, so input text matched by
 * such a rule will not be available as part of the token stream, regardless of
 * channel.</p>
 */
public class CommonTokenStream extends BufferedTokenStream {
	/**
	 * Specifies the channel to use for filtering tokens.
	 *
	 * <p>
	 * The default value is {@link Token#DEFAULT_CHANNEL}, which matches the
	 * default channel assigned to tokens created by the lexer.</p>
	 */
    protected int channel = Token.DEFAULT_CHANNEL;

	/**
	 * When {@code true}, off-channel tokens (other than {@link Token#EOF}) are
	 * discarded during fetching instead of retained in {@link #tokens}.
	 * Defaults to {@code false} for full backward compatibility with
	 * {@link #getHiddenTokensToLeft}/{@link #getHiddenTokensToRight}.
	 */
	boolean discardOffChannelTokens;

	/**
	 * Cached {@link Lexer} token source whose class did not override the
	 * standard token lifecycle ({@link Lexer#isDefaultPackedSubclass()}), or
	 * {@code null} when {@link #tokenSource} is not an eligible lexer. Avoids
	 * repeated {@code instanceof Lexer} checks and extra inline depth on every
	 * streaming frontier fetch.
	 */
	@Nullable
	Lexer fastPackedLexer;

	final boolean isBaseStream = cursorMode == TokenStreamCursor.MODE_ON_CHANNEL_BASE;

	/**
	 * Constructs a new {@link CommonTokenStream} using the specified token
	 * source and the default token channel ({@link Token#DEFAULT_CHANNEL}).
	 *
	 * @param tokenSource The token source.
	 */
    public CommonTokenStream(@NotNull TokenSource tokenSource) {
        super(tokenSource);
		refreshFastPackedLexer();
    }

	/**
	 * Constructs a new {@link CommonTokenStream} using the specified token
	 * source and filtering tokens to the specified channel. Only tokens whose
	 * {@link Token#getChannel} matches {@code channel} or have the
	 * {@link Token#getType} equal to {@link Token#EOF} will be returned by the
	 * token stream lookahead methods.
	 *
	 * @param tokenSource The token source.
	 * @param channel The channel to use for filtering tokens.
	 */
    public CommonTokenStream(@NotNull TokenSource tokenSource, int channel) {
        this(tokenSource);
        this.channel = channel;
    }

	private void refreshFastPackedLexer() {
		TokenSource src = tokenSource;
		fastPackedLexer = (src instanceof Lexer && ((Lexer) src).isDefaultPackedSubclass())
			? (Lexer) src
			: null;
	}

	/**
	 * Replaces the token source and refreshes the packed-lexer fast path.
	 * @param tokenSource source that supplies later tokens
	 */
	@Override
	public void setTokenSource(TokenSource tokenSource) {
		super.setTokenSource(tokenSource);
		refreshFastPackedLexer();
	}

	/**
	 * Positions the cursor on the first on-channel token.
	 * An empty base stream uses the cursor fast path.
	 */
	@Override
	protected void setup() {
		if (isBaseStream
				&& tokens == fastTokens
				&& fastTokens.size == 0
				&& !fetchedEOF) {
			CommonTokenStreamCursor.setupOnChannelBase(this);
			return;
		}
		super.setup();
	}

	/**
	 * Opt-in hidden/off-channel token elision.
	 *
	 * <p>When enabled prior to token fetching, tokens whose channel differs from
	 * {@link #channel} (excluding {@link Token#EOF}) are dropped instead of
	 * buffered in {@link #tokens}, reducing allocation and memory footprint for
	 * compilers/validators that do not inspect hidden-channel tokens.</p>
	 *
	 * @param discard {@code true} to discard off-channel tokens during fetching
	 * @since 4.13.2.21
	 */
	public void setDiscardOffChannelTokens(boolean discard) {
		this.discardOffChannelTokens = discard;
	}

	/**
	 * Returns whether opt-in off-channel token elision is enabled.
	 *
	 * @return {@code true} if off-channel tokens are discarded during fetching
	 * @since 4.13.2.21
	 */
	public boolean isDiscardOffChannelTokens() {
		return discardOffChannelTokens;
	}

	@Override
	boolean isDiscardOffChannelActive() {
		return discardOffChannelTokens;
	}

	@Override
	int offChannelKeepChannel() {
		return channel;
	}

	/**
	 * Moves the stream cursor to the on-channel (or {@code EOF}) token at or after {@code index} without
	 * materializing packed tokens; clears caches on move, or keeps {@link #cachedLT1} untouched when unchanged.
	 * @param index absolute token index to seek to
	 * @throws IllegalArgumentException when {@code index} is negative
	 */
	@Override
	public void seek(int index) {
		if (index < 0) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		if (isBaseStream && tokens == fastTokens) {
			CommonTokenStreamCursor.seekOnChannelBase(this, index);
			return;
		}
		super.seek(index);
	}

	/**
	 * Advances to the next on-channel token.
	 * @throws IllegalStateException when the current token is EOF
	 */
	@Override
	public void consume() {
		if (isBaseStream && tokens == fastTokens) {
			Token current = cachedLT1;
			if (current != null) {
				if (current.getType() == EOF) {
					throw TokenStreamCursor.newConsumeEofException();
				}
				CommonTokenStreamCursor.advanceNonEOF(this, current);
				return;
			}
			consumeUncached();
			return;
		}
		super.consume();
	}

	private void consumeUncached() {
		final TokenList list = fastTokens;
		if (p == -1) {
			CommonTokenStreamCursor.setupOnChannelBase(this);
		}
		if (p >= 0 && p < list.size && (list.channelAtFast(p) == channel || list.typeAtFast(p) == EOF)) {
			if (list.typeAtFast(p) == EOF) {
				throw TokenStreamCursor.newConsumeEofException();
			}
			CommonTokenStreamCursor.advanceNonEOF(this, list.getFast(p));
			return;
		}
		super.consume();
	}

	/**
	 * Shared non-EOF consumption fast path used by {@link Parser#consume(Token)}
	 * after verifying {@code current.getType() != EOF}. Kept strictly
	 * {@code <= 35 B} ({@code MaxInlineSize}) while delegating cursor
	 * advancement to {@link CommonTokenStreamCursor#advanceNonEOF}
	 * ({@code > 325 B}) so {@link Parser#consume(Token)} and match wrappers
	 * stay well below HotSpot C2's {@code InlineSmallCode} ceiling.
	 */
	final void consumeNonEOF(@NotNull Token current) {
		if (cachedLT1 == current && isBaseStream) {
			CommonTokenStreamCursor.advanceNonEOF(this, current);
			return;
		}
		consumeNonEOFSlow(current);
	}

	private void consumeNonEOFSlow(@NotNull Token current) {
		if (isBaseStream && tokens == fastTokens && cachedLT1 == null
				&& p >= 0 && p < fastTokens.size
				&& fastTokens.getExistingObject(p) == current
				&& current.getChannel() == channel
				&& current.getType() != EOF) {
			CommonTokenStreamCursor.advanceNonEOF(this, current);
			return;
		}
		super.consume();
	}

	@NotNull
	Token fetchNextOnChannelFrontier(@NotNull TokenList list) {
		Lexer lex = fastPackedLexer;
		if (lex != null && lex.isDirectPackedRuntimeReady()) {
			Token t = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, channel, discardOffChannelTokens);
			if (t.getType() == EOF) {
				fetchedEOF = true;
			}
			return t;
		}
		return CommonTokenStreamCursor.pullNextOnChannelFrontierObject(this, list);
	}

	/** Invokes {@link BufferedTokenStream#consume()} for {@link CommonTokenStreamCursor#advanceNonEOF}. */
	void consumeSuper() {
		super.consume();
	}

	/**
	 * Returns the next on-channel token index at or after {@code i}.
	 * @param i index to adjust
	 * @return the on-channel index
	 */
	@Override
	protected int adjustSeekIndex(int i) {
		return nextTokenOnChannel(i, channel);
	}

	/**
	 * Returns the {@code k}-th on-channel token before the cursor.
	 * @param k how many on-channel tokens to look back; {@code 0} returns {@code null}
	 * @return that token, or {@code null} when fewer than {@code k} tokens precede the cursor
	 */
    @Override
    protected Token LB(int k) {
        if ( k==0 || (p-k)<0 ) return null;

        int i = p;
        int n = 1;
        // find k good tokens looking backwards
        while ( n<=k && i>0 ) {
            // skip off-channel tokens
            i = previousTokenOnChannel(i - 1, channel);
            n++;
        }
        if ( i<0 ) return null;
        return tokenAt(i);
    }

	/**
	 * Returns the on-channel token at lookahead {@code k}.
	 * {@code 1} returns {@link #cachedLT1} when it is set.
	 * @param k lookahead offset
	 * @return the token
	 */
    @Override
    public Token LT(int k) {
		// PERF: Keep LT(1) <= 35B (MaxInlineSize); split k==1 miss (ltOneSlow) and k!=1 (ltCommonSlow).
		if (k == 1) {
			Token t = cachedLT1;
			if (t != null) {
				return t;
			}
			return ltOneSlow();
		}
		return ltCommonSlow(k);
	}

	/**
	 * Cold cache-miss refill for {@link #LT(int)} when {@code k == 1}.
	 * Intentionally sized above HotSpot C2's {@code 35 B MaxInlineSize} so
	 * {@link #LT(int)} callers ({@link Parser#_match}, {@link Parser#enterRule})
	 * never force-inline the cold refill chain.
	 */
	@Override
	Token ltOneSlow() {
		int idx = p;
		TokenList list = fastTokens;
		if (tokens == list) {
			if (idx >= 0 && idx < list.size) {
				Token t = list.getFast(idx);
				cachedLT1 = t;
				return t;
			}
		}
		else if (idx >= 0 && idx < tokens.size()) {
			Token t = tokens.get(idx);
			cachedLT1 = t;
			return t;
		}
		return CommonTokenStreamCursor.ltOneCommonCold(this);
	}

	private Token ltCommonSlow(int k) {
		if (isBaseStream && k == -1) {
			Token prev = cachedLTMinus1;
			if (prev != null) {
				return prev;
			}
		}
		return CommonTokenStreamCursor.ltCommonSlow(this, k);
	}

	/**
	 * Returns the first token at raw buffer index {@code > afterIndex} on
	 * {@link #channel} (or {@link Token#EOF}) without mutating the stream
	 * cursor ({@link #p}), {@link #cachedLT1}, or {@link #cachedLTMinus1}.
	 *
	 * <p>Passing {@code afterIndex == -1} returns the first on-channel (or EOF)
	 * token. Passing an index at or past EOF (including
	 * {@link Integer#MAX_VALUE}) returns the EOF token.</p>
	 *
	 * @param afterIndex raw token buffer index ({@code >= -1})
	 * @return the next on-channel or EOF token after {@code afterIndex}
	 * @throws IllegalArgumentException if {@code afterIndex < -1}
	 * @since 4.13.2.20
	 */
	@NotNull
	public Token nextOnChannel(int afterIndex) {
		if (isBaseStream && tokens == fastTokens) {
			final TokenList list = fastTokens;
			final int next = afterIndex + 1;
			if (next >= 0) {
				final int sz = list.size;
				if (next < sz) {
					if (list.packedMode) {
						return nextOnChannelPacked(list, afterIndex, next);
					}
					Token t = list.getObjectFast(next);
					if (t.getChannel() == channel || t.getType() == EOF) {
						return t;
					}
				}
				else if (next == sz && !fetchedEOF) {
					return fetchNextOnChannelFrontier(list);
				}
			}
		}
		return CommonTokenStreamCursor.nextOnChannelSlow(this, afterIndex);
	}

	@NotNull
	private Token nextOnChannelPacked(@NotNull TokenList list, int afterIndex, int next) {
		if (list.channelAtFast(next) == channel || list.typeAtFast(next) == EOF) {
			return list.getFast(next);
		}
		return CommonTokenStreamCursor.nextOnChannelSlow(this, afterIndex);
	}

	/**
	 * Non-allocating lookahead variant of {@link #nextOnChannel(int)} returning
	 * {@code (((long) nextIdx) << 32) | (type & 0xFFFFFFFFL)} ({@code >= 0L})
	 * without materializing packed {@link CommonToken} instances or mutating
	 * {@link #p}, {@link #cachedLT1}, or {@link #cachedLTMinus1}.
	 *
	 * <p>Returns {@code -1L} when fallback to standard {@link TokenStream}
	 * navigation is required (custom subclasses, replaced backing list,
	 * {@code afterIndex < -1}, {@code afterIndex == Integer.MAX_VALUE},
	 * non-{@link CommonToken} or index-mismatched materialized tokens, or
	 * {@code nextIdx <= afterIndex} at EOF). Callers must check
	 * {@code packed < 0L} before unpacking.</p>
	 *
	 * @param afterIndex raw token buffer index ({@code >= -1})
	 * @return packed {@code (nextIdx, type)} ({@code >= 0L}), or {@code -1L} for fallback
	 * @since 4.13.2.24
	 */
	public long nextOnChannelIndexAndType(int afterIndex) {
		if (!isBaseStream || tokens != fastTokens || afterIndex < -1 || afterIndex == Integer.MAX_VALUE) {
			return -1L;
		}
		final TokenList list = fastTokens;
		final int next = afterIndex + 1;
		final int sz = list.size;
		if (next < sz) {
			if (list.packedMode) {
				return nextOnChannelPackedIndexAndType(list, afterIndex, next, sz);
			}
			Token t = list.getObjectFast(next);
			if (t != null && t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				if (ct.channel == channel || ct.type == EOF) {
					return ct.index == next ? ((((long) next) << 32) | (ct.type & 0xFFFFFFFFL)) : -1L;
				}
			}
		}
		else if (!list.packedMode && next == sz && !fetchedEOF) {
			return nextOnChannelFrontierObject(list, afterIndex);
		}
		return CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(this, list, afterIndex, next, sz);
	}

	private long nextOnChannelPackedIndexAndType(@NotNull TokenList list, int afterIndex, int next, int sz) {
		if (list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
			int page = next >>> TokenList.PACKED_SHIFT;
			if (list.packedMetaB[page] == null) {
				long[] pa = list.packedMetaA[page];
				int pageBase = page << TokenList.PACKED_SHIFT;
				int endOff = Math.min(TokenList.PACKED_SIZE, sz - pageBase);
				int ch = channel;
				for (int off = next & TokenList.PACKED_MASK; off < endOff; off++) {
					long mA = pa[off];
					int type = ((int) ((mA >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
					if (((int) ((mA >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == ch || type == EOF) {
						return (((long) (pageBase + off)) << 32) | (type & 0xFFFFFFFFL);
					}
				}
			}
		}
		return CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(this, list, afterIndex, next, sz);
	}

	private long nextOnChannelFrontierObject(@NotNull TokenList list, int afterIndex) {
		Lexer lex = fastPackedLexer;
		if (lex != null && lex.isDirectPackedRuntimeReady()) {
			Token t = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, channel, discardOffChannelTokens);
			int lastIdx = list.size - 1;
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				int type = ct.type;
				if (type == EOF) {
					fetchedEOF = true;
				}
				return lastIdx > afterIndex && ct.index == lastIdx
					? ((((long) lastIdx) << 32) | (type & 0xFFFFFFFFL))
					: -1L;
			}
			if (t.getType() == EOF) {
				fetchedEOF = true;
			}
			return -1L;
		}
		return CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(this, list, afterIndex, afterIndex + 1, list.size);
	}

	/**
	 * Count EOF just once.
	 * Fills the buffer, then counts tokens on {@link #channel} up to and including the first EOF.
	 * @return the number of on-channel tokens
	 */
	public int getNumberOfOnChannelTokens() {
		int n = 0;
		fill();
		if (tokens == fastTokens) {
			final TokenList list = fastTokens;
			final int ch = this.channel;
			for (int i = 0, sz = list.size; i < sz; i++) {
				if (list.channelAtFast(i) == ch) {
					n++;
				}
				if (list.typeAtFast(i) == Token.EOF) {
					break;
				}
			}
			return n;
		}
		for (Token t : tokens) {
			if (t.getChannel() == channel) n++;
			if (t.getType() == Token.EOF) break;
		}
		return n;
	}
}
