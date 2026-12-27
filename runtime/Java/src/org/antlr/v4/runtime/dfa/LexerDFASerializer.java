/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * {@link DFASerializer} that labels lexer edges with quoted code points.
 */
public class LexerDFASerializer extends DFASerializer {
	/**
	 * Creates a serializer for a lexer {@code dfa}.
	 *
	 * <p>The vocabulary is {@link VocabularyImpl#EMPTY_VOCABULARY}. Edge
	 * labels come from {@link #getEdgeLabel(int)}, not from token names.</p>
	 *
	 * @param dfa lexer DFA to dump; not {@code null}
	 */
	public LexerDFASerializer(@NotNull DFA dfa) {
		super(dfa, VocabularyImpl.EMPTY_VOCABULARY);
	}

	/**
	 * Returns the lexer edge label for code point {@code i}, wrapped in
	 * single quotes.
	 *
	 * @param i code point on the edge
	 * @return a one-character Java literal for {@code i}
	 */
	@Override
	@NotNull
	protected String getEdgeLabel(int i) {
		return new StringBuilder("'")
				.appendCodePoint(i)
				.append("'")
				.toString();
	}
}
