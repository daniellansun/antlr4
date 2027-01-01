/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Monomorphic 5-GPR ASCII frontier scanner for 8-bit Latin-1
 * {@link CodePointCharStream.CodePoint8BitCharStream} inputs backing
 * {@link CommonTokenStreamCursor#advanceNonEOF},
 * {@link CodePointTokenBatcher#nextOnChannelFrontier}, and
 * {@link Lexer#nextToken()}.
 *
 * <p>Specializes strictly the hot {@code byte[]} scan loop while sharing all
 * cold edge-resolution, discardable-action, and leading-mask helpers with
 * {@link CodePointFrontierScanner}.</p>
 */
final class CodePointByteFrontierScanner {

	private CodePointByteFrontierScanner() {
	}

	/**
	 * Convenience entry resolving {@code ds0} before delegating to
	 * {@link #scanAsciiBytesToken} and stamping {@code tokenIndex} on the
	 * returned {@link CommonToken}.
	 *
	 * @param recog active lexer (caller must verify {@link Lexer#isDirectPackedRuntimeReady()})
	 * @param input 8-bit Latin-1 {@code byte[]} character stream
	 * @param targetChannel requested channel (fast path handles {@link Token#DEFAULT_CHANNEL})
	 * @param discardOffChannel whether off-channel tokens may be discarded in place
	 * @param tokenIndex sequential token index to stamp on the emitted {@link CommonToken}
	 * @return the emitted {@link CommonToken}, or {@code null} for fallback
	 */
	@Nullable
	static CommonToken nextByteToken(@NotNull Lexer recog,
									 @NotNull CodePointCharStream.CodePoint8BitCharStream input,
									 int targetChannel,
									 boolean discardOffChannel,
									 int tokenIndex)
	{
		if (targetChannel != Token.DEFAULT_CHANNEL) {
			return null;
		}
		final DFAState ds0 = recog._interp.atn.modeToDFA[recog._mode].s0.get();
		if (ds0 == null) {
			return null;
		}
		CommonToken ct = scanAsciiBytesToken(recog, input, ds0, discardOffChannel ? Token.DEFAULT_CHANNEL : -1, true);
		if (ct != null) {
			ct.index = tokenIndex;
		}
		return ct;
	}

	/**
	 * Monomorphic 5-GPR ASCII byte-array token scanner intentionally sized
	 * strictly above HotSpot C2's {@code FreqInlineSize} ({@code > 325 B}) with
	 * {@code 0} exception handlers so C2 never inlines it into streaming cursor
	 * methods.
	 *
	 * @param recog active lexer
	 * @param input 8-bit Latin-1 {@code byte[]} character stream
	 * @param ds0 non-null mode start {@link DFAState}
	 * @param keepChannel {@link Token#DEFAULT_CHANNEL} to discard off-channel tokens in place, or {@code -1}
	 * @param emitToken {@code true} to allocate and return {@link CommonToken}; {@code false} to populate {@code recog}
	 * @return emitted {@link CommonToken}, {@link CodePointFrontierScanner#PACKED_PREPARED}, or {@code null} on fallback
	 */
	@Nullable
	static CommonToken scanAsciiBytesToken(@NotNull Lexer recog,
										   @NotNull CodePointCharStream.CodePoint8BitCharStream input,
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
		final byte[] data = input.byteArray;
		final int limit = input.size;
		int pos = input.position;
		if (pos >= limit) {
			return null;
		}
		final int mode = recog._mode;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = data[pos];
		if (t < 0) {
			return null;
		}

		while (true) {
			if (t <= ' ') {
				long skipped = -1L;
				if (ds0.hasFastSkipSpaceTabOnly()) {
					if ((t == ' ' || t == '\t') && recog.isDefaultSkipEligible()) {
						skipped = skipSpaceTabRunBytes(data, limit, pos);
					}
				}
				else if (ds0.hasFastSkipAny() && recog.isDefaultSkipEligible()) {
					DFA dfa = interp.atn.modeToDFA[mode];
					long skipLo = dfa.getFastSkipLoWithLf();
					int p = pos + 1;
					int c;
					if (t == ' ' && skipLo >= 0L && ((skipLo >>> ' ') & 1L) != 0L && p < limit
							&& (c = data[p]) > ' '
							&& (c >= 64 || ((skipLo >>> c) & 1L) == 0L)) {
						pos = p;
						t = c;
					}
					else {
						if (dfa.hasFastSkipCrSelfLoops()) {
							skipLo |= (1L << '\r');
						}
						skipped = (skipLo >= 0L && ((skipLo >>> t) & 1L) != 0L)
							? skipLeadingRunBytes(data, limit, pos, skipLo, dfa.isFastSkipCrFree())
							: (keepChannel >= 0 && ds0.maySkipExtended(t, keepChannel)
								? skipLeadingExtendedBytes(recog, dfa, ds0, data, limit, pos, keepChannel)
								: -1L);
					}
				}
				else if (keepChannel >= 0 && ds0.maySkipExtended(t, keepChannel)) {
					skipped = skipLeadingExtendedBytes(recog, interp.atn.modeToDFA[mode], ds0, data, limit, pos, keepChannel);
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

			if (t < 0 || t == '\r') {
				return null;
			}
			final int startIndex = pos;
			final int tokenStartLine = curLine;
			final int tokenStartLineStart = lineStartPos;

			DFAState target = ds0.getLexerTarget(t);
			if (target == null) {
				CodePointFrontierScanner.stampColdStart(recog, startIndex, tokenStartLine, tokenStartLineStart);
				target = CodePointFrontierScanner.resolveColdEdge(recog, input, ds0, ds0,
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
								int c = data[pos];
								if (c < 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
									nextT = c & 0xFF;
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
						t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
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
						CodePointFrontierScanner.stampColdStart(recog, startIndex, tokenStartLine, tokenStartLineStart);
						target = CodePointFrontierScanner.resolveColdEdge(recog, input, ds0, s,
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
					type = CodePointFrontierScanner.classifyKeywordBytes(
						interp.atn, mode, data, startIndex, acceptIndex, type);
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
				return CodePointFrontierScanner.PACKED_PREPARED;
			}
			if (acceptIndex > startIndex && acceptIndex < limit
					&& CodePointFrontierScanner.isSimpleDiscardableAction(recog, acceptState, exec, keepChannel)) {
				pos = acceptIndex;
				curLine = acceptLine;
				lineStartPos = acceptLineStart;
				t = data[pos];
				continue;
			}
			return null;
		}
	}

	private static long skipSpaceTabRunBytes(@NotNull byte[] data, int limit, int pos) {
		int p = pos + 1;
		while (p < limit) {
			int c = data[p];
			if (c != ' ' && c != '\t') {
				return (c >= 0 && p < (1 << 20)) ? ((((long) c) << 54) | p) : -1L;
			}
			p++;
		}
		return -1L;
	}

	private static long skipLeadingRunBytes(@NotNull byte[] data, int limit, int pos, long maskLo, boolean crFree) {
		int p = pos;
		int c = data[p] & 0xFF;
		int lineDelta = 0;
		int lineStartPos = 0;
		while (true) {
			p++;
			if (c < ' ') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p;
				}
				else if (c == '\r') {
					boolean crlf = p < limit && data[p] == '\n';
					if (!crlf || ((maskLo >>> '\n') & 1L) != 0L) {
						if (crlf) {
							p++;
						}
						lineDelta++;
						lineStartPos = p;
					}
				}
			}
			if (p >= limit) {
				return -2L;
			}
			c = data[p];
			if (c < 0 || c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c >= 0 && (c != '\r' || crFree) && p < (1 << 20) && lineDelta < (1 << 14)) {
					return (((long) c) << 54) | (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | p;
				}
				return -1L;
			}
		}
	}

	private static long skipLeadingExtendedBytes(@NotNull Lexer recog,
												 @NotNull DFA dfa,
												 @NotNull DFAState ds0,
												 @NotNull byte[] data,
												 int limit,
												 int pos,
												 int keepChannel)
	{
		long maskWithCrFree = CodePointFrontierScanner.resolveLeadingMask(recog, dfa, ds0, keepChannel, data[pos] & 0xFF);
		if (maskWithCrFree == 0L) {
			return -1L;
		}
		return skipLeadingRunBytes(data, limit, pos, maskWithCrFree & Long.MAX_VALUE, maskWithCrFree < 0L);
	}
}
