/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstCodeGenSupport.UnsupportedFlatOp;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.semantics.GrammarPredicateAllowList;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.PredAST;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Coordinator for opt-in compiled incremental {@code GreenCst} parser code
 * generation ({@link Target#supportsGreenCst()}, {@code -green-cst},
 * {@code NG10}/{@code NG11}).
 *
 * <p>Loaded lazily strictly when {@link Target#supportsGreenCst()} returns
 * {@code true} ({@code 0.00%} Cold Tool overhead when disabled). Enforces the
 * strict {@code P-1} incremental purity invariant (zero user actions, strictly
 * allow-listed forward-only semantic predicates, no {@code <rule>Green} method
 * or {@code _gc} local collisions, and {@link GreenSlab} 15-bit/14-bit packing
 * limits) before appending fully-qualified {@code <rule>Green()} /
 * {@code <rule>Green(IncrementalParseSession)} methods and private
 * {@code _<rule>_green} workers onto {@link Parser#flatCstMethods}.</p>
 *
 * @since 4.13.2.25
 */
final class GreenCstCodeGenSupport {

	private GreenCstCodeGenSupport() {
	}

	/**
	 * Populates opt-in {@code GreenCst} entry and worker methods on
	 * {@code parser} when {@code g} satisfies strict {@code P-1} purity and
	 * {@link GreenSlab} 29-bit packing limits.
	 *
	 * @param factory active output-model factory
	 * @param g processed parser or combined grammar
	 * @param parser parser output model being built
	 */
	static void populateGreenCst(OutputModelFactory factory, Grammar g, Parser parser) {
		if (factory == null || g == null || parser == null || g.isLexer() || parser.funcs == null) {
			return;
		}
		String skipReason = checkGreenEligibility(g);
		if (skipReason != null) {
			if (g.tool != null) {
				g.tool.info("Skipping -green-cst for grammar " + g.name + " (" + skipReason + ")");
			}
			return;
		}

		List<String> emitted = new ArrayList<String>(parser.funcs.size() * 3);
		try {
			for (int i = 0, n = parser.funcs.size(); i < n; i++) {
				DirectJavaGreenCstEmitter.emitRule(parser, g, parser.funcs.get(i), emitted);
			}
		}
		catch (UnsupportedFlatOp ex) {
			if (g.tool != null) {
				g.tool.info("Skipping -green-cst for grammar " + g.name + " (unsupported custom codegen operation)");
			}
			return;
		}
		catch (IOException ex) {
			throw new IllegalStateException("Unexpected IOException rendering GreenCst methods", ex);
		}

		if (!emitted.isEmpty()) {
			if (parser.flatCstMethods == null) {
				parser.flatCstMethods = emitted;
			}
			else {
				parser.flatCstMethods.addAll(emitted);
			}
		}
	}

	private static String checkGreenEligibility(Grammar g) {
		if (g.rules.size() > GreenSlab.MAX_RULE_INDEX + 1) {
			return "rule count " + g.rules.size() + " exceeds GreenSlab 15-bit cap " + (GreenSlab.MAX_RULE_INDEX + 1);
		}
		GrammarPredicateAllowList allowList = null;
		for (Rule r : g.rules.values()) {
			if (r == null) {
				continue;
			}
			int maxAlt = Math.max(r.numberOfAlts, r.getOriginalNumberOfAlts());
			if (maxAlt > GreenSlab.MAX_ALT_NUM) {
				return "rule " + r.name + " alt count " + maxAlt + " exceeds 14-bit cap";
			}
			if (g.rules.containsKey(r.name + "Green")) {
				return "rule " + r.name + " collides with rule '" + r.name + "Green'";
			}
			if ("_gc".equals(r.name) || "_session".equals(r.name)) {
				return "rule " + r.name + " collides with reserved GreenCst local";
			}
			if (r.actions != null) {
				for (int i = 0, n = r.actions.size(); i < n; i++) {
					ActionAST act = r.actions.get(i);
					if (act == null || JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(act)
							|| isSyntheticLeftRecPreambleAction(g, r, act)) {
						continue;
					}
					String text = act.getText();
					if (text != null && JavaIdentifierScanner.containsIdentifier(text, "_gc")) {
						return "rule " + r.name + " references reserved GreenCst local '_gc'";
					}
					if (!(act instanceof PredAST)) {
						return "rule " + r.name + " contains embedded action violating P-1 incremental purity";
					}
					if (allowList == null) {
						allowList = GrammarPredicateAllowList.forGrammar(g);
					}
					if (!allowList.isForwardOnlyAllowListed(text)) {
						return "rule " + r.name + " contains non-allow-listed or lookbehind predicate violating P-1";
					}
				}
			}
		}

		// Reuse strict FlatCst structural gate (no args, returns, locals, @init/@after/catch/finally, ctx-dep preds).
		FlatCstEligibilityAnalyzer.Result eligibility = FlatCstEligibilityAnalyzer.analyze(g);
		if (!eligibility.eligible) {
			if (!eligibility.reasons.isEmpty()) {
				FlatCstEligibilityAnalyzer.Reason first = eligibility.reasons.get(0);
				// Allow a rule named <r>Flat when only -green-cst is requested, since we checked <r>Green above.
				for (int i = 0, n = eligibility.reasons.size(); i < n; i++) {
					FlatCstEligibilityAnalyzer.Reason reason = eligibility.reasons.get(i);
					if (reason.detail == null || !reason.detail.startsWith("collides with rule '")) {
						String where = reason.ruleName != null ? ("rule " + reason.ruleName + ": ") : "";
						return where + reason.detail;
					}
				}
			}
			else {
				return "grammar ineligible for GreenCst";
			}
		}
		return null;
	}

	/**
	 * Matches strictly the single empty {@code {}} preamble action emitted by
	 * {@code LeftRecursiveRules.stg} at the entry of a left-recursive rule's
	 * primary block, matching {@code IncrementalParseSession.verifyAtnPurity}.
	 */
	private static boolean isSyntheticLeftRecPreambleAction(Grammar g, Rule r, ActionAST act) {
		if (!(r instanceof LeftRecursiveRule) || act instanceof PredAST || !"{}".equals(act.getText())) {
			return false;
		}
		if (g.atn == null || act.atnState == null || r.index < 0
				|| g.atn.ruleToStartState == null || r.index >= g.atn.ruleToStartState.length) {
			return false;
		}
		RuleStartState rs = g.atn.ruleToStartState[r.index];
		if (rs == null || !rs.isPrecedenceRule || rs.getNumberOfTransitions() == 0) {
			return false;
		}
		ATNState entry = rs.transition(0).target;
		if (entry == null) {
			return false;
		}
		if (entry instanceof org.antlr.v4.runtime.atn.BlockStartState) {
			return entry.getNumberOfTransitions() > 0 && entry.transition(0).target == act.atnState;
		}
		return entry == act.atnState;
	}
}
