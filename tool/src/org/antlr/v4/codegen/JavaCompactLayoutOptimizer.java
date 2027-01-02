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
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;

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
					if ((ab.compactTwoAlt || ab.hoistedOuterAlt || ab.hoistedRecRuleName != null)
							&& ab.deferredRule == null && ab.deferredLeftRecRule == null) {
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
			if (m.softKeywordText == null && !m.verifiedLL1 && !target.supportsFusedStateMatch()) {
				return 0;
			}
			int labelLen = (m.labels != null && !m.labels.isEmpty()) ? 24 * m.labels.size() : 0;
			int nameLen = m.name != null ? m.name.length() : 8;
			int kwLen = m.softKeywordText != null ? m.softKeywordText.length() + 4 : 0;
			return 22 + nameLen + labelLen + kwLen;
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

	/**
	 * Fast zero-classload pre-filter returning {@code true} only when
	 * {@code ops} contains an exact {@link LL1AltBlock} with {@code >= 4}
	 * switch arms, {@code >= 15} total cases, a single arm of {@code >= 10}
	 * labels, and sparse {@code lookupswitch} span (necessary preconditions
	 * for {@link CompactSwitchOptimizer}).
	 *
	 * @param ops rule operation list
	 * @param g owning grammar containing {@code decisionLOOK}
	 * @return {@code true} if {@link CompactSwitchOptimizer} may apply
	 */
	static boolean hasCandidateSparseSwitch(List<? extends SrcOp> ops, Grammar g) {
		if (ops == null || g == null || g.decisionLOOK == null) return false;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof InlineOpGroup && hasCandidateSparseSwitch(((InlineOpGroup) op).ops, g)) return true;
			if (op instanceof CodeBlockForAlt && hasCandidateSparseSwitch(((CodeBlockForAlt) op).ops, g)) return true;
			if (op instanceof Choice) {
				Choice c = (Choice) op;
				if (c.getClass() == LL1AltBlock.class && isSparseSwitchCandidate((LL1AltBlock) c, g)) return true;
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt alt = c.alts.get(a);
						if (alt != null && hasCandidateSparseSwitch(alt.ops, g)) return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean isSparseSwitchCandidate(LL1AltBlock ll1, Grammar g) {
		if ((ll1.altTests != null && !ll1.altTests.isEmpty())
				|| ll1.alts == null || ll1.alts.size() < 4
				|| ll1.altLook == null || ll1.altLook.size() != ll1.alts.size()
				|| ll1.decision < 0 || ll1.decision >= g.decisionLOOK.size()) {
			return false;
		}
		IntervalSet[] sets = g.decisionLOOK.get(ll1.decision);
		if (sets == null || sets.length < ll1.alts.size()) return false;
		int total = 0;
		int maxArm = 0;
		int minTok = Integer.MAX_VALUE;
		int maxTok = Integer.MIN_VALUE;
		for (int k = 0, kn = ll1.alts.size(); k < kn; k++) {
			IntervalSet s = sets[k];
			if (s == null || s.isNil()) return false;
			int sz = s.size();
			total += sz;
			if (sz > maxArm) maxArm = sz;
			int lo = s.getMinElement();
			int hi = s.getMaxElement();
			if (lo < minTok) minTok = lo;
			if (hi > maxTok) maxTok = hi;
		}
		long span = (long) maxTok - (long) minTok + 1L;
		return total >= 15 && maxArm >= 10 && span + 5L > 3L + 2L * total;
	}

	/**
	 * Fast zero-classload pre-filter returning {@code true} only when
	 * {@code ops} contains a non-deferred, unlabeled, preamble-free exact
	 * {@link AltBlock} or non-single-token {@link OptionalBlock} eligible for
	 * {@link BoundedLL2Optimizer}.
	 *
	 * @param ops rule operation list
	 * @return {@code true} if {@link BoundedLL2Optimizer} should evaluate the rule
	 */
	static boolean hasCandidateLl2Block(List<? extends SrcOp> ops) {
		if (ops == null) return false;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof InlineOpGroup && hasCandidateLl2Block(((InlineOpGroup) op).ops)) return true;
			if (op instanceof CodeBlockForAlt && hasCandidateLl2Block(((CodeBlockForAlt) op).ops)) return true;
			if (op instanceof Choice) {
				Choice c = (Choice) op;
				Class<?> cls = c.getClass();
				if ((cls == AltBlock.class || cls == OptionalBlock.class)
						&& c.label == null && (c.preamble == null || c.preamble.isEmpty())
						&& ((AltBlock) c).deferredRule == null && ((AltBlock) c).deferredLeftRecRule == null
						&& (cls != OptionalBlock.class || ((OptionalBlock) c).getSingleTokenMatch() == null)) {
					return true;
				}
				if (cls == StarBlock.class
						&& c.label == null && (c.preamble == null || c.preamble.isEmpty())
						&& ((StarBlock) c).getSingleTokenMatch() == null
						&& ((StarBlock) c).directPrecSwitch == null) {
					return true;
				}
				if (c instanceof LL1AltBlock && ((LL1AltBlock) c).defaultArmAlt != null
						&& hasCandidateLl2Block(((LL1AltBlock) c).defaultArmAlt.ops)) {
					return true;
				}
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt alt = c.alts.get(a);
						if (alt != null && hasCandidateLl2Block(alt.ops)) return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Conservative upper-bound pre-filter returning {@code true} only when
	 * {@code rf}'s bytecode size could possibly reach {@code 6,000 B}, avoiding
	 * classloading {@link HugeRuleOutliner} and {@link RuleBytecodeEstimator}
	 * on normal-sized rules.
	 *
	 * @param rf post-optimizer rule output model
	 * @return {@code true} if {@link HugeRuleOutliner} should evaluate {@code rf}
	 */
	static boolean mightReachHugeLimit(RuleFunction rf) {
		int[] budget = new int[]{ 120 + (rf.exceptions != null ? rf.exceptions.size() * 28 : 0) };
		if (rf.finallyAction != null) accumulateUpperBound(rf.finallyAction, budget);
		accumulateOpsUpperBound(rf.code, budget);
		if (budget[0] < 6000) accumulateOpsUpperBound(rf.postamble, budget);
		return budget[0] >= 6000;
	}

	private static void accumulateOpsUpperBound(List<? extends SrcOp> ops, int[] budget) {
		if (ops == null) return;
		for (int i = 0, n = ops.size(); i < n && budget[0] < 6000; i++) {
			accumulateUpperBound(ops.get(i), budget);
		}
	}

	private static void accumulateUpperBound(SrcOp op, int[] budget) {
		if (op == null || budget[0] >= 6000) return;
		if (op instanceof InlineOpGroup) {
			accumulateOpsUpperBound(((InlineOpGroup) op).ops, budget);
		}
		else if (op instanceof CodeBlockForAlt) {
			CodeBlockForAlt blk = (CodeBlockForAlt) op;
			budget[0] += 36;
			accumulateOpsUpperBound(blk.preamble, budget);
			accumulateOpsUpperBound(blk.ops, budget);
		}
		else if (op instanceof Choice) {
			Choice c = (Choice) op;
			budget[0] += 64;
			if (c instanceof LL1AltBlock) {
				LL1AltBlock ll1 = (LL1AltBlock) c;
				if (ll1.altTests != null && !ll1.altTests.isEmpty()) {
					for (int i = 0, n = ll1.altTests.size(); i < n; i++) {
						budget[0] += testSetUpperBound(ll1.altTests.get(i)) + 6;
					}
				}
				else if (ll1.altLook != null) {
					for (int i = 0, n = ll1.altLook.size(); i < n; i++) {
						budget[0] += ll1.altLook.get(i).length * 9 + 4;
					}
				}
				if (ll1.defaultArmTest != null) {
					budget[0] += testSetUpperBound(ll1.defaultArmTest) + 4;
					accumulateUpperBound(ll1.defaultArmAlt, budget);
				}
			}
			else if (c instanceof LL1OptionalBlockSingleAlt && ((LL1OptionalBlockSingleAlt) c).expr instanceof TestSetInline) {
				budget[0] += testSetUpperBound((TestSetInline) ((LL1OptionalBlockSingleAlt) c).expr);
			}
			else if (c instanceof LL1StarBlockSingleAlt && ((LL1StarBlockSingleAlt) c).loopExpr instanceof TestSetInline) {
				budget[0] += testSetUpperBound((TestSetInline) ((LL1StarBlockSingleAlt) c).loopExpr);
			}
			else if (c instanceof LL1PlusBlockSingleAlt && ((LL1PlusBlockSingleAlt) c).loopExpr instanceof TestSetInline) {
				budget[0] += testSetUpperBound((TestSetInline) ((LL1PlusBlockSingleAlt) c).loopExpr);
			}
			accumulateOpsUpperBound(c.preamble, budget);
			accumulateOpsUpperBound(c.alts, budget);
		}
		else if (op instanceof MatchSet) {
			budget[0] += 28 + testSetUpperBound(((MatchSet) op).expr);
		}
		else if (op instanceof Action) {
			budget[0] += 16 + actionChars(((Action) op).chunks) / 2;
		}
		else {
			budget[0] += 24;
		}
	}

	private static int testSetUpperBound(TestSetInline s) {
		if (s == null) return 0;
		int b = 0;
		if (s.bitsets != null) {
			for (int i = 0; i < s.bitsets.length; i++) {
				TestSetInline.Bitset bs = s.bitsets[i];
				int cnt = bs.ttypes.size();
				b += cnt <= 2 ? cnt * 6 : (s.compactBitmaskTests ? 12 : 22 + cnt * 6);
			}
		}
		if (s.ranges != null) b += s.ranges.length * 16;
		return b;
	}

	/**
	 * Hoists invariant unlabeled left-recursive {@code pushNewRecursionContext}
	 * prologues and unlabeled non-LL(1) {@code enterOuterAlt(_localctx, _alt)}
	 * calls out of switch arms when {@link Target#supportsCompactRuleDispatch()}
	 * is enabled.
	 *
	 * @param factory active output-model factory
	 * @param function rule function whose output model is being optimized
	 */
	static void hoistCompactRuleDispatch(OutputModelFactory factory, RuleFunction function) {
		if (function instanceof LeftRecursiveRuleFunction && function.rule instanceof LeftRecursiveRule) {
			tryHoistLeftRecPush(factory, (LeftRecursiveRuleFunction) function, (LeftRecursiveRule) function.rule);
		}
		hoistOuterAltBlocks(function.code, function);
	}

	private static void tryHoistLeftRecPush(OutputModelFactory factory,
											LeftRecursiveRuleFunction function,
											LeftRecursiveRule lr)
	{
		if (lr.recOpAlts == null || lr.recOpAlts.size() < 2 || function.code == null || function.code.isEmpty()) {
			return;
		}
		for (LeftRecursiveRuleAltInfo altInfo : lr.recOpAlts.values()) {
			if (altInfo == null || altInfo.altLabel != null
					|| (altInfo.leftRecursiveRuleRefLabel != null && !altInfo.leftRecursiveRuleRefLabel.isEmpty())) {
				return;
			}
		}
		StarBlock opStar = findLeftRecOpStar(function.code);
		if (opStar == null || opStar.alts == null) {
			return;
		}
		Target target = factory.getTarget();
		String ctxName = target.getRuleFunctionContextStructName(function);
		String ctxPrefix = SplitParserCodeGenSupport.getContextPrefix(factory);
		String expectedDirect = "_localctx = new " + ctxPrefix + ctxName
			+ "(_parentctx, _parentState);\npushNewRecursionContext(_localctx, _startState, RULE_" + lr.name + ");";
		int opCount = lr.recOpAlts.size();
		if (opStar.directPrecSwitch != null) {
			if (opStar.alts.size() == opCount && allArmsStartWithRecPush(opStar.alts, expectedDirect, lr.name, ctxName)) {
				stripFirstOp(opStar.alts);
				opStar.hoistedRecRuleName = lr.name;
				opStar.hoistedRecCtxType = ctxName;
			}
			return;
		}
		if (opStar.alts.size() == 1 && opStar.alts.get(0) != null && opStar.alts.get(0).ops != null
				&& !opStar.alts.get(0).ops.isEmpty()) {
			SrcOp inner = opStar.alts.get(0).ops.get(0);
			if (inner != null && inner.getClass() == AltBlock.class) {
				AltBlock ab = (AltBlock) inner;
				if (!ab.compactTwoAlt && ab.deferredRule == null && ab.deferredLeftRecRule == null
						&& ab.label == null && (ab.preamble == null || ab.preamble.isEmpty())
						&& ab.alts != null && ab.alts.size() == opCount
						&& allArmsStartWithRecPush(ab.alts, expectedDirect, lr.name, ctxName)) {
					stripFirstOp(ab.alts);
					ab.hoistedRecRuleName = lr.name;
					ab.hoistedRecCtxType = ctxName;
					function.hasLookaheadBlock = true;
				}
			}
		}
	}

	private static StarBlock findLeftRecOpStar(List<SrcOp> code) {
		if (code.get(0) instanceof CodeBlockForAlt) {
			List<SrcOp> ops = ((CodeBlockForAlt) code.get(0)).ops;
			if (ops != null) {
				for (int i = 0, n = ops.size(); i < n; i++) {
					if (ops.get(i) instanceof StarBlock) {
						return (StarBlock) ops.get(i);
					}
				}
			}
		}
		return null;
	}

	private static boolean allArmsStartWithRecPush(List<CodeBlockForAlt> alts,
												   String expectedDirect,
												   String ruleName,
												   String ctxName)
	{
		for (int i = 0, n = alts.size(); i < n; i++) {
			CodeBlockForAlt arm = alts.get(i);
			if (arm == null || (arm.locals != null && !arm.locals.isEmpty())
					|| (arm.preamble != null && !arm.preamble.isEmpty())
					|| arm.ops == null || arm.ops.isEmpty()) {
				return false;
			}
			if (!isExactUnlabeledRecPush(arm.ops.get(0), expectedDirect, ruleName, ctxName)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isExactUnlabeledRecPush(SrcOp op, String expectedDirect, String ruleName, String ctxName) {
		if (op == null || op.getClass() != Action.class) {
			return false;
		}
		Action action = (Action) op;
		if (action.chunks == null || action.chunks.size() != 1) {
			return false;
		}
		ActionChunk ch = action.chunks.get(0);
		if (ch instanceof DirectJavaTemplateText) {
			return expectedDirect.equals(((DirectJavaTemplateText) ch).text);
		}
		if (ch instanceof ActionTemplate) {
			return isUnlabeledRecStartTemplate((ActionTemplate) ch, ruleName, ctxName);
		}
		return false;
	}

	private static boolean isUnlabeledRecStartTemplate(ActionTemplate at, String ruleName, String ctxName) {
		if (at.st == null) {
			return false;
		}
		String name = at.st.getName();
		if (name == null || !("recRuleAltStartAction".equals(name) || name.endsWith("/recRuleAltStartAction"))) {
			return false;
		}
		Object lbl = at.st.getAttribute("label");
		return (lbl == null || "".equals(lbl))
			&& ruleName.equals(at.st.getAttribute("ruleName"))
			&& ctxName.equals(at.st.getAttribute("ctxName"));
	}

	private static void stripFirstOp(List<CodeBlockForAlt> alts) {
		for (int i = 0, n = alts.size(); i < n; i++) {
			alts.get(i).ops.remove(0);
		}
	}

	private static void hoistOuterAltBlocks(List<SrcOp> ops, RuleFunction function) {
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op != null && op.getClass() == AltBlock.class) {
				AltBlock ab = (AltBlock) op;
				if (isEligibleHoistedOuterAltBlock(ab)) {
					ab.hoistedOuterAlt = true;
					function.hasLookaheadBlock = true;
					for (int a = 0, an = ab.alts.size(); a < an; a++) {
						((CodeBlockForOuterMostAlt) ab.alts.get(a)).entryKind = OuterAltEntryKind.HOISTED_ALT;
					}
				}
			}
		}
	}

	private static boolean isEligibleHoistedOuterAltBlock(AltBlock ab) {
		if (ab.compactTwoAlt || ab.deferredRule != null || ab.deferredLeftRecRule != null
				|| ab.label != null || (ab.preamble != null && !ab.preamble.isEmpty())
				|| ab.alts == null || ab.alts.size() < 3) {
			return false;
		}
		for (int i = 0, n = ab.alts.size(); i < n; i++) {
			CodeBlockForAlt arm = ab.alts.get(i);
			if (!(arm instanceof CodeBlockForOuterMostAlt)) {
				return false;
			}
			CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) arm;
			if (oa.altLabel != null || oa.entryKind != OuterAltEntryKind.STANDARD
					|| oa.alt == null || oa.alt.altNum != i + 1
					|| (oa.locals != null && !oa.locals.isEmpty())
					|| (oa.preamble != null && !oa.preamble.isEmpty())) {
				return false;
			}
		}
		return true;
	}

	private static int actionChars(List<ActionChunk> chunks) {
		if (chunks == null) return 0;
		int chars = 0;
		for (int i = 0, n = chunks.size(); i < n; i++) {
			ActionChunk c = chunks.get(i);
			if (c instanceof DirectJavaTemplateText || c instanceof ActionTemplate) {
				chars += 24;
			}
			else {
				chars += (c instanceof ActionText && ((ActionText) c).text != null)
					? ((ActionText) c).text.length() : 16;
			}
		}
		return chars;
	}
}
