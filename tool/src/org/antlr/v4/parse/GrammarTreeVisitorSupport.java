/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarAST;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Package-private helper extracted from {@link GrammarTreeVisitor} to invoke
 * reflective visitor entry points while keeping {@code GrammarTreeVisitor.g}
 * well below 1,000 LOC.
 */
final class GrammarTreeVisitorSupport {
	private GrammarTreeVisitorSupport() {
	}

	/**
	 * Visit.
	 *
	 * @param visitor the visitor
	 * @param tree subtree the walker just entered or left
	 * @param ruleName name of the rule being matched or created
	 */
	static void visit(GrammarTreeVisitor visitor, GrammarAST tree, String ruleName) {
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(new GrammarASTAdaptor(), tree);
		visitor.setTreeNodeStream(nodes);
		try {
			Method m = visitor.getClass().getMethod(ruleName);
			m.invoke(visitor);
		}
		catch (Throwable e) {
			ErrorManager errMgr = visitor.getErrorManager();
			if (e instanceof InvocationTargetException) {
				e = e.getCause();
			}
			if (errMgr == null) {
				System.err.println("can't find rule " + ruleName +
					" or tree structure error: " + tree.toStringTree());
				e.printStackTrace(System.err);
			}
			else {
				errMgr.toolError(ErrorType.INTERNAL_ERROR, e);
			}
		}
	}
}
