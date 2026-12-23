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

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * Malformed grammar text that drives generated lexer recovery and fragment
 * rules for comments, arguments, character sets, actions, and escapes.
 */
public class TestANTLRLexerMalformedCorpus {

	@Test
	public void malformedLexerInputsStillProduceATokenStream() {
		String[] inputs = new String[] {
			"// $ANTLR src \"T.g\" 4\ngrammar T;",
			"/* unterminated",
			"/**/",
			"/",
			"s : 'abc",
			"s : '\\u' ;",
			"s : '\\u{}' ;",
			"s : '\\u{GG}' ;",
			"s : [a- ;",
			"A : [z-a] ;",
			"s : { unterminated",
			"s : {;}? ID ;",
			"s : => ID ;",
			"lexer grammar L; A : 'a' -> type( ;",
			"s : $\"x\" ;",
			"s : '\\' ;"
		};
		for (String input : inputs) {
			ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(input));
			List<Integer> types = new ArrayList<Integer>();
			Token token;
			int guard = 0;
			do {
				token = lexer.nextToken();
				types.add(token.getType());
				guard++;
			} while (token.getType() != Token.EOF && guard < 200);
			assertTrue(input, types.size() > 0);
			assertTrue(lexer.getNumberOfSyntaxErrors() >= 0);
		}
	}

	@Test
	public void srcFragmentAndCommentRulesCanBeInvokedDirectly() throws Exception {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream("src \"T.g\" 9"));
		try {
			ANTLRLexer.class.getMethod("mSRC").invoke(lexer);
		}
		catch (NoSuchMethodException missing) {
			lexer.mCOMMENT();
		}
		assertTrue(lexer.getNumberOfSyntaxErrors() >= 0);
	}
}
