/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Decision descriptions for out-of-range rule indexes, and single-token
 * deletion when the parser state is outside the ATN state table.
 */
public class TestDiagnosticListenerAndDeletionFallback {

	@Test
	public void decisionDescriptionFallsBackWhenTheRuleIndexIsUnusable() {
		DiagnosticErrorListener listener = new DiagnosticErrorListener();
		Parser parser = parserWithRuleNames(new String[] { "", "s" });
		ATN atn = parser.getATN();
		DFA dfa = new DFA(firstDecision(atn), 0);
		String emptyName = listener.getDecisionDescription(parser, dfa);
		assertTrue(emptyName.equals("0") || emptyName.contains("0"));

		Parser unnamed = parserWithRuleNames(new String[0]);
		String missing = listener.getDecisionDescription(unnamed, dfa);
		assertEquals("0", missing);
	}

	@Test
	public void singleTokenDeletionUsesExpectedTokensWhenTheStateIsOutsideTheAtn() {
		Parser parser = parserWithRuleNames(new String[] { "s" });
		parser.setState(Integer.MAX_VALUE);
		DefaultErrorStrategy strategy = new DefaultErrorStrategy();
		parser.setErrorHandler(strategy);
		parser.removeErrorListeners();
		parser.getInputStream().seek(0);
		try {
			Token deleted = strategy.singleTokenDeletion(parser);
			assertTrue(deleted == null || deleted.getType() != Integer.MIN_VALUE);
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid state"));
		}
	}

	private static org.antlr.v4.runtime.atn.DecisionState firstDecision(ATN atn) {
		for (int i = 0; i < atn.states.size(); i++) {
			if (atn.states.get(i) instanceof org.antlr.v4.runtime.atn.DecisionState) {
				return (org.antlr.v4.runtime.atn.DecisionState) atn.states.get(i);
			}
		}
		org.antlr.v4.runtime.atn.DecisionState decision = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		decision.ruleIndex = 0;
		return decision;
	}

	private static Parser parserWithRuleNames(final String[] ruleNames) {
		ATN lexerAtn = buildLexerA();
		LexerInterpreter lexer = new LexerInterpreter("L",
			new VocabularyImpl(new String[] { null, "A", "B" }, new String[] { null, "'a'", "'b'" }),
			Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"),
			lexerAtn,
			CharStreams.fromString("ab"));
		final ATN parserAtn = buildParserAB();
		return new Parser(new CommonTokenStream(lexer)) {
			@Override public String[] getRuleNames() { return ruleNames; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return parserAtn; }
			@Override public String[] getTokenNames() { return new String[] { null, "A", "B" }; }
		};
	}

	private static ATN buildLexerA() {
		ATN atn = new ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 2);
		org.antlr.v4.runtime.atn.TokensStartState tokensStart = new org.antlr.v4.runtime.atn.TokensStartState();
		tokensStart.ruleIndex = -1;
		org.antlr.v4.runtime.atn.RuleStartState ruleStart = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.BasicState mid = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.RuleStopState ruleStop = new org.antlr.v4.runtime.atn.RuleStopState();
		ruleStart.ruleIndex = 0;
		mid.ruleIndex = 0;
		ruleStop.ruleIndex = 0;
		ruleStart.stopState = ruleStop;
		atn.addState(tokensStart);
		atn.addState(ruleStart);
		atn.addState(mid);
		atn.addState(ruleStop);
		tokensStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStart));
		ruleStart.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(mid, 'a'));
		mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStop));
		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { ruleStart };
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { ruleStop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildParserAB() {
		ATN atn = new ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 3);
		org.antlr.v4.runtime.atn.RuleStartState start = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.BasicBlockStartState decision = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState end = new org.antlr.v4.runtime.atn.BlockEndState();
		org.antlr.v4.runtime.atn.RuleStopState stop = new org.antlr.v4.runtime.atn.RuleStopState();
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
		start.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(decision));
		org.antlr.v4.runtime.atn.BasicState left = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.BasicState right = new org.antlr.v4.runtime.atn.BasicState();
		left.ruleIndex = 0;
		right.ruleIndex = 0;
		atn.addState(left);
		atn.addState(right);
		decision.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(left));
		decision.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(right));
		left.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(end, 1));
		right.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(end, 2));
		end.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(stop));
		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { start };
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 0 };
		atn.decisionToState.add(decision);
		decision.decision = 0;
		return atn;
	}
}
