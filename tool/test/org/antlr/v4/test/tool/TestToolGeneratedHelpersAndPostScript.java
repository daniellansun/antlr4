/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.gui.PostScriptDocument;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Constructors and small helpers on generated tree walkers, parser ATN
 * factory guards, the output-model controller, and PostScript metrics.
 */
public class TestToolGeneratedHelpersAndPostScript extends BaseTest {

	@Test
	public void generatedWalkersAndScopeParserExposeTokenNames() throws Exception {
		assertNotNull(new ScopeParser());

		ActionSplitter splitter = new ActionSplitter();
		assertNotNull(splitter);
		assertNotNull(new ActionSplitter(new ANTLRStringStream("$x")));

		Grammar g = new Grammar("T.g4", "grammar T; s : A | B ; A:'a'; B:'b';");
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(g.ast);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes);
		assertNotNull(transformer.getTokenNames());
		assertTrue(transformer.getTokenNames().length > 0);
		assertEquals("org/antlr/v4/parse/BlockSetTransformer.g", transformer.getGrammarFileName());
	}

	@Test
	public void parserFactoryGuardsAndControllerDelegateAreWired() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' ;");
		g.name = "T";
		ParserATNFactory factory = new ParserATNFactory(g);
		assertNotNull(createATN(g, false));
		try {
			factory.action("x");
			fail();
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("parsers"));
		}
		TerminalAST atom = new TerminalAST(new CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "'a'"));
		atom.g = g;
		java.lang.reflect.Method getTokenType = ParserATNFactory.class.getDeclaredMethod("getTokenType", GrammarAST.class);
		getTokenType.setAccessible(true);
		assertEquals(g.getTokenType("'a'"), getTokenType.invoke(factory, atom));

		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController controller = new OutputModelController(new ParserFactory(gen));
		assertEquals(gen, controller.getGenerator());
		assertEquals(g, controller.getGrammar());
	}

	@Test
	public void postScriptDocumentRecordsLineWidthAndGlyphMetrics() {
		PostScriptDocument ps = new PostScriptDocument("Helvetica", 12);
		ps.lineWidth(1.5);
		assertTrue(ps.getWidth('A') > 0);
		assertTrue(ps.getWidth("AB") > ps.getWidth('A'));
		assertTrue(ps.getLineHeight() > 0);
		assertEquals(12, ps.getFontSize());
	}
}
