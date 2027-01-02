/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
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
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link BoundedLL2PrecedenceOptimizer},
 * {@link BoundedLL2Lookahead}, {@link BoundedLL2Optimizer} residual/mask
 * paths, and {@link HugeRuleArmScanner}.
 */
public class TestCovCodegenPrecedenceAndLl2Deep {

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

	private static BuiltModel buildModel(String grammarText, String... extraArgs) {
		Tool tool = new Tool(extraArgs);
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

	private static LeftRecursiveRuleFunction findLrFunc(ParserFile file, String name) {
		for (RuleFunction rf : file.parser.funcs) {
			if (name.equals(rf.name) && rf instanceof LeftRecursiveRuleFunction) {
				return (LeftRecursiveRuleFunction) rf;
			}
		}
		return null;
	}

	@Test
	public void testBoundedLl2PrecedenceOptimizerTableMaskBudgetAndGuards() {
		// Null and early guards
		BoundedLL2PrecedenceOptimizer.optimize(null, null, null, null, null);
		assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(null));

		// 1) Left-recursive rule with >24 operators + colliding operators resolved by:
		//    - small LA(2) switch (<=4 tokens per alt)
		//    - large LA(2) mask (>4 tokens -> PrecMaskCase!)
		//    - pure k>2 ambiguous collision (falls back cleanly to -1 in table!)
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 32; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String richPrec =
			"grammar RichPrecLl2;\n" +
			"start : e EOF ;\n" +
			"e : e T0 T1 e\n" +
			"  | e T0 (T2 | T3 | T4 | T5 | T6 | T7) e\n" +
			"  | e T8 T1 T2 e\n" +
			"  | e T8 T1 T3 e\n" +
			"  | e T9 T1 e\n" +
			"  | e T9 T2 e\n" +
			"  | e (T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25 | T26 | T27 | T28 | T29 | T30) e\n" +
			"  | T31\n" +
			"  ;\n" +
			toks;
		BuiltModel m = buildModel(richPrec, "-bounded-ll2");
		LeftRecursiveRuleFunction ef = findLrFunc(m.file, "e");
		assertNotNull(ef);
		assertNotNull("Expected DirectPrecSwitch table for >24 ops + collisions", ef.directPrecSwitch);
		assertTrue(ef.directPrecSwitch.cases.isEmpty());
		assertFalse("Expected LA(2) collision arms for T0/T9", ef.directPrecSwitch.ll2Arms.isEmpty());

		// Calling optimize when directPrecSwitch != null is a no-op
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(m.g.atn);
		BoundedLL2PrecedenceOptimizer.optimize(ef, m.factory, m.g, m.factory.getTarget(), ll1);

		// 2) Pure >24 operators with ZERO collisions (collisions.isNil() -> empty ll2Arms!)
		String noColPrec =
			"grammar NoColPrec;\n" +
			"start : e EOF ;\n" +
			"e : e (T0 | T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12) e\n" +
			"  | e (T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25) e\n" +
			"  | T31\n" +
			"  ;\n" +
			toks;
		BuiltModel noCol = buildModel(noColPrec, "-bounded-ll2");
		LeftRecursiveRuleFunction noColEf = findLrFunc(noCol.file, "e");
		assertNotNull(noColEf);
		assertNotNull(noColEf.directPrecSwitch);
		assertTrue(noColEf.directPrecSwitch.ll2Arms.isEmpty());

		// 3) External FOLLOW overlap rejects closed-world precedence table!
		String followOverlap =
			"grammar FollowOverlap;\n" +
			"start : e T0 EOF ;\n" +
			"e : e T0 T1 e | e T0 T2 e | T3 ;\n" +
			"T0:'a'; T1:'b'; T2:'c'; T3:'d';\n";
		BuiltModel ov = buildModel(followOverlap, "-bounded-ll2");
		LeftRecursiveRuleFunction ovEf = findLrFunc(ov.file, "e");
		assertNotNull(ovEf);
		assertNull("External FOLLOW overlap with T0 must reject DirectPrecSwitch", ovEf.directPrecSwitch);

		// 4) >MAX_COLLISION_TOKENS (9 colliding ops) -> rejected cleanly!
		StringBuilder nineCol = new StringBuilder("grammar NineCol;\nstart : e EOF ;\ne : ");
		for (int i = 0; i < 9; i++) {
			nineCol.append("e T").append(i).append(" T20 e | e T").append(i).append(" T21 e | ");
		}
		nineCol.append("T31 ;\n").append(toks);
		BuiltModel nc = buildModel(nineCol.toString(), "-bounded-ll2");
		assertNull(findLrFunc(nc.file, "e").directPrecSwitch);

		// 5) 8 colliding operators (<= MAX_COLLISION_TOKENS) with 4-token arms each -> hits MAX_LL2_HELPER_BYTES budget!
		StringBuilder budgetHit = new StringBuilder("grammar BudgetPrec;\nstart : e EOF ;\ne : ");
		for (int i = 0; i < 8; i++) {
			budgetHit.append("e T").append(i).append(" (T10 | T11 | T12 | T13) e | ");
			budgetHit.append("e T").append(i).append(" (T14 | T15 | T16 | T17) e | ");
		}
		budgetHit.append("T31 ;\n").append(toks);
		BuiltModel bh = buildModel(budgetHit.toString(), "-bounded-ll2");
		LeftRecursiveRuleFunction bhEf = findLrFunc(bh.file, "e");
		assertNotNull(bhEf.directPrecSwitch);
		assertTrue("Helper byte budget should cap emitted arms below 8", bhEf.directPrecSwitch.ll2Arms.size() < 8);

		// 6) -Xforce-atn and superClass guards + hasOnlySyntheticEmptyActions(real action vs {})
		BuiltModel fa = buildModel(noColPrec, "-bounded-ll2", "-Xforce-atn");
		assertNull(findLrFunc(fa.file, "e").directPrecSwitch);

		BuiltModel actG = buildModel("grammar ActChk; ok : {} A ; bad : { int x = 1; } A ; A : 'a';");
		assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(actG.g.getRule("ok")));
		assertFalse(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(actG.g.getRule("bad")));

		// 7) DR3 soundness: 1-token postfix operator colliding with binary operator on same LA(1) token:
		//    post-t1 computeLook MUST still block depth-0 PrecedencePredicateTransition on loop-back!
		String postfixCollision =
			"grammar PostfixPrecSoundness;\n" +
			"start : e EOF ;\n" +
			"e : e T0\n" +
			"  | e T0 T1 e\n" +
			"  | e (T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19 | T20 | T21 | T22 | T23 | T24 | T25) e\n" +
			"  | T31\n" +
			"  ;\n" +
			toks;
		BuiltModel pfM = buildModel(postfixCollision, "-bounded-ll2");
		LeftRecursiveRuleFunction pfEf = findLrFunc(pfM.file, "e");
		assertNotNull(pfEf);
		assertNotNull(pfEf.directPrecSwitch);
		assertTrue("Postfix alt reaching depth-0 prec pred after t1 must NOT emit unsound LL(2) arm for T0",
			pfEf.directPrecSwitch.ll2Arms.isEmpty());
	}

	@Test
	public void testBoundedLl2LookaheadEdgeWalksAndDepthGuards() {
		// Grammar exercising:
		// - RuleStopState with EMPTY_LOCAL (adds Token.EOF!) and non-empty PredictionContext (pop!)
		// - Depth-0 blocked predicate vs depth>0 PrecedencePredicate vs ctx-dep Predicate vs non-ctx Predicate
		// - Depth-0/1 user ActionTransition (blocked) vs allowed synthetic empty action vs depth>1 ActionTransition
		// - Recursion cycle in walkLook (calledRules.get -> false) & deep chain exceeding MAX_WALK_DEPTH
		// - WildcardTransition (.) and SetTransition / NotSetTransition (~A)
		String gText =
			"grammar Ll2LookEdges;\n" +
			"start : cycRule deepChain predCases actCases wildSet EOF ;\n" +
			"cycRule : A cycSub B | A C ;\n" +
			"cycSub : cycSub A | D ;\n" +
			"deepChain : d1 B | d1 C ;\n" +
			"d1 : d2 ; d2 : d3 ; d3 : d4 ; d4 : d5 ; d5 : d6 ; d6 : d7 ; d7 : d8 ; d8 : d9 ; d9 : d10 ;\n" +
			"d10 : d11 ; d11 : d12 ; d12 : d13 ; d13 : d14 ; d14 : d15 ; d15 : d16 ; d16 : d17 ; d17 : d18 ; d18 : d19 ; d19 : A ;\n" +
			"predCases : {true}? A B | A predSub C | A precSub D ;\n" +
			"predSub locals [int k] : {$k > 0}? B | {true}? C ;\n" +
			"precSub : precSub '+' precSub | A ;\n" +
			"actCases : A { int x = 1; } B | A actMid C | A emptySub D ;\n" +
			"actMid : actDeep ;\n" +
			"actDeep : { int y = 2; } B ;\n" +
			"emptySub : {} B ;\n" +
			"wildSet : A . B | A ~B C | A (B | C) D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n";
		BuiltModel m = buildModel(gText, "-bounded-ll2");
		BitSet synRules = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(m.g);
		assertTrue("precSub has only synthetic empty action", synRules.get(m.g.getRule("precSub").index));
		assertFalse("actDeep has real user action", synRules.get(m.g.getRule("actDeep").index));

		int tokA = m.g.getTokenType("A");
		// Deep chain (> MAX_WALK_DEPTH) -> collectAfterToken returns null!
		ATNState deepStart = m.g.atn.ruleToStartState[m.g.getRule("deepChain").index];
		assertNull(BoundedLL2Lookahead.collectAfterToken(m.g.atn, deepStart, tokA, synRules));

		// Calling computeLook & collectAfterToken across every decision in grammar exercises all branches
		for (DecisionState ds : m.g.atn.decisionToState) {
			if (ds == null) continue;
			for (int a = 0; a < ds.getNumberOfTransitions(); a++) {
				ATNState tgt = ds.transition(a).target;
				BoundedLL2Lookahead.computeLook(m.g.atn, tgt, PredictionContext.EMPTY_LOCAL, 0, synRules);
				BoundedLL2Lookahead.collectAfterToken(m.g.atn, tgt, tokA, synRules);
			}
		}

		// Direct BoundedLL2Optimizer.analyzeStrongSll2 with null factory (exercises factory==null branch in buildMaskAssistedArm)
		for (Rule r : m.g.rules.values()) {
			for (DecisionState ds : m.g.atn.decisionToState) {
				if (ds != null && ds.ruleIndex == r.index && ds.getNumberOfTransitions() >= 2) {
					BoundedLL2Optimizer.analyzeStrongSll2(m.g, ds, m.factory.getTarget());
				}
			}
		}
	}

	@Test
	public void testHugeRuleArmScannerAllChoiceAndOpSafetyPaths() {
		// Grammar with a large switch rule AND nested choices, sets, not-sets, loops, predicates, actions,
		// labels, and precedence switch so HugeRuleArmScanner walks every branch cleanly!
		StringBuilder gText = new StringBuilder();
		gText.append("grammar HugeScanCov;\n");
		gText.append("big : ");
		for (int a = 0; a < 10; a++) {
			if (a > 0) gText.append("    | ");
			gText.append("K").append(a).append(" ");
			for (int k = 0; k < 20; k++) {
				gText.append("A ");
			}
			gText.append("\n");
		}
		gText.append("    | K10 (A | B) ~A (A B)? (A B)* (A B)+ (A C | A D) (A C | A D | A E) (A C | A D)+ (A C | A D)*\n");
		gText.append("    | K11 {true}? A\n");
		gText.append("    | K12 { int z = 1; } A\n");
		gText.append("    | K13 subArg[1]\n");
		gText.append("    | K14 x=A xs+=A\n");
		gText.append("    | K15 prec\n");
		gText.append("    ;\n");
		gText.append("subArg[int p] : A ;\n");
		gText.append("prec : prec '+' prec | prec '*' prec | A ;\n");
		gText.append("A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ;\n");
		for (int i = 0; i <= 15; i++) {
			gText.append("K").append(i).append(" : 'k").append(i).append("' ;\n");
		}

		BuiltModel m = buildModel(gText.toString());
		RuleFunction bigRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("big".equals(rf.name)) {
				bigRf = rf;
			}
		}
		assertNotNull(bigRf);

		// Collect arm candidates directly
		List<HugeRuleArmScanner.ArmCandidate> cands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(bigRf.code, m.g, cands);
		assertFalse("Expected large switch arms collected as outlining candidates", cands.isEmpty());

		// Also construct synthetic CodeBlockForAlt / Choice ops with non-_la vars, local labels,
		// CaptureNextToken, Sync, non-direct SemPred, deferredSync LL1AltBlock, etc. to hit every guard!
		ParserFactory pf = m.factory;
		Decl localDecl = new Decl(pf, "loc", "int loc");
		localDecl.isLocal = true;

		CodeBlockForAlt armWithPreamble = new CodeBlockForAlt(pf);
		armWithPreamble.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "t"));
		armWithPreamble.ops = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));

		CodeBlockForAlt armBadVar = new CodeBlockForAlt(pf);
		armBadVar.ops = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_customVar"));

		CodeBlockForAlt armSync = new CodeBlockForAlt(pf);
		armSync.ops = Collections.<SrcOp>singletonList(new Sync(pf, null, IntervalSet.of(1), 1, "s"));

		TestSetInline badTest = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		badTest.varName = "_other";
		CodeBlockForAlt armBadTest = new CodeBlockForAlt(pf);
		armBadTest.ops = Collections.<SrcOp>singletonList(badTest);

		CodeBlockForAlt armInline = new CodeBlockForAlt(pf);
		armInline.ops = Collections.<SrcOp>singletonList(
			new InlineOpGroup(pf, Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_other"))));

		// Wrap synthetic arms in an AltBlock (switch choice) using a real BlockAST from bigRf
		org.antlr.v4.tool.ast.GrammarAST realBlockAst = null;
		for (SrcOp op : bigRf.code) {
			if (op instanceof Choice && op.ast != null && op.ast.atnState != null) {
				realBlockAst = op.ast;
				break;
			}
			if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
				for (SrcOp sub : ((CodeBlockForAlt) op).ops) {
					if (sub instanceof Choice && sub.ast != null && sub.ast.atnState != null) {
						realBlockAst = sub.ast;
						break;
					}
				}
			}
		}
		assertNotNull(realBlockAst);
		AltBlock wrapper = new AltBlock(pf, realBlockAst, Arrays.asList(
			armWithPreamble, armBadVar, armSync, armBadTest, armInline));
		wrapper.compactTwoAlt = false;
		RuleFunction synthRf = new RuleFunction(pf, m.g.getRule("subArg"));
		synthRf.code = Collections.<SrcOp>singletonList(wrapper);
		List<HugeRuleArmScanner.ArmCandidate> synthCands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(synthRf.code, m.g, synthCands);
		assertTrue("Unsafe synthetic arms must not be selected for outlining", synthCands.isEmpty());

		// Also scan LL1AltBlock with defaultArmAlt + deferredSync, and Choice with local label
		LL1AltBlock defSyncBlock = new LL1AltBlock(pf, realBlockAst, Collections.singletonList(armBadVar));
		defSyncBlock.deferredSync = true;
		defSyncBlock.defaultArmTest = badTest;
		defSyncBlock.defaultArmAlt = armBadTest;
		CodeBlockForAlt hostArm = new CodeBlockForAlt(pf);
		hostArm.ops = Collections.<SrcOp>singletonList(defSyncBlock);
		AltBlock hostWrap = new AltBlock(pf, realBlockAst, Collections.singletonList(hostArm));
		synthRf.code = Collections.<SrcOp>singletonList(hostWrap);
		List<HugeRuleArmScanner.ArmCandidate> hostCands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(synthRf.code, m.g, hostCands);
		assertTrue(hostCands.isEmpty());

		// Test allocateName & buildReservedNames collision
		java.util.Set<String> reserved = HugeRuleArmScanner.buildReservedNames(m.g);
		assertNotNull(reserved);
		reserved.add("_arm_1");
		String allocated = HugeRuleArmScanner.allocateName("_arm_", 1, reserved, m.g);
		assertFalse("_arm_1".equals(allocated));
	}

	@Test
	public void testBoundedLl2OptimizerAndLookaheadDeepEdgeBranches() {
		// 1) BoundedLL2Lookahead:
		//    - buildSyntheticEmptyActionRules(null) & empty rules
		//    - collectAfterToken hitting depth-0/1 ActionTransition (L 223!), depth-2 ActionTransition,
		//      allowDepth0PrecedencePred=true with PredicateTransition / depth-1 prec pred
		//    - walkLook failing on RuleStopState pop (L 289!), post-PredicateTransition (L 333!),
		//      and post-ActionTransition (L 343!), plus RangeTransition & SetTransition(null)
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(null));
		String lookG =
			"grammar Ll2LookDeep;\n" +
			"start : actD0 actD1 actD2 popFail predFail actFail EOF ;\n" +
			"actD0 : { int x = 1; } A B | A C ;\n" +
			"actD1 : aSub1 B | A C ;\n" +
			"aSub1 : { int y = 1; } A ;\n" +
			"actD2 : aMid B | A C ;\n" +
			"aMid : aDeep ;\n" +
			"aDeep : { int z = 1; } A ;\n" +
			"popFail : subNull { int p = 1; } B | A C ;\n" +
			"subNull : A? ;\n" +
			"predFail : A predSubFail B | A C ;\n" +
			"predSubFail locals [int k] : {$k > 0}? { int q = 1; } B ;\n" +
			"actFail : A midActFail B | A C ;\n" +
			"midActFail : deepActFail ;\n" +
			"deepActFail : { int r = 1; } cyc ;\n" +
			"cyc : cyc A | B ;\n" +
			"A:'a'; B:'b'; C:'c';\n";
		BuiltModel lm = buildModel(lookG, "-bounded-ll2");
		BitSet lSyn = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(lm.g);
		int tokA = lm.g.getTokenType("A");
		for (String rName : new String[] { "actD0", "actD1", "actD2", "popFail", "predFail", "actFail" }) {
			Rule r = lm.g.getRule(rName);
			ATNState start = lm.g.atn.ruleToStartState[r.index];
			BoundedLL2Lookahead.computeLook(lm.g.atn, start, PredictionContext.EMPTY_LOCAL, 0, lSyn);
			BoundedLL2Lookahead.collectAfterToken(lm.g.atn, start, tokA, lSyn, false);
			BoundedLL2Lookahead.collectAfterToken(lm.g.atn, start, tokA, lSyn, true);
		}
		// Synthetic ATN for walkLook pop failure (L 289), post-pred fail (L 333), post-act fail (L 343),
		// RangeTransition, SetTransition(null), ruleIndex < 0 ActionTransition, and StepNode.equals(ctx==null)
		ATN syn = new ATN(ATNType.PARSER, 10);
		BasicState s0 = new BasicState(); s0.stateNumber = 0;
		RuleStopState rStop = new RuleStopState(); rStop.stateNumber = 1; rStop.ruleIndex = 0;
		BasicState afterPop = new BasicState(); afterPop.stateNumber = 2;
		BasicState sPred = new BasicState(); sPred.stateNumber = 3;
		BasicState sAct = new BasicState(); sAct.stateNumber = 4;
		BasicState sRange = new BasicState(); sRange.stateNumber = 5;
		BasicState sNullSet = new BasicState(); sNullSet.stateNumber = 6;
		BasicState sSink = new BasicState(); sSink.stateNumber = 7;
		BasicState sBlocked = new BasicState(); sBlocked.stateNumber = 8;
		s0.addTransition(new EpsilonTransition(rStop));
		afterPop.addTransition(new ActionTransition(sSink, 0, 0, false)); // depth-0 action -> returns false on pop!
		sBlocked.addTransition(new PredicateTransition(sSink, 0, 0, false)); // non-ctx-dep pred -> blocked at any depth!
		sPred.addTransition(new PrecedencePredicateTransition(sBlocked, 1));
		sAct.addTransition(new ActionTransition(sBlocked, -1, -1, false));
		sRange.addTransition(new RangeTransition(sSink, 1, 3));
		sNullSet.addTransition(new SetTransition(sSink, null));
		syn.states.addAll(Arrays.<ATNState>asList(s0, rStop, afterPop, sPred, sAct, sRange, sNullSet, sSink, sBlocked));

		PredictionContext popCtx = PredictionContext.EMPTY_LOCAL.getChild(afterPop.stateNumber);
		assertNull("Popping into depth-0 action must fail walkLook (L 289)",
			BoundedLL2Lookahead.computeLook(syn, rStop, popCtx, 1, null));
		assertNull("Post-pred failure must fail walkLook (L 333)",
			BoundedLL2Lookahead.computeLook(syn, sPred, PredictionContext.EMPTY_LOCAL, 1, null));
		assertNull("Post-action failure must fail walkLook (L 343)",
			BoundedLL2Lookahead.computeLook(syn, sAct, PredictionContext.EMPTY_LOCAL, 2, null));
		IntervalSet rangeLook = BoundedLL2Lookahead.computeLook(syn, sRange, PredictionContext.EMPTY_LOCAL, 0, null);
		assertTrue(rangeLook != null && rangeLook.contains(1) && rangeLook.contains(3));
		IntervalSet nullSetLook = BoundedLL2Lookahead.computeLook(syn, sNullSet, PredictionContext.EMPTY_LOCAL, 0, null);
		assertNotNull(nullSetLook);
		assertNull(BoundedLL2Lookahead.collectAfterToken(syn, sAct, 1, new BitSet(), true));
		BoundedLL2Lookahead.StepNode nNull1 = new BoundedLL2Lookahead.StepNode(s0, null, 0);
		BoundedLL2Lookahead.StepNode nNull2 = new BoundedLL2Lookahead.StepNode(s0, null, 0);
		BoundedLL2Lookahead.StepNode nNonNull = new BoundedLL2Lookahead.StepNode(s0, popCtx, 0);
		assertTrue(nNull1.equals(nNull2) && !nNull1.equals(nNonNull) && !nNonNull.equals(nNull1));

		// 2) BoundedLL2Optimizer:
		//    - helperEst > FREQ_INLINE_SIZE (L 104-105!) via 6 colliding tokens x 4 sparse LA(2) cases (=24 <= MAX_INNER_CASES, est > 325!)
		//    - directMaskCases on large FOLLOW (30 > MAX_DIRECT_OUTER_CASES=24) for 2-alt OptionalBlock fast-exit (L 309, 311, 315, 332!)
		//    - namedActionsMention collision on _ll2_0 (L 639!)
		StringBuilder bigToks = new StringBuilder();
		for (int i = 0; i < 45; i++) {
			bigToks.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		StringBuilder overBudget = new StringBuilder();
		overBudget.append("grammar Ll2OverBudget;\n");
		overBudget.append("@members { int _ll2_0; }\n");
		overBudget.append("start : bigCol optMask optSmall EOF ;\n");
		overBudget.append("bigCol : ");
		for (int i = 0; i < 6; i++) {
			if (i > 0) overBudget.append(" | ");
			overBudget.append("T").append(i).append(" (T10 | T42)");
			overBudget.append(" | T").append(i).append(" (T20 | T43)");
		}
		overBudget.append(" ;\n");
		// 2-alt OptionalBlock with 1 pure k>2 collision (T0) and 30 unique FOLLOW tokens (>24) -> directMaskCases fast-exit!
		overBudget.append("optMask : (T0 T1 T2)? (T0 T1 T3");
		for (int i = 5; i < 35; i++) {
			overBudget.append(" | T").append(i);
		}
		overBudget.append(") ;\n");
		// 2-alt OptionalBlock with 1 pure k>2 collision (T0) and 1 unique FOLLOW token (T5) -> altNum==2 fast-exit!
		overBudget.append("optSmall : (T0 T1 T2)? (T0 T1 T3 | T5) ;\n");
		overBudget.append(bigToks);
		BuiltModel om = buildModel(overBudget.toString(), "-bounded-ll2");
		for (RuleFunction rf : om.file.parser.funcs) {
			if ("bigCol".equals(rf.name)) {
				assertTrue("Oversized helper (> FREQ_INLINE_SIZE) must be skipped (L 105)",
					rf.directLl2Switches == null || rf.directLl2Switches.isEmpty());
			}
			else if ("optMask".equals(rf.name)) {
				assertNotNull("Large FOLLOW 2-alt optional fast-exit should emit DirectLL2Switch with mask",
					rf.directLl2Switches);
			}
			else if ("optSmall".equals(rf.name)) {
				assertNotNull("Single-token 2-alt optional fast-exit should emit DirectLL2Switch",
					rf.directLl2Switches);
			}
		}

		// 3) BoundedLL2Optimizer: buildPrecedenceCollisionArm with factory==null (L 575 + L 521!),
		//    and with two >4-token arms (L 572!), plus t1 <= 0 collision (L 250-251!)
		String precMaskG =
			"grammar PrecMaskNull;\n" +
			"start : e EOF ;\n" +
			"e : e T0 (T1 | T2 | T3 | T4 | T5) e\n" +
			"  | e T0 (T6 | T7 | T8 | T9 | T10) e\n" +
			"  | T11 ;\n" +
			"T0:'a'; T1:'b'; T2:'c'; T3:'d'; T4:'e'; T5:'f';\n" +
			"T6:'g'; T7:'h'; T8:'i'; T9:'j'; T10:'k'; T11:'l';\n";
		BuiltModel pm = buildModel(precMaskG, "-bounded-ll2");
		int eRuleIdx = pm.g.getRule("e").index;
		DecisionState innerPrecDs = null;
		for (DecisionState ds : pm.g.atn.decisionToState) {
			if (ds instanceof org.antlr.v4.runtime.atn.BlockStartState
					&& ds.ruleIndex == eRuleIdx && ds.getNumberOfTransitions() == 2) {
				innerPrecDs = ds;
				break;
			}
		}
		assertNotNull(innerPrecDs);
		int tokT0 = pm.g.getTokenType("T0");
		IntervalSet[] pAltFirst = new IntervalSet[innerPrecDs.getNumberOfTransitions()];
		int[] pAltPrec = new int[innerPrecDs.getNumberOfTransitions()];
		for (int a = 0; a < pAltFirst.length; a++) {
			pAltFirst[a] = IntervalSet.of(tokT0);
			pAltPrec[a] = a + 1;
		}
		BoundedLL2Optimizer.CollisionArmSpec nullFacSpec = new BoundedLL2Optimizer.CollisionArmSpec(
			null, pm.g, pm.factory.getTarget(), BoundedLL2Lookahead.buildSyntheticEmptyActionRules(pm.g), true);
		assertNull("Precedence arm with null factory & only >4-token alts hits L 575 & L 521",
			BoundedLL2Optimizer.buildPrecedenceCollisionArm(nullFacSpec, innerPrecDs, pAltFirst, pAltPrec, tokT0, "T0"));

		BoundedLL2Optimizer.CollisionArmSpec realFacSpec = new BoundedLL2Optimizer.CollisionArmSpec(
			pm.factory, pm.g, pm.factory.getTarget(), BoundedLL2Lookahead.buildSyntheticEmptyActionRules(pm.g), true);
		assertNotNull("Precedence arm with two >4-token alts hits L 572 second-mask guard",
			BoundedLL2Optimizer.buildPrecedenceCollisionArm(realFacSpec, innerPrecDs, pAltFirst, pAltPrec, tokT0, "T0"));

		// t1 == 0 (INVALID_TYPE) collision -> L 250-251!
		RuleFunction srf = new RuleFunction(pm.factory, pm.g.getRule("start"));
		ATN origAtn = pm.g.atn;
		try {
			ATN zeroAtn = new ATN(ATNType.PARSER, 10);
			BasicBlockStartState zDs = new BasicBlockStartState(); zDs.stateNumber = 0; zDs.decision = 0;
			BasicState z1 = new BasicState(); z1.stateNumber = 1;
			BasicState z2 = new BasicState(); z2.stateNumber = 2;
			BlockEndState zEnd = new BlockEndState(); zEnd.stateNumber = 3;
			zDs.endState = zEnd;
			zDs.addTransition(new EpsilonTransition(z1));
			zDs.addTransition(new EpsilonTransition(z2));
			z1.addTransition(new AtomTransition(zEnd, 0));
			z2.addTransition(new AtomTransition(zEnd, 0));
			zeroAtn.states.addAll(Arrays.<ATNState>asList(zDs, z1, z2, zEnd));
			zeroAtn.decisionToState.add(zDs);
			pm.g.atn = zeroAtn;
			assertNull("Colliding token t1 <= 0 must return null (L 251)",
				BoundedLL2Optimizer.analyzeStrongSll2(pm.factory, pm.g, zDs, pm.factory.getTarget()));

			// Structural candidate rejection branches (L 148, 165-166, 176, 184-189, 200-203)
			org.antlr.v4.tool.ast.GrammarAST zAst = new org.antlr.v4.tool.ast.GrammarAST(
				new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
			zAst.atnState = zDs;
			AltBlock badAb1 = new AltBlock(pm.factory, zAst, Collections.<CodeBlockForAlt>emptyList());
			badAb1.decision = 0; badAb1.stateNumber = 999; // empty alts + stateNumber mismatch
			AltBlock badAb2 = new AltBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badAb2.decision = 0; badAb2.stateNumber = 0;
			badAb2.deferredRule = srf;
			AltBlock badAb3 = new AltBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badAb3.decision = 0; badAb3.stateNumber = 0;
			badAb3.deferredLeftRecRule = srf;
			AltBlock badAb4 = new AltBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badAb4.decision = 0; badAb4.stateNumber = 0; // nAlts(2) != alts.size(1)
			OptionalBlock badOpt = new OptionalBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badOpt.decision = 0; badOpt.stateNumber = 0; // transition(1).target != endState
			org.antlr.v4.runtime.atn.StarLoopEntryState sLoop = new org.antlr.v4.runtime.atn.StarLoopEntryState();
			sLoop.stateNumber = 4; sLoop.decision = 1;
			sLoop.loopBackState = new org.antlr.v4.runtime.atn.StarLoopbackState();
			sLoop.loopBackState.stateNumber = 5;
			sLoop.addTransition(new EpsilonTransition(z1));
			sLoop.addTransition(new EpsilonTransition(z2));
			org.antlr.v4.tool.ast.GrammarAST sAst = new org.antlr.v4.tool.ast.GrammarAST(
				new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.CLOSURE, "*"));
			sAst.atnState = sLoop;
			StarBlock badStar = new StarBlock(pm.factory, sAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badStar.decision = 0; badStar.stateNumber = 0; // ds is BasicBlockStartState, not StarLoopEntryState
			StarBlock badStarPrec = new StarBlock(pm.factory, sAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			sLoop.precedenceRuleDecision = true;
			zeroAtn.decisionToState.add(sLoop);
			badStarPrec.decision = 1; badStarPrec.stateNumber = 4; // precedenceRuleDecision == true!
			AltBlock badAbNullAlts = new AltBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badAbNullAlts.alts = null; // null alts branch in collectCandidates & isStructuralCandidate
			AltBlock badAbPreamble = new AltBlock(pm.factory, zAst, Collections.singletonList(new CodeBlockForAlt(pm.factory)));
			badAbPreamble.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pm.factory, "_la"));
			srf.code = Arrays.<SrcOp>asList(badAb1, badAb2, badAb3, badAb4, badOpt, badStar, badStarPrec, badAbNullAlts, badAbPreamble);
			BoundedLL2Optimizer.optimize(srf, pm.factory, pm.g);
			assertNull(srf.directLl2Switches);
		}
		finally {
			pm.g.atn = origAtn;
		}
	}

	@Test
	public void testHugeRuleArmScannerChoiceLabelAndNameEdgeBranches() {
		String gText =
			"grammar HugeScannerEdges;\n" +
			"@members { int _customGuard; }\n" +
			"start : (A B | B A) (A B)? (A B)* (A B)+ A? A* sub[1] ;\n" +
			"sub[int x] : A ;\n" +
			"A:'a'; B:'b';\n";
		BuiltModel m = buildModel(gText);
		ParserFactory pf = m.factory;
		Grammar g = m.g;
		Rule rStart = g.getRule("start");
		pf.getController().currentRule.push(m.file.parser.funcs.get(0));
		org.antlr.v4.tool.ast.GrammarAST blkAst =
			(org.antlr.v4.tool.ast.GrammarAST) ((org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.ALT))
				.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		org.antlr.v4.tool.ast.GrammarAST optAst =
			(org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.OPTIONAL);
		org.antlr.v4.tool.ast.GrammarAST starAst =
			(org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.CLOSURE);
		org.antlr.v4.tool.ast.GrammarAST plusAst =
			(org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.POSITIVE_CLOSURE);
		org.antlr.v4.tool.ast.GrammarAST tokAst =
			(org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.TOKEN_REF);

		Decl locDecl = new Decl(pf, "loc", "int loc");
		locDecl.isLocal = true;
		Decl nonLocDecl = new Decl(pf, "fld", "int fld");
		nonLocDecl.isLocal = false;

		// 1) isSwitchChoice branches: LL1AltBlock(altTests non-empty), StarBlock(directPrecSwitch==null),
		//    PlusBlock(alts.size()==1 & >1), OptionalBlock(alts.size()==1 & >1), Choice(alts==null)
		LL1AltBlock ll1Tests = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ll1Tests.altTests = Collections.singletonList(new TestSetInline(pf, blkAst, IntervalSet.of(1), 64));
		StarBlock starNoPrec = new StarBlock(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		PlusBlock plusOne = new PlusBlock(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		PlusBlock plusTwo = new PlusBlock(pf, plusAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		OptionalBlock optOne = new OptionalBlock(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		OptionalBlock optTwo = new OptionalBlock(pf, optAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		AltBlock nullAltsChoice = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		nullAltsChoice.alts = null;

		// 2) inspectSwitchArm & findSafeSplitIndex: locals non-empty, leading null op, Action(chunks==null, size==2, ActionTemplate),
		//    and oversized safe arm (> MAX_HELPER_BYTES) with NO inner outlineable choice (L 146 false!)
		CodeBlockForAlt armWithLocals = new CodeBlockForAlt(pf);
		armWithLocals.addLocalDecl(locDecl);
		armWithLocals.addOp(new MatchToken(pf, tokAst));

		org.antlr.v4.codegen.model.Action actNullChunks = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		actNullChunks.chunks = null;
		org.antlr.v4.codegen.model.Action actTwoChunks = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		actTwoChunks.chunks = Arrays.<org.antlr.v4.codegen.model.chunk.ActionChunk>asList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, "a"),
			new org.antlr.v4.codegen.model.chunk.ActionText(null, "b"));
		org.antlr.v4.codegen.model.Action actTemplate = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		actTemplate.chunks = Collections.<org.antlr.v4.codegen.model.chunk.ActionChunk>singletonList(
			new org.antlr.v4.codegen.model.chunk.ActionTemplate(null, null));

		CodeBlockForAlt armLeadingOps = new CodeBlockForAlt(pf);
		armLeadingOps.ops = Arrays.<SrcOp>asList(actTemplate, null, actNullChunks);
		CodeBlockForAlt armLeadingTwo = new CodeBlockForAlt(pf);
		armLeadingTwo.ops = Arrays.<SrcOp>asList(actTwoChunks, new MatchToken(pf, tokAst));

		// Oversized arm (> MAX_HELPER_BYTES = 1800) with plain MatchTokens -> out.size() == before -> emits whole arm!
		CodeBlockForAlt armHuge = new CodeBlockForAlt(pf);
		for (int i = 0; i < 260; i++) {
			armHuge.addOp(new MatchToken(pf, tokAst));
		}

		// 3) scanSafeToOutline & scanChoiceSafe deep rejections:
		//    AddToLabelList(null, local, non-local), InvokeRule(local label, argExprsChunks),
		//    nested CodeBlockForAlt(locals, bad preamble), Choice(local label, bad preamble),
		//    LL1OptionalBlockSingleAlt / LL1StarBlockSingleAlt / LL1PlusBlockSingleAlt (singleTokenMatch & bad loopExpr/iteration),
		//    AltBlock(deferredRule / deferredLeftRecRule), StarBlock(singleTokenMatch & bad iteration), PlusBlock
		TestSetInline badLaTest = new TestSetInline(pf, blkAst, IntervalSet.of(1), 64);
		badLaTest.varName = "_bad";
		CaptureNextToken badOp = new CaptureNextToken(pf, "t");
		org.antlr.v4.codegen.model.AddToLabelList addNull = new org.antlr.v4.codegen.model.AddToLabelList(pf, "list", null);
		org.antlr.v4.codegen.model.AddToLabelList addLoc = new org.antlr.v4.codegen.model.AddToLabelList(pf, "list", locDecl);
		org.antlr.v4.codegen.model.AddToLabelList addNonLoc = new org.antlr.v4.codegen.model.AddToLabelList(pf, "list", nonLocDecl);

		org.antlr.v4.tool.ast.GrammarAST subRefAst =
			(org.antlr.v4.tool.ast.GrammarAST) rStart.ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.RULE_REF);
		InvokeRule irLocLbl = new InvokeRule(pf, subRefAst, null);
		irLocLbl.labels = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		irLocLbl.labels.add(null);
		irLocLbl.labels.add(locDecl);
		InvokeRule irArgs = new InvokeRule(pf, subRefAst, null);
		irArgs.argExprsChunks = Collections.<org.antlr.v4.codegen.model.chunk.ActionChunk>singletonList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, "1"));

		CodeBlockForAlt nestedLoc = new CodeBlockForAlt(pf);
		nestedLoc.addLocalDecl(locDecl);
		CodeBlockForAlt nestedBadPre = new CodeBlockForAlt(pf);
		nestedBadPre.addPreambleOp(badOp);

		AltBlock cLocLbl = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		cLocLbl.label = locDecl;
		AltBlock cDefRule = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		cDefRule.deferredRule = m.file.parser.funcs.get(0);
		AltBlock cDefLr = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		cDefLr.deferredLeftRecRule = m.file.parser.funcs.get(0);
		AltBlock cBadPre = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		cBadPre.preamble = Collections.<SrcOp>singletonList(badOp);

		LL1OptionalBlockSingleAlt optBadExpr = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		optBadExpr.expr = badLaTest;
		LL1StarBlockSingleAlt starBadIter = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		starBadIter.iteration = Collections.<SrcOp>singletonList(badOp);
		LL1StarBlockSingleAlt starBadExpr = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		starBadExpr.loopExpr = badLaTest;
		LL1PlusBlockSingleAlt plusBadIter = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		plusBadIter.iteration = Collections.<SrcOp>singletonList(badOp);
		LL1PlusBlockSingleAlt plusBadExpr = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		plusBadExpr.loopExpr = badLaTest;
		StarBlock starSingle = new StarBlock(pf, starAst, Collections.singletonList(armWithLocals));
		CodeBlockForAlt singleTokAlt = new CodeBlockForAlt(pf);
		singleTokAlt.addOp(new MatchToken(pf, tokAst));
		LL1OptionalBlockSingleAlt optSingle = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(singleTokAlt));
		LL1StarBlockSingleAlt starSingleLl1 = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(singleTokAlt));

		List<CodeBlockForAlt> scanArms = new ArrayList<CodeBlockForAlt>();
		scanArms.addAll(Arrays.asList(armWithLocals, armLeadingOps, armLeadingTwo, armHuge));
		for (SrcOp probe : Arrays.<SrcOp>asList(
				addNull, addLoc, addNonLoc, irLocLbl, irArgs, nestedLoc, nestedBadPre,
				cLocLbl, cDefRule, cDefLr, cBadPre, optBadExpr, starBadIter, starBadExpr,
				plusBadIter, plusBadExpr, starSingle, optSingle, starSingleLl1, plusOne)) {
			CodeBlockForAlt a = new CodeBlockForAlt(pf);
			a.addOp(probe);
			for (int k = 0; k < 25; k++) {
				a.addOp(new MatchToken(pf, tokAst));
			}
			scanArms.add(a);
		}
		AltBlock topSwitch = new AltBlock(pf, blkAst, scanArms);
		List<HugeRuleArmScanner.ArmCandidate> out = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(
			Arrays.<SrcOp>asList(ll1Tests, starNoPrec, plusOne, plusTwo, optOne, optTwo, nullAltsChoice, topSwitch),
			g, out);
		assertFalse("Expected safe synthetic arms (including huge arm) to be collected", out.isEmpty());

		// 4) buildReservedNames & namedActionsMention edge branches (L 385, 388, 407, 411)
		assertTrue(HugeRuleArmScanner.namedActionsMention(g, "_customGuard"));
		assertFalse(HugeRuleArmScanner.namedActionsMention(g, "_notPresent"));
		java.util.Map<String, org.antlr.v4.tool.ast.ActionAST> origNamed = g.namedActions;
		org.antlr.v4.misc.OrderedHashMap<String, Rule> origRules = g.rules;
		try {
			g.namedActions = Collections.singletonMap("nullAct", null);
			assertFalse(HugeRuleArmScanner.namedActionsMention(g, "_customGuard"));
			g.namedActions = null;
			assertFalse(HugeRuleArmScanner.namedActionsMention(g, "_customGuard"));
			g.rules = null;
			assertNotNull(HugeRuleArmScanner.buildReservedNames(g));
		}
		finally {
			g.namedActions = origNamed;
			g.rules = origRules;
		}
	}
}
