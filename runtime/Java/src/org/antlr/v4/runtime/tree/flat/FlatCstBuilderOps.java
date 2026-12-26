/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * Package-private engine implementing {@link FlatCstBuilder} SoA mutations,
 * {@code O(1)} left-recursion reparenting, sparse empty-rule span tracking,
 * packed token matching, and on-demand recovery spine materialization so
 * {@link FlatCstBuilder} stays concise with hot C2-inlined entry points.
 */
final class FlatCstBuilderOps {
	static final int FORCE_SPARSE = -2;

	private FlatCstBuilderOps() {
	}

	static int encodeRule(int ruleIndex, int altNum) {
		if (ruleIndex < 0 || ruleIndex > FlatCst.MAX_RULE_INDEX) {
			throw new IllegalArgumentException("ruleIndex out of range: " + ruleIndex);
		}
		if (altNum < 0 || altNum > FlatCst.ALT_NUM_MASK) {
			throw new IllegalArgumentException("altNum out of range: " + altNum);
		}
		return (ruleIndex << FlatCst.RULE_INDEX_SHIFT) | altNum;
	}

	static int encodeToken(int kind, int tokenIndex) {
		if (tokenIndex < 0 || tokenIndex > FlatCst.PAYLOAD_MASK) {
			throw new IllegalArgumentException("tokenIndex out of range: " + tokenIndex);
		}
		return (kind << FlatCst.KIND_SHIFT) | tokenIndex;
	}

	static int enterRule(@NotNull FlatCstBuilder b,
						 int ruleIndex,
						 int altNum,
						 int startState,
						 int parentState,
						 boolean recursion)
	{
		if (b.parser != null && startState >= 0) {
			b.parser.setState(startState);
		}
		int node = allocNode(b);
		b.kindAndPayload[node] = encodeRule(ruleIndex, altNum);
		int prevSib = b.depth > 0 ? b.openLastChild[b.depth - 1] : FlatCst.NONE;
		attachRuleNode(b, node);
		int d = b.depth;
		if (d == b.openNodes.length) {
			growStack(b);
		}
		b.openNodes[d] = node;
		b.openInvokingStates[d] = parentState;
		b.openRuleIndices[d] = ruleIndex;
		b.openStartTok[d] = b.tokens != null
			? FlatCstParserSupport.currentTokenIndex(b.tokens, b.fastCommon)
			: FlatCst.NONE;
		b.openFirstLeafTok[d] = FlatCst.NONE;
		b.openLastLeafTok[d] = FlatCst.NONE;
		b.openLastChild[d] = FlatCst.NONE;
		b.openRecPrevSib[d] = prevSib;
		b.depth = d + 1;
		return node;
	}

	static void setAlt(@NotNull FlatCstBuilder b, int altNum) {
		if (b.depth <= 0) {
			throw new IllegalStateException("No active rule frame");
		}
		if (altNum < 0 || altNum > FlatCst.ALT_NUM_MASK) {
			throw new IllegalArgumentException("altNum out of range: " + altNum);
		}
		int node = b.openNodes[b.depth - 1];
		b.kindAndPayload[node] = (b.kindAndPayload[node] & ~FlatCst.ALT_NUM_MASK) | altNum;
	}

	static void exitRule(@NotNull FlatCstBuilder b) {
		if (b.depth <= 0) {
			throw new IllegalStateException("Unbalanced exitRule()");
		}
		int idx = --b.depth;
		finalizeRuleSpan(b, idx, b.openNodes[idx]);
		if (b.parser != null) {
			b.parser.setState(b.openInvokingStates[idx]);
		}
	}

	static int pushRecursion(@NotNull FlatCstBuilder b, int ruleIndex, int altNum, int startState) {
		if (b.depth <= 0) {
			throw new IllegalStateException("No active recursion frame");
		}
		int idx = b.depth - 1;
		int prev = b.openNodes[idx];
		int prevStop = currentStopTokenIndex(b);
		int startTok = b.openStartTok[idx];
		if (b.tokens != null && (b.firstChild[prev] == FlatCst.NONE
			|| b.openFirstLeafTok[idx] != startTok
			|| b.openLastLeafTok[idx] != prevStop)) {
			recordSparseSpan(b, prev, startTok, prevStop);
		}
		int recIdx = allocNode(b);
		int parent = b.parentIdx[prev];
		int prevSib = b.openRecPrevSib[idx];
		b.kindAndPayload[recIdx] = encodeRule(ruleIndex, altNum);
		b.parentIdx[recIdx] = parent;
		b.firstChild[recIdx] = prev;
		b.nextSibling[recIdx] = b.nextSibling[prev];
		b.parentIdx[prev] = recIdx;
		b.nextSibling[prev] = FlatCst.NONE;
		if (parent >= 0) {
			if (prevSib >= 0) {
				b.nextSibling[prevSib] = recIdx;
			}
			else {
				b.firstChild[parent] = recIdx;
			}
			if (idx > 0 && b.openLastChild[idx - 1] == prev) {
				b.openLastChild[idx - 1] = recIdx;
			}
		}
		else {
			b.rootIndex = recIdx;
		}
		b.openNodes[idx] = recIdx;
		b.openRuleIndices[idx] = ruleIndex;
		b.openLastChild[idx] = prev;
		b.openFirstLeafTok[idx] = startTok;
		b.openLastLeafTok[idx] = prevStop;
		if (b.parser != null && startState >= 0) {
			b.parser.setState(startState);
		}
		return recIdx;
	}

	static void unrollRecursion(@NotNull FlatCstBuilder b, int recMark) {
		if (b.parser != null) {
			FlatCstParserSupport.popPrecedence(b.parser);
		}
		if (b.depth <= 0 || b.depth - 1 != recMark) {
			throw new IllegalStateException("Mismatched unrollRecursion mark: " + recMark);
		}
		int idx = --b.depth;
		finalizeRuleSpan(b, idx, b.openNodes[idx]);
	}

	static int appendLeaf(@NotNull FlatCstBuilder b, int kind, int tokenIndex) {
		int node = allocNode(b);
		b.kindAndPayload[node] = encodeToken(kind, tokenIndex);
		attachNode(b, node, tokenIndex);
		return node;
	}

	static int addMissingToken(@NotNull FlatCstBuilder b, @NotNull Token token) {
		Objects.requireNonNull(token, "token");
		int synIdx = appendSyntheticToken(b, token);
		int node = allocNode(b);
		b.kindAndPayload[node] = encodeToken(FlatCst.KIND_SYNTHETIC, synIdx);
		attachNode(b, node, FORCE_SPARSE);
		return node;
	}

	static void match(@NotNull FlatCstBuilder b, int ttype) throws RecognitionException {
		if (ttype == Token.EOF) {
			matchEOF(b);
			return;
		}
		if (b.la1() != ttype) {
			recoverInline(b, true);
			return;
		}
		consumeMatchedNonEof(b);
	}

	static void matchEOF(@NotNull FlatCstBuilder b) throws RecognitionException {
		if (b.la1() != Token.EOF) {
			recoverInline(b, true);
			return;
		}
		Parser p = requireParser(b);
		FlatCstParserSupport.markMatchedEOF(p);
		FlatCstParserSupport.reportMatchIfNeeded(p);
		int eofIdx = FlatCstParserSupport.currentTokenIndex(requireTokens(b), b.fastCommon);
		if (eofIdx >= 0) {
			int kind = FlatCstParserSupport.isInErrorRecoveryMode(p) ? FlatCst.KIND_ERROR : FlatCst.KIND_TERMINAL;
			appendLeaf(b, kind, eofIdx);
		}
	}

	static void matchWildcard(@NotNull FlatCstBuilder b, int state) throws RecognitionException {
		requireParser(b).setState(state);
		if (b.la1() <= 0) {
			recoverInline(b, true);
			return;
		}
		consumeMatchedNonEof(b);
	}

	static void matchSet(@NotNull FlatCstBuilder b, int state, boolean matched, boolean allowEof)
		throws RecognitionException
	{
		requireParser(b).setState(state);
		if (!matched) {
			recoverInline(b, false);
			return;
		}
		if (allowEof && b.la1() == Token.EOF) {
			matchEOF(b);
			return;
		}
		consumeMatchedNonEof(b);
	}

	static void matchSet2(@NotNull FlatCstBuilder b, int state, int t1, int t2) throws RecognitionException {
		requireParser(b).setState(state);
		int la = b.la1();
		if (la != t1 && la != t2) {
			recoverInline(b, false);
			return;
		}
		consumeMatchedNonEof(b);
	}

	static void matchSetMask(@NotNull FlatCstBuilder b, int state, int shift, long mask)
		throws RecognitionException
	{
		requireParser(b).setState(state);
		int d = b.la1() - shift;
		if ((d & ~0x3f) != 0 || ((1L << d) & mask) == 0L) {
			recoverInline(b, false);
			return;
		}
		consumeMatchedNonEof(b);
	}

	static void consumeMatchedNonEof(@NotNull FlatCstBuilder b) {
		Parser p = requireParser(b);
		FlatCstParserSupport.reportMatchIfNeeded(p);
		int tokIdx = b.fastCommon != null
			? FlatCstParserSupport.consumePacked(b.fastCommon)
			: FlatCstParserSupport.consumeGeneric(requireTokens(b));
		if (tokIdx >= 0) {
			b.lastConsumedTokIdx = tokIdx;
			int kind = FlatCstParserSupport.isInErrorRecoveryMode(p) ? FlatCst.KIND_ERROR : FlatCst.KIND_TERMINAL;
			appendLeaf(b, kind, tokIdx);
		}
	}

	static void sync(@NotNull FlatCstBuilder b, int state) throws RecognitionException {
		Parser p = requireParser(b);
		p.setState(state);
		if (!FlatCstParserSupport.tryFastSyncNoOp(p, state)) {
			int lastReal = FlatCstParserSupport.syncAndDrain(p, materializeActiveSpine(b), b);
			if (lastReal >= 0) {
				b.lastConsumedTokIdx = lastReal;
			}
		}
	}

	static int laAt(@NotNull FlatCstBuilder b, int state) throws RecognitionException {
		Parser p = requireParser(b);
		p.setState(state);
		if (!FlatCstParserSupport.canDeferSyncLa(p) && !FlatCstParserSupport.tryFastSyncNoOp(p, state)) {
			int lastReal = FlatCstParserSupport.syncAndDrain(p, materializeActiveSpine(b), b);
			if (lastReal >= 0) {
				b.lastConsumedTokIdx = lastReal;
			}
		}
		return b.la1();
	}

	static boolean syncChoiceMiss(@NotNull FlatCstBuilder b) throws RecognitionException {
		Parser p = requireParser(b);
		boolean recovered = FlatCstParserSupport.syncChoiceMissAndDrain(p, materializeActiveSpine(b), b);
		int lastReal = FlatCstParserSupport.lastConsumedTokenIndex(p);
		if (lastReal >= 0) {
			b.lastConsumedTokIdx = lastReal;
		}
		return recovered;
	}

	static int predictSlow(@NotNull FlatCstBuilder b, int decision) {
		return FlatCstParserSupport.adaptivePredictWithSpine(requireParser(b), decision, materializeActiveSpine(b));
	}

	static void recoverInline(@NotNull FlatCstBuilder b, boolean recordMissingAsError)
		throws RecognitionException
	{
		int lastReal = FlatCstParserSupport.recoverInlineAndDrain(
			requireParser(b), materializeActiveSpine(b), b, recordMissingAsError);
		if (lastReal >= 0) {
			b.lastConsumedTokIdx = lastReal;
		}
	}

	static void recoverException(@NotNull FlatCstBuilder b, @NotNull RecognitionException re) {
		int lastReal = FlatCstParserSupport.recoverExceptionAndDrain(
			requireParser(b), re, materializeActiveSpine(b), b);
		if (lastReal >= 0) {
			b.lastConsumedTokIdx = lastReal;
		}
	}

	@NotNull
	static ParserRuleContext materializeActiveSpine(@NotNull FlatCstBuilder b) {
		int d = b.depth;
		if (d <= 0) {
			return ParserRuleContext.EMPTY;
		}
		ParserRuleContext cur = null;
		for (int i = 0; i < d; i++) {
			cur = FlatCstParserSupport.createSpineContext(b.openRuleIndices[i], cur, b.openInvokingStates[i]);
		}
		return cur;
	}

	@NotNull
	static FlatCst buildImmutable(@NotNull FlatCstBuilder b) {
		if (b.depth != 0) {
			throw new IllegalStateException("Cannot finish FlatCst with " + b.depth + " open rule frames");
		}
		int n = b.nodeCount;
		int[] kp = Arrays.copyOf(b.kindAndPayload, n);
		int[] par = Arrays.copyOf(b.parentIdx, n);
		int[] fc = Arrays.copyOf(b.firstChild, n);
		int[] ns = Arrays.copyOf(b.nextSibling, n);
		Token[] syn = b.syntheticCount > 0 ? Arrays.copyOf(b.syntheticTokens, b.syntheticCount) : null;
		int[] spNodes = null;
		int[] spStarts = null;
		int[] spStops = null;
		int spCount = b.sparseSpanCount;
		if (spCount > 0) {
			spNodes = Arrays.copyOf(b.sparseRuleNodes, spCount);
			spStarts = Arrays.copyOf(b.sparseStartTok, spCount);
			spStops = Arrays.copyOf(b.sparseStopTok, spCount);
			if (spCount > 1) {
				sortSparseSpans(spNodes, spStarts, spStops, spCount);
			}
		}
		return new FlatCst(kp, par, fc, ns, b.rootIndex, b.tokens, b.ruleNames, syn, spNodes, spStarts, spStops);
	}

	@NotNull
	static Parser requireParser(@NotNull FlatCstBuilder b) {
		if (b.parser == null) {
			throw new IllegalStateException("FlatCstBuilder is not bound to a Parser");
		}
		return b.parser;
	}

	@NotNull
	static TokenStream requireTokens(@NotNull FlatCstBuilder b) {
		if (b.tokens == null) {
			throw new IllegalStateException("FlatCstBuilder has no TokenStream");
		}
		return b.tokens;
	}

	private static void finalizeRuleSpan(@NotNull FlatCstBuilder b, int frameIdx, int node) {
		int startTok = b.openStartTok[frameIdx];
		int stopTok = currentStopTokenIndex(b);
		if (b.tokens != null && (b.firstChild[node] == FlatCst.NONE
			|| b.openFirstLeafTok[frameIdx] != startTok
			|| b.openLastLeafTok[frameIdx] != stopTok)) {
			recordSparseSpan(b, node, startTok, stopTok);
		}
		if (frameIdx > 0) {
			int pFrame = frameIdx - 1;
			if (b.firstChild[b.openNodes[pFrame]] == node) {
				b.openFirstLeafTok[pFrame] = startTok;
			}
			b.openLastLeafTok[pFrame] = stopTok;
		}
	}

	private static int currentStopTokenIndex(@NotNull FlatCstBuilder b) {
		if (b.tokens == null) {
			return FlatCst.NONE;
		}
		if (b.parser != null && FlatCstParserSupport.isMatchedEOF(b.parser)) {
			return FlatCstParserSupport.currentTokenIndex(b.tokens, b.fastCommon);
		}
		if (b.lastConsumedTokIdx >= 0) {
			return b.lastConsumedTokIdx;
		}
		return FlatCstParserSupport.ltMinus1Index(b.tokens, b.fastCommon);
	}

	private static int allocNode(@NotNull FlatCstBuilder b) {
		int n = b.nodeCount;
		if (n == b.kindAndPayload.length) {
			growNodes(b);
		}
		b.firstChild[n] = FlatCst.NONE;
		b.nextSibling[n] = FlatCst.NONE;
		b.nodeCount = n + 1;
		return n;
	}

	private static void attachRuleNode(@NotNull FlatCstBuilder b, int node) {
		if (b.depth == 0) {
			b.parentIdx[node] = FlatCst.NONE;
			b.rootIndex = node;
			return;
		}
		int pFrame = b.depth - 1;
		int parent = b.openNodes[pFrame];
		b.parentIdx[node] = parent;
		int prev = b.openLastChild[pFrame];
		if (prev == FlatCst.NONE) {
			b.firstChild[parent] = node;
		}
		else {
			b.nextSibling[prev] = node;
		}
		b.openLastChild[pFrame] = node;
	}

	private static void attachNode(@NotNull FlatCstBuilder b, int node, int leafTokIdx) {
		attachRuleNode(b, node);
		if (b.depth > 0) {
			int pFrame = b.depth - 1;
			if (b.firstChild[b.openNodes[pFrame]] == node) {
				b.openFirstLeafTok[pFrame] = leafTokIdx;
			}
			b.openLastLeafTok[pFrame] = leafTokIdx;
		}
	}

	private static void growNodes(@NotNull FlatCstBuilder b) {
		int oldCap = b.kindAndPayload.length;
		int newCap = oldCap << 1;
		if (newCap <= oldCap) {
			throw new OutOfMemoryError("FlatCstBuilder exceeded maximum node capacity");
		}
		b.kindAndPayload = Arrays.copyOf(b.kindAndPayload, newCap);
		b.parentIdx = Arrays.copyOf(b.parentIdx, newCap);
		b.firstChild = Arrays.copyOf(b.firstChild, newCap);
		b.nextSibling = Arrays.copyOf(b.nextSibling, newCap);
	}

	private static void growStack(@NotNull FlatCstBuilder b) {
		int newCap = b.openNodes.length << 1;
		b.openNodes = Arrays.copyOf(b.openNodes, newCap);
		b.openInvokingStates = Arrays.copyOf(b.openInvokingStates, newCap);
		b.openRuleIndices = Arrays.copyOf(b.openRuleIndices, newCap);
		b.openStartTok = Arrays.copyOf(b.openStartTok, newCap);
		b.openFirstLeafTok = Arrays.copyOf(b.openFirstLeafTok, newCap);
		b.openLastLeafTok = Arrays.copyOf(b.openLastLeafTok, newCap);
		b.openLastChild = Arrays.copyOf(b.openLastChild, newCap);
		b.openRecPrevSib = Arrays.copyOf(b.openRecPrevSib, newCap);
	}

	private static void recordSparseSpan(@NotNull FlatCstBuilder b, int nodeIdx, int startTok, int stopTok) {
		int n = b.sparseSpanCount;
		int[] nodes = b.sparseRuleNodes;
		if (nodes == null) {
			b.sparseRuleNodes = new int[8];
			b.sparseStartTok = new int[8];
			b.sparseStopTok = new int[8];
		}
		else if (n == nodes.length) {
			int cap = n << 1;
			b.sparseRuleNodes = Arrays.copyOf(nodes, cap);
			b.sparseStartTok = Arrays.copyOf(b.sparseStartTok, cap);
			b.sparseStopTok = Arrays.copyOf(b.sparseStopTok, cap);
		}
		b.sparseRuleNodes[n] = nodeIdx;
		b.sparseStartTok[n] = startTok;
		b.sparseStopTok[n] = stopTok;
		b.sparseSpanCount = n + 1;
	}

	private static int appendSyntheticToken(@NotNull FlatCstBuilder b, @NotNull Token token) {
		int idx = b.syntheticCount;
		Token[] arr = b.syntheticTokens;
		if (arr == null) {
			arr = new Token[4];
			b.syntheticTokens = arr;
		}
		else if (idx == arr.length) {
			arr = Arrays.copyOf(arr, idx << 1);
			b.syntheticTokens = arr;
		}
		arr[idx] = token;
		b.syntheticCount = idx + 1;
		return idx;
	}

	static void sortSparseSpans(int[] nodes, int[] starts, int[] stops, int count) {
		for (int i = (count >>> 1) - 1; i >= 0; i--) {
			siftDown(nodes, starts, stops, count, i);
		}
		for (int end = count - 1; end > 0; end--) {
			int tmpN = nodes[0];
			int tmpS = starts[0];
			int tmpE = stops[0];
			nodes[0] = nodes[end];
			starts[0] = starts[end];
			stops[0] = stops[end];
			nodes[end] = tmpN;
			starts[end] = tmpS;
			stops[end] = tmpE;
			siftDown(nodes, starts, stops, end, 0);
		}
	}

	private static void siftDown(int[] nodes, int[] starts, int[] stops, int size, int root) {
		int movedN = nodes[root];
		int movedS = starts[root];
		int movedE = stops[root];
		int half = size >>> 1;
		int idx = root;
		while (idx < half) {
			int child = (idx << 1) + 1;
			int right = child + 1;
			if (right < size && nodes[right] > nodes[child]) {
				child = right;
			}
			if (movedN >= nodes[child]) {
				break;
			}
			nodes[idx] = nodes[child];
			starts[idx] = starts[child];
			stops[idx] = stops[child];
			idx = child;
		}
		nodes[idx] = movedN;
		starts[idx] = movedS;
		stops[idx] = movedE;
	}
}
