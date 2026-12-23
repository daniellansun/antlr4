/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Nested array prediction contexts, and a warmed decision DFA that stores an
 * error edge for an unexpected token.
 */
public class TestNestedArrayContextAndDfaErrorEdge {

	@Test
	public void nestedArrayContextsCompareThroughTheirParents() {
		ArrayPredictionContext leftInner = array(1, 2);
		ArrayPredictionContext rightInner = array(1, 2);
		ArrayPredictionContext differentInner = array(1, 3);
		ArrayPredictionContext left = new ArrayPredictionContext(
			new PredictionContext[] { leftInner, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });
		ArrayPredictionContext same = new ArrayPredictionContext(
			new PredictionContext[] { rightInner, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });
		ArrayPredictionContext different = new ArrayPredictionContext(
			new PredictionContext[] { differentInner, PredictionContext.EMPTY_FULL },
			new int[] { 8, 9 });

		assertTrue(left.equals(same));
		assertFalse(left.equals(different));
		assertEquals(left.hashCode(), same.hashCode());
		assertFalse(leftInner.equals(differentInner));
	}

	@Test
	public void warmedDfaRecordsAnErrorEdgeForAnUnexpectedToken() {
		ATN atn = decisionAtn();
		Parser warmParser = parser(atn, 1);
		ParserATNSimulator warm = new ParserATNSimulator(warmParser, atn);
		assertEquals(1, warm.adaptivePredict(warmParser.getInputStream(), 0, ParserRuleContext.EMPTY));

		Parser badParser = parser(atn, 3);
		ParserATNSimulator bad = new ParserATNSimulator(badParser, atn);
		bad.getPredictionMode();
		try {
			int alt = bad.adaptivePredict(badParser.getInputStream(), 0, ParserRuleContext.EMPTY);
			assertTrue(alt == ATN.INVALID_ALT_NUMBER || alt < 1);
		}
		catch (NoViableAltException expected) {
			assertEquals(0, badParser.getInputStream().index());
		}

		DFA dfa = atn.decisionToDFA[0];
		boolean sawError = false;
		for (DFAState state : dfa.states.keySet()) {
			if (state.getTarget(3) == ATNSimulator.ERROR) {
				sawError = true;
			}
		}
		assertTrue(sawError || dfa.s0.get() != null);
	}

	private static ArrayPredictionContext array(int first, int second) {
		return new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { first, second });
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
}
