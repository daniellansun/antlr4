/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.junit.Test;

import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorCore.*;
import static org.junit.Assert.*;

/**
 * Zero-reflection unit tests for {@link ConflictDetector}, {@link DFAState},
 * {@link ATNState#singleNonEpsilonTransition}, {@link ATNConfigSet},
 * {@link EpsilonClosure}, {@link ReachComputation}, and {@link ParserATNSimulator}'s
 * cursorless {@code execDFASllWarm}, {@code computeStartState}, and LL paths.
 */
public class TestConflictDetectorAndWarmSll {

	static ATNConfig cfg(ATNState s, int alt, PredictionContext ctx) { return ATNConfig.create(s, alt, ctx); }
	static ATNConfig cfg(ATNState s, int alt, PredictionContext ctx, SemanticContext sem) { return ATNConfig.create(s, alt, ctx, sem); }

	static ATNConfigSet cfgs(ATNConfig... items) {
		ATNConfigSet s = new ATNConfigSet();
		Collections.addAll(s, items);
		return s;
	}

	private static DFAState dfaState(DFA dfa, int stateNum, boolean readOnly, int acceptAlt) {
		ATNConfigSet cs = new ATNConfigSet();
		DFAState s = new DFAState(dfa, readOnly ? cs.clone(true) : cs);
		s.stateNumber = stateNum;
		if (acceptAlt > 0) {
			s.setAcceptState(new AcceptStateInfo(acceptAlt));
		}
		return s;
	}

	private static DFAState chainS0(DFA dfa, boolean ro, int sym1, int midNum, int sym2, DFAState leaf) {
		DFAState s0 = dfaState(dfa, 0, ro, 0);
		DFAState mid = dfaState(dfa, midNum, ro, 0);
		mid.setTarget(sym2, leaf);
		s0.setTarget(sym1, mid);
		dfa.s0.set(s0);
		return mid;
	}

	static void freezeAll(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
	}

	private static Transition freezeSingle(BasicState s) {
		s.freezeOptimizedTransitions();
		return s.singleNonEpsilonTransition;
	}

	private static int seekPred(ParserATNSimulator sim, TokenStream ts, int idx) {
		ts.seek(idx);
		return sim.adaptivePredict(ts, 0, ParserRuleContext.EMPTY);
	}

	private static int predAlt(ParserATNSimulator sim, CommonTokenStream ts, boolean[] preds, boolean p0, boolean p1) {
		preds[0] = p0;
		preds[1] = p1;
		return seekPred(sim, ts, 0);
	}

	private static DFAState.PredPrediction ppSem(int idx, int alt) {
		return new DFAState.PredPrediction(new SemanticContext.Predicate(0, idx, false), alt);
	}

	private static void closeState(EpsilonClosure ec, ATNState st, PredictionContext ctx, ATNConfigSet out,
								   ATNConfigSet inter, boolean cp, boolean fullCtx, PredictionContextCache cache, int depth, boolean eof) {
		ec.closeOne(cfg(st, 1, ctx), out, inter, new HashSet<ATNConfig>(), cp, fullCtx, cache, depth, eof);
	}

	private static final class StubContext extends PredictionContext {
		private final PredictionContext parent;
		private final PredictionContext equalTo;

		StubContext(int hash, PredictionContext parent, PredictionContext equalTo) {
			super(hash);
			this.parent = parent;
			this.equalTo = equalTo;
		}

		@Override public int size() { return 1; }
		@Override public int getReturnState(int i) { return 5; }
		@Override public int findReturnState(int rs) { return rs == 5 ? 0 : -1; }
		@Override public PredictionContext getParent(int i) { return parent; }
		@Override protected PredictionContext addEmptyContext() { return this; }
		@Override protected PredictionContext removeEmptyContext() { return this; }
		@Override public PredictionContext appendContext(PredictionContext s, PredictionContextCache c) { return this; }
		@Override public boolean isEmpty() { return false; }
		@Override public boolean hasEmpty() { return false; }
		@Override public boolean equals(Object o) { return o == this || (equalTo != null && equalTo.equals(o)); }
	}

	private static ATN buildPredicatedParserATN() {
		AtnBuilder b = AtnBuilder.parser(3);
		BasicBlockStartState dec = singleRuleBlock(b);
		BasicState[] a = basics(b, 0, 5);
		epsAll(dec, a[0], a[2], a[4]);
		pred(a[0], a[1], 0, 0, false);
		atom(a[1], dec.endState, 1);
		pred(a[2], a[3], 0, 1, false);
		atom(a[3], dec.endState, 1);
		b.chainAtoms(0, a[4], dec.endState, 2, 3);
		return finish(b);
	}

	@Test
	public void testConflictDetectorAllFastSlowCollisionAndCustomJoinPaths() {
		ATN atn = buildPredicatedParserATN();
		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext ctx1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext ctx2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 20);
		PredictionContext ctx1Dup = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext ctxJoined = PredictionContext.join(ctx1, ctx2, PredictionContextCache.UNCACHED);
		RuleStopState stopState = atn.ruleToStopState[0];
		BasicState s1 = basic(1);
		BasicState s2 = basic(2);
		BasicState s3 = basic(3);
		BasicState s5 = basic(5);
		BasicState s9 = basic(9);

		ArrayPredictionContext ap1 = new ArrayPredictionContext(new PredictionContext[] { ctx1, ctx2 }, new int[] { 1, 2 });
		ArrayPredictionContext ap2 = new ArrayPredictionContext(new PredictionContext[] { ctx1Dup, ctx2 }, new int[] { 1, 2 });
		assertTrue(cd.detect(new ATNConfigSet(), cache, true) == null
			&& ConflictDetector.detectOnce(cfgs(cfg(s1, 1, ctx1)), null) == null
			&& !cfg(s1, 1, ctx1).equals(cfg(s1, 2, ctx1))
			&& new SingletonPredictionContext(ap1, 7).equals(new SingletonPredictionContext(ap2, 7)));

		ATNConfigSet distinct = new ATNConfigSet();
		for (int i = 0; i < 6; i++) {
			distinct.add(cfg(basic(i + 1), 1, ctx1));
		}
		ATNConfigSet customSingleAlt = new ATNConfigSet() {
			@Override public int getUniqueAlt() { return ATN.INVALID_ALT_NUMBER; }
		};
		for (int i = 0; i < 3; i++) {
			customSingleAlt.add(cfg(basic(20 + i), 1, ctx1));
		}
		assertTrue(ConflictDetector.detectOnce(distinct, PredictionContextCache.UNCACHED) == null
			&& cd.detect(customSingleAlt, cache, true) == null);

		ConflictInfo exactInfo = ConflictDetector.detectOnce(
			cfgs(cfg(s5, 2, ctx1), cfg(s3, 1, ctx1), cfg(s5, 1, ctx1), cfg(s3, 2, ctx1)), null);
		ATNConfigSet strictSub = cfgs(cfg(s5, 1, ctxJoined), cfg(s5, 2, ctx1));
		assertTrue(exactInfo.isExact() && exactInfo.getConflictedAlts().get(1) && exactInfo.getConflictedAlts().get(2)
			&& ConflictDetector.detectOnce(cfgs(cfg(s5, 1, ctx1), cfg(s5, 2, ctx2)), PredictionContextCache.UNCACHED) == null
			&& ConflictDetector.detectOnce(cfgs(cfg(s5, 1, ctx1), cfg(s5, 2, ctx1Dup)), PredictionContextCache.UNCACHED).isExact()
			&& !ConflictDetector.detectOnce(strictSub, cache).isExact()
			&& !ConflictDetector.detectOnce(strictSub.clone(true), PredictionContextCache.UNCACHED).isExact()
			&& !ConflictDetector.detectOnce(cfgs(cfg(s3, 1, ctx1), cfg(s3, 2, ctx1), cfg(s5, 1, ctx1), cfg(s5, 2, ctx1), cfg(s9, 1, ctx1)),
				PredictionContextCache.UNCACHED).isExact()
			&& ConflictDetector.detectOnce(cfgs(cfg(s3, 1, ctx1), cfg(s3, 2, ctx1), cfg(s9, 2, ctx1)), PredictionContextCache.UNCACHED) == null);

		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		ATNConfigSet stopUnmerged = cfgs(cfg(stopState, 1, ctx1, p0), cfg(stopState, 1, ctx2, p1),
			cfg(stopState, 2, ctx1, p0), cfg(stopState, 2, ctx2, p1));
		assertTrue(stopUnmerged.hasUnmerged() && ConflictDetector.detectOnce(stopUnmerged, cache).isExact()
			&& !ConflictDetector.detectOnce(cfgs(cfg(stopState, 1, ctx1, p0), cfg(stopState, 1, ctx2, p1), cfg(stopState, 2, ctx1, p0)), cache).isExact());

		ATNConfigSet overflowExact = new ATNConfigSet();
		for (int stNum = 1; stNum <= 12; stNum++) {
			BasicState st = basic(stNum);
			overflowExact.addAll(Arrays.asList(cfg(st, 64, ctx1), cfg(st, 70, ctx1)));
		}
		ConflictInfo ovExact = ConflictDetector.detectOnce(overflowExact, cache);
		BasicState sole = basic(7);
		BasicState stA = basic(HashMixTestUtil.keyForSlot32(1, 31, 0));
		BasicState stB = basic(HashMixTestUtil.keyForSlot32(1, 31, 1));
		assertTrue(ovExact.isExact() && ovExact.getConflictedAlts().get(64) && ovExact.getConflictedAlts().get(70)
			&& !ConflictDetector.detectOnce(cfgs(cfg(s3, 1, ctx1), cfg(s3, 70, ctx1), cfg(s5, 1, ctx1), cfg(s5, 71, ctx1)), cache).isExact()
			&& cd.detect(cfgs(cfg(sole, 1, PredictionContext.EMPTY_LOCAL), cfg(sole, 70, ctx1), cfg(sole, 70, ctx2)), cache, true) != null
			&& cd.detect(cfgs(cfg(stA, 1, ctx1), cfg(stA, 1, ctx1, p0), cfg(stB, 1, ctx1),
				cfg(stA, 70, ctx1), cfg(stB, 70, ctx1), cfg(stB, 70, ctx1, p0)), cache, true).getConflictedAlts().get(70));

		ATNConfigSet multiCollide = new ATNConfigSet();
		for (int i = 0; i < 12; i++) {
			BasicState st = basic(i * 16);
			multiCollide.addAll(Arrays.asList(cfg(st, 1, ctx1), cfg(st, 1, ctx2), cfg(st, 70, ctx1), cfg(st, 70, ctx2)));
		}
		ATNConfigSet largeSet = new ATNConfigSet();
		for (int i = 0; i < 40; i++) {
			BasicState st = basic(100 + i);
			largeSet.addAll(Arrays.asList(cfg(st, 1, PredictionContext.EMPTY_LOCAL), cfg(st, 2, ctx1)));
		}
		OrderedATNConfigSet ordExact = new OrderedATNConfigSet();
		ordExact.addAll(Arrays.asList(cfg(s5, 1, ctx1), cfg(s5, 1, ctx2), cfg(s5, 2, ctx1), cfg(s5, 2, ctx2)));
		ATNConfigSet removedSet = cfgs(cfg(s3, 1, ctx1), cfg(s5, 1, ctx1), cfg(s5, 2, ctx1));
		removedSet.remove(2);
		assertTrue(cd.detect(multiCollide, cache, true).getConflictedAlts().get(70)
			&& !ConflictDetector.detectOnce(largeSet, cache).isExact()
			&& ConflictDetector.detectOnce(ordExact, cache).isExact()
			&& ConflictDetector.detectOnce(removedSet, PredictionContextCache.UNCACHED) == null);

		// Custom subsumes() == -1, same-hash unequal, deep >65 ArrayPredictionContext, oversized, cache rehash collision
		PredictionContext baseS1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
		PredictionContext baseS1Copy = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
		PredictionContext baseS2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 6);
		PredictionContext customEqS1 = new StubContext(baseS1.hashCode(), PredictionContext.EMPTY_LOCAL, baseS1);
		PredictionContext customSameHashNotEq = new StubContext(baseS1.hashCode(), PredictionContext.EMPTY_FULL, null);
		PredictionContext deepSup = PredictionContext.EMPTY_LOCAL;
		PredictionContext deepSub = PredictionContext.EMPTY_FULL;
		for (int i = 0; i < 68; i++) {
			deepSup = new ArrayPredictionContext(new PredictionContext[] { deepSup, PredictionContext.EMPTY_LOCAL }, new int[] { 1, 2 });
			deepSub = new ArrayPredictionContext(new PredictionContext[] { deepSub, PredictionContext.EMPTY_FULL }, new int[] { 1, 2 });
		}
		ATNConfigSet threeSubPass = cfgs(cfg(s1, 1, deepSup), cfg(s1, 2, deepSub), cfg(s2, 1, baseS1), cfg(s2, 2, baseS1Copy));
		OrderedATNConfigSet ordEq = new OrderedATNConfigSet();
		ordEq.addAll(Arrays.asList(cfg(s1, 1, baseS1), cfg(s1, 2, baseS1Copy), cfg(s2, 1, baseS1), cfg(s2, 2, baseS1Copy)));
		assertTrue(!cd.detect(cfgs(cfg(s1, 2, baseS1), cfg(s1, 1, PredictionContext.EMPTY_LOCAL)), cache, true).isExact()
			&& !cd.detect(cfgs(cfg(s1, 1, PredictionContext.EMPTY_LOCAL),
				cfg(s1, 2, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 51, PredictionContext.EMPTY_LOCAL.hashCode()))), cache, true).isExact()
			&& cd.detect(cfgs(cfg(s1, 1, customEqS1), cfg(s1, 2, baseS2)), null, true) == null
			&& cd.detect(cfgs(cfg(s1, 1, deepSup), cfg(s1, 2, deepSub)), cache, true) != null
			&& cd.detect(cfgs(cfg(s1, 1, customEqS1), cfg(s1, 2, baseS2), cfg(s2, 1, baseS1)), cache, true) == null
			&& cd.detect(threeSubPass, cache, true) != null && cd.detect(threeSubPass.clone(true), cache, true) != null
			&& cd.detect(ordEq, cache, true).isExact());

		PredictionContextCache cacheEq = new PredictionContextCache() {
			@Override
			public PredictionContext join(PredictionContext a, PredictionContext b) {
				return new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
			}
		};
		PredictionContextCache cacheNotEq = new PredictionContextCache() {
			@Override public PredictionContext join(PredictionContext a, PredictionContext b) { return customSameHashNotEq; }
		};
		ATNConfigSet twoCJ = cfgs(cfg(s1, 1, baseS1), cfg(s1, 2, customSameHashNotEq));
		ATNConfigSet threeCJ = cfgs(cfg(s1, 1, baseS1), cfg(s1, 2, customSameHashNotEq), cfg(s2, 1, baseS1), cfg(s2, 2, customSameHashNotEq));
		assertTrue(cd.detect(twoCJ, cacheEq, true) != null && cd.detect(twoCJ, cacheNotEq, true) == null
			&& cd.detect(threeCJ, cacheEq, true) != null && cd.detect(threeCJ, cacheNotEq, true) == null);

		// Deterministic PredictionContextCache rehash collision on 33rd entry (INITIAL_CAPACITY=64, resizeAt=32, newLen=128)
		PredictionContextCache rehashCache = new PredictionContextCache();
		for (int i = 0; i < 32; i++) {
			rehashCache.getChild(PredictionContext.EMPTY_LOCAL, i);
		}
		int slot0 = PredictionContextCache.mix(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 0).cachedHashCode) & 127;
		int collRs = 100;
		while ((PredictionContextCache.mix(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, collRs).cachedHashCode) & 127) != slot0) {
			collRs++;
		}
		assertTrue(rehashCache.getChild(PredictionContext.EMPTY_LOCAL, collRs) != null && !cd.isOversized());

		ATNConfigSet huge = new ATNConfigSet();
		for (int i = 0; i < 2200; i++) {
			huge.add(cfg(basic(10 + i), 1, PredictionContext.EMPTY_LOCAL));
		}
		huge.add(cfg(huge.get(0).getState(), 2, PredictionContext.EMPTY_LOCAL));
		cd.detect(huge, cache, false);
		assertTrue(cd.isOversized());
	}

	@Test
	public void testATNStateSingleNonEpsilonConfigSetAddTransformedAndDFAState() {
		BasicState s = basic(1);
		BasicState t1 = basic(2);
		BasicState t2 = basic(3);
		AtomTransition a1 = new AtomTransition(t1, 1);
		AtomTransition a2 = new AtomTransition(t2, 2);
		assertNull(s.singleNonEpsilonTransition);
		s.addTransition(a1);
		assertSame(a1, freezeSingle(s));
		s.addTransition(a2);
		assertTrue(s.singleNonEpsilonTransition == null && freezeSingle(s) == null);
		s.removeTransition(1);
		assertTrue(s.singleNonEpsilonTransition == null && freezeSingle(s) == a1);
		s.setTransition(0, new EpsilonTransition(t1));
		assertTrue(freezeSingle(s) == null && s.noNonEpsilonOptimizedTransitions);
		s.setTransition(0, a2);
		assertSame(a2, freezeSingle(s));
		s.addOptimizedTransition(a1);
		assertNull(s.singleNonEpsilonTransition);
		s.addOptimizedTransition(a2);
		s.setOptimizedTransition(0, a2);
		assertNull(s.singleNonEpsilonTransition);
		s.removeOptimizedTransition(1);
		assertSame(a2, freezeSingle(s));
		s.removeOptimizedTransition(0);
		assertNull(s.singleNonEpsilonTransition);

		ATNConfigSet set = new ATNConfigSet();
		PredictionContext ctx1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext ctx2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 20);
		ATNConfig src = cfg(s, 1, ctx1);
		BasicState negState = basic(-1);
		OrderedATNConfigSet ordered = new OrderedATNConfigSet();
		ATNConfig baseP2 = cfg(t1, 1, ctx1, new SemanticContext.Predicate(0, 2, false));
		ATNConfigSet unmergedSet = cfgs(cfg(t1, 1, ctx1, new SemanticContext.Predicate(0, 1, false)), baseP2);
		assertTrue(set.addTransformed(t1, src, ctx1, null) && set.addTransformed(negState, src, ctx1, null)
			&& set.addTransformed(t1, src, ctx2, new PredictionContextCache())
			&& src.getContext() == ctx1 && set.size() == 2
			&& ordered.addTransformed(t1, src, ctx1, null) && ordered.addTransformed(t2, src, ctx2, null) && ordered.size() == 2
			&& unmergedSet.addTransformed(t1, cfg(t1, 1, ctx1, new SemanticContext.Predicate(0, 3, false)), ctx1, null)
			&& unmergedSet.addTransformed(t1, baseP2, ctx2, new PredictionContextCache())
			&& !unmergedSet.addTransformed(t1, baseP2, PredictionContext.join(ctx1, ctx2, PredictionContextCache.UNCACHED), new PredictionContextCache()));

		cfgs(cfg(s, 1, ctx1), cfg(t1, 1, ctx2), cfg(t2, 1, ctx1), cfg(negState, 1, ctx2))
			.optimizeConfigs(new ParserATNSimulator(buildPredicatedParserATN()));

		ATNConfigSet cloned = set.clone(false);
		ATNConfig cLow = cfg(s, 1, ctx1);
		ATNConfig cHigh = cfg(s, 1, ctx1);
		cHigh.setOuterContextDepth(1);
		ATNConfigSet set1 = cfgs(cLow);
		ATNConfigSet set2 = cfgs(cHigh);
		int hashBefore = set1.hashCode();
		set1.add(cHigh);
		assertTrue(set.hashCode() == cloned.hashCode() && set.equals(cloned)
			&& set2.hashCode() == set1.hashCode() && set1.equals(set2) && (hashBefore != set1.hashCode() || set1.equals(set2)));

		ATNConfig subCfg = new ATNConfig(s, 1, ctx1) {
			@Override public boolean hasPassedThroughNonGreedyDecision() { return true; }
		};
		int h = MurmurHash.initialize(7);
		for (Object part : new Object[] { subCfg.getState().stateNumber, subCfg.getAlt(), subCfg.getReachesIntoOuterContext() ? 1 : 0,
			subCfg.getContext(), subCfg.getSemanticContext(), 1, subCfg.getLexerActionExecutor() }) {
			h = (part instanceof Integer) ? MurmurHash.update(h, ((Integer) part).intValue()) : MurmurHash.update(h, part);
		}
		h = MurmurHash.finish(h, 7);
		assertTrue(subCfg.hashCode() == (h == 0 ? 1 : h) && !cLow.equals(new ATNConfig(cLow, t1, ctx2) { }));

		DFA lexDfa = ATNTestHelpers.buildLexerMatchA().modeToDFA[0];
		DFAState ds = dfaState(lexDfa, 1, true, 0);
		assertTrue(dfaState(lexDfa, 0, false, 3).getUnconflictedPrediction() == ATN.INVALID_ALT_NUMBER
			&& ds.getUnconflictedPrediction() == ATN.INVALID_ALT_NUMBER);
		ds.setAcceptState(new AcceptStateInfo(3));
		ATNConfigSet confSet = new ATNConfigSet();
		confSet.setConflictInfo(new ConflictInfo(new BitSet(), true));
		DFAState dsConf = new DFAState(lexDfa, confSet.clone(true));
		dsConf.setAcceptState(new AcceptStateInfo(3));
		DFAState dst = new DFAState(lexDfa, new ATNConfigSet());
		ds.setTarget('x', dst);
		ds.setTarget('x', dst);
		assertTrue(ds.getUnconflictedPrediction() == 3 && dsConf.getUnconflictedPrediction() == ATN.INVALID_ALT_NUMBER
			&& ds.getLexerTarget('x') == dst && ds.getLexerTarget('y') == null);

		ATN pAtn = buildSimpleDecisionAtn(false, false);
		DFAState pState = new DFAState(pAtn.decisionToDFA[0], new ATNConfigSet());
		pState.setContextSensitive(pAtn);
		pState.setContextSymbol(1);
		for (int sym = -1; sym <= 8; sym++) {
			pState.setTarget(sym, pState);
		}
		pState.setTarget(1, pState);
		DFAState altDst = new DFAState(pAtn.decisionToDFA[0], new ATNConfigSet());
		pState.setTarget(1, altDst);
		assertTrue(pState.isContextSensitive() && pState.isContextSymbol(1) && pState.contextSymbolAfterEdge(1)
			&& !pState.contextSymbolAfterEdge(-99) && pState.getTarget(1) == altDst);
	}

	@Test
	public void testEpsilonClosureAndReachComputationDirectSubclassAndSlowLoops() {
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicState[] bs = basics(b, 0, 5);
		action(r0, bs[0], 0, 0, false);
		pred(bs[0], bs[1], 0, 0, true);
		pred(bs[1], bs[2], 0, 1, false);
		precPred(bs[2], bs[3], 2);
		bs[3].addTransition(new EpsilonTransition(bs[4], 1));
		atom(bs[4], r0.stopState, 1);
		ATN atn = b.build();

		EpsilonClosure ec = new EpsilonClosure(new ParserATNSimulator(atn));
		ATNConfigSet configs = new ATNConfigSet();
		PredictionContext ctx = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, r0.stopState.stateNumber);
		closeState(ec, r0, ctx, configs, new ATNConfigSet(), true, true, null, 0, false);
		assertFalse(configs.isEmpty());
		closeState(ec, r0, ctx, configs, null, true, false, PredictionContextCache.UNCACHED, 1, true);
		closeState(ec, r0.stopState, PredictionContext.EMPTY_LOCAL, configs, null, false, true, PredictionContextCache.UNCACHED, 0, true);
		closeState(ec, r0.stopState, PredictionContext.EMPTY_FULL, configs, null, false, false, PredictionContextCache.UNCACHED, 0, false);

		AtnBuilder eb = AtnBuilder.parser(4);
		RuleStartState er0 = eb.precRule(0);
		StarLoopEntryState sle = eb.add(new StarLoopEntryState(), 0);
		sle.precedenceRuleDecision = true;
		BasicState[] es = basics(eb, 0, 7);
		eb.block(0);
		epsAll(sle, es[0], es[1]);
		atom(es[0], er0.stopState, 1);
		atom(es[1], er0.stopState, 2);
		call(es[2], er0, 0, es[1]).optimizedTailCall = true;
		call(es[3], er0, 0, er0.stopState);
		precPred(es[4], es[1], 2);
		atom(es[5], er0.stopState, Token.EOF);
		eps(es[6], er0.stopState);
		es[6].freezeOptimizedTransitions();
		assertTrue(es[6].noNonEpsilonOptimizedTransitions);
		ATN extraAtn = eb.build();

		ParserATNSimulator extraSim = new ParserATNSimulator(extraAtn);
		EpsilonClosure extraEc = new EpsilonClosure(extraSim);
		extraSim.tail_call_preserves_sll = false;
		for (ATNState st : new ATNState[] { sle, es[3], es[2] }) {
			closeState(extraEc, st, PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), null, true, false, PredictionContextCache.UNCACHED, 0, false);
		}
		closeState(extraEc, es[4], PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), null, true, true, PredictionContextCache.UNCACHED, 0, false);
		closeState(extraEc, es[5], PredictionContext.EMPTY_LOCAL, new ATNConfigSet(), null, true, false, PredictionContextCache.UNCACHED, 0, true);

		DFA extraDfa = extraAtn.decisionToDFA[0];
		assertNull(extraSim.computeReachSet(extraDfa,
			new SimulatorState(ParserRuleContext.emptyContext(),
				new DFAState(extraDfa, cfgs(cfg(es[6], 1, PredictionContext.EMPTY_LOCAL))), false, ParserRuleContext.emptyContext()),
			1, PredictionContextCache.UNCACHED));

		int[] hookCalls = new int[2];
		ATN pAtn = buildPredicatedParserATN();
		ParserATNSimulator subSim = new ParserATNSimulator(pAtn) {
			@Override
			protected void closure(ATNConfig c, ATNConfigSet cs, ATNConfigSet inter, Set<ATNConfig> cb,
								   boolean cp, boolean hmc, PredictionContextCache cache, int depth, boolean eof) {
				hookCalls[0]++;
				super.closure(c, cs, inter, cb, cp, hmc, cache, depth, eof);
			}

			@Override
			protected ATNState getReachableTarget(ATNConfig source, Transition trans, int ttype) {
				hookCalls[1]++;
				return super.getReachableTarget(source, trans, ttype);
			}
		};
		ATNConfigSet closed = new ATNConfigSet();
		subSim.closure(cfgs(cfg(pAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL)), closed, true, true, PredictionContextCache.UNCACHED, false);
		DFA pDfa = pAtn.decisionToDFA[0];
		assertTrue(subSim.computeReachSet(pDfa,
			new SimulatorState(ParserRuleContext.emptyContext(), new DFAState(pDfa, closed), false, ParserRuleContext.emptyContext()),
			2, PredictionContextCache.UNCACHED) != null && hookCalls[0] > 0 && hookCalls[1] > 0);

		AtnBuilder rcb = AtnBuilder.parser(4);
		RuleStartState rCaller = rcb.rule(0);
		RuleStartState rStart = rcb.rule(1);
		BasicState rCallerFollow = rcb.basic(0);
		BasicBlockStartState decState = rcb.block(1);
		BasicState[] rs = basics(rcb, 1, 6);
		callAtom(rCaller, rStart, rCallerFollow, rCaller.stopState, 4);
		eps(rStart, decState);
		epsAll(decState, rs[0], rs[2]);
		atom(rs[0], rStart.stopState, 1);
		eps(rs[1], rStart.stopState);
		eps(rs[2], rStart.stopState);
		atom(rs[2], rs[4], 1);
		range(rs[2], rs[4], 2, 3);
		notSet(rs[3], rStart.stopState, IntervalSet.of(2));
		atom(rs[4], rStart.stopState, 4);
		atom(rs[5], rs[4], Token.EOF);
		atom(rs[5], rStart.stopState, Token.EOF);
		eps(rStart.stopState, rCallerFollow);
		ATN rcAtn = finish(rcb);
		freezeAll(rcAtn);

		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext el = PredictionContext.EMPTY_LOCAL;
		ParserATNSimulator rcSim = new ParserATNSimulator(rcAtn);
		rcSim.optimize_unique_closure = false;
		ReachComputation rc = new ReachComputation(rcSim);
		DFA rcDfa = rcAtn.decisionToDFA[0];
		DFAState srcDfaState = new DFAState(rcDfa, cfgs(cfg(rs[0], 1, el), cfg(rs[1], 2, el), cfg(rs[2], 1, el), cfg(rs[3], 2, el)));
		rcDfa.s0full.set(srcDfaState);
		ParserRuleContext remCtx = new ParserRuleContext(ParserRuleContext.EMPTY, rCaller.stateNumber);
		rc.computeTargetState(rcDfa, srcDfaState, remCtx, 1, true, cache);
		rc.computeTargetState(rcDfa, srcDfaState, remCtx, 2, true, cache);
		rc.computeTargetState(rcDfa, srcDfaState, remCtx, 99, false, cache);

		assertNotNull(rc.stepTransientFullContext(
			cfgs(cfg(rStart.stopState, 1, el), cfg(rs[5], 2, el), cfg(rs[3], 3, el)),
			new ATNConfigSet(), new ATNConfigSet(), Token.EOF, cache, new EpsilonClosure(rcSim)));

		ParserATNSimulator subRcSim = new ParserATNSimulator(rcAtn) {
			@Override protected ATNState getReachableTarget(ATNConfig source, Transition trans, int ttype) { return super.getReachableTarget(source, trans, ttype); }
		};
		subRcSim.optimize_unique_closure = false;
		ReachComputation subRc = new ReachComputation(subRcSim);
		ATNConfig outerStopCfg = cfg(rStart.stopState, 2, el);
		outerStopCfg.setOuterContextDepth(1);
		DFAState stopDfaState = new DFAState(rcDfa, cfgs(cfg(rStart.stopState, 1, el), outerStopCfg, cfg(rs[0], 1, el)));
		subRc.computeTargetState(rcDfa, stopDfaState, null, 1, true, cache);
		subRc.computeTargetState(rcDfa, stopDfaState, null, 1, false, cache);
		subRc.computeTargetState(rcDfa, stopDfaState, null, Token.EOF, false, cache);
		rc.computeTargetState(rcDfa, stopDfaState, null, 1, true, cache);
		rc.unbind();

		AtnBuilder rc2b = AtnBuilder.parser(4);
		RuleStartState c0 = rc2b.rule(0);
		RuleStartState c1 = rc2b.rule(1);
		BasicState c0Follow = rc2b.basic(0);
		BasicState[] sa = basics(rc2b, 1, 2);
		BasicBlockStartState c1Dec = rc2b.block(1);
		callAtom(c0, c1, c0Follow, c0.stopState, 4);
		eps(c1, c1Dec);
		epsAll(c1Dec, sa[0], sa[1]);
		atom(sa[0], c1.stopState, 1);
		atom(sa[1], c1.stopState, 2);
		eps(c1.stopState, c0Follow);
		ATN rc2 = finish(rc2b);
		freezeAll(rc2);
		ParserATNSimulator sim2 = new ParserATNSimulator(rc2);
		sim2.optimize_unique_closure = false;
		DFA dfa2 = rc2.decisionToDFA[0];
		DFAState dfa2State = new DFAState(dfa2, cfgs(cfg(sa[0], 1, el), cfg(sa[1], 2, el)));
		dfa2.s0full.set(dfa2State);
		new ReachComputation(sim2).computeTargetState(dfa2, dfa2State, new ParserRuleContext(ParserRuleContext.EMPTY, c0.stateNumber), 2, true, cache);
	}

	@Test
	public void testWarmSllCursorlessPredicatesRepeatedEofAndLLModes() {
		ATN atn = buildPredicatedParserATN();
		boolean[] preds = new boolean[] { false, true };
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "A"), new CommonToken(2, "B"), new CommonToken(3, "C"), new CommonToken(Token.EOF, "<EOF>")
		)));
		ParserInterpreter parser = new ParserInterpreter("P.g4", vocabABC(), Collections.singletonList("r"), atn, ts) {
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return preds[predIndex]; }
		};
		parser.removeErrorListeners();
		ParserATNSimulator sim = parser.getInterpreter();
		sim.setPredictionMode(PredictionMode.SLL);
		ParserRuleContext empty = ParserRuleContext.emptyContext();

		assertTrue(sim.adaptivePredict(ts, 0, empty) == 2 && sim.adaptivePredict(ts, 0, empty) == 2
			&& sim.adaptivePredict(ts, 0, null) == 2 && predAlt(sim, ts, preds, true, false) == 1 && predAlt(sim, ts, preds, true, true) == 1);
		assertThrows(RuntimeException.class, () -> predAlt(sim, ts, preds, false, false));

		ts.seek(1);
		assertTrue(sim.adaptivePredict(ts, 0, empty) == 3 && ts.index() == 1
			&& sim.adaptivePredict(ts, 0, empty) == 3 && ts.index() == 1);

		CommonTokenStream hiddenTs = TestProfilingPredictionModeAndReach.channelStream(2, 0, 1, Token.HIDDEN_CHANNEL, 3, 0);
		assertTrue(sim.adaptivePredict(hiddenTs, 0, empty) == 3 && hiddenTs.index() == 0);

		for (PredictionMode mode : new PredictionMode[] { PredictionMode.LL, PredictionMode.LL_EXACT_AMBIG_DETECTION }) {
			sim.setPredictionMode(mode);
			assertTrue(predAlt(sim, ts, preds, true, false) == 1 && predAlt(sim, ts, preds, true, true) == 1);
		}
		assertThrows(RuntimeException.class, () -> predAlt(sim, ts, preds, false, false));

		DFA dfa = atn.decisionToDFA[0];
		DFAState errS0 = dfaState(dfa, 0, false, 0);
		DFAState eofLoop = dfaState(dfa, 699, false, 0);
		eofLoop.setTarget(Token.EOF, eofLoop);
		setTargets(errS0, new int[] { 1, Token.EOF }, ATNSimulator.ERROR, eofLoop);
		dfa.s0.set(errS0);
		sim.setPredictionMode(PredictionMode.SLL);
		assertThrows(RuntimeException.class, () -> seekPred(sim, ts, 0));
		assertFalse(assertThrows(RuntimeException.class, () -> seekPred(sim, ts, 3)) instanceof NullPointerException);
		errS0.setAcceptState(new AcceptStateInfo(3));
		assertTrue(seekPred(sim, ts, 0) == 3 && sim.adaptivePredict(ts, 0, empty, false) == 3);

		DFAState sPredConf = dfaState(dfa, 700, false, 1);
		sPredConf.configs.setConflictInfo(new ConflictInfo(new BitSet(), false));
		sPredConf.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.NONE, 1), ppSem(0, 1), ppSem(1, 2)
		};
		chainS0(dfa, false, 1, 701, 2, sPredConf);
		sim.setPredictionMode(PredictionMode.LL);
		for (boolean rep : new boolean[] { false, true }) {
			sim.reportAmbiguities = rep;
			assertTrue(predAlt(sim, ts, preds, true, false) == 1 && predAlt(sim, ts, preds, true, true) == 1);
		}

		DFAState sPredNoConf = dfaState(dfa, 702, false, 1);
		sPredNoConf.predicates = new DFAState.PredPrediction[] { ppSem(0, 1), ppSem(1, 2) };
		chainS0(dfa, false, 1, 703, 2, sPredNoConf);
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue(predAlt(sim, ts, preds, true, false) == 1 && predAlt(sim, ts, preds, true, true) == 1);
		assertThrows(RuntimeException.class, () -> predAlt(sim, ts, preds, false, false));
		sim.reportAmbiguities = false;

		atn.clearDFA();
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, predAlt(sim, ts, preds, true, false));
		atn.clearDFA();
		assertThrows(RuntimeException.class, () -> predAlt(sim, ts, preds, false, false));

		dfa.s0.set(dfaState(dfa, 0, true, 2));
		assertEquals(2, seekPred(sim, ts, 0));
		DFAState s0One = dfaState(dfa, 0, true, 0);
		DFAState roTarget = dfaState(dfa, 1, true, 3);
		s0One.setTarget(1, roTarget);
		dfa.s0.set(s0One);
		assertEquals(3, seekPred(sim, ts, 0));
		DFAState s0MutTarget = dfaState(dfa, 0, true, 0);
		s0MutTarget.setTarget(1, dfaState(dfa, 10, false, 3));
		dfa.s0.set(s0MutTarget);
		assertEquals(3, seekPred(sim, ts, 0));

		for (boolean optLl1 : new boolean[] { true, false }) {
			sim.optimize_ll1 = optLl1;
			atn.ll1Table = new ATN.Ll1Table(new byte[atn.maxTokenType + 1], atn.maxTokenType + 1, 1);
			dfa.s0.set(s0MutTarget);
			assertThrows(RuntimeException.class, () -> sim.adaptivePredict(bufferedStream(2, 3), 0, empty));
			dfa.s0.set(s0MutTarget);
			assertThrows(RuntimeException.class, () -> sim.adaptivePredict(primedStream(2, 3), 0, empty));
		}
		sim.optimize_ll1 = true;

		CommonTokenStream nonCtStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "A"), new CommonToken(2, "B") { }, new CommonToken(Token.EOF, "<EOF>"))));
		DFAState sMidWarm = chainS0(dfa, true, 1, 2, 2, roTarget);
		assertEquals(3, sim.adaptivePredict(nonCtStream, 0, empty));

		CommonTokenStream eofOnly = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "A"), new CommonToken(Token.EOF, "<EOF>"))));
		DFAState eofNonAcc = dfaState(dfa, 50, true, 0);
		eofNonAcc.setTarget(Token.EOF, eofNonAcc);
		sMidWarm.setTarget(Token.EOF, eofNonAcc);
		eofOnly.LT(1);
		assertThrows(RuntimeException.class, () -> sim.adaptivePredict(eofOnly, 0, empty));

		sim.optimize_ll1 = false;
		atn.clearDFA();
		assertTrue(predAlt(sim, ts, preds, true, false) == 1 && sim.adaptivePredict(bufferedStream(2, 3), 0, empty) == 3);

		DFAState sMidH = chainS0(dfa, true, 2, 601, 3, roTarget);
		for (int tokIdx : new int[] { 2, 99, 0, 2 }) {
			((CommonToken) hiddenTs.get(2)).setTokenIndex(tokIdx);
			assertEquals(3, seekPred(sim, hiddenTs, 0));
		}
		sMidH.setTarget(3, ATNSimulator.ERROR);
		assertThrows(RuntimeException.class, () -> seekPred(sim, hiddenTs, 0));

		DFAState sConf2 = dfaState(dfa, 603, false, 2);
		DFAState sMidAcc = chainS0(dfa, true, 1, 602, 2, sConf2);
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, seekPred(sim, ts, 0));
		DFAState.PredPrediction[] none2 = { new DFAState.PredPrediction(SemanticContext.NONE, 2) };
		sConf2.predicates = none2;
		assertEquals(2, seekPred(sim, ts, 0));
		DFAState roPred2 = dfaState(dfa, 604, true, 2);
		roPred2.predicates = none2;
		sMidAcc.setTarget(2, roPred2);
		assertEquals(2, seekPred(sim, ts, 0));
		sim.setPredictionMode(PredictionMode.LL);
		sim.optimize_ll1 = true;
	}

	@Test
	public void testComputeStartStateDepthAndATNDeserializerReadonlySets() {
		ATN atn = buildPredicatedParserATN();
		BasicState caller = new BasicState();
		BasicState follow = new BasicState();
		caller.ruleIndex = 0;
		follow.ruleIndex = 0;
		atn.addState(caller);
		atn.addState(follow);
		callAtom(caller, atn.ruleToStartState[0], follow, atn.ruleToStopState[0], 1);

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ParserRuleContext ctx = nestCtx(ParserRuleContext.emptyContext(), caller.stateNumber, 6);
		DFA dfa = atn.decisionToDFA[0];
		assertTrue(sim.computeStartState(dfa, ctx, true).useContext && !sim.computeStartState(dfa, ctx, false).useContext);

		AtnBuilder sb = AtnBuilder.parser(20);
		RuleStartState r0 = sb.rule(0);
		set(r0, r0.stopState, 1, 3, 5, 7);
		ATN roundTrip = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(sb.buildRaw(), Arrays.asList("r")));
		Transition rtTrans = roundTrip.ruleToStartState[0].transition(0);
		assertTrue(rtTrans instanceof SetTransition && ((SetTransition) rtTrans).set.isReadonly()
			&& ((SetTransition) rtTrans).set.contains(5) && !((SetTransition) rtTrans).set.contains(4));
	}
}
