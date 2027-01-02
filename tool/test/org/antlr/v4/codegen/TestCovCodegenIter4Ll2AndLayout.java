/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.ArgAction;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AbstractPredicateTransition;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroupString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-4 deep branch and tail-line coverage tests for
 * {@link BoundedLL2Optimizer}, {@link BoundedLL2PrecedenceOptimizer},
 * {@link BoundedLL2Lookahead}, {@link HugeRuleArmScanner},
 * {@link JavaCompactLayoutOptimizer}, {@link CompactSwitchOptimizer},
 * {@link RuleBytecodeEstimator}, and {@link HugeRuleOutliner}.
 */
public class TestCovCodegenIter4Ll2AndLayout {

	private static final class BuiltModel {
		final Tool tool;
		final Grammar g;
		final CodeGenerator gen;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, Grammar g, CodeGenerator gen, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.g = g;
			this.gen = gen;
			this.factory = factory;
			this.file = file;
		}
	}

	private static void addStates(ATN atn, ATNState... states) {
		for (ATNState s : states) {
			atn.addState(s);
		}
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	private static BuiltModel buildModel(String grammarText, String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, g, gen, pf, file);
	}

	private static final class NullLabelTarget extends JavaTarget {
		private final int nullTokenType;

		NullLabelTarget(CodeGenerator gen, int nullTokenType) {
			super(gen);
			this.nullTokenType = nullTokenType;
		}

		@Override
		public String getTokenTypeAsTargetLabel(Grammar g, int ttype) {
			if (ttype == nullTokenType) {
				return null;
			}
			return super.getTokenTypeAsTargetLabel(g, ttype);
		}
	}

	@Test
	public void testBoundedLl2OptimizerStructuralNullLabelMaskAndResidualBranches() {
		// Grammar with:
		// - wide token alphabet (140 tokens so 3 disjoint 64-bit words exceed MAX_MASK_TERMS=2!)
		// - collision with residual k>2 large arm exceeding 2 bitset words (mc == null -> line 501!)
		// - collision with >24 inner labels across multiple colliding tokens (lines 485!)
		// - 4-arg analyzeStrongSll2 (line 210!)
		// - NullLabelTarget returning null on colliding t1 (line 253) AND inner LA(2) token (lines 425, 492, 582!)
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 140; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String gText =
			"grammar Ll2MaskEdges;\n" +
			"start : simpleCol threeWordExact threeWordResid multiColCap hugeRule ;\n" +
			"simpleCol : T0 T1 | T0 T2 | T3 ;\n" +
			"threeWordExact : T0 (T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13 | T66 | T132)\n" +
			"               | T0 (T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25)\n" +
			"               | T30 ;\n" +
			"threeWordResid : T0 (T1 T2 | T3 | T4 | T5 | T6 | T7 | T66 | T132)\n" +
			"               | T0 (T1 T8 | T9 | T10 | T11 | T12)\n" +
			"               | T30 ;\n" +
			"multiColCap : T0 (T10 | T11 | T12 | T13) | T0 (T14 | T15 | T16 | T17)\n" +
			"            | T1 (T18 | T19 | T20 | T21) | T1 (T22 | T23 | T24 | T25)\n" +
			"            | T2 (T26 | T27 | T28 | T29) | T2 (T30 | T31 | T32 | T33)\n" +
			"            | T3 (T34 | T35 | T36 | T37) | T3 (T38 | T39 | T40 | T41)\n" +
			"            ;\n" +
			"hugeRule : T0 ;\n" +
			toks;
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		Target stdTarget = m.factory.getTarget();

		// 1) 4-arg analyzeStrongSll2(factory, g, ds, target) (line 210) + NullLabelTarget (lines 253, 425, 492, 582)
		DecisionState simpleDs = null;
		DecisionState threeWordExactDs = null;
		DecisionState threeWordResidDs = null;
		DecisionState multiColDs = null;
		for (DecisionState ds : m.g.atn.decisionToState) {
			if (ds == null) continue;
			String rn = m.g.getRule(ds.ruleIndex).name;
			if ("simpleCol".equals(rn) && simpleDs == null) simpleDs = ds;
			if ("threeWordExact".equals(rn) && threeWordExactDs == null) threeWordExactDs = ds;
			if ("threeWordResid".equals(rn) && threeWordResidDs == null) threeWordResidDs = ds;
			if ("multiColCap".equals(rn) && multiColDs == null) multiColDs = ds;
		}
		assertNotNull(simpleDs);
		assertNotNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, simpleDs, stdTarget));

		int tokT0 = m.g.getTokenType("T0");
		int tokT1 = m.g.getTokenType("T1");
		int tokT9 = m.g.getTokenType("T9");
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, simpleDs, new NullLabelTarget(m.gen, tokT0)));
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, simpleDs, new NullLabelTarget(m.gen, tokT1)));
		assertNull(BoundedLL2Optimizer.toTokenNames(m.g, new NullLabelTarget(m.gen, tokT1), IntervalSet.of(tokT1)));

		assertNotNull(threeWordResidDs);
		assertNotNull(threeWordExactDs);
		assertNotNull(multiColDs);
		// threeWordResid with NullLabelTarget on T9 (hits line 492 inside buildMaskAssistedArm!)
		BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, threeWordResidDs, stdTarget);
		// factory == null hits line 463 (residual == true)!
		BoundedLL2Optimizer.analyzeStrongSll2(null, m.g, threeWordResidDs, stdTarget);
		BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, threeWordResidDs, new NullLabelTarget(m.gen, tokT9));
		// factory == null hits line 463 (residual == false)!
		BoundedLL2Optimizer.analyzeStrongSll2(null, m.g, threeWordExactDs, stdTarget);
		BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, threeWordExactDs, stdTarget);
		BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, multiColDs, stdTarget);

		// 2) Structural candidate guard coverage via crafted Choice nodes on a synthetic RuleFunction
		RuleFunction simpleRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("simpleCol".equals(rf.name)) simpleRf = rf;
		}
		assertNotNull(simpleRf);
		GrammarAST blockAst = null;
		for (SrcOp op : simpleRf.code) {
			if (op instanceof Choice && op.ast != null && op.ast.atnState != null) {
				blockAst = op.ast;
			}
			else if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
				for (SrcOp sub : ((CodeBlockForAlt) op).ops) {
					if (sub instanceof Choice && sub.ast != null && sub.ast.atnState != null) {
						blockAst = sub.ast;
					}
				}
			}
		}
		assertNotNull(blockAst);

		CodeBlockForAlt dummyAlt = new CodeBlockForAlt(m.factory);
		dummyAlt.ops = null; // hits ops == null in collectCandidates (line 129!)

		AltBlock badLabel = new AltBlock(m.factory, blockAst, Collections.singletonList(dummyAlt));
		badLabel.label = new Decl(m.factory, "lbl", "Token lbl");
		AltBlock badDecNeg = new AltBlock(m.factory, blockAst, Collections.singletonList(dummyAlt));
		badDecNeg.decision = -1;
		AltBlock badDecHigh = new AltBlock(m.factory, blockAst, Collections.singletonList(dummyAlt));
		badDecHigh.decision = 99999;
		AltBlock badState = new AltBlock(m.factory, blockAst, Collections.singletonList(dummyAlt));
		badState.decision = simpleDs.decision;
		badState.stateNumber = -99;
		AltBlock badDeferred = new AltBlock(m.factory, blockAst, Arrays.asList(dummyAlt, dummyAlt));
		badDeferred.decision = simpleDs.decision;
		badDeferred.stateNumber = simpleDs.stateNumber;
		badDeferred.deferredRule = simpleRf;

		LL1AltBlock withDefAlt = new LL1AltBlock(m.factory, blockAst, Collections.singletonList(dummyAlt));
		withDefAlt.defaultArmAlt = dummyAlt; // hits line 145!

		RuleFunction guardRf = new RuleFunction(m.factory, m.g.getRule("hugeRule"));
		guardRf.code = null;
		BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g); // rf.code == null
		guardRf.code = Arrays.<SrcOp>asList(badLabel, badDecNeg, badDecHigh, badState, badDeferred, withDefAlt);
		BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g);
		assertNull(guardRf.directLl2Switches);

		// 3) BoundedLL2Lookahead 3-arg collectAfterToken (line 127) & blocked predicate in collectAfterToken (line 175)
		BuiltModel lookM = buildModel(
			"grammar Look3;\n" +
			"r : {true}? A B | A C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		DecisionState lookDs = lookM.g.atn.decisionToState.get(0);
		assertNull(BoundedLL2Lookahead.collectAfterToken(
			lookM.g.atn, lookDs.transition(0).target, lookM.g.getTokenType("A")));
		assertNotNull(BoundedLL2Lookahead.collectAfterToken(
			lookM.g.atn, lookDs.transition(1).target, lookM.g.getTokenType("A")));
	}

	@Test
	public void testBoundedLl2PrecedenceOptimizerNullLabelsAndGuards() {
		// Left-recursive rule with superClass, single recursive alt (< 2), and NullLabelTarget on colliding ops!
		BuiltModel superM = buildModel(
			"grammar PrecSup; options { superClass = org.antlr.v4.runtime.Parser; } e : e '+' e | e '*' e | A ; A:'a';",
			"-bounded-ll2");
		assertNull(((LeftRecursiveRuleFunction) superM.file.parser.funcs.get(0)).directPrecSwitch);

		BuiltModel singleAlt = buildModel(
			"grammar PrecOne; e : e '+' e | A ; A:'a';", "-bounded-ll2");
		LeftRecursiveRuleFunction oneRf = (LeftRecursiveRuleFunction) singleAlt.file.parser.funcs.get(0);
		oneRf.directPrecSwitch = null;
		BoundedLL2PrecedenceOptimizer.optimize(oneRf, singleAlt.factory, singleAlt.g,
			singleAlt.factory.getTarget(), LL1Analyzer.createSingleThreaded(singleAlt.g.atn));

		// Colliding precedence rule with NullLabelTarget on t1 (line 203) & inner LA(2) token (line 289)
		BuiltModel colM = buildModel(
			"grammar PrecNullLbl;\n" +
			"start : e EOF ;\n" +
			"e : e T0 T1 e\n" +
			"  | e T0 T2 e\n" +
			"  | e T3 e\n" +
			"  | T4\n" +
			"  ;\n" +
			"T0:'a'; T1:'b'; T2:'c'; T3:'d'; T4:'e';\n");
		LeftRecursiveRuleFunction colRf = null;
		for (RuleFunction rf : colM.file.parser.funcs) {
			if ("e".equals(rf.name) && rf instanceof LeftRecursiveRuleFunction) {
				colRf = (LeftRecursiveRuleFunction) rf;
			}
		}
		assertNotNull(colRf);
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(colM.g.atn);
		colRf.directPrecSwitch = null;
		BoundedLL2PrecedenceOptimizer.optimize(colRf, colM.factory, colM.g,
			new NullLabelTarget(colM.gen, colM.g.getTokenType("T0")), ll1);
		assertNotNull(colRf.directPrecSwitch);
		assertTrue(colRf.directPrecSwitch.ll2Arms.isEmpty());

		colRf.directPrecSwitch = null;
		// Rebuild clean model because star.alts was overwritten above
		BuiltModel colM2 = buildModel(
			"grammar PrecNullLbl2;\n" +
			"start : e EOF ;\n" +
			"e : e T0 T1 e\n" +
			"  | e T0 T2 e\n" +
			"  | e T3 e\n" +
			"  | T4\n" +
			"  ;\n" +
			"T0:'a'; T1:'b'; T2:'c'; T3:'d'; T4:'e';\n");
		LeftRecursiveRuleFunction colRf2 = null;
		for (RuleFunction rf : colM2.file.parser.funcs) {
			if ("e".equals(rf.name) && rf instanceof LeftRecursiveRuleFunction) {
				colRf2 = (LeftRecursiveRuleFunction) rf;
			}
		}
		colRf2.directPrecSwitch = null;
		BoundedLL2PrecedenceOptimizer.optimize(colRf2, colM2.factory, colM2.g,
			new NullLabelTarget(colM2.gen, colM2.g.getTokenType("T1")),
			LL1Analyzer.createSingleThreaded(colM2.g.atn));
		assertNotNull(colRf2.directPrecSwitch);
		assertTrue(colRf2.directPrecSwitch.ll2Arms.isEmpty());
	}

	@Test
	public void testLayoutCompactSwitchOutlinerAndBytecodeEstimatorBranches() {
		// Grammar exercising JavaCompactLayoutOptimizer (ArgAction, InlineOpGroup, LL1AltBlock.defaultArmAlt,
		// hasCandidateSparseSwitch, hasCandidateLl2Block), CompactSwitchOptimizer, RuleBytecodeEstimator,
		// HugeRuleArmScanner (bad altTests varName, non-synthetic Action in findSafeSplitIndex), HugeRuleOutliner!
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 40; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String gText =
			"grammar LayoutEdges;\n" +
			"start : caller[1] sparseSw ll1Opts ;\n" +
			"caller[int x] : sub[x + 1] ;\n" +
			"sub[int y] : T0 ;\n" +
			"sparseSw : T0 | T1 | T2 | T3 | (T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25 | T26 | T27 | T28 | T29 | T30 | T31 | T32 | T33 | T34 | T35) (T0 T1 | T0 T2) ;\n" +
			"ll1Opts : (T0 T1)? (T2 T3)* (T4 T5)+ ;\n" +
			toks;
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		ParserFactory pf = m.factory;

		// Estimate bytecode on every RuleFunction + on a generic Choice subclass (hits RuleBytecodeEstimator:244!)
		for (RuleFunction rf : m.file.parser.funcs) {
			assertTrue("Rule " + rf.name + " must have positive bytecode estimate",
				RuleBytecodeEstimator.estimate(rf, m.g) > 0);
			JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, rf);
			HugeRuleOutliner.optimize(rf, pf, m.g);
		}
		Choice plainChoice = new Choice(pf, null, Collections.<CodeBlockForAlt>emptyList()) { };
		assertEquals(20, RuleBytecodeEstimator.estimateOps(Collections.<SrcOp>singletonList(plainChoice), m.g));

		// Exercise JavaCompactLayoutOptimizer on ArgAction (line 490) and LL1AltBlock.defaultArmAlt containing AltBlock (line 403)
		RuleFunction callerRf = null;
		RuleFunction sparseRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("caller".equals(rf.name)) callerRf = rf;
			if ("sparseSw".equals(rf.name)) sparseRf = rf;
		}
		assertNotNull(callerRf);
		assertNotNull(sparseRf);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, null);
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(null, m.g));

		// Craft LL1AltBlock with defaultArmAlt holding an AltBlock, plus ArgAction
		GrammarAST blockAst = null;
		for (SrcOp op : sparseRf.code) {
			if (op instanceof Choice && op.ast != null && op.ast.atnState != null) {
				blockAst = op.ast;
			}
		}
		assertNotNull("Expected Choice BlockAST in sparseSw", blockAst);
		CodeBlockForAlt innerAlt = new CodeBlockForAlt(pf);
		innerAlt.ops = Collections.<SrcOp>singletonList(
			new ArgAction(pf, (ActionAST) null, "1"));
		AltBlock nestedLl2 = new AltBlock(pf, blockAst, Arrays.asList(innerAlt, innerAlt));
		CodeBlockForAlt defArm = new CodeBlockForAlt(pf);
		defArm.ops = Collections.<SrcOp>singletonList(nestedLl2);
		LL1AltBlock outerLl1 = new LL1AltBlock(pf, blockAst, Collections.singletonList(innerAlt));
		outerLl1.defaultArmAlt = defArm;

		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(outerLl1)));
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(
			Collections.<SrcOp>singletonList(new InlineOpGroup(pf, Collections.<SrcOp>singletonList(nestedLl2)))));

		// Also hit HugeRuleArmScanner with LL1AltBlock bad altTests varName, non-synthetic Action in split
		TestSetInline badTs = new TestSetInline(pf, null, IntervalSet.of(1), 64);
		badTs.varName = "_x";
		outerLl1.altTests = Collections.singletonList(badTs);
		Action twoChunkAct = new Action(pf, (ActionAST) null);
		twoChunkAct.chunks = Arrays.<ActionChunk>asList(new ActionText(null, "a;"), new ActionText(null, "b;"));
		CodeBlockForAlt splitArm = new CodeBlockForAlt(pf);
		splitArm.ops = Arrays.<SrcOp>asList(twoChunkAct, outerLl1);
		AltBlock host = new AltBlock(pf, blockAst, Collections.singletonList(splitArm));
		List<HugeRuleArmScanner.ArmCandidate> cands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(host), m.g, cands);
		assertTrue(cands.isEmpty());

		// HugeRuleOutliner null/empty guard
		HugeRuleOutliner.optimize(null, pf, m.g);
	}

	@Test
	public void testBoundedLl2OptimizerDirectMaskFastExitAndPrecedenceBranches() {
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 140; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		// 1) Direct _inMask fallback (>24 direct tokens), second large direct arm, 3-word mask failure,
		//    helper name collision via rule name AND @members, direct-only fast-exit variants
		String gText =
			"grammar Ll2DirectMask;\n" +
			"@members { int _ll2Predict_0; int _ll2Predict_1; }\n" +
			"start : twoBigMask fastExitMask fastExitAlt2 fastExitAlt1 threeColDirect simpleRule ;\n" +
			"simpleRule : T0 T1 | T0 T2 | T3 ;\n" +
			"twoBigMask : T0 T1 | T0 T2\n" +
			"           | (T10|T11|T12|T13|T14|T15|T16|T17|T18|T19|T20|T21|T22|T23|T24|T25|T26|T27|T28|T29|T30|T31|T32|T33|T34|T35)\n" +
			"           | (T36|T37|T38|T39|T40|T41|T42|T43|T44|T45|T46|T47|T48|T49|T50|T51|T52|T53|T54|T55|T56|T57|T58|T59|T60|T61)\n" +
			"           | (T62|T63|T64|T65|T66|T67|T68|T69|T70|T71|T72|T73|T74|T75|T76|T77|T78|T79|T80|T81|T82|T83|T84|T85|T86|T135)\n" +
			"           ;\n" +
			"fastExitMask : (T0 T0 T1)* (T0 T0 T2 | T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25 | T26 | T27 | T28 | T29 | T30 | T31 | T32 | T33 | T34 | T35) ;\n" +
			"fastExitAlt2 : (T0 T0 T1)? (T0 T0 T2 | T3) ;\n" +
			"fastExitAlt1 : (T0 T0 T1 | T3)? T0 T0 T2 ;\n" +
			"fastExitEof : (T0 T0 T1)? (T0 T0 T2)? ;\n" +
			"threeColDirect : T0 T0 T1 | T0 T0 T2 | T1 T1 T2 | T1 T1 T3 | T2 T2 T3 | T2 T2 T4 | T5 | T6 ;\n" +
			toks;
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		Target stdTarget = m.factory.getTarget();

		DecisionState simpleDs = null;
		DecisionState twoBigDs = null;
		DecisionState threeColDs = null;
		DecisionState fastMaskDs = null;
		DecisionState fastAlt1Ds = null;
		DecisionState fastAlt2Ds = null;
		DecisionState fastEofDs = null;
		for (DecisionState ds : m.g.atn.decisionToState) {
			if (ds == null) continue;
			String rn = m.g.getRule(ds.ruleIndex).name;
			if ("simpleRule".equals(rn) && simpleDs == null) simpleDs = ds;
			if ("twoBigMask".equals(rn) && twoBigDs == null) twoBigDs = ds;
			if ("threeColDirect".equals(rn) && threeColDs == null) threeColDs = ds;
			if ("fastExitMask".equals(rn) && ds instanceof StarLoopEntryState) fastMaskDs = ds;
			if ("fastExitAlt1".equals(rn) && fastAlt1Ds == null) fastAlt1Ds = ds;
			if ("fastExitAlt2".equals(rn) && fastAlt2Ds == null) fastAlt2Ds = ds;
			if ("fastExitEof".equals(rn) && fastEofDs == null) fastEofDs = ds;
		}
		assertNotNull(twoBigDs);
		BoundedLL2Optimizer.AnalysisResult bigRes = BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, twoBigDs, stdTarget);
		assertNotNull(bigRes);
		assertEquals(1, bigRes.directMaskCases.size());
		// With factory == null -> skips directMaskCases (L309)
		assertNotNull(BoundedLL2Optimizer.analyzeStrongSll2(null, m.g, twoBigDs, stdTarget));
		// NullLabelTarget on non-colliding direct token T3 -> L354 tokNames == null
		assertNotNull(simpleDs);
		BoundedLL2Optimizer.AnalysisResult nullDirect = BoundedLL2Optimizer.analyzeStrongSll2(
			m.factory, m.g, simpleDs, new NullLabelTarget(m.gen, m.g.getTokenType("T3")));
		assertNotNull(nullDirect);
		assertTrue(nullDirect.directCases.isEmpty());

		// Direct-only fast exit variants (L332, L333, L334, L336)
		assertNotNull(fastMaskDs);
		assertNotNull(fastAlt1Ds);
		assertNotNull(fastAlt2Ds);
		assertNotNull(fastEofDs);
		assertNotNull(threeColDs);
		BitSet syn = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(m.g);
		assertNotNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, fastMaskDs, stdTarget, syn, true));
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, fastAlt1Ds, stdTarget, syn, true));
		assertNotNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, fastAlt2Ds, stdTarget, syn, true));
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, fastEofDs, stdTarget, syn, true));
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, threeColDs, stdTarget, syn, false));

		// tryBuildMaskCase EOF-only (L618) and 3-word overflow (L623)
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, IntervalSet.of(Token.EOF), 1, "_la"));
		IntervalSet threeWords = new IntervalSet();
		threeWords.add(1);
		threeWords.add(66);
		threeWords.add(132);
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(m.factory, threeWords, 1, "_la"));

		// Structural candidate edge guards: preamble empty vs non-empty (L165), ds == null / nonGreedy (L176),
		// StarBlock transitions != 2 (L186), OptionalBlock alts mismatch / target != endState (L200), AltBlock mismatch (L203),
		// and allocateHelperName collision via reserved rule name AND @members (L639)
		CodeBlockForAlt cba = new CodeBlockForAlt(m.factory);
		GrammarAST blockAst = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("simpleRule".equals(rf.name) && rf.code != null) {
				for (SrcOp op : rf.code) {
					if (op instanceof Choice && op.ast != null) blockAst = op.ast;
				}
			}
		}
		assertNotNull(blockAst);
		// Trigger reserved.contains(base) == true for _ll2Predict_<simpleDs.decision> (L639)
		String helperBase = "_ll2Predict_" + simpleDs.decision;
		AltBlock freshSimple = new AltBlock(m.factory, blockAst, Arrays.asList(cba, cba, cba));
		freshSimple.decision = simpleDs.decision;
		freshSimple.stateNumber = simpleDs.stateNumber;
		RuleFunction helperColRf = new RuleFunction(m.factory, m.g.getRule("simpleRule"));
		helperColRf.code = Collections.<SrcOp>singletonList(freshSimple);
		m.g.rules.put(helperBase, m.g.getRule("simpleRule"));
		try {
			BoundedLL2Optimizer.optimize(helperColRf, m.factory, m.g);
			assertNotNull(helperColRf.directLl2Switches);
			assertTrue(helperColRf.directLl2Switches.get(0).helperName.startsWith(helperBase + "_"));
		}
		finally {
			m.g.rules.remove(helperBase);
		}
		AltBlock emptyPre = new AltBlock(m.factory, blockAst, Arrays.asList(cba, cba));
		emptyPre.preamble = Collections.<SrcOp>emptyList();
		emptyPre.decision = simpleDs.decision;
		emptyPre.stateNumber = simpleDs.stateNumber;
		AltBlock nonEmptyPre = new AltBlock(m.factory, blockAst, Arrays.asList(cba, cba));
		nonEmptyPre.preamble = Collections.<SrcOp>singletonList(cba);
		AltBlock altsNull = new AltBlock(m.factory, blockAst, Collections.<CodeBlockForAlt>emptyList());
		altsNull.alts = null;
		AltBlock altsEmpty = new AltBlock(m.factory, blockAst, Collections.<CodeBlockForAlt>emptyList());
		AltBlock wrongCount = new AltBlock(m.factory, blockAst, Collections.singletonList(cba));
		wrongCount.decision = simpleDs.decision;
		wrongCount.stateNumber = simpleDs.stateNumber;

		OptionalBlock optWrongCount = new OptionalBlock(m.factory, blockAst, Arrays.asList(cba, cba, cba));
		optWrongCount.decision = simpleDs.decision;
		optWrongCount.stateNumber = simpleDs.stateNumber;
		OptionalBlock optBadEnd = new OptionalBlock(m.factory, blockAst, Arrays.asList(cba, cba));
		optBadEnd.decision = simpleDs.decision;
		optBadEnd.stateNumber = simpleDs.stateNumber;

		RuleFunction guardRf = new RuleFunction(m.factory, m.g.getRule("start"));
		guardRf.code = Arrays.<SrcOp>asList(nonEmptyPre, altsNull, altsEmpty, wrongCount, optWrongCount, optBadEnd);
		BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g);
		assertNull(guardRf.directLl2Switches);

		// Temporarily test ds == null and ds.nonGreedy == true (L176) and 1-transition StarLoopEntryState (L186)
		int dIdx = simpleDs.decision;
		DecisionState savedDs = m.g.atn.decisionToState.get(dIdx);
		boolean savedNg = savedDs.nonGreedy;
		try {
			m.g.atn.decisionToState.set(dIdx, null);
			guardRf.code = Collections.<SrcOp>singletonList(emptyPre);
			BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g);

			m.g.atn.decisionToState.set(dIdx, savedDs);
			savedDs.nonGreedy = true;
			BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g);

			StarBlock realSb = null;
			for (RuleFunction rf : m.file.parser.funcs) {
				if ("fastExitMask".equals(rf.name) && rf.code != null) {
					List<SrcOp> q = new ArrayList<SrcOp>(rf.code);
					while (!q.isEmpty()) {
						SrcOp o = q.remove(q.size() - 1);
						if (o instanceof StarBlock && realSb == null) realSb = (StarBlock) o;
						if (o instanceof CodeBlockForAlt && ((CodeBlockForAlt) o).ops != null) q.addAll(((CodeBlockForAlt) o).ops);
						if (o instanceof Choice && ((Choice) o).alts != null) q.addAll(((Choice) o).alts);
					}
				}
			}
			assertNotNull(realSb);
			StarLoopEntryState oneTransStar = new StarLoopEntryState();
			oneTransStar.stateNumber = simpleDs.stateNumber;
			oneTransStar.decision = dIdx;
			oneTransStar.addTransition(new EpsilonTransition(new BasicState()));
			m.g.atn.decisionToState.set(dIdx, oneTransStar);
			StarBlock sb = new StarBlock(m.factory, realSb.ast, Collections.singletonList(cba));
			sb.decision = dIdx;
			sb.stateNumber = simpleDs.stateNumber;
			guardRf.code = Collections.<SrcOp>singletonList(sb);
			BoundedLL2Optimizer.optimize(guardRf, m.factory, m.g);
		}
		finally {
			savedDs.nonGreedy = savedNg;
			m.g.atn.decisionToState.set(dIdx, savedDs);
		}

		// Synthetic ATN for analyzeStrongSll2 look.isNil (L230), invalid token 0 (L275),
		// buildPrecedenceCollisionArm (L444, L477, L484, L497, L507)
		ATN synAtn = new ATN(ATNType.PARSER, 10);
		BasicBlockStartState synDs = new BasicBlockStartState();
		BlockEndState synEnd = new BlockEndState();
		synDs.endState = synEnd;
		BasicState deadAlt = new BasicState();
		BasicState tok0Alt = new BasicState();
		BasicState colAlt1 = new BasicState();
		BasicState colAlt2 = new BasicState();
		BasicState afterCol1 = new BasicState();
		BasicState afterCol2 = new BasicState();
		BasicState sink = new BasicState();
		addStates(synAtn, synDs, synEnd, deadAlt, tok0Alt, colAlt1, colAlt2, afterCol1, afterCol2, sink);
		tok0Alt.addTransition(new AtomTransition(sink, 0));
		colAlt1.addTransition(new AtomTransition(afterCol1, 1));
		afterCol1.addTransition(new AtomTransition(sink, 2));
		colAlt2.addTransition(new AtomTransition(afterCol2, 1));
		afterCol2.addTransition(new AtomTransition(sink, 3));
		synDs.addTransition(new EpsilonTransition(deadAlt));
		synDs.addTransition(new EpsilonTransition(colAlt1));
		ATN savedAtn = m.g.atn;
		try {
			m.g.atn = synAtn;
			assertNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, synDs, stdTarget));

			// Replace deadAlt with tok0Alt so unique has invalid token 0 (L275)
			synDs.setTransition(0, new EpsilonTransition(colAlt2));
			synDs.addTransition(new EpsilonTransition(tok0Alt));
			assertNotNull(BoundedLL2Optimizer.analyzeStrongSll2(m.factory, m.g, synDs, stdTarget));

			// buildPrecedenceCollisionArm edge branches (L444, L477, L484, L497, L507)
			BoundedLL2Optimizer.CollisionArmSpec precSpec =
				new BoundedLL2Optimizer.CollisionArmSpec(null, m.g, stdTarget, null, true);
			// competing.size() < 2 (L477)
			assertNull(BoundedLL2Optimizer.buildPrecedenceCollisionArm(
				precSpec, synDs, new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(5), IntervalSet.of(6) },
				new int[] { 2, 3, 4 }, 1, "T0"));
			// afterT1.isEmpty() (L484) because alt 2 (tok0Alt) doesn't consume token 1
			assertNull(BoundedLL2Optimizer.buildPrecedenceCollisionArm(
				precSpec, synDs, new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(5), IntervalSet.of(1) },
				new int[] { 2, 3, 4 }, 1, "T0"));
			// precedenceMode=true with factory=null succeeds for small arms (L507)
			assertNotNull(BoundedLL2Optimizer.buildPrecedenceCollisionArm(
				precSpec, synDs, new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(1), IntervalSet.of(0) },
				new int[] { 2, 3, 4 }, 1, "T0"));
			// altLa2 contains token 0 -> unique.getMinElement() <= 0 (L444)
			afterCol1.setTransition(0, new AtomTransition(sink, 0));
			assertNotNull(BoundedLL2Optimizer.buildPrecedenceCollisionArm(
				precSpec, synDs, new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(1), IntervalSet.of(0) },
				new int[] { 2, 3, 4 }, 1, "T0"));
			// altLa2 isNil (L497) when afterCol1 has 0 transitions
			afterCol1.removeTransition(0);
			assertNull(BoundedLL2Optimizer.buildPrecedenceCollisionArm(
				precSpec, synDs, new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(1), IntervalSet.of(0) },
				new int[] { 2, 3, 4 }, 1, "T0"));
		}
		finally {
			m.g.atn = savedAtn;
		}
	}

	@Test
	public void testBoundedLl2LookaheadSyntheticAtnAndStepNodeBranches() {
		// 1) buildSyntheticEmptyActionRules null/empty/negative-index/user-action guards (L69, L74)
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(null));
		BuiltModel lrM = buildModel(
			"grammar LrSyn;\n" +
			"e1 : e1 '+' e1 | A ;\n" +
			"e2 : e2 '+' { int k = 1; } e2 | A ;\n" +
			"A : 'a' ;\n");
		BitSet synRules = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(lrM.g);
		assertNotNull(synRules);
		Rule e1 = lrM.g.getRule("e1");
		int savedIdx = e1.index;
		try {
			e1.index = -1;
			assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(lrM.g));
		}
		finally {
			e1.index = savedIdx;
		}

		// 2) Synthetic ATN covering visited-dedup (L199, L216, L226, L237), RuleStopState depth (L205, L280, L302),
		//    RuleTransition ruleIndex < 0 (L307, L312, L322), allowDepth0PrecedencePred (L209),
		//    isAllowedSyntheticAction (L360), custom AbstractPredicateTransition (L373), unknown Transition (L387)
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = makeRulePair(r0Start, 0);
		RuleStartState rNegStart = new RuleStartState();
		RuleStopState rNegStop = makeRulePair(rNegStart, -1);
		BasicState entry = new BasicState();
		BasicState mid = new BasicState();
		BasicState follow = new BasicState();
		BasicState afterTok = new BasicState();
		addStates(atn, r0Start, r0Stop, rNegStart, rNegStop, entry, mid, follow, afterTok);

		// Diamond of duplicate RuleTransitions, PrecedencePredicateTransitions, and ActionTransitions
		BitSet allowed0 = new BitSet();
		allowed0.set(0);
		entry.addTransition(new PrecedencePredicateTransition(mid, 2));
		entry.addTransition(new PrecedencePredicateTransition(mid, 2)); // duplicate -> L216
		entry.addTransition(new ActionTransition(mid, 0, -1, false));
		entry.addTransition(new ActionTransition(mid, 0, -1, false));  // duplicate -> L226
		entry.addTransition(new RuleTransition(r0Start, 0, 0, follow));
		entry.addTransition(new RuleTransition(r0Start, 0, 0, follow));   // duplicate -> L237
		r0Start.addTransition(new EpsilonTransition(r0Stop));
		r0Start.addTransition(new EpsilonTransition(r0Stop));          // duplicate pop -> L199
		mid.addTransition(new AtomTransition(afterTok, 1));
		follow.addTransition(new AtomTransition(afterTok, 1));
		assertNotNull(BoundedLL2Lookahead.collectAfterToken(atn, entry, 1, allowed0, true));

		// allowDepth0PrecedencePred=true with regular PredicateTransition at depth 0 (L209 false)
		BasicState predHost = new BasicState();
		atn.addState(predHost);
		predHost.addTransition(new PredicateTransition(mid, 0, 0, false));
		assertNull(BoundedLL2Lookahead.collectAfterToken(atn, predHost, 1, allowed0, true));

		// collectAfterToken starting directly on RuleStopState with EMPTY_LOCAL (L205)
		rNegStop.addTransition(new AtomTransition(afterTok, 1));
		assertEquals(1, BoundedLL2Lookahead.collectAfterToken(atn, rNegStop, 1, allowed0, false).size());

		// computeLook on RuleStopState with EMPTY_LOCAL at depth 1 & 0 (L302) and non-empty ctx on ruleIndex=-1 (L280)
		assertTrue(BoundedLL2Lookahead.computeLook(atn, rNegStop, PredictionContext.EMPTY_LOCAL, 1, allowed0).contains(Token.EOF));
		assertTrue(BoundedLL2Lookahead.computeLook(atn, rNegStop, PredictionContext.EMPTY_LOCAL, 0, allowed0).contains(Token.EOF));
		PredictionContext nonEmptyCtx = PredictionContext.EMPTY_LOCAL.getChild(follow.stateNumber);
		assertNotNull(BoundedLL2Lookahead.computeLook(atn, rNegStop, nonEmptyCtx, 1, allowed0));
		assertNotNull(BoundedLL2Lookahead.computeLook(atn, r0Stop, nonEmptyCtx, 1, allowed0));

		// RuleTransition with ruleIndex = -1 (L307, L312, L322) + custom Transition (L387)
		BasicState negRuleCaller = new BasicState();
		atn.addState(negRuleCaller);
		negRuleCaller.addTransition(new RuleTransition(rNegStart, -1, 0, follow));
		rNegStart.addTransition(new Transition(rNegStop) {
			@Override public int getSerializationType() { return Transition.ATOM; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		assertNotNull(BoundedLL2Lookahead.computeLook(atn, negRuleCaller, PredictionContext.EMPTY_LOCAL, 0, allowed0));

		// isAllowedSyntheticAction branches (L360): actionIndex >= 0, ruleIndex < 0, bit unset
		BasicState act1 = new BasicState();
		BasicState act2 = new BasicState();
		BasicState act3 = new BasicState();
		addStates(atn, act1, act2, act3);
		act1.addTransition(new ActionTransition(afterTok, 0, 0, false));
		act2.addTransition(new ActionTransition(afterTok, -1, -1, false));
		act3.addTransition(new ActionTransition(afterTok, 1, -1, false));
		assertNull(BoundedLL2Lookahead.computeLook(atn, act1, PredictionContext.EMPTY_LOCAL, 0, allowed0));
		assertNull(BoundedLL2Lookahead.computeLook(atn, act2, PredictionContext.EMPTY_LOCAL, 0, allowed0));
		assertNull(BoundedLL2Lookahead.computeLook(atn, act3, PredictionContext.EMPTY_LOCAL, 0, allowed0));

		// isBlockedPredicate at depth 1 with custom AbstractPredicateTransition (L373)
		BasicState customPredState = new BasicState();
		atn.addState(customPredState);
		customPredState.addTransition(new AbstractPredicateTransition(afterTok) {
			@Override public int getSerializationType() { return Transition.PREDICATE; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		assertNull(BoundedLL2Lookahead.computeLook(atn, customPredState, PredictionContext.EMPTY_LOCAL, 1, allowed0));

		// StepNode.equals with null ctx vs non-null ctx (L416)
		BoundedLL2Lookahead.StepNode snNull = new BoundedLL2Lookahead.StepNode(entry, null, 0);
		BoundedLL2Lookahead.StepNode snCtx = new BoundedLL2Lookahead.StepNode(entry, PredictionContext.EMPTY_LOCAL, 0);
		BoundedLL2Lookahead.StepNode snCtx2 = new BoundedLL2Lookahead.StepNode(entry, nonEmptyCtx, 0);
		assertFalse(snNull.equals(snCtx));
		assertFalse(snCtx.equals(snCtx2));
		assertTrue(snNull.equals(new BoundedLL2Lookahead.StepNode(entry, null, 0)));
	}

	@Test
	public void testLayoutEstimatorArmScannerAndOutputModelOptimizerDeepBranches() {
		BuiltModel m = buildModel(
			"grammar DeepOpt;\n" +
			"start : (A B | C D) (A B | A C)+ A ;\n" +
			"e : e '+' e #add | A #atom | B #bAtom ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n", "-bounded-ll2");
		ParserFactory pf = m.factory;
		RuleFunction startRf = m.file.parser.funcs.get(0);
		GrammarAST blockAst = null;
		GrammarAST plusRootAst = null;
		MatchToken realMatch = null;
		List<SrcOp> stk = new ArrayList<SrcOp>(startRf.code);
		while (!stk.isEmpty()) {
			SrcOp op = stk.remove(stk.size() - 1);
			if (op instanceof Choice && !(op instanceof PlusBlock) && op.ast != null && blockAst == null) blockAst = op.ast;
			if (op instanceof PlusBlock && op.ast != null && plusRootAst == null) plusRootAst = op.ast;
			if (op instanceof MatchToken && realMatch == null) realMatch = (MatchToken) op;
			if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) stk.addAll(((CodeBlockForAlt) op).ops);
			if (op instanceof Choice && ((Choice) op).alts != null) stk.addAll(((Choice) op).alts);
		}
		assertNotNull(blockAst);
		assertNotNull(plusRootAst);
		assertNotNull(realMatch);

		// 1) JavaCompactLayoutOptimizer: ArgAction in mightReachHugeLimit (L489-490), budget overflow (L441),
		//    MatchSet expr==null (L498), LL1AltBlock altLook==null (L461), empty ops/locals/labels/argExprs (L103,121,230,254,273,286,289,344,389-390)
		CodeBlockForAlt cba = new CodeBlockForAlt(pf);
		cba.omitBraces = true;
		cba.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		realMatch.labels = Collections.<Decl>emptyList();
		GrammarAST setAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
		setAst.atnState = new BasicState();
		setAst.atnState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(1, 2)));
		MatchSet msNullExpr = new MatchSet(pf, setAst);
		msNullExpr.expr = null;
		GrammarAST ruleRefAst = new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "start"));
		ruleRefAst.atnState = new BasicState();
		ruleRefAst.atnState.addTransition(new RuleTransition(m.g.atn.ruleToStartState[0], 0, 0, new BasicState()));
		InvokeRule irEmpty = new InvokeRule(pf, ruleRefAst, null);
		irEmpty.argExprsChunks = Collections.<ActionChunk>emptyList();
		irEmpty.labels = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		cba.ops = Arrays.<SrcOp>asList(realMatch, msNullExpr, irEmpty);

		AltBlock defAb = new AltBlock(pf, blockAst, Collections.singletonList(cba));
		defAb.compactTwoAlt = true;
		defAb.deferredRule = startRf;
		AltBlock defLrAb = new AltBlock(pf, blockAst, Collections.singletonList(cba));
		defLrAb.compactTwoAlt = true;
		defLrAb.deferredLeftRecRule = startRf;
		RuleFunction layoutRf = new RuleFunction(pf, m.g.getRule("start"));
		layoutRf.hasLookaheadBlock = true;
		layoutRf.code = Collections.<SrcOp>emptyList();
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layoutRf);
		layoutRf.code = Arrays.<SrcOp>asList(defAb, defLrAb);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layoutRf);

		OptionalBlock optLabeled = new OptionalBlock(pf, blockAst, Collections.singletonList(cba));
		optLabeled.label = new Decl(pf, "lbl", "Token lbl");
		OptionalBlock optEmptyPre = new OptionalBlock(pf, blockAst, Collections.singletonList(cba));
		optEmptyPre.preamble = Collections.<SrcOp>emptyList();
		OptionalBlock optNonEmptyPre = new OptionalBlock(pf, blockAst, Collections.singletonList(cba));
		optNonEmptyPre.preamble = Collections.<SrcOp>singletonList(cba);
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Arrays.<SrcOp>asList(optLabeled, optNonEmptyPre)));
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(optEmptyPre)));

		LL1AltBlock ll1NullLook = new LL1AltBlock(pf, blockAst, Collections.singletonList(cba));
		ll1NullLook.altTests = Collections.<TestSetInline>emptyList();
		ll1NullLook.altLook = null;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(ll1NullLook), m.g));

		ArgAction argOp = new ArgAction(pf, (ActionAST) null, "1");
		Action hugeFinally = new Action(pf, (ActionAST) null);
		char[] bigBuf = new char[13000];
		Arrays.fill(bigBuf, 'a');
		hugeFinally.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, new String(bigBuf)));
		layoutRf.finallyAction = null;
		layoutRf.code = Arrays.<SrcOp>asList(null, argOp, msNullExpr, ll1NullLook);
		assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(layoutRf));
		layoutRf.finallyAction = hugeFinally;
		assertTrue(JavaCompactLayoutOptimizer.mightReachHugeLimit(layoutRf));

		// 2) RuleBytecodeEstimator (L165, 258, 268, 273, 274, 279, 286, 297, 329)
		assertEquals(0, RuleBytecodeEstimator.estimateOp(argOp, m.g));
		LL1AltBlock ll1NullAlts = new LL1AltBlock(pf, blockAst, Collections.singletonList(cba));
		ll1NullAlts.alts = null;
		ll1NullAlts.altLook = null;
		ll1NullAlts.decision = -1;
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1NullAlts, null) > 0);
		LL1AltBlock ll1EmptyLook = new LL1AltBlock(pf, blockAst, Arrays.asList(cba, cba));
		ll1EmptyLook.decision = 0;
		List<IntervalSet[]> savedLook = m.g.decisionLOOK;
		try {
			m.g.decisionLOOK = Collections.singletonList(new IntervalSet[] { null, new IntervalSet() });
			assertTrue(RuleBytecodeEstimator.estimateOp(ll1EmptyLook, m.g) > 0);
			ll1EmptyLook.decision = 5;
			assertTrue(RuleBytecodeEstimator.estimateOp(ll1EmptyLook, m.g) > 0);
			m.g.decisionLOOK = null;
			ll1EmptyLook.decision = 0;
			assertTrue(RuleBytecodeEstimator.estimateOp(ll1EmptyLook, m.g) > 0);
		}
		finally {
			m.g.decisionLOOK = savedLook;
		}

		// 3) HugeRuleArmScanner (L114, 124-125, 146, 179, 205, 261, 346, 372)
		CodeBlockForAlt armWithPre = new CodeBlockForAlt(pf);
		armWithPre.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		armWithPre.preamble = Collections.<SrcOp>singletonList(realMatch);
		armWithPre.ops = Collections.<SrcOp>singletonList(realMatch);
		CodeBlockForAlt armTemplateAct = new CodeBlockForAlt(pf);
		Action tplAct = new Action(pf, (ActionAST) null);
		tplAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, new ST("x")));
		armTemplateAct.ops = Arrays.<SrcOp>asList(tplAct, argOp, new CaptureNextToken(pf, "t"), new Sync(pf, null, null, 0, null));
		CodeBlockForAlt armChoiceAndOther = new CodeBlockForAlt(pf);
		PlusBlock plusSub = new PlusBlock(pf, plusRootAst, Collections.singletonList(cba));
		Choice unknownChoice = new Choice(pf, blockAst, Collections.singletonList(cba)) { };
		armChoiceAndOther.ops = Arrays.<SrcOp>asList(
			new ThrowNoViableAlt(pf, blockAst, IntervalSet.of(1)), plusSub, unknownChoice);
		// Huge arm (> MAX_HELPER_BYTES) with NO nested candidates (L146 out.size() == before)
		List<SrcOp> manyMatches = new ArrayList<SrcOp>(300);
		for (int i = 0; i < 300; i++) {
			manyMatches.add(realMatch);
		}
		CodeBlockForAlt hugeFlatArm = new CodeBlockForAlt(pf);
		hugeFlatArm.ops = manyMatches;
		PlusBlock multiAltPlus = new PlusBlock(pf, plusRootAst, Arrays.asList(armWithPre, armTemplateAct, armChoiceAndOther, hugeFlatArm));
		List<HugeRuleArmScanner.ArmCandidate> scanned = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Arrays.<SrcOp>asList(multiAltPlus, plusSub), m.g, scanned);
		assertFalse(scanned.isEmpty());

		// 4) JavaOutputModelOptimizer & LeftRecursiveOutputModelSupport custom-template guards
		Target noCompactSyncTarget = new JavaTarget(m.gen) {
			@Override public boolean supportsCompactSyncLa() { return false; }
			@Override public boolean supportsDirectPrecedenceSwitch() { return false; }
			@Override public boolean supportsBoundedLL2Dispatch() { return false; }
		};
		CodeGenerator customGen = new CodeGenerator(m.g) {
			@Override public Target getTarget() { return noCompactSyncTarget; }
		};
		ParserFactory customPf = new ParserFactory(customGen);
		OutputModelController customCtrl = new OutputModelController(customPf);
		customPf.setController(customCtrl);
		assertNotNull(customCtrl.buildParserOutputModel(false));

		// LeftRecursiveOutputModelSupport: custom STGroup omitting useFusedRecAlt, omitPrevCtx, isListLabel
		BuiltModel lrListM = buildModel(
			"grammar LrCustomTpl;\n" +
			"e : a+=e '+' a+=e #add | A #atom | B #bAtom ;\n" +
			"A:'a'; B:'b';\n");
		final STGroupString minimalGrp = new STGroupString(
			"recRuleDeferredAltInit(ctxName, decState, hasLabel) ::= \"<ctxName>\"\n" +
			"recRuleReplaceContext(ctxName) ::= \"<ctxName>\"\n" +
			"recRuleSetStopToken() ::= \"stop\"\n" +
			"recRuleSetPrevCtx() ::= \"prev\"\n" +
			"recRuleLabeledAltStartAction(ruleName, currentAltLabel, label, ctxName) ::= \"<ruleName>\"\n" +
			"recRuleAltStartAction(ruleName, label, ctxName) ::= \"<ruleName>\"\n");
		CodeGenerator minTplGen = new CodeGenerator(lrListM.g) {
			@Override public org.stringtemplate.v4.STGroup getTemplates() { return minimalGrp; }
		};
		ParserFactory minPf = new ParserFactory(minTplGen);
		OutputModelController minCtrl = new OutputModelController(minPf);
		minPf.setController(minCtrl);
		LeftRecursiveRule lrRule = (LeftRecursiveRule) lrListM.g.getRule("e");
		LeftRecursiveRuleFunction lrFunc = new LeftRecursiveRuleFunction(minPf, lrRule);
		minCtrl.pushCurrentRule(lrFunc);
		LeftRecursiveOutputModelSupport.buildLeftRecursiveRuleFunction(minCtrl, lrRule, lrFunc);
		minCtrl.popCurrentRule();
		assertFalse(lrFunc.omitPrevCtx);
	}
}
