/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;

/**
 * Top-level test lexer in {@code org.antlr.v4.runtime.atn} used by
 * {@link TestF12PredicateCseAndMixedTree} to exercise same-package
 * {@code Class.forName} lexer-class resolution and {@code static channelNames}
 * channel verification.
 */
public class F12TopLevelTestLexer extends Lexer {
	public static final int A = 1;
	public static final int B = 2;
	public static final int COMMENTS = 2;
	public static final int NOT_A_CHANNEL = 9;
	public static String[] channelNames = { "DEFAULT_TOKEN_CHANNEL", "HIDDEN", "COMMENTS" };

	public F12TopLevelTestLexer(CharStream input) {
		super(input);
	}

	@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
	@Override public String getGrammarFileName() { return "F12TopLevelTestLexer.g4"; }
	@Override public ATN getATN() { return new ATN(ATNType.LEXER, 2); }
	@Override public String[] getChannelNames() { return channelNames; }
}
