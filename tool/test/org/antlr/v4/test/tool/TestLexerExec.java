/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Data-driven lexer execution tests covering greedy/non-greedy, charsets, actions, modes, and large lexers. */
public class TestLexerExec extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	@Test
	public void testLexerExecutionMatrix() throws Exception {
		String cmtStar = "lexer grammar L;\nCMT : '/*' (CMT | .)*? '*/' ;\nWS : (' '|'\\n')+ ;\n";
		String cmtPlus = "lexer grammar L;\nCMT : '/*' (CMT | .)+? '*/' ;\nWS : (' '|'\\n')+ ;\n";
		String cmtInOk = "/* ick */\n/* /* */\n/* /*nested*/ */\n";
		String cmtOutOk = "[@0,0:8='/* ick */',<1>,1:0]\n[@1,9:9='\\n',<2>,1:9]\n[@2,10:34='/* /* */\\n/* /*nested*/ */',<1>,2:0]\n[@3," +
			"35:35='\\n',<2>,3:16]\n[@4,36:35='<EOF>',<-1>,4:0]\n";
		String cmtInErr = "/* ick */x\n/* /* */x\n/* /*nested*/ */x\n";
		String cmtOutErr = "[@0,0:8='/* ick */',<1>,1:0]\n[@1,10:10='\\n',<2>,1:10]\n[@2,11:36='/* /* */x\\n/* /*nested*/ */',<1>,2:0]\n[@3," +
			"38:38='\\n',<2>,3:17]\n[@4,39:38='<EOF>',<-1>,4:0]\n";
		String cmtStdErr = "line 1:9 token recognition error at: 'x'\nline 3:16 token recognition error at: 'x'\n";
		String cmt2GreedyOut = "[@0,0:13='//blah\\n//blah\\n',<1>,1:0]\n[@1,14:13='<EOF>',<-1>,3:0]\n";
		String cmt2NonGreedyOut = "[@0,0:6='//blah\\n',<1>,1:0]\n[@1,7:13='//blah\\n',<1>,2:0]\n[@2,14:13='<EOF>',<-1>,3:0]\n";
		String eofSuffix = "lexer grammar L;\nA : 'a' EOF ;\nB : 'a';\nC : 'c';\n";

		Object[][] cases = {
			// { fileName, lexerName, grammar, input, expectedOut, expectedErr, checkErr }
			{ "L.g4", "L", "lexer grammar L;\nQUOTE : '\"' ;\n", "\"", "[@0,0:0='\"',<1>,1:0]\n[@1,1:0='<EOF>',<-1>,1:1]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nA : '-' I ;\nI : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;", "34 -21 3",
				"[@0,0:1='34',<2>,1:0]\n[@1,3:5='-21',<1>,1:3]\n[@2,7:7='3',<2>,1:7]\n[@3,8:7='<EOF>',<-1>,1:8]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nBackslash : '\\\\';\nSlash : '/';\nVee : '\\\\/';\nWedge : '/\\\\';\nWS : [ \\t] -> skip;", "\\ / \\/ /\\",
				"[@0,0:0='\\',<1>,1:0]\n[@1,2:2='/',<2>,1:2]\n[@2,4:5='\\/',<3>,1:4]\n[@3,7:8='/\\',<4>,1:7]\n[@4,9:8='<EOF>',<-1>,1:9]\n", null, false },
			{ "Demo.g4", "Demo",
				"lexer grammar Demo;\nSTART_BLOCK: '-.-.-';\nID : (LETTER SEPARATOR) (LETTER SEPARATOR)+;\nfragment LETTER: L_A|L_K;\nfragment " +
					"L_A: '.-';\nfragment L_K: '-.-';\nSEPARATOR: '!';\n",
				"-.-.-!", "[@0,0:4='-.-.-',<1>,1:0]\n[@1,5:5='!',<3>,1:5]\n[@2,6:5='<EOF>',<-1>,1:6]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nSTRING : '\"' ('\"\"' | .)*? '\"';", "\"hi\"\"mom\"",
				"[@0,0:3='\"hi\"',<1>,1:0]\n[@1,4:8='\"mom\"',<1>,1:4]\n[@2,9:8='<EOF>',<-1>,1:9]\n", null, true },
			{ "L.g4", "L", "lexer grammar L;\nSTRING : '\"' ('\"\"' | .)+? '\"';", "\"\"\"mom\"",
				"[@0,0:6='\"\"\"mom\"',<1>,1:0]\n[@1,7:6='<EOF>',<-1>,1:7]\n", null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : '//' .*? '\\n' CMT?;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2GreedyOut, null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : '//' .*? '\\n' CMT??;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2NonGreedyOut, null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : '//' .*? '\\n' CMT*;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2GreedyOut, null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : '//' .*? '\\n' CMT*?;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2NonGreedyOut, null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : ('//' .*? '\\n')+;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2GreedyOut, null, true },
			{ "L.g4", "L", "lexer grammar L;\nCMT : ('//' .*? '\\n')+?;\nWS : (' '|'\\t')+;", "//blah\n//blah\n", cmt2NonGreedyOut, null, true },
			{ "L.g4", "L", cmtStar, cmtInOk, cmtOutOk, null, true },
			{ "L.g4", "L", cmtStar, cmtInErr, cmtOutErr, cmtStdErr, true },
			{ "L.g4", "L", cmtPlus, cmtInOk, cmtOutOk, null, true },
			{ "L.g4", "L", cmtPlus, cmtInErr, cmtOutErr, cmtStdErr, true },
			{ "L.g4", "L",
				"lexer grammar L;\nI : ({System.out.println(\"stuff fail: \" + getText());} 'a' | {System.out.println(\"stuff0: \" + " +
					"getText());} 'a' {System.out.println(\"stuff1: \" + getText());} 'b' {System.out.println(\"stuff2: \" + getText());}) " +
					"{System.out.println(getText());} ;\nWS : (' '|'\\n') -> skip ;\nJ : .;\n",
				"ab", "stuff0: \nstuff1: a\nstuff2: ab\nab\n[@0,0:1='ab',<1>,1:0]\n[@1,2:1='<EOF>',<-1>,1:2]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : ('a' | 'ab') {System.out.println(getText());} ;\nWS : (' '|'\\n') -> skip ;\nJ : .;\n", "ab",
				"ab\n[@0,0:1='ab',<1>,1:0]\n[@1,2:1='<EOF>',<-1>,1:2]\n", null, false },
			{ "L.g4", "L",
				"lexer grammar L;\nI : .*? ('a' | 'ab') {System.out.println(getText());} ;\nWS : (' '|'\\n') -> skip ;\nJ : . {System.out.println(getText());};\n",
				"ab", "a\nb\n[@0,0:0='a',<1>,1:0]\n[@1,1:1='b',<3>,1:1]\n[@2,2:1='<EOF>',<-1>,1:2]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nKEND : 'end' ;\nID : 'a'..'z'+ ;\nWS : (' '|'\\n')+ ;", "end eend ending a",
				"[@0,0:2='end',<1>,1:0]\n[@1,3:3=' ',<3>,1:3]\n[@2,4:7='eend',<2>,1:4]\n[@3,8:8=' ',<3>,1:8]\n[@4,9:14='ending',<2>,1:9]\n[@5," +
					"15:15=' ',<3>,1:15]\n[@6,16:16='a',<2>,1:16]\n[@7,17:16='<EOF>',<-1>,1:17]\n",
				null, false },
			{ "L.g4", "L",
				"lexer grammar L;\nHexLiteral : '0' ('x'|'X') HexDigit+ ;\nDecimalLiteral : ('0' | '1'..'9' '0'..'9'*) ;\nFloatingPointLiteral " +
					": ('0x' | '0X') HexDigit* ('.' HexDigit*)? ;\nDOT : '.' ;\nID : 'a'..'z'+ ;\nfragment HexDigit : ('0'..'9'|'a'..'f'|" +
					"'A'..'F') ;\nWS : (' '|'\\n')+ ;",
				"x 0 1 a.b a.l",
				"[@0,0:0='x',<5>,1:0]\n[@1,1:1=' ',<6>,1:1]\n[@2,2:2='0',<2>,1:2]\n[@3,3:3=' ',<6>,1:3]\n[@4,4:4='1',<2>,1:4]\n[@5,5:5=' ',<6>," +
					"1:5]\n[@6,6:6='a',<5>,1:6]\n[@7,7:7='.',<4>,1:7]\n[@8,8:8='b',<5>,1:8]\n[@9,9:9=' ',<6>,1:9]\n[@10,10:10='a',<5>,1:10]\n" +
					"[@11,11:11='.',<4>,1:11]\n[@12,12:12='l',<5>,1:12]\n[@13,13:12='<EOF>',<-1>,1:13]\n",
				null, false },
			{ "L.g4", "L", "lexer grammar L;\nDONE : EOF ;\nA : 'a';\n", "", "[@0,0:-1='<EOF>',<1>,1:0]\n[@1,0:-1='<EOF>',<-1>,1:0]\n", null, false },
			{ "L.g4", "L", eofSuffix, "", "[@0,0:-1='<EOF>',<-1>,1:0]\n", null, false },
			{ "L.g4", "L", eofSuffix, "a", "[@0,0:0='a',<1>,1:0]\n[@1,1:0='<EOF>',<-1>,1:1]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : '0'..'9'+ {System.out.println(\"I\");} ;\nWS : [ \\n\\u000D] -> skip ;", "34\r\n 34",
				"I\nI\n[@0,0:1='34',<1>,1:0]\n[@1,5:6='34',<1>,2:1]\n[@2,7:6='<EOF>',<-1>,2:3]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : '0'..'9'+ {System.out.println(\"I\");} ;\nWS : [ \\n\\u000D]+ -> skip ;", "34\r\n 34",
				"I\nI\n[@0,0:1='34',<1>,1:0]\n[@1,5:6='34',<1>,2:1]\n[@2,7:6='<EOF>',<-1>,2:3]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : ~[ab \\n] ~[ \\ncd]* {System.out.println(\"I\");} ;\nWS : [ \\n\\u000D]+ -> skip ;", "xaf",
				"I\n[@0,0:2='xaf',<1>,1:0]\n[@1,3:2='<EOF>',<-1>,1:3]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : (~[ab \\n]|'a') {System.out.println(\"I\");} ;\nWS : [ \\n\\u000D]+ -> skip ;", "a x",
				"I\nI\n[@0,0:0='a',<1>,1:0]\n[@1,2:2='x',<1>,1:2]\n[@2,3:2='<EOF>',<-1>,1:3]\n", null, false },
			{ "L.g4", "L",
				"lexer grammar L;\nI : [0-9]+ {System.out.println(\"I\");} ;\nID : [a-zA-Z] [a-zA-Z0-9]* {System.out.println(\"ID\");} ;\nWS : " +
					"[ \\n\\u0009\\r]+ -> skip ;",
				"34\r 34 a2 abc \n   ",
				"I\nI\nID\nID\n[@0,0:1='34',<1>,1:0]\n[@1,4:5='34',<1>,2:1]\n[@2,7:8='a2',<2>,2:4]\n[@3,10:12='abc',<2>,2:7]\n[@4,18:17='<EOF>',<-1>,3:3]\n",
				null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : [0-]+ {System.out.println(\"I\");} ;\nWS : [ \\n\\u000D]+ -> skip ;", "00\r\n",
				"I\n[@0,0:1='00',<1>,1:0]\n[@1,4:3='<EOF>',<-1>,2:0]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nI : [0-9]+ {System.out.println(\"I\");} ;\nWS : [ \\n]+ -> skip ;", "34 ",
				"I\n[@0,0:1='34',<1>,1:0]\n[@1,3:2='<EOF>',<-1>,1:3]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nDASHBRACK : [\\-\\]]+ {System.out.println(\"DASHBRACK\");} ;\nWS : [ \\n]+ -> skip ;", "- ] ",
				"DASHBRACK\nDASHBRACK\n[@0,0:0='-',<1>,1:0]\n[@1,2:2=']',<1>,1:2]\n[@2,4:3='<EOF>',<-1>,1:4]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nA : [\"a-z]+ {System.out.println(\"A\");} ;\nWS : [ \\n\\t]+ -> skip ;", "b\"a",
				"A\n[@0,0:2='b\"a',<1>,1:0]\n[@1,3:2='<EOF>',<-1>,1:3]\n", null, false },
			{ "L.g4", "L", "lexer grammar L;\nA : [\"\\\\ab]+ {System.out.println(\"A\");} ;\nWS : [ \\n\\t]+ -> skip ;", "b\"\\a",
				"A\n[@0,0:3='b\"\\a',<1>,1:0]\n[@1,4:3='<EOF>',<-1>,1:4]\n", null, false },
			{ "L.g4", "L",
				"lexer grammar L;\nBeginString : '\\'' -> more, pushMode(StringMode);\nmode StringMode;\nStringMode_X : 'x' -> more;\n" +
					"StringMode_Done : -> more, mode(EndStringMode);\nmode EndStringMode;\nEndString : '\\'' -> popMode;\n",
				"'xxx'", "[@0,0:4=''xxx'',<1>,1:0]\n[@1,5:4='<EOF>',<-1>,1:5]\n", null, false },
		};
		for (Object[] c : cases) {
			stderrDuringParse = null;
			assertEquals((String) c[4], execLexer((String) c[0], (String) c[2], (String) c[1], (String) c[3]));
			if ((Boolean) c[6]) assertEquals((String) c[5], stderrDuringParse);
		}
	}

	@Test
	public void testPositionAdjustingAndLargeLexer() throws Exception {
		String posG = load("PositionAdjustingLexer.g4", null);
		String posIn = "tokens\ntokens {\nnotLabel\nlabel1 =\nlabel2 +=\nnotLabel\n";
		assertEquals(
			"[@0,0:5='tokens',<6>,1:0]\n[@1,7:12='tokens',<4>,2:0]\n[@2,14:14='{',<3>,2:7]\n[@3,16:23='notLabel',<6>,3:0]\n" +
			"[@4,25:30='label1',<5>,4:0]\n[@5,32:32='=',<1>,4:7]\n[@6,34:39='label2',<5>,5:0]\n[@7,41:42='+=',<2>,5:7]\n" +
			"[@8,44:51='notLabel',<6>,6:0]\n[@9,53:52='<EOF>',<-1>,7:0]\n",
			execLexer("PositionAdjustingLexer.g4", posG, "PositionAdjustingLexer", posIn));

		// Regression test for antlr/antlr4#76 (split > 2^16 serialized ATN)
		StringBuilder large = new StringBuilder("lexer grammar L;\nWS : [ \\t\\r\\n]+ -> skip;\n");
		for (int i = 0; i < 4000; i++) large.append("KW").append(i).append(" : 'KW' '").append(i).append("';\n");
		assertEquals("[@0,0:4='KW400',<402>,1:0]\n[@1,5:4='<EOF>',<-1>,1:5]\n", execLexer("L.g4", large.toString(), "L", "KW400"));
	}
}
