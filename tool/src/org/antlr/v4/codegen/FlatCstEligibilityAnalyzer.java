/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only static eligibility analyzer for opt-in data-oriented flat-array
 * SoA CST code generation ({@link Target#supportsFlatCst()}, {@code -flat-cst}).
 *
 * <p>A parser or combined grammar is eligible strictly when it specifies no
 * {@code contextSuperClass} override and every parser rule is free of:</p>
 * <ul>
 *   <li>rule {@code args}, {@code locals}, or {@code returns} attributes;</li>
 *   <li>{@code @init}/{@code @after} named actions, {@code catch} exception
 *       clauses, or {@code finally} actions;</li>
 *   <li>context-dependent semantic predicates ({@link PredicateTransition#isCtxDependent}
 *       or predicates referencing {@code $}/raw parser context);</li>
 *   <li>embedded actions referencing {@code $ctx}, {@code $x}, rule/token
 *       labels, or raw {@code _ctx}/{@code _localctx} context identifiers.</li>
 * </ul>
 *
 * <p>Disqualification reasons are also surfaced as {@code PL204} advisories
 * through {@link JavaFastPathPerfLint} when {@code -perf-lint} is enabled.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCstEligibilityAnalyzer {
	/** Maximum rule count representable in {@code FlatCst}'s 16-bit rule-index field. */
	static final int MAX_FLAT_RULES = 0x10000;
	/** Maximum alternative number representable in {@code FlatCst}'s 14-bit alt field. */
	static final int MAX_FLAT_ALTS = 0x3FFF;

	private FlatCstEligibilityAnalyzer() {
	}

	/**
	 * Single grammar-level or rule-level disqualification reason.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Reason {
		/** Grammar AST node locating the disqualification, or {@code null}. */
		public final GrammarAST location;
		/** Disqualified rule name, or {@code null} for grammar-level reasons. */
		public final String ruleName;
		/** Human-readable disqualification explanation. */
		public final String detail;

		/**
		 * Stores one disqualification.
		 *
		 * @param location grammar node that failed, or {@code null}
		 * @param ruleName rule name, or {@code null} for a grammar-level reason
		 * @param detail human-readable reason
		 */
		Reason(GrammarAST location, String ruleName, String detail) {
			this.location = location;
			this.ruleName = ruleName;
			this.detail = detail;
		}
	}

	/**
	 * Immutable static eligibility verdict for one grammar.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Result {
		/** {@code true} iff the grammar satisfies every {@code FlatCst} invariant. */
		public final boolean eligible;
		/** Ordered disqualification reasons (empty iff {@link #eligible} is {@code true}). */
		public final List<Reason> reasons;

		/**
		 * Stores the verdict and a defensive copy of {@code reasons}.
		 *
		 * @param eligible {@code true} when the grammar may use flat CST entry
		 * @param reasons disqualifications; empty when {@code eligible} is {@code true}
		 */
		Result(boolean eligible, List<Reason> reasons) {
			this.eligible = eligible;
			this.reasons = reasons.isEmpty()
				? Collections.<Reason>emptyList()
				: Collections.unmodifiableList(reasons);
		}
	}

	/**
	 * Analyzes whether {@code g} is statically eligible for opt-in
	 * {@code FlatCst} parse-entry generation.
	 *
	 * @param g processed parser or combined grammar
	 * @return eligibility verdict and all disqualification reasons
	 */
	public static Result analyze(Grammar g) {
		if (g == null || g.isLexer() || g.atn == null || g.rules == null || g.rules.isEmpty()) {
			return new Result(false, Collections.<Reason>emptyList());
		}
		List<Reason> reasons = new ArrayList<Reason>();
		String ctxSuper = g.getOptionString("contextSuperClass");
		if (ctxSuper != null) {
			reasons.add(new Reason(g.ast, null,
				"grammar sets custom contextSuperClass '" + ctxSuper + "'"));
		}
		if (g.rules.size() > MAX_FLAT_RULES) {
			reasons.add(new Reason(g.ast, null,
				"grammar rule count " + g.rules.size() + " exceeds FlatCst 16-bit limit (" + MAX_FLAT_RULES + ")"));
		}

		boolean[] ruleHasCtxDepPred = scanAtnCtxDepPreds(g.atn, g.rules.size());
		for (Rule r : g.rules.values()) {
			if (r == null) {
				continue;
			}
			checkRule(g, r, ruleHasCtxDepPred, reasons);
		}
		return new Result(reasons.isEmpty(), reasons);
	}

	private static boolean[] scanAtnCtxDepPreds(ATN atn, int ruleCount) {
		boolean[] flags = new boolean[Math.max(ruleCount, atn.ruleToStartState.length)];
		for (ATNState s : atn.states) {
			if (s == null || s.ruleIndex < 0 || s.ruleIndex >= flags.length || flags[s.ruleIndex]) {
				continue;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition && ((PredicateTransition) t).isCtxDependent) {
					flags[s.ruleIndex] = true;
					break;
				}
			}
		}
		return flags;
	}

	private static void checkRule(Grammar g, Rule r, boolean[] ruleHasCtxDepPred, List<Reason> out) {
		GrammarAST ast = (r instanceof LeftRecursiveRule && ((LeftRecursiveRule) r).getOriginalAST() != null)
			? ((LeftRecursiveRule) r).getOriginalAST()
			: r.ast;
		GrammarAST ruleLoc = ast != null && ast.getChildCount() > 0 ? (GrammarAST) ast.getChild(0) : ast;

		List<String> details = new ArrayList<String>();
		if (r.name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0) {
			details.add("is a @leftfactor rule variant");
		}
		if (r.index >= MAX_FLAT_RULES) {
			details.add("rule index " + r.index + " exceeds FlatCst 16-bit limit");
		}
		int maxAlt = Math.max(r.numberOfAlts, r.getOriginalNumberOfAlts());
		if (maxAlt > MAX_FLAT_ALTS) {
			details.add("alternative count " + maxAlt + " exceeds FlatCst 14-bit limit (" + MAX_FLAT_ALTS + ")");
		}
		if (g.rules.containsKey(r.name + "Flat")) {
			details.add("collides with rule '" + r.name + "Flat'");
		}
		if (r.args != null) {
			details.add("declares arguments");
		}
		if (r.locals != null) {
			details.add("declares locals");
		}
		if (r.retvals != null) {
			details.add("declares returns");
		}
		if (r.namedActions != null && r.namedActions.get("init") != null) {
			details.add("defines an @init action");
		}
		if (r.namedActions != null && r.namedActions.get("after") != null) {
			details.add("defines an @after action");
		}
		if (r.exceptions != null && !r.exceptions.isEmpty()) {
			details.add("has catch exception handler(s)");
		}
		if (r.finallyAction != null || (r.namedActions != null && r.namedActions.get("finally") != null)) {
			details.add("has a finally action");
		}
		if (r.ast != null && r.ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.THROWS) != null) {
			details.add("declares a throws clause");
		}

		boolean hasCtxPred = r.index >= 0 && r.index < ruleHasCtxDepPred.length && ruleHasCtxDepPred[r.index];
		boolean hasCtxAction = false;
		Set<String> labels = collectRuleLabels(r);

		if (r.alt != null) {
			for (int i = 1; i < r.alt.length; i++) {
				Alternative alt = r.alt[i];
				if (alt != null && ((alt.tokenRefsInActions != null && !alt.tokenRefsInActions.isEmpty())
						|| (alt.ruleRefsInActions != null && !alt.ruleRefsInActions.isEmpty()))) {
					hasCtxAction = true;
					break;
				}
			}
		}

		if (r.actions != null) {
			for (int i = 0, n = r.actions.size(); i < n; i++) {
				ActionAST act = r.actions.get(i);
				if (act == null || JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(act)) {
					continue;
				}
				String text = act.getText();
				if (act instanceof PredAST) {
					if (!hasCtxPred && (referencesContextOrLabels(text, labels) || hasReservedFlatLocal(text))) {
						hasCtxPred = true;
					}
				}
				else if (!hasCtxAction && (referencesContextOrLabels(text, labels) || hasUnsafeFlatActionCode(text))) {
					hasCtxAction = true;
				}
			}
		}
		if (!hasCtxAction && ast != null && scanElementOptionRefs(ast, labels)) {
			hasCtxAction = true;
		}

		if (hasCtxPred) {
			details.add("contains a context-dependent semantic predicate");
		}
		if (hasCtxAction) {
			details.add("contains an embedded action referencing parser context or element labels");
		}

		if (!details.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (int i = 0, n = details.size(); i < n; i++) {
				if (i > 0) {
					sb.append("; ");
				}
				sb.append(details.get(i));
			}
			out.add(new Reason(ruleLoc, r.name, sb.toString()));
		}
	}

	private static Set<String> collectRuleLabels(Rule r) {
		Set<String> labels = new HashSet<String>();
		if (r.alt != null) {
			for (int i = 1; i < r.alt.length; i++) {
				Alternative alt = r.alt[i];
				if (alt != null && alt.labelDefs != null) {
					labels.addAll(alt.labelDefs.keySet());
				}
			}
		}
		if (r instanceof LeftRecursiveRule) {
			LeftRecursiveRule lr = (LeftRecursiveRule) r;
			if (lr.leftRecursiveRuleRefLabels != null) {
				for (int i = 0, n = lr.leftRecursiveRuleRefLabels.size(); i < n; i++) {
					String name = lr.leftRecursiveRuleRefLabels.get(i).getItem1().getText();
					if (name != null) {
						labels.add(name);
					}
				}
			}
		}
		return labels;
	}

	private static boolean referencesContextOrLabels(String text, Set<String> labels) {
		if (text == null || text.isEmpty()) {
			return false;
		}
		if (text.indexOf('$') >= 0
				|| JavaIdentifierScanner.referencesParserContext(text, true)
				|| JavaIdentifierScanner.containsIdentifier(text, "_parentctx")
				|| JavaIdentifierScanner.containsIdentifier(text, "_prevctx")) {
			return true;
		}
		for (String lbl : labels) {
			if (JavaIdentifierScanner.containsIdentifier(text, lbl)) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasReservedFlatLocal(String text) {
		if (text == null || text.isEmpty()) {
			return false;
		}
		return JavaIdentifierScanner.containsIdentifier(text, "_fc")
			|| JavaIdentifierScanner.containsIdentifier(text, "_inv")
			|| JavaIdentifierScanner.containsIdentifier(text, "_recMark");
	}

	private static boolean hasUnsafeFlatActionCode(String text) {
		if (text == null || text.isEmpty()) {
			return false;
		}
		return JavaIdentifierScanner.containsIdentifier(text, "return")
			|| hasReservedFlatLocal(text);
	}

	private static boolean scanElementOptionRefs(GrammarAST node, Set<String> labels) {
		if (node instanceof GrammarASTWithOptions) {
			for (GrammarAST optVal : ((GrammarASTWithOptions) node).getOptions().values()) {
				if (optVal != null && referencesContextOrLabels(optVal.getText(), labels)) {
					return true;
				}
			}
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			Object child = node.getChild(i);
			if (child instanceof GrammarAST && scanElementOptionRefs((GrammarAST) child, labels)) {
				return true;
			}
		}
		return false;
	}
}
