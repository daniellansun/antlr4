/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.List;

/**
 * Package-private cursor, fetching, channel-scanning, and non-allocating
 * lookahead engine shared by {@link BufferedTokenStream} and
 * {@link CommonTokenStream}.
 *
 * <p>Stream subclass compatibility policy ({@link #resolveMode(BufferedTokenStream)})
 * is selected once at construction and paired with {@code tokens == fastTokens}
 * identity checks so base streams keep {@code LA(k)} strictly non-allocating
 * while user subclasses that override {@link BufferedTokenStream#LT(int)},
 * {@link BufferedTokenStream#LB(int)}, or
 * {@link BufferedTokenStream#adjustSeekIndex(int)}—or mutate the protected
 * {@link BufferedTokenStream#tokens} reference—stay on object-based paths.</p>
 */
final class TokenStreamCursor {
	/** User subclass of {@link BufferedTokenStream} or {@link CommonTokenStream}. */
	static final byte MODE_LEGACY = 0;

	/** Exact base {@link BufferedTokenStream} instance. */
	static final byte MODE_BUFFERED_BASE = 1;

	/** Exact base {@link CommonTokenStream} instance. */
	static final byte MODE_ON_CHANNEL_BASE = 2;

	private TokenStreamCursor() {
	}

	/**
	 * Resolves the cursor compatibility policy once for a stream instance.
	 */
	static byte resolveMode(@NotNull BufferedTokenStream stream) {
		Class<?> cls = stream.getClass();
		if (cls == BufferedTokenStream.class) {
			return MODE_BUFFERED_BASE;
		}
		if (cls == CommonTokenStream.class) {
			return MODE_ON_CHANNEL_BASE;
		}
		return MODE_LEGACY;
	}

	static IllegalStateException newConsumeEofException() {
		return new IllegalStateException("cannot consume EOF");
	}

	@Nullable
	static Lexer directPackedLexer(@Nullable TokenSource src) {
		if (src instanceof Lexer) {
			Lexer lex = (Lexer) src;
			if (lex.isDirectPackedTokenEligible()) {
				return lex;
			}
		}
		return null;
	}

	static int fetchBatch(@NotNull BufferedTokenStream s, int n, boolean forLA) {
		if (s.fetchedEOF) {
			return 0;
		}
		if (s.tokens == s.fastTokens) {
			final TokenList list = s.fastTokens;
			final TokenSource src = s.tokenSource;
			final boolean discardOff = s.isDiscardOffChannelActive();
			final int keepCh = s.offChannelKeepChannel();
			Lexer lex = (forLA || n > 1 || list.packedMode) ? directPackedLexer(src) : null;
			if (lex != null) {
				return fetchPacked(s, n, lex, list, discardOff, keepCh);
			}
			int added = 0;
			while (added < n) {
				appendNextObjectToken(s, src, list, keepCh, discardOff);
				added++;
				if (s.fetchedEOF) {
					return added;
				}
			}
			return added;
		}
		final List<Token> tokens = s.tokens;
		final TokenSource src = s.tokenSource;
		for (int i = 0; i < n; i++) {
			Token t = src.nextToken();
			if (t instanceof WritableToken) {
				((WritableToken) t).setTokenIndex(tokens.size());
			}
			tokens.add(t);
			if (t.getType() == Token.EOF) {
				s.fetchedEOF = true;
				return i + 1;
			}
		}
		return n;
	}

	private static int fetchPacked(@NotNull BufferedTokenStream s,
								   int n,
								   @NotNull Lexer lex,
								   @NotNull TokenList list,
								   boolean discardOff,
								   int keepCh)
	{
		return CodePointTokenBatcher.appendPackedBatch(s, n, lex, list, discardOff, keepCh);
	}

	@NotNull
	static Token appendNextObjectToken(@NotNull BufferedTokenStream s,
									   @NotNull TokenSource src,
									   @NotNull TokenList list,
									   int keepCh,
									   boolean discardOff)
	{
		while (true) {
			Token t = src.nextToken();
			if (t.getClass() == CommonToken.class) {
				CommonToken ct = (CommonToken) t;
				int type = ct.type;
				if (discardOff && type != Token.EOF && ct.channel != keepCh) {
					continue;
				}
				ct.index = list.size;
				list.appendFast(ct);
				if (type == Token.EOF) {
					s.fetchedEOF = true;
				}
				return ct;
			}
			if (appendFetchedCustomToken(s, list, t, keepCh, discardOff)) {
				return t;
			}
		}
	}

	static boolean appendFetchedCustomToken(@NotNull BufferedTokenStream s,
											@NotNull TokenList list,
											@NotNull Token t,
											int keepCh,
											boolean discardOff)
	{
		int type = t.getType();
		if (discardOff && type != Token.EOF && t.getChannel() != keepCh) {
			return false;
		}
		if (t instanceof WritableToken) {
			((WritableToken) t).setTokenIndex(list.size);
		}
		list.appendFast(t);
		if (type == Token.EOF) {
			s.fetchedEOF = true;
		}
		return true;
	}

	static void seekBufferedBase(@NotNull BufferedTokenStream s, int index) {
		final TokenList list = s.fastTokens;
		if (s.p == -1) {
			s.syncForLA(0);
			s.p = 0;
			s.cachedLTMinus1 = null;
			s.cachedLT1 = null;
		}
		int target = index;
		int sz = list.size;
		if (target >= sz) {
			s.syncForLA(target);
			sz = list.size;
			if (sz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= sz) {
				target = sz - 1;
			}
		}
		if (s.p == target) {
			return;
		}
		s.p = target;
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	static void seekLegacy(@NotNull BufferedTokenStream s, int index) {
		s.lazyInit();
		int target = index;
		final int sz = s.tokenCount();
		if (target >= sz) {
			s.sync(target);
			int newSz = s.tokenCount();
			if (newSz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= newSz) {
				target = newSz - 1;
			}
		}
		int adjusted = s.adjustSeekIndex(target);
		if (s.p == adjusted) {
			return;
		}
		s.p = adjusted;
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	@Nullable
	static Token prepareConsumeUncached(@NotNull BufferedTokenStream s) {
		boolean skipEofCheck;
		if (s.p >= 0) {
			int sz = s.tokenCount();
			skipEofCheck = s.fetchedEOF ? (s.p < sz - 1) : (s.p < sz);
		}
		else {
			skipEofCheck = false;
		}
		if (!skipEofCheck && s.LA(1) == Token.EOF) {
			throw newConsumeEofException();
		}
		if (s.p >= 0 && s.p < s.tokenCount()) {
			return s.tokenAt(s.p);
		}
		return null;
	}

	static void advanceAfterConsume(@NotNull BufferedTokenStream s, @Nullable Token current) {
		if (s.sync(s.p + 1)) {
			s.p = s.adjustSeekIndex(s.p + 1);
			if (s.p >= 0 && s.p < s.tokenCount()) {
				s.cachedLTMinus1 = current;
				s.cachedLT1 = s.tokenAt(s.p);
			}
			else {
				s.cachedLTMinus1 = null;
				s.cachedLT1 = null;
			}
		}
		else {
			s.cachedLTMinus1 = null;
			s.cachedLT1 = null;
		}
	}

	static int laOneCold(@NotNull BufferedTokenStream s) {
		if (s.cursorMode == MODE_LEGACY || s.tokens != s.fastTokens) {
			return s.LT(1).getType();
		}
		final TokenList list = s.fastTokens;
		final boolean onChannel = s.cursorMode == MODE_ON_CHANNEL_BASE;
		final int ch = onChannel ? ((CommonTokenStream) s).channel : -1;
		if (s.p == -1) {
			initPositionForLA(s, list, onChannel, ch);
		}
		int p = s.p;
		int sz = list.size;
		if (p < 0 || p >= sz) {
			s.syncForLA(p < 0 ? 0 : p);
			sz = list.size;
			if (p >= sz && sz > 0) {
				p = sz - 1;
				s.p = p;
			}
		}
		if (p >= 0 && p < sz) {
			return list.typeAtFast(p);
		}
		return list.get(p < 0 ? p : sz - 1).getType();
	}

	static int laSlow(@NotNull BufferedTokenStream s, int k) {
		final TokenList list = s.fastTokens;
		if (k == 1) {
			return s.laOneSlow();
		}
		if (s.cursorMode == MODE_LEGACY || s.tokens != list) {
			return s.LT(k).getType();
		}
		final boolean onChannel = s.cursorMode == MODE_ON_CHANNEL_BASE;
		final int ch = onChannel ? ((CommonTokenStream) s).channel : -1;
		if (s.p == -1) {
			initPositionForLA(s, list, onChannel, ch);
		}
		if (k == 0) {
			throw new NullPointerException();
		}
		if (k < 0) {
			if (k == -1 && s.cachedLTMinus1 != null) {
				return s.cachedLTMinus1.getType();
			}
			int idx = onChannel ? lbIndexForLA((CommonTokenStream) s, -k) : (s.p + k);
			if (idx < 0) {
				throw new NullPointerException();
			}
			return idx < list.size ? list.typeAtFast(idx) : list.get(idx).getType();
		}
		if (!onChannel) {
			long target = (long) s.p + (long) k - 1L;
			if (target >= Integer.MAX_VALUE) {
				while (!s.fetchedEOF) {
					fetchBatch(s, BufferedTokenStream.OVERFLOW_FETCH_BATCH, true);
				}
				int sz = list.size;
				return sz > 0 ? list.typeAtFast(sz - 1) : list.get(sz - 1).getType();
			}
			int idx = (int) target;
			if (idx < 0) {
				return list.get(idx).getType();
			}
			s.syncForLA(idx);
			int sz = list.size;
			if (idx >= sz) {
				return sz > 0 ? list.typeAtFast(sz - 1) : list.get(sz - 1).getType();
			}
			return list.typeAtFast(idx);
		}
		int i = s.p;
		int n = 1;
		while (n < k) {
			int next = CommonTokenStreamCursor.pullNextMatchIndex((CommonTokenStream) s, list, i + 1, ch);
			if (next <= i) {
				break;
			}
			if (list.typeAtFast(next) == Token.EOF) {
				return Token.EOF;
			}
			i = next;
			n++;
		}
		if (i >= 0 && i < list.size) {
			return list.typeAtFast(i);
		}
		return list.get(list.size - 1).getType();
	}

	private static void initPositionForLA(@NotNull BufferedTokenStream s,
										  @NotNull TokenList list,
										  boolean onChannel,
										  int ch)
	{
		if (onChannel) {
			s.p = CommonTokenStreamCursor.pullNextMatchIndex((CommonTokenStream) s, list, 0, ch);
		}
		else {
			s.syncForLA(0);
			s.p = 0;
		}
		s.cachedLTMinus1 = null;
		s.cachedLT1 = null;
	}

	private static int lbIndexForLA(@NotNull CommonTokenStream s, int k) {
		if (k <= 0 || (s.p - k) < 0) {
			return -1;
		}
		int i = s.p;
		int n = 1;
		while (n <= k && i > 0) {
			i = s.previousTokenOnChannel(i - 1, s.channel);
			n++;
		}
		return i;
	}

	static Token ltSlowBuffered(@NotNull BufferedTokenStream s, int k) {
		s.lazyInit();
		if (k == 0) {
			return null;
		}
		if (k < 0) {
			if (k == -1 && s.cachedLTMinus1 != null && s.cursorMode == MODE_BUFFERED_BASE) {
				return s.cachedLTMinus1;
			}
			return s.LB(-k);
		}
		long target = (long) s.p + (long) k - 1L;
		if (target >= Integer.MAX_VALUE) {
			s.fill();
			return s.tokens.get(s.tokenCount() - 1);
		}
		int i = (int) target;
		s.sync(i);
		int sz = s.tokenCount();
		if (i >= sz) {
			return sz > 0 ? s.tokenAt(sz - 1) : s.tokens.get(sz - 1);
		}
		return i >= 0 ? s.tokenAt(i) : s.tokens.get(i);
	}

	@Nullable
	static Token ltOneBufferedCold(@NotNull BufferedTokenStream s) {
		s.lazyInit();
		int sz = s.tokenCount();
		if (s.p < 0 || s.p >= sz) {
			s.sync(s.p < 0 ? 0 : s.p);
			sz = s.tokenCount();
			if (s.p >= sz && sz > 0) {
				s.p = sz - 1;
			}
		}
		if (s.p >= 0 && s.p < sz) {
			Token t = s.tokenAt(s.p);
			s.cachedLT1 = t;
			return t;
		}
		return s.tokens.get(s.p < 0 ? s.p : sz - 1);
	}
}
