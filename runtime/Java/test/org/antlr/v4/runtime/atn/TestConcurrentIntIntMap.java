/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link ConcurrentIntIntMapView} backing {@link ATN#LL1Table}
 * over {@link ATN#ll1Table} plus lazy {@link ATN#ll1Overflow}, and P0.3
 * atomic volatile publication and SLL learning guards.
 */
public class TestConcurrentIntIntMap {

	private static ATN denseAtn(int maxTokenType, int decisions) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		atn.ensureLl1Dense(decisions);
		return atn;
	}

	@Test
	public void putGetRemoveReplaceAndOverflowSemantics() {
		ATN atn = denseAtn(8, 4);
		ConcurrentMap<Integer, Integer> map = atn.LL1Table;
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertNull(map.get(42));
		assertNull(map.get("non-int"));
		assertFalse(map.containsKey("non-int"));
		assertFalse(map.containsValue("non-int"));
		assertFalse(map.containsValue(3));

		int key = (0 << 16) + 1;
		assertNull(map.put(key, 3));
		assertEquals(3, atn.ll1Table.dense[1]);
		assertEquals(Integer.valueOf(3), map.get(key));
		assertTrue(map.containsKey(key));
		assertTrue(map.containsValue(3));
		assertEquals(1, map.size());
		assertFalse(map.isEmpty());

		// Overwrite & idempotent put
		assertEquals(Integer.valueOf(3), map.put(key, 3));
		assertEquals(Integer.valueOf(3), map.put(key, 9));
		assertEquals(9, atn.ll1Table.dense[1]);
		assertEquals(Integer.valueOf(9), map.get(key));

		// Zero and > Short.MAX_VALUE values move cleanly to overflow (no zombie entry!)
		assertEquals(Integer.valueOf(9), map.put(key, 0));
		assertEquals(0, atn.ll1Table.dense[1]);
		assertEquals(Integer.valueOf(0), map.get(key));
		assertTrue(map.containsKey(key));
		assertTrue(map.containsValue(0));
		assertEquals(1, map.size());
		assertEquals(Integer.valueOf(0), map.remove(key));
		assertNull(map.get(key));
		assertTrue(map.isEmpty());

		int key2 = (0 << 16) + 2;
		assertNull(map.put(key2, Short.MAX_VALUE + 1));
		assertEquals(0, atn.ll1Table.dense[2]);
		assertEquals(Integer.valueOf(Short.MAX_VALUE + 1), map.get(key2));
		assertTrue(map.containsValue(Short.MAX_VALUE + 1));
		// Moving back into dense clears overflow slot
		assertEquals(Integer.valueOf(Short.MAX_VALUE + 1), map.put(key2, 4));
		assertEquals(4, atn.ll1Table.dense[2]);
		assertEquals(1, map.size());
	}

	@Test
	public void putIfAbsentConditionalRemoveAndReplace() {
		ATN atn = denseAtn(4, 2);
		ConcurrentMap<Integer, Integer> map = atn.LL1Table;
		int key = (0 << 16) + 3;
		assertNull(map.putIfAbsent(key, 4));
		assertEquals(4, atn.ll1Table.dense[3]);
		assertEquals(Integer.valueOf(4), map.putIfAbsent(key, 9));
		assertTrue(map.replace(key, 4, 5));
		assertEquals(5, atn.ll1Table.dense[3]);
		assertFalse(map.replace(key, 4, 6));
		assertEquals(Integer.valueOf(5), map.replace(key, 7));
		assertEquals(7, atn.ll1Table.dense[3]);
		assertNull(map.replace(99 << 16, 1));
		assertFalse(map.remove(key, 99));
		assertFalse(map.remove("x", 7));
		assertFalse(map.remove(key, "x"));
		assertNull(map.remove("x"));
		assertTrue(map.remove(key, 7));
		assertEquals(0, atn.ll1Table.dense[3]);
		assertNull(map.remove(key));
	}

	@Test
	public void nullArgumentsRejected() {
		ConcurrentMap<Integer, Integer> map = denseAtn(4, 1).LL1Table;
		try { map.put(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.put(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.putIfAbsent(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.putIfAbsent(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.replace(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.replace(null, 1, 2); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, null, 2); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, 2, null); fail(); } catch (NullPointerException expected) { }
	}

	@Test
	public void viewEntrySetIterationSetValueAndClear() {
		ATN atn = denseAtn(4, 2);
		int k1 = (0 << 16) + 1;
		int kOverflow = (99 << 16) + 1;
		atn.LL1Table.put(k1, 4);
		atn.LL1Table.put(kOverflow, 12);
		assertEquals(2, atn.LL1Table.size());
		assertEquals(2, atn.LL1Table.entrySet().size());
		assertTrue(atn.LL1Table.entrySet().contains(new AbstractMap.SimpleEntry<Integer, Integer>(k1, 4)));
		assertTrue(atn.LL1Table.entrySet().contains(new AbstractMap.SimpleEntry<Integer, Integer>(kOverflow, 12)));

		Map<Integer, Integer> seen = new HashMap<Integer, Integer>();
		for (Map.Entry<Integer, Integer> entry : atn.LL1Table.entrySet()) {
			seen.put(entry.getKey(), entry.getValue());
			if (entry.getKey().intValue() == k1) {
				assertEquals(Integer.valueOf(4), entry.setValue(6));
				assertEquals(6, atn.ll1Table.dense[1]);
			}
		}
		assertEquals(new HashSet<Integer>(Arrays.asList(k1, kOverflow)), seen.keySet());
		assertTrue(atn.LL1Table.entrySet().remove(new AbstractMap.SimpleEntry<Integer, Integer>(kOverflow, 12)));
		assertEquals(1, atn.LL1Table.size());

		Iterator<Map.Entry<Integer, Integer>> it = atn.LL1Table.entrySet().iterator();
		assertTrue(it.hasNext());
		it.next();
		it.remove();
		assertEquals(0, atn.ll1Table.dense[1]);
		assertTrue(atn.LL1Table.isEmpty());

		atn.LL1Table.put(k1, 8);
		atn.LL1Table.entrySet().clear();
		assertEquals(0, atn.ll1Table.dense[1]);
		assertTrue(atn.LL1Table.isEmpty());
	}

	@Test
	public void ensureLl1DenseCoversStrideOverflowCapAndFill() {
		ATN negativeMax = new ATN(ATNType.PARSER, -1);
		negativeMax.ensureLl1Dense(3);
		assertEquals(1, negativeMax.ll1Table.stride);
		assertEquals(3, negativeMax.ll1Table.dense.length);

		// Signed int wraparound to positive (65536 * 65537 wraps to +65536 in 32-bit int!)
		ATN wrapPositive = new ATN(ATNType.PARSER, 65536);
		wrapPositive.ensureLl1Dense(65536);
		assertEquals(0, wrapPositive.ll1Table.dense.length);

		// Above MAX_LL1_DENSE_SLOTS cap
		ATN huge = new ATN(ATNType.PARSER, 10000);
		huge.ensureLl1Dense(1000);
		assertEquals(0, huge.ll1Table.dense.length);

		ATN overflow = new ATN(ATNType.PARSER, Integer.MAX_VALUE - 1);
		overflow.ensureLl1Dense(4);
		assertEquals(0, overflow.ll1Table.dense.length);

		ATN atn = new ATN(ATNType.PARSER, 2);
		atn.ensureLl1Dense(1);
		int stride = atn.ll1Table.stride;
		byte[] firstArr = atn.ll1Table.dense;
		firstArr[0] = 11;
		atn.ensureLl1Dense(1);
		assertEquals(stride, atn.ll1Table.stride);
		assertNotSame("ensureLl1Dense must publish a fresh array rather than Arrays.fill in place", firstArr, atn.ll1Table.dense);
		assertEquals("Prior reader snapshot must remain untouched", 11, firstArr[0]);
		assertEquals(0, atn.ll1Table.dense[0]);
		atn.ensureLl1Dense(4);
		assertEquals(4 * stride, atn.ll1Table.dense.length);

		// Out-of-stride token key must not alias adjacent decision row
		atn.LL1Table.put((0 << 16) + 5, 7);
		assertEquals(0, atn.ll1Table.dense[1 * stride + 2]);
		assertEquals(Integer.valueOf(7), atn.LL1Table.get((0 << 16) + 5));
	}

	@Test
	public void atnOverflowHelpersAndClearDfa() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.getLl1Overflow(0, 1));
		atn.putLl1Overflow(0, 1, 0); // ignored
		assertNull(atn.ll1Overflow);
		atn.putLl1Overflow(0, 1, 4);
		assertEquals(4, atn.getLl1Overflow(0, 1));
		assertEquals(Integer.valueOf(4), atn.LL1Table.get((0 << 16) + 1));
		atn.clearDFA();
		assertTrue(atn.LL1Table.isEmpty());
	}

	@Test
	public void viewConcurrentPutIfAbsent() throws Exception {
		final ATN atn = denseAtn(64, 4);
		final ConcurrentMap<Integer, Integer> table = atn.LL1Table;
		final int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < threads; t++) {
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						return table.putIfAbsent(42, 7);
					}
				}));
			}
			int nulls = 0;
			int sevens = 0;
			for (Future<Integer> f : futures) {
				Integer r = f.get();
				if (r == null) nulls++;
				else if (r.intValue() == 7) sevens++;
			}
			assertEquals(1, nulls);
			assertEquals(threads - 1, sevens);
			assertEquals(Integer.valueOf(7), table.get(42));
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void precedenceLl1LazyGrowthAndClear() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		atn.ensureLl1Dense(2);
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 0, 1));
		atn.cachePrecedenceAlt(0, 3, 1, 2);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		// Duplicate write hits unlocked fast-path and keeps original value
		atn.cachePrecedenceAlt(0, 3, 1, 5);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		// Grow past initial 24 rows while preserving earlier entries
		atn.cachePrecedenceAlt(0, 100, 2, 7);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		assertEquals(7, atn.cachedPrecedenceAlt(0, 100, 2));
		// Grow up to MAX_PRECEDENCE_LL1 = 200
		atn.cachePrecedenceAlt(0, 200, 3, 9);
		assertEquals(9, atn.cachedPrecedenceAlt(0, 200, 3));
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 201, 3));
		atn.clearDFA();
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 3, 1));
	}

	private static ATN buildValidTwoAltAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end; end.startState = dec;
		BasicState alt1 = new BasicState(); alt1.ruleIndex = 0;
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, alt1, alt2 }) {
			atn.addState(st);
		}
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		alt1.addTransition(new AtomTransition(end, 1));
		alt2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		for (ATNState st : atn.states) {
			if (st != null) st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(1);
		atn.buildAndPublishStaticSummary();
		return atn;
	}

	@Test
	public void copyOnWriteUpdatesNeverMutatePublishedArrayAndLearnNeverOverwrites() {
		ATN atn = buildValidTwoAltAtn();

		// Static seeding publishes a fresh array via copy-on-write
		byte[] beforeSeed = atn.ll1Table.dense;
		atn.ensureStaticLl1Seeded();
		byte[] afterSeed = atn.ll1Table.dense;
		assertNotSame(beforeSeed, afterSeed);
		assertEquals(0, beforeSeed[1]);
		assertEquals(1, afterSeed[1]);
		assertEquals(2, afterSeed[2]);
		assertEquals((byte) ATN.LL1_NO_VIABLE_ALT, afterSeed[3]);

		// learnLl1Alt must never overwrite non-zero slots (including 0xFF)
		atn.learnLl1Alt(0, 1, 9);
		assertEquals(1, atn.ll1Table.dense[1]);
		atn.learnLl1Alt(0, 3, 2);
		assertEquals((byte) ATN.LL1_NO_VIABLE_ALT, atn.ll1Table.dense[3]);

		// Invalid inputs are no-ops; overflow learn uses putIfAbsent
		atn.learnLl1Alt(-1, 1, 1);
		atn.learnLl1Alt(0, -1, 1);
		atn.learnLl1Alt(0, 1, 0);
		atn.learnLl1Alt(0, 1, 300);
		atn.learnLl1Alt(0, 1, 301);
		assertEquals(300, atn.getLl1Overflow(0, 1));

		// LL1Table put/replace/remove/clear publish fresh arrays without mutating held snapshots
		byte[] snapBeforePut = atn.ll1Table.dense;
		atn.LL1Table.put((0 << 16) + 1, 7);
		assertNotSame(snapBeforePut, atn.ll1Table.dense);
		assertEquals(1, snapBeforePut[1]);
		assertEquals(7, atn.ll1Table.dense[1]);

		byte[] snapBeforeReplace = atn.ll1Table.dense;
		assertTrue(atn.LL1Table.replace((0 << 16) + 1, 7, 8));
		assertNotSame(snapBeforeReplace, atn.ll1Table.dense);
		assertEquals(7, snapBeforeReplace[1]);
		assertEquals(8, atn.ll1Table.dense[1]);

		byte[] snapBeforeRemove = atn.ll1Table.dense;
		assertEquals(Integer.valueOf(8), atn.LL1Table.remove((0 << 16) + 1));
		assertNotSame(snapBeforeRemove, atn.ll1Table.dense);
		assertEquals(8, snapBeforeRemove[1]);
		assertEquals(0, atn.ll1Table.dense[1]);

		byte[] snapBeforeClear = atn.ll1Table.dense;
		atn.LL1Table.clear();
		assertNotSame(snapBeforeClear, atn.ll1Table.dense);
		assertEquals(2, snapBeforeClear[2]);
		assertEquals(0, atn.ll1Table.dense[2]);

		// Single-transition 0 -> alt in-place learn works cleanly
		atn.learnLl1Alt(0, 2, 2);
		assertEquals(2, atn.ll1Table.dense[2]);
		atn.learnLl1Alt(0, 2, 5);
		assertEquals(2, atn.ll1Table.dense[2]);

		// MAJOR-2: learnLl1Alt must NOT write into dense[idx] if ll1Overflow already holds that key
		atn.LL1Table.clear();
		int keyOverflow = (0 << 16) + 1;
		atn.LL1Table.put(keyOverflow, 300);
		assertEquals(0, atn.ll1Table.dense[1]);
		assertEquals(1, atn.LL1Table.size());
		atn.learnLl1Alt(0, 1, 2);
		assertEquals("learnLl1Alt must not shadow existing ll1Overflow entry", 0, atn.ll1Table.dense[1]);
		assertEquals(1, atn.LL1Table.size());
		assertEquals(1, atn.LL1Table.entrySet().size());
		assertEquals(Integer.valueOf(300), atn.LL1Table.get(keyOverflow));
		// Out-of-range decision/token learn routes cleanly to overflow without NPE
		atn.learnLl1Alt(99, 1, 2);
		assertEquals(2, atn.getLl1Overflow(99, 1));
	}

	@Test
	public void concurrentAdaptivePredictWithClearDfaAndLl1TableMutationsNeverObservesBogusAlt() throws Exception {
		final ATN atn = buildValidTwoAltAtn();

		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		final CountDownLatch started = new CountDownLatch(1);

		Thread writer = new Thread(new Runnable() {
			@Override
			public void run() {
				started.countDown();
				int i = 0;
				while (!stop.get()) {
					switch (i & 3) {
					case 0:
						atn.clearDFA();
						break;
					case 1:
						atn.LL1Table.put((0 << 16) + 1, 1);
						atn.LL1Table.replace((0 << 16) + 1, 1, 1);
						break;
					case 2:
						atn.LL1Table.remove((0 << 16) + 1);
						break;
					default:
						atn.LL1Table.clear();
						break;
					}
					i++;
				}
			}
		});
		writer.start();
		started.await();
		try {
			Parser pA = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
			Parser pB = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(2, "b")));
			Parser pC = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(3, "c")));
			ParserATNSimulator simA = pA.getInterpreter();
			ParserATNSimulator simB = pB.getInterpreter();
			ParserATNSimulator simC = pC.getInterpreter();

			for (int iter = 0; iter < 5000; iter++) {
				int fastA = simA.tryFastLl1(pA.getInputStream(), 0);
				if (fastA != 0 && fastA != 1) {
					fail("Unexpected tryFastLl1 result for A: " + fastA);
				}
				assertEquals(1, simA.adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));
				assertEquals(2, simB.adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));
				try {
					int bad = simC.adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext());
					fail("Expected NoViableAltException for C, got alt " + bad);
				}
				catch (NoViableAltException expected) {
					// expected
				}
			}
		}
		catch (Throwable t) {
			failure.set(t);
		}
		finally {
			stop.set(true);
			writer.join(5000);
		}
		if (failure.get() != null) {
			throw new AssertionError("Concurrent LL(1) stress failed", failure.get());
		}
	}

	@Test
	public void fullContextAndDippedOuterContextAcceptsNeverPolluteLl1Table() {
		// Grammar:
		//   s0 : r A ;   (rule 0)
		//   s1 : r B ;   (rule 1)
		//   r  : C | ;   (rule 2, decision 0)
		// On token A at r's decision, SLL resolves alt 2 only by dipping into
		// outer context (s0's follow A -> D.configs.getDipsIntoOuterContext() == true).
		// P0.3 forbids learning that answer into the global SLL LL(1) table.
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState s0Start = new RuleStartState(); s0Start.ruleIndex = 0;
		RuleStopState s0Stop = new RuleStopState(); s0Stop.ruleIndex = 0; s0Start.stopState = s0Stop;
		BasicState s0Follow = new BasicState(); s0Follow.ruleIndex = 0;

		RuleStartState s1Start = new RuleStartState(); s1Start.ruleIndex = 1;
		RuleStopState s1Stop = new RuleStopState(); s1Stop.ruleIndex = 1; s1Start.stopState = s1Stop;
		BasicState s1Follow = new BasicState(); s1Follow.ruleIndex = 1;

		RuleStartState rStart = new RuleStartState(); rStart.ruleIndex = 2;
		RuleStopState rStop = new RuleStopState(); rStop.ruleIndex = 2; rStart.stopState = rStop;
		BasicBlockStartState rDec = new BasicBlockStartState(); rDec.ruleIndex = 2;
		BlockEndState rEnd = new BlockEndState(); rEnd.ruleIndex = 2; rDec.endState = rEnd;
		BasicState rAlt1 = new BasicState(); rAlt1.ruleIndex = 2;
		BasicState rAlt2 = new BasicState(); rAlt2.ruleIndex = 2;

		for (ATNState st : new ATNState[] {
			s0Start, s0Stop, s0Follow, s1Start, s1Stop, s1Follow,
			rStart, rStop, rDec, rEnd, rAlt1, rAlt2
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { s0Start, s1Start, rStart };
		atn.ruleToStopState = new RuleStopState[] { s0Stop, s1Stop, rStop };
		atn.defineDecisionState(rDec);

		s0Start.addTransition(new RuleTransition(rStart, 2, 0, s0Follow));
		s0Follow.addTransition(new AtomTransition(s0Stop, 1)); // A
		s1Start.addTransition(new RuleTransition(rStart, 2, 0, s1Follow));
		s1Follow.addTransition(new AtomTransition(s1Stop, 2)); // B
		rStart.addTransition(new EpsilonTransition(rDec));
		rDec.addTransition(new EpsilonTransition(rAlt1));
		rDec.addTransition(new EpsilonTransition(rAlt2));
		rAlt1.addTransition(new AtomTransition(rEnd, 3)); // C
		rAlt2.addTransition(new EpsilonTransition(rEnd));
		rEnd.addTransition(new EpsilonTransition(rStop));
		rStop.addTransition(new EpsilonTransition(s0Follow));
		rStop.addTransition(new EpsilonTransition(s1Follow));

		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(1);

		// 1. SLL accept dipping into outer context on A must NOT populate ll1Table
		Parser pA = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		ParserATNSimulator simA = pA.getInterpreter();
		simA.optimize_ll1 = true;
		// Prevent static seeding from filling the cell so we isolate execATN learning
		atn.staticLl1Seeded = true;
		assertEquals(2, simA.adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));
		assertEquals("Dipped outer-context SLL accept must not populate ll1Table", 0, atn.ll1Table.dense[1]);

		// 2. Full-context accept (useContext=true) on C must NOT populate ll1Table either
		Parser pC = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(3, "c")));
		ParserATNSimulator simC = pC.getInterpreter();
		simC.optimize_ll1 = true;
		simC.enable_global_context_dfa = true;
		ParserRuleContext ctxS0 = new ParserRuleContext(ParserRuleContext.emptyContext(), s0Start.stateNumber);
		assertEquals(1, simC.adaptivePredict(pC.getInputStream(), 0, ctxS0, true));
		assertEquals("Full-context accept must not populate SLL ll1Table", 0, atn.ll1Table.dense[3]);

		// 3. Ordinary non-dipped SLL accept on C DOES populate ll1Table
		assertEquals(1, simC.adaptivePredict(pC.getInputStream(), 0, ctxS0, false));
		assertEquals(1, atn.ll1Table.dense[3]);
	}

	private static Parser newStubParser(final ATN atn, List<Token> tokens) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		stream.LA(1);
		Parser parser = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "s0", "s1", "r" }; }
			@Override public String getGrammarFileName() { return "Ll1Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		parser.removeErrorListeners();
		parser.setInterpreter(new ParserATNSimulator(parser, atn));
		return parser;
	}

	@Test
	public void concurrentMapViewHandlesNullAndEmptyTableAndNoViableAltSentinel() {
		// 1. Fresh ATN with ll1Table == null
		ATN nullTableAtn = new ATN(ATNType.PARSER, 4);
		ConcurrentMap<Integer, Integer> nullView = nullTableAtn.LL1Table;
		assertEquals(0, nullView.size());
		assertTrue(nullView.isEmpty());
		assertFalse(nullView.containsValue(1));
		assertFalse(nullView.entrySet().iterator().hasNext());
		nullView.clear();
		assertEquals(0, nullView.size());

		// 2. Empty dense table (length == 0) and zero-stride table
		ATN emptyDenseAtn = new ATN(ATNType.PARSER, 4);
		emptyDenseAtn.ensureLl1Dense(0);
		emptyDenseAtn.LL1Table.clear();
		emptyDenseAtn.ll1Table = new ATN.Ll1Table(ATN.EMPTY_LL1_DENSE, 0, 0);
		assertFalse(emptyDenseAtn.LL1Table.entrySet().iterator().hasNext());
		assertEquals(0, emptyDenseAtn.LL1Table.size());

		// 3. Dense table containing ATN.LL1_NO_VIABLE_ALT (0xFF) sentinel
		ATN sentinelAtn = denseAtn(4, 2);
		int k0 = (0 << 16) + 1;
		int k1 = (0 << 16) + 2;
		sentinelAtn.ll1Table.dense[1] = (byte) ATN.LL1_NO_VIABLE_ALT;
		ConcurrentMap<Integer, Integer> view = sentinelAtn.LL1Table;
		assertNull(view.get(k0));
		assertEquals(0, view.size());
		assertTrue(view.isEmpty());
		assertFalse(view.entrySet().iterator().hasNext());
		// readLocked via putIfAbsent / replace / remove sees LL1_NO_VIABLE_ALT as absent
		assertNull(view.replace(k0, 2));
		assertNull(view.remove(k0));
		assertNull(view.putIfAbsent(k0, 3));
		assertEquals(Integer.valueOf(3), view.get(k0));
		// Mix valid alt + sentinel in same dense array
		sentinelAtn.ll1Table.dense[2] = (byte) ATN.LL1_NO_VIABLE_ALT;
		assertEquals(1, view.size());
		assertFalse(view.isEmpty());
		assertEquals(1, view.entrySet().size());
		Iterator<Map.Entry<Integer, Integer>> it = view.entrySet().iterator();
		assertTrue(it.hasNext());
		assertEquals(Integer.valueOf(k0), it.next().getKey());
		assertFalse(it.hasNext());
		assertNull(view.get(k1));
	}

	@Test
	public void atnLearnLl1EnsureSeededCachePrecAndExpectedTokensEdgeCases() {
		// 1. learnLl1Alt & cachePrecedenceAlt when ll1Table == null
		ATN fresh = new ATN(ATNType.PARSER, 4);
		fresh.cachePrecedenceAlt(0, 0, 1, 1);
		assertEquals(ATN.INVALID_ALT_NUMBER, fresh.cachedPrecedenceAlt(0, 0, 1));
		fresh.learnLl1Alt(0, 1, 2);
		assertEquals(2, fresh.getLl1Overflow(0, 1));
		assertFalse(fresh.LL1Table.isEmpty());
		assertFalse(fresh.LL1Table.containsValue(999));

		// 2. learnLl1Alt overflow (idx < 0), out-of-bounds (idx >= dense.length), and token >= stride
		ATN dense2 = denseAtn(4, 2);
		dense2.learnLl1Alt(0, 100, 1); // token >= stride
		assertEquals(1, dense2.getLl1Overflow(0, 100));
		ATN malformed = new ATN(ATNType.PARSER, 4);
		malformed.ll1Table = new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 2);
		malformed.learnLl1Alt(1, 2, 1); // 1 * Integer.MAX_VALUE + 2 overflows negative
		assertEquals(1, malformed.getLl1Overflow(1, 2));
		malformed.ll1Table = new ATN.Ll1Table(new byte[1], 10, 1);
		malformed.learnLl1Alt(0, 5, 2); // idx = 5 >= dense.length (1)
		assertEquals(2, malformed.getLl1Overflow(0, 5));

		// 3. ensureStaticLl1Seeded when already seeded, lexer ATN, empty states, null cur, mismatched dims
		ATN lexer = ATNTestHelpers.buildLexerMatchA();
		lexer.buildAndPublishStaticSummary();
		lexer.ensureStaticLl1Seeded();
		assertTrue(lexer.staticLl1Seeded);
		lexer.ensureStaticLl1Seeded();

		ATN emptyParser = new ATN(ATNType.PARSER, 2);
		emptyParser.buildAndPublishStaticSummary();
		emptyParser.ensureStaticLl1Seeded();
		assertTrue(emptyParser.staticLl1Seeded);

		ATN noRules = new ATN(ATNType.PARSER, 2);
		noRules.addState(new BasicState());
		noRules.ensureStaticLl1Seeded();
		assertTrue(noRules.staticLl1Seeded);
		noRules.clearDFA();

		ATN parserAtn = ATNTestHelpers.buildParserAorB();
		parserAtn.ll1Table = null;
		parserAtn.staticLl1Seeded = false;
		parserAtn.ensureStaticLl1Seeded();
		assertTrue(parserAtn.staticLl1Seeded);

		parserAtn.ll1Table = new ATN.Ll1Table(new byte[1], 1, 1);
		parserAtn.staticLl1Seeded = false;
		parserAtn.ensureStaticLl1Seeded();
		assertTrue(parserAtn.staticLl1Seeded);

		// 4. freezeStatesSnapshot when contextCache is already non-empty
		parserAtn.getCachedContext(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1));
		assertTrue(parserAtn.getContextCacheSize() > 0);
		parserAtn.freezeStatesSnapshot();

		// 5. getExpectedTokens edge cases: null state slot, invokingState >= states.size(), null/0-transition invokingState
		ATN expAtn = ATNTestHelpers.buildParserAB();
		expAtn.states.set(1, null);
		try {
			expAtn.getExpectedTokens(1, ParserRuleContext.emptyContext());
			fail("Expected IllegalArgumentException for null ATNState slot");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		ATN expAtn2 = ATNTestHelpers.buildParserAB();
		ParserRuleContext oobCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), 999);
		assertTrue(expAtn2.getExpectedTokens(2, oobCtx).contains(Token.EOF));

		ATN expAtn3 = ATNTestHelpers.buildParserAB();
		BasicState deadInvoke = new BasicState();
		expAtn3.addState(deadInvoke);
		ParserRuleContext deadCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), deadInvoke.stateNumber);
		assertTrue(expAtn3.getExpectedTokens(2, deadCtx).contains(Token.EOF));

		ATN expAtn4 = ATNTestHelpers.buildParserAB();
		expAtn4.states.add(null);
		ParserRuleContext nullInvokeCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), expAtn4.states.size() - 1);
		assertTrue(expAtn4.getExpectedTokens(2, nullInvokeCtx).contains(Token.EOF));
	}
}
