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

import java.util.Arrays;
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
 * {@link ContextFollowAnalyzer}, {@link FlatParserDfaBuilder}, and
 * {@link MultiHopContextGuard} ({@link StaticParserDfaDecoder} coverage is in
 * {@link TestCovAtnStaticParserDfaDecoderIter4}).
 */
public class TestCovAtnContextFollowFlatBuilderAndDecoderIter4 {

	static ATN newParserAtn(int nRules, int maxTok) {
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

	static void finalizeAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		ATNDeserializationOptimizer.identifyTailCalls(atn);
	}

	static <T extends ATNState> T addState(ATN atn, T st, int ruleIndex) {
		st.ruleIndex = ruleIndex;
		atn.addState(st);
		return st;
	}

	static BasicState addBasic(ATN atn, int ruleIndex) {
		return addState(atn, new BasicState(), ruleIndex);
	}

	static BasicBlockStartState addBlock(ATN atn, int ruleIndex) {
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), ruleIndex);
		BlockEndState be = addState(atn, new BlockEndState(), ruleIndex);
		dec.endState = be;
		be.startState = dec;
		atn.defineDecisionState(dec);
		return dec;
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
		int nRules = 23;
		ATN atn = newParserAtn(nRules, 16);

		// Rule 21: nullable helper with PredicateTransition (makes hasPred=true!)
		BasicBlockStartState hDec = addBlock(atn, 21);
		BasicState hMid = addBasic(atn, 21);
		eps(atn.ruleToStartState[21], hDec);
		hDec.addTransition(new PredicateTransition(hMid, 21, 0, false));
		atom(hMid, hDec.endState, 8);
		eps(hDec, hDec.endState);
		eps(hDec.endState, atn.ruleToStopState[21]);

		// Rule 0: Decision 1 (main target): 6 local-win alts (tokens 1..6) + exit alt 7 (epsilon -> stop0)
		BasicBlockStartState dMain = addBlock(atn, 0);
		eps(atn.ruleToStartState[0], dMain);
		for (int tok = 1; tok <= 6; tok++) {
			BasicState a = addBasic(atn, 0);
			eps(dMain, a);
			atom(a, dMain.endState, tok);
		}
		eps(dMain, dMain.endState);
		eps(dMain.endState, atn.ruleToStopState[0]);

		// Ineligible decisions on Rule 0: nonGreedy, sll, precedence StarLoopEntry, 1-alt, and mixed transitions
		BasicBlockStartState dNg = addBlock(atn, 0);
		dNg.nonGreedy = true;
		atom(dNg, dNg.endState, 1);
		atom(dNg, dNg.endState, 2);

		BasicBlockStartState dSll = addBlock(atn, 0);
		dSll.sll = true;
		atom(dSll, dSll.endState, 1);
		atom(dSll, dSll.endState, 2);

		StarLoopEntryState dPrec = addState(atn, new StarLoopEntryState(), 0);
		dPrec.precedenceRuleDecision = true;
		atn.defineDecisionState(dPrec);
		eps(dPrec, addBasic(atn, 0));
		eps(dPrec, addBasic(atn, 0));

		BasicBlockStartState dOne = addBlock(atn, 0);
		atom(dOne, dOne.endState, 1);

		BasicBlockStartState dMixedEps = addBlock(atn, 0);
		dMixedEps.addTransition(new PredicateTransition(dMixedEps.endState, 0, 1, false));
		dMixedEps.addTransition(new RuleTransition(atn.ruleToStartState[21], 21, 0, dMixedEps.endState));
		eps(dMixedEps.endState, atn.ruleToStopState[0]);

		BasicBlockStartState dMixedAtom = addBlock(atn, 0);
		dMixedAtom.addTransition(new AtomTransition(dMixedAtom.endState, 9));
		dMixedAtom.addTransition(new AtomTransition(dMixedAtom.endState, 11));
		eps(dMixedAtom.endState, atn.ruleToStopState[0]);

		// Chain rules 1..18 calling previous rule as tail call (rule 18 -> 17 -> ... -> 1 -> 0)
		int[] tailInvStates = new int[19];
		for (int r = 1; r <= 18; r++) {
			BasicState callSt = addBasic(atn, r);
			BasicState folSt = addBasic(atn, r);
			eps(atn.ruleToStartState[r], callSt);
			callSt.addTransition(new RuleTransition(atn.ruleToStartState[r - 1], r - 1, 0, folSt));
			eps(atn.ruleToStopState[r - 1], folSt);
			eps(folSt, atn.ruleToStopState[r]);
			tailInvStates[r] = callSt.stateNumber;
		}
		// Rule 22 (non-tail pass-through): calls r18 then nullable r21 -> stop
		BasicState passCall = addBasic(atn, 22);
		BasicState passFol = addBasic(atn, 22);
		BasicState passAfter = addBasic(atn, 22);
		eps(atn.ruleToStartState[22], passCall);
		passCall.addTransition(new RuleTransition(atn.ruleToStartState[18], 18, 0, passFol));
		eps(atn.ruleToStopState[18], passFol);
		passFol.addTransition(new RuleTransition(atn.ruleToStartState[21], 21, 0, passAfter));
		eps(atn.ruleToStopState[21], passAfter);
		eps(passAfter, atn.ruleToStopState[22]);

		// Rule 19 (SAFE caller): calls r22 followed by token 10
		BasicState safeCall = addBasic(atn, 19);
		BasicState safeFol = addBasic(atn, 19);
		eps(atn.ruleToStartState[19], safeCall);
		safeCall.addTransition(new RuleTransition(atn.ruleToStartState[22], 22, 0, safeFol));
		eps(atn.ruleToStopState[22], safeFol);
		atom(safeFol, atn.ruleToStopState[19], 10);

		// Rule 20 (DANGER caller): calls r22 followed by tokens 1..6
		BasicState dangerCall = addBasic(atn, 20);
		BasicBlockStartState dangerFol = addBlock(atn, 20);
		eps(atn.ruleToStartState[20], dangerCall);
		dangerCall.addTransition(new RuleTransition(atn.ruleToStartState[22], 22, 0, dangerFol));
		eps(atn.ruleToStopState[22], dangerFol);
		for (int tok = 1; tok <= 6; tok++) {
			BasicState dt = addBasic(atn, 20);
			eps(dangerFol, dt);
			atom(dt, dangerFol.endState, tok);
		}
		eps(dangerFol.endState, atn.ruleToStopState[20]);

		finalizeAtn(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ParserATNSimulator sim = newSim(atn);
		sim.setPredictionMode(PredictionMode.LL);

		// 1a. Probe guard checks
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, null, 1));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, ParserRuleContext.EMPTY, 1));
		sim.setPredictionMode(PredictionMode.LL);
		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, ParserRuleContext.EMPTY, 1));
		sim.reportAmbiguities = false;

		// 1b. Ineligible & mixed decisions
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		assertNotNull(cft);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dNg.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dSll.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dPrec.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, dOne.decision));
		assertNotNull(cft.computeDecision(atn, summary, dMixedEps.decision));
		assertNotNull(cft.computeDecision(atn, summary, dMixedAtom.decision));

		// 1c. Main decision builds BOTH 1-hop entries AND 6 EF7 multi-hop guards
		ContextFollowAnalyzer.DecisionTable dtMain = cft.computeDecision(atn, summary, dMain.decision);
		assertNotNull(dtMain);
		assertSame(dtMain, cft.computeDecision(atn, summary, dMain.decision));
		for (int tok = 1; tok <= 6; tok++) {
			MultiHopContextGuard g = dtMain.getMultiHopGuard(tok);
			assertNotNull("Expected EF7 guard for tok " + tok, g);
			assertEquals(tok, g.localAlt);
		}
		assertNull(dtMain.getMultiHopGuard(15));

		// 1d. Probe with SAFE / DANGER / tail-call / hop-limit paths
		ParserRuleContext safePass = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, safeCall.stateNumber), passCall.stateNumber);
		ParserRuleContext safeChain = safePass;
		for (int r = 18; r >= 1; r--) {
			safeChain = new ParserRuleContext(safeChain, tailInvStates[r]);
		}
		for (int tok = 1; tok <= 6; tok++) {
			assertEquals(tok, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, tok));
		}
		sim.optimize_tail_calls = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, 1));
		assertEquals(1, ContextFollowAnalyzer.probe(sim, dMain.decision, safePass, 1));
		ParserRuleContext dangerCtx = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, dangerCall.stateNumber), passCall.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, dangerCtx, 1));
		sim.tail_call_preserves_sll = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, dtMain.getMultiHopGuard(1).eval(sim, cft.invokingReturnStates, safePass));
		sim.tail_call_preserves_sll = true;
		sim.optimize_tail_calls = true;

		// 1e. skipTailCallsSafe & MultiHopContextGuard.eval edge cases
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

		// 1f. MultiHopContextGuard.buildForToken with EOF and OOB ruleIdx
		StaticLL1Analyzer ll1 = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);
		assertNull(MultiHopContextGuard.buildForToken(summary, ll1, ci, -1, 1, 1));
		assertNotNull(MultiHopContextGuard.buildForToken(summary, ll1, ci, 0, 1, Token.EOF));

		// 1g. Stale structuralEpoch on computeDecision & probe
		ATNStaticSummary staleSummary = summary;
		atn.invalidateClosureTables();
		ContextFollowAnalyzer.ContextFollowTable staleCft = ContextFollowAnalyzer.createLazyTable(atn, staleSummary);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, staleCft.computeDecision(atn, staleSummary, dMain.decision));
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, dMain.decision, safeChain, 1));
	}

	// =========================================================================
	// 2. FlatParserDfaBuilder lifecycle, miss/rebuild/disable, quiescence,
	//    truncation, guard cap/dedup, class overflow, and encodeTarget branches
	// =========================================================================

	@Test
	public void testFlatParserDfaBuilderLifecycleGuardsAndEncodeBranches() {
		ATN atn = newParserAtn(2, 300);
		BasicBlockStartState d0 = addBlock(atn, 0);
		BlockEndState b0 = d0.endState;
		eps(atn.ruleToStartState[0], d0);
		BasicState d0a = addBasic(atn, 0);
		eps(d0, d0a);
		atom(d0a, b0, 1);
		eps(d0, b0);
		eps(b0, atn.ruleToStopState[0]);

		BasicState call0 = addBasic(atn, 1);
		BasicState fol0 = addBasic(atn, 1);
		eps(atn.ruleToStartState[1], call0);
		call0.addTransition(new RuleTransition(atn.ruleToStartState[0], 0, 0, fol0));
		eps(atn.ruleToStopState[0], fol0);
		atom(fol0, atn.ruleToStopState[1], 20);

		BasicState[] chainStates = new BasicState[FlatParserDfaBuilder.MIN_FLAT_STATES];
		for (int i = 0; i < chainStates.length; i++) {
			chainStates[i] = addBasic(atn, 0);
		}

		StarLoopEntryState d1 = addState(atn, new StarLoopEntryState(), 0);
		d1.precedenceRuleDecision = true;
		atn.defineDecisionState(d1);
		BasicBlockStartState d2 = addState(atn, new BasicBlockStartState(), 0);
		d2.nonGreedy = true;
		atn.defineDecisionState(d2);
		BasicBlockStartState d3 = addState(atn, new BasicBlockStartState(), 0);
		d3.sll = true;
		atn.defineDecisionState(d3);
		finalizeAtn(atn);
		atn.getStaticSummary();

		DFA dfa0 = atn.decisionToDFA[0];
		DFA dfaPrec = atn.decisionToDFA[1];
		DFA dfaNg = atn.decisionToDFA[2];
		DFA dfaSll = atn.decisionToDFA[3];

		FlatParserDfaBuilder.onWarmMultiHit(atn, dfaPrec);
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[1]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(1));

		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(d0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa0.addState(new DFAState(dfa0, s0Cfg.clone(true)));
		dfa0.s0.set(s0);
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 10; i++) {
			FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		}
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[0]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(0));
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);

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

		for (int r = 0; r < FlatParserDfaBuilder.MAX_REBUILDS; r++) {
			atn.getOptRegistry().publishFlatTable(0, published);
			for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
				FlatParserDfaBuilder.onFlatMiss(atn, dfa0, published);
			}
		}
		assertSame(FlatParserDfaTable.SKIP, atn.getOptRegistry().flatTables[0]);
		assertNull(atn.getOptRegistry().getFlatParserDfa(0));
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);

		ATN aotAtn = newParserAtn(1, 10);
		BasicBlockStartState ad = addState(aotAtn, new BasicBlockStartState(), 0);
		aotAtn.defineDecisionState(ad);
		finalizeAtn(aotAtn);
		DFA aotDfa = aotAtn.decisionToDFA[0];
		FlatParserDfaTable aotTbl = new FlatParserDfaTable(new byte[12], new short[12], new short[4], 1, 1, 1, false, true);
		FlatParserDfaTable nonAotTbl = new FlatParserDfaTable(new byte[12], new short[12], new short[4], 1, 1, 1, false, false);
		aotAtn.getOptRegistry().publishFlatTable(0, nonAotTbl);
		FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, nonAotTbl);
		aotAtn.getOptRegistry().publishFlatTable(0, aotTbl);
		FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl);
		DFAState aotS0 = aotDfa.addState(new DFAState(aotDfa, new ATNConfigSet().clone(true)));
		aotDfa.s0.set(aotS0);
		for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
			FlatParserDfaBuilder.onFlatMiss(aotAtn, aotDfa, aotTbl);
		}
		assertNull(aotAtn.getOptRegistry().getFlatParserDfa(0));

		// 2b. buildWithGuards & encodeTarget branches
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(atn, dfaNg, s0, 2));
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(atn, dfaSll, s0, 2));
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
		ATNConfigSet confHigh = new ATNConfigSet();
		confHigh.add(ATNConfig.create(d0a, 130, PredictionContext.EMPTY_LOCAL));
		ATNConfig oHigh = ATNConfig.create(b0, 131, PredictionContext.EMPTY_LOCAL);
		oHigh.setOuterContextDepth(1);
		confHigh.add(oHigh);
		BitSet bsHigh = new BitSet();
		bsHigh.set(130);
		bsHigh.set(131);
		confHigh.setConflictInfo(new ConflictInfo(bsHigh, false));
		DFAState sConfHigh = new DFAState(dfa0, confHigh.clone(true));
		sConfHigh.setAcceptState(new AcceptStateInfo(130));
		s1.setTarget(7, sConfHigh);

		ATNConfigSet confDup = new ATNConfigSet();
		confDup.add(ATNConfig.create(d0a, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfig oDup = ATNConfig.create(b0, 2, PredictionContext.EMPTY_LOCAL);
		oDup.setOuterContextDepth(1);
		confDup.add(oDup);
		BitSet bsDup = new BitSet();
		bsDup.set(1);
		bsDup.set(2);
		confDup.setConflictInfo(new ConflictInfo(bsDup, false));
		DFAState sConfDup = new DFAState(dfa0, confDup.clone(true));
		sConfDup.setAcceptState(new AcceptStateInfo(1));
		s1.setTarget(8, sConfDup);
		s1.setTarget(9, sConfDup);

		ATNConfigSet confExact = new ATNConfigSet();
		confExact.add(ATNConfig.create(d0a, 1, PredictionContext.EMPTY_LOCAL));
		confExact.add(ATNConfig.create(b0, 2, PredictionContext.EMPTY_LOCAL));
		confExact.setConflictInfo(new ConflictInfo(bsDup, true));
		DFAState sConfExact = new DFAState(dfa0, confExact.clone(true));
		sConfExact.setAcceptState(new AcceptStateInfo(1));
		s1.setTarget(10, sConfExact);

		ATNConfigSet confTooBig = new ATNConfigSet();
		confTooBig.add(ATNConfig.create(d0a, 5000, PredictionContext.EMPTY_LOCAL));
		ATNConfig oBig = ATNConfig.create(b0, 5001, PredictionContext.EMPTY_LOCAL);
		oBig.setOuterContextDepth(1);
		confTooBig.add(oBig);
		BitSet bsBig = new BitSet();
		bsBig.set(5000);
		bsBig.set(5001);
		confTooBig.setConflictInfo(new ConflictInfo(bsBig, false));
		DFAState sConfBig = new DFAState(dfa0, confTooBig.clone(true));
		sConfBig.setAcceptState(new AcceptStateInfo(5000));
		s1.setTarget(11, sConfBig);

		FlatParserDfaTable richBuilt = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa0, s0, 2);
		assertNotNull(richBuilt);
		assertTrue(richBuilt.hasSllConflicts);

		// 2c. BFS truncation (> MAX_FLAT_STATES = 512) & MAX_CLASSES (256) overflow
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
		ATN hugeTokAtn = newParserAtn(1, FlatParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE + 10);
		assertNull(FlatParserDfaBuilder.build(hugeTokAtn, wideClassDfa, wc0, 2));
	}

	@Test
	public void testFlatParserBuilderRaceHooksAndContextFollowRemainingBranches() throws Exception {
		// 1. FlatParserDfaBuilder.tryBuildAndPublish deterministic hooks (L199, L216, L218 x2, L227 x2)
		ATN atn = newParserAtn(1, 300);
		BasicBlockStartState d0 = addBlock(atn, 0);
		BlockEndState b0 = d0.endState;
		eps(atn.ruleToStartState[0], d0);
		atom(d0, b0, 1);
		atom(d0, b0, 2);
		eps(b0, atn.ruleToStopState[0]);
		BasicState[] extraStates = new BasicState[FlatParserDfaBuilder.MIN_FLAT_STATES + 2];
		for (int i = 0; i < extraStates.length; i++) {
			extraStates[i] = addBasic(atn, 0);
		}
		finalizeAtn(atn);
		final DFA dfa = atn.decisionToDFA[0];
		final AtnOptRegistry reg = atn.getOptRegistry();
		final FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
		Class<?>[] tryBuildSig = new Class<?>[] {
			AtnOptRegistry.class, FlatParserDfaTable.DecisionSlot.class, DFA.class, int.class, int.class
		};

		final int stateWarming = 0;
		final int stateDisabled = 3;
		FlatParserDfaTable prePub = new FlatParserDfaTable(new byte[302], new short[302], new short[4], 1, 1, 1, false, false);
		reg.publishFlatTable(0, prePub);
		slot.buildState = stateWarming;
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertSame(prePub, reg.getFlatParserDfa(0));
		reg.publishFlatTable(0, null);

		final Runnable[] hookAction = new Runnable[] { null };
		final org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState> emptyDeg =
			new org.antlr.v4.runtime.dfa.EmptyEdgeMap<DFAState>(Token.EOF, 300);
		org.antlr.v4.runtime.dfa.AbstractEdgeMap<DFAState> hookMap =
			new org.antlr.v4.runtime.dfa.AbstractEdgeMap<DFAState>(Token.EOF, 300) {
				@Override public int size() { return 0; }
				@Override public boolean isEmpty() {
					Runnable r = hookAction[0];
					if (r != null) {
						hookAction[0] = null;
						r.run();
					}
					return true;
				}
				@Override public boolean containsKey(int key) { return false; }
				@Override public DFAState get(int key) { return null; }
				@Override public org.antlr.v4.runtime.dfa.AbstractEdgeMap<DFAState> put(int key, DFAState value) { return emptyDeg.put(key, value); }
				@Override public org.antlr.v4.runtime.dfa.AbstractEdgeMap<DFAState> remove(int key) { return this; }
				@Override public org.antlr.v4.runtime.dfa.AbstractEdgeMap<DFAState> clear() { return this; }
				@Override public java.util.Map<Integer, DFAState> toMap() { return java.util.Collections.emptyMap(); }
				@Override public java.util.Set<java.util.Map.Entry<Integer, DFAState>> entrySet() { return java.util.Collections.emptySet(); }
			};
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(d0, 1, PredictionContext.EMPTY_LOCAL));
		final DFAState s0 = new DFAState(dfa, s0Cfg.clone(true));
		ReflectTestSupport.setField(s0, "edges", hookMap);
		final DFAState otherS0 = new DFAState(dfa, s0Cfg.clone(true));

		dfa.s0.set(s0);
		slot.buildState = stateWarming;
		hookAction[0] = new Runnable() {
			@Override public void run() {
				dfa.clear();
				slot.clearGen--;
				slot.buildState = 1;
			}
		};
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertEquals(stateWarming, slot.buildState);

		dfa.s0.set(s0);
		slot.buildState = stateWarming;
		hookAction[0] = new Runnable() {
			@Override public void run() {
				slot.edgeTick++;
			}
		};
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertEquals(stateWarming, slot.buildState);

		final DFAState s0Chain = new DFAState(dfa, s0Cfg.clone(true));
		DFAState prev = s0Chain;
		for (int i = 0; i < FlatParserDfaBuilder.MIN_FLAT_STATES; i++) {
			ATNConfigSet c = new ATNConfigSet();
			c.add(ATNConfig.create(extraStates[i], 1, PredictionContext.EMPTY_LOCAL));
			DFAState nxt = new DFAState(dfa, c.clone(true));
			prev.setTarget(1, nxt);
			prev = nxt;
		}
		ReflectTestSupport.setField(prev, "edges", hookMap);

		dfa.s0.set(s0Chain);
		slot.buildState = stateWarming;
		hookAction[0] = new Runnable() {
			@Override public void run() {
				slot.buildState = stateDisabled;
			}
		};
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertEquals(stateDisabled, slot.buildState);

		dfa.s0.set(s0Chain);
		slot.buildState = stateWarming;
		hookAction[0] = new Runnable() {
			@Override public void run() {
				dfa.clear();
				slot.clearGen--;
				slot.buildState = 1;
			}
		};
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertNull(reg.getFlatParserDfa(0));

		dfa.s0.set(s0Chain);
		slot.buildState = stateWarming;
		hookAction[0] = new Runnable() {
			@Override public void run() {
				dfa.s0.set(otherS0);
			}
		};
		ReflectTestSupport.invokeStatic(FlatParserDfaBuilder.class, "tryBuildAndPublish", tryBuildSig, reg, slot, dfa, 0, slot.edgeTick);
		assertNull(reg.getFlatParserDfa(0));

		// 2. buildWithGuards non-DecisionState & classSize cap at MAX_CLASSES (256)
		BasicState nonDecState = new BasicState();
		nonDecState.atn = atn;
		DFA nonDecDfa = new DFA(nonDecState, 0);
		assertNotNull(FlatParserDfaBuilder.buildWithGuards(atn, nonDecDfa, s0Chain, 2));

		ATNConfigSet accCfg = new ATNConfigSet();
		accCfg.add(ATNConfig.create(b0, 1, PredictionContext.EMPTY_LOCAL));
		DFA capClassDfa = new DFA(d0, 0);
		DFAState cc0 = new DFAState(capClassDfa, s0Cfg.clone(true));
		DFAState cc1 = new DFAState(capClassDfa, s0Cfg.clone(true));
		cc0.setTarget(1, cc1);
		for (int tok = 2; tok <= 201; tok++) {
			DFAState a = new DFAState(capClassDfa, accCfg.clone(true));
			a.setAcceptState(new AcceptStateInfo(tok));
			cc0.setTarget(tok, a);
		}
		for (int tok = 2; tok <= 61; tok++) {
			DFAState a = new DFAState(capClassDfa, accCfg.clone(true));
			a.setAcceptState(new AcceptStateInfo(tok));
			cc1.setTarget(tok, a);
		}
		assertNotNull(FlatParserDfaBuilder.build(atn, capClassDfa, cc0, 2));

		// 3. ContextFollowAnalyzer edge guards: null template, nRules == 0, nAlts > 252, !competingExits
		ATN zeroRuleAtn = new ATN(ATNType.PARSER, 4);
		zeroRuleAtn.ruleToStartState = new RuleStartState[0];
		zeroRuleAtn.ruleToStopState = new RuleStopState[0];
		BasicBlockStartState zDec = addState(zeroRuleAtn, new BasicBlockStartState(), 0);
		zeroRuleAtn.defineDecisionState(zDec);
		ATNStaticSummary noTplSummary = new ATNStaticSummary(
			zeroRuleAtn.structuralEpoch(), 4, 5, 1, 1, 0, 0, 0, 1,
			new ATNState[] { zDec }, new long[0][], new long[0][], new boolean[0], false, null, null);
		ContextFollowAnalyzer.ContextFollowTable cftNullTpl = ContextFollowAnalyzer.createLazyTable(zeroRuleAtn, noTplSummary);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cftNullTpl.computeDecision(zeroRuleAtn, noTplSummary, 0));
		ATNStaticSummary zeroRuleWithTpl = new ATNStaticSummary(
			zeroRuleAtn.structuralEpoch(), 4, 5, 1, 1, 0, 0, 6, 1,
			new ATNState[] { zDec }, new long[0][], new long[0][], new boolean[0], false, new byte[6], null);
		ContextFollowAnalyzer.ContextFollowTable cftZeroRule = ContextFollowAnalyzer.createLazyTable(zeroRuleAtn, zeroRuleWithTpl);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cftZeroRule.computeDecision(zeroRuleAtn, zeroRuleWithTpl, 0));

		ATN wideAltAtn = newParserAtn(1, 4);
		BasicBlockStartState wideDec = addBlock(wideAltAtn, 0);
		eps(wideAltAtn.ruleToStartState[0], wideDec);
		for (int i = 0; i < ATN.MAX_LL1_DENSE_ALT + 1; i++) {
			atom(wideDec, wideDec.endState, 1);
		}
		eps(wideDec.endState, wideAltAtn.ruleToStopState[0]);
		finalizeAtn(wideAltAtn);
		ATNStaticSummary wideSum = wideAltAtn.getStaticSummary();
		assertNotNull(wideSum);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY,
			wideSum.getOrCreateContextFollowTable(wideAltAtn).computeDecision(wideAltAtn, wideSum, 0));

		ATN noCompAtn = newParserAtn(3, 6);
		BasicBlockStartState ncDec = addBlock(noCompAtn, 0);
		BasicState ncA1 = addBasic(noCompAtn, 0);
		BasicState ncA1Tok = addBasic(noCompAtn, 0);
		BasicState ncA2 = addBasic(noCompAtn, 0);
		eps(noCompAtn.ruleToStartState[0], ncDec);
		eps(ncDec, ncA1);
		ncA1.addTransition(new PredicateTransition(ncA1Tok, 0, 0, false));
		atom(ncA1Tok, ncDec.endState, 1);
		eps(ncA1, ncDec.endState);
		eps(ncDec, ncA2);
		atom(ncA2, ncDec.endState, 2);
		eps(ncDec.endState, noCompAtn.ruleToStopState[0]);

		BasicState ncCall = addBasic(noCompAtn, 1);
		BasicState ncFol = addBasic(noCompAtn, 1);
		BasicBlockStartState ncOpt = addBlock(noCompAtn, 1);
		eps(noCompAtn.ruleToStartState[1], ncCall);
		ncCall.addTransition(new RuleTransition(noCompAtn.ruleToStartState[0], 0, 0, ncFol));
		eps(noCompAtn.ruleToStopState[0], ncFol);
		BasicState ncOptA = addBasic(noCompAtn, 1);
		eps(ncFol, ncOpt);
		eps(ncOpt, ncOptA);
		atom(ncOptA, ncOpt.endState, 4);
		eps(ncOpt, ncOpt.endState);
		eps(ncOpt.endState, noCompAtn.ruleToStopState[1]);

		BasicState r2Call = addBasic(noCompAtn, 2);
		BasicState r2Fol = addBasic(noCompAtn, 2);
		eps(noCompAtn.ruleToStartState[2], r2Call);
		r2Call.addTransition(new RuleTransition(noCompAtn.ruleToStartState[1], 1, 0, r2Fol));
		eps(noCompAtn.ruleToStopState[1], r2Fol);
		atom(r2Fol, noCompAtn.ruleToStopState[2], 5);
		finalizeAtn(noCompAtn);
		ATNStaticSummary ncSum = noCompAtn.getStaticSummary();
		assertNotNull(ncSum);
		assertNotNull(ncSum.getOrCreateContextFollowTable(noCompAtn).computeDecision(noCompAtn, ncSum, 0));
	}
}
