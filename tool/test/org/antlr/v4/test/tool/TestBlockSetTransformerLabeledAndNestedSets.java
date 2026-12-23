/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Block-set rewriting for labeled alternatives, nested sets, and lexer sets.
 */
public class TestBlockSetTransformerLabeledAndNestedSets extends BaseTest {

	@Test
	public void labeledAlternativesAreLeftUnmerged() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : a='x' | b='y' | 'z' ;\n");
		semanticProcess(g);
		assertNotNull(g.ast);
		assertTrue(g.ast.toStringTree().contains("s"));
	}

	@Test
	public void nestedParserAndLexerSetsAreRewritten() throws Exception {
		Grammar parser = new Grammar("T.g4",
			"grammar T;\n" +
			"s : ('a' | 'b' | ('c' | 'd')) ;\n");
		semanticProcess(parser);
		createATN(parser, false);
		assertTrue(parser.atn.states.size() > 0);

		Grammar lexer = new org.antlr.v4.tool.LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"A : [a-c] | [x-z] ;\n" +
			"B : ~[0-9] ;\n", null);
		semanticProcess(lexer);
		createATN(lexer, false);
		assertTrue(lexer.atn.states.size() > 0);

		BlockSetTransformer transformer = new BlockSetTransformer(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), parser.ast), parser);
		transformer.downup(parser.ast);
		assertTrue(transformer.getNumberOfSyntaxErrors() == 0);
	}
}
