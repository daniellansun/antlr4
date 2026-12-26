/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.runtime.atn.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.Collection;
import java.util.List;

/**
 * Package-private static estimator of the Java 8 bytecode size
 * ({@code code_length}) of a generated parser rule method, guarding against
 * HotSpot's {@code DontCompileHugeMethods} limit ({@value #HUGE_METHOD_LIMIT} B)
 * above which C2 refuses to compile a method.
 *
 * <p>Provides two calibrated estimators:</p>
 * <ul>
 *   <li>{@link #estimate(Grammar, int)}: pre-codegen ATN-shape estimator used
 *       by {@code -perf-lint} ({@link JavaFastPathPerfLint});</li>
 *   <li>{@link #estimate(RuleFunction, Grammar)}: post-optimizer output-model
 *       op-tree estimator used by {@link HugeRuleOutliner} (calibrated against
 *       {@code javap -c} code lengths of {@code JavaParser} and
 *       {@code GroovyLikeParser}).</li>
 * </ul>
 */
final class RuleBytecodeEstimator {
	/** HotSpot {@code DontCompileHugeMethods} limit on raw {@code code_length}. */
	static final int HUGE_METHOD_LIMIT = 8000;
	/** Estimated size at which a rule approaches the limit and triggers outlining. */
	static final int APPROACHING_LIMIT = 6000;

	/** Fixed rule prologue/epilogue cost for the pre-codegen ATN estimator. */
	static final int BASE_COST = 54;
	static final int ATOM_COST = 12;
	static final int SET_COST = 14;
	static final int SET_INTERVAL_COST = 3;
	static final int RULE_CALL_COST = 20;
	static final int LL1_DECISION_COST = 18;
	static final int ADAPTIVE_DECISION_COST = 28;
	static final int PREDICATE_COST = 40;
	static final int ACTION_COST = 40;

	private RuleBytecodeEstimator() {
	}

	/**
	 * Estimates the bytecode size of the generated Java method for rule
	 * {@code ruleIndex} of parser grammar {@code g} from its ATN.
	 *
	 * @param g a parser or combined grammar whose ATN has been built
	 * @param ruleIndex index of the rule to estimate
	 * @return the estimated {@code code_length} in bytes, or {@code 0} if
	 *         {@code g} has no ATN or {@code ruleIndex} is out of range
	 */
	static int estimate(Grammar g, int ruleIndex) {
		ATN atn = g.atn;
		if (atn == null || ruleIndex < 0 || ruleIndex >= atn.ruleToStartState.length) {
			return 0;
		}
		int total = BASE_COST;
		for (ATNState s : atn.states) {
			if (s == null || s.ruleIndex != ruleIndex) {
				continue;
			}
			if (s instanceof DecisionState && ((DecisionState) s).decision >= 0
					&& s.getNumberOfTransitions() >= 2) {
				total += AnalysisPipeline.disjoint(lookahead(g, ((DecisionState) s).decision))
					? LL1_DECISION_COST : ADAPTIVE_DECISION_COST;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				total += transitionCost(s.transition(i));
			}
		}
		return total;
	}

	/**
	 * Estimates the Java 8 bytecode size ({@code code_length}) of the
	 * post-optimizer {@link RuleFunction} method body.
	 *
	 * @param rf post-optimizer rule output model
	 * @param g owning parser grammar (may be {@code null})
	 * @return estimated method {@code code_length} in bytes
	 */
	static int estimate(RuleFunction rf, Grammar g) {
		if (rf == null) {
			return 0;
		}
		int total = 48;
		if (rf instanceof LeftRecursiveRuleFunction) {
			total += 48;
		}
		else if (rf.deferredLL1Block != null || rf.deferredAltBlock != null) {
			total += 36;
		}
		if (rf.exceptions != null) {
			total += rf.exceptions.size() * 24;
		}
		if (rf.finallyAction != null) {
			total += estimateOp(rf.finallyAction, g);
		}
		return total + estimateOps(rf.code, g) + estimateOps(rf.postamble, g);
	}

	/**
	 * Estimates Java 8 bytecode contribution of a list of {@link SrcOp} nodes.
	 *
	 * @param ops operation list (may be {@code null})
	 * @param g owning parser grammar (may be {@code null})
	 * @return sum of estimated bytecode bytes
	 */
	static int estimateOps(List<? extends SrcOp> ops, Grammar g) {
		if (ops == null || ops.isEmpty()) {
			return 0;
		}
		int total = 0;
		for (int i = 0, n = ops.size(); i < n; i++) {
			total += estimateOp(ops.get(i), g);
		}
		return total;
	}

	/**
	 * Estimates Java 8 bytecode contribution of a single {@link SrcOp} node.
	 *
	 * @param op operation node (may be {@code null})
	 * @param g owning parser grammar (may be {@code null})
	 * @return estimated bytecode bytes
	 */
	static int estimateOp(SrcOp op, Grammar g) {
		if (op == null) return 0;
		Class<?> cls = op.getClass();
		if (cls == MatchToken.class) {
			MatchToken m = (MatchToken) op;
			return (m.isEOF ? 7 : (m.verifiedLL1 ? 8 : 9)) + labelCost(m.labels);
		}
		if (cls == Wildcard.class) return 8 + labelCost(((Wildcard) op).labels);
		if (op instanceof MatchSet) return estimateMatchSet((MatchSet) op, op instanceof MatchNotSet);
		if (op instanceof InvokeRule) {
			InvokeRule r = (InvokeRule) op;
			int args = r.argExprsChunks != null ? r.argExprsChunks.size() * 4 : 0;
			return 12 + labelCost(r.getLabels()) + args;
		}
		if (op instanceof OutlinedAltCall) return 4 + ((OutlinedAltCall) op).argExprs.size() * 2;
		if (op instanceof InlineOpGroup) return estimateOps(((InlineOpGroup) op).ops, g);
		if (op instanceof CodeBlockForOuterMostAlt) return estimateOuterAlt((CodeBlockForOuterMostAlt) op, g);
		if (op instanceof CodeBlockForAlt) {
			CodeBlockForAlt blk = (CodeBlockForAlt) op;
			return estimateOps(blk.preamble, g) + estimateOps(blk.ops, g);
		}
		if (op instanceof Choice) return estimateChoice((Choice) op, g);
		if (op instanceof SemPred) return ((SemPred) op).hasDirectPrecedence ? 20 : 28;
		if (op instanceof Action || op instanceof ArgAction) return estimateAction(op);
		if (op instanceof AddToLabelList) return 14;
		if (op instanceof CaptureNextToken || op instanceof CaptureNextTokenType || op instanceof ThrowNoViableAlt) return 9;
		if (op instanceof TestSetInline) return estimateTestSetInline((TestSetInline) op);
		return 10;
	}

	/**
	 * Estimates Java 8 bytecode size of a {@link TestSetInline} boolean expression.
	 *
	 * @param s inline test expression (may be {@code null})
	 * @return estimated bytecode bytes
	 */
	static int estimateTestSetInline(TestSetInline s) {
		if (s == null) return 0;
		if (s.helperName != null) return 5;
		int total = 0;
		if (s.bitsets != null) {
			for (int i = 0; i < s.bitsets.length; i++) {
				TestSetInline.Bitset b = s.bitsets[i];
				int count = b.ttypes.size();
				if (count <= 2) total += count * 5;
				else if (s.compactBitmaskTests) total += b.shift == 0 ? 9 : 11;
				else total += 20 + count * 6;
			}
		}
		if (s.ranges != null) total += s.ranges.length * 14;
		return total;
	}

	private static int estimateMatchSet(MatchSet m, boolean invert) {
		int lbl = labelCost(m.labels);
		if (!invert && m.verifiedLL1) return 8 + lbl;
		if (!invert && m.compactSetT1 != null) return 12 + lbl;
		if (!invert && m.compactSetBitset != null) return 16 + lbl;
		return 20 + lbl + estimateTestSetInline(m.expr);
	}

	private static int estimateOuterAlt(CodeBlockForOuterMostAlt alt, Grammar g) {
		int entry = (alt.mergedOuterAlt1 || alt.directInit) ? 0
			: (alt.deferredRule != null ? (alt.fusedDeferredSwap ? 24 : 34) : 6);
		return entry + estimateOps(alt.preamble, g) + estimateOps(alt.ops, g);
	}

	private static int estimateChoice(Choice choice, Grammar g) {
		if (choice instanceof LL1OptionalBlockSingleAlt) {
			LL1OptionalBlockSingleAlt opt = (LL1OptionalBlockSingleAlt) choice;
			return opt.getSingleTokenMatch() != null ? 10
				: 9 + estimateTestSetInline((TestSetInline) opt.expr)
					+ estimateOps(opt.preamble, g) + estimateOps(opt.alts, g);
		}
		if (choice instanceof LL1StarBlockSingleAlt) {
			LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) choice;
			return star.getSingleTokenMatch() != null ? 12
				: 17 + estimateTestSetInline((TestSetInline) star.loopExpr)
					+ estimateOps(star.preamble, g) + estimateOps(star.alts, g);
		}
		if (choice instanceof LL1PlusBlockSingleAlt) {
			LL1PlusBlockSingleAlt plus = (LL1PlusBlockSingleAlt) choice;
			return 18 + estimateTestSetInline((TestSetInline) plus.loopExpr)
				+ estimateOps(plus.preamble, g) + estimateOps(plus.alts, g);
		}
		if (choice instanceof LL1AltBlock) return estimateLL1AltBlock((LL1AltBlock) choice, g);
		if (choice instanceof OptionalBlock) {
			OptionalBlock opt = (OptionalBlock) choice;
			if (opt.getSingleTokenMatch() != null) return 14;
			int header = opt.alts.size() <= 1 ? 14 : 20 + opt.alts.size() * 6;
			if (opt.directLl2 != null) header -= 5;
			return header + estimateOps(opt.alts, g);
		}
		if (choice instanceof StarBlock) {
			StarBlock star = (StarBlock) choice;
			if (star.getSingleTokenMatch() != null) return 16;
			int header = star.directPrecSwitch != null
				? 38 + star.alts.size() * 7 : 28 + estimateOps(star.iteration, g);
			return header + estimateOps(star.alts, g);
		}
		if (choice instanceof PlusBlock) {
			PlusBlock plus = (PlusBlock) choice;
			return (plus.alts.size() > 1 ? 32 + plus.alts.size() * 6 : 20) + estimateOps(plus.alts, g);
		}
		if (choice instanceof AltBlock) {
			AltBlock ab = (AltBlock) choice;
			int header = ab.compactTwoAlt ? 16 : 20 + (ab.alts != null ? ab.alts.size() * 6 : 0);
			if (ab.deferredRule != null || ab.deferredLeftRecRule != null) header += 42;
			if (ab.directLl2 != null) header -= 5;
			return header + estimateOps(ab.preamble, g) + estimateOps(ab.alts, g);
		}
		return 20 + estimateOps(choice.alts, g);
	}

	private static int estimateLL1AltBlock(LL1AltBlock ll1, Grammar g) {
		int total = estimateOps(ll1.preamble, g) + (ll1.label != null ? 6 : 0);
		boolean isOpt = ll1 instanceof LL1OptionalBlock;
		if (ll1.altTests != null && !ll1.altTests.isEmpty()) {
			total += ll1.deferredSync ? 18 : 10;
			for (int i = 0, n = ll1.altTests.size(); i < n; i++) {
				total += estimateTestSetInline(ll1.altTests.get(i)) + 4;
			}
			if (!isOpt) total += ll1.deferredRule != null ? 30 : 9;
			return total + estimateOps(ll1.alts, g);
		}
		total += estimateLL1SwitchInstruction(ll1, g) + (ll1.alts != null ? ll1.alts.size() * 3 : 0);
		if (ll1.defaultArmTest != null) {
			total += 4 + estimateTestSetInline(ll1.defaultArmTest) + estimateOp(ll1.defaultArmAlt, g);
		}
		if (!isOpt) total += ll1.deferredSync ? 18 : (ll1.deferredRule != null ? 32 : 9);
		return total + estimateOps(ll1.alts, g);
	}

	private static int estimateLL1SwitchInstruction(LL1AltBlock ll1, Grammar g) {
		int caseCount = 0;
		if (ll1.altLook != null) {
			for (int i = 0, n = ll1.altLook.size(); i < n; i++) {
				caseCount += ll1.altLook.get(i).length;
			}
		}
		IntervalSet[] sets = (g != null && ll1.decision >= 0) ? lookahead(g, ll1.decision) : null;
		if (sets != null && ll1.defaultArmTest == null && ll1.alts != null && sets.length >= ll1.alts.size()) {
			int min = Integer.MAX_VALUE;
			int max = Integer.MIN_VALUE;
			for (int i = 0, n = ll1.alts.size(); i < n; i++) {
				IntervalSet s = sets[i];
				if (s != null && !s.isNil()) {
					int lo = s.getMinElement();
					int hi = s.getMaxElement();
					if (lo < min) min = lo;
					if (hi > max) max = hi;
				}
			}
			if (min <= max) {
				long span = (long) max - (long) min + 1L;
				return span + 5L <= 3L + 2L * caseCount
					? (int) Math.min(Integer.MAX_VALUE / 4, 20L + 4L * span)
					: 16 + 8 * caseCount;
			}
		}
		return 16 + 6 * caseCount;
	}

	private static int estimateAction(SrcOp op) {
		List<ActionChunk> chunks = op instanceof Action ? ((Action) op).chunks : ((ArgAction) op).chunks;
		if (chunks == null || chunks.isEmpty()) return 0;
		int chars = 0;
		for (int i = 0, n = chunks.size(); i < n; i++) {
			ActionChunk c = chunks.get(i);
			if (c instanceof DirectJavaTemplateText || c instanceof ActionTemplate) {
				chars += 24;
			}
			else {
				chars += (c instanceof ActionText && ((ActionText) c).text != null)
					? ((ActionText) c).text.length() : 14;
			}
		}
		return 14 + chars / 3;
	}

	private static int labelCost(Collection<?> labels) {
		return labels == null ? 0 : labels.size() * 7;
	}

	private static int transitionCost(Transition t) {
		if (t instanceof RuleTransition) return RULE_CALL_COST;
		if (t instanceof AtomTransition) return ATOM_COST;
		if (t instanceof PredicateTransition) return PREDICATE_COST;
		if (t instanceof ActionTransition) return ACTION_COST;
		if (t.isEpsilon()) return 0;
		IntervalSet label = t.label();
		return SET_COST + SET_INTERVAL_COST * (label != null ? label.getIntervals().size() : 1);
	}

	private static IntervalSet[] lookahead(Grammar g, int decision) {
		List<IntervalSet[]> all = g.decisionLOOK;
		return all != null && decision < all.size() ? all.get(decision) : null;
	}
}
