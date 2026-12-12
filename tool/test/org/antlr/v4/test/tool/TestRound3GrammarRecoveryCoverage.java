/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Malformed grammars that drive the tool parser's resynchronization
 * paths: missing semicolons before rule trailers, v3 token specs,
 * and lexer elements the happy-path suite does not combine.
 */
public class TestRound3GrammarRecoveryCoverage extends BaseTest {

	@Test
	public void unterminatedRulesResyncAtTheNextRuleHeader() throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new Grammar(
			"grammar Bad;\n" +
			"a : 'a'\n" +
			"b : 'b' ;\n" +
			"c : 'c' returns [int x]\n" +
			"d : 'd' ;\n" +
			"e : 'e' catch [E ex] { }\n" +
			"f : 'f' ;\n" +
			"g : 'g' finally { }\n" +
			"h : 'h' ;\n" +
			"@members { int m; }\n" +
			"i : 'i'\n",
			errors);
		assertTrue(errors.toString(), has(errors, ErrorType.SYNTAX_ERROR));
	}

	@Test
	public void unterminatedLexerRulesResyncBeforeTheNextRule() throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new LexerGrammar(
			"lexer grammar L;\n" +
			"A : 'a'\n" +
			"B : 'b' ;\n" +
			"C : 'c' -> skip\n" +
			"D : x='d'+ ;\n" +
			"E : y=('e' | 'f')* ;\n" +
			"fragment F : 'g' {side();} ;\n" +
			"H : 'h' EOF ;\n",
			errors);
		assertTrue(count(errors, ErrorType.SYNTAX_ERROR) >= 1);
		assertTrue(errors.toString(), has(errors, ErrorType.SYNTAX_ERROR));
	}

	@Test
	public void legacyTokenBlocksAndEmptyTokenSpecsAreDiagnosed() throws Exception {
		ErrorQueue v3 = new ErrorQueue();
		new Grammar(
			"grammar V;\n" +
			"tokens { A='a'; B; }\n" +
			"a : A ;\n",
			v3);
		assertTrue(v3.toString(), has(v3, ErrorType.V3_TOKENS_SYNTAX) || has(v3, ErrorType.V3_ASSIGN_IN_TOKENS) || has(v3, ErrorType.SYNTAX_ERROR));

		ErrorQueue empty = new ErrorQueue();
		Grammar g = new Grammar(
			"grammar E;\n" +
			"tokens { }\n" +
			"a : 'a' ;\n",
			empty);
		assertFalse(has(empty, ErrorType.V3_TOKENS_SYNTAX));
		assertTrue(g.getRule("a") != null);
	}

	@Test
	public void importAliasMissingTargetIsASyntaxError() throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new Grammar(
			"grammar T;\n" +
			"import Foo = ;\n" +
			"a : 'a' ;\n",
			errors);
		assertTrue(errors.toString(), has(errors, ErrorType.SYNTAX_ERROR));
	}

	@Test
	public void parserElementErrorsResyncAroundActionsAndEof() throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new Grammar(
			"grammar P;\n" +
			"a : ID = ;\n" +
			"b : ( 'x' ;\n" +
			"c : 'c' { int q = 1; } 'd' ;\n" +
			"d : 'd' EOF ;\n" +
			"ID : [A-Z]+ ;\n",
			errors);
		assertTrue(errors.toString(), has(errors, ErrorType.SYNTAX_ERROR));
	}

	private static boolean has(ErrorQueue eq, ErrorType type) {
		return count(eq, type) > 0;
	}

	private static int count(ErrorQueue eq, ErrorType type) {
		int n = 0;
		for (ANTLRMessage message : eq.errors) {
			if (message.getErrorType() == type) n++;
		}
		return n;
	}
}
