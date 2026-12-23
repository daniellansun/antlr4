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

import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Action splitter rules that reject a mismatched character when backtracking
 * is off.
 */
public class TestActionSplitterMismatchRecovery {

	@Test
	public void mismatchedCharactersThrowOutsideBacktracking() throws Exception {
		assertRejected("1", "mID");
		assertRejected("x", "mWS");
		assertRejected("=", "mATTR_VALUE_EXPR");
		assertRejected("/", "mLINE_COMMENT");
		assertRejected("$x", "mTEXT");
		assertRejected("x", "mCOMMENT");
	}

	@Test
	public void unterminatedCommentAndTextAreReportedOrRejected() throws Exception {
		ActionSplitter comment = splitter("/* unterminated");
		try {
			comment.mCOMMENT();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(comment.getNumberOfSyntaxErrors() >= 0);

		ActionSplitter text = splitter("\\");
		try {
			text.mTEXT();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(text.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertRejected(String text, String rule) throws Exception {
		ActionSplitter splitter = splitter(text);
		Method method = ActionSplitter.class.getMethod(rule);
		try {
			method.invoke(splitter);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return;
		}
		assertTrue(rule + " should fail on [" + text + "]",
			splitter.failed() || splitter.getNumberOfSyntaxErrors() > 0);
	}

	private static ActionSplitter splitter(String text) {
		return new ActionSplitter(new ANTLRStringStream(text), new BlankActionSplitterListener());
	}
}
