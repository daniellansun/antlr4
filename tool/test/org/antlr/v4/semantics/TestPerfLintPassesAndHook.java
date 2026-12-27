/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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

	@Test
	public void testGrammarPredicateAllowListAndLookaheadCliffLintCaching() throws Exception {
		// 1. Null-safe GrammarPredicateAllowList behavior
		GrammarPredicateAllowList nullCtx = GrammarPredicateAllowList.forGrammar(null);
		assertFalse(nullCtx.isAllowListed(null));
		assertTrue(nullCtx.isAllowListed("_input.LA(1) == 1"));
		assertFalse(nullCtx.isAllowListed("customHelper()"));

		// 2. Grammar with multiple decisions & mix of allow-listed symbolic/qualified
		//    and un-allow-listed predicates + non-identifier string-literal tokens
		Grammar g = buildAnalyzedGrammar(
			"grammar PredAllowDemo;\n" +
			"s : d1 | d2 ;\n" +
			"d1 : {_input.LA(1) == ID}? ID '+' | {_input.LA(1) == PredAllowDemoParser.INT}? INT | {unlistedA()}? ID ;\n" +
			"d2 : {_input.LT(1).getType() == PredAllowDemoLexer.ID}? ID | {unlistedB()}? INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		// Exercise custom channel & non-identifier token key paths on GrammarPredicateAllowList
		g.channelNameToValueMap.put("COMMENTS", 2);
		g.tokenNameToTypeMap.put("1bad", 99);
		g.tokenNameToTypeMap.put("bad-key", 100);
		GrammarPredicateAllowList allowList = GrammarPredicateAllowList.forGrammar(g);
		assertTrue(allowList.isAllowListed("_input.LA(1) == ID"));
		assertTrue(allowList.isAllowListed("_input.LT(1).getChannel() == PredAllowDemoLexer.COMMENTS"));
		assertTrue(allowList.isAllowListed("_input.LA(1) == PredAllowDemoParser.INT"));
		assertTrue(allowList.isAllowListed("_input.LT(1).getType() == PredAllowDemoLexer.ID"));
		assertFalse(allowList.isAllowListed("unlistedA()"));
		assertFalse(allowList.isAllowListed(null));

		// LookaheadCliffLint builds GrammarPredicateAllowList once per grammar and flags only unlisted predicates
		List<String> lines = GrammarPerfLinter.analyze(
			g, Collections.<PerfLintPass>singletonList(new LookaheadCliffLint()));
		String joined = lines.toString();
		assertTrue("Expected PL105 for unlistedA(): " + joined, joined.contains("unlistedA()"));
		assertTrue("Expected PL105 for unlistedB(): " + joined, joined.contains("unlistedB()"));
		assertFalse("Allow-listed symbolic predicate must not trigger PL105: " + joined,
			joined.contains("_input.LA(1) == ID"));
		assertFalse("Allow-listed qualified parser predicate must not trigger PL105: " + joined,
			joined.contains("PredAllowDemoParser.INT"));
		assertFalse("Allow-listed qualified lexer predicate must not trigger PL105: " + joined,
			joined.contains("PredAllowDemoLexer.ID"));

		// JavaFlatDispatchOptimizer shares GrammarPredicateAllowList and populates only the 3 allow-listed sempreds
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		assertNotNull(file.parser.allowListedSempredTexts);
		assertEquals(3, file.parser.allowListedSempredTexts.size());

		// 3. Edge branches on GrammarPredicateAllowList & LookaheadCliffLint:
		//    empty tokenVocab="", null/empty token map key/value, null/empty name/recognizerName,
		//    and LookaheadCliffLint with empty and null predicate maps.
		Tool tool = new Tool();
		GrammarRootAST pRoot = tool.parseGrammarFromString("parser grammar EdgeP; tokens { TOK } s : TOK ;");
		GrammarRootAST lRoot = tool.parseGrammarFromString("lexer grammar EdgeL; TOK : 't' ;");

		Grammar stubEmpty = new Grammar(tool, pRoot) {
			@Override public String getOptionString(String key) {
				return "tokenVocab".equals(key) ? "" : super.getOptionString(key);
			}
			@Override public String getRecognizerName() { return null; }
		};
		stubEmpty.name = null;
		stubEmpty.channelNameToValueMap.clear();
		stubEmpty.tokenNameToTypeMap.put(null, 10);
		stubEmpty.tokenNameToTypeMap.put("", 11);
		stubEmpty.tokenNameToTypeMap.put("NULL_VAL", null);
		stubEmpty.tokenNameToTypeMap.put("TOK", 5);
		stubEmpty.implicitLexer = new LexerGrammar(tool, lRoot) {
			@Override public String getRecognizerName() { return null; }
		};
		stubEmpty.implicitLexer.channelNameToValueMap.clear();
		GrammarPredicateAllowList emptyAllow = GrammarPredicateAllowList.forGrammar(stubEmpty);
		assertTrue(emptyAllow.isAllowListed("_input.LA(1) == TOK"));
		assertFalse(emptyAllow.isAllowListed("_input.LA(1) == EdgeP.TOK"));

		Grammar stubVocab = new Grammar(tool, pRoot) {
			@Override public String getOptionString(String key) {
				return "tokenVocab".equals(key) ? "MyVocab" : super.getOptionString(key);
			}
			@Override public String getRecognizerName() { return ""; }
		};
		stubVocab.name = "";
		stubVocab.tokenNameToTypeMap.clear();
		stubVocab.implicitLexer = new LexerGrammar(tool, lRoot) {
			@Override public String getRecognizerName() { return ""; }
		};
		stubVocab.implicitLexer.channelNameToValueMap.put("CH_LEX", 3);
		GrammarPredicateAllowList vocabAllow = GrammarPredicateAllowList.forGrammar(stubVocab);
		assertTrue(vocabAllow.isAllowListed("_input.LT(1).getChannel() == MyVocab.CH_LEX"));

		// Pure parser grammar (implicitLexer == null) with no predicates (indexToPred.isEmpty())
		Grammar pureParser = buildAnalyzedGrammar(
			"parser grammar PureNoPred;\ntokens { A, B }\ns : A A | A B ;\n");
		assertTrue(GrammarPredicateAllowList.forGrammar(pureParser).isAllowListed("_input.LA(1) == PureNoPred.A"));
		List<String> noPredLines = GrammarPerfLinter.analyze(
			pureParser, Collections.<PerfLintPass>singletonList(new LookaheadCliffLint()));
		assertTrue(noPredLines.toString().contains("PL101"));
		assertFalse(noPredLines.toString().contains("PL105"));

		// LookaheadCliffLint with null getIndexToPredicateMap()
		Grammar nullPredMapGrammar = new Grammar(tool, tool.parseGrammarFromString(
			"parser grammar NullPredG;\ntokens { A, B }\ns : A A | A B ;\n")) {
			@Override public LinkedHashMap<Integer, PredAST> getIndexToPredicateMap() { return null; }
		};
		nullPredMapGrammar.fileName = "NullPredG.g4";
		tool.process(nullPredMapGrammar, false);
		List<String> nullPredOut = GrammarPerfLinter.analyze(
			nullPredMapGrammar, Collections.<PerfLintPass>singletonList(new LookaheadCliffLint()));
		assertFalse(nullPredOut.toString().contains("PL105"));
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
