/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.semantics.GrammarPerfLinter;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Eligibility matrix and {@code PL204} {@code -perf-lint} diagnostic tests for
 * {@link FlatCstEligibilityAnalyzer} and {@link Target#supportsFlatCst()}.
 */
public class TestFlatCstEligibility {

	private static Grammar loadAndProcess(String grammarText) {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors", 0, tool.getNumErrors());
		return g;
	}

	@Test
	public void testTargetFlagsDefaultFalseAndCliOptIn() {
		Tool defaultTool = new Tool();
		assertFalse("Tool.gen_flat_cst must default to false", defaultTool.gen_flat_cst);

		Tool optInTool = new Tool(new String[]{ "-flat-cst" });
		assertTrue("Tool -flat-cst must enable gen_flat_cst", optInTool.gen_flat_cst);

		Grammar gDefault = loadAndProcess("grammar Pure;\nr : ID ;\nID : [a-z]+ ;\n");
		CodeGenerator defaultGen = new CodeGenerator(gDefault);
		assertFalse("JavaTarget.supportsFlatCst() must default to false",
			defaultGen.getTarget().supportsFlatCst());

		Target base = new Target(defaultGen, "Test") {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) {}
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator cg, String l, boolean q) { return l; }
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		};
		assertFalse("Target.supportsFlatCst() must default to false", base.supportsFlatCst());

		gDefault.tool.gen_flat_cst = true;
		assertTrue("JavaTarget.supportsFlatCst() must activate when -flat-cst is enabled",
			defaultGen.getTarget().supportsFlatCst());
		assertFalse("Non-Java Target.supportsFlatCst() must stay false even with -flat-cst",
			base.supportsFlatCst());
	}

	@Test
	public void testPureGrammarsIncludingJavaAndGroovyLikeAreEligible() throws Exception {
		String pure =
			"grammar PureLr;\n" +
			"@members { int count; }\n" +
			"prog : expr+ EOF ;\n" +
			"expr : expr '*' expr # Mul\n" +
			"     | expr '+' expr # Add\n" +
			"     | x=ID { count++; } # Id\n" +
			"     | INT # Int\n" +
			"     ;\n" +
			"ID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		FlatCstEligibilityAnalyzer.Result rPure = FlatCstEligibilityAnalyzer.analyze(loadAndProcess(pure));
		assertTrue("Pure left-recursive grammar with non-context action must be eligible: " + rPure.reasons,
			rPure.eligible);
		assertTrue(rPure.reasons.isEmpty());

		// Real benchmark grammars: Java.g4 and GroovyLike.g4 must both be eligible!
		for (String rel : new String[]{
			"perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4",
			"perf-testsuite/src/org/antlr/v4/test/runtime/java/api/GroovyLike.g4",
			"tool/test/org/antlr/v4/test/tool/Java.g4"
		}) {
			File f = new File(rel);
			if (!f.exists()) {
				f = new File("..", rel);
			}
			String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
			FlatCstEligibilityAnalyzer.Result res = FlatCstEligibilityAnalyzer.analyze(loadAndProcess(src));
			assertTrue(rel + " must be FlatCst-eligible, got: " + res.reasons, res.eligible);
		}
	}

	@Test
	public void testDisqualificationMatrixAndPL204Diagnostics() {
		// 1. Null and lexer grammars
		assertFalse(FlatCstEligibilityAnalyzer.analyze(null).eligible);
		Grammar lex = loadAndProcess("lexer grammar OnlyLex;\nID : [a-z]+ ;\n");
		assertFalse(FlatCstEligibilityAnalyzer.analyze(lex).eligible);

		// 2. Grammar with contextSuperClass + every per-rule disqualifier
		String bad =
			"grammar Disqualified;\n" +
			"options { contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"@members { boolean ok() { return true; } }\n" +
			"s : rArgs[1] | rLocals | rRet | rInit | rAfter | rCatch | rFinally\n" +
			"  | rCtxPred | rReservedPred | rDollarAct | rRawCtxAct | rLabelAct | rLrLabelAct | rOptFail | rReturnAct | rCollide | rCollideFlat | rClean ;\n" +
			"rArgs[int x] : ID ;\n" +
			"rLocals locals [int y = 0] : ID ;\n" +
			"rRet returns [int z] : ID ;\n" +
			"rInit @init { int a = 1; } : ID ;\n" +
			"rAfter @after { int a = 1; } : ID ;\n" +
			"rCatch : ID ; catch [RecognitionException re] { }\n" +
			"rFinally : ID ; finally { }\n" +
			"rCtxPred locals [int k = 1] : {$k > 0}? ID ;\n" +
			"rReservedPred : {_fc != null || _inv >= 0}? ID ;\n" +
			"rDollarAct : ID { String s = $ID.text; } ;\n" +
			"rRawCtxAct : ID { Object c = _localctx; } ;\n" +
			"rLabelAct : lbl=ID { Object t = lbl; } ;\n" +
			"rLrLabelAct : lhs=rLrLabelAct '+' rLrLabelAct { Object o = lhs; } | ID ;\n" +
			"rOptFail : {ok()}?<fail={$ctx.toString()}> ID ;\n" +
			"rReturnAct : ID { if (ok()) return null; } ;\n" +
			"rCollide : ID ;\n" +
			"rCollideFlat : ID ;\n" +
			"rClean : ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";

		Grammar g = loadAndProcess(bad);
		FlatCstEligibilityAnalyzer.Result res = FlatCstEligibilityAnalyzer.analyze(g);
		assertFalse("Disqualified grammar must not be eligible", res.eligible);

		List<String> lint = GrammarPerfLinter.analyze(g);
		assertHasLint(lint, "PL204", "grammar Disqualified", "contextSuperClass");
		assertHasLint(lint, "PL204", "rule rArgs", "declares arguments");
		assertHasLint(lint, "PL204", "rule rLocals", "declares locals");
		assertHasLint(lint, "PL204", "rule rRet", "declares returns");
		assertHasLint(lint, "PL204", "rule rInit", "@init action");
		assertHasLint(lint, "PL204", "rule rAfter", "@after action");
		assertHasLint(lint, "PL204", "rule rCatch", "catch exception handler");
		assertHasLint(lint, "PL204", "rule rFinally", "finally action");
		assertHasLint(lint, "PL204", "rule rCtxPred", "context-dependent semantic predicate");
		assertHasLint(lint, "PL204", "rule rReservedPred", "context-dependent semantic predicate");
		assertHasLint(lint, "PL204", "rule rDollarAct", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rRawCtxAct", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rLabelAct", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rLrLabelAct", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rOptFail", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rReturnAct", "embedded action referencing parser context");
		assertHasLint(lint, "PL204", "rule rCollide", "collides with rule 'rCollideFlat'");
		assertFalse("Clean rule rClean must not emit PL204", anyMatches(lint, "PL204", "rule rClean"));

		// 3. Bit-packing capacity bounds (16-bit rule index & 14-bit alt count)
		Grammar cap = loadAndProcess("grammar CapTest;\nr : ID ;\nID : [a-z]+ ;\n");
		org.antlr.v4.tool.Rule ruleR = cap.getRule("r");
		ruleR.index = FlatCstEligibilityAnalyzer.MAX_FLAT_RULES;
		ruleR.numberOfAlts = FlatCstEligibilityAnalyzer.MAX_FLAT_ALTS + 1;
		FlatCstEligibilityAnalyzer.Result capRes = FlatCstEligibilityAnalyzer.analyze(cap);
		assertFalse("Overflowing rule index and alt count must disqualify grammar", capRes.eligible);
		assertEquals(1, capRes.reasons.size());
		assertTrue(capRes.reasons.get(0).detail.contains("16-bit limit"));
		assertTrue(capRes.reasons.get(0).detail.contains("14-bit limit"));
	}

	private static void assertHasLint(List<String> lines, String... needles) {
		assertTrue("Missing expected lint line " + java.util.Arrays.toString(needles) + " in:\n" + lines,
			anyMatches(lines, needles));
	}

	private static boolean anyMatches(List<String> lines, String... needles) {
		for (String line : lines) {
			boolean ok = true;
			for (String n : needles) {
				if (!line.contains(n)) {
					ok = false;
					break;
				}
			}
			if (ok) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testFlatCstEligibilityBroadHelperActionLoweringAndSupportEdgeBranches() throws Exception {
		// 1. FlatCstEligibilityAnalyzer deep branch matrix
		Grammar baseG = loadAndProcess(
			"grammar FlatEligEdges;\n" +
			"r : a=ID sub { $sub.text; } ;\n" +
			"sub : ID ;\n" +
			"rThrows throws RuntimeException : ID ;\n" +
			"lr : x=lr '+' lr | ID ;\n" +
			"ID : [a-z]+ ;\n");
		assertFalse(FlatCstEligibilityAnalyzer.analyze(baseG).eligible);

		// Null/empty grammar guards & rule field null/empty combinations
		Grammar emptyG = loadAndProcess("grammar EmptyG; s : ID ; ID : [a-z]+ ;");
		org.antlr.v4.runtime.atn.ATN origAtn = emptyG.atn;
		try {
			emptyG.atn = null;
			assertFalse(FlatCstEligibilityAnalyzer.analyze(emptyG).eligible);
		}
		finally {
			emptyG.atn = origAtn;
		}
		org.antlr.v4.tool.Rule sRule = emptyG.getRule("s");
		java.util.Map<String, org.antlr.v4.tool.ast.ActionAST> origNamed = sRule.namedActions;
		java.util.List<org.antlr.v4.tool.ast.GrammarAST> origExcs = sRule.exceptions;
		org.antlr.v4.tool.Alternative[] origAlts = sRule.alt;
		java.util.List<org.antlr.v4.tool.ast.ActionAST> origActs = sRule.actions;
		try {
			sRule.namedActions = null;
			sRule.exceptions = null;
			sRule.alt = null;
			sRule.actions = null;
			assertTrue(FlatCstEligibilityAnalyzer.analyze(emptyG).eligible);

			sRule.namedActions = java.util.Collections.singletonMap("finally",
				new org.antlr.v4.tool.ast.ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}")));
			sRule.exceptions = java.util.Collections.emptyList();
			sRule.alt = new org.antlr.v4.tool.Alternative[]{null, null};
			sRule.actions = java.util.Collections.<org.antlr.v4.tool.ast.ActionAST>singletonList(null);
			assertFalse(FlatCstEligibilityAnalyzer.analyze(emptyG).eligible);
		}
		finally {
			sRule.namedActions = origNamed;
			sRule.exceptions = origExcs;
			sRule.alt = origAlts;
			sRule.actions = origActs;
		}

		// Direct helper edges on FlatCstEligibilityAnalyzer (null/empty strings, _inv/_recMark, scanElementOptionRefs)
		Class<?> fea = FlatCstEligibilityAnalyzer.class;
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "referencesContextOrLabels",
			new Class<?>[]{String.class, java.util.Set.class}, null, java.util.Collections.emptySet())).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "referencesContextOrLabels",
			new Class<?>[]{String.class, java.util.Set.class}, "", java.util.Collections.emptySet())).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasReservedFlatLocal",
			new Class<?>[]{String.class}, new Object[]{null})).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasReservedFlatLocal",
			new Class<?>[]{String.class}, "")).booleanValue());
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasReservedFlatLocal",
			new Class<?>[]{String.class}, "x = _inv;")).booleanValue());
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasReservedFlatLocal",
			new Class<?>[]{String.class}, "x = _recMark;")).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasUnsafeFlatActionCode",
			new Class<?>[]{String.class}, new Object[]{null})).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasUnsafeFlatActionCode",
			new Class<?>[]{String.class}, "")).booleanValue());
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(fea, "hasUnsafeFlatActionCode",
			new Class<?>[]{String.class}, "int y = _recMark;")).booleanValue());

		org.antlr.v4.tool.ast.TerminalAST optNode =
			new org.antlr.v4.tool.ast.TerminalAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		optNode.setOption("nullOpt", null);
		java.util.List<Object> optKids = new java.util.ArrayList<Object>();
		optKids.add(new org.antlr.runtime.tree.CommonTree(new org.antlr.runtime.CommonToken(1, "plainTree")));
		CodegenTestSupport.setField(optNode, "children", optKids);
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(fea, "scanElementOptionRefs",
			new Class<?>[]{GrammarAST.class, java.util.Set.class}, optNode, java.util.Collections.emptySet())).booleanValue());
		assertFalse(FlatCstActionLoweringHelper.hasUnsafeElementOption(optNode, java.util.Collections.emptySet()));
		optNode.setOption("resOpt", CodegenTestSupport.ast(org.antlr.v4.parse.ANTLRParser.ID, "_fc"));
		assertTrue(FlatCstActionLoweringHelper.hasUnsafeElementOption(optNode, java.util.Collections.emptySet()));
		optNode.setOption("resOpt", CodegenTestSupport.ast(org.antlr.v4.parse.ANTLRParser.ID, "badLbl"));
		assertTrue(FlatCstActionLoweringHelper.hasUnsafeElementOption(optNode, java.util.Collections.singleton("badLbl")));
	}

	@Test
	public void testFlatCstBroadActionLoweringAndGreenCstSupportEdges() throws Exception {
		// 2. FlatCstActionLoweringHelper: ArgRef (valid & invalid + emitFlatChunks), null/empty texts, Choice/LL1AltBlock, labels
		Grammar broadG = loadAndProcess(
			"grammar BroadAct;\n" +
			"start : worker[1] | island | badIsland ;\n" +
			"entryW : worker[1] | island ;\n" +
			"worker[int x] locals [int loc = 0] : t=ID { int y = $x + $loc + $t.type; } ;\n" +
			"island returns [int z] : r=ID { $z = $r.text.length(); } ;\n" +
			"badIsland : parentRef ;\n" +
			"parentRef : ID { Object p = _ctx.getParent(); } ;\n" +
			"badPred : {true && _fc != null}? ID ;\n" +
			"rThrows throws RuntimeException : ID ;\n" +
			"rRet returns [int z] : ID ;\n" +
			"lrLbl : a=lrLbl '+' lrLbl | ID ;\n" +
			"ID : [a-z]+ ;\n");
		CodeGenerator broadGen = new CodeGenerator(broadG);
		OutputModelController broadCtrl = CodegenTestSupport.createController(broadGen, true);
		org.antlr.v4.codegen.model.ParserFile broadPf = (org.antlr.v4.codegen.model.ParserFile) broadCtrl.buildParserOutputModel(false);
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(broadG, broadPf.parser.funcs);
		assertTrue(plan.hasAnyEntry());
		assertTrue(plan.directEligible.contains("worker"));
		assertTrue(plan.bridgeableIslands.contains("island"));
		assertFalse(plan.bridgeableIslands.contains("badIsland"));

		// Emit worker rule with ArgRef ($x) so FlatCstActionLoweringHelper.emitFlatChunks(ArgRef) runs!
		java.util.List<String> broadMethods = new java.util.ArrayList<String>();
		for (org.antlr.v4.codegen.model.RuleFunction rf : broadPf.parser.funcs) {
			if (plan.reachableWorkers.contains(rf.name)) {
				FlatCstRuleEmitter.emitRule(broadPf.parser, broadG, rf, plan, broadMethods);
			}
		}
		assertTrue(broadMethods.toString().contains("int y = x + loc"));

		// Direct ActionLoweringHelper unit edges: invalid ArgRef (L171-172), valid ArgRef, emitFlatChunks(ArgRef) (L230),
		// null/empty ActionText, LL1AltBlock defaultArmAlt & null/unsafe alts, emitLabelCaptureIfNeeded guards
		java.util.Set<String> argsLocs = java.util.Collections.singleton("argA");
		java.util.Set<String> roOut = new java.util.HashSet<String>();
		org.antlr.v4.codegen.model.chunk.ArgRef validArg = new org.antlr.v4.codegen.model.chunk.ArgRef(null, "argA");
		org.antlr.v4.codegen.model.chunk.ArgRef badArg = new org.antlr.v4.codegen.model.chunk.ArgRef(null, "missingArg");
		assertTrue(FlatCstActionLoweringHelper.validateChunks(
			java.util.Arrays.<org.antlr.v4.codegen.model.chunk.ActionChunk>asList(
				new org.antlr.v4.codegen.model.chunk.ActionText(null, null),
				new org.antlr.v4.codegen.model.chunk.ActionText(null, ""), validArg),
			argsLocs, java.util.Collections.<String>emptySet(), java.util.Collections.<String>emptySet(), roOut));
		assertFalse(FlatCstActionLoweringHelper.validateChunks(
			java.util.Collections.<org.antlr.v4.codegen.model.chunk.ActionChunk>singletonList(badArg),
			argsLocs, java.util.Collections.<String>emptySet(), java.util.Collections.<String>emptySet(), roOut));
		assertEquals("argA", CodegenTestSupport.emitDirect(w -> FlatCstActionLoweringHelper.emitFlatChunks(
			w, java.util.Collections.<org.antlr.v4.codegen.model.chunk.ActionChunk>singletonList(validArg))));
		assertTrue(FlatCstActionLoweringHelper.validateAction(null, argsLocs, roOut, roOut, roOut));
		org.antlr.v4.codegen.model.Action emptyAct = new org.antlr.v4.codegen.model.Action(broadCtrl.delegate, (org.antlr.v4.tool.ast.ActionAST) null);
		emptyAct.chunks = null;
		assertTrue(FlatCstActionLoweringHelper.validateAction(emptyAct, argsLocs, roOut, roOut, roOut));
		emptyAct.chunks = java.util.Collections.emptyList();
		assertTrue(FlatCstActionLoweringHelper.validateAction(emptyAct, argsLocs, roOut, roOut, roOut));

		org.antlr.v4.codegen.model.CodeBlockForAlt badAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(broadCtrl.delegate);
		org.antlr.v4.codegen.model.Action badActOp = new org.antlr.v4.codegen.model.Action(broadCtrl.delegate, (org.antlr.v4.tool.ast.ActionAST) null);
		badActOp.chunks = java.util.Collections.<org.antlr.v4.codegen.model.chunk.ActionChunk>singletonList(badArg);
		badAlt.addOp(badActOp);
		org.antlr.v4.codegen.model.LL1AltBlock defBlk = new org.antlr.v4.codegen.model.LL1AltBlock(
			broadCtrl.delegate, (GrammarAST) broadG.getRule("start").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK),
			java.util.Collections.<org.antlr.v4.codegen.model.CodeBlockForAlt>emptyList());
		defBlk.defaultArmAlt = badAlt;
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(defBlk), argsLocs, roOut, roOut, roOut));
		defBlk.defaultArmAlt = null;
		defBlk.alts = null;
		assertTrue(FlatCstActionLoweringHelper.validateModelOps(
			java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(defBlk), argsLocs, roOut, roOut, roOut));
		org.antlr.v4.codegen.model.CodeBlockForAlt badPreAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(broadCtrl.delegate);
		badPreAlt.preamble = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(badActOp);
		defBlk.alts = java.util.Arrays.asList(null, badPreAlt);
		assertFalse(FlatCstActionLoweringHelper.validateModelOps(
			java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(defBlk), argsLocs, roOut, roOut, roOut));

		// emitLabelCaptureIfNeeded null/empty guards
		FlatCstRuleEmitter.EmitContext eCtx = new FlatCstRuleEmitter.EmitContext(
			broadPf.parser, broadG, broadPf.parser.funcs.get(1), false, plan);
		org.antlr.v4.codegen.model.MatchToken nullLblMt = new org.antlr.v4.codegen.model.MatchToken(
			broadCtrl.delegate, (GrammarAST) broadG.getRule("island").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.TOKEN_REF));
		nullLblMt.labels = null;
		assertEquals("", CodegenTestSupport.emitDirect(w -> {
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(w, eCtx, null);
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(w, eCtx, nullLblMt);
			nullLblMt.labels = java.util.Collections.emptyList();
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(w, eCtx, nullLblMt);
		}));

		// 3. FlatCstBroadEligibilityHelper null-rule (L117), MAX_FLAT_RULES (L235), outlinedAltHelpers, null guards
		assertFalse(FlatCstBroadEligibilityHelper.analyze(null, broadPf.parser.funcs).hasAnyEntry());
		assertFalse(FlatCstBroadEligibilityHelper.analyze(broadG, null).hasAnyEntry());
		Grammar mutBroad = loadAndProcess("grammar MutBroad; a : ID ; ID : [a-z]+ ;");
		org.antlr.v4.codegen.model.ParserFile mutPf = (org.antlr.v4.codegen.model.ParserFile)
			CodegenTestSupport.createController(new CodeGenerator(mutBroad), true).buildParserOutputModel(false);
		mutBroad.getRule("a").index = FlatCstEligibilityAnalyzer.MAX_FLAT_RULES;
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"isBroadDirectEligible",
			new Class<?>[]{org.antlr.v4.tool.Rule.class, org.antlr.v4.codegen.model.RuleFunction.class, boolean[].class, java.util.Set.class},
			mutBroad.getRule("a"), mutPf.parser.funcs.get(0), new boolean[0], new java.util.HashSet<String>())).booleanValue());
		mutBroad.getRule("a").index = 0;
		mutPf.parser.funcs.get(0).outlinedAltHelpers = java.util.Collections.singletonList(
			new org.antlr.v4.codegen.model.OutlinedAltHelper(broadCtrl.delegate, "_h0", "AContext", false, false, false,
				java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>emptyList()));
		assertTrue(FlatCstBroadEligibilityHelper.analyze(mutBroad, mutPf.parser.funcs).hasAnyEntry());

		// Broad helper deep branch sweep: rf==null, maxAlt>cap, r.index<0, empty alt/labelDefs, list label,
		// outlinedAltHelpers with locals, unsafe catchArg/catchAction, PredAST($), variant island, cyclic island, inspectsParent(null/"")
		assertFalse(FlatCstBroadEligibilityHelper.analyze(mutBroad, java.util.Collections.<org.antlr.v4.codegen.model.RuleFunction>emptyList()).hasAnyEntry());
		org.antlr.v4.tool.Rule mutRuleA = mutBroad.getRule("a");
		int origAltsA = mutRuleA.numberOfAlts;
		mutRuleA.numberOfAlts = FlatCstEligibilityAnalyzer.MAX_FLAT_ALTS + 1;
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"isBroadDirectEligible",
			new Class<?>[]{org.antlr.v4.tool.Rule.class, org.antlr.v4.codegen.model.RuleFunction.class, boolean[].class, java.util.Set.class},
			mutRuleA, mutPf.parser.funcs.get(0), new boolean[0], new java.util.HashSet<String>())).booleanValue());
		mutRuleA.numberOfAlts = origAltsA;

		mutRuleA.index = -1;
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"isBroadDirectEligible",
			new Class<?>[]{org.antlr.v4.tool.Rule.class, org.antlr.v4.codegen.model.RuleFunction.class, boolean[].class, java.util.Set.class},
			mutRuleA, mutPf.parser.funcs.get(0), new boolean[]{true}, new java.util.HashSet<String>())).booleanValue());
		mutRuleA.index = 0;

		Grammar brSweep = loadAndProcess(
			"grammar BroadSw;\n" +
			"start : listR | cycA | pDollar | cBad ;\n" +
			"listR locals [int k = 0] : xs+=ID+ ;\n" +
			"cycA returns [int z] : ID cycB { $z = 1; } ;\n" +
			"cycB returns [int z] : ID cycA? { $z = 2; } ;\n" +
			"pDollar : {$ID != null}? ID ;\n" +
			"cBad : ID ; catch [RecognitionException re] { Object x = _localctx; }\n" +
			"ID : [a-z]+ ;\n");
		org.antlr.v4.codegen.model.ParserFile brSwPf = (org.antlr.v4.codegen.model.ParserFile)
			CodegenTestSupport.createController(new CodeGenerator(brSweep), true).buildParserOutputModel(false);
		brSwPf.parser.funcs.get(1).outlinedAltHelpers = mutPf.parser.funcs.get(0).outlinedAltHelpers; // listR has locals -> rejected at L268!
		FlatCstBroadEligibilityHelper.Plan brSwPlan = FlatCstBroadEligibilityHelper.analyze(brSweep, brSwPf.parser.funcs);
		assertTrue(brSwPlan.bridgeableIslands.contains("cycA"));
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"inspectsParent", new Class<?>[]{String.class}, new Object[]{null})).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"inspectsParent", new Class<?>[]{String.class}, "")).booleanValue());
		org.antlr.v4.tool.Rule varFake = new org.antlr.v4.tool.Rule(mutBroad, "a" + org.antlr.v4.runtime.atn.ATNSimulator.RULE_VARIANT_DELIMITER + "1", null, 1);
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"isLocalParentSafeIsland", new Class<?>[]{org.antlr.v4.tool.Rule.class}, varFake)).booleanValue());
		org.antlr.v4.tool.AttributeDict nullAttrDict = new org.antlr.v4.tool.AttributeDict();
		CodegenTestSupport.setField(nullAttrDict, "attributes", null);
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(FlatCstBroadEligibilityHelper.class,
			"collectSafeAttrs", new Class<?>[]{org.antlr.v4.tool.AttributeDict.class, java.util.Set.class},
			nullAttrDict, new java.util.HashSet<String>())).booleanValue());

		// 4. FlatCstCodeGenSupport & GreenCstCodeGenSupport edge branches
		FlatCstCodeGenSupport.populateFlatCst(null, mutBroad, mutPf.parser);
		FlatCstCodeGenSupport.populateFlatCst(broadCtrl.delegate, null, mutPf.parser);
		FlatCstCodeGenSupport.populateFlatCst(broadCtrl.delegate, mutBroad, null);
		mutPf.parser.funcs = java.util.Collections.emptyList();
		mutPf.parser.flatCstMethods = null;
		FlatCstCodeGenSupport.populateFlatCst(broadCtrl.delegate, mutBroad, mutPf.parser);
		assertNull(mutPf.parser.flatCstMethods);

		// GreenCst: rule colliding ONLY with <r>Flat is ALLOWED; rule referencing _gc is REJECTED;
		// g.tool == null on ineligible & UnsupportedFlatOp; isSyntheticLeftRecPreambleAction edge paths
		Grammar greenFlatCol = loadAndProcess("grammar GreenFlatCol; a : ID ; aFlat : ID ; ID : [a-z]+ ;");
		org.antlr.v4.codegen.model.ParserFile gfPf = (org.antlr.v4.codegen.model.ParserFile)
			CodegenTestSupport.createController(new CodeGenerator(greenFlatCol), true).buildParserOutputModel(false);
		GreenCstCodeGenSupport.populateGreenCst(broadCtrl.delegate, greenFlatCol, gfPf.parser);
		assertNotNull(gfPf.parser.flatCstMethods);
		assertFalse(gfPf.parser.flatCstMethods.isEmpty());

		Grammar greenBad = loadAndProcess("grammar GreenBad; a : ID { int x = _gc; } ; ID : [a-z]+ ;");
		org.antlr.v4.codegen.model.ParserFile gbPf = (org.antlr.v4.codegen.model.ParserFile)
			CodegenTestSupport.createController(new CodeGenerator(greenBad), true).buildParserOutputModel(false);
		Tool savedGbTool = greenBad.tool;
		try {
			CodegenTestSupport.setField(greenBad, "tool", null);
			GreenCstCodeGenSupport.populateGreenCst(broadCtrl.delegate, greenBad, gbPf.parser);
			assertNull(gbPf.parser.flatCstMethods);
			FlatCstCodeGenSupport.populateFlatCst(broadCtrl.delegate, greenBad, gbPf.parser);
		}
		finally {
			CodegenTestSupport.setField(greenBad, "tool", savedGbTool);
		}

		// UnsupportedFlatOp with g.tool == null in both FlatCstCodeGenSupport and GreenCstCodeGenSupport
		Grammar unsupG = loadAndProcess("grammar UnsupFlat; a : ID ; ID : [a-z]+ ;");
		OutputModelController unsupCtrl = CodegenTestSupport.createController(new CodeGenerator(unsupG), true);
		org.antlr.v4.codegen.model.ParserFile unsupPf = (org.antlr.v4.codegen.model.ParserFile) unsupCtrl.buildParserOutputModel(false);
		unsupPf.parser.funcs.get(0).code.add(new org.antlr.v4.codegen.model.Sync(
			unsupCtrl.delegate, unsupG.getRule("a").ast, org.antlr.v4.runtime.misc.IntervalSet.of(1), 1, "a"));
		Tool savedUnsupTool = unsupG.tool;
		try {
			CodegenTestSupport.setField(unsupG, "tool", null);
			FlatCstCodeGenSupport.populateFlatCst(unsupCtrl.delegate, unsupG, unsupPf.parser);
			GreenCstCodeGenSupport.populateGreenCst(unsupCtrl.delegate, unsupG, unsupPf.parser);
			assertNull(unsupPf.parser.flatCstMethods);
		}
		finally {
			CodegenTestSupport.setField(unsupG, "tool", savedUnsupTool);
		}

		// GreenCstCodeGenSupport.isSyntheticLeftRecPreambleAction branches
		Grammar lrG = loadAndProcess("grammar GreenLr; e : e '+' e | ID {} ; ID : [a-z]+ ;");
		org.antlr.v4.tool.Rule lrRule = lrG.getRule("e");
		org.antlr.v4.tool.ast.ActionAST emptyActAst =
			new org.antlr.v4.tool.ast.ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}"));
		org.antlr.v4.tool.ast.PredAST emptyPredAst =
			new org.antlr.v4.tool.ast.PredAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, "{}"));
		Class<?>[] synSig = new Class<?>[]{Grammar.class, org.antlr.v4.tool.Rule.class, org.antlr.v4.tool.ast.ActionAST.class};
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(GreenCstCodeGenSupport.class,
			"isSyntheticLeftRecPreambleAction", synSig, lrG, lrRule, emptyPredAst)).booleanValue());
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(GreenCstCodeGenSupport.class,
			"isSyntheticLeftRecPreambleAction", synSig, lrG, lrRule, emptyActAst)).booleanValue());
		org.antlr.v4.runtime.atn.RuleStartState lrRs = lrG.atn.ruleToStartState[lrRule.index];
		emptyActAst.atnState = lrRs.transition(0).target;
		org.antlr.v4.runtime.atn.ATN savedLrAtn = lrG.atn;
		try {
			lrG.atn = null;
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(GreenCstCodeGenSupport.class,
				"isSyntheticLeftRecPreambleAction", synSig, lrG, lrRule, emptyActAst)).booleanValue());
		}
		finally {
			lrG.atn = savedLrAtn;
		}
		// Non-BlockStartState entry == act.atnState
		org.antlr.v4.runtime.atn.RuleStartState fakeRs = new org.antlr.v4.runtime.atn.RuleStartState();
		fakeRs.isPrecedenceRule = true;
		org.antlr.v4.runtime.atn.BasicState directEntry = new org.antlr.v4.runtime.atn.BasicState();
		fakeRs.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(directEntry));
		emptyActAst.atnState = directEntry;
		org.antlr.v4.runtime.atn.RuleStartState origRs = lrG.atn.ruleToStartState[lrRule.index];
		try {
			lrG.atn.ruleToStartState[lrRule.index] = fakeRs;
			assertTrue(((Boolean) CodegenTestSupport.invokeStatic(GreenCstCodeGenSupport.class,
				"isSyntheticLeftRecPreambleAction", synSig, lrG, lrRule, emptyActAst)).booleanValue());
			fakeRs.isPrecedenceRule = false;
			assertFalse(((Boolean) CodegenTestSupport.invokeStatic(GreenCstCodeGenSupport.class,
				"isSyntheticLeftRecPreambleAction", synSig, lrG, lrRule, emptyActAst)).booleanValue());
		}
		finally {
			lrG.atn.ruleToStartState[lrRule.index] = origRs;
		}
	}
}
