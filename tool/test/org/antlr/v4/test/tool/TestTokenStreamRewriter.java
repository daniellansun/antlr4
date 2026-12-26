/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.TokenStreamRewriter;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class TestTokenStreamRewriter extends BaseTest {
	private static final String ABC_GRAMMAR =
		"lexer grammar T;\nA : 'a';\nB : 'b';\nC : 'c';\n";

	private static TokenStreamRewriter rewriter(String grammar, String input) throws Exception {
		LexerGrammar g = new LexerGrammar(grammar);
		CommonTokenStream stream = new CommonTokenStream(g.createLexerInterpreter(CharStreams.fromString(input)));
		stream.fill();
		return new TokenStreamRewriter(stream);
	}

	private static TokenStreamRewriter abc(String input) throws Exception {
		return rewriter(ABC_GRAMMAR, input);
	}

	private static void assertOverlapError(TokenStreamRewriter tokens, String expectedMessage) {
		try {
			tokens.getText();
			fail("Expected IllegalArgumentException: " + expectedMessage);
		}
		catch (IllegalArgumentException iae) {
			assertEquals(expectedMessage, iae.getMessage());
		}
	}

	@Test
	public void testBasicInsertsReplacesAndDeletes() throws Exception {
		TokenStreamRewriter t;
		t = abc("abc");
		t.insertBefore(0, "0");
		assertEquals("0abc", t.getText());
		t = abc("abc");
		t.insertAfter(2, "x");
		assertEquals("abcx", t.getText());
		t = abc("abc");
		t.insertBefore(1, "x");
		t.insertAfter(1, "x");
		assertEquals("axbxc", t.getText());
		t = abc("abc");
		t.replace(0, "x");
		assertEquals("xbc", t.getText());
		t = abc("abc");
		t.replace(2, "x");
		assertEquals("abx", t.getText());
		t = abc("abc");
		t.replace(1, "x");
		assertEquals("axc", t.getText());
		t = abc("abc");
		t.replace(1, "x");
		t.replace(1, "y");
		assertEquals("ayc", t.getText());
		t = abc("abc");
		t.insertBefore(0, "_");
		t.replace(1, "x");
		t.replace(1, "y");
		assertEquals("_ayc", t.getText());
		t = abc("abc");
		t.replace(1, "x");
		t.delete(1);
		assertEquals("ac", t.getText());
		t = abc("abc");
		t.insertBefore(0, "0");
		t.replace(0, "x");
		assertEquals("0xbc", t.getText());
		t = abc("abc");
		t.insertBefore(1, "x");
		t.insertBefore(1, "y");
		assertEquals("ayxbc", t.getText());
		t = abc("abc");
		t.insertBefore(0, "x");
		t.insertBefore(0, "y");
		t.replace(0, "z");
		assertEquals("yxzbc", t.getText());
		t = abc("abc");
		t.replace(2, "x");
		t.insertBefore(2, "y");
		assertEquals("abyx", t.getText());
		t = abc("abc");
		t.insertBefore(2, "y");
		t.replace(2, "x");
		assertEquals("abyx", t.getText());
		t = abc("abc");
		t.replace(2, "x");
		t.insertAfter(2, "y");
		assertEquals("abxy", t.getText());
		t = abc("abcccba");
		t.replace(2, 4, "x");
		t.insertBefore(2, "y");
		assertEquals("abyxba", t.getText());
		t = abc("abcccba");
		t.replace(2, 4, "x");
		t.insertAfter(4, "y");
		assertEquals("abxyba", t.getText());
		t = abc("abcccba");
		t.replace(0, 6, "x");
		assertEquals("x", t.getText());
		t = abc("abcccba");
		t.replace(2, 4, "xyz");
		assertEquals("abxyzba", t.getText(Interval.of(0, 6)));
		t = abc("abcba");
		t.replace(2, 2, "xyz");
		t.replace(0, 3, "foo");
		assertEquals("fooa", t.getText());
		t = abc("abc");
		t.insertBefore(0, "x");
		t.insertBefore(0, "y");
		assertEquals("yxabc", t.getText());
		t = abc("abc");
		t.insertBefore(1, "x");
		t.insertBefore(0, "y");
		t.insertBefore(1, "z");
		assertEquals("yazxbc", t.getText());
		t = abc("abc");
		t.replace(0, 2, "foo");
		t.insertBefore(0, "z");
		assertEquals("zfoo", t.getText());
		t = abc("abc");
		t.delete(0, 2);
		t.insertBefore(0, "z");
		assertEquals("z", t.getText());
		t = abc("abc");
		t.insertBefore(1, "x");
		t.insertBefore(2, "y");
		t.insertBefore(0, "z");
		assertEquals("zaxbyc", t.getText());
		t = abc("abcc");
		t.replace(1, 2, "foo");
		t.replace(0, 3, "bar");
		assertEquals("bar", t.getText());
		t = abc("abcc");
		t.replace(1, 2, "foo");
		t.replace(0, 2, "bar");
		assertEquals("barc", t.getText());
		t = abc("abcc");
		t.replace(1, 2, "foo");
		t.replace(1, 3, "bar");
		assertEquals("abar", t.getText());
		t = abc("abcc");
		t.replace(1, 2, "foo");
		t.replace(1, 2, "foo");
		assertEquals("afooc", t.getText());
		t = abc("abc");
		t.insertBefore(1, "foo");
		t.replace(1, 2, "foo");
		assertEquals("afoofoo", t.getText());
		t = abc("abcc");
		t.insertBefore(1, "x");
		t.replace(2, 3, "foo");
		assertEquals("axbfoo", t.getText());
		t = abc("abcc");
		t.replace(2, 3, "foo");
		t.insertBefore(1, "x");
		assertEquals("axbfoo", t.getText());
		t = abc("abc");
		t.insertBefore(2, "y");
		t.delete(2);
		assertEquals("aby", t.getText());
	}

	@Test
	public void testOverlapAndBoundaryErrors() throws Exception {
		TokenStreamRewriter t = abc("abc");
		t.replace(0, 2, "x");
		t.insertBefore(1, "0");
		assertOverlapError(t,
			"insert op <InsertBeforeOp@[@1,1:1='b',<2>,1:1]:\"0\"> within boundaries of previous <ReplaceOp@[@0,0:0='a',<1>,1:0]..[@2,2:2='c',<3>,1:2]:\"x\">");

		t = abc("abcccba");
		t.replace(2, 4, "x");
		t.insertBefore(4, "y");
		assertOverlapError(t,
			"insert op <InsertBeforeOp@[@4,4:4='c',<3>,1:4]:\"y\"> within boundaries of previous <ReplaceOp@[@2,2:2='c',<3>,1:2]..[@4,4:4='c',<3>,1:4]:\"x\">");

		t = abc("abcccba");
		t.replace(2, 4, "xyz");
		t.replace(3, 5, "foo");
		assertOverlapError(t,
			"replace op boundaries of <ReplaceOp@[@3,3:3='c',<3>,1:3]..[@5,5:5='b',<2>,1:5]:\"foo\"> overlap with previous <ReplaceOp@[@2," +
				"2:2='c',<3>,1:2]..[@4,4:4='c',<3>,1:4]:\"xyz\">");

		t = abc("abcccba");
		t.replace(2, 4, "xyz");
		t.replace(1, 3, "foo");
		assertOverlapError(t,
			"replace op boundaries of <ReplaceOp@[@1,1:1='b',<2>,1:1]..[@3,3:3='c',<3>,1:3]:\"foo\"> overlap with previous <ReplaceOp@[@2," +
				"2:2='c',<3>,1:2]..[@4,4:4='c',<3>,1:4]:\"xyz\">");

		t = abc("abcc");
		t.replace(0, 3, "bar");
		t.replace(1, 2, "foo");
		assertOverlapError(t,
			"replace op boundaries of <ReplaceOp@[@1,1:1='b',<2>,1:1]..[@2,2:2='c',<3>,1:2]:\"foo\"> overlap with previous <ReplaceOp@[@0," +
				"0:0='a',<1>,1:0]..[@3,3:3='c',<3>,1:3]:\"bar\">");
	}

	@Test
	public void testToStringStartStopRanges() throws Exception {
		TokenStreamRewriter t1 = rewriter(
			"lexer grammar T;\nID : 'a'..'z'+;\nINT : '0'..'9'+;\nSEMI : ';';\nMUL : '*';\nASSIGN : '=';\nWS : ' '+;\n",
			"x = 3 * 0;");
		t1.replace(4, 8, "0");
		assertEquals("x = 3 * 0;", t1.getTokenStream().getText());
		assertEquals("x = 0;", t1.getText());
		assertEquals("x = 0;", t1.getText(Interval.of(0, 9)));
		assertEquals("0", t1.getText(Interval.of(4, 8)));

		TokenStreamRewriter t2 = rewriter(
			"lexer grammar T;\nID : 'a'..'z'+;\nINT : '0'..'9'+;\nSEMI : ';';\nASSIGN : '=';\nPLUS : '+';\nMULT : '*';\nWS : ' '+;\n",
			"x = 3 * 0 + 2 * 0;");
		assertEquals("x = 3 * 0 + 2 * 0;", t2.getTokenStream().getText());
		t2.replace(4, 8, "0");
		assertEquals("x = 0 + 2 * 0;", t2.getText());
		assertEquals("x = 0 + 2 * 0;", t2.getText(Interval.of(0, 17)));
		assertEquals("0", t2.getText(Interval.of(4, 8)));
		assertEquals("x = 0", t2.getText(Interval.of(0, 8)));
		assertEquals("2 * 0", t2.getText(Interval.of(12, 16)));
		t2.insertAfter(17, "// comment");
		assertEquals("2 * 0;// comment", t2.getText(Interval.of(12, 18)));
		assertEquals("x = 0", t2.getText(Interval.of(0, 8)));
	}

	// Tests for https://github.com/antlr/antlr4/issues/550
	@Test
	public void testInsertBeforeAndAfterOrdering() throws Exception {
		TokenStreamRewriter t = abc("aa");
		t.insertBefore(0, "<b>");
		t.insertAfter(0, "</b>");
		t.insertBefore(1, "<b>");
		t.insertAfter(1, "</b>");
		assertEquals("<b>a</b><b>a</b>", t.getText());

		t = abc("aa");
		t.insertBefore(0, "<p>");
		t.insertBefore(0, "<b>");
		t.insertAfter(0, "</p>");
		t.insertAfter(0, "</b>");
		t.insertBefore(1, "<b>");
		t.insertAfter(1, "</b>");
		assertEquals("<b><p>a</p></b><b>a</b>", t.getText());

		t = abc("ab");
		t.insertBefore(0, "<p>");
		t.insertBefore(0, "<b>");
		t.insertBefore(0, "<div>");
		t.insertAfter(0, "</p>");
		t.insertAfter(0, "</b>");
		t.insertAfter(0, "</div>");
		t.insertBefore(1, "!");
		assertEquals("<div><b><p>a</p></b></div>!b", t.getText());
	}
}
