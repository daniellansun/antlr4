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
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.StubRecognizers.StubParser;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.bufferedStream;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.primedStream;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.vocabOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Core unit tests for {@link ShadowFullDFA}: warm/cold context-sensitive walks on
 * {@link CommonTokenStream} and generic {@link TokenStream}, tail-call skipping and
 * {@link InvokingReturnStateSupport} invoking return tables, precedence and predicated accept states,
 * cap overflow, epoch invalidation, and concurrent multi-thread access.
 */
public class TestShadowFullDFA {

	/**
	 * r0 : r1 A | r1 B ; r1 : d ; d : X | X B ; d2 : eps | A ;
	 * Tokens: 1=X, 2=A, 3=B, 4=Y.
	 */
	static final class ContextSensitiveFixture {
		final ATN atn;
		final int r0Call1;
		final int r0Call2;
		final int r1CallD;

		ContextSensitiveFixture(boolean markTailCall) {
			AtnBuilder b = AtnBuilder.parser(4);
			RuleStartState r0 = b.rule(0), r1 = b.rule(1), d = b.rule(2), d2 = b.rule(3);

			BasicBlockStartState r0Dec = b.block(0);
			BasicState c1 = b.basic(0), after1 = b.basic(0), c2 = b.basic(0), after2 = b.basic(0);
			eps(r0, r0Dec);
			eps(r0Dec, c1);
			eps(r0Dec, c2);
			call(c1, r1, 0, after1);
			atom(after1, r0Dec.endState, 2);
			call(c2, r1, 0, after2);
			atom(after2, r0Dec.endState, 3);
			eps(r0Dec.endState, r0.stopState);

			BasicState r1Call = b.basic(1), r1After = b.basic(1);
			eps(r1, r1Call);
			RuleTransition rt = call(r1Call, d, 0, r1After);
			if (markTailCall) {
				rt.tailCall = true;
				rt.optimizedTailCall = true;
			}
			eps(r1After, r1.stopState);

			BasicBlockStartState dDec = b.block(2);
			BasicState dA1 = b.basic(2), dA2 = b.basic(2);
			eps(d, dDec);
			eps(dDec, dA1);
			eps(dDec, dA2);
			atom(dA1, dDec.endState, 1);
			b.chainAtoms(2, dA2, dDec.endState, 1, 3);
			eps(dDec.endState, d.stopState);
			eps(d.stopState, r1After);
			eps(r1.stopState, after1);
			eps(r1.stopState, after2);

			BasicBlockStartState d2Dec = b.block(3);
			BasicState d2A1 = b.basic(3), d2A2 = b.basic(3);
			eps(d2, d2Dec);
			eps(d2Dec, d2A1);
			eps(d2Dec, d2A2);
			eps(d2A1, d2Dec.endState);
			atom(d2A2, d2Dec.endState, 2);
			eps(d2Dec.endState, d2.stopState);
			eps(d2.stopState, after1);
			eps(d2.stopState, after2);

			this.atn = b.build();
			this.r0Call1 = c1.stateNumber;
			this.r0Call2 = c2.stateNumber;
			this.r1CallD = r1Call.stateNumber;
		}

		ParserRuleContext ctxR0Call1() { return new ParserRuleContext(ParserRuleContext.EMPTY, r0Call1); }
		ParserRuleContext ctxR0Call2() { return new ParserRuleContext(ParserRuleContext.EMPTY, r0Call2); }
		ParserRuleContext ctxR1Via1() { return new ParserRuleContext(ctxR0Call1(), r1CallD); }
		ParserRuleContext ctxR1Via2() { return new ParserRuleContext(ctxR0Call2(), r1CallD); }
	}

	static StubParser dummyParser(ATN atn, TokenStream input) {
		return new StubParser(atn, input, vocabOf("X", "A", "B", "Y"), "r0", "r1", "d", "d2");
	}

	@Test
	public void testWarmColdContextDipTailCallAndClearEpoch() {
		ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		ATN atn = fx.atn;
		ParserATNSimulator sim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);
		assertFalse(sim.enable_global_context_dfa);
		ParserRuleContext ctx1 = fx.ctxR1Via1(), ctx2 = fx.ctxR1Via2();

		// 1. Mid-lookahead context dip (decision 1): cold, warm Common, warm Generic
		TokenStream cts1 = primedStream(1, 2);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctx1, false));
		assertEquals(0, cts1.index());
		assertTrue(atn.decisionToDFA[1].states.isEmpty());
		assertNull(atn.decisionToDFA[1].s0full.get());
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctx1, false));

		TokenStream gen1 = bufferedStream(1, 2);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], gen1, 0, ctx1, false));
		assertEquals(0, gen1.index());

		TokenStream cts2 = primedStream(1, 3, 2);
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts2, 0, ctx1, false));
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts2, 0, ctx1, false));
		TokenStream cts3 = primedStream(1, 3);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts3, 0, ctx2, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts3, 0, ctx2, false));

		// Empty context with EOF + syntax error input [Y]
		TokenStream ctsEof = primedStream(1);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], ctsEof, 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], ctsEof, 0, ParserRuleContext.EMPTY, false));
		TokenStream genEof = bufferedStream(1);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], genEof, 0, ParserRuleContext.EMPTY, false));
		assertEquals(0, genEof.index());
		TokenStream bad = primedStream(4);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], bad, 0, ctx1, false));
		assertEquals(0, bad.index());

		// 2. Start-state context dip (decision 2: d2 -> eps | A)
		TokenStream d2In1 = primedStream(2, 2);
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In1, 0, fx.ctxR0Call1(), false));
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In1, 0, fx.ctxR0Call1(), false));
		TokenStream d2In2 = primedStream(3);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In2, 0, fx.ctxR0Call2(), false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In2, 0, fx.ctxR0Call2(), false));
		TokenStream d2Empty = primedStream();
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2Empty, 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2Empty, 0, ParserRuleContext.EMPTY, false));

		// 3. Epoch invalidation on clearDFA() + negative decision + tail-call skipping
		ShadowFullDFA beforeClear = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[1]);
		assertNotNull(beforeClear);
		atn.clearDFA();
		assertNull(atn.shadowFullDfas);
		ShadowFullDFA afterClear = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[1]);
		assertNotSame(beforeClear, afterClear);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctx1, false));

		DFA negDfa = new DFA(atn.decisionToDFA[0].atnStartState, -1);
		assertNull(ShadowFullDFA.getOrCreate(atn, negDfa));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, negDfa, cts1, 0, ctx1, false));
		assertSame(ctx1, InvokingReturnStateSupport.skipOptimizedTailCalls(atn, ctx1, false));
		assertEquals(fx.r0Call1, InvokingReturnStateSupport.skipOptimizedTailCalls(atn, ctx1, true).invokingState);
		ContextSensitiveFixture nonTail = new ContextSensitiveFixture(false);
		ParserRuleContext nonTailCtx = nonTail.ctxR1Via1();
		assertSame(nonTailCtx, InvokingReturnStateSupport.skipOptimizedTailCalls(nonTail.atn, nonTailCtx, true));
	}

	@Test
	public void testPredicateNoViableAltPrecedenceStartDipAndCapOverflow() {
		// Predicated precedence decision: {p0}? X | {p1}? X
		AtnBuilder b = AtnBuilder.parser(2);
		RuleStartState r0 = b.precRule(0);
		StarLoopEntryState precDec = b.add(new StarLoopEntryState(), 0);
		precDec.precedenceRuleDecision = true;
		b.atn.defineDecisionState(precDec);
		BasicState a1 = b.basic(0), a1p = b.basic(0), a2 = b.basic(0), a2p = b.basic(0);
		eps(r0, precDec);
		eps(precDec, a1);
		eps(precDec, a2);
		pred(a1, a1p, 0, 0, false);
		atom(a1p, r0.stopState, 1);
		pred(a2, a2p, 0, 1, false);
		atom(a2p, r0.stopState, 1);
		ATN atn = b.build();
		DFA dfa = atn.decisionToDFA[0];

		final boolean[] preds = new boolean[] { false, true };
		TokenStream cts = primedStream(1);
		StubParser parser = dummyParser(atn, cts);
		parser.sempredFn = new StubRecognizers.SempredFn() {
			@Override public boolean eval(RuleContext ctx, int r, int p) { return preds[p]; }
		};
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);

		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true));

		preds[1] = false;
		try {
			ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true);
			fail("Expected NoViableAltException when all predicates are false");
		}
		catch (NoViableAltException expected) {
			assertEquals(0, cts.index());
		}

		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.predict(new ParserATNSimulator(null, atn), dfa, cts, 0, ParserRuleContext.EMPTY, true));
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.predict(sim, dfa, cts, -1, ParserRuleContext.EMPTY, true));

		// Cap overflow on non-precedence DFA + shadowFullDfas AtomicReferenceArray growth
		ContextSensitiveFixture capFx = new ContextSensitiveFixture(true);
		ParserATNSimulator capSim = new ParserATNSimulator(dummyParser(capFx.atn, primedStream(1, 2)), capFx.atn);
		DFA capDfa = capFx.atn.decisionToDFA[1];
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(capFx.atn, capDfa);
		for (int i = 0; i < ShadowFullDFA.MAX_SHADOW_STATES; i++) {
			ATNConfigSet cs = new ATNConfigSet(1);
			BasicState dummy = new BasicState();
			dummy.stateNumber = 1000 + i;
			cs.add(ATNConfig.create(dummy, 1, PredictionContext.EMPTY_LOCAL));
			shadow.shadowDfa.addState(new DFAState(shadow.shadowDfa, cs.clone(true)));
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(capSim, capDfa, primedStream(1, 2), 0, ParserRuleContext.EMPTY, false));
		assertTrue(shadow.capped);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(capSim, capDfa, primedStream(1, 2), 0, ParserRuleContext.EMPTY, false));

		ShadowFullDFA extra = ShadowFullDFA.getOrCreate(atn, new DFA(precDec, 5));
		assertNotNull(extra);
		assertEquals(6, atn.shadowFullDfas.length());

		// Start-dipping precedence decision under EMPTY preserves outermostConfigSet=true & handles orphan caller
		AtnBuilder dp = AtnBuilder.parser(2);
		RuleStartState dpStart = dp.precRule(0);
		StarLoopEntryState dpDec = dp.add(new StarLoopEntryState(), 0);
		dpDec.precedenceRuleDecision = true;
		dp.atn.defineDecisionState(dpDec);
		BasicState dpA1 = dp.basic(0), dpA2 = dp.basic(0), dpFollow = dp.basic(0), dpCall = dp.basic(0);
		BasicState dpEpsFollow = dp.basic(0), dpEpsCall = dp.basic(0);
		eps(dpStart, dpDec);
		eps(dpDec, dpA1);
		eps(dpDec, dpA2);
		eps(dpA1, dpStart.stopState);
		atom(dpA2, dpStart.stopState, 1);
		eps(dpStart.stopState, dpFollow);
		atom(dpFollow, dpStart.stopState, 2);
		call(dpCall, dpStart, 0, dpFollow);
		eps(dpEpsFollow, dpStart.stopState);
		call(dpEpsCall, dpStart, 0, dpEpsFollow);
		ATN dpAtn = dp.build();
		DFA dpDfa = dpAtn.decisionToDFA[0];
		ParserATNSimulator dpSim = new ParserATNSimulator(dummyParser(dpAtn, primedStream(1)), dpAtn);
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, primedStream(1), 0, ParserRuleContext.EMPTY, true));
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, primedStream(1), 0, ParserRuleContext.EMPTY, true));
		DFAState dpS0 = ShadowFullDFA.getOrCreate(dpAtn, dpDfa).shadowDfa.getPrecedenceStartState(0, true);
		assertTrue(dpS0.isContextSensitive());
		DFAState dpOuter = dpS0.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY);
		assertNotSame(dpS0, dpOuter);
		assertTrue(dpOuter.configs.isOutermostConfigSet());

		ParserRuleContext validCaller = new ParserRuleContext(ParserRuleContext.EMPTY, dpEpsCall.stateNumber);
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, primedStream(1), 0, validCaller, true));
		assertTrue(dpS0.getContextTarget(dpEpsFollow.stateNumber).isContextSensitive());
		ParserRuleContext orphan = new ParserRuleContext(null, dpEpsCall.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(dpSim, dpDfa, primedStream(2), 0, orphan, true));
	}

	@Test
	public void testInvokingReturnStatesSharingSkipAndInvalidation() throws Exception {
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicState invNorm = b.basic(0), folNorm = b.basic(0);
		BasicState invNonOpt = b.basic(0), folNonOpt = b.basic(0);
		BasicState invOpt = b.basic(0), folOpt = b.basic(0);
		BasicState nonRule = b.basic(0);
		BasicBlockStartState dec0 = b.block(0), dec1 = b.block(0);
		call(invNorm, r0, 0, folNorm);
		RuleTransition rtNonOpt = call(invNonOpt, r0, 0, folNonOpt);
		rtNonOpt.tailCall = true;
		rtNonOpt.optimizedTailCall = false;
		RuleTransition rtOpt = call(invOpt, r0, 0, folOpt);
		rtOpt.tailCall = true;
		rtOpt.optimizedTailCall = true;
		eps(nonRule, r0.stopState);
		ATN atn = b.build();

		int[] table = InvokingReturnStateSupport.buildInvokingReturnStates(atn);
		assertEquals(folNorm.stateNumber, table[invNorm.stateNumber]);
		assertEquals(folNonOpt.stateNumber, table[invNonOpt.stateNumber]);
		assertEquals(~folOpt.stateNumber, table[invOpt.stateNumber]);
		assertEquals(Integer.MIN_VALUE, table[nonRule.stateNumber]);
		assertEquals(Integer.MIN_VALUE, table[r0.stopState.stateNumber]);

		ShadowFullDFA sh0 = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[dec0.decision]);
		ShadowFullDFA sh1 = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[dec1.decision]);
		assertSame(sh0.invokingReturnStates, sh1.invokingReturnStates);

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ParserRuleContext ctxNorm = new ParserRuleContext(ParserRuleContext.EMPTY, invNorm.stateNumber);
		ParserRuleContext ctxOptChain = new ParserRuleContext(ctxNorm, invOpt.stateNumber);
		ParserRuleContext ctxOrphan = new ParserRuleContext(null, invOpt.stateNumber);

		sim.optimize_tail_calls = true;
		assertSame(ctxNorm, InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, table, ctxOptChain));
		assertEquals(folNorm.stateNumber, InvokingReturnStateSupport.resolveReturnStateSlow(sim, table, ctxNorm));
		assertSame(ParserRuleContext.EMPTY, InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, table, ctxOrphan));
		assertEquals(PredictionContext.EMPTY_FULL_STATE_KEY,
			InvokingReturnStateSupport.resolveReturnStateSlow(sim, table, ParserRuleContext.EMPTY));

		sim.optimize_tail_calls = false;
		assertSame(ctxOptChain, InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, table, ctxOptChain));
		assertEquals(folOpt.stateNumber, InvokingReturnStateSupport.resolveReturnStateSlow(sim, table, ctxOptChain));

		sim.optimize_tail_calls = true;
		int[] shortTable = new int[1];
		assertSame(ctxNorm, InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, shortTable, ctxNorm));
		assertEquals(folNorm.stateNumber, InvokingReturnStateSupport.resolveReturnStateSlow(sim, shortTable, ctxNorm));

		atn.invalidateClosureTables();
		assertNull(atn.shadowFullDfas);
		assertNotNull(ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[0]));

		// Deterministic structural-epoch race behind shadowFullDfaLock: stale getOrCreate must return null and leave shadowFullDfas null
		atn.invalidateClosureTables();
		final java.util.concurrent.CountDownLatch raceStarted = new java.util.concurrent.CountDownLatch(1);
		final java.util.concurrent.atomic.AtomicReference<ShadowFullDFA> racedResult =
			new java.util.concurrent.atomic.AtomicReference<ShadowFullDFA>();
		final java.util.concurrent.atomic.AtomicReference<Throwable> racedError =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread raceThread;
		synchronized (atn.shadowFullDfaLock) {
			raceThread = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						raceStarted.countDown();
						racedResult.set(ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[0]));
					}
					catch (Throwable t) {
						racedError.set(t);
					}
				}
			});
			raceThread.start();
			assertTrue(raceStarted.await(15, java.util.concurrent.TimeUnit.SECONDS));
			long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
			while (raceThread.getState() != Thread.State.BLOCKED && raceThread.isAlive() && System.nanoTime() - deadline < 0L) {
				Thread.yield();
			}
			atn.bumpStructuralEpoch();
		}
		raceThread.join(15_000L);
		assertFalse("raceThread hung", raceThread.isAlive());
		assertNull(racedError.get());
		assertNull("stale ShadowFullDFA.getOrCreate after epoch bump must return null", racedResult.get());
		assertNull("stale ShadowFullDFA.getOrCreate must not publish shadowFullDfas", atn.shadowFullDfas);
	}

	@Test
	public void testConcurrentAccessAndWarmCustomStreamOrphanAndEofGuards() throws Exception {
		final ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		final ATN atn = fx.atn;
		final ParserRuleContext ctx1 = fx.ctxR1Via1(), ctx2 = fx.ctxR1Via2();

		// 4-thread concurrent cold+warm prediction stress
		ExecutorService exec = Executors.newFixedThreadPool(4);
		try {
			final CountDownLatch start = new CountDownLatch(1);
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(exec.submit(new Callable<Integer>() {
					@Override
					public Integer call() throws Exception {
						start.await();
						ParserATNSimulator localSim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);
						int sum = 0;
						for (int i = 0; i < 100; i++) {
							boolean use1 = (tid & 1) == 0;
							TokenStream in = use1
								? ((i & 1) == 0 ? primedStream(1, 2) : primedStream(1, 3, 2))
								: ((i & 1) == 0 ? primedStream(1, 3) : primedStream(1, 3, 3));
							int expected = (i & 1) == 0 ? 1 : 2;
							int alt = ShadowFullDFA.predict(localSim, atn.decisionToDFA[1], in, 0, use1 ? ctx1 : ctx2, false);
							if (alt != expected) {
								throw new AssertionError("Expected " + expected + " but got " + alt);
							}
							sum += alt;
						}
						return sum;
					}
				}));
			}
			start.countDown();
			for (Future<Integer> f : futures) {
				assertTrue(f.get() > 0);
			}
		}
		finally {
			exec.shutdownNow();
		}

		// Orphan frames, BufferedTokenStream, custom CommonToken subclass bailout, immediate accept, EOF loop
		DFA dfa = atn.decisionToDFA[1];
		ParserATNSimulator sim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);
		BufferedTokenStream bts = bufferedStream(1, 2);
		bts.fill();
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, bts, 0, ctx1, false));
		assertEquals(0, bts.index());

		assertEquals(1, ShadowFullDFA.predict(sim, dfa, primedStream(1, 2), 0, new ParserRuleContext(null, fx.r1CallD), false));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, primedStream(1, 2), 0, new ParserRuleContext(null, fx.r0Call1), false));

		Token customTok = new CommonToken(1, "a") { };
		CommonTokenStream customCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), customTok)));
		customCts.fill();
		int altCustom = ShadowFullDFA.predict(sim, dfa, customCts, 0, ctx1, false);
		assertEquals(ATN.INVALID_ALT_NUMBER, altCustom);

		ContextSensitiveFixture accFx = new ContextSensitiveFixture(true);
		ShadowFullDFA accSh = ShadowFullDFA.getOrCreate(accFx.atn, accFx.atn.decisionToDFA[1]);
		DFAState immediateAccept = new DFAState(accSh.shadowDfa, new ATNConfigSet());
		immediateAccept.setAcceptState(new AcceptStateInfo(1));
		accSh.shadowDfa.s0full.set(immediateAccept);
		assertEquals(1, ShadowFullDFA.predict(
			new ParserATNSimulator(dummyParser(accFx.atn, primedStream(1)), accFx.atn),
			accFx.atn.decisionToDFA[1], primedStream(1), 0, ctx1, false));

		ContextSensitiveFixture eofFx = new ContextSensitiveFixture(true);
		ShadowFullDFA eofSh = ShadowFullDFA.getOrCreate(eofFx.atn, eofFx.atn.decisionToDFA[1]);
		DFAState eofS0 = new DFAState(eofSh.shadowDfa, new ATNConfigSet());
		eofS0.setTarget(Token.EOF, eofS0);
		eofSh.shadowDfa.s0full.set(eofS0);
		CommonTokenStream empty = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		empty.fill();
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(
			new ParserATNSimulator(dummyParser(eofFx.atn, empty), eofFx.atn),
			eofFx.atn.decisionToDFA[1], empty, 0, ctx1, false));
	}

	@Test
	public void testStaleStructuralEpochRejectionAcrossWarmInstallGrowAndReturnTable() {
		ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		ATN atn = fx.atn;
		DFA dfa1 = atn.decisionToDFA[1];
		ParserATNSimulator sim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);
		ParserRuleContext ctx1 = fx.ctxR1Via1();

		// 1. Warm up ShadowFullDFA at epoch E, then bump structuralEpoch directly (simulating pre-clear window)
		assertEquals(1, ShadowFullDFA.predict(sim, dfa1, primedStream(1, 2), 0, ctx1, false));
		ShadowFullDFA staleShadow = ShadowFullDFA.getOrCreate(atn, dfa1);
		assertNotNull(staleShadow);
		int oldEpoch = atn.structuralEpoch();
		assertEquals(oldEpoch, staleShadow.structuralEpoch);
		assertEquals(1, ShadowFullDFA.tryWarmPredict(sim, dfa1, primedStream(1, 2), 0, ctx1, false));

		atn.bumpStructuralEpoch();
		int newEpoch = atn.structuralEpoch();
		assertTrue(newEpoch != oldEpoch);

		// tryWarmPredict MUST reject staleShadow immediately
		assertEquals("tryWarmPredict must reject ShadowFullDFA from stale structuralEpoch",
			ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa1, primedStream(1, 2), 0, ctx1, false));

		// resolveInvokingReturnStates MUST ignore stale entries and rebuild fresh table
		AtomicReferenceArray<ShadowFullDFA> tables = atn.shadowFullDfas;
		assertNotNull(tables);
		int[] rebuilt = ShadowFullDFA.resolveInvokingReturnStates(atn, tables, newEpoch);
		assertNotSame("resolveInvokingReturnStates must not reuse stale-epoch invokingReturnStates",
			staleShadow.invokingReturnStates, rebuilt);
		assertNotSame(staleShadow.invokingReturnStates, ShadowFullDFA.resolveInvokingReturnStates(atn, null, newEpoch));
		assertNotSame(staleShadow.invokingReturnStates,
			ShadowFullDFA.resolveInvokingReturnStates(atn, new AtomicReferenceArray<ShadowFullDFA>(2), newEpoch));

		// getOrInstallInSlot (via getOrCreate) MUST NOT return staleShadow; replaces slot with fresh structuralEpoch
		ShadowFullDFA refreshed = ShadowFullDFA.getOrCreate(atn, dfa1);
		assertNotNull(refreshed);
		assertNotSame(staleShadow, refreshed);
		assertEquals(newEpoch, refreshed.structuralEpoch);
		assertNotSame(staleShadow.invokingReturnStates, refreshed.invokingReturnStates);

		// resolveInvokingReturnStates with mixed stale (slot 0) + fresh (slot 1) reuses slot 1's table
		AtomicReferenceArray<ShadowFullDFA> mixed = new AtomicReferenceArray<ShadowFullDFA>(2);
		mixed.set(0, staleShadow);
		mixed.set(1, refreshed);
		assertSame("resolveInvokingReturnStates must reuse matching-epoch table after skipping stale slot",
			refreshed.invokingReturnStates, ShadowFullDFA.resolveInvokingReturnStates(atn, mixed, newEpoch));

		// allocateOrGrowAndGet MUST drop stale slots while preserving fresh slots & reusing fresh invokingReturnStates
		atn.shadowFullDfas = mixed;
		DFA grownDfa = new DFA(atn.decisionToDFA[0].atnStartState, 4);
		ShadowFullDFA grownEntry = ShadowFullDFA.getOrCreate(atn, grownDfa);
		assertNotNull(grownEntry);
		assertEquals(newEpoch, grownEntry.structuralEpoch);
		assertEquals(5, atn.shadowFullDfas.length());
		assertNull("stale slot 0 must be filtered out during allocateOrGrowAndGet", atn.shadowFullDfas.get(0));
		assertSame("fresh slot 1 must be preserved during allocateOrGrowAndGet", refreshed, atn.shadowFullDfas.get(1));
		assertSame("new slot must reuse fresh slot 1 invokingReturnStates",
			refreshed.invokingReturnStates, grownEntry.invokingReturnStates);

		// allocateOrGrowAndGet when ALL existing slots are stale must drop them & allocate fresh invokingReturnStates
		AtomicReferenceArray<ShadowFullDFA> allStale = new AtomicReferenceArray<ShadowFullDFA>(2);
		allStale.set(0, staleShadow);
		atn.shadowFullDfas = allStale;
		ShadowFullDFA grownFresh = ShadowFullDFA.getOrCreate(atn, new DFA(atn.decisionToDFA[0].atnStartState, 5));
		assertNotNull(grownFresh);
		assertNull(atn.shadowFullDfas.get(0));
		assertNotSame(staleShadow.invokingReturnStates, grownFresh.invokingReturnStates);
	}

	@Test(timeout = 15000)
	public void testDebugGuardsNullParserPrecedenceAndConcurrentEpochRaces() throws Exception {
		ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		ATN atn = fx.atn;
		DFA dfa1 = atn.decisionToDFA[1];
		ParserATNSimulator sim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);
		ParserRuleContext ctx1 = fx.ctxR1Via1();

		// 1. tryWarmPredict rejects when snapshotStartState() is true (e.g., ProfilingATNSimulator)
		assertEquals(1, ShadowFullDFA.predict(sim, dfa1, primedStream(1, 2), 0, ctx1, false));
		ParserATNSimulator snapSim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn) {
			@Override protected boolean snapshotStartState() { return true; }
		};
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(snapSim, dfa1, primedStream(1, 2), 0, ctx1, false));

		// 2. Null parser on precedence DFA exercises filterPrec == (precedence && sim.parser != null) FALSE branch!
		ATNTestHelpers.AtnBuilder pb = AtnBuilder.parser(4);
		RuleStartState r0 = pb.rule(0);
		r0.isPrecedenceRule = true;
		StarLoopEntryState loop = new StarLoopEntryState();
		loop.ruleIndex = 0;
		loop.precedenceRuleDecision = true;
		BasicState body = pb.basic(0);
		LoopEndState end = new LoopEndState();
		end.ruleIndex = 0;
		StarLoopbackState back = new StarLoopbackState();
		back.ruleIndex = 0;
		loop.loopBackState = back;
		end.loopBackState = back;
		pb.atn.addState(loop);
		pb.atn.addState(end);
		pb.atn.addState(back);
		pb.atn.defineDecisionState(loop);
		eps(r0, loop);
		eps(loop, body);
		atom(body, back, 1);
		eps(loop, end);
		eps(end, r0.stopState);
		eps(back, loop);
		ATN precAtn = pb.build();
		DFA precDfa = precAtn.decisionToDFA[0];
		ParserATNSimulator nullParserSim = new ParserATNSimulator(null, precAtn);
		CommonTokenStream precTs = primedStream(1, 2);
		precTs.consume(); // index = 1 != startIndex = 0 -> exercises input.index() != startIndex seek!
		int precAlt = ShadowFullDFA.predict(nullParserSim, precDfa, precTs, 0, ParserRuleContext.emptyContext(), true);
		assertEquals(ATN.INVALID_ALT_NUMBER, precAlt);
		assertEquals(1, precTs.index());

		// 3. Concurrent structural-epoch invalidation race during ShadowFullDFA.getOrCreate (in-slot + grow)
		//    and concurrent s0full CAS race in resolveOrBuildStart!
		final ATN raceAtn = new ContextSensitiveFixture(true).atn;
		final DFA raceDfa = raceAtn.decisionToDFA[1];
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final CyclicBarrier bar = new CyclicBarrier(2);
		Thread bumper = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 200; i++) {
						bar.await(15, TimeUnit.SECONDS);
						raceAtn.bumpStructuralEpoch();
						raceAtn.bumpStructuralEpoch();
						bar.await(15, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) { err.set(t); }
			}
		});
		bumper.start();
		boolean bHung = false;
		try {
			for (int i = 0; i < 200; i++) {
				if ((i & 1) == 0) {
					raceAtn.shadowFullDfas = null; // exercises allocateOrGrowAndGet
				}
				else {
					raceAtn.shadowFullDfas = new AtomicReferenceArray<ShadowFullDFA>(raceAtn.decisionToDFA.length); // exercises getOrInstallInSlot
				}
				bar.await(15, TimeUnit.SECONDS);
				ShadowFullDFA.getOrCreate(raceAtn, raceDfa);
				bar.await(15, TimeUnit.SECONDS);
			}
			bumper.join(15_000L);
		}
		finally {
			bHung = bumper.isAlive();
			if (bHung) bumper.interrupt();
		}
		assertFalse("shadow epoch bumper hung", bHung);
		if (err.get() != null) throw new AssertionError(err.get());

		// 4. Concurrent 2-thread cold ShadowFullDFA.predict on freshly cleared shadow exercises s0full CAS loss & addShadowState races!
		final ContextSensitiveFixture s0Fx = new ContextSensitiveFixture(true);
		final DFA s0Dfa = s0Fx.atn.decisionToDFA[1];
		final CyclicBarrier s0Bar = new CyclicBarrier(2);
		final ParserATNSimulator simA = new ParserATNSimulator(dummyParser(s0Fx.atn, primedStream(1, 2)), s0Fx.atn);
		final ParserATNSimulator simB = new ParserATNSimulator(dummyParser(s0Fx.atn, primedStream(1, 2)), s0Fx.atn);
		Thread predT = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 32; i++) {
						s0Bar.await(15, TimeUnit.SECONDS);
						ShadowFullDFA.predict(simB, s0Dfa, primedStream(1, 2), 0, s0Fx.ctxR1Via1(), false);
						s0Bar.await(15, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) { err.set(t); }
			}
		});
		predT.start();
		boolean pHung = false;
		try {
			for (int i = 0; i < 32; i++) {
				s0Fx.atn.shadowFullDfas = null;
				s0Bar.await(15, TimeUnit.SECONDS);
				ShadowFullDFA.predict(simA, s0Dfa, primedStream(1, 2), 0, s0Fx.ctxR1Via1(), false);
				s0Bar.await(15, TimeUnit.SECONDS);
			}
			predT.join(15_000L);
		}
		finally {
			pHung = predT.isAlive();
			if (pHung) predT.interrupt();
		}
		assertFalse("shadow predict racer hung", pHung);
		if (err.get() != null) throw new AssertionError(err.get());
	}

	@Test(timeout = 15000)
	public void deterministicShadowConflictProbeAndLockStepEpochRaces() throws Exception {
		ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		final ATN atn = fx.atn;
		final DFA dfa = atn.decisionToDFA[1];
		ParserATNSimulator sim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn);

		// 1. ShadowFullDFA.addShadowState L942-943 (sdfa.states becomes non-empty during conflictDetector.detect)
		//    and L935 false (configs already has conflictInfo set)
		atn.shadowFullDfas = null;
		final ShadowFullDFA probeShadow = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(probeShadow);
		assertTrue(probeShadow.shadowDfa.states.isEmpty());
		final ATNState st0 = atn.states.get(0);
		final ATNConfigSet hookConfigs = new ATNConfigSet() {
			@Override
			public void setConflictInfo(ConflictInfo conflictInfo) {
				if (probeShadow.shadowDfa.states.isEmpty()) {
					probeShadow.shadowDfa.addState(new DFAState(probeShadow.shadowDfa, new ATNConfigSet().clone(true)));
				}
				super.setConflictInfo(conflictInfo);
			}
		};
		hookConfigs.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_FULL));
		hookConfigs.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_FULL));
		Class<?>[] addSig = new Class<?>[] {
			ParserATNSimulator.class, ShadowFullDFA.class, ATNConfigSet.class, PredictionContextCache.class
		};
		DFAState added = (DFAState) ReflectTestSupport.invokeStatic(
			ShadowFullDFA.class, "addShadowState", addSig, sim, probeShadow, hookConfigs, new PredictionContextCache());
		assertNotNull(added);

		ATNConfigSet preConflicted = new ATNConfigSet();
		preConflicted.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_FULL));
		preConflicted.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_FULL));
		java.util.BitSet bs = new java.util.BitSet();
		bs.set(1); bs.set(2);
		preConflicted.setConflictInfo(new ConflictInfo(bs, true));
		assertNotNull(ReflectTestSupport.invokeStatic(
			ShadowFullDFA.class, "addShadowState", addSig, sim, probeShadow, preConflicted, new PredictionContextCache()));

		// 2. ShadowFullDFA.tryWarmPredict non-base simulator bypass (L268-269)
		ParserATNSimulator snapshotSim = new ParserATNSimulator(dummyParser(atn, primedStream(1, 2)), atn) {
			@Override
			protected boolean snapshotStartState() {
				return true;
			}
		};
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(snapshotSim, dfa, primedStream(1, 2), 0, fx.ctxR1Via1(), false));

		// 3. Deterministic ATNState hook inside resolveInvokingReturnStates hitting allocateOrGrowAndGet (L235)
		//    and getOrInstallInSlot (L188 & L203 CAS loss with winner) with zero thread scheduling jitter!
		final int[] hookMode = new int[] { 0 };
		final ATN hookAtn = new ContextSensitiveFixture(true).atn;
		final DFA hookDfa = hookAtn.decisionToDFA[1];
		final ShadowFullDFA staleWinner = ShadowFullDFA.getOrCreate(hookAtn, hookDfa);
		assertNotNull(staleWinner);
		hookDfa.clear(); // staleWinner now has stale clearEpoch relative to hookDfa!
		ATNState hookState = new ATNState() {
			@Override
			public int getStateType() {
				return BASIC;
			}
			@Override
			public int getNumberOfTransitions() {
				int m = hookMode[0];
				if (m != 0) {
					hookMode[0] = 0;
					if (m == 1) {
						hookDfa.clear(); // allocateOrGrowAndGet L235 dfa.getClearEpoch() != epoch!
					}
					else if (m == 2) {
						hookAtn.bumpStructuralEpoch(); // allocateOrGrowAndGet L235 structuralEpoch != !
					}
					else if (m == 3) {
						// Install a stale-epoch winner in the slot before compareAndSet -> L203 CAS loss!
						hookAtn.shadowFullDfas.set(hookDfa.decision, staleWinner);
					}
				}
				return super.getNumberOfTransitions();
			}
		};
		hookState.ruleIndex = 0;
		hookAtn.addState(hookState);

		// L235 clearEpoch mismatch during allocateOrGrowAndGet
		hookAtn.shadowFullDfas = null;
		hookMode[0] = 1;
		assertNull(ShadowFullDFA.getOrCreate(hookAtn, hookDfa));
		// L235 structuralEpoch mismatch during allocateOrGrowAndGet
		hookAtn.shadowFullDfas = null;
		hookMode[0] = 2;
		assertNull(ShadowFullDFA.getOrCreate(hookAtn, hookDfa));
		// L203 CAS loss in getOrInstallInSlot with stale-epoch winner -> returns null
		hookAtn.shadowFullDfas = new AtomicReferenceArray<ShadowFullDFA>(hookAtn.decisionToDFA.length);
		hookMode[0] = 3;
		assertNull(ShadowFullDFA.getOrCreate(hookAtn, hookDfa));
		hookAtn.shadowFullDfas = null;
	}

	@Test
	public void shadowFullDfaRemainingExpandAcceptAndStartBranches() throws Exception {
		ContextSensitiveFixture fx = new ContextSensitiveFixture(true);
		ATN atn = fx.atn;
		DFA dfa = atn.decisionToDFA[0];
		CommonTokenStream ts = primedStream(1, 2);
		Parser p = dummyParser(atn, ts);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		ShadowFullDFA sdfa = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(sdfa);

		// 1. L477: walkWarmGeneric context-step reaches accept state at input.index() == startIndex (false branch!)
		ATNConfigSet nonAccCs = new ATNConfigSet();
		nonAccCs.add(ATNConfig.create(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState ctxStepS0 = new DFAState(sdfa.shadowDfa, nonAccCs.clone(true));
		ctxStepS0.setContextSensitive(atn);
		ctxStepS0.setContextSymbol(1);
		DFAState ctxAccTarget = new DFAState(sdfa.shadowDfa, nonAccCs.clone(true));
		ctxAccTarget.setAcceptState(new AcceptStateInfo(1));
		ParserRuleContext ctxVia1 = fx.ctxR1Via1();
		ctxStepS0.setContextTarget(sim.getReturnState(ctxVia1), ctxAccTarget);
		sdfa.shadowDfa.s0full.set(ctxStepS0);
		org.antlr.v4.runtime.BufferedTokenStream bufTs = new org.antlr.v4.runtime.BufferedTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, bufTs, 0, ctxVia1, false));
		assertEquals(0, bufTs.index());
		sdfa.shadowDfa.s0full.set(null);

		// 3. L615: re-entrant ShadowFullDFA.expand inside semantic predicate while active ThreadScratchPool session
		//    is held causes inner expand to populate ts.shadowExpand before outer finally runs!
		final ATN reentAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rr0 = new RuleStartState(); rr0.ruleIndex = 0;
		RuleStopState rs0 = new RuleStopState(); rs0.ruleIndex = 0; rr0.stopState = rs0;
		BasicBlockStartState rdec = new BasicBlockStartState(); rdec.ruleIndex = 0;
		BlockEndState rbe = new BlockEndState(); rbe.ruleIndex = 0; rdec.endState = rbe; rbe.startState = rdec;
		BasicState ra1Pre = new BasicState(); ra1Pre.ruleIndex = 0;
		BasicState ra1 = new BasicState(); ra1.ruleIndex = 0;
		BasicState ra2 = new BasicState(); ra2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { rr0, rs0, rdec, rbe, ra1Pre, ra1, ra2 }) reentAtn.addState(st);
		reentAtn.defineDecisionState(rdec);
		eps(rr0, rdec);
		eps(rdec, ra1Pre);
		ra1Pre.addTransition(new PredicateTransition(ra1, 0, 0, false));
		atom(ra1, rbe, 1);
		eps(rdec, ra2); atom(ra2, rbe, 1);
		eps(rbe, rs0);
		reentAtn.ruleToStartState = new RuleStartState[] { rr0 };
		reentAtn.ruleToStopState = new RuleStopState[] { rs0 };
		reentAtn.decisionToDFA = new DFA[] { new DFA(rdec, 0) };
		ATNDeserializationOptimizer.freezeAndFinalize(reentAtn);
		final boolean[] didReenter = new boolean[] { false };
		final ParserATNSimulator[] rSimHolder = new ParserATNSimulator[1];
		Parser reentParser = new Parser(primedStream(1)) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "ReentShadow.g4"; }
			@Override public ATN getATN() { return reentAtn; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext _localctx, int ruleIndex, int predIndex) {
				if (!didReenter[0]) {
					didReenter[0] = true;
					reentAtn.shadowFullDfas = null;
					assertEquals(1, ShadowFullDFA.predict(
						rSimHolder[0], reentAtn.decisionToDFA[0], primedStream(1), 0, ParserRuleContext.EMPTY, false));
				}
				return true;
			}
		};
		reentParser.removeErrorListeners();
		rSimHolder[0] = new ParserATNSimulator(reentParser, reentAtn);
		rSimHolder[0].force_global_context = true;
		assertEquals(1, rSimHolder[0].adaptivePredict(primedStream(1), 0, ParserRuleContext.EMPTY));
		assertTrue(didReenter[0]);

		// 4. L670: precedence == true && sim.parser == null inside ShadowFullDFA.resolveOrBuildStart (filterPrec = false!)
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState(); pr0.ruleIndex = 0; pr0.isPrecedenceRule = true;
		RuleStopState ps0 = new RuleStopState(); ps0.ruleIndex = 0; pr0.stopState = ps0;
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; sle.precedenceRuleDecision = true;
		LoopEndState le = new LoopEndState(); le.ruleIndex = 0;
		BasicState arm = new BasicState(); arm.ruleIndex = 0;
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 0;
		precAtn.addState(pr0); precAtn.addState(ps0); precAtn.addState(sle);
		precAtn.addState(le); precAtn.addState(arm); precAtn.addState(slb);
		precAtn.defineDecisionState(sle);
		pr0.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new PrecedencePredicateTransition(arm, 2));
		sle.addTransition(new EpsilonTransition(le));
		arm.addTransition(new AtomTransition(slb, 1));
		slb.addTransition(new EpsilonTransition(sle));
		le.addTransition(new EpsilonTransition(ps0));
		precAtn.ruleToStartState = new RuleStartState[] { pr0 };
		precAtn.ruleToStopState = new RuleStopState[] { ps0 };
		ATNDeserializationOptimizer.freezeAndFinalize(precAtn);
		precAtn.clearDFA();
		DFA precDfa = precAtn.decisionToDFA[0];
		ShadowFullDFA precSdfa = ShadowFullDFA.getOrCreate(precAtn, precDfa);
		assertNotNull(precSdfa);
		ParserATNSimulator nullParserSim = new ParserATNSimulator(null, precAtn);
		ShadowFullDFA.ExpandScratch ex = new ShadowFullDFA.ExpandScratch();
		ex.bind(nullParserSim, precSdfa, nullParserSim.obtainContextCache(), ParserRuleContext.EMPTY);
		Class<?>[] rbsSig = new Class<?>[] { ShadowFullDFA.ExpandScratch.class, ParserRuleContext.class, int.class };
		DFAState precNullParserStart = (DFAState) ReflectTestSupport.invokeStatic(
			ShadowFullDFA.class, "resolveOrBuildStart", rbsSig, ex, ParserRuleContext.EMPTY, 0);
		assertNotNull(precNullParserStart);
		ex.unbind();

		// 4. L791: t == IntStream.EOF && hasMoreContext && reach.getDipsIntoOuterContext() && result == reach!
		//    Alt 1 matches tok 1 -> Atom(EOF) -> mid -> eps -> stop0 (all configs in RuleStopState so filterEofStopStates returns reach == result!);
		//    Alt 2 matches tok 1 -> atom(3) -> stop0 so state after tok 1 is non-accept, then stepAndLink runs on EOF!
		CommonTokenStream oneTokTs = primedStream(1); // LA(1)=1, LA(2)=EOF!
		ATNTestHelpers.AtnBuilder eb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState er0 = eb.rule(0), er1 = eb.rule(1);
		BasicBlockStartState edec = eb.block(0);
		BasicState ea1 = eb.basic(0), eAfter1 = eb.basic(0), eMid = eb.basic(0);
		BasicState ea2 = eb.basic(0), ea2b = eb.basic(0);
		ATNTestHelpers.eps(er0, edec);
		ATNTestHelpers.eps(edec, ea1); ATNTestHelpers.eps(edec, ea2);
		ATNTestHelpers.atom(ea1, eAfter1, 1);
		eAfter1.addTransition(new AtomTransition(eMid, Token.EOF));
		ATNTestHelpers.eps(eMid, edec.endState);
		ATNTestHelpers.atom(ea2, ea2b, 1);
		ATNTestHelpers.atom(ea2b, edec.endState, 3);
		ATNTestHelpers.eps(edec.endState, er0.stopState);
		BasicState ec1 = eb.basic(1), ef1 = eb.basic(1);
		ATNTestHelpers.eps(er1, ec1);
		ec1.addTransition(new RuleTransition(er0, 0, 0, ef1));
		ATNTestHelpers.eps(er0.stopState, ef1);
		ATNTestHelpers.eps(ef1, er1.stopState);
		ATN eAtn = eb.build();
		ATNDeserializationOptimizer.freezeAndFinalize(eAtn);
		eAtn.clearDFA();
		ParserATNSimulator eSim = new ParserATNSimulator(dummyParser(eAtn, oneTokTs), eAtn);
		ParserRuleContext eOuter = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, -1), ec1.stateNumber);
		assertEquals(1, ShadowFullDFA.predict(eSim, eAtn.decisionToDFA[0], oneTokTs, 0, eOuter, false));
	}
}
