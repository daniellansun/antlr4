/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenSource;
import org.antlr.runtime.TokenStream;

/**
 * Lightweight array-backed {@link TokenStream} produced by
 * {@link DirectG4Lexer}, preserving exact off-channel token indices and
 * {@link CharStream} references while avoiding ANTLR 3 {@code CommonTokenStream}
 * and {@code Lexer} classloading on valid {@code .g4} inputs.
 */
final class DirectG4TokenStream implements TokenStream {
	/**
	 * Stackless signal thrown on any syntax error, legacy ANTLR v3 construct, or
	 * unsupported edge case so callers fall back cleanly to {@link ToolANTLRLexer}
	 * and {@link ToolANTLRParser}.
	 */
	static final class Fallback extends RuntimeException {
		private static final long serialVersionUID = 1L;
		static final Fallback INSTANCE = new Fallback();

		private Fallback() {
			super(null, null, false, false);
		}
	}

	private final CharStream charStream;
	private final CommonToken[] allTokens;
	private final int[] defaultPositions;
	private final int defaultCount;
	private final CommonToken eofToken;
	private final String sourceName;

	/**
	 * Cursor into {@link #allTokens} matching ANTLR 3 {@code CommonTokenStream}'s
	 * {@code p} semantics (points at current default-channel token or EOF).
	 */
	private int p;
	private int range = -1;
	private int lastMarker;

	/**
	 * Cursor into {@link #defaultPositions} for O(1) parser lookahead.
	 */
	private int defIdx;

	DirectG4TokenStream(CharStream charStream,
						CommonToken[] allTokens,
						int[] defaultPositions,
						int defaultCount,
						CommonToken eofToken)
	{
		this.charStream = charStream;
		this.allTokens = allTokens;
		this.defaultPositions = defaultPositions;
		this.defaultCount = defaultCount;
		this.eofToken = eofToken;
		this.sourceName = charStream != null ? charStream.getSourceName() : null;
		this.p = defaultCount > 0 ? defaultPositions[0] : allTokens.length;
	}

	CharStream getCharStream() {
		return charStream;
	}

	int defaultIndex() {
		return defIdx;
	}

	int peekType(int k) {
		int idx = defIdx + k - 1;
		if (idx < 0 || idx >= defaultCount) {
			return Token.EOF;
		}
		return allTokens[defaultPositions[idx]].getType();
	}

	CommonToken peekToken(int k) {
		int idx = defIdx + k - 1;
		if (idx < 0) {
			return null;
		}
		if (idx >= defaultCount) {
			return eofToken;
		}
		return allTokens[defaultPositions[idx]];
	}

	CommonToken lastConsumedToken() {
		int prev = defIdx - 1;
		if (prev < 0 || prev >= defaultCount) {
			return null;
		}
		return allTokens[defaultPositions[prev]];
	}

	CommonToken consumeDefault() {
		if (defIdx >= defaultCount) {
			return eofToken;
		}
		CommonToken tok = allTokens[defaultPositions[defIdx]];
		defIdx++;
		p = defIdx < defaultCount ? defaultPositions[defIdx] : allTokens.length;
		if (p > range) {
			range = p;
		}
		return tok;
	}

	@Override
	public Token LT(int k) {
		if (k == 0) {
			return null;
		}
		if (k < 0) {
			return LB(-k);
		}
		int idx = defIdx + k - 1;
		if (idx >= defaultCount) {
			return eofToken;
		}
		int rawPos = defaultPositions[idx];
		if (rawPos > range) {
			range = rawPos;
		}
		return allTokens[rawPos];
	}

	private Token LB(int k) {
		int idx = defIdx - k;
		if (idx < 0 || idx >= defaultCount) {
			return null;
		}
		return allTokens[defaultPositions[idx]];
	}

	@Override
	public int LA(int i) {
		Token t = LT(i);
		return t != null ? t.getType() : Token.INVALID_TOKEN_TYPE;
	}

	@Override
	public void consume() {
		consumeDefault();
	}

	@Override
	public int range() {
		return range;
	}

	@Override
	public Token get(int i) {
		if (i < 0 || i >= allTokens.length) {
			if (i == allTokens.length) {
				return eofToken;
			}
			throw new IndexOutOfBoundsException("token index " + i + " out of range 0.." + (allTokens.length - 1));
		}
		return allTokens[i];
	}

	@Override
	public TokenSource getTokenSource() {
		return null;
	}

	@Override
	public String toString(int start, int stop) {
		if (start < 0 || stop < 0 || allTokens.length == 0) {
			return null;
		}
		int limit = Math.min(stop, allTokens.length - 1);
		StringBuilder buf = new StringBuilder();
		for (int i = start; i <= limit; i++) {
			Token t = allTokens[i];
			if (t.getType() == Token.EOF) {
				break;
			}
			buf.append(t.getText());
		}
		return buf.toString();
	}

	@Override
	public String toString(Token start, Token stop) {
		if (start != null && stop != null) {
			return toString(start.getTokenIndex(), stop.getTokenIndex());
		}
		return null;
	}

	@Override
	public int mark() {
		lastMarker = p;
		return lastMarker;
	}

	@Override
	public int index() {
		return p;
	}

	@Override
	public void rewind(int marker) {
		seek(marker);
	}

	@Override
	public void rewind() {
		seek(lastMarker);
	}

	@Override
	public void release(int marker) {
		// Stateless marker implementation matching BufferedTokenStream.
	}

	@Override
	public void seek(int index) {
		p = index;
		defIdx = findDefaultIndexAtOrAfter(index);
	}

	private int findDefaultIndexAtOrAfter(int rawPos) {
		int lo = 0;
		int hi = defaultCount;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (defaultPositions[mid] < rawPos) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	@Override
	public int size() {
		return allTokens.length;
	}

	@Override
	public String getSourceName() {
		return sourceName;
	}
}
