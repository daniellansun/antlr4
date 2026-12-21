/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.List;

/**
 * Package-private cursor, fetching, channel-scanning, and non-allocating
 * lookahead engine shared by {@link BufferedTokenStream} and
 * {@link CommonTokenStream}.
 *
 * <p>Stream subclass compatibility policy ({@link #resolveMode(BufferedTokenStream)})
 * is selected once at construction and paired with {@code tokens == fastTokens}
 * identity checks so base streams keep {@code LA(k)} strictly non-allocating
 * while user subclasses that override {@link BufferedTokenStream#LT(int)},
 * {@link BufferedTokenStream#LB(int)}, or
 * {@link BufferedTokenStream#adjustSeekIndex(int)}—or mutate the protected
 * {@link BufferedTokenStream#tokens} reference—stay on object-based paths.</p>
 */
final class TokenStreamCursor {
	/** User subclass of {@link BufferedTokenStream} or {@link CommonTokenStream}. */
	static final byte MODE_LEGACY = 0;

	/** Exact base {@link BufferedTokenStream} instance. */
	static final byte MODE_BUFFERED_BASE = 1;

	/** Exact base {@link CommonTokenStream} instance. */
	static final byte MODE_ON_CHANNEL_BASE = 2;

	private TokenStreamCursor() {
	}

	/**
	 * Resolves the cursor compatibility policy once for a stream instance.
	 */
	static byte resolveMode(@NotNull BufferedTokenStream stream) {
		Class<?> cls = stream.getClass();
		if (cls == BufferedTokenStream.class) {
			return MODE_BUFFERED_BASE;
		}
		if (cls == CommonTokenStream.class) {
			return MODE_ON_CHANNEL_BASE;
		}
		return MODE_LEGACY;
	}

	static IllegalStateException newConsumeEofException() {
		return new IllegalStateException("cannot consume EOF");
	}

	@Nullable
	static Lexer directPackedLexer(@Nullable TokenSource src) {
		if (src instanceof Lexer) {
			Lexer lex = (Lexer) src;
			if (lex.isDirectPackedTokenEligible()) {
				return lex;
			}
		}
		return null;
	}

	static int fetchBatch(@NotNull BufferedTokenStream s, int n, boolean forLA) {
		if (s.fetchedEOF) {
			return 0;
		}
		if (s.tokens == s.fastTokens) {
			final TokenList list = s.fastTokens;
			final TokenSource src = s.tokenSource;
			final boolean discardOff = s.isDiscardOffChannelActive();
			final int keepCh = s.offChannelKeepChannel();
			Lexer lex = (forLA || n > 1 || list.packedMode) ? directPackedLexer(src) : null;
			if (lex != null) {
				return fetchPacked(s, n, lex, list, discardOff, keepCh);
			}
			int added = 0;
			while (added < n) {
				appendNextObjectToken(s, src, list, keepCh, discardOff);
				added++;
				if (s.fetchedEOF) {
					return added;
				}
			}
			return added;
		}
		final List<Token> tokens = s.tokens;
		final TokenSource src = s.tokenSource;
		for (int i = 0; i < n; i++) {
			Token t = src.nextToken();
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(tokens.size());
			}
			tokens.add(t);
			if (t.getType() == Token.EOF) {
				s.fetchedEOF = true;
				return i + 1;
			}
		}
		return n;
	}

	private static int fetchPacked(@NotNull BufferedTokenStream s,
								   int n,
								   @NotNull Lexer lex,
								   @NotNull TokenList list,
								   boolean discardOff,
								   int keepCh)
	{
		return CodePointTokenBatcher.appendPackedBatch(s, n, lex, list, discardOff, keepCh);
	}

	@NotNull
	static Token appendNextObjectToken(@NotNull BufferedTokenStream s,
									   @NotNull TokenSource src,
									   @NotNull TokenList list,
									   int keepCh,
									   boolean discardOff)
	{
		while (true) {
			Token t = src.nextToken();
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				int type = ct.type;
				if (discardOff && type != Token.EOF && ct.channel != keepCh) {
					continue;
				}
				ct.index = list.size;
				list.appendFast(ct);
				if (type == Token.EOF) {
					s.fetchedEOF = true;
				}
				return ct;
			}
			if (appendFetchedCustomToken(s, list, t, keepCh, discardOff)) {
				return t;
			}
		}
	}

	private static boolean appendFetchedCustomToken(@NotNull BufferedTokenStream s,
													@NotNull TokenList list,
													@NotNull Token t,
													int keepCh,
													boolean discardOff)
	{
		int type = t.getType();
		if (discardOff && type != Token.EOF && t.getChannel() != keepCh) {
			return false;
		}
		if (t instanceof WritableToken) {
			((WritableToken) t).setTokenIndex(list.size);
		}
		list.appendFast(t);
		if (type == Token.EOF) {
			s.fetchedEOF = true;
		}
		return true;
	}

	static void seekBufferedBase(@NotNull BufferedTokenStream s, int index) {
		final TokenList list = s.fastTokens;
		if (s.p == -1) {
			s.syncForLA(0);
			s.p = 0;
			s.cachedLTMinus1 = null;
			s.cachedLT1 = null;
		}
		int target = index;
		int sz = list.size;
		if (target >= sz) {
			s.syncForLA(target);
			sz = list.size;
			if (sz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= sz) {
				target = sz - 1;
			}
		}
		if (s.p == target) {
			return;
		}
		s.p = target;
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	static void seekLegacy(@NotNull BufferedTokenStream s, int index) {
		s.lazyInit();
		int target = index;
		final int sz = s.tokenCount();
		if (target >= sz) {
			s.sync(target);
			int newSz = s.tokenCount();
			if (newSz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= newSz) {
				target = newSz - 1;
			}
		}
		int adjusted = s.adjustSeekIndex(target);
		if (s.p == adjusted) {
			return;
		}
		s.p = adjusted;
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	@Nullable
	static Token prepareConsumeUncached(@NotNull BufferedTokenStream s) {
		boolean skipEofCheck;
		if (s.p >= 0) {
			int sz = s.tokenCount();
			skipEofCheck = s.fetchedEOF ? (s.p < sz - 1) : (s.p < sz);
		}
		else {
			skipEofCheck = false;
		}
		if (!skipEofCheck && s.LA(1) == Token.EOF) {
			throw newConsumeEofException();
		}
		if (s.p >= 0 && s.p < s.tokenCount()) {
			return s.tokenAt(s.p);
		}
		return null;
	}

	static void advanceAfterConsume(@NotNull BufferedTokenStream s, @Nullable Token current) {
		if (s.sync(s.p + 1)) {
			s.p = s.adjustSeekIndex(s.p + 1);
			if (s.p >= 0 && s.p < s.tokenCount()) {
				s.cachedLTMinus1 = current;
				s.cachedLT1 = s.tokenAt(s.p);
			}
			else {
				s.cachedLTMinus1 = null;
				s.cachedLT1 = null;
			}
		}
		else {
			s.cachedLTMinus1 = null;
			s.cachedLT1 = null;
		}
	}

	static int laOneCold(@NotNull BufferedTokenStream s) {
		if (s.cursorMode == MODE_LEGACY || s.tokens != s.fastTokens) {
			return s.LT(1).getType();
		}
		final TokenList list = s.fastTokens;
		final boolean onChannel = s.cursorMode == MODE_ON_CHANNEL_BASE;
		final int ch = onChannel ? ((CommonTokenStream) s).channel : -1;
		if (s.p == -1) {
			initPositionForLA(s, list, onChannel, ch);
		}
		int p = s.p;
		int sz = list.size;
		if (p < 0 || p >= sz) {
			s.syncForLA(p < 0 ? 0 : p);
			sz = list.size;
			if (p >= sz && sz > 0) {
				p = sz - 1;
				s.p = p;
			}
		}
		if (p >= 0 && p < sz) {
			return list.typeAtFast(p);
		}
		return list.get(p < 0 ? p : sz - 1).getType();
	}

	static int laSlow(@NotNull BufferedTokenStream s, int k) {
		final TokenList list = s.fastTokens;
		if (k == 1) {
			return s.laOneSlow();
		}
		if (s.cursorMode == MODE_LEGACY || s.tokens != list) {
			return s.LT(k).getType();
		}
		final boolean onChannel = s.cursorMode == MODE_ON_CHANNEL_BASE;
		final int ch = onChannel ? ((CommonTokenStream) s).channel : -1;
		if (s.p == -1) {
			initPositionForLA(s, list, onChannel, ch);
		}
		if (k == 0) {
			throw new NullPointerException();
		}
		if (k < 0) {
			if (k == -1 && s.cachedLTMinus1 != null) {
				return s.cachedLTMinus1.getType();
			}
			int idx = onChannel ? lbIndexForLA((CommonTokenStream) s, -k) : (s.p + k);
			if (idx < 0) {
				throw new NullPointerException();
			}
			return idx < list.size ? list.typeAtFast(idx) : list.get(idx).getType();
		}
		if (!onChannel) {
			long target = (long) s.p + (long) k - 1L;
			if (target >= Integer.MAX_VALUE) {
				while (!s.fetchedEOF) {
					fetchBatch(s, BufferedTokenStream.OVERFLOW_FETCH_BATCH, true);
				}
				int sz = list.size;
				return sz > 0 ? list.typeAtFast(sz - 1) : list.get(sz - 1).getType();
			}
			int idx = (int) target;
			if (idx < 0) {
				return list.get(idx).getType();
			}
			s.syncForLA(idx);
			int sz = list.size;
			if (idx >= sz) {
				return sz > 0 ? list.typeAtFast(sz - 1) : list.get(sz - 1).getType();
			}
			return list.typeAtFast(idx);
		}
		int i = s.p;
		int n = 1;
		while (n < k) {
			int next = pullNextMatchIndex((CommonTokenStream) s, list, i + 1, ch);
			if (next <= i) {
				break;
			}
			if (list.typeAtFast(next) == Token.EOF) {
				return Token.EOF;
			}
			i = next;
			n++;
		}
		if (i >= 0 && i < list.size) {
			return list.typeAtFast(i);
		}
		return list.get(list.size - 1).getType();
	}

	private static void initPositionForLA(@NotNull BufferedTokenStream s,
										  @NotNull TokenList list,
										  boolean onChannel,
										  int ch)
	{
		if (onChannel) {
			s.p = pullNextMatchIndex((CommonTokenStream) s, list, 0, ch);
		}
		else {
			s.syncForLA(0);
			s.p = 0;
		}
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	private static int lbIndexForLA(@NotNull CommonTokenStream s, int k) {
		if (k <= 0 || (s.p - k) < 0) {
			return -1;
		}
		int i = s.p;
		int n = 1;
		while (n <= k && i > 0) {
			i = s.previousTokenOnChannel(i - 1, s.channel);
			n++;
		}
		return i;
	}

	static Token ltSlowBuffered(@NotNull BufferedTokenStream s, int k) {
		s.lazyInit();
		if (k == 0) {
			return null;
		}
		if (k < 0) {
			if (k == -1 && s.cachedLTMinus1 != null && s.cursorMode == MODE_BUFFERED_BASE) {
				return s.cachedLTMinus1;
			}
			return s.LB(-k);
		}
		long target = (long) s.p + (long) k - 1L;
		if (target >= Integer.MAX_VALUE) {
			s.fill();
			return s.tokens.get(s.tokenCount() - 1);
		}
		int i = (int) target;
		s.sync(i);
		int sz = s.tokenCount();
		if (i >= sz) {
			return sz > 0 ? s.tokenAt(sz - 1) : s.tokens.get(sz - 1);
		}
		return i >= 0 ? s.tokenAt(i) : s.tokens.get(i);
	}

	static void seekOnChannelBase(@NotNull CommonTokenStream s, int index) {
		final TokenList list = s.fastTokens;
		if (s.p == -1) {
			s.p = pullNextMatchIndex(s, list, 0, s.channel);
			s.cachedLTMinus1 = null;
			s.cachedLT1 = null;
		}
		int target = index;
		int sz = list.size;
		if (target >= sz) {
			s.syncForLA(target);
			sz = list.size;
			if (sz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= sz) {
				target = sz - 1;
			}
		}
		int adjusted = (list.channelAtFast(target) == s.channel || list.typeAtFast(target) == Token.EOF)
			? target
			: pullNextMatchIndex(s, list, target, s.channel);
		if (s.p == adjusted) {
			return;
		}
		s.p = adjusted;
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	static void setupOnChannelBase(@NotNull CommonTokenStream s) {
		s.p = pullNextMatchIndex(s, s.fastTokens, 0, s.channel);
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	static int scanBufferedOnChannelIndex(@NotNull TokenList list, int j, int sz, int ch) {
		if (j >= sz) {
			return -1;
		}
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
				if (t.getChannel() == ch || t.getType() == Token.EOF) {
					return j;
				}
				j++;
			}
			return -1;
		}
		return list.scanPackedOnChannel(j, sz, ch);
	}

	static int pullNextMatchIndex(@NotNull CommonTokenStream s,
									@NotNull TokenList list,
									int startIdx,
									int ch)
	{
		final int sz = list.size;
		int found = scanBufferedOnChannelIndex(list, startIdx, sz, ch);
		if (found >= 0) {
			return found;
		}
		if (s.fetchedEOF) {
			return sz - 1;
		}
		return pullNextMatchIndexFrontier(s, list, startIdx, ch);
	}

	private static int pullNextMatchIndexFrontier(@NotNull CommonTokenStream s,
												  @NotNull TokenList list,
												  int startIdx,
												  int ch)
	{
		final TokenSource src = s.tokenSource;
		final boolean discardOff = s.discardOffChannelTokens;
		Lexer lex = directPackedLexer(src);
		if (lex != null) {
			if (list.packedMode || list.size == 0) {
				while (lex.isDirectPackedTokenEligible()) {
					int type = CodePointTokenBatcher.appendPackedNextToken(lex, list, discardOff, ch);
					int lastIdx = list.size - 1;
					if (type == Token.EOF) {
						s.fetchedEOF = true;
						return lastIdx;
					}
					if (lastIdx >= startIdx && (discardOff || list.channelAtFast(lastIdx) == ch)) {
						return lastIdx;
					}
				}
			}
			else {
				while (lex.isDirectPackedTokenEligible()) {
					Token t = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, ch, discardOff);
					int lastIdx = list.size - 1;
					if (t.getType() == Token.EOF) {
						s.fetchedEOF = true;
						return lastIdx;
					}
					if (lastIdx >= startIdx) {
						return lastIdx;
					}
				}
			}
		}
		while (true) {
			Token t = appendNextObjectToken(s, src, list, ch, discardOff);
			int idx = list.size - 1;
			if (t.getType() == Token.EOF || (idx >= startIdx && t.getChannel() == ch)) {
				return idx;
			}
		}
	}

	@NotNull
	static Token pullNextOnChannelFrontierObject(@NotNull CommonTokenStream s, @NotNull TokenList list) {
		final TokenSource src = s.tokenSource;
		final int ch = s.channel;
		final boolean discardOff = s.discardOffChannelTokens;
		while (true) {
			Token t = src.nextToken();
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				int type = ct.type;
				int tokCh = ct.channel;
				if (!discardOff || type == Token.EOF || tokCh == ch) {
					ct.index = list.size;
					list.appendFast(ct);
					if (type == Token.EOF) {
						s.fetchedEOF = true;
						return ct;
					}
					if (tokCh == ch) {
						return ct;
					}
				}
			}
			else if (appendFetchedCustomToken(s, list, t, ch, discardOff)
					&& (t.getType() == Token.EOF || t.getChannel() == ch)) {
				return t;
			}
		}
	}

	@Nullable
	static Token ltOneCommonCold(@NotNull CommonTokenStream cts) {
		if (cts.isBaseStream
				&& cts.tokens == cts.fastTokens
				&& cts.p == -1
				&& cts.fastTokens.size == 0
				&& !cts.fetchedEOF) {
			TokenList list = cts.fastTokens;
			Token t = cts.fetchNextOnChannelFrontier(list);
			cts.p = list.size - 1;
			cts.cachedLTMinus1 = null;
			cts.cachedLT1 = t;
			return t;
		}
		return ltOneCommonColdSlow(cts);
	}

	/**
	 * Unified 2-GPR non-EOF cursor advancement shared by
	 * {@link CommonTokenStream#consumeNonEOF(Token)} and
	 * {@link CommonTokenStream#consume()}. Prioritizes the dominant streaming
	 * frontier fast path ({@code next == sz && !fetchedEOF}) with an inline
	 * {@link CodePointLexerRunner#matchAndPrepare} step so streaming parses
	 * make only one out-of-line call per token, while handling buffered
	 * object-mode runs, packed-mode chunks, off-channel skips, EOF, and
	 * replaced backing lists in the same routine. Intentionally sized strictly
	 * above HotSpot C2's {@code FreqInlineSize} ({@code > 325 B}) so
	 * {@link Parser#consume(Token)} and match wrappers never bloat past
	 * {@code InlineSmallCode} or {@code NodeCountInliningCutoff}.
	 */
	static void advanceNonEOF(@NotNull CommonTokenStream cts, @NotNull Token current) {
		final TokenList list = cts.fastTokens;
		final int next = cts.p + 1;
		final int sz = list.size;
		final int ch = cts.channel;
		if (cts.tokens == list && next == sz && !cts.fetchedEOF) {
			Lexer lex = cts.fastPackedLexer;
			if (lex != null && lex.isDirectPackedRuntimeReady()) {
				CharStream rawInput = lex._input;
				if (rawInput instanceof CodePointCharStream) {
					CodePointCharStream input = (CodePointCharStream) rawInput;
					boolean discardOff = cts.discardOffChannelTokens;
					int res = CodePointLexerRunner.matchAndPrepare(lex, input, discardOff ? ch : -1);
					if (res == CodePointLexerRunner.NEEDS_EMIT) {
						int type = lex._type;
						int tokCh = lex._channel;
						if (tokCh == ch || type == Token.EOF) {
							CommonToken ct = new CommonToken(lex._tokenFactorySourcePair, type, tokCh,
								lex._tokenStartCharIndex, input.position - 1,
								lex._tokenStartLine, lex._tokenStartCharPositionInLine);
							if (lex._text != null) {
								ct.text = lex._text;
							}
							ct.index = sz;
							list.appendFast(ct);
							if (type == Token.EOF) {
								cts.fetchedEOF = true;
							}
							cts.p = sz;
							cts.cachedLTMinus1 = current;
							cts.cachedLT1 = ct;
							return;
						}
					}
					Token targetTok = CodePointTokenBatcher.finishOnChannelFrontier(lex, input, list, ch, discardOff, res);
					if (targetTok.getType() == Token.EOF) {
						cts.fetchedEOF = true;
					}
					cts.p = list.size - 1;
					cts.cachedLTMinus1 = current;
					cts.cachedLT1 = targetTok;
					return;
				}
			}
			Token targetTok = pullNextOnChannelFrontierObject(cts, list);
			cts.p = list.size - 1;
			cts.cachedLTMinus1 = current;
			cts.cachedLT1 = targetTok;
			return;
		}
		if (cts.tokens != list || next >= sz) {
			cts.consumeSuper();
			return;
		}
		if (!list.packedMode) {
			int j = next;
			int chunkIdx = j >>> TokenList.CHUNK_SHIFT;
			Token[] chunk = list.chunkAt(chunkIdx);
			int off = j & TokenList.CHUNK_MASK;
			while (j < sz) {
				if (off == TokenList.CHUNK_SIZE) {
					chunk = list.chunkAt(++chunkIdx);
					off = 0;
				}
				Token t = chunk[off++];
				if (t.getClass() == CommonToken.class) {
					CommonToken ct = (CommonToken) t;
					if (ct.channel == ch || ct.type == Token.EOF) {
						cts.p = j;
						cts.cachedLTMinus1 = current;
						cts.cachedLT1 = ct;
						return;
					}
				}
				else if (t.getChannel() == ch || t.getType() == Token.EOF) {
					cts.p = j;
					cts.cachedLTMinus1 = current;
					cts.cachedLT1 = t;
					return;
				}
				j++;
			}
		}
		else {
			Token tok = list.scanAndGetPackedOnChannel(cts, next, sz, ch);
			if (tok != null) {
				cts.cachedLTMinus1 = current;
				cts.cachedLT1 = tok;
				return;
			}
		}
		int targetP;
		Token targetTok;
		if (!cts.fetchedEOF) {
			targetTok = cts.fetchNextOnChannelFrontier(list);
			targetP = list.size - 1;
		}
		else {
			targetP = sz - 1;
			targetTok = list.getFast(targetP);
		}
		cts.p = targetP;
		cts.cachedLTMinus1 = current;
		cts.cachedLT1 = targetTok;
	}

	@Nullable
	private static Token ltOneCommonColdSlow(@NotNull CommonTokenStream cts) {
		if (cts.isBaseStream && cts.tokens == cts.fastTokens) {
			TokenList list = cts.fastTokens;
			int p = cts.p;
			if (p == -1) {
				p = pullNextMatchIndex(cts, list, 0, cts.channel);
				cts.p = p;
				cts.cachedLTMinus1 = null;
			}
			int sz = list.size;
			if (p < 0 || p >= sz) {
				cts.sync(p < 0 ? 0 : p);
				sz = list.size;
				if (p >= sz && sz > 0) {
					p = sz - 1;
					cts.p = p;
				}
			}
			if (p >= 0 && p < sz) {
				Token t = list.getFast(p);
				cts.cachedLT1 = t;
				return t;
			}
			return list.get(p < 0 ? p : sz - 1);
		}
		return ltOneBufferedCold(cts);
	}

	@Nullable
	static Token ltOneBufferedCold(@NotNull BufferedTokenStream s) {
		s.lazyInit();
		int sz = s.tokenCount();
		if (s.p < 0 || s.p >= sz) {
			s.sync(s.p < 0 ? 0 : s.p);
			sz = s.tokenCount();
			if (s.p >= sz && sz > 0) {
				s.p = sz - 1;
			}
		}
		if (s.p >= 0 && s.p < sz) {
			Token t = s.tokenAt(s.p);
			s.cachedLT1 = t;
			return t;
		}
		return s.tokens.get(s.p < 0 ? s.p : sz - 1);
	}

	/**
	 * Out-of-line cold continuation for
	 * {@link CommonTokenStream#nextOnChannelIndexAndType(int)} handling
	 * off-channel runs, non-{@link CommonToken} entries, packed-mode scans and
	 * packed frontier refills, custom lexers, and EOF. Intentionally sized
	 * strictly above HotSpot C2's {@code FreqInlineSize} ({@code > 325 B}) so
	 * multi-token warm-SLL loops stay compact below {@code InlineSmallCode}.
	 */
	static long nextOnChannelIndexAndTypeCold(@NotNull CommonTokenStream s,
											  @NotNull TokenList list,
											  int afterIndex,
											  int next,
											  int sz)
	{
		final int ch = s.channel;
		if (next < sz) {
			if (!list.packedMode) {
				int j = next;
				int chunkIdx = j >>> TokenList.CHUNK_SHIFT;
				Token[] chunk = list.chunkAt(chunkIdx);
				int off = j & TokenList.CHUNK_MASK;
				while (j < sz) {
					if (off == TokenList.CHUNK_SIZE) {
						chunk = list.chunkAt(++chunkIdx);
						off = 0;
					}
					Token t = chunk[off++];
					if (t == null) {
						return -1L;
					}
					if (t.getChannel() == ch || t.getType() == Token.EOF) {
						long packed = TokenList.packMaterializedToken(t, j);
						return packed >= 0L ? packed : -1L;
					}
					j++;
				}
			}
			else {
				long hit = list.scanPackedOnChannelIndexAndType(next, sz, ch);
				if (hit >= 0L) {
					return hit;
				}
				if (hit == -2L) {
					return -1L;
				}
			}
		}
		if (s.fetchedEOF) {
			return -1L;
		}
		if (sz > afterIndex) {
			Lexer lex = s.fastPackedLexer;
			if (lex != null && lex.isDirectPackedRuntimeReady() && list.packedMode) {
				final boolean discardOff = s.discardOffChannelTokens;
				while (true) {
					if (!lex.isDirectPackedTokenEligible()) {
						Token t = pullNextOnChannelFrontierObject(s, list);
						int lastIdx = list.size - 1;
						long packed = lastIdx > afterIndex ? TokenList.packMaterializedToken(t, lastIdx) : -2L;
						return packed >= 0L ? packed : -1L;
					}
					int type = CodePointTokenBatcher.appendPackedNextToken(lex, list, discardOff, ch);
					int lastIdx = list.size - 1;
					if (type == Token.EOF) {
						s.fetchedEOF = true;
					}
					if (type == Token.EOF || discardOff || list.channelAtFast(lastIdx) == ch) {
						return lastIdx > afterIndex ? packSlotIfValid(list, lastIdx) : -1L;
					}
				}
			}
			Token t = s.fetchNextOnChannelFrontier(list);
			int lastIdx = list.size - 1;
			if (lastIdx <= afterIndex) {
				return -1L;
			}
			long packed = TokenList.packMaterializedToken(t, lastIdx);
			return packed >= 0L ? packed : -1L;
		}
		int pulled = pullNextMatchIndex(s, list, next, ch);
		return pulled > afterIndex ? packSlotIfValid(list, pulled) : -1L;
	}

	static long packSlotIfValid(@NotNull TokenList list, int idx) {
		if (!list.packedMode) {
			long packed = TokenList.packMaterializedToken(list.getObjectFast(idx), idx);
			return packed >= 0L ? packed : -1L;
		}
		Token existing = list.getExistingObject(idx);
		if (existing != null) {
			long packed = TokenList.packMaterializedToken(existing, idx);
			return packed >= 0L ? packed : -1L;
		}
		return (((long) idx) << 32) | (list.typeAtFast(idx) & 0xFFFFFFFFL);
	}

	@NotNull
	static Token nextOnChannelSlow(@NotNull CommonTokenStream s, int afterIndex) {
		if (afterIndex < -1) {
			throw new IllegalArgumentException("afterIndex must be >= -1: " + afterIndex);
		}
		if (afterIndex == Integer.MAX_VALUE) {
			while (!s.fetchedEOF && s.fetch(BufferedTokenStream.OVERFLOW_FETCH_BATCH) > 0) {
			}
			int count = s.tokenCount();
			if (count == 0) {
				throw new IllegalStateException("empty token stream");
			}
			return s.tokenAt(count - 1);
		}
		final int next = afterIndex + 1;
		if (s.isBaseStream && s.tokens == s.fastTokens) {
			final TokenList list = s.fastTokens;
			final int sz = list.size;
			int found = scanBufferedOnChannelIndex(list, next, sz, s.channel);
			if (found >= 0) {
				return list.getFast(found);
			}
			if (s.fetchedEOF) {
				if (sz == 0) {
					throw new IllegalStateException("empty token stream");
				}
				return list.getFast(sz - 1);
			}
			if (sz > afterIndex) {
				return s.fetchNextOnChannelFrontier(list);
			}
			int pulled = pullNextMatchIndex(s, list, next, s.channel);
			return list.getFast(pulled);
		}
		int idx = s.nextTokenOnChannel(next, s.channel);
		return s.tokenAt(idx);
	}

	@Nullable
	static Token ltCommonSlow(@NotNull CommonTokenStream s, int k) {
		if (s.cursorMode == MODE_ON_CHANNEL_BASE
				&& k > 1
				&& s.p >= 0
				&& s.tokens == s.fastTokens
				&& s.p < s.fastTokens.size) {
			return ltForwardFast(s, k);
		}
		return ltCommonFallback(s, k);
	}

	@NotNull
	private static Token ltForwardFast(@NotNull CommonTokenStream s, int k) {
		final TokenList list = s.fastTokens;
		final int ch = s.channel;
		final boolean discardOff = s.discardOffChannelTokens;
		int sz = list.size;
		int i = s.p;
		int n = 1;
		for (;;) {
			int found = scanBufferedOnChannelIndex(list, i + 1, sz, ch);
			if (found >= 0) {
				if (list.typeAtFast(found) == Token.EOF) {
					return list.getFast(found);
				}
				i = found;
				n++;
				if (n == k) {
					return list.getFast(found);
				}
				continue;
			}
			if (s.fetchedEOF) {
				return list.getFast(i);
			}
			final TokenSource src = s.tokenSource;
			Lexer lex = directPackedLexer(src);
			if (lex != null) {
				if (list.packedMode) {
					while (n < k - 1 && lex.isDirectPackedTokenEligible()) {
						int type = CodePointTokenBatcher.appendPackedNextToken(lex, list, discardOff, ch);
						sz = list.size;
						int lastIdx = sz - 1;
						if (type == Token.EOF) {
							s.fetchedEOF = true;
							return list.getFast(lastIdx);
						}
						if (discardOff || list.channelAtFast(lastIdx) == ch) {
							i = lastIdx;
							n++;
						}
					}
				}
				else {
					while (n < k - 1 && lex.isDirectPackedTokenEligible()) {
						Token t = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, ch, discardOff);
						sz = list.size;
						i = sz - 1;
						if (t.getType() == Token.EOF) {
							s.fetchedEOF = true;
							return t;
						}
						n++;
					}
				}
				if (n == k - 1) {
					return s.fetchNextOnChannelFrontier(list);
				}
			}
			while (true) {
				Token t = appendNextObjectToken(s, src, list, ch, discardOff);
				sz = list.size;
				if (t.getType() == Token.EOF) {
					return t;
				}
				if (t.getChannel() == ch) {
					i = sz - 1;
					n++;
					if (n == k) {
						return t;
					}
				}
			}
		}
	}

	@Nullable
	private static Token ltCommonFallback(@NotNull CommonTokenStream s, int k) {
		s.lazyInit();
		if (k == 0) {
			return null;
		}
		if (k < 0) {
			return s.LB(-k);
		}
		int i = s.p;
		int n = 1;
		while (n < k) {
			if (s.sync(i + 1)) {
				i = s.nextTokenOnChannel(i + 1, s.channel);
			}
			else {
				break;
			}
			n++;
		}
		return s.tokenAt(i);
	}
}
