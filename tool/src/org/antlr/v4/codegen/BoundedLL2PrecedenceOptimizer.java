/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.BoundedLL2Optimizer.CollisionArmSpec;
import org.antlr.v4.codegen.BoundedLL2Optimizer.CollisionBuild;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch;
import org.antlr.v4.codegen.model.StarBlock.PrecCase;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in ({@link Target#supportsBoundedLL2Dispatch()}) closed-world precedence
 * table optimizer extending {@link JavaPrecedenceSwitchOptimizer} to
 * left-recursive operator loops with {@code > 24} operator tokens and/or
 * bounded {@code LA(1)} operator collisions.
 *
 * <p>Packs the closed-world operator table into a compact
 * {@code private static final short[]} ({@code <= 512} entries: positive
 * {@code (prec << 8) | altNum} for unique {@code LL(1)} operators, {@code 0}
 * for proven non-operators, and {@code -1} for colliding operators) and
 * delegates all {@code -1} collision-arm construction to the unified
 * {@link BoundedLL2Optimizer} + {@link BoundedLL2Lookahead} engine.</p>
 */
final class BoundedLL2PrecedenceOptimizer {
	static final int MAX_TABLE_TOKEN_TYPE = 512;
	static final int MAX_ALT_COUNT = 255;
	static final int MAX_PRECEDENCE = 127;
	static final int MAX_COLLISION_TOKENS = 8;
	static final int MAX_LL2_HELPER_BYTES = 315;

	private BoundedLL2PrecedenceOptimizer() {
	}

	static void optimize(LeftRecursiveRuleFunction function,
						 OutputModelFactory factory,
						 Grammar g,
						 Target target,
						 LL1Analyzer ll1)
	{
		if (function == null || function.directPrecSwitch != null
				|| g == null || g.atn == null || g.tool.force_atn
				|| g.getOptionString("superClass") != null
				|| function.code == null || function.code.size() != 1
				|| !(function.code.get(0) instanceof CodeBlockForOuterMostAlt)) {
			return;
		}
		CodeBlockForOuterMostAlt outerAlt = (CodeBlockForOuterMostAlt) function.code.get(0);
		StarBlock star = JavaPrecedenceSwitchOptimizer.findEligibleStar(outerAlt.ops, function.rule.index);
		if (star == null) {
			return;
		}
		StarLoopEntryState starState = (StarLoopEntryState) star.ast.atnState;
		AltBlock inner = JavaPrecedenceSwitchOptimizer.extractEligibleInnerAlt(star.alts.get(0));
		if (inner == null) {
			return;
		}
		BlockStartState innerState = (BlockStartState) inner.ast.atnState;
		if (!JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(
				starState.transition(0).target, innerState, g.atn)) {
			return;
		}
		int altCount = inner.alts.size();
		if (altCount < 2 || altCount > MAX_ALT_COUNT) {
			return;
		}

		IntervalSet[] altFirst = new IntervalSet[altCount];
		int[] altPrec = new int[altCount];
		IntervalSet unionFirst = new IntervalSet();
		IntervalSet collisions = new IntervalSet();
		for (int a = 0; a < altCount; a++) {
			ATNState altStart = innerState.transition(a).target;
			IntervalSet first = ll1.LOOK(altStart, PredictionContext.EMPTY_LOCAL);
			if (first.isNil() || first.contains(Token.EPSILON)
					|| first.getMinElement() <= 0 || first.getMaxElement() > MAX_TABLE_TOKEN_TYPE) {
				return;
			}
			int prec = JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(altStart, g.atn);
			if (prec <= 0 || prec > MAX_PRECEDENCE) {
				return;
			}
			altFirst[a] = first;
			altPrec[a] = prec;
			collisions.addAll(first.and(unionFirst));
			unionFirst.addAll(first);
		}
		if (unionFirst.size() < 2 || collisions.size() > MAX_COLLISION_TOKENS) {
			return;
		}

		IntervalSet externalFollow = JavaPrecedenceSwitchOptimizer.computeExternalFollow(
			g.atn, function.rule, starState, ll1);
		if (!unionFirst.and(externalFollow).isNil()) {
			return;
		}

		short[] table = buildOperatorTable(unionFirst, altFirst, altPrec);
		BitSet allowedActionRules = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(g);
		CollisionArmSpec armSpec = new CollisionArmSpec(factory, g, target, allowedActionRules, true);
		List<CollisionArm> ll2Arms = buildLl2Arms(armSpec, innerState, altFirst, altPrec, collisions);
		DirectPrecSwitch dps = new DirectPrecSwitch(
			star.decision, star.continueAlt, inner.stateNumber, inner.decision,
			Collections.<PrecCase>emptyList(), table, ll2Arms);
		star.directPrecSwitch = dps;
		function.directPrecSwitch = dps;
		star.alts = inner.alts;
	}

	private static short[] buildOperatorTable(IntervalSet unionFirst, IntervalSet[] altFirst, int[] altPrec) {
		short[] table = new short[unionFirst.getMaxElement() + 1];
		List<Interval> intervals = unionFirst.getIntervals();
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				int owner = JavaPrecedenceSwitchOptimizer.findUniqueOwnerAlt(altFirst, t);
				table[t] = owner >= 0 ? (short) ((altPrec[owner] << 8) | (owner + 1)) : (short) -1;
			}
		}
		return table;
	}

	private static List<CollisionArm> buildLl2Arms(CollisionArmSpec spec,
												   BlockStartState innerState,
												   IntervalSet[] altFirst,
												   int[] altPrec,
												   IntervalSet collisions)
	{
		if (collisions.isNil()) {
			return Collections.emptyList();
		}
		List<CollisionArm> arms = new ArrayList<CollisionArm>(collisions.size());
		IntervalSet emittedColTokens = new IntervalSet();
		int helperEst = 30; // method preamble + switch overhead + fallback _syncPredict

		List<Interval> colIvs = collisions.getIntervals();
		for (int ci = 0, cn = colIvs.size(); ci < cn; ci++) {
			Interval iv = colIvs.get(ci);
			for (int t1 = iv.a; t1 <= iv.b; t1++) {
				CollisionBuild built = buildCandidateArm(spec, innerState, altFirst, altPrec, t1);
				if (built == null) {
					continue;
				}
				int candidateEst = estimateHelperWithToken(emittedColTokens, t1, helperEst, built.estBytes);
				if (candidateEst <= MAX_LL2_HELPER_BYTES) {
					arms.add(built.arm);
					emittedColTokens.add(t1);
					helperEst = candidateEst;
				}
			}
		}
		return arms;
	}

	private static CollisionBuild buildCandidateArm(CollisionArmSpec spec,
													BlockStartState innerState,
													IntervalSet[] altFirst,
													int[] altPrec,
													int t1)
	{
		String t1Name = spec.target.getTokenTypeAsTargetLabel(spec.g, t1);
		if (t1Name == null) {
			return null;
		}
		return BoundedLL2Optimizer.buildPrecedenceCollisionArm(spec, innerState, altFirst, altPrec, t1, t1Name);
	}

	private static int estimateHelperWithToken(IntervalSet emittedColTokens, int t1, int helperEst, int armBytes) {
		IntervalSet nextColSet = new IntervalSet(emittedColTokens);
		nextColSet.add(t1);
		int switchEst = BoundedLL2Optimizer.estimateSwitchBytes(nextColSet);
		int prevSwitchEst = emittedColTokens.isNil() ? 0 : BoundedLL2Optimizer.estimateSwitchBytes(emittedColTokens);
		return helperEst + (switchEst - prevSwitchEst) + armBytes;
	}
}
