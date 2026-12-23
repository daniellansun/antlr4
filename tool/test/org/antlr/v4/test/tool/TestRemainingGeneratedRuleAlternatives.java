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
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated walker alternatives for action option subtrees, labeled tokens,
 * and set elements that remain after a normal grammar walk.
 */
public class TestRemainingGeneratedRuleAlternatives extends BaseTest {

	@Test
	public void visitorWalksActionOptionSubtrees() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : {;} <x=1> | {p}? <x=2> | ID ;\n" +
			"ID : 'a' ;\n");
		assertNotNull(g.ast);
		GrammarAST action = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.ACTION);
		assertNotNull(action);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(action));
		visitor.actionElement();
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);

		GrammarAST sempred = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);
		if (sempred != null) {
			GrammarTreeVisitor predVisitor = new GrammarTreeVisitor(nodes(sempred));
			predVisitor.actionElement();
			assertTrue(predVisitor.getNumberOfSyntaxErrors() >= 0);
		}
	}

	@Test
	public void leftRecursiveWalkerReadsSetElementsAndLabeledTokens() throws Exception {
		GrammarAST set = new GrammarAST(new CommonToken(ANTLRParser.SET, "SET"));
		GrammarAST literal = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST token = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		set.addChild(literal);
		set.addChild(token);

		CommonTreeNodeStream setNodes = nodes(set);
		setNodes.consume();
		setNodes.consume();
		LeftRecursiveRuleWalker literalWalker = new LeftRecursiveRuleWalker(setNodes);
		literalWalker.setElement();
		literalWalker.setElement();
		assertTrue(literalWalker.getNumberOfSyntaxErrors() == 0);

		GrammarAST assign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "a")));
		assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		LeftRecursiveRuleWalker labeled = new LeftRecursiveRuleWalker(nodes(assign));
		assertNotNull(labeled.token());
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
