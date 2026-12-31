/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private exact maximal-munch lookahead tracker ({@code L-1}) driving a
 * {@link Lexer} over a non-{@code CodePointCharStream} wrapper so every
 * {@code LA(i)} / {@code consume()} probe (including rollbacks, {@code skip},
 * {@code more}, error recovery, and trailing {@code skip} before {@code EOF})
 * updates {@code maxCharInspected} with zero edits to default {@code FlatLexerTable}.
 */
final class IncrementalLexerWalker {

	private IncrementalLexerWalker() {
	}

	/**
	 * Lightweight {@link CharStream} wrapper recording the exact maximum
	 * code-point index inspected during each {@link Lexer#nextToken()} call.
	 */
	static final class TrackingCharStream implements CharStream {
		private final CharStream delegate;
		private int maxInspected;

		TrackingCharStream(@NotNull CharStream delegate) {
			this.delegate = delegate;
			this.maxInspected = delegate.index();
		}

		void resetTracker(int startPos) {
			this.maxInspected = startPos;
		}

		int getMaxInspected() {
			return maxInspected;
		}

		@Override
		public String getText(Interval interval) {
			return delegate.getText(interval);
		}

		@Override
		public void consume() {
			int cur = delegate.index();
			if (cur > maxInspected) {
				maxInspected = cur;
			}
			delegate.consume();
		}

		@Override
		public int LA(int i) {
			if (i > 0) {
				int probe = delegate.index() + i - 1;
				if (probe > maxInspected) {
					maxInspected = probe;
				}
			}
			return delegate.LA(i);
		}

		@Override
		public int mark() {
			return delegate.mark();
		}

		@Override
		public void release(int marker) {
			delegate.release(marker);
		}

		@Override
		public int index() {
			return delegate.index();
		}

		@Override
		public void seek(int index) {
			delegate.seek(index);
		}

		@Override
		public int size() {
			return delegate.size();
		}

		@Override
		public String getSourceName() {
			return delegate.getSourceName();
		}
	}

	/**
	 * Reads one token from {@code lexer} starting from {@code tracking.index()}
	 * and records {@code [lexReadStart, lexReadEnd]} into {@code outRange[0..1]}.
	 *
	 * @param lexer active lexer bound to {@code tracking}
	 * @param tracking tracking char stream wrapper
	 * @param outRange 2-element output array receiving {@code [lexReadStart, lexReadEnd]}
	 * @return emitted token (never null)
	 */
	@NotNull
	static Token nextTrackedToken(@NotNull Lexer lexer,
								  @NotNull TrackingCharStream tracking,
								  @NotNull int[] outRange)
	{
		int readStart = tracking.index();
		tracking.resetTracker(readStart);
		Token tok = lexer.nextToken();
		int readEnd = tracking.getMaxInspected();
		if (tok.getStopIndex() > readEnd) {
			readEnd = tok.getStopIndex();
		}
		if (tracking.index() > readEnd) {
			readEnd = tracking.index();
		}
		outRange[0] = readStart;
		outRange[1] = readEnd;
		return tok;
	}
}
