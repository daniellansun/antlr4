/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

/**
 * Tests for retained scratch structures inside package-private
 * {@link EpsilonClosure}: busy set and intermediate config-set buffers must be
 * allocated once and reused across {@code close} invocations on the same
 * simulator. The busy set is typed as {@link Set} (backed by
 * {@link OpenAddressedHashSet}) so HPPC never leaks into the protected SPI.
 */
public class TestEpsilonClosureReuse {

	@Test
	public void busySetAndBuffersAreRetainedAcrossClosures() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		BasicState state = new BasicState();
		state.stateNumber = 0;
		state.ruleIndex = 0;
		atn.addState(state);

		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		EpsilonClosure closure = simulator.epsilonClosure();

		ATNConfigSet source = new ATNConfigSet(4);
		source.add(ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs = new ATNConfigSet(4);

		// Non-predicate path allocates intermediate buffers.
		closure.close(source, configs, false, false, PredictionContextCache.UNCACHED, false);
		assertTrue(configs.size() >= 1);
		assertTrue(closure.hasIntermediateBuffers());

		Object bufferA = closure.retainedBufferA();
		Set<ATNConfig> busy = closure.retainedBusy();
		assertNotNull(bufferA);
		assertNull(closure.retainedBufferB());
		assertNotNull(busy);
		assertTrue(busy instanceof OpenAddressedHashSet);

		// Second closure must reuse the same buffer and busy-set instances.
		ATNConfigSet source2 = new ATNConfigSet(4);
		source2.add(ATNConfig.create(state, 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs2 = new ATNConfigSet(4);
		closure.close(source2, configs2, false, false, PredictionContextCache.UNCACHED, false);

		assertSame(bufferA, closure.retainedBufferA());
		assertNull(closure.retainedBufferB());
		assertSame(busy, closure.retainedBusy());
		// End-of-close finally drops config-graph refs while retaining capacity.
		assertTrue(busy.isEmpty());
		assertTrue(closure.isRetainedBufferAEmpty());
	}

	@Test
	public void predicatePathDoesNotRequireIntermediateBuffers() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		BasicState state = new BasicState();
		state.stateNumber = 0;
		state.ruleIndex = 0;
		atn.addState(state);

		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		EpsilonClosure closure = simulator.epsilonClosure();

		ATNConfigSet source = new ATNConfigSet(4);
		source.add(ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs = new ATNConfigSet(4);

		closure.close(source, configs, true, false, PredictionContextCache.UNCACHED, false);
		assertFalse(closure.hasIntermediateBuffers());
		assertNull(closure.retainedBufferA());
		assertNull(closure.retainedBufferB());
		assertTrue(configs.size() >= 1);
		assertTrue(closure.retainedBusy().isEmpty());
	}

	@Test
	public void emptySourceIsNoOp() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		EpsilonClosure closure = simulator.epsilonClosure();

		ATNConfigSet source = new ATNConfigSet();
		ATNConfigSet configs = new ATNConfigSet();
		closure.close(source, configs, false, false, PredictionContextCache.UNCACHED, false);
		assertTrue(configs.isEmpty());
		assertFalse(closure.hasIntermediateBuffers());
	}

	@Test
	public void busySetUsesValueEqualityViaSetInterface() {
		// Guard: closure busy must use ATNConfig equals/hashCode (not identity),
		// so equal configs built independently still collapse via Set.add.
		ATN atn = new ATN(ATNType.PARSER, 1);
		BasicState state = new BasicState();
		state.stateNumber = 3;
		atn.addState(state);

		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		Set<ATNConfig> busy = simulator.epsilonClosure().retainedBusy();

		ATNConfig a = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig b = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL);
		assertTrue(a.equals(b));
		assertTrue(busy.add(a));
		assertFalse(busy.add(b));
		assertEquals(1, busy.size());
		busy.clear();
		assertTrue(busy.isEmpty());
	}

	/**
	 * Subclasses that override the recursive {@code closure} entry point must
	 * receive a JDK {@link Set} (not an HPPC type) and may replace the busy set
	 * with a {@link java.util.HashSet} without breaking the engine.
	 */
	@Test
	public void subclassOverrideMaySubstituteJdkHashSet() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		BasicState state = new BasicState();
		state.stateNumber = 0;
		state.ruleIndex = 0;
		atn.addState(state);

		// Rule stop + epsilon back-edge that re-enters with an equal config
		// exercises closureBusy membership (right-recursion style guard).
		RuleStopState stop = new RuleStopState();
		stop.stateNumber = 1;
		stop.ruleIndex = 0;
		atn.addState(stop);
		state.addTransition(new EpsilonTransition(stop));
		// From stop, epsilon back to state so depth-tracking can use busy set.
		// Keep a non-epsilon atom so closure still terminates for pure leaves.
		BasicState leaf = new BasicState();
		leaf.stateNumber = 2;
		leaf.ruleIndex = 0;
		atn.addState(leaf);
		stop.addTransition(new EpsilonTransition(leaf));

		final boolean[] substituted = { false };
		ParserATNSimulator simulator = new ParserATNSimulator(atn) {
			@Override
			protected void closure(ATNConfig config,
								   ATNConfigSet configs,
								   ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy,
								   boolean collectPredicates,
								   boolean hasMoreContexts,
								   PredictionContextCache contextCache,
								   int depth,
								   boolean treatEofAsEpsilon) {
				// Production passes OpenAddressedHashSet; subclasses may swap in
				// any Set implementation. Seed a HashSet with current members so
				// membership semantics stay equivalent for this invocation.
				Set<ATNConfig> jdkBusy = new java.util.HashSet<ATNConfig>(closureBusy);
				substituted[0] = true;
				super.closure(config, configs, intermediate, jdkBusy,
					collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};

		ATNConfigSet source = new ATNConfigSet(4);
		source.add(ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs = new ATNConfigSet(4);
		simulator.epsilonClosure().close(source, configs, true, false, PredictionContextCache.UNCACHED, false);
		assertTrue(substituted[0]);
		assertTrue(configs.size() >= 1);
	}

	@Test
	public void ruleCallChainReusesFirstBufferOnThirdLayer() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState s = ruleStart(atn, 0);
		RuleStartState r1 = ruleStart(atn, 1);
		RuleStartState r2 = ruleStart(atn, 2);
		BasicState sStopFollow = new BasicState();
		sStopFollow.ruleIndex = 0;
		atn.addState(sStopFollow);
		s.addTransition(new RuleTransition(r1, 1, 0, sStopFollow));
		BasicState r1Follow = new BasicState();
		r1Follow.ruleIndex = 1;
		atn.addState(r1Follow);
		r1.addTransition(new RuleTransition(r2, 2, 0, r1Follow));
		r2.addTransition(new AtomTransition(newStop(atn, 2), 1));

		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		EpsilonClosure closure = simulator.epsilonClosure();
		ATNConfigSet source = new ATNConfigSet();
		source.add(ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs = new ATNConfigSet();
		closure.close(source, configs, false, true, PredictionContextCache.UNCACHED, false);
		assertTrue(closure.hasIntermediateBuffers());
		assertNotNull(closure.retainedBufferA());
		assertNotNull(closure.retainedBufferB());
	}

	@Test
	public void rightRecursiveStopEdgeHitsBusyContinue() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		BasicState again = new BasicState();
		again.ruleIndex = 0;
		atn.addState(stop);
		atn.addState(again);
		stop.addTransition(new EpsilonTransition(again));
		again.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		atn.ruleToStopState = new RuleStopState[] { stop };

		ParserATNSimulator simulator = new ParserATNSimulator(atn);
		ATNConfigSet source = new ATNConfigSet();
		source.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet configs = new ATNConfigSet();
		simulator.epsilonClosure().close(source, configs, false, true, PredictionContextCache.UNCACHED, false);
		assertTrue(configs.size() >= 1);
	}

	private static RuleStartState ruleStart(ATN atn, int ruleIndex) {
		RuleStartState start = new RuleStartState();
		start.ruleIndex = ruleIndex;
		start.stopState = new RuleStopState();
		start.stopState.ruleIndex = ruleIndex;
		atn.addState(start);
		return start;
	}

	private static RuleStopState newStop(ATN atn, int ruleIndex) {
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		atn.addState(stop);
		return stop;
	}

	@Test
	public void testReturnTrackerLifecycleOverflowAndEpochOptimizeIdempotence() {
		// 1. Two-wave repeated BFS return state triggers returnTracker != null, plus dirty unbind() and isOversized()
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState outerStart = ruleStart(atn, 0);
		RuleStopState outerStop = outerStart.stopState;
		atn.addState(outerStop);
		RuleStartState innerStart = ruleStart(atn, 1);
		RuleStopState innerStop = innerStart.stopState;
		atn.addState(innerStop);

		BasicState afterCallA = new BasicState();
		afterCallA.ruleIndex = 0;
		BasicState afterCallB = new BasicState();
		afterCallB.ruleIndex = 0;
		BasicState midA = new BasicState();
		midA.ruleIndex = 0;
		BasicState midB = new BasicState();
		midB.ruleIndex = 0;
		for (ATNState st : new ATNState[] { afterCallA, afterCallB, midA, midB }) {
			atn.addState(st);
		}
		outerStart.addTransition(new EpsilonTransition(midA));
		midA.addTransition(new RuleTransition(innerStart, 1, afterCallA));
		afterCallA.addTransition(new AtomTransition(outerStop, 1));
		midB.addTransition(new RuleTransition(innerStart, 1, afterCallB));
		afterCallB.addTransition(new AtomTransition(outerStop, 2));
		// Recursive return: innerStop -> outer rule -> inner rule again with shared returnState afterCallA/B
		innerStart.addTransition(new EpsilonTransition(innerStop));
		outerStart.addTransition(new RuleTransition(outerStart, 1, afterCallA));
		atn.ruleToStartState = new RuleStartState[] { outerStart, innerStart };
		atn.ruleToStopState = new RuleStopState[] { outerStop, innerStop };

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		EpsilonClosure ec = sim.epsilonClosure();

		// Force FreshReturnTracker path directly across waves via repeated return state, then exercise reset/clearAndTrim/isOversized/unbind
		ATNConfigSet src = new ATNConfigSet();
		PredictionContext p1 = PredictionContextCache.UNCACHED.getChild(PredictionContext.EMPTY_FULL, afterCallA.stateNumber);
		PredictionContext p2 = PredictionContextCache.UNCACHED.getChild(p1, afterCallB.stateNumber);
		src.add(ATNConfig.create(innerStop, 1, p2));
		src.add(ATNConfig.create(innerStop, 2, p1));
		ATNConfigSet out = new ATNConfigSet();
		ec.close(src, out, false, true, PredictionContextCache.UNCACHED, false);

		// Directly exercise FreshReturnTracker + returnTracker hooks across dirty unbind & closeStartTransitions
		FreshReturnTracker tracker = new FreshReturnTracker();
		ec.returnTracker = tracker;
		assertFalse(ec.isOversized(4096));
		ATNConfig cfg1 = ATNConfig.create(afterCallA, 1, p1);
		tracker.waveA.indexInsert(tracker.waveA.indexOf(cfg1), cfg1, 1);
		tracker.waveA.stamp = -1; // next stamp == 0 triggers rollover Arrays.fill(stamps, 0) + next = 1
		tracker.waveA.indexInsert(tracker.waveA.indexOf(cfg1), cfg1, 2);
		tracker.waveA.clearAndTrim();
		assertEquals(1, tracker.waveA.stamp);
		// Populate 24 entries so waveA grows to 64 (>= MIN_TRACK_TABLE_LEN), then rollover stamp on dense clear
		for (int k = 0; k < 24; k++) {
			ATNConfig c = ATNConfig.create(afterCallA, 100 + k, p1);
			tracker.waveA.indexInsert(tracker.waveA.indexOf(c), c, k);
		}
		tracker.waveA.stamp = -1;
		assertTrue(ec.isOversized(32)); // visited=32, activePushReturns=32, bfsWorklist<=32, waveA=64 > 32!
		tracker.waveA.clearAndTrim();
		assertEquals(1, tracker.waveA.stamp);

		// Trigger BfsClosureWorklist bufferB isOversized while bufferA is small
		BfsClosureWorklist wl = new BfsClosureWorklist();
		ATNConfigSet cur = wl.prepareFirstNext(4);
		cur.add(ATNConfig.create(afterCallA, 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet next = wl.swapNext(true, 4);
		for (int i = 0; i < 20; i++) {
			next.add(ATNConfig.create(afterCallA, i + 1, PredictionContext.EMPTY_LOCAL));
		}
		assertTrue(wl.isOversized(4));
		wl.clearBuffers();

		// Exercise unbind() when inClose == true and returnTracker != null
		ec.inClose = true;
		ec.unbind();
		assertFalse(ec.inClose);
		ec.rebind(sim);

		// Exercise closeStartTransitions reset & cleanup when returnTracker != null
		BasicBlockStartState dec = new BasicBlockStartState();
		dec.ruleIndex = 0;
		atn.addState(dec);
		dec.addTransition(new AtomTransition(outerStop, 1));
		atn.defineDecisionState(dec);
		ec.closeStartTransitions(dec, PredictionContext.EMPTY_FULL, out, false, PredictionContextCache.UNCACHED, false, null);
		assertFalse(out.isEmpty());

		// 2. ATNConfigSet.optimizeConfigs idempotence
		int countBeforeOpt = out.size();
		out.optimizeConfigs(sim);
		out.optimizeConfigs(sim);
		assertEquals(countBeforeOpt, out.size());

		// 3. applyNoPredPrecLoops hitting epsilon cycle guard threshold with a repeating loop state
		ATN loopAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ls = ruleStart(loopAtn, 0);
		RuleStopState lstop = ls.stopState;
		loopAtn.addState(lstop);
		BasicState pl = new BasicState();
		pl.ruleIndex = 0;
		loopAtn.addState(pl);
		pl.addTransition(new AtomTransition(lstop, 1));
		loopAtn.ruleToStartState = new RuleStartState[] { ls };
		loopAtn.ruleToStopState = new RuleStopState[] { lstop };
		ParserATNSimulator lSim = new ParserATNSimulator(loopAtn);
		EpsilonClosure lEc = lSim.epsilonClosure();
		ATNConfigSet lOut = new ATNConfigSet();
		lEc.curConfigs = lOut;
		lEc.curBusy = lEc.retainedBusy();
		lEc.curContextCache = PredictionContextCache.UNCACHED;
		lEc.simulator = lSim;
		lEc.curDirect = true;
		lEc.inClose = true;
		ATNConfig seed = ATNConfig.create(pl, 1, PredictionContext.EMPTY_LOCAL);
		// Pre-populate visited intra-rule key so high epsHops triggers cycle skip branch in applyNoPredPrecLoops
		assertTrue(lEc.addIntraRuleVisited(pl, PredictionContext.EMPTY_LOCAL, seed, 0, false));
		EpsilonClosureColdOps.applyNoPredPrecLoops(
			lEc, new ATNState[] { pl }, PredictionContext.EMPTY_LOCAL, seed, 0, EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD);
		assertEquals(0, lOut.size());

		// Exercise closeRareTransitionDirect default switch and duplicate non-epsilon EOF transition addDirectBusy false
		Transition unknownTr = new Transition(lstop) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		};
		EpsilonClosureColdOps.closeRareTransitionDirect(
			lEc, PredictionContext.EMPTY_LOCAL, seed, unknownTr, 99, false, 0, false);
		assertEquals(0, lOut.size());

		AtomTransition eofAtom = new AtomTransition(lstop, org.antlr.v4.runtime.Token.EOF);
		lEc.curTreatEofAsEpsilon = true;
		EpsilonClosureColdOps.closeRareTransitionDirect(
			lEc, PredictionContext.EMPTY_LOCAL, seed, eofAtom, Transition.ATOM, false, 0, false);
		assertEquals(1, lOut.size());
		EpsilonClosureColdOps.closeRareTransitionDirect(
			lEc, PredictionContext.EMPTY_LOCAL, seed, eofAtom, Transition.ATOM, false, 0, false);
		assertEquals(1, lOut.size());
		lEc.curTreatEofAsEpsilon = false;
		lEc.inClose = false;
		lEc.unbind();
	}
}
