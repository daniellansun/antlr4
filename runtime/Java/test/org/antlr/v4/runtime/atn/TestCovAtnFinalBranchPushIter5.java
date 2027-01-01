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
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 final high-density line and branch push across
 * {@link ContextFollowAnalyzer}, {@link LexerKeywordAnalyzer},
 * {@link StaticLL1Analyzer}, {@link ColdDfaSupport},
 * {@link StaticParserDfaDecoder}, {@link PrecedenceLL1Analyzer},
 * {@link ArrayPredictionContext}, {@link FlatParserDfaBuilder}, and
 * {@link org.antlr.v4.runtime.dfa.DfaFlatSupport}.
 */
public class TestCovAtnFinalBranchPushIter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		long u = v & 0xFFFFFFFFL;
		while ((u & ~0x7FL) != 0L) {
			out.write((int) ((u & 0x7FL) | 0x80L));
			u >>>= 7;
		}
		out.write((int) u);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static StaticParserDfaSupport.BlobSource toBlob(byte[] raw) {
		final String b64 = Base64.getEncoder().encodeToString(raw);
		return new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return b64; }
		};
	}

	private static ATN buildTwoDecParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicBlockStartState d0 = new BasicBlockStartState();
		BlockEndState e0 = new BlockEndState();
		d0.endState = e0;
		addState(atn, d0, 0);
		addState(atn, e0, 0);
		atn.defineDecisionState(d0);
		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		addState(atn, a1, 0);
		addState(atn, a2, 0);
		d0.addTransition(new EpsilonTransition(a1));
		d0.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(e0, 1));
		a2.addTransition(new AtomTransition(e0, 2));
		e0.addTransition(new EpsilonTransition(s0));

		StarLoopEntryState d1 = new StarLoopEntryState();
		d1.precedenceRuleDecision = true;
		addState(atn, d1, 0);
		atn.defineDecisionState(d1);
		BasicState p1 = new BasicState();
		BasicState p2 = new BasicState();
		addState(atn, p1, 0);
		addState(atn, p2, 0);
		d1.addTransition(new EpsilonTransition(p1));
		d1.addTransition(new EpsilonTransition(p2));
		p1.addTransition(new PrecedencePredicateTransition(a1, 1));
		p2.addTransition(new EpsilonTransition(s0));

		r0.addTransition(new EpsilonTransition(d0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0), new DFA(d1, 1) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static void writeValidFlatTable(ByteArrayOutputStream out, int alphaLen) {
		writeUInt(out, 1); // numNonTerm
		writeUInt(out, 1); // numClasses
		writeUInt(out, 0); // classShift
		out.write(0);      // hasConflicts = 0
		// tokenClass: alphaLen bytes all 0 -> RLE even hdr=(alphaLen-1)<<1, val=0
		writeUInt(out, (alphaLen - 1) << 1);
		out.write(0);
		// startTrans: alphaLen shorts all -1 (EDGE_BAIL)
		writeUInt(out, (alphaLen - 1) << 1);
		writeSInt(out, FlatParserDfaTable.EDGE_BAIL);
		// trans: 1*1 short = -2 (alt 1)
		writeUInt(out, 0);
		writeSInt(out, -2);
	}

	@Test
	public void testContextFollowDualLocalAltLineKillAndBranches() {
		// Hits ContextFollowAnalyzer L356-357 (localWin = -1; break; -> 100% Line!)
		// when 2 distinct alts in a decision both match candidate token 1 while alt 3 exits
		// and a pass caller inherits token 1 via followOver[callerRule]!
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); RuleStopState s0 = new RuleStopState(); r0.stopState = s0;
		RuleStartState r1 = new RuleStartState(); RuleStopState s1 = new RuleStopState(); r1.stopState = s1;
		RuleStartState r2 = new RuleStartState(); RuleStopState s2 = new RuleStopState(); r2.stopState = s2;
		addState(atn, r0, 0); addState(atn, s0, 0);
		addState(atn, r1, 1); addState(atn, s1, 1);
		addState(atn, r2, 2); addState(atn, s2, 2);

		// r0 calls r1 then consumes tok 1 (so followOver[r1] contains tok 1).
		BasicState c0 = new BasicState(); BasicState f0 = new BasicState();
		addState(atn, c0, 0); addState(atn, f0, 0);
		r0.addTransition(new EpsilonTransition(c0));
		c0.addTransition(new RuleTransition(r1, 1, 0, f0));
		f0.addTransition(new AtomTransition(s0, 1));

		// r1 is a pass caller of r2 (followState directly hits s1).
		BasicState c1 = new BasicState();
		addState(atn, c1, 1);
		r1.addTransition(new EpsilonTransition(c1));
		c1.addTransition(new RuleTransition(r2, 2, 0, s1));

		// r2 has decision d0 with 3 alts: alt1 matches tok 1, alt2 ALSO matches tok 1, alt3 exits to s2!
		BasicBlockStartState d0 = new BasicBlockStartState();
		BlockEndState e0 = new BlockEndState();
		d0.endState = e0;
		addState(atn, d0, 2); addState(atn, e0, 2);
		atn.defineDecisionState(d0);
		BasicState a1 = new BasicState(); BasicState a2 = new BasicState(); BasicState a3 = new BasicState();
		addState(atn, a1, 2); addState(atn, a2, 2); addState(atn, a3, 2);
		r2.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1));
		d0.addTransition(new EpsilonTransition(a2));
		d0.addTransition(new EpsilonTransition(a3));
		a1.addTransition(new AtomTransition(e0, 1));
		a2.addTransition(new AtomTransition(e0, 1));
		a3.addTransition(new EpsilonTransition(e0));
		e0.addTransition(new EpsilonTransition(s2));

		// Add a second caller with bad callee/null followState on an unreachable state for L588/L590/L595/L601!
		BasicState stray = new BasicState();
		addState(atn, stray, 0);
		stray.addTransition(new RuleTransition(r1, -1, 0, null));
		stray.addTransition(new RuleTransition(r1, 99, 0, null));
		stray.addTransition(new RuleTransition(r2, 2, 0, null));
		Transition nullTr = new EpsilonTransition(s0);
		nullTr.target = null;
		stray.addTransition(nullTr);

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2 };
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		assertNotNull(cft);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, 0));

		// Also exercise DecisionTable constructor guards (L450: guardCount > 0 with null arrays, etc.) & lookup branches!
		ContextFollowAnalyzer.DecisionTable dtEmptyGuards = new ContextFollowAnalyzer.DecisionTable(
			new long[] { ContextFollowAnalyzer.DecisionTable.packKey(0, 1) }, new byte[] { 1 }, 1, null, null, 1);
		assertEquals(ATN.INVALID_ALT_NUMBER, dtEmptyGuards.get(99, 1));
		assertEquals(1, dtEmptyGuards.get(0, 1));
		ContextFollowAnalyzer.DecisionTable dtNullGuards = new ContextFollowAnalyzer.DecisionTable(
			new long[] { ContextFollowAnalyzer.DecisionTable.packKey(0, 1) }, new byte[] { 1 }, 1, new int[] { 1 }, null, 1);
		assertNull(dtNullGuards.getMultiHopGuard(1));
		// Exercise L555 (summary == null vs epoch mismatch).
		ParserATNSimulator sim = new ParserATNSimulator(null, atn);
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, ParserRuleContext.EMPTY, 1));
		atn.bumpStructuralEpoch();
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, ParserRuleContext.EMPTY, 1));
		atn.staticSummary = null;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, ParserRuleContext.EMPTY, 1));
	}

	@Test
	public void testLexerKeywordAnalyzerLine273KillAndBranches() {
		// Hits LexerKeywordAnalyzer L273 (1 -> 0 L -> 100% Line!) via a keyword rule whose ruleIndex > idRule.ruleIndex
		// plus non-literal rules (lits == null) and mismatched raw/opt transitions on modeStart!
		ATN atn = new ATN(ATNType.LEXER, 30);
		TokensStartState m = new TokensStartState();
		addState(atn, m, -1);
		atn.modeToStartState.add(m);
		int nRules = 22;
		RuleStartState[] starts = new RuleStartState[nRules];
		RuleStopState[] stops = new RuleStopState[nRules];
		int[] types = new int[nRules];

		// Rule 0: cyclic non-literal rule ([0-9]+) -> extractDfs returns false -> ruleLiterals[0] == null -> L272/L273!
		RuleStartState numS = new RuleStartState(); RuleStopState numE = new RuleStopState(); numS.stopState = numE;
		BasicState numM = new BasicState();
		addState(atn, numS, 0); addState(atn, numE, 0); addState(atn, numM, 0);
		numS.addTransition(new RangeTransition(numM, '0', '9'));
		numM.addTransition(new EpsilonTransition(numS));
		numM.addTransition(new EpsilonTransition(numE));
		starts[0] = numS; stops[0] = numE; types[0] = 2; m.addTransition(new EpsilonTransition(numS));

		// Rules 1..19: 19 lowercase 2-char keywords "aa".."as" BEFORE ID rule.
		for (int k = 1; k <= 19; k++) {
			RuleStartState ks = new RuleStartState(); RuleStopState ke = new RuleStopState(); ks.stopState = ke;
			BasicState c1 = new BasicState();
			addState(atn, ks, k); addState(atn, ke, k); addState(atn, c1, k);
			ks.addTransition(new AtomTransition(c1, 'a'));
			c1.addTransition(new AtomTransition(ke, 'a' + (k - 1)));
			starts[k] = ks; stops[k] = ke; types[k] = 3 + k; m.addTransition(new EpsilonTransition(ks));
		}

		// Rule 20: ID rule [a-z]+ (ruleIndex 20).
		RuleStartState idS = new RuleStartState(); RuleStopState idE = new RuleStopState(); idS.stopState = idE;
		BasicState idM = new BasicState();
		addState(atn, idS, 20); addState(atn, idE, 20); addState(atn, idM, 20);
		idS.addTransition(new RangeTransition(idM, 'a', 'z'));
		idM.addTransition(new EpsilonTransition(idS));
		idM.addTransition(new EpsilonTransition(idE));
		starts[20] = idS; stops[20] = idE; types[20] = 1; m.addTransition(new EpsilonTransition(idS));

		// Rule 21: keyword "zz" AFTER ID rule (altStarts[21].ruleIndex >= rsI.ruleIndex -> L272/L273!).
		RuleStartState lateS = new RuleStartState(); RuleStopState lateE = new RuleStopState(); lateS.stopState = lateE;
		BasicState lateC = new BasicState();
		addState(atn, lateS, 21); addState(atn, lateE, 21); addState(atn, lateC, 21);
		lateS.addTransition(new AtomTransition(lateC, 'z'));
		lateC.addTransition(new AtomTransition(lateE, 'z'));
		starts[21] = lateS; stops[21] = lateE; types[21] = 29; m.addTransition(new EpsilonTransition(lateS));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = types;
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = new DFA[] { new DFA(m, 0) };
		atn.decisionToDFA = atn.modeToDFA;
		LexerKeywordTable kw = LexerKeywordAnalyzer.analyze(atn, 0);
		assertNotNull(kw);
		assertEquals(1, kw.getIdentifierType());
		assertEquals(1, kw.classify("zz", 0, 2)); // shadowed by ID rule 20!
		assertEquals(4, kw.classify("aa", 0, 2));

		// Exercise LexerKeywordAnalyzer L150 (null rawTr), L156 (optTr target mismatch), L161 (non-increasing ruleIndex).
		ATN badOpt = new ATN(ATNType.LEXER, 5);
		TokensStartState bm = new TokensStartState();
		addState(badOpt, bm, -1);
		badOpt.modeToStartState.add(bm);
		RuleStartState br0 = new RuleStartState(); RuleStopState bs0 = new RuleStopState(); br0.stopState = bs0;
		RuleStartState br1 = new RuleStartState(); RuleStopState bs1 = new RuleStopState(); br1.stopState = bs1;
		addState(badOpt, br0, 0); addState(badOpt, bs0, 0);
		addState(badOpt, br1, 1); addState(badOpt, bs1, 1);
		bm.addTransition(new EpsilonTransition(br0));
		bm.addTransition(new EpsilonTransition(br1));
		bm.addOptimizedTransition(new EpsilonTransition(br0));
		bm.addOptimizedTransition(new EpsilonTransition(br0)); // target != rawTr.target (L156)!
		badOpt.ruleToStartState = new RuleStartState[] { br0, br1 };
		badOpt.ruleToStopState = new RuleStopState[] { bs0, bs1 };
		badOpt.ruleToTokenType = new int[] { 1, 2 };
		assertNull(LexerKeywordAnalyzer.analyze(badOpt, 0));

		// Non-increasing ruleIndex on modeStart (L161).
		ATN badOrder = new ATN(ATNType.LEXER, 5);
		TokensStartState om = new TokensStartState();
		addState(badOrder, om, -1);
		badOrder.modeToStartState.add(om);
		RuleStartState or0 = new RuleStartState(); RuleStopState os0 = new RuleStopState(); or0.stopState = os0;
		RuleStartState or1 = new RuleStartState(); RuleStopState os1 = new RuleStopState(); or1.stopState = os1;
		addState(badOrder, or0, 1); addState(badOrder, os0, 1);
		addState(badOrder, or1, 0); addState(badOrder, os1, 0);
		om.addTransition(new EpsilonTransition(or0));
		om.addTransition(new EpsilonTransition(or1));
		badOrder.ruleToStartState = new RuleStartState[] { or1, or0 };
		badOrder.ruleToStopState = new RuleStopState[] { os1, os0 };
		badOrder.ruleToTokenType = new int[] { 1, 2 };
		assertNull(LexerKeywordAnalyzer.analyze(badOrder, 0));
	}

	@Test
	public void testStaticLl1BudgetLineKillsAndColdDfaExceptionAndPredKills() {
		// 1. StaticLL1Analyzer L79, L117, L138, L143, L349, L351, L355, L708, L850!
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(0, 1, 1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 0, 1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 1, -1));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 1, StaticLL1Analyzer.MAX_STATIC_SUMMARY_TOKEN_TYPE + 1));
		// ruleWords > MAX_SUMMARY_RULE_WORDS (512K) vs stateWords > MAX_STATE_NEXT_WORDS (2M) vs 4*ruleWords+stateWords > 3M:
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(600, 1, 65535));     // ruleWords = 600*1025 > 524288
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 2100, 65535));    // stateWords = 2100*1025 > 2097152
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(400, 1600, 65535));  // 4*410000 + 1640000 = 3.28M > 3.14M

		// Trigger StaticLL1Analyzer L117 & L143 cleanly via oversized statesSnapshot while atn.states stays tiny!
		ATN overSnapAtn = buildTwoDecParserAtn();
		ATN badMaxTokAtn = new ATN(ATNType.PARSER, 65535);
		RuleStartState br0 = new RuleStartState(); RuleStopState bs0 = new RuleStopState(); br0.stopState = bs0;
		addState(badMaxTokAtn, br0, 0); addState(badMaxTokAtn, bs0, 0);
		BasicBlockStartState bd0 = new BasicBlockStartState(); BlockEndState be0 = new BlockEndState(); bd0.endState = be0;
		addState(badMaxTokAtn, bd0, 0); addState(badMaxTokAtn, be0, 0);
		badMaxTokAtn.defineDecisionState(bd0);
		bd0.addTransition(new EpsilonTransition(be0));
		badMaxTokAtn.ruleToStartState = new RuleStartState[] { br0 };
		badMaxTokAtn.ruleToStopState = new RuleStopState[] { bs0 };
		badMaxTokAtn.decisionToDFA = new DFA[] { new DFA(bd0, 0) };
		// atn.states.size() == 4 while statesSnapshot.length == 2100 -> exercises StaticLL1Analyzer L708 snapshot length mismatch fallback!
		badMaxTokAtn.statesSnapshot = new ATNState[2100];
		assertNotNull(StaticLL1Analyzer.buildSummary(badMaxTokAtn));
		byte[] bigDense = new byte[65537];
		StaticLL1Analyzer.seed(badMaxTokAtn, bigDense, 65536);
		assertEquals(0, bigDense[0]);
		// Exercise L138 guard arms (stride <= maxTok, dense too small, nDecs == 0):
		StaticLL1Analyzer.seed(overSnapAtn, new byte[4], 2);       // maxTok >= stride
		StaticLL1Analyzer.seed(overSnapAtn, new byte[5], 6);       // nDecs * stride > dense.length
		ATN noDecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState nr = new RuleStartState(); RuleStopState ns = new RuleStopState(); nr.stopState = ns;
		addState(noDecAtn, nr, 0); addState(noDecAtn, ns, 0);
		noDecAtn.ruleToStartState = new RuleStartState[] { nr };
		noDecAtn.ruleToStopState = new RuleStopState[] { ns };
		StaticLL1Analyzer.seed(noDecAtn, new byte[16], 8);         // nDecs == 0
		assertEquals(0, overSnapAtn.decisionToDFA[0].decision);

		// 2. ColdDfaSupport L125, L132, L304, L354, L375!
		ATN pAtn = buildTwoDecParserAtn();
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		Parser mockParser = new Parser(cts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "M.g4"; }
			@Override public ATN getATN() { return pAtn; }
		};
		ParserATNSimulator sim = new ParserATNSimulator(mockParser, pAtn);
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		final DFA precDfa = pAtn.decisionToDFA[1];
		// Activate multi-thread single-flight table cleanly from a second thread so enterOrJoin allocates slots!
		sf.enterOrJoin(precDfa, null, 0, precDfa.getClearEpoch());
		Thread activator = new Thread(new Runnable() {
			@Override
			public void run() {
				Object tok = sf.enterOrJoin(precDfa, null, 7, precDfa.getClearEpoch());
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) tok, null);
				}
			}
		});
		activator.start();
		try {
			activator.join(15_000L);
		}
		catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ie);
		}
		assertFalse(activator.isAlive());
		DFAState startSynth = new DFAState(precDfa, new ATNConfigSet().clone(true));
		DFAState racedTarget = new DFAState(precDfa, new ATNConfigSet().clone(true));
		startSynth.setTarget(0, racedTarget);
		// precDfa with startSynth != null hitting racedTarget (L132) & startSynth == null (L132):
		assertSame(racedTarget, ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, precDfa, true, 0, precDfa.getClearEpoch(), startSynth));
		Object retryTok = ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, precDfa, true, 0, precDfa.getClearEpoch(), null);
		assertTrue(retryTok instanceof ColdEdgeSingleFlight.InFlight);
		ColdDfaSupport.completeIfEpoch(sf, (ColdEdgeSingleFlight.InFlight) retryTok, precDfa, precDfa.getClearEpoch(), null);
		// precDfa with null parser -> sfSym == Integer.MIN_VALUE < 0 -> returns null (L125).
		assertNull(ColdDfaSupport.tryEnterParserStartSingleFlight(new ParserATNSimulator(null, pAtn), sf, precDfa, true, 0, 0, null));

		// 3. ColdDfaSupport L304, L354, L375 in isBmpNonAsciiSelfLoop!
		ATN lexAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState lm = new TokensStartState();
		addState(lexAtn, lm, -1);
		lexAtn.modeToStartState.add(lm);
		RuleStartState lr = new RuleStartState(); RuleStopState ls = new RuleStopState(); lr.stopState = ls;
		addState(lexAtn, lr, 0); addState(lexAtn, ls, 0);
		lm.addTransition(new EpsilonTransition(lr));
		BasicState nonAsciiLoop = new BasicState();
		addState(lexAtn, nonAsciiLoop, 0);
		nonAsciiLoop.addTransition(new RangeTransition(nonAsciiLoop, 128, 0xFFFF));
		nonAsciiLoop.addTransition(new SetTransition(nonAsciiLoop, IntervalSet.EMPTY_SET)); // L375 set.isNil()!
		lexAtn.ruleToStartState = new RuleStartState[] { lr };
		lexAtn.ruleToStopState = new RuleStopState[] { ls };
		lexAtn.ruleToTokenType = new int[] { 1 };
		lexAtn.lexerActions = new LexerAction[0];
		DFA lexDfa = new DFA(lm, 0);
		lexAtn.modeToDFA = new DFA[] { lexDfa };
		lexAtn.decisionToDFA = new DFA[] { lexDfa };

		// Valid BMP non-ASCII self-loop + nil IntervalSet transition (hits L375 + L354 true/false!).
		ATNConfigSet loopCs = new ATNConfigSet();
		loopCs.add(ATNConfig.create(nonAsciiLoop, 1, PredictionContext.EMPTY_LOCAL));
		DFAState loopState = new DFAState(lexDfa, loopCs.clone(true));
		assertTrue(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, loopState));
		// With non-null predicates -> L304 false!
		loopState.predicates = new DFAState.PredPrediction[0];
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, loopState));
		loopState.predicates = null;
		// With non-self-loop transition (reaches ls instead of looping -> L354 false!):
		BasicState nonLoop = new BasicState();
		addState(lexAtn, nonLoop, 0);
		nonLoop.addTransition(new RangeTransition(ls, 128, 0xFFFF));
		ATNConfigSet nlCs = new ATNConfigSet();
		nlCs.add(ATNConfig.create(nonLoop, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(lexDfa, new DFAState(lexDfa, nlCs.clone(true))));

		// 4. DfaFlatSupport L50 (+1 L!): register non-BlobSource object directly on AtnOptRegistry, then trigger tryAttachAotLexer!
		ATN aotBadSrcAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState am = new TokensStartState();
		addState(aotBadSrcAtn, am, -1);
		aotBadSrcAtn.modeToStartState.add(am);
		RuleStartState ar = new RuleStartState(); RuleStopState as = new RuleStopState(); ar.stopState = as;
		addState(aotBadSrcAtn, ar, 0); addState(aotBadSrcAtn, as, 0);
		am.addTransition(new EpsilonTransition(ar));
		ar.addTransition(new AtomTransition(as, 'a'));
		aotBadSrcAtn.ruleToStartState = new RuleStartState[] { ar };
		aotBadSrcAtn.ruleToStopState = new RuleStopState[] { as };
		aotBadSrcAtn.ruleToTokenType = new int[] { 1 };
		aotBadSrcAtn.lexerActions = new LexerAction[0];
		DFA aotBadDfa = new DFA(am, 0);
		aotBadSrcAtn.modeToDFA = new DFA[] { aotBadDfa };
		aotBadSrcAtn.decisionToDFA = new DFA[] { aotBadDfa };
		// Ensure global anyAotLexerRegistered == true via a real BlobSource on a throwaway ATN, then set non-BlobSource here!
		LexerMintermEdgeCache.registerAotLexerSource(lexAtn, new org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return ""; }
		});
		aotBadSrcAtn.getOptRegistry().registerAotLexerSource("not-a-blob-source");
		assertFalse(aotBadDfa.ensureFlatLexerReady(1));
		LexerATNSimulator badAotSim = new LexerATNSimulator(null, aotBadSrcAtn);
		assertEquals(1, badAotSim.match(org.antlr.v4.runtime.CharStreams.fromString("a"), 0));
		assertFalse(aotBadDfa.ensureFlatLexerReady(1));
	}

	@Test
	public void testStaticParserDfaDecoderMalformedBranchSweep() {
		ATN atn = buildTwoDecParserAtn();
		int alphaLen = atn.maxTokenType + 2; // 6

		// 1. Base64 decode segment null (L484 & L495).
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : null; }
		}));

		// 2. L255: truncated varint (pos > raw.length), maxTok < 0 (-1 via 5-byte varint), maxTok > MAX_SUPPORTED.
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(new byte[] { 'A', 'P', 1, (byte) 0x80 })));
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, -1); writeUInt(b, 2);
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		// 3. L264: numNonPrec truncated, < 0, > decCount.
		for (int badNumNonPrec : new int[] { -1, 5 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, badNumNonPrec);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); b.write(0x80);
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		// 4. L269 & L273: nonPrec d < 0, d >= decCount, duplicate d, d is precedence decision, ds == null!
		for (int badD : new int[] { -1, 9, 1 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, badD);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		// Duplicate d = 0:
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 2);
		writeUInt(b, 0); writeValidFlatTable(b, alphaLen);
		writeUInt(b, 0);
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		// ds == null (L273):
		DecisionState savedDs0 = atn.decisionToState.get(0);
		try {
			atn.decisionToState.set(0, null);
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		finally {
			atn.decisionToState.set(0, savedDs0);
		}

		// 5. L285, L291, L304, L310, L315: precedence section malformed guards!
		for (int badNumPrec : new int[] { -1, 5 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, badNumPrec);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		// Prec d < 0, d >= decCount, d == 0 (non-prec!), numCutoffs == 0, numCutoffs > 64:
		int[][] badPrecPairs = { { -1, 1 }, { 9, 1 }, { 0, 1 }, { 1, 0 }, { 1, 65 } };
		for (int[] pair : badPrecPairs) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, pair[0]); writeUInt(b, pair[1]);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		// Duplicate prec d == 1 (precEntries[d] != null) and non-descending cutoffs (L304):
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 1); writeUInt(b, 2);
		writeSInt(b, 5); writeSInt(b, 5); // cutoffs[1] >= cutoffs[0]!
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		// tableCount < 1, > 64 (L310) & bucketToTable idx < 0, > tableCount (L315):
		for (int badTc : new int[] { 0, 65 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 5); writeUInt(b, badTc);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		for (int badIdx : new int[] { -1, 5 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 5); writeUInt(b, 1);
			writeUInt(b, badIdx);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}

		// 6. L342, L377, L381, L386, L420, L424, L471: decodeFlatTable / RLE / edge bounds!
		// L342: classShift < 0, > 8, hasConflicts == 2
		int[][] badHdrs = {
			{ 1, 1, -1, 0 }, { 1, 1, 9, 0 }, { 1, 1, 0, 2 },
			{ 0, 1, 0, 0 }, { 1, 2, 0, 0 }
		};
		for (int[] h : badHdrs) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			writeUInt(b, h[0]); writeUInt(b, h[1]); writeUInt(b, h[2]); b.write(h[3]);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		// readRleBytes: hdr < 0 (L377), count > len - i (L381), v < 0 / EOF (L386), v >= numClasses (L386)!
		int[][] badRleBytes = {
			{ -1, 0 },       // hdr < 0
			{ 40 << 1, 0 },  // count = 41 > alphaLen(6)
			{ 0, 5 }         // v = 5 >= numClasses(1)
		};
		for (int[] rb : badRleBytes) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0);
			writeUInt(b, rb[0]); b.write(rb[1]);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		// readRleBytes EOF right after even hdr (v = readByte() == -1 -> L386 v < 0!):
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0);
		writeUInt(b, 0);
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		// readRleShortsInto: hdr < 0 (L420), count > len - i (L424), alt < 1 & alt > numAlts (L471)!
		int[] badShortEdges = { -FlatParserDfaTable.SLL_CONFLICT_BIAS, -10 }; // alt==0 and alt==9 > numAlts(2)
		for (int badEdge : badShortEdges) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0);
			writeUInt(b, (alphaLen - 1) << 1); b.write(0); // tokenClass ok
			writeUInt(b, (alphaLen - 1) << 1); writeSInt(b, badEdge);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		for (int badShortHdr : new int[] { -1, 40 << 1 }) {
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); b.write(0);
			writeUInt(b, (alphaLen - 1) << 1); b.write(0);
			writeUInt(b, badShortHdr); writeSInt(b, -1);
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}

		// Valid bundle + outerContext parent==null / empty branches (L136 & L177)!
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2);
		writeUInt(b, 1); writeUInt(b, 0); writeValidFlatTable(b, alphaLen);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 2);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0);
		writeValidFlatTable(b, alphaLen);
		StaticParserDfaDecoder.DecodedParserBundle ok = StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray()));
		assertNotNull(ok);
		assertNotNull(ok.nonPrecTables[0]);
		assertNotNull(ok.precedenceEntries[1]);

		// Truncated-buffer sweep across L269, L285, L291, L304, L310, L315, L377, L420 + duplicate precEntries[1] & non-prec StarLoopEntryState (L273)!
		byte[][] truncBlobs = {
			new byte[] { 'A', 'P', 1, 4, 2, 1 },                                        // L269 EOF at d
			new byte[] { 'A', 'P', 1, 4, 2, 0 },                                        // L285 EOF at numPrec
			new byte[] { 'A', 'P', 1, 4, 2, 0, 1 },                                     // L291 EOF at prec d
			new byte[] { 'A', 'P', 1, 4, 2, 0, 1, 1, 1 },                               // L304 EOF at cutoffs[0]
			new byte[] { 'A', 'P', 1, 4, 2, 0, 1, 1, 1, 4 },                            // L310 EOF at tableCount
			new byte[] { 'A', 'P', 1, 4, 2, 0, 1, 1, 1, 4, 1 },                         // L315 EOF at bucket idx
			new byte[] { 'A', 'P', 1, 4, 2, 1, 0, 1, 1, 0, 0 },                         // L377 EOF at readRleBytes hdr
			new byte[] { 'A', 'P', 1, 4, 2, 1, 0, 1, 1, 0, 0, 10, 0 }                   // L420 EOF at readRleShorts hdr
		};
		for (byte[] tb : truncBlobs) {
			assertNull(StaticParserDfaDecoder.decode(atn, toBlob(tb)));
		}
		// Duplicate precEntries[1] (L291 precEntries[d] != null) and non-prec StarLoopEntryState (L273)!
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0); writeUInt(b, 2);
		writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 2); writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0);
		writeValidFlatTable(b, alphaLen);
		writeUInt(b, 1); writeUInt(b, 1); // duplicate prec d == 1!
		assertNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));

		StarLoopEntryState nonPrecStar = new StarLoopEntryState();
		nonPrecStar.precedenceRuleDecision = false;
		nonPrecStar.addTransition(new EpsilonTransition(atn.states.get(0)));
		nonPrecStar.addTransition(new EpsilonTransition(atn.states.get(0)));
		DecisionState savedDs = atn.decisionToState.get(0);
		try {
			atn.decisionToState.set(0, nonPrecStar);
			b.reset(); b.write('A'); b.write('P'); b.write(1);
			writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 1); writeUInt(b, 0);
			writeValidFlatTable(b, alphaLen);
			writeUInt(b, 0);
			assertNotNull(StaticParserDfaDecoder.decode(atn, toBlob(b.toByteArray())));
		}
		finally {
			atn.decisionToState.set(0, savedDs);
		}

		// L136 & L177: tryPredictCold / tryPredictWarmMiss with outerContext null, empty, parent==null, and sim.parser==null!
		b.reset(); b.write('A'); b.write('P'); b.write(1);
		writeUInt(b, 4); writeUInt(b, 2); writeUInt(b, 0);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 1); writeSInt(b, 2);
		writeUInt(b, 1); writeUInt(b, 1); writeUInt(b, 0); writeValidFlatTable(b, alphaLen);
		StaticParserDfaSupport.register(atn, toBlob(b.toByteArray()));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		assertEquals(1, cts.LA(1));
		Parser p = new Parser(cts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "M.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		ParserATNSimulator pSim = new ParserATNSimulator(p, atn);
		ParserATNSimulator nullPSim = new ParserATNSimulator(null, atn);
		DFA precDfa = atn.decisionToDFA[1];
		ParserRuleContext noParentNonEmpty = new ParserRuleContext(null, 0);
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(nullPSim, precDfa, cts, ParserRuleContext.EMPTY, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(pSim, precDfa, cts, null, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(pSim, precDfa, cts, ParserRuleContext.EMPTY, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(pSim, precDfa, cts, noParentNonEmpty, 1, 0));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(nullPSim, precDfa, cts, ParserRuleContext.EMPTY, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(pSim, precDfa, cts, null, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(pSim, precDfa, cts, ParserRuleContext.EMPTY, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(pSim, precDfa, cts, noParentNonEmpty, false));

		// ATNSerializer L314, L398 (needsEarlyVarint32Promotion), L767, L774, L828, L878!
		ATN bigLex = new ATN(ATNType.LEXER, 0x10001);
		TokensStartState bm0 = new TokensStartState(); addState(bigLex, bm0, -1); bigLex.modeToStartState.add(bm0);
		RuleStartState br0 = new RuleStartState(); RuleStopState bs0 = new RuleStopState(); br0.stopState = bs0;
		addState(bigLex, br0, 0); addState(bigLex, bs0, 0);
		bm0.addTransition(new EpsilonTransition(br0));
		br0.addTransition(new AtomTransition(bs0, 'a'));
		bigLex.ruleToStartState = new RuleStartState[] { br0 };
		bigLex.ruleToStopState = new RuleStopState[] { bs0 };
		bigLex.ruleToTokenType = new int[] { 1 };
		bigLex.lexerActions = new LexerAction[0];
		assertNotNull(ATNSerializer.getSerialized(bigLex, Collections.<String>emptyList()));
		// RuleNames with OOB ruleIndex & tokenNames OOB in getDecoded:
		String decStr = ATNSerializer.getDecoded(bigLex, Collections.<String>emptyList(), Collections.<String>emptyList());
		assertNotNull(decStr);
		assertTrue(decStr.length() > 0);
		// Trigger needsEarlyVarint32Promotion via lexerActions.length > 0xFFFF:
		ATN manyActLex = new ATN(ATNType.LEXER, 4);
		TokensStartState am0 = new TokensStartState(); addState(manyActLex, am0, -1); manyActLex.modeToStartState.add(am0);
		RuleStartState ar0 = new RuleStartState(); RuleStopState as0 = new RuleStopState(); ar0.stopState = as0;
		addState(manyActLex, ar0, 0); addState(manyActLex, as0, 0);
		am0.addTransition(new EpsilonTransition(ar0));
		ar0.addTransition(new AtomTransition(as0, 'a'));
		manyActLex.ruleToStartState = new RuleStartState[] { ar0 };
		manyActLex.ruleToStopState = new RuleStopState[] { as0 };
		manyActLex.ruleToTokenType = new int[] { 1 };
		manyActLex.lexerActions = new LexerAction[0x10001];
		java.util.Arrays.fill(manyActLex.lexerActions, LexerSkipAction.INSTANCE);
		assertTrue(ATNSerializer.getSerialized(manyActLex, Collections.<String>emptyList()).size() > 0);
	}

	@Test
	public void testPrecedenceLl1ArrayPredCtxAndFlatParserDfaBuilderBranches() {
		// 1. PrecedenceLL1Analyzer L183, L197, L339, L344, L471, L473, L479, L508, L530, L556, L598, L756, L892!
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); RuleStopState s0 = new RuleStopState(); r0.stopState = s0;
		RuleStartState r1 = new RuleStartState(); RuleStopState s1 = new RuleStopState(); r1.stopState = s1;
		addState(precAtn, r0, 0); addState(precAtn, s0, 0);
		addState(precAtn, r1, 1); addState(precAtn, s1, 1);
		StarLoopEntryState dec = new StarLoopEntryState();
		dec.precedenceRuleDecision = true;
		addState(precAtn, dec, 0);
		precAtn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); BasicState a2 = new BasicState();
		BasicState a1Body = new BasicState(); BasicState a1Tok = new BasicState(); BasicState badCall = new BasicState();
		addState(precAtn, a1, 0); addState(precAtn, a2, 0);
		addState(precAtn, a1Body, 0); addState(precAtn, a1Tok, 0); addState(precAtn, badCall, 0);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new PrecedencePredicateTransition(a1Body, 3));
		a1Body.addTransition(new EpsilonTransition(a1Tok));
		a1Body.addTransition(new EpsilonTransition(badCall));
		a1Tok.addTransition(new AtomTransition(s0, 1));
		a1Tok.addTransition(new AtomTransition(s0, 99)); // tok > maxTok (L508/L530/L556!)
		a1Tok.addTransition(new RangeTransition(s0, 0, 5)); // tok < MIN_USER_TOKEN_TYPE & > maxTok!
		badCall.addTransition(new RuleTransition(r1, -1, 0, null)); // callee < 0 & followState == null
		badCall.addTransition(new RuleTransition(r1, 99, 0, null)); // callee >= nRules
		badCall.addTransition(new RuleTransition(r1, 1, 0, null));  // nullable callee with null followState!
		Transition nullTargetTr = new EpsilonTransition(s0);
		nullTargetTr.target = null;
		badCall.addTransition(nullTargetTr); // tr.target == null (L479)
		a2.addTransition(new EpsilonTransition(s0)); // exit alt -> RuleStopState (L598)
		r1.addTransition(new EpsilonTransition(s1)); // r1 is nullable!
		precAtn.ruleToStartState = new RuleStartState[] { r0, r1 };
		precAtn.ruleToStopState = new RuleStopState[] { s0, s1 };
		precAtn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		for (ATNState st : precAtn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		precAtn.freezeStatesSnapshot();
		ATNStaticSummary pSum = precAtn.getStaticSummary();
		assertNotNull(pSum);
		assertNotNull(pSum.precedenceSeedTemplates);
		assertNotNull(pSum.precedenceSeedTemplates[0]);

		// Over-budget precedence table (> MAX_TOTAL_STATIC_PRECEDENCE_BYTES -> L183) with huge precedence value:
		ATN bigPrecAtn = new ATN(ATNType.PARSER, 2000);
		RuleStartState br0 = new RuleStartState(); RuleStopState bs0 = new RuleStopState(); br0.stopState = bs0;
		addState(bigPrecAtn, br0, 0); addState(bigPrecAtn, bs0, 0);
		StarLoopEntryState bdec = new StarLoopEntryState(); bdec.precedenceRuleDecision = true;
		addState(bigPrecAtn, bdec, 0); bigPrecAtn.defineDecisionState(bdec);
		BasicState ba1 = new BasicState(); BasicState ba2 = new BasicState();
		addState(bigPrecAtn, ba1, 0); addState(bigPrecAtn, ba2, 0);
		bdec.addTransition(new EpsilonTransition(ba1));
		bdec.addTransition(new EpsilonTransition(ba2));
		ba1.addTransition(new PrecedencePredicateTransition(bs0, 500));
		ba2.addTransition(new EpsilonTransition(bs0));
		bigPrecAtn.ruleToStartState = new RuleStartState[] { br0 };
		bigPrecAtn.ruleToStopState = new RuleStopState[] { bs0 };
		bigPrecAtn.decisionToDFA = new DFA[] { new DFA(bdec, 0) };
		ATNStaticSummary bSum = bigPrecAtn.getStaticSummary();
		assertNotNull(bSum);
		assertNull(bSum.precedenceSeedTemplates); // exceeds MAX_TOTAL_STATIC_PRECEDENCE_BYTES (L183)!

		// 2. ArrayPredictionContext.equalsGraph L805 (symmetric (vx == y && vy == x) + open-addressed collision!).
		PredictionContext leaf1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext leaf2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 20);
		ArrayPredictionContext cA = new ArrayPredictionContext(new PredictionContext[] { leaf1, leaf2 }, new int[] { 1, 2 });
		ArrayPredictionContext cB = new ArrayPredictionContext(new PredictionContext[] { leaf1, leaf2 }, new int[] { 1, 2 });
		ArrayPredictionContext cC = new ArrayPredictionContext(new PredictionContext[] { leaf1, leaf2 }, new int[] { 1, 2 });
		// Build diamond parents where (cA, cB) is checked at index 0 and (cB, cA) at index 1 -> hits (vx == y && vy == x)!
		ArrayPredictionContext root1 = new ArrayPredictionContext(
			new PredictionContext[] { cA, cB, cC, cA, cB, cC, cA, cB },
			new int[] { 101, 102, 103, 104, 105, 106, 107, 108 });
		ArrayPredictionContext root2 = new ArrayPredictionContext(
			new PredictionContext[] { cB, cA, cA, cC, cC, cB, cB, cA },
			new int[] { 101, 102, 103, 104, 105, 106, 107, 108 });
		assertTrue(root1.equals(root2));
		assertTrue(root2.equals(root1));

		// 3. FlatParserDfaBuilder L97, L120, L144, L210, L325, L465, L479, L484!
		ATN fAtn = buildTwoDecParserAtn();
		DFA fDfa = fAtn.decisionToDFA[0];
		AtnOptRegistry reg = fAtn.getOptRegistry();
		reg.flatAtnQuiescent = true;
		// Out-of-range decision -> slot == null (L97 & L144)!
		DFA oobDfa = new DFA(fAtn.decisionToState.get(0), 99);
		FlatParserDfaBuilder.onWarmMultiHit(fAtn, oobDfa);
		FlatParserDfaTable aotTbl = new FlatParserDfaTable(
			new byte[] { 0, 0, 0, 0, 0, 0 }, new short[] { -1, -1, -1, -1, -1, -1 }, new short[] { -1, -1 }, 0, 1, 1, false, true);
		oobDfa.s0.set(new DFAState(oobDfa, new ATNConfigSet().clone(true)));
		FlatParserDfaBuilder.onFlatMiss(fAtn, oobDfa, aotTbl);
		// Deferred state wakeDeferred (L120):
		FlatParserDfaTable.DecisionSlot slot0 = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
		assertNotNull(slot0);
		slot0.buildState = FlatParserDfaBuilder.STATE_DEFERRED;
		slot0.observedEdgeTick = 1;
		slot0.edgeTick = 1;
		FlatParserDfaBuilder.onWarmMultiHit(fAtn, fDfa); // curTick == observedEdgeTick -> stays deferred
		assertEquals(FlatParserDfaBuilder.STATE_DEFERRED, slot0.buildState);
		slot0.edgeTick = 2;
		FlatParserDfaBuilder.onWarmMultiHit(fAtn, fDfa); // curTick != observedEdgeTick -> wakes to STATE_WARMING (0)!
		assertEquals(0, slot0.buildState);

		// Build directly on DFA with non-readonly accept state (L479) and high prediction (L484):
		DFAState dfaS0 = new DFAState(fDfa, new ATNConfigSet().clone(true));
		DFAState mutAcc = new DFAState(fDfa, new ATNConfigSet());
		mutAcc.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(1));
		DFAState hiPred = new DFAState(fDfa, new ATNConfigSet().clone(true));
		hiPred.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 5));
		dfaS0.setTarget(1, mutAcc);
		dfaS0.setTarget(2, hiPred);
		fDfa.s0.set(dfaS0);
		FlatParserDfaTable builtTbl = FlatParserDfaBuilder.build(fAtn, fDfa, dfaS0, 1);
		assertNotNull(builtTbl);
		assertEquals(FlatParserDfaTable.EDGE_BAIL, builtTbl.startTrans[2]);
		assertEquals(FlatParserDfaTable.EDGE_BAIL, builtTbl.startTrans[3]);
		assertSame(fDfa, fAtn.decisionToDFA[0]);
	}
}
