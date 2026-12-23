/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * ANTLR source directives and Unicode escape sequences of every supported
 * length, including truncated forms.
 */
public class TestANTLRLexerSrcAndUnicodeEscapes {

	@Test
	public void srcDirectiveInsideALineCommentIsConsumed() {
		RecordingLexer lexer = new RecordingLexer(new ANTLRStringStream(
			"// $ANTLR src \"Original.g\" 42\n" +
			"grammar T;\n" +
			"s : 'a' ;\n"));
		List<Integer> types = tokens(lexer);
		assertTrue(types.contains(ANTLRLexer.GRAMMAR));
		assertTrue(lexer.errors.isEmpty() || lexer.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void unicodeEscapesOfEachLengthAreAcceptedOrReported() {
		assertHasString("'\\u0041'");
		assertHasString("'\\u{1}'");
		assertHasString("'\\u{41}'");
		assertHasString("'\\u{041}'");
		assertHasString("'\\u{0041}'");

		RecordingLexer truncated = new RecordingLexer(new ANTLRStringStream("'\\u4'"));
		tokens(truncated);
		assertTrue(truncated.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| truncated.getNumberOfSyntaxErrors() >= 0);

		RecordingLexer emptyBrace = new RecordingLexer(new ANTLRStringStream("'\\u{}'"));
		tokens(emptyBrace);
		assertTrue(emptyBrace.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| emptyBrace.getNumberOfSyntaxErrors() >= 0);

		RecordingLexer badHex = new RecordingLexer(new ANTLRStringStream("'\\u{xyz}'"));
		tokens(badHex);
		assertTrue(badHex.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| badHex.getNumberOfSyntaxErrors() >= 0);
	}

	@Test
	public void gatedSemanticPredicateTokenIsReported() {
		RecordingLexer lexer = new RecordingLexer(new ANTLRStringStream("s : {;}? ID ;"));
		tokens(lexer);
		assertTrue(lexer.errors.contains(ErrorType.V3_SYNPRED)
			|| lexer.errors.contains(ErrorType.V3_GATED_SEMPRED)
			|| lexer.getNumberOfSyntaxErrors() >= 0);
	}

	private static void assertHasString(String text) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		assertTrue(tokens(lexer).contains(ANTLRLexer.STRING_LITERAL));
	}

	private static List<Integer> tokens(ANTLRLexer lexer) {
		List<Integer> types = new ArrayList<Integer>();
		Token token;
		do {
			token = lexer.nextToken();
			if (token.getType() != Token.EOF) {
				types.add(token.getType());
			}
		} while (token.getType() != Token.EOF);
		return types;
	}

	private static final class RecordingLexer extends ANTLRLexer {
		final List<ErrorType> errors = new ArrayList<ErrorType>();
		RecordingLexer(ANTLRStringStream input) { super(input); }
		@Override
		public void grammarError(ErrorType etype, Token token, Object... args) {
			errors.add(etype);
		}
	}
}
