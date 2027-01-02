/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Tail branch coverage for {@link LeftFactoringRuleTransformer},
 * {@link LeftRecursionDetector}, {@link AnalysisPipeline}, and
 * {@link AtnConflictSuffixFinder}.
 */
public class TestCovToolCoreAnalysisPipelineTail {

	private static void addStates(ATN atn, ATNState... states) {
		for (ATNState s : states) {
			atn.addState(s);
		}
	}

	private static BasicState basicAt(int stateNumber, int ruleIndex) {
		BasicState s = new BasicState();
		s.stateNumber = stateNumber;
		s.ruleIndex = ruleIndex;
		return s;
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	@Test
	public void testIter4LeftFactoringDetectorAndAnalysisPipelineBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. LeftFactoringRuleTransformer:
		//    - L567 (COMBINED_FACTOR with includeFactoredElement=true)
		//    - L651 (labeled element under RuleAST ancestor AND without RuleAST with currentRuleName == null)
		//    - L767 (translateBlock multi-alt non-unwrappable with includeFactoredElement = true & false)
		//    - L815 (translatePlusBlock where translatedElement is non-nil)
		Grammar lfG = tool.createGrammar(tool.parse("LfEdge.g4", new ANTLRStringStream(
			"grammar LfEdge;\n" +
			"a : 'a' ;\n" +
			"b : (a 'x' | a 'y') 'z' ;\n" +
			"c : x=a 'k' ;\n" +
			"d : (a 'p' | a 'q')+ ;\n")));
		lfG.fileName = "LfEdge.g4";
		tool.process(lfG, false);
		LeftFactoringRuleTransformer lfrt = new LeftFactoringRuleTransformer(lfG.ast, lfG.rules, lfG);

		// L567: translateLeftFactoredAlternative(epsAlt, "a", false, COMBINED_FACTOR, true)
		AltAST epsAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		epsAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		assertNull(lfrt.translateLeftFactoredAlternative(
			epsAlt, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.COMBINED_FACTOR, true));

		// L651: labeled element inside real RuleAST (ruleAST != null) and detached with currentRuleName == null
		GrammarAST cBlk = (GrammarAST) lfG.getRule("c").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST cAssign = (GrammarAST) cBlk.getChild(0).getChild(0);
		Logger lfLogger = Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		Level prevLvl = lfLogger.getLevel();
		lfLogger.setLevel(Level.OFF);
		try {
			assertNull(lfrt.translateLeftFactoredElement(
				cAssign, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
			assertNull(lfrt.translateLeftFactoredElement(
				cAssign.dupTree(), "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
		}
		finally {
			lfLogger.setLevel(prevLvl);
		}

		// L767: 2-alt block with altLabels -> rebuildCombinedDecisionBlock keeps 2 alts -> unwrapSingleAltBlock returns null
		BlockAST lblTwoBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST lblAlt1 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		lblAlt1.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, "L1"));
		lblAlt1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a")));
		lblAlt1.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		AltAST lblAlt2 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		lblAlt2.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, "L2"));
		lblAlt2.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a")));
		lblAlt2.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'y'")));
		lblTwoBlk.addChild(lblAlt1);
		lblTwoBlk.addChild(lblAlt2);
		assertNull(lfrt.translateLeftFactoredElement(
			lblTwoBlk.dupTree(), "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
		assertNotNull(lfrt.translateLeftFactoredElement(
			lblTwoBlk.dupTree(), "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));

		// L815: translatePlusBlock with non-nil child (a+), empty-nil child ((a)+), and multi-elem block ((a 'p' | 'q')+)
		GrammarAST directPlus = new PlusBlockAST(
			ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
		directPlus.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a")));
		assertNotNull(lfrt.translateLeftFactoredElement(
			directPlus, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
		GrammarAST emptyNilPlus = new PlusBlockAST(
			ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
		BlockAST aOnlyBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST aOnlyAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		aOnlyAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a")));
		aOnlyBlk.addChild(aOnlyAlt);
		emptyNilPlus.addChild(aOnlyBlk);
		assertNotNull(lfrt.translateLeftFactoredElement(
			emptyNilPlus, "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));
		GrammarAST dBlk = (GrammarAST) lfG.getRule("d").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST dPlus = (GrammarAST) dBlk.getChild(0).getChild(0);
		assertNotNull(lfrt.translateLeftFactoredElement(
			dPlus.dupTree(), "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, false));
		Grammar lfPlusG = tool.createGrammar(tool.parse("LfPlus.g4", new ANTLRStringStream(
			"grammar LfPlus;\na : 'a' ;\nd : (a 'p' | 'q')+ ;\n")));
		lfPlusG.fileName = "LfPlus.g4";
		tool.process(lfPlusG, false);
		GrammarAST dpBlk = (GrammarAST) lfPlusG.getRule("d").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST dpPlus = (GrammarAST) dpBlk.getChild(0).getChild(0);
		assertNotNull(lfrt.translateLeftFactoredElement(
			dpPlus.dupTree(), "a", false, LeftFactoringRuleTransformer.DecisionFactorMode.PARTIAL_FACTORED, true));

		// 2. LeftRecursionDetector L95 (StampContext stamp == -1 & wrapped == true), L125 (atn.states == null),
		//    L150 (start.ruleIndex < 0 & >= ruleActive.length), L168 (stateNum < 0, >= stateStamp.length, wrong ruleIndex),
		//    L185 (RuleTransition targetRuleIdx < 0 & >= ruleActive.length)
		LeftRecursionDetector.StampContext sc = new LeftRecursionDetector.StampContext(4, 2);
		Field stampF = LeftRecursionDetector.StampContext.class.getDeclaredField("stamp");
		stampF.setAccessible(true);
		stampF.setInt(sc, -1);
		assertEquals(1, sc.nextTopLevelStamp());
		Field wrappedF = LeftRecursionDetector.StampContext.class.getDeclaredField("wrapped");
		wrappedF.setAccessible(true);
		wrappedF.setBoolean(sc, true);
		assertEquals(1, sc.nextTopLevelStamp());

		ATN nullStatesAtn = new ATN(ATNType.PARSER, 2);
		nullStatesAtn.ruleToStartState = new RuleStartState[0];
		Field statesF = ATN.class.getDeclaredField("states");
		statesF.setAccessible(true);
		statesF.set(nullStatesAtn, null);
		new LeftRecursionDetector(lfG, nullStatesAtn).check();

		ATN edgeLrdAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = makeRulePair(r0, 0);
		RuleStartState r1 = new RuleStartState();
		RuleStopState s1 = makeRulePair(r1, 1);
		BasicState negStateNum = basicAt(-1, 0);
		BasicState oobStateNum = basicAt(99, 0);
		BasicState wrongRuleState = new BasicState();
		wrongRuleState.ruleIndex = 1;
		addStates(edgeLrdAtn, r0, s0, r1, s1, wrongRuleState);
		r0.addTransition(new EpsilonTransition(negStateNum));
		r0.addTransition(new EpsilonTransition(oobStateNum));
		r0.addTransition(new EpsilonTransition(wrongRuleState));
		r0.addTransition(new RuleTransition(r1, 1, 0, s0));
		r1.addTransition(new EpsilonTransition(s1));
		negStateNum.addTransition(new EpsilonTransition(s0));
		oobStateNum.addTransition(new EpsilonTransition(s0));
		wrongRuleState.addTransition(new EpsilonTransition(s0));
		edgeLrdAtn.ruleToStartState = new RuleStartState[] { r0, r1 };
		edgeLrdAtn.ruleToStopState = new RuleStopState[] { s0, s1 };
		LeftRecursionDetector lrd = new LeftRecursionDetector(lfG, edgeLrdAtn);
		lrd.checkWithStampContext(new LeftRecursionDetector.StampContext(1, 1));
		lrd.checkWithStampContext(new LeftRecursionDetector.StampContext(10, 1));
		new LeftRecursionDetector(lfG, lfG.atn) { }.check();
		assertNotNull(lrd.listOfRecursiveCycles);

		// 3. AnalysisPipeline L118 (look[0] == null vs EPSILON), L253 (EPSILON / EOF / null),
		//    and AtnConflictSuffixFinder L60 (budget 0) & L64 (two distinct RuleStopStates same/diff ruleIndex)
		Grammar apG = tool.createGrammar(tool.parse("ApEdge.g4", new ANTLRStringStream(
			"grammar ApEdge;\ns : 'a' ;\n")));
		apG.fileName = "ApEdge.g4";
		tool.process(apG, false);
		AnalysisPipeline ap = new AnalysisPipeline(apG);
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(apG.atn);
		Method compLookM = AnalysisPipeline.class.getDeclaredMethod(
			"computeDecisionLookahead", LL1Analyzer.class, DecisionState.class, boolean.class);
		compLookM.setAccessible(true);
		BasicBlockStartState epsPredDec = new BasicBlockStartState();
		BlockEndState epsPredEnd = new BlockEndState();
		epsPredDec.endState = epsPredEnd;
		epsPredEnd.startState = epsPredDec;
		epsPredDec.ruleIndex = 0;
		epsPredEnd.ruleIndex = 0;
		BasicState predArm = new BasicState();
		predArm.ruleIndex = 0;
		addStates(apG.atn, epsPredDec, epsPredEnd, predArm);
		epsPredDec.addTransition(new EpsilonTransition(epsPredEnd));
		epsPredDec.addTransition(new EpsilonTransition(predArm));
		predArm.addTransition(new PredicateTransition(epsPredEnd, 0, 0, false));
		epsPredEnd.addTransition(new EpsilonTransition(apG.atn.ruleToStopState[0]));
		assertNotNull(compLookM.invoke(ap, ll1, epsPredDec, false));
		BasicBlockStartState predFirstDec = new BasicBlockStartState();
		predFirstDec.ruleIndex = 0;
		apG.atn.addState(predFirstDec);
		predFirstDec.addTransition(new EpsilonTransition(predArm));
		predFirstDec.addTransition(new EpsilonTransition(epsPredEnd));
		assertNotNull(compLookM.invoke(ap, ll1, predFirstDec, false));

		Method recMultiM = AnalysisPipeline.class.getDeclaredMethod(
			"recoverMultiAltOptionalExitLookahead", LL1Analyzer.class, BasicBlockStartState.class, IntervalSet[].class);
		recMultiM.setAccessible(true);
		recMultiM.invoke(ap, ll1, epsPredDec, new IntervalSet[] { null, IntervalSet.of(1), null });
		recMultiM.invoke(ap, ll1, epsPredDec, new IntervalSet[] { IntervalSet.of(Token.EPSILON), IntervalSet.of(1), null });
		recMultiM.invoke(ap, ll1, epsPredDec, new IntervalSet[] { IntervalSet.of(Token.EOF), IntervalSet.of(1), null });

		// AtnConflictSuffixFinder L60 & L64
		ATN sufAtn = new ATN(ATNType.PARSER, 4);
		RuleStopState stopA = new RuleStopState();
		stopA.ruleIndex = 0;
		RuleStopState stopB = new RuleStopState();
		stopB.ruleIndex = 0;
		RuleStopState stopC = new RuleStopState();
		stopC.ruleIndex = 1;
		BasicState nonStop = new BasicState();
		nonStop.ruleIndex = 0;
		addStates(sufAtn, stopA, stopB, stopC, nonStop);
		MinDerivationTable apTbl = MinDerivationTable.build(apG);
		ATNConfig cfgA = ATNConfig.create(stopA, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfgB = ATNConfig.create(stopB, 2, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfgC = ATNConfig.create(stopC, 2, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfgN = ATNConfig.create(nonStop, 2, PredictionContext.EMPTY_LOCAL);
		assertNotNull(AtnConflictSuffixFinder.findUnifyingSuffix(sufAtn, cfgA, cfgB, apTbl, new int[0], new int[] { 10 }));
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(sufAtn, cfgA, cfgC, apTbl, new int[0], new int[] { 10 }));
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(sufAtn, cfgA, cfgN, apTbl, new int[0], new int[] { 10 }));
		assertNull(AtnConflictSuffixFinder.findUnifyingSuffix(sufAtn, cfgA, cfgB, apTbl, new int[0], new int[] { 0 }));
	}
}
