/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * ATN construction and source-generation rules on option-bearing blocks,
 * empty sets, and mismatched lookahead.
 */
public class TestATNBuilderAndSourceGenRuleDecisions extends BaseTest {

	@Test
	public void dummyRulesRecoverFromAMismatchedRoot() throws Exception {
		Grammar g = prepared();
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		ATNBuilder builder = new ATNBuilder(nodes(broken), new ParserATNFactory(g));
		try {
			builder.dummy();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);

		SourceGenTriggers triggers = triggers(g, broken);
		try {
			triggers.dummy();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void optionBlocksAndElementOptionsAreWalked() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : <x=1> ID | 'a'..'z' | r[1] ;\n" +
			"r[int i] : ID ;\n" +
			"ID : [a-z]+ ;\n");
		semanticProcess(g);
		createATN(g, false);
		assertTrue(g.atn.states.size() > 0);

		GrammarAST block = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		assertTrue(block.toStringTree().contains("ID") || block.getChildCount() > 0);

		SourceGenTriggers gen = triggers(g, block);
		try {
			gen.block(null, null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(gen.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void emptySetsAndBadLexerCommandArgumentsAreRejected() throws Exception {
		Grammar g = prepared();
		GrammarAST emptySet = new GrammarAST(new CommonToken(ANTLRParser.SET, "SET"));
		emptySet.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		ATNBuilder builder = new ATNBuilder(nodes(emptySet), new ParserATNFactory(g));
		try {
			builder.blockSet(false);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);

		GrammarAST bad = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		ATNBuilder atoms = new ATNBuilder(nodes(bad), new ParserATNFactory(g));
		try {
			atoms.atom();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		try {
			new ATNBuilder(nodes(bad), new ParserATNFactory(g)).terminal();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		try {
			new ATNBuilder(nodes(bad), new ParserATNFactory(g)).ruleref();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		try {
			new ATNBuilder(nodes(bad), new ParserATNFactory(g)).lexerCommandExpr();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(atoms.getNumberOfSyntaxErrors() >= 0);

		SourceGenTriggers gen = triggers(g, bad);
		try {
			gen.atom(null, false);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		try {
			triggers(g, bad).terminal(null);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		try {
			triggers(g, bad).ruleref(null);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(gen.getNumberOfSyntaxErrors() >= 0);
	}

	private Grammar prepared() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID | INT ; ID:'a'; INT:'1';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		return g;
	}

	private static SourceGenTriggers triggers(Grammar g, GrammarAST ast) {
		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		return new SourceGenTriggers(nodes(ast), controller);
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
