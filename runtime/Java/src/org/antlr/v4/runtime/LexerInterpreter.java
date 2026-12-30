/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Collection;

/**
 * A lexer that runs a supplied lexer ATN instead of generated lexer methods.
 */
public class LexerInterpreter extends Lexer {
	/**
	 * Grammar file name returned by {@link #getGrammarFileName()}.
	 */
	protected final String grammarFileName;

	/**
	 * Lexer ATN returned by {@link #getATN()}.
	 */
	protected final ATN atn;

	/**
	 * Display names copied from the vocabulary, one slot per token type.
	 *
	 * @deprecated Use {@link #getVocabulary()} instead.
	 */
	@Deprecated
	protected final String[] tokenNames;

	/**
	 * Rule names returned by {@link #getRuleNames()}.
	 */
	protected final String[] ruleNames;

	/**
	 * Channel names returned by {@link #getChannelNames()}, or {@code null}
	 * when the constructor was not given channel names.
	 */
	protected final String[] channelNames;

	/**
	 * Mode names returned by {@link #getModeNames()}.
	 */
	protected final String[] modeNames;
	@NotNull
	private final Vocabulary vocabulary;


	/**
	 * Creates an interpreter from token display names.
	 *
	 * @param grammarFileName grammar file name stored by this interpreter
	 * @param tokenNames token names passed to {@link VocabularyImpl#fromTokenNames}
	 * @param ruleNames lexer rule names
	 * @param modeNames lexer mode names
	 * @param atn lexer ATN
	 * @param input character input
	 * @throws IllegalArgumentException when {@code atn} is not a lexer ATN
	 * @deprecated Use {@link #LexerInterpreter(String, Vocabulary, Collection, Collection, Collection, ATN, CharStream)}.
	 */
	@Deprecated
	public LexerInterpreter(String grammarFileName, Collection<String> tokenNames, Collection<String> ruleNames, Collection<String> modeNames, ATN atn, CharStream input) {
		this(grammarFileName, VocabularyImpl.fromTokenNames(tokenNames.toArray(new String[0])), ruleNames, null, modeNames, atn, input);
	}

	/**
	 * Creates an interpreter with no channel names.
	 *
	 * @param grammarFileName grammar file name stored by this interpreter
	 * @param vocabulary token vocabulary
	 * @param ruleNames lexer rule names
	 * @param modeNames lexer mode names
	 * @param atn lexer ATN
	 * @param input character input
	 * @throws IllegalArgumentException when {@code atn} is not a lexer ATN
	 * @deprecated Use {@link #LexerInterpreter(String, Vocabulary, Collection, Collection, Collection, ATN, CharStream)}.
	 */
	@Deprecated
	public LexerInterpreter(String grammarFileName, @NotNull Vocabulary vocabulary, Collection<String> ruleNames, Collection<String> modeNames, ATN atn, CharStream input) {
		this(grammarFileName, vocabulary, ruleNames, null, modeNames, atn, input);
	}

	/**
	 * Creates an interpreter for {@code atn} and {@code input}.
	 *
	 * @param grammarFileName grammar file name stored by this interpreter
	 * @param vocabulary token vocabulary
	 * @param ruleNames lexer rule names
	 * @param channelNames channel names, or {@code null}
	 * @param modeNames lexer mode names
	 * @param atn lexer ATN
	 * @param input character input
	 * @throws IllegalArgumentException when {@code atn} is not a lexer ATN
	 */
	public LexerInterpreter(String grammarFileName, @NotNull Vocabulary vocabulary, Collection<String> ruleNames, @Nullable Collection<String> channelNames, Collection<String> modeNames, ATN atn, CharStream input) {
		super(input);

		if (atn.grammarType != ATNType.LEXER) {
			throw new IllegalArgumentException("The ATN must be a lexer ATN.");
		}

		this.grammarFileName = grammarFileName;
		this.atn = atn;
		this.tokenNames = buildLegacyTokenNames(atn, vocabulary);

		this.ruleNames = ruleNames.toArray(new String[0]);
		this.channelNames = channelNames != null ? channelNames.toArray(new String[0]) : null;
		this.modeNames = modeNames.toArray(new String[0]);
		this.vocabulary = vocabulary;
		this._interp = new LexerATNSimulator(this,atn);
	}

	static String[] buildLegacyTokenNames(@NotNull ATN atn, @NotNull Vocabulary vocabulary) {
		int tokenNameCount;
		if (atn.maxTokenType <= 0) {
			tokenNameCount = 0;
		}
		else if (atn.maxTokenType <= 0xFFFF) {
			tokenNameCount = atn.maxTokenType;
		}
		else {
			int vocabBound = Math.min(Math.max(0, vocabulary.getMaxTokenType()), (1 << 20) - 1) + 1;
			tokenNameCount = Math.min(atn.maxTokenType, vocabBound);
		}
		String[] names = new String[tokenNameCount];
		for (int i = 0; i < names.length; i++) {
			names[i] = vocabulary.getDisplayName(i);
		}
		return names;
	}

	/**
	 * Returns {@link #atn}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the lexer ATN
	 */
	@Override
	public ATN getATN() {
		return atn;
	}

	/**
	 * Returns {@link #grammarFileName}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the grammar file name
	 */
	@Override
	public String getGrammarFileName() {
		return grammarFileName;
	}

	/**
	 * Returns {@link #tokenNames}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the token display names
	 * @deprecated Use {@link #getVocabulary()} instead.
	 */
	@Override
	@Deprecated
	public String[] getTokenNames() {
		return tokenNames;
	}

	/**
	 * Returns {@link #ruleNames}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the lexer rule names
	 */
	@Override
	public String[] getRuleNames() {
		return ruleNames;
	}

	/**
	 * Returns {@link #channelNames}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the channel names, or {@code null} when none were supplied
	 */
	@Override
	public String[] getChannelNames() {
		return channelNames;
	}

	/**
	 * Returns {@link #modeNames}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the mode names
	 */
	@Override
	public String[] getModeNames() {
		return modeNames;
	}

	/**
	 * Returns the vocabulary passed to the constructor, or the superclass
	 * vocabulary when that field is {@code null}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the token vocabulary
	 */
	@Override
	public Vocabulary getVocabulary() {
		if (vocabulary != null) {
			return vocabulary;
		}

		return super.getVocabulary();
	}
}
