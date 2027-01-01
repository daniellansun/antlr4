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
		interp.atn.onLexerModeAccessed(recog._mode);
		final int keepChannel = discardOffChannel ? targetChannel : -1;
		if (sink.lineFreeState == 0) {
			initLineFreeState(recog, input, interp, sink);
		}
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
			if (!flatEnabled && keepChannel <= Token.DEFAULT_CHANNEL
					&& tryScanColdPacked(recog, input, interp, sink, keepChannel)) {
				appended++;
				if ((appended & 0xFF) == 0) {
					flatEnabled = canReenableFlat(input, interp, sink);
				}
				continue;
			}
			int res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (!discardOffChannel || type == Token.EOF || ch == targetChannel) {
					if (input.position - recog._tokenStartCharIndex >= 256 || sink.lineFreeState > 0) {
						emitMatchedPackedAfterFlat(recog, input, sink, type, ch);
					}
					else {
						emitMatchedPacked(recog, input, sink, type, ch);
					}
					appended++;
					if (type == Token.EOF) {
						s.fetchedEOF = true;
						return appended;
					}
					if (!flatEnabled && (appended & 0xFF) == 0) {
						flatEnabled = canReenableFlat(input, interp, sink);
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

	/**
	 * Cold non-flat {@link String} single-token path sharing
	 * {@link CodePointFrontierScanner#scanAsciiToken} with on-demand streaming
	 * so HotSpot C2 profiles cold edge misses before {@link DFA#clear()}.
	 */
	private static boolean tryScanColdPacked(@NotNull Lexer recog,
											 @NotNull CodePointCharStream input,
											 @NotNull LexerATNSimulator interp,
											 @NotNull TokenList sink,
											 int keepChannel)
	{
		if (input.getClass() != CodePointCharStream.CodePointStringCharStream.class) {
			return false;
		}
		org.antlr.v4.runtime.dfa.DFAState ds0 = interp.atn.modeToDFA[recog._mode].s0.get();
		if (ds0 == null
				|| CodePointFrontierScanner.scanAsciiToken(
					recog, (CodePointCharStream.CodePointStringCharStream) input, ds0, keepChannel, false) == null) {
			return false;
		}
		if (input.position - recog._tokenStartCharIndex >= 256 || sink.lineFreeState > 0) {
			emitMatchedPackedAfterFlat(recog, input, sink, recog._type, Token.DEFAULT_CHANNEL);
		}
		else {
			emitMatchedPacked(recog, input, sink, recog._type, Token.DEFAULT_CHANNEL);
		}
		return true;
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

	private static void emitMatchedPackedAfterFlat(@NotNull Lexer recog,
												   @NotNull CodePointCharStream input,
												   @NotNull TokenList sink,
												   int type,
												   int ch)
	{
		int start = recog._tokenStartCharIndex;
		int stop = input.position - 1;
		String text = recog._text;
		if (sink.lineFreeState > 0 && text == null
				&& !recog._interp.isLineManuallyMutated() && recog.isDefaultLinePosEligible()) {
			sink.appendPackedLineFree(recog._tokenFactorySourcePair, type, ch, start, stop);
			return;
		}
		int line = recog._tokenStartLine;
		int col = recog._tokenStartCharPositionInLine;
		if (text == null && !TokenListSupport.fitsCompact(start, stop - start + 1, type, ch, line, col)) {
			if (sink.tryAppendCompactOverflowToken(
					recog._tokenFactorySourcePair,
					(((long) type) << 32) | (ch & 0xFFFFFFFFL),
					(((long) start) << 32) | (stop & 0xFFFFFFFFL),
					(((long) line) << 32) | (col & 0xFFFFFFFFL))) {
				return;
			}
		}
		sink.appendPacked(recog._tokenFactorySourcePair, type, ch, start, stop, line, col, text);
	}

	private static void initLineFreeState(@NotNull Lexer recog,
										  @NotNull CodePointCharStream input,
										  @NotNull LexerATNSimulator interp,
										  @NotNull TokenList sink)
	{
		boolean ok = input.position == 0 && sink.size == 0
			&& recog.isDefaultLinePosEligible()
			&& interp.isLineFreeStartEligible();
		sink.lineFreeState = ok ? (byte) 1 : (byte) -1;
	}

	private static boolean canReenableFlat(@NotNull CodePointCharStream input,
										   @NotNull LexerATNSimulator interp,
										   @NotNull TokenList sink)
	{
		return input.supportsFlatScan()
			&& (sink.lineFreeState > 0
				|| (input.position < (1 << 19)
					&& interp.getLine() < (1 << 14)
					&& interp.getCharPositionInLine() < (1 << 10)));
	}

	private static int buildFlatKeepBits(@NotNull Lexer recog, int keepChannel) {
		return (recog.isDefaultSkipEligible() ? 0x1000 : 0)
			| (recog.isFastHiddenChannelEligible() ? 0x2000 : 0)
			| ((keepChannel + 1) & 0xFFF);
	}

	/**
	 * Compact helper ({@code <= 325 B FreqInlineSize}) combining
	 * {@link #buildFlatKeepBits} with bit 31 ({@code Integer.MIN_VALUE}) when
	 * line-free flat scanning is active, or returning {@code -1} (never a valid
	 * keep-bits encoding) when eager-line bounds are exceeded.
	 */
	private static int resolveFlatModeBits(@NotNull Lexer recog,
										   @NotNull CodePointCharStream input,
										   @NotNull LexerATNSimulator interp,
										   @NotNull TokenList sink,
										   int keepChannel)
	{
		int base = buildFlatKeepBits(recog, keepChannel);
		if (sink.lineFreeState > 0 && !interp.isLineManuallyMutated() && recog.isDefaultLinePosEligible()) {
			return base | Integer.MIN_VALUE;
		}
		if (sink.lineFreeState > 0) {
			sink.lineFreeState = -1;
		}
		return (input.position >= (1 << 19)
				|| interp.getLine() >= (1 << 14)
				|| interp.getCharPositionInLine() >= (1 << 10))
			? -1 : base;
	}

	private static int tryAppendFlatStringPages(@NotNull Lexer recog,
												@NotNull CodePointCharStream input,
												@NotNull LexerATNSimulator interp,
												@NotNull TokenList sink,
												int remaining,
												int keepChannel)
	{
		if (recog._hitEOF
				|| keepChannel < -1
				|| keepChannel > 0
				|| !interp.isFastStringReady()
				|| LexerATNSimulator.debug) {
			return -1;
		}
		if (input instanceof CodePointCharStream.CodePointStringCharStream) {
			return appendFlatStringPages(recog, (CodePointCharStream.CodePointStringCharStream) input,
				interp, sink, remaining, keepChannel);
		}
		if (input instanceof CodePointCharStream.CodePoint8BitCharStream) {
			return appendFlatBytePages(recog, (CodePointCharStream.CodePoint8BitCharStream) input,
				interp, sink, remaining, keepChannel);
		}
		return -1;
	}

	/**
	 * Fills compact 8-byte {@link TokenList} pages directly from BMP
	 * {@link String} input using the mode's L1d-resident flat lexer table
	 * without any intermediate cursor array. Kept strictly {@code <= 325 B}
	 * ({@code FreqInlineSize}) so HotSpot C2 inlines it into
	 * {@link #appendPackedBatch}. Returns tokens written ({@code >= 0}), or
	 * {@code ~tokensWritten} when flat scanning should pause for this batch.
	 */
	private static int appendFlatStringPages(@NotNull Lexer recog,
											 @NotNull CodePointCharStream.CodePointStringCharStream input,
											 @NotNull LexerATNSimulator interp,
											 @NotNull TokenList sink,
											 int remaining,
											 int keepChannel)
	{
		int pos = input.position;
		final int limit = input.size;
		if (pos >= limit) {
			return 0;
		}
		final DFA dfa = interp.atn.modeToDFA[recog._mode];
		final int keepBits = resolveFlatModeBits(recog, input, interp, sink, keepChannel);
		if (keepBits == -1 || !dfa.ensureFlatLexerReady(remaining)) {
			return -1;
		}
		int totalWritten = 0;
		long lastRecord = 0L;
		int stopReason = 0;
		boolean disableFlat = false;

		while (totalWritten < remaining && pos < limit) {
			long[] page = sink.prepareBatchPage(recog._tokenFactorySourcePair);
			if (page == null) {
				disableFlat = true;
				break;
			}
			int pOff = sink.currentPackedOffset();
			int outLimit = sink.compactBatchLimit(pOff, remaining - totalWritten);
			long res = dfa.scanFlatStringPage(input.str, page, pos, interp,
				((pOff & 0xFF) << 23) | ((outLimit & 0x1FF) << 14) | keepBits);
			if (res < 0L) {
				disableFlat = true;
				break;
			}
			int written = (int) (res & 0xFFFFL);
			pos = (int) (res >>> 32);
			if (written > 0) {
				lastRecord = page[pOff + written - 1];
				sink.commitBatchPage(pOff, written);
				totalWritten += written;
			}
			stopReason = (int) ((res >>> 16) & 0xFL);
			if (stopReason != 0) {
				break;
			}
		}
		return finishFlatScan(recog, input, interp, pos,
			disableFlat ? ~totalWritten : totalWritten, lastRecord, (keepBits < 0 ? 0x10 : 0) | stopReason);
	}

	/**
	 * Fills compact 8-byte {@link TokenList} pages directly from 8-bit Latin-1
	 * {@code byte[]} input without any intermediate cursor array. Kept strictly
	 * {@code <= 325 B} ({@code FreqInlineSize}) so HotSpot C2 inlines it cleanly.
	 */
	private static int appendFlatBytePages(@NotNull Lexer recog,
										   @NotNull CodePointCharStream.CodePoint8BitCharStream input,
										   @NotNull LexerATNSimulator interp,
										   @NotNull TokenList sink,
										   int remaining,
										   int keepChannel)
	{
		int pos = input.position;
		final int limit = input.size;
		if (pos >= limit) {
			return 0;
		}
		final DFA dfa = interp.atn.modeToDFA[recog._mode];
		final int keepBits = resolveFlatModeBits(recog, input, interp, sink, keepChannel);
		if (keepBits == -1 || !dfa.ensureFlatLexerReady(remaining)) {
			return -1;
		}
		final long limitBits = ((long) limit) << 32;
		int totalWritten = 0;
		long lastRecord = 0L;
		int stopReason = 0;
		boolean disableFlat = false;

		while (totalWritten < remaining && pos < limit) {
			long[] page = sink.prepareBatchPage(recog._tokenFactorySourcePair);
			if (page == null) {
				disableFlat = true;
				break;
			}
			int pOff = sink.currentPackedOffset();
			int outLimit = sink.compactBatchLimit(pOff, remaining - totalWritten);
			long res = dfa.scanFlatBytePage(input.byteArray, limitBits | (pos & 0xFFFFFFFFL), page, interp,
				((pOff & 0xFF) << 23) | ((outLimit & 0x1FF) << 14) | keepBits);
			if (res < 0L) {
				disableFlat = true;
				break;
			}
			int written = (int) (res & 0xFFFFL);
			pos = (int) (res >>> 32);
			if (written > 0) {
				lastRecord = page[pOff + written - 1];
				sink.commitBatchPage(pOff, written);
				totalWritten += written;
			}
			stopReason = (int) ((res >>> 16) & 0xFL);
			if (stopReason != 0) {
				break;
			}
		}
		return finishFlatScan(recog, input, interp, pos,
			disableFlat ? ~totalWritten : totalWritten, lastRecord, (keepBits < 0 ? 0x10 : 0) | stopReason);
	}

	private static int finishFlatScan(@NotNull Lexer recog,
									  @NotNull CodePointCharStream input,
									  @NotNull LexerATNSimulator interp,
									  int pos,
									  int writtenOrDisabled,
									  long lastRecord,
									  int modeAndStop)
	{
		if ((modeAndStop & 0x10) != 0) {
			return finishFlatScanLineFree(recog, input, interp, pos, writtenOrDisabled, lastRecord, modeAndStop & 0xF);
		}
		boolean disableFlat = writtenOrDisabled < 0;
		int totalWritten = disableFlat ? ~writtenOrDisabled : writtenOrDisabled;
		if (totalWritten > 0 || pos != input.position) {
			input.position = pos;
			int startIndex = totalWritten > 0 ? TokenListSupport.compactRecordStart(lastRecord) : pos;
			interp.syncFastState(recog._mode, startIndex, interp.getLine(), interp.getCharPositionInLine());
			if (totalWritten > 0) {
				syncLexerFromCompactRecord(recog, lastRecord);
				if (pos >= input.size) {
					recog._hitEOF = true;
				}
			}
		}
		return (disableFlat || pos >= (1 << 19) || interp.getLine() >= (1 << 14)
			|| interp.getCharPositionInLine() >= (1 << 10)) ? ~totalWritten : totalWritten;
	}

	private static int finishFlatScanLineFree(@NotNull Lexer recog,
											  @NotNull CodePointCharStream input,
											  @NotNull LexerATNSimulator interp,
											  int pos,
											  int writtenOrDisabled,
											  long lastRecord,
											  int stopReason)
	{
		boolean disableFlat = writtenOrDisabled < 0;
		int totalWritten = disableFlat ? ~writtenOrDisabled : writtenOrDisabled;
		if (totalWritten > 0 || pos != input.position) {
			input.position = pos;
			int startIndex = totalWritten > 0 ? TokenListSupport.compactRecordStart(lastRecord) : pos;
			interp.markLazyLineDirty(recog._mode, startIndex);
			if (totalWritten > 0) {
				syncLexerFromCompactRecord(recog, lastRecord);
			}
			if (pos >= input.size && (totalWritten > 0 || stopReason == 1)) {
				recog._hitEOF = true;
			}
		}
		return disableFlat ? ~totalWritten : totalWritten;
	}

	private static void syncLexerFromCompactRecord(@NotNull Lexer recog, long rec) {
		if (recog._token != null) {
			recog._token = null;
		}
		if (recog._text != null) {
			recog._text = null;
		}
		recog._type = TokenListSupport.compactType(rec);
		recog._channel = TokenListSupport.compactChannel(rec);
		if (rec < 0L) {
			recog._tokenStartCharIndex = TokenListSupport.lineFreeStart(rec);
		}
		else {
			recog._tokenStartCharIndex = (int) (rec >>> TokenList.COMPACT_START_SHIFT);
			recog._tokenStartLine = (int) ((rec >>> TokenList.COMPACT_LINE_SHIFT) & 0x3FFFL);
			recog._tokenStartCharPositionInLine = (int) (rec & 0x3FFL);
		}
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
			if (sink.lineFreeState > 0 && !interp.isLineManuallyMutated() && recog.isDefaultLinePosEligible()) {
				sink.appendPackedLineFree(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL, pos, pos - 1);
			}
			else {
				sink.appendPacked(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine(), null);
			}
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

	/** Sentinel passed to {@link #finishOnChannelFrontier} to invoke the first {@link CodePointLexerRunner#matchAndPrepare} inside the loop. */
	static final int FRONTIER_START = Integer.MIN_VALUE;

	/**
	 * Direct frontier token production for {@link CommonTokenStream} when the
	 * source is a standard {@link Lexer}. Delegates to the intentionally
	 * out-of-line {@link #finishOnChannelFrontier} ({@code > 325 B}, 6 GPRs) so
	 * callers such as {@link CommonTokenStream#nextOnChannelIndexAndType(int)}
	 * never inline {@link CodePointLexerRunner#matchAndPrepare} past HotSpot
	 * C2's {@code InlineSmallCode} ceiling.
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
		if (targetChannel == Token.DEFAULT_CHANNEL
				&& rawInput != null
				&& rawInput.getClass() == CodePointCharStream.CodePointStringCharStream.class) {
			org.antlr.v4.runtime.dfa.DFAState ds0 = recog._interp.atn.modeToDFA[recog._mode].s0.get();
			if (ds0 != null) {
				CommonToken ct = CodePointFrontierScanner.scanAsciiToken(
					recog, (CodePointCharStream.CodePointStringCharStream) rawInput,
					ds0, discardOffChannel ? Token.DEFAULT_CHANNEL : -1, true);
				if (ct != null) {
					ct.index = sink.size;
					sink.appendFast(ct);
					return ct;
				}
			}
		}
		return nextOnChannelFrontierFallback(recog, rawInput, sink, targetChannel, discardOffChannel);
	}

	@NotNull
	private static Token nextOnChannelFrontierFallback(@NotNull Lexer recog,
													   @Nullable CharStream rawInput,
													   @NotNull TokenList sink,
													   int targetChannel,
													   boolean discardOffChannel)
	{
		if (targetChannel == Token.DEFAULT_CHANNEL
				&& rawInput != null
				&& rawInput.getClass() == CodePointCharStream.CodePoint8BitCharStream.class) {
			org.antlr.v4.runtime.dfa.DFAState ds0 = recog._interp.atn.modeToDFA[recog._mode].s0.get();
			if (ds0 != null) {
				CommonToken ct = CodePointByteFrontierScanner.scanAsciiBytesToken(
					recog, (CodePointCharStream.CodePoint8BitCharStream) rawInput,
					ds0, discardOffChannel ? Token.DEFAULT_CHANNEL : -1, true);
				if (ct != null) {
					ct.index = sink.size;
					sink.appendFast(ct);
					return ct;
				}
			}
		}
		if (!(rawInput instanceof CodePointCharStream)) {
			return nextOnChannelObjectFallback(recog, sink, targetChannel, discardOffChannel);
		}
		return finishOnChannelFrontier(recog, (CodePointCharStream) rawInput, sink, targetChannel, discardOffChannel, FRONTIER_START);
	}

	/**
	 * Out-of-line 6-GPR frontier continuation loop shared by
	 * {@link #nextOnChannelFrontier} and {@link CommonTokenStreamCursor#advanceNonEOF}.
	 * Intentionally sized strictly above HotSpot C2's {@code FreqInlineSize}
	 * ({@code > 325 B}) with a single {@link CodePointLexerRunner#matchAndPrepare}
	 * call site so callers never inline multi-token off-channel/EOF/slow
	 * handling into hot parser or lookahead methods.
	 *
	 * @param recog active {@link Lexer} token source
	 * @param input active {@link CodePointCharStream}
	 * @param sink destination {@link TokenList}
	 * @param targetChannel on-channel identifier to match
	 * @param discardOffChannel {@code true} to skip storing off-channel tokens
	 * @param res prior {@link CodePointLexerRunner#matchAndPrepare} status, or {@link #FRONTIER_START}
	 * @return the next on-channel (or {@link Token#EOF}) {@link Token}
	 */
	@NotNull
	static Token finishOnChannelFrontier(@NotNull Lexer recog,
										 @NotNull CodePointCharStream input,
										 @NotNull TokenList sink,
										 int targetChannel,
										 boolean discardOffChannel,
										 int res)
	{
		final int keepChannel = discardOffChannel ? targetChannel : -1;
		while (true) {
			if (res == FRONTIER_START) {
				res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
			}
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
				}
			}
			if (recog._input != input || !recog.isDirectPackedRuntimeReady()) {
				return nextOnChannelObjectFallback(recog, sink, targetChannel, discardOffChannel);
			}
			res = FRONTIER_START;
		}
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
