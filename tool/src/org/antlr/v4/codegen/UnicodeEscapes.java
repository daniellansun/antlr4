/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import java.util.Locale;

/**
 * Utility class to escape Unicode code points using various
 * languages' syntaxes.
 */
public enum UnicodeEscapes {
	;

	private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();

	/**
	 * Appends {@code codePoint} to {@code sb} as one or two Java {@code \\u} escapes.
	 * Supplementary code points are written as a surrogate pair.
	 *
	 * @param codePoint Unicode code point to escape
	 * @param sb buffer that receives the escape
	 */
	public static void appendJavaStyleEscapedCodePoint(int codePoint, StringBuilder sb) {
		if (Character.isSupplementaryCodePoint(codePoint)) {
			appendBmpEscape(highSurrogate(codePoint), sb);
			appendBmpEscape(lowSurrogate(codePoint), sb);
		}
		else if ((codePoint & ~0xFFFF) == 0) {
			appendBmpEscape(codePoint, sb);
		}
		else {
			sb.append("\\u").append(Integer.toHexString(codePoint).toUpperCase(Locale.ROOT));
		}
	}

	private static void appendBmpEscape(int value, StringBuilder sb) {
		sb.append("\\u")
			.append(UPPER_HEX[(value >>> 12) & 0xF])
			.append(UPPER_HEX[(value >>> 8) & 0xF])
			.append(UPPER_HEX[(value >>> 4) & 0xF])
			.append(UPPER_HEX[value & 0xF]);
	}

	private static char highSurrogate(int codePoint) {
		return (char) ((codePoint >>> 10)
			+ (Character.MIN_HIGH_SURROGATE - (Character.MIN_SUPPLEMENTARY_CODE_POINT >>> 10)));
	}

	/**
	 * Returns the low UTF-16 surrogate for a supplementary {@code codePoint}.
	 *
	 * @param codePoint supplementary code point
	 * @return low surrogate character
	 */
	public static char lowSurrogate(int codePoint) {
		return (char) ((codePoint & 0x3ff) + Character.MIN_LOW_SURROGATE);
	}
}
