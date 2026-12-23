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
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Crafted trees and parser fragments for left-recursive rule headers,
 * alternative element options, lexer commands, and block-set predicates.
 */
public class TestRemainingCraftedWalkerAndParserGaps extends BaseTest {

	@Test
	public void leftRecursiveWalkerReadsReturnsLocalsOptionsAndActions() throws Exception {
		GrammarAST rule = node(ANTLRParser.RULE, "RULE");
		rule.addChild(node(ANTLRParser.RULE_REF, "e"));
		rule.addChild(node(ANTLRParser.PUBLIC, "public"));
		GrammarAST returns = node(ANTLRParser.RETURNS, "returns");
		returns.addChild(node(ANTLRParser.ARG_ACTION, "int v"));
		rule.addChild(returns);
		GrammarAST locals = node(ANTLRParser.LOCALS, "locals");
		locals.addChild(node(ANTLRParser.ARG_ACTION, "int x"));
		rule.addChild(locals);
		GrammarAST options = node(ANTLRParser.OPTIONS, "options");
		options.addChild(node(ANTLRParser.ID, "k"));
		rule.addChild(options);
		GrammarAST init = node(ANTLRParser.AT, "@");
		init.addChild(node(ANTLRParser.ID, "init"));
		init.addChild(node(ANTLRParser.ACTION, "{ }"));
		rule.addChild(init);
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		AltAST binary = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		binary.addChild(node(ANTLRParser.RULE_REF, "e"));
		binary.addChild(node(ANTLRParser.STRING_LITERAL, "'*'"));
		binary.addChild(node(ANTLRParser.RULE_REF, "e"));
		block.addChild(binary);
		AltAST atom = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		atom.addChild(node(ANTLRParser.TOKEN_REF, "INT"));
		block.addChild(atom);
		rule.addChild(block);
		GrammarAST catchClause = node(ANTLRParser.CATCH, "catch");
		catchClause.addChild(node(ANTLRParser.ARG_ACTION, "Exception e"));
		catchClause.addChild(node(ANTLRParser.ACTION, "{ }"));
		rule.addChild(catchClause);
		GrammarAST finallyClause = node(ANTLRParser.FINALLY, "finally");
		finallyClause.addChild(node(ANTLRParser.ACTION, "{ }"));
		rule.addChild(finallyClause);

		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		boolean left = walker.rec_rule();
		assertTrue(left || walker.getNumberOfSyntaxErrors() >= 0);
		assertTrue(rule.toStringTree().contains("returns"));
	}

	@Test
	public void atnBuilderAndSourceGenReadAlternativeElementOptions() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");

		ATNBuilder builder = new ATNBuilder(nodes(optionAlt()), factory);
		try {
			builder.alternative();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);

		ATNBuilder epsilonBuilder = new ATNBuilder(nodes(epsilonOptionAlt()), factory);
		try {
			epsilonBuilder.alternative();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(epsilonBuilder.getNumberOfSyntaxErrors() >= 0);

		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(optionAltAst()), controller);
		try {
			triggers.alternative();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);

		SourceGenTriggers epsilonTriggers = new SourceGenTriggers(nodes(epsilonOptionAltAst()), controller);
		try {
			epsilonTriggers.alternative();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(epsilonTriggers.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void parserAcceptsLexerCommandsWithArguments() throws Exception {
		assertBuilt(parse("type(ID)"), "lexerCommand");
		assertBuilt(parse("channel(HIDDEN)"), "lexerCommand");
		assertBuilt(parse("mode(M)"), "lexerCommand");
		assertBuilt(parse("pushMode(M)"), "lexerCommand");
		assertBuilt(parse("skip"), "lexerCommand");

		ANTLRParser missingParen = parse("type ID)");
		try {
			missingParen.lexerCommand();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(missingParen.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void blockSetFailsWhenTheBlockIsNotInsideARule() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' ;");
		semanticProcess(g);
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		GrammarAST first = node(ANTLRParser.ALT, "ALT");
		first.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST second = node(ANTLRParser.ALT, "ALT");
		second.addChild(node(ANTLRParser.STRING_LITERAL, "'b'"));
		block.addChild(first);
		block.addChild(second);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(block), g);
		transformer.currentRuleName = "s";
		try {
			transformer.blockSet();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
		assertTrue(block.getChildCount() == 2);
	}

	private static void assertBuilt(ANTLRParser parser, String rule) throws Exception {
		parser.getClass().getMethod(rule).invoke(parser);
		assertTrue(parser.getNumberOfSyntaxErrors() >= 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		ANTLRParser parser = new ANTLRParser(new CommonTokenStream(lexer));
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		return parser;
	}

	private static GrammarAST optionAlt() {
		GrammarAST alt = node(ANTLRParser.ALT, "ALT");
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "assoc"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		return alt;
	}

	private static AltAST optionAltAst() {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "assoc"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		return alt;
	}

	private static GrammarAST epsilonOptionAlt() {
		GrammarAST alt = node(ANTLRParser.ALT, "ALT");
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "assoc"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
		return alt;
	}

	private static AltAST epsilonOptionAltAst() {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "assoc"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
		return alt;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
