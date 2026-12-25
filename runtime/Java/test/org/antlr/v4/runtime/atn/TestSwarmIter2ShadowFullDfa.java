/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Package-private unit tests for Iteration 2 {@link ATNCacheSupport} flat
 * {@code invokingReturnStates} table construction, cross-decision sharing on
 * {@link ShadowFullDFA}, tail-call skipping, and
 * {@link ATN#invalidateClosureTables()} invalidation.
 */
public class TestSwarmIter2ShadowFullDfa {

	@Test
	public void testBuildResolveAndSkipInvokingReturnStatesAndInvalidation() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState e0 = new RuleStopState();
		BasicState invNormal = new BasicState();
		BasicState folNormal = new BasicState();
		BasicState invNonOptTail = new BasicState();
		BasicState folNonOptTail = new BasicState();
		BasicState invOptTail = new BasicState();
		BasicState folOptTail = new BasicState();
		BasicState nonRuleState = new BasicState();
		BasicBlockStartState dec0 = new BasicBlockStartState();
		BasicBlockStartState dec1 = new BasicBlockStartState();
		BlockEndState bend = new BlockEndState();

		for (ATNState st : new ATNState[] {
			r0, e0, invNormal, folNormal, invNonOptTail, folNonOptTail,
			invOptTail, folOptTail, nonRuleState, dec0, dec1, bend
		}) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.stopState = e0;
		dec0.endState = bend;
		dec1.endState = bend;
		atn.defineDecisionState(dec0);
		atn.defineDecisionState(dec1);

		// Non-tail RuleTransition
		invNormal.addTransition(new RuleTransition(r0, 0, 0, folNormal));
		// Tail call but NOT optimizedTailCall -> must encode positive followState
		RuleTransition rtNonOpt = new RuleTransition(r0, 0, 0, folNonOptTail);
		rtNonOpt.tailCall = true;
		rtNonOpt.optimizedTailCall = false;
		invNonOptTail.addTransition(rtNonOpt);
		// Optimized tail call -> must encode ~followState (< 0, != Integer.MIN_VALUE)
		RuleTransition rtOpt = new RuleTransition(r0, 0, 0, folOptTail);
		rtOpt.tailCall = true;
		rtOpt.optimizedTailCall = true;
		invOptTail.addTransition(rtOpt);
		// Non-RuleTransition state -> Integer.MIN_VALUE
		nonRuleState.addTransition(new EpsilonTransition(e0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();

		int[] table = ATNCacheSupport.buildInvokingReturnStates(atn);
		assertEquals(folNormal.stateNumber, table[invNormal.stateNumber]);
		assertEquals(folNonOptTail.stateNumber, table[invNonOptTail.stateNumber]);
		assertEquals(~folOptTail.stateNumber, table[invOptTail.stateNumber]);
		assertTrue(table[invOptTail.stateNumber] < 0 && table[invOptTail.stateNumber] != Integer.MIN_VALUE);
		assertEquals(Integer.MIN_VALUE, table[nonRuleState.stateNumber]);
		assertEquals(Integer.MIN_VALUE, table[e0.stateNumber]);

		// Multiple ShadowFullDFA instances on the same ATN must share one int[] instance
		ShadowFullDFA sh0 = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[0]);
		ShadowFullDFA sh1 = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[1]);
		assertNotNull(sh0);
		assertNotNull(sh1);
		assertSame(sh0.invokingReturnStates, sh1.invokingReturnStates);
		assertNotNull(atn.shadowFullDfas);

		// skipOptimizedTailCallsFast + resolveReturnStateSlow
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ParserRuleContext ctxNormal = new ParserRuleContext(ParserRuleContext.EMPTY, invNormal.stateNumber);
		ParserRuleContext ctxOptChain = new ParserRuleContext(ctxNormal, invOptTail.stateNumber);
		ParserRuleContext ctxOrphan = new ParserRuleContext(null, invOptTail.stateNumber);

		sim.optimize_tail_calls = true;
		assertSame(ctxNormal, ATNCacheSupport.skipOptimizedTailCallsFast(sim, table, ctxOptChain));
		assertEquals(folNormal.stateNumber, ATNCacheSupport.resolveReturnStateSlow(sim, table, ctxNormal));
		assertSame(ParserRuleContext.EMPTY, ATNCacheSupport.skipOptimizedTailCallsFast(sim, table, ctxOrphan));
		assertEquals(PredictionContext.EMPTY_FULL_STATE_KEY,
			ATNCacheSupport.resolveReturnStateSlow(sim, table, ParserRuleContext.EMPTY));

		// optimize_tail_calls == false must not skip and must decode ~entry
		sim.optimize_tail_calls = false;
		assertSame(ctxOptChain, ATNCacheSupport.skipOptimizedTailCallsFast(sim, table, ctxOptChain));
		assertEquals(folOptTail.stateNumber, ATNCacheSupport.resolveReturnStateSlow(sim, table, ctxOptChain));

		// OOB / unmapped invokingState falls back cleanly
		sim.optimize_tail_calls = true;
		ParserRuleContext ctxOob = new ParserRuleContext(ParserRuleContext.EMPTY, 999);
		int[] shortTable = new int[1];
		assertSame(ctxNormal, ATNCacheSupport.skipOptimizedTailCallsFast(sim, shortTable, ctxNormal));
		assertEquals(folNormal.stateNumber, ATNCacheSupport.resolveReturnStateSlow(sim, shortTable, ctxNormal));
		assertNotNull(ctxOob);

		// ATN.invalidateClosureTables() must clear shadowFullDfas
		atn.invalidateClosureTables();
		assertNull(atn.shadowFullDfas);
		DFA d0 = atn.decisionToDFA[0];
		ShadowFullDFA rebuilt = ShadowFullDFA.getOrCreate(atn, d0);
		assertNotNull(rebuilt);
		assertNotNull(atn.shadowFullDfas);
	}
}
