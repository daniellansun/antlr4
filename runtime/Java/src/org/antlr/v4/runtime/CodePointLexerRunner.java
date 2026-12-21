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
		input.position = pos;
		interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
		return interp.resolveFastTarget(input, ds0, s, t);
	}

	private static boolean isCleanTokenStart(@NotNull Lexer recog, int pos) {
		return recog._tokenStartCharIndex == pos
			&& recog._channel == Token.DEFAULT_CHANNEL
			&& recog._text == null;
	}

	private static boolean isBufferedLineBreak(@NotNull CodePointCharStream input, int limit, int nextIdx, int ch) {
		return ch == '\n' || (ch == '\r' && (nextIdx >= limit || input.codePointAt(nextIdx) != '\n'));
	}

	private static boolean commitLeadingSkip(@NotNull Lexer recog,
											 @NotNull CodePointCharStream input,
											 int p,
											 int scanLine,
											 int scanLineStart)
	{
		input.position = p;
		recog._tokenStartCharIndex = p;
		recog._tokenStartLine = scanLine;
		recog._tokenStartCharPositionInLine = p - scanLineStart;
		return true;
	}

	private static long resolveSkipMask(@NotNull Lexer recog, @NotNull DFA dfa, int t) {
		if (!recog.isDefaultSkipEligible()) {
			return 0L;
		}
		long skipLo = dfa.getFastSkipLoWithLf();
		if (dfa.hasFastSkipCrSelfLoops()) {
			skipLo |= (1L << '\r');
		}
		return ((skipLo >>> t) & 1L) != 0L ? skipLo : 0L;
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
	 * Outlined extended leading-skip / single-channel hidden pre-scanner for
	 * BMP {@link String} streams, keeping {@link #execString} compact for
	 * HotSpot C2 register allocation while executing the leading whitespace
	 * loop flat with minimal nested helper depth.
	 */
	private static boolean skipLeadingExtendedString(@NotNull Lexer recog,
													 @NotNull CodePointCharStream input,
													 @NotNull String data,
													 @NotNull LexerATNSimulator interp,
													 int keepChannel,
													 @NotNull DFAState ds0,
													 int pos,
													 int t,
													 int curLine,
													 int lineStartPos)
	{
		DFA dfa = interp.atn.modeToDFA[recog._mode];
		if (ds0.hasFastSkipAny()) {
			long skipLo = dfa.getFastSkipLoWithLf();
			boolean crFree = dfa.isFastSkipCrFree();
			if (!crFree && dfa.hasFastSkipCrSelfLoops()) {
				skipLo |= (1L << '\r');
			}
			if (((skipLo >>> t) & 1L) != 0L && recog.isDefaultSkipEligible()) {
				return scanLeadingStringRun(recog, input, data, pos, t, curLine, lineStartPos, skipLo, crFree);
			}
		}
		if (keepChannel >= 0 && (ds0.hasFastHiddenSpaceTabOnly() || ds0.hasFastHiddenAny())) {
			long maskLo = resolveHiddenMask(recog, dfa, keepChannel, pos, t);
			if (maskLo != 0L) {
				return scanLeadingStringRun(recog, input, data, pos, t, curLine, lineStartPos, maskLo, dfa.isFastHiddenCrFree());
			}
		}
		return false;
	}

	private static boolean scanLeadingStringRun(@NotNull Lexer recog,
												@NotNull CodePointCharStream input,
												@NotNull String data,
												int pos,
												int t,
												int curLine,
												int lineStartPos,
												long maskLo,
												boolean crFree)
	{
		final int limit = data.length();
		int scanLine = curLine;
		int scanLineStart = lineStartPos;
		if (t == '\n' || (t == '\r' && (pos + 1 >= limit || data.charAt(pos + 1) != '\n'))) {
			scanLine++;
			scanLineStart = pos + 1;
		}
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c < 128 && (c != '\r' || crFree)) {
					input.position = p;
					recog._tokenStartCharIndex = p;
					recog._tokenStartLine = scanLine;
					recog._tokenStartCharPositionInLine = p - scanLineStart;
					return true;
				}
				return false;
			}
			if (c == '\n' || (c == '\r' && (p + 1 >= limit || data.charAt(p + 1) != '\n'))) {
				scanLine++;
				scanLineStart = p + 1;
			}
			p++;
		}
		return false;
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

	private static long advanceLfSelfLoopString(@NotNull String data,
												int limit,
												int pos,
												@NotNull DFAState.AsciiSelfLoopSnapshot snap,
												@NotNull LexerATNSimulator interp,
												int mode,
												int startIndex,
												int curLine)
	{
		long lo = snap.lo;
		long hi = snap.hi;
		int lineStartPos;
		int nextT;
		do {
			pos++;
			curLine++;
			lineStartPos = pos;
			nextT = IntStream.EOF;
			while (pos < limit) {
				int c = data.charAt(pos);
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					nextT = c;
					break;
				}
				pos++;
			}
		} while (nextT == '\n');
		interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
		return (((long) nextT) << 32) | (pos & 0xFFFFFFFFL);
	}

	private static int advanceLfSelfLoopBuffered(@NotNull CodePointCharStream input,
												 int limit,
												 int pos,
												 long lo,
												 long hi,
												 @NotNull LexerATNSimulator interp,
												 int mode,
												 int startIndex,
												 int curLine)
	{
		int lineStartPos;
		int nextT;
		do {
			pos++;
			curLine++;
			lineStartPos = pos;
			pos = input.scanAsciiSelfLoop(pos, limit, lo, hi);
			nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
		} while (nextT == '\n');
		interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
		return pos;
	}

	private static boolean scanLeadingBufferedRun(@NotNull Lexer recog,
												  @NotNull CodePointCharStream input,
												  int limit,
												  int pos,
												  int t,
												  int curLine,
												  int lineStartPos,
												  long maskLo,
												  boolean crFree)
	{
		if (crFree && maskLo == SPACE_TAB_MASK) {
			int p = input.scanAsciiSelfLoop(pos + 1, limit, SPACE_TAB_MASK, 0L);
			return p < limit && input.codePointAt(p) < 128
				&& commitLeadingSkip(recog, input, p, curLine, lineStartPos);
		}
		int scanLine = curLine;
		int scanLineStart = lineStartPos;
		if (t < ' ' && isBufferedLineBreak(input, limit, pos + 1, t)) {
			scanLine++;
			scanLineStart = pos + 1;
		}
		int p = pos + 1;
		while (p < limit) {
			int c = input.codePointAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				return c < 128 && (c != '\r' || crFree)
					&& commitLeadingSkip(recog, input, p, scanLine, scanLineStart);
			}
			if (c < ' ' && isBufferedLineBreak(input, limit, p + 1, c)) {
				scanLine++;
				scanLineStart = p + 1;
			}
			p++;
		}
		return false;
	}

	private static boolean skipLeadingBuffered(@NotNull Lexer recog,
											   @NotNull CodePointCharStream input,
											   @NotNull LexerATNSimulator interp,
											   int keepChannel,
											   @NotNull DFAState ds0,
											   int pos,
											   int t,
											   int curLine,
											   int lineStartPos)
	{
		DFA dfa = interp.atn.modeToDFA[recog._mode];
		long maskLo = ds0.hasFastSkipAny() ? resolveSkipMask(recog, dfa, t) : 0L;
		if (maskLo != 0L) {
			return scanLeadingBufferedRun(recog, input, input.size, pos, t, curLine, lineStartPos, maskLo, dfa.isFastSkipCrFree());
		}
		if (keepChannel >= 0 && (ds0.hasFastHiddenSpaceTabOnly() || ds0.hasFastHiddenAny())) {
			maskLo = resolveHiddenMask(recog, dfa, keepChannel, pos, t);
			if (maskLo != 0L) {
				return scanLeadingBufferedRun(recog, input, input.size, pos, t, curLine, lineStartPos, maskLo, dfa.isFastHiddenCrFree());
			}
		}
		return false;
	}

	/**
	 * Compact single-loop zero-copy BMP {@link String} fast matcher (6 register
	 * arguments on x86-64) with fast-skip and single-channel hidden pre-scanning,
	 * {@link DFAState#getRunnerAsciiSelfLoopSnapshot()} multi-line
	 * {@code lfSelfLoop} scanning, and immediate {@link DFAState#ACCEPT_TERMINAL}
	 * / sealed self-loop exit.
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
		else if ((t & ~63) == 0 && ds0.maySkipExtended(t, keepChannel)
			&& skipLeadingExtendedString(recog, input, data, interp, keepChannel, ds0, pos, t, curLine, lineStartPos)) {
			pos = input.position;
			startIndex = pos;
			curLine = recog._tokenStartLine;
			lineStartPos = pos - recog._tokenStartCharPositionInLine;
			t = data.charAt(pos);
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
						if (selfSnap.lfSelfLoop && nextT == '\n') {
							long lf = advanceLfSelfLoopString(data, limit, pos, selfSnap, interp, mode, startIndex, curLine);
							pos = (int) lf;
							nextT = (int) (lf >>> 32);
							curLine = interp.getLine();
							lineStartPos = pos - interp.getCharPositionInLine();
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
					return acceptState.getPrediction();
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
	 * multi-line {@code lfSelfLoop} continuation.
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
		else if ((t & ~63) == 0 && ds0.maySkipExtended(t, keepChannel)
			&& skipLeadingBuffered(recog, input, interp, keepChannel, ds0, pos, t, curLine, lineStartPos)) {
			pos = input.position;
			startIndex = pos;
			curLine = recog._tokenStartLine;
			lineStartPos = pos - recog._tokenStartCharPositionInLine;
			t = input.codePointAt(pos);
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
						if (selfSnap.lfSelfLoop && nextT == '\n') {
							pos = advanceLfSelfLoopBuffered(input, limit, pos, lo, hi, interp, mode, startIndex, curLine);
							curLine = interp.getLine();
							lineStartPos = pos - interp.getCharPositionInLine();
							nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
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
					return acceptState.getPrediction();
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
}
