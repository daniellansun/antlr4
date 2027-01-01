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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link RedCursor},
 * {@link RedNode}, {@link GreenSlab}, {@link GreenSlabOps},
 * {@link GreenCst}, {@link GreenCstBuilder}, and {@link GreenCstBuilderScratch}.
 */
public class TestCovTreeGreenIter5 {

	private static final String[] RULES = new String[] { "r0", "r1", "expr" };

	@Test
	public void testRedCursorGapFallbackRedNodeAndGreenSlabGetters() {
		CharStream cs = CharStreams.fromString("abcdefghij");

		// 1. Construct a GreenSlab where root rule covers [0..10) but sole child token covers only [0..4),
		//    exercising RedCursor.findNodeAtCharOffset unmatched child fallback (L343, L347-348) & empty-root branches!
		long trivRec = GreenSlab.packTriviaRecord(9, 1, 2, false, true);
		GreenSlab gapSlab = new GreenSlab(
			new int[] {
				(GreenSlab.KIND_RULE << GreenSlab.KIND_SHIFT) | 0,
				(GreenSlab.KIND_TOKEN << GreenSlab.KIND_SHIFT) | 1
			},
			new int[] { 2, 1 },
			new int[] { 10, 4 },
			new int[] { 1, 1 },
			new int[] { 0, GreenSlab.FLAG_HAS_TRIVIA },
			null, null, null, null, null, null,
			new long[] { trivRec },
			null, null, null, null, null, null
		);
		// GreenSlab.getTriviaRecord (L467) + edge-guard branches (L359, L388, L415, L420, L431, L446)
		assertEquals(trivRec, gapSlab.getTriviaRecord(0));
		assertNull(gapSlab.getSyntheticToken(0));
		try {
			gapSlab.derefTargetNode(0);
			fail("expected non-slice ISE");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("KIND_SLICE_REF"));
		}
		assertEquals(0, gapSlab.getEntryPrecedence(0));
		assertEquals(0, gapSlab.getRequiredContextDepth(0));
		assertEquals(-1, gapSlab.getTriviaStartIndex(0));
		assertEquals(0, gapSlab.getTriviaStartIndex(1));

		GreenCst gapCst = GreenCst.create(gapSlab, 0, cs, RULES, 2L);
		RedCursor cur = gapCst.newRedCursor();
		assertTrue(cur.findNodeAtCharOffset(7)); // child [0..4) does not cover 7 -> L343, L347-348 -> stops at root!
		assertEquals(0, cur.getNodeIndex());
		assertEquals(GreenSlab.KIND_RULE, cur.getKind());
		assertFalse(cur.findNodeAtCharOffset(-1));
		assertFalse(cur.findNodeAtCharOffset(10));
		assertFalse(cur.findNodeAtCharOffset(99));

		// GreenSlabOps.derefSlab invalid kind & getLogicalSubtreeCount / getTriviaCount / sumTriviaCharWidth edge branches
		try {
			GreenSlabOps.derefSlab(gapSlab, 0);
			fail("expected non-slice ISE");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("KIND_SLICE_REF"));
		}
		assertEquals(2L, GreenSlabOps.getLogicalSubtreeCount(gapSlab, 0));
		assertEquals(0, GreenSlabOps.getTriviaCount(gapSlab, 0));
		assertEquals(1, GreenSlabOps.getTriviaCount(gapSlab, 1));
		assertEquals(2, GreenSlabOps.sumTriviaCharWidth(gapSlab, 1, false));
		assertEquals(0, GreenSlabOps.sumTriviaCharWidth(gapSlab, 1, true));
		assertEquals(0, GreenSlabOps.sumTriviaCharWidth(gapSlab, 0, false));
		assertEquals(Integer.MAX_VALUE, GreenSlabOps.getOverflowLookaheadDelta(gapSlab, 0));

		// 2. RedNode.getText() across KIND_SYNTHETIC (null text), KIND_ERROR, KIND_TOKEN (w==0 EOF & w>0), KIND_RULE
		//    AND GreenCst.toStringTree() / getLineIndex() caching / compact() with trivia (L178, L227, L245, L342, L373, L377, L449)
		GreenCstBuilder b = new GreenCstBuilder();
		b.enterRule(0, 1, 0);
		b.appendSynthetic(new CommonToken(1, null)); // null synthetic text -> RedNode L215 & GreenCst L373
		b.appendToken(2, 0, 1, 1, true, null, 0, 0, 0); // KIND_ERROR -> RedNode L217
		b.appendToken(3, 0, 0, 1, false, null, 0, 0, 1); // empty non-EOF token (w==0 -> RedNode L221, GreenCst L377!)
		b.appendToken(Token.EOF, 0, 0, 1, false, null, 0, 0, 2); // EOF (w==0 -> GreenCst L377!)
		b.exitRule(2);
		GreenCst cst = b.finish(cs, RULES);
		assertEquals(1, (int) (cst.resolveLineAndCharPos(0) >>> 32));
		assertEquals(1, (int) (cst.resolveLineAndCharPos(0) >>> 32)); // L178 cache hit!
		assertSame(cst, cst.compact()); // 0 referenced slabs -> L245 fast return!
		String treeStr = cst.toStringTree();
		assertTrue(treeStr.contains("<missing>"));
		assertTrue(treeStr.contains("<EOF>"));

		RedNode rootNode = cst.getRootRedNode();
		assertNotNull(rootNode);
		assertEquals("a", rootNode.getText());
		RedCursor rc = cst.newRedCursor();
		assertTrue(rc.moveToFirstChild());
		assertEquals("", rc.materializeRedNode().getText()); // synthetic with null text
		assertTrue(rc.moveToNextSibling());
		assertEquals("a", rc.materializeRedNode().getText()); // KIND_ERROR
		assertTrue(rc.moveToNextSibling());
		assertEquals("", rc.materializeRedNode().getText()); // empty non-EOF KIND_TOKEN (w==0)
		assertTrue(rc.moveToNextSibling());
		assertEquals("", rc.materializeRedNode().getText()); // EOF KIND_TOKEN (w==0)

		// Empty GreenCst toStringTree() (L342) & compact() (L245) & getLiveNodeCount() (L227)
		GreenCstBuilder eb = new GreenCstBuilder();
		GreenCst emptyCst = eb.finish(CharStreams.fromString(""), RULES);
		assertEquals("", emptyCst.toStringTree());
		assertSame(emptyCst, emptyCst.compact());
		assertEquals(0L, emptyCst.getLiveNodeCount());

		// Compact a GreenCst with a KIND_SLICE_REF whose target has trivia records -> hits GreenCst L449!
		GreenCstBuilder tb = new GreenCstBuilder();
		tb.enterRule(1, 1, 0);
		long[] triv = new long[] { GreenSlab.packTriviaRecord(9, 1, 1, false, true) };
		tb.appendToken(1, 0, 2, 2, false, triv, 0, 1, 1);
		tb.exitRule(1);
		GreenCst trivSub = tb.finish(cs, RULES);

		GreenCstBuilder outer = new GreenCstBuilder();
		outer.enterRule(0, 1, 0);
		outer.appendReusedSlice(trivSub.getRootSlab(), 0, 1, 1);
		outer.exitRule(1);
		GreenCst sliceCst = outer.finish(cs, RULES);
		GreenCst compacted = sliceCst.compact();
		assertEquals(0, compacted.getRootSlab().getReferencedSlabCount());
		assertEquals(1, compacted.getRootSlab().getTriviaCount(2));
	}

	@Test
	public void testGreenCstBuilderRecursionUnlinkAndScratchPoolMatrix() {
		CharStream cs = CharStreams.fromString("abcdef");

		// 1. GreenCstBuilder: tryReuseRule with reuseHook == null (L123),
		//    pushNewRecursionContext when oldChild is a middle child of oldParent (L214, L219, L222, L227),
		//    appendToken with non-null packedTrivia & triviaLen == 0 (L323, L333).
		GreenCstBuilder b = new GreenCstBuilder();
		assertFalse(b.tryReuseRule(0, 0));
		assertFalse(b.tryReuseRule(0, 0, 0));
		b.enterRule(0, 1, 0);
		b.appendToken(1, 0, 1, 1, false, new long[2], 0, 0, 0); // packedTrivia != null, triviaLen == 0!
		b.appendToken(1, 0, 1, 1, false, null, 0, 0, 1);        // second child before recursion rule
		b.enterRecursionRule(2, 1, 0, 2);
		b.appendToken(2, 0, 1, 1, false, null, 0, 0, 2);
		b.pushNewRecursionContext(2, 1); // oldChild is 3rd child of outer rule -> walks prev/scan chain (L214/219/222/227)!
		b.appendToken(3, 0, 1, 1, false, null, 0, 0, 3);
		b.exitRule(3);
		b.exitRule(3);
		GreenCst recCst = b.finish(cs, RULES);
		assertEquals(7, recCst.getRootSlab().getNodeCount());

		// 2. GreenCstBuilderScratch: exercise releaseScratch with mismatched slice arrays & null/oversized triviaRecords
		//    and pool bundles of length < BUNDLE_LEN / null / mismatch (all via package-private fields, zero reflection!)
		GreenCstBuilder s1 = new GreenCstBuilder(64);
		s1.poolBundle = new Object[10]; // < BUNDLE_LEN && <= 13
		s1.firstChild = new int[4]; // mismatched length -> !hasUniformNodeArrays -> hits L231 false!
		s1.abort();

		GreenCstBuilder s2 = new GreenCstBuilder(64);
		s2.poolBundle = null;
		s2.sliceSlabs = new Object[8];
		s2.sliceTargetNodes = new int[4]; // length mismatch -> L241!
		s2.triviaRecords = null;
		s2.abort();

		GreenCstBuilder s3 = new GreenCstBuilder(64);
		s3.sliceSlabs = new Object[8];
		s3.sliceTargetNodes = null; // null sliceTargetNodes -> L238/L241!
		s3.triviaRecords = new long[5000]; // > MAX_POOLED_TRIVIA_CAP -> L245!
		s3.abort();

		// Now mutate each frame array to mismatched length on releaseScratch to exercise hasUniformFrameArrays / L90
		for (int bad = 0; bad < 4; bad++) {
			GreenCstBuilder sb = new GreenCstBuilder(64);
			if (bad == 0) sb.frameNode = new int[2];
			else if (bad == 1) sb.frameMaxReadTok = new int[2];
			else if (bad == 2) sb.frameStopTok = new int[2];
			else sb.framePrevLastChild = new int[2];
			sb.abort();
		}
		assertEquals(7, recCst.getRootSlab().getNodeCount());
	}
}
