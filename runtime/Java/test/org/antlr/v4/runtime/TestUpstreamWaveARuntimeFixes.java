/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFASerializer;
import org.antlr.v4.runtime.misc.AbstractEqualityComparator;
import org.antlr.v4.runtime.misc.FlexibleHashMap;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.LinkedList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for Wave A runtime core fixes ({@code U1}, {@code U10}).
 */
public class TestUpstreamWaveARuntimeFixes {

	private static final class ChildFirstRuntimeClassLoader extends URLClassLoader {
		ChildFirstRuntimeClassLoader(URL[] urls, ClassLoader parent) {
			super(urls, parent);
		}

		@Override
		protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
			if (name.startsWith("org.antlr.v4.runtime.atn.SemanticContext")
				|| name.startsWith("org.antlr.v4.runtime.misc.MurmurHash")) {
				synchronized (getClassLoadingLock(name)) {
					Class<?> loaded = findLoadedClass(name);
					if (loaded == null) {
						loaded = findClass(name);
					}
					if (resolve) {
						resolveClass(loaded);
					}
					return loaded;
				}
			}
			return super.loadClass(name, resolve);
		}
	}

	private static final class ExposedDFASerializer extends DFASerializer {
		ExposedDFASerializer(DFA dfa, String[] ruleNames, ATN atn) {
			super(dfa, VocabularyImpl.EMPTY_VOCABULARY, ruleNames, atn);
		}

		String contextLabel(int stateIndex) {
			return getContextLabel(stateIndex);
		}
	}

	private static final class ExposedFlexibleHashMap<K, V> extends FlexibleHashMap<K, V> {
		ExposedFlexibleHashMap(AbstractEqualityComparator<? super K> comparator, int initialCapacity, int initialBucketCapacity) {
			super(comparator, initialCapacity, initialBucketCapacity);
		}

		int bucketArrayLength() {
			return buckets.length;
		}

		int currentInitialCapacity() {
			return initialCapacity;
		}

		int currentThreshold() {
			return threshold;
		}

		LinkedList<Entry<K, V>>[] rawBuckets() {
			return buckets;
		}
	}

	@Test
	public void semanticContextConcurrentClinitNeverDeadlocks() throws Exception {
		URL codeSource = SemanticContext.class.getProtectionDomain().getCodeSource().getLocation();
		assertNotNull(codeSource);
		URL[] urls = new URL[] { codeSource };
		ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();

		for (int iter = 0; iter < 50; iter++) {
			try (ChildFirstRuntimeClassLoader cl = new ChildFirstRuntimeClassLoader(urls, SemanticContext.class.getClassLoader())) {
				final CyclicBarrier barrier = new CyclicBarrier(2);
				final AtomicReference<Throwable> failure = new AtomicReference<>();

				Thread t1 = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							Class<?> semClass = Class.forName("org.antlr.v4.runtime.atn.SemanticContext", false, cl);
							barrier.await(5, TimeUnit.SECONDS);
							Field noneField = semClass.getField("NONE");
							assertNotNull(noneField.get(null));
						}
						catch (Throwable t) {
							failure.compareAndSet(null, t);
						}
					}
				}, "semctx-none-" + iter);

				Thread t2 = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							Class<?> predClass = Class.forName("org.antlr.v4.runtime.atn.SemanticContext$Predicate", false, cl);
							barrier.await(5, TimeUnit.SECONDS);
							Object pred = predClass.getConstructor(int.class, int.class, boolean.class)
								.newInstance(0, 0, Boolean.FALSE);
							assertNotNull(pred);
						}
						catch (Throwable t) {
							failure.compareAndSet(null, t);
						}
					}
				}, "semctx-pred-" + iter);

				t1.start();
				t2.start();
				t1.join(5000L);
				t2.join(5000L);

				if (t1.isAlive() || t2.isAlive()) {
					long[] deadlocked = threadBean.findDeadlockedThreads();
					t1.interrupt();
					t2.interrupt();
					fail("SemanticContext <clinit> deadlock detected on iteration " + iter
						+ " (deadlocked=" + (deadlocked != null ? deadlocked.length : 0) + ")");
				}
				if (failure.get() != null) {
					fail("Concurrent <clinit> failed on iteration " + iter + ": " + failure.get());
				}
			}
		}
	}

	@Test
	public void atnConfigAndSetMixedNoneAndPredicateSemantics() {
		BasicState state = new BasicState();
		state.stateNumber = 12;
		SemanticContext.Predicate pred = new SemanticContext.Predicate(1, 0, false);

		ATNConfig cNone = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE);
		ATNConfig cNone2 = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE);
		ATNConfig cPred = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL, pred);

		assertTrue(cNone.equals(cNone2));
		assertTrue(cNone.contains(cNone2));
		assertFalse(cNone.equals(cPred));
		assertFalse(cPred.equals(cNone));
		assertFalse(cNone.contains(cPred));
		assertFalse(cPred.contains(cNone));

		ATNConfigSet set = new ATNConfigSet();
		assertTrue(set.add(cNone));
		assertFalse(set.hasSemanticContext());
		assertTrue(set.add(cPred));
		assertTrue(set.hasSemanticContext());
		assertEquals(2, set.size());
	}

	@Test
	public void dfaSerializerContextLabelHandlesZeroUpperBoundAndNullState() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		BasicState s0 = new BasicState();
		s0.stateNumber = 0;
		s0.ruleIndex = 0;
		atn.states.add(s0);
		atn.states.add(null);

		org.antlr.v4.runtime.atn.BasicBlockStartState startState = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		startState.atn = atn;
		DFA dfa = new DFA(startState, 0);
		ExposedDFASerializer ser = new ExposedDFASerializer(dfa, new String[] { "root" }, atn);

		assertEquals("ctx:0(root)", ser.contextLabel(0));
		assertEquals("ctx:1", ser.contextLabel(1));
		assertEquals("ctx:2", ser.contextLabel(2));
		assertEquals("ctx:-1", ser.contextLabel(-1));
	}

	@Test
	public void flexibleHashMapCapacityPowerOfTwoSingleStepExpandAndZeroEntryRealloc() {
		ExposedFlexibleHashMap<String, Integer> map = new ExposedFlexibleHashMap<>(null, 3, 99);
		assertEquals(4, map.currentInitialCapacity());
		assertEquals(4, map.bucketArrayLength());
		assertEquals(3, map.currentThreshold());

		map.put("k0", 0);
		map.put("k1", 1);
		map.put("k2", 2);
		map.put("k3", 3);
		assertEquals(4, map.bucketArrayLength());

		FlexibleHashMap.Entry<String, Integer> entry0 = findEntry(map.rawBuckets(), "k0");
		assertNotNull(entry0);

		// 5th put crosses n > threshold (4 > 3), expanding exactly 2x from 4 -> 8 (not 4x/8x)
		map.put("k4", 4);
		assertEquals(8, map.bucketArrayLength());
		assertEquals(5, map.size());
		assertSame(entry0, findEntry(map.rawBuckets(), "k0"));
		for (int i = 0; i < 5; i++) {
			assertEquals(Integer.valueOf(i), map.get("k" + i));
		}

		map.clear();
		assertEquals(0, map.size());
		assertEquals(4, map.bucketArrayLength());
		assertNull(map.get("k0"));

		// Boundary initial capacities <= 1 round cleanly to 1
		ExposedFlexibleHashMap<String, Integer> tiny = new ExposedFlexibleHashMap<>(null, 0, 8);
		assertEquals(1, tiny.bucketArrayLength());
		tiny.put("a", 1);
		tiny.put("b", 2);
		assertEquals(2, tiny.bucketArrayLength());
		assertEquals(Integer.valueOf(1), tiny.get("a"));
		assertEquals(Integer.valueOf(2), tiny.get("b"));
	}

	@Test
	public void flexibleHashMapExpandRollsBackOnComparatorException() {
		final boolean[] failHash = new boolean[] { false };
		AbstractEqualityComparator<String> flaky = new AbstractEqualityComparator<String>() {
			@Override
			public int hashCode(String obj) {
				if (failHash[0]) {
					throw new IllegalStateException("boom during expand");
				}
				return obj.hashCode();
			}

			@Override
			public boolean equals(String a, String b) {
				return a.equals(b);
			}
		};

		ExposedFlexibleHashMap<String, Integer> map = new ExposedFlexibleHashMap<>(flaky, 2, 8);
		map.put("a", 1);
		map.put("b", 2);
		assertEquals(2, map.bucketArrayLength());
		int prevThreshold = map.currentThreshold();

		failHash[0] = true;
		try {
			map.put("c", 3);
			fail("Expected IllegalStateException during expand()");
		}
		catch (IllegalStateException expected) {
			// expected
		}
		finally {
			failHash[0] = false;
		}

		// Map state must be cleanly rolled back to pre-expand table
		assertEquals(2, map.bucketArrayLength());
		assertEquals(prevThreshold, map.currentThreshold());
		assertEquals(2, map.size());
		assertEquals(Integer.valueOf(1), map.get("a"));
		assertEquals(Integer.valueOf(2), map.get("b"));
	}

	private static <K, V> FlexibleHashMap.Entry<K, V> findEntry(LinkedList<FlexibleHashMap.Entry<K, V>>[] buckets, K key) {
		for (LinkedList<FlexibleHashMap.Entry<K, V>> bucket : buckets) {
			if (bucket == null) {
				continue;
			}
			for (FlexibleHashMap.Entry<K, V> e : bucket) {
				if (e != null && key.equals(e.key)) {
					return e;
				}
			}
		}
		return null;
	}
}
