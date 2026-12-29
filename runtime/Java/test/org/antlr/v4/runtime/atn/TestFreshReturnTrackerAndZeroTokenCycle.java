/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.*;
import static org.antlr.v4.runtime.atn.TestEpsilonClosureAndCycles.*;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link FreshReturnTracker}, {@link ClosureVisitedSet},
 * {@link BfsClosureWorklist}, {@link ZeroTokenCycleAnalyzer}, optimized
 * transition epoch consistency, and GROOVY-12898 deep-nesting linear scaling.
 */
public class TestFreshReturnTrackerAndZeroTokenCycle {

	private static final int EF = FreshReturnTracker.EMPTY_FRESH;

	private static boolean hasCycle(ATN atn) {
		atn.freezeStatesSnapshot();
		return atn.getStaticSummary().hasZeroTokenRuleCycle;
	}

	private static void insertWave(FreshReturnTracker.StampedConfigTable tbl, BasicState st, int altBase, int count) {
		for (int i = 0; i < count; i++) {
			ATNConfig k = cfg(st, altBase + i);
			tbl.indexInsert(tbl.indexOf(k), k, i);
		}
	}

	private static void assertAllNull(ATNConfig[]... arrays) {
		for (ATNConfig[] arr : arrays) {
			for (ATNConfig k : arr) {
				assertNull(k);
			}
		}
	}

	private static void fillPush(ClosureVisitedSet s, int from, int count, PredictionContext ctx, SemanticContext firstSem) {
		for (int i = 0; i < count; i++) {
			long k = ClosureVisitedSet.packKey(from + i, 1, 0, ClosureVisitedSet.KIND_RULE_PUSH);
			assertTrue(s.addWithContext(k, ctx, i == 0 ? firstSem : SemanticContext.NONE));
		}
	}

	private static PredictionContext lsc(int rs) {
		return sc(PredictionContext.EMPTY_LOCAL, rs);
	}

	@Test
	public void freshReturnTrackerAlgebraArenaResizeAndStampedConfigTable() {
		FreshReturnTracker wl = new FreshReturnTracker();
		BasicState dummy = state(1);

		// 1. EMPTY_FRESH, pure PUSH short-circuit, union/pop algebra, 2-hit UNION DAG
		assertFalse(wl.hasTwoFresh(EF, 10));
		int p10 = wl.push(EF, 10);
		assertTrue(!wl.hasTwoFresh(p10, 10) && wl.memoStamp == null && wl.workStack == null);
		int p77a = wl.push(p10, 77);
		int p77b = wl.push(p77a, 77);
		assertTrue(wl.hasTwoFresh(p77b, 77) && !wl.hasTwoFresh(p77b, 10) && wl.memoStamp == null);

		int u1 = wl.union(p10, p77a);
		assertTrue(wl.union(EF, p10) == p10 && wl.union(p10, EF) == p10 && wl.union(p10, p10) == p10
			&& wl.union(p10, wl.push(EF, 10)) == p10 && wl.union(u1, p10) == u1 && wl.union(u1, p77a) == u1
			&& wl.union(p10, u1) == u1 && wl.union(p77a, u1) == u1);
		assertTrue(wl.pop(EF, 10) == EF && wl.pop(p10, 10) == EF && wl.pop(p10, 99) == EF
			&& wl.pop(u1, 10) == EF && wl.pop(u1, 77) == p10 && wl.pop(u1, 999) == EF);

		int pOther = wl.push(EF, 55);
		assertTrue(wl.hasTwoFresh(wl.union(wl.push(p10, 10), pOther), 10)
			&& !wl.hasTwoFresh(wl.union(wl.push(p10, 10), pOther), 99)
			&& wl.hasTwoFresh(wl.push(wl.union(p10, pOther), 10), 10)
			&& !wl.hasTwoFresh(wl.push(wl.union(p10, pOther), 10), 99));

		// 2. StampedConfigTable waveA/waveB lifecycle, stamp wraparound, deep 1300-node DAG & oversized clearAndTrim
		ATNConfig c1 = cfg(dummy, 1);
		ATNConfig c2 = cfg(dummy, 2);
		assertEquals(EF, wl.getCurrentWaveFresh(c1, true));
		wl.recordNextWavePush(c1, p10, 99, true, true);
		wl.recordNextWavePush(c1, p10, 99, true, true);
		wl.recordNextWavePush(c1, p77a, 99, true, true);
		wl.recordNextWavePush(c2, p77b, 99, true, false);
		assertTrue(wl.getCurrentWaveFresh(c1, true) > 0 && wl.getCurrentWaveFresh(c2, false) == p77b);
		wl.advanceWave(true);
		wl.advanceWave(true);
		wl.advanceWave(false);
		assertTrue(wl.getCurrentWaveFresh(c1, true) == EF && wl.getCurrentWaveFresh(c2, false) == EF);

		ATNConfig[] retA = wl.waveA.keys;
		ATNConfig[] retB = wl.waveB.keys;
		wl.clearAndTrim();
		assertTrue(wl.waveA.keys == retA && wl.waveB.keys == retB);
		assertAllNull(retA, retB);

		wl.waveA.indexInsert(wl.waveA.indexOf(c1), c1, 42);
		int hit = wl.waveA.indexOf(c1);
		assertEquals(42, wl.waveA.indexGet(hit));
		wl.waveA.indexSet(hit, 43);
		assertEquals(43, wl.waveA.get(c1));
		wl.waveA.stamp = -1;
		wl.waveA.advanceStamp();
		assertTrue(wl.waveA.stamp == 1 && wl.waveA.get(c1) == FreshReturnTracker.StampedConfigTable.NOT_FOUND);
		wl.waveA.stamp = -1;
		wl.waveA.indexInsert(wl.waveA.indexOf(c1), c1, 2);
		insertWave(wl.waveA, dummy, 100, 24);
		wl.waveA.stamp = -1;
		wl.waveA.clearAndTrim();
		assertEquals(1, wl.waveA.stamp);

		wl.reset();
		int chain = wl.push(EF, 100);
		int altBr = wl.push(EF, 101);
		for (int i = 0; i < 650; i++) {
			chain = wl.union(wl.push(chain, 200 + i), altBr);
			wl.recordNextWavePush(cfg(dummy, i + 1), chain, 0, true, true);
		}
		assertFalse(wl.hasTwoFresh(chain, 99999));
		wl.memoEpoch = -1;
		assertTrue(!wl.hasTwoFresh(chain, 99998) && wl.memoEpoch == 1
			&& wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		wl.clearAndTrim();
		assertTrue(wl.nodeRs == null && wl.workStack == null && wl.waveA.keys == null
			&& !wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));

		// 3. popUnion 32->48 resize, memoVal resize, ensureStack/nextArenaCapacity OOM, unallocated guards, pre-push dedup
		FreshReturnTracker t = new FreshReturnTracker();
		int merged = t.union(t.push(t.push(EF, 10), 50), t.push(t.push(EF, 20), 50));
		while (t.nodeCount < FreshReturnTracker.INITIAL_NODE_CAP) {
			t.push(EF, 1000 + t.nodeCount);
		}
		int popped = t.pop(merged, 50);
		assertTrue(t.nodeRs.length == 48 && t.hasTwoFresh(t.push(popped, 10), 10)
			&& t.hasTwoFresh(t.push(popped, 20), 20) && !t.hasTwoFresh(t.push(popped, 30), 30));

		FreshReturnTracker mv = new FreshReturnTracker();
		int mvU = mv.union(mv.push(EF, 1), mv.push(EF, 2));
		assertFalse(mv.hasTwoFresh(mvU, 99));
		for (int i = 0; i < 16; i++) {
			mvU = mv.union(mvU, mv.push(EF, 100 + i));
		}
		mv.pop(mvU, 1);
		assertTrue(mv.memoStamp.length == 48 && mv.memoVal.length == 32 && !mv.hasTwoFresh(mvU, 99) && mv.memoVal.length == 48);

		FreshReturnTracker fs = new FreshReturnTracker();
		assertTrue(!fs.alreadyContainsPush(1, 0, 10) && fs.pop(1, 10) == EF && !fs.hasTwoFresh(1, 10)
			&& fs.ensureStack(50).length == 64
			&& FreshReturnTracker.nextArenaCapacity(32) == 48 && FreshReturnTracker.nextArenaCapacity(1) == 2
			&& FreshReturnTracker.nextArenaCapacity(1_600_000_000) == FreshReturnTracker.MAX_ARRAY_SIZE
			&& assertThrows(OutOfMemoryError.class, () -> fs.ensureStack(-1)).getMessage().contains("work stack")
			&& assertThrows(OutOfMemoryError.class, () -> fs.ensureStack(OpenTableBase.MAX_CAPACITY + 1)).getMessage().contains("work stack")
			&& assertThrows(OutOfMemoryError.class, () -> FreshReturnTracker.nextArenaCapacity(FreshReturnTracker.MAX_ARRAY_SIZE)).getMessage().contains("arena"));
		fs.push(EF, 1);
		fs.ensureStack(2048);
		fs.clearAndTrim();
		assertTrue(fs.nodeRs != null && fs.workStack == null);

		FreshReturnTracker dedup = new FreshReturnTracker();
		int dp2 = dedup.push(dedup.push(EF, 10), 20);
		int du = dedup.union(dp2, dedup.push(EF, 20));
		assertTrue(!dedup.alreadyContainsPush(dp2, EF, 20) && dedup.alreadyContainsPush(du, EF, 20)
			&& !dedup.alreadyContainsPush(du, dp2, 20) && !dedup.alreadyContainsPush(du, EF, 99)
			&& !dedup.alreadyContainsPush(EF, 0, 10));

		ATNConfig slot = cfg(dummy, 1);
		dedup.recordNextWavePush(slot, EF, 10, false, true);
		int n1 = dedup.nodeCount;
		dedup.recordNextWavePush(slot, EF, 10, false, true);
		dedup.recordNextWavePush(slot, EF, 20, false, true);
		int n2 = dedup.nodeCount;
		dedup.recordNextWavePush(slot, EF, 10, false, true);
		dedup.recordNextWavePush(slot, EF, 20, false, true);
		int p30 = dedup.push(EF, 30);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		assertTrue(n1 <= n2 && dedup.nodeCount == n2 + 2
			&& dedup.hasTwoFresh(dedup.push(dedup.getCurrentWaveFresh(slot, true), 30), 30));

		// 4. StampedConfigTable deterministic &63 rehash/probe collision + 256-slot sparse/dense clear + multi-wave GC hygiene
		FreshReturnTracker.StampedConfigTable tbl = new FreshReturnTracker.StampedConfigTable();
		ATNConfig kA = cfg(dummy, 1);
		int bucket = OpenTableBase.mix32(System.identityHashCode(kA)) & 63;
		ATNConfig kB = null;
		for (int i = 0; i < 4096 && kB == null; i++) {
			ATNConfig cand = cfg(dummy, 2 + i);
			if ((OpenTableBase.mix32(System.identityHashCode(cand)) & 63) == bucket) {
				kB = cand;
			}
		}
		assertNotNull(kB);
		tbl.indexInsert(tbl.indexOf(kA), kA, 111);
		insertWave(tbl, dummy, 200, 15);
		tbl.indexInsert(tbl.indexOf(kB), kB, 222);
		tbl.indexSet(tbl.indexOf(kB), 223);
		assertTrue(tbl.get(kA) == 111 && tbl.get(kB) == 223
			&& tbl.get(cfg(dummy, 99999)) == FreshReturnTracker.StampedConfigTable.NOT_FOUND);
		insertWave(tbl, dummy, 100, 100);
		tbl.clearAndTrim();
		int ucAfter100 = tbl.usedCount;
		tbl.indexInsert(tbl.indexOf(kA), kA, 1);
		int ucAfter1 = tbl.usedCount;
		tbl.clearAndTrim();
		int ucAfterSparse = tbl.usedCount;
		insertWave(tbl, dummy, 500, 70);
		assertTrue(ucAfter100 == 0 && ucAfter1 == 1 && ucAfterSparse == 0 && tbl.usedCount == -1);
		tbl.clearAndTrim();
		for (int wave = 0; wave < 5; wave++) {
			insertWave(tbl, dummy, 1000 + wave * 20, 15);
			tbl.advanceStamp();
		}
		tbl.clearAndTrim();
		assertAllNull(tbl.keys);
	}

	@Test
	public void closureVisitedSetWorklistAndDagEdgeBranches() {
		for (int mask = 0; mask < 8; mask++) {
			boolean sup = (mask & 1) != 0;
			boolean col = (mask & 2) != 0;
			boolean outer = (mask & 4) != 0;
			int fZero = ClosureVisitedSet.packIntraRuleFlags(sup, col, 0, outer);
			assertTrue(ClosureVisitedSet.packIntraRuleFlags(sup, col, -1, outer) != fZero
				&& fZero != ClosureVisitedSet.packIntraRuleFlags(sup, col, 2, outer));
		}

		ClosureVisitedSet visited = new ClosureVisitedSet(16);
		long k1 = ClosureVisitedSet.packKey(10, 1, ClosureVisitedSet.packRuleStopFlags(false, false), ClosureVisitedSet.KIND_RULE_STOP_ENTRY);
		long k2 = ClosureVisitedSet.packKey(10, 1, ClosureVisitedSet.packRuleStopFlags(true, true), ClosureVisitedSet.KIND_RULE_STOP_ENTRY);
		assertTrue(visited.addFast(k1) && !visited.addFast(k1) && visited.addFast(k2));

		PredictionContext ctx1 = lsc(10);
		PredictionContext ctx1Copy = lsc(10);
		PredictionContext ctx2 = lsc(11);
		SemanticContext.Predicate pA1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate pA2 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate pB = new SemanticContext.Predicate(0, 2, false);
		long tag = ClosureVisitedSet.packKey(5, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE);
		assertTrue(visited.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pA1)
			&& !visited.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pA1)
			&& !visited.addWithContext(tag, PredictionContext.EMPTY_LOCAL, pA2));

		// Deterministic slot collisions in 16-slot ctxTable
		int baseMix = OpenTableBase.mix64(tag) ^ (ctx1.hashCode() * 0x9E3779B9) ^ 1;
		int targetSlot = (baseMix ^ (baseMix >>> 16)) & 15;
		SemanticContext.Predicate collP1 = null;
		SemanticContext.Predicate collP2 = null;
		for (int idx = 0; idx < 256 && collP2 == null; idx++) {
			SemanticContext.Predicate cand = new SemanticContext.Predicate(0, idx, false);
			int m = OpenTableBase.mix64(tag) ^ (ctx1.hashCode() * 0x9E3779B9) ^ cand.hashCode();
			if (((m ^ (m >>> 16)) & 15) == targetSlot) {
				if (collP1 == null) {
					collP1 = cand;
				}
				else {
					collP2 = cand;
				}
			}
		}
		PredictionContext collCtx = null;
		for (int rs = 12; rs < 512 && collCtx == null; rs++) {
			PredictionContext cand = lsc(rs);
			int m = OpenTableBase.mix64(tag) ^ (cand.hashCode() * 0x9E3779B9) ^ 1;
			if (((m ^ (m >>> 16)) & 15) == targetSlot) {
				collCtx = cand;
			}
		}
		assertTrue(collP2 != null && collCtx != null);

		ClosureVisitedSet colA = new ClosureVisitedSet(16);
		ClosureVisitedSet colB = new ClosureVisitedSet(16);
		assertTrue(colA.addWithContext(tag, ctx1, SemanticContext.NONE)
			&& !colA.addWithContext(tag, ctx1Copy, SemanticContext.NONE)
			&& colA.addWithContext(tag, collCtx, SemanticContext.NONE)
			&& colA.addWithContext(tag, ctx1, collP1)
			&& colA.addWithContext(tag, ctx1, collP2)
			&& !colA.addWithContext(tag, ctx1Copy, new SemanticContext.Predicate(0, collP1.predIndex, false))
			&& colB.addWithContext(tag, ctx1, collP1)
			&& colB.addWithContext(tag, ctx1, SemanticContext.NONE)
			&& !colB.addWithContext(tag, ctx1, SemanticContext.NONE));

		// Rehash NONE-only -> sparse/dense clear -> pred-triggering -> >1024 shrink on fastKeys, ctxTable, rsTable
		ClosureVisitedSet r1 = new ClosureVisitedSet(16);
		fillPush(r1, 0, 150, ctx1, SemanticContext.NONE);
		boolean r1SemsNull = r1.ctxTable.sems == null;
		r1.clear();
		fillPush(r1, 500, 70, ctx2, SemanticContext.NONE);
		assertTrue(r1SemsNull && r1.ctxTable.usedCount == 70);
		r1.clear();
		r1.clear();

		ClosureVisitedSet rPred = new ClosureVisitedSet(16);
		for (int i = 0; i < 12; i++) {
			rPred.addWithContext(tag, lsc(100 + i), SemanticContext.NONE);
		}
		assertTrue(rPred.addWithContext(tag, lsc(200), pA1));
		rPred.clear();
		rPred.addWithContext(tag, ctx1, SemanticContext.NONE);
		rPred.clear();
		rPred.addWithContext(tag, ctx1, pA1);
		rPred.addWithContext(tag, ctx1, pB);
		rPred.clear();
		fillPush(rPred, 0, 300, ctx1, pA1);
		rPred.clear();
		fillPush(rPred, 0, 900, ctx1, pA1);
		boolean rPredOver = rPred.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		rPred.clear();
		assertTrue(rPredOver && rPred.ctxTable == null);

		ClosureVisitedSet fastSet = new ClosureVisitedSet(64);
		for (int i = 0; i < 5; i++) {
			fastSet.addFast(ClosureVisitedSet.packKey(i + 1, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE));
		}
		int fastUc = fastSet.usedCount;
		fastSet.clear();
		fastSet.clear();
		for (int i = 0; i < 1200; i++) {
			fastSet.addFast(ClosureVisitedSet.packKey(i + 10, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE));
		}
		boolean fastOver = fastSet.isOversized(1024);
		fastSet.clear();
		assertTrue(fastUc == 5 && fastOver && !fastSet.isOversized(1024));

		// Multi-wave return-state gate, stamp rollover, >1024 rsTable drop
		visited.anyRepeatedReturnState = true;
		boolean rsBefore = visited.wasReturnStateRepeated(10);
		visited.anyRepeatedReturnState = false;
		visited.recordQueuedReturnState(10, 0);
		visited.recordQueuedReturnState(10, 0);
		boolean repSameWave = visited.anyRepeatedReturnState;
		visited.recordQueuedReturnState(10, 1);
		assertTrue(!rsBefore && !repSameWave && visited.anyRepeatedReturnState
			&& visited.wasReturnStateRepeated(10) && !visited.wasReturnStateRepeated(20));
		for (int k = 100; k < 112; k++) {
			visited.recordQueuedReturnState(k, 0);
		}
		boolean missRs = visited.wasReturnStateRepeated(99999);
		visited.rsTable.stamp = -1;
		visited.resetReturnStates();
		int rsStamp = visited.rsTable.stamp;
		for (int i = 0; i < 600; i++) {
			visited.recordQueuedReturnState(i, 0);
		}
		boolean rsOver = visited.rsTable.keys.length > 1024 && visited.isOversized(1024);
		visited.clear();
		assertTrue(!missRs && rsStamp == 1 && rsOver && visited.rsTable == null);

		// BfsClosureWorklist (all isOversized branches) & FreshReturnTracker DAG edge branches
		BfsClosureWorklist bwl = new BfsClosureWorklist();
		boolean bwlInit = !bwl.isOversized(8) && bwl.isRetainedBufferAEmpty();
		bwl.prepareFirstNext(4);
		BasicState bs = state(1);
		ATNConfig oneCfg = cfg(bs, 1);
		FreshReturnTracker tc = new FreshReturnTracker();
		boolean tcEmpty = !tc.isOversized(8);
		tc.waveB.indexInsert(tc.waveB.indexOf(oneCfg), oneCfg, 1);
		boolean tcB = tc.waveB.isOversized(16) && !tc.waveB.isOversized(64) && tc.isOversized(16) && !tc.isOversized(64);
		tc.waveA.indexInsert(tc.waveA.indexOf(oneCfg), oneCfg, 1);
		assertTrue(bwlInit && !bwl.isOversized(1024) && bwl.isOversized(4) && tcEmpty && tcB && tc.waveA.isOversized(16));
		tc.clearAndTrim();

		AtnBuilder chB = AtnBuilder.parser(2);
		RuleStartState cr0 = chB.rule(0);
		RuleStartState cr1 = chB.rule(1);
		RuleStartState cr2 = chB.rule(2);
		call(cr0, cr1, 0, cr0.stopState);
		call(cr1, cr2, 0, cr1.stopState);
		BasicState lf1 = branchAtom(chB, cr2, cr2.stopState, 1);
		branchAtom(chB, cr2, cr2.stopState, 2);
		ATN chAtn = chB.buildRaw();
		freezeAll(chAtn);
		ATNStaticSummary sum = chAtn.getStaticSummary();
		ParserATNSimulator sim = plainParser(chAtn, 1).getInterpreter();
		EpsilonClosure ec = new EpsilonClosure(sim);
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet src = cfgSet(cfg(cr0, 1));
		ec.curConfigs = new ATNConfigSet();
		ec.curBusy = ec.retainedBusy();
		ec.curContextCache = cache;
		ec.curStates = chAtn.statesSnapshot;
		ec.curSummary = sum;
		ec.curSummaryEpoch = sum.structuralEpoch;
		ec.curDirect = true;
		ec.runWaves(sim, src, ec.curConfigs, sum, false, cache, false, true);
		boolean bufAEmpty = ec.isRetainedBufferAEmpty();
		ec.retainedBufferA().add(cfg(lf1, 1));
		boolean bufANonEmpty = !ec.isRetainedBufferAEmpty();
		int capA = 16;
		while (ec.retainedBufferA().isOversized(capA)) {
			capA <<= 1;
		}
		for (int i = 0; i < capA * 2; i++) {
			ec.retainedBufferB().add(cfg(lf1, 1 + i));
		}
		assertTrue(bufAEmpty && bufANonEmpty && ec.isOversized(4) && ec.isOversized(capA) && !ec.isOversized(1 << 20));
		ec.bfsWorklist.clearBuffers();
		chAtn.bumpStructuralEpoch();
		ec.visited.clear();
		ATNConfigSet staleDst = new ATNConfigSet();
		ec.curConfigs = staleDst;
		ec.runWaves(sim, src, staleDst, sum, false, cache, false, true);
		EpsilonClosureColdOps.recordQueuedPush(ec, null, 10, false, 0);
		ec.unbind();

		EpsilonClosure cleanEc = new EpsilonClosure(sim);
		cleanEc.returnTracker = tc;
		insertWave(tc.waveA, bs, 200, 20);
		assertTrue(staleDst.getStates().contains(lf1) && cleanEc.isOversized(32) && !cleanEc.isOversized(1 << 20));
		tc.clearAndTrim();

		FreshReturnTracker dag = new FreshReturnTracker();
		int deepU = dag.push(EF, 1);
		for (int i = 0; i < 40; i++) {
			deepU = dag.union(deepU, dag.push(EF, 100 + i));
		}
		FreshReturnTracker wsOnly = new FreshReturnTracker();
		int[] fib = new int[21];
		fib[0] = wsOnly.push(EF, 10);
		fib[1] = wsOnly.push(EF, 11);
		fib[2] = wsOnly.push(EF, 12);
		for (int i = 3; i < fib.length; i++) {
			fib[i] = wsOnly.union(fib[i - 1], fib[i - 3]);
		}
		assertTrue(dag.pop(deepU, 1) == EF && dag.memoStamp != null && dag.memoVal == null
			&& !dag.hasTwoFresh(deepU, 999) && dag.memoVal != null
			&& !wsOnly.hasTwoFresh(fib[20], 888) && wsOnly.isOversized(32) && !wsOnly.isOversized(64));

		FreshReturnTracker d2 = new FreshReturnTracker();
		int x = d2.push(EF, 10);
		int y = d2.push(EF, 20);
		int z = d2.push(EF, 30);
		int uXY = d2.union(x, y);
		int baseLow = d2.union(d2.push(EF, 7), d2.push(EF, 8));
		int sharedBr = d2.union(d2.push(baseLow, 44), d2.push(EF, 9));
		int sharedSing = d2.push(sharedBr, 44);
		int diamondTop = d2.union(d2.union(d2.push(baseLow, 9), d2.push(sharedSing, 55)), d2.push(d2.push(sharedSing, 44), 56));
		FreshReturnTracker pg = new FreshReturnTracker();
		int deepPush = pg.push(EF, 50);
		for (int i = 0; i < 35; i++) {
			deepPush = pg.push(deepPush, 60 + i);
		}
		assertTrue(!d2.hasTwoFresh(d2.union(uXY, d2.union(y, x)), 10)
			&& !d2.hasTwoFresh(d2.union(d2.push(uXY, 40), d2.union(uXY, z)), 10)
			&& !d2.hasTwoFresh(d2.union(d2.push(y, 99), uXY), 10)
			&& d2.hasTwoFresh(d2.union(y, d2.push(x, 10)), 10)
			&& d2.hasTwoFresh(d2.union(d2.push(d2.push(d2.push(z, 44), 44), 44), y), 44)
			&& d2.hasTwoFresh(diamondTop, 44) && !d2.hasTwoFresh(diamondTop, 777)
			&& d2.pop(d2.union(d2.union(sharedBr, d2.push(baseLow, 9)), d2.union(sharedBr, d2.push(baseLow, 11))), 44) == baseLow
			&& !pg.hasTwoFresh(pg.union(deepPush, pg.push(EF, 99)), 777) && pg.workStack.length >= 64);
	}

	@Test(timeout = 15000)
	public void deepPreExistingContextDagCyclicClosureAndActivePushShrink() {
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		RuleStartState r1 = b.rule(1);
		RuleStartState r2 = b.rule(2);
		RuleStartState outer = b.rule(3);
		BasicState r0F = callAtom(b, r0, r1, r0.stopState, 1);
		BasicState r2F = b.basic(2);
		BasicState r0L = branchAtom(b, r0, r0.stopState, 2);
		BasicState r2AL = branchAtom(b, r2F, r0.stopState, 4);
		BasicState r1L = branchAtom(b, r1, r1.stopState, 1);
		BasicState outFA = b.basic(3);
		BasicState outFB = b.basic(3);
		call(r0, r2, 0, r2F);
		call(r2F, r0, 0, r0F);
		callAtom(b, r1, r0, r1.stopState, 3);
		call(r1, r0, 0, r1.stopState).optimizedTailCall = true;
		eps(r2, r2.stopState);
		atom(outer, outFA, 4);
		atom(outFA, outer.stopState, 4);
		atom(outFB, outer.stopState, 3);
		ATN atn = b.buildRaw();
		freezeAll(atn);
		assertTrue(atn.getStaticSummary().hasZeroTokenRuleCycle);

		PredictionContext deep = PredictionContext.EMPTY_LOCAL;
		for (int i = 0; i < 1000; i++) {
			deep = new ArrayPredictionContext(
				new PredictionContext[] { sc(deep, outFA.stateNumber), sc(deep, outFB.stateNumber) },
				new int[] { outFA.stateNumber, outFB.stateNumber });
		}
		ATNConfigSet src = cfgSet(ATNConfig.create(r0, 1, deep), cfg(r0, 2));

		Parser parser = plainParser(atn, 1, 2);
		ParserATNSimulator directSim = parser.getInterpreter();
		directSim.optimize_tail_calls = true;
		directSim.tail_call_preserves_sll = false;
		EpsilonClosure directEc = new EpsilonClosure(directSim);
		ATNConfigSet directOut = closeSet(directEc, src, false, true, new PredictionContextCache(), false);
		assertTrue(directOut.getStates().contains(r0L) && directOut.getStates().contains(r1L)
			&& directOut.getStates().contains(r2AL) && directEc.returnTracker != null
			&& (directEc.returnTracker.nodeRs == null || directEc.returnTracker.nodeRs.length <= 256));

		ParserATNSimulator virtualSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts,
					contextCache, depth, treatEofAsEpsilon);
			}
		};
		virtualSim.optimize_tail_calls = true;
		virtualSim.tail_call_preserves_sll = false;
		ATNConfigSet virtualOut = new ATNConfigSet();
		virtualSim.closure(src, virtualOut, false, true, new PredictionContextCache(), false);
		EpsilonClosure vEc = virtualSim.epsilonClosure();
		assertTrue(directOut.getStates().equals(virtualOut.getStates())
			&& (vEc.returnTracker.nodeRs == null || vEc.returnTracker.nodeRs.length <= 256));

		AtnBuilder tb = AtnBuilder.parser(1);
		tb.basic(0);
		EpsilonClosure shrinkEc = new EpsilonClosure(plainParser(tb.atn, 1).getInterpreter());
		for (int i = 0; i < 1050; i++) {
			shrinkEc.pushActiveReturn(i);
		}
		assertTrue(shrinkEc.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		shrinkEc.shrinkActivePushReturns();
		assertTrue(!shrinkEc.isOversized(64) && shrinkEc.popFresh(1, 10) == EF);
	}

	@Test(timeout = 15000)
	public void zeroTokenCycleStaticAnalysisAndFailClosedGuards() {
		// 1. Acyclic 10-rule DAG with duplicate edges (>16 CSR growth) & nullable leaf -> false
		AtnBuilder acB = AtnBuilder.parser(3);
		RuleStartState[] acR = new RuleStartState[10];
		for (int i = 0; i < 10; i++) {
			acR[i] = acB.rule(i);
		}
		eps(acR[9], acR[9].stopState);
		for (int i = 0; i < 9; i++) {
			for (int j = i + 1; j < 10; j++) {
				callAtom(acB, acR[i], acR[j], acR[i].stopState, 1);
			}
			callAtom(acB, acR[i], acR[i + 1], acR[i].stopState, 2);
		}
		assertFalse(hasCycle(acB.buildRaw()));

		// 2. Direct, hidden nullable-prefix, mutual, RuleStop->RuleTransition, and synthetic optNull cycles -> true
		AtnBuilder dirB = AtnBuilder.parser(2);
		RuleStartState d0 = dirB.rule(0);
		callAtom(dirB, d0, d0, d0.stopState, 1);
		assertTrue(hasCycle(dirB.buildRaw()));

		AtnBuilder hidB = AtnBuilder.parser(2);
		RuleStartState h0 = hidB.rule(0);
		RuleStartState hOpt = hidB.rule(1);
		BasicState afterOpt = hidB.basic(0);
		call(h0, hOpt, 0, afterOpt);
		callAtom(hidB, afterOpt, h0, h0.stopState, 1);
		eps(hOpt, hOpt.stopState);
		assertTrue(hasCycle(hidB.buildRaw()));

		AtnBuilder mutB = AtnBuilder.parser(2);
		RuleStartState m0 = mutB.rule(0);
		RuleStartState m1 = mutB.rule(1);
		callAtom(mutB, m0, m1, m0.stopState, 1);
		callAtom(mutB, m1, m0, m1.stopState, 2);
		assertTrue(hasCycle(mutB.buildRaw()));

		AtnBuilder srB = AtnBuilder.parser(2);
		RuleStartState sr0 = srB.rule(0);
		RuleStartState sr1 = srB.rule(1);
		eps(sr0, sr0.stopState);
		call(sr0.stopState, sr1, 0, sr0.stopState);
		atom(sr1, sr1.stopState, 1);
		assertTrue(hasCycle(srB.buildRaw()));

		AtnBuilder onB = AtnBuilder.parser(2);
		RuleStartState on0 = onB.rule(0);
		RuleStartState on1 = onB.rule(1);
		BasicState onAfter1 = onB.basic(0);
		call(on0, on1, 0, onAfter1);
		call(onAfter1, on0, 0, on0.stopState);
		atom(on1, on1.stopState, 1);
		on1.addOptimizedTransition(new AtomTransition(on1.stopState, 1));
		on1.addOptimizedTransition(new EpsilonTransition(on1.stopState));
		assertTrue(hasCycle(onB.buildRaw()));

		// 3. Null slots (false), shared followState (false), empty parser ATN (null)
		AtnBuilder nsB = AtnBuilder.parser(2);
		RuleStartState ns0 = nsB.rule(0);
		atom(ns0, ns0.stopState, 1);
		ATN nsAtn = nsB.buildRaw();
		nsAtn.ruleToStartState = new RuleStartState[] { ns0, null };
		nsAtn.ruleToStopState = new RuleStopState[] { ns0.stopState, null };
		assertTrue(!hasCycle(nsAtn) && new ATN(ATNType.PARSER, 1).getStaticSummary() == null);

		AtnBuilder sfB = AtnBuilder.parser(2);
		RuleStartState sf0 = sfB.rule(0);
		RuleStartState sf1 = sfB.rule(1);
		call(sf0, sf1, 0, callAtom(sfB, sf0, sf1, sf0.stopState, 1));
		eps(sf1, sf1.stopState);
		assertFalse(hasCycle(sfB.buildRaw()));

		// 4. Mid-rule malformed RuleTransition & synthetic optimizedTailCall nullability fail closed
		AtnBuilder midB = AtnBuilder.parser(2);
		RuleStartState mStart = midB.rule(0);
		RuleStartState rogue = midB.add(new RuleStartState(), 0);
		rogue.stopState = mStart.stopState;
		atom(mStart, rogue, 1);
		callAtom(midB, rogue, rogue, mStart.stopState, 2);
		ATN midAtn = midB.buildRaw();
		freezeAll(midAtn);
		Parser midP = plainParser(midAtn, 2);
		closeSet(midP.getInterpreter().epsilonClosure(), cfgSet(cfg(rogue, 1)), false, true, new PredictionContextCache(), false);
		assertTrue(midAtn.getStaticSummary().hasZeroTokenRuleCycle && midP.getInterpreter().epsilonClosure().returnTracker != null);

		AtnBuilder tnB = AtnBuilder.parser(3);
		RuleStartState t0 = tnB.rule(0);
		RuleStartState t1 = tnB.rule(1);
		RuleStartState t2 = tnB.rule(2);
		BasicState t0After = tnB.basic(0);
		call(t0, t1, 0, t0After);
		eps(t0, t0.stopState);
		BasicState t0Leaf = callAtom(tnB, t0After, t0, t0.stopState, 1);
		BasicState t1Atom = tnB.basic(1);
		call(t1, t2, 0, t1Atom).optimizedTailCall = true;
		atom(t1Atom, t1.stopState, 2);
		eps(t2, t2.stopState);
		ATN tnAtn = tnB.buildRaw();
		freezeAll(tnAtn);
		Parser tnP = plainParser(tnAtn, 1);
		tnP.getInterpreter().optimize_tail_calls = true;
		tnP.getInterpreter().tail_call_preserves_sll = false;
		assertTrue(tnAtn.getStaticSummary().hasZeroTokenRuleCycle
			&& closeSet(tnP.getInterpreter().epsilonClosure(), cfgSet(cfg(t0, 1)),
				false, true, new PredictionContextCache(), false).getStates().contains(t0Leaf));

		// 5. Detached/OOB/null/wrong-slot fail-closed guards
		AtnBuilder badB = AtnBuilder.parser(2);
		RuleStartState b0 = badB.rule(0);
		RuleStartState b1 = badB.rule(1);
		eps(b1, b1.stopState);
		ATN badAtn = badB.buildRaw();
		RuleStartState detachedR = new RuleStartState();
		RuleStartState oobR = badB.add(new RuleStartState(), 5);
		RuleTransition nullTgtRt = new RuleTransition(b0, 0, 0, b0.stopState);
		nullTgtRt.target = null;
		EpsilonTransition nullEps = new EpsilonTransition(b0.stopState);
		nullEps.target = null;
		b0.addTransition(nullEps);
		for (Transition tr : new Transition[] {
			new RuleTransition(detachedR, 0, 0, b0.stopState), new RuleTransition(oobR, 5, 0, b0.stopState),
			new RuleTransition(b1, 1, 0, null), new RuleTransition(b1, 1, 0, state(999)),
			new RuleTransition(b1, 1, 0, state(-1)), new RuleTransition(b1, 1, 0, state(0)), nullTgtRt,
			nullEps, new EpsilonTransition(state(999)), new EpsilonTransition(state(-1)), new EpsilonTransition(state(0))
		}) {
			b0.setTransition(0, tr);
			assertTrue(hasCycle(badAtn));
		}

		for (int badStartNum : new int[] { 999, 0 }) {
			ATN dsAtn = new ATN(ATNType.PARSER, 2);
			RuleStartState ds0 = new RuleStartState();
			ds0.stateNumber = badStartNum;
			ds0.stopState = new RuleStopState();
			dsAtn.addState(ds0.stopState);
			dsAtn.ruleToStartState = new RuleStartState[] { ds0 };
			dsAtn.ruleToStopState = new RuleStopState[] { ds0.stopState };
			assertTrue(hasCycle(dsAtn));
		}

		// 6. 3-pass optNull acyclic convergence + pureLeaf + null states[] slot + CallGraph edgeTag rollover
		AtnBuilder mpB = AtnBuilder.parser(2);
		RuleStartState mp0 = mpB.rule(0);
		RuleStartState mp1 = mpB.rule(1);
		RuleStartState mp2 = mpB.rule(2);
		BasicState mp2After = mpB.basic(2);
		RuleStartState mp3 = mpB.rule(3);
		call(mp0, mp1, 0, mp0.stopState);
		call(mp1, mp2, 0, mp1.stopState);
		atom(mp2, mp2.stopState, 1);
		mp2.addOptimizedTransition(new EpsilonTransition(mp2After));
		mp2.addOptimizedTransition(new EpsilonTransition(mp2.stopState));
		call(mp2After, mp3, 0, mp2.stopState);
		atom(mp3, mp3.stopState, 2);
		ATN mpAtn = mpB.buildRaw();
		mpAtn.states.add(null);
		freezeAll(mpAtn);
		assertTrue(mp3.pureLeaf && !mpAtn.getStaticSummary().hasZeroTokenRuleCycle);

		ZeroTokenCycleAnalyzer.CallGraph g = new ZeroTokenCycleAnalyzer.CallGraph(2);
		g.reset();
		int tag1 = g.nextEdgeTag();
		g.addEdge(0, 1, tag1);
		assertTrue(!g.hasCycle() && g.edgeSeen[1] == tag1);
		g.edgeTagBase = -1;
		assertTrue(g.nextEdgeTag() == 1 && g.edgeTagBase == 1);
	}

	@Test(timeout = 15000)
	public void optimizedTransitionEpochOrderAndDeepNestingLinearScaling() {
		AtnBuilder ob = AtnBuilder.parser(3);
		RuleStartState r0 = ob.rule(0);
		RuleStartState r1 = ob.rule(1);
		BasicState r1F = ob.basic(1);
		callAtom(ob, r0, r1, r0.stopState, 2);
		atom(r1, r1.stopState, 1);
		atom(r1F, r1.stopState, 3);
		ATN optAtn = ob.buildRaw();
		freezeAll(optAtn);

		boolean preCyc = optAtn.getStaticSummary().hasZeroTokenRuleCycle;
		optAtn.bumpStructuralEpoch();
		boolean epochMatch = optAtn.structuralEpoch() == optAtn.getStaticSummary().structuralEpoch;
		r1.addOptimizedTransition(new AtomTransition(r1.stopState, 1));
		int ep = optAtn.structuralEpoch();
		assertTrue(!preCyc && epochMatch
			&& assertThrows(IndexOutOfBoundsException.class, () -> r1.setOptimizedTransition(99, new AtomTransition(r1.stopState, 1))) != null
			&& assertThrows(IndexOutOfBoundsException.class, () -> r1.removeOptimizedTransition(99)) != null
			&& ep == optAtn.structuralEpoch() && !optAtn.getStaticSummary().hasZeroTokenRuleCycle);

		r1.addOptimizedTransition(new RuleTransition(r0, 0, 0, r1F));
		boolean invalidated = optAtn.staticSummary == null && optAtn.getStaticSummary().hasZeroTokenRuleCycle;
		EpsilonClosure ec = plainParser(optAtn, 1).getInterpreter().epsilonClosure();
		boolean hitR1 = closeSet(ec, cfgSet(cfg(r0, 1)), false, true, new PredictionContextCache(), false).getStates().contains(r1)
			&& ec.returnTracker != null;
		r1.setOptimizedTransition(1, new AtomTransition(r1.stopState, 2));
		r1.removeOptimizedTransition(1);
		assertTrue(invalidated && hitR1 && !optAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// GROOVY-12898 deep nesting (depth = 600): direct & ProfilingATNSimulator stay O(D)
		AtnBuilder db = AtnBuilder.parser(4);
		RuleStartState start = db.rule(0);
		BasicBlockStartState dec = altBlock(db, start);
		BasicState alt1Id = db.basic(0);
		BasicState alt1Lp = db.basic(0);
		BasicState alt1Call = db.basic(0);
		eps(dec, alt1Id);
		branchAtom(db, dec, dec.endState, 4);
		atom(alt1Id, alt1Lp, 1);
		atom(alt1Lp, alt1Call, 2);
		BasicState alt1Rp = callAtom(db, alt1Call, start, dec.endState, 3);
		ATN deepAtn = db.build();
		freezeAll(deepAtn);
		assertFalse(deepAtn.getStaticSummary().hasZeroTokenRuleCycle);

		final int depth = 600;
		List<Token> tokens = new ArrayList<Token>(depth * 3 + 1);
		ParserRuleContext ctx = ParserRuleContext.emptyContext();
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(1, "a"));
			tokens.add(new CommonToken(2, "("));
			ctx = new ParserRuleContext(ctx, alt1Rp.stateNumber);
		}
		tokens.add(new CommonToken(4, "1"));
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(3, ")"));
		}

		CommonTokenStream dStream = new CommonTokenStream(new ListTokenSource(tokens));
		dStream.LA(1);
		ParserATNSimulator directSim = plainParser(deepAtn, dStream).getInterpreter();
		directSim.setPredictionMode(PredictionMode.LL);
		int directAlt = directSim.adaptivePredict(dStream, 0, ctx);

		deepAtn.clearDFA();
		CommonTokenStream pStream = new CommonTokenStream(new ListTokenSource(tokens));
		pStream.LA(1);
		ProfilingATNSimulator profSim = new ProfilingATNSimulator(plainParser(deepAtn, pStream));
		profSim.setPredictionMode(PredictionMode.LL);
		int profAlt = profSim.adaptivePredict(pStream, 0, ctx);
		FreshReturnTracker pt = profSim.epsilonClosure().returnTracker;
		assertTrue(directAlt == 1 && directSim.epsilonClosure().returnTracker == null
			&& profAlt == directAlt && (pt == null || pt.nodeRs == null || pt.nodeRs.length <= 64));
	}
}
