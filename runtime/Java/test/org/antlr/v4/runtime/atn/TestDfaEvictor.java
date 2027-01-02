/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive unit and soak tests for {@link DfaEvictionPolicy} and
 * {@link DfaEvictor} ({@code F25-EVICT}).
 */
public class TestDfaEvictor {
	private static ATN buildParserAtnWithDecisions(int decisionCount) {
		ATN atn = new ATN(ATNType.PARSER, 32);
		for (int d = 0; d < decisionCount; d++) {
			BasicBlockStartState s = new BasicBlockStartState();
			s.ruleIndex = 0;
			atn.addState(s);
			atn.defineDecisionState(s);
		}
		atn.clearDFA();
		return atn;
	}

	private static DFAState addFakeState(ATN atn, DFA dfa, int seed) {
		ATNConfigSet configs = new ATNConfigSet();
		ATNState st = new BasicState();
		st.stateNumber = seed;
		configs.add(new ATNConfig(st, (seed & 7) + 1, PredictionContext.EMPTY_LOCAL));
		DFAState ds = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), configs.clone(true));
		ds.stateNumber = seed;
		dfa.states.put(ds, ds);
		return ds;
	}

	private static void populateDecision(ATN atn, DfaEvictor evictor, int decision, int count, int seedBase,
										 DfaEvictor.EvictionCallback cb)
	{
		DFA dfa = atn.decisionToDFA[decision];
		for (int i = 0; i < count; i++) {
			addFakeState(atn, dfa, seedBase + i);
			evictor.recordStateAdded(atn, decision, cb);
		}
	}

	@Test
	public void evictionPolicyValidationAndObjectMethods() {
		DfaEvictionPolicy def = DfaEvictionPolicy.DEFAULT;
		assertTrue(def.isProtectLexerDfas());
		assertEquals(16, def.getMinStatesToEvict());
		assertEquals(0.75f, def.getLowWaterRatio(), 0.0f);

		DfaEvictionPolicy same = new DfaEvictionPolicy(true, 16, 0.75f);
		DfaEvictionPolicy diffProt = new DfaEvictionPolicy(false, 16, 0.75f);
		DfaEvictionPolicy diffMin = new DfaEvictionPolicy(true, 8, 0.75f);
		DfaEvictionPolicy diffRatio = new DfaEvictionPolicy(true, 16, 0.5f);
		assertEquals(def, def);
		assertEquals(def, same);
		assertEquals(def.hashCode(), same.hashCode());
		assertNotEquals(def, diffProt);
		assertNotEquals(def, diffMin);
		assertNotEquals(def, diffRatio);
		assertNotEquals(def, "not-a-policy");
		assertNotEquals(diffProt.hashCode(), def.hashCode());
		assertTrue(def.toString().contains("protectLexerDfas=true"));
		assertTrue(def.toString().contains("minStatesToEvict=16"));
		assertTrue(def.toString().contains("lowWaterRatio=0.75"));

		// Boundary validation
		assertEquals(0, new DfaEvictionPolicy(false, 0, 0.1f).getMinStatesToEvict());
		try {
			new DfaEvictionPolicy(true, -1, 0.75f);
			fail("negative minStatesToEvict must throw");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		float[] badRatios = { 0.0f, 1.0f, -0.1f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY };
		for (float r : badRatios) {
			try {
				new DfaEvictionPolicy(true, 16, r);
				fail("invalid ratio must throw: " + r);
			}
			catch (IllegalArgumentException expected) {
				assertNotNull(expected);
			}
		}

		// DfaEvictor ctor validation
		try {
			new DfaEvictor(0, def, 4);
			fail("maxDfaStates <= 0 must throw");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		try {
			new DfaEvictor(100, null, 4);
			fail("null policy must throw");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		DfaEvictor tiny = new DfaEvictor(1, def, 1);
		assertEquals(1, tiny.getMaxDfaStates());
		assertEquals(0, tiny.getLowWaterStates());
		assertSame(def, tiny.getPolicy());
	}

	@Test
	public void selectiveRankingAgingHeapShadowAndCallbackCleanup() {
		ATN atn = buildParserAtnWithDecisions(5);
		// Seed ll1Table and shadowFullDfas to verify ll1Table is untouched and shadowFullDfas victims are nulled
		atn.learnLl1Alt(0, 1, 2);
		atn.learnLl1Alt(1, 1, 2);
		for (int d = 0; d < 5; d++) {
			assertNotNull(ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[d]));
		}
		AtomicReferenceArray<ShadowFullDFA> shadows = atn.shadowFullDfas;
		assertNotNull(shadows);

		DfaEvictionPolicy policy = new DfaEvictionPolicy(true, 5, 0.5f);
		DfaEvictor evictor = new DfaEvictor(100, policy, 5);
		final List<Integer> evictedLog = new ArrayList<>();
		DfaEvictor.EvictionCallback cb = new DfaEvictor.EvictionCallback() {
			@Override public void onDecisionEvicted(int decision) {
				evictedLog.add(decision);
			}
		};

		// Populate decisions 0..4 without exceeding 100:
		// d0=3 (protected by minStates=5), d1=30, d2=50, d3=10, d4=7 -> total=100
		populateDecision(atn, evictor, 0, 3, 1000, cb);
		populateDecision(atn, evictor, 1, 30, 2000, cb);
		populateDecision(atn, evictor, 2, 50, 3000, cb);
		populateDecision(atn, evictor, 3, 10, 4000, cb);
		populateDecision(atn, evictor, 4, 7, 5000, cb);
		assertEquals(0L, evictor.getEvictionRounds());
		assertEquals(100L, evictor.getApproxTotalStates());

		// Add 1 more state to d2 (now 51, total 101 > 100):
		// All decisions have age=1 -> largest d2 (51) evicted first -> remaining=50 <= lowWater(50)!
		populateDecision(atn, evictor, 2, 1, 3999, cb);
		assertEquals(1L, evictor.getEvictionRounds());
		assertEquals(1L, evictor.getEvictedDecisions());
		assertEquals(Collections.singletonList(2), evictedLog);
		assertEquals(0, atn.decisionToDFA[2].states.size());
		assertNull("evicted ShadowFullDFA slot must be nulled", shadows.get(2));
		assertNotNull("surviving ShadowFullDFA slot must remain", shadows.get(1));
		assertEquals(30, atn.decisionToDFA[1].states.size());
		assertEquals(3, atn.decisionToDFA[0].states.size());
		// LL(1) table must remain 100% intact
		assertEquals(2, atn.ll1Table.probe(0, 1));
		assertEquals(2, atn.ll1Table.probe(1, 1));

		// Generational aging: d1 was idle (lastGen=0), now grow d2 to 52 in gen=1 (lastGen=1)
		// Total = d0(3) + d1(30) + d2(52) + d3(10) + d4(7) = 102 > 100!
		// In round 2 (gen=2): d1 score = 30 * age(2) = 60 > d2 score = 52 * age(1) = 52!
		// So idle d1 MUST be evicted BEFORE active d2!
		evictedLog.clear();
		populateDecision(atn, evictor, 2, 52, 6000, cb);
		assertEquals(2L, evictor.getEvictionRounds());
		assertEquals("idle d1 must be evicted before active d2", Integer.valueOf(1), evictedLog.get(0));
		assertEquals(0, atn.decisionToDFA[1].states.size());
		assertNull(shadows.get(1));

		// Direct ageWeight & siftDown checks
		assertEquals(1, DfaEvictor.ageWeight(-5));
		assertEquals(1, DfaEvictor.ageWeight(0));
		assertEquals(1, DfaEvictor.ageWeight(1));
		assertEquals(5, DfaEvictor.ageWeight(5));
		assertEquals(16, DfaEvictor.ageWeight(16));
		assertEquals(16, DfaEvictor.ageWeight(999));

		int[] decs = { 0, 1, 2, 3, 4 };
		long[] scores = { 10, 50, 30, 60, 20 };
		for (int i = (decs.length >>> 1) - 1; i >= 0; i--) {
			DfaEvictor.siftDown(decs, scores, decs.length, i);
		}
		assertEquals(3, decs[0]);
		assertEquals(60L, scores[0]);
	}

	@Test
	public void lexerProtectionDriftReconciliationContextTrimAndEdgeCases() {
		// 1. Lexer ATN protected when protectLexerDfas=true; modeToDFA never touched even when false
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		lexAtn.clearDFA();
		BasicBlockStartState lexDec = new BasicBlockStartState();
		lexDec.ruleIndex = 0;
		lexAtn.addState(lexDec);
		lexAtn.defineDecisionState(lexDec);
		lexAtn.clearDFA();
		addFakeState(lexAtn, lexAtn.modeToDFA[0], 1);
		DfaEvictor lexProtected = new DfaEvictor(5, new DfaEvictionPolicy(true, 1, 0.5f), 2);
		for (int i = 0; i < 10; i++) {
			addFakeState(lexAtn, lexAtn.decisionToDFA[0], 100 + i);
			lexProtected.recordStateAdded(lexAtn, 0);
		}
		assertEquals(10, lexAtn.decisionToDFA[0].states.size());
		assertEquals(1, lexAtn.modeToDFA[0].states.size());
		assertEquals(0L, lexProtected.getEvictionRounds());

		DfaEvictor lexUnprotected = new DfaEvictor(5, new DfaEvictionPolicy(false, 1, 0.5f), 2);
		assertTrue(lexUnprotected.tryEvict(lexAtn, null));
		assertEquals(0, lexAtn.decisionToDFA[0].states.size());
		assertEquals("modeToDFA must never be touched", 1, lexAtn.modeToDFA[0].states.size());

		// Mixed ATN (parser ATN containing a lexer DFA in decisionToDFA + null slot)
		ATN mixed = buildParserAtnWithDecisions(3);
		mixed.decisionToDFA[0] = null;
		mixed.decisionToDFA[1] = new DFA(lexDec, 1);
		for (int i = 0; i < 10; i++) {
			addFakeState(lexAtn, mixed.decisionToDFA[1], 200 + i);
		}
		DfaEvictor mixedEvictor = new DfaEvictor(5, new DfaEvictionPolicy(true, 1, 0.5f), 3);
		assertFalse(mixedEvictor.tryEvict(mixed, null));
		assertEquals(10, mixed.decisionToDFA[1].states.size());

		// 2. Empty decisionToDFA & manual clearDFA drift reconciliation & onClearAll
		ATN emptyAtn = new ATN(ATNType.PARSER, 10);
		DfaEvictor emptyEv = new DfaEvictor(5, DfaEvictionPolicy.DEFAULT, 0);
		assertFalse(emptyEv.tryEvict(emptyAtn, null));

		ATN atn = buildParserAtnWithDecisions(25);
		DfaEvictor ev = new DfaEvictor(20, new DfaEvictionPolicy(true, 5, 0.5f), 2);
		// Grow lastGrowthGen past initial 16 (decision=24) & negative decision guard
		ev.recordStateAdded(atn, -1);
		ev.recordStateAdded(atn, 24);
		// Pump approxTotalStates to 21 (> max 20) while actual dfa.states is 0 -> drift reconciles to 0!
		// (2 prior calls + 19 loop calls = 21 > 20)
		for (int i = 0; i < 19; i++) {
			ev.recordStateAdded(atn, 0);
		}
		assertEquals(0L, ev.getEvictionRounds());
		assertEquals(0L, ev.getApproxTotalStates());
		ev.recordStateAdded(atn, 0);
		assertEquals(1L, ev.getApproxTotalStates());
		ev.onClearAll();
		assertEquals(0L, ev.getApproxTotalStates());

		// 3. Degenerate heapSize==0 (many small decisions <= minStatesToEvict) + contextCache trim
		// Put 3 states in each of 10 decisions (total 30 > max 20, all <= minStates=5)
		for (int d = 0; d < 10; d++) {
			for (int i = 0; i < 3; i++) {
				addFakeState(atn, atn.decisionToDFA[d], d * 100 + i);
			}
		}
		// Fill contextCache past maxDfaStates * 4 (= 80) -> must clear!
		for (int i = 0; i < 100; i++) {
			PredictionContext c = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, i + 1);
			atn.getCachedContext(c);
		}
		assertTrue(atn.getContextCacheSize() > 80);
		assertFalse(ev.tryEvict(atn, null));
		assertEquals("oversized contextCache must be trimmed", 0, atn.getContextCacheSize());

		// When contextCache <= maxDfaStates * 4, it must NOT be cleared
		atn.getCachedContext(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1));
		assertEquals(1, atn.getContextCacheSize());
		// Add an oversized decision that gets evicted while remaining stays > maxDfaStates? No, drops below!
		// Also test shadowFullDfas shorter than victim index & d >= lastGrowthGen.length
		atn.shadowFullDfas = new AtomicReferenceArray<>(1);
		DfaEvictor shortGenEv = new DfaEvictor(20, new DfaEvictionPolicy(true, 5, 0.5f), 2);
		for (int i = 0; i < 10; i++) {
			addFakeState(atn, atn.decisionToDFA[20], 9500 + i);
		}
		assertTrue(shortGenEv.tryEvict(atn, null));
		assertEquals(0, atn.decisionToDFA[20].states.size());
		for (int i = 0; i < 10; i++) {
			addFakeState(atn, atn.decisionToDFA[2], 9000 + i);
		}
		assertTrue(ev.tryEvict(atn, null));
		assertEquals(1, atn.getContextCacheSize());
	}

	@Test
	public void hundredThousandQueryBoundedHeapSoakAndConcurrency() throws Exception {
		final int decisions = 12;
		final int maxBudget = 200;
		final ATN atn = buildParserAtnWithDecisions(decisions);
		final DfaEvictionPolicy policy = new DfaEvictionPolicy(true, 10, 0.75f);
		final DfaEvictor evictor = new DfaEvictor(maxBudget, policy, decisions);

		// 100,000-query single-thread daemon soak across 12 decisions
		final Set<Integer> callbackDecisions = new HashSet<>();
		DfaEvictor.EvictionCallback cb = new DfaEvictor.EvictionCallback() {
			@Override public void onDecisionEvicted(int decision) {
				callbackDecisions.add(decision);
			}
		};
		for (int q = 0; q < 100_000; q++) {
			int d = q % decisions;
			DFA dfa = atn.decisionToDFA[d];
			// Simulate 1 in 10 queries creating a new cold DFA state
			if ((q % 10) == 0) {
				addFakeState(atn, dfa, q);
				if (atn.shadowFullDfas == null || atn.shadowFullDfas.get(d) == null) {
					ShadowFullDFA.getOrCreate(atn, dfa);
				}
				evictor.recordStateAdded(atn, d, cb);
			}
		}
		int finalTotal = 0;
		for (DFA dfa : atn.decisionToDFA) {
			finalTotal += dfa.states.size();
		}
		assertTrue("final DFA states must stay bounded <= maxBudget, was " + finalTotal, finalTotal <= maxBudget);
		assertTrue("eviction must have fired repeatedly", evictor.getEvictionRounds() > 50);
		assertFalse(callbackDecisions.isEmpty());

		// 4-thread concurrent growth + eviction stress (exercises CAS contention & stampGrowthGenSlow)
		final ATN concAtn = buildParserAtnWithDecisions(24);
		concAtn.shadowFullDfas = new AtomicReferenceArray<>(24);
		final DfaEvictor concEvictor = new DfaEvictor(150, new DfaEvictionPolicy(true, 8, 0.7f), 2);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		final CountDownLatch start = new CountDownLatch(1);
		final AtomicInteger seedGen = new AtomicInteger(1);
		List<Future<?>> futures = new ArrayList<>();
		boolean terminated = false;
		try {
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(pool.submit(new Runnable() {
					@Override public void run() {
						try {
							assertTrue("start latch timed out", start.await(15, TimeUnit.SECONDS));
						}
						catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							throw new RuntimeException(e);
						}
						for (int i = 0; i < 2000; i++) {
							int d = (i + tid * 5) % 24;
							DFA dfa = concAtn.decisionToDFA[d];
							addFakeState(concAtn, dfa, seedGen.getAndIncrement());
							concEvictor.recordStateAdded(concAtn, d);
						}
					}
				}));
			}
			start.countDown();
			for (Future<?> f : futures) {
				f.get(30, TimeUnit.SECONDS);
			}
		}
		finally {
			start.countDown();
			pool.shutdownNow();
			try {
				terminated = pool.awaitTermination(15, TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", terminated);
		assertTrue(concEvictor.getEvictionRounds() > 0);
	}

	@Test(timeout = 30000)
	public void byteThresholdBackoffGrowLengthClearVictimAndModeArrayEdgeBranches() throws Exception {
		// 1. growLength overflow clamp (L330): index near Integer.MAX_VALUE makes doubled <= newLen
		int clamped = (Integer) ReflectTestSupport.invokeStatic(DfaEvictor.class, "growLength",
			new Class<?>[] { int.class, int.class }, 16, Integer.MAX_VALUE - 1);
		assertEquals(Integer.MAX_VALUE, clamped);

		// 2. stampGrowthGenSlow & stampModeGrowthGenSlow in-bounds double-check false branch (L310, L319)
		DfaEvictor ev = new DfaEvictor(100, 0L, DfaEvictionPolicy.DEFAULT, 8, 4);
		ReflectTestSupport.invoke(ev, "stampGrowthGenSlow", new Class<?>[] { int.class, int.class }, 0, 1);
		ReflectTestSupport.invoke(ev, "stampModeGrowthGenSlow", new Class<?>[] { int.class, int.class }, 0, 1);

		// 3. sumCheckMask != 0 with byte-only budget (L301: ticks masked out, byte below & above threshold)
		ATN atn = buildParserAtnWithDecisions(2);
		DfaEvictor maskedByteEv = new DfaEvictor(0, 1024L * 1024L, new DfaEvictionPolicy(false, 0, 0.5f), 2, 0);
		for (int i = 0; i < 40; i++) {
			maskedByteEv.recordStateAdded(atn, 0, null);
		}
		// heap.size == 0 with byteOver == true & stateOver == false (L391, L394) when maxDfaStates > 0 vs == 0
		addFakeState(atn, atn.decisionToDFA[0], 1);
		addFakeState(atn, atn.decisionToDFA[0], 2);
		DfaEvictor byteOverNoVictim = new DfaEvictor(100, 1L, new DfaEvictionPolicy(false, 10, 0.5f), 2, 0);
		assertFalse(byteOverNoVictim.tryEvict(atn, null));
		DfaEvictor byteOnlyNoVictim = new DfaEvictor(0, 1L, new DfaEvictionPolicy(false, 10, 0.5f), 2, 0);
		assertFalse(byteOnlyNoVictim.tryEvict(atn, null));
		// heap.size == 0 with stateOver == true & byteOver == false when trackBytes == true (L391, L394)
		DfaEvictor stateOverByteTrackedNoVictim = new DfaEvictor(1, Long.MAX_VALUE / 2, new DfaEvictionPolicy(false, 10, 0.5f), 2, 0);
		assertFalse(stateOverByteTrackedNoVictim.tryEvict(atn, null));

		// 4. collectCandidates protectLexer with dfa.atnStartState == null and dfa.atnStartState.atn == null (L463)
		ATN nullStartAtn = buildParserAtnWithDecisions(2);
		ReflectTestSupport.setField(nullStartAtn.decisionToDFA[0], "atnStartState", null);
		BasicBlockStartState orphanStart = new BasicBlockStartState(); // atn == null
		ReflectTestSupport.setField(nullStartAtn.decisionToDFA[1], "atnStartState", orphanStart);
		for (int i = 0; i < 4; i++) {
			addFakeState(nullStartAtn, nullStartAtn.decisionToDFA[0], 100 + i);
			addFakeState(nullStartAtn, nullStartAtn.decisionToDFA[1], 200 + i);
		}
		DfaEvictor protEv = new DfaEvictor(100, 0L, new DfaEvictionPolicy(true, 0, 0.5f), 2, 0);
		assertFalse(protEv.tryEvict(nullStartAtn, null));

		// 5. evictVictimsFromHeap ending with clampedBytes > maxDfaBytes (L543)
		ATN twoDec = buildParserAtnWithDecisions(2);
		for (int i = 0; i < 5; i++) addFakeState(twoDec, twoDec.decisionToDFA[0], 300 + i);
		addFakeState(twoDec, twoDec.decisionToDFA[1], 400); // below minStates=2 so retained > maxBytes=1!
		DfaEvictor remainOverByte = new DfaEvictor(0, 1L, new DfaEvictionPolicy(false, 2, 0.5f), 2, 0);
		assertTrue(remainOverByte.tryEvict(twoDec, null));

		// 6. Mode arrays with asymmetric growth/touch lengths (L491) & clearVictim edge guards (L575)
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(8);
		lb.mode("M0"); lb.mode("M1"); lb.mode("M2");
		ATN lexAtn = lb.build();
		for (int i = 0; i < 4; i++) addFakeState(lexAtn, lexAtn.modeToDFA[2], 500 + i);
		DfaEvictor asymModeEv = new DfaEvictor(1, 0L, new DfaEvictionPolicy(false, 0, 0.5f), 0, 4);
		ReflectTestSupport.setField(asymModeEv, "modeLastGrowthGen", new int[1]); // m >= mGrowth.length, m < mTouch.length
		assertTrue(asymModeEv.tryEvict(lexAtn, null));

		Class<?>[] cvSig = new Class<?>[] {
			ATN.class, DFA[].class, DFA[].class, AtomicReferenceArray.class,
			AtnOptRegistry.class, DfaEvictor.EvictionCallback.class, int.class
		};
		ReflectTestSupport.invokeStatic(DfaEvictor.class, "clearVictim", cvSig, lexAtn, null, null, null, null, null, -1);
		ReflectTestSupport.invokeStatic(DfaEvictor.class, "clearVictim", cvSig, lexAtn, null, new DFA[0], null, null, null, -1);
		ReflectTestSupport.invokeStatic(DfaEvictor.class, "clearVictim", cvSig, lexAtn, null, new DFA[] { null }, null, null, null, -1);
		ReflectTestSupport.invokeStatic(DfaEvictor.class, "clearVictim", cvSig, lexAtn, null, new DFA[] { lexAtn.modeToDFA[0] }, null, null, null, Integer.MIN_VALUE);

		// 7. configureLocked 8-attempt exhaustion under continuous structural-epoch bumping (L147, L154, L174)
		final ATN raceAtn = buildParserAtnWithDecisions(1);
		final java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
		final CountDownLatch bumperReady = new CountDownLatch(1);
		final AtomicReference<Throwable> bumperErr = new AtomicReference<Throwable>();
		Thread bumper = new Thread(new Runnable() {
			@Override public void run() {
				try {
					bumperReady.countDown();
					while (!stop.get() && !Thread.currentThread().isInterrupted()) {
						raceAtn.bumpStructuralEpoch();
					}
				}
				catch (Throwable t) {
					bumperErr.compareAndSet(null, t);
				}
			}
		});
		bumper.start();
		boolean bumperHung = false;
		try {
			assertTrue(bumperReady.await(15, TimeUnit.SECONDS));
			for (int i = 0; i < 1200; i++) {
				DfaEvictor.configureMaxDfaStates(raceAtn, 16 + (i & 7), DfaEvictionPolicy.DEFAULT);
			}
		}
		finally {
			stop.set(true);
			try {
				bumper.join(15_000L);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
			bumperHung = bumper.isAlive();
			if (bumperHung) {
				bumper.interrupt();
				try {
					bumper.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("structural-epoch bumper hung", bumperHung);
		assertNull("unexpected bumper error: " + bumperErr.get(), bumperErr.get());
	}
}
