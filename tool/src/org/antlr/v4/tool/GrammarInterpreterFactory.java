/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.msll.MSLLParserInterpreter;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Package-private collaborator extracted from {@link Grammar} to construct
 * lexer, parser, grammar-parser, and MSLL interpreters backed by a
 * round-tripped deserialized ATN.
 */
final class GrammarInterpreterFactory {
	private GrammarInterpreterFactory() {
	}

	private static ATN deserializedInterpreterATN(Grammar g) {
		char[] serializedAtn = ATNSerializer.getSerializedAsChars(g.atn, Arrays.asList(g.getRuleNames()));
		return new ATNDeserializer().deserialize(serializedAtn);
	}

	/**
	 * Creates lexer interpreter.
	 *
	 * @param g grammar being processed
	 * @param input character or token stream to parse
	 * @return the resulting {@code LexerInterpreter}
	 */
	static LexerInterpreter createLexerInterpreter(Grammar g, CharStream input) {
		if (g.isParser()) {
			throw new IllegalStateException("A lexer interpreter can only be created for a lexer or combined grammar.");
		}
		if (g.isCombined()) {
			if (g.implicitLexer == null) {
				throw new IllegalStateException("A lexer interpreter can only be created for a lexer or combined grammar.");
			}
			return createLexerInterpreter(g.implicitLexer, input);
		}
		if (g.atn == null) {
			throw new IllegalStateException("The grammar has no ATN.");
		}

		ATN deserialized = deserializedInterpreterATN(g);
		List<String> allChannels = g.getInterpreterChannelNames();
		Collection<String> modeNames = Collections.emptyList();
		if (g instanceof LexerGrammar && ((LexerGrammar) g).modes != null) {
			modeNames = ((LexerGrammar) g).modes.keySet();
		}
		return new LexerInterpreter(
			g.fileName, g.getVocabulary(), Arrays.asList(g.getRuleNames()), allChannels, modeNames, deserialized, input);
	}

	/**
	 * Creates grammar parser interpreter.
	 *
	 * @param g grammar being processed
	 * @param tokenStream token stream the grammar was parsed from
	 * @return the resulting {@code GrammarParserInterpreter}
	 */
	static GrammarParserInterpreter createGrammarParserInterpreter(Grammar g, TokenStream tokenStream) {
		if (g.isLexer()) {
			throw new IllegalStateException("A parser interpreter can only be created for a parser or combined grammar.");
		}
		ATN deserialized = deserializedInterpreterATN(g);
		return new GrammarParserInterpreter(g, deserialized, tokenStream);
	}

	/**
	 * Creates parser interpreter.
	 *
	 * @param g grammar being processed
	 * @param tokenStream token stream the grammar was parsed from
	 * @return the resulting {@code ParserInterpreter}
	 */
	static ParserInterpreter createParserInterpreter(Grammar g, TokenStream tokenStream) {
		if (g.isLexer()) {
			throw new IllegalStateException("A parser interpreter can only be created for a parser or combined grammar.");
		}
		ATN deserialized = deserializedInterpreterATN(g);
		return new ParserInterpreter(g.fileName, g.getVocabulary(), Arrays.asList(g.getRuleNames()), deserialized, tokenStream);
	}

	/**
	 * Creates msll parser interpreter.
	 *
	 * @param g grammar being processed
	 * @param tokenStream token stream the grammar was parsed from
	 * @return the resulting {@code MSLLParserInterpreter}
	 */
	static MSLLParserInterpreter createMSLLParserInterpreter(Grammar g, TokenStream tokenStream) {
		if (g.isLexer()) {
			throw new IllegalStateException("An MSLL parser interpreter can only be created for a parser or combined grammar.");
		}
		ATN deserialized = deserializedInterpreterATN(g);
		return new MSLLParserInterpreter(g.fileName, g.getVocabulary(), Arrays.asList(g.getRuleNames()), deserialized, tokenStream);
	}
}
