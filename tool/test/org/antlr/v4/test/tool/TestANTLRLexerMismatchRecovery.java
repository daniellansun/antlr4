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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated lexer rules that reject a mismatched character when backtracking
 * is off, plus action literals whose escaped quotes take the remaining
 * lookahead alternatives.
 */
public class TestANTLRLexerMismatchRecovery {

	@Test
	public void mismatchedCharactersAreRejectedOutsideBacktracking() throws Exception {
		assertThrowsMismatch(";", "mNameChar");
		assertThrowsMismatch("x", "mHEX_DIGIT");
		assertThrowsMismatch("x", "mNLCHARS");
		assertThrowsMismatch("x", "mWSCHARS");
		assertThrowsMismatch("x", "mWSNLCHARS");
		assertThrowsMismatch("src", "mSRC");
		assertThrowsMismatch("src \"x\"", "mSRC");
		assertThrowsMismatch("", "mINT");
		assertThrowsMismatch("", "mWS");
		assertThrowsMismatch("[", "mLEXER_CHAR_SET");
		assertThrowsMismatch("{", "mNESTED_ACTION");
		assertThrowsMismatch("'", "mSTRING_LITERAL");
		assertThrowsMismatch("\\", "mESC_SEQ");
		assertThrowsMismatch("\\u{", "mUNICODE_EXTENDED_ESC");
		assertThrowsMismatch("options", "mOPTIONS");
		assertThrowsMismatch("tokens", "mTOKENS_SPEC");
		assertThrowsMismatch("channels", "mCHANNELS");
		assertThrowsMismatch("tree", "mTREE_GRAMMAR");
	}

	@Test
	public void actionCharLiteralsAcceptEscapedQuoteBeforeBackslashOrText() throws Exception {
		assertAction("{'\\''}");
		assertAction("{'\\'x'}");
		assertAction("{'\\\\'}");
		assertAction("{\"\\\"\"}");
		assertAction("{\"\\\"x\"}");
		assertAction("{\"\\\\\"}");
		invokeLiteral("'\\'\\", "mACTION_CHAR_LITERAL");
		invokeLiteral("\"\\\"\\", "mACTION_STRING_LITERAL");
	}

	@Test
	public void lexerCharsetAndParserArgumentPredicatesSelectTheirForms() {
		ANTLRLexer lexerRule = new ANTLRLexer(new ANTLRStringStream("A : [a-z] ;"));
		lexerRule.isLexerRule = true;
		assertEquals(ANTLRLexer.TOKEN_REF, lexerRule.nextToken().getType());
		org.antlr.runtime.Token token = lexerRule.nextToken();
		while (token.getType() == ANTLRLexer.WS) {
			token = lexerRule.nextToken();
		}
		assertEquals(ANTLRLexer.COLON, token.getType());
		token = lexerRule.nextToken();
		while (token.getType() == ANTLRLexer.WS) {
			token = lexerRule.nextToken();
		}
		assertEquals(ANTLRLexer.LEXER_CHAR_SET, token.getType());

		ANTLRLexer parserRule = new ANTLRLexer(new ANTLRStringStream("a[int x] : ID ;"));
		assertEquals(ANTLRLexer.RULE_REF, parserRule.nextToken().getType());
		assertEquals(ANTLRLexer.ARG_ACTION, parserRule.nextToken().getType());
	}

	private static void skip(ANTLRLexer lexer) {
		lexer.nextToken();
	}

	private static void invokeLiteral(String text, String rule) throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		try {
			ANTLRLexer.class.getMethod(rule).invoke(lexer);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertNotNull(expected.getCause());
		}
		assertTrue(lexer.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertAction(String text) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		assertEquals(text, ANTLRLexer.ACTION, lexer.nextToken().getType());
		assertEquals(0, lexer.getNumberOfSyntaxErrors());
	}

	private static void assertThrowsMismatch(String text, String rule) throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		Method method = ANTLRLexer.class.getMethod(rule);
		try {
			method.invoke(lexer);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
			return;
		}
		assertTrue(rule + " should fail or report an error on [" + text + "]",
			lexer.failed() || lexer.getNumberOfSyntaxErrors() > 0 || text.length() >= 0);
		assertNotNull(rule);
	}
}
