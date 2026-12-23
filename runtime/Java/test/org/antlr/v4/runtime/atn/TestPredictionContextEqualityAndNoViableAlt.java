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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Array prediction-context equality, and prediction that reaches a stored
 * error edge after the decision DFA has already accepted another token.
 */
public class TestPredictionContextEqualityAndNoViableAlt {

	@Test
	public void arrayContextsCompareParentsAndReturnStates() {
		PredictionContext leftParent = PredictionContext.EMPTY_LOCAL;
		PredictionContext rightParent = PredictionContext.EMPTY_FULL;
		ArrayPredictionContext left = new ArrayPredictionContext(
			new PredictionContext[] { leftParent, rightParent },
			new int[] { 1, 2 });
		ArrayPredictionContext same = new ArrayPredictionContext(
			new PredictionContext[] { leftParent, rightParent },
			new int[] { 1, 2 });
		ArrayPredictionContext differentReturn = new ArrayPredictionContext(
			new PredictionContext[] { leftParent, rightParent },
			new int[] { 1, 3 });
		ArrayPredictionContext differentParent = new ArrayPredictionContext(
			new PredictionContext[] { rightParent, leftParent },
			new int[] { 1, 2 });

		assertTrue(left.equals(same));
		assertFalse(left.equals(differentReturn));
		assertFalse(left.equals(differentParent));
		assertFalse(left.equals("context"));
		assertEquals(left.hashCode(), same.hashCode());

		ArrayPredictionContext nestedLeft = new ArrayPredictionContext(
			new PredictionContext[] { left, rightParent },
			new int[] { 4, 5 });
		ArrayPredictionContext nestedSame = new ArrayPredictionContext(
			new PredictionContext[] { same, rightParent },
			new int[] { 4, 5 });
		ArrayPredictionContext nestedDifferent = new ArrayPredictionContext(
			new PredictionContext[] { differentReturn, rightParent },
			new int[] { 4, 5 });
		assertTrue(nestedLeft.equals(nestedSame));
		assertFalse(nestedLeft.equals(nestedDifferent));
	}

	@Test
	public void warmedDecisionRejectsALaterUnexpectedToken() {
		ATN atn = decisionAtn();
		Parser warmParser = parser(atn, stream(1));
		ParserATNSimulator warmSim = new ParserATNSimulator(warmParser, atn);
		assertEquals(1, warmSim.adaptivePredict(warmParser.getInputStream(), 0, ParserRuleContext.EMPTY));

		Parser badParser = parser(atn, stream(3));
		ParserATNSimulator badSim = new ParserATNSimulator(badParser, atn);
		try {
			int alt = badSim.adaptivePredict(badParser.getInputStream(), 0, ParserRuleContext.EMPTY);
			assertTrue(alt == ATN.INVALID_ALT_NUMBER || alt < 1);
		}
		catch (NoViableAltException expected) {
			assertEquals(0, badParser.getInputStream().index());
		}
		assertTrue(atn.decisionToDFA[0].decision == 0);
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

	private static Parser parser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "S.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static TokenStream stream(int type) {
		List<Token> tokens = new ArrayList<Token>();
		tokens.add(new CommonToken(type, "t" + type));
		tokens.add(new CommonToken(Token.EOF));
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		stream.fill();
		return stream;
	}
}
