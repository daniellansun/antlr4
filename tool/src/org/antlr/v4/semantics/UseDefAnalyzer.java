/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.JavaIdentifierScanner;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.ActionSplitterListener;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Look for errors and deadcode stuff */
public class UseDefAnalyzer {
	// side-effect: updates Alternative with refs in actions
	/**
	 * Records token rule refs in actions.
	 *
	 * @param g grammar being processed
	 */
	public static void trackTokenRuleRefsInActions(Grammar g) {
		for (Rule r : g.rules.values()) {
			for (int i=1; i<=r.numberOfAlts; i++) {
				Alternative alt = r.alt[i];
				for (ActionAST a : alt.actions) {
					ActionSniffer sniffer =	new ActionSniffer(g, r, alt, a, a.token);
					sniffer.examineAction();
				}
			}
		}
	}

	/**
	 * Determines whether {@code actionAST} references rule attributes via ANTLR
	 * {@code $}-attribute syntax ({@link ActionSplitter} is the sole writer of
	 * {@code PredicateTransition.isCtxDependent}).
	 *
	 * <p>For Java-target parser semantic predicates where {@code isCtxDependent}
	 * remains {@code false}, emits {@link ErrorType#RAW_JAVA_CONTEXT_IN_PREDICATE}
	 * when {@link JavaIdentifierScanner#referencesParserContext(String, boolean)}
	 * finds a raw context identifier or an inconclusive lexical construct,
	 * without changing the returned boolean. With {@code isCtxDependent == false},
	 * {@code sempred} still receives a {@code null} local context during
	 * prediction; use {@code $ctx} or a label to mark the predicate
	 * context-dependent.</p>
	 *
	 * @param actionAST the action AST
	 * @return {@code true} when {@code actionAST} references rule attributes via ANTLR {@code $}-attribute syntax ({@link ActionSplitter} is the sole writer of {@code PredicateTransition.isCtxDependent})
	 */
	public static boolean actionIsContextDependent(ActionAST actionAST) {
		String text = actionAST.token.getText();
		if (text == null || text.indexOf('$') < 0) {
			if (actionAST instanceof PredAST) {
				warnIfRawJavaParserContextRef((PredAST) actionAST, text);
			}
			return false;
		}
		ANTLRStringStream in = new ANTLRStringStream(text);
		in.setLine(actionAST.token.getLine());
		in.setCharPositionInLine(actionAST.token.getCharPositionInLine());
		final boolean[] dependent = new boolean[] {false}; // can't be simple bool with anon class
		ActionSplitterListener listener = new BlankActionSplitterListener() {
			@Override
			public void nonLocalAttr(String expr, Token x, Token y) { dependent[0] = true; }
			@Override
			public void qualifiedAttr(String expr, Token x, Token y) { dependent[0] = true; }
			@Override
			public void setAttr(String expr, Token x, Token rhs) { dependent[0] = true; }
			@Override
			public void setExprAttribute(String expr) { dependent[0] = true; }
			@Override
			public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) { dependent[0] = true; }
			@Override
			public void attr(String expr, Token x) {  dependent[0] = true; }
		};
		ActionSplitter splitter = new ActionSplitter(in, listener);
		// forces eval, triggers listener methods
		splitter.getActionTokens();
		if (!dependent[0] && actionAST instanceof PredAST) {
			warnIfRawJavaParserContextRef((PredAST) actionAST, text);
		}
		return dependent[0];
	}

	private static void warnIfRawJavaParserContextRef(PredAST pred, String text) {
		if (pred.g == null || pred.g.isLexer()
				|| pred.g.tool == null || pred.g.tool.errMgr == null) {
			return;
		}
		String language = pred.g.getOptionString("language");
		if (language != null && !CodeGenerator.DEFAULT_LANGUAGE.equals(language)) {
			return;
		}
		if (JavaIdentifierScanner.referencesParserContext(text, true)) {
			pred.g.tool.errMgr.grammarError(
				ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE,
				pred.g.fileName,
				pred.token,
				text);
		}
	}

	/** Find all rules reachable from r directly or indirectly for all r in g
	 *
	 * @param g grammar being processed
	 * @return the rule dependencies
	 */
	public static Map<Rule, Set<Rule>> getRuleDependencies(Grammar g) {
		return getRuleDependencies(g, g.rules.values());
	}

	/**
	 * Returns the rule dependencies.
	 *
	 * @param g the {@code LexerGrammar} value
	 * @param modeName the mode name
	 * @return the rule dependencies
	 */
	public static Map<Rule, Set<Rule>> getRuleDependencies(LexerGrammar g, String modeName) {
		return getRuleDependencies(g, g.modes.get(modeName));
	}

	/**
	 * Returns the rule dependencies.
	 *
	 * @param g grammar being processed
	 * @param rules the rules
	 * @return the rule dependencies
	 */
	public static Map<Rule, Set<Rule>> getRuleDependencies(Grammar g, Collection<Rule> rules) {
		Map<Rule, Set<Rule>> dependencies = new HashMap<Rule, Set<Rule>>();

		for (Rule r : rules) {
			List<GrammarAST> tokenRefs = r.ast.getNodesWithType(ANTLRParser.TOKEN_REF);
			for (GrammarAST tref : tokenRefs) {
				Set<Rule> calls = org.antlr.v4.misc.Utils.getOrCreateSet(dependencies, r);
				calls.add(g.getRule(tref.getText()));
			}
		}

		return dependencies;
	}

}
