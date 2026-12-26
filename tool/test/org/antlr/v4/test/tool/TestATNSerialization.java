/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class TestATNSerialization extends BaseTest {

	private void assertDecoded(Grammar g, boolean useSerializer, String... lines) {
		ATN atn = createATN(g, useSerializer);
		StringBuilder expected = new StringBuilder();
		for (String line : lines) {
			expected.append(line).append('\n');
		}
		String result = ATNSerializer.getDecoded(atn, Arrays.asList(g.getRuleNames()), Arrays.asList(g.getTokenNames()));
		assertEquals(expected.toString(), result);
	}

	@Test
	public void testParserATNSerialization() throws Exception {
		assertDecoded(new Grammar("parser grammar T;\na : A B ;"), true,
			"max type 2", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0", "5:BASIC 0",
			"rule 0:0", "0->2 EPSILON 0,0,0", "2->3 ATOM 1,0,0", "3->4 ATOM 2,0,0", "4->1 EPSILON 0,0,0");

		assertDecoded(new Grammar("parser grammar T;\na : A EOF ;"), true,
			"max type 1", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0", "5:BASIC 0",
			"rule 0:0", "0->2 EPSILON 0,0,0", "2->3 ATOM 1,0,0", "3->4 ATOM 0,0,1", "4->1 EPSILON 0,0,0");

		assertDecoded(new Grammar("parser grammar T;\na : (A|EOF) ;"), true,
			"max type 1", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0",
			"rule 0:0", "0:EOF, A..A", "0->2 EPSILON 0,0,0", "2->3 SET 0,0,0", "3->1 EPSILON 0,0,0");

		Grammar notG = new Grammar("parser grammar T;\ntokens {A, B, C}\na : ~A ;");
		ATN notAtn = createATN(notG, true);
		assertNotNull(new DOTGenerator(notG).getDOT(notAtn.ruleToStartState[0]));
		assertDecoded(notG, true,
			"max type 3", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0",
			"rule 0:0", "0:A..A", "0->2 EPSILON 0,0,0", "2->3 NOT_SET 0,0,0", "3->1 EPSILON 0,0,0");

		assertDecoded(new Grammar("parser grammar T;\ntokens {A, B, C}\na : . ;"), true,
			"max type 3", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0",
			"rule 0:0", "0->2 EPSILON 0,0,0", "2->3 WILDCARD 0,0,0", "3->1 EPSILON 0,0,0");

		assertDecoded(new Grammar("parser grammar T;\na : A | A B ;"), true,
			"max type 2", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0",
			"5:BLOCK_START 0 6", "6:BLOCK_END 0", "7:BASIC 0", "rule 0:0",
			"0->5 EPSILON 0,0,0", "2->6 ATOM 1,0,0", "3->4 ATOM 1,0,0", "4->6 ATOM 2,0,0",
			"5->2 EPSILON 0,0,0", "5->3 EPSILON 0,0,0", "6->1 EPSILON 0,0,0", "0:5");

		assertDecoded(new Grammar("parser grammar T;\na : A | A B | A B C ;"), true,
			"max type 3", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:BASIC 0", "4:BASIC 0",
			"5:BASIC 0", "6:BASIC 0", "7:BASIC 0", "8:BLOCK_START 0 9", "9:BLOCK_END 0", "10:BASIC 0", "rule 0:0",
			"0->8 EPSILON 0,0,0", "2->9 ATOM 1,0,0", "3->4 ATOM 1,0,0", "4->9 ATOM 2,0,0",
			"5->6 ATOM 1,0,0", "6->7 ATOM 2,0,0", "7->9 ATOM 3,0,0",
			"8->2 EPSILON 0,0,0", "8->3 EPSILON 0,0,0", "8->5 EPSILON 0,0,0", "9->1 EPSILON 0,0,0", "0:8");

		assertDecoded(new Grammar("parser grammar T;\na : A+ B ;"), true,
			"max type 2", "0:RULE_START 0", "1:RULE_STOP 0", "2:BASIC 0", "3:PLUS_BLOCK_START 0 4",
			"4:BLOCK_END 0", "5:PLUS_LOOP_BACK 0", "6:LOOP_END 0 5", "7:BASIC 0", "8:BASIC 0", "9:BASIC 0", "rule 0:0",
			"0->3 EPSILON 0,0,0", "2->4 ATOM 1,0,0", "3->2 EPSILON 0,0,0", "4->5 EPSILON 0,0,0",
			"5->3 EPSILON 0,0,0", "5->6 EPSILON 0,0,0", "6->7 EPSILON 0,0,0", "7->8 ATOM 2,0,0", "8->1 EPSILON 0,0,0", "0:5");

		assertDecoded(new Grammar("parser grammar T;\na : e ;\ne : E ;\n"), false,
			"max type 1", "0:RULE_START 0", "1:RULE_STOP 0", "2:RULE_START 1", "3:RULE_STOP 1",
			"4:BASIC 0", "5:BASIC 0", "6:BASIC 1", "7:BASIC 1", "8:BASIC 1", "rule 0:0", "rule 1:2",
			"0->4 EPSILON 0,0,0", "2->6 EPSILON 0,0,0", "4->5 RULE 2,1,0", "5->1 EPSILON 0,0,0",
			"6->7 ATOM 1,0,0", "7->3 EPSILON 0,0,0");
	}

	@Test
	public void testSingleRuleLexerSetAndRangeSerialization() throws Exception {
		String[][] setCases = {
			{ "INT : '\\u{1F4A9}' ;", "0:128169..128169", "SET 0,0,0" },
			{ "INT : ('a'..'\\u{1F4A9}') ;", "0:'a'..128169", "SET 0,0,0" },
			{ "INT : ~'a' ;", "0:'a'..'a'", "NOT_SET 0,0,0" },
			{ "ID : ~('a'|'b')\n ;", "0:'a'..'b'", "NOT_SET 0,0,0" },
			{ "ID : ('a'|'b'|'e'|'p'..'t')\n ;", "0:'a'..'b', 'e'..'e', 'p'..'t'", "SET 0,0,0" },
			{ "ID : ~('a'|'b'|'e'|'p'..'t')\n ;", "0:'a'..'b', 'e'..'e', 'p'..'t'", "NOT_SET 0,0,0" },
			{ "ID : ~('\u4E9C'|'\u4E9D')\n ;", "0:'\\u4E9C'..'\\u4E9D'", "NOT_SET 0,0,0" },
			{ "ID : ('\u4E9C'|'\u4E9D'|'\u6C5F'|'\u305F'..'\u307B')\n ;", "0:'\\u305F'..'\\u307B', '\\u4E9C'..'\\u4E9D', '\\u6C5F'..'\\u6C5F'", "SET 0,0,0" },
			{ "ID : ~('\u4E9C'|'\u4E9D'|'\u6C5F'|'\u305F'..'\u307B')\n ;", "0:'\\u305F'..'\\u307B', '\\u4E9C'..'\\u4E9D', '\\u6C5F'..'\\u6C5F'", "NOT_SET 0,0,0" },
			{ "ID : ~('\\u4E9C'|'\\u4E9D')\n ;", "0:'\\u4E9C'..'\\u4E9D'", "NOT_SET 0,0,0" },
			{ "ID : ('\\u4E9C'|'\\u4E9D'|'\\u6C5F'|'\\u305F'..'\\u307B')\n ;", "0:'\\u305F'..'\\u307B', '\\u4E9C'..'\\u4E9D', '\\u6C5F'..'\\u6C5F'", "SET 0,0,0" },
			{ "ID : ~('\\u4E9C'|'\\u4E9D'|'\\u6C5F'|'\\u305F'..'\\u307B')\n ;", "0:'\\u305F'..'\\u307B', '\\u4E9C'..'\\u4E9D', '\\u6C5F'..'\\u6C5F'", "NOT_SET 0,0,0" },
			{ "ID : ~('\\u{1F4A9}'|'\\u{1F4AA}')\n ;", "0:128169..128170", "NOT_SET 0,0,0" },
			{ "ID : ('\\u{1F4A9}'|'\\u{1F4AA}'|'\\u{1F441}'|'\\u{1D40F}'..'\\u{1D413}')\n ;", "0:119823..119827, 128065..128065, 128169..128170", "SET 0,0,0" },
			{ "ID : ~('\\u{1F4A9}'|'\\u{1F4AA}'|'\\u{1F441}'|'\\u{1D40F}'..'\\u{1D413}')\n ;", "0:119823..119827, 128065..128065, 128169..128170", "NOT_SET 0,0,0" },
		};
		for (String[] c : setCases) {
			assertDecoded(new LexerGrammar("lexer grammar L;\n" + c[0]), true,
				"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0", "4:BASIC 0",
				"rule 0:1 1", "mode 0:0", c[1],
				"0->1 EPSILON 0,0,0", "1->3 EPSILON 0,0,0", "3->4 " + c[2], "4->2 EPSILON 0,0,0", "0:0");
		}

		assertDecoded(new LexerGrammar("lexer grammar L;\nINT : '0'..'9' ;\n"), true,
			"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0", "4:BASIC 0",
			"rule 0:1 1", "mode 0:0", "0->1 EPSILON 0,0,0", "1->3 EPSILON 0,0,0",
			"3->4 RANGE 48,57,0", "4->2 EPSILON 0,0,0", "0:0");
	}

	@Test
	public void testMultiRuleLoopActionAndModeLexerSerialization() throws Exception {
		assertDecoded(new LexerGrammar("lexer grammar L;\nA : 'a' ;\nB : 'b' ;\n"), true,
			"max type 2", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:RULE_START 1", "4:RULE_STOP 1",
			"5:BASIC 0", "6:BASIC 0", "7:BASIC 1", "8:BASIC 1", "rule 0:1 1", "rule 1:3 2", "mode 0:0",
			"0->1 EPSILON 0,0,0", "0->3 EPSILON 0,0,0", "1->5 EPSILON 0,0,0", "3->7 EPSILON 0,0,0",
			"5->6 ATOM 97,0,0", "6->2 EPSILON 0,0,0", "7->8 ATOM 98,0,0", "8->4 EPSILON 0,0,0", "0:0");

		assertDecoded(new LexerGrammar("lexer grammar L;\nSMP : ('\\u{1F4A9}' | '\\u{1F4AF}') ;\nBMP : ('a' | 'x') ;"), true,
			"max type 2", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:RULE_START 1", "4:RULE_STOP 1",
			"5:BASIC 0", "6:BASIC 0", "7:BASIC 1", "8:BASIC 1", "rule 0:1 1", "rule 1:3 2", "mode 0:0",
			"0:'a'..'a', 'x'..'x'", "1:128169..128169, 128175..128175",
			"0->1 EPSILON 0,0,0", "0->3 EPSILON 0,0,0", "1->5 EPSILON 0,0,0", "3->7 EPSILON 0,0,0",
			"5->6 SET 1,0,0", "6->2 EPSILON 0,0,0", "7->8 SET 0,0,0", "8->4 EPSILON 0,0,0", "0:0");

		assertDecoded(new LexerGrammar("lexer grammar L;\nINT : 'a' EOF ;\n"), true,
			"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0", "4:BASIC 0", "5:BASIC 0",
			"rule 0:1 1", "mode 0:0", "0->1 EPSILON 0,0,0", "1->3 EPSILON 0,0,0",
			"3->4 ATOM 97,0,0", "4->5 ATOM 0,0,1", "5->2 EPSILON 0,0,0", "0:0");

		assertDecoded(new LexerGrammar("lexer grammar L;\nINT : 'a' (EOF|'\\n') ;\n"), true,
			"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0", "4:BASIC 0",
			"5:BLOCK_START 0 6", "6:BLOCK_END 0", "rule 0:1 1", "mode 0:0", "0:EOF, '\\n'..'\\n'",
			"0->1 EPSILON 0,0,0", "1->3 EPSILON 0,0,0", "3->5 ATOM 97,0,0", "4->6 SET 0,0,0",
			"5->4 EPSILON 0,0,0", "6->2 EPSILON 0,0,0", "0:0", "1:5");

		assertDecoded(new LexerGrammar("lexer grammar L;\nINT : '0'..'9'+ ;\n"), true,
			"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0",
			"4:PLUS_BLOCK_START 0 5", "5:BLOCK_END 0", "6:PLUS_LOOP_BACK 0", "7:LOOP_END 0 6",
			"rule 0:1 1", "mode 0:0", "0->1 EPSILON 0,0,0", "1->4 EPSILON 0,0,0", "3->5 RANGE 48,57,0",
			"4->3 EPSILON 0,0,0", "5->6 EPSILON 0,0,0", "6->4 EPSILON 0,0,0", "6->7 EPSILON 0,0,0",
			"7->2 EPSILON 0,0,0", "0:0", "1:6");

		assertDecoded(new LexerGrammar("lexer grammar L;\nA : 'a' {a} ;\nB : 'b' ;\nC : 'c' {c} ;\n"), true,
			"max type 3", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:RULE_START 1", "4:RULE_STOP 1",
			"5:RULE_START 2", "6:RULE_STOP 2", "7:BASIC 0", "8:BASIC 0", "9:BASIC 0", "10:BASIC 1", "11:BASIC 1",
			"12:BASIC 2", "13:BASIC 2", "14:BASIC 2", "rule 0:1 1", "rule 1:3 2", "rule 2:5 3", "mode 0:0",
			"0->1 EPSILON 0,0,0", "0->3 EPSILON 0,0,0", "0->5 EPSILON 0,0,0", "1->7 EPSILON 0,0,0",
			"3->10 EPSILON 0,0,0", "5->12 EPSILON 0,0,0", "7->8 ATOM 97,0,0", "8->9 ACTION 0,0,0",
			"9->2 EPSILON 0,0,0", "10->11 ATOM 98,0,0", "11->4 EPSILON 0,0,0", "12->13 ATOM 99,0,0",
			"13->14 ACTION 2,1,0", "14->6 EPSILON 0,0,0", "0:0");

		assertDecoded(new LexerGrammar("lexer grammar L;\nID : 'a'..'z'+ ;\nmode CMT;COMMENT : '*/' {skip(); popMode();} ;\nJUNK : . {more();} ;\n"), true,
			"max type 3", "0:TOKEN_START -1", "1:TOKEN_START -1", "2:RULE_START 0", "3:RULE_STOP 0",
			"4:RULE_START 1", "5:RULE_STOP 1", "6:RULE_START 2", "7:RULE_STOP 2", "8:BASIC 0",
			"9:PLUS_BLOCK_START 0 10", "10:BLOCK_END 0", "11:PLUS_LOOP_BACK 0", "12:LOOP_END 0 11",
			"13:BASIC 1", "14:BASIC 1", "15:BASIC 1", "16:BASIC 1", "17:BASIC 1", "18:BASIC 2", "19:BASIC 2", "20:BASIC 2",
			"rule 0:2 1", "rule 1:4 2", "rule 2:6 3", "mode 0:0", "mode 1:1",
			"0->2 EPSILON 0,0,0", "1->4 EPSILON 0,0,0", "1->6 EPSILON 0,0,0", "2->9 EPSILON 0,0,0",
			"4->13 EPSILON 0,0,0", "6->18 EPSILON 0,0,0", "8->10 RANGE 97,122,0", "9->8 EPSILON 0,0,0",
			"10->11 EPSILON 0,0,0", "11->9 EPSILON 0,0,0", "11->12 EPSILON 0,0,0", "12->3 EPSILON 0,0,0",
			"13->14 ATOM 42,0,0", "14->15 ATOM 47,0,0", "15->16 EPSILON 0,0,0", "16->17 ACTION 1,0,0",
			"17->5 EPSILON 0,0,0", "18->19 WILDCARD 0,0,0", "19->20 ACTION 2,1,0", "20->7 EPSILON 0,0,0",
			"0:0", "1:1", "2:11");

		assertDecoded(new LexerGrammar("lexer grammar L;\nID : ~('a'|'b') ~('e'|'p'..'t')\n ;"), true,
			"max type 1", "0:TOKEN_START -1", "1:RULE_START 0", "2:RULE_STOP 0", "3:BASIC 0", "4:BASIC 0", "5:BASIC 0",
			"rule 0:1 1", "mode 0:0", "0:'a'..'b'", "1:'e'..'e', 'p'..'t'",
			"0->1 EPSILON 0,0,0", "1->3 EPSILON 0,0,0", "3->4 NOT_SET 0,0,0", "4->5 NOT_SET 1,0,0", "5->2 EPSILON 0,0,0", "0:0");

		assertDecoded(new LexerGrammar("lexer grammar L;\nA : 'a'\n ;\nB : 'b';\nmode M;\nC : 'c';\nD : 'd';\n"), true,
			"max type 4", "0:TOKEN_START -1", "1:TOKEN_START -1", "2:RULE_START 0", "3:RULE_STOP 0",
			"4:RULE_START 1", "5:RULE_STOP 1", "6:RULE_START 2", "7:RULE_STOP 2", "8:RULE_START 3", "9:RULE_STOP 3",
			"10:BASIC 0", "11:BASIC 0", "12:BASIC 1", "13:BASIC 1", "14:BASIC 2", "15:BASIC 2", "16:BASIC 3", "17:BASIC 3",
			"rule 0:2 1", "rule 1:4 2", "rule 2:6 3", "rule 3:8 4", "mode 0:0", "mode 1:1",
			"0->2 EPSILON 0,0,0", "0->4 EPSILON 0,0,0", "1->6 EPSILON 0,0,0", "1->8 EPSILON 0,0,0",
			"2->10 EPSILON 0,0,0", "4->12 EPSILON 0,0,0", "6->14 EPSILON 0,0,0", "8->16 EPSILON 0,0,0",
			"10->11 ATOM 97,0,0", "11->3 EPSILON 0,0,0", "12->13 ATOM 98,0,0", "13->5 EPSILON 0,0,0",
			"14->15 ATOM 99,0,0", "15->7 EPSILON 0,0,0", "16->17 ATOM 100,0,0", "17->9 EPSILON 0,0,0", "0:0", "1:1");

		assertDecoded(new LexerGrammar("lexer grammar L;\nA : 'a'\n ;\nmode M;\nB : 'b';\nmode M2;\nC : 'c';\n"), true,
			"max type 3", "0:TOKEN_START -1", "1:TOKEN_START -1", "2:TOKEN_START -1",
			"3:RULE_START 0", "4:RULE_STOP 0", "5:RULE_START 1", "6:RULE_STOP 1", "7:RULE_START 2", "8:RULE_STOP 2",
			"9:BASIC 0", "10:BASIC 0", "11:BASIC 1", "12:BASIC 1", "13:BASIC 2", "14:BASIC 2",
			"rule 0:3 1", "rule 1:5 2", "rule 2:7 3", "mode 0:0", "mode 1:1", "mode 2:2",
			"0->3 EPSILON 0,0,0", "1->5 EPSILON 0,0,0", "2->7 EPSILON 0,0,0",
			"3->9 EPSILON 0,0,0", "5->11 EPSILON 0,0,0", "7->13 EPSILON 0,0,0",
			"9->10 ATOM 97,0,0", "10->4 EPSILON 0,0,0", "11->12 ATOM 98,0,0", "12->6 EPSILON 0,0,0",
			"13->14 ATOM 99,0,0", "14->8 EPSILON 0,0,0", "0:0", "1:1", "2:2");
	}
}
