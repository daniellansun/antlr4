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
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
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
}
