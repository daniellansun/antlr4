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
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
}
