/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.ParseCancellationException;

/**
 * Package-private collaborator for {@link SlidingWindowTokenStream} hosting
 * cold ring-eviction/shrinking, fast lexer-pairing fetchers
 * ({@link CodePointFrontierScanner}, {@link CodePointLexerRunner}, and generic
 * {@link TokenSource}), lookbehind/recovery scans, and interval text assembly
 * so {@link SlidingWindowTokenStream} stays compact and C2-inlining friendly.
 */
final class SlidingWindowTokenSupport {
	private SlidingWindowTokenSupport() {
	}

	static void fetchNext(@NotNull SlidingWindowTokenStream s) {
		int cap = s.maxBufferedTokens;
		if (cap > 0 && s.getBufferedTokenCount() >= cap) {
			s.evictIfReady();
			if (s.getBufferedTokenCount() >= cap) {
				throw new ParseCancellationException(
					"SlidingWindowTokenStream exceeded maxBufferedTokens=" + cap);
			}
		}
		Lexer lex = s.fastPackedLexer;
		if (lex != null && lex.isDirectPackedRuntimeReady()) {
			CharStream rawInput = lex._input;
			if (rawInput instanceof CodePointCharStream.CodePointStringCharStream) {
				CommonToken ct = CodePointFrontierScanner.nextStringToken(
					lex, (CodePointCharStream.CodePointStringCharStream) rawInput,
					s.channel, s.discardOffChannelTokens, s.size);
				if (ct != null) {
					s.appendFetched(ct, false);
					return;
				}
			}
			else if (rawInput instanceof CodePointCharStream.CodePoint8BitCharStream) {
				CommonToken ct = CodePointByteFrontierScanner.nextByteToken(
					lex, (CodePointCharStream.CodePoint8BitCharStream) rawInput,
					s.channel, s.discardOffChannelTokens, s.size);
				if (ct != null) {
					s.appendFetched(ct, false);
					return;
				}
			}
			if (rawInput instanceof CodePointCharStream) {
				fetchFromRunner(s, lex, (CodePointCharStream) rawInput);
				return;
			}
		}
		fetchFromSource(s);
	}

	private static void fetchFromRunner(@NotNull SlidingWindowTokenStream s,
										@NotNull Lexer recog,
										@NotNull CodePointCharStream input)
	{
		final int channel = s.channel;
		final boolean discardOff = s.discardOffChannelTokens;
		final int keepChannel = discardOff ? channel : -1;
		while (true) {
			int res = CodePointLexerRunner.matchAndPrepare(recog, input, keepChannel);
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
				int type = recog._type;
				int ch = recog._channel;
				if (!discardOff || type == Token.EOF || ch == channel) {
					CommonToken ct = new CommonToken(recog._tokenFactorySourcePair, type, ch,
						recog._tokenStartCharIndex, input.position - 1,
						recog._tokenStartLine, recog._tokenStartCharPositionInLine);
					if (recog._text != null) {
						ct.text = recog._text;
					}
					ct.index = s.size;
					s.appendFetched(ct, type == Token.EOF);
					return;
				}
			}
			else if (res == CodePointLexerRunner.HIT_EOF) {
				int pos = input.position;
				CommonToken eof = new CommonToken(recog._tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL,
					pos, pos - 1, recog.getLine(), recog.getCharPositionInLine());
				eof.index = s.size;
				s.appendFetched(eof, true);
				return;
			}
			else {
				Token t = recog.finishCodePointSlowForPacked(input, res);
				int type = t.getType();
				if (!discardOff || type == Token.EOF || t.getChannel() == channel) {
					stampAndAppend(s, t, type);
					return;
				}
			}
			if (recog._input != input || !recog.isDirectPackedRuntimeReady()) {
				fetchFromSource(s);
				return;
			}
		}
	}

	private static void fetchFromSource(@NotNull SlidingWindowTokenStream s) {
		final TokenSource source = s.tokenSource;
		final int channel = s.channel;
		final boolean discardOff = s.discardOffChannelTokens;
		while (true) {
			Token t = source.nextToken();
			int type = t.getType();
			if (discardOff && type != Token.EOF && t.getChannel() != channel) {
				continue;
			}
			stampAndAppend(s, t, type);
			return;
		}
	}

	private static void stampAndAppend(@NotNull SlidingWindowTokenStream s, @NotNull Token t, int type) {
		if (t instanceof WritableToken) {
			((WritableToken) t).setTokenIndex(s.size);
		}
		s.appendFetched(t, type == Token.EOF);
	}

	static void evictPagesSlow(@NotNull SlidingWindowTokenStream s) {
		int watermark = s.currentIndex;
		int[] marks = s.markStack;
		for (int i = 0, depth = s.markDepth; i < depth; i++) {
			int m = marks[i];
			if (m < watermark) {
				watermark = m;
			}
		}
		Token[][] dir = s.ring;
		int mask = dir.length - 1;
		while (s.basePage < s.headPage && ((long) (s.basePage + 1) << SlidingWindowTokenStream.PAGE_SHIFT) <= watermark) {
			int slot = s.basePage & mask;
			updateLastTokenAtBase(s, dir[slot]);
			dir[slot] = null;
			s.basePage++;
		}
		int livePages = s.headPage - s.basePage;
		if (dir.length > SlidingWindowTokenStream.INITIAL_RING_CAPACITY && livePages < (dir.length >>> 2)) {
			int newCap = dir.length >>> 1;
			while (newCap > SlidingWindowTokenStream.INITIAL_RING_CAPACITY && livePages < (newCap >>> 2)) {
				newCap >>>= 1;
			}
			resizeRing(s, dir, newCap);
		}
	}

	private static void updateLastTokenAtBase(@NotNull SlidingWindowTokenStream s, @NotNull Token[] evictedPage) {
		if (s.discardOffChannelTokens) {
			s.lastTokenAtBase = evictedPage[SlidingWindowTokenStream.PAGE_SIZE - 1];
			return;
		}
		int ch = s.channel;
		for (int i = SlidingWindowTokenStream.PAGE_SIZE - 1; i >= 0; i--) {
			Token t = evictedPage[i];
			if (t.getChannel() == ch) {
				s.lastTokenAtBase = t;
				return;
			}
		}
	}

	@NotNull
	static Token[][] resizeRing(@NotNull SlidingWindowTokenStream s, @NotNull Token[][] oldDir, int newCap) {
		int oldMask = oldDir.length - 1;
		int newMask = newCap - 1;
		Token[][] newDir = new Token[newCap][];
		for (int p = s.basePage, end = s.headPage; p < end; p++) {
			newDir[p & newMask] = oldDir[p & oldMask];
		}
		s.ring = newDir;
		return newDir;
	}

	static int doubledCapacity(int current, int max) {
		if (current >= max) {
			throw new OutOfMemoryError("SlidingWindowTokenStream capacity overflow: " + current);
		}
		return current > (max >>> 1) ? max : (current << 1);
	}

	@Nullable
	static Token lookbehind(@NotNull SlidingWindowTokenStream s, long steps) {
		int base = s.basePage << SlidingWindowTokenStream.PAGE_SHIFT;
		if (s.discardOffChannelTokens) {
			long target = (long) s.currentIndex - steps;
			if (target < 0L) {
				return null;
			}
			if (target < base) {
				throw new UnsupportedOperationException(
					"token index " + target + " has been evicted (baseIndex=" + base + ")");
			}
			return s.tokenAt((int) target);
		}
		int found = 0;
		int ch = s.channel;
		for (int i = s.currentIndex - 1; i >= base; i--) {
			Token t = s.tokenAt(i);
			if (t.getChannel() == ch) {
				if (++found == steps) {
					return t;
				}
			}
		}
		if (base == 0 || s.lastTokenAtBase == null) {
			return null;
		}
		throw new UnsupportedOperationException("lookbehind LT(" + (-steps) + ") crosses evicted baseIndex=" + base);
	}

	@Nullable
	static Token recoverLastToken(@NotNull SlidingWindowTokenStream s, int target) {
		int[] marks = s.markStack;
		for (int d = s.markDepth - 1; d >= 0; d--) {
			if (marks[d] == target) {
				return s.markLastToken[d];
			}
		}
		if (target == 0) {
			return null;
		}
		int base = s.basePage << SlidingWindowTokenStream.PAGE_SHIFT;
		if (s.discardOffChannelTokens) {
			return target > base ? s.tokenAt(target - 1) : s.lastTokenAtBase;
		}
		int ch = s.channel;
		for (int i = target - 1; i >= base; i--) {
			Token t = s.tokenAt(i);
			if (t.getChannel() == ch) {
				return t;
			}
		}
		return s.lastTokenAtBase;
	}

	@NotNull
	static String getTextInterval(@NotNull SlidingWindowTokenStream s, @NotNull Interval interval) {
		int start = interval.a;
		int stop = interval.b;
		if (start < 0 || stop < 0 || stop < start) {
			return "";
		}
		int base = s.basePage << SlidingWindowTokenStream.PAGE_SHIFT;
		if (start < base || stop >= s.size) {
			throw new UnsupportedOperationException(
				"interval " + interval + " not in buffered token window " + base + ".." + (s.size - 1));
		}
		StringBuilder buf = new StringBuilder();
		for (int i = start; i <= stop; i++) {
			Token t = s.tokenAt(i);
			if (t.getType() == Token.EOF) {
				break;
			}
			buf.append(t.getText());
		}
		return buf.toString();
	}
}
