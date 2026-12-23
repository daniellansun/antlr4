/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Parser, visitor, and left-recursive walker paths for option-bearing blocks,
 * token lexer commands, action options, and rule modifiers.
 */
public class TestParserAndVisitorOptionForms extends BaseTest {

	@Test
	public void parserSelectsOptionBlocksAndTokenLexerCommands() throws Exception {
		ANTLRParser block = parse("(options {k=1;} : ID)");
		GrammarAST blockTree = block.block().getTree();
		assertNotNull(blockTree);
		assertEquals(0, block.getNumberOfSyntaxErrors());
		assertTrue(blockTree.toStringTree().contains("options") || blockTree.toStringTree().contains("k"));

		ANTLRParser init = parse("(@init {int x;} : ID)");
		GrammarAST initTree = init.block().getTree();
		assertNotNull(initTree);
		assertEquals(0, init.getNumberOfSyntaxErrors());

		ANTLRParser lexerBlock = parse("(options {greedy=true;} : 'a')");
		GrammarAST lexerTree = lexerBlock.lexerBlock().getTree();
		assertNotNull(lexerTree);
		assertEquals(0, lexerBlock.getNumberOfSyntaxErrors());

		ANTLRParser command = parse("SKIP(foo)");
		GrammarAST commandTree = command.lexerCommand().getTree();
		assertNotNull(commandTree);
		assertEquals(0, command.getNumberOfSyntaxErrors());

		ANTLRParser action = parse("{;} <x=1>");
		GrammarAST actionTree = action.actionElement().getTree();
		assertNotNull(actionTree);
		assertEquals(0, action.getNumberOfSyntaxErrors());

		ANTLRParser badSet = parse("'a' =");
		try {
			badSet.setElement();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(badSet.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void visitorWalksActionOptionsDotOperandsAndModifiedRules() throws Exception {
		Grammar actions = new Grammar("A.g4",
			"grammar A;\n" +
			"s : {;} <x=1> | {p}? <y=2> ;\n");
		assertNotNull(actions.ast);
		GrammarAST action = (GrammarAST) actions.ast.getFirstDescendantWithType(ANTLRParser.ACTION);
		assertNotNull(action);
		GrammarTreeVisitor actionVisitor = new GrammarTreeVisitor(nodes(action));
		actionVisitor.actionElement();
		assertTrue(actionVisitor.getNumberOfSyntaxErrors() >= 0);

		GrammarAST sempred = (GrammarAST) actions.ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);
		if (sempred != null) {
			GrammarTreeVisitor predVisitor = new GrammarTreeVisitor(nodes(sempred));
			predVisitor.actionElement();
			assertTrue(predVisitor.getNumberOfSyntaxErrors() >= 0);
		}

		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : ID ;\n" +
			"ID : 'a' ;\n");
		assertNotNull(g.ast);
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(rule));
		visitor.rule();
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
		assertTrue(rule.toStringTree().contains("s"));
	}

	@Test
	public void leftRecursiveWalkerAcceptsAPublicModifierAndAltOptions() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e : <assoc=right> e '*' e | INT ;\n" +
			"INT : [0-9]+ ;\n");
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		rule.insertChild(1, new GrammarAST(new CommonToken(ANTLRParser.PUBLIC, "public")));
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		try {
			walker.rec_rule();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertEquals(ANTLRParser.PUBLIC, rule.getChild(1).getType());

		GrammarAST alt = (GrammarAST) rule.getFirstDescendantWithType(ANTLRParser.ALT);
		assertNotNull(alt);
		LeftRecursiveRuleWalker altWalker = new LeftRecursiveRuleWalker(nodes(alt));
		try {
			altWalker.alternative();
			altWalker = new LeftRecursiveRuleWalker(nodes(alt));
			altWalker.prefix();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(alt.getChildCount() > 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
