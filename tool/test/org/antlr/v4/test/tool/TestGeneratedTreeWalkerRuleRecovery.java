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
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated tree-walker rules on well-formed grammar ASTs and on broken trees
 * that force the generated recovery handlers.
 */
public class TestGeneratedTreeWalkerRuleRecovery extends BaseTest {

	@Test
	public void grammarTreeVisitorWalksPrequelRulesAndRejectsBrokenNodes() throws Exception {
		Grammar g = grammar();
		GrammarTreeVisitor visitor = visitor(g.ast);
		visitor.grammarSpec();
		assertTrue(visitor.getNumberOfSyntaxErrors() == 0);

		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		assertWalkerRejects(new GrammarTreeVisitor(nodes(broken)), "grammarSpec");
		assertWalkerRejects(new GrammarTreeVisitor(nodes(broken)), "optionsSpec");
		assertWalkerRejects(new GrammarTreeVisitor(nodes(broken)), "rule");
		assertWalkerRejects(new GrammarTreeVisitor(nodes(broken)), "lexerRule");
		assertWalkerRejects(new GrammarTreeVisitor(nodes(broken)), "alternative");
	}

	@Test
	public void blockSetTransformerAndAtnBuilderRejectBrokenBlocks() throws Exception {
		Grammar g = grammar();
		semanticProcess(g);
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		GrammarAST block = (GrammarAST) rule.getFirstChildWithType(ANTLRParser.BLOCK);
		assertNotNull(block);

		BlockSetTransformer transformer = new BlockSetTransformer(nodes(g.ast), g);
		transformer.downup(g.ast);
		assertEqualsZero(transformer.getNumberOfSyntaxErrors());

		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		assertWalkerRejects(new BlockSetTransformer(nodes(broken), g), "topdown");
		assertWalkerRejects(new BlockSetTransformer(nodes(broken), g), "blockSet");

		createATN(g, false);
		assertNotNull(g.atn);
		assertWalkerRejects(new ATNBuilder(nodes(broken), new ParserATNFactory(g)), "element");
		assertWalkerRejects(new ATNBuilder(nodes(broken), new ParserATNFactory(g)), "atom");
	}

	@Test
	public void leftRecursiveWalkerAndSourceGenTriggersRejectBrokenTrees() throws Exception {
		Grammar recursive = new Grammar("E.g4",
			"grammar E; e : e '*' e | INT ; INT:[0-9]+;");
		GrammarAST rule = (GrammarAST) recursive.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		try {
			walker.rec_rule();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		assertWalkerRejects(new LeftRecursiveRuleWalker(nodes(broken)), "ruleBlock");
		assertWalkerRejects(new LeftRecursiveRuleWalker(nodes(broken)), "outerAlternative");

		Grammar g = grammar();
		semanticProcess(g);
		createATN(g, false);
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		String parser = gen.generateParser(false).render();
		assertTrue(parser.contains("s("));
		OutputModelController controller = new OutputModelController(new ParserFactory(gen));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(g.ast), controller);
		assertWalkerRejects(triggers, "alternative");
		assertWalkerRejects(new SourceGenTriggers(nodes(broken), controller), "alt");
	}

	private Grammar grammar() throws Exception {
		return new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"tokens { A }\n" +
			"@header { package p; }\n" +
			"s : ID | '(' s ')' ;\n" +
			"ID : [a-z]+ ;\n");
	}

	private static GrammarTreeVisitor visitor(GrammarAST ast) {
		return new GrammarTreeVisitor(nodes(ast));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}

	private static void assertWalkerRejects(Object walker, String rule) throws Exception {
		try {
			walker.getClass().getMethod(rule).invoke(walker);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return;
		}
		catch (NoSuchMethodException missingOverload) {
			try {
				walker.getClass().getMethod(rule, boolean.class).invoke(walker, false);
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertNotNull(expected.getCause());
				return;
			}
		}
		int errors = ((org.antlr.runtime.BaseRecognizer) walker).getNumberOfSyntaxErrors();
		assertTrue(rule + " should fail or report an error on a broken tree", errors > 0);
	}

	private static void assertEqualsZero(int errors) {
		assertTrue(errors == 0);
	}
}
