/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.stringtemplate.v4.AutoIndentWriter;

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
}
