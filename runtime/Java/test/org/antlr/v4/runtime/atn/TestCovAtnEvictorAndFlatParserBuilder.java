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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

	@Test(timeout = 15000)
	public void testEvictorByteOnlyMixedProtectedAndFlatBuilderEpochRace() throws Exception {
		// 1. DfaEvictor: byte-only budget (maxDfaStates == 0, maxDfaBytes > 0), heap.size == 0 byteOver-only & stateOver-only,
		//    protected lexer DFA inside parser ATN, trackBytes == false victim eviction, and trimContextCache byte-only formula!
		ATN pAtn = buildParserAtn(2, 8);
		// Populate contextCache past byte-only threshold (max(1024, maxDfaBytes/64))
		ConcurrentContextInterner cc = pAtn.getContextCache();
		for (int i = 1; i <= 1100; i++) {
			cc.intern(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i));
		}
		DfaEvictor byteOnlyEv = new DfaEvictor(0, 64L, new DfaEvictionPolicy(false, 20, 0.5f), 2, 0);
		for (int i = 0; i < 4; i++) {
			addDummyState(pAtn.decisionToDFA[0], 7000 + i);
		}
		// heap.size == 0 with byteOver == true, stateOver == false -> trims contextCache & backs off byte threshold!
		assertFalse(byteOnlyEv.tryEvict(pAtn, null));
		assertEquals(0, cc.size());

		// stateOver == true, byteOver == false with heap.size == 0 (trackBytes == false)
		DfaEvictor stateOnlyBackoff = new DfaEvictor(2, 0L, new DfaEvictionPolicy(false, 20, 0.5f), 2, 0);
		assertFalse(stateOnlyBackoff.tryEvict(pAtn, null));
		// Empty ATN with byte-only evictor (maxDfaStates == 0 -> L366 false branch)
		assertFalse(byteOnlyEv.tryEvict(new ATN(ATNType.PARSER, 4), null));

		// Parser ATN carrying a lexer-owned DFA slot with protectLexer == true hits L463!
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(8);
		lb.mode("M0");
		ATN lexAtn = lb.build();
		DFA lexOwnedDfa = lexAtn.modeToDFA[0];
		for (int i = 0; i < 4; i++) {
			addDummyState(lexOwnedDfa, 7100 + i);
		}
		ATN mixedAtn = buildParserAtn(1, 8);
		mixedAtn.decisionToDFA[0] = lexOwnedDfa;
		DfaEvictor protMixed = new DfaEvictor(1, 0L, new DfaEvictionPolicy(true, 0, 0.5f), 1, 0);
		assertFalse(protMixed.tryEvict(mixedAtn, null));

		// Unprotected lexer ATN with mode index >= initial mGrowth/mTouch arrays hits L491 & L575!
		ATNTestHelpers.AtnBuilder lb3 = ATNTestHelpers.AtnBuilder.lexer(8);
		lb3.mode("M0"); lb3.mode("M1"); lb3.mode("M2");
		ATN lex3 = lb3.build();
		for (int i = 0; i < 4; i++) {
			addDummyState(lex3.modeToDFA[2], 7200 + i);
		}
		DfaEvictor smallModeArrEv = new DfaEvictor(1, 0L, new DfaEvictionPolicy(false, 0, 0.5f), 0, 1);
		assertTrue(smallModeArrEv.tryEvict(lex3, null));

		// Byte-only recordStateAdded threshold crossing (sumCheckMask == 0 vs non-zero)
		DfaEvictor byteTickEv = new DfaEvictor(0, 64L, new DfaEvictionPolicy(false, 0, 0.5f), 2, 0);
		byteTickEv.recordStateAdded(pAtn, 0, null);
		byteTickEv.recordStateAdded(pAtn, 0, null);

		// 2. FlatParserDfaBuilder: encodeTarget with configs == null, pred <= 0 / > MAX_DIRECT_ALT,
		//    and buildWithGuards with nonGreedy / sll / stale summary / ruleIndex < 0!
		ATN ngAtn = buildParserAtn(1, 16);
		DFA ngDfa = ngAtn.decisionToDFA[0];
		((DecisionState) ngDfa.atnStartState).nonGreedy = true;
		DFAState r0 = addDummyState(ngDfa, 8000);
		DFAState r1 = addDummyState(ngDfa, 8001);
		r0.setTarget(1, r1);
		DFAState nullCfgAcc = new DFAState(ngDfa.getEmptyEdgeMap(), ngDfa.getEmptyContextEdgeMap(), null);
		nullCfgAcc.setAcceptState(new AcceptStateInfo(1));
		r1.setTarget(2, nullCfgAcc);
		// Accept state with conflictInfo != null and prediction == 0 (<= 0) and prediction > MAX_DIRECT_ALT!
		ATNConfigSet confSet = new ATNConfigSet();
		BasicState bs = new BasicState(); bs.stateNumber = 8050;
		confSet.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		BitSet cbs = new BitSet(); cbs.set(1); cbs.set(2);
		confSet.setConflictInfo(new ConflictInfo(cbs, false));
		DFAState predZeroAcc = new DFAState(ngDfa.getEmptyEdgeMap(), ngDfa.getEmptyContextEdgeMap(), confSet.clone(true));
		predZeroAcc.setAcceptState(new AcceptStateInfo(0));
		DFAState predHugeAcc = new DFAState(ngDfa.getEmptyEdgeMap(), ngDfa.getEmptyContextEdgeMap(), confSet.clone(true));
		predHugeAcc.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 5));
		r1.setTarget(3, predZeroAcc);
		r1.setTarget(4, predHugeAcc);
		assertNotNull(FlatParserDfaBuilder.build(ngAtn, ngDfa, r0, 1));
		((DecisionState) ngDfa.atnStartState).nonGreedy = false;
		((DecisionState) ngDfa.atnStartState).sll = true;
		assertNotNull(FlatParserDfaBuilder.build(ngAtn, ngDfa, r0, 1));
		((DecisionState) ngDfa.atnStartState).sll = false;
		ngAtn.buildAndPublishStaticSummary();
		ngAtn.bumpStructuralEpoch(); // stale summary!
		assertNotNull(FlatParserDfaBuilder.build(ngAtn, ngDfa, r0, 1));

		// 3. Concurrent FlatParserDfaBuilder.onWarmMultiHit + dfa.clear() / bumpStructuralEpoch() race (hits L223-224!)
		//    and concurrent DfaEvictor.configureMaxDfaStates + bumpStructuralEpoch() race (hits L154/L174)!
		final ATN raceAtn = buildParserAtn(1, 16);
		final DFA raceDfa = raceAtn.decisionToDFA[0];
		final DFAState[] chain = new DFAState[18];
		for (int i = 0; i < chain.length; i++) {
			chain[i] = addDummyState(raceDfa, 9000 + i);
		}
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].setTarget(1, chain[i + 1]);
		}
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final CyclicBarrier bar = new CyclicBarrier(2);
		Thread clearer = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 64; i++) {
						bar.await(15, TimeUnit.SECONDS);
						raceDfa.clear();
						raceAtn.bumpStructuralEpoch();
						bar.await(15, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) { err.set(t); }
			}
		});
		clearer.start();
		boolean cHung = false;
		try {
			for (int i = 0; i < 64; i++) {
				raceDfa.s0.set(chain[0]);
				AtnOptRegistry reg = raceAtn.getOptRegistry();
				reg.flatAtnQuiescent = true;
				FlatParserDfaTable.DecisionSlot sl = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
				sl.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
				bar.await(15, TimeUnit.SECONDS);
				FlatParserDfaBuilder.onWarmMultiHit(raceAtn, raceDfa);
				DfaEvictor.configureMaxDfaStates(raceAtn, 32, DfaEvictionPolicy.DEFAULT);
				bar.await(15, TimeUnit.SECONDS);
			}
			clearer.join(15_000L);
		}
		finally {
			cHung = clearer.isAlive();
			if (cHung) clearer.interrupt();
		}
		assertFalse("flat builder race clearer hung", cHung);
		if (err.get() != null) throw new AssertionError(err.get());
	}

	@Test
	public void flatParserBuilderDirectGuardsTruncationMaxClassesAndEncodeNull() throws Exception {
		ATN atn = buildParserAtn(1, 300);
		DFA dfa = atn.decisionToDFA[0];
		AtnOptRegistry reg = atn.getOptRegistry();
		FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);

		// 1. wakeDeferred false branches (L120): buildState != STATE_DEFERRED and curTick == observedEdgeTick
		Class<?>[] wdSig = new Class<?>[] { FlatParserDfaTable.DecisionSlot.class };
		slot.buildState = 0; // STATE_WARMING != STATE_DEFERRED
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "wakeDeferred", wdSig, slot);
		slot.buildState = 2; // STATE_DEFERRED
		slot.edgeTick = 5;
		slot.observedEdgeTick = 5; // curTick == observedEdgeTick
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "wakeDeferred", wdSig, slot);
		assertEquals(2, slot.buildState);

		// 2. tryBuildAndPublish guard branches (L199-200, L210, L216, L218, L227)
		Class<?>[] tbpSig = new Class<?>[] {
			AtnOptRegistry.class, FlatParserDfaTable.DecisionSlot.class, DFA.class, int.class, int.class
		};
		slot.buildState = 2; // != STATE_WARMING (L199)
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, reg, slot, dfa, 0, 5);
		slot.buildState = 0; // STATE_WARMING, wrong expectedTick (L200)
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, reg, slot, dfa, 0, 999);
		// s0 == null (L210) -> built == null -> STATE_DEFERRED
		dfa.s0.set(null);
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, reg, slot, dfa, 0, 5);
		assertEquals(2, slot.buildState);
		// s0 is accept state (L210) -> built == null -> STATE_DEFERRED
		reg.publishFlatTable(0, null);
		slot.buildState = 0;
		DFAState accS0 = addDummyState(dfa, 9500);
		accS0.setAcceptState(new AcceptStateInfo(1));
		dfa.s0.set(accS0);
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, reg, slot, dfa, 0, 5);
		assertEquals(2, slot.buildState);
		// Precedence DFA (L210)
		ATN pAtn = new ATN(ATNType.PARSER, 8);
		StarLoopEntryState loop = new StarLoopEntryState();
		loop.precedenceRuleDecision = true;
		pAtn.addState(loop);
		pAtn.defineDecisionState(loop);
		pAtn.clearDFA();
		DFA precDfa = pAtn.decisionToDFA[0];
		AtnOptRegistry pReg = pAtn.getOptRegistry();
		FlatParserDfaTable.DecisionSlot pSlot = pReg.getOrCreateFlatParserState().getOrCreateSlot(0);
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, pReg, pSlot, precDfa, 0, 0);
		// !reg.isCurrent() (L200)
		reg.publishFlatTable(0, null);
		slot.buildState = 0;
		atn.bumpStructuralEpoch();
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tbpSig, reg, slot, dfa, 0, 5);

		// 3. encodeTarget(null, ...) -> EDGE_MISS (L465)
		short miss = (Short) ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "encodeTarget",
			new Class<?>[] { DFAState.class, java.util.IdentityHashMap.class, java.util.IdentityHashMap.class },
			null, new java.util.IdentityHashMap<DFAState, Integer>(), null);
		assertEquals(FlatParserDfaTable.EDGE_MISS, miss);

		// 4. buildWithGuards: BFS truncation (> 512 non-terminal states -> L322), ds.ruleIndex < 0 / >= ruleCount (L325),
		//    sllAlt > MAX_GUARD_SLL_ALT (L338), and 256 equivalence classes hitting classSize.length == MAX_CLASSES (L395)!
		ATN bigAtn = buildParserAtn(1, 260);
		bigAtn.buildAndPublishStaticSummary();
		DFA bigDfa = bigAtn.decisionToDFA[0];
		DFAState[] bigChain = new DFAState[520];
		for (int i = 0; i < bigChain.length; i++) {
			bigChain[i] = addDummyState(bigDfa, 10000 + i);
		}
		for (int i = 0; i < bigChain.length - 1; i++) {
			bigChain[i].setTarget(1, bigChain[i + 1]);
		}
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(bigAtn, bigDfa, bigChain[0], 1)); // bfsTruncated == true (L322)

		// Untruncated with 256 distinct classes (hits classSize.length == MAX_CLASSES at L395)
		DFAState clsRoot = addDummyState(bigDfa, 11000);
		DFAState clsMid = addDummyState(bigDfa, 11001);
		clsRoot.setTarget(1, clsMid);
		for (int tok = 2; tok <= 255; tok++) {
			DFAState acc = addDummyState(bigDfa, 11100 + tok);
			acc.setAcceptState(new AcceptStateInfo((tok % 200) + 1));
			clsMid.setTarget(tok, acc);
		}
		// SLL-conflict accept with alt = 130 > MAX_GUARD_SLL_ALT (127) at depth 2 -> L338!
		ATNConfigSet hiConf = new ATNConfigSet();
		BasicState hbs = new BasicState(); hbs.stateNumber = 11900;
		hiConf.add(ATNConfig.create(hbs, 130, PredictionContext.EMPTY_LOCAL));
		BitSet hcb = new BitSet(); hcb.set(130); hcb.set(131);
		hiConf.setConflictInfo(new ConflictInfo(hcb, false));
		DFAState hiConflictAcc = new DFAState(bigDfa.getEmptyEdgeMap(), bigDfa.getEmptyContextEdgeMap(), hiConf.clone(true));
		hiConflictAcc.setAcceptState(new AcceptStateInfo(130));
		clsMid.setTarget(256, hiConflictAcc);
		FlatParserDfaBuilder.buildWithGuards(bigAtn, bigDfa, clsRoot, 1);

		// ds.ruleIndex < 0 and >= ruleCount (L325)
		DecisionState ds = (DecisionState) bigDfa.atnStartState;
		int origRule = ds.ruleIndex;
		ds.ruleIndex = -1;
		FlatParserDfaBuilder.buildWithGuards(bigAtn, bigDfa, clsRoot, 1);
		ds.ruleIndex = 99;
		FlatParserDfaBuilder.buildWithGuards(bigAtn, bigDfa, clsRoot, 1);
		ds.ruleIndex = origRule;
	}

	@Test(timeout = 30000)
	public void flatParserBuilderContendedEpochRollbackAndEdgeMissBranches() throws Exception {
		// 1. Deterministic closure of FlatParserDfaBuilder L223 (both halves) & L224 (compareAndClearFlatTable)
		//    by holding synchronized(reg) while worker blocks inside reg.publishFlatTableWithGuards(...)!
		final Class<?>[] tbpSig = new Class<?>[] {
			AtnOptRegistry.class, FlatParserDfaTable.DecisionSlot.class, DFA.class, int.class, int.class
		};
		for (final boolean bumpClearEpoch : new boolean[] { false, true }) {
			final ATN atn = buildParserAtn(1, 8);
			final DFA dfa = atn.decisionToDFA[0];
			final AtnOptRegistry reg = atn.getOptRegistry();
			final FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
			// Chain of 18 non-terminal states (>= MIN_FLAT_STATES = 16) so buildWithGuards returns non-null
			// and worker blocks inside synchronized reg.publishFlatTableWithGuards(...) before L223-224!
			DFAState[] chain = new DFAState[FlatParserDfaBuilder.MIN_FLAT_STATES + 2];
			for (int i = 0; i < chain.length; i++) {
				chain[i] = addDummyState(dfa, 20001 + i);
			}
			DFAState acc = addDummyState(dfa, 20100);
			acc.setAcceptState(new AcceptStateInfo(1));
			for (int i = 0; i < chain.length - 1; i++) {
				chain[i].setTarget(1, chain[i + 1]);
			}
			chain[chain.length - 1].setTarget(2, acc);
			dfa.s0.set(chain[0]);
			slot.buildState = 0; // STATE_WARMING
			final int expectedTick = slot.edgeTick;
			final int origEpoch = dfa.getClearEpoch();
			final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
			Thread worker = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish",
							tbpSig, reg, slot, dfa, 0, expectedTick);
					}
					catch (Throwable t) {
						err.compareAndSet(null, t);
					}
				}
			});
			boolean blockedOnReg = false;
			synchronized (reg) {
				worker.start();
				long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (worker.getState() != Thread.State.BLOCKED && worker.isAlive() && System.nanoTime() - dl < 0L) {
					Thread.yield();
				}
				blockedOnReg = worker.getState() == Thread.State.BLOCKED;
				if (bumpClearEpoch) {
					ReflectTestSupport.setField(dfa, "clearEpoch", Integer.valueOf(origEpoch + 1));
				}
				else {
					atn.bumpStructuralEpoch();
				}
			}
			boolean hung = false;
			try {
				worker.join(15_000L);
			}
			finally {
				hung = worker.isAlive();
				if (hung) {
					worker.interrupt();
					try {
						worker.join(5_000L);
					}
					catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
					}
				}
			}
			assertTrue("Worker must block on reg monitor before rollback trigger", blockedOnReg);
			assertFalse("Worker thread hung", hung);
			if (err.get() != null) {
				throw new AssertionError(err.get());
			}
			assertNull("Stale flat table must be rolled back via compareAndClearFlatTable (L224)",
				reg.getFlatParserDfa(0));
		}

		// 2. FlatParserDfaBuilder L388, L393, L421: state whose ONLY outgoing edge targets a predicated accept state (enc == EDGE_MISS -> m == 0)!
		ATN missAtn = buildParserAtn(1, 8);
		DFA missDfa = missAtn.decisionToDFA[0];
		DFAState ms0 = addDummyState(missDfa, 21001);
		DFAState ms1 = addDummyState(missDfa, 21002);
		DFAState predAcc = addDummyState(missDfa, 21003);
		predAcc.setAcceptState(new AcceptStateInfo(1));
		predAcc.predicates = new DFAState.PredPrediction[0]; // encodeTarget -> EDGE_MISS!
		ms0.setTarget(1, ms1);
		ms1.setTarget(2, predAcc); // sole edge on ms1 is EDGE_MISS -> hits L388 continue, L393 m==0, L421 enc==EDGE_MISS!
		FlatParserDfaTable missTbl = FlatParserDfaBuilder.build(missAtn, missDfa, ms0, 1);
		assertNotNull(missTbl);

		// 3. FlatParserDfaBuilder L428-429 (cft == null vs cft != null when guardCount > 0)
		//    AND AtnOptRegistry L545 (compareAndClearFlatTable with matching & non-matching guardSet ownerToken)!
		ATNTestHelpers.AtnBuilder gb = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState r0 = gb.rule(0), r1 = gb.rule(1), r2 = gb.rule(2), r3 = gb.rule(3);
		BasicBlockStartState d0 = gb.block(0);
		BasicState a1 = gb.basic(0), a2 = gb.basic(0), a1mid = gb.basic(0);
		ATNTestHelpers.eps(r0, d0);
		ATNTestHelpers.eps(d0, a1); ATNTestHelpers.eps(d0, a2);
		ATNTestHelpers.atom(a1, a1mid, 1); ATNTestHelpers.atom(a1mid, d0.endState, 2);
		ATNTestHelpers.atom(a2, d0.endState, 1);
		ATNTestHelpers.eps(d0.endState, r0.stopState);
		// r1 passes through r0 to stop; r2 calls r1 followed by 3 (safe); r3 calls r0 followed by 2 (danger)
		BasicState c1 = gb.basic(1), f1 = gb.basic(1);
		ATNTestHelpers.eps(r1, c1); c1.addTransition(new RuleTransition(r0, 0, 0, f1));
		ATNTestHelpers.eps(r0.stopState, f1); ATNTestHelpers.eps(f1, r1.stopState);
		BasicState c2 = gb.basic(2), f2 = gb.basic(2);
		ATNTestHelpers.eps(r2, c2); c2.addTransition(new RuleTransition(r1, 1, 0, f2));
		ATNTestHelpers.eps(r1.stopState, f2); ATNTestHelpers.atom(f2, r2.stopState, 3);
		BasicState c3 = gb.basic(3), f3 = gb.basic(3);
		ATNTestHelpers.eps(r3, c3); c3.addTransition(new RuleTransition(r0, 0, 0, f3));
		ATNTestHelpers.eps(r0.stopState, f3); ATNTestHelpers.atom(f3, r3.stopState, 2);
		ATN gAtn = gb.build();
		ATNDeserializationOptimizer.freezeAndFinalize(gAtn);
		gAtn.clearDFA();
		DFA gDfa = gAtn.decisionToDFA[0];
		// Warm real depth-2 DFA via ParserATNSimulator on [1, 2] in danger caller r3 -> builds real s0 --1--> s1 --2--> conflictAcc!
		ParserATNSimulator gSim = new ParserATNSimulator(gAtn);
		gSim.setPredictionMode(PredictionMode.SLL);
		org.antlr.v4.runtime.CommonTokenStream gIn = new org.antlr.v4.runtime.CommonTokenStream(
			new org.antlr.v4.runtime.ListTokenSource(Arrays.<org.antlr.v4.runtime.Token>asList(
				new org.antlr.v4.runtime.CommonToken(1, "a"),
				new org.antlr.v4.runtime.CommonToken(2, "b"))));
		org.antlr.v4.runtime.ParserRuleContext gOuter = new org.antlr.v4.runtime.ParserRuleContext(
			org.antlr.v4.runtime.ParserRuleContext.emptyContext(), c3.stateNumber);
		assertEquals(1, gSim.adaptivePredict(gIn, 0, gOuter));
		DFAState gs0 = gDfa.s0.get();
		assertNotNull(gs0);
		// Build BEFORE contextFollowTable is created (L429 cft == null!)
		assertNull(gAtn.staticSummary.contextFollowTable);
		FlatParserDfaBuilder.BuildOutput outNoCft = FlatParserDfaBuilder.buildWithGuards(gAtn, gDfa, gs0, 1);
		assertNotNull(outNoCft);
		assertNotNull(outNoCft.guards);
		// Now create contextFollowTable and build again (L429 cft != null!)
		gAtn.staticSummary.getOrCreateContextFollowTable(gAtn);
		assertNotNull(gAtn.staticSummary.contextFollowTable);
		FlatParserDfaBuilder.BuildOutput outWithCft = FlatParserDfaBuilder.buildWithGuards(gAtn, gDfa, gs0, 1);
		assertNotNull(outWithCft);
		assertNotNull(outWithCft.guards);

		// AtnOptRegistry L545: compareAndClearFlatTable with matching guard ownerToken vs mismatched ownerToken
		AtnOptRegistry gReg = gAtn.getOptRegistry();
		gReg.publishFlatTableWithGuards(0, outWithCft.table, outWithCft.toGuardSet());
		assertNotNull(gReg.getFlatParserGuardSet(0));
		gReg.compareAndClearFlatTable(0, outWithCft.table); // matching ownerToken -> clears both table & guardSet
		assertNull(gReg.getFlatParserGuardSet(0));
		gReg.publishFlatTableWithGuards(0, outWithCft.table, outNoCft.toGuardSet()); // guard ownerToken != table!
		gReg.compareAndClearFlatTable(0, outWithCft.table); // clears table, leaves non-matching guardSet
		assertNotNull(gReg.getFlatParserGuardSet(0));
		// Also compareAndClearFlatTable when flatParserGuards == null (fresh registry) & when decision >= curG.length!
		ATN twoDecAtn = buildParserAtn(2, 8);
		AtnOptRegistry twoReg = twoDecAtn.getOptRegistry();
		twoReg.publishFlatTable(1, outWithCft.table);
		twoReg.compareAndClearFlatTable(1, outWithCft.table); // flatParserGuards == null
		assertNull(twoReg.getFlatParserDfa(1));
		ReflectTestSupport.setField(twoReg, "flatParserGuards", new MultiHopContextGuard.FlatGuardSet[1]);
		twoReg.publishFlatTable(1, outWithCft.table);
		twoReg.compareAndClearFlatTable(1, outWithCft.table); // decision (1) >= curG.length (1)
		assertNull(twoReg.getFlatParserDfa(1));
	}
}
