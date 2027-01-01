/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link GreenCst} (creation guards,
 * defensive copying, text slicing, {@link GreenCst#compact()} across slice-ref
 * DAGs, metadata/trivia/synthetic/overflow compaction, auto-compaction
 * thresholds, deep {@code > 64} stacks, and {@link GreenCst#toStringTree()}).
 */
public class TestCovTreeGreenCst {

	private static GreenSlab emptySlab() {
		return new GreenSlab(new int[0], new int[0], new int[0], new int[0], new int[0],
			null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

	private static GreenSlab singleTokenSlab(int tokenType, int charWidth) {
		return new GreenSlab(
			new int[] { GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, tokenType) },
			new int[] { 1 },
			new int[] { charWidth },
			new int[] { 1 },
			new int[] { 0 },
			null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

	@Test
	public void testCreateGuardsAccessorsGetTextAndEmptyTree() {
		CharStream cs = CharStreams.fromString("ab\ncd");
		GreenSlab empty = emptySlab();
		GreenSlab single = singleTokenSlab(1, 2);

		// Null & range validation
		try {
			GreenCst.create(null, 0, cs, null, 1);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
		}
		try {
			GreenCst.create(single, 0, null, null, 1);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
		}
		try {
			GreenCst.create(single, -2, cs, null, 1);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}
		try {
			GreenCst.create(single, 1, cs, null, 1);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}

		// Empty tree (rootIndex == NONE)
		GreenCst emptyCst = GreenCst.create(empty, GreenSlab.NONE, cs, null, 0);
		assertSame(empty, emptyCst.getRootSlab());
		assertEquals(GreenSlab.NONE, emptyCst.getRootIndex());
		assertSame(cs, emptyCst.getCharStream());
		assertNull(emptyCst.getRuleNames());
		assertNull(emptyCst.getRuleNameInternal(0));
		assertEquals(0L, emptyCst.getLiveNodeCount());
		assertEquals(0L, emptyCst.getTotalPinnedSlabNodes());
		assertNull(emptyCst.getRootRedNode());
		assertSame(emptyCst, emptyCst.compact());
		assertEquals("", emptyCst.toStringTree());

		// Defensive ruleNames copy + getText edge cases + cached LineIndex
		String[] origNames = new String[] { "prog", "stmt" };
		GreenCst cst = GreenCst.create(single, 0, cs, origNames, 1);
		origNames[0] = "MUTATED";
		assertArrayEquals(new String[] { "prog", "stmt" }, cst.getRuleNames());
		assertEquals("prog", cst.getRuleNameInternal(0));
		assertNull(cst.getRuleNameInternal(-1));
		assertNull(cst.getRuleNameInternal(5));
		assertEquals("", cst.getText(0, 0));
		assertEquals("", cst.getText(0, -1));
		assertEquals("", cst.getText(-1, 2));
		assertEquals("", cst.getText(5, 1));
		assertEquals("ab", cst.getText(0, 2));
		assertEquals("cd", cst.getText(3, 99)); // clamped to charStream.size()
		long lc1 = cst.resolveLineAndCharPos(3);
		long lc2 = cst.resolveLineAndCharPos(4); // hits cached LineIndex
		assertEquals(2, (int) (lc1 >>> 32));
		assertEquals(0, (int) lc1);
		assertEquals(2, (int) (lc2 >>> 32));
		assertEquals(1, (int) lc2);
		assertSame(cst, cst.compact()); // referencedSlabCount == 0 -> no-op
	}

	@Test
	public void testCompactRichMetadataTriviaSyntheticsSliceRefRootAndGrowth() {
		// Build a referenced child slab containing:
		//   - 10 LR + overflow-lookahead + requiredContextDepth rules (exceeds initial capacity 8 in addLr/addOv/addReqCtx!)
		//   - 10 tokens/errors with 2 trivia records each (20 records > initial capacity 16 in CompactSink.trivia!)
		//   - 1 empty rule (subtreeCount == 1)
		//   - 2 synthetic tokens (one with text, one with null text)
		//   - 1 EOF token
		//   - 1 token with FLAG_HAS_TRIVIA pointing to invalid/empty trivia (clears FLAG_HAS_TRIVIA cleanly)
		final int pairs = 10;
		// Root rule(0) wraps: 10 * [rule(sub=2) -> tok(with 2 trivia)] + emptyRule + syn1 + syn2 + badTriviaErr + eofTok
		// Total nodes in childSlab: 1 + 20 + 1 + 2 + 1 + 1 = 26
		int total = 1 + pairs * 2 + 5;
		int[] kp = new int[total];
		int[] sub = new int[total];
		int[] cw = new int[total];
		int[] tw = new int[total];
		int[] mf = new int[total];

		long[] trivia = new long[pairs * 2];
		int[] lrNodes = new int[pairs];
		int[] lrPrecs = new int[pairs];
		int[] ovNodes = new int[pairs];
		int[] ovDeltas = new int[pairs];
		int[] ctxNodes = new int[pairs];
		int[] ctxDepths = new int[pairs];

		StringBuilder doc = new StringBuilder();
		int idx = 0;
		kp[idx] = GreenSlab.packRule(0, 0);
		sub[idx] = total;
		idx++;
		for (int i = 0; i < pairs; i++) {
			int rIdx = idx++;
			kp[rIdx] = GreenSlab.packRule(1, i);
			sub[rIdx] = 2;
			cw[rIdx] = 3; // " x "
			tw[rIdx] = 1;
			mf[rIdx] = GreenSlab.FLAG_IS_LEFT_REC_ROOT | GreenSlab.FLAG_HAS_OVERFLOW_LOOKAHEAD | GreenSlab.OVERFLOW_LOOKAHEAD_SENTINEL;
			lrNodes[i] = rIdx;
			lrPrecs[i] = i + 1;
			ovNodes[i] = rIdx;
			ovDeltas[i] = 1000 + i;
			ctxNodes[i] = rIdx;
			ctxDepths[i] = i + 2;

			int tIdx = idx++;
			int kind = (i % 2 == 0) ? GreenSlab.KIND_TOKEN : GreenSlab.KIND_ERROR;
			kp[tIdx] = GreenSlab.packToken(kind, 0, 1);
			sub[tIdx] = 1;
			cw[tIdx] = 3;
			tw[tIdx] = 1;
			mf[tIdx] = GreenSlab.FLAG_HAS_TRIVIA | (i * 2);
			trivia[i * 2] = GreenSlab.packTriviaRecord(9, 1, 1, false, false);
			trivia[i * 2 + 1] = GreenSlab.packTriviaRecord(9, 1, 1, true, true);
			doc.append(" x ");
		}
		// Empty rule (sub == 1)
		int emptyRuleIdx = idx++;
		kp[emptyRuleIdx] = GreenSlab.packRule(2, 0);
		sub[emptyRuleIdx] = 1;
		cw[emptyRuleIdx] = 0;
		tw[emptyRuleIdx] = 0;

		// Two synthetics (one named, one with null text -> "<missing>")
		int syn1Idx = idx++;
		kp[syn1Idx] = GreenSlab.packSynthetic(0);
		sub[syn1Idx] = 1;
		int syn2Idx = idx++;
		kp[syn2Idx] = GreenSlab.packSynthetic(1);
		sub[syn2Idx] = 1;

		// Error token with FLAG_HAS_TRIVIA but out-of-range trivia index -> stripped cleanly on compact
		int badTrivIdx = idx++;
		kp[badTrivIdx] = GreenSlab.packToken(GreenSlab.KIND_ERROR, 0, 1);
		sub[badTrivIdx] = 1;
		cw[badTrivIdx] = 1;
		tw[badTrivIdx] = 1;
		mf[badTrivIdx] = GreenSlab.FLAG_HAS_TRIVIA | 9999;
		doc.append("!");

		// EOF token
		int eofIdx = idx++;
		kp[eofIdx] = GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, Token.EOF);
		sub[eofIdx] = 1;
		cw[eofIdx] = 0;
		tw[eofIdx] = 1;

		cw[0] = doc.length();
		tw[0] = pairs + 2;

		Token[] synthetics = new Token[] { new CommonToken(1, "<synA>"), new CommonToken(1, null) };
		GreenSlab childSlab = new GreenSlab(
			kp, sub, cw, tw, mf, synthetics,
			null, null, null, null, null,
			trivia, lrNodes, lrPrecs, ovNodes, ovDeltas, ctxNodes, ctxDepths);

		// Parent slab whose ROOT is itself a KIND_SLICE_REF into childSlab (exercises root slice-ref deref in getRootRedNode & compact!)
		GreenSlab refRootSlab = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) },
			new int[] { 1 },
			new int[] { doc.length() },
			new int[] { pairs + 2 },
			new int[] { 0 },
			null,
			new GreenSlab[] { childSlab },
			new int[] { 0 },
			new int[] { 0 },
			new int[] { 0 },
			new long[] { total - 1 },
			null, null, null, null, null, null, null);

		CharStream cs = CharStreams.fromString(doc.toString());
		// Pass liveNodeCount = total so create() does NOT auto-compact yet (pinned = 27 <= 2*26 = 52)
		GreenCst uncompacted = GreenCst.create(refRootSlab, 0, cs, new String[] { "prog", "expr", "empty" }, total);
		assertEquals(1, uncompacted.getRootSlab().getReferencedSlabCount());
		RedNode rootRed = uncompacted.getRootRedNode();
		assertEquals(GreenSlab.KIND_RULE, rootRed.getKind());
		String treeBefore = uncompacted.toStringTree();
		assertTrue(treeBefore.contains("<synA>"));
		assertTrue(treeBefore.contains("<missing>"));
		assertTrue(treeBefore.contains("<EOF>"));
		assertTrue(treeBefore.contains("empty"));

		// Explicit compact() produces flat slab with 0 referenced slabs and identical metadata + LISP tree
		GreenCst compacted = uncompacted.compact();
		assertNotSame(uncompacted, compacted);
		assertEquals(0, compacted.getRootSlab().getReferencedSlabCount());
		assertEquals(total, compacted.getRootSlab().getNodeCount());
		assertEquals(treeBefore, compacted.toStringTree());
		GreenSlab flat = compacted.getRootSlab();
		// Verify LR precedence, overflow lookahead, required context depth, trivia, and stripped invalid trivia survived
		for (int i = 0; i < pairs; i++) {
			int rIdx = 1 + i * 2;
			assertEquals(i + 1, flat.getEntryPrecedence(rIdx));
			assertEquals(1000 + i, flat.getLookaheadTokDelta(rIdx));
			assertEquals(i + 2, flat.getRequiredContextDepth(rIdx));
			assertEquals(2, flat.getTriviaCount(rIdx + 1));
		}
		assertEquals(0, flat.metaFlags[badTrivIdx] & GreenSlab.FLAG_HAS_TRIVIA);

		// Auto-compaction triggered by pinned > 2 * liveNodeCount!
		GreenCst autoCompacted = GreenCst.create(refRootSlab, 0, cs, new String[] { "prog", "expr", "empty" }, 2);
		assertEquals(0, autoCompacted.getRootSlab().getReferencedSlabCount());
		assertEquals(total, autoCompacted.getRootSlab().getNodeCount());
	}

	@Test
	public void testDeepNestingOver64AndAutoCompactionOver64Slabs() {
		// 1. Deep rule nesting (depth 70 > initial stack 64) containing an inner KIND_SLICE_REF!
		GreenSlab leafSlab = singleTokenSlab(1, 1);
		int depth = 70;
		int totalNodes = depth + 1;
		int[] kp = new int[totalNodes];
		int[] sub = new int[totalNodes];
		int[] cw = new int[totalNodes];
		int[] tw = new int[totalNodes];
		int[] mf = new int[totalNodes];
		for (int i = 0; i < depth; i++) {
			kp[i] = GreenSlab.packRule(i, 0);
			sub[i] = totalNodes - i;
			cw[i] = 1;
			tw[i] = 1;
		}
		kp[depth] = GreenSlab.packSliceRef(0);
		sub[depth] = 1;
		cw[depth] = 1;
		tw[depth] = 1;

		GreenSlab deepSlab = new GreenSlab(
			kp, sub, cw, tw, mf, null,
			new GreenSlab[] { leafSlab },
			new int[] { 0 }, new int[] { 0 },
			new int[] { depth }, new long[] { 0L },
			null, null, null, null, null, null, null);

		CharStream cs = CharStreams.fromString("z");
		// ruleNames == null exercises "rule_N" fallback + >64 depth closeCounts growth in toStringTree()
		GreenCst deepCst = GreenCst.create(deepSlab, 0, cs, null, totalNodes);
		String treeBefore = deepCst.toStringTree();
		assertTrue(treeBefore.startsWith("(rule_0 (rule_1 "));
		assertTrue(treeBefore.contains("(rule_69 z)"));

		// compact() exercises >64 stack growth for both KIND_RULE and KIND_SLICE_REF
		GreenCst deepCompacted = deepCst.compact();
		assertEquals(0, deepCompacted.getRootSlab().getReferencedSlabCount());
		assertEquals(totalNodes, deepCompacted.getRootSlab().getNodeCount());
		assertEquals(treeBefore, deepCompacted.toStringTree());

		// 2. Auto-compaction triggered by transitiveRefSlabs > MAX_REFERENCED_SLABS_BEFORE_COMPACT (65 slabs!)
		int nSlabs = GreenCst.MAX_REFERENCED_SLABS_BEFORE_COMPACT + 1;
		GreenSlab[] refs = new GreenSlab[nSlabs];
		int[] refS = new int[nSlabs];
		int[] refT = new int[nSlabs];
		int[] stubNodes = new int[nSlabs];
		long[] stubExtra = new long[nSlabs];
		int[] mKp = new int[nSlabs + 1];
		int[] mSub = new int[nSlabs + 1];
		int[] mCw = new int[nSlabs + 1];
		int[] mTw = new int[nSlabs + 1];
		int[] mMf = new int[nSlabs + 1];
		mKp[0] = GreenSlab.packRule(0, 0);
		mSub[0] = nSlabs + 1;
		mCw[0] = nSlabs;
		mTw[0] = nSlabs;
		char[] zs = new char[nSlabs];
		Arrays.fill(zs, 'z');
		for (int i = 0; i < nSlabs; i++) {
			refs[i] = singleTokenSlab(1, 1);
			refS[i] = i;
			refT[i] = 0;
			stubNodes[i] = i + 1;
			stubExtra[i] = 0L;
			mKp[i + 1] = GreenSlab.packSliceRef(i);
			mSub[i + 1] = 1;
			mCw[i + 1] = 1;
			mTw[i + 1] = 1;
		}
		GreenSlab manyRefSlab = new GreenSlab(
			mKp, mSub, mCw, mTw, mMf, null,
			refs, refS, refT, stubNodes, stubExtra,
			null, null, null, null, null, null, null);
		// Huge liveNodeCount so ONLY transitiveRefSlabs > 64 triggers auto-compaction!
		GreenCst autoBySlabCount = GreenCst.create(
			manyRefSlab, 0, CharStreams.fromString(new String(zs)), new String[] { "r" }, 10_000L);
		assertEquals(0, autoBySlabCount.getRootSlab().getReferencedSlabCount());
		assertEquals(nSlabs + 1, autoBySlabCount.getRootSlab().getNodeCount());
	}
}
