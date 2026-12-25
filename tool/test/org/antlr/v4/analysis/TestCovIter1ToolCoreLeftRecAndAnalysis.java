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
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted branch and edge-case tests for {@link LeftRecursiveRuleAnalyzer},
 * {@link LeftRecursionDetector}, {@link LeftRecursiveRuleTransformer}, and
 * {@link AnalysisPipeline}.
 */
public class TestCovIter1ToolCoreLeftRecAndAnalysis {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testLeftRecursiveRuleAnalyzerEdgeBranchesAndWideSpanMap() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);
		tool.log = true;

		String grammarText =
			"grammar LrAnal;\n" +
			"e returns [int v]\n" +
			"    : <assoc=left> e '+' e\n" +
			"    | <assoc=right> e '^' e\n" +
			"    | ID\n" +
			"    ;\n" +
			"ID : [a-z]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		org.antlr.v4.tool.GrammarTransformPipeline.setGrammarPtr(g, root);
		RuleAST eAst = (RuleAST) ((GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);

		// Unknown language forces loadPrecRuleTemplates() templates == null fallback to Java
		LeftRecursiveRuleAnalyzer unknownLang = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "UnknownTargetLang", false);
		assertTrue(unknownLang.rec_rule());
		assertNotNull(unknownLang.getArtificialOpPrecRule());

		// Deferred Java rendering with tool.log = true
		LeftRecursiveRuleAnalyzer deferred = new LeftRecursiveRuleAnalyzer(eAst, tool, "e", "Java", true);
		assertTrue(deferred.rec_rule());
		String rendered = deferred.getArtificialOpPrecRule();
		assertTrue(rendered.contains("_prec("));

		// setAltAssoc: left, right, invalid value, and conflicting associativity on same alt
		BlockAST blk = (BlockAST) eAst.getFirstChildWithType(ANTLRParser.BLOCK);
		AltAST altLeft = (AltAST) blk.getChild(0);
		AltAST altRight = (AltAST) blk.getChild(1);
		altLeft.g = g;
		altRight.g = g;
		deferred.setAltAssoc(altLeft, 1);
		deferred.setAltAssoc(altRight, 1); // conflicts with left -> INTERNAL_ERROR

		AltAST badAssocAlt = (AltAST) altLeft.dupTree();
		badAssocAlt.g = g;
		badAssocAlt.setOption("assoc", new GrammarAST(new CommonToken(ANTLRParser.ID, "bogus")));
		deferred.setAltAssoc(badAssocAlt, 9);
		assertFalse(listener.errors.isEmpty());

		// Null & empty guards
		assertNull(deferred.addPrecedenceArgToRules(null, 1));
		assertEquals("", deferred.text(null));
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(null, "e"));
		RuleAST noBlockRule = new RuleAST(ANTLRParser.RULE);
		noBlockRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(noBlockRule, "e"));

		RuleAST emptyAltRule = new RuleAST(ANTLRParser.RULE);
		emptyAltRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		BlockAST emptyAltBlk = new BlockAST(ANTLRParser.BLOCK);
		emptyAltBlk.addChild(new AltAST(ANTLRParser.ALT));
		AltAST optsOnlyAlt = new AltAST(ANTLRParser.ALT);
		optsOnlyAlt.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		emptyAltBlk.addChild(optsOnlyAlt);
		emptyAltRule.addChild(emptyAltBlk);
		assertFalse(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(emptyAltRule, "e"));

		// stripLeftRecursion on non-recursive alt returns null without modifying
		GrammarAST nonRecAlt = ((GrammarAST) blk.getChild(2)).dupTree();
		assertNull(deferred.stripLeftRecursion(nonRecAlt));

		// Wide token span (> 4096 tokens) exercises byTokenMap fallback in text() and indexAltSubtree()
		StringBuilder bigGrammar = new StringBuilder("grammar BigSpan;\ne : e '+' e | ");
		for (int i = 0; i < 2200; i++) {
			if (i > 0) bigGrammar.append(' ');
			bigGrammar.append("ID");
		}
		bigGrammar.append(" ;\nID : 'a' ;\n");
		GrammarRootAST bigRoot = tool.parseGrammarFromString(bigGrammar.toString());
		Grammar bigG = new Grammar(tool, bigRoot);
		org.antlr.v4.tool.GrammarTransformPipeline.setGrammarPtr(bigG, bigRoot);
		RuleAST bigRule = (RuleAST) ((GrammarAST) bigRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		LeftRecursiveRuleAnalyzer bigAnal = new LeftRecursiveRuleAnalyzer(bigRule, tool, "e", "Java", true);
		AltAST wideAlt = (AltAST) ((GrammarAST) bigRule.getFirstChildWithType(ANTLRParser.BLOCK)).getChild(1);
		assertTrue(wideAlt.getTokenStopIndex() - wideAlt.getTokenStartIndex() > 4096);
		String wideText = bigAnal.text(wideAlt);
		assertTrue(wideText.contains("ID"));
	}

	@Test
	public void testLeftRecursionDetectorRolloverFallbackAndEdgePaths() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar LrDetect;\n" +
			"a : b 'x' | c ;\n" +
			"b : /* eps */ ;\n" +
			"c : a 'y' | 'z' ;\n",
			listener);

		// Subclass bypasses getClass() == LeftRecursionDetector.class to exercise legacy check() loop
		LeftRecursionDetector subclassDetector = new LeftRecursionDetector(g, g.atn) { };
		subclassDetector.check();
		assertFalse(subclassDetector.listOfRecursiveCycles.isEmpty());

		// StampContext rollover at depth > 0 (stamp = -1 -> nextChildStamp returns 0, wrapped = true, nextTopLevelStamp resets)
		LeftRecursionDetector det = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext ctx = new LeftRecursionDetector.StampContext(g.atn.states.size(), g.atn.ruleToStartState.length);
		ctx.stamp = -2;
		assertEquals(-1, ctx.nextTopLevelStamp());
		assertEquals(0, ctx.nextChildStamp());
		assertTrue(ctx.wrapped);
		assertEquals(0, ctx.nextChildStamp()); // already wrapped branch
		assertEquals(1, ctx.nextTopLevelStamp()); // resets wrapped & fills stateStamp
		assertFalse(ctx.wrapped);

		// Trigger checkWithStampContext when ctx has smaller stateStamp and ruleActive arrays to cover fallback branches
		LeftRecursionDetector.StampContext smallRuleCtx = new LeftRecursionDetector.StampContext(g.atn.states.size(), 1);
		det.checkWithStampContext(smallRuleCtx);
		assertFalse(det.listOfRecursiveCycles.isEmpty());

		// Small stateStamp triggers stateNum >= ctx.stateStamp.length fallback (lines 114-116)
		LeftRecursionDetector detSmallStates = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext smallStateCtx = new LeftRecursionDetector.StampContext(1, g.atn.ruleToStartState.length);
		detSmallStates.checkWithStampContext(smallStateCtx);
		assertFalse(detSmallStates.listOfRecursiveCycles.isEmpty());

		// Synthetic epsilon self-loop in check() covers visitedStates.contains(s) (line 197)
		BasicState loopState = new BasicState();
		loopState.addTransition(new EpsilonTransition(loopState));
		assertFalse(det.check(g.getRule("a"), loopState, new HashSet<ATNState>()));

		// addRulesToCycle when enclosingRule is already in an existing cycle (line 245)
		LeftRecursionDetector cycleDet = new LeftRecursionDetector(g, g.atn);
		Rule rA = g.getRule("a");
		Rule rB = g.getRule("b");
		Rule rC = g.getRule("c");
		cycleDet.addRulesToCycle(rA, rB);
		cycleDet.addRulesToCycle(rA, rC);
		assertEquals(1, cycleDet.listOfRecursiveCycles.size());
		assertTrue(cycleDet.listOfRecursiveCycles.get(0).contains(rC));

		// Out-of-range targetRuleIdx inside checkStamped hitting lines 154-165 (both nullable & cycle branches)
		LeftRecursionDetector oobDet = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext oobCtx = new LeftRecursionDetector.StampContext(g.atn.states.size(), 1);
		oobDet.checkWithStampContext(oobCtx);
		assertFalse(oobDet.listOfRecursiveCycles.isEmpty());
	}

	@Test
	public void testLeftRecursiveRuleTransformerEdgePaths() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// Parse a left-recursive rule with STGroup.verbose temporarily toggled to cover canDeferJavaTemplates == false
		String grammarText =
			"grammar LrTrans;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = new Grammar(tool, root);
		boolean prevVerbose = STGroup.verbose;
		java.io.PrintStream origOut = System.out;
		try {
			System.setOut(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
			STGroup.verbose = true;
			Grammar gVerbose = new Grammar(grammarText, listener);
			assertNotNull(gVerbose.getRule("e"));
		}
		finally {
			STGroup.verbose = prevVerbose;
			System.setOut(origOut);
		}

		// parseArtificialRule on syntactically broken text reports syntax/internal error and returns null
		int errorsBeforeBadParse = listener.errors.size();
		LeftRecursiveRuleTransformer transformer = new LeftRecursiveRuleTransformer(root, g.rules.values(), g);
		RuleAST parsedBad = transformer.parseArtificialRule(g, "bad ::: ???");
		assertNull(parsedBad);
		assertTrue("Expected error reported on broken artificial rule", listener.errors.size() > errorsBeforeBadParse);

		// Non-conforming left-recursive rule with r.ast.g == null exercises g.fileName fallback (line 84)
		GrammarRootAST nonConfRoot = tool.parseGrammarFromString("grammar NonConf; r : r | 'x' ;");
		Grammar nonConfG = new Grammar(tool, nonConfRoot);
		RuleAST rAst = (RuleAST) ((GrammarAST) nonConfRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		rAst.g = null;
		LeftRecursiveRule badLr = new LeftRecursiveRule(nonConfG, "r", rAst);
		LeftRecursiveRuleTransformer badTransformer = new LeftRecursiveRuleTransformer(
			nonConfRoot, java.util.Collections.<Rule>singletonList(badLr), nonConfG) {
			@Override
			public boolean translateLeftRecursiveRule(GrammarRootAST ast, LeftRecursiveRule r, String language) {
				return false;
			}
		};
		badTransformer.translateLeftRecursiveRules();
		boolean sawNonConf = false;
		for (ANTLRMessage m : listener.errors) {
			if (m.getErrorType() == ErrorType.NONCONFORMING_LR_RULE) sawNonConf = true;
		}
		assertTrue("Expected NONCONFORMING_LR_RULE", sawNonConf);

		// Exercise ARG_ACTION != null path in translateLeftRecursiveRule (lines 186-191)
		GrammarRootAST argRoot = tool.parseGrammarFromString(grammarText);
		Grammar argG = new Grammar(tool, argRoot);
		org.antlr.v4.tool.GrammarTransformPipeline.setGrammarPtr(argG, argRoot);
		RuleAST eRuleAst = (RuleAST) ((GrammarAST) argRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		LeftRecursiveRule lrWithArg = new LeftRecursiveRule(argG, "e", eRuleAst);
		argG.defineRule(lrWithArg);
		LeftRecursiveRuleTransformer argTransformer = new LeftRecursiveRuleTransformer(
			argRoot, java.util.Collections.<Rule>singletonList(lrWithArg), argG) {
			@Override
			public RuleAST parseArtificialRule(Grammar gArg, String ruleText) {
				String withArg = ruleText.replaceFirst("^e\\b", "e[int _p]");
				return super.parseArtificialRule(gArg, withArg);
			}
		};
		argTransformer.translateLeftRecursiveRules();
		assertNotNull(lrWithArg.args);
		assertNotNull(lrWithArg.args.get("_p"));
	}

	@Test
	public void testAnalysisPipelineExitLookaheadEdgeCases() throws Exception {
		CapturingListener listener = new CapturingListener();

		// 1. Multi-alt optional block (A | B)? followed by a predicate/EOF-only exit exercises
		//    recoverMultiAltOptionalExitLookahead (lines 221-245) including exitLook.isNil() -> add(EOF).
		Grammar gMultiOpt = new Grammar(
			"grammar MultiOptExit;\n" +
			"s : ('a' | 'b')? {true}? ;\n" +
			"t : ('a' | EOF)? {true}? ;\n" +
			"u : ('a' | 'b')+ {true}? ;\n" +
			"v : ('a' | 'b')* {true}? ;\n",
			listener);
		AnalysisPipeline pipeline = new AnalysisPipeline(gMultiOpt);
		pipeline.process();
		assertNotNull(gMultiOpt.decisionLOOK);
		assertFalse(gMultiOpt.decisionLOOK.isEmpty());

		// 2. Construct synthetic ATN decisions to hit StarLoopEntryState non-StarBlockStartState (line 175)
		//    and PlusLoopbackState non-PlusBlockStartState (line 183) guards cleanly.
		Grammar gBase = new Grammar("grammar SynAnal; s : 'a' ;", listener);
		ATN synAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;
		synAtn.addState(start);
		synAtn.addState(stop);
		synAtn.ruleToStartState = new RuleStartState[] { start };
		synAtn.ruleToStopState = new RuleStopState[] { stop };

		// StarLoopEntryState whose transition(0) points to a BasicState (not StarBlockStartState) and transition(1) hits a context-dep predicate
		StarLoopEntryState starEntry = new StarLoopEntryState();
		starEntry.ruleIndex = 0;
		BasicState bodyA = new BasicState();
		bodyA.ruleIndex = 0;
		BasicState predState = new BasicState();
		predState.ruleIndex = 0;
		synAtn.addState(starEntry);
		synAtn.addState(bodyA);
		synAtn.addState(predState);
		synAtn.defineDecisionState(starEntry);
		starEntry.addTransition(new EpsilonTransition(bodyA));
		starEntry.addTransition(new EpsilonTransition(predState));
		bodyA.addTransition(new AtomTransition(stop, 1));
		predState.addTransition(new PredicateTransition(stop, 0, 0, true));

		// PlusLoopbackState whose transition(0) points to a BasicState (not PlusBlockStartState) and transition(1) hits a context-dep predicate
		PlusLoopbackState plusBack = new PlusLoopbackState();
		plusBack.ruleIndex = 0;
		BasicState bodyB = new BasicState();
		bodyB.ruleIndex = 0;
		BasicState predState2 = new BasicState();
		predState2.ruleIndex = 0;
		synAtn.addState(plusBack);
		synAtn.addState(bodyB);
		synAtn.addState(predState2);
		synAtn.defineDecisionState(plusBack);
		plusBack.addTransition(new EpsilonTransition(bodyB));
		plusBack.addTransition(new EpsilonTransition(predState2));
		bodyB.addTransition(new AtomTransition(stop, 1));
		predState2.addTransition(new PredicateTransition(stop, 0, 0, true));

		// Multi-alt BasicBlockStartState with 3 alts where alt 0 matches token 1, alt 1 matches EOF, alt 2 exits via context-dep predicate
		BasicBlockStartState bss = new BasicBlockStartState();
		bss.ruleIndex = 0;
		BlockEndState bend = new BlockEndState();
		bend.ruleIndex = 0;
		bss.endState = bend;
		BasicState alt0 = new BasicState();
		alt0.ruleIndex = 0;
		BasicState alt1 = new BasicState();
		alt1.ruleIndex = 0;
		synAtn.addState(bss);
		synAtn.addState(bend);
		synAtn.addState(alt0);
		synAtn.addState(alt1);
		synAtn.defineDecisionState(bss);
		bss.addTransition(new EpsilonTransition(alt0));
		bss.addTransition(new EpsilonTransition(alt1));
		bss.addTransition(new EpsilonTransition(bend));
		alt0.addTransition(new AtomTransition(bend, 1));
		alt1.addTransition(new AtomTransition(bend, Token.EOF));
		bend.addTransition(new PredicateTransition(stop, 0, 0, true));

		// Multi-alt BasicBlockStartState with 2 clean alts + exit leading directly to stop (exitLook.isNil() -> add(EOF))
		BasicBlockStartState bss2 = new BasicBlockStartState();
		bss2.ruleIndex = 0;
		BlockEndState bend2 = new BlockEndState();
		bend2.ruleIndex = 0;
		bss2.endState = bend2;
		BasicState alt2a = new BasicState();
		alt2a.ruleIndex = 0;
		BasicState alt2b = new BasicState();
		alt2b.ruleIndex = 0;
		synAtn.addState(bss2);
		synAtn.addState(bend2);
		synAtn.addState(alt2a);
		synAtn.addState(alt2b);
		synAtn.defineDecisionState(bss2);
		bss2.addTransition(new EpsilonTransition(alt2a));
		bss2.addTransition(new EpsilonTransition(alt2b));
		bss2.addTransition(new EpsilonTransition(bend2));
		alt2a.addTransition(new AtomTransition(bend2, 1));
		alt2b.addTransition(new AtomTransition(bend2, 2));
		bend2.addTransition(new PredicateTransition(stop, 0, 0, true));

		start.addTransition(new EpsilonTransition(starEntry));
		gBase.atn = synAtn;
		new AnalysisPipeline(gBase).process();
		assertEquals(4, gBase.decisionLOOK.size());
	}
}
