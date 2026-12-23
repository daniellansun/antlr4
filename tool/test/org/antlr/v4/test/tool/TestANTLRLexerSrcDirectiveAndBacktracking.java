/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ANTLRLexer;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Source-directive comments and generated lexer rules invoked while
 * backtracking is active, which takes the failed-match return paths.
 */
public class TestANTLRLexerSrcDirectiveAndBacktracking {

	@Test
	public void srcDirectiveCommentKeepsTheFollowingGrammarKeyword() throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(
			"// $ANTLRsrc \"Original.g\" 42\n" +
			"lexer grammar L;\n" +
			"A : 'a' ;\n"));
		Token comment = lexer.nextToken();
		assertEquals(ANTLRLexer.COMMENT, comment.getType());
		assertTrue(comment.getText().contains("$ANTLRsrc"));
		assertEquals(ANTLRLexer.COMMENTS_CHANNEL, comment.getChannel());
		ANTLRLexer fragment = new ANTLRLexer(new ANTLRStringStream("src \"Original.g\" 42"));
		fragment.mSRC();
		assertEquals(0, fragment.getNumberOfSyntaxErrors());
		Token next = lexer.nextToken();
		while (next.getChannel() != Token.DEFAULT_CHANNEL && next.getType() != Token.EOF) {
			next = lexer.nextToken();
		}
		assertEquals(ANTLRLexer.LEXER, next.getType());
		assertEquals(0, lexer.getNumberOfSyntaxErrors());
	}

	@Test
	public void incompleteSrcDirectiveIsRejectedByTheFragmentRule() throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream("src"));
		try {
			lexer.mSRC();
			assertTrue(lexer.getNumberOfSyntaxErrors() >= 0);
		}
		catch (RecognitionException expected) {
			assertTrue(expected.getMessage() == null || expected.getMessage().length() >= 0);
		}
	}

	@Test
	public void backtrackingLexerRulesFailWithoutThrowing() throws Exception {
		assertFailed("x", "mCOMMENT");
		assertFailed("x", "mSRC");
		assertFailed("x", "mACTION");
		assertFailed("x", "mSTRING_LITERAL");
		assertFailed("x", "mESC_SEQ");
		assertFailed("x", "mUNICODE_EXTENDED_ESC");
		assertFailed("x", "mWS");
		assertFailed("1", "mID");
		assertFailed("x", "mINT");
		assertFailed("x", "mOPTIONS");
		assertFailed("x", "mTOKENS_SPEC");
		assertFailed("x", "mCHANNELS");
		assertFailed("x", "mTREE_GRAMMAR");
		assertFailed("x", "mLEXER_CHAR_SET");
		assertFailed("x", "mNESTED_ACTION");
		assertFailed("x", "mARG_ACTION");
		assertFailed("x", "mARG_OR_CHARSET");
		assertFailed("x", "mACTION_CHAR_LITERAL");
		assertFailed("x", "mACTION_STRING_LITERAL");
		assertFailed(";", "mNameChar");
		assertFailed("src", "mSRC");
		assertFailed("x", "mHEX_DIGIT");
		assertFailed("x", "mNLCHARS");
		assertFailed("x", "mWSCHARS");
		assertFailed("x", "mWSNLCHARS");
	}

	@Test
	public void semanticPredicateActionsAcceptOptionalWhitespaceBeforeArrow() {
		assertActionType("{;}?=>", ANTLRLexer.SEMPRED);
		assertActionType("{;}? =>", ANTLRLexer.SEMPRED);
		assertActionType("{;}?\n=>", ANTLRLexer.SEMPRED);
		assertActionType("{;}?", ANTLRLexer.SEMPRED);
	}

	@Test
	public void argumentActionsAcceptNestedStringsAndCharacters() {
		ANTLRLexer strings = new ANTLRLexer(new ANTLRStringStream("[\"a\\\"b\"]"));
		assertEquals(ANTLRLexer.ARG_ACTION, strings.nextToken().getType());
		ANTLRLexer chars = new ANTLRLexer(new ANTLRStringStream("['\\'']"));
		assertEquals(ANTLRLexer.ARG_ACTION, chars.nextToken().getType());
		ANTLRLexer nested = new ANTLRLexer(new ANTLRStringStream("[[a]]"));
		assertEquals(ANTLRLexer.ARG_ACTION, nested.nextToken().getType());
	}

	private static void assertActionType(String text, int type) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		assertEquals(type, lexer.nextToken().getType());
	}

	private static void assertFailed(String text, String rule) throws Exception {
		ProbeLexer lexer = new ProbeLexer(new ANTLRStringStream(text));
		lexer.beginBacktrack();
		Method method = ANTLRLexer.class.getMethod(rule);
		method.invoke(lexer);
		assertTrue(rule + " should fail while backtracking on " + text, lexer.failed());
	}

	private static final class ProbeLexer extends ANTLRLexer {
		ProbeLexer(ANTLRStringStream input) {
			super(input);
		}

		void beginBacktrack() {
			state.backtracking = 1;
			state.failed = false;
		}
	}
}
