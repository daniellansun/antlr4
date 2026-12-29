/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link ATNType}, {@link ATNState} subclasses,
 * {@link Transition} subclasses, {@link CodePointTransitions}, state/snapshot
 * freezing and epoch invalidation, {@link ATN} / {@link ATNCacheSupport} /
 * {@link ATNLl1TableSupport} / {@link InvokingReturnStateSupport} / {@link ParserSimulatorColdSupport},
 * {@link ReachConfigSource}, {@link ConcurrentContextInterner}, and
 * {@link PredictionContextCache} / {@link ArrayPredictionContext}.
 */
public class TestATNStatesAndTransitions {

	static BasicState state(int n) {
		BasicState s = new BasicState();
		s.stateNumber = n;
		return s;
	}

	static ATNConfig localCfg(int stateNumber, int alt) {
		return ATNConfig.create(state(stateNumber), alt, PredictionContext.EMPTY_LOCAL);
	}

	static ATNConfig cfg(ATNState s, int alt) {
		return ATNConfig.create(s, alt, PredictionContext.EMPTY_LOCAL);
	}

	static ATNConfig fullCfg(ATNState s, int alt) {
		return ATNConfig.create(s, alt, PredictionContext.EMPTY_FULL);
	}

	static SingletonPredictionContext sc(PredictionContext parent, int rs) {
		return new SingletonPredictionContext(parent, rs);
	}

	static BasicState callAtom(AtnBuilder b, ATNState from, RuleStartState callee, ATNState to, int tok) {
		BasicState f = b.basic(from.ruleIndex);
		call(from, callee, 0, f);
		atom(f, to, tok);
		return f;
	}

	static BasicBlockStartState altBlock(AtnBuilder b, RuleStartState r) {
		BasicBlockStartState blk = b.block(r.ruleIndex);
		eps(r, blk);
		eps(blk.endState, r.stopState);
		return blk;
	}

	static BasicState branchAtom(AtnBuilder b, ATNState from, ATNState to, int tok) {
		BasicState s = b.basic(from.ruleIndex);
		eps(from, s);
		atom(s, to, tok);
		return s;
	}

	private interface IndexedRoundTask {
		void run(int threadIdx, CyclicBarrier barrier) throws Exception;
	}

	private static void runConcurrent(int threads, final IndexedRoundTask task) throws Exception {
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int i = 0; i < threads; i++) {
			final int idx = i;
			pool[i] = new Thread(() -> {
				try {
					task.run(idx, barrier);
				}
				catch (Throwable t) {
					errs[idx] = t;
				}
			});
			pool[i].start();
		}
		try {
			for (int i = 0; i < threads; i++) {
				pool[i].join(15_000L);
				assertFalse("Concurrent test thread " + i + " hung", pool[i].isAlive());
				if (errs[i] != null) {
					throw new AssertionError("Concurrent test failed on thread " + i, errs[i]);
				}
			}
		}
		finally {
			boolean interrupted = false;
			for (Thread t : pool) {
				if (t != null && t.isAlive()) t.interrupt();
			}
			for (Thread t : pool) {
				if (t != null) {
					try {
						t.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private static ATNStaticSummary summaryWithPrec(ATN atn, int stride, ATN.PrecedenceTable... tables) {
		return new ATNStaticSummary(
			atn.structuralEpoch(), 1, 0, 1, stride, 1, 0, 0, 0, null, null, null, null, false, null, tables);
	}

	@Test
	public void atnTypesStatesTransitionsAndCodePointTransitions() {
		assertTrue(ATNType.values().length == 2 && ATNType.valueOf("LEXER") == ATNType.LEXER
			&& ATNType.valueOf("PARSER") == ATNType.PARSER);

		BasicState basic = new BasicState();
		RuleStartState ruleStart = new RuleStartState();
		RuleStopState ruleStop = new RuleStopState();
		BasicBlockStartState dec = new BasicBlockStartState();
		StarLoopbackState starLoop = new StarLoopbackState();
		StarLoopEntryState starEntry = new StarLoopEntryState();
		TokensStartState tokensStart = new TokensStartState();
		ATNState[] samples = new ATNState[] {
			basic, ruleStart, ruleStop, new BlockEndState(), new PlusBlockStartState(),
			new StarBlockStartState(), dec, new PlusLoopbackState(), starLoop, starEntry,
			new LoopEndState(), tokensStart
		};
		int[] types = new int[] {
			ATNState.BASIC, ATNState.RULE_START, ATNState.RULE_STOP, ATNState.BLOCK_END,
			ATNState.PLUS_BLOCK_START, ATNState.STAR_BLOCK_START, ATNState.BLOCK_START,
			ATNState.PLUS_LOOP_BACK, ATNState.STAR_LOOP_BACK, ATNState.STAR_LOOP_ENTRY,
			ATNState.LOOP_END, ATNState.TOKEN_START
		};
		for (int i = 0; i < samples.length; i++) {
			assertEquals(types[i], samples[i].getStateType());
		}

		assertTrue(basic.getStateNumber() == ATNState.INVALID_STATE_NUMBER
			&& basic.getNonStopStateNumber() == basic.stateNumber && ruleStop.getNonStopStateNumber() == -1
			&& !basic.isNonGreedyExitState() && !ruleStart.isPrecedenceRule && !starEntry.precedenceRuleDecision
			&& String.valueOf(basic.stateNumber).equals(basic.toString()) && tokensStart.decision == -1
			&& ATNState.serializationNames.contains("BASIC") && ATNState.INVALID_TYPE == 0);
		dec.decision = 2;
		dec.nonGreedy = true;
		dec.sll = true;
		assertTrue(dec.decision == 2 && dec.nonGreedy && dec.sll);
		eps(starLoop, starEntry);
		assertSame(starEntry, starLoop.getLoopEntryState());

		BasicState a = state(3);
		BasicState b = state(3);
		assertTrue(a.equals(b) && a.hashCode() == b.hashCode());
		b.stateNumber = 4;
		assertFalse(a.equals(b) || a.equals("x"));

		BasicState s = state(1);
		BasicState t = state(2);
		EpsilonTransition e = eps(s, t);
		assertTrue(s.getNumberOfTransitions() == 1 && s.transition(0) == e
			&& s.onlyHasEpsilonTransitions() && s.getTransitions().length == 1);
		AtomTransition atomTr = new AtomTransition(t, 'x');
		s.addTransition(0, atomTr);
		assertFalse(s.onlyHasEpsilonTransitions());
		s.setTransition(0, e);
		assertSame(e, s.removeTransition(0));
		s.setRuleIndex(5);
		assertEquals(5, s.ruleIndex);

		assertFalse(s.isOptimized());
		s.addOptimizedTransition(atomTr);
		assertTrue(s.isOptimized() && s.getNumberOfOptimizedTransitions() == 1 && s.getOptimizedTransition(0) == atomTr);
		s.setOptimizedTransition(0, e);
		assertSame(e, s.getOptimizedTransition(0));
		s.removeOptimizedTransition(0);
		assertEquals(0, s.getNumberOfOptimizedTransitions());
		assertThrows(IllegalStateException.class, () -> new BasicState().setOptimizedTransition(0, e));
		assertThrows(IllegalStateException.class, () -> new BasicState().removeOptimizedTransition(0));

		// All Transition subclasses & CodePointTransitions
		AtomTransition at = new AtomTransition(t, 'z');
		RangeTransition rt = new RangeTransition(t, 'a', 'c');
		IntervalSet iset = IntervalSet.of('a');
		iset.add('c');
		SetTransition st = new SetTransition(t, iset);
		NotSetTransition nst = new NotSetTransition(t, IntervalSet.of('a'));
		WildcardTransition wt = new WildcardTransition(t);
		@SuppressWarnings("deprecation")
		RuleTransition depRt = new RuleTransition(ruleStart, 3, t);
		RuleTransition ruleTr = new RuleTransition(ruleStart, 3, 2, t);
		PredicateTransition pt = new PredicateTransition(t, 1, 2, true);
		PrecedencePredicateTransition ppt = new PrecedencePredicateTransition(t, 4);
		ActionTransition act1 = new ActionTransition(t, 1);
		ActionTransition act2 = new ActionTransition(t, 1, 5, true);
		assertTrue(e.getSerializationType() == Transition.EPSILON && e.isEpsilon() && !e.matches(1, 0, 100)
			&& e.outermostPrecedenceReturn() == -1 && e.label() == null && "epsilon".equals(e.toString())
			&& new EpsilonTransition(t, 7).outermostPrecedenceReturn() == 7
			&& at.getSerializationType() == Transition.ATOM && at.matches('z', 0, 0xFFFF)
			&& !at.matches('y', 0, 0xFFFF) && IntervalSet.of('z').equals(at.label()) && String.valueOf((int) 'z').equals(at.toString())
			&& rt.getSerializationType() == Transition.RANGE && rt.matches('b', 0, 0xFFFF)
			&& !rt.matches('d', 0, 0xFFFF) && IntervalSet.of('a', 'c').equals(rt.label()) && rt.toString().contains("..")
			&& st.getSerializationType() == Transition.SET && st.matches('a', 0, 0xFFFF)
			&& !st.matches('b', 0, 0xFFFF) && !st.matches('0', 0, 0xFFFF) && st.label() == iset && st.toString() != null
			&& new SetTransition(t, null).set.contains(Token.INVALID_TYPE)
			&& nst.getSerializationType() == Transition.NOT_SET && nst.matches('b', 0, 100)
			&& !nst.matches('a', 0, 100) && !nst.matches(200, 0, 100) && nst.toString().startsWith("~")
			&& wt.getSerializationType() == Transition.WILDCARD && wt.matches(5, 1, 10)
			&& !wt.matches(0, 1, 10) && !wt.matches(999, 1, 10) && ".".equals(wt.toString())
			&& depRt.precedence == 0 && depRt.ruleIndex == 3 && depRt.followState == t
			&& ruleTr.getSerializationType() == Transition.RULE && ruleTr.isEpsilon()
			&& !ruleTr.matches(1, 0, 10) && ruleTr.precedence == 2 && ruleTr.target == ruleStart
			&& pt.getSerializationType() == Transition.PREDICATE && pt.isEpsilon() && !pt.matches(1, 0, 10)
			&& pt instanceof AbstractPredicateTransition && pt.toString().contains("pred_")
			&& pt.getPredicate().ruleIndex == 1 && pt.getPredicate().predIndex == 2 && pt.getPredicate().isCtxDependent
			&& ppt.getSerializationType() == Transition.PRECEDENCE && ppt.isEpsilon()
			&& !ppt.matches(1, 0, 10) && ppt.getPredicate().precedence == 4 && ppt.toString().contains(">=")
			&& act1.actionIndex == -1 && !act1.isCtxDependent && act2.getSerializationType() == Transition.ACTION
			&& act2.isEpsilon() && !act2.matches(1, 0, 10) && act2.actionIndex == 5 && act2.toString().startsWith("action_"));

		assertThrows(NullPointerException.class, () -> new AtomTransition(null, 1));
		int smp = 0x1F600;
		RangeTransition bmpRange = (RangeTransition) CodePointTransitions.createWithCodePointRange(t, 'a', 'z');
		assertTrue(Transition.EPSILON == 1 && Transition.PRECEDENCE == 10
			&& Transition.serializationNames != null && Transition.serializationTypes.containsKey(AtomTransition.class)
			&& ((AtomTransition) CodePointTransitions.createWithCodePoint(t, 'A')).label == 'A'
			&& ((SetTransition) CodePointTransitions.createWithCodePoint(t, smp)).set.contains(smp)
			&& bmpRange.from == 'a' && bmpRange.to == 'z'
			&& CodePointTransitions.createWithCodePointRange(t, smp, smp + 10) instanceof SetTransition);
	}

	@Test
	public void stateFreezePureLeafSnapshotAndEpochInvalidation() {
		BasicState st = new BasicState();
		BasicState t1 = state(1);
		BasicState t2 = state(2);
		BasicState t3 = state(3);
		eps(st, t1);
		eps(st, t2);
		st.freezeOptimizedTransitions();
		assertTrue(st.getNumberOfOptimizedTransitions() == 2 && st.getOptimizedTransition(0).target == t1
			&& st.getOptimizedTransition(1).target == t2 && st.frozenOptimizedTransitions()[0] == st.getOptimizedTransition(0));
		st.addOptimizedTransition(new EpsilonTransition(t3));
		assertTrue(st.isOptimized() && st.getNumberOfOptimizedTransitions() == 1 && st.getOptimizedTransition(0).target == t3);
		st.freezeOptimizedTransitions();
		assertEquals(1, st.getNumberOfOptimizedTransitions());

		BasicState emptySt = new BasicState();
		emptySt.freezeOptimizedTransitions();
		assertEquals(0, emptySt.getNumberOfOptimizedTransitions());

		RuleStopState rsNonEps = new RuleStopState();
		atom(rsNonEps, t1, 1);
		ReflectTestSupport.setField(rsNonEps, "optimizedTransitions", Collections.<Transition>emptyList());
		rsNonEps.freezeOptimizedTransitions();
		BasicState bsNonEps = new BasicState();
		atom(bsNonEps, t1, 1);
		ReflectTestSupport.setField(bsNonEps, "optimizedTransitions", Collections.<Transition>emptyList());
		bsNonEps.freezeOptimizedTransitions();
		assertTrue(!rsNonEps.onlyHasEpsilonTransitions() && !rsNonEps.pureLeaf && bsNonEps.pureLeaf);

		ATN snapAtn = new ATN(ATNType.PARSER, 4);
		BasicState s0 = new BasicState();
		BasicState s1 = new BasicState();
		snapAtn.addState(s0);
		snapAtn.addState(s1);
		assertTrue(snapAtn.statesSnapshot == null && snapAtn.getCachedState(0) == s0);
		snapAtn.freezeStatesSnapshot();
		assertTrue(snapAtn.statesSnapshot.length == 2 && snapAtn.getCachedState(0) == s0 && snapAtn.getCachedState(1) == s1);
		assertThrows(IndexOutOfBoundsException.class, () -> snapAtn.getCachedState(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> snapAtn.getCachedState(99));

		ATN scratch = new ATN(ATNType.PARSER, 2);
		BasicState pre = new BasicState();
		scratch.addState(pre);
		scratch.removeState(pre);
		assertNull(scratch.states.get(pre.stateNumber));

		snapAtn.removeState(s1);
		assertNull(snapAtn.statesSnapshot[1]);
		ATNState[] shortSnap = new ATNState[0];
		snapAtn.statesSnapshot = shortSnap;
		snapAtn.removeState(s0);
		assertSame(shortSnap, snapAtn.statesSnapshot);
		BasicState s2 = new BasicState();
		snapAtn.addState(s2);
		assertTrue(snapAtn.statesSnapshot == null && snapAtn.getCachedState(2) == s2);

		AtnBuilder epB = AtnBuilder.parser(2);
		BasicState e0 = epB.basic(0);
		BasicState e1 = epB.basic(0);
		BasicState e2 = epB.basic(0);
		eps(e0, e1);
		e0.freezeOptimizedTransitions();
		for (int pass = 0; pass < 2; pass++) {
			if (pass == 1) {
				e0.addOptimizedTransition(new EpsilonTransition(e1));
			}
			int ep = epB.atn.structuralEpoch();
			atom(e0, e2, 1);
			int ep2 = epB.atn.structuralEpoch();
			e0.setTransition(1, new AtomTransition(e2, 2));
			int ep3 = epB.atn.structuralEpoch();
			e0.removeTransition(1);
			assertTrue(ep2 > ep && ep3 > ep2 && epB.atn.structuralEpoch() > ep3);
		}
		BasicState detached = new BasicState();
		eps(detached, e1);
		detached.addOptimizedTransition(new EpsilonTransition(e1));
		atom(detached, e2, 1);
		detached.setTransition(1, new AtomTransition(e2, 2));
		detached.removeTransition(1);
		assertEquals(1, detached.getNumberOfTransitions());
	}

	@Test
	public void atnCacheSupportReachConfigSourceAndConcurrentRaces() throws Exception {
		ReachConfigSource rcs = new ReachConfigSource();
		rcs.reset(new ATNConfigSet());
		rcs.appendContext(5, new PredictionContextCache());
		assertEquals(0, rcs.size());

		IntervalSet mat = ATNLl1TableSupport.materializeTokenIntervalSet(new long[] { (1L << 1) | (1L << 3) }, 0, 1, 64);
		assertTrue(mat.contains(1) && mat.contains(3) && !mat.contains(2)
			&& ATNLl1TableSupport.materializeTokenIntervalSet(new long[] { 1L << 1 }, 0, 1, -1).contains(1));

		ATN pAtn = buildParserAorB();
		int stride = pAtn.maxTokenType + 1;
		ATN.PrecedenceTable pt = new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, false);
		pt.data[1] = 2;
		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { pt };
		ATNLl1TableSupport.cachePrecedenceAlt(pAtn, 0, 0, 1, 2);
		ATNLl1TableSupport.cachePrecedenceAlt(pAtn, 0, 5, 1, 2);

		ATN.PrecedenceTable ptShared = new ATN.PrecedenceTable(new byte[10], 5, 2, true);
		ATNStaticSummary sameSum = summaryWithPrec(pAtn, 5, ptShared);
		pAtn.precedenceLL1 = sameSum.sharedPrecedenceTemplates();
		ATNLl1TableSupport.mergePrecedenceFromSummary(pAtn, sameSum);
		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { ptShared, null };
		ATNLl1TableSupport.mergePrecedenceFromSummary(pAtn, summaryWithPrec(pAtn, 5, ptShared, null));
		ptShared.data[1] = 2;
		ATNLl1TableSupport.cachePrecedenceAlt(pAtn, 0, 0, 1, 2);

		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { pt };
		ATNLl1TableSupport.mergePrecedenceFromSummary(pAtn, summaryWithPrec(pAtn, stride,
			new ATN.PrecedenceTable(new byte[10], stride + 2, 2, true),
			new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, true)));
		assertEquals(2, pAtn.precedenceLL1.length);

		AtnBuilder rb = AtnBuilder.parser(2);
		rb.atn.addState(null);
		RuleStartState rr0 = rb.rule(0);
		BasicState cNull = rb.basic(0);
		BasicState cNeg = rb.basic(0);
		BasicState cMax = rb.basic(0);
		call(cNull, rr0, 0, rr0.stopState).followState = null;
		call(cNeg, rr0, 0, state(-1));
		call(cMax, rr0, 0, state(Integer.MAX_VALUE));
		int[] retTable = InvokingReturnStateSupport.buildInvokingReturnStates(rb.buildRaw());
		assertTrue(retTable[cNull.stateNumber] == Integer.MIN_VALUE
			&& retTable[cNeg.stateNumber] == Integer.MIN_VALUE
			&& retTable[cMax.stateNumber] == Integer.MIN_VALUE);

		BasicState callSt = new BasicState();
		callSt.ruleIndex = 0;
		pAtn.addState(callSt);
		call(callSt, pAtn.ruleToStartState[0], 0, pAtn.ruleToStopState[0]);
		ParserATNSimulator pSim = new ParserATNSimulator(pAtn);
		pSim.optimize_tail_calls = true;
		ParserRuleContext oobCtx = new ParserRuleContext(ParserRuleContext.EMPTY, callSt.stateNumber);
		int[] minRet = new int[callSt.stateNumber + 1];
		Arrays.fill(minRet, Integer.MIN_VALUE);
		assertTrue(InvokingReturnStateSupport.skipOptimizedTailCallsFast(pSim, new int[1], ParserRuleContext.EMPTY) == ParserRuleContext.EMPTY
			&& InvokingReturnStateSupport.skipOptimizedTailCallsFast(pSim, new int[1], oobCtx) == oobCtx
			&& InvokingReturnStateSupport.skipOptimizedTailCallsFast(pSim, minRet, oobCtx) == oobCtx
			&& InvokingReturnStateSupport.resolveReturnStateSlow(pSim, new int[] { 5 }, new ParserRuleContext(ParserRuleContext.EMPTY, 0)) == 5
			&& InvokingReturnStateSupport.resolveReturnStateSlow(pSim, new int[] { 5 }, ParserRuleContext.EMPTY) == PredictionContext.EMPTY_FULL_STATE_KEY
			&& InvokingReturnStateSupport.resolveReturnStateSlow(pSim, minRet, oobCtx) == pAtn.ruleToStopState[0].stateNumber
			&& InvokingReturnStateSupport.resolveReturnStateSlow(pSim, new int[1], oobCtx) == pAtn.ruleToStopState[0].stateNumber);

		CommonTokenStream cts = primedStream(1);
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(pSim, cts, -1, ParserRuleContext.EMPTY));
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(pSim, cts, 99, ParserRuleContext.EMPTY));
		assertNotNull(pAtn.getStaticSummary());
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(pSim, cts, 0, ParserRuleContext.EMPTY));
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(pSim, cts, 99, ParserRuleContext.EMPTY));
		assertNotNull(ConcurrentContextInterner.initForATN(pAtn));
		assertNotNull(ConcurrentContextInterner.initForATN(pAtn));

		new ATN(ATNType.PARSER, 2).ensureStaticLl1Seeded();
		AtnBuilder noDfaB = AtnBuilder.parser(2);
		RuleStartState nd0 = noDfaB.rule(0);
		atom(nd0, nd0.stopState, 1);
		noDfaB.buildRaw().ensureStaticLl1Seeded();

		ATN lexAtn = buildLexerMatchA();
		DFAState dsA = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		DFAState dsB = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		assertTrue(LexerPredEdgeTable.getOrCreate(lexAtn, -1, dsA, 0) != null
			&& LexerPredEdgeTable.getOrCreate(lexAtn, 0, dsA, 0) != null
			&& LexerPredEdgeTable.getOrCreate(lexAtn, 0, dsB, 0) != null
			&& LexerPredEdgeTable.getOrCreate(lexAtn, 0, dsB, 1) != null
			&& LexerPredEdgeTable.getOrCreate(lexAtn, 99, dsA, 0) != null
			&& lexAtn.getLexerPredEdgeTable(-1, dsA, 0) == null
			&& lexAtn.getLexerPredEdgeTable(150, dsA, 0) == null
			&& lexAtn.getLexerPredEdgeTable(0, dsA, 999) == null);
		lexAtn.clearDFA();
		lexAtn.clearDFA();

		ContextIdentityMap sharedVis = new ContextIdentityMap(8);
		PredictionContext d1 = sc(PredictionContext.EMPTY_FULL, 1);
		assertNotNull(pAtn.getCachedContext(sc(d1, 2), sharedVis));
		assertSame(pAtn.getCachedContext(d1, sharedVis), pAtn.getCachedContext(d1, sharedVis));
		assertNotNull(pAtn.getCachedContext(new ArrayPredictionContext(
			new PredictionContext[] { d1, sc(PredictionContext.EMPTY_FULL, 2) }, new int[] { 1, 2 }), sharedVis));
		assertTrue(ATN.denseIndexForPacked(1, null, 3) == -1
			&& ATN.denseIndexForPacked(1, new byte[4], 0) == -1
			&& ATN.denseIndexForPacked((99 << 16) | 1, new byte[4], 3) == -1
			&& pAtn.getLl1Overflow(0, 1) == 0
			&& pAtn.getExpectedTokens(0, null) != null
			&& pAtn.getExpectedTokens(0, ParserRuleContext.EMPTY) != null
			&& pAtn.nextTokens(state(999)) != null);

		// Deterministic lock-handoffs hit double-checked returns & Dekker epoch guards in ATNLl1TableSupport
		final ATN raceAtn = buildParserAorB();
		final int rStride = raceAtn.maxTokenType + 1;
		final ATNStaticSummary rSum = summaryWithPrec(raceAtn, rStride,
			new ATN.PrecedenceTable(new byte[rStride * 2], rStride, 2, true));
		final ATN.PrecedenceTable rMutablePt = new ATN.PrecedenceTable(new byte[rStride * 2], rStride, 2, false);
		final Field seededF = ReflectTestSupport.findField(ATN.class, "staticLl1Seeded");
		runBehindLock(raceAtn.precedenceLL1Lock,
			() -> raceAtn.precedenceLL1 = null,
			() -> ATNLl1TableSupport.mergePrecedenceFromSummary(raceAtn, rSum),
			() -> ATNLl1TableSupport.mergePrecedenceFromSummary(raceAtn, rSum));
		// Stale epoch behind precedenceLL1Lock must NOT publish precedenceLL1 in mergePrecedenceFromSummary or cachePrecedenceAlt
		runBehindLock(raceAtn.precedenceLL1Lock,
			() -> raceAtn.precedenceLL1 = null,
			() -> ATNLl1TableSupport.mergePrecedenceFromSummary(raceAtn, rSum),
			() -> raceAtn.bumpStructuralEpoch());
		assertNull("stale mergePrecedenceFromSummary must not publish after epoch bump", raceAtn.precedenceLL1);
		ATNLl1TableSupport.mergePrecedenceFromSummary(raceAtn, rSum);
		assertNull("summary with stale structuralEpoch must be rejected", raceAtn.precedenceLL1);
		runBehindLock(raceAtn.precedenceLL1Lock,
			() -> raceAtn.precedenceLL1 = null,
			() -> ATNLl1TableSupport.cachePrecedenceAlt(raceAtn, 0, 0, 1, 2),
			() -> raceAtn.bumpStructuralEpoch());
		assertNull("stale cachePrecedenceAlt must not publish after epoch bump", raceAtn.precedenceLL1);
		runBehindLock(raceAtn.ll1Lock,
			raceAtn::invalidateClosureTables,
			raceAtn::getStaticSummary,
			() -> assertNotNull(raceAtn.getStaticSummary()));
		runConcurrent(4, (idx, barrier) -> {
			for (int r = 0; r < 35; r++) {
				if (idx == 0) {
					raceAtn.invalidateClosureTables();
					seededF.setBoolean(raceAtn, false);
					rMutablePt.data[1] = 0;
					raceAtn.precedenceLL1 = new ATN.PrecedenceTable[] { rMutablePt };
				}
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
				assertNotNull(raceAtn.getStaticSummary());
				raceAtn.ensureStaticLl1Seeded();
				ATNLl1TableSupport.cachePrecedenceAlt(raceAtn, 0, 0, 1, 2);
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
			}
		});
	}

	private static void runBehindLock(Object lock, Runnable prepare, Runnable blockedTask, Runnable publish) throws Exception {
		final java.util.concurrent.atomic.AtomicReference<Throwable> workerErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread worker;
		synchronized (lock) {
			prepare.run();
			worker = new Thread(() -> {
				try {
					blockedTask.run();
				}
				catch (Throwable t) {
					workerErr.set(t);
				}
			});
			worker.start();
			long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
			while (worker.getState() != Thread.State.BLOCKED && worker.isAlive() && System.nanoTime() - deadline < 0L) {
				Thread.yield();
			}
			publish.run();
		}
		worker.join(15_000L);
		assertFalse("runBehindLock worker hung", worker.isAlive());
		if (workerErr.get() != null) {
			throw new AssertionError("runBehindLock worker failed", workerErr.get());
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	public void concurrentContextInternerAndPredictionContextCacheBranches() throws Exception {
		ConcurrentContextInterner zeroHalf = new ConcurrentContextInterner(0);
		SingletonPredictionContext sc0 = sc(PredictionContext.EMPTY_LOCAL, 5);
		assertTrue(zeroHalf.intern(sc0) == sc0 && zeroHalf.size() == 1);

		ConcurrentContextInterner interner = new ConcurrentContextInterner(8);
		SingletonPredictionContext scLoc = sc(PredictionContext.EMPTY_LOCAL, 3);
		interner.intern(scLoc);
		interner.intern(sc(PredictionContext.EMPTY_FULL, 3));
		interner.intern(sc(PredictionContext.EMPTY_LOCAL, -2));
		assertTrue(interner.size() >= 3);
		SingletonPredictionContext hcA = new SingletonPredictionContext(scLoc, 10, 77777);
		SingletonPredictionContext hcB = new SingletonPredictionContext(scLoc, 11, 77777);
		assertTrue(interner.intern(hcA) == hcA && interner.intern(hcB) == hcB);

		ConcurrentContextInterner ci = new ConcurrentContextInterner(8);
		SingletonPredictionContext scLoc2 = sc(PredictionContext.EMPTY_LOCAL, 2);
		SingletonPredictionContext scFull2 = sc(PredictionContext.EMPTY_FULL, 2);
		assertTrue(ci.intern(scLoc2) == scLoc2 && ci.intern(scFull2) == scFull2);
		ci.hintMaxState(8);
		AtomicReferenceArray<Object> arr = (AtomicReferenceArray<Object>) ReflectTestSupport.getField(ci, "emptyChildren");
		arr.set(2, sc(PredictionContext.EMPTY_LOCAL, 2));
		arr.set(10, sc(PredictionContext.EMPTY_FULL, 2));
		assertTrue(ci.size() >= 2);

		final ConcurrentContextInterner raceSlot0 = new ConcurrentContextInterner(8);
		raceSlot0.hintMaxState(8);
		runConcurrent(6, (idx, barrier) -> {
			for (int r = 0; r < 140; r++) {
				if (idx == 0) {
					raceSlot0.clear();
					raceSlot0.hintMaxState(8);
				}
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
				if (idx == 0) {
					if ((r & 1) == 0) {
						raceSlot0.hintMaxState(16);
					}
					else {
						raceSlot0.clear();
					}
				}
				else {
					PredictionContext lw = raceSlot0.intern(sc(PredictionContext.EMPTY_LOCAL, (idx == 1) ? (r & 7) : 0));
					assertNotNull(raceSlot0.intern(sc(lw, 100 + (r & 7))));
				}
				barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
			}
		});

		assertFalse(PredictionContextCache.UNCACHED.isOversized(0));
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext p1 = sc(PredictionContext.EMPTY_FULL, 1);
		PredictionContext p2 = sc(PredictionContext.EMPTY_FULL, 2);
		PredictionContext p3 = sc(PredictionContext.EMPTY_FULL, 3);
		PredictionContext pWithEmpty = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, p1 },
			new int[] { PredictionContext.EMPTY_FULL_STATE_KEY, 1 });
		assertTrue(cache.join(PredictionContext.EMPTY_FULL, p1) != null
			&& cache.join(p1, PredictionContext.EMPTY_FULL) != null
			&& cache.join(PredictionContext.EMPTY_FULL, pWithEmpty) != null
			&& cache.join(pWithEmpty, PredictionContext.EMPTY_FULL) != null);
		assertSame(cache.getChild(sc(PredictionContext.EMPTY_FULL, 1), 99),
			cache.getChild(sc(PredictionContext.EMPTY_FULL, 1), 99));

		for (int i = 0; i < 200; i++) {
			PredictionContext xa = sc(PredictionContext.EMPTY_FULL, 10 + i);
			PredictionContext xb = sc(PredictionContext.EMPTY_FULL, 500 + i);
			assertSame(cache.join(xa, xb), cache.join(xb, xa));
		}
		assertTrue(cache.isOversized(4));
		cache.clear();

		// Same-hash ContextTable insertAndRehash collision (L554-555) & JoinCache put/get collisions (L629/635/678)
		for (int i = 0; i < 10; i++) {
			assertNotNull(cache.getAsCached(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 100 + i, 12345)));
		}
		ArrayPredictionContext arrForHash = new ArrayPredictionContext(new PredictionContext[] { p1, p2 }, new int[] { 10, 20 });
		SingletonPredictionContext collSing = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 55, arrForHash.hashCode());
		assertTrue(cache.getAsCached(collSing) == collSing && cache.getAsCachedPair(p1, 10, p2, 20) != null);
		PredictionContext a1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10, 12345);
		PredictionContext b1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11, 12345);
		PredictionContext b2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 12, 12345);
		PredictionContext b3 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 13, 12345);
		assertTrue(cache.join(a1, b1) != null && cache.join(b2, a1) != null
			&& cache.join(a1, b3) != null && cache.join(b1, b2) != null);

		PredictionContextCache.IdentityCommutativePredictionContextOperands op12 =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p1, p2);
		assertTrue(op12.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(p2, p1))
			&& !op12.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(p1, p1))
			&& !op12.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(p3, p1)));

		// 3-level shallow ArrayPredictionContext hits recursive equalsBounded returning >0 (L387-421) & joinArrays i0<n0 (L596-613)
		ArrayPredictionContext sA = new ArrayPredictionContext(
			new PredictionContext[] { sc(PredictionContext.EMPTY_FULL, 1), sc(PredictionContext.EMPTY_FULL, 2) }, new int[] { 10, 20 });
		ArrayPredictionContext sB = new ArrayPredictionContext(
			new PredictionContext[] { sc(PredictionContext.EMPTY_FULL, 1), sc(PredictionContext.EMPTY_FULL, 2) }, new int[] { 10, 20 });
		ArrayPredictionContext mA = new ArrayPredictionContext(new PredictionContext[] { sA, sA }, new int[] { 30, 40 });
		ArrayPredictionContext mB = new ArrayPredictionContext(new PredictionContext[] { sB, sB }, new int[] { 30, 40 });
		assertTrue(new ArrayPredictionContext(new PredictionContext[] { mA, mA }, new int[] { 50, 60 })
			.equals(new ArrayPredictionContext(new PredictionContext[] { mB, mB }, new int[] { 50, 60 })));

		ArrayPredictionContext tailLeft = new ArrayPredictionContext(new PredictionContext[] { p2, p1 }, new int[] { 2, 5 });
		ArrayPredictionContext headRight = new ArrayPredictionContext(new PredictionContext[] { p1, p2 }, new int[] { 1, 2 });
		ArrayPredictionContext mixLeft = new ArrayPredictionContext(new PredictionContext[] { p1, p2, p3 }, new int[] { 1, 4, 6 });
		ArrayPredictionContext mixRight = new ArrayPredictionContext(new PredictionContext[] { p1, p2 }, new int[] { 2, 3 });
		assertTrue(PredictionContext.join(tailLeft, headRight, cache) != null
			&& PredictionContext.join(mixLeft, mixRight, cache) != null);

		for (int round = 0; round < 24; round++) {
			PredictionContext curA = sc(PredictionContext.EMPTY_FULL, 1 + round);
			PredictionContext curB = sc(PredictionContext.EMPTY_FULL, 1 + round);
			for (int d = 0; d < 26; d++) {
				PredictionContext nextA = new ArrayPredictionContext(
					new PredictionContext[] { curA, curB }, new int[] { 20 + d * 2, 21 + d * 2 });
				PredictionContext nextB = new ArrayPredictionContext(
					new PredictionContext[] { curB, curA }, new int[] { 20 + d * 2, 21 + d * 2 });
				curA = nextA;
				curB = nextB;
			}
			assertTrue(curA.equals(curB));
			if (round == 0) {
				assertNotNull(PredictionContext.join(p1, curA, new PredictionContextCache()));
			}
		}
		assertTrue(p1.toStrings(null, 0).length == 1 && PredictionContext.EMPTY_FULL.toStrings(null, 0).length == 1);
	}

	@Test
	public void atnLl1StrideMismatchPublishPrecedenceTailCallNegativeAndLexerPredEdgeTableBranches() {
		// 1. ATNLl1TableSupport: cur.stride != stride in cachePrecedenceAlt + publishPrecedenceLocked branches
		ATN pAtn = buildParserAorB();
		pAtn.ll1Table = new ATN.Ll1Table(new byte[8], 4, 2);
		ATN.PrecedenceTable staleStride = new ATN.PrecedenceTable(new byte[6], 3, 2, false);
		staleStride.data[1] = 1;
		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { staleStride };
		ATNLl1TableSupport.cachePrecedenceAlt(pAtn, 0, 0, 1, 2);
		assertNotSame("mismatched stride table must be replaced", staleStride, pAtn.precedenceLL1[0]);
		assertEquals(4, pAtn.precedenceLL1[0].stride);
		assertEquals(2, pAtn.cachedPrecedenceAlt(0, 0, 1));

		int liveEpoch = pAtn.structuralEpoch();
		ATN.PrecedenceTable[] sentinel = new ATN.PrecedenceTable[] { new ATN.PrecedenceTable(new byte[4], 4, 1, true) };
		synchronized (pAtn.precedenceLL1Lock) {
			ATNLl1TableSupport.publishPrecedenceLocked(pAtn, sentinel, liveEpoch, false);
			assertSame(sentinel, pAtn.precedenceLL1);
			ATNLl1TableSupport.publishPrecedenceLocked(pAtn, new ATN.PrecedenceTable[0], liveEpoch - 1, false);
			assertSame("clearOnMismatch=false must leave existing precedenceLL1 intact on stale epoch", sentinel, pAtn.precedenceLL1);
			ATNLl1TableSupport.publishPrecedenceLocked(pAtn, new ATN.PrecedenceTable[0], liveEpoch - 1, true);
			assertNull("clearOnMismatch=true must clear precedenceLL1 on stale epoch", pAtn.precedenceLL1);
		}

		// 2. InvokingReturnStateSupport: invokingState >= retTable.length, invokingState < 0, and orphan tail-call
		AtnBuilder tb = AtnBuilder.parser(2);
		RuleStartState tr0 = tb.rule(0);
		BasicState tailCallSt = tb.basic(0);
		RuleTransition optTail = call(tailCallSt, tr0, 0, tr0.stopState);
		optTail.tailCall = true;
		optTail.optimizedTailCall = true;
		ATN tAtn = tb.build();
		ParserATNSimulator tSim = new ParserATNSimulator(tAtn);
		tSim.optimize_tail_calls = true;
		int[] retTable = InvokingReturnStateSupport.buildInvokingReturnStates(tAtn);

		// Orphan optimized tail-call context (parent == null) in direct skipOptimizedTailCalls -> EMPTY
		ParserRuleContext orphanTail = new ParserRuleContext(null, tailCallSt.stateNumber);
		assertSame(ParserRuleContext.EMPTY, InvokingReturnStateSupport.skipOptimizedTailCalls(tAtn, orphanTail, true));

		// invokingState >= retTable.length
		ParserRuleContext oobTail = new ParserRuleContext(ParserRuleContext.EMPTY, tailCallSt.stateNumber);
		assertSame(ParserRuleContext.EMPTY, InvokingReturnStateSupport.skipOptimizedTailCallsFast(tSim, new int[1], oobTail));
		assertEquals(tr0.stopState.stateNumber, InvokingReturnStateSupport.resolveReturnStateSlow(tSim, new int[1], oobTail));

		// invokingState < 0 (non-empty: -2 != -1) hits inv < 0 fallback path in both skipOptimizedTailCallsFast & resolveReturnStateSlow
		ParserRuleContext negCtx = new ParserRuleContext(ParserRuleContext.EMPTY, -2);
		try {
			InvokingReturnStateSupport.skipOptimizedTailCallsFast(tSim, retTable, negCtx);
			fail("Expected IndexOutOfBoundsException for negative non-empty invokingState -2");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			InvokingReturnStateSupport.resolveReturnStateSlow(tSim, retTable, negCtx);
			fail("Expected IndexOutOfBoundsException for negative non-empty invokingState -2");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}

		// 3. LexerPredEdgeTable.getOrCreate: mode >= modeToDFA.length, null modeToDFA[mode], stale dfaS0/clearEpoch, DCL hit
		ATN lexAtn = buildLexerMatchA();
		DFAState ds0 = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		DFAState ds1 = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		int m0Epoch = lexAtn.modeToDFA[0].getClearEpoch();

		// mode >= modeToDFA.length: fresh install, DCL hit, stale dfaS0 replace, stale clearEpoch replace
		LexerPredEdgeTable oob0 = LexerPredEdgeTable.getOrCreate(lexAtn, 2, ds0, 0);
		assertSame(oob0, LexerPredEdgeTable.getOrCreate(lexAtn, 2, ds0, 0));
		LexerPredEdgeTable oobStaleS0 = LexerPredEdgeTable.getOrCreate(lexAtn, 2, ds1, 0);
		assertNotSame(oob0, oobStaleS0);
		LexerPredEdgeTable oobStaleEpoch = LexerPredEdgeTable.getOrCreate(lexAtn, 2, ds1, 1);
		assertNotSame(oobStaleS0, oobStaleEpoch);
		// Empty slot 1 inside existing tables[0..2] -> installs into slot 1
		assertNull(lexAtn.modeToPredEdges[1]);
		LexerPredEdgeTable slot1 = LexerPredEdgeTable.getOrCreate(lexAtn, 1, ds0, 0);
		assertSame(slot1, lexAtn.modeToPredEdges[1]);

		// modeToDFA[0] non-null with mismatched clearEpoch -> returns uncached table without overwriting slot 0
		LexerPredEdgeTable valid0 = LexerPredEdgeTable.getOrCreate(lexAtn, 0, ds0, m0Epoch);
		assertSame(valid0, lexAtn.modeToPredEdges[0]);
		LexerPredEdgeTable uncachedStale = LexerPredEdgeTable.getOrCreate(lexAtn, 0, ds0, m0Epoch + 1);
		assertNotSame(valid0, uncachedStale);
		assertSame("stale clearEpoch must not overwrite published modeToPredEdges[0]", valid0, lexAtn.modeToPredEdges[0]);

		// modeToDFA[0] == null -> skips epoch mismatch guard and installs/replaces cleanly
		lexAtn.modeToDFA[0] = null;
		LexerPredEdgeTable nullDfaNew = LexerPredEdgeTable.getOrCreate(lexAtn, 0, ds0, m0Epoch + 5);
		assertNotSame(valid0, nullDfaNew);
		assertSame(nullDfaNew, lexAtn.modeToPredEdges[0]);
	}
}
