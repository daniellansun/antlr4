/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Lexer ATN interpreter tests covering greedy and non-greedy wildcards,
 * longest-match disambiguation, and {@code EOF} matching rules.
 */
public class TestATNLexerInterpreter extends BaseTest {

	@Test
	public void testLexerInterpreterMatrix() throws Exception {
		String[][] cases = {
			{
				"lexer grammar L;\nA : 'a' ;\nB : 'b' ;\n",
				"abab", "A, B, A, B, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy'\n  | 'xyz'\n  ;\nZ : 'z'\n  ;\n",
				"xy", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy'\n  | 'xyz'\n  ;\nZ : 'z'\n  ;\n",
				"xyz", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xyz'\n  | 'xy'\n  ;\n",
				"xy", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xyz'\n  | 'xy'\n  ;\n",
				"xyz", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy' .\n  | 'xy'\n  ;\nZ : 'z'\n  ;\n",
				"xy", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy' .\n  | 'xy'\n  ;\nZ : 'z'\n  ;\n",
				"xyz", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy'\n  | 'xy' .\n  ;\nZ : 'z'\n  ;\n",
				"xy", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy'\n  | 'xy' .\n  ;\nZ : 'z'\n  ;\n",
				"xyz", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy' ;\nB : 'xy' . 'z' ;\n",
				"xy", "A, EOF"
			},
			{
				"lexer grammar L;\nA : 'xy' ;\nB : 'xy' . 'z' ;\n",
				"xyqz", "B, EOF"
			},
			{
				"lexer grammar L;\nINT : '0'..'9'+ ;\nID : 'a'..'z'+ ;\n",
				"a34bde3", "ID, INT, ID, INT, EOF"
			},
			{
				"lexer grammar L;\nID : ~('a'|'b')\n ;",
				"c", "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ('\u611B'|'\u611C')\n ;",
				"\u611B", "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('\u611B'|'\u611C')\n ;",
				"\u611D", "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('\u611B'|'\u611C')\n ;",
				new StringBuilder().appendCodePoint(0x1F4A9).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ('\\u{1F4A9}'|'\\u{1F4AA}')\n ;",
				new StringBuilder().appendCodePoint(0x1F4A9).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('a'|'b')\n ;",
				new StringBuilder().appendCodePoint(0x1F4A9).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('a'|'b')\n ;",
				"\u611B", "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('a'|'b')\n ;",
				new StringBuilder().appendCodePoint(0x1F4A9).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('\\u{1F4A9}'|'\\u{1F4AA}')\n ;",
				"\u611B", "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ~('\\u{1F4A9}'|'\\u{1F4AA}')\n ;",
				new StringBuilder().appendCodePoint(0x1D7C0).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ('\\u{1F4A9}'..'\\u{1F4B0}')\n ;",
				new StringBuilder().appendCodePoint(0x1F4AF).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nID : ('\\u611B'..'\\u{1F4B0}')\n ;",
				new StringBuilder().appendCodePoint(0x12001).toString(), "ID, EOF"
			},
			{
				"lexer grammar L;\nKEND : 'end' ;\nID : 'a'..'z'+ ;\nWS : (' '|'\\n')+ ;",
				"end", "KEND, EOF"
			},
			{
				"lexer grammar L;\nKEND : 'end' ;\nID : 'a'..'z'+ ;\nWS : (' '|'\\n')+ ;",
				"ending", "ID, EOF"
			},
			{
				"lexer grammar L;\nKEND : 'end' ;\nID : 'a'..'z'+ ;\nWS : (' '|'\\n')+ ;",
				"a end bcd", "ID, WS, KEND, WS, ID, EOF"
			},
			{
				"lexer grammar L;\nINT : DIGIT+ ;\nfragment DIGIT : '0'..'9' ;\nWS : (' '|'\\n')+ ;",
				"32 99", "INT, WS, INT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '/*' (CMT | ~'*')+ '*/' ;\nWS : (' '|'\\n')+ ;",
				"/* ick */\n/* /*nested*/ */", "CMT, WS, CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '/*' (CMT | .)*? '*/' ;\nWS : (' '|'\\n')+ ;",
				"/* ick */\n" + "/* /* */\n" + "/* /*nested*/ */\n", "CMT, WS, CMT, WS, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' .* '\\n' ;\n",
				"//x\n//y\n", "CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' .*? '\\n' ;\n",
				"//x\n//y\n", "CMT, CMT, EOF"
			},
			{
				"lexer grammar L;\nSTR : '[' ('~' ']' | .)* ']' ;\n",
				"[a~]b]", "STR, EOF"
			},
			{
				"lexer grammar L;\nSTR : '[' ('~' ']' | .)* ']' ;\n",
				"[a]", "STR, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' .+ '\\n' ;\n",
				"//x\n//y\n", "CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' .+? '\\n' ;\n",
				"//x\n//y\n", "CMT, CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '/*' ('*/')? '*/' ;\n",
				"/**/", "CMT, EOF"
			},
			{
				"lexer grammar L;\nA : '<a>' ;\nB : '<' .+ '>' ;\n",
				"<a><x>", "B, EOF"
			},
			{
				"lexer grammar L;\nA : '<a>' ;\nB : '<' .+? '>' ;\n",
				"<a><x>", "A, B, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' ~('\\n')* ;\n",
				"//x", "CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' ~('\\n'|'\\r')* ;\n",
				"//x", "CMT, EOF"
			},
			{
				"lexer grammar L;\nCMT : '//' .* (EOF|'\\n') ;\n",
				"//", "CMT, EOF"
			},
			{
				"lexer grammar L;\nA : 'a' ;\nB : 'a' EOF ;\n",
				"a", "B, EOF"
			},
			{
				"lexer grammar L;\nA : 'a' EOF ;\nB : 'a';\n",
				"a", "A, EOF"
			},
			{
				"lexer grammar L;\nDONE : EOF ;\nA : 'a';\n",
				"a", "A, DONE, EOF"
			},
		};
		for (String[] c : cases) {
			checkLexerMatches(new LexerGrammar(c[0]), c[1], c[2]);
		}
	}

	protected void checkLexerMatches(LexerGrammar lg, String inputString, String expecting) {
		ATN atn = createATN(lg, true);
		CharStream input = CharStreams.fromString(inputString);
		ATNState startState = atn.modeNameToStartState.get("DEFAULT_MODE");
		DOTGenerator dot = new DOTGenerator(lg);
		assertEquals(startState != null, dot.getDOT(startState, true) != null);

		List<String> tokenTypes = getTokenTypes(lg, atn, input);
		String result = Utils.join(tokenTypes.iterator(), ", ");
		assertEquals(expecting, result);
	}
}
