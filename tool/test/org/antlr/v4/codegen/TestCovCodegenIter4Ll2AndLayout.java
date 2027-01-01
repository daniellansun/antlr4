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
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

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
			assertTrue(RuleBytecodeEstimator.estimate(rf, m.g) >= 0);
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
}
