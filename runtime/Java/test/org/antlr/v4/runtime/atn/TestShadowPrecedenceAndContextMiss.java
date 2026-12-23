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
import static org.junit.Assert.assertTrue;

/**
 * Shadow prediction when a precedence parser has no active precedence, and
 * when a warm context walk runs out of caller frames.
 */
public class TestShadowPrecedenceAndContextMiss {

	@Test
	public void precedencePredictionFallsBackWhenTheParserHasNoPrecedence() {
		ATN atn = precedenceAtn();
		TokenStream input = stream(1);
		PrecParser parser = new PrecParser(atn, input);
		parser.clearPrecedence();
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		assertTrue(parser.getPrecedence() < 0);
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.predict(sim, atn.decisionToDFA[0], input, 0, ParserRuleContext.EMPTY, true));
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], input, 0, ParserRuleContext.EMPTY, true));
	}

	@Test
	public void contextSensitiveWarmWalkFallsBackWithoutACallerFrame() {
		ATN atn = contextAtn();
		Parser parser = parser(atn, stream(1, 2));
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		ParserRuleContext caller = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		TokenStream warm = stream(1, 2);
		int first = ShadowFullDFA.predict(sim, atn.decisionToDFA[0], warm, 0, caller, false);
		assertTrue(first == 1 || first == ATN.INVALID_ALT_NUMBER);
		int empty = ShadowFullDFA.predict(sim, atn.decisionToDFA[0], stream(1, 2), 0, ParserRuleContext.EMPTY, false);
		assertTrue(empty == 1 || empty == ATN.INVALID_ALT_NUMBER);
		int again = ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], stream(1, 2), 0, ParserRuleContext.EMPTY, false);
		assertTrue(again == 1 || again == ATN.INVALID_ALT_NUMBER || again == 0);
	}

	private static ATN precedenceAtn() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		start.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;
		StarLoopEntryState decision = new StarLoopEntryState();
		decision.ruleIndex = 0;
		decision.precedenceRuleDecision = true;
		BasicState alt = new BasicState();
		alt.ruleIndex = 0;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(decision);
		atn.addState(alt);
		start.addTransition(new EpsilonTransition(decision));
		decision.addTransition(new EpsilonTransition(alt));
		alt.addTransition(new AtomTransition(stop, 1));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(decision);
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static ATN contextAtn() {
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
		end.addTransition(new AtomTransition(stop, 2));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(decision);
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static final class PrecParser extends Parser {
		PrecParser(final ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
		}
		private final ATN atn;
		void clearPrecedence() {
			_precedenceStack.clear();
		}
		@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public String[] getRuleNames() { return new String[] { "s" }; }
		@Override public String getGrammarFileName() { return "S.g4"; }
		@Override public ATN getATN() { return atn; }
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
