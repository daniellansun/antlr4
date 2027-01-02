/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.FlatCstCodeGenSupport.UnsupportedFlatOp;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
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
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.parse.ANTLRParser;
import org.junit.Test;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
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
 * Behavioral coverage tests for {@link FlatCstBroadEligibilityHelper} and
 * {@link FlatCstActionLoweringHelper}, exercising rule-level eligibility
 * gates, hybrid-island parent-safety propagation, {@code @leftfactor} worker
 * name sanitization, action-chunk validation, and direct flat-CST emission.
 */
public class TestCovCodegenFlatCstEligibility {

	private static final class ParsedModel {
		final Grammar g;
		final ParserFile file;
		final ParserFactory factory;

		ParsedModel(Grammar g, ParserFile file, ParserFactory factory) {
			this.g = g;
			this.file = file;
			this.factory = factory;
		}
	}

	private static ParsedModel buildModel(String grammarText, String... extraArgs) {
		List<String> args = new ArrayList<String>();
		args.add("-flat-cst");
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
		return new ParsedModel(g, file, pf);
	}

	@Test
	public void testNullLexerContextSuperClassAndNoEntryGuards() {
		FlatCstBroadEligibilityHelper.Plan emptyNull = FlatCstBroadEligibilityHelper.analyze(null, null);
		assertFalse(emptyNull.hasAnyEntry());
		assertEquals("foo", emptyNull.workerName("foo"));

		// Lexer grammar must return empty plan
		Tool t = new Tool();
		GrammarRootAST lexRoot = t.parseGrammarFromString("lexer grammar OnlyLex; ID : [a-z]+ ;");
		Grammar lg = t.createGrammar(lexRoot);
		t.process(lg, false);
		assertFalse(FlatCstBroadEligibilityHelper.analyze(lg, Collections.<RuleFunction>emptyList()).hasAnyEntry());

		// contextSuperClass option disables broad flat-CST
		ParsedModel superCtx = buildModel(
			"grammar CtxSuper;\n" +
			"options { contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"s : ID ;\nID : [a-z]+ ;\n");
		assertFalse(FlatCstBroadEligibilityHelper.analyze(superCtx.g, superCtx.file.parser.funcs).hasAnyEntry());

		// Null funcs list returns empty plan
		assertFalse(FlatCstBroadEligibilityHelper.analyze(superCtx.g, null).hasAnyEntry());

		// Only direct rule has args -> direct non-empty, entryEligible empty!
		ParsedModel argsOnly = buildModel(
			"grammar ArgsOnly;\n" +
			"s[int k] : ID { $k = $k + 1; } ;\n" +
			"ID : [a-z]+ ;\n");
		assertFalse(FlatCstBroadEligibilityHelper.analyze(argsOnly.g, argsOnly.file.parser.funcs).hasAnyEntry());

		// Entry rule name colliding with existing <name>Flat rule is skipped as entry
		ParsedModel nameCollision = buildModel(
			"grammar FlatNameClash;\n" +
			"s : sFlat ;\n" +
			"sFlat : ID ;\n" +
			"ID : [a-z]+ ;\n");
		FlatCstBroadEligibilityHelper.Plan clashPlan =
			FlatCstBroadEligibilityHelper.analyze(nameCollision.g, nameCollision.file.parser.funcs);
		assertFalse(clashPlan.entryEligible.contains("s"));
		assertTrue(clashPlan.entryEligible.contains("sFlat"));

		// Grammar where all rules are ineligible (returns + throws) -> direct.isEmpty()
		ParsedModel allIneligible = buildModel(
			"grammar AllInelig;\n" +
			"a returns [int v] : ID { $v = 1; } ;\n" +
			"b throws RuntimeException : ID ;\n" +
			"ID : [a-z]+ ;\n");
		assertFalse(FlatCstBroadEligibilityHelper.analyze(allIneligible.g, allIneligible.file.parser.funcs).hasAnyEntry());
	}

	@Test
	public void testBroadDirectEligibilityAcceptsSafeHooksAndRejectsUnsafeConstructs() {
		// Safe rule with locals, args callee, @init/@after/finally/catch, read-only token properties, and left-rec
		ParsedModel safe = buildModel(
			"grammar SafeBroad;\n" +
			"prog locals [int n = 0]\n" +
			"  @init { $n = 1; }\n" +
			"  @after { $n = $n + 1; }\n" +
			"  : t=ID helper[$n] expr EOF { int tp = $t.type; String tx = $t.text; int ix = $t.index; $n = tp + ix + (tx != null ? 1 : 0); }\n" +
			"  ;\n" +
			"  catch [RecognitionException re] { $n = -1; }\n" +
			"  finally { $n = $n + 0; }\n" +
			"helper[int a] : ID { int y = $a; } ;\n" +
			"expr : expr '+' expr | ID ;\n" +
			"ID : [a-z]+ ;\n");
		FlatCstBroadEligibilityHelper.Plan safePlan =
			FlatCstBroadEligibilityHelper.analyze(safe.g, safe.file.parser.funcs);
		assertTrue(safePlan.hasAnyEntry());
		assertTrue(safePlan.entryEligible.contains("prog"));
		assertTrue(safePlan.directEligible.contains("helper"));
		assertTrue(safePlan.directEligible.contains("expr"));
		assertTrue(safePlan.readOnlyTokenLabels.containsKey("prog"));
		assertTrue(safePlan.readOnlyTokenLabels.get("prog").contains("t"));

		// Rejections: throws, retvals, ctx-dep sempred, reserved local, rule ref in action, list/rule/lr labels,
		// unsafe @init/finally/catch, unsafe PredAST, unsafe element option
		ParsedModel rejects = buildModel(
			"grammar RejectBroad;\n" +
			"good : ID ;\n" +
			"rThrows throws RuntimeException : ID ;\n" +
			"rRet returns [int x] : ID { $x = 1; } ;\n" +
			"rCtxPred locals [int k = 1] : {$k > 0}? ID ;\n" +
			"rResLocal locals [int _fc = 0] : ID ;\n" +
			"rResLblLocal locals [int _lbl_a = 0] : ID ;\n" +
			"rRuleRefAct : a=good { String s = $a.text; } ;\n" +
			"rListLbl : xs+=ID { Object o = xs; } ;\n" +
			"rLrLbl : a=rLrLbl '+' b=rLrLbl { Object o = a; } | ID ;\n" +
			"rBadInit @init { _ctx.getChildCount(); } : ID ;\n" +
			"rBadFinally : ID ; finally { return; }\n" +
			"rBadCatch : ID ; catch [RecognitionException e] { _fc.toString(); }\n" +
			"rBadPred : {_ctx != null}? ID ;\n" +
			"rBadPredRes : {_fc != null}? ID ;\n" +
			"rBadElemOpt : ID<fail={_ctx}> ;\n" +
			"rBadRetAct : ID { return; } ;\n" +
			"rBadArgCall : callee[_ctx.getChildCount()] ;\n" +
			"callee[int x] : ID ;\n" +
			"ID : [a-z]+ ;\n");
		FlatCstBroadEligibilityHelper.Plan rejPlan =
			FlatCstBroadEligibilityHelper.analyze(rejects.g, rejects.file.parser.funcs);
		assertTrue(rejPlan.directEligible.contains("good"));
		for (String bad : new String[]{
			"rThrows", "rRet", "rCtxPred", "rResLocal", "rResLblLocal", "rRuleRefAct",
			"rListLbl", "rLrLbl", "rBadInit", "rBadFinally", "rBadCatch",
			"rBadPred", "rBadPredRes", "rBadElemOpt", "rBadRetAct", "rBadArgCall"
		}) {
			assertFalse("Rule should not be direct-eligible: " + bad, rejPlan.directEligible.contains(bad));
		}
	}

	@Test
	public void testHybridIslandsTransitiveParentSafetyAndLeftFactorWorkerNames() {
		// Parent-safe island vs locally unsafe islands (getParent / parent / _parentctx / _prevctx /
		// getInvokingContext / Context) in action / @init / finally / catch) vs transitively unsafe island.
		ParsedModel islands = buildModel(
			"grammar HybridIslands;\n" +
			"entrySafe : ID safeIsland ;\n" +
			"entryTransUnsafe : ID midIsland ;\n" +
			"entryArgsIsland : ID argsIsland[1] ;\n" +
			"safeIsland returns [int v] : ID { $v = 42; } ;\n" +
			"midIsland returns [int v] : leafUnsafe { $v = 1; } ;\n" +
			"leafUnsafe returns [int v] : ID { Object p = getParent(); $v = p != null ? 1 : 0; } ;\n" +
			"argsIsland[int x] returns [int v] : ID { $v = $x; } ;\n" +
			"badNamed returns [int v] @init { Object p = _parentctx; } : ID { $v = 1; } ;\n" +
			"badFinally returns [int v] : ID { $v = 1; } ; finally { Object p = _prevctx; }\n" +
			"badCatch returns [int v] : ID { $v = 1; } ; catch [RecognitionException e] { Object p = getInvokingContext(0); }\n" +
			"badCast returns [int v] : ID { Object p = (EntrySafeContext) null; $v = 1; } ;\n" +
			"badParentId returns [int v] : ID { Object p = parent; $v = 1; } ;\n" +
			"badLrIsland : badLrIsland '+' badLrIsland { _ctx.getChildCount(); } | ID ;\n" +
			"ID : [a-z]+ ;\n");
		FlatCstBroadEligibilityHelper.Plan plan =
			FlatCstBroadEligibilityHelper.analyze(islands.g, islands.file.parser.funcs);
		assertTrue("safeIsland must be bridgeable", plan.bridgeableIslands.contains("safeIsland"));
		assertTrue("entrySafe must be entry-eligible via safeIsland", plan.entryEligible.contains("entrySafe"));
		assertFalse("midIsland calls leafUnsafe and must fail transitive parent check",
			plan.bridgeableIslands.contains("midIsland"));
		assertFalse("entryTransUnsafe must not be entry-eligible", plan.entryEligible.contains("entryTransUnsafe"));
		for (String bad : new String[]{
			"leafUnsafe", "argsIsland", "badNamed", "badFinally", "badCatch", "badCast", "badParentId", "badLrIsland"
		}) {
			assertFalse("Should not be a bridgeable island: " + bad, plan.bridgeableIslands.contains(bad));
		}

		// Left-factoring variant worker name allocation + collision disambiguation
		ParsedModel lf = buildModel(
			"grammar LeftFactWorkers;\n" +
			"entry : lfRule | lfRule_1 ;\n" +
			"lfRule : 'a' 'b' | 'a' 'c' ;\n" +
			"lfRule_1 : 'z' ;\n");
		FlatCstBroadEligibilityHelper.Plan lfPlan =
			FlatCstBroadEligibilityHelper.analyze(lf.g, lf.file.parser.funcs);
		assertTrue(lfPlan.hasAnyEntry());
		assertEquals("entry", lfPlan.workerName("entry"));
		assertEquals("lfRule_1", lfPlan.workerName("lfRule_1"));
	}

	@Test
	public void testActionLoweringHelperValidationAndEmissionEdgeCases() throws Exception {
		ParsedModel m = buildModel("grammar Lower;\ns : t=ID | 'z' ;\nID : [a-z]+ ;\n");
		ParserFactory pf = m.factory;
		GrammarAST blockAst = (GrammarAST) m.g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		Set<String> locals = new HashSet<String>(Arrays.asList("k", "arg0"));
		Set<String> roToks = new HashSet<String>(Arrays.asList("t"));
		Set<String> forbidden = new HashSet<String>(Arrays.asList("badLbl"));
		Set<String> usedRo = new LinkedHashSet<String>();

		// 1. validateModelOps / validateOneOp / validateChoiceOp branches
		assertTrue(FlatCstActionLoweringHelper.validateModelOps(null, locals, roToks, forbidden, usedRo));
		assertTrue(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(null), locals, roToks, forbidden, usedRo));

		ActionChunk badChunk = new ActionText(null, "return 1;");
		ActionChunk okChunk = new ActionText(null, "int x = 1;");
		Action badAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		badAct.chunks = Collections.singletonList(badChunk);
		Action okAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		okAct.chunks = Collections.singletonList(okChunk);
		Action emptyAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		emptyAct.chunks = Collections.emptyList();
		assertTrue(FlatCstActionLoweringHelper.validateAction(null, locals, roToks, forbidden, usedRo));
		assertTrue(FlatCstActionLoweringHelper.validateAction(emptyAct, locals, roToks, forbidden, usedRo));
		assertTrue(FlatCstActionLoweringHelper.validateAction(okAct, locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badAct, locals, roToks, forbidden, usedRo));

		// InlineOpGroup + CodeBlockForAlt + LL1AltBlock (preamble, defaultArmAlt, alts)
		InlineOpGroup grpBad = new InlineOpGroup(pf, Collections.<SrcOp>singletonList(badAct));
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(grpBad), locals, roToks, forbidden, usedRo));

		CodeBlockForAlt blk = new CodeBlockForAlt(pf);
		blk.addPreambleOp(badAct);
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(blk), locals, roToks, forbidden, usedRo));

		LL1AltBlock ll1 = new LL1AltBlock(pf, blockAst, Arrays.asList(new CodeBlockForAlt(pf)));
		ll1.preamble = Collections.<SrcOp>singletonList(badAct);
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(ll1), locals, roToks, forbidden, usedRo));
		ll1.preamble = null;
		CodeBlockForAlt defArm = new CodeBlockForAlt(pf);
		defArm.addOp(badAct);
		ll1.defaultArmAlt = defArm;
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(ll1), locals, roToks, forbidden, usedRo));
		ll1.defaultArmAlt = null;
		ll1.alts.get(0).addOp(badAct);
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			Collections.<SrcOp>singletonList(ll1), locals, roToks, forbidden, usedRo));

		// 2. validateChunks across all ActionChunk kinds (valid + rejected)
		ActionTemplate tmpl = new ActionTemplate(null, null);
		List<ActionChunk> validChunks = Arrays.<ActionChunk>asList(
			null,
			tmpl,
			new ActionText(null, "/* ok */"),
			new LocalRef(null, "k"),
			new ArgRef(null, "arg0"),
			new SetAttr(null, "k", Collections.<ActionChunk>singletonList(new ActionText(null, "2"))),
			new TokenPropertyRef_type(null, "t"),
			new TokenPropertyRef_text(null, "t"),
			new TokenPropertyRef_index(null, "t")
		);
		assertTrue(FlatCstActionLoweringHelper.validateChunks(validChunks, locals, roToks, forbidden, usedRo));
		assertTrue(usedRo.contains("t"));

		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ActionText(null, "badLbl.toString()")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new LocalRef(null, "unknownLocal")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ArgRef(null, "unknownArg")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new SetAttr(null, "unknownAttr", Collections.<ActionChunk>singletonList(okChunk))),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new SetAttr(null, "k", Collections.<ActionChunk>singletonList(badChunk))),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_type(null, "missingLbl")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_text(null, "missingLbl")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new TokenPropertyRef_index(null, "missingLbl")),
			locals, roToks, forbidden, usedRo));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			Collections.<ActionChunk>singletonList(new ThisRulePropertyRef_ctx(null, "s")),
			locals, roToks, forbidden, usedRo));

		// 3. emitFlatChunks (null, all valid chunks, and UnsupportedFlatOp throw)
		StringWriter sw = new StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, 72);
		FlatCstBroadEligibilityHelper.emitFlatChunks(dw, null);
		FlatCstBroadEligibilityHelper.emitFlatChunks(dw, validChunks);
		String emitted = sw.toString();
		assertTrue(emitted.contains("k = 2;"));
		assertTrue(emitted.contains("nodeTokenType(_fc, _lbl_t)"));
		assertTrue(emitted.contains("nodeTokenText(_fc, _lbl_t)"));
		assertTrue(emitted.contains("nodeTokenIndex(_fc, _lbl_t)"));

		try {
			FlatCstBroadEligibilityHelper.emitFlatChunks(dw,
				Collections.<ActionChunk>singletonList(new ThisRulePropertyRef_ctx(null, "s")));
			fail("Expected UnsupportedFlatOp for ThisRulePropertyRef_ctx");
		}
		catch (UnsupportedFlatOp expected) {
			// expected fail-closed signal
		}

		// 4. emitHybridIslandCall & emitLabelCaptureIfNeeded
		StringWriter swIsland = new StringWriter();
		DirectJavaWriter dwIsland = new DirectJavaWriter(swIsland, 72);
		FlatCstBroadEligibilityHelper.emitHybridIslandCall(dwIsland, "safeIsland", 42);
		assertTrue(swIsland.toString().contains("spliceSubtree(_fc, safeIsland())"));
		assertTrue(swIsland.toString().contains("drainSpineErrors"));

		RuleFunction sRf = m.file.parser.funcs.get(0);
		FlatCstBroadEligibilityHelper.Plan emptyPlan = new FlatCstBroadEligibilityHelper.Plan(
			Collections.<String>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(),
			Collections.<String>emptySet(), Collections.<String, String>emptyMap(),
			Collections.<String, Set<String>>emptyMap());
		FlatCstBroadEligibilityHelper.Plan roPlan = new FlatCstBroadEligibilityHelper.Plan(
			Collections.<String>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(),
			Collections.<String>emptySet(), Collections.<String, String>emptyMap(),
			Collections.singletonMap(sRf.name, roToks));
		FlatCstRuleEmitter.EmitContext emptyCtx = new FlatCstRuleEmitter.EmitContext(
			m.file.parser, m.g, sRf, false, emptyPlan);
		FlatCstRuleEmitter.EmitContext roCtx = new FlatCstRuleEmitter.EmitContext(
			m.file.parser, m.g, sRf, false, roPlan);
		LabeledOp emptyLabeled = new LabeledOp() {
			@Override public List<Decl> getLabels() { return Collections.emptyList(); }
		};
		final List<Decl> mixedDecls = Arrays.<Decl>asList(new TokenDecl(pf, "other"), new TokenDecl(pf, "t"));
		LabeledOp matchingLabeled = new LabeledOp() {
			@Override public List<Decl> getLabels() { return mixedDecls; }
		};
		StringWriter swCap = new StringWriter();
		DirectJavaWriter dwCap = new DirectJavaWriter(swCap, 72);
		FlatCstBroadEligibilityHelper.emitLabelCaptureIfNeeded(dwCap, emptyCtx, matchingLabeled);
		FlatCstBroadEligibilityHelper.emitLabelCaptureIfNeeded(dwCap, roCtx, null);
		FlatCstBroadEligibilityHelper.emitLabelCaptureIfNeeded(dwCap, roCtx, emptyLabeled);
		assertEquals("", swCap.toString());
		FlatCstBroadEligibilityHelper.emitLabelCaptureIfNeeded(dwCap, roCtx, matchingLabeled);
		assertTrue(swCap.toString().contains("_lbl_t = "));
		assertFalse(swCap.toString().contains("_lbl_other"));

		// Reserved-local helpers
		assertTrue(FlatCstActionLoweringHelper.isReservedLocal("_lbl_x"));
		assertTrue(FlatCstActionLoweringHelper.isReservedLocal("_fc"));
		assertFalse(FlatCstActionLoweringHelper.isReservedLocal("myVar"));
		assertTrue(FlatCstActionLoweringHelper.containsAnyReserved("int x = _lbl_a;"));
		assertTrue(FlatCstActionLoweringHelper.containsAnyReserved("_spBase + 1"));
		assertFalse(FlatCstActionLoweringHelper.containsAnyReserved("normalIdent + 1"));
	}

	@Test
	public void testBroadEligibilityFlatEligibilityAndGreenCstDeepBranches() {
		// 1) Broad & strict eligibility: ruleRefsInActions (L 254, L 284!), throws, retvals,
		//    ctx-dep preds, local/label collision, LeftRecursiveRule ref labels, element options,
		//    reserved locals (_parentctx/_inv/_recMark), @init/@after/catch/finally, cyclic islands
		String richG =
			"grammar BroadAndStrictDeep;\n" +
			"start : okRule refRule throwsRule retRule ctxPredRule lblLocalRule lrRule hookRule cycA badPred EOF ;\n" +
			"okRule : ID ;\n" +
			"refRule : sub { String s = $sub.text; } ;\n" +
			"sub : ID ;\n" +
			"throwsRule throws RuntimeException : ID ;\n" +
			"retRule returns [int v] : ID { $v = 1; } ;\n" +
			"ctxPredRule locals [int k] : {$k > 0}? ID | ID ;\n" +
			"lblLocalRule locals [int k] : t=ID { int y = _inv + _recMark + _parentctx.getRuleIndex(); } ;\n" +
			"lrRule : <assoc=right> a=lrRule '+' b=lrRule | ID ;\n" +
			"hookRule @init { int a = 1; } @after { int b = 2; } : ID ; catch [RuntimeException e] { int c = _ctx.getRuleIndex(); } finally { int d = 3; }\n" +
			"cycA : ID cycB { Object p = getParent(); } ;\n" +
			"cycB : ID cycA | ID ;\n" +
			"badPred : { _fc != null }? ID | ID ;\n" +
			"ID : [a-z]+ ;\n";
		ParsedModel rm = buildModel(richG);

		// Strict FlatCstEligibilityAnalyzer guards + MAX_FLAT_RULES overflow (L 129-130!)
		assertFalse(FlatCstEligibilityAnalyzer.analyze(null).eligible);
		Tool quietTool = new Tool();
		quietTool.removeListeners();
		quietTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		LexerGrammar lg = (LexerGrammar) quietTool.createGrammar(
			quietTool.parseGrammarFromString("lexer grammar LOnly; A : 'a';"));
		assertFalse(FlatCstEligibilityAnalyzer.analyze(lg).eligible);
		assertFalse(FlatCstEligibilityAnalyzer.analyze(rm.g).eligible);

		// Broad eligibility guards: null/lexer/null-atn/empty-rules/null-funcs/contextSuperClass/MAX_FLAT_RULES
		assertTrue(FlatCstBroadEligibilityHelper.analyze(null, rm.file.parser.funcs).entryEligible.isEmpty());
		assertTrue(FlatCstBroadEligibilityHelper.analyze(lg, rm.file.parser.funcs).entryEligible.isEmpty());
		assertTrue(FlatCstBroadEligibilityHelper.analyze(rm.g, null).entryEligible.isEmpty());

		FlatCstBroadEligibilityHelper.Plan richPlan =
			FlatCstBroadEligibilityHelper.analyze(rm.g, rm.file.parser.funcs);
		assertTrue("okRule should be direct-eligible", richPlan.directEligible.contains("okRule"));
		assertFalse("refRule with ruleRefsInActions must NOT be direct-eligible (L 254/284)",
			richPlan.directEligible.contains("refRule"));
		assertFalse("throwsRule must NOT be direct-eligible", richPlan.directEligible.contains("throwsRule"));
		assertFalse("retRule must NOT be direct-eligible", richPlan.directEligible.contains("retRule"));
		assertFalse("ctxPredRule must NOT be direct-eligible", richPlan.directEligible.contains("ctxPredRule"));
		assertFalse("badPred must NOT be direct-eligible", richPlan.directEligible.contains("badPred"));

		// Synthetic mutations (always restored in finally) for MAX_FLAT_RULES (L 129-130, L 99),
		// null Rule entry (L 117), r.index >= MAX_FLAT_RULES (L 235), and null/invalid ATN state (L 488, L 508, L 515)
		OrderedHashMap<String, Rule> origRules = rm.g.rules;
		Rule okRule = rm.g.getRule("okRule");
		int origOkIndex = okRule.index;
		ATN origAtn = rm.g.atn;
		int origAtnStatesSize = origAtn.states.size();
		try {
			// Exceed MAX_FLAT_RULES cleanly via size() override
			OrderedHashMap<String, Rule> hugeRules = new OrderedHashMap<String, Rule>() {
				@Override public int size() { return FlatCstEligibilityAnalyzer.MAX_FLAT_RULES + 1; }
			};
			hugeRules.putAll(origRules);
			rm.g.rules = hugeRules;
			FlatCstEligibilityAnalyzer.Result overRes = FlatCstEligibilityAnalyzer.analyze(rm.g);
			assertFalse(overRes.eligible);
			assertTrue(overRes.reasons.get(0).detail.contains("exceeds FlatCst 16-bit limit"));
			assertTrue(FlatCstBroadEligibilityHelper.analyze(rm.g, rm.file.parser.funcs).entryEligible.isEmpty());

			// Empty rules & null ATN
			rm.g.rules = new OrderedHashMap<String, Rule>();
			assertFalse(FlatCstEligibilityAnalyzer.analyze(rm.g).eligible);
			assertTrue(FlatCstBroadEligibilityHelper.analyze(rm.g, rm.file.parser.funcs).entryEligible.isEmpty());
			rm.g.rules = origRules;
			rm.g.atn = null;
			assertFalse(FlatCstEligibilityAnalyzer.analyze(rm.g).eligible);
			assertTrue(FlatCstBroadEligibilityHelper.analyze(rm.g, rm.file.parser.funcs).entryEligible.isEmpty());
			rm.g.atn = origAtn;

			// Null rule in map & r.index >= MAX_FLAT_RULES for FlatCstEligibilityAnalyzer;
			// null/bad/out-of-range ATN states for BOTH FlatCstEligibilityAnalyzer & FlatCstBroadEligibilityHelper (L 488, L 507-508, L 515)
			BasicState badState = new BasicState(); badState.ruleIndex = -1;
			BasicState hiIdxState = new BasicState(); hiIdxState.ruleIndex = 9999; // hits s.ruleIndex >= names.length -> L 508!
			RuleStartState badTarget = new RuleStartState(); badTarget.ruleIndex = -1;
			RuleStartState hiTarget = new RuleStartState(); hiTarget.ruleIndex = 9999;
			BasicState callerWithBadTarget = new BasicState(); callerWithBadTarget.ruleIndex = 0;
			callerWithBadTarget.addTransition(new RuleTransition(badTarget, -1, 0, badState));
			callerWithBadTarget.addTransition(new RuleTransition(hiTarget, 9999, 0, badState));
			origAtn.states.add(null);
			origAtn.states.add(badState);
			origAtn.states.add(hiIdxState);
			origAtn.states.add(callerWithBadTarget);

			OrderedHashMap<String, Rule> withNull = new OrderedHashMap<String, Rule>();
			withNull.putAll(origRules);
			withNull.put("__nullRule", null);
			rm.g.rules = withNull;
			okRule.index = FlatCstEligibilityAnalyzer.MAX_FLAT_RULES + 5;
			FlatCstEligibilityAnalyzer.Result overIdxRes = FlatCstEligibilityAnalyzer.analyze(rm.g);
			assertFalse(overIdxRes.eligible);
			rm.g.rules = origRules;
			okRule.index = origOkIndex;

			// Rule with null attribute in args (L 476) & null/bad ATN states in FlatCstBroadEligibilityHelper (L 508, L 515)
			AttributeDict badDict = new AttributeDict();
			badDict.attributes.put("nullAttr", null);
			okRule.args = badDict;
			FlatCstBroadEligibilityHelper.Plan mutatedPlan =
				FlatCstBroadEligibilityHelper.analyze(rm.g, rm.file.parser.funcs);
			assertFalse("Rule with null arg attribute must be excluded",
				mutatedPlan.directEligible.contains("okRule"));
			okRule.args = null;
		}
		finally {
			rm.g.rules = origRules;
			okRule.index = origOkIndex;
			okRule.args = null;
			rm.g.atn = origAtn;
			while (origAtn.states.size() > origAtnStatesSize) {
				origAtn.states.remove(origAtn.states.size() - 1);
			}
		}

		// 2) GreenCstCodeGenSupport deep branches (L 56, 61, 74, 83, 112-126, 139-151, 163-181)
		GreenCstCodeGenSupport.populateGreenCst(null, rm.g, rm.file.parser);
		GreenCstCodeGenSupport.populateGreenCst(rm.factory, null, rm.file.parser);
		GreenCstCodeGenSupport.populateGreenCst(rm.factory, rm.g, null);
		GreenCstCodeGenSupport.populateGreenCst(rm.factory, lg, rm.file.parser);

		// Grammar with <r>Flat collision (ignored for GreenCst! L 144), two forward-only allow-listed predicates (L 126),
		// and a left-recursive rule (isSyntheticLeftRecPreambleAction!)
		String greenOkG =
			"grammar GreenOkAndFlatCollide;\n" +
			"start : s sFlat e EOF ;\n" +
			"s : {_input.LA(1) == ID}? ID | {_input.LA(1) == NUM}? NUM ;\n" +
			"sFlat : ID ;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ; NUM : [0-9]+ ;\n";
		ParsedModel gm = buildModel(greenOkG);
		gm.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(gm.factory, gm.g, gm.file.parser);
		assertNotNull("Grammar with <r>Flat collision & allow-listed preds must still emit GreenCst",
			gm.file.parser.flatCstMethods);
		assertFalse(gm.file.parser.flatCstMethods.isEmpty());

		// Empty parser.funcs -> emitted.isEmpty() (L 83 false) and null parser.funcs (L 56)
		List<RuleFunction> origFuncs = gm.file.parser.funcs;
		ATN origGmAtn = gm.g.atn;
		try {
			gm.file.parser.funcs = null;
			GreenCstCodeGenSupport.populateGreenCst(gm.factory, gm.g, gm.file.parser);
			gm.file.parser.funcs = Collections.emptyList();
			gm.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(gm.factory, gm.g, gm.file.parser);
			assertNull(gm.file.parser.flatCstMethods);
			gm.file.parser.funcs = origFuncs;

			// Non-left-rec grammar with g.atn == null -> FlatCstEligibilityAnalyzer returns eligible=false with empty reasons -> L 151!
			ParsedModel simpleGreenM = buildModel("grammar SimpleNullAtn;\ns : ID ;\nID : [a-z]+ ;\n");
			ATN origSimpleAtn = simpleGreenM.g.atn;
			try {
				simpleGreenM.g.atn = null;
				simpleGreenM.file.parser.flatCstMethods = null;
				GreenCstCodeGenSupport.populateGreenCst(simpleGreenM.factory, simpleGreenM.g, simpleGreenM.file.parser);
				assertNull("Ineligible null-ATN grammar must skip GreenCst via L 151",
					simpleGreenM.file.parser.flatCstMethods);
			}
			finally {
				simpleGreenM.g.atn = origSimpleAtn;
			}

			// Grammar-level contextSuperClass reason (reason.ruleName == null at L 145!)
			ParsedModel superM = buildModel(
				"grammar GreenSuper;\noptions { contextSuperClass = Object; }\ns : ID ;\nID : [a-z]+ ;\n");
			superM.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(superM.factory, superM.g, superM.file.parser);
			assertNull(superM.file.parser.flatCstMethods);

			// Action containing _gc (L 120) and non-BlockStartState entry on LeftRecursiveRule (L 181)
			ParsedModel gcRefM = buildModel("grammar GreenGcRef;\ns : { int x = _gc; } ID ;\nID : [a-z]+ ;\n");
			gcRefM.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(gcRefM.factory, gcRefM.g, gcRefM.file.parser);
			assertNull(gcRefM.file.parser.flatCstMethods);

			Rule lr = gm.g.getRule("e");
			assertTrue(lr instanceof LeftRecursiveRule);
			RuleStartState lrStart = gm.g.atn.ruleToStartState[lr.index];
			ATNState origTarget = lrStart.transition(0).target;
			try {
				ActionAST emptyAct = new ActionAST(new org.antlr.runtime.CommonToken(ANTLRParser.ACTION, "{}"));
				BasicState directEntry = new BasicState();
				emptyAct.atnState = directEntry;
				lrStart.transition(0).target = directEntry;
				lr.actions.add(null);
				lr.actions.add(emptyAct);
				gm.file.parser.flatCstMethods = null;
				GreenCstCodeGenSupport.populateGreenCst(gm.factory, gm.g, gm.file.parser);
				lr.actions.remove(lr.actions.size() - 1);
				lr.actions.remove(lr.actions.size() - 1);
			}
			finally {
				lrStart.transition(0).target = origTarget;
			}
		}
		finally {
			gm.file.parser.funcs = origFuncs;
			gm.g.atn = origGmAtn;
		}
	}

	@Test
	public void testBroadEligibilityGreenAndFlatGuardsIter3() throws Exception {
		// 1) GreenCstCodeGenSupport: r.actions==null, null action/text, <r>Flat allowed under -green-cst,
		//    and isSyntheticLeftRecPreambleAction edge guards (moved from TestCovCodegenIter4FlatAndGreen)
		ParsedModel greenFlatCol = buildModel("grammar GreenOk; r : A ; rFlat : A ; A : 'a' ;");
		greenFlatCol.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(greenFlatCol.factory, greenFlatCol.g, greenFlatCol.file.parser);
		assertNotNull(greenFlatCol.file.parser.flatCstMethods);

		Rule gr = greenFlatCol.g.getRule("r");
		List<ActionAST> savedGrActs = gr.actions;
		try {
			gr.actions = null;
			greenFlatCol.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(greenFlatCol.factory, greenFlatCol.g, greenFlatCol.file.parser);
			assertNotNull(greenFlatCol.file.parser.flatCstMethods);

			ActionAST nullTxtAct = new ActionAST(new org.antlr.runtime.CommonToken(ANTLRParser.ACTION, null));
			gr.actions = Arrays.asList(null, nullTxtAct);
			greenFlatCol.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(greenFlatCol.factory, greenFlatCol.g, greenFlatCol.file.parser);
			assertNull(greenFlatCol.file.parser.flatCstMethods);
		}
		finally {
			gr.actions = savedGrActs;
		}

		ParsedModel lrGreen = buildModel("grammar LrGreenEdge; e : e '+' e | A ; A : 'a' ;");
		LeftRecursiveRule lrE = (LeftRecursiveRule) lrGreen.g.getRule("e");
		RuleStartState origRs = lrGreen.g.atn.ruleToStartState[lrE.index];
		int origIdx = lrE.index;
		try {
			lrE.index = -1;
			lrGreen.file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);

			lrE.index = origIdx;
			lrGreen.g.atn.ruleToStartState[origIdx] = null;
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);

			RuleStartState emptyRs = new RuleStartState();
			emptyRs.isPrecedenceRule = true;
			lrGreen.g.atn.ruleToStartState[origIdx] = emptyRs;
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);

			org.antlr.v4.runtime.atn.BlockStartState emptyBlk = new org.antlr.v4.runtime.atn.BasicBlockStartState();
			emptyRs.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(emptyBlk));
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);

			emptyBlk.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(new BasicState()));
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);

			lrE.index = 999;
			GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
			assertNull(lrGreen.file.parser.flatCstMethods);
			lrE.index = origIdx;
			RuleStartState[] savedArr = lrGreen.g.atn.ruleToStartState;
			try {
				lrGreen.g.atn.ruleToStartState = null;
				GreenCstCodeGenSupport.populateGreenCst(lrGreen.factory, lrGreen.g, lrGreen.file.parser);
				assertNull(lrGreen.file.parser.flatCstMethods);
			}
			finally {
				lrGreen.g.atn.ruleToStartState = savedArr;
			}
		}
		finally {
			lrE.index = origIdx;
			lrGreen.g.atn.ruleToStartState[origIdx] = origRs;
		}

		// 2) FlatCstCodeGenSupport & FlatCstBroadEligibilityHelper remaining branches
		FlatCstCodeGenSupport.populateFlatCst(greenFlatCol.factory, greenFlatCol.g, null);
		List<RuleFunction> savedFuncs = greenFlatCol.file.parser.funcs;
		try {
			greenFlatCol.file.parser.funcs = null;
			FlatCstCodeGenSupport.populateFlatCst(greenFlatCol.factory, greenFlatCol.g, greenFlatCol.file.parser);
			assertNull(greenFlatCol.file.parser.flatCstMethods);
		}
		finally {
			greenFlatCol.file.parser.funcs = savedFuncs;
		}

		// FlatCstBroadEligibilityHelper L96 (empty rules map / null rules), L147 (retvals != null, RULE_VARIANT_DELIMITER),
		// L268 (outlinedAltHelpers non-empty with empty locals & empty roTokenLabels -> true),
		// L312 (leftRecursiveRuleRefLabels tuple with null text), L361 (safe PredAST), L515 (RuleTransition with target==null)
		ParsedModel bm = buildModel(
			"grammar BroadIter3;\n" +
			"start : cleanOut | retRule | e ;\n" +
			"cleanOut : A ;\n" +
			"retRule returns [int v] : A ;\n" +
			"e : lhs=e '+' e | A ;\n" +
			"A : 'a' ;\n");
		Rule cleanR = bm.g.getRule("cleanOut");
		LeftRecursiveRule lrBm = (LeftRecursiveRule) bm.g.getRule("e");
		RuleFunction cleanRf = null;
		for (RuleFunction rf : bm.file.parser.funcs) {
			if ("cleanOut".equals(rf.name)) cleanRf = rf;
		}
		assertNotNull(cleanRf);

		// Safe PredAST (L361 false branch) + null-text leftRec label (L312) + outlined helper with no locals/roLabels (L268 true)
		// + RuleTransition with null target (L515)
		org.antlr.v4.tool.ast.PredAST safePred = new org.antlr.v4.tool.ast.PredAST(
			new org.antlr.runtime.CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		List<ActionAST> savedCleanActs = cleanR.actions;
		List<org.antlr.v4.codegen.model.OutlinedAltHelper> savedOut = cleanRf.outlinedAltHelpers;
		BasicState nullTgtState = new BasicState();
		nullTgtState.ruleIndex = cleanR.index;
		RuleTransition nullTgtTr = new RuleTransition(bm.g.atn.ruleToStartState[0], 0, 0, new BasicState());
		nullTgtTr.target = null;
		nullTgtState.addTransition(nullTgtTr);
		bm.g.atn.states.add(nullTgtState);
		org.antlr.v4.runtime.misc.Tuple2<GrammarAST, String> nullNameTuple =
			org.antlr.v4.runtime.misc.Tuple.create(
				new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ID, null)), "e");
		lrBm.leftRecursiveRuleRefLabels.add(nullNameTuple);
		try {
			cleanR.actions = Collections.<ActionAST>singletonList(safePred);
			cleanRf.outlinedAltHelpers = Collections.singletonList(
				new org.antlr.v4.codegen.model.OutlinedAltHelper(
					bm.factory, "_h", "CleanOutContext", false, false, false, Collections.<SrcOp>emptyList()));
			FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(bm.g, bm.file.parser.funcs);
			assertTrue(plan.directEligible.contains("cleanOut"));
			assertFalse(plan.entryEligible.contains("retRule"));

			// Rule name with RULE_VARIANT_DELIMITER (L147)
			Rule delimR = new Rule(bm.g, "cleanOut$v", cleanR.ast, 1);
			delimR.index = cleanR.index;
			bm.g.rules.put("cleanOut$v", delimR);
			RuleFunction delimRf = new RuleFunction(bm.factory, delimR);
			delimRf.code = Collections.<SrcOp>emptyList();
			List<RuleFunction> withDelim = new ArrayList<RuleFunction>(bm.file.parser.funcs);
			withDelim.add(delimRf);
			try {
				FlatCstBroadEligibilityHelper.Plan pDelim = FlatCstBroadEligibilityHelper.analyze(bm.g, withDelim);
				assertFalse(pDelim.entryEligible.contains("cleanOut$v"));
			}
			finally {
				bm.g.rules.remove("cleanOut$v");
			}

			// Empty rules map (L96)
			OrderedHashMap<String, Rule> savedRules = bm.g.rules;
			try {
				bm.g.rules = new OrderedHashMap<String, Rule>();
				assertFalse(FlatCstBroadEligibilityHelper.analyze(bm.g, bm.file.parser.funcs).hasAnyEntry());
				bm.g.rules = null;
				assertFalse(FlatCstBroadEligibilityHelper.analyze(bm.g, bm.file.parser.funcs).hasAnyEntry());
			}
			finally {
				bm.g.rules = savedRules;
			}
		}
		finally {
			cleanR.actions = savedCleanActs;
			cleanRf.outlinedAltHelpers = savedOut;
			lrBm.leftRecursiveRuleRefLabels.remove(nullNameTuple);
			bm.g.atn.states.remove(nullTgtState);
		}
	}
}
