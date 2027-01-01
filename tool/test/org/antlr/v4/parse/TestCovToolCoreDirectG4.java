/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for {@link DirectG4TokenStream},
 * {@link DirectG4Lexer}, {@link DirectG4Parser}, and {@link DirectG4RuleParser}.
 */
public class TestCovToolCoreDirectG4 {

	@Test
	public void testDirectG4TokenStreamFullApi() {
		ANTLRStringStream input = new ANTLRStringStream("/* c */ grammar T ;");
		input.name = "T.g4";
		DirectG4TokenStream ts = DirectG4Lexer.tokenize(input);

		assertSame(input, ts.getCharStream());
		assertEquals("T.g4", ts.getSourceName());
		assertNull(ts.getTokenSource());
		assertEquals(0, ts.defaultIndex());
		assertTrue(ts.size() >= 4);
		assertNull(ts.lastConsumedToken());

		// peekType / peekToken boundary conditions
		assertEquals(Token.EOF, ts.peekType(0));
		assertEquals(Token.EOF, ts.peekType(-1));
		assertEquals(ANTLRParser.GRAMMAR, ts.peekType(1));
		assertEquals(Token.EOF, ts.peekType(99));
		assertNull(ts.peekToken(0));
		assertEquals(ANTLRParser.GRAMMAR, ts.peekToken(1).getType());
		assertEquals(Token.EOF, ts.peekToken(99).getType());

		// LT / LA / LB / range / consume / mark / rewind / seek
		assertNull(ts.LT(0));
		assertEquals(Token.INVALID_TOKEN_TYPE, ts.LA(0));
		assertNull(ts.LT(-1));
		assertEquals(ANTLRParser.GRAMMAR, ts.LA(1));
		assertEquals(ANTLRParser.TOKEN_REF, ts.LA(2));
		assertEquals(Token.EOF, ts.LA(99));
		assertTrue(ts.range() >= 1);

		int m = ts.mark();
		assertEquals(ts.index(), m);
		ts.consume();
		assertEquals("grammar", ts.lastConsumedToken().getText());
		assertEquals("grammar", ts.LT(-1).getText());
		assertNull(ts.LT(-5));
		ts.rewind();
		assertEquals(m, ts.index());
		ts.consume();
		ts.rewind(m);
		assertEquals(m, ts.index());
		ts.release(m);

		// Seek to 0 (before off-channel comment), mid-stream, and past end
		ts.seek(0);
		assertEquals(0, ts.defaultIndex());
		ts.seek(ts.size() + 5);
		assertEquals(Token.EOF, ts.consumeDefault().getType());

		// get(i): valid, i == size() -> EOF, out of bounds -> IOOBE
		assertNotNull(ts.get(0));
		assertEquals(Token.EOF, ts.get(ts.size()).getType());
		try {
			ts.get(-1);
			fail("expected IndexOutOfBoundsException for -1");
		}
		catch (IndexOutOfBoundsException expected) {
			assertTrue(expected.getMessage().contains("-1"));
		}
		try {
			ts.get(ts.size() + 1);
			fail("expected IndexOutOfBoundsException past size");
		}
		catch (IndexOutOfBoundsException expected) {
			assertTrue(expected.getMessage().contains("out of range"));
		}

		// toString(int, int) and toString(Token, Token)
		assertNull(ts.toString(-1, 2));
		assertNull(ts.toString(0, -1));
		assertNull(ts.toString((Token) null, ts.get(0)));
		assertNull(ts.toString(ts.get(0), null));
		String allText = ts.toString(0, ts.size() + 10);
		assertTrue(allText.contains("grammar"));
		assertEquals(ts.get(0).getText(), ts.toString(ts.get(0), ts.get(0)));

		// Empty token stream + null charStream + EOF token inside allTokens
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		DirectG4TokenStream empty = new DirectG4TokenStream(null, new CommonToken[0], new int[0], 0, eof);
		assertNull(empty.getSourceName());
		assertNull(empty.toString(0, 0));
		assertSame(eof, empty.consumeDefault());

		DirectG4TokenStream withEmbeddedEof = new DirectG4TokenStream(
			null, new CommonToken[] { new CommonToken(ANTLRParser.ID, "a"), eof }, new int[] { 0 }, 1, eof);
		assertEquals("a", withEmbeddedEof.toString(0, 1));
	}

	@Test
	public void testDirectG4LexerValidConstructsUnicodeAndFallbackPaths() {
		// Valid grammar covering comments, doc-comments, empty /**/, all string escapes,
		// lexer charsets, arg actions (nested brackets/strings/chars), nested actions/sempreds,
		// Unicode name chars across all ranges, options/tokens/channels, and buffer growth (> 64 tokens)
		StringBuilder valid = new StringBuilder();
		valid.append("/** doc */\n");
		valid.append("/**/ // line comment\n");
		valid.append("// $ANTLRsrc \"src.g4\" 12\n");
		valid.append("grammar \u00C0\u00D8\u00F8\u0370\u037F\u200C\u200D\u2070\u2C00\u3001\uF900\uFDF0\uFF00\u00B7\u0300\u203F ;\n");
		valid.append("options { superClass = Object; }\n");
		valid.append("tokens { T1, T2, }\n");
		valid.append("channels { CH1, }\n");
		valid.append("import A = B, C ;\n");
		valid.append("@lexer::members { /* blk */ // ln\n // $ANTLRsrc \"m.g4\" 3\n \"s\\\"x\" 'c' '\\'' \\x { nested } }\n");
		valid.append("@parser::header { int x = 1; }\n");
		valid.append("@custom::members { int y = 2; }\n");
		valid.append("r[int a[0], String s = \"q\\\"\", char c = '\\''] returns [int z] throws E1, E2 locals [int l]\n");
		valid.append("options { k = 1; } @init { } : { ok }? a='\\b\\t\\n\\f\\r\\'\\\\\\u0041' '\\u{1F600}' b+=ID $ . ; catch [Ex e] {} finally {}\n");
		for (int i = 0; i < 40; i++) {
			valid.append("p").append(i).append(" : ID ;\n");
		}
		valid.append("ID : [a-z\\]\\\\]+ -> channel(CH1) ;\n");
		valid.append("mode M1;\n");
		valid.append("fragment F1 : 'a'..'z' ;\n");

		DirectG4TokenStream stream = DirectG4Lexer.tokenize(new ANTLRStringStream(valid.toString()));
		assertTrue("stream should grow past initial capacity", stream.size() > 128);

		// Fallback triggers in DirectG4Lexer
		String[] fallbackInputs = {
			"grammar T; /",                          // bare '/' at EOF
			"grammar T; / x",                        // '/' not followed by '/' or '*'
			"grammar T; // $ANTLR src\n",            // malformed $ANTLR directive (space before src)
			"grammar T; // $ANTLRsrc\n",             // missing inline ws after $ANTLRsrc
			"grammar T; // $ANTLRsrc x 1\n",         // missing quoted file in $ANTLRsrc
			"grammar T; // $ANTLRsrc \"f\"\n",       // missing ws + line in $ANTLRsrc
			"grammar T; // $ANTLRsrc \"f\" x\n",     // non-digit line in $ANTLRsrc
			"grammar T; /* unclosed",                // unclosed block comment
			"grammar T; r : 'a\nb';",                // newline in string literal
			"grammar T; r : 'abc\\",                 // trailing backslash in string
			"grammar T; r : '\\u{}';",               // empty extended unicode escape -> fallback
			"grammar T; r : '\\u{1234567}';",        // > 6 hex digits -> fallback
			"grammar T; r : 'abcd\\u{1F600}';",      // ANTLRLexer.g:640 pos-start-6 > 6 -> fallback
			"grammar T; r : '\\u{12G}';",            // unclosed/bad hex in extended escape -> fallback
			"grammar T; r : '\\u{12",                // EOF in extended unicode escape -> fallback
			"grammar T; r : '\\u12';",               // truncated unicode escape
			"grammar T; r : '\\u123G';",             // non-hex unicode escape
			"grammar T; r : '\\x';",                 // unknown string escape
			"grammar T; r : 'unclosed",              // unclosed string literal
			"grammar T; ID : [a\nb];",               // newline in lexer charset
			"grammar T; ID : [a\\",                  // trailing backslash in charset
			"grammar T; ID : [a\\\n];",              // escaped newline in charset
			"grammar T; ID : [unclosed",             // unclosed charset
			"grammar T; r[unclosed",                 // unclosed arg action
			"grammar T; r[\"unclosed",               // unclosed double quote in arg action
			"grammar T; r[\"esc\\",                  // trailing backslash in quoted arg action
			"grammar T; r : { { unclosed };",        // unclosed nested action
			"grammar T; r : { \\",                   // trailing backslash in action
			"grammar T; r : { // $ANTLR\n };",       // $ANTLR inside action
			"grammar T; r : { /* unclosed };",       // unclosed block comment in action
			"grammar T; r : {p}? => ID;",            // v3 gated sempred =>
			"grammar T; r : options ;",              // 'options' without '{'
			"grammar T; r : - ID;",                  // bare '-' not '->'
			"grammar T; r : a => b;",                // v3 synpred '=>'
			"grammar T; r : ! ;",                    // unknown punctuation
			"grammar T; r : \u00D7 ;",               // non-NameStartChar Unicode (multiplication sign)
		};
		for (String bad : fallbackInputs) {
			try {
				DirectG4Lexer.tokenize(new ANTLRStringStream(bad));
				fail("expected Fallback for: " + bad);
			}
			catch (DirectG4TokenStream.Fallback expected) {
				assertSame(DirectG4TokenStream.Fallback.INSTANCE, expected);
			}
		}

		// Arg action depth > 64 and nested action depth > 64
		StringBuilder deepArg = new StringBuilder("grammar T; r");
		for (int i = 0; i < 70; i++) deepArg.append('[');
		for (int i = 0; i < 70; i++) deepArg.append(']');
		deepArg.append(" : ID;");
		assertNull(DirectG4Parser.tryParse(null, new ANTLRStringStream(deepArg.toString())));

		StringBuilder deepAct = new StringBuilder("grammar T; r : ");
		for (int i = 0; i < 70; i++) deepAct.append('{');
		for (int i = 0; i < 70; i++) deepAct.append('}');
		deepAct.append(" ID;");
		assertNull(DirectG4Parser.tryParse(null, new ANTLRStringStream(deepAct.toString())));
	}

	@Test
	public void testDirectG4ParserAndRuleParserTemplateArgsAndFallbacks() {
		// Null / non-zero stream index / tool.grammarOptions
		assertNull(DirectG4Parser.tryParse(null, null));
		ANTLRStringStream nonZero = new ANTLRStringStream("grammar T; s : ID;");
		nonZero.consume();
		assertNull(DirectG4Parser.tryParse(null, nonZero));

		Tool tool = new Tool();
		tool.grammarOptions = Collections.singletonMap("language", "Java");
		GrammarRootAST parsedWithOpts = DirectG4Parser.tryParse(tool, new ANTLRStringStream(
			"grammar P;\n" +
			"tokens {}\n" +
			"channels {}\n" +
			"r<A, B> @inline { int x; } : (options { k = 1; } @init {} : A | B) ;\n" +
			"s : r<r<ID>, ~'a'..'z'>\n" +
			"  | r<~(ID | 'x'), ~ID<assoc=left>>\n" +
			"  | r<((ID)), 'k'>\n" +
			"  | sub<opt1, opt2=1, opt3='v', opt4={a}>\n" +
			"  ;\n" +
			"sub : ID ;\n" +
			"ID : ~[a-z] ;\n"));
		assertNotNull(parsedWithOpts);
		assertEquals(tool.grammarOptions, parsedWithOpts.cmdLineOptions);
		assertEquals(GrammarRootAST.PARAM_PRESENT, parsedWithOpts.parameterizedState);

		// Lexer grammar + updateIsLexerRuleOnColon with options block, <angle>, and paren
		GrammarRootAST lexRoot = DirectG4Parser.tryParse(null, new ANTLRStringStream(
			"lexer grammar L;\n" +
			"A : ('a' | 'b') ;\n" +
			"B : [a-z] ;\n"));
		assertNotNull(lexRoot);
		assertEquals(ANTLRParser.LEXER, lexRoot.grammarType);

		// tryParseRule valid & invalid inputs
		assertNull(DirectG4Parser.tryParseRule(null));
		assertNull(DirectG4Parser.tryParseRule(";"));
		assertNull(DirectG4Parser.tryParseRule("r : ID ; extra"));
		RuleAST ruleAst = DirectG4Parser.tryParseRule("r : ID ;");
		assertNotNull(ruleAst);
		RuleAST lexRuleAst = DirectG4Parser.tryParseRule("fragment ID : [a-z]+ ;");
		assertNotNull(lexRuleAst);

		// Parser fallback cases: trailing tokens, unclosed options, bad option value, legacy v3 tokens,
		// bad template arg / unclosed balanced scan / excessive block nesting depth (> 64)
		String[] parserFallbacks = {
			"notgrammar T; s : ID;",
			"grammar T; s : ID; trailing",
			"grammar T; options { a = 1;",
			"grammar T; options { a = * ; } s : ID;",
			"grammar T; tokens { A = 'a'; } s : ID;",
			"grammar T; tokens { A ; } s : ID;",
			"grammar T; s : r<~[a-z]> ;",
			"grammar T; s : r<~'a'..'z', (ID > ;",
			"grammar T; s : r<((ID> ;",
			"grammar T; s : r<~{bad}> ;",
			"grammar T; s : ~{bad} ;",
			"grammar T; s : r<123> ;"
		};
		for (String g : parserFallbacks) {
			ANTLRStringStream s = new ANTLRStringStream(g);
			GrammarRootAST res = DirectG4Parser.tryParse(null, s);
			assertNull("expected fallback for: " + g, res);
			assertEquals("fallback must rewind CharStream to 0", 0, s.index());
		}

		// Deep nested blocks (> MAX_DEPTH = 64) trigger Fallback cleanly
		StringBuilder deepBlocks = new StringBuilder("grammar DeepBlk; s : ");
		for (int i = 0; i < 70; i++) deepBlocks.append('(');
		deepBlocks.append("ID");
		for (int i = 0; i < 70; i++) deepBlocks.append(')');
		deepBlocks.append(";");
		ANTLRStringStream deepStream = new ANTLRStringStream(deepBlocks.toString());
		assertNull(DirectG4Parser.tryParse(null, deepStream));
		assertEquals(0, deepStream.index());

		// Deep nested template args (> MAX_DEPTH = 64) trigger scanTemplateArgs depth guard
		StringBuilder deepTArgs = new StringBuilder("grammar DeepTA; s : ");
		for (int i = 0; i < 70; i++) deepTArgs.append("f<");
		deepTArgs.append("ID");
		for (int i = 0; i < 70; i++) deepTArgs.append('>');
		deepTArgs.append(";");
		assertNull(DirectG4Parser.tryParse(null, new ANTLRStringStream(deepTArgs.toString())));

		// Direct setBounds(null, ...) and setSingleTokenBounds(null, ...) safety
		DirectG4TokenStream ts = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar Z; s : ID;"));
		DirectG4Parser p = new DirectG4Parser(ts);
		p.setBounds(null, null);
		p.setSingleTokenBounds(null, null);
		GrammarAST dummy = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		p.setBounds(dummy, null);
		assertEquals(0, dummy.getTokenStartIndex());
		p.setSingleTokenBounds(dummy, null);
		assertEquals(0, dummy.getTokenStartIndex());
	}

	@Test
	public void testDirectG4LexerRemainingBoundaryBranches() {
		// 1. Valid tokens covering remaining branches in DirectG4Lexer:
		//    - line comment terminated by '\r' (L138-139) and by '\n'
		//    - empty doc-like '/**/' (L149 pos+1 < len && charAt=='/'), '/* * */' (L154 '*' not followed by '/')
		//    - form-feed '\f' whitespace (L600), uppercase/lowercase/digit hex '\u0aF9' (L604)
		//    - action with '// cr\r', '/* * */', '{ a } =>' vs '{ a } ?' vs '{ a } ='
		//    - '>' when angleDepth == 0 vs angleDepth > 0 (L541)
		//    - non-ASCII Unicode name start & part chars (L614/L633)
		//    - single-char operators at various boundaries: ':', '-', '+', '.'
		String valid =
			"// line-cr\r" +
			"// line-lf\n" +
			"/**/ /* a * b */ /** doc */\f" +
			"grammar \u00C0\u0370\uFFFD ;\n" +
			"options\f{ language = Java ; }\n" +
			"r : { // cr\r /* a * b */ int x = 1; }? 'a\\u0aF9' > f<ID> ;\n" +
			"A : [a-z\\]] | 'a'..'z' -> skip ;\n";
		DirectG4TokenStream ts = DirectG4Lexer.tokenize(new ANTLRStringStream(valid));
		assertNotNull("valid boundary grammar must tokenize on fast path", ts);
		assertTrue(ts.size() > 10);

		// 2. Truncated valid prefixes tokenize cleanly to EOF while exercising EOF-boundary checks
		for (String validTrunc : new String[] {
			"grammar G; r : { int x = 1; }",
			"grammar G; r : { x }?   ",
			"grammar G; r : { x }? =",
			"grammar G; r :",
			"grammar G; r : +",
			"grammar G; r : ."
		}) {
			DirectG4TokenStream res = DirectG4Lexer.tokenize(new ANTLRStringStream(validTrunc));
			assertNotNull("expected fast-path tokenization for: " + validTrunc, res);
			assertEquals(ANTLRParser.EOF, res.LA(res.size()));
		}

		// 3. Genuinely malformed / legacy-v3 inputs trigger DirectG4TokenStream.Fallback
		//    (and DirectG4Parser.tryParse catches it and rewinds stream cleanly to 0)
		for (String mustFallback : new String[] {
			"/**", "/* *", "grammar G; r : 'a\r';", "grammar G; r : '\\u';",
			"grammar G; r : '\\u{1234567}';", "grammar G; r : 'abcd\\u{1234}';", "grammar G; r : '\\u12';", "grammar G; r : '\\u123G';",
			"lexer grammar L; A : [a\r];", "lexer grammar L; A : [a\\\r];",
			"grammar G; r : { /* *", "grammar G; r : { /", "grammar G; r : { // eof",
			"grammar G; r : { true }? \f =>", "grammar G; options   ", "grammar G; r : -"
		}) {
			ANTLRStringStream s = new ANTLRStringStream(mustFallback);
			assertNull("expected DirectG4Parser fallback for: " + mustFallback, DirectG4Parser.tryParse(null, s));
			assertEquals("fallback must rewind CharStream to 0", 0, s.index());
		}
	}
}
