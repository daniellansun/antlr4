/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.QuantifierAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only AST-level {@code -perf-lint} pass reporting structural grammar
 * cliffs that are independent of lookahead analysis:
 * <ul>
 *   <li>{@code PL102}: pure right-recursive list rules {@code r : α r | β},
 *       whose recursion nests one rule context per element where an EBNF
 *       {@code *}/{@code +} loop iterates in a single context;</li>
 *   <li>{@code PL103} (parser) / {@code PL302} (lexer): redundant nested
 *       quantifiers such as {@code (A+)*}, {@code (A+)+}, {@code (A+)?},
 *       {@code (A*)?}, and {@code (A?)?};</li>
 *   <li>{@code PL303}: lexer {@code fragment} rules unreachable from any
 *       non-fragment token rule.</li>
 * </ul>
 */
final class StructuralCliffLint implements PerfLintPass {

	/**
	 * Returns whether {@code g} has a grammar tree and a rule table.
	 *
	 * @param g grammar being processed
	 * @return {@code true} when {@code g.ast} and {@code g.rules} are set
	 * @since 4.13.2.25
	 */
	@Override
	public boolean appliesTo(Grammar g) {
		return g.ast != null && g.rules != null;
	}

	/**
	 * Run.
	 *
	 * @param g grammar being processed
	 * @param report the report
	 * @since 4.13.2.25
	 */
	@Override
	public void run(Grammar g, PerfLintReport report) {
		for (Rule r : g.rules.values()) {
			if (r.ast == null) {
				continue;
			}
			if (!(r instanceof LeftRecursiveRule)) {
				checkRightRecursion(g, r, report);
			}
			checkNestedQuantifiers(g, r, r.ast, report);
		}
		if (g.isLexer()) {
			checkUnusedFragments(g, report);
		}
	}

	/**
	 * Flags pure right-linear rules {@code r : α r | β} where every self-call
	 * appears strictly as the final element of a multi-element alternative and
	 * at least one non-recursive base alternative exists. Tree-recursive rules
	 * (with any non-tail self-reference, such as {@code if/else} statements)
	 * are intentionally excluded.
	 *
	 * @param g grammar being processed
	 * @param r rule being checked
	 * @param report the report
	 */
	private static void checkRightRecursion(Grammar g, Rule r, PerfLintReport report) {
		List<GrammarAST> alts = topLevelAlts(r);
		int refType = g.isLexer() ? ANTLRParser.TOKEN_REF : ANTLRParser.RULE_REF;
		GrammarAST recursiveRef = null;
		int recursiveAlt = 0;
		boolean hasBaseAlt = false;
		for (int i = 0; i < alts.size(); i++) {
			GrammarAST alt = alts.get(i);
			List<GrammarAST> selfRefs = selfReferences(alt, refType, r.name);
			if (selfRefs.isEmpty()) {
				hasBaseAlt = true;
				continue;
			}
			List<GrammarAST> elems = elements(alt);
			if (selfRefs.size() != 1 || elems.size() < 2
					|| unlabel(elems.get(elems.size() - 1)) != selfRefs.get(0)) {
				return;
			}
			if (recursiveRef == null) {
				recursiveRef = selfRefs.get(0);
				recursiveAlt = i + 1;
			}
		}
		if (recursiveRef != null && hasBaseAlt) {
			report.add("PL102", recursiveRef, "rule " + r.name + " is right-recursive (alt " + recursiveAlt
				+ " ends with '" + r.name + "'): every list element nests another " + r.name
				+ (g.isLexer() ? " rule invocation" : " context")
				+ " (O(N) depth and stack); prefer an EBNF loop using '*' or '+'");
		}
	}

	private static void checkNestedQuantifiers(Grammar g, Rule r, GrammarAST node, PerfLintReport report) {
		int outer = node.getType();
		if (isQuantifier(outer) && isGreedy(node)) {
			GrammarAST inner = singleQuantifiedElement(node);
			if (inner != null && isGreedy(inner)) {
				String replacement = simplify(outer, inner.getType());
				if (replacement != null) {
					String shape = "(A" + suffix(inner.getType()) + ")" + suffix(outer);
					if (g.isLexer()) {
						report.add("PL302", node, "rule " + r.name + ": redundant nested lexer quantifier " + shape
							+ " adds lexer ATN decision states without changing the language; write A"
							+ replacement);
					}
					else {
						report.add("PL103", node, "rule " + r.name + ": ambiguous nested closure " + shape
							+ " offers multiple ways to match the same input (extra decisions and ALL(*) conflicts); write A"
							+ replacement);
					}
				}
			}
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			Object child = node.getChild(i);
			if (child instanceof GrammarAST) {
				checkNestedQuantifiers(g, r, (GrammarAST) child, report);
			}
		}
	}

	private static void checkUnusedFragments(Grammar g, PerfLintReport report) {
		Deque<Rule> queue = new ArrayDeque<Rule>();
		Set<String> reachable = new HashSet<String>();
		boolean hasTokenRule = false;
		for (Rule r : g.rules.values()) {
			if (r.ast != null && !r.isFragment()) {
				hasTokenRule = true;
				if (reachable.add(r.name)) {
					queue.add(r);
				}
			}
		}
		if (!hasTokenRule) {
			return;
		}
		while (!queue.isEmpty()) {
			Rule cur = queue.poll();
			for (GrammarAST ref : cur.ast.getNodesWithType(ANTLRParser.TOKEN_REF)) {
				if (ref == cur.ast.getChild(0)) {
					continue;
				}
				String targetName = ref.getText();
				if (reachable.add(targetName)) {
					Rule target = g.getRule(targetName);
					if (target != null && target.ast != null) {
						queue.add(target);
					}
				}
			}
		}
		for (Rule r : g.rules.values()) {
			if (r.isFragment() && r.ast != null && !reachable.contains(r.name)) {
				report.add("PL303", (GrammarAST) r.ast.getChild(0), "fragment rule " + r.name
					+ " is never referenced by any token rule; it still enlarges the lexer ATN and serialized "
					+ "_serializedATN; remove it");
			}
		}
	}

	/**
	 * Top level alts.
	 *
	 * @param r rule being checked
	 * @return the resulting {@code List}
	 */
	static List<GrammarAST> topLevelAlts(Rule r) {
		List<GrammarAST> alts = new ArrayList<GrammarAST>();
		GrammarAST block = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		if (block == null) {
			return alts;
		}
		for (int i = 0, n = block.getChildCount(); i < n; i++) {
			alts.add(unwrapAlt((GrammarAST) block.getChild(i)));
		}
		return alts;
	}

	/**
	 * Unwrap alt.
	 *
	 * @param alt alternative being built
	 * @return the resulting {@code GrammarAST}
	 */
	static GrammarAST unwrapAlt(GrammarAST alt) {
		if (alt.getType() == ANTLRParser.LEXER_ALT_ACTION && alt.getChildCount() > 0) {
			return (GrammarAST) alt.getChild(0);
		}
		return alt;
	}

	/**
	 * Elements.
	 *
	 * @param alt alternative being built
	 * @return the resulting {@code List}
	 */
	static List<GrammarAST> elements(GrammarAST alt) {
		List<GrammarAST> result = new ArrayList<GrammarAST>(alt.getChildCount());
		for (int i = 0, n = alt.getChildCount(); i < n; i++) {
			GrammarAST e = (GrammarAST) alt.getChild(i);
			int t = e.getType();
			if (t != ANTLRParser.ELEMENT_OPTIONS && t != ANTLRParser.ACTION
					&& t != ANTLRParser.SEMPRED && t != ANTLRParser.EPSILON) {
				result.add(e);
			}
		}
		return result;
	}

	/**
	 * Unlabel.
	 *
	 * @param e the {@code GrammarAST} value
	 * @return the resulting {@code GrammarAST}
	 */
	static GrammarAST unlabel(GrammarAST e) {
		int t = e.getType();
		if ((t == ANTLRParser.ASSIGN || t == ANTLRParser.PLUS_ASSIGN) && e.getChildCount() == 2) {
			return (GrammarAST) e.getChild(1);
		}
		return e;
	}

	private static List<GrammarAST> selfReferences(GrammarAST alt, int refType, String ruleName) {
		List<GrammarAST> matches = new ArrayList<GrammarAST>(2);
		for (GrammarAST ref : alt.getNodesWithType(refType)) {
			if (ruleName.equals(ref.getText())) {
				matches.add(ref);
			}
		}
		return matches;
	}

	private static boolean isQuantifier(int type) {
		return type == ANTLRParser.CLOSURE || type == ANTLRParser.POSITIVE_CLOSURE || type == ANTLRParser.OPTIONAL;
	}

	private static boolean isGreedy(GrammarAST node) {
		return !(node instanceof QuantifierAST) || ((QuantifierAST) node).isGreedy();
	}

	private static GrammarAST singleQuantifiedElement(GrammarAST quantifier) {
		if (quantifier.getChildCount() == 0) {
			return null;
		}
		GrammarAST block = (GrammarAST) quantifier.getChild(0);
		if (block.getType() != ANTLRParser.BLOCK || block.getChildCount() != 1) {
			return null;
		}
		List<GrammarAST> elems = elements(unwrapAlt((GrammarAST) block.getChild(0)));
		if (elems.size() != 1 || !isQuantifier(elems.get(0).getType())) {
			return null;
		}
		return elems.get(0);
	}

	/**
	 * Simplify.
	 *
	 * @param outer the outer
	 * @param inner the inner
	 * @return the resulting {@code String}
	 */
	static String simplify(int outer, int inner) {
		if (inner == ANTLRParser.POSITIVE_CLOSURE) {
			return outer == ANTLRParser.POSITIVE_CLOSURE ? "+" : "*";
		}
		if (outer == ANTLRParser.OPTIONAL) {
			return inner == ANTLRParser.OPTIONAL ? "?" : "*";
		}
		return null;
	}

	private static String suffix(int quantifierType) {
		switch (quantifierType) {
		case ANTLRParser.CLOSURE:
			return "*";
		case ANTLRParser.POSITIVE_CLOSURE:
			return "+";
		default:
			return "?";
		}
	}
}
