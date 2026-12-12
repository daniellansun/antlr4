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
 * Package-private fast DFA runner for {@link CodePointCharStream} invoked from
 * {@link Lexer#nextToken} and packed {@link TokenList} batch fetching.
 *
 * <p>Uses a compact monomorphic zero-copy {@link #execString} loop for BMP
 * {@link String} streams and a unified {@link #execBuffered} loop for all
 * array-backed {@link CodePointCharStream} subclasses, with zero volatile loads
 * during static precomputed ASCII self-loops, immediate
 * {@link DFAState#ACCEPT_TERMINAL} and statically sealed self-loop exit, fused
 * {@code -> skip} advancement, and a cold-outlined Verbatim++ dead-horizon
 * rollback guard checked strictly on {@link ATNSimulator#ERROR} rollbacks.</p>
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

	private static final int DEAD_HORIZON_THRESHOLD = 64;

	private CodePointLexerRunner() {
	}

	/**
	 * Fast-path entry for {@link Lexer#nextToken()} on {@link CodePointCharStream}
	 * (zero {@code try/catch}; exception handling is outlined in
	 * {@link #handleNoViableAltFast}). Pre-scans statically verified ASCII
	 * {@code -> skip} whitespace runs before initializing token-start metadata.
	 */
	static int matchAndPrepare(@NotNull Lexer recog, @NotNull CodePointCharStream input) {
		if (recog._hitEOF) {
			return HIT_EOF;
		}
		final LexerATNSimulator interp = recog._interp;
		if (interp.isFastStringReady() && !LexerATNSimulator.debug) {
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
			int ttype = input.matchFast(recog, interp, mode, ds0);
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
		return finalizePrepared(recog, input, input.matchFast(recog, interp, mode, ds0));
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
		}
		return ttype;
	}

	private static int handleNoViableAltFast(@NotNull Lexer recog,
											 @NotNull CodePointCharStream input,
											 @NotNull LexerATNSimulator interp,
											 int mode,
											 @NotNull DFAState ds0,
											 int startIndex,
											 @NotNull DFAState s,
											 int t,
											 int pos,
											 int curLine,
											 int charPos)
	{
		if (pos - startIndex >= DEAD_HORIZON_THRESHOLD) {
			recordDeadRollback(input, interp, mode, ds0, startIndex, pos);
		}
		input.position = pos;
		try {
			return interp.handleFastNoViableAlt(input, mode, startIndex, s, t, curLine, charPos);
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
		if (interp.isFastDFAEligible() && !LexerATNSimulator.debug) {
			DFAState ds0 = interp.getDFA(mode).s0.get();
			if (ds0 == null) {
				ds0 = interp.resolveFastStartState(input, mode);
			}
			if (ds0 != null) {
				return execBuffered(recog, input, interp, mode, ds0);
			}
		}
		return interp.match(input, mode);
	}

	/**
	 * Dead-horizon-aware fast path invoked from {@link Lexer} fallback once
	 * a Verbatim++ rollback horizon has been recorded on the current stream.
	 */
	static int matchBuffered(@NotNull Lexer recog,
							 @NotNull CodePointCharStream input,
							 @NotNull LexerATNSimulator interp,
							 int mode)
	{
		DFAState ds0 = interp.atn.modeToDFA[mode].s0.get();
		if (ds0 == null) {
			ds0 = interp.resolveFastStartState(input, mode);
		}
		if (ds0 != null) {
			return execBuffered(recog, input, interp, mode, ds0);
		}
		return interp.match(input, mode);
	}

	/**
	 * Direct-to-SoA token production for standard {@link Lexer} instances
	 * (unoverridden {@code nextToken}/{@code emit}, {@link CommonTokenFactory#DEFAULT},
	 * {@link CodePointCharStream} input), appending packed 16-byte token
	 * metadata directly into {@code sink} without allocating {@link CommonToken}
	 * objects until observed.
	 *
	 * @return the matched token type ({@link Token#EOF} once EOF is appended)
	 */
	static int appendPackedNextToken(@NotNull Lexer recog,
									 @NotNull TokenList sink,
									 boolean discardOffChannel,
									 int targetChannel)
	{
		final CharStream rawInput = recog._input;
		if (!(rawInput instanceof CodePointCharStream)) {
			return appendObjectFallback(recog, sink, discardOffChannel, targetChannel);
		}
		final CodePointCharStream input = (CodePointCharStream) rawInput;
		while (true) {
			int res = matchAndPrepare(recog, input);
			if (res == NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (discardOffChannel && type != Token.EOF && ch != targetChannel) {
					continue;
				}
				sink.appendPacked(recog._tokenFactorySourcePair, type, ch,
					recog._tokenStartCharIndex, input.position - 1,
					recog._tokenStartLine, recog._tokenStartCharPositionInLine,
					recog._text);
				return type;
			}
			if (res == HIT_EOF) {
				int pos = input.position;
				sink.appendPacked(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine(), null);
				return Token.EOF;
			}
			Token t = recog.finishCodePointSlowForPacked(input, res);
			int type = t.getType();
			if (discardOffChannel && type != Token.EOF && t.getChannel() != targetChannel) {
				continue;
			}
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(sink.size);
			}
			sink.appendFast(t);
			return type;
		}
	}

	/**
	 * Direct frontier token production for {@link CommonTokenStream} when the
	 * source is a standard {@link Lexer}: constructs immediately-observed
	 * on-channel (or {@link Token#EOF}) {@link CommonToken}s directly without
	 * intermediate {@code metaA}/{@code metaB} packing or {@link Lexer#emit()}
	 * virtual dispatch, while off-channel tokens are either discarded in-register
	 * ({@code discardOffChannel == true}) or packed as 16-byte SoA metadata
	 * without allocating a {@link CommonToken} object.
	 */
	@NotNull
	static Token nextOnChannelFrontier(@NotNull Lexer recog,
									   @NotNull TokenList sink,
									   int targetChannel,
									   boolean discardOffChannel)
	{
		final CharStream rawInput = recog._input;
		if (!(rawInput instanceof CodePointCharStream)) {
			return nextOnChannelObjectFallback(recog, sink, targetChannel, discardOffChannel);
		}
		final CodePointCharStream input = (CodePointCharStream) rawInput;
		while (true) {
			int res = matchAndPrepare(recog, input);
			if (res == NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (ch == targetChannel || type == Token.EOF) {
					CommonToken ct = new CommonToken(recog._tokenFactorySourcePair, type, ch,
						recog._tokenStartCharIndex, input.position - 1,
						recog._tokenStartLine, recog._tokenStartCharPositionInLine);
					if (recog._text != null) {
						ct.text = recog._text;
					}
					ct.index = sink.size;
					sink.appendFast(ct);
					return ct;
				}
				if (discardOffChannel) {
					continue;
				}
				sink.appendPacked(recog._tokenFactorySourcePair, type, ch,
					recog._tokenStartCharIndex, input.position - 1,
					recog._tokenStartLine, recog._tokenStartCharPositionInLine,
					recog._text);
				continue;
			}
			if (res == HIT_EOF) {
				int pos = input.position;
				CommonToken eof = new CommonToken(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine());
				eof.index = sink.size;
				sink.appendFast(eof);
				return eof;
			}
			Token t = recog.finishCodePointSlowForPacked(input, res);
			int type = t.getType();
			int ch = t.getChannel();
			if (discardOffChannel && type != Token.EOF && ch != targetChannel) {
				continue;
			}
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(sink.size);
			}
			sink.appendFast(t);
			if (ch == targetChannel || type == Token.EOF) {
				return t;
			}
		}
	}

	@NotNull
	private static Token nextOnChannelObjectFallback(@NotNull Lexer recog,
													 @NotNull TokenList sink,
													 int targetChannel,
													 boolean discardOffChannel)
	{
		while (true) {
			Token t = recog.nextToken();
			int type = t.getType();
			int ch = t.getChannel();
			if (discardOffChannel && type != Token.EOF && ch != targetChannel) {
				continue;
			}
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(sink.size);
			}
			sink.appendFast(t);
			if (ch == targetChannel || type == Token.EOF) {
				return t;
			}
		}
	}

	private static int appendObjectFallback(@NotNull Lexer recog,
											@NotNull TokenList sink,
											boolean discardOffChannel,
											int targetChannel)
	{
		while (true) {
			Token t = recog.nextToken();
			int type = t.getType();
			if (discardOffChannel && type != Token.EOF && t.getChannel() != targetChannel) {
				continue;
			}
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(sink.size);
			}
			sink.appendFast(t);
			return type;
		}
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

	/**
	 * Cold Verbatim++ rollback recorder invoked strictly after an actual
	 * {@code >= 64}-character maximal-munch rollback (zero cost on valid source
	 * files). Walks cached deterministic, predicate-free DFA edges from
	 * {@code startIndex} to {@code failPos} and records the dead non-accept
	 * self-loop horizon.
	 */
	private static void recordDeadRollback(@NotNull CodePointCharStream input,
										   @NotNull LexerATNSimulator interp,
										   int mode,
										   @NotNull DFAState ds0,
										   int startIndex,
										   int failPos)
	{
		final int limit = Math.min(failPos, input.size);
		DFAState s = ds0;
		DFAState deadState = null;
		int deadStart = -1;
		int p = startIndex;
		while (p < limit) {
			if (s.configs != null && s.configs.hasSemanticContext()) {
				return;
			}
			int c = input.codePointAt(p);
			DFAState target = s.getLexerTarget(c);
			if (target == null) {
				return;
			}
			if (target == ATNSimulator.ERROR) {
				break;
			}
			p++;
			if (target.isAcceptState()) {
				deadState = null;
				deadStart = -1;
			}
			else if (target.hasAsciiSelfLoop()) {
				if (target.configs != null && target.configs.hasSemanticContext()) {
					return;
				}
				if (deadState == null && limit - p >= DEAD_HORIZON_THRESHOLD) {
					deadState = target;
					deadStart = p;
				}
				p = input.scanAsciiSelfLoop(p, limit, target.getAsciiSelfLoopLo(), target.getAsciiSelfLoopHi());
			}
			s = target;
		}
		if (deadState != null && p - deadStart >= DEAD_HORIZON_THRESHOLD) {
			interp.recordDeadHorizon(input, mode, deadState.stateNumber, deadStart, p);
		}
	}

	/**
	 * Compact single-loop zero-copy BMP {@link String} fast matcher with
	 * statically precomputed {@link org.antlr.v4.runtime.dfa.DFA#getFastSkipLo()}
	 * whitespace pre-scanning, zero volatile reads on statically precomputed ASCII
	 * self-loops, immediate {@link DFAState#ACCEPT_TERMINAL} and sealed
	 * self-loop exit, and cold-outlined Verbatim++ rollback guarding.
	 */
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
		int t = pos < limit ? data.charAt(pos) : IntStream.EOF;

		if ((t == ' ' || t == '\t') && recog.isDefaultSkipEligible()) {
			long skipLo = interp.atn.modeToDFA[mode].getFastSkipLo();
			if (((skipLo >>> t) & 1L) != 0L) {
				int p = pos + 1;
				while (p < limit) {
					int c = data.charAt(p);
					if (c >= 64 || ((skipLo >>> c) & 1L) == 0L) {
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
					if (acceptState != null && pos - acceptIndex >= DEAD_HORIZON_THRESHOLD) {
						recordDeadRollback(input, interp, mode, ds0, startIndex, pos);
					}
					break;
				}
				if (t > '\r') {
					pos++;
					if (target.hasAsciiSelfLoop()) {
						long lo = target.getAsciiSelfLoopLo();
						long hi = target.getAsciiSelfLoopHi();
						int nextT = IntStream.EOF;
						while (pos < limit) {
							int c = data.charAt(pos);
							if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
								nextT = c;
								break;
							}
							pos++;
						}
						s = target;
						t = nextT;
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
							if (target.isSealedAsciiExit(nextT)) {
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
					else if (acceptState != null && pos - acceptIndex >= DEAD_HORIZON_THRESHOLD) {
						recordDeadRollback(input, interp, mode, ds0, startIndex, pos);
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
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					if (acceptIndex != pos) {
						pos = acceptIndex;
						t = pos < limit ? data.charAt(pos) : IntStream.EOF;
					}
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			return handleNoViableAltFast(recog, input, interp, mode, ds0, startIndex, s, t, pos, curLine, pos - lineStartPos);
		}
	}

	/**
	 * Unified DFA execution loop shared by all three array-backed
	 * {@link CodePointCharStream} subclasses (8-bit Latin-1 {@code byte[]},
	 * 16-bit BMP {@code char[]}, and 32-bit supplementary {@code int[]}),
	 * replacing three copy-pasted loops with one implementation over
	 * {@link CodePointCharStream#codePointAt} and
	 * {@link CodePointCharStream#scanAsciiSelfLoop}.
	 */
	static int execBuffered(@NotNull Lexer recog,
							@NotNull CodePointCharStream input,
							@NotNull LexerATNSimulator interp,
							int mode,
							@NotNull DFAState ds0)
	{
		final int limit = input.size;
		final boolean ds0Accept = ds0.isAcceptState();
		boolean hasDead = interp.hasDeadHorizonState();
		int pos = input.position;
		int startIndex = pos;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = pos < limit ? input.codePointAt(pos) : IntStream.EOF;

		while (true) {
			int acceptIndex = -1;
			int acceptLine = 0;
			int acceptLineStart = 0;
			DFAState acceptState = null;
			if (ds0Accept) {
				acceptIndex = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				acceptState = ds0;
			}
			DFAState s = ds0;

			while (true) {
				DFAState target = s.getLexerTarget(t);
				if (target == null) {
					input.position = pos;
					interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
					target = interp.resolveFastTarget(input, ds0, s, t);
					pos = input.position;
					curLine = interp.getLine();
					lineStartPos = pos - interp.getCharPositionInLine();
				}
				if (target == ATNSimulator.ERROR) {
					break;
				}
				if (t > '\r') {
					pos++;
					if (target.hasAsciiSelfLoop()) {
						if (hasDead && !target.isAcceptState()
							&& interp.isDeadHorizon(input, mode, target.stateNumber, pos)) {
							break;
						}
						pos = input.scanAsciiSelfLoop(pos, limit, target.getAsciiSelfLoopLo(), target.getAsciiSelfLoopHi());
						int nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
						s = target;
						t = nextT;
						if (target.isAcceptState()) {
							acceptIndex = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
							acceptState = target;
							if (target.isSealedAsciiExit(nextT)) {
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
						break;
					}
				}
				s = target;
				t = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
			}

			if (acceptState != null) {
				if (pos - acceptIndex >= DEAD_HORIZON_THRESHOLD) {
					recordDeadRollback(input, interp, mode, ds0, startIndex, pos);
					hasDead = interp.hasDeadHorizonState();
				}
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
					t = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			return handleNoViableAltFast(recog, input, interp, mode, ds0, startIndex, s, t, pos, curLine, pos - lineStartPos);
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
