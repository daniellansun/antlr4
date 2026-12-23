/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Shadow warm prediction guards for generic streams, negative decisions, and
 * exact ambiguity detection.
 */
public class TestShadowWarmPredictGuards {

	@Test
	public void warmPredictRejectsGenericStreamsAndExactAmbiguityMode() {
		ATN atn = decisionAtn();
		Parser parser = parser(atn, 1);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		BufferedTokenStream generic = generic(1);
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], generic, 0,
				ParserRuleContext.EMPTY, false));

		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], parser.getInputStream(), 0,
				ParserRuleContext.EMPTY, false));

		DFA negative = new DFA(atn.decisionToDFA[0].atnStartState, -1);
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(sim, negative, parser.getInputStream(), 0,
				ParserRuleContext.EMPTY, false));
		assertTrue(parser.getInputStream().index() == 0);
	}

	private static ATN decisionAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState decision = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		decision.ruleIndex = 0;
		end.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		decision.endState = end;
		atn.addState(start);
		atn.addState(decision);
		atn.addState(end);
		atn.addState(stop);
		BasicState left = new BasicState();
		BasicState right = new BasicState();
		left.ruleIndex = 0;
		right.ruleIndex = 0;
		atn.addState(left);
		atn.addState(right);
		start.addTransition(new EpsilonTransition(decision));
		decision.addTransition(new EpsilonTransition(left));
		decision.addTransition(new EpsilonTransition(right));
		left.addTransition(new AtomTransition(end, 1));
		right.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.decisionToState.add(decision);
		decision.decision = 0;
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static Parser parser(final ATN atn, int type) {
		List<Token> tokens = new ArrayList<Token>();
		tokens.add(new CommonToken(type, "t"));
		tokens.add(new CommonToken(Token.EOF));
		final CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		stream.fill();
		return new Parser(stream) {
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public String[] getTokenNames() { return new String[] { null, "A", "B" }; }
		};
	}

	private static BufferedTokenStream generic(int type) {
		List<Token> tokens = new ArrayList<Token>();
		tokens.add(new CommonToken(type, "t"));
		tokens.add(new CommonToken(Token.EOF));
		BufferedTokenStream stream = new BufferedTokenStream(new ListTokenSource(tokens));
		stream.LA(1);
		return stream;
	}
}
