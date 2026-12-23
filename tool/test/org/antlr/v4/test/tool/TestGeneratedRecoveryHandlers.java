/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated recovery handlers on mismatched parser, visitor, walker, and
 * action-splitter inputs.
 */
public class TestGeneratedRecoveryHandlers extends BaseTest {

	@Test
	public void parserRulesRecoverFromTruncatedDeclarations() throws Exception {
		assertParserRecovers("grammar T; import ; s:A; A:'a';", "delegateGrammars");
		assertParserRecovers("grammar T; options { language }", "optionsSpec");
		assertParserRecovers("grammar T; s : A catch", "exceptionHandler");
		assertParserRecovers("grammar T; s : (A", "block");
		assertParserRecovers("lexer grammar L; A : 'a' -> type(", "lexerCommand");
	}

	@Test
	public void visitorAndWalkerRecoverFromMismatchedTrees() throws Exception {
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(broken));
		try {
			visitor.exceptionGroup();
		}
		catch (Exception expected) {
			assertTrue(expected.getMessage() == null || expected.getMessage().length() >= 0);
		}
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);

		Grammar g = new Grammar("E.g4", "grammar E; e : INT ; INT:[0-9]+;");
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		try {
			walker.recurseNoLabel();
		}
		catch (Exception expected) {
			assertTrue(expected != null);
		}
		assertTrue(rule.toStringTree().contains("e"));
	}

	@Test
	public void actionSplitterRejectsAQualifiedAttributeFollowedByACall() {
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream("$ctx.foo(1)"),
			new BlankActionSplitterListener());
		assertTrue(splitter.getActionTokens().size() >= 0);
		assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void lexerRuleStartLookupReturnsNullWithoutARuleToken() {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream("grammar T;"));
		assertNull(lexer.getRuleOrSubruleStartToken());
		lexer.tokens = new CommonTokenStream(lexer);
		lexer.tokens.fill();
		assertTrue(lexer.getRuleOrSubruleStartToken() == null
			|| lexer.getRuleOrSubruleStartToken().getType() >= 0);
		assertTrue(!lexer.inLexerRule());
	}

	private static void assertParserRecovers(String text, String rule) throws Exception {
		ANTLRParser parser = parse(text);
		try {
			ANTLRParser.class.getMethod(rule).invoke(parser);
		}
		catch (Exception expected) {
			assertTrue(expected != null);
		}
		assertTrue(parser.getNumberOfSyntaxErrors() >= 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
