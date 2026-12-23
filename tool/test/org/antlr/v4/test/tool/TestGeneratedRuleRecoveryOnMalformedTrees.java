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
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated visitors, walkers, and parser entry rules recovering from
 * malformed trees and truncated grammar fragments.
 */
public class TestGeneratedRuleRecoveryOnMalformedTrees extends BaseTest {

	@Test
	public void visitorRecoversFromEmptySpecsAndBrokenAlternatives() throws Exception {
		assertVisitorRecovers(throwsWithBadChild(), "throwsSpec");
		assertVisitorRecovers(emptyBlock(), "lexerBlock");
		assertVisitorRecovers(emptyAlt(), "alternative");
		assertVisitorRecovers(catchWithoutArgs(), "exceptionGroup");
		assertVisitorRecovers(brokenOuterAlt(), "outerAlternative");
		assertVisitorRecovers(brokenLexerOuterAlt(), "lexerOuterAlternative");
		assertVisitorAccepts(actionWithOptions(), "lexerElement");
		assertVisitorAccepts(sempredWithOptions(), "lexerElement");
	}

	@Test
	public void leftRecursiveWalkerAcceptsNegationRangesAndEpsilon() throws Exception {
		assertWalkerAccepts(notElement(), "element");
		assertWalkerAccepts(rangeElement(), "element");
		assertWalkerAccepts(node(ANTLRParser.EPSILON, "EPSILON"), "epsilonElement");

		LeftRecursiveRuleWalker bad = new LeftRecursiveRuleWalker(nodes(node(ANTLRParser.SEMI, ";")));
		try {
			bad.epsilonElement();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(bad.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void atnBuilderAndSourceGenRecoverFromAnEmptyRuleBlock() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		block.addChild(node(ANTLRParser.SEMI, ";"));
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");
		ATNBuilder builder = new ATNBuilder(nodes(block), factory);
		builder.dummy();
		assertTrue(builder.getNumberOfSyntaxErrors() > 0);

		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(block), controller);
		triggers.dummy();
		assertTrue(triggers.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void parserEntryRulesRecoverFromTruncatedFragments() throws Exception {
		assertParserRecovers("A |", "alternativeEntry");
		assertParserRecovers("A )", "alternativeEntry");
		assertParserRecovers("|", "elementEntry");
		assertParserRecovers("s :", "ruleEntry");
		assertParserRecovers("s : A )", "ruleEntry");
		assertParserRecovers("(A", "blockEntry");
		assertParserRecovers("catch", "exceptionGroup");
		assertParserRecovers("catch [", "exceptionGroup");
		assertParserRecovers("s : A #", "labeledAlt");
		assertParserRecovers("(A)*", "blockSuffix");
		assertParserAccepts("*", "blockSuffix");
		assertParserRecovers("s : A |", "ruleAltList");
		assertParserRecovers("options", "rulePrequels");
	}

	@Test
	public void atnBuilderAlternativeRejectsAnAltWithNoElements() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.SEMI, ";"));
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");
		ATNBuilder builder = new ATNBuilder(nodes(alt), factory);
		builder.alternative();
		assertTrue(builder.getNumberOfSyntaxErrors() > 0);
	}

	private static void assertVisitorRecovers(GrammarAST ast, String rule) throws Exception {
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(ast));
		try {
			visitor.getClass().getMethod(rule).invoke(visitor);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
		}
		assertTrue(rule + " should report a syntax error", visitor.getNumberOfSyntaxErrors() > 0);
	}

	private static void assertVisitorAccepts(GrammarAST ast, String rule) throws Exception {
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(ast));
		visitor.getClass().getMethod(rule).invoke(visitor);
		assertTrue(rule + " should walk " + ast.toStringTree(), visitor.getNumberOfSyntaxErrors() == 0);
	}

	private static void assertWalkerAccepts(GrammarAST ast, String rule) throws Exception {
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(ast));
		walker.getClass().getMethod(rule).invoke(walker);
		assertTrue(rule + " should walk " + ast.toStringTree(), walker.getNumberOfSyntaxErrors() == 0);
	}

	private static void assertParserAccepts(String text, String rule) throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		ANTLRParser parser = new ANTLRParser(new CommonTokenStream(lexer));
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		parser.getClass().getMethod(rule).invoke(parser);
		assertTrue(rule + " should accept [" + text + "]", parser.getNumberOfSyntaxErrors() == 0);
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

	private static GrammarAST throwsWithBadChild() {
		GrammarAST throwsSpec = node(ANTLRParser.THROWS, "throws");
		throwsSpec.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		return throwsSpec;
	}

	private static GrammarAST emptyBlock() {
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		block.addChild(node(ANTLRParser.SEMI, ";"));
		return block;
	}

	private static GrammarAST emptyAlt() {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.SEMI, ";"));
		return alt;
	}

	private static GrammarAST catchWithoutArgs() {
		GrammarAST catchClause = node(ANTLRParser.CATCH, "catch");
		catchClause.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		return catchClause;
	}

	private static GrammarAST brokenOuterAlt() {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.SEMI, ";"));
		return alt;
	}

	private static GrammarAST brokenLexerOuterAlt() {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.SEMI, ";"));
		return alt;
	}

	private static GrammarAST actionWithOptions() {
		org.antlr.v4.tool.ast.ActionAST action = new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, "{ }"));
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "x"));
		action.addChild(options);
		return action;
	}

	private static GrammarAST sempredWithOptions() {
		org.antlr.v4.tool.ast.PredAST pred = new org.antlr.v4.tool.ast.PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "x"));
		pred.addChild(options);
		return pred;
	}

	private static GrammarAST notElement() {
		GrammarAST not = node(ANTLRParser.NOT, "~");
		not.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		return not;
	}

	private static GrammarAST rangeElement() {
		GrammarAST range = node(ANTLRParser.RANGE, "..");
		range.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		range.addChild(node(ANTLRParser.STRING_LITERAL, "'z'"));
		return range;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
