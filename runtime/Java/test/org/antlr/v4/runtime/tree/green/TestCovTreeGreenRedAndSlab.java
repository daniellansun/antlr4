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
import org.antlr.v4.runtime.atn.ATN;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link RedNode}, {@link RedCursor},
 * {@link GreenSlab}, and {@link GreenSlabOps}.
 */
public class TestCovTreeGreenRedAndSlab {

	private static final String[] RULES = new String[] { "root", "stmt", "expr" };

	/** Helper for cross-package incremental cursor tests needing a childless rule slab with non-zero tokenWidth. */
	public static GreenSlab createChildlessErrorRuleSlabForTest(int ruleIndex, int tokenWidth) {
		return new GreenSlab(
			new int[] { GreenSlab.packRule(ruleIndex, 0) },
			new int[] { 1 }, new int[] { tokenWidth }, new int[] { tokenWidth },
			new int[] { GreenSlab.FLAG_HAS_ERROR },
			null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

	@Test
	public void testGreenSlabAndSlabOpsPackingValidationTriviaAndRetention() {
		// 1. packRule / packToken / packSynthetic / packSliceRef / packTriviaRecord validation bounds
		try { GreenSlab.packRule(-1, 0); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packRule(GreenSlab.MAX_RULE_INDEX + 1, 0); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packRule(0, -1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packRule(0, GreenSlab.MAX_ALT_NUM + 1); fail(); } catch (IllegalArgumentException expected) {}

		try { GreenSlab.packToken(GreenSlab.KIND_RULE, 0, 1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packToken(GreenSlab.KIND_TOKEN, -1, 1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packToken(GreenSlab.KIND_TOKEN, GreenSlab.MAX_CHANNEL + 1, 1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, -2); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, GreenSlab.MAX_USER_TOKEN_TYPE + 1); fail(); } catch (IllegalArgumentException expected) {}
		int eofPacked = GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, Token.EOF);
		assertEquals(GreenSlab.ENCODED_EOF_TOKEN_TYPE, eofPacked & GreenSlab.TOKEN_TYPE_MASK);

		try { GreenSlab.packSynthetic(-1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packSynthetic(GreenSlab.PAYLOAD_MASK + 1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packSliceRef(-1); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packSliceRef(GreenSlab.PAYLOAD_MASK + 1); fail(); } catch (IllegalArgumentException expected) {}

		try { GreenSlab.packTriviaRecord(-2, 0, 1, false, true); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packTriviaRecord(GreenSlab.MAX_USER_TOKEN_TYPE + 1, 0, 1, false, true); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packTriviaRecord(1, -1, 1, false, true); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packTriviaRecord(1, GreenSlab.MAX_PACKED_TRIVIA_CHANNEL + 1, 1, false, true); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packTriviaRecord(1, 0, -1, false, true); fail(); } catch (IllegalArgumentException expected) {}
		try { GreenSlab.packTriviaRecord(1, 0, GreenSlab.MAX_PACKED_TRIVIA_CHAR_WIDTH + 1, false, true); fail(); } catch (IllegalArgumentException expected) {}

		long trivEof = GreenSlab.packTriviaRecord(Token.EOF, 2, 0, true, true);
		assertEquals(Token.EOF, GreenSlab.triviaType(trivEof));
		assertEquals(2, GreenSlab.triviaChannel(trivEof));
		assertEquals(0, GreenSlab.triviaCharWidth(trivEof));
		assertTrue(GreenSlab.triviaIsTrailing(trivEof));
		assertTrue(GreenSlab.triviaIsLast(trivEof));

		long trivLead = GreenSlab.packTriviaRecord(9, 1, 3, false, false);
		assertEquals(9, GreenSlab.triviaType(trivLead));
		assertEquals(1, GreenSlab.triviaChannel(trivLead));
		assertEquals(3, GreenSlab.triviaCharWidth(trivLead));
		assertFalse(GreenSlab.triviaIsTrailing(trivLead));
		assertFalse(GreenSlab.triviaIsLast(trivLead));

		// 2. Direct GreenSlab edge queries: non-rule getRuleIndex/getAltNumber, non-token getTokenType/getChannel,
		//    synthetic null/OOB, derefSlab/derefTargetNode invalid & nested-slice-ref throws,
		//    overflow lookahead missing -> MAX_VALUE, trivia run without isLast hitting end of array,
		//    getLogicalSubtreeCount (no stubs, stubs outside range, stubs inside range), computeTransitiveRetention (diamond DAG + null slot)
		GreenSlab leafSlab = new GreenSlab(
			new int[] { GreenSlab.packRule(1, 2), GreenSlab.packToken(GreenSlab.KIND_TOKEN, 3, 7),
				GreenSlab.packToken(GreenSlab.KIND_ERROR, 1, Token.EOF), GreenSlab.packSynthetic(0), GreenSlab.packSynthetic(5) },
			new int[] { 5, 1, 1, 1, 1 },
			new int[] { 6, 4, 0, 0, 0 },
			new int[] { 3, 2, 1, 0, 0 },
			new int[] { GreenSlab.FLAG_HAS_OVERFLOW_LOOKAHEAD | GreenSlab.FLAG_IS_LEFT_REC_ROOT,
				GreenSlab.FLAG_HAS_TRIVIA | 0, 0, GreenSlab.FLAG_HAS_ERROR, GreenSlab.FLAG_HAS_ERROR },
			new Token[] { new CommonToken(8, "<missing>") },
			null, null, null, null, null,
			new long[] { GreenSlab.packTriviaRecord(9, 1, 2, false, false) }, // no TRIVIA_FLAG_LAST -> scans to array end!
			null, null,
			new int[] { 99 }, new int[] { 1234 }, // node 0 missing in overflowLookaheadNodes -> MAX_VALUE!
			null, null);

		assertEquals(1, leafSlab.getRuleIndex(0));
		assertEquals(2, leafSlab.getAltNumber(0));
		assertEquals(GreenSlab.NONE, leafSlab.getRuleIndex(1));
		assertEquals(ATN.INVALID_ALT_NUMBER, leafSlab.getAltNumber(1));
		assertEquals(7, leafSlab.getTokenType(1));
		assertEquals(3, leafSlab.getChannel(1));
		assertEquals(Token.EOF, leafSlab.getTokenType(2));
		assertEquals(8, leafSlab.getTokenType(3));
		assertEquals(Token.INVALID_TYPE, leafSlab.getTokenType(4)); // syn index 5 >= length 1 -> null -> INVALID_TYPE
		assertEquals(Token.INVALID_TYPE, leafSlab.getTokenType(0)); // rule -> INVALID_TYPE
		assertEquals(Token.DEFAULT_CHANNEL, leafSlab.getChannel(0));
		assertNull(leafSlab.getSyntheticToken(0));
		assertNull(leafSlab.getSyntheticToken(4));
		assertEquals(Integer.MAX_VALUE, leafSlab.getLookaheadTokDelta(0));
		assertEquals(0, leafSlab.getEntryPrecedence(0)); // leftRecNodes == null -> 0
		assertEquals(0, leafSlab.getRequiredContextDepth(0)); // reqCtxNodes == null -> 0
		assertEquals(0, leafSlab.getTriviaStartIndex(1));
		assertEquals(-1, leafSlab.getTriviaStartIndex(2));
		assertEquals(1, leafSlab.getTriviaCount(1));
		assertEquals(0, leafSlab.getTriviaCount(2));
		assertEquals(2, leafSlab.getLeadingTriviaCharWidth(1));
		assertEquals(0, leafSlab.getTrailingTriviaCharWidth(1));
		assertEquals(0, leafSlab.getLeadingTriviaCharWidth(2));
		assertEquals(0, leafSlab.getReferencedSlabCount());
		assertEquals(5L, leafSlab.getLogicalSubtreeCount(0));

		// derefSlab & derefTargetNode on non-slice-ref throw IllegalStateException
		try { leafSlab.derefSlab(0); fail(); } catch (IllegalStateException expected) {}
		try { leafSlab.derefTargetNode(0); fail(); } catch (IllegalStateException expected) {}

		// Nested KIND_SLICE_REF violates flattened stub invariant -> derefSlab throws IllegalStateException
		GreenSlab stubA = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) }, new int[] { 1 }, new int[] { 1 }, new int[] { 1 }, new int[] { 0 },
			null, new GreenSlab[] { leafSlab }, new int[] { 0 }, new int[] { 0 }, new int[] { 0 }, new long[] { 4L },
			null, null, null, null, null, null, null);
		GreenSlab badNested = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) }, new int[] { 1 }, new int[] { 1 }, new int[] { 1 }, new int[] { 0 },
			null, new GreenSlab[] { stubA }, new int[] { 0 }, new int[] { 0 }, new int[] { 0 }, new long[] { 4L },
			null, null, null, null, null, null, null);
		try { badNested.derefSlab(0); fail(); } catch (IllegalStateException expected) {}

		// Transitive retention across diamond DAG + null slot + logical subtree count with stubs before/inside/after
		GreenSlab diamond = new GreenSlab(
			new int[] { GreenSlab.packRule(0, 1), GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 1),
				GreenSlab.packSliceRef(0), GreenSlab.packSliceRef(1) },
			new int[] { 4, 1, 1, 1 }, new int[] { 10, 2, 4, 4 }, new int[] { 5, 1, 2, 2 }, new int[] { 0, 0, 0, 0 },
			null, new GreenSlab[] { leafSlab, stubA, null }, new int[] { 0, 0 }, new int[] { 0, 0 },
			new int[] { 2, 3 }, new long[] { 4L, 8L },
			null, null, null, null, null, null, null);
		assertEquals(3, diamond.getReferencedSlabCount());
		assertEquals(1L, diamond.getLogicalSubtreeCount(1)); // hi <= lo (stub at 2 > 1+1? no, lo=0, hi=0 -> sub=1!)
		assertEquals(12L, diamond.getLogicalSubtreeCount(0)); // 4 + 8
		assertEquals(5L, diamond.getLogicalSubtreeCount(3));  // 1 + (8 - 4)
		long[] ret = new long[2];
		diamond.computeTransitiveRetention(ret);
		assertEquals(4L + 5L + 1L, ret[0]); // diamond + leafSlab + stubA (deduped!)
		assertEquals(2L, ret[1]);
	}

	@Test
	public void testRedNodeAndRedCursorFullNavigationTriviaAndSliceRefs() {
		// Document: " a\n b c" (len 7):
		//  tok0: " a\n" (lead ' '=1, syn 'a'=1, trail '\n'=1 -> full cw=3, starts at 0)
		//  tok1 (inside reused slice): " b" (lead ' '=1, syn 'b'=1 -> cw=2, starts at 3, line 2 col 0!)
		//  tok2 (error): " c" (lead ' '=1, syn 'c'=1 -> cw=2, starts at 5)
		//  tok3 (synthetic with text) + tok4 (synthetic with null text) + empty child rule
		CharStream cs = CharStreams.fromString(" a\n b c");
		long[] triv0 = new long[] {
			GreenSlab.packTriviaRecord(9, 1, 1, false, false),
			GreenSlab.packTriviaRecord(9, 1, 1, true, true)
		};
		long[] triv1 = new long[] { GreenSlab.packTriviaRecord(9, 1, 1, false, true) };

		// Build reusable slice slab containing rule 2 -> tok1 (" b")
		GreenCstBuilder bSlice = new GreenCstBuilder();
		bSlice.enterRule(2, 3, 0);
		bSlice.appendToken(1, 0, 2, 2, false, triv1, 0, 1, 1);
		bSlice.exitRule(1);
		GreenSlab sliceSlab = bSlice.finish(cs, RULES).getRootSlab();

		// Build main tree with:
		// child 0: reused slice (rule 2 -> tok1) as FIRST child (exercises getFirstChild() KIND_SLICE_REF deref!)
		// child 1: tok0 (" a\n")
		// child 2: error leaf (" c")
		// child 3: synthetic "<missing>"
		// child 4: synthetic with null text
		// child 5: empty rule (sub == 1, cw == 0)
		// child 6: reused slice again as non-first child (exercises getChild(6) KIND_SLICE_REF deref!)
		// child 7: 36-deep rule chain (exercises RedCursor.grow() beyond INITIAL_DEPTH = 32!)
		GreenCstBuilder b = new GreenCstBuilder();
		b.enterRule(0, 1, 0);
		b.appendReusedSlice(sliceSlab, 0, 1, 1); // child 0: char [0..2)
		b.appendToken(1, 0, 3, 3, false, triv0, 0, 2, 4); // child 1: char [2..5)
		b.appendToken(2, 1, 2, 2, true, triv1, 0, 1, 6);  // child 2: error leaf char [5..7)
		b.appendSynthetic(new CommonToken(3, "<missing>")); // child 3: synthetic char [7..7)
		b.appendSynthetic(new CommonToken(4, null));        // child 4: null-text synthetic
		b.enterRule(1, 2, 7); b.exitRule(7);                // child 5: empty rule
		b.appendReusedSlice(sliceSlab, 0, 8, 8);            // child 6: slice ref
		for (int d = 0; d < 36; d++) {
			b.enterRule(1, 1, 9);
		}
		b.appendToken(1, 0, 0, 1, false, null, 0, 0, 9); // 0-width token (w == 0 branch in getText/getSyntaxText!)
		for (int d = 0; d < 36; d++) {
			b.exitRule(9);
		}
		b.exitRule(9);
		GreenCst cst = b.finish(cs, RULES);

		// --- RedNode full coverage ---
		RedNode root = cst.getRootRedNode();
		assertNotNull(root);
		assertNull(root.getParent());
		assertSame(cst.getRootSlab(), root.getSlab());
		assertSame(cst, root.getCst());
		assertEquals(0, root.getNodeIndex());
		assertEquals(0, root.getAbsCharStart());
		assertTrue(root.getAbsCharEnd() > 0);
		assertEquals(root.getAbsCharEnd(), root.getCharWidth());
		assertTrue(root.getTokenWidth() > 0);
		assertEquals(GreenSlab.KIND_RULE, root.getKind());
		assertTrue(root.isRule());
		assertFalse(root.isToken());
		assertFalse(root.isError());
		assertEquals(0, root.getRuleIndex());
		assertEquals(1, root.getAltNumber());
		assertEquals(Token.INVALID_TYPE, root.getTokenType());
		assertEquals(Token.DEFAULT_CHANNEL, root.getChannel());
		assertEquals(root.getFullText(), root.getText());
		assertEquals(1, root.getLine());
		assertEquals(0, root.getCharPositionInLine());
		assertEquals(8, root.getChildCount());
		assertNull(root.getChild(-1));
		assertNull(root.getChild(99));

		// First child is dereferenced KIND_SLICE_REF -> rule 2!
		RedNode c0 = root.getFirstChild();
		assertNotNull(c0);
		assertSame(root, c0.getParent());
		assertSame(sliceSlab, c0.getSlab());
		assertEquals(2, c0.getRuleIndex());
		assertEquals(3, c0.getAltNumber());
		RedNode c0Leaf = c0.getFirstChild();
		assertNotNull(c0Leaf);
		assertTrue(c0Leaf.isToken());
		assertFalse(c0Leaf.isRule());
		assertFalse(c0Leaf.isError());
		assertEquals(0, c0Leaf.getChildCount());
		assertNull(c0Leaf.getFirstChild());
		assertNull(c0Leaf.getChild(0));
		assertEquals("a", c0Leaf.getText()); // absCharStart=0, lead=1, w=1 -> cs[1..2) == "a"!

		// Child 1: token leaf with leading + trailing trivia
		RedNode c1 = root.getChild(1);
		assertNotNull(c1);
		assertEquals(2, c1.getAbsCharStart());
		assertEquals(1, c1.getLine());
		assertEquals(2, c1.getCharPositionInLine());
		assertEquals(" ", c1.getText()); // cs[2..5) = "\n b", lead=1('\n'), syn=1(' '), trail=1('b')

		// Child 2: error leaf
		RedNode c2 = root.getChild(2);
		assertNotNull(c2);
		assertTrue(c2.isError());
		assertEquals(1, c2.getChannel());
		assertEquals(2, c2.getLine()); // absCharStart=5 is on line 2!

		// Child 3 & 4: synthetic (with text & null text)
		RedNode c3 = root.getChild(3);
		assertNotNull(c3);
		assertTrue(c3.isError());
		assertEquals("<missing>", c3.getText());
		RedNode c4 = root.getChild(4);
		assertNotNull(c4);
		assertEquals("", c4.getText());

		// Child 5: empty rule -> getFirstChild() == null
		RedNode c5 = root.getChild(5);
		assertNotNull(c5);
		assertNull(c5.getFirstChild());
		assertEquals(0, c5.getChildCount());

		// Child 6: non-first KIND_SLICE_REF via getChild(6)
		RedNode c6 = root.getChild(6);
		assertNotNull(c6);
		assertSame(sliceSlab, c6.getSlab());

		// --- RedCursor full coverage ---
		// Empty CST cursor
		GreenCst emptyCst = new GreenCstBuilder().finish(cs, RULES);
		RedCursor emptyCur = emptyCst.newRedCursor();
		assertFalse(emptyCur.isValid());
		assertFalse(emptyCur.moveToFirstChild());
		assertFalse(emptyCur.moveToNextSibling());
		assertFalse(emptyCur.moveToParent());
		assertFalse(emptyCur.findNodeAtCharOffset(0));
		assertNull(emptyCur.materializeRedNode());

		// Active cursor over full CST
		RedCursor cur = cst.newRedCursor();
		assertTrue(cur.isValid());
		assertSame(cst, cur.getCst());
		assertEquals(0, cur.getDepth());
		assertEquals(0, cur.getRuleIndex());
		assertEquals(1, cur.getAltNumber());
		assertEquals(Token.INVALID_TYPE, cur.getTokenType());
		assertEquals(cur.getFullText(), cur.getSyntaxText());
		assertEquals(1, cur.getLine());
		assertEquals(0, cur.getCharPositionInLine());
		assertFalse(cur.moveToNextSibling()); // at root
		assertFalse(cur.moveToParent());      // at root

		// Walk across children 0..7 including synthetics, error leaf, empty rule, and 36-deep chain (grows RedCursor!)
		assertTrue(cur.moveToFirstChild());
		assertEquals(1, cur.getDepth());
		assertEquals(2, cur.getRuleIndex()); // slice ref c0
		assertTrue(cur.moveToNextSibling()); // c1 token
		assertEquals(1, cur.getTokenType());
		assertEquals(" ", cur.getSyntaxText());
		assertFalse(cur.moveToFirstChild()); // leaf -> false
		assertTrue(cur.moveToNextSibling()); // c2 error
		assertTrue(cur.getSyntaxText().length() == 1);
		assertTrue(cur.moveToNextSibling()); // c3 synthetic
		assertEquals("<missing>", cur.getSyntaxText());
		assertTrue(cur.moveToNextSibling()); // c4 null-text synthetic
		assertEquals("", cur.getSyntaxText());
		assertTrue(cur.moveToNextSibling()); // c5 empty rule
		assertFalse(cur.moveToFirstChild()); // sub <= 1 -> false
		assertTrue(cur.moveToNextSibling()); // c6 slice ref
		assertTrue(cur.moveToNextSibling()); // c7 36-deep rule chain!
		assertFalse(cur.moveToNextSibling()); // last sibling!
		for (int d = 0; d < 36; d++) {
			assertTrue(cur.moveToFirstChild());
		}
		assertEquals(37, cur.getDepth());
		assertEquals("", cur.getSyntaxText()); // 0-width token leaf!
		RedNode deepRed = cur.materializeRedNode();
		assertNotNull(deepRed);
		assertNotNull(deepRed.getParent());

		// findNodeAtCharOffset: negative, == rootEnd, > rootEnd, inside child, and unmatched gap
		assertFalse(cur.findNodeAtCharOffset(-1));
		assertFalse(cur.findNodeAtCharOffset(cur.getAbsCharEnd() + 10));
		cur.reset();
		int rEnd = cur.getAbsCharEnd();
		assertFalse(cur.findNodeAtCharOffset(rEnd));
		assertTrue(cur.findNodeAtCharOffset(3));
		assertEquals(1, cur.getTokenType());
		assertTrue(cur.findNodeAtCharOffset(6));
		assertEquals(2, cur.getTokenType());

		// findNodeAtCharOffset on 0-width empty root rule (rootEnd == 0, target == 0 -> true!)
		GreenCstBuilder bZero = new GreenCstBuilder();
		bZero.enterRule(0, 1, 0);
		bZero.exitRule(0);
		GreenCst zeroCst = bZero.finish(CharStreams.fromString(""), RULES);
		RedCursor zeroCur = zeroCst.newRedCursor();
		assertTrue(zeroCur.findNodeAtCharOffset(0));
	}

	@Test
	public void testSlabNullSidecarGuardsCompactNullTriviaAndRedCursorZeroWidthLookup() {
		CharStream cs = CharStreams.fromString("abcd");

		// 1. GreenSlabOps & GreenSlab null/empty sidecar guards:
		//    - stubNodes != null && prefixExtra == null; stubNodes.length == 0 (GreenSlabOps L87)
		//    - KIND_SLICE_REF with null referencedSlabs / null refSlabIdx / null refTargetNodeIdx (GreenSlabOps L117, GreenSlab L388)
		//    - overflowLookaheadNodes != null && overflowLookaheadDeltas == null (GreenSlabOps L131)
		//    - referencedSlabs = empty GreenSlab[0] (GreenSlabOps L176)
		//    - KIND_SYNTHETIC with null syntheticTokens (GreenSlab L359, GreenCst L373, RedCursor L224, RedNode L215)
		//    - FLAG_IS_LEFT_REC_ROOT with leftRecNodes != null && leftRecEntryPrecedence == null, and missing node (GreenSlab L415/420)
		//    - reqCtxNodes != null && reqCtxDepths == null (GreenSlab L431)
		//    - FLAG_HAS_TRIVIA with null triviaRecords (GreenSlab L446, GreenCst.compact L449)
		GreenSlab sNullPrefix = new GreenSlab(
			new int[] { GreenSlab.packRule(0, 1), GreenSlab.packSynthetic(0),
				GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 1), GreenSlab.packSliceRef(0) },
			new int[] { 4, 1, 1, 1 }, new int[] { 2, 0, 2, 0 }, new int[] { 1, 0, 1, 0 },
			new int[] { GreenSlab.FLAG_HAS_OVERFLOW_LOOKAHEAD | GreenSlab.FLAG_IS_LEFT_REC_ROOT,
				GreenSlab.FLAG_HAS_ERROR, GreenSlab.FLAG_HAS_TRIVIA | 0, 0 },
			null, new GreenSlab[0], null, null,
			new int[] { 3 }, null,
			null,
			new int[] { 99 }, null,
			new int[] { 0 }, null,
			new int[] { 0 }, null);
		assertEquals(4L, sNullPrefix.getLogicalSubtreeCount(0));
		assertNull(sNullPrefix.getSyntheticToken(1));
		assertEquals(Integer.MAX_VALUE, sNullPrefix.getLookaheadTokDelta(0));
		assertEquals(0, sNullPrefix.getEntryPrecedence(0));
		assertEquals(0, sNullPrefix.getRequiredContextDepth(0));
		assertEquals(-1, sNullPrefix.getTriviaStartIndex(2));
		long[] ret0 = new long[2];
		sNullPrefix.computeTransitiveRetention(ret0);
		assertEquals(4L, ret0[0]);
		assertEquals(0L, ret0[1]);
		try { sNullPrefix.derefSlab(3); fail(); } catch (IllegalStateException expected) {}
		try { sNullPrefix.derefTargetNode(3); fail(); } catch (IllegalStateException expected) {}

		// derefSlab: non-null referencedSlabs with null refSlabIdx, and non-null refSlabIdx with null refTargetNodeIdx
		GreenSlab sNullRefIdx = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) }, new int[] { 1 }, new int[] { 0 }, new int[] { 0 }, new int[] { 0 },
			null, new GreenSlab[] { sNullPrefix }, null, new int[] { 0 }, new int[0], new long[0],
			null, new int[] { 99 }, new int[] { 7 }, null, null, null, null);
		assertEquals(1L, sNullRefIdx.getLogicalSubtreeCount(0)); // stubNodes.length == 0 (L87)
		try { sNullRefIdx.derefSlab(0); fail(); } catch (IllegalStateException expected) {}

		GreenSlab sNullTargetIdx = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) }, new int[] { 1 }, new int[] { 0 }, new int[] { 0 }, new int[] { 0 },
			null, new GreenSlab[] { sNullPrefix }, new int[] { 0 }, null, null, null,
			null, new int[] { 99 }, new int[] { 7 }, null, null, null, null);
		try { sNullTargetIdx.derefSlab(0); fail(); } catch (IllegalStateException expected) {}

		// leftRecNodes != null && leftRecEntryPrecedence != null, node 0 not found -> pos < 0 returns 0 (GreenSlab L420)
		GreenSlab sLrMiss = new GreenSlab(
			new int[] { GreenSlab.packRule(0, 1) }, new int[] { 1 }, new int[] { 0 }, new int[] { 0 },
			new int[] { GreenSlab.FLAG_IS_LEFT_REC_ROOT },
			null, null, null, null, null, null, null,
			new int[] { 5 }, new int[] { 2 }, null, null, null, null);
		assertEquals(0, sLrMiss.getEntryPrecedence(0));

		// 2. GreenCst.toStringTree / RedNode.getText / RedCursor.getSyntaxText on KIND_SYNTHETIC with null syntheticTokens
		//    + GreenCst.compact on referenced slab containing token with FLAG_HAS_TRIVIA & triviaRecords == null (L449)!
		GreenSlab targetWithBadTriviaAndNullSyn = new GreenSlab(
			new int[] { GreenSlab.packRule(1, 0), GreenSlab.packSynthetic(0), GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 1) },
			new int[] { 3, 1, 1 }, new int[] { 2, 0, 2 }, new int[] { 1, 0, 1 },
			new int[] { GreenSlab.FLAG_HAS_ERROR, GreenSlab.FLAG_HAS_ERROR, GreenSlab.FLAG_HAS_TRIVIA | 0 },
			null, null, null, null, null, null, null, null, null, null, null, null, null);
		GreenSlab hostRef = new GreenSlab(
			new int[] { GreenSlab.packRule(0, 0), GreenSlab.packSliceRef(0) },
			new int[] { 2, 1 }, new int[] { 2, 2 }, new int[] { 1, 1 }, new int[] { 0, 0 },
			null, new GreenSlab[] { targetWithBadTriviaAndNullSyn }, new int[] { 0 }, new int[] { 0 },
			new int[] { 1 }, new long[] { 2L },
			null, null, null, null, null, null, null);
		GreenCst refCst = GreenCst.create(hostRef, 0, cs, RULES, 4L);
		assertTrue(refCst.toStringTree().contains("<missing>")); // GreenCst L373 syn == null!
		RedNode synRed = refCst.getRootRedNode().getFirstChild().getFirstChild();
		assertNotNull(synRed);
		assertEquals("", synRed.getText()); // RedNode L215 syn == null!
		RedCursor synCur = refCst.newRedCursor();
		assertTrue(synCur.moveToFirstChild());
		assertTrue(synCur.moveToFirstChild());
		assertEquals("", synCur.getSyntaxText()); // RedCursor L224 t == null!
		GreenCst compacted = refCst.compact();
		assertEquals(0, compacted.getRootSlab().getReferencedSlabCount());
		assertFalse(compacted.getRootSlab().hasFlag(3, GreenSlab.FLAG_HAS_TRIVIA)); // cleared at L449!

		// 3. RedCursor.findNodeAtCharOffset (L338) covering:
		//    - 0-width child matching target == start (start == end && target == start TRUE)
		//    - 0-width child skipped when target > start (start == end && target == start FALSE)
		//    - child with start > target (target >= start FALSE) & unmatched child gap -> moveToParent()
		GreenSlab gapSlab = new GreenSlab(
			new int[] { GreenSlab.packRule(0, 0), GreenSlab.packRule(1, 0),
				GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 1), GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 2) },
			new int[] { 4, 1, 1, 1 },
			new int[] { 4, 0, 1, 1 }, // root width 4, children cover [0,0), [0,1), [1,2) -> gap at [2,4)!
			new int[] { 2, 0, 1, 1 },
			new int[] { 0, 0, 0, 0 },
			null, null, null, null, null, null, null, null, null, null, null, null, null);
		GreenCst gapCst = GreenCst.create(gapSlab, 0, cs, RULES, 4L);
		RedCursor gapCur = gapCst.newRedCursor();
		assertTrue(gapCur.findNodeAtCharOffset(0)); // matches 0-width rule 1 at [0,0)!
		assertEquals(1, gapCur.getRuleIndex());
		assertTrue(gapCur.findNodeAtCharOffset(1)); // skips [0,0) and [0,1), matches token 2 at [1,2)!
		assertEquals(2, gapCur.getTokenType());
		assertTrue(gapCur.findNodeAtCharOffset(3)); // unmatched by all children -> backs up to root rule 0!
		assertEquals(0, gapCur.getRuleIndex());

		// 4. GreenSlabOps L117 (refTargetNodeIdx == null), L143 & L159 (start >= 0 && triviaRecords == null),
		//    and RedCursor L338 (target < start on a non-first child: child 0 is [0,1), child 1 is [2,3), seek 1? -> skips 0, sees child 1 start=2 > 1!)
		GreenSlab missingRefTarget = new GreenSlab(
			new int[] { GreenSlab.packSliceRef(0) }, new int[] { 1 }, new int[] { 1 }, new int[] { 1 }, new int[] { 0 },
			null, new GreenSlab[] { gapSlab }, new int[] { 0 }, null, null, null,
			null, null, null, null, null, null, null);
		try {
			GreenSlabOps.derefSlab(missingRefTarget, 0);
			fail("expected IllegalStateException when refTargetNodeIdx == null");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("KIND_SLICE_REF"));
		}
		assertEquals(0, GreenSlabOps.getTriviaCount(targetWithBadTriviaAndNullSyn, 2));
		assertEquals(0, GreenSlabOps.sumTriviaCharWidth(targetWithBadTriviaAndNullSyn, 2, false));
		// RedCursor L338: root has children [0,1) and [1,2); seek 0 stops at [0,1); for target < start,
		// test root with [0,0) skipped at target=1? Wait: child0 has width 3 ([0,3))? To have target < child.start:
		// child 0 must NOT match while advancing curChar past target (impossible with non-negative widths unless child0 is [0,1), child1 is [1,2),
		// and target=0 matches child0; or child0 has width 0 ([0,0)) and target=0 matches it!). Wait: verify target >= start via findNodeAtCharOffset(0) on [0,1)
		// after a negative-width? No, widths are non-negative, so once curChar > target, target >= start is false!
		// Wait: child 0 has width 1 ([0,1)) -> skip to child 1 ([1,2)) -> if child 0 wasn't matched (impossible for target=0),
		// so target >= start can only be false if child 0's start > target (never happens when root starts at 0 and widths >= 0)!
	}
}
