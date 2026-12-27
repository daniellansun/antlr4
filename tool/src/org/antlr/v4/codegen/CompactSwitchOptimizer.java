/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.decl.TokenTypeDecl;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayList;
import java.util.List;

/**
 * Target-gated codegen pass implementing the sparse {@code lookupswitch}
 * giant-arm extraction half of {@code F14-COMPACT}
 * ({@link Target#supportsCompactSwitchLowering()}).
 *
 * <p>For exact {@link LL1AltBlock} choices (never {@code LL1OptionalBlock})
 * with {@code >= 4} alternatives where {@code javac} would emit a
 * {@code lookupswitch} of at least {@value #MIN_LOOKUPSWITCH_BYTES} B,
 * extracts the single largest arm ({@code >= 10} labels) into
 * {@code default: if (<test>) { <alt> } else { ... }} whenever its
 * {@link TestSetInline} has {@code costWords * 3 < |altLook|} and saves at
 * least {@value #MIN_SAVED_BYTES} B of switch bytecode. Leaves all dense
 * {@code tableswitch}es and small switches untouched ({@code 0.00%} diff).</p>
 */
final class CompactSwitchOptimizer {
	/** Minimum number of alternatives required before giant-arm extraction applies. */
	static final int MIN_SWITCH_ALTS = 4;
	/** Minimum estimated {@code lookupswitch} instruction size in bytes. */
	static final int MIN_LOOKUPSWITCH_BYTES = 128;
	/** Minimum label count in the single candidate arm to extract. */
	static final int MIN_GIANT_ARM_LABELS = 10;
	/** Minimum estimated net bytecode savings required to extract the arm. */
	static final int MIN_SAVED_BYTES = 48;

	private CompactSwitchOptimizer() {
	}

	/**
	 * Walks {@code function.code} and extracts eligible giant arms from large
	 * sparse {@code lookupswitch} {@link LL1AltBlock}s.
	 *
	 * @param function rule output model to optimize in place
	 * @param factory active output-model factory
	 * @param g owning parser grammar
	 */
	static void optimize(RuleFunction function, OutputModelFactory factory, Grammar g) {
		if (function == null || function.code == null || g == null || g.decisionLOOK == null) {
			return;
		}
		walkOps(function.code, function, factory, g);
	}

	private static void walkOps(List<? extends SrcOp> ops,
								RuleFunction function,
								OutputModelFactory factory,
								Grammar g)
	{
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof InlineOpGroup) {
				walkOps(((InlineOpGroup) op).ops, function, factory, g);
			}
			else if (op instanceof CodeBlockForAlt) {
				walkOps(((CodeBlockForAlt) op).ops, function, factory, g);
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (c.getClass() == LL1AltBlock.class) {
					tryExtractGiantArm((LL1AltBlock) c, function, factory, g);
				}
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt alt = c.alts.get(a);
						if (alt != null) {
							walkOps(alt.ops, function, factory, g);
						}
					}
				}
				if (c instanceof LL1AltBlock && ((LL1AltBlock) c).defaultArmAlt != null) {
					walkOps(((LL1AltBlock) c).defaultArmAlt.ops, function, factory, g);
				}
			}
		}
	}

	private static void tryExtractGiantArm(LL1AltBlock ll1,
										   RuleFunction function,
										   OutputModelFactory factory,
										   Grammar g)
	{
		if ((ll1.altTests != null && !ll1.altTests.isEmpty())
				|| ll1.defaultArmTest != null
				|| ll1.alts == null || ll1.altLook == null) {
			return;
		}
		int numAlts = ll1.alts.size();
		if (numAlts < MIN_SWITCH_ALTS || ll1.altLook.size() != numAlts) {
			return;
		}
		if (ll1.decision < 0 || ll1.decision >= g.decisionLOOK.size()) {
			return;
		}
		IntervalSet[] altLookSets = g.decisionLOOK.get(ll1.decision);
		if (altLookSets == null || altLookSets.length < numAlts) {
			return;
		}

		int totalCases = 0;
		int minTok = Integer.MAX_VALUE;
		int maxTok = Integer.MIN_VALUE;
		int bestArm = -1;
		int bestSize = 0;
		for (int i = 0; i < numAlts; i++) {
			IntervalSet set = altLookSets[i];
			if (set == null || set.isNil()) {
				return;
			}
			int sz = set.size();
			totalCases += sz;
			int lo = set.getMinElement();
			int hi = set.getMaxElement();
			if (lo < minTok) minTok = lo;
			if (hi > maxTok) maxTok = hi;
			if (sz > bestSize) {
				bestSize = sz;
				bestArm = i;
			}
		}

		long span = (long) maxTok - (long) minTok + 1L;
		long lookupBytes = 12L + 8L * totalCases;
		// javac emits lookupswitch strictly when table cost (span + 5) > lookup cost (3 + 2 * N).
		if (span + 5L <= 3L + 2L * totalCases || lookupBytes < MIN_LOOKUPSWITCH_BYTES) {
			return;
		}
		if (bestArm < 0 || bestSize < MIN_GIANT_ARM_LABELS) {
			return;
		}

		int wordSize = factory.getGenerator().getTarget().getInlineTestSetWordSize();
		TestSetInline test = new TestSetInline(factory, ll1.ast, altLookSets[bestArm], wordSize);
		int costWords = test.getTermCount();
		if (costWords <= 0 || costWords * 3 >= bestSize) {
			return;
		}

		// Estimate net bytecode saved after removing arm bestArm from the switch.
		int remCases = totalCases - bestSize;
		int remMin = Integer.MAX_VALUE;
		int remMax = Integer.MIN_VALUE;
		for (int i = 0; i < numAlts; i++) {
			if (i == bestArm) {
				continue;
			}
			int lo = altLookSets[i].getMinElement();
			int hi = altLookSets[i].getMaxElement();
			if (lo < remMin) remMin = lo;
			if (hi > remMax) remMax = hi;
		}
		long remSpan = (long) remMax - (long) remMin + 1L;
		long afterSwitchBytes = (remSpan + 5L <= 3L + 2L * remCases)
			? (16L + 4L * remSpan)
			: (12L + 8L * remCases);
		long testOverheadBytes = estimateTestSetInline(test) + 6L;
		long savedBytes = lookupBytes - (afterSwitchBytes + testOverheadBytes);
		if (savedBytes < MIN_SAVED_BYTES) {
			return;
		}

		List<CodeBlockForAlt> newAlts = new ArrayList<CodeBlockForAlt>(ll1.alts);
		List<String[]> newAltLook = new ArrayList<String[]>(ll1.altLook);
		CodeBlockForAlt extractedAlt = newAlts.remove(bestArm);
		newAltLook.remove(bestArm);
		if (extractedAlt.locals == null || extractedAlt.locals.isEmpty()) {
			extractedAlt.omitBraces = true;
		}
		ll1.alts = newAlts;
		ll1.altLook = newAltLook;
		ll1.defaultArmTest = test;
		ll1.defaultArmAlt = extractedAlt;
		function.addLocalDecl(new TokenTypeDecl(factory, "_la"));
	}

	/**
	 * Estimates Java 8 bytecode size of a {@link TestSetInline} boolean expression.
	 *
	 * <p>Owned here rather than on {@link RuleBytecodeEstimator} so Cold Tool
	 * sparse-switch optimization never classloads {@code RuleBytecodeEstimator}
	 * when {@code -perf-lint} and huge-rule outlining are inactive.</p>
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
}
