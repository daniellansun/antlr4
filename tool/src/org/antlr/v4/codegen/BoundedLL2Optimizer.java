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
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.QuantifierAST;

import java.util.ArrayList;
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
 * inside colliding non-EOF {@code case} arms. Delegates ATN lookahead soundness
 * checks to {@link BoundedLL2Lookahead} and enforces {@code 1 <= |C| <= 8},
 * {@code <= 24} inner cases, and HotSpot C2 {@code FreqInlineSize}
 * ({@code <= 325 B}) protection.</p>
 */
final class BoundedLL2Optimizer {
	static final int MAX_COLLISION_TOKENS = 8;
	static final int MAX_INNER_CASES = 24;
	static final int MAX_DIRECT_OUTER_CASES = 24;
	static final int FREQ_INLINE_SIZE = 325;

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
		int ruleEst = -1;
		int addedHelperEst = 0;
		Set<String> reserved = null;

		for (int i = 0, n = candidates.size(); i < n; i++) {
			Choice choice = candidates.get(i);
			DecisionState ds = g.atn.decisionToState.get(choice.decision);
			AnalysisResult res = analyzeStrongSll2(g, ds, target);
			if (res == null || res.helperEst > FREQ_INLINE_SIZE) {
				continue;
			}
			if (ruleEst < 0) {
				ruleEst = RuleBytecodeEstimator.estimate(rf, g);
				if (ruleEst >= RuleBytecodeEstimator.APPROACHING_LIMIT) {
					return;
				}
			}
			if (ruleEst <= FREQ_INLINE_SIZE && ruleEst + addedHelperEst + res.helperEst > FREQ_INLINE_SIZE) {
				continue;
			}
			if (reserved == null) {
				reserved = HugeRuleArmScanner.buildReservedNames(g);
			}
			String helperName = allocateHelperName(choice.decision, reserved, g);
			DirectLL2Switch spec = new DirectLL2Switch(
				factory, choice.decision, choice.stateNumber, helperName,
				res.directCases, res.collisionArms, choice instanceof StarBlock);
			choice.directLl2 = spec;
			if (rf.directLl2Switches == null) {
				rf.directLl2Switches = new ArrayList<DirectLL2Switch>(2);
			}
			rf.directLl2Switches.add(spec);
			addedHelperEst += res.helperEst;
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
		ATN atn = g.atn;
		int nAlts = ds.getNumberOfTransitions();
		IntervalSet[] altFirst = new IntervalSet[nAlts];
		IntervalSet seen = new IntervalSet();
		IntervalSet collisions = new IntervalSet();

		for (int a = 0; a < nAlts; a++) {
			IntervalSet look = BoundedLL2Lookahead.computeLook(
				atn, ds.transition(a).target, PredictionContext.EMPTY_LOCAL, 0);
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

		List<CollisionArm> collisionArms = new ArrayList<CollisionArm>(collisions.size());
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
				IntervalSet seenLa2 = new IntervalSet();
				List<DirectCase> innerCases = new ArrayList<DirectCase>();
				for (int a = 0; a < nAlts; a++) {
					if (!altFirst[a].contains(t1)) {
						continue;
					}
					List<StepNode> afterT1 = BoundedLL2Lookahead.collectAfterToken(atn, ds.transition(a).target, t1);
					if (afterT1 == null || afterT1.isEmpty()) {
						return null;
					}
					IntervalSet altLa2 = new IntervalSet();
					for (int k = 0, kn = afterT1.size(); k < kn; k++) {
						StepNode node = afterT1.get(k);
						IntervalSet look2 = BoundedLL2Lookahead.computeLook(atn, node.state, node.ctx, node.depth);
						if (look2 == null) {
							return null;
						}
						altLa2.addAll(look2);
					}
					if (altLa2.isNil() || altLa2.intersects(seenLa2)) {
						return null;
					}
					seenLa2.addAll(altLa2);
					totalInnerLabels += altLa2.size();
					if (totalInnerLabels > MAX_INNER_CASES) {
						return null;
					}
					String[] tokNames = toTokenNames(g, target, altLa2);
					if (tokNames == null) {
						return null;
					}
					innerCases.add(new DirectCase(tokNames, a + 1));
				}
				if (innerCases.size() < 2) {
					return null;
				}
				collisionArms.add(new CollisionArm(t1Name, innerCases));
				innerSwitchEst += 14 + estimateSwitchBytes(seenLa2) + innerCases.size() * 3;
			}
		}

		// Select smallest non-colliding LA(1) arms fitting both label and FreqInlineSize caps.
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
		IntervalSet outerTokens = new IntervalSet(collisions);
		int directLabels = 0;
		for (int i = 0, n = directPool.size(); i < n; i++) {
			AltTokens at = directPool.get(i);
			if (directLabels + at.tokens.size() > MAX_DIRECT_OUTER_CASES) {
				break;
			}
			IntervalSet trialOuter = new IntervalSet(outerTokens);
			trialOuter.addAll(at.tokens);
			int trialEst = 36 + estimateSwitchBytes(trialOuter) + (chosen.size() + 1) * 3 + innerSwitchEst;
			if (trialEst > FREQ_INLINE_SIZE) {
				break;
			}
			chosen.add(at);
			outerTokens = trialOuter;
			directLabels += at.tokens.size();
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
		int helperEst = 36 + estimateSwitchBytes(outerTokens) + directCases.size() * 3 + innerSwitchEst;
		return new AnalysisResult(directCases, collisionArms, helperEst);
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

	private static String[] toTokenNames(Grammar g, Target target, IntervalSet set) {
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

	private static int estimateSwitchBytes(IntervalSet labels) {
		int count = labels.size();
		if (count <= 0) {
			return 0;
		}
		long span = (long) labels.getMaxElement() - (long) labels.getMinElement() + 1L;
		return span + 5L <= 3L + 2L * count
			? (int) Math.min(Integer.MAX_VALUE / 4, 20L + 4L * span)
			: 16 + 8 * count;
	}

	private static final class AltTokens {
		final int altNum;
		final IntervalSet tokens;

		AltTokens(int altNum, IntervalSet tokens) {
			this.altNum = altNum;
			this.tokens = tokens;
		}
	}

	static final class AnalysisResult {
		final List<DirectCase> directCases;
		final List<CollisionArm> collisionArms;
		final int helperEst;

		AnalysisResult(List<DirectCase> directCases, List<CollisionArm> collisionArms, int helperEst) {
			this.directCases = directCases;
			this.collisionArms = collisionArms;
			this.helperEst = helperEst;
		}
	}
}
