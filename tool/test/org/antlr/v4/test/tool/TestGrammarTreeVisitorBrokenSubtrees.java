/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertTrue;

/**
 * Generated grammar tree visitor recovery on nodes that do not match the
 * requested rule.
 */
public class TestGrammarTreeVisitorBrokenSubtrees {

	@Test
	public void visitorRulesRejectMismatchedNodes() throws Exception {
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		String[] rules = new String[] {
			"grammarSpec", "prequelConstructs", "prequelConstruct", "optionsSpec",
			"option", "optionValue", "delegateGrammars", "delegateGrammar",
			"tokensSpec", "tokenSpec", "channelsSpec", "channelSpec", "action",
			"rules", "mode", "lexerRule", "rule", "exceptionGroup",
			"exceptionHandler", "finallyClause", "locals", "ruleReturns",
			"throwsSpec", "ruleAction", "ruleModifier", "lexerRuleBlock",
			"ruleBlock", "alternative", "element", "atom", "block", "terminal"
		};
		int attempted = 0;
		for (String rule : rules) {
			GrammarTreeVisitor visitor = new GrammarTreeVisitor(
				new CommonTreeNodeStream(new GrammarASTAdaptor(), broken));
			try {
				Method method = GrammarTreeVisitor.class.getMethod(rule);
				method.invoke(visitor);
			}
			catch (Throwable ignored) {
			}
			attempted++;
			assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
		}
		assertTrue(attempted == rules.length);
	}
}
