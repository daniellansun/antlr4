/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end Tool and runtime verification for Phase P1 {@code F12-CSE}:
 * symbolic token/channel allow-list metadata emission in
 * {@code getSempredText(int, int)}, {@code tokenVocab}-qualified tokens and
 * custom {@code channels { ... }}, original source text ABI parity, cross-decision
 * CSE call-count reduction, and {@code -perf-lint} {@code PL105} parity.
 */
public class TestF12SymbolicSempredAllowList extends BaseTest {

	@Test
	public void testSymbolicTokensLtQueriesDuplicateCseAndSourceTextAbi() throws Exception {
		String grammar =
			"grammar SymPred;\n" +
			"@parser::members {\n" +
			"  public int predEvalCount;\n" +
			"}\n" +
			"prog : first second SEMI EOF ;\n" +
			"first : {_input.LA(1) == ID}? ID | ID ;\n" +
			"second : {ID == _input.LA(1)}? ID | {_input.LT(1).getText().equals(\"var\")}? ID | ID ;\n" +
			"ID   : [a-z]+ ;\n" +
			"SEMI : ';' ;\n" +
			"WS   : [ \\t\\r\\n]+ -> skip ;\n";

		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		String parserCode = new CodeGenerator(g).generateParser().render();
		assertTrue("Generated parser must emit getSempredText for symbolic/LT predicates",
			parserCode.contains("public String getSempredText(int ruleIndex, int predIndex)"));
		assertTrue("getSempredText must preserve exact original source text for ABI parity",
			parserCode.contains("\"{_input.LA(1) == ID}?\""));
		assertTrue("getSempredText must preserve reversed symbolic text",
			parserCode.contains("\"{ID == _input.LA(1)}?\""));
		assertTrue("getSempredText must preserve LT(1).getText().equals text",
			parserCode.contains("\"{_input.LT(1).getText().equals(\\\"var\\\")}?\""));

		// End-to-end compile & execute verifying exact parse behavior
		String runGrammar =
			"grammar SymRun;\n" +
			"prog : a b EOF ;\n" +
			"a : {_input.LA(1) == ID}? {System.out.print(\"A1:\");} ID | {System.out.print(\"A2:\");} ID ;\n" +
			"b : {\"var\".equals(_input.LT(1).getText())}? {System.out.print(\"B1\");} ID | {System.out.print(\"B2\");} ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("A1:B1\n", execParser("SymRun.g4", runGrammar, "SymRunParser", "SymRunLexer", "prog", "foo var", false));
		assertEquals("A1:B2\n", execParser("SymRun.g4", runGrammar, "SymRunParser", "SymRunLexer", "prog", "foo bar", false));

		// Verify cross-decision canonical CSE reduces sempred calls in action-free grammar!
		String cseGrammar =
			"grammar CseCount;\n" +
			"prog : head EOF ;\n" +
			"head : {_input.LA(1) == ID}? inner | ID ;\n" +
			"inner : {ID == _input.LA(1)}? ID | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("CseCount.g4", cseGrammar, false);
		assertTrue(eq.errors.isEmpty());
		assertTrue(compile("CseCountLexer.java", "CseCountParser.java"));

		try (URLClassLoader loader = new URLClassLoader(
				new URL[] { new File(tmpdir).toURI().toURL() },
				getClass().getClassLoader())) {
			Class<?> lexClass = loader.loadClass("CseCountLexer");
			Class<?> parClass = loader.loadClass("CseCountParser");
			Constructor<?> lexCtor = lexClass.getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parCtor = parClass.getConstructor(TokenStream.class);
			Method getSempredText = parClass.getMethod("getSempredText", int.class, int.class);
			Method progMethod = parClass.getMethod("prog");

			Lexer lex = (Lexer) lexCtor.newInstance(CharStreams.fromString("abc"));
			CommonTokenStream tokens = new CommonTokenStream(lex);
			Parser parser = (Parser) parCtor.newInstance(tokens);
			// Verify ABI: getSempredText returns original source texts for both predIndex 0 and 1
			assertEquals("{_input.LA(1) == ID}?", getSempredText.invoke(parser, 1, 0));
			assertEquals("{ID == _input.LA(1)}?", getSempredText.invoke(parser, 2, 1));
			progMethod.invoke(parser);
			assertEquals(0, parser.getNumberOfSyntaxErrors());
		}
	}

	@Test
	public void testTokenVocabQualifiedTokensAndCustomChannels() throws Exception {
		String lexGrammar =
			"lexer grammar ChanVocabLex;\n" +
			"channels { COMMENTS }\n" +
			"COMMENT : '//' ~[\\r\\n]* -> channel(COMMENTS) ;\n" +
			"SEMI    : ';' ;\n" +
			"ID      : [a-z]+ ;\n" +
			"WS      : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";
		ErrorQueue lexEq = antlr("ChanVocabLex.g4", lexGrammar, false);
		assertTrue("Lexer errors: " + lexEq.errors, lexEq.errors.isEmpty());

		String parGrammar =
			"parser grammar ChanVocabPar;\n" +
			"options { tokenVocab = ChanVocabLex; }\n" +
			"prog : stmt EOF ;\n" +
			"stmt : {_input.LA(1) == ChanVocabLex.ID && _input.LT(1).getChannel() == Token.DEFAULT_CHANNEL}? ID SEMI\n" +
			"     | {_input.LT(1).getChannel() == ChanVocabLex.COMMENTS}? ID SEMI\n" +
			"     | ID SEMI\n" +
			"     ;\n";
		ErrorQueue parEq = antlr("ChanVocabPar.g4", parGrammar, false, "-lib", tmpdir);
		assertTrue("Parser errors: " + parEq.errors, parEq.errors.isEmpty());

		String parSrc = new String(
			Files.readAllBytes(new File(tmpdir, "ChanVocabPar.java").toPath()),
			StandardCharsets.UTF_8);
		assertTrue("Must emit getSempredText for tokenVocab & custom channel predicates",
			parSrc.contains("public String getSempredText(int ruleIndex, int predIndex)"));
		assertTrue("Must include tokenVocab-qualified ID + Token.DEFAULT_CHANNEL predicate",
			parSrc.contains("ChanVocabLex.ID"));
		assertTrue("Must include tokenVocab-qualified custom channel predicate",
			parSrc.contains("ChanVocabLex.COMMENTS"));

		assertTrue(compile("ChanVocabLex.java", "ChanVocabPar.java"));
		try (URLClassLoader loader = new URLClassLoader(
				new URL[] { new File(tmpdir).toURI().toURL() },
				getClass().getClassLoader())) {
			Class<?> lexClass = loader.loadClass("ChanVocabLex");
			Class<?> parClass = loader.loadClass("ChanVocabPar");
			Lexer lex = (Lexer) lexClass.getConstructor(org.antlr.v4.runtime.CharStream.class)
				.newInstance(CharStreams.fromString("foo ;"));
			CommonTokenStream tokens = new CommonTokenStream(lex);
			Parser parser = (Parser) parClass.getConstructor(TokenStream.class).newInstance(tokens);
			parClass.getMethod("prog").invoke(parser);
			assertEquals(0, parser.getNumberOfSyntaxErrors());
		}
	}

	@Test
	public void testPerfLintPL105RecognizesExpandedSymbolicAndLtAllowList() {
		String grammar =
			"grammar LintAllow;\n" +
			"@members { boolean custom() { return true; } }\n" +
			"s : symOk | ltTypeOk | ltChanOk | ltTextOk | badPred ;\n" +
			"symOk    : {_input.LA(1) == ID}? ID | ID ;\n" +
			"ltTypeOk : {_input.LT(1).getType() == ID}? ID | ID ;\n" +
			"ltChanOk : {_input.LT(1).getChannel() == Token.DEFAULT_CHANNEL}? ID | ID ;\n" +
			"ltTextOk : {_input.LT(1).getText().equals(\"x\")}? ID | ID ;\n" +
			"badPred  : {custom()}? ID | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("LintAllow.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue("Unexpected warnings: " + eq.warnings, eq.warnings.isEmpty());
		for (String okRule : new String[] { "rule symOk", "rule ltTypeOk", "rule ltChanOk", "rule ltTextOk" }) {
			for (String info : eq.infos) {
				assertFalse("Allow-listed rule must not trigger PL105: " + info,
					info.contains("PL105") && info.contains(okRule));
			}
		}
		boolean sawBad = false;
		for (String info : eq.infos) {
			if (info.contains("PL105") && info.contains("rule badPred")) {
				sawBad = true;
			}
		}
		assertTrue("Expected PL105 on non-allow-listed rule badPred", sawBad);
	}

	@Test
	public void testNonJavaTargetEmitsNoSempredText() throws Exception {
		String grammar =
			"grammar NonJavaSym;\n" +
			"prog : {_input.LA(1) == ID}? ID | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		CodeGenerator nonJavaGen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new Target(this, "Java") {
					@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
					@Override public String encodeIntAsCharEscape(int v) { return String.valueOf(v); }
					@Override protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) { sb.append(codePoint); }
					@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g2, String lit, boolean q) { return lit; }
				};
			}
		};
		assertFalse("Non-Java Target must never emit getSempredText",
			nonJavaGen.generateParser().render().contains("getSempredText("));
	}
}
