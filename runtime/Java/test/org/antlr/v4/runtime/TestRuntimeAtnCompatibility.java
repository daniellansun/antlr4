/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.CodePointTransitions;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFASerializer;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.AbstractEqualityComparator;
import org.antlr.v4.runtime.misc.FlexibleHashMap;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated runtime compatibility and ATN/DFA regression tests covering
 * Wave A/B fixes ({@link SemanticContext} concurrent {@code <clinit>},
 * {@link FlexibleHashMap} expand/rollback, {@link DFASerializer},
 * {@link CodePointTransitions}, {@link RecognitionException},
 * {@link ParseInfo}), {@link SemanticContext} canonical ordering &amp;
 * Fibonacci hashing, {@link PredictionContextCache} stride-4 join map,
 * {@link ATNStaticSummary#probeStateSync}, {@link DefaultErrorStrategy}
 * fast-sync hooks, {@link ParserATNSimulator#tryFastSll},
 * {@code execDFASllWarmMulti} EOF-cycle fallback, and {@code ShadowFullDFA}
 * flat return-state tables &amp; concurrency.
 */
public class TestRuntimeAtnCompatibility {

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

		String contextLabel(int stateIndex) { return getContextLabel(stateIndex); }
		String stateString(DFAState s) { return getStateString(s); }
	}

	private static final class ExposedFlexibleHashMap<K, V> extends FlexibleHashMap<K, V> {
		ExposedFlexibleHashMap(AbstractEqualityComparator<? super K> comp, int initialCapacity, int initialBucketCapacity) {
			super(comp, initialCapacity, initialBucketCapacity);
		}

		int bucketArrayLength() { return buckets.length; }
		int currentInitialCapacity() { return initialCapacity; }
		int currentThreshold() { return threshold; }
		LinkedList<Entry<K, V>>[] rawBuckets() { return buckets; }
	}

	private static final class ExposedRecognitionException extends RecognitionException {
		ExposedRecognitionException() { super("test", null, null, null); }
		void assignToken(Token tok) { setOffendingToken(tok); }
	}

	private static final class ExposedParserInterpreter extends ParserInterpreter {
		ExposedParserInterpreter(ATN atn, TokenStream input) {
			super("Test.g4", VocabularyImpl.EMPTY_VOCABULARY, Collections.singletonList("r"), atn, input);
		}

		int callVisitDecisionState(DecisionState ds) { return visitDecisionState(ds); }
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

	@Test
	public void testSemanticContextConcurrentClinitNeverDeadlocks() throws Exception {
		URL codeSource = SemanticContext.class.getProtectionDomain().getCodeSource().getLocation();
		assertNotNull(codeSource);
		URL[] urls = new URL[] { codeSource };
		ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();

		for (int iter = 0; iter < 50; iter++) {
			try (ChildFirstRuntimeClassLoader cl = new ChildFirstRuntimeClassLoader(urls, SemanticContext.class.getClassLoader())) {
				final CyclicBarrier barrier = new CyclicBarrier(2);
				final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

				Thread t1 = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							Class<?> semClass = Class.forName("org.antlr.v4.runtime.atn.SemanticContext", false, cl);
							barrier.await(15, TimeUnit.SECONDS);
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
							barrier.await(15, TimeUnit.SECONDS);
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
				t1.join(15_000L);
				t2.join(15_000L);
				if (t1.isAlive() || t2.isAlive()) {
					long[] deadlocked = threadBean.findDeadlockedThreads();
					t1.interrupt();
					t2.interrupt();
					t1.join(5_000L);
					t2.join(5_000L);
					fail("SemanticContext <clinit> deadlock on iter " + iter
						+ " (deadlocked=" + (deadlocked != null ? deadlocked.length : 0) + ")");
				}
				if (failure.get() != null) {
					fail("Concurrent <clinit> failed on iter " + iter + ": " + failure.get());
				}
			}
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testWaveABParityFlexibleHashMapDfaTransitionsAndExceptions() {
		// 1. ATNConfig / ATNConfigSet mixed NONE and Predicate
		BasicState st = new BasicState();
		st.stateNumber = 12;
		SemanticContext.Predicate pred = new SemanticContext.Predicate(1, 0, false);
		ATNConfig cNone = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE);
		ATNConfig cNone2 = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE);
		ATNConfig cPred = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, pred);
		assertTrue(cNone.equals(cNone2) && cNone.contains(cNone2));
		assertFalse(cNone.equals(cPred) || cPred.equals(cNone) || cNone.contains(cPred) || cPred.contains(cNone));
		ATNConfigSet set = new ATNConfigSet();
		assertTrue(set.add(cNone));
		assertFalse(set.hasSemanticContext());
		assertTrue(set.add(cPred));
		assertTrue(set.hasSemanticContext());
		assertEquals(2, set.size());

		// 2. DFASerializer contextLabel/stateString, DFAState.getAltSet, DFA.getStates
		ATN dfaAtn = new ATN(ATNType.PARSER, 4);
		BasicState s0 = new BasicState();
		s0.stateNumber = 0;
		s0.ruleIndex = 0;
		dfaAtn.states.add(s0);
		dfaAtn.states.add(null);
		BasicBlockStartState start = new BasicBlockStartState();
		start.atn = dfaAtn;
		DFA dfa = new DFA(start, 0);
		assertNull(new DFAState(dfa, new ATNConfigSet()).getAltSet());
		BasicState s1 = new BasicState();
		s1.stateNumber = 1;
		BasicState s2 = new BasicState();
		s2.stateNumber = 2;
		ATNConfigSet cs1 = new ATNConfigSet();
		cs1.add(ATNConfig.create(s1, 3, PredictionContext.EMPTY_LOCAL));
		cs1.add(ATNConfig.create(s2, 1, PredictionContext.EMPTY_LOCAL));
		cs1.add(ATNConfig.create(s2, 3, PredictionContext.EMPTY_LOCAL));
		DFAState stateA = new DFAState(dfa, cs1);
		stateA.stateNumber = 10;
		assertEquals(new HashSet<Integer>(Arrays.asList(1, 3)), stateA.getAltSet());
		ATNConfigSet cs2 = new ATNConfigSet();
		cs2.add(ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL));
		DFAState stateB = new DFAState(dfa, cs2);
		stateB.stateNumber = 2;
		dfa.states.put(stateA, stateA);
		dfa.states.put(stateB, stateB);
		List<DFAState> ordered = dfa.getStates();
		assertEquals(2, ordered.get(0).stateNumber);
		assertEquals(10, ordered.get(1).stateNumber);
		ExposedDFASerializer ser = new ExposedDFASerializer(dfa, new String[] { "root" }, dfaAtn);
		assertEquals("ctx:0(root)", ser.contextLabel(0));
		assertEquals("ctx:1", ser.contextLabel(1));
		assertEquals("ctx:2", ser.contextLabel(2));
		assertEquals("ctx:-1", ser.contextLabel(-1));
		assertEquals("s2", ser.stateString(stateB));

		// 3. FlexibleHashMap 2x single-step expand, zero entry realloc, tiny cap, comparator rollback
		ExposedFlexibleHashMap<String, Integer> map = new ExposedFlexibleHashMap<String, Integer>(null, 3, 99);
		assertEquals(4, map.currentInitialCapacity());
		assertEquals(4, map.bucketArrayLength());
		assertEquals(3, map.currentThreshold());
		for (int i = 0; i < 4; i++) {
			map.put("k" + i, i);
		}
		FlexibleHashMap.Entry<String, Integer> entry0 = findEntry(map.rawBuckets(), "k0");
		assertNotNull(entry0);
		map.put("k4", 4);
		assertEquals(8, map.bucketArrayLength());
		assertSame(entry0, findEntry(map.rawBuckets(), "k0"));
		for (int i = 0; i < 5; i++) {
			assertEquals(Integer.valueOf(i), map.get("k" + i));
		}
		map.clear();
		assertEquals(4, map.bucketArrayLength());
		assertNull(map.get("k0"));

		ExposedFlexibleHashMap<String, Integer> tiny = new ExposedFlexibleHashMap<String, Integer>(null, 0, 8);
		assertEquals(1, tiny.bucketArrayLength());
		tiny.put("a", 1);
		tiny.put("b", 2);
		assertEquals(2, tiny.bucketArrayLength());

		final boolean[] failHash = { false };
		AbstractEqualityComparator<String> flaky = new AbstractEqualityComparator<String>() {
			@Override public int hashCode(String o) {
				if (failHash[0]) throw new IllegalStateException("boom");
				return o.hashCode();
			}
			@Override public boolean equals(String a, String b) { return a.equals(b); }
		};
		ExposedFlexibleHashMap<String, Integer> rb = new ExposedFlexibleHashMap<String, Integer>(flaky, 2, 8);
		rb.put("a", 1);
		rb.put("b", 2);
		int prevThreshold = rb.currentThreshold();
		failHash[0] = true;
		try {
			assertThrows(IllegalStateException.class, () -> rb.put("c", 3));
		}
		finally {
			failHash[0] = false;
		}
		assertEquals(2, rb.bucketArrayLength());
		assertEquals(prevThreshold, rb.currentThreshold());
		assertEquals(2, rb.size());
		assertEquals(Integer.valueOf(1), rb.get("a"));

		// 4. CodePointTransitions, LexerAction equals, ATNSimulator deprecated helpers
		BasicState target = new BasicState();
		assertTrue(CodePointTransitions.createWithCodePoint(target, 'A') instanceof AtomTransition);
		assertTrue(CodePointTransitions.createWithCodePoint(target, 0x10000) instanceof SetTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(target, 'a', 'a') instanceof AtomTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(target, 'a', 'z') instanceof RangeTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(target, 0x1F600, 0x1F600) instanceof SetTransition);
		assertTrue(CodePointTransitions.createWithCodePointRange(target, 0x10000, 0x10010) instanceof SetTransition);

		LexerChannelAction chA = new LexerChannelAction(2);
		assertTrue(chA.equals(chA) && chA.equals(new LexerChannelAction(2)));
		assertFalse(chA.equals("x") || chA.equals(new LexerChannelAction(3)));
		LexerTypeAction tyA = new LexerTypeAction(5);
		assertTrue(tyA.equals(tyA) && !tyA.equals("x") && !tyA.equals(new LexerTypeAction(6)));

		ATNSimulator.checkCondition(true);
		ATNSimulator.checkCondition(true, "ok");
		assertThrows(IllegalStateException.class, () -> ATNSimulator.checkCondition(false));
		try {
			ATNSimulator.checkCondition(false, "bad");
			fail();
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("bad"));
		}
		assertEquals(65, ATNSimulator.toInt('A'));
		assertTrue(ATNSimulator.toInt32(new char[] { 0x41, 0x42 }, 0) != 0);

		// 5. RecognitionException.setOffendingToken, FailedPredicateException non-PredicateTransition,
		//    ParserInterpreter.visitDecisionState single transition, ParseInfo totals
		ExposedRecognitionException ex = new ExposedRecognitionException();
		Token off = new CommonToken(1, "offending");
		ex.assignToken(off);
		assertSame(off, ex.getOffendingToken());

		ATN precAtn = new ATN(ATNType.PARSER, 2);
		BasicState ps = addState(precAtn, new BasicState(), 0);
		BasicState pt = addState(precAtn, new BasicState(), 0);
		ps.addTransition(new PrecedencePredicateTransition(pt, 0));
		precAtn.ruleToStartState = new RuleStartState[0];
		precAtn.ruleToStopState = new RuleStopState[0];
		precAtn.clearDFA();
		ParserInterpreter precPi = new ParserInterpreter("P", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("r"), precAtn, ParserTestSupport.streamOfTypes(1));
		precPi.setState(ps.stateNumber);
		FailedPredicateException fpe = new FailedPredicateException(precPi, "pred", "msg");
		assertEquals(0, fpe.getRuleIndex());
		assertEquals(0, fpe.getPredIndex());

		ATN singleDecAtn = new ATN(ATNType.PARSER, 1);
		BasicBlockStartState ds = addState(singleDecAtn, new BasicBlockStartState(), 0);
		ds.decision = 0;
		ds.addTransition(new EpsilonTransition(addState(singleDecAtn, new BasicState(), 0)));
		ExposedParserInterpreter singlePi = new ExposedParserInterpreter(singleDecAtn,
			new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())));
		assertEquals(1, singlePi.callVisitDecisionState(ds));

		ATN choiceAtn = ParserTestSupport.buildChoiceAtn(2, 1, 2);
		ParserInterpreter profPi = new ParserInterpreter("P", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("s"), choiceAtn, ParserTestSupport.streamOfTypes(1));
		profPi.setProfile(true);
		profPi.parse(0);
		ParseInfo info = profPi.getParseInfo();
		assertNotNull(info);
		assertTrue(info.getTotalTimeInPrediction() >= 0);
		assertTrue(info.getTotalATNLookaheadOps() >= 0);
	}

	@Test
	public void testSemanticContextOrderingHashingPredictionContextJoinAndMurmurHash() throws Exception {
		// 1. 17-operand conjunction sort & short-circuit eval
		SemanticContext conj = null;
		for (int i = 16; i >= 0; i--) {
			conj = SemanticContext.and(conj, new SemanticContext.Predicate(2, i, false));
		}
		SemanticContext.AND and = (SemanticContext.AND) conj;
		assertEquals(17, and.opnds.length);
		boolean[] present = new boolean[17];
		int failingAt = -1;
		for (int i = 0; i < and.opnds.length; i++) {
			SemanticContext.Predicate p = (SemanticContext.Predicate) and.opnds[i];
			assertFalse(present[p.predIndex]);
			present[p.predIndex] = true;
			if (p.predIndex == 3) {
				failingAt = i;
			}
		}
		for (boolean flag : present) {
			assertTrue(flag);
		}
		final boolean[] seen = new boolean[17];
		MiniParser probe = new MiniParser(null, null, true) {
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				assertEquals(2, ruleIndex);
				seen[predIndex] = true;
				return predIndex != 3;
			}
		};
		assertFalse(and.eval(probe, null));
		for (int i = 0; i <= failingAt; i++) {
			assertTrue(seen[((SemanticContext.Predicate) and.opnds[i]).predIndex]);
		}
		for (int i = failingAt + 1; i < and.opnds.length; i++) {
			assertFalse(seen[((SemanticContext.Predicate) and.opnds[i]).predIndex]);
		}
		assertEquals(and, SemanticContext.and(and, new SemanticContext.Predicate(2, 0, false)));

		// 2. Equal-hash predicate tie-breaking (rule/pred/ctxDependent) + mixed-kind rank
		SemanticContext.Predicate left = null;
		SemanticContext.Predicate right = null;
		Map<Integer, SemanticContext.Predicate> byHash = new HashMap<Integer, SemanticContext.Predicate>();
		search:
		for (int rule = 0; rule < 300; rule++) {
			for (int pred = 0; pred < 300; pred++) {
				for (int ctx = 0; ctx < 2; ctx++) {
					SemanticContext.Predicate cand = new SemanticContext.Predicate(rule, pred, ctx == 1);
					SemanticContext.Predicate prev = byHash.put(cand.hashCode(), cand);
					if (prev != null && !prev.equals(cand)) {
						left = prev;
						right = cand;
						break search;
					}
				}
			}
		}
		assertNotNull(left);
		SemanticContext.AND ordered = (SemanticContext.AND) SemanticContext.and(left, right);
		SemanticContext.Predicate f = (SemanticContext.Predicate) ordered.opnds[0];
		SemanticContext.Predicate s = (SemanticContext.Predicate) ordered.opnds[1];
		assertTrue(f.ruleIndex < s.ruleIndex
			|| (f.ruleIndex == s.ruleIndex && (f.predIndex < s.predIndex || (f.predIndex == s.predIndex && !f.isCtxDependent && s.isCtxDependent))));
		assertNotEquals(SemanticContext.or(left, right), ordered);

		// 3. Fibonacci op hash consistency, equal-hash PrecedencePredicate collision, precedence folding
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(2, 1, false);
		SemanticContext.Predicate p3 = new SemanticContext.Predicate(3, 2, true);
		SemanticContext.PrecedencePredicate pp1 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate pp2 = new SemanticContext.PrecedencePredicate(5);
		assertTrue(pp1.compareTo(pp2) < 0);
		assertEquals(pp1, new SemanticContext.PrecedencePredicate(2));
		assertNotEquals(pp1, pp2);
		assertNotNull(pp1.toString());

		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext and21 = SemanticContext.and(p2, p1);
		assertEquals(and12, and21);
		assertEquals(and12.hashCode(), new SemanticContext.AND(p1, p2).hashCode());
		SemanticContext or12 = SemanticContext.or(p1, p2);
		assertEquals(or12, SemanticContext.or(p2, p1));
		assertEquals(or12.hashCode(), new SemanticContext.OR(p1, p2).hashCode());
		assertEquals(SemanticContext.and(and12, p3).hashCode(), SemanticContext.and(p3, and21).hashCode());
		assertEquals(SemanticContext.or(or12, pp1).hashCode(), SemanticContext.or(pp1, or12).hashCode());

		SemanticContext.PrecedencePredicate colliding = new SemanticContext.PrecedencePredicate(p1.hashCode() - 31);
		assertEquals(p1.hashCode(), colliding.hashCode());
		SemanticContext.AND eqAnd = (SemanticContext.AND) SemanticContext.and(p1, colliding);
		assertEquals(eqAnd, SemanticContext.and(colliding, p1));
		assertTrue(eqAnd.opnds[0] instanceof SemanticContext.Predicate);
		assertTrue(eqAnd.opnds[1] instanceof SemanticContext.PrecedencePredicate);
		assertEquals(SemanticContext.or(p1, colliding), SemanticContext.or(colliding, p1));
		assertTrue(SemanticContext.or(eqAnd, p3).toString().contains("||"));
		assertSame(pp1, SemanticContext.and(pp1, pp2));
		assertSame(pp2, SemanticContext.or(pp1, pp2));

		// 4. MurmurHash.update bit identity
		int[] vals = { 0, 1, -1, 42, 0x55AA55AA, Integer.MIN_VALUE, Integer.MAX_VALUE, 0xDEADBEEF };
		for (int h : vals) {
			for (int v : vals) {
				int k = v * 0xCC9E2D51;
				k = ((k << 15) | (k >>> 17)) * 0x1B873593;
				int expected = h ^ k;
				expected = ((expected << 13) | (expected >>> 19)) * 5 + 0xE6546B64;
				assertEquals(expected, MurmurHash.update(h, v));
			}
		}

		// 5. PredictionContextCache stride-4 JoinContextMap (6->7 large array, swapped hits, >64 rehash, clear)
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext root = PredictionContext.EMPTY_FULL.getChild(10);
		PredictionContext arr = cache.join(root.getChild(100), root.getChild(200));
		for (int r = 300; r <= 600; r += 100) {
			arr = cache.join(arr, root.getChild(r));
		}
		assertEquals(6, arr.size());
		PredictionContext sMid = root.getChild(350);
		PredictionContext uncached7 = PredictionContextCache.UNCACHED.join(arr, sMid);
		PredictionContext cached7 = cache.join(arr, sMid);
		assertEquals(uncached7, cached7);
		assertSame(cached7, cache.join(arr, sMid));
		assertSame(cached7, cache.join(sMid, arr));
		List<PredictionContext> singles = new ArrayList<PredictionContext>();
		for (int i = 0; i < 40; i++) {
			singles.add(root.getChild(1000 + i));
		}
		for (int i = 0; i < 36; i++) {
			PredictionContext joined = cache.join(singles.get(i), singles.get(i + 1));
			assertSame(joined, cache.join(singles.get(i + 1), singles.get(i)));
		}
		assertSame(cached7, cache.join(arr, sMid));
		assertSame(cached7, cache.join(sMid, arr));
		invoke(cache, PredictionContextCache.class, "clear", new Class<?>[0]);
		assertEquals(uncached7, cache.join(arr, sMid));
	}

}
