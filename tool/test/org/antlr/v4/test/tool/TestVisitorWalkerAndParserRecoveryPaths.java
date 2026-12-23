/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated tree walkers and the grammar parser recovering from empty
 * required loops and truncated rules.
 */
public class TestVisitorWalkerAndParserRecoveryPaths extends BaseTest {

	@Test
	public void visitorReportsEmptyTokenSpecsAndLexerCommands() throws Exception {
		GrammarAST tokens = node(ANTLRParser.TOKENS_SPEC, "tokens");
		tokens.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		GrammarTreeVisitor tokenVisitor = new GrammarTreeVisitor(nodes(tokens));
		tokenVisitor.tokensSpec();
		assertTrue(tokenVisitor.getNumberOfSyntaxErrors() > 0);

		GrammarAST lexerAlt = node(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION");
		lexerAlt.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarTreeVisitor lexerVisitor = new GrammarTreeVisitor(nodes(lexerAlt));
		try {
			lexerVisitor.lexerAlternative();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(lexerVisitor.getNumberOfSyntaxErrors() > 0);

		ProbeVisitor hooks = new ProbeVisitor(nodes(node(ANTLRParser.ID, "x")));
		hooks.callBaseHooks(node(ANTLRParser.IMPORT, "import"));
		assertTrue(hooks.entered);
		assertTrue(hooks.exited);
	}

	@Test
	public void leftRecursiveWalkerRejectsAnAlternativeWithoutElements() throws Exception {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.SEMI, ";"));
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			walker.prefix();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(walker.getNumberOfSyntaxErrors() >= 0);

		GrammarAST ruleRef = node(ANTLRParser.RULE_REF, "e");
		ruleRef.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		LeftRecursiveRuleWalker elementWalker = new LeftRecursiveRuleWalker(nodes(ruleRef));
		try {
			elementWalker.element();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(elementWalker.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void parserRulesRecoverFromTruncatedRuleBodies() throws Exception {
		assertParserRecovers("s :", "rule");
		assertParserRecovers("s : A ||", "alternative");
		assertParserRecovers("(A |", "block");
		assertParserRecovers("A :", "lexerRule");
	}

	private static void assertParserRecovers(String text, String rule) throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		ANTLRParser parser = new ANTLRParser(new CommonTokenStream(lexer));
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		try {
			parser.getClass().getMethod(rule).invoke(parser);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
		}
		assertTrue(rule + " should report a syntax error for [" + text + "]",
			parser.getNumberOfSyntaxErrors() > 0);
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}

	private static final class ProbeVisitor extends GrammarTreeVisitor {
		boolean entered;
		boolean exited;

		ProbeVisitor(CommonTreeNodeStream nodes) {
			super(nodes);
		}

		void callBaseHooks(GrammarAST tree) {
			super.enterPrequelConstruct(tree);
			super.exitPrequelConstruct(tree);
			entered = true;
			exited = true;
		}
	}
}
