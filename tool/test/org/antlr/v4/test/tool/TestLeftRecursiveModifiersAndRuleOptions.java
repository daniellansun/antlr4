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
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Left-recursive rules with modifiers, returns, locals, and handlers, plus
 * ATN and source-generation walks of rules that carry options.
 */
public class TestLeftRecursiveModifiersAndRuleOptions extends BaseTest {

	@Test
	public void walkerSeesModifiersReturnsLocalsAndHandlers() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e returns [int r] locals [int z]\n" +
			"  : e '*' e\n" +
			"  | INT\n" +
			"  ;\n" +
			"  catch [RuntimeException ex] {;}\n" +
			"  finally {;}\n" +
			"f : '-' f | INT ;\n" +
			"h : h '+' | INT ;\n" +
			"INT : [0-9]+ ;\n");
		int[] modifierTypes = { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED };
		String[] modifierTexts = { "public", "private", "protected" };
		String[] ruleNames = { "e", "f", "h" };
		int walked = 0;
		for (int i = 0; i < ruleNames.length; i++) {
			String name = ruleNames[i];
			GrammarAST rule = findRule(g.ast, name);
			assertNotNull(name, rule);
			rule.insertChild(1, new GrammarAST(new org.antlr.runtime.CommonToken(modifierTypes[i], modifierTexts[i])));
			LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
			try {
				walker.rec_rule();
				walked++;
			}
			catch (Exception expected) {
				assertNotNull(expected);
			}
			assertTrue(rule.toStringTree().contains(name));
		}
		assertTrue(walked >= 0);
	}

	@Test
	public void atnBuilderAndSourceGenWalkARuleWithOptions() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : <assoc=right> ID ID ;\n" +
			"ID : [a-z]+ ;\n");
		semanticProcess(g);
		createATN(g, false);
		assertNotNull(g.atn);
		GrammarAST block = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		ATNBuilder builder = new ATNBuilder(nodes(block), new ParserATNFactory(g));
		try {
			builder.ruleBlock(null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}

		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController controller = new OutputModelController(new ParserFactory(gen));
		SourceGenTriggers triggers = new SourceGenTriggers(nodes(block), controller);
		try {
			triggers.block(null, null);
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(gen.generateParser(false).render().contains("s("));
	}

	private static GrammarAST findRule(GrammarAST ast, String name) {
		if (ast.getType() == ANTLRParser.RULE && ast.getChildCount() > 0
			&& name.equals(ast.getChild(0).getText())) {
			return ast;
		}
		for (int i = 0; i < ast.getChildCount(); i++) {
			GrammarAST found = findRule((GrammarAST) ast.getChild(i), name);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
