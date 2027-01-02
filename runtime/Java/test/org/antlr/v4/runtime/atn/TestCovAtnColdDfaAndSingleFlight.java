/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.dfa.AbstractEdgeMap;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted branch, BMP split-point, epoch-publication, and deterministic
 * concurrency coverage suite for {@link ColdDfaSupport} and
 * {@link ColdEdgeSingleFlight}.
 */
public class TestCovAtnColdDfaAndSingleFlight {

	private static boolean recordHungAndInterrupt(Thread t) {
		boolean hung = t.isAlive();
		if (hung) {
			t.interrupt();
			try {
				t.join(5_000L);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		return hung;
	}

	private static void freezeAtn(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
	}

	private static DFAState stateWith(DFA dfa, boolean readOnly, ATNConfig... configs) {
		ATNConfigSet set = new ATNConfigSet();
		for (ATNConfig c : configs) {
			set.add(c);
		}
		if (readOnly) {
			set = set.clone(true);
		}
		return new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), set);
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testPublishStartStatesSingleFlightEligibilityAndContextStates() {
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState r0 = pb.rule(0);
		StarLoopEntryState precDec = new StarLoopEntryState();
		precDec.ruleIndex = 0;
		precDec.precedenceRuleDecision = true;
		BasicState lb = pb.basic(0);
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		StarLoopbackState back = new StarLoopbackState();
		back.ruleIndex = 0;
		precDec.loopBackState = back;
		le.loopBackState = back;
		pb.atn.addState(precDec);
		pb.atn.addState(le);
		pb.atn.addState(back);
		pb.atn.defineDecisionState(precDec);
		ATNTestHelpers.eps(r0, precDec);
		ATNTestHelpers.eps(precDec, lb);
		ATNTestHelpers.atom(lb, back, 1);
		ATNTestHelpers.eps(precDec, le);
		ATNTestHelpers.eps(le, r0.stopState);
		ATNTestHelpers.eps(back, precDec);
		ATN pAtn = pb.build();
		freezeAtn(pAtn);

		DFA dfa = pAtn.decisionToDFA[0];
		DFAState sA = stateWith(dfa, true, ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sB = stateWith(dfa, true, ATNConfig.create(lb, 1, PredictionContext.EMPTY_LOCAL));
		int ep = dfa.getClearEpoch();

		// publishStartState: stale epoch -> returns next without publishing; CAS win; CAS loss -> returns existing
		assertSame(sA, ColdDfaSupport.publishStartState(dfa, false, sA, ep + 1));
		assertSame(sA, ColdDfaSupport.publishStartState(dfa, true, sA, ep + 1));
		DFA nonPrecDfa = new DFA(r0, 0);
		int npEp = nonPrecDfa.getClearEpoch();
		assertSame(sA, ColdDfaSupport.publishStartState(nonPrecDfa, false, sA, npEp));
		assertSame(sA, nonPrecDfa.s0.get());
		assertSame(sA, ColdDfaSupport.publishStartState(nonPrecDfa, false, sB, npEp)); // CAS fails -> returns existing sA!
		assertSame(sA, ColdDfaSupport.publishStartState(nonPrecDfa, true, sA, npEp));
		assertSame(sA, nonPrecDfa.s0full.get());

		// publishPrecedenceStartState: negative prec, null synth, stale epoch, wrong synth, fresh install, duplicate no-op
		DFAState synth = dfa.s0.get();
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, -1, sA, ep, synth);
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, 1, sA, ep, null);
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, 1, sA, ep + 1, synth);
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, 1, sA, ep, sB); // wrong expectedSynth
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, 1, sA, ep, synth);
		assertSame(sA, synth.getTarget(1));
		ColdDfaSupport.publishPrecedenceStartState(dfa, false, 1, sA, ep, synth); // already == next no-op
		DFAState synthFull = dfa.s0full.get();
		ColdDfaSupport.publishPrecedenceStartState(dfa, true, 2, sB, ep, synthFull);
		assertSame(sB, synthFull.getTarget(2));

		// canSingleFlightSll: every individual flag toggled
		CommonTokenStream ts = TestF20FlatParserDfaTable.tokensOf(1);
		Parser parser = TestF20FlatParserDfaTable.dummyParser(pAtn, ts);
		ParserATNSimulator sim = new ParserATNSimulator(parser, pAtn);
		assertTrue(ColdDfaSupport.canSingleFlightSll(sim));
		sim.optimize_tail_calls = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(sim));
		sim.optimize_tail_calls = true;
		sim.tail_call_preserves_sll = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(sim));
		sim.tail_call_preserves_sll = true;
		sim.optimize_unique_closure = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(sim));
		sim.optimize_unique_closure = true;
		sim.optimize_hidden_conflicted_configs = true;
		assertFalse(ColdDfaSupport.canSingleFlightSll(sim));
		sim.optimize_hidden_conflicted_configs = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(new ParserATNSimulator(parser, pAtn) { }));

		// tryEnterParserStartSingleFlight & completeIfEpoch
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		// Activate multi-thread mode from a helper thread so enterOrJoin returns InFlight!
		sf.enterOrJoin(nonPrecDfa, null, -1, npEp); // records main tid
		Thread activator = new Thread(new Runnable() {
			@Override public void run() {
				Object tok = sf.enterOrJoin(nonPrecDfa, null, -2, npEp);
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) tok, null);
				}
			}
		});
		activator.start();
		try {
			activator.join(15_000L);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		assertTrue(sf.isMultiThreadActive());

		// precDfa with null parser -> sfSym == MIN_VALUE -> null
		assertNull(ColdDfaSupport.tryEnterParserStartSingleFlight(new ParserATNSimulator(null, pAtn), sf, dfa, true, 1, ep, synth));
		// precDfa with raced target already in synth -> returns raced sA & completes flight!
		assertSame(sA, ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, dfa, true, 1, ep, synth));
		// non-prec with raced s0 already installed -> returns sA & completes flight!
		assertSame(sA, ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, nonPrecDfa, false, -1, npEp, null));
		// non-prec with s0 == null -> returns InFlight leader handle, complete with stale epoch vs valid epoch
		nonPrecDfa.s0.set(null);
		Object tok = ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, nonPrecDfa, false, -1, npEp, null);
		assertTrue(tok instanceof ColdEdgeSingleFlight.InFlight);
		ColdDfaSupport.completeIfEpoch(sf, (ColdEdgeSingleFlight.InFlight) tok, nonPrecDfa, npEp + 1, sA);

		// addDFAContextState: base sim (pooled retainedContextConfigs null & reused), subclass sim, and EMPTY_FULL_STATE_KEY
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet cfgSet = new ATNConfigSet();
		cfgSet.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState ctx1 = ColdDfaSupport.addDFAContextState(sim, nonPrecDfa, cfgSet, 0, cache);
		assertNotNull(ctx1);
		DFAState ctx2 = ColdDfaSupport.addDFAContextState(sim, nonPrecDfa, cfgSet, 0, cache); // reuses pooled scratch
		assertNotNull(ctx2);
		ParserATNSimulator subSim = new ParserATNSimulator(parser, pAtn) { };
		assertNotNull(ColdDfaSupport.addDFAContextState(subSim, nonPrecDfa, cfgSet, 0, cache));
		ATNConfigSet outerSet = new ATNConfigSet();
		outerSet.add(ATNConfig.create(r0, 1, PredictionContext.EMPTY_FULL));
		DFAState outermost = ColdDfaSupport.addDFAContextState(sim, nonPrecDfa, outerSet, PredictionContext.EMPTY_FULL_STATE_KEY, cache);
		assertTrue(outermost.configs.isOutermostConfigSet());
	}

	@Test
	public void testLexerPredFreeLineFreeStaticEofAndBmpNonAsciiSelfLoop() {
		// 1. Lexer mode pred-free & line-free negative cases:
		ATN pAtn = ATNTestHelpers.AtnBuilder.parser(4).build();
		assertFalse(ColdDfaSupport.computeLexerModePredFree(pAtn, 0));
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(pAtn));

		ATN emptyLex = new ATN(ATNType.LEXER, 4);
		assertFalse(ColdDfaSupport.computeLexerModePredFree(emptyLex, -1));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(emptyLex, 0));
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(emptyLex));

		ATN bigTokLex = new ATN(ATNType.LEXER, 2000);
		TokensStartState bts = new TokensStartState();
		bigTokLex.addState(bts);
		bigTokLex.modeToStartState.add(bts);
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(bigTokLex));

		// Mode with null start, predicate transition, bad action index, custom action, and RuleTransition followState
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(8)
			.lexerActions(LexerSkipAction.INSTANCE, new LexerCustomAction(0, 0));
		TokensStartState m0 = lb.mode("CLEAN");
		RuleStartState rClean = lb.lexerRule(0, 1);
		RuleStartState rFrag = lb.lexerRule(1, 0);
		BasicState afterCall = lb.basic(0);
		ATNTestHelpers.eps(m0, rClean);
		rClean.addTransition(new RuleTransition(rFrag, 1, 0, afterCall));
		ATNTestHelpers.atom(rFrag, rFrag.stopState, 'a');
		ATNTestHelpers.action(afterCall, rClean.stopState, 0, 0, false); // LexerSkipAction (not pos-dep)

		TokensStartState m1 = lb.mode("PRED");
		RuleStartState rPred = lb.lexerRule(2, 2);
		ATNTestHelpers.eps(m1, rPred);
		rPred.addTransition(new PredicateTransition(rPred.stopState, 2, 0, false));

		TokensStartState m2 = lb.mode("POS_ACT");
		RuleStartState rAct = lb.lexerRule(3, 3);
		ATNTestHelpers.eps(m2, rAct);
		ATNTestHelpers.action(rAct, rAct.stopState, 3, 1, false); // LexerCustomAction (pos-dep!)

		TokensStartState m3 = lb.mode("BAD_ACT");
		RuleStartState rBadAct = lb.lexerRule(4, 4);
		ATNTestHelpers.eps(m3, rBadAct);
		ATNTestHelpers.action(rBadAct, rBadAct.stopState, 4, 99, false); // out of bounds actionIndex!

		ATN lexAtn = lb.build();
		freezeAtn(lexAtn);
		assertTrue(ColdDfaSupport.computeLexerModePredFree(lexAtn, 0));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lexAtn, 1));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lexAtn, 2));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lexAtn, 3));
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn));

		// canSingleFlightLexer: non-fast sim, !optimize_tail_calls, pred mode vs clean mode
		LexerATNSimulator fastLex = new LexerATNSimulator(lexAtn);
		assertTrue(ColdDfaSupport.canSingleFlightLexer(fastLex, 0));
		assertFalse(ColdDfaSupport.canSingleFlightLexer(fastLex, 1));
		fastLex.optimize_tail_calls = false;
		assertFalse(ColdDfaSupport.canSingleFlightLexer(fastLex, 0));
		fastLex.optimize_tail_calls = true;
		LexerATNSimulator slowLex = new LexerATNSimulator(lexAtn) {
			@Override protected DFAState getExistingTargetState(DFAState s, int t) {
				return super.getExistingTargetState(s, t);
			}
		};
		assertFalse(ColdDfaSupport.canSingleFlightLexer(slowLex, 0));

		// 2. isStaticEofError & isBmpNonAsciiSelfLoop + collectBmpSplitPoints all transition kinds!
		ATNTestHelpers.AtnBuilder bmpB = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState bmpM = bmpB.mode("BMP");
		RuleStartState rBmp = bmpB.lexerRule(0, 1);
		StarLoopEntryState loop = bmpB.starLoop(0);
		ATNTestHelpers.eps(bmpM, rBmp);
		ATNTestHelpers.eps(rBmp, loop);
		StarBlockStartState blk = (StarBlockStartState) loop.transition(0).target;
		ATNTestHelpers.notSet(blk, blk.endState, IntervalSet.of('\n')); // matches all BMP non-ASCII!
		ATNTestHelpers.eps(loop.transition(1).target, rBmp.stopState);

		// Extra states with ATOM, RANGE, SET (incl. SMP > 0xFFFF), WILDCARD, PREDICATE, and >128 split points
		BasicState sAtom = bmpB.basic(0);
		ATNTestHelpers.atom(sAtom, sAtom, '\u00E9');
		BasicState sRange = bmpB.basic(0);
		ATNTestHelpers.range(sRange, sRange, 100, 0x10050);
		BasicState sSet = bmpB.basic(0);
		IntervalSet mixedSet = IntervalSet.of(10, 20);
		mixedSet.add(200, 210);
		mixedSet.add(0x10100, 0x10200);
		ATNTestHelpers.set(sSet, sSet, mixedSet);
		BasicState sWild = bmpB.basic(0);
		sWild.addTransition(new WildcardTransition(sWild));
		BasicState sPred = bmpB.basic(0);
		sPred.addTransition(new PredicateTransition(sPred, 0, 0, false));
		BasicState sEof = bmpB.basic(0);
		ATNTestHelpers.atom(sEof, sEof, IntStream.EOF);
		BasicState sManyPts = bmpB.basic(0);
		IntervalSet manySet = new IntervalSet();
		for (int c = 200; c < 600; c += 3) {
			manySet.add(c); // > 128 split points!
		}
		ATNTestHelpers.set(sManyPts, sManyPts, manySet);

		ATN bmpAtn = bmpB.build();
		freezeAtn(bmpAtn);
		// Keep sPred unfrozen with noNonEpsilonOptimizedTransitions == false so isStaticEofError inspects PREDICATE cleanly
		sPred.noNonEpsilonOptimizedTransitions = false;
		// Also build an unfrozen state with a single PredicateTransition to exercise frozen == null lookup path
		BasicState sPredUnfrozen = new BasicState();
		sPredUnfrozen.stateNumber = 999;
		sPredUnfrozen.addOptimizedTransition(new PredicateTransition(sPredUnfrozen, 0, 0, false));
		DFA bmpDfa = bmpAtn.modeToDFA[0];

		// isStaticEofError checks
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, false, ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true)));
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true,
			ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)))));
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true, ATNConfig.create(sPred, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true, ATNConfig.create(sPredUnfrozen, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true, ATNConfig.create(sEof, 1, PredictionContext.EMPTY_LOCAL))));
		assertTrue(ColdDfaSupport.isStaticEofError(stateWith(bmpDfa, true,
			ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL),
			ATNConfig.create(rBmp.stopState, 1, PredictionContext.EMPTY_LOCAL))));

		// isBmpNonAsciiSelfLoop: invalid guards + ATOM/RANGE/SET/WILDCARD/PREDICATE/overflow + true case!
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, false, ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true)));
		DFAState withPreds = stateWith(bmpDfa, true, ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL));
		withPreds.predicates = new DFAState.PredPrediction[0];
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, withPreds));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true,
			ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)))));
		// Position-dependent LexerActionExecutor -> fixOffsetBeforeMatch(0) != exec -> false!
		LexerActionExecutor posExec = new LexerActionExecutor(new LexerAction[] { new LexerCustomAction(0, 0) });
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true,
			ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE, posExec))));
		// ATOM, RANGE, SET, WILDCARD, PREDICATE, >128 split points
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL))));
		assertTrue(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sRange, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sSet, 1, PredictionContext.EMPTY_LOCAL))));
		assertTrue(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sWild, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sPred, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa, stateWith(bmpDfa, true, ATNConfig.create(sManyPts, 1, PredictionContext.EMPTY_LOCAL))));
	}

	@Test(timeout = 15000)
	public void testColdEdgeSingleFlightDeterministicJoinTimeoutInterruptAndSpin() throws Exception {
		// Invalid waitNanos throws
		try {
			new ColdEdgeSingleFlight(0L);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("waitNanos"));
		}

		ATN atn = ATNTestHelpers.AtnBuilder.parser(4).build();
		BasicState bs = new BasicState();
		bs.atn = atn;
		final DFA dfa = new DFA(bs, 0);
		final DFAState target = stateWith(dfa, true, ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(10_000_000_000L);

		// Single-thread fast path bypasses
		assertFalse(sf.isMultiThreadActive());
		assertNull(sf.enterOrJoin(dfa, null, 1, 0));
		assertSame(target, sf.execute(dfa, null, 1, 0, new ColdEdgeSingleFlight.EdgeComputation() {
			@Override public DFAState compute() { return target; }
		}));

		// Activate multi-thread mode deterministically on a second thread
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		Thread act = new Thread(new Runnable() {
			@Override public void run() {
				try {
					Object tok = sf.enterOrJoin(dfa, null, 99, 0);
					if (tok instanceof ColdEdgeSingleFlight.InFlight) {
						sf.complete((ColdEdgeSingleFlight.InFlight) tok, target);
					}
				}
				catch (Throwable t) { err.set(t); }
			}
		});
		act.start();
		act.join(15_000L);
		assertFalse(act.isAlive());
		if (err.get() != null) throw new AssertionError(err.get());
		assertTrue(sf.isMultiThreadActive());

		// Claim flight on main thread; same-thread re-entrancy returns null!
		Object leaderObj = sf.enterOrJoin(dfa, null, 7, 0);
		assertTrue(leaderObj instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight flight = (ColdEdgeSingleFlight.InFlight) leaderObj;
		assertNull(sf.enterOrJoin(dfa, null, 7, 0)); // same-thread re-entrancy bypass

		// Follower joins and parks on flight; verify deterministically via LockSupport.getBlocker!
		final AtomicReference<Object> joined = new AtomicReference<Object>();
		Thread follower = new Thread(new Runnable() {
			@Override public void run() {
				try {
					joined.set(sf.enterOrJoin(dfa, null, 7, 0));
				}
				catch (Throwable t) { err.set(t); }
			}
		});
		follower.start();
		long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (LockSupport.getBlocker(follower) != flight && System.nanoTime() - dl < 0L) {
			Thread.yield();
		}
		// Complete flight and verify idempotent second complete
		sf.complete(flight, target);
		sf.complete(flight, target);
		follower.join(15_000L);
		assertFalse(follower.isAlive());
		if (err.get() != null) throw new AssertionError(err.get());
		assertSame(target, joined.get());

		// Follower interrupted while parked exits cleanly preserving interrupt flag
		final ColdEdgeSingleFlight.InFlight flight2 =
			(ColdEdgeSingleFlight.InFlight) sf.enterOrJoin(dfa, null, 8, 0);
		assertNotNull(flight2);
		final CountDownLatch intrDone = new CountDownLatch(1);
		final boolean[] sawInterrupted = new boolean[1];
		Thread intrFollower = new Thread(new Runnable() {
			@Override public void run() {
				try {
					assertNull(sf.enterOrJoin(dfa, null, 8, 0));
					sawInterrupted[0] = Thread.interrupted();
				}
				catch (Throwable t) { err.set(t); }
				finally { intrDone.countDown(); }
			}
		});
		intrFollower.start();
		long dl2 = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (LockSupport.getBlocker(intrFollower) != flight2 && System.nanoTime() - dl2 < 0L) {
			Thread.yield();
		}
		intrFollower.interrupt();
		assertTrue(intrDone.await(15, TimeUnit.SECONDS));
		intrFollower.join(15_000L);
		sf.complete(flight2, null);
		if (err.get() != null) throw new AssertionError(err.get());
		assertTrue(sawInterrupted[0]);

		// Dedicated short-wait instance exercises timeout return null cleanly
		final ColdEdgeSingleFlight shortSf = new ColdEdgeSingleFlight(100_000L);
		shortSf.enterOrJoin(dfa, null, 1, 0);
		Thread tShort = new Thread(new Runnable() {
			@Override public void run() {
				Object tk = shortSf.enterOrJoin(dfa, null, 1, 0);
				if (tk instanceof ColdEdgeSingleFlight.InFlight) {
					shortSf.complete((ColdEdgeSingleFlight.InFlight) tk, null);
				}
			}
		});
		tShort.start();
		tShort.join(15_000L);
		final ColdEdgeSingleFlight.InFlight fShort =
			(ColdEdgeSingleFlight.InFlight) shortSf.enterOrJoin(dfa, null, 2, 0);
		assertNotNull(fShort);
		final AtomicReference<Object> timeoutRes = new AtomicReference<Object>(new Object());
		Thread tWait = new Thread(new Runnable() {
			@Override public void run() {
				timeoutRes.set(shortSf.enterOrJoin(dfa, null, 2, 0));
			}
		});
		tWait.start();
		tWait.join(15_000L);
		shortSf.complete(fShort, null);
		assertNull(timeoutRes.get());

		// spinAwait direct: already-completed flight returns true; open flight with past deadline returns false
		assertTrue(ColdEdgeSingleFlight.spinAwait(flight, System.nanoTime() + 1_000_000L));
		ColdEdgeSingleFlight.InFlight openFlight = (ColdEdgeSingleFlight.InFlight) sf.enterOrJoin(dfa, null, 9, 0);
		assertFalse(ColdEdgeSingleFlight.spinAwait(openFlight, System.nanoTime() - 1L));
		sf.complete(openFlight, null);
	}

	private static final class ThrowingEdgeMap extends AbstractEdgeMap<DFAState> {
		ThrowingEdgeMap() {
			super(0, 8);
		}
		@Override public int size() { return 0; }
		@Override public boolean isEmpty() { return true; }
		@Override public boolean containsKey(int key) { return false; }
		@Override public DFAState get(int key) { throw new IllegalStateException("synth target boom"); }
		@Override public AbstractEdgeMap<DFAState> put(int key, DFAState value) { return this; }
		@Override public AbstractEdgeMap<DFAState> remove(int key) { return this; }
		@Override public AbstractEdgeMap<DFAState> clear() { return this; }
		@Override public Map<Integer, DFAState> toMap() { return Collections.emptyMap(); }
		@Override public Set<Map.Entry<Integer, DFAState>> entrySet() { return Collections.emptySet(); }
	}

	@Test(timeout = 30000)
	public void testColdDfaSupportEdgeBranchesSingleFlightExceptionsAndRaces() throws Exception {
		// 1. tryEnterParserStartSingleFlight catch(Throwable) completes flight and rethrows
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState r0 = pb.rule(0);
		StarLoopEntryState precDec = new StarLoopEntryState();
		precDec.ruleIndex = 0;
		precDec.precedenceRuleDecision = true;
		BasicState lb = pb.basic(0);
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		StarLoopbackState back = new StarLoopbackState();
		back.ruleIndex = 0;
		precDec.loopBackState = back;
		le.loopBackState = back;
		pb.atn.addState(precDec);
		pb.atn.addState(le);
		pb.atn.addState(back);
		pb.atn.defineDecisionState(precDec);
		ATNTestHelpers.eps(r0, precDec);
		ATNTestHelpers.eps(precDec, lb);
		ATNTestHelpers.atom(lb, back, 1);
		ATNTestHelpers.eps(precDec, le);
		ATNTestHelpers.eps(le, r0.stopState);
		ATNTestHelpers.eps(back, precDec);
		ATN pAtn = pb.build();
		freezeAtn(pAtn);
		DFA precDfa = pAtn.decisionToDFA[0];
		CommonTokenStream ts = TestF20FlatParserDfaTable.tokensOf(1);
		ParserATNSimulator sim = new ParserATNSimulator(TestF20FlatParserDfaTable.dummyParser(pAtn, ts), pAtn);

		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(10_000_000_000L);
		sf.enterOrJoin(precDfa, null, -1, precDfa.getClearEpoch());
		final AtomicReference<Throwable> actErr = new AtomicReference<Throwable>();
		Thread act = new Thread(new Runnable() {
			@Override public void run() {
				try {
					Object tk = sf.enterOrJoin(precDfa, null, -2, precDfa.getClearEpoch());
					if (tk instanceof ColdEdgeSingleFlight.InFlight) {
						sf.complete((ColdEdgeSingleFlight.InFlight) tk, null);
					}
				}
				catch (Throwable t) {
					actErr.compareAndSet(null, t);
				}
			}
		});
		act.start();
		boolean actHung = false;
		try {
			act.join(15_000L);
		}
		finally {
			actHung = recordHungAndInterrupt(act);
		}
		assertFalse("activator thread hung", actHung);
		if (actErr.get() != null) throw new AssertionError(actErr.get());

		DFAState throwingSynth = new DFAState(precDfa.getEmptyEdgeMap(), precDfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		Field edgesField = DFAState.class.getDeclaredField("edges");
		edgesField.setAccessible(true);
		edgesField.set(throwingSynth, new ThrowingEdgeMap());
		Field fastEdgesField = DFAState.class.getDeclaredField("fastEdges");
		fastEdgesField.setAccessible(true);
		fastEdgesField.set(throwingSynth, null);
		try {
			ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, precDfa, true, 0, precDfa.getClearEpoch(), throwingSynth);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("synth target boom", expected.getMessage());
		}

		// 2. computeLexerModePredFree with out-of-bounds target, visited cycles, null followState, and all-modes custom action kinds
		ATNTestHelpers.AtnBuilder lb2 = ATNTestHelpers.AtnBuilder.lexer(8)
			.lexerActions(
				new LexerIndexedCustomAction(0, new LexerCustomAction(0, 0)),
				new LexerAction() {
					@Override public LexerActionType getActionType() { return LexerActionType.CUSTOM; }
					@Override public boolean isPositionDependent() { return false; }
					@Override public void execute(Lexer lexer) { }
				});
		TokensStartState m0 = lb2.mode("M0");
		RuleStartState rA = lb2.lexerRule(0, 1);
		RuleStartState rB = lb2.lexerRule(1, 0);
		ATNTestHelpers.eps(m0, rA);
		BasicState outOfRange = new BasicState();
		outOfRange.stateNumber = 9999;
		rA.addTransition(new EpsilonTransition(outOfRange));
		rA.addTransition(new RuleTransition(rB, 1, 0, null)); // null followState
		rA.addTransition(new RuleTransition(rB, 1, 0, outOfRange)); // out-of-bounds followState
		rA.addTransition(new RuleTransition(rB, 1, 0, rA)); // already-visited followState
		ATNTestHelpers.atom(rB, rB.stopState, 'a');
		ATN lexAtn2 = lb2.build();
		freezeAtn(lexAtn2);
		assertTrue(ColdDfaSupport.computeLexerModePredFree(lexAtn2, 0));
		// IndexedCustomAction in lexerActions rejects computeLexerAllModesLineFree
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexAtn2));
		// Custom LexerAction (isPositionDependent() == false, type == CUSTOM) also rejects computeLexerAllModesLineFree
		ATN lexCustomType = new ATN(ATNType.LEXER, 8);
		TokensStartState mCustom = new TokensStartState();
		lexCustomType.addState(mCustom);
		lexCustomType.modeToStartState.add(mCustom);
		lexCustomType.lexerActions = new LexerAction[] {
			null,
			new LexerAction() {
				@Override public LexerActionType getActionType() { return LexerActionType.CUSTOM; }
				@Override public boolean isPositionDependent() { return false; }
				@Override public void execute(Lexer lexer) { }
			}
		};
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lexCustomType));

		// 3. isBmpNonAsciiSelfLoop: null atn, cleared-flag semantic context config, duplicate split points, empty/null SetTransition,
		//    and computeStaticReachNoPred returning false (predicate transition reachable via epsilon)
		BasicState detachedSt = new BasicState();
		detachedSt.atn = pAtn;
		DFA detachedDfa = new DFA(detachedSt, 0);
		detachedSt.atn = null;
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(detachedDfa, stateWith(detachedDfa, true)));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(precDfa,
			new DFAState(precDfa.getEmptyEdgeMap(), precDfa.getEmptyContextEdgeMap(), null)));

		ATNTestHelpers.AtnBuilder bmpB = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState bm = bmpB.mode("BM");
		RuleStartState br = bmpB.lexerRule(0, 1);
		ATNTestHelpers.eps(bm, br);
		BasicState dup1 = bmpB.basic(0);
		ATNTestHelpers.atom(dup1, dup1, '\u00E9');
		ATNTestHelpers.atom(dup1, dup1, '\u00E9'); // duplicate split points!
		dup1.addTransition(new SetTransition(dup1, new IntervalSet())); // empty IntervalSet (isNil == true)
		BasicState epsPred = bmpB.basic(0);
		BasicState predHolder = bmpB.basic(0);
		ATNTestHelpers.atom(epsPred, predHolder, '\u00E9');
		predHolder.addTransition(new PredicateTransition(predHolder, 0, 0, false)); // makes computeStaticReachNoPred return false!
		ATNTestHelpers.eps(br, br.stopState);
		ATN bmpAtn = bmpB.build();
		freezeAtn(bmpAtn);
		DFA bmpDfa = bmpAtn.modeToDFA[0];

		// Config with semantic context after clearExplicitSemanticContext() hits L316-317 directly!
		ATNConfigSet stealthPred = new ATNConfigSet();
		stealthPred.add(ATNConfig.create(dup1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		stealthPred.clearExplicitSemanticContext();
		stealthPred = stealthPred.clone(true);
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa,
			new DFAState(bmpDfa.getEmptyEdgeMap(), bmpDfa.getEmptyContextEdgeMap(), stealthPred)));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa,
			stateWith(bmpDfa, true, ATNConfig.create(dup1, 1, PredictionContext.EMPTY_LOCAL))));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(bmpDfa,
			stateWith(bmpDfa, true, ATNConfig.create(epsPred, 1, PredictionContext.EMPTY_LOCAL))));

		// 4. Deterministic concurrent races for ColdDfaSupport.publishStartState clear-rollback
		//    and ColdEdgeSingleFlight 1ns timeout + concurrent complete() + concurrent slot-claim join!
		runPublishAndSingleFlightRaces(r0, sf, stateWith(precDfa, true, ATNConfig.create(r0, 1, PredictionContext.EMPTY_LOCAL)));
	}

	private static void runPublishAndSingleFlightRaces(RuleStartState r0,
													   final ColdEdgeSingleFlight sf,
													   final DFAState cand) throws Exception
	{
		final DFA raceDfa = new DFA(r0, 0);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final CyclicBarrier pubBar = new CyclicBarrier(2);
		Thread pubT = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 64; i++) {
						pubBar.await(15, TimeUnit.SECONDS);
						int ep = raceDfa.getClearEpoch();
						ColdDfaSupport.publishStartState(raceDfa, false, cand, ep);
						pubBar.await(15, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) { err.compareAndSet(null, t); }
			}
		});
		pubT.start();
		boolean pubHung = false;
		try {
			for (int i = 0; i < 64; i++) {
				pubBar.await(15, TimeUnit.SECONDS);
				raceDfa.clear();
				pubBar.await(15, TimeUnit.SECONDS);
			}
			pubT.join(15_000L);
		}
		finally {
			pubHung = recordHungAndInterrupt(pubT);
		}
		assertFalse("publishStartState race thread hung", pubHung);
		if (err.get() != null) throw new AssertionError(err.get());

		// ColdEdgeSingleFlight: 1 ns waitNanos hits deadline <= 0 immediately after spinAwait;
		final ColdEdgeSingleFlight tinySf = new ColdEdgeSingleFlight(1L);
		tinySf.enterOrJoin(raceDfa, null, 1, 0);
		final AtomicReference<Throwable> tActErr = new AtomicReference<Throwable>();
		Thread tAct = new Thread(new Runnable() {
			@Override public void run() {
				try {
					Object tk = tinySf.enterOrJoin(raceDfa, null, 2, 0);
					if (tk instanceof ColdEdgeSingleFlight.InFlight) {
						tinySf.complete((ColdEdgeSingleFlight.InFlight) tk, null);
					}
				}
				catch (Throwable t) {
					tActErr.compareAndSet(null, t);
				}
			}
		});
		tAct.start();
		boolean tActHung = false;
		try {
			tAct.join(15_000L);
		}
		finally {
			tActHung = recordHungAndInterrupt(tAct);
		}
		assertFalse("tinySf activator hung", tActHung);
		if (tActErr.get() != null) throw new AssertionError(tActErr.get());

		Object held = tinySf.enterOrJoin(raceDfa, null, 3, 0);
		assertTrue(held instanceof ColdEdgeSingleFlight.InFlight);
		final AtomicReference<Object> tinyRes = new AtomicReference<Object>(new Object());
		final AtomicReference<Throwable> tTinyErr = new AtomicReference<Throwable>();
		Thread tTiny = new Thread(new Runnable() {
			@Override public void run() {
				try {
					tinyRes.set(tinySf.enterOrJoin(raceDfa, null, 3, 0));
				}
				catch (Throwable t) {
					tTinyErr.compareAndSet(null, t);
				}
			}
		});
		boolean tTinyHung = false;
		try {
			tTiny.start();
			tTiny.join(15_000L);
		}
		finally {
			tinySf.complete((ColdEdgeSingleFlight.InFlight) held, null);
			tTinyHung = recordHungAndInterrupt(tTiny);
		}
		assertFalse("tinySf waiter hung", tTinyHung);
		if (tTinyErr.get() != null) throw new AssertionError(tTinyErr.get());
		assertNull(tinyRes.get());

		// 2-thread barrier race on complete() and enterOrJoin() on identical key
		final CyclicBarrier sfBar = new CyclicBarrier(2);
		for (int round = 0; round < 32; round++) {
			final int sym = 100 + round;
			Object tkObj = sf.enterOrJoin(raceDfa, null, sym, 0);
			assertTrue(tkObj instanceof ColdEdgeSingleFlight.InFlight);
			final ColdEdgeSingleFlight.InFlight fl = (ColdEdgeSingleFlight.InFlight) tkObj;
			Thread completer = new Thread(new Runnable() {
				@Override public void run() {
					try {
						sfBar.await(15, TimeUnit.SECONDS);
						sf.complete(fl, cand);
					}
					catch (Throwable t) { err.compareAndSet(null, t); }
				}
			});
			completer.start();
			boolean compHung = false;
			try {
				sfBar.await(15, TimeUnit.SECONDS);
				sf.complete(fl, cand);
				completer.join(15_000L);
			}
			finally {
				sf.complete(fl, cand);
				compHung = recordHungAndInterrupt(completer);
			}
			assertFalse("completer hung", compHung);
			if (err.get() != null) throw new AssertionError(err.get());
		}

		// 2-thread simultaneous enterOrJoin on identical empty slot hits lost-CAS join + fast spinAwait hit!
		for (int round = 0; round < 32; round++) {
			final int sym = 200 + round;
			final CyclicBarrier claimBar = new CyclicBarrier(2);
			Thread racer = new Thread(new Runnable() {
				@Override public void run() {
					try {
						claimBar.await(15, TimeUnit.SECONDS);
						Object r = sf.enterOrJoin(raceDfa, null, sym, 0);
						if (r instanceof ColdEdgeSingleFlight.InFlight) {
							sf.complete((ColdEdgeSingleFlight.InFlight) r, cand);
						}
					}
					catch (Throwable t) { err.compareAndSet(null, t); }
				}
			});
			racer.start();
			boolean racerHung = false;
			try {
				claimBar.await(15, TimeUnit.SECONDS);
				Object r = sf.enterOrJoin(raceDfa, null, sym, 0);
				if (r instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) r, cand);
				}
				racer.join(15_000L);
			}
			finally {
				racerHung = recordHungAndInterrupt(racer);
			}
			assertFalse("racer hung", racerHung);
			if (err.get() != null) throw new AssertionError(err.get());
		}
	}

	@Test(timeout = 30000)
	public void deterministicPublishStartStatePrecedenceEpochAndBmpNilSet() throws Exception {
		// 1. ColdDfaSupport.publishStartState: clear() concurrently racing publishStartState (L51-52, L57)
		final ATN atn = ATNTestHelpers.buildParserAorB();
		final DFA dfa = atn.decisionToDFA[0];
		final DFAState cand = new DFAState(dfa, new ATNConfigSet().clone(true));
		final java.util.concurrent.atomic.AtomicInteger step = new java.util.concurrent.atomic.AtomicInteger(-1);
		final java.util.concurrent.atomic.AtomicInteger ready = new java.util.concurrent.atomic.AtomicInteger(0);
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> rErr = new AtomicReference<Throwable>();
		Thread clearer = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int r = 0; r < 256; r++) {
						ready.incrementAndGet();
						while (step.get() < r && !stop.get() && rErr.get() == null
								&& !Thread.currentThread().isInterrupted()) {
							Thread.yield();
						}
						if (stop.get() || rErr.get() != null || Thread.currentThread().isInterrupted()) {
							return;
						}
						dfa.clear();
					}
				}
				catch (Throwable t) {
					rErr.compareAndSet(null, t);
				}
			}
		});
		clearer.start();
		boolean cHung = false;
		try {
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			for (int r = 0; r < 256; r++) {
				int ep = dfa.getClearEpoch();
				while (ready.get() < r + 1 && System.nanoTime() - dl < 0L && rErr.get() == null) {
					Thread.yield();
				}
				if (ready.get() < r + 1) {
					fail("timed out waiting for clearer at round " + r + " (err=" + rErr.get() + ")");
				}
				step.set(r);
				assertNotNull(ColdDfaSupport.publishStartState(dfa, false, cand, ep));
			}
			clearer.join(15_000L);
		}
		finally {
			stop.set(true);
			cHung = recordHungAndInterrupt(clearer);
		}
		assertFalse("publishStartState clearer hung", cHung);
		if (rErr.get() != null) throw new AssertionError(rErr.get());

		// 2. ColdDfaSupport.publishPrecedenceStartState: deterministic monitor-contended epoch & synth change (L83)
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		StarLoopEntryState loop = new StarLoopEntryState();
		loop.precedenceRuleDecision = true;
		precAtn.addState(loop);
		precAtn.defineDecisionState(loop);
		precAtn.clearDFA();
		final DFA pDfa = precAtn.decisionToDFA[0];
		final DFAState next = new DFAState(pDfa, new ATNConfigSet().clone(true));
		for (int mode = 0; mode < 2; mode++) {
			final int ep = pDfa.getClearEpoch();
			final DFAState synth = pDfa.s0.get();
			final AtomicReference<DFAState> lockRef = pDfa.s0;
			final int curMode = mode;
			final AtomicReference<Throwable> wErr = new AtomicReference<Throwable>();
			Thread waiter = new Thread(new Runnable() {
				@Override public void run() {
					try {
						ColdDfaSupport.publishPrecedenceStartState(pDfa, false, curMode, next, ep, synth);
					}
					catch (Throwable t) {
						wErr.compareAndSet(null, t);
					}
				}
			});
			boolean blocked = false;
			synchronized (lockRef) {
				waiter.start();
				long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (waiter.getState() != Thread.State.BLOCKED && waiter.isAlive()
						&& System.nanoTime() - dl < 0L) {
					Thread.yield();
				}
				blocked = waiter.getState() == Thread.State.BLOCKED;
				if (curMode == 0) {
					pDfa.clear();
				}
				else {
					lockRef.set(new DFAState(pDfa, new ATNConfigSet().clone(true)));
				}
			}
			boolean wHung = false;
			try {
				waiter.join(15_000L);
			}
			finally {
				wHung = recordHungAndInterrupt(waiter);
			}
			assertTrue("waiter must reach BLOCKED on pDfa.s0 monitor", blocked);
			assertFalse("publishPrecedenceStartState waiter hung", wHung);
			if (wErr.get() != null) throw new AssertionError(wErr.get());
			if (curMode == 1) {
				pDfa.clear();
			}
		}

		// 3. ColdDfaSupport.collectBmpSplitPoints with null and nil SetTransition (L375)
		BasicState b0 = new BasicState(); b0.ruleIndex = 0;
		SetTransition nilSet = new SetTransition(b0, new org.antlr.v4.runtime.misc.IntervalSet());
		SetTransition nullSet = new SetTransition(b0, org.antlr.v4.runtime.misc.IntervalSet.of('a'));
		ReflectTestSupport.setField(nullSet, "set", null);
		int[] pts = new int[16];
		Class<?>[] bmpSig = new Class<?>[] { Transition.class, int[].class, int.class };
		assertEquals(2, ((Integer) ReflectTestSupport.invokeStatic(ColdDfaSupport.class, "collectBmpSplitPoints", bmpSig, nilSet, pts, 2)).intValue());
		assertEquals(2, ((Integer) ReflectTestSupport.invokeStatic(ColdDfaSupport.class, "collectBmpSplitPoints", bmpSig, nullSet, pts, 2)).intValue());
	}
}
