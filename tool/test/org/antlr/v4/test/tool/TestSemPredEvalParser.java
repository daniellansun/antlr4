/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** Data-driven parser semantic predicate evaluation tests (validating, disambiguating, context-dependent, global FOLLOW). */
public class TestSemPredEvalParser extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String LEX = "ID : 'a'..'z'+ ;\nINT : '0'..'9'+;\nWS : (' '|'\\n') -> skip ;\n";
	private static final String P_MEMBERS = "@parser::members {void f(Object s) {System.out.println(s);}\nboolean p(boolean v) " +
		"{System.out.println(\"eval=\"+v); return v;}}\n";

	@Test
	public void testSemPredEvalParserMatrix() {
		String enumG = "grammar T;\n@parser::members {boolean enumKeyword = true;}\nprimary : ID {System.out.println(\"ID \"+$ID.text);} | " +
			"{!enumKeyword}? 'enum' {System.out.println(\"enum\");} ;\nID : [a-z]+ ;\nWS : [ \\t\\n\\r]+ -> skip ;\n";
		Object[][] cases = {
			// { grammar, start, input, expectedOut, expectedErr, debug, checkOut, checkErr }
			{ "grammar T;\ns : a ;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? INT {System.out.println(\"alt 2\");} ;\n" + LEX, "s", "x",
				null, "line 1:0 no viable alternative at input 'x'\n", false, false, true },
			{ "grammar T;\ns : a a a;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? INT {System.out.println(\"alt 2\");} ;\n" + LEX, "s",
				"3 4 x", "alt 2\nalt 2\n", "line 1:4 no viable alternative at input 'x'\n", false, true, true },
			{ "grammar T;\nstart : e[0] EOF;\ne[int _p] : ( 'a' | 'b'+ ) ( {3 >= $_p}? '+' e[4] )* ;\n", "start", "a+b+a", "", null, false, true, true },
			{ "grammar T;\ns : a ';' a;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? INT {System.out.println(\"alt 2\");} ;\n" + LEX, "s",
				"x ; y", "", "line 1:0 no viable alternative at input 'x'\nline 1:4 no viable alternative at input 'y'\n", false, true, true },
			{ "grammar T;\ns : a a a;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? ID {System.out.println(\"alt 2\");} | INT " +
				"{System.out.println(\"alt 3\");} ;\n" + LEX,
				"s", "x y 3", "alt 2\nalt 2\nalt 3\n", null, false, true, false },
			{ "grammar T;\ns : a {} a;\na : ID {System.out.println(\"alt 1\");} | {true}? ID {System.out.println(\"alt 2\");} ;\n" + LEX, "s", "x y",
				"alt 1\nalt 1\n", null, false, true, false },
			{ "grammar T;\n@header {import java.util.*;}\ns : {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} a ';' a;\n" +
				"a : ID {System.out.println(\"alt 1\");} | ID {System.out.println(\"alt 2\");} | {false}? ID {System.out.println(\"alt 3\");} ;" +
				"\n" + LEX,
				"s", "x; y", "alt 1\nalt 1\n",
				"line 1:0 reportAttemptingFullContext d=0 (a), input='x'\nline 1:0 reportAmbiguity d=0 (a): ambigAlts={1, 2}, input='x'\nline " +
					"1:3 reportAttemptingFullContext d=0 (a), input='y'\nline 1:3 reportAmbiguity d=0 (a): ambigAlts={1, 2}, input='y'\n",
				true, true, true },
			{ "grammar T;\n@header {import java.util.*;}\ns : {_interp.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);} a ';' a ';" +
				"' a;\na : INT {System.out.println(\"alt 1\");} | ID {System.out.println(\"alt 2\");} | ID {System.out.println(\"alt 3\");} | " +
				"{false}? ID {System.out.println(\"alt 4\");} ;\n" + LEX,
				"s", "34; x; y", "alt 1\nalt 2\nalt 2\n",
				"line 1:4 reportAttemptingFullContext d=0 (a), input='x'\nline 1:4 reportAmbiguity d=0 (a): ambigAlts={2, 3}, input='x'\nline " +
					"1:7 reportAttemptingFullContext d=0 (a), input='y'\nline 1:7 reportAmbiguity d=0 (a): ambigAlts={2, 3}, input='y'\n",
				true, true, true },
			{ "grammar T;\ns : a a;\na : {_input.LT(1).getText().equals(\"x\")}? ID INT {System.out.println(\"alt 1\");} | " +
				"{_input.LT(1).getText().equals(\"y\")}? ID INT {System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "y 3 x 4", "alt 2\nalt 1\n", null, false, true, false },
			{ "grammar T;\ns : a a;\na : {false}? ID INT {System.out.println(\"alt 1\");} | {false}? ID INT {System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "y 3 x 4", null, "line 1:0 no viable alternative at input 'y'\n", false, false, true },
			{ "grammar T;\ns : a+ ;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? ID {System.out.println(\"alt 2\");} ;\n" + LEX, "s",
				"x x y", "alt 2\nalt 2\nalt 2\n", null, false, true, false },
			{ "grammar T;\ns : a {System.out.println(\"alt 1\");} | b {System.out.println(\"alt 2\");} ;\na : {false}? ID INT | ID INT ;\nb : ID ID ;\n" + LEX,
				"s", "x 4", "alt 1\n", null, false, true, true },
			{ "grammar T;\n@parser::members {int i;}\ns : a+ ;\na : {i=1;} ID {i==1}? {System.out.println(\"alt 1\");} | {i=2;} ID {i==2}? " +
				"{System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "x x y", "alt 1\nalt 1\nalt 1\n", null, false, true, false },
			{ "grammar T;\n@parser::members {int i=0;}\ns : ({i++; System.out.println(\"i=\"+i);} a)+ ;\na : {i % 2 == 0}? ID " +
				"{System.out.println(\"alt 1\");} | {i % 2 != 0}? ID {System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "x x y", "i=1\nalt 2\ni=2\nalt 1\ni=3\nalt 2\n", null, false, true, false },
			{ "grammar T;\n@parser::members {int i=0;}\ns : a[2] a[1];\na[int i] : {$i==1}? ID {System.out.println(\"alt 1\");} | {$i==2}? ID " +
				"{System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "a b", "alt 2\nalt 1\n", null, false, true, false },
			{ "grammar T;\ns : a[2] a[1];\na[int i] : {$i==1}? ID | {$i==2}? ID ;\n" + LEX, "s", "a b", "", null, false, true, false },
			{ "grammar T;\ns : b[2] ';' | b[2] '.' ;\nb[int i] : a[i] ;\na[int i] : {$i==1}? ID {System.out.println(\"alt 1\");} | {$i==2}? ID " +
				"{System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "a;", "alt 2\n", null, false, true, false },
			{ "grammar T;\ns : b ';' | b '.' ;\nb : a ;\na : {false}? ID {System.out.println(\"alt 1\");} | {true}? ID {System.out.println(\"alt 2\");} ;\n" + LEX,
				"s", "a;", "alt 2\n", null, false, true, false },
			{ "grammar T;\n" + P_MEMBERS + "s : e {p(true)}? {f(\"parse\");} '!' ;\nt : e {p(false)}? ID ;\ne : ID | ;\n" + LEX, "s", "a!",
				"eval=false\neval=true\nparse\n", null, false, true, false },
			{ "grammar T;\n" + P_MEMBERS + "s : a[99] ;\na[int i] : e {p($i==99)}? {f(\"parse\");} '!' ;\nb[int i] : e {p($i==99)}? ID ;\ne : ID | ;\n" + LEX,
				"s", "a!", "eval=true\nparse\n", null, false, true, false },
			{ "grammar T;\n" + P_MEMBERS + "s : e {} {p(true)}? {f(\"parse\");} '!' ;\nt : e {} {p(false)}? ID ;\ne : ID | ;\n" + LEX, "s", "a!",
				"eval=true\nparse\n", null, false, true, false },
			{ enumG, "primary", "abc", "ID abc\n", null, false, true, false },
			{ enumG, "primary", "enum", null, "line 1:0 no viable alternative at input 'enum'\n", false, false, true },
		};
		for (Object[] c : cases) {
			String found = execParser("T.g4", (String) c[0], "TParser", "TLexer", (String) c[1], (String) c[2], (Boolean) c[5]);
			if ((Boolean) c[6]) assertEquals((String) c[3], found);
			if ((Boolean) c[7]) assertEquals((String) c[4], stderrDuringParse);
		}
	}

	@Test
	public void testDisabledAlternativeAndLoopBackPredicate() {
		// antlr4#218
		String g218 = "grammar AnnotProcessor;\ncppCompilationUnit : content+ EOF;\ncontent: anything | {false}? .;\nanything: ANY_CHAR;\nANY_CHAR: [_a-zA-Z0-9];\n";
		assertEquals("", execParser("AnnotProcessor.g4", g218, "AnnotProcessorParser", "AnnotProcessorLexer", "cppCompilationUnit", "hello", false));
		assertNull(stderrDuringParse);

		// antlr4#529
		String g529 = "grammar T2;\nfile @after {System.out.println($ctx.toStringTree(this));} : para para EOF ;para: paraContent NL NL ;\n" +
			"paraContent : ('s'|'x'|{_input.LA(2)!=NL}? NL)+ ;\nNL : '\\n' ;\nS : 's' ;\nX : 'x' ;\n";
		assertEquals("(file (para (paraContent s) \\n \\n) (para (paraContent \\n x \\n)) <EOF>)\n",
			execParser("T2.g4", g529, "T2Parser", "T2Lexer", "file", "s\n\n\nx\n", true));
		assertEquals("line 5:0 mismatched input '<EOF>' expecting {'\n', 's', 'x'}\n", stderrDuringParse);
		assertEquals("(file (para (paraContent s) \\n \\n) (para (paraContent \\n x) \\n \\n) <EOF>)\n",
			execParser("T2.g4", g529, "T2Parser", "T2Lexer", "file", "s\n\n\nx\n\n", true));
		assertNull(stderrDuringParse);
	}
}
