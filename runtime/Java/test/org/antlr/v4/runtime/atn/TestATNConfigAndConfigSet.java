/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.NoSuchElementException;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.*;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link ATNConfig}, {@link ATNConfigSet},
 * {@link OrderedATNConfigSet}, {@link RetainedConfigSet},
 * {@link OpenTableBase} containers, {@link ConflictDetector},
 * {@link SemanticContext}, and {@link PredictionMode}.
 */
public class TestATNConfigAndConfigSet {

	private static void fill(ATNConfigSet set, int count) {
		for (int i = 0; i < count; i++) {
			set.add(localCfg(i + 1, 1));
		}
	}

	private static BitSet bits(int... values) {
		BitSet bs = new BitSet();
		for (int v : values) {
			bs.set(v);
		}
		return bs;
	}

	private static void assertHashCollisionUnequal(Object a, Object b) {
		int saved = (Integer) ReflectTestSupport.getField(b, "cachedHashCode");
		try {
			ReflectTestSupport.setField(b, "cachedHashCode", a.hashCode());
			assertFalse(a.equals(b));
		}
		finally {
			ReflectTestSupport.setField(b, "cachedHashCode", saved);
		}
	}

	@Test
	public void atnConfigCreateHashCachingTransformAppendAndContains() {
		BasicState s1 = state(1);
		BasicState s2 = state(2);
		ATNConfig c = fullCfg(s1, 1);
		assertTrue(c.getState() == s1 && c.getAlt() == 1 && c.getContext() == PredictionContext.EMPTY_FULL
			&& c.getSemanticContext() == SemanticContext.NONE && c.getLexerActionExecutor() == null
			&& !c.hasPassedThroughNonGreedyDecision() && !c.getReachesIntoOuterContext()
			&& c.getOuterContextDepth() == 0 && !c.isPrecedenceFilterSuppressed());

		// Cached hash stability, outer-context depth transitions + 0x7F saturation, suppression contract
		int h0 = c.hashCode();
		assertTrue(h0 != 0 && h0 == c.hashCode());
		c.setOuterContextDepth(1);
		int hOuter = c.hashCode();
		boolean reachedOuter = c.getReachesIntoOuterContext();
		c.setOuterContextDepth(3);
		int hOuter3 = c.hashCode();
		c.setOuterContextDepth(0x100);
		int satDepth = c.getOuterContextDepth();
		c.setOuterContextDepth(0);
		assertTrue(reachedOuter && h0 != hOuter && hOuter == hOuter3 && satDepth == 0x7F && h0 == c.hashCode());

		ATNConfig sup = fullCfg(s1, 1);
		sup.setPrecedenceFilterSuppressed(true);
		boolean supDiff = sup.isPrecedenceFilterSuppressed() && c.hashCode() == sup.hashCode() && !c.equals(sup);
		sup.setPrecedenceFilterSuppressed(false);
		c.setContext(PredictionContext.EMPTY_FULL);
		int hSameCtx = c.hashCode();
		PredictionContext child = PredictionContext.EMPTY_FULL.getChild(2);
		c.setContext(child);
		assertTrue(supDiff && c.equals(ATNConfig.create(s1, 1, child)) && hSameCtx == h0
			&& h0 != c.hashCode() && c.hashCode() == ATNConfig.create(s1, 1, child).hashCode()
			&& c.equals(c) && !c.equals(ATNConfig.create(s1, 2, child))
			&& !c.equals((ATNConfig) null) && !c.equals((Object) null) && !c.equals("x")
			&& c.toString() != null && c.toString(null, true) != null
			&& c.toString(null, true, false) != null && c.toDotString() != null);
		ATNConfig nullCtxCfg = new ATNConfig(s1, 1, child);
		ReflectTestSupport.setField(nullCtxCfg, "context", null);
		BasicState zeroSt = state(stateNumberForZeroHash(
			0, 0, PredictionContext.EMPTY_FULL.hashCode(), SemanticContext.NONE.hashCode(), 0, 0));
		assertTrue(nullCtxCfg.toString() != null && fullCfg(zeroSt, 0).hashCode() == 1);

		// SemanticContext + LexerActionExecutor + transform + clone + action transform guard
		SemanticContext.Predicate pred = new SemanticContext.Predicate(0, 1, false);
		LexerActionExecutor exec = LexerActionExecutor.append(null, LexerSkipAction.INSTANCE);
		ATNConfig withPred = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL, pred);
		assertTrue(!fullCfg(s1, 1).equals(withPred) && withPred.hashCode() == withPred.hashCode());
		ATNConfig withAction = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL, SemanticContext.NONE, exec);
		ATNConfig both = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL, pred, exec);
		assertTrue(withAction.getLexerActionExecutor() == exec && both.getSemanticContext().equals(pred) && both.getLexerActionExecutor() == exec);
		assertThrows(UnsupportedOperationException.class, () -> both.transform(s1, SemanticContext.NONE, false));

		ATNConfig t1 = withPred.transform(s2, false);
		int t1Hash = t1.hashCode();
		withPred.setOuterContextDepth(1);
		assertTrue(t1.getState() == s2 && t1.getSemanticContext().equals(pred) && t1.hashCode() == t1Hash);
		assertEquals(2, ((SemanticContext.Predicate) withPred.transform(s2, new SemanticContext.Predicate(0, 2, false), false)
			.getSemanticContext()).predIndex);
		assertEquals(9, withPred.transform(s2, PredictionContext.EMPTY_FULL.getChild(9), false).getContext().getReturnState(0));
		assertNotNull(withAction.transform(s2, LexerActionExecutor.append(null, LexerMoreAction.INSTANCE), false).getLexerActionExecutor());
		assertSame(s1, both.clone().getState());
		DecisionState nonGreedy = new BasicBlockStartState();
		nonGreedy.stateNumber = 9;
		nonGreedy.nonGreedy = true;
		assertTrue(withPred.transform(nonGreedy, true).hasPassedThroughNonGreedyDecision());

		// appendContext, multi-context ArrayPredictionContext toString, and contains (incl. stack growth sp+2 > 16)
		assertEquals(3, fullCfg(s1, 1).appendContext(3, new PredictionContextCache()).getContext().getReturnState(0));
		ArrayPredictionContext dag = new ArrayPredictionContext(new PredictionContext[] { child, child }, new int[] { 5, 6 });
		ATNConfig dagCfg = new ATNConfig(s1, 1, dag);
		assertTrue(dagCfg.toString(null, true) != null && dagCfg.appendContext(7, new PredictionContextCache()) != null);

		ATNConfig small = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL.getChild(1));
		ATNConfig superCfg = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL.getChild(1).getChild(2));
		PredictionContext wide = PredictionContext.join(PredictionContext.EMPTY_FULL.getChild(1), PredictionContext.EMPTY_FULL.getChild(2));
		ATNConfig empty = fullCfg(s1, 1);
		assertTrue(superCfg.contains(superCfg)
			&& ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL.getChild(4).addEmptyContext()).contains(empty));
		assertFalse(small.contains(superCfg) || small.contains(fullCfg(s1, 2))
			|| small.contains(ATNConfig.create(s1, 1, wide)) || small.contains(empty));

		PredictionContext[] subL = new PredictionContext[10];
		PredictionContext[] subR = new PredictionContext[10];
		int[] subRs = new int[10];
		for (int i = 0; i < 10; i++) {
			subRs[i] = 100 + i;
			subL[i] = sc(PredictionContext.EMPTY_FULL, i + 1);
			subR[i] = sc(PredictionContext.EMPTY_FULL, i + 1);
		}
		ArrayPredictionContext topL = new ArrayPredictionContext(
			new PredictionContext[] { new ArrayPredictionContext(subL, subRs), new ArrayPredictionContext(subL.clone(), subRs.clone()) },
			new int[] { 1, 2 });
		ArrayPredictionContext topR = new ArrayPredictionContext(
			new PredictionContext[] { new ArrayPredictionContext(subR, subRs), new ArrayPredictionContext(subR.clone(), subRs.clone()) },
			new int[] { 1, 2 });
		assertTrue(new ATNConfig(s1, 1, topL).contains(new ATNConfig(s1, 1, topR)));
	}

	@Test
	public void atnConfigSetCoreMergeRemoveCloneIteratorAndSlots() {
		assertTrue(new ATNConfigSet().isEmpty() && new ATNConfigSet(0).isEmpty()
			&& !new ATNConfigSet(32).isReadOnly() && new ATNConfigSet(-1).isEmpty());
		ATNConfigSet growing = new ATNConfigSet(1);
		fill(growing, 64);
		assertTrue(growing.size() == 64 && growing.clone(false).size() == 64);

		ATNConfigSet grid = new ATNConfigSet(8);
		for (int s = 0; s < 8; s++) {
			for (int a = 1; a <= 4; a++) {
				assertTrue(grid.add(localCfg(s, a)));
			}
		}
		assertEquals(32, grid.size());

		PredictionContextCache cache = new PredictionContextCache();
		BasicState s0 = state(0);
		BasicState s1 = state(1);
		PredictionContext c1 = cache.getChild(PredictionContext.EMPTY_LOCAL, 1);
		PredictionContext c2 = cache.getChild(PredictionContext.EMPTY_LOCAL, 2);
		ATNConfigSet zeroKeySet = new ATNConfigSet(4);
		ATNConfig z1 = ATNConfig.create(s0, 0, c1);
		ATNConfig z2 = ATNConfig.create(s0, 0, c2);
		assertTrue(zeroKeySet.add(z1, cache) && zeroKeySet.add(z2, cache)
			&& zeroKeySet.size() == 1 && zeroKeySet.get(0).getContext().size() == 2
			&& zeroKeySet.contains(z1) && zeroKeySet.contains(z2));

		ATNConfigSet set = new ATNConfigSet();
		assertTrue(set.getUniqueAlt() == ATN.INVALID_ALT_NUMBER && set.getConflictInfo() == null
			&& set.getConflictingAlts() == null && !set.isExactConflict());
		ATNConfig a1 = fullCfg(s1, 1);
		assertTrue(set.add(a1) && !set.add(a1) && set.getUniqueAlt() == 1 && set.contains(a1) && !set.contains("x"));
		assertTrue(set.containsAll(Collections.singletonList(a1)) && !set.containsAll(Arrays.asList(a1, "x"))
			&& !set.containsAll(Collections.singleton(localCfg(9, 1))));
		assertTrue(set.get(0) == a1 && set.getStates().contains(s1) && set.toString(true) != null);
		assertArrayEquals(new Object[] { a1 }, set.toArray());
		assertArrayEquals(new ATNConfig[] { a1 }, set.toArray(new ATNConfig[0]));
		assertTrue(set.add(fullCfg(s1, 2)) && set.getUniqueAlt() == ATN.INVALID_ALT_NUMBER
			&& set.getRepresentedAlternatives().get(1) && set.getRepresentedAlternatives().get(2));

		BitSet confAlts = bits(1, 2);
		ConflictInfo ci = new ConflictInfo(confAlts, true);
		set.setConflictInfo(ci);
		assertTrue(set.getConflictInfo() == ci && set.isExactConflict()
			&& confAlts.equals(set.getConflictingAlts()) && confAlts.equals(set.getRepresentedAlternatives()));
		set.markExplicitSemanticContext();
		assertTrue(set.hasSemanticContext());
		set.clearExplicitSemanticContext();
		assertFalse(set.hasSemanticContext());
		set.setOutermostConfigSet(true);
		set.setOutermostConfigSet(true);
		assertTrue(set.isOutermostConfigSet());
		assertThrows(IllegalStateException.class, () -> set.setOutermostConfigSet(false));

		// Default Predicate != NONE, equal non-identical semCtx, unmerged overflow, clones, removes
		SemanticContext.Predicate defPred = new SemanticContext.Predicate();
		assertFalse(SemanticContext.NONE.equals(defPred) || defPred.equals(SemanticContext.NONE));
		ATNConfigSet defPredSet = new ATNConfigSet(4);
		assertTrue(defPredSet.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL, defPred)) && defPredSet.hasSemanticContext());

		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p0Dup = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		ATNConfigSet semOver = new ATNConfigSet();
		ATNConfig cs0 = ATNConfig.create(s0, 1, c1, p0);
		ATNConfig cs1 = ATNConfig.create(s0, 1, c1, p1);
		semOver.add(cs0, null);
		semOver.add(ATNConfig.create(s0, 1, c2, p0Dup), null);
		semOver.add(cs1, null);
		semOver.add(ATNConfig.create(s0, 1, c1, p2), null);
		assertTrue(semOver.size() == 3 && semOver.contains(cs1) && semOver.clone(false).size() == 3);
		assertFalse(semOver.contains(ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 99, false)))
			|| semOver.contains(new ATNConfig(s1, 2, c1)));

		ATNConfigSet roOver = semOver.clone(true);
		ATNConfigSet rwOver = roOver.clone(false);
		int rwPre = rwOver.size();
		ReflectTestSupport.setField(rwOver, "unmerged", null);
		rwOver.remove(0);
		assertTrue(new ATNConfigSet().clone(true).isEmpty() && roOver.contains(cs1)
			&& !roOver.contains(localCfg(99, 1)) && !roOver.contains("not-a-config")
			&& assertThrows(IllegalStateException.class, () -> roOver.add(cs0)) != null
			&& rwPre == 3 && rwOver.size() >= 1);

		ATNConfig base = fullCfg(s1, 1);
		ATNConfig sibling = ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL, p1);
		ATNConfigSet remOv = new ATNConfigSet();
		remOv.add(base);
		remOv.add(sibling);
		remOv.remove(1);
		boolean afterRem1 = remOv.size() == 1 && remOv.contains(base) && !remOv.contains(sibling);
		remOv.add(sibling);
		remOv.remove(0);
		ATNConfigSet orphan = new ATNConfigSet();
		orphan.add(localCfg(3, 1));
		((ConfigMergeTable) ReflectTestSupport.getField(orphan, "mergedConfigs")).clear();
		orphan.remove(0);
		assertTrue(afterRem1 && !remOv.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL, p1))
			&& remOv.add(ATNConfig.create(s1, 1, PredictionContext.EMPTY_FULL.getChild(3), p1))
			&& remOv.size() == 1 && orphan.size() == 0);

		// Equals, hashCode (zero->1 & null slot), scratchCapacity, toString sort, RuleStop clone, optimizeConfigs
		ATNConfigSet zeroHash = new ATNConfigSet(1);
		zeroHash.add(new ATNConfig(s0, 1, PredictionContext.EMPTY_LOCAL) {
			@Override public int hashCode() { return -6; }
		});
		assertTrue(zeroHash.hashCode() == 1 && zeroHash.hashCode() == 1);

		ATNConfigSet nullA = new ATNConfigSet();
		ATNConfigSet nullB = new ATNConfigSet();
		nullA.add(new ATNConfig(s0, 1, c1));
		nullB.add(new ATNConfig(s0, 1, c1));
		assertTrue(nullA.equals(nullB) && !nullA.equals(new ATNConfigSet()) && !nullA.equals(null) && !nullA.equals("x"));
		nullA.elementsArray()[0] = null;
		assertTrue(!nullA.equals(nullB) && nullA.hashCode() == nullA.hashCode());
		nullB.elementsArray()[0] = null;
		assertTrue(nullA.equals(nullB));

		assertTrue(ATNConfigSet.scratchCapacity(1 << 30) == Integer.MAX_VALUE - 8
			&& ATNConfigSet.scratchCapacity(0) == ATNConfigSet.SCRATCH_CAPACITY_FLOOR
			&& ATNConfigSet.scratchCapacity(32) == 64);
		ATNConfigSet sorted = new ATNConfigSet(64);
		sorted.add(localCfg(4, 1));
		sorted.add(localCfg(2, 1));
		assertTrue(sorted.toString().indexOf("2") < sorted.toString().indexOf("4"));
		ATNConfigSet trimmedRo = sorted.clone(true);
		assertTrue(sorted.hashCode() == trimmedRo.hashCode() && trimmedRo.hashCode() == trimmedRo.hashCode());

		RuleStopState plainStop = new RuleStopState();
		plainStop.stateNumber = 98;
		RuleStopState stopWithOut = new RuleStopState();
		stopWithOut.stateNumber = 99;
		eps(stopWithOut, s0);
		ATNConfigSet stopSet = new ATNConfigSet();
		stopSet.add(new ATNConfig(plainStop, 1, c1));
		stopSet.add(cfg(stopWithOut, 2));
		assertEquals(2, stopSet.clone(true).size());

		ATN pAtn = buildParserAB();
		ParserATNSimulator pSim = new ParserATNSimulator(pAtn);
		ATNConfigSet optSet = new ATNConfigSet();
		optSet.optimizeConfigs(pSim);
		optSet.add(ATNConfig.create(pAtn.states.get(0), 1, PredictionContext.EMPTY_FULL.getChild(1)));
		optSet.optimizeConfigs(pSim);
		optSet.optimizeConfigs(pSim);
		assertEquals(1, optSet.size());
		ATN lexAtn = buildLexerMatchA();
		ATNConfigSet lexCfg = new ATNConfigSet();
		lexCfg.add(new ATNConfig(lexAtn.states.get(0), 1, c1));
		lexCfg.optimizeConfigs(new LexerATNSimulator(lexAtn));

		// Iterator & unsupported Collection mutators
		ATNConfigSet itSet = new ATNConfigSet();
		itSet.addAll(Arrays.asList(localCfg(3, 1), localCfg(4, 2)));
		Iterator<ATNConfig> it = itSet.iterator();
		ATNConfig first = it.next();
		it.remove();
		assertTrue(first != null && itSet.size() == 1
			&& assertThrows(IllegalStateException.class, it::remove) != null
			&& it.next() != null && !it.hasNext()
			&& assertThrows(NoSuchElementException.class, it::next) != null);
		Iterator<ATNConfig> it2 = itSet.iterator();
		it2.next();
		itSet.clear();
		assertTrue(assertThrows(IllegalStateException.class, it2::remove) != null
			&& assertThrows(UnsupportedOperationException.class, () -> itSet.remove(a1)) != null
			&& assertThrows(UnsupportedOperationException.class, () -> itSet.retainAll(Collections.singletonList(a1))) != null
			&& assertThrows(UnsupportedOperationException.class, () -> itSet.removeAll(Collections.singletonList(a1))) != null);

		// addTransformedReturningSlot & addReturningSlot
		ATNConfigSet slotSet = new ATNConfigSet();
		ATNConfig tmpl1 = ATNConfig.create(s0, 1, c1, p0);
		ATNConfig slot1 = slotSet.addTransformedReturningSlot(s0, tmpl1, c1, null);
		ATNConfig oth1 = slotSet.addReturningSlot(ATNConfig.create(s1, 1, c1, p0), null);
		ATNConfig oth2 = slotSet.addReturningSlot(ATNConfig.create(s1, 1, c1, p1), cache);
		ATNConfig slot2 = slotSet.addTransformedReturningSlot(s0, ATNConfig.create(s0, 1, c1, p1), c1, cache);
		ATNConfig slot3 = slotSet.addTransformedReturningSlot(s0, ATNConfig.create(s0, 1, c1, p2), c1, cache);
		assertTrue(slot1 == slotSet.addTransformedReturningSlot(s0, tmpl1, c2, cache)
			&& slot1 == slotSet.addTransformedReturningSlot(s0, ATNConfig.create(s0, 1, c1, p0Dup), c1, cache)
			&& oth1 == slotSet.addReturningSlot(ATNConfig.create(s1, 1, c2, p0Dup), cache)
			&& oth2 == slotSet.addReturningSlot(ATNConfig.create(s1, 1, c2, new SemanticContext.Predicate(0, 1, false)), cache)
			&& slot2 == slotSet.addTransformedReturningSlot(s0, ATNConfig.create(s0, 1, c2, new SemanticContext.Predicate(0, 1, false)), c2, cache)
			&& slotSet.size() == 5 && slot3 != slot1 && slot3 != slot2);
	}

	@Test
	public void clearPoliciesOrderedSetAndRetainedConfigSet() {
		ATNConfigSet empty = new ATNConfigSet(8);
		empty.setOutermostConfigSet(true);
		ReflectTestSupport.setField(empty, "unmerged", new ArrayList<ATNConfig>());
		assertFalse(empty.hasUnmerged());
		empty.clear();
		empty.clear();
		ATNConfig outer = fullCfg(state(0), 2);
		outer.setOuterContextDepth(1);
		assertTrue(empty.add(outer) && empty.getDipsIntoOuterContext());
		empty.markExplicitSemanticContext();
		empty.setConflictInfo(new ConflictInfo(bits(1), true));
		empty.clear();
		assertTrue(!empty.isOutermostConfigSet() && !empty.hasSemanticContext()
			&& !empty.getDipsIntoOuterContext() && !empty.isExactConflict() && empty.getConflictInfo() == null);

		// Sparse clear after growth, dense-clear with usedCount >= 0 (usedCount*4 >= cap), unmerged siblings, FlipKeySet
		ConfigMergeTable probe = new ConfigMergeTable(4);
		for (int i = 0; i < 48; i++) {
			probe.indexInsert(probe.indexOfStateAlt(i + 1, 1), localCfg(i + 1, 1), null);
		}
		probe.clear();
		probe.indexInsert(probe.indexOfStateAlt(0, 0), localCfg(0, 0), null);
		assertTrue(probe.size() == 1 && ATNConfigSet.SPARSE_CLEAR_CAPACITY_FACTOR < probe.capacity());
		probe.clear();
		assertTrue(probe.isEmpty());

		ATNConfigSet sparse = new ATNConfigSet(4);
		fill(sparse, 48);
		sparse.clear();
		// usedCount == 32 >= 0 with capacity == 128 -> usedCount * 4 >= capacity (dense clear branch of canSparseClear)
		fill(sparse, 32);
		sparse.clear();
		ATNConfig zeroKey = localCfg(0, 0);
		BasicState shared = state(900);
		ATNConfig withNone = cfg(shared, 1);
		ATNConfig withPred = ATNConfig.create(shared, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.PrecedencePredicate(1));
		sparse.add(zeroKey);
		sparse.add(withNone);
		sparse.add(withPred);
		sparse.clear();
		assertTrue(sparse.isEmpty() && !sparse.contains(zeroKey) && !sparse.contains(withPred)
			&& sparse.add(withNone) && !sparse.contains(withPred));

		ATNConfigSet dense = new ATNConfigSet(16);
		fill(dense, 16);
		dense.clear();
		FlipKeySet flip = new FlipKeySet();
		flip.add(fullCfg(state(1), 1));
		flip.flip = true;
		flip.clear();
		assertTrue(dense.isEmpty() && !dense.contains(localCfg(1, 1)) && flip.isEmpty());

		// OrderedATNConfigSet: constructors, exact-equality merging, cached hash key, sparse clear, clones
		assertTrue(new OrderedATNConfigSet().isEmpty() && new OrderedATNConfigSet(0).isEmpty() && new OrderedATNConfigSet(-1).isEmpty());
		OrderedATNConfigSet ordered = new OrderedATNConfigSet(8);
		BasicState os = state(1);
		ATNConfig oc1 = fullCfg(os, 1);
		ATNConfig oc2 = fullCfg(os, 1);
		assertTrue(oc1.hashCode() == oc2.hashCode() && ordered.add(oc1) && !ordered.add(oc2) && ordered.get(0) == oc1
			&& ordered.add(ATNConfig.create(os, 1, PredictionContext.EMPTY_FULL.getChild(1)))
			&& ordered.add(fullCfg(os, 2)) && ordered.clone(false).size() == 3);
		OrderedATNConfigSet oRo = (OrderedATNConfigSet) ordered.clone(true);
		OrderedATNConfigSet oSparse = new OrderedATNConfigSet(4);
		fill(oSparse, 40);
		oSparse.clear();
		oSparse.add(localCfg(1, 1));
		oSparse.clear();
		assertTrue(oRo.isReadOnly() && oRo.clone(false).size() == 3 && oSparse.isEmpty());

		// RetainedConfigSet & LexerATNSimulator reach pool (with lexerActions == null)
		RetainedConfigSet retParser = new RetainedConfigSet(false);
		assertNull(retParser.buffer());
		retParser.release();
		ATNConfigSet rp1 = retParser.obtain(4);
		rp1.add(localCfg(1, 1));
		rp1.setOutermostConfigSet(true);
		retParser.release();
		ATNConfigSet rp2 = retParser.obtain(8);
		RetainedConfigSet retLex = new RetainedConfigSet(true);
		ATNConfigSet rl1 = retLex.obtain(4);
		fill(rl1, 32);
		retLex.release();
		assertTrue(rp1 == rp2 && !rp2.isOutermostConfigSet() && rp2.add(outer)
			&& rl1 instanceof OrderedATNConfigSet && rl1.isEmpty() && retLex.obtain(4) == rl1);
		retLex.release();

		AtnBuilder lb = AtnBuilder.lexer();
		TokensStartState ts = lb.mode("DEFAULT_MODE");
		for (int i = 0; i < 2; i++) {
			RuleStartState r = lb.lexerRule(i, i + 1);
			BasicState m = lb.basic(i);
			eps(ts, r);
			atom(r, m, 'a' + i);
			eps(m, r.stopState);
		}
		ATN tinyLex = lb.buildRaw();
		tinyLex.lexerActions = null;
		LexerATNSimulator lexSim = new LexerATNSimulator(tinyLex);
		assertEquals(1, lexSim.match(CharStreams.fromString("a"), Lexer.DEFAULT_MODE));
		ATNConfigSet reach = lexSim.retainedReachBuffer();
		assertTrue(reach != null && reach.isEmpty()
			&& lexSim.match(CharStreams.fromString("b"), Lexer.DEFAULT_MODE) == 2
			&& lexSim.retainedReachBuffer() == reach && reach.isEmpty());
	}

	@Test
	public void openTableContainersConflictDetectorSemanticContextAndPredictionMode() {
		assertEquals(OpenTableBase.MIN_CAPACITY, OpenTableBase.capacityFor(0, false, OpenTableBase.MAX_CAPACITY));
		assertEquals(OpenTableBase.MIN_CAPACITY, OpenTableBase.capacityFor(-5, true, OpenTableBase.MAX_CAPACITY));
		assertEquals(32, OpenTableBase.capacityFor(100, false, 32));
		assertEquals(OpenTableBase.MAX_CAPACITY, OpenTableBase.growCapacityOrThrow(
			OpenTableBase.MAX_CAPACITY, OpenTableBase.MAX_CAPACITY - 2, OpenTableBase.MAX_CAPACITY, "Test"));
		assertTrue(assertThrows(OutOfMemoryError.class, () -> OpenTableBase.growCapacityOrThrow(
			OpenTableBase.MAX_CAPACITY, OpenTableBase.MAX_CAPACITY - 1, OpenTableBase.MAX_CAPACITY, "Test"))
			.getMessage().contains("Test"));

		OpenLongHashSet lhsZero = new OpenLongHashSet();
		assertTrue(lhsZero.isEmpty() && lhsZero.add(0L) && !lhsZero.isEmpty());
		OpenLongHashSet lhsNonZero = new OpenLongHashSet();
		assertTrue(lhsNonZero.add(42L) && !lhsNonZero.isEmpty());
		assertFalse(new ConflictInfo(bits(1), true).equals(new ConflictInfo(bits(2), true)));

		// ConfigMergeTable: direct, stateNumber equality with distinct state ref, custom owner, dense shrink
		ConfigMergeTable cmt = new ConfigMergeTable(8);
		BasicState[] states = new BasicState[900];
		for (int i = 0; i < states.length; i++) {
			states[i] = state(i);
		}
		ATNConfig ca = cfg(states[1], 1);
		ATNConfig cb = cfg(states[2], 1);
		cmt.indexInsert(cmt.indexOfDirect(states[1], 1, 1), ca, null);
		cmt.indexReplace(cmt.indexOfDirect(states[1], 1, 1), ca);
		cmt.indexInsert(cmt.indexOfDirect(states[2], 2, 1), cb, null);
		assertTrue(cmt.indexOfDirect(state(2), 2, 1) >= 0);
		cmt.indexRemove(cmt.indexOfDirect(states[1], 1, 1), null);
		assertTrue(cmt.indexOfDirect(states[1], 1, 1) < 0 && cmt.indexGet(cmt.indexOfDirect(states[2], 2, 1)) == cb);

		OrderedATNConfigSet customOwner = new OrderedATNConfigSet();
		ConfigMergeTable customTbl = new ConfigMergeTable(8);
		long ck = customOwner.getKey(ca);
		customTbl.indexInsert(customTbl.indexOfCustom(ck, customOwner), ca, customOwner);
		assertSame(ca, customTbl.indexGet(customTbl.indexOfCustom(ck, customOwner)));
		customTbl.indexRemove(customTbl.indexOfCustom(ck, customOwner), customOwner);
		assertTrue(customTbl.isEmpty());

		cmt.clear();
		for (int i = 0; i < 900; i++) {
			cmt.indexInsert(cmt.indexOfDirect(states[i], i, 1), cfg(states[i], 1), null);
		}
		assertTrue(cmt.capacity() > 1024);
		cmt.clear();
		assertEquals(OpenTableBase.MIN_CAPACITY, cmt.capacity());

		// ClearableIntObjectHashMap, OpenAddressedHashSet, ContextIdentityMap
		ClearableIntObjectHashMap<String> imap = new ClearableIntObjectHashMap<String>();
		assertTrue(imap.put(0, "zero") == null && "zero".equals(imap.put(0, "zero2"))
			&& imap.containsKey(0) && "zero2".equals(imap.remove(0)) && !imap.containsKey(0) && imap.remove(999) == null);
		for (int i = 1; i <= 1000; i++) {
			imap.put(i, "v" + i);
		}
		assertEquals(1000, imap.size());
		imap.clear();

		OpenAddressedHashSet<Integer> oset = new OpenAddressedHashSet<Integer>(8);
		for (int i = 0; i < 1000; i++) {
			assertTrue(oset.add(i));
		}
		assertTrue(oset.remove(500) && !oset.remove(500));
		oset.clear();

		ContextIdentityMap cmap = new ContextIdentityMap(8);
		PredictionContext firstPc = sc(PredictionContext.EMPTY_FULL, 1);
		cmap.put(firstPc, firstPc);
		for (int i = 1; i < 700; i++) {
			PredictionContext pc = sc(PredictionContext.EMPTY_FULL, i + 1);
			cmap.put(pc, pc);
		}
		assertSame(firstPc, cmap.get(firstPc));
		cmap.clear();
		assertTrue(imap.isEmpty() && oset.isEmpty() && cmap.get(firstPc) == null);

		// SemanticContext & PredictionMode & ConflictDetector ensureTable reuse + growth
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p0Eq = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.PrecedencePredicate pr1 = new SemanticContext.PrecedencePredicate(1);
		SemanticContext.PrecedencePredicate pr3 = new SemanticContext.PrecedencePredicate(3);
		SemanticContext.PrecedencePredicate pr5 = new SemanticContext.PrecedencePredicate(5);
		assertTrue(p0.equals(SemanticContext.and(p0, p0Eq)) && p0.equals(SemanticContext.or(p0, p0Eq))
			&& SemanticContext.and(SemanticContext.and(p0, pr3), pr1).equals(SemanticContext.and(SemanticContext.and(p0, pr1), pr3))
			&& SemanticContext.or(SemanticContext.or(p0, pr1), pr5).equals(SemanticContext.or(SemanticContext.or(p0, pr5), pr1))
			&& SemanticContext.opHashCode(1, new SemanticContext[] { p0, null }) != 0);
		Class<?>[] cmpSig = new Class<?>[] { SemanticContext[].class, SemanticContext[].class };
		assertEquals(-1, ((Integer) ReflectTestSupport.invokeStatic(SemanticContext.class, "compareArrays", cmpSig,
			new SemanticContext[] { p0, p1 }, new SemanticContext[] { p0, p1, p2 })).intValue());
		assertEquals(0, ((Integer) ReflectTestSupport.invokeStatic(SemanticContext.class, "compareArrays", cmpSig,
			new SemanticContext[] { p0 }, new SemanticContext[] { p0 })).intValue());
		assertHashCollisionUnequal(SemanticContext.and(p0, p1), SemanticContext.and(p0, p2));
		assertHashCollisionUnequal(SemanticContext.or(p0, p1), SemanticContext.or(p0, p2));

		ATN atn = buildParserAorB();
		ATNState as0 = atn.states.get(0);
		ATNState as1 = atn.states.get(1);
		PredictionContext pc1 = sc(PredictionContext.EMPTY_FULL, 1);
		PredictionContext pc2 = sc(PredictionContext.EMPTY_FULL, 2);
		ATNConfigSet conflict = new ATNConfigSet();
		conflict.add(new ATNConfig(as0, 1, pc1));
		conflict.add(new ATNConfig(as0, 2, pc1));
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, conflict)
			&& PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.LL, conflict));
		conflict.add(new ATNConfig(as1, 1, pc1));
		assertFalse(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, conflict));

		ATNConfigSet sameSmall = new ATNConfigSet();
		sameSmall.add(new ATNConfig(as0, 1, pc1));
		sameSmall.add(new ATNConfig(as0, 1, pc2));
		ATNConfigSet sameLarge = new ATNConfigSet();
		ATNConfigSet bigConflict = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			BasicState st = state(200 + i);
			sameLarge.add(new ATNConfig(st, 1, pc1));
			sameLarge.add(new ATNConfig(st, 1, pc2));
			bigConflict.add(new ATNConfig(st, 1, pc1));
			bigConflict.add(new ATNConfig(st, 2, pc1));
		}
		ConflictDetector cd = new ConflictDetector();
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(sameSmall)
			&& PredictionMode.hasStateAssociatedWithOneAlt(sameLarge)
			&& cd.detect(conflict, null) != null
			&& cd.detect(conflict, null) != null
			&& cd.detect(bigConflict, null) != null);
	}

	@Test
	public void configSetClearUnmergedPruneShadowedStopsAndNonIdenticalSemMergeBranches() throws Exception {
		// 1. L595: add() with two distinct equal SemanticContext instances (ls != rs && equalsNonIdentical == true)
		//    and L757: mergeAndJoin with contextCache == null!
		ATN atn = buildParserAorB();
		ATNState s0 = atn.states.get(0);
		SemanticContext pA = new SemanticContext.Predicate(1, 2, false);
		SemanticContext pB = new SemanticContext.Predicate(1, 2, false); // distinct instance, equal value
		PredictionContext c1 = sc(PredictionContext.EMPTY_FULL, 10);
		PredictionContext c2 = sc(PredictionContext.EMPTY_FULL, 20);
		ATNConfigSet semSet = new ATNConfigSet();
		semSet.add(ATNConfig.create(s0, 1, c1, pA), null);
		semSet.add(ATNConfig.create(s0, 1, c2, pB), null); // hits L595 ls!=rs && equalsNonIdentical && L757 contextCache==null!
		assertEquals(1, semSet.size());

		// 2. L898: clear() when size == 0 while unmerged is non-empty, and when size == 0 while mergedConfigs is non-empty
		ATNConfigSet unmOnly = new ATNConfigSet();
		java.util.ArrayList<ATNConfig> unm = new java.util.ArrayList<ATNConfig>();
		unm.add(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL));
		ReflectTestSupport.setField(unmOnly, "unmerged", unm);
		unmOnly.clear();
		assertTrue(unm.isEmpty());

		ATNConfigSet mergedOnly = new ATNConfigSet();
		mergedOnly.add(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL));
		ReflectTestSupport.setField(mergedOnly, "size", Integer.valueOf(0));
		mergedOnly.clear();
		assertEquals(0, mergedOnly.size());

		// 3. L940, L958, L960: pruneShadowedLexerStops with stop state having epsilon transition (noNonEpsilon==true, optCount>0)
		//    and with non-empty context stop state after dropIdx!
		RuleStopState stopClean = new RuleStopState(); stopClean.stateNumber = 1;
		stopClean.freezeOptimizedTransitions();
		RuleStopState stopWithEps = new RuleStopState(); stopWithEps.stateNumber = 2;
		stopWithEps.addTransition(new EpsilonTransition(s0));
		stopWithEps.addOptimizedTransition(stopWithEps.transition(0));
		stopWithEps.freezeOptimizedTransitions();
		assertTrue(stopWithEps.noNonEpsilonOptimizedTransitions && stopWithEps.getNumberOfOptimizedTransitions() == 1);
		ATNConfigSet lexStops = new ATNConfigSet();
		lexStops.add(ATNConfig.create(stopWithEps, 1, PredictionContext.EMPTY_LOCAL)); // L940 optCount != 0
		lexStops.add(ATNConfig.create(stopClean, 2, PredictionContext.EMPTY_LOCAL));   // firstStop
		lexStops.add(ATNConfig.create(stopClean, 3, PredictionContext.EMPTY_LOCAL));   // dropIdx
		lexStops.add(ATNConfig.create(stopClean, 4, c1));                              // L958 !isEmpty() after dropIdx
		lexStops.add(ATNConfig.create(stopWithEps, 5, PredictionContext.EMPTY_LOCAL)); // L960 optCount != 0 after dropIdx
		lexStops.pruneShadowedLexerStops();
		assertEquals(4, lexStops.size());

		// 4. L1195 & L1206: unmerged non-empty in hashCode/equals/toString/clone paths via custom FlipKeySet
		FlipKeySet fk = new FlipKeySet();
		fk.add(ATNConfig.create(s0, 1, c1));
		fk.flip = true;
		fk.add(ATNConfig.create(s0, 1, c2)); // lands in unmerged
		fk.add(ATNConfig.create(s0, 2, c2));
		fk.optimizeConfigs(new ParserATNSimulator(atn));
		assertTrue(fk.size() >= 2);
	}

	@Test
	public void testAddTransformedEqualSemCtxNullCacheMergeAndUnmergedRemoveLoopExit() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		BasicState s0 = new BasicState(); s0.stateNumber = 0; atn.addState(s0);
		BasicState s1 = new BasicState(); s1.stateNumber = 1; atn.addState(s1);
		PredictionContext c1 = PredictionContext.EMPTY_LOCAL.getChild(10);
		PredictionContext c2 = PredictionContext.EMPTY_LOCAL.getChild(20);

		// 1. L595: addTransformed where ls != rs AND SemanticContext.equalsNonIdentical(ls, rs) == true!
		ATNConfigSet set = new ATNConfigSet();
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p1Equal = new SemanticContext.Predicate(0, 1, false);
		ATNConfig first = ATNConfig.create(s0, 1, c1, p1);
		set.add(first);
		ATNConfig tmplSameSem = ATNConfig.create(s1, 1, c2, p1Equal);
		assertTrue(set.addTransformed(s0, tmplSameSem, c2, new PredictionContextCache()));
		assertEquals(1, set.size());

		// 2. L757: mergeConfigContext with contextCache == null (uses PredictionContext.join(..., UNCACHED))
		ATNConfig existing = ATNConfig.create(s0, 1, c1);
		ATNConfig incoming = ATNConfig.create(s0, 1, c2);
		boolean unchanged = (Boolean) ReflectTestSupport.invoke(set, "mergeConfigContext",
			new Class<?>[] { ATNConfig.class, PredictionContext.class, PredictionContextCache.class, ATNConfig.class },
			incoming, c2, null, existing);
		assertFalse(unchanged);

		// 3. L1195: remove(config) where config is in mergedConfigs, unmerged != null,
		//    and unmerged holds ONLY a config with a DIFFERENT (state, alt) key -> loop finishes without replacement!
		ATNConfigSet rmSet = new ATNConfigSet();
		SemanticContext.Predicate pA = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate pB = new SemanticContext.Predicate(0, 3, false);
		ATNConfig k0Primary = ATNConfig.create(s0, 1, c1, pA);
		ATNConfig k1Primary = ATNConfig.create(s1, 1, c1, pA);
		ATNConfig k1Unmerged = ATNConfig.create(s1, 1, c1, pB); // forces unmerged != null with key (s1, 1) != (s0, 1)!
		rmSet.add(k0Primary);
		rmSet.add(k1Primary);
		rmSet.add(k1Unmerged);
		assertEquals(3, rmSet.size());
		java.util.Iterator<ATNConfig> rmIt = rmSet.iterator();
		assertEquals(k0Primary, rmIt.next());
		rmIt.remove(); // hits L1195 loop over unmerged (only k1Unmerged -> key mismatch) -> exits loop & indexRemove!
		assertEquals(2, rmSet.size());
		assertTrue(rmSet.contains(k1Primary) && rmSet.contains(k1Unmerged));
	}

	private static final class FlipKeySet extends ATNConfigSet {
		boolean flip;
		@Override protected long getKey(ATNConfig e) {
			long key = super.getKey(e);
			return flip ? key ^ 0x5L : key;
		}
	}

	private static int stateNumberForZeroHash(int alt, int outerFlag, int ctxHash, int semHash, int nonGreedy, int actHash) {
		int h = 0;
		h ^= h >>> 16;
		h *= 0x7ED1B41D;
		h ^= h >>> 13;
		h ^= h >>> 26;
		h *= 0xA5CB9243;
		h ^= h >>> 16;
		h ^= 28;
		for (int v : new int[] { actHash, nonGreedy, semHash, ctxHash, outerFlag, alt }) {
			h = Integer.rotateRight((h - 0xE6546B64) * 0xCCCCCCCD, 13)
				^ (Integer.rotateLeft(v * 0xCC9E2D51, 15) * 0x1B873593);
		}
		int mixed = Integer.rotateRight((h - 0xE6546B64) * 0xCCCCCCCD, 13);
		return Integer.rotateRight((mixed ^ 7) * 0x56ED309B, 15) * 0xDEE13BB1;
	}
}
