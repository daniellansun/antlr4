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
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 high-density branch sweep targeting remaining partial branches
 * across {@link ParserATNSimulator}, {@link PrecedenceLL1Analyzer},
 * {@link StaticLL1Analyzer}, {@link DfaEvictor}, {@link AtnOptRegistry},
 * {@link ContextFollowAnalyzer}, {@link LexerKeywordRuleSim}, and
 * {@link LexerKeywordAnalyzer}.
 */
public class TestCovAtnBranchDensitySweepIter4 {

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

	private static ATN newLexerAtn(int nModes, int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.modeToDFA = new DFA[nModes];
		for (int m = 0; m < nModes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		return atn;
	}

	private static void finalizeAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			DecisionState ds = atn.decisionToState.get(i);
			if (ds != null) {
				atn.decisionToDFA[i] = new DFA(ds, i);
			}
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		ATNDeserializationOptimizer.identifyTailCalls(atn);
	}

	private static final class StubParser extends Parser {
		private final ATN atn;

		StubParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C" }; }
		@Override public String getGrammarFileName() { return "Sweep4.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	// =========================================================================
	// 1. ParserATNSimulator flag matrix (evictorActive, optimize_ll1=false,
	//    always_try_local_context=false, enableDfa=false, sll=true, prec null parser)
	// =========================================================================

	@Test
	public void testParserAtnSimulatorConfigFlagAndPrecedenceBranchMatrix() {
		ATN atn = newParserAtn(2, 6);
		// Decision 0: ambiguous 2-token conflict (alt 1: 1 2, alt 2: 1 2) -> exercises reportAmbiguities + enableDfa=false!
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0; atn.addState(d0);
		BlockEndState b0 = new BlockEndState(); b0.ruleIndex = 0; atn.addState(b0);
		d0.endState = b0; b0.startState = d0; atn.defineDecisionState(d0);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a1b = new BasicState(); a1b.ruleIndex = 0; atn.addState(a1b);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
		BasicState a2b = new BasicState(); a2b.ruleIndex = 0; atn.addState(a2b);
		eps(atn.ruleToStartState[0], d0);
		eps(d0, a1); atom(a1, a1b, 1); atom(a1b, b0, 2);
		eps(d0, a2); atom(a2, a2b, 1); atom(a2b, b0, 2);
		eps(b0, atn.ruleToStopState[0]);

		// Decision 1: SLL decision (ds.sll = true) with 2-token disambiguation!
		BasicBlockStartState d1 = new BasicBlockStartState(); d1.ruleIndex = 0; d1.sll = true; atn.addState(d1);
		BlockEndState b1 = new BlockEndState(); b1.ruleIndex = 0; atn.addState(b1);
		d1.endState = b1; b1.startState = d1; atn.defineDecisionState(d1);
		BasicState s1a = new BasicState(); s1a.ruleIndex = 0; atn.addState(s1a);
		BasicState s1b = new BasicState(); s1b.ruleIndex = 0; atn.addState(s1b);
		BasicState s2a = new BasicState(); s2a.ruleIndex = 0; atn.addState(s2a);
		BasicState s2b = new BasicState(); s2b.ruleIndex = 0; atn.addState(s2b);
		eps(d1, s1a); atom(s1a, s1b, 1); atom(s1b, b1, 2);
		eps(d1, s2a); atom(s2a, s2b, 1); atom(s2b, b1, 3);

		// Decision 2: precedence StarLoopEntryState on rule 1
		atn.ruleToStartState[1].isPrecedenceRule = true;
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 1; sle.precedenceRuleDecision = true; atn.addState(sle);
		StarBlockStartState sbs = new StarBlockStartState(); sbs.ruleIndex = 1; atn.addState(sbs);
		BlockEndState sbe = new BlockEndState(); sbe.ruleIndex = 1; atn.addState(sbe);
		sbs.endState = sbe; sbe.startState = sbs;
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 1; atn.addState(slb);
		LoopEndState le = new LoopEndState(); le.ruleIndex = 1; le.loopBackState = slb; atn.addState(le);
		sle.loopBackState = slb;
		atn.defineDecisionState(sle);
		atn.defineDecisionState(sbs);
		eps(atn.ruleToStartState[1], sle);
		eps(sle, sbs); eps(sle, le);
		BasicState pArm = new BasicState(); pArm.ruleIndex = 1; atn.addState(pArm);
		BasicState pTok = new BasicState(); pTok.ruleIndex = 1; atn.addState(pTok);
		eps(sbs, pArm); pArm.addTransition(new PrecedencePredicateTransition(pTok, 2)); atom(pTok, sbe, 2);
		eps(sbe, slb); eps(slb, sle); eps(le, atn.ruleToStopState[1]); eps(atn.ruleToStopState[1], slb);

		ATNDeserializationOptimizer.markPrecedenceDecisions(atn);
		finalizeAtn(atn);
		DfaEvictor.configureMaxDfaStates(atn, 128, DfaEvictionPolicy.DEFAULT); // sets evictorActive = true (L825!)

		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ts.fill();
		StubParser parser = new StubParser(ts, atn);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);

		// Ambiguous decision under LL & LL_EXACT_AMBIG_DETECTION with reportAmbiguities=true, optimize_ll1=false, always_try_local_context=false!
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		sim.reportAmbiguities = true;
		sim.optimize_ll1 = false;
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 0, ParserRuleContext.EMPTY));
		sim.setPredictionMode(PredictionMode.LL);
		sim.always_try_local_context = false;
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 0, ParserRuleContext.EMPTY));
		sim.always_try_local_context = true;
		sim.optimize_ll1 = true;
		sim.reportAmbiguities = false;
		// SLL decision (decision 1) in LL mode (L741, L904, L926!)
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 1, ParserRuleContext.EMPTY));
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 1, ParserRuleContext.EMPTY)); // warm hit with evictorActive!
		// Precedence decision (decision 2) with optimize_ll1 true & false, plus null-parser sim on non-precedence decision 1!
		ts.seek(1);
		assertEquals(1, sim.adaptivePredict(ts, sle.decision, ParserRuleContext.EMPTY));
		sim.optimize_ll1 = false;
		ts.seek(1);
		assertEquals(1, sim.adaptivePredict(ts, sle.decision, ParserRuleContext.EMPTY));
		sim.optimize_ll1 = true;
		ParserATNSimulator nullSim = new ParserATNSimulator(atn);
		nullSim.optimize_ll1 = false;
		ts.seek(0);
		assertEquals(1, nullSim.adaptivePredict(ts, 1, ParserRuleContext.EMPTY));
	}

	// =========================================================================
	// 2. StaticLL1Analyzer, PrecedenceLL1Analyzer, DfaEvictor, AtnOptRegistry
	// =========================================================================

	@Test
	public void testStaticLl1PrecedenceEvictorAndRegistryBranchSweeps() {
		// 2a. StaticLL1Analyzer budget & seedDenseLl1 & computeStateNextBits guards (L73, L79, L138, L256)
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(0, 1, 1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 0, 1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 1, -1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 1, StaticLL1Analyzer.MAX_STATIC_SUMMARY_TOKEN_TYPE + 1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(100000, 100000, 65000)); // exceeds word budgets (L79!)

		ATN atn = newParserAtn(3, 6);
		// Rule 1: non-nullable (matches tok 1)
		atom(atn.ruleToStartState[1], atn.ruleToStopState[1], 1);
		// Rule 2: empty SetTransition (set.isNil() -> L850!)
		atn.ruleToStartState[2].addTransition(new SetTransition(atn.ruleToStopState[2], new IntervalSet()));
		// Decision 0 in Rule 0: direct RuleTransition to non-nullable rule 1 + direct RuleTransition to bad callee 99
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0; atn.addState(d0);
		BlockEndState b0 = new BlockEndState(); b0.ruleIndex = 0; atn.addState(b0);
		d0.endState = b0; b0.startState = d0; atn.defineDecisionState(d0);
		eps(atn.ruleToStartState[0], d0);
		d0.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, b0));
		eps(atn.ruleToStopState[1], b0);
		d0.addTransition(new RuleTransition(atn.ruleToStartState[1], 99, 0, b0)); // out-of-range callee (L349!)
		eps(b0, atn.ruleToStopState[0]);
		// Decision 1: SLL nullable decision (L430 !ds.sll false branch!)
		BasicBlockStartState dSll = new BasicBlockStartState(); dSll.ruleIndex = 0; dSll.sll = true; atn.addState(dSll);
		BlockEndState bSll = new BlockEndState(); bSll.ruleIndex = 0; atn.addState(bSll);
		dSll.endState = bSll; bSll.startState = dSll; atn.defineDecisionState(dSll);
		BasicState dsA = new BasicState(); dsA.ruleIndex = 0; atn.addState(dsA);
		eps(dSll, dsA); atom(dsA, bSll, 2); eps(dSll, bSll);
		finalizeAtn(atn);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		// StaticLL1Analyzer.seed invalid guards (L138: maxTok >= stride, dense too small, nDecs == 0)
		StaticLL1Analyzer.seed(atn, new byte[2], 2);
		StaticLL1Analyzer.seed(atn, new byte[2], 10);
		StaticLL1Analyzer.seed(newParserAtn(1, 4), new byte[10], 10);
		// computeStateNextBits invalid guards (L256)
		boolean threwNeg = false;
		try {
			StaticLL1Analyzer.computeStateNextBits(sum.statesSnapshot, -1, sum.ruleFirstOver, sum.nullableRules);
		}
		catch (IllegalArgumentException ex) {
			threwNeg = true;
		}
		assertTrue(threwNeg);
		boolean threwHuge = false;
		try {
			StaticLL1Analyzer.computeStateNextBits(sum.statesSnapshot, StaticLL1Analyzer.MAX_STATIC_SUMMARY_TOKEN_TYPE + 1,
				sum.ruleFirstOver, sum.nullableRules);
		}
		catch (IllegalArgumentException ex) {
			threwHuge = true;
		}
		assertTrue(threwHuge);

		// 2b. PrecedenceLL1Analyzer: pure precedence block where BOTH arms match tok 1 (anySeeded == false -> null, L324)
		//     + 0-alt decision in precedence rule (L197) + direct RuleTransition (L339, L344, L471, L473)!
		ATN pAtn = newParserAtn(2, 6);
		pAtn.ruleToStartState[0].isPrecedenceRule = true;
		atom(pAtn.ruleToStartState[1], pAtn.ruleToStopState[1], 1); // non-nullable callee
		BasicBlockStartState pBlk = new BasicBlockStartState(); pBlk.ruleIndex = 0; pAtn.addState(pBlk);
		BlockEndState pEnd = new BlockEndState(); pEnd.ruleIndex = 0; pAtn.addState(pEnd);
		pBlk.endState = pEnd; pEnd.startState = pBlk; pAtn.defineDecisionState(pBlk);
		BasicState pa1 = new BasicState(); pa1.ruleIndex = 0; pAtn.addState(pa1);
		BasicState pa2 = new BasicState(); pa2.ruleIndex = 0; pAtn.addState(pa2);
		eps(pAtn.ruleToStartState[0], pBlk);
		pBlk.addTransition(new PrecedencePredicateTransition(pa1, 1));
		pBlk.addTransition(new PrecedencePredicateTransition(pa2, 1));
		pa1.addTransition(new RuleTransition(pAtn.ruleToStartState[1], 1, 0, pEnd));
		pa2.addTransition(new RuleTransition(pAtn.ruleToStartState[1], 1, 0, pEnd));
		eps(pAtn.ruleToStopState[1], pEnd);
		eps(pEnd, pAtn.ruleToStopState[0]);
		BasicBlockStartState pEmpty = new BasicBlockStartState(); pEmpty.ruleIndex = 0; pAtn.addState(pEmpty);
		pAtn.defineDecisionState(pEmpty); // 0 transitions -> L197!
		finalizeAtn(pAtn);
		assertNotNull(pAtn.getStaticSummary());

		// 2c. DfaEvictor empty ATN (L364), sumCheckMask > 0 (L301), null slot in modeDfas (L575), saturatingAdd (L642)
		ATN emptyAtn = new ATN(ATNType.PARSER, 4);
		DfaEvictor.configureMaxDfaStates(emptyAtn, 256, DfaEvictionPolicy.DEFAULT);
		DfaEvictor eEv = emptyAtn.getOptRegistry().dfaEvictor;
		eEv.recordStateAdded(emptyAtn, 0, null); // decN==0 && modeN==0 (L364!)
		ATN nullSlotLex = newLexerAtn(2, 1, 4);
		nullSlotLex.modeToDFA[1] = null;
		DfaEvictor.configureMaxDfaStates(nullSlotLex, 2, new DfaEvictionPolicy(false, 0, 0.5f));
		nullSlotLex.getOptRegistry().dfaEvictor.recordStateAdded(nullSlotLex, -2, null); // null mode slot (L575!)
		assertEquals(5L, DfaEvictor.saturatingAdd(0L, 5L));
		assertEquals(5L, DfaEvictor.saturatingAdd(5L, 0L));

		// 2d. AtnOptRegistry boundary guards (L437, L443, L476, L501, L643, L870, L915)
		AtnOptRegistry reg = atn.getOptRegistry();
		assertNull(reg.getFlatParserDfa(-1));
		assertNull(reg.getFlatParserDfa(999));
		reg.publishFlatTable(-1, FlatParserDfaTable.SKIP);
		assertFalse(reg.isAotLexerRegistered());
		assertFalse(reg.isAotParserRegistered());
		assertNull(reg.getAotLexerSource());
		assertNull(reg.getAotLexerTable(0));
		assertNull(reg.getOrDecodeAotParserTable(0));
		assertNull(reg.getOrDecodeAotPrecedenceEntry(0));
		ATN lAtn = newLexerAtn(1, 1, 4);
		AtnOptRegistry lReg = lAtn.getOptRegistry();
		DFA lDfa = lAtn.modeToDFA[0];
		DFAState ls0 = lDfa.addState(new DFAState(lDfa, new ATNConfigSet().clone(true)));
		lDfa.s0.set(ls0);
		LexerModeMinterms mm = LexerModeMintermsBuilder.build(lAtn, 0);
		assertNull(lReg.publishMintermEdgeCache(-1, lDfa, ls0, lDfa.getClearEpoch(), mm)); // mode < 0
		assertNull(lReg.publishMintermEdgeCache(0, lDfa, ls0, lDfa.getClearEpoch() + 5, mm)); // wrong epoch
		assertNull(lReg.publishMintermEdgeCache(0, lDfa, new DFAState(lDfa, new ATNConfigSet().clone(true)), lDfa.getClearEpoch(), mm)); // wrong anchor
		LexerMintermEdgeCache c1 = lReg.publishMintermEdgeCache(0, lDfa, ls0, lDfa.getClearEpoch(), mm);
		assertSame(c1, lReg.publishMintermEdgeCache(0, lDfa, ls0, lDfa.getClearEpoch(), mm)); // existing hit (L443!)
	}

	// =========================================================================
	// 3. ContextFollowAnalyzer (>32 candToks, null ds, bad ruleIdx, g==null, direct RuleTr)
	//    & LexerKeywordRuleSim / LexerKeywordAnalyzer remaining branches
	// =========================================================================

	@Test
	public void testContextFollowAndKeywordRemainingBranchSweeps() {
		// 3a. ContextFollowAnalyzer: > 32 candidate tokens (candToks growth L234!), bad ruleIdx (L156),
		//     pass caller with NO safe caller (g == null at L369 & entryCount==0&&guardCount==0 at L385!),
		//     direct RuleTransition with out-of-range callee & non-nullable callee (L588, L590, L595)!
		ATN cAtn = newParserAtn(4, 45);
		// Rule 0: decision 0 with 36 local-win tokens (1..36 -> grows candToks past 32 at L234!) + epsilon exit
		BasicBlockStartState dWide = new BasicBlockStartState(); dWide.ruleIndex = 0; cAtn.addState(dWide);
		BlockEndState bWide = new BlockEndState(); bWide.ruleIndex = 0; cAtn.addState(bWide);
		dWide.endState = bWide; bWide.startState = dWide; cAtn.defineDecisionState(dWide);
		eps(cAtn.ruleToStartState[0], dWide);
		for (int tok = 1; tok <= 36; tok++) {
			BasicState a = new BasicState(); a.ruleIndex = 0; cAtn.addState(a);
			eps(dWide, a); atom(a, bWide, tok);
		}
		eps(dWide, bWide); eps(bWide, cAtn.ruleToStopState[0]);

		// Rule 1: pass caller calling rule 0 -> followed by nullable rule 2 -> stop1 (NO safe caller -> g == null at L369!)
		eps(cAtn.ruleToStartState[2], cAtn.ruleToStopState[2]); // rule 2 nullable
		BasicState c1 = new BasicState(); c1.ruleIndex = 1; cAtn.addState(c1);
		BasicState f1 = new BasicState(); f1.ruleIndex = 1; cAtn.addState(f1);
		eps(cAtn.ruleToStartState[1], c1);
		c1.addTransition(new RuleTransition(cAtn.ruleToStartState[0], 0, 0, f1));
		eps(cAtn.ruleToStopState[0], f1);
		f1.addTransition(new RuleTransition(cAtn.ruleToStartState[2], 2, 0, cAtn.ruleToStopState[1]));
		eps(cAtn.ruleToStopState[2], cAtn.ruleToStopState[1]);

		// Rule 3: DANGER-only caller calling rule 1 followed by tokens 1..36
		BasicState c3 = new BasicState(); c3.ruleIndex = 3; cAtn.addState(c3);
		BasicBlockStartState f3 = new BasicBlockStartState(); f3.ruleIndex = 3; cAtn.addState(f3);
		BlockEndState f3End = new BlockEndState(); f3End.ruleIndex = 3; cAtn.addState(f3End);
		f3.endState = f3End; f3End.startState = f3; cAtn.defineDecisionState(f3);
		eps(cAtn.ruleToStartState[3], c3);
		c3.addTransition(new RuleTransition(cAtn.ruleToStartState[1], 1, 0, f3));
		eps(cAtn.ruleToStopState[1], f3);
		for (int tok = 1; tok <= 36; tok++) {
			BasicState a = new BasicState(); a.ruleIndex = 3; cAtn.addState(a);
			eps(f3, a); atom(a, f3End, tok);
		}
		eps(f3End, cAtn.ruleToStopState[3]);

		// Decision with negative ruleIndex (-1 -> L156!) and decision with direct non-nullable & OOB RuleTransition (L588/590/595)
		BasicBlockStartState dBadRule = new BasicBlockStartState(); dBadRule.ruleIndex = -1; cAtn.addState(dBadRule);
		cAtn.defineDecisionState(dBadRule);
		BasicState br1 = new BasicState(); br1.ruleIndex = 0; cAtn.addState(br1);
		BasicState br2 = new BasicState(); br2.ruleIndex = 0; cAtn.addState(br2);
		eps(dBadRule, br1); eps(dBadRule, br2);

		BasicBlockStartState dDirRule = new BasicBlockStartState(); dDirRule.ruleIndex = 0; cAtn.addState(dDirRule);
		BlockEndState dDirEnd = new BlockEndState(); dDirEnd.ruleIndex = 0; cAtn.addState(dDirEnd);
		dDirRule.endState = dDirEnd; dDirEnd.startState = dDirRule; cAtn.defineDecisionState(dDirRule);
		dDirRule.addTransition(new RuleTransition(cAtn.ruleToStartState[3], 3, 0, dDirEnd)); // non-nullable
		dDirRule.addTransition(new RuleTransition(cAtn.ruleToStartState[3], 99, 0, dDirEnd)); // OOB callee

		finalizeAtn(cAtn);
		ATNStaticSummary cSum = cAtn.getStaticSummary();
		assertNotNull(cSum);
		ContextFollowAnalyzer.ContextFollowTable cCft = cSum.getOrCreateContextFollowTable(cAtn);
		assertNotNull(cCft.computeDecision(cAtn, cSum, dWide.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cCft.computeDecision(cAtn, cSum, dBadRule.decision));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cCft.computeDecision(cAtn, cSum, dDirRule.decision));

		// 3b. LexerKeywordRuleSim & LexerKeywordAnalyzer remaining guards:
		ATN kAtn = newLexerAtn(1, 3, 10);
		kAtn.ruleToTokenType = null;
		assertNull(LexerKeywordAnalyzer.analyze(kAtn, 0, 1)); // ruleToTokenType == null (L65!)
		ATN kAtn2 = newLexerAtn(1, 3, 10);
		TokensStartState km0 = kAtn2.modeToStartState.get(0);
		// Precedence rule in lexer mode -> collectModeRuleStarts returns null (L161!)
		kAtn2.ruleToStartState[0].isPrecedenceRule = true;
		eps(km0, kAtn2.ruleToStartState[0]);
		eps(km0, kAtn2.ruleToStartState[1]);
		assertNull(LexerKeywordAnalyzer.analyze(kAtn2, 0, 1));
		// Out-of-order ruleIndex -> returns null (L161!)
		kAtn2.ruleToStartState[0].isPrecedenceRule = false;
		kAtn2.ruleToStartState[1].ruleIndex = 0;
		assertNull(LexerKeywordAnalyzer.analyze(kAtn2, 0, 1));
		// LexerKeywordRuleSim: bad startSn < 0 (L45), bad followState sn < 0 (L128, L160-161!)
		RuleStartState negStart = new RuleStartState(); negStart.stateNumber = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(kAtn2, negStart, kAtn2.states.size()));
		ATN kAtn3 = newLexerAtn(1, 2, 10);
		BasicState unregFol = new BasicState(); unregFol.stateNumber = -1; // NOT added to atn.states!
		kAtn3.ruleToStartState[0].addTransition(new RuleTransition(kAtn3.ruleToStartState[1], 1, 0, unregFol));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(kAtn3, kAtn3.ruleToStartState[0], kAtn3.states.size()));
	}

	@Test
	public void testColdDfaLexerStaticFastPathAndAotRegistryRemainingBranches() {
		// 1. ColdDfaSupport L203/L215 (sn < 0 & sn >= nStates on target & RuleTransition.followState),
		//    L242 (null action, LexerCustomAction, LexerIndexedCustomAction, custom CUSTOM action),
		//    L304 (predicates != null, src == null, !isReadOnly, isEmpty, hasSemanticContext), L354 (predicated non-ASCII reach)!
		ATN lexAtn = newLexerAtn(1, 2, 4);
		TokensStartState ms0 = lexAtn.modeToStartState.get(0);
		BasicState negTgt = new BasicState(); negTgt.stateNumber = -1;
		BasicState oobTgt = new BasicState(); oobTgt.stateNumber = 9999;
		BasicState goodBody = new BasicState(); goodBody.ruleIndex = 0; lexAtn.addState(goodBody);
		eps(ms0, lexAtn.ruleToStartState[0]);
		eps(lexAtn.ruleToStartState[0], goodBody);
		goodBody.addTransition(new EpsilonTransition(negTgt)); // L203 sn < 0!
		goodBody.addTransition(new EpsilonTransition(oobTgt)); // L203 sn >= nStates!
		goodBody.addTransition(new RuleTransition(lexAtn.ruleToStartState[1], 1, 0, negTgt)); // L215 sn < 0!
		goodBody.addTransition(new RuleTransition(lexAtn.ruleToStartState[1], 1, 0, oobTgt)); // L215 sn >= nStates!
		assertTrue(ColdDfaSupport.computeLexerModePredFree(lexAtn, 0));

		// L242: computeLexerAllModesLineFree with null element, LexerCustomAction, LexerIndexedCustomAction, custom CUSTOM action
		LexerAction customKindAction = new LexerAction() {
			@Override public LexerActionType getActionType() { return LexerActionType.CUSTOM; }
			@Override public boolean isPositionDependent() { return false; }
			@Override public void execute(org.antlr.v4.runtime.Lexer lexer) { }
		};
		lexAtn.lexerActions = new LexerAction[] { null, LexerSkipAction.INSTANCE };
		assertTrue(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn));
		lexAtn.lexerActions = new LexerAction[] { new LexerCustomAction(0, 0) };
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn));
		lexAtn.lexerActions = new LexerAction[] { new LexerIndexedCustomAction(0, LexerSkipAction.INSTANCE) };
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn));
		lexAtn.lexerActions = new LexerAction[] { customKindAction };
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn));
		lexAtn.lexerActions = new LexerAction[0];

		// L304 & L354: isBmpNonAsciiSelfLoop guard matrix + predicated non-ASCII transition failing computeStaticReachNoPred!
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet mutCs = new ATNConfigSet();
		mutCs.add(ATNConfig.create(goodBody, 1, PredictionContext.EMPTY_LOCAL));
		DFAState predState = new DFAState(lexDfa, mutCs.clone(true));
		predState.predicates = new DFAState.PredPrediction[0];
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, predState)); // predicates != null
		DFAState mutState = new DFAState(lexDfa, mutCs);
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, mutState)); // !src.isReadOnly()
		DFAState emptyState = new DFAState(lexDfa, new ATNConfigSet().clone(true));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, emptyState)); // src.isEmpty()
		ATNConfigSet semCs = new ATNConfigSet();
		semCs.add(ATNConfig.create(goodBody, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, new DFAState(lexDfa, semCs.clone(true)))); // hasSemanticContext
		// L354: state whose BMP non-ASCII transition lands on a PredicateTransition -> computeStaticReachNoPred returns false!
		ATN predLexAtn = newLexerAtn(1, 1, 4);
		BasicState plLoop = new BasicState(); plLoop.ruleIndex = 0; predLexAtn.addState(plLoop);
		BasicState plPred = new BasicState(); plPred.ruleIndex = 0; predLexAtn.addState(plPred);
		eps(predLexAtn.modeToStartState.get(0), predLexAtn.ruleToStartState[0]);
		eps(predLexAtn.ruleToStartState[0], plLoop);
		plLoop.addTransition(new RangeTransition(plPred, 128, 0xFFFF));
		plPred.addTransition(new PredicateTransition(plLoop, 0, 0, false));
		plLoop.freezeOptimizedTransitions();
		plPred.freezeOptimizedTransitions();
		ATNConfigSet plCs = new ATNConfigSet();
		plCs.add(ATNConfig.create(plLoop, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(predLexAtn.modeToDFA[0], new DFAState(predLexAtn.modeToDFA[0], plCs.clone(true))));

		// 2. LexerStaticFastPathAnalyzer L361/L368 (publishedOut == null), L434/L438 (verifyCrSelfLoop pred fail),
		//    L506/L518 (markAcyclicIfZeroBailout == false), L590/L661 (RuleStopState with optTrans > 0)!
		ATN fastLex = newLexerAtn(1, 3, 4);
		TokensStartState fms = fastLex.modeToStartState.get(0);
		// Rule 0: skip [ \t\r]+ ; Rule 1: hidden [\f]+ ; Rule 2: 'a' -> pred -> loop on '\r' (for verifyCrSelfLoop!)
		BasicState skBody = new BasicState(); skBody.ruleIndex = 0; fastLex.addState(skBody);
		BasicState skLoop = new BasicState(); skLoop.ruleIndex = 0; fastLex.addState(skLoop);
		eps(fms, fastLex.ruleToStartState[0]); eps(fastLex.ruleToStartState[0], skBody);
		skBody.addTransition(new SetTransition(skLoop, IntervalSet.of(' ', ' ').or(IntervalSet.of('\t', '\t')).or(IntervalSet.of('\r', '\r'))));
		eps(skLoop, skBody);
		skLoop.addTransition(new ActionTransition(fastLex.ruleToStopState[0], 0, 0, false));
		BasicState hdBody = new BasicState(); hdBody.ruleIndex = 1; fastLex.addState(hdBody);
		BasicState hdLoop = new BasicState(); hdLoop.ruleIndex = 1; fastLex.addState(hdLoop);
		eps(fms, fastLex.ruleToStartState[1]); eps(fastLex.ruleToStartState[1], hdBody);
		hdBody.addTransition(new AtomTransition(hdLoop, '\f'));
		eps(hdLoop, hdBody);
		hdLoop.addTransition(new ActionTransition(fastLex.ruleToStopState[1], 1, 1, false));
		fastLex.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(1) };
		finalizeAtn(fastLex);
		LexerATNSimulator fastSim = new LexerATNSimulator(fastLex);
		DFA fastDfa = fastLex.modeToDFA[0];
		ATNConfigSet s0Cfgs = fastSim.computeStartState(org.antlr.v4.runtime.CharStreams.fromString(" "), fms);
		DFAState fastS0 = new DFAState(fastDfa, s0Cfgs.clone(true));
		// Direct call to probeFastSkipOrHiddenChar with publishedOut == null (L361 & L368!)
		int[] sig = new int[128], uniqSigs = new int[128], uniqRep = new int[128];
		OrderedATNConfigSet reach = new OrderedATNConfigSet(8);
		OrderedATNConfigSet verify = new OrderedATNConfigSet(8);
		Class<?>[] pfwSig = new Class<?>[] {
			LexerATNSimulator.class, DFA.class, ATNConfigSet.class,
			OrderedATNConfigSet.class, OrderedATNConfigSet.class, int.class, int.class, long[].class
		};
		ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "probeFastSkipOrHiddenChar",
			pfwSig, fastSim, fastDfa, fastS0.configs, reach, verify, ' ', 0, null);
		ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "probeFastSkipOrHiddenChar",
			pfwSig, fastSim, fastDfa, fastS0.configs, reach, verify, '\f', 0, null);
		// L506 & L518: computeStaticAsciiSelfLoop with markAcyclicIfZeroBailout == false on non-ASCII-only & non-looping state!
		long[] sigL = new long[128], uniqSigsL = new long[128];
		int[] uniqRepI = new int[128];
		Class<?>[] csalSig = new Class<?>[] {
			LexerATNSimulator.class, DFAState.class, boolean.class, boolean.class, long[].class, long[].class, int[].class
		};
		BasicState nonAsciiOnly = new BasicState(); nonAsciiOnly.ruleIndex = 2; fastLex.addState(nonAsciiOnly);
		nonAsciiOnly.addTransition(new RangeTransition(nonAsciiOnly, 128, 200));
		nonAsciiOnly.freezeOptimizedTransitions();
		ATNConfigSet naOnlyCs = new ATNConfigSet();
		naOnlyCs.add(ATNConfig.create(nonAsciiOnly, 3, PredictionContext.EMPTY_LOCAL));
		assertNull(ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "computeStaticAsciiSelfLoop",
			csalSig, fastSim, new DFAState(fastDfa, naOnlyCs.clone(true)), false, false, sigL, uniqSigsL, uniqRepI));
		// State with non-looping ASCII atom -> (selfLo | selfHi) == 0L with markAcyclicIfZeroBailout == false (L518!)
		BasicState oneAtom = new BasicState(); oneAtom.ruleIndex = 2; fastLex.addState(oneAtom);
		oneAtom.addTransition(new AtomTransition(fastLex.ruleToStopState[2], 'z'));
		oneAtom.freezeOptimizedTransitions();
		ATNConfigSet nonLoopCs = new ATNConfigSet();
		nonLoopCs.add(ATNConfig.create(oneAtom, 3, PredictionContext.EMPTY_LOCAL));
		assertNull(ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "computeStaticAsciiSelfLoop",
			csalSig, fastSim, new DFAState(fastDfa, nonLoopCs.clone(true)), false, false, sigL, uniqSigsL, uniqRepI));
		// L434/L438: verifyCrSelfLoop where reach has predicate on '\r' -> computeStaticReachNoPred returns false!
		BasicState crPred = new BasicState(); crPred.ruleIndex = 2; fastLex.addState(crPred);
		BasicState crPredGate = new BasicState(); crPredGate.ruleIndex = 2; fastLex.addState(crPredGate);
		crPred.addTransition(new AtomTransition(crPredGate, '\r'));
		crPredGate.addTransition(new PredicateTransition(crPred, 2, 0, false));
		crPred.freezeOptimizedTransitions(); crPredGate.freezeOptimizedTransitions();
		ATNConfigSet crPredCs = new ATNConfigSet();
		crPredCs.add(ATNConfig.create(crPred, 3, PredictionContext.EMPTY_LOCAL));
		OrderedATNConfigSet crReach = new OrderedATNConfigSet(4);
		crReach.add(ATNConfig.create(crPred, 3, PredictionContext.EMPTY_LOCAL));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "provesCrSelfLoop",
			new Class<?>[] { LexerATNSimulator.class, ATNConfigSet.class, OrderedATNConfigSet.class, OrderedATNConfigSet.class },
			fastSim, crPredCs.clone(true), crReach, verify));
		// Also L438: reach self-loops on '\r' cleanly, while src has predicate on '\r' -> computeStaticReachNoPred(src, '\r') false!
		BasicState crClean = new BasicState(); crClean.ruleIndex = 2; fastLex.addState(crClean);
		crClean.addTransition(new AtomTransition(crClean, '\r'));
		crClean.freezeOptimizedTransitions();
		OrderedATNConfigSet crCleanReach = new OrderedATNConfigSet(4);
		crCleanReach.add(ATNConfig.create(crClean, 3, PredictionContext.EMPTY_LOCAL));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerStaticFastPathAnalyzer.class, "provesCrSelfLoop",
			new Class<?>[] { LexerATNSimulator.class, ATNConfigSet.class, OrderedATNConfigSet.class, OrderedATNConfigSet.class },
			fastSim, crPredCs.clone(true), crCleanReach, verify));

		// 3. AtnAotRegistrySupport L66/L74/L158/L163/L180/L217/L236/L255/L338 guards!
		ATN aotAtn = newParserAtn(2, 4);
		AtnOptRegistry aotReg = aotAtn.getOptRegistry();
		// ensureAotParserDecoded when aotState is null (not AotState), when dropped==true, when !isCurrent() (L163)
		AtnAotRegistrySupport.ensureAotParserDecoded(aotReg); // aotState == null
		AtnAotRegistrySupport.registerAotParserSource(aotReg, "not-a-valid-source");
		assertNull(AtnAotRegistrySupport.getAotLexerTable(aotReg.aotState, -1)); // mode < 0 (L66)
		assertNull(AtnAotRegistrySupport.getAotLexerTable(aotReg.aotState, 99)); // mode >= length (L66)
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(aotReg.aotState, -1)); // mode < 0 (L74)
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(aotReg.aotState, 99)); // mode >= length (L74)
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(aotReg, aotReg.aotState, 99)); // decision >= arr.length (L158)
		aotReg.dropped = true;
		AtnAotRegistrySupport.ensureAotParserDecoded(aotReg); // reg.dropped == true (L163)
		aotReg.dropped = false;
		aotAtn.bumpStructuralEpoch();
		AtnAotRegistrySupport.ensureAotParserDecoded(aotReg); // !reg.isCurrent() (L163)
	}
}
