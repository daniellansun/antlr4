/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestAtnEngineCollectionsAndClosures.*;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link ATNConfig}, {@link ATNConfigSet},
 * {@link OrderedATNConfigSet}, {@link PredictionMode},
 * {@link EpsilonClosure}, {@link FreshReturnTracker}, and
 * {@link ThreadScratchPool}.
 */
public class TestAtnConfigClosureAndScratch {

	@Test
	public void atnConfigAndConfigSetMergeUnmergedPruneOrderedAndPredictionMode() {
		BasicState s0 = basicAt(10), s1 = basicAt(11);
		DecisionState ngDec = new StarBlockStartState();
		ngDec.stateNumber = 12;
		ngDec.nonGreedy = true;
		PredictionContext eFull = PredictionContext.EMPTY_FULL, c1 = eFull.getChild(1), c2 = eFull.getChild(2);

		// 1. ATNConfig clamping, subclasses, equals, wide contains()
		ATNConfig base = cfg(s0, 1, c1);
		base.setPrecedenceFilterSuppressed(true);
		base.setOuterContextDepth(200);
		assertEquals(0x7F, base.getOuterContextDepth());
		assertTrue(base.isPrecedenceFilterSuppressed());
		base.setOuterContextDepth(0);
		base.setPrecedenceFilterSuppressed(false);
		assertFalse(base.isPrecedenceFilterSuppressed());
		ATNConfig d1 = new ATNConfig(s0, 1, c1);
		d1.setOuterContextDepth(1);
		assertFalse(d1.equals(new ATNConfig(s0, 1, c1)));
		assertTrue(cfg(s0, 1, ful(5)).equals(cfg(s0, 1, ful(5))));
		assertFalse(cfg(s0, 1, ful(5)).equals(cfg(s0, 1, ful(6))));
		assertFalse(cfg(s0, 1, new ArrayPredictionContext(new PredictionContext[] { eFull, eFull }, new int[] { 1, 2 }, 777))
			.equals(cfg(s0, 1, new ArrayPredictionContext(new PredictionContext[] { eFull, eFull }, new int[] { 1, 3 }, 777))));
		assertFalse(base.contains(cfg(s0, 2, c1)));

		ATNConfig ng = base.transform(ngDec, true);
		assertTrue(ng.hasPassedThroughNonGreedyDecision() && ng.getLexerActionExecutor() == null);
		assertEquals(ng, base.transform(ngDec, true));
		assertFalse(new ATNConfig(ngDec, 1, c1).equals(ng));
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false), p2 = new SemanticContext.Predicate(0, 2, false);
		ATNConfig ngSem = base.transform(ngDec, p1, true);
		assertEquals(ngSem, base.transform(ngDec, p1, true));
		assertEquals(ngSem.hashCode(), base.transform(ngDec, p1, true).hashCode());
		assertFalse(ng.equals(ngSem));
		LexerActionExecutor lexExec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		ATNConfig act = ATNConfig.create(s0, 1, c1, SemanticContext.NONE, lexExec);
		ATNConfig actSem = ATNConfig.create(s0, 1, c1, p1, lexExec);
		assertSame(lexExec, act.getLexerActionExecutor());
		assertFalse(act.equals(base));
		assertEquals(actSem, actSem.clone());
		assertEquals(actSem.hashCode(), actSem.clone().hashCode());

		ATNConfig tp1 = base.transformParser(s1, p1);
		assertSame(p1, tp1.transformParser(s0).getSemanticContext());
		assertSame(c2, tp1.transformParser(s0, c2).getContext());
		assertNotNull(base.appendContext(3, PredictionContextCache.UNCACHED));
		assertNotNull(base.appendContext(c2, new PredictionContextCache()));
		assertTrue(cfg(s0, 1, c1, p1).contains(cfg(s0, 1, c1, new SemanticContext.Predicate(0, 1, false))));
		assertTrue(cfg(s0, 1, c1, p1).toString().contains("{0:1}?"));
		assertNotNull(base.toString(null, true, true));
		assertNotNull(base.toString(null, false, false));
		assertNotNull(base.toString(null, true));

		PredictionContextCache cache = new PredictionContextCache();
		ATNConfig wide = cfg(s0, 1, cache.join(c1, c2)), narrow = cfg(s0, 1, c1);
		assertTrue(wide.contains(narrow));
		assertFalse(narrow.contains(wide) || wide.contains(cfg(s0, 1, eFull.getChild(99))) || narrow.contains(cfg(s0, 1, eFull)));
		assertTrue(cfg(s0, 1, cache.join(c1, eFull)).contains(cfg(s0, 1, eFull)));
		ArrayPredictionContext leftArr = new ArrayPredictionContext(new PredictionContext[] { c1, c2, eFull }, new int[] { 10, 20, 30 });
		assertTrue(new ATNConfig(s0, 1, leftArr).contains(new ATNConfig(s0, 1,
			new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 10, 20 }))));
		assertFalse(new ATNConfig(s0, 1, leftArr).contains(new ATNConfig(s0, 1,
			new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 10, 99 }))));

		PredictionContext[] lp = new PredictionContext[20], rp = new PredictionContext[20];
		int[] rs = new int[20];
		PredictionContext inner = new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 100, 200 });
		for (int i = 0; i < 20; i++) {
			rs[i] = i + 1;
			lp[i] = new ArrayPredictionContext(new PredictionContext[] { inner, eFull }, new int[] { 1, 2 });
			rp[i] = new ArrayPredictionContext(new PredictionContext[] { inner, eFull }, new int[] { 1, 2 });
		}
		assertTrue(new ATNConfig(s0, 1, new ArrayPredictionContext(lp, rs)).contains(new ATNConfig(s0, 1, new ArrayPredictionContext(rp, rs))));
	}

	@Test
	public void atnConfigSetMergeUnmergedPruneOrderedAndPredictionMode() {
		BasicState s0 = basicAt(10), s1 = basicAt(11);
		PredictionContext eFull = PredictionContext.EMPTY_FULL;
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false), p2 = new SemanticContext.Predicate(0, 2, false);
		PredictionContextCache cache = new PredictionContextCache();

		// ATNConfigSet: canMerge, unmerged merge/clone/clear/remove, bounds, OrderedATNConfigSet, pruneShadowedLexerStops
		ATNConfigSet empty = new ATNConfigSet();
		assertFalse(empty.hasJoinedContext() || empty.isOversized(1024));
		assertTrue(empty.isOversized(1) && empty.clone(true).clone(false).isEmpty());

		ATNConfigSet canSet = new ATNConfigSet(4);
		ATNConfig left = cfg(s0, 1, PredictionContext.EMPTY_LOCAL, p1);
		long key = canSet.getKey(left);
		assertTrue(canSet.canMerge(left, key, left)
			&& canSet.canMerge(left, key, cfg(s0, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false))));
		assertFalse(canSet.canMerge(left, key, cfg(s0, 1, PredictionContext.EMPTY_LOCAL, p2)));
		ATNConfig highAlt = cfg(s0, 4097, PredictionContext.EMPTY_LOCAL);
		assertFalse(canSet.canMerge(left, key, highAlt));
		ATNConfigSet bothAlts = new ATNConfigSet();
		bothAlts.add(cfg(s0, 1, PredictionContext.EMPTY_LOCAL));
		bothAlts.add(highAlt);
		assertEquals(2, bothAlts.size());

		ATNConfigSet unmMerge = new ATNConfigSet();
		ATNConfig u1 = cfg(s0, 1, eFull, p1), u2 = cfg(s0, 1, eFull, p2), u2b = cfg(s0, 1, eFull.getChild(9), p2);
		u2b.setPrecedenceFilterSuppressed(true);
		u2b.setOuterContextDepth(2);
		assertTrue(unmMerge.add(u1) && unmMerge.add(u2));
		unmMerge.add(u2b);
		assertEquals(2, unmMerge.size());
		assertTrue(unmMerge.toString().contains("hasSemanticContext=true"));
		assertEquals(2, unmMerge.clone(true).size());
		assertEquals(2, unmMerge.clone(false).size());
		assertTrue(unmMerge.contains(u2) && !unmMerge.contains("x"));
		assertFalse(unmMerge.contains(cfg(s0, 1, eFull, new SemanticContext.Predicate(9, 9, false))));
		assertTrue(unmMerge.containsAll(Collections.singletonList(u1)) && !unmMerge.containsAll(Collections.singletonList("x")));
		unmMerge.remove(1);
		assertEquals(1, unmMerge.size());
		unmMerge.clear();
		assertTrue(unmMerge.isEmpty());

		ATNConfigSet noCache = new ATNConfigSet();
		final PredictionContext l5 = loc(5), l6 = loc(6);
		noCache.add(new ATNConfig(s0, 1, l5), null);
		noCache.add(new ATNConfig(s0, 1, l6), null);
		assertEquals(1, noCache.size());
		for (int badIdx : new int[] { -1, 5 }) {
			try {
				noCache.get(badIdx);
				fail();
			}
			catch (IndexOutOfBoundsException expected) { }
			try {
				noCache.remove(badIdx);
				fail();
			}
			catch (IndexOutOfBoundsException expected) { }
		}
		Iterator<ATNConfig> it = noCache.iterator();
		assertNotNull(it.next());
		it.remove();
		try {
			it.remove();
			fail();
		}
		catch (IllegalStateException expected) { }

		PredictionContextCache distinctJoin = new PredictionContextCache() {
			@Override public PredictionContext join(PredictionContext a, PredictionContext b) {
				return (a == l5 && b == l6) ? loc(5) : super.join(a, b);
			}
		};
		ATNConfigSet eqJoin = new ATNConfigSet();
		eqJoin.add(cfg(s0, 1, l5), distinctJoin);
		assertFalse(eqJoin.add(cfg(s0, 1, l6), distinctJoin));

		ATNConfigSet localSet = new ATNConfigSet();
		assertTrue(localSet.add(cfg(s0, 1, PredictionContext.EMPTY_LOCAL), cache));
		assertFalse(localSet.add(cfg(s0, 1, ful(9)), cache));
		assertSame(PredictionContext.EMPTY_LOCAL, localSet.get(0).getContext());
		localSet.add(cfg(s0, 2, PredictionContext.EMPTY_LOCAL));
		localSet.add(cfg(s1, 1, PredictionContext.EMPTY_LOCAL));
		String sorted = localSet.toString(false);
		assertTrue(sorted.indexOf("10,1") >= 0 && sorted.indexOf("11,1") > sorted.indexOf("10,1"));
		for (int i = 0; i < 17; i++) localSet.add(cfg(basicAt(100 + i), 1, PredictionContext.EMPTY_LOCAL));
		assertEquals(19, PredictionMode.getConflictingAltSubsets(localSet).size());
		Map<ATNState, BitSet> smap = PredictionMode.getStateToAltMap(localSet);
		assertTrue(smap.get(s0).get(1) && smap.get(s0).get(2) && smap.get(s1).get(1));

		CollidingKeyConfigSet colSet = new CollidingKeyConfigSet();
		ATNConfig cA = cfg(s0, 1, l5, p1), cB = cfg(s1, 2, l5, p2), cC = cfg(s0, 2, l6, new SemanticContext.Predicate(0, 3, false));
		colSet.add(cA);
		colSet.add(cB);
		colSet.add(cC);
		assertTrue(colSet.hasUnmerged() && colSet.contains(cB) && colSet.contains(cC));
		colSet.remove(0);
		assertEquals(2, colSet.clone(true).clone(false).size());

		ATNConfigSet customMerge = new ATNConfigSet() {
			@Override protected long getKey(ATNConfig e) { return (((long) e.getState().stateNumber) << 32) | (e.getAlt() & 0xFFFFFFFFL); }
			@Override protected boolean canMerge(ATNConfig l, long lk, ATNConfig r) { return l.getSemanticContext().equals(r.getSemanticContext()); }
		};
		ATNConfig cfgP1b = cfg(s0, 1, l6, p1), cfgP2 = cfg(s0, 1, l5, p2);
		assertTrue(customMerge.add(cA, distinctJoin) && customMerge.contains(cA) && !customMerge.contains(cfgP2));
		assertTrue(customMerge.add(cfgP2, distinctJoin) && customMerge.contains(cfgP2) && !customMerge.add(cfgP2, distinctJoin));
		assertFalse(customMerge.add(cfgP1b, distinctJoin));
		for (int i = 0; i < 16; i++) customMerge.add(cfg(basicAt(30 + i), 1, l5), distinctJoin);
		customMerge.addTransformed(s1, cA, distinctJoin);
		customMerge.addTransformed(s1, cfgP1b, distinctJoin);
		customMerge.addTransformed(s1, cfgP2, distinctJoin);
		RuleStopState termStop = new RuleStopState();
		termStop.stateNumber = 99;
		termStop.freezeOptimizedTransitions();
		customMerge.add(cfg(termStop, 1, PredictionContext.EMPTY_LOCAL));
		customMerge.add(cfg(termStop, 2, PredictionContext.EMPTY_LOCAL));
		customMerge.pruneShadowedLexerStops();

		OrderedATNConfigSet ord = new OrderedATNConfigSet();
		assertTrue(ord.add(cA, cache) && ord.add(cfgP2, cache));
		assertTrue(ord.contains(cfg(s0, 1, loc(5), p1)) && ord.contains(cfgP2) && !ord.contains(cfg(s1, 1, l5)));
		ord.addTransformed(s0, cA, l5, cache);
		ord.addTransformed(s1, cA, l5, cache);
		Iterator<ATNConfig> ordIt = ord.iterator();
		ordIt.next();
		ordIt.remove();
		assertTrue(ord.clone(true).isReadOnly());
		OrderedATNConfigSet copyOrd = new OrderedATNConfigSet(ord, false);
		assertEquals(ord.size(), copyOrd.size());
		assertFalse(copyOrd.isReadOnly());

		RuleStopState st1 = new RuleStopState();
		st1.stateNumber = 20;
		st1.noNonEpsilonOptimizedTransitions = true;
		RuleStopState st2 = new RuleStopState();
		st2.stateNumber = 21;
		st2.noNonEpsilonOptimizedTransitions = true;
		RuleStopState st3 = new RuleStopState();
		st3.stateNumber = 22;
		st3.noNonEpsilonOptimizedTransitions = true;
		ATNConfigSet prune = new ATNConfigSet();
		ATNConfig cs1 = cfg(st1, 1, eFull);
		prune.add(cs1);
		prune.add(cfg(st2, 2, eFull));
		prune.add(cfg(s0, 1, eFull, p1));
		prune.add(cfg(st3, 3, eFull));
		prune.add(cfg(s0, 1, eFull, p2));
		prune.pruneShadowedLexerStops();
		assertEquals(3, prune.size());
		assertEquals(1, prune.getUniqueAlt());
		ATNConfig[] exactArr = new ATNConfig[3], biggerArr = new ATNConfig[5];
		biggerArr[3] = cs1;
		assertSame(exactArr, prune.toArray(exactArr));
		assertSame(biggerArr, prune.toArray(biggerArr));
		assertNull(biggerArr[3]);

		ATN ab = buildParserAorB();
		PredictionContext apc = new ArrayPredictionContext(new PredictionContext[] { eFull, eFull }, new int[] { 10, 20 });
		ATNConfigSet optSet = new ATNConfigSet(16);
		for (int i = 0; i < 20; i++) {
			ATNConfig ci = cfg(s0, 1 + i, i < 2 ? apc : new SingletonPredictionContext(apc, 30 + i));
			if (i == 0) ci.setOuterContextDepth(2);
			optSet.add(ci, cache);
		}
		assertTrue(optSet.isOversized(8) && optSet.isOversized(24) && !optSet.isOversized(1024));
		optSet.optimizeConfigs(new ParserATNSimulator(ab));
		BitSet cb = new BitSet();
		cb.set(1);
		cb.set(2);
		optSet.setConflictInfo(new ConflictInfo(cb, false));
		assertTrue(optSet.toString(true).contains("*") || optSet.toString().contains("conflictingAlts"));
		optSet.setConflictInfo(new ConflictInfo(cb, true));
		assertTrue(optSet.toString().contains("conflictingAlts"));
		ATNConfigSet ro = optSet.clone(true);
		assertTrue(ro.isOversized(8) && !ro.isOversized(1024));
		try {
			ro.add(cs1);
			fail();
		}
		catch (IllegalStateException expected) { }
		assertEquals(optSet.size(), optSet.clone(false).size());
		ATNConfigSet outSet = new ATNConfigSet();
		outSet.setOutermostConfigSet(true);
		try {
			outSet.setOutermostConfigSet(false);
			fail();
		}
		catch (IllegalStateException expected) { }
	}

	@Test
	@SuppressWarnings("deprecation")
	public void epsilonClosureRuleStopPrecedenceTailBfsFreshTrackerAndScratchPool() throws Exception {
		BasicState emptyBasic = new BasicState();
		emptyBasic.freezeOptimizedTransitions();
		assertTrue(emptyBasic.pureLeaf);
		RuleStopState stopNonEps = new RuleStopState();
		atom(stopNonEps, emptyBasic, 1);
		stopNonEps.freezeOptimizedTransitions();
		assertFalse(stopNonEps.pureLeaf);

		// 1. EpsilonClosure: 3-arg RuleTransition, closeStartTransitions, BFS worklist + FreshReturnTracker + ClosureVisitedSet
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0), r1 = b.rule(1);
		StarBlockStartState dec = b.add(new StarBlockStartState(), 0);
		b.atn.defineDecisionState(dec);
		BasicState followA = b.basic(0), followB = b.basic(0), afterTok = b.basic(0);
		eps(r0, dec);
		dec.addTransition(new RuleTransition(r1, 1, followA));
		dec.addTransition(new RuleTransition(r1, 1, followB));
		eps(r1, r1.stopState);
		atom(followA, afterTok, 1);
		atom(followB, afterTok, 2);
		eps(afterTok, r0.stopState);
		ATN atn = b.build();

		ParserATNSimulator baseSim = new ParserATNSimulator(atn);
		baseSim.reset();
		EpsilonClosure ec = new EpsilonClosure(baseSim);
		ATNConfigSet out = new ATNConfigSet();
		ec.closeStartTransitions(dec, PredictionContext.EMPTY_FULL, out, false, new PredictionContextCache());
		assertTrue(out.size() >= 2);
		ec.closeStartTransitions(r0.stopState, PredictionContext.EMPTY_FULL, new ATNConfigSet(), false, PredictionContextCache.UNCACHED);

		PredictionContext arrCtx = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { followA.stateNumber, followB.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		ATNConfigSet srcArr = new ATNConfigSet();
		srcArr.add(cfg(r1.stopState, 1, arrCtx));
		ec.close(srcArr, new ATNConfigSet(), true, true, new PredictionContextCache(), true);
		ec.close(srcArr, new ATNConfigSet(), false, false, new PredictionContextCache(), false);
		assertTrue(ec.hasIntermediateBuffers() && ec.isRetainedBufferAEmpty() && ec.retainedBusy() != null);

		PredictionContextCache cache = new PredictionContextCache();
		final int[] calls = { 0 };
		ParserATNSimulator subSim = new ParserATNSimulator(atn) {
			@Override protected void closure(ATNConfig c, ATNConfigSet cfgs, ATNConfigSet inter, Set<ATNConfig> busy,
											 boolean col, boolean more, PredictionContextCache cc, int depth, boolean eofEps) {
				calls[0]++;
				super.closure(c, cfgs, inter, busy, col, more, cc, depth, eofEps);
			}
		};
		ATNConfig decFull = cfg(dec, 1, PredictionContext.EMPTY_FULL), decLoc = cfg(dec, 1, PredictionContext.EMPTY_LOCAL);
		closeCfg(subSim, decFull, false, true, cache, false);
		closeCfg(subSim, decFull, false, true, cache, false);
		closeCfg(subSim, decFull, true, true, cache, false);
		closeCfg(subSim, decFull, true, true, null, false);
		((RuleTransition) dec.transition(0)).optimizedTailCall = true;
		subSim.optimize_tail_calls = true;
		subSim.tail_call_preserves_sll = false;
		closeCfg(subSim, decLoc, true, true, cache, false);
		closeCfg(subSim, decLoc, false, true, cache, false);
		closeCfg(subSim, decFull, true, true, cache, false);
		subSim.tail_call_preserves_sll = true;
		closeCfg(subSim, decLoc, true, true, cache, false);
		closeCfg(subSim, decFull, true, true, cache, false);
		subSim.closure(srcArr, new ATNConfigSet(), true, false, null, false);
		baseSim.optimize_tail_calls = true;
		baseSim.tail_call_preserves_sll = true;
		closeCfg(baseSim, decLoc, true, true, cache, false);
		baseSim.tail_call_preserves_sll = false;
		closeCfg(baseSim, decLoc, true, true, cache, false);
		assertTrue(calls[0] >= 1);

		ClosureVisitedSet cvs = new ClosureVisitedSet(16);
		cvs.recordQueuedReturnState(10, 1);
		assertTrue(cvs.isOversized(4) && !cvs.isOversized(4096));
		FreshReturnTracker frt = new FreshReturnTracker();
		int pid = frt.push(FreshReturnTracker.EMPTY_FRESH, 10);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, frt.pop(pid, 10));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, frt.pop(pid, 20));
		baseSim.reset();

		// 2. walkRuleStopTransitionSlow (Epsilon outermost, RuleTransition normal & tailCall, Action)
		AtnBuilder bSlow = AtnBuilder.parser(10);
		RuleStartState sr0 = bSlow.rule(0), sr1 = bSlow.rule(1);
		BasicState epsT = bSlow.basic(0), f1 = bSlow.basic(0), f2 = bSlow.basic(0), actT = bSlow.basic(0);
		sr0.stopState.addTransition(new EpsilonTransition(epsT, 0));
		atom(epsT, sr0.stopState, 1);
		call(sr0.stopState, sr1, 0, f1);
		call(sr0.stopState, sr1, 0, f2).optimizedTailCall = true;
		action(sr0.stopState, actT, 0, 0, false);
		atom(actT, sr0.stopState, 2);
		atom(sr1, sr1.stopState, 3);
		atom(f1, sr0.stopState, 4);
		atom(f2, sr0.stopState, 5);
		ATN slowAtn = bSlow.buildRaw();
		slowAtn.decisionToDFA = new DFA[0];
		ParserATNSimulator slowSim = new ParserATNSimulator(slowAtn);
		PredictionContext apc = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { f1.stateNumber, f2.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		ATNConfigSet slowSrc = new ATNConfigSet();
		slowSrc.add(cfg(sr0.stopState, 1, apc));
		slowSrc.add(cfg(sr0.stopState, 2, PredictionContext.EMPTY_LOCAL));
		slowAtn.statesSnapshot = null;
		slowSim.closure(slowSrc, new ATNConfigSet(), true, false, cache, false);
		slowAtn.statesSnapshot = slowAtn.states.toArray(new ATNState[slowAtn.states.size()]);
		slowSim.closure(slowSrc, new ATNConfigSet(), false, false, cache, false);
		ATNConfigSet inter = new ATNConfigSet();
		slowSim.closure(cfg(sr0.stopState, 1, PredictionContext.EMPTY_LOCAL),
			new ATNConfigSet(), inter, new HashSet<ATNConfig>(), false, true, cache, 0, false);
		assertFalse(inter.isEmpty());

		// 3. Precedence loopback suppression, outermostPrecedenceReturn on stop (base & sub), EOF* cycle, direct getEpsilonTarget
		ATN precAtn = TestParserExecDfaAndFullContext.buildPrecedenceStarAtn();
		RuleStartState pr0 = precAtn.ruleToStartState[0];
		StarLoopEntryState entry = (StarLoopEntryState) precAtn.decisionToState.get(0);
		entry.precedenceLoopbackStates.set(entry.loopBackState.stateNumber);
		BasicState afterStop = new BasicState();
		afterStop.ruleIndex = 0;
		precAtn.addState(afterStop);
		pr0.stopState.addTransition(new EpsilonTransition(afterStop, 0));
		BasicState eofLoop = new BasicState();
		eofLoop.ruleIndex = 0;
		precAtn.addState(eofLoop);
		atom(eofLoop, eofLoop, Token.EOF);

		ParserInterpreter pp = createParser(precAtn, vocabABC(), Collections.singletonList("e"), 1);
		pp.enterRecursionRule(new ParserRuleContext(), pr0.stateNumber, 0, 0);
		ParserATNSimulator sp = new ParserATNSimulator(pp, precAtn) { };
		ATNConfig stopLocCfg = cfg(pr0.stopState, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfigSet stopBoth = new ATNConfigSet();
		stopBoth.add(cfg(pr0.stopState, 1, PredictionContext.EMPTY_FULL.getChild(afterStop.stateNumber)), cache);
		stopBoth.add(cfg(pr0.stopState, 1, PredictionContext.EMPTY_FULL), cache);
		for (ParserATNSimulator psim : new ParserATNSimulator[] { new ParserATNSimulator(pp, precAtn), sp }) {
			ReflectTestSupport.setField(psim, "dfa", precAtn.decisionToDFA[0]);
			for (int rs : new int[] { entry.loopBackState.stateNumber, afterStop.stateNumber }) {
				closeCfg(psim, cfg(entry, 1, PredictionContext.EMPTY_FULL.getChild(rs)), true, true, cache, false);
			}
			closeCfg(psim, cfg(entry, 1, PredictionContext.EMPTY_FULL), true, true, cache, false);
			psim.closure(stopBoth, new ATNConfigSet(), true, true, cache, false);
			psim.closure(stopBoth, new ATNConfigSet(), true, false, cache, false);
			closeCfg(psim, stopLocCfg, true, true, cache, false);
			closeCfg(psim, stopLocCfg, false, true, cache, false);
			closeCfg(psim, stopLocCfg, false, false, cache, false);
			closeCfg(psim, cfg(eofLoop, 1, PredictionContext.EMPTY_FULL), false, false, cache, true);
		}
		ReflectTestSupport.setField(sp, "dfa", null);
		closeCfg(sp, stopLocCfg, true, true, cache, false);
		ReflectTestSupport.setField(sp, "dfa", atn.decisionToDFA[0]);
		closeCfg(sp, stopLocCfg, true, true, cache, false);
		ReflectTestSupport.setField(sp, "dfa", precAtn.decisionToDFA[0]);

		ATNConfig bc = cfg(afterStop, 1, PredictionContext.EMPTY_FULL);
		ATNConfig bcLoc = cfg(afterStop, 1, PredictionContext.EMPTY_LOCAL);
		PrecedencePredicateTransition precTr = new PrecedencePredicateTransition(pr0.stopState, 0);
		PredicateTransition pInd = new PredicateTransition(pr0.stopState, 0, 0, false);
		PredicateTransition pDep = new PredicateTransition(pr0.stopState, 0, 0, true);
		assertNotNull(sp.precedenceTransition(bc, precTr, true, true).getSemanticContext());
		assertNotNull(sp.precedenceTransition(bc, precTr, false, true));
		assertNotNull(sp.precedenceTransition(bc, precTr, true, false));
		assertNotNull(sp.predTransition(bc, pInd, true, true));
		assertNotNull(sp.predTransition(bc, pInd, false, true));
		assertNotNull(sp.predTransition(bc, pDep, true, true));
		assertNotNull(sp.predTransition(bc, pDep, true, false));
		for (Transition tr : new Transition[] {
			new ActionTransition(pr0.stopState, 0, 0, false), precTr, pInd,
			new EpsilonTransition(pr0.stopState),
			new AtomTransition(pr0.stopState, Token.EOF),
			new RangeTransition(pr0.stopState, Token.EOF, Token.EOF),
			new SetTransition(pr0.stopState, IntervalSet.of(Token.EOF))
		}) {
			assertNotNull(sp.getEpsilonTarget(bc, tr, true, true, PredictionContextCache.UNCACHED, true));
		}
		assertNotNull(sp.getEpsilonTarget(bc, pDep, true, false, PredictionContextCache.UNCACHED, false));
		assertNull(sp.getEpsilonTarget(bc, new AtomTransition(pr0.stopState, Token.EOF), false, false, PredictionContextCache.UNCACHED, false));
		assertNull(sp.getEpsilonTarget(bc, new AtomTransition(pr0.stopState, 1), false, false, PredictionContextCache.UNCACHED, true));

		RuleTransition rt = new RuleTransition(pr0, 0, 0, afterStop);
		assertNotNull(sp.ruleTransition(bc, rt, cache));
		assertNotNull(sp.ruleTransition(bc, rt, null));
		rt.optimizedTailCall = true;
		for (boolean opt : new boolean[] { true, false }) {
			sp.optimize_tail_calls = opt;
			for (boolean pres : new boolean[] { false, true }) {
				sp.tail_call_preserves_sll = pres;
				assertNotNull(sp.ruleTransition(bc, rt, cache));
				assertNotNull(sp.ruleTransition(bcLoc, rt, cache));
			}
		}

		// 4. MemoScratch retention/trim/unbindDirty & ThreadScratchPool virtual + clearAndTrim
		EpsilonClosure ecMemo = new EpsilonClosure(null);
		ATNStaticSummary.MemoScratch ms = ecMemo.memoScratch();
		assertTrue(ms.markVisited(5999, ms.nextVisitedStamp(6000)));
		ms.clearAll();
		assertFalse(ecMemo.isOversized(4096));
		ecMemo.unbind();
		assertSame(ms, ecMemo.memoScratch);
		assertTrue(ms.markVisited(39999, ms.nextVisitedStamp(40000)));
		ms.clearAll();
		ecMemo.unbind();
		assertNull(ecMemo.memoScratch);
		assertNotNull(ecMemo.memoScratch());
		ecMemo.inClose = true;
		ecMemo.unbind();
		assertFalse(ecMemo.inClose);
		assertNull(ecMemo.memoScratch);

		assertFalse(ThreadScratchPool.isCurrentThreadVirtual());
		final AtomicBoolean subIsVirtual = new AtomicBoolean(true);
		Thread subT = new Thread() {
			@Override public void run() { subIsVirtual.set(ThreadScratchPool.isCurrentThreadVirtual()); }
		};
		subT.start();
		subT.join(5000L);
		assertFalse(subIsVirtual.get());
		ThreadScratchPool.ThreadScratch ts = ThreadScratchPool.acquirePlatform();
		ThreadScratchPool.releasePlatform(ts);
		assertSame(ts, ThreadScratchPool.acquirePlatform());
		ts.clearAndTrim();
		ThreadScratchPool.releasePlatform(ts);

		ThreadScratchPool.ThreadScratch customTs = new ThreadScratchPool.ThreadScratch();
		customTs.shadowExpand = new ShadowFullDFA.ExpandScratch();
		for (int i = 0; i < ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 20; i++) {
			customTs.shadowExpand.reach.add(new ATNConfig(atn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		customTs.predMemoRoot = new ParserATNSimulator.PurePredicateMemo();
		customTs.dirtyMask = -1;
		customTs.clearAndTrim();
		assertNull(customTs.shadowExpand);
		assertNotNull(customTs.predMemoRoot);
	}
}
