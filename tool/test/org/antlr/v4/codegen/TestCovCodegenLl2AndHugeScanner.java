/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.ArgAction;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm;
import org.antlr.v4.codegen.model.DirectLL2Switch.DirectCase;
import org.antlr.v4.codegen.model.DirectLL2Switch.MaskCase;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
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
import org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch;
import org.antlr.v4.codegen.model.StarBlock.PrecCase;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.StringWriter;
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
 * Behavioral coverage tests for {@link DirectJavaLl2ChoiceSupport},
 * {@link BoundedLL2Optimizer}, {@link BoundedLL2Lookahead}, and
 * {@link HugeRuleArmScanner}.
 */
public class TestCovCodegenLl2AndHugeScanner {

	private static final class BuiltModel {
		final Grammar g;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Grammar g, ParserFactory factory, ParserFile file) {
			this.g = g;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel build(String grammarText, String... extraArgs) {
		List<String> args = new ArrayList<String>();
		args.add("-bounded-ll2");
		args.addAll(Arrays.asList(extraArgs));
		Tool tool = new Tool(args.toArray(new String[0]));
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
		return new BuiltModel(g, pf, file);
	}

	@Test
	public void testDirectJavaLl2ChoiceSupportAllEmissionBranches() throws Exception {
		BuiltModel m = build(
			"grammar Ll2Emit;\n" +
			"s : (A | B)* C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ;\n");
		ParserFactory pf = m.factory;

		// 1. emitStarBlockLl2 with non-empty iteration op list
		GrammarAST starAst = m.g.getRule("s").ast.getNodesWithType(ANTLRParser.CLOSURE).get(0);
		StarBlock sb = new StarBlock(pf, starAst, Arrays.asList(new CodeBlockForAlt(pf)));
		sb.stateNumber = 10;
		sb.loopBackStateNumber = 12;
		sb.directLl2 = new DirectLL2Switch(pf, 0, 10, "_ll2Predict_0",
			Collections.<DirectCase>emptyList(), Collections.<CollisionArm>emptyList(), true);
		sb.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		StringWriter swStar = new StringWriter();
		DirectJavaWriter dwStar = new DirectJavaWriter(swStar, 72);
		DirectJavaLl2ChoiceSupport.emitStarBlockLl2(dwStar, m.file.parser, sb, "Token", null);
		String starOut = swStar.toString();
		assertTrue(starOut.contains("_alt = _ll2Predict_0(10);"));
		assertTrue(starOut.contains("_la = _input.LA(1);"));
		assertTrue(starOut.contains("_alt = _ll2Predict_0(12);"));

		// 2. emitDirectPrecSwitch with short[] LL(1) table and EMPTY ll2Arms (direct fallback branch)
		short[] tbl = new short[]{0, (short) ((2 << 8) | 1), -1};
		DirectPrecSwitch dpsNoLl2 = new DirectPrecSwitch(
			5, 1, 20, 4, Collections.<PrecCase>emptyList(), tbl, Collections.<CollisionArm>emptyList());
		StringWriter swNoLl2 = new StringWriter();
		DirectJavaLl2ChoiceSupport.emitDirectPrecSwitch(new DirectJavaWriter(swNoLl2, 72), dpsNoLl2);
		String noLl2Out = swNoLl2.toString();
		assertTrue(noLl2Out.contains("private static final short[] _PREC_TBL_5"));
		assertTrue(noLl2Out.contains("return _syncPredict(_pstate, 5) == 1 ? -1 : 0;"));
		assertFalse(noLl2Out.contains("_precSwitchLl2_5"));

		// 3. emitDirectPrecSwitch with unified CollisionArm LL(2) arms covering:
		//    (a) innerMaskCases non-empty + 1 innerCase with 2 tokens (emitEqualityReturn with '||'!),
		//    (b) innerMaskCases non-empty + 2 innerCases (inner switch(_la2) + MaskCase with prec!),
		//    (c) innerMaskCases empty (pure switch(_input.LA(2))!).
		TestSetInline maskLa2 = new TestSetInline(pf, null, IntervalSet.of(3, 6), 64);
		maskLa2.varName = "_la2";
		CollisionArm armEqMask = new CollisionArm("A",
			Collections.singletonList(new DirectCase(new String[]{"B", "C"}, 1, 3)),
			Collections.singletonList(new MaskCase(maskLa2, false, 2, 4)));
		CollisionArm armSwitchMask = new CollisionArm("D",
			Arrays.asList(
				new DirectCase(new String[]{"A"}, 1, 2),
				new DirectCase(new String[]{"B"}, 2, 5)),
			Collections.singletonList(new MaskCase(maskLa2, false, 3, 6)));
		CollisionArm armPureSwitch = new CollisionArm("E",
			Collections.singletonList(new DirectCase(new String[]{"F"}, 1, 7)),
			Collections.<MaskCase>emptyList());
		DirectPrecSwitch dpsRich = new DirectPrecSwitch(
			6, 1, 22, 5, Collections.<PrecCase>emptyList(), tbl,
			Arrays.asList(armEqMask, armSwitchMask, armPureSwitch));
		StringWriter swRich = new StringWriter();
		DirectJavaLl2ChoiceSupport.emitDirectPrecSwitch(new DirectJavaWriter(swRich, 72), dpsRich);
		String richOut = swRich.toString();
		assertTrue("Expected equality || chain", richOut.contains("_la2==B || _la2==C"));
		assertTrue("Expected precedence guard on equality arm", richOut.contains("return _p <= 3 ? 1 : 0;"));
		assertTrue("Expected inner switch(_la2) alongside mask", richOut.contains("switch (_la2)"));
		assertTrue("Expected precedence guard on mask arm", richOut.contains("return _p <= 6 ? 3 : 0;"));
		assertTrue("Expected pure switch(_input.LA(2))", richOut.contains("switch (_input.LA(2))"));

		// 4. emitDirectLl2Switch collision arm with innerMaskCases AND >= 2 innerCases (switch(_la2) + mask)
		MaskCase mcLa2 = new MaskCase(maskLa2, true, 3);
		CollisionArm colSwitchMask = new CollisionArm("A",
			Arrays.asList(
				new DirectCase(new String[]{"B"}, 1),
				new DirectCase(new String[]{"C"}, 2)),
			Collections.singletonList(mcLa2));
		DirectLL2Switch ll2Switch = new DirectLL2Switch(
			pf, 7, 30, "_ll2Predict_7",
			Collections.singletonList(new DirectCase(new String[]{"D"}, 1)),
			Collections.<MaskCase>emptyList(),
			Collections.singletonList(colSwitchMask),
			false);
		StringWriter swCol = new StringWriter();
		DirectJavaLl2ChoiceSupport.emitDirectLl2Switch(new DirectJavaWriter(swCol, 72), ll2Switch);
		String colOut = swCol.toString();
		assertTrue(colOut.contains("switch (_la2)"));
		assertTrue(colOut.contains("_la2==EOF || "));
		assertTrue(colOut.contains("return 3;"));
	}

	@Test
	public void testBoundedLl2OptimizerAndLookaheadRejectionBranches() {
		// 1. superClass & force_atn disable BoundedLL2Optimizer cleanly
		BuiltModel superM = build(
			"grammar SuperSkip;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"s : ID '=' | ID '(' ;\nID : [a-z]+ ;\n");
		assertNull(superM.file.parser.funcs.get(0).directLl2Switches);

		BuiltModel forceAtnM = build(
			"grammar ForceAtnSkip;\ns : ID '=' | ID '(' ;\nID : [a-z]+ ;\n", "-Xforce-atn");
		assertNull(forceAtnM.file.parser.funcs.get(0).directLl2Switches);

		// 2. Non-greedy StarBlock, EOF collision, > MAX_COLLISION_TOKENS, single-token OptionalBlock
		BuiltModel edgeM = build(
			"grammar Ll2Edges;\n" +
			"eofCol : ('a')? | ('b')? ;\n" +
			"root : ngStar | manyCols | singleOpt ;\n" +
			"ngStar : (ID '=' | ID '(')*? ';' ;\n" +
			"manyCols : (T1|T2|T3|T4|T5|T6|T7|T8|T9) '=' | (T1|T2|T3|T4|T5|T6|T7|T8|T9) '(' ;\n" +
			"singleOpt : 'q'? ID ;\n" +
			"T1:'a'; T2:'b'; T3:'c'; T4:'d'; T5:'e'; T6:'f'; T7:'g'; T8:'h'; T9:'i';\n" +
			"ID : [j-z]+ ;\n");
		for (RuleFunction rf : edgeM.file.parser.funcs) {
			if ("ngStar".equals(rf.name) || "eofCol".equals(rf.name)
					|| "manyCols".equals(rf.name) || "singleOpt".equals(rf.name)) {
				assertNull("Expected skip on " + rf.name, rf.directLl2Switches);
			}
		}

		// 3. Direct helper edge cases: invalid token <= 0, > 2 bitset words (3 disjoint words), empty switch estimate
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(edgeM.factory, IntervalSet.of(Token.EOF), 1, "_la"));
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(edgeM.factory, IntervalSet.of(0, 2), 1, "_la"));
		IntervalSet threeWords = new IntervalSet();
		threeWords.add(1); threeWords.add(3);
		threeWords.add(66); threeWords.add(68);
		threeWords.add(130); threeWords.add(132);
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(edgeM.factory, threeWords, 1, "_la"));
		assertNull(BoundedLL2Optimizer.toTokenNames(edgeM.g, edgeM.factory.getTarget(), IntervalSet.of(0)));
		assertEquals(0, BoundedLL2Optimizer.estimateSwitchBytes(new IntervalSet()));

		// 4. StepNode.equals / hashCode edge cases + collectAfterToken on RuleStopState with non-empty ctx
		ATNState s0 = edgeM.g.atn.states.get(0);
		ATNState s1 = edgeM.g.atn.states.get(1);
		BoundedLL2Lookahead.StepNode a = new BoundedLL2Lookahead.StepNode(s0, PredictionContext.EMPTY_LOCAL, 0);
		BoundedLL2Lookahead.StepNode b = new BoundedLL2Lookahead.StepNode(s0, PredictionContext.EMPTY_LOCAL, 1);
		BoundedLL2Lookahead.StepNode c = new BoundedLL2Lookahead.StepNode(s1, PredictionContext.EMPTY_LOCAL, 0);
		BoundedLL2Lookahead.StepNode d = new BoundedLL2Lookahead.StepNode(s0, null, 0);
		assertEquals(a, a);
		assertFalse(a.equals(null));
		assertFalse(a.equals("str"));
		assertNotEquals(a, b);
		assertNotEquals(a, c);
		assertNotEquals(a, d);
		assertEquals(d.hashCode(), new BoundedLL2Lookahead.StepNode(s0, null, 0).hashCode());

		// Ensure buildSyntheticEmptyActionRules returns null when grammar has no LR rules
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(edgeM.g));
		DecisionState ds = edgeM.g.atn.decisionToState.get(0);
		assertNull(BoundedLL2Optimizer.analyzeStrongSll2(edgeM.g, ds, edgeM.factory.getTarget()));
	}

	@Test
	public void testHugeRuleArmScannerSafetyChecksAndCandidateCollection() {
		BuiltModel m = build(
			"grammar HugeScan;\n" +
			"s : 'p' (A B | C) ;\n" +
			"optR : (A | B)? ;\n" +
			"starR : (A | B)* ;\n" +
			"plusR : (A | B)+ ;\n" +
			"predR : {true}? A ;\n" +
			"notR : ~A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		ParserFactory pf = m.factory;
		Grammar g = m.g;
		GrammarAST blkAst = g.getRule("s").ast.getNodesWithType(ANTLRParser.BLOCK).get(1);
		GrammarAST tokAst = g.getRule("s").ast.getNodesWithType(ANTLRParser.TOKEN_REF).get(0);
		GrammarAST optAst = g.getRule("optR").ast.getNodesWithType(ANTLRParser.OPTIONAL).get(0);
		GrammarAST starAst = g.getRule("starR").ast.getNodesWithType(ANTLRParser.CLOSURE).get(0);
		GrammarAST plusAst = g.getRule("plusR").ast.getNodesWithType(ANTLRParser.POSITIVE_CLOSURE).get(0);
		org.antlr.v4.tool.ast.ActionAST predAst = (org.antlr.v4.tool.ast.ActionAST)
			g.getRule("predR").ast.getNodesWithType(ANTLRParser.SEMPRED).get(0);
		List<HugeRuleArmScanner.ArmCandidate> out = new ArrayList<HugeRuleArmScanner.ArmCandidate>();

		// Null & empty guards
		HugeRuleArmScanner.collectCandidates(null, g, out);
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(null), g, out);
		assertTrue(out.isEmpty());

		// Helper that wraps ops inside an AltBlock arm with enough MatchTokens to pass MIN_OUTLINE_ARM_BYTES
		// when safe, and checks whether HugeRuleArmScanner accepts or rejects the arm.
		Action userAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		userAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "int x = 1;"));
		assertFalse("User Action must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, userAct));
		assertFalse("ArgAction must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst,
			new ArgAction(pf, null, "ctx")));
		assertFalse("CaptureNextToken must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst,
			new CaptureNextToken(pf, "_t")));
		assertFalse("Sync must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst,
			new Sync(pf, null, IntervalSet.of(1), 1, "s")));
		assertFalse("CaptureNextTokenType with non-_la var must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst,
			new CaptureNextTokenType(pf, "_other")));

		SemPred nonPrecPred = new SemPred(pf, predAst);
		nonPrecPred.hasDirectPrecedence = false;
		assertFalse("Non-precedence SemPred must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, nonPrecPred));

		SemPred precWithFail = new SemPred(pf, predAst);
		precWithFail.hasDirectPrecedence = true;
		precWithFail.failChunks = Collections.<ActionChunk>singletonList(new ActionText(null, "\"msg\""));
		assertFalse("Precedence SemPred with failChunks must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, precWithFail));

		SemPred purePrecPred = new SemPred(pf, predAst);
		purePrecPred.hasDirectPrecedence = true;
		assertTrue("Pure direct-precedence SemPred must be accepted and set needsPrecParam",
			isArmOutlineable(pf, g, blkAst, tokAst, purePrecPred));

		// Local-labeled MatchToken, AddToLabelList, TestSetInline non-_la, MatchNotSet non-_la
		Decl localDecl = new TokenDecl(pf, "loc");
		localDecl.isLocal = true;
		MatchToken localMatch = new MatchToken(pf, tokAst);
		localMatch.labels.add(localDecl);
		assertFalse("Local-labeled MatchToken must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, localMatch));

		AddToLabelList localAdd = new AddToLabelList(pf, "xs", localDecl);
		assertFalse("Local AddToLabelList must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, localAdd));

		TestSetInline badVarTest = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		badVarTest.varName = "_x";
		assertFalse("Non-_la TestSetInline must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, badVarTest));

		MatchNotSet badNotSet = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("notR".equals(rf.name) && rf.code != null) {
				for (SrcOp op : rf.code) {
					if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
						for (SrcOp inner : ((CodeBlockForAlt) op).ops) {
							if (inner instanceof MatchNotSet) {
								badNotSet = (MatchNotSet) inner;
							}
						}
					}
				}
			}
		}
		assertNotNull("Expected MatchNotSet in notR model", badNotSet);
		badNotSet.expr = badVarTest;
		assertFalse("MatchNotSet with non-_la expr must block arm outlining", isArmOutlineable(pf, g, blkAst, tokAst, badNotSet));

		// Choice subclasses: LL1AltBlock (deferredSync, bad altTests, defaultArmTest), LL1Optional/Star/Plus fused var,
		// AltBlock compactTwoAlt & deferredRule, StarBlock with directPrecSwitch, PlusBlock, InlineOpGroup
		LL1AltBlock defSyncLl1 = new LL1AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf)));
		defSyncLl1.deferredSync = true;
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, defSyncLl1));

		LL1AltBlock badAltTestLl1 = new LL1AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf)));
		badAltTestLl1.altTests = Collections.singletonList(badVarTest);
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, badAltTestLl1));

		LL1AltBlock badDefArmLl1 = new LL1AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf)));
		badDefArmLl1.defaultArmTest = badVarTest;
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, badDefArmLl1));

		AltBlock deferredAlt = new AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf)));
		deferredAlt.deferredRule = m.file.parser.funcs.get(0);
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, deferredAlt));

		AltBlock compactTwo = new AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf)));
		compactTwo.compactTwoAlt = true;
		assertTrue(isArmOutlineable(pf, g, blkAst, tokAst, compactTwo));

		PlusBlock multiPlus = new PlusBlock(pf, plusAst,
			Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		assertTrue(isArmOutlineable(pf, g, blkAst, tokAst, multiPlus));

		OptionalBlock multiOpt = new OptionalBlock(pf, optAst,
			Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		assertTrue(isArmOutlineable(pf, g, blkAst, tokAst, multiOpt));

		LL1OptionalBlockSingleAlt optSingle = findOp(m.file.parser.funcs, "optR", LL1OptionalBlockSingleAlt.class);
		assertNotNull(optSingle);
		optSingle.expr = badVarTest;
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, optSingle));

		LL1StarBlockSingleAlt starSingle = findOp(m.file.parser.funcs, "starR", LL1StarBlockSingleAlt.class);
		assertNotNull(starSingle);
		starSingle.loopExpr = badVarTest;
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, starSingle));

		LL1PlusBlockSingleAlt plusSingle = findOp(m.file.parser.funcs, "plusR", LL1PlusBlockSingleAlt.class);
		assertNotNull(plusSingle);
		plusSingle.loopExpr = badVarTest;
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, plusSingle));

		// Leading synthetic ActionTemplate is skipped by findSafeSplitIndex!
		CodeBlockForAlt synthArm = new CodeBlockForAlt(pf);
		Action synthAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		synthAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, null));
		synthArm.addOp(synthAct);
		for (int i = 0; i < 6; i++) {
			synthArm.addOp(new MatchToken(pf, tokAst));
		}
		AltBlock synthChoice = new AltBlock(pf, blkAst, Collections.singletonList(synthArm));
		List<HugeRuleArmScanner.ArmCandidate> synthOut = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(synthChoice), g, synthOut);
		assertEquals(1, synthOut.size());
		assertEquals(1, synthOut.get(0).splitIdx);

		// InlineOpGroup + nested CodeBlockForAlt with locals
		CodeBlockForAlt innerLocBlk = new CodeBlockForAlt(pf);
		innerLocBlk.addLocalDecl(localDecl);
		assertFalse(isArmOutlineable(pf, g, blkAst, tokAst, new InlineOpGroup(pf, Collections.<SrcOp>singletonList(innerLocBlk))));

		// StarBlock with directPrecSwitch + non-empty iteration
		StarBlock precStar = new StarBlock(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		precStar.directPrecSwitch = new DirectPrecSwitch(0, 1, 2, 1, Collections.<PrecCase>emptyList());
		precStar.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		assertTrue(isArmOutlineable(pf, g, blkAst, tokAst, precStar));
	}

	private static <T extends SrcOp> T findOp(List<RuleFunction> funcs, String ruleName, Class<T> cls) {
		for (RuleFunction rf : funcs) {
			if (ruleName.equals(rf.name) && rf.code != null) {
				for (SrcOp op : rf.code) {
					if (cls.isInstance(op)) {
						return cls.cast(op);
					}
					if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
						for (SrcOp inner : ((CodeBlockForAlt) op).ops) {
							if (cls.isInstance(inner)) {
								return cls.cast(inner);
							}
						}
					}
				}
			}
		}
		return null;
	}

	private static boolean isArmOutlineable(ParserFactory pf, Grammar g, GrammarAST blkAst, GrammarAST tokAst, SrcOp probeOp) {
		CodeBlockForAlt arm = new CodeBlockForAlt(pf);
		// Put MatchTokens first so probeOp is inside suffix (not skipped as leading prec pred)
		for (int i = 0; i < 6; i++) {
			arm.addOp(new MatchToken(pf, tokAst));
		}
		arm.addOp(probeOp);
		AltBlock outer = new AltBlock(pf, blkAst, Collections.singletonList(arm));
		List<HugeRuleArmScanner.ArmCandidate> found = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(outer), g, found);
		return !found.isEmpty();
	}

	@Test
	public void testIter4SurgicalLl2AndHugeOutlinerTailBranches() {
		// 1) BoundedLL2Optimizer L165 (preamble non-empty), L311 (directMask fallback returns null when >2 words),
		//    L332-333 (2-alt greedy StarBlock fast-exit with directMask vs single altNum==2 vs altNum==1),
		//    L507 (analyzeStrongSll2 with null factory needing mask-assisted inner arm!)
		StringBuilder tok160 = new StringBuilder();
		for (int i = 1; i <= 140; i++) {
			tok160.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		StringBuilder maskToks = new StringBuilder();
		for (int i = 2; i <= 27; i++) {
			if (i > 2) maskToks.append('|');
			maskToks.append("T").append(i);
		}
		StringBuilder followWide = new StringBuilder("T1");
		for (int i = 2; i <= 23; i++) {
			followWide.append("|T").append(i);
		}
		followWide.append("|T66|T67|T130|T131");
		StringBuilder followOneWord = new StringBuilder("T1");
		for (int i = 2; i <= 27; i++) {
			followOneWord.append("|T").append(i);
		}
		String ll2TailG =
			"grammar Ll2Tail;\n" +
			"start : starMaskFail (" + followWide + ")\n" +
			"      | starMaskOk (" + followOneWord + ")\n" +
			"      | starMaskPlusChosen (" + followOneWord + ")\n" +
			"      | starExit1Tok T2\n" +
			"      | starAlt1Only T1\n" +
			"      | maskArm\n" +
			"      ;\n" +
			"starMaskFail : (T1 T3)* ;\n" +
			"starMaskOk : (T1 T3)* ;\n" +
			"starMaskPlusChosen : (T1 T3 | T28 T29)* ;\n" +
			"starExit1Tok : (T1 T3)* ;\n" +
			"starAlt1Only : (T1 T3 | T4 T5)* ;\n" +
			"maskArm : T1 (" + maskToks + ") | T1 T30 ;\n" +
			tok160;
		BuiltModel m = build(ll2TailG);
		assertNotNull(m.file);

		// L507: call analyzeStrongSll2 with null factory on maskArm decision (needs mask-assisted inner arm!)
		DecisionState maskDs = null;
		for (int d = 0; d < m.g.atn.decisionToState.size(); d++) {
			DecisionState ds = m.g.atn.decisionToState.get(d);
			if (ds != null && "maskArm".equals(m.g.getRule(ds.ruleIndex).name)) {
				maskDs = ds;
				break;
			}
		}
		assertNotNull(maskDs);
		assertNull("Null factory must reject mask-assisted inner arm (L507)",
			BoundedLL2Optimizer.analyzeStrongSll2(m.g, maskDs, m.factory.getTarget()));

		// L165: AltBlock with non-empty preamble AND null preamble passed to BoundedLL2Optimizer.optimize
		RuleFunction maskRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("maskArm".equals(rf.name)) {
				maskRf = rf;
				break;
			}
		}
		assertNotNull(maskRf);
		GrammarAST blkAst = m.g.getRule("maskArm").ast.getNodesWithType(ANTLRParser.BLOCK).get(0);
		AltBlock preAlt = new AltBlock(m.factory, blkAst, Arrays.asList(new CodeBlockForAlt(m.factory), new CodeBlockForAlt(m.factory)));
		preAlt.addPreambleOp(new CaptureNextTokenType(m.factory, "_la"));
		AltBlock nullPreAlt = new AltBlock(m.factory, blkAst, Arrays.asList(new CodeBlockForAlt(m.factory), new CodeBlockForAlt(m.factory)));
		nullPreAlt.preamble = null;
		RuleFunction preRf = new RuleFunction(m.factory, m.g.getRule("maskArm"));
		preRf.code = Arrays.<SrcOp>asList(preAlt, nullPreAlt);
		BoundedLL2Optimizer.optimize(preRf, m.factory, m.g);
		assertNull(preAlt.directLl2);

		// 2) HugeRuleOutliner L98 (dedup shrinks estimate below OUTLINE_TARGET_BYTES!),
		//    L140 (MatchNotSet & compactSetT1 inside huge rule), L167 (LL1OptionalBlockSingleAlt singleToken vs set),
		//    and HugeRuleArmScanner L114 (single-alt & multi-alt OptionalBlock/PlusBlock),
		//    L146 (huge arm WITH inner outlineable switch -> out.size() > before!), L179 (non-template 1-chunk Action)!
		StringBuilder hugeNotG = new StringBuilder(
			"grammar HugeNotSet;\n" +
			"start : bigArm | dedupShrink ;\n");
		hugeNotG.append("bigArm : T1 ~T2 (T1 | T2) T3? (T4 | T5)? T7+");
		for (int i = 0; i < 850; i++) {
			hugeNotG.append(" T").append((i % 5) + 1);
		}
		hugeNotG.append(" | T6 ;\n");
		// dedupShrink: repeated 4-word MatchSet so initial est >= APPROACHING_LIMIT (6000)
		// and after deduplicating into 1 _inSet helper, est drops below OUTLINE_TARGET_BYTES (5500) -> closes L98!
		hugeNotG.append("dedupShrink :");
		for (int i = 0; i < 100; i++) {
			hugeNotG.append(" (T1 | T3 | T66 | T68 | T130 | T132 | T194 | T196)");
		}
		hugeNotG.append(" ;\n");
		for (int i = 1; i <= 200; i++) {
			hugeNotG.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		BuiltModel hugeM = build(hugeNotG.toString());
		assertNotNull(hugeM.file);

		// HugeRuleArmScanner L146 (huge arm > MAX_HELPER_BYTES containing an inner outlineable switch -> out.size() > before!)
		// and L179 (leading 1-chunk ActionText -> isSyntheticLeftRecAction false!)
		GrammarAST optAst = hugeM.g.getRule("bigArm").ast.getNodesWithType(ANTLRParser.OPTIONAL).get(0);
		GrammarAST plusAst = hugeM.g.getRule("bigArm").ast.getNodesWithType(ANTLRParser.POSITIVE_CLOSURE).get(0);
		GrammarAST tokAst = hugeM.g.getRule("bigArm").ast.getNodesWithType(ANTLRParser.TOKEN_REF).get(0);
		OptionalBlock singleOpt = new OptionalBlock(hugeM.factory, optAst,
			Collections.singletonList(new CodeBlockForAlt(hugeM.factory)));
		PlusBlock singlePlus = new PlusBlock(hugeM.factory, plusAst,
			Collections.singletonList(new CodeBlockForAlt(hugeM.factory)));
		List<HugeRuleArmScanner.ArmCandidate> scanOut = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Arrays.<SrcOp>asList(singleOpt, singlePlus), hugeM.g, scanOut);
		assertTrue(scanOut.isEmpty());

		// Multi-alt OptionalBlock with a normal leading ActionText + inner outlineable switch inside huge arm (>14000 B)
		CodeBlockForAlt innerBigArm = new CodeBlockForAlt(hugeM.factory);
		for (int i = 0; i < 40; i++) {
			innerBigArm.addOp(new MatchToken(hugeM.factory, tokAst));
		}
		AltBlock innerSwitch = new AltBlock(hugeM.factory, optAst,
			Arrays.asList(innerBigArm, new CodeBlockForAlt(hugeM.factory)));
		CodeBlockForAlt hugeOuterArm = new CodeBlockForAlt(hugeM.factory);
		for (int i = 0; i < 1600; i++) {
			hugeOuterArm.addOp(new MatchToken(hugeM.factory, tokAst));
		}
		hugeOuterArm.addOp(innerSwitch);
		CodeBlockForAlt textLeadArm = new CodeBlockForAlt(hugeM.factory);
		Action txtAct = new Action(hugeM.factory, (org.antlr.v4.tool.ast.ActionAST) null);
		txtAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "int k = 0;"));
		textLeadArm.addOp(txtAct);
		OptionalBlock multiOptDirect = new OptionalBlock(hugeM.factory, optAst,
			Arrays.asList(hugeOuterArm, textLeadArm));
		List<HugeRuleArmScanner.ArmCandidate> multiScanOut = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(multiOptDirect), hugeM.g, multiScanOut);
		assertFalse("Huge arm with nested outlineable switch must collect inner candidate (L114, L146, L179)",
			multiScanOut.isEmpty());
	}
}
