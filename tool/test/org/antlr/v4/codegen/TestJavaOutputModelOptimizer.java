/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Package-scoped unit tests for {@link JavaOutputModelOptimizer} defensive
 * guards, choice/loop fusion helpers, deferred entry classification, verified
 * LL(1) consume marking, and compact-block eligibility checks.
 */
public class TestJavaOutputModelOptimizer {

	private static final class Fixture {
		final Grammar g;
		final OutputModelController controller;
		final ParserFactory factory;
		final JavaOutputModelOptimizer opt;
		final RuleFunction sFunc;
		final RuleFunction llStarFunc;
		final RuleFunction singleFunc;
		final LL1AltBlock realLl1;
		final AltBlock realAltBlk;
		final CodeBlockForOuterMostAlt realSingleOuter;
		final LL1OptionalBlockSingleAlt realOptSingle;
		final LL1StarBlockSingleAlt realStarSingle;
		final MatchSet realMatchSet;
		final MatchToken realMatchToken;
		final SemPred realSemPred;
		final CaptureNextTokenType laCap;
		final Rule sRule;
		final Rule singleRule;
		final Action tplAct;

		Fixture() throws Exception {
			this.g = buildGrammar(
				"grammar OptEdge;\ns : A # SA | B # SB ;\nllStar : A B # LA | A C # LB ;\nsingle : A ;\n" +
				"optSingle : (A B)? ;\nstarSingle : (A B)* ;\nsetRule : (A | B) ;\npredRule : {true}? A ;\nA:'a'; B:'b'; C:'c';",
				false, false, false);
			this.controller = createController(new CodeGenerator(g), false);
			this.factory = (ParserFactory) controller.delegate;
			ParserFile pf = (ParserFile) controller.buildParserOutputModel(false);
			this.opt = (JavaOutputModelOptimizer) getField(controller, "optimizer");

			Map<String, RuleFunction> byName = new LinkedHashMap<String, RuleFunction>();
			for (RuleFunction rf : pf.parser.funcs) byName.put(rf.name, rf);
			this.sFunc = byName.get("s");
			this.llStarFunc = byName.get("llStar");
			this.singleFunc = byName.get("single");
			this.realLl1 = (LL1AltBlock) sFunc.code.get(0);
			this.realAltBlk = (AltBlock) llStarFunc.code.get(0);
			this.realSingleOuter = (CodeBlockForOuterMostAlt) singleFunc.code.get(0);
			this.realOptSingle = (LL1OptionalBlockSingleAlt) ((CodeBlockForAlt) byName.get("optSingle").code.get(0)).ops.get(0);
			this.realStarSingle = (LL1StarBlockSingleAlt) ((CodeBlockForAlt) byName.get("starSingle").code.get(0)).ops.get(0);
			this.realMatchSet = (MatchSet) ((CodeBlockForAlt) byName.get("setRule").code.get(0)).ops.get(0);
			this.realMatchToken = (MatchToken) realSingleOuter.ops.get(0);
			this.realSemPred = (SemPred) ((CodeBlockForAlt) byName.get("predRule").code.get(0)).ops.get(0);
			this.laCap = new CaptureNextTokenType(factory, "_la");
			this.sRule = g.getRule("s");
			this.singleRule = g.getRule("single");
			this.tplAct = new Action(factory, new StructDecl(factory, sRule), (ST) null);
			this.tplAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, new ST("x")));
			controller.pushCurrentRule(sFunc);
			controller.setCurrentBlock(realSingleOuter);
		}
	}

	@Test
	public void testChoiceLoopFusedLaDeferredSwapAndRawCtxPredicates() throws Exception {
		Fixture f = new Fixture();
		Choice nullFacChoice = new Choice(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { };
		setField(nullFacChoice, "factory", null);
		assertNull(nullFacChoice.getFusedSyncLaVar());
		Choice cProbe = new Choice(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { };
		for (List<SrcOp> pre : Arrays.<List<SrcOp>>asList(null, Collections.<SrcOp>emptyList(),
			Arrays.<SrcOp>asList(f.laCap, f.laCap), Collections.<SrcOp>singletonList(f.realMatchToken))) {
			cProbe.preamble = pre;
			assertNull(cProbe.getFusedSyncLaVar());
		}

		LL1StarBlockSingleAlt loopNullFac = new LL1StarBlockSingleAlt(f.factory, f.realStarSingle.ast, f.realStarSingle.alts);
		setField(loopNullFac, "factory", null);
		assertNull(loopNullFac.getFusedIterSyncLaVar());
		LL1StarBlockSingleAlt loopProbe = new LL1StarBlockSingleAlt(f.factory, f.realStarSingle.ast, f.realStarSingle.alts);
		for (List<SrcOp> it : Arrays.<List<SrcOp>>asList(null, Collections.<SrcOp>emptyList(),
			Arrays.<SrcOp>asList(f.laCap, f.laCap), Collections.<SrcOp>singletonList(f.realMatchToken))) {
			loopProbe.iteration = it;
			assertNull(loopProbe.getFusedIterSyncLaVar());
		}

		CodeBlockForOuterMostAlt nullKind = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
		nullKind.entryKind = null;
		assertEquals(OuterAltEntryKind.STANDARD.getTemplateName(), nullKind.getEntryTemplate());

		StructDecl sd = new StructDecl(f.factory, f.sRule);
		sd.attrs = null;
		sd.extensionMembers = null;
		assertTrue((Boolean) invoke(f.opt, "canFuseDeferredSwap", new Class<?>[]{StructDecl.class}, sd));
		sd.extensionMembers = new ArrayList<OutputModelObject>();
		assertTrue((Boolean) invoke(f.opt, "canFuseDeferredSwap", new Class<?>[]{StructDecl.class}, sd));
		sd.addExtensionMember(new OutputModelObject() { });
		assertFalse((Boolean) invoke(f.opt, "canFuseDeferredSwap", new Class<?>[]{StructDecl.class}, sd));
		sd.extensionMembers = null;
		sd.attrs = new OrderedHashSet<Decl>();
		sd.attrs.add(new Decl(f.factory, "x"));
		assertFalse((Boolean) invoke(f.opt, "canFuseDeferredSwap", new Class<?>[]{StructDecl.class}, sd));

		Grammar gNP = new Grammar("grammar NP; r : A ; A:'a';");
		gNP.sempreds.put(null, 0);
		OutputModelController ctrlNP = createController(new CodeGenerator(gNP), false);
		JavaOutputModelOptimizer optNP = (JavaOutputModelOptimizer) getField(ctrlNP, "optimizer");
		assertFalse(optNP.hasGrammarRawCtxPredicates());
		setField(optNP, "grammarHasRawCtxPredicates", null);
		gNP.sempreds = null;
		assertFalse(optNP.hasGrammarRawCtxPredicates());
		JavaOutputModelOptimizer optNullG = (JavaOutputModelOptimizer) getField(
			new OutputModelController((ParserFactory) ctrlNP.delegate) {
				@Override public Grammar getGrammar() { return null; }
			}, "optimizer");
		assertFalse(optNullG.hasGrammarRawCtxPredicates());

		Grammar g2 = buildGrammar("grammar OptSwap2; s : A ; A:'a';");
		assertNotNull(invoke(f.opt, "getLl1Analyzer", new Class<?>[]{ATN.class}, f.g.atn));
		assertNotNull(invoke(f.opt, "getLl1Analyzer", new Class<?>[]{ATN.class}, g2.atn));
		assertFalse((Boolean) invokeStatic(JavaOutputModelOptimizer.class, "nextOpSetsStateImmediately",
			new Class<?>[]{List.class, int.class}, Arrays.<SrcOp>asList(new CaptureNextToken(f.factory, "x"), null), 0));
		assertTrue((Boolean) invokeStatic(JavaOutputModelOptimizer.class, "nextOpSetsStateImmediately",
			new Class<?>[]{List.class, int.class},
			Arrays.<SrcOp>asList(new CaptureNextToken(f.factory, "x"), null, f.realMatchToken), 0));
	}

	@Test
	public void testOptimizeNormalRuleEntryAndLabeledAltDefensiveGuards() throws Exception {
		Fixture f = new Fixture();
		RuleFunction rf = new RuleFunction(f.factory, f.singleRule);
		rf.namedActions = null;
		rf.code = null;
		f.opt.optimizeNormalRuleEntry(f.singleRule, rf);
		assertTrue(rf.compactRuleEntry && !rf.compactSingleAltEntry);
		rf.code = Arrays.<SrcOp>asList(f.realSingleOuter, f.realSingleOuter);
		f.opt.optimizeNormalRuleEntry(f.singleRule, rf);
		assertFalse(rf.compactSingleAltEntry);
		RuleFunction emptyMapRf = new RuleFunction(f.factory, f.sRule);
		emptyMapRf.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>();
		f.opt.optimizeNormalRuleEntry(f.sRule, emptyMapRf);
		assertFalse(emptyMapRf.compactSingleAltEntry);

		for (int flag = 0; flag < 6; flag++) {
			RuleFunction rf2 = new RuleFunction(f.factory, f.singleRule);
			rf2.namedActions = Collections.emptyMap();
			CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
			oa.altLabel = null;
			if (flag == 0) oa.alt = null;
			else if (flag == 1) oa.alt = new Alternative(f.singleRule, 2);
			else if (flag == 2) oa.deferredRule = rf2;
			else if (flag == 3) oa.deferredAltBlock = true;
			else if (flag == 4) oa.deferredLeftRec = true;
			else oa.directInit = true;
			rf2.code = Collections.<SrcOp>singletonList(oa);
			f.opt.optimizeNormalRuleEntry(f.singleRule, rf2);
			assertFalse(rf2.compactSingleAltEntry || oa.mergedOuterAlt1);
		}

		// Missing baseContext, transitive baseContext, RuleFunction subclass, null/empty altLabelCtxs, non-AltBlock rootOp
		Rule badBase = new Rule(f.g, "badBase", (RuleAST) f.sRule.ast.dupTree(), 1);
		badBase.ast.setOption("baseContext", ast(ANTLRParser.ID, "noSuchRule"));
		RuleFunction rfBadBase = new RuleFunction(f.factory, badBase);
		rfBadBase.code = Collections.<SrcOp>singletonList(f.realSingleOuter);
		f.opt.optimizeNormalRuleEntry(badBase, rfBadBase);
		assertNull(rfBadBase.directAltLabel);

		Grammar gTrans = new Grammar(
			"grammar Trans; a options { baseContext = b; } : A # A1 | B # B1 ; " +
			"b : A # A1 | B # B1 ; c : A # C1 | B # C2 ; A:'a'; B:'b';");
		gTrans.getRule("b").ast.setOption("baseContext", ast(ANTLRParser.ID, "c"));
		JavaOutputModelOptimizer optTrans =
			(JavaOutputModelOptimizer) getField(createController(new CodeGenerator(gTrans), false), "optimizer");
		RuleFunction rfTrans = new RuleFunction(f.factory, f.sRule);
		rfTrans.code = Collections.<SrcOp>singletonList(f.realSingleOuter);
		optTrans.optimizeNormalRuleEntry(gTrans.getRule("a"), rfTrans);
		assertNull(rfTrans.directAltLabel);

		RuleFunction rfSub = new RuleFunction(f.factory, f.sRule) { };
		rfSub.code = Collections.<SrcOp>singletonList(f.realSingleOuter);
		f.opt.optimizeNormalRuleEntry(f.sRule, rfSub);
		assertFalse(rfSub.compactRuleEntry || rfSub.directAltLabel != null);
		RuleFunction rfNullAlt = new RuleFunction(f.factory, f.singleRule);
		rfNullAlt.code = Collections.<SrcOp>singletonList(f.realSingleOuter);
		rfNullAlt.altLabelCtxs = null;
		f.opt.optimizeNormalRuleEntry(f.singleRule, rfNullAlt);
		assertNull(rfNullAlt.directAltLabel);
		rfNullAlt.altLabelCtxs = Collections.emptyMap();
		f.opt.optimizeNormalRuleEntry(f.singleRule, rfNullAlt);
		assertNull(rfNullAlt.directAltLabel);

		RuleFunction rfMiss = new RuleFunction(f.factory, f.sRule);
		rfMiss.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>(f.sFunc.altLabelCtxs);
		CodeBlockForOuterMostAlt oaBadLbl = new CodeBlockForOuterMostAlt(f.factory, f.sRule.alt[1]);
		oaBadLbl.altLabel = null;
		rfMiss.code = Collections.<SrcOp>singletonList(oaBadLbl);
		f.opt.optimizeNormalRuleEntry(f.sRule, rfMiss);
		assertFalse(oaBadLbl.directInit || rfMiss.directAltLabel != null);
		oaBadLbl.altLabel = "NotPresent";
		f.opt.optimizeNormalRuleEntry(f.sRule, rfMiss);
		assertFalse(oaBadLbl.directInit || rfMiss.directAltLabel != null);
		rfMiss.code = Collections.<SrcOp>singletonList(f.realOptSingle);
		f.opt.optimizeNormalRuleEntry(f.sRule, rfMiss);
		assertNull(rfMiss.deferredLL1Block);
		assertNull(rfMiss.deferredAltBlock);

		Class<?>[] assignA = {CodeBlockForOuterMostAlt.class, boolean.class};
		for (boolean isLl1 : new boolean[]{true, false}) {
			Rule tRule = isLl1 ? f.sRule : f.g.getRule("llStar");
			RuleFunction srcF = isLl1 ? f.sFunc : f.llStarFunc;
			List<GrammarAST> savedEx = tRule.exceptions;
			try {
				tRule.exceptions = null;
				RuleFunction rfEx = new RuleFunction(f.factory, tRule);
				rfEx.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>(srcF.altLabelCtxs);
				Choice blk = isLl1 ? new LL1AltBlock(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>emptyList())
					: new AltBlock(f.factory, f.realAltBlk.ast, Collections.<CodeBlockForAlt>emptyList());
				rfEx.code = Collections.<SrcOp>singletonList(blk);
				blk.preamble = null;
				blk.alts = null;
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.alts = Collections.emptyList();
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.alts = Collections.singletonList(new CodeBlockForAlt(f.factory));
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.preamble = Collections.<SrcOp>singletonList(f.laCap);
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.preamble = new ArrayList<SrcOp>();
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.label = new Decl(f.factory, "lbl");
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				blk.label = null;
				CodeBlockForOuterMostAlt oaMiss = new CodeBlockForOuterMostAlt(f.factory, tRule.alt[1]);
				oaMiss.altLabel = "Missing";
				blk.alts = Collections.<CodeBlockForAlt>singletonList(oaMiss);
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				CodeBlockForOuterMostAlt oaUnlab = new CodeBlockForOuterMostAlt(f.factory, tRule.alt[1]);
				oaUnlab.altLabel = null;
				blk.alts = Collections.<CodeBlockForAlt>singletonList(oaUnlab);
				assertNotDeferred(f.opt, tRule, rfEx, blk);
				CodeBlockForOuterMostAlt oaLab = new CodeBlockForOuterMostAlt(f.factory, tRule.alt[1]);
				CodeBlockForOuterMostAlt oaUnlab2 = new CodeBlockForOuterMostAlt(f.factory, tRule.alt[2]);
				oaUnlab2.altLabel = null;
				blk.alts = Arrays.<CodeBlockForAlt>asList(oaLab, oaUnlab2);
				f.opt.optimizeNormalRuleEntry(tRule, rfEx);
				assertSame(blk, isLl1 ? rfEx.deferredLL1Block : rfEx.deferredAltBlock);
				assertFalse(oaUnlab2.fusedDeferredSwap);
				invokeStatic(JavaOutputModelOptimizer.class, "assignOuterAltEntryKind", assignA, oaUnlab2, true);
				assertEquals(isLl1 ? OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED : OuterAltEntryKind.DEFERRED_ALT_BASE,
					oaUnlab2.entryKind);
			}
			finally {
				tRule.exceptions = savedEx;
			}
		}
		CodeBlockForOuterMostAlt oaLr = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
		oaLr.deferredLeftRec = true;
		invokeStatic(JavaOutputModelOptimizer.class, "assignOuterAltEntryKind", assignA, oaLr, true);
		assertEquals(OuterAltEntryKind.DEFERRED_LEFT_REC, oaLr.entryKind);
	}

	@Test
	public void testOptimizeRuleBodyAndChoiceGuardBranches() throws Exception {
		Fixture f = new Fixture();
		RuleFunction rfBody = new RuleFunction(f.factory, f.singleRule);
		rfBody.code = null;
		f.opt.optimizeRuleBody(rfBody);
		assertFalse(rfBody.hasLookaheadBlock);
		rfBody.code = Collections.emptyList();
		f.opt.optimizeRuleBody(rfBody);
		assertFalse(rfBody.hasLookaheadBlock);
		JavaOutputModelOptimizer optNullG = (JavaOutputModelOptimizer) getField(
			new OutputModelController(f.factory) {
				@Override public Grammar getGrammar() { return null; }
			}, "optimizer");
		CodeBlockForOuterMostAlt freshOuter = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
		rfBody.code = Collections.<SrcOp>singletonList(freshOuter);
		optNullG.optimizeRuleBody(rfBody);
		assertEquals(OuterAltEntryKind.STANDARD, freshOuter.entryKind);

		Grammar gMut = buildGrammar("grammar GMut; s : A | B ; A:'a'; B:'b';");
		OutputModelController ctrlMut = createController(new CodeGenerator(gMut), false);
		JavaOutputModelOptimizer optMut = (JavaOutputModelOptimizer) getField(ctrlMut, "optimizer");
		RuleFunction rfMut = new RuleFunction((ParserFactory) ctrlMut.delegate, gMut.getRule("s"));
		MatchToken mutMt = new MatchToken(f.factory, f.realMatchToken.ast);
		rfMut.code = Collections.<SrcOp>singletonList(mutMt);
		List<IntervalSet[]> savedLook = gMut.decisionLOOK;
		gMut.decisionLOOK = null;
		assertBodyNotVerified(optMut, rfMut, mutMt);
		gMut.decisionLOOK = savedLook;
		ATN savedAtn = gMut.atn;
		gMut.atn = null;
		assertBodyNotVerified(optMut, rfMut, mutMt);
		gMut.atn = savedAtn;

		RuleFunction rfOps = new RuleFunction(f.factory, f.singleRule);
		AltBlock abG = new AltBlock(f.factory, f.realAltBlk.ast, null);
		rfOps.code = Collections.<SrcOp>singletonList(abG);
		abG.decision = -1;
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(abG.compactTwoAlt);
		abG.decision = f.realAltBlk.decision;
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(abG.compactTwoAlt);
		abG.alts = Arrays.<CodeBlockForAlt>asList(new CodeBlockForAlt(f.factory), null);
		abG.decision = f.g.decisionLOOK.size();
		abG.label = new Decl(f.factory, "x");
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(abG.compactTwoAlt);
		abG.label = null;
		abG.preamble = Collections.<SrcOp>singletonList(f.laCap);
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(abG.compactTwoAlt);
		abG.preamble = null;
		f.opt.optimizeRuleBody(rfOps);
		assertTrue(abG.compactTwoAlt && rfOps.hasLookaheadBlock);
		abG.compactTwoAlt = false;
		rfOps.hasLookaheadBlock = false;
		abG.preamble = Collections.emptyList();
		abG.deferredLeftRecRule = rfOps;
		f.opt.optimizeRuleBody(rfOps);
		assertTrue(abG.compactTwoAlt && !rfOps.hasLookaheadBlock);

		int decIdx = f.realLl1.decision;
		IntervalSet[] origSlot = f.g.decisionLOOK.get(decIdx);
		LL1AltBlock ll1NullSlot = new LL1AltBlock(f.factory, f.realLl1.ast, f.realLl1.alts);
		f.g.decisionLOOK.set(decIdx, null);
		rfOps.code = Collections.<SrcOp>singletonList(ll1NullSlot);
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(ll1NullSlot.deferredSync);
		f.g.decisionLOOK.set(decIdx, origSlot);

		LL1AltBlock ll1M = new LL1AltBlock(f.factory, f.realLl1.ast, f.realLl1.alts);
		rfOps.code = Collections.<SrcOp>singletonList(ll1M);
		ll1M.label = new Decl(f.factory, "l");
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(ll1M.deferredSync);
		ll1M.label = null;
		ll1M.preamble = Collections.<SrcOp>singletonList(f.laCap);
		f.opt.optimizeRuleBody(rfOps);
		assertFalse(ll1M.deferredSync);
		for (List<SrcOp> p : Arrays.<List<SrcOp>>asList(null, Collections.<SrcOp>emptyList())) {
			ll1M.deferredSync = false;
			ll1M.preamble = p;
			f.opt.optimizeRuleBody(rfOps);
			assertTrue(ll1M.deferredSync);
		}

		CodeBlockForAlt twoTokAlt = twoTokenAlt(f);
		MatchToken optMt = (MatchToken) twoTokAlt.ops.get(0);
		LL1OptionalBlockSingleAlt optM = new LL1OptionalBlockSingleAlt(
			f.factory, f.realOptSingle.ast, Collections.singletonList(twoTokAlt));
		rfOps.code = Collections.<SrcOp>singletonList(optM);
		optM.label = new Decl(f.factory, "ol");
		assertBodyNotVerified(f.opt, rfOps, optMt);
		optM.label = null;
		optM.preamble = Collections.emptyList();
		assertBodyNotVerified(f.opt, rfOps, optMt);
		optM.preamble = Collections.<SrcOp>singletonList(f.laCap);
		optM.alts = Arrays.asList(twoTokAlt, twoTokAlt);
		assertBodyNotVerified(f.opt, rfOps, optMt);
		optM.alts = Collections.singletonList(twoTokAlt);
		IntervalSet[] oOptLook = f.g.decisionLOOK.get(optM.decision);
		f.g.decisionLOOK.set(optM.decision, new IntervalSet[0]);
		assertBodyNotVerified(f.opt, rfOps, optMt);
		f.g.decisionLOOK.set(optM.decision, oOptLook);

		CodeBlockForAlt starAlt = twoTokenAlt(f);
		MatchToken starMt = (MatchToken) starAlt.ops.get(0);
		LL1StarBlockSingleAlt starM = new LL1StarBlockSingleAlt(
			f.factory, f.realStarSingle.ast, Collections.singletonList(starAlt));
		rfOps.code = Collections.<SrcOp>singletonList(starM);
		starM.label = new Decl(f.factory, "sl");
		assertBodyNotVerified(f.opt, rfOps, starMt);
		starM.label = null;
		starM.preamble = Collections.emptyList();
		assertBodyNotVerified(f.opt, rfOps, starMt);
		starM.preamble = Collections.<SrcOp>singletonList(f.laCap);
		starM.iteration = Collections.emptyList();
		assertBodyNotVerified(f.opt, rfOps, starMt);
		starM.iteration = Collections.<SrcOp>singletonList(f.laCap);
		starM.alts = Arrays.asList(starAlt, starAlt);
		assertBodyNotVerified(f.opt, rfOps, starMt);
		starM.alts = Collections.singletonList(starAlt);
		IntervalSet[] oStarLook = f.g.decisionLOOK.get(starM.decision);
		f.g.decisionLOOK.set(starM.decision, new IntervalSet[0]);
		assertBodyNotVerified(f.opt, rfOps, starMt);
		f.g.decisionLOOK.set(starM.decision, oStarLook);
	}

	@Test
	public void testDeferredChoiceSyncControlFlowAndVerifiedLl1Guards() throws Exception {
		Fixture f = new Fixture();
		LL1AltBlock syncBlk = new LL1AltBlock(f.factory, f.realLl1.ast, f.realLl1.alts);
		IntervalSet[] validLook = f.g.decisionLOOK.get(f.realLl1.decision);
		BasicState nonBss = new BasicState();
		f.g.atn.addState(nonBss);
		PlusBlockStartState plusBss = new PlusBlockStartState();
		f.g.atn.addState(plusBss);
		BasicBlockStartState deadBss = new BasicBlockStartState();
		BlockEndState deadEnd = new BlockEndState();
		deadBss.endState = deadEnd;
		f.g.atn.addState(deadBss);
		f.g.atn.addState(deadEnd);
		BasicBlockStartState epsBss = new BasicBlockStartState();
		BlockEndState epsEnd = new BlockEndState();
		epsBss.endState = epsEnd;
		epsBss.addTransition(new AtomTransition(epsEnd, 1));
		epsBss.nextTokenWithinRule = IntervalSet.of(Token.EPSILON);
		f.g.atn.addState(epsBss);
		f.g.atn.addState(epsEnd);
		for (int stNum : new int[]{
			-1, f.g.atn.states.size(), nonBss.stateNumber, plusBss.stateNumber, deadBss.stateNumber, epsBss.stateNumber
		}) {
			syncBlk.stateNumber = stNum;
			assertFalse(isEligibleSync(syncBlk, validLook, f.g));
		}
		syncBlk.stateNumber = f.realLl1.stateNumber;
		syncBlk.alts = Collections.emptyList();
		assertFalse(isEligibleSync(syncBlk, validLook, f.g));
		syncBlk.alts = f.realLl1.alts;
		for (IntervalSet[] badLook : new IntervalSet[][]{
			{validLook[0]}, {null, validLook[1]}, {new IntervalSet(), validLook[1]},
			{IntervalSet.of(99), validLook[1]}, {validLook[0], validLook[0]}
		}) {
			assertFalse(isEligibleSync(syncBlk, badLook, f.g));
		}

		Action nullChunksAct = new Action(f.factory, new StructDecl(f.factory, f.sRule), (ST) null);
		nullChunksAct.chunks = null;
		Action nullTxtAct = new Action(f.factory, new StructDecl(f.factory, f.sRule), (ST) null);
		nullTxtAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, null));
		CodeBlockForAlt cfBlk = new CodeBlockForAlt(f.factory);
		cfBlk.preamble = Collections.<SrcOp>singletonList(f.realMatchToken);
		cfBlk.ops = null;
		assertFalse(containsControlFlow(null));
		assertTrue(containsControlFlow(new ThrowNoViableAlt(f.factory, f.realLl1.ast, IntervalSet.of(1))));
		assertFalse(containsControlFlow(nullChunksAct));
		assertFalse(containsControlFlow(nullTxtAct));
		assertTrue(containsControlFlow(f.tplAct));
		assertFalse(containsControlFlow(cfBlk));
		cfBlk.preamble = Collections.<SrcOp>singletonList(f.tplAct);
		assertTrue(containsControlFlow(cfBlk));
		assertFalse(containsControlFlow(new Choice(f.factory, f.realLl1.ast, null) { }));

		assertFalse(isOnlyLaCapture(null));
		assertFalse(isOnlyLaCapture(Collections.emptyList()));
		assertFalse(isOnlyLaCapture(Collections.<SrcOp>singletonList(f.realMatchToken)));
		assertTrue(isOnlyLaCapture(Collections.<SrcOp>singletonList(f.laCap)));

		// tryMarkVerifiedLL1FirstMatch defensive guards
		tryMarkVerified(null, IntervalSet.of(1));
		CodeBlockForOuterMostAlt guardOuter = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
		MatchToken guardMt = new MatchToken(f.factory, f.realMatchToken.ast);
		guardOuter.addOp(guardMt);
		for (IntervalSet badLook : Arrays.asList(null, new IntervalSet(), IntervalSet.of(Token.EOF))) {
			assertNotVerified(guardOuter, guardMt, badLook);
		}
		for (int m = 0; m < 3; m++) {
			CodeBlockForOuterMostAlt d = new CodeBlockForOuterMostAlt(f.factory, f.singleRule.alt[1]);
			MatchToken dMt = new MatchToken(f.factory, f.realMatchToken.ast);
			d.addOp(dMt);
			if (m == 0) d.deferredRule = f.singleFunc;
			else if (m == 1) d.deferredAltBlock = true;
			else d.deferredLeftRec = true;
			assertNotVerified(d, dMt, IntervalSet.of(1));
		}
		CodeBlockForAlt vBlk = new CodeBlockForAlt(f.factory);
		MatchToken preMt = new MatchToken(f.factory, f.realMatchToken.ast);
		vBlk.preamble = Collections.<SrcOp>singletonList(f.laCap);
		vBlk.ops = Collections.<SrcOp>singletonList(preMt);
		assertNotVerified(vBlk, preMt, IntervalSet.of(1));
		vBlk.preamble = new ArrayList<SrcOp>();
		vBlk.ops = null;
		tryMarkVerified(vBlk, IntervalSet.of(1));
		vBlk.ops = Collections.<SrcOp>singletonList(null);
		tryMarkVerified(vBlk, IntervalSet.of(1));

		MatchToken badMt = new MatchToken(f.factory, f.realMatchToken.ast);
		vBlk.ops = Arrays.<SrcOp>asList(null, badMt);
		badMt.isEOF = true;
		badMt.ttype = 1;
		assertNotVerified(vBlk, badMt, IntervalSet.of(1));
		badMt.isEOF = false;
		badMt.ttype = 0;
		assertNotVerified(vBlk, badMt, IntervalSet.of(1));
		badMt.ttype = 1;
		assertNotVerified(vBlk, badMt, IntervalSet.of(1, 2));
		assertNotVerified(vBlk, badMt, IntervalSet.of(2));

		GrammarAST eofSetAst = ast(ANTLRParser.SET, "set");
		BasicState eofSetSt = new BasicState();
		eofSetSt.addTransition(new SetTransition(new BasicState(), IntervalSet.of(Token.EOF, 1)));
		eofSetAst.atnState = eofSetSt;
		MatchSet eofMs = new MatchSet(f.factory, eofSetAst);
		vBlk.ops = Collections.<SrcOp>singletonList(eofMs);
		tryMarkVerified(vBlk, IntervalSet.of(1));
		assertTrue(eofMs.setContainsEOF && !eofMs.verifiedLL1);

		MatchSet msMod = new MatchSet(f.factory, f.realMatchSet.ast);
		vBlk.ops = Collections.<SrcOp>singletonList(msMod);
		tryMarkVerified(vBlk, IntervalSet.of(1));
		assertTrue(msMod.verifiedLL1);
		msMod.verifiedLL1 = false;
		assertNotVerified(vBlk, msMod, IntervalSet.of(99));
		GrammarAST emptySetAst = ast(ANTLRParser.SET, "set");
		emptySetAst.atnState = new BasicState();
		msMod.ast = emptySetAst;
		assertNotVerified(vBlk, msMod, IntervalSet.of(1));
		emptySetAst.atnState.addTransition(new AtomTransition(new BasicState(), 1));
		assertNotVerified(vBlk, msMod, IntervalSet.of(1));
		BasicState nullSetSt = new BasicState();
		nullSetSt.addTransition(new SetTransition(new BasicState(), null));
		emptySetAst.atnState = nullSetSt;
		assertNotVerified(vBlk, msMod, IntervalSet.of(1));
		emptySetAst.atnState = null;
		assertNotVerified(vBlk, msMod, IntervalSet.of(1));
		msMod.ast = null;
		assertNotVerified(vBlk, msMod, IntervalSet.of(1));
	}

	@Test
	public void testMarkCompactBlocksAndLocalDeclFreeGuards() throws Exception {
		Fixture f = new Fixture();
		RuleFunction rfC = new RuleFunction(f.factory, f.singleRule);
		rfC.namedActions = null;
		rfC.postamble = null;
		rfC.code = Collections.<SrcOp>singletonList(f.realMatchToken);
		f.opt.optimizeRuleBody(rfC);
		rfC.postamble = Collections.emptyList();
		CodeBlockForAlt emptyAlt = new CodeBlockForAlt(f.factory);
		rfC.code = Collections.<SrcOp>singletonList(emptyAlt);
		f.opt.optimizeRuleBody(rfC);
		assertTrue(emptyAlt.omitBraces);
		rfC.postamble = Collections.<SrcOp>singletonList(f.realMatchToken);
		CodeBlockForAlt actAlt = new CodeBlockForAlt(f.factory);
		actAlt.addOp(f.tplAct);
		rfC.code = Collections.<SrcOp>singletonList(actAlt);
		f.opt.optimizeRuleBody(rfC);
		assertFalse(actAlt.omitBraces);
		CodeBlockForAlt multiActAlt = new CodeBlockForAlt(f.factory);
		multiActAlt.addOp(f.tplAct);
		rfC.code = Arrays.<SrcOp>asList(f.realLl1, multiActAlt, f.realMatchToken);
		f.opt.optimizeRuleBody(rfC);
		assertFalse(multiActAlt.omitBraces);

		Class<?>[] mcA = {Choice.class};
		Class<?>[] mbA = {CodeBlockForAlt.class, boolean.class};
		invoke(f.opt, "markCompactChoice", mcA, new Choice(f.factory, f.realLl1.ast, null) { });
		invoke(f.opt, "markCompactChoice", mcA, new Choice(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { });
		invoke(f.opt, "markCompactChoice", mcA, new Choice(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>singletonList(null)) { });
		CodeBlockForAlt emptyTestsAlt = new CodeBlockForAlt(f.factory);
		emptyTestsAlt.addOp(f.tplAct);
		LL1AltBlock emptyTestsLl1 = new LL1AltBlock(f.factory, f.realLl1.ast, Collections.singletonList(emptyTestsAlt));
		emptyTestsLl1.altTests = Collections.emptyList();
		invoke(f.opt, "markCompactChoice", mcA, emptyTestsLl1);
		assertFalse(emptyTestsAlt.omitBraces);

		CodeBlockForAlt cbMod = new CodeBlockForAlt(f.factory);
		cbMod.locals = null;
		cbMod.preamble = null;
		cbMod.ops = null;
		invoke(f.opt, "markCompactCodeBlock", mbA, cbMod, false);
		assertTrue(cbMod.omitBraces);
		cbMod.omitBraces = false;
		cbMod.preamble = Collections.emptyList();
		cbMod.ops = Collections.emptyList();
		invoke(f.opt, "markCompactCodeBlock", mbA, cbMod, false);
		assertTrue(cbMod.omitBraces);
		cbMod.omitBraces = false;
		cbMod.locals = new OrderedHashSet<Decl>();
		cbMod.locals.add(new Decl(f.factory, "loc"));
		cbMod.ops = Collections.<SrcOp>singletonList(new CodeBlockForAlt(f.factory));
		invoke(f.opt, "markCompactCodeBlock", mbA, cbMod, false);
		assertFalse(cbMod.omitBraces);
		cbMod.locals.clear();
		cbMod.preamble = Collections.<SrcOp>singletonList(f.laCap);
		invoke(f.opt, "markCompactCodeBlock", mbA, cbMod, false);
		assertFalse(cbMod.omitBraces);

		CodeBlockForAlt innerAct = new CodeBlockForAlt(f.factory);
		innerAct.ops = Collections.<SrcOp>singletonList(f.tplAct);
		CodeBlockForAlt outerSole = new CodeBlockForAlt(f.factory);
		outerSole.ops = Collections.<SrcOp>singletonList(innerAct);
		invoke(f.opt, "markCompactCodeBlock", mbA, outerSole, false);
		assertTrue(!outerSole.omitBraces && innerAct.omitBraces);
		CodeBlockForAlt innerClean = new CodeBlockForAlt(f.factory);
		innerClean.ops = Collections.<SrcOp>singletonList(f.realMatchToken);
		CodeBlockForAlt outerClean = new CodeBlockForAlt(f.factory);
		outerClean.ops = Collections.<SrcOp>singletonList(innerClean);
		invoke(f.opt, "markCompactCodeBlock", mbA, outerClean, false);
		assertTrue(outerClean.omitBraces && innerClean.omitBraces);

		CodeBlockForAlt dfBlk = new CodeBlockForAlt(f.factory);
		dfBlk.ops = null;
		assertTrue(isLocalDeclFree(dfBlk));
		dfBlk.ops = Collections.emptyList();
		assertTrue(isLocalDeclFree(dfBlk));
		CodeBlockForAlt nClean = new CodeBlockForAlt(f.factory);
		nClean.locals = null;
		nClean.preamble = Collections.emptyList();
		nClean.ops = Collections.<SrcOp>singletonList(f.realMatchToken);
		dfBlk.ops = Collections.<SrcOp>singletonList(nClean);
		assertTrue(isLocalDeclFree(dfBlk));
		CodeBlockForAlt nDirty = new CodeBlockForAlt(f.factory);
		nDirty.locals = new OrderedHashSet<Decl>();
		nDirty.preamble = null;
		nDirty.ops = Collections.<SrcOp>singletonList(f.tplAct);
		dfBlk.ops = Collections.<SrcOp>singletonList(nDirty);
		assertFalse(isLocalDeclFree(dfBlk));
		CodeBlockForAlt nLoc = new CodeBlockForAlt(f.factory);
		nLoc.locals = new OrderedHashSet<Decl>();
		nLoc.locals.add(new Decl(f.factory, "d"));
		dfBlk.ops = Collections.<SrcOp>singletonList(nLoc);
		assertFalse(isLocalDeclFree(dfBlk));
		CodeBlockForAlt nPre = new CodeBlockForAlt(f.factory);
		nPre.preamble = Collections.<SrcOp>singletonList(f.laCap);
		dfBlk.ops = Collections.<SrcOp>singletonList(nPre);
		assertFalse(isLocalDeclFree(dfBlk));
		AltBlock dAb1 = new AltBlock(f.factory, f.realAltBlk.ast, f.realAltBlk.alts);
		dAb1.deferredRule = f.sFunc;
		dfBlk.ops = Collections.<SrcOp>singletonList(dAb1);
		assertFalse(isLocalDeclFree(dfBlk));
		AltBlock dAb2 = new AltBlock(f.factory, f.realAltBlk.ast, f.realAltBlk.alts);
		dAb2.deferredLeftRecRule = f.sFunc;
		dfBlk.ops = Collections.<SrcOp>singletonList(dAb2);
		assertFalse(isLocalDeclFree(dfBlk));
		GrammarAST dAst = ast(ANTLRParser.ID, "single");
		dfBlk.ops = Arrays.<SrcOp>asList(null, new AltBlock(f.factory, f.realAltBlk.ast, f.realAltBlk.alts),
			new Choice(f.factory, f.realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { },
			new InvokeRule(f.factory, dAst, null), f.realMatchToken, f.realMatchSet, new Wildcard(f.factory, dAst), f.realSemPred,
			new AddToLabelList(f.factory, "xs", new Decl(f.factory, "x")), new CaptureNextToken(f.factory, "_tok"),
			f.laCap, new Sync(f.factory, f.realLl1.ast, IntervalSet.of(1), 0, "1"),
			new ThrowNoViableAlt(f.factory, f.realLl1.ast, IntervalSet.of(1)));
		assertTrue(isLocalDeclFree(dfBlk));
	}

	private static void assertNotDeferred(JavaOutputModelOptimizer opt, Rule rule, RuleFunction rf, Choice blk) {
		opt.optimizeNormalRuleEntry(rule, rf);
		assertNull(blk instanceof LL1AltBlock ? ((LL1AltBlock) blk).deferredRule : ((AltBlock) blk).deferredRule);
		assertNull(rf.deferredLL1Block);
		assertNull(rf.deferredAltBlock);
	}

	private static void assertBodyNotVerified(JavaOutputModelOptimizer opt, RuleFunction rf, MatchToken mt) {
		opt.optimizeRuleBody(rf);
		assertFalse(mt.verifiedLL1);
	}

	private static void assertNotVerified(CodeBlockForAlt blk, MatchToken mt, IntervalSet look) throws Exception {
		tryMarkVerified(blk, look);
		assertFalse(mt.verifiedLL1);
	}

	private static CodeBlockForAlt twoTokenAlt(Fixture f) {
		CodeBlockForAlt alt = new CodeBlockForAlt(f.factory);
		alt.addOp(new MatchToken(f.factory, f.realMatchToken.ast));
		alt.addOp(new MatchToken(f.factory, f.realMatchToken.ast));
		return alt;
	}

	private static boolean isEligibleSync(LL1AltBlock blk, IntervalSet[] look, Grammar g) throws Exception {
		return (Boolean) invokeStatic(JavaOutputModelOptimizer.class, "isEligibleForDeferredChoiceSync",
			new Class<?>[]{LL1AltBlock.class, IntervalSet[].class, Grammar.class}, blk, look, g);
	}

	private static boolean containsControlFlow(SrcOp op) throws Exception {
		return (Boolean) invokeStatic(JavaOutputModelOptimizer.class, "containsControlFlowAction",
			new Class<?>[]{SrcOp.class}, op);
	}

	private static boolean isOnlyLaCapture(List<SrcOp> ops) throws Exception {
		return (Boolean) invokeStatic(JavaOutputModelOptimizer.class, "isOnlyLookaheadCapture",
			new Class<?>[]{List.class}, ops);
	}

	private static void tryMarkVerified(CodeBlockForAlt blk, IntervalSet look) throws Exception {
		invokeStatic(JavaOutputModelOptimizer.class, "tryMarkVerifiedLL1FirstMatch",
			new Class<?>[]{CodeBlockForAlt.class, IntervalSet.class}, blk, look);
	}

	private static boolean isLocalDeclFree(CodeBlockForAlt blk) throws Exception {
		return (Boolean) invokeStatic(JavaOutputModelOptimizer.class, "isLocalDeclFree",
			new Class<?>[]{CodeBlockForAlt.class}, blk);
	}
}
