/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorCore.*;
import static org.junit.Assert.*;

/**
 * Behavioral tests for {@link PredDecisionTree} compilation, closed allow-list
 * semantic-predicate deduplication ({@link PredicateAllowListMatcher} and
 * stacked {@code PurePredicateMemo} frames), and grammar-adaptive lock-free
 * {@link ConcurrentContextInterner}.
 */
public class TestPredDecisionTreeAndMemo {

	private static final class PredStubParser extends StubRecognizers.StubParser {
		private final String[] predTexts;

		PredStubParser(ATN atn, TokenStream input, String[] predTexts) {
			super(atn, input, vocabABC(), "r0", "r1");
			this.predTexts = predTexts;
		}

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			return super.sempred(_localctx, ruleIndex, predIndex);
		}

		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			return (predTexts != null && predIndex >= 0 && predIndex < predTexts.length)
				? predTexts[predIndex]
				: null;
		}
	}

	private static PredStubParser countingParser(ATN atn, boolean[] vals, String[] texts, int[] counts) {
		PredStubParser p = new PredStubParser(atn, streamOf(1, 2), texts);
		p.sempredFn = (ctx, ruleIndex, predIndex) -> {
			counts[predIndex]++;
			return vals[predIndex];
		};
		return p;
	}

	private static SemanticContext.Predicate semPred(int rule, int index, boolean ctxDep) {
		return new SemanticContext.Predicate(rule, index, ctxDep);
	}

	private static DFAState.PredPrediction pp(SemanticContext sc, int alt) {
		return new DFAState.PredPrediction(sc, alt);
	}

	private static DFAState acceptWithPreds(DFA dfa, ATNConfigSet cfgs, int alt, DFAState.PredPrediction... preds) {
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs);
		s.setAcceptState(new AcceptStateInfo(alt));
		s.predicates = preds;
		return s;
	}

	private static String repeatChar(char c, int count) {
		char[] arr = new char[count];
		Arrays.fill(arr, c);
		return new String(arr);
	}

	private static void assertInternHit(ConcurrentContextInterner interner, PredictionContext orig, PredictionContext dup) {
		assertSame(orig, interner.intern(orig));
		assertSame(orig, interner.get(dup));
	}

	private static int predR1(Parser p, ParserRuleContext outer) {
		return p.getInterpreter().adaptivePredict(p.getInputStream(), 1, outer);
	}

	private static int seekR1(ParserATNSimulator sim, TokenStream ts, ParserRuleContext outer) {
		ts.seek(0);
		return sim.adaptivePredict(ts, 1, outer);
	}

	private static void runTwoThreads(Runnable first, Runnable second) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch go = new CountDownLatch(1);
		try {
			Runnable[] tasks = { first, second };
			Future<?>[] fs = new Future<?>[2];
			for (int i = 0; i < 2; i++) {
				Runnable task = tasks[i];
				fs[i] = pool.submit(() -> {
					try {
						go.await();
						task.run();
					}
					catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				});
			}
			go.countDown();
			fs[0].get();
			fs[1].get();
		}
		finally {
			pool.shutdownNow();
		}
	}

	/**
	 * Builds {@code r0 : r1 A | r1 B ;} with three {@code r1} decision shapes:
	 * mode 0 = {@code {p0}? A | A}, mode 1 = {@code {p0}? A | {p1}? A},
	 * mode 2 = {@code {p0}? {p1}? A | {p0}? A | A}.
	 */
	private static ATN buildR0R1PredAtn(int mode, int[] call1Out) {
		AtnBuilder b = AtnBuilder.parser(2);
		BasicBlockStartState r0Dec = singleRuleBlock(b);
		RuleStartState r1 = b.rule(1);
		BasicState[] c = basics(b, 0, 4);
		epsAll(r0Dec, c[0], c[2]);
		callAtom(c[0], r1, c[1], r0Dec.endState, 1);
		callAtom(c[2], r1, c[3], r0Dec.endState, 2);

		BasicBlockStartState r1Dec = b.block(1);
		BasicState[] a = basics(b, 1, 6);
		eps(r1, r1Dec);
		epsAll(r1Dec, a[0], a[2]);
		if (mode == 2) {
			pred(a[0], a[3], 1, 0, false);
			pred(a[3], a[1], 1, 1, false);
			atom(a[1], r1Dec.endState, 1);
			pred(a[2], a[4], 1, 0, false);
			atom(a[4], r1Dec.endState, 1);
			eps(r1Dec, a[5]);
			atom(a[5], r1Dec.endState, 1);
		}
		else {
			pred(a[0], a[1], 1, 0, false);
			atom(a[1], r1Dec.endState, 1);
			if (mode == 1) {
				pred(a[2], a[4], 1, 1, false);
				atom(a[4], r1Dec.endState, 1);
			}
			else {
				atom(a[2], r1Dec.endState, 1);
			}
		}
		eps(r1Dec.endState, r1.stopState);
		epsAll(r1.stopState, c[1], c[3]);
		ATN atn = finish(b);
		TestConflictDetectorAndWarmSll.freezeAll(atn);
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();
		call1Out[0] = c[0].stateNumber;
		return atn;
	}

	@Test
	public void testPredicateAllowListMatcherClosedGrammarAndAllBranches() {
		String[] accepted = new String[] {
			"true", "false", "!true", "true || false", "!(true && false)",
			"_input.LA(1) == 7", "_input.LA(1) != 7", "_input.LA(2) == Token.EOF",
			"Token.EOF != _input.LA(-1)", "0 == _input.LA(+1)",
			"/* check */ (_input.LA(1) == 7 || true) // ok\n",
			"// line comment\ntrue", "_input.LA(+ 1) == - 1",
			"{_input.LA(1) == 7}?", "{true || false}", "{true}?", "{true}",
			" \t\n\r\ftrue \t\n\r\f", "true\t||\nfalse\r&&\ftrue",
			"// cr comment\rtrue", "// lf comment\ntrue", "true // eof comment",
			"/* *star* not-close */ true", "!!(true || false)",
			"1 == _input.LA(1)", "_input.LA(1) == Token.EOF",
			"_input.LA(1) == 0", "_input.LA(0) == 1", "0==_input.LA(1)", "0 == _input.LA(1)"
		};
		for (String ok : accepted) {
			assertTrue("Expected allow-list to accept: " + ok, PredicateAllowListMatcher.isAllowListed(ok));
		}

		Parser allowParser = countingParser(new ATN(ATNType.PARSER, 2), new boolean[] { true }, new String[] { "true" }, new int[1]);
		assertTrue(!PredicateAllowListMatcher.isAllowListed(null, semPred(0, 0, false))
			&& PredicateAllowListMatcher.isAllowListed(allowParser, semPred(0, 0, false))
			&& !PredicateAllowListMatcher.isAllowListed(allowParser, semPred(0, 0, true)));

		String bangs61 = repeatChar('!', 61);
		String[] rejected = new String[] {
			null, "", "   ", "{", "{true", "{a?", "{?", "{}",
			"n++ > 0", "_input.LT(1).getType() == ID", "_input.LA(1) == ID",
			"_input.LA(1) > 7", "_input.LA(1) = 7", "_input.LA(1) == ",
			"_input.LA()", "_input.LA(-)", "_input.LA(1) == 1.", "(_input.LA(1) == 1",
			"true / false", "true || bad", "true && bad", "!", "!=",
			"_input.LA(1) == 0x7", "_input.LA(1) == 07", "_input.LA(1) == 7L", "_input.LA(1) == 7.0",
			"_input.LA(99999999999999) == 1", "true & false", "true | false",
			"this._input.LA(1) == 7", "\"true\"", "'a'", "true /* unterminated",
			"\\u0074rue", "/* \\u002a/ */ true", "// \\u000a\ntrue",
			"trueValue", "true false", "7 == 7", "_input.LA(1) == _input.LA(2)",
			"true/", "/", "/* *", "/* unclosed", "true /* unclosed", "true \\",
			"_input.LA(1) \\ == 1", "1 \\ == _input.LA(1)", "1 + _input.LA(1)",
			"1 == \\", "1 == /* unclosed", "_input \\ .LA(1) == 1", "_input LA(1) == 1",
			"_input", "_input. \\ LA(1) == 1", "_input.LA \\ (1) == 1", "_input.LA 1 == 1",
			"_input.LA", "_input.LA(1 \\ ) == 1", "_input.LA(1 == 1", "(true",
			"_input.LA(1) == \\", "_input.LA(1) == Token \\ .EOF", "_input.LA(1) == Token EOF",
			"_input.LA(1) == Token. \\ EOF", "_input.LA(1) == Token.FOO",
			"_input.LA(\\", "_input.LA(", "_input.LA(+\\", "_input.LA(-",
			"_input.LA(00) == 1", "_input.LA(0.5) == 1", "_input.LA(0x1) == 1", "_input.LA(0L) == 1",
			repeatChar('(', 80) + "true" + repeatChar(')', 80),
			bangs61 + "(true)", bangs61 + "!(true)", bangs61 + "!!true"
		};
		for (String bad : rejected) {
			assertFalse("Expected allow-list to reject: " + bad, PredicateAllowListMatcher.isAllowListed(bad));
		}
	}

	@Test
	public void testPredDecisionTreeCompileEvalShortCircuitAmbiguityAndRejections() {
		ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		SemanticContext.Predicate[] ps = new SemanticContext.Predicate[7];
		for (int i = 0; i < ps.length; i++) {
			ps[i] = semPred(0, i, false);
		}
		SemanticContext.Predicate ctxDep = semPred(0, 0, true);
		SemanticContext custom = new SemanticContext() {
			@Override
			public <T> boolean eval(Recognizer<T, ?> parser, RuleContext ctx) {
				return true;
			}
		};

		assertEquals(SemanticContext.or(ps[0], ps[2]), SemanticContext.or(ps[2], ps[0]));

		// Mixed PrecedencePredicate + Predicate now compiles cleanly (F12-CSE)
		assertNotNull(PredDecisionTree.compile(new DFAState.PredPrediction[] {
			pp(SemanticContext.PrecedencePredicate.of(2), 1), pp(ps[0], 2)
		}));

		DFAState.PredPrediction[][] invalidShapes = new DFAState.PredPrediction[][] {
			{ pp(ps[0], 1) },
			{ pp(SemanticContext.NONE, 1), pp(SemanticContext.NONE, 2) },
			{ pp(ctxDep, 1), pp(SemanticContext.NONE, 2) },
			{ pp(new SemanticContext.PrecedencePredicate(2), 1), pp(SemanticContext.NONE, 2) },
			{ pp(SemanticContext.and(SemanticContext.and(SemanticContext.and(ps[0], ps[1]), SemanticContext.and(ps[2], ps[3])), SemanticContext.and(ps[4], ps[5])), 1), pp(ps[6], 2) },
			{ pp(SemanticContext.and(ps[0], ctxDep), 1), pp(SemanticContext.NONE, 2) },
			{ pp(SemanticContext.or(ps[0], ctxDep), 1), pp(SemanticContext.NONE, 2) },
			{ pp(custom, 1), pp(SemanticContext.NONE, 2) }
		};
		for (DFAState.PredPrediction[] shape : invalidShapes) {
			assertNull(PredDecisionTree.compile(shape));
		}

		PredDecisionTree tree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			pp(SemanticContext.and(ps[0], ps[1]), 1), pp(SemanticContext.or(ps[0], ps[2]), 2), pp(SemanticContext.NONE, 3)
		});
		assertNotNull(tree);
		BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> evalDirect = (r, pr) -> pr.eval(r, null);

		int[] counts = new int[5];
		Parser parser = countingParser(dummyAtn, new boolean[] { true, true, false, false, false }, null, counts);
		assertEquals(1, tree.eval(parser, null, false));
		assertArrayEquals(new int[] { 1, 1, 0, 0, 0 }, counts);
		assertTrue(tree.eval(parser, null, true) == -1
			&& tree.eval(parser, false, evalDirect) == 1
			&& tree.eval(parser, true, evalDirect) == -1);

		Parser parserFalse = countingParser(dummyAtn, new boolean[5], null, new int[5]);
		assertTrue(tree.eval(parserFalse, null, false) == 3
			&& tree.eval(parserFalse, null, true) == 3
			&& tree.eval(parserFalse, false, evalDirect) == 3);

		PredDecisionTree strictTree = PredDecisionTree.compile(new DFAState.PredPrediction[] { pp(ps[0], 1), pp(ps[1], 2) });
		Parser pOnly1 = countingParser(dummyAtn, new boolean[] { true, false, false, false, false }, null, new int[5]);
		assertTrue(strictTree.eval(parserFalse, null, false) == ATN.INVALID_ALT_NUMBER
			&& strictTree.eval(parserFalse, null, true) == ATN.INVALID_ALT_NUMBER
			&& strictTree.eval(pOnly1, null, true) == 1);

		PredDecisionTree dupTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			pp(ps[0], 1), pp(SemanticContext.NONE, 1), pp(ps[1], 2)
		});
		AtomicInteger evalCalls = new AtomicInteger();
		BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> evalP0 = (r, pr) -> {
			evalCalls.incrementAndGet();
			return pr.predIndex == 0;
		};
		assertTrue(dupTree.eval(pOnly1, null, false) == 1
			&& dupTree.eval(pOnly1, false, evalP0) == 1
			&& evalCalls.get() == 0
			&& dupTree.eval(pOnly1, true, evalP0) == 1
			&& evalCalls.get() > 0
			&& dupTree.eval(pOnly1, true, (r, pr) -> true) == -1);

		PredDecisionTree leafWalk = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			pp(SemanticContext.or(ps[0], ps[1]), 1), pp(SemanticContext.NONE, 2)
		});
		assertTrue(leafWalk.eval(pOnly1, false, evalP0) == 1 && leafWalk.eval(pOnly1, false, (r, pr) -> false) == 2);
	}

	@Test
	public void testPurePredicateMemoAllowListReentrantAndMultiThreadIsolation() throws Exception {
		int[] call1 = new int[1];
		ATN atn = buildR0R1PredAtn(0, call1);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.EMPTY, call1[0]);

		Object[][] cases = {
			{ "{_input.LA(1) == 7}?", true, 1, 1 },
			{ "{true || false}?", true, 1, 1 },
			{ "{true || false}?", false, 2, 1 },
			{ "{n++ > 0}?", true, 1, 2 },
			{ "{_input.LT(1).getType() == ID}?", true, 1, 2 },
			{ null, true, 1, 2 }
		};
		for (Object[] c : cases) {
			int[] calls = new int[2];
			String text = (String) c[0];
			PredStubParser p = countingParser(atn, new boolean[] { (Boolean) c[1], false },
				text != null ? new String[] { text } : null, calls);
			assertEquals(((Integer) c[2]).intValue(), predR1(p, outer));
			assertEquals(((Integer) c[3]).intValue(), calls[0]);
		}

		// Reentrant Subcase A (same index), B (diff index), C (populated outer frame with p0 cached)
		int[] callsSame = new int[1];
		int[] nestedAlt = new int[1];
		boolean[] triggered = new boolean[1];
		PredStubParser p1 = new PredStubParser(atn, streamOf(1, 2), new String[] { "{true || false}?" });
		p1.sempredFn = (ctx, r, idx) -> {
			int c = ++callsSame[0];
			if (!triggered[0]) {
				triggered[0] = true;
				nestedAlt[0] = predR1(p1, outer);
				return true;
			}
			return c != 2;
		};
		assertTrue(predR1(p1, outer) == 1 && nestedAlt[0] == 2 && callsSame[0] == 2);

		int[] callsDiff = new int[1];
		boolean[] nestedRan = new boolean[1];
		PredStubParser p2 = new PredStubParser(atn, streamOf(1, 1, 2), new String[] { "{_input.LA(1) == 1}?" });
		p2.sempredFn = (ctx, r, idx) -> {
			callsDiff[0]++;
			if (!nestedRan[0]) {
				nestedRan[0] = true;
				runAtIndex(p2.getInputStream(), 1, () -> predR1(p2, outer));
			}
			return true;
		};
		assertTrue(predR1(p2, outer) == 1 && callsDiff[0] == 2);

		int[] tCall1 = new int[1];
		ATN twoPredAtn = buildR0R1PredAtn(1, tCall1);
		ParserRuleContext tOuter = new ParserRuleContext(ParserRuleContext.EMPTY, tCall1[0]);
		int[] p0Calls = new int[1];
		int[] nestedSameResult = new int[1];
		boolean[] p1Triggered = new boolean[1];
		PredStubParser p3 = new PredStubParser(twoPredAtn, streamOf(1, 1, 2),
			new String[] { "{_input.LA(1) == 1}?", "{triggerNested()}?" });
		p3.sempredFn = (ctx, r, idx) -> {
			if (idx == 0) {
				return ++p0Calls[0] == 1;
			}
			if (!p1Triggered[0]) {
				p1Triggered[0] = true;
				nestedSameResult[0] = predR1(p3, tOuter);
				runAtIndex(p3.getInputStream(), 1, () -> predR1(p3, tOuter));
			}
			return true;
		};
		assertTrue(predR1(p3, tOuter) == 1 && nestedSameResult[0] == 2 && p0Calls[0] == 3);

		ATN dummyAtn = new ATN(ATNType.PARSER, 2);
		PredDecisionTree sharedTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			pp(semPred(0, 0, false), 1), pp(semPred(0, 1, false), 2), pp(SemanticContext.NONE, 3)
		});
		AtomicInteger treeOk = new AtomicInteger();
		runTwoThreads(
			treeEvalWorker(sharedTree, dummyAtn, new boolean[] { true, false }, 1, treeOk),
			treeEvalWorker(sharedTree, dummyAtn, new boolean[] { false, true }, 2, treeOk));
		assertEquals(2000, treeOk.get());

		int[] sCall = new int[1];
		ATN sharedAtn = buildR0R1PredAtn(2, sCall);
		ParserRuleContext sOuter = new ParserRuleContext(ParserRuleContext.EMPTY, sCall[0]);
		int[] nonAllowCounts = new int[2];
		int[] mixedCounts = new int[2];
		PredStubParser pNon = countingParser(sharedAtn, new boolean[] { true, true },
			new String[] { "{n++ > 0}?", "{m++ > 0}?" }, nonAllowCounts);
		PredStubParser pMix = countingParser(sharedAtn, new boolean[] { true, true },
			new String[] { "{true || false}?", "{m++ > 0}?" }, mixedCounts);
		assertTrue(predR1(pNon, sOuter) == 1 && nonAllowCounts[0] == 2
			&& predR1(pMix, sOuter) == 1 && mixedCounts[0] == 1 && mixedCounts[1] == 2);
	}

	private static Runnable treeEvalWorker(PredDecisionTree tree, ATN atn, boolean[] vals, int expected, AtomicInteger ok) {
		return () -> {
			Parser p = countingParser(atn, vals, null, new int[2]);
			for (int i = 0; i < 1000; i++) {
				if (tree.eval(p, null, false) == expected) {
					ok.incrementAndGet();
				}
			}
		};
	}

	@Test
	public void testConcurrentContextInternerAdaptiveSizingEdgeCasesAndConcurrency() throws Exception {
		ConcurrentContextInterner tiny = ConcurrentContextInterner.forATN(ATNType.PARSER, 40);
		for (ConcurrentContextInterner c : new ConcurrentContextInterner[] {
			ConcurrentContextInterner.forATN(ATNType.LEXER, 50), tiny,
			ConcurrentContextInterner.forATN(ATNType.PARSER, 200),
			ConcurrentContextInterner.forATN(ATNType.PARSER, 800),
			ConcurrentContextInterner.forATN(ATNType.PARSER, 2000)
		}) {
			assertEquals(0, c.size());
			c.hintMaxState(0);
			c.hintMaxState(64);
		}

		SingletonPredictionContext local1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 7);
		SingletonPredictionContext local2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 7);
		SingletonPredictionContext full1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7);
		assertNull(tiny.get(local1));
		assertInternHit(tiny, local1, local2);
		assertTrue(tiny.intern(local2) == local1 && tiny.internAfterMiss(full1) == full1
			&& tiny.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7)) == full1);
		assertInternHit(tiny, new SingletonPredictionContext(local1, 15), new SingletonPredictionContext(local2, 15));
		assertInternHit(tiny, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 500),
			new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 500));
		assertEquals(4, tiny.size());
		tiny.clear();
		assertTrue(tiny.size() == 0 && tiny.get(local1) == null && tiny.get(full1) == null);

		ConcurrentContextInterner edge = ConcurrentContextInterner.forATN(ATNType.PARSER, 32);
		SingletonPredictionContext beforeHint = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3);
		assertSame(beforeHint, edge.intern(beforeHint));
		edge.hintMaxState(32);
		assertInternHit(edge, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -5),
			new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -5));
		ArrayPredictionContext apc = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL }, new int[] { 2, 4 });
		SingletonPredictionContext first = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 9);
		assertTrue(edge.intern(apc) == apc && edge.internAfterMiss(first) == first
			&& edge.internAfterMiss(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 9)) == first);

		ConcurrentContextInterner shared = ConcurrentContextInterner.forATN(ATNType.PARSER, 256);
		shared.hintMaxState(128);
		AtomicInteger ok = new AtomicInteger();
		runTwoThreads(internWorker(shared, ok, false), internWorker(shared, ok, true));
		assertEquals(800, ok.get());
	}

	private static Runnable internWorker(ConcurrentContextInterner shared, AtomicInteger ok, boolean clearPeriodically) {
		return () -> {
			for (int i = 0; i < 400; i++) {
				if (clearPeriodically && (i & 31) == 31) {
					shared.clear();
				}
				PredictionContext parent = (!clearPeriodically && (i & 1) != 0)
					? PredictionContext.EMPTY_FULL
					: PredictionContext.EMPTY_LOCAL;
				PredictionContext c = new SingletonPredictionContext(parent, i & 63);
				if (shared.intern(c).equals(c)) {
					ok.incrementAndGet();
				}
			}
		};
	}

	@Test
	public void failoverPredicateMemoCoversMultiKeyOverflowAndOrCtxDepAndSubclassAndNullParser() {
		int[] call1 = new int[1];
		ATN atn = buildR0R1PredAtn(0, call1);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.EMPTY, call1[0]);
		int[] calls = new int[20];
		boolean[] vals = new boolean[20];
		String[] texts = new String[20];
		SemanticContext andChain = SemanticContext.NONE;
		SemanticContext manyFalseOr = SemanticContext.NONE;
		for (int i = 0; i < 18; i++) {
			vals[i] = (i % 2 == 0);
			texts[i] = "_input.LA(1) == " + (i + 1);
			if (vals[i]) {
				andChain = SemanticContext.and(andChain, semPred(1, i, false));
			}
			else {
				manyFalseOr = (manyFalseOr == SemanticContext.NONE)
					? semPred(1, i, false)
					: SemanticContext.or(manyFalseOr, semPred(1, i, false));
			}
		}
		vals[18] = true;
		texts[18] = "true";

		PredStubParser parser = countingParser(atn, vals, texts, calls);
		ParserATNSimulator sim = parser.getInterpreter();
		CommonTokenStream input = (CommonTokenStream) parser.getInputStream();
		assertEquals(1, sim.adaptivePredict(input, 1, outer));

		SemanticContext fullCompound = SemanticContext.and(
			SemanticContext.and(andChain, SemanticContext.or(semPred(1, 1, false), semPred(1, 0, false))),
			SemanticContext.and(semPred(1, 18, true), new SemanticContext.PrecedencePredicate(0)));

		DFA dfa1 = atn.decisionToDFA[1];
		DFAState s0 = dfa1.s0.get();
		DFAState targetA = s0.getTarget(1);
		assertTrue(targetA.isAcceptState() && targetA.predicates != null);
		DFAState.PredPrediction[] savedPreds = targetA.predicates;
		try {
			DFAState compoundAccept = acceptWithPreds(dfa1, targetA.configs, targetA.getPrediction(),
				pp(SemanticContext.or(semPred(1, 1, false), semPred(1, 3, false)), 2),
				pp(SemanticContext.and(manyFalseOr, semPred(1, 0, false)), 2),
				pp(fullCompound, 1), pp(SemanticContext.NONE, 2));
			s0.setTarget(1, compoundAccept);
			assertTrue(compoundAccept.getPredTree() == null && seekR1(sim, input, outer) == 1 && calls[0] >= 1);

			ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {
				@Override protected boolean evalSemanticContext(SemanticContext pred, ParserRuleContext ctx, int alt) { return super.evalSemanticContext(pred, ctx, alt); }
			};
			assertEquals(1, seekR1(subSim, input, outer));

			DFAState treeNullParser = acceptWithPreds(dfa1, targetA.configs, targetA.getPrediction(),
				pp(SemanticContext.NONE, 1), pp(SemanticContext.NONE, 2));
			DFAState treeAccept = acceptWithPreds(dfa1, targetA.configs, targetA.getPrediction(),
				pp(SemanticContext.NONE, 1), pp(semPred(1, 0, false), 2));
			treeAccept.setPredTree(PredDecisionTree.compile(treeAccept.predicates));
			ParserATNSimulator nullSim = new ParserATNSimulator(atn);
			s0.setTarget(1, treeAccept);
			nullSim.setPredictionMode(PredictionMode.SLL);
			assertTrue(treeAccept.getPredTree() != null && seekR1(nullSim, input, outer) == 1);

			s0.setTarget(1, treeNullParser);
			nullSim.setPredictionMode(PredictionMode.LL);
			assertThrows(NullPointerException.class, () -> seekR1(nullSim, input, outer));

			s0.setTarget(1, targetA);
			int[] nestedCall = new int[1];
			ATN nestedAtn = buildR0R1PredAtn(0, nestedCall);
			ParserRuleContext nestedOuter = new ParserRuleContext(ParserRuleContext.EMPTY, nestedCall[0]);
			CommonTokenStream nestedStream = streamOf(1, 1, 2);
			DFAState[] fullS0Ref = new DFAState[1];
			boolean[] reentered = new boolean[1];
			PredStubParser nestedParser = new PredStubParser(nestedAtn, nestedStream, new String[] { "true" });
			nestedParser.sempredFn = (ctx, r, idx) -> {
				if (!reentered[0]) {
					reentered[0] = true;
					try {
						runAtIndex(nestedStream, nestedStream.index() + 1, () -> {
							if (fullS0Ref[0] != null) {
								nestedParser.getInterpreter().execDFA(nestedAtn.decisionToDFA[1], nestedStream, nestedStream.index(),
									new SimulatorState(nestedOuter, fullS0Ref[0], true, nestedOuter));
							}
							else {
								nestedParser.getInterpreter().adaptivePredict(nestedStream, 1, nestedOuter, true);
							}
						});
					}
					finally {
						reentered[0] = false;
					}
				}
				return true;
			};
			ParserATNSimulator nestedSim = nestedParser.getInterpreter();
			assertEquals(1, nestedSim.adaptivePredict(nestedStream, 1, nestedOuter));
			nestedSim.enable_global_context_dfa = true;
			nestedStream.seek(0);
			assertEquals(1, nestedSim.adaptivePredict(nestedStream, 1, nestedOuter, true));
			fullS0Ref[0] = nestedAtn.decisionToDFA[1].s0full.get();
			assertTrue(fullS0Ref[0] != null && seekR1(nestedSim, nestedStream, nestedOuter) == 1);
			nestedStream.seek(0);
			assertEquals(1, nestedSim.execDFA(nestedAtn.decisionToDFA[1], nestedStream, 0,
				new SimulatorState(nestedOuter, fullS0Ref[0], true, nestedOuter)));
		}
		finally {
			s0.setTarget(1, targetA);
			targetA.predicates = savedPreds;
		}
	}

	@Test
	public void parserPredicateSupportNullSemZeroAllocGuardsAndCseEdgeBranches() throws Exception {
		// 1. ParserPredicateSupport L545-546 (sc == null in isAltSafeWithoutAbsorption -> 1 L, 1 B!)
		//    and L570 (duplicate non-identical equal SemanticContext), L513 (isEligibleForZeroAllocFallback all terms)
		ATN atn = ATNTestHelpers.buildParserAorB();
		RuleStopState stop = atn.ruleToStopState[0];
		ATNConfig nullSem = new TestLL1AndStaticAnalyzers.NullSemConfig(stop, 1, PredictionContext.EMPTY_LOCAL);
		Class<?>[] safeSig = new Class<?>[] { ATNConfig[].class, int.class, int.class };
		assertEquals(Boolean.FALSE, ReflectTestSupport.invokeStatic(
			ParserPredicateSupport.class, "isAltSafeWithoutAbsorption", safeSig, new ATNConfig[] { nullSem }, 1, 1));

		ATNConfig dup1 = ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false));
		ATNConfig dup2 = ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false));
		assertEquals(Boolean.TRUE, ReflectTestSupport.invokeStatic(
			ParserPredicateSupport.class, "isAltSafeWithoutAbsorption", safeSig, new ATNConfig[] { dup1, dup2 }, 2, 1));

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		Class<?>[] eligSig = new Class<?>[] { ParserATNSimulator.class, boolean.class, int.class, int.class, int.class };
		assertEquals(Boolean.FALSE, ReflectTestSupport.invokeStatic(ParserPredicateSupport.class, "isEligibleForZeroAllocFallback", eligSig, sim, true, 1, 2, 2));
		assertEquals(Boolean.FALSE, ReflectTestSupport.invokeStatic(ParserPredicateSupport.class, "isEligibleForZeroAllocFallback", eligSig, sim, false, 0, 2, 2));
		assertEquals(Boolean.FALSE, ReflectTestSupport.invokeStatic(ParserPredicateSupport.class, "isEligibleForZeroAllocFallback", eligSig, sim, false, 1, 64, 2));
		assertEquals(Boolean.FALSE, ReflectTestSupport.invokeStatic(ParserPredicateSupport.class, "isEligibleForZeroAllocFallback", eligSig, sim, false, 1, 2, 65));

		// L235: tree.usesPureCse() && !cse.hasPurePreds; L649/651: altToPred == null / predicates == null
		PredDecisionTree pureTree = PredDecisionTree.compile(new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 1),
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 1, false), 2)
		});
		assertNotNull(pureTree);
		// PredicateCseSupport L157 (non-Recognizer & ParserInterpreter), L194 (stream == null && non-Parser)
		@SuppressWarnings("unchecked")
		ClassValue<Object> classPolicy = (ClassValue<Object>) ReflectTestSupport.getStaticField(PredicateCseSupport.class, "CLASS_POLICY");
		Object disabledPolicy = ReflectTestSupport.getStaticField(
			Class.forName("org.antlr.v4.runtime.atn.PredicateCseSupport$ClassPredPolicy"), "DISABLED");
		assertSame(disabledPolicy, classPolicy.get(String.class));
		assertSame(disabledPolicy, classPolicy.get(org.antlr.v4.runtime.ParserInterpreter.class));
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		org.antlr.v4.runtime.Lexer dummyLex = new org.antlr.v4.runtime.Lexer(org.antlr.v4.runtime.CharStreams.fromString("a")) {
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};
		assertNull(ReflectTestSupport.invokeStatic(PredicateCseSupport.class, "extractLexer",
			new Class<?>[] { org.antlr.v4.runtime.Recognizer.class, TokenStream.class }, dummyLex, null));
	}
}
