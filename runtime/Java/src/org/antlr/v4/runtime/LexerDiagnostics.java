/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Locale;

/**
 * Opt-in cold diagnostic formatters for {@link Lexer} errors and source-line
 * carets (zero happy-path cost; leaves default {@link Lexer#notifyListeners}
 * and {@link Lexer#getErrorDisplay} output unchanged).
 *
 * <p>Unlike {@link Lexer#getErrorDisplay(int)}, all formatting helpers in this
 * class operate on full Unicode code points (preserving supplementary-plane
 * characters {@code U+10000..U+10FFFF} without {@code (char)} truncation) and
 * escape ISO control characters as {@code &#92;uXXXX}.</p>
 *
 * @since 4.13.2.24
 */
public final class LexerDiagnostics {

	private LexerDiagnostics() {
	}

	/**
	 * Formats an enhanced lexer error message for {@code e}, including the
	 * active non-default lexer mode name, any matched prefix before the
	 * offending character, and full Unicode/control-character escaping.
	 *
	 * @param lexer the active lexer instance
	 * @param e the {@link LexerNoViableAltException} to format
	 * @return a human-readable diagnostic message
	 */
	@NotNull
	public static String formatLexerError(@NotNull Lexer lexer, @NotNull LexerNoViableAltException e) {
		StringBuilder sb = new StringBuilder(64);
		String modeName = resolveNonDefaultModeName(lexer);
		if (modeName != null) {
			sb.append("[mode ").append(modeName).append("] ");
		}
		sb.append("token recognition error at: ");
		CharStream input = e.getInputStream();
		int startIdx = e.getStartIndex();
		int curIdx = input != null ? input.index() : startIdx;
		if (input == null || startIdx < 0) {
			sb.append("<unknown input>");
			return sb.toString();
		}
		if (curIdx > startIdx) {
			String prefix = input.getText(Interval.of(startIdx, curIdx - 1));
			sb.append('\'').append(escapeText(prefix)).append("' before ");
		}
		int offending = input.LA(1);
		if (offending == IntStream.EOF) {
			sb.append("<EOF>");
		}
		else {
			sb.append('\'').append(escapeCodePoint(offending)).append('\'');
		}
		return sb.toString();
	}

	@Nullable
	private static String resolveNonDefaultModeName(@NotNull Lexer lexer) {
		int mode = lexer._mode;
		if (mode == Lexer.DEFAULT_MODE) {
			return null;
		}
		String[] modeNames = lexer.getModeNames();
		if (modeNames != null && mode >= 0 && mode < modeNames.length && modeNames[mode] != null) {
			return modeNames[mode];
		}
		return "#" + mode;
	}

	/**
	 * Escapes a single Unicode code point (or {@link IntStream#EOF}) for
	 * diagnostic display without truncating supplementary-plane code points.
	 *
	 * @param codePoint the Unicode code point or {@link IntStream#EOF}
	 * @return the escaped diagnostic representation
	 */
	@NotNull
	public static String escapeCodePoint(int codePoint) {
		switch (codePoint) {
		case IntStream.EOF:
			return "<EOF>";
		case '\n':
			return "\\n";
		case '\r':
			return "\\r";
		case '\t':
			return "\\t";
		case '\b':
			return "\\b";
		case '\f':
			return "\\f";
		default:
			if (codePoint < 0 || !Character.isValidCodePoint(codePoint)) {
				return "\\uFFFD";
			}
			if (Character.isISOControl(codePoint)) {
				return String.format(Locale.ROOT, "\\u%04X", codePoint);
			}
			return new String(Character.toChars(codePoint));
		}
	}

	/**
	 * Escapes all Unicode code points in {@code text} using
	 * {@link #escapeCodePoint(int)}.
	 *
	 * @param text the text to escape
	 * @return the escaped diagnostic string
	 */
	@NotNull
	public static String escapeText(@NotNull String text) {
		StringBuilder sb = new StringBuilder(text.length());
		for (int i = 0, n = text.length(); i < n; ) {
			int cp = text.codePointAt(i);
			sb.append(escapeCodePoint(cp));
			i += Character.charCount(cp);
		}
		return sb.toString();
	}

	/**
	 * Extracts the source line containing {@code charIndex} from {@code input}
	 * without prebuilding any line-offset table ({@code 0 B} steady-state cost).
	 *
	 * @param input the buffered character stream ({@link CodePointCharStream} or {@link ANTLRInputStream})
	 * @param charIndex zero-based character index (clamped at EOF)
	 * @return the line text without line terminators, or {@code null} if {@code input} is unsupported or {@code charIndex < 0}
	 */
	@Nullable
	public static String getSourceLine(@Nullable CharStream input, int charIndex) {
		return ParserDiagnostics.getSourceLine(input, charIndex);
	}

	/**
	 * Formats the source line containing {@code charIndex} followed by a second
	 * line pointing a {@code '^'} caret at {@code charIndex}, expanding tabs to
	 * {@code tabSize} columns.
	 *
	 * @param input the buffered character stream
	 * @param charIndex zero-based character index (clamped at EOF)
	 * @param tabSize tab stop width (defaults to {@code 4} if {@code <= 0})
	 * @return two-line source + caret display, or {@code null} if {@code input} is unsupported or {@code charIndex < 0}
	 */
	@Nullable
	public static String formatSourceCaret(@Nullable CharStream input, int charIndex, int tabSize) {
		return ParserDiagnostics.formatSourceCaret(input, charIndex, tabSize);
	}
}
