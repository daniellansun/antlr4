/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.*;
import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserExecDfaAndFullContext.baseSimNoLl1;
import static org.antlr.v4.runtime.atn.TestParserExecDfaAndFullContext.buildWideAorB;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link SemanticContext}, {@link ParserPredicateSupport},
 * predicated {@link ParserATNSimulator} DFA/ATN execution, {@code tryFastSll},
 * {@code handleNoViableAlt}, {@code applyPrecedenceFilter}, and
 * {@link ConflictDetector}.
 */
public class TestParserPredicatesAndContextPaths {

	private static final StubRecognizers.SempredFn ALWAYS_TRUE = new StubRecognizers.SempredFn() {
		@Override public boolean eval(RuleContext c, int r, int idx) { return true; }
	};
	private static final StubRecognizers.SempredFn ONLY_FIRST = new StubRecognizers.SempredFn() {
		@Override public boolean eval(RuleContext c, int r, int idx) { return idx == 0; }
	};
	private static final StubRecognizers.SempredFn ALWAYS_FALSE = new StubRecognizers.SempredFn() {
		@Override public boolean eval(RuleContext c, int r, int idx) { return false; }
	};

	private static class FixedHashContext extends SemanticContext {
		final int hash;
		final String tag;

		FixedHashContext(int hash, String tag) {
			this.hash = hash;
			this.tag = tag;
		}

		@Override public <T> boolean eval(Recognizer<T, ?> p, RuleContext ctx) { return true; }
		@Override public int hashCode() { return hash; }
		@Override public boolean equals(Object o) { return o != null && o.getClass() == getClass() && tag.equals(((FixedHashContext) o).tag); }
	}

	private static final class FixedHashContextB extends FixedHashContext {
		FixedHashContextB(int hash) { super(hash, "B"); }
	}

	/** {@code s : {p0}? A | {p1}? A ;} */
	static ATN buildDualPredA() {
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState g1 = b.basic(0), a1 = b.basic(0), g2 = b.basic(0), a2 = b.basic(0);
		eps(r0, blk);
		pred(blk, g1, 0, 0, false);
		eps(g1, a1);
		atom(a1, blk.endState, 1);
		pred(blk, g2, 0, 1, false);
		eps(g2, a2);
		atom(a2, blk.endState, 1);
		eps(blk.endState, r0.stopState);
		return b.build();
	}

	/** Creates a {@link ParserInterpreter} without overriding {@code precpred}. */
	static ParserInterpreter predParser(ATN atn, final StubRecognizers.SempredFn fn, int... toks) {
		CommonTokenStream stream = streamOf(toks);
		stream.fill();
		return new ParserInterpreter("P", vocabABC(), Collections.singletonList("s"), atn, stream) {
			@Override public boolean sempred(RuleContext ctx, int r, int idx) { return fn.eval(ctx, r, idx); }
		};
	}

	private static DFAState predAcceptState(DFA dfa, ATNConfigSet cfgs, BitSet alts, boolean exact, DFAState.PredPrediction... preds) {
		cfgs.setConflictInfo(new ConflictInfo(alts, exact));
		DFAState state = new DFAState(dfa, cfgs);
		state.setAcceptState(new AcceptStateInfo(1));
		state.predicates = preds;
		return state;
	}

	private static ATNConfigSet cfgSet(PredictionContextCache cache, ATNConfig... cfgs) {
		ATNConfigSet s = new ATNConfigSet();
		for (ATNConfig c : cfgs) {
			s.add(c, cache);
		}
		return s;
	}

	private static int runPredExec(ATN atn, DFA dfa, DFAState start, StubRecognizers.SempredFn fn,
								   boolean useSub, boolean repAmb, boolean wantCtx, PredictionMode mode,
								   boolean consumeFirst, boolean useAtn, int... toks) {
		ParserInterpreter p = predParser(atn, fn, toks);
		p.removeErrorListeners();
		if (repAmb) {
			p.addErrorListener(new DiagnosticErrorListener(true));
			p.addErrorListener(new BaseErrorListener() { });
		}
		if (consumeFirst) {
			p.getInputStream().consume();
		}
		ParserATNSimulator sim = useSub ? new ParserATNSimulator(p, atn) { } : baseSimNoLl1(p, atn);
		sim.optimize_ll1 = false;
		sim.reportAmbiguities = repAmb;
		sim.enable_global_context_dfa = wantCtx;
		sim.setPredictionMode(mode);
		ReflectTestSupport.setField(sim, "userWantsCtxSensitive", wantCtx);
		SimulatorState st = new SimulatorState(new ParserRuleContext(), start, false, null);
		return useAtn ? sim.execATN(dfa, p.getInputStream(), 0, st) : sim.execDFA(dfa, p.getInputStream(), 0, st);
	}

	@Test
	public void semanticContextFlyweightAbsorptionCanonicalOrderAndHashCollisions() {
		assertSame(SemanticContext.PrecedencePredicate.of(0), SemanticContext.PrecedencePredicate.of(0));
		assertSame(SemanticContext.PrecedencePredicate.of(63), SemanticContext.PrecedencePredicate.of(63));
		assertEquals(64, SemanticContext.PrecedencePredicate.of(64).precedence);
		assertEquals(-1, SemanticContext.PrecedencePredicate.of(-1).precedence);
		SemanticContext.PrecedencePredicate def = new SemanticContext.PrecedencePredicate();
		assertEquals(def, new SemanticContext.PrecedencePredicate(0));
		assertNotEquals(def, new SemanticContext.PrecedencePredicate(1));
		assertFalse(def.equals("nope") || def.equals(null));

		BasicState target = new BasicState();
		PredicateTransition pt = new PredicateTransition(target, 1, 2, true);
		assertSame(pt.getPredicate(), pt.getPredicate());
		PrecedencePredicateTransition ppt = new PrecedencePredicateTransition(target, 5);
		assertSame(ppt.getPredicate(), ppt.getPredicate());

		SemanticContext p2 = SemanticContext.PrecedencePredicate.of(2);
		SemanticContext p5 = SemanticContext.PrecedencePredicate.of(5);
		SemanticContext p8 = SemanticContext.PrecedencePredicate.of(8);
		SemanticContext.Predicate pred0 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate pred1 = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate pred0Ctx = new SemanticContext.Predicate(1, 0, true);
		SemanticContext.Predicate pred2 = new SemanticContext.Predicate(2, 0, false);

		assertFalse(SemanticContext.equalsNonIdentical(null, pred0) || pred0.equals(pred0Ctx));
		assertSame(p2, SemanticContext.and(p2, SemanticContext.NONE));
		assertSame(SemanticContext.NONE, SemanticContext.or(p2, SemanticContext.NONE));
		assertSame(p2, SemanticContext.and(p2, null));
		assertSame(p2, SemanticContext.or(p2, null));
		assertSame(p2, SemanticContext.and(null, p2));
		assertSame(p2, SemanticContext.or(null, p2));
		assertSame(p2, SemanticContext.and(p2, p5));
		assertSame(p2, SemanticContext.and(p5, p2));
		assertSame(p5, SemanticContext.or(p2, p5));
		assertSame(p5, SemanticContext.or(p5, p2));
		assertSame(pred0, SemanticContext.and(pred0, new SemanticContext.Predicate(1, 0, false)));
		assertSame(pred0, SemanticContext.or(pred0, new SemanticContext.Predicate(1, 0, false)));

		SemanticContext andA = SemanticContext.and(pred0, p2);
		assertSame(andA, SemanticContext.and(andA, p5));
		assertSame(andA, SemanticContext.and(p5, andA));
		assertSame(andA, SemanticContext.and(pred0, andA));
		assertTrue(SemanticContext.and(andA, SemanticContext.PrecedencePredicate.of(1)) instanceof SemanticContext.AND);

		SemanticContext orA = SemanticContext.or(pred0, p5);
		assertSame(orA, SemanticContext.or(orA, p2));
		assertSame(orA, SemanticContext.or(p2, orA));
		assertSame(orA, SemanticContext.or(pred0, orA));
		assertTrue(SemanticContext.or(orA, p8) instanceof SemanticContext.OR);

		SemanticContext andNoPrec = SemanticContext.and(pred0, pred2);
		assertTrue(SemanticContext.and(andNoPrec, p2) instanceof SemanticContext.AND);
		assertSame(andNoPrec, SemanticContext.and(pred0, andNoPrec));
		assertTrue(SemanticContext.and(pred1, andNoPrec) instanceof SemanticContext.AND);
		SemanticContext orNoPrec = SemanticContext.or(pred0, pred2);
		assertTrue(SemanticContext.or(orNoPrec, p2) instanceof SemanticContext.OR);

		// Canonical order, > 16 HPPC dedup, and hash-collision tie-breaking across all 5 kindRanks
		assertEquals(3, ((SemanticContext.AND) SemanticContext.and(SemanticContext.and(pred1, pred0), pred0Ctx)).getOperands().size());
		assertEquals(3, ((SemanticContext.OR) SemanticContext.or(SemanticContext.or(pred1, pred0), pred0Ctx)).getOperands().size());
		assertNotNull(SemanticContext.or(SemanticContext.and(SemanticContext.and(pred0, pred1), pred2), SemanticContext.and(pred0, pred1)));

		SemanticContext asc = SemanticContext.NONE, desc = SemanticContext.NONE, bigOr = new SemanticContext.Predicate(0, 0, false);
		for (int i = 0; i <= 25; i++) {
			SemanticContext pi = new SemanticContext.Predicate(i % 5, i, (i & 1) == 0);
			asc = SemanticContext.and(asc, pi);
			bigOr = SemanticContext.or(bigOr, pi);
		}
		for (int i = 25; i >= 0; i--) {
			desc = SemanticContext.and(desc, new SemanticContext.Predicate(i % 5, i, (i & 1) == 0));
		}
		assertEquals(asc, desc);
		assertEquals(asc.hashCode(), desc.hashCode());
		assertEquals(27, ((SemanticContext.AND) SemanticContext.and(asc,
			SemanticContext.and(new SemanticContext.Predicate(0, 0, true), new SemanticContext.Predicate(9, 99, false)))).opnds.length);
		assertEquals(28, ((SemanticContext.OR) SemanticContext.or(bigOr,
			SemanticContext.or(new SemanticContext.Predicate(0, 0, false), new SemanticContext.Predicate(9, 99, false)))).opnds.length);

		SemanticContext.PrecedencePredicate ppSameAsP0 = new SemanticContext.PrecedencePredicate(pred0.hashCode() - 31);
		assertEquals(SemanticContext.and(ppSameAsP0, pred0), SemanticContext.and(pred0, ppSameAsP0));
		assertEquals(SemanticContext.or(ppSameAsP0, pred0), SemanticContext.or(pred0, ppSameAsP0));

		SemanticContext orInner1 = SemanticContext.or(pred0, pred0Ctx);
		SemanticContext orInner2 = SemanticContext.or(pred0, new SemanticContext.Predicate(2, 3, false));
		SemanticContext.PrecedencePredicate ppSameAsOr = new SemanticContext.PrecedencePredicate(orInner1.hashCode() - 31);
		FixedHashContext customA = new FixedHashContext(orInner1.hashCode(), "A");
		FixedHashContextB customB = new FixedHashContextB(orInner1.hashCode());
		assertEquals(
			SemanticContext.and(SemanticContext.and(orInner1, customB), SemanticContext.and(ppSameAsOr, customA)),
			SemanticContext.and(SemanticContext.and(customA, ppSameAsOr), SemanticContext.and(customB, orInner1)));

		SemanticContext andX = SemanticContext.and(pred0, new SemanticContext.Predicate(3, 1, false));
		SemanticContext andY = SemanticContext.and(pred0, new SemanticContext.Predicate(3, 2, false));
		FixedHashContext customAnd = new FixedHashContext(andX.hashCode(), "X");
		assertEquals(
			SemanticContext.or(SemanticContext.or(andY, andX), SemanticContext.or(customAnd, orInner2)),
			SemanticContext.or(SemanticContext.or(orInner2, customAnd), SemanticContext.or(andX, andY)));

		FixedHashContext colA = new FixedHashContext(777, "A"), colB = new FixedHashContext(777, "B");
		assertEquals(2, ((SemanticContext.AND) SemanticContext.and(colA, colB)).opnds.length);
		assertEquals(2, ((SemanticContext.OR) SemanticContext.or(colA, colB)).opnds.length);
		assertSame(colA, SemanticContext.and(colA, new FixedHashContext(777, "A")));
		assertSame(colA, SemanticContext.or(colA, new FixedHashContext(777, "A")));
		SemanticContext col21 = new FixedHashContext(42, "0");
		for (int i = 1; i <= 20; i++) col21 = SemanticContext.and(col21, new FixedHashContext(42, String.valueOf(i)));
		assertEquals(21, ((SemanticContext.AND) col21).opnds.length);
		assertEquals(0, ((Integer) ReflectTestSupport.invokeStatic(SemanticContext.class, "compareCanonical",
			new Class<?>[] { SemanticContext.class, SemanticContext.class }, pred0, pred0)).intValue());

		// evalPrecedence + default Recognizer.sempred
		StubRecognizers.StubParser stub = StubRecognizers.stubParser(new ATN(ATNType.PARSER, 1), streamOf());
		assertTrue(stub.sempred(null, 0, 0));
		stub.precpredFn = new StubRecognizers.PrecpredFn() {
			@Override public boolean eval(RuleContext ctx, int prec) { return prec >= 5; }
		};
		assertNull(andA.evalPrecedence(stub, null));
		assertSame(pred0, SemanticContext.and(pred0, p5).evalPrecedence(stub, null));
		assertSame(andNoPrec, andNoPrec.evalPrecedence(stub, null));
		assertSame(SemanticContext.NONE, orA.evalPrecedence(stub, null));
		assertSame(pred0, SemanticContext.or(pred0, p2).evalPrecedence(stub, null));
		assertSame(orNoPrec, orNoPrec.evalPrecedence(stub, null));
		assertSame(SemanticContext.NONE, p5.evalPrecedence(stub, null));
		assertNull(p2.evalPrecedence(stub, null));
	}

	private static DFAState.PredPrediction pp(SemanticContext sc, int alt) {
		return new DFAState.PredPrediction(sc, alt);
	}

	@Test
	public void parserPredicateSupportPurePrecedenceMemoAndDirectEval() {
		SemanticContext.PrecedencePredicate p2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate p5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext.Predicate indep = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate dep = new SemanticContext.Predicate(0, 1, true);
		SemanticContext.Predicate indep2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate indepOdd = new SemanticContext.Predicate(0, 1, false);

		assertEquals(1, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p2, 1) }, 2, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p2, 1) }, 3, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(SemanticContext.NONE, 1) }, 0, false));
		DFAState.PredPrediction[] multi = { pp(p5, 1), pp(p2, 2), pp(SemanticContext.NONE, 3) };
		assertEquals(1, ParserPredicateSupport.evalPurePrecedence(multi, 2, false));
		assertEquals(3, ParserPredicateSupport.evalPurePrecedence(multi, 6, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(multi, 5, true));
		assertEquals(2, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p5, 2), pp(p2, 2) }, 1, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p5, 1), pp(indep, 2) }, 6, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p5, 1), pp(indep, 2) }, 6, true));
		assertEquals(1, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p5, 1), pp(p5, 1) }, 3, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPurePrecedence(new DFAState.PredPrediction[] { pp(p2, 1), pp(p5, 2) }, 6, true));

		// PurePredicateMemo, isContextIndependent, evalWithMemo, SemanticContext.NONE.equals & PredDecisionTree collapse
		assertFalse(SemanticContext.NONE.equals(indep));
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.NONE));
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.and(indep, indep2)));
		assertFalse(ParserPredicateSupport.isContextIndependent(SemanticContext.and(indep, dep)));
		assertTrue(ParserPredicateSupport.isContextIndependent(SemanticContext.or(indep, indep2)));
		assertFalse(ParserPredicateSupport.isContextIndependent(SemanticContext.or(indep, dep)));
		assertTrue(ParserPredicateSupport.isContextIndependent(p2));
		SemanticContext customLeaf = new SemanticContext() {
			@Override public <T> boolean eval(Recognizer<T, ?> r, RuleContext c) { return true; }
		};
		assertFalse(ParserPredicateSupport.isContextIndependent(customLeaf));
		SemanticContext.Operator customIndep = new SemanticContext.Operator() {
			@Override public Collection<SemanticContext> getOperands() { return Arrays.<SemanticContext>asList(indep, indep2); }
			@Override public <T> boolean eval(Recognizer<T, ?> r, RuleContext c) { return true; }
		};
		SemanticContext.Operator customDep = new SemanticContext.Operator() {
			@Override public Collection<SemanticContext> getOperands() { return Arrays.<SemanticContext>asList(indep, dep); }
			@Override public <T> boolean eval(Recognizer<T, ?> r, RuleContext c) { return false; }
		};
		assertTrue(ParserPredicateSupport.isContextIndependent(customIndep));
		assertFalse(ParserPredicateSupport.isContextIndependent(customDep));

		final int[] evalCount = { 0 };
		ATN atn = buildParserAorB();
		ParserInterpreter parser = predParser(atn, new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext ctx, int r, int idx) {
				evalCount[0]++;
				return (idx & 1) == 0;
			}
		}, 1);
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		memo.resetForFrame(0);
		assertFalse(memo.eval(parser, indepOdd));
		assertTrue(memo.eval(parser, indep));
		int beforeDup = evalCount[0];
		memo.eval(parser, indep);
		assertTrue(evalCount[0] >= beforeDup);
		for (int i = 2; i < 20; i++) {
			memo.eval(parser, new SemanticContext.Predicate(0, i, false));
		}
		ParserRuleContext ctx = new ParserRuleContext();
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.NONE, ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(null, customIndep, ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, indep, ctx, null));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, indep, ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, dep, ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.and(indep, indep2), ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.and(indep, indepOdd), ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.or(indep, indepOdd), ctx, memo));
		assertFalse(ParserPredicateSupport.evalWithMemo(parser, SemanticContext.or(indepOdd, dep), ctx, memo));
		assertTrue(ParserPredicateSupport.evalWithMemo(parser, customIndep, ctx, memo));
		memo.clear();

		// PredDecisionTree redundant-branch collapse, split uniqueAlt, and leaf-true/internal-false branch
		assertEquals(1, PredDecisionTree.compile(new DFAState.PredPrediction[] { pp(indep, 1), pp(SemanticContext.NONE, 1) }).eval(parser, ctx, true));
		assertEquals(-1, PredDecisionTree.compile(new DFAState.PredPrediction[] { pp(SemanticContext.NONE, 1), pp(indep, 2) }).eval(parser, ctx, true));
		assertEquals(1, PredDecisionTree.compile(new DFAState.PredPrediction[] { pp(indep, 1), pp(indep2, 1) }).eval(parser, ctx, true));

		// Direct evalPredicatesFast & evalSemanticContext
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		DFAState.PredPrediction[] fastPreds = { pp(SemanticContext.NONE, 1), pp(indep, 2), pp(dep, 3) };
		assertEquals(1, sim.evalPredicatesFast(fastPreds, null, null, ctx, false, null));
		assertEquals(-1, sim.evalPredicatesFast(fastPreds, null, null, ctx, true, null));
		assertEquals(1, sim.evalSemanticContext(fastPreds, ctx, false).nextSetBit(0));
		assertEquals(2, sim.evalSemanticContext(fastPreds, ctx, true).cardinality());
		assertEquals(ATN.INVALID_ALT_NUMBER, sim.evalPredicatesFast(new DFAState.PredPrediction[] { pp(indepOdd, 1) }, null, null, ctx, false, null));

		// getPredsForAmbigAlts (including non-ambig alt 4, mixed NONE/pred, all-NONE) & getPredicatePredictions & predicateDFAState
		ATNConfigSet configs = new ATNConfigSet();
		configs.add(ATNConfig.create(atn.states.get(0), 1, PredictionContext.EMPTY_FULL, indep));
		configs.add(ATNConfig.create(atn.states.get(0), 2, PredictionContext.EMPTY_FULL, SemanticContext.NONE));
		configs.add(ATNConfig.create(atn.states.get(0), 4, PredictionContext.EMPTY_FULL, dep));
		BitSet ambig = new BitSet();
		ambig.set(1);
		ambig.set(2);
		ambig.set(3);
		SemanticContext[] perAlt = sim.getPredsForAmbigAlts(ambig, configs, 4);
		assertEquals(indep, perAlt[1]);
		assertSame(SemanticContext.NONE, perAlt[2]);
		assertSame(SemanticContext.NONE, perAlt[3]);
		assertSame(SemanticContext.NONE, perAlt[4]);
		assertNotNull(sim.getPredicatePredictions(ambig, perAlt));
		assertNotNull(sim.getPredicatePredictions(null, perAlt));
		assertNull(sim.getPredicatePredictions(ambig, new SemanticContext[] { null, SemanticContext.NONE, SemanticContext.NONE, SemanticContext.NONE }));
		configs.setConflictInfo(new ConflictInfo(ambig, true));
		assertNotNull(sim.predicateDFAState(new DFAState(atn.decisionToDFA[0], configs), configs, 4));
		ATNConfigSet plain = new ATNConfigSet();
		plain.add(ATNConfig.create(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		plain.setConflictInfo(new ConflictInfo(ambig, false));
		assertNull(sim.predicateDFAState(new DFAState(atn.decisionToDFA[0], plain), plain, 3));
	}

	@Test
	public void execDfaAndExecAtnPredicatedAcceptAndConflictFallback() {
		ATN atn = buildWideAorB();
		DFA dfa = atn.decisionToDFA[0];
		PredictionContextCache cache = new PredictionContextCache();
		RuleStopState stop = atn.ruleToStopState[0];
		DecisionState ds = atn.decisionToState.get(0);
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		BitSet alts = new BitSet();
		alts.set(1);
		alts.set(2);
		DFAState.PredPrediction[] dualPreds = { new DFAState.PredPrediction(p0, 1), new DFAState.PredPrediction(p1, 2) };

		// 1. Single-predicate accept in SLL vs LL mode (covers completeAccept !useContext && ctxSensitive && conflictInfo == null)
		ATNConfigSet singleCfg = cfgSet(cache, new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState predS0 = new DFAState(dfa, singleCfg.clone(true));
		predS0.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		predS0.predicates = new DFAState.PredPrediction[] { pp(p0, 1) };
		assertEquals(1, runPredExec(atn, dfa, predS0, ONLY_FIRST, false, false, false, PredictionMode.SLL, false, false, 1));
		assertEquals(1, runPredExec(atn, dfa, predS0, ONLY_FIRST, false, false, true, PredictionMode.LL, false, false, 1));
		// 2. Multi-pred exact accept (consumed input, all-false NVAE, single-true fast & subclass)
		ATNConfigSet exactCfgs = cfgSet(cache,
			ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL, p0),
			ATNConfig.create(stop, 2, PredictionContext.EMPTY_LOCAL, p1));
		DFAState exactAccept = predAcceptState(dfa, exactCfgs, alts, true, dualPreds);
		ATNConfigSet s0c = cfgSet(cache, ATNConfig.create(ds, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = new DFAState(dfa, s0c), mid = new DFAState(dfa, s0c);
		s0.setTarget(1, mid);
		mid.setTarget(1, exactAccept);
		dfa.s0.compareAndSet(null, s0);
		assertEquals(1, runPredExec(atn, dfa, s0, ALWAYS_TRUE, false, true, false, PredictionMode.LL_EXACT_AMBIG_DETECTION, false, false, 1, 1));
		try {
			runPredExec(atn, dfa, exactAccept, ALWAYS_FALSE, false, false, false, PredictionMode.LL, false, false, 1);
			fail();
		}
		catch (NoViableAltException expected) { assertNotNull(expected); }
		assertEquals(1, runPredExec(atn, dfa, exactAccept, ONLY_FIRST, false, false, false, PredictionMode.LL, false, false, 1));
		assertEquals(1, runPredExec(atn, dfa, exactAccept, ONLY_FIRST, true, false, false, PredictionMode.SLL, false, false, 1));
		// 3. Dipped inexact conflict + multi-pred (base & subclass, ONLY_FIRST & ALWAYS_TRUE)
		ATNConfig d1 = ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL, p0);
		d1.setOuterContextDepth(1);
		ATNConfig d2 = ATNConfig.create(stop, 2, PredictionContext.EMPTY_LOCAL, p1);
		d2.setOuterContextDepth(1);
		DFAState dipAccept = predAcceptState(dfa, cfgSet(cache, d1, d2), alts, false, dualPreds);
		for (boolean useSub : new boolean[] { false, true }) {
			for (StubRecognizers.SempredFn fn : new StubRecognizers.SempredFn[] { ONLY_FIRST, ALWAYS_TRUE }) {
				assertEquals(1, runPredExec(atn, dfa, dipAccept, fn, useSub, true, true, PredictionMode.LL, true, false, 1, 1));
			}
		}
		// execATN predicated accept paths (both true, single true, all false, non-base reportAmb=false, mid-hop dip retry)
		DFAState s0Exact = new DFAState(dfa, s0c);
		s0Exact.setTarget(1, exactAccept);
		for (StubRecognizers.SempredFn fn : new StubRecognizers.SempredFn[] { ALWAYS_TRUE, ONLY_FIRST }) {
			assertEquals(1, runPredExec(atn, dfa, s0Exact, fn, false, true, false, PredictionMode.SLL, false, true, 1));
		}
		try {
			runPredExec(atn, dfa, s0Exact, ALWAYS_FALSE, false, true, false, PredictionMode.SLL, false, true, 1);
			fail("Expected NoViableAltException when all predicates fail");
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected);
		}
		assertEquals(1, runPredExec(atn, dfa, s0Exact, ONLY_FIRST, true, false, false, PredictionMode.SLL, false, true, 1));
		DFAState s0Hop = new DFAState(dfa, s0c), midHop = new DFAState(dfa, s0c);
		s0Hop.setTarget(1, midHop);
		midHop.setTarget(1, dipAccept);
		for (boolean useSub : new boolean[] { false, true }) {
			if (ParserATNSimulator.class.desiredAssertionStatus()) {
				try {
					runPredExec(atn, dfa, s0Hop, ALWAYS_TRUE, useSub, !useSub, true, PredictionMode.LL, false, true, 1, 1);
					fail("Expected AssertionError when full-context retry enters computeReachSet from an accept s0full");
				}
				catch (AssertionError expected) {
					assertNotNull(expected);
				}
			}
			else {
				assertEquals(1, runPredExec(atn, dfa, s0Hop, ALWAYS_TRUE, useSub, !useSub, true, PredictionMode.LL, false, true, 1, 1));
			}
		}
		// 4. Real dual-predicate ATN warmup + reparse + addDFAState predicateDFAState + subclass single-alt
		ATN dual = buildDualPredA();
		ParserInterpreter pd = predParser(dual, ALWAYS_TRUE, 1);
		pd.removeErrorListeners();
		pd.addErrorListener(new DiagnosticErrorListener(true));
		ParserATNSimulator sd = baseSimNoLl1(pd, dual);
		sd.reportAmbiguities = true;
		sd.enable_global_context_dfa = true;
		sd.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		pd.setInterpreter(sd);
		assertNotNull(pd.parse(0));
		TestParserExecDfaAndFullContext.reparse(pd, sd);
		ATNConfigSet addCfgs = cfgSet(cache,
			ATNConfig.create(dual.ruleToStopState[0], 1, PredictionContext.EMPTY_FULL.getChild(5), p0),
			ATNConfig.create(dual.ruleToStopState[0], 2, PredictionContext.EMPTY_FULL.getChild(5), p1));
		addCfgs.setConflictInfo(new ConflictInfo(alts, true));
		DFAState added = sd.addDFAState(dual.decisionToDFA[0], addCfgs, cache);
		assertSame(added, sd.addDFAState(dual.decisionToDFA[0], addCfgs, cache));
		ParserInterpreter pdOne = predParser(dual, ONLY_FIRST, 1);
		assertNotNull(pdOne.parse(0));
		TestParserExecDfaAndFullContext.reparse(pdOne, null);
		ParserInterpreter pdNone = predParser(dual, ALWAYS_FALSE, 1);
		pdNone.removeErrorListeners();
		assertNotNull(pdNone.parse(0));
		assertEquals(1, pdNone.getNumberOfSyntaxErrors());
		ParserInterpreter pSub = predParser(dual, ONLY_FIRST, 1);
		pSub.removeErrorListeners();
		ParserATNSimulator subSim = new ParserATNSimulator(pSub, dual) { };
		subSim.reportAmbiguities = true;
		subSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		pSub.setInterpreter(subSim);
		assertNotNull(pSub.parse(0));
		TestParserExecDfaAndFullContext.reparse(pSub, subSim);
	}

	@Test
	public void tryFastSllEvaluatesContextIndependentAndFallsBackOnDependentPreds() {
		ATN atn = buildParserAorB();
		atn.ensureLl1Dense(1);
		final boolean[] pVals = { false, true };
		final int[] ctxDepCalls = { 0 };
		ParserInterpreter parser = predParser(atn, new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext ctx, int r, int idx) {
				if (idx < 2) return pVals[idx];
				ctxDepCalls[0]++;
				return true;
			}
		}, 1, 2);
		CommonTokenStream toks = (CommonTokenStream) parser.getInputStream();
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.SLL);
		DFA dfa = atn.decisionToDFA[0];
		DFAState start = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		DFAState accept = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		accept.setAcceptState(new AcceptStateInfo(1));
		start.setTarget(1, accept);
		dfa.s0.set(start);
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		accept.predicates = new DFAState.PredPrediction[] {
			pp(SemanticContext.and(p0, new SemanticContext.PrecedencePredicate(0)), 1),
			pp(SemanticContext.or(p0, p1), 2), pp(SemanticContext.NONE, 3)
		};
		assertEquals(2, sim.tryFastSll(toks, 0));
		pVals[0] = false;
		pVals[1] = false;
		accept.predicates = new DFAState.PredPrediction[] { pp(p0, 1), pp(p1, 2) };
		assertEquals(0, sim.tryFastSll(toks, 0));
		accept.predicates = new DFAState.PredPrediction[] { pp(p1, 1), pp(new SemanticContext.Predicate(0, 2, true), 2) };
		assertEquals(0, sim.tryFastSll(toks, 0));
		assertEquals(0, ctxDepCalls[0]);
		sim.setPredictionMode(PredictionMode.LL);
		accept.predicates = new DFAState.PredPrediction[] { pp(p0, 1), pp(p1, 2) };
		pVals[0] = false;
		pVals[1] = true;
		assertEquals(2, sim.tryFastSll(toks, 0));
		pVals[0] = true;
		assertEquals(0, sim.tryFastSll(toks, 0));
	}

	@Test
	public void handleNoViableAltPrecedenceFilterDumpDeadEndAndStopFiltering() {
		ATN atn = buildParserAorB();
		ParserInterpreter p = createParser(atn, vocabABC(), Collections.singletonList("s"), 3);
		p.removeErrorListeners();
		((CommonTokenStream) p.getInputStream()).fill();
		ParserATNSimulator sim = baseSimNoLl1(p, atn);
		DFA dfa = atn.decisionToDFA[0];
		PredictionContextCache cache = new PredictionContextCache();

		BasicState bs = new BasicState();
		bs.stateNumber = 50;
		atn.addState(bs);
		ATNConfigSet dead = cfgSet(cache, ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		try {
			sim.handleNoViableAlt(p.getInputStream(), 0, new SimulatorState(new ParserRuleContext(), new DFAState(dfa, dead), false, null));
			fail();
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected.getDeadEndConfigs());
		}

		RuleStopState stop = new RuleStopState();
		stop.stateNumber = 51;
		atn.addState(stop);
		PredictionContext ctx = PredictionContext.EMPTY_FULL;
		assertEquals(2, sim.handleNoViableAlt(p.getInputStream(), 0,
			new SimulatorState(new ParserRuleContext(), new DFAState(dfa, cfgSet(cache, ATNConfig.create(stop, 2, ctx))), false, null)));
		assertEquals(1, sim.handleNoViableAlt(p.getInputStream(), 0,
			new SimulatorState(new ParserRuleContext(), new DFAState(dfa, cfgSet(cache, ATNConfig.create(stop, 1, ctx), ATNConfig.create(stop, 2, ctx))), false, null)));

		ATNConfigSet multiPred = cfgSet(cache,
			ATNConfig.create(stop, 1, ctx, new SemanticContext.Predicate(0, 0, false)),
			ATNConfig.create(stop, 2, ctx, new SemanticContext.Predicate(0, 1, false)));
		for (StubRecognizers.SempredFn fn : new StubRecognizers.SempredFn[] { ONLY_FIRST, ALWAYS_FALSE }) {
			ParserInterpreter pm = predParser(atn, fn, 1);
			assertEquals(1, baseSimNoLl1(pm, atn).handleNoViableAlt(pm.getInputStream(), 0,
				new SimulatorState(new ParserRuleContext(), new DFAState(dfa, multiPred), false, null)));
		}

		p.enterRecursionRule(new ParserRuleContext(), 0, 0, 5);
		ATNConfig suppressed = ATNConfig.create(bs, 3, ctx);
		suppressed.setPrecedenceFilterSuppressed(true);
		ATNConfigSet precCfgs = cfgSet(cache,
			ATNConfig.create(bs, 1, ctx, new SemanticContext.PrecedencePredicate(5)),
			ATNConfig.create(bs, 2, ctx), ATNConfig.create(bs, 2, ctx.getChild(9)),
			ATNConfig.create(bs, 1, ctx, new SemanticContext.PrecedencePredicate(0)), suppressed);
		ATNConfigSet filtered = sim.applyPrecedenceFilter(precCfgs, p.getContext(), cache);
		boolean sawAlt3 = false, sawAlt2Same = false;
		for (ATNConfig c : filtered) {
			if (c.getAlt() == 3) sawAlt3 = true;
			if (c.getAlt() == 2 && c.getContext().equals(ctx)) sawAlt2Same = true;
		}
		assertTrue(sawAlt3 && !sawAlt2Same);
		ATNConfigSet failOnly = cfgSet(cache,
			ATNConfig.create(bs, 1, ctx, new SemanticContext.PrecedencePredicate(0)), ATNConfig.create(bs, 2, ctx));
		for (ATNConfig c : sim.applyPrecedenceFilter(failOnly, p.getContext(), cache)) assertNotEquals(1, c.getAlt());

		// Non-base filterStartPrecedence delegation
		ATN precAtn = TestParserExecDfaAndFullContext.buildPrecedenceStarAtn();
		ParserInterpreter pPrec = createParser(precAtn, vocabABC(), Collections.singletonList("e"), 1);
		pPrec.enterRecursionRule(new ParserRuleContext(), precAtn.ruleToStartState[0].stateNumber, 0, 0);
		assertNotNull(new ParserATNSimulator(pPrec, precAtn) { }.filterStartPrecedence(
			cfgSet(cache, ATNConfig.create(precAtn.ruleToStartState[0], 1, ctx)), pPrec.getContext(), cache));

		// removeAllConfigsNotInRuleStopState & configWithAltAtStopState
		ATNConfigSet mixed = cfgSet(cache, ATNConfig.create(bs, 1, ctx), ATNConfig.create(stop, 1, ctx), ATNConfig.create(stop, 2, ctx));
		for (ATNConfig c : sim.removeAllConfigsNotInRuleStopState(mixed, cache)) assertTrue(c.getState() instanceof RuleStopState);
		assertEquals(1, sim.removeAllConfigsNotInRuleStopState(cfgSet(cache, ATNConfig.create(stop, 1, ctx)), cache).size());
		assertEquals(0, sim.removeAllConfigsNotInRuleStopState(cfgSet(cache, ATNConfig.create(bs, 1, ctx)), cache).size());
		List<ATNConfig> list = Arrays.asList(ATNConfig.create(stop, 1, ctx), ATNConfig.create(bs, 2, ctx));
		assertTrue(sim.configWithAltAtStopState(list, 1));
		assertFalse(sim.configWithAltAtStopState(list, 2) || sim.configWithAltAtStopState(list, 3));

		// dumpDeadEndConfigs across noEdge, Atom, Set, NotSet
		BasicState atomSt = new BasicState();
		atomSt.stateNumber = 52;
		atn.addState(atomSt);
		atom(atomSt, bs, 1);
		BasicState setSt = new BasicState();
		setSt.stateNumber = 53;
		atn.addState(setSt);
		set(setSt, bs, 1, 2);
		BasicState notSetSt = new BasicState();
		notSetSt.stateNumber = 54;
		atn.addState(notSetSt);
		notSet(notSetSt, bs, IntervalSet.of(1));
		ATNConfigSet dumpSet = cfgSet(cache, ATNConfig.create(bs, 1, ctx), ATNConfig.create(atomSt, 1, ctx),
			ATNConfig.create(setSt, 1, ctx), ATNConfig.create(notSetSt, 1, ctx));
		NoViableAltException nvae = new NoViableAltException(p, p.getInputStream(), p.getInputStream().LT(1),
			p.getInputStream().LT(1), dumpSet, new ParserRuleContext());
		PrintStream oldErr = System.err;
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		System.setErr(new PrintStream(buf));
		try {
			sim.dumpDeadEndConfigs(nvae);
		}
		finally {
			System.setErr(oldErr);
		}
		assertTrue(buf.toString().contains("dead end configs"));
	}

	@Test
	public void conflictDetectorAndConflictInfoAllPaths() {
		PredictionContextCache cache = new PredictionContextCache();
		assertNull(new ConflictDetector().detect(new ATNConfigSet(), PredictionContextCache.UNCACHED));
		assertNull(ConflictDetector.detectOnce(new ATNConfigSet(), null));

		BitSet b1 = new BitSet();
		b1.set(1);
		b1.set(2);
		BitSet b2 = new BitSet();
		b2.set(1);
		b2.set(2);
		BitSet b3 = new BitSet();
		b3.set(1);
		ConflictInfo ci1 = new ConflictInfo(b1, true);
		assertTrue(ci1.equals(ci1) && ci1.equals(new ConflictInfo(b2, true)));
		assertFalse(ci1.equals("x") || ci1.equals(new ConflictInfo(b1, false)) || ci1.equals(new ConflictInfo(b3, true))
			|| ci1.equals(new ConflictInfo(null, true)) || new ConflictInfo(null, true).equals(ci1));

		BasicState s1 = new BasicState();
		s1.stateNumber = 11;
		BasicState s2 = new BasicState();
		s2.stateNumber = 12;
		PredictionContext cFull = PredictionContext.EMPTY_FULL;
		PredictionContext cA = cFull.getChild(10), cB = cFull.getChild(20), cC = cFull.getChild(30);
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);

		assertNull(ConflictDetector.detectOnce(cfgSet(cache, ATNConfig.create(s1, 1, cFull)), cache));
		ATNConfigSet exact = cfgSet(cache, ATNConfig.create(s1, 1, cFull), ATNConfig.create(s1, 2, cFull));
		assertTrue(ConflictDetector.detectOnce(exact, cache).isExact());
		exact.add(ATNConfig.create(s2, 1, cFull), cache);
		exact.add(ATNConfig.create(s2, 2, cFull), cache);
		assertNotNull(ConflictDetector.detectOnce(exact, cache));

		ATNConfig d1 = ATNConfig.create(s1, 1, cA);
		d1.setOuterContextDepth(1);
		assertFalse(ConflictDetector.detectOnce(cfgSet(cache, d1, ATNConfig.create(s1, 2, cA)), cache).isExact());
		ATNConfig dd1 = ATNConfig.create(s1, 1, cA);
		dd1.setOuterContextDepth(1);
		ATNConfig dd3 = ATNConfig.create(s2, 1, cA);
		dd3.setOuterContextDepth(1);
		ConflictDetector.detectOnce(cfgSet(cache, dd1, ATNConfig.create(s1, 2, cB), dd3, ATNConfig.create(s2, 2, cB)), cache);

		// Subsumed, sub < 0, equal non-identical ref, and hash-colliding contexts
		ConflictInfo subCi = ConflictDetector.detectOnce(cfgSet(cache, ATNConfig.create(s1, 1, cache.join(cA, cB)), ATNConfig.create(s1, 2, cA)), cache);
		assertNotNull(subCi);
		assertFalse(subCi.isExact());
		assertNull(ConflictDetector.detectOnce(cfgSet(cache,
			ATNConfig.create(s1, 1, new ArrayPredictionContext(new PredictionContext[] { cA, cB }, new int[] { 10, 20 })),
			ATNConfig.create(s1, 2, new ArrayPredictionContext(new PredictionContext[] { cA, cB }, new int[] { 10, 30 }))), cache));
		assertTrue(ConflictDetector.detectOnce(cfgSet(cache,
			ATNConfig.create(s1, 1, new SingletonPredictionContext(cFull, 10)),
			ATNConfig.create(s1, 2, new SingletonPredictionContext(cFull, 10))), cache).isExact());
		assertNull(ConflictDetector.detectOnce(cfgSet(cache,
			ATNConfig.create(s1, 1, new ArrayPredictionContext(new PredictionContext[] { cFull, cFull }, new int[] { 1, 2 }, 777)),
			ATNConfig.create(s1, 2, new ArrayPredictionContext(new PredictionContext[] { cFull, cFull }, new int[] { 1, 3 }, 777))), cache));

		assertNull(ConflictDetector.detectOnce(cfgSet(cache,
			ATNConfig.create(s1, 1, cFull), ATNConfig.create(s1, 2, cFull), ATNConfig.create(s2, 2, cFull)), cache));
		ConflictDetector.detectOnce(cfgSet(cache, ATNConfig.create(s1, 1, cFull), ATNConfig.create(s1, 2, cFull),
			ATNConfig.create(s1, 3, cFull), ATNConfig.create(s2, 1, cFull), ATNConfig.create(s2, 2, cFull)), cache);
		ConflictDetector.detectOnce(cfgSet(cache,
			ATNConfig.create(s1, 1, cA), ATNConfig.create(s2, 1, cA), ATNConfig.create(s2, 2, cA)), cache);
		assertNull(ConflictDetector.detectOnce(cfgSet(cache, ATNConfig.create(s1, 1, cA), ATNConfig.create(s1, 2, cB)), cache));

		ATNConfigSet multiSem = new ATNConfigSet();
		for (ATNState st : new ATNState[] { s1, s2 }) {
			PredictionContext cx = (st == s1) ? cB : cC;
			for (int alt = 1; alt <= 2; alt++) {
				multiSem.add(ATNConfig.create(st, alt, cA, p0), cache);
				multiSem.add(ATNConfig.create(st, alt, cx, p1), cache);
			}
		}
		assertNotNull(ConflictDetector.detectOnce(multiSem, cache));

		ATNConfigSet tripleSem = new ATNConfigSet();
		for (int alt = 1; alt <= 2; alt++) {
			tripleSem.add(ATNConfig.create(s1, alt, cA, p0), cache);
			tripleSem.add(ATNConfig.create(s1, alt, cB, p1), cache);
			tripleSem.add(ATNConfig.create(s1, alt, cC, p2), cache);
		}
		assertNotNull(ConflictDetector.detectOnce(tripleSem, cache));
	}
}
