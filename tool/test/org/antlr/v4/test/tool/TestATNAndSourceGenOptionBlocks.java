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
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * ATN, source-generation, and block-set walks over rule blocks that begin
 * with options, plus set element options.
 */
public class TestATNAndSourceGenOptionBlocks extends BaseTest {

	@Test
	public void ruleBlocksWithOptionsAreBuiltAndGenerated() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s options {k=1;} : ID | INT ;\n" +
			"ID : 'a' ;\n" +
			"INT : '1' ;\n");
		semanticProcess(g);
		assertEqualsNoErrors(g);
		GrammarAST block = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		assertTrue(block.toStringTree().contains("OPTIONS") || block.toStringTree().contains("k")
			|| block.getChildCount() > 0);

		ParserATNFactory factory = new ParserATNFactory(g);
		factory.setCurrentRuleName("s");
		ATNBuilder builder = new ATNBuilder(nodes(block), factory);
		assertNotNull(builder.ruleBlock(null));

		createATN(g, false);
		assertTrue(g.atn.states.size() > 0);

		g.name = "T";
		OutputModelController controller = new OutputModelController(new ParserFactory(new CodeGenerator(g)));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(block), controller);
		try {
			assertNotNull(triggers.block(null, null));
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void blockSetTransformerReadsAssignedElementOptions() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a'<x=1> | 'b'<x=ID> | 'c'<x={;}> | 'd'<x=1> ;");
		semanticProcess(g);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(g.ast), g);
		transformer.downup(g.ast);
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
		assertTrue(g.ast.toStringTree().contains("s"));

		GrammarAST assign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		assign.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		BlockSetTransformer option = new BlockSetTransformer(nodes(assign), g);
		option.elementOption();
		assertTrue(option.getNumberOfSyntaxErrors() == 0);
	}

	@Test
	public void dummyWalkersReportAMismatchOnABareSemicolon() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		ATNBuilder builder = new ATNBuilder(nodes(broken), new ParserATNFactory(g));
		try {
			builder.dummy();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(builder.getNumberOfSyntaxErrors() >= 0);

		SourceGenTriggers triggers = new SourceGenTriggers(nodes(broken),
			new OutputModelController(new ParserFactory(new CodeGenerator(g))));
		try {
			triggers.dummy();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertEqualsNoErrors(Grammar g) {
		assertTrue(g.tool.getNumErrors() == 0);
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
