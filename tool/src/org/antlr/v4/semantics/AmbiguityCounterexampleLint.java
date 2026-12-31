/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.analysis.AtnConflictWitnessFinder;
import org.antlr.v4.analysis.ConflictWitnessVerifier;
import org.antlr.v4.analysis.MinDerivationTable;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/**
 * Strictly opt-in ({@code -diag-ambiguity} / {@code -perf-lint}) static
 * ambiguity and SLL-to-LL counterexample diagnostic pass ({@code PL106},
 * {@code PL107}, {@code NG6} Part A).
 *
 * <p>Emits every diagnostic strictly through {@link org.antlr.v4.tool.ErrorManager#info(String)}
 * so {@code -Werror} never fails existing grammars, and prints dual derivation
 * trees under {@code -diag-ambiguity} for verified ambiguities.</p>
 *
 * @since 4.13.2.25
 */
public final class AmbiguityCounterexampleLint implements PerfLintPass {

	/**
	 * Standalone entry point invoked by {@link org.antlr.v4.Tool} when
	 * {@code -diag-ambiguity} is enabled.
	 *
	 * @param g processed parser or combined grammar
	 * @return number of verified conflict reports emitted
	 * @since 4.13.2.25
	 */
	public static int diagnose(Grammar g) {
		if (g == null || g.isLexer() || g.atn == null || g.rules == null) {
			return 0;
		}
		MinDerivationTable minTable = MinDerivationTable.build(g);
		List<AtnConflictWitnessFinder.CandidateWitness> candidates =
			AtnConflictWitnessFinder.findCandidates(g, minTable);
		List<ConflictWitnessVerifier.VerificationResult> verified =
			ConflictWitnessVerifier.verifyAll(g, candidates);
		int count = 0;
		for (int i = 0, n = verified.size(); i < n; i++) {
			ConflictWitnessVerifier.VerificationResult r = verified.get(i);
			if (r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY) {
				count++;
				if (g.tool != null && g.tool.errMgr != null) {
					g.tool.errMgr.info(formatMessage("PL106", g, r, true));
				}
			}
			else if (r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_SLL_TO_LL_CONFLICT) {
				count++;
				if (g.tool != null && g.tool.errMgr != null) {
					g.tool.errMgr.info(formatMessage("PL107", g, r, false));
				}
			}
		}
		return count;
	}

	@Override
	public boolean appliesTo(Grammar g) {
		return g != null && !g.isLexer() && g.atn != null && g.rules != null;
	}

	@Override
	public void run(Grammar g, PerfLintReport report) {
		MinDerivationTable minTable = MinDerivationTable.build(g);
		List<AtnConflictWitnessFinder.CandidateWitness> candidates =
			AtnConflictWitnessFinder.findCandidates(g, minTable);
		if (candidates.isEmpty()) {
			return;
		}
		List<ConflictWitnessVerifier.VerificationResult> verified =
			ConflictWitnessVerifier.verifyAll(g, candidates);
		for (int i = 0, n = verified.size(); i < n; i++) {
			ConflictWitnessVerifier.VerificationResult r = verified.get(i);
			DecisionState ds = r.candidate.decision;
			Rule rule = ds.ruleIndex >= 0 ? g.getRule(ds.ruleIndex) : null;
			GrammarAST loc = (rule != null && rule.ast != null && rule.ast.getChildCount() > 0)
				? (GrammarAST) rule.ast.getChild(0) : (rule != null ? rule.ast : null);
			if (r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY) {
				report.add("PL106", loc, formatBody(g, r, false));
			}
			else if (r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_SLL_TO_LL_CONFLICT) {
				report.add("PL107", loc, formatBody(g, r, false));
			}
		}
	}

	private static String formatMessage(String code,
										Grammar g,
										ConflictWitnessVerifier.VerificationResult r,
										boolean includeTrees)
	{
		String file = g.fileName != null ? g.fileName : g.name;
		StringBuilder sb = new StringBuilder(160);
		sb.append("diag-ambiguity(").append(code).append("): ").append(file).append(": ")
			.append(formatBody(g, r, includeTrees));
		return sb.toString();
	}

	private static String formatBody(Grammar g,
									 ConflictWitnessVerifier.VerificationResult r,
									 boolean includeTrees)
	{
		DecisionState ds = r.candidate.decision;
		Rule rule = ds.ruleIndex >= 0 ? g.getRule(ds.ruleIndex) : null;
		String ruleName = rule != null ? rule.name : ("rule_" + ds.ruleIndex);
		String kind = r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY
			? "verified static ambiguity"
			: "verified SLL-to-LL full-context failover";
		String scope = r.tokenLevelOnly ? "token-level witness" : "lexer-realizable witness";
		StringBuilder sb = new StringBuilder(128);
		sb.append(kind).append(" at decision ").append(ds.decision)
			.append(" in rule ").append(ruleName)
			.append(" (alts ").append(r.candidate.conflictingAlts)
			.append(", ").append(scope).append(": ")
			.append(r.witnessDisplay).append(')');
		if (includeTrees && r.derivationTrees != null && r.derivationTrees.size() >= 2) {
			sb.append("\n  derivation 1: ").append(r.derivationTrees.get(0));
			sb.append("\n  derivation 2: ").append(r.derivationTrees.get(1));
		}
		return sb.toString();
	}
}
