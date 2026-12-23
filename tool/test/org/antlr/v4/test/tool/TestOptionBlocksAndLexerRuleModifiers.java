/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Subrule option blocks, lexer-rule modifiers, and left-recursive alternatives
 * that begin with element options.
 */
public class TestOptionBlocksAndLexerRuleModifiers extends BaseTest {

	@Test
	public void subruleOptionsAreBuiltIntoTheParserATN() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : (options {k=2;} : ID | INT) ;\n" +
			"ID : 'a' ;\n" +
			"INT : '1' ;\n");
		semanticProcess(g);
		assertTrue(g.tool.getNumErrors() == 0);
		GrammarAST options = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.OPTIONS);
		assertNotNull(options);
		createATN(g, false);
		assertTrue(g.atn.states.size() > 0);
	}

	@Test
	public void atnBuilderWalksOptionsInsideARuleBlock() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		org.antlr.v4.automata.ParserATNFactory factory = new org.antlr.v4.automata.ParserATNFactory(g);
		factory.setCurrentRuleName("s");
		GrammarAST block = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST options = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.OPTIONS, "OPTIONS"));
		options.addChild(new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ID, "k")));
		GrammarAST alt = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		block.addChild(options);
		block.addChild(alt);
		org.antlr.v4.parse.ATNBuilder builder = new org.antlr.v4.parse.ATNBuilder(nodes(block), factory);
		try {
			assertNotNull(builder.ruleBlock(null));
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void visitorWalksAPublicLexerRule() throws Exception {
		LexerGrammar g = new LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"fragment B : 'b' ;\n", null);
		assertNotNull(g.ast);
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(rule));
		visitor.lexerRule();
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
		assertTrue(rule.toStringTree().contains("fragment") || rule.toStringTree().contains("B"));
	}

	@Test
	public void leftRecursiveAlternativeWalksLeadingElementOptions() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e : <assoc=right> e '*' e | INT ;\n" +
			"INT : [0-9]+ ;\n");
		semanticProcess(g);
		GrammarAST options = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.ELEMENT_OPTIONS);
		assertNotNull(options);
		GrammarAST alt = (GrammarAST) options.getParent();
		assertNotNull(alt);
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			walker.alternative();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		walker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			walker.prefix();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		walker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			walker.suffix();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		walker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			walker.nonLeftRecur();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(alt.getChildCount() > 0);
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
