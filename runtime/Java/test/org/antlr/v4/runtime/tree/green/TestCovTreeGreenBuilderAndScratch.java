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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link GreenCstBuilder},
 * {@link GreenCstBuilderOps}, and {@link GreenCstBuilderScratch}.
 */
public class TestCovTreeGreenBuilderAndScratch {

	private static final String[] RULES = new String[] { "root", "expr", "item" };

	private static GreenCst buildSmallSubtree(CharStream cs, int ruleIdx, int tokType, int width) {
		GreenCstBuilder b = new GreenCstBuilder();
		b.enterRule(ruleIdx, 1, 0);
		b.appendToken(tokType, 0, width, 1, false, null, 0, 0, 0);
		b.exitRule(0);
		return b.finish(cs, RULES);
	}

	@Test
	public void testBuilderLifecycleGuardsLeftRecReparentingAndDepthPropagation() {
		CharStream cs = CharStreams.fromString("abcdef");

		// Empty builder -> NONE root; double finish throws; abort is idempotent
		GreenCstBuilder empty = new GreenCstBuilder();
		assertEquals(GreenSlab.NONE, empty.currentRuleNode());
		assertEquals(-1, empty.getLastReusedStopTokIdx());
		empty.setAltNumber(2); // no-op when no active frame
		empty.markError();
		empty.markPredicate();
		empty.recordFullContextDepth(2);
		empty.recordFullContextDepth(0);
		empty.exitRule(0);
		assertFalse(empty.tryReuseRule(0, 1));
		assertFalse(empty.tryReuseRule(0, 1, 2));
		try { empty.pushNewRecursionContext(1, 1); fail(); } catch (IllegalStateException expected) {}

		GreenCst emptyCst = empty.finish(cs, RULES);
		assertEquals(GreenSlab.NONE, emptyCst.getRootIndex());
		assertEquals(0L, emptyCst.getLiveNodeCount());
		try { empty.finish(cs, RULES); fail(); } catch (IllegalStateException expected) {}
		empty.abort(); // already released -> no-op

		// Validation errors on appendToken
		GreenCstBuilder val = new GreenCstBuilder();
		try {
			val.enterRule(0, 1, 0);
			try { val.appendToken(1, 0, -1, 1, false, null, 0, 0, 0); fail(); } catch (IllegalArgumentException expected) {}
			try { val.appendToken(1, 0, 1, -1, false, null, 0, 0, 0); fail(); } catch (IllegalArgumentException expected) {}
			try { val.appendToken(1, 0, 1, 1, false, null, -1, 0, 0); fail(); } catch (IllegalArgumentException expected) {}
			try { val.appendToken(1, 0, 1, 1, false, null, 0, -1, 0); fail(); } catch (IllegalArgumentException expected) {}
			try { val.appendToken(1, 0, 1, 1, false, new long[1], 0, 2, 0); fail(); } catch (IllegalArgumentException expected) {}
			val.exitRule(0);
		}
		finally {
			val.abort();
		}

		// Top-level token without active frame + synthetic without frame
		GreenCstBuilder noFrame = new GreenCstBuilder();
		noFrame.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		noFrame.appendSynthetic(new CommonToken(1, "<missing>"));
		GreenCst nfCst = noFrame.finish(cs, RULES);
		assertEquals(1, nfCst.getRootSlab().getNodeCount());

		// pushNewRecursionContext:
		// (a) root-level reparent (oldParent == NONE)
		GreenCstBuilder bRootLr = new GreenCstBuilder();
		bRootLr.enterRecursionRule(1, 1, 3, 0);
		bRootLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		bRootLr.markPredicate();
		bRootLr.recordFullContextDepth(2);
		bRootLr.pushNewRecursionContext(1, 2);
		bRootLr.appendToken(2, 0, 1, 1, false, null, 0, 0, 1);
		bRootLr.exitRule(1);
		GreenCst rootLrCst = bRootLr.finish(cs, RULES);
		assertTrue(rootLrCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_IS_LEFT_REC_ROOT));
		assertEquals(3, rootLrCst.getRootSlab().getEntryPrecedence(0));
		assertEquals(2, rootLrCst.getRootSlab().getRequiredContextDepth(0));
		assertTrue(rootLrCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_PREDICATE));

		// (b) first-child reparent, (c) second-child via framePrevLastChild, (d) fallback sibling scan
		GreenCstBuilder bChildLr = new GreenCstBuilder();
		bChildLr.enterRule(0, 1, 0);
		// (b) first child of root is left-rec rule
		bChildLr.enterRecursionRule(1, 1, 1, 0);
		bChildLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		bChildLr.pushNewRecursionContext(1, 2);
		bChildLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 1);
		bChildLr.exitRule(1);
		// (c) second child of root is left-rec rule -> uses framePrevLastChild fast link
		bChildLr.enterRecursionRule(1, 1, 2, 2);
		bChildLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 2);
		bChildLr.pushNewRecursionContext(1, 2);
		bChildLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 3);
		bChildLr.exitRule(3);
		// (d) third child: corrupt framePrevLastChild to NONE to force the fallback sibling scan loop
		bChildLr.enterRecursionRule(1, 1, 4, 4);
		bChildLr.appendToken(1, 0, 1, 1, false, null, 0, 0, 4);
		bChildLr.framePrevLastChild[0] = GreenSlab.NONE;
		bChildLr.pushNewRecursionContext(1, 2);
		bChildLr.appendToken(Token.EOF, 0, 0, 1, false, null, 0, 0, 5);
		bChildLr.exitRule(5);
		bChildLr.exitRule(5);
		GreenCst childLrCst = bChildLr.finish(cs, RULES);
		assertTrue(childLrCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_EOF));
		assertEquals(5, childLrCst.getRootSlab().getCharWidth(0));

		// ReuseHook invocation (2-arg & 3-arg) + recordFullContextDepth propagation across 3 frames
		final int[] hookSeen = new int[3];
		GreenCstBuilder bHook = new GreenCstBuilder();
		bHook.setReuseHook(new GreenCstBuilder.ReuseHook() {
			@Override
			public boolean tryReuse(GreenCstBuilder builder, int ruleIndex, int invState, int entryPrecedence) {
				hookSeen[0] = ruleIndex;
				hookSeen[1] = invState;
				hookSeen[2] = entryPrecedence;
				return ruleIndex == 2;
			}
		});
		assertFalse(bHook.tryReuseRule(1, 10));
		assertEquals(1, hookSeen[0]);
		assertEquals(10, hookSeen[1]);
		assertEquals(0, hookSeen[2]);
		assertTrue(bHook.tryReuseRule(2, 20, 5));
		assertEquals(5, hookSeen[2]);
		bHook.enterRule(0, 1, 0);
		bHook.enterRule(1, 1, 0);
		bHook.enterRule(2, 1, 0);
		assertTrue(bHook.currentRuleNode() >= 0);
		bHook.recordFullContextDepth(2); // sets frame 2 -> 2, frame 1 -> 1, stops before frame 0
		bHook.recordFullContextDepth(1); // smaller than existing 2 on frame 2 -> does not overwrite
		bHook.setAltNumber(3);
		bHook.markError();
		bHook.exitRule(0);
		bHook.exitRule(0);
		bHook.exitRule(0);
		GreenCst hookCst = bHook.finish(cs, RULES);
		assertEquals(0, hookCst.getRootSlab().getRequiredContextDepth(0));
		assertEquals(1, hookCst.getRootSlab().getRequiredContextDepth(1));
		assertEquals(2, hookCst.getRootSlab().getRequiredContextDepth(2));
		assertTrue(hookCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_ERROR));
	}

	@Test
	public void testBuilderOpsStubFlatteningMultiSlabInterningSidecarAndStackGrowth() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		GreenSlab slabA = buildSmallSubtree(cs, 2, 1, 1).getRootSlab();
		GreenSlab slabB = buildSmallSubtree(cs, 2, 2, 1).getRootSlab();
		GreenSlab slabC = buildSmallSubtree(cs, 2, 3, 1).getRootSlab();

		// Build intermediate slab whose child 1 is a KIND_SLICE_REF into slabA (tests stub-to-stub flattening!)
		GreenCstBuilder bMid = new GreenCstBuilder();
		bMid.enterRule(0, 1, 0);
		bMid.appendReusedSlice(slabA, 0, 0, 0);
		bMid.exitRule(0);
		GreenSlab midSlab = bMid.finish(cs, RULES).getRootSlab();
		assertEquals(GreenSlab.KIND_SLICE_REF, midSlab.getKind(1));

		// Build a comprehensive tree exercising:
		// - > 16 slices (ensureSliceCap growth + multiple distinct slabs + IdentityHashMap hit & miss + lastRefSlab hit + stub flattening)
		// - > 8 synthetics (ensureSyntheticCap growth)
		// - > 32 trivia records (ensureTriviaCap initial + growth)
		// - > 8 LR roots, > 8 overflow lookahead (> 0xFFFFFF), > 8 reqCtxDepth rules, empty rules
		// - > 64 nesting depth (growFrames + LinearizeState stackNode/stackOut/stackPhase doubling!)
		GreenCstBuilder b = new GreenCstBuilder();
		b.enterRule(0, 1, 0);

		// 1. 20 reused slices across midSlab (stub->slabA), slabA (cache hit), slabB, slabC, slabA (map hit)
		for (int i = 0; i < 20; i++) {
			if (i == 0) {
				b.appendReusedSlice(midSlab, 1, i, i + 1); // flattened directly to slabA!
			}
			else if (i % 3 == 0) {
				b.appendReusedSlice(slabA, 0, i, i + 1);
			}
			else if (i % 3 == 1) {
				b.appendReusedSlice(slabB, 0, i, i + 1);
			}
			else {
				b.appendReusedSlice(slabC, 0, i, i + 1);
			}
		}
		assertEquals(19, b.getLastReusedStopTokIdx());

		// 2. 10 synthetic tokens (> 8 -> ensureSyntheticCap growth)
		for (int i = 0; i < 10; i++) {
			b.appendSynthetic(new CommonToken(1, "<missing-" + i + ">"));
		}

		// 3. 40 trivia records (> 32 -> ensureTriviaCap growth)
		long[] triv = new long[20];
		for (int i = 0; i < 20; i++) {
			triv[i] = GreenSlab.packTriviaRecord(9, 1, 1, false, i == 19);
		}
		b.appendToken(1, 0, 21, 21, false, triv, 0, 20, 40);
		b.appendToken(1, 0, 21, 21, false, triv, 0, 20, 61);

		// 4. 10 rules each with LR root, overflow lookahead, and reqCtxDepth (> 8 -> sidecar doubling!)
		for (int i = 0; i < 10; i++) {
			b.enterRecursionRule(1, 1, i + 1, 70 + i);
			b.recordFullContextDepth(1);
			b.exitRule(70 + i + GreenSlab.OVERFLOW_LOOKAHEAD_SENTINEL + 50); // triggers overflow lookahead!
		}

		// 5. 70 nested rules (> 32 growFrames AND > 64 LinearizeState stack growth AND > 64 growNodes)
		for (int d = 0; d < 70; d++) {
			b.enterRule(2, 1, 100);
		}
		b.appendToken(1, 0, 1, 1, false, null, 0, 0, 100);
		for (int d = 0; d < 70; d++) {
			b.exitRule(100);
		}

		b.exitRule(100);
		GreenCst cst = b.finish(cs, RULES);
		GreenSlab out = cst.getRootSlab();
		assertNotNull(out);
		assertEquals(GreenSlab.KIND_SLICE_REF, out.getKind(1));
		// Flattened stub points directly to slabA, NOT midSlab!
		assertSame(slabA, out.derefSlab(1));
		assertEquals(0, out.derefTargetNode(1));
		assertTrue(cst.getLiveNodeCount() > 100L);
	}

	@Test
	public void testBuilderScratchPoolingCapGrowthAndOverflowGuards() {
		CharStream cs = CharStreams.fromString("ab");

		// safeGrowCap & safeAdd edge cases
		assertEquals(15, GreenCstBuilderScratch.safeGrowCap(10, 0));
		assertEquals(Integer.MAX_VALUE - 8, GreenCstBuilderScratch.safeGrowCap(Integer.MAX_VALUE - 10, 5));
		try {
			GreenCstBuilderScratch.safeGrowCap(Integer.MAX_VALUE - 8, 1);
			fail();
		}
		catch (OutOfMemoryError expected) {}
		assertEquals(7, GreenCstBuilderScratch.safeAdd(3, 4));
		try {
			GreenCstBuilderScratch.safeAdd(Integer.MAX_VALUE, 1);
			fail();
		}
		catch (ArithmeticException expected) {}

		// 1. Prime platform thread pool with default 64-cap builder (with trivia + slices), then reuse!
		GreenSlab target = buildSmallSubtree(cs, 2, 1, 1).getRootSlab();
		GreenCstBuilder b1 = new GreenCstBuilder(64);
		b1.enterRule(0, 1, 0);
		b1.appendReusedSlice(target, 0, 0, 0);
		long[] oneTriv = new long[] { GreenSlab.packTriviaRecord(9, 1, 1, false, true) };
		b1.appendToken(1, 0, 2, 2, false, oneTriv, 0, 1, 2);
		b1.exitRule(2);
		b1.finish(cs, RULES);

		// 2. Borrow pool when requested cap > pooled cap (256 > 64) -> keeps pooled stacks/sidecars, allocates bigger node arrays
		GreenCstBuilder b2 = new GreenCstBuilder(256);
		assertEquals(256, b2.kindAndPayload.length);
		assertNotNull(b2.triviaRecords);
		assertNotNull(b2.sliceSlabs);
		// Grow frame stack beyond MAX_POOLED_STACK_CAP (256) so releaseScratch drops uniformFrames to null
		for (int d = 0; d < 260; d++) {
			b2.enterRule(2, 1, 0);
		}
		for (int d = 0; d < 260; d++) {
			b2.exitRule(0);
		}
		b2.abort();

		// 3. Next builder borrows bundle whose frame arrays were cleared to null -> triggers fallback stack alloc in initPooledStacksAndSidecars
		GreenCstBuilder b3 = new GreenCstBuilder(128);
		assertEquals(GreenCstBuilder.INITIAL_STACK_CAP, b3.frameNode.length);
		// Grow node arrays beyond MAX_POOLED_NODE_CAP (32768) -> releaseScratch restores prevBundle instead of storing oversized arrays
		b3.kindAndPayload = new int[40000];
		b3.abort();

		// 4. Direct unpooled large capacity (> MAX_POOLED_NODE_CAP)
		GreenCstBuilder bHuge = new GreenCstBuilder(33000);
		assertEquals(33000, bHuge.kindAndPayload.length);
		bHuge.enterRule(0, 1, 0);
		bHuge.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		bHuge.exitRule(0);
		GreenCst hugeCst = bHuge.finish(cs, RULES);
		assertEquals(2L, hugeCst.getLiveNodeCount());

		// 5. Grow slices beyond original pooled slice array so releaseScratch clears both new and prevBundle[13]
		GreenCstBuilder bSlice = new GreenCstBuilder(64);
		bSlice.enterRule(0, 1, 0);
		for (int i = 0; i < 20; i++) {
			bSlice.appendReusedSlice(target, 0, i, i);
		}
		bSlice.exitRule(20);
		bSlice.finish(cs, RULES);

		// 6. Non-uniform slice array lengths (sliceTargetNodes == null) cleared safely on release
		GreenCstBuilder bOdd = new GreenCstBuilder(64);
		bOdd.sliceSlabs = new Object[16];
		bOdd.sliceTargetNodes = null;
		bOdd.abort();
	}

	@Test
	public void testScratchUniformityAllArrayMismatchBranchesAndGreenCstEdgeCases() {
		CharStream cs = CharStreams.fromString("ab");
		GreenSlab target = buildSmallSubtree(cs, 2, 1, 1).getRootSlab();

		// 1. Exercise every single mismatch arm of GreenCstBuilderScratch.hasUniformNodeArrays (9 node arrays, B271)!
		for (int which = 0; which < 9; which++) {
			GreenCstBuilder b = new GreenCstBuilder(64);
			int[] wrong = new int[3];
			switch (which) {
			case 0: b.firstChild = wrong; break;
			case 1: b.nextSibling = wrong; break;
			case 2: b.lastChild = wrong; break;
			case 3: b.charWidth = wrong; break;
			case 4: b.tokenWidth = wrong; break;
			case 5: b.metaFlags = wrong; break;
			case 6: b.lookaheadDelta = wrong; break;
			case 7: b.entryPrecedence = wrong; break;
			default: b.reqCtxDepth = wrong; break;
			}
			b.abort();
			assertNull(b.poolBundle);
		}

		// 2. Exercise every mismatch arm of hasUniformFrameArrays (B284) + initPooledStacksAndSidecars (B89/B90)!
		for (int which = 0; which < 3; which++) {
			GreenCstBuilder b = new GreenCstBuilder(64);
			int[] wrong = new int[3];
			if (which == 0) {
				b.frameMaxReadTok = wrong;
			}
			else if (which == 1) {
				b.frameStopTok = wrong;
			}
			else {
				b.framePrevLastChild = wrong;
			}
			b.abort();
			assertNull(b.poolBundle);
		}

		// 3. Exercise ensureSliceCap with sliceSlabs != null && sliceTargetNodes == null (B154),
		//    plus oversized slices (> 256) and oversized triviaRecords (> 1024) and mismatched sliceTargetNodes (B236/238/241/245)!
		GreenCstBuilder bSide = new GreenCstBuilder(64);
		bSide.sliceSlabs = new Object[16];
		bSide.sliceTargetNodes = null;
		GreenCstBuilderScratch.ensureSliceCap(bSide);
		assertNotNull(bSide.sliceTargetNodes);
		bSide.sliceSlabs = new Object[300];
		bSide.sliceTargetNodes = new int[300];
		bSide.triviaRecords = new long[2048];
		bSide.abort();

		GreenCstBuilder bMis = new GreenCstBuilder(64);
		bMis.sliceSlabs = new Object[16];
		bMis.sliceTargetNodes = new int[8]; // length mismatch -> B238/241!
		bMis.abort();

		// 4. Separate prevBundle[13] cleared on releaseScratch (B223):
		GreenCstBuilder bPrev = new GreenCstBuilder(64);
		Object[] syntheticBundle = new Object[17];
		Object[] oldSlices = new Object[] { target };
		syntheticBundle[13] = oldSlices;
		bPrev.poolBundle = syntheticBundle;
		bPrev.sliceSlabs = new Object[16];
		bPrev.sliceTargetNodes = new int[16];
		bPrev.abort();
		assertNull(oldSlices[0]);

		// 5. GreenCst empty / synthetic-null-text / EOF-text / compact-noop branches (B227/245/342/373/377):
		GreenCst empty = new GreenCstBuilder().finish(cs, RULES);
		assertNull(empty.getRootRedNode());
		assertSame(empty, empty.compact());
		assertEquals("", empty.toStringTree());

		GreenCstBuilder synB = new GreenCstBuilder();
		synB.enterRule(0, 0, 0);
		CommonToken nullTextTok = new CommonToken(1, (String) null) {
			@Override public String getText() { return null; }
		};
		synB.appendSynthetic(nullTextTok);
		synB.appendToken(Token.EOF, 0, 0, 1, false, null, 0, 0, 0);
		synB.exitRule(0);
		GreenCst synCst = synB.finish(cs, RULES);
		String sTree = synCst.toStringTree();
		assertTrue(sTree.contains("<missing>"));
		assertTrue(sTree.contains("<EOF>"));
		assertSame(synCst, synCst.compact());

		// Also verify non-empty target slice compact retains trivia & nodes cleanly + GreenCstBuilder edge branches (B123/278/404/409/412).
		GreenCstBuilder rB = new GreenCstBuilder();
		assertFalse(rB.tryReuseRule(0, 0)); // reuseHook == null (B123)
		rB.recordFullContextDepth(1);       // frameTop < 0 (B278)
		rB.enterRule(0, 0, 0);
		rB.recordFullContextDepth(0);       // poppedFrames <= 0 (B278)
		rB.appendReusedSlice(target, 0, 5, 10);
		rB.appendReusedSlice(target, 0, 2, 4); // mappedStop <= frameStop && mappedMaxRead <= frameMaxRead (B409/412)!
		rB.exitRule(10);
		// Root-level reused slice when frameTop < 0 (B404):
		GreenCstBuilder rootSliceB = new GreenCstBuilder();
		rootSliceB.appendReusedSlice(target, 0, 0, 0);
		assertEquals(0, rootSliceB.finish(cs, RULES).compact().getRootSlab().getReferencedSlabCount());
		GreenCst rCst = rB.finish(cs, RULES);
		assertEquals(0, rCst.compact().getRootSlab().getReferencedSlabCount());
	}

	@Test
	public void testBuilderOpsUnderestimatedCapacityGrowthAndScratchBundleValidation() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		GreenSlab target = buildSmallSubtree(cs, 2, 1, 1).getRootSlab();

		// 1. GreenCstBuilderOps.linearizeAndFinish: rootBuildIdx >= 0 with nodeCount == 0 (L40)
		GreenCstBuilder zeroNodes = new GreenCstBuilder();
		try {
			GreenCst emptyByCount = GreenCstBuilderOps.linearizeAndFinish(zeroNodes, 0, cs, RULES);
			assertEquals(GreenSlab.NONE, emptyByCount.getRootIndex());
			assertEquals(0L, emptyByCount.getLiveNodeCount());
			zeroNodes.enterRule(0, 1, 0);
			zeroNodes.exitRule(0);
			GreenCst emptyByRoot = GreenCstBuilderOps.linearizeAndFinish(zeroNodes, -1, cs, RULES);
			assertEquals(GreenSlab.NONE, emptyByRoot.getRootIndex());
		}
		finally {
			zeroNodes.abort();
		}

		// 2. GreenCstBuilderOps.allocOutSlot growth (L169-175) & ensureRefCapacity null-init + doubling (L238-249, L333-335):
		//    Build a root rule with 17 reused slices (18 nodes), then under-estimate nodeCount=2 and sliceCount=0
		//    so LinearizeState dynamically resizes outKp..outMf (est=8 -> 20) and allocates (16) then doubles (32) ref arrays,
		//    producing refCount(17) < refSlabIdxArr.length(32) on buildSlab!
		GreenCstBuilder underEst = new GreenCstBuilder();
		try {
			underEst.enterRule(0, 1, 0);
			for (int i = 0; i < 17; i++) {
				underEst.appendReusedSlice(target, 0, i, i);
			}
			underEst.exitRule(16);
			int savedNodes = underEst.nodeCount;
			int savedSlices = underEst.sliceCount;
			assertEquals(18, savedNodes);
			assertEquals(17, savedSlices);
			underEst.nodeCount = 2;
			underEst.sliceCount = 0;
			GreenCst grown = GreenCstBuilderOps.linearizeAndFinish(underEst, 0, cs, RULES);
			underEst.nodeCount = savedNodes;
			underEst.sliceCount = savedSlices;
			assertEquals(18, grown.getRootSlab().getNodeCount());
			assertEquals(1, grown.getRootSlab().getReferencedSlabCount());
			assertEquals(1L + 17L * 2L, grown.getLiveNodeCount());
		}
		finally {
			underEst.abort();
		}

		// Also exercise public detached-slice path: b.sliceCount == 2 > emitted refCount == 1 -> L333-335 trim copies!
		GreenCstBuilder detached = new GreenCstBuilder();
		detached.enterRule(0, 1, 0);
		detached.appendReusedSlice(target, 0, 0, 0);
		detached.exitRule(0);
		detached.appendReusedSlice(target, 0, 1, 1); // frameTop < 0 with rootBuildIdx already set -> detached!
		GreenCst detCst = detached.finish(cs, RULES);
		assertEquals(2, detCst.getRootSlab().getNodeCount());
		assertEquals(1, detCst.getRootSlab().getReferencedSlabCount());

		// 3. GreenCstBuilderScratch.initPooledStacksAndSidecars all 6 remaining mismatch arms (L90):
		//    Seed thread-local SCRATCH_POOL via releaseScratch's prevBundle restore path (oversized node array),
		//    testing fm==null, fs==null, fp==null, fn.len!=fm.len, fn.len!=fs.len, fn.len!=fp.len!
		int[] ok32 = new int[32];
		int[] bad16 = new int[16];
		int[][][] frameCases = new int[][][] {
			{ ok32, null, ok32, ok32 },
			{ ok32, ok32, null, ok32 },
			{ ok32, ok32, ok32, null },
			{ ok32, bad16, ok32, ok32 },
			{ ok32, ok32, bad16, ok32 },
			{ ok32, ok32, ok32, bad16 }
		};
		for (int[][] fc : frameCases) {
			Object[] bundle = new Object[17];
			for (int i = 0; i < 10; i++) {
				bundle[i] = new int[64];
			}
			bundle[10] = fc[0];
			bundle[11] = fc[1];
			bundle[12] = fc[2];
			bundle[16] = fc[3];
			GreenCstBuilder seeder = new GreenCstBuilder(64);
			seeder.poolBundle = bundle;
			seeder.kindAndPayload = new int[40_000]; // > MAX_POOLED_NODE_CAP -> puts bundle directly into SCRATCH_POOL!
			seeder.abort();

			GreenCstBuilder consumer = new GreenCstBuilder(64);
			assertEquals(GreenCstBuilder.INITIAL_STACK_CAP, consumer.frameNode.length);
			assertEquals(consumer.frameNode.length, consumer.frameMaxReadTok.length);
			assertEquals(consumer.frameNode.length, consumer.frameStopTok.length);
			assertEquals(consumer.frameNode.length, consumer.framePrevLastChild.length);
			consumer.abort();
		}

		// 4. GreenCstBuilderScratch.releaseScratch oversized slices (> 32,768), oversized trivia (> 65,536),
		//    and undersized prevBundle (length < 17) with both prevBundle != null and prevBundle == null (L236/238/245/248):
		GreenCstBuilder overWithPrev = new GreenCstBuilder(64);
		Object[] validPrev = new Object[17];
		validPrev[13] = new Object[16];
		validPrev[14] = new int[16];
		validPrev[15] = new long[32];
		overWithPrev.poolBundle = validPrev;
		overWithPrev.sliceSlabs = new Object[32_769];
		overWithPrev.sliceTargetNodes = new int[32_769];
		overWithPrev.triviaRecords = new long[65_537];
		overWithPrev.abort();
		assertNull(overWithPrev.poolBundle);

		GreenCstBuilder overNoPrev = new GreenCstBuilder(64);
		overNoPrev.poolBundle = null;
		overNoPrev.sliceSlabs = new Object[32_769];
		overNoPrev.sliceTargetNodes = new int[32_769];
		overNoPrev.triviaRecords = new long[65_537];
		overNoPrev.abort();

		GreenCstBuilder shortPrev = new GreenCstBuilder(64);
		shortPrev.poolBundle = new Object[10]; // length < BUNDLE_LEN (17) -> L248!
		shortPrev.sliceSlabs = new Object[16];
		shortPrev.sliceTargetNodes = new int[16];
		shortPrev.triviaRecords = new long[32];
		shortPrev.abort();

		// 5. GreenCstBuilder remaining branches: tryReuseRule(2-arg) returning true (L123),
		//    pushNewRecursionContext wrong framePrevLastChild & non-last sibling (L214/219/227),
		//    appendToken triviaLen==0 with non-null array & triviaCount overflow > META_PAYLOAD_MASK (L333):
		GreenCstBuilder bEdge = new GreenCstBuilder();
		bEdge.setReuseHook(new GreenCstBuilder.ReuseHook() {
			@Override
			public boolean tryReuse(GreenCstBuilder builder, int ruleIndex, int invState, int entryPrecedence) {
				return true;
			}
		});
		assertTrue(bEdge.tryReuseRule(0, 1));
		bEdge.enterRule(0, 1, 0);
		int firstTok = bEdge.appendToken(1, 0, 1, 1, false, new long[1], 0, 0, 0); // packedTrivia != null, triviaLen == 0!
		bEdge.enterRecursionRule(1, 1, 2, 1);
		bEdge.appendToken(1, 0, 1, 1, false, null, 0, 0, 1);
		// Point framePrevLastChild to an unrelated node (root 0, whose nextSibling is NONE != oldChild)
		bEdge.framePrevLastChild[0] = 0;
		// Advance lastChild[0] artificially to a different node so lastChild[oldParent] != oldChild (L227)
		int oldChildNode = bEdge.currentRuleNode();
		bEdge.lastChild[0] = firstTok;
		bEdge.pushNewRecursionContext(1, 2);
		// Also test scan reaching NONE without finding oldChild (L219, L222): detach oldChild from firstChild chain
		int savedFc = bEdge.firstChild[0];
		bEdge.firstChild[0] = firstTok;
		bEdge.nextSibling[firstTok] = GreenSlab.NONE;
		bEdge.framePrevLastChild[0] = GreenSlab.NONE;
		bEdge.pushNewRecursionContext(1, 3);
		bEdge.firstChild[0] = savedFc;
		assertEquals(1, firstTok);
		assertEquals(2, oldChildNode);
		assertEquals(5, bEdge.currentRuleNode());
		bEdge.exitRule(1);
		// Trivia overflow guard: triviaCount == META_PAYLOAD_MASK -> nextTriviaCount > META_PAYLOAD_MASK omits FLAG_HAS_TRIVIA
		int savedTrivia = bEdge.triviaCount;
		bEdge.triviaCount = GreenSlab.META_PAYLOAD_MASK;
		long[] oneTriv = new long[] { GreenSlab.packTriviaRecord(9, 1, 1, false, true) };
		int ovTok = bEdge.appendToken(1, 0, 1, 1, false, oneTriv, 0, 1, 2);
		assertEquals(0, bEdge.metaFlags[ovTok] & GreenSlab.FLAG_HAS_TRIVIA);
		bEdge.triviaCount = savedTrivia;
		bEdge.exitRule(2);
		bEdge.abort();
	}

	@Test
	public void testScratchPoolClearedAndShortBundles() throws Exception {
		// GreenCstBuilderScratch L207: borrowScratch encountering cleared SoftReference & short bundle (< BUNDLE_LEN)
		java.lang.reflect.Field poolField = GreenCstBuilderScratch.class.getDeclaredField("SCRATCH_POOL");
		poolField.setAccessible(true);
		java.lang.reflect.Field lenField = GreenCstBuilderScratch.class.getDeclaredField("BUNDLE_LEN");
		lenField.setAccessible(true);
		int bundleLen = lenField.getInt(null);
		@SuppressWarnings("unchecked")
		ThreadLocal<Object[]> scratchTl = (ThreadLocal<Object[]>) poolField.get(null);
		Object[] holder = scratchTl.get();
		Object savedHolder = holder[0];
		try {
			holder[0] = new java.lang.ref.SoftReference<Object[]>(null);
			GreenCstBuilder bCleared = new GreenCstBuilder();
			assertNotNull(bCleared.kindAndPayload);
			assertNull(bCleared.poolBundle);
			bCleared.abort();
			assertTrue(holder[0] instanceof java.lang.ref.SoftReference);
			@SuppressWarnings("unchecked")
			Object[] returnedCleared = ((java.lang.ref.SoftReference<Object[]>) holder[0]).get();
			assertNotNull(returnedCleared);
			assertEquals(bundleLen, returnedCleared.length);

			Object[] shortArr = new Object[4];
			holder[0] = new java.lang.ref.SoftReference<Object[]>(shortArr);
			GreenCstBuilder bShort = new GreenCstBuilder();
			assertNotNull(bShort.kindAndPayload);
			assertNotSame(shortArr, bShort.poolBundle);
			assertNull(bShort.poolBundle);
			bShort.abort();
			assertTrue(holder[0] instanceof java.lang.ref.SoftReference);
			@SuppressWarnings("unchecked")
			Object[] returnedShort = ((java.lang.ref.SoftReference<Object[]>) holder[0]).get();
			assertNotNull(returnedShort);
			assertNotSame(shortArr, returnedShort);
			assertEquals(bundleLen, returnedShort.length);
		}
		finally {
			holder[0] = savedHolder;
		}
	}
}
