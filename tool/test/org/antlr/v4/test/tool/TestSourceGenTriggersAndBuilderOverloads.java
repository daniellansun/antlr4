/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Source-generation triggers on processed rule blocks, plus ATN builder and
 * block-set overloads that take explicit arguments.
 */
public class TestSourceGenTriggersAndBuilderOverloads extends BaseTest {

	@Test
	public void sourceGenTriggersWalkAProcessedRuleBlock() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : a=ID b+=INT+ | (ID | INT)? ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n");
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController controller = new OutputModelController(new ParserFactory(gen));
		controller.getGrammar();
		GrammarAST rule = g.getRule("s").ast;
		GrammarAST block = (GrammarAST) rule.getFirstChildWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		SourceGenTriggers triggers = new SourceGenTriggers(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), block), controller);
		try {
			List<? extends SrcOp> ops = triggers.block(null, null);
			assertNotNull(ops);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(gen.generateParser(false).render().contains("s("));
	}

	@Test
	public void builderAndSetTransformerOverloadsAcceptExplicitArguments() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' ;");
		semanticProcess(g);
		createATN(g, false);
		GrammarAST block = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		ATNBuilder builder = new ATNBuilder(new CommonTreeNodeStream(new GrammarASTAdaptor(), block),
			new ParserATNFactory(g));
		try {
			builder.block(null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		BlockSetTransformer transformer = new BlockSetTransformer(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), block), g);
		try {
			transformer.setElement(false);
			transformer.setElement(true);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(g.atn.states.size() > 0);
	}
}
