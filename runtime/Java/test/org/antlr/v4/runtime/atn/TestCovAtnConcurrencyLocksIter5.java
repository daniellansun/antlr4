/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.BitSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 deterministic monitor-synchronized coverage tests closing
 * double-checked-lock and mid-build invalidation paths in
 * {@link ATNStaticSummary}, {@link ContextFollowAnalyzer},
 * {@link ATNLl1TableSupport}, {@link LexerModeMinterms},
 * {@link AtnOptRegistry}, {@link DfaEvictor}, and
 * {@link FlatParserDfaBuilder}.
 */
public class TestCovAtnConcurrencyLocksIter5 {

	private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(15L);
	private static final long JOIN_MILLIS = 15_000L;

	private static void awaitBlocked(Thread t) {
		long deadline = System.nanoTime() + WAIT_NANOS;
		while (t.getState() != Thread.State.BLOCKED && t.isAlive() && System.nanoTime() - deadline < 0L) {
			Thread.yield();
		}
		assertEquals("Expected worker thread to block on monitor", Thread.State.BLOCKED, t.getState());
	}

	private static void joinBounded(Thread t, AtomicReference<Throwable> err) throws Exception {
		t.join(JOIN_MILLIS);
		assertFalse("Worker thread did not finish within timeout", t.isAlive());
		if (err.get() != null) {
			throw new AssertionError("Worker thread failed", err.get());
		}
	}

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildSimpleLexerAtn(boolean withPredicate) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState mode0 = new TokensStartState();
		addState(atn, mode0, -1);
		atn.modeToStartState.add(mode0);
		atn.defineDecisionState(mode0);

		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicState b0 = new BasicState();
		addState(atn, b0, 0);

		mode0.addTransition(new EpsilonTransition(r0));
		if (withPredicate) {
			BasicState predSt = new BasicState();
			addState(atn, predSt, 0);
			r0.addTransition(new PredicateTransition(predSt, 0, 0, false));
			predSt.addTransition(new RangeTransition(b0, 'a', 'z'));
		}
		else {
			r0.addTransition(new RangeTransition(b0, 'a', 'z'));
		}
		b0.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.modeToDFA = new DFA[] { new DFA(mode0, 0) };
		atn.decisionToDFA = new DFA[] { atn.modeToDFA[0] };
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static ATN buildMinimalParserAtn(int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);

		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 0);
		addState(atn, end, 0);
		atn.defineDecisionState(dec);

		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		addState(atn, alt1, 0);
		addState(atn, alt2, 0);

		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		alt1.addTransition(new AtomTransition(end, 1));
		alt2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static ATN buildPrecedenceParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		r0.isPrecedenceRule = true;
		RuleStartState rMain = new RuleStartState();
		RuleStopState sMain = new RuleStopState();
		rMain.stopState = sMain;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		addState(atn, rMain, 1);
		addState(atn, sMain, 1);

		BasicState callR0 = new BasicState();
		BasicState followMain = new BasicState();
		addState(atn, callR0, 1);
		addState(atn, followMain, 1);
		rMain.addTransition(new EpsilonTransition(callR0));
		callR0.addTransition(new RuleTransition(r0, 0, 0, followMain));
		followMain.addTransition(new AtomTransition(sMain, 3));
		s0.addTransition(new EpsilonTransition(followMain));

		BasicState atom = new BasicState();
		StarLoopEntryState loop = new StarLoopEntryState();
		loop.precedenceRuleDecision = true;
		StarBlockStartState blk = new StarBlockStartState();
		BlockEndState blkEnd = new BlockEndState();
		blk.endState = blkEnd;
		StarLoopbackState loopback = new StarLoopbackState();
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.loopBackState = loopback;
		loop.loopBackState = loopback;
		addState(atn, atom, 0);
		addState(atn, loop, 0);
		addState(atn, blk, 0);
		addState(atn, blkEnd, 0);
		addState(atn, loopback, 0);
		addState(atn, loopEnd, 0);
		atn.defineDecisionState(loop);
		atn.defineDecisionState(blk);

		BasicState pArm = new BasicState();
		BasicState tArm = new BasicState();
		BasicState pArm2 = new BasicState();
		BasicState tArm2 = new BasicState();
		addState(atn, pArm, 0);
		addState(atn, tArm, 0);
		addState(atn, pArm2, 0);
		addState(atn, tArm2, 0);

		r0.addTransition(new EpsilonTransition(atom));
		atom.addTransition(new AtomTransition(loop, 1));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(loopEnd));
		blk.addTransition(new EpsilonTransition(pArm));
		blk.addTransition(new EpsilonTransition(pArm2));
		pArm.addTransition(new PrecedencePredicateTransition(tArm, 2));
		tArm.addTransition(new AtomTransition(blkEnd, 2));
		pArm2.addTransition(new PrecedencePredicateTransition(tArm2, 4));
		tArm2.addTransition(new AtomTransition(blkEnd, 4));
		blkEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loop));
		loopEnd.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0, rMain };
		atn.ruleToStopState = new RuleStopState[] { s0, sMain };
		atn.decisionToDFA = new DFA[] { new DFA(loop, 0), new DFA(blk, 1) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		return atn;
	}

	@Test
	public void testDoubleCheckedLocksAtnStaticSummaryContextFollowAndLl1() throws Exception {
		// 1. ATNStaticSummary.initContextFollowTable double-checked hit (L440).
		final ATN pAtn1 = buildMinimalParserAtn(4);
		final ATNStaticSummary sum1 = pAtn1.getStaticSummary();
		assertNotNull(sum1);
		final AtomicReference<ContextFollowAnalyzer.ContextFollowTable> t2Cft = new AtomicReference<>();
		final AtomicReference<Throwable> err1 = new AtomicReference<>();
		Thread w1;
		synchronized (sum1) {
			w1 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						t2Cft.set(sum1.getOrCreateContextFollowTable(pAtn1));
					}
					catch (Throwable ex) {
						err1.set(ex);
					}
				}
			});
			w1.start();
			awaitBlocked(w1);
			assertNotNull(sum1.getOrCreateContextFollowTable(pAtn1));
		}
		joinBounded(w1, err1);
		assertSame(sum1.contextFollowTable, t2Cft.get());

		// 2. ContextFollowAnalyzer.probe returning INVALID_ALT_NUMBER when initContextFollowTable returns null (L562).
		final ATN pAtn2 = buildMinimalParserAtn(4);
		final ATNStaticSummary sum2 = pAtn2.getStaticSummary();
		assertNotNull(sum2);
		final ParserATNSimulator sim2 = new ParserATNSimulator(null, pAtn2);
		final AtomicInteger probeRes = new AtomicInteger(-99);
		final AtomicReference<Throwable> err2 = new AtomicReference<>();
		Thread w2;
		synchronized (sum2) {
			w2 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						probeRes.set(ContextFollowAnalyzer.probe(sim2, 0, ParserRuleContext.EMPTY, 1));
					}
					catch (Throwable ex) {
						err2.set(ex);
					}
				}
			});
			w2.start();
			awaitBlocked(w2);
			pAtn2.bumpStructuralEpoch();
		}
		joinBounded(w2, err2);
		assertEquals(ATN.INVALID_ALT_NUMBER, probeRes.get());

		// 3. ContextFollowAnalyzer.ContextFollowTable.computeDecision stale epoch inside lock (L128-129).
		final ATN pAtn3 = buildMinimalParserAtn(4);
		final ATNStaticSummary sum3 = pAtn3.getStaticSummary();
		assertNotNull(sum3);
		final ContextFollowAnalyzer.ContextFollowTable cft3 = sum3.getOrCreateContextFollowTable(pAtn3);
		assertNotNull(cft3);
		final ParserATNSimulator sim3 = new ParserATNSimulator(null, pAtn3);
		final AtomicInteger cftRes = new AtomicInteger(-99);
		final AtomicReference<Throwable> err3 = new AtomicReference<>();
		Thread w3;
		synchronized (cft3) {
			w3 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						cftRes.set(cft3.lookup(sim3, sum3, 0, ParserRuleContext.EMPTY, 1));
					}
					catch (Throwable ex) {
						err3.set(ex);
					}
				}
			});
			w3.start();
			awaitBlocked(w3);
			pAtn3.bumpStructuralEpoch();
		}
		joinBounded(w3, err3);
		assertEquals(ATN.INVALID_ALT_NUMBER, cftRes.get());

		// 4. ATNLl1TableSupport double-checked locks: L81, L155, L162, L275.
		final ATN precAtn = buildPrecedenceParserAtn();
		assertNotNull(precAtn.getStaticSummary());
		precAtn.ll1Table = new ATN.Ll1Table(new byte[10], 5, 2);
		final AtomicReference<Throwable> err4 = new AtomicReference<>();
		Thread w4;
		synchronized (precAtn.precedenceLL1Lock) {
			w4 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						ATNLl1TableSupport.cachePrecedenceAlt(precAtn, 0, 0, 1, 2);
					}
					catch (Throwable ex) {
						err4.set(ex);
					}
				}
			});
			w4.start();
			awaitBlocked(w4);
			ATNLl1TableSupport.cachePrecedenceAlt(precAtn, 0, 0, 1, 1);
		}
		joinBounded(w4, err4);
		assertEquals(1, precAtn.cachedPrecedenceAlt(0, 0, 1));

		final AtomicReference<Throwable> err4b = new AtomicReference<>();
		Thread w4b;
		synchronized (precAtn.precedenceLL1Lock) {
			w4b = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						ATNLl1TableSupport.cachePrecedenceAlt(precAtn, 0, 0, 2, 1);
					}
					catch (Throwable ex) {
						err4b.set(ex);
					}
				}
			});
			w4b.start();
			awaitBlocked(w4b);
			precAtn.bumpStructuralEpoch();
		}
		joinBounded(w4b, err4b);
		assertEquals(0, precAtn.cachedPrecedenceAlt(0, 0, 2));

		final ATN precAtn2 = buildPrecedenceParserAtn();
		final ATNStaticSummary precSum2 = precAtn2.getStaticSummary();
		assertNotNull(precSum2);
		assertNotNull(precSum2.sharedPrecedenceTemplates());
		precAtn2.precedenceLL1 = null;
		final AtomicReference<Throwable> err4c = new AtomicReference<>();
		Thread w4c;
		synchronized (precAtn2.precedenceLL1Lock) {
			w4c = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						ATNLl1TableSupport.mergePrecedenceFromSummary(precAtn2, precSum2);
					}
					catch (Throwable ex) {
						err4c.set(ex);
					}
				}
			});
			w4c.start();
			awaitBlocked(w4c);
			ATNLl1TableSupport.mergePrecedenceFromSummary(precAtn2, precSum2);
		}
		joinBounded(w4c, err4c);
		assertNotNull(precAtn2.precedenceLL1);

		final ATN sumAtn = buildMinimalParserAtn(4);
		sumAtn.staticSummary = null;
		final AtomicReference<ATNStaticSummary> sumOut = new AtomicReference<>();
		final AtomicReference<Throwable> err4d = new AtomicReference<>();
		Thread w4d;
		synchronized (sumAtn.ll1Lock) {
			w4d = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						sumOut.set(ATNLl1TableSupport.computeStaticSummarySlow(sumAtn));
					}
					catch (Throwable ex) {
						err4d.set(ex);
					}
				}
			});
			w4d.start();
			awaitBlocked(w4d);
			assertNotNull(sumAtn.getStaticSummary());
		}
		joinBounded(w4d, err4d);
		assertSame(sumAtn.staticSummary, sumOut.get());
	}

	@Test
	public void testDoubleCheckedLocksMintermsRegistryAndEvictor() throws Exception {
		// 1. LexerModeMinterms L265 (NO_MINTERMS), L315 (epoch mismatch inside lock), L318 (sparse already created).
		ATN noMintAtn = buildSimpleLexerAtn(false);
		noMintAtn.getOptRegistry().publishModeMinterms(0, null);
		LexerATNSimulator noMintSim = new LexerATNSimulator(null, noMintAtn);
		DFA noMintDfa = noMintAtn.modeToDFA[0];
		DFAState ns0 = new DFAState(noMintDfa, new ATNConfigSet());
		ns0.stateNumber = 0;
		assertFalse(LexerModeMinterms.recordEdge(noMintSim, ns0, 200, ns0));

		final ATN mAtn1 = buildSimpleLexerAtn(false);
		final DFA mDfa1 = mAtn1.modeToDFA[0];
		final DFAState ms0 = new DFAState(mDfa1, new ATNConfigSet());
		ms0.stateNumber = 0;
		mDfa1.states.put(ms0, ms0);
		mDfa1.s0.set(ms0);
		final LexerMintermEdgeCache cache1 = LexerModeMinterms.getOrCreateEdgeCache(mAtn1, 0, mDfa1, ms0, mDfa1.getClearEpoch());
		assertNotNull(cache1);
		final AtomicInteger spStatus1 = new AtomicInteger(-99);
		final AtomicReference<Throwable> err5a = new AtomicReference<>();
		Thread w5a;
		synchronized (cache1) {
			w5a = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						spStatus1.set(LexerModeMinterms.putSparseEdgeStatus(cache1, ms0, 0, ms0));
					}
					catch (Throwable ex) {
						err5a.set(ex);
					}
				}
			});
			w5a.start();
			awaitBlocked(w5a);
			mDfa1.clear();
		}
		joinBounded(w5a, err5a);
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, spStatus1.get());

		final ATN mAtn2 = buildSimpleLexerAtn(false);
		final DFA mDfa2 = mAtn2.modeToDFA[0];
		final DFAState ms2 = new DFAState(mDfa2, new ATNConfigSet());
		ms2.stateNumber = 0;
		mDfa2.states.put(ms2, ms2);
		mDfa2.s0.set(ms2);
		final LexerMintermEdgeCache cache2 = LexerModeMinterms.getOrCreateEdgeCache(mAtn2, 0, mDfa2, ms2, mDfa2.getClearEpoch());
		assertNotNull(cache2);
		final AtomicInteger spStatus2 = new AtomicInteger(-99);
		final AtomicReference<Throwable> err5b = new AtomicReference<>();
		Thread w5b;
		synchronized (cache2) {
			w5b = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						spStatus2.set(LexerModeMinterms.putSparseEdgeStatus(cache2, ms2, 0, ms2));
					}
					catch (Throwable ex) {
						err5b.set(ex);
					}
				}
			});
			w5b.start();
			awaitBlocked(w5b);
			assertEquals(LexerMintermEdgeCache.PUT_INSERTED, LexerModeMinterms.putSparseEdgeStatus(cache2, ms2, 1, ms2));
		}
		joinBounded(w5b, err5b);
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, spStatus2.get());

		// 2. AtnOptRegistry L600 (clearNonAsciiSidecar), L622 (initFlatParserState), L781, L809 (true + false).
		final ATN lexAtn = buildSimpleLexerAtn(false);
		final AtnOptRegistry reg = lexAtn.getOptRegistry();
		final Object dummySidecar = new Object();
		assertTrue(reg.publishNonAsciiSidecar(0, dummySidecar));
		final AtomicReference<Throwable> err6 = new AtomicReference<>();
		Thread w6;
		synchronized (reg) {
			w6 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						reg.clearNonAsciiSidecar(0);
					}
					catch (Throwable ex) {
						err6.set(ex);
					}
				}
			});
			w6.start();
			awaitBlocked(w6);
			reg.compareAndClearNonAsciiSidecar(0, dummySidecar);
		}
		joinBounded(w6, err6);
		assertNull(reg.getNonAsciiSidecar(0));

		final ATN pAtn = buildMinimalParserAtn(4);
		final AtnOptRegistry pReg = pAtn.getOptRegistry();
		final AtomicReference<FlatParserDfaTable.FlatParserState> fpOut = new AtomicReference<>();
		final AtomicReference<Throwable> err7 = new AtomicReference<>();
		Thread w7;
		synchronized (pReg) {
			w7 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						fpOut.set(pReg.getOrCreateFlatParserState());
					}
					catch (Throwable ex) {
						err7.set(ex);
					}
				}
			});
			w7.start();
			awaitBlocked(w7);
			assertNotNull(pReg.getOrCreateFlatParserState());
		}
		joinBounded(w7, err7);
		assertSame(pReg.flatParserState, fpOut.get());

		final ATN freeLex = buildSimpleLexerAtn(false);
		final AtnOptRegistry freeReg = freeLex.getOptRegistry();
		final AtomicBoolean predFreeOut = new AtomicBoolean(false);
		final AtomicReference<Throwable> err8a = new AtomicReference<>();
		Thread w8a;
		synchronized (freeReg) {
			w8a = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						predFreeOut.set(freeReg.isLexerModePredFree(0));
					}
					catch (Throwable ex) {
						err8a.set(ex);
					}
				}
			});
			w8a.start();
			awaitBlocked(w8a);
			assertTrue(freeReg.isLexerModePredFree(0));
		}
		joinBounded(w8a, err8a);
		assertTrue(predFreeOut.get());

		final AtomicBoolean lineFreeTrueOut = new AtomicBoolean(false);
		final AtomicReference<Throwable> err8b = new AtomicReference<>();
		Thread w8b;
		synchronized (freeReg) {
			w8b = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						lineFreeTrueOut.set(freeReg.isLexerAllModesLineFree());
					}
					catch (Throwable ex) {
						err8b.set(ex);
					}
				}
			});
			w8b.start();
			awaitBlocked(w8b);
			assertTrue(freeReg.isLexerAllModesLineFree());
		}
		joinBounded(w8b, err8b);
		assertTrue(lineFreeTrueOut.get());

		final ATN predLex = buildSimpleLexerAtn(true);
		final AtnOptRegistry predReg = predLex.getOptRegistry();
		final AtomicBoolean lineFreeFalseOut = new AtomicBoolean(true);
		final AtomicReference<Throwable> err8c = new AtomicReference<>();
		Thread w8c;
		synchronized (predReg) {
			w8c = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						lineFreeFalseOut.set(predReg.isLexerAllModesLineFree());
					}
					catch (Throwable ex) {
						err8c.set(ex);
					}
				}
			});
			w8c.start();
			awaitBlocked(w8c);
			assertFalse(predReg.isLexerAllModesLineFree());
		}
		joinBounded(w8c, err8c);
		assertFalse(lineFreeFalseOut.get());

		// 3. DfaEvictor L155 + AtnOptRegistry L678 & DfaEvictor L168.
		final ATN evAtn1 = buildMinimalParserAtn(4);
		final AtnOptRegistry evReg1 = evAtn1.getOptRegistry();
		final AtomicReference<Throwable> err9a = new AtomicReference<>();
		Thread w9a;
		synchronized (evReg1) {
			w9a = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						evAtn1.setMaxDfaStates(64, DfaEvictionPolicy.DEFAULT);
					}
					catch (Throwable ex) {
						err9a.set(ex);
					}
				}
			});
			w9a.start();
			awaitBlocked(w9a);
			evAtn1.bumpStructuralEpoch();
		}
		joinBounded(w9a, err9a);
		assertEquals(64, evAtn1.getMaxDfaStates());

		final ATN evAtn2 = buildMinimalParserAtn(4);
		evAtn2.getOptRegistry();
		final AtomicReference<Throwable> err9b = new AtomicReference<>();
		Thread w9b;
		synchronized (evAtn2.shadowFullDfaLock) {
			w9b = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						evAtn2.setMaxDfaStates(96, DfaEvictionPolicy.DEFAULT);
					}
					catch (Throwable ex) {
						err9b.set(ex);
					}
				}
			});
			w9b.start();
			awaitBlocked(w9b);
			evAtn2.bumpStructuralEpoch();
		}
		joinBounded(w9b, err9b);
		assertEquals(96, evAtn2.getMaxDfaStates());
	}

	@Test
	public void testFlatParserDfaBuilderLockedAndMidBuildClearPaths() throws Exception {
		// 1. L201: tryBuildAndPublish returns early when edgeTick advances while blocked on slot.
		final ATN atn1 = buildMinimalParserAtn(4);
		final DFA dfa1 = atn1.decisionToDFA[0];
		final AtnOptRegistry reg1 = atn1.getOptRegistry();
		reg1.flatAtnQuiescent = true;
		final FlatParserDfaTable.DecisionSlot slot1 = reg1.getOrCreateFlatParserState().getOrCreateSlot(0);
		assertNotNull(slot1);
		slot1.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
		final AtomicReference<Throwable> err1 = new AtomicReference<>();
		Thread w1;
		synchronized (slot1) {
			w1 = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						FlatParserDfaBuilder.onWarmMultiHit(atn1, dfa1);
					}
					catch (Throwable ex) {
						err1.set(ex);
					}
				}
			});
			w1.start();
			awaitBlocked(w1);
			slot1.edgeTick++;
		}
		joinBounded(w1, err1);
		assertNull(reg1.getFlatParserDfa(0));

		// 2. L233 (else { slot.buildState = STATE_WARMING; }) & L216 (clearGen mismatch mid-build).
		for (int mode = 0; mode < 3; mode++) {
			final int hookMode = mode;
			final AtomicBoolean hookFired = new AtomicBoolean(false);
			final AtomicReference<FlatParserDfaTable.DecisionSlot> slotRef = new AtomicReference<>();
			final ATN atn = new ATN(ATNType.PARSER, 4);
			RuleStartState r0 = new RuleStartState();
			RuleStopState s0r = new RuleStopState();
			r0.stopState = s0r;
			RuleStartState r1 = new RuleStartState();
			RuleStopState s1r = new RuleStopState();
			r1.stopState = s1r;
			addState(atn, r0, 0);
			addState(atn, s0r, 0);
			addState(atn, r1, 1);
			addState(atn, s1r, 1);

			ATNState hookState = new ATNState() {
				@Override
				public int getStateType() {
					return BASIC;
				}

				@Override
				public int getNumberOfTransitions() {
					FlatParserDfaTable.DecisionSlot sl = slotRef.get();
					if (sl != null && hookFired.compareAndSet(false, true)) {
						if (hookMode == 0) {
							sl.edgeTick++;
						}
						else if (hookMode == 1) {
							atn.bumpStructuralEpoch();
						}
						else {
							atn.clearFlatParserDfa(0);
						}
					}
					return super.getNumberOfTransitions();
				}
			};
			addState(atn, hookState, 0);
			hookState.addTransition(new RuleTransition(r1, 1, 0, s0r));

			BasicBlockStartState dec = new BasicBlockStartState();
			BlockEndState end = new BlockEndState();
			dec.endState = end;
			addState(atn, dec, 1);
			addState(atn, end, 1);
			atn.defineDecisionState(dec);
			BasicState a1 = new BasicState();
			BasicState a2 = new BasicState();
			addState(atn, a1, 1);
			addState(atn, a2, 1);
			r0.addTransition(new EpsilonTransition(hookState));
			r1.addTransition(new EpsilonTransition(dec));
			dec.addTransition(new EpsilonTransition(a1));
			dec.addTransition(new EpsilonTransition(a2));
			a1.addTransition(new AtomTransition(end, 1));
			a2.addTransition(new AtomTransition(end, 2));
			end.addTransition(new EpsilonTransition(s1r));
			s1r.addTransition(new EpsilonTransition(s0r));

			atn.ruleToStartState = new RuleStartState[] { r0, r1 };
			atn.ruleToStopState = new RuleStopState[] { s0r, s1r };
			DFA dfa = new DFA(dec, 0);
			atn.decisionToDFA = new DFA[] { dfa };
			atn.freezeStatesSnapshot();
			assertNotNull(atn.getStaticSummary());

			DFAState[] chain = new DFAState[17];
			for (int i = 0; i < 17; i++) {
				ATNConfigSet cs = new ATNConfigSet();
				cs.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL));
				cs = cs.clone(true);
				chain[i] = new DFAState(dfa, cs);
				chain[i].stateNumber = i;
			}
			for (int i = 0; i < 16; i++) {
				chain[i].setTarget(1, chain[i + 1]);
			}
			ATNConfigSet conflictCs = new ATNConfigSet();
			ATNConfig c1 = ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL);
			ATNConfig c2 = ATNConfig.create(a2, 2, PredictionContext.EMPTY_LOCAL);
			c2.setOuterContextDepth(1);
			conflictCs.add(c1);
			conflictCs.add(c2);
			conflictCs.setConflictInfo(new ConflictInfo(new BitSet(), false));
			conflictCs = conflictCs.clone(true);
			DFAState conflictAccept = new DFAState(dfa, conflictCs);
			conflictAccept.stateNumber = 99;
			conflictAccept.setAcceptState(new AcceptStateInfo(1));
			chain[2].setTarget(2, conflictAccept);
			dfa.s0.set(chain[0]);

			AtnOptRegistry reg = atn.getOptRegistry();
			reg.flatAtnQuiescent = true;
			FlatParserDfaTable.DecisionSlot slot = reg.getOrCreateFlatParserState().getOrCreateSlot(0);
			assertNotNull(slot);
			slot.warmHits = FlatParserDfaBuilder.QUIESCENCE_HITS - 1;
			slotRef.set(slot);
			FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
			assertTrue("Hook ATNState should have fired during buildWithGuards", hookFired.get());
			assertNull(reg.getFlatParserDfa(0));
		}
	}
}
