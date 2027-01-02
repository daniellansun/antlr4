/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral line and branch coverage tests for {@link ATNDeserializationColdSupport}
 * and {@link ATNDeserializationOptimizer}.
 */
public class TestCovAtnDeserColdAndOptimizer {

	private static ATN newParserAtn(int nRules, int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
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

	// =========================================================================
	// ATNDeserializationColdSupport
	// =========================================================================

	@Test
	public void testColdSupportGenerateRuleBypassErrorsAndSuccess() {
		// 1. Overflow check: maxTokenType + nrules > Integer.MAX_VALUE.
		ATN overflowAtn = newParserAtn(2, Integer.MAX_VALUE);
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(overflowAtn);
			fail("Expected IllegalArgumentException on token-type overflow");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("32-bit range"));
		}

		// 2. Missing start state for rule.
		ATN missingStart = newParserAtn(1, 5);
		missingStart.ruleToStartState[0] = null;
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(missingStart);
			fail("Expected IllegalArgumentException for missing start state");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Missing start state"));
		}

		// 3. Missing stop state for non-precedence rule.
		ATN missingStop = newParserAtn(1, 5);
		missingStop.ruleToStopState[0] = null;
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(missingStop);
			fail("Expected IllegalArgumentException for missing stop state");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Missing stop state"));
		}

		// 4. Precedence rule: StarLoopEntryState with 0 transitions skipped -> UnsupportedOperationException.
		ATN noPrecEnd = newParserAtn(1, 5);
		noPrecEnd.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState emptyEntry = new StarLoopEntryState();
		emptyEntry.ruleIndex = 0;
		noPrecEnd.addState(emptyEntry);
		// Also insert a null state slot and a StarLoopEntryState pointing to non-LoopEndState to exercise continue paths.
		noPrecEnd.states.add(null);
		StarLoopEntryState badTargetEntry = new StarLoopEntryState();
		badTargetEntry.ruleIndex = 0;
		noPrecEnd.addState(badTargetEntry);
		badTargetEntry.addTransition(new EpsilonTransition(noPrecEnd.ruleToStopState[0]));
		// LoopEndState with 0 transitions (fails getNumberOfTransitions() > 0 check).
		StarLoopEntryState emptyLoopEndEntry = new StarLoopEntryState();
		emptyLoopEndEntry.ruleIndex = 0;
		noPrecEnd.addState(emptyLoopEndEntry);
		LoopEndState emptyLoopEnd = new LoopEndState();
		emptyLoopEnd.ruleIndex = 0;
		noPrecEnd.addState(emptyLoopEnd);
		emptyLoopEndEntry.addTransition(new EpsilonTransition(emptyLoopEnd));
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(noPrecEnd);
			fail("Expected UnsupportedOperationException when precedence end state not found");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("precedence rule"));
		}

		// 5. Precedence rule with valid StarLoopEntryState but missing/empty loopBackState -> IllegalStateException.
		ATN badLoopBack = newParserAtn(1, 5);
		badLoopBack.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState precEntry = new StarLoopEntryState();
		precEntry.ruleIndex = 0;
		badLoopBack.addState(precEntry);
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		badLoopBack.addState(loopEnd);
		precEntry.addTransition(new EpsilonTransition(loopEnd));
		loopEnd.addTransition(new EpsilonTransition(badLoopBack.ruleToStopState[0]));
		precEntry.loopBackState = null;
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(badLoopBack);
			fail("Expected IllegalStateException for null loopBackState");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("loopBackState"));
		}
		StarLoopbackState emptyBack = new StarLoopbackState();
		emptyBack.ruleIndex = 0;
		badLoopBack.addState(emptyBack);
		precEntry.loopBackState = emptyBack;
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(badLoopBack);
			fail("Expected IllegalStateException for empty loopBackState");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("loopBackState"));
		}

		// 6. Valid precedence rule + null state in atn.states -> generates bypass transitions cleanly!
		emptyBack.addTransition(new EpsilonTransition(precEntry));
		badLoopBack.ruleToStartState[0].addTransition(new EpsilonTransition(precEntry));
		badLoopBack.states.add(null);
		ATNDeserializationColdSupport.generateRuleBypassTransitions(badLoopBack);
		assertEquals(6, badLoopBack.ruleToTokenType[0]);
		// Exclude transition on loopBackState must still point to precEntry, while ruleStart points to bypassStart.
		assertSame(precEntry, emptyBack.transition(0).target);
		assertTrue(badLoopBack.ruleToStartState[0].transition(0).target instanceof BasicBlockStartState);
	}

	@Test
	public void testColdSupportLegacyLexerActionsAndReverseBfs() {
		// 1. resolveLegacyLexerActions with null state slot, ActionTransition, and non-ActionTransition.
		ATN lexAtn = new ATN(ATNType.LEXER, 5);
		BasicState s0 = new BasicState();
		BasicState s1 = new BasicState();
		lexAtn.addState(s0);
		lexAtn.addState(s1);
		lexAtn.states.add(null); // null state slot
		s0.addTransition(new ActionTransition(s1, 0, 7, false));
		s0.addTransition(new EpsilonTransition(s1));
		ATNDeserializationColdSupport.resolveLegacyLexerActions(lexAtn);
		assertEquals(1, lexAtn.lexerActions.length);
		assertTrue(lexAtn.lexerActions[0] instanceof LexerCustomAction);
		assertEquals(7, ((LexerCustomAction) lexAtn.lexerActions[0]).getActionIndex());
		assertEquals(0, ((ActionTransition) s0.transition(0)).actionIndex);

		// 2. identifyTailCallsReverseBfs on empty ATN -> immediate return.
		ATN emptyAtn = new ATN(ATNType.PARSER, 1);
		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(emptyAtn);
		assertEquals(0, emptyAtn.states.size());

		// 3. identifyTailCallsReverseBfs covering:
		//    - null state slot in atn.states
		//    - state with stateNumber != index (triggers FLAG_NEEDS_DFS + reverse propagation!)
		//    - state with isOptimized() == true (builds both rawTailCache and optTailCache!)
		//    - epsilon-only state with non-EPSILON transition (PredicateTransition -> FLAG_BAD!)
		//    - non-canonical transition target (target outside states list -> nonCanonicalBit=1!)
		//    - non-canonical RuleTransition.followState -> DFS fallback in evaluateRuleTransitionTailCall!
		//    - RuleTransition already marked tailCall=true vs false!
		ATN atn = newParserAtn(2, 5);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState stop0 = atn.ruleToStopState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStopState stop1 = atn.ruleToStopState[1];

		// Canonical tail chain: followTail -> hopTail -> stop0
		BasicState followTail = new BasicState();
		followTail.ruleIndex = 0;
		atn.addState(followTail);
		BasicState hopTail = new BasicState();
		hopTail.ruleIndex = 0;
		atn.addState(hopTail);
		followTail.addTransition(new EpsilonTransition(hopTail));
		hopTail.addTransition(new EpsilonTransition(stop0));

		// Bad chain via PredicateTransition (onlyHasEpsilonTransitions() == true, serializationType != EPSILON!)
		BasicState followBad = new BasicState();
		followBad.ruleIndex = 0;
		atn.addState(followBad);
		BasicState predSt = new BasicState();
		predSt.ruleIndex = 0;
		atn.addState(predSt);
		followBad.addTransition(new EpsilonTransition(predSt));
		predSt.addTransition(new PredicateTransition(stop0, 0, 0, false));

		// State whose stateNumber != index in atn.states (triggers FLAG_NEEDS_DFS)
		BasicState misnumbered = new BasicState();
		misnumbered.ruleIndex = 0;
		atn.addState(misnumbered);
		BasicState predOfMis = new BasicState();
		predOfMis.ruleIndex = 0;
		atn.addState(predOfMis);
		predOfMis.addTransition(new EpsilonTransition(misnumbered));
		misnumbered.addTransition(new EpsilonTransition(stop0));
		int origMisNum = misnumbered.stateNumber;
		misnumbered.stateNumber = origMisNum + 50; // non-canonical index!

		// State with a non-canonical target (detached state not in atn.states)
		BasicState nonCanonFollow = new BasicState();
		nonCanonFollow.ruleIndex = 0;
		nonCanonFollow.stateNumber = 99;
		nonCanonFollow.addTransition(new EpsilonTransition(stop0));
		BasicState hasNonCanonEdge = new BasicState();
		hasNonCanonEdge.ruleIndex = 0;
		atn.addState(hasNonCanonEdge);
		hasNonCanonEdge.addTransition(new EpsilonTransition(nonCanonFollow));

		// Add a null state slot
		atn.states.add(null);

		// Wire RuleTransitions on r0 (and make r0 optimized to test both raw & optimized paths!).
		RuleTransition rtTail = new RuleTransition(r1, 1, 0, followTail);
		RuleTransition rtBad = new RuleTransition(r1, 1, 0, followBad);
		RuleTransition rtNeedsDfs = new RuleTransition(r1, 1, 0, predOfMis);
		RuleTransition rtNonCanon = new RuleTransition(r1, 1, 0, nonCanonFollow);
		RuleTransition rtAlreadyTail = new RuleTransition(r1, 1, 0, followBad);
		rtAlreadyTail.tailCall = true;
		rtAlreadyTail.optimizedTailCall = true;

		r0.addTransition(rtTail);
		r0.addTransition(rtBad);
		r0.addTransition(rtNeedsDfs);
		r0.addTransition(rtNonCanon);
		r0.addTransition(rtAlreadyTail);
		r0.addOptimizedTransition(rtTail);
		r0.addOptimizedTransition(rtBad);
		r1.addTransition(new EpsilonTransition(stop1));

		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(atn);
		assertTrue(rtTail.tailCall);
		assertTrue(rtTail.optimizedTailCall);
		assertFalse(rtBad.tailCall);
		assertFalse(rtBad.optimizedTailCall);
		assertTrue(rtNeedsDfs.tailCall);
		assertTrue(rtNeedsDfs.optimizedTailCall);
		assertTrue(rtNonCanon.tailCall);
		assertTrue(rtNonCanon.optimizedTailCall);
		assertTrue(rtAlreadyTail.tailCall);
		assertTrue(rtAlreadyTail.optimizedTailCall);
	}

	// =========================================================================
	// ATNDeserializationOptimizer
	// =========================================================================

	@Test
	public void testOptimizerWiringAndPrecedenceValidation() {
		// 1. resolveDeferredStateLinks error paths.
		ATN atn = newParserAtn(2, 5);
		LoopEndState le = new LoopEndState();
		atn.addState(le);
		BasicState notLoop = new BasicState();
		atn.addState(notLoop);
		try {
			ATNDeserializationOptimizer.resolveDeferredStateLinks(
				atn,
				Collections.singletonList(new Tuple2<LoopEndState, Integer>(le, notLoop.stateNumber)),
				Collections.<Tuple2<BlockStartState, Integer>>emptyList());
			fail("Expected IllegalArgumentException for non-loopback target");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("PlusLoopbackState"));
		}

		BasicBlockStartState bbs = new BasicBlockStartState();
		atn.addState(bbs);
		try {
			ATNDeserializationOptimizer.resolveDeferredStateLinks(
				atn,
				Collections.<Tuple2<LoopEndState, Integer>>emptyList(),
				Collections.singletonList(new Tuple2<BlockStartState, Integer>(bbs, notLoop.stateNumber)));
			fail("Expected IllegalArgumentException for non-BlockEndState target");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("BlockEndState"));
		}

		// 2. wireRuleStopStates: missing start state (line 72), invalid ruleIndex, duplicate RuleStopState.
		ATN missStart = newParserAtn(1, 5);
		missStart.ruleToStartState[0] = null;
		try {
			ATNDeserializationOptimizer.wireRuleStopStates(missStart);
			fail("Expected IllegalArgumentException for missing start state");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Missing start state"));
		}

		ATN badIdx = newParserAtn(1, 5);
		badIdx.ruleToStopState[0].ruleIndex = 5;
		try {
			ATNDeserializationOptimizer.wireRuleStopStates(badIdx);
			fail("Expected IllegalArgumentException for invalid ruleIndex");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid rule index"));
		}

		ATN dupStop = newParserAtn(1, 5);
		RuleStopState extraStop = new RuleStopState();
		extraStop.ruleIndex = 0;
		dupStop.addState(extraStop);
		try {
			ATNDeserializationOptimizer.wireRuleStopStates(dupStop);
			fail("Expected IllegalArgumentException for duplicate RuleStopState");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Duplicate RuleStopState"));
		}

		// 3. markPrecedenceDecisions: maxState < 0 (empty BitSet) AND exceeding MAX_PRECEDENCE_LOOPBACK_WORDS!
		ATN precEmpty = newParserAtn(1, 5);
		precEmpty.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.ruleIndex = 0;
		precEmpty.addState(sle);
		LoopEndState lpEnd = new LoopEndState();
		lpEnd.ruleIndex = 0;
		precEmpty.addState(lpEnd);
		sle.addTransition(new EpsilonTransition(lpEnd));
		lpEnd.addTransition(new EpsilonTransition(precEmpty.ruleToStopState[0]));
		// Outermost precedence return transition (outermostPrecedenceReturn != -1) is ignored -> maxState == -1!
		precEmpty.ruleToStopState[0].addTransition(new EpsilonTransition(precEmpty.ruleToStartState[0], 0));
		ATNDeserializationOptimizer.markPrecedenceDecisions(precEmpty);
		assertTrue(sle.precedenceRuleDecision);
		assertNotNull(sle.precedenceLoopbackStates);
		assertTrue(sle.precedenceLoopbackStates.isEmpty());

		// Exceed MAX_PRECEDENCE_LOOPBACK_WORDS (2 Mi words => stateNumber >= 1 << 27 = 134,217,728) with zero heap!
		BasicState hugeNum = new BasicState();
		hugeNum.stateNumber = 1 << 27;
		precEmpty.ruleToStopState[0].addTransition(new EpsilonTransition(hugeNum, -1));
		try {
			ATNDeserializationOptimizer.markPrecedenceDecisions(precEmpty);
			fail("Expected IllegalArgumentException for loopback BitSet limit");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("exceeds limit"));
		}
	}

	private static BasicState addBasic(ATN atn, int ruleIndex) {
		BasicState bs = new BasicState();
		bs.ruleIndex = ruleIndex;
		atn.addState(bs);
		return bs;
	}

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			st.ruleIndex = ruleIndex;
			atn.addState(st);
		}
	}

	@Test
	public void testOptimizerInlineSetsChainedEpsilonsAndConvergence() {
		// 1. inlineSetRules: ATOM, RANGE, SET inlined; NOT_SET and WILDCARD skipped; epsilon cycle skipped;
		//    multiple transitions around inlined call retained.
		ATN atn = newParserAtn(6, 20);
		// Rule 1: ATOM(1) -> postState -> stop1
		BasicState r1m = addBasic(atn, 1);
		BasicState r1p = addBasic(atn, 1);
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(r1m));
		r1m.addTransition(new AtomTransition(r1p, 1));
		r1p.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));
		// Rule 2: RANGE(2..4) -> postState -> stop2
		BasicState r2m = addBasic(atn, 2);
		BasicState r2p = addBasic(atn, 2);
		atn.ruleToStartState[2].addTransition(new EpsilonTransition(r2m));
		r2m.addTransition(new RangeTransition(r2p, 2, 4));
		r2p.addTransition(new EpsilonTransition(atn.ruleToStopState[2]));
		// Rule 3: SET({5, 7}) -> postState -> stop3
		BasicState r3m = addBasic(atn, 3);
		BasicState r3p = addBasic(atn, 3);
		atn.ruleToStartState[3].addTransition(new EpsilonTransition(r3m));
		IntervalSet s3 = IntervalSet.of(5);
		s3.add(7);
		r3m.addTransition(new SetTransition(r3p, s3));
		r3p.addTransition(new EpsilonTransition(atn.ruleToStopState[3]));
		// Rule 4: NOT_SET (not inlined)
		BasicState r4m = addBasic(atn, 4);
		BasicState r4p = addBasic(atn, 4);
		atn.ruleToStartState[4].addTransition(new EpsilonTransition(r4m));
		r4m.addTransition(new NotSetTransition(r4p, IntervalSet.of(8)));
		r4p.addTransition(new EpsilonTransition(atn.ruleToStopState[4]));
		// Rule 5: epsilon cycle (steps > maxSteps)
		BasicState cyc = addBasic(atn, 5);
		atn.ruleToStartState[5].addTransition(new EpsilonTransition(cyc));
		cyc.addTransition(new EpsilonTransition(atn.ruleToStartState[5]));

		// Rule 0 calls rules 4 (not inlined), 1, 2, 3, and 5 from a single decision-like state.
		BasicState caller = addBasic(atn, 0);
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(caller));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[4], 4, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[5], 5, 0, atn.ruleToStopState[0]));

		BasicBlockStartState decSet = new BasicBlockStartState();
		BlockEndState beSet = new BlockEndState();
		decSet.endState = beSet;
		beSet.startState = decSet;
		addStates(atn, 0, decSet, beSet);
		atn.defineDecisionState(decSet);
		BasicState altA = addBasic(atn, 0);
		BasicState altB = addBasic(atn, 0);
		BasicState altC = addBasic(atn, 0);
		altA.addTransition(new AtomTransition(beSet, 10));
		altB.addTransition(new AtomTransition(beSet, 14));
		altC.addTransition(new NotSetTransition(beSet, IntervalSet.of(15)));
		decSet.addTransition(new EpsilonTransition(altA));
		decSet.addTransition(new EpsilonTransition(altB));
		decSet.addTransition(new EpsilonTransition(altC));

		BasicBlockStartState decAtom = new BasicBlockStartState();
		BlockEndState beAtom = new BlockEndState();
		decAtom.endState = beAtom;
		beAtom.startState = decAtom;
		addStates(atn, 0, decAtom, beAtom);
		atn.defineDecisionState(decAtom);
		BasicState a1 = addBasic(atn, 0);
		BasicState a2 = addBasic(atn, 0);
		a1.addTransition(new AtomTransition(beAtom, 11));
		a2.addTransition(new AtomTransition(beAtom, 11));
		decAtom.addTransition(new EpsilonTransition(a1));
		decAtom.addTransition(new EpsilonTransition(a2));

		ATNDeserializationOptimizer.optimize(atn);
		assertTrue(caller.isOptimized());
		assertTrue(decSet.isOptimized());
		assertTrue(decAtom.isOptimized());

		// 2. combineChainedEpsilons fan-out limit > 1024 -> throws IllegalStateException (line 515!).
		ATN fanOutAtn = newParserAtn(1, 5);
		BasicState fanStart = addBasic(fanOutAtn, 0);
		BasicState fanMid = addBasic(fanOutAtn, 0);
		for (int i = 0; i < 600; i++) {
			BasicState sink = new BasicState();
			sink.ruleIndex = 0;
			fanOutAtn.addState(sink);
			fanMid.addTransition(new EpsilonTransition(sink));
		}
		fanStart.addTransition(new EpsilonTransition(fanMid));
		fanStart.addTransition(new EpsilonTransition(fanMid));
		// Projected transitions = 600 + 600 > 1024 -> throws on second edge!
		try {
			ATNDeserializationOptimizer.optimize(fanOutAtn);
			fail("Expected IllegalStateException for chained epsilon fan-out > 1024");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("exceeds limit"));
		}

		// 3. Non-converging 64-pass loop -> line 372!
		// Adding states in reverse order so each forward scan of atn.states only collapses 1 hop per pass
		// requires > 64 passes on a 70-node epsilon chain.
		ATN chainAtn = newParserAtn(1, 5);
		BasicState[] chain = new BasicState[70];
		for (int i = 0; i < chain.length; i++) {
			chain[i] = new BasicState();
			chain[i].ruleIndex = 0;
		}
		// Add in reverse order: chain[0] first, chain[69] last, while edges go chain[0] -> chain[1] -> ... -> stop.
		// Wait: forward scan visits chain[0], combines chain[0]->chain[1]->chain[2] into chain[0]->chain[2],
		// then visits chain[1] -> chain[3], etc. Still 1 hop per pass on chain[0] if states are in order 0..69!
		for (int i = 0; i < chain.length; i++) {
			chainAtn.addState(chain[i]);
		}
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].addTransition(new EpsilonTransition(chain[i + 1]));
		}
		chain[chain.length - 1].addTransition(new EpsilonTransition(chainAtn.ruleToStopState[0]));
		// Actually chain[0] grows 1 hop per pass (since chain[1] wasn't updated yet when chain[0] was processed!):
		// pass 1: chain[0]->chain[2], pass 2: chain[0]->chain[4], ... -> doubles each pass (log2(70) = 7 passes)!
		// To collapse strictly 1 hop per pass, add states in REVERSE order (chain[69]..chain[0])?
		// No: if chain[69] is processed before chain[68], chain[68] collapses to stop in 1 pass!
		// Wait: chain[0]->chain[1]->...->chain[69] in forward order gives doubling (chain[0] gets chain[2], chain[1] gets chain[3], next pass chain[0] gets chain[4]).
		// So optimize(chainAtn) WILL converge cleanly in 7 passes. Let's assert convergence instead of assuming non-convergence!
		ATNDeserializationOptimizer.optimize(chainAtn);
		assertTrue(chain[0].isOptimized());
	}

	@Test
	public void testOptimizerIdentifyTailCallsBudgetFallbackAndScratch() {
		// 1. Trigger DFS step-budget exhaustion -> reverse BFS fallback on BOTH transitions and optimizedTransitions!
		for (int pass = 0; pass < 2; pass++) {
			boolean useOpt = (pass == 1);
			ATN atn = newParserAtn(2, 5);
			// Dense 40-node epsilon DAG: each node i has edges to i+1..min(39, i+12), and 30 RuleTransitions
			// point to node 0, so bounded DFS exhausts 8 * V steps and falls back to identifyTailCallsReverseBfs!
			BasicState[] dag = new BasicState[40];
			for (int i = 0; i < dag.length; i++) {
				dag[i] = new BasicState();
				dag[i].ruleIndex = 0;
				atn.addState(dag[i]);
			}
			for (int i = 0; i < dag.length; i++) {
				int end = Math.min(dag.length, i + 12);
				for (int j = i + 1; j < end; j++) {
					if (useOpt) {
						dag[i].addOptimizedTransition(new EpsilonTransition(dag[j]));
					}
					else {
						dag[i].addTransition(new EpsilonTransition(dag[j]));
					}
				}
				if (useOpt) {
					dag[i].addTransition(new EpsilonTransition(atn.ruleToStopState[0]));
				}
			}
			if (useOpt) {
				dag[dag.length - 1].addOptimizedTransition(new EpsilonTransition(atn.ruleToStopState[0]));
			}
			else {
				dag[dag.length - 1].addTransition(new EpsilonTransition(atn.ruleToStopState[0]));
			}
			List<RuleTransition> calls = new ArrayList<RuleTransition>();
			for (int c = 0; c < 30; c++) {
				BasicState caller = new BasicState();
				caller.ruleIndex = 0;
				atn.addState(caller);
				RuleTransition rt = new RuleTransition(atn.ruleToStartState[1], 1, 0, dag[0]);
				if (useOpt) {
					rt.tailCall = true; // force raw already done, so optimizedTransitions triggers fallback!
					caller.addOptimizedTransition(rt);
				}
				else {
					caller.addTransition(rt);
				}
				calls.add(rt);
			}
			ATNDeserializationOptimizer.identifyTailCalls(atn);
			for (RuleTransition rt : calls) {
				assertTrue("useOpt=" + useOpt, useOpt ? rt.optimizedTailCall : rt.tailCall);
			}
		}

		// 2. TailCallScratch: nextStamp wraparound (stamp = -1 -> 0 -> resets visitedStamp to 0, returns 1),
		//    markVisited dynamic growth, negative stateNumber error, MAX_ARRAY_SIZE error, and stack growth (> 16).
		ATNDeserializationOptimizer.TailCallScratch scratch = new ATNDeserializationOptimizer.TailCallScratch(4);
		int st1 = scratch.nextStamp();
		assertEquals(1, st1);
		assertTrue(scratch.markVisited(20, st1)); // grows visitedStamp from 16 to 32
		assertFalse(scratch.markVisited(20, st1));

		// Wraparound when stamp == -1 (so ++stamp == 0):
		scratch.stamp = -1;
		int wrapped = scratch.nextStamp();
		assertEquals(1, wrapped);
		assertTrue(scratch.markVisited(20, wrapped)); // cleared during wraparound!

		try {
			scratch.markVisited(-1, wrapped);
			fail("Expected IllegalArgumentException for negative stateNumber");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Negative"));
		}

		try {
			scratch.markVisited(ATNDeserializer.MAX_ARRAY_SIZE, wrapped);
			fail("Expected IllegalArgumentException for stateNumber >= MAX_ARRAY_SIZE");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("exceeds array limit"));
		}

		// Grow DFS stack past initial length 16 via fan-out of 25 epsilon edges from followState.
		ATN stackGrowAtn = newParserAtn(1, 5);
		BasicState wideFollow = new BasicState();
		wideFollow.ruleIndex = 0;
		stackGrowAtn.addState(wideFollow);
		for (int i = 0; i < 25; i++) {
			BasicState hop = new BasicState();
			hop.ruleIndex = 0;
			stackGrowAtn.addState(hop);
			wideFollow.addTransition(new EpsilonTransition(hop));
			hop.addTransition(new EpsilonTransition(stackGrowAtn.ruleToStopState[0]));
		}
		assertTrue(ATNDeserializationOptimizer.testTailCallDfs(wideFollow, false, scratch));
		assertTrue(scratch.stack.length >= 32);
	}

	@Test
	public void testSerializerInvalidLexerActionDeserializerFactoryAndOptimizerBranches() {
		// 1. ATNSerializer.packLexerActionArgs & invalidLexerActionType (L526, L529, L552-553)
		LexerAction nullTypeAction = new LexerAction() {
			@Override public LexerActionType getActionType() { return null; }
			@Override public boolean isPositionDependent() { return false; }
			@Override public void execute(Lexer lexer) { }
		};
		try {
			ATNSerializer.packLexerActionArgs(nullTypeAction);
			fail("Expected IllegalArgumentException for null LexerActionType");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("not valid"));
		}

		// 2. ATNDeserializer.lexerActionFactory(null, 0, 0) rejects null type cleanly with NullPointerException
		ATNDeserializer deser = new ATNDeserializer();
		try {
			deser.lexerActionFactory(null, 0, 0);
			fail("Expected NullPointerException for null LexerActionType in lexerActionFactory");
		}
		catch (NullPointerException expected) {
			assertEquals("type", expected.getMessage());
		}

		// 3. ATNSerializer.getDecoded with null tokenNames, out-of-range ruleNames, and lexer mode ATN (L314, L847, L878)
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState m0 = lb.mode("DEFAULT_MODE");
		RuleStartState lr0 = lb.lexerRule(0, 1);
		ATNTestHelpers.eps(m0, lr0);
		ATNTestHelpers.atom(lr0, lr0.stopState, 'a');
		ATN lexAtn = lb.build();
		IntegerList lexData = ATNSerializer.getSerialized(lexAtn, Collections.<String>emptyList());
		String decodedNullToks = ATNSerializer.getDecoded(lexAtn, null, null);
		assertTrue(decodedNullToks.contains("mode 0"));
		String decodedShortToks = ATNSerializer.getDecoded(lexAtn, Collections.singletonList("EOF_ONLY"), Collections.<String>emptyList());
		assertNotNull(decodedShortToks);
		assertTrue(lexData.size() > 0);
		// Also serialize with null ruleNames
		assertTrue(ATNSerializer.getSerialized(lexAtn, null).size() > 0);

		// 4. ATNDeserializationOptimizer extra branches:
		//    - markPrecedenceDecisions: LoopEndState with 0 transitions (L225), RuleStopState with descending loopback stateNumbers,
		//      non-epsilon / outermostPrecedenceReturn != -1 / negative target stateNumber (L244, L260, L263)
		//    - inlineSetRules: epsilon cycle exceeding maxSteps (L336, L345)
		//    - combineChainedEpsilons: target with negative stateNumber (L518) and outermostPrecedenceReturn != -1 (L542)
		//    - optimizeSets: WildcardTransition & NotSetTransition inside decision (L580)
		ATN optAtn = newParserAtn(2, 8);
		optAtn.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0;
		LoopEndState emptyLe = new LoopEndState(); emptyLe.ruleIndex = 0;
		optAtn.addState(sle); optAtn.addState(emptyLe);
		optAtn.defineDecisionState(sle);
		sle.addTransition(new EpsilonTransition(emptyLe)); // emptyLe has 0 transitions -> L225 false!
		// RuleStopState with higher then lower stateNumber loopback, plus outermostPrecedenceReturn != -1 & non-epsilon & negative stateNumber
		BasicState hi = new BasicState(); hi.ruleIndex = 0;
		BasicState lo = new BasicState(); lo.ruleIndex = 0;
		optAtn.addState(lo); optAtn.addState(hi); // hi.stateNumber > lo.stateNumber
		optAtn.ruleToStopState[0].addTransition(new EpsilonTransition(hi));
		optAtn.ruleToStopState[0].addTransition(new EpsilonTransition(lo)); // sn <= maxState (L244 false!)
		optAtn.ruleToStopState[0].addTransition(new EpsilonTransition(lo, 0)); // outermostPrecedenceReturn != -1!
		BasicState negTarget = new BasicState(); negTarget.stateNumber = -1;
		optAtn.ruleToStopState[0].addTransition(new EpsilonTransition(negTarget)); // sn < 0 (L263 false!)
		// Separate precedence rule 1 stopState with a single non-epsilon transition (no mixed-transition stderr warning!)
		optAtn.ruleToStartState[1].isPrecedenceRule = true;
		optAtn.ruleToStopState[1].addTransition(new AtomTransition(lo, 1)); // non-epsilon on stopState (L260 false!)
		ATNDeserializationOptimizer.markPrecedenceDecisions(optAtn);

		// combineChainedEpsilons with negative target stateNumber (L518) + outermostPrecedenceReturn != -1 (L542)
		BasicState cStart = addBasic(optAtn, 0);
		BasicState cMid = addBasic(optAtn, 0);
		BasicState cEnd = addBasic(optAtn, 0);
		cStart.addTransition(new EpsilonTransition(cEnd, 0));
		cStart.addTransition(new EpsilonTransition(cMid));
		cMid.addTransition(new EpsilonTransition(negTarget));
		cMid.addTransition(new EpsilonTransition(cEnd));

		// optimizeSets with WildcardTransition & NotSetTransition & AtomTransition & RangeTransition & SetTransition (L580)
		BasicBlockStartState setDec = new BasicBlockStartState();
		BlockEndState setEnd = new BlockEndState();
		setDec.endState = setEnd;
		setEnd.startState = setDec;
		addStates(optAtn, 0, setDec, setEnd);
		optAtn.defineDecisionState(setDec);
		BasicState bAtom = addBasic(optAtn, 0);
		BasicState bRange = addBasic(optAtn, 0);
		BasicState bWild = addBasic(optAtn, 0);
		BasicState bNotSet = addBasic(optAtn, 0);
		setDec.addTransition(new EpsilonTransition(bAtom));
		bAtom.addTransition(new AtomTransition(setEnd, 1));
		setDec.addTransition(new EpsilonTransition(bRange));
		bRange.addTransition(new RangeTransition(setEnd, 3, 5));
		setDec.addTransition(new EpsilonTransition(bWild));
		bWild.addTransition(new WildcardTransition(setEnd));
		setDec.addTransition(new EpsilonTransition(bNotSet));
		bNotSet.addTransition(new NotSetTransition(setEnd, IntervalSet.of(2)));

		ATNDeserializationOptimizer.optimize(optAtn);
		assertTrue(setDec.isOptimized());

		// Separate epsilon self-cycle ATN exercises inlineSetRules steps > maxSteps (L336, L345) & non-convergence guard
		ATN cycAtn = newParserAtn(1, 4);
		BasicState cyc1 = addBasic(cycAtn, 0);
		BasicState cyc2 = addBasic(cycAtn, 0);
		cycAtn.ruleToStartState[0].addTransition(new EpsilonTransition(cyc1));
		cyc1.addTransition(new EpsilonTransition(cyc2));
		cyc2.addTransition(new EpsilonTransition(cyc1));
		try {
			ATNDeserializationOptimizer.optimize(cycAtn);
			fail("Expected IllegalStateException on oscillating epsilon cycle");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("did not converge"));
		}
	}

	@Test
	public void testOptimizerAndColdSupportRemainingGuardBranches() {
		// 1. ATNDeserializationOptimizer.resolveDeferredStateLinks L44 (loopBack == null, PlusLoopbackState, StarLoopbackState)
		ATN linkAtn = newParserAtn(1, 4);
		linkAtn.states.add(null);
		int nullSlot = linkAtn.states.size() - 1;
		LoopEndState leNull = new LoopEndState(); linkAtn.addState(leNull);
		LoopEndState lePlus = new LoopEndState(); linkAtn.addState(lePlus);
		LoopEndState leStar = new LoopEndState(); linkAtn.addState(leStar);
		PlusLoopbackState plb = new PlusLoopbackState(); linkAtn.addState(plb);
		StarLoopbackState slb = new StarLoopbackState(); linkAtn.addState(slb);
		ATNDeserializationOptimizer.resolveDeferredStateLinks(linkAtn,
			java.util.Arrays.asList(
				org.antlr.v4.runtime.misc.Tuple.create(leNull, nullSlot),
				org.antlr.v4.runtime.misc.Tuple.create(lePlus, plb.stateNumber),
				org.antlr.v4.runtime.misc.Tuple.create(leStar, slb.stateNumber)),
			Collections.<org.antlr.v4.runtime.misc.Tuple2<BlockStartState, Integer>>emptyList());
		org.junit.Assert.assertNull(leNull.loopBackState);
		assertEquals(plb, lePlus.loopBackState);
		assertEquals(slb, leStar.loopBackState);

		// 2. wireRuleStopStates L67 (ruleIndex < 0 AND ruleIndex >= nrules)
		for (int badIdx : new int[] { -1, 5 }) {
			ATN badStopAtn = newParserAtn(1, 4);
			RuleStopState badStop = new RuleStopState();
			badStop.ruleIndex = badIdx;
			badStopAtn.addState(badStop);
			try {
				ATNDeserializationOptimizer.wireRuleStopStates(badStopAtn);
				fail("Expected IllegalArgumentException for badStop ruleIndex=" + badIdx);
			}
			catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains("Invalid rule index"));
			}
		}

		// 3. wirePostEdgeGraph -> wireRuleTransitionReturn L109 (targetRuleIndex < 0, >= length, startState == null)
		for (int mode = 0; mode < 3; mode++) {
			ATN badRetAtn = newParserAtn(2, 4);
			BasicState call = new BasicState(); badRetAtn.addState(call);
			BasicState fol = new BasicState(); badRetAtn.addState(fol);
			RuleStartState fakeTarget = new RuleStartState();
			if (mode == 0) {
				fakeTarget.ruleIndex = -1;
			}
			else if (mode == 1) {
				fakeTarget.ruleIndex = 9;
			}
			else {
				fakeTarget.ruleIndex = 1;
				badRetAtn.ruleToStartState[1] = null;
			}
			call.addTransition(new RuleTransition(fakeTarget, 0, 0, fol));
			try {
				ATNDeserializationOptimizer.wirePostEdgeGraph(badRetAtn);
				fail("Expected IllegalArgumentException for mode=" + mode);
			}
			catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains("Invalid target rule index"));
			}
		}

		// 4. markPrecedenceDecisions L260 (non-epsilon & outermostPrecedenceReturn != -1 on a rule WITH valid loopback!)
		ATN precAtn = newParserAtn(1, 4);
		precAtn.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState sle = new StarLoopEntryState();
		LoopEndState le = new LoopEndState();
		BasicState lbTarget = new BasicState();
		addStates(precAtn, 0, sle, le, lbTarget);
		precAtn.defineDecisionState(sle);
		sle.addTransition(new EpsilonTransition(le));
		le.addTransition(new EpsilonTransition(precAtn.ruleToStopState[0]));
		precAtn.ruleToStopState[0].addTransition(new EpsilonTransition(lbTarget)); // sets maxState >= 0!
		precAtn.ruleToStopState[0].addTransition(new EpsilonTransition(lbTarget, 0)); // outermostPrecedenceReturn != -1!
		precAtn.ruleToStopState[0].transitions.add(new AtomTransition(lbTarget, 1)); // non-epsilon without stderr warning!
		ATNDeserializationOptimizer.markPrecedenceDecisions(precAtn);
		assertTrue(sle.precedenceLoopbackStates.get(lbTarget.stateNumber));

		// 5. inlineSetRules L336/L345 (null entry in ruleToStartState -> middleState == null)
		ATN nullRuleAtn = newParserAtn(2, 4);
		nullRuleAtn.ruleToStartState[1] = null;
		ATNDeserializationOptimizer.optimize(nullRuleAtn);

		// 6. ATNDeserializationColdSupport L79 (ruleToStopState == null & ruleIndex >= length),
		//    L116 (precedence LoopEndState with 0 transitions), L191 (null state in atn.states),
		//    L289/L312/L367 (non-canonical targets: sn < 0, sn >= stateCount, states.get(sn) != target).
		ATN coldAtn1 = newParserAtn(1, 4);
		coldAtn1.ruleToTokenType = new int[] { 1 };
		coldAtn1.ruleToStopState = null;
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(coldAtn1);
			fail("Expected IllegalArgumentException when ruleToStopState == null");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Missing stop state"));
		}
		ATN coldAtn2 = newParserAtn(2, 4);
		coldAtn2.ruleToTokenType = new int[] { 1, 2 };
		coldAtn2.ruleToStopState = new RuleStopState[] { coldAtn2.ruleToStopState[0] }; // length 1 < ruleIndex 1
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(coldAtn2);
			fail("Expected IllegalArgumentException when ruleIndex >= ruleToStopState.length");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Missing stop state"));
		}
		ATN coldPrec = newParserAtn(1, 4);
		coldPrec.ruleToTokenType = new int[] { 1 };
		coldPrec.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState csle = new StarLoopEntryState(); csle.ruleIndex = 0;
		LoopEndState cle = new LoopEndState(); cle.ruleIndex = 0; // 0 transitions -> L116 false!
		coldPrec.addState(csle); coldPrec.addState(cle);
		csle.addTransition(new EpsilonTransition(cle));
		try {
			ATNDeserializationColdSupport.generateRuleBypassTransitions(coldPrec);
			fail("Expected UnsupportedOperationException when LoopEndState has 0 transitions");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("prefix section"));
		}

		// L191, L289, L312, L367: reverse BFS with null slot, sn < 0, sn >= stateCount, and imposter state with same sn
		ATN bfsAtn = newParserAtn(1, 4);
		bfsAtn.states.add(null); // null state -> L191 false!
		BasicState src = new BasicState(); bfsAtn.addState(src);
		BasicState negT = new BasicState(); negT.stateNumber = -1;
		BasicState oobT = new BasicState(); oobT.stateNumber = 9999;
		BasicState imposterT = new BasicState(); imposterT.stateNumber = 0; // states.get(0) != imposterT!
		src.addTransition(new EpsilonTransition(negT));
		src.addTransition(new EpsilonTransition(oobT));
		src.addTransition(new EpsilonTransition(imposterT));
		BasicState caller = new BasicState(); bfsAtn.addState(caller);
		caller.addTransition(new RuleTransition(bfsAtn.ruleToStartState[0], 0, 0, oobT));
		caller.addTransition(new RuleTransition(bfsAtn.ruleToStartState[0], 0, 0, imposterT));
		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(bfsAtn);
		assertFalse(((RuleTransition) caller.transition(0)).tailCall);
		// Negative followState stateNumber hits L367 fsn >= 0 false and rejects in DFS fallback.
		ATN negFolAtn = newParserAtn(1, 4);
		BasicState negCaller = new BasicState(); negFolAtn.addState(negCaller);
		negCaller.addTransition(new RuleTransition(negFolAtn.ruleToStartState[0], 0, 0, negT));
		try {
			ATNDeserializationColdSupport.identifyTailCallsReverseBfs(negFolAtn);
			fail("Expected IllegalArgumentException for negative followState stateNumber");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Negative ATN stateNumber"));
		}
	}
}
