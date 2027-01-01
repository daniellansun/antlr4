/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link GrammarTreeVisitorSupport}.
 */
public class TestCovToolCoreVisitorSupport {

	private static final class CustomVisitor extends GrammarTreeVisitor {
		final ErrorManager mgr;
		boolean customInvoked;

		CustomVisitor(ErrorManager mgr) {
			super(null);
			this.mgr = mgr;
		}

		@Override
		public ErrorManager getErrorManager() {
			return mgr;
		}

		public void customEntry() {
			customInvoked = true;
		}

		public void failingEntry() {
			throw new IllegalStateException("custom boom");
		}
	}

	@Test
	public void testReflectiveDispatchExceptionUnwrappingAndErrorReporting() {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarAST dummyTree = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));

		// 1. Custom reflective entry method invoked cleanly
		CustomVisitor v1 = new CustomVisitor(tool.errMgr);
		GrammarTreeVisitorSupport.visit(v1, dummyTree, "customEntry");
		assertTrue(v1.customInvoked);

		// 2. Reflective entry throwing exception -> InvocationTargetException unwrapped to ErrorManager
		CustomVisitor v2 = new CustomVisitor(tool.errMgr);
		GrammarTreeVisitorSupport.visit(v2, dummyTree, "failingEntry");
		assertTrue(tool.errMgr.errorTypes.contains(ErrorType.INTERNAL_ERROR));

		// 3. Missing rule name & null ruleName with ErrorManager vs null ErrorManager (captured stderr)
		CustomVisitor v3 = new CustomVisitor(tool.errMgr);
		GrammarTreeVisitorSupport.visit(v3, dummyTree, "noSuchRuleMethod");
		GrammarTreeVisitorSupport.visit(v3, dummyTree, null);

		CustomVisitor vNullMgr = new CustomVisitor(null);
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			GrammarTreeVisitorSupport.visit(vNullMgr, dummyTree, "noSuchRuleMethod");
			assertTrue(cap.err().contains("can't find rule noSuchRuleMethod"));
		}
		finally {
			cap.close();
		}

		// 4. Built-in rule dispatches for lesser-hit entries (optionsSpec, option, delegateGrammars, etc.)
		GrammarAST optAst = new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS"));
		CustomVisitor vBuiltIn = new CustomVisitor(tool.errMgr);
		GrammarTreeVisitorSupport.visit(vBuiltIn, optAst, "optionsSpec");
		assertTrue(vBuiltIn.getTreeNodeStream() != null);
	}
}
