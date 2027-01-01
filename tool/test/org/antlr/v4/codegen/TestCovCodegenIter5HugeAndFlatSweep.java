/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_ctx;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.green.GreenSlab;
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

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep branch sweep (Part B) targeting {@link GreenCstCodeGenSupport},
 * {@link AstProjectionValidator}, {@link AstProjectionDefaultInferrer},
 * {@link HugeRuleArmScanner}, {@link RuleBytecodeEstimator},
 * {@link JavaCompactLayoutOptimizer}, {@link FlatCstBroadEligibilityHelper},
 * {@link FlatCstActionLoweringHelper}, and {@link OutputModelController}.
 */
public class TestCovCodegenIter5HugeAndFlatSweep {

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

	private static final class DummyUnsupportedOp extends SrcOp {
		DummyUnsupportedOp(OutputModelFactory factory) {
			super(factory);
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
		assertNotNull("Grammar ATN must build", g.atn);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, g, pf, file);
	}

	@Test
	public void testGreenCstAndAstProjectionValidatorAndInferrerBranches() {
		// 1) GreenCstCodeGenSupport:
		//    - a + aFlat collision skipped (line 144!) so -green-cst succeeds!
		//    - pre-populated parser.flatCstMethods (else addAll branch at line 89!)
		//    - custom unsupported SrcOp triggers UnsupportedFlatOp catch (lines 79-80!)
		//    - g.rules containing null slot (line 100) and > GreenSlab.MAX_RULE_INDEX + 1 (line 95!)
		BuiltModel mGreen = buildModel(
			"grammar GreenFlatSkip;\n" +
			"a : A | aFlat ;\n" +
			"aFlat : B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		mGreen.file.parser.flatCstMethods = new ArrayList<String>(Collections.singletonList("// pre"));
		GreenCstCodeGenSupport.populateGreenCst(mGreen.factory, mGreen.g, mGreen.file.parser);
		assertTrue("Expected green methods appended to pre-existing flatCstMethods",
			mGreen.file.parser.flatCstMethods.size() > 1);

		// UnsupportedFlatOp catch (lines 79-80): place DummyUnsupportedOp inside CodeBlockForAlt.ops
		mGreen.file.parser.flatCstMethods = null;
		RuleFunction firstRf = mGreen.file.parser.funcs.get(0);
		CodeBlockForAlt firstOuter = ((LL1AltBlock) firstRf.code.get(0)).alts.get(0);
		List<SrcOp> savedOps = firstOuter.ops;
		try {
			firstOuter.ops = Collections.<SrcOp>singletonList(new DummyUnsupportedOp(mGreen.factory));
			GreenCstCodeGenSupport.populateGreenCst(mGreen.factory, mGreen.g, mGreen.file.parser);
			assertNull("UnsupportedFlatOp must skip green CST generation", mGreen.file.parser.flatCstMethods);
		}
		finally {
			firstOuter.ops = savedOps;
		}

		// g.rules containing null slot (line 100) and oversized rule map (line 95)
		OrderedHashMap<String, Rule> savedRules = mGreen.g.rules;
		try {
			OrderedHashMap<String, Rule> withNull = new OrderedHashMap<String, Rule>();
			withNull.putAll(savedRules);
			withNull.put("__nullSlot", null);
			mGreen.g.rules = withNull;
			mGreen.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(mGreen.factory, mGreen.g, mGreen.file.parser);
			assertNotNull(mGreen.file.parser.flatCstMethods);

			OrderedHashMap<String, Rule> hugeRules = new OrderedHashMap<String, Rule>();
			for (int i = 0; i <= GreenSlab.MAX_RULE_INDEX + 1; i++) {
				hugeRules.put("r" + i, null);
			}
			mGreen.g.rules = hugeRules;
			mGreen.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(mGreen.factory, mGreen.g, mGreen.file.parser);
			assertNull("Exceeding GreenSlab 15-bit rule cap must skip green CST", mGreen.file.parser.flatCstMethods);
		}
		finally {
			mGreen.g.rules = savedRules;
		}

		// isSyntheticLeftRecPreambleAction with non-BlockStartState entry (line 181!) & entry == null (line 176!)
		BuiltModel mLr = buildModel(
			"grammar GreenLrEntry;\n" +
			"e : e '+' e | A ;\n" +
			"A : 'a' ;\n");
		LeftRecursiveRule lr = (LeftRecursiveRule) mLr.g.getRule("e");
		RuleStartState rs = mLr.g.atn.ruleToStartState[lr.index];
		ATNState savedTarget = rs.transition(0).target;
		ActionAST synAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		BasicState nonBlockEntry = new BasicState();
		synAct.atnState = nonBlockEntry;
		List<ActionAST> savedLrActs = lr.actions;
		try {
			lr.actions = Collections.singletonList(synAct);
			rs.transition(0).target = nonBlockEntry; // entry == act.atnState (not BlockStartState -> line 181!)
			mLr.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(mLr.factory, mLr.g, mLr.file.parser);
			assertNotNull("Direct entry == act.atnState should be treated as synthetic preamble",
				mLr.file.parser.flatCstMethods);

			rs.transition(0).target = null; // entry == null -> line 176!
			mLr.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(mLr.factory, mLr.g, mLr.file.parser);
			assertNull("Null entry must reject synthetic preamble", mLr.file.parser.flatCstMethods);
		}
		finally {
			rs.transition(0).target = savedTarget;
			lr.actions = savedLrActs;
		}

		// 2) AstProjectionValidator & AstProjectionDefaultInferrer branches:
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier(null));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier(""));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("class"));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("1bad"));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("bad-id"));
		assertTrue(AstProjectionValidator.isValidJavaFieldIdentifier("goodId"));

		BuiltModel mAst = buildModel(
			"grammar AstDeep;\n" +
			"start : sub (A | B)? (~C)* . ;\n" +
			"sub : t=A | s=sub B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");

		// Explicit binding errors: invalid class name (line 520), collision with ErrorStart (line 211),
		// incompatible rule type, token bound to AST type, rule bound to builtin, duplicate field, valid Node supertype!
		String[] badSpecs = new String[] {
			"node class from start { s : SubAst <- sub; }",
			"node ErrorStart from start { s : SubAst <- sub; }",
			"node GoodStart from start#noSuchAlt { s : SubAst <- sub; }",
			"node GoodStart from start { s : String <- sub; }",
			"node GoodStart from start { s : StartAst <- sub; }",
			"node GoodStart from start { s : Node <- sub; s : Node <- sub; }",
			"node GoodStart from start { s : SubAst <- B; }"
		};
		for (String specText : badSpecs) {
			AstProjectionSpecParser.AstSpec parsed = AstProjectionSpecParser.parseContent(mAst.tool, "<mem>", specText);
			assertNotNull("Expected spec to parse cleanly: " + specText, parsed);
			assertNull("Expected invalid AST spec rejection: " + specText,
				AstProjectionValidator.buildAndValidate(mAst.g, parsed));
		}

		// Case-folding rule baseName collision (line 211) + Layer 1 default inference on AstDeep
		BuiltModel mFold = buildModel("grammar AstFold;\nfoo : A ;\nfOO : B ;\nA : 'a' ; B : 'b' ;\n");
		assertNull("Case-folding rule AST class collision must be rejected",
			AstProjectionValidator.buildAndValidate(mFold.g, null));
		assertNotNull("Zero-spec Layer 1 default inference must succeed on AstDeep",
			AstProjectionValidator.buildAndValidate(mAst.g, null));

		// Valid spec binding rule to Node supertype + pruning A
		AstProjectionSpecParser.AstSpec okSpec = AstProjectionSpecParser.parseContent(
			mAst.tool, "<mem>", "prune A;\nnode StartNode from start { s : Node <- sub; }\n");
		assertNotNull(okSpec);
		assertNotNull(AstProjectionValidator.buildAndValidate(mAst.g, okSpec));

		// AstProjectionDefaultInferrer.extractRawElements(altAst == null -> line 109!)
		AstProjectionValidator.AstModel emptyAstModel = new AstProjectionValidator.AstModel(mAst.g);
		List<AstProjectionDefaultInferrer.RawElem> emptyRaw = AstProjectionDefaultInferrer.extractRawElements(
			mAst.g, null, okSpec, emptyAstModel, new int[2]);
		assertNotNull(emptyRaw);
		assertTrue(emptyRaw.isEmpty());
	}

	@Test
	public void testHugeRuleArmScannerAndEstimatorAndCompactLayoutBranches() {
		BuiltModel m = buildModel(
			"grammar HugeEstimatorSweep;\n" +
			"start : fourSw opt1 star1 plus1 altAtn optAtn starAtn plusAtn ;\n" +
			"fourSw : A B | B C | C D | D E ;\n" +
			"opt1 : (A B)? C ;\n" +
			"star1 : (B C)* D ;\n" +
			"plus1 : (C D)+ E ;\n" +
			"altAtn : A B | A C ;\n" +
			"optAtn : (A B | A C)? A D ;\n" +
			"starAtn : (A B | A C)* A D ;\n" +
			"plusAtn : (A B | A C)+ A D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e';\n");
		ParserFactory pf = m.factory;

		LL1AltBlock ll1Alt = null;
		LL1OptionalBlockSingleAlt ll1Opt = null;
		LL1StarBlockSingleAlt ll1Star = null;
		LL1PlusBlockSingleAlt ll1Plus = null;
		AltBlock altAtn = null;
		OptionalBlock optAtn = null;
		StarBlock starAtn = null;
		PlusBlock plusAtn = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			List<SrcOp> st = new ArrayList<SrcOp>(rf.code);
			while (!st.isEmpty()) {
				SrcOp op = st.remove(st.size() - 1);
				if (op == null) continue;
				if (op.getClass() == LL1AltBlock.class && ll1Alt == null) ll1Alt = (LL1AltBlock) op;
				if (op.getClass() == LL1OptionalBlockSingleAlt.class && ll1Opt == null) ll1Opt = (LL1OptionalBlockSingleAlt) op;
				if (op.getClass() == LL1StarBlockSingleAlt.class && ll1Star == null) ll1Star = (LL1StarBlockSingleAlt) op;
				if (op.getClass() == LL1PlusBlockSingleAlt.class && ll1Plus == null) ll1Plus = (LL1PlusBlockSingleAlt) op;
				if (op.getClass() == AltBlock.class && altAtn == null) altAtn = (AltBlock) op;
				if (op.getClass() == OptionalBlock.class && optAtn == null) optAtn = (OptionalBlock) op;
				if (op.getClass() == StarBlock.class && starAtn == null) starAtn = (StarBlock) op;
				if (op.getClass() == PlusBlock.class && plusAtn == null) plusAtn = (PlusBlock) op;
				if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) st.addAll(((CodeBlockForAlt) op).ops);
				else if (op instanceof Choice && ((Choice) op).alts != null) st.addAll(((Choice) op).alts);
			}
		}
		assertNotNull(ll1Alt);
		assertNotNull(ll1Opt);
		assertNotNull(ll1Star);
		assertNotNull(ll1Plus);
		assertNotNull(altAtn);
		assertNotNull(optAtn);
		assertNotNull(starAtn);
		assertNotNull(plusAtn);

		// 1) HugeRuleArmScanner.collectCandidates branches across every Choice subtype!
		TestSetInline badLa = new TestSetInline(pf, null, IntervalSet.of(1), 64);
		badLa.varName = "_other";
		TestSetInline okLa = new TestSetInline(pf, null, IntervalSet.of(1), 64);
		okLa.varName = "_la";

		CodeBlockForAlt emptyBody = new CodeBlockForAlt(pf);
		emptyBody.ops = Collections.<SrcOp>emptyList();
		MatchToken padTok = (MatchToken) ll1Alt.alts.get(0).ops.get(0);

		// LL1AltBlock: deferredRule, bad altTests, bad defaultArmTest
		LL1AltBlock cDefRule = new LL1AltBlock(pf, ll1Alt.ast, Collections.singletonList(emptyBody));
		cDefRule.deferredRule = m.file.parser.funcs.get(0);
		LL1AltBlock cBadAltT = new LL1AltBlock(pf, ll1Alt.ast, Collections.singletonList(emptyBody));
		cBadAltT.altTests = Collections.singletonList(badLa);
		LL1AltBlock cBadDefT = new LL1AltBlock(pf, ll1Alt.ast, Collections.singletonList(emptyBody));
		cBadDefT.altTests = Collections.singletonList(okLa);
		cBadDefT.defaultArmTest = badLa;
		cBadDefT.defaultArmAlt = emptyBody;

		// LL1OptionalBlockSingleAlt: fusedSyncLaVar == null (line 362!) vs "_other" (line 288!) vs "_la"
		ll1Opt.alts = Collections.singletonList(emptyBody);
		ll1Opt.preamble = Collections.<SrcOp>emptyList();
		ll1Opt.expr = okLa;
		assertNotNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Opt, padTok));
		ll1Opt.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_other"));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Opt, padTok));
		ll1Opt.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		ll1Opt.expr = badLa;
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Opt, padTok));

		// LL1StarBlockSingleAlt & LL1PlusBlockSingleAlt: bad fused vars & bad loopExpr (lines 308, 319!)
		ll1Star.alts = Collections.singletonList(emptyBody);
		ll1Star.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_other"));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Star, padTok));
		ll1Star.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		ll1Star.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_other"));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Star, padTok));
		ll1Star.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		ll1Star.loopExpr = badLa;
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Star, padTok));

		ll1Plus.alts = Collections.singletonList(emptyBody);
		ll1Plus.preamble = Collections.<SrcOp>emptyList();
		ll1Plus.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_other"));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Plus, padTok));
		ll1Plus.iteration = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la"));
		ll1Plus.loopExpr = badLa;
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, ll1Plus, padTok));

		// AltBlock (deferredRule, compactTwoAlt), StarBlock (directPrecSwitch), PlusBlock
		altAtn.alts = Arrays.asList(emptyBody, emptyBody);
		altAtn.preamble = Collections.<SrcOp>emptyList();
		altAtn.compactTwoAlt = true;
		HugeRuleArmScanner.ArmCandidate altCand = scanArmWithOp(pf, m.g, ll1Alt, altAtn, padTok);
		assertNotNull(altCand);
		assertTrue(altCand.info.needsAltLocal);
		altAtn.deferredRule = m.file.parser.funcs.get(0);
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, altAtn, padTok));
		altAtn.deferredRule = null;

		starAtn.alts = Arrays.asList(emptyBody, emptyBody);
		starAtn.preamble = Collections.<SrcOp>emptyList();
		starAtn.iteration = Collections.<SrcOp>emptyList();
		starAtn.directPrecSwitch = new StarBlock.DirectPrecSwitch(
			0, 1, 0, 0, Collections.<StarBlock.PrecCase>emptyList());
		HugeRuleArmScanner.ArmCandidate starCand = scanArmWithOp(pf, m.g, ll1Alt, starAtn, padTok);
		assertNotNull(starCand);
		assertTrue(starCand.info.needsPrecParam);
		plusAtn.alts = Arrays.asList(emptyBody, emptyBody);
		plusAtn.preamble = Collections.<SrcOp>emptyList();
		plusAtn.iteration = Collections.<SrcOp>emptyList();
		assertNotNull(scanArmWithOp(pf, m.g, ll1Alt, plusAtn, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, cDefRule, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, cBadAltT, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, cBadDefT, padTok));

		// Unsafe defaultArmAlt (line 288!) + Action / CaptureNextTokenType / TestSetInline / InlineOpGroup / local Decl
		Action unsafeAct = new Action(pf, (ActionAST) null);
		CodeBlockForAlt unsafeDefAlt = new CodeBlockForAlt(pf);
		unsafeDefAlt.ops = Collections.<SrcOp>singletonList(unsafeAct);
		LL1AltBlock cUnsafeDefAlt = new LL1AltBlock(pf, ll1Alt.ast, Collections.singletonList(emptyBody));
		cUnsafeDefAlt.altTests = Collections.singletonList(okLa);
		cUnsafeDefAlt.defaultArmTest = okLa;
		cUnsafeDefAlt.defaultArmAlt = unsafeDefAlt;
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, cUnsafeDefAlt, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, unsafeAct, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, new CaptureNextTokenType(pf, "_other"), padTok));
		assertNotNull(scanArmWithOp(pf, m.g, ll1Alt, new CaptureNextTokenType(pf, "_la"), padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, badLa, padTok));
		assertNotNull(scanArmWithOp(pf, m.g, ll1Alt, okLa, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, new InlineOpGroup(pf, Collections.<SrcOp>singletonList(badLa)), padTok));
		Decl localDecl = new TokenDecl(pf, "locTok");
		localDecl.isLocal = true;
		MatchToken localMatch = new MatchToken(pf, padTok.ast);
		localMatch.labels.add(localDecl);
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, localMatch, padTok));
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, new AddToLabelList(pf, "locList", localDecl), padTok));
		CodeBlockForAlt blkWithLoc = new CodeBlockForAlt(pf);
		blkWithLoc.addLocalDecl(localDecl);
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, blkWithLoc, padTok));
		ActionAST predAst = new ActionAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		BasicState predSt = new BasicState();
		predSt.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(new BasicState(), 0, 0, false));
		predAst.atnState = predSt;
		SemPred nonPrecSp = new SemPred(pf, predAst);
		assertNull(scanArmWithOp(pf, m.g, ll1Alt, nonPrecSp, padTok));
		nonPrecSp.hasDirectPrecedence = true;
		nonPrecSp.failChunks = Collections.<ActionChunk>emptyList();
		assertNotNull(scanArmWithOp(pf, m.g, ll1Alt, nonPrecSp, padTok));

		// 2) RuleBytecodeEstimator & JavaCompactLayoutOptimizer across all Choice shapes (incl. directLl2)
		DirectLL2Switch dummyLl2 = new DirectLL2Switch(
			pf, 0, 0, "_ll2Helper", Collections.<DirectLL2Switch.DirectCase>emptyList(),
			Collections.<DirectLL2Switch.CollisionArm>emptyList());
		altAtn.directLl2 = dummyLl2;
		optAtn.alts = Arrays.asList(emptyBody, emptyBody);
		optAtn.directLl2 = dummyLl2;
		starAtn.directLl2 = dummyLl2;
		ll1Alt.altTests = Collections.singletonList(okLa);
		ll1Alt.defaultArmTest = okLa;
		ll1Alt.defaultArmAlt = emptyBody;
		assertTrue(RuleBytecodeEstimator.estimateOps(
			Arrays.<SrcOp>asList(ll1Alt, ll1Opt, ll1Star, ll1Plus, altAtn, optAtn, starAtn, plusAtn), m.g) > 0);
		assertTrue(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(altAtn)));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(Collections.<SrcOp>singletonList(starAtn)));
		RuleFunction layoutRf = new RuleFunction(pf, m.g.getRule("start"));
		layoutRf.code = Arrays.<SrcOp>asList(ll1Alt, ll1Opt, ll1Star, ll1Plus);
		assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(layoutRf));
	}

	@Test
	public void testFlatCstBroadEligibilityActionLoweringAndOutputModelControllerBranches() throws IOException {
		// 1) FlatCstBroadEligibilityHelper: THROWS clause (line 235), ruleRefsInActions (line 284),
		//    leftRecursiveRuleRefLabels, and r.index >= MAX_FLAT_RULES!
		BuiltModel mFlat = buildModel(
			"grammar FlatBroadDeep;\n" +
			"start : throwsRule lrLbl badAct ;\n" +
			"throwsRule throws RuntimeException : A ;\n" +
			"lrLbl : x=lrLbl '+' y=lrLbl | A ;\n" +
			"badAct : r=throwsRule { String s = $r.text; } ;\n" +
			"A : 'a' ;\n", "-flat-cst");
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(mFlat.g, mFlat.file.parser.funcs);
		assertFalse("Rule with throws clause must be rejected", plan.directEligible.contains("throwsRule"));
		assertFalse("Rule with $r.text ruleRefsInActions must be rejected", plan.directEligible.contains("badAct"));

		// 2) FlatCstActionLoweringHelper.validateChunks & emitFlatChunks all branches (incl. line 230 UnsupportedFlatOp!)
		Set<String> locs = new HashSet<String>(Arrays.asList("a", "x"));
		Set<String> toks = new HashSet<String>(Collections.singletonList("t"));
		Set<String> forb = new HashSet<String>(Collections.singletonList("badLbl"));
		Set<String> usedRo = new LinkedHashSet<String>();
		Action dummyAct = new Action(mFlat.factory, (ActionAST) null);
		List<ActionChunk> validChunks = Arrays.<ActionChunk>asList(
			null,
			new DirectJavaTemplateText(null, "/*ok*/"),
			new ActionTemplate(null, new ST("/*st*/")),
			new ActionText(null, "x + 1"),
			new LocalRef(null, "x"),
			new ArgRef(null, "a"),
			new SetAttr(null, "x", Collections.<ActionChunk>singletonList(new ActionText(null, "2"))),
			new TokenPropertyRef_type(null, "t"),
			new TokenPropertyRef_text(null, "t"),
			new TokenPropertyRef_index(null, "t"));
		assertTrue(FlatCstActionLoweringHelper.validateChunks(validChunks, locs, toks, forb, usedRo));
		assertTrue(usedRo.contains("t"));

		StringWriter sw = new StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, 4096);
		FlatCstActionLoweringHelper.emitFlatChunks(dw, null);
		FlatCstActionLoweringHelper.emitFlatChunks(dw, validChunks);
		String emitted = sw.toString();
		assertTrue(emitted.contains("nodeTokenType"));
		assertTrue(emitted.contains("nodeTokenText"));
		assertTrue(emitted.contains("nodeTokenIndex"));

		// Invalid chunks: return, _ctx, forbidden label, unknown LocalRef/ArgRef/SetAttr/TokenPropertyRef, unsupported chunk
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ActionText(null, "return;")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ActionText(null, "badLbl")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new LocalRef(null, "unknown")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ArgRef(null, "unknown")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new SetAttr(null, "unknown", Collections.<ActionChunk>emptyList())),
			locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_type(null, "unknown")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_text(null, "unknown")), locs, toks, forb, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_index(null, "unknown")), locs, toks, forb, usedRo));
		ActionChunk unsupportedChunk = new ThisRulePropertyRef_ctx(null, "ctx");
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.singletonList(unsupportedChunk), locs, toks, forb, usedRo));
		try {
			FlatCstActionLoweringHelper.emitFlatChunks(dw, Collections.singletonList(unsupportedChunk));
			fail("Unsupported ActionChunk must throw UnsupportedFlatOp");
		}
		catch (FlatCstCodeGenSupport.UnsupportedFlatOp expected) {
			assertNotNull(expected);
		}
		assertNotNull(dummyAct);

		// 3) OutputModelController: canDeferDirectLeftRec false branches (locals, @init, finally, catch, baseContext)
		//    and buildNormalRuleFunction legacy SourceGenTriggers fallback (lines 536-537)!
		BuiltModel mDefer = buildModel(
			"grammar LrDeferSweep;\n" +
			"eLoc locals [int k] : eLoc '+' eLoc #add1 | A #a1 | B #b1 ;\n" +
			"eInit @init { int k = 0; } : eInit '+' eInit #add2 | A #a2 | B #b2 ;\n" +
			"eFin : eFin '+' eFin #add3 | A #a3 | B #b3 ; finally { int k = 0; }\n" +
			"eCat : eCat '+' eCat #add4 | A #a4 | B #b4 ; catch[RecognitionException re] {}\n" +
			"A : 'a' ; B : 'b' ;\n");
		assertNotNull(mDefer.file.parser);

		// Trigger DirectSourceGenTriggers.UnsupportedAstShape -> legacy SourceGenTriggers fallback (lines 536-537)
		// Replace BlockAST with a plain GrammarAST(BLOCK) holding the valid AltAST child so DirectSourceGenTriggers
		// rejects it via UnsupportedAstShape and legacy SourceGenTriggers walks it with zero stderr!
		BuiltModel mSimple = buildModel("grammar FallbackWalk;\nr : A ;\nA : 'a' ;\n");
		Rule r = mSimple.g.getRule("r");
		int blkIdx = -1;
		for (int i = 0; i < r.ast.getChildCount(); i++) {
			if (r.ast.getChild(i).getType() == ANTLRParser.BLOCK) {
				blkIdx = i;
				break;
			}
		}
		assertTrue(blkIdx >= 0);
		GrammarAST origBlk = (GrammarAST) r.ast.getChild(blkIdx);
		GrammarAST plainBlk = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		plainBlk.addChild(origBlk.getChild(0));
		r.ast.setChild(blkIdx, plainBlk);
		try {
			OutputModelController ctrl = new OutputModelController(mSimple.factory);
			mSimple.factory.setController(ctrl);
			RuleFunction rfFallback = new RuleFunction(mSimple.factory, r);
			ctrl.pushCurrentRule(rfFallback);
			try {
				ctrl.buildNormalRuleFunction(r, rfFallback);
				assertNotNull(rfFallback.ctxType);
				assertFalse("Fallback SourceGenTriggers walk must produce rule ops", rfFallback.code.isEmpty());
			}
			finally {
				ctrl.popCurrentRule();
			}
		}
		finally {
			origBlk.addChild(plainBlk.getChild(0));
			r.ast.setChild(blkIdx, origBlk);
		}
	}

	private static HugeRuleArmScanner.ArmCandidate scanArmWithOp(ParserFactory pf,
																 Grammar g,
																 LL1AltBlock proto,
																 SrcOp testedOp,
																 MatchToken padTok)
	{
		CodeBlockForAlt arm = new CodeBlockForAlt(pf);
		List<SrcOp> ops = new ArrayList<SrcOp>(50);
		ops.add(testedOp);
		for (int i = 0; i < 45; i++) {
			ops.add(padTok);
		}
		arm.ops = ops;
		CodeBlockForAlt otherArm = new CodeBlockForAlt(pf);
		otherArm.ops = Collections.<SrcOp>emptyList();
		LL1AltBlock wrapper = new LL1AltBlock(pf, proto.ast, Arrays.asList(arm, otherArm));
		wrapper.altTests = null;
		List<HugeRuleArmScanner.ArmCandidate> cands = new ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(wrapper), g, cands);
		for (HugeRuleArmScanner.ArmCandidate c : cands) {
			if (c.arm == arm) {
				return c;
			}
		}
		return null;
	}
}
