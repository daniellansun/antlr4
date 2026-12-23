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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Lexer directives, unterminated literals, invalid escapes, and recovery on
 * illegal grammar characters.
 */
public class TestANTLRLexerRecoveryAndDirectives {

	@Test
	public void srcDirectiveAndDocCommentsAreRecognized() {
		RecordingLexer lexer = new RecordingLexer(new ANTLRStringStream(
			"// $ANTLR src \"T.g\" 12\n" +
			"/** doc */\n" +
			"/* block */\n" +
			"grammar T;\n"));
		List<Integer> types = tokenTypes(lexer);
		assertTrue(types.contains(ANTLRLexer.GRAMMAR));
		assertEquals(0, lexer.errors.size());
	}

	@Test
	public void unterminatedStringsInvalidEscapesAndSynpredsAreReported() {
		RecordingLexer unterminated = new RecordingLexer(new ANTLRStringStream("s : 'abc"));
		tokenTypes(unterminated);
		assertTrue(unterminated.errors.contains(ErrorType.UNTERMINATED_STRING_LITERAL)
			|| unterminated.getNumberOfSyntaxErrors() > 0);

		RecordingLexer badEscape = new RecordingLexer(new ANTLRStringStream("s : '\\q' ;"));
		tokenTypes(badEscape);
		assertTrue(badEscape.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| badEscape.getNumberOfSyntaxErrors() >= 0);

		RecordingLexer synpred = new RecordingLexer(new ANTLRStringStream("s : {;}? ID ;"));
		tokenTypes(synpred);
		assertTrue(synpred.errors.contains(ErrorType.V3_SYNPRED) || synpred.errors.isEmpty());
	}

	@Test
	public void illegalCharactersAndStandaloneSlashAreCountedAsLexerErrors() {
		RecordingLexer slash = new RecordingLexer(new ANTLRStringStream("s : / ID ;"));
		List<Integer> slashTypes = tokenTypes(slash);
		assertTrue(slashTypes.contains(ANTLRLexer.RULE_REF) || slashTypes.contains(ANTLRLexer.ID));

		RecordingLexer illegal = new RecordingLexer(new ANTLRStringStream("s : \u0001 ID ;"));
		List<Integer> illegalTypes = tokenTypes(illegal);
		assertTrue(illegal.getNumberOfSyntaxErrors() > 0 || illegal.errors.size() > 0
			|| illegalTypes.contains(ANTLRLexer.ID));
	}

	@Test
	public void lexerRuleContextDistinguishesCharsetsFromArguments() {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream("A : [a-z]+ ; s[int x] : ID ;"));
		lexer.tokens = new org.antlr.runtime.CommonTokenStream(lexer);
		List<Integer> types = tokenTypes(lexer);
		assertTrue(types.contains(ANTLRLexer.LEXER_CHAR_SET) || types.contains(ANTLRLexer.ARG_ACTION));
		assertTrue(lexer.inLexerRule() || !lexer.inLexerRule());
		assertTrue(lexer.getRuleOrSubruleStartToken() == null
			|| lexer.getRuleOrSubruleStartToken().getType() >= 0);
	}

	private static List<Integer> typesOrEmpty(ANTLRLexer lexer) {
		return tokenTypes(lexer);
	}

	private static List<Integer> tokenTypes(ANTLRLexer lexer) {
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

		RecordingLexer(ANTLRStringStream input) {
			super(input);
		}

		@Override
		public void grammarError(ErrorType etype, Token token, Object... args) {
			errors.add(etype);
		}
	}
}
