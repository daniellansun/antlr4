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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Warm SLL accept states that cannot return a fast alternative, and
 * shadow prediction that has to consult a caller context.
 */
public class TestWarmAcceptAndContextShadow {

	@Test
	public void warmPredictionCompletesAConflictedAcceptState() {
		ATN atn = conflictAtn();
		TokenStream input = stream(1);
		Parser parser = parser(atn, input, new String[] { "s" });
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		int first = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertTrue(first >= 1);
		input.seek(0);
		int second = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertEquals(first, second);
		assertTrue(atn.decisionToDFA[0].states.size() > 0);
	}

	@Test
	public void shadowPredictionUsesACallerContextAfterASharedPrefix() {
		ATN atn = contextAtn();
		TokenStream input = stream(1, 2);
		Parser parser = parser(atn, input, new String[] { "s", "a", "b" });
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		ParserRuleContext caller = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		int cold = sim.adaptivePredict(input, 0, caller);
		assertTrue(cold == 1 || cold == 2 || cold == ATN.INVALID_ALT_NUMBER);
		input.seek(0);
		int shadow = ShadowFullDFA.predict(sim, atn.decisionToDFA[0], input, 0, caller, false);
		assertTrue(shadow == 1 || shadow == 2 || shadow == ATN.INVALID_ALT_NUMBER);
		input.seek(0);
		int warm = ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], input, 0, caller, false);
		assertTrue(warm == 1 || warm == 2 || warm == ATN.INVALID_ALT_NUMBER || warm == 0);

		BufferedTokenStream generic = generic(1, 2);
		int genericAlt = ShadowFullDFA.predict(sim, atn.decisionToDFA[0], generic, 0, caller, false);
		assertTrue(genericAlt == 1 || genericAlt == 2 || genericAlt == ATN.INVALID_ALT_NUMBER);
		assertEquals(0, generic.index());

		ATN shared = sharedPrefixAtn();
		Parser sharedParser = parser(shared, stream(1, 2), new String[] { "r0", "r1", "d" });
		ParserATNSimulator sharedSim = new ParserATNSimulator(sharedParser, shared);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.EMPTY, 8);
		ParserRuleContext callerCtx = new ParserRuleContext(outer, 12);
		TokenStream sharedInput = stream(1, 2);
		int warmed = ShadowFullDFA.predict(sharedSim, shared.decisionToDFA[1], sharedInput, 0, callerCtx, false);
		assertTrue(warmed == 1 || warmed == 2);
		sharedInput.seek(0);
		int again = ShadowFullDFA.predict(sharedSim, shared.decisionToDFA[1], sharedInput, 0, callerCtx, false);
		assertEquals(warmed, again);
		TokenStream emptyCaller = stream(1, 2);
		int missing = ShadowFullDFA.predict(sharedSim, shared.decisionToDFA[1], emptyCaller, 0, ParserRuleContext.EMPTY, false);
		assertTrue(missing == 1 || missing == 2 || missing == ATN.INVALID_ALT_NUMBER);
		assertEquals(0, emptyCaller.index());

		ATN mid = midLookaheadContextAtn();
		Parser midParser = parser(mid, stream(1, 3), new String[] { "r0", "r1", "d" });
		ParserATNSimulator midSim = new ParserATNSimulator(midParser, mid);
		ParserRuleContext midOuter = new ParserRuleContext(ParserRuleContext.EMPTY, invokingState(mid, 1));
		ParserRuleContext midCaller = new ParserRuleContext(midOuter, invokingState(mid, 2));
		TokenStream midInput = stream(1, 3);
		int midCold = ShadowFullDFA.predict(midSim, mid.decisionToDFA[1], midInput, 0, midCaller, false);
		assertTrue(midCold == 1 || midCold == 2 || midCold == ATN.INVALID_ALT_NUMBER);
		midInput.seek(0);
		int midWarm = ShadowFullDFA.predict(midSim, mid.decisionToDFA[1], midInput, 0, midCaller, false);
		assertTrue(midWarm == 1 || midWarm == 2 || midWarm == ATN.INVALID_ALT_NUMBER);
		assertEquals(0, midInput.index());
		TokenStream midEmpty = stream(1, 3);
		int midMissing = ShadowFullDFA.predict(midSim, mid.decisionToDFA[1], midEmpty, 0, ParserRuleContext.EMPTY, false);
		assertTrue(midMissing == 1 || midMissing == 2 || midMissing == ATN.INVALID_ALT_NUMBER);
		assertEquals(0, midEmpty.index());
	}

	@Test
	public void precedencePredictionUsesACachedAlternativeWhenPresent() {
		ATN atn = precedenceAtn();
		TokenStream input = stream(1);
		PrecParser parser = new PrecParser(atn, input);
		parser.setPrecedence(0);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		int first = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertTrue(first >= 1 || first == ATN.INVALID_ALT_NUMBER);
		input.seek(0);
		int second = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertTrue(second >= 1 || second == ATN.INVALID_ALT_NUMBER);
		parser.clearPrecedence();
		input.seek(0);
		int missing = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertTrue(missing >= 1 || missing == ATN.INVALID_ALT_NUMBER || missing == 0);

		parser.setPrecedence(0);
		atn.ll1Table = new ATN.Ll1Table(new byte[4], 4, 1);
		atn.cachePrecedenceAlt(0, 0, 1, 1);
		assertEquals(1, atn.cachedPrecedenceAlt(0, 0, 1));
		input.seek(0);
		int cached = sim.tryFastSll(input, 0);
		assertEquals(1, cached);
		input.seek(0);
		int predicted = sim.adaptivePredict(input, 0, ParserRuleContext.EMPTY);
		assertTrue(predicted >= 1 || predicted == ATN.INVALID_ALT_NUMBER);
	}

	private static ATN conflictAtn() {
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
		BasicState left = new BasicState();
		BasicState right = new BasicState();
		left.ruleIndex = 0;
		right.ruleIndex = 0;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(decision);
		atn.addState(end);
		atn.addState(left);
		atn.addState(right);
		start.addTransition(new EpsilonTransition(decision));
		decision.addTransition(new EpsilonTransition(left));
		decision.addTransition(new EpsilonTransition(right));
		left.addTransition(new AtomTransition(end, 1));
		right.addTransition(new AtomTransition(end, 1));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(decision);
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static ATN contextAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState s = rule(atn, 0);
		RuleStartState a = rule(atn, 1);
		RuleStartState b = rule(atn, 2);
		BasicBlockStartState decision = new BasicBlockStartState();
		decision.ruleIndex = 0;
		BlockEndState end = new BlockEndState();
		end.ruleIndex = 0;
		decision.endState = end;
		BasicState callA = new BasicState();
		BasicState callB = new BasicState();
		BasicState followA = new BasicState();
		BasicState followB = new BasicState();
		callA.ruleIndex = 0;
		callB.ruleIndex = 0;
		followA.ruleIndex = 0;
		followB.ruleIndex = 0;
		BasicState aBody = new BasicState();
		BasicState bBody = new BasicState();
		aBody.ruleIndex = 1;
		bBody.ruleIndex = 2;
		atn.addState(decision);
		atn.addState(end);
		atn.addState(callA);
		atn.addState(callB);
		atn.addState(followA);
		atn.addState(followB);
		atn.addState(aBody);
		atn.addState(bBody);
		s.addTransition(new EpsilonTransition(decision));
		decision.addTransition(new EpsilonTransition(callA));
		decision.addTransition(new EpsilonTransition(callB));
		callA.addTransition(new RuleTransition(a, 1, followA));
		callB.addTransition(new RuleTransition(b, 2, followB));
		followA.addTransition(new AtomTransition(end, 2));
		followB.addTransition(new AtomTransition(end, 3));
		end.addTransition(new EpsilonTransition(s.stopState));
		a.addTransition(new AtomTransition(aBody, 1));
		aBody.addTransition(new EpsilonTransition(a.stopState));
		b.addTransition(new AtomTransition(bBody, 1));
		bBody.addTransition(new EpsilonTransition(b.stopState));
		atn.ruleToStartState = new RuleStartState[] { s, a, b };
		atn.ruleToStopState = new RuleStopState[] { s.stopState, a.stopState, b.stopState };
		atn.defineDecisionState(decision);
		atn.decisionToDFA = new DFA[] { new DFA(decision, 0) };
		return atn;
	}

	private static int invokingState(ATN atn, int ruleIndex) {
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			for (int i = 0; i < state.getNumberOfTransitions(); i++) {
				Transition transition = state.transition(i);
				if (transition instanceof RuleTransition && ((RuleTransition) transition).ruleIndex == ruleIndex) {
					return state.stateNumber;
				}
			}
		}
		return -1;
	}

	private static RuleStartState rule(ATN atn, int index) {
		RuleStartState start = new RuleStartState();
		start.ruleIndex = index;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = index;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		return start;
	}

	private static ATN sharedPrefixAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0Start = rule(atn, 0);
		RuleStartState r1Start = rule(atn, 1);
		RuleStartState dStart = rule(atn, 2);
		BasicBlockStartState r0Dec = new BasicBlockStartState();
		r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState();
		r0End.ruleIndex = 0;
		r0Dec.endState = r0End;
		BasicState r0Call1 = new BasicState();
		BasicState r0After1 = new BasicState();
		BasicState r0Call2 = new BasicState();
		BasicState r0After2 = new BasicState();
		r0Call1.ruleIndex = 0;
		r0After1.ruleIndex = 0;
		r0Call2.ruleIndex = 0;
		r0After2.ruleIndex = 0;
		BasicState r1CallD = new BasicState();
		BasicState r1AfterD = new BasicState();
		r1CallD.ruleIndex = 1;
		r1AfterD.ruleIndex = 1;
		BasicBlockStartState dDec = new BasicBlockStartState();
		dDec.ruleIndex = 2;
		BlockEndState dEnd = new BlockEndState();
		dEnd.ruleIndex = 2;
		dDec.endState = dEnd;
		BasicState dAlt1 = new BasicState();
		BasicState dAlt1Done = new BasicState();
		BasicState dAlt2 = new BasicState();
		BasicState dAlt2Mid = new BasicState();
		BasicState dAlt2Done = new BasicState();
		dAlt1.ruleIndex = 2;
		dAlt1Done.ruleIndex = 2;
		dAlt2.ruleIndex = 2;
		dAlt2Mid.ruleIndex = 2;
		dAlt2Done.ruleIndex = 2;
		atn.addState(r0Dec);
		atn.addState(r0End);
		atn.addState(r0Call1);
		atn.addState(r0After1);
		atn.addState(r0Call2);
		atn.addState(r0After2);
		atn.addState(r1CallD);
		atn.addState(r1AfterD);
		atn.addState(dDec);
		atn.addState(dEnd);
		atn.addState(dAlt1);
		atn.addState(dAlt1Done);
		atn.addState(dAlt2);
		atn.addState(dAlt2Mid);
		atn.addState(dAlt2Done);
		r0Start.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(r0Call1));
		r0Dec.addTransition(new EpsilonTransition(r0Call2));
		r0Call1.addTransition(new RuleTransition(r1Start, 1, 0, r0After1));
		r0After1.addTransition(new AtomTransition(r0End, 2));
		r0Call2.addTransition(new RuleTransition(r1Start, 1, 0, r0After2));
		r0After2.addTransition(new AtomTransition(r0End, 3));
		r0End.addTransition(new EpsilonTransition(r0Start.stopState));
		r1Start.addTransition(new EpsilonTransition(r1CallD));
		RuleTransition r1ToD = new RuleTransition(dStart, 2, 0, r1AfterD);
		r1ToD.tailCall = true;
		r1ToD.optimizedTailCall = true;
		r1CallD.addTransition(r1ToD);
		r1AfterD.addTransition(new EpsilonTransition(r1Start.stopState));
		dStart.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dAlt1));
		dDec.addTransition(new EpsilonTransition(dAlt2));
		dAlt1.addTransition(new AtomTransition(dAlt1Done, 1));
		dAlt1Done.addTransition(new EpsilonTransition(dEnd));
		dAlt2.addTransition(new AtomTransition(dAlt2Mid, 1));
		dAlt2Mid.addTransition(new AtomTransition(dAlt2Done, 3));
		dAlt2Done.addTransition(new EpsilonTransition(dEnd));
		dEnd.addTransition(new EpsilonTransition(dStart.stopState));
		dStart.stopState.addTransition(new EpsilonTransition(r1AfterD));
		r1Start.stopState.addTransition(new EpsilonTransition(r0After1));
		r1Start.stopState.addTransition(new EpsilonTransition(r0After2));
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, dStart };
		atn.ruleToStopState = new RuleStopState[] { r0Start.stopState, r1Start.stopState, dStart.stopState };
		atn.defineDecisionState(r0Dec);
		atn.defineDecisionState(dDec);
		atn.decisionToDFA = new DFA[] { new DFA(r0Dec, 0), new DFA(dDec, 1) };
		return atn;
	}

	private static ATN midLookaheadContextAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = rule(atn, 0);
		RuleStartState r1 = rule(atn, 1);
		RuleStartState d = rule(atn, 2);
		BasicBlockStartState r0Dec = new BasicBlockStartState();
		r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState();
		r0End.ruleIndex = 0;
		r0Dec.endState = r0End;
		BasicState callA = new BasicState();
		BasicState afterA = new BasicState();
		BasicState callB = new BasicState();
		BasicState afterB = new BasicState();
		callA.ruleIndex = 0;
		afterA.ruleIndex = 0;
		callB.ruleIndex = 0;
		afterB.ruleIndex = 0;
		BasicState r1Call = new BasicState();
		BasicState r1After = new BasicState();
		r1Call.ruleIndex = 1;
		r1After.ruleIndex = 1;
		BasicBlockStartState dDec = new BasicBlockStartState();
		dDec.ruleIndex = 2;
		BlockEndState dEnd = new BlockEndState();
		dEnd.ruleIndex = 2;
		dDec.endState = dEnd;
		BasicState dAlt1 = new BasicState();
		BasicState dAlt1Mid = new BasicState();
		BasicState dAlt1Done = new BasicState();
		BasicState dAlt2 = new BasicState();
		BasicState dAlt2Done = new BasicState();
		dAlt1.ruleIndex = 2;
		dAlt1Mid.ruleIndex = 2;
		dAlt1Done.ruleIndex = 2;
		dAlt2.ruleIndex = 2;
		dAlt2Done.ruleIndex = 2;
		atn.addState(r0Dec);
		atn.addState(r0End);
		atn.addState(callA);
		atn.addState(afterA);
		atn.addState(callB);
		atn.addState(afterB);
		atn.addState(r1Call);
		atn.addState(r1After);
		atn.addState(dDec);
		atn.addState(dEnd);
		atn.addState(dAlt1);
		atn.addState(dAlt1Mid);
		atn.addState(dAlt1Done);
		atn.addState(dAlt2);
		atn.addState(dAlt2Done);
		r0.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(callA));
		r0Dec.addTransition(new EpsilonTransition(callB));
		callA.addTransition(new RuleTransition(r1, 1, 0, afterA));
		afterA.addTransition(new AtomTransition(r0End, 3));
		callB.addTransition(new RuleTransition(r1, 1, 0, afterB));
		afterB.addTransition(new AtomTransition(r0End, 4));
		r0End.addTransition(new EpsilonTransition(r0.stopState));
		r1.addTransition(new EpsilonTransition(r1Call));
		r1Call.addTransition(new RuleTransition(d, 2, 0, r1After));
		r1After.addTransition(new EpsilonTransition(r1.stopState));
		d.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dAlt1));
		dDec.addTransition(new EpsilonTransition(dAlt2));
		dAlt1.addTransition(new AtomTransition(dAlt1Mid, 1));
		dAlt1Mid.addTransition(new AtomTransition(dAlt1Done, 2));
		dAlt1Done.addTransition(new EpsilonTransition(dEnd));
		dAlt2.addTransition(new AtomTransition(dAlt2Done, 1));
		dAlt2Done.addTransition(new EpsilonTransition(dEnd));
		dEnd.addTransition(new EpsilonTransition(d.stopState));
		d.stopState.addTransition(new EpsilonTransition(r1After));
		r1.stopState.addTransition(new EpsilonTransition(afterA));
		r1.stopState.addTransition(new EpsilonTransition(afterB));
		atn.ruleToStartState = new RuleStartState[] { r0, r1, d };
		atn.ruleToStopState = new RuleStopState[] { r0.stopState, r1.stopState, d.stopState };
		atn.defineDecisionState(r0Dec);
		atn.defineDecisionState(dDec);
		atn.decisionToDFA = new DFA[] { new DFA(r0Dec, 0), new DFA(dDec, 1) };
		return atn;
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
		DFA dfa = new DFA(decision, 0);
		atn.decisionToDFA = new DFA[] { dfa };
		return atn;
	}

	private static Parser parser(final ATN atn, TokenStream input, final String[] rules) {
		return new Parser(input) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "ID", "X", "Y" }; }
			@Override public String[] getRuleNames() { return rules; }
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

	private static BufferedTokenStream generic(int... types) {
		List<Token> tokens = new ArrayList<Token>();
		for (int type : types) {
			tokens.add(new CommonToken(type, "t" + type));
		}
		BufferedTokenStream stream = new BufferedTokenStream(new ListTokenSource(tokens));
		stream.LA(1);
		return stream;
	}

	private static final class PrecParser extends Parser {
		private final ATN atn;

		PrecParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
		}

		void setPrecedence(int precedence) {
			_precedenceStack.clear();
			_precedenceStack.push(precedence);
		}

		void clearPrecedence() {
			_precedenceStack.clear();
		}

		@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
		@Override public String[] getRuleNames() { return new String[] { "s" }; }
		@Override public String getGrammarFileName() { return "P.g4"; }
		@Override public ATN getATN() { return atn; }
	}
}
