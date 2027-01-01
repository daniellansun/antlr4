/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;

/**
 * Top-level test parser loaded into a child {@link ClassLoader} by
 * {@link TestF12MixedPredTreeAndAbsorption} to verify {@link SecurityException}
 * and {@link LinkageError} fail-safety in {@link PredicateCseSupport}.
 */
public final class F12ChildLoadedSecurityParser extends Parser {
	public static final int A = 1;
	public static final int COMMENTS = 2;
	public static final String[] channelNames = { "DEFAULT_TOKEN_CHANNEL", "HIDDEN", "COMMENTS" };
	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'" }, new String[] { null, "A" });
	private final ATN atn;

	public F12ChildLoadedSecurityParser(TokenStream input) {
		super(input);
		ATN a = new ATN(ATNType.PARSER, 1);
		RuleStartState s = new RuleStartState(); s.ruleIndex = 0;
		RuleStopState e = new RuleStopState(); e.ruleIndex = 0; s.stopState = e;
		a.addState(s); a.addState(e);
		a.ruleToStartState = new RuleStartState[] { s };
		a.ruleToStopState = new RuleStopState[] { e };
		s.addTransition(new PredicateTransition(e, 0, 2, false));
		this.atn = a;
	}

	@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
	@Override public Vocabulary getVocabulary() { return VOCAB; }
	@Override public String[] getRuleNames() { return new String[] { "r0" }; }
	@Override public String getGrammarFileName() { return "ChildSec.g4"; }
	@Override public String getSerializedATN() { return ""; }
	@Override public ATN getATN() { return atn; }
	@Override public boolean sempred(RuleContext l, int r, int p) { return true; }
	@Override public String getSempredText(int r, int p) {
		switch (p) {
		case 0: return "{_input.LA(1) == DeniedLexer.A}?";
		case 1: return "{_input.LA(1) == BrokenLexer.A}?";
		case 2: return "{_input.LA(1) == A}?";
		case 3: return "{_input.LA(1) == F12ChildLoadedSecurityParser.A}?";
		case 4: return "{_input.LT(1).getChannel() == F12ChildLoadedSecurityParser.COMMENTS}?";
		default: return null;
		}
	}
}
