/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.FlatCstCodeGenSupport.UnsupportedFlatOp;
import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OutlinedAltCall;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for {@link GreenCstCodeGenSupport},
 * {@link FlatCstEligibilityAnalyzer}, {@link FlatCstChoiceEmitter},
 * {@link FlatCstOpEmitter}, and {@link FlatCstRuleEmitter}.
 */
public class TestCovCodegenGreenAndFlatEmitters {

	private static final class BuiltModel {
		final Tool tool;
		final List<String> infos;
		final Grammar g;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, List<String> infos, Grammar g, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.infos = infos;
			this.g = g;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel buildModel(String grammarText, String... args) {
		final List<String> infos = new ArrayList<String>();
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { infos.add(msg); }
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
		return new BuiltModel(tool, infos, g, pf, file);
	}

	private static Grammar loadOnly(String grammarText, String... args) {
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
		return g;
	}

	@Test
	public void testGreenCstCodeGenSupportEligibilityAndErrorPaths() {
		// Null / lexer / null-funcs guards
		GreenCstCodeGenSupport.populateGreenCst(null, null, null);
		Grammar lexG = loadOnly("lexer grammar GreenLex; A : 'a' ;");
		GreenCstCodeGenSupport.populateGreenCst(null, lexG, null);

		// 1) Colliding <r>Green rule -> skipped with info
		BuiltModel greenCollide = buildModel("grammar GCol; foo : ID ; fooGreen : ID ; ID : [a-z]+ ;");
		greenCollide.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(greenCollide.factory, greenCollide.g, greenCollide.file.parser);
		assertNull(greenCollide.file.parser.flatCstMethods);
		assertTrue(greenCollide.infos.get(0).contains("fooGreen"));

		// 2) Reserved rule name _gc and _session -> skipped
		BuiltModel gcRule = buildModel("grammar GcName; okRule : ID ; ID : [a-z]+ ;");
		gcRule.file.parser.flatCstMethods = null;
		Rule rGc = gcRule.g.getRule("okRule");
		rGc.name = "_gc";
		GreenCstCodeGenSupport.populateGreenCst(gcRule.factory, gcRule.g, gcRule.file.parser);
		assertNull(gcRule.file.parser.flatCstMethods);
		assertTrue(gcRule.infos.get(0).contains("reserved GreenCst local"));

		BuiltModel sessRule = buildModel("grammar SessName; okRule : ID ; ID : [a-z]+ ;");
		sessRule.file.parser.flatCstMethods = null;
		sessRule.g.getRule("okRule").name = "_session";
		GreenCstCodeGenSupport.populateGreenCst(sessRule.factory, sessRule.g, sessRule.file.parser);
		assertNull(sessRule.file.parser.flatCstMethods);

		// 3) User embedded action violating P-1 -> skipped
		BuiltModel userAct = buildModel("grammar UserAct; r : ID { int k = 1; } ; ID : [a-z]+ ;");
		userAct.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(userAct.factory, userAct.g, userAct.file.parser);
		assertNull(userAct.file.parser.flatCstMethods);
		assertTrue(userAct.infos.get(0).contains("embedded action"));

		// 4) Predicate referencing reserved _gc -> skipped
		BuiltModel predGc = buildModel("grammar PredGc; r : {_gc != null}? ID ; ID : [a-z]+ ;");
		predGc.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(predGc.factory, predGc.g, predGc.file.parser);
		assertNull(predGc.file.parser.flatCstMethods);
		assertTrue(predGc.infos.get(0).contains("_gc"));

		// 5) Non-allow-listed semantic predicate -> skipped
		BuiltModel badPred = buildModel("grammar BadPred; r : {customCheck()}? ID ; ID : [a-z]+ ;");
		badPred.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(badPred.factory, badPred.g, badPred.file.parser);
		assertNull(badPred.file.parser.flatCstMethods);
		assertTrue(badPred.infos.get(0).contains("non-allow-listed"));

		// 6) Structural FlatCst disqualification (rule args) -> skipped with FlatCst reason
		BuiltModel argsG = buildModel("grammar ArgsG; r[int x] : ID ; ID : [a-z]+ ;");
		argsG.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(argsG.factory, argsG.g, argsG.file.parser);
		assertNull(argsG.file.parser.flatCstMethods);
		assertTrue(argsG.infos.get(0).contains("declares arguments"));

		// 7) Valid grammar with <r>Flat collision ONLY + allow-listed forward-only predicate + left-rec rule!
		//    Also exercises appending onto pre-existing parser.flatCstMethods!
		BuiltModel validGreen = buildModel(
			"grammar ValidGreen;\n" +
			"start : expr foo fooFlat EOF ;\n" +
			"foo : {_input.LA(1) != EOF}? ID ;\n" +
			"fooFlat : ID ;\n" +
			"expr : expr '+' expr | ID ;\n" +
			"ID : [a-z]+ ;\n");
		validGreen.file.parser.flatCstMethods = new ArrayList<String>();
		validGreen.file.parser.flatCstMethods.add("// pre-existing");
		GreenCstCodeGenSupport.populateGreenCst(validGreen.factory, validGreen.g, validGreen.file.parser);
		assertTrue("Expected green methods appended alongside existing flatCstMethods",
			validGreen.file.parser.flatCstMethods.size() > 1);

		// 8) UnsupportedFlatOp caught cleanly during GreenCst emission
		BuiltModel unsup = buildModel("grammar UnsupGreen; r : ID ; ID : [a-z]+ ;");
		unsup.file.parser.flatCstMethods = null;
		RuleFunction rf = unsup.file.parser.funcs.get(0);
		rf.code.add(new SrcOp(unsup.factory, null) { });
		GreenCstCodeGenSupport.populateGreenCst(unsup.factory, unsup.g, unsup.file.parser);
		assertNull(unsup.file.parser.flatCstMethods);
		assertTrue(unsup.infos.get(0).contains("unsupported custom codegen operation"));
	}

	@Test
	public void testFlatCstEligibilityAnalyzerAllDisqualificationReasons() {
		assertFalse(FlatCstEligibilityAnalyzer.analyze(null).eligible);
		assertFalse(FlatCstEligibilityAnalyzer.analyze(loadOnly("lexer grammar FLex; A : 'a' ;")).eligible);

		// Grammar covering every single disqualification reason in FlatCstEligibilityAnalyzer
		String gText =
			"grammar AllDisq;\n" +
			"options { contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"r : rFlat withArgs[1] withLoc withRet withInit withAfter withCatch withFinally withThrows " +
			"    tokAct predRes actRet optRef lrLab ;\n" +
			"rFlat : ID ;\n" +
			"withArgs[int a] : ID ;\n" +
			"withLoc locals [int b] : ID ;\n" +
			"withRet returns [int c] : ID ;\n" +
			"withInit @init { int z = 0; } : ID ;\n" +
			"withAfter @after { int z = 0; } : ID ;\n" +
			"withCatch : ID ; catch [RecognitionException re] { }\n" +
			"withFinally : ID ; finally { }\n" +
			"withThrows throws RuntimeException : ID ;\n" +
			"tokAct : x=ID { String s = $x.text; } ;\n" +
			"predRes : {_fc != null}? ID ;\n" +
			"actRet : x=ID { if (x != null) return; } ;\n" +
			"optRef : x=ID {true}?<fail={x.getText()}> ;\n" +
			"lrLab : a=lrLab '+' ID { Object o = a; } | ID ;\n" +
			"ID : [a-z]+ ;\n";
		Grammar g = loadOnly(gText);
		// Also mark a synthetic @leftfactor-style rule name check by verifying rule index & delimiter
		FlatCstEligibilityAnalyzer.Result res = FlatCstEligibilityAnalyzer.analyze(g);
		assertFalse(res.eligible);
		String joined = res.reasons.toString();
		assertTrue(res.reasons.size() >= 12);
		assertNotNull(joined);

		// Check specific reasons are recorded
		List<String> details = new ArrayList<String>();
		for (FlatCstEligibilityAnalyzer.Reason reason : res.reasons) {
			details.add(reason.detail);
		}
		String all = details.toString();
		assertTrue(all.contains("contextSuperClass"));
		assertTrue(all.contains("collides with rule 'rFlat'"));
		assertTrue(all.contains("declares arguments"));
		assertTrue(all.contains("declares locals"));
		assertTrue(all.contains("declares returns"));
		assertTrue(all.contains("@init"));
		assertTrue(all.contains("@after"));
		assertTrue(all.contains("catch"));
		assertTrue(all.contains("finally"));
		assertTrue(all.contains("throws"));
		assertTrue(all.contains("context-dependent semantic predicate"));
		assertTrue(all.contains("embedded action"));

		// Verify @leftfactor rule variant triggers RULE_VARIANT_DELIMITER branch
		Grammar lfG = loadOnly("grammar LfDisq; s : A B | A C ; A : 'a'; B : 'b'; C : 'c';");
		Rule r0 = lfG.getRule("s");
		r0.name = "s" + ATNSimulator.RULE_VARIANT_DELIMITER + "1";
		FlatCstEligibilityAnalyzer.Result lfRes = FlatCstEligibilityAnalyzer.analyze(lfG);
		assertFalse(lfRes.eligible);
		assertTrue(lfRes.reasons.get(0).detail.contains("@leftfactor"));
	}

	@Test
	public void testFlatCstChoiceOpAndRuleEmittersFullSurface() throws Exception {
		// Comprehensive grammar exercising almost every FlatCstChoiceEmitter, FlatCstOpEmitter,
		// and FlatCstRuleEmitter branch via full -flat-cst -bounded-ll2 direct Java codegen!
		StringBuilder toks = new StringBuilder();
		for (int i = 0; i < 16; i++) {
			toks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		String gText =
			"grammar FlatEmitFull;\n" +
			"prog : ll1Choices atnChoices loopsAndSets broadTypes[1] precExpr island EOF ;\n" +
			"ll1Choices : (T0 | T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9)?\n" +
			"           | (T0 T1 | T2 T3)?\n" +
			"           | (T4)?\n" +
			"           | (T5 T6)*\n" +
			"           | (T7)*\n" +
			"           | (T8 T9)+\n" +
			"           | T10 T11\n" +
			"           ;\n" +
			"atnChoices : (T0 T1 | T0 T2)\n" +
			"           | (T0 T3 | T0 T4 | T0 T5)\n" +
			"           | (T0 T6)?\n" +
			"           | (T0 T7)??\n" +
			"           | (T0 T8 | T0 T9)?\n" +
			"           | (T0 T10 | T0 T11)??\n" +
			"           | (T0 T12 | T0 T13)+\n" +
			"           | (T0 T14 | T0 T15)+?\n" +
			"           | (T1 T0)*\n" +
			"           | (T2)*?\n" +
			"           | (T3)??\n" +
			"           ;\n" +
			"loopsAndSets : . ~T0 (T1 | T2) (T3 | T4 | T5 | T6 | T7) {true}?<fail={\"msg\"}> T8 ;\n" +
			"broadTypes[int p] locals [boolean b, byte by, short sh, int i, long l, char c, float f, double d, String s]\n" +
			"  @init { i = p; }\n" +
			"  @after { b = true; }\n" +
			"  : tok=T0 { int t = $tok.type; }\n" +
			"  ;\n" +
			"  catch [RecognitionException re] { b = false; }\n" +
			"  finally { d = 1.0; }\n" +
			"precExpr : precExpr '*' precExpr\n" +
			"         | precExpr '+' precExpr\n" +
			"         | T0\n" +
			"         ;\n" +
			"island returns [int v] : T0 ;\n" +
			toks;

		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		Tool tool = new Tool(new String[] { "-flat-cst", "-bounded-ll2", "-o", "/out" });
		tool.setFileSystem(vfs);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(gText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, true);
		assertTrue("Expected generated parser in VFS", vfs.exists("/out/FlatEmitFullParser.java"));

		// Also exercise direct emitter edge cases: isSkippedFlatOp (null, AddToLabelList, CaptureNextToken,
		// empty Action, DirectJavaTemplateText Action, InlineOpGroup), ThrowNoViableAlt (null ast),
		// OutlinedAltCall (with and without _p), CaptureNextTokenType, UnsupportedFlatOp,
		// and renderOutlinedAltHelper with needsLa & needsAlt & needsPrecParam!
		BuiltModel m = buildModel(gText, "-flat-cst", "-bounded-ll2");
		ParserFactory pf = m.factory;
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(null));
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(new AddToLabelList(pf, null, null)));
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(new CaptureNextToken(pf, "t")));
		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(emptyAct));
		Action tplAct = new Action(pf, (ActionAST) null);
		tplAct.chunks = Collections.<ActionChunk>singletonList(new DirectJavaTemplateText(null, "ctx"));
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(tplAct));
		Action blankTextAct = new Action(pf, (ActionAST) null);
		blankTextAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, ""));
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(blankTextAct));
		Action realTextAct = new Action(pf, (ActionAST) null);
		realTextAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "x++;"));
		assertFalse(FlatCstOpEmitter.isSkippedFlatOp(realTextAct));
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(new InlineOpGroup(pf, Collections.<SrcOp>singletonList(emptyAct))));
		assertFalse(FlatCstOpEmitter.isSkippedFlatOp(new InlineOpGroup(pf, Collections.<SrcOp>singletonList(realTextAct))));
		assertFalse(FlatCstOpEmitter.hasNonSkippedOps(null));
		assertFalse(FlatCstOpEmitter.hasNonSkippedOps(Collections.<SrcOp>singletonList(emptyAct)));

		RuleFunction progRf = m.file.parser.funcs.get(0);
		EmitContext ctx = new EmitContext(m.file.parser, m.g, progRf, false);
		StringWriter sw = new StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, "\n", -1);
		assertFalse(FlatCstOpEmitter.emitSrcOps(dw, ctx, null, true));
		assertFalse(FlatCstOpEmitter.emitArmBody(dw, ctx, null));

		// CaptureNextTokenType, ThrowNoViableAlt (null ast), OutlinedAltCall (1 arg & 2 args), InlineOpGroup
		FlatCstOpEmitter.emitSrcOp(dw, ctx, new CaptureNextTokenType(pf, "_la"));
		dw.nl();
		FlatCstOpEmitter.emitSrcOp(dw, ctx, new ThrowNoViableAlt(pf, m.g.ast, IntervalSet.of(1)));
		dw.nl();
		FlatCstOpEmitter.emitSrcOp(dw, ctx, new OutlinedAltCall(pf, "_arm0", Collections.singletonList("_localctx")));
		dw.nl();
		FlatCstOpEmitter.emitSrcOp(dw, ctx, new OutlinedAltCall(pf, "_arm1", Arrays.asList("_localctx", "_p")));
		dw.nl();
		FlatCstOpEmitter.emitSrcOp(dw, ctx, new InlineOpGroup(pf, Arrays.<SrcOp>asList(
			emptyAct, new CaptureNextTokenType(pf, "_la"), realTextAct)));
		String rendered = sw.toString();
		assertTrue(rendered.contains("_la = _fc.la1();"));
		assertTrue(rendered.contains("_fc.throwNoViableAlt(getState());"));
		assertTrue(rendered.contains("_arm0_flat(_fc);"));
		assertTrue(rendered.contains("_arm1_flat(_fc, _p);"));

		// UnsupportedFlatOp thrown for unknown SrcOp
		try {
			FlatCstOpEmitter.emitSrcOp(dw, ctx, new SrcOp(pf, null) { });
			fail("Expected UnsupportedFlatOp");
		}
		catch (UnsupportedFlatOp expected) {
			// expected
		}

		// Direct scanLocalNeeds over CaptureNextTokenType, InlineOpGroup, CodeBlockForAlt, Choices
		FlatCstRuleEmitter.LocalNeeds needs = new FlatCstRuleEmitter.LocalNeeds();
		FlatCstRuleEmitter.scanLocalNeeds(null, needs);
		FlatCstRuleEmitter.scanLocalNeeds(Arrays.<SrcOp>asList(
			null, emptyAct, new CaptureNextTokenType(pf, "_la"),
			new CaptureNextTokenType(pf, "_other"),
			new InlineOpGroup(pf, Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_la")))), needs);
		assertTrue(needs.needsLa);

		// Render a rule with an OutlinedAltHelper attached so renderOutlinedAltHelper executes!
		List<SrcOp> helperOps = Arrays.<SrcOp>asList(new CaptureNextTokenType(pf, "_la"), realTextAct);
		progRf.outlinedAltHelpers = Collections.singletonList(
			new OutlinedAltHelper(pf, "_outArm_0", "ProgContext", true, true, true, helperOps));
		List<String> outMethods = new ArrayList<String>();
		FlatCstRuleEmitter.emitRule(m.file.parser, m.g, progRf, outMethods);
		boolean sawOutlined = false;
		for (String method : outMethods) {
			if (method.contains("_outArm_0_flat(") && method.contains("int _p")) {
				sawOutlined = true;
			}
		}
		assertTrue("Expected outlined helper method rendered by FlatCstRuleEmitter", sawOutlined);
	}

	@Test
	public void testIter4SurgicalFlatBroadEligibilityAndEmitterTailBranches() throws Exception {
		// 1) FlatCstBroadEligibilityHelper L116-117 (null Rule in g.rules), L147 (name+Flat collision, args),
		//    L244 (ctx-dep predicate), L361 (PredAST referencing parser ctx & reserved _fc),
		//    L401 (island calling callee that inspects parent -> transitive rejection!)
		String broadG =
			"grammar BroadTail;\n" +
			"start : okCall foo fooFlat ctxPredBad predDollar predDollarComment predRes islandOuter EOF ;\n" +
			"okCall : ID ;\n" +
			"foo : ID ;\n" +
			"fooFlat : ID ;\n" +
			"ctxPredBad : { _localctx != null }? ID ;\n" +
			"predDollar : x=ID { $x != null }? ;\n" +
			"predDollarComment : { true /* $ */ }? ID ;\n" +
			"predRes : { _fc != null }? ID ;\n" +
			"islandOuter returns [int v] : islandLeaf ;\n" +
			"islandLeaf : ID { Object p = _ctx.getParent(); } ;\n" +
			"ID : [a-z]+ ;\n";
		BuiltModel bm = buildModel(broadG, "-flat-cst");
		// Set empty outlinedAltHelpers on okCall -> hits FlatCstBroadEligibilityHelper L268 isEmpty()==true!
		for (RuleFunction rf : bm.file.parser.funcs) {
			if ("okCall".equals(rf.name)) {
				rf.outlinedAltHelpers = Collections.<OutlinedAltHelper>emptyList();
			}
		}
		FlatCstBroadEligibilityHelper.Plan plan =
			FlatCstBroadEligibilityHelper.analyze(bm.g, bm.file.parser.funcs);
		assertTrue(plan.entryEligible.contains("okCall"));
		assertFalse("foo collides with fooFlat -> excluded from entryEligible (L147)",
			plan.entryEligible.contains("foo"));
		assertFalse("ctxPredBad must be rejected (L244)", plan.directEligible.contains("ctxPredBad"));
		assertFalse("predDollar must be rejected (L361)", plan.directEligible.contains("predDollar"));
		assertFalse("predDollarComment must be rejected by $ scan (L361)", plan.directEligible.contains("predDollarComment"));
		assertFalse("predRes must be rejected (L361)", plan.directEligible.contains("predRes"));
		assertFalse("islandOuter calling parent-inspecting leaf must be rejected (L401)",
			plan.bridgeableIslands.contains("islandOuter"));

		// 2) FlatCstEligibilityAnalyzer L119 (empty g.rules), L164 (0-child ast), L212 (ruleRefsInActions only)
		Grammar ruleRefG = loadOnly(
			"grammar RuleRefActOnly;\n" +
			"start : sub { String t = $sub.text; } ;\n" +
			"sub : ID ;\n" +
			"ID : [a-z]+ ;\n");
		FlatCstEligibilityAnalyzer.Result rrRes = FlatCstEligibilityAnalyzer.analyze(ruleRefG);
		assertFalse(rrRes.eligible);
		assertTrue(rrRes.reasons.get(0).detail.contains("embedded action"));

		Rule subRule = ruleRefG.getRule("sub");
		org.antlr.v4.tool.ast.RuleAST savedSubAst = subRule.ast;
		try {
			subRule.ast = new org.antlr.v4.tool.ast.RuleAST(
				new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE, "RULE"));
			assertFalse(FlatCstEligibilityAnalyzer.analyze(ruleRefG).eligible);
		}
		finally {
			subRule.ast = savedSubAst;
		}
		java.util.LinkedHashMap<String, Rule> savedRules = new java.util.LinkedHashMap<String, Rule>(ruleRefG.rules);
		try {
			ruleRefG.rules.clear();
			assertFalse(FlatCstEligibilityAnalyzer.analyze(ruleRefG).eligible);
		}
		finally {
			ruleRefG.rules.putAll(savedRules);
		}

		// 3) FlatCstOpEmitter L434 (MatchSet with setContainsEOF==true, both normal and inverted)
		//    & FlatCstChoiceEmitter L390 (force_atn==true) & L446 (MatchSet does NOT contain all verifiedLook)
		//    & FlatCstRuleEmitter L341 (broad-mode rule with non-empty catch exceptions)
		BuiltModel flatM = buildModel(
			"grammar FlatOpTail;\n" +
			"start : setRule broadCatch EOF ;\n" +
			"setRule : (A | B) | C ;\n" +
			"broadCatch locals [int x] : A ; catch [RecognitionException re] { x = 1; }\n" +
			"A:'a'; B:'b'; C:'c';\n", "-flat-cst");
		RuleFunction setRf = flatM.file.parser.funcs.get(1);
		EmitContext ctx = new EmitContext(flatM.file.parser, flatM.g, setRf, false);
		org.antlr.v4.tool.ast.GrammarAST eofSetAst = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SET, "SET"));
		org.antlr.v4.runtime.atn.BasicState eofSetState = new org.antlr.v4.runtime.atn.BasicState();
		eofSetState.stateNumber = 99;
		IntervalSet eofIv = IntervalSet.of(org.antlr.v4.runtime.Token.EOF);
		eofIv.add(1);
		eofSetState.addTransition(new org.antlr.v4.runtime.atn.SetTransition(eofSetState, eofIv));
		eofSetAst.atnState = eofSetState;
		MatchSet eofMs;
		org.antlr.v4.codegen.model.MatchNotSet eofNotMs;
		flatM.factory.getController().pushCurrentRule(setRf);
		try {
			eofMs = new MatchSet(flatM.factory, eofSetAst);
			eofNotMs = new org.antlr.v4.codegen.model.MatchNotSet(flatM.factory, eofSetAst);
		}
		finally {
			flatM.factory.getController().popCurrentRule();
		}
		StringWriter msSw = new StringWriter();
		DirectJavaWriter msDw = new DirectJavaWriter(msSw, "\n", -1);
		FlatCstOpEmitter.emitSrcOp(msDw, ctx, eofMs);
		msDw.nl();
		FlatCstOpEmitter.emitSrcOp(msDw, ctx, eofNotMs);
		assertTrue(msSw.toString().contains("matchSetEOF("));
		assertTrue(msSw.toString().contains("matchSet("));

		// FlatCstChoiceEmitter L446: MatchSet whose transition set {A} does NOT contain verifiedLook {A, B}
		LL1AltBlock realLl1 = null;
		for (SrcOp op : setRf.code) {
			if (op instanceof LL1AltBlock) realLl1 = (LL1AltBlock) op;
		}
		assertNotNull(realLl1);
		org.antlr.v4.tool.ast.GrammarAST narrowSetAst = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SET, "SET"));
		org.antlr.v4.runtime.atn.BasicState narrowState = new org.antlr.v4.runtime.atn.BasicState();
		narrowState.stateNumber = 100;
		narrowState.addTransition(new org.antlr.v4.runtime.atn.SetTransition(narrowState, IntervalSet.of(1)));
		narrowSetAst.atnState = narrowState;
		MatchSet narrowMs;
		flatM.factory.getController().pushCurrentRule(setRf);
		try {
			narrowMs = new MatchSet(flatM.factory, narrowSetAst);
		}
		finally {
			flatM.factory.getController().popCurrentRule();
		}
		CodeBlockForAlt narrowArm = new CodeBlockForAlt(flatM.factory);
		narrowArm.ops = Collections.<SrcOp>singletonList(narrowMs);
		CodeBlockForAlt cArm = new CodeBlockForAlt(flatM.factory);
		cArm.ops = Collections.<SrcOp>emptyList();
		LL1AltBlock narrowLl1 = new LL1AltBlock(flatM.factory, realLl1.ast, Arrays.asList(narrowArm, cArm));
		narrowLl1.decision = realLl1.decision;
		narrowLl1.altLook = Arrays.asList(new String[] { "A", "B" }, new String[] { "C" });
		StringWriter nSw = new StringWriter();
		FlatCstChoiceEmitter.emitLL1AltBlock(new DirectJavaWriter(nSw, "\n", -1), ctx, narrowLl1);
		assertFalse("Narrow MatchSet must not be marked verified consume", nSw.toString().contains(".consume(100)"));

		// FlatCstChoiceEmitter L390: force_atn == true
		boolean savedForceAtn = flatM.g.tool.force_atn;
		try {
			flatM.g.tool.force_atn = true;
			FlatCstChoiceEmitter.emitLL1AltBlock(new DirectJavaWriter(new StringWriter(), "\n", -1), ctx, narrowLl1);
		}
		finally {
			flatM.g.tool.force_atn = savedForceAtn;
		}

		// FlatCstRuleEmitter L341 (broad plan with rf.exceptions == null)
		RuleFunction broadCatchRf = flatM.file.parser.funcs.get(2);
		FlatCstBroadEligibilityHelper.Plan broadPlan =
			FlatCstBroadEligibilityHelper.analyze(flatM.g, flatM.file.parser.funcs);
		List<org.antlr.v4.codegen.model.ExceptionClause> savedEx = broadCatchRf.exceptions;
		try {
			broadCatchRf.exceptions = null;
			List<String> broadOut = new ArrayList<String>();
			FlatCstRuleEmitter.emitRule(flatM.file.parser, flatM.g, broadCatchRf, broadPlan, broadOut);
			assertFalse(broadOut.isEmpty());
		}
		finally {
			broadCatchRf.exceptions = savedEx;
		}
	}
}
