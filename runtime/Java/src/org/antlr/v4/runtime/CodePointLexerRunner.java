/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private fast DFA runner for {@link CodePointCharStream} invoked
 * exclusively from {@link Lexer#nextToken}.
 *
 * <p>Lives in {@code org.antlr.v4.runtime} so it can read the package-private
 * {@code str}/{@code byteArray}/{@code charArray}/{@code intArray},
 * {@code position}, and {@code size} fields of {@link CodePointCharStream}
 * subclasses directly without exposing mutable internal arrays in any
 * {@code public} or {@code protected} API.</p>
 *
 * <p>Uses thin register-resident loops ({@link #execString} for zero-copy BMP
 * {@code String}, {@link #exec8Bit} for Latin-1 {@code byte[]},
 * {@link #exec16Bit} for BMP {@code char[]}, and {@link #exec32Bit} for
 * supplementary {@code int[]}) with immediate {@link DFAState#ACCEPT_TERMINAL}
 * loop exit, direct no-action accept completion, and pre-validated {@code -> skip}
 * fusion.</p>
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

	private CodePointLexerRunner() {
	}

	/**
	 * Fast-path entry for {@link Lexer#nextToken()} on {@link CodePointCharStream}.
	 */
	static int matchAndPrepare(@NotNull Lexer recog, @NotNull CodePointCharStream input) {
		if (recog._hitEOF) {
			return HIT_EOF;
		}
		final LexerATNSimulator interp = recog._interp;
		if (interp.isFastDFAEligible() && !LexerATNSimulator.debug) {
			final int mode = recog._mode;
			DFAState ds0 = interp.atn.modeToDFA[mode].s0.get();
			if (ds0 == null) {
				return matchPreparedSlow(recog, input, interp, mode);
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
			int ttype;
			try {
				ttype = input.matchFast(recog, interp, mode, ds0);
			}
			catch (LexerNoViableAltException e) {
				return recog.handleNoViableAlt(e);
			}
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
			}
			return ttype;
		}
		return FALLBACK_MATCH;
	}

	private static int matchPreparedSlow(@NotNull Lexer recog,
										 @NotNull CodePointCharStream input,
										 @NotNull LexerATNSimulator interp,
										 int mode)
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
		int ttype;
		try {
			ttype = input.matchFast(recog, interp, mode, ds0);
		}
		catch (LexerNoViableAltException e) {
			return recog.handleNoViableAlt(e);
		}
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
		}
		return ttype;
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
		if (interp.isFastDFAEligible() && !LexerATNSimulator.debug) {
			DFAState ds0 = interp.getDFA(mode).s0.get();
			if (ds0 == null) {
				ds0 = interp.resolveFastStartState(input, mode);
			}
			if (ds0 != null) {
				return input.matchFast(recog, interp, mode, ds0);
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

	static int execString(@NotNull Lexer recog,
						  @NotNull CodePointCharStream input,
						  @NotNull String data,
						  @NotNull LexerATNSimulator interp,
						  int mode,
						  @NotNull DFAState ds0)
	{
		final int limit = data.length();
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();

		while (true) {
			int acceptIndex = -1;
			int acceptLine = 0;
			int acceptLineStart = 0;
			DFAState acceptState = null;

			if (ds0.isAcceptState()) {
				acceptIndex = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				acceptState = ds0;
			}

			int t = pos < limit ? data.charAt(pos) : IntStream.EOF;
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
					if (target == s) {
						long lo = s.getAsciiSelfLoopLo();
						long hi = s.getAsciiSelfLoopHi();
						int nextT = IntStream.EOF;
						while (pos < limit) {
							int c = data.charAt(pos);
							if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
								nextT = c;
								break;
							}
							pos++;
						}
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
						}
						t = nextT;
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
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					pos = acceptIndex;
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			input.position = pos;
			return interp.handleFastNoViableAlt(input, mode, startIndex, s, t, curLine, pos - lineStartPos);
		}
	}

	static int exec8Bit(@NotNull Lexer recog,
						@NotNull CodePointCharStream input,
						@NotNull byte[] data,
						@NotNull LexerATNSimulator interp,
						int mode,
						@NotNull DFAState ds0)
	{
		final int limit = input.size;
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();

		while (true) {
			int acceptIndex = -1;
			int acceptLine = 0;
			int acceptLineStart = 0;
			DFAState acceptState = null;

			if (ds0.isAcceptState()) {
				acceptIndex = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				acceptState = ds0;
			}

			int t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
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
					if (target == s) {
						long lo = s.getAsciiSelfLoopLo();
						long hi = s.getAsciiSelfLoopHi();
						int nextT = IntStream.EOF;
						while (pos < limit) {
							int c = data[pos] & 0xFF;
							if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
								nextT = c;
								break;
							}
							pos++;
						}
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
						}
						t = nextT;
						continue;
					}
				}
				else if (t != IntStream.EOF) {
					pos++;
					if (t == '\n' || (t == '\r' && (pos >= limit || (data[pos] & 0xFF) != '\n'))) {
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
						break;
					}
				}

				s = target;
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}

			if (acceptState != null) {
				int acceptCharPos = acceptIndex - acceptLineStart;
				LexerActionExecutor exec = acceptState.getLexerActionExecutor();
				if (exec == null) {
					input.position = acceptIndex;
					interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
					return acceptState.getPrediction();
				}
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					pos = acceptIndex;
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			input.position = pos;
			return interp.handleFastNoViableAlt(input, mode, startIndex, s, t, curLine, pos - lineStartPos);
		}
	}

	static int exec16Bit(@NotNull Lexer recog,
						 @NotNull CodePointCharStream input,
						 @NotNull char[] data,
						 @NotNull LexerATNSimulator interp,
						 int mode,
						 @NotNull DFAState ds0)
	{
		final int limit = input.size;
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();

		while (true) {
			int acceptIndex = -1;
			int acceptLine = 0;
			int acceptLineStart = 0;
			DFAState acceptState = null;

			if (ds0.isAcceptState()) {
				acceptIndex = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				acceptState = ds0;
			}

			int t = pos < limit ? data[pos] : IntStream.EOF;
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
					if (target == s) {
						long lo = s.getAsciiSelfLoopLo();
						long hi = s.getAsciiSelfLoopHi();
						int nextT = IntStream.EOF;
						while (pos < limit) {
							int c = data[pos];
							if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
								nextT = c;
								break;
							}
							pos++;
						}
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
						}
						t = nextT;
						continue;
					}
				}
				else if (t != IntStream.EOF) {
					pos++;
					if (t == '\n' || (t == '\r' && (pos >= limit || data[pos] != '\n'))) {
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
						break;
					}
				}

				s = target;
				t = pos < limit ? data[pos] : IntStream.EOF;
			}

			if (acceptState != null) {
				int acceptCharPos = acceptIndex - acceptLineStart;
				LexerActionExecutor exec = acceptState.getLexerActionExecutor();
				if (exec == null) {
					input.position = acceptIndex;
					interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
					return acceptState.getPrediction();
				}
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					pos = acceptIndex;
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			input.position = pos;
			return interp.handleFastNoViableAlt(input, mode, startIndex, s, t, curLine, pos - lineStartPos);
		}
	}

	static int exec32Bit(@NotNull Lexer recog,
						 @NotNull CodePointCharStream input,
						 @NotNull int[] data,
						 @NotNull LexerATNSimulator interp,
						 int mode,
						 @NotNull DFAState ds0)
	{
		final int limit = input.size;
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();

		while (true) {
			int acceptIndex = -1;
			int acceptLine = 0;
			int acceptLineStart = 0;
			DFAState acceptState = null;

			if (ds0.isAcceptState()) {
				acceptIndex = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				acceptState = ds0;
			}

			int t = pos < limit ? data[pos] : IntStream.EOF;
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
					if (target == s) {
						long lo = s.getAsciiSelfLoopLo();
						long hi = s.getAsciiSelfLoopHi();
						int nextT = IntStream.EOF;
						while (pos < limit) {
							int c = data[pos];
							if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
								nextT = c;
								break;
							}
							pos++;
						}
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
						}
						t = nextT;
						continue;
					}
				}
				else if (t != IntStream.EOF) {
					pos++;
					if (t == '\n' || (t == '\r' && (pos >= limit || data[pos] != '\n'))) {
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
						break;
					}
				}

				s = target;
				t = pos < limit ? data[pos] : IntStream.EOF;
			}

			if (acceptState != null) {
				int acceptCharPos = acceptIndex - acceptLineStart;
				LexerActionExecutor exec = acceptState.getLexerActionExecutor();
				if (exec == null) {
					input.position = acceptIndex;
					interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
					return acceptState.getPrediction();
				}
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					pos = acceptIndex;
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			input.position = pos;
			return interp.handleFastNoViableAlt(input, mode, startIndex, s, t, curLine, pos - lineStartPos);
		}
	}

	private static int executeAction(@NotNull Lexer recog,
									 @NotNull CodePointCharStream input,
									 @NotNull LexerATNSimulator interp,
									 int mode,
									 int startIndex,
									 int acceptIndex,
									 int acceptLine,
									 int acceptCharPos,
									 @NotNull DFAState acceptState,
									 @NotNull LexerActionExecutor exec)
	{
		input.position = acceptIndex;
		interp.syncFastState(mode, startIndex, acceptLine, acceptCharPos);
		exec.execute(recog, input, startIndex);
		return acceptState.getPrediction();
	}
}
