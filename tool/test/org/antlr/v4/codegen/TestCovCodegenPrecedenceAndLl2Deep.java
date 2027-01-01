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
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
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
}
