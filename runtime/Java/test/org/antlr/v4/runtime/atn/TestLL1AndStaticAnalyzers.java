/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.AbstractMap;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.precPred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.wild;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.newInstance;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.setField;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.arr;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.expectThrows;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.ps;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.rs;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.sc;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link ATN} core APIs, {@link ConcurrentIntIntMapView},
 * {@link LL1Analyzer}, {@link StaticLL1Analyzer}, {@link PrecedenceLL1Analyzer},
 * {@link LexerAcyclicRuleAnalyzer}, {@link LexerStaticFastPathAnalyzer}, and
 * analyzer-adjacent {@link PredictionMode}, {@link ATNConfig},
 * {@link ATNConfigSet}, {@link ConflictDetector}, and {@link ParseInfo} paths.
 */
public class TestLL1AndStaticAnalyzers {

	private static final class NullLabelTransition extends Transition {
		NullLabelTransition(ATNState target) { super(target); }
		@Override public int getSerializationType() { return 0; }
		@Override public boolean matches(int sym, int min, int max) { return false; }
	}

	static final class CustomKeyConfigSet extends ATNConfigSet {
		@Override protected long getKey(ATNConfig e) { return e.getAlt() == 9 ? 99L : 1L; }
	}

	static final class NullSemConfig extends ATNConfig {
		NullSemConfig(ATNState state, int alt, PredictionContext context) { super(state, alt, context); }
		@Override public SemanticContext getSemanticContext() { return null; }
		@Override public LexerActionExecutor getLexerActionExecutor() {
			return new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		}
	}

	static ATN buildSimplePrecLoop(int maxTok, int prec, boolean addNullBlockedPred) {
		AtnBuilder b = AtnBuilder.parser(maxTok);
		RuleStartState r0 = b.precRule(0);
		StarLoopEntryState loop = b.add(new StarLoopEntryState(), 0);
		loop.precedenceRuleDecision = true;
		BasicState gate = b.basic(0), op = b.basic(0);
		LoopEndState end = b.add(new LoopEndState(), 0);
		atom(r0, loop, 1);
		eps(loop, gate);
		eps(loop, end);
		if (addNullBlockedPred) {
			precPred(gate, op, 1).target = null; // blocked at p=2 -> appendBlockedRoot(null)
		}
		precPred(gate, op, prec);
		atom(op, loop, 2);
		eps(end, r0.stopState);
		b.atn.defineDecisionState(loop);
		return b.build();
	}

	@Test
	public void atnCoreDecisionsModesClearDfaNextTokensAndLl1MapView() throws Exception {
		ATN atn = new ATN(ATNType.PARSER, 10);
		assertEquals(ATNType.PARSER, atn.grammarType);
		assertEquals(10, atn.maxTokenType);
		assertEquals(0, atn.getNumberOfDecisions());
		assertNull(atn.getDecisionState(0));

		BasicState s = new BasicState(), s2 = new BasicState();
		atn.addState(s);
		atn.addState(null);
		atn.addState(s2);
		assertEquals(0, s.stateNumber);
		assertSame(atn, s.atn);
		atn.removeState(s2);
		assertNull(atn.states.get(s2.stateNumber));

		BasicBlockStartState dec = new BasicBlockStartState();
		atn.addState(dec);
		assertEquals(0, atn.defineDecisionState(dec));
		assertSame(dec, atn.getDecisionState(0));
		assertEquals(1, atn.getDecisionToDFA().length);

		ATN lexAtn = new ATN(ATNType.LEXER, 1);
		TokensStartState m = new TokensStartState();
		lexAtn.addState(m);
		lexAtn.defineMode("DEFAULT_MODE", m);
		assertSame(m, lexAtn.modeNameToStartState.get("DEFAULT_MODE"));
		lexAtn.clearDFA();
		assertEquals(0, lexAtn.getContextCacheSize());
		assertNotNull(lexAtn.getCachedContext(PredictionContext.EMPTY_FULL.getChild(1)));
		assertTrue(lexAtn.getContextCacheSize() >= 0);
		lexAtn.setHasUnicodeSMPTransitions(true);
		assertTrue(lexAtn.hasUnicodeSMPTransitions());
		lexAtn.setHasUnicodeSMPTransitions(false);
		assertFalse(lexAtn.hasUnicodeSMPTransitions());

		ATN pAtn = ATNTestHelpers.buildParserAorB();
		pAtn.decisionToDFA[0] = null;
		pAtn.clearDFA();
		assertNotNull(pAtn.decisionToDFA[0]);
		pAtn.decisionToDFA = new DFA[0];
		pAtn.clearDFA();
		assertEquals(pAtn.decisionToState.size(), pAtn.decisionToDFA.length);

		ATN lAtn = ATNTestHelpers.buildLexerMatchA();
		lAtn.modeToDFA[0] = null;
		lAtn.clearDFA();
		assertNotNull(lAtn.modeToDFA[0]);
		lAtn.modeToDFA = new DFA[0];
		lAtn.clearDFA();
		assertEquals(lAtn.modeToStartState.size(), lAtn.modeToDFA.length);

		final ATN ab = ATNTestHelpers.buildParserAB();
		ATNState start = ab.ruleToStartState[0];
		IntervalSet next = ab.nextTokens(start);
		assertTrue(next.contains(1) && next == ab.nextTokens(start));
		assertTrue(ab.nextTokens(start, PredictionContext.EMPTY_LOCAL).contains(1));
		IntervalSet exp = ab.getExpectedTokens(start.stateNumber, null);
		assertTrue(exp.contains(1) && !exp.contains(Token.EPSILON));
		assertTrue(ab.getExpectedTokens(start.transition(0).target.stateNumber, null).contains(2));
		RuleStopState stop = ab.ruleToStopState[0];
		assertTrue(ab.nextTokens(stop, PredictionContext.EMPTY_LOCAL).contains(Token.EPSILON));
		assertTrue(ab.getExpectedTokens(stop.stateNumber, null).contains(Token.EOF));
		for (final int bad : rs(-1, 999)) {
			expectThrows(IllegalArgumentException.class, () -> ab.getExpectedTokens(bad, null));
		}

		AtnBuilder bp = AtnBuilder.parser(1);
		bp.block(0);
		ProfilingATNSimulator prof = new ProfilingATNSimulator(ATNTestHelpers.createParser(bp.buildRaw(), 1));
		prof.decisions[0].LL_Fallback = 3;
		assertEquals(Collections.singletonList(0), new ParseInfo(prof).getLLDecisions());

		// ConcurrentIntIntMapView entry/iterator contracts and 8-thread contention
		final ConcurrentIntIntMapView view = new ConcurrentIntIntMapView(new ATN(ATNType.PARSER, 8));
		assertNull(view.get(99));
		view.put(1, 2);
		view.clear();
		assertTrue(view.isEmpty() && view.entrySet().isEmpty());
		view.put(3, 4);
		assertFalse(view.remove(99, 1) || view.remove(3, 99));
		expectThrows(NullPointerException.class, () -> view.replace(3, null, 5));
		Set<Map.Entry<Integer, Integer>> es = view.entrySet();
		assertFalse(es.contains("not-entry")
			|| es.contains(new AbstractMap.SimpleEntry<String, Integer>("x", 1))
			|| es.contains(new AbstractMap.SimpleEntry<Integer, Integer>(3, 99))
			|| es.remove("not-entry")
			|| es.remove(new AbstractMap.SimpleEntry<Integer, String>(3, "x")));
		final Iterator<Map.Entry<Integer, Integer>> it = es.iterator();
		expectThrows(IllegalStateException.class, () -> it.remove());
		final Map.Entry<Integer, Integer> entry = it.next();
		assertEquals("3=4", entry.toString());
		assertTrue(entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(3, 4)));
		assertFalse(entry.equals("x")
			|| entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(3, 5))
			|| entry.equals(new AbstractMap.SimpleEntry<Integer, Integer>(9, 4)));
		expectThrows(NullPointerException.class, () -> entry.setValue(null));
		assertFalse(it.hasNext());
		expectThrows(NoSuchElementException.class, () -> it.next());

		ATN racedAtn = new ATN(ATNType.PARSER, 16);
		racedAtn.ensureLl1Dense(4);
		final ConcurrentIntIntMapView raced = new ConcurrentIntIntMapView(racedAtn);
		assertFalse(raced.replace(1, 0, 2));
		raced.put(5, 6);
		assertEquals(Integer.valueOf(6), raced.replace(5, 6));
		ExecutorService pool = Executors.newFixedThreadPool(8);
		final AtomicInteger ops = new AtomicInteger();
		java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<java.util.concurrent.Future<?>>(8);
		boolean terminated = false;
		try {
			for (int t = 0; t < 8; t++) {
				futures.add(pool.submit(() -> {
					for (int i = 0; i < 2000; i++) {
						raced.put(1, 7);
						raced.put(1, 7);
						raced.putIfAbsent(2, 8);
						raced.remove(2);
						raced.put(2, 8);
						raced.remove(2, 8);
						raced.put(3, 9);
						raced.replace(3, 9, 9);
						raced.replace(3, 10);
						ops.incrementAndGet();
					}
				}));
			}
			for (java.util.concurrent.Future<?> f : futures) {
				f.get(30, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
			try {
				terminated = pool.awaitTermination(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", terminated);
		assertEquals(8 * 2000, ops.get());
	}

	@Test
	public void ll1AnalyzerTransitionsBusyPredicatePoliciesAndLegacySubclass() {
		ATN aorB = ATNTestHelpers.buildParserAorB();
		LL1Analyzer aorBAn = new LL1Analyzer(aorB);
		ATNState aorBStart = aorB.ruleToStartState[0];
		assertTrue(aorBAn.LOOK(aorBStart, PredictionContext.EMPTY_LOCAL).contains(1));
		assertTrue(aorBAn.LOOK(aorBStart, PredictionContext.EMPTY_FULL).contains(2));
		assertNotNull(aorBAn.LOOK(aorBStart, aorB.ruleToStopState[0], PredictionContext.EMPTY_LOCAL));
		assertNull(aorBAn.getDecisionLookahead(null));

		AtnBuilder b = AtnBuilder.parser(10);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0), directPredBlk = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0), predAlt = b.basic(0), afterPredAlt = b.basic(0);
		eps(blk, a1);
		eps(blk, a2);
		eps(blk, predAlt);
		atom(a1, blk.endState, 1);
		atom(a2, blk.endState, 2);
		pred(predAlt, afterPredAlt, 0, 0, false);
		atom(afterPredAlt, blk.endState, 3);
		pred(directPredBlk, directPredBlk.endState, 0, 0, false);

		BasicState wildMid = b.basic(0), notSetS = b.basic(0), rangeS = b.basic(0), loopS = b.basic(0);
		BasicState nullLblMid = b.basic(0), nullLblEnd = b.basic(0);
		pred(r0, wildMid, 0, 0, false);
		wild(wildMid, r0.stopState);
		notSet(notSetS, r0.stopState, IntervalSet.of(1));
		range(rangeS, r0.stopState, 2, 5);
		eps(loopS, loopS);
		eps(nullLblMid, nullLblEnd);
		nullLblMid.addTransition(new NullLabelTransition(nullLblEnd));
		pred(nullLblMid, nullLblEnd, 0, 0, false);
		eps(nullLblEnd, r0.stopState);

		ATN atn = b.buildRaw();
		LL1Analyzer an = new LL1Analyzer(atn);
		IntervalSet[] decLook = an.getDecisionLookahead(blk);
		assertTrue(decLook[0].contains(1) && decLook[1].contains(2) && decLook[2] == null);
		assertNull(an.getDecisionLookahead(directPredBlk)[0]);
		assertTrue(an.LOOK(r0, PredictionContext.EMPTY_LOCAL).contains(Token.MIN_USER_TOKEN_TYPE));
		IntervalSet nsLook = an.LOOK(notSetS, PredictionContext.EMPTY_LOCAL);
		assertTrue(!nsLook.contains(1) && nsLook.contains(2));
		IntervalSet rngLook = an.LOOK(rangeS, PredictionContext.EMPTY_LOCAL);
		assertTrue(rngLook.contains(2) && rngLook.contains(5) && !rngLook.contains(6));

		LL1Analyzer anonSub = new LL1Analyzer(atn) { };
		assertEquals(rngLook, anonSub.LOOK(rangeS, PredictionContext.EMPTY_LOCAL));
		assertNotNull(anonSub.LOOK(nullLblMid, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.OPAQUE, false));
		assertNotNull(anonSub.LOOK(nullLblMid, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, true));
		assertNotNull(anonSub.LOOK(r0.stopState, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false));

		IntervalSet busyLook = new IntervalSet(), withEof = new IntervalSet(), noEof = new IntervalSet();
		an._LOOK(loopS, null, PredictionContext.EMPTY_LOCAL, busyLook, new HashSet<ATNConfig>(), new BitSet(), true, false);
		assertTrue(busyLook.isNil());
		an._LOOK(r0.stopState, null, PredictionContext.EMPTY_FULL, withEof, new HashSet<ATNConfig>(), new BitSet(), true, true);
		an._LOOK(r0.stopState, null, PredictionContext.EMPTY_FULL, noEof, new HashSet<ATNConfig>(), new BitSet(), true, false);
		an._LOOK(r0.stopState, null, PredictionContext.EMPTY_LOCAL, new IntervalSet(), new HashSet<ATNConfig>(), new BitSet(), true, true);
		an._LOOK(r0.stopState, null, PredictionContext.EMPTY_FULL.getChild(r0.stopState.stateNumber),
			new IntervalSet(), new HashSet<ATNConfig>(), new BitSet(), true, true);
		assertTrue(withEof.contains(Token.EOF) && !noEof.contains(Token.EOF));

		// PredicatePolicy matrix + custom AbstractPredicateTransition + null NPE
		AtnBuilder bp = AtnBuilder.parser(6);
		final RuleStartState p0 = bp.rule(0);
		RuleStartState p1 = bp.rule(1);
		BasicState afterCall = bp.basic(0), d0Pred = bp.basic(0), r1Ctx = bp.basic(1), r1Ind = bp.basic(1), r1Prec = bp.basic(1);
		call(p0, p1, 0, afterCall);
		atom(afterCall, p0.stopState, 3);
		pred(p0, d0Pred, 0, 0, true);
		atom(d0Pred, p0.stopState, 4);
		pred(p1, r1Ctx, 1, 0, true);
		atom(r1Ctx, p1.stopState, 1);
		pred(p1, r1Ind, 1, 1, false);
		atom(r1Ind, p1.stopState, 2);
		precPred(p1, r1Prec, 1);
		atom(r1Prec, p1.stopState, 5);
		final LL1Analyzer pan = new LL1Analyzer(bp.buildRaw());

		IntervalSet opaque = pan.LOOK(p0, p0.stopState, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.OPAQUE);
		assertTrue(opaque.contains(LL1Analyzer.HIT_PRED) && !opaque.contains(1) && !opaque.contains(4));
		IntervalSet seeAll = pan.LOOK(p0, p0.stopState, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL);
		assertTrue(seeAll.contains(1) && seeAll.contains(2) && seeAll.contains(4) && seeAll.contains(5) && !seeAll.contains(LL1Analyzer.HIT_PRED));
		IntervalSet dropped = pan.LOOK(p0, p0.stopState, PredictionContext.EMPTY_LOCAL,
			LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false);
		assertTrue(dropped.contains(1) && dropped.contains(5) && !dropped.contains(2) && !dropped.contains(4) && dropped.contains(LL1Analyzer.HIT_PRED));
		expectThrows(NullPointerException.class,
			() -> pan.LOOK(p0, p0.stopState, PredictionContext.EMPTY_LOCAL, null));
		AbstractPredicateTransition customPred = new AbstractPredicateTransition(afterCall) {
			@Override public int getSerializationType() { return 0; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		};
		assertFalse(LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS.shouldSeeThrough(customPred, true));

		// lookBusy depth -1 vs 0 AND depth -1 vs +1 isolation
		AtnBuilder bi = AtnBuilder.parser(4);
		RuleStartState aStart = bi.rule(0);
		BasicState shared = bi.basic(0), afterPred = bi.basic(0);
		eps(aStart, aStart.stopState);
		eps(aStart.stopState, shared);
		eps(aStart, shared);
		pred(shared, afterPred, 0, 0, true);
		atom(afterPred, aStart.stopState, 1);
		IntervalSet iso = new LL1Analyzer(bi.buildRaw()).LOOK(aStart, null, PredictionContext.EMPTY_LOCAL,
			LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false);
		assertTrue(iso.contains(1) && iso.contains(LL1Analyzer.HIT_PRED));

		AtnBuilder bd = AtnBuilder.parser(4);
		RuleStartState rS = bd.rule(0), subS = bd.rule(1);
		BasicState callA = bd.basic(0), followA = bd.basic(0), afterRPred = bd.basic(0);
		eps(rS, rS.stopState);
		eps(rS.stopState, callA);
		eps(rS, callA);
		call(callA, subS, 0, followA);
		eps(subS, subS.stopState);
		pred(followA, afterRPred, 0, 0, true);
		atom(afterRPred, rS.stopState, 2);
		IntervalSet d3 = new LL1Analyzer(bd.buildRaw()).LOOK(rS, null, PredictionContext.EMPTY_LOCAL,
			LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false);
		assertTrue(d3.contains(2) && d3.contains(LL1Analyzer.HIT_PRED));

		// Legacy 8-arg _LOOK subclass dispatch
		AtnBuilder bl = AtnBuilder.parser(4);
		RuleStartState lr0 = bl.rule(0), lr1 = bl.rule(1);
		BasicState lCall = bl.basic(0), lAfter = bl.basic(0);
		eps(lr0, lCall);
		call(lCall, lr1, 0, lAfter);
		atom(lAfter, lr0.stopState, 2);
		eps(lr1, lr1.stopState);
		final int[] legacyFrames = new int[1];
		LL1Analyzer legacySub = new LL1Analyzer(bl.buildRaw()) {
			@Override
			protected void _LOOK(ATNState s, ATNState stopState, PredictionContext ctx, IntervalSet look,
								 Set<ATNConfig> lookBusy, BitSet calledRuleStack, boolean seeThruPreds, boolean addEOF) {
				legacyFrames[0]++;
				super._LOOK(s, stopState, ctx, look, lookBusy, calledRuleStack, seeThruPreds, addEOF);
			}
		};
		assertTrue(legacySub.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, false).contains(2));
		assertTrue(legacyFrames[0] > 2);
		assertTrue(legacySub.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false).contains(2));
		assertFalse(legacySub.LOOK(lr0.stopState, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.OPAQUE, false).contains(Token.EOF));
		assertTrue(legacySub.LOOK(lr0.stopState, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.OPAQUE, true).contains(Token.EOF));
		int before = legacyFrames[0];
		legacySub._LOOK(lr0, lr0.stopState, PredictionContext.EMPTY_LOCAL, new IntervalSet(),
			new HashSet<ATNConfig>(), new BitSet(), LL1Analyzer.PredicatePolicy.OPAQUE, false);
		assertTrue(legacyFrames[0] > before);
	}

	static ATNConfigSet cfgSet(ATNConfig... cfgs) {
		ATNConfigSet set = new ATNConfigSet(Math.max(4, cfgs.length));
		for (ATNConfig c : cfgs) {
			set.add(c);
		}
		return set;
	}
}
