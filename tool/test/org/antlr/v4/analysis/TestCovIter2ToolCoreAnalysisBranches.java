/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.Assert.*;

/**
 * Deep branch and edge-case coverage tests for {@link LeftRecursiveRuleAnalyzer},
 * {@link LeftFactoringRuleTransformer}, {@link AnalysisPipeline}, and
 * {@link LeftRecursionDetector}.
 */
public class TestCovIter2ToolCoreAnalysisBranches {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testLeftRecursiveRuleAnalyzerTemplateCacheNullTokenStreamAndShapes() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		String grammarText =
			"grammar LrCacheCov;\n" +
			"e\n" +
			"    : e '*' e #mul\n" +
			"    | e '?' e ':' e #ternary\n" +
			"    | '-' e #neg\n" +
			"    | e '++' #post\n" +
			"    | ID #id\n" +
			"    ;\n" +
			"ID : [a-z]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		GrammarTransformPipeline.setGrammarPtr(g, root);
		RuleAST eAst = (RuleAST) ((GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);

		// Exercise getCachedRecRuleTemplates() both cache-miss and cache-hit (lines 101-111)
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;
			LeftRecursiveRuleAnalyzer a1 = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
			assertTrue(a1.rec_rule());
			assertNotNull(a1.getArtificialOpPrecRule());

			// Second construction hits warm ThreadLocal cache (ref != null && group != null)
			LeftRecursiveRuleAnalyzer a2 = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
			assertTrue(a2.rec_rule());
			assertNotNull(a2.getArtificialOpPrecRule());

			// STGroup.verbose = true hits L98 second clause (capture stdout so ST4 template listing is silent)
			java.io.PrintStream origOut = System.out;
			try {
				System.setOut(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
				STGroup.verbose = true;
				LeftRecursiveRuleAnalyzer aVerbose = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", false);
				assertTrue(aVerbose.rec_rule());
			}
			finally {
				STGroup.verbose = false;
				System.setOut(origOut);
			}

			// deferTemplates = true lazily loads templates inside getArtificialOpPrecRule() (L250)
			LeftRecursiveRuleAnalyzer aDefer = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", true);
			assertTrue(aDefer.rec_rule());
			assertNotNull(aDefer.getArtificialOpPrecRule());
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}

		// Labeled recursive refs (a=e, b+=e), labeled non-recursive ref (c=sub), element options on alt (L140, L380-381)
		String labeledLr =
			"grammar LabeledLr;\n" +
			"e\n" +
			"    : a=e '+' b+=e\n" +
			"    | c=sub '*' e\n" +
			"    | <assoc=right> e '^' e\n" +
			"    | ID\n" +
			"    ;\n" +
			"sub : ID ;\n" +
			"ID : [a-z]+ ;\n";
		GrammarRootAST lblRoot = tool.parseGrammarFromString(labeledLr);
		Grammar gLbl = new Grammar(tool, lblRoot);
		GrammarTransformPipeline.setGrammarPtr(gLbl, lblRoot);
		RuleAST lblAst = (RuleAST) ((GrammarAST) lblRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		LeftRecursiveRuleAnalyzer aLbl = new LeftRecursiveRuleAnalyzer(lblAst, tool, "e", "Java", false);
		assertTrue(aLbl.rec_rule());
		assertNotNull(aLbl.getArtificialOpPrecRule());

		// Span > 4096 triggers byTokenMap fallback (L418, L440, L493, L497, L503, L512)
		StringBuilder bigG = new StringBuilder("grammar BigSpan;\ne : e '+' e | ");
		for (int i = 0; i < 2100; i++) {
			bigG.append("'x' ");
		}
		bigG.append(";\n");
		GrammarRootAST bigRoot = tool.parseGrammarFromString(bigG.toString());
		Grammar gBig = new Grammar(tool, bigRoot);
		GrammarTransformPipeline.setGrammarPtr(gBig, bigRoot);
		RuleAST bigAst = (RuleAST) ((GrammarAST) bigRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		LeftRecursiveRuleAnalyzer aBig = new LeftRecursiveRuleAnalyzer(bigAst, tool, "e", "Java", false);
		assertTrue(aBig.rec_rule());
		assertNotNull(aBig.getArtificialOpPrecRule());
	}

	@Test
	public void testLeftFactoringRuleTransformerRemainingBranches() {
		String grammarText =
			"grammar LfBranches;\n" +
			"start\n" +
			"@leftfactor { fact }\n" +
			"    : (fact | 'q')? 'a'\n" +
			"    | (fact 'm')? 'b'\n" +
			"    | fact+ 'c'\n" +
			"    | fact+? 'd'\n" +
			"    | cyc1 'e'\n" +
			"    | 'z'\n" +
			"    ;\n" +
			"cyc1 : cyc2 '1' | '2' ;\n" +
			"cyc2 : cyc1 '3' | fact '4' ;\n" +
			"fact : ID ;\n" +
			"emptyArgRule[] : ID ;\n" +
			"ID : [a-z]+ ;\n";

		Tool tool = new Tool();
		tool.addListener(new CapturingListener());
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		RuleCollector rc = new RuleCollector(g);
		rc.process(root);
		Map<String, Rule> rules = new HashMap<String, Rule>();
		for (Rule r : rc.rules.values()) {
			g.defineRule(r);
			rules.put(r.name, r);
		}
		LeftFactoringRuleTransformer t = new LeftFactoringRuleTransformer(root, rules, g);
		Logger lfLog = Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		Level prevLevel = lfLog.getLevel();
		lfLog.setLevel(Level.SEVERE);
		try {
			t.translateLeftFactoredRules();
			assertNotNull(rules.get("start"));

			// parseFactoredRuleNames edge shapes: single char "{", unmatched "{fact", empty "{}", null text
			Rule rStart = rules.get("start");
			for (String badText : new String[] { null, "", "{", "{}", "{fact", " , " }) {
				rStart.namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR,
					new ActionAST(new CommonToken(ANTLRParser.ACTION, badText)));
				t.translateLeftFactoredRules();
			}

			// Rule with non-null empty args (args.size() == 0) passes validateFactoredRuleNames and translateRuleRefElement
			Rule emptyArg = rules.get("emptyArgRule");
			emptyArg.args = new org.antlr.v4.tool.AttributeDict();
			rStart.namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR,
				new ActionAST(new CommonToken(ANTLRParser.ACTION, "{emptyArgRule}")));
			t.translateLeftFactoredRules();

			// translateRuleRefElement with unknown factoredRule (factoredRuleDef == null)
			RuleRefAST ref = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "unknownFact"));
			assertNotNull(t.translateLeftFactoredElement(ref, "unknownFact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

			// unwrapSingleAltBlock branches: block with 1 non-ALT child, block with sole empty ALT
			BlockAST nonAltBlk = new BlockAST(ANTLRParser.BLOCK);
			nonAltBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
			assertNull(t.translateLeftFactoredElement(nonAltBlk, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

			// translatePositiveClosureElement on plain GrammarAST (not QuantifierAST) with greedy & includeFactoredElement=false
			GrammarAST plainPlus = new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"));
			plainPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNotNull(t.translateLeftFactoredElement(plainPlus, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

			PlusBlockAST greedyPlus = new PlusBlockAST(
				ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
			greedyPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			assertNotNull(t.translateLeftFactoredElement(greedyPlus, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

			// Nested block with 2 alts returning cloned block (includeFactoredElement=false vs true on L681)
			BlockAST twoAltBlk = new BlockAST(ANTLRParser.BLOCK);
			AltAST ba1 = new AltAST(ANTLRParser.ALT);
			ba1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			ba1.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'1'")));
			AltAST ba2 = new AltAST(ANTLRParser.ALT);
			ba2.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			ba2.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'2'")));
			twoAltBlk.addChild(ba1);
			twoAltBlk.addChild(ba2);
			assertNotNull(t.translateLeftFactoredElement(twoAltBlk.dupTree(), "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
			GrammarAST factoredTwoAlt = t.translateLeftFactoredElement(twoAltBlk.dupTree(), "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true);
			assertTrue(factoredTwoAlt == null || factoredTwoAlt.isNil());

			// OPTIONAL wrapping a non-BLOCK child in expandOptionalQuantifiersForAlt (L233 false branch)
			AltAST optNonBlkAlt = new AltAST(ANTLRParser.ALT);
			GrammarAST optNode = new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?"));
			optNode.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			optNonBlkAlt.addChild(optNode);
			assertNotNull(t.expandOptionalQuantifiersForAlt(optNonBlkAlt));

			// OPTIONAL wrapping a 1-child BLOCK whose child is NOT ALT (L233 third condition false)
			AltAST optWeirdBlkAlt = new AltAST(ANTLRParser.ALT);
			GrammarAST optNode2 = new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?"));
			BlockAST weirdBlk = new BlockAST(ANTLRParser.BLOCK);
			weirdBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
			optNode2.addChild(weirdBlk);
			optWeirdBlkAlt.addChild(optNode2);
			assertNotNull(t.expandOptionalQuantifiersForAlt(optWeirdBlkAlt));

			// Non-empty args on factored rule (L583-584) + COMBINED_FACTOR element guard
			Rule argFact = rules.get("emptyArgRule");
			argFact.args = new org.antlr.v4.tool.AttributeDict();
			argFact.args.add(new org.antlr.v4.tool.Attribute("p"));
			RuleRefAST argFactRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "emptyArgRule"));
			try {
				t.translateLeftFactoredElement(argFactRef, "emptyArgRule", false,
					LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_UNFACTORED, false);
				fail("Expected UnsupportedOperationException for factored rule with arguments");
			}
			catch (UnsupportedOperationException expected) {
				assertTrue(expected.getMessage().contains("arguments"));
			}
			try {
				t.translateLeftFactoredElement(argFactRef.dupTree(), "emptyArgRule", false,
					LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, false);
				fail("Expected UnsupportedOperationException for COMBINED_FACTOR element translation");
			}
			catch (UnsupportedOperationException expected) {
				assertTrue(expected.getMessage().contains("combined"));
			}

			// unwrapSingleAltBlock: soleAlt with ELEMENT_OPTIONS + 1 element (L689) and empty soleAlt
			BlockAST eoSoleBlk = new BlockAST(ANTLRParser.BLOCK);
			AltAST eoSoleAlt = new AltAST(ANTLRParser.ALT);
			eoSoleAlt.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
			eoSoleAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "fact")));
			eoSoleBlk.addChild(eoSoleAlt);
			assertNull(t.translateLeftFactoredElement(eoSoleBlk, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

			BlockAST emptySoleBlk = new BlockAST(ANTLRParser.BLOCK);
			emptySoleBlk.addChild(new AltAST(ANTLRParser.ALT));
			assertNull(t.translateLeftFactoredElement(emptySoleBlk, "fact", false,
				LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
		}
		finally {
			lfLog.setLevel(prevLevel);
		}
	}

	@Test
	public void testAnalysisPipelineMultiAltOptionalEmptyExitAndLoopGuards() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar gBase = new Grammar("grammar AnalBranch; s : 'a' ;", listener);
		ATN synAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		synAtn.addState(start);
		synAtn.addState(stop);
		synAtn.ruleToStartState = new RuleStartState[] { start };
		synAtn.ruleToStopState = new RuleStopState[] { stop };

		// 1. Multi-alt optional block (alt 0: 'a', alt 1: 'b', alt 2: bypass to bend -> context-dep predicate -> dead-end BasicState)
		//    so exitLook starts as {EPSILON} and after remove(EPSILON) exitLook.isNil() == true -> hits L242 exitLook.add(EOF)!
		BasicBlockStartState bss = new BasicBlockStartState(); bss.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		bss.endState = bend;
		BasicState a0 = new BasicState(); a0.ruleIndex = 0;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState deadEnd = new BasicState(); deadEnd.ruleIndex = 0;
		synAtn.addState(bss); synAtn.addState(bend); synAtn.addState(a0); synAtn.addState(a1); synAtn.addState(deadEnd);
		synAtn.defineDecisionState(bss);
		bss.addTransition(new EpsilonTransition(a0));
		bss.addTransition(new EpsilonTransition(a1));
		bss.addTransition(new EpsilonTransition(bend));
		a0.addTransition(new AtomTransition(bend, 1));
		a1.addTransition(new AtomTransition(bend, 2));
		bend.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		// 2. StarLoopEntryState pointing to a StarBlockStartState with 2 transitions (t0.getNumberOfTransitions() != 1 -> L174)
		StarLoopEntryState starEntry = new StarLoopEntryState(); starEntry.ruleIndex = 0;
		StarBlockStartState starBlk = new StarBlockStartState(); starBlk.ruleIndex = 0;
		BasicState sAlt1 = new BasicState(); sAlt1.ruleIndex = 0;
		BasicState sAlt2 = new BasicState(); sAlt2.ruleIndex = 0;
		BasicState sExit = new BasicState(); sExit.ruleIndex = 0;
		synAtn.addState(starEntry); synAtn.addState(starBlk); synAtn.addState(sAlt1); synAtn.addState(sAlt2); synAtn.addState(sExit);
		synAtn.defineDecisionState(starEntry);
		starEntry.addTransition(new EpsilonTransition(starBlk));
		starEntry.addTransition(new EpsilonTransition(sExit));
		starBlk.addTransition(new EpsilonTransition(sAlt1));
		starBlk.addTransition(new EpsilonTransition(sAlt2));
		sAlt1.addTransition(new AtomTransition(stop, 1));
		sAlt2.addTransition(new AtomTransition(stop, 2));
		sExit.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		// 3. PlusLoopbackState pointing to a PlusBlockStartState with 2 transitions (t0.getNumberOfTransitions() != 1 -> L182)
		PlusLoopbackState plusBack = new PlusLoopbackState(); plusBack.ruleIndex = 0;
		PlusBlockStartState plusBlk = new PlusBlockStartState(); plusBlk.ruleIndex = 0;
		BasicState pAlt1 = new BasicState(); pAlt1.ruleIndex = 0;
		BasicState pAlt2 = new BasicState(); pAlt2.ruleIndex = 0;
		BasicState pExit = new BasicState(); pExit.ruleIndex = 0;
		synAtn.addState(plusBack); synAtn.addState(plusBlk); synAtn.addState(pAlt1); synAtn.addState(pAlt2); synAtn.addState(pExit);
		synAtn.defineDecisionState(plusBack);
		plusBack.addTransition(new EpsilonTransition(plusBlk));
		plusBack.addTransition(new EpsilonTransition(pExit));
		plusBlk.addTransition(new EpsilonTransition(pAlt1));
		plusBlk.addTransition(new EpsilonTransition(pAlt2));
		pAlt1.addTransition(new AtomTransition(stop, 1));
		pAlt2.addTransition(new AtomTransition(stop, 2));
		pExit.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		// 4. Multi-alt optional where alt 0 contains EPSILON (hits L224 look[i].contains(EPSILON))
		BasicBlockStartState bssEps = new BasicBlockStartState(); bssEps.ruleIndex = 0;
		BlockEndState bendEps = new BlockEndState(); bendEps.ruleIndex = 0;
		bssEps.endState = bendEps;
		BasicState eAlt0 = new BasicState(); eAlt0.ruleIndex = 0;
		BasicState eAlt1 = new BasicState(); eAlt1.ruleIndex = 0;
		synAtn.addState(bssEps); synAtn.addState(bendEps); synAtn.addState(eAlt0); synAtn.addState(eAlt1);
		synAtn.defineDecisionState(bssEps);
		bssEps.addTransition(new EpsilonTransition(eAlt0));
		bssEps.addTransition(new EpsilonTransition(eAlt1));
		bssEps.addTransition(new EpsilonTransition(bendEps));
		eAlt0.addTransition(new EpsilonTransition(bendEps));
		eAlt1.addTransition(new AtomTransition(bendEps, 1));
		bendEps.addTransition(new PredicateTransition(deadEnd, 0, 0, true));

		start.addTransition(new EpsilonTransition(bss));
		gBase.atn = synAtn;
		new AnalysisPipeline(gBase).process();
		assertEquals(4, gBase.decisionLOOK.size());
		assertNotNull(gBase.decisionLOOK.get(0));
	}

	@Test
	public void testLeftRecursionDetectorRemainingBranchesAndFallbackCycle() throws Exception {
		// Grammar with a 2-rule mutual cycle (b -> c -> b) reachable from rule a,
		// so with ruleActive.length == 1 (only rule 0 'a' fits), b -> c -> b hits L156 rulesVisitedPerRuleCheck.contains!
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar LrCycleFall;\n" +
			"a : b 'x' ;\n" +
			"b : c 'y' | 'z' ;\n" +
			"c : b 'w' | 'k' ;\n" +
			"d : 'm' ;\n",
			listener);
		LeftRecursionDetector det = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext tinyRuleCtx =
			new LeftRecursionDetector.StampContext(g.atn.states.size(), 1);
		det.checkWithStampContext(tinyRuleCtx);
		assertFalse(det.listOfRecursiveCycles.isEmpty());

		// Also cover stateNum < 0, foreign s.ruleIndex != enclosingRule.index, and ruleActive.length == 0
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs0 = new RuleStartState();
		rs0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		rs0.stopState = stop0;
		BasicState foreign = new BasicState();
		foreign.ruleIndex = 99;
		foreign.stateNumber = -1;
		synAtn.addState(rs0);
		synAtn.addState(stop0);
		rs0.addTransition(new EpsilonTransition(foreign));
		foreign.addTransition(new EpsilonTransition(stop0));
		synAtn.ruleToStartState = new RuleStartState[] { rs0 };
		synAtn.ruleToStopState = new RuleStopState[] { stop0 };

		LeftRecursionDetector negDet = new LeftRecursionDetector(g, synAtn);
		LeftRecursionDetector.StampContext ctx = new LeftRecursionDetector.StampContext(4, 0);
		negDet.checkWithStampContext(ctx);
		assertTrue(negDet.listOfRecursiveCycles.isEmpty());

		// Cover addRulesToCycle when existing cycle does NOT contain enclosingRule (L245 false branch)
		LeftRecursionDetector twoCycles = new LeftRecursionDetector(g, g.atn);
		twoCycles.addRulesToCycle(g.getRule("a"), g.getRule("b"));
		twoCycles.addRulesToCycle(g.getRule("c"), g.getRule("d"));
		assertEquals(2, twoCycles.listOfRecursiveCycles.size());
	}
}
