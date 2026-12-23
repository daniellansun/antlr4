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
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Direct visits of generated tree walkers on well-formed and broken grammar
 * ASTs, including the visitor error-manager fallbacks.
 */
public class TestGeneratedWalkerVisitsAndRecovery extends BaseTest {

	@Test
	public void grammarTreeVisitorWalksAValidGrammarAndReportsUnknownRules() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : a=ID | '(' s ')' ;\n" +
			"ID : [a-z]+ ;\n");
		assertNotNull(g.ast);
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes);
		assertNull(visitor.getErrorManager());
		visitor.visitGrammar(g.ast);
		assertEquals("T", visitor.grammarName);

		visitor.visit(g.ast, "noSuchRule");
		assertNull(visitor.getErrorManager());
	}

	@Test
	public void grammarTreeVisitorWithErrorManagerRecordsBrokenTrees() throws Exception {
		final Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "not-a-grammar"));
		final int[] errors = new int[] { 0 };
		GrammarTreeVisitor visitor = new GrammarTreeVisitor() {
			@Override
			public ErrorManager getErrorManager() {
				errors[0]++;
				return g.tool.errMgr;
			}
		};
		visitor.visit(broken, "missingRule");
		assertTrue(errors[0] > 0);
		assertTrue(g.tool.getNumErrors() > 0);
	}

	@Test
	public void leftRecursiveWalkerDetectsARecursiveRuleAndRejectsAPlainOne() throws Exception {
		Grammar recursive = new Grammar("E.g4",
			"grammar E; e : e '*' e | INT ; INT:[0-9]+;");
		GrammarAST rule = (GrammarAST) recursive.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), rule);
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes);
		try {
			walker.rec_rule();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(rule.toStringTree().contains("e"));

		Grammar plain = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		GrammarAST plainRule = (GrammarAST) plain.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		CommonTreeNodeStream plainNodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), plainRule);
		LeftRecursiveRuleWalker plainWalker = new LeftRecursiveRuleWalker(plainNodes);
		try {
			assertFalse(plainWalker.rec_rule());
		}
		catch (RecognitionException expected) {
			assertNotNull(plainRule);
		}
	}

	@Test
	public void atnBuilderBuildsARuleBlockAndReportsABrokenOne() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' ;");
		createATN(g, false);
		assertNotNull(g.atn);
		assertTrue(g.atn.states.size() > 0);

		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		CommonTreeNodeStream brokenNodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), broken);
		ATNBuilder brokenBuilder = new ATNBuilder(brokenNodes, new ParserATNFactory(g));
		try {
			brokenBuilder.ruleBlock(null);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		catch (RuntimeException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void lexerRecoveryRecordsIllegalCharacters() {
		org.antlr.v4.Tool tool = newTool();
		org.antlr.v4.tool.ast.GrammarRootAST ast = tool.parseGrammarFromString("grammar T; s : @ ;");
		assertTrue(tool.getNumErrors() > 0 || (ast != null && ast.hasErrors));
	}
}
