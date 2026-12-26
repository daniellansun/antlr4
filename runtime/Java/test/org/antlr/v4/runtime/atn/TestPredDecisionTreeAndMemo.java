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
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for {@link PredDecisionTree} compilation, closed allow-list
 * semantic-predicate deduplication ({@link PredicateAllowListMatcher} and
 * stacked {@code PurePredicateMemo} frames), and grammar-adaptive lock-free
 * {@link ConcurrentContextInterner}.
 */
public class TestPredDecisionTreeAndMemo {

	private static Parser newCountingPredParser(final ATN atn, final boolean[] predValues, final int[] callCounts) {
		return newCountingPredParser(atn, predValues, null, callCounts);
	}

	private static Parser newCountingPredParser(final ATN atn,
												final boolean[] predValues,
												final String[] predTexts,
												final int[] callCounts)
	{
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		return new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "PredTest.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				callCounts[predIndex]++;
				return predValues[predIndex];
			}
			@Override
			public String getSempredText(int ruleIndex, int predIndex) {
				return (predTexts != null && predIndex >= 0 && predIndex < predTexts.length)
					? predTexts[predIndex]
					: null;
			}
		};
	}

	private static ATN buildSllToLlFailoverPredAtn() {
		// r0 : r1 A | r1 B ;
		// r1 : {p0}? A | A ;   (both alts start with A -> SLL predicated conflict -> LL failover)
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0; r0Dec.endState = r0End;
		BasicState r0Call1 = new BasicState(); r0Call1.ruleIndex = 0;
		BasicState r0Follow1 = new BasicState(); r0Follow1.ruleIndex = 0;
		BasicState r0Call2 = new BasicState(); r0Call2.ruleIndex = 0;
		BasicState r0Follow2 = new BasicState(); r0Follow2.ruleIndex = 0;

		BasicBlockStartState r1Dec = new BasicBlockStartState(); r1Dec.ruleIndex = 1;
		BlockEndState r1End = new BlockEndState(); r1End.ruleIndex = 1; r1Dec.endState = r1End;
		BasicState r1Alt1 = new BasicState(); r1Alt1.ruleIndex = 1;
		BasicState r1Alt1AfterPred = new BasicState(); r1Alt1AfterPred.ruleIndex = 1;
		BasicState r1Alt2 = new BasicState(); r1Alt2.ruleIndex = 1;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			r0Dec, r0End, r0Call1, r0Follow1, r0Call2, r0Follow2,
			r1Dec, r1End, r1Alt1, r1Alt1AfterPred, r1Alt2
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(r0Dec);
		atn.defineDecisionState(r1Dec);

		r0Start.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(r0Call1));
		r0Dec.addTransition(new EpsilonTransition(r0Call2));
		r0Call1.addTransition(new RuleTransition(r1Start, 1, 0, r0Follow1));
		r0Follow1.addTransition(new AtomTransition(r0End, 1));
		r0Call2.addTransition(new RuleTransition(r1Start, 1, 0, r0Follow2));
		r0Follow2.addTransition(new AtomTransition(r0End, 2));
		r0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(r1Dec));
		r1Dec.addTransition(new EpsilonTransition(r1Alt1));
		r1Dec.addTransition(new EpsilonTransition(r1Alt2));
		r1Alt1.addTransition(new PredicateTransition(r1Alt1AfterPred, 1, 0, false));
		r1Alt1AfterPred.addTransition(new AtomTransition(r1End, 1));
		r1Alt2.addTransition(new AtomTransition(r1End, 1));
		r1End.addTransition(new EpsilonTransition(r1Stop));
		r1Stop.addTransition(new EpsilonTransition(r0Follow1));
		r1Stop.addTransition(new EpsilonTransition(r0Follow2));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();
		return atn;
	}

	@Test
	public void testPredicateAllowListMatcherClosedGrammar() {
		// Accepted closed allow-list forms
		assertTrue(PredicateAllowListMatcher.isAllowListed("true"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("false"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("!true"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("true || false"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("!(true && false)"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 7"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) != 7"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(2) == Token.EOF"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("Token.EOF != _input.LA(-1)"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("0 == _input.LA(+1)"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("/* check */ (_input.LA(1) == 7 || true) // ok\n"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("// line comment\ntrue"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(+ 1) == - 1"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{_input.LA(1) == 7}?"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{true || false}"));

		// Direct recognizer overload guards: null recognizer and context-dependent predicate
		assertTrue(!PredicateAllowListMatcher.isAllowListed(null, new SemanticContext.Predicate(0, 0, false)));
		ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		Parser allowParser = newCountingPredParser(dummyAtn, new boolean[] { true }, new String[] { "true" }, new int[1]);
		assertTrue(PredicateAllowListMatcher.isAllowListed(allowParser, new SemanticContext.Predicate(0, 0, false)));
		assertTrue(!PredicateAllowListMatcher.isAllowListed(allowParser, new SemanticContext.Predicate(0, 0, true)));

		// Rejected forms (mutable state, LT, getType, symbolic constants, inconclusive escapes/comments, malformed syntax)
		String[] rejected = new String[] {
			null, "", "   ", "{", "{true",
			"n++ > 0",
			"_input.LT(1).getType() == ID",
			"_input.LA(1) == ID",
			"_input.LA(1) > 7",
			"_input.LA(1) = 7",
			"_input.LA(1) == ",
			"_input.LA()",
			"_input.LA(-)",
			"_input.LA(1) == 1.",
			"(_input.LA(1) == 1",
			"true / false",
			"true || bad",
			"true && bad",
			"!",
			"!=",
			"_input.LA(1) == 0x7",
			"_input.LA(1) == 07",
			"_input.LA(1) == 7L",
			"_input.LA(1) == 7.0",
			"_input.LA(99999999999999) == 1",
			"true & false",
			"true | false",
			"this._input.LA(1) == 7",
			"\"true\"",
			"'a'",
			"true /* unterminated",
			"\\u0074rue",
			"/* \\u002a/ */ true",
			"// \\u000a\ntrue",
			"trueValue",
			"true false",
			"7 == 7",
			"_input.LA(1) == _input.LA(2)"
		};
		for (String bad : rejected) {
			assertTrue("Expected allow-list to reject: " + bad, !PredicateAllowListMatcher.isAllowListed(bad));
		}
		// Excessive nesting depth (> 64) rejected cleanly without StackOverflowError
		StringBuilder deep = new StringBuilder();
		for (int i = 0; i < 80; i++) deep.append('(');
		deep.append("true");
		for (int i = 0; i < 80; i++) deep.append(')');
		assertTrue(!PredicateAllowListMatcher.isAllowListed(deep.toString()));
	}

	@Test
	public void testPredDecisionTreeCompileEvalShortCircuitAndAmbiguity() {
		ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate p3 = new SemanticContext.Predicate(0, 3, false);
		SemanticContext.Predicate p4 = new SemanticContext.Predicate(0, 4, false);
		SemanticContext.Predicate p5 = new SemanticContext.Predicate(0, 5, false);
		SemanticContext.Predicate p6 = new SemanticContext.Predicate(0, 6, false);
		SemanticContext.Predicate ctxDep = new SemanticContext.Predicate(0, 0, true);

		// Rejection cases: <2 preds, 0 atoms, context-dependent, >6 atoms
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1)
		}));
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.NONE, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		}));
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(ctxDep, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		}));
		// Mixed PrecedencePredicate + Predicate now compiles cleanly (F12-CSE)
		assertNotNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.PrecedencePredicate.of(2), 1),
			new DFAState.PredPrediction(p0, 2)
		}));
		// 7 distinct atomic predicates (> MAX_ATOMS = 6) are rejected
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(
				SemanticContext.and(
					SemanticContext.and(SemanticContext.and(p0, p1), SemanticContext.and(p2, p3)),
					SemanticContext.and(p4, p5)),
				1),
			new DFAState.PredPrediction(p6, 2)
		}));

		// Shared atom across AND / OR / NONE:
		// alt 1: p0 && p1; alt 2: p0 || p2; alt 3: NONE
		DFAState.PredPrediction[] preds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(p0, p1), 1),
			new DFAState.PredPrediction(SemanticContext.or(p0, p2), 2),
			new DFAState.PredPrediction(SemanticContext.NONE, 3)
		};
		PredDecisionTree tree = PredDecisionTree.compile(preds);
		assertNotNull(tree);

		// Case 1: p0=true, p1=true -> alt 1 is first match; needUnique returns -1 (ambiguous with alt 2 & 3)
		// Crucially, p2 is NOT evaluated on !needUnique because alt 1 already holds unanimously!
		int[] counts = new int[5];
		Parser parser = newCountingPredParser(dummyAtn, new boolean[] { true, true, false, false, false }, counts);
		assertEquals(1, tree.eval(parser, null, false));
		assertEquals(1, counts[0]);
		assertEquals(1, counts[1]);
		assertEquals("Unanimous firstAlt must short-circuit trailing atom p2", 0, counts[2]);
		assertEquals(-1, tree.eval(parser, null, true));

		// BiPredicate overload covers both needUnique=false (true & false branches) and needUnique=true
		assertEquals(1, tree.eval(parser, false, new java.util.function.BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
			@Override public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate pred) {
				return pred.eval(r, null);
			}
		}));
		assertEquals(-1, tree.eval(parser, true, new java.util.function.BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
			@Override public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate pred) {
				return pred.eval(r, null);
			}
		}));

		// Case 2: p0=false, p1=false, p2=false -> only alt 3 (NONE) holds -> unique alt 3
		int[] counts2 = new int[5];
		Parser parser2 = newCountingPredParser(dummyAtn, new boolean[] { false, false, false, false, false }, counts2);
		assertEquals(3, tree.eval(parser2, null, false));
		assertEquals(3, tree.eval(parser2, null, true));
		assertEquals(3, tree.eval(parser2, false, new java.util.function.BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
			@Override public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate pred) {
				return pred.eval(r, null);
			}
		}));

		// Case 3: all predicates false with no NONE fallback -> returns INVALID_ALT_NUMBER (0)
		PredDecisionTree strictTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(p1, 2)
		});
		assertNotNull(strictTree);
		assertEquals(ATN.INVALID_ALT_NUMBER, strictTree.eval(parser2, null, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, strictTree.eval(parser2, null, true));
		Parser pOnly1 = newCountingPredParser(dummyAtn, new boolean[] { true, false, false, false, false }, new int[5]);
		assertEquals(1, strictTree.eval(pOnly1, null, true));
	}

	@Test
	public void testPurePredicateMemoEvaluatesOnlyAllowListedPredicatesOnceAcrossSllToLlFailover() {
		ATN atn = buildSllToLlFailoverPredAtn();
		int r1Dec = 1;
		int r0Call1State = atn.states.get(6).stateNumber;
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r0Call1State);

		// 1. Allow-listed predicates {_input.LA(1) == 7}? and {true || false}? are evaluated ONCE across SLL->LL
		for (String allowedText : new String[] { "{_input.LA(1) == 7}?", "{true || false}?" }) {
			int[] calls = new int[2];
			Parser parser = newCountingPredParser(atn, new boolean[] { true, false }, new String[] { allowedText }, calls);
			ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
			sim.setPredictionMode(PredictionMode.LL);
			parser.setInterpreter(sim);
			assertEquals(1, sim.adaptivePredict(parser.getInputStream(), r1Dec, outer));
			assertEquals("Allow-listed predicate must be evaluated once across SLL->LL: " + allowedText, 1, calls[0]);
		}

		// 2. Non-allow-listed predicates {n++ > 0}?, {_input.LT(1).getType() == ID}?, and null text
		//    are NEVER cached and must be evaluated on EVERY stage that reaches them!
		for (String disallowedText : new String[] { "{n++ > 0}?", "{_input.LT(1).getType() == ID}?", null }) {
			int[] calls = new int[2];
			Parser parser = newCountingPredParser(atn, new boolean[] { true, false },
				disallowedText != null ? new String[] { disallowedText } : null, calls);
			ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
			sim.setPredictionMode(PredictionMode.LL);
			parser.setInterpreter(sim);
			assertEquals(1, sim.adaptivePredict(parser.getInputStream(), r1Dec, outer));
			assertEquals("Disallowed predicate must be evaluated on both SLL and LL stages: " + disallowedText, 2, calls[0]);
		}

		// 3. When allow-listed predicate is false on a fresh decision, alt 2 wins uniquely in SLL (1 eval)
		int[] falseCalls = new int[2];
		Parser parserFalse = newCountingPredParser(atn, new boolean[] { false, false }, new String[] { "{true || false}?" }, falseCalls);
		ParserATNSimulator simFalse = new ParserATNSimulator(parserFalse, atn);
		simFalse.setPredictionMode(PredictionMode.LL);
		parserFalse.setInterpreter(simFalse);
		assertEquals(2, simFalse.adaptivePredict(parserFalse.getInputStream(), r1Dec, outer));
		assertEquals(1, falseCalls[0]);
	}

	@Test
	public void testReentrantAdaptivePredictDoesNotReadWriteOrClearOuterMemo() {
		final ATN atn = buildSllToLlFailoverPredAtn();
		final int r1Dec = 1;
		final int r0Call1State = atn.states.get(6).stateNumber;
		final ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r0Call1State);

		// Subcase A: Nested re-entrant adaptivePredict at the SAME index (0) must NOT observe outer cached boolean
		final int[] callsSameIdx = new int[1];
		final boolean[] triggered = new boolean[1];
		final int[] nestedAlt = new int[1];
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		final Parser[] holder = new Parser[1];
		Parser p = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "ReentrantTest.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public String getSempredText(int ruleIndex, int predIndex) { return "{true || false}?"; }
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				int c = ++callsSameIdx[0];
				if (!triggered[0]) {
					triggered[0] = true;
					// Re-entrant nested adaptivePredict at the EXACT SAME index (0):
					// returns false (so nested predicts alt 2), proving it did not observe outer's true!
					nestedAlt[0] = holder[0].getInterpreter().adaptivePredict(getInputStream(), r1Dec, outer);
					return true;
				}
				return c != 2; // 2nd call is inside nested adaptivePredict -> false -> alt 2
			}
		};
		holder[0] = p;
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		sim.setPredictionMode(PredictionMode.LL);
		p.setInterpreter(sim);

		// Outer call caches true on call 1 (after nested returns alt 2 on call 2), then LL failover hits outer's cached true!
		assertEquals(1, sim.adaptivePredict(p.getInputStream(), r1Dec, outer));
		assertEquals("Nested adaptivePredict at same index must evaluate fresh (not see outer's true)", 2, nestedAlt[0]);
		assertEquals("Outer LL failover must still hit its own cached frame (total 2 calls: outer SLL + nested SLL)", 2, callsSameIdx[0]);

		// Subcase B: Nested re-entrant adaptivePredict at a DIFFERENT index (1) must NOT clear outer's frame
		final int[] callsDiffIdx = new int[1];
		final boolean[] nestedRan = new boolean[1];
		CommonTokenStream stream2 = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(1, "a"), new CommonToken(2, "b"))));
		final Parser[] holder2 = new Parser[1];
		Parser p2 = new Parser(stream2) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "ReentrantDiffIdx.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public String getSempredText(int ruleIndex, int predIndex) { return "{_input.LA(1) == 1}?"; }
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				callsDiffIdx[0]++;
				if (!nestedRan[0]) {
					nestedRan[0] = true;
					int saved = getInputStream().index();
					getInputStream().seek(1);
					try {
						// Nested prediction at different startIndex=1
						holder2[0].getInterpreter().adaptivePredict(getInputStream(), r1Dec, outer);
					}
					finally {
						getInputStream().seek(saved);
					}
				}
				return true;
			}
		};
		holder2[0] = p2;
		ParserATNSimulator sim2 = new ParserATNSimulator(p2, atn);
		sim2.setPredictionMode(PredictionMode.LL);
		p2.setInterpreter(sim2);
		assertEquals(1, sim2.adaptivePredict(p2.getInputStream(), r1Dec, outer));
		// Call 1: outer SLL; Call 2: nested SLL at idx=1 (nested LL hits nested cache); outer LL hits outer cache!
		assertEquals("Nested adaptivePredict at different index must not clear outer memo", 2, callsDiffIdx[0]);

		// Subcase C: Outer frame ALREADY holds p0 -> true before p1 triggers nested adaptivePredict
		// at BOTH the exact same startIndex=0 and a different startIndex=1.
		// r0 : r1 A | r1 B ; r1 : {p0}? A | {p1}? A ;
		// Putting p0 on alt 1 and p1 on alt 2 guarantees PredDecisionTree evaluates p0 strictly before p1
		// (independent of SemanticContext.AND hashCode ordering).
		ATN twoPredAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState tR0Start = new RuleStartState(); tR0Start.ruleIndex = 0;
		RuleStopState tR0Stop = new RuleStopState(); tR0Stop.ruleIndex = 0; tR0Start.stopState = tR0Stop;
		RuleStartState tR1Start = new RuleStartState(); tR1Start.ruleIndex = 1;
		RuleStopState tR1Stop = new RuleStopState(); tR1Stop.ruleIndex = 1; tR1Start.stopState = tR1Stop;
		BasicBlockStartState tR0Dec = new BasicBlockStartState(); tR0Dec.ruleIndex = 0;
		BlockEndState tR0End = new BlockEndState(); tR0End.ruleIndex = 0; tR0Dec.endState = tR0End;
		BasicState tR0Call1 = new BasicState(); tR0Call1.ruleIndex = 0;
		BasicState tR0Follow1 = new BasicState(); tR0Follow1.ruleIndex = 0;
		BasicState tR0Call2 = new BasicState(); tR0Call2.ruleIndex = 0;
		BasicState tR0Follow2 = new BasicState(); tR0Follow2.ruleIndex = 0;
		BasicBlockStartState tR1Dec = new BasicBlockStartState(); tR1Dec.ruleIndex = 1;
		BlockEndState tR1End = new BlockEndState(); tR1End.ruleIndex = 1; tR1Dec.endState = tR1End;
		BasicState tR1Alt1 = new BasicState(); tR1Alt1.ruleIndex = 1;
		BasicState tR1Alt1After = new BasicState(); tR1Alt1After.ruleIndex = 1;
		BasicState tR1Alt2 = new BasicState(); tR1Alt2.ruleIndex = 1;
		BasicState tR1Alt2After = new BasicState(); tR1Alt2After.ruleIndex = 1;
		for (ATNState st : new ATNState[] {
			tR0Start, tR0Stop, tR1Start, tR1Stop,
			tR0Dec, tR0End, tR0Call1, tR0Follow1, tR0Call2, tR0Follow2,
			tR1Dec, tR1End, tR1Alt1, tR1Alt1After, tR1Alt2, tR1Alt2After
		}) {
			twoPredAtn.addState(st);
		}
		twoPredAtn.ruleToStartState = new RuleStartState[] { tR0Start, tR1Start };
		twoPredAtn.ruleToStopState = new RuleStopState[] { tR0Stop, tR1Stop };
		twoPredAtn.defineDecisionState(tR0Dec);
		twoPredAtn.defineDecisionState(tR1Dec);
		tR0Start.addTransition(new EpsilonTransition(tR0Dec));
		tR0Dec.addTransition(new EpsilonTransition(tR0Call1));
		tR0Dec.addTransition(new EpsilonTransition(tR0Call2));
		tR0Call1.addTransition(new RuleTransition(tR1Start, 1, 0, tR0Follow1));
		tR0Follow1.addTransition(new AtomTransition(tR0End, 1));
		tR0Call2.addTransition(new RuleTransition(tR1Start, 1, 0, tR0Follow2));
		tR0Follow2.addTransition(new AtomTransition(tR0End, 2));
		tR0End.addTransition(new EpsilonTransition(tR0Stop));
		tR1Start.addTransition(new EpsilonTransition(tR1Dec));
		tR1Dec.addTransition(new EpsilonTransition(tR1Alt1));
		tR1Dec.addTransition(new EpsilonTransition(tR1Alt2));
		tR1Alt1.addTransition(new PredicateTransition(tR1Alt1After, 1, 0, false));
		tR1Alt1After.addTransition(new AtomTransition(tR1End, 1));
		tR1Alt2.addTransition(new PredicateTransition(tR1Alt2After, 1, 1, false));
		tR1Alt2After.addTransition(new AtomTransition(tR1End, 1));
		tR1End.addTransition(new EpsilonTransition(tR1Stop));
		tR1Stop.addTransition(new EpsilonTransition(tR0Follow1));
		tR1Stop.addTransition(new EpsilonTransition(tR0Follow2));
		for (ATNState st : twoPredAtn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		twoPredAtn.freezeStatesSnapshot();
		twoPredAtn.ensureLl1Dense(twoPredAtn.getNumberOfDecisions());
		twoPredAtn.buildAndPublishStaticSummary();

		final ParserRuleContext tOuter = new ParserRuleContext(ParserRuleContext.emptyContext(), tR0Call1.stateNumber);
		final int[] p0Calls = new int[1];
		final int[] nestedSameResult = new int[1];
		final boolean[] p1Triggered = new boolean[1];
		CommonTokenStream stream3 = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(1, "a"), new CommonToken(2, "b"))));
		final Parser[] holder3 = new Parser[1];
		Parser p3 = new Parser(stream3) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "ReentrantPopulated.g4"; }
			@Override public ATN getATN() { return twoPredAtn; }
			@Override
			public String getSempredText(int ruleIndex, int predIndex) {
				// p0 is allow-listed; p1 is non-allow-listed and triggers nested adaptivePredict
				return predIndex == 0 ? "{_input.LA(1) == 1}?" : "{triggerNested()}?";
			}
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				if (predIndex == 0) {
					int c = ++p0Calls[0];
					// Call 1 (outer SLL): true -> stored in outer frame!
					// Call 2 (nested at same index=0): false -> proves nested did NOT observe outer's true!
					// Call 3 (nested at diff index=1): false -> proves nested did NOT clear outer's frame!
					return c == 1;
				}
				if (!p1Triggered[0]) {
					p1Triggered[0] = true;
					// Outer frame ALREADY holds p0 -> true at index 0!
					nestedSameResult[0] = holder3[0].getInterpreter().adaptivePredict(getInputStream(), tR1Dec.decision, tOuter);
					int saved = getInputStream().index();
					getInputStream().seek(1);
					try {
						holder3[0].getInterpreter().adaptivePredict(getInputStream(), tR1Dec.decision, tOuter);
					}
					finally {
						getInputStream().seek(saved);
					}
				}
				return true;
			}
		};
		holder3[0] = p3;
		ParserATNSimulator sim3 = new ParserATNSimulator(p3, twoPredAtn);
		sim3.setPredictionMode(PredictionMode.LL);
		p3.setInterpreter(sim3);
		assertEquals("Outer LL failover must still see its cached p0=true -> alt 1", 1,
			sim3.adaptivePredict(p3.getInputStream(), tR1Dec.decision, tOuter));
		assertEquals("Nested call at same index must NOT read outer's cached p0=true", 2, nestedSameResult[0]);
		assertEquals("p0 called 3 times (outer SLL + nested same-idx + nested diff-idx); outer LL hit outer frame",
			3, p0Calls[0]);
	}

	@Test
	public void testNonAllowListedPredicatesKeepPredDecisionTreeAndMultiThreadIsolation() throws Exception {
		// Two threads sharing one DFAState with compiled PredDecisionTree get each thread's own sempred result
		final ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		DFAState.PredPrediction[] preds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(p1, 2),
			new DFAState.PredPrediction(SemanticContext.NONE, 3)
		};
		final PredDecisionTree sharedTree = PredDecisionTree.compile(preds);
		assertNotNull(sharedTree);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			final CountDownLatch go = new CountDownLatch(1);
			Future<Integer> t1 = pool.submit(new java.util.concurrent.Callable<Integer>() {
				@Override
				public Integer call() throws Exception {
					go.await();
					Parser p = newCountingPredParser(dummyAtn, new boolean[] { true, false }, new int[2]);
					int ok = 0;
					for (int i = 0; i < 1000; i++) {
						if (sharedTree.eval(p, null, false) == 1) {
							ok++;
						}
					}
					return ok;
				}
			});
			Future<Integer> t2 = pool.submit(new java.util.concurrent.Callable<Integer>() {
				@Override
				public Integer call() throws Exception {
					go.await();
					Parser p = newCountingPredParser(dummyAtn, new boolean[] { false, true }, new int[2]);
					int ok = 0;
					for (int i = 0; i < 1000; i++) {
						if (sharedTree.eval(p, null, false) == 2) {
							ok++;
						}
					}
					return ok;
				}
			});
			go.countDown();
			assertEquals(Integer.valueOf(1000), t1.get());
			assertEquals(Integer.valueOf(1000), t2.get());
		}
		finally {
			pool.shutdownNow();
		}

		// Verify evalPredicatesFast does NOT suppress PredDecisionTree when memo != null for non-allow-listed predicates:
		// r0 : r1 A | r1 B ; r1 : {p0}? {p1}? A | {p0}? A | A ;
		// Both alt 1 and alt 2 share atom p0; PredDecisionTree evaluates p0 ONCE per stage (2 total across SLL->LL),
		// never twice per stage (4 total).
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1Start.stopState = r1Stop;
		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0; r0Dec.endState = r0End;
		BasicState r0Call1 = new BasicState(); r0Call1.ruleIndex = 0;
		BasicState r0Follow1 = new BasicState(); r0Follow1.ruleIndex = 0;
		BasicState r0Call2 = new BasicState(); r0Call2.ruleIndex = 0;
		BasicState r0Follow2 = new BasicState(); r0Follow2.ruleIndex = 0;
		BasicBlockStartState r1Dec = new BasicBlockStartState(); r1Dec.ruleIndex = 1;
		BlockEndState r1End = new BlockEndState(); r1End.ruleIndex = 1; r1Dec.endState = r1End;
		BasicState r1Alt1 = new BasicState(); r1Alt1.ruleIndex = 1;
		BasicState r1Alt1Mid = new BasicState(); r1Alt1Mid.ruleIndex = 1;
		BasicState r1Alt1After = new BasicState(); r1Alt1After.ruleIndex = 1;
		BasicState r1Alt2 = new BasicState(); r1Alt2.ruleIndex = 1;
		BasicState r1Alt2After = new BasicState(); r1Alt2After.ruleIndex = 1;
		BasicState r1Alt3 = new BasicState(); r1Alt3.ruleIndex = 1;
		for (ATNState st : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			r0Dec, r0End, r0Call1, r0Follow1, r0Call2, r0Follow2,
			r1Dec, r1End, r1Alt1, r1Alt1Mid, r1Alt1After, r1Alt2, r1Alt2After, r1Alt3
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(r0Dec);
		atn.defineDecisionState(r1Dec);
		r0Start.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(r0Call1));
		r0Dec.addTransition(new EpsilonTransition(r0Call2));
		r0Call1.addTransition(new RuleTransition(r1Start, 1, 0, r0Follow1));
		r0Follow1.addTransition(new AtomTransition(r0End, 1));
		r0Call2.addTransition(new RuleTransition(r1Start, 1, 0, r0Follow2));
		r0Follow2.addTransition(new AtomTransition(r0End, 2));
		r0End.addTransition(new EpsilonTransition(r0Stop));
		r1Start.addTransition(new EpsilonTransition(r1Dec));
		r1Dec.addTransition(new EpsilonTransition(r1Alt1));
		r1Dec.addTransition(new EpsilonTransition(r1Alt2));
		r1Dec.addTransition(new EpsilonTransition(r1Alt3));
		r1Alt1.addTransition(new PredicateTransition(r1Alt1Mid, 1, 0, false));
		r1Alt1Mid.addTransition(new PredicateTransition(r1Alt1After, 1, 1, false));
		r1Alt1After.addTransition(new AtomTransition(r1End, 1));
		r1Alt2.addTransition(new PredicateTransition(r1Alt2After, 1, 0, false));
		r1Alt2After.addTransition(new AtomTransition(r1End, 1));
		r1Alt3.addTransition(new AtomTransition(r1End, 1));
		r1End.addTransition(new EpsilonTransition(r1Stop));
		r1Stop.addTransition(new EpsilonTransition(r0Follow1));
		r1Stop.addTransition(new EpsilonTransition(r0Follow2));
		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();

		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r0Call1.stateNumber);
		// Non-allow-listed predicates: PredDecisionTree evaluates shared p0 ONCE per stage (total 2 across SLL->LL)
		int[] nonAllowCounts = new int[2];
		Parser pNonAllow = newCountingPredParser(atn, new boolean[] { true, true },
			new String[] { "{n++ > 0}?", "{m++ > 0}?" }, nonAllowCounts);
		ParserATNSimulator simNonAllow = new ParserATNSimulator(pNonAllow, atn);
		simNonAllow.setPredictionMode(PredictionMode.LL);
		pNonAllow.setInterpreter(simNonAllow);
		assertEquals(1, simNonAllow.adaptivePredict(pNonAllow.getInputStream(), r1Dec.decision, outer));
		assertEquals("Non-allow-listed state must still use PredDecisionTree (1 eval of shared p0 per stage)", 2, nonAllowCounts[0]);

		// Mixed state (p0 allow-listed, p1 non-allow-listed): p0 evaluated ONCE across SLL->LL, p1 evaluated ONCE per stage!
		int[] mixedCounts = new int[2];
		Parser pMixed = newCountingPredParser(atn, new boolean[] { true, true },
			new String[] { "{true || false}?", "{m++ > 0}?" }, mixedCounts);
		ParserATNSimulator simMixed = new ParserATNSimulator(pMixed, atn);
		simMixed.setPredictionMode(PredictionMode.LL);
		pMixed.setInterpreter(simMixed);
		assertEquals(1, simMixed.adaptivePredict(pMixed.getInputStream(), r1Dec.decision, outer));
		assertEquals("Allow-listed p0 in mixed PredDecisionTree must evaluate once across SLL->LL", 1, mixedCounts[0]);
		assertEquals("Non-allow-listed p1 in mixed PredDecisionTree must evaluate once per stage", 2, mixedCounts[1]);
	}

	@Test
	public void testConcurrentContextInternerAdaptiveSizingDepth1AndConcurrency() throws Exception {
		// Grammar-adaptive shard factories across all size tiers
		ConcurrentContextInterner lex = ConcurrentContextInterner.forATN(ATNType.LEXER, 50);
		ConcurrentContextInterner tiny = ConcurrentContextInterner.forATN(ATNType.PARSER, 40);
		ConcurrentContextInterner med = ConcurrentContextInterner.forATN(ATNType.PARSER, 200);
		ConcurrentContextInterner large = ConcurrentContextInterner.forATN(ATNType.PARSER, 800);
		ConcurrentContextInterner xlarge = ConcurrentContextInterner.forATN(ATNType.PARSER, 2000);
		for (ConcurrentContextInterner c : new ConcurrentContextInterner[] { lex, tiny, med, large, xlarge }) {
			assertEquals(0, c.size());
			c.hintMaxState(0); // no-op on non-positive
			c.hintMaxState(64);
		}

		// Depth-1 EMPTY_LOCAL and EMPTY_FULL AtomicReferenceArray cache + deep shard interning + clear()
		SingletonPredictionContext local1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 7);
		SingletonPredictionContext local2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 7);
		SingletonPredictionContext full1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7);
		SingletonPredictionContext deep1 = new SingletonPredictionContext(local1, 15);
		SingletonPredictionContext deep2 = new SingletonPredictionContext(local2, 15);
		SingletonPredictionContext outOfRange = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 500);

		assertNull(tiny.get(local1));
		assertSame(local1, tiny.intern(local1));
		assertSame(local1, tiny.get(local2));
		assertSame(local1, tiny.intern(local2));

		assertSame(full1, tiny.internAfterMiss(full1));
		assertSame(full1, tiny.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7)));

		assertSame(deep1, tiny.intern(deep1));
		assertSame(deep1, tiny.get(deep2));
		assertSame(outOfRange, tiny.intern(outOfRange));
		assertSame(outOfRange, tiny.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 500)));
		assertEquals(4, tiny.size());

		tiny.clear();
		assertEquals(0, tiny.size());
		assertNull(tiny.get(local1));
		assertNull(tiny.get(full1));

		// Concurrent intern + clear stress test verifies lock-free AtomicReferenceArray safety
		final ConcurrentContextInterner shared = ConcurrentContextInterner.forATN(ATNType.PARSER, 256);
		shared.hintMaxState(128);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			final CountDownLatch start = new CountDownLatch(1);
			final AtomicInteger ok = new AtomicInteger();
			Future<?> f1 = pool.submit(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						for (int i = 0; i < 400; i++) {
							int rs = i & 63;
							PredictionContext c = new SingletonPredictionContext(
								(i & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL, rs);
							PredictionContext interned = shared.intern(c);
							if (interned.equals(c)) {
								ok.incrementAndGet();
							}
						}
					}
					catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				}
			});
			Future<?> f2 = pool.submit(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						for (int i = 0; i < 400; i++) {
							if ((i & 31) == 31) {
								shared.clear();
							}
							PredictionContext c = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, i & 63);
							PredictionContext interned = shared.intern(c);
							if (interned.equals(c)) {
								ok.incrementAndGet();
							}
						}
					}
					catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				}
			});
			start.countDown();
			f1.get();
			f2.get();
			assertEquals(800, ok.get());
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void predicateAllowListMatcherExercisesAllGrammarWhitespaceCommentDepthAndErrorBranches() {
		// Wrapper stripping edge cases (L61)
		assertTrue(PredicateAllowListMatcher.isAllowListed("{true}?"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{true}"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{a?"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{?"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{}"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{"));

		// All ASCII whitespace chars: space, tab, LF, CR, FF (L89)
		assertTrue(PredicateAllowListMatcher.isAllowListed(" \t\n\r\ftrue \t\n\r\f"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("true\t||\nfalse\r&&\ftrue"));

		// Comments & trailing slash / star edge cases (L115, L125, L140)
		assertFalse(PredicateAllowListMatcher.isAllowListed("true/"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("/"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("// cr comment\rtrue"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("// lf comment\ntrue"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("true // eof comment"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("/* *star* not-close */ true"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("/* *"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("/* unclosed"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("true /* unclosed"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("true \\"));

		// Depth guards in parseOr(65), parseAnd(65), parseUnary(65) (L160, L172, L184)
		StringBuilder bangs61 = new StringBuilder();
		for (int i = 0; i < 61; i++) {
			bangs61.append('!');
		}
		assertFalse(PredicateAllowListMatcher.isAllowListed(bangs61 + "(true)"));   // hits parseAnd depth > 64
		assertFalse(PredicateAllowListMatcher.isAllowListed(bangs61 + "!(true)"));  // hits parseOr depth > 64
		assertFalse(PredicateAllowListMatcher.isAllowListed(bangs61 + "!!true"));   // hits parseUnary depth > 64
		assertTrue(PredicateAllowListMatcher.isAllowListed("!!(true || false)"));

		// Primary & LA call failure arms (L211, L216, L217, L222-232, L295)
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) \\ == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("1 \\ == _input.LA(1)"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("1 + _input.LA(1)"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("1 == \\"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("1 == /* unclosed"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input \\ .LA(1) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input LA(1) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input. \\ LA(1) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA \\ (1) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA 1 == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1 \\ ) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1 == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("(true"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("1 == _input.LA(1)"));

		// parseIntOrEof & Token.EOF failure arms (L236, L240)
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == \\"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == "));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Token \\ .EOF"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Token EOF"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Token. \\ EOF"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Token.FOO"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Token.EOF"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("Token.EOF != _input.LA(-1)"));

		// parseSignedDecimalInt failure & zero-suffix arms (L246, L254, L265, L267)
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(\\"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA("));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(+\\"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(-"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 0"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(0) == 1"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("0==_input.LA(1)"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("0 == _input.LA(1)"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(00) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(0.5) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(0x1) == 1"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(0L) == 1"));
	}

	@Test
	public void predDecisionTreeCoversEarlyCommonFirstAndCompoundAtomRejectionAndDuplicateAlt() {
		final SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		final SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		final SemanticContext.Predicate ctxDep = new SemanticContext.Predicate(0, 2, true);

		// 1. Compound AND / OR containing ctx-dependent atom rejects compilation (L160, L169)
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(p0, ctxDep), 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		}));
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.or(p0, ctxDep), 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		}));

		// 2. Duplicate alt entries matching simultaneously (L194 unique == alt) + commonFirst >= 0 early stop (L121)
		PredDecisionTree tree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 1),
			new DFAState.PredPrediction(p1, 2)
		});
		assertNotNull(tree);
		ATN atn = ATNTestHelpers.buildParserAorB();
		Parser parser = newCountingPredParser(atn, new boolean[] { true, false }, new int[2]);
		final AtomicInteger evalCalls = new AtomicInteger();
		BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate> evalFn =
			new BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
				@Override
				public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate p) {
					evalCalls.incrementAndGet();
					return p.predIndex == 0;
				}
			};
		// needUnique == false exits immediately because root has commonFirst == 1 >= 0!
		assertEquals(1, tree.eval(parser, null, false));
		assertEquals(1, tree.eval(parser, false, evalFn));
		assertEquals(0, evalCalls.get());
		// needUnique == true walks to leaf to distinguish unique=1 vs ambiguous=-1
		assertEquals(1, tree.eval(parser, true, evalFn));
		assertTrue(evalCalls.get() > 0);
		assertEquals(-1, tree.eval(parser, true,
			new BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
				@Override
				public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate p) {
					return true;
				}
			}));

		// Also exercise needUnique == false walking to a leaf (node.test == null) with atomEvaluator
		PredDecisionTree leafWalkTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.or(p0, p1), 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		});
		assertNotNull(leafWalkTree);
		assertEquals(1, leafWalkTree.eval(parser, false, evalFn));
		assertEquals(2, leafWalkTree.eval(parser, false,
			new BiPredicate<org.antlr.v4.runtime.Recognizer<?, ?>, SemanticContext.Predicate>() {
				@Override
				public boolean test(org.antlr.v4.runtime.Recognizer<?, ?> r, SemanticContext.Predicate p) {
					return false;
				}
			}));
	}

	@Test
	public void concurrentContextInternerCoversNegativeReturnStateArrayAndDuplicateEmptyChildSlot() {
		ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 32);
		// Intern before hintMaxState (snap == null)
		SingletonPredictionContext beforeHint = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3);
		assertSame(beforeHint, interner.intern(beforeHint));

		interner.hintMaxState(32);
		// Negative returnState hits rs < 0 in both getEmptyChildFast and recordIfEmptyChild
		SingletonPredictionContext negRs = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -5);
		assertSame(negRs, interner.intern(negRs));
		assertSame(negRs, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -5)));

		// ArrayPredictionContext hits canonical.getClass() != SingletonPredictionContext.class
		ArrayPredictionContext apc = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { 2, 4 });
		assertSame(apc, interner.intern(apc));

		// Duplicate internAfterMiss on already-populated emptyChildren slot hits snap.get(slot) != null
		SingletonPredictionContext first = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 9);
		assertSame(first, interner.internAfterMiss(first));
		SingletonPredictionContext dup = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 9);
		assertSame(first, interner.internAfterMiss(dup));
	}

	@Test
	public void failoverPredicateMemoCoversMultiKeyOverflowAndOrCtxDepAndSubclassAndNullParser() {
		// Build a 2-alt SLL->LL failover ATN with decision 1 (r1 : {p0}? A | A) inside r0 : r1 A | r1 B.
		// Replace r1's warm SLL conflict DFA state predicates with a compound tree containing:
		// 18 distinct allow-listed predicates (exceeding CAPACITY=16), ctx-dependent predicate,
		// AND, OR, and PrecedencePredicate -> forces tree == null and exercises every evalWithMemo branch!
		ATN atn = buildSllToLlFailoverPredAtn();
		final int r1Dec = 1;
		final int r0Call1State = atn.states.get(6).stateNumber;
		final ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r0Call1State);
		final int[] calls = new int[20];
		final boolean[] vals = new boolean[20];
		final String[] texts = new String[20];
		for (int i = 0; i < 18; i++) {
			vals[i] = (i % 2 == 0);
			texts[i] = "_input.LA(1) == " + (i + 1);
		}
		vals[18] = true; // ctx-dependent
		texts[18] = "true";

		Parser parser = newCountingPredParser(atn, vals, texts, calls);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.LL);
		parser.setInterpreter(sim);

		// 1. Prime SLL failover state on decision 1 (r1Dec)
		CommonTokenStream input = (CommonTokenStream) parser.getInputStream();
		assertEquals(1, sim.adaptivePredict(input, r1Dec, outer));

		// Build compound context with 18 allow-listed predicates (triggers CAPACITY=16 overflow + key-mismatch loop + cached false/true hits)
		SemanticContext andChain = SemanticContext.NONE;
		for (int i = 0; i < 18; i++) {
			if (vals[i]) {
				andChain = SemanticContext.and(andChain, new SemanticContext.Predicate(1, i, false));
			}
		}
		SemanticContext orFalseTrue = SemanticContext.or(
			new SemanticContext.Predicate(1, 1, false), // false
			new SemanticContext.Predicate(1, 0, false)); // true (cached hit!)
		SemanticContext orAllFalse = SemanticContext.or(
			new SemanticContext.Predicate(1, 1, false), // false (cached false hit!)
			new SemanticContext.Predicate(1, 3, false)); // false
		SemanticContext ctxDepPred = new SemanticContext.Predicate(1, 18, true);
		SemanticContext precPred = new SemanticContext.PrecedencePredicate(0);
		SemanticContext fullCompound = SemanticContext.and(
			SemanticContext.and(andChain, orFalseTrue),
			SemanticContext.and(ctxDepPred, precPred));
		SemanticContext manyFalseOr = SemanticContext.NONE;
		for (int i = 1; i < 18; i += 2) {
			manyFalseOr = (manyFalseOr == SemanticContext.NONE)
				? new SemanticContext.Predicate(1, i, false)
				: SemanticContext.or(manyFalseOr, new SemanticContext.Predicate(1, i, false));
		}
		SemanticContext andFailing = SemanticContext.and(manyFalseOr, new SemanticContext.Predicate(1, 0, false));

		// Locate the warm SLL predicated conflict accept state on decision 1 (r1Dec)
		org.antlr.v4.runtime.dfa.DFA dfa1 = atn.decisionToDFA[r1Dec];
		DFAState s0 = dfa1.s0.get();
		assertNotNull(s0);
		DFAState targetA = s0.getTarget(1);
		assertNotNull(targetA);
		assertTrue(targetA.isAcceptState());
		assertNotNull(targetA.predicates);
		DFAState.PredPrediction[] savedPreds = targetA.predicates;
		try {
			// Replace predicates (nulling predTree via setPredicates or using a fresh accept state without tree)
			// Attach custom compound predicates on a cloned accept state bound at s0 -> target(1) with tree == null!
			DFAState compoundAccept = new DFAState(dfa1.getEmptyEdgeMap(), dfa1.getEmptyContextEdgeMap(), targetA.configs);
			compoundAccept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(targetA.getPrediction()));
			compoundAccept.predicates = new DFAState.PredPrediction[] {
				new DFAState.PredPrediction(orAllFalse, 2),
				new DFAState.PredPrediction(andFailing, 2),
				new DFAState.PredPrediction(fullCompound, 1),
				new DFAState.PredPrediction(SemanticContext.NONE, 2)
			};
			assertNull(compoundAccept.getPredTree()); // compound has >4 atoms + ctxDep + precPred -> tree == null!
			s0.setTarget(1, compoundAccept);

			// Both alt 1 (fullCompound=true) and alt 2 (NONE=true) hold -> triggers SLL->LL failover with active PurePredicateMemo!
			input.seek(0);
			assertEquals(1, sim.adaptivePredict(input, r1Dec, outer));
			assertTrue(calls[0] >= 1);

			// Subclass simulator (fastPreds == false) hitting completeAccept failover (L1544 fastPreds == false!)
			ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {
				@Override
				protected boolean evalSemanticContext(SemanticContext pred, ParserRuleContext parserCallStack, int alt) {
					return super.evalSemanticContext(pred, parserCallStack, alt);
				}
			};
			subSim.setPredictionMode(PredictionMode.LL);
			input.seek(0);
			assertEquals(1, subSim.adaptivePredict(input, r1Dec, outer));

			// Restore targetA (which HAS a compiled PredDecisionTree != null!) and test parser == null
			// on completeAccept failover -> hits L1544 parser==null AND L1670 tree!=null && parser==null!
			DFAState treeNullParserAccept = new DFAState(dfa1.getEmptyEdgeMap(), dfa1.getEmptyContextEdgeMap(), targetA.configs);
			treeNullParserAccept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(targetA.getPrediction()));
			treeNullParserAccept.predicates = new DFAState.PredPrediction[] {
				new DFAState.PredPrediction(SemanticContext.NONE, 1),
				new DFAState.PredPrediction(SemanticContext.NONE, 2)
			};
			// First with NONE predicates (hits L1544 parser==null without calling sempred on null parser)
			s0.setTarget(1, treeNullParserAccept);
			ParserATNSimulator nullParserSim = new ParserATNSimulator(atn);
			nullParserSim.setPredictionMode(PredictionMode.LL);
			// Also test evalPredicatesFast with tree != null && parser == null via SLL mode (no failover, NONE first)!
			DFAState treeAccept = new DFAState(dfa1.getEmptyEdgeMap(), dfa1.getEmptyContextEdgeMap(), targetA.configs);
			treeAccept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(targetA.getPrediction()));
			treeAccept.predicates = new DFAState.PredPrediction[] {
				new DFAState.PredPrediction(SemanticContext.NONE, 1),
				new DFAState.PredPrediction(new SemanticContext.Predicate(1, 0, false), 2)
			};
			treeAccept.setPredTree(PredDecisionTree.compile(treeAccept.predicates));
			assertNotNull(treeAccept.getPredTree());
			s0.setTarget(1, treeAccept);
			nullParserSim.setPredictionMode(PredictionMode.SLL);
			input.seek(0);
			assertEquals(1, nullParserSim.adaptivePredict(input, r1Dec, outer)); // tree != null && parser == null -> falls through to NONE alt 1!
			// Now LL mode with NONE predicates on both alts (hits L1544 parser == null!)
			s0.setTarget(1, treeNullParserAccept);
			nullParserSim.setPredictionMode(PredictionMode.LL);
			input.seek(0);
			try {
				nullParserSim.adaptivePredict(input, r1Dec, outer);
			}
			catch (NullPointerException ignored) {
				// Expected only if full-context LL evaluates original ATN predicate on null parser
			}

			// Hit ThreadScratch.currentPredMemo with cur.startIndex != startIndex AND cur == null (L543)!
			s0.setTarget(1, targetA);
			final Parser[] holder = new Parser[1];
			final ATN nestedAtn = buildSllToLlFailoverPredAtn();
			final int nestedCall1 = nestedAtn.states.get(6).stateNumber;
			final ParserRuleContext nestedOuter = new ParserRuleContext(ParserRuleContext.emptyContext(), nestedCall1);
			CommonTokenStream nestedStream = new CommonTokenStream(new ListTokenSource(
				Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(1, "a"), new CommonToken(2, "b"))));
			final ParserATNSimulator[] nestedSimRef = new ParserATNSimulator[1];
			final DFAState[] fullS0Ref = new DFAState[1];
			Parser nestedParser = new Parser(nestedStream) {
				@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
				@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
				@Override public String getGrammarFileName() { return "NestedPred.g4"; }
				@Override public ATN getATN() { return nestedAtn; }
				private boolean reentered;
				@Override
				public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
					if (!reentered) {
						reentered = true;
						int saved = _input.index();
						_input.seek(saved + 1);
						try {
							if (fullS0Ref[0] != null) {
								// Re-enter execDFA directly at startIndex=1 while activePredMemo has startIndex=0 -> hits cur.startIndex != startIndex!
								nestedSimRef[0].execDFA(nestedAtn.decisionToDFA[r1Dec], _input, saved + 1,
									new SimulatorState(nestedOuter, fullS0Ref[0], true, nestedOuter));
							}
							else {
								holder[0].getInterpreter().adaptivePredict(_input, r1Dec, nestedOuter, true);
							}
						}
						finally {
							_input.seek(saved);
							reentered = false;
						}
					}
					return true;
				}
				@Override
				public String getSempredText(int ruleIndex, int predIndex) {
					return "true";
				}
			};
			holder[0] = nestedParser;
			ParserATNSimulator nestedSim = new ParserATNSimulator(nestedParser, nestedAtn);
			nestedSimRef[0] = nestedSim;
			nestedSim.setPredictionMode(PredictionMode.LL);
			nestedParser.setInterpreter(nestedSim);
			assertEquals(1, nestedSim.adaptivePredict(nestedStream, r1Dec, nestedOuter));
			nestedSim.enable_global_context_dfa = true;
			nestedStream.seek(0);
			assertEquals(1, nestedSim.adaptivePredict(nestedStream, r1Dec, nestedOuter, true));
			fullS0Ref[0] = nestedAtn.decisionToDFA[r1Dec].s0full.get();
			assertNotNull(fullS0Ref[0]);
			// Trigger sempred during active memo session (startIndex=0) which calls execDFA at startIndex=1!
			nestedStream.seek(0);
			assertEquals(1, nestedSim.adaptivePredict(nestedStream, r1Dec, nestedOuter));
			// Also invoke execDFA outside any pool session -> activePredMemo returns null via sc.activePool == null!
			nestedStream.seek(0);
			assertEquals(1, nestedSim.execDFA(nestedAtn.decisionToDFA[r1Dec], nestedStream, 0,
				new SimulatorState(nestedOuter, fullS0Ref[0], true, nestedOuter)));
		}
		finally {
			s0.setTarget(1, targetA);
			targetA.predicates = savedPreds;
		}
	}

	@Test
	public void testCompileRejectsUnsupportedSemanticContextShapes() {
		DFAState.PredPrediction[] withPrec = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(2), 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		};
		assertNull(PredDecisionTree.compile(withPrec));

		DFAState.PredPrediction[] customPred = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext() {
				@Override
				public <T> boolean eval(org.antlr.v4.runtime.Recognizer<T, ?> parser, RuleContext parserCallStack) {
					return true;
				}
			}, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		};
		assertNull(PredDecisionTree.compile(customPred));
	}
}
