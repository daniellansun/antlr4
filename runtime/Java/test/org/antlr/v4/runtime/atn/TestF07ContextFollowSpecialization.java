/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Exhaustive soundness, sentinel, tail-call, and runtime-guard tests for Phase
 * P2A {@code F07-1Hop} ({@link ContextFollowAnalyzer} and
 * {@link ATN#LL1_CHECK_CTX_FOLLOW}).
 */
public class TestF07ContextFollowSpecialization {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;
	private static final int TOK_E = 5;

	private static final class FollowFixture {
		final ATN atn;
		final int invConflict;
		final int invDisambig;
		final int invTailInParent;
		final int invGrandparent;
		final int invGrandparentConflict;
		final int invPredCaller;

		FollowFixture(ATN atn, int invConflict, int invDisambig,
					  int invTailInParent, int invGrandparent,
					  int invGrandparentConflict, int invPredCaller) {
			this.atn = atn;
			this.invConflict = invConflict;
			this.invDisambig = invDisambig;
			this.invTailInParent = invTailInParent;
			this.invGrandparent = invGrandparent;
			this.invGrandparentConflict = invGrandparentConflict;
			this.invPredCaller = invPredCaller;
		}
	}

	/**
	 * Builds a multi-caller ATN exercising all {@code F07-1Hop} paths:
	 * <ul>
	 *   <li>Rule 0 ({@code sub}): decision 0 = {@code alt 1: A | alt 2: eps} (reaches RuleStop(0));</li>
	 *   <li>Rule 1 ({@code callerConflict}): {@code sub A} (global FOLLOW gets A -> collision!);</li>
	 *   <li>Rule 2 ({@code callerDisambig}): {@code sub B} (A -> alt 1, B -> alt 2);</li>
	 *   <li>Rule 3 ({@code tailWrapper}): {@code sub} (optimized tail call!);</li>
	 *   <li>Rule 4 ({@code grandparent}): {@code tailWrapper C} (C -> alt 2 via tail unwrap!);</li>
	 *   <li>Rule 5 ({@code predCaller}): {@code sub {pred}? A} (predicate in caller blocks alt 1 under predCaller!).</li>
	 * </ul>
	 */
	private static FollowFixture buildFollowFixture() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState[] starts = new RuleStartState[6];
		RuleStopState[] stops = new RuleStopState[6];
		for (int r = 0; r < 6; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]);
			atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// Rule 0: dec 0 -> alt 1: A -> stop[0] | alt 2: eps -> stop[0]
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState alt1 = new BasicState(); alt1.ruleIndex = 0;
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0End); atn.addState(alt1); atn.addState(alt2);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(alt1));
		d0.addTransition(new EpsilonTransition(alt2));
		alt1.addTransition(new AtomTransition(d0End, TOK_A));
		alt2.addTransition(new EpsilonTransition(d0End));
		d0End.addTransition(new EpsilonTransition(stops[0]));

		// Rule 1: callerConflict -> sub A
		BasicState invConf = new BasicState(); invConf.ruleIndex = 1;
		BasicState folConf = new BasicState(); folConf.ruleIndex = 1;
		atn.addState(invConf); atn.addState(folConf);
		starts[1].addTransition(new EpsilonTransition(invConf));
		invConf.addTransition(new RuleTransition(starts[0], 0, 0, folConf));
		folConf.addTransition(new AtomTransition(stops[1], TOK_A));
		stops[0].addTransition(new EpsilonTransition(folConf));

		// Rule 2: callerDisambig -> sub B
		BasicState invDis = new BasicState(); invDis.ruleIndex = 2;
		BasicState folDis = new BasicState(); folDis.ruleIndex = 2;
		atn.addState(invDis); atn.addState(folDis);
		starts[2].addTransition(new EpsilonTransition(invDis));
		invDis.addTransition(new RuleTransition(starts[0], 0, 0, folDis));
		folDis.addTransition(new AtomTransition(stops[2], TOK_B));
		stops[0].addTransition(new EpsilonTransition(folDis));

		// Rule 3: tailWrapper -> sub (optimized tail call!)
		BasicState invTail = new BasicState(); invTail.ruleIndex = 3;
		atn.addState(invTail);
		starts[3].addTransition(new EpsilonTransition(invTail));
		RuleTransition rtTail = new RuleTransition(starts[0], 0, 0, stops[3]);
		rtTail.tailCall = true;
		rtTail.optimizedTailCall = true;
		invTail.addTransition(rtTail);
		stops[0].addTransition(new EpsilonTransition(stops[3]));

		// Rule 4: grandparent -> tailWrapper C | tailWrapper A (second branch puts TOK_A into followOver[3]!)
		BasicState invGp = new BasicState(); invGp.ruleIndex = 4;
		BasicState folGp = new BasicState(); folGp.ruleIndex = 4;
		BasicState invGpConf = new BasicState(); invGpConf.ruleIndex = 4;
		BasicState folGpConf = new BasicState(); folGpConf.ruleIndex = 4;
		atn.addState(invGp); atn.addState(folGp); atn.addState(invGpConf); atn.addState(folGpConf);
		starts[4].addTransition(new EpsilonTransition(invGp));
		invGp.addTransition(new RuleTransition(starts[3], 3, 0, folGp));
		folGp.addTransition(new AtomTransition(stops[4], TOK_C));
		stops[3].addTransition(new EpsilonTransition(folGp));
		starts[4].addTransition(new EpsilonTransition(invGpConf));
		invGpConf.addTransition(new RuleTransition(starts[3], 3, 0, folGpConf));
		folGpConf.addTransition(new AtomTransition(stops[4], TOK_A));
		stops[3].addTransition(new EpsilonTransition(folGpConf));

		// Rule 5: predCaller -> sub {pred}? A
		BasicState invPred = new BasicState(); invPred.ruleIndex = 5;
		BasicState folPred = new BasicState(); folPred.ruleIndex = 5;
		BasicState afterPred = new BasicState(); afterPred.ruleIndex = 5;
		atn.addState(invPred); atn.addState(folPred); atn.addState(afterPred);
		starts[5].addTransition(new EpsilonTransition(invPred));
		invPred.addTransition(new RuleTransition(starts[0], 0, 0, folPred));
		folPred.addTransition(new PredicateTransition(afterPred, 5, 0, false));
		afterPred.addTransition(new AtomTransition(stops[5], TOK_A));
		stops[0].addTransition(new EpsilonTransition(folPred));

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return new FollowFixture(atn, invConf.stateNumber, invDis.stateNumber,
			invTail.stateNumber, invGp.stateNumber, invGpConf.stateNumber, invPred.stateNumber);
	}

	private static CommonTokenStream streamOf(int... types) {
		Token[] arr = new Token[types.length];
		for (int i = 0; i < types.length; i++) {
			arr[i] = new CommonToken(types[i], "t" + types[i]);
		}
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.asList(arr)));
		cts.fill();
		return cts;
	}

	private static Parser makeParser(final ATN atn, TokenStream stream) {
		return new Parser(stream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "D", "E" }; }
			@Override public String[] getRuleNames() { return new String[] { "sub", "c1", "c2", "c3", "c4", "c5" }; }
			@Override public String getGrammarFileName() { return "F07.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext l, int r, int p) { return true; }
		};
	}

	@Test
	public void testContextFollowSentinelDispatchTailCallAndAllRuntimeGuards() {
		FollowFixture fx = buildFollowFixture();
		ATN atn = fx.atn;
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertNull("F07-1Hop ContextFollowTable must stay null until first LL 0xFD probe", summary.contextFollowTable);
		assertEquals("TOK_A must carry 0xFD sentinel due to callerConflict vs callerDisambig",
			ATN.LL1_CHECK_CTX_FOLLOW, summary.ll1SeedTemplate[TOK_A] & 0xFF);
		// TOK_B and TOK_C are unambiguous globally (only alt 2 reaches stop) -> direct static LL(1) alt 2!
		assertEquals(2, summary.ll1SeedTemplate[TOK_B] & 0xFF);
		assertEquals(2, summary.ll1SeedTemplate[TOK_C] & 0xFF);
		// 0xFD must decode to 0 and stay hidden from public LL1Table map view!
		assertEquals(0, ATN.Ll1Table.decode(ATN.LL1_CHECK_CTX_FOLLOW));
		assertEquals(0, summary.getStaticLl1Alt(0, TOK_A));
		atn.ensureStaticLl1Seeded();
		assertEquals(ATN.LL1_CHECK_CTX_FOLLOW, atn.ll1Table.probe(0, TOK_A));
		assertNull("0xFD must be hidden from ATN.LL1Table map view", atn.LL1Table.get(Integer.valueOf(TOK_A)));

		CommonTokenStream sAA = streamOf(TOK_A, TOK_A);
		CommonTokenStream sAB = streamOf(TOK_A, TOK_B);
		Parser parser = makeParser(atn, sAB);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.SLL);
		parser.setInterpreter(sim);

		// tryFastLl1, tryFastSll, and SLL probe MUST skip 0xFD cleanly without allocating ContextFollowTable!
		assertEquals(0, sim.tryFastLl1(sAB, 0));
		assertEquals(0, sim.tryFastSll(sAB, 0));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ParserRuleContext.EMPTY, TOK_A));
		assertNull("SLL-only paths must never allocate ContextFollowTable", summary.contextFollowTable);
		sim.setPredictionMode(PredictionMode.LL);

		// 1. Disambiguated caller (callerDisambig -> sub B) on TOK_A hits 0xFD -> lazily builds dec 0 -> alt 1 with ZERO DFA build!
		ParserRuleContext ctxDisambig = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invDisambig);
		assertEquals(1, sim.adaptivePredict(sAB, 0, ctxDisambig));
		assertNotNull("First LL 0xFD probe must lazily initialize ContextFollowTable", summary.contextFollowTable);
		assertNotNull(summary.contextFollowTable.byDecision.get(0));
		assertNull("0xFD hit in LL mode must bypass DFA construction (dumpDFA visibility shift)",
			atn.decisionToDFA[0].s0.get());

		// 2. Root call (EMPTY, invokingState == -1) on TOK_A hits 0xFD -> alt 1 with ZERO DFA build!
		assertEquals(1, sim.adaptivePredict(sAB, 0, ParserRuleContext.EMPTY));
		assertNull(atn.decisionToDFA[0].s0.get());

		// 3. Optimized tail-call chain (grandparent -> tailWrapper -> sub):
		//    with optimize_tail_calls=true, skipOptimizedTailCallsFast unwraps invTail -> invGrandparent -> alt 1!
		//    And conflicting grandparent (tailWrapper A) unwraps invTail -> invGrandparentConflict -> 0 (miss)!
		ParserRuleContext ctxGp = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invGrandparent);
		ParserRuleContext ctxTail = new ParserRuleContext(ctxGp, fx.invTailInParent);
		assertEquals(1, sim.adaptivePredict(sAB, 0, ctxTail));
		assertNull("Tail-call unwrapped 0xFD hit must bypass DFA construction", atn.decisionToDFA[0].s0.get());
		ParserRuleContext ctxGpConf = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invGrandparentConflict);
		ParserRuleContext ctxTailConf = new ParserRuleContext(ctxGpConf, fx.invTailInParent);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxTailConf, TOK_A));

		// 4. With optimize_tail_calls=false, invTail is NOT skipped by tail-call unwrapping,
		//    and EF7 multi-hop guard walks through pass frame invTail -> invGrandparent -> alt 1
		//    while conflicting grandparent (invGrandparentConflict) still defers cleanly (0)!
		sim.optimize_tail_calls = false;
		assertEquals(1, ContextFollowAnalyzer.probe(sim, 0, ctxTail, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxTailConf, TOK_A));
		sim.optimize_tail_calls = true;

		// 5. Conflicting caller (callerConflict -> sub A) & predCaller ({pred}? A) MUST miss 0xFD!
		ParserRuleContext ctxConf = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invConflict);
		ParserRuleContext ctxPred = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invPredCaller);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxConf, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxPred, TOK_A));
		// Unknown invokingState in DecisionTable & out-of-range decision miss cleanly
		assertEquals(0, summary.contextFollowTable.byDecision.get(0).get(9999, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, -1, ctxDisambig, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 99, ctxDisambig, TOK_A));

		// 6. Verify ALL mandatory runtime guards disable 0xFD!
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, null, TOK_A));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxDisambig, TOK_A));
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxDisambig, TOK_A));
		sim.setPredictionMode(PredictionMode.LL);
		sim.reportAmbiguities = true;
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxDisambig, TOK_A));
		sim.reportAmbiguities = false;
		BaseErrorListener ctxSensListener = new BaseErrorListener() {
			@Override
			public void reportContextSensitivity(Parser r, DFA d, int s, int e, int p, SimulatorState st) {
			}
		};
		parser.addErrorListener(ctxSensListener);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxDisambig, TOK_A));
		parser.removeErrorListener(ctxSensListener);

		// 7. Conflicting caller falls through 0xFD -> live DFA / full-context LL predicts accurately!
		//    On input [A, A] inside callerConflict (sub A): alt 1 matches A then caller matches A -> alt 1!
		//    On input [A] (only 1 A, followed by EOF) inside callerConflict (sub A): alt 2 (eps) lets caller match A -> alt 2!
		assertEquals(1, sim.adaptivePredict(sAA, 0, ctxConf));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A), 0, ctxConf));
		// 4-arg adaptivePredict (tryLL1Prediction) also skips 0xFD cleanly without NVA!
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A), 0, ctxConf, false));
	}

	@Test
	public void testPredicateSafetyExclusionsAndRuleTransitionLocalSets() {
		// Build ATN with 4 decisions:
		//   dec 0 (rule 0): alt 1 = {pred}? A | alt 2 = eps (predicate at depth 0 blocks Under!)
		//   dec 1 (rule 1, nonGreedy=true): excluded!
		//   dec 2 (rule 1, sll=true): excluded!
		//   dec 3 (rule 2): alt 1 = RuleTransition(helperRule3: nullable + B) | alt 2 = direct AtomTransition(C) | alt 3 = eps
		//     called by rule 4 (rule2 B) and rule 4b (rule2 D) -> B collides globally, disambiguated under rule 4b!
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState[] starts = new RuleStartState[6];
		RuleStopState[] stops = new RuleStopState[6];
		for (int r = 0; r < 6; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]); atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// dec 0 (predicated alt 1: {pred}? A | alt 2: eps)
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0e = new BlockEndState(); d0e.ruleIndex = 0; d0.endState = d0e;
		BasicState d0a1 = new BasicState(); d0a1.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0e); atn.addState(d0a1);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new PredicateTransition(d0a1, 0, 0, false));
		d0.addTransition(new EpsilonTransition(d0e));
		d0a1.addTransition(new AtomTransition(d0e, TOK_A));
		d0e.addTransition(new EpsilonTransition(stops[0]));
		// Caller of rule 0 followed by A and another followed by D
		BasicState inv0a = new BasicState(); inv0a.ruleIndex = 5;
		BasicState fol0a = new BasicState(); fol0a.ruleIndex = 5;
		BasicState inv0b = new BasicState(); inv0b.ruleIndex = 5;
		BasicState fol0b = new BasicState(); fol0b.ruleIndex = 5;
		atn.addState(inv0a); atn.addState(fol0a); atn.addState(inv0b); atn.addState(fol0b);
		starts[5].addTransition(new EpsilonTransition(inv0a));
		starts[5].addTransition(new EpsilonTransition(inv0b));
		inv0a.addTransition(new RuleTransition(starts[0], 0, 0, fol0a));
		fol0a.addTransition(new AtomTransition(stops[5], TOK_A));
		inv0b.addTransition(new RuleTransition(starts[0], 0, 0, fol0b));
		fol0b.addTransition(new AtomTransition(stops[5], TOK_D));
		stops[0].addTransition(new EpsilonTransition(fol0a));
		stops[0].addTransition(new EpsilonTransition(fol0b));

		// dec 1 (nonGreedy) & dec 2 (sll=true) on rule 1
		BasicBlockStartState d1 = new BasicBlockStartState(); d1.ruleIndex = 1; d1.nonGreedy = true;
		BasicBlockStartState d2 = new BasicBlockStartState(); d2.ruleIndex = 1; d2.sll = true;
		atn.addState(d1); atn.addState(d2);
		atn.defineDecisionState(d1); atn.defineDecisionState(d2);
		d1.addTransition(new AtomTransition(stops[1], TOK_A));
		d1.addTransition(new EpsilonTransition(stops[1]));
		d2.addTransition(new AtomTransition(stops[1], TOK_A));
		d2.addTransition(new EpsilonTransition(stops[1]));

		// Rule 3 (helper): nullable, accepts B or eps
		starts[3].addTransition(new AtomTransition(stops[3], TOK_B));
		starts[3].addTransition(new EpsilonTransition(stops[3]));

		// dec 3 (rule 2): alt 1 = RuleTransition(rule 3 -> stop[2]) | alt 2 = direct Atom(C) -> stop[2]
		// Notice alt 1 reaches stop[2] (since rule 3 is nullable) AND locally accepts B!
		BasicBlockStartState d3 = new BasicBlockStartState(); d3.ruleIndex = 2;
		atn.addState(d3);
		atn.defineDecisionState(d3);
		starts[2].addTransition(new EpsilonTransition(d3));
		d3.addTransition(new RuleTransition(starts[3], 3, 0, stops[2]));
		d3.addTransition(new AtomTransition(stops[2], TOK_C));
		stops[3].addTransition(new EpsilonTransition(stops[2]));

		// Rule 4 calls rule 2 in two places: one followed by C (conflicts with alt 2 on C), one followed by E (resolves C -> alt 2, E -> alt 1!)
		BasicState inv2c = new BasicState(); inv2c.ruleIndex = 4;
		BasicState fol2c = new BasicState(); fol2c.ruleIndex = 4;
		BasicState inv2e = new BasicState(); inv2e.ruleIndex = 4;
		BasicState fol2e = new BasicState(); fol2e.ruleIndex = 4;
		atn.addState(inv2c); atn.addState(fol2c); atn.addState(inv2e); atn.addState(fol2e);
		starts[4].addTransition(new EpsilonTransition(inv2c));
		starts[4].addTransition(new EpsilonTransition(inv2e));
		inv2c.addTransition(new RuleTransition(starts[2], 2, 0, fol2c));
		fol2c.addTransition(new AtomTransition(stops[4], TOK_C));
		inv2e.addTransition(new RuleTransition(starts[2], 2, 0, fol2e));
		fol2e.addTransition(new AtomTransition(stops[4], TOK_E));
		stops[2].addTransition(new EpsilonTransition(fol2c));
		stops[2].addTransition(new EpsilonTransition(fol2e));

		atn.freezeStatesSnapshot();
		atn.clearDFA();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertNull("ContextFollowTable must remain null until first LL 0xFD probe", summary.contextFollowTable);
		// dec 1 (nonGreedy) & dec 2 (sll=true) MUST NOT carry 0xFD!
		assertFalse((summary.ll1SeedTemplate[1 * summary.ll1Stride + TOK_A] & 0xFF) == ATN.LL1_CHECK_CTX_FOLLOW);
		assertFalse((summary.ll1SeedTemplate[2 * summary.ll1Stride + TOK_A] & 0xFF) == ATN.LL1_CHECK_CTX_FOLLOW);
		// dec 3 (RuleTransition + AtomTransition): TOK_C carries candidate 0xFD
		assertEquals(ATN.LL1_CHECK_CTX_FOLLOW, summary.ll1SeedTemplate[3 * summary.ll1Stride + TOK_C] & 0xFF);

		CommonTokenStream cs = streamOf(TOK_C, TOK_E);
		Parser p = makeParser(atn, cs);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		sim.setPredictionMode(PredictionMode.LL);
		ParserRuleContext ctx2e = new ParserRuleContext(ParserRuleContext.EMPTY, inv2e.stateNumber);
		ParserRuleContext ctx2c = new ParserRuleContext(ParserRuleContext.EMPTY, inv2c.stateNumber);
		// Probing ONLY decision 3 must lazily compute ONLY decision 3, leaving unprobed decisions 0, 1, 2 null!
		assertEquals(2, ContextFollowAnalyzer.probe(sim, 3, ctx2e, TOK_C));
		assertEquals(2, ContextFollowAnalyzer.probe(sim, 3, ParserRuleContext.EMPTY, TOK_C));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 3, ctx2c, TOK_C));
		assertNotNull(summary.contextFollowTable);
		assertNotNull(summary.contextFollowTable.byDecision.get(3));
		assertNull("Unprobed decision 0 must remain null (0 B allocated)", summary.contextFollowTable.byDecision.get(0));
		assertNull("Unprobed decision 1 must remain null (0 B allocated)", summary.contextFollowTable.byDecision.get(1));
		assertNull("Unprobed decision 2 must remain null (0 B allocated)", summary.contextFollowTable.byDecision.get(2));

		// Probing predicated dec 0 ({pred}? A | eps) MUST NOT disambiguate and caches DecisionTable.EMPTY!
		ParserRuleContext ctx0b = new ParserRuleContext(ParserRuleContext.EMPTY, inv0b.stateNumber);
		assertEquals("Predicated alt must never disambiguate via F07", 0, ContextFollowAnalyzer.probe(sim, 0, ctx0b, TOK_A));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, summary.contextFollowTable.byDecision.get(0));
		assertEquals(0, ContextFollowAnalyzer.DecisionTable.EMPTY.get(inv0b.stateNumber, TOK_A));
		// Probing excluded dec 1 (nonGreedy) & dec 2 (sll) caches DecisionTable.EMPTY!
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 1, ctx0b, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 2, ctx0b, TOK_A));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, summary.contextFollowTable.byDecision.get(1));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, summary.contextFollowTable.byDecision.get(2));

		// Direct non-LL(1) ATN with zero nullable decisions keeps contextFollowTable null & caches EMPTY if probed
		ATN noNullAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ns = new RuleStartState(); ns.ruleIndex = 0;
		RuleStopState ne = new RuleStopState(); ne.ruleIndex = 0; ns.stopState = ne;
		BasicBlockStartState nd = new BasicBlockStartState(); nd.ruleIndex = 0;
		noNullAtn.addState(ns); noNullAtn.addState(ne); noNullAtn.addState(nd);
		noNullAtn.ruleToStartState = new RuleStartState[] { ns };
		noNullAtn.ruleToStopState = new RuleStopState[] { ne };
		noNullAtn.defineDecisionState(nd);
		ns.addTransition(new EpsilonTransition(nd));
		nd.addTransition(new AtomTransition(ne, 1));
		nd.addTransition(new AtomTransition(ne, 2));
		noNullAtn.freezeStatesSnapshot();
		ATNStaticSummary noNullSum = noNullAtn.getStaticSummary();
		assertNull("Grammar with zero nullable-FOLLOW conflicts must keep contextFollowTable null",
			noNullSum.contextFollowTable);
		Parser np = makeParser(noNullAtn, streamOf(1));
		ParserATNSimulator nsim = new ParserATNSimulator(np, noNullAtn);
		nsim.setPredictionMode(PredictionMode.LL);
		assertEquals(0, ContextFollowAnalyzer.probe(nsim, 0, ParserRuleContext.EMPTY, 1));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, noNullSum.contextFollowTable.byDecision.get(0));
	}

	@Test
	public void testPrecedenceSentinelCoexistencePriorityAndStaleEpochGuard() {
		// 1. Verify an ATN with BOTH an inner precedence block (0xFE) AND a nullable-FOLLOW decision (0xFD)
		//    coexists cleanly in ATNStaticSummary (PrecedenceLL1Analyzer runs before ContextFollowAnalyzer):
		//    - Rule 0 (dec 0): alt 1 = PrecedencePredicate(2) -> TOK_A | alt 2 = TOK_B (non-nullable -> 0xFE on TOK_A)
		//    - Rule 1 (dec 1): alt 1 = TOK_C | alt 2 = eps -> stop[1], called by rule 2 (sub C) & rule 3 (sub D) -> 0xFD on TOK_C!
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState[] starts = new RuleStartState[4];
		RuleStopState[] stops = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]); atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// dec 0 (rule 0): inner precedence block
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState d0AfterPrec = new BasicState(); d0AfterPrec.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0End); atn.addState(d0AfterPrec);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new PrecedencePredicateTransition(d0AfterPrec, 2));
		d0AfterPrec.addTransition(new AtomTransition(d0End, TOK_A));
		d0.addTransition(new AtomTransition(d0End, TOK_B));
		d0End.addTransition(new EpsilonTransition(stops[0]));

		// dec 1 (rule 1): nullable-FOLLOW decision resolved by F07-1Hop
		BasicBlockStartState d1 = new BasicBlockStartState(); d1.ruleIndex = 1;
		BlockEndState d1End = new BlockEndState(); d1End.ruleIndex = 1; d1.endState = d1End;
		atn.addState(d1); atn.addState(d1End);
		atn.defineDecisionState(d1);
		starts[1].addTransition(new EpsilonTransition(d1));
		d1.addTransition(new AtomTransition(d1End, TOK_C));
		d1.addTransition(new EpsilonTransition(d1End));
		d1End.addTransition(new EpsilonTransition(stops[1]));

		BasicState inv1 = new BasicState(); inv1.ruleIndex = 2;
		BasicState fol1 = new BasicState(); fol1.ruleIndex = 2;
		BasicState inv2 = new BasicState(); inv2.ruleIndex = 3;
		BasicState fol2 = new BasicState(); fol2.ruleIndex = 3;
		atn.addState(inv1); atn.addState(fol1); atn.addState(inv2); atn.addState(fol2);
		starts[2].addTransition(new EpsilonTransition(inv1));
		inv1.addTransition(new RuleTransition(starts[1], 1, 0, fol1));
		fol1.addTransition(new AtomTransition(stops[2], TOK_C));
		stops[1].addTransition(new EpsilonTransition(fol1));
		starts[3].addTransition(new EpsilonTransition(inv2));
		inv2.addTransition(new RuleTransition(starts[1], 1, 0, fol2));
		fol2.addTransition(new AtomTransition(stops[3], TOK_D));
		stops[1].addTransition(new EpsilonTransition(fol2));

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertEquals("Inner precedence block must stamp 0xFE",
			ATN.LL1_CHECK_PRECEDENCE, summary.ll1SeedTemplate[0 * summary.ll1Stride + TOK_A] & 0xFF);
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(0, 2, TOK_A));
		assertEquals("Nullable-FOLLOW decision must stamp 0xFD",
			ATN.LL1_CHECK_CTX_FOLLOW, summary.ll1SeedTemplate[1 * summary.ll1Stride + TOK_C] & 0xFF);
		assertNull("ContextFollowTable must remain null until first LL probe", summary.contextFollowTable);
		Parser cp = makeParser(atn, streamOf(TOK_C, TOK_D));
		ParserATNSimulator csim = new ParserATNSimulator(cp, atn);
		csim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, ContextFollowAnalyzer.probe(csim, 1, new ParserRuleContext(ParserRuleContext.EMPTY, inv2.stateNumber), TOK_C));
		assertNotNull(summary.contextFollowTable);
		assertNull("Unprobed decision 0 must remain null", summary.contextFollowTable.byDecision.get(0));
		assertEquals(1, summary.contextFollowTable.byDecision.get(1).get(inv2.stateNumber, TOK_C));

		// 2. Verify ContextFollowAnalyzer.probe rejects a stale staticSummary after structural mutation (both before & after lazy init)!
		FollowFixture fx = buildFollowFixture();
		ATN mutAtn = fx.atn;
		ATNStaticSummary mutSum = mutAtn.getStaticSummary();
		CommonTokenStream sAB = streamOf(TOK_A, TOK_B);
		Parser p = makeParser(mutAtn, sAB);
		ParserATNSimulator sim = new ParserATNSimulator(p, mutAtn);
		sim.setPredictionMode(PredictionMode.LL);
		ParserRuleContext ctxDis = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invDisambig);
		assertEquals(1, ContextFollowAnalyzer.probe(sim, 0, ctxDis, TOK_A));
		// Mutate ATN structure -> bumps structuralEpoch without recomputing staticSummary
		BasicState extra = new BasicState(); extra.ruleIndex = 0;
		mutAtn.addState(extra);
		assertEquals("probe must reject stale staticSummary when structuralEpoch advances",
			0, ContextFollowAnalyzer.probe(sim, 0, ctxDis, TOK_A));
		// Also test stale epoch BEFORE lazy init (contextFollowTable still null)
		FollowFixture fx2 = buildFollowFixture();
		ATNStaticSummary sum2 = fx2.atn.getStaticSummary();
		assertNull(sum2.contextFollowTable);
		BasicState extra2 = new BasicState(); extra2.ruleIndex = 0;
		fx2.atn.addState(extra2);
		assertNull("Stale ATNStaticSummary must not initialize ContextFollowTable", sum2.getOrCreateContextFollowTable(fx2.atn));
		assertNull(sum2.contextFollowTable);
		// Calling invalidateClosureTables drops staticSummary completely and re-creates cleanly on next summary
		fx2.atn.invalidateClosureTables();
		assertNull(fx2.atn.staticSummary);
		ATNStaticSummary freshSum = fx2.atn.getStaticSummary();
		assertNull(freshSum.contextFollowTable);
		Parser p2 = makeParser(fx2.atn, sAB);
		ParserATNSimulator sim2 = new ParserATNSimulator(p2, fx2.atn);
		sim2.setPredictionMode(PredictionMode.LL);
		assertEquals(1, ContextFollowAnalyzer.probe(sim2, 0, new ParserRuleContext(ParserRuleContext.EMPTY, fx2.invDisambig), TOK_A));
		// Also probe precedence decision 0 directly -> must cache EMPTY without disambiguating
		assertEquals(0, ContextFollowAnalyzer.probe(csim, 0, ParserRuleContext.EMPTY, TOK_A));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, summary.contextFollowTable.byDecision.get(0));

		// 3. Verify ContextFollowTable retains strictly 2 fields (invokingReturnStates + byDecision, 0 cold scratch)
		//    and computeDecision never returns or caches stale entries when structuralEpoch advances!
		int instFields = 0;
		for (java.lang.reflect.Field f : ContextFollowAnalyzer.ContextFollowTable.class.getDeclaredFields()) {
			if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
				instFields++;
			}
		}
		assertEquals("ContextFollowTable must retain only invokingReturnStates & byDecision (zero scratch)", 2, instFields);
		ContextFollowAnalyzer.ContextFollowTable staleTbl = ContextFollowAnalyzer.createLazyTable(fx2.atn, freshSum);
		BasicState extra3 = new BasicState(); extra3.ruleIndex = 0;
		fx2.atn.addState(extra3);
		assertEquals("computeDecision must return EMPTY and not cache on stale structuralEpoch",
			ContextFollowAnalyzer.DecisionTable.EMPTY, staleTbl.computeDecision(fx2.atn, freshSum, 0));
		assertNull("Stale computeDecision must not populate byDecision slot", staleTbl.byDecision.get(0));
	}
}
