/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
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
 * Prediction on a generic buffered token stream.
 */
public class TestSimulatorGenericStreamAndFlatMiss {

	@Test
	public void adaptivePredictAcceptsAGenericBufferedStream() {
		ATN atn = decisionAtn();
		TokenStream generic = genericStream(1);
		Parser parser = parser(atn, generic);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		assertEquals(1, sim.adaptivePredict(generic, 0, ParserRuleContext.EMPTY));
		assertEquals(1, sim.adaptivePredict(genericStream(1), 0, ParserRuleContext.EMPTY));
		assertTrue(atn.decisionToDFA[0].states.size() >= 0);
	}

	private static ATN decisionAtn() {
		ATN atn = new ATN(ATNType.PARSER, 1);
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

	private static Parser parser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "S.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static TokenStream genericStream(int... types) {
		List<Token> tokens = new ArrayList<Token>();
		for (int type : types) {
			tokens.add(new CommonToken(type, "t" + type));
		}
		BufferedTokenStream stream = new BufferedTokenStream(new ListTokenSource(tokens));
		stream.LA(1);
		return stream;
	}
}
