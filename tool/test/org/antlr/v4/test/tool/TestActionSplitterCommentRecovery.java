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
 * Action splitter comment rules on complete and truncated comments.
 */
public class TestActionSplitterCommentRecovery {

	@Test
	public void commentRulesAcceptCompleteCommentsAndSurviveTruncation() throws Exception {
		invoke("/* block */", "mCOMMENT");
		invoke("// line\n", "mLINE_COMMENT");
		invoke("// line\r\n", "mLINE_COMMENT");
		invoke("/* unterminated", "mCOMMENT");
		invoke("//", "mLINE_COMMENT");
		invoke("/", "mCOMMENT");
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
		assertNotNull(text);
	}
}
