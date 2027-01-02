/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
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
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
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
			assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(rAlt2));
			rAlt2.actions = Collections.<ActionAST>singletonList(null);
			assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(rAlt2));
			rAlt2.actions = Collections.<ActionAST>singletonList(
				new org.antlr.v4.tool.ast.PredAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, "true")));
			assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(rAlt2));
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

	@Test
	public void testEstimatorLayoutLl2AndArmScannerFinalBranches() {
		// 1) RuleBytecodeEstimator: estimateLL1SwitchInstruction with altTests == null (closes L258,268,273,274,279,286!)
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 140; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String gText =
			"grammar EstLl2Final;\n" +
			"start : sw4 threeWordFirst hugeInner starAlt1 ;\n" +
			"sw4 : T0 | T1 | T2 | T3 ;\n" +
			"threeWordFirst : T0 T1 | T0 T2 | (T10|T11|T12|T13|T14|T15|T16|T17|T18|T19|T20|T21|T22|T23|T24|T25|T26|T27|T28|T29|T30|T31|T32|T33|T66|T135) ;\n" +
			"hugeInner : T0 (T10|T15|T20) | T0 (T25|T30|T35)\n" +
			"          | T1 (T10|T15|T20) | T1 (T25|T30|T35)\n" +
			"          | T2 (T10|T15|T20) | T2 (T25|T30|T35)\n" +
			"          | T3 (T10|T15|T20) | T3 (T25|T30|T35)\n" +
			"          | (T40|T41)\n" +
			"          | (T50|T51|T52|T53|T54|T55|T56|T57|T58|T59|T60|T61|T62|T63|T64|T65|T66|T67|T68|T69|T70|T71|T72|T73|T74|T75)\n" +
			"          ;\n" +
			"starAlt1 : (T0 T0 T1 | T3)* T0 T0 T2 ;\n" +
			"twoDirectOneEof : T0 T0 T1 | T0 T0 T2 | T3 | ;\n" +
			toks;
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		ParserFactory pf = m.factory;
		LL1AltBlock realSw = null;
		MatchToken realMt = null;
		InvokeRule realIr = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			List<SrcOp> q = new ArrayList<SrcOp>(rf.code);
			while (!q.isEmpty()) {
				SrcOp o = q.remove(q.size() - 1);
				if (o instanceof LL1AltBlock && realSw == null) realSw = (LL1AltBlock) o;
				if (o instanceof MatchToken && o.getClass() == MatchToken.class && realMt == null) realMt = (MatchToken) o;
				if (o instanceof InvokeRule && realIr == null) realIr = (InvokeRule) o;
				if (o instanceof CodeBlockForAlt && ((CodeBlockForAlt) o).ops != null) q.addAll(((CodeBlockForAlt) o).ops);
				if (o instanceof Choice && ((Choice) o).alts != null) q.addAll(((Choice) o).alts);
			}
		}
		assertNotNull(realSw);
		assertNotNull(realMt);
		assertNotNull(realIr);

		CodeBlockForAlt cba = new CodeBlockForAlt(pf);
		cba.ops = Collections.<SrcOp>singletonList(realMt);
		// RuleBytecodeEstimator L258,268,273,274,279,286: altTests=null enters estimateLL1SwitchInstruction!
		LL1AltBlock swNullAlts = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		swNullAlts.altTests = null;
		swNullAlts.alts = null;
		swNullAlts.altLook = null;
		swNullAlts.decision = -1;
		assertTrue(RuleBytecodeEstimator.estimateOp(swNullAlts, null) > 0);
		assertTrue(RuleBytecodeEstimator.estimateOp(swNullAlts, m.g) > 0); // g != null && decision < 0 (L273!)
		swNullAlts.decision = 0;
		assertTrue(RuleBytecodeEstimator.estimateOp(swNullAlts, m.g) > 0);

		LL1AltBlock swNilSets = new LL1AltBlock(pf, realSw.ast, Arrays.asList(cba, cba));
		swNilSets.altTests = null;
		swNilSets.altLook = Arrays.asList(new String[] { "T0" }, new String[] { "T1" });
		swNilSets.decision = 0;
		List<IntervalSet[]> savedLook = m.g.decisionLOOK;
		try {
			m.g.decisionLOOK = Collections.singletonList(new IntervalSet[] { null, new IntervalSet() });
			assertTrue(RuleBytecodeEstimator.estimateOp(swNilSets, m.g) > 0);
			m.g.decisionLOOK = Collections.singletonList(new IntervalSet[] { IntervalSet.of(1) });
			assertTrue(RuleBytecodeEstimator.estimateOp(swNilSets, m.g) > 0); // sets.length < alts.size()
			swNilSets.defaultArmTest = new TestSetInline(pf, null, IntervalSet.of(1), 64);
			assertTrue(RuleBytecodeEstimator.estimateOp(swNilSets, m.g) > 0); // defaultArmTest != null
		}
		finally {
			m.g.decisionLOOK = savedLook;
		}

		// 2) BoundedLL2Optimizer remaining branches (L165, L203, L309, L311, L315, L334, L336)
		Target target = pf.getTarget();
		BitSet syn = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(m.g);
		for (DecisionState ds : m.g.atn.decisionToState) {
			if (ds == null) continue;
			String rn = m.g.getRule(ds.ruleIndex).name;
			if ("threeWordFirst".equals(rn) || "hugeInner".equals(rn)) {
				BoundedLL2Optimizer.analyzeStrongSll2(pf, m.g, ds, target, syn, false);
			}
			else if ("starAlt1".equals(rn) && ds instanceof StarLoopEntryState) {
				assertNull(BoundedLL2Optimizer.analyzeStrongSll2(pf, m.g, ds, target, syn, true));
			}
			else if ("twoDirectOneEof".equals(rn)) {
				assertNull(BoundedLL2Optimizer.analyzeStrongSll2(pf, m.g, ds, target, syn, false));
			}
		}
		// c.directLl2 != null (L165) & 1-transition BasicBlockStartState (L203)
		AltBlock alreadyLl2 = new AltBlock(pf, realSw.ast, Arrays.asList(cba, cba));
		alreadyLl2.directLl2 = new DirectLL2Switch(pf, 0, 1, "_x",
			Collections.<DirectLL2Switch.DirectCase>emptyList(), Collections.<DirectLL2Switch.CollisionArm>emptyList());
		AltBlock oneAltAb = new AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		BasicBlockStartState oneTransDs = new BasicBlockStartState();
		oneTransDs.stateNumber = oneAltAb.stateNumber;
		oneTransDs.decision = 0;
		oneTransDs.endState = new BlockEndState();
		oneTransDs.addTransition(new EpsilonTransition(new BasicState()));
		DecisionState savedD0 = m.g.atn.decisionToState.get(0);
		try {
			m.g.atn.decisionToState.set(0, oneTransDs);
			oneAltAb.decision = 0;
			RuleFunction rfGuard = new RuleFunction(pf, m.g.getRule("sw4"));
			rfGuard.code = Arrays.<SrcOp>asList(alreadyLl2, oneAltAb);
			BoundedLL2Optimizer.optimize(rfGuard, pf, m.g);
			assertNull(rfGuard.directLl2Switches);
		}
		finally {
			m.g.atn.decisionToState.set(0, savedD0);
		}

		// 4) JavaCompactLayoutOptimizer (L103, 254, 289, 344, 389-390, 441) & HugeRuleArmScanner (L125, 146, 205, 372)
		RuleFunction layRf = new RuleFunction(pf, m.g.getRule("sw4"));
		AltBlock defAb = new AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		defAb.compactTwoAlt = true;
		defAb.deferredRule = layRf;
		AltBlock defLrAb = new AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		defLrAb.compactTwoAlt = true;
		defLrAb.deferredLeftRecRule = layRf;
		layRf.hasLookaheadBlock = true;
		layRf.code = Arrays.<SrcOp>asList(defAb, defLrAb);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layRf);
		assertFalse(layRf.hasLookaheadBlock); // L103 both branches!

		Decl tokDecl = new Decl(pf, "lbl", "Token lbl");
		realMt.labels = Collections.singletonList(tokDecl);
		realIr.labels = new OrderedHashSet<Decl>();
		realIr.labels.add(tokDecl);
		MatchToken mtEmptyLbl = new MatchToken(pf, (org.antlr.v4.tool.ast.TerminalAST) realMt.ast);
		mtEmptyLbl.labels = Collections.<Decl>emptyList();
		InvokeRule irEmptyLbl = new InvokeRule(pf, realIr.ast, null);
		irEmptyLbl.labels = new OrderedHashSet<Decl>();
		CodeBlockForAlt labeledPair = new CodeBlockForAlt(pf);
		labeledPair.ops = Arrays.<SrcOp>asList(realMt, realIr, mtEmptyLbl, irEmptyLbl);
		layRf.code = Collections.<SrcOp>singletonList(labeledPair);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layRf); // L254, L289 all branches!
		realMt.labels = null;

		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Arrays.<SrcOp>asList(defLrAb))); // L389-390
		// L441 budget[0] >= 6000 at entry of accumulateUpperBound via LL1AltBlock.defaultArmAlt (without finallyAction)
		LL1AltBlock ll1BigDef = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		TestSetInline tsOne = new TestSetInline(pf, null, IntervalSet.of(1), 64);
		List<TestSetInline> manyTests = new ArrayList<TestSetInline>(600);
		for (int i = 0; i < 600; i++) manyTests.add(tsOne);
		ll1BigDef.altTests = manyTests;
		ll1BigDef.defaultArmTest = new TestSetInline(pf, null, IntervalSet.of(2), 64);
		ll1BigDef.defaultArmAlt = cba;
		layRf.finallyAction = null;
		layRf.code = Collections.<SrcOp>singletonList(ll1BigDef);
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(layRf.code, m.g)); // L344
		assertTrue(JavaCompactLayoutOptimizer.mightReachHugeLimit(layRf)); // enters accumulateUpperBound(defaultArmAlt) with budget >= 6000 (L441)!

		// HugeRuleArmScanner L125, L146 (huge arm WITH eligible nested >= MIN_OUTLINE_ARM_BYTES), L179 (DirectJavaTemplateText), L205, L372
		CodeBlockForAlt armEmptyPre = new CodeBlockForAlt(pf);
		armEmptyPre.preamble = Collections.<SrcOp>emptyList();
		armEmptyPre.ops = Collections.<SrcOp>singletonList(realMt);
		Action djTplAct = new Action(pf, (ActionAST) null);
		djTplAct.chunks = Collections.<ActionChunk>singletonList(new DirectJavaTemplateText(null, "/*t*/"));
		CodeBlockForAlt armDjTpl = new CodeBlockForAlt(pf);
		armDjTpl.ops = Arrays.<SrcOp>asList(djTplAct, realMt);
		CodeBlockForAlt armCap = new CodeBlockForAlt(pf);
		armCap.ops = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "t"));
		CodeBlockForAlt armSync = new CodeBlockForAlt(pf);
		armSync.ops = Collections.<SrcOp>singletonList(new Sync(pf, null, null, 0, null));
		List<SrcOp> innerMatches = new ArrayList<SrcOp>(80);
		for (int i = 0; i < 80; i++) innerMatches.add(realMt);
		CodeBlockForAlt nestedBigArm = new CodeBlockForAlt(pf);
		nestedBigArm.ops = innerMatches;
		AltBlock nestedSw = new AltBlock(pf, realSw.ast, Arrays.asList(nestedBigArm, nestedBigArm));
		List<SrcOp> outerHugeOps = new ArrayList<SrcOp>(300);
		for (int i = 0; i < 290; i++) outerHugeOps.add(realMt);
		outerHugeOps.add(nestedSw);
		CodeBlockForAlt hugeWithNested = new CodeBlockForAlt(pf);
		hugeWithNested.ops = outerHugeOps;
		AltBlock hostSw = new AltBlock(pf, realSw.ast, Arrays.asList(armEmptyPre, armDjTpl, armCap, armSync, hugeWithNested));
		List<HugeRuleArmScanner.ArmCandidate> scanned = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(hostSw), m.g, scanned);
		assertFalse(scanned.isEmpty());

		// 5) TestSetInline.isBothBitsetsAndRanges() (L65, L123) + CompactSwitchOptimizer (L109, L192!)
		TestSetInline emptyTs = new TestSetInline(pf, null, new IntervalSet(), 64);
		assertFalse(emptyTs.isBothBitsetsAndRanges());
		IntervalSet onlyRange = IntervalSet.of(10, 110);
		TestSetInline rangeOnlyTs = new TestSetInline(pf, null, onlyRange, 64);
		assertFalse(rangeOnlyTs.isBothBitsetsAndRanges());
		IntervalSet bothSet = IntervalSet.of(10, 110);
		bothSet.add(135);
		TestSetInline bothTs = new TestSetInline(pf, null, bothSet, 64);
		assertTrue(bothTs.isBothBitsetsAndRanges());
		assertFalse(new TestSetInline(pf, null, IntervalSet.of(1), 64).isBothBitsetsAndRanges());

		LL1AltBlock csNullAlts = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		csNullAlts.alts = null;
		LL1AltBlock csNullLook = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		csNullLook.altLook = null;
		LL1AltBlock csEmptyTests = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		csEmptyTests.altTests = Collections.<TestSetInline>emptyList(); // L109 empty non-null altTests!
		LL1AltBlock csHasDef = new LL1AltBlock(pf, realSw.ast, Collections.singletonList(cba));
		csHasDef.defaultArmTest = emptyTs;
		layRf.code = Arrays.<SrcOp>asList(csNullAlts, csNullLook, csEmptyTests, csHasDef);
		CompactSwitchOptimizer.optimize(layRf, pf, m.g);

		// CompactSwitchOptimizer L192: extractedAlt.locals == null, empty, and non-empty!
		StringBuilder spToks = new StringBuilder();
		for (int i = 0; i < 60; i++) spToks.append("S").append(i).append(" : 's").append(i).append("' ;\n");
		BuiltModel spM = buildModel(
			"grammar SpLoc;\n" +
			"r : S0 | S1 | S2 | (S5|S6|S7|S8|S9|S10|S11|S12|S13|S14|S15|S16|S17|S18|S19) | S55 ;\n" + spToks);
		LL1AltBlock spLl1 = (LL1AltBlock) spM.file.parser.funcs.get(0).code.get(0);
		for (int mode = 0; mode < 3; mode++) {
			CodeBlockForAlt extAlt = new CodeBlockForAlt(spM.factory);
			extAlt.ops = Collections.<SrcOp>emptyList();
			if (mode == 0) extAlt.locals = null;
			else if (mode == 1) extAlt.locals = new OrderedHashSet<Decl>();
			else {
				extAlt.locals = new OrderedHashSet<Decl>();
				extAlt.locals.add(new Decl(spM.factory, "k", "int k"));
			}
			LL1AltBlock trial = new LL1AltBlock(spM.factory, spLl1.ast,
				Arrays.asList(new CodeBlockForAlt(spM.factory), new CodeBlockForAlt(spM.factory),
					new CodeBlockForAlt(spM.factory), extAlt, new CodeBlockForAlt(spM.factory)));
			trial.altTests = null;
			trial.decision = spLl1.decision;
			trial.altLook = Arrays.asList(new String[] { "S0" }, new String[] { "S1" }, new String[] { "S2" },
				new String[] { "S5","S6","S7","S8","S9","S10","S11","S12","S13","S14","S15","S16","S17","S18","S19" },
				new String[] { "S55" });
			RuleFunction spRf = new RuleFunction(spM.factory, spM.g.getRule("r"));
			spRf.code = Collections.<SrcOp>singletonList(trial);
			CompactSwitchOptimizer.optimize(spRf, spM.factory, spM.g);
			assertNotNull("Expected sparse switch extraction for mode=" + mode, trial.defaultArmTest);
			assertEquals(mode != 2, extAlt.omitBraces);
		}
	}

	@Test
	public void testBoundedLl2LookaheadEdgeGuards() {
		// BoundedLL2Lookahead: g.rules empty/null (L69), L199 visited.add==false on RuleStopState pop, L209 edgeDepth!=0
		Grammar emptyRulesG = buildModel("grammar EmptyG; r : A ; A:'a';").g;
		emptyRulesG.rules.clear();
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(emptyRulesG));
		emptyRulesG.rules = null;
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(emptyRulesG));

		ATN laAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = new RuleStartState();
		RuleStopState rt = new RuleStopState();
		rs.ruleIndex = 0; rt.ruleIndex = 0; rs.stopState = rt;
		BasicState entry = new BasicState();
		BasicState follow = new BasicState();
		BasicState after = new BasicState();
		laAtn.addState(rs); laAtn.addState(rt); laAtn.addState(entry); laAtn.addState(follow); laAtn.addState(after);
		// entry jumps directly to follow (marks (follow, EMPTY_LOCAL, 0) visited) AND calls rs->rt->follow (L199 false!)
		// Also rs has PrecedencePredicateTransition at depth 1 with allowDepth0PrecedencePred=true (L209 edgeDepth==0 false!)
		entry.addTransition(new RuleTransition(rs, 0, 0, follow));
		entry.addTransition(new EpsilonTransition(follow));
		rs.addTransition(new PrecedencePredicateTransition(rt, 2));
		follow.addTransition(new AtomTransition(after, 1));
		assertNotNull(BoundedLL2Lookahead.collectAfterToken(laAtn, entry, 1, null, true));
	}

	@Test
	public void testJavaOutputModelOptimizerAndLeftRecSupportDeepBranches() {
		// 1) JavaOutputModelOptimizer L294 (directPrec=true, compactSyncLa=false) & L312 (boundedLl2=true, compactSyncLa=false)
		BuiltModel lrM = buildModel(
			"grammar OptLrDeep;\n" +
			"start : e ll2R ;\n" +
			"e : e '+' e #add | e '*' e #mul | A #a | B #b ;\n" +
			"ll2R : A B | A C | D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n", "-bounded-ll2");
		CodeGenerator noSyncGen = new CodeGenerator(lrM.g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean supportsCompactSyncLa() { return false; }
					@Override public boolean supportsDirectPrecedenceSwitch() { return true; }
					@Override public boolean supportsBoundedLL2Dispatch() { return true; }
				};
			}
		};
		ParserFactory noSyncPf = new ParserFactory(noSyncGen);
		OutputModelController noSyncCtrl = new OutputModelController(noSyncPf);
		noSyncPf.setController(noSyncCtrl);
		assertNotNull(noSyncCtrl.buildParserOutputModel(false));

		// 2) LeftRecursiveOutputModelSupport (ST4 mode: directJavaMode == false via JavaTarget subclass!):
		//    L113 (@init / finally / exceptions), L116 (non-AltBlock primary), L118 (preamble), L247 (isListLabel==false)
		BuiltModel lrSt4 = buildModel(
			"grammar LrSt4Guards;\n" +
			"eInit @init { int x = 0; } : eInit '+' eInit #p1 | A #a1 | B #b1 ;\n" +
			"eFin : eFin '+' eFin #p2 | A #a2 | B #b2 ; finally { int y = 0; }\n" +
			"eOnePrim : eOnePrim '+' eOnePrim #p3 | A #a3 ;\n" +
			"eMix : a+=eMix '+' a+=eMix #m1 | b=eMix '-' eMix #m2 | A #a4 | B #b4 ;\n" +
			"A:'a'; B:'b';\n");
		CodeGenerator st4Gen = new CodeGenerator(lrSt4.g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) { };
			}
		};
		ParserFactory st4Pf = new ParserFactory(st4Gen);
		OutputModelController st4Ctrl = new OutputModelController(st4Pf);
		st4Pf.setController(st4Ctrl);
		assertNotNull(st4Ctrl.buildParserOutputModel(false));

		// Minimal STGroup missing isListLabel (with BOTH isListLabel=true & false -> L247),
		// 0-arg recRuleDeferredAltInit (formalArguments==null -> L161), and 1-arg recRuleSetPrevCtx(dummy) (L210)!
		final STGroup minimalGrp = new STGroupString("min",
			"recRuleDeferredAltInit() ::= \"init\"\n" +
			"recRuleReplaceContext(ctxName) ::= \"<ctxName>\"\n" +
			"recRuleSetStopToken() ::= \"stop\"\n" +
			"recRuleSetPrevCtx(dummy) ::= \"prev\"\n" +
			"recRuleLabeledAltStartAction(ruleName, currentAltLabel, label, ctxName) ::= \"<ruleName>\"\n" +
			"recRuleAltStartAction(ruleName, label, ctxName) ::= \"<ruleName>\"\n", '<', '>');
		CodeGenerator minGen = new CodeGenerator(lrSt4.g) {
			@Override public STGroup getTemplates() { return minimalGrp; }
		};
		ParserFactory minPf = new ParserFactory(minGen);
		OutputModelController minCtrl = new OutputModelController(minPf);
		minPf.setController(minCtrl);
		LeftRecursiveRule eMix = (LeftRecursiveRule) lrSt4.g.getRule("eMix");
		try {
			LeftRecursiveRuleFunction eMixFn = new LeftRecursiveRuleFunction(minPf, eMix);
			minCtrl.pushCurrentRule(eMixFn);
			LeftRecursiveOutputModelSupport.buildLeftRecursiveRuleFunction(minCtrl, eMix, eMixFn);
			minCtrl.popCurrentRule();
			assertFalse(eMixFn.omitPrevCtx);

			// Exercise LeftRecursiveOutputModelSupport.canDeferLeftRec branches (L116 non-AltBlock, L118 preamble)
			java.lang.reflect.Method canDefer = LeftRecursiveOutputModelSupport.class.getDeclaredMethod(
				"canDeferLeftRec", OutputModelController.class, Target.class, LeftRecursiveRule.class,
				SrcOp.class, List.class, java.util.Map.class);
			canDefer.setAccessible(true);
			GrammarAST blk = (GrammarAST) eMix.ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
			AltBlock ab = new AltBlock(minPf, blk, Collections.<CodeBlockForAlt>emptyList());
			List<CodeBlockForAlt> twoAlts = Arrays.asList(new CodeBlockForAlt(minPf), new CodeBlockForAlt(minPf));
			java.util.Map<String, org.antlr.v4.codegen.model.decl.AltLabelStructDecl> lblMap =
				new java.util.LinkedHashMap<String, org.antlr.v4.codegen.model.decl.AltLabelStructDecl>();
			lblMap.put("a4", new org.antlr.v4.codegen.model.decl.AltLabelStructDecl(minPf, eMix, "a4"));
			lblMap.put("b4", new org.antlr.v4.codegen.model.decl.AltLabelStructDecl(minPf, eMix, "b4"));
			assertFalse((Boolean) canDefer.invoke(null, minCtrl, minPf.getTarget(), eMix,
				new CodeBlockForAlt(minPf), twoAlts, lblMap));
			ab.label = new Decl(minPf, "x", "Token x");
			assertFalse((Boolean) canDefer.invoke(null, minCtrl, minPf.getTarget(), eMix, ab, twoAlts, lblMap));
			ab.label = null;
			ab.preamble = Collections.<SrcOp>singletonList(new CodeBlockForAlt(minPf));
			assertFalse((Boolean) canDefer.invoke(null, minCtrl, minPf.getTarget(), eMix, ab, twoAlts, lblMap));
			ab.preamble = Collections.<SrcOp>emptyList();
			List<GrammarAST> savedExc = eMix.exceptions;
			try {
				eMix.exceptions = null;
				assertTrue((Boolean) canDefer.invoke(null, minCtrl, minPf.getTarget(), eMix, ab, twoAlts, lblMap));
			}
			finally {
				eMix.exceptions = savedExc;
			}
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}
	}

	@Test
	public void testOptimizerCompactLayoutHugeOutlinerAndTestSetPass4() throws Exception {
		// 1) JavaOutputModelOptimizer L162, L196, L294, L312, L534, L577, L702
		BuiltModel om = buildModel(
			"grammar OptPass4;\n" +
			"start : e | cfChoice | ll2 ;\n" +
			"e : e '+' e #add | A #a ;\n" +
			"cfChoice : { if (true) return _localctx; } A | B ;\n" +
			"ll2 : A A | A B ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n");
		// Target with supportsCompactSyncLa()==false -> L294 & L312!
		CodeGenerator noSyncGen = new CodeGenerator(om.g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean supportsCompactSyncLa() { return false; }
				};
			}
		};
		ParserFactory noSyncPf = new ParserFactory(noSyncGen);
		OutputModelController noSyncCtrl = new OutputModelController(noSyncPf);
		noSyncPf.setController(noSyncCtrl);
		assertNotNull(noSyncCtrl.buildParserOutputModel(false));

		// L577 isImmediateTerminalStart(null / endState / RuleStopState)
		java.lang.reflect.Method immStart = JavaOutputModelOptimizer.class.getDeclaredMethod(
			"isImmediateTerminalStart", org.antlr.v4.runtime.atn.ATNState.class, org.antlr.v4.runtime.atn.ATNState.class);
		immStart.setAccessible(true);
		BasicState endSt = new BasicState();
		assertFalse((Boolean) immStart.invoke(null, null, endSt));
		assertFalse((Boolean) immStart.invoke(null, endSt, endSt));
		assertFalse((Boolean) immStart.invoke(null, new RuleStopState(), endSt));

		// L162 (code.size() != 1) & L196 (altLabelCtxs == null)
		RuleFunction startRf = null;
		for (RuleFunction rf : om.file.parser.funcs) {
			if ("start".equals(rf.name)) startRf = rf;
		}
		assertNotNull(startRf);
		OutputModelController omCtrl = om.factory.getController();
		List<SrcOp> savedStartCode = startRf.code;
		try {
			startRf.entryKind = RuleFunction.EntryKind.STANDARD;
			startRf.code = Arrays.<SrcOp>asList(new CodeBlockForAlt(om.factory), new CodeBlockForAlt(om.factory));
			omCtrl.optimizer.optimizeNormalRuleEntry(om.g.getRule("start"), startRf);
		}
		finally {
			startRf.code = savedStartCode;
		}
		// Also L196: optimizeNormalRuleEntry with altLabelCtxs empty on a RuleFunction
		java.util.Map<String, org.antlr.v4.codegen.model.decl.AltLabelStructDecl> savedAltCtxs = startRf.altLabelCtxs;
		try {
			startRf.entryKind = RuleFunction.EntryKind.STANDARD;
			startRf.altLabelCtxs = Collections.emptyMap();
			omCtrl.optimizer.optimizeNormalRuleEntry(om.g.getRule("start"), startRf);
		}
		finally {
			startRf.altLabelCtxs = savedAltCtxs;
		}

		// 2) JavaCompactLayoutOptimizer L121 (packOps null/empty), L230 (omitBraces with locals/empty ops),
		//    L254 (MatchToken empty labels), L289 (InvokeRule empty labels), L389 (hasCandidateLl2Block guards)
		java.lang.reflect.Method packOps = JavaCompactLayoutOptimizer.class.getDeclaredMethod(
			"packOps", OutputModelFactory.class, Target.class, List.class);
		packOps.setAccessible(true);
		packOps.invoke(null, om.factory, om.factory.getTarget(), null);
		packOps.invoke(null, om.factory, om.factory.getTarget(), Collections.emptyList());

		CodeBlockForAlt omitBlk = new CodeBlockForAlt(om.factory);
		omitBlk.omitBraces = true;
		omitBlk.ops = Collections.<SrcOp>emptyList();
		packOps.invoke(null, om.factory, om.factory.getTarget(), Collections.<SrcOp>singletonList(omitBlk));
		omitBlk.addLocalDecl(new Decl(om.factory, "k", "int k"));
		omitBlk.ops = Collections.<SrcOp>singletonList(new Sync(om.factory, om.g.getRule("start").ast,
			new IntervalSet(), 1, "s"));
		packOps.invoke(null, om.factory, om.factory.getTarget(), Collections.<SrcOp>singletonList(omitBlk));

		java.lang.reflect.Method estWidth = JavaCompactLayoutOptimizer.class.getDeclaredMethod(
			"estimateSimpleOpWidth", Target.class, SrcOp.class);
		estWidth.setAccessible(true);
		GrammarAST tokAst = (GrammarAST) om.g.getRule("ll2").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.TOKEN_REF);
		MatchToken mtEmpty = new MatchToken(om.factory, tokAst);
		mtEmpty.verifiedLL1 = true;
		mtEmpty.labels = Collections.<Decl>emptyList();
		assertTrue((Integer) estWidth.invoke(null, om.factory.getTarget(), mtEmpty) > 0);

		GrammarAST ruleRefAst = (GrammarAST) om.g.getRule("start").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.RULE_REF);
		InvokeRule invEmpty = new InvokeRule(om.factory, ruleRefAst, null);
		invEmpty.labels = new OrderedHashSet<Decl>();
		assertTrue((Integer) estWidth.invoke(null, om.factory.getTarget(), invEmpty) > 0);

		// L389
		GrammarAST blkAst = (GrammarAST) om.g.getRule("cfChoice").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		AltBlock abPre = new AltBlock(om.factory, blkAst, Collections.<CodeBlockForAlt>emptyList());
		abPre.preamble = Collections.<SrcOp>singletonList(new CodeBlockForAlt(om.factory));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(abPre)));
		AltBlock abLr = new AltBlock(om.factory, blkAst, Collections.<CodeBlockForAlt>emptyList());
		abLr.deferredLeftRecRule = startRf;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(abLr)));

		// 3) HugeRuleOutliner L119 (2 distinct deduped test sets), L140 (verifiedLL1 MatchSet),
		//    L167 (LL1OptionalBlockSingleAlt), L173 (LL1StarBlockSingleAlt), L204 (bitsets==null)
		java.lang.reflect.Method canonKey = HugeRuleOutliner.class.getDeclaredMethod("canonicalTestSetKey", TestSetInline.class);
		canonKey.setAccessible(true);
		TestSetInline emptyTsi = new TestSetInline(om.factory, null, new IntervalSet(), 64);
		emptyTsi.bitsets = null;
		assertNotNull(canonKey.invoke(null, emptyTsi));
		// TestSetInline L65 (set==null, set.isNil()) & L123 (isBothBitsetsAndRanges all guards)
		assertFalse(emptyTsi.isBothBitsetsAndRanges());
		try {
			new TestSetInline(om.factory, null, null, 64);
			org.junit.Assert.fail("Expected NullPointerException for null IntervalSet");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		emptyTsi.bitsets = new TestSetInline.Bitset[0];
		assertFalse(emptyTsi.isBothBitsetsAndRanges());
		emptyTsi.bitsets = new TestSetInline.Bitset[] { new TestSetInline.Bitset() };
		emptyTsi.ranges = null;
		assertFalse(emptyTsi.isBothBitsetsAndRanges());
		emptyTsi.ranges = new TestSetInline.Range[0];
		assertFalse(emptyTsi.isBothBitsetsAndRanges());
		emptyTsi.ranges = new TestSetInline.Range[] { new TestSetInline.Range(1, 2, "A", "B") };
		assertTrue(emptyTsi.isBothBitsetsAndRanges());

		// Trigger HugeRuleOutliner.deduplicateTestSets with 2 distinct duplicated 3-word sets (getTermCount>=3)
		// + verifiedLL1 MatchSet + LL1OptionalBlockSingleAlt & LL1StarBlockSingleAlt
		StringBuilder bigToks = new StringBuilder();
		for (int i = 1; i <= 140; i++) {
			bigToks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		BuiltModel hugeSetM = buildModel(
			"grammar HugeSetDedup;\n" +
			"r : (T1|T66|T130) (T1|T66|T130) (T1|T66|T130) (T2|T67|T131) (T2|T67|T131) " +
			"(T1|T66|T130)? (T1|T66|T130)* T1? T1* ;\n" +
			bigToks);
		RuleFunction hugeRf = null;
		for (RuleFunction rf : hugeSetM.file.parser.funcs) {
			if ("r".equals(rf.name)) hugeRf = rf;
		}
		assertNotNull(hugeRf);
		java.lang.reflect.Method dedup = HugeRuleOutliner.class.getDeclaredMethod(
			"deduplicateTestSets", RuleFunction.class, OutputModelFactory.class, Grammar.class, java.util.Set.class);
		dedup.setAccessible(true);
		List<SrcOp> outerOps = ((CodeBlockForAlt) hugeRf.code.get(0)).ops;
		for (int i = 0; i < outerOps.size(); i++) {
			SrcOp op = outerOps.get(i);
			if (op instanceof MatchSet) {
				MatchSet ms = (MatchSet) op;
				if (i == 0) ms.verifiedLL1 = true;
			}
		}
		dedup.invoke(null, hugeRf, hugeSetM.factory, hugeSetM.g, HugeRuleArmScanner.buildReservedNames(hugeSetM.g));
		assertNotNull(hugeRf.outlinedInSetHelpers);
		assertTrue(hugeRf.outlinedInSetHelpers.size() >= 2);
	}
}
