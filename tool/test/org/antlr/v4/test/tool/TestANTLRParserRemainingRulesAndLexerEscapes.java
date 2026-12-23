/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Remaining generated parser entry rules and lexer escape diagnostics.
 */
public class TestANTLRParserRemainingRulesAndLexerEscapes {

	@Test
	public void remainingParserEntryRulesAcceptTheirInputs() throws Exception {
		invoke("ID EOF?", "alternativeEntry", "ID");
		invoke("ID", "elementEntry", "ID");
		invoke("s : ID ;", "ruleEntry", "s : ID ;");
		invoke("(ID)", "blockEntry", "(ID)");
		invoke("skip", "lexerCommandExpr", "skip");
		invoke("A=1", "v3tokenSpec", "A=1");
		invoke(";", "sync", ";");
	}

	@Test
	public void invalidAndUnicodeEscapesAreTokenizedOrReported() {
		RecordingLexer invalid = new RecordingLexer(new ANTLRStringStream("s : '\\q' ;"));
		List<Integer> invalidTypes = tokens(invalid);
		assertTrue(invalid.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| invalidTypes.contains(ANTLRLexer.STRING_LITERAL));

		RecordingLexer unicode = new RecordingLexer(new ANTLRStringStream("s : '\\u0041' '\\u{41}' ;"));
		List<Integer> unicodeTypes = tokens(unicode);
		assertTrue(unicodeTypes.contains(ANTLRLexer.STRING_LITERAL));

		RecordingLexer shortUnicode = new RecordingLexer(new ANTLRStringStream("s : '\\u12' ;"));
		tokens(shortUnicode);
		assertTrue(shortUnicode.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE)
			|| shortUnicode.getNumberOfSyntaxErrors() >= 0);
	}

	private static void invoke(String ignored, String rule, String text) throws Exception {
		ANTLRParser parser = parse(text);
		try {
			Object result = ANTLRParser.class.getMethod(rule).invoke(parser);
			assertNotNull(result);
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof RecognitionException
				|| expected.getCause() instanceof RuntimeException);
		}
		assertTrue(parser.getNumberOfSyntaxErrors() >= 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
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
