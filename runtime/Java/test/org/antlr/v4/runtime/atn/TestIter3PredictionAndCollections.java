/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted correctness, concurrency, and parity tests for Iteration 3 ATN/DFA
 * prediction, {@link ConcurrentContextInterner}, {@link ShadowFullDFA},
 * {@link DFA#isSllDecision()}, {@link PredictionContext#calculateHashCodePair},
 * {@link SemanticContext}, {@link PredictionMode}, {@link IntervalSet}, and
 * {@link ATNSerializer}.
 */
public class TestIter3PredictionAndCollections {

	@Test
	public void concurrentContextInternerPreHintMigrationShrinkAndConcurrency() throws Exception {
		ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 2500);
		assertEquals(0, interner.size());

		// Intern depth-1 local, depth-1 full, and depth-2 BEFORE hintMaxState
		SingletonPredictionContext preLocal = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
		SingletonPredictionContext preFull = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11);
		SingletonPredictionContext preDeep = new SingletonPredictionContext(preLocal, 19);
		assertSame(preLocal, interner.intern(preLocal));
		assertSame(preFull, interner.internAfterMiss(preFull));
		assertSame(preDeep, interner.intern(preDeep));
		assertEquals(3, interner.size());

		// hintMaxState migrates pre-hint depth-1 entries into authoritative emptyChildren without double-counting
		interner.hintMaxState(16);
		assertEquals(3, interner.size());
		assertSame(preLocal, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5)));
		assertSame(preLocal, interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5)));
		assertSame(preFull, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11)));
		assertSame(preFull, interner.internAfterMiss(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11)));
		assertSame(preDeep, interner.get(new SingletonPredictionContext(preLocal, 19)));

		// Fresh in-range depth-1 entries intern lock-free directly into emptyChildren
		SingletonPredictionContext postLocal = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 14);
		SingletonPredictionContext postFull = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 14);
		assertSame(postLocal, interner.internAfterMiss(postLocal));
		assertSame(postFull, interner.intern(postFull));
		assertEquals(5, interner.size());

		// Shrinking hintMaxState preserves entries below newHalf and spills truncated entries into shards
		interner.hintMaxState(8);
		assertEquals(5, interner.size());
		assertSame(preLocal, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5)));
		assertSame(preFull, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11)));
		assertSame(postLocal, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 14)));
		assertSame(postFull, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 14)));
		assertSame(preDeep, interner.get(new SingletonPredictionContext(preLocal, 19)));

		// Growing back after shrink must preserve canonical identity and exact size() (no duplicates/double-counting)
		interner.hintMaxState(32);
		assertEquals(5, interner.size());
		assertSame(preFull, interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11)));
		assertSame(postLocal, interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 14)));
		assertSame(postFull, interner.internAfterMiss(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 14)));
		assertEquals(5, interner.size());

		// Also verify out-of-range shard insert followed by grow migrates canonically
		SingletonPredictionContext outOfRange = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 40);
		assertSame(outOfRange, interner.intern(outOfRange));
		assertEquals(6, interner.size());
		interner.hintMaxState(64);
		assertEquals(6, interner.size());
		assertSame(outOfRange, interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 40)));
		assertEquals(6, interner.size());

		// Idempotent hintMaxState on clean cache is a fast no-op
		interner.clear();
		assertEquals(0, interner.size());
		assertNull(interner.get(preLocal));
		assertNull(interner.get(postLocal));
		interner.hintMaxState(64);
		assertEquals(0, interner.size());

		// Multi-threaded CAS race on emptyChildren + lazy shards + interleaved clear()
		final ConcurrentContextInterner shared = ConcurrentContextInterner.forATN(ATNType.PARSER, 2500);
		shared.hintMaxState(64);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			final CountDownLatch go = new CountDownLatch(1);
			final AtomicInteger ok = new AtomicInteger();
			List<Future<?>> futures = new ArrayList<>();
			for (int t = 0; t < 3; t++) {
				final int tid = t;
				futures.add(pool.submit(new Callable<Void>() {
					@Override
					public Void call() throws Exception {
						go.await();
						for (int i = 0; i < 600; i++) {
							int rs = (i + tid) & 63;
							PredictionContext p = (i & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL;
							SingletonPredictionContext c1 = new SingletonPredictionContext(p, rs);
							PredictionContext r1 = (i % 3 == 0) ? shared.internAfterMiss(c1) : shared.intern(c1);
							if (r1.equals(c1)) {
								ok.incrementAndGet();
							}
							if ((i & 7) == 0) {
								SingletonPredictionContext deep = new SingletonPredictionContext(r1, 100 + rs);
								PredictionContext rd = shared.intern(deep);
								if (rd.equals(deep)) {
									ok.incrementAndGet();
								}
							}
						}
						return null;
					}
				}));
			}
			futures.add(pool.submit(new Callable<Void>() {
				@Override
				public Void call() throws Exception {
					go.await();
					for (int i = 0; i < 40; i++) {
						shared.clear();
						Thread.yield();
					}
					return null;
				}
			}));
			go.countDown();
			for (Future<?> f : futures) {
				f.get();
			}
			assertEquals(3 * (600 + 75), ok.get());
			shared.clear();
			assertEquals(0, shared.size());

			// 200-round concurrent hintMaxState + intern canonicality & exact size() stress test
			for (int round = 0; round < 200; round++) {
				final ConcurrentContextInterner race = ConcurrentContextInterner.forATN(ATNType.PARSER, 256);
				final CountDownLatch start = new CountDownLatch(1);
				final PredictionContext[] resultsA = new PredictionContext[64];
				final PredictionContext[] resultsB = new PredictionContext[64];
				Future<?> fA = pool.submit(new Callable<Void>() {
					@Override
					public Void call() throws Exception {
						start.await();
						for (int i = 0; i < 64; i++) {
							resultsA[i] = race.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, i));
						}
						return null;
					}
				});
				Future<?> fB = pool.submit(new Callable<Void>() {
					@Override
					public Void call() throws Exception {
						start.await();
						for (int i = 63; i >= 0; i--) {
							resultsB[i] = race.internAfterMiss(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, i));
						}
						return null;
					}
				});
				Future<?> fH = pool.submit(new Callable<Void>() {
					@Override
					public Void call() throws Exception {
						start.await();
						race.hintMaxState(128);
						race.hintMaxState(32);
						race.hintMaxState(128);
						return null;
					}
				});
				start.countDown();
				fA.get();
				fB.get();
				fH.get();
				assertEquals("Round " + round + " size mismatch", 64, race.size());
				for (int i = 0; i < 64; i++) {
					assertSame("Round " + round + " duplicate at rs=" + i, resultsA[i], resultsB[i]);
					assertSame("Round " + round + " lookup mismatch at rs=" + i,
						resultsA[i], race.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, i)));
				}
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void cachedSllDecisionFlagMatchesDecisionState() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		BasicBlockStartState sllDec = new BasicBlockStartState();
		sllDec.sll = true;
		BasicBlockStartState llDec = new BasicBlockStartState();
		llDec.sll = false;
		atn.addState(sllDec);
		atn.addState(llDec);

		assertTrue(new DFA(sllDec, 0).isSllDecision());
		assertFalse(new DFA(llDec, 1).isSllDecision());

		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState modeStart = new TokensStartState();
		lexAtn.addState(modeStart);
		assertFalse(new DFA(modeStart, 0).isSllDecision());
	}

	@Test
	public void calculateHashCodePairMatchesReferenceMurmurHash() {
		PredictionContext[] parents = new PredictionContext[] {
			null,
			PredictionContext.EMPTY_LOCAL,
			PredictionContext.EMPTY_FULL,
			new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 7),
			new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 42)
		};
		int[] states = new int[] { Integer.MIN_VALUE, -1, 0, 1, 17, 65535, Integer.MAX_VALUE };
		for (PredictionContext p0 : parents) {
			for (PredictionContext p1 : parents) {
				for (int r0 : states) {
					for (int r1 : states) {
						int expected = MurmurHash.initialize(1);
						expected = MurmurHash.update(expected, p0 != null ? p0.hashCode() : 0);
						expected = MurmurHash.update(expected, p1 != null ? p1.hashCode() : 0);
						expected = MurmurHash.update(expected, r0);
						expected = MurmurHash.update(expected, r1);
						expected = MurmurHash.finish(expected, 4);
						assertEquals(expected, PredictionContext.calculateHashCodePair(p0, r0, p1, r1));
					}
				}
			}
		}
	}

	@Test
	public void shadowFullDfaWalkWarmCommonAndGenericParity() {
		// Grammar:
		//   r0 : r1 A EOF | r1 B EOF ;
		//   r1 : X A | X ;  -> decision 1 inside r1 has SLL conflict on X followed by A,
		//                      resolved via caller context (call1 expects A EOF, call2 expects B EOF).
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;

		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0; r0Dec.endState = r0End;
		BasicState call1 = new BasicState(); call1.ruleIndex = 0;
		BasicState afterCall1 = new BasicState(); afterCall1.ruleIndex = 0;
		BasicState afterA1 = new BasicState(); afterA1.ruleIndex = 0;
		BasicState call2 = new BasicState(); call2.ruleIndex = 0;
		BasicState afterCall2 = new BasicState(); afterCall2.ruleIndex = 0;
		BasicState afterB2 = new BasicState(); afterB2.ruleIndex = 0;

		BasicBlockStartState r1Dec = new BasicBlockStartState(); r1Dec.ruleIndex = 1;
		BlockEndState r1End = new BlockEndState(); r1End.ruleIndex = 1; r1Dec.endState = r1End;
		BasicState alt1a = new BasicState(); alt1a.ruleIndex = 1;
		BasicState alt1b = new BasicState(); alt1b.ruleIndex = 1;
		BasicState alt2a = new BasicState(); alt2a.ruleIndex = 1;

		ATNState[] all = new ATNState[] {
			r0, r0Stop, r1, r1Stop, r0Dec, r0End, call1, afterCall1, afterA1, call2, afterCall2, afterB2, r1Dec, r1End, alt1a, alt1b, alt2a
		};
		for (ATNState s : all) {
			atn.addState(s);
		}
		r0.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(call1));
		r0Dec.addTransition(new EpsilonTransition(call2));
		call1.addTransition(new RuleTransition(r1, 1, 0, afterCall1));
		afterCall1.addTransition(new AtomTransition(afterA1, 2)); // A=2
		afterA1.addTransition(new AtomTransition(r0End, Token.EOF));
		call2.addTransition(new RuleTransition(r1, 1, 0, afterCall2));
		afterCall2.addTransition(new AtomTransition(afterB2, 3)); // B=3
		afterB2.addTransition(new AtomTransition(r0End, Token.EOF));
		r0End.addTransition(new EpsilonTransition(r0Stop));

		r1.addTransition(new EpsilonTransition(r1Dec));
		r1Dec.addTransition(new EpsilonTransition(alt1a));
		r1Dec.addTransition(new EpsilonTransition(alt2a));
		alt1a.addTransition(new AtomTransition(alt1b, 1)); // X=1
		alt1b.addTransition(new AtomTransition(r1End, 2)); // A=2
		alt2a.addTransition(new AtomTransition(r1End, 1)); // X=1
		r1End.addTransition(new EpsilonTransition(r1Stop));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(r0Dec); // decision 0
		atn.defineDecisionState(r1Dec); // decision 1

		int call1StateNumber = call1.stateNumber;
		int call2StateNumber = call2.stateNumber;
		char[] serialized = ATNSerializer.getSerializedAsChars(atn, Arrays.asList("r0", "r1"));
		ATN loaded = new ATNDeserializer().deserialize(serialized);

		ParserATNSimulator sim = new ParserATNSimulator(loaded);
		sim.setPredictionMode(PredictionMode.LL);
		DFA dfa = loaded.decisionToDFA[1];

		ParserRuleContext outer1 = new ParserRuleContext(ParserRuleContext.emptyContext(), call1StateNumber);
		ParserRuleContext outer2 = new ParserRuleContext(ParserRuleContext.emptyContext(), call2StateNumber);

		// Cold expand + warm CommonTokenStream hit (walkWarmCommon including contextSymbolAfterEdge)
		CommonTokenStream cts1 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "a"), new CommonToken(2, "a"))));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, cts1, 0, outer1, false));
		assertEquals(0, cts1.index());
		assertEquals(1, ShadowFullDFA.tryWarmPredict(sim, dfa, cts1, 0, outer1, false));
		assertEquals(0, cts1.index());
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, cts1, 0, outer1, false));
		assertEquals(0, cts1.index());

		// Warm Generic TokenStream hit (BufferedTokenStream -> walkWarmGeneric + seek restore)
		BufferedTokenStream generic1 = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "a"), new CommonToken(2, "a"))));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, generic1, 0, outer1, false));
		assertEquals(0, generic1.index());
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, generic1, 0, outer1, false));
		assertEquals(0, generic1.index());

		// Second input [X, A, EOF] -> alt 2 via both streams (exercises EOF transition in walkWarmCommon/walkWarmGeneric)
		CommonTokenStream cts2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "a"))));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts2, 0, outer1, false));
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, cts2, 0, outer1, false));
		assertEquals(0, cts2.index());

		BufferedTokenStream generic2 = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "a"))));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, generic2, 0, outer1, false));
		assertEquals(0, generic2.index());

		// Caller2 expecting B after r1: [X, A, B, EOF] -> alt 1, [X, B, EOF] -> alt 2
		BufferedTokenStream genericCall2 = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(2, "a"), new CommonToken(3, "b"))));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, genericCall2, 0, outer2, false));
		assertEquals(0, genericCall2.index());
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, genericCall2, 0, outer2, false));
		assertEquals(0, genericCall2.index());

		// Unmapped token on warm generic stream exercises miss + finally seek(startIndex) restore
		BufferedTokenStream genericMiss = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "x"), new CommonToken(99, "bad"))));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, genericMiss, 0, outer1, false));
		assertEquals(0, genericMiss.index());
	}

	@Test
	public void semanticContextLargeSortAndPredictionModeWithoutInvokedynamic() {
		SemanticContext acc = SemanticContext.NONE;
		for (int i = 25; i >= 0; i--) {
			acc = SemanticContext.and(acc, new SemanticContext.Predicate(i % 5, i, (i & 1) == 0));
		}
		assertTrue(acc instanceof SemanticContext.AND);
		SemanticContext.AND and = (SemanticContext.AND) acc;
		assertEquals(26, and.opnds.length);

		// Reversed build order produces identical canonical ordering and equality
		SemanticContext acc2 = SemanticContext.NONE;
		for (int i = 0; i <= 25; i++) {
			acc2 = SemanticContext.and(acc2, new SemanticContext.Predicate(i % 5, i, (i & 1) == 0));
		}
		assertEquals(acc, acc2);
		assertEquals(acc.hashCode(), acc2.hashCode());

		// ATNConfigSet EMPTY_LOCAL merge short-circuit + toString sorting + PredictionMode helpers
		BasicState s1 = new BasicState(); s1.stateNumber = 1;
		BasicState s2 = new BasicState(); s2.stateNumber = 2;
		ATNConfigSet set = new ATNConfigSet();
		ATNConfig cLocal = ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cFull = ATNConfig.create(s1, 1, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 9));
		assertTrue(set.add(cLocal, new PredictionContextCache()));
		assertFalse(set.add(cFull, new PredictionContextCache()));
		assertSame(PredictionContext.EMPTY_LOCAL, set.get(0).getContext());

		set.add(ATNConfig.create(s1, 2, PredictionContext.EMPTY_LOCAL));
		set.add(ATNConfig.create(s2, 1, PredictionContext.EMPTY_LOCAL));
		String rendered = set.toString(false);
		int p11 = rendered.indexOf("1,1");
		int p21 = rendered.indexOf("2,1");
		int p12 = rendered.indexOf("1,2");
		assertTrue("Expected sorted configs in " + rendered, p11 >= 0 && p21 > p11 && p12 > p21);

		Collection<BitSet> subsets = PredictionMode.getConflictingAltSubsets(set);
		assertEquals(2, subsets.size());
		Map<ATNState, BitSet> stateMap = PredictionMode.getStateToAltMap(set);
		assertEquals(2, stateMap.size());
		assertTrue(stateMap.get(s1).get(1));
		assertTrue(stateMap.get(s1).get(2));
		assertTrue(stateMap.get(s2).get(1));
	}

	@Test
	public void intervalSetHashCodeEqualsAndAtnSerializerRoundTrip() {
		IntervalSet a = new IntervalSet();
		a.add(1, 5);
		a.add(10, 20);
		a.add(0x10000, 0x10010);
		IntervalSet b = new IntervalSet();
		b.add(1, 5);
		b.add(10, 20);
		b.add(0x10000, 0x10010);
		IntervalSet c = new IntervalSet();
		c.add(1, 5);
		c.add(10, 21);
		c.add(0x10000, 0x10010);

		assertTrue(a.equals(a));
		assertTrue(a.equals(b));
		assertEquals(a.hashCode(), b.hashCode());
		assertFalse(a.equals(c));
		assertFalse(a.equals(null));
		assertFalse(a.equals("not-a-set"));
		assertFalse(a.equals(IntervalSet.of(1, 5)));

		// Build a lexer ATN with >40 distinct BMP + SMP sets (triggering SetIndexTable rehash) and duplicate edges
		ATN atn = new ATN(ATNType.LEXER, 2);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		TokensStartState mode0 = new TokensStartState(); mode0.ruleIndex = -1;
		atn.addState(start);
		atn.addState(stop);
		atn.addState(mode0);
		mode0.addTransition(new EpsilonTransition(start));
		atn.modeToStartState.add(mode0);
		atn.defineDecisionState(mode0);

		ATNState prev = start;
		for (int i = 0; i < 40; i++) {
			BasicState next = new BasicState();
			next.ruleIndex = 0;
			atn.addState(next);
			IntervalSet set = new IntervalSet();
			if ((i & 3) == 0) {
				set.add(0x10000 + i * 4, 0x10000 + i * 4 + 2); // SMP set
			}
			else if ((i & 1) == 0) {
				set.add('a' + (i % 10), 'a' + (i % 10) + 1); // duplicated BMP sets
			}
			else {
				set.add(Token.EOF);
				set.add(200 + i, 200 + i + 1);
			}
			prev.addTransition((i % 5 == 0) ? new NotSetTransition(next, set) : new SetTransition(next, set));
			prev = next;
		}
		prev.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];

		IntegerList serialized = ATNSerializer.getSerialized(atn, Collections.singletonList("R0"));
		char[] chars = new char[serialized.size()];
		for (int i = 0; i < chars.length; i++) {
			chars[i] = (char) serialized.get(i);
		}
		ATN deserialized = new ATNDeserializer().deserialize(chars);
		IntegerList reserialized = ATNSerializer.getSerialized(deserialized, Collections.singletonList("R0"));
		assertEquals(serialized, reserialized);

		// Verify ATN.getCachedContext hits lock-free depth-1 path directly
		PredictionContext d1a = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1);
		PredictionContext d1b = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1);
		assertSame(d1a, deserialized.getCachedContext(d1a));
		assertSame(d1a, deserialized.getCachedContext(d1b));
		assertEquals(1, deserialized.getContextCacheSize());
	}
}
