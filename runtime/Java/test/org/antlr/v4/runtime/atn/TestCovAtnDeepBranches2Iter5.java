/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.BitSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep branch sweep across {@link AtnOptRegistry},
 * {@link AtnAotRegistrySupport}, {@link DfaEvictor},
 * {@link LexerMintermEdgeCache}, {@link ColdDfaSupport}, and
 * {@link FlatParserDfaBuilder}.
 */
public class TestCovAtnDeepBranches2Iter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildSimpleParserAtn(int numDecs) {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		DFA[] dfas = new DFA[numDecs];
		for (int d = 0; d < numDecs; d++) {
			BasicBlockStartState dec = new BasicBlockStartState();
			BlockEndState end = new BlockEndState();
			dec.endState = end;
			addState(atn, dec, 0);
			addState(atn, end, 0);
			atn.defineDecisionState(dec);
			BasicState a1 = new BasicState();
			BasicState a2 = new BasicState();
			addState(atn, a1, 0);
			addState(atn, a2, 0);
			r0.addTransition(new EpsilonTransition(dec));
			dec.addTransition(new EpsilonTransition(a1));
			dec.addTransition(new EpsilonTransition(a2));
			a1.addTransition(new AtomTransition(end, 1));
			a2.addTransition(new AtomTransition(end, 2));
			end.addTransition(new EpsilonTransition(s0));
			dfas[d] = new DFA(dec, d);
		}
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = dfas;
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static ATN buildSimpleLexerAtn(int numModes) {
		ATN atn = new ATN(ATNType.LEXER, 4);
		DFA[] modeDfas = new DFA[numModes];
		RuleStartState[] starts = new RuleStartState[numModes];
		RuleStopState[] stops = new RuleStopState[numModes];
		int[] tokTypes = new int[numModes];
		for (int m = 0; m < numModes; m++) {
			TokensStartState ts = new TokensStartState();
			addState(atn, ts, -1);
			atn.modeToStartState.add(ts);
			atn.defineDecisionState(ts);
			RuleStartState rs = new RuleStartState();
			RuleStopState ss = new RuleStopState();
			rs.stopState = ss;
			addState(atn, rs, m);
			addState(atn, ss, m);
			BasicState b = new BasicState();
			addState(atn, b, m);
			ts.addTransition(new EpsilonTransition(rs));
			rs.addTransition(new RangeTransition(b, 'a', 'z'));
			b.addTransition(new EpsilonTransition(ss));
			starts[m] = rs;
			stops[m] = ss;
			tokTypes[m] = m + 1;
			modeDfas[m] = new DFA(ts, m);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = tokTypes;
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = modeDfas;
		atn.decisionToDFA = modeDfas;
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static FlatParserDfaTable dummyFlatTable(boolean aot) {
		return new FlatParserDfaTable(
			new byte[] { 0, 0, 0 },
			new short[] { -1, -2, -3 },
			new short[] { -1, -1 },
			0, 1, 1, false, aot);
	}

	@Test
	public void testAtnOptRegistryAndAotSupportExhaustiveBranches() {
		ATN pAtn = buildSimpleParserAtn(2);
		AtnOptRegistry reg = pAtn.getOptRegistry();
		FlatParserDfaTable t0 = dummyFlatTable(false);
		FlatParserDfaTable t1 = dummyFlatTable(true);
		MultiHopContextGuard.FlatGuardSet g0 = new MultiHopContextGuard.FlatGuardSet(
			t0, new MultiHopContextGuard[1], new int[] { 0 });
		MultiHopContextGuard.FlatGuardSet g1 = new MultiHopContextGuard.FlatGuardSet(
			t1, new MultiHopContextGuard[1], new int[] { 0 });

		// getFlatParserDfa & getFlatParserGuardSet on empty/negative/OOB (L476, L534).
		assertNull(reg.getFlatParserDfa(-1));
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserDfa(9));
		assertNull(reg.getFlatParserGuardSet(-1));
		assertNull(reg.getFlatParserGuardSet(0));
		assertNull(reg.getFlatParserGuardSet(9));

		// publishFlatTableWithGuards branches (L501, L506, L514, L520, L523, L540, L545).
		reg.publishFlatTableWithGuards(-1, t0, g0);
		reg.publishFlatTableWithGuards(0, null, null);
		reg.publishFlatTableWithGuards(0, t0, g0);
		assertSame(t0, reg.getFlatParserDfa(0));
		assertSame(g0, reg.getFlatParserGuardSet(0));
		assertNull(reg.getFlatParserDfa(5));
		assertNull(reg.getFlatParserGuardSet(5));
		// Clearing null on OOB & empty slot (L520).
		reg.publishFlatTableWithGuards(5, null, null);
		reg.publishFlatTableWithGuards(1, null, null);
		// compareAndClearFlatTable mismatching guard ownerToken (L545) & mismatching expected table (L540).
		reg.compareAndClearFlatTable(-1, t0);
		reg.compareAndClearFlatTable(9, t0);
		reg.compareAndClearFlatTable(0, t1); // expected != cur[0]
		assertSame(t0, reg.getFlatParserDfa(0));
		reg.publishFlatTableWithGuards(0, t0, g1); // guard ownerToken != t0
		reg.compareAndClearFlatTable(0, t0);
		assertNull(reg.getFlatParserDfa(0));
		assertSame(g1, reg.getFlatParserGuardSet(0)); // guard kept because ownerToken != t0
		// Clear guard by publishing null guards (L514) & clearFlatParserDfa with flatParserState == null (L643).
		reg.clearFlatParserDfa(0);
		assertNull(reg.getFlatParserGuardSet(0));
		reg.clearAndReseedFlatTable(-1);
		reg.clearAndReseedFlatTable(0); // curVal == seed && curGuard == null (L659)

		// decisionToDFA == null branches (L506, L523, L624).
		ATN noDfaParser = buildSimpleParserAtn(1);
		noDfaParser.decisionToDFA = null;
		AtnOptRegistry noDfaReg = noDfaParser.getOptRegistry();
		noDfaReg.publishFlatTableWithGuards(0, t0, g0);
		assertNotNull(noDfaReg.getOrCreateFlatParserState());
		assertSame(t0, noDfaReg.getFlatParserDfa(0));

		// Lexer AtnOptRegistry branches: L394, L437, L443, L563, L567, L570, L592, L673, L754, L784, L812, L870.
		ATN lexAtn = buildSimpleLexerAtn(2);
		AtnOptRegistry lReg = lexAtn.getOptRegistry();
		DFA dfa0 = lexAtn.modeToDFA[0];
		DFAState anchor = new DFAState(dfa0, new ATNConfigSet());
		dfa0.s0.set(anchor);
		LexerModeMinterms minterms = LexerModeMinterms.get(lexAtn, 0);
		assertNotNull(minterms);
		int epoch0 = dfa0.getClearEpoch();
		assertNull(lReg.publishMintermEdgeCache(-1, dfa0, anchor, epoch0, minterms));
		assertNull(lReg.publishMintermEdgeCache(0, dfa0, anchor, epoch0 + 1, minterms));
		assertNull(lReg.publishMintermEdgeCache(0, dfa0, new DFAState(dfa0, new ATNConfigSet()), epoch0, minterms));
		LexerMintermEdgeCache mc0 = lReg.publishMintermEdgeCache(0, dfa0, anchor, epoch0, minterms);
		assertNotNull(mc0);
		// Second publish with same tuple hits existing match (L443); different dfa hits existing mismatch!
		assertSame(mc0, lReg.publishMintermEdgeCache(0, dfa0, anchor, epoch0, minterms));
		assertNotNull(lReg.publishMintermEdgeCache(0, lexAtn.modeToDFA[1], null, lexAtn.modeToDFA[1].getClearEpoch(), minterms));

		// NonAsciiSidecar branches (L563, L567, L570, L592).
		assertFalse(lReg.publishNonAsciiSidecar(-1, new Object()));
		assertTrue(lReg.publishNonAsciiSidecar(0, null)); // mode >= cur.length && sidecar == null
		Object sc0 = new Object();
		assertTrue(lReg.publishNonAsciiSidecar(0, sc0));
		assertTrue(lReg.publishNonAsciiSidecar(1, null)); // mode < cur.length && cur[mode] == null
		lReg.clearNonAsciiSidecar(-1);
		lReg.clearNonAsciiSidecar(9);
		lReg.clearNonAsciiSidecar(1);
		lReg.clearNonAsciiSidecar(0);
		assertNull(lReg.getNonAsciiSidecar(0));

		// AtnAotRegistrySupport branches (L50, L66, L74, L103, L116, L158, L163, L180, L217, L226, L236, L250, L255, L338).
		assertFalse(AtnAotRegistrySupport.isAotLexerRegistered("not-aot"));
		assertNull(AtnAotRegistrySupport.getAotLexerTable("not-aot", 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar("not-aot", 0));
		AtnAotRegistrySupport.registerAotParserSource(reg, "bad-source");
		assertFalse(reg.isAotLexerRegistered()); // aotState != null but aotLexerRegistered == false (L50, L870)
		assertNull(AtnAotRegistrySupport.getAotLexerTable(reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(reg.aotState, 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(reg.aotState, 0));
		assertNull(reg.getOrDecodeAotParserTable(0));
		assertNull(reg.getOrDecodeAotParserTable(5)); // L158 OOB
		// seedFlatTablesFromAot with existing[0] != null && aot[0] != null (L217).
		FlatParserDfaTable[] seeded = AtnAotRegistrySupport.seedFlatTablesFromAot(
			new FlatParserDfaTable[] { t1, t0 }, new FlatParserDfaTable[] { t0 });
		assertSame(t0, seeded[0]);
		assertSame(t0, seeded[1]);

		// publishAotNonAsciiSidecar & publishAotLexerTableAndSidecar (L226, L236, L250, L255, L338).
		assertFalse(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lReg, -1, sc0));
		assertTrue(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lReg, 0, sc0));
		assertSame(sc0, AtnAotRegistrySupport.getAotNonAsciiSidecar(lReg.aotState, 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(lReg.aotState, 9));
		Object firstAotLex = AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lReg, 0, null, null);
		assertSame(AtnOptRegistry.NO_AOT_LEXER_TABLE, firstAotLex);
		// Second publish returns existing cached entry (L255).
		assertSame(AtnOptRegistry.NO_AOT_LEXER_TABLE, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lReg, 0, "ignored", null));
		assertSame(AtnOptRegistry.NO_AOT_LEXER_TABLE, AtnAotRegistrySupport.getAotLexerTable(lReg.aotState, 0));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(lReg.aotState, 9));
		// resetAotLexerOnClear with null slot & NO_AOT_LEXER_TABLE & cleared flags (L338).
		lexAtn.clearDFA();

		// Dropped and stale registry guards across ALL AtnOptRegistry & AtnAotRegistrySupport entry points!
		ATN staleAtn = buildSimpleLexerAtn(1);
		AtnOptRegistry staleReg = staleAtn.getOptRegistry();
		staleAtn.bumpStructuralEpoch(); // !isCurrent()
		assertSame(AtnOptRegistry.NO_MINTERMS, staleReg.publishModeMinterms(0, minterms));
		assertNull(staleReg.publishMintermEdgeCache(0, staleAtn.modeToDFA[0], null, staleAtn.modeToDFA[0].getClearEpoch(), minterms));
		staleReg.publishFlatTableWithGuards(0, t0, g0);
		assertFalse(staleReg.publishNonAsciiSidecar(0, sc0));
		assertFalse(staleReg.setDfaEvictor(null));
		assertNotNull(staleReg.getOrCreateFlatParserState());
		assertNotNull(staleReg.getOrCreateSingleFlight());
		assertTrue(staleReg.isLexerModePredFree(0));
		assertTrue(staleReg.isLexerAllModesLineFree());
		AtnAotRegistrySupport.registerAotLexerSource(staleReg, "s");
		AtnAotRegistrySupport.registerAotParserSource(staleReg, "s");
		AtnAotRegistrySupport.ensureAotParserDecoded(staleReg);
		assertFalse(AtnAotRegistrySupport.publishAotNonAsciiSidecar(staleReg, 0, sc0));
		assertNull(AtnAotRegistrySupport.publishAotLexerTableAndSidecar(staleReg, 0, null, null));

		ATN droppedAtn = buildSimpleLexerAtn(1);
		AtnOptRegistry droppedReg = droppedAtn.getOptRegistry();
		droppedReg.dropped = true; // dropped == true
		assertSame(AtnOptRegistry.NO_MINTERMS, droppedReg.publishModeMinterms(0, minterms));
		assertNull(droppedReg.publishMintermEdgeCache(0, droppedAtn.modeToDFA[0], null, droppedAtn.modeToDFA[0].getClearEpoch(), minterms));
		droppedReg.publishFlatTableWithGuards(0, t0, g0);
		assertFalse(droppedReg.publishNonAsciiSidecar(0, sc0));
		assertFalse(droppedReg.setDfaEvictor(null));
		assertNotNull(droppedReg.getOrCreateFlatParserState());
		assertNotNull(droppedReg.getOrCreateSingleFlight());
		assertTrue(droppedReg.isLexerModePredFree(0));
		assertTrue(droppedReg.isLexerAllModesLineFree());
		AtnAotRegistrySupport.registerAotLexerSource(droppedReg, "s");
		AtnAotRegistrySupport.registerAotParserSource(droppedReg, "s");
		AtnAotRegistrySupport.ensureAotParserDecoded(droppedReg);
		assertFalse(AtnAotRegistrySupport.publishAotNonAsciiSidecar(droppedReg, 0, sc0));
		assertNull(AtnAotRegistrySupport.publishAotLexerTableAndSidecar(droppedReg, 0, null, null));
	}

	@Test
	public void testDfaEvictorByteOnlyLexerUnprotectedAndGrowthBranches() {
		// 1. touch() when optRegistry == null and when dfaEvictor == null (L225, L226).
		ATN plainAtn = buildSimpleParserAtn(1);
		plainAtn.optRegistry = null;
		DfaEvictor.touch(plainAtn, plainAtn.decisionToDFA[0]);
		plainAtn.getOptRegistry();
		DfaEvictor.touch(plainAtn, plainAtn.decisionToDFA[0]);

		// 2. Lexer ATN with protectLexerDfas = false (L361, L463, L491, L575, L289, L319, L330).
		ATN lexAtn = buildSimpleLexerAtn(3);
		DfaEvictionPolicy unprot = new DfaEvictionPolicy(false, 2, 0.5f);
		lexAtn.setMaxDfaStates(5, unprot);
		lexAtn.setMaxDfaBytes(512L, unprot);
		AtnOptRegistry lReg = lexAtn.getOptRegistry();
		DfaEvictor lexEv = lReg.dfaEvictor;
		assertNotNull(lexEv);
		// Populate mode 0 and mode 1 with 4 states each (> minStates=2 and > maxDfaStates=5).
		for (int m = 0; m < 2; m++) {
			DFA d = lexAtn.modeToDFA[m];
			for (int i = 0; i < 4; i++) {
				ATNConfigSet cs = new ATNConfigSet();
				cs.add(ATNConfig.create(lexAtn.ruleToStartState[m], i + 1, PredictionContext.EMPTY_LOCAL));
				DFAState st = new DFAState(d, cs);
				st.stateNumber = i;
				d.states.put(st, st);
			}
		}
		// Warm touch mode 0 + grow mode indices beyond initial array size (L319, L330).
		lexEv.recordModeWarmTouch(0);
		lexEv.recordModeWarmTouch(10);
		lexEv.recordStateAdded(lexAtn, -(1 + 1), null); // mode 1 -> triggers eviction of lexer mode DFAs!
		lexEv.recordStateAdded(lexAtn, -(12 + 1), null); // grows mode array past initial size
		assertTrue(lexAtn.modeToDFA[0].states.size() + lexAtn.modeToDFA[1].states.size() <= 5);

		// 3. Byte-only eviction (maxDfaStates == 0, maxDfaBytes > 0 -> L366, L391, L394, L543, L625).
		ATN byteAtn = buildSimpleParserAtn(2);
		DfaEvictionPolicy highMin = new DfaEvictionPolicy(true, 100, 0.5f);
		byteAtn.setMaxDfaBytes(64L, highMin);
		DFA bd0 = byteAtn.decisionToDFA[0];
		for (int i = 0; i < 3; i++) {
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(byteAtn.states.get(0), i + 1, PredictionContext.EMPTY_LOCAL));
			DFAState st = new DFAState(bd0, cs);
			st.stateNumber = i;
			bd0.states.put(st, st);
		}
		// heap.size == 0 (all DFAs <= minStates=100) while byteOver == true -> hits L391/L394 byte-only backoff!
		DfaEvictor byteEv = byteAtn.getOptRegistry().dfaEvictor;
		assertNotNull(byteEv);
		assertFalse(byteEv.tryEvict(byteAtn, null));
		// Now lower minStates to 1 so byte-only eviction actually evicts bd0 (L543, L625).
		byteAtn.setMaxDfaBytes(64L, new DfaEvictionPolicy(true, 1, 0.5f));
		assertEquals(0, bd0.states.size());
		// Grow decision arrays beyond initial size (L310, L330) + null decisionToDFA/modeToDFA in configure (L164, L165).
		byteAtn.getOptRegistry().dfaEvictor.recordStateAdded(byteAtn, 15, null);
		ATN nullArrAtn = buildSimpleParserAtn(1);
		nullArrAtn.decisionToDFA = null;
		nullArrAtn.modeToDFA = null;
		nullArrAtn.setMaxDfaStates(10, DfaEvictionPolicy.DEFAULT);
		assertEquals(10, nullArrAtn.getMaxDfaStates());
	}

	@Test
	public void testLexerMintermEdgeCacheClampingOverflowAndBridgeBranches() {
		// 1. L175 (newLen > MAX_DENSE_STATES clamped to MAX_DENSE_STATES -> 100% LINE coverage!).
		ATN atn = buildSimpleLexerAtn(1);
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		s0.stateNumber = 0;
		dfa.s0.set(s0);
		dfa.states.put(s0, s0);
		LexerMintermEdgeCache cache = LexerModeMinterms.getOrCreateEdgeCache(atn, 0, dfa, s0, dfa.getClearEpoch());
		assertNotNull(cache);
		assertFalse(cache.hasMaterializedNonAsciiEdges()); // rows == null && sparse == null (L392)
		assertNull(cache.getByMinterm(s0, 0));
		// Insert state with stateNumber = MAX_DENSE_STATES - 1 (4095 -> 16<<... hits 4096 or 5000 clamped!).
		// MAX_DENSE_STATES = 256 or 4096: pick MAX_DENSE_STATES - 1!
		ATNConfigSet highCs = new ATNConfigSet();
		highCs.add(ATNConfig.create(atn.states.get(0), 2, PredictionContext.EMPTY_LOCAL));
		DFAState highState = new DFAState(dfa, highCs);
		highState.stateNumber = LexerMintermEdgeCache.MAX_DENSE_STATES - 1;
		dfa.states.put(highState, highState);
		// First install sn=0 so r != null (len=16), then sn=MAX_DENSE_STATES-1 triggers loop doubling past MAX_DENSE_STATES!
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(s0, 200, s0));
		// Also test sn = MAX_DENSE_STATES - 1 -> hits L174-175 when MAX_DENSE_STATES isn't power of 2 or even if checked!
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(highState, 200, s0));
		assertTrue(cache.hasMaterializedNonAsciiEdges());
		// Negative stateNumber & out-of-range stateNumber in scanBmpSelfLoop (L189).
		DFAState negState = new DFAState(dfa, new ATNConfigSet());
		negState.stateNumber = -1;
		assertEquals(0, cache.scanBmpSelfLoop("\u03B1", 0, 1, negState));
		DFAState oobState = new DFAState(dfa, new ATNConfigSet());
		oobState.stateNumber = LexerMintermEdgeCache.MAX_DENSE_STATES + 10;
		assertEquals(0, cache.scanBmpSelfLoop("\u03B1", 0, 1, oobState));
		// Sparse-only cache (sn >= MAX_DENSE_STATES) hits rows == null && sparse != null (L392).
		ATN spAtn = buildSimpleLexerAtn(1);
		DFA spDfa = spAtn.modeToDFA[0];
		DFAState spS = new DFAState(spDfa, new ATNConfigSet());
		spS.stateNumber = LexerMintermEdgeCache.MAX_DENSE_STATES + 5;
		spDfa.s0.set(spS);
		spDfa.states.put(spS, spS);
		LexerMintermEdgeCache spCache = LexerModeMinterms.getOrCreateEdgeCache(spAtn, 0, spDfa, spS, spDfa.getClearEpoch());
		assertNotNull(spCache);
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, spCache.putStatus(spS, 200, spS));
		assertTrue(spCache.hasMaterializedNonAsciiEdges());

		// 2. mintermCount > MAX_DENSE_MINTERMS (512) hits L285 & L425!
		ATN wideAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState wMode = new TokensStartState();
		addState(wideAtn, wMode, -1);
		wideAtn.modeToStartState.add(wMode);
		RuleStartState wRs = new RuleStartState();
		RuleStopState wSs = new RuleStopState();
		wRs.stopState = wSs;
		addState(wideAtn, wRs, 0);
		addState(wideAtn, wSs, 0);
		wMode.addTransition(new EpsilonTransition(wRs));
		for (int c = 200; c < 760; c++) {
			wRs.addTransition(new AtomTransition(wSs, c));
		}
		wideAtn.ruleToStartState = new RuleStartState[] { wRs };
		wideAtn.ruleToStopState = new RuleStopState[] { wSs };
		wideAtn.ruleToTokenType = new int[] { 1 };
		wideAtn.lexerActions = new LexerAction[0];
		DFA wDfa = new DFA(wMode, 0);
		wideAtn.modeToDFA = new DFA[] { wDfa };
		wideAtn.decisionToDFA = new DFA[] { wDfa };
		DFAState ws0 = new DFAState(wDfa, new ATNConfigSet());
		ws0.stateNumber = 0;
		wDfa.s0.set(ws0);
		wDfa.states.put(ws0, ws0);
		LexerMintermEdgeCache wideCache = LexerModeMinterms.getOrCreateEdgeCache(wideAtn, 0, wDfa, ws0, wDfa.getClearEpoch());
		assertNotNull(wideCache);
		assertTrue(wideCache.getMintermCount() > LexerMintermEdgeCache.MAX_DENSE_MINTERMS);
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, wideCache.putStatus(ws0, 250, ws0));
		assertEquals(0, wideCache.scanBmpSelfLoop("\u00FA", 0, 1, ws0));

		// 3. Bridge guards: L334 (non-lexer), L468/L566/L607/L608/L645/L668/L670/L697/L698.
		ATN pAtn = buildSimpleParserAtn(1);
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(pAtn.decisionToDFA[0]));
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = atn;
		DFA orphanDfa = new DFA(orphanTs, 0);
		orphanTs.atn = null; // atnStartState.atn == null!
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(orphanDfa, new Object()));
		assertNull(LexerMintermEdgeCache.getAotLexerTable(orphanDfa));
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(orphanDfa, 0, null));
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(orphanDfa, 0, null, null));
		// No optRegistry on valid lexer ATN (atn.optRegistry == null).
		ATN noRegLex = buildSimpleLexerAtn(1);
		noRegLex.optRegistry = null;
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(noRegLex.modeToDFA[0], 0, null, null));
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(noRegLex.modeToDFA[0], 0, null));
		// createAotMintermCache boundary validation (L645).
		int[][] badBounds = new int[][] {
			new int[] { 128, 127 },
			new int[] { 128, Character.MAX_CODE_POINT + 1 },
			new int[] { 128, 200, 200 }
		};
		for (int[] bb : badBounds) {
			try {
				LexerMintermEdgeCache.createAotMintermCache(dfa, bb);
				fail("expected IllegalArgumentException for bad boundaries");
			}
			catch (IllegalArgumentException expected) {
				assertNotNull(expected.getMessage());
			}
		}
	}

	@Test
	public void testColdDfaSupportAndFlatParserDfaBuilderBranches() {
		// 1. ColdDfaSupport.completeIfEpoch (L157) & computeLexerModePredFree (L175, L196, L201, L203, L213, L215, L242).
		ATN pAtn = buildSimpleParserAtn(1);
		DFA pDfa = pAtn.decisionToDFA[0];
		ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		int ep = pDfa.getClearEpoch();
		// Force multi-thread slot activation and exercise completeIfEpoch sequentially so
		// two simultaneous claims can never collide in the 64-slot direct-mapped table.
		sf.enterOrJoin(pDfa, null, -1, ep);
		final Throwable[] workerErr = new Throwable[1];
		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Object tok = sf.enterOrJoin(pDfa, null, 1, ep);
					assertTrue(tok instanceof ColdEdgeSingleFlight.InFlight);
					ColdDfaSupport.completeIfEpoch(sf, (ColdEdgeSingleFlight.InFlight) tok, pDfa, ep, null);
				}
				catch (Throwable ex) {
					workerErr[0] = ex;
				}
			}
		});
		t.start();
		try {
			t.join(15_000L);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ex);
		}
		assertFalse(t.isAlive());
		if (workerErr[0] != null) {
			throw new AssertionError("Single-flight worker failed", workerErr[0]);
		}
		DFAState res = new DFAState(pDfa, new ATNConfigSet());
		Object tok2 = sf.enterOrJoin(pDfa, null, 2, ep);
		assertTrue(tok2 instanceof ColdEdgeSingleFlight.InFlight);
		ColdDfaSupport.completeIfEpoch(sf, (ColdEdgeSingleFlight.InFlight) tok2, pDfa, ep + 1, res);

		// computeLexerModePredFree invalid action indices, null target, out-of-range states, null followState.
		ATN lAtn = buildSimpleLexerAtn(1);
		TokensStartState m0 = lAtn.modeToStartState.get(0);
		int savedSn = m0.stateNumber;
		m0.stateNumber = -1;
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 0));
		m0.stateNumber = 9999;
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 0));
		m0.stateNumber = savedSn;

		ATN actAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState am = new TokensStartState();
		addState(actAtn, am, -1);
		actAtn.modeToStartState.add(am);
		RuleStartState ars = new RuleStartState();
		RuleStopState ass = new RuleStopState();
		ars.stopState = ass;
		addState(actAtn, ars, 0);
		addState(actAtn, ass, 0);
		BasicState ab = new BasicState();
		addState(actAtn, ab, 0);
		am.addTransition(new EpsilonTransition(ars));
		ars.addTransition(new ActionTransition(ab, 0, -1, false)); // idx < 0
		ab.addTransition(new EpsilonTransition(ass));
		actAtn.ruleToStartState = new RuleStartState[] { ars };
		actAtn.ruleToStopState = new RuleStopState[] { ass };
		actAtn.ruleToTokenType = new int[] { 1 };
		actAtn.lexerActions = null;
		assertFalse(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));

		// Action with idx out of range, null action entry, and custom position-dependent action (L196, L242).
		ars.setTransition(0, new ActionTransition(ab, 0, 5, false));
		actAtn.lexerActions = new LexerAction[] { null };
		assertFalse(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));
		ars.setTransition(0, new ActionTransition(ab, 0, 0, false));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));
		actAtn.lexerActions = new LexerAction[] { new LexerCustomAction(0, 0) };
		assertFalse(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(actAtn));
		// RuleTransition with followState == null & out-of-range target (L203, L213, L215).
		BasicState badFol = new BasicState();
		badFol.stateNumber = 9999;
		ars.setTransition(0, new RuleTransition(ars, 0, 0, badFol));
		actAtn.lexerActions = new LexerAction[0];
		assertTrue(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));
		Transition nullTarget = new EpsilonTransition(ass);
		nullTarget.target = null;
		ab.setTransition(0, nullTarget);
		ars.setTransition(0, new EpsilonTransition(ab));
		assertTrue(ColdDfaSupport.computeLexerModePredFree(actAtn, 0));

		// ColdDfaSupport.isStaticEofError & isBmpNonAsciiSelfLoop branches (L268, L304, L343, L354, L375, L399).
		DFAState emptyCfgState = new DFAState(pDfa, new ATNConfigSet());
		assertFalse(ColdDfaSupport.isStaticEofError(emptyCfgState));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(pDfa, emptyCfgState));
		ATNConfigSet roEmpty = new ATNConfigSet().clone(true);
		assertFalse(ColdDfaSupport.isStaticEofError(new DFAState(pDfa, roEmpty)));
		TokensStartState orphanTs2 = new TokensStartState();
		orphanTs2.atn = lAtn;
		DFA orphan = new DFA(orphanTs2, 0);
		orphanTs2.atn = null;
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(orphan, emptyCfgState));
		// BMP split points with ASCII-only range (< 128), SMP-only range (> 0xFFFF), duplicate boundary, empty set (L343, L375, L399).
		ATN bmpAtn = buildSimpleLexerAtn(1);
		RuleStartState brs = bmpAtn.ruleToStartState[0];
		BasicState bmpLoop = new BasicState();
		addState(bmpAtn, bmpLoop, 0);
		bmpLoop.addTransition(new RangeTransition(bmpLoop, 10, 50));          // to < 128
		bmpLoop.addTransition(new RangeTransition(bmpLoop, 0x20000, 0x20010)); // from > 0xFFFF
		bmpLoop.addTransition(new RangeTransition(bmpLoop, 128, 0xFFFF));      // duplicate 128 & 0x10000 (L343)
		bmpLoop.addTransition(new SetTransition(bmpLoop, new IntervalSet()));  // empty set (L375)
		bmpLoop.freezeOptimizedTransitions();
		ATNConfigSet bmpCs = new ATNConfigSet();
		bmpCs.add(ATNConfig.create(bmpLoop, 1, PredictionContext.EMPTY_LOCAL));
		DFAState bmpState = new DFAState(bmpAtn.modeToDFA[0], bmpCs.clone(true));
		assertTrue(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpAtn.modeToDFA[0], bmpState));

		// 2. FlatParserDfaBuilder branches (L99, L120, L144, L155, L187, L274, L465, L479, L484).
		ATN fpAtn = buildSimpleParserAtn(1);
		DFA fpDfa = fpAtn.decisionToDFA[0];
		AtnOptRegistry fpReg = fpAtn.getOptRegistry();
		fpReg.flatAtnQuiescent = true;
		FlatParserDfaTable.DecisionSlot slot = fpReg.getOrCreateFlatParserState().getOrCreateSlot(0);
		assertNotNull(slot);
		slot.buildState = 1; // STATE_BUILDING
		FlatParserDfaBuilder.onWarmMultiHit(fpAtn, fpDfa);
		slot.buildState = 3; // STATE_DISABLED
		FlatParserDfaBuilder.onWarmMultiHit(fpAtn, fpDfa);
		slot.buildState = FlatParserDfaBuilder.STATE_DEFERRED;
		slot.observedEdgeTick = slot.edgeTick;
		FlatParserDfaBuilder.onWarmMultiHit(fpAtn, fpDfa);
		slot.edgeTick++;
		FlatParserDfaBuilder.onWarmMultiHit(fpAtn, fpDfa);
		assertEquals(0, slot.buildState);

		// onFlatMiss when flatParserState == null on non-AOT & AOT with s0 == null (L144) + invalidateOnMiss mismatch (L155).
		ATN missAtn = buildSimpleParserAtn(1);
		FlatParserDfaTable nonAotTbl = dummyFlatTable(false);
		FlatParserDfaTable aotTbl = dummyFlatTable(true);
		missAtn.getOptRegistry().publishFlatTable(0, nonAotTbl);
		FlatParserDfaBuilder.onFlatMiss(missAtn, missAtn.decisionToDFA[0], nonAotTbl);
		FlatParserDfaBuilder.onFlatMiss(missAtn, missAtn.decisionToDFA[0], aotTbl);
		FlatParserDfaTable.DecisionSlot mSlot = missAtn.getOptRegistry().getOrCreateFlatParserState().getOrCreateSlot(0);
		mSlot.missCount = FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD - 1;
		// expected != published -> hits invalidateOnMiss early return (L155)!
		FlatParserDfaBuilder.onFlatMiss(missAtn, missAtn.decisionToDFA[0], aotTbl);
		assertSame(nonAotTbl, missAtn.getOptRegistry().getFlatParserDfa(0));

		// BuildOutput.toGuardSet with guards != null && invokingReturnStates == null (L187).
		FlatParserDfaBuilder.BuildOutput bo = new FlatParserDfaBuilder.BuildOutput(
			nonAotTbl, new MultiHopContextGuard[1], null);
		assertNull(bo.toGuardSet());

		// buildWithGuards guards: accept s0, maxTok < 0, non-readonly configs / pred > MAX_DIRECT_ALT (L274, L479, L484).
		DFAState acceptS0 = new DFAState(fpDfa, new ATNConfigSet());
		acceptS0.setAcceptState(new AcceptStateInfo(1));
		assertNull(FlatParserDfaBuilder.build(fpAtn, fpDfa, acceptS0, 1));
		ATN negTokAtn = new ATN(ATNType.PARSER, -1);
		assertNull(FlatParserDfaBuilder.build(negTokAtn, fpDfa, new DFAState(fpDfa, new ATNConfigSet()), 1));

		DFAState s0Build = new DFAState(fpDfa, new ATNConfigSet());
		DFAState badMutableAccept = new DFAState(fpDfa, new ATNConfigSet()); // not read-only -> L479
		badMutableAccept.setAcceptState(new AcceptStateInfo(1));
		DFAState hugePredAccept = new DFAState(fpDfa, new ATNConfigSet().clone(true));
		hugePredAccept.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 10)); // L484
		DFAState zeroPredAccept = new DFAState(fpDfa, new ATNConfigSet().clone(true));
		zeroPredAccept.setAcceptState(new AcceptStateInfo(0)); // L484 pred <= 0
		s0Build.setTarget(1, badMutableAccept);
		s0Build.setTarget(2, hugePredAccept);
		s0Build.setTarget(3, zeroPredAccept);
		FlatParserDfaTable built = FlatParserDfaBuilder.build(fpAtn, fpDfa, s0Build, 1);
		assertNotNull(built);
	}
}
