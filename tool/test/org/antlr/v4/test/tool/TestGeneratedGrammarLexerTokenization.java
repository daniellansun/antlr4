/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tokenizes representative ANTLR v4 grammar text with the generated lexer and
 * feeds both well-formed and broken streams through the generated parser.
 */
public class TestGeneratedGrammarLexerTokenization {

	@Test
	public void lexerEmitsKeywordsLiteralsActionsAndComments() {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(
			"grammar T;\n" +
			"// line comment\n" +
			"/* block comment */\n" +
			"s : 'a' ID INT [a-z] ~[\\n] . {;} ;\n" +
			"ID : [a-z]+ ;\n"));
		List<Integer> types = tokenTypes(lexer);
		assertTrue(types.contains(ANTLRLexer.GRAMMAR));
		assertTrue(types.contains(ANTLRLexer.STRING_LITERAL));
		assertTrue(types.contains(ANTLRLexer.ACTION));
		assertTrue(types.contains(ANTLRLexer.COLON));
		assertTrue(types.size() >= 8);
	}

	@Test
	public void parserAcceptsAMinimalGrammarAndReportsABrokenOne() throws Exception {
		org.antlr.runtime.ANTLRStringStream in = new ANTLRStringStream("grammar T; s : ID ; ID : 'a' ;");
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new org.antlr.v4.parse.GrammarASTAdaptor(in));
		parser.grammarSpec();
		assertEquals(0, parser.getNumberOfSyntaxErrors());

		org.antlr.runtime.ANTLRStringStream badIn = new ANTLRStringStream("grammar T s ID");
		ANTLRLexer badLexer = new ANTLRLexer(badIn);
		badLexer.tokens = new CommonTokenStream(badLexer);
		ANTLRParser badParser = new ANTLRParser(badLexer.tokens);
		badParser.setTreeAdaptor(new org.antlr.v4.parse.GrammarASTAdaptor(badIn));
		badParser.grammarSpec();
		assertTrue(badParser.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void lexerHandlesUnicodeEscapesAndLexerCommands() {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(
			"lexer grammar L;\n" +
			"A : '\\u0041' ;\n" +
			"B : 'b' -> skip, channel(HIDDEN) ;\n"));
		List<Integer> types = tokenTypes(lexer);
		assertTrue(types.contains(ANTLRLexer.LEXER));
		assertTrue(types.contains(ANTLRLexer.RARROW));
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
}
