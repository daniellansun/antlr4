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

import static org.junit.Assert.assertEquals;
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
		SemanticContext.Predicate ctxDep = new SemanticContext.Predicate(0, 0, true);

		// Rejection cases: <2 preds, 0 atoms, context-dependent, PrecedencePredicate, >4 atoms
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
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.PrecedencePredicate.of(2), 1),
			new DFAState.PredPrediction(p0, 2)
		}));
		assertNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(SemanticContext.and(p0, p1), SemanticContext.and(p2, p3)), 1),
			new DFAState.PredPrediction(p4, 2)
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
}
