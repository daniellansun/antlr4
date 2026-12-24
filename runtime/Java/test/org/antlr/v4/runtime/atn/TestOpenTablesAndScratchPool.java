/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for {@code FH1}–{@code FH4} and {@code M1}: 64-bit golden-ratio
 * mixing and exact modular inverses, exact {@code capacityFor} sizing, pre-insert
 * rehash parity, {@link ClearableIntObjectHashMap} non-null sentinel,
 * {@link ClosureVisitedSet} compact tables, {@link ConcurrentContextInterner}
 * cache-line-isolated shards, and {@link ThreadScratchPool} virtual-thread
 * striped pooling plus all 5 buffer-leak trim fixes.
 */
public class TestOpenTablesAndScratchPool {

	@Test
	public void testMixInversesAndAvalancheDistribution() {
		// Exact bijectivity of invMix32 / mix32 and invMix64 / mix64 across boundaries.
		int[] targets32 = { 0, 1, -1, 15, 16, 0x7FFFFFFF, Integer.MIN_VALUE, 0xCAFEBABE };
		for (int t : targets32) {
			assertEquals(t, OpenTableBase.mix32(HashMixTestUtil.invMix32(t)));
		}
		long[] targets64 = { 0L, 1L, -1L, 0x123456789ABCDEF0L, Long.MIN_VALUE, Long.MAX_VALUE };
		for (long t : targets64) {
			assertEquals((int) t, OpenTableBase.mix64(HashMixTestUtil.invMix64(t)));
		}

		// Low-bit sequential keys (alt = 1..16 with fixed stateNumber) must not form a contiguous cluster.
		int consecutiveDiff1 = 0;
		int prevSlot = OpenTableBase.mix64(ClosureVisitedSet.packKey(42, 1, 0, 0)) & 63;
		for (int alt = 2; alt <= 16; alt++) {
			int curSlot = OpenTableBase.mix64(ClosureVisitedSet.packKey(42, alt, 0, 0)) & 63;
			if (((curSlot - prevSlot) & 63) == 1) {
				consecutiveDiff1++;
			}
			prevSlot = curSlot;
		}
		assertTrue("mix64 must avalanche low bits without contiguous sequential clustering", consecutiveDiff1 < 4);
	}

	@Test
	public void testCapacityForExactThreeQuarterMultiplesAndClamping() {
		assertEquals(16, OpenTableBase.capacityFor(0, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(16, OpenTableBase.capacityFor(-1, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(16, OpenTableBase.capacityFor(12, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(32, OpenTableBase.capacityFor(13, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(32, OpenTableBase.capacityFor(24, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(64, OpenTableBase.capacityFor(25, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(64, OpenTableBase.capacityFor(48, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(128, OpenTableBase.capacityFor(96, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(16, OpenTableBase.capacityFor(8, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(32, OpenTableBase.capacityFor(9, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(OpenTableBase.MAX_CAPACITY,
			OpenTableBase.capacityFor(Integer.MAX_VALUE, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(OpenTableBase.MAX_CAPACITY,
			OpenTableBase.capacityFor(Integer.MAX_VALUE, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(64, OpenTableBase.capacityFor(100, false, 64));
	}

	@Test
	public void testClearableIntObjectHashMapNonNullSentinelZeroKeyAndDeterministicCollisions() {
		ClearableIntObjectHashMap<String> map = new ClearableIntObjectHashMap<>(12);
		assertEquals(16, map.capacity());
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());

		// Key 0 lives directly in the table with full put/get/replace/remove/copy/clear parity.
		assertNull(map.put(0, "zero"));
		assertEquals("zero", map.get(0));
		assertTrue(map.containsKey(0));
		assertEquals(1, map.size());
		assertFalse(map.isEmpty());
		assertEquals("zero", map.put(0, "ZERO"));
		assertEquals("ZERO", map.get(0));

		// Null values are rejected so empty sentinel invariant cannot be violated.
		try {
			map.put(1, null);
			fail("Expected NullPointerException on null value");
		}
		catch (NullPointerException expected) {
			assertTrue(map.containsKey(0));
		}
		try {
			map.indexReplace(map.indexOf(0), null);
			fail("Expected NullPointerException on indexReplace null value");
		}
		catch (NullPointerException expected) {
			assertEquals("ZERO", map.get(0));
		}

		// Deterministic O(1) wrap-around collision + backward-shift deletion via invMix32.
		map.clear();
		int k15a = HashMixTestUtil.keyForSlot32(15, 15, 1);
		int k15b = HashMixTestUtil.keyForSlot32(15, 15, 2);
		int k0 = HashMixTestUtil.keyForSlot32(0, 15, 1);
		map.put(k15a, "a");
		map.put(k0, "b");
		map.put(k15b, "c");
		assertEquals("a", map.remove(k15a));
		assertNull(map.remove(k15a));
		assertEquals("b", map.get(k0));
		assertEquals("c", map.get(k15b));

		// 12 elements fit in capacity 16 without rehashing under pre-insert resizeAt == 12.
		map.clear();
		for (int i = 0; i < 12; i++) {
			map.put(i, "v" + i);
		}
		assertEquals(16, map.capacity());
		// 13th triggers rehash to 32 (including collision on new key during rehash).
		int rehashCol = HashMixTestUtil.keyForSlot32(OpenTableBase.mix32(0) & 31, 31, 5);
		map.put(rehashCol, "col");
		assertEquals(32, map.capacity());
		assertEquals("v0", map.get(0));
		assertEquals("col", map.get(rehashCol));

		// Copy isolation, sparse clear, dense clear, and shrink > 1024.
		ClearableIntObjectHashMap<String> copy = map.copy();
		assertEquals(map.size(), copy.size());
		copy.put(0, "mut");
		assertEquals("v0", map.get(0));

		ClearableIntObjectHashMap<String> big = new ClearableIntObjectHashMap<>(100);
		big.put(0, "z");
		big.clear(); // dense clear arms usedSlots
		big.clear(); // empty clear with usedSlots != null
		big.put(0, "z2");
		big.clear(); // sparse clear
		assertTrue(big.isEmpty());
		for (int i = 0; i < 1100; i++) {
			big.put(i, "x" + i);
		}
		assertTrue(big.capacity() > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		big.clear(); // dense shrink
		assertEquals(OpenTableBase.MIN_CAPACITY, big.capacity());
		assertTrue(big.isEmpty());
	}

	@Test
	public void testContextIdentityMapAndPredictionContextCachePreInsertParity() {
		// ContextIdentityMap: 8 entries fit in cap 16 (resizeAt=8) with zero rehash; 9th rehashes to 32.
		ContextIdentityMap cmap = new ContextIdentityMap(8);
		assertEquals(16, cmap.capacity());
		PredictionContext[] ctxs = new PredictionContext[12];
		for (int i = 0; i < ctxs.length; i++) {
			ctxs[i] = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 100 + i);
		}
		for (int i = 0; i < 8; i++) {
			assertNull(cmap.put(ctxs[i], ctxs[i]));
		}
		assertEquals(16, cmap.capacity());
		// Overwrite existing key when assigned == resizeAt must not rehash.
		assertSame(ctxs[0], cmap.put(ctxs[0], ctxs[1]));
		assertEquals(16, cmap.capacity());
		// 9th distinct key rehashes to 32.
		assertNull(cmap.put(ctxs[8], ctxs[8]));
		assertEquals(32, cmap.capacity());
		for (int i = 1; i < 9; i++) {
			assertSame(ctxs[i], cmap.get(ctxs[i]));
		}
		assertSame(ctxs[1], cmap.get(ctxs[0]));

		// PredictionContextCache: exercise ContextInternSet & JoinContextMap pre-insert rehash and collision rehash.
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext[] items = new PredictionContext[70];
		for (int i = 0; i < items.length; i++) {
			items[i] = cache.getChild(PredictionContext.EMPTY_LOCAL, i + 1);
		}
		for (int i = 0; i < items.length; i++) {
			assertSame(items[i], cache.getChild(PredictionContext.EMPTY_LOCAL, i + 1));
		}
		for (int i = 0; i < 40; i++) {
			PredictionContext joined = cache.join(items[i], items[i + 1]);
			assertSame(joined, cache.join(items[i + 1], items[i]));
		}
		cache.clear();
		assertTrue(cache.isOversized(64));
		assertFalse(cache.isOversized(256));
	}

	@Test
	public void testClosureVisitedSetPackKeyAndReturnStateTableDetached() {
		// packKey must be bit-identical to legacy 0xFFFFFFFFL masking for all signed stateNumbers.
		int[] states = { 0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE, 0x12345678, -42 };
		for (int s : states) {
			long expected = (1L << 63)
				| (((long) s & 0xFFFFFFFFL) << 31)
				| (((long) (2 & 3)) << 29)
				| (((long) (0x15 & 0x1F)) << 24)
				| (777 & 0xFFFFFFL);
			assertEquals(expected, ClosureVisitedSet.packKey(s, 777, 0x15, 2));
		}

		// ReturnStateTable: lazy creation, repeated-wave detection, pre-insert rehash, stamp reset.
		ClosureVisitedSet cvs = new ClosureVisitedSet(16);
		assertFalse(cvs.wasReturnStateRepeated(10));
		cvs.recordQueuedReturnState(10, 0);
		assertFalse(cvs.anyRepeatedReturnState);
		assertFalse(cvs.wasReturnStateRepeated(10));
		// Same wave -> not repeated
		cvs.recordQueuedReturnState(10, 0);
		assertFalse(cvs.anyRepeatedReturnState);
		// Different wave -> repeated!
		cvs.recordQueuedReturnState(10, 1);
		assertTrue(cvs.anyRepeatedReturnState);
		assertTrue(cvs.wasReturnStateRepeated(10));
		// Already repeated -> false return
		cvs.recordQueuedReturnState(10, 2);
		assertTrue(cvs.wasReturnStateRepeated(10));

		// Trigger ReturnStateTable rehash (16 entries -> 32 -> 64) with collision BOTH during existing copy and new insert
		int col1 = HashMixTestUtil.keyForSlot32(5, 63, 1);
		int col2 = HashMixTestUtil.keyForSlot32(5, 63, 2);
		int col3 = HashMixTestUtil.keyForSlot32(5, 63, 3);
		cvs.recordQueuedReturnState(col1, 0);
		cvs.recordQueuedReturnState(col2, 0); // collides with col1 mod 63 during 32->64 rehash copy!
		for (int i = 100; i < 113; i++) {
			cvs.recordQueuedReturnState(i, 0);
		}
		// 17th entry triggers 32->64 rehash where col3 also collides at slot 5!
		cvs.recordQueuedReturnState(col3, 0);
		cvs.recordQueuedReturnState(col3, 1);
		assertTrue(cvs.wasReturnStateRepeated(col3));
		assertFalse(cvs.wasReturnStateRepeated(col1));
		assertFalse(cvs.wasReturnStateRepeated(col2));

		cvs.resetReturnStates();
		assertFalse(cvs.anyRepeatedReturnState);
		assertFalse(cvs.wasReturnStateRepeated(col2));
		// Deterministic 64-bit collision in addFast
		long kA = HashMixTestUtil.keyForSlot64(3, 15, 1);
		long kB = HashMixTestUtil.keyForSlot64(3, 15, 2);
		assertTrue(cvs.addFast(kA));
		assertFalse(cvs.addFast(kA));
		assertTrue(cvs.addFast(kB));
		cvs.clear();
	}

	@Test
	public void testConcurrentContextInternerShardsAndParallelSafety() throws Exception {
		final ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		interner.hintMaxState(16);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<PredictionContext[]>> futures = new ArrayList<>();
			for (int t = 0; t < 4; t++) {
				futures.add(pool.submit(new Callable<PredictionContext[]>() {
					@Override
					public PredictionContext[] call() {
						PredictionContext[] res = new PredictionContext[120];
						for (int i = 0; i < res.length; i++) {
							PredictionContext p = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 50 + i);
							PredictionContext deeper = new SingletonPredictionContext(p, 200 + i);
							res[i] = interner.intern(deeper);
						}
						return res;
					}
				}));
			}
			PredictionContext[] ref = futures.get(0).get();
			for (int t = 1; t < futures.size(); t++) {
				PredictionContext[] other = futures.get(t).get();
				for (int i = 0; i < ref.length; i++) {
					assertSame("All threads must observe canonical interned context", ref[i], other[i]);
				}
			}
			assertEquals(120, interner.size());
			// Re-intern both identical ref (e == ctx) and equal duplicate via internAfterMiss
			assertSame(ref[0], interner.internAfterMiss(ref[0]));
			PredictionContext dup = new SingletonPredictionContext(
				new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 50), 200);
			assertSame(ref[0], interner.internAfterMiss(dup));
			interner.clear();
			assertEquals(0, interner.size());
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void testThreadScratchPoolVirtualStripesDeadRefsSaturationAndConcurrency() throws Exception {
		// Pool sizing boundaries
		assertEquals(16, ThreadScratchPool.computeVirtualPoolSize(0));
		assertEquals(16, ThreadScratchPool.computeVirtualPoolSize(4));
		assertEquals(16, ThreadScratchPool.computeVirtualPoolSize(8));
		assertEquals(32, ThreadScratchPool.computeVirtualPoolSize(12));
		assertEquals(64, ThreadScratchPool.computeVirtualPoolSize(32));
		assertEquals(128, ThreadScratchPool.computeVirtualPoolSize(64));
		assertEquals(128, ThreadScratchPool.computeVirtualPoolSize(256));
		assertFalse(ThreadScratchPool.isCurrentThreadVirtual());

		// Platform pool checkout & reuse
		ThreadScratchPool.ThreadScratch p1 = ThreadScratchPool.acquirePlatform();
		ThreadScratchPool.releasePlatform(p1);
		ThreadScratchPool.ThreadScratch p2 = ThreadScratchPool.acquirePlatform();
		assertSame(p1, p2);
		ThreadScratchPool.releasePlatform(p2);

		// Virtual pool direct wrapper (allocates lazy holder once)
		ThreadScratchPool.ThreadScratch v1 = ThreadScratchPool.acquireVirtual();
		ThreadScratchPool.releaseVirtual(v1);
		ThreadScratchPool.ThreadScratch v2 = ThreadScratchPool.acquireVirtual();
		assertSame(v1, v2);
		ThreadScratchPool.releaseVirtual(v2);

		// Isolated stripe array tests: dead SoftReference eviction on acquire and release, plus 4-slot saturation.
		AtomicReferenceArray<SoftReference<ThreadScratchPool.ThreadScratch>> stripes =
			new AtomicReferenceArray<>(16);
		int start = OpenTableBase.mix32(System.identityHashCode(Thread.currentThread())) & 15;
		// Put dead SoftReference at start, live at start+1
		SoftReference<ThreadScratchPool.ThreadScratch> deadRef = new SoftReference<>(null);
		ThreadScratchPool.ThreadScratch liveTs = new ThreadScratchPool.ThreadScratch();
		stripes.set(start, deadRef);
		stripes.set((start + 1) & 15, liveTs.selfRef);
		ThreadScratchPool.ThreadScratch acquired = ThreadScratchPool.acquireFromStripes(stripes);
		assertSame("Must evict dead SoftRef at start and claim live scratch at start+1", liveTs, acquired);
		assertNull("Dead SoftRef slot must be cleared to null", stripes.get(start));
		assertNull("Claimed slot must be cleared to null", stripes.get((start + 1) & 15));

		// Release must reclaim a dead SoftReference slot rather than dropping
		stripes.set(start, new SoftReference<ThreadScratchPool.ThreadScratch>(null));
		ThreadScratchPool.releaseToStripes(stripes, acquired);
		assertSame(acquired.selfRef, stripes.get(start));

		// Fill all 4 probe slots with live scratches -> 5th release must drop gracefully without blocking
		ThreadScratchPool.ThreadScratch[] live = new ThreadScratchPool.ThreadScratch[4];
		for (int i = 0; i < 4; i++) {
			live[i] = new ThreadScratchPool.ThreadScratch();
			stripes.set((start + i) & 15, live[i].selfRef);
		}
		ThreadScratchPool.ThreadScratch overflow = new ThreadScratchPool.ThreadScratch();
		ThreadScratchPool.releaseToStripes(stripes, overflow);
		for (int i = 0; i < 4; i++) {
			assertSame(live[i].selfRef, stripes.get((start + i) & 15));
		}

		// Empty pool acquire allocates fresh
		AtomicReferenceArray<SoftReference<ThreadScratchPool.ThreadScratch>> emptyPool =
			new AtomicReferenceArray<>(16);
		assertNotNull(ThreadScratchPool.acquireFromStripes(emptyPool));

		// Multi-threaded exclusive-ownership stress test on striped pool
		final AtomicReferenceArray<SoftReference<ThreadScratchPool.ThreadScratch>> shared =
			new AtomicReferenceArray<>(16);
		ExecutorService exec = Executors.newFixedThreadPool(4);
		try {
			List<Future<Void>> futs = new ArrayList<>();
			for (int t = 0; t < 4; t++) {
				futs.add(exec.submit(new Callable<Void>() {
					@Override
					public Void call() {
						for (int iter = 0; iter < 200; iter++) {
							ThreadScratchPool.ThreadScratch ts = ThreadScratchPool.acquireFromStripes(shared);
							assertEquals("Pooled scratch must arrive with dirtyMask == 0", 0, ts.dirtyMask);
							ts.dirtyMask = ThreadScratchPool.ThreadScratch.DIRTY_START_RET;
							ts.startReturnStates = new int[32];
							ThreadScratchPool.releaseToStripes(shared, ts);
						}
						return null;
					}
				}));
			}
			for (Future<Void> f : futs) {
				f.get();
			}
		}
		finally {
			exec.shutdownNow();
		}
	}

	@Test
	public void testAllFiveThreadScratchBufferLeakTrimFixes() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		rs.stopState = stop;
		atn.addState(rs);
		atn.addState(stop);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		ParserATNSimulator sim = new ParserATNSimulator(atn);

		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();

		// Leaks #1 & #2: startConfigs & precedenceConfigs trimmed when oversized, retained when small.
		ts.startConfigs = new RetainedConfigSet(false);
		ts.startConfigs.obtain(16);
		ts.precedenceConfigs = new RetainedConfigSet(false);
		ts.precedenceConfigs.obtain(5000); // > 4096 -> oversized
		ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_START
			| ThreadScratchPool.ThreadScratch.DIRTY_PREC;

		// Leak #3: precedenceAlt1 trimmed when capacity > 4096, cleared when small.
		ts.precedenceAlt1 = new ClearableIntObjectHashMap<>(4096); // cap 8192 > 4096
		ts.precedenceAlt1.put(1, PredictionContext.EMPTY_LOCAL);
		ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_PREC_ALT1;

		// Leaks #4 & #5: ReachComputation retainedReach, retainedIntermediate, retainedContextElements, retainedSkippedStopStates.
		ReachComputation rc = ts.reachComputation(sim);
		// Exercise oversized retainedReach / retainedIntermediate / skippedStopStates via computeTargetState on a wide DFAState.
		BasicState b = new BasicState(); b.ruleIndex = 0;
		atn.addState(b);
		b.addTransition(new AtomTransition(stop, 1));
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		atn.addState(dec);
		atn.defineDecisionState(dec);
		DFA dfa = new DFA(dec, 0);
		ATNConfigSet wideSrc = new ATNConfigSet();
		for (int i = 0; i < 80; i++) {
			RuleStopState rss = new RuleStopState(); rss.ruleIndex = 0; rss.stateNumber = 100 + i;
			wideSrc.add(ATNConfig.create(rss, 1, PredictionContext.EMPTY_LOCAL));
		}
		wideSrc.add(ATNConfig.create(b, 1, PredictionContext.EMPTY_LOCAL));
		DFAState dfaSrc = new DFAState(dfa, wideSrc);
		ParserRuleContext deepCtx = ParserRuleContext.emptyContext();
		rc.computeTargetState(dfa, dfaSrc, deepCtx, 1, true, new PredictionContextCache());

		// Also exercise small precedenceAlt1 retention before oversized trim.
		ts.clearAndTrim();
		assertNotNull("Small startConfigs must be retained", ts.startConfigs.buffer());
		assertNull("Oversized precedenceConfigs must be dropped", ts.precedenceConfigs.buffer());
		assertNull("Oversized precedenceAlt1 must be dropped", ts.precedenceAlt1);

		// Small precedenceAlt1 cleared and retained
		ts.precedenceAlt1 = new ClearableIntObjectHashMap<>(16);
		ts.precedenceAlt1.put(1, PredictionContext.EMPTY_LOCAL);
		ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_PREC_ALT1;
		ts.clearAndTrim();
		assertNotNull(ts.precedenceAlt1);
		assertTrue(ts.precedenceAlt1.isEmpty());

		// RetainedConfigSet.releaseAndTrim null-buffer safety & oversized drop
		RetainedConfigSet rcs = new RetainedConfigSet(false);
		rcs.releaseAndTrim(64);
		assertNull(rcs.buffer());
		rcs.obtain(16);
		rcs.releaseAndTrim(64);
		assertNotNull(rcs.buffer());
		rcs.releaseAndTrim(8);
		assertNull(rcs.buffer());

		// ATNConfigSet.nextElementCapacity direct boundary & OOM coverage
		assertEquals(10, ATNConfigSet.nextElementCapacity(0, 0));
		assertEquals(Integer.MAX_VALUE - 8, ATNConfigSet.nextElementCapacity(1_600_000_000, 1_600_000_000));
		try {
			ATNConfigSet.nextElementCapacity(16, Integer.MAX_VALUE - 8);
			fail("Expected OutOfMemoryError");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}

		// ThreadScratch.clearAndTrim oversized epsilonClosure, contextCache, optimizeVisited, startReturnStates & null-safe branches
		ThreadScratchPool.ThreadScratch trimTs = new ThreadScratchPool.ThreadScratch();
		assertNull(trimTs.currentPredMemo(0));
		ParserATNSimulator.PurePredicateMemo f0 = trimTs.pushPredMemoFrame(5);
		assertSame(f0, trimTs.currentPredMemo(5));
		assertNull(trimTs.currentPredMemo(6));
		trimTs.popPredMemoFrame(f0);
		assertNull(trimTs.currentPredMemo(5));

		EpsilonClosure bigEc = trimTs.epsilonClosure(sim);
		for (int i = 0; i < 4500; i++) {
			bigEc.visited.addFast(ClosureVisitedSet.packKey(i + 1, 1, 0, 0));
		}
		assertTrue(bigEc.isOversized(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY));
		PredictionContextCache bigCache = trimTs.contextCache();
		for (int i = 0; i < 9000; i++) {
			bigCache.getChild(PredictionContext.EMPTY_LOCAL, i + 1);
		}
		assertTrue(bigCache.isOversized(16384));
		trimTs.optimizeVisited = new ContextIdentityMap(4096); // cap 8192 > 4096
		trimTs.startReturnStates = new int[5000];
		trimTs.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_OPT
			| ThreadScratchPool.ThreadScratch.DIRTY_CD
			| ThreadScratchPool.ThreadScratch.DIRTY_START_RET;
		trimTs.clearAndTrim();
		assertNull("Oversized epsilonClosure must be dropped", trimTs.epsilonClosure);
		assertNull("Oversized contextCache must be dropped", trimTs.contextCache);
		assertNull("Oversized optimizeVisited must be dropped", trimTs.optimizeVisited);
		assertNull("Oversized startReturnStates must be dropped", trimTs.startReturnStates);

		// All dirty flags set with null fields must be null-safe (no NPE in clearAndTrim)
		trimTs.dirtyMask = ThreadScratchPool.ThreadScratch.DIRTY_EC
			| ThreadScratchPool.ThreadScratch.DIRTY_RC
			| ThreadScratchPool.ThreadScratch.DIRTY_CTX
			| ThreadScratchPool.ThreadScratch.DIRTY_OPT
			| ThreadScratchPool.ThreadScratch.DIRTY_CD
			| ThreadScratchPool.ThreadScratch.DIRTY_START
			| ThreadScratchPool.ThreadScratch.DIRTY_PREC
			| ThreadScratchPool.ThreadScratch.DIRTY_PREC_ALT1
			| ThreadScratchPool.ThreadScratch.DIRTY_PRED_MEMO
			| ThreadScratchPool.ThreadScratch.DIRTY_START_RET
			| ThreadScratchPool.ThreadScratch.DIRTY_SHADOW_EXPAND;
		trimTs.clearAndTrim();

		// ReachConfigSource.trim retains small buffers and drops oversized rewriteScratch & appendVisited
		ReachConfigSource rcsTrim = new ReachConfigSource();
		rcsTrim.trim(16); // null fields safe
		ATNConfigSet smallSrc = new ATNConfigSet();
		PredictionContext nonEmpty = PredictionContext.EMPTY_FULL.getChild(7);
		for (int i = 0; i < 4; i++) {
			BasicState bs = new BasicState(); bs.stateNumber = 600 + i;
			smallSrc.add(ATNConfig.create(bs, 1, nonEmpty));
		}
		rcsTrim.reset(smallSrc);
		rcsTrim.appendContext(9, new PredictionContextCache());
		assertNotNull(rcsTrim.rewriteScratch());
		rcsTrim.trim(32); // retained when <= maxCapacity
		assertNotNull(rcsTrim.rewriteScratch());
		rcsTrim.reset(smallSrc);
		rcsTrim.appendContext(11, new PredictionContextCache());
		rcsTrim.trim(2); // drops rewriteScratch (size 4 > 2) and appendVisited (cap 16 > 2)
		assertNull(rcsTrim.rewriteScratch());
		// Also test release() latching rewriteScratchOversized when > MAX_POOLED_SCRATCH_CAPACITY
		ATNConfigSet hugeSrc = new ATNConfigSet();
		for (int i = 0; i < ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 2; i++) {
			BasicState bs = new BasicState(); bs.stateNumber = 1000 + i;
			hugeSrc.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_FULL));
		}
		rcsTrim.reset(hugeSrc);
		rcsTrim.appendContext(13, new PredictionContextCache());
		rcsTrim.release();
		rcsTrim.trim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
		assertNull(rcsTrim.rewriteScratch());

		// ReachComputation finally & unbind with non-empty skippedStopStates (<= 64 and > 64) when closure throws
		ATNConfigSet smallStopSrc = new ATNConfigSet();
		RuleStopState rssOne = new RuleStopState(); rssOne.ruleIndex = 0; rssOne.stateNumber = 500;
		smallStopSrc.add(ATNConfig.create(rssOne, 1, PredictionContext.EMPTY_LOCAL));
		smallStopSrc.add(ATNConfig.create(b, 1, PredictionContext.EMPTY_LOCAL));
		DFAState smallStopState = new DFAState(dfa, smallStopSrc);
		ParserATNSimulator throwingSim = new ParserATNSimulator(atn) {
			@Override
			protected void closure(ATNConfigSet sourceConfigs, ATNConfigSet configs, boolean collectPredicates,
								   boolean hasMoreContext, PredictionContextCache contextCache, boolean treatEofAsEpsilon) {
				throw new IllegalStateException("forced-stop");
			}
		};
		ReachComputation throwRc = new ReachComputation(throwingSim);
		try {
			throwRc.computeTargetState(dfa, smallStopState, deepCtx, 1, true, new PredictionContextCache());
			fail("Expected forced-stop");
		}
		catch (IllegalStateException expected) {
			assertEquals("forced-stop", expected.getMessage());
		}
		try {
			throwRc.computeTargetState(dfa, dfaSrc, deepCtx, 1, true, new PredictionContextCache());
			fail("Expected forced-stop");
		}
		catch (IllegalStateException expected) {
			assertEquals("forced-stop", expected.getMessage());
		}
		throwRc.unbind(); // resets skippedStopStatesOversized

		// Trigger non-empty skippedStopStates in unbind() via throwing stepTransientFullContext (both <= 64 and > 64)
		ATNConfigSet throwingDest = new ATNConfigSet();
		EpsilonClosure normalEc = new EpsilonClosure(sim);
		ReachComputation unbindRc = new ReachComputation(sim);
		ATNConfigSet poisonInter = new ATNConfigSet() {
			@Override
			boolean addTransformed(ATNState targetState, ATNConfig template, PredictionContextCache cache) {
				throw new IllegalStateException("inter-stop");
			}
		};
		// First <= 64 skipped stop states left in retainedSkippedStopStates on exception -> unbind() false arm
		try {
			unbindRc.stepTransientFullContext(smallStopSrc, throwingDest, poisonInter, 1, new PredictionContextCache(), normalEc);
			fail("Expected inter-stop");
		}
		catch (IllegalStateException expected) {
			assertEquals("inter-stop", expected.getMessage());
		}
		unbindRc.unbind();
		unbindRc.rebind(sim);
		// Second > 64 skipped stop states left in retainedSkippedStopStates on exception -> unbind() true arm
		try {
			unbindRc.stepTransientFullContext(wideSrc, throwingDest, poisonInter, 1, new PredictionContextCache(), normalEc);
			fail("Expected inter-stop");
		}
		catch (IllegalStateException expected) {
			assertEquals("inter-stop", expected.getMessage());
		}
		unbindRc.unbind();
	}
}
