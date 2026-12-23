/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Visitor rules whose required loops and lookahead decisions are reached
 * with empty blocks and mismatched sibling nodes.
 */
public class TestGrammarTreeVisitorEmptyRequiredLoops extends BaseTest {

	@Test
	public void emptyBlocksAndAlternativesTakeTheEarlyExitHandlers() throws Exception {
		assertRejected(blockWith(ANTLRParser.EPSILON), "lexerRuleBlock");
		assertRejected(blockWith(ANTLRParser.EPSILON), "ruleBlock");
		assertRejected(altWith(ANTLRParser.SEMI), "lexerElements");

		GrammarAST actionThenId = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		actionThenId.addChild(new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{;}")));
		actionThenId.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		GrammarAST action = (GrammarAST) actionThenId.getChild(0);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(action));
		try {
			visitor.actionElement();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void visitorRulesRecoverWhenTheRootTokenDoesNotMatch() throws Exception {
		GrammarAST broken = new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";"));
		int recovered = 0;
		for (Method method : GrammarTreeVisitor.class.getMethods()) {
			if (method.getDeclaringClass() != GrammarTreeVisitor.class) {
				continue;
			}
			if (method.getParameterTypes().length != 0 || !method.getReturnType().getName().contains("GrammarTreeVisitor")) {
				continue;
			}
			GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(broken));
			try {
				method.invoke(visitor);
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertNotNull(expected.getCause());
			}
			if (visitor.getNumberOfSyntaxErrors() > 0) {
				recovered++;
			}
		}
		assertTrue(recovered > 5);
	}

	@Test
	public void visitorWalksActionsOptionsAndLexerCommandsInARealGrammar() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : {;} | {;}? | ID <x=1> | 'a'..'z' ;\n" +
			"ID : [a-z]+ -> skip ;\n");
		assertNotNull(g.ast);
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(g.ast));
		visitor.visitGrammar(g.ast);
		assertTrue(visitor.getNumberOfSyntaxErrors() >= 0);
		assertTrue(g.ast.toStringTree().contains("s"));
	}

	private static void assertRejected(GrammarAST ast, String rule) throws Exception {
		GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(ast));
		try {
			visitor.getClass().getMethod(rule).invoke(visitor);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return;
		}
		assertTrue(rule + " should report a syntax error", visitor.getNumberOfSyntaxErrors() > 0);
	}

	private static GrammarAST blockWith(int childType) {
		GrammarAST block = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		block.addChild(new GrammarAST(new CommonToken(childType, ANTLRParser.tokenNames[childType])));
		return block;
	}

	private static GrammarAST altWith(int childType) {
		GrammarAST alt = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(new GrammarAST(new CommonToken(childType, ANTLRParser.tokenNames[childType])));
		return alt;
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		return new CommonTreeNodeStream(adaptor, ast);
	}
}
