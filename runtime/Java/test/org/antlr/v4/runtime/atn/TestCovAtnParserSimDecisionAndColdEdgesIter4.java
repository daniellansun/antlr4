/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.TestCovAtnParserSimPredAndColdIter4.addBasic;
import static org.antlr.v4.runtime.atn.TestCovAtnParserSimPredAndColdIter4.addBlock;
import static org.antlr.v4.runtime.atn.TestCovAtnParserSimPredAndColdIter4.addState;
import static org.antlr.v4.runtime.atn.TestCovAtnParserSimPredAndColdIter4.finalizeParserAtn;
import static org.antlr.v4.runtime.atn.TestCovAtnParserSimPredAndColdIter4.newParserAtn;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 4 deep decision, k=2 predicated/ambiguous/context-sensitive, AOT
 * cold fallback, and {@link ParserATNSimulator} edge-branch coverage suite
 * (split from {@link TestCovAtnParserSimPredAndColdIter4}).
 */
public class TestCovAtnParserSimDecisionAndColdEdgesIter4 {

	private static Parser stubParser(TokenStream ts, final ATN atn, final String[] ruleNames, final String file) {
		Parser p = new Parser(ts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return ruleNames; }
			@Override public String getGrammarFileName() { return file; }
			@Override public ATN getATN() { return atn; }
		};
		p.removeErrorListeners();
		return p;
	}

	private static ATN buildSimplePrecedenceLoopAtn() {
		ATN precAtn = newParserAtn(1, 4);
		RuleStartState pr0 = precAtn.ruleToStartState[0];
		pr0.isPrecedenceRule = true;
		StarLoopEntryState psle = addState(precAtn, new StarLoopEntryState(), 0);
		psle.precedenceRuleDecision = true;
		LoopEndState ple = addState(precAtn, new LoopEndState(), 0);
		StarLoopbackState pslb = addState(precAtn, new StarLoopbackState(), 0);
		psle.loopBackState = pslb;
		ple.loopBackState = pslb;
		precAtn.defineDecisionState(psle);
		BasicState pbody = addBasic(precAtn, 0);
		eps(pr0, psle);
		eps(psle, pbody);
		atom(pbody, pslb, 1);
		eps(psle, ple);
		eps(ple, precAtn.ruleToStopState[0]);
		eps(pslb, psle);
		finalizeParserAtn(precAtn);
		return precAtn;
	}

	@Test
	public void testParserSimDecisionBranchesAndNullParserPaths() {
		ATN atn = newParserAtn(1, 5);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState s0 = atn.ruleToStopState[0];

		BasicBlockStartState d0 = addBlock(atn, 0, true);
		BlockEndState e0 = d0.endState;
		BasicState d0a1 = addBasic(atn, 0);
		BasicState d0a2 = addBasic(atn, 0);
		eps(r0, d0);
		eps(d0, d0a1);
		eps(d0, d0a2);
		atom(d0a1, e0, 1);
		atom(d0a2, e0, 2);

		BasicBlockStartState d1 = addBlock(atn, 0, false);
		BlockEndState e1 = d1.endState;
		BasicState d1a1 = addBasic(atn, 0);
		BasicState d1a2 = addBasic(atn, 0);
		eps(e0, d1);
		eps(d1, d1a1);
		eps(d1, d1a2);
		atom(d1a1, e1, 1);
		atom(d1a2, e1, 2);
		eps(e1, s0);

		finalizeParserAtn(atn);

		// 1. Null-parser simulator exercises parser == null branches in adaptivePredict / LL(1) / prec checks
		CommonTokenStream ts1 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ParserATNSimulator nullSim = new ParserATNSimulator(null, atn);
		assertEquals(1, nullSim.adaptivePredict(ts1, 0, null));
		assertEquals(1, nullSim.adaptivePredict(ts1, 0, ParserRuleContext.emptyContext()));
		nullSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, nullSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));
		nullSim.setPredictionMode(PredictionMode.LL);
		nullSim.optimize_ll1 = false;
		assertEquals(1, nullSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));
		nullSim.force_global_context = true;
		assertEquals(1, nullSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));
		nullSim.force_global_context = false;
		nullSim.optimize_ll1 = true;

		// Subclass simulator with snapshotStartState() == true and enable_global_context_dfa == true
		Parser stub = stubParser(ts1, atn, new String[] { "r0" }, "SimBr.g4");
		ParserATNSimulator snapSim = new ParserATNSimulator(stub, atn) {
			@Override protected boolean snapshotStartState() { return true; }
		};
		snapSim.optimize_ll1 = false;
		snapSim.enable_global_context_dfa = true;
		assertEquals(1, snapSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));
		snapSim.force_global_context = true;
		assertEquals(1, snapSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));

		// 2. reportAmbiguities == true with LL_EXACT_AMBIG_DETECTION
		ParserATNSimulator ambSim = new ParserATNSimulator(stub, atn);
		ambSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ambSim.reportAmbiguities = true;
		assertEquals(1, ambSim.adaptivePredict(ts1, 1, ParserRuleContext.emptyContext()));

		// 3. ATNConfigSet empty/unmerged isEmpty & computeConfigs branches
		ATNConfigSet emptySet = new ATNConfigSet();
		assertTrue(emptySet.isEmpty());
		ATNConfigSet dupSet = new ATNConfigSet();
		dupSet.add(ATNConfig.create(d0a1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		dupSet.add(ATNConfig.create(d0a1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false)));
		assertFalse(dupSet.isEmpty());
		assertEquals(dupSet, dupSet.clone(true));
	}

	@Test
	public void testParserSimK2PredicatedAmbiguousAndContextSensitiveBranches() {
		ATN atn = newParserAtn(3, 6);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState s0 = atn.ruleToStopState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStopState s1 = atn.ruleToStopState[1];
		RuleStartState r2 = atn.ruleToStartState[2];
		RuleStopState s2 = atn.ruleToStopState[2];

		// Decision 0 in r0 (SLL k=2): alt1 = tok 1 tok 2; alt2 = tok 1 tok 3
		BasicBlockStartState d0 = addBlock(atn, 0, true);
		BlockEndState e0 = d0.endState;
		BasicState d0a1 = addBasic(atn, 0);
		BasicState d0a1b = addBasic(atn, 0);
		BasicState d0a2 = addBasic(atn, 0);
		BasicState d0a2b = addBasic(atn, 0);
		eps(r0, d0);
		eps(d0, d0a1);
		eps(d0, d0a2);
		atom(d0a1, d0a1b, 1);
		atom(d0a1b, e0, 2);
		atom(d0a2, d0a2b, 1);
		atom(d0a2b, e0, 3);

		// Decision 1 in r0 (predicated k=2): alt1 = {p0}? tok 1 tok 2; alt2 = {p1}? tok 1 tok 2
		BasicBlockStartState d1 = addBlock(atn, 0, false);
		BlockEndState e1 = d1.endState;
		BasicState d1p1 = addBasic(atn, 0);
		BasicState d1a1 = addBasic(atn, 0);
		BasicState d1a1b = addBasic(atn, 0);
		BasicState d1p2 = addBasic(atn, 0);
		BasicState d1a2 = addBasic(atn, 0);
		BasicState d1a2b = addBasic(atn, 0);
		eps(e0, d1);
		eps(d1, d1p1);
		eps(d1, d1p2);
		d1p1.addTransition(new PredicateTransition(d1a1, 0, 0, false));
		atom(d1a1, d1a1b, 1);
		atom(d1a1b, e1, 2);
		d1p2.addTransition(new PredicateTransition(d1a2, 0, 1, false));
		atom(d1a2, d1a2b, 1);
		atom(d1a2b, e1, 2);

		// Decision 2 in r0 (true local ambiguity k=2): alt1 = tok 1 tok 2; alt2 = tok 1 tok 2
		BasicBlockStartState d2 = addBlock(atn, 0, false);
		BlockEndState e2 = d2.endState;
		BasicState d2a1 = addBasic(atn, 0);
		BasicState d2a1b = addBasic(atn, 0);
		BasicState d2a2 = addBasic(atn, 0);
		BasicState d2a2b = addBasic(atn, 0);
		eps(e1, d2);
		eps(d2, d2a1);
		eps(d2, d2a2);
		atom(d2a1, d2a1b, 1);
		atom(d2a1b, e2, 2);
		atom(d2a2, d2a2b, 1);
		atom(d2a2b, e2, 2);
		eps(e2, s0);

		// Decision 3 in r1 (context-sensitive k=2)
		BasicBlockStartState d3 = addBlock(atn, 1, false);
		BlockEndState e3 = d3.endState;
		BasicState d3a1 = addBasic(atn, 1);
		BasicState d3a1b = addBasic(atn, 1);
		BasicState d3a2 = addBasic(atn, 1);
		eps(r1, d3);
		eps(d3, d3a1);
		eps(d3, d3a2);
		atom(d3a1, d3a1b, 1);
		atom(d3a1b, e3, 2);
		atom(d3a2, e3, 1);
		eps(e3, s1);

		// Caller r2: call r1 -> tok 3
		BasicState callSite = addBasic(atn, 2);
		BasicState afterCall = addBasic(atn, 2);
		eps(r2, callSite);
		callSite.addTransition(new RuleTransition(r1, 1, 0, afterCall));
		atom(afterCall, s2, 3);

		finalizeParserAtn(atn);

		final boolean[] predVals = new boolean[] { true, true };
		CommonTokenStream ts12 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(3, "c"))));
		CommonTokenStream ts13 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(3, "c"))));
		CommonTokenStream tsEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));

		Parser p = new Parser(ts12) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "K2Sim.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				return predVals[predIndex];
			}
		};
		p.removeErrorListeners();

		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		assertEquals(1, sim.adaptivePredict(ts12, 0, null));
		assertEquals(1, sim.adaptivePredict(ts12, 0, null));
		assertEquals(2, sim.adaptivePredict(ts13, 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(ts13, 0, ParserRuleContext.emptyContext()));
		try {
			sim.adaptivePredict(tsEof, 0, ParserRuleContext.emptyContext());
			fail("expected NoViableAltException at EOF");
		}
		catch (NoViableAltException expected) {
			assertEquals(Token.EOF, expected.getOffendingToken().getType());
		}

		assertEquals(1, sim.adaptivePredict(ts12, 1, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.adaptivePredict(ts12, 1, ParserRuleContext.emptyContext()));
		predVals[0] = false;
		assertEquals(2, sim.adaptivePredict(ts12, 1, ParserRuleContext.emptyContext()));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, sim.adaptivePredict(ts12, 1, ParserRuleContext.emptyContext()));
		sim.setPredictionMode(PredictionMode.LL);
		predVals[0] = true;

		sim.reportAmbiguities = true;
		assertEquals(1, sim.adaptivePredict(ts12, 2, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.adaptivePredict(ts12, 2, ParserRuleContext.emptyContext()));
		sim.reportAmbiguities = false;
		assertEquals(1, sim.adaptivePredict(ts12, 2, ParserRuleContext.emptyContext()));

		ParserRuleContext ctxFromR2 = new ParserRuleContext(ParserRuleContext.emptyContext(), callSite.stateNumber);
		assertEquals(1, sim.adaptivePredict(ts12, 3, ctxFromR2));
		assertEquals(1, sim.adaptivePredict(ts12, 3, ctxFromR2));
		assertEquals(2, sim.adaptivePredict(ts13, 3, ctxFromR2));
		sim.enable_global_context_dfa = true;
		assertEquals(1, sim.adaptivePredict(ts12, 3, ctxFromR2));
		assertEquals(1, sim.adaptivePredict(ts12, 3, ctxFromR2));
		sim.enable_global_context_dfa = false;

		atn.decisionToDFA[0].clear();
		ParserATNSimulator snapK2 = new ParserATNSimulator(p, atn) {
			@Override protected boolean snapshotStartState() { return true; }
		};
		assertEquals(1, snapK2.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));

		ATN precAtn = buildSimplePrecedenceLoopAtn();
		Parser precParser = stubParser(ts12, precAtn, new String[] { "r0" }, "PrecSim.g4");
		ParserATNSimulator precSim = new ParserATNSimulator(precParser, precAtn);
		assertEquals(1, precSim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));
		precSim.enable_global_context_dfa = true;
		precSim.force_global_context = true;
		assertEquals(1, precSim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, precSim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));
	}

	@Test
	public void testParserSimRemainingNonAssertReachableBranches() {
		// 1. L723: tryFastSll on precedence DFA with parser != null and la = Token.EOF (-1)
		ATN precAtn = buildSimplePrecedenceLoopAtn();
		CommonTokenStream tsEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		tsEof.fill();
		Parser precParser = stubParser(tsEof, precAtn, new String[] { "r0" }, "PrecEof.g4");
		ParserATNSimulator precSim = new ParserATNSimulator(precParser, precAtn);
		assertEquals(0, precSim.tryFastSll(tsEof, 0));

		// 2. L922: adaptivePredict hits AOT StaticParserDfaDecoder.tryPredictCold(...) > 0!
		ATN aotAtn = newParserAtn(1, 4);
		BasicBlockStartState aotDec = addBlock(aotAtn, 0, false);
		BlockEndState aotEnd = aotDec.endState;
		BasicState aa1 = addBasic(aotAtn, 0);
		BasicState aa2 = addBasic(aotAtn, 0);
		BasicState aa1b = addBasic(aotAtn, 0);
		BasicState aa2b = addBasic(aotAtn, 0);
		eps(aotAtn.ruleToStartState[0], aotDec);
		eps(aotDec, aa1);
		atom(aa1, aa1b, 1);
		atom(aa1b, aotEnd, 2);
		eps(aotDec, aa2);
		atom(aa2, aa2b, 1);
		atom(aa2b, aotEnd, 3);
		eps(aotEnd, aotAtn.ruleToStopState[0]);
		finalizeParserAtn(aotAtn);

		byte[] rawAotBytes = new byte[] {
			0x41, 0x50, 1,
			4, 1, 1, 0,
			1, 1, 0, 0,
			(6 - 1) << 1, 0,
			(6 - 1) << 1, 3,
			0, 3,
			0
		};
		ByteArrayOutputStream rawAot = new ByteArrayOutputStream(rawAotBytes.length);
		rawAot.write(rawAotBytes, 0, rawAotBytes.length);
		final String aotB64 = Base64.getEncoder().encodeToString(rawAot.toByteArray());
		StaticParserDfaSupport.register(aotAtn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return aotB64; }
		});
		CommonTokenStream ts12 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ts12.fill();
		aotAtn.ensureStaticLl1Seeded();
		ParserATNSimulator aotSim = new ParserATNSimulator(null, aotAtn);
		assertEquals(1, aotSim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));

		// 3. L1440: completeAccept k=1 predicated ambiguity with reportAmbiguities && LL_EXACT_AMBIG_DETECTION
		ATN k1PredAtn = newParserAtn(1, 4);
		BasicBlockStartState k1Dec = addBlock(k1PredAtn, 0, false);
		BlockEndState k1End = k1Dec.endState;
		BasicState k1aPre = addBasic(k1PredAtn, 0);
		BasicState k1bPre = addBasic(k1PredAtn, 0);
		BasicState k1a = addBasic(k1PredAtn, 0);
		BasicState k1b = addBasic(k1PredAtn, 0);
		eps(k1PredAtn.ruleToStartState[0], k1Dec);
		eps(k1Dec, k1aPre);
		k1aPre.addTransition(new PredicateTransition(k1a, 0, 0, false));
		atom(k1a, k1End, 1);
		eps(k1Dec, k1bPre);
		k1bPre.addTransition(new PredicateTransition(k1b, 0, 1, false));
		atom(k1b, k1End, 1);
		eps(k1End, k1PredAtn.ruleToStopState[0]);
		finalizeParserAtn(k1PredAtn);
		Parser k1Parser = new Parser(ts12) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "K1Pred.g4"; }
			@Override public ATN getATN() { return k1PredAtn; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		};
		k1Parser.removeErrorListeners();
		ParserATNSimulator k1Sim = new ParserATNSimulator(k1Parser, k1PredAtn);
		k1Sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		k1Sim.reportAmbiguities = true;
		assertEquals(1, k1Sim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, k1Sim.adaptivePredict(ts12, 0, ParserRuleContext.emptyContext()));

		// 4. L1818 (dfa.decision < 0) & L1822 (t > atn.maxTokenType) in execATN
		ATN wildAtn = newParserAtn(1, 2);
		BasicBlockStartState wDec = addBlock(wildAtn, 0, false);
		BlockEndState wEnd = wDec.endState;
		BasicState wa1 = addBasic(wildAtn, 0);
		BasicState wa2 = addBasic(wildAtn, 0);
		eps(wildAtn.ruleToStartState[0], wDec);
		eps(wDec, wa1);
		atom(wa1, wEnd, 1);
		atom(wa1, wEnd, 9);
		eps(wDec, wa2);
		atom(wa2, wEnd, 2);
		eps(wEnd, wildAtn.ruleToStopState[0]);
		finalizeParserAtn(wildAtn);
		ParserATNSimulator wildSim = new ParserATNSimulator(null, wildAtn);
		DFA negDecDfa = new DFA(wDec, -1);
		CommonTokenStream ts1 = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "a"))));
		ts1.fill();
		SimulatorState negS0 = wildSim.computeStartState(negDecDfa, ParserRuleContext.emptyContext(), false);
		assertEquals(1, wildSim.execATN(negDecDfa, ts1, 0, negS0));
		CommonTokenStream tsHigh = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(9, "hi"))));
		tsHigh.fill();
		SimulatorState wildS0 = wildSim.computeStartState(wildAtn.decisionToDFA[0], ParserRuleContext.emptyContext(), false);
		assertEquals(1, wildSim.execATN(wildAtn.decisionToDFA[0], tsHigh, 0, wildS0));

		// 5. L1848 (!dipsIntoOuterContext && !isExactConflict) in execATN
		ATN nonExactAtn = newParserAtn(2, 4);
		RuleStartState nr0 = nonExactAtn.ruleToStartState[0];
		RuleStartState nr1 = nonExactAtn.ruleToStartState[1];
		BasicBlockStartState neDec = addBlock(nonExactAtn, 0, false);
		BlockEndState neEnd = neDec.endState;
		BasicState c1 = addBasic(nonExactAtn, 0);
		BasicState f1 = addBasic(nonExactAtn, 0);
		BasicState c2 = addBasic(nonExactAtn, 0);
		BasicState f2 = addBasic(nonExactAtn, 0);
		eps(nr0, neDec);
		eps(neDec, c1);
		c1.addTransition(new RuleTransition(nr1, 1, 0, f1));
		atom(f1, neEnd, 2);
		eps(neDec, c2);
		c2.addTransition(new RuleTransition(nr1, 1, 0, f2));
		atom(f2, neEnd, 3);
		eps(neEnd, nr0.stopState);
		BasicState r1a = addBasic(nonExactAtn, 1);
		atom(nr1, r1a, 1);
		atom(r1a, nr1.stopState, 1);
		finalizeParserAtn(nonExactAtn);
		CommonTokenStream ts112 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ts112.fill();
		ParserATNSimulator neSim = new ParserATNSimulator(null, nonExactAtn);
		assertEquals(1, neSim.adaptivePredict(ts112, 0, ParserRuleContext.emptyContext()));

		// 6. L1910 (precedence && parser == null in execATN conflict retry)
		ATN precConfAtn = newParserAtn(1, 4);
		RuleStartState pcr = precConfAtn.ruleToStartState[0];
		pcr.isPrecedenceRule = true;
		StarLoopEntryState pcDec = addState(precConfAtn, new StarLoopEntryState(), 0);
		pcDec.precedenceRuleDecision = true;
		precConfAtn.defineDecisionState(pcDec);
		BasicState pca1 = addBasic(precConfAtn, 0);
		BasicState pca2 = addBasic(precConfAtn, 0);
		eps(pcr, pcDec);
		eps(pcDec, pca1);
		atom(pca1, pcr.stopState, 1);
		eps(pcDec, pca2);
		atom(pca2, pcr.stopState, 1);
		finalizeParserAtn(precConfAtn);
		ParserATNSimulator nullPrecSim = new ParserATNSimulator(null, precConfAtn);
		DFA pcDfa = precConfAtn.decisionToDFA[0];
		ATNConfigSet pcStartCfg = new ATNConfigSet();
		pcStartCfg.add(ATNConfig.create(pca1, 1, PredictionContext.EMPTY_LOCAL));
		pcStartCfg.add(ATNConfig.create(pca2, 2, PredictionContext.EMPTY_LOCAL));
		DFAState pcS0 = pcDfa.addState(new DFAState(pcDfa, pcStartCfg.clone(true)));
		SimulatorState pcSimState = new SimulatorState(ParserRuleContext.emptyContext(), pcS0, false, ParserRuleContext.emptyContext());
		nullPrecSim.userWantsCtxSensitive = true;
		assertEquals(1, nullPrecSim.execATN(pcDfa, ts1, 0, pcSimState));

		// 7. L2338 (remainingGlobalContext == null in buildFullContextInitial)
		ParserRuleContext nullParentCtx = new ParserRuleContext(null, c1.stateNumber);
		PredictionContext builtCtx = neSim.buildFullContextInitial(nullParentCtx, new PredictionContextCache());
		assertEquals(f1.stateNumber, builtCtx.getReturnState(0));

		// 8. L2603 (predPredictions == null in predicateDFAState)
		ParserATNSimulator nullPredSim = new ParserATNSimulator(k1Parser, k1PredAtn) {
			@Override
			protected DFAState.PredPrediction[] getPredicatePredictions(BitSet ambigAlts, SemanticContext[] altToPred) {
				return null;
			}
		};
		ATNConfigSet pCs = new ATNConfigSet();
		pCs.add(ATNConfig.create(k1a, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		pCs.add(ATNConfig.create(k1b, 2, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false)));
		BitSet ambig = new BitSet();
		ambig.set(1);
		ambig.set(2);
		pCs.setConflictInfo(new ConflictInfo(ambig, true));
		DFAState pDfaState = new DFAState(k1PredAtn.decisionToDFA[0], pCs.clone(true));
		assertNull(nullPredSim.predicateDFAState(pDfaState, pCs, 2));
	}
}
