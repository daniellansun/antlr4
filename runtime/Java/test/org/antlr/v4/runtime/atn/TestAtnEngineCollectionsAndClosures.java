/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.junit.Assert.*;

/**
 * Unit tests for ATN runtime internal collections ({@link OpenAddressedHashSet},
 * {@link ContextIdentityMap}, {@link ClearableIntObjectHashMap},
 * {@link ConfigMergeTable}, {@link ClosureVisitedSet}, {@link FreshReturnTracker}),
 * {@link PredictionContext}, {@link ConcurrentContextInterner},
 * {@link ATNConfig}/{@link ATNConfigSet}/{@link OrderedATNConfigSet},
 * {@link EpsilonClosure}, and {@link ThreadScratchPool}.
 */
public class TestAtnEngineCollectionsAndClosures {

	static SingletonPredictionContext loc(int rs) {
		return new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, rs);
	}

	static SingletonPredictionContext ful(int rs) {
		return new SingletonPredictionContext(PredictionContext.EMPTY_FULL, rs);
	}

	static BasicState basicAt(int stateNumber) {
		BasicState s = new BasicState();
		s.stateNumber = stateNumber;
		return s;
	}

	static ATNConfig cfg(ATNState s, int alt, PredictionContext ctx) {
		return ATNConfig.create(s, alt, ctx);
	}

	static ATNConfig cfg(ATNState s, int alt, PredictionContext ctx, SemanticContext sem) {
		return ATNConfig.create(s, alt, ctx, sem);
	}

	static void closeCfg(ParserATNSimulator sim, ATNConfig c, boolean col, boolean more, PredictionContextCache cc, boolean eof) {
		ATNConfigSet s = new ATNConfigSet();
		s.add(c, cc);
		sim.closure(s, new ATNConfigSet(), col, more, cc, eof);
	}

	static final class CollidingKeyConfigSet extends ATNConfigSet {
		@Override protected long getKey(ATNConfig e) { return 42L; }
		@Override protected boolean canMerge(ATNConfig left, long leftKey, ATNConfig right) { return false; }
	}

	@Test
	public void openAddressedCollectionsMergeTableAndClearableMaps() {
		// 1. OpenAddressedHashSet: null element, size, capacity, sparse/dense/empty clear, shrink (>1024), collision rehash
		OpenAddressedHashSet<String> oset = new OpenAddressedHashSet<String>(64);
		assertTrue(oset.capacity() >= 64 && oset.isEmpty() && oset.size() == 0);
		assertFalse(oset.remove(null));
		assertTrue(oset.add(null) && !oset.add(null) && oset.contains(null) && !oset.isEmpty() && oset.size() == 1);
		assertTrue(oset.remove(null) && !oset.contains(null) && oset.isEmpty());
		oset.clear();
		assertTrue(oset.add("a") && !oset.add("a") && oset.contains("a") && !oset.contains("b"));
		oset.clear();
		oset.clear(); // empty clear with usedSlots != null
		assertTrue(oset.add("s1") && oset.add("s2"));
		oset.clear(); // sparse clear (usedCount * 4 < cap)
		for (int i = 0; i < 40; i++) oset.add("d" + i);
		assertEquals(40, oset.size());
		oset.clear(); // dense clear with existing usedSlots
		for (int i = 0; i < 800; i++) oset.add("big" + i);
		assertTrue(oset.capacity() > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		oset.clear(); // shrink back to MIN_CAPACITY
		assertEquals(OpenTableBase.MIN_CAPACITY, oset.capacity());

		OpenAddressedHashSet<Integer> rehashSet = new OpenAddressedHashSet<Integer>(8);
		int colA = HashMixTestUtil.keyForSlot32(7, 31, 1), colB = HashMixTestUtil.keyForSlot32(7, 31, 2);
		rehashSet.add(colA);
		for (int v = 10000, added = 1; added < 12; v++) {
			if (v != colA && v != colB) {
				rehashSet.add(v);
				added++;
			}
		}
		assertTrue(rehashSet.add(colB) && rehashSet.contains(colA) && rehashSet.contains(colB));

		// 2. ContextIdentityMap: capacity, size, isEmpty, overwrite, dense & sparse clear
		ContextIdentityMap idMap = new ContextIdentityMap(64);
		assertTrue(idMap.capacity() >= 64 && idMap.isEmpty());
		idMap.clear();
		PredictionContext cA = loc(5), cACopy = loc(5);
		assertNull(idMap.put(cA, cA));
		assertTrue(!idMap.isEmpty() && idMap.size() == 1 && idMap.get(cA) == cA);
		assertSame(cA, idMap.put(cA, cACopy));
		idMap.clear();
		idMap.clear();
		idMap.put(cA, cA);
		idMap.clear();
		assertTrue(idMap.isEmpty());

		// 3. ClearableIntObjectHashMap: key 0, overwrite, sparse/dense/empty clear, usedSlots overflow (>64), rehash collision, wrap & non-wrap shift
		ClearableIntObjectHashMap<String> imap = new ClearableIntObjectHashMap<String>(64);
		imap.put(0, "zero");
		imap.put(1, "one");
		imap.put(2, "two");
		assertEquals("one", imap.put(1, "one2"));
		assertTrue(!imap.isEmpty() && "zero".equals(imap.get(0)));
		assertEquals("two", imap.indexRemove(imap.indexOf(2)));
		imap.clear();
		assertTrue(imap.isEmpty() && imap.get(0) == null);

		ClearableIntObjectHashMap<String> iOrig = new ClearableIntObjectHashMap<String>(200);
		iOrig.put(0, "z");
		iOrig.put(7, "seven");
		ClearableIntObjectHashMap<String> iClone = iOrig.copy();
		iClone.put(8, "eight");
		iClone.clear();
		assertEquals("seven", iOrig.get(7));
		ClearableIntObjectHashMap<String> iBig = new ClearableIntObjectHashMap<String>(8);
		iBig.put(0, "zero");
		int colK1 = HashMixTestUtil.keyForSlot32(5, 31, 1), colK2 = HashMixTestUtil.keyForSlot32(5, 31, 2);
		iBig.put(colK1, "c1");
		iBig.put(colK2, "c2");
		for (int k = 1; k <= 80; k++) {
			if (k != colK1 && k != colK2) iBig.put(k, "v" + k);
		}
		assertTrue("c1".equals(iBig.get(colK1)) && "c2".equals(iBig.get(colK2)));
		iBig.clear();
		ClearableIntObjectHashMap<String> iCanSparse = new ClearableIntObjectHashMap<String>(128);
		iCanSparse.put(1, "a");
		iCanSparse.clear();
		iCanSparse.clear();
		iCanSparse.put(1, "a");
		iCanSparse.put(2, "b");
		iCanSparse.clear();
		for (int k = 1; k <= 64; k++) iCanSparse.put(k, "d" + k);
		iCanSparse.clear(); // usedCount == 64 -> usedCount * 4 >= 256 (dense clear)
		for (int k = 1; k <= 70; k++) iCanSparse.put(k, "v" + k);
		assertEquals(70, iCanSparse.size());
		iCanSparse.clear();

		for (int[] slots : new int[][] { { 15, 0 }, { 3, 4 } }) {
			ClearableIntObjectHashMap<String> sh = new ClearableIntObjectHashMap<String>(8);
			int ka = HashMixTestUtil.keyForSlot32(slots[0], 15, 1), kb = HashMixTestUtil.keyForSlot32(slots[0], 15, 2);
			int kn = HashMixTestUtil.keyForSlot32(slots[1], 15, 1);
			if (kn == 0) kn = HashMixTestUtil.keyForSlot32(slots[1], 15, 2);
			sh.put(ka, "a");
			sh.put(kn, "n");
			sh.put(kb, "b");
			assertEquals("a", sh.remove(ka));
			assertTrue("n".equals(sh.get(kn)) && "b".equals(sh.get(kb)));
		}

		// 4. ConfigMergeTable: (0,0), copy, size/isEmpty, wrap & non-wrap backward-shift (shift & stay), rehash
		ConfigMergeTable cBig = new ConfigMergeTable(200);
		ATNConfig cfg10 = cfg(basicAt(10), 1, PredictionContext.EMPTY_LOCAL);
		cBig.indexInsert(cBig.indexOfStateAlt(0, 0), cfg(basicAt(0), 0, PredictionContext.EMPTY_LOCAL), null);
		cBig.indexInsert(cBig.indexOfStateAlt(10, 1), cfg10, null);
		assertTrue(!cBig.isEmpty() && cBig.size() == 2);
		ConfigMergeTable cClone = cBig.copy();
		cClone.indexInsert(cClone.indexOfStateAlt(20, 1), cfg(basicAt(20), 1, PredictionContext.EMPTY_LOCAL), null);
		cClone.clear();
		assertTrue(cClone.isEmpty());
		assertSame(cfg10, cBig.indexGet(cBig.indexOfStateAlt(10, 1)));
		cBig.clear();
		cBig.clear();
		for (int[] slPair : new int[][] { { 15, 0 }, { 2, 3 } }) {
			ConfigMergeTable cmt = new ConfigMergeTable(4);
			int snA = -1, snB = -1, snN = -1, snDiff = -1;
			for (int sn = 1; sn < 2000 && (snA < 0 || snB < 0 || snN < 0 || snDiff < 0); sn++) {
				int sl1 = OpenTableBase.mixStateAlt(sn, 1) & 15;
				if (sl1 == slPair[0]) {
					if (snA < 0) {
						snA = sn;
					}
					else if (snB < 0) snB = sn;
				}
				else if (sl1 == slPair[1] && snN < 0) snN = sn;
				if (snDiff < 0 && (OpenTableBase.mixStateAlt(sn, 2) & 15) == slPair[0]) snDiff = sn;
			}
			BasicState bDiff = basicAt(snDiff);
			cmt.indexInsert(cmt.indexOfDirect(bDiff, snDiff, 2), cfg(bDiff, 2, PredictionContext.EMPTY_LOCAL), null);
			cmt.indexInsert(cmt.indexOfStateAlt(snN, 1), cfg(basicAt(snN), 1, PredictionContext.EMPTY_LOCAL), null);
			cmt.indexInsert(cmt.indexOfStateAlt(snA, 1), cfg(basicAt(snA), 1, PredictionContext.EMPTY_LOCAL), null);
			cmt.indexInsert(cmt.indexOfStateAlt(snB, 1), cfg(basicAt(snB), 1, PredictionContext.EMPTY_LOCAL), null);
			cmt.indexRemove(cmt.indexOfStateAlt(snDiff, 2), null);
			assertTrue(cmt.indexOfStateAlt(snA, 1) >= 0 && cmt.indexOfStateAlt(snB, 1) >= 0 && cmt.indexOfStateAlt(snN, 1) >= 0);
			for (int i = 0; i < 20; i++) cmt.indexInsert(cmt.indexOfStateAlt(100 + i, 1), cfg(basicAt(100 + i), 1, PredictionContext.EMPTY_LOCAL), null);
			cmt.clear();
		}
	}

	static ArrayPredictionContext arrCtx(PredictionContext[] parents, int... rets) {
		return new ArrayPredictionContext(parents, rets);
	}

	@Test
	public void predictionContextArrayJoinAppendEqualsHashPairAndCache() {
		PredictionContext emptyFull = PredictionContext.EMPTY_FULL, emptyLocal = PredictionContext.EMPTY_LOCAL;
		SingletonPredictionContext s4 = loc(4);
		assertEquals(4, s4.returnState);
		assertEquals(0, s4.findReturnState(4));
		assertEquals(-1, s4.findReturnState(999));

		int[] sharedRets = { 1, 3 };
		ArrayPredictionContext arr = arrCtx(new PredictionContext[] { emptyFull, emptyFull }, sharedRets);
		assertEquals(arr, new ArrayPredictionContext(new PredictionContext[] { emptyFull, emptyFull }, sharedRets, arr.hashCode()));
		assertEquals(2, arr.size());
		assertFalse(arr.hasEmpty());
		assertSame(emptyFull, arr.getParent(0));
		assertEquals(1, arr.getReturnState(0));
		assertEquals(0, arr.findReturnState(1));
		assertSame(arr, arr.removeEmptyContext());
		PredictionContext withEmpty = arr.addEmptyContext();
		assertEquals(3, withEmpty.size());
		assertTrue(withEmpty.toStrings(null, 0).length >= 1);
		assertFalse(withEmpty.removeEmptyContext().hasEmpty());
		PredictionContext three = PredictionContext.join(PredictionContext.join(emptyFull.getChild(1), emptyFull.getChild(2)), emptyFull.getChild(4));
		assertEquals(3, three.addEmptyContext().removeEmptyContext().size());

		assertSame(arr, arr.appendContext(emptyFull, PredictionContextCache.UNCACHED));
		assertNotNull(arr.appendContext(5, PredictionContextCache.UNCACHED));
		assertNotNull(withEmpty.appendContext(7, PredictionContextCache.UNCACHED));
		assertSame(emptyLocal, emptyFull.getChild(11).addEmptyContext().appendContext(emptyLocal, PredictionContextCache.UNCACHED));
		assertNotNull(emptyFull.getChild(11).addEmptyContext().appendContext(4, PredictionContextCache.UNCACHED));
		assertNotNull(emptyFull.getChild(1).appendContext(9, new PredictionContextCache()));
		for (PredictionContext badSuffix : new PredictionContext[] { emptyLocal, arr }) {
			try {
				arr.appendContext(badSuffix, PredictionContextCache.UNCACHED);
				fail();
			}
			catch (UnsupportedOperationException expected) { }
		}
		try { assertNotNull(emptyFull.getChild(1).getChild(2).appendContext(emptyLocal, PredictionContextCache.UNCACHED)); }
		catch (UnsupportedOperationException expected) { }

		// Deep equals work-list & joins
		PredictionContext left = PredictionContext.join(emptyFull.getChild(1), emptyFull.getChild(5));
		assertEquals(left, left);
		assertEquals(left, PredictionContext.join(emptyFull.getChild(1), emptyFull.getChild(5)));
		assertNotEquals(left, emptyFull);
		assertNotEquals(left, "x");
		assertNotEquals(left, PredictionContext.join(emptyFull.getChild(1), emptyFull.getChild(6)));
		assertNotEquals(left, PredictionContext.join(left, emptyFull.getChild(9)));
		PredictionContext p2a = emptyFull.getChild(2), p2b = emptyFull.getChild(2);
		ArrayPredictionContext nL = arrCtx(new PredictionContext[] { p2a, emptyFull }, 10, PredictionContext.EMPTY_FULL_STATE_KEY);
		ArrayPredictionContext nR = arrCtx(new PredictionContext[] { p2b, emptyFull }, 10, PredictionContext.EMPTY_FULL_STATE_KEY);
		assertEquals(nL, nR);
		assertNotEquals(nL, arrCtx(new PredictionContext[] { emptyFull.getChild(99), emptyFull }, 10, PredictionContext.EMPTY_FULL_STATE_KEY));
		assertNotEquals(nL, arrCtx(new PredictionContext[] { p2a, emptyFull }, 11, PredictionContext.EMPTY_FULL_STATE_KEY));
		assertEquals(arrCtx(new PredictionContext[] { p2a, p2a }, 1, 2), arrCtx(new PredictionContext[] { p2a, p2a }, 1, 2));

		PredictionContext base = emptyFull.getChild(10);
		PredictionContext u = PredictionContextCache.UNCACHED.join(base.getChild(30), base.getChild(20));
		for (int rs : new int[] { 40, 50, 60, 70 }) u = PredictionContextCache.UNCACHED.join(u, base.getChild(rs));
		assertEquals(6, u.size());
		assertSame(u, PredictionContextCache.UNCACHED.join(u, base.getChild(40)));
		assertEquals(6, PredictionContextCache.UNCACHED.join(u, emptyFull.getChild(99).getChild(40)).size());
		PredictionContext arrB = PredictionContextCache.UNCACHED.join(emptyFull.getChild(11).getChild(25), emptyFull.getChild(11).getChild(75));
		assertEquals(4, PredictionContextCache.UNCACHED.join(PredictionContextCache.UNCACHED.join(base.getChild(20), base.getChild(30)), arrB).size());
		PredictionContextCache cache = new PredictionContextCache();
		for (int pass = 0; pass < 2; pass++) {
			for (int i = 0; i < 40; i++) {
				PredictionContext ca = base.getChild(100 + i), cb = base.getChild(200 + i);
				assertSame(cache.join(ca, cb), cache.join(ca, cb));
			}
		}
		assertEquals(left, PredictionContext.join(left, emptyFull.getChild(1)));
		assertEquals(left, PredictionContext.join(emptyFull.getChild(1), left));
		assertEquals(left, PredictionContext.join(left, emptyFull.getChild(5)));
		assertSame(emptyLocal, PredictionContext.join(left, emptyLocal));
		assertSame(emptyLocal, PredictionContext.join(emptyLocal, left));
		assertTrue(PredictionContext.join(emptyFull, emptyFull).isEmpty());
		assertNotNull(cache.join(p2a, p2a));

		ConcurrentHashMap<PredictionContext, PredictionContext> global = new ConcurrentHashMap<PredictionContext, PredictionContext>();
		global.put(p2a, p2a);
		assertEquals(20, PredictionContext.getCachedContext(p2b.getChild(20), global, new PredictionContext.IdentityHashMap()).getReturnState(0));
		ArrayPredictionContext rewriteArr = arrCtx(new PredictionContext[] { p2b, emptyFull.getChild(3) }, 4, 8);
		PredictionContext.IdentityHashMap visited = new PredictionContext.IdentityHashMap();
		assertEquals(2, PredictionContext.getCachedContext(rewriteArr, global, visited).size());
		assertNotNull(PredictionContext.getCachedContext(rewriteArr, global, visited));
		ATN callAtn = buildParserRuleCall();
		ParserRuleContext orphan = new ParserRuleContext();
		assertSame(emptyFull, PredictionContext.fromRuleContext(callAtn, orphan));
		assertNotNull(PredictionContext.fromRuleContext(callAtn, orphan, true));
		assertNotNull(PredictionContext.fromRuleContext(callAtn, new ParserRuleContext(orphan, callAtn.ruleToStartState[0].stateNumber), false));
		assertTrue(emptyFull.getChild(1).getChild(2).toStrings(null, emptyFull.getChild(1), 0).length >= 1);
		assertNotNull(left.toString());

		PredictionContext[] parents = { null, emptyLocal, emptyFull, loc(7), ful(42) };
		int[] states = { Integer.MIN_VALUE, -1, 0, 1, 17, 65535, Integer.MAX_VALUE };
		for (PredictionContext p0 : parents) {
			for (PredictionContext p1 : parents) {
				for (int r0 : states) {
					for (int r1 : states) {
						int h = MurmurHash.update(MurmurHash.update(MurmurHash.update(MurmurHash.update(
							MurmurHash.initialize(1), p0 != null ? p0.hashCode() : 0), p1 != null ? p1.hashCode() : 0), r0), r1);
						assertEquals(MurmurHash.finish(h, 4), PredictionContext.calculateHashCodePair(p0, r0, p1, r1));
					}
				}
			}
		}
		PredictionContextCache.PredictionContextAndInt kai1 = new PredictionContextCache.PredictionContextAndInt(emptyFull, 5);
		PredictionContextCache.PredictionContextAndInt kaiNull = new PredictionContextCache.PredictionContextAndInt(null, 5);
		assertTrue(kai1.equals(kai1) && !kai1.equals("x") && !kai1.equals(null) && !kai1.equals(kaiNull));
		assertEquals(kai1, new PredictionContextCache.PredictionContextAndInt(emptyFull, 5));
		assertEquals(kaiNull, new PredictionContextCache.PredictionContextAndInt(null, 5));
		assertNotEquals(0, kai1.hashCode());
		assertNotNull(Integer.valueOf(kaiNull.hashCode()));
		PredictionContextCache.IdentityCommutativePredictionContextOperands op =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(emptyFull, emptyLocal);
		assertTrue(op.equals(op) && !op.equals("x"));
		assertEquals(op, new PredictionContextCache.IdentityCommutativePredictionContextOperands(emptyLocal, emptyFull));
		assertNotEquals(op, new PredictionContextCache.IdentityCommutativePredictionContextOperands(emptyFull, emptyFull));
		assertSame(emptyFull, op.getX());
		assertSame(emptyLocal, op.getY());
	}

	@Test
	public void concurrentContextInternerMigrationShrinkClearAndStressRace() throws Exception {
		ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 2500);
		interner.clear();
		SingletonPredictionContext preLocal = loc(5), preFull = ful(11), preDeep = new SingletonPredictionContext(preLocal, 19);
		assertSame(preLocal, interner.intern(preLocal));
		assertSame(preFull, interner.internAfterMiss(preFull));
		assertSame(preDeep, interner.intern(preDeep));
		interner.hintMaxState(16);
		assertEquals(3, interner.size());
		assertSame(preLocal, interner.get(loc(5)));
		assertSame(preFull, interner.internAfterMiss(ful(11)));
		assertSame(preDeep, interner.get(new SingletonPredictionContext(preLocal, 19)));
		SingletonPredictionContext postLocal = loc(14), postFull = ful(14);
		assertSame(postLocal, interner.internAfterMiss(postLocal));
		assertSame(postFull, interner.intern(postFull));
		interner.hintMaxState(8);
		assertSame(postLocal, interner.get(loc(14)));
		assertSame(postFull, interner.get(ful(14)));
		interner.hintMaxState(32);
		assertSame(preFull, interner.intern(ful(11)));
		assertSame(postLocal, interner.intern(loc(14)));
		assertSame(postFull, interner.internAfterMiss(ful(14)));
		SingletonPredictionContext outOfRange = loc(40);
		assertSame(outOfRange, interner.intern(outOfRange));
		interner.hintMaxState(64);
		assertEquals(6, interner.size());
		assertSame(outOfRange, interner.intern(loc(40)));
		interner.clear();
		assertEquals(0, interner.size());
		assertNull(interner.get(preLocal));
		interner.hintMaxState(64);
		interner.clear();
		assertSame(preLocal, interner.intern(preLocal));
		interner.clear();
		assertNull(interner.get(preLocal));
		ConcurrentContextInterner unhinted = ConcurrentContextInterner.forATN(ATNType.PARSER, 128);
		unhinted.intern(loc(3));
		assertEquals(1, unhinted.size());
		unhinted.clear();

		final ConcurrentContextInterner shared = ConcurrentContextInterner.forATN(ATNType.PARSER, 2500);
		shared.hintMaxState(64);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			final CountDownLatch go = new CountDownLatch(1);
			final AtomicInteger ok = new AtomicInteger();
			List<Future<?>> futures = new ArrayList<Future<?>>();
			for (int t = 0; t < 3; t++) {
				final int tid = t;
				futures.add(pool.submit(new Runnable() {
					@Override public void run() {
						awaitUnchecked(go);
						for (int i = 0; i < 600; i++) {
							int rs = (i + tid) & 63;
							SingletonPredictionContext c1 = (i & 1) == 0 ? loc(rs) : ful(rs);
							PredictionContext r1 = (i % 3 == 0) ? shared.internAfterMiss(c1) : shared.intern(c1);
							if (r1.equals(c1)) ok.incrementAndGet();
							if ((i & 7) == 0) {
								SingletonPredictionContext deep = new SingletonPredictionContext(r1, 100 + rs);
								if (shared.intern(deep).equals(deep)) ok.incrementAndGet();
							}
						}
					}
				}));
			}
			futures.add(pool.submit(new Runnable() {
				@Override public void run() {
					awaitUnchecked(go);
					for (int i = 0; i < 40; i++) {
						shared.clear();
						Thread.yield();
					}
				}
			}));
			go.countDown();
			for (Future<?> f : futures) f.get();
			assertEquals(3 * (600 + 75), ok.get());
			shared.clear();

			for (int round = 0; round < 200; round++) {
				final ConcurrentContextInterner race = ConcurrentContextInterner.forATN(ATNType.PARSER, 256);
				final CountDownLatch start = new CountDownLatch(1);
				final PredictionContext[] resA = new PredictionContext[64], resB = new PredictionContext[64];
				Future<?> fA = pool.submit(new Runnable() {
					@Override public void run() {
						awaitUnchecked(start);
						for (int i = 0; i < 64; i++) resA[i] = race.intern(loc(i));
					}
				});
				Future<?> fB = pool.submit(new Runnable() {
					@Override public void run() {
						awaitUnchecked(start);
						for (int i = 63; i >= 0; i--) resB[i] = race.internAfterMiss(loc(i));
					}
				});
				Future<?> fH = pool.submit(new Runnable() {
					@Override public void run() {
						awaitUnchecked(start);
						race.hintMaxState(128);
						race.hintMaxState(32);
						race.hintMaxState(128);
					}
				});
				start.countDown();
				fA.get();
				fB.get();
				fH.get();
				assertEquals("Round " + round, 64, race.size());
				for (int i = 0; i < 64; i++) {
					assertSame(resA[i], resB[i]);
					assertSame(resA[i], race.get(loc(i)));
				}
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	private static void awaitUnchecked(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException(e);
		}
	}
}
