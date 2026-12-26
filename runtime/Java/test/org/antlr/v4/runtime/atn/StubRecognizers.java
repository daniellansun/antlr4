/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;

/**
 * Configurable stub {@link Parser} and {@link Lexer} implementations for runtime unit tests.
 */
public final class StubRecognizers {
	private StubRecognizers() {
	}

	/** Callback for stub {@link Parser#sempred} / {@link Lexer#sempred}. */
	public interface SempredFn {
		boolean eval(RuleContext ctx, int ruleIndex, int predIndex);
	}

	/** Callback for stub {@link Parser#precpred}. */
	public interface PrecpredFn {
		boolean eval(RuleContext ctx, int precedence);
	}

	/** Callback for stub {@link Lexer#action}. */
	public interface ActionFn {
		void run(RuleContext ctx, int ruleIndex, int actionIndex);
	}

	/** Lightweight {@link Parser} stub supporting configurable predicates and metadata. */
	public static class StubParser extends Parser {
		private final ATN atn;
		private final String[] ruleNames;
		private final Vocabulary vocabulary;
		public SempredFn sempredFn;
		public PrecpredFn precpredFn;

		public StubParser(ATN atn, TokenStream input, Vocabulary vocab, String... ruleNames) {
			super(input);
			this.atn = atn;
			this.vocabulary = vocab != null ? vocab : VocabularyImpl.EMPTY_VOCABULARY;
			this.ruleNames = ruleNames != null && ruleNames.length > 0 ? ruleNames : new String[] { "r0" };
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override @Deprecated public String[] getTokenNames() { return null; }
		@Override public Vocabulary getVocabulary() { return vocabulary; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public ATN getATN() { return atn; }

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return sempredFn != null ? sempredFn.eval(localctx, ruleIndex, predIndex) : super.sempred(localctx, ruleIndex, predIndex);
		}

		@Override
		public boolean precpred(RuleContext localctx, int precedence) {
			return precpredFn != null ? precpredFn.eval(localctx, precedence) : super.precpred(localctx, precedence);
		}
	}

	/** Lightweight {@link Lexer} stub supporting configurable actions and predicates. */
	public static class StubLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final String[] modeNames;
		private final Vocabulary vocabulary;
		public SempredFn sempredFn;
		public ActionFn actionFn;

		public StubLexer(ATN atn, CharStream input, String[] ruleNames, String[] modeNames) {
			super(input);
			this.atn = atn;
			this.ruleNames = ruleNames != null ? ruleNames : new String[] { "R0" };
			this.modeNames = modeNames != null ? modeNames : new String[] { "DEFAULT_MODE" };
			this.vocabulary = ATNTestHelpers.vocabOf(this.ruleNames);
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override public String getGrammarFileName() { return "StubLexer.g4"; }
		@Override @Deprecated public String[] getTokenNames() { return null; }
		@Override public Vocabulary getVocabulary() { return vocabulary; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String[] getModeNames() { return modeNames; }
		@Override public ATN getATN() { return atn; }

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return sempredFn != null ? sempredFn.eval(localctx, ruleIndex, predIndex) : super.sempred(localctx, ruleIndex, predIndex);
		}

		@Override
		public void action(RuleContext localctx, int ruleIndex, int actionIndex) {
			if (actionFn != null) {
				actionFn.run(localctx, ruleIndex, actionIndex);
			}
			else {
				super.action(localctx, ruleIndex, actionIndex);
			}
		}
	}

	public static StubParser stubParser(ATN atn, TokenStream input, String... ruleNames) {
		return new StubParser(atn, input, ATNTestHelpers.vocabABC(), ruleNames);
	}

	public static StubLexer stubLexer(ATN atn, CharStream input, String[] ruleNames, String[] modeNames) {
		return new StubLexer(atn, input, ruleNames, modeNames);
	}
}
