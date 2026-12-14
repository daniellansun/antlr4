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
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private fast DFA runner for {@link CodePointCharStream} invoked from
 * {@link Lexer#nextToken} and packed {@link TokenList} batch fetching.
 *
 * <p>Uses a compact monomorphic zero-copy {@link #execString} loop for BMP
 * {@link String} streams and a unified {@link #execBuffered} loop for all
 * array-backed {@link CodePointCharStream} subclasses, loading each state's
 * immutable {@link DFAState.AsciiSelfLoopSnapshot} once on state entry (zero
 * volatile reads inside character loops), with immediate
 * {@link DFAState#ACCEPT_TERMINAL} and statically sealed self-loop exit and
 * fused {@code -> skip} advancement.</p>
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
											 int startIndex,
											 @NotNull DFAState s,
											 int t,
											 int pos,
											 int curLine,
											 int charPos)
	{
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
				if (recog._input != input) {
					return appendObjectFallback(recog, sink, true, targetChannel);
				}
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
	 * source is a standard {@link Lexer}: handles the common first-token
	 * on-channel (or {@link Token#EOF}) hit without loop backedges or
	 * {@link TokenList#appendPacked} calls so HotSpot C2 inlines the single-hop
	 * fast path directly into {@code CommonTokenStream.advanceNonEOF}, while
	 * delegating off-channel runs, {@link #HIT_EOF}, and slow actions to
	 * {@link #nextOnChannelFrontierLoop}.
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
		}
		return nextOnChannelFrontierLoop(recog, input, sink, targetChannel, discardOffChannel, res);
	}

	/**
	 * Outlined off-channel packing loop and cold fallback tail ({@code > 325 B}
	 * HotSpot {@code FreqInlineSize}) so {@link TokenList#appendPacked} compiles
	 * inline inside a dedicated Tier-4 loop without bloating
	 * {@code CommonTokenStream.advanceNonEOF}.
	 */
	@NotNull
	private static Token nextOnChannelFrontierLoop(@NotNull Lexer recog,
												   @NotNull CodePointCharStream input,
												   @NotNull TokenList sink,
												   int targetChannel,
												   boolean discardOffChannel,
												   int res)
	{
		while (true) {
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
				if (!discardOffChannel) {
					sink.appendPacked(recog._tokenFactorySourcePair, type, ch,
						recog._tokenStartCharIndex, input.position - 1,
						recog._tokenStartLine, recog._tokenStartCharPositionInLine,
						recog._text);
				}
			}
			else if (res == HIT_EOF) {
				int pos = input.position;
				CommonToken eof = new CommonToken(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine());
				eof.index = sink.size;
				sink.appendFast(eof);
				return eof;
			}
			else {
				Token t = recog.finishCodePointSlowForPacked(input, res);
				int type = t.getType();
				int ch = t.getChannel();
				if (!discardOffChannel || type == Token.EOF || ch == targetChannel) {
					if (t instanceof WritableToken) {
						((WritableToken) t).setTokenIndex(sink.size);
					}
					sink.appendFast(t);
					if (ch == targetChannel || type == Token.EOF) {
						return t;
					}
					if (recog._input != input) {
						return nextOnChannelObjectFallback(recog, sink, targetChannel, false);
					}
				}
				else if (recog._input != input) {
					return nextOnChannelObjectFallback(recog, sink, targetChannel, true);
				}
			}
			res = matchAndPrepare(recog, input);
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
	 * Single shared snapshot loader used by both {@link #execString} and
	 * {@link #execBuffered}: performs one volatile load on state entry and
	 * returns the immutable {@link DFAState.AsciiSelfLoopSnapshot} iff at least
	 * one materialized ASCII self-loop bit is set, or {@code null} otherwise.
	 */
	@Nullable
	private static DFAState.AsciiSelfLoopSnapshot loadActiveAsciiSelfLoop(@NotNull DFAState state) {
		return state.getActiveAsciiSelfLoopSnapshot();
	}

	private static boolean skipLeadingWhitespace(@NotNull Lexer recog,
												 @NotNull CodePointCharStream input,
												 @NotNull LexerATNSimulator interp,
												 int mode,
												 @NotNull String data,
												 int limit,
												 int pos,
												 int t,
												 int curLine,
												 int lineStartPos)
	{
		if (t < 0 || t >= 64 || !recog.isDefaultSkipEligible()) {
			return false;
		}
		long skipLo = interp.atn.modeToDFA[mode].getFastSkipLoWithLf();
		if (((skipLo >>> t) & 1L) == 0L) {
			return false;
		}
		int scanLine = curLine;
		int scanLineStart = lineStartPos;
		if (t == '\n') {
			scanLine++;
			scanLineStart = pos + 1;
		}
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c >= 64 || ((skipLo >>> c) & 1L) == 0L) {
				if (c < 128 && c != '\r') {
					input.position = p;
					recog._tokenStartCharIndex = p;
					recog._tokenStartLine = scanLine;
					recog._tokenStartCharPositionInLine = p - scanLineStart;
					return true;
				}
				break;
			}
			if (c == '\n') {
				scanLine++;
				scanLineStart = p + 1;
			}
			p++;
		}
		return false;
	}

	/**
	 * Compact single-loop zero-copy BMP {@link String} fast matcher with
	 * {@link DFAState#hasFastSkipSpaceTabOnly()} / {@link DFAState#hasFastSkipAny()}
	 * whitespace pre-scanning, single-snapshot ASCII self-loop scanning (zero
	 * volatile reads inside the character loop), and immediate
	 * {@link DFAState#ACCEPT_TERMINAL} / sealed self-loop exit.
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
		else if (ds0.hasFastSkipAny()
			&& skipLeadingWhitespace(recog, input, interp, mode, data, limit, pos, t, curLine, lineStartPos)) {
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
					DFAState.AsciiSelfLoopSnapshot selfSnap = loadActiveAsciiSelfLoop(target);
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
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					if (acceptIndex != pos) {
						pos = acceptIndex;
						t = data.charAt(pos);
					}
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			return handleNoViableAltFast(recog, input, interp, mode, startIndex, s, t, pos, curLine, pos - lineStartPos);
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
					DFAState.AsciiSelfLoopSnapshot selfSnap = loadActiveAsciiSelfLoop(target);
					if (selfSnap != null) {
						pos = input.scanAsciiSelfLoop(pos, limit, selfSnap.lo, selfSnap.hi);
						int nextT = pos < limit ? input.codePointAt(pos) : IntStream.EOF;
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
				if (acceptState.isSingleSkipAccept()
					&& recog.tryFastSkipAdvance(ds0, startIndex, acceptIndex, limit, acceptLine, acceptCharPos)) {
					pos = acceptIndex;
					t = input.codePointAt(pos);
					startIndex = acceptIndex;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
					continue;
				}
				return executeAction(recog, input, interp, mode, startIndex,
					acceptIndex, acceptLine, acceptCharPos, acceptState, exec);
			}

			return handleNoViableAltFast(recog, input, interp, mode, startIndex, s, t, pos, curLine, pos - lineStartPos);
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
