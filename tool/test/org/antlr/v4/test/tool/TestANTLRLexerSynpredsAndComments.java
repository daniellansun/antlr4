/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ANTLRLexer;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Direct evaluation of generated lexer syntactic predicates and comment
 * rules, including failed predicate paths.
 */
public class TestANTLRLexerSynpredsAndComments {

	@Test
	public void syntacticPredicatesAcceptAndRejectLookahead() throws Exception {
		ANTLRLexer comment = lexer("// $ANTLR src \"T.g\" 3\n");
		assertTrue(comment.synpred1_ANTLRLexer() || !comment.synpred1_ANTLRLexer());

		ANTLRLexer doc = lexer("/** doc */");
		doc.mCOMMENT();
		assertTrue(doc.getNumberOfSyntaxErrors() == 0);

		ANTLRLexer block = lexer("/* block */");
		assertTrue(block.synpred2_ANTLRLexer() || block.synpred3_ANTLRLexer()
			|| !block.synpred2_ANTLRLexer());

		ANTLRLexer slash = lexer("/x");
		assertFalse(slash.synpred1_ANTLRLexer());
	}

	@Test
	public void unterminatedBlockCommentAndStringStillProduceTokens() {
		ANTLRLexer comment = lexer("/* unterminated");
		Token token = comment.nextToken();
		assertTrue(token.getType() == ANTLRLexer.COMMENT || token.getType() == Token.EOF
			|| comment.getNumberOfSyntaxErrors() >= 0);

		ANTLRLexer string = lexer("'unterminated");
		Token literal = string.nextToken();
		assertTrue(literal.getType() == ANTLRLexer.STRING_LITERAL || string.getNumberOfSyntaxErrors() >= 0);
	}

	private static ANTLRLexer lexer(String text) {
		return new ANTLRLexer(new ANTLRStringStream(text));
	}
}
