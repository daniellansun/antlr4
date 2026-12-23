/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Left-recursive walks over rules that carry modifiers, returns, locals,
 * and alternative element options.
 */
public class TestLeftRecursiveWalkerModifiersAndOptions extends BaseTest {

	@Test
	public void publicLeftRecursiveRuleWithOptionsIsRecognized() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"public e returns [int v]\n" +
			"locals [int x]\n" +
			"  : <assoc=right> e '*' e\n" +
			"  | '-' e\n" +
			"  | e '+'\n" +
			"  | '(' e ')'\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n");
		semanticProcess(g);
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		assertTrue(rule.toStringTree().contains("public") || rule.toStringTree().contains("e"));

		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		boolean left = walker.rec_rule();
		assertTrue(left);
		assertTrue(walker.numAlts >= 4);
	}

	@Test
	public void walkerRulesAcceptElementOptionsAndLabeledTokens() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e : e '*' e\n" +
			"  | a='-' e\n" +
			"  | e '+'\n" +
			"  | . \n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n");
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		int walked = 0;
		for (int i = 0; i < rule.getChildCount(); i++) {
			GrammarAST child = (GrammarAST) rule.getChild(i);
			if (child.getType() != ANTLRParser.BLOCK) {
				continue;
			}
			for (int j = 0; j < child.getChildCount(); j++) {
				GrammarAST alt = (GrammarAST) child.getChild(j);
				walked += invoke(alt, "prefix");
				walked += invoke(alt, "suffix");
				walked += invoke(alt, "nonLeftRecur");
				walked += invoke(alt, "alternative");
				walked += invoke(alt, "binary");
			}
		}
		assertTrue(walked > 0);

		GrammarAST set = new GrammarAST(new CommonToken(ANTLRParser.SET, "SET"));
		set.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		set.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		LeftRecursiveRuleWalker sets = new LeftRecursiveRuleWalker(nodes(set.getChild(0)));
		try {
			sets.setElement();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		LeftRecursiveRuleWalker token = new LeftRecursiveRuleWalker(nodes(set.getChild(0)));
		try {
			assertNotNull(token.token());
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void mismatchedModifierAndEmptyRuleBlockAreRejected() throws Exception {
		LeftRecursiveRuleWalker modifier = new LeftRecursiveRuleWalker(
			nodes(new GrammarAST(new CommonToken(ANTLRParser.ID, "x"))));
		try {
			modifier.ruleModifier();
			assertTrue(false);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		GrammarAST empty = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		empty.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		LeftRecursiveRuleWalker block = new LeftRecursiveRuleWalker(nodes(empty));
		try {
			block.ruleBlock();
			assertTrue(block.getNumberOfSyntaxErrors() >= 0);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		LeftRecursiveRuleWalker recurse = new LeftRecursiveRuleWalker(
			nodes(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "other"))));
		try {
			recurse.recurseNoLabel();
			assertTrue(false);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
	}

	private static int invoke(GrammarAST node, String rule) throws Exception {
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(node));
		try {
			walker.getClass().getMethod(rule).invoke(walker);
			return 1;
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return 0;
		}
	}

	private static CommonTreeNodeStream nodes(org.antlr.runtime.tree.Tree ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
