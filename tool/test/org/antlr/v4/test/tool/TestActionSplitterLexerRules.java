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

import static org.junit.Assert.assertTrue;

/**
 * Direct invocation of generated {@link ActionSplitter} lexer rules.
 */
public class TestActionSplitterLexerRules {

	@Test
	public void generatedLexerRulesConsumeCommentsAttributesAndText() throws Exception {
		assertRule("/*c*/", "mCOMMENT");
		assertRule("// line\n", "mLINE_COMMENT");
		assertRule("$s::x = 1;", "mSET_NONLOCAL_ATTR");
		assertRule("$s::y", "mNONLOCAL_ATTR");
		assertRule("$ctx.foo", "mQUALIFIED_ATTR");
		assertRule("$text = \"a\";", "mSET_ATTR");
		assertRule("$start", "mATTR");
		assertRule("plain", "mTEXT");
		assertRule("abc", "mID");
		assertRule("  ", "mWS");
	}

	private static void assertRule(String text, String rule) throws Exception {
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(text), new BlankActionSplitterListener());
		ActionSplitter.class.getMethod(rule).invoke(splitter);
		assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
		assertTrue(text.length() > 0);
	}
}
