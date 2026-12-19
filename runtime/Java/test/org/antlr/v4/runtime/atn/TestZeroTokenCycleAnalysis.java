/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.atn.TestEpsilonClosureAndLeftRecursion.newStubParser;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and regression tests for {@link ZeroTokenCycleAnalyzer},
 * {@link ATNState} optimized-transition epoch invalidation, and
 * GROOVY-12898 deep-nesting linear scaling.
 */
public class TestZeroTokenCycleAnalysis {

	@Test
	public void testStaticZeroTokenRuleCycleDetection() {
		// 1. Acyclic multi-rule grammar (with duplicate rule edges, >16 edges for CSR growth, and a nullable leaf rule) -> false
		ATN acyclic = new ATN(ATNType.PARSER, 3);
		int numRules = 10;
		RuleStartState[] starts = new RuleStartState[numRules];
		RuleStopState[] stops = new RuleStopState[numRules];
		for (int i = 0; i < numRules; i++) {
			starts[i] = new RuleStartState(); starts[i].ruleIndex = i;
			stops[i] = new RuleStopState(); stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			acyclic.addState(starts[i]);
			acyclic.addState(stops[i]);
		}
		acyclic.ruleToStartState = starts;
		acyclic.ruleToStopState = stops;
		starts[numRules - 1].addTransition(new EpsilonTransition(stops[numRules - 1]));
		for (int i = 0; i < numRules - 1; i++) {
			for (int j = i + 1; j < numRules; j++) {
				BasicState f = new BasicState(); f.ruleIndex = i;
				acyclic.addState(f);
				starts[i].addTransition(new RuleTransition(starts[j], j, 0, f));
				f.addTransition(new AtomTransition(stops[i], 1));
			}
			BasicState dupF = new BasicState(); dupF.ruleIndex = i;
			acyclic.addState(dupF);
			starts[i].addTransition(new RuleTransition(starts[i + 1], i + 1, 0, dupF));
			dupF.addTransition(new AtomTransition(stops[i], 2));
		}
		for (ATNState st : acyclic.states) {
			st.freezeOptimizedTransitions();
		}
		acyclic.freezeStatesSnapshot();
		ATNStaticSummary acyclicSummary = acyclic.getStaticSummary();
		assertNotNull(acyclicSummary);
		assertFalse("Acyclic DAG with nullable leaf must report hasZeroTokenRuleCycle == false",
			acyclicSummary.hasZeroTokenRuleCycle);

		// 2. Direct left-recursion (r0 -> r0) -> true
		ATN directRec = new ATN(ATNType.PARSER, 2);
		RuleStartState dr0 = new RuleStartState(); dr0.ruleIndex = 0;
		RuleStopState dr0Stop = new RuleStopState(); dr0Stop.ruleIndex = 0; dr0.stopState = dr0Stop;
		BasicState dr0Follow = new BasicState(); dr0Follow.ruleIndex = 0;
		directRec.addState(dr0); directRec.addState(dr0Stop); directRec.addState(dr0Follow);
		directRec.ruleToStartState = new RuleStartState[] { dr0 };
		directRec.ruleToStopState = new RuleStopState[] { dr0Stop };
		dr0.addTransition(new RuleTransition(dr0, 0, 0, dr0Follow));
		dr0Follow.addTransition(new AtomTransition(dr0Stop, 1));
		directRec.freezeStatesSnapshot();
		assertTrue("Direct zero-token self-loop must set hasZeroTokenRuleCycle",
			directRec.getStaticSummary().hasZeroTokenRuleCycle);

		// 3. Hidden nullable-prefix left-recursion: r0 : opt r0 'a' | 'b' ; opt : ; -> true
		ATN hiddenRec = new ATN(ATNType.PARSER, 2);
		RuleStartState h0 = new RuleStartState(); h0.ruleIndex = 0;
		RuleStopState h0Stop = new RuleStopState(); h0Stop.ruleIndex = 0; h0.stopState = h0Stop;
		RuleStartState hOpt = new RuleStartState(); hOpt.ruleIndex = 1;
		RuleStopState hOptStop = new RuleStopState(); hOptStop.ruleIndex = 1; hOpt.stopState = hOptStop;
		BasicState afterOpt = new BasicState(); afterOpt.ruleIndex = 0;
		BasicState afterH0 = new BasicState(); afterH0.ruleIndex = 0;
		for (ATNState st : new ATNState[] { h0, h0Stop, hOpt, hOptStop, afterOpt, afterH0 }) {
			hiddenRec.addState(st);
		}
		hiddenRec.ruleToStartState = new RuleStartState[] { h0, hOpt };
		hiddenRec.ruleToStopState = new RuleStopState[] { h0Stop, hOptStop };
		h0.addTransition(new RuleTransition(hOpt, 1, 0, afterOpt));
		afterOpt.addTransition(new RuleTransition(h0, 0, 0, afterH0));
		afterH0.addTransition(new AtomTransition(h0Stop, 1));
		hOpt.addTransition(new EpsilonTransition(hOptStop));
		hiddenRec.freezeStatesSnapshot();
		assertTrue("Hidden nullable-prefix left-recursion must set hasZeroTokenRuleCycle",
			hiddenRec.getStaticSummary().hasZeroTokenRuleCycle);

		// 4. Mutual left-recursion (r0 -> r1 -> r0) -> true
		ATN mutual = new ATN(ATNType.PARSER, 2);
		RuleStartState m0 = new RuleStartState(); m0.ruleIndex = 0;
		RuleStopState m0Stop = new RuleStopState(); m0Stop.ruleIndex = 0; m0.stopState = m0Stop;
		RuleStartState m1 = new RuleStartState(); m1.ruleIndex = 1;
		RuleStopState m1Stop = new RuleStopState(); m1Stop.ruleIndex = 1; m1.stopState = m1Stop;
		BasicState mf0 = new BasicState(); mf0.ruleIndex = 0;
		BasicState mf1 = new BasicState(); mf1.ruleIndex = 1;
		for (ATNState st : new ATNState[] { m0, m0Stop, m1, m1Stop, mf0, mf1 }) {
			mutual.addState(st);
		}
		mutual.ruleToStartState = new RuleStartState[] { m0, m1 };
		mutual.ruleToStopState = new RuleStopState[] { m0Stop, m1Stop };
		m0.addTransition(new RuleTransition(m1, 1, 0, mf0));
		mf0.addTransition(new AtomTransition(m0Stop, 1));
		m1.addTransition(new RuleTransition(m0, 0, 0, mf1));
		mf1.addTransition(new AtomTransition(m1Stop, 2));
		mutual.freezeStatesSnapshot();
		assertTrue("Mutual zero-token rule cycle must set hasZeroTokenRuleCycle",
			mutual.getStaticSummary().hasZeroTokenRuleCycle);

		// 5. RuleStopState with outgoing RuleTransition falls back conservatively to true
		ATN stopRuleAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState sr0 = new RuleStartState(); sr0.ruleIndex = 0;
		RuleStopState sr0Stop = new RuleStopState(); sr0Stop.ruleIndex = 0; sr0.stopState = sr0Stop;
		RuleStartState sr1 = new RuleStartState(); sr1.ruleIndex = 1;
		RuleStopState sr1Stop = new RuleStopState(); sr1Stop.ruleIndex = 1; sr1.stopState = sr1Stop;
		for (ATNState st : new ATNState[] { sr0, sr0Stop, sr1, sr1Stop }) {
			stopRuleAtn.addState(st);
		}
		stopRuleAtn.ruleToStartState = new RuleStartState[] { sr0, sr1 };
		stopRuleAtn.ruleToStopState = new RuleStopState[] { sr0Stop, sr1Stop };
		sr0.addTransition(new EpsilonTransition(sr0Stop));
		sr0Stop.addTransition(new RuleTransition(sr1, 1, 0, sr0Stop));
		sr1.addTransition(new AtomTransition(sr1Stop, 1));
		stopRuleAtn.freezeStatesSnapshot();
		assertTrue("RuleTransition attached to RuleStopState must fall back conservatively",
			stopRuleAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 6. Null ruleStart / ruleStop slots and detached/unanalyzable states
		ATN nullSlotAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ns0 = new RuleStartState(); ns0.ruleIndex = 0;
		RuleStopState ns0Stop = new RuleStopState(); ns0Stop.ruleIndex = 0; ns0.stopState = ns0Stop;
		nullSlotAtn.addState(ns0);
		nullSlotAtn.addState(ns0Stop);
		nullSlotAtn.ruleToStartState = new RuleStartState[] { ns0, null };
		nullSlotAtn.ruleToStopState = new RuleStopState[] { ns0Stop, null };
		ns0.addTransition(new AtomTransition(ns0Stop, 1));
		nullSlotAtn.freezeStatesSnapshot();
		assertFalse(nullSlotAtn.getStaticSummary().hasZeroTokenRuleCycle);

		ATN detachedTarget = new ATN(ATNType.PARSER, 2);
		RuleStartState dt0 = new RuleStartState(); dt0.ruleIndex = 0;
		RuleStopState dt0Stop = new RuleStopState(); dt0Stop.ruleIndex = 0; dt0.stopState = dt0Stop;
		RuleStartState rogue = new RuleStartState(); rogue.ruleIndex = 0;
		detachedTarget.addState(dt0); detachedTarget.addState(dt0Stop);
		detachedTarget.ruleToStartState = new RuleStartState[] { dt0 };
		detachedTarget.ruleToStopState = new RuleStopState[] { dt0Stop };
		dt0.addTransition(new RuleTransition(rogue, 0, 0, dt0Stop));
		detachedTarget.freezeStatesSnapshot();
		assertTrue(detachedTarget.getStaticSummary().hasZeroTokenRuleCycle);

		// 7. Synthetic optimizedTransition making a rule nullable exposes a hidden cycle via optNull fixed point
		ATN optNullCycle = new ATN(ATNType.PARSER, 2);
		RuleStartState on0 = new RuleStartState(); on0.ruleIndex = 0;
		RuleStopState on0Stop = new RuleStopState(); on0Stop.ruleIndex = 0; on0.stopState = on0Stop;
		RuleStartState on1 = new RuleStartState(); on1.ruleIndex = 1;
		RuleStopState on1Stop = new RuleStopState(); on1Stop.ruleIndex = 1; on1.stopState = on1Stop;
		BasicState onAfter1 = new BasicState(); onAfter1.ruleIndex = 0;
		for (ATNState st : new ATNState[] { on0, on0Stop, on1, on1Stop, onAfter1 }) {
			optNullCycle.addState(st);
		}
		optNullCycle.ruleToStartState = new RuleStartState[] { on0, on1 };
		optNullCycle.ruleToStopState = new RuleStopState[] { on0Stop, on1Stop };
		on0.addTransition(new RuleTransition(on1, 1, 0, onAfter1));
		onAfter1.addTransition(new RuleTransition(on0, 0, 0, on0Stop));
		on1.addTransition(new AtomTransition(on1Stop, 1));
		on1.addOptimizedTransition(new AtomTransition(on1Stop, 1));
		on1.addOptimizedTransition(new EpsilonTransition(on1Stop));
		optNullCycle.freezeStatesSnapshot();
		assertTrue("Nullability introduced only on optimizedTransitions must still expose hidden cycle",
			optNullCycle.getStaticSummary().hasZeroTokenRuleCycle);

		// 8. Shared followState after two nullable calls -> acyclic false
		ATN sharedFollow = new ATN(ATNType.PARSER, 2);
		RuleStartState sf0 = new RuleStartState(); sf0.ruleIndex = 0;
		RuleStopState sf0Stop = new RuleStopState(); sf0Stop.ruleIndex = 0; sf0.stopState = sf0Stop;
		RuleStartState sf1 = new RuleStartState(); sf1.ruleIndex = 1;
		RuleStopState sf1Stop = new RuleStopState(); sf1Stop.ruleIndex = 1; sf1.stopState = sf1Stop;
		BasicState sfShared = new BasicState(); sfShared.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sf0, sf0Stop, sf1, sf1Stop, sfShared }) {
			sharedFollow.addState(st);
		}
		sharedFollow.ruleToStartState = new RuleStartState[] { sf0, sf1 };
		sharedFollow.ruleToStopState = new RuleStopState[] { sf0Stop, sf1Stop };
		sf0.addTransition(new RuleTransition(sf1, 1, 0, sfShared));
		sf0.addTransition(new RuleTransition(sf1, 1, 0, sfShared));
		sfShared.addTransition(new AtomTransition(sf0Stop, 1));
		sf1.addTransition(new EpsilonTransition(sf1Stop));
		sharedFollow.freezeStatesSnapshot();
		assertFalse(sharedFollow.getStaticSummary().hasZeroTokenRuleCycle);

		// 9. Nullable callee with null followState or detached followState -> conservative true
		ATN nullFollowAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState nf0 = new RuleStartState(); nf0.ruleIndex = 0;
		RuleStopState nf0Stop = new RuleStopState(); nf0Stop.ruleIndex = 0; nf0.stopState = nf0Stop;
		RuleStartState nf1 = new RuleStartState(); nf1.ruleIndex = 1;
		RuleStopState nf1Stop = new RuleStopState(); nf1Stop.ruleIndex = 1; nf1.stopState = nf1Stop;
		nullFollowAtn.addState(nf0); nullFollowAtn.addState(nf0Stop);
		nullFollowAtn.addState(nf1); nullFollowAtn.addState(nf1Stop);
		nullFollowAtn.ruleToStartState = new RuleStartState[] { nf0, nf1 };
		nullFollowAtn.ruleToStopState = new RuleStopState[] { nf0Stop, nf1Stop };
		nf0.addTransition(new RuleTransition(nf1, 1, 0, null));
		nf1.addTransition(new EpsilonTransition(nf1Stop));
		nullFollowAtn.freezeStatesSnapshot();
		assertTrue(nullFollowAtn.getStaticSummary().hasZeroTokenRuleCycle);

		ATN detachedFollowAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState df0 = new RuleStartState(); df0.ruleIndex = 0;
		RuleStopState df0Stop = new RuleStopState(); df0Stop.ruleIndex = 0; df0.stopState = df0Stop;
		RuleStartState df1 = new RuleStartState(); df1.ruleIndex = 1;
		RuleStopState df1Stop = new RuleStopState(); df1Stop.ruleIndex = 1; df1.stopState = df1Stop;
		BasicState rogueFollow = new BasicState(); rogueFollow.stateNumber = 999;
		detachedFollowAtn.addState(df0); detachedFollowAtn.addState(df0Stop);
		detachedFollowAtn.addState(df1); detachedFollowAtn.addState(df1Stop);
		detachedFollowAtn.ruleToStartState = new RuleStartState[] { df0, df1 };
		detachedFollowAtn.ruleToStopState = new RuleStopState[] { df0Stop, df1Stop };
		df0.addTransition(new RuleTransition(df1, 1, 0, rogueFollow));
		df1.addTransition(new EpsilonTransition(df1Stop));
		detachedFollowAtn.freezeStatesSnapshot();
		assertTrue(detachedFollowAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 10. Detached non-rule epsilon target -> conservative true
		ATN detachedEpsAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState de0 = new RuleStartState(); de0.ruleIndex = 0;
		RuleStopState de0Stop = new RuleStopState(); de0Stop.ruleIndex = 0; de0.stopState = de0Stop;
		BasicState rogueTarget = new BasicState(); rogueTarget.stateNumber = 999;
		detachedEpsAtn.addState(de0); detachedEpsAtn.addState(de0Stop);
		detachedEpsAtn.ruleToStartState = new RuleStartState[] { de0 };
		detachedEpsAtn.ruleToStopState = new RuleStopState[] { de0Stop };
		de0.addTransition(new EpsilonTransition(rogueTarget));
		detachedEpsAtn.freezeStatesSnapshot();
		assertTrue(detachedEpsAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 11. Detached RuleStartState -> conservative true
		ATN detachedStartAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ds0 = new RuleStartState(); ds0.ruleIndex = 0; ds0.stateNumber = 999;
		RuleStopState ds0Stop = new RuleStopState(); ds0Stop.ruleIndex = 0; ds0.stopState = ds0Stop;
		detachedStartAtn.addState(ds0Stop);
		detachedStartAtn.ruleToStartState = new RuleStartState[] { ds0 };
		detachedStartAtn.ruleToStopState = new RuleStopState[] { ds0Stop };
		detachedStartAtn.freezeStatesSnapshot();
		assertTrue(detachedStartAtn.getStaticSummary().hasZeroTokenRuleCycle);

		// 12. Empty parser ATN (ruleToStartState == null) returns null summary
		assertNull(new ATN(ATNType.PARSER, 1).getStaticSummary());
	}

	@Test(timeout = 3000)
	public void testMidRuleMalformedRuleTransitionAndSyntheticTailCallNullabilityFailClosed() {
		// 1. Mid-rule malformed RuleTransition placed AFTER a non-epsilon token 'x'
		ATN midRogue = new ATN(ATNType.PARSER, 2);
		RuleStartState mStart = new RuleStartState(); mStart.ruleIndex = 0;
		RuleStopState mStop = new RuleStopState(); mStop.ruleIndex = 0; mStart.stopState = mStop;
		RuleStartState rogue = new RuleStartState(); rogue.ruleIndex = 0; rogue.stopState = mStop;
		BasicState follow = new BasicState(); follow.ruleIndex = 0;
		for (ATNState st : new ATNState[] { mStart, mStop, rogue, follow }) {
			midRogue.addState(st);
		}
		midRogue.ruleToStartState = new RuleStartState[] { mStart };
		midRogue.ruleToStopState = new RuleStopState[] { mStop };
		mStart.addTransition(new AtomTransition(rogue, 1));
		rogue.addTransition(new RuleTransition(rogue, 0, 0, follow));
		follow.addTransition(new AtomTransition(mStop, 2));
		for (ATNState st : midRogue.states) {
			st.freezeOptimizedTransitions();
		}
		midRogue.freezeStatesSnapshot();
		assertTrue("Malformed mid-rule RuleTransition behind a token must fail closed to hasZeroTokenRuleCycle=true",
			midRogue.getStaticSummary().hasZeroTokenRuleCycle);
		Parser midParser = newStubParser(midRogue, Collections.<Token>singletonList(new CommonToken(2, "b")));
		ATNConfigSet midSrc = new ATNConfigSet();
		midSrc.add(ATNConfig.create(rogue, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet midDst = new ATNConfigSet();
		midParser.getInterpreter().epsilonClosure().close(midSrc, midDst, false, true, new PredictionContextCache(), false);
		assertNotNull("Malformed mid-rule cycle must engage FreshReturnTracker and terminate cleanly",
			midParser.getInterpreter().epsilonClosure().returnTracker);

		// 2. Synthetic optimizedTailCall whose followState hits an atom
		ATN tailNullAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState t0 = new RuleStartState(); t0.ruleIndex = 0;
		RuleStopState t0Stop = new RuleStopState(); t0Stop.ruleIndex = 0; t0.stopState = t0Stop;
		RuleStartState t1 = new RuleStartState(); t1.ruleIndex = 1;
		RuleStopState t1Stop = new RuleStopState(); t1Stop.ruleIndex = 1; t1.stopState = t1Stop;
		RuleStartState t2 = new RuleStartState(); t2.ruleIndex = 2;
		RuleStopState t2Stop = new RuleStopState(); t2Stop.ruleIndex = 2; t2.stopState = t2Stop;
		BasicState t0After = new BasicState(); t0After.ruleIndex = 0;
		BasicState t0Leaf = new BasicState(); t0Leaf.ruleIndex = 0;
		BasicState t1Atom = new BasicState(); t1Atom.ruleIndex = 1;
		for (ATNState st : new ATNState[] { t0, t0Stop, t1, t1Stop, t2, t2Stop, t0After, t0Leaf, t1Atom }) {
			tailNullAtn.addState(st);
		}
		tailNullAtn.ruleToStartState = new RuleStartState[] { t0, t1, t2 };
		tailNullAtn.ruleToStopState = new RuleStopState[] { t0Stop, t1Stop, t2Stop };
		t0.addTransition(new RuleTransition(t1, 1, 0, t0After));
		t0.addTransition(new EpsilonTransition(t0Stop));
		t0After.addTransition(new RuleTransition(t0, 0, 0, t0Leaf));
		t0Leaf.addTransition(new AtomTransition(t0Stop, 1));
		RuleTransition syntheticTail = new RuleTransition(t2, 2, 0, t1Atom);
		syntheticTail.optimizedTailCall = true;
		t1.addTransition(syntheticTail);
		t1Atom.addTransition(new AtomTransition(t1Stop, 2));
		t2.addTransition(new EpsilonTransition(t2Stop));
		for (ATNState st : tailNullAtn.states) {
			st.freezeOptimizedTransitions();
		}
		tailNullAtn.freezeStatesSnapshot();
		assertTrue("Synthetic optimizedTailCall to nullable callee must propagate optNull and detect cycle",
			tailNullAtn.getStaticSummary().hasZeroTokenRuleCycle);
		Parser tailParser = newStubParser(tailNullAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		tailParser.getInterpreter().optimize_tail_calls = true;
		tailParser.getInterpreter().tail_call_preserves_sll = false;
		ATNConfigSet tSrc = new ATNConfigSet();
		tSrc.add(ATNConfig.create(t0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet tDst = new ATNConfigSet();
		tailParser.getInterpreter().epsilonClosure().close(tSrc, tDst, false, true, new PredictionContextCache(), false);
		assertTrue("Must terminate and reach t0Leaf", tDst.getStates().contains(t0Leaf));

		// 3. Remaining ZeroTokenCycleAnalyzer.hasUnsafeRuleTransition & scanRuleZeroToken branches:
		//    (a) target.ruleIndex >= nRules and null target
		ATN oobCallee = new ATN(ATNType.PARSER, 2);
		RuleStartState oc0 = new RuleStartState(); oc0.ruleIndex = 0;
		RuleStopState oc0Stop = new RuleStopState(); oc0Stop.ruleIndex = 0; oc0.stopState = oc0Stop;
		RuleStartState ocBogus = new RuleStartState(); ocBogus.ruleIndex = 5;
		oobCallee.addState(oc0); oobCallee.addState(oc0Stop); oobCallee.addState(ocBogus);
		oobCallee.ruleToStartState = new RuleStartState[] { oc0 };
		oobCallee.ruleToStopState = new RuleStopState[] { oc0Stop };
		oc0.addTransition(new RuleTransition(ocBogus, 5, 0, oc0Stop));
		oobCallee.freezeStatesSnapshot();
		assertTrue(oobCallee.getStaticSummary().hasZeroTokenRuleCycle);

		RuleTransition nullTargetRule = new RuleTransition(oc0, 0, 0, oc0Stop);
		nullTargetRule.target = null;
		oc0.setTransition(0, nullTargetRule);
		oobCallee.freezeStatesSnapshot();
		assertTrue(oobCallee.getStaticSummary().hasZeroTokenRuleCycle);

		//    (b) followState.stateNumber < 0 AND states[fsn] != follow
		ATN badFollowNeg = new ATN(ATNType.PARSER, 2);
		RuleStartState bf0 = new RuleStartState(); bf0.ruleIndex = 0;
		RuleStopState bf0Stop = new RuleStopState(); bf0Stop.ruleIndex = 0; bf0.stopState = bf0Stop;
		RuleStartState bf1 = new RuleStartState(); bf1.ruleIndex = 1;
		RuleStopState bf1Stop = new RuleStopState(); bf1Stop.ruleIndex = 1; bf1.stopState = bf1Stop;
		badFollowNeg.addState(bf0); badFollowNeg.addState(bf0Stop); badFollowNeg.addState(bf1); badFollowNeg.addState(bf1Stop);
		badFollowNeg.ruleToStartState = new RuleStartState[] { bf0, bf1 };
		badFollowNeg.ruleToStopState = new RuleStopState[] { bf0Stop, bf1Stop };
		BasicState negFollow = new BasicState(); negFollow.stateNumber = -1;
		bf0.addTransition(new RuleTransition(bf1, 1, 0, negFollow));
		bf1.addTransition(new AtomTransition(bf1Stop, 1));
		badFollowNeg.freezeStatesSnapshot();
		assertTrue(badFollowNeg.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState wrongSlotFollow = new BasicState(); wrongSlotFollow.stateNumber = 0;
		bf0.setTransition(0, new RuleTransition(bf1, 1, 0, wrongSlotFollow));
		badFollowNeg.freezeStatesSnapshot();
		assertTrue(badFollowNeg.getStaticSummary().hasZeroTokenRuleCycle);

		//    (c) states[startNum] != start AND non-rule epsilon target null / negative / wrong-slot
		ATN wrongStart = new ATN(ATNType.PARSER, 2);
		RuleStartState ws0 = new RuleStartState(); ws0.ruleIndex = 0;
		RuleStopState ws0Stop = new RuleStopState(); ws0Stop.ruleIndex = 0; ws0.stopState = ws0Stop;
		wrongStart.addState(ws0Stop);
		ws0.stateNumber = 0;
		wrongStart.ruleToStartState = new RuleStartState[] { ws0 };
		wrongStart.ruleToStopState = new RuleStopState[] { ws0Stop };
		wrongStart.freezeStatesSnapshot();
		assertTrue(wrongStart.getStaticSummary().hasZeroTokenRuleCycle);

		ATN badEps = new ATN(ATNType.PARSER, 2);
		RuleStartState be0 = new RuleStartState(); be0.ruleIndex = 0;
		RuleStopState be0Stop = new RuleStopState(); be0Stop.ruleIndex = 0; be0.stopState = be0Stop;
		badEps.addState(be0); badEps.addState(be0Stop);
		badEps.ruleToStartState = new RuleStartState[] { be0 };
		badEps.ruleToStopState = new RuleStopState[] { be0Stop };
		EpsilonTransition nullTgtEps = new EpsilonTransition(be0Stop);
		nullTgtEps.target = null;
		be0.addTransition(nullTgtEps);
		badEps.freezeStatesSnapshot();
		assertTrue("Null non-rule epsilon target must fail closed", badEps.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState negTgt = new BasicState(); negTgt.stateNumber = -1;
		be0.setTransition(0, new EpsilonTransition(negTgt));
		badEps.freezeStatesSnapshot();
		assertTrue(badEps.getStaticSummary().hasZeroTokenRuleCycle);

		BasicState wrongSlotTgt = new BasicState(); wrongSlotTgt.stateNumber = 0;
		be0.setTransition(0, new EpsilonTransition(wrongSlotTgt));
		badEps.freezeStatesSnapshot();
		assertTrue(badEps.getStaticSummary().hasZeroTokenRuleCycle);

		//    (d) 3-pass optNull acyclic convergence + pureLeaf rule + null states[] slot
		ATN multiPassAcyclic = new ATN(ATNType.PARSER, 2);
		RuleStartState mp0 = new RuleStartState(); mp0.ruleIndex = 0;
		RuleStopState mp0Stop = new RuleStopState(); mp0Stop.ruleIndex = 0; mp0.stopState = mp0Stop;
		RuleStartState mp1 = new RuleStartState(); mp1.ruleIndex = 1;
		RuleStopState mp1Stop = new RuleStopState(); mp1Stop.ruleIndex = 1; mp1.stopState = mp1Stop;
		RuleStartState mp2 = new RuleStartState(); mp2.ruleIndex = 2;
		RuleStopState mp2Stop = new RuleStopState(); mp2Stop.ruleIndex = 2; mp2.stopState = mp2Stop;
		RuleStartState mp3 = new RuleStartState(); mp3.ruleIndex = 3;
		RuleStopState mp3Stop = new RuleStopState(); mp3Stop.ruleIndex = 3; mp3.stopState = mp3Stop;
		BasicState mp2After = new BasicState(); mp2After.ruleIndex = 2;
		for (ATNState st : new ATNState[] { mp0, mp0Stop, mp1, mp1Stop, mp2, mp2Stop, mp2After, mp3, mp3Stop }) {
			multiPassAcyclic.addState(st);
		}
		multiPassAcyclic.states.add(null);
		multiPassAcyclic.ruleToStartState = new RuleStartState[] { mp0, mp1, mp2, mp3 };
		multiPassAcyclic.ruleToStopState = new RuleStopState[] { mp0Stop, mp1Stop, mp2Stop, mp3Stop };
		mp0.addTransition(new RuleTransition(mp1, 1, 0, mp0Stop));
		mp1.addTransition(new RuleTransition(mp2, 2, 0, mp1Stop));
		mp2.addTransition(new AtomTransition(mp2Stop, 1));
		mp2.addOptimizedTransition(new EpsilonTransition(mp2After)); // pushed first, popped AFTER mp2Stop sets newlyNullable=true
		mp2.addOptimizedTransition(new EpsilonTransition(mp2Stop));
		mp2After.addTransition(new RuleTransition(mp3, 3, 0, mp2Stop));
		mp3.addTransition(new AtomTransition(mp3Stop, 2));
		for (ATNState st : multiPassAcyclic.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		assertTrue(mp3.pureLeaf);
		multiPassAcyclic.freezeStatesSnapshot();
		assertFalse("3-pass optNull convergence on acyclic ATN must still prove acyclic",
			multiPassAcyclic.getStaticSummary().hasZeroTokenRuleCycle);

		//    (e) CallGraph edgeTag rollover and non-destructive hasCycle() (edgeSeen preserved)
		ZeroTokenCycleAnalyzer.CallGraph g = new ZeroTokenCycleAnalyzer.CallGraph(2);
		g.reset();
		int tag1 = g.nextEdgeTag();
		g.addEdge(0, 1, tag1);
		assertFalse(g.hasCycle());
		assertEquals("hasCycle must not corrupt edgeSeen[]", tag1, g.edgeSeen[1]);
		g.edgeTagBase = -1;
		assertEquals(1, g.nextEdgeTag());
		assertEquals(1, g.edgeTagBase);
	}

	@Test(timeout = 3000)
	public void testAtnStateOptimizedTransitionInvalidationOrderAndSummaryEpochConsistency() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		for (ATNState st : new ATNState[] { r0, r0Stop, r1, r1Stop, r0Follow, r1Follow }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0Follow.addTransition(new AtomTransition(r0Stop, 2));
		r1.addTransition(new AtomTransition(r1Stop, 1));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));
		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();

		ATNStaticSummary s1 = atn.getStaticSummary();
		assertNotNull(s1);
		assertFalse(s1.hasZeroTokenRuleCycle);

		atn.bumpStructuralEpoch();
		ATNStaticSummary s2 = atn.getStaticSummary();
		assertNotNull(s2);
		assertEquals(atn.structuralEpoch(), s2.structuralEpoch);

		r1.addOptimizedTransition(new AtomTransition(r1Stop, 1));
		int epochAfterAddOpt = atn.structuralEpoch();
		try {
			r1.setOptimizedTransition(99, new AtomTransition(r1Stop, 1));
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Out-of-bounds setOptimizedTransition must not invalidate before throwing",
				epochAfterAddOpt, atn.structuralEpoch());
		}
		try {
			r1.removeOptimizedTransition(99);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals("Out-of-bounds removeOptimizedTransition must not invalidate before throwing",
				epochAfterAddOpt, atn.structuralEpoch());
		}

		assertNotNull(atn.getStaticSummary());
		assertFalse(atn.getStaticSummary().hasZeroTokenRuleCycle);
		r1.addOptimizedTransition(new RuleTransition(r0, 0, 0, r1Follow));
		assertNull("addOptimizedTransition must invalidate cached staticSummary", atn.staticSummary);
		assertTrue("Rebuilt summary must detect newly introduced zero-token cycle",
			atn.getStaticSummary().hasZeroTokenRuleCycle);
		Parser p = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure ec = p.getInterpreter().epsilonClosure();
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dst = new ATNConfigSet();
		ec.close(src, dst, false, true, new PredictionContextCache(), false);
		assertTrue(dst.getStates().contains(r1));
		assertNotNull("Cyclic mutation must engage FreshReturnTracker", ec.returnTracker);

		r1.setOptimizedTransition(1, new AtomTransition(r1Stop, 2));
		r1.removeOptimizedTransition(1);
		assertFalse(atn.getStaticSummary().hasZeroTokenRuleCycle);
	}

	@Test(timeout = 5000)
	public void testDeepNestingLinearScalingDirectAndProfilingSimulator() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState alt1Id = new BasicState(); alt1Id.ruleIndex = 0;
		BasicState alt1Lp = new BasicState(); alt1Lp.ruleIndex = 0;
		BasicState alt1Call = new BasicState(); alt1Call.ruleIndex = 0;
		BasicState alt1Rp = new BasicState(); alt1Rp.ruleIndex = 0;
		BasicState alt2Int = new BasicState(); alt2Int.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, alt1Id, alt1Lp, alt1Call, alt1Rp, alt2Int }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1Id));
		dec.addTransition(new EpsilonTransition(alt2Int));
		alt1Id.addTransition(new AtomTransition(alt1Lp, 1));
		alt1Lp.addTransition(new AtomTransition(alt1Call, 2));
		alt1Call.addTransition(new RuleTransition(start, 0, 0, alt1Rp));
		alt1Rp.addTransition(new AtomTransition(end, 3));
		alt2Int.addTransition(new AtomTransition(end, 4));
		end.addTransition(new EpsilonTransition(stop));
		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		assertFalse("expr : ID '(' expr ')' | INT is statically acyclic",
			atn.getStaticSummary().hasZeroTokenRuleCycle);

		final int depth = 600;
		List<Token> tokens = new ArrayList<Token>(depth * 3 + 1);
		ParserRuleContext ctx = ParserRuleContext.emptyContext();
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(1, "a"));
			tokens.add(new CommonToken(2, "("));
			ctx = new ParserRuleContext(ctx, alt1Rp.stateNumber);
		}
		tokens.add(new CommonToken(4, "1"));
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(3, ")"));
		}

		Parser pDirect = newStubParser(atn, tokens);
		pDirect.getInputStream().LA(1);
		ParserATNSimulator directSim = pDirect.getInterpreter();
		directSim.setPredictionMode(PredictionMode.LL);
		int directAlt = directSim.adaptivePredict(pDirect.getInputStream(), 0, ctx);
		assertEquals(1, directAlt);
		assertNull("Acyclic direct adaptivePredict must not allocate FreshReturnTracker",
			directSim.epsilonClosure().returnTracker);

		atn.clearDFA();
		Parser pProf = newStubParser(atn, tokens);
		pProf.getInputStream().LA(1);
		ProfilingATNSimulator profSim = new ProfilingATNSimulator(pProf);
		profSim.setPredictionMode(PredictionMode.LL);
		int profAlt = profSim.adaptivePredict(pProf.getInputStream(), 0, ctx);
		assertEquals("ProfilingATNSimulator must match direct prediction at depth 600", directAlt, profAlt);
		FreshReturnTracker profTracker = profSim.epsilonClosure().returnTracker;
		assertTrue("ProfilingATNSimulator FreshReturnTracker arena must stay O(wave), never O(depth)",
			profTracker == null || profTracker.nodeRs == null || profTracker.nodeRs.length <= 64);
	}
}
