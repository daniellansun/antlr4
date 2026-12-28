/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.stringtemplate.v4.AutoIndentWriter;
import org.stringtemplate.v4.ST;

import java.io.IOException;
import java.io.Writer;

/**
 * Slice-writing {@link AutoIndentWriter} subclass that emits contiguous
 * newline-free substrings in a single {@link Writer#write(String, int, int)}
 * call rather than per-character {@link Writer#write(int)} calls, preserving
 * exact ST4 {@code charPosition}/{@code charIndex}/indentation semantics.
 *
 * <p>Declared {@code public} with a {@code public} {@link Writer} constructor
 * because StringTemplate 4 reflectively instantiates the active
 * {@link org.stringtemplate.v4.STWriter} class via
 * {@code getConstructor(Writer.class)} when rendering nested sub-expressions.</p>
 *
 * @since 4.13.2.24
 */
public final class FastAutoIndentWriter extends AutoIndentWriter {

	private static final int DEFAULT_RENDER_CAPACITY = 16384;

	/**
	 * Pre-renders {@code code} into an unsynchronized {@link StringBuilder}
	 * using {@link FastAutoIndentWriter} with {@code lineWidth}.
	 *
	 * <p>Hosted here (rather than inline in {@link CodeGenerator}) so
	 * {@link CodeGenerator}'s verifier descriptor remains exact
	 * {@code (Lorg/stringtemplate/v4/ST;I)Ljava/lang/String;} and never loads
	 * {@code FastAutoIndentWriter} or {@code StringBuilderWriter} during
	 * default Cold Tool execution under JVMS §4.10.1.2.</p>
	 *
	 * @param code template to render
	 * @param lineWidth effective ST4 line-wrapping width
	 * @return rendered template content
	 * @throws IOException if template rendering throws an I/O error
	 */
	static String render(ST code, int lineWidth) throws IOException {
		StringBuilder sb = new StringBuilder(DEFAULT_RENDER_CAPACITY);
		try (StringBuilderWriter out = new StringBuilderWriter(sb)) {
			FastAutoIndentWriter wr = new FastAutoIndentWriter(out);
			wr.setLineWidth(lineWidth);
			code.write(wr);
		}
		return sb.toString();
	}

	/**
	 * Constructs a slice-writing {@link AutoIndentWriter} using the platform
	 * default line separator.
	 *
	 * @param out the underlying character destination
	 * @since 4.13.2.24
	 */
	public FastAutoIndentWriter(Writer out) {
		super(out);
	}

	/**
	 * Constructs a slice-writing {@link AutoIndentWriter} with an explicit line
	 * separator.
	 *
	 * @param out the underlying character destination
	 * @param newline line separator written on each {@code '\n'}
	 * @since 4.13.2.24
	 */
	public FastAutoIndentWriter(Writer out, String newline) {
		super(out, newline);
	}

	@Override
	public int write(String str) throws IOException {
		int n = 0;
		final int nll = newline.length();
		final int sl = str.length();
		int segStart = 0;
		for (int i = 0; i < sl; i++) {
			char c = str.charAt(i);
			if (c == '\r' || c == '\n') {
				if (i > segStart) {
					if (atStartOfLine) {
						n += indent();
						atStartOfLine = false;
					}
					int len = i - segStart;
					out.write(str, segStart, len);
					n += len;
					charPosition += len;
					charIndex += len;
				}
				if (c == '\n') {
					atStartOfLine = true;
					charPosition = -nll;
					out.write(newline);
					n += nll;
					charIndex += nll;
					charPosition += n;
				}
				segStart = i + 1;
			}
		}
		if (sl > segStart) {
			if (atStartOfLine) {
				n += indent();
				atStartOfLine = false;
			}
			int len = sl - segStart;
			out.write(str, segStart, len);
			n += len;
			charPosition += len;
			charIndex += len;
		}
		return n;
	}

	/** Unsynchronized {@link Writer} backed by a {@link StringBuilder}. */
	private static final class StringBuilderWriter extends Writer {
		private final StringBuilder sb;

		StringBuilderWriter(StringBuilder sb) {
			this.sb = sb;
		}

		@Override
		public void write(int c) {
			sb.append((char) c);
		}

		@Override
		public void write(char[] cbuf, int off, int len) {
			sb.append(cbuf, off, len);
		}

		@Override
		public void write(String str) {
			sb.append(str);
		}

		@Override
		public void write(String str, int off, int len) {
			sb.append(str, off, off + len);
		}

		@Override
		public void flush() {
			// No-op for in-memory StringBuilder destination.
		}

		@Override
		public void close() {
			// No-op for in-memory StringBuilder destination.
		}
	}
}
