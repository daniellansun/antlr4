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

	@Override
	public void setTokenSource(TokenSource tokenSource) {
		super.setTokenSource(tokenSource);
		refreshFastPackedLexer();
	}

	@Override
	protected void setup() {
		if (isBaseStream
				&& tokens == fastTokens
				&& fastTokens.size == 0
				&& !fetchedEOF) {
			TokenStreamCursor.setupOnChannelBase(this);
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
	 */
	@Override
	public void seek(int index) {
		if (index < 0) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		if (isBaseStream && tokens == fastTokens) {
			TokenStreamCursor.seekOnChannelBase(this, index);
			return;
		}
		super.seek(index);
	}

	@Override
	public void consume() {
		if (isBaseStream && tokens == fastTokens) {
			Token current = cachedLT1;
			if (current != null) {
				if (current.getType() == EOF) {
					throw TokenStreamCursor.newConsumeEofException();
				}
				advanceNonEOF(current);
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
			TokenStreamCursor.setupOnChannelBase(this);
		}
		if (p >= 0 && p < list.size && (list.channelAtFast(p) == channel || list.typeAtFast(p) == EOF)) {
			if (list.typeAtFast(p) == EOF) {
				throw TokenStreamCursor.newConsumeEofException();
			}
			advanceNonEOF(list.getFast(p));
			return;
		}
		super.consume();
	}

	/**
	 * Shared non-EOF consumption fast path used by both {@link #consume()} and
	 * {@link Parser#consume(Token)} after verifying {@code current.getType() != EOF}.
	 */
	final void consumeNonEOF(@NotNull Token current) {
		if (cachedLT1 == current && isBaseStream) {
			advanceNonEOF(current);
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
			advanceNonEOF(current);
			return;
		}
		super.consume();
	}

	private void advanceNonEOF(@NotNull Token current) {
		final TokenList list = fastTokens;
		final int next = p + 1;
		if (tokens == list && next == list.size && !fetchedEOF) {
			Token t = fetchNextOnChannelFrontier(list);
			p = list.size - 1;
			cachedLTMinus1 = current;
			cachedLT1 = t;
			return;
		}
		advanceNonEOFBuffered(current, list, next);
	}

	private void advanceNonEOFBuffered(@NotNull Token current, @NotNull TokenList list, int next) {
		final int sz = list.size;
		if (tokens == list && next < sz) {
			Token t = list.getExistingObject(next);
			if (t != null && (t.getChannel() == channel || t.getType() == EOF)) {
				p = next;
				cachedLTMinus1 = current;
				cachedLT1 = t;
				return;
			}
			consumeBufferedSlow(current, list, next, sz);
			return;
		}
		super.consume();
	}

	private void consumeBufferedSlow(@NotNull Token current, @NotNull TokenList list, int next, int sz) {
		if (list.packedMode && (list.channelAtFast(next) == channel || list.typeAtFast(next) == EOF)) {
			p = next;
			cachedLTMinus1 = current;
			cachedLT1 = list.getFast(next);
			return;
		}
		consumeBufferedOffChannel(current, list, next + 1, sz);
	}

	private void consumeBufferedOffChannel(@NotNull Token current, @NotNull TokenList list, int j, int sz) {
		if (j < sz) {
			final int ch = this.channel;
			if (!list.packedMode) {
				int chunkIdx = j >>> TokenList.CHUNK_SHIFT;
				Token[] chunk = list.chunkAt(chunkIdx);
				int off = j & TokenList.CHUNK_MASK;
				while (j < sz) {
					if (off == TokenList.CHUNK_SIZE) {
						chunk = list.chunkAt(++chunkIdx);
						off = 0;
					}
					Token t = chunk[off++];
					if (t.getChannel() == ch || t.getType() == EOF) {
						p = j;
						cachedLTMinus1 = current;
						cachedLT1 = t;
						return;
					}
					j++;
				}
			}
			else {
				int found = list.scanPackedOnChannel(j, sz, ch);
				if (found >= 0) {
					p = found;
					cachedLTMinus1 = current;
					cachedLT1 = list.getFast(found);
					return;
				}
			}
		}
		if (!fetchedEOF) {
			Token t = fetchNextOnChannelFrontier(list);
			p = list.size - 1;
			cachedLTMinus1 = current;
			cachedLT1 = t;
			return;
		}
		p = sz - 1;
		cachedLTMinus1 = current;
		cachedLT1 = list.getFast(p);
	}

	@NotNull
	Token fetchNextOnChannelFrontier(@NotNull TokenList list) {
		Lexer lex = fastPackedLexer;
		if (lex != null && lex == tokenSource && lex.isDirectPackedRuntimeReady()) {
			Token t = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, channel, discardOffChannelTokens);
			if (t.getType() == EOF) {
				fetchedEOF = true;
			}
			return t;
		}
		return TokenStreamCursor.pullNextOnChannelFrontierObject(this, list);
	}

	long fetchNextOnChannelFrontierIndexAndType(@NotNull TokenList list, int afterIndex) {
		Lexer lex = fastPackedLexer;
		if (list.packedMode && lex != null && lex == tokenSource && lex.isDirectPackedRuntimeReady()) {
			return fetchPackedFrontierIndexAndType(lex, list, afterIndex);
		}
		Token t = fetchNextOnChannelFrontier(list);
		int lastIdx = list.size - 1;
		if (lastIdx <= afterIndex) {
			return -1L;
		}
		long packed = TokenList.packMaterializedToken(t, lastIdx);
		return packed >= 0L ? packed : -1L;
	}

	private long fetchPackedFrontierIndexAndType(@NotNull Lexer lex, @NotNull TokenList list, int afterIndex) {
		while (true) {
			if (!lex.isDirectPackedTokenEligible()) {
				Token t = TokenStreamCursor.pullNextOnChannelFrontierObject(this, list);
				int lastIdx = list.size - 1;
				long packed = lastIdx > afterIndex ? TokenList.packMaterializedToken(t, lastIdx) : -2L;
				return packed >= 0L ? packed : -1L;
			}
			int type = CodePointTokenBatcher.appendPackedNextToken(lex, list, discardOffChannelTokens, channel);
			int lastIdx = list.size - 1;
			if (type == EOF) {
				fetchedEOF = true;
			}
			if (type == EOF || discardOffChannelTokens || list.channelAtFast(lastIdx) == channel) {
				if (lastIdx <= afterIndex) {
					return -1L;
				}
				return TokenStreamCursor.packSlotIfValid(list, lastIdx);
			}
		}
	}

	@Override
	protected int adjustSeekIndex(int i) {
		return nextTokenOnChannel(i, channel);
	}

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

	@Override
	Token ltOneSlow() {
		int idx = p;
		if (idx >= 0 && idx < tokenCount()) {
			return cachedLT1 = tokenAt(idx);
		}
		return TokenStreamCursor.ltOneCommonCold(this);
	}

	private Token ltCommonSlow(int k) {
		if (isBaseStream && k == -1) {
			Token prev = cachedLTMinus1;
			if (prev != null) {
				return prev;
			}
		}
		return TokenStreamCursor.ltCommonSlow(this, k);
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
		return TokenStreamCursor.nextOnChannelSlow(this, afterIndex);
	}

	@NotNull
	private Token nextOnChannelPacked(@NotNull TokenList list, int afterIndex, int next) {
		if (list.channelAtFast(next) == channel || list.typeAtFast(next) == EOF) {
			return list.getFast(next);
		}
		return TokenStreamCursor.nextOnChannelSlow(this, afterIndex);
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
			if (!list.packedMode) {
				long hit = nextOnChannelObjectSlot(list, next);
				if (hit >= 0L) {
					return hit;
				}
				if (hit == -2L) {
					return -1L;
				}
				return TokenStreamCursor.nextOnChannelIndexAndTypeSlow(this, list, afterIndex, next + 1);
			}
			long hit = list.scanPackedOnChannelIndexAndType(next, sz, channel);
			if (hit >= 0L) {
				return hit;
			}
			if (hit == -2L) {
				return -1L;
			}
			return TokenStreamCursor.nextOnChannelIndexAndTypeSlow(this, list, afterIndex, sz);
		}
		if (next == sz && !fetchedEOF) {
			return fetchNextOnChannelFrontierIndexAndType(list, afterIndex);
		}
		return TokenStreamCursor.nextOnChannelIndexAndTypeSlow(this, list, afterIndex, next);
	}

	/**
	 * Inspects a single object-mode slot {@code next}: returns packed
	 * {@code >= 0L} on an on-channel/EOF {@link CommonToken} match, {@code -2L}
	 * if fallback is required (null, custom token, or mismatched index), or
	 * {@code -1L} if the slot is off-channel and scanning should continue at
	 * {@code next + 1}.
	 */
	private long nextOnChannelObjectSlot(@NotNull TokenList list, int next) {
		Token t = list.getObjectFast(next);
		if (t == null) {
			return -2L;
		}
		if (t.getClass() == CommonToken.class) {
			CommonToken ct = (CommonToken) t;
			if (ct.channel == channel || ct.type == EOF) {
				return ct.index == next
					? ((((long) next) << 32) | (ct.type & 0xFFFFFFFFL))
					: -2L;
			}
			return -1L;
		}
		return (t.getChannel() == channel || t.getType() == EOF) ? -2L : -1L;
	}

	/** Count EOF just once. */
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
