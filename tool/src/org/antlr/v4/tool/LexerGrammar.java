/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.tool.ast.GrammarRootAST;

/** Grammar representation specialized for ANTLR 4 lexical specifications and modes. */
public class LexerGrammar extends Grammar {
	/**
	 * Default mode name of this lexer grammar.
	 */
	public static final String DEFAULT_MODE_NAME = "DEFAULT_MODE";

	/** The grammar from which this lexer grammar was derived (if implicit) */
    public Grammar implicitLexerOwner;

	/** DEFAULT_MODE rules are added first due to grammar syntax order */
	public MultiMap<String, Rule> modes;

	/**
	 * Creates a lexer grammar from {@code tool}, {@code ast}.
	 *
	 * @param tool tool that owns this run
	 * @param ast grammar AST to convert or walk
	 */
	public LexerGrammar(Tool tool, GrammarRootAST ast) {
		super(tool, ast);
	}

	/**
	 * Creates a lexer grammar from {@code grammarText}.
	 *
	 * @param grammarText the grammar text
	 * @throws RecognitionException when the grammar parser reports a recognition failure
	 */
	public LexerGrammar(String grammarText) throws RecognitionException {
		super(grammarText);
	}

	/**
	 * Creates a lexer grammar from {@code grammarText}, {@code listener}.
	 *
	 * @param grammarText the grammar text
	 * @param listener the listener
	 * @throws RecognitionException when the grammar parser reports a recognition failure
	 */
	public LexerGrammar(String grammarText, ANTLRToolListener listener) throws RecognitionException {
		super(grammarText, listener);
	}

	/**
	 * Creates a lexer grammar from {@code fileName}, {@code grammarText}, {@code listener}.
	 *
	 * @param fileName path of the file to read or write
	 * @param grammarText the grammar text
	 * @param listener the listener
	 * @throws RecognitionException when the grammar parser reports a recognition failure
	 */
	public LexerGrammar(String fileName, String grammarText, ANTLRToolListener listener) throws RecognitionException {
		super(fileName, grammarText, listener);
	}

	/**
	 * Defines {@code r} and files it under its lexer mode.
	 *
	 * @param r rule to define
	 * @return {@code true} when {@code r} was newly defined
	 */
	@Override
	public boolean defineRule(Rule r) {
		if (!super.defineRule(r)) {
			return false;
		}

		if ( modes==null ) modes = new MultiMap<String, Rule>();
		modes.map(r.mode, r);
		return true;
	}

	/**
	 * Removes {@code r} from its lexer mode after the superclass drops it.
	 *
	 * @param r rule to remove
	 * @return {@code true} when {@code r} was removed
	 */
	@Override
	public boolean undefineRule(Rule r) {
		if (!super.undefineRule(r)) {
			return false;
		}

		boolean removed = modes.get(r.mode).remove(r);
		assert removed;
		return true;
	}
}
