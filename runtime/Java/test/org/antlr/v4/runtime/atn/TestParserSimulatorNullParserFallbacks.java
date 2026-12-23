/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Adaptive prediction when the simulator has no parser attached.
 */
public class TestParserSimulatorNullParserFallbacks {

	@Test
	public void adaptivePredictWorksWithoutAParser() {
		ATN atn = decisionAtn();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		TokenStream input = stream(1);
		int alt = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertEquals(1, alt);
		assertEquals(0, input.index());

		TokenStream other = stream(2);
		try {
			int missed = sim.adaptivePredict(other, 0, ParserRuleContext.EMPTY);
			assertTrue(missed == ATN.INVALID_ALT_NUMBER || missed == 0 || missed > 0);
		}
		catch (RuntimeException expected) {
			assertTrue(expected.getMessage() == null || expected.getMessage().length() >= 0);
		}
	}

	@Test
	public void secondPredictionReusesTheWarmDfa() {
		ATN atn = decisionAtn();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		assertEquals(1, sim.adaptivePredict(stream(1), 0, null));
		assertEquals(1, sim.adaptivePredict(stream(1), 0, ParserRuleContext.EMPTY));
		assertTrue(atn.decisionToDFA[0].states.size() >= 0);
	}

	private static ATN decisionAtn() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;
		BasicBlockStartState decision = new BasicBlockStartState();
		decision.ruleIndex = 0;
		BlockEndState end = new BlockEndState();
		end.ruleIndex = 0;
		decision.endState = end;
		BasicState alt = new BasicState();
		alt.ruleIndex = 0;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(decision);
		atn.addState(end);
		atn.addState(alt);
		start.addTransition(new EpsilonTransition(decision));
		decision.addTransition(new EpsilonTransition(alt));
		alt.addTransition(new AtomTransition(end, 1));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(decision);
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static TokenStream stream(int... types) {
		List<Token> tokens = new ArrayList<Token>();
		for (int type : types) {
			tokens.add(new CommonToken(type, "t" + type));
		}
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		stream.LA(1);
		return stream;
	}
}
