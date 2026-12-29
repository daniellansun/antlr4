/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.atn.ThreadScratchPool.ThreadScratch;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.ref.SoftReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.HashMixTestUtil.*;
import static org.antlr.v4.runtime.atn.OpenTableBase.*;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ThreadScratchPool.ThreadScratch.*;
import static org.junit.Assert.*;

/**
 * Unit tests for pure-Java {@link OpenTableBase} containers ({@link ClearableIntObjectHashMap},
 * {@link OpenLongHashSet}, {@link OpenLongObjectMap}, {@link LexerClosureBusyMap},
 * {@link ContextIdentityMap}, {@link ClosureVisitedSet}), {@link ConcurrentContextInterner},
 * {@link ThreadScratchPool}, and scratch buffer trim guards.
 */
public class TestOpenTablesAndScratchPool {

	@Test
	public void testMixInversesAvalancheAndCapacityFor() {
		for (int t : new int[] { 0, 1, -1, 15, 16, 0x7FFFFFFF, Integer.MIN_VALUE, 0xCAFEBABE }) {
			assertEquals(t, mix32(invMix32(t)));
		}
		for (long t : new long[] { 0L, 1L, -1L, 0x123456789ABCDEF0L, Long.MIN_VALUE, Long.MAX_VALUE }) {
			assertEquals((int) t, mix64(invMix64(t)));
		}
		int diff1 = 0;
		int prev = mix64(ClosureVisitedSet.packKey(42, 1, 0, 0)) & 63;
		for (int alt = 2; alt <= 16; alt++) {
			int cur = mix64(ClosureVisitedSet.packKey(42, alt, 0, 0)) & 63;
			if (((cur - prev) & 63) == 1) {
				diff1++;
			}
			prev = cur;
		}
		assertTrue("mix64 must avalanche low bits without sequential clustering", diff1 < 4);

		int[][] capCases = {
			{ 0, 0, MAX_CAPACITY, 16 }, { -1, 1, MAX_CAPACITY, 16 }, { 12, 0, MAX_CAPACITY, 16 },
			{ 13, 0, MAX_CAPACITY, 32 }, { 24, 0, MAX_CAPACITY, 32 }, { 25, 0, MAX_CAPACITY, 64 },
			{ 48, 0, MAX_CAPACITY, 64 }, { 96, 0, MAX_CAPACITY, 128 }, { 8, 1, MAX_CAPACITY, 16 },
			{ 9, 1, MAX_CAPACITY, 32 }, { Integer.MAX_VALUE, 1, MAX_CAPACITY, MAX_CAPACITY },
			{ Integer.MAX_VALUE, 0, MAX_CAPACITY, MAX_CAPACITY }, { 100, 0, 64, 64 },
		};
		for (int[] c : capCases) {
			assertEquals(c[3], capacityFor(c[0], c[1] != 0, c[2]));
		}
	}

	@Test
	public void testClearableIntObjectHashMapLifecycleCollisionsAndClearModes() {
		ClearableIntObjectHashMap<String> defMap = new ClearableIntObjectHashMap<String>();
		defMap.clear();
		defMap.clear();
		defMap.put(1, "a");
		defMap.put(2, "b");
		assertTrue("a".equals(defMap.get(1)) && "b".equals(defMap.get(2)));
		defMap.clear();
		defMap.put(3, "c");
		assertTrue(defMap.get(1) == null && "c".equals(defMap.get(3)));

		ClearableIntObjectHashMap<String> map = new ClearableIntObjectHashMap<String>(12);
		assertEquals(16, map.capacity());
		assertNull(map.put(0, "zero"));
		assertTrue("zero".equals(map.get(0)) && map.containsKey(0) && !map.isEmpty() && map.size() == 1);
		assertEquals("zero", map.put(0, "ZERO"));
		expectThrows(NullPointerException.class, () -> map.put(1, null));
		expectThrows(NullPointerException.class, () -> map.indexReplace(map.indexOf(0), null));
		assertEquals("ZERO", map.get(0));

		map.clear();
		int k15a = keyForSlot32(15, 15, 1), k15b = keyForSlot32(15, 15, 2), k0 = keyForSlot32(0, 15, 1);
		map.put(k15a, "a");
		map.put(k0, "b");
		map.put(k15b, "c");
		assertTrue("a".equals(map.remove(k15a)) && map.remove(k15a) == null
			&& "b".equals(map.get(k0)) && "c".equals(map.get(k15b)));

		map.clear();
		for (int i = 0; i < 12; i++) {
			map.put(i, "v" + i);
		}
		int rehashCol = keyForSlot32(mix32(0) & 31, 31, 5);
		assertEquals(16, map.capacity());
		map.put(rehashCol, "col");
		ClearableIntObjectHashMap<String> copy = map.copy();
		copy.put(0, "mut");
		assertTrue(map.capacity() == 32 && "col".equals(map.get(rehashCol)) && "v0".equals(map.get(0)));

		ClearableIntObjectHashMap<String> big = new ClearableIntObjectHashMap<String>(100);
		big.put(0, "z");
		big.clear();
		big.clear();
		big.put(0, "z2");
		big.clear();
		for (int i = 0; i < 1100; i++) {
			big.put(i, "x" + i);
		}
		assertTrue(big.capacity() > DEFAULT_MAX_RETAINED_CAPACITY);
		big.clear();
		assertTrue(big.capacity() == MIN_CAPACITY && big.isEmpty());
	}

	@Test
	public void testOpenLongHashSetAndOpenLongObjectMapWithSaturationGuards() {
		OpenLongHashSet set = new OpenLongHashSet();
		assertTrue(set.isEmpty() && set.capacity() == MIN_CAPACITY && !set.contains(0L) && !set.contains(42L));
		assertTrue(set.add(0L) && !set.isEmpty() && !set.add(0L) && set.contains(0L));

		long[] colSet = { invMix64(15L), invMix64((1L << 32) | 15L), invMix64((2L << 32) | 15L), invMix64((3L << 32) | 15L) };
		assertTrue(set.add(colSet[0]) && set.add(colSet[1]) && set.add(colSet[2]) && !set.add(colSet[1]));
		assertTrue(set.contains(colSet[0]) && set.contains(colSet[1]) && set.contains(colSet[2]) && !set.contains(colSet[3]));
		for (int i = 0; i < 64; i++) {
			assertTrue(set.add(invMix64(((long) (i + 10) << 32) | (i & 3))));
		}
		assertTrue(set.capacity() >= 128 && set.size() == 68 && set.contains(0L));

		OpenLongHashSet satSet = new OpenLongHashSet(12);
		for (int i = 1; i <= 12; i++) {
			satSet.add(i);
		}
		for (int i = 13; i <= 15; i++) {
			satSet.insertAndRehash(findEmptyLongSlot(satSet, i), i, 16);
			assertEquals(15, satSet.resizeAt);
		}
		expectThrows(OutOfMemoryError.class, () -> satSet.insertAndRehash(findEmptyLongSlot(satSet, 16L), 16L, 16));
		assertTrue(satSet.size() == 15 && !satSet.contains(16L));

		OpenLongObjectMap<String> map = new OpenLongObjectMap<String>();
		assertTrue(map.isEmpty() && map.capacity() == MIN_CAPACITY);
		expectThrows(NullPointerException.class, () -> map.indexInsert(map.indexOf(1L), 1L, null));
		map.indexInsert(map.indexOf(0L), 0L, "zero");
		assertFalse(map.isEmpty());
		int f0 = map.indexOf(0L);
		assertTrue("zero".equals(map.indexGet(f0)) && "zero".equals(map.indexReplace(f0, "ZERO"))
			&& "ZERO".equals(map.indexGet(f0)));
		expectThrows(NullPointerException.class, () -> map.indexReplace(f0, null));

		for (int i = 0; i < 4; i++) {
			long k = invMix64(((long) (i + 1) << 32) | 15L);
			map.indexInsert(map.indexOf(k), k, "v" + i);
			assertEquals("v" + i, map.indexGet(map.indexOf(k)));
		}
		for (int i = 0; i < 64; i++) {
			long k = invMix64(((long) (i + 20) << 32) | (i & 3));
			map.indexInsert(map.indexOf(k), k, "g" + i);
		}
		Object[] vals = map.valuesArray();
		assertTrue(map.capacity() >= 128 && map.size() == 69 && map.keysArray().length == vals.length);
		assertEquals(69L, Arrays.stream(vals).filter(Objects::nonNull).count());

		OpenLongObjectMap<String> satMap = new OpenLongObjectMap<String>(12);
		for (int i = 1; i <= 12; i++) {
			satMap.indexInsert(satMap.indexOf(i), i, "v" + i);
		}
		for (int i = 13; i <= 15; i++) {
			satMap.insertAndRehash(~satMap.indexOf(i), i, "v" + i, 16);
			assertEquals(15, satMap.resizeAt);
		}
		expectThrows(OutOfMemoryError.class, () -> satMap.insertAndRehash(~satMap.indexOf(16L), 16L, "v16", 16));
		assertTrue(satMap.size() == 15 && satMap.indexOf(16L) < 0);
	}

	@Test
	public void testLexerClosureBusyMapLifecycleClearModesAndSaturation() {
		LexerClosureBusyMap map = new LexerClosureBusyMap();
		assertTrue(map.isEmpty() && map.capacity() == MIN_CAPACITY);
		map.clear();
		expectThrows(NullPointerException.class, () -> map.indexOf(null));
		expectThrows(NullPointerException.class, () -> map.indexInsert(-1, null, (byte) 1));

		ATNConfig[] col = new ATNConfig[3];
		for (int stNum = 10000, found = 0; found < 3; stNum++) {
			ATNConfig c = cfg(stNum);
			if ((mix32(c.hashCode()) & 15) == 15) {
				col[found++] = c;
			}
		}
		for (int i = 0; i < 3; i++) {
			map.indexInsert(map.indexOf(col[i]), col[i], (byte) (i == 0 ? 1 : 2));
			assertEquals((byte) (i == 0 ? 1 : 2), map.indexGet(map.indexOf(col[i])));
		}
		ATNConfig c1a = cfg(10), c1b = cfg(10), c2 = cfg(20);
		map.indexInsert(map.indexOf(c1a), c1a, (byte) 2);
		int hit = map.indexOf(c1a);
		assertEquals(hit, map.indexOf(c1b));
		map.indexReplace(hit, (byte) 1);
		assertEquals((byte) 1, map.indexGet(hit));
		map.indexInsert(map.indexOf(c2), c2, (byte) 2);

		insertBusy(map, 100, 150, (byte) 1);
		int capMid = map.capacity();
		assertTrue(capMid >= 256 && capMid <= DEFAULT_MAX_RETAINED_CAPACITY);
		map.clear();
		assertAllBusyKeysNull(map);
		map.clear();

		assertBusyClear(map, 500, 3, (byte) 2, capMid, false);
		assertBusyClear(map, 700, DEFAULT_SPARSE_TRACK + 5, (byte) 1, capMid, true);
		assertBusyClear(map, 1000, 1100, (byte) 1, MIN_CAPACITY, false);

		LexerClosureBusyMap sat = new LexerClosureBusyMap(12);
		insertBusy(sat, 1, 12, (byte) 1);
		for (int i = 13; i <= 15; i++) {
			ATNConfig c = cfg(i);
			sat.insertAndRehash(~sat.indexOf(c), c, (byte) 2, 16);
			assertEquals(15, sat.resizeAt);
		}
		ATNConfig c16 = cfg(16);
		expectThrows(OutOfMemoryError.class, () -> sat.insertAndRehash(~sat.indexOf(c16), c16, (byte) 1, 16));
		assertTrue(sat.size() == 15 && sat.indexOf(c16) < 0);
	}

	@Test
	public void testContextMapsClosureVisitedSetAndConcurrentInterner() throws Exception {
		ContextIdentityMap cmap = new ContextIdentityMap(8);
		PredictionContext[] ctxs = new PredictionContext[9];
		for (int i = 0; i < 9; i++) {
			ctxs[i] = new SingletonPredictionContext(EMPTY_LOCAL, 100 + i);
			if (i < 8) {
				assertNull(cmap.put(ctxs[i], ctxs[i]));
			}
		}
		assertTrue(cmap.put(ctxs[0], ctxs[1]) == ctxs[0] && cmap.capacity() == 16);
		assertTrue(cmap.put(ctxs[8], ctxs[8]) == null && cmap.capacity() == 32);
		assertTrue(cmap.get(ctxs[0]) == ctxs[1] && cmap.get(ctxs[8]) == ctxs[8]);

		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext[] items = new PredictionContext[70];
		for (int i = 0; i < 70; i++) {
			items[i] = cache.getChild(EMPTY_LOCAL, i + 1);
		}
		for (int i = 0; i < 70; i++) {
			assertSame(items[i], cache.getChild(EMPTY_LOCAL, i + 1));
		}
		for (int i = 0; i < 40; i++) {
			assertSame(cache.join(items[i], items[i + 1]), cache.join(items[i + 1], items[i]));
		}
		cache.clear();
		assertTrue(cache.isOversized(64) && !cache.isOversized(256));

		for (int s : new int[] { 0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE, 0x12345678, -42 }) {
			long exp = (1L << 63) | (((long) s & 0xFFFFFFFFL) << 31) | (2L << 29) | (0x15L << 24) | 777L;
			assertEquals(exp, ClosureVisitedSet.packKey(s, 777, 0x15, 2));
		}
		ClosureVisitedSet cvs = new ClosureVisitedSet(16);
		assertFalse(cvs.wasReturnStateRepeated(10));
		cvs.recordQueuedReturnState(10, 0);
		cvs.recordQueuedReturnState(10, 0);
		assertFalse(cvs.anyRepeatedReturnState);
		cvs.recordQueuedReturnState(10, 1);
		assertTrue(cvs.anyRepeatedReturnState && cvs.wasReturnStateRepeated(10));
		cvs.recordQueuedReturnState(10, 2);

		int col1 = keyForSlot32(5, 63, 1), col2 = keyForSlot32(5, 63, 2), col3 = keyForSlot32(5, 63, 3);
		cvs.recordQueuedReturnState(col1, 0);
		cvs.recordQueuedReturnState(col2, 0);
		for (int i = 100; i < 113; i++) {
			cvs.recordQueuedReturnState(i, 0);
		}
		cvs.recordQueuedReturnState(col3, 0);
		cvs.recordQueuedReturnState(col3, 1);
		assertTrue(cvs.wasReturnStateRepeated(col3) && !cvs.wasReturnStateRepeated(col1) && !cvs.wasReturnStateRepeated(col2));
		cvs.resetReturnStates();
		assertFalse(cvs.anyRepeatedReturnState || cvs.wasReturnStateRepeated(col2));
		long kA = keyForSlot64(3, 15, 1), kB = keyForSlot64(3, 15, 2);
		assertTrue(cvs.addFast(kA) && !cvs.addFast(kA) && cvs.addFast(kB));
		cvs.clear();

		final ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		interner.hintMaxState(16);
		List<PredictionContext[]> results = runPool(4, () -> {
			PredictionContext[] res = new PredictionContext[120];
			for (int i = 0; i < 120; i++) {
				res[i] = interner.intern(new SingletonPredictionContext(
					new SingletonPredictionContext(EMPTY_LOCAL, 50 + i), 200 + i));
			}
			return res;
		});
		PredictionContext[] ref = results.get(0);
		for (int t = 1; t < 4; t++) {
			for (int i = 0; i < 120; i++) {
				assertSame(ref[i], results.get(t)[i]);
			}
		}
		assertTrue(interner.size() == 120 && interner.internAfterMiss(ref[0]) == ref[0]
			&& interner.internAfterMiss(new SingletonPredictionContext(
				new SingletonPredictionContext(EMPTY_LOCAL, 50), 200)) == ref[0]);
		interner.clear();
		assertEquals(0, interner.size());
	}

	@Test
	public void testThreadScratchPoolVirtualStripesAndConcurrency() throws Exception {
		int[][] sizes = { { 0, 16 }, { 4, 16 }, { 8, 16 }, { 12, 32 }, { 32, 64 }, { 64, 128 }, { 256, 128 } };
		for (int[] p : sizes) {
			assertEquals(p[1], ThreadScratchPool.computeVirtualPoolSize(p[0]));
		}
		assertFalse(ThreadScratchPool.isCurrentThreadVirtual());

		ThreadScratch p1 = ThreadScratchPool.acquirePlatform();
		ThreadScratchPool.releasePlatform(p1);
		assertSame(p1, ThreadScratchPool.acquirePlatform());
		ThreadScratchPool.releasePlatform(p1);

		ThreadScratch v1 = ThreadScratchPool.acquireVirtual();
		ThreadScratchPool.releaseVirtual(v1);
		assertSame(v1, ThreadScratchPool.acquireVirtual());
		ThreadScratchPool.releaseVirtual(v1);

		AtomicReferenceArray<SoftReference<ThreadScratch>> stripes = new AtomicReferenceArray<SoftReference<ThreadScratch>>(16);
		int start = mix32(System.identityHashCode(Thread.currentThread())) & 15;
		ThreadScratch liveTs = new ThreadScratch();
		stripes.set(start, new SoftReference<ThreadScratch>(null));
		stripes.set((start + 1) & 15, liveTs.selfRef);
		ThreadScratch acquired = ThreadScratchPool.acquireFromStripes(stripes);
		assertTrue(acquired == liveTs && stripes.get(start) == null);

		stripes.set(start, new SoftReference<ThreadScratch>(null));
		ThreadScratchPool.releaseToStripes(stripes, acquired);
		assertSame(acquired.selfRef, stripes.get(start));

		ThreadScratch[] live = new ThreadScratch[4];
		for (int i = 0; i < 4; i++) {
			live[i] = new ThreadScratch();
			stripes.set((start + i) & 15, live[i].selfRef);
		}
		ThreadScratchPool.releaseToStripes(stripes, new ThreadScratch());
		for (int i = 0; i < 4; i++) {
			assertSame(live[i].selfRef, stripes.get((start + i) & 15));
		}
		assertNotNull(ThreadScratchPool.acquireFromStripes(new AtomicReferenceArray<SoftReference<ThreadScratch>>(16)));

		final AtomicReferenceArray<SoftReference<ThreadScratch>> shared = new AtomicReferenceArray<SoftReference<ThreadScratch>>(16);
		runPool(4, () -> {
			for (int i = 0; i < 200; i++) {
				ThreadScratch ts = ThreadScratchPool.acquireFromStripes(shared);
				assertEquals(0, ts.dirtyMask);
				ts.dirtyMask = DIRTY_START_RET;
				ts.startReturnStates = new int[32];
				ThreadScratchPool.releaseToStripes(shared, ts);
			}
			return null;
		});
	}

	@Test
	public void testThreadScratchBufferLeakTrimFixesAndShadowExpand() throws Exception {
		AtnBuilder ab = AtnBuilder.parser(5);
		RuleStartState rs = ab.rule(0);
		BasicState b = ab.basic(0);
		atom(b, rs.stopState, 1);
		ab.block(0);
		ATN atn = ab.build();
		DFA dfa = atn.decisionToDFA[0];
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ParserRuleContext deepCtx = ParserRuleContext.emptyContext();

		ThreadScratch ts = new ThreadScratch();
		ts.startConfigs = new RetainedConfigSet(false);
		ts.startConfigs.obtain(16);
		ts.precedenceConfigs = new RetainedConfigSet(false);
		ts.precedenceConfigs.obtain(5000);
		ts.precedenceAlt1 = new ClearableIntObjectHashMap<PredictionContext>(4096);
		ts.precedenceAlt1.put(1, EMPTY_LOCAL);
		ATNConfigSet wideSrc = configSetOf(80, 100, true, EMPTY_LOCAL);
		wideSrc.add(ATNConfig.create(b, 1, EMPTY_LOCAL));
		DFAState dfaSrc = new DFAState(dfa, wideSrc);
		ts.reachComputation(sim).computeTargetState(dfa, dfaSrc, deepCtx, 1, true, new PredictionContextCache());
		trimDirty(ts, DIRTY_START | DIRTY_PREC | DIRTY_PREC_ALT1);
		assertTrue(ts.startConfigs.buffer() != null && ts.precedenceConfigs.buffer() == null && ts.precedenceAlt1 == null);

		ts.precedenceAlt1 = new ClearableIntObjectHashMap<PredictionContext>(16);
		ts.precedenceAlt1.put(1, EMPTY_LOCAL);
		trimDirty(ts, DIRTY_PREC_ALT1);
		assertTrue(ts.precedenceAlt1 != null && ts.precedenceAlt1.isEmpty());

		ShadowFullDFA.ExpandScratch s1 = new ShadowFullDFA.ExpandScratch();
		s1.bind(sim, ShadowFullDFA.getOrCreate(atn, dfa), new PredictionContextCache(), deepCtx);
		s1.contextConfigs = new ATNConfigSet();
		s1.unbind();
		ts.shadowExpand = s1;
		trimDirty(ts, DIRTY_SHADOW_EXPAND);
		assertSame(s1, ts.shadowExpand);
		for (int i = 0; i <= ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY; i++) {
			s1.contextElements.add(i);
		}
		s1.contextElements.clear();
		s1.unbind();
		trimDirty(ts, DIRTY_SHADOW_EXPAND);
		assertTrue(((int[]) getField(s1.contextElements, "_data")).length
			<= ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY
			&& atn.getContextCache() != null && ATN.class.getDeclaredField("shadowFullDfaLock") != null);

		RetainedConfigSet rcs = new RetainedConfigSet(false);
		rcs.releaseAndTrim(64);
		rcs.obtain(16);
		rcs.releaseAndTrim(64);
		assertNotNull(rcs.buffer());
		rcs.releaseAndTrim(8);
		assertTrue(rcs.buffer() == null
			&& ATNConfigSet.nextElementCapacity(0, 0) == 10
			&& ATNConfigSet.nextElementCapacity(1_600_000_000, 1_600_000_000) == Integer.MAX_VALUE - 8);
		expectThrows(OutOfMemoryError.class, () -> ATNConfigSet.nextElementCapacity(16, Integer.MAX_VALUE - 8));

		ThreadScratch trimTs = new ThreadScratch();
		assertNull(trimTs.currentPredMemo(0));
		ParserATNSimulator.PurePredicateMemo f0 = trimTs.pushPredMemoFrame(5);
		assertTrue(trimTs.currentPredMemo(5) == f0 && trimTs.currentPredMemo(6) == null);
		trimTs.popPredMemoFrame(f0);
		assertNull(trimTs.currentPredMemo(5));

		EpsilonClosure bigEc = trimTs.epsilonClosure(sim);
		for (int i = 0; i < 4500; i++) {
			bigEc.visited.addFast(ClosureVisitedSet.packKey(i + 1, 1, 0, 0));
		}
		PredictionContextCache bigCache = trimTs.contextCache();
		for (int i = 0; i < 9000; i++) {
			bigCache.getChild(EMPTY_LOCAL, i + 1);
		}
		trimTs.optimizeVisited = new ContextIdentityMap(4096);
		trimTs.startReturnStates = new int[5000];
		trimDirty(trimTs, DIRTY_OPT | DIRTY_CD | DIRTY_START_RET);
		assertTrue(trimTs.epsilonClosure == null && trimTs.contextCache == null
			&& trimTs.optimizeVisited == null && trimTs.startReturnStates == null);
		trimDirty(trimTs, 0x7FF);

		ReachConfigSource rcsTrim = new ReachConfigSource();
		rcsTrim.trim(16);
		ATNConfigSet smallSrc = configSetOf(4, 600, false, EMPTY_FULL.getChild(7));
		assertNotNull(trimRewrite(rcsTrim, smallSrc, 9, 32, false));
		assertNull(trimRewrite(rcsTrim, smallSrc, 11, 2, false));
		assertNull(trimRewrite(rcsTrim,
			configSetOf(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 2, 1000, false, EMPTY_FULL),
			13, ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY, true));

		ATNConfigSet smallStopSrc = configSetOf(1, 500, true, EMPTY_LOCAL);
		smallStopSrc.add(ATNConfig.create(b, 1, EMPTY_LOCAL));
		DFAState smallStopState = new DFAState(dfa, smallStopSrc);
		ParserATNSimulator throwingSim = new ParserATNSimulator(atn) {
			@Override protected void closure(ATNConfigSet s, ATNConfigSet c, boolean p, boolean m, PredictionContextCache cc, boolean e) {
				throw new IllegalStateException("forced-stop");
			}
		};
		ReachComputation throwRc = new ReachComputation(throwingSim);
		expectThrows(IllegalStateException.class, () -> throwRc.computeTargetState(dfa, smallStopState, deepCtx, 1, true, new PredictionContextCache()));
		expectThrows(IllegalStateException.class, () -> throwRc.computeTargetState(dfa, dfaSrc, deepCtx, 1, true, new PredictionContextCache()));
		throwRc.unbind();

		ReachComputation unbindRc = new ReachComputation(sim);
		EpsilonClosure normalEc = new EpsilonClosure(sim);
		ATNConfigSet poisonInter = new ATNConfigSet() {
			@Override boolean addTransformed(ATNState t, ATNConfig tpl, PredictionContextCache cc) {
				throw new IllegalStateException("inter-stop");
			}
		};
		for (ATNConfigSet src : new ATNConfigSet[] { smallStopSrc, wideSrc }) {
			expectThrows(IllegalStateException.class, () -> unbindRc.stepTransientFullContext(
				src, new ATNConfigSet(), poisonInter, 1, new PredictionContextCache(), normalEc));
			unbindRc.unbind();
			unbindRc.rebind(sim);
		}
	}

	private static void trimDirty(ThreadScratch ts, int mask) {
		ts.dirtyMask |= mask;
		ts.clearAndTrim();
	}

	private static List<ATNConfig> trimRewrite(ReachConfigSource rcs, ATNConfigSet src, int ret, int cap, boolean rel) {
		rcs.reset(src);
		rcs.appendContext(ret, new PredictionContextCache());
		if (rel) {
			rcs.release();
		}
		rcs.trim(cap);
		return rcs.rewriteScratch();
	}

	private static ATNConfig cfg(int stateNumber) {
		BasicState s = new BasicState();
		s.stateNumber = stateNumber;
		return ATNConfig.create(s, 1, EMPTY_LOCAL);
	}

	private static void insertBusy(LexerClosureBusyMap map, int baseState, int count, byte val) {
		for (int i = 0; i < count; i++) {
			ATNConfig c = cfg(baseState + i);
			map.indexInsert(map.indexOf(c), c, val);
		}
	}

	private static ATNConfigSet configSetOf(int count, int baseState, boolean stopStates, PredictionContext ctx) {
		ATNConfigSet set = new ATNConfigSet();
		for (int i = 0; i < count; i++) {
			ATNState s = stopStates ? new RuleStopState() : new BasicState();
			s.ruleIndex = 0;
			s.stateNumber = baseState + i;
			set.add(ATNConfig.create(s, 1, ctx));
		}
		return set;
	}

	private static void assertBusyClear(LexerClosureBusyMap map, int base, int count, byte val, int expCap, boolean expectDense) {
		insertBusy(map, base, count, val);
		if (expectDense) {
			assertEquals(-1, map.usedCount);
		}
		map.clear();
		assertEquals(expCap, map.capacity());
		assertAllBusyKeysNull(map);
	}

	static <T> List<T> runPool(int threads, Callable<T> task) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		List<T> out = new ArrayList<T>(threads);
		boolean terminated = false;
		try {
			for (Future<T> f : pool.invokeAll(Collections.nCopies(threads, task), 30, java.util.concurrent.TimeUnit.SECONDS)) {
				out.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
			try {
				terminated = pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", terminated);
		return out;
	}

	private static int findEmptyLongSlot(OpenLongHashSet set, long key) {
		long[] keys = (long[]) getField(set, "keys");
		int slot = mix64(key) & set.mask;
		while (keys[slot] != 0L) {
			slot = (slot + 1) & set.mask;
		}
		return slot;
	}

	private static void assertAllBusyKeysNull(LexerClosureBusyMap map) {
		for (ATNConfig k : (ATNConfig[]) getField(map, "keys")) {
			assertNull("Cleared LexerClosureBusyMap must not retain ATNConfig references", k);
		}
	}

	static void expectThrows(Class<? extends Throwable> type, Runnable action) {
		try {
			action.run();
			fail("Expected " + type.getSimpleName());
		}
		catch (Throwable t) {
			if (!type.isInstance(t)) {
				throw new AssertionError("Expected " + type.getSimpleName() + ", got " + t, t);
			}
		}
	}
}
