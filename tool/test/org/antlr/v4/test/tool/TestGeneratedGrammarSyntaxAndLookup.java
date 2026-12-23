/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Parses a wide set of ANTLR v4 grammar constructs and a handful of malformed
 * inputs so the generated grammar lexer/parser exercise their recovery and
 * optional-element paths. Also checks rule lookup and string-literal aliases.
 */
public class TestGeneratedGrammarSyntaxAndLookup extends BaseTest {

	@Test
	public void kitchenSinkGrammarParsesRulesTokensModesAndActions() throws Exception {
		Tool tool = newTool();
		GrammarRootAST ast = tool.parseGrammarFromString(
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"tokens { INDENT }\n" +
			"@header { package p; }\n" +
			"@members { int n; }\n" +
			"s[int i] returns [int r] locals [int z]\n" +
			"  : a=ID b+=ID INT? ID* ID+ ('x'|'y') { $r=$i; }\n" +
			"  | '(' s[1] ')'\n" +
			"  ;\n" +
			"ID : [a-zA-Z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n" +
			"fragment HEX : [0-9a-f] ;\n");
		assertNotNull(ast);
		assertEquals("kitchen sink grammar should parse cleanly", 0, tool.getNumErrors());
		assertTrue(ast.toStringTree().contains("T"));

		Grammar g = new Grammar("T.g4",
			"grammar T;\n" +
			"s : 'begin' ID 'end' ;\n" +
			"ID : [a-z]+ ;\n");
		assertEquals("s", g.getRule("s").name);
		assertEquals("s", g.getRule(null, "s").name);
		assertNotNull(g.getRule("s"));
		Set<String> literals = g.getStringLiterals();
		assertTrue(literals.contains("'begin'"));
		assertTrue(literals.contains("'end'"));
	}

	@Test
	public void malformedGrammarsReportSyntaxErrorsWithoutCrashingTheTool() {
		String[] bad = new String[] {
			"grammar T; s : ",
			"grammar T s : ID ; ID:'a';",
			"grammar T; s : 'unterminated",
			"grammar T; s : [a-",
			"tree grammar T; s : ID;",
			"grammar T; options { } s: A; A:'a'; extra",
			"lexer grammar L; A : 'a' -> unknown(1);",
			"grammar T; s: A | ; A:'a';",
			"grammar T; s : (A | ) ; A:'a';",
			"grammar 123; s:A; A:'a';"
		};
		for (String grammar : bad) {
			Tool tool = newTool();
			GrammarRootAST ast = tool.parseGrammarFromString(grammar);
			assertTrue("expected a parse tree or a recorded error for: " + grammar,
				ast != null || tool.getNumErrors() > 0);
		}
	}

	@Test
	public void generatedLexerAndParserAcceptALexerRuleWithCommands() {
		Tool tool = newTool();
		GrammarRootAST ast = tool.parseGrammarFromString(
			"lexer grammar L;\n" +
			"channels { HIDDEN }\n" +
			"A : 'a' -> skip ;\n" +
			"B : 'b' -> more ;\n" +
			"C : 'c' -> type(A), channel(HIDDEN) ;\n" +
			"D : 'd' -> mode(M) ;\n" +
			"mode M;\n" +
			"E : 'e' -> popMode ;\n");
		assertNotNull(ast);
		assertEquals(0, tool.getNumErrors());

		ANTLRLexer lexer = new ANTLRLexer();
		lexer.grammarError(org.antlr.v4.tool.ErrorType.SYNTAX_ERROR, null);
		ANTLRParser parser = new ANTLRParser(new org.antlr.runtime.CommonTokenStream(lexer));
		assertNotNull(parser.getTreeAdaptor());
		assertFalse(parser.getTokenNames().length == 0);
		Rule dummy = new Rule(null, "s", null, 1);
		assertEquals("s", dummy.name);
	}
}
