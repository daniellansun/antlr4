/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link RuleBytecodeEstimator} and
 * {@link JavaFastPathPerfLint} guard branches.
 */
public class TestRuleBytecodeEstimator {

	@Test
	public void testEstimateBoundsAndMonotonicity() {
		Tool tool = new Tool();
		String text =
			"grammar EstTest;\n" +
			"@members { boolean p() { return true; } }\n" +
			"small : ID ;\n" +
			"medium : (ID | INT) { int x = 1; } ({p()}? 'a' | 'b') small ;\n" +
			"setRule : ('a' | 'b' | 'c' | 'd') ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		g.fileName = "EstTest.g4";
		tool.process(g, false);

		int smallEst = RuleBytecodeEstimator.estimate(g, g.getRule("small").index);
		int mediumEst = RuleBytecodeEstimator.estimate(g, g.getRule("medium").index);
		int setEst = RuleBytecodeEstimator.estimate(g, g.getRule("setRule").index);

		assertTrue("small rule estimate must exceed BASE_COST", smallEst > RuleBytecodeEstimator.BASE_COST);
		assertTrue("medium rule must exceed small rule (" + mediumEst + " vs " + smallEst + ")",
			mediumEst > smallEst);
		assertTrue("set rule estimate must exceed BASE_COST", setEst > RuleBytecodeEstimator.BASE_COST);
		assertEquals(0, RuleBytecodeEstimator.estimate(g, -1));
		assertEquals(0, RuleBytecodeEstimator.estimate(g, 999));

		// Null ATN guard
		g.atn = null;
		assertEquals(0, RuleBytecodeEstimator.estimate(g, 0));
		assertTrue(JavaFastPathPerfLint.analyze(null).isEmpty());
		assertTrue(JavaFastPathPerfLint.analyze(g).isEmpty());
	}

	@Test
	public void testJavaFastPathPerfLintSkipsLexerGrammar() {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString("lexer grammar L; A : 'a' ;");
		Grammar lg = tool.createGrammar(root);
		assertTrue(lg instanceof LexerGrammar);
		tool.process(lg, false);
		assertTrue(JavaFastPathPerfLint.analyze(lg).isEmpty());
	}

	@Test
	public void testEstimateRuleFunctionAndOpEdgeBranches() {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		String text =
			"grammar EstEdges;\n" +
			"start : (A B | B A) (A B | B A)? C ;\n" +
			"A:'a'; B:'b'; C:'c';\n";
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		g.fileName = "EstEdges.g4";
		tool.process(g, false);

		// estimate(Grammar, int) with null ATN state & 1-transition DecisionState (L 73, 77)
		int origSize = g.atn.states.size();
		BasicBlockStartState oneTrans = new BasicBlockStartState();
		oneTrans.ruleIndex = 0;
		oneTrans.decision = 0;
		oneTrans.addTransition(new EpsilonTransition(new BasicState()));
		g.atn.states.add(null);
		g.atn.states.add(oneTrans);
		try {
			assertTrue(RuleBytecodeEstimator.estimate(g, 0) > RuleBytecodeEstimator.BASE_COST);
		}
		finally {
			while (g.atn.states.size() > origSize) {
				g.atn.states.remove(g.atn.states.size() - 1);
			}
		}

		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		RuleFunction rf = new RuleFunction(pf, g.getRule("start"));
		rf.exceptions = null; // L 107 false
		assertTrue(RuleBytecodeEstimator.estimate(rf, g) >= 48);

		// MatchToken with softKeywordText != null (L 146)
		GrammarAST tokAst = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		tokAst.atnState = g.atn.ruleToStartState[0];
		MatchToken softMt = new MatchToken(pf, tokAst);
		softMt.softKeywordText = "kw";
		softMt.labels = null; // L 314 labels == null
		assertEquals(11, RuleBytecodeEstimator.estimateOp(softMt, g));

		// CodeBlockForOuterMostAlt: mergedOuterAlt1, directInit, deferredRule+fusedDeferredSwap, deferredRule+!fused, plain (L 194)
		org.antlr.v4.tool.Alternative firstAlt = g.getRule("start").alt[1];
		CodeBlockForOuterMostAlt oMerged = new CodeBlockForOuterMostAlt(pf, firstAlt);
		oMerged.mergedOuterAlt1 = true;
		assertEquals(0, RuleBytecodeEstimator.estimateOp(oMerged, g));
		CodeBlockForOuterMostAlt oDirect = new CodeBlockForOuterMostAlt(pf, firstAlt);
		oDirect.directInit = true;
		assertEquals(0, RuleBytecodeEstimator.estimateOp(oDirect, g));
		CodeBlockForOuterMostAlt oDefFused = new CodeBlockForOuterMostAlt(pf, firstAlt);
		oDefFused.deferredRule = rf;
		oDefFused.fusedDeferredSwap = true;
		assertEquals(24, RuleBytecodeEstimator.estimateOp(oDefFused, g));
		CodeBlockForOuterMostAlt oDefPlain = new CodeBlockForOuterMostAlt(pf, firstAlt);
		oDefPlain.deferredRule = rf;
		assertEquals(34, RuleBytecodeEstimator.estimateOp(oDefPlain, g));

		// AltBlock: compactTwoAlt, null alts, deferredRule, deferredLeftRecRule (L 239-240)
		GrammarAST blkAst = (GrammarAST) ((GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.ALT))
			.getFirstDescendantWithType(ANTLRParser.BLOCK);
		AltBlock abNull = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		abNull.alts = null;
		abNull.deferredRule = rf;
		assertTrue(RuleBytecodeEstimator.estimateOp(abNull, g) >= 62);
		AltBlock abLr = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		abLr.compactTwoAlt = true;
		abLr.deferredLeftRecRule = rf;
		assertTrue(RuleBytecodeEstimator.estimateOp(abLr, g) >= 58);

		// LL1AltBlock / LL1OptionalBlock: label != null, altTests non-empty + deferredRule, altLook == null,
		// null g / negative decision / out-of-range decision / empty/null sets (L 248-286, 329)
		LL1AltBlock ll1 = new LL1AltBlock(pf, blkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		ll1.label = new TokenDecl(pf, "lbl");
		ll1.altLook = null; // L 268 false
		ll1.alts = null; // L 258 null alts
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1, null) > 0); // g == null at L 273
		ll1.alts = Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf));
		ll1.decision = -1; // L 273 decision < 0
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 0);
		ll1.decision = 999; // L 329 decision >= all.size()
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 0);

		// Sets with null & nil IntervalSets -> min > max at L 279, 286
		List<IntervalSet[]> origLook = g.decisionLOOK;
		try {
			g.decisionLOOK = null; // L 329 all == null
			ll1.decision = 0;
			assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 0);

			g.decisionLOOK = Collections.singletonList(new IntervalSet[] { null, new IntervalSet() });
			assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 0);
		}
		finally {
			g.decisionLOOK = origLook;
		}

		// altTests non-empty on LL1AltBlock (with deferredRule & without) and LL1OptionalBlock (L 250, 255)
		TestSetInline tsi = new TestSetInline(pf, blkAst, IntervalSet.of(1), 64);
		ll1.altTests = Collections.singletonList(tsi);
		ll1.deferredRule = rf;
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 30);
		ll1.deferredRule = null;
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1, g) > 10);

		GrammarAST optAst = (GrammarAST) g.getRule("start").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		LL1OptionalBlock ll1Opt = new LL1OptionalBlock(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		ll1Opt.altTests = Collections.singletonList(tsi);
		assertTrue(RuleBytecodeEstimator.estimateOp(ll1Opt, g) > 0);

		// Action with null chunks, empty chunks, ActionText(null), and non-ActionText chunk (L 298, 306)
		Action aNull = new Action(pf, (ActionAST) null);
		aNull.chunks = null;
		assertEquals(0, RuleBytecodeEstimator.estimateOp(aNull, g));
		Action aEmpty = new Action(pf, (ActionAST) null);
		aEmpty.chunks = Collections.<ActionChunk>emptyList();
		assertEquals(0, RuleBytecodeEstimator.estimateOp(aEmpty, g));
		Action aMixed = new Action(pf, (ActionAST) null);
		aMixed.chunks = Arrays.<ActionChunk>asList(new ActionText(null, null), new LocalRef(null, "k"));
		assertTrue(RuleBytecodeEstimator.estimateOp(aMixed, g) >= 14);

		// JavaFastPathPerfLint: non-DecisionState top-level block under raw _ctx pred (L 305) & LeftRecursiveRule without star (L 323)
		Grammar gLint = tool.createGrammar(tool.parseGrammarFromString(
			"grammar LintEdges;\n" +
			"singleLbl : A B #OnlyOne ;\n" +
			"rawPred : {_ctx != null}? A | B ;\n" +
			"e : e '+' e | A ;\n" +
			"A:'a'; B:'b';\n"));
		tool.process(gLint, false);
		assertNotNull(JavaFastPathPerfLint.analyze(gLint));
		// Remove StarLoopEntryState temporarily to hit findPrecedenceStar returning null (L 323)
		int lrIdx = gLint.getRule("e").index;
		java.util.List<org.antlr.v4.runtime.atn.ATNState> savedStates =
			new java.util.ArrayList<org.antlr.v4.runtime.atn.ATNState>(gLint.atn.states);
		try {
			for (int i = 0; i < gLint.atn.states.size(); i++) {
				org.antlr.v4.runtime.atn.ATNState st = gLint.atn.states.get(i);
				if (st instanceof org.antlr.v4.runtime.atn.StarLoopEntryState && st.ruleIndex == lrIdx) {
					gLint.atn.states.set(i, new BasicState());
				}
			}
			assertNotNull(JavaFastPathPerfLint.analyze(gLint));
		}
		finally {
			gLint.atn.states.clear();
			gLint.atn.states.addAll(savedStates);
		}
	}

	@Test
	public void testHugeRuleOutlinerArmScannerCompactSwitchAndEstimatorEdgeBranches() throws Exception {
		Tool tool = new Tool();
		CodegenTestSupport.installQuietListener(tool, new java.util.ArrayList<org.antlr.v4.tool.ANTLRMessage>(), null);
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(
			"grammar HugeEdge;\n" +
			"start : a=A | B | C | D | E ;\n" +
			"sub[int x] : A ;\n" +
			"optSingle : A? ;\n" +
			"starSingle : A* ;\n" +
			"plusSingle : A+ ;\n" +
			"starMulti : (A B | A C)* ;\n" +
			"plusMulti : (A B | A C)+ ;\n" +
			"optMulti : (A B | A C)? ;\n" +
			"notSetR : ~A ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f'; G:'g'; H:'h'; I:'i'; J:'j';\n"));
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = CodegenTestSupport.createController(gen, false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		ParserFile pfModel = (ParserFile) ctrl.buildParserOutputModel(false);
		RuleFunction rf = pfModel.parser.funcs.get(0);
		ctrl.currentRule.push(rf);
		try {
			GrammarAST blkAst = (GrammarAST) g.getRule("start").ast.getFirstChildWithType(ANTLRParser.BLOCK);
			GrammarAST optAst = (GrammarAST) g.getRule("optSingle").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
			GrammarAST starAst = (GrammarAST) g.getRule("starSingle").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
			GrammarAST plusAst = (GrammarAST) g.getRule("plusSingle").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
			GrammarAST starMAst = (GrammarAST) g.getRule("starMulti").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
			GrammarAST plusMAst = (GrammarAST) g.getRule("plusMulti").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
			GrammarAST optMAst = (GrammarAST) g.getRule("optMulti").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
			GrammarAST notAst = (GrammarAST) g.getRule("notSetR").ast.getFirstDescendantWithType(ANTLRParser.SET);
			GrammarAST tokAst = (GrammarAST) g.getRule("optSingle").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

			// 1. RuleBytecodeEstimator remaining branches: ArgAction, MatchToken(softKeyword/EOF/verified), LL1AltBlock(empty altTests, defaultArmTest)
			ArgAction argAct = new ArgAction(pf, new ActionAST(new org.antlr.runtime.CommonToken(ANTLRParser.ARG_ACTION, "1+2")), "int");
			argAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "1+2"));
			assertTrue(RuleBytecodeEstimator.estimateOp(argAct, g) >= 14);
			MatchToken mtSoft = new MatchToken(pf, tokAst);
			CodegenTestSupport.setField(mtSoft, "softKeywordText", "\"kw\"");
			assertTrue(RuleBytecodeEstimator.estimateOp(mtSoft, g) > 0);
			MatchToken mtEof = new MatchToken(pf, tokAst);
			CodegenTestSupport.setField(mtEof, "isEOF", Boolean.TRUE);
			assertTrue(RuleBytecodeEstimator.estimateOp(mtEof, g) > 0);
			MatchToken mtVer = new MatchToken(pf, tokAst);
			mtVer.verifiedLL1 = true;
			assertTrue(RuleBytecodeEstimator.estimateOp(mtVer, g) > 0);

			TestSetInline tsi = new TestSetInline(pf, blkAst, IntervalSet.of(1, 5), 64);
			LL1AltBlock estLl1 = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			estLl1.altTests = Collections.emptyList();
			estLl1.defaultArmTest = tsi;
			estLl1.defaultArmAlt = new CodeBlockForAlt(pf);
			assertTrue(RuleBytecodeEstimator.estimateOp(estLl1, g) > 0);

			// 2. HugeRuleOutliner: null/empty guards + singleton TestSetInline group.size() < 2 (L113!)
			HugeRuleOutliner.optimize(null, pf, g);
			HugeRuleOutliner.optimize(rf, pf, null);
			RuleFunction emptyRf = new RuleFunction(pf, g.getRule("start"));
			emptyRf.code = null;
			HugeRuleOutliner.optimize(emptyRf, pf, g);
			emptyRf.code = Collections.emptyList();
			HugeRuleOutliner.optimize(emptyRf, pf, g);

			// Build a huge RuleFunction (> APPROACHING_LIMIT) with ONE unique multi-word TestSetInline -> hits L112-113!
			// Also include MatchNotSet, MatchSet(verified), LL1Optional/Star/PlusBlockSingleAlt (singleTok & non-TestSetInline),
			// and TestSetInline with helperName != null and compactBitmaskTests = false.
			RuleFunction hugeRf = new RuleFunction(pf, g.getRule("start"));
			java.util.List<SrcOp> hugeOps = new java.util.ArrayList<SrcOp>();
			// Unique 3-word TestSetInline (termCount == 3 >= MIN_DEDUP_TERMS, appears only ONCE -> group.size() < 2 -> continue at L113!)
			IntervalSet twoWords = IntervalSet.of(1, 3);
			twoWords.add(70, 72);
			twoWords.add(140, 142);
			TestSetInline uniqTsi = new TestSetInline(pf, blkAst, twoWords, 64);
			CodegenTestSupport.setField(uniqTsi, "compactBitmaskTests", Boolean.FALSE);
			MatchNotSet mns = new MatchNotSet(pf, notAst);
			mns.expr = uniqTsi;
			hugeOps.add(mns);
			TestSetInline alreadyHelped = new TestSetInline(pf, blkAst, twoWords, 64);
			alreadyHelped.helperName = "_pre";
			LL1AltBlock hugeChoice = new LL1AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			hugeChoice.altTests = Arrays.asList(null, alreadyHelped);
			hugeOps.add(hugeChoice);
			LL1OptionalBlockSingleAlt optNoTsi = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			optNoTsi.expr = new CaptureNextTokenType(pf, "_la");
			LL1StarBlockSingleAlt starNoTsi = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			starNoTsi.loopExpr = new CaptureNextTokenType(pf, "_la");
			LL1PlusBlockSingleAlt plusNoTsi = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			plusNoTsi.loopExpr = new CaptureNextTokenType(pf, "_la");
			java.util.Map<String, List<TestSetInline>> testGroups = new java.util.LinkedHashMap<String, List<TestSetInline>>();
			CodegenTestSupport.invokeStatic(HugeRuleOutliner.class, "collectTestSets",
				new Class<?>[]{List.class, java.util.Map.class},
				Arrays.<SrcOp>asList(optNoTsi, starNoTsi, plusNoTsi), testGroups);
			assertTrue(testGroups.isEmpty());
			// Pad bytecode estimate past APPROACHING_LIMIT (6500) using simple MatchTokens so deduplicateTestSets runs!
			for (int i = 0; i < 800; i++) {
				hugeOps.add(new MatchToken(pf, tokAst));
			}
			hugeRf.code = hugeOps;
			HugeRuleOutliner.optimize(hugeRf, pf, g);
			assertNull("Singleton TestSetInline must not create an InSetHelper", hugeRf.outlinedInSetHelpers);

			// 3. HugeRuleArmScanner deep branch matrix: isSwitchChoice, inspectSwitchArm, isSyntheticLeftRecAction, scanSafeToOutline, scanChoiceSafe
			HugeRuleArmScanner.ScanInfo info = new HugeRuleArmScanner.ScanInfo();
			java.util.List<HugeRuleArmScanner.ArmCandidate> cands = new java.util.ArrayList<HugeRuleArmScanner.ArmCandidate>();
			CodeBlockForAlt armWithLocals = new CodeBlockForAlt(pf);
			armWithLocals.addOp(new MatchToken(pf, tokAst));
			armWithLocals.addLocalDecl(new TokenDecl(pf, "loc1"));
			CodeBlockForAlt armWithPre = new CodeBlockForAlt(pf);
			armWithPre.addOp(new MatchToken(pf, tokAst));
			armWithPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
			CodeBlockForAlt armUnsafes = new CodeBlockForAlt(pf);
			Action multiChunkAct = new Action(pf, (ActionAST) null);
			multiChunkAct.chunks = Arrays.<ActionChunk>asList(new ActionText(null, "a"), new ActionText(null, "b"));
			Action tmplAct = new Action(pf, (ActionAST) null);
			tmplAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, new org.stringtemplate.v4.ST("x")));
			InvokeRule invWithArgs = new InvokeRule(pf, CodegenTestSupport.ast(ANTLRParser.RULE_REF, "sub"), null);
			invWithArgs.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(null, "1"));
			TestSetInline badVarTsi = new TestSetInline(pf, blkAst, IntervalSet.of(1), 64);
			badVarTsi.varName = "_other";
			LL1OptionalBlockSingleAlt optBadVar = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			optBadVar.expr = badVarTsi;
			LL1StarBlockSingleAlt starBadVar = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			starBadVar.loopExpr = badVarTsi;
			LL1PlusBlockSingleAlt plusBadVar = new LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			plusBadVar.loopExpr = badVarTsi;
			StarBlock starPrec = new StarBlock(pf, starMAst, Arrays.asList(armWithLocals, armWithPre));
			starPrec.directPrecSwitch = new StarBlock.DirectPrecSwitch(0, 1, 1, 0, Collections.<StarBlock.PrecCase>emptyList());
			PlusBlock plusMulti = new PlusBlock(pf, plusMAst, Arrays.asList(armWithLocals, armWithPre));
			OptionalBlock optMulti = new OptionalBlock(pf, optMAst, Arrays.asList(armWithLocals, armWithPre));
			AltBlock lblChoice = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			lblChoice.label = new TokenDecl(pf, "cLbl");
			lblChoice.label.isLocal = true;
			armUnsafes.addOp(tmplAct);
			armUnsafes.addOp(multiChunkAct);
			armUnsafes.addOp(argAct);
			armUnsafes.addOp(invWithArgs);
			armUnsafes.addOp(optBadVar);
			armUnsafes.addOp(starBadVar);
			armUnsafes.addOp(plusBadVar);
			armUnsafes.addOp(lblChoice);
			armUnsafes.addOp(plusMulti);
			armUnsafes.addOp(optMulti);
			armUnsafes.addOp(starPrec);
			HugeRuleArmScanner.collectCandidates(Arrays.<SrcOp>asList(starPrec, plusMulti, optMulti, armUnsafes), g, cands);
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(argAct), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(invWithArgs), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(optBadVar), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(starBadVar), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(plusBadVar), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(lblChoice), info)).booleanValue());
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{java.util.List.class, HugeRuleArmScanner.ScanInfo.class},
				Collections.<SrcOp>singletonList(armWithLocals), info)).booleanValue());
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "requireLaVar",
				new Class<?>[]{TestSetInline.class, HugeRuleArmScanner.ScanInfo.class}, null, info)).booleanValue());
			PlusBlock safePlus = new PlusBlock(pf, plusMAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanChoiceSafe",
				new Class<?>[]{Choice.class, HugeRuleArmScanner.ScanInfo.class}, safePlus, info)).booleanValue());

			// Extra HugeRuleArmScanner branch sweep: isSwitchChoice(Plus/Opt 1 alt & null alts, LL1 empty altTests),
			// isSyntheticLeftRecAction(null chunks, ActionTemplate), scanSafeToOutline(empty argExprs, non-local choice label,
			// single-token opt/star, non-TestSetInline opt/star/plus, empty labels), buildReservedNames(null tokenMap)
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "isSwitchChoice",
				new Class<?>[]{Choice.class}, safePlus)).booleanValue());
			PlusBlock nullAltsPlus = new PlusBlock(pf, plusMAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			nullAltsPlus.alts = null;
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "isSwitchChoice",
				new Class<?>[]{Choice.class}, nullAltsPlus)).booleanValue());
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "isSwitchChoice",
				new Class<?>[]{Choice.class}, estLl1)).booleanValue());

			Action nullChunksAct = new Action(pf, (ActionAST) null);
			nullChunksAct.chunks = null;
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "isSyntheticLeftRecAction",
				new Class<?>[]{SrcOp.class}, nullChunksAct)).booleanValue());
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "isSyntheticLeftRecAction",
				new Class<?>[]{SrcOp.class}, tmplAct)).booleanValue());

			InvokeRule invEmptyArgs = new InvokeRule(pf, CodegenTestSupport.ast(ANTLRParser.RULE_REF, "sub"), null);
			invEmptyArgs.argExprsChunks = Collections.emptyList();
			AltBlock nonLocLblChoice = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			nonLocLblChoice.label = new TokenDecl(pf, "ctxFieldLbl");
			nonLocLblChoice.label.isLocal = false;
			CodeBlockForAlt emptyLocBlk = new CodeBlockForAlt(pf);
			emptyLocBlk.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<org.antlr.v4.codegen.model.decl.Decl>();
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{List.class, HugeRuleArmScanner.ScanInfo.class},
				Arrays.<SrcOp>asList(invEmptyArgs, nonLocLblChoice, emptyLocBlk, optNoTsi, starNoTsi, plusNoTsi), info)).booleanValue());

			// Single-token LL1OptionalBlockSingleAlt, LL1StarBlockSingleAlt, & StarBlock skip lookahead checks
			CodeBlockForAlt stAlt = new CodeBlockForAlt(pf);
			MatchToken stMt = new MatchToken(pf, tokAst);
			stAlt.addOp(stMt);
			LL1OptionalBlockSingleAlt singleOpt = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(stAlt));
			CodegenTestSupport.setField(singleOpt, "singleTokenCandidate", stMt);
			singleOpt.preamble = null;
			LL1StarBlockSingleAlt singleLl1Star = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(stAlt));
			CodegenTestSupport.setField(singleLl1Star, "singleTokenCandidate", stMt);
			singleLl1Star.preamble = null;
			singleLl1Star.iteration = null;
			StarBlock singleStar = new StarBlock(pf, starMAst, Collections.singletonList(stAlt));
			CodegenTestSupport.setField(singleStar, "candidateSingleTokenMatch", stMt);
			singleStar.preamble = null;
			singleStar.iteration = null;
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "scanSafeToOutline",
				new Class<?>[]{List.class, HugeRuleArmScanner.ScanInfo.class},
				Arrays.<SrcOp>asList(singleOpt, singleLl1Star, singleStar), info)).booleanValue());

			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(HugeRuleArmScanner.class, "hasLocalLabel",
				new Class<?>[]{java.util.Collection.class}, Collections.emptyList())).booleanValue());
			java.util.Map<String, Integer> origTokMap = g.tokenNameToTypeMap;
			try {
				CodegenTestSupport.setField(g, "tokenNameToTypeMap", null);
				assertFalse(HugeRuleArmScanner.buildReservedNames(g).isEmpty());
			}
			finally {
				CodegenTestSupport.setField(g, "tokenNameToTypeMap", origTokMap);
			}

			// 4. CompactSwitchOptimizer edge branches: null/empty guards, walkOps on defaultArmAlt & null alts,
			//    tryExtractGiantArm with extractedAlt having locals & estimateTestSetInline(null bitsets)
			CompactSwitchOptimizer.optimize(null, pf, g);
			CompactSwitchOptimizer.optimize(emptyRf, pf, g);
			CompactSwitchOptimizer.optimize(rf, pf, null);
			AltBlock nullAltsChoice = new AltBlock(pf, blkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
			nullAltsChoice.alts = null;
			RuleFunction csoRf = new RuleFunction(pf, g.getRule("start"));
			csoRf.code = Arrays.<SrcOp>asList(nullAltsChoice, estLl1);
			CompactSwitchOptimizer.optimize(csoRf, pf, g);
			TestSetInline nullBsTsi = new TestSetInline(pf, blkAst, IntervalSet.of(1), 64);
			nullBsTsi.bitsets = null;
			assertEquals(0, CompactSwitchOptimizer.estimateTestSetInline(nullBsTsi));
		}
		finally {
			ctrl.currentRule.pop();
		}
	}
}
