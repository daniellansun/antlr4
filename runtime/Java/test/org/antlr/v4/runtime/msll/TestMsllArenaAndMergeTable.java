/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ReflectTestSupport;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link MsllEventArena} and {@link MsllStepMergeTable}:
 * capacity clamping, 5-component structural spine equality, hash-collision resistance,
 * stamp rollover, thresholded reuse/trimming, stride-aligned growth, and tree materialization.
 */
public class TestMsllArenaAndMergeTable {

	@Test
	public void testMergeTableNormalizeCapacityClampsWithoutInfiniteLoop() {
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(-5));
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(0));
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(16));
		assertEquals(32, MsllStepMergeTable.normalizeCapacity(17));
		assertEquals(64, MsllStepMergeTable.normalizeCapacity(64));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(1 << 27));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity((1 << 27) + 1));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(1 << 30));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(Integer.MAX_VALUE));
	}

	@Test
	public void testMergeTableFiveComponentEqualityCollisionsRehashTrimAndStampRollover() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		int rootA = arena.pushCallFrame(-1, -1, 0, false, -1);
		int rootB = arena.pushCallFrame(-1, -1, 0, false, -1);
		int c1 = arena.pushCallFrame(rootA, 10, 1, false, 5);
		int c2 = arena.pushCallFrame(rootB, 10, 1, false, 5); // distinct slot, structurally equal to c1
		int cDiffRet = arena.pushCallFrame(rootA, 11, 1, false, 5);
		int cDiffRule = arena.pushCallFrame(rootA, 10, 2, false, 5);
		int cDiffInv = arena.pushCallFrame(rootA, 10, 1, false, 6);
		int cDeeper = arena.pushCallFrame(c1, 12, 2, false, 7);

		assertTrue(arena.callSpinesEqual(-1, -1));
		assertFalse(arena.callSpinesEqual(rootA, -1));
		assertFalse(arena.callSpinesEqual(-1, rootA));
		assertTrue(arena.callSpinesEqual(rootA, rootB));
		assertTrue(arena.callSpinesEqual(c1, c2));
		assertFalse(arena.callSpinesEqual(c1, cDiffRet));
		assertFalse(arena.callSpinesEqual(c1, cDiffRule));
		assertFalse(arena.callSpinesEqual(c1, cDiffInv));
		assertFalse(arena.callSpinesEqual(c1, cDeeper));

		int pRootA = arena.pushPrecFrame(-1, 0);
		int pRootB = arena.pushPrecFrame(-1, 0);
		int p1 = arena.pushPrecFrame(pRootA, 5);
		int p2 = arena.pushPrecFrame(pRootB, 5);
		int pDiff = arena.pushPrecFrame(pRootA, 6);
		int pDeeper = arena.pushPrecFrame(p1, 7);

		assertTrue(arena.precSpinesEqual(-1, -1));
		assertFalse(arena.precSpinesEqual(pRootA, -1));
		assertFalse(arena.precSpinesEqual(-1, pRootA));
		assertTrue(arena.precSpinesEqual(pRootA, pRootB));
		assertTrue(arena.precSpinesEqual(p1, p2));
		assertFalse(arena.precSpinesEqual(p1, pDiff));
		assertFalse(arena.precSpinesEqual(p1, pDeeper));

		MsllStepMergeTable table = new MsllStepMergeTable(arena, 16);
		assertEquals(16, table.capacity());
		assertEquals(0, table.size());
		table.clear(); // idempotent empty clear

		// 5-component exactness: exact & structurally equal merge; varying any component stays distinct
		assertTrue(table.addIfAbsent(7, c1, p1, 2, 100));
		assertFalse(table.addIfAbsent(7, c1, p1, 2, 100));
		assertFalse(table.addIfAbsent(7, c2, p2, 2, 100));
		assertTrue(table.addIfAbsent(8, c1, p1, 2, 100));
		assertTrue(table.addIfAbsent(7, cDiffRet, p1, 2, 100));
		assertTrue(table.addIfAbsent(7, c1, pDiff, 2, 100));
		assertTrue(table.addIfAbsent(7, c1, p1, 3, 100));
		assertTrue(table.addIfAbsent(7, c1, p1, 2, 101));
		assertEquals(6, table.size());

		// Insert across growth (16 -> 32 -> 64 -> 128) and verify deduplication
		table.clear();
		for (int i = 0; i < 60; i++) {
			assertTrue(table.addIfAbsent(i, c1, p1, i * 2, i));
		}
		assertEquals(60, table.size());
		assertTrue(table.capacity() >= 128);
		for (int i = 0; i < 60; i++) {
			assertFalse(table.addIfAbsent(i, c2, p2, i * 2, i));
		}

		// Forced hash collisions verifying exact 5-component equality and preservation across rehash
		final int fixedHash = 0x5A5A5A5A;
		assertTrue(table.addIfAbsentWithHash(fixedHash, 1, c1, p1, 99, 7));
		assertFalse(table.addIfAbsentWithHash(fixedHash, 1, c2, p2, 99, 7));
		assertTrue(table.addIfAbsentWithHash(fixedHash, 2, c1, p1, 99, 7));
		assertTrue(table.addIfAbsentWithHash(fixedHash, 1, cDiffRule, p1, 99, 7));
		assertTrue(table.addIfAbsentWithHash(fixedHash, 1, c1, pDiff, 99, 7));
		assertTrue(table.addIfAbsentWithHash(fixedHash, 1, c1, p1, 100, 7));
		assertTrue(table.addIfAbsentWithHash(fixedHash, 1, c1, p1, 99, 8));

		// clearAndTrim within retention limit retains capacity via O(1) stamp bump
		int capBefore = table.capacity();
		table.clearAndTrim(4096, 16);
		assertEquals(0, table.size());
		assertEquals(capBefore, table.capacity());

		// Stamp rollover (-1 -> 0 -> 1) clears meta stamps safely
		assertTrue(table.addIfAbsent(1, c1, p1, 10, 1));
		ReflectTestSupport.setField(table, "stamp", -1);
		table.clear();
		assertEquals(0, table.size());
		assertTrue("Entry must not collide with stale stamp after rollover",
			table.addIfAbsent(1, c1, p1, 10, 1));
		assertTrue(table.addIfAbsent(0, c1, p1, 0, 0));

		// clearAndTrim shrinks when capacity > maxRetainedCap (even when empty)
		table.clear();
		table.clearAndTrim(64, 16);
		assertEquals(16, table.capacity());
		assertTrue(table.addIfAbsent(0, c1, p1, 0, 0));
		assertFalse(table.addIfAbsent(0, c2, p2, 0, 0));
	}

	@Test
	public void testArenaGrowthTrimmingSpineCollisionsAndMaterializeEdgeCases() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		assertEquals(0, arena.callSpineHash(-1));
		assertEquals(0, arena.precSpineHash(-1));
		assertEquals(0, arena.currentPrecedence(-1));

		// Normal growth within retention thresholds, then reuse on reset
		int evt = -1;
		for (int i = 0; i < 300; i++) {
			evt = arena.appendTreeEvent(evt, MsllEventArena.EVT_CONSUME_TOKEN, i, i);
		}
		assertEquals(300, arena.getTreeEventCount());
		int call = -1;
		for (int i = 0; i < 80; i++) {
			call = arena.pushCallFrame(call, i, i & 3, false, i);
		}
		assertEquals(79, arena.callReturnState(call));
		int prec = -1;
		for (int i = 0; i < 40; i++) {
			prec = arena.pushPrecFrame(prec, i);
		}
		assertEquals(39, arena.currentPrecedence(prec));
		arena.reset();
		assertEquals(0, arena.getTreeEventCount());

		// Exceed maxRetained on all 3 arenas (> 4096 events, > 1024 calls, > 512 precs) -> reset trims
		for (int i = 0; i < 4200; i++) {
			arena.appendTreeEvent(i - 1, MsllEventArena.EVT_CONSUME_TOKEN, i, 0);
		}
		for (int i = 0; i < 1100; i++) {
			arena.pushCallFrame(i - 1, i, 0, false, i);
		}
		for (int i = 0; i < 600; i++) {
			arena.pushPrecFrame(i - 1, i);
		}
		arena.reset();
		assertEquals(0, arena.getTreeEventCount());

		// Exact hash collisions on callSpinesEqual (returnState, meta, invokingState, unequal lengths)
		int cHash31A = arena.pushCallFrame(-1, 0, 0, false, 31);
		int cHash31B = arena.pushCallFrame(-1, 0, 1, false, 0);
		assertEquals(arena.callSpineHash(cHash31A), arena.callSpineHash(cHash31B));
		assertFalse(arena.callSpinesEqual(cHash31A, cHash31B));

		int retDiffA = arena.pushCallFrame(-1, 1, 0, false, 0);
		int retDiffB = arena.pushCallFrame(-1, 0, 31, false, 0);
		assertEquals(arena.callSpineHash(retDiffA), arena.callSpineHash(retDiffB));
		assertFalse(arena.callSpinesEqual(retDiffA, retDiffB));

		int pA = arena.pushCallFrame(-1, 0, 0, false, 0);
		int pB = arena.pushCallFrame(-1, 0, 0, false, 1);
		int invDiffA = arena.pushCallFrame(pA, 5, 2, false, 29791);
		int invDiffB = arena.pushCallFrame(pB, 5, 2, false, 0);
		assertEquals(arena.callSpineHash(invDiffA), arena.callSpineHash(invDiffB));
		assertFalse(arena.callSpinesEqual(invDiffA, invDiffB));

		int cLen2Hash1 = arena.pushCallFrame(pA, 0, 0, false, 1);
		int cLen1Hash1 = arena.pushCallFrame(-1, 0, 0, false, 1);
		assertEquals(arena.callSpineHash(cLen2Hash1), arena.callSpineHash(cLen1Hash1));
		assertFalse(arena.callSpinesEqual(cLen2Hash1, cLen1Hash1));
		assertFalse(arena.callSpinesEqual(cLen1Hash1, cLen2Hash1));

		// Exact hash collisions on precSpinesEqual (distinct values & unequal lengths with same top)
		int pOne = arena.pushPrecFrame(-1, 1);
		int pTwo = arena.pushPrecFrame(-1, 2);
		int pLen2Hash31 = arena.pushPrecFrame(pOne, 0);
		int pLen1Hash31 = arena.pushPrecFrame(-1, 31);
		assertEquals(arena.precSpineHash(pLen2Hash31), arena.precSpineHash(pLen1Hash31));
		assertFalse(arena.precSpinesEqual(pLen2Hash31, pLen1Hash31));
		assertFalse(arena.precSpinesEqual(pLen1Hash31, pLen2Hash31));

		int pHash62A = arena.pushPrecFrame(pOne, 31);
		int pHash62B = arena.pushPrecFrame(pTwo, 0);
		assertEquals(arena.precSpineHash(pHash62A), arena.precSpineHash(pHash62B));
		assertFalse(arena.precSpinesEqual(pHash62A, pHash62B));

		int pZero = arena.pushPrecFrame(-1, 0);
		int pLen2Top5 = arena.pushPrecFrame(pZero, 5);
		int pLen1Top5 = arena.pushPrecFrame(-1, 5);
		assertEquals(arena.precSpineHash(pLen2Top5), arena.precSpineHash(pLen1Top5));
		assertFalse(arena.precSpinesEqual(pLen2Top5, pLen1Top5));
		assertFalse(arena.precSpinesEqual(pLen1Top5, pLen2Top5));

		// Stride-aligned growth & overflow guards
		int[] g3 = MsllEventArena.growArena(new int[12], 4, 3);
		assertEquals(18, g3.length);
		int[] g5 = MsllEventArena.growArena(new int[5], 1, 5);
		assertEquals(10, g5.length);
		int maxAligned3 = ((1 << 30) / 3) * 3;
		try {
			MsllEventArena.growArena(new int[3], maxAligned3 / 3, 3);
			fail("Expected OutOfMemoryError at maxAligned");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}
		try {
			MsllEventArena.growArena(new int[30], 2, 3);
			fail("Expected OutOfMemoryError when newLen <= len");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}

		// materializeTree empty-chain error + defensive cur==null / unknown kind / PUSH_REC_RULE paths
		try {
			arena.materializeTree(-1, Collections.<Token>emptyList());
			fail("Expected IllegalStateException for empty MSLL event chain");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("Empty"));
		}

		List<Token> toks = Collections.<Token>singletonList(new CommonToken(1, "a"));
		int e1 = -1;
		e1 = arena.appendTreeEvent(e1, MsllEventArena.EVT_CONSUME_TOKEN, 0, 1);
		e1 = arena.appendTreeEvent(e1, MsllEventArena.EVT_EXIT_RULE, 0, 0);
		e1 = arena.appendTreeEvent(e1, 7, 0, 0);
		e1 = arena.appendTreeEvent(e1, MsllEventArena.EVT_PUSH_REC_RULE, 0, -1);
		e1 = arena.appendTreeEvent(e1, MsllEventArena.EVT_EXIT_RULE, 0, 0);
		ParserRuleContext orphan = arena.materializeTree(e1, toks);
		assertNotNull(orphan);
		assertEquals(0, orphan.getRuleIndex());

		int e2 = -1;
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_ENTER_RULE, 0, -1);
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_ENTER_RULE, 1, 3);
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_PUSH_REC_RULE, 1, 3);
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_UNROLL_REC, 1, 0);
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_PUSH_REC_RULE, 0, -1);
		e2 = arena.appendTreeEvent(e2, MsllEventArena.EVT_UNROLL_REC, 0, 0);
		ParserRuleContext recRoot = arena.materializeTree(e2, Collections.<Token>emptyList());
		assertNotNull(recRoot);
		assertEquals(0, recRoot.getRuleIndex());
		assertEquals(1, recRoot.getChildCount());
		ParserRuleContext inner = (ParserRuleContext) recRoot.getChild(0);
		assertEquals(0, inner.getRuleIndex());
		assertEquals(1, ((ParserRuleContext) inner.getChild(0)).getRuleIndex());
	}
}
