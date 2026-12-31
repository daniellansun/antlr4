/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;

/**
 * Lightweight fluent auto-indenting, line-wrapping, anchor-aligning character
 * writer mirroring StringTemplate 4's {@link FastAutoIndentWriter} /
 * {@code AutoIndentWriter} without loading any {@code org.stringtemplate.v4.*}
 * classes.
 */
final class DirectJavaWriter {
	private final Appendable out;
	private final StringBuilder sb;
	private final String newline;
	private final int lineWidth;

	private String[] indents = new String[16];
	private int indentDepth;
	private int[] anchors = new int[8];
	private int anchorSp = -1;

	private boolean atStartOfLine = true;
	private int charPosition;

	/**
	 * Writes to {@code out} using the platform line separator.
	 *
	 * @param out character sink
	 * @param lineWidth wrap width, or {@code -1} to disable wrapping
	 */
	DirectJavaWriter(Writer out, int lineWidth) {
		this((Appendable) out, lineWidth);
	}

	/**
	 * Writes to {@code out} using the platform line separator.
	 *
	 * @param out character sink
	 * @param lineWidth wrap width, or {@code -1} to disable wrapping
	 */
	DirectJavaWriter(Appendable out, int lineWidth) {
		this(out, System.lineSeparator(), lineWidth);
	}

	/**
	 * Writes to {@code out} using {@code newline}.
	 *
	 * @param out character sink
	 * @param newline line separator
	 * @param lineWidth wrap width, or {@code -1} to disable wrapping
	 */
	DirectJavaWriter(Appendable out, String newline, int lineWidth) {
		this.out = out;
		this.sb = (out instanceof StringBuilder) ? (StringBuilder) out : null;
		this.newline = newline;
		this.lineWidth = lineWidth;
	}

	/**
	 * Pushes an indent string.
	 *
	 * @param indent indent to add
	 * @return this writer
	 */
	DirectJavaWriter push(String indent) {
		if (indentDepth == indents.length) {
			indents = Arrays.copyOf(indents, indents.length << 1);
		}
		indents[indentDepth++] = indent;
		return this;
	}

	/**
	 * Pops one indent level.
	 *
	 * @return this writer
	 */
	DirectJavaWriter pop() {
		if (indentDepth > 0) {
			indents[--indentDepth] = null;
		}
		return this;
	}

	/**
	 * Returns the concatenation of the active indent strings.
	 *
	 * @return current indent, or an empty string
	 */
	String currentIndent() {
		if (indentDepth == 0) {
			return "";
		}
		if (indentDepth == 1) {
			return indents[0] != null ? indents[0] : "";
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < indentDepth; i++) {
			if (indents[i] != null) {
				sb.append(indents[i]);
			}
		}
		return sb.toString();
	}

	/**
	 * Returns whether the next character starts a line.
	 *
	 * @return {@code true} at the start of a line
	 */
	boolean isAtStartOfLine() {
		return atStartOfLine;
	}

	/**
	 * Records that the next character is not at the start of a line.
	 */
	void markMidLine() {
		atStartOfLine = false;
	}

	/**
	 * Saves the current column for a later relative wrap.
	 *
	 * @return this writer
	 */
	DirectJavaWriter anchor() {
		if (anchorSp + 1 == anchors.length) {
			anchors = Arrays.copyOf(anchors, anchors.length << 1);
		}
		anchors[++anchorSp] = charPosition;
		return this;
	}

	/**
	 * Discards the most recent column anchor.
	 *
	 * @return this writer
	 */
	DirectJavaWriter unanchor() {
		if (anchorSp >= 0) {
			anchorSp--;
		}
		return this;
	}

	/**
	 * Mirrors ST4's {@code \t<expr>} indent-before-expression instruction:
	 * when {@code expr} is non-empty, writes {@code indent} + {@code expr};
	 * when {@code expr} is empty/null, emits nothing so the indent is not
	 * flushed onto the following token.
	 *
	 * @param indent indent pushed around {@code expr}
	 * @param expr expression text, or {@code null}
	 * @return this writer
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter indentExpr(String indent, String expr) throws IOException {
		if (expr != null && !expr.isEmpty()) {
			push(indent);
			w(expr);
			pop();
		}
		return this;
	}

	/**
	 * Writes an arbitrary (possibly multi-line) string.
	 *
	 * @param str text to write, or {@code null}
	 * @return this writer
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter w(String str) throws IOException {
		if (str == null || str.isEmpty()) {
			return this;
		}
		final int sl = str.length();
		final StringBuilder b = this.sb;
		int segStart = 0;
		for (int i = 0; i < sl; i++) {
			char c = str.charAt(i);
			if (c == '\r' || c == '\n') {
				if (i > segStart) {
					if (atStartOfLine) {
						indent();
						atStartOfLine = false;
					}
					if (b != null) { b.append(str, segStart, i); } else { out.append(str, segStart, i); }
					charPosition += i - segStart;
				}
				if (c == '\n') {
					if (b != null) { b.append(newline); } else { out.append(newline); }
					atStartOfLine = true;
					charPosition = 0;
				}
				segStart = i + 1;
			}
		}
		if (sl > segStart) {
			if (atStartOfLine) {
				indent();
				atStartOfLine = false;
			}
			if (b != null) { b.append(str, segStart, sl); } else { out.append(str, segStart, sl); }
			charPosition += sl - segStart;
		}
		return this;
	}

	/**
	 * Writes a single-line string containing no {@code '\r'} or {@code '\n'}.
	 *
	 * @param str text to write, or {@code null}
	 * @return this writer
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter s(String str) throws IOException {
		if (str == null || str.isEmpty()) {
			return this;
		}
		if (atStartOfLine) {
			indent();
			atStartOfLine = false;
		}
		if (sb != null) {
			sb.append(str);
		}
		else {
			out.append(str);
		}
		charPosition += str.length();
		return this;
	}

	/**
	 * Writes one character. A carriage return is ignored and a newline uses the configured separator.
	 *
	 * @param ch character to write
	 * @return this writer
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter c(char ch) throws IOException {
		if (ch == '\r') {
			return this;
		}
		if (ch == '\n') {
			if (sb != null) { sb.append(newline); } else { out.append(newline); }
			atStartOfLine = true;
			charPosition = 0;
			return this;
		}
		if (atStartOfLine) {
			indent();
			atStartOfLine = false;
		}
		if (sb != null) { sb.append(ch); } else { out.append(ch); }
		charPosition++;
		return this;
	}

	/**
	 * Writes the decimal form of {@code value}.
	 *
	 * @param value integer to write
	 * @return this writer
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter i(int value) throws IOException {
		if (sb != null) {
			if (atStartOfLine) {
				indent();
				atStartOfLine = false;
			}
			int before = sb.length();
			sb.append(value);
			charPosition += sb.length() - before;
			return this;
		}
		return s(Integer.toString(value));
	}

	/**
	 * Writes the configured line separator and marks the next character as starting a line.
	 *
	 * @return this writer
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter nl() throws IOException {
		if (sb != null) { sb.append(newline); } else { out.append(newline); }
		atStartOfLine = true;
		charPosition = 0;
		return this;
	}

	/**
	 * Writes {@code singleLine} and a newline.
	 *
	 * @param singleLine text that contains no line break
	 * @return this writer
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter ln(String singleLine) throws IOException {
		return s(singleLine).nl();
	}

	/**
	 * Mirrors {@code AutoIndentWriter.writeWrap(wrap)}.
	 *
	 * @param wrap text written when the line should wrap
	 * @return this writer
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter wrap(String wrap) throws IOException {
		if (lineWidth == -1 || wrap == null || atStartOfLine || charPosition < lineWidth) {
			return this;
		}
		final StringBuilder b = this.sb;
		for (int idx = 0, len = wrap.length(); idx < len; idx++) {
			char ch = wrap.charAt(idx);
			if (ch == '\r') {
				continue;
			}
			if (ch == '\n') {
				if (b != null) { b.append(newline); } else { out.append(newline); }
				charPosition = 0;
				indent();
			}
			else {
				if (b != null) { b.append(ch); } else { out.append(ch); }
				charPosition++;
			}
		}
		return this;
	}

	/**
	 * Starts a new indented line when the current column is past the line width.
	 *
	 * @return this writer
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	DirectJavaWriter wrapNl() throws IOException {
		if (lineWidth == -1 || atStartOfLine || charPosition < lineWidth) {
			return this;
		}
		if (sb != null) { sb.append(newline); } else { out.append(newline); }
		charPosition = 0;
		indent();
		return this;
	}

	private void indent() throws IOException {
		int n = 0;
		final StringBuilder b = this.sb;
		for (int idx = 0; idx < indentDepth; idx++) {
			String ind = indents[idx];
			if (ind != null && !ind.isEmpty()) {
				if (b != null) { b.append(ind); } else { out.append(ind); }
				n += ind.length();
			}
		}
		if (anchorSp >= 0) {
			int a = anchors[anchorSp];
			if (a > n) {
				int spaces = a - n;
				for (int k = 0; k < spaces; k++) {
					if (b != null) { b.append(' '); } else { out.append(' '); }
				}
				n += spaces;
			}
		}
		charPosition += n;
	}

	/**
	 * Mirrors {@code JavaTarget.JavaStringRenderer} {@code format="java-escape"}.
	 *
	 * @param s text to escape, or {@code null}
	 * @return escaped text, or an empty string when {@code s} is {@code null}
	 */
	static String escapeJava(String s) {
		if (s == null) {
			return "";
		}
		return s.indexOf("\\u") >= 0 ? s.replace("\\u", "\\u005Cu") : s;
	}

	/**
	 * Mirrors ST4 {@code StringRenderer} {@code format="cap"}.
	 *
	 * @param s text to capitalize, or {@code null}
	 * @return text with an upper-case first character, or an empty string when {@code s} is empty
	 */
	static String capitalize(String s) {
		if (s == null || s.isEmpty()) {
			return "";
		}
		char first = s.charAt(0);
		char upper = Character.toUpperCase(first);
		return upper == first ? s : (upper + s.substring(1));
	}
}
