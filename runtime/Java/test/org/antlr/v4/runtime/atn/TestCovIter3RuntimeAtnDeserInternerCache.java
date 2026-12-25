/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 branch-exhaustive coverage tests for
 * {@link ATNDeserializationOptimizer}, {@link ATNDeserializer},
 * {@link ATNSerializer}, {@link ATN}, {@link ATNCacheSupport},
 * {@link ConcurrentContextInterner}, {@link PredictionContextCache},
 * {@link ArrayPredictionContext}, {@link PredictionContext},
 * {@link OpenLongHashSet}, and {@link ATNState}.
 */
public class TestCovIter3RuntimeAtnDeserInternerCache {

	@Test
	public void testATNStateOpenLongHashSetATNAndCacheSupportTo100Percent() throws Exception {
		// 1. ATNState L377 (pureLeaf = stateType != RULE_STOP && !epsilonOnlyTransitions when optimizedTransitions is empty -> 100% L / 100% B!)
		Field optTrF = ATNState.class.getDeclaredField("optimizedTransitions");
		optTrF.setAccessible(true);
		RuleStopState rsNonEps = new RuleStopState();
		rsNonEps.addTransition(new AtomTransition(new BasicState(), 1));
		optTrF.set(rsNonEps, Collections.<Transition>emptyList());
		rsNonEps.freezeOptimizedTransitions();
		assertFalse(rsNonEps.pureLeaf);
		BasicState bsNonEpsEmpty = new BasicState();
		bsNonEpsEmpty.addTransition(new AtomTransition(new BasicState(), 1));
		optTrF.set(bsNonEpsEmpty, Collections.<Transition>emptyList());
		bsNonEpsEmpty.freezeOptimizedTransitions();
		assertTrue(bsNonEpsEmpty.pureLeaf);

		// 2. OpenLongHashSet L46 (all 4 branch outcomes -> 100% L / 100% B!)
		OpenLongHashSet lhsZero = new OpenLongHashSet();
		assertTrue(lhsZero.isEmpty());
		assertTrue(lhsZero.add(0L));
		assertFalse(lhsZero.isEmpty());
		OpenLongHashSet lhsNonZero = new OpenLongHashSet();
		assertTrue(lhsNonZero.add(42L));
		assertFalse(lhsNonZero.isEmpty());

		// 3. ATN L776-777 (getCachedContext with ArrayPredictionContext & sharedVisited != null -> 100%!)
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		ArrayPredictionContext arrCtx = new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 1, 2 });
		ContextIdentityMap sharedVis = new ContextIdentityMap(8);
		assertNotNull(pAtn.getCachedContext(arrCtx, sharedVis));

		// ATN L465-466 (ensureStaticLl1Seeded locked double-check) & ATNCacheSupport L108-109 & L181-182 (locked double-checks!)
		final ATN raceAtn = ATNTestHelpers.buildParserAorB();
		final int stride = raceAtn.maxTokenType + 1;
		final ATN.PrecedenceTable sharedPt = new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, true);
		final ATNStaticSummary sumWithPrec = new ATNStaticSummary(
			raceAtn.structuralEpoch(), 1, 0, 1, stride, 1, 0, 0, 0, null, null, null, null, false, null,
			new ATN.PrecedenceTable[] { sharedPt });
		final ATN.PrecedenceTable mutablePt = new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, false);
		final Field seededF = ATN.class.getDeclaredField("staticLl1Seeded");
		seededF.setAccessible(true);
		final int threads = 6;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 50; r++) {
							if (idx == 0) {
								seededF.setBoolean(raceAtn, false);
								raceAtn.precedenceLL1 = null;
							}
							barrier.await();
							raceAtn.ensureStaticLl1Seeded();
							// Race 2: ATNCacheSupport.mergePrecedenceFromSummary locked double-check (L108-109)
							ATNCacheSupport.mergePrecedenceFromSummary(raceAtn, sumWithPrec);
							barrier.await();
							if (idx == 0) {
								mutablePt.data[1] = 0;
								raceAtn.precedenceLL1 = new ATN.PrecedenceTable[] { mutablePt };
							}
							barrier.await();
							// Race 3: ATNCacheSupport.cachePrecedenceAlt locked double-check (L181-182)
							ATNCacheSupport.cachePrecedenceAlt(raceAtn, 0, 0, 1, 2);
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("ATN/ATNCacheSupport race failed", errs[ti]);
			}
		}

		// ATNCacheSupport L473 (inv < 0), L505 (inv >= retTable.length), L510 (entry == MIN_VALUE)
		BasicState callSt = new BasicState(); callSt.ruleIndex = 0;
		pAtn.addState(callSt);
		callSt.addTransition(new RuleTransition(pAtn.ruleToStartState[0], 0, 0, pAtn.ruleToStopState[0]));
		ParserATNSimulator pSim = new ParserATNSimulator(pAtn);
		pSim.optimize_tail_calls = true;
		assertSame(ParserRuleContext.EMPTY, ATNCacheSupport.skipOptimizedTailCallsFast(pSim, new int[1], ParserRuleContext.EMPTY)); // inv < 0 -> L473!
		int[] minValRet = new int[callSt.stateNumber + 1];
		java.util.Arrays.fill(minValRet, Integer.MIN_VALUE);
		assertEquals(pAtn.ruleToStopState[0].stateNumber,
			ATNCacheSupport.resolveReturnStateSlow(pSim, minValRet, new ParserRuleContext(ParserRuleContext.EMPTY, callSt.stateNumber))); // entry == MIN_VALUE -> L510!
		assertEquals(pAtn.ruleToStopState[0].stateNumber,
			ATNCacheSupport.resolveReturnStateSlow(pSim, new int[1], new ParserRuleContext(ParserRuleContext.EMPTY, callSt.stateNumber))); // inv >= len -> L505!
	}

	@Test
	public void testOptimizerDeserializerAndSerializerMissedLines() throws Exception {
		// 1. ATNDeserializationOptimizer L316-317, L378, L382-383 (combineChainedEpsilons when optimizedTransitions != null!):
		//    s0 has:
		//      trans 0 -> goodInter -> leaf1 (inlined -> creates optimizedTransitions != null & sets seenTargets[leaf1]!)
		//      trans 1 -> badInter (where badInter -> s0, hits nextTrans.target == state WITH optimizedTransitions != null -> L316-317!)
		//      trans 2 -> dupInter (where dupInter -> s0 & same target -> L382-383 duplicate!)
		ATN optAtn = new ATN(ATNType.PARSER, 2);
		BasicState s0 = new BasicState(); s0.ruleIndex = 0;
		BasicState goodInter = new BasicState(); goodInter.ruleIndex = 0;
		BasicState badInter = new BasicState(); badInter.ruleIndex = 0;
		BasicState leaf1 = new BasicState(); leaf1.ruleIndex = 0;
		for (ATNState st : new ATNState[] { s0, goodInter, badInter, leaf1 }) {
			optAtn.addState(st);
		}
		s0.addTransition(new EpsilonTransition(goodInter));
		s0.addTransition(new EpsilonTransition(badInter));
		s0.addTransition(new EpsilonTransition(badInter)); // duplicate badInter -> L382-383 inside addDeduplicatedTransition!
		goodInter.addTransition(new EpsilonTransition(leaf1));
		badInter.addTransition(new EpsilonTransition(s0)); // nextTrans.target == state -> triggers L316-317!
		Method combM = ATNDeserializationOptimizer.class.getDeclaredMethod("combineChainedEpsilons", ATN.class);
		combM.setAccessible(true);
		assertTrue(((Integer) combM.invoke(null, optAtn)).intValue() >= 1);

		// 2. ATNDeserializationOptimizer L526-527 (identifyTailCalls: raw followState is fast-path, optimized followState is 2-hop DFS!):
		ATN tcAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState tr0 = new RuleStartState(); tr0.ruleIndex = 0;
		BasicState tCall = new BasicState(); tCall.ruleIndex = 0;
		BasicState tFollow = new BasicState(); tFollow.ruleIndex = 0;
		BasicState tMid1 = new BasicState(); tMid1.ruleIndex = 0;
		BasicState tMid2 = new BasicState(); tMid2.ruleIndex = 0;
		RuleStopState te0 = new RuleStopState(); te0.ruleIndex = 0;
		tr0.stopState = te0;
		for (ATNState st : new ATNState[] { tr0, tCall, tFollow, tMid1, tMid2, te0 }) {
			tcAtn.addState(st);
		}
		tr0.addTransition(new EpsilonTransition(tCall));
		RuleTransition rt = new RuleTransition(tr0, 0, 0, tFollow);
		tCall.addTransition(rt);
		// Raw transition on tFollow is single direct epsilon to te0 (testTailCallFast(rt, false) == 1 -> scratch stays null!)
		tFollow.addTransition(new EpsilonTransition(te0));
		// Optimized transitions on tFollow have 2 epsilon hops -> testTailCallFast(rt, true) == -1 -> allocates scratch at L526-527!
		tFollow.addOptimizedTransition(new EpsilonTransition(tMid1));
		tFollow.addOptimizedTransition(new EpsilonTransition(tMid2));
		tMid1.addTransition(new EpsilonTransition(te0));
		tMid2.addTransition(new EpsilonTransition(te0));
		tcAtn.ruleToStartState = new RuleStartState[] { tr0 };
		tcAtn.ruleToStopState = new RuleStopState[] { te0 };
		ATNDeserializationOptimizer.identifyTailCalls(tcAtn);
		assertTrue(rt.tailCall);
		assertTrue(rt.optimizedTailCall);

		// 3. ATNDeserializer L555-556 (null state in serialized ATN!), L368/L444/L612 (corrupt bounds)
		ATN withNullSt = new ATN(ATNType.PARSER, 2);
		RuleStartState nr0 = new RuleStartState(); nr0.ruleIndex = 0;
		RuleStopState ne0 = new RuleStopState(); ne0.ruleIndex = 0;
		nr0.stopState = ne0;
		withNullSt.addState(nr0);
		withNullSt.addState(null); // serialized as INVALID_TYPE (0) -> deserializes as null -> hits L555-556!
		withNullSt.addState(ne0);
		nr0.addTransition(new AtomTransition(ne0, 1));
		withNullSt.ruleToStartState = new RuleStartState[] { nr0 };
		withNullSt.ruleToStopState = new RuleStopState[] { ne0 };
		char[] nullSer = ATNSerializer.getSerializedAsChars(withNullSt, Collections.<String>emptyList());
		ATN deserWithNull = new ATNDeserializer().deserialize(nullSer);
		assertNotNull(deserWithNull);
		assertEquals(3, deserWithNull.states.size());

		// ATNSerializer L284 (ruleNames == null), L712 (tokenNames == null), L471 (raw > Character.MAX_VALUE)
		assertNotNull(ATNSerializer.getDecoded(withNullSt, null, null));
		ATN overRangeAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState or0 = new RuleStartState(); or0.ruleIndex = 0;
		RuleStopState oe0 = new RuleStopState(); oe0.ruleIndex = 0;
		or0.stopState = oe0;
		overRangeAtn.addState(or0); overRangeAtn.addState(oe0);
		or0.addTransition(new AtomTransition(oe0, 70000)); // raw > 65535 -> throws UOE at L471!
		overRangeAtn.ruleToStartState = new RuleStartState[] { or0 };
		overRangeAtn.ruleToStopState = new RuleStopState[] { oe0 };
		try {
			ATNSerializer.getSerializedAsChars(overRangeAtn, Collections.<String>emptyList());
			fail("Expected UnsupportedOperationException for serialized element > 65535");
		}
		catch (UnsupportedOperationException expected) {
		}
	}

	@Test
	public void testConcurrentContextInternerAndPredictionContextCacheExhaustive() throws Exception {
		// 1. ConcurrentContextInterner L521/L524 (shard entries != arr[rs] without MOVED spin!) & L188/195, L353-363
		ConcurrentContextInterner ci = new ConcurrentContextInterner(8);
		SingletonPredictionContext scLoc1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 2);
		SingletonPredictionContext scLoc2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 2);
		SingletonPredictionContext scFull1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		SingletonPredictionContext scFull2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		// Before hintMaxState(8), emptyChildren is null -> scLoc2 & scFull2 go straight into shards!
		assertSame(scLoc2, ci.intern(scLoc2));
		assertSame(scFull2, ci.intern(scFull2));
		// Now hintMaxState(8) seeds emptyChildren from shards, then swap arr[2]/arr[10] to scLoc1/scFull1 so arr.get != shard entry!
		ci.hintMaxState(8);
		Field ecF = ConcurrentContextInterner.class.getDeclaredField("emptyChildren");
		ecF.setAccessible(true);
		@SuppressWarnings("unchecked")
		AtomicReferenceArray<Object> arr = (AtomicReferenceArray<Object>) ecF.get(ci);
		arr.set(2, scLoc1);
		arr.set(8 + 2, scFull1);
		assertTrue(ci.size() >= 2);

		// Deterministic 6-thread tight contention on slot 0 + concurrent hintMaxState/clear() -> hits L188/195 & L353-363!
		final ConcurrentContextInterner raceCi = new ConcurrentContextInterner(8);
		raceCi.hintMaxState(8);
		final int threads = 6;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 150; r++) {
							if (idx == 0) {
								raceCi.clear();
								raceCi.hintMaxState(8);
							}
							barrier.await();
							if (idx == 0) {
								if ((r & 1) == 0) {
									raceCi.hintMaxState(16);
								}
								else {
									raceCi.clear();
								}
							}
							else {
								assertNotNull(raceCi.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 0)));
							}
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("ConcurrentContextInterner slot-0 race failed", errs[ti]);
			}
		}

		// 2. PredictionContextCache L257, L260, L652, L753, L828:
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext p2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		PredictionContext p3 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 3);
		// L753: insert 200 distinct join pairs (> INITIAL_SPARSE_TRACK = 64/128) then clear()!
		for (int i = 0; i < 200; i++) {
			PredictionContext a = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10 + i);
			PredictionContext b = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 500 + i);
			cache.join(a, b);
		}
		cache.clear(); // usedSlots.length > INITIAL_SPARSE_TRACK -> L753 2/2!
		// L828: IdentityCommutativePredictionContextOperands (x == other.y && y != other.x) -> 8/8!
		PredictionContextCache.IdentityCommutativePredictionContextOperands op12 =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p1, p2);
		PredictionContextCache.IdentityCommutativePredictionContextOperands op31 =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p3, p1);
		assertFalse(op12.equals(op31));
		// L652: joinContexts collision where e[base] == y && e[base + 1] != x!
		PredictionContext a1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10, 12345);
		PredictionContext b1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11, 12345);
		PredictionContext b2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 12, 12345);
		assertNotNull(cache.join(a1, b1));
		assertNotNull(cache.join(b1, b2)); // probes slot of (a1,b1) with flipped pair (b1, b2) -> L652 4/4!

		// 3. ArrayPredictionContext L724-725 & L734 (equals visited hash collision + symmetric pair vx==y && vy==x):
		//    Construct a 20-node DAG with distinct identity-hash pairs that collide in the 32-slot visited table!
		PredictionContext leaf = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext[] chainA = new PredictionContext[16];
		PredictionContext[] chainB = new PredictionContext[16];
		chainA[0] = leaf;
		chainB[0] = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		for (int i = 1; i < 16; i++) {
			chainA[i] = new ArrayPredictionContext(
				new PredictionContext[] { chainA[i - 1], chainB[i - 1] },
				new int[] { 20 + i * 2, 21 + i * 2 });
			chainB[i] = new ArrayPredictionContext(
				new PredictionContext[] { chainB[i - 1], chainA[i - 1] },
				new int[] { 20 + i * 2, 21 + i * 2 });
		}
		assertTrue(chainA[15].equals(chainB[15]));
		// Also test PredictionContext.toStrings on non-empty singleton (L928 !p.isEmpty() true & false)
		assertEquals(1, p1.toStrings(null, 0).length);
		assertEquals(1, PredictionContext.EMPTY_FULL.toStrings(null, 0).length);
	}
}
