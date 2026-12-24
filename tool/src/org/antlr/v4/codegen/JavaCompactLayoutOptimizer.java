/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Wildcard;

import java.util.ArrayList;
import java.util.List;

/**
 * Post-optimization layout pass for Java targets supporting
 * {@link Target#supportsCompactControlFlow()}:
 * <ul>
 *   <li>Prunes dead {@code int _alt;} declarations when every lookahead block
 *       in a rule was folded away (e.g., {@code _matchOptPredict},
 *       {@code _matchStarPredict}, or deferred {@code _dalt} switches).</li>
 *   <li>Packs adjacent guaranteed-single-line, comment-free simple statements
 *       into {@link InlineOpGroup}s up to {@value #MAX_LINE_CHARS} estimated
 *       characters (preserving {@code _matchStar} at start-of-line and never
 *       touching user actions or predicates).</li>
 *   <li>Marks {@link CodeBlockForAlt#inlineBreak} only when an alternative
 *       block omits braces, has no locals, and terminates with a guaranteed
 *       comment-free single-line statement.</li>
 * </ul>
 */
final class JavaCompactLayoutOptimizer {

	private static final int MAX_LINE_CHARS = 160;
	private static final int MAX_GROUP_OPS = 5;

	private JavaCompactLayoutOptimizer() {
	}

	/**
	 * Applies compact control-flow layout optimizations to {@code function}:
	 * prunes unused {@code int _alt} locals, groups safe single-line operations
	 * into {@link InlineOpGroup}s, and marks eligible {@link CodeBlockForAlt#inlineBreak}
	 * flags.
	 *
	 * @param factory the active output-model factory
	 * @param function the rule output model to optimize in place
	 */
	static void optimizeRuleFunction(OutputModelFactory factory, RuleFunction function) {
		if (function == null || function.code == null) {
			return;
		}
		if (function.hasLookaheadBlock && !usesAltVariable(function.code)) {
			function.hasLookaheadBlock = false;
		}
		Target target = factory.getTarget();
		packOps(factory, target, function.code);
	}

	private static boolean usesAltVariable(List<SrcOp> ops) {
		if (ops == null) {
			return false;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof CodeBlockForAlt) {
				if (usesAltVariable(((CodeBlockForAlt) op).ops)) {
					return true;
				}
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (c instanceof PlusBlock) {
					return true;
				}
				if (c instanceof StarBlock && ((StarBlock) c).getSingleTokenMatch() == null) {
					return true;
				}
				if (c.getClass() == AltBlock.class) {
					AltBlock ab = (AltBlock) c;
					if (ab.compactTwoAlt && ab.deferredRule == null && ab.deferredLeftRecRule == null) {
						return true;
					}
				}
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt alt = c.alts.get(a);
						if (alt != null && usesAltVariable(alt.ops)) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static void packOps(OutputModelFactory factory, Target target, List<SrcOp> ops) {
		if (ops == null || ops.isEmpty()) {
			return;
		}
		// Recurse into nested blocks/choices first.
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof CodeBlockForAlt) {
				CodeBlockForAlt blk = (CodeBlockForAlt) op;
				packBlock(factory, target, blk);
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (c instanceof LL1StarBlockSingleAlt) {
					LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) c;
					star.compactForLoop = star.getFusedSyncLaVar() != null
						&& star.getFusedIterSyncLaVar() != null
						&& !containsAction(star.alts);
				}
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						packBlock(factory, target, c.alts.get(a));
					}
				}
			}
		}
	}

	private static boolean containsAction(List<CodeBlockForAlt> alts) {
		if (alts == null) {
			return false;
		}
		for (int i = 0, n = alts.size(); i < n; i++) {
			CodeBlockForAlt blk = alts.get(i);
			if (blk != null && containsActionOps(blk.ops)) {
				return true;
			}
		}
		return false;
	}

	private static boolean containsActionOps(List<SrcOp> ops) {
		if (ops == null) {
			return false;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof Action) {
				return true;
			}
			if (op instanceof CodeBlockForAlt && containsActionOps(((CodeBlockForAlt) op).ops)) {
				return true;
			}
			if (op instanceof Choice && containsAction(((Choice) op).alts)) {
				return true;
			}
		}
		return false;
	}

	private static void packBlock(OutputModelFactory factory, Target target, CodeBlockForAlt blk) {
		if (blk == null || blk.ops == null || blk.ops.isEmpty()) {
			return;
		}
		packOps(factory, target, blk.ops);

		List<SrcOp> src = blk.ops;
		int n = src.size();
		if (n >= 2) {
			List<SrcOp> out = null;
			int i = 0;
			while (i < n) {
				int est = estimateSimpleOpWidth(target, src.get(i));
				if (est > 0 && i + 1 < n) {
					int nextEst = estimateSimpleOpWidth(target, src.get(i + 1));
					if (nextEst > 0 && est + 1 + nextEst <= MAX_LINE_CHARS) {
						if (out == null) {
							out = new ArrayList<SrcOp>(n);
							for (int k = 0; k < i; k++) {
								out.add(src.get(k));
							}
						}
						List<SrcOp> group = new ArrayList<SrcOp>(MAX_GROUP_OPS);
						group.add(src.get(i));
						int width = est;
						int j = i + 1;
						while (j < n && group.size() < MAX_GROUP_OPS) {
							int w = estimateSimpleOpWidth(target, src.get(j));
							if (w <= 0 || width + 1 + w > MAX_LINE_CHARS) {
								break;
							}
							group.add(src.get(j));
							width += 1 + w;
							j++;
						}
						out.add(new InlineOpGroup(factory, group));
						i = j;
						continue;
					}
				}
				if (out != null) {
					out.add(src.get(i));
				}
				i++;
			}
			if (out != null) {
				blk.ops = out;
			}
		}

		if (blk.omitBraces && (blk.locals == null || blk.locals.isEmpty()) && !blk.ops.isEmpty()) {
			SrcOp last = blk.ops.get(blk.ops.size() - 1);
			if (last instanceof InlineOpGroup || estimateSimpleOpWidth(target, last) > 0) {
				blk.inlineBreak = true;
			}
		}
	}

	/**
	 * Returns a positive estimated character width if {@code op} is guaranteed
	 * to render as a single comment-free Java statement suitable for inline
	 * grouping under {@code target}'s enabled codegen capabilities, or {@code 0}
	 * if it must remain on its own line.
	 */
	private static int estimateSimpleOpWidth(Target target, SrcOp op) {
		if (op == null) {
			return 0;
		}
		Class<?> cls = op.getClass();
		if (cls == MatchToken.class) {
			MatchToken m = (MatchToken) op;
			if (!m.verifiedLL1 && !target.supportsFusedStateMatch()) {
				return 0;
			}
			int labelLen = (m.labels != null && !m.labels.isEmpty()) ? 24 * m.labels.size() : 0;
			int nameLen = m.name != null ? m.name.length() : 8;
			return 22 + nameLen + labelLen;
		}
		if (cls == Wildcard.class) {
			return target.supportsFusedStateMatch() ? 28 : 0;
		}
		if (cls == MatchSet.class) {
			MatchSet ms = (MatchSet) op;
			if (ms.verifiedLL1) {
				return 24;
			}
			if (!target.supportsFusedStateMatch()) {
				return 0;
			}
			if (ms.compactSetT1 != null) {
				return 44 + ms.compactSetT1.length() + (ms.compactSetT2 != null ? ms.compactSetT2.length() : 8);
			}
			if (ms.compactSetBitset != null && ms.compactSetBitset.ttypes != null) {
				return target.supportsCompactBitmaskTests()
					? (48 + 19)
					: (48 + 16 * ms.compactSetBitset.ttypes.size());
			}
			return 0;
		}
		if (cls == InvokeRule.class) {
			if (!target.supportsCompactAltBlocks()) {
				return 0;
			}
			InvokeRule r = (InvokeRule) op;
			// Skip rule calls with arbitrary user arg expressions (may contain // comments or newlines).
			if (r.argExprsChunks != null && !r.argExprsChunks.isEmpty()) {
				return 0;
			}
			int labelLen = (r.labels != null && !r.labels.isEmpty()) ? 24 * r.labels.size() : 0;
			int nameLen = r.name != null ? r.name.length() : 8;
			return 20 + nameLen + labelLen;
		}
		if (cls == LL1OptionalBlockSingleAlt.class) {
			LL1OptionalBlockSingleAlt opt = (LL1OptionalBlockSingleAlt) op;
			if (opt.getSingleTokenMatch() != null) {
				String n = opt.getSingleTokenMatch().name;
				return 28 + (n != null ? n.length() : 8);
			}
			return 0;
		}
		if (cls == OptionalBlock.class) {
			OptionalBlock opt = (OptionalBlock) op;
			if (opt.getSingleTokenMatch() != null) {
				String n = opt.getSingleTokenMatch().name;
				return 42 + (n != null ? n.length() : 8);
			}
			return 0;
		}
		return 0;
	}
}
