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
	private final String newline;
	private final int lineWidth;

	private String[] indents = new String[16];
	private int indentDepth;
	private int[] anchors = new int[8];
	private int anchorSp = -1;

	private boolean atStartOfLine = true;
	private int charPosition;

	DirectJavaWriter(Writer out, int lineWidth) {
		this((Appendable) out, lineWidth);
	}

	DirectJavaWriter(Appendable out, int lineWidth) {
		this(out, System.lineSeparator(), lineWidth);
	}

	DirectJavaWriter(Appendable out, String newline, int lineWidth) {
		this.out = out;
		this.newline = newline;
		this.lineWidth = lineWidth;
	}

	DirectJavaWriter push(String indent) {
		if (indentDepth == indents.length) {
			indents = Arrays.copyOf(indents, indents.length << 1);
		}
		indents[indentDepth++] = indent;
		return this;
	}

	DirectJavaWriter pop() {
		if (indentDepth > 0) {
			indents[--indentDepth] = null;
		}
		return this;
	}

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

	boolean isAtStartOfLine() {
		return atStartOfLine;
	}

	void markMidLine() {
		atStartOfLine = false;
	}

	DirectJavaWriter anchor() {
		if (anchorSp + 1 == anchors.length) {
			anchors = Arrays.copyOf(anchors, anchors.length << 1);
		}
		anchors[++anchorSp] = charPosition;
		return this;
	}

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
	 */
	DirectJavaWriter indentExpr(String indent, String expr) throws IOException {
		if (expr != null && !expr.isEmpty()) {
			push(indent);
			w(expr);
			pop();
		}
		return this;
	}

	/** Writes an arbitrary (possibly multi-line) string. */
	DirectJavaWriter w(String str) throws IOException {
		if (str == null || str.isEmpty()) {
			return this;
		}
		final int sl = str.length();
		int segStart = 0;
		for (int i = 0; i < sl; i++) {
			char c = str.charAt(i);
			if (c == '\r' || c == '\n') {
				if (i > segStart) {
					if (atStartOfLine) {
						indent();
						atStartOfLine = false;
					}
					out.append(str, segStart, i);
					charPosition += i - segStart;
				}
				if (c == '\n') {
					out.append(newline);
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
			out.append(str, segStart, sl);
			charPosition += sl - segStart;
		}
		return this;
	}

	/** Writes a single-line string containing no {@code '\r'} or {@code '\n'}. */
	DirectJavaWriter s(String str) throws IOException {
		if (str == null || str.isEmpty()) {
			return this;
		}
		if (atStartOfLine) {
			indent();
			atStartOfLine = false;
		}
		out.append(str);
		charPosition += str.length();
		return this;
	}

	DirectJavaWriter c(char ch) throws IOException {
		if (ch == '\r') {
			return this;
		}
		if (ch == '\n') {
			out.append(newline);
			atStartOfLine = true;
			charPosition = 0;
			return this;
		}
		if (atStartOfLine) {
			indent();
			atStartOfLine = false;
		}
		out.append(ch);
		charPosition++;
		return this;
	}

	DirectJavaWriter i(int value) throws IOException {
		return s(Integer.toString(value));
	}

	DirectJavaWriter nl() throws IOException {
		out.append(newline);
		atStartOfLine = true;
		charPosition = 0;
		return this;
	}

	DirectJavaWriter ln(String singleLine) throws IOException {
		return s(singleLine).nl();
	}

	/** Mirrors {@code AutoIndentWriter.writeWrap(wrap)}. */
	DirectJavaWriter wrap(String wrap) throws IOException {
		if (lineWidth == -1 || wrap == null || atStartOfLine || charPosition < lineWidth) {
			return this;
		}
		for (int idx = 0, len = wrap.length(); idx < len; idx++) {
			char ch = wrap.charAt(idx);
			if (ch == '\r') {
				continue;
			}
			if (ch == '\n') {
				out.append(newline);
				charPosition = 0;
				indent();
			}
			else {
				out.append(ch);
				charPosition++;
			}
		}
		return this;
	}

	DirectJavaWriter wrapNl() throws IOException {
		if (lineWidth == -1 || atStartOfLine || charPosition < lineWidth) {
			return this;
		}
		out.append(newline);
		charPosition = 0;
		indent();
		return this;
	}

	private void indent() throws IOException {
		int n = 0;
		for (int idx = 0; idx < indentDepth; idx++) {
			String ind = indents[idx];
			if (ind != null && !ind.isEmpty()) {
				out.append(ind);
				n += ind.length();
			}
		}
		if (anchorSp >= 0) {
			int a = anchors[anchorSp];
			if (a > n) {
				int spaces = a - n;
				for (int k = 0; k < spaces; k++) {
					out.append(' ');
				}
				n += spaces;
			}
		}
		charPosition += n;
	}

	/** Mirrors {@code JavaTarget.JavaStringRenderer} {@code format="java-escape"}. */
	static String escapeJava(String s) {
		if (s == null) {
			return "";
		}
		return s.indexOf("\\u") >= 0 ? s.replace("\\u", "\\u005Cu") : s;
	}

	/** Mirrors ST4 {@code StringRenderer} {@code format="cap"}. */
	static String capitalize(String s) {
		if (s == null || s.isEmpty()) {
			return "";
		}
		char first = s.charAt(0);
		char upper = Character.toUpperCase(first);
		return upper == first ? s : (upper + s.substring(1));
	}
}
