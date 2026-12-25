/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Targeted edge-case tests for {@link EscapeSequenceParsing} and {@link CharSupport}.
 */
public class TestCovIter1ToolCoreMiscAndEscape {

	@Test
	public void testEscapeSequenceParsingEdgeBranchesAndResultEquals() {
		// Out-of-range Unicode extended escape (> 0x10FFFF) -> INVALID
		EscapeSequenceParsing.Result overMax = EscapeSequenceParsing.parseEscape("\\u{110000}", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, overMax.type);

		// Property escape missing '{' -> INVALID (line 137)
		EscapeSequenceParsing.Result missingBrace = EscapeSequenceParsing.parseEscape("\\pLetter", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, missingBrace.type);

		// Non-ASCII escaped char >= ANTLRLiteralEscapedCharValue.length -> INVALID (line 160)
		EscapeSequenceParsing.Result nonAsciiEsc = EscapeSequenceParsing.parseEscape("\\\u0100", 0);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, nonAsciiEsc.type);

		// Valid property escape & Result.equals across every differing field
		EscapeSequenceParsing.Result prop1 = EscapeSequenceParsing.parseEscape("\\p{Lu}", 0);
		EscapeSequenceParsing.Result prop2 = EscapeSequenceParsing.parseEscape("\\p{Ll}", 0);
		EscapeSequenceParsing.Result cp1 = EscapeSequenceParsing.parseEscape("\\u0041", 0);
		EscapeSequenceParsing.Result cp2 = EscapeSequenceParsing.parseEscape("\\u0042", 0);
		EscapeSequenceParsing.Result cp1Short = new EscapeSequenceParsing.Result(
			EscapeSequenceParsing.Result.Type.CODE_POINT, 'A', IntervalSet.EMPTY_SET, 2, 2);

		assertEquals(prop1, prop1);
		assertNotEquals(prop1, "notAResult");
		assertNotEquals(prop1, cp1);       // type differs
		assertNotEquals(cp1, cp2);         // codePoint differs
		assertNotEquals(prop1, prop2);     // propertyIntervalSet differs
		assertNotEquals(cp1, cp1Short);    // parseLength differs
	}

	@Test
	public void testCharSupportBackslashAndInvalidUnicodeEscapes() {
		// Backslash literal escaping (line 60)
		assertEquals("'\\\\'", CharSupport.getANTLRCharLiteralForChar('\\'));

		// Truncated / non-hex short and extended unicode escapes in getStringFromGrammarStringLiteral
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u12'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u123G'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u123g'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u{12G}'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u{12g}'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u{12'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u{}'"));
		assertEquals("A", CharSupport.getStringFromGrammarStringLiteral("'\\u0041'"));
		assertEquals("a", CharSupport.getStringFromGrammarStringLiteral("'\\u{61}'"));
		assertEquals("f", CharSupport.getStringFromGrammarStringLiteral("'\\u0066'"));
		assertEquals("F", CharSupport.getStringFromGrammarStringLiteral("'\\u0046'"));
	}
}
