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
 * Behavioral tests for CoStar++ predicate compilation ({@link PredDecisionTree}),
 * cross-stage SLL-to-LL pure predicate memoization ({@code PurePredicateMemo}),
 * and grammar-adaptive lock-free {@link ConcurrentContextInterner}.
 */
public class TestPredDecisionTreeAndMemo {

	private static Parser newCountingPredParser(final ATN atn, final boolean[] predValues, final int[] callCounts) {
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
		};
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

		// Case 2: p0=false, p1=false, p2=false -> only alt 3 (NONE) holds -> unique alt 3
		int[] counts2 = new int[5];
		Parser parser2 = newCountingPredParser(dummyAtn, new boolean[] { false, false, false, false, false }, counts2);
		assertEquals(3, tree.eval(parser2, null, false));
		assertEquals(3, tree.eval(parser2, null, true));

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
	public void testPurePredicateMemoEvaluatesSharedPredicateOnceAcrossSllToLlFailover() {
		// Grammar where SLL sees an ambiguity across callers and fails over to LL at the same
		// token index, while a context-independent predicate guards alt 1.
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

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();

		final int[] calls = new int[2];
		Parser parser = newCountingPredParser(atn, new boolean[] { true, false }, calls);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.LL);
		parser.setInterpreter(sim);

		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r0Call1.stateNumber);
		int alt = sim.adaptivePredict(parser.getInputStream(), r1Dec.decision, outer);
		assertEquals(1, alt);
		assertEquals("Pure predicate must be evaluated at most once across SLL->LL failover", 1, calls[0]);

		// When predicate flips to false on a fresh decision, alt 2 wins cleanly
		calls[0] = 0;
		Parser parserFalse = newCountingPredParser(atn, new boolean[] { false, false }, calls);
		ParserATNSimulator simFalse = new ParserATNSimulator(parserFalse, atn);
		simFalse.setPredictionMode(PredictionMode.LL);
		parserFalse.setInterpreter(simFalse);
		assertEquals(2, simFalse.adaptivePredict(parserFalse.getInputStream(), r1Dec.decision, outer));
		assertEquals(1, calls[0]);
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
