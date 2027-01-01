/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SetTransition;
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
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-5 branch-completion sweep across {@link CompactSwitchOptimizer},
 * {@link JavaCompactLayoutOptimizer}, {@link HugeRuleArmScanner},
 * {@link BoundedLL2Optimizer}, {@link BoundedLL2PrecedenceOptimizer},
 * {@link BoundedLL2Lookahead}, and {@link RuleBytecodeEstimator}.
 */
public class TestCovCodegenIter5OptimizersAndLint {

	private static final class BuiltModel {
		final Tool tool;
		final Grammar g;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, Grammar g, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.g = g;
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
		return new BuiltModel(tool, g, pf, file);
	}

	@Test
	public void testCompactSwitchLayoutAndHugeRuleArmScannerBranchSweep() {
		String gText =
			"grammar OptBranches;\n" +
			"start : fourSw optSingle starSingle plusSingle starAtn plusAtn optAtn ;\n" +
			"fourSw : A B | B C | C D | D E ;\n" +
			"optSingle : (A B)? ;\n" +
			"starSingle : (C D)* ;\n" +
			"plusSingle : (E F)+ ;\n" +
			"starAtn : (A B | A C)* A D ;\n" +
			"plusAtn : (A B | A C)+ A D ;\n" +
			"optAtn : (A B | A C)? A D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f';\n";
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		ParserFactory pf = m.factory;

		LL1AltBlock realFour = null;
		StarBlock realStar = null;
		OptionalBlock realOpt = null;
		PlusBlock realPlus = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			List<SrcOp> st = new ArrayList<SrcOp>(rf.code);
			while (!st.isEmpty()) {
				SrcOp op = st.remove(st.size() - 1);
				if (op == null) continue;
				if (op.getClass() == LL1AltBlock.class && realFour == null) realFour = (LL1AltBlock) op;
				if (op.getClass() == StarBlock.class && realStar == null) realStar = (StarBlock) op;
				if (op.getClass() == OptionalBlock.class && realOpt == null) realOpt = (OptionalBlock) op;
				if (op.getClass() == PlusBlock.class && realPlus == null) realPlus = (PlusBlock) op;
				if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) st.addAll(((CodeBlockForAlt) op).ops);
				else if (op instanceof Choice && ((Choice) op).alts != null) st.addAll(((Choice) op).alts);
			}
		}
		assertNotNull(realFour);
		assertNotNull(realStar);
		assertNotNull(realOpt);
		assertNotNull(realPlus);

		// 1) CompactSwitchOptimizer guard branches (59, 86, 89, 92, 97, 109, 115, 118, 122, 133, 216)
		RuleFunction rf = new RuleFunction(pf, m.g.getRule("fourSw"));
		rf.code = null;
		CompactSwitchOptimizer.optimize(rf, pf, m.g); // function.code == null
		CompactSwitchOptimizer.optimize(rf, pf, null); // g == null

		CodeBlockForAlt emptyAlt = new CodeBlockForAlt(pf);
		emptyAlt.ops = Collections.<SrcOp>emptyList();
		LL1AltBlock badTests = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt, emptyAlt, emptyAlt));
		badTests.altTests = Collections.singletonList(new TestSetInline(pf, null, IntervalSet.of(1), 64));

		LL1AltBlock badFewAlts = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt));
		badFewAlts.altLook = Arrays.asList(new String[] { "A" }, new String[] { "B" });

		LL1AltBlock badLookSize = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt, emptyAlt, emptyAlt));
		badLookSize.altLook = Arrays.asList(new String[] { "A" }, new String[] { "B" });

		LL1AltBlock badDecNeg = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt, emptyAlt, emptyAlt));
		badDecNeg.altLook = Arrays.asList(new String[] { "A" }, new String[] { "B" }, new String[] { "C" }, new String[] { "D" });
		badDecNeg.decision = -1;

		LL1AltBlock badDecHigh = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt, emptyAlt, emptyAlt));
		badDecHigh.altLook = badDecNeg.altLook;
		badDecHigh.decision = 99999;

		LL1AltBlock withDef = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, null));
		withDef.defaultArmAlt = emptyAlt;

		rf.code = Arrays.<SrcOp>asList(badTests, badFewAlts, badLookSize, badDecNeg, badDecHigh, withDef);
		CompactSwitchOptimizer.optimize(rf, pf, m.g);

		// decisionLOOK containing null array and null/nil IntervalSet element (lines 122, 133!)
		List<IntervalSet[]> savedLook = m.g.decisionLOOK;
		try {
			List<IntervalSet[]> customLook = new ArrayList<IntervalSet[]>(savedLook);
			int idxNullArr = customLook.size();
			customLook.add(null);
			int idxShortArr = customLook.size();
			customLook.add(new IntervalSet[] { IntervalSet.of(1) });
			int idxNullElem = customLook.size();
			customLook.add(new IntervalSet[] { IntervalSet.of(1), null, IntervalSet.of(2), IntervalSet.of(3) });
			int idxNilElem = customLook.size();
			customLook.add(new IntervalSet[] { IntervalSet.of(1), new IntervalSet(), IntervalSet.of(2), IntervalSet.of(3) });
			m.g.decisionLOOK = customLook;

			for (int d : new int[] { idxNullArr, idxShortArr, idxNullElem, idxNilElem }) {
				LL1AltBlock blk = new LL1AltBlock(pf, realFour.ast, Arrays.asList(emptyAlt, emptyAlt, emptyAlt, emptyAlt));
				blk.altLook = badDecNeg.altLook;
				blk.decision = d;
				rf.code = Collections.<SrcOp>singletonList(blk);
				CompactSwitchOptimizer.optimize(rf, pf, m.g);
				assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(rf.code, m.g));
			}
			m.g.decisionLOOK = null;
			CompactSwitchOptimizer.optimize(rf, pf, m.g);
			assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(rf.code, m.g));
		}
		finally {
			m.g.decisionLOOK = savedLook;
		}

		// 2) JavaCompactLayoutOptimizer: hasCandidateLl2Block (labeled / preamble StarBlock & OptionalBlock),
		//    mightReachHugeLimit hitting budget >= 6000 short-circuit + finallyAction + exceptions!
		StarBlock labeledStar = new StarBlock(pf, realStar.ast, Arrays.asList(emptyAlt));
		labeledStar.label = new Decl(pf, "s", "Token s");
		OptionalBlock preOpt = new OptionalBlock(pf, realOpt.ast, Arrays.asList(emptyAlt));
		preOpt.preamble = Collections.<SrcOp>singletonList(new Action(pf, (ActionAST) null));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Arrays.<SrcOp>asList(labeledStar, preOpt)));

		RuleFunction hugeBudgetRf = new RuleFunction(pf, m.g.getRule("fourSw"));
		Action bigAct = new Action(pf, (ActionAST) null);
		StringBuilder bigTxt = new StringBuilder(14000);
		for (int i = 0; i < 14000; i++) bigTxt.append('x');
		bigAct.chunks = Collections.<ActionChunk>singletonList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, bigTxt.toString()));
		hugeBudgetRf.finallyAction = bigAct;
		hugeBudgetRf.code = Arrays.<SrcOp>asList(bigAct, bigAct);
		assertTrue(JavaCompactLayoutOptimizer.mightReachHugeLimit(hugeBudgetRf));

		// 3) HugeRuleArmScanner: PlusBlock 1-alt vs 2-alt (line 115), OptionalBlock 1-alt vs 2-alt,
		//    and requireFusedLa(null, info) (line 362!) via LL1OptionalBlockSingleAlt without fusedSyncLaVar
		List<CodeBlockForAlt> savedPlusAlts = realPlus.alts;
		try {
			realPlus.alts = Arrays.asList(emptyAlt, emptyAlt);
			List<HugeRuleArmScanner.ArmCandidate> cands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
			HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(realPlus), m.g, cands);
			assertTrue(cands.isEmpty());
		}
		finally {
			realPlus.alts = savedPlusAlts;
		}
		// RuleBytecodeEstimator on null/empty & StarBlock/OptionalBlock/PlusBlock/AltBlock with directLl2
		assertTrue(RuleBytecodeEstimator.estimateOps(Arrays.<SrcOp>asList(realStar, realOpt, realPlus, badTests), m.g) > 0);
	}

	@Test
	public void testBoundedLl2OptimizerPrecedenceAndLookaheadBranchSweep() {
		// 1) BoundedLL2Lookahead: buildSyntheticEmptyActionRules(null), StepNode.equals all field mismatches (lines 366-368!),
		//    addTerminalTokens on RangeTransition & SetTransition(null)
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(null));

		BasicState st1 = new BasicState();
		st1.stateNumber = 1;
		BasicState st2 = new BasicState();
		st2.stateNumber = 2;
		PredictionContext ctx1 = PredictionContext.EMPTY_LOCAL;
		PredictionContext ctx2 = ctx1.getChild(99);
		BoundedLL2Lookahead.StepNode snBase = new BoundedLL2Lookahead.StepNode(st1, ctx1, 1);
		BoundedLL2Lookahead.StepNode snSame = new BoundedLL2Lookahead.StepNode(st1, ctx1, 1);
		assertEquals(snBase, snBase);
		assertEquals(snBase, snSame);
		assertEquals(snBase.hashCode(), snSame.hashCode());
		assertNotEquals(snBase, "str");
		assertNotEquals(snBase, new BoundedLL2Lookahead.StepNode(st1, ctx1, 2)); // depth mismatch
		assertNotEquals(snBase, new BoundedLL2Lookahead.StepNode(st2, ctx1, 1)); // state mismatch
		assertNotEquals(snBase, new BoundedLL2Lookahead.StepNode(st1, ctx2, 1)); // ctx mismatch
		assertNotEquals(new BoundedLL2Lookahead.StepNode(st1, null, 1), snBase); // null ctx mismatch

		// RangeTransition and SetTransition(null) in walkLook via tiny synthetic ATN
		ATN synAtn = new ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 10);
		BasicState a0 = new BasicState(); a0.stateNumber = 0;
		BasicState a1 = new BasicState(); a1.stateNumber = 1;
		a0.addTransition(new RangeTransition(a1, 2, 4));
		a0.addTransition(new SetTransition(a1, null));
		synAtn.states.add(a0);
		synAtn.states.add(a1);
		IntervalSet look = BoundedLL2Lookahead.computeLook(synAtn, a0, PredictionContext.EMPTY_LOCAL, 0, null);
		assertNotNull(look);
		assertTrue(look.contains(2) && look.contains(3) && look.contains(4));

		// 2) BoundedLL2Optimizer: isStructuralCandidate false branches (preamble non-empty, alts empty, directLl2 != null,
		//    StarBlock with directPrecSwitch != null, OptionalBlock/AltBlock mismatched nAlts)
		BuiltModel m = buildModel(
			"grammar Ll2GuardSweep;\n" +
			"start : alt2 opt2 star2 prec ;\n" +
			"alt2 : A B | A C ;\n" +
			"opt2 : (A B | A C)? ;\n" +
			"star2 : (A B | A C)* ;\n" +
			"prec : prec '+' prec | prec '*' prec | A ;\n" +
			"A:'a'; B:'b'; C:'c';\n", "-bounded-ll2");
		ParserFactory pf = m.factory;
		RuleFunction alt2Rf = null;
		LeftRecursiveRuleFunction precRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("alt2".equals(rf.name)) alt2Rf = rf;
			if ("prec".equals(rf.name) && rf instanceof LeftRecursiveRuleFunction) precRf = (LeftRecursiveRuleFunction) rf;
		}
		assertNotNull(alt2Rf);
		assertNotNull(precRf);

		// optimize(rf, pf, null) and g.atn == null
		BoundedLL2Optimizer.optimize(alt2Rf, pf, null);
		ATN savedAtn = m.g.atn;
		try {
			m.g.atn = null;
			BoundedLL2Optimizer.optimize(alt2Rf, pf, m.g);
			BoundedLL2PrecedenceOptimizer.optimize(precRf, pf, m.g, pf.getTarget(), null);
		}
		finally {
			m.g.atn = savedAtn;
		}

		// BoundedLL2PrecedenceOptimizer: non-1-size code, non-CodeBlockForOuterMostAlt, hasOnlySyntheticEmptyActions
		Rule rAlt2 = m.g.getRule("alt2");
		List<ActionAST> savedRuleActs = rAlt2.actions;
		try {
			rAlt2.actions = null;
			assertTrue(BoundedLL2PrecedenceOptimizer.hasOnlySyntheticEmptyActions(rAlt2));
			rAlt2.actions = Collections.<ActionAST>singletonList(null);
			assertTrue(BoundedLL2PrecedenceOptimizer.hasOnlySyntheticEmptyActions(rAlt2));
			rAlt2.actions = Collections.<ActionAST>singletonList(
				new org.antlr.v4.tool.ast.PredAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, "true")));
			assertTrue(BoundedLL2PrecedenceOptimizer.hasOnlySyntheticEmptyActions(rAlt2));
		}
		finally {
			rAlt2.actions = savedRuleActs;
		}

		LeftRecursiveRuleFunction badPrec = new LeftRecursiveRuleFunction(pf, (org.antlr.v4.tool.LeftRecursiveRule) m.g.getRule("prec"));
		badPrec.code = Collections.<SrcOp>emptyList();
		BoundedLL2PrecedenceOptimizer.optimize(badPrec, pf, m.g, pf.getTarget(), LL1Analyzer.createSingleThreaded(m.g.atn));
		badPrec.code = Collections.<SrcOp>singletonList(new Action(pf, (ActionAST) null));
		BoundedLL2PrecedenceOptimizer.optimize(badPrec, pf, m.g, pf.getTarget(), LL1Analyzer.createSingleThreaded(m.g.atn));
		assertNull(badPrec.directPrecSwitch);
	}
}
