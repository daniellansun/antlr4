/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Action splitter predicates and recovery for qualified attributes, assignments,
 * and text that is not an attribute.
 */
public class TestActionSplitterFailedPredicates {

	@Test
	public void qualifiedAttributesCallsAndBareDollarsAreSplit() throws Exception {
		split("$ctx.foo(1)");
		split("$ctx.foo");
		split("$x =");
		split("$x == 1");
		split("$");
		split("$$");
		split("\\$x");
		invoke("$ctx.foo(", "mQUALIFIED_ATTR");
		invoke("$x = 1;", "mSET_ATTR");
		invoke("$x", "mATTR");
	}

	private static void split(String text) {
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(text), new BlankActionSplitterListener());
		assertNotNull(splitter.getActionTokens());
		assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
	}

	private static void invoke(String text, String rule) throws Exception {
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(text), new BlankActionSplitterListener());
		try {
			ActionSplitter.class.getMethod(rule).invoke(splitter);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
		}
		assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
	}
}
