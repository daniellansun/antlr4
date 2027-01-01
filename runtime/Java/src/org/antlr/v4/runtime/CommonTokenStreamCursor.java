/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private on-channel cursor, frontier token advancement, and
 * non-allocating lookahead engine dedicated to {@link CommonTokenStream}.
 *
 * <p>Split out of {@link TokenStreamCursor} to keep both cursor collaborators
 * focused and well below the 1,000-LOC maintainability ceiling while isolating
 * {@link #advanceNonEOF} and {@link #advanceNonEOFSlow} strictly above HotSpot
 * C2's {@code FreqInlineSize} ({@code > 325 B}) with bounded L1i footprints.</p>
 */
final class CommonTokenStreamCursor {

	private CommonTokenStreamCursor() {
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
		Lexer lex = TokenStreamCursor.directPackedLexer(src);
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
			Token t = TokenStreamCursor.appendNextObjectToken(s, src, list, ch, discardOff);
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
			else if (TokenStreamCursor.appendFetchedCustomToken(s, list, t, ch, discardOff)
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
	 * Compact 2-GPR non-EOF cursor advancement shared by
	 * {@link CommonTokenStream#consumeNonEOF(Token)} and
	 * {@link CommonTokenStream#consume()}. Keeps only the three dominant O(1)
	 * fast paths inline:
	 * <ol>
	 *   <li>Streaming frontier ({@code next == sz && !fetchedEOF}) with a
	 *       single {@link CodePointLexerRunner#matchAndPrepare} step.</li>
	 *   <li>O(1) single-slot buffered object-mode hit ({@code next < sz && !packedMode}).</li>
	 *   <li>Direct out-of-line dispatch to {@link TokenList#scanAndGetPackedOnChannel}
	 *       when buffered in packed SoA mode ({@code next < sz && packedMode}).</li>
	 * </ol>
	 * Multi-slot buffered scans, custom lexers, EOF tails, and replaced backing
	 * lists delegate to {@link #advanceNonEOFSlow} ({@code > 325 B}, 5 GPRs) so
	 * {@code advanceNonEOF} stays strictly above {@code FreqInlineSize}
	 * ({@code > 325 B}) while avoiding Frontier L1i code bloat.
	 *
	 * @param cts active {@link CommonTokenStream}
	 * @param current non-EOF token being consumed
	 */
	static void advanceNonEOF(@NotNull CommonTokenStream cts, @NotNull Token current) {
		final TokenList list = cts.fastTokens;
		final int next = cts.p + 1;
		final int sz = list.size;
		final int ch = cts.channel;
		if (cts.tokens == list) {
			if (next == sz && !cts.fetchedEOF) {
				Lexer lex = cts.fastPackedLexer;
				if (lex != null && lex.isDirectPackedRuntimeReady()) {
					CharStream rawInput = lex._input;
					if (ch == Token.DEFAULT_CHANNEL && rawInput != null) {
						Class<?> inClass = rawInput.getClass();
						if (inClass == CodePointCharStream.CodePointStringCharStream.class) {
							org.antlr.v4.runtime.dfa.DFAState ds0 = lex._interp.atn.modeToDFA[lex._mode].s0.get();
							if (ds0 != null) {
								CommonToken ct = CodePointFrontierScanner.scanAsciiToken(
									lex, (CodePointCharStream.CodePointStringCharStream) rawInput,
									ds0, cts.discardOffChannelTokens ? Token.DEFAULT_CHANNEL : -1, true);
								if (ct != null) {
									ct.index = sz;
									list.appendFast(ct);
									cts.p = sz;
									cts.cachedLTMinus1 = current;
									cts.cachedLT1 = ct;
									return;
								}
							}
						}
						else if (inClass == CodePointCharStream.CodePoint8BitCharStream.class
								&& advanceNonEOFByte(cts, current, list, lex,
									(CodePointCharStream.CodePoint8BitCharStream) rawInput, sz)) {
							return;
						}
					}
					if (rawInput instanceof CodePointCharStream) {
						advanceNonEOFRunner(cts, current, list, lex, (CodePointCharStream) rawInput, sz);
						return;
					}
				}
			}
			else if (next < sz) {
				if (!list.packedMode) {
					Token t = list.getObjectFast(next);
					if (t != null && t.getClass() == CommonToken.class) {
						CommonToken ct = (CommonToken) t;
						if (ct.channel == ch || ct.type == Token.EOF) {
							cts.p = next;
							cts.cachedLTMinus1 = current;
							cts.cachedLT1 = ct;
							return;
						}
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
			}
		}
		advanceNonEOFSlow(cts, current, list, next, sz);
	}

	private static void advanceNonEOFRunner(@NotNull CommonTokenStream cts,
											@NotNull Token current,
											@NotNull TokenList list,
											@NotNull Lexer lex,
											@NotNull CodePointCharStream input,
											int sz)
	{
		final int ch = cts.channel;
		final boolean discardOff = cts.discardOffChannelTokens;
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
	}

	private static boolean advanceNonEOFByte(@NotNull CommonTokenStream cts,
											 @NotNull Token current,
											 @NotNull TokenList list,
											 @NotNull Lexer lex,
											 @NotNull CodePointCharStream.CodePoint8BitCharStream input,
											 int sz)
	{
		org.antlr.v4.runtime.dfa.DFAState ds0 = lex._interp.atn.modeToDFA[lex._mode].s0.get();
		if (ds0 == null) {
			return false;
		}
		CommonToken ct = CodePointByteFrontierScanner.scanAsciiBytesToken(
			lex, input, ds0, cts.discardOffChannelTokens ? Token.DEFAULT_CHANNEL : -1, true);
		if (ct == null) {
			return false;
		}
		ct.index = sz;
		list.appendFast(ct);
		cts.p = sz;
		cts.cachedLTMinus1 = current;
		cts.cachedLT1 = ct;
		return true;
	}

	/**
	 * Out-of-line 5-GPR continuation for {@link #advanceNonEOF} handling custom
	 * frontier token sources, multi-slot buffered object-mode runs, EOF tails,
	 * and replaced backing lists. Intentionally sized strictly above HotSpot
	 * C2's {@code FreqInlineSize} ({@code > 325 B}) so {@link #advanceNonEOF}
	 * stays compact in L1i.
	 */
	private static void advanceNonEOFSlow(@NotNull CommonTokenStream cts,
										  @NotNull Token current,
										  @NotNull TokenList list,
										  int next,
										  int sz)
	{
		if (cts.tokens != list) {
			cts.consumeSuper();
			return;
		}
		if (next == sz && !cts.fetchedEOF) {
			Token targetTok = pullNextOnChannelFrontierObject(cts, list);
			cts.p = list.size - 1;
			cts.cachedLTMinus1 = current;
			cts.cachedLT1 = targetTok;
			return;
		}
		if (next >= sz) {
			cts.consumeSuper();
			return;
		}
		final int ch = cts.channel;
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
					cts.consumeSuper();
					return;
				}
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
		int targetP;
		Token targetTok;
		if (!cts.fetchedEOF) {
			Lexer lex = cts.fastPackedLexer;
			if (lex != null && lex.isDirectPackedRuntimeReady()) {
				targetTok = CodePointTokenBatcher.nextOnChannelFrontier(lex, list, ch, cts.discardOffChannelTokens);
				if (targetTok.getType() == Token.EOF) {
					cts.fetchedEOF = true;
				}
			}
			else {
				targetTok = pullNextOnChannelFrontierObject(cts, list);
			}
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
		return TokenStreamCursor.ltOneBufferedCold(cts);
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
				if (list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
					int page = next >>> TokenList.PACKED_SHIFT;
					if (list.packedMetaB[page] == null) {
						long mA = list.packedMetaA[page][next & TokenList.PACKED_MASK];
						int type = ((int) ((mA >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
						if (((int) ((mA >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == ch || type == Token.EOF) {
							return (((long) next) << 32) | (type & 0xFFFFFFFFL);
						}
					}
				}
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
		if (s.cursorMode == TokenStreamCursor.MODE_ON_CHANNEL_BASE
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
			Lexer lex = TokenStreamCursor.directPackedLexer(src);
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
				Token t = TokenStreamCursor.appendNextObjectToken(s, src, list, ch, discardOff);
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
