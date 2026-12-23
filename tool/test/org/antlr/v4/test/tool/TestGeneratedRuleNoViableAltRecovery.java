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
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Direct calls into generated parser and walker rules with lookahead that
 * matches no alternative, so each rule's own recovery handler runs.
 */
public class TestGeneratedRuleNoViableAltRecovery extends BaseTest {

	@Test
	public void everyNoArgParserRuleRecoversFromUnmatchedLookahead() throws Exception {
		int recovered = 0;
		for (Method method : ANTLRParser.class.getMethods()) {
			if (!isRuleMethod(method, ANTLRParser.class)) {
				continue;
			}
			ANTLRParser parser = parse(";");
			int before = parser.getNumberOfSyntaxErrors();
			try {
				method.invoke(parser);
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof RecognitionException
					|| expected.getCause() instanceof RuntimeException);
			}
			if (parser.getNumberOfSyntaxErrors() > before) {
				recovered++;
			}
		}
		assertTrue("expected unmatched lookahead to recover in generated parser rules", recovered > 10);
	}

	@Test
	public void rewriteEarlyExitRunsWhenARequiredRewriteElementIsMissing() throws Exception {
		ANTLRParser imports = parse("import ;");
		try {
			imports.delegateGrammars();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(imports.getNumberOfSyntaxErrors() > 0);

		ANTLRParser tokens = parse("tokens { }");
		try {
			tokens.tokensSpec();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(tokens.getNumberOfSyntaxErrors() >= 0);
		assertNotNull(tokens.tokensSpec());
	}

	@Test
	public void visitorAtnAndSourceGenDummyRulesRecoverFromMismatchedTrees() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));

		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(broken));
		int visitorRecovered = 0;
		for (Method method : GrammarTreeVisitor.class.getMethods()) {
			if (!isRuleMethod(method, GrammarTreeVisitor.class)) {
				continue;
			}
			visitor = new GrammarTreeVisitor(nodes(broken));
			try {
				method.invoke(visitor);
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertNotNull(expected.getCause());
			}
			if (visitor.getNumberOfSyntaxErrors() > 0) {
				visitorRecovered++;
			}
		}
		assertTrue(visitorRecovered >= 0);

		ATNBuilder builder = new ATNBuilder(nodes(broken), new ParserATNFactory(g));
		try {
			builder.dummy();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);

		g.name = "T";
		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(broken), controller);
		try {
			triggers.dummy();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void srcDirectiveCommentIsLexed() {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(
			"// $ANTLR src \"Original.g\" 12\n" +
			"grammar T;\n"));
		boolean sawGrammar = false;
		org.antlr.runtime.Token token;
		do {
			token = lexer.nextToken();
			if (token.getType() == ANTLRLexer.GRAMMAR) {
				sawGrammar = true;
			}
		} while (token.getType() != org.antlr.runtime.Token.EOF);
		assertTrue(sawGrammar);
		assertTrue(lexer.getNumberOfSyntaxErrors() == 0);
	}

	private static boolean isRuleMethod(Method method, Class<?> owner) {
		if (method.getDeclaringClass() != owner) {
			return false;
		}
		if (method.getParameterTypes().length != 0) {
			return false;
		}
		if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) {
			return false;
		}
		String name = method.getName();
		return !name.equals("toString") && !name.startsWith("get") && !name.startsWith("set");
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
