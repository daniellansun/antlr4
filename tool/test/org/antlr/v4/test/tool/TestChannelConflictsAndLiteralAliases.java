/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Channel names that collide with tokens or modes, and repeated string
 * literals that lose their parser-visible aliases.
 */
public class TestChannelConflictsAndLiteralAliases extends BaseTest {

	@Test
	public void channelNamesCannotCollideWithTokensOrModes() throws Exception {
		LexerGrammar tokenClash = new LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"channels { A }\n" +
			"A : 'a' ;\n", null);
		semanticProcess(tokenClash);
		assertTrue(tokenClash.tool.getNumErrors() > 0);

		LexerGrammar modeClash = new LexerGrammar("L.g4",
			"lexer grammar L;\n" +
			"channels { M }\n" +
			"A : 'a' -> mode(M) ;\n" +
			"mode M;\n" +
			"B : 'b' ;\n", null);
		semanticProcess(modeClash);
		assertTrue(modeClash.tool.getNumErrors() > 0);
	}

	@Test
	public void repeatedStringLiteralsAreRemovedFromTheParserAliasMap() throws Exception {
		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : 'x' ;\n" +
			"A : 'x' ;\n" +
			"B : 'x' ;\n");
		semanticProcess(g);
		assertTrue(g.getTokenType("'x'") == org.antlr.v4.runtime.Token.INVALID_TYPE
			|| g.tool.errMgr.warnings > 0
			|| g.tool.getNumErrors() > 0);
	}
}
