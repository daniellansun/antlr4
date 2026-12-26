/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Internal Tool support class implementing Category 2 ({@code PL201}&ndash;{@code PL204})
 * of {@link org.antlr.v4.semantics.GrammarPerfLinter}: read-only Java code
 * generation fast-path degradation diagnostics.
 *
 * <p>Reports:</p>
 * <ul>
 *   <li>{@code PL201}: exact disqualification reasons preventing
 *       {@link JavaPrecedenceSwitchOptimizer} from lowering a left-recursive
 *       rule's operator loop into a direct precedence switch (custom
 *       {@code superClass}, {@code -Xforce-atn}, raw {@code _p} /
 *       {@code precpred} / {@code _precedenceStack} references, {@code > 24}
 *       operator labels, shared operator tokens, nullable/unpredicated
 *       operator alternatives, or operator tokens in external
 *       {@code FOLLOW(rule)});</li>
 *   <li>{@code PL202}: exact disqualification reasons preventing labeled
 *       outermost-alternative context deferral ({@code deferredAltBlock} /
 *       {@code deferredLL1Block} in {@link JavaOutputModelOptimizer});</li>
 *   <li>{@code PL203}: parser rules whose estimated Java 8 bytecode size
 *       ({@link RuleBytecodeEstimator}) approaches ({@code >= 6,000 B}) or
 *       exceeds ({@code >= 8,000 B}) HotSpot's
 *       {@code DontCompileHugeMethods} threshold;</li>
 *   <li>{@code PL204}: exact grammar-level or rule-level disqualification
 *       reasons preventing opt-in {@code -flat-cst} ({@code FlatCst})
 *       generation ({@link FlatCstEligibilityAnalyzer}).</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public final class JavaFastPathPerfLint {
	private static final int MAX_WITNESSES = 5;

	private JavaFastPathPerfLint() {
	}

	/**
	 * Immutable diagnostic finding produced by {@link #analyze(Grammar)}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Finding {
		/** Stable advisory code ({@code PL201}&ndash;{@code PL204}). */
		public final String code;
		/** Grammar AST node locating the finding, or {@code null}. */
		public final GrammarAST location;
		/** Human-readable advisory message. */
		public final String message;

		Finding(String code, GrammarAST location, String message) {
			this.code = code;
			this.location = location;
			this.message = message;
		}
	}

	/**
	 * Analyzes Java code generation fast-path eligibility and bytecode-size
	 * ceilings for parser grammar {@code g}.
	 *
	 * @param g a processed, error-free parser or combined grammar
	 * @return unmodifiable list of {@link Finding}s (empty if all fast paths apply)
	 */
	public static List<Finding> analyze(Grammar g) {
		if (g == null || g.isLexer() || g.atn == null || g.rules == null) {
			return Collections.emptyList();
		}
		List<Finding> findings = new ArrayList<Finding>();
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(g.atn);
		String rawCtxPredSource = findRawCtxPredicateSource(g);
		String superClass = g.getOptionString("superClass");
		boolean grammarMentionsPrec = JavaLeftRecursiveSafetyAnalyzer.namedActionsMentionAny(
			g, JavaLeftRecursiveSafetyAnalyzer.DIRECT_PREC_GRAMMAR_IDS);

		for (Rule r : g.rules.values()) {
			if (r.ast == null) {
				continue;
			}
			GrammarAST ast = (r instanceof LeftRecursiveRule && ((LeftRecursiveRule) r).getOriginalAST() != null)
				? ((LeftRecursiveRule) r).getOriginalAST()
				: r.ast;
			GrammarAST ruleLoc = (GrammarAST) ast.getChild(0);
			if (r instanceof LeftRecursiveRule) {
				checkPrecedenceSwitch(g, (LeftRecursiveRule) r, ruleLoc, superClass, grammarMentionsPrec, ll1, findings);
			}
			else if (r.hasAltSpecificContexts()) {
				checkDeferredAltBlock(g, r, ruleLoc, rawCtxPredSource, findings);
			}
			checkRuleBytecodeSize(g, r, ruleLoc, findings);
		}
		FlatCstEligibilityAnalyzer.Result flat = FlatCstEligibilityAnalyzer.analyze(g);
		if (!flat.eligible) {
			for (int i = 0, n = flat.reasons.size(); i < n; i++) {
				FlatCstEligibilityAnalyzer.Reason reason = flat.reasons.get(i);
				String subject = reason.ruleName != null ? ("rule " + reason.ruleName) : ("grammar " + g.name);
				findings.add(new Finding("PL204", reason.location,
					subject + " is disqualified from opt-in FlatCst (-flat-cst): " + reason.detail));
			}
		}
		return Collections.unmodifiableList(findings);
	}

	private static void checkPrecedenceSwitch(Grammar g,
											  LeftRecursiveRule r,
											  GrammarAST ruleLoc,
											  String superClass,
											  boolean grammarMentionsPrec,
											  LL1Analyzer ll1,
											  List<Finding> findings)
	{
		List<String> reasons = new ArrayList<String>();
		if (g.tool.force_atn) {
			reasons.add("-Xforce-atn is enabled");
		}
		if (superClass != null) {
			reasons.add("custom superClass '" + superClass + "' disables direct precedence optimizations");
		}
		if (grammarMentionsPrec) {
			reasons.add("grammar named actions reference 'precpred' or '_precedenceStack'");
		}
		List<String> badRuleIds = findMentionedRuleIds(r, JavaLeftRecursiveSafetyAnalyzer.DIRECT_PREC_RULE_IDS);
		if (!badRuleIds.isEmpty()) {
			reasons.add("rule references raw " + joinList(badRuleIds));
		}

		StarLoopEntryState starState = findPrecedenceStar(g.atn, r.index);
		if (starState != null) {
			BlockStartState innerState = findInnerOperatorBlock(starState);
			if (innerState != null) {
				if (!JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(
						starState.transition(0).target, innerState, g.atn)) {
					reasons.add("non-epsilon transition precedes the recursive operator switch block");
				}
				inspectOperatorBlock(g, r, starState, innerState, ll1, reasons);
			}
		}

		if (!reasons.isEmpty()) {
			findings.add(new Finding("PL201", ruleLoc, "left-recursive rule " + r.name
				+ " is disqualified from JavaPrecedenceSwitchOptimizer: " + joinReasons(reasons)));
		}
	}

	private static void inspectOperatorBlock(Grammar g,
											 LeftRecursiveRule r,
											 StarLoopEntryState starState,
											 BlockStartState innerState,
											 LL1Analyzer ll1,
											 List<String> reasons)
	{
		int altCount = innerState.getNumberOfTransitions();
		IntervalSet[] altFirst = new IntervalSet[altCount];
		IntervalSet unionFirst = new IntervalSet();
		IntervalSet sharedOps = new IntervalSet();
		boolean sawNullableOrEmpty = false;
		boolean sawAmbiguousPrec = false;

		for (int a = 0; a < altCount; a++) {
			ATNState altStart = innerState.transition(a).target;
			IntervalSet first = ll1.LOOK(altStart, PredictionContext.EMPTY_LOCAL);
			if (first.isNil() || first.contains(Token.EPSILON) || first.getMinElement() <= 0) {
				sawNullableOrEmpty = true;
			}
			else {
				altFirst[a] = first;
				sharedOps.addAll(first.and(unionFirst));
				unionFirst.addAll(first);
			}
			if (JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(altStart, g.atn) <= 0) {
				sawAmbiguousPrec = true;
			}
		}

		if (sawNullableOrEmpty) {
			reasons.add("one or more recursive alternatives are nullable or empty on FIRST_1");
		}
		if (sawAmbiguousPrec) {
			reasons.add("recursive alternative lacks an unambiguous leading precedence predicate before its first token");
		}
		if (unionFirst.size() > JavaPrecedenceSwitchOptimizer.MAX_SWITCH_LABELS) {
			reasons.add(unionFirst.size() + " operator labels exceed the "
				+ JavaPrecedenceSwitchOptimizer.MAX_SWITCH_LABELS + "-label switch limit");
		}
		if (!sharedOps.isNil()) {
			reasons.add("operator token(s) " + formatTokens(g, sharedOps)
				+ " appear in multiple recursive alternatives");
		}
		if (!unionFirst.isNil()) {
			IntervalSet externalFollow = JavaPrecedenceSwitchOptimizer.computeExternalFollow(
				g.atn, r, starState, ll1);
			IntervalSet followOverlap = unionFirst.and(externalFollow);
			if (!followOverlap.isNil()) {
				reasons.add("operator token(s) " + formatTokens(g, followOverlap)
					+ " also appear in external FOLLOW(" + r.name + ")");
			}
		}
	}

	/**
	 * Mirrors {@link JavaOutputModelOptimizer#optimizeLabeledAltRule}
	 * ({@code JavaOutputModelOptimizer.java:179-231}) to report exact reasons
	 * why a labeled-alternative rule cannot defer context allocation.
	 */
	private static void checkDeferredAltBlock(Grammar g,
											  Rule r,
											  GrammarAST ruleLoc,
											  String rawCtxPredSource,
											  List<Finding> findings)
	{
		List<String> reasons = new ArrayList<String>();
		if (g.tool.force_atn) {
			reasons.add("-Xforce-atn is enabled");
		}
		if (r.args != null) {
			reasons.add("rule declares arguments");
		}
		if (r.locals != null) {
			reasons.add("rule declares locals");
		}
		if (r.retvals != null) {
			reasons.add("rule declares returns");
		}
		if (r.namedActions.get("init") != null) {
			reasons.add("rule defines an @init action");
		}

		String baseName = r.getBaseContext();
		Rule baseRule = r.name.equals(baseName) ? r : g.getRule(baseName);
		if (baseRule == null || !baseRule.name.equals(baseRule.getBaseContext())) {
			reasons.add("baseContext '" + baseName + "' does not resolve to a canonical base rule");
		}
		else if (baseRule != r && (baseRule.args != null || baseRule.locals != null || baseRule.retvals != null)) {
			reasons.add("baseContext rule '" + baseRule.name + "' declares args, locals, or returns");
		}

		if (r.numberOfAlts >= 2) {
			if (!r.exceptions.isEmpty()) {
				reasons.add("rule has catch exception handler(s)");
			}
			if (r.finallyAction != null) {
				reasons.add("rule has a finally action");
			}
			if (rawCtxPredSource != null && !isTopLevelDecisionLL1(g, r)) {
				reasons.add("grammar semantic predicate (" + rawCtxPredSource
					+ ") references raw parser context (_ctx/_localctx), disabling deferredAltBlock");
			}
		}

		if (!reasons.isEmpty()) {
			findings.add(new Finding("PL202", ruleLoc, "labeled-alt rule " + r.name
				+ " is disqualified from deferredAltBlock context deferral: " + joinReasons(reasons)));
		}
	}

	private static void checkRuleBytecodeSize(Grammar g, Rule r, GrammarAST ruleLoc, List<Finding> findings) {
		int est = RuleBytecodeEstimator.estimate(g, r.index);
		if (est >= RuleBytecodeEstimator.HUGE_METHOD_LIMIT) {
			findings.add(new Finding("PL203", ruleLoc, "rule " + r.name + " estimated Java bytecode size (~"
				+ est + " B) exceeds HotSpot's DontCompileHugeMethods limit ("
				+ RuleBytecodeEstimator.HUGE_METHOD_LIMIT
				+ " B); C2 will refuse to compile it — split large alternatives into sub-rules"));
		}
		else if (est >= RuleBytecodeEstimator.APPROACHING_LIMIT) {
			findings.add(new Finding("PL203", ruleLoc, "rule " + r.name + " estimated Java bytecode size (~"
				+ est + " B) approaches HotSpot's DontCompileHugeMethods limit ("
				+ RuleBytecodeEstimator.HUGE_METHOD_LIMIT
				+ " B); consider splitting large alternatives into sub-rules"));
		}
	}

	private static boolean isTopLevelDecisionLL1(Grammar g, Rule r) {
		if (g.decisionLOOK == null) {
			return false;
		}
		ATNState block = g.atn.ruleToStartState[r.index].transition(0).target;
		if (!(block instanceof DecisionState)) {
			return false;
		}
		int decision = ((DecisionState) block).decision;
		return decision >= 0 && decision < g.decisionLOOK.size()
			&& AnalysisPipeline.disjoint(g.decisionLOOK.get(decision));
	}

	private static StarLoopEntryState findPrecedenceStar(ATN atn, int ruleIndex) {
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState st = atn.states.get(i);
			if (st instanceof StarLoopEntryState && st.ruleIndex == ruleIndex) {
				StarLoopEntryState star = (StarLoopEntryState) st;
				if (!star.nonGreedy && star.getNumberOfTransitions() == 2
						&& JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(star.transition(1).target)) {
					return star;
				}
			}
		}
		return null;
	}

	private static BlockStartState findInnerOperatorBlock(StarLoopEntryState star) {
		ATNState cur = star.transition(0).target;
		for (int hops = 0; hops < 8 && cur != null; hops++) {
			if (cur instanceof BlockStartState && cur.getNumberOfTransitions() >= 2) {
				return (BlockStartState) cur;
			}
			if (cur.getNumberOfTransitions() == 1 && cur.transition(0).isEpsilon()) {
				cur = cur.transition(0).target;
			}
			else {
				break;
			}
		}
		return null;
	}

	private static String findRawCtxPredicateSource(Grammar g) {
		if (g.sempreds.isEmpty()) {
			return null;
		}
		for (PredAST pred : g.sempreds.keySet()) {
			String text = pred.getText();
			if (JavaIdentifierScanner.referencesParserContext(text)) {
				String compact = text.replace('\r', ' ').replace('\n', ' ').trim();
				return compact.length() > 40 ? compact.substring(0, 37) + "..." : compact;
			}
		}
		return null;
	}

	private static List<String> findMentionedRuleIds(Rule r, String[] ids) {
		List<String> found = new ArrayList<String>(ids.length);
		String[] single = new String[1];
		for (int i = 0; i < ids.length; i++) {
			single[0] = ids[i];
			if (JavaLeftRecursiveSafetyAnalyzer.ruleMentionsAny(r, single)) {
				found.add("'" + ids[i] + "'");
			}
		}
		return found;
	}

	private static String formatTokens(Grammar g, IntervalSet tokens) {
		StringBuilder sb = new StringBuilder();
		sb.append('[');
		int shown = 0;
		int total = tokens.size();
		List<Interval> intervals = tokens.getIntervals();
		outer:
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				if (shown > 0) {
					sb.append(", ");
				}
				sb.append(t == Token.EOF ? "EOF" : g.getTokenDisplayName(t));
				shown++;
				if (shown == MAX_WITNESSES) {
					break outer;
				}
			}
		}
		if (total > shown) {
			sb.append(", ... (+").append(total - shown).append(" more)");
		}
		sb.append(']');
		return sb.toString();
	}

	private static String joinList(List<String> items) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0, n = items.size(); i < n; i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(items.get(i));
		}
		return sb.toString();
	}

	private static String joinReasons(List<String> reasons) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0, n = reasons.size(); i < n; i++) {
			if (i > 0) {
				sb.append("; ");
			}
			sb.append(reasons.get(i));
		}
		return sb.toString();
	}
}
