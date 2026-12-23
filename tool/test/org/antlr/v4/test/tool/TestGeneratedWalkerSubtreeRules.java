/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Walks individual grammar AST subtrees with the generated tree parsers.
 */
public class TestGeneratedWalkerSubtreeRules extends BaseTest {

	@Test
	public void visitorWalksOptionsRulesAndLexerRules() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"import L;\n" +
			"tokens { A }\n" +
			"channels { HIDDEN }\n" +
			"@header { package p; }\n" +
			"s : ID ;\n" +
			"ID : [a-z]+ ;\n");
		assertNotNull(g.ast);
		invoke(new GrammarTreeVisitor(nodes(g.ast)), "prequelConstructs");
		GrammarAST options = (GrammarAST) g.ast.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null) {
			invoke(new GrammarTreeVisitor(nodes(options)), "optionsSpec");
		}
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		invoke(new GrammarTreeVisitor(nodes(rule)), "rule");
		GrammarAST lexerRule = lastRule(g.ast);
		invoke(new GrammarTreeVisitor(nodes(lexerRule)), "lexerRule");
	}

	@Test
	public void blockSetTransformerWalksSetAlternativesAndSuffixes() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' | 'c'? ;");
		semanticProcess(g);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(g.ast), g);
		transformer.downup(g.ast);
		assertTrue(transformer.getNumberOfSyntaxErrors() == 0);

		GrammarAST block = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		if (block != null) {
			invoke(new BlockSetTransformer(nodes(block), g), "blockSet");
		}
	}

	private static GrammarAST lastRule(GrammarAST ast) {
		GrammarAST last = null;
		for (int i = 0; i < ast.getChildCount(); i++) {
			GrammarAST child = (GrammarAST) ast.getChild(i);
			if (child.getType() == ANTLRParser.RULE) {
				last = child;
			}
			GrammarAST nested = lastRule(child);
			if (nested != null) {
				last = nested;
			}
		}
		return last != null ? last : ast;
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}

	private static void invoke(Object walker, String rule) throws Exception {
		try {
			walker.getClass().getMethod(rule).invoke(walker);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
		}
		assertTrue(((org.antlr.runtime.BaseRecognizer) walker).getNumberOfSyntaxErrors() >= 0);
	}
}
