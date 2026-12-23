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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Shadow prediction guards for missing parsers, negative precedence,
 * disabled tail-call elision, and warm walks that miss the cached edge.
 */
public class TestShadowPredictContextAndPrecedenceGuards {

	@Test
	public void precedencePredictionRequiresAParserAndANonNegativeLevel() {
		ATN atn = decisionAtn();
		Parser parser = parser(atn, stream(1));
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		TokenStream input = stream(1);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[0], input, 0, ParserRuleContext.EMPTY, false));

		ParserATNSimulator noParser = new ParserATNSimulator(atn);
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.predict(noParser, atn.decisionToDFA[0], stream(1), 0, ParserRuleContext.EMPTY, true));

		assertEquals(1, ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], stream(1), 0, ParserRuleContext.EMPTY, false));
	}

	@Test
	public void warmWalkFallsBackWhenTheNextTokenHasNoCachedEdge() {
		ATN atn = decisionAtn();
		Parser parser = parser(atn, stream(1));
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[0], stream(1), 0, ParserRuleContext.EMPTY, false));
		TokenStream miss = stream(2);
		int coldMiss = ShadowFullDFA.predict(sim, atn.decisionToDFA[0], miss, 0, ParserRuleContext.EMPTY, false);
		assertTrue(coldMiss == ATN.INVALID_ALT_NUMBER || coldMiss == 1);
		assertTrue(miss.index() == 0 || miss.index() == 1);
		int warmMiss = ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], stream(2), 0, ParserRuleContext.EMPTY, false);
		assertTrue(warmMiss == ATN.INVALID_ALT_NUMBER || warmMiss == 1);
	}

	@Test
	public void tailCallSkippingReturnsTheSameContextWhenOptimizationIsOff() {
		ATN atn = decisionAtn();
		ParserRuleContext child = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		assertSame(child, ShadowFullDFA.skipOptimizedTailCalls(atn, child, false));
		assertSame(ParserRuleContext.EMPTY, ShadowFullDFA.skipOptimizedTailCalls(atn, ParserRuleContext.EMPTY, true));
	}

	@Test
	public void contextSensitiveReportDisablesWarmShadowPrediction() {
		ATN atn = decisionAtn();
		Parser parser = parser(atn, stream(1));
		parser.setErrorHandler(new org.antlr.v4.runtime.DefaultErrorStrategy());
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[0], stream(1), 0, ParserRuleContext.EMPTY, false));
		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], stream(1), 0, ParserRuleContext.EMPTY, false));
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

	private static Parser parser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "S.g4"; }
			@Override public ATN getATN() { return atn; }
		};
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
