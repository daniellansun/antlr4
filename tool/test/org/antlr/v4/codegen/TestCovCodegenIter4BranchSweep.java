/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.ArgAction;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-4 high-density branch-completion sweep across
 * {@link FlatCstChoiceEmitter}, {@link CompactSwitchOptimizer},
 * {@link JavaCompactLayoutOptimizer}, {@link HugeRuleArmScanner},
 * {@link FlatCstEligibilityAnalyzer}, {@link BoundedLL2Optimizer}, and
 * {@link RuleBytecodeEstimator}.
 */
public class TestCovCodegenIter4BranchSweep {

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

	private static RuleFunction findRule(ParserFile pf, String name) {
		for (RuleFunction rf : pf.parser.funcs) {
			if (name.equals(rf.name)) {
				return rf;
			}
		}
		return null;
	}

	@Test
	public void testFlatCstChoiceEmitterVerifiedOpAndCompactSwitchOptimizerBranches() throws Exception {
		// 1) FlatCstChoiceEmitter findFlatVerifiedFirstOp with a REAL 6-alt LL1AltBlock decisionLOOK!
		//    Ensures decisionLOOK.get(dec) has 6 valid IntervalSet entries so every arm enters findFlatVerifiedFirstOp!
		String gText =
			"grammar ChoiceSix;\n" +
			"start : sixAlts ;\n" +
			"sixAlts : T0 | T1 | T2 | T3 | (T4 | T5) | T6 ;\n" +
			"T0:'a'; T1:'b'; T2:'c'; T3:'d'; T4:'e'; T5:'f'; T6:'g';\n";
		BuiltModel m = buildModel(gText, "-flat-cst");
		ParserFactory pf = m.factory;
		RuleFunction sixRf = findRule(m.file, "sixAlts");
		assertNotNull(sixRf);

		LL1AltBlock realSix = null;
		MatchToken realMt = null;
		MatchSet realMs = null;
		List<SrcOp> stack = new ArrayList<SrcOp>(sixRf.code);
		while (!stack.isEmpty()) {
			SrcOp op = stack.remove(stack.size() - 1);
			if (op == null) continue;
			if (op instanceof LL1AltBlock && realSix == null) realSix = (LL1AltBlock) op;
			if (op instanceof MatchToken && op.getClass() == MatchToken.class && realMt == null) realMt = (MatchToken) op;
			if (op instanceof MatchSet && realMs == null) realMs = (MatchSet) op;
			if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) stack.addAll(((CodeBlockForAlt) op).ops);
			else if (op instanceof Choice && ((Choice) op).alts != null) stack.addAll(((Choice) op).alts);
		}
		assertNotNull(realSix);
		assertNotNull(realMt);
		assertNotNull(realMs);

		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();

		CodeBlockForAlt armRecOp = new CodeBlockForAlt(pf);
		armRecOp.flatRecOpAltNum = 1;
		armRecOp.ops = Collections.<SrcOp>singletonList(realMt);

		CodeBlockForAlt armInline = new CodeBlockForAlt(pf);
		armInline.ops = Collections.<SrcOp>singletonList(
			new InlineOpGroup(pf, Collections.<SrcOp>singletonList(realMt)));

		CodeBlockForAlt armNullOps = new CodeBlockForAlt(pf);
		armNullOps.ops = null;

		CodeBlockForAlt armAllSkip = new CodeBlockForAlt(pf);
		armAllSkip.ops = Collections.<SrcOp>singletonList(emptyAct);

		CodeBlockForAlt armMatchSet = new CodeBlockForAlt(pf);
		armMatchSet.ops = Collections.<SrcOp>singletonList(realMs);

		CodeBlockForAlt armMismatchTok = new CodeBlockForAlt(pf);
		armMismatchTok.ops = Collections.<SrcOp>singletonList(realMt);

		LL1OptionalBlock sixOpt = new LL1OptionalBlock(pf, realSix.ast,
			Arrays.asList(armRecOp, armInline, armNullOps, armAllSkip, armMatchSet, armMismatchTok));
		sixOpt.decision = realSix.decision;
		sixOpt.altLook = Arrays.asList(
			new String[] { "T0" }, new String[] { "T1" }, new String[] { "T2" },
			new String[] { "T3" }, new String[] { "T4", "T5" }, new String[] { "T6" });

		EmitContext ctx = new EmitContext(m.file.parser, m.g, sixRf, false);
		StringWriter sw = new StringWriter();
		FlatCstChoiceEmitter.emitLL1OptionalBlock(new DirectJavaWriter(sw, "\n", -1), ctx, sixOpt);
		assertTrue(sw.toString().contains("switch ("));

		// decision < 0 and decision >= size -> getFlatVerifiedLookSets returns null (line 395)
		sixOpt.decision = -1;
		FlatCstChoiceEmitter.emitLL1OptionalBlock(new DirectJavaWriter(new StringWriter(), "\n", -1), ctx, sixOpt);
		sixOpt.decision = 99999;
		FlatCstChoiceEmitter.emitLL1OptionalBlock(new DirectJavaWriter(new StringWriter(), "\n", -1), ctx, sixOpt);

		// 2) CompactSwitchOptimizer lines 155 & 162 + guard branches!
		//    - 210 tokens:
		//      * smallArms: 10 alts of 3 tokens each across 1..205 -> lookupBytes >= 200, bestSize=3 < MIN_GIANT_ARM_LABELS (line 155!)
		//      * wideWords: 4 alts, bestArm has 12 tokens spread across 4 disjoint 64-bit words -> costWords*3 >= 12 (line 162!)
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 210; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String csoGrammar =
			"grammar CsoEdges;\n" +
			"smallArms : (T1 | T20 | T40) | (T2 | T21 | T41) | (T3 | T22 | T42) | (T4 | T23 | T43)\n" +
			"          | (T5 | T24 | T44) | (T6 | T25 | T45) | (T7 | T26 | T46) | (T8 | T27 | T47)\n" +
			"          | (T9 | T28 | T190) | (T10 | T29 | T205) ;\n" +
			"wideWords : (T1 | T2 | T3 | T66 | T67 | T68 | T130 | T131 | T132 | T194 | T195 | T196)\n" +
			"          | (T10 | T11 | T12 | T13 | T14)\n" +
			"          | (T20 | T21 | T22 | T23 | T24)\n" +
			"          | (T30 | T31 | T32 | T33 | T34 | T208) ;\n" +
			toks;
		BuiltModel csoM = buildModel(csoGrammar);
		CompactSwitchOptimizer.optimize(null, csoM.factory, csoM.g);
		RuleFunction smallRf = findRule(csoM.file, "smallArms");
		RuleFunction wideRf = findRule(csoM.file, "wideWords");
		assertNotNull(smallRf);
		assertNotNull(wideRf);
		CompactSwitchOptimizer.optimize(smallRf, csoM.factory, csoM.g);
		CompactSwitchOptimizer.optimize(wideRf, csoM.factory, csoM.g);
	}

	@Test
	public void testJavaCompactLayoutHugeScannerAndEligibilityAnalyzerBranchMatrix() {
		String gText =
			"grammar BranchMatrix;\n" +
			"start : a[1] b c d ;\n" +
			"a[int p] : A B ;\n" +
			"b : (A | B | C) (D B)? (E C)* (F D)+ ;\n" +
			"c : (A B | A C) (A B | A C | A D) (A B | A C)* (A B | A C)+ ;\n" +
			"d : A B | C D | E F | G H ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f'; G:'g'; H:'h';\n";
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		ParserFactory pf = m.factory;

		// 1) JavaCompactLayoutOptimizer.mightReachHugeLimit across ArgAction (line 490!),
		//    Action(null chunks & non-ActionText chunk), TestSetInline(null), LL1AltBlock(altTests & defaultArmTest),
		//    LL1OptionalBlockSingleAlt, LL1StarBlockSingleAlt, LL1PlusBlockSingleAlt, MatchSet, InlineOpGroup!
		RuleFunction bRf = findRule(m.file, "b");
		RuleFunction cRf = findRule(m.file, "c");
		RuleFunction dRf = findRule(m.file, "d");
		assertNotNull(bRf);
		assertNotNull(cRf);
		assertNotNull(dRf);

		ArgAction argAct = new ArgAction(pf, (ActionAST) null, "x");
		argAct.chunks = Arrays.<ActionChunk>asList(new ActionText(null, "abc"), new LocalRef(null, "p"));
		Action nullChunkAct = new Action(pf, (ActionAST) null);
		nullChunkAct.chunks = null;

		GrammarAST realBlkAst = null;
		LL1OptionalBlockSingleAlt realOpt1 = null;
		LL1StarBlockSingleAlt realStar1 = null;
		LL1PlusBlockSingleAlt realPlus1 = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(rf));
			List<SrcOp> st = new ArrayList<SrcOp>(rf.code);
			while (!st.isEmpty()) {
				SrcOp op = st.remove(st.size() - 1);
				if (op == null) continue;
				if (realBlkAst == null && op instanceof Choice && op.ast != null
						&& op.ast.atnState instanceof org.antlr.v4.runtime.atn.BlockStartState) {
					realBlkAst = op.ast;
				}
				if (op instanceof LL1OptionalBlockSingleAlt && realOpt1 == null) realOpt1 = (LL1OptionalBlockSingleAlt) op;
				if (op instanceof LL1StarBlockSingleAlt && realStar1 == null) realStar1 = (LL1StarBlockSingleAlt) op;
				if (op instanceof LL1PlusBlockSingleAlt && realPlus1 == null) realPlus1 = (LL1PlusBlockSingleAlt) op;
				if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) st.addAll(((CodeBlockForAlt) op).ops);
				else if (op instanceof Choice && ((Choice) op).alts != null) st.addAll(((Choice) op).alts);
			}
		}
		assertNotNull(realBlkAst);

		RuleFunction synthRf = new RuleFunction(pf, m.g.getRule("a"));
		CodeBlockForAlt arm = new CodeBlockForAlt(pf);
		arm.ops = Arrays.<SrcOp>asList(argAct, nullChunkAct,
			new InlineOpGroup(pf, Collections.<SrcOp>singletonList(argAct)));
		LL1AltBlock ll1WithTests = new LL1AltBlock(pf, realBlkAst, Collections.singletonList(arm));
		TestSetInline tsBad = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		tsBad.varName = "_notLa";
		ll1WithTests.altTests = Collections.singletonList(tsBad);
		ll1WithTests.defaultArmTest = tsBad;
		ll1WithTests.defaultArmAlt = arm;
		synthRf.code = Arrays.<SrcOp>asList(null, argAct, nullChunkAct, ll1WithTests);
		assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(synthRf));

		// Also exercise hasCandidateSparseSwitch & hasCandidateLl2Block rejection branches
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(ll1WithTests), m.g));
		LL1AltBlock ll1SmallLook = new LL1AltBlock(pf, realBlkAst, Arrays.asList(arm, arm, arm, arm));
		ll1SmallLook.altLook = null;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(ll1SmallLook), m.g));
		ll1SmallLook.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"});
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>singletonList(ll1SmallLook), m.g));

		AltBlock labeledAlt = new AltBlock(pf, realBlkAst, Arrays.asList(arm, arm));
		labeledAlt.label = new Decl(pf, "lbl", "Token lbl");
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(labeledAlt)));

		// 2) HugeRuleArmScanner remaining lines 131, 288, 308, 319, 362:
		//    - empty arm after findSafeSplitIndex (line 131: splitIdx >= arm.ops.size()!)
		//    - LL1OptionalBlockSingleAlt / LL1StarBlockSingleAlt / LL1PlusBlockSingleAlt with bad TestSetInline varName (288, 308, 319!)
		//    - requireFusedLa(null, info) (line 362!)
		Action synAction = new Action(pf, (ActionAST) null);
		synAction.chunks = Collections.<ActionChunk>singletonList(new DirectJavaTemplateText(null, "ctx"));
		CodeBlockForAlt onlySynArm = new CodeBlockForAlt(pf);
		onlySynArm.ops = Collections.<SrcOp>singletonList(synAction);

		assertNotNull("Expected LL1OptionalBlockSingleAlt in rule b", realOpt1);
		assertNotNull("Expected LL1StarBlockSingleAlt in rule b", realStar1);
		assertNotNull("Expected LL1PlusBlockSingleAlt in rule b", realPlus1);

		List<CodeBlockForAlt> scanArms = new ArrayList<CodeBlockForAlt>();
		scanArms.add(onlySynArm);
		SrcOp savedExpr = realOpt1.expr;
		try {
			realOpt1.expr = tsBad;
			CodeBlockForAlt a1 = new CodeBlockForAlt(pf);
			a1.ops = Collections.<SrcOp>singletonList(realOpt1);
			scanArms.add(a1);
			AltBlock wrap = new AltBlock(pf, realBlkAst, scanArms);
			List<HugeRuleArmScanner.ArmCandidate> out = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
			HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(wrap), m.g, out);
			assertTrue(out.isEmpty());
		}
		finally {
			realOpt1.expr = savedExpr;
		}
		OutputModelObject savedStarLoop = realStar1.loopExpr;
		try {
			realStar1.loopExpr = tsBad;
			CodeBlockForAlt a2 = new CodeBlockForAlt(pf);
			a2.ops = Collections.<SrcOp>singletonList(realStar1);
			AltBlock wrap = new AltBlock(pf, realBlkAst, Collections.singletonList(a2));
			List<HugeRuleArmScanner.ArmCandidate> out = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
			HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(wrap), m.g, out);
			assertTrue(out.isEmpty());
		}
		finally {
			realStar1.loopExpr = savedStarLoop;
		}
		OutputModelObject savedPlusLoop = realPlus1.loopExpr;
		try {
			realPlus1.loopExpr = tsBad;
			CodeBlockForAlt a3 = new CodeBlockForAlt(pf);
			a3.ops = Collections.<SrcOp>singletonList(realPlus1);
			AltBlock wrap = new AltBlock(pf, realBlkAst, Collections.singletonList(a3));
			List<HugeRuleArmScanner.ArmCandidate> out = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
			HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(wrap), m.g, out);
			assertTrue(out.isEmpty());
		}
		finally {
			realPlus1.loopExpr = savedPlusLoop;
		}

		// 3) FlatCstEligibilityAnalyzer empty-text action/predicate guards (lines 286, 304, 313!)
		//    Create a Rule ActionAST with empty string text "" so referencesContextOrLabels / hasReservedFlatLocal /
		//    hasUnsafeFlatActionCode hit `if (text == null || text.isEmpty()) return false;`!
		BuiltModel emptyActM = buildModel("grammar EmptyActG; r : A ; A : 'a' ;");
		Rule r0 = emptyActM.g.getRule("r");
		ActionAST blankAct = new ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, ""));
		org.antlr.v4.tool.ast.PredAST blankPred = new org.antlr.v4.tool.ast.PredAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, ""));
		r0.actions.add(blankAct);
		r0.actions.add(blankPred);
		assertTrue(FlatCstEligibilityAnalyzer.analyze(emptyActM.g).eligible);
	}

	@Test
	public void testIter4SurgicalOptimizerFactoryAndTriggerBranches() {
		// 1) JavaOutputModelOptimizer L294, L312 (supportsCompactSyncLa/supportsBoundedLL2Dispatch false),
		//    L534 (containsControlFlowAction + EPSILON lookahead), L702 (MatchSet not containing all verifiedLook)
		String optG =
			"grammar OptBranchG;\n" +
			"start : e ll2 cfBlk setBlk lbls afterOnly finOnly implicitRule EOF ;\n" +
			"e : e '+' e | A ;\n" +
			"ll2 : A B | A C ;\n" +
			"cfBlk : A { if (true) return; } | B ;\n" +
			"setBlk : (A | B) C | D E ;\n" +
			"lbls : x=A y=sub (A | B | C) ;\n" +
			"sub : A ;\n" +
			"afterOnly @after { int z = 0; } : A ;\n" +
			"finOnly : A ; finally { int z = 0; }\n" +
			"implicitRule : sub { String s = $sub.text; } ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e';\n";
		BuiltModel baseM = buildModel(optG, "-bounded-ll2");
		assertNotNull(baseM.file);

		// Target disabling supportsCompactSyncLa() -> hits JavaOutputModelOptimizer L294 & L312 false branches!
		CodeGenerator noSyncGen = new CodeGenerator(baseM.g) {
			private Target t;
			@Override public Target getTarget() {
				if (t == null) {
					t = new org.antlr.v4.codegen.target.JavaTarget(this) {
						@Override public boolean supportsCompactSyncLa() { return false; }
					};
				}
				return t;
			}
		};
		ParserFactory nsPf = new ParserFactory(noSyncGen);
		OutputModelController nsCtrl = new OutputModelController(nsPf);
		nsPf.setController(nsCtrl);
		assertNotNull(nsCtrl.buildParserOutputModel(false));

		// Target disabling supportsBoundedLL2Dispatch() -> hits JavaOutputModelOptimizer L312 false!
		CodeGenerator noLl2Gen = new CodeGenerator(baseM.g) {
			private Target t;
			@Override public Target getTarget() {
				if (t == null) {
					t = new org.antlr.v4.codegen.target.JavaTarget(this) {
						@Override public boolean supportsBoundedLL2Dispatch() { return false; }
					};
				}
				return t;
			}
		};
		ParserFactory nlPf = new ParserFactory(noLl2Gen);
		OutputModelController nlCtrl = new OutputModelController(nlPf);
		nlPf.setController(nlCtrl);
		assertNotNull(nlCtrl.buildParserOutputModel(false));

		// 2) JavaCompactLayoutOptimizer L230 (omitBraces + locals non-empty / ops empty),
		//    L254 (labeled MatchToken), L273 (MatchSet compactSetBitset), L289 (labeled InvokeRule),
		//    L344 (empty altTests list), L389 (OptionalBlock with singleTokenMatch != null)
		ParserFactory pf = baseM.factory;
		RuleFunction lblRf = findRule(baseM.file, "lbls");
		assertNotNull(lblRf);
		CodeBlockForAlt omitWithLocals = new CodeBlockForAlt(pf);
		omitWithLocals.omitBraces = true;
		omitWithLocals.addLocalDecl(new Decl(pf, "tmp", "int tmp"));
		omitWithLocals.ops = Collections.<SrcOp>singletonList(
			new org.antlr.v4.codegen.model.CaptureNextTokenType(pf, "_la"));
		CodeBlockForAlt omitEmptyOps = new CodeBlockForAlt(pf);
		omitEmptyOps.omitBraces = true;
		omitEmptyOps.ops = Collections.<SrcOp>emptyList();
		RuleFunction layoutRf = new RuleFunction(pf, baseM.g.getRule("sub"));
		layoutRf.code = Arrays.<SrcOp>asList(omitWithLocals, omitEmptyOps);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, layoutRf);
		assertFalse(omitWithLocals.inlineBreak);
		assertFalse(omitEmptyOps.inlineBreak);

		GrammarAST optBlkAst = baseM.g.getRule("cfBlk").ast.getNodesWithType(
			org.antlr.v4.parse.ANTLRParser.BLOCK).get(0);
		LL1AltBlock emptyTestsLl1 = new LL1AltBlock(pf, optBlkAst, Arrays.asList(omitEmptyOps, omitEmptyOps));
		emptyTestsLl1.altTests = Collections.<TestSetInline>emptyList();
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(
			Collections.<SrcOp>singletonList(emptyTestsLl1), baseM.g));

		// OptionalBlock with singleTokenMatch != null (non-LL1 A? followed by A -> OptionalBlock with singleTokenMatch!)
		// hits JavaCompactLayoutOptimizer L389 false!
		Grammar optSingleG = buildModel("grammar OptSingleG; s : A? A ; A : 'a' ;").g;
		CodeGenerator osGen = new CodeGenerator(optSingleG);
		ParserFactory osPf = new ParserFactory(osGen);
		OutputModelController osCtrl = new OutputModelController(osPf);
		osPf.setController(osCtrl);
		ParserFile osFile = (ParserFile) osCtrl.buildParserOutputModel(false);
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(osFile.parser.funcs.get(0).code));

		// 3) JavaPrecedenceSwitchOptimizer L208 & BoundedLL2PrecedenceOptimizer L62, L85, L96
		BuiltModel superLrM = buildModel(
			"grammar SuperLrSkip;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"e : e '+' A | e '+' B | A ;\nA:'a'; B:'b';\n", "-bounded-ll2");
		assertNotNull(superLrM.file);

		// Left-rec rule with > MAX_ALT_COUNT (17) operator alts -> BoundedLL2PrecedenceOptimizer L85!
		StringBuilder manyPrecAlts = new StringBuilder("grammar ManyPrecAlts;\ne : ");
		for (int i = 0; i < 18; i++) {
			manyPrecAlts.append("e T0 T").append(i + 1).append(" | ");
		}
		manyPrecAlts.append("T19 ;\n");
		for (int i = 0; i <= 19; i++) {
			manyPrecAlts.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		assertNotNull(buildModel(manyPrecAlts.toString(), "-bounded-ll2").file);

		// Left-rec rule with token type > MAX_TABLE_TOKEN_TYPE (256) -> BoundedLL2PrecedenceOptimizer L96!
		StringBuilder highTokPrec = new StringBuilder("grammar HighTokPrec;\ne : e T260 T1 | e T260 T2 | T3 ;\n");
		for (int i = 1; i <= 262; i++) {
			highTokPrec.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		assertNotNull(buildModel(highTokPrec.toString(), "-bounded-ll2").file);

		// 4) JavaFlatDispatchOptimizer L55 (lexer.actionFuncs == null), SplitParserCodeGenSupport L65,
		//    DirectSourceGenTriggers L65 & L89
		Tool lexTool = new Tool();
		lexTool.removeListeners();
		lexTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		org.antlr.v4.tool.LexerGrammar lxG = (org.antlr.v4.tool.LexerGrammar) lexTool.createGrammar(
			lexTool.parseGrammarFromString("lexer grammar FlatOptLex;\nA : 'a' ;\n"));
		lexTool.process(lxG, false);
		CodeGenerator lxGen = new CodeGenerator(lxG);
		LexerFactory lxF = new LexerFactory(lxGen);
		OutputModelController lxCtrl = new OutputModelController(lxF);
		lxF.setController(lxCtrl);
		org.antlr.v4.codegen.model.LexerFile lxFile = (org.antlr.v4.codegen.model.LexerFile) lxCtrl.buildLexerOutputModel(false);
		lxFile.lexer.actionFuncs = null;
		JavaFlatDispatchOptimizer.populateFlatActions(lxF, lxFile.lexer);
		assertTrue(lxFile.lexer.flatActions == null || lxFile.lexer.flatActions.isEmpty());

		assertFalse(SplitParserCodeGenSupport.isSplitParser(null, baseM.g));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(pf.getTarget(), null));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(lxF.getTarget(), lxG));

		// DirectSourceGenTriggers L65: BlockAST with wrong token type -> UnsupportedAstShape
		DirectSourceGenTriggers triggers = new DirectSourceGenTriggers(baseM.factory.getController());
		org.antlr.v4.tool.ast.BlockAST wrongTypeBlk = new org.antlr.v4.tool.ast.BlockAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		try {
			triggers.walkRuleBlock(wrongTypeBlk);
			org.junit.Assert.fail("Expected UnsupportedAstShape for BlockAST with non-BLOCK type");
		}
		catch (DirectSourceGenTriggers.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}
		// Nested BlockAST(ALT) inside valid outer BlockAST(BLOCK) -> enters block() at L65!
		org.antlr.v4.tool.ast.BlockAST outerBlk = new org.antlr.v4.tool.ast.BlockAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
		org.antlr.v4.tool.ast.AltAST childAlt = new org.antlr.v4.tool.ast.AltAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		org.antlr.v4.tool.ast.GrammarAST optNode = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.OPTIONAL, "?"));
		optNode.addChild(wrongTypeBlk);
		childAlt.addChild(optNode);
		outerBlk.addChild(childAlt);
		baseM.factory.getController().pushCurrentRule(baseM.file.parser.funcs.get(0));
		try {
			triggers.walkRuleBlock(outerBlk);
			org.junit.Assert.fail("Expected UnsupportedAstShape from nested block() L65");
		}
		catch (DirectSourceGenTriggers.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}
		finally {
			baseM.factory.getController().popCurrentRule();
		}
	}

	@Test
	public void testIter4SurgicalOptimizerCompactSwitchAndFactoryTailBranches() {
		String optG =
			"grammar OptTailG;\n" +
			"start : e ll2 setBlk lbls implicitRule EOF ;\n" +
			"e : e '+' e | A ;\n" +
			"ll2 : A B | A C ;\n" +
			"setBlk : (A | B) C | D E ;\n" +
			"lbls : x=A y=sub (A | B | C) ;\n" +
			"sub : A ;\n" +
			"retSub returns [int v] : A ;\n" +
			"implicitRule : retSub { int s = $retSub.v; } ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e';\n";
		BuiltModel baseM = buildModel(optG, "-bounded-ll2");
		ParserFactory pf = baseM.factory;
		RuleFunction lblRf = findRule(baseM.file, "lbls");
		GrammarAST optBlkAst = baseM.g.getRule("setBlk").ast.getNodesWithType(
			org.antlr.v4.parse.ANTLRParser.BLOCK).get(0);
		CodeBlockForAlt omitEmptyOps = new CodeBlockForAlt(pf);
		omitEmptyOps.omitBraces = true;
		omitEmptyOps.ops = Collections.<SrcOp>emptyList();
		Tool lexTool = new Tool();
		lexTool.removeListeners();
		lexTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		org.antlr.v4.tool.LexerGrammar lxG = (org.antlr.v4.tool.LexerGrammar) lexTool.createGrammar(
			lexTool.parseGrammarFromString("lexer grammar FlatOptLex2;\nA : 'a' ;\n"));
		lexTool.process(lxG, false);
		LexerFactory lxF = new LexerFactory(new CodeGenerator(lxG));
		OutputModelController lxCtrl = new OutputModelController(lxF);
		lxF.setController(lxCtrl);
		org.antlr.v4.codegen.model.LexerFile lxFile =
			(org.antlr.v4.codegen.model.LexerFile) lxCtrl.buildLexerOutputModel(false);

		//    - JavaOutputModelOptimizer L294/L312 (g.atn == null in optimizeRuleBody) & L534 (look.contains(EPSILON))
		org.antlr.v4.runtime.atn.ATN savedBaseAtn = baseM.g.atn;
		try {
			baseM.g.atn = null;
			baseM.factory.getController().optimizer.optimizeRuleBody(findRule(baseM.file, "e"));
			baseM.factory.getController().optimizer.optimizeRuleBody(findRule(baseM.file, "ll2"));
		}
		finally {
			baseM.g.atn = savedBaseAtn;
		}
		RuleFunction setBlkRf = findRule(baseM.file, "setBlk");
		assertNotNull(setBlkRf);
		LL1AltBlock setLl1 = null;
		for (SrcOp op : setBlkRf.code) {
			if (op instanceof LL1AltBlock) setLl1 = (LL1AltBlock) op;
		}
		if (setLl1 != null && setLl1.decision >= 0 && baseM.g.decisionLOOK != null) {
			IntervalSet[] looks = baseM.g.decisionLOOK.get(setLl1.decision);
			IntervalSet savedLook0 = looks[0];
			try {
				IntervalSet withEps = new IntervalSet(savedLook0);
				withEps.add(org.antlr.v4.runtime.Token.EPSILON);
				looks[0] = withEps;
				baseM.factory.getController().optimizer.optimizeRuleBody(setBlkRf);
			}
			finally {
				looks[0] = savedLook0;
			}
		}

		//    - JavaCompactLayoutOptimizer L254/L289 (null labels), L344 (null alts), L389 (null preamble)
		MatchToken nullLblMt = null;
		org.antlr.v4.codegen.model.InvokeRule nullLblInv = null;
		List<SrcOp> lblStack = new ArrayList<SrcOp>(lblRf.code);
		while (!lblStack.isEmpty()) {
			SrcOp op = lblStack.remove(lblStack.size() - 1);
			if (op == null) continue;
			if (op.getClass() == MatchToken.class && nullLblMt == null) nullLblMt = (MatchToken) op;
			if (op instanceof org.antlr.v4.codegen.model.InvokeRule && nullLblInv == null) nullLblInv = (org.antlr.v4.codegen.model.InvokeRule) op;
			if (op instanceof InlineOpGroup && ((InlineOpGroup) op).ops != null) lblStack.addAll(((InlineOpGroup) op).ops);
			else if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) lblStack.addAll(((CodeBlockForAlt) op).ops);
		}
		if (nullLblMt != null && nullLblInv != null) {
			List<Decl> savedMtLbls = nullLblMt.labels;
			org.antlr.v4.runtime.misc.OrderedHashSet<Decl> savedInvLbls = nullLblInv.labels;
			try {
				nullLblMt.labels = null;
				nullLblInv.labels = null;
				CodeBlockForAlt nullFieldsBlk = new CodeBlockForAlt(pf);
				nullFieldsBlk.ops = Arrays.<SrcOp>asList(nullLblMt, nullLblInv);
				RuleFunction nfRf = new RuleFunction(pf, baseM.g.getRule("sub"));
				nfRf.code = Collections.<SrcOp>singletonList(nullFieldsBlk);
				JavaCompactLayoutOptimizer.optimizeRuleFunction(pf, nfRf);
			}
			finally {
				nullLblMt.labels = savedMtLbls;
				nullLblInv.labels = savedInvLbls;
			}
		}
		LL1AltBlock nullAltsLl1 = new LL1AltBlock(pf, optBlkAst, Arrays.asList(omitEmptyOps, omitEmptyOps));
		nullAltsLl1.altTests = null;
		nullAltsLl1.alts = null;
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(
			Collections.<SrcOp>singletonList(nullAltsLl1), baseM.g));
		AltBlock nullPreAlt = new AltBlock(pf, optBlkAst, Arrays.asList(omitEmptyOps, omitEmptyOps));
		nullPreAlt.preamble = null;
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(
			Collections.<SrcOp>singletonList(nullPreAlt)));

		//    - CompactSwitchOptimizer L109 (alts == null & altLook == null with altTests == null!)
		RuleFunction csoNullRf = new RuleFunction(pf, baseM.g.getRule("sub"));
		csoNullRf.code = Collections.<SrcOp>singletonList(nullAltsLl1);
		CompactSwitchOptimizer.optimize(csoNullRf, pf, baseM.g);
		LL1AltBlock nullLookLl1 = new LL1AltBlock(pf, optBlkAst, Arrays.asList(omitEmptyOps, omitEmptyOps));
		nullLookLl1.altTests = null;
		nullLookLl1.altLook = null;
		csoNullRf.code = Collections.<SrcOp>singletonList(nullLookLl1);
		CompactSwitchOptimizer.optimize(csoNullRf, pf, baseM.g);

		//    - JavaPrecedenceSwitchOptimizer L208 (inner is OptionalBlock: instanceof AltBlock, != AltBlock.class!)
		//      & BoundedLL2PrecedenceOptimizer L62 (g == null)
		CodeBlockForAlt precWrap = new CodeBlockForAlt(pf);
		precWrap.ops = Collections.<SrcOp>singletonList(
			new OptionalBlock(pf, optBlkAst, Arrays.asList(omitEmptyOps, omitEmptyOps)));
		org.junit.Assert.assertNull(JavaPrecedenceSwitchOptimizer.extractEligibleInnerAlt(precWrap));
		BoundedLL2PrecedenceOptimizer.optimize(
			(org.antlr.v4.codegen.model.LeftRecursiveRuleFunction) findRule(baseM.file, "e"),
			pf, null, pf.getTarget(), new org.antlr.v4.runtime.atn.LL1Analyzer(baseM.g.atn));

		//    - JavaFlatDispatchOptimizer L55 (empty actionFuncs), SplitParserCodeGenSupport L65 (factory with null grammar),
		//      DefaultOutputModelFactory L98 (namedActions containing "finally"), ParserFactory L450 (actionRefsAsRule true)
		lxFile.lexer.actionFuncs = new java.util.LinkedHashMap<Rule, org.antlr.v4.codegen.model.RuleActionFunction>();
		JavaFlatDispatchOptimizer.populateFlatActions(lxF, lxFile.lexer);
		assertFalse(SplitParserCodeGenSupport.isSplitParser(
			new ParserFactory(new CodeGenerator(baseM.tool, null, "Java"))));

		Rule finNamedRule = baseM.g.getRule("sub");
		finNamedRule.namedActions.put("finally",
			new ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}")));
		try {
			assertFalse(pf.rulePostamble(findRule(baseM.file, "sub"), finNamedRule).isEmpty());
		}
		finally {
			finNamedRule.namedActions.remove("finally");
		}

		Rule implicitRule = baseM.g.getRule("implicitRule");
		RuleFunction implicitRf = findRule(baseM.file, "implicitRule");
		GrammarAST subRefAst = implicitRule.alt[1].ast.getNodesWithType(org.antlr.v4.parse.ANTLRParser.RULE_REF).get(0);
		baseM.factory.getController().pushCurrentRule(implicitRf);
		baseM.factory.getController().setCurrentOuterMostAlt(implicitRule.alt[1]);
		try {
			assertTrue("Public needsImplicitLabel must detect ruleRefsInActions when op has no labels (L450)",
				pf.needsImplicitLabel(subRefAst, new org.antlr.v4.codegen.model.LabeledOp() {
					@Override public List<Decl> getLabels() { return Collections.<Decl>emptyList(); }
				}));
		}
		finally {
			baseM.factory.getController().popCurrentRule();
		}
	}
}
