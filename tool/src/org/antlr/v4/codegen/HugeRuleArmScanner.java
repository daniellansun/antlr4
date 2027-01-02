/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only switch-arm candidate collector, soundness analyzer, and
 * collision-proof helper-name allocator for {@link HugeRuleOutliner}.
 *
 * <p>Enforces all outlining soundness invariants: skips leading synthetic
 * left-recursive context-setup actions ({@link DirectJavaTemplateText} or
 * {@link ActionTemplate}) and leading direct-precedence {@link SemPred}s so
 * {@code _localctx}/{@code _prevctx} allocation stays in the caller, and
 * rejects any suffix containing user actions, rule-call arguments, non-direct
 * predicates, local labels, non-{@code _la} captures, or deferred-retry
 * {@code continue;} control flow.</p>
 */
final class HugeRuleArmScanner {
	private HugeRuleArmScanner() {
	}

	/**
	 * Collects all sound switch-arm outlining candidates from {@code ops}.
	 *
	 * @param ops rule or block operation list to inspect
	 * @param g owning parser grammar for bytecode estimation
	 * @param out destination list of eligible arm candidates
	 */
	static void collectCandidates(List<? extends SrcOp> ops, Grammar g, List<ArmCandidate> out) {
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof CodeBlockForAlt) {
				collectCandidates(((CodeBlockForAlt) op).ops, g, out);
			}
			else if (op instanceof Choice) {
				Choice c = (Choice) op;
				boolean isSwitch = isSwitchChoice(c);
				if (c.alts != null) {
					for (int a = 0, an = c.alts.size(); a < an; a++) {
						CodeBlockForAlt arm = c.alts.get(a);
						if (arm == null) {
							continue;
						}
						if (isSwitch) {
							inspectSwitchArm(arm, g, out);
						}
						else {
							collectCandidates(arm.ops, g, out);
						}
					}
				}
				if (c instanceof LL1AltBlock && ((LL1AltBlock) c).defaultArmAlt != null) {
					inspectSwitchArm(((LL1AltBlock) c).defaultArmAlt, g, out);
				}
			}
		}
	}

	private static boolean isSwitchChoice(Choice c) {
		if (c instanceof LL1AltBlock) {
			LL1AltBlock ll1 = (LL1AltBlock) c;
			return ll1.altTests == null || ll1.altTests.isEmpty();
		}
		if (c instanceof PlusBlock || c instanceof OptionalBlock) {
			return c.alts != null && c.alts.size() > 1;
		}
		if (c instanceof AltBlock) {
			return !((AltBlock) c).compactTwoAlt;
		}
		if (c instanceof StarBlock) {
			return ((StarBlock) c).directPrecSwitch != null;
		}
		return false;
	}

	private static void inspectSwitchArm(CodeBlockForAlt arm, Grammar g, List<ArmCandidate> out) {
		if (arm.ops == null || arm.ops.isEmpty()) {
			return;
		}
		if ((arm.locals != null && !arm.locals.isEmpty())
				|| (arm.preamble != null && !arm.preamble.isEmpty())) {
			collectCandidates(arm.ops, g, out);
			return;
		}
		int splitIdx = findSafeSplitIndex(arm.ops);
		if (splitIdx >= arm.ops.size()) {
			return;
		}
		List<SrcOp> suffix = arm.ops.subList(splitIdx, arm.ops.size());
		ScanInfo info = new ScanInfo();
		if (!scanSafeToOutline(suffix, info)) {
			collectCandidates(arm.ops, g, out);
			return;
		}
		int suffixBytes = RuleBytecodeEstimator.estimateOps(suffix, g);
		if (suffixBytes < HugeRuleOutliner.MIN_OUTLINE_ARM_BYTES) {
			return;
		}
		if (suffixBytes > HugeRuleOutliner.MAX_HELPER_BYTES) {
			int before = out.size();
			collectCandidates(suffix, g, out);
			if (out.size() > before) {
				return;
			}
		}
		out.add(new ArmCandidate(arm, splitIdx, suffixBytes, info, out.size()));
	}

	/**
	 * Advances past leading synthetic left-recursive context-setup actions
	 * ({@link DirectJavaTemplateText} or {@link ActionTemplate}) and leading
	 * direct-precedence {@link SemPred}s so {@code _localctx}/{@code _prevctx}
	 * allocation stays in the caller.
	 */
	private static int findSafeSplitIndex(List<SrcOp> ops) {
		int idx = 0;
		for (int n = ops.size(); idx < n; idx++) {
			SrcOp op = ops.get(idx);
			if (!isSyntheticLeftRecAction(op) && !isPrecedenceSemPred(op)) {
				break;
			}
		}
		return idx;
	}

	private static boolean isSyntheticLeftRecAction(SrcOp op) {
		if (op == null || op.getClass() != Action.class) {
			return false;
		}
		Action act = (Action) op;
		if (act.chunks == null || act.chunks.size() != 1) {
			return false;
		}
		ActionChunk ch = act.chunks.get(0);
		return ch instanceof DirectJavaTemplateText || ch instanceof ActionTemplate;
	}

	private static boolean isPrecedenceSemPred(SrcOp op) {
		if (!(op instanceof SemPred)) {
			return false;
		}
		SemPred sp = (SemPred) op;
		return sp.hasDirectPrecedence && (sp.failChunks == null || sp.failChunks.isEmpty());
	}

	private static boolean scanSafeToOutline(List<? extends SrcOp> ops, ScanInfo info) {
		if (ops == null) {
			return true;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof SemPred) {
				if (!isPrecedenceSemPred(op)) {
					return false;
				}
				info.needsPrecParam = true;
			}
			else if (op instanceof Action
					|| op instanceof CaptureNextToken || op instanceof Sync) {
				return false;
			}
			else if (op instanceof MatchToken) {
				MatchToken m = (MatchToken) op;
				if (hasLocalLabel(m.labels)) {
					return false;
				}
				if (op instanceof MatchSet) {
					MatchSet ms = (MatchSet) op;
					if (op instanceof MatchNotSet
							|| (!ms.verifiedLL1 && ms.compactSetT1 == null && ms.compactSetBitset == null)) {
						if (!requireLaVar(ms.expr, info)) {
							return false;
						}
					}
				}
			}
			else if (op instanceof InvokeRule) {
				InvokeRule r = (InvokeRule) op;
				if (hasLocalLabel(r.getLabels())
						|| (r.argExprsChunks != null && !r.argExprsChunks.isEmpty())) {
					return false;
				}
			}
			else if (op instanceof AddToLabelList) {
				Decl lbl = ((AddToLabelList) op).label;
				if (lbl != null && lbl.isLocal) {
					return false;
				}
			}
			else if (op instanceof CaptureNextTokenType) {
				if (!"_la".equals(((CaptureNextTokenType) op).varName)) {
					return false;
				}
				info.needsLaLocal = true;
			}
			else if (op instanceof TestSetInline) {
				if (!requireLaVar((TestSetInline) op, info)) {
					return false;
				}
			}
			else if (op instanceof InlineOpGroup) {
				if (!scanSafeToOutline(((InlineOpGroup) op).ops, info)) {
					return false;
				}
			}
			else if (op instanceof CodeBlockForAlt) {
				CodeBlockForAlt blk = (CodeBlockForAlt) op;
				if ((blk.locals != null && !blk.locals.isEmpty())
						|| !scanSafeToOutline(blk.preamble, info)
						|| !scanSafeToOutline(blk.ops, info)) {
					return false;
				}
			}
			else if (op instanceof Choice && !scanChoiceSafe((Choice) op, info)) {
				return false;
			}
		}
		return true;
	}

	private static boolean scanChoiceSafe(Choice c, ScanInfo info) {
		if (c.label != null && c.label.isLocal) {
			return false;
		}
		if (c instanceof LL1AltBlock) {
			LL1AltBlock ll1 = (LL1AltBlock) c;
			if (ll1.deferredRule != null || ll1.deferredSync) {
				return false;
			}
			if (ll1.altTests != null) {
				for (int i = 0, n = ll1.altTests.size(); i < n; i++) {
					if (!requireLaVar(ll1.altTests.get(i), info)) {
						return false;
					}
				}
			}
			if (ll1.defaultArmTest != null && !requireLaVar(ll1.defaultArmTest, info)) {
				return false;
			}
			if (ll1.defaultArmAlt != null && !scanSafeToOutline(ll1.defaultArmAlt.ops, info)) {
				return false;
			}
		}
		else if (c instanceof LL1OptionalBlockSingleAlt) {
			LL1OptionalBlockSingleAlt opt = (LL1OptionalBlockSingleAlt) c;
			if (opt.getSingleTokenMatch() == null) {
				if (!requireFusedLa(opt.getFusedSyncLaVar(), info)) {
					return false;
				}
				if (opt.expr instanceof TestSetInline && !requireLaVar((TestSetInline) opt.expr, info)) {
					return false;
				}
			}
		}
		else if (c instanceof LL1StarBlockSingleAlt) {
			LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) c;
			if (star.getSingleTokenMatch() == null) {
				if (!requireFusedLa(star.getFusedSyncLaVar(), info)
						|| !requireFusedLa(star.getFusedIterSyncLaVar(), info)
						|| !scanSafeToOutline(star.iteration, info)) {
					return false;
				}
				if (star.loopExpr instanceof TestSetInline && !requireLaVar((TestSetInline) star.loopExpr, info)) {
					return false;
				}
			}
		}
		else if (c instanceof LL1PlusBlockSingleAlt) {
			LL1PlusBlockSingleAlt plus = (LL1PlusBlockSingleAlt) c;
			if (!requireFusedLa(plus.getFusedIterSyncLaVar(), info)
					|| !scanSafeToOutline(plus.iteration, info)) {
				return false;
			}
			if (plus.loopExpr instanceof TestSetInline && !requireLaVar((TestSetInline) plus.loopExpr, info)) {
				return false;
			}
		}
		else if (c instanceof AltBlock) {
			AltBlock ab = (AltBlock) c;
			if (ab.deferredRule != null || ab.deferredLeftRecRule != null || ab.hoistedRecRuleName != null) {
				return false;
			}
			if (ab.compactTwoAlt || ab.hoistedOuterAlt) {
				info.needsAltLocal = true;
			}
		}
		else if (c instanceof StarBlock) {
			StarBlock star = (StarBlock) c;
			if (star.hoistedRecRuleName != null) {
				return false;
			}
			if (star.getSingleTokenMatch() == null) {
				info.needsAltLocal = true;
				if (star.directPrecSwitch != null) {
					info.needsPrecParam = true;
				}
				if (!scanSafeToOutline(star.iteration, info)) {
					return false;
				}
			}
		}
		else if (c instanceof PlusBlock) {
			info.needsAltLocal = true;
		}
		return scanSafeToOutline(c.preamble, info) && scanSafeToOutline(c.alts, info);
	}

	private static boolean requireLaVar(TestSetInline s, ScanInfo info) {
		if (s != null && !"_la".equals(s.varName)) {
			return false;
		}
		info.needsLaLocal = true;
		return true;
	}

	private static boolean requireFusedLa(String var, ScanInfo info) {
		if (var == null) {
			return true;
		}
		if (!"_la".equals(var)) {
			return false;
		}
		info.needsLaLocal = true;
		return true;
	}

	private static boolean hasLocalLabel(Collection<Decl> labels) {
		if (labels == null || labels.isEmpty()) {
			return false;
		}
		for (Decl d : labels) {
			if (d != null && d.isLocal) {
				return true;
			}
		}
		return false;
	}

	static Set<String> buildReservedNames(Grammar g) {
		Set<String> reserved = new HashSet<String>();
		if (g.rules != null) {
			reserved.addAll(g.rules.keySet());
		}
		if (g.tokenNameToTypeMap != null) {
			reserved.addAll(g.tokenNameToTypeMap.keySet());
		}
		return reserved;
	}

	static String allocateName(String prefix, int startIdx, Set<String> reserved, Grammar g) {
		int n = startIdx;
		while (true) {
			String candidate = prefix + n;
			if (!reserved.contains(candidate) && !namedActionsMention(g, candidate)) {
				reserved.add(candidate);
				return candidate;
			}
			n++;
		}
	}

	static boolean namedActionsMention(Grammar g, String name) {
		if (g.namedActions == null || g.namedActions.isEmpty()) {
			return false;
		}
		for (ActionAST act : g.namedActions.values()) {
			if (act != null && JavaIdentifierScanner.containsIdentifier(act.getText(), name)) {
				return true;
			}
		}
		return false;
	}

	static final class ScanInfo {
		ScanInfo() {
		}

		boolean needsPrecParam;
		boolean needsLaLocal;
		boolean needsAltLocal;
	}

	static final class ArmCandidate {
		final CodeBlockForAlt arm;
		final int splitIdx;
		final int suffixBytes;
		final ScanInfo info;
		final int order;

		ArmCandidate(CodeBlockForAlt arm, int splitIdx, int suffixBytes, ScanInfo info, int order) {
			this.arm = arm;
			this.splitIdx = splitIdx;
			this.suffixBytes = suffixBytes;
			this.info = info;
			this.order = order;
		}
	}
}
