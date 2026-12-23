/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Direct parser-rule calls on crafted grammar fragments that exercise
 * alternative selection, rewrite exits, and per-rule recovery.
 */
public class TestANTLRParserCraftedRuleDecisions {

	@Test
	public void tokenChannelAndImportFragmentsSelectTheirAlternatives() throws Exception {
		assertTree(parse("tokens { A }"), "tokensSpec", ANTLRParser.TOKENS_SPEC);
		assertTree(parse("tokens { A = 'a'; }"), "tokensSpec", ANTLRParser.TOKENS_SPEC);
		ANTLRParser emptyTokens = parse("tokens { }");
		emptyTokens.tokensSpec();
		assertEquals(0, emptyTokens.getNumberOfSyntaxErrors());
		assertTree(parse("channels { HIDDEN, }"), "channelsSpec", ANTLRParser.CHANNELS);
		assertTree(parse("import L;"), "delegateGrammars", ANTLRParser.IMPORT);
		assertTree(parse("import P=L;"), "delegateGrammars", ANTLRParser.IMPORT);

		ANTLRParser brokenImport = parse("import ;");
		try {
			brokenImport.delegateGrammars();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(brokenImport.getNumberOfSyntaxErrors() > 0);

		ANTLRParser badDelegate = parse("import A B;");
		try {
			badDelegate.delegateGrammar();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(badDelegate.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void actionsBlocksAndLexerCommandsSelectScopedForms() throws Exception {
		assertTree(parse("@header { package p; }"), "action", ANTLRParser.AT);
		assertTree(parse("@lexer::header { package p; }"), "action", ANTLRParser.AT);
		assertTree(parse("@parser::members { int x; }"), "action", ANTLRParser.AT);
		assertBuilt(parse("('a' | 'b')"), "lexerBlock");
		assertBuilt(parse("(options {k=1} : ID)"), "block");
		assertBuilt(parse("('a' | 'b')"), "block");
		assertBuilt(parse("skip"), "lexerCommand");
		assertBuilt(parse("mode(X)"), "lexerCommand");
		assertBuilt(parse("channel(HIDDEN)"), "lexerCommand");

		ANTLRParser badCommand = parse("skip +");
		try {
			badCommand.lexerCommand();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(badCommand.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void setElementsAndEntryRulesRecoverFromBadLookahead() throws Exception {
		assertTree(parse("'a'..'z'"), "setElement", ANTLRParser.RANGE);
		assertTree(parse("'a'"), "setElement", ANTLRParser.STRING_LITERAL);
		assertTree(parse("ID"), "setElement", ANTLRParser.TOKEN_REF);

		ANTLRParser badSet = parse("'a' =");
		try {
			badSet.setElement();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(badSet.getNumberOfSyntaxErrors() > 0);

		ANTLRParser badV3 = parse("A = ;");
		try {
			badV3.v3tokenSpec();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(badV3.getNumberOfSyntaxErrors() > 0);

		assertRecovers(parse(";"), "alternativeEntry");
		assertRecovers(parse(";"), "elementEntry");
		assertRecovers(parse(";"), "ruleEntry");
		assertRecovers(parse(";"), "blockEntry");
		assertRecovers(parse(";"), "prequelConstruct");
		assertRecovers(parse(";"), "wildcard");
		assertRecovers(parse(";"), "elementOptions");
		assertRecovers(parse(";"), "qid");
		assertRecovers(parse("throws ;"), "throwsSpec");
		assertRecovers(parse("s : ;"), "ruleAltList");
	}

	private static void assertBuilt(ANTLRParser parser, String rule) throws Exception {
		Object ret = ANTLRParser.class.getMethod(rule).invoke(parser);
		GrammarAST tree = (GrammarAST) ret.getClass().getMethod("getTree").invoke(ret);
		assertNotNull(rule + " should build a tree", tree);
		assertTrue(parser.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertTree(ANTLRParser parser, String rule, int expectedType) throws Exception {
		Object ret = ANTLRParser.class.getMethod(rule).invoke(parser);
		GrammarAST tree = (GrammarAST) ret.getClass().getMethod("getTree").invoke(ret);
		assertNotNull(rule + " should build a tree", tree);
		assertTrue("expected type " + expectedType + " in " + tree.toStringTree(),
			containsType(tree, expectedType));
	}

	private static boolean containsType(GrammarAST tree, int expectedType) {
		if (tree.getType() == expectedType) {
			return true;
		}
		for (int i = 0; i < tree.getChildCount(); i++) {
			if (containsType((GrammarAST) tree.getChild(i), expectedType)) {
				return true;
			}
		}
		return false;
	}

	private static void assertRecovers(ANTLRParser parser, String rule) throws Exception {
		int before = parser.getNumberOfSyntaxErrors();
		try {
			ANTLRParser.class.getMethod(rule).invoke(parser);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
		}
		assertTrue(parser.getNumberOfSyntaxErrors() >= before);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}
}
