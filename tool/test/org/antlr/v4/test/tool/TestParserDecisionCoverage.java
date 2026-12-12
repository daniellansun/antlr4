/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenSource;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.ResyncToEndOfRuleBlock;
import org.antlr.v4.parse.ToolANTLRParser;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Grammar text that takes parser decisions the happy-path suite skips:
 * element-option value kinds, lexer commands with integer arguments,
 * and lookahead that matches no alternative inside a rule.
 */
public class TestParserDecisionCoverage extends BaseTest {

	@Test
	public void elementOptionsActionsAndSetsParse() throws Exception {
		ErrorQueue errors = parse(
			"grammar P;\n" +
			"@members { int x; }\n" +
			"tokens { EXTRA, ALSO, }\n" +
			"a : ID<foo> ID<bar=baz> ID<b='s'> ID<c={x}> ID<d=1> ;\n" +
			"b : {true}? <fail='no'> ID ;\n" +
			"c : {x=1;} ID ;\n" +
			"d : ~ID ;\n" +
			"e : ~('a' | 'b') ;\n" +
			"f : . <any> ;\n" +
			"g : x=ID+ y=(ID | 'a')* ;\n" +
			"h : (ID | 'a')? ;\n" +
			"ID : [A-Z]+ ;\n" +
			"WS : [ \\t]+ -> skip ;\n");
		assertTrue(errors.toString(), count(errors, ErrorType.SYNTAX_ERROR) == 0);
		assertNotNull(errors);
	}

	@Test
	public void lexerCommandsCharSetsAndLabelsParse() throws Exception {
		ErrorQueue errors = parseLexer(
			"lexer grammar L;\n" +
			"channels { EXTRA }\n" +
			"fragment F : 'f' ;\n" +
			"A : [a-z] ;\n" +
			"B : 'a'..'z' ;\n" +
			"C : ~[0-9] ;\n" +
			"D : ~('x' | 'y') ;\n" +
			"E : . ;\n" +
			"G : x='a'+ ;\n" +
			"H : y=('a' | 'b')* ;\n" +
			"I : 'ab' -> channel(1), type(2) ;\n" +
			"J : 'c' -> skip ;\n" +
			"K : {int z=1;} 'd' ;\n" +
			"M : {true}? 'e' ;\n" +
			"P : F ;\n");
		assertEquals(errors.toString(), 0, count(errors, ErrorType.SYNTAX_ERROR));
	}

	@Test
	public void unexpectedLookaheadInsideRulesIsASyntaxError() throws Exception {
		assertSyntax("grammar T;\ntokens { A . }\na : A ;\n");
		assertSyntax("grammar T;\ntokens { + }\na : 'a' ;\n");
		assertSyntax("grammar T;\ntokens { 'a' }\na : 'a' ;\n");
		assertSyntax("lexer grammar L;\nA : foo : 'b' ;\n");
		assertSyntax("lexer grammar L;\nA : FOO : 'b' ;\n");
		assertSyntax("lexer grammar L;\nA : , 'b' ;\n");
		assertSyntax("lexer grammar L;\nA : x=FOO : 'b' ;\n");
		assertSyntax("grammar T;\na : ID<,> ;\nID : [A-Z]+ ;\n");
		assertSyntax("grammar T;\na : ID<foo=> ;\nID : [A-Z]+ ;\n");
	}

	@Test
	public void directRuleCallsHitPredictionFailures() throws Exception {
		assertTrue(syntaxErrors("tokensSpec",
			ANTLRParser.TOKENS_SPEC, ANTLRParser.RULE_REF, ANTLRParser.DOT) > 0);
		assertTrue(syntaxErrors("tokensSpec",
			ANTLRParser.TOKENS_SPEC, ANTLRParser.PLUS) > 0);
		assertTrue(syntaxErrors("lexerElement", ANTLRParser.COMMA) > 0);
		assertTrue(syntaxErrors("lexerElement",
			ANTLRParser.LPAREN, ANTLRParser.COLON, ANTLRParser.RPAREN) > 0);
		assertTrue(syntaxErrors("lexerElement", ANTLRParser.RULE_REF, Token.EOF) > 0);
		// Uppercase label uses TOKEN_REF, which is a different decision arm
		// from a lowercase label.
		int labeled = syntaxErrors("lexerElement",
			ANTLRParser.TOKEN_REF, ANTLRParser.ASSIGN, ANTLRParser.STRING_LITERAL);
		assertTrue("uppercase label should be recognized before the bad suffix", labeled > 0);
	}

	private static int syntaxErrors(String rule, int... tokenTypes) throws RecognitionException {
		Token[] raw = new Token[tokenTypes.length + 1];
		for (int i = 0; i < tokenTypes.length; i++) {
			int type = tokenTypes[i];
			String text = type == Token.EOF ? "<EOF>" : ANTLRParser.tokenNames[type];
			raw[i] = new CommonToken(type, text);
		}
		raw[tokenTypes.length] = new CommonToken(Token.EOF, "<EOF>");
		final Token[] tokens = raw;
		TokenSource source = new TokenSource() {
			private int index;
			@Override public Token nextToken() {
				return tokens[Math.min(index++, tokens.length - 1)];
			}
			@Override public String getSourceName() { return "frag"; }
		};
		Tool tool = new Tool();
		ErrorQueue errors = new ErrorQueue(tool);
		tool.addListener(errors);
		ToolANTLRParser parser = new ToolANTLRParser(new CommonTokenStream(source), tool);
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		try {
			if ("tokensSpec".equals(rule)) parser.tokensSpec();
			else if ("lexerElement".equals(rule)) parser.lexerElement();
			else throw new IllegalArgumentException(rule);
		}
		catch (ResyncToEndOfRuleBlock resync) {
			return Math.max(1, parser.getNumberOfSyntaxErrors());
		}
		return parser.getNumberOfSyntaxErrors();
	}

	private static void assertSyntax(String grammar) throws Exception {
		ErrorQueue errors = grammar.startsWith("lexer grammar") ? parseLexer(grammar) : parse(grammar);
		assertTrue(grammar + "\n" + errors, count(errors, ErrorType.SYNTAX_ERROR) > 0);
	}

	private static ErrorQueue parse(String grammar) throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new Grammar(grammar, errors);
		return errors;
	}

	private static ErrorQueue parseLexer(String grammar) throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new LexerGrammar(grammar, errors);
		return errors;
	}

	private static int count(ErrorQueue errors, ErrorType type) {
		int n = 0;
		for (ANTLRMessage message : errors.errors) {
			if (message.getErrorType() == type) n++;
		}
		return n;
	}
}
