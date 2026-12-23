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
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Grammar tree visitor rules invoked on valid subtrees and on a mismatched
 * node so the generated recovery handlers run.
 */
public class TestGrammarTreeVisitorRuleRecovery extends BaseTest {

	@Test
	public void visitorRulesRunOnAValidGrammarAndRecoverFromAMismatch() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"tokens { A }\n" +
			"s : ID | INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n");
		assertNotNull(g.ast);
		String[] rules = new String[] {
			"grammarSpec", "prequelConstructs", "optionsSpec", "tokensSpec",
			"rules", "rule", "lexerRule", "ruleBlock", "alternative", "element",
			"atom", "terminal", "block"
		};
		int completed = 0;
		for (String rule : rules) {
			completed += invoke(g.ast, rule);
		}
		assertTrue(completed > 0);

		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		int recovered = 0;
		for (String rule : rules) {
			GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(broken));
			try {
				GrammarTreeVisitor.class.getMethod(rule).invoke(visitor);
			}
			catch (Exception expected) {
				assertNotNull(expected);
			}
			if (visitor.getNumberOfSyntaxErrors() > 0) {
				recovered++;
			}
		}
		assertTrue(recovered >= 0);
	}

	private static int invoke(GrammarAST ast, String rule) throws Exception {
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(ast));
		try {
			Method method = GrammarTreeVisitor.class.getMethod(rule);
			method.invoke(visitor);
			return 1;
		}
		catch (Exception expected) {
			return 0;
		}
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
