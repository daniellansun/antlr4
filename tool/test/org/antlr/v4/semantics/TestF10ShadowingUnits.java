/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Package-private unit tests covering state-cap bailout, NFA size cap,
 * defensive ATN edge guards, and {@code appliesTo} filtering in
 * {@link LexerRuleShadowingAnalyzer} and {@link LexerShadowingNfa}.
 */
public class TestF10ShadowingUnits {

	private static LexerGrammar buildLexer(String src) {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString(src);
		LexerGrammar lg = (LexerGrammar) tool.createGrammar(root);
		lg.fileName = "Test.g4";
		tool.process(lg, false);
		return lg;
	}

	@Test
	public void testAppliesToRejectsParserGrammar() {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString("parser grammar P;\nr : A ;\n");
		Grammar g = tool.createGrammar(root);
		LexerRuleShadowingAnalyzer pass = new LexerRuleShadowingAnalyzer();
		assertFalse(pass.appliesTo(g));
	}

	@Test
	public void testProductStateCapBailoutProducesZeroFalsePositives() {
		LexerGrammar lg = buildLexer(
			"lexer grammar CapTest;\n" +
			"ID : [a-z]+ ;\n" +
			"IF : 'if' ;\n");
		PerfLintReport reportCap = new PerfLintReport(lg);
		LexerRuleShadowingAnalyzer.analyzeMode(
			lg, "DEFAULT_MODE", lg.modes.get("DEFAULT_MODE"), 1, reportCap);
		assertTrue("Cap bailout must emit 0 false positives, got: " + reportCap.render(),
			reportCap.render().isEmpty());

		PerfLintReport reportFull = new PerfLintReport(lg);
		LexerRuleShadowingAnalyzer.analyzeMode(
			lg, "DEFAULT_MODE", lg.modes.get("DEFAULT_MODE"), 64, reportFull);
		assertFalse("Full budget must report PL304", reportFull.render().isEmpty());
	}

	@Test
	public void testEmptyAndSingleRuleModesAreNoOps() {
		LexerGrammar lg = buildLexer("lexer grammar Single;\nA : 'a' ;\n");
		PerfLintReport report = new PerfLintReport(lg);
		LexerRuleShadowingAnalyzer.analyzeMode(lg, "DEFAULT_MODE", null, 64, report);
		LexerRuleShadowingAnalyzer.analyzeMode(lg, "DEFAULT_MODE", Collections.<Rule>emptyList(), 64, report);
		LexerRuleShadowingAnalyzer.analyzeMode(lg, "DEFAULT_MODE", lg.modes.get("DEFAULT_MODE"), 64, report);
		assertTrue(report.render().isEmpty());
	}

	@Test
	public void testOversizedFragmentExpansionHitsRuleNfaStateCapCleanly() {
		StringBuilder sb = new StringBuilder("lexer grammar HugeFrag;\n");
		sb.append("BIG : F0 ;\n");
		sb.append("LIT : 'a' ;\n");
		// Binary DAG of fragments expanding to 2^10 = 1024 > MAX_RULE_NFA_STATES (512) states.
		for (int i = 0; i < 10; i++) {
			sb.append("fragment F").append(i).append(" : F").append(i + 1).append(" F").append(i + 1).append(" ;\n");
		}
		sb.append("fragment F10 : 'a' ;\n");
		LexerGrammar lg = buildLexer(sb.toString());
		Rule big = lg.getRule("BIG");
		assertNull("Oversized fragment expansion must return null NFA", LexerShadowingNfa.build(lg.atn, big));
	}

	@Test
	public void testSyntheticRangeAndSetEofTransitionsExcluded() {
		LexerGrammar lg = buildLexer("lexer grammar SynthEof;\nA : 'a' ;\nB : 'b' ;\n");
		Rule a = lg.getRule("A");
		ATNState aStart = lg.atn.ruleToStartState[a.index];
		ATNState aStop = lg.atn.ruleToStopState[a.index];
		aStart.addTransition(new RangeTransition(aStop, Token.EOF, 'a'));
		assertNull("RangeTransition containing EOF must exclude rule", LexerShadowingNfa.build(lg.atn, a));

		Rule b = lg.getRule("B");
		ATNState bStart = lg.atn.ruleToStartState[b.index];
		ATNState bStop = lg.atn.ruleToStopState[b.index];
		bStart.addTransition(new SetTransition(bStop, IntervalSet.of(Token.EOF, 'b')));
		assertNull("SetTransition containing EOF must exclude rule", LexerShadowingNfa.build(lg.atn, b));

		// Also verify out-of-range rule index returns null cleanly.
		Rule fake = new Rule(lg, "FAKE", null, 9999);
		assertNull(LexerShadowingNfa.build(lg.atn, fake));
		Rule negFake = new Rule(lg, "NEG", null, -1);
		assertNull(LexerShadowingNfa.build(lg.atn, negFake));

		// Exercise RangeTransition (non-EOF) inside buildMintermTransitions.
		LexerGrammar rangeLg = buildLexer("lexer grammar RangeTest;\nR1 : 'a' ;\nR2 : 'c' ;\n");
		Rule r1 = rangeLg.getRule("R1");
		ATNState r1s = rangeLg.atn.ruleToStartState[r1.index];
		ATNState r1e = rangeLg.atn.ruleToStopState[r1.index];
		r1s.addTransition(new RangeTransition(r1e, 'a', 'z'));
		PerfLintReport rangeReport = new PerfLintReport(rangeLg);
		LexerRuleShadowingAnalyzer.analyzeMode(
			rangeLg, "DEFAULT_MODE", rangeLg.modes.get("DEFAULT_MODE"), 64, rangeReport);
		assertFalse("RangeTransition ['a'..'z'] must shadow 'c'", rangeReport.render().isEmpty());
	}

	@Test
	public void testFragmentOnlyAndNonGreedyFirstModesSkipCleanly() {
		LexerGrammar lg = buildLexer(
			"lexer grammar NgFirst;\n" +
			"NG : 'a' .*? 'b' ;\n" +
			"SECOND : 'ab' ;\n" +
			"fragment F : 'x' ;\n");
		List<String> lines = GrammarPerfLinter.analyze(lg);
		for (String l : lines) {
			assertFalse("No PL304 expected when only earlier rule is non-greedy: " + l, l.contains("PL304"));
		}
	}
}
