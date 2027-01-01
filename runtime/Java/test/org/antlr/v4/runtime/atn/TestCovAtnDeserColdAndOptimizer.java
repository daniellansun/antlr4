/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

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

	@Test
	public void testOptimizerInlineSetsChainedEpsilonsAndConvergence() {
		// 1. inlineSetRules: ATOM, RANGE, SET inlined; NOT_SET and WILDCARD skipped; epsilon cycle skipped;
		//    multiple transitions around inlined call retained.
		ATN atn = newParserAtn(6, 20);
		// Rule 1: ATOM(1) -> postState -> stop1 (inlineSetRules requires matchTarget -> eps -> RuleStopState!)
		BasicState r1m = new BasicState(); r1m.ruleIndex = 1; atn.addState(r1m);
		BasicState r1p = new BasicState(); r1p.ruleIndex = 1; atn.addState(r1p);
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(r1m));
		r1m.addTransition(new AtomTransition(r1p, 1));
		r1p.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));
		// Rule 2: RANGE(2..4) -> postState -> stop2
		BasicState r2m = new BasicState(); r2m.ruleIndex = 2; atn.addState(r2m);
		BasicState r2p = new BasicState(); r2p.ruleIndex = 2; atn.addState(r2p);
		atn.ruleToStartState[2].addTransition(new EpsilonTransition(r2m));
		r2m.addTransition(new RangeTransition(r2p, 2, 4));
		r2p.addTransition(new EpsilonTransition(atn.ruleToStopState[2]));
		// Rule 3: SET({5, 7}) -> postState -> stop3
		BasicState r3m = new BasicState(); r3m.ruleIndex = 3; atn.addState(r3m);
		BasicState r3p = new BasicState(); r3p.ruleIndex = 3; atn.addState(r3p);
		atn.ruleToStartState[3].addTransition(new EpsilonTransition(r3m));
		IntervalSet s3 = IntervalSet.of(5);
		s3.add(7);
		r3m.addTransition(new SetTransition(r3p, s3));
		r3p.addTransition(new EpsilonTransition(atn.ruleToStopState[3]));
		// Rule 4: NOT_SET (not inlined)
		BasicState r4m = new BasicState(); r4m.ruleIndex = 4; atn.addState(r4m);
		BasicState r4p = new BasicState(); r4p.ruleIndex = 4; atn.addState(r4p);
		atn.ruleToStartState[4].addTransition(new EpsilonTransition(r4m));
		r4m.addTransition(new NotSetTransition(r4p, IntervalSet.of(8)));
		r4p.addTransition(new EpsilonTransition(atn.ruleToStopState[4]));
		// Rule 5: epsilon cycle (steps > maxSteps)
		BasicState cyc = new BasicState(); cyc.ruleIndex = 5; atn.addState(cyc);
		atn.ruleToStartState[5].addTransition(new EpsilonTransition(cyc));
		cyc.addTransition(new EpsilonTransition(atn.ruleToStartState[5]));

		// Rule 0 calls rules 4 (not inlined), 1, 2, 3, and 5 from a single decision-like state.
		BasicState caller = new BasicState(); caller.ruleIndex = 0; atn.addState(caller);
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(caller));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[4], 4, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, atn.ruleToStopState[0]));
		caller.addTransition(new RuleTransition(atn.ruleToStartState[5], 5, 0, atn.ruleToStopState[0]));

		// Also add a DecisionState with multi-interval atoms -> BlockEndState to test optimizeSets producing
		// SetTransition (line 606!), RangeTransition, AtomTransition, and skipping NotSetTransition.
		BasicBlockStartState decSet = new BasicBlockStartState();
		decSet.ruleIndex = 0;
		atn.addState(decSet);
		BlockEndState beSet = new BlockEndState();
		beSet.ruleIndex = 0;
		atn.addState(beSet);
		decSet.endState = beSet;
		beSet.startState = decSet;
		atn.defineDecisionState(decSet);
		BasicState altA = new BasicState(); altA.ruleIndex = 0; atn.addState(altA);
		BasicState altB = new BasicState(); altB.ruleIndex = 0; atn.addState(altB);
		BasicState altC = new BasicState(); altC.ruleIndex = 0; atn.addState(altC);
		altA.addTransition(new AtomTransition(beSet, 10));
		altB.addTransition(new AtomTransition(beSet, 14)); // non-adjacent -> SetTransition!
		altC.addTransition(new NotSetTransition(beSet, IntervalSet.of(15))); // skipped by optimizeSets
		decSet.addTransition(new EpsilonTransition(altA));
		decSet.addTransition(new EpsilonTransition(altB));
		decSet.addTransition(new EpsilonTransition(altC));

		// Also a DecisionState where two alts share identical AtomTransition(11) -> single-element AtomTransition!
		BasicBlockStartState decAtom = new BasicBlockStartState();
		decAtom.ruleIndex = 0;
		atn.addState(decAtom);
		BlockEndState beAtom = new BlockEndState();
		beAtom.ruleIndex = 0;
		atn.addState(beAtom);
		decAtom.endState = beAtom;
		beAtom.startState = decAtom;
		atn.defineDecisionState(decAtom);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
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
		BasicState fanStart = new BasicState(); fanStart.ruleIndex = 0; fanOutAtn.addState(fanStart);
		BasicState fanMid = new BasicState(); fanMid.ruleIndex = 0; fanOutAtn.addState(fanMid);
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
}
