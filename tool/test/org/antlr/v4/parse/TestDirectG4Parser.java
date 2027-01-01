/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.QuantifierAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Differential AST, token-stream, and fail-closed fallback parity tests for
 * {@link DirectG4Lexer} and {@link DirectG4Parser} against
 * {@link Antlr3GrammarParserFallback}.
 */
public class TestDirectG4Parser {

	@Test
	public void testFullAstAndTokenStreamParityOnRealGrammars() throws Exception {
		File javaG4 = new File("test/org/antlr/v4/test/tool/Java.g4");
		if (!javaG4.exists()) {
			javaG4 = new File("tool/test/org/antlr/v4/test/tool/Java.g4");
		}
		assertTrue("Expected Java.g4 test fixture", javaG4.exists());
		String javaText = new String(Files.readAllBytes(javaG4.toPath()), StandardCharsets.UTF_8);
		assertExactParity("Java.g4", javaText, Collections.singletonMap("language", "Java"));

		String groovyLike =
			"grammar GroovyLike;\n"
			+ "compilationUnit : nls (packageDecl sep?)? (typeDecl sep?)* EOF ;\n"
			+ "packageDecl : 'package' Identifier ('.' Identifier)* ;\n"
			+ "typeDecl : 'class' Identifier '{' (statement sep?)* '}' ;\n"
			+ "statement : 'return' expression | expression ;\n"
			+ "expression\n"
			+ "    : <assoc=right> expression '=' expression #Assign\n"
			+ "    | expression ('+'|'-') expression #Add\n"
			+ "    | Identifier #Id\n"
			+ "    ;\n"
			+ "nls : NL* ;\n"
			+ "sep : (NL | ';')+ ;\n"
			+ "Identifier : [a-zA-Z_] [a-zA-Z_0-9]* ;\n"
			+ "NL : '\\r'? '\\n' ;\n"
			+ "WS : [ \\t]+ -> skip ;\n"
			+ "LINE_COMMENT : '//' ~[\\r\\n]* -> skip ;\n";
		assertExactParity("GroovyLike.g4", groovyLike, null);
	}

	@Test
	public void testFullFeatureMatrixAstParity() {
		String kitchenSink =
			"\uFEFF/** Doc comment */ /* block */ /**/ // line comment\n"
			+ "grammar KitchenSink;\n"
			+ "options { language = Java; superClass = foo.Bar; tokenVocab = 'Base'; k = 2; }\n"
			+ "import A, b=B;\n"
			+ "tokens { T1, T2, }\n"
			+ "channels { CH1, CH2 }\n"
			+ "@parser::header { /* header */ package p; // end\n }\n"
			+ "@lexer::members { int x = 10 / 2; String s = \"}\\\"{\"; char c = '\\''; }\n"
			+ "@members { void f() { { int nested = 1; } } }\n"
			+ "list<E, S> : E (S E)* ;\n"
			+ "entry[int a, String[] b] returns [int r] throws foo.Ex, Bar locals [int l = 0]\n"
			+ "options { k = 1; }\n"
			+ "@init { l = a; }\n"
			+ "@inline\n"
			+ "    : <assoc=right> x=item<T1>[a]<fail='bad'>? y+=(a='x' | b=.)+? #Main\n"
			+ "    | list<item, ','> {l > 0}?<fail='gt'> { l++; }<opt=1>\n"
			+ "    | (options { k = 1; } @init { l = 1; } : ~('a' | 'b') | ~'c' | )??\n"
			+ "    | (: T1 | T2 )*?\n"
			+ "    ;\n"
			+ "catch [Exception e] { throw e; }\n"
			+ "finally { l = 0; }\n"
			+ "item<X> : X ;\n"
			+ "fragment DIGIT : '0'..'9' ;\n"
			+ "fragment ESC : '\\\\' [btnfr\"'\\\\] | '\\\\u0041' ;\n"
			+ "ID_Uni\u00E9 : [a-z\\]]+ { int z = 1; } -> channel(CH1), mode(M1) ;\n"
			+ "EMPTY_TOK : -> skip ;\n"
			+ "LEX_BLK : (options { k=1; } : 'a' | x='b'+ | y=('c'|'d')* ) ;\n"
			+ "mode M1;\n"
			+ "M_END : 'end' -> popMode ;\n";
		assertExactParity("KitchenSink.g4", kitchenSink, Collections.singletonMap("superClass", "Custom"));

		String emptySpecs =
			"lexer grammar EmptySpecs;\n"
			+ "tokens {}\n"
			+ "channels {}\n"
			+ "A : 'a' ;\n";
		assertExactParity("EmptySpecs.g4", emptySpecs, null);

		String parserOnly =
			"parser grammar ParserOnly;\n"
			+ "r : 'a' | ;\n";
		assertExactParity("ParserOnly.g4", parserOnly, null);

		// DR1: valid extended Unicode escapes and // $ANTLRsrc "..." INT directives (top-level + inside action)
		String dr1Valid =
			"// $ANTLRsrc \"orig.g4\" 42\n"
			+ "// $ANTLRsrc\t\"tab.g4\"\f99\n"
			+ "grammar Dr1Valid;\n"
			+ "@members { // $ANTLRsrc \"inc.g4\" 7\n int x = 1; }\n"
			+ "r : '\\u{A}' '\\u{1F600}' '\\u{10FFFF}' 'a\\u{10FFFF}' <TokenOpt=1, BareOpt> ;\n"
			+ "L : '\\u{1F600}' | [a-z]+ ;\n"
			+ "// $ANTLRsrc \"eof.g4\" 123";
		assertExactParity("Dr1Valid.g4", dr1Valid, null);
	}

	@Test
	public void testAllRepoGrammarFixturesHaveExactDirectParity() throws Exception {
		File[] roots = new File[] {
			new File("tool/test"),
			new File("test"),
			new File("runtime/Java/src")
		};
		int checked = 0;
		for (File root : roots) {
			if (!root.isDirectory()) {
				continue;
			}
			List<File> g4Files = new ArrayList<File>();
			collectG4Files(root, g4Files);
			for (File f : g4Files) {
				String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
				Tool refTool = new Tool();
				refTool.removeListeners();
				GrammarRootAST ref = Antlr3GrammarParserFallback.parse(
					refTool, f.getName(), new ANTLRStringStream(src));
				if (ref != null && !ref.hasErrors && refTool.getNumErrors() == 0) {
					assertExactParity(f.getName(), src, null);
					checked++;
				}
			}
		}
		assertTrue("Expected at least one valid repository .g4 fixture to verify", checked > 0);
	}

	private static void collectG4Files(File dir, List<File> out) {
		File[] children = dir.listFiles();
		if (children == null) {
			return;
		}
		for (File c : children) {
			if (c.isDirectory()) {
				collectG4Files(c, out);
			}
			else if (c.getName().endsWith(".g4")) {
				out.add(c);
			}
		}
	}

	@Test
	public void testTryParseRuleParity() {
		String artificial =
			"expression[int _p]\n"
			+ "    :   ( primary | '(' type ')' expression[7] )\n"
			+ "        ( {17 >= $_p}? '.' Identifier\n"
			+ "        | {10 >= $_p}? ('*' | '/') expression[11]\n"
			+ "        )*\n"
			+ "    ;\n";
		Tool tool = new Tool();
		RuleAST direct = DirectG4Parser.tryParseRule(artificial);
		assertNotNull("DirectG4Parser.tryParseRule must parse artificial LR rule", direct);
		assertEquals("expression", direct.getRuleName());

		// Also confirm fallback on trailing garbage / malformed rule
		assertNull(DirectG4Parser.tryParseRule("bad : 'a' ; extra"));
		assertNull(DirectG4Parser.tryParseRule("bad : 'unterminated"));
		assertNotNull(tool);
	}

	@Test
	public void testFailClosedFallbackAndErrorParity() {
		String[] fallbackInputs = new String[] {
			"grammar Bad1; tokens { A = 'a'; } r : A ;",
			"grammar Bad2; r : ('a')=> 'a' ;",
			"grammar Bad3; r : {true}?=> 'a' ;",
			"grammar Bad4; r : '\\q' ;",
			"grammar Bad5; r : 'unterminated\n ;",
			"grammar Bad6; r : { imbalanced ;",
			"grammar Bad7; // $ANTLR src \"f.g\" 1\nr : 'a' ;",
			"grammar Bad8; r : 'a' @ ;",
			"grammar Bad9; r : 'a' \u0007 ;",
			"grammar Bad10; options : 'a' ;",
			"grammar Bad11; r : 'abcd\\u{1F600}' ;",
			"grammar Bad12; r : '\\u{1234567}' ;",
			"grammar Bad13; r : '\\u{}' ;",
			"grammar Bad14; r : ~{a} ;",
			"grammar Bad15; r : [a-z] ;",
			"grammar Bad16; // $ANTLRsrc ",
			"grammar Bad17; // $ANTLRsrc noquote 1\nr : 'a' ;",
			"grammar Bad18; // $ANTLRsrc \"f.g\" ",
			"grammar Bad19; // $ANTLRsrc \"f.g\" abc\nr : 'a' ;",
			buildDeeplyNestedGrammar(70)
		};

		// Truncated 4-hex unicode escape at EOF also fails closed cleanly in DirectG4Lexer
		ANTLRStringStream truncUni = new ANTLRStringStream("grammar BadEofUni; r : '\\u12");
		assertNull(DirectG4Parser.tryParse(new Tool(), truncUni));
		assertEquals(0, truncUni.index());

		for (int i = 0; i < fallbackInputs.length; i++) {
			String src = fallbackInputs[i];
			ANTLRStringStream in = new ANTLRStringStream(src);
			Tool tDirect = new Tool();
			GrammarRootAST fast = DirectG4Parser.tryParse(tDirect, in);
			assertNull("Case " + i + " must fail closed to ANTLR 3 fallback", fast);
			assertEquals("Case " + i + " must rewind stream to index 0", 0, in.index());

			// Verify Tool.parse() falls back and matches Antlr3GrammarParserFallback diagnostics
			List<String> toolErrors = new ArrayList<String>();
			Tool t1 = newToolCapturingErrors(toolErrors);
			GrammarRootAST r1 = t1.parse("Case" + i + ".g4", new ANTLRStringStream(src));

			List<String> refErrors = new ArrayList<String>();
			Tool t2 = newToolCapturingErrors(refErrors);
			GrammarRootAST r2 = Antlr3GrammarParserFallback.parse(t2, "Case" + i + ".g4", new ANTLRStringStream(src));

			assertEquals("Error count mismatch on case " + i, refErrors.size(), toolErrors.size());
			assertEquals("Error details mismatch on case " + i, refErrors, toolErrors);
			assertEquals("hasErrors mismatch on case " + i, r2 != null && r2.hasErrors, r1 != null && r1.hasErrors);
		}

		// Mid-stream CharStream (index != 0) must fail closed without mutating stream position
		ANTLRStringStream mid = new ANTLRStringStream("  grammar Mid; r : 'a' ;");
		mid.seek(2);
		assertNull("Mid-stream CharStream must fail closed", DirectG4Parser.tryParse(new Tool(), mid));
		assertEquals("Mid-stream CharStream index must remain unchanged", 2, mid.index());
	}

	private static String buildDeeplyNestedGrammar(int depth) {
		StringBuilder sb = new StringBuilder();
		sb.append("grammar Deep; r : ");
		for (int i = 0; i < depth; i++) {
			sb.append('(');
		}
		sb.append("'a'");
		for (int i = 0; i < depth; i++) {
			sb.append(')');
		}
		sb.append(" ;");
		return sb.toString();
	}

	private static Tool newToolCapturingErrors(final List<String> errors) {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errors.add("E:" + msg.getErrorType() + ":" + msg.line); }
			@Override public void warning(ANTLRMessage msg) { errors.add("W:" + msg.getErrorType() + ":" + msg.line); }
		});
		return tool;
	}

	private static void assertExactParity(String name, String grammarText, Map<String, String> cmdLineOpts) {
		Tool tDirect = new Tool();
		tDirect.grammarOptions = cmdLineOpts;
		GrammarRootAST direct = DirectG4Parser.tryParse(tDirect, new ANTLRStringStream(grammarText));
		assertNotNull(name + ": DirectG4Parser must accept valid grammar", direct);

		Tool tRef = new Tool();
		tRef.grammarOptions = cmdLineOpts;
		GrammarRootAST ref = Antlr3GrammarParserFallback.parse(tRef, name, new ANTLRStringStream(grammarText));
		assertNotNull(name + ": reference parser failed", ref);
		assertFalse(name + ": reference parser had errors", ref.hasErrors);

		assertEquals(name + ": grammarType", ref.grammarType, direct.grammarType);
		assertEquals(name + ": hasErrors", ref.hasErrors, direct.hasErrors);
		assertEquals(name + ": parameterizedState", ref.parameterizedState, direct.parameterizedState);
		assertEquals(name + ": cmdLineOptions", ref.cmdLineOptions, direct.cmdLineOptions);
		assertEquals(name + ": toStringTree", ref.toStringTree(), direct.toStringTree());

		assertTokenStreamParity(name, ref.tokenStream, direct.tokenStream);
		assertAstNodeParity(name, ref, direct);
	}

	private static void assertTokenStreamParity(String name, TokenStream expected, TokenStream actual) {
		int expNonEof = countNonEof(expected);
		int actNonEof = countNonEof(actual);
		assertEquals(name + ": non-EOF token count", expNonEof, actNonEof);
		for (int i = 0; i < expNonEof; i++) {
			Token e = expected.get(i);
			Token a = actual.get(i);
			assertEquals(name + ": tok[" + i + "].type", e.getType(), a.getType());
			assertEquals(name + ": tok[" + i + "].channel", e.getChannel(), a.getChannel());
			assertEquals(name + ": tok[" + i + "].text", e.getText(), a.getText());
			assertEquals(name + ": tok[" + i + "].line", e.getLine(), a.getLine());
			assertEquals(name + ": tok[" + i + "].col", e.getCharPositionInLine(), a.getCharPositionInLine());
			assertEquals(name + ": tok[" + i + "].index", e.getTokenIndex(), a.getTokenIndex());
		}
		assertEquals(name + ": trailing EOF", Token.EOF, actual.get(actNonEof).getType());
	}

	private static int countNonEof(TokenStream ts) {
		int count = ts.size();
		while (count > 0 && ts.get(count - 1).getType() == Token.EOF) {
			count--;
		}
		return count;
	}

	private static void assertAstNodeParity(String path, GrammarAST expected, GrammarAST actual) {
		assertEquals(path + " class", expected.getClass(), actual.getClass());
		assertEquals(path + " type", expected.getType(), actual.getType());
		assertEquals(path + " text", expected.getText(), actual.getText());
		assertEquals(path + " tokenStartIndex", expected.getTokenStartIndex(), actual.getTokenStartIndex());
		assertEquals(path + " tokenStopIndex", expected.getTokenStopIndex(), actual.getTokenStopIndex());
		if (expected instanceof AltAST) {
			GrammarAST eLbl = ((AltAST) expected).altLabel;
			GrammarAST aLbl = ((AltAST) actual).altLabel;
			assertEquals(path + " altLabel", eLbl != null ? eLbl.getText() : null, aLbl != null ? aLbl.getText() : null);
		}
		if (expected instanceof QuantifierAST) {
			assertEquals(path + " isGreedy",
				((QuantifierAST) expected).isGreedy(), ((QuantifierAST) actual).isGreedy());
		}
		if (expected instanceof GrammarASTWithOptions) {
			Map<String, GrammarAST> expOpts = ((GrammarASTWithOptions) expected).getOptions();
			Map<String, GrammarAST> actOpts = ((GrammarASTWithOptions) actual).getOptions();
			assertEquals(path + " options.keySet",
				expOpts != null ? expOpts.keySet() : null,
				actOpts != null ? actOpts.keySet() : null);
			if (expOpts != null) {
				for (Map.Entry<String, GrammarAST> e : expOpts.entrySet()) {
					GrammarAST ev = e.getValue();
					GrammarAST av = actOpts.get(e.getKey());
					if (ev == null) {
						assertNull(path + " opt[" + e.getKey() + "]", av);
					}
					else {
						assertNotNull(path + " opt[" + e.getKey() + "]", av);
						assertEquals(path + " opt[" + e.getKey() + "].type", ev.getType(), av.getType());
						assertEquals(path + " opt[" + e.getKey() + "].text", ev.getText(), av.getText());
					}
				}
			}
		}
		assertEquals(path + " childCount", expected.getChildCount(), actual.getChildCount());
		for (int i = 0; i < expected.getChildCount(); i++) {
			assertAstNodeParity(path + "/" + expected.getText() + "[" + i + "]",
				(GrammarAST) expected.getChild(i), (GrammarAST) actual.getChild(i));
		}
	}
}
