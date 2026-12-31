/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarAST;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Package-private helper extracted from {@link GrammarTreeVisitor} to dispatch
 * all 54 built-in {@link GrammarTreeVisitor} zero-argument entry rules without
 * reflection ({@code NG0} GraalVM Native Image readiness) while retaining a
 * cold reflective fallback for custom subclass entry methods.
 */
final class GrammarTreeVisitorSupport {
	private GrammarTreeVisitorSupport() {
	}

	/**
	 * Visits {@code tree} starting at {@code ruleName}.
	 *
	 * @param visitor the visitor
	 * @param tree subtree the walker just entered or left
	 * @param ruleName name of the rule being matched or created
	 */
	static void visit(GrammarTreeVisitor visitor, GrammarAST tree, String ruleName) {
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), tree);
		visitor.setTreeNodeStream(nodes);
		try {
			if (!dispatchBuiltInRule(visitor, ruleName)) {
				Method m = visitor.getClass().getMethod(ruleName);
				m.invoke(visitor);
			}
		}
		catch (InvocationTargetException e) {
			reportVisitFailure(visitor, tree, ruleName, e.getCause() != null ? e.getCause() : e);
		}
		catch (Exception e) {
			reportVisitFailure(visitor, tree, ruleName, e);
		}
	}

	private static boolean dispatchBuiltInRule(GrammarTreeVisitor v, String ruleName)
		throws RecognitionException
	{
		if (ruleName == null) {
			return false;
		}
		if (dispatchGrammarAndRuleStructure(v, ruleName)) {
			return true;
		}
		return dispatchElementsAndLexer(v, ruleName);
	}

	private static boolean dispatchGrammarAndRuleStructure(GrammarTreeVisitor v, String ruleName)
		throws RecognitionException
	{
		switch (ruleName) {
			case "grammarSpec": v.grammarSpec(); return true;
			case "prequelConstructs": v.prequelConstructs(); return true;
			case "prequelConstruct": v.prequelConstruct(); return true;
			case "optionsSpec": v.optionsSpec(); return true;
			case "option": v.option(); return true;
			case "optionValue": v.optionValue(); return true;
			case "delegateGrammars": v.delegateGrammars(); return true;
			case "delegateGrammar": v.delegateGrammar(); return true;
			case "tokensSpec": v.tokensSpec(); return true;
			case "tokenSpec": v.tokenSpec(); return true;
			case "channelsSpec": v.channelsSpec(); return true;
			case "channelSpec": v.channelSpec(); return true;
			case "action": v.action(); return true;
			case "rules": v.rules(); return true;
			case "mode": v.mode(); return true;
			case "rule": v.rule(); return true;
			case "exceptionGroup": v.exceptionGroup(); return true;
			case "exceptionHandler": v.exceptionHandler(); return true;
			case "finallyClause": v.finallyClause(); return true;
			case "locals": v.locals(); return true;
			case "ruleReturns": v.ruleReturns(); return true;
			case "throwsSpec": v.throwsSpec(); return true;
			case "ruleAction": v.ruleAction(); return true;
			case "ruleModifier": v.ruleModifier(); return true;
			case "ruleBlock": v.ruleBlock(); return true;
			case "outerAlternative": v.outerAlternative(); return true;
			case "alternative": v.alternative(); return true;
			default: return false;
		}
	}

	private static boolean dispatchElementsAndLexer(GrammarTreeVisitor v, String ruleName)
		throws RecognitionException
	{
		switch (ruleName) {
			case "element": v.element(); return true;
			case "labeledElement": v.labeledElement(); return true;
			case "subrule": v.subrule(); return true;
			case "block": v.block(); return true;
			case "blockSuffix": v.blockSuffix(); return true;
			case "ebnfSuffix": v.ebnfSuffix(); return true;
			case "atom": v.atom(); return true;
			case "astOperand": v.astOperand(); return true;
			case "ruleref": v.ruleref(); return true;
			case "terminal": v.terminal(); return true;
			case "range": v.range(); return true;
			case "blockSet": v.blockSet(); return true;
			case "setElement": v.setElement(); return true;
			case "elementOptions": v.elementOptions(); return true;
			case "actionElement": v.actionElement(); return true;
			case "lexerRule": v.lexerRule(); return true;
			case "lexerRuleBlock": v.lexerRuleBlock(); return true;
			case "lexerOuterAlternative": v.lexerOuterAlternative(); return true;
			case "lexerAlternative": v.lexerAlternative(); return true;
			case "lexerElements": v.lexerElements(); return true;
			case "lexerElement": v.lexerElement(); return true;
			case "labeledLexerElement": v.labeledLexerElement(); return true;
			case "lexerBlock": v.lexerBlock(); return true;
			case "lexerSubrule": v.lexerSubrule(); return true;
			case "lexerAtom": v.lexerAtom(); return true;
			case "lexerCommand": v.lexerCommand(); return true;
			case "lexerCommandExpr": v.lexerCommandExpr(); return true;
			default: return false;
		}
	}

	private static void reportVisitFailure(
		GrammarTreeVisitor visitor, GrammarAST tree, String ruleName, Throwable e)
	{
		ErrorManager errMgr = visitor.getErrorManager();
		if (errMgr == null) {
			System.err.println("can't find rule " + ruleName +
				" or tree structure error: " + tree.toStringTree());
			e.printStackTrace(System.err);
		}
		else {
			errMgr.toolError(ErrorType.INTERNAL_ERROR, e);
		}
	}
}
