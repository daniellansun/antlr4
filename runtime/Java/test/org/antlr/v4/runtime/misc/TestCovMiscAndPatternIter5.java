/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Dependents;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.tree.pattern.ParseTreePatternMatcher;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link IntervalSetOps},
 * {@link IntervalSet}, {@link RuleDependencyChecker}, and
 * {@link ParseTreePatternMatcher}.
 */
public class TestCovMiscAndPatternIter5 {

	public static final class RecA extends Parser {
		public static final String[] ruleNames = new String[] { "aRule" };
		public RecA(TokenStream in) { super(in); }
		@RuleVersion(0)
		public void aRule() {}
		@Override public ATN getATN() { return null; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "A.g4"; }
	}

	public static final class RecB extends Parser {
		public static final String[] ruleNames = new String[] { "bRule" };
		public RecB(TokenStream in) { super(in); }
		@RuleVersion(0)
		public void bRule() {}
		@Override public ATN getATN() { return null; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "B.g4"; }
	}

	/** Dependent holding two valid @RuleDependency annotations against TWO distinct recognizers. */
	public static final class DualRecognizerDependent {
		@RuleDependency(recognizer = RecA.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesA() {}

		@RuleDependency(recognizer = RecB.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesB() {}
	}

	/** Dependent valid against RecA but mismatched version against RecB. */
	public static final class BadVersionDualDependent {
		@RuleDependency(recognizer = RecA.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesA() {}

		@RuleDependency(recognizer = RecB.class, rule = 0, version = 99, dependents = Dependents.SELF)
		public void usesBadB() {}
	}

	private static final class CustomIntervalsSet extends IntervalSet {
		CustomIntervalsSet(List<Interval> raw) {
			super(raw);
		}
	}

	@Test
	public void testIntervalSetOpsEmptyTailMergeAndSubtractBranches() {
		// 1. IntervalSetOps tail-merge with large other set containing an inverted interval after a valid first interval
		IntervalSet base = IntervalSet.of(1, 5);
		IntervalSet withInverted = new CustomIntervalsSet(Arrays.asList(
			Interval.of(10, 12), Interval.of(20, 15), Interval.of(30, 32)));
		base.addAll(withInverted);
		assertTrue(base.contains(10));
		assertTrue(base.contains(30));

		// 2. IntervalSetOps L47 (equals with a == b and non-ASCII / empty set), L638 & L646 (subtract branches)
		IntervalSet empty = new IntervalSet();
		assertTrue(empty.equals(empty));
		IntervalSet high = IntervalSet.of(300, 310);
		assertTrue(high.equals(high));

		IntervalSet left = new IntervalSet();
		left.add(10, 20);
		left.add(30, 40);
		IntervalSet right = new IntervalSet();
		right.add(15, 25); // startsAfterNonDisjoint(mine) -> L638 / L646!
		right.add(50, 60); // disjoint after mine
		IntervalSet diff = IntervalSet.subtract(left, right);
		assertTrue(diff.contains(10));
		assertFalse(diff.contains(15));
		assertTrue(diff.contains(35));
	}

	@Test
	public void testRuleDependencyCheckerCrossRecognizerFilterL113() {
		// Valid dual-recognizer dependent passes (and second call hits isChecked fast path)
		RuleDependencyChecker.checkDependencies(DualRecognizerDependent.class);
		RuleDependencyChecker.checkDependencies(DualRecognizerDependent.class);

		// Mismatched RecB version on a dual-recognizer dependent must fail cleanly mentioning bRule
		try {
			RuleDependencyChecker.checkDependencies(BadVersionDualDependent.class);
			fail("expected IllegalStateException for mismatched RecB rule version");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("bRule"));
		}
	}

	@Test
	public void testParseTreePatternMatcherDirectRecognitionExceptionCatch() {
		final ATN lexAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState m0 = new TokensStartState();
		lexAtn.addState(m0);
		lexAtn.defineDecisionState(m0);
		lexAtn.modeToStartState.add(m0);
		lexAtn.ruleToStartState = new RuleStartState[0];
		lexAtn.ruleToStopState = new RuleStopState[0];
		lexAtn.ruleToTokenType = new int[0];

		final ATN parAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		parAtn.addState(r0); parAtn.addState(stop0);
		r0.addTransition(new AtomTransition(stop0, 1));
		parAtn.ruleToStartState = new RuleStartState[] { r0 };
		parAtn.ruleToStopState = new RuleStopState[] { stop0 };

		final Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" });
		Lexer lex = new Lexer(CharStreams.fromString("a")) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, lexAtn));

		Parser par = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()))) {
			@Override public ATN getATN() { return parAtn; }
			@Override public ATN getATNWithBypassAlts() { return parAtn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		par.setInterpreter(new ParserATNSimulator(par, parAtn));

		final RecognitionException boom = new RecognitionException("direct-re", par, par.getInputStream(), null);
		ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(lex, par) {
			@Override
			public List<? extends Token> tokenize(String pattern) {
				Token throwingTok = new CommonToken(1, "a") {
					private static final long serialVersionUID = 1L;
					@Override
					public int getType() {
						throw boom;
					}
				};
				return Collections.singletonList(throwingTok);
			}
		};
		try {
			matcher.compile("a", 0);
			fail("expected direct RecognitionException");
		}
		catch (RecognitionException caught) {
			assertSame(boom, caught); // hits ParseTreePatternMatcher L272-273!
		}
	}
}
