/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Opt-in, zero-JOL ({@code +0 B} on {@link FlatCst}), bijective lossless trivia
 * sidecar index ({@code 8 B / syntax-token}) built strictly on demand via
 * {@link #build(FlatCst, TriviaPolicy)} ({@code NG5}).
 *
 * <p>Every raw non-synthetic token {@code j} in {@code [0, rawLimit)} belongs to
 * exactly one ownership slot in {@code lead(s_0), s_0, trail(s_0), ..., tail}.
 * Whenever {@link #isLosslessSource()} is {@code true}, concatenating the full
 * text of the root reproduces the underlying {@link CharStream} bit-for-bit.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCstTriviaIndex {

	/**
	 * Zero-allocation primitive callback receiving raw trivia tokens in
	 * ascending stream order.
	 *
	 * @since 4.13.2.25
	 */
	public interface TriviaVisitor {
		/**
		 * Visits one trivia token without forcing {@code CommonToken} allocation.
		 *
		 * @param tokenIndex raw token index in the backing {@link TokenStream}
		 * @param tokenType ANTLR token type
		 * @param channel token channel index
		 * @param startChar inclusive start code-point index in the {@link CharStream}
		 * @param stopChar inclusive stop code-point index in the {@link CharStream}
		 * @since 4.13.2.25
		 */
		void visit(int tokenIndex, int tokenType, int channel, int startChar, int stopChar);
	}

	@NotNull private final FlatCst cst;
	@NotNull private final TokenStream tokens;
	@NotNull private final TriviaPolicy policy;
	private final int activeChannel;
	private final int rawLimit;
	private final boolean losslessSource;
	@NotNull private final int[] syntaxTokIndices;
	@NotNull private final int[] gapSplitIndices;
	private final int rootTailStart;
	private final int rootTailEnd;

	private FlatCstTriviaIndex(@NotNull FlatCst cst,
							   @NotNull TokenStream tokens,
							   @NotNull TriviaPolicy policy,
							   int activeChannel,
							   int rawLimit,
							   boolean losslessSource,
							   @NotNull int[] syntaxTokIndices,
							   @NotNull int[] gapSplitIndices,
							   int rootTailStart,
							   int rootTailEnd)
	{
		this.cst = cst;
		this.tokens = tokens;
		this.policy = policy;
		this.activeChannel = activeChannel;
		this.rawLimit = rawLimit;
		this.losslessSource = losslessSource;
		this.syntaxTokIndices = syntaxTokIndices;
		this.gapSplitIndices = gapSplitIndices;
		this.rootTailStart = rootTailStart;
		this.rootTailEnd = rootTailEnd;
	}

	/**
	 * Builds a bijective trivia ownership index for {@code cst} using
	 * {@code policy}.
	 *
	 * @param cst immutable {@link FlatCst} with a non-null backing {@link TokenStream}
	 * @param policy trivia ownership split policy
	 * @return immutable {@link FlatCstTriviaIndex}
	 * @throws IllegalArgumentException if {@code cst} or {@code policy} is {@code null}
	 * @throws IllegalStateException if {@code cst} has no token stream, off-channel
	 *                               tokens were discarded, or syntax leaves are non-monotonic
	 * @since 4.13.2.25
	 */
	@NotNull
	public static FlatCstTriviaIndex build(@NotNull FlatCst cst, @NotNull TriviaPolicy policy) {
		if (cst == null || policy == null) {
			throw new IllegalArgumentException("cst and policy must be non-null");
		}
		TokenStream tokens = cst.getTokenStream();
		if (tokens == null) {
			throw new IllegalStateException("FlatCst has no backing TokenStream");
		}
		if (RuntimeTreeSupport.isDiscardOffChannelTokens(tokens)) {
			throw new IllegalStateException("Cannot build FlatCstTriviaIndex when off-channel tokens were discarded");
		}
		int rawCount = RuntimeTreeSupport.rawTokenCount(tokens);
		int activeChannel = RuntimeTreeSupport.activeChannel(tokens);
		boolean lossless = RuntimeTreeSupport.isLosslessSource(tokens, rawCount);

		// Collect strictly ascending real syntax leaves (KIND_TERMINAL & KIND_ERROR, excluding KIND_SYNTHETIC)
		int[] syntax = collectMonotonicSyntaxTokens(cst);
		int k = syntax.length;
		int rawLimit = rawCount;
		if (rawCount > 0 && FlatCstParserSupport.tokenTypeAt(tokens, rawCount - 1) == Token.EOF
				&& (k == 0 || syntax[k - 1] != rawCount - 1)) {
			rawLimit = rawCount - 1;
		}
		if (k > 0 && syntax[k - 1] >= rawCount) {
			throw new IllegalStateException("Syntax leaf token index out of bounds: " + syntax[k - 1]);
		}

		int[] splits = new int[k];
		int tailStart;
		int tailEnd;
		if (k == 0) {
			tailStart = 0;
			tailEnd = rawLimit;
		}
		else {
			for (int i = 0; i < k - 1; i++) {
				splits[i] = computeSplit(tokens, syntax[i] + 1, syntax[i + 1], policy);
			}
			int afterLast = syntax[k - 1] + 1;
			if (afterLast < rawLimit) {
				int lastSplit = computeSplit(tokens, afterLast, rawLimit, policy);
				splits[k - 1] = lastSplit;
				tailStart = lastSplit;
				tailEnd = rawLimit;
			}
			else {
				splits[k - 1] = afterLast;
				tailStart = rawLimit;
				tailEnd = rawLimit;
			}
		}

		return new FlatCstTriviaIndex(cst, tokens, policy, activeChannel, rawLimit,
			lossless, syntax, splits, tailStart, tailEnd);
	}

	private static int[] collectMonotonicSyntaxTokens(@NotNull FlatCst cst) {
		int root = cst.getRootIndex();
		if (root == FlatCst.NONE || cst.getNodeCount() == 0) {
			return new int[0];
		}
		int[] out = new int[Math.max(16, cst.getNodeCount() >>> 1)];
		int count = 0;
		int prevTok = -1;
		int cur = root;
		boolean descending = true;
		while (cur != FlatCst.NONE) {
			if (descending) {
				int kind = cst.getKind(cur);
				if (kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) {
					int tokIdx = cst.getTokenIndex(cur);
					if (tokIdx <= prevTok) {
						throw new IllegalStateException("Non-monotonic syntax leaf token index: "
							+ tokIdx + " after " + prevTok);
					}
					if (count == out.length) {
						out = Arrays.copyOf(out, out.length << 1);
					}
					out[count++] = tokIdx;
					prevTok = tokIdx;
				}
				int child = cst.getFirstChild(cur);
				if (child != FlatCst.NONE) {
					cur = child;
					continue;
				}
			}
			if (cur == root) {
				break;
			}
			int sib = cst.getNextSibling(cur);
			if (sib != FlatCst.NONE) {
				cur = sib;
				descending = true;
			}
			else {
				cur = cst.getParent(cur);
				descending = false;
			}
		}
		return count == out.length ? out : Arrays.copyOf(out, count);
	}

	private static int computeSplit(@NotNull TokenStream tokens, int gapStart, int gapEnd, @NotNull TriviaPolicy policy) {
		if (gapStart >= gapEnd) {
			return gapStart;
		}
		if (policy == TriviaPolicy.ALL_LEADING) {
			return gapStart;
		}
		if (policy == TriviaPolicy.ALL_TRAILING) {
			return gapEnd;
		}
		// TRAILING_TO_NEWLINE: consume up to and including the first hidden token containing \n or \r
		for (int t = gapStart; t < gapEnd; t++) {
			if (RuntimeTreeSupport.tokenContainsNewline(tokens, t)) {
				return t + 1;
			}
		}
		return gapEnd;
	}

	/**
	 * Returns {@code true} iff the lexer ATN contains zero {@code skip}/custom
	 * actions AND every character of the {@link CharStream} is contiguously
	 * covered by raw tokens with zero gaps (catching {@code Lexer.recover()}
	 * dropped characters).
	 *
	 * @return {@code true} when bit-for-bit lossless source reconstruction is guaranteed
	 * @since 4.13.2.25
	 */
	public boolean isLosslessSource() {
		return losslessSource;
	}

	/**
	 * Returns the policy used to construct this index.
	 *
	 * @return trivia policy
	 * @since 4.13.2.25
	 */
	@NotNull
	public TriviaPolicy getPolicy() {
		return policy;
	}

	/**
	 * Returns the number of real syntax tokens indexed in the tree.
	 *
	 * @return syntax leaf count ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getSyntaxTokenCount() {
		return syntaxTokIndices.length;
	}

	/**
	 * Returns the active token channel detected from the backing stream.
	 *
	 * @return active syntax channel ID
	 * @since 4.13.2.25
	 */
	public int getActiveChannel() {
		return activeChannel;
	}

	/**
	 * Returns the inclusive start raw token index of leading trivia attached to
	 * {@code nodeIndex} (equals {@link #getLeadingTriviaEnd(int)} if empty).
	 *
	 * @param nodeIndex CST node index
	 * @return inclusive start raw token index
	 * @since 4.13.2.25
	 */
	public int getLeadingTriviaStart(int nodeIndex) {
		int firstTok = firstRealTokenOf(nodeIndex);
		if (firstTok < 0) {
			return 0;
		}
		int slot = Arrays.binarySearch(syntaxTokIndices, firstTok);
		if (slot < 0) {
			return firstTok;
		}
		return slot == 0 ? 0 : gapSplitIndices[slot - 1];
	}

	/**
	 * Returns the exclusive end raw token index of leading trivia attached to
	 * {@code nodeIndex}.
	 *
	 * @param nodeIndex CST node index
	 * @return exclusive end raw token index
	 * @since 4.13.2.25
	 */
	public int getLeadingTriviaEnd(int nodeIndex) {
		int firstTok = firstRealTokenOf(nodeIndex);
		return firstTok < 0 ? 0 : firstTok;
	}

	/**
	 * Returns the inclusive start raw token index of trailing trivia attached
	 * to {@code nodeIndex} (equals {@link #getTrailingTriviaEnd(int)} if empty).
	 *
	 * @param nodeIndex CST node index
	 * @return inclusive start raw token index
	 * @since 4.13.2.25
	 */
	public int getTrailingTriviaStart(int nodeIndex) {
		int lastTok = lastRealTokenOf(nodeIndex);
		return lastTok < 0 ? 0 : (lastTok + 1);
	}

	/**
	 * Returns the exclusive end raw token index of trailing trivia attached to
	 * {@code nodeIndex}.
	 *
	 * @param nodeIndex CST node index
	 * @return exclusive end raw token index
	 * @since 4.13.2.25
	 */
	public int getTrailingTriviaEnd(int nodeIndex) {
		int lastTok = lastRealTokenOf(nodeIndex);
		if (lastTok < 0) {
			return 0;
		}
		int slot = Arrays.binarySearch(syntaxTokIndices, lastTok);
		if (slot < 0) {
			return lastTok + 1;
		}
		return gapSplitIndices[slot];
	}

	/**
	 * Visits all leading trivia tokens owned by {@code nodeIndex} in ascending
	 * stream order with a single slot lookup and zero {@code CommonToken} allocation.
	 *
	 * @param nodeIndex CST node index
	 * @param visitor primitive callback receiving each leading trivia token
	 * @since 4.13.2.25
	 */
	public void forEachLeadingTrivia(int nodeIndex, @NotNull TriviaVisitor visitor) {
		if (visitor == null) {
			return;
		}
		int firstTok = firstRealTokenOf(nodeIndex);
		if (firstTok <= 0) {
			return;
		}
		int slot = Arrays.binarySearch(syntaxTokIndices, firstTok);
		if (slot < 0) {
			return;
		}
		int start = slot == 0 ? 0 : gapSplitIndices[slot - 1];
		if (start < firstTok) {
			RuntimeTreeSupport.visitTriviaRange(tokens, start, Math.min(rawLimit, firstTok), visitor);
		}
	}

	/**
	 * Visits all trailing trivia tokens owned by {@code nodeIndex} in ascending
	 * stream order with a single slot lookup and zero {@code CommonToken} allocation.
	 *
	 * @param nodeIndex CST node index
	 * @param visitor primitive callback receiving each trailing trivia token
	 * @since 4.13.2.25
	 */
	public void forEachTrailingTrivia(int nodeIndex, @NotNull TriviaVisitor visitor) {
		if (visitor == null) {
			return;
		}
		int lastTok = lastRealTokenOf(nodeIndex);
		if (lastTok < 0) {
			return;
		}
		int slot = Arrays.binarySearch(syntaxTokIndices, lastTok);
		if (slot < 0) {
			return;
		}
		int start = lastTok + 1;
		int end = Math.min(rawLimit, gapSplitIndices[slot]);
		if (start < end) {
			RuntimeTreeSupport.visitTriviaRange(tokens, start, end, visitor);
		}
	}

	/**
	 * Returns the inclusive start raw token index of post-parse root tail
	 * trivia (for non-EOF grammars or empty trees).
	 *
	 * @return inclusive root tail trivia start index
	 * @since 4.13.2.25
	 */
	public int getRootTailTriviaStart() {
		return rootTailStart;
	}

	/**
	 * Returns the exclusive end raw token index of post-parse root tail trivia.
	 *
	 * @return exclusive root tail trivia end index
	 * @since 4.13.2.25
	 */
	public int getRootTailTriviaEnd() {
		return rootTailEnd;
	}

	/**
	 * Returns the inclusive start raw token index covering leading trivia and
	 * syntax tokens of {@code nodeIndex}, or {@link FlatCst#NONE} if empty.
	 *
	 * @param nodeIndex CST node index
	 * @return inclusive start token index, or {@link FlatCst#NONE}
	 * @since 4.13.2.25
	 */
	public int getFullStartTokenIndex(int nodeIndex) {
		int firstTok = firstRealTokenOf(nodeIndex);
		if (firstTok < 0) {
			return (nodeIndex == cst.getRootIndex() && rootTailStart < rootTailEnd)
				? rootTailStart : FlatCst.NONE;
		}
		return getLeadingTriviaStart(nodeIndex);
	}

	/**
	 * Returns the inclusive stop raw token index covering syntax tokens and
	 * trailing trivia (plus root tail trivia when {@code nodeIndex} is the
	 * root), or {@link FlatCst#NONE} if empty.
	 *
	 * @param nodeIndex CST node index
	 * @return inclusive stop token index, or {@link FlatCst#NONE}
	 * @since 4.13.2.25
	 */
	public int getFullStopTokenIndex(int nodeIndex) {
		int lastTok = lastRealTokenOf(nodeIndex);
		if (lastTok < 0) {
			return (nodeIndex == cst.getRootIndex() && rootTailStart < rootTailEnd)
				? (rootTailEnd - 1) : FlatCst.NONE;
		}
		int endExcl = getTrailingTriviaEnd(nodeIndex);
		if (nodeIndex == cst.getRootIndex() && rootTailEnd > endExcl) {
			endExcl = rootTailEnd;
		}
		return endExcl - 1;
	}

	/**
	 * Returns the full text of {@code nodeIndex} including its owned leading
	 * and trailing trivia (and root tail trivia for the root node). Performs a
	 * single {@link CharStream#getText(Interval)} slice whenever lossless and
	 * contiguous.
	 *
	 * @param nodeIndex CST node index
	 * @return full text with trivia (never {@code null})
	 * @since 4.13.2.25
	 */
	@NotNull
	public String getFullText(int nodeIndex) {
		int startTok = getFullStartTokenIndex(nodeIndex);
		int stopTok = getFullStopTokenIndex(nodeIndex);
		if (startTok == FlatCst.NONE || stopTok < startTok) {
			return "";
		}
		// Exclude trailing EOF token from char-span slicing
		int effStop = stopTok;
		while (effStop >= startTok && FlatCstParserSupport.tokenTypeAt(tokens, effStop) == Token.EOF) {
			effStop--;
		}
		if (effStop < startTok) {
			return "";
		}
		if (losslessSource) {
			CharStream cs = RuntimeTreeSupport.getCharStream(tokens);
			if (cs != null) {
				int startChar = RuntimeTreeSupport.tokenStartCharIndex(tokens, startTok);
				int stopChar = RuntimeTreeSupport.tokenStopCharIndex(tokens, effStop);
				if (startChar >= 0 && stopChar >= startChar && stopChar < cs.size()) {
					return cs.getText(Interval.of(startChar, stopChar));
				}
				if (stopChar < startChar) {
					return "";
				}
			}
		}
		StringBuilder sb = new StringBuilder(64);
		for (int i = startTok; i <= effStop; i++) {
			if (FlatCstParserSupport.tokenTypeAt(tokens, i) == Token.EOF) {
				continue;
			}
			Token t = tokens.get(i);
			if (t != null && t.getText() != null) {
				sb.append(t.getText());
			}
		}
		return sb.toString();
	}

	/**
	 * Iterates raw trivia tokens in {@code [startTok, endTok)} with zero
	 * {@code CommonToken} allocation when backed by packed {@code TokenList}
	 * storage.
	 *
	 * @param startTok inclusive start raw token index
	 * @param endTok exclusive end raw token index
	 * @param visitor primitive callback receiving each token
	 * @since 4.13.2.25
	 */
	public void forEachTrivia(int startTok, int endTok, @NotNull TriviaVisitor visitor) {
		if (visitor == null || startTok >= endTok) {
			return;
		}
		int lo = Math.max(0, startTok);
		int hi = Math.min(rawLimit, endTok);
		if (lo < hi) {
			RuntimeTreeSupport.visitTriviaRange(tokens, lo, hi, visitor);
		}
	}

	private int firstRealTokenOf(int nodeIndex) {
		int kind = cst.getKind(nodeIndex);
		if (kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) {
			return cst.getTokenIndex(nodeIndex);
		}
		if (kind != FlatCst.KIND_RULE) {
			return -1;
		}
		int cur = cst.getFirstChild(nodeIndex);
		boolean descending = true;
		while (cur != FlatCst.NONE && cur != nodeIndex) {
			if (descending) {
				int k = cst.getKind(cur);
				if (k == FlatCst.KIND_TERMINAL || k == FlatCst.KIND_ERROR) {
					return cst.getTokenIndex(cur);
				}
				int ch = cst.getFirstChild(cur);
				if (ch != FlatCst.NONE) {
					cur = ch;
					continue;
				}
			}
			int sib = cst.getNextSibling(cur);
			if (sib != FlatCst.NONE) {
				cur = sib;
				descending = true;
			}
			else {
				cur = cst.getParent(cur);
				descending = false;
			}
		}
		return -1;
	}

	private int lastRealTokenOf(int nodeIndex) {
		int kind = cst.getKind(nodeIndex);
		if (kind == FlatCst.KIND_TERMINAL || kind == FlatCst.KIND_ERROR) {
			return cst.getTokenIndex(nodeIndex);
		}
		if (kind != FlatCst.KIND_RULE) {
			return -1;
		}
		int stop = cst.getRuleStopTokenIndex(nodeIndex);
		if (stop >= 0 && stop < rawLimit) {
			int start = cst.getRuleStartTokenIndex(nodeIndex);
			if (start >= 0 && stop >= start) {
				return stop;
			}
		}
		int last = -1;
		int cur = cst.getFirstChild(nodeIndex);
		boolean descending = true;
		while (cur != FlatCst.NONE && cur != nodeIndex) {
			if (descending) {
				int k = cst.getKind(cur);
				if (k == FlatCst.KIND_TERMINAL || k == FlatCst.KIND_ERROR) {
					last = cst.getTokenIndex(cur);
				}
				int ch = cst.getFirstChild(cur);
				if (ch != FlatCst.NONE) {
					cur = ch;
					continue;
				}
			}
			int sib = cst.getNextSibling(cur);
			if (sib != FlatCst.NONE) {
				cur = sib;
				descending = true;
			}
			else {
				cur = cst.getParent(cur);
				descending = false;
			}
		}
		return last;
	}
}
