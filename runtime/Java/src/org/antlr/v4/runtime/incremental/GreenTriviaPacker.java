/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;

/**
 * Package-private helper attaching lossless {@code TRAILING_TO_NEWLINE} trivia
 * records onto {@link GreenCstBuilder} leaves for both
 * {@link IncrementalParserInterpreter} and compiled {@code -green-cst} parsers
 * via {@link GreenCstParserDriver} ({@code NG10}/{@code NG11}).
 */
final class GreenTriviaPacker {
	private GreenTriviaPacker() {
	}

	/**
	 * Appends syntax/error token {@code syntaxTokIdx} with its bijective
	 * leading and {@code TRAILING_TO_NEWLINE} trailing trivia from an
	 * {@link IncrementalTokenStream}, returning the updated next unattached raw index.
	 */
	static int appendIncrementalToken(GreenCstBuilder builder,
									  IncrementalTokenStream stream,
									  CharStream input,
									  int syntaxTokIdx,
									  boolean isError,
									  int nextUnattachedRaw,
									  long[] scratch)
	{
		int totalRaw = stream.size();
		int leadStart = nextUnattachedRaw;
		int leadEnd = syntaxTokIdx;
		int trailStart = syntaxTokIdx + 1;
		int trailEnd = trailStart;
		int syntaxChan = stream.getSyntaxChannel();
		if (syntaxTokIdx < totalRaw && stream.rawTokenType(syntaxTokIdx) != Token.EOF) {
			while (trailEnd < totalRaw) {
				int tt = stream.rawTokenType(trailEnd);
				if (tt == Token.EOF || stream.rawTokenChannel(trailEnd) == syntaxChan) {
					break;
				}
				boolean hasNl = RuntimeTreeSupport.charRangeContainsNewline(input,
					stream.rawTokenStartChar(trailEnd), stream.rawTokenStopChar(trailEnd));
				trailEnd++;
				if (hasNl) {
					break;
				}
			}
		}

		int totalTrivia = Math.max(0, leadEnd - leadStart) + Math.max(0, trailEnd - trailStart);
		int fullTokWidth = Math.max(1, trailEnd - leadStart);
		int tokType = syntaxTokIdx >= 0 && syntaxTokIdx < totalRaw ? stream.rawTokenType(syntaxTokIdx) : Token.EOF;
		int tokChan = syntaxTokIdx >= 0 && syntaxTokIdx < totalRaw ? Math.max(0, stream.rawTokenChannel(syntaxTokIdx)) : 0;
		int mainCw = syntaxTokIdx >= 0 && syntaxTokIdx < totalRaw
			? charWidthOf(tokType, stream.rawTokenStartChar(syntaxTokIdx), stream.rawTokenStopChar(syntaxTokIdx))
			: 0;
		if (totalTrivia == 0) {
			builder.appendToken(
				tokType, tokChan, mainCw, fullTokWidth, isError,
				null, 0, 0, Math.max(syntaxTokIdx, trailEnd - 1));
			return Math.max(nextUnattachedRaw, trailEnd);
		}
		appendIncrementalWithTrivia(builder, stream, syntaxTokIdx, isError,
			leadStart, leadEnd, trailStart, trailEnd, totalTrivia, tokType, tokChan, mainCw, fullTokWidth, scratch);
		return Math.max(nextUnattachedRaw, trailEnd);
	}

	private static void appendIncrementalWithTrivia(GreenCstBuilder builder,
													IncrementalTokenStream stream,
													int syntaxTokIdx,
													boolean isError,
													int leadStart,
													int leadEnd,
													int trailStart,
													int trailEnd,
													int totalTrivia,
													int tokType,
													int tokChan,
													int mainCw,
													int fullTokWidth,
													long[] scratch)
	{
		long[] buf = totalTrivia > scratch.length ? new long[totalTrivia] : scratch;
		int pos = 0;
		int totalCw = mainCw;
		boolean packOk = true;
		for (int i = leadStart; i < leadEnd; i++) {
			int tt = stream.rawTokenType(i);
			int ch = stream.rawTokenChannel(i);
			int cw = charWidthOf(tt, stream.rawTokenStartChar(i), stream.rawTokenStopChar(i));
			totalCw += cw;
			if (packOk && isPackableTrivia(tt, ch, cw)) {
				buf[pos] = GreenSlab.packTriviaRecord(tt, ch, cw, false, (pos + 1) == totalTrivia);
				pos++;
			}
			else {
				packOk = false;
			}
		}
		for (int i = trailStart; i < trailEnd; i++) {
			int tt = stream.rawTokenType(i);
			int ch = stream.rawTokenChannel(i);
			int cw = charWidthOf(tt, stream.rawTokenStartChar(i), stream.rawTokenStopChar(i));
			totalCw += cw;
			if (packOk && isPackableTrivia(tt, ch, cw)) {
				buf[pos] = GreenSlab.packTriviaRecord(tt, ch, cw, true, (pos + 1) == totalTrivia);
				pos++;
			}
			else {
				packOk = false;
			}
		}
		builder.appendToken(
			tokType, tokChan, totalCw, fullTokWidth, isError,
			packOk ? buf : null, 0, packOk ? pos : 0, Math.max(syntaxTokIdx, trailEnd - 1));
	}

	/**
	 * Zero-materialization lossless {@code TRAILING_TO_NEWLINE} trivia packer
	 * for standalone non-incremental {@link TokenStream}s (e.g.
	 * {@code parser.progGreen()} on a packed {@link org.antlr.v4.runtime.CommonTokenStream}).
	 */
	static int appendGenericToken(GreenCstBuilder builder,
								  TokenStream stream,
								  @Nullable CharStream input,
								  int syntaxTokIdx,
								  int syntaxChannel,
								  boolean isError,
								  int nextUnattachedRaw,
								  long[] scratch,
								  int[] meta4)
	{
		if (syntaxTokIdx < 0) {
			return nextUnattachedRaw;
		}
		RuntimeTreeSupport.readTokenMeta4(stream, syntaxTokIdx, meta4);
		int mainType = meta4[0];
		int mainChan = meta4[1];
		int mainStart = meta4[2];
		int mainStop = meta4[3];
		int leadStart = nextUnattachedRaw;
		int leadEnd = syntaxTokIdx;
		int trailStart = syntaxTokIdx + 1;
		int trailEnd = trailStart;
		if (mainType != Token.EOF) {
			int total = stream.size();
			if (trailEnd >= total && syntaxTokIdx == stream.index()) {
				stream.LA(2);
				total = stream.size();
			}
			while (trailEnd < total) {
				RuntimeTreeSupport.readTokenMeta4(stream, trailEnd, meta4);
				if (meta4[0] == Token.EOF || meta4[1] == syntaxChannel) {
					break;
				}
				boolean hasNl = input != null
					? RuntimeTreeSupport.charRangeContainsNewline(input, meta4[2], meta4[3])
					: RuntimeTreeSupport.tokenContainsNewline(stream, trailEnd);
				trailEnd++;
				if (hasNl) {
					break;
				}
			}
		}

		int totalTrivia = Math.max(0, leadEnd - leadStart) + Math.max(0, trailEnd - trailStart);
		int fullTokWidth = Math.max(1, trailEnd - leadStart);
		int mainCw = charWidthOf(mainType, mainStart, mainStop);
		if (totalTrivia == 0) {
			builder.appendToken(
				mainType, Math.max(0, mainChan), mainCw, fullTokWidth, isError,
				null, 0, 0, Math.max(syntaxTokIdx, trailEnd - 1));
			return Math.max(nextUnattachedRaw, trailEnd);
		}
		appendGenericWithTrivia(builder, stream, syntaxTokIdx, isError,
			leadStart, leadEnd, trailStart, trailEnd, totalTrivia,
			mainType, Math.max(0, mainChan), mainCw, fullTokWidth, scratch, meta4);
		return Math.max(nextUnattachedRaw, trailEnd);
	}

	private static void appendGenericWithTrivia(GreenCstBuilder builder,
												TokenStream stream,
												int syntaxTokIdx,
												boolean isError,
												int leadStart,
												int leadEnd,
												int trailStart,
												int trailEnd,
												int totalTrivia,
												int mainType,
												int mainChan,
												int mainCw,
												int fullTokWidth,
												long[] scratch,
												int[] meta4)
	{
		long[] buf = totalTrivia > scratch.length ? new long[totalTrivia] : scratch;
		int pos = 0;
		int totalCw = mainCw;
		boolean packOk = true;
		for (int i = leadStart; i < leadEnd; i++) {
			RuntimeTreeSupport.readTokenMeta4(stream, i, meta4);
			int tt = meta4[0];
			int ch = meta4[1];
			int cw = charWidthOf(tt, meta4[2], meta4[3]);
			totalCw += cw;
			if (packOk && isPackableTrivia(tt, ch, cw)) {
				buf[pos] = GreenSlab.packTriviaRecord(tt, ch, cw, false, (pos + 1) == totalTrivia);
				pos++;
			}
			else {
				packOk = false;
			}
		}
		for (int i = trailStart; i < trailEnd; i++) {
			RuntimeTreeSupport.readTokenMeta4(stream, i, meta4);
			int tt = meta4[0];
			int ch = meta4[1];
			int cw = charWidthOf(tt, meta4[2], meta4[3]);
			totalCw += cw;
			if (packOk && isPackableTrivia(tt, ch, cw)) {
				buf[pos] = GreenSlab.packTriviaRecord(tt, ch, cw, true, (pos + 1) == totalTrivia);
				pos++;
			}
			else {
				packOk = false;
			}
		}
		builder.appendToken(
			mainType, mainChan, totalCw, fullTokWidth, isError,
			packOk ? buf : null, 0, packOk ? pos : 0, Math.max(syntaxTokIdx, trailEnd - 1));
	}

	private static boolean isPackableTrivia(int tt, int ch, int cw) {
		return ch >= 0 && ch <= 0xFF && cw <= 0xFFFFFF
			&& (tt == Token.EOF || (tt >= 0 && tt <= GreenSlab.MAX_USER_TOKEN_TYPE));
	}

	private static int charWidthOf(int tokType, int start, int stop) {
		if (tokType == Token.EOF || start < 0 || stop < start) {
			return 0;
		}
		return stop - start + 1;
	}
}
