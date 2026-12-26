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
}
