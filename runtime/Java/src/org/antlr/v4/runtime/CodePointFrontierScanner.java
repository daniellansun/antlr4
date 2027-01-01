/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Shared 5-GPR ASCII frontier and cold-batch scanner for
 * {@link CodePointCharStream.CodePointStringCharStream} backing
 * {@link CommonTokenStreamCursor#advanceNonEOF},
 * {@link CodePointTokenBatcher#nextOnChannelFrontier}, and cold non-flat
 * {@link CodePointTokenBatcher#appendPackedBatch}.
 *
 * <p>Sharing {@link #scanAsciiToken} across both cold packed batching
 * ({@code cts.fill()} before {@code FlatLexerTable} activates) and on-demand
 * streaming ensures HotSpot C2 profiles both cold edge misses and warm hits in
 * one compiled core, eliminating {@code clearDFA()} uncommon-trap deopts while
 * keeping scan coordinates in CPU registers, inlining single-space skips,
 * peeling 1-char plain {@code ACCEPT_TERMINAL} tokens before DFA loop entry,
 * sharing a single emit tail (without inlining {@link TokenList#appendPacked}
 * into the scanner), and avoiding per-token {@code Lexer} field bounce and
 * virtual {@code matchFast} dispatch.</p>
 */
final class CodePointFrontierScanner {

	/** Non-null sentinel returned when {@code emitToken == false} populated {@code recog._*} for packed emission. */
	static final CommonToken PACKED_PREPARED = new CommonToken(Token.INVALID_TYPE);

	private CodePointFrontierScanner() {
	}

	/**
	 * Unified depth-1 streaming frontier entry for both BMP {@link String} and
	 * 8-bit Latin-1 {@code byte[]} character streams, resolving {@code ds0}
	 * (with AOT fallback on {@code ds0 == null} for BMP strings) and stamping
	 * {@code tokenIndex} on the emitted {@link CommonToken}.
	 *
	 * @param recog active lexer (caller must verify {@link Lexer#isDirectPackedRuntimeReady()})
	 * @param input active {@link CodePointCharStream}
	 * @param targetChannel requested channel (fast path handles {@link Token#DEFAULT_CHANNEL})
	 * @param discardOffChannel whether off-channel tokens may be discarded in place
	 * @param tokenIndex sequential token index to stamp on the emitted {@link CommonToken}
	 * @param allowOffChannel {@code true} only when the caller buffers and filters off-channel
	 *                        tokens itself (e.g., {@link SlidingWindowTokenSupport}); {@code false}
	 *                        for on-channel-only callers ({@link CommonTokenStreamCursor},
	 *                        {@link CodePointTokenBatcher}) so AOT {@code ds0 == null} never
	 *                        delivers a hidden-channel token as {@code LT(1)}
	 * @return the emitted {@link CommonToken}, or {@code null} for fallback
	 */
	@Nullable
	static CommonToken nextStreamToken(@NotNull Lexer recog,
									   @NotNull CodePointCharStream input,
									   int targetChannel,
									   boolean discardOffChannel,
									   int tokenIndex,
									   boolean allowOffChannel)
	{
		if (targetChannel != Token.DEFAULT_CHANNEL) {
			return null;
		}
		final DFA dfa = recog._interp.atn.modeToDFA[recog._mode];
		final DFAState ds0 = dfa.s0.get();
		final Class<?> inClass = input.getClass();
		final int keepChannel = discardOffChannel ? Token.DEFAULT_CHANNEL : -1;
		if (ds0 == null) {
			return (allowOffChannel || discardOffChannel)
					&& inClass == CodePointCharStream.CodePointStringCharStream.class
				? nextAotStringToken(recog, (CodePointCharStream.CodePointStringCharStream) input, dfa, keepChannel, tokenIndex)
				: null;
		}
		final CommonToken ct;
		if (inClass == CodePointCharStream.CodePointStringCharStream.class) {
			ct = scanAsciiToken(recog, (CodePointCharStream.CodePointStringCharStream) input, ds0, keepChannel, true);
		}
		else if (inClass == CodePointCharStream.CodePoint8BitCharStream.class) {
			ct = CodePointByteFrontierScanner.scanAsciiBytesToken(
				recog, (CodePointCharStream.CodePoint8BitCharStream) input, ds0, keepChannel, true);
		}
		else {
			return null;
		}
		if (ct != null) {
			ct.index = tokenIndex;
		}
		return ct;
	}

	/**
	 * Direct frontier entry for {@link Lexer#nextToken()} supporting both BMP
	 * {@link String} and 8-bit Latin-1 {@code byte[]} streams. Stamps all six
	 * public {@link Lexer} token-state fields while preserving
	 * {@code ct.index == -1} and exact fallback parity on EOF, off-channel
	 * tokens, non-ASCII characters, or lexer actions.
	 *
	 * @param recog active lexer (caller verified {@link Lexer#isDefaultPackedSubclass()}
	 *              and {@link Lexer#isDirectPackedRuntimeReady()})
	 * @param input active {@link CodePointCharStream}
	 * @return emitted {@link CommonToken}, or {@code null} for standard fallback
	 */
	@Nullable
	static CommonToken nextLexerToken(@NotNull Lexer recog, @NotNull CodePointCharStream input) {
		if (recog._hitEOF) {
			return null;
		}
		final DFAState ds0 = recog._interp.atn.modeToDFA[recog._mode].s0.get();
		if (ds0 == null) {
			return null;
		}
		recog._token = null;
		if (recog._text != null) {
			recog._text = null;
		}
		final CommonToken ct;
		if (input.getClass() == CodePointCharStream.CodePointStringCharStream.class) {
			ct = scanAsciiToken(recog, (CodePointCharStream.CodePointStringCharStream) input, ds0, -1, true);
		}
		else if (input.getClass() == CodePointCharStream.CodePoint8BitCharStream.class) {
			ct = CodePointByteFrontierScanner.scanAsciiBytesToken(
				recog, (CodePointCharStream.CodePoint8BitCharStream) input, ds0, -1, true);
		}
		else {
			return null;
		}
		if (ct != null) {
			recog._tokenStartCharIndex = ct.start;
			recog._tokenStartLine = ct.line;
			recog._tokenStartCharPositionInLine = ct.charPositionInLine;
			recog._type = ct.type;
			recog._channel = ct.channel;
			recog._token = ct;
		}
		return ct;
	}

	@Nullable
	private static CommonToken nextAotStringToken(@NotNull Lexer recog,
												  @NotNull CodePointCharStream.CodePointStringCharStream input,
												  @NotNull DFA dfa,
												  int keepChannel,
												  int tokenIndex)
	{
		if (!org.antlr.v4.runtime.atn.LexerMintermEdgeCache.hasAotLexer(dfa.atnStartState)
				|| recog._hitEOF || recog._token != null || recog._text != null
				|| !recog._interp.isFastStringReady() || LexerATNSimulator.debug) {
			return null;
		}
		int flags = (recog.isDefaultSkipEligible() ? 1 : 0) | (recog.isFastHiddenChannelEligible() ? 2 : 0);
		int flagsAndKeep = (flags << 12) | ((keepChannel + 1) & 0xFFF);
		long res = org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.scanAotSingleStringToken(
			dfa, recog, input.str, input.size, input.position, flagsAndKeep);
		if (res == Long.MIN_VALUE) {
			return null;
		}
		int acceptPos = (int) (res >>> 32);
		int type = (int) ((res >>> 16) & 0xFFFFL);
		int channel = (int) (res & 0xFFFFL);
		input.position = acceptPos;
		if (acceptPos >= input.size) {
			recog._hitEOF = true;
		}
		recog._type = type;
		recog._channel = channel;
		CommonToken ct = new CommonToken(recog._tokenFactorySourcePair, type, channel,
			recog._tokenStartCharIndex, acceptPos - 1, recog._tokenStartLine, recog._tokenStartCharPositionInLine);
		ct.index = tokenIndex;
		return ct;
	}

	/**
	 * Shared 5-GPR ASCII token scanner strictly {@code > 325 B} with {@code 0}
	 * exception handlers so HotSpot C2 never inlines it into
	 * {@link CommonTokenStreamCursor#advanceNonEOF} or
	 * {@link CommonTokenStream#nextOnChannelIndexAndType(int)}.
	 *
	 * <p>When {@code emitToken == true} (on-demand streaming), constructs and
	 * returns a {@link CommonToken} directly from CPU registers (caller stamps
	 * {@code ct.index}). When {@code emitToken == false} (cold non-flat
	 * {@code cts.fill()}), populates {@code recog._tokenStart*} and
	 * {@code recog._type} and returns {@link #PACKED_PREPARED} so the caller
	 * emits via {@code emitMatchedPacked} without bloating this method's L1i
	 * footprint with {@link TokenList#appendPacked}. Callers must pass a
	 * non-null {@code ds0} (keeping {@code dfa.s0.get() == null} outside this
	 * method avoids {@code null_check} deoptimization after
	 * {@link DFA#clear()}).</p>
	 *
	 * @param recog active lexer
	 * @param input BMP {@link String} character stream
	 * @param ds0 non-null mode start {@link DFAState}
	 * @param keepChannel {@link Token#DEFAULT_CHANNEL} to discard off-channel tokens in place, or {@code -1}
	 * @param emitToken {@code true} to allocate and return {@link CommonToken}; {@code false} to populate {@code recog} and return {@link #PACKED_PREPARED}
	 * @return emitted {@link CommonToken}, {@link #PACKED_PREPARED}, or {@code null} on fallback
	 */
	@Nullable
	static CommonToken scanAsciiToken(@NotNull Lexer recog,
									  @NotNull CodePointCharStream.CodePointStringCharStream input,
									  @NotNull DFAState ds0,
									  int keepChannel,
									  boolean emitToken)
	{
		if (recog._hitEOF || recog._token != null || recog._text != null) {
			return null;
		}
		final LexerATNSimulator interp = recog._interp;
		if (!interp.isFastStringReady() || LexerATNSimulator.debug
				|| ds0.isAcceptState() || !ds0.isStaticLexerStart()) {
			return null;
		}
		final String data = input.str;
		final int limit = input.size;
		int pos = input.position;
		if (pos >= limit) {
			return null;
		}
		final int mode = recog._mode;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = data.charAt(pos);

		while (true) {
			if (t <= ' ') {
				long skipped = -1L;
				if (ds0.hasFastSkipSpaceTabOnly()) {
					if ((t == ' ' || t == '\t') && recog.isDefaultSkipEligible()) {
						skipped = skipSpaceTabRun(data, limit, pos);
					}
				}
				else if (ds0.hasFastSkipAny() && recog.isDefaultSkipEligible()) {
					DFA dfa = interp.atn.modeToDFA[mode];
					long skipLo = dfa.getFastSkipLoWithLf();
					int p = pos + 1;
					int c;
					if (t == ' ' && skipLo >= 0L && ((skipLo >>> ' ') & 1L) != 0L && p < limit
							&& (c = data.charAt(p)) > ' ' && c < 128
							&& (c >= 64 || ((skipLo >>> c) & 1L) == 0L)) {
						pos = p;
						t = c;
					}
					else {
						if (dfa.hasFastSkipCrSelfLoops()) {
							skipLo |= (1L << '\r');
						}
						skipped = (skipLo >= 0L && ((skipLo >>> t) & 1L) != 0L)
							? skipLeadingRun(data, limit, pos, skipLo, dfa.isFastSkipCrFree())
							: (keepChannel >= 0 && ds0.maySkipExtended(t, keepChannel)
								? skipLeadingExtended(recog, dfa, ds0, data, pos, keepChannel)
								: -1L);
					}
				}
				else if (keepChannel >= 0 && ds0.maySkipExtended(t, keepChannel)) {
					skipped = skipLeadingExtended(recog, interp.atn.modeToDFA[mode], ds0, data, pos, keepChannel);
				}
				if (skipped >= 0L) {
					pos = (int) (skipped & 0xFFFFFL);
					int runLd = (int) ((skipped >>> 40) & 0x3FFFL);
					if (runLd != 0) {
						curLine += runLd;
						lineStartPos = (int) ((skipped >>> 20) & 0xFFFFFL);
					}
					t = (int) (skipped >>> 54);
				}
				else if (skipped == -2L) {
					return null;
				}
			}

			if (t >= 128 || t == '\r') {
				return null;
			}
			final int startIndex = pos;
			final int tokenStartLine = curLine;
			final int tokenStartLineStart = lineStartPos;

			// Step 1 from ds0: peel 1-char plain ACCEPT_TERMINAL (~35-50% of Java/Groovy tokens incl. NL)
			// without entering the DFA loop or touching getRunnerAsciiSelfLoopSnapshot().
			DFAState target = ds0.getLexerTarget(t);
			if (target == null) {
				stampColdStart(recog, startIndex, tokenStartLine, tokenStartLineStart);
				target = resolveColdEdge(recog, input, ds0, ds0,
					(((long) t) << 32) | (pos & 0xFFFFFFFFL),
					(((long) curLine) << 32) | ((pos - lineStartPos) & 0xFFFFFFFFL));
				if (target == null) {
					return null;
				}
			}
			if (target == ATNSimulator.ERROR) {
				return null;
			}

			DFAState acceptState;
			int acceptIndex;
			int acceptLine = curLine;
			int acceptLineStart = lineStartPos;

			if (target.getAcceptKind() == DFAState.ACCEPT_TERMINAL && target.getLexerActionExecutor() == null) {
				acceptState = target;
				acceptIndex = pos + 1;
				if (t == '\n') {
					acceptLine = curLine + 1;
					acceptLineStart = acceptIndex;
				}
			}
			else {
				acceptState = null;
				acceptIndex = startIndex;
				while (true) {
					boolean scannedSelf = false;
					if (t > '\r') {
						pos++;
						DFAState.AsciiSelfLoopSnapshot selfSnap = target.getRunnerAsciiSelfLoopSnapshot();
						if (selfSnap != null) {
							long lo = selfSnap.lo;
							long hi = selfSnap.hi;
							int nextT = IntStream.EOF;
							while (pos < limit) {
								int c = data.charAt(pos);
								if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
									nextT = c;
									break;
								}
								pos++;
							}
							t = nextT;
							scannedSelf = true;
							if (target.isAcceptState()) {
								acceptState = target;
								acceptIndex = pos;
								acceptLine = curLine;
								acceptLineStart = lineStartPos;
								if (selfSnap.isSealedExit(nextT)) {
									break;
								}
							}
						}
					}
					else if (t != IntStream.EOF) {
						pos++;
						if (t == '\n') {
							curLine++;
							lineStartPos = pos;
						}
					}
					else {
						return null;
					}

					if (!scannedSelf) {
						if (target.isAcceptState()) {
							acceptState = target;
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							if (target.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
								break;
							}
						}
						t = pos < limit ? data.charAt(pos) : IntStream.EOF;
					}
					if (t >= 128 || t == '\r') {
						return null;
					}
					if (t == IntStream.EOF && target.isStaticEofError()) {
						break;
					}
					DFAState s = target;
					target = s.getLexerTarget(t);
					if (target == null) {
						stampColdStart(recog, startIndex, tokenStartLine, tokenStartLineStart);
						target = resolveColdEdge(recog, input, ds0, s,
							(((long) t) << 32) | (pos & 0xFFFFFFFFL),
							(((long) curLine) << 32) | ((pos - lineStartPos) & 0xFFFFFFFFL));
						if (target == null) {
							return null;
						}
					}
					if (target == ATNSimulator.ERROR) {
						break;
					}
				}
				if (acceptState == null) {
					return null;
				}
			}

			LexerActionExecutor exec = acceptState.getLexerActionExecutor();
			if (exec == null) {
				input.position = acceptIndex;
				if (acceptIndex >= limit) {
					recog._hitEOF = true;
				}
				interp.syncFastState(mode, startIndex, acceptLine, acceptIndex - acceptLineStart);
				int type = acceptState.getPrediction();
				if (acceptState.isKeywordCheckAccept()) {
					LexerKeywordTable kwTable = LexerKeywordTable.get(interp.atn, mode);
					if (kwTable != null) {
						type = kwTable.classify(data, startIndex, acceptIndex);
					}
				}
				int startCol = startIndex - tokenStartLineStart;
				if (emitToken) {
					return new CommonToken(recog._tokenFactorySourcePair, type, Token.DEFAULT_CHANNEL,
						startIndex, acceptIndex - 1, tokenStartLine, startCol);
				}
				recog._tokenStartCharIndex = startIndex;
				recog._tokenStartLine = tokenStartLine;
				recog._tokenStartCharPositionInLine = startCol;
				recog._type = type;
				return PACKED_PREPARED;
			}
			if (acceptIndex > startIndex && acceptIndex < limit
					&& isSimpleDiscardableAction(recog, acceptState, exec, keepChannel)) {
				pos = acceptIndex;
				curLine = acceptLine;
				lineStartPos = acceptLineStart;
				t = data.charAt(pos);
				continue;
			}
			return null;
		}
	}

	static void stampColdStart(@NotNull Lexer recog, int startIndex, int startLine, int startLineStart) {
		recog._tokenStartCharIndex = startIndex;
		recog._tokenStartLine = startLine;
		recog._tokenStartCharPositionInLine = startIndex - startLineStart;
	}

	/**
	 * Cold 6-GPR out-of-line helper resolving a missing ASCII DFA edge in place
	 * while saving and restoring {@code input.position}, {@code interp}, and
	 * {@code recog._*} in {@code finally} so any subsequent bailout stays 100%
	 * atomic. Intentionally sized strictly above HotSpot C2's
	 * {@code FreqInlineSize} ({@code > 325 B}) so C2 never inlines its
	 * {@code try/finally} exception handlers into the hot {@link #scanAsciiToken}
	 * loop.
	 */
	@Nullable
	static DFAState resolveColdEdge(@NotNull Lexer recog,
									@NotNull CodePointCharStream input,
									@NotNull DFAState ds0,
									@NotNull DFAState s,
									long tAndPos,
									long curLineAndCol)
	{
		final int t = (int) (tAndPos >>> 32);
		final int pos = (int) tAndPos;
		if ((t & ~0x7F) != 0 && t != IntStream.EOF) {
			return null;
		}
		final int curLine = (int) (curLineAndCol >>> 32);
		final int curCol = (int) curLineAndCol;
		final LexerATNSimulator interp = recog._interp;
		final int mode = recog._mode;
		if (interp.atn.modeToDFA[mode].s0.get() != ds0) {
			return null;
		}
		final int savedPos = input.position;
		final int savedLine = interp.getLine();
		final int savedCol = interp.getCharPositionInLine();
		final Token savedToken = recog._token;
		final int savedChannel = recog._channel;
		final int savedType = recog._type;
		final int savedStartIdx = recog._tokenStartCharIndex;
		final int savedStartLine = recog._tokenStartLine;
		final int savedStartCol = recog._tokenStartCharPositionInLine;

		recog._token = null;
		recog._channel = Token.DEFAULT_CHANNEL;
		recog._type = Token.INVALID_TYPE;
		try {
			input.position = pos;
			interp.syncFastState(mode, savedStartIdx, curLine, curCol);
			DFAState target = interp.resolveFastTarget(input, ds0, s, t);
			if (target == null
					|| recog._input != input || recog._mode != mode
					|| recog._token != null || recog._text != null
					|| recog._type != Token.INVALID_TYPE
					|| recog._channel != Token.DEFAULT_CHANNEL
					|| recog._hitEOF
					|| input.position != pos) {
				return null;
			}
			return target;
		}
		finally {
			if (recog._input == input) {
				input.position = savedPos;
			}
			interp.syncFastState(mode, savedPos, savedLine, savedCol);
			recog._token = savedToken;
			recog._channel = savedChannel;
			recog._type = savedType;
			recog._tokenStartCharIndex = savedStartIdx;
			recog._tokenStartLine = savedStartLine;
			recog._tokenStartCharPositionInLine = savedStartCol;
		}
	}

	private static long skipSpaceTabRun(@NotNull String data, int limit, int pos) {
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c != ' ' && c != '\t') {
				return (c < 128 && p < (1 << 20)) ? ((((long) c) << 54) | p) : -1L;
			}
			p++;
		}
		return -1L;
	}

	/**
	 * Shared {@code <= 35 B} line-break step for {@code '\r'} inside leading
	 * skip/hidden runs: returns {@code 0} for bare {@code '\r'}, {@code 1} for
	 * fused {@code "\r\n"} when {@code '\n'} is in {@code maskLo}, or {@code -1}
	 * when {@code '\r'} is part of an unmasked {@code "\r\n"}.
	 */
	static int crLineBreakStep(boolean nextIsLf, long maskLo) {
		return !nextIsLf ? 0 : (((maskLo >>> '\n') & 1L) != 0L ? 1 : -1);
	}

	/**
	 * Unified 5-GPR multi-char/multi-line leading skip &amp; hidden-discard run
	 * scanner handling {@code ' '}, {@code '\t'}, {@code '\n'}, {@code "\r\n"},
	 * and bare {@code '\r'} in one loop ({@code <= 325 B}).
	 *
	 * @return packed {@code (nextChar << 54) | (lineDelta << 40) | (lineStartPos << 20) | pos}
	 *         ({@code >= 0L}), {@code -2L} on EOF, or {@code -1L} on non-ASCII/overflow/bailout
	 */
	private static long skipLeadingRun(@NotNull String data, int limit, int pos, long maskLo, boolean crFree) {
		int p = pos;
		int c = data.charAt(p);
		int lineDelta = 0;
		int lineStartPos = 0;
		while (true) {
			p++;
			if (c < ' ') {
				int step = c == '\n' ? 0
					: (c == '\r' ? crLineBreakStep(p < limit && data.charAt(p) == '\n', maskLo) : -1);
				if (step >= 0) {
					p += step;
					lineDelta++;
					lineStartPos = p;
				}
			}
			if (p >= limit) {
				return -2L;
			}
			c = data.charAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c < 128 && (c != '\r' || crFree) && p < (1 << 20) && lineDelta < (1 << 14)) {
					return (((long) c) << 54) | (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | p;
				}
				return -1L;
			}
		}
	}

	/**
	 * Resolves the extended skip/hidden mask via {@link #resolveLeadingMask}
	 * and delegates directly to {@link #skipLeadingRun}.
	 */
	private static long skipLeadingExtended(@NotNull Lexer recog,
											@NotNull DFA dfa,
											@NotNull DFAState ds0,
											@NotNull String data,
											int pos,
											int keepChannel)
	{
		long maskWithCrFree = resolveLeadingMask(recog, dfa, ds0, keepChannel, data.charAt(pos));
		if (maskWithCrFree == 0L) {
			return -1L;
		}
		return skipLeadingRun(data, data.length(), pos, maskWithCrFree & Long.MAX_VALUE, maskWithCrFree < 0L);
	}

	static long resolveLeadingMask(@NotNull Lexer recog,
								   @NotNull DFA dfa,
								   @NotNull DFAState ds0,
								   int keepChannel,
								   int c)
	{
		if (ds0.hasFastSkipAny() && recog.isDefaultSkipEligible()) {
			long skipLo = dfa.getFastSkipLoWithLf();
			if (dfa.hasFastSkipCrSelfLoops()) {
				skipLo |= (1L << '\r');
			}
			if (skipLo >= 0L && ((skipLo >>> c) & 1L) != 0L) {
				return dfa.isFastSkipCrFree() ? (skipLo | Long.MIN_VALUE) : skipLo;
			}
		}
		if (keepChannel >= 0 && recog.isFastHiddenChannelEligible()) {
			int hCh = dfa.getFastHiddenChannel();
			if (hCh >= 0 && hCh != keepChannel) {
				long hiddenLo = dfa.getFastHiddenLoWithLf();
				if (dfa.hasFastHiddenCrSelfLoops()) {
					hiddenLo |= (1L << '\r');
				}
				if (hiddenLo >= 0L && ((hiddenLo >>> c) & 1L) != 0L) {
					return dfa.isFastHiddenCrFree() ? (hiddenLo | Long.MIN_VALUE) : hiddenLo;
				}
			}
		}
		return 0L;
	}

	static boolean isSimpleDiscardableAction(@NotNull Lexer recog,
											 @NotNull DFAState acceptState,
											 @NotNull LexerActionExecutor exec,
											 int keepChannel)
	{
		if (acceptState.isSingleSkipAccept()) {
			return recog.isDefaultSkipEligible();
		}
		if (keepChannel >= 0 && recog.isFastHiddenChannelEligible()) {
			LexerAction[] actions = exec.getLexerActions();
			return actions != null && actions.length == 1
				&& actions[0] instanceof LexerChannelAction
				&& ((LexerChannelAction) actions[0]).getChannel() != keepChannel;
		}
		return false;
	}
}
