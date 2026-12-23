/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Broken grammar declarations that enter a generated parser rule and then
 * recover or report a syntax error.
 */
public class TestANTLRParserRecoveryCorpus {

	@Test
	public void brokenDeclarationsRecoverOrReportSyntaxErrors() throws Exception {
		String[] inputs = new String[] {
			"grammar T options { language=Java; } s:A; A:'a';",
			"grammar T; options language=Java; } s:A; A:'a';",
			"grammar T; options { =Java; } s:A; A:'a';",
			"grammar T; import L s:A; A:'a';",
			"grammar T; tokens A } s:A; A:'a';",
			"grammar T; channels HIDDEN } s:A; A:'a';",
			"grammar T; @header package p; } s:A; A:'a';",
			"grammar T; s returns int r] : A ; A:'a';",
			"grammar T; s throws : A ; A:'a';",
			"grammar T; s locals int x] : A ; A:'a';",
			"grammar T; s @init : A ; A:'a';",
			"grammar T; s : A | ; A:'a';",
			"grammar T; s : (A | B ; A:'a'; B:'b';",
			"grammar T; s : A+? ; A:'a';",
			"grammar T; s : A*? ; A:'a';",
			"grammar T; s : A?? ; A:'a';",
			"lexer grammar L; A : 'a' -> ;",
			"lexer grammar L; A : 'a' -> type ;",
			"lexer grammar L; mode ; A:'a';",
			"grammar T; s : A catch [E e] ; A:'a';",
			"grammar T; s : A finally ; A:'a';"
		};
		int reported = 0;
		for (String input : inputs) {
			ANTLRParser parser = parse(input);
			boolean threw = false;
			try {
				parser.grammarSpec();
			}
			catch (RecognitionException expected) {
				threw = true;
				assertNotNull(expected);
			}
			catch (RuntimeException expected) {
				threw = true;
				assertNotNull(expected);
			}
			if (threw || parser.getNumberOfSyntaxErrors() > 0) {
				reported++;
			}
		}
		assertTrue(reported > 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		ANTLRLexer lexer = new ANTLRLexer(in);
		lexer.tokens = new CommonTokenStream(lexer);
		ANTLRParser parser = new ANTLRParser(lexer.tokens);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}
}
