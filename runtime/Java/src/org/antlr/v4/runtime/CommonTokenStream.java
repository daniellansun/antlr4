/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;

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

	/** Exact base-class gate eliminating per-call {@code getClass()} mirror loads. */
	private final boolean isBaseStream = getClass() == CommonTokenStream.class;

	/**
	 * When {@code true}, off-channel tokens (other than {@link Token#EOF}) are
	 * discarded during fetching instead of retained in {@link #tokens}.
	 * Defaults to {@code false} for full backward compatibility with
	 * {@link #getHiddenTokensToLeft}/{@link #getHiddenTokensToRight}.
	 */
	private boolean discardOffChannelTokens;

	/**
	 * Cached gate for {@link #fetchNextOnChannelFrontier}: {@code true} iff
	 * off-channel elision is enabled or {@link #tokenSource} is eligible for
	 * zero-object packed SoA emission, keeping the hot object-mode frontier
	 * loop free of {@code instanceof} and discard checks so HotSpot C2 inlines it.
	 */
	private boolean specialFrontierMode;

	/**
	 * Constructs a new {@link CommonTokenStream} using the specified token
	 * source and the default token channel ({@link Token#DEFAULT_CHANNEL}).
	 *
	 * @param tokenSource The token source.
	 */
    public CommonTokenStream(@NotNull TokenSource tokenSource) {
        super(tokenSource);
		refreshSpecialFrontierMode();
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

	private void refreshSpecialFrontierMode() {
		TokenSource src = tokenSource;
		this.specialFrontierMode = discardOffChannelTokens
			|| (src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible());
	}

	@Override
	public void setTokenSource(TokenSource tokenSource) {
		super.setTokenSource(tokenSource);
		refreshSpecialFrontierMode();
	}

	@Override
	protected void setup() {
		if (isBaseStream && tokens == fastTokens && fastTokens.size == 0 && !fetchedEOF && specialFrontierMode) {
			Token t = fetchNextOnChannelFrontier(fastTokens, 0);
			p = fastTokens.size - 1;
			cachedLTMinus1 = null;
			cachedLT1 = t;
			return;
		}
		super.setup();
	}

	/**
	 * Opt-in hidden/off-channel token elision ({@code flap} Law F2).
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
		refreshSpecialFrontierMode();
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

	@Override
	public void seek(int index) {
		if (isBaseStream && tokens == fastTokens && p >= 0 && index >= 0 && index < fastTokens.size) {
			if (index == p) {
				if (cachedLT1 == null) {
					cachedLT1 = fastTokens.getFast(p);
				}
				return;
			}
			if (fastTokens.channelAtFast(index) == channel || fastTokens.typeAtFast(index) == EOF) {
				p = index;
				cachedLT1 = fastTokens.getFast(index);
				cachedLTMinus1 = null;
				return;
			}
		}
		super.seek(index);
	}

	@Override
	public void consume() {
		if (isBaseStream && tokens == fastTokens) {
			Token current = cachedLT1;
			if (current != null) {
				if (current.getType() == EOF) {
					rejectConsumeEof();
				}
				consumeNonEOF(current);
				return;
			}
		}
		super.consume();
	}

	/**
	 * Shared non-EOF consumption fast path used by both {@link #consume()} and
	 * {@link Parser#consume(Token)} after verifying {@code current.getType() != EOF}.
	 */
	final void consumeNonEOF(@NotNull Token current) {
		if (isBaseStream && tokens == fastTokens && cachedLT1 == current) {
			final TokenList list = fastTokens;
			final int next = p + 1;
			final int sz = list.size;
			if (next < sz) {
				if (list.packedMode) {
					consumePackedNext(current, list, next, sz);
					return;
				}
				Token t = list.getObjectFast(next);
				if (t.getChannel() == channel || t.getType() == EOF) {
					p = next;
					cachedLTMinus1 = current;
					cachedLT1 = t;
					return;
				}
				consumeBufferedOffChannel(current, list, next + 1, sz);
				return;
			}
			if (next == sz && !fetchedEOF) {
				Token t = fetchNextOnChannelFrontier(list, sz);
				p = list.size - 1;
				cachedLTMinus1 = current;
				cachedLT1 = t;
				return;
			}
		}
		super.consume();
	}

	private void consumePackedNext(@NotNull Token current, @NotNull TokenList list, int next, int sz) {
		if (list.channelAtFast(next) == channel || list.typeAtFast(next) == EOF) {
			p = next;
			cachedLTMinus1 = current;
			cachedLT1 = list.getFast(next);
			return;
		}
		consumeBufferedOffChannel(current, list, next + 1, sz);
	}

	private static void rejectConsumeEof() {
		throw new IllegalStateException("cannot consume EOF");
	}

	/**
	 * Scans past already-buffered off-channel tokens starting at {@code j} with
	 * chunk-hoisted reads (or zero-materialization SoA reads in packed mode) and
	 * assigns {@link #p}/{@link #cachedLT1} directly on hit, falling into
	 * {@link #fetchNextOnChannelFrontier} if the buffered prefix ends before an
	 * on-channel/EOF token is found.
	 */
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
				while (j < sz) {
					if (list.channelAtFast(j) == ch || list.typeAtFast(j) == EOF) {
						p = j;
						cachedLTMinus1 = current;
						cachedLT1 = list.getFast(j);
						return;
					}
					j++;
				}
			}
		}
		if (!fetchedEOF) {
			Token t = fetchNextOnChannelFrontier(list, sz);
			p = list.size - 1;
			cachedLTMinus1 = current;
			cachedLT1 = t;
			return;
		}
		p = sz - 1;
		cachedLTMinus1 = current;
		cachedLT1 = list.getFast(p);
	}

	private int scanBufferedOnChannelIndex(@NotNull TokenList list, int j, int sz) {
		if (j >= sz) {
			return -1;
		}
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
					return j;
				}
				j++;
			}
			return -1;
		}
		while (j < sz) {
			if (list.channelAtFast(j) == ch || list.typeAtFast(j) == EOF) {
				return j;
			}
			j++;
		}
		return -1;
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
		// PERF: Keep LT(1) <= 35B (HotSpot MaxInlineSize) without chaining
		// through super.LT(1), and split the rare k==1 cache-miss path
		// (ltOneSlow) from k!=1 (ltCommonSlow) so constant LT(1) call sites
		// dead-code-eliminate ltCommonSlow and never inline 160B+ of slow IR.
		if (k == 1) {
			Token t = cachedLT1;
			if (t != null) {
				return t;
			}
			return ltOneSlow();
		}
		return ltCommonSlow(k);
	}

	private Token ltCommonSlow(int k) {
		if (isBaseStream) {
			if (k == -1 && cachedLTMinus1 != null) {
				return cachedLTMinus1;
			}
			if (k > 1 && p >= 0 && tokens == fastTokens && p < fastTokens.size) {
				return ltForwardFast(k);
			}
		}
        //System.out.println("enter LT("+k+")");
        lazyInit();
        if ( k == 0 ) return null;
        if ( k < 0 ) return LB(-k);
        int i = p;
        int n = 1; // we know tokens[p] is a good one
        // find k good tokens
        while ( n<k ) {
            // skip off-channel tokens, but make sure to not look past EOF
			if (sync(i + 1)) {
				i = nextTokenOnChannel(i + 1, channel);
			}
			else {
				break;
			}
            n++;
        }
//		if ( i>range ) range = i;
        return tokenAt(i);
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
					return fetchNextOnChannelFrontier(list, sz);
				}
			}
		}
		return nextOnChannelSlow(afterIndex);
	}

	@NotNull
	private Token nextOnChannelPacked(@NotNull TokenList list, int afterIndex, int next) {
		if (list.channelAtFast(next) == channel || list.typeAtFast(next) == EOF) {
			return list.getFast(next);
		}
		return nextOnChannelSlow(afterIndex);
	}

	/**
	 * Fast frontier fetch when the caller already verified {@code list.size > afterIndex}
	 * (the common case for {@link #consume} and {@link #nextOnChannel(int)} at
	 * the stream frontier), eliminating the per-token {@code idx > afterIndex} check.
	 */
	@NotNull
	private Token fetchNextOnChannelFrontier(@NotNull TokenList list, int sz) {
		if (specialFrontierMode) {
			return fetchNextOnChannelFrontierSpecial(list, sz);
		}
		final int ch = this.channel;
		final TokenSource src = tokenSource;
		while (true) {
			Token t = src.nextToken();
			int type;
			int tokCh;
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				ct.index = sz;
				type = ct.type;
				tokCh = ct.channel;
			}
			else {
				if (t instanceof WritableToken) {
					((WritableToken) t).setTokenIndex(sz);
				}
				type = t.getType();
				tokCh = t.getChannel();
			}
			list.appendFast(t);
			sz++;
			if (type == EOF) {
				fetchedEOF = true;
				return t;
			}
			if (tokCh == ch) {
				return t;
			}
		}
	}

	@NotNull
	private Token fetchNextOnChannelFrontierSpecial(@NotNull TokenList list, int sz) {
		final int ch = this.channel;
		final TokenSource src = tokenSource;
		final boolean discardOff = this.discardOffChannelTokens;
		if (src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible()) {
			return fetchNextOnChannelFrontierPacked((Lexer) src, list, ch, discardOff);
		}
		while (true) {
			Token t = src.nextToken();
			int type;
			int tokCh;
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				type = ct.type;
				tokCh = ct.channel;
				if (discardOff && type != EOF && tokCh != ch) {
					continue;
				}
				ct.index = sz;
			}
			else {
				type = t.getType();
				tokCh = t.getChannel();
				if (discardOff && type != EOF && tokCh != ch) {
					continue;
				}
				if (t instanceof WritableToken) {
					((WritableToken) t).setTokenIndex(sz);
				}
			}
			list.appendFast(t);
			sz++;
			if (type == EOF) {
				fetchedEOF = true;
				return t;
			}
			if (tokCh == ch) {
				return t;
			}
		}
	}

	@NotNull
	private Token fetchNextOnChannelFrontierPacked(@NotNull Lexer lex, @NotNull TokenList list, int ch, boolean discardOff) {
		Token t = CodePointLexerRunner.nextOnChannelFrontier(lex, list, ch, discardOff);
		if (t.getType() == EOF) {
			fetchedEOF = true;
		}
		return t;
	}

	/**
	 * Fast frontier fetch for base {@link CommonTokenStream#nextOnChannel(int)}
	 * when {@code afterIndex >= fastTokens.size} and EOF has not yet been
	 * reached.
	 */
	@NotNull
	private Token fetchNextOnChannel(int afterIndex, @NotNull TokenList list, int sz) {
		final int ch = this.channel;
		final TokenSource src = tokenSource;
		final boolean discardOff = this.discardOffChannelTokens;
		if (src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible()) {
			Lexer lex = (Lexer) src;
			while (list.size <= afterIndex) {
				int type = CodePointLexerRunner.appendPackedNextToken(lex, list, discardOff, ch);
				if (type == EOF) {
					fetchedEOF = true;
					return list.getFast(list.size - 1);
				}
			}
			return fetchNextOnChannelFrontierPacked(lex, list, ch, discardOff);
		}
		while (true) {
			Token t = src.nextToken();
			int type;
			int tokCh;
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				type = ct.type;
				tokCh = ct.channel;
				if (discardOff && type != EOF && tokCh != ch) {
					continue;
				}
				ct.index = sz;
			}
			else {
				type = t.getType();
				tokCh = t.getChannel();
				if (discardOff && type != EOF && tokCh != ch) {
					continue;
				}
				if (t instanceof WritableToken) {
					((WritableToken) t).setTokenIndex(sz);
				}
			}
			list.appendFast(t);
			int idx = sz++;
			if (type == EOF) {
				fetchedEOF = true;
				return t;
			}
			if (idx > afterIndex && tokCh == ch) {
				return t;
			}
		}
	}

	@NotNull
	private Token nextOnChannelSlow(int afterIndex) {
		if (afterIndex < -1) {
			throw new IllegalArgumentException("afterIndex must be >= -1: " + afterIndex);
		}
		if (afterIndex == Integer.MAX_VALUE) {
			while (!fetchedEOF && fetch(1000) > 0) {
			}
			int count = tokenCount();
			if (count == 0) {
				throw new IllegalStateException("empty token stream");
			}
			return tokenAt(count - 1);
		}
		final int next = afterIndex + 1;
		if (isBaseStream && tokens == fastTokens) {
			final TokenList list = fastTokens;
			final int sz = list.size;
			int found = scanBufferedOnChannelIndex(list, next, sz);
			if (found >= 0) {
				return list.getFast(found);
			}
			if (fetchedEOF) {
				if (sz == 0) {
					throw new IllegalStateException("empty token stream");
				}
				return list.getFast(sz - 1);
			}
			return sz > afterIndex
				? fetchNextOnChannelFrontier(list, sz)
				: fetchNextOnChannel(afterIndex, list, sz);
		}
		// Subclass or custom backing list: nextTokenOnChannel calls sync(...)
		// directly without invoking lazyInit(), preserving p / cachedLT1 / cachedLTMinus1.
		int idx = nextTokenOnChannel(next, channel);
		return tokenAt(idx);
	}

	/**
	 * Fast forward lookahead ({@code k > 1}) for base {@link CommonTokenStream}:
	 * walks already-buffered tokens in {@link #fastTokens} directly without
	 * {@code lazyInit}/{@code sync}/{@code nextTokenOnChannel} frames, and fuses
	 * unbuffered frontier fetches directly from {@link #tokenSource}.
	 */
	private Token ltForwardFast(int k) {
		final TokenList list = fastTokens;
		final int ch = this.channel;
		final boolean discardOff = this.discardOffChannelTokens;
		int sz = list.size;
		int i = p;
		int n = 1;
		while (n < k) {
			int found = scanBufferedOnChannelIndex(list, i + 1, sz);
			if (found >= 0) {
				if (list.typeAtFast(found) == EOF) {
					return list.getFast(found);
				}
				i = found;
				n++;
				if (n == k) {
					return list.getFast(found);
				}
				continue;
			}
			if (fetchedEOF) {
				return list.getFast(i);
			}
			final TokenSource src = tokenSource;
			if (src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible()) {
				Lexer lex = (Lexer) src;
				while (n < k) {
					int type = CodePointLexerRunner.appendPackedNextToken(lex, list, discardOff, ch);
					sz = list.size;
					int lastIdx = sz - 1;
					if (type == EOF) {
						fetchedEOF = true;
						return list.getFast(lastIdx);
					}
					if (discardOff || list.channelAtFast(lastIdx) == ch) {
						i = lastIdx;
						n++;
						if (n == k) {
							return list.getFast(lastIdx);
						}
					}
				}
				continue;
			}
			while (n < k) {
				Token t = src.nextToken();
				int type;
				int tokCh;
				if (t.getClass() == CommonToken.class) {
					CommonToken ct = (CommonToken) t;
					type = ct.type;
					tokCh = ct.channel;
					if (discardOff && type != EOF && tokCh != ch) {
						continue;
					}
					ct.index = sz;
				}
				else {
					type = t.getType();
					tokCh = t.getChannel();
					if (discardOff && type != EOF && tokCh != ch) {
						continue;
					}
					if (t instanceof WritableToken) {
						((WritableToken) t).setTokenIndex(sz);
					}
				}
				list.appendFast(t);
				sz++;
				if (type == EOF) {
					fetchedEOF = true;
					return t;
				}
				if (tokCh == ch) {
					i = sz - 1;
					n++;
					if (n == k) {
						return t;
					}
				}
			}
		}
		return list.getFast(i);
	}

	/** Count EOF just once. */
	public int getNumberOfOnChannelTokens() {
		int n = 0;
		fill();
		for (Token t : tokens) {
			if (t.getChannel() == channel) n++;
			if (t.getType() == Token.EOF) break;
		}
		return n;
	}
}
