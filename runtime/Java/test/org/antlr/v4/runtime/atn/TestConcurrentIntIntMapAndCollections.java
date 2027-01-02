/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL;
import static org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL;
import static org.antlr.v4.runtime.atn.TestOpenTablesAndScratchPool.expectThrows;
import static org.antlr.v4.runtime.atn.TestOpenTablesAndScratchPool.runPool;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link ConcurrentIntIntMapView} backing {@link ATN#LL1Table},
 * copy-on-write LL(1) publication and concurrency, {@link OpenAddressedHashSet},
 * {@link ConfigMergeTable}, and pure-Java runtime collection/ATN utilities.
 */
public class TestConcurrentIntIntMapAndCollections {

	private static ATN denseAtn(int maxTokenType, int decisions) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		atn.ensureLl1Dense(decisions);
		return atn;
	}

	@Test
	public void ll1MapContractOverflowNullGuardsAndEntrySet() {
		ATN atn = denseAtn(8, 4);
		ConcurrentMap<Integer, Integer> map = atn.LL1Table;
		assertTrue(map.isEmpty() && map.size() == 0 && map.get(42) == null && map.get("non-int") == null);
		assertFalse(map.containsKey("non-int") || map.containsValue("non-int") || map.containsValue(3));

		assertNull(map.put(1, 3));
		assertTrue(atn.ll1Table.dense[1] == 3 && map.containsKey(1) && map.containsValue(3) && !map.isEmpty());
		assertEquals(Integer.valueOf(3), map.put(1, 3));
		assertEquals(Integer.valueOf(3), map.put(1, 9));
		assertEquals(Integer.valueOf(9), map.put(1, 0));
		assertTrue(atn.ll1Table.dense[1] == 0 && map.containsKey(1) && map.containsValue(0) && map.size() == 1);
		assertTrue(Integer.valueOf(0).equals(map.remove(1)) && map.isEmpty());

		assertNull(map.put(2, Short.MAX_VALUE + 1));
		assertTrue(atn.ll1Table.dense[2] == 0 && map.containsValue(Short.MAX_VALUE + 1));
		assertTrue(Integer.valueOf(Short.MAX_VALUE + 1).equals(map.put(2, 4)) && atn.ll1Table.dense[2] == 4);

		ATN atn2 = denseAtn(4, 2);
		ConcurrentMap<Integer, Integer> m2 = atn2.LL1Table;
		assertTrue(m2.putIfAbsent(3, 4) == null && Integer.valueOf(4).equals(m2.putIfAbsent(3, 9)));
		assertTrue(m2.replace(3, 4, 5) && !m2.replace(3, 4, 6)
			&& Integer.valueOf(5).equals(m2.replace(3, 7)) && m2.replace(99 << 16, 1) == null);
		assertFalse(m2.remove(3, 99) || m2.remove("x", 7) || m2.remove(3, "x"));
		assertTrue(m2.remove("x") == null && m2.remove(3, 7) && m2.remove(3) == null);

		Runnable[] nullCalls = {
			() -> m2.put(null, 1), () -> m2.put(1, null), () -> m2.putIfAbsent(null, 1),
			() -> m2.putIfAbsent(1, null), () -> m2.replace(null, 1), () -> m2.replace(1, null),
			() -> m2.replace(null, 1, 2), () -> m2.replace(1, null, 2), () -> m2.replace(1, 2, null),
		};
		for (Runnable r : nullCalls) {
			expectThrows(NullPointerException.class, r);
		}

		int kOv = (99 << 16) + 1;
		m2.put(1, 4);
		m2.put(kOv, 12);
		assertTrue(m2.entrySet().size() == 2 && m2.entrySet().contains(entry(1, 4)) && m2.entrySet().contains(entry(kOv, 12)));
		Map<Integer, Integer> seen = new HashMap<Integer, Integer>();
		for (Map.Entry<Integer, Integer> e : m2.entrySet()) {
			seen.put(e.getKey(), e.getValue());
			if (e.getKey().intValue() == 1) {
				assertTrue(Integer.valueOf(4).equals(e.setValue(6)) && atn2.ll1Table.dense[1] == 6);
			}
		}
		assertEquals(new HashSet<Integer>(Arrays.asList(1, kOv)), seen.keySet());
		assertTrue(m2.entrySet().remove(entry(kOv, 12)));
		Iterator<Map.Entry<Integer, Integer>> it = m2.entrySet().iterator();
		it.next();
		it.remove();
		assertTrue(m2.isEmpty());
		m2.put(1, 8);
		m2.entrySet().clear();
		assertTrue(m2.isEmpty());
	}

	@Test
	public void ll1DenseBoundsOverflowHelpersPrecedenceCacheAndSentinelView() {
		ATN neg = new ATN(ATNType.PARSER, -1);
		neg.ensureLl1Dense(3);
		assertTrue(neg.ll1Table.stride == 1 && neg.ll1Table.dense.length == 3);
		for (int[] dims : new int[][] { { 65536, 65536 }, { 10000, 1000 }, { Integer.MAX_VALUE - 1, 4 } }) {
			ATN bad = new ATN(ATNType.PARSER, dims[0]);
			bad.ensureLl1Dense(dims[1]);
			assertEquals(0, bad.ll1Table.dense.length);
		}

		ATN atn = denseAtn(2, 1);
		int stride = atn.ll1Table.stride;
		byte[] first = atn.ll1Table.dense;
		first[0] = 11;
		atn.ensureLl1Dense(1);
		assertTrue(first != atn.ll1Table.dense && first[0] == 11 && atn.ll1Table.dense[0] == 0);
		atn.ensureLl1Dense(4);
		assertEquals(4 * stride, atn.ll1Table.dense.length);
		atn.LL1Table.put(5, 7);
		assertTrue(atn.ll1Table.dense[stride + 2] == 0 && Integer.valueOf(7).equals(atn.LL1Table.get(5)));

		ATN ov = new ATN(ATNType.PARSER, 2);
		assertEquals(ATN.INVALID_ALT_NUMBER, ov.getLl1Overflow(0, 1));
		ov.putLl1Overflow(0, 1, 0);
		assertNull(ov.ll1Overflow);
		ov.putLl1Overflow(0, 1, 4);
		assertEquals(Integer.valueOf(4), ov.LL1Table.get(1));
		ov.clearDFA();
		assertTrue(ov.LL1Table.isEmpty());

		ATN prec = denseAtn(8, 2);
		assertEquals(ATN.INVALID_ALT_NUMBER, prec.cachedPrecedenceAlt(0, 0, 1));
		prec.cachePrecedenceAlt(0, 3, 1, 2);
		prec.cachePrecedenceAlt(0, 3, 1, 5);
		prec.cachePrecedenceAlt(0, 100, 2, 7);
		prec.cachePrecedenceAlt(0, 200, 3, 9);
		assertTrue(prec.cachedPrecedenceAlt(0, 3, 1) == 2 && prec.cachedPrecedenceAlt(0, 100, 2) == 7
			&& prec.cachedPrecedenceAlt(0, 200, 3) == 9
			&& prec.cachedPrecedenceAlt(0, 201, 3) == ATN.INVALID_ALT_NUMBER);
		prec.clearDFA();
		assertEquals(ATN.INVALID_ALT_NUMBER, prec.cachedPrecedenceAlt(0, 3, 1));

		ATN nullAtn = new ATN(ATNType.PARSER, 4);
		assertTrue(nullAtn.LL1Table.size() == 0 && nullAtn.LL1Table.isEmpty()
			&& !nullAtn.LL1Table.containsValue(1) && !nullAtn.LL1Table.entrySet().iterator().hasNext());
		nullAtn.LL1Table.clear();

		ATN emptyAtn = denseAtn(4, 0);
		emptyAtn.LL1Table.clear();
		emptyAtn.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 0, 0);
		assertTrue(emptyAtn.LL1Table.size() == 0 && !emptyAtn.LL1Table.entrySet().iterator().hasNext());

		ATN sent = denseAtn(4, 2);
		sent.ll1Table.dense[1] = (byte) ATN.LL1_NO_VIABLE_ALT;
		ConcurrentMap<Integer, Integer> view = sent.LL1Table;
		assertTrue(view.get(1) == null && view.isEmpty() && !view.entrySet().iterator().hasNext()
			&& view.replace(1, 2) == null && view.remove(1) == null && view.putIfAbsent(1, 3) == null);
		sent.ll1Table.dense[2] = (byte) ATN.LL1_NO_VIABLE_ALT;
		assertTrue(view.size() == 1 && !view.isEmpty() && view.entrySet().size() == 1 && view.get(2) == null);
		Iterator<Map.Entry<Integer, Integer>> it = view.entrySet().iterator();
		assertTrue(Integer.valueOf(1).equals(it.next().getKey()) && !it.hasNext());
	}

	@Test
	public void ll1CopyOnWriteLearningGuardsAndExpectedTokensEdgeCases() {
		ATN atn = buildValidTwoAltAtn();
		byte[] pre = atn.ll1Table.dense;
		atn.ensureStaticLl1Seeded();
		assertTrue(pre != atn.ll1Table.dense && pre[1] == 0 && atn.ll1Table.dense[1] == 1
			&& atn.ll1Table.dense[2] == 2 && atn.ll1Table.dense[3] == (byte) ATN.LL1_NO_VIABLE_ALT);

		for (int[] c : new int[][] { { 0, 1, 9 }, { 0, 3, 2 }, { -1, 1, 1 }, { 0, -1, 1 }, { 0, 1, 0 }, { 0, 1, 300 }, { 0, 1, 301 } }) {
			atn.learnLl1Alt(c[0], c[1], c[2]);
		}
		assertTrue(atn.ll1Table.dense[1] == 1 && atn.getLl1Overflow(0, 1) == 300);

		assertDenseCow(atn, 1, 1, 7, () -> atn.LL1Table.put(1, 7));
		assertDenseCow(atn, 1, 7, 8, () -> assertTrue(atn.LL1Table.replace(1, 7, 8)));
		assertDenseCow(atn, 1, 8, 0, () -> assertEquals(Integer.valueOf(8), atn.LL1Table.remove(1)));
		assertDenseCow(atn, 2, 2, 0, () -> atn.LL1Table.clear());

		atn.learnLl1Alt(0, 2, 2);
		atn.learnLl1Alt(0, 2, 5);
		assertEquals(2, atn.ll1Table.dense[2]);

		atn.LL1Table.clear();
		atn.LL1Table.put(1, 300);
		atn.learnLl1Alt(0, 1, 2);
		assertTrue(atn.ll1Table.dense[1] == 0 && atn.LL1Table.size() == 1
			&& Integer.valueOf(300).equals(atn.LL1Table.get(1)));
		atn.learnLl1Alt(99, 1, 2);
		assertEquals(2, atn.getLl1Overflow(99, 1));

		// Full-context and dipped outer-context accepts must not pollute SLL ll1Table
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState s0 = b.rule(0), s1 = b.rule(1), r = b.rule(2);
		BasicState s0F = b.basic(0), s1F = b.basic(1), rAlt1 = b.basic(2), rAlt2 = b.basic(2);
		BasicBlockStartState rDec = b.block(2);
		call(s0, r, 0, s0F);
		atom(s0F, s0.stopState, 1);
		call(s1, r, 0, s1F);
		atom(s1F, s1.stopState, 2);
		eps(r, rDec);
		eps(rDec, rAlt1);
		eps(rDec, rAlt2);
		atom(rAlt1, rDec.endState, 3);
		eps(rAlt2, rDec.endState);
		eps(rDec.endState, r.stopState);
		eps(r.stopState, s0F);
		eps(r.stopState, s1F);
		ATN dipAtn = freezeRaw(b.buildRaw(), 1);
		dipAtn.staticLl1Seeded = true;

		Parser pA = newStubParser(dipAtn, 1);
		pA.getInterpreter().optimize_ll1 = true;
		assertEquals(2, pA.getInterpreter().adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));
		assertEquals(0, dipAtn.ll1Table.dense[1]);

		Parser pC = newStubParser(dipAtn, 3);
		ParserATNSimulator simC = pC.getInterpreter();
		simC.optimize_ll1 = true;
		simC.enable_global_context_dfa = true;
		ParserRuleContext ctxS0 = ruleCtx(s0.stateNumber);
		assertTrue(simC.adaptivePredict(pC.getInputStream(), 0, ctxS0, true) == 1 && dipAtn.ll1Table.dense[3] == 0);
		assertTrue(simC.adaptivePredict(pC.getInputStream(), 0, ctxS0, false) == 1 && dipAtn.ll1Table.dense[3] == 1);

		// Edge cases: null/malformed ll1Table, ensureStaticLl1Seeded, contextCache, getExpectedTokens
		ATN fresh = new ATN(ATNType.PARSER, 4);
		fresh.cachePrecedenceAlt(0, 0, 1, 1);
		assertEquals(ATN.INVALID_ALT_NUMBER, fresh.cachedPrecedenceAlt(0, 0, 1));
		fresh.learnLl1Alt(0, 1, 2);
		assertTrue(!fresh.LL1Table.isEmpty() && !fresh.LL1Table.containsValue(999));

		ATN dense2 = denseAtn(4, 2);
		dense2.learnLl1Alt(0, 100, 1);
		assertEquals(1, dense2.getLl1Overflow(0, 100));
		ATN mal = new ATN(ATNType.PARSER, 4);
		mal.ll1Table = new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 2);
		mal.learnLl1Alt(1, 2, 1);
		mal.ll1Table = new ATN.Ll1Table(new byte[1], 10, 1);
		mal.learnLl1Alt(0, 5, 2);
		assertTrue(mal.getLl1Overflow(1, 2) == 1 && mal.getLl1Overflow(0, 5) == 2);

		for (ATN a : new ATN[] { buildLexerMatchA(), new ATN(ATNType.PARSER, 2) }) {
			a.buildAndPublishStaticSummary();
			a.ensureStaticLl1Seeded();
			a.ensureStaticLl1Seeded();
		}
		ATN noRules = new ATN(ATNType.PARSER, 2);
		noRules.addState(new BasicState());
		noRules.ensureStaticLl1Seeded();
		noRules.clearDFA();

		ATN parserAtn = buildParserAorB();
		for (ATN.Ll1Table t : new ATN.Ll1Table[] { null, new ATN.Ll1Table(new byte[1], 1, 1) }) {
			parserAtn.ll1Table = t;
			parserAtn.staticLl1Seeded = false;
			parserAtn.ensureStaticLl1Seeded();
		}
		parserAtn.getCachedContext(new SingletonPredictionContext(EMPTY_LOCAL, 1));
		assertTrue(parserAtn.getContextCacheSize() > 0);
		parserAtn.freezeStatesSnapshot();

		ATN exp = buildParserAB();
		int stopNum = exp.ruleToStopState[0].stateNumber;
		assertTrue(exp.getExpectedTokens(2, ruleCtx(999)).contains(2));
		BasicState deadInvoke = new BasicState();
		exp.addState(deadInvoke);
		exp.states.add(null);
		for (int inv : new int[] { 999, deadInvoke.stateNumber, exp.states.size() - 1 }) {
			assertTrue(exp.getExpectedTokens(stopNum, ruleCtx(inv)).contains(Token.EOF));
		}
		exp.states.set(1, null);
		expectThrows(IllegalArgumentException.class, () -> exp.getExpectedTokens(1, ParserRuleContext.emptyContext()));
		assertEquals("'A'", vocabABC().getDisplayName(1));
	}

	@Test
	public void ll1ConcurrentPutIfAbsentAndAdaptivePredictMutationStress() throws Exception {
		final ConcurrentMap<Integer, Integer> table = denseAtn(64, 4).LL1Table;
		int nulls = 0, sevens = 0;
		for (Integer r : runPool(8, () -> table.putIfAbsent(42, 7))) {
			if (r == null) {
				nulls++;
			}
			else if (r.intValue() == 7) {
				sevens++;
			}
		}
		assertTrue(nulls == 1 && sevens == 7 && Integer.valueOf(7).equals(table.get(42)));

		final ATN atn = buildValidTwoAltAtn();
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		final CountDownLatch started = new CountDownLatch(1);
		Thread writer = new Thread(() -> {
			started.countDown();
			try {
				for (int i = 0; !stop.get(); i++) {
					switch (i & 3) {
						case 0:
							atn.clearDFA();
							break;
						case 1:
							atn.LL1Table.put(1, 1);
							atn.LL1Table.replace(1, 1, 1);
							break;
						case 2:
							atn.LL1Table.remove(1);
							break;
						default:
							atn.LL1Table.clear();
							break;
					}
				}
			}
			catch (Throwable t) {
				failure.compareAndSet(null, t);
			}
		});
		try {
			writer.start();
			assertTrue(started.await(15, TimeUnit.SECONDS));
			Parser pA = newStubParser(atn, 1), pB = newStubParser(atn, 2), pC = newStubParser(atn, 3);
			ParserATNSimulator simA = pA.getInterpreter(), simB = pB.getInterpreter(), simC = pC.getInterpreter();
			for (int iter = 0; iter < 5000; iter++) {
				int fastA = simA.tryFastLl1(pA.getInputStream(), 0);
				assertTrue("Unexpected tryFastLl1: " + fastA, fastA == 0 || fastA == 1);
				assertEquals(1, simA.adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));
				assertEquals(2, simB.adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));
				expectThrows(NoViableAltException.class,
					() -> simC.adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext()));
			}
		}
		catch (Throwable t) {
			failure.compareAndSet(null, t);
		}
		finally {
			stop.set(true);
			writer.join(15_000L);
			assertFalse("writer thread hung", writer.isAlive());
		}
		if (failure.get() != null) {
			throw new AssertionError("Concurrent LL(1) stress failed", failure.get());
		}
	}

	@Test
	public void openAddressedHashSetAndConfigMergeTableContracts() {
		OpenAddressedHashSet<String> set = new OpenAddressedHashSet<String>(8);
		assertTrue(set.isEmpty() && !set.contains("a") && !set.remove("a"));
		set.clear();
		set.clear();
		assertTrue(set.add("x") && !set.isEmpty() && !set.add("x") && set.add("y") && set.remove("x") && !set.remove("x"));
		assertTrue(set.add(null) && !set.add(null) && set.contains(null));
		set.clear();
		set.clear();
		assertTrue(set.isEmpty() && !set.contains(null));
		assertTrue(set.add(null) && !set.isEmpty());
		assertArrayEquals(new Object[] { null }, set.toArray());
		assertTrue(set.remove(null) && set.isEmpty());

		BasicState st = state(7);
		OpenAddressedHashSet<ATNConfig> cfgSet = new OpenAddressedHashSet<ATNConfig>(4);
		ATNConfig ca = cfg(st, EMPTY_LOCAL), cb = cfg(st, EMPTY_LOCAL);
		assertTrue(cfgSet.add(ca) && !cfgSet.add(cb) && cfgSet.contains(cb) && cfgSet.remove(cb));

		assertTrue(set.addAll(Arrays.asList("a", "b", "c", "d")) && !set.addAll(Arrays.asList("a", "b")));
		assertTrue(set.containsAll(Arrays.asList("a", "c")) && !set.containsAll(Arrays.asList("a", "z")));
		assertTrue(set.removeAll(Arrays.asList("b", "d", "z")));
		Set<String> refSet = new HashSet<String>(Arrays.asList("a", "c"));
		assertTrue(refSet.equals(set) && set.equals(refSet) && refSet.hashCode() == set.hashCode());
		assertTrue(set.retainAll(Collections.singleton("a")) && !set.retainAll(Collections.singleton("a")));
		assertArrayEquals(new Object[] { "a" }, set.toArray());

		set.addAll(Arrays.asList("b", "c"));
		Iterator<String> it = set.iterator();
		expectThrows(IllegalStateException.class, it::remove);
		int count = 0;
		while (it.hasNext()) {
			count++;
			if ("b".equals(it.next())) {
				it.remove();
			}
		}
		assertTrue(count == 3 && set.size() == 2 && !set.contains("b"));
		expectThrows(NoSuchElementException.class, it::next);

		set.clear();
		set.add("a");
		Iterator<String> sit = set.iterator();
		set.add("b");
		assertEquals("a", sit.next());
		sit.remove();
		expectThrows(IllegalStateException.class, sit::remove);
		assertTrue(!sit.hasNext() && set.size() == 1);

		OpenAddressedHashSet<Integer> grown = new OpenAddressedHashSet<Integer>(2);
		for (int i = 0; i < 64; i++) {
			assertTrue(grown.add(i));
		}
		assertTrue(grown.size() == 64 && !grown.contains("x") && !grown.remove("x"));
		grown.clear();
		grown.clear();
		assertTrue(grown.add(100) && grown.contains(100));

		ConfigMergeTable tbl = new ConfigMergeTable(4);
		ATNConfig c0 = cfg(state(0), 0, EMPTY_LOCAL), c1 = cfg(state(1), EMPTY_LOCAL), c2 = cfg(state(2), 2, EMPTY_LOCAL);
		tbl.indexInsert(tbl.indexOfStateAlt(1, 1), c1, null);
		tbl.indexInsert(tbl.indexOfStateAlt(2, 2), c2, null);
		tbl.indexInsert(tbl.indexOfStateAlt(0, 0), c0, null);
		assertTrue(tbl.indexGet(tbl.indexOfStateAlt(1, 1)) == c1 && tbl.indexGet(tbl.indexOfStateAlt(0, 0)) == c0);
		tbl.clear();
		int capAfter = tbl.capacity();
		tbl.indexInsert(tbl.indexOfStateAlt(9, 1), cfg(state(9), EMPTY_LOCAL), null);
		assertEquals(capAfter, tbl.capacity());
		tbl.clear();
		tbl.clear();

		ConfigMergeTable defTbl = new ConfigMergeTable();
		int defCap = defTbl.capacity();
		defTbl.clear();
		defTbl.clear();
		assertEquals(defCap, defTbl.capacity());
		defTbl.indexInsert(defTbl.indexOfStateAlt(1, 1), c1, null);
		ConfigMergeTable copyTbl = defTbl.copy();
		assertSame(c1, copyTbl.indexGet(copyTbl.indexOfStateAlt(1, 1)));
		copyTbl.clear();
		copyTbl.clear();
		assertEquals(1, defTbl.size());
	}

	@Test
	public void predictionModeSemanticContextConflictDetectorSwarAndSerializer() {
		assertFalse(oneAlt(new ATNConfigSet()));
		BasicState s1a = state(10), s1b = state(10), s2 = state(20);
		assertTrue(oneAlt(setOf(s1a, 1, 0)) && oneAlt(setOf(s1a, 1, 1, s1a, 1, 2)) && oneAlt(setOf(s1a, 1, 0, s2, 2, 0)));
		assertFalse(oneAlt(setOf(s1a, 1, 0, s1a, 2, 0)) || oneAlt(setOf(s1a, 1, 0, s1b, 2, 0))
			|| oneAlt(setOf(s1a, 1, 0, s1b, 2, 0, s1a, 3, 0)));
		assertTrue(oneAlt(setOf(s1a, 1, 0, s1a, 2, 0, s2, 1, 5, s2, 1, 6)));

		ATNConfigSet largeMulti = new ATNConfigSet();
		for (int i = 0; i < 12; i++) {
			int sn = HashMixTestUtil.invMix32((i << 5) | 31);
			BasicState sa = state(sn), sb = state(sn);
			largeMulti.add(cfg(sa, EMPTY_LOCAL));
			largeMulti.add(cfg(sb, 2, EMPTY_LOCAL));
			largeMulti.add(cfg(sa, 3, EMPTY_LOCAL));
		}
		assertFalse(oneAlt(largeMulti));

		ATNConfigSet largeOne = new ATNConfigSet();
		for (int i = 0; i < 10; i++) {
			BasicState s = state(HashMixTestUtil.invMix32((i << 5) | 31));
			largeOne.add(cfg(s, EMPTY_LOCAL));
			largeOne.add(i < 9 ? cfg(s, 2, EMPTY_LOCAL) : cfg(s, new SingletonPredictionContext(EMPTY_LOCAL, 99)));
		}
		assertTrue(oneAlt(largeOne));

		SemanticContext acc = SemanticContext.NONE, other = new SemanticContext.PrecedencePredicate(3);
		for (int i = 0; i < 20; i++) {
			acc = SemanticContext.and(acc, new SemanticContext.Predicate(i / 5, i % 5, false));
		}
		for (int i = 10; i < 22; i++) {
			other = SemanticContext.and(other, new SemanticContext.Predicate(i / 5, i % 5, false));
		}
		assertEquals(23, ((SemanticContext.AND) SemanticContext.and(acc, other)).opnds.length);

		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext cA = new SingletonPredictionContext(EMPTY_LOCAL, 10);
		PredictionContext cB = new SingletonPredictionContext(EMPTY_LOCAL, 20);
		PredictionContext cAB = cache.join(cA, cB);
		ATNConfigSet exactSet = new ATNConfigSet();
		for (PredictionContext c : new PredictionContext[] { cA, cB }) {
			exactSet.add(cfg(s1a, c));
			exactSet.add(cfg(s1a, 70, c));
		}
		exactSet.add(cfg(s2, cAB));
		exactSet.add(cfg(s2, 70, cAB));
		ConflictDetector det = new ConflictDetector();
		assertTrue(det.detect(exactSet, cache, true).isExact());

		ATNConfigSet nonExact = new ATNConfigSet();
		nonExact.add(cfg(s1a, cA));
		nonExact.add(cfg(s1a, cB));
		nonExact.add(cfg(s1a, 70, cB));
		assertFalse(det.detect(nonExact, cache, true).isExact());

		assertSame(IntervalSet.EMPTY_SET, mat(new long[1], 0, 0, 0));
		assertSame(IntervalSet.EMPTY_SET, mat(new long[2], 0, 2, 127));
		assertSame(IntervalSet.EMPTY_SET, mat(new long[] { 1L }, 0, 1, 63));
		IntervalSet s0 = mat(new long[] { 1L | 2L | 4L | 8L | (1L << 10) | (1L << 62) }, 0, 1, 62);
		assertTrue(s0.isReadonly());
		assertEquals(Arrays.asList(Interval.of(Token.EOF, Token.EOF), Interval.of(1, 3), Interval.of(10, 10)), s0.getIntervals());
		assertEquals(Arrays.asList(Interval.of(Token.EOF, Token.EOF), Interval.of(1, 129), Interval.of(138, 138)),
			mat(new long[] { -1L, -1L, 3L | (1L << 10) | (1L << 63) }, 0, 3, 191).getIntervals());
		assertEquals(Arrays.asList(Interval.of(63, 65)), mat(new long[] { 0L, 1L << 63, 3L }, 1, 2, -1).getIntervals());

		PredictionContext c1 = EMPTY_LOCAL.getChild(10), c2 = c1.getChild(20), c3 = c2.getChild(30);
		ATNConfig cfgS = cfg(s1a, c3), cfgE = cfg(s1a, EMPTY_FULL);
		assertTrue(cfgS.contains(cfgS) && cfgS.contains(cfg(s1a, c3)) && cfgE.contains(cfg(s1a, EMPTY_FULL)));
		assertFalse(cfgS.contains(cfgE) || cfgE.contains(cfgS) || cfgS.contains(cfg(s1a, c2))
			|| cfgS.contains(cfg(s1a, c1.getChild(99).getChild(30))));
		PredictionContext deepA = EMPTY_FULL, deepB = EMPTY_FULL;
		for (int i = 1; i <= 20; i++) {
			deepA = deepA.getChild(i);
			deepB = deepB.getChild(100 + i);
		}
		PredictionContext wide = PredictionContext.join(deepA, deepB, cache);
		for (int k = 0; k < 10; k++) {
			wide = PredictionContext.join(wide, EMPTY_FULL.getChild(200 + k).getChild(300 + k), cache);
		}
		ATNConfig wideCfg = cfg(s1a, wide);
		assertTrue(wideCfg.contains(cfg(s1a, deepA)) && wideCfg.contains(cfg(s1a, deepB))
			&& wideCfg.contains(cfg(s1a, EMPTY_FULL.getChild(205).getChild(305))));
		assertFalse(wideCfg.contains(cfg(s1a, EMPTY_FULL.getChild(999)))
			|| wideCfg.contains(cfg(s1a, EMPTY_FULL.getChild(205).getChild(999))));
		ATNConfig superCfg = cfg(s1a, PredictionContext.join(
			PredictionContext.join(EMPTY_FULL.getChild(50), EMPTY_FULL.getChild(51), cache).getChild(70),
			EMPTY_FULL.getChild(60).getChild(70), cache));
		assertTrue(superCfg.contains(cfg(s1a, EMPTY_FULL.getChild(51).getChild(70)))
			&& !superCfg.contains(cfg(s1a, EMPTY_FULL.getChild(52).getChild(70))));

		AtnBuilder sb = AtnBuilder.parser(200);
		RuleStartState start = sb.rule(0);
		ATNState prev = start;
		for (int i = 0; i < 40; i++) {
			BasicState next = sb.basic(0);
			IntervalSet is = i < 25 ? IntervalSet.of(i + 1, i + 2) : IntervalSet.of(0x10000 + i, 0x10005 + i);
			prev.addTransition(i % 2 == 0 ? new SetTransition(next, is) : new NotSetTransition(next, is));
			prev = next;
		}
		BasicState dup1 = sb.basic(0), dup2 = sb.basic(0);
		prev.addTransition(new SetTransition(dup1, IntervalSet.of(1, 2)));
		dup1.addTransition(new SetTransition(dup2, new IntervalSet()));
		eps(dup2, start.stopState);
		ATN serAtn = sb.buildRaw();
		IntegerList serialized = ATNSerializer.getSerialized(serAtn, Collections.singletonList("r0"));
		ATN restored = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(serAtn, Collections.singletonList("r0")));
		assertTrue(serialized.size() > 0 && restored.states.size() == serAtn.states.size());

		AtnBuilder tb = AtnBuilder.parser(10);
		RuleStartState tc = tb.rule(0);
		BasicState e1 = tb.basic(0), e2 = tb.basic(0), e3 = tb.basic(0), dead = tb.basic(0), detached = state(-1);
		eps(e1, e2);
		eps(e2, e1);
		eps(e2, e3);
		eps(e3, tc.stopState);
		atom(dead, tc.stopState, 1);
		eps(detached, tc.stopState);
		RuleTransition rt1 = call(tb.basic(0), tc, 0, tc.stopState);
		RuleTransition rt2 = call(tb.basic(0), tc, 0, e1);
		RuleTransition rt3 = call(tb.basic(0), tc, 0, dead);
		RuleTransition rt4 = call(tb.basic(0), tc, 0, detached);
		ATNDeserializationOptimizer.identifyTailCalls(tb.buildRaw());
		assertTrue(rt1.tailCall && rt2.tailCall && !rt3.tailCall && rt4.tailCall);

		ATN badTail = new ATN(ATNType.PARSER, 10);
		BasicState caller = new BasicState();
		badTail.addState(caller);
		BasicState negA = state(-1), negB = state(-2);
		eps(negA, negB);
		eps(negB, negA);
		call(caller, tc, 0, negA);
		expectThrows(IllegalArgumentException.class, () -> ATNDeserializationOptimizer.identifyTailCalls(badTail));
	}

	@Test
	public void testConcurrentIntIntMapViewTruncatedDenseAndVisitedCacheEdges() {
		// 1. ConcurrentIntIntMapView: truncated dense array (safeRows * stride > dense.length) hits all 4 break lines
		//    (L249, L291, L352, L497) + stride <= 0 and dense.length == 0 branches (L281, L342, L487)!
		ATN atn = buildValidTwoAltAtn();
		ConcurrentIntIntMapView view = new ConcurrentIntIntMapView(atn);

		// Truncated dense: safeRows=4, stride=4, dense length=4 (only 1 row populated; d=1 breaks with baseL >= dense.length!)
		atn.ll1Table = new ATN.Ll1Table(new byte[] { 0, 1, 0, 0 }, 4, 4);
		assertEquals(1, view.size());
		assertFalse(view.isEmpty());
		assertTrue(view.containsValue(1));
		assertFalse(view.containsValue(2));
		assertEquals(1, view.entrySet().size());

		// Empty dense contents with safeRows=4, stride=4, dense length=4 so isEmpty() scans all rows and hits L291!
		atn.ll1Table = new ATN.Ll1Table(new byte[4], 4, 4);
		assertEquals(0, view.size());
		assertTrue(view.isEmpty());
		assertFalse(view.containsValue(1));
		assertEquals(0, view.entrySet().size());

		// Zero-length dense and non-positive stride hit guard branches on L281, L342, L487!
		atn.ll1Table = new ATN.Ll1Table(new byte[0], 4, 4);
		assertEquals(0, view.size());
		assertTrue(view.isEmpty());
		assertFalse(view.containsValue(1));
		assertEquals(0, view.entrySet().size());
		atn.ll1Table = new ATN.Ll1Table(new byte[4], 0, 4);
		assertEquals(0, view.size());
		assertTrue(view.isEmpty());
		assertFalse(view.containsValue(1));
		assertEquals(0, view.entrySet().size());

		// 2. ClosureVisitedSet.CtxVisitedTable.matchesEntry hash-collision unequal PredictionContexts (L253)!
		ClosureVisitedSet visited = new ClosureVisitedSet(16);
		SingletonPredictionContext c1 = new SingletonPredictionContext(EMPTY_FULL, 10, 7777);
		SingletonPredictionContext c2 = new SingletonPredictionContext(EMPTY_FULL, 11, 7777);
		long tag = ClosureVisitedSet.packKey(5, 1, 0, ClosureVisitedSet.KIND_INTRA_RULE);
		assertTrue(visited.addWithContext(tag, c1, SemanticContext.NONE));
		assertFalse(visited.addWithContext(tag, new SingletonPredictionContext(EMPTY_FULL, 10, 7777), SemanticContext.NONE));
		assertTrue(visited.addWithContext(tag, c2, SemanticContext.NONE));

		// 3. PredictionContextCache: isOversized (joinContexts > maxCap & disabled), EMPTY_FULL join with non-empty,
		//    and IdentityCommutativePredictionContextOperands commutative equals (x == other.y && y == other.x)!
		assertFalse(PredictionContextCache.UNCACHED.isOversized(0));
		PredictionContextCache tinyCache = new PredictionContextCache();
		PredictionContext pA = EMPTY_FULL.getChild(1);
		PredictionContext pB = EMPTY_FULL.getChild(2);
		PredictionContext pNoEmpty = EMPTY_LOCAL.getChild(3);
		PredictionContext j1 = tinyCache.join(EMPTY_FULL, pNoEmpty);
		PredictionContext j2 = tinyCache.join(pNoEmpty, EMPTY_FULL);
		assertEquals(j1, j2);
		// Grow joinContexts past 32 while contexts stays small -> triggers joinContexts.capacity() > maxCapacity!
		for (int i = 1; i <= 40; i++) {
			tinyCache.join(EMPTY_FULL.getChild(i), EMPTY_FULL.getChild(100 + i));
		}
		assertTrue(tinyCache.isOversized(32));
		// IdentityCommutativePredictionContextOperands commutative equality: (pA, pB) == (pB, pA) != (pA, pNoEmpty)
		PredictionContextCache.IdentityCommutativePredictionContextOperands pairAB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(pA, pB);
		PredictionContextCache.IdentityCommutativePredictionContextOperands pairBA =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(pB, pA);
		PredictionContextCache.IdentityCommutativePredictionContextOperands pairAC =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(pA, pNoEmpty);
		assertEquals(pairAB, pairBA);
		assertFalse(pairAB.equals(pairAC));
	}

	private static boolean oneAlt(ATNConfigSet s) { return PredictionMode.hasStateAssociatedWithOneAlt(s); }
	private static IntervalSet mat(long[] w, int off, int stride, int eof) { return ATNLl1TableSupport.materializeTokenIntervalSet(w, off, stride, eof); }
	private static Map.Entry<Integer, Integer> entry(int k, int v) { return new AbstractMap.SimpleEntry<Integer, Integer>(k, v); }
	private static ATNConfig cfg(ATNState s, PredictionContext c) { return ATNConfig.create(s, 1, c); }
	private static ATNConfig cfg(ATNState s, int alt, PredictionContext c) { return ATNConfig.create(s, alt, c); }
	private static ParserRuleContext ruleCtx(int inv) { return new ParserRuleContext(ParserRuleContext.emptyContext(), inv); }

	private static BasicState state(int number) {
		BasicState s = new BasicState();
		s.stateNumber = number;
		return s;
	}

	private static void assertDenseCow(ATN atn, int idx, int oldVal, int newVal, Runnable mut) {
		byte[] snap = atn.ll1Table.dense;
		mut.run();
		assertTrue(snap != atn.ll1Table.dense && snap[idx] == oldVal && atn.ll1Table.dense[idx] == newVal);
	}

	private static ATNConfigSet setOf(Object... triples) {
		ATNConfigSet s = new ATNConfigSet();
		for (int i = 0; i < triples.length; i += 3) {
			int ret = (Integer) triples[i + 2];
			PredictionContext ctx = ret == 0 ? EMPTY_LOCAL : new SingletonPredictionContext(EMPTY_LOCAL, ret);
			s.add(ATNConfig.create((ATNState) triples[i], (Integer) triples[i + 1], ctx));
		}
		return s;
	}

	private static ATN freezeRaw(ATN atn, int decisions) {
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(decisions);
		return atn;
	}

	private static ATN buildValidTwoAltAtn() {
		AtnBuilder b = AtnBuilder.parser(3);
		RuleStartState start = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState alt1 = b.basic(0), alt2 = b.basic(0);
		eps(start, dec);
		eps(dec, alt1);
		eps(dec, alt2);
		atom(alt1, dec.endState, 1);
		atom(alt2, dec.endState, 2);
		eps(dec.endState, start.stopState);
		ATN atn = freezeRaw(b.buildRaw(), 1);
		atn.buildAndPublishStaticSummary();
		return atn;
	}

	private static Parser newStubParser(final ATN atn, int tokenType) {
		CommonTokenStream stream = new CommonTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(tokenType, String.valueOf(tokenType)))));
		stream.LA(1);
		Parser parser = new Parser(stream) {
			@Override @Deprecated public String[] getTokenNames() { return null; }
			@Override public Vocabulary getVocabulary() { return vocabABC(); }
			@Override public String[] getRuleNames() { return new String[] { "s0", "s1", "r" }; }
			@Override public String getGrammarFileName() { return "Ll1Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		parser.removeErrorListeners();
		parser.setInterpreter(new ParserATNSimulator(parser, atn));
		return parser;
	}
}
