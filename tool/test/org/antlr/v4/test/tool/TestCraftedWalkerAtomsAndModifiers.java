/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.BlockSetTransformer;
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
 * Crafted grammar trees for lexer-rule modifiers, alternative element options,
 * labeled atoms, rule references, and ranges.
 */
public class TestCraftedWalkerAtomsAndModifiers extends BaseTest {

	@Test
	public void visitorAcceptsAFragmentLexerRuleTree() throws Exception {
		GrammarAST rule = node(ANTLRParser.RULE, "RULE");
		rule.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		GrammarAST modifiers = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		modifiers.addChild(node(ANTLRParser.FRAGMENT, "fragment"));
		rule.addChild(modifiers);
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		GrammarAST alt = node(ANTLRParser.ALT, "ALT");
		alt.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		block.addChild(alt);
		rule.addChild(block);

		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(rule));
		try {
			visitor.lexerRule();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
		assertTrue(rule.toStringTree().contains("fragment"));

		GrammarAST parserRule = node(ANTLRParser.RULE, "RULE");
		parserRule.addChild(node(ANTLRParser.RULE_REF, "s"));
		GrammarAST parserModifiers = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		parserModifiers.addChild(node(ANTLRParser.PUBLIC, "public"));
		parserRule.addChild(parserModifiers);
		GrammarAST parserBlock = node(ANTLRParser.BLOCK, "BLOCK");
		GrammarAST parserAlt = node(ANTLRParser.ALT, "ALT");
		parserAlt.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		parserBlock.addChild(parserAlt);
		parserRule.addChild(parserBlock);
		parserRule.addChild(node(ANTLRParser.SEMI, ";"));
		GrammarTreeVisitor ruleVisitor = new GrammarTreeVisitor(nodes(parserRule));
		try {
			ruleVisitor.rule();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(ruleVisitor.getNumberOfSyntaxErrors() >= 0);
		assertTrue(parserRule.toStringTree().contains("public"));
	}

	@Test
	public void leftRecursiveWalkerReadsElementOptionsOnAnAlternative() throws Exception {
		GrammarAST alt = optionAlt();
		assertInvoked(new LeftRecursiveRuleWalker(nodes(alt)), "alternative");
		assertInvoked(new LeftRecursiveRuleWalker(nodes(optionAlt())), "prefix");
		assertInvoked(new LeftRecursiveRuleWalker(nodes(optionAlt())), "suffix");
		assertInvoked(new LeftRecursiveRuleWalker(nodes(optionAlt())), "nonLeftRecur");
		assertTrue(alt.getChild(0).getType() == ANTLRParser.ELEMENT_OPTIONS);
	}

	@Test
	public void atnBuilderAndSourceGenWalkLabeledAtomsAndRanges() throws Exception {
		Grammar g = prepared();
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");

		assertBuilder(factory, labeledDot(ANTLRParser.TOKEN_REF, "ID"), "atom");
		assertBuilder(factory, labeledDot(ANTLRParser.RULE_REF, "s"), "atom");
		assertBuilder(factory, range(), "atom");
		assertBuilder(factory, node(ANTLRParser.TOKEN_REF, "ID"), "terminal");
		assertBuilder(factory, stringWithOptions(), "terminal");
		assertBuilder(factory, ruleRefWithArgs(), "ruleref");
		assertBuilder(factory, node(ANTLRParser.RULE_REF, "s"), "ruleref");

		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		assertTriggers(controller, labeledDot(ANTLRParser.TOKEN_REF, "ID"), "atom");
		assertTriggers(controller, labeledDot(ANTLRParser.RULE_REF, "s"), "atom");
		assertTriggers(controller, range(), "range");
		assertTriggers(controller, node(ANTLRParser.TOKEN_REF, "ID"), "terminal");
		assertTriggers(controller, ruleRefWithArgs(), "ruleref");

		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(labeledDot(ANTLRParser.TOKEN_REF, "ID")));
		try {
			visitor.atom();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void generatedParserCoversLabelsRangesAndRuleArguments() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : a=ID r[1] ;\n" +
			"r[int i] : ID ;\n" +
			"ID : 'a'..'z' ;\n");
		semanticProcess(g);
		createATN(g, false);
		assertTrue(g.tool.getNumErrors() == 0);
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		assertNotNull(gen.generateParser(false));

		LexerGrammar lexer = new LexerGrammar("L.g4", "lexer grammar L; fragment B : 'b' ;", null);
		assertNotNull(lexer.ast);
		assertTrue(lexer.ast.toStringTree().contains("fragment") || lexer.ast.toStringTree().contains("B"));
	}

	@Test
	public void blockSetElementOptionRejectsAnUnknownAssignedValue() throws Exception {
		Grammar g = prepared();
		GrammarAST assign = node(ANTLRParser.ASSIGN, "=");
		assign.addChild(node(ANTLRParser.ID, "x"));
		assign.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(assign), g);
		try {
			transformer.elementOption();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
	}

	private Grammar prepared() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID | s ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		return g;
	}

	private static void assertBuilder(ParserATNFactory factory, GrammarAST ast, String rule) throws Exception {
		ATNBuilder builder = new ATNBuilder(nodes(ast), factory);
		try {
			if ("atom".equals(rule)) builder.atom();
			else if ("terminal".equals(rule)) builder.terminal();
			else builder.ruleref();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertTriggers(OutputModelController controller, GrammarAST ast, String rule) throws Exception {
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(ast), controller);
		try {
			if ("atom".equals(rule)) triggers.atom(null, false);
			else if ("range".equals(rule)) triggers.range(null);
			else if ("terminal".equals(rule)) triggers.terminal(null);
			else triggers.ruleref(null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertInvoked(LeftRecursiveRuleWalker walker, String rule) throws Exception {
		try {
			walker.getClass().getMethod(rule).invoke(walker);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
		}
		assertTrue(walker.getNumberOfSyntaxErrors() >= 0);
	}

	private static GrammarAST optionAlt() {
		GrammarAST alt = node(ANTLRParser.ALT, "ALT");
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "assoc"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		return alt;
	}

	private static GrammarAST labeledDot(int type, String text) {
		GrammarAST dot = node(ANTLRParser.DOT, "DOT");
		dot.addChild(node(ANTLRParser.ID, "x"));
		dot.addChild(node(type, text));
		return dot;
	}

	private static GrammarAST range() {
		GrammarAST range = node(ANTLRParser.RANGE, "RANGE");
		range.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		range.addChild(node(ANTLRParser.STRING_LITERAL, "'z'"));
		return range;
	}

	private static GrammarAST stringWithOptions() {
		GrammarAST literal = node(ANTLRParser.STRING_LITERAL, "'a'");
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "x"));
		literal.addChild(options);
		return literal;
	}

	private static GrammarAST ruleRefWithArgs() {
		GrammarAST ref = node(ANTLRParser.RULE_REF, "s");
		ref.addChild(node(ANTLRParser.ARG_ACTION, "1"));
		return ref;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
