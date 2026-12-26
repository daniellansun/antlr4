/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Package-level unit tests for {@link GrammarPerfLinter},
 * {@link PerfLintPass} extensibility (P2 {@code F10-Diag} hook),
 * {@link PerfLintReport} location sorting, and {@link ZeroTokenCycleLint}.
 */
public class TestPerfLintPassesAndHook {

	@Test
	public void testNullSafetyAndExtensionHookSorting() throws Exception {
		assertEquals(0, GrammarPerfLinter.lint(null));
		assertTrue(GrammarPerfLinter.analyze(null).isEmpty());

		Grammar g = buildAnalyzedGrammar(
			"grammar HookDemo;\n" +
			"a : ID ;\n" +
			"b : INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n");

		final GrammarAST locB = (GrammarAST) g.getRule("b").ast.getChild(0);
		final GrammarAST locA = (GrammarAST) g.getRule("a").ast.getChild(0);

		PerfLintPass skipped = new PerfLintPass() {
			@Override
			public boolean appliesTo(Grammar grammar) {
				return false;
			}

			@Override
			public void run(Grammar grammar, PerfLintReport report) {
				report.add("PL999", null, "must not run");
			}
		};

		// Simulates a future P2 F10-Diag shadowing pass registered via PerfLintPass.
		PerfLintPass customHook = new PerfLintPass() {
			@Override
			public boolean appliesTo(Grammar grammar) {
				return true;
			}

			@Override
			public void run(Grammar grammar, PerfLintReport report) {
				report.add("PL304", locB, "second line finding");
				report.add("PL304", locA, "first line finding #1");
				report.add("PL304", locA, "first line finding #2");
				report.add("PL304", null, "grammar-wide finding");
			}
		};

		List<String> lines = GrammarPerfLinter.analyze(g, Arrays.asList(null, skipped, customHook));
		assertEquals(5, lines.size());
		assertTrue("Grammar-wide (line 0) must sort first: " + lines, lines.get(0).contains("grammar-wide finding"));
		assertTrue("Line 2 must precede line 3: " + lines, lines.get(1).contains("first line finding #1"));
		assertTrue("Tie-breaker preserves insertion order: " + lines, lines.get(2).contains("first line finding #2"));
		assertTrue("Line 3 sorts last: " + lines, lines.get(3).contains("second line finding"));
		assertTrue("Summary uses plural '4 advisories': " + lines, lines.get(4).contains("4 advisories"));
		assertFalse("Skipped pass must not emit", lines.toString().contains("PL999"));

		// Verify singular '1 advisory' formatting.
		PerfLintPass single = new PerfLintPass() {
			@Override
			public boolean appliesTo(Grammar grammar) {
				return true;
			}

			@Override
			public void run(Grammar grammar, PerfLintReport report) {
				report.add("PL304", locA, "one finding");
			}
		};
		List<String> singleLines = GrammarPerfLinter.analyze(g, Collections.singletonList(single));
		assertEquals(2, singleLines.size());
		assertTrue(singleLines.get(1).contains("1 advisory for"));
	}

	@Test
	public void testZeroTokenCycleLintDirectHiddenAndMutualCycles() throws Exception {
		// 1. Acyclic grammar -> 0 PL104
		Grammar acyclic = buildAnalyzedGrammar(
			"grammar Acyclic;\n" +
			"s : a b ;\n" +
			"a : 'x'? ;\n" +
			"b : 'y' ;\n");
		List<String> acyclicOut = GrammarPerfLinter.analyze(
			acyclic, Collections.<PerfLintPass>singletonList(new ZeroTokenCycleLint()));
		assertEquals(1, acyclicOut.size());
		assertTrue(acyclicOut.get(0).contains("0 advisories"));

		// 2. Mutual zero-token cycle with upstream caller 'entry' and downstream sink 'leaf':
		//    entry -> cycA -> cycB -> cycA, cycB -> leaf.
		//    Build ATN directly (skipping LeftRecursionDetector abort) to exercise PL104.
		Grammar mutual = buildGrammarWithAtnOnly(
			"parser grammar MutualCycle;\n" +
			"tokens { X, A, Y, Z }\n" +
			"entry : cycA ;\n" +
			"cycA : cycB X | A ;\n" +
			"cycB : cycA Y | midSink ;\n" +
			"midSink : leaf ;\n" +
			"leaf : Z ;\n");
		List<String> mutualOut = GrammarPerfLinter.analyze(
			mutual, Collections.<PerfLintPass>singletonList(new ZeroTokenCycleLint()));
		assertEquals("Expected 1 PL104 + summary: " + mutualOut, 2, mutualOut.size());
		assertTrue(mutualOut.get(0).contains("PL104"));
		assertTrue(mutualOut.get(0).contains("cycA"));
		assertTrue(mutualOut.get(0).contains("cycB"));
		assertFalse("Upstream caller must be peeled: " + mutualOut.get(0), mutualOut.get(0).contains("entry"));
		assertFalse("Mid sink must be peeled: " + mutualOut.get(0), mutualOut.get(0).contains("midSink"));
		assertFalse("Downstream sink must be peeled: " + mutualOut.get(0), mutualOut.get(0).contains("leaf"));

		// 3. Hidden nullable-prefix self-cycle: r0 : opt r0 'a' | 'b' ; opt : ;
		Grammar hidden = buildGrammarWithAtnOnly(
			"parser grammar HiddenSelfCycle;\n" +
			"tokens { A, B }\n" +
			"r0 : opt r0 A | B ;\n" +
			"opt : ;\n");
		List<String> hiddenOut = GrammarPerfLinter.analyze(
			hidden, Collections.<PerfLintPass>singletonList(new ZeroTokenCycleLint()));
		assertEquals("Expected 1 PL104 + summary: " + hiddenOut, 2, hiddenOut.size());
		assertTrue(hiddenOut.get(0).contains("PL104"));
		assertTrue(hiddenOut.get(0).contains("[r0]"));

		// 4. Synthetic minimal ATN with empty/null start slots for edge-branch safety.
		ATN emptyAtn = new ATN(ATNType.PARSER, 1);
		emptyAtn.ruleToStartState = new RuleStartState[0];
		acyclic.atn = emptyAtn;
		assertEquals(1, GrammarPerfLinter.analyze(
			acyclic, Collections.<PerfLintPass>singletonList(new ZeroTokenCycleLint())).size());

		ATN directAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState s0 = new RuleStartState(); s0.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0; s0.stopState = e0;
		BasicState f0 = new BasicState(); f0.ruleIndex = 0;
		directAtn.addState(s0); directAtn.addState(e0); directAtn.addState(f0);
		directAtn.ruleToStartState = new RuleStartState[] { s0, null };
		directAtn.ruleToStopState = new RuleStopState[] { e0, null };
		s0.addTransition(new RuleTransition(s0, 0, 0, f0));
		s0.addTransition(new EpsilonTransition(e0));
		f0.addTransition(new AtomTransition(e0, 1));
		acyclic.atn = directAtn;
		List<String> syntheticOut = GrammarPerfLinter.analyze(
			acyclic, Collections.<PerfLintPass>singletonList(new ZeroTokenCycleLint()));
		assertEquals(2, syntheticOut.size());
		assertTrue(syntheticOut.get(0).contains("PL104"));
	}

	private static Grammar buildAnalyzedGrammar(String text) {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Test.g4";
		tool.process(g, false);
		return g;
	}

	private static Grammar buildGrammarWithAtnOnly(String text) {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Test.g4";
		SemanticPipeline sem = new SemanticPipeline(g);
		sem.process();
		g.atn = new ParserATNFactory(g).createATN();
		return g;
	}
}
