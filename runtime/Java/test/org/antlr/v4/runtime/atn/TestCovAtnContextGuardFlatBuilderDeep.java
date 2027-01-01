/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.BitSet;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Deep behavioral line and branch coverage tests for {@link ContextFollowAnalyzer},
 * {@link MultiHopContextGuard}, {@link FlatParserDfaBuilder},
 * {@link AtnOptRegistry}, and {@link ColdDfaSupport}.
 */
public class TestCovAtnContextGuardFlatBuilderDeep {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	private static void finalizeParserAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.identifyTailCalls(atn);
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
	}

	// =========================================================================
	// ContextFollowAnalyzer & MultiHopContextGuard (deep multi-hop, collisions,
	// tail-skip cap, CallerIndex growth, bQueue growth, guard array growth)
	// =========================================================================

	@Test
	public void testContextFollowMultiHopGuardGrowthCollisionsAndTailSkipCap() {
		// Grammar where rule 2 has a 2-alt decision:
		//   alt 1: matches tokens T1..T6 locally (each -> stop2)
		//   alt 2: exits empty (eps -> stop2)
		// Rule 1 calls rule 2 in a tail position AND is called by rule 0 in TWO contexts:
		//   - safe caller (followed by T9)
		//   - dangerous caller (followed by T1..T6)
		// This makes tokens T1..T6 unresolved for 1-hop pass caller (rule 1), triggering
		// MultiHopContextGuard.buildForToken for 6 distinct tokens -> grows guardToks/guards array (4 -> 8, lines 374..377!)
		// AND populates hash table collisions in DecisionTable (line 468!)!
		ATN atn = newParserAtn(3, 12);
		RuleStartState r0 = atn.ruleToStartState[0], r1 = atn.ruleToStartState[1], r2 = atn.ruleToStartState[2];
		RuleStopState s0 = atn.ruleToStopState[0], s1 = atn.ruleToStopState[1], s2 = atn.ruleToStopState[2];

		// Rule 2 decision (decision 0): alt 1 matches {1..6}; alt 2 exits empty.
		BasicBlockStartState dec = new BasicBlockStartState();
		dec.ruleIndex = 2;
		atn.addState(dec);
		BlockEndState be = new BlockEndState();
		be.ruleIndex = 2;
		atn.addState(be);
		dec.endState = be;
		be.startState = dec;
		atn.defineDecisionState(dec);

		BasicState alt1 = new BasicState(); alt1.ruleIndex = 2; atn.addState(alt1);
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 2; atn.addState(alt2);
		eps(r2, dec);
		eps(dec, alt1);
		eps(dec, alt2);
		alt1.addTransition(new SetTransition(be, IntervalSet.of(1, 6)));
		eps(alt2, be);
		eps(be, s2);

		// Rule 1: non-tail pass-through calling r2, followed by optional T10 (so r1 can pass to r0!)
		BasicState afterR2InR1 = new BasicState(); afterR2InR1.ruleIndex = 1; atn.addState(afterR2InR1);
		BasicState r1Opt = new BasicState(); r1Opt.ruleIndex = 1; atn.addState(r1Opt);
		r1.addTransition(new RuleTransition(r2, 2, 0, afterR2InR1));
		eps(s2, afterR2InR1);
		eps(afterR2InR1, r1Opt);
		eps(afterR2InR1, s1);
		atom(r1Opt, s1, 10);

		// Rule 0: two call sites to r1: safe (followed by T9) and dangerous (followed by {1..6})
		BasicState r0SafeCall = new BasicState(); r0SafeCall.ruleIndex = 0; atn.addState(r0SafeCall);
		BasicState r0DangerCall = new BasicState(); r0DangerCall.ruleIndex = 0; atn.addState(r0DangerCall);
		BasicState afterSafe = new BasicState(); afterSafe.ruleIndex = 0; atn.addState(afterSafe);
		BasicState afterDanger = new BasicState(); afterDanger.ruleIndex = 0; atn.addState(afterDanger);
		eps(r0, r0SafeCall);
		eps(r0, r0DangerCall);
		r0SafeCall.addTransition(new RuleTransition(r1, 1, 0, afterSafe));
		r0DangerCall.addTransition(new RuleTransition(r1, 1, 0, afterDanger));
		eps(s1, afterSafe);
		eps(s1, afterDanger);
		atom(afterSafe, s0, 9);
		afterDanger.addTransition(new SetTransition(s0, IntervalSet.of(1, 6)));

		// Add a second decision with TWO local alts both matching token 1 (hits localWin = -1, lines 356..357!)
		// AND a third decision with only 1 alt (hits nAlts <= 1, line 157!)
		BasicBlockStartState decAmb = new BasicBlockStartState();
		decAmb.ruleIndex = 2;
		atn.addState(decAmb);
		BlockEndState beAmb = new BlockEndState();
		beAmb.ruleIndex = 2;
		atn.addState(beAmb);
		decAmb.endState = beAmb;
		beAmb.startState = decAmb;
		atn.defineDecisionState(decAmb);
		BasicState amb1 = new BasicState(); amb1.ruleIndex = 2; atn.addState(amb1);
		BasicState amb2 = new BasicState(); amb2.ruleIndex = 2; atn.addState(amb2);
		BasicState amb3 = new BasicState(); amb3.ruleIndex = 2; atn.addState(amb3);
		eps(r2, decAmb);
		eps(decAmb, amb1); eps(decAmb, amb2); eps(decAmb, amb3);
		atom(amb1, beAmb, 1);
		atom(amb2, beAmb, 1);
		eps(amb3, beAmb);
		eps(beAmb, s2);

		BasicBlockStartState decSingle = new BasicBlockStartState();
		decSingle.ruleIndex = 2;
		atn.addState(decSingle);
		BlockEndState beSingle = new BlockEndState();
		beSingle.ruleIndex = 2;
		atn.addState(beSingle);
		decSingle.endState = beSingle;
		beSingle.startState = decSingle;
		atn.defineDecisionState(decSingle);
		eps(decSingle, beSingle);
		atn.states.add(null); // exercises null state skip in analyzeDecision (line 175!)

		finalizeParserAtn(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		sim.setPredictionMode(PredictionMode.LL);
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		assertNotNull(cft);
		ContextFollowAnalyzer.DecisionTable dt0 = cft.computeDecision(atn, summary, 0);
		assertNotNull(dt0);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, 2)); // nAlts == 1 (line 157!)
		// Safe outer chain: r0SafeCall -> r1 -> dec(r2): all 6 tokens 1..6 must resolve via multi-hop guard to alt 1!
		ParserRuleContext safeOuter = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, r0SafeCall.stateNumber),
			r1.stateNumber);
		ParserRuleContext dangerOuter = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, r0DangerCall.stateNumber),
			r1.stateNumber);
		for (int tok = 1; tok <= 6; tok++) {
			assertEquals("safe tok=" + tok, 1, ContextFollowAnalyzer.probe(sim, 0, safeOuter, tok));
			assertEquals("danger tok=" + tok, ATN.INVALID_ALT_NUMBER,
				ContextFollowAnalyzer.probe(sim, 0, dangerOuter, tok));
		}
		// Ambiguous decision 1 (two local alts match tok 1): exercises localWin = -1 (lines 356..357) -> INVALID_ALT_NUMBER.
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 1, safeOuter, 1));

		// Test tail-call skip cap (> MAX_TAIL_SKIPS = 256) in ContextFollowTable.skipTailCallsSafe (line 112!):
		ATN tailAtn = newParserAtn(2, 5);
		RuleStartState tr0 = tailAtn.ruleToStartState[0], tr1 = tailAtn.ruleToStartState[1];
		RuleStopState ts0 = tailAtn.ruleToStopState[0], ts1 = tailAtn.ruleToStopState[1];
		BasicBlockStartState tDec = new BasicBlockStartState(); tDec.ruleIndex = 1; tailAtn.addState(tDec);
		BlockEndState tBe = new BlockEndState(); tBe.ruleIndex = 1; tailAtn.addState(tBe);
		tDec.endState = tBe; tBe.startState = tDec; tailAtn.defineDecisionState(tDec);
		BasicState ta1 = new BasicState(); ta1.ruleIndex = 1; tailAtn.addState(ta1);
		BasicState ta2 = new BasicState(); ta2.ruleIndex = 1; tailAtn.addState(ta2);
		eps(tr1, tDec); eps(tDec, ta1); eps(tDec, ta2); atom(ta1, tBe, 1); eps(ta2, tBe); eps(tBe, ts1);
		// True tail call site in r0 calling r0 (followState == ts0 directly, no self-loop on ts0!):
		BasicState selfTailCall = new BasicState(); selfTailCall.ruleIndex = 0; tailAtn.addState(selfTailCall);
		eps(tr0, selfTailCall);
		selfTailCall.addTransition(new RuleTransition(tr0, 0, 0, ts0));
		// Non-tail call in r0 calling r1 followed by token 2:
		BasicState callR1 = new BasicState(); callR1.ruleIndex = 0; tailAtn.addState(callR1);
		BasicState afterR1 = new BasicState(); afterR1.ruleIndex = 0; tailAtn.addState(afterR1);
		eps(tr0, callR1);
		callR1.addTransition(new RuleTransition(tr1, 1, 0, afterR1));
		eps(ts1, afterR1);
		atom(afterR1, ts0, 2);
		finalizeParserAtn(tailAtn);
		ParserATNSimulator tailSim = new ParserATNSimulator(tailAtn);
		tailSim.setPredictionMode(PredictionMode.LL);
		tailSim.optimize_tail_calls = true;

		// Build a 265-frame chain of selfTailCall contexts -> exceeds MAX_TAIL_SKIPS (256) -> returns INVALID_ALT_NUMBER (line 112)!
		ParserRuleContext deepTail = new ParserRuleContext(ParserRuleContext.EMPTY, callR1.stateNumber);
		for (int i = 0; i < 265; i++) {
			deepTail = new ParserRuleContext(deepTail, selfTailCall.stateNumber);
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(tailSim, 0, deepTail, 1));

		// Also test context with null parent chain -> hits rem != null ? rem : ParserRuleContext.EMPTY (line 116!).
		ParserRuleContext nullParentTail = new ParserRuleContext(null, selfTailCall.stateNumber);
		int resNullParent = ContextFollowAnalyzer.probe(tailSim, 0, nullParentTail, 1);
		assertTrue(resNullParent == 1 || resNullParent == ATN.INVALID_ALT_NUMBER);

		// Test analyzeDecision structural guard rejections (bad decision index, nonGreedy, sll, stale epoch).
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, -1, safeOuter, 1));
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 99, safeOuter, 1));
		dec.nonGreedy = true;
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, ContextFollowAnalyzer.createLazyTable(atn, summary).computeDecision(atn, summary, 0));
		dec.nonGreedy = false;
		dec.sll = true;
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, ContextFollowAnalyzer.createLazyTable(atn, summary).computeDecision(atn, summary, 0));
		dec.sll = false;
		// Bump structural epoch to test computeDecision stale-epoch guard (line 133) and probe null-table guard (line 562).
		atn.addState(new BasicState());
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ContextFollowAnalyzer.createLazyTable(atn, summary).computeDecision(atn, summary, 0));
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, safeOuter, 1));
	}

	@Test
	public void testMultiHopContextGuardLookupCallerGrowthAndFlatConflict() {
		// 1. CallerIndex growth (> 2 * nRules call sites -> hits lines 101..103!) AND
		//    MultiHopContextGuard hash-table linear probing collisions + unknown-key miss (lines 144, 166..170!).
		//    Use 45 call sites (cap=64 -> >70% load factor -> guaranteed hash collisions on insert AND lookup!).
		//    Also add a self-pass-through call site in r1 calling r1 to exercise invSeen[invSn] dedup (line 296!).
		ATN wideCallerAtn = newParserAtn(3, 5);
		RuleStartState wc0 = wideCallerAtn.ruleToStartState[0], wc1 = wideCallerAtn.ruleToStartState[1], wc2 = wideCallerAtn.ruleToStartState[2];
		RuleStopState ws0 = wideCallerAtn.ruleToStopState[0], ws1 = wideCallerAtn.ruleToStopState[1], ws2 = wideCallerAtn.ruleToStopState[2];
		int[] callSites = new int[45];
		for (int i = 0; i < callSites.length; i++) {
			BasicState call = new BasicState(); call.ruleIndex = 0; wideCallerAtn.addState(call);
			BasicState fol = new BasicState(); fol.ruleIndex = 0; wideCallerAtn.addState(fol);
			eps(wc0, call);
			call.addTransition(new RuleTransition(wc1, 1, 0, fol));
			eps(ws1, fol);
			// Half safe (followed by token 3), half dangerous (followed by token 1)
			atom(fol, ws0, (i % 2 == 0) ? 3 : 1);
			callSites[i] = call.stateNumber;
		}
		// Rule 2 calls rule 1 and passes through to ws2; rule 0 calls rule 2 cleanly, AND rule 1 calls rule 2 creating a cycle!
		BasicState r2Call1 = new BasicState(); r2Call1.ruleIndex = 2; wideCallerAtn.addState(r2Call1);
		eps(wc2, r2Call1); r2Call1.addTransition(new RuleTransition(wc1, 1, 0, ws2)); eps(ws1, ws2);
		BasicState r1Call2 = new BasicState(); r1Call2.ruleIndex = 1; wideCallerAtn.addState(r1Call2);
		eps(wc1, r1Call2); r1Call2.addTransition(new RuleTransition(wc2, 2, 0, ws1)); eps(ws2, ws1);
		BasicState r1Match = new BasicState(); r1Match.ruleIndex = 1; wideCallerAtn.addState(r1Match);
		eps(wc1, r1Match); atom(r1Match, ws1, 1);
		finalizeParserAtn(wideCallerAtn);
		ATNStaticSummary wcSum = wideCallerAtn.getStaticSummary();
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(wcSum.statesSnapshot, wcSum.ruleCount);
		int countEdges = 0;
		for (int e = ci.head[1]; e != -1; e = ci.next[e]) {
			countEdges++;
		}
		assertEquals(46, countEdges);

		// Build a 46+ entry MultiHopContextGuard via buildForToken -> guarantees hash collisions on insert & probe!
		StaticLL1Analyzer wcAn = StaticLL1Analyzer.createForSummary(wcSum);
		MultiHopContextGuard bigGuard = MultiHopContextGuard.buildForToken(wcSum, wcAn, ci, 1, 1, 1);
		assertNotNull(bigGuard);
		int[] wcRet = InvokingReturnStateSupport.buildInvokingReturnStates(wideCallerAtn);
		ParserATNSimulator wcSim = new ParserATNSimulator(wideCallerAtn);
		for (int i = 0; i < callSites.length; i++) {
			int res = bigGuard.eval(wcSim, wcRet, new ParserRuleContext(ParserRuleContext.EMPTY, callSites[i]));
			assertEquals("callSite " + i, (i % 2 == 0) ? 1 : ATN.INVALID_ALT_NUMBER, res);
		}
		// Query invoking states NOT in the guard table (hits cur == EMPTY_KEY and linear probing lines 166..170)!
		// Pass a synthetic retTable where unknown state numbers map to 0 (non-tail valid invoking state) so lookupFlags is reached!
		int[] synthRet = new int[256];
		for (int sn = 0; sn < synthRet.length; sn++) {
			int res = bigGuard.eval(wcSim, synthRet, new ParserRuleContext(ParserRuleContext.EMPTY, sn));
			assertTrue(res == 1 || res == ATN.INVALID_ALT_NUMBER);
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, bigGuard.eval(wcSim, wcRet, ParserRuleContext.EMPTY));

		// 3. tryBuildForFlatConflict deep paths:
		//    - semantic context != NONE -> returns null (line 385!)
		//    - competing non-outer config -> returns null (line 404!)
		//    - > 32 non-terminal DFA states reaching target (hits bQueue doubling lines 449 & 464!)
		//    - isExitStep[1] == true (line 483!), unreachable non-terminal state (line 487!),
		//      null/accept edge skipped (line 492!), off-path edge skipped (line 521!),
		//      null configs in hasCompetingOuter/hasCompetingLocalMatch (lines 545, 558!).
		ATN fAtn = newParserAtn(2, 6);
		RuleStartState fr0 = fAtn.ruleToStartState[0], fr1 = fAtn.ruleToStartState[1];
		RuleStopState fs0 = fAtn.ruleToStopState[0], fs1 = fAtn.ruleToStopState[1];
		BasicBlockStartState fDec = new BasicBlockStartState(); fDec.ruleIndex = 1; fAtn.addState(fDec);
		BlockEndState fBe = new BlockEndState(); fBe.ruleIndex = 1; fAtn.addState(fBe);
		fDec.endState = fBe; fBe.startState = fDec; fAtn.defineDecisionState(fDec);
		BasicState fa1 = new BasicState(); fa1.ruleIndex = 1; fAtn.addState(fa1);
		BasicState fa2 = new BasicState(); fa2.ruleIndex = 1; fAtn.addState(fa2);
		eps(fr1, fDec); eps(fDec, fa1); eps(fDec, fa2); atom(fa1, fBe, 1); eps(fa2, fBe); eps(fBe, fs1);
		BasicState fc = new BasicState(); fc.ruleIndex = 0; fAtn.addState(fc);
		BasicState ff = new BasicState(); ff.ruleIndex = 0; fAtn.addState(ff);
		eps(fr0, fc); fc.addTransition(new RuleTransition(fr1, 1, 0, ff)); eps(fs1, ff); atom(ff, fs0, 3);
		finalizeParserAtn(fAtn);
		ATNStaticSummary fSum = fAtn.getStaticSummary();
		StaticLL1Analyzer fAn = StaticLL1Analyzer.createForSummary(fSum);
		MultiHopContextGuard.CallerIndex fCi = new MultiHopContextGuard.CallerIndex(fSum.statesSnapshot, fSum.ruleCount);
		DFA dfa = fAtn.decisionToDFA[0];

		// (a) target with semantic context != NONE -> null (line 385!)
		ATNConfigSet predCfgs = new ATNConfigSet();
		predCfgs.add(ATNConfig.create(fa1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFAState predTarget = new DFAState(dfa, predCfgs.clone(true));
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			fSum, fAn, fCi, 1, predTarget, new DFAState[2], 1, new java.util.IdentityHashMap<DFAState, Integer>(),
			new int[] { 0, 0 }, new int[0], new DFAState[0]));

		// (b) target with competing local (non-outer) config -> null (line 404!)
		ATNConfigSet compLocal = new ATNConfigSet();
		compLocal.add(ATNConfig.create(fa1, 1, PredictionContext.EMPTY_LOCAL));
		compLocal.add(ATNConfig.create(fa2, 2, PredictionContext.EMPTY_LOCAL)); // alt 2, !reachesIntoOuterContext!
		DFAState compTarget = new DFAState(dfa, compLocal.clone(true));
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			fSum, fAn, fCi, 1, compTarget, new DFAState[2], 1, new java.util.IdentityHashMap<DFAState, Integer>(),
			new int[] { 0, 0 }, new int[0], new DFAState[0]));

		// (c) Valid target with 38 non-terminal states:
		//     - state 1..36 form a chain/fan-in to target (grows bQueue > 32 at lines 449 & 464!)
		//     - state 1 has outer competing config -> sets isExitStep[1] = true (line 483!)
		//     - state 37 is unreachable from target (!canReachD -> line 487!)
		//     - state 38 has null configs (hasCompetingOuter(null) & hasCompetingLocalMatch(null) -> lines 545 & 558!)
		//     - edges include null target, accept state target (line 492!), and edge to unreachable state 37 (line 521!)
		ATNConfigSet validTargetCfgs = new ATNConfigSet();
		validTargetCfgs.add(ATNConfig.create(fa1, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfig outerCfg = ATNConfig.create(fs1, 2, PredictionContext.EMPTY_LOCAL);
		outerCfg.setOuterContextDepth(1);
		validTargetCfgs.add(outerCfg);
		DFAState validTarget = new DFAState(dfa, validTargetCfgs.clone(true));
		validTarget.setAcceptState(new AcceptStateInfo(1));

		DFAState acceptOther = new DFAState(dfa, new ATNConfigSet());
		acceptOther.setAcceptState(new AcceptStateInfo(2));

		int numNt = 38;
		DFAState[] idToState = new DFAState[numNt + 1];
		java.util.IdentityHashMap<DFAState, Integer> stToId = new java.util.IdentityHashMap<DFAState, Integer>();
		for (int i = 1; i <= numNt; i++) {
			ATNConfigSet cs = (i == 38) ? null : new ATNConfigSet();
			if (cs != null) {
				cs.add(ATNConfig.create(fa1, 1, PredictionContext.EMPTY_LOCAL));
				if (i == 1 || i == 2) {
					ATNConfig oc = ATNConfig.create(fs1, 2, PredictionContext.EMPTY_LOCAL);
					oc.setOuterContextDepth(1);
					cs.add(oc);
				}
			}
			DFAState st = new DFAState(dfa, cs);
			idToState[i] = st;
			stToId.put(st, Integer.valueOf(i));
		}
		// Edges:
		//   1 -> 2 (tok 1), 1 -> acceptOther (tok 2), 1 -> idToState[37] (off-path, tok 4), 1 -> null (tok 5)
		//   2 -> 3..36 (each tok 1) and 3..36 -> validTarget (tok 1) -> 34 states hit target directly (grows bQueue at 449!)
		//   plus chain 38 -> 2 so 38 reaches via rev edges too!
		int[] edgeBounds = new int[numNt + 2];
		int[] edgeSyms = new int[80];
		DFAState[] edgeTargets = new DFAState[80];
		int ep = 0;
		for (int st = 1; st <= numNt; st++) {
			edgeBounds[st] = ep;
			if (st == 1) {
				edgeSyms[ep] = 1; edgeTargets[ep++] = idToState[2];
				edgeSyms[ep] = 2; edgeTargets[ep++] = acceptOther;
				edgeSyms[ep] = 4; edgeTargets[ep++] = idToState[37]; // off-path!
				edgeSyms[ep] = 5; edgeTargets[ep++] = null;          // null target!
			}
			else if (st == 2) {
				for (int nxt = 3; nxt <= 36; nxt++) {
					edgeSyms[ep] = 1; edgeTargets[ep++] = idToState[nxt];
				}
			}
			else if (st <= 36) {
				edgeSyms[ep] = 1; edgeTargets[ep++] = validTarget;
			}
			else if (st == 38) {
				edgeSyms[ep] = 1; edgeTargets[ep++] = idToState[2];
			}
		}
		edgeBounds[numNt + 1] = ep;

		MultiHopContextGuard built = MultiHopContextGuard.tryBuildForFlatConflict(
			fSum, fAn, fCi, 1, validTarget, idToState, numNt, stToId, edgeBounds, edgeSyms, edgeTargets);
		assertNotNull(built);
		int[] fRetTable = InvokingReturnStateSupport.buildInvokingReturnStates(fAtn);
		ParserATNSimulator fSim = new ParserATNSimulator(fAtn);
		assertEquals(1, built.eval(fSim, fRetTable, new ParserRuleContext(ParserRuleContext.EMPTY, fc.stateNumber)));

		// (d) Reverse-BFS bQueue growth (line 464!): only state 36 hits target directly (initial bqTail=1),
		//     while states 1..35 all point to state 36 so reverse BFS enqueues 35 states (> initial cap 32)!
		int[] eb2 = new int[38];
		int[] es2 = new int[40];
		DFAState[] et2 = new DFAState[40];
		int ep2 = 0;
		for (int st = 1; st <= 36; st++) {
			eb2[st] = ep2;
			if (st < 36) {
				es2[ep2] = 1; et2[ep2++] = idToState[36];
			}
			else {
				es2[ep2] = 1; et2[ep2++] = validTarget;
			}
		}
		eb2[37] = ep2;
		MultiHopContextGuard builtRevGrow = MultiHopContextGuard.tryBuildForFlatConflict(
			fSum, fAn, fCi, 1, validTarget, idToState, 36, stToId, eb2, es2, et2);
		assertNotNull(builtRevGrow);
	}

	// =========================================================================
	// FlatParserDfaBuilder, AtnOptRegistry, and ColdDfaSupport
	// =========================================================================

	@Test
	public void testFlatParserDfaBuilderGuardsWarmPublicationAndRejection() {
		// Build a 2-rule parser ATN where decision 0 in rule 1 has a live multi-state DFA with
		// >= 5 distinct SLL-conflict states (forces builtGuards array doubling from 4 to 8, lines 360..361!)
		// AND duplicate edges targeting the same conflict state (hits probed.put != null, line 345!)
		// AND a conflict state with sllAlt > MAX_GUARD_SLL_ALT (hits line 339!).
		ATN atn = newParserAtn(2, 80);
		RuleStartState r0 = atn.ruleToStartState[0], r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0], s1 = atn.ruleToStopState[1];
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 1; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 1; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 1; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 1; atn.addState(a2);
		eps(r1, dec); eps(dec, a1); eps(dec, a2);
		a1.addTransition(new SetTransition(be, IntervalSet.of(1, 70)));
		eps(a2, be); eps(be, s1);

		BasicState callSafe = new BasicState(); callSafe.ruleIndex = 0; atn.addState(callSafe);
		BasicState afterSafe = new BasicState(); afterSafe.ruleIndex = 0; atn.addState(afterSafe);
		eps(r0, callSafe);
		callSafe.addTransition(new RuleTransition(r1, 1, 0, afterSafe));
		eps(s1, afterSafe);
		atom(afterSafe, s0, 79);
		finalizeParserAtn(atn);

		DFA dfa = atn.decisionToDFA[0];
		// 1. buildAndPublishForTest returning null when minNonTerm is not met (line 265!).
		DFAState tinyS0 = new DFAState(dfa, new ATNConfigSet());
		dfa.addState(tinyS0);
		dfa.s0.set(tinyS0);
		assertNull(FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa, tinyS0, 5));

		// 2. Build a live 16-state non-terminal DFA chain (meets MIN_FLAT_STATES=16 for warm build too!)
		//    with 65 distinct SLL-conflict states off ds1 (grows builtGuards 4->8->16->32->64 AND hits MAX_FLAT_GUARDS break line 367!)
		//    plus duplicate edge from ds1 to conflicts[0] (probed.put != null line 345!)
		//    plus high-alt conflict (sllAlt = 200 > MAX_GUARD_SLL_ALT=127 line 339)!
		dfa.clear();
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfig s0Outer = ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL);
		s0Outer.setOuterContextDepth(1);
		s0Cfg.add(s0Outer);
		DFAState ds0 = dfa.addState(new DFAState(dfa, s0Cfg.clone(true)));
		dfa.s0.set(ds0);

		BasicState ds1Marker = new BasicState(); ds1Marker.stateNumber = 499;
		ATNConfigSet s1Cfg = new ATNConfigSet();
		s1Cfg.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL));
		s1Cfg.add(ATNConfig.create(ds1Marker, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfig outer = ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL);
		outer.setOuterContextDepth(1);
		s1Cfg.add(outer);
		DFAState ds1 = dfa.addState(new DFAState(dfa, s1Cfg.clone(true)));
		assertTrue("ds1 must be distinct from ds0", ds1 != ds0);
		ds0.setTarget(1, ds1);
		ds0.setTarget(2, ds1);

		// Add 14 more non-terminal states chained off ds0 so total non-terminals == 16 >= MIN_FLAT_STATES!
		DFAState chainPrev = ds0;
		for (int c = 0; c < 14; c++) {
			BasicState bs = new BasicState(); bs.stateNumber = 500 + c;
			ATNConfigSet cc = new ATNConfigSet();
			cc.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			DFAState nxt = dfa.addState(new DFAState(dfa, cc.clone(true)));
			chainPrev.setTarget(75, nxt);
			chainPrev = nxt;
		}

		// Duplicate edge on ds1 (token 69 -> conflicts[0]) + 65 distinct conflict states (tokens 1..65 -> hits MAX_FLAT_GUARDS=64 break!)
		DFAState[] conflicts = new DFAState[65];
		for (int i = 0; i < 65; i++) {
			BasicState diffSt = new BasicState(); diffSt.stateNumber = 600 + i;
			ATNConfigSet cf = new ATNConfigSet();
			cf.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL));
			cf.add(ATNConfig.create(diffSt, 1, PredictionContext.EMPTY_LOCAL));
			ATNConfig oc = ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL);
			oc.setOuterContextDepth(1);
			cf.add(oc);
			BitSet alts = new BitSet();
			alts.set(1); alts.set(2);
			cf.setConflictInfo(new ConflictInfo(alts, false));
			DFAState cs = new DFAState(dfa, cf.clone(true));
			cs.setAcceptState(new AcceptStateInfo(1));
			conflicts[i] = dfa.addState(cs);
			ds1.setTarget(i + 1, conflicts[i]);
		}
		// Duplicate edge from ds1 (st=2!) to conflicts[0] on token 69 -> hits probed.put != null (line 345!)
		ds1.setTarget(69, conflicts[0]);
		// High-alt conflict (sllAlt = 200 > MAX_GUARD_SLL_ALT = 127 -> hits line 339!)
		ATNConfigSet highAltCfg = new ATNConfigSet();
		ATNConfig hoc = ATNConfig.create(s1, 201, PredictionContext.EMPTY_LOCAL);
		hoc.setOuterContextDepth(1);
		highAltCfg.add(ATNConfig.create(a1, 200, PredictionContext.EMPTY_LOCAL));
		highAltCfg.add(hoc);
		BitSet highAlts = new BitSet();
		highAlts.set(200); highAlts.set(201);
		highAltCfg.setConflictInfo(new ConflictInfo(highAlts, false));
		DFAState highAlt = new DFAState(dfa, highAltCfg.clone(true));
		highAlt.setAcceptState(new AcceptStateInfo(200));
		highAlt = dfa.addState(highAlt);
		ds1.setTarget(68, highAlt);

		FlatParserDfaTable built = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa, ds0, 1);
		assertNotNull(built);
		MultiHopContextGuard.FlatGuardSet gs = atn.getOptRegistry().getFlatParserGuardSet(0);
		assertNotNull(gs);
		assertEquals(FlatParserDfaTable.MAX_FLAT_GUARDS, gs.guards.length);

		// 3. Warm-up quiescence build via onWarmMultiHit -> STATE_WARMING -> built != null -> publish!
		AtnOptRegistry reg = atn.getOptRegistry();
		reg.clearFlatParserDfa(0);
		reg.flatGlobalWarmHits = FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS - 1;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
		assertTrue(reg.flatAtnQuiescent);
		FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
		slot.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
		assertNotNull("Expected quiescence build to publish table", reg.getFlatParserDfa(0));

		// Also trigger STATE_DEFERRED (when built == null on single-state DFA with < MIN_FLAT_STATES)
		dfa.clear();
		DFAState onlyOne = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		dfa.s0.set(onlyOne);
		FlatParserDfaTable.DecisionSlot slot2 = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
		slot2.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
		assertNull(reg.getFlatParserDfa(0));
	}

	@Test
	public void testAtnOptRegistryAndColdDfaSupportRemainingBranches() {
		// 1. AtnOptRegistry: evictor installation, onDfaStateAdded(DFA) with lexer & parser DFAs & unknown DFA,
		//    touchLexerMode, compareAndClearFlatTable, publishNonAsciiSidecar, clearNonAsciiSidecar,
		//    dropped registry rejections across publish methods!
		ATN lexAtn = new ATN(ATNType.LEXER, 10);
		TokensStartState m0 = new TokensStartState(); m0.atn = lexAtn; lexAtn.addState(m0);
		lexAtn.modeToStartState.add(m0);
		DFA dfa0 = new DFA(m0, 0);
		lexAtn.modeToDFA = new DFA[] { dfa0 };

		AtnOptRegistry reg = AtnOptRegistry.getOrCreate(lexAtn);
		DfaEvictor ev = new DfaEvictor(100, DfaEvictionPolicy.DEFAULT, 10);
		assertTrue(reg.setDfaEvictor(ev));
		assertTrue(lexAtn.evictorActive);
		reg.onDfaStateAdded(dfa0); // lexer DFA found via resolveModeFallback
		reg.touchLexerMode(0);
		// Unregistered lexer DFA -> resolveModeFallback returns -1 -> returns cleanly
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = lexAtn;
		DFA orphanDfa = new DFA(orphanTs, 0);
		reg.onDfaStateAdded(orphanDfa);
		// Clear evictor
		assertTrue(reg.setDfaEvictor(null));
		assertFalse(lexAtn.evictorActive);
		reg.onDfaStateAdded(dfa0); // ev == null early return
		reg.touchLexerMode(0);     // ev == null early return

		// publishNonAsciiSidecar / compareAndClearNonAsciiSidecar / clearNonAsciiSidecar branches
		Object sc = new Object();
		assertFalse(reg.publishNonAsciiSidecar(-1, sc));
		assertTrue(reg.publishNonAsciiSidecar(0, null)); // already null fast-path
		assertTrue(reg.publishNonAsciiSidecar(0, sc));
		assertSame(sc, reg.getNonAsciiSidecar(0));
		reg.compareAndClearNonAsciiSidecar(0, new Object()); // mismatch -> stays
		assertSame(sc, reg.getNonAsciiSidecar(0));
		reg.clearNonAsciiSidecar(-1);
		reg.clearNonAsciiSidecar(0);
		assertNull(reg.getNonAsciiSidecar(0));
		reg.clearNonAsciiSidecar(0); // already null fast-path

		// isLexerModePredFree & isLexerAllModesLineFree negative/cached paths
		assertFalse(reg.isLexerModePredFree(-1));
		assertTrue(reg.isLexerModePredFree(0));
		assertTrue(reg.isLexerModePredFree(0)); // cached hit
		assertTrue(reg.isLexerAllModesLineFree());
		assertTrue(reg.isLexerAllModesLineFree()); // cached hit

		// Drop registry -> all publish/setDfaEvictor calls return false / sentinel!
		AtnOptRegistry.drop(lexAtn);
		assertFalse(reg.setDfaEvictor(ev));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(0, new Object()));
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.publishModeMinterms(0, null));
		assertFalse(reg.publishNonAsciiSidecar(0, sc));

		// 2. ColdDfaSupport remaining branches:
		//    - computeLexerModePredFree: null start state (line 172), out-of-range start stateNumber (line 176),
		//      null state slot (line 187), DFS stack growth > 256 (line 218)!
		ATN badStartAtn = new ATN(ATNType.LEXER, 5);
		badStartAtn.modeToStartState.add(null);
		assertFalse(ColdDfaSupport.computeLexerModePredFree(badStartAtn, 0));

		TokensStartState detachedTs = new TokensStartState();
		detachedTs.stateNumber = 999;
		badStartAtn.modeToStartState.set(0, detachedTs);
		assertFalse(ColdDfaSupport.computeLexerModePredFree(badStartAtn, 0));

		// Fan-out > 256 RuleTransitions with distinct followStates to grow DFS stack at line 218
		// AND null state slot actually pushed via stateNumber to hit line 187!
		ATN widePredFree = new ATN(ATNType.LEXER, 5);
		TokensStartState wts = new TokensStartState();
		widePredFree.addState(wts);
		widePredFree.modeToStartState.add(wts);
		RuleStartState targetRule = new RuleStartState(); targetRule.ruleIndex = 0; widePredFree.addState(targetRule);
		RuleStopState targetStop = new RuleStopState(); targetStop.ruleIndex = 0; widePredFree.addState(targetStop);
		targetRule.stopState = targetStop;
		BasicState nullSlotTarget = new BasicState(); widePredFree.addState(nullSlotTarget);
		wts.addTransition(new EpsilonTransition(nullSlotTarget));
		widePredFree.states.set(nullSlotTarget.stateNumber, null); // actually popped as null -> hits line 187!
		for (int i = 0; i < 270; i++) {
			BasicState fol = new BasicState();
			widePredFree.addState(fol);
			wts.addTransition(new RuleTransition(targetRule, 0, 0, fol)); // pushes fol -> grows stack at line 218!
		}
		assertTrue(ColdDfaSupport.computeLexerModePredFree(widePredFree, 0));

		//    - isBmpNonAsciiSelfLoop (read-only configs!): semanticContext != NONE (line 317!),
		//      SET with empty set (line 376!), ActionTransition default -> -1 (line 394!),
		//      > 256 BMP boundary points overflow (line 412!).
		ATN bmpAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState bts = new TokensStartState(); bts.atn = bmpAtn; bmpAtn.addState(bts);
		bmpAtn.modeToStartState.add(bts);
		DFA bDfa = new DFA(bts, 0);
		bmpAtn.modeToDFA = new DFA[] { bDfa };

		// Semantic context != NONE -> false (line 317!)
		BasicState bs0 = new BasicState(); bmpAtn.addState(bs0);
		ATNConfigSet semCfg = new ATNConfigSet();
		semCfg.add(ATNConfig.create(bs0, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bDfa, new DFAState(bDfa, semCfg.clone(true))));

		// Transition with empty IntervalSet (line 376!) and separate state with ActionTransition (default -> -1 -> line 394!)
		BasicState emptySetSt = new BasicState(); bmpAtn.addState(emptySetSt);
		emptySetSt.addTransition(new SetTransition(emptySetSt, new IntervalSet()));
		BasicState actionSt = new BasicState(); bmpAtn.addState(actionSt);
		actionSt.addTransition(new ActionTransition(actionSt, 0, 0, false));
		ATNConfigSet actCfg = new ATNConfigSet();
		actCfg.add(ATNConfig.create(emptySetSt, 1, PredictionContext.EMPTY_LOCAL));
		actCfg.add(ATNConfig.create(actionSt, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bDfa, new DFAState(bDfa, actCfg.clone(true))));

		// > 256 BMP boundary points -> hits line 412 (ptCount >= pts.length -> return -1 -> false)!
		BasicState manyBmpSt = new BasicState(); bmpAtn.addState(manyBmpSt);
		IntervalSet manyIvs = new IntervalSet();
		for (int i = 0; i < 160; i++) {
			manyIvs.add(0x0100 + i * 3, 0x0100 + i * 3 + 1);
		}
		manyBmpSt.addTransition(new SetTransition(manyBmpSt, manyIvs));
		ATNConfigSet manyCfg = new ATNConfigSet();
		manyCfg.add(ATNConfig.create(manyBmpSt, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bDfa, new DFAState(bDfa, manyCfg.clone(true))));

		//    - ColdDfaSupport.tryEnterParserStartSingleFlight: precDfa with prec<0 (returns null),
		//      precDfa with raced hit on startSynth, and non-precDfa with raced hit on dfa.s0!
		ATN sfAtn = newParserAtn(1, 5);
		StarLoopEntryState sfDec = new StarLoopEntryState(); sfDec.ruleIndex = 0; sfDec.precedenceRuleDecision = true; sfAtn.addState(sfDec);
		sfAtn.defineDecisionState(sfDec);
		finalizeParserAtn(sfAtn);
		DFA sfDfa = sfAtn.decisionToDFA[0];
		ColdEdgeSingleFlight sf = sfAtn.getOptRegistry().getOrCreateSingleFlight();
		ParserATNSimulator noParserSim = new ParserATNSimulator(sfAtn);
		assertNull(ColdDfaSupport.tryEnterParserStartSingleFlight(noParserSim, sf, sfDfa, true, 0, sfDfa.getClearEpoch(), null));

		// Activate ColdEdgeSingleFlight multi-thread slots via a second thread touching sf.
		final ColdEdgeSingleFlight sfRef = sf;
		final DFA sfDfaRef = sfDfa;
		final int epochRef = sfDfa.getClearEpoch();
		Thread activator = new Thread(new Runnable() {
			@Override
			public void run() {
				Object tok = sfRef.enterOrJoin(sfDfaRef, null, 99, epochRef);
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sfRef.complete((ColdEdgeSingleFlight.InFlight) tok, null);
				}
			}
		});
		activator.start();
		try {
			activator.join(15000L);
		}
		catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
		assertFalse(activator.isAlive());
		// Prime this thread as second distinct thread ID so multiThreadSlots is active!
		Object primeTok = sf.enterOrJoin(sfDfa, null, 98, epochRef);
		if (primeTok instanceof ColdEdgeSingleFlight.InFlight) {
			sf.complete((ColdEdgeSingleFlight.InFlight) primeTok, null);
		}

		org.antlr.v4.runtime.Parser precParser = new org.antlr.v4.runtime.Parser(null) {
			{ _precedenceStack.push(0); }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "Sf.g4"; }
			@Override public ATN getATN() { return sfAtn; }
		};
		ParserATNSimulator sfSim = new ParserATNSimulator(precParser, sfAtn);
		DFAState startSynth = new DFAState(sfDfa, new ATNConfigSet());
		DFAState precTarget = sfDfa.addState(new DFAState(sfDfa, new ATNConfigSet()));
		startSynth.setTarget(0, precTarget);
		assertSame(precTarget,
			ColdDfaSupport.tryEnterParserStartSingleFlight(sfSim, sf, sfDfa, true, 0, sfDfa.getClearEpoch(), startSynth));
		sfDfa.s0.set(precTarget);
		assertSame(precTarget,
			ColdDfaSupport.tryEnterParserStartSingleFlight(sfSim, sf, sfDfa, false, 0, sfDfa.getClearEpoch(), null));
	}
}
