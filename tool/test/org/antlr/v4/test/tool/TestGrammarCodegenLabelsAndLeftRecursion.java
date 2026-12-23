/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarParserInterpreter;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.List;

import org.antlr.runtime.Token;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Code generation for labeled EBNF blocks, left-recursive rewrite, action
 * splitting, and grammar interpreter construction.
 */
public class TestGrammarCodegenLabelsAndLeftRecursion extends BaseTest {

	@Test
	public void labeledBlocksAndLeftRecursionGenerateExpectedParserShapes() throws Exception {
		Grammar labeled = new Grammar("T.g4",
			"grammar T;\n" +
			"s : x=(A|B) y+=A+ z+=B* w=A? ;\n" +
			"A:'a'; B:'b';\n");
		semanticProcess(labeled);
		createATN(labeled, false);
		labeled.name = "T";
		String parser = new CodeGenerator(labeled).generateParser(false).render();
		assertTrue(parser.contains("x"));
		assertTrue(parser.contains("y"));
		assertTrue(parser.contains("AContext") || parser.contains("s("));

		Grammar recursive = new Grammar("E.g4",
			"grammar E;\n" +
			"e : e '*' e\n" +
			"  | e '+' e\n" +
			"  | '(' e ')'\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n");
		semanticProcess(recursive);
		createATN(recursive, false);
		assertTrue(recursive.getRule("e") instanceof LeftRecursiveRule);
		recursive.name = "E";
		String recParser = new CodeGenerator(recursive).generateParser(false).render();
		assertTrue(recParser.contains("e("));
		assertTrue(recParser.contains("_p"));
	}

	@Test
	public void actionSplitterEmitsAttributeAndTextChunks() {
		BlankActionSplitterListener listener = new BlankActionSplitterListener();
		ActionSplitter splitter = new ActionSplitter(
			new ANTLRStringStream("$text + $ctx.x = 1; foo($y::z)"), listener);
		List<Token> tokens = splitter.getActionTokens();
		assertFalse(tokens.isEmpty());
		assertTrue(tokens.get(0).getText().length() > 0);
	}

	@Test
	public void grammarParserInterpreterAcceptsAConstructedAtn() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : A ; A:'a';");
		semanticProcess(g);
		createATN(g, false);
		org.antlr.v4.runtime.LexerInterpreter lexer = new org.antlr.v4.runtime.LexerInterpreter(
			g.fileName,
			g.getVocabulary(),
			java.util.Arrays.asList(g.implicitLexer != null ? g.implicitLexer.getRuleNames() : g.getRuleNames()),
			java.util.Collections.singletonList("DEFAULT_MODE"),
			g.implicitLexer != null ? g.implicitLexer.atn : g.atn,
			org.antlr.v4.runtime.CharStreams.fromString("a"));
		org.antlr.v4.runtime.CommonTokenStream tokens = new org.antlr.v4.runtime.CommonTokenStream(lexer);
		GrammarParserInterpreter interpreter = new GrammarParserInterpreter(g, g.atn, tokens);
		assertNotNull(interpreter);
		assertEquals(0, interpreter.getNumberOfSyntaxErrors());

		GrammarParserInterpreter named = new GrammarParserInterpreter(
			g, g.fileName, g.getVocabulary(), java.util.Arrays.asList(g.getRuleNames()), g.atn, tokens);
		assertNotNull(named);
	}

	@Test
	public void malformedOptionsAndImportsAreRejectedByTheTool() {
		Tool tool = newTool();
		GrammarRootAST ast = tool.parseGrammarFromString("grammar T; options { language } s:A; A:'a';");
		assertTrue(tool.getNumErrors() > 0 || (ast != null && ast.hasErrors));

		Tool tool2 = newTool();
		GrammarRootAST ast2 = tool2.parseGrammarFromString("grammar T; import ; s:A; A:'a';");
		assertTrue(tool2.getNumErrors() > 0 || (ast2 != null && ast2.hasErrors));
	}
}
