/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.BoundedLL2Lookahead.StepNode;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm;
import org.antlr.v4.codegen.model.DirectLL2Switch.DirectCase;
import org.antlr.v4.codegen.model.DirectLL2Switch.MaskCase;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.QuantifierAST;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Strictly bounded sparse strong-{@code SLL(2)} codegen optimizer
 * ({@link Target#supportsBoundedLL2Dispatch()}).
 *
 * <p>Rewrites eligible non-LL(1) {@link AltBlock}, {@link OptionalBlock}, and
 * greedy non-precedence {@link StarBlock} decisions into private
 * {@code int _ll2Predict_<D>(...)} helpers that dispatch non-colliding
 * {@code LA(1)} tokens directly and inspect {@code _input.LA(2)} lazily only
 * inside colliding non-EOF {@code case} arms. Supports compact positive
 * {@code _inMask} tests for asymmetric large disjoint lookahead sets and
 * residual {@code LA(2)} fallback to {@code _adaptivePredict(D)} (never using
 * bare {@code else} or negative exclusion so {@code NoViableAltException}
 * semantics remain 100% intact). Delegates ATN soundness checks to
 * {@link BoundedLL2Lookahead} and enforces HotSpot C2 {@code FreqInlineSize}
 * ({@code <= 325 B}) protection.</p>
 */
final class BoundedLL2Optimizer {
	static final int MAX_COLLISION_TOKENS = 8;
	static final int MAX_INNER_CASES = 24;
	static final int MAX_DIRECT_OUTER_CASES = 24;
	static final int FREQ_INLINE_SIZE = 325;
	static final int MAX_MASK_TERMS = 2;
	static final int MAX_SMALL_INNER_ARM_TOKENS = 4;
	static final int MIN_RESIDUAL_UNIQUE_NON_EOF = 4;
	static final int MAX_DIRECT_ONLY_COLLISIONS = 2;
	private static final int BITSET_WORD_SIZE = 64;

	private BoundedLL2Optimizer() {
	}

	/**
	 * Analyzes eligible {@link AltBlock}, {@link OptionalBlock}, and
	 * {@link StarBlock} choices in {@code rf} and attaches proven
	 * {@link DirectLL2Switch} helpers.
	 *
	 * @param rf post-optimizer rule output model
	 * @param factory active output-model factory
	 * @param g owning parser grammar
	 */
	static void optimize(RuleFunction rf, OutputModelFactory factory, Grammar g) {
		if (rf == null || rf.code == null || g == null || g.atn == null
				|| g.tool.force_atn || g.getOptionString("superClass") != null) {
			return;
		}
		List<Choice> candidates = new ArrayList<Choice>();
		collectCandidates(rf.code, g, candidates);
		if (candidates.isEmpty()) {
			return;
		}

		Target target = factory.getTarget();
		BitSet syntheticEmptyActionRules = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(g);
		int ruleEst = -1;
		Set<String> reserved = null;

		for (int i = 0, n = candidates.size(); i < n; i++) {
			Choice choice = candidates.get(i);
			DecisionState ds = g.atn.decisionToState.get(choice.decision);
			boolean allowSingleAltFastExit = choice instanceof StarBlock || choice instanceof OptionalBlock;
			AnalysisResult res = analyzeStrongSll2(
				factory, g, ds, target, syntheticEmptyActionRules, allowSingleAltFastExit);
			if (res == null || res.helperEst > FREQ_INLINE_SIZE) {
				continue;
			}
			if (ruleEst < 0) {
				ruleEst = RuleBytecodeEstimator.estimate(rf, g);
				if (ruleEst >= RuleBytecodeEstimator.APPROACHING_LIMIT) {
					return;
				}
			}
			if (reserved == null) {
				reserved = HugeRuleArmScanner.buildReservedNames(g);
			}
			String helperName = allocateHelperName(choice.decision, reserved, g);
			DirectLL2Switch spec = new DirectLL2Switch(
				factory, choice.decision, choice.stateNumber, helperName,
				res.directCases, res.directMaskCases, res.collisionArms, choice instanceof StarBlock);
			choice.directLl2 = spec;
			if (rf.directLl2Switches == null) {
				rf.directLl2Switches = new ArrayList<DirectLL2Switch>(2);
			}
			rf.directLl2Switches.add(spec);
		}
	}

	private static void collectCandidates(List<? extends SrcOp> ops, Grammar g, List<Choice> out) {
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof InlineOpGroup) {
				collectCandidates(((InlineOpGroup) op).ops, g, out);
			}
			else if (op instanceof CodeBlockForAlt) {
				collectCandidates(((CodeBlockForAlt) op).ops, g, out);
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (isStructuralCandidate(c, g)) {
					out.add(c);
				}
				if (c instanceof LL1AltBlock && ((LL1AltBlock) c).defaultArmAlt != null) {
					collectCandidates(((LL1AltBlock) c).defaultArmAlt.ops, g, out);
				}
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt alt = c.alts.get(a);
						if (alt != null) {
							collectCandidates(alt.ops, g, out);
						}
					}
				}
			}
		}
	}

	private static boolean isStructuralCandidate(Choice c, Grammar g) {
		Class<?> cls = c.getClass();
		if (cls != AltBlock.class && cls != OptionalBlock.class && cls != StarBlock.class) {
			return false;
		}
		if (c.label != null || (c.preamble != null && !c.preamble.isEmpty())
				|| c.alts == null || c.alts.isEmpty() || c.directLl2 != null) {
			return false;
		}
		if (c.ast instanceof QuantifierAST && !((QuantifierAST) c.ast).isGreedy()) {
			return false;
		}
		if (c.decision < 0 || c.decision >= g.atn.decisionToState.size()) {
			return false;
		}
		DecisionState ds = g.atn.decisionToState.get(c.decision);
		if (ds == null || ds.nonGreedy || ds.stateNumber != c.stateNumber) {
			return false;
		}
		if (cls == StarBlock.class) {
			StarBlock sb = (StarBlock) c;
			if (sb.getSingleTokenMatch() != null || sb.directPrecSwitch != null) {
				return false;
			}
			return ds instanceof StarLoopEntryState
				&& !((StarLoopEntryState) ds).precedenceRuleDecision
				&& ds.getNumberOfTransitions() == 2;
		}
		AltBlock ab = (AltBlock) c;
		if (ab.deferredRule != null || ab.deferredLeftRecRule != null) {
			return false;
		}
		if (cls == OptionalBlock.class && ((OptionalBlock) c).getSingleTokenMatch() != null) {
			return false;
		}
		if (!(ds instanceof BasicBlockStartState)) {
			return false;
		}
		int nAlts = ds.getNumberOfTransitions();
		if (cls == OptionalBlock.class) {
			return nAlts == c.alts.size() + 1
				&& ds.transition(nAlts - 1).target == ((BasicBlockStartState) ds).endState;
		}
		return nAlts == c.alts.size() && nAlts >= 2;
	}

	static AnalysisResult analyzeStrongSll2(Grammar g, DecisionState ds, Target target) {
		return analyzeStrongSll2(null, g, ds, target, BoundedLL2Lookahead.buildSyntheticEmptyActionRules(g), false);
	}

	static AnalysisResult analyzeStrongSll2(OutputModelFactory factory, Grammar g, DecisionState ds, Target target) {
		return analyzeStrongSll2(factory, g, ds, target, BoundedLL2Lookahead.buildSyntheticEmptyActionRules(g), false);
	}

	static AnalysisResult analyzeStrongSll2(OutputModelFactory factory,
											Grammar g,
											DecisionState ds,
											Target target,
											BitSet syntheticEmptyActionRules,
											boolean allowSingleAltFastExit)
	{
		ATN atn = g.atn;
		int nAlts = ds.getNumberOfTransitions();
		IntervalSet[] altFirst = new IntervalSet[nAlts];
		IntervalSet seen = new IntervalSet();
		IntervalSet collisions = new IntervalSet();

		for (int a = 0; a < nAlts; a++) {
			IntervalSet look = BoundedLL2Lookahead.computeLook(
				atn, ds.transition(a).target, PredictionContext.EMPTY_LOCAL, 0, syntheticEmptyActionRules);
			if (look == null || look.isNil()) {
				return null;
			}
			altFirst[a] = look;
			collisions.addAll(look.and(seen));
			seen.addAll(look);
		}
		if (collisions.isNil() || collisions.size() > MAX_COLLISION_TOKENS || collisions.contains(Token.EOF)) {
			return null;
		}

		CollisionArmSpec armSpec = new CollisionArmSpec(factory, g, target, syntheticEmptyActionRules, false);
		List<CollisionArm> collisionArms = new ArrayList<CollisionArm>(collisions.size());
		IntervalSet emittedColTokens = new IntervalSet();
		int totalInnerLabels = 0;
		int innerSwitchEst = 0;
		List<Interval> colIvs = collisions.getIntervals();
		for (int ci = 0, cn = colIvs.size(); ci < cn; ci++) {
			Interval iv = colIvs.get(ci);
			for (int t1 = iv.a; t1 <= iv.b; t1++) {
				if (t1 <= 0) {
					return null;
				}
				String t1Name = target.getTokenTypeAsTargetLabel(g, t1);
				if (t1Name == null) {
					return null;
				}
				CollisionBuild built = buildCollisionArm(
					armSpec, ds, altFirst, t1, t1Name, totalInnerLabels);
				if (built == null) {
					return null;
				}
				if (built.arm != null) {
					collisionArms.add(built.arm);
					emittedColTokens.add(t1);
					totalInnerLabels += built.addedLabels;
					innerSwitchEst += built.estBytes;
				}
			}
		}

		// Select non-colliding LA(1) arms fitting label and FreqInlineSize caps.
		List<AltTokens> directPool = new ArrayList<AltTokens>();
		for (int a = 0; a < nAlts; a++) {
			IntervalSet unique = altFirst[a].subtract(collisions);
			if (!unique.isNil() && hasValidTokens(unique)) {
				directPool.add(new AltTokens(a + 1, unique));
			}
		}
		Collections.sort(directPool, new Comparator<AltTokens>() {
			@Override
			public int compare(AltTokens x, AltTokens y) {
				int cmp = Integer.compare(x.tokens.size(), y.tokens.size());
				return cmp != 0 ? cmp : Integer.compare(x.altNum, y.altNum);
			}
		});

		List<AltTokens> chosen = new ArrayList<AltTokens>();
		List<MaskCase> directMaskCases = new ArrayList<MaskCase>(1);
		IntervalSet outerTokens = new IntervalSet(emittedColTokens);
		int directLabels = 0;
		int directMaskEst = 0;
		int directNonEofCount = 0;
		for (int i = 0, n = directPool.size(); i < n; i++) {
			AltTokens at = directPool.get(i);
			if (directLabels + at.tokens.size() <= MAX_DIRECT_OUTER_CASES) {
				IntervalSet trialOuter = new IntervalSet(outerTokens);
				trialOuter.addAll(at.tokens);
				int trialEst = 36 + estimateSwitchBytes(trialOuter) + (chosen.size() + 1) * 3
					+ innerSwitchEst + directMaskEst;
				if (trialEst <= FREQ_INLINE_SIZE) {
					chosen.add(at);
					outerTokens = trialOuter;
					directLabels += at.tokens.size();
					directNonEofCount += countNonEof(at.tokens);
					continue;
				}
			}
			// Fallback to compact positive _inMask arm for a large unique LA(1) set (e.g., FOLLOW \ {col}).
			if (factory != null && directMaskCases.isEmpty() && at.tokens.size() > MAX_SMALL_INNER_ARM_TOKENS) {
				MaskCase mc = tryBuildMaskCase(factory, at.tokens, at.altNum, "_la");
				if (mc != null) {
					int mcEst = estimateMaskCaseBytes(mc);
					int baseOuter = outerTokens.isNil() ? 0 : estimateSwitchBytes(outerTokens);
					int trialEst = 38 + baseOuter + chosen.size() * 3 + innerSwitchEst + directMaskEst + mcEst;
					if (trialEst <= FREQ_INLINE_SIZE) {
						directMaskCases.add(mc);
						directMaskEst += mcEst;
						directNonEofCount += countNonEof(at.tokens);
					}
				}
			}
		}

		// Direct-only partial-LL(1) fast switch requires either >= 2 resolved alts with small collisions,
		// or a 2-alt greedy StarBlock/OptionalBlock strictly positive 1-alt fast-exit with 1 non-EOF collision.
		if (collisionArms.isEmpty()) {
			int distinctDirectAlts = chosen.size() + directMaskCases.size();
			boolean validTwoAltFastExit = allowSingleAltFastExit
				&& nAlts == 2
				&& collisions.size() == 1
				&& distinctDirectAlts == 1
				&& ((!directMaskCases.isEmpty() && chosen.isEmpty() && directNonEofCount >= 2)
					|| (directMaskCases.isEmpty() && chosen.size() == 1
						&& chosen.get(0).altNum == 2 && directNonEofCount >= 1));
			if (!validTwoAltFastExit
					&& (collisions.size() > MAX_DIRECT_ONLY_COLLISIONS
						|| distinctDirectAlts < 2
						|| directNonEofCount < 2)) {
				return null;
			}
		}

		Collections.sort(chosen, new Comparator<AltTokens>() {
			@Override
			public int compare(AltTokens x, AltTokens y) {
				return Integer.compare(x.altNum, y.altNum);
			}
		});

		List<DirectCase> directCases = new ArrayList<DirectCase>(chosen.size());
		for (int i = 0, n = chosen.size(); i < n; i++) {
			AltTokens at = chosen.get(i);
			String[] tokNames = toTokenNames(g, target, at.tokens);
			if (tokNames != null) {
				directCases.add(new DirectCase(tokNames, at.altNum));
			}
		}
		int outerEst = (collisionArms.isEmpty()
				&& directCases.size() == 1 && directCases.get(0).tokenNames.length <= 2)
			? (directCases.get(0).tokenNames.length * 6 + 4)
			: (outerTokens.isNil() ? 0 : estimateSwitchBytes(outerTokens) + directCases.size() * 3);
		int helperEst = (directMaskCases.isEmpty() ? 36 : 38) + outerEst + innerSwitchEst + directMaskEst;
		return new AnalysisResult(directCases, directMaskCases, collisionArms, helperEst);
	}

	/**
	 * Builds a positive-match {@link CollisionArm} for colliding {@code t1}.
	 * Returns {@code null} on fatal soundness/cap failure (aborts decision),
	 * or a {@link CollisionBuild} with {@code arm == null} when {@code t1} is
	 * pure {@code k > 2} ambiguous and cleanly falls through to
	 * {@code _adaptivePredict(D)}.
	 */
	private static CollisionBuild buildCollisionArm(CollisionArmSpec spec,
													DecisionState ds,
													IntervalSet[] altFirst,
													int t1,
													String t1Name,
													int existingInnerLabels)
	{
		CompetingLa2 comp = collectCompetingLa2(spec, ds, altFirst, null, t1);
		if (comp == null) {
			return null;
		}

		// Fast path: 100% disjoint LA(2) fitting explicit case cap (exact legacy behavior).
		if (comp.collidingLa2.isNil()) {
			int totalTokens = comp.seenLa2.size();
			if (existingInnerLabels + totalTokens <= MAX_INNER_CASES) {
				List<DirectCase> innerCases = new ArrayList<DirectCase>(comp.competing.size());
				for (int i = 0, n = comp.competing.size(); i < n; i++) {
					AltTokens ct = comp.competing.get(i);
					String[] tokNames = toTokenNames(spec.g, spec.target, ct.tokens);
					if (tokNames == null) {
						return null;
					}
					innerCases.add(new DirectCase(tokNames, ct.altNum));
				}
				int est = 14 + estimateSwitchBytes(comp.seenLa2) + innerCases.size() * 3;
				return new CollisionBuild(new CollisionArm(t1Name, innerCases), totalTokens, est);
			}
			// Asymmetric positive _inMask lowering (e.g., JavaParser.statement Identifier: COLON vs statementExpression).
			return buildMaskAssistedArm(spec, t1Name, comp.competing, existingInnerLabels, false);
		}

		// Residual k > 2 collision on LA(2): extract strictly positive disjoint LA(2) subsets.
		List<AltTokens> uniqueCompeting = new ArrayList<AltTokens>(comp.competing.size());
		int resolvedNonEof = 0;
		for (int i = 0, n = comp.competing.size(); i < n; i++) {
			AltTokens ct = comp.competing.get(i);
			IntervalSet uniq = ct.tokens.subtract(comp.collidingLa2);
			if (!uniq.isNil()) {
				uniqueCompeting.add(new AltTokens(ct.altNum, ct.prec, uniq));
				resolvedNonEof += countNonEof(uniq);
			}
		}
		if (resolvedNonEof < MIN_RESIDUAL_UNIQUE_NON_EOF) {
			// Pure k > 2 collision (e.g., Groovy statement '{' or postfix '('): leave for _adaptivePredict(D).
			return CollisionBuild.SKIP;
		}
		return buildMaskAssistedArm(spec, t1Name, uniqueCompeting, existingInnerLabels, true);
	}

	/**
	 * Builds a strictly positive precedence-guarded {@link CollisionArm} for a
	 * {@code -1} slot in {@link BoundedLL2PrecedenceOptimizer}, reusing the
	 * shared {@link BoundedLL2Lookahead} engine and {@link #buildMaskAssistedArm}.
	 */
	static CollisionBuild buildPrecedenceCollisionArm(CollisionArmSpec spec,
													  DecisionState innerState,
													  IntervalSet[] altFirst,
													  int[] altPrec,
													  int t1,
													  String t1Name)
	{
		CompetingLa2 comp = collectCompetingLa2(spec, innerState, altFirst, altPrec, t1);
		if (comp == null) {
			return null;
		}
		List<AltTokens> uniqueArms = new ArrayList<AltTokens>(comp.competing.size());
		for (int i = 0, n = comp.competing.size(); i < n; i++) {
			AltTokens ct = comp.competing.get(i);
			IntervalSet unique = ct.tokens.subtract(comp.collidingLa2);
			unique.remove(Token.EOF);
			if (!unique.isNil() && unique.getMinElement() > 0) {
				uniqueArms.add(new AltTokens(ct.altNum, ct.prec, unique));
			}
		}
		if (uniqueArms.isEmpty()) {
			return null;
		}
		CollisionBuild built = buildMaskAssistedArm(spec, t1Name, uniqueArms, 0, true);
		return built != null && built.arm != null ? built : null;
	}

	private static CompetingLa2 collectCompetingLa2(CollisionArmSpec spec,
													DecisionState ds,
													IntervalSet[] altFirst,
													int[] altPrec,
													int t1)
	{
		int nAlts = altFirst.length;
		List<AltTokens> competing = new ArrayList<AltTokens>(4);
		IntervalSet seenLa2 = new IntervalSet();
		IntervalSet collidingLa2 = new IntervalSet();
		for (int a = 0; a < nAlts; a++) {
			if (!altFirst[a].contains(t1)) {
				continue;
			}
			IntervalSet altLa2 = collectAltLa2(spec, ds.transition(a).target, t1);
			if (altLa2 == null) {
				return null;
			}
			collidingLa2.addAll(altLa2.and(seenLa2));
			seenLa2.addAll(altLa2);
			competing.add(new AltTokens(a + 1, altPrec != null ? altPrec[a] : 0, altLa2));
		}
		return competing.size() >= 2 ? new CompetingLa2(competing, seenLa2, collidingLa2) : null;
	}

	private static IntervalSet collectAltLa2(CollisionArmSpec spec, ATNState altTarget, int t1) {
		ATN atn = spec.g.atn;
		List<StepNode> afterT1 = BoundedLL2Lookahead.collectAfterToken(
			atn, altTarget, t1, spec.syntheticEmptyActionRules, spec.precedenceMode);
		if (afterT1 == null || afterT1.isEmpty()) {
			return null;
		}
		IntervalSet altLa2 = new IntervalSet();
		for (int k = 0, kn = afterT1.size(); k < kn; k++) {
			StepNode node = afterT1.get(k);
			IntervalSet look2 = BoundedLL2Lookahead.computeLook(
				atn, node.state, node.ctx, node.depth, spec.syntheticEmptyActionRules);
			if (look2 == null) {
				return null;
			}
			altLa2.addAll(look2);
		}
		return altLa2.isNil() ? null : altLa2;
	}

	private static CollisionBuild buildMaskAssistedArm(CollisionArmSpec spec,
													   String t1Name,
													   List<AltTokens> uniqueArms,
													   int existingInnerLabels,
													   boolean residual)
	{
		CollisionBuild miss = residual ? CollisionBuild.SKIP : null;
		if ((!spec.precedenceMode && spec.factory == null) || uniqueArms.isEmpty()) {
			return miss;
		}
		List<DirectCase> innerCases = new ArrayList<DirectCase>(uniqueArms.size());
		List<MaskCase> innerMasks = new ArrayList<MaskCase>(1);
		int[] counters = new int[2]; // [0]=smallLabels, [1]=maskEst
		IntervalSet smallUnion = new IntervalSet();
		for (int i = 0, n = uniqueArms.size(); i < n; i++) {
			int status = appendArmPart(spec, uniqueArms.get(i), existingInnerLabels, counters, innerCases, innerMasks, smallUnion);
			if (status < 0) {
				return status == -2 ? null : miss;
			}
		}
		if (innerCases.isEmpty() && innerMasks.isEmpty()) {
			return miss;
		}
		int est = estimateCollisionArmBytes(spec.precedenceMode, innerCases, smallUnion, counters[1]);
		return new CollisionBuild(new CollisionArm(t1Name, innerCases, innerMasks), counters[0], est);
	}

	private static int appendArmPart(CollisionArmSpec spec,
									 AltTokens at,
									 int existingInnerLabels,
									 int[] counters,
									 List<DirectCase> innerCases,
									 List<MaskCase> innerMasks,
									 IntervalSet smallUnion)
	{
		if (at.tokens.size() > MAX_SMALL_INNER_ARM_TOKENS) {
			int addedMask = tryAppendMaskArm(spec, at, innerMasks);
			if (addedMask < 0) {
				return -1;
			}
			counters[1] += addedMask;
			return 0;
		}
		int status = tryAppendSmallCase(spec, at, existingInnerLabels + counters[0], innerCases, smallUnion);
		if (status < 0) {
			return status;
		}
		counters[0] += status;
		return 0;
	}

	private static int tryAppendSmallCase(CollisionArmSpec spec,
										  AltTokens at,
										  int currentLabels,
										  List<DirectCase> innerCases,
										  IntervalSet smallUnion)
	{
		int count = at.tokens.size();
		if (!spec.precedenceMode && currentLabels + count > MAX_INNER_CASES) {
			return -1;
		}
		String[] tokNames = toTokenNames(spec.g, spec.target, at.tokens);
		if (tokNames == null) {
			return -2;
		}
		innerCases.add(new DirectCase(tokNames, at.altNum, at.prec));
		smallUnion.addAll(at.tokens);
		return count;
	}

	private static int tryAppendMaskArm(CollisionArmSpec spec, AltTokens at, List<MaskCase> innerMasks) {
		if (!innerMasks.isEmpty()) {
			return spec.precedenceMode ? 0 : -1;
		}
		if (spec.factory == null) {
			return 0; // non-precedence mode already rejected null factory in buildMaskAssistedArm
		}
		MaskCase mc = tryBuildMaskCase(spec.factory, at.tokens, at.altNum, at.prec, "_la2");
		if (mc == null || (spec.precedenceMode && mc.includeEof)) {
			return spec.precedenceMode ? 0 : -1;
		}
		innerMasks.add(mc);
		return estimateMaskCaseBytes(mc) + (spec.precedenceMode ? 8 : 0);
	}

	private static int estimateCollisionArmBytes(boolean precedenceMode,
												 List<DirectCase> innerCases,
												 IntervalSet smallUnion,
												 int maskEst)
	{
		int smallEst;
		if (innerCases.isEmpty()) {
			smallEst = 0;
		}
		else if (innerCases.size() == 1 && innerCases.get(0).tokenNames.length <= 2) {
			smallEst = innerCases.get(0).tokenNames.length * 6 + (precedenceMode ? 12 : 4);
		}
		else {
			smallEst = estimateSwitchBytes(smallUnion) + innerCases.size() * (precedenceMode ? 12 : 3);
		}
		return (precedenceMode ? 10 : 14) + smallEst + maskEst;
	}

	static MaskCase tryBuildMaskCase(OutputModelFactory factory, IntervalSet tokens, int altNum, String varName) {
		return tryBuildMaskCase(factory, tokens, altNum, 0, varName);
	}

	static MaskCase tryBuildMaskCase(OutputModelFactory factory,
									 IntervalSet tokens,
									 int altNum,
									 int prec,
									 String varName)
	{
		if (!hasValidTokens(tokens)) {
			return null;
		}
		boolean includeEof = tokens.contains(Token.EOF);
		IntervalSet positive = includeEof ? tokens.subtract(IntervalSet.of(Token.EOF)) : tokens;
		if (positive.isNil() || positive.getMinElement() <= 0) {
			return null;
		}
		TestSetInline test = new TestSetInline(factory, null, positive, BITSET_WORD_SIZE);
		test.varName = varName;
		if (test.getTermCount() <= 0 || test.getTermCount() > MAX_MASK_TERMS) {
			return null;
		}
		return new MaskCase(test, includeEof, altNum, prec);
	}

	static int estimateMaskCaseBytes(MaskCase mc) {
		return 6 + (mc.includeEof ? 5 : 0) + CompactSwitchOptimizer.estimateTestSetInline(mc.test);
	}

	private static int countNonEof(IntervalSet set) {
		return set.size() - (set.contains(Token.EOF) ? 1 : 0);
	}

	private static String allocateHelperName(int decision, Set<String> reserved, Grammar g) {
		String base = "_ll2Predict_" + decision;
		if (!reserved.contains(base) && !HugeRuleArmScanner.namedActionsMention(g, base)) {
			reserved.add(base);
			return base;
		}
		return HugeRuleArmScanner.allocateName(base + "_", 1, reserved, g);
	}

	private static boolean hasValidTokens(IntervalSet set) {
		List<Interval> ivs = set.getIntervals();
		for (int i = 0, n = ivs.size(); i < n; i++) {
			Interval iv = ivs.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				if (t <= 0 && t != Token.EOF) {
					return false;
				}
			}
		}
		return true;
	}

	static String[] toTokenNames(Grammar g, Target target, IntervalSet set) {
		String[] names = new String[set.size()];
		int idx = 0;
		List<Interval> ivs = set.getIntervals();
		for (int i = 0, n = ivs.size(); i < n; i++) {
			Interval iv = ivs.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				if (t <= 0 && t != Token.EOF) {
					return null;
				}
				String name = target.getTokenTypeAsTargetLabel(g, t);
				if (name == null) {
					return null;
				}
				names[idx++] = name;
			}
		}
		return names;
	}

	static int estimateSwitchBytes(IntervalSet labels) {
		int count = labels.size();
		if (count <= 0) {
			return 0;
		}
		long span = (long) labels.getMaxElement() - (long) labels.getMinElement() + 1L;
		// Matches javac Gen.visitSwitch: table_cost (4+span+3*3) <= lookup_cost (3+2*n+3*n), i.e. span+10 <= 5*n.
		return span + 10L <= 5L * count
			? (int) Math.min(Integer.MAX_VALUE / 4, 20L + 4L * span)
			: 16 + 8 * count;
	}

	static final class CollisionArmSpec {
		final OutputModelFactory factory;
		final Grammar g;
		final Target target;
		final BitSet syntheticEmptyActionRules;
		final boolean precedenceMode;

		CollisionArmSpec(OutputModelFactory factory,
						 Grammar g,
						 Target target,
						 BitSet syntheticEmptyActionRules,
						 boolean precedenceMode)
		{
			this.factory = factory;
			this.g = g;
			this.target = target;
			this.syntheticEmptyActionRules = syntheticEmptyActionRules;
			this.precedenceMode = precedenceMode;
		}
	}

	private static final class CompetingLa2 {
		final List<AltTokens> competing;
		final IntervalSet seenLa2;
		final IntervalSet collidingLa2;

		CompetingLa2(List<AltTokens> competing, IntervalSet seenLa2, IntervalSet collidingLa2) {
			this.competing = competing;
			this.seenLa2 = seenLa2;
			this.collidingLa2 = collidingLa2;
		}
	}

	private static final class AltTokens {
		final int altNum;
		final int prec;
		final IntervalSet tokens;

		AltTokens(int altNum, IntervalSet tokens) {
			this(altNum, 0, tokens);
		}

		AltTokens(int altNum, int prec, IntervalSet tokens) {
			this.altNum = altNum;
			this.prec = prec;
			this.tokens = tokens;
		}
	}

	static final class CollisionBuild {
		static final CollisionBuild SKIP = new CollisionBuild(null, 0, 0);

		final CollisionArm arm;
		final int addedLabels;
		final int estBytes;

		CollisionBuild(CollisionArm arm, int addedLabels, int estBytes) {
			this.arm = arm;
			this.addedLabels = addedLabels;
			this.estBytes = estBytes;
		}
	}

	static final class AnalysisResult {
		final List<DirectCase> directCases;
		final List<MaskCase> directMaskCases;
		final List<CollisionArm> collisionArms;
		final int helperEst;

		AnalysisResult(List<DirectCase> directCases,
					   List<MaskCase> directMaskCases,
					   List<CollisionArm> collisionArms,
					   int helperEst)
		{
			this.directCases = directCases;
			this.directMaskCases = directMaskCases;
			this.collisionArms = collisionArms;
			this.helperEst = helperEst;
		}
	}
}
