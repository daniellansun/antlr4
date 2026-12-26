/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.HugeRuleArmScanner.ArmCandidate;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InSetHelper;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.OutlinedAltCall;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Target-gated HotSpot {@code DontCompileHugeMethods} ({@code 8,000 B}) guard
 * implementing {@code F04-HUGE} ({@link Target#supportsHugeRuleOutlining()}).
 *
 * <p>Activates strictly when {@link RuleBytecodeEstimator#estimate(RuleFunction, Grammar)}
 * reaches {@value RuleBytecodeEstimator#APPROACHING_LIMIT} B (leaving all
 * normal rules at {@code 0.00%} diff):</p>
 * <ol>
 *   <li>Deduplicates repeated {@code >= 3}-term {@link TestSetInline}
 *       expressions ({@code >= 2} occurrences) into collision-proof
 *       {@code private static boolean _inSet_*(int _la)} helpers.</li>
 *   <li>If the rule still estimates {@code >= } {@value #OUTLINE_TARGET_BYTES} B,
 *       outlines the largest sound switch-arm bodies into
 *       {@code private final void _<rule>_alt_<N>(<ctxPrefix><ctxType> _localctx[, int _p])}
 *       helpers until below {@value #OUTLINE_TARGET_BYTES} B or no eligible
 *       arms remain.</li>
 * </ol>
 */
final class HugeRuleOutliner {
	/** Target ceiling after outlining so C2 retains wide headroom below 8,000 B. */
	static final int OUTLINE_TARGET_BYTES = 5500;
	/** Minimum arm body size worth outlining (exceeds call overhead). */
	static final int MIN_OUTLINE_ARM_BYTES = 40;
	/** Maximum preferred single helper size so outlined helpers stay well below 8,000 B. */
	static final int MAX_HELPER_BYTES = 5000;
	/** Minimum TestSetInline term count eligible for {@code _inSet} deduplication. */
	static final int MIN_DEDUP_TERMS = 3;

	private static final Comparator<ArmCandidate> BY_SIZE_DESC = new Comparator<ArmCandidate>() {
		@Override
		public int compare(ArmCandidate a, ArmCandidate b) {
			if (a.suffixBytes != b.suffixBytes) {
				return Integer.compare(b.suffixBytes, a.suffixBytes);
			}
			return Integer.compare(a.order, b.order);
		}
	};

	private HugeRuleOutliner() {
	}

	/**
	 * Outlines deduplicated {@code _inSet} helpers and/or switch-arm helpers
	 * from {@code rf} strictly when its estimated bytecode size is at least
	 * {@value RuleBytecodeEstimator#APPROACHING_LIMIT} B.
	 *
	 * @param rf post-optimizer rule output model
	 * @param factory active output-model factory
	 * @param g owning parser grammar
	 */
	static void optimize(RuleFunction rf, OutputModelFactory factory, Grammar g) {
		if (rf == null || rf.code == null || rf.code.isEmpty() || g == null) {
			return;
		}
		int est = RuleBytecodeEstimator.estimate(rf, g);
		if (est < RuleBytecodeEstimator.APPROACHING_LIMIT) {
			return;
		}

		Set<String> reserved = HugeRuleArmScanner.buildReservedNames(g);
		deduplicateTestSets(rf, factory, g, reserved);

		est = RuleBytecodeEstimator.estimate(rf, g);
		if (est >= OUTLINE_TARGET_BYTES) {
			outlineSwitchArms(rf, factory, g, reserved, est);
		}
	}

	private static void deduplicateTestSets(RuleFunction rf,
											OutputModelFactory factory,
											Grammar g,
											Set<String> reserved)
	{
		Map<String, List<TestSetInline>> groups = new LinkedHashMap<String, List<TestSetInline>>();
		collectTestSets(rf.code, groups);
		int counter = 0;
		for (List<TestSetInline> group : groups.values()) {
			if (group.size() < 2) {
				continue;
			}
			String helperName = HugeRuleArmScanner.allocateName("_inSet_" + rf.name + "_", counter, reserved, g);
			counter++;
			TestSetInline proto = group.get(0);
			InSetHelper helper = new InSetHelper(factory, helperName, proto.copyForHelper());
			if (rf.outlinedInSetHelpers == null) {
				rf.outlinedInSetHelpers = new ArrayList<InSetHelper>();
			}
			rf.outlinedInSetHelpers.add(helper);
			for (int i = 0, n = group.size(); i < n; i++) {
				group.get(i).helperName = helperName;
			}
		}
	}

	private static void collectTestSets(List<? extends SrcOp> ops, Map<String, List<TestSetInline>> groups) {
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof MatchSet) {
				MatchSet m = (MatchSet) op;
				if (op instanceof MatchNotSet
						|| (!m.verifiedLL1 && m.compactSetT1 == null && m.compactSetBitset == null)) {
					recordTestSet(m.expr, groups);
				}
			}
			else if (op instanceof InlineOpGroup) {
				collectTestSets(((InlineOpGroup) op).ops, groups);
			}
			else if (op instanceof CodeBlockForAlt) {
				collectTestSets(((CodeBlockForAlt) op).ops, groups);
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (c instanceof LL1AltBlock) {
					LL1AltBlock ll1 = (LL1AltBlock) c;
					if (ll1.altTests != null) {
						for (int t = 0, tn = ll1.altTests.size(); t < tn; t++) {
							recordTestSet(ll1.altTests.get(t), groups);
						}
					}
					recordTestSet(ll1.defaultArmTest, groups);
					if (ll1.defaultArmAlt != null) {
						collectTestSets(ll1.defaultArmAlt.ops, groups);
					}
				}
				else if (c instanceof LL1OptionalBlockSingleAlt) {
					LL1OptionalBlockSingleAlt opt = (LL1OptionalBlockSingleAlt) c;
					if (opt.getSingleTokenMatch() == null && opt.expr instanceof TestSetInline) {
						recordTestSet((TestSetInline) opt.expr, groups);
					}
				}
				else if (c instanceof LL1StarBlockSingleAlt) {
					LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) c;
					if (star.getSingleTokenMatch() == null && star.loopExpr instanceof TestSetInline) {
						recordTestSet((TestSetInline) star.loopExpr, groups);
					}
				}
				else if (c instanceof LL1PlusBlockSingleAlt) {
					LL1PlusBlockSingleAlt plus = (LL1PlusBlockSingleAlt) c;
					if (plus.loopExpr instanceof TestSetInline) {
						recordTestSet((TestSetInline) plus.loopExpr, groups);
					}
				}
				collectTestSets(c.alts, groups);
			}
		}
	}

	private static void recordTestSet(TestSetInline s, Map<String, List<TestSetInline>> groups) {
		if (s == null || s.helperName != null || s.getTermCount() < MIN_DEDUP_TERMS) {
			return;
		}
		String key = canonicalTestSetKey(s);
		List<TestSetInline> list = groups.get(key);
		if (list == null) {
			list = new ArrayList<TestSetInline>(4);
			groups.put(key, list);
		}
		list.add(s);
	}

	private static String canonicalTestSetKey(TestSetInline s) {
		StringBuilder sb = new StringBuilder(64);
		sb.append(s.compactBitmaskTests ? 'C' : 'L');
		if (s.bitsets != null) {
			for (int i = 0; i < s.bitsets.length; i++) {
				TestSetInline.Bitset b = s.bitsets[i];
				sb.append("|B:").append(b.shift).append(':').append(Long.toHexString(b.calculated));
				if (b.ttypes.size() <= 2) {
					for (int j = 0; j < b.ttypes.size(); j++) {
						sb.append(',').append(b.ttypes.get(j));
					}
				}
			}
		}
		if (s.ranges != null) {
			for (int i = 0; i < s.ranges.length; i++) {
				TestSetInline.Range r = s.ranges[i];
				sb.append("|R:").append(r.min).append('-').append(r.max);
			}
		}
		return sb.toString();
	}

	private static void outlineSwitchArms(RuleFunction rf,
										  OutputModelFactory factory,
										  Grammar g,
										  Set<String> reserved,
										  int currentEst)
	{
		List<ArmCandidate> candidates = new ArrayList<ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(rf.code, g, candidates);
		if (candidates.isEmpty()) {
			return;
		}
		Collections.sort(candidates, BY_SIZE_DESC);

		int counter = 0;
		for (int i = 0, n = candidates.size(); i < n && currentEst >= OUTLINE_TARGET_BYTES; i++) {
			ArmCandidate cand = candidates.get(i);
			String helperName = HugeRuleArmScanner.allocateName("_" + rf.name + "_alt_", counter, reserved, g);
			counter++;

			List<SrcOp> suffix = new ArrayList<SrcOp>(
				cand.arm.ops.subList(cand.splitIdx, cand.arm.ops.size()));
			List<String> args = new ArrayList<String>(2);
			args.add("_localctx");
			if (cand.info.needsPrecParam) {
				args.add("_p");
			}
			OutlinedAltCall call = new OutlinedAltCall(factory, helperName, args);
			OutlinedAltHelper helper = new OutlinedAltHelper(
				factory, helperName, rf.ctxType,
				cand.info.needsPrecParam, cand.info.needsLaLocal, cand.info.needsAltLocal, suffix);

			List<SrcOp> newOps = new ArrayList<SrcOp>(cand.splitIdx + 1);
			for (int k = 0; k < cand.splitIdx; k++) {
				newOps.add(cand.arm.ops.get(k));
			}
			newOps.add(call);
			cand.arm.ops = newOps;

			if (rf.outlinedAltHelpers == null) {
				rf.outlinedAltHelpers = new ArrayList<OutlinedAltHelper>();
			}
			rf.outlinedAltHelpers.add(helper);
			int callBytes = RuleBytecodeEstimator.estimateOp(call, g);
			currentEst -= (cand.suffixBytes - callBytes);
		}
	}
}
