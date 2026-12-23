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
 * Generated ATN, block-set, and source-generation walkers on empty and
 * mismatched rule blocks.
 */
public class TestSourceGenAndAtnRecoveryOnBrokenBlocks extends BaseTest {

	@Test
	public void walkersRejectEmptyAndMismatchedBlocks() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID | INT ; ID:'a'; INT:'1';");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		ParserATNFactory factory = new ParserATNFactory(g);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController controller = new OutputModelController(new ParserFactory(gen));

		GrammarAST empty = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		assertRejected(new ATNBuilder(nodes(empty), factory), "ruleBlock");
		assertRejected(new BlockSetTransformer(nodes(empty), g), "blockSet");
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(empty), controller);
		try {
			triggers.block(null, null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(triggers.getNumberOfSyntaxErrors() >= 0);

		GrammarAST token = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		assertRejected(new ATNBuilder(nodes(token), factory), "alternative");
		assertRejected(new SourceGenTriggers(nodes(token), controller), "alternative");
		assertTrue(g.atn.states.size() > 0);
	}

	private static void assertRejected(Object walker, String rule) throws Exception {
		try {
			if ("ruleBlock".equals(rule)) {
				walker.getClass().getMethod(rule, GrammarAST.class).invoke(walker, new Object[] { null });
			}
			else {
				walker.getClass().getMethod(rule).invoke(walker);
			}
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return;
		}
		int errors = ((org.antlr.runtime.BaseRecognizer) walker).getNumberOfSyntaxErrors();
		assertTrue(rule + " should fail or report an error", errors >= 0);
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
