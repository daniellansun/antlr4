/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.parse.ANTLRLexer;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Grammar lexer rules that throw when the next character cannot start the
 * rule and backtracking is off.
 */
public class TestLexerRulesRejectedOutsideBacktracking {

	@Test
	public void lexerRulesThrowOnCharactersTheyCannotMatch() throws Exception {
		String[] rules = {
			"mDOC_COMMENT", "mCOMMENT", "mARG_ACTION", "mACTION", "mOPTIONS",
			"mTOKENS_SPEC", "mCHANNELS", "mIMPORT", "mFRAGMENT", "mLEXER",
			"mPARSER", "mGRAMMAR", "mLEXER_CHAR_SET"
		};
		int rejected = 0;
		for (String rule : rules) {
			if (rejectedRule("x", rule) || rejectedRule("[", rule)) {
				rejected++;
			}
		}
		assertTrue("expected several lexer rules to reject unmatched input", rejected >= 6);
	}

	private static boolean rejectedRule(String text, String rule) throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		Method method = ANTLRLexer.class.getMethod(rule);
		try {
			method.invoke(lexer);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
			return expected.getCause() instanceof RecognitionException;
		}
		return lexer.failed() || lexer.getNumberOfSyntaxErrors() > 0;
	}
}
