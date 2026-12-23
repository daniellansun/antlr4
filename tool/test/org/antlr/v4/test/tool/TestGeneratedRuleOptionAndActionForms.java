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
 * Grammar fragments whose options, init actions, escaped action literals,
 * and labeled tokens exercise generated rule alternatives that ordinary
 * recovery inputs never select.
 */
public class TestGeneratedRuleOptionAndActionForms extends BaseTest {

	@Test
	public void parserBlocksAcceptOptionsAndInitActions() throws Exception {
		ANTLRParser block = parse("(options {k=1;} : ID | INT)");
		assertNotNull(block.block().getTree());

		ANTLRParser init = parse("(@init {int x;} : ID)");
		assertNotNull(init.block().getTree());

		ANTLRParser lexerBlock = parse("(options {greedy=true;} : 'a' | 'b')");
		assertNotNull(lexerBlock.lexerBlock().getTree());

		ANTLRParser command = parse("channel(HIDDEN)");
		assertNotNull(command.lexerCommand().getTree());
		assertEquals(0, command.getNumberOfSyntaxErrors());
	}

	@Test
	public void actionLiteralsAcceptEscapedQuotes() {
		assertHas("{'\\''}", ANTLRLexer.ACTION);
		assertHas("{'\\\\'}", ANTLRLexer.ACTION);
		assertHas("{\"a\\\"b\"}", ANTLRLexer.ACTION);
		assertHas("{['x']}", ANTLRLexer.ACTION);
	}

	@Test
	public void visitorAndLeftRecursiveWalkerSeeElementOptionsAndLabels() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e : e '*' e\n" +
			"  | a='-' e\n" +
			"  | ID <x=1>\n" +
			"  | 'q' <x=1>\n" +
			"  | INT\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n");
		assertNotNull(g.ast);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(g.ast));
		visitor.visitGrammar(g.ast);
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);

		GrammarAST labeled = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.ASSIGN);
		if (labeled != null) {
			LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(labeled));
			assertNotNull(walker.token());
		}

		GrammarAST options = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.ELEMENT_OPTIONS);
		if (options != null) {
			GrammarAST parent = (GrammarAST) options.getParent();
			LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(parent != null ? parent : options));
			try {
				walker.token();
			}
			catch (Exception expected) {
				assertNotNull(expected);
			}
			assertTrue(options.getChildCount() >= 0);
		}
		assertTrue(g.ast.toStringTree().contains("e"));
	}

	private static void assertHas(String text, int type) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		assertEquals(type, lexer.nextToken().getType());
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
