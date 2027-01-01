/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch.MaskCase;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch;
import org.antlr.v4.codegen.model.StarBlock.PrecCase;
import org.antlr.v4.codegen.model.StarBlock.PrecLl2Arm;
import org.antlr.v4.codegen.model.StarBlock.PrecMaskCase;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in ({@link Target#supportsBoundedLL2Dispatch()}) closed-world precedence
 * switch optimizer extending {@link JavaPrecedenceSwitchOptimizer} to
 * left-recursive operator loops with {@code > 24} operator tokens and/or
 * bounded {@code LA(1)} operator collisions resolvable by strictly positive
 * {@code LA(2)} dispatch (for example Java's {@code expression} rule with
 * {@code '.'}, {@code '>'}, and {@code '<'}).
 *
 * <p>Soundness guarantees:</p>
 * <ul>
 *   <li>Reuses {@link JavaPrecedenceSwitchOptimizer}'s exact closed-world
 *       eligibility, unambiguous prefix precedence
 *       ({@code inspectUnambiguousPrefixPrec}), and transitive external
 *       {@code FOLLOW} ({@code computeExternalFollow}) proofs.</li>
 *   <li>Encodes the complete closed-world operator table into a compact
 *       {@code private static final short[]} ({@code <= 512} entries):
 *       positive {@code (prec << 8) | altNum} for uniquely owned {@code LL(1)}
 *       operators, {@code 0} for proven non-operators, and {@code -1} for
 *       colliding operators.</li>
 *   <li>Dispatches colliding operators through a strictly positive {@code LA(2)}
 *       helper ({@code <= 300 B < 325 B FreqInlineSize}) with zero bare
 *       {@code else} / negative exclusion, falling back to
 *       {@code _syncPredict(_pstate, outerDecision) == continueAlt ? -1 : 0} on
 *       any ambiguous or invalid {@code LA(2)} token.</li>
 * </ul>
 */
final class BoundedLL2PrecedenceOptimizer {
	static final int MAX_TABLE_TOKEN_TYPE = 512;
	static final int MAX_ALT_COUNT = 255;
	static final int MAX_PRECEDENCE = 127;
	static final int MAX_COLLISION_TOKENS = 8;
	static final int MAX_LL2_HELPER_BYTES = 315;
	private static final int MAX_SMALL_INNER_TOKENS = BoundedLL2Optimizer.MAX_SMALL_INNER_ARM_TOKENS;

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

		int maxOpToken = unionFirst.getMaxElement();
		short[] table = new short[maxOpToken + 1];
		List<Interval> intervals = unionFirst.getIntervals();
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				int owner = JavaPrecedenceSwitchOptimizer.findUniqueOwnerAlt(altFirst, t);
				table[t] = owner >= 0 ? (short) ((altPrec[owner] << 8) | (owner + 1)) : (short) -1;
			}
		}

		BitSet allowedActionRules = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(g);
		List<PrecLl2Arm> ll2Arms = buildLl2Arms(
			factory, g, target, innerState, altFirst, altPrec, collisions, allowedActionRules);
		DirectPrecSwitch dps = new DirectPrecSwitch(
			star.decision, star.continueAlt, inner.stateNumber, inner.decision,
			Collections.<PrecCase>emptyList(), table, ll2Arms);
		star.directPrecSwitch = dps;
		function.directPrecSwitch = dps;
		star.alts = inner.alts;
	}

	static boolean hasOnlySyntheticEmptyActions(Rule rule) {
		if (rule == null || rule.actions == null || rule.actions.isEmpty()) {
			return true;
		}
		for (int i = 0, n = rule.actions.size(); i < n; i++) {
			ActionAST act = rule.actions.get(i);
			if (act == null || act.getType() != ANTLRParser.ACTION) {
				continue;
			}
			String txt = act.getText();
			if (txt == null || !"{}".equals(txt.trim())) {
				return false;
			}
		}
		return true;
	}

	private static List<PrecLl2Arm> buildLl2Arms(OutputModelFactory factory,
												 Grammar g,
												 Target target,
												 BlockStartState innerState,
												 IntervalSet[] altFirst,
												 int[] altPrec,
												 IntervalSet collisions,
												 BitSet allowedActionRules)
	{
		if (collisions.isNil()) {
			return Collections.emptyList();
		}
		List<PrecLl2Arm> arms = new ArrayList<PrecLl2Arm>(collisions.size());
		IntervalSet emittedColTokens = new IntervalSet();
		int helperEst = 30; // method preamble + switch overhead + fallback _syncPredict

		List<Interval> colIvs = collisions.getIntervals();
		for (int ci = 0, cn = colIvs.size(); ci < cn; ci++) {
			Interval iv = colIvs.get(ci);
			for (int t1 = iv.a; t1 <= iv.b; t1++) {
				String t1Name = target.getTokenTypeAsTargetLabel(g, t1);
				if (t1Name == null) {
					continue;
				}
				ArmBuild built = buildCollisionArm(
					factory, g, target, innerState, altFirst, altPrec, t1, t1Name, allowedActionRules);
				if (built == null) {
					continue;
				}
				IntervalSet nextColSet = new IntervalSet(emittedColTokens);
				nextColSet.add(t1);
				int switchEst = BoundedLL2Optimizer.estimateSwitchBytes(nextColSet);
				int prevSwitchEst = emittedColTokens.isNil() ? 0 : BoundedLL2Optimizer.estimateSwitchBytes(emittedColTokens);
				int candidateEst = helperEst + (switchEst - prevSwitchEst) + built.estBytes;
				if (candidateEst <= MAX_LL2_HELPER_BYTES) {
					arms.add(built.arm);
					emittedColTokens = nextColSet;
					helperEst = candidateEst;
				}
			}
		}
		return arms;
	}

	private static ArmBuild buildCollisionArm(OutputModelFactory factory,
											  Grammar g,
											  Target target,
											  BlockStartState innerState,
											  IntervalSet[] altFirst,
											  int[] altPrec,
											  int t1,
											  String t1Name,
											  BitSet allowedActionRules)
	{
		ATN atn = g.atn;
		int altCount = altFirst.length;
		List<Integer> collidingAlts = new ArrayList<Integer>(4);
		for (int a = 0; a < altCount; a++) {
			if (altFirst[a].contains(t1)) {
				collidingAlts.add(Integer.valueOf(a));
			}
		}
		if (collidingAlts.size() < 2) {
			return null;
		}

		IntervalSet[] look2 = new IntervalSet[collidingAlts.size()];
		IntervalSet seen2 = new IntervalSet();
		IntervalSet col2 = new IntervalSet();
		for (int i = 0, n = collidingAlts.size(); i < n; i++) {
			int a = collidingAlts.get(i).intValue();
			List<ATNState> afterT1 = collectAfterPrefixToken(atn, innerState.transition(a).target, t1);
			if (afterT1.isEmpty()) {
				return null;
			}
			IntervalSet altLook2 = new IntervalSet();
			for (int j = 0, m = afterT1.size(); j < m; j++) {
				IntervalSet stepLook = BoundedLL2Lookahead.computeLook(
					atn, afterT1.get(j), PredictionContext.EMPTY_LOCAL, 0, allowedActionRules);
				if (stepLook == null) {
					return null;
				}
				altLook2.addAll(stepLook);
			}
			if (altLook2.isNil()) {
				return null;
			}
			look2[i] = altLook2;
			col2.addAll(altLook2.and(seen2));
			seen2.addAll(altLook2);
		}

		List<PrecCase> innerCases = new ArrayList<PrecCase>(collidingAlts.size());
		List<PrecMaskCase> innerMasks = new ArrayList<PrecMaskCase>(1);
		IntervalSet smallUnion = new IntervalSet();
		int maskEst = 0;
		for (int i = 0, n = collidingAlts.size(); i < n; i++) {
			IntervalSet unique = look2[i].subtract(col2);
			unique.remove(Token.EOF);
			if (unique.isNil() || unique.getMinElement() <= 0) {
				continue;
			}
			int a = collidingAlts.get(i).intValue();
			int prec = altPrec[a];
			int altNum = a + 1;
			if (unique.size() <= MAX_SMALL_INNER_TOKENS) {
				String[] names = BoundedLL2Optimizer.toTokenNames(g, target, unique);
				if (names == null) {
					return null;
				}
				innerCases.add(new PrecCase(Arrays.asList(names), prec, altNum));
				smallUnion.addAll(unique);
			}
			else if (innerMasks.isEmpty() && factory != null) {
				MaskCase mc = BoundedLL2Optimizer.tryBuildMaskCase(factory, unique, altNum, "_la2");
				if (mc != null && !mc.includeEof) {
					innerMasks.add(new PrecMaskCase(mc.test, prec, altNum));
					maskEst += BoundedLL2Optimizer.estimateMaskCaseBytes(mc) + 8;
				}
			}
		}
		if (innerCases.isEmpty() && innerMasks.isEmpty()) {
			return null;
		}
		int smallEst;
		if (innerCases.isEmpty()) {
			smallEst = 0;
		}
		else if (innerCases.size() == 1 && innerCases.get(0).tokenNames.size() <= 2) {
			smallEst = innerCases.get(0).tokenNames.size() * 6 + 12;
		}
		else {
			smallEst = BoundedLL2Optimizer.estimateSwitchBytes(smallUnion) + innerCases.size() * 12;
		}
		int est = 10 + smallEst + maskEst;
		return new ArmBuild(new PrecLl2Arm(t1Name, innerCases, innerMasks), est);
	}

	private static List<ATNState> collectAfterPrefixToken(ATN atn, ATNState altStart, int tokenType) {
		BitSet visited = new BitSet(atn.states.size());
		IntegerStack stack = new IntegerStack(16);
		List<ATNState> matched = new ArrayList<ATNState>(4);
		visited.set(altStart.stateNumber);
		stack.push(altStart.stateNumber);
		while (!stack.isEmpty()) {
			ATNState s = atn.states.get(stack.pop());
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr.getClass() == EpsilonTransition.class || tr instanceof PrecedencePredicateTransition) {
					if (!visited.get(tr.target.stateNumber)) {
						visited.set(tr.target.stateNumber);
						stack.push(tr.target.stateNumber);
					}
				}
				else if (!tr.isEpsilon() && tr.matches(tokenType, Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType)) {
					matched.add(tr.target);
				}
			}
		}
		return matched;
	}

	private static final class ArmBuild {
		final PrecLl2Arm arm;
		final int estBytes;

		ArmBuild(PrecLl2Arm arm, int estBytes) {
			this.arm = arm;
			this.estBytes = estBytes;
		}
	}
}
