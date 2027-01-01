/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted branch, byte-budgeted eviction, re-entrant CAS, and quiescence /
 * guard-compilation coverage suite for {@link DfaEvictor} and
 * {@link FlatParserDfaBuilder}.
 */
public class TestCovAtnEvictorAndFlatParserBuilder {

	private static ATN buildParserAtn(int numDecisions, int maxTok) {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(maxTok);
		RuleStartState r0 = b.rule(0);
		ATNState cur = r0;
		for (int d = 0; d < numDecisions; d++) {
			BasicBlockStartState blk = b.block(0);
			BasicState a1 = b.basic(0), a2 = b.basic(0);
			ATNTestHelpers.eps(cur, blk);
			ATNTestHelpers.eps(blk, a1);
			ATNTestHelpers.eps(blk, a2);
			ATNTestHelpers.atom(a1, blk.endState, 1);
			ATNTestHelpers.atom(a2, blk.endState, 2);
			cur = blk.endState;
		}
		ATNTestHelpers.eps(cur, r0.stopState);
		return b.build();
	}

	private static DFAState addDummyState(DFA dfa, int uniqueAtN) {
		BasicState bs = new BasicState();
		bs.stateNumber = uniqueAtN;
		ATNConfigSet cfgs = new ATNConfigSet();
		cfgs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs.clone(true));
		return dfa.addState(s);
	}

	@Test
	public void testDfaEvictorValidationBudgetModesBackoffReentrancyAndLexerEviction() {
		// 1. Constructor & configure validation
		try {
			new DfaEvictor(-1, 0L, DfaEvictionPolicy.DEFAULT, 4, 0);
			fail("Expected IAE for negative states");
		}
		catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("maxDfaStates")); }
		try {
			new DfaEvictor(0, -1L, DfaEvictionPolicy.DEFAULT, 4, 0);
			fail("Expected IAE for negative bytes");
		}
		catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("maxDfaBytes")); }
		try {
			new DfaEvictor(0, 0L, DfaEvictionPolicy.DEFAULT, 4, 0);
			fail("Expected IAE for both zero");
		}
		catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("must be > 0")); }

		ATN atn = buildParserAtn(3, 8);
		try {
			DfaEvictor.configureMaxDfaStates(atn, -1, DfaEvictionPolicy.DEFAULT);
			fail("Expected IAE");
		}
		catch (IllegalArgumentException expected) { assertNotNull(expected.getMessage()); }
		try {
			DfaEvictor.configureMaxDfaBytes(atn, -1L, DfaEvictionPolicy.DEFAULT);
			fail("Expected IAE");
		}
		catch (IllegalArgumentException expected) { assertNotNull(expected.getMessage()); }

		// Configure 0 when optRegistry == null -> fast return without creating registry
		DfaEvictor.configureMaxDfaStates(atn, 0, DfaEvictionPolicy.DEFAULT);
		DfaEvictor.configureMaxDfaBytes(atn, 0L, DfaEvictionPolicy.DEFAULT);
		assertNull(atn.optRegistry);

		// Configure states, then bytes (preserves states!), then clear both back to 0
		DfaEvictor.configureMaxDfaStates(atn, 2048, DfaEvictionPolicy.DEFAULT);
		DfaEvictor.configureMaxDfaBytes(atn, 1024 * 1024L, DfaEvictionPolicy.DEFAULT);
		DfaEvictor ev = atn.optRegistry.dfaEvictor;
		assertNotNull(ev);
		assertEquals(2048, ev.getMaxDfaStates());
		assertEquals(1024 * 1024L, ev.getMaxDfaBytes());
		assertTrue(ev.getLowWaterStates() > 0 && ev.getLowWaterBytes() > 0L);
		assertSame(DfaEvictionPolicy.DEFAULT, ev.getPolicy());
		DfaEvictor.configureMaxDfaStates(atn, 0, DfaEvictionPolicy.DEFAULT);
		assertNotNull(atn.optRegistry.dfaEvictor); // bytes still active
		DfaEvictor.configureMaxDfaBytes(atn, 0L, DfaEvictionPolicy.DEFAULT);
		assertNull(atn.optRegistry.dfaEvictor);

		// 2. Helper math & siftDown edge cases
		assertEquals(0L, DfaEvictor.saturatingMul(0L, 5L));
		assertEquals(0L, DfaEvictor.saturatingMul(5L, -1L));
		assertEquals(Long.MAX_VALUE, DfaEvictor.saturatingMul(Long.MAX_VALUE / 2 + 10, 4L));
		assertEquals(15L, DfaEvictor.saturatingMul(3L, 5L));
		assertEquals(Long.MAX_VALUE, DfaEvictor.saturatingAdd(Long.MAX_VALUE, 1L));
		assertEquals(10L, DfaEvictor.saturatingAdd(4L, 6L));
		assertEquals(1, DfaEvictor.ageWeight(0));
		assertEquals(5, DfaEvictor.ageWeight(5));
		assertEquals(16, DfaEvictor.ageWeight(99));
		int[] decs = new int[] { 0, 1, 2 };
		long[] scores = new long[] { 1L, 10L, 20L };
		DfaEvictor.siftDown(decs, scores, 3, 0);
		assertEquals(2, decs[0]);

		// 3. Parser byte + state eviction, growth array expansion (> 16), touch, hot flat damping,
		//    ShadowFullDFA accounting, backoff when heap.size == 0, re-entrant tryEvict CAS busy, and contextCache trim!
		DfaEvictionPolicy lowMin = new DfaEvictionPolicy(false, 2, 0.5f);
		DfaEvictor pEv = new DfaEvictor(8, 2048L, lowMin, 3, 0);
		atn.getOptRegistry().setDfaEvictor(pEv);

		// Warm touch in-bounds, duplicate same-gen, and out-of-bounds
		DfaEvictor.touch(atn, atn.decisionToDFA[0]);
		DfaEvictor.touchDecisionIfActive(atn, 0);
		DfaEvictor.touchDecisionIfActive(atn, -1);
		DfaEvictor.touchDecisionIfActive(atn, 999);
		pEv.recordModeWarmTouch(-1);
		pEv.recordModeWarmTouch(999);
		pEv.recordModeWarmTouch(0);
		pEv.recordModeWarmTouch(0);

		// recordStateAdded growth beyond MIN_GEN_ARRAY (16) for both decision and mode IDs
		pEv.recordStateAdded(atn, 25);
		pEv.recordStateAdded(atn, -(25 + 1));
		assertTrue(pEv.getApproxTotalStates() >= 2L);
		assertTrue(pEv.getApproxTotalBytes() >= 2L);
		assertTrue(pEv.getAvgStateBytes() >= 128L);

		// Empty DFAs -> tryEvict returns false
		assertFalse(pEv.tryEvict(atn, null));

		// Populate dec 0 (5 states > minStates) & dec 1 (6 states > minStates) while evictorActive is temporarily off
		// so explicit tryEvict(atn, callback) executes the full eviction round + re-entrancy check!
		atn.getOptRegistry().setDfaEvictor(null);
		for (int i = 0; i < 5; i++) addDummyState(atn.decisionToDFA[0], 100 + i);
		for (int i = 0; i < 6; i++) addDummyState(atn.decisionToDFA[1], 200 + i);
		atn.decisionToDFA[2] = null; // exercises dfa == null skip in collectCandidates!
		atn.getOptRegistry().setDfaEvictor(pEv);
		// Publish a FlatParserDfaTable on dec 0 to exercise flat byte estimate & hot flat damping on gen > 0
		byte[] tc = new byte[10];
		short[] st = new short[10];
		Arrays.fill(st, FlatParserDfaTable.EDGE_BAIL);
		short[] tr = new short[4];
		FlatParserDfaTable flat0 = new FlatParserDfaTable(tc, st, tr, 1, 1, 2, false, false);
		atn.getOptRegistry().publishFlatTable(0, flat0);

		// EvictionCallback exercises re-entrant tryEvict (returns false while evicting == true!)
		final boolean[] reentrantResult = new boolean[] { true };
		final int[] evictedCount = new int[1];
		assertTrue(pEv.tryEvict(atn, new DfaEvictor.EvictionCallback() {
			@Override public void onDecisionEvicted(int decision) {
				reentrantResult[0] = pEv.tryEvict(atn, null);
				evictedCount[0]++;
			}
		}));
		assertFalse("Re-entrant tryEvict must return false", reentrantResult[0]);
		assertTrue(evictedCount[0] >= 1);
		assertTrue(pEv.getEvictionRounds() >= 1L);
		assertTrue(pEv.getEvictedDecisions() >= 1L);

		// Second round with currentEvictGen > 0 triggers allowFlatDamp (dec 0 touched & has flat0)
		atn.getOptRegistry().setDfaEvictor(null);
		for (int i = 0; i < 5; i++) addDummyState(atn.decisionToDFA[0], 300 + i);
		for (int i = 0; i < 6; i++) addDummyState(atn.decisionToDFA[1], 400 + i);
		atn.getOptRegistry().setDfaEvictor(pEv);
		atn.getOptRegistry().publishFlatTable(0, flat0);
		pEv.recordDecisionWarmTouch(0);
		assertTrue(pEv.tryEvict(atn, null));

		// Over-budget with heap.size == 0 (all decisions <= minStates=20) triggers backoff threshold + trimContextCache!
		atn.getOptRegistry().setDfaEvictor(null);
		DfaEvictor backoffEv = new DfaEvictor(2, 100L, new DfaEvictionPolicy(false, 20, 0.5f), 3, 0);
		for (int i = 0; i < 4; i++) addDummyState(atn.decisionToDFA[0], 500 + i);
		assertFalse(backoffEv.tryEvict(atn, null));
		backoffEv.onClearAll();
		assertEquals(0L, backoffEv.getApproxTotalStates());

		// 4. Protected vs unprotected lexer ATN eviction
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(8);
		lb.mode("M0");
		lb.mode("M1");
		ATN lexAtn = lb.build();
		DfaEvictor protLexEv = new DfaEvictor(2, 0L, new DfaEvictionPolicy(true, 0, 0.5f), 0, 2);
		assertFalse(protLexEv.tryEvict(lexAtn, null)); // protectLexer && LEXER -> false

		DfaEvictor unprotLexEv = new DfaEvictor(2, 512L, new DfaEvictionPolicy(false, 1, 0.5f), 0, 2);
		for (int i = 0; i < 4; i++) addDummyState(lexAtn.modeToDFA[0], 600 + i);
		lexAtn.modeToDFA[1] = null; // exercises null mode DFA skip
		lexAtn.getOptRegistry().setDfaEvictor(unprotLexEv);
		final int[] lexEvicted = new int[1];
		assertTrue(unprotLexEv.tryEvict(lexAtn, new DfaEvictor.EvictionCallback() {
			@Override public void onDecisionEvicted(int decision) {
				lexEvicted[0] = decision;
			}
		}));
		assertEquals(-1, lexEvicted[0]); // -(mode 0 + 1)

		// Empty ATN with no decDfas/modeDfas -> decN==0 && modeN==0 -> false
		ATN emptyP = new ATN(ATNType.PARSER, 4);
		assertFalse(unprotLexEv.tryEvict(emptyP, null));
	}

	@Test
	public void testFlatParserDfaBuilderQuiescenceMissesAndAllBuildRejections() {
		// 1. quiescenceThreshold clamping
		assertEquals(512, FlatParserDfaBuilder.quiescenceThreshold(-1));
		assertEquals(512, FlatParserDfaBuilder.quiescenceThreshold(0));
		assertEquals(1024, FlatParserDfaBuilder.quiescenceThreshold(1));
		assertEquals(8192, FlatParserDfaBuilder.quiescenceThreshold(99));

		// 2. onWarmMultiHit: d < 0, precedence DFA -> SKIP, global quiescence, deferred -> wakeDeferred, miss -> rebuild -> disable
		ATN atn = buildParserAtn(2, 300);
		DFA dfa0 = atn.decisionToDFA[0];
		DFA negDfa = new DFA(atn.decisionToState.get(0), -1);
		FlatParserDfaBuilder.onWarmMultiHit(atn, negDfa); // d < 0 ignored

		// Precedence DFA gets SKIP immediately
		StarLoopEntryState ps = new StarLoopEntryState();
		ps.atn = atn;
		ps.precedenceRuleDecision = true;
		DFA precDfa = new DFA(ps, 1);
		FlatParserDfaBuilder.onWarmMultiHit(atn, precDfa);
		assertSame(FlatParserDfaTable.SKIP, atn.optRegistry.flatTables[1]);

		// Advance past GLOBAL_QUIESCENCE_HITS -> small DFA (< 16 states) builds null -> STATE_DEFERRED + SKIP!
		DFAState s0 = addDummyState(dfa0, 10);
		dfa0.s0.set(s0);
		AtnOptRegistry reg = atn.getOptRegistry();
		reg.flatGlobalWarmHits = FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS - 1;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		assertTrue(reg.flatAtnQuiescent);
		FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
		slot.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		assertSame(FlatParserDfaTable.SKIP, reg.flatTables[0]); // deferred because numNonTerm == 1 < 16!
		// While deferred with unchanged edgeTick -> no-op; bump edgeTick -> wakeDeferred!
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		slot.edgeTick++;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		assertEquals(1, slot.warmHits);

		// 3. onFlatMiss: AOT table with slot == null creates slot (lines 141-144!), reaches MAX_REBUILDS -> STATE_DISABLED
		ATN aotAtn = buildParserAtn(1, 8);
		DFA aotDfa = aotAtn.decisionToDFA[0];
		DFAState aotS0 = addDummyState(aotDfa, 20);
		aotDfa.s0.set(aotS0);
		byte[] tc = new byte[10];
		short[] st = new short[10];
		Arrays.fill(st, FlatParserDfaTable.EDGE_BAIL);
		short[] tr = new short[4];
		FlatParserDfaTable aotTbl = new FlatParserDfaTable(tc, st, tr, 1, 1, 2, false, true);
		FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl); // reg == null -> no-op
		aotAtn.getOptRegistry().publishFlatTable(0, aotTbl);
		// Trigger MISS_REBUILD_THRESHOLD misses MAX_REBUILDS times
		for (int rc = 0; rc < FlatParserDfaBuilder.MAX_REBUILDS; rc++) {
			aotAtn.getOptRegistry().publishFlatTable(0, aotTbl);
			for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
				FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl);
			}
		}
		assertSame(FlatParserDfaTable.SKIP, aotAtn.getOptRegistry().flatTables[0]);

		// 4. buildWithGuards: EdgeCollector growth (>16 edges), nonTerms growth (>16 states),
		//    encodeTarget branches (ERROR, predicates, mutable configs, conflictInfo==null, localExact, SLL conflict, >MAX_DIRECT_ALT),
		//    MAX_CLASSES (>256 distinct columns -> null), and bfsTruncated (>512 states)!
		ATN bigAtn = buildParserAtn(1, 270);
		DFA bigDfa = bigAtn.decisionToDFA[0];
		DFAState root = addDummyState(bigDfa, 1000);
		// Chain 20 non-terminal states (tests nonTerms doubling > 16!)
		DFAState prev = root;
		for (int i = 1; i < 20; i++) {
			DFAState nxt = addDummyState(bigDfa, 1000 + i);
			prev.setTarget(1, nxt);
			prev = nxt;
		}
		// Add diverse accept targets from root (> 16 edges -> tests EdgeCollector growth!)
		DFAState accError = ATNSimulator.ERROR;
		DFAState accPred = addDummyState(bigDfa, 2001);
		accPred.setAcceptState(new AcceptStateInfo(1));
		accPred.predicates = new DFAState.PredPrediction[0];
		DFAState accMutable = new DFAState(bigDfa.getEmptyEdgeMap(), bigDfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		accMutable.setAcceptState(new AcceptStateInfo(1));
		DFAState accHugeUnconf = addDummyState(bigDfa, 2002);
		accHugeUnconf.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 5));
		DFAState accNoConflictInfo = addDummyState(bigDfa, 2003);
		accNoConflictInfo.setAcceptState(new AcceptStateInfo(0)); // unconf==0, conflictInfo==null -> EDGE_BAIL
		// Local exact conflict accept state
		ATNConfigSet exCfgs = new ATNConfigSet();
		BasicState bs1 = new BasicState(); bs1.stateNumber = 3001;
		exCfgs.add(ATNConfig.create(bs1, 1, PredictionContext.EMPTY_LOCAL));
		exCfgs.add(ATNConfig.create(bs1, 2, PredictionContext.EMPTY_LOCAL));
		BitSet bsConf = new BitSet(); bsConf.set(1); bsConf.set(2);
		exCfgs.setConflictInfo(new ConflictInfo(bsConf, true));
		DFAState accLocalExact = new DFAState(bigDfa.getEmptyEdgeMap(), bigDfa.getEmptyContextEdgeMap(), exCfgs.clone(true));
		accLocalExact.setAcceptState(new AcceptStateInfo(1));
		// SLL outer conflict with alt <= MAX_SLL_CONFLICT_ALT and alt > MAX_SLL_CONFLICT_ALT
		ATNConfigSet sllCfgs = new ATNConfigSet();
		ATNConfig oc = ATNConfig.create(bs1, 1, PredictionContext.EMPTY_FULL);
		oc.setOuterContextDepth(1);
		sllCfgs.add(oc);
		sllCfgs.setConflictInfo(new ConflictInfo(bsConf, false));
		DFAState accSllOk = new DFAState(bigDfa.getEmptyEdgeMap(), bigDfa.getEmptyContextEdgeMap(), sllCfgs.clone(true));
		accSllOk.setAcceptState(new AcceptStateInfo(2));
		DFAState accSllHuge = new DFAState(bigDfa.getEmptyEdgeMap(), bigDfa.getEmptyContextEdgeMap(), sllCfgs.clone(true));
		accSllHuge.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_SLL_CONFLICT_ALT + 5));

		root.setTarget(2, accError);
		root.setTarget(3, accPred);
		root.setTarget(4, accMutable);
		root.setTarget(5, accHugeUnconf);
		root.setTarget(6, accNoConflictInfo);
		root.setTarget(7, accLocalExact);
		root.setTarget(8, accSllOk);
		root.setTarget(9, accSllHuge);
		for (int t = 10; t <= 25; t++) {
			DFAState a = addDummyState(bigDfa, 2100 + t);
			a.setAcceptState(new AcceptStateInfo(1 + (t % 3)));
			root.setTarget(t, a);
		}
		FlatParserDfaTable built = FlatParserDfaBuilder.buildAndPublishForTest(bigAtn, bigDfa, root, 16);
		assertNotNull(built);
		assertTrue(built.hasSllConflicts);

		// > 256 distinct classes -> refineClasses returns -1 -> build returns null!
		for (int t = 1; t <= 265; t++) {
			DFAState a = addDummyState(bigDfa, 4000 + t);
			a.setAcceptState(new AcceptStateInfo(t));
			root.setTarget(t, a);
		}
		assertNull(FlatParserDfaBuilder.build(bigAtn, bigDfa, root, 1));

		// bfsTruncated (> 512 non-terminal states) still compiles cleanly!
		ATN truncAtn = buildParserAtn(1, 8);
		DFA truncDfa = truncAtn.decisionToDFA[0];
		DFAState tRoot = addDummyState(truncDfa, 5000);
		DFAState tCur = tRoot;
		for (int i = 1; i <= 520; i++) {
			DFAState nxt = addDummyState(truncDfa, 5000 + i);
			tCur.setTarget(1, nxt);
			tCur = nxt;
		}
		FlatParserDfaTable truncTbl = FlatParserDfaBuilder.build(truncAtn, truncDfa, tRoot, 16);
		assertNotNull(truncTbl);
		assertEquals(FlatParserDfaBuilder.MAX_FLAT_STATES, truncTbl.numNonTerminal);
	}
}
