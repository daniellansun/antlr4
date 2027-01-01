/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private fast DFA runner for {@link CodePointCharStream} invoked from
 * {@link Lexer#nextToken} and {@link CodePointTokenBatcher}.
 *
 * <p>Uses a compact monomorphic zero-copy {@link #execString} loop for BMP
 * {@link String} streams and a unified {@link #execBuffered} loop for all
 * array-backed {@link CodePointCharStream} subclasses, loading each state's
 * immutable {@link DFAState.AsciiSelfLoopSnapshot} via
 * {@link DFAState#getRunnerAsciiSelfLoopSnapshot()} (bypassing volatile loads
 * on {@link DFAState#ACCEPT_TERMINAL} and statically acyclic states), with
 * multi-line {@code lfSelfLoop} continuation, lossless CRLF fast-skip /
 * single-channel hidden pre-scanning, and in-place {@code -> skip} /
 * discarded {@code -> channel(c)} advancement.</p>
 */
final class CodePointLexerRunner {

	/**
	 * Sentinel returned by {@link #matchAndPrepare} when the matched token is
	 * ready for immediate {@link Lexer#emit()} ({@code _type}, {@code _hitEOF},
	 * {@code _token == null}, and {@code _input == input} already finalized).
	 */
	static final int NEEDS_EMIT = -4;

	/**
	 * Sentinel returned by {@link #matchAndPrepare} when the simulator is not
	 * fast-DFA eligible or the mode start state is predicated/cold.
	 */
	static final int FALLBACK_MATCH = -5;

	/**
	 * Sentinel returned by {@link #matchAndPrepare} when {@link Lexer#_hitEOF}
	 * is already set, keeping cold {@link Lexer#emitEOF()} and
	 * {@link Lexer#finishCodePointSlow} out of {@link Lexer#nextToken()}'s
	 * HotSpot {@code InlineSmallCode} budget.
	 */
	static final int HIT_EOF = -6;

	private static final long SPACE_TAB_MASK = (1L << ' ') | (1L << '\t');

	private CodePointLexerRunner() {
	}

	/**
	 * Fast-path entry for {@link Lexer#nextToken()} and
	 * {@link CodePointTokenBatcher} on {@link CodePointCharStream} (zero
	 * {@code try/catch}; exception handling is outlined in
	 * {@link #handleNoViableAltFast}). Pass {@code keepChannel >= 0} to discard
	 * off-channel tokens in place, or {@code -1} to keep all channels.
	 */
	static int matchAndPrepare(@NotNull Lexer recog, @NotNull CodePointCharStream input, int keepChannel) {
		if (recog._hitEOF) {
			return HIT_EOF;
		}
		final LexerATNSimulator interp = recog._interp;
		if (interp.isFastStringReady() && !LexerATNSimulator.debug) {
			final int mode = recog._mode;
			DFAState ds0 = interp.atn.modeToDFA[mode].s0.get();
			if (ds0 == null) {
				return matchPreparedSlow(recog, input, interp, mode, keepChannel);
			}
			recog._token = null;
			recog._channel = Token.DEFAULT_CHANNEL;
			recog._tokenStartCharIndex = input.position;
			recog._tokenStartLine = interp.getLine();
			recog._tokenStartCharPositionInLine = interp.getCharPositionInLine();
			if (recog._text != null) {
				recog._text = null;
			}
			recog._type = Token.INVALID_TYPE;
			int ttype = input.matchFast(recog, interp, keepChannel, ds0);
			if (recog._input == input) {
				if (input.position >= input.size) {
					recog._hitEOF = true;
				}
				int type = recog._type;
				if (type == Token.INVALID_TYPE) {
					recog._type = ttype;
					type = ttype;
				}
				if (type != Lexer.SKIP && type != Lexer.MORE && recog._token == null) {
					return NEEDS_EMIT;
				}
				if (type == Lexer.SKIP && recog._hitEOF && recog._token == null) {
					return HIT_EOF;
				}
			}
			return ttype;
		}
		return FALLBACK_MATCH;
	}

	private static int matchPreparedSlow(@NotNull Lexer recog,
										 @NotNull CodePointCharStream input,
										 @NotNull LexerATNSimulator interp,
										 int mode,
										 int keepChannel)
	{
		// Initialize per-token Lexer fields BEFORE resolveFastStartState so
		// leading lexer semantic predicates observe exact token-start state.
		recog._token = null;
		recog._channel = Token.DEFAULT_CHANNEL;
		recog._tokenStartCharIndex = input.position;
		recog._tokenStartLine = interp.getLine();
		recog._tokenStartCharPositionInLine = interp.getCharPositionInLine();
		if (recog._text != null) {
			recog._text = null;
		}
		recog._type = Token.INVALID_TYPE;
		DFAState ds0 = interp.resolveFastStartState(input, mode);
		if (ds0 == null) {
			return FALLBACK_MATCH;
		}
		return finalizePrepared(recog, input, input.matchFast(recog, interp, keepChannel, ds0));
	}

	private static int finalizePrepared(@NotNull Lexer recog, @NotNull CodePointCharStream input, int ttype) {
		if (recog._input == input) {
			if (input.position >= input.size) {
				recog._hitEOF = true;
			}
			int type = recog._type;
			if (type == Token.INVALID_TYPE) {
				recog._type = ttype;
				type = ttype;
			}
			if (type != Lexer.SKIP && type != Lexer.MORE && recog._token == null) {
				return NEEDS_EMIT;
			}
			if (type == Lexer.SKIP && recog._hitEOF && recog._token == null) {
				return HIT_EOF;
			}
		}
		return ttype;
	}

	private static int handleNoViableAltFast(@NotNull Lexer recog,
											 @NotNull CodePointCharStream input,
											 int startIndex,
											 @NotNull DFAState s,
											 int t,
											 int pos,
											 int curLine,
											 int charPos)
	{
		input.position = pos;
		try {
			return recog._interp.handleFastNoViableAlt(input, recog._mode, startIndex, s, t, curLine, charPos);
		}
		catch (LexerNoViableAltException e) {
			return recog.handleNoViableAlt(e);
		}
	}

	/**
	 * Matches the next token starting at {@code input.position}, returning the
	 * matched token type (used by package-private unit tests).
	 */
	static int match(@NotNull Lexer recog,
					 @NotNull CodePointCharStream input,
					 @NotNull LexerATNSimulator interp,
					 int mode)
	{
		if (mode == recog._mode && interp.isFastDFAEligible() && !LexerATNSimulator.debug) {
			DFAState ds0 = interp.getDFA(mode).s0.get();
			if (ds0 == null) {
				ds0 = interp.resolveFastStartState(input, mode);
			}
			if (ds0 != null) {
				return execBuffered(recog, input, interp, -1, ds0);
			}
		}
		return interp.match(input, mode);
	}

	private static DFAState resolveMiss(@NotNull CodePointCharStream input,
										@NotNull LexerATNSimulator interp,
										int mode,
										@NotNull DFAState ds0,
										@NotNull DFAState s,
										int t,
										int pos,
										int startIndex,
										int curLine,
										int lineStartPos)
	{
		if (t >= 128) {
			LexerMintermEdgeCache cache = LexerMintermEdgeCache.getForRunner(interp, mode, ds0);
			if (cache != null) {
				DFAState target = cache.get(s, t);
				if (target != null) {
					int newPos = target != ATNSimulator.ERROR
						? scanBufferedNonAsciiSelfLoop(cache, input, pos + 1, input.size, target) - 1
						: pos;
					input.position = newPos;
					interp.syncFastState(mode, startIndex, curLine, newPos - lineStartPos);
					return target;
				}
			}
		}
		input.position = pos;
		interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
		if (t == IntStream.EOF && s.isStaticEofError()) {
			return ATNSimulator.ERROR;
		}
		return interp.resolveFastTarget(input, ds0, s, t);
	}

	private static boolean isCleanTokenStart(@NotNull Lexer recog, int pos) {
		return recog._tokenStartCharIndex == pos
			&& recog._channel == Token.DEFAULT_CHANNEL
			&& recog._text == null;
	}

	private static long fastSkipLoFull(@NotNull DFA dfa) {
		long lo = dfa.getFastSkipLoWithLf();
		return dfa.hasFastSkipCrSelfLoops() ? (lo | (1L << '\r')) : lo;
	}

	private static long resolveSkipMask(@NotNull Lexer recog, @NotNull DFA dfa, int t) {
		long skipLo = fastSkipLoFull(dfa);
		return ((skipLo >>> t) & 1L) != 0L && recog.isDefaultSkipEligible() ? skipLo : 0L;
	}

	private static long resolveHiddenMask(@NotNull Lexer recog, @NotNull DFA dfa, int keepChannel, int pos, int t) {
		int hCh = dfa.getFastHiddenChannel();
		if (hCh < 0 || hCh == keepChannel) {
			return 0L;
		}
		long hiddenLo = dfa.getFastHiddenLoWithLf();
		if (dfa.hasFastHiddenCrSelfLoops()) {
			hiddenLo |= (1L << '\r');
		}
		if (((hiddenLo >>> t) & 1L) == 0L
				|| !recog.isFastHiddenChannelEligible()
				|| !isCleanTokenStart(recog, pos)) {
			return 0L;
		}
		return hiddenLo;
	}

	/**
	 * Unified 6-GPR extended leading-skip / single-channel hidden pre-scanner
	 * delegating scanning to {@link CodePointCharStream#scanLeadingMask}
	 * (direct {@code byte[]}/{@code String} scan with fused {@code \r\n}
	 * advancement and zero duplicate {@code codePointAt} calls). Returns the
	 * terminating ASCII code point ({@code >= 0}) on success or {@code -1} on
	 * miss.
	 */
	private static int skipLeadingMask(@NotNull Lexer recog,
									   @NotNull CodePointCharStream input,
									   @NotNull LexerATNSimulator interp,
									   int keepChannel,
									   @NotNull DFAState ds0,
									   int t)
	{
		final int pos = input.position;
		final DFA dfa = interp.atn.modeToDFA[recog._mode];
		long maskLo = ds0.hasFastSkipAny() ? resolveSkipMask(recog, dfa, t) : 0L;
		boolean crFree;
		if (maskLo != 0L) {
			crFree = dfa.isFastSkipCrFree();
		}
		else if (keepChannel >= 0 && (ds0.hasFastHiddenSpaceTabOnly() || ds0.hasFastHiddenAny())) {
			maskLo = resolveHiddenMask(recog, dfa, keepChannel, pos, t);
			if (maskLo == 0L) {
				return -1;
			}
			crFree = dfa.isFastHiddenCrFree();
		}
		else {
			return -1;
		}
		long r = input.scanLeadingMask(pos, maskLo, crFree);
		if (r < 0L) {
			return -1;
		}
		int newPos = (int) (r & 0x0FFFFFFFL);
		int lineDelta = (int) ((r >>> 28) & 0x3FFFL);
		int scanLine = interp.getLine() + lineDelta;
		int scanCharPos = lineDelta == 0
			? (interp.getCharPositionInLine() + (newPos - pos))
			: (int) ((r >>> 42) & 0x3FFFL);
		input.position = newPos;
		recog._tokenStartCharIndex = newPos;
		recog._tokenStartLine = scanLine;
		recog._tokenStartCharPositionInLine = scanCharPos;
		return (int) (r >>> 56);
	}

	private static boolean trySkipInPlace(@NotNull Lexer recog,
										  @NotNull DFAState ds0,
										  @NotNull DFAState acceptState,
										  int keepChannel,
										  int startIndex,
										  int acceptIndex,
										  int limit,
										  int acceptLine,
										  int acceptCharPos)
	{
		if (acceptState.isSingleSkipAccept()) {
			return recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos);
		}
		LexerActionExecutor exec = acceptState.getLexerActionExecutor();
		return keepChannel >= 0 && exec != null && recog.tryFastHiddenSkipAdvance(
			ds0, acceptState, exec, keepChannel, startIndex, acceptIndex, limit, acceptLine, acceptCharPos);
	}

	private static long advanceLineSelfLoopString(@NotNull String data,
												  long posAndLimit,
												  @NotNull DFAState.AsciiSelfLoopSnapshot snap,
												  @NotNull LexerATNSimulator interp,
												  long modeAndStart,
												  int curLine)
	{
		final long lo = snap.lo;
		final long hi = snap.hi;
		final boolean lfLoop = snap.lfSelfLoop;
		final boolean crLoop = snap.crSelfLoop;
		final int limit = (int) (posAndLimit >>> 32);
		int pos = (int) posAndLimit;
		final int origPos = pos;
		int lineStartPos = pos;
		int nextT = data.charAt(pos);
		while (true) {
			if (nextT == '\n') {
				if (!lfLoop) {
					break;
				}
				pos++;
				curLine++;
				lineStartPos = pos;
			}
			else if (nextT == '\r') {
				if (!crLoop) {
					break;
				}
				if (pos + 1 < limit && data.charAt(pos + 1) == '\n') {
					if (!lfLoop) {
						break;
					}
					pos += 2;
				}
				else {
					pos++;
				}
				curLine++;
				lineStartPos = pos;
			}
			else {
				break;
			}
			nextT = IntStream.EOF;
			while (pos < limit) {
				int c = data.charAt(pos);
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					nextT = c;
					break;
				}
				pos++;
			}
		}
		if (pos == origPos) {
			return -1L;
		}
		interp.syncFastState((int) (modeAndStart >>> 32), (int) modeAndStart, curLine, pos - lineStartPos);
		return (((long) nextT) << 32) | (pos & 0xFFFFFFFFL);
	}

	private static int advanceLineSelfLoopBuffered(@NotNull CodePointCharStream input,
												   int pos,
												   @NotNull DFAState.AsciiSelfLoopSnapshot snap,
												   @NotNull LexerATNSimulator interp,
												   long modeAndStart,
												   int curLine)
	{
		final long lo = snap.lo;
		final long hi = snap.hi;
		final boolean lfLoop = snap.lfSelfLoop;
		final boolean crLoop = snap.crSelfLoop;
		final int limit = input.size;
		final int origPos = pos;
		int lineStartPos = pos;
		int nextT = input.codePointAt(pos);
		while (true) {
			if (nextT == '\n') {
				if (!lfLoop) {
					break;
				}
				pos++;
				curLine++;
				lineStartPos = pos;
			}
			else if (nextT == '\r') {
				if (!crLoop) {
					break;
				}
				if (pos + 1 < limit && input.codePointAt(pos + 1) == '\n') {
					if (!lfLoop) {
						break;
					}
					pos += 2;
				}
				else {
					pos++;
				}
				curLine++;
				lineStartPos = pos;
			}
			else {
				break;
			}
			pos = input.scanAsciiSelfLoop(pos, limit, lo, hi);
			nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
		}
		if (pos != origPos) {
			interp.syncFastState((int) (modeAndStart >>> 32), (int) modeAndStart, curLine, pos - lineStartPos);
		}
		return pos;
	}

	/**
	 * Compact single-loop zero-copy BMP {@link String} fast matcher (6 register
	 * arguments on x86-64) with fast-skip and single-channel hidden pre-scanning,
	 * {@link DFAState#getRunnerAsciiSelfLoopSnapshot()} multi-line
	 * {@code lfSelfLoop}/{@code crSelfLoop} scanning, and immediate
	 * {@link DFAState#ACCEPT_TERMINAL} / sealed self-loop exit.
	 */
	static int execString(@NotNull Lexer recog,
						  @NotNull CodePointCharStream input,
						  @NotNull String data,
						  @NotNull LexerATNSimulator interp,
						  int keepChannel,
						  @NotNull DFAState ds0)
	{
		final int mode = recog._mode;
		final int limit = data.length();
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = pos < limit ? data.charAt(pos) : IntStream.EOF;

		if (ds0.hasFastSkipSpaceTabOnly()) {
			if ((t == ' ' || t == '\t') && recog.isDefaultSkipEligible()) {
				int p = pos + 1;
				while (p < limit) {
					int c = data.charAt(p);
					if (c != ' ' && c != '\t') {
						if (c < 128) {
							recog._tokenStartCharIndex = p;
							recog._tokenStartCharPositionInLine = p - lineStartPos;
							pos = p;
							startIndex = p;
							t = c;
						}
						break;
					}
					p++;
				}
			}
		}
		else if ((t & ~63) == 0 && ds0.maySkipExtended(t, keepChannel)) {
			int nextT = skipLeadingMask(recog, input, interp, keepChannel, ds0, t);
			if (nextT >= 0) {
				pos = input.position;
				startIndex = pos;
				curLine = recog._tokenStartLine;
				lineStartPos = pos - recog._tokenStartCharPositionInLine;
				t = nextT;
			}
		}

		while (true) {
			int acceptIndex = pos;
			int acceptLine = curLine;
			int acceptLineStart = lineStartPos;
			DFAState acceptState = ds0.isAcceptState() ? ds0 : null;
			DFAState s = ds0;

			while (true) {
				DFAState target = s.getLexerTarget(t);
				if (target == null) {
					target = resolveMiss(input, interp, mode, ds0, s, t, pos, startIndex, curLine, lineStartPos);
					pos = input.position;
					curLine = interp.getLine();
					lineStartPos = pos - interp.getCharPositionInLine();
				}
				if (target == ATNSimulator.ERROR) {
					break;
				}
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
						if (selfSnap.hasLineSelfLoop() && (nextT == '\n' || nextT == '\r')) {
							long lr = advanceLineSelfLoopString(data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL),
								selfSnap, interp, (((long) mode) << 32) | (startIndex & 0xFFFFFFFFL), curLine);
							if (lr >= 0L) {
								pos = (int) lr;
								nextT = (int) (lr >>> 32);
								curLine = interp.getLine();
								lineStartPos = pos - interp.getCharPositionInLine();
							}
						}
						s = target;
						t = nextT;
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
							if (selfSnap.isSealedExit(nextT)) {
								break;
							}
						}
						continue;
					}
				}
				else if (t != IntStream.EOF) {
					pos++;
					if (t == '\n' || (t == '\r' && (pos >= limit || data.charAt(pos) != '\n'))) {
						curLine++;
						lineStartPos = pos;
					}
				}
				else {
					if (target.isAcceptState()) {
						acceptIndex = pos;
						acceptLine = curLine;
						acceptLineStart = lineStartPos;
						acceptState = target;
					}
					break;
				}

				if (target.isAcceptState()) {
					acceptIndex = pos;
					acceptLine = curLine;
					acceptLineStart = lineStartPos;
					acceptState = target;
					if (target.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
						pos = -1;
						break;
					}
				}
				s = target;
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}

			if (acceptState != null) {
				int acceptCharPos = acceptIndex - acceptLineStart;
				LexerActionExecutor exec = acceptState.getLexerActionExecutor();
				if (exec == null) {
					input.position = acceptIndex;
					interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
					int type = acceptState.getPrediction();
					if (acceptState.isKeywordCheckAccept()) {
						LexerKeywordTable kwTable = LexerKeywordTable.get(interp.atn, mode);
						if (kwTable != null) {
							return kwTable.classify(data, startIndex, acceptIndex);
						}
					}
					return type;
				}
				if (trySkipInPlace(recog, ds0, acceptState, keepChannel, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					if (acceptIndex != pos) {
						pos = acceptIndex;
						t = data.charAt(pos);
					}
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, startIndex, acceptIndex, acceptLine, acceptCharPos, acceptState);
			}

			return handleNoViableAltFast(recog, input, startIndex, s, t, pos, curLine, pos - lineStartPos);
		}
	}

	/**
	 * Unified DFA execution loop shared by all three array-backed
	 * {@link CodePointCharStream} subclasses (8-bit Latin-1 {@code byte[]},
	 * 16-bit BMP {@code char[]}, and 32-bit supplementary {@code int[]}),
	 * with line-safe fast-skip / single-channel hidden pre-scanning and
	 * multi-line {@code lfSelfLoop}/{@code crSelfLoop} continuation.
	 */
	static int execBuffered(@NotNull Lexer recog,
							@NotNull CodePointCharStream input,
							@NotNull LexerATNSimulator interp,
							int keepChannel,
							@NotNull DFAState ds0)
	{
		final int mode = recog._mode;
		final int limit = input.size;
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = pos < limit ? input.codePointAt(pos) : IntStream.EOF;

		if (ds0.hasFastSkipSpaceTabOnly()) {
			if ((t == ' ' || t == '\t') && recog.isDefaultSkipEligible()) {
				int p = input.scanAsciiSelfLoop(pos + 1, limit, SPACE_TAB_MASK, 0L);
				if (p < limit) {
					int c = input.codePointAt(p);
					if (c < 128) {
						recog._tokenStartCharIndex = p;
						recog._tokenStartCharPositionInLine = p - lineStartPos;
						pos = p;
						startIndex = p;
						t = c;
					}
				}
			}
		}
		else if ((t & ~63) == 0 && ds0.maySkipExtended(t, keepChannel)) {
			int nextT = skipLeadingMask(recog, input, interp, keepChannel, ds0, t);
			if (nextT >= 0) {
				pos = input.position;
				startIndex = pos;
				curLine = recog._tokenStartLine;
				lineStartPos = pos - recog._tokenStartCharPositionInLine;
				t = nextT;
			}
		}

		while (true) {
			int acceptIndex = pos;
			int acceptLine = curLine;
			int acceptLineStart = lineStartPos;
			DFAState acceptState = ds0.isAcceptState() ? ds0 : null;
			DFAState s = ds0;

			while (true) {
				DFAState target = s.getLexerTarget(t);
				if (target == null) {
					target = resolveMiss(input, interp, mode, ds0, s, t, pos, startIndex, curLine, lineStartPos);
					pos = input.position;
					curLine = interp.getLine();
					lineStartPos = pos - interp.getCharPositionInLine();
				}
				if (target == ATNSimulator.ERROR) {
					break;
				}
				if (t > '\r') {
					pos++;
					DFAState.AsciiSelfLoopSnapshot selfSnap = target.getRunnerAsciiSelfLoopSnapshot();
					if (selfSnap != null) {
						long lo = selfSnap.lo;
						long hi = selfSnap.hi;
						pos = input.scanAsciiSelfLoop(pos, limit, lo, hi);
						int nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
						if (selfSnap.hasLineSelfLoop() && (nextT == '\n' || nextT == '\r')) {
							int nextPos = advanceLineSelfLoopBuffered(input, pos, selfSnap, interp,
								(((long) mode) << 32) | (startIndex & 0xFFFFFFFFL), curLine);
							if (nextPos != pos) {
								pos = nextPos;
								curLine = interp.getLine();
								lineStartPos = pos - interp.getCharPositionInLine();
								nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
							}
						}
						s = target;
						t = nextT;
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
							if (selfSnap.isSealedExit(nextT)) {
								break;
							}
						}
						continue;
					}
				}
				else if (t != IntStream.EOF) {
					pos++;
					if (t == '\n' || (t == '\r' && (pos >= limit || input.codePointAt(pos) != '\n'))) {
						curLine++;
						lineStartPos = pos;
					}
				}
				else {
					if (target.isAcceptState()) {
						acceptIndex = pos;
						acceptLine = curLine;
						acceptLineStart = lineStartPos;
						acceptState = target;
					}
					break;
				}

				if (target.isAcceptState()) {
					acceptIndex = pos;
					acceptLine = curLine;
					acceptLineStart = lineStartPos;
					acceptState = target;
					if (target.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
						pos = -1;
						break;
					}
				}
				s = target;
				t = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
			}

			if (acceptState != null) {
				int acceptCharPos = acceptIndex - acceptLineStart;
				LexerActionExecutor exec = acceptState.getLexerActionExecutor();
				if (exec == null) {
					input.position = acceptIndex;
					interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
					int type = acceptState.getPrediction();
					if (acceptState.isKeywordCheckAccept()) {
						LexerKeywordTable kwTable = LexerKeywordTable.get(interp.atn, mode);
						if (kwTable != null) {
							return classifyBuffered(kwTable, input, startIndex, acceptIndex);
						}
					}
					return type;
				}
				if (trySkipInPlace(recog, ds0, acceptState, keepChannel, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					if (acceptIndex != pos) {
						pos = acceptIndex;
						t = input.codePointAt(pos);
					}
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, startIndex, acceptIndex, acceptLine, acceptCharPos, acceptState);
			}

			return handleNoViableAltFast(recog, input, startIndex, s, t, pos, curLine, pos - lineStartPos);
		}
	}

	private static int executeAction(@NotNull Lexer recog,
									 @NotNull CodePointCharStream input,
									 int startIndex,
									 int acceptIndex,
									 int acceptLine,
									 int acceptCharPos,
									 @NotNull DFAState acceptState)
	{
		input.position = acceptIndex;
		recog._interp.syncFastState(recog._mode, startIndex, acceptLine, acceptCharPos);
		acceptState.getLexerActionExecutor().execute(recog, input, startIndex);
		return acceptState.getPrediction();
	}

	private static int scanBufferedNonAsciiSelfLoop(@NotNull LexerMintermEdgeCache cache,
													@NotNull CodePointCharStream input,
													int pos,
													int limit,
													@NotNull DFAState s)
	{
		if (input instanceof CodePointCharStream.CodePointStringCharStream) {
			return cache.scanBmpSelfLoop(
				((CodePointCharStream.CodePointStringCharStream) input).str, pos, limit, s);
		}
		if (input instanceof CodePointCharStream.CodePoint8BitCharStream) {
			return cache.scanBytesSelfLoop(
				((CodePointCharStream.CodePoint8BitCharStream) input).byteArray, pos, limit, s);
		}
		if (input instanceof CodePointCharStream.CodePoint16BitCharStream) {
			return cache.scanCharsSelfLoop(
				((CodePointCharStream.CodePoint16BitCharStream) input).charArray, pos, limit, s);
		}
		if (input instanceof CodePointCharStream.CodePoint32BitCharStream) {
			return cache.scanIntsSelfLoop(
				((CodePointCharStream.CodePoint32BitCharStream) input).intArray, pos, limit, s);
		}
		return pos;
	}

	private static int classifyBuffered(@NotNull LexerKeywordTable kwTable,
										@NotNull CodePointCharStream input,
										int startIndex,
										int acceptIndex)
	{
		if (input instanceof CodePointCharStream.CodePoint8BitCharStream) {
			return kwTable.classify(
				((CodePointCharStream.CodePoint8BitCharStream) input).byteArray, startIndex, acceptIndex);
		}
		if (input instanceof CodePointCharStream.CodePoint16BitCharStream) {
			return kwTable.classify(
				((CodePointCharStream.CodePoint16BitCharStream) input).charArray, startIndex, acceptIndex);
		}
		if (input instanceof CodePointCharStream.CodePoint32BitCharStream) {
			return kwTable.classify(
				((CodePointCharStream.CodePoint32BitCharStream) input).intArray, startIndex, acceptIndex);
		}
		if (input instanceof CodePointCharStream.CodePointStringCharStream) {
			return kwTable.classify(
				((CodePointCharStream.CodePointStringCharStream) input).str, startIndex, acceptIndex);
		}
		return kwTable.classify((CharStream) input, startIndex, acceptIndex);
	}
}
