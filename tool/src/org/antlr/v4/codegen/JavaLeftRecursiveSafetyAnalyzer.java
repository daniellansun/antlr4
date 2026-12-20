/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.PredAST;

/**
 * Package-private static soundness analyzer for target-gated Java left-recursive
 * and direct-precedence codegen optimizations extracted from
 * {@link JavaOutputModelOptimizer}.
 *
 * <p>Scans every executable Java snippet attached to a grammar or rule —
 * {@code @members}/{@code @header} named actions, rule actions, {@code @init}/
 * {@code @after}, {@code catch}/{@code finally}, {@code args}/{@code retvals}/
 * {@code locals} attribute declarations and initializers, rule-invocation
 * {@code ARG_ACTION} nodes, and element-option actions (such as
 * {@code <fail={...}>}) — while excluding only authentic ANTLR-generated
 * synthetic precedence predicates ({@link #isSyntheticPrecedencePred}).</p>
 */
final class JavaLeftRecursiveSafetyAnalyzer {

	private static final String[] DIRECT_PREC_GRAMMAR_IDS = {
		"precpred", "_precedenceStack"
	};

	private static final String[] DIRECT_PREC_RULE_IDS = {
		"_precedenceStack", "precpred", "_p"
	};

	private static final String[] FAST_REC_STOP_BLOCKED_IDS = {
		"_input", "lastConsumed", "getInputStream", "getTokenStream",
		"setInputStream", "setTokenStream"
	};

	private static final String[] OMIT_PREVCTX_IDS = {
		"_prevctx"
	};

	private final OutputModelController controller;
	private Boolean grammarAllowsDirectPrecedence;
	private Boolean grammarAllowsFastRecStop;

	JavaLeftRecursiveSafetyAnalyzer(OutputModelController controller) {
		this.controller = controller;
	}

	private Grammar grammar() {
		return controller.delegate.getGrammar();
	}

	private Target target() {
		return controller.delegate.getTarget();
	}

	/**
	 * Returns {@code true} when synthetic precedence predicates in {@code r}
	 * can be safely lowered to direct {@code _p > N} checks and omitted from
	 * {@code sempred()} without altering observable parser semantics.
	 *
	 * @param r the grammar rule to inspect
	 * @return {@code true} if direct inline precedence checks are semantically safe for {@code r}
	 */
	boolean canUseDirectPrecedence(Rule r) {
		if (!target().supportsDirectPrecedenceCheck() || !(r instanceof LeftRecursiveRule)) {
			return false;
		}
		if (!grammarAllowsDirectPrecedence()) {
			return false;
		}
		return !ruleMentionsAny(r, DIRECT_PREC_RULE_IDS);
	}

	private boolean grammarAllowsDirectPrecedence() {
		if (grammarAllowsDirectPrecedence != null) {
			return grammarAllowsDirectPrecedence;
		}
		Grammar g = grammar();
		boolean allowed = g != null && g.getOptionString("superClass") == null
			&& !namedActionsMentionAny(g, DIRECT_PREC_GRAMMAR_IDS);
		grammarAllowsDirectPrecedence = allowed;
		return allowed;
	}

	/**
	 * Returns {@code true} when a left-recursive rule may safely replace
	 * {@code _ctx.stop = _input.LT(-1);} with
	 * {@link org.antlr.v4.runtime.Parser#_setRecStop()} (requiring opt-in
	 * {@link Target#supportsFastLeftRecursiveRule()}, default {@code Parser}
	 * superclass, and no {@code _input}, {@code lastConsumed}, or
	 * input/token-stream getter/setter references anywhere in the grammar).
	 *
	 * @param r left-recursive rule to inspect
	 * @return {@code true} if {@code _setRecStop()} is semantically equivalent
	 */
	boolean canUseFastRecStop(LeftRecursiveRule r) {
		if (r == null || !target().supportsFastLeftRecursiveRule()) {
			return false;
		}
		return grammarAllowsFastRecStop();
	}

	private boolean grammarAllowsFastRecStop() {
		if (grammarAllowsFastRecStop != null) {
			return grammarAllowsFastRecStop;
		}
		Grammar g = grammar();
		boolean allowed = g != null && g.getOptionString("superClass") == null
			&& !namedActionsMentionAny(g, FAST_REC_STOP_BLOCKED_IDS);
		if (allowed && g.rules != null) {
			for (Rule rule : g.rules.values()) {
				if (rule != null && ruleMentionsAny(rule, FAST_REC_STOP_BLOCKED_IDS)) {
					allowed = false;
					break;
				}
			}
		}
		grammarAllowsFastRecStop = allowed;
		return allowed;
	}

	/**
	 * Returns {@code true} when a left-recursive rule may safely omit its local
	 * {@code _prevctx} variable and per-iteration {@code _prevctx = _localctx;}
	 * store while still preserving {@code triggerExitRuleEvent()} on every
	 * recursion step.
	 *
	 * @param r left-recursive rule to inspect
	 * @param function output model for {@code r}
	 * @return {@code true} if {@code _prevctx} is provably dead in {@code r}
	 */
	boolean canOmitPrevCtx(LeftRecursiveRule r, LeftRecursiveRuleFunction function) {
		if (!target().supportsFastLeftRecursiveRule() || function.deferredLeftRec) {
			return false;
		}
		if (r.leftRecursiveRuleRefLabels != null && !r.leftRecursiveRuleRefLabels.isEmpty()) {
			return false;
		}
		if (r.recPrimaryAlts != null) {
			for (LeftRecursiveRuleAltInfo altInfo : r.recPrimaryAlts) {
				if (altInfo != null && altInfo.altLabel != null) {
					return false;
				}
			}
		}
		if (r.recOpAlts != null) {
			for (int i = 0; i < r.recOpAlts.size(); i++) {
				LeftRecursiveRuleAltInfo altInfo = r.recOpAlts.getElement(i);
				if (altInfo != null && altInfo.leftRecursiveRuleRefLabel != null) {
					return false;
				}
			}
		}
		return !ruleMentionsAny(r, OMIT_PREVCTX_IDS);
	}

	/**
	 * Verifies that {@code ast} is a synthetic ANTLR-generated left-recursive
	 * precedence predicate ({@code {_prec(N)}?} or {@code {precpred(_ctx, N)}?})
	 * backed by a {@link PrecedencePredicateTransition}, never a user-authored
	 * semantic predicate carrying a {@code <p=N>} option.
	 *
	 * @param ast candidate predicate AST node
	 * @return {@code true} iff {@code ast} is a synthetic precedence predicate
	 */
	static boolean isSyntheticPrecedencePred(GrammarAST ast) {
		if (!(ast instanceof PredAST)
				|| ast.atnState == null
				|| ast.atnState.getNumberOfTransitions() != 1
				|| !(ast.atnState.transition(0) instanceof PrecedencePredicateTransition)) {
			return false;
		}
		int prec = ((PrecedencePredicateTransition) ast.atnState.transition(0)).precedence;
		String text = ast.getText();
		return text != null && (text.equals("{_prec(" + prec + ")}?")
			|| text.equals("{precpred(_ctx, " + prec + ")}?"));
	}

	private static boolean namedActionsMentionAny(Grammar g, String[] ids) {
		if (g.namedActions == null) {
			return false;
		}
		for (ActionAST a : g.namedActions.values()) {
			if (a != null && textMentionsAny(a.getText(), ids)) {
				return true;
			}
		}
		return false;
	}

	private static boolean ruleMentionsAny(Rule r, String[] ids) {
		if (r.actions != null) {
			for (ActionAST a : r.actions) {
				if (a != null && !isSyntheticPrecedencePred(a) && textMentionsAny(a.getText(), ids)) {
					return true;
				}
			}
		}
		if (r.namedActions != null) {
			for (ActionAST a : r.namedActions.values()) {
				if (a != null && textMentionsAny(a.getText(), ids)) {
					return true;
				}
			}
		}
		if (r.finallyAction != null && textMentionsAny(r.finallyAction.getText(), ids)) {
			return true;
		}
		if (r.exceptions != null) {
			for (GrammarAST ex : r.exceptions) {
				if (ex != null && ex.getChildCount() >= 2 && textMentionsAny(ex.getChild(1).getText(), ids)) {
					return true;
				}
			}
		}
		if (dictMentionsAny(r.args, ids) || dictMentionsAny(r.retvals, ids) || dictMentionsAny(r.locals, ids)) {
			return true;
		}
		return astMentionsAny(r.ast, ids);
	}

	private static boolean dictMentionsAny(AttributeDict dict, String[] ids) {
		if (dict == null) {
			return false;
		}
		for (Attribute attr : dict.attributes.values()) {
			if (attr != null && (textMentionsAny(attr.initValue, ids) || textMentionsAny(attr.decl, ids))) {
				return true;
			}
		}
		return false;
	}

	private static boolean astMentionsAny(GrammarAST node, String[] ids) {
		if (node == null) {
			return false;
		}
		if (node.getType() == ANTLRParser.ARG_ACTION) {
			if (textMentionsAny(node.getText(), ids)) {
				return true;
			}
		}
		else if (node instanceof ActionAST && !isSyntheticPrecedencePred(node)) {
			if (textMentionsAny(node.getText(), ids)) {
				return true;
			}
		}
		if (node instanceof GrammarASTWithOptions) {
			for (GrammarAST optVal : ((GrammarASTWithOptions) node).getOptions().values()) {
				if (optVal != null && (textMentionsAny(optVal.getText(), ids) || astMentionsAny(optVal, ids))) {
					return true;
				}
			}
		}
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			Object child = node.getChild(i);
			if (child instanceof GrammarAST && astMentionsAny((GrammarAST) child, ids)) {
				return true;
			}
		}
		return false;
	}

	private static boolean textMentionsAny(String text, String[] ids) {
		if (text == null) {
			return false;
		}
		for (int i = 0; i < ids.length; i++) {
			if (JavaIdentifierScanner.containsIdentifier(text, ids[i])) {
				return true;
			}
		}
		return false;
	}
}
