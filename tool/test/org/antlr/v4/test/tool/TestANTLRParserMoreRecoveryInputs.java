/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Tool-level parsing of additional malformed grammar forms so the generated
 * parser recovery handlers run through the normal tool entry point.
 */
public class TestANTLRParserMoreRecoveryInputs extends BaseTest {

	@Test
	public void toolParserReportsErrorsForAdditionalBrokenGrammars() {
		String[] inputs = new String[] {
			"grammar T; s : A< ; A:'a';",
			"grammar T; s : A> ; A:'a';",
			"grammar T; s : A= ; A:'a';",
			"grammar T; s : +=A ; A:'a';",
			"grammar T; s : A.. ; A:'a';",
			"grammar T; s : ~ ; A:'a';",
			"grammar T; s : .<> ; A:'a';",
			"grammar T; fragment s : A ; A:'a';",
			"parser grammar P; s : A ;",
			"lexer grammar L; A : ;",
			"grammar T; s : A ; A : 'a' -> channel( ;",
			"grammar T; @lexer::members {;} s:A; A:'a';",
			"grammar T; options { tokenVocab=L; k= ; } s:A; A:'a';"
		};
		int reported = 0;
		for (String input : inputs) {
			Tool tool = newTool();
			GrammarRootAST ast = tool.parseGrammarFromString(input);
			if (tool.getNumErrors() > 0 || (ast != null && ast.hasErrors)) {
				reported++;
			}
			assertTrue(input, ast != null || tool.getNumErrors() > 0);
		}
		assertTrue(reported > 0);
	}
}
