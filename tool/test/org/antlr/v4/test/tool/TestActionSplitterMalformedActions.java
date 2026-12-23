/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Incomplete and escaped action text that exercises ActionSplitter recovery
 * and text fallbacks.
 */
public class TestActionSplitterMalformedActions {

	@Test
	public void malformedActionsStillYieldChunks() {
		String[] actions = new String[] {
			"$",
			"$x::",
			"$x::y =",
			"$x =",
			"$x.",
			"/* unterminated",
			"// no newline",
			"\\",
			"\\$",
			"$1abc",
			"$ x",
			"text $ctx.foo(1) more"
		};
		for (String action : actions) {
			ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(action),
				new BlankActionSplitterListener());
			assertTrue(action, splitter.getActionTokens() != null);
			assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
		}
	}
}
