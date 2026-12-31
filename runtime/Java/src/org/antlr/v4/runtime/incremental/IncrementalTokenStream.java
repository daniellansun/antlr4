/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Distinct {@link CommonTokenStream} subclass ({@code getClass() != CommonTokenStream.class})
 * backing {@link IncrementalLexerSession} and {@link IncrementalParseSession} ({@code NG11}).
 *
 * <p>Uses a compact piece-table of immutable token segments so splicing
 * untouched suffix regions after an edit is {@code O(1)} (zero {@code O(N)}
 * token array copies), maintains a monotonic {@code maxReadTokIdx} watermark
 * on every {@link #LA(int)}, {@link #LT(int)}, and {@link #consume()} call
 * (Invariant {@code P-3}), and leaves default {@link CommonTokenStream} and
 * {@code ParserATNSimulator} hot paths completely untouched ({@code +0 B}).</p>
 *
 * @since 4.13.2.25
 */
public final class IncrementalTokenStream extends CommonTokenStream {

	static final class TokenSegment {
		final int[] types;
		final int[] channels;
		final int[] starts;
		final int[] stops;
		@Nullable final String[] explicitTexts;
		final int segOffset;
		final int length;
		final int deltaChar;

		TokenSegment(int[] types, int[] channels, int[] starts, int[] stops,
					 @Nullable String[] explicitTexts, int segOffset, int length, int deltaChar)
		{
			this.types = types;
			this.channels = channels;
			this.starts = starts;
			this.stops = stops;
			this.explicitTexts = explicitTexts;
			this.segOffset = segOffset;
			this.length = length;
			this.deltaChar = deltaChar;
		}
	}

	@NotNull private final CharStream charStream;
	@NotNull private final TokenSource underlyingSource;
	@NotNull private final Tuple2<TokenSource, CharStream> tokenPair;
	private final TokenSegment[] segments;
	private final int[] segGlobalStarts;
	private final int totalTokens;
	private final int syntaxChannel;

	private int cursor;
	private int maxReadTokIdx = -1;
	private int lastSegIdx;
	@Nullable private volatile Object cachedLineIndex;

	IncrementalTokenStream(@NotNull CharStream charStream,
						   @NotNull TokenSource underlyingSource,
						   @NotNull TokenSegment[] segments,
						   int syntaxChannel)
	{
		super(new ListTokenSource(Collections.<Token>emptyList()));
		this.charStream = charStream;
		this.underlyingSource = underlyingSource;
		this.tokenPair = Tuple.create(underlyingSource, charStream);
		this.segments = segments;
		this.syntaxChannel = syntaxChannel;
		this.segGlobalStarts = new int[segments.length];
		int sum = 0;
		for (int i = 0; i < segments.length; i++) {
			segGlobalStarts[i] = sum;
			sum += segments[i].length;
		}
		this.totalTokens = sum;
		this.cursor = nextOnChannelIndex(0);
	}

	/**
	 * Returns the backing document {@link CharStream}.
	 *
	 * @return backing char stream
	 */
	@NotNull
	public CharStream getCharStream() {
		return charStream;
	}

	/**
	 * Returns the active syntax channel (typically {@link Lexer#DEFAULT_TOKEN_CHANNEL}).
	 *
	 * @return syntax channel
	 */
	public int getSyntaxChannel() {
		return syntaxChannel;
	}

	/**
	 * Returns the monotonic maximum raw token index observed so far.
	 *
	 * @return maximum raw token index read
	 */
	public int getMaxReadTokIdx() {
		return maxReadTokIdx;
	}

	/**
	 * Advances {@code maxReadTokIdx} monotonically (used on subtree reuse {@code P-7}).
	 *
	 * @param rawTokIdx observed raw token index
	 */
	public void recordReadWatermark(int rawTokIdx) {
		if (rawTokIdx > maxReadTokIdx) {
			maxReadTokIdx = rawTokIdx;
		}
	}

	/**
	 * Resets the watermark to the initial unread state before entering a parse.
	 */
	public void resetReadWatermark() {
		maxReadTokIdx = -1;
	}

	/**
	 * Returns raw token type at {@code rawIndex} without allocating a {@link CommonToken}.
	 *
	 * @param rawIndex raw token index
	 * @return token type or {@link Token#EOF}
	 */
	public int rawTokenType(int rawIndex) {
		if (rawIndex < 0 || rawIndex >= totalTokens) {
			return Token.EOF;
		}
		int s = findSegment(rawIndex);
		TokenSegment seg = segments[s];
		return seg.types[seg.segOffset + (rawIndex - segGlobalStarts[s])];
	}

	/**
	 * Returns raw token channel at {@code rawIndex} without allocating a {@link CommonToken}.
	 *
	 * @param rawIndex raw token index
	 * @return token channel
	 */
	public int rawTokenChannel(int rawIndex) {
		if (rawIndex < 0 || rawIndex >= totalTokens) {
			return syntaxChannel;
		}
		int s = findSegment(rawIndex);
		TokenSegment seg = segments[s];
		return seg.channels[seg.segOffset + (rawIndex - segGlobalStarts[s])];
	}

	/**
	 * Returns shifted inclusive start code-point offset at {@code rawIndex}.
	 *
	 * @param rawIndex raw token index
	 * @return inclusive code-point start offset
	 */
	public int rawTokenStartChar(int rawIndex) {
		if (rawIndex < 0 || rawIndex >= totalTokens) {
			return charStream.size();
		}
		int s = findSegment(rawIndex);
		TokenSegment seg = segments[s];
		int start = seg.starts[seg.segOffset + (rawIndex - segGlobalStarts[s])];
		return start >= 0 ? start + seg.deltaChar : start;
	}

	/**
	 * Returns shifted inclusive stop code-point offset at {@code rawIndex}.
	 *
	 * @param rawIndex raw token index
	 * @return inclusive code-point stop offset
	 */
	public int rawTokenStopChar(int rawIndex) {
		if (rawIndex < 0 || rawIndex >= totalTokens) {
			return charStream.size() - 1;
		}
		int s = findSegment(rawIndex);
		TokenSegment seg = segments[s];
		int stop = seg.stops[seg.segOffset + (rawIndex - segGlobalStarts[s])];
		return stop >= 0 ? stop + seg.deltaChar : stop;
	}

	/**
	 * Returns the next on-channel raw token index at or after {@code rawIndex}.
	 *
	 * @param rawIndex starting raw token index
	 * @return next on-channel or EOF raw token index
	 */
	public int nextOnChannelIndex(int rawIndex) {
		if (totalTokens == 0) {
			return 0;
		}
		int i = rawIndex <= 0 ? 0 : rawIndex;
		int last = totalTokens - 1;
		if (i >= last) {
			return last;
		}
		int s = findSegment(i);
		int syn = syntaxChannel;
		while (i < last) {
			TokenSegment seg = segments[s];
			int segStart = segGlobalStarts[s];
			int segEnd = Math.min(last, segStart + seg.length);
			int[] chs = seg.channels;
			int[] tps = seg.types;
			int off = seg.segOffset - segStart;
			for (; i < segEnd; i++) {
				int idx = off + i;
				if (chs[idx] == syn || tps[idx] == Token.EOF) {
					return i;
				}
			}
			s++;
		}
		return last;
	}

	/**
	 * Seeks directly to {@code rawIndex} without bumping {@code maxReadTokIdx}.
	 *
	 * @param rawIndex target raw token index
	 */
	public void seekRawWithoutWatermark(int rawIndex) {
		this.cursor = Math.max(0, Math.min(rawIndex, Math.max(0, totalTokens - 1)));
	}

	@Override
	public TokenSource getTokenSource() {
		return underlyingSource;
	}

	@Override
	public int index() {
		return cursor;
	}

	@Override
	public int size() {
		return totalTokens;
	}

	@Override
	public void fill() {
		// All tokens are eagerly represented in segments.
	}

	@Override
	public void seek(int index) {
		this.cursor = Math.max(0, Math.min(index, Math.max(0, totalTokens - 1)));
	}

	@Override
	public void consume() {
		if (totalTokens == 0) {
			return;
		}
		recordReadWatermark(cursor);
		if (rawTokenType(cursor) == Token.EOF) {
			return;
		}
		cursor = nextOnChannelIndex(cursor + 1);
	}

	/**
	 * Compact {@code <= 35 B} {@code LA(1)} fast path updating {@code maxReadTokIdx}
	 * directly at {@code cursor} without lookahead-loop dispatch.
	 *
	 * @return {@code LA(1)} token type
	 * @since 4.13.2.25
	 */
	public int fastLa1() {
		int idx = cursor;
		if (idx >= totalTokens) {
			return Token.EOF;
		}
		if (idx > maxReadTokIdx) {
			maxReadTokIdx = idx;
		}
		return rawTokenType(idx);
	}

	@Override
	public int LA(int i) {
		if (i == 1) {
			return fastLa1();
		}
		if (i == 0) {
			return Token.INVALID_TYPE;
		}
		int idx = resolveLookaheadIndex(i);
		if (idx < 0 || idx >= totalTokens) {
			return Token.EOF;
		}
		recordReadWatermark(idx);
		return rawTokenType(idx);
	}

	@Override
	public Token LT(int k) {
		if (k == 0) {
			return null;
		}
		int idx = resolveLookaheadIndex(k);
		if (idx < 0 || idx >= totalTokens) {
			return null;
		}
		recordReadWatermark(idx);
		return get(idx);
	}

	@Override
	public Token get(int i) {
		if (i < 0 || i >= totalTokens) {
			throw new IndexOutOfBoundsException("token index " + i + " out of range 0.." + (totalTokens - 1));
		}
		int s = findSegment(i);
		TokenSegment seg = segments[s];
		int local = seg.segOffset + (i - segGlobalStarts[s]);
		int type = seg.types[local];
		int ch = seg.channels[local];
		int start = seg.starts[local];
		int stop = seg.stops[local];
		if (start >= 0) start += seg.deltaChar;
		if (stop >= 0) stop += seg.deltaChar;
		CommonToken tok = new CommonToken(tokenPair, type, ch, start, stop);
		tok.setTokenIndex(i);
		if (seg.explicitTexts != null && seg.explicitTexts[local] != null) {
			tok.setText(seg.explicitTexts[local]);
		}
		else if (type == Token.EOF) {
			tok.setText("<EOF>");
		}
		if (start >= 0 && start <= charStream.size()) {
			long lc = resolveLineAndCharPos(start);
			tok.setLine((int) (lc >>> 32));
			tok.setCharPositionInLine((int) lc);
		}
		return tok;
	}

	private long resolveLineAndCharPos(int cpOffset) {
		Object idx = cachedLineIndex;
		if (idx == null) {
			idx = RuntimeTreeSupport.buildLineIndex(charStream);
			cachedLineIndex = idx;
		}
		return RuntimeTreeSupport.resolveLineAndCharPosCached(idx, cpOffset);
	}

	@Override
	public List<Token> getTokens() {
		List<Token> list = new ArrayList<Token>(totalTokens);
		for (int i = 0; i < totalTokens; i++) {
			list.add(get(i));
		}
		return list;
	}

	@Override
	public List<Token> get(int start, int stop) {
		if (start < 0 || stop < 0 || totalTokens == 0) {
			return Collections.emptyList();
		}
		int hi = Math.min(stop, totalTokens - 1);
		List<Token> list = new ArrayList<Token>(Math.max(0, hi - start + 1));
		for (int i = start; i <= hi; i++) {
			list.add(get(i));
		}
		return list;
	}

	@Override
	public String getText(Interval interval) {
		if (interval == null || totalTokens == 0) {
			return "";
		}
		int a = Math.max(0, interval.a);
		int b = Math.min(totalTokens - 1, interval.b);
		if (a > b) {
			return "";
		}
		StringBuilder sb = new StringBuilder((b - a + 1) * 4);
		for (int i = a; i <= b; i++) {
			Token t = get(i);
			if (t.getType() == Token.EOF) {
				break;
			}
			String txt = t.getText();
			if (txt != null) {
				sb.append(txt);
			}
		}
		return sb.toString();
	}

	private int resolveLookaheadIndex(int k) {
		if (totalTokens == 0 || k == Integer.MIN_VALUE) {
			return -1;
		}
		if (k > 0) {
			int i = cursor;
			int n = 1;
			while (n < k) {
				if (i >= totalTokens - 1 || rawTokenType(i) == Token.EOF) {
					return totalTokens - 1;
				}
				i = nextOnChannelIndex(i + 1);
				n++;
			}
			return i;
		}
		// k < 0: look backwards on syntaxChannel
		int target = -k;
		int i = cursor;
		int n = 0;
		while (n < target) {
			i--;
			while (i >= 0 && rawTokenChannel(i) != syntaxChannel) {
				i--;
			}
			if (i < 0) {
				return -1;
			}
			n++;
		}
		return i;
	}

	private int findSegment(int rawIndex) {
		int n = segments.length;
		if (n == 1) {
			return 0;
		}
		int hint = lastSegIdx;
		int hs = segGlobalStarts[hint];
		if (rawIndex >= hs && rawIndex < hs + segments[hint].length) {
			return hint;
		}
		int lo = 0;
		int hi = n - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			int s = segGlobalStarts[mid];
			if (rawIndex < s) {
				hi = mid - 1;
			}
			else if (rawIndex >= s + segments[mid].length) {
				lo = mid + 1;
			}
			else {
				lastSegIdx = mid;
				return mid;
			}
		}
		lastSegIdx = n - 1;
		return n - 1;
	}
}
