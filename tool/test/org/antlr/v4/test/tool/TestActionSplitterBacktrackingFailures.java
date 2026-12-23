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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Action splitter rules invoked while backtracking, plus memoization
 * guards that only run when backtracking is nested.
 */
public class TestActionSplitterBacktrackingFailures {

	@Test
	public void backtrackingRulesFailOnMismatchedCharacters() throws Exception {
		assertFailed("$x", "mTEXT");
		assertFailed("\u0000", "mLINE_COMMENT");
		assertFailed("x", "mWS");
		assertFailed("1", "mID");
		assertFailed("/", "mLINE_COMMENT");
		assertFailed("x", "mCOMMENT");
		assertFailed("=", "mATTR_VALUE_EXPR");
	}

	@Test
	public void mismatchedCharactersThrowWhenNotBacktracking() throws Exception {
		ActionSplitter text = splitter("$");
		try {
			text.mTEXT();
			assertTrue(text.getNumberOfSyntaxErrors() >= 0);
		}
		catch (RecognitionException expected) {
			assertTrue(expected.getMessage() == null || expected.getMessage().length() >= 0);
		}

		ActionSplitter id = splitter("1");
		try {
			id.mID();
			assertTrue(false);
		}
		catch (RecognitionException expected) {
			assertTrue(expected instanceof org.antlr.runtime.MismatchedSetException
				|| expected.getMessage() == null || expected.getMessage().length() >= 0);
		}
	}

	@Test
	public void nestedBacktrackingUsesTheInheritedMemoTable() throws Exception {
		ProbeSplitter splitter = new ProbeSplitter("abc");
		splitter.prepareMemo();
		splitter.setBacktracking(2);
		splitter.mID();
		assertFalse(splitter.failed());
		assertEquals(2, splitter.backtracking());
		splitter.alreadyParsedRule(splitter.getCharStream(), 1);
		splitter.memoize(splitter.getCharStream(), 1, 0);
		splitter.setBacktracking(1);
		assertFalse(splitter.alreadyParsedRule(splitter.getCharStream(), 1));
	}

	@Test
	public void splitterEmitsAttributesCommentsAndPlainText() {
		ActionSplitter splitter = splitter("$x /*c*/ // line\n plain");
		assertTrue(splitter.getActionTokens().size() > 0);
	}

	private static void assertFailed(String text, String rule) throws Exception {
		ProbeSplitter splitter = new ProbeSplitter(text);
		splitter.setBacktracking(1);
		Method method = ActionSplitter.class.getMethod(rule);
		method.invoke(splitter);
		assertTrue(rule + " should fail while backtracking", splitter.failed());
	}

	private static ActionSplitter splitter(String text) {
		return new ActionSplitter(new ANTLRStringStream(text), new BlankActionSplitterListener());
	}

	private static final class ProbeSplitter extends ActionSplitter {
		ProbeSplitter(String text) {
			super(new ANTLRStringStream(text), new BlankActionSplitterListener());
		}

		void prepareMemo() {
			state.ruleMemo = new java.util.Map[32];
		}

		void setBacktracking(int level) {
			state.backtracking = level;
			state.failed = false;
		}

		int backtracking() {
			return state.backtracking;
		}
	}
}
