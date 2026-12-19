/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private packed SoA and on-channel frontier token batcher extracted
 * from {@link CodePointLexerRunner}.
 *
 * <p>Hoists stream/interpreter eligibility checks once per batch and forwards
 * {@code keepChannel} into {@link CodePointLexerRunner} so off-channel
 * whitespace/comments are skipped in place when
 * {@link CommonTokenStream#setDiscardOffChannelTokens(boolean)} is active.</p>
 */
final class CodePointTokenBatcher {

	private CodePointTokenBatcher() {
	}

	/**
	 * Fetches up to {@code n} tokens directly into {@code sink}, hoisting
	 * {@link CodePointCharStream} and {@link LexerATNSimulator} fast-path checks
	 * once per batch (non-recursively, &lt; 325 B {@code FreqInlineSize}) and
	 * refreshing or falling back cleanly if a custom lexer action swaps
	 * {@link Lexer#_input}, {@link Lexer#_interp}, or {@link Lexer#_factory}.
	 *
	 * @param s owning buffered token stream used for object-mode fallback
	 * @param n maximum number of tokens to fetch
	 * @param recog active {@link Lexer} token source
	 * @param sink destination {@link TokenList}
	 * @param discardOffChannel {@code true} to discard non-{@code targetChannel} tokens in place
	 * @param targetChannel channel to retain when {@code discardOffChannel} is {@code true}
	 * @return number of tokens appended to {@code sink} (stops early on EOF)
	 */
	static int appendPackedBatch(@NotNull BufferedTokenStream s,
								 int n,
								 @NotNull Lexer recog,
								 @NotNull TokenList sink,
								 boolean discardOffChannel,
								 int targetChannel)
	{
		final CharStream rawInput = recog._input;
		if (!(rawInput instanceof CodePointCharStream) || !recog.isDirectPackedTokenEligible()) {
			return appendObjectBatchFallback(s, n, recog, sink, discardOffChannel, targetChannel);
		}
		CodePointCharStream input = (CodePointCharStream) rawInput;
		LexerATNSimulator interp = recog._interp;
		final int keepChannel = discardOffChannel ? targetChannel : -1;
		int appended = 0;
		boolean flatEnabled = true;
		while (appended < n) {
			if (flatEnabled) {
				int added = tryAppendFlatStringPages(recog, input, interp, sink, n - appended, keepChannel);
				if (added < 0) {
					flatEnabled = false;
					appended += ~added;
				}
				else {
					appended += added;
				}
				if (appended >= n) {
					return appended;
				}
			}
			int res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (!discardOffChannel || type == Token.EOF || ch == targetChannel) {
					emitMatchedPacked(recog, input, sink, type, ch);
					appended++;
					if (type == Token.EOF) {
						s.fetchedEOF = true;
						return appended;
					}
				}
			}
			else {
				int next = handleBatchNonEmit(s, n, appended, recog, input, interp, sink, discardOffChannel, targetChannel, res);
				if (next < 0) {
					return ~next;
				}
				appended = next;
			}
			if (isBatchStateMutated(recog, input, interp)) {
				if (!recog.isDirectPackedTokenEligible()) {
					return finishBatchFallback(s, n, appended, recog, sink, discardOffChannel, targetChannel);
				}
				input = (CodePointCharStream) recog._input;
				interp = recog._interp;
			}
		}
		return appended;
	}

	private static void emitMatchedPacked(@NotNull Lexer recog,
										  @NotNull CodePointCharStream input,
										  @NotNull TokenList sink,
										  int type,
										  int ch)
	{
		sink.appendPacked(recog._tokenFactorySourcePair, type, ch,
			recog._tokenStartCharIndex, input.position - 1,
			recog._tokenStartLine, recog._tokenStartCharPositionInLine,
			recog._text);
	}

	private static int tryAppendFlatStringPages(@NotNull Lexer recog,
												@NotNull CodePointCharStream input,
												@NotNull LexerATNSimulator interp,
												@NotNull TokenList sink,
												int remaining,
												int keepChannel)
	{
		if (recog._hitEOF
				|| recog._token != null
				|| recog._text != null
				|| !(input instanceof CodePointCharStream.CodePointStringCharStream)
				|| !interp.isFastStringReady()
				|| LexerATNSimulator.debug) {
			return 0;
		}
		return appendFlatStringPages(recog, (CodePointCharStream.CodePointStringCharStream) input,
			interp, sink, remaining, keepChannel);
	}

	/**
	 * Checks flat-scan eligibility and initializes {@code recog.flatScanCursor()[0..2]}.
	 * Returns {@code 1} when ready, {@code 0} to skip this iteration only, or
	 * {@code -1} to disable flat scanning for the remainder of the batch.
	 */
	private static int prepareFlatScanCursor(@NotNull Lexer recog,
											 @NotNull CodePointCharStream.CodePointStringCharStream input,
											 @NotNull LexerATNSimulator interp,
											 @NotNull TokenList sink,
											 @NotNull DFA dfa,
											 int remaining)
	{
		int pos = input.position;
		int curLine = interp.getLine();
		if (pos >= input.size) {
			return 0;
		}
		if (pos >= (1 << 19) || curLine >= (1 << 14)) {
			return -1;
		}
		if (sink.isCurrentPageWide()) {
			return 0;
		}
		if (!dfa.ensureFlatLexerReady(remaining)) {
			return -1;
		}
		int[] cursor = recog.flatScanCursor();
		cursor[0] = pos;
		cursor[1] = curLine;
		cursor[2] = pos - interp.getCharPositionInLine();
		return 1;
	}

	/**
	 * Fills compact 8-byte {@link TokenList} pages directly from BMP
	 * {@link String} input using the mode's L1d-resident flat lexer table.
	 * Returns tokens written ({@code >= 0}), or {@code ~tokensWritten} (negative,
	 * with {@code -1} for zero written) when flat scanning should be disabled
	 * for the remainder of this batch.
	 */
	private static int appendFlatStringPages(@NotNull Lexer recog,
											 @NotNull CodePointCharStream.CodePointStringCharStream input,
											 @NotNull LexerATNSimulator interp,
											 @NotNull TokenList sink,
											 int remaining,
											 int keepChannel)
	{
		final int mode = recog._mode;
		final DFA dfa = interp.atn.modeToDFA[mode];
		int ready = prepareFlatScanCursor(recog, input, interp, sink, dfa, remaining);
		if (ready <= 0) {
			return ready;
		}
		final int limit = input.size;
		final int[] cursor = recog.flatScanCursor();
		final int flags = (recog.isDefaultSkipEligible() ? 1 : 0) | (recog.isFastHiddenChannelEligible() ? 2 : 0);
		int totalWritten = 0;
		long lastRecord = -1L;
		boolean disableFlat = false;

		while (totalWritten < remaining && cursor[0] < limit) {
			long[] page = sink.prepareCompactBatchPage(recog._tokenFactorySourcePair, cursor);
			if (page == null) {
				break;
			}
			int pOff = cursor[5];
			cursor[3] = keepChannel;
			cursor[4] = flags;
			int written = dfa.scanFlatStringBatch(input.str, limit, page,
				sink.compactBatchLimit(pOff, remaining - totalWritten), cursor);
			if (written < 0) {
				disableFlat = true;
				break;
			}
			if (written > 0) {
				sink.commitCompactBatchPage(written);
				totalWritten += written;
				lastRecord = page[pOff + written - 1];
			}
			if (cursor[3] != 0) {
				break;
			}
		}

		syncAfterFlatScan(recog, input, interp, mode, cursor[0], limit, cursor[1], cursor[2], totalWritten, lastRecord);
		return (disableFlat || cursor[0] >= (1 << 19) || cursor[1] >= (1 << 14)) ? ~totalWritten : totalWritten;
	}

	private static void syncAfterFlatScan(@NotNull Lexer recog,
										  @NotNull CodePointCharStream.CodePointStringCharStream input,
										  @NotNull LexerATNSimulator interp,
										  int mode,
										  int pos,
										  int limit,
										  int curLine,
										  int lineStartPos,
										  int totalWritten,
										  long lastRecord)
	{
		if (totalWritten > 0 || pos != input.position) {
			input.position = pos;
			int startIndex = lastRecord >= 0L ? (int) (lastRecord >>> TokenList.COMPACT_START_SHIFT) : pos;
			interp.syncFastState(mode, startIndex, curLine, pos - lineStartPos);
			if (lastRecord >= 0L) {
				syncLexerFromCompactRecord(recog, lastRecord);
				if (pos >= limit) {
					recog._hitEOF = true;
				}
			}
		}
	}

	private static void syncLexerFromCompactRecord(@NotNull Lexer recog, long rec) {
		recog._token = null;
		recog._text = null;
		recog._type = TokenList.compactType(rec);
		recog._channel = TokenList.compactChannel(rec);
		recog._tokenStartCharIndex = (int) (rec >>> TokenList.COMPACT_START_SHIFT);
		recog._tokenStartLine = (int) ((rec >>> TokenList.COMPACT_LINE_SHIFT) & 0x3FFFL);
		recog._tokenStartCharPositionInLine = (int) (rec & 0x3FFL);
	}

	private static boolean isBatchStateMutated(@NotNull Lexer recog,
											   @NotNull CodePointCharStream input,
											   LexerATNSimulator interp)
	{
		return recog._input != input || recog._interp != interp || recog._factory != CommonTokenFactory.DEFAULT;
	}

	private static int finishBatchFallback(@NotNull BufferedTokenStream s,
										   int n,
										   int appended,
										   @NotNull Lexer recog,
										   @NotNull TokenList sink,
										   boolean discardOffChannel,
										   int targetChannel)
	{
		int rem = n - appended;
		return rem > 0
			? appended + appendObjectBatchFallback(s, rem, recog, sink, discardOffChannel, targetChannel)
			: appended;
	}

	/**
	 * Handles non-{@link CodePointLexerRunner#NEEDS_EMIT} outcomes in
	 * {@link #appendPackedBatch}, returning the updated count to continue the
	 * loop or {@code ~finalCount} (negative) to return immediately.
	 */
	private static int handleBatchNonEmit(@NotNull BufferedTokenStream s,
										  int n,
										  int appended,
										  @NotNull Lexer recog,
										  @NotNull CodePointCharStream input,
										  LexerATNSimulator interp,
										  @NotNull TokenList sink,
										  boolean discardOffChannel,
										  int targetChannel,
										  int res)
	{
		if (res == CodePointLexerRunner.HIT_EOF) {
			int pos = input.position;
			sink.appendPacked(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
				pos, pos - 1, recog.getLine(), recog.getCharPositionInLine(), null);
			s.fetchedEOF = true;
			return ~(appended + 1);
		}
		int slowType = handlePackedSlowToken(recog, input, interp, sink, discardOffChannel, targetChannel, res);
		if (slowType == Integer.MIN_VALUE) {
			return appended;
		}
		appended++;
		if (slowType == Token.EOF) {
			s.fetchedEOF = true;
			return ~appended;
		}
		if (isBatchStateMutated(recog, input, interp) && !recog.isDirectPackedTokenEligible()) {
			return ~finishBatchFallback(s, n, appended, recog, sink, discardOffChannel, targetChannel);
		}
		return appended;
	}

	/**
	 * Direct-to-SoA single token production for standard {@link Lexer} instances,
	 * appending compact 8-byte (or wide 16-byte on overflow) packed token
	 * metadata directly into {@code sink} without allocating {@link CommonToken}
	 * objects until observed.
	 *
	 * @param recog active {@link Lexer} token source
	 * @param sink destination {@link TokenList}
	 * @param discardOffChannel {@code true} to discard non-{@code targetChannel} tokens in place
	 * @param targetChannel channel to retain when {@code discardOffChannel} is {@code true}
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
		final LexerATNSimulator interp = recog._interp;
		final int keepChannel = discardOffChannel ? targetChannel : -1;
		while (true) {
			int res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (discardOffChannel && type != Token.EOF && ch != targetChannel) {
					if (recog._input != input || recog._interp != interp || !recog.isDirectPackedTokenEligible()) {
						return appendObjectFallback(recog, sink, true, targetChannel);
					}
					continue;
				}
				sink.appendPacked(recog._tokenFactorySourcePair, type, ch,
					recog._tokenStartCharIndex, input.position - 1,
					recog._tokenStartLine, recog._tokenStartCharPositionInLine,
					recog._text);
				return type;
			}
			if (res == CodePointLexerRunner.HIT_EOF) {
				int pos = input.position;
				sink.appendPacked(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine(), null);
				return Token.EOF;
			}
			int slowType = handlePackedSlowToken(recog, input, interp, sink, discardOffChannel, targetChannel, res);
			if (slowType != Integer.MIN_VALUE) {
				return slowType;
			}
		}
	}

	private static int handlePackedSlowToken(@NotNull Lexer recog,
											 @NotNull CodePointCharStream input,
											 LexerATNSimulator interp,
											 @NotNull TokenList sink,
											 boolean discardOffChannel,
											 int targetChannel,
											 int res)
	{
		Token t = recog.finishCodePointSlowForPacked(input, res);
		int type = t.getType();
		if (discardOffChannel && type != Token.EOF && t.getChannel() != targetChannel) {
			if (recog._input != input || recog._interp != interp || !recog.isDirectPackedTokenEligible()) {
				return appendObjectFallback(recog, sink, true, targetChannel);
			}
			return Integer.MIN_VALUE;
		}
		appendObjectToken(sink, t);
		return type;
	}

	/**
	 * Direct frontier token production for {@link CommonTokenStream} when the
	 * source is a standard {@link Lexer}: handles the common first-token
	 * on-channel (or {@link Token#EOF}) hit without loop backedges or
	 * {@link TokenList#appendPacked} calls so HotSpot C2 inlines the single-hop
	 * fast path directly into {@code CommonTokenStream.advanceNonEOF}, while
	 * delegating off-channel runs, {@link CodePointLexerRunner#HIT_EOF}, and
	 * slow actions to {@link #nextOnChannelFrontierLoop}.
	 *
	 * @param recog active {@link Lexer} token source
	 * @param sink destination {@link TokenList}
	 * @param targetChannel on-channel identifier to match
	 * @param discardOffChannel {@code true} to skip storing off-channel tokens
	 * @return the next on-channel (or {@link Token#EOF}) {@link Token}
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
		int res = CodePointLexerRunner.matchAndPrepare(recog, input, discardOffChannel ? targetChannel : -1);
		if (res == CodePointLexerRunner.NEEDS_EMIT) {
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
	 * Outlined off-channel packing loop and cold fallback tail (6 register
	 * arguments) so {@link TokenList#appendPacked} stays out of the single-hop
	 * on-channel frontier fast path in {@code CommonTokenStream.advanceNonEOF}.
	 */
	@NotNull
	private static Token nextOnChannelFrontierLoop(@NotNull Lexer recog,
												   @NotNull CodePointCharStream input,
												   @NotNull TokenList sink,
												   int targetChannel,
												   boolean discardOffChannel,
												   int res)
	{
		final int keepChannel = discardOffChannel ? targetChannel : -1;
		while (true) {
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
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
			else if (res == CodePointLexerRunner.HIT_EOF) {
				int pos = input.position;
				CommonToken eof = new CommonToken(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine());
				eof.index = sink.size;
				sink.appendFast(eof);
				return eof;
			}
			else {
				Token done = handleFrontierSlowToken(recog, input, sink, targetChannel, discardOffChannel, res);
				if (done != null) {
					return done;
				}
			}
			res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
		}
	}

	@Nullable
	private static Token handleFrontierSlowToken(@NotNull Lexer recog,
												 @NotNull CodePointCharStream input,
												 @NotNull TokenList sink,
												 int targetChannel,
												 boolean discardOffChannel,
												 int res)
	{
		Token t = recog.finishCodePointSlowForPacked(input, res);
		int type = t.getType();
		int ch = t.getChannel();
		if (!discardOffChannel || type == Token.EOF || ch == targetChannel) {
			appendObjectToken(sink, t);
			if (ch == targetChannel || type == Token.EOF) {
				return t;
			}
			if (recog._input != input) {
				return nextOnChannelObjectFallback(recog, sink, targetChannel, false);
			}
			return null;
		}
		if (recog._input != input) {
			return nextOnChannelObjectFallback(recog, sink, targetChannel, true);
		}
		return null;
	}

	private static void appendObjectToken(@NotNull TokenList sink, @NotNull Token t) {
		if (t instanceof WritableToken) {
			((WritableToken) t).setTokenIndex(sink.size);
		}
		sink.appendFast(t);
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
			appendObjectToken(sink, t);
			if (ch == targetChannel || type == Token.EOF) {
				return t;
			}
		}
	}

	private static int appendObjectBatchFallback(@NotNull BufferedTokenStream s,
												 int n,
												 @NotNull Lexer recog,
												 @NotNull TokenList sink,
												 boolean discardOffChannel,
												 int targetChannel)
	{
		for (int i = 0; i < n; i++) {
			int type = appendObjectFallback(recog, sink, discardOffChannel, targetChannel);
			if (type == Token.EOF) {
				s.fetchedEOF = true;
				return i + 1;
			}
		}
		return n;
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
			appendObjectToken(sink, t);
			return type;
		}
	}
}
