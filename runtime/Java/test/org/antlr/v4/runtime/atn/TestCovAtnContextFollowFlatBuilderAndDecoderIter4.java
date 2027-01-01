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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link ContextFollowAnalyzer}, {@link FlatParserDfaBuilder},
 * {@link MultiHopContextGuard}, and {@link StaticParserDfaDecoder}.
 */
public class TestCovAtnContextFollowFlatBuilderAndDecoderIter4 {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	private static void finalizeAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		ATNDeserializationOptimizer.identifyTailCalls(atn);
	}

	private static final class DummyParser extends Parser {
		private final ATN atn;

		DummyParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public String getGrammarFileName() { return "CovIter4B.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ParserATNSimulator newSim(ATN atn) {
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		ts.fill();
		return new ParserATNSimulator(new DummyParser(ts, atn), atn);
	}

	// =========================================================================
	// 1. ContextFollowAnalyzer + MultiHopContextGuard deep tail-call,
	//    multi-guard hash growth, predicate, and edge branches
	// =========================================================================

	@Test
	public void testContextFollowAnalyzerDeepBranchesAndGuards() {
		// Build a 23-rule grammar:
		//  - Rule 0 (target): decision 1 has 6 local-win alternatives on tokens 1..6 + epsilon exit alt 7
		//    PLUS ineligible decisions (nonGreedy, sll, precedence StarLoopEntry, 1-alt, and mixed transitions).
		//  - Rules 1..18: chain of 18 tail-call wrappers (r_{i} -> tailCall r_{i-1}) so ruleQueue > 16 grows!
		//  - Rule 22 (non-tail pass-through): calls r18 then nullable r21 -> stop! Because r22->r18 is NOT a tail call
		//    yet its followState reaches stop (invPassesToOuter == true), r22 inherits followOver[22] (tokens 1..6 from
		//    DANGER caller r20), forcing EF7 multi-hop guards for ALL 6 tokens (1..6 > 4 -> grows guardToks & triggers
		//    hash collisions!).
		//  - Rule 19: SAFE caller (calls r22 followed by token 10)
		//  - Rule 20: DANGER caller (calls r22 followed by tokens 1..6)
		//  - Rule 21: nullable helper rule (eps | token 8) + PredicateTransition so hasPred == true (hits computeFirstUnderAll!)
		int nRules = 23;
		ATN atn = newParserAtn(nRules, 16);

		// Rule 21: nullable helper with PredicateTransition (makes hasPred=true!)
		BasicBlockStartState hDec = new BasicBlockStartState(); hDec.ruleIndex = 21; atn.addState(hDec);
		BlockEndState hBe = new BlockEndState(); hBe.ruleIndex = 21; atn.addState(hBe);
		hDec.endState = hBe; hBe.startState = hDec; atn.defineDecisionState(hDec);
		BasicState hMid = new BasicState(); hMid.ruleIndex = 21; atn.addState(hMid);
		eps(atn.ruleToStartState[21], hDec);
		hDec.addTransition(new PredicateTransition(hMid, 21, 0, false));
		atom(hMid, hBe, 8);
		eps(hDec, hBe);
		eps(hBe, atn.ruleToStopState[21]);

		// Rule 0: Decision 1 (main target): 6 local-win alts (tokens 1..6) + exit alt 7 (epsilon -> stop0)
		BasicBlockStartState dMain = new BasicBlockStartState(); dMain.ruleIndex = 0; atn.addState(dMain);
		BlockEndState dMainEnd = new BlockEndState(); dMainEnd.ruleIndex = 0; atn.addState(dMainEnd);
		dMain.endState = dMainEnd; dMainEnd.startState = dMain; atn.defineDecisionState(dMain);
		eps(atn.ruleToStartState[0], dMain);
		for (int tok = 1; tok <= 6; tok++) {
			BasicState a = new BasicState(); a.ruleIndex = 0; atn.addState(a);
			eps(dMain, a);
			atom(a, dMainEnd, tok);
		}
		eps(dMain, dMainEnd); // alt 7: nullable exit!
		eps(dMainEnd, atn.ruleToStopState[0]);

		// Ineligible decisions on Rule 0: nonGreedy, sll, precedence StarLoopEntry, 1-alt, and direct Rule/Pred/Atom transition decision!
		BasicBlockStartState dNg = new BasicBlockStartState(); dNg.ruleIndex = 0; dNg.nonGreedy = true; atn.addState(dNg);
		BlockEndState dNgEnd = new BlockEndState(); dNgEnd.ruleIndex = 0; atn.addState(dNgEnd);
		dNg.endState = dNgEnd; dNgEnd.startState = dNg; atn.defineDecisionState(dNg);
		atom(dNg, dNgEnd, 1); atom(dNg, dNgEnd, 2);

		BasicBlockStartState dSll = new BasicBlockStartState(); dSll.ruleIndex = 0; dSll.sll = true; atn.addState(dSll);
		BlockEndState dSllEnd = new BlockEndState(); dSllEnd.ruleIndex = 0; atn.addState(dSllEnd);
		dSll.endState = dSllEnd; dSllEnd.startState = dSll; atn.defineDecisionState(dSll);
		atom(dSll, dSllEnd, 1); atom(dSll, dSllEnd, 2);

		StarLoopEntryState dPrec = new StarLoopEntryState(); dPrec.ruleIndex = 0; dPrec.precedenceRuleDecision = true; atn.addState(dPrec);
		atn.defineDecisionState(dPrec);
		BasicState p1 = new BasicState(); p1.ruleIndex = 0; atn.addState(p1);
		BasicState p2 = new BasicState(); p2.ruleIndex = 0; atn.addState(p2);
		eps(dPrec, p1); eps(dPrec, p2);

		BasicBlockStartState dOne = new BasicBlockStartState(); dOne.ruleIndex = 0; atn.addState(dOne);
		BlockEndState dOneEnd = new BlockEndState(); dOneEnd.ruleIndex = 0; atn.addState(dOneEnd);
		dOne.endState = dOneEnd; dOneEnd.startState = dOne; atn.defineDecisionState(dOne);
		atom(dOne, dOneEnd, 1);

		// Decisions with direct PredicateTransition + nullable RuleTransition (epsilon-only) and direct AtomTransitions (non-epsilon-only, zero stderr!)
		BasicBlockStartState dMixedEps = new BasicBlockStartState(); dMixedEps.ruleIndex = 0; atn.addState(dMixedEps);
		BlockEndState dMixedEpsEnd = new BlockEndState(); dMixedEpsEnd.ruleIndex = 0; atn.addState(dMixedEpsEnd);
		dMixedEps.endState = dMixedEpsEnd; dMixedEpsEnd.startState = dMixedEps; atn.defineDecisionState(dMixedEps);
		dMixedEps.addTransition(new PredicateTransition(dMixedEpsEnd, 0, 1, false));
		dMixedEps.addTransition(new RuleTransition(atn.ruleToStartState[21], 21, 0, dMixedEpsEnd));
		eps(dMixedEpsEnd, atn.ruleToStopState[0]);

		BasicBlockStartState dMixedAtom = new BasicBlockStartState(); dMixedAtom.ruleIndex = 0; atn.addState(dMixedAtom);
		BlockEndState dMixedAtomEnd = new BlockEndState(); dMixedAtomEnd.ruleIndex = 0; atn.addState(dMixedAtomEnd);
		dMixedAtom.endState = dMixedAtomEnd; dMixedAtomEnd.startState = dMixedAtom; atn.defineDecisionState(dMixedAtom);
		dMixedAtom.addTransition(new AtomTransition(dMixedAtomEnd, 9));
		dMixedAtom.addTransition(new AtomTransition(dMixedAtomEnd, 11));
		eps(dMixedAtomEnd, atn.ruleToStopState[0]);

		// Chain rules 1..18 calling previous rule as tail call (rule 18 -> 17 -> ... -> 1 -> 0)
		int[] tailInvStates = new int[19];
		for (int r = 1; r <= 18; r++) {
			BasicState callSt = new BasicState(); callSt.ruleIndex = r; atn.addState(callSt);
			BasicState folSt = new BasicState(); folSt.ruleIndex = r; atn.addState(folSt);
			eps(atn.ruleToStartState[r], callSt);
			callSt.addTransition(new RuleTransition(atn.ruleToStartState[r - 1], r - 1, 0, folSt));
			eps(atn.ruleToStopState[r - 1], folSt);
			eps(folSt, atn.ruleToStopState[r]);
			tailInvStates[r] = callSt.stateNumber;
		}
		// Rule 22 (non-tail pass-through): calls r18 then nullable r21 -> stop (NOT a tail call, yet invPassesToOuter == true!)
		BasicState passCall = new BasicState(); passCall.ruleIndex = 22; atn.addState(passCall);
		BasicState passFol = new BasicState(); passFol.ruleIndex = 22; atn.addState(passFol);
		BasicState passAfter = new BasicState(); passAfter.ruleIndex = 22; atn.addState(passAfter);
		eps(atn.ruleToStartState[22], passCall);
		passCall.addTransition(new RuleTransition(atn.ruleToStartState[18], 18, 0, passFol));
		eps(atn.ruleToStopState[18], passFol);
		passFol.addTransition(new RuleTransition(atn.ruleToStartState[21], 21, 0, passAfter));
		eps(atn.ruleToStopState[21], passAfter);
		eps(passAfter, atn.ruleToStopState[22]);

		// Rule 19 (SAFE caller): calls r22 followed by token 10 (disjoint from 1..6!)
		BasicState safeCall = new BasicState(); safeCall.ruleIndex = 19; atn.addState(safeCall);
		BasicState safeFol = new BasicState(); safeFol.ruleIndex = 19; atn.addState(safeFol);
		eps(atn.ruleToStartState[19], safeCall);
		safeCall.addTransition(new RuleTransition(atn.ruleToStartState[22], 22, 0, safeFol));
		eps(atn.ruleToStopState[22], safeFol);
		atom(safeFol, atn.ruleToStopState[19], 10);

		// Rule 20 (DANGER caller): calls r22 followed by tokens 1..6 (creates global followOver on 1..6!)
		BasicState dangerCall = new BasicState(); dangerCall.ruleIndex = 20; atn.addState(dangerCall);
		BasicBlockStartState dangerFol = new BasicBlockStartState(); dangerFol.ruleIndex = 20; atn.addState(dangerFol);
		BlockEndState dangerEnd = new BlockEndState(); dangerEnd.ruleIndex = 20; atn.addState(dangerEnd);
		dangerFol.endState = dangerEnd; dangerEnd.startState = dangerFol; atn.defineDecisionState(dangerFol);
		eps(atn.ruleToStartState[20], dangerCall);
		dangerCall.addTransition(new RuleTransition(atn.ruleToStartState[22], 22, 0, dangerFol));
		eps(atn.ruleToStopState[22], dangerFol);
		for (int tok = 1; tok <= 6; tok++) {
			BasicState dt = new BasicState(); dt.ruleIndex = 20; atn.addState(dt);
			eps(dangerFol, dt); atom(dt, dangerEnd, tok);
		}
		eps(dangerEnd, atn.ruleToStopState[20]);

		finalizeAtn(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ParserATNSimulator sim = newSim(atn);
		sim.setPredictionMode(PredictionMode.LL);

		// 1a. Probe guard checks (outerContext==null, mode!=LL, reportAmbiguities==true)
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, null, 1));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, ParserRuleContext.EMPTY, 1));
		sim.setPredictionMode(PredictionMode.LL);
		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, ParserRuleContext.EMPTY, 1));
		sim.reportAmbiguities = false;

		// 1b. Compute ineligible decisions -> all return DecisionTable.EMPTY!
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		assertNotNull(cft);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dNg.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dSll.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dPrec.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dOne.decision));
		// Mixed decisions (direct PredicateTransition + nullable RuleTransition, and direct AtomTransitions)
		assertNotNull(cft.computeDecision(atn, summary, dMixedEps.decision));
		assertNotNull(cft.computeDecision(atn, summary, dMixedAtom.decision));

		// 1c. Main decision builds BOTH 1-hop entries AND 6 EF7 multi-hop guards (growing guardToks past 4 -> lines 356-357, 365, 468!)
		ContextFollowAnalyzer.DecisionTable dtMain = cft.computeDecision(atn, summary, dMain.decision);
		assertNotNull(dtMain);
		assertSame(dtMain, cft.computeDecision(atn, summary, dMain.decision)); // cached hit
		for (int tok = 1; tok <= 6; tok++) {
			MultiHopContextGuard g = dtMain.getMultiHopGuard(tok);
			assertNotNull("Expected EF7 guard for tok " + tok, g);
			assertEquals(tok, g.localAlt);
		}
		assertNull(dtMain.getMultiHopGuard(15)); // miss on guard hash table

		// 1d. Probe with SAFE caller -> passCall -> 18 tail calls (skips tail calls, hits passCall -> FLAG_PASS -> safeCall -> FLAG_SAFE!)
		ParserRuleContext safePass = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, safeCall.stateNumber), passCall.stateNumber);
		ParserRuleContext safeChain = safePass;
		for (int r = 18; r >= 1; r--) {
			safeChain = new ParserRuleContext(safeChain, tailInvStates[r]);
		}
		for (int tok = 1; tok <= 6; tok++) {
			assertEquals(tok, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, tok));
		}
		// Probe with optimize_tail_calls == false -> exercises MultiHopContextGuard.eval pass-chain & MAX_GUARD_HOPS (19 > 16!)
		sim.optimize_tail_calls = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, 1)); // exceeds MAX_GUARD_HOPS=16!
		// Shorter 2-hop pass chain (safeCall -> passCall) -> hits FLAG_PASS -> FLAG_SAFE!
		assertEquals(1, ContextFollowAnalyzer.probe(sim, dMain.decision, safePass, 1));
		// DANGER caller -> passCall -> hits FLAG_PASS -> FLAG_DANGER -> INVALID_ALT_NUMBER!
		ParserRuleContext dangerCtx = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, dangerCall.stateNumber), passCall.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, dangerCtx, 1));
		// tail_call_preserves_sll == false -> immediate INVALID_ALT_NUMBER!
		sim.tail_call_preserves_sll = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, safePass));
		sim.tail_call_preserves_sll = true;
		sim.optimize_tail_calls = true;

		// 1e. skipTailCallsSafe & MultiHopContextGuard.eval edge cases:
		//     - > MAX_TAIL_SKIPS (35 chained tail-call frames -> line 112!)
		//     - inv < 0, inv >= retLen, retTable[inv] == Integer.MIN_VALUE, root EMPTY
		ParserRuleContext deepTail = new ParserRuleContext(ParserRuleContext.EMPTY, safeCall.stateNumber);
		for (int i = 0; i < MultiHopContextGuard.MAX_TAIL_SKIPS + 3; i++) {
			deepTail = new ParserRuleContext(deepTail, tailInvStates[1]);
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, deepTail, 1));
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, deepTail));
		ParserRuleContext badNeg = new ParserRuleContext(ParserRuleContext.EMPTY, -5);
		ParserRuleContext badOob = new ParserRuleContext(ParserRuleContext.EMPTY, 99999);
		ParserRuleContext nonCallInv = new ParserRuleContext(ParserRuleContext.EMPTY, atn.ruleToStartState[0].stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, badNeg, 1));
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, badOob, 1));
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, nonCallInv, 1));
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, badNeg));
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, badOob));
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, nonCallInv));
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, ParserRuleContext.EMPTY));

		// 1f. MultiHopContextGuard.buildForToken with EOF (rootDanger=true) and out-of-bounds ruleIdx
		StaticLL1Analyzer ll1 = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);
		assertNull(MultiHopContextGuard.buildForToken(summary, ll1, ci, -1, 1, 1));
		assertNotNull(MultiHopContextGuard.buildForToken(summary, ll1, ci, 0, 1, Token.EOF));

		// 1g. Stale structuralEpoch on computeDecision & probe (lines 133, 562!)
		ATNStaticSummary staleSummary = summary;
		atn.invalidateClosureTables();
		ContextFollowAnalyzer.ContextFollowTable staleCft = ContextFollowAnalyzer.createLazyTable(atn, staleSummary);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, staleCft.computeDecision(atn, staleSummary, dMain.decision));
		// Restore staticSummary with stale epoch field? invalidateClosureTables nulled staticSummary -> probe hits summary == null (line 562)!
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, 1));
	}

	// =========================================================================
	// 2. FlatParserDfaBuilder lifecycle, miss/rebuild/disable, quiescence,
	//    truncation, guard cap/dedup, class overflow, and encodeTarget branches
	// =========================================================================

	@Test
	public void testFlatParserDfaBuilderLifecycleGuardsAndEncodeBranches() {
		// 2a. Build an ATN with 4 decisions: 0=normal greedy, 1=precedence, 2=nonGreedy, 3=sll
		ATN atn = newParserAtn(2, 300);
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0; atn.addState(d0);
		BlockEndState b0 = new BlockEndState(); b0.ruleIndex = 0; atn.addState(b0);
		d0.endState = b0; b0.startState = d0; atn.defineDecisionState(d0);
		eps(atn.ruleToStartState[0], d0);
		BasicState d0a = new BasicState(); d0a.ruleIndex = 0; atn.addState(d0a);
		eps(d0, d0a); atom(d0a, b0, 1); eps(d0, b0); eps(b0, atn.ruleToStopState[0]);

		// Caller rule 1 calling rule 0 followed by token 20 (SAFE for conflict guards!)
		BasicState call0 = new BasicState(); call0.ruleIndex = 1; atn.addState(call0);
		BasicState fol0 = new BasicState(); fol0.ruleIndex = 1; atn.addState(fol0);
		eps(atn.ruleToStartState[1], call0);
		call0.addTransition(new RuleTransition(atn.ruleToStartState[0], 0, 0, fol0));
		eps(atn.ruleToStopState[0], fol0);
		atom(fol0, atn.ruleToStopState[1], 20);

		// Pre-register 16 distinct BasicStates BEFORE finalizeAtn so structuralEpoch stays current!
		BasicState[] chainStates = new BasicState[FlatParserDfaBuilder.MIN_FLAT_STATES];
		for (int i = 0; i < chainStates.length; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; atn.addState(bs);
			chainStates[i] = bs;
		}

		StarLoopEntryState d1 = new StarLoopEntryState(); d1.ruleIndex = 0; d1.precedenceRuleDecision = true; atn.addState(d1);
		atn.defineDecisionState(d1);
		BasicBlockStartState d2 = new BasicBlockStartState(); d2.ruleIndex = 0; d2.nonGreedy = true; atn.addState(d2);
		atn.defineDecisionState(d2);
		BasicBlockStartState d3 = new BasicBlockStartState(); d3.ruleIndex = 0; d3.sll = true; atn.addState(d3);
		atn.defineDecisionState(d3);
		finalizeAtn(atn);
		atn.getStaticSummary();

		DFA dfa0 = atn.decisionToDFA[0];
		DFA dfaPrec = atn.decisionToDFA[1];
		DFA dfaNg = atn.decisionToDFA[2];
		DFA dfaSll = atn.decisionToDFA[3];

		// Precedence DFA on onWarmMultiHit immediately publishes SKIP!
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfaPrec);
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[1]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(1));

		// Trigger global quiescence + deferred build (only 1 non-terminal state < MIN_FLAT_STATES=2!)
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(d0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa0.addState(new DFAState(dfa0, s0Cfg.clone(true)));
		dfa0.s0.set(s0);
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 10; i++) {
			FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		}
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[0]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(0));
		// While DEFERRED, another hit with unchanged edgeTick returns early; bumping edgeTick + hit wakes deferred!
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		// Add 17 non-terminal states (>= MIN_FLAT_STATES=16) + bump edgeTick -> wakes deferred, warms, builds & publishes!
		DFAState prevNt = s0;
		DFAState s1 = null;
		for (int i = 0; i < FlatParserDfaBuilder.MIN_FLAT_STATES; i++) {
			ATNConfigSet cfg = new ATNConfigSet();
			cfg.add(ATNConfig.create(chainStates[i], 1, PredictionContext.EMPTY_LOCAL));
			DFAState nxt = dfa0.addState(new DFAState(dfa0, cfg.clone(true)));
			prevNt.setTarget(1, nxt);
			if (i == 0) s1 = nxt;
			prevNt = nxt;
		}
		ATNConfigSet accCfg = new ATNConfigSet();
		accCfg.add(ATNConfig.create(b0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sAcc = dfa0.addState(new DFAState(dfa0, accCfg.clone(true)));
		sAcc.setAcceptState(new AcceptStateInfo(1));
		prevNt.setTarget(2, sAcc);
		atn.getOptRegistry().getOrCreateFlatParserState().getOrCreateSlot(0).edgeTick++;
		atn.getOptRegistry().publishFlatTable(0, null);
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS + 10; i++) {
			FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		}
		FlatParserDfaTable published = atn.getOptRegistry().getFlatParserDfa(0);
		assertNotNull(published);
		assertTrue(published != FlatParserDfaTable.SKIP);

		// Drive onFlatMiss through MAX_REBUILDS -> invalidates & eventually disables (STATE_DISABLED + SKIP)!
		for (int r = 0; r < FlatParserDfaBuilder.MAX_REBUILDS; r++) {
			atn.getOptRegistry().publishFlatTable(0, published);
			for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
				FlatParserDfaBuilder.onFlatMiss(atn, dfa0, published);
			}
		}
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[0]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(0));
		// Hit while STATE_DISABLED returns early!
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);

		// onFlatMiss on AOT table when slot == null (creates slot & invalidates AOT table!) vs non-AOT when slot == null!
		ATN aotAtn = newParserAtn(1, 10);
		BasicBlockStartState ad = new BasicBlockStartState(); ad.ruleIndex = 0; aotAtn.addState(ad);
		aotAtn.defineDecisionState(ad);
		finalizeAtn(aotAtn);
		DFA aotDfa = aotAtn.decisionToDFA[0];
		FlatParserDfaTable aotTbl = new FlatParserDfaTable(new byte[12], new short[12], new short[4], 1, 1, 1, false, true);
		FlatParserDfaTable nonAotTbl = new FlatParserDfaTable(new byte[12], new short[12], new short[4], 1, 1, 1, false, false);
		aotAtn.getOptRegistry().publishFlatTable(0, nonAotTbl);
		FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, nonAotTbl); // slot==null && !isAot() -> early return (line 141!)
		aotAtn.getOptRegistry().publishFlatTable(0, aotTbl);
		FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl); // s0 == null -> early return
		DFAState aotS0 = aotDfa.addState(new DFAState(aotDfa, new ATNConfigSet().clone(true)));
		aotDfa.s0.set(aotS0);
		for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
			FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl); // creates slot & invalidates!
		}
		assertNull(aotAtn.getOptRegistry().getFlatParserDfa(0));

		// 2b. buildWithGuards: nonGreedy/sll decisions (line 325), duplicate SLL-conflict target (line 345!),
		//     sllAlt > MAX_GUARD_SLL_ALT (130 -> line 339!), encodeTarget branches (ERROR, predicates, non-readOnly,
		//     unconf > MAX_DIRECT_ALT, conflictInfo == null, localExact, pred > MAX_SLL_CONFLICT_ALT)!
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(atn, dfaNg, s0, 2));
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(atn, dfaSll, s0, 2));
		// Build rich s1 outgoing edges covering all encodeTarget & guard branches
		s1.setTarget(3, ATNSimulator.ERROR);
		DFAState sPred = new DFAState(dfa0, accCfg.clone(true));
		sPred.setAcceptState(new AcceptStateInfo(1));
		sPred.predicates = new DFAState.PredPrediction[0];
		s1.setTarget(4, sPred);
		DFAState sMut = new DFAState(dfa0, new ATNConfigSet());
		sMut.setAcceptState(new AcceptStateInfo(1));
		s1.setTarget(5, sMut);
		DFAState sHighUnconf = new DFAState(dfa0, accCfg.clone(true));
		sHighUnconf.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 5));
		s1.setTarget(6, sHighUnconf);
		// Conflicted SLL target with alt = 130 (> MAX_GUARD_SLL_ALT = 127 -> hits line 339!)
		ATNConfigSet confHigh = new ATNConfigSet();
		confHigh.add(ATNConfig.create(d0a, 130, PredictionContext.EMPTY_LOCAL));
		ATNConfig oHigh = ATNConfig.create(b0, 131, PredictionContext.EMPTY_LOCAL);
		oHigh.setOuterContextDepth(1);
		confHigh.add(oHigh);
		BitSet bsHigh = new BitSet(); bsHigh.set(130); bsHigh.set(131);
		confHigh.setConflictInfo(new ConflictInfo(bsHigh, false));
		DFAState sConfHigh = new DFAState(dfa0, confHigh.clone(true));
		sConfHigh.setAcceptState(new AcceptStateInfo(130));
		s1.setTarget(7, sConfHigh);
		// Duplicate SLL-conflict target on TWO tokens (8 and 9 -> second edge hits probed.put(target, TRUE) != null at line 345!)
		ATNConfigSet confDup = new ATNConfigSet();
		confDup.add(ATNConfig.create(d0a, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfig oDup = ATNConfig.create(b0, 2, PredictionContext.EMPTY_LOCAL);
		oDup.setOuterContextDepth(1);
		confDup.add(oDup);
		BitSet bsDup = new BitSet(); bsDup.set(1); bsDup.set(2);
		confDup.setConflictInfo(new ConflictInfo(bsDup, false));
		DFAState sConfDup = new DFAState(dfa0, confDup.clone(true));
		sConfDup.setAcceptState(new AcceptStateInfo(1));
		s1.setTarget(8, sConfDup);
		s1.setTarget(9, sConfDup);
		// Local-exact conflict target (dipsIntoOuterContext == false, exact == true -> localExact!)
		ATNConfigSet confExact = new ATNConfigSet();
		confExact.add(ATNConfig.create(d0a, 1, PredictionContext.EMPTY_LOCAL));
		confExact.add(ATNConfig.create(b0, 2, PredictionContext.EMPTY_LOCAL));
		confExact.setConflictInfo(new ConflictInfo(bsDup, true));
		DFAState sConfExact = new DFAState(dfa0, confExact.clone(true));
		sConfExact.setAcceptState(new AcceptStateInfo(1));
		s1.setTarget(10, sConfExact);
		// Conflicted SLL target with alt > MAX_SLL_CONFLICT_ALT -> EDGE_BAIL!
		ATNConfigSet confTooBig = new ATNConfigSet();
		confTooBig.add(ATNConfig.create(d0a, 5000, PredictionContext.EMPTY_LOCAL));
		ATNConfig oBig = ATNConfig.create(b0, 5001, PredictionContext.EMPTY_LOCAL);
		oBig.setOuterContextDepth(1);
		confTooBig.add(oBig);
		BitSet bsBig = new BitSet(); bsBig.set(5000); bsBig.set(5001);
		confTooBig.setConflictInfo(new ConflictInfo(bsBig, false));
		DFAState sConfBig = new DFAState(dfa0, confTooBig.clone(true));
		sConfBig.setAcceptState(new AcceptStateInfo(5000));
		s1.setTarget(11, sConfBig);

		FlatParserDfaTable richBuilt = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa0, s0, 2);
		assertNotNull(richBuilt);
		assertTrue(richBuilt.hasSllConflicts);

		// 2c. BFS truncation (> MAX_FLAT_STATES = 512) & MAX_CLASSES (256) overflow -> returns null!
		ATNConfigSet s1Cfg = new ATNConfigSet();
		s1Cfg.add(ATNConfig.create(d0a, 1, PredictionContext.EMPTY_LOCAL));
		DFA truncDfa = new DFA(d0, 0);
		DFAState prev = new DFAState(truncDfa, s0Cfg.clone(true));
		DFAState root = prev;
		for (int i = 0; i < FlatParserDfaBuilder.MAX_FLAT_STATES + 3; i++) {
			DFAState nxt = new DFAState(truncDfa, s1Cfg.clone(true));
			prev.setTarget(1, nxt);
			prev = nxt;
		}
		FlatParserDfaTable truncTbl = FlatParserDfaBuilder.build(atn, truncDfa, root, 2);
		assertNotNull(truncTbl);
		assertEquals(FlatParserDfaBuilder.MAX_FLAT_STATES, truncTbl.numNonTerminal);

		// > 256 distinct equivalence classes -> refineClasses returns -1 -> build returns null!
		DFA wideClassDfa = new DFA(d0, 0);
		DFAState wc0 = new DFAState(wideClassDfa, s0Cfg.clone(true));
		DFAState wc1 = new DFAState(wideClassDfa, s1Cfg.clone(true));
		wc0.setTarget(1, wc1);
		for (int tok = 1; tok <= 260; tok++) {
			DFAState a = new DFAState(wideClassDfa, accCfg.clone(true));
			a.setAcceptState(new AcceptStateInfo(tok));
			wc1.setTarget(tok, a);
		}
		assertNull(FlatParserDfaBuilder.build(atn, wideClassDfa, wc0, 2));
		// maxTok > MAX_SUPPORTED_TOKEN_TYPE -> returns null!
		ATN hugeTokAtn = newParserAtn(1, FlatParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE + 10);
		assertNull(FlatParserDfaBuilder.build(hugeTokAtn, wideClassDfa, wc0, 2));
	}

	// =========================================================================
	// 3. StaticParserDfaDecoder validation, precedence, RLE & 16 MiB bomb guard
	// =========================================================================

	private static final class PBuf {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();

		void raw(int b) { out.write(b & 0xFF); }

		void uInt(int v) {
			long u = v & 0xFFFFFFFFL;
			while ((u & ~0x7FL) != 0L) {
				out.write((int) ((u & 0x7FL) | 0x80L));
				u >>>= 7;
			}
			out.write((int) u);
		}

		void sInt(int v) { uInt((v << 1) ^ (v >> 31)); }

		void rleBytesRun(int count, int val) { uInt((count - 1) << 1); raw(val); }

		void rleBytesLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) raw(v);
		}

		void rleShortsRun(int count, int val) { uInt((count - 1) << 1); sInt(val); }

		void rleShortsLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) sInt(v);
		}

		StaticParserDfaSupport.BlobSource toSource() {
			final String b64 = Base64.getEncoder().encodeToString(out.toByteArray());
			return new StaticParserDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return b64; }
			};
		}
	}

	private static void writeFlatTable(PBuf b, int alphaLen, int numNonTerm, int numClasses,
									   int classShift, int hasConflicts, boolean litBytes, boolean litShorts) {
		b.uInt(numNonTerm);
		b.uInt(numClasses);
		b.uInt(classShift);
		b.raw(hasConflicts);
		if (litBytes) {
			int[] lb = new int[alphaLen];
			b.rleBytesLit(lb);
		}
		else {
			b.rleBytesRun(alphaLen, 0);
		}
		if (litShorts) {
			int[] ls = new int[alphaLen];
			Arrays.fill(ls, FlatParserDfaTable.EDGE_BAIL);
			ls[0] = -2;
			b.rleShortsLit(ls);
		}
		else {
			b.rleShortsRun(alphaLen, -2);
		}
		b.rleShortsRun(numNonTerm * (1 << classShift), -2);
	}

	@Test
	public void testStaticParserDfaDecoderAllValidationBranchesAndBombGuard() {
		// ATN with decision 0 = non-precedence (2 alts), decision 1 = precedence StarLoopEntry (2 alts)
		ATN atn = newParserAtn(1, 4);
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0; atn.addState(d0);
		BlockEndState b0 = new BlockEndState(); b0.ruleIndex = 0; atn.addState(b0);
		d0.endState = b0; b0.startState = d0; atn.defineDecisionState(d0);
		atom(d0, b0, 1); atom(d0, b0, 2);

		StarLoopEntryState d1 = new StarLoopEntryState(); d1.ruleIndex = 0; d1.precedenceRuleDecision = true; atn.addState(d1);
		atn.defineDecisionState(d1);
		BasicState s1 = new BasicState(); s1.ruleIndex = 0; atn.addState(s1);
		BasicState s2 = new BasicState(); s2.ruleIndex = 0; atn.addState(s2);
		eps(d1, s1); eps(d1, s2);
		finalizeAtn(atn);
		int alphaLen = atn.maxTokenType + 2; // 6

		// 3a. Valid bundle with BOTH non-precedence (litBytes + litShorts) AND precedence entry!
		PBuf ok = new PBuf();
		ok.raw('A'); ok.raw('P'); ok.raw(1);
		ok.uInt(4); ok.uInt(2);
		ok.uInt(1); // numNonPrec = 1
		ok.uInt(0); // d = 0
		writeFlatTable(ok, alphaLen, 1, 1, 0, 0, true, true);
		ok.uInt(1); // numPrec = 1
		ok.uInt(1); // d = 1
		ok.uInt(2); // numCutoffs = 2
		ok.sInt(5); ok.sInt(2); // strictly descending cutoffs!
		ok.uInt(1); // tableCount = 1
		ok.uInt(1); ok.uInt(1); ok.uInt(0); // bucketToTable[0..2]
		writeFlatTable(ok, alphaLen, 1, 1, 0, 1, false, false);
		StaticParserDfaDecoder.DecodedParserBundle bundle = StaticParserDfaDecoder.decode(atn, ok.toSource());
		assertNotNull(bundle);
		assertNotNull(bundle.nonPrecTables[0]);
		assertNotNull(bundle.precedenceEntries[1]);

		// 3b. Header / non-prec / prec rejections
		PBuf badHdr = new PBuf(); badHdr.raw('A'); badHdr.raw('P'); badHdr.raw(1); badHdr.uInt(99); badHdr.uInt(2);
		assertNull(StaticParserDfaDecoder.decode(atn, badHdr.toSource())); // maxTok mismatch
		PBuf badDecCnt = new PBuf(); badDecCnt.raw('A'); badDecCnt.raw('P'); badDecCnt.raw(1); badDecCnt.uInt(4); badDecCnt.uInt(9);
		assertNull(StaticParserDfaDecoder.decode(atn, badDecCnt.toSource())); // decCount mismatch
		PBuf badNumNp = new PBuf(); badNumNp.raw('A'); badNumNp.raw('P'); badNumNp.raw(1); badNumNp.uInt(4); badNumNp.uInt(2); badNumNp.uInt(5);
		assertNull(StaticParserDfaDecoder.decode(atn, badNumNp.toSource())); // numNonPrec > decCount

		// Duplicate decision id in nonPrec, and prec decision id listed under nonPrec!
		PBuf dupNp = new PBuf(); dupNp.raw('A'); dupNp.raw('P'); dupNp.raw(1); dupNp.uInt(4); dupNp.uInt(2); dupNp.uInt(2);
		dupNp.uInt(0); writeFlatTable(dupNp, alphaLen, 1, 1, 0, 0, false, false);
		dupNp.uInt(0); writeFlatTable(dupNp, alphaLen, 1, 1, 0, 0, false, false);
		assertNull(StaticParserDfaDecoder.decode(atn, dupNp.toSource()));

		PBuf precInNp = new PBuf(); precInNp.raw('A'); precInNp.raw('P'); precInNp.raw(1); precInNp.uInt(4); precInNp.uInt(2); precInNp.uInt(1);
		precInNp.uInt(1); writeFlatTable(precInNp, alphaLen, 1, 1, 0, 0, false, false);
		assertNull(StaticParserDfaDecoder.decode(atn, precInNp.toSource()));

		// Precedence rejections: numPrec > decCount, non-prec decision in numPrec, non-descending cutoffs, invalid bucket idx, invalid tableCount, trailing byte
		PBuf nonPrecInPrec = new PBuf(); nonPrecInPrec.raw('A'); nonPrecInPrec.raw('P'); nonPrecInPrec.raw(1);
		nonPrecInPrec.uInt(4); nonPrecInPrec.uInt(2); nonPrecInPrec.uInt(0); nonPrecInPrec.uInt(1);
		nonPrecInPrec.uInt(0); nonPrecInPrec.uInt(1); nonPrecInPrec.sInt(3); nonPrecInPrec.uInt(1); nonPrecInPrec.uInt(1); nonPrecInPrec.uInt(0);
		assertNull(StaticParserDfaDecoder.decode(atn, nonPrecInPrec.toSource()));

		PBuf badCutoffs = new PBuf(); badCutoffs.raw('A'); badCutoffs.raw('P'); badCutoffs.raw(1);
		badCutoffs.uInt(4); badCutoffs.uInt(2); badCutoffs.uInt(0); badCutoffs.uInt(1);
		badCutoffs.uInt(1); badCutoffs.uInt(2); badCutoffs.sInt(2); badCutoffs.sInt(5); // ascending -> invalid!
		assertNull(StaticParserDfaDecoder.decode(atn, badCutoffs.toSource()));

		PBuf badBucket = new PBuf(); badBucket.raw('A'); badBucket.raw('P'); badBucket.raw(1);
		badBucket.uInt(4); badBucket.uInt(2); badBucket.uInt(0); badBucket.uInt(1);
		badBucket.uInt(1); badBucket.uInt(1); badBucket.sInt(2); badBucket.uInt(1); badBucket.uInt(9); badBucket.uInt(0);
		assertNull(StaticParserDfaDecoder.decode(atn, badBucket.toSource()));

		PBuf badTblCnt = new PBuf(); badTblCnt.raw('A'); badTblCnt.raw('P'); badTblCnt.raw(1);
		badTblCnt.uInt(4); badTblCnt.uInt(2); badTblCnt.uInt(0); badTblCnt.uInt(1);
		badTblCnt.uInt(1); badTblCnt.uInt(1); badTblCnt.sInt(2); badTblCnt.uInt(0); // tableCount == 0
		assertNull(StaticParserDfaDecoder.decode(atn, badTblCnt.toSource()));

		// Invalid flat table params: numNonTerm > MAX_FLAT_STATES, classShift > 8, hasConflicts == 2, RLE byte >= numClasses, RLE lit count > remaining
		int[][] badParams = new int[][] {
			{ 0, 1, 0, 0 }, { 600, 1, 0, 0 }, { 1, 0, 0, 0 }, { 1, 2, 0, 0 }, { 1, 1, 9, 0 }, { 1, 1, 0, 2 }
		};
		for (int[] bp : badParams) {
			PBuf b = new PBuf(); b.raw('A'); b.raw('P'); b.raw(1); b.uInt(4); b.uInt(2); b.uInt(1); b.uInt(0);
			b.uInt(bp[0]); b.uInt(bp[1]); b.uInt(bp[2]); b.raw(bp[3]);
			assertNull(StaticParserDfaDecoder.decode(atn, b.toSource()));
		}
		// RLE byte value >= numClasses & RLE count overflow
		PBuf badRleByte = new PBuf(); badRleByte.raw('A'); badRleByte.raw('P'); badRleByte.raw(1);
		badRleByte.uInt(4); badRleByte.uInt(2); badRleByte.uInt(1); badRleByte.uInt(0);
		badRleByte.uInt(1); badRleByte.uInt(1); badRleByte.uInt(0); badRleByte.raw(0);
		badRleByte.rleBytesRun(alphaLen, 5); // v=5 >= numClasses=1
		assertNull(StaticParserDfaDecoder.decode(atn, badRleByte.toSource()));

		PBuf badRleLitByte = new PBuf(); badRleLitByte.raw('A'); badRleLitByte.raw('P'); badRleLitByte.raw(1);
		badRleLitByte.uInt(4); badRleLitByte.uInt(2); badRleLitByte.uInt(1); badRleLitByte.uInt(0);
		badRleLitByte.uInt(1); badRleLitByte.uInt(1); badRleLitByte.uInt(0); badRleLitByte.raw(0);
		badRleLitByte.rleBytesLit(0, 5, 0, 0, 0, 0); // lit v=5 >= numClasses=1
		assertNull(StaticParserDfaDecoder.decode(atn, badRleLitByte.toSource()));

		// 3c. 16 MiB decompression-bomb guard (line 351!) with a TINY RLE blob!
		//     70 non-prec decisions x (numNonTerm=512, classShift=8 -> 262 KiB each -> 18.3 MiB > 16 MiB)!
		ATN bombAtn = newParserAtn(1, 4);
		for (int i = 0; i < 70; i++) {
			BasicBlockStartState d = new BasicBlockStartState(); d.ruleIndex = 0; bombAtn.addState(d);
			BlockEndState be = new BlockEndState(); be.ruleIndex = 0; bombAtn.addState(be);
			d.endState = be; be.startState = d; bombAtn.defineDecisionState(d);
			atom(d, be, 1); atom(d, be, 2);
		}
		finalizeAtn(bombAtn);
		PBuf bomb = new PBuf();
		bomb.raw('A'); bomb.raw('P'); bomb.raw(1);
		bomb.uInt(4); bomb.uInt(70);
		bomb.uInt(70); // numNonPrec = 70
		for (int i = 0; i < 70; i++) {
			bomb.uInt(i);
			writeFlatTable(bomb, 6, 512, 256, 8, 0, false, false);
		}
		bomb.uInt(0); // numPrec = 0
		assertNull("Expected 16 MiB decompression-bomb guard to reject",
			StaticParserDfaDecoder.decode(bombAtn, bomb.toSource()));
	}
}
