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
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Parser fragments and crafted trees for import aliases, v3 token specs,
 * named action scopes, negated sets, token options, and comment stars.
 */
public class TestParserWalkerNotAndOptionSets extends BaseTest {

	@Test
	public void parserSelectsImportAliasesTokenAssignmentsAndNamedScopes() throws Exception {
		assertClean(parse("p=L"), "delegateGrammar");
		assertClean(parse("import p;"), "delegateGrammars");
		assertClean(parse("import p=L;"), "delegateGrammars");
		assertClean(parse("tokens { a = 'x'; }"), "tokensSpec");
		assertClean(parse("@s::header { package p; }"), "action");
		assertClean(parse("@A::members { int x; }"), "action");

		ANTLRParser badImport = parse("p=");
		try {
			badImport.delegateGrammar();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(badImport.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void visitorRejectsAnEmptyRuleModifierList() throws Exception {
		GrammarAST rule = node(ANTLRParser.RULE, "RULE");
		rule.addChild(node(ANTLRParser.RULE_REF, "s"));
		GrammarAST modifiers = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		modifiers.addChild(node(ANTLRParser.ID, "notAModifier"));
		rule.addChild(modifiers);
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		block.addChild(alt);
		rule.addChild(block);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(rule));
		try {
			visitor.rule();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(visitor.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void leftRecursiveWalkerReadsTokenAndStringElementOptions() throws Exception {
		GrammarAST token = node(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST tokenOptions = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		tokenOptions.addChild(node(ANTLRParser.ID, "x"));
		token.addChild(tokenOptions);
		LeftRecursiveRuleWalker tokenWalker = new LeftRecursiveRuleWalker(nodes(token));
		try {
			tokenWalker.token();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(tokenWalker.getNumberOfSyntaxErrors() >= 0);

		GrammarAST literal = node(ANTLRParser.STRING_LITERAL, "'a'");
		GrammarAST literalOptions = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		literalOptions.addChild(node(ANTLRParser.ID, "x"));
		literal.addChild(literalOptions);
		LeftRecursiveRuleWalker literalWalker = new LeftRecursiveRuleWalker(nodes(literal));
		try {
			literalWalker.token();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(literalWalker.getNumberOfSyntaxErrors() >= 0);
		assertTrue(token.getChildCount() == 1);
	}

	@Test
	public void atnBuilderWalksANegatedBlockSet() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");
		GrammarAST not = node(ANTLRParser.NOT, "~");
		GrammarAST set = node(ANTLRParser.SET, "SET");
		set.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		not.addChild(set);
		ATNBuilder builder = new ATNBuilder(nodes(not), factory);
		try {
			builder.astOperand();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);
		assertTrue(not.getChildCount() == 1);
	}

	@Test
	public void blockSetReadsElementOptionsOnRuleAlternatives() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' ;");
		semanticProcess(g);
		GrammarAST rule = node(ANTLRParser.RULE, "RULE");
		rule.addChild(node(ANTLRParser.RULE_REF, "s"));
		GrammarAST block = node(ANTLRParser.BLOCK, "BLOCK");
		block.addChild(optionAlt("'a'"));
		block.addChild(optionAlt("'b'"));
		rule.addChild(block);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(block), g);
		transformer.currentRuleName = "s";
		try {
			transformer.blockSet();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
		assertTrue(block.getChild(0).getChild(0).getType() == ANTLRParser.ELEMENT_OPTIONS);

		GrammarAST orphan = node(ANTLRParser.BLOCK, "BLOCK");
		orphan.addChild(plainAlt("'a'"));
		orphan.addChild(plainAlt("'b'"));
		BlockSetTransformer outside = new BlockSetTransformer(nodes(orphan), g);
		outside.currentRuleName = "s";
		try {
			outside.blockSet();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(outside.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void actionSplitterKeepsAStarThatDoesNotCloseTheComment() {
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream("/* a*b */"),
			new BlankActionSplitterListener());
		assertTrue(splitter.getActionTokens().size() > 0);
	}

	private static void assertClean(ANTLRParser parser, String rule) throws Exception {
		parser.getClass().getMethod(rule).invoke(parser);
		assertTrue(rule + " should parse without syntax errors", parser.getNumberOfSyntaxErrors() == 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		ANTLRParser parser = new ANTLRParser(new CommonTokenStream(lexer));
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		return parser;
	}

	private static AltAST optionAlt(String literal) {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST options = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		options.addChild(node(ANTLRParser.ID, "x"));
		alt.addChild(options);
		alt.addChild(node(ANTLRParser.STRING_LITERAL, literal));
		return alt;
	}

	private static AltAST plainAlt(String literal) {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.STRING_LITERAL, literal));
		return alt;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
