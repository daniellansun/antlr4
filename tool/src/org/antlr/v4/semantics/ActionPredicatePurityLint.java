/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.analysis.MinDerivationTable;
import org.antlr.v4.codegen.JavaIdentifierScanner;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Opt-in CoStar++ static soundness diagnostics ({@code PL108}, {@code PL109})
 * under {@code -perf-lint} ({@code NG6} Part B):
 * <ul>
 *   <li>{@code PL108}: innermost non-LL(1) conflicting decision whose arm calls
 *       a callee rule containing a post-token/post-action semantic predicate
 *       (invisible to ALL(*) lookahead closure);</li>
 *   <li>{@code PL109}: conservative CoStar++ {@code Parser.parseTwoStage()}
 *       unsoundness advisory when embedded actions coexist with un-allow-listed
 *       decision predicates, layered with a best-effort lexical mutation
 *       report (explicitly noting aliasing/helper-method conservatism).</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
final class ActionPredicatePurityLint implements PerfLintPass {

	private static final String[] MUTATOR_METHODS = {
		"add", "push", "pop", "put", "set", "clear", "remove"
	};

	@Override
	public boolean appliesTo(Grammar g) {
		return g != null && !g.isLexer() && g.atn != null && g.rules != null;
	}

	@Override
	public void run(Grammar g, PerfLintReport report) {
		if (g.sempreds == null || g.sempreds.isEmpty()) {
			return;
		}
		checkInterProceduralPostPredicates(g, report);
		checkActionMutatedPredicates(g, report);
	}

	private static void checkInterProceduralPostPredicates(Grammar g, PerfLintReport report) {
		boolean[] reachesPostPred = PredicatePurityAnalyzer.computeRuleReachesPostPred(g);
		boolean any = false;
		for (boolean b : reachesPostPred) {
			if (b) {
				any = true;
				break;
			}
		}
		if (!any) {
			return;
		}
		ATN atn = g.atn;
		LL1Analyzer ll1 = new LL1Analyzer(atn);
		for (int d = 0, n = atn.decisionToState.size(); d < n; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.getNumberOfTransitions() < 2
					|| MinDerivationTable.isSyntheticPrecedenceStar(g, ds)) {
				continue;
			}
			// Emit PL108 strictly on non-LL(1) decisions
			if (isLl1Disjoint(ll1, ds)) {
				continue;
			}
			// Check direct RuleTransitions inside ds's arms before entering any nested non-LL(1) decision
			Set<String> calleeNames = findInnermostPostPredCallees(g, atn, ll1, ds, reachesPostPred);
			if (!calleeNames.isEmpty()) {
				Rule r = ds.ruleIndex >= 0 ? g.getRule(ds.ruleIndex) : null;
				String ruleName = r != null ? r.name : ("rule_" + ds.ruleIndex);
				GrammarAST loc = (r != null && r.ast != null && r.ast.getChildCount() > 0)
					? (GrammarAST) r.ast.getChild(0) : (r != null ? r.ast : null);
				report.add("PL108", loc,
					"non-LL(1) decision " + ds.decision + " in rule " + ruleName
						+ " invokes callee rule(s) " + calleeNames
						+ " containing post-token/post-action semantic predicate(s) ignored during ALL(*) prediction");
			}
		}
	}

	private static Set<String> findInnermostPostPredCallees(Grammar g,
															ATN atn,
															LL1Analyzer ll1,
															DecisionState ds,
															boolean[] reachesPostPred)
	{
		Set<String> found = new LinkedHashSet<String>();
		BitSet visited = new BitSet(atn.states.size());
		ArrayDeque<ATNState> work = new ArrayDeque<ATNState>(32);
		for (int a = 0, nAlts = ds.getNumberOfTransitions(); a < nAlts; a++) {
			ATNState tgt = ds.transition(a).target;
			if (tgt != null && !visited.get(tgt.stateNumber)) {
				visited.set(tgt.stateNumber);
				work.add(tgt);
			}
		}
		while (!work.isEmpty()) {
			ATNState s = work.poll();
			if (s.ruleIndex != ds.ruleIndex) {
				continue;
			}
			if (s instanceof DecisionState && s != ds
					&& ((DecisionState) s).getNumberOfTransitions() >= 2
					&& !isLl1Disjoint(ll1, (DecisionState) s)) {
				// Inner non-LL(1) decision owns its own PL108 report (prevents outer ancestor spam)
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int callee = rt.target.ruleIndex;
					if (callee >= 0 && callee < reachesPostPred.length && reachesPostPred[callee]) {
						Rule cr = g.getRule(callee);
						found.add(cr != null ? cr.name : ("rule_" + callee));
					}
					if (rt.followState != null && !visited.get(rt.followState.stateNumber)) {
						visited.set(rt.followState.stateNumber);
						work.add(rt.followState);
					}
				}
				else if (tr.target != null && tr.target.ruleIndex == ds.ruleIndex
						&& !visited.get(tr.target.stateNumber)) {
					visited.set(tr.target.stateNumber);
					work.add(tr.target);
				}
			}
		}
		return found;
	}

	private static void checkActionMutatedPredicates(Grammar g, PerfLintReport report) {
		boolean hasUserAction = false;
		for (Rule r : g.rules.values()) {
			if (r == null || r.actions == null) continue;
			for (int i = 0, n = r.actions.size(); i < n; i++) {
				ActionAST act = r.actions.get(i);
				if (act != null && !(act instanceof PredAST)) {
					hasUserAction = true;
					break;
				}
			}
			if (hasUserAction) break;
		}
		if (!hasUserAction) {
			return;
		}
		GrammarPredicateAllowList allowList = GrammarPredicateAllowList.forGrammar(g);
		Set<String> mutatedIds = collectMutatedIdentifiers(g);
		Map<PredAST, Integer> preds = g.sempreds;
		boolean emittedGeneral = false;
		for (PredAST pred : preds.keySet()) {
			if (pred == null
					|| pred.getOptionString(org.antlr.v4.analysis.LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME) != null) {
				continue;
			}
			String text = pred.getText();
			if (allowList.isAllowListed(text)) {
				continue;
			}
			Set<String> overlap = new LinkedHashSet<String>();
			for (String id : mutatedIds) {
				if (JavaIdentifierScanner.containsIdentifier(text, id)) {
					overlap.add(id);
				}
			}
			if (!overlap.isEmpty()) {
				report.add("PL109", pred,
					"un-allow-listed predicate references action-mutated identifier(s) " + overlap
						+ "; Parser.parseTwoStage() and SLL DFA caching are unsound under stateful action/predicate coupling"
						+ " (lexical analysis; aliasing or helper-method mutations are conservatively flagged)");
				emittedGeneral = true;
			}
			else if (!emittedGeneral) {
				report.add("PL109", pred,
					"grammar combines embedded actions with un-allow-listed semantic predicate(s); "
						+ "Parser.parseTwoStage() and SLL DFA invariance cannot be statically certified"
						+ " (conservative CoStar++ soundness gate; helper-method or aliased mutations may exist)");
				emittedGeneral = true;
			}
		}
	}

	private static Set<String> collectMutatedIdentifiers(Grammar g) {
		Set<String> mutated = new LinkedHashSet<String>();
		for (Rule r : g.rules.values()) {
			if (r == null || r.actions == null) continue;
			for (int i = 0, n = r.actions.size(); i < n; i++) {
				ActionAST act = r.actions.get(i);
				if (act == null || act instanceof PredAST) continue;
				scanMutatedIdentifiers(act.getText(), mutated);
			}
		}
		return mutated;
	}

	private static void scanMutatedIdentifiers(String code, Set<String> out) {
		if (code == null || code.isEmpty()) {
			return;
		}
		String stripped = stripCommentsAndLiterals(code);
		Set<String> localDecls = collectSimpleLocalDecls(stripped);
		int len = stripped.length();
		int i = 0;
		while (i < len) {
			if (!Character.isJavaIdentifierStart(stripped.charAt(i))) {
				i++;
				continue;
			}
			int start = i++;
			while (i < len && Character.isJavaIdentifierPart(stripped.charAt(i))) {
				i++;
			}
			String id = stripped.substring(start, i);
			if (!localDecls.contains(id) && !isJavaKeyword(id) && isIdentifierMutatedAt(stripped, start, i)) {
				out.add(id);
			}
		}
	}

	private static boolean isIdentifierMutatedAt(String stripped, int start, int end) {
		if (hasPrefixIncDec(stripped, start)) {
			return true;
		}
		int k = skipSpaces(stripped, end);
		return isPostfixIncDec(stripped, k)
			|| isArrayElementWrite(stripped, k)
			|| isAssignmentOp(stripped, k)
			|| isCollectionMutatorCall(stripped, k);
	}

	private static boolean isPostfixIncDec(String s, int k) {
		return k + 1 < s.length()
			&& ((s.charAt(k) == '+' && s.charAt(k + 1) == '+')
				|| (s.charAt(k) == '-' && s.charAt(k + 1) == '-'));
	}

	private static boolean isArrayElementWrite(String s, int k) {
		if (k >= s.length() || s.charAt(k) != '[') {
			return false;
		}
		int close = s.indexOf(']', k + 1);
		return close > k && isAssignmentOp(s, skipSpaces(s, close + 1));
	}

	private static boolean isCollectionMutatorCall(String s, int k) {
		int len = s.length();
		if (k >= len || s.charAt(k) != '.') {
			return false;
		}
		int mStart = skipSpaces(s, k + 1);
		int mEnd = mStart;
		while (mEnd < len && Character.isJavaIdentifierPart(s.charAt(mEnd))) {
			mEnd++;
		}
		if (mEnd <= mStart) {
			return false;
		}
		int afterMethod = skipSpaces(s, mEnd);
		return afterMethod < len && s.charAt(afterMethod) == '(' && isMutatorMethod(s.substring(mStart, mEnd));
	}

	private static boolean hasPrefixIncDec(String s, int idStart) {
		int p = idStart - 1;
		while (p >= 0 && Character.isWhitespace(s.charAt(p))) p--;
		return p >= 1 && ((s.charAt(p) == '+' && s.charAt(p - 1) == '+')
			|| (s.charAt(p) == '-' && s.charAt(p - 1) == '-'));
	}

	private static boolean isAssignmentOp(String s, int pos) {
		int len = s.length();
		if (pos >= len) return false;
		char c = s.charAt(pos);
		if (c == '=') {
			return pos + 1 >= len || s.charAt(pos + 1) != '=';
		}
		if ((c == '+' || c == '-' || c == '*' || c == '/' || c == '|' || c == '&' || c == '^' || c == '%')
				&& pos + 1 < len && s.charAt(pos + 1) == '=') {
			return true;
		}
		return false;
	}

	private static boolean isMutatorMethod(String name) {
		for (int i = 0; i < MUTATOR_METHODS.length; i++) {
			if (MUTATOR_METHODS[i].equals(name)) {
				return true;
			}
		}
		return false;
	}

	private static Set<String> collectSimpleLocalDecls(String s) {
		Set<String> locals = new HashSet<String>();
		String[] prims = { "int", "long", "boolean", "short", "byte", "char", "double", "float", "String" };
		int len = s.length();
		int i = 0;
		while (i < len) {
			if (Character.isJavaIdentifierStart(s.charAt(i))) {
				int start = i;
				i++;
				while (i < len && Character.isJavaIdentifierPart(s.charAt(i))) i++;
				String tok = s.substring(start, i);
				boolean isType = false;
				for (String p : prims) {
					if (p.equals(tok)) {
						isType = true;
						break;
					}
				}
				if (isType) {
					int k = skipSpaces(s, i);
					if (k < len && Character.isJavaIdentifierStart(s.charAt(k))) {
						int vEnd = k + 1;
						while (vEnd < len && Character.isJavaIdentifierPart(s.charAt(vEnd))) vEnd++;
						locals.add(s.substring(k, vEnd));
					}
				}
			}
			else {
				i++;
			}
		}
		return locals;
	}

	private static String stripCommentsAndLiterals(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		int i = 0;
		int n = s.length();
		while (i < n) {
			char c = s.charAt(i);
			if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
				i += 2;
				while (i < n && s.charAt(i) != '\n') i++;
				sb.append(' ');
			}
			else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
				i += 2;
				while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
				i = Math.min(n, i + 2);
				sb.append(' ');
			}
			else if (c == '"' || c == '\'') {
				char q = c;
				i++;
				while (i < n && s.charAt(i) != q) {
					if (s.charAt(i) == '\\' && i + 1 < n) i += 2;
					else i++;
				}
				if (i < n) i++;
				sb.append(' ');
			}
			else {
				sb.append(c);
				i++;
			}
		}
		return sb.toString();
	}

	private static int skipSpaces(String s, int i) {
		int n = s.length();
		while (i < n && Character.isWhitespace(s.charAt(i))) i++;
		return i;
	}

	private static boolean isJavaKeyword(String id) {
		return "if".equals(id) || "else".equals(id) || "for".equals(id) || "while".equals(id)
			|| "return".equals(id) || "new".equals(id) || "true".equals(id) || "false".equals(id)
			|| "null".equals(id) || "this".equals(id) || "super".equals(id);
	}

	private static boolean isLl1Disjoint(LL1Analyzer ll1, DecisionState ds) {
		IntervalSet seen = new IntervalSet();
		for (int i = 0, n = ds.getNumberOfTransitions(); i < n; i++) {
			IntervalSet s = ll1.LOOK(ds.transition(i).target, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL);
			if (s.contains(Token.EPSILON) || s.intersects(seen)) {
				return false;
			}
			seen.addAll(s);
		}
		return true;
	}
}
