/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Ignore;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Test parser execution (labels, closures, greedy/non-greedy loops, EOF handling,
 * mode tags, attribute init, and generated match helpers).
 */
public class TestParserExec extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String ID_INT_WS = "ID : 'a'..'z'+ ;\nINT : '0'..'9'+;\nWS : (' '|'\\n') -> skip ;\n";
	private static final String ID_WS = "ID : 'a'..'z'+ ;\nWS : (' '|'\\n') -> skip ;\n";
	private static final String IF_ELSE_FMT =
		"grammar T;\nstart : statement+ ;\nstatement : 'x' | ifStatement;\n" +
		"ifStatement : 'if' 'y' statement %s {System.out.println($text);};\n" +
		"ID : 'a'..'z'+ ;\nWS : (' '|'\\n') -> channel(HIDDEN);\n";

	private void checkParse(String grammar, String startRule, String input, String expectedOut,
							String expectedErr, boolean debug, boolean checkErr) {
		String found = execParser("T.g4", grammar, "TParser", "TLexer", startRule, input, debug);
		assertEquals(expectedOut, found);
		if (checkErr) assertEquals(expectedErr, stderrDuringParse);
	}

	@Test
	public void testCoreParserExecutionMatrix() {
		String optIf = "grammar T;\nstat : ifstat | 'x';\nifstat : 'if' stat ('else' stat)?;\nWS : [ \\n\\t]+ -> skip ;";
		String aStar = "grammar T;\na : ID* {System.out.println($text);} ;\n" + ID_WS;
		String ll1Opt = "grammar T;\na : (ID|{}INT)? {System.out.println($text);} ;\n" + ID_INT_WS;
		String aOrAStar = "grammar T;\na : (ID|ID)* {System.out.println($text);} ;\n" + ID_WS;
		String aOrBStar = "grammar T;\na : (ID|INT{;})* {System.out.println($text);} ;\n" + ID_INT_WS;
		String refAtn = "grammar T;\na : (ID|ATN)* ATN? {System.out.println($text);} ;\nID : 'a'..'z'+ ;\nATN : '0'..'9'+;\nWS : (' '|'\\n') -> skip ;\n";
		String abcd = "A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n";

		Object[][] cases = {
			// { grammar, startRule, input, expectedOut, expectedErr, debug, checkErr }
			{ "grammar T;\na : b1=b b2+=b* b3+=';' ;\nb : id=ID val+=INT*;\n" + ID_INT_WS, "a", "abc 34;", "", null, false, true },
			{ "grammar T;\na : b b* ';' ;\nb : ID val+=(INT | FLOAT)*;\nID : 'a'..'z'+ ;\nINT : '0'..'9'+;\nFLOAT : [0-9]+ '.' [0-9]+;\nWS : " +
				"(' '|'\\n') -> skip ;\n",
				"a", "abc 34;", "", null, false, true },
			{ "grammar T;\na : ID INT {System.out.println($text);} ;\n" + ID_INT_WS, "a", "abc 34", "abc34\n", null, false, false },
			{ "grammar T;\na : ID {System.out.println(\" alt 1\");} | INT {System.out.println(\"alt 2\");};\n" + ID_INT_WS, "a", "34", "alt 2\n", null, false, false },
			{ "grammar T;\na : ID+ {System.out.println($text);} ;\n" + ID_WS, "a", "a b c", "abc\n", null, false, false },
			{ "grammar T;\na : (ID|ID)+ {System.out.println($text);} ;\n" + ID_WS, "a", "a b c", "abc\n", null, false, false },
			{ String.format(IF_ELSE_FMT, "('else' statement)?"), "start", "if y if y x else x", "if y x else x\nif y if y x else x\n", null, false, false },
			{ String.format(IF_ELSE_FMT, "('else' statement|)"), "start", "if y if y x else x", "if y x else x\nif y if y x else x\n", null, false, false },
			{ String.format(IF_ELSE_FMT, "('else' statement)??"), "start", "if y if y x else x", "if y x\nif y if y x else x\n", null, false, false },
			{ String.format(IF_ELSE_FMT, "(|'else' statement)"), "start", "if y if y x else x", "if y x\nif y if y x else x\n", null, false, false },
			{ aStar, "a", "", "\n", null, false, false },
			{ aStar, "a", "a b c", "abc\n", null, false, false },
			{ ll1Opt, "a", "", "\n", null, false, false },
			{ ll1Opt, "a", "a", "a\n", null, false, false },
			{ aOrAStar, "a", "", "\n", null, false, false },
			{ aOrAStar, "a", "a b c", "abc\n", null, false, false },
			{ "grammar T;\na : (ID|INT{;})+ {System.out.println($text);} ;\n" + ID_INT_WS, "a", "a 34 c", "a34c\n", null, false, false },
			{ aOrBStar, "a", "", "\n", null, false, false },
			{ aOrBStar, "a", "a 34 c", "a34c\n", null, false, false },
			{ optIf, "stat", "x", "", null, false, true },
			{ optIf, "stat", "if x else x", "", null, false, true },
			{ optIf, "stat", "if x", "", null, false, true },
			{ optIf, "stat", "if if x else x", "", null, false, true },
			{ "grammar T;\nstmt : ifStmt | ID;\nifStmt : 'if' ID stmt (options{sll=true;} : 'else' stmt | );\nELSE : 'else';\nID : [a-zA-Z]+;\n" +
				"WS : [ \\n\\t]+ -> skip;\n",
				"stmt", "if x if x a else b", "", null, true, true },
			{ "grammar T;\nstart : a* EOF;\na : label=subrule {System.out.println($label.text);} #One | label='y' " +
				"{System.out.println($label.text);} #Two ;\nsubrule : 'x';\nWS : (' '|'\\n') -> skip ;\n",
				"start", "xy", "x\ny\n", null, false, false },
			{ "grammar T;\nfile @init{setErrorHandler(new BailErrorStrategy());}\n@after {System.out.println($ctx.toStringTree(this));}\n : " +
				"item (SEMICOLON item)* SEMICOLON? EOF ;\nitem : A B?;\nSEMICOLON: ';';\nA : 'a'|'A'; B : 'b'|'B'; WS : [ \\r\\t\\n]+ -> skip;\n",
				"file", "a", "(file (item a) <EOF>)\n", null, false, true },
			{ "grammar T;\nifStatement @after { List<? extends ElseIfStatementContext> items = $ctx.elseIfStatement(); }\n : 'if' expression ( " +
				"( 'then' executableStatement* elseIfStatement* elseStatement? 'end' 'if' ) | executableStatement ) ;\nelseIfStatement : " +
				"'else' 'if' expression 'then' executableStatement* ;\nexpression : 'a' ; executableStatement : 'a' ; elseStatement : 'a' ;\n",
				"expression", "a", "", null, false, true },
			{ "grammar T;\nprog : ('x' | 'x' 'y') EOF EOF;\n", "prog", "x", "", null, false, true },
			{ "grammar T;\nprog : stat EOF;\nstat : 'x' ('y' | EOF)*?;\n", "prog", "x", "", null, false, true },
			{ refAtn, "a", "", "\n", null, false, false },
			{ refAtn, "a", "a 34 c", "a34c\n", null, false, false },
			{ "grammar T;\n@members { boolean Property() { return true; } }\na : {$parser.Property()}? ID {System.out.println(\"valid\");};\n" + ID_WS,
				"a", "abc", "valid\n", null, false, true },
			{ "grammar T;\ns : A* B+ (C | D) {System.out.println(\"ok\");} ;\n" + abcd, "s", "aaabbd", "ok\n", null, false, true },
			{ "grammar T;\ns : A*? B ~A {System.out.println(\"ok\");} ;\n" + abcd, "s", "aaabc", "ok\n", null, false, true },
			{ "grammar T;\ne : e '*' e # star | t=(INT | ID) # prim ;\nINT : '0'..'9'+ ; ID : 'x'+ ; WS : [ \\t\\r\\n]+ -> skip ;\n", "e", "1*2*3", "",
				null, false, true },
			{ "grammar T;\ns : (A B | C)+ (D | EOF) {System.out.println(\"ok\");} ;\n" + abcd, "s", "abccab", "ok\n", null, false, true },
			{ "grammar T;\ns : A B {System.out.println(\"ok\");} ;\nA : 'a' ; B : 'b' ;\n", "s", "ab", "ok\n", null, false, true },
			{ "grammar T;\ns : t=(A | B) {System.out.println($t.text);} ;\nA : 'a' ; B : 'b' ;\n", "s", "b", "b\n", null, false, true },
		};
		for (Object[] c : cases) {
			checkParse((String) c[0], (String) c[1], (String) c[2], (String) c[3], (String) c[4], (Boolean) c[5], (Boolean) c[6]);
		}
	}

	@Test
	public void testCustomNamedGrammarRegressionCases() throws Exception {
		// #588 FailedPredicateExceptionState on Psl.g4
		String psl = load("Psl.g4", "UTF-8");
		assertEquals("", execParser("Psl.g4", psl, "PslParser", "PslLexer", "floating_constant", " . 234", false));
		assertEquals("line 1:6 rule floating_constant DEC:A floating-point constant cannot have internal white space\n", stderrDuringParse);

		// #563 AlternateQuotes split lexer + parser
		String modeLex = "lexer grammar ModeTagsLexer;\nOPEN : '«' -> mode(ISLAND) ;\nTEXT : ~'«'+ ;\nmode ISLAND;\nCLOSE : '»' -> " +
			"mode(DEFAULT_MODE) ;\nSLASH : '/' ;\nID : [a-zA-Z]+ ;\n";
		String modePar = "parser grammar ModeTagsParser;\noptions { tokenVocab=ModeTagsLexer; }\nfile: (tag | TEXT)* ;\ntag : '«' ID '»' | '«' '/' ID '»' ;";
		assertTrue(rawGenerateAndBuildRecognizer("ModeTagsLexer.g4", modeLex, null, "ModeTagsLexer"));
		assertEquals("", execParser("ModeTagsParser.g4", modePar, "ModeTagsParser", "ModeTagsLexer", "file", "", false));
		assertNull(stderrDuringParse);

		// antlr4cs#71 CSharpIssue71
		String expr = "grammar Expr;\nroot : assignment EOF ;\nassignment : LOCAL_VARIABLE '=' expression ;\nexpression : logical_and_expression ;\n" +
			"logical_and_expression : relational_expression ('AND' relational_expression)* ;\n" +
			"relational_expression : primary_expression (('<'|'>') primary_expression)* ;\n" +
			"primary_expression : '(' + expression + ')' | UNSIGNED_INT | LOCAL_VARIABLE ;\n" +
			"LOCAL_VARIABLE : [_a-z][_a-zA-Z0-9]* ;\nUNSIGNED_INT : ('0'|'1'..'9''0'..'9'*) ;\nWS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";
		assertEquals("", execParser("Expr.g4", expr, "ExprParser", "ExprLexer", "root", "b = (((a > 10)) AND ((a < 15)))", false));
		assertNull(stderrDuringParse);

		// #672 AttributeValueInitialization
		String data = "grammar Data;\nfile : group+ EOF;\ngroup: INT sequence {System.out.println($sequence.values.size());} ;\n" +
			"sequence returns [List<Integer> values = new ArrayList<Integer>()] locals[List<Integer> localValues = new ArrayList<Integer>()]\n" +
			" : (INT {$localValues.add($INT.int);})* {$values.addAll($localValues);};\nINT : [0-9]+ ; WS : [ \\t\\n\\r]+ -> skip ;\n";
		assertEquals("6\n", execParser("Data.g4", data, "DataParser", "DataLexer", "file", "2 9 10 3 1 2 3", false));
		assertNull(stderrDuringParse);
	}

	/** Regression test for antlr/antlr4#118. */
	@Ignore("Performance impact of passing this test may not be worthwhile")
	@Test
	public void testStartRuleWithoutEOF() {
		String grammar = "grammar T;\ns @after {dumpDFA();} : ID | ID INT ID ;\nID : 'a'..'z'+ ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\t'|'\\n')+ -> skip ;\n";
		assertEquals("Decision 0:\ns0-ID->s1\ns1-INT->s2\ns2-EOF->:s3=>1\n", execParser("T.g4", grammar, "TParser", "TLexer", "s", "abc 34", true));
		assertNull(stderrDuringParse);
	}
}
