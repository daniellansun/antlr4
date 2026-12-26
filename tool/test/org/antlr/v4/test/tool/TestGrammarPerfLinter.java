/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tests for the opt-in {@code -perf-lint} CLI flag and
 * {@link org.antlr.v4.semantics.GrammarPerfLinter}, verifying:
 * <ul>
 *   <li>zero lint output and zero classloading of linter classes when
 *       {@code -perf-lint} is omitted;</li>
 *   <li>full {@code -Werror} compatibility (zero errors and zero warnings);</li>
 *   <li>all three diagnostic categories ({@code PL1xx}, {@code PL2xx},
 *       {@code PL3xx}) on synthetic grammars;</li>
 *   <li>clean smoke runs on {@code Java.g4} and {@code GroovyLike.g4}.</li>
 * </ul>
 */
public class TestGrammarPerfLinter extends BaseTest {

	@Test
	public void testOffByDefaultProducesZeroOutputAndZeroClassloads() throws Exception {
		Tool defaultTool = new Tool();
		assertFalse("perf_lint must default to false", defaultTool.perf_lint);

		String grammar =
			"grammar OffTest;\n" +
			"items : ID ',' items | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue offQueue = antlr("OffTest.g4", grammar, false);
		assertTrue("Expected no errors", offQueue.errors.isEmpty());
		assertTrue("Expected no warnings", offQueue.warnings.isEmpty());
		assertTrue("Expected zero info output when -perf-lint is off, got: " + offQueue.infos,
			offQueue.infos.isEmpty());

		// Verify Tool.help() advertises -perf-lint.
		Tool helpTool = new Tool();
		ErrorQueue helpQueue = new ErrorQueue(helpTool);
		helpTool.addListener(helpQueue);
		helpTool.help();
		assertTrue("Tool.help() must document -perf-lint",
			anyContains(helpQueue.infos, "-perf-lint"));

		// Spawn an isolated JVM with -verbose:class without -perf-lint to prove
		// 0 linter classes are loaded on the default Cold Tool path.
		File javaGrammar = findRepoFile("tool/test/org/antlr/v4/test/tool/Java.g4");
		File outOff = new File(tmpdir, "off-out");
		ProcessResult offProc = runToolSubprocess(true,
			"-o", outOff.getAbsolutePath(), "-Xexact-output-dir", javaGrammar.getAbsolutePath());
		assertEquals("Default Tool run failed: " + offProc.output, 0, offProc.exitCode);
		for (String line : offProc.lines) {
			if (line.contains("Loaded ") || line.contains("[class,load]")) {
				assertFalse("Linter class must not be loaded when -perf-lint is off: " + line,
					line.contains("GrammarPerfLinter")
						|| line.contains("PerfLint")
						|| line.contains("RuleBytecodeEstimator")
						|| line.contains("LookaheadCliffLint")
						|| line.contains("StructuralCliffLint")
						|| line.contains("ZeroTokenCycleLint")
						|| line.contains("LexerFastPathLint")
						|| line.contains("LexerRuleShadowingAnalyzer")
						|| line.contains("LexerShadowingNfa")
						|| line.contains("FlatCstEligibilityAnalyzer")
						|| line.contains("FlatCstCodeGenSupport")
						|| line.contains("FlatCstRuleEmitter")
						|| line.contains("FlatCstOpEmitter")
						|| line.contains("FlatCstChoiceEmitter"));
			}
		}

		// Spawn a second JVM with -perf-lint -Werror to prove CLI exits 0 and emits advisories.
		File outOn = new File(tmpdir, "on-out");
		ProcessResult onProc = runToolSubprocess(false,
			"-o", outOn.getAbsolutePath(), "-Xexact-output-dir", "-perf-lint", "-Werror",
			javaGrammar.getAbsolutePath());
		assertEquals("-perf-lint -Werror must exit 0: " + onProc.output, 0, onProc.exitCode);
		assertTrue("Expected perf-lint output from CLI", onProc.output.contains("perf-lint:"));
	}

	@Test
	public void testCleanGrammarHasZeroAdvisoriesAndWerrorPasses() {
		String grammar =
			"grammar CleanLL1;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : 'let' ID '=' INT ';' # LetStmt\n" +
			"     | 'print' ID ';'       # PrintStmt\n" +
			"     ;\n" +
			"expr : expr '*' expr\n" +
			"     | expr '+' expr\n" +
			"     | INT\n" +
			"     ;\n" +
			"ID  : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("CleanLL1.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue("Unexpected warnings: " + eq.warnings, eq.warnings.isEmpty());
		assertEquals("Expected only 2 summary lines (lexer + parser), got: " + eq.infos, 2, eq.infos.size());
		assertTrue(eq.infos.get(0).contains("0 advisories for lexer grammar CleanLL1Lexer"));
		assertTrue(eq.infos.get(1).contains("0 advisories for combined grammar CleanLL1"));
	}

	@Test
	public void testPL101LookaheadClassifications() {
		String grammar =
			"grammar LookaheadCliffs;\n" +
			"s : sll2Direct | sll2ViaSub | lfRule | lfTokens | lfSubTokens | unbounded | manyTok | ng ;\n" +
			"sll2Direct : ID '=' INT | ID '(' ')' ;\n" +
			"sll2ViaSub : atom 'x' | atom 'y' ;\n" +
			"atom : ID ;\n" +
			"lfRule : head '=' INT | head '(' ')' ;\n" +
			"head : ID ID ;\n" +
			"lfTokens : 'k1' 'k2' 'x' | 'k1' 'k2' 'y' ;\n" +
			"lfSubTokens : subA | subB ;\n" +
			"subA : 'def' ID '=' INT ;\n" +
			"subB : 'def' ID '(' ')' ;\n" +
			"unbounded : 'u'* 'x' | 'u'* 'y' ;\n" +
			"manyTok : ('t1'|'t2'|'t3'|'t4'|'t5'|'t6'|'t7')* 'a'\n" +
			"        | ('t1'|'t2'|'t3'|'t4'|'t5'|'t6'|'t7')* 'b' ;\n" +
			"ng : 'p' .*? 'q' ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("LookaheadCliffs.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertHasLine(eq.infos, "PL101", "rule sll2Direct", "[SLL(2)-resolvable]");
		assertHasLine(eq.infos, "PL101", "rule sll2ViaSub", "[SLL(2)-resolvable]");
		assertHasLine(eq.infos, "PL101", "rule lfRule", "[shared-prefix @leftfactor candidate]", "@leftfactor{head}");
		assertHasLine(eq.infos, "PL101", "rule lfTokens", "[shared-prefix @leftfactor candidate]", "'k1' 'k2'");
		assertHasLine(eq.infos, "PL101", "rule lfSubTokens", "[shared-prefix @leftfactor candidate]", "'def' ID");
		assertHasLine(eq.infos, "PL101", "rule unbounded", "[unbounded ALL(*)]");
		assertHasLine(eq.infos, "PL101", "rule manyTok", "+2 more");
		assertFalse("Non-greedy decision must not emit PL101",
			anyMatches(eq.infos, "PL101", "rule ng"));
	}

	@Test
	public void testPL101EofCollisionAndCallerFollowSll2() {
		String grammar =
			"grammar EofAndCaller;\n" +
			"root : optTail 'a' | optTail 'b' ;\n" +
			"optTail : ID? ;\n" +
			"eofClash : a | b ;\n" +
			"a : 'x'? ;\n" +
			"b : 'y'? ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("EofAndCaller.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertHasLine(eq.infos, "PL101", "rule eofClash", "EOF", "[unbounded ALL(*)]");
		assertHasLine(eq.infos, "PL101", "rule root", "[SLL(2)-resolvable]");
	}

	@Test
	public void testPL102RightRecursionAndPL103NestedClosures() {
		String grammar =
			"grammar Structural;\n" +
			"prog : items | labeledItems | treeStmt | nested ;\n" +
			"items : ID ',' items | ID ;\n" +
			"labeledItems : x=ID y=labeledItems | ID ;\n" +
			"treeStmt : 'if' ID treeStmt 'else' treeStmt | 'while' ID treeStmt | ID ;\n" +
			"nested : (ID+)* ';' | (INT+)+ ';' | (ID+)? ';' ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("Structural.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertHasLine(eq.infos, "PL102", "rule items", "right-recursive");
		assertHasLine(eq.infos, "PL102", "rule labeledItems", "right-recursive");
		assertFalse("Tree-recursive rule must not be flagged as PL102 right-recursive list",
			anyMatches(eq.infos, "PL102", "rule treeStmt"));
		assertHasLine(eq.infos, "PL103", "rule nested", "(A+)*", "write A*");
		assertHasLine(eq.infos, "PL103", "rule nested", "(A+)+", "write A+");
		assertHasLine(eq.infos, "PL103", "rule nested", "(A+)?", "write A*");
	}

	@Test
	public void testPL105UnAllowListedAndContextDependentPredicates() {
		String grammar =
			"grammar Sempreds;\n" +
			"@members { boolean ok() { return true; } }\n" +
			"s : allowOk | customPred | ctxPred | singleAltPred ;\n" +
			"allowOk : {_input.LA(1) == 1}? ID | ID ;\n" +
			"customPred : {ok()}? ID | ID ;\n" +
			"ctxPred locals [int x = 1] : {$x > 0}? ID | ID ;\n" +
			"singleAltPred : {ok()}? ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("Sempreds.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertFalse("Allow-listed predicate must not trigger PL105",
			anyMatches(eq.infos, "PL105", "rule allowOk"));
		assertFalse("Single-alt predicate must not trigger PL105",
			anyMatches(eq.infos, "PL105", "rule singleAltPred"));
		assertHasLine(eq.infos, "PL105", "rule customPred", "un-allow-listed");
		assertHasLine(eq.infos, "PL105", "rule ctxPred", "context-dependent");
	}

	@Test
	public void testPL201PrecedenceSwitchDisqualifications() {
		// 1. Operator in external FOLLOW + shared operator + raw _p + predicate before op
		String g1 =
			"grammar PrecReasons;\n" +
			"@members { boolean flag() { return true; } }\n" +
			"s : eFollow '+' | eShared | eRawP | ePredOp ;\n" +
			"eFollow : eFollow '*' eFollow | eFollow '+' eFollow | ID ;\n" +
			"eShared : eShared '.' ID | eShared '.' 'this' | ID ;\n" +
			"eRawP : eRawP '*' eRawP { int v = _p; } | eRawP '+' eRawP | ID ;\n" +
			"ePredOp : ePredOp {flag()}? '*' ePredOp | ePredOp '+' ePredOp | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq1 = antlr("PrecReasons.g4", g1, false, "-perf-lint", "-Werror");
		assertTrue(eq1.errors.isEmpty());
		assertTrue(eq1.warnings.isEmpty());
		// Expand test coverage for edge cases:
		// - >5 tokens in FOLLOW (+N more), multiple raw rule IDs (_p + precpred),
		// - 1-operator left-recursive rule (no PL201),
		// - long >48-char predicate, shared arg-taking callee rule (not @leftfactor),
		// - non-greedy nested quantifiers (ID+?)* and (ID+)*? (skipped),
		// - nullable fragments before leading pred / custom WS, 2 leading-pred rules, nullable token mode.
		assertHasLine(eq1.infos, "PL201", "rule eFollow", "external FOLLOW(eFollow)", "'+'");
		assertHasLine(eq1.infos, "PL201", "rule eShared", "appear in multiple recursive alternatives", "'.'");
		assertHasLine(eq1.infos, "PL201", "rule eRawP", "raw '_p'");
		assertHasLine(eq1.infos, "PL201", "rule ePredOp", "unambiguous leading precedence predicate");

		String gEdges =
			"grammar PrecEdges;\n" +
			"s : eManyFollow ('o1'|'o2'|'o3'|'o4'|'o5'|'o6') | eSingleOp | eBothIds ;\n" +
			"eManyFollow : eManyFollow 'o1' eManyFollow | eManyFollow 'o2' eManyFollow | eManyFollow 'o3' eManyFollow\n" +
			"            | eManyFollow 'o4' eManyFollow | eManyFollow 'o5' eManyFollow | eManyFollow 'o6' eManyFollow | ID ;\n" +
			"eSingleOp : eSingleOp '+' eSingleOp | ID ;\n" +
			"eBothIds : eBothIds '*' eBothIds { boolean b = precpred(_ctx, _p); } | eBothIds '+' eBothIds | ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqEdges = antlr("PrecEdges.g4", gEdges, false, "-perf-lint", "-Werror");
		assertTrue(eqEdges.errors.isEmpty());
		assertHasLine(eqEdges.infos, "PL201", "rule eManyFollow", "+1 more");
		assertHasLine(eqEdges.infos, "PL201", "rule eBothIds", "'precpred', '_p'");
		assertFalse("Single-operator left-recursive rule needs no switch",
			anyMatches(eqEdges.infos, "PL201", "rule eSingleOp"));

		// 2. > 24 operator labels + custom superClass + grammar precpred reference + -Xforce-atn
		StringBuilder g2 = new StringBuilder();
		g2.append("grammar PrecMany;\n");
		g2.append("options { superClass = MyBaseParser; }\n");
		g2.append("@members { boolean usePrec() { return precpred(_ctx, 1); } }\n");
		g2.append("e : ");
		for (int i = 0; i < 26; i++) {
			g2.append("e 'op").append(i).append("' e | ");
		}
		g2.append("ID ;\n");
		g2.append("ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		ErrorQueue eq2 = antlr("PrecMany.g4", g2.toString(), false, "-perf-lint", "-Werror", "-Xforce-atn");
		assertTrue(eq2.errors.isEmpty());
		assertTrue(eq2.warnings.isEmpty());
		assertHasLine(eq2.infos, "PL201", "rule e",
			"-Xforce-atn", "custom superClass 'MyBaseParser'", "precpred", "26 operator labels exceed the 24-label");

		// 3. Non-Java target skips PL2xx cleanly
		Tool pyTool = new Tool();
		org.antlr.v4.tool.ast.GrammarRootAST pyRoot = pyTool.parseGrammarFromString(
			"grammar PyTarget;\n" +
			"s : e '+' ;\n" +
			"e : e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		org.antlr.v4.tool.Grammar pyG = pyTool.createGrammar(pyRoot);
		pyG.fileName = "PyTarget.g4";
		pyTool.process(pyG, false);
		pyRoot.cmdLineOptions = java.util.Collections.singletonMap("language", "Python3");
		List<String> pyLines = org.antlr.v4.semantics.GrammarPerfLinter.analyze(pyG);
		assertFalse("PL201 must not run for non-Java target", anyContains(pyLines, "PL201"));
	}

	@Test
	public void testPL202DeferredAltBlockDisqualifications() {
		String grammar =
			"grammar DeferReasons;\n" +
			"s : clean | withArgs[1] | withLocals | withRet | withInit | withCatch | withFinally ;\n" +
			"clean : 'a' ID # CleanA | 'b' ID # CleanB ;\n" +
			"withArgs[int x] : 'a' ID # ArgA | 'b' ID # ArgB ;\n" +
			"withLocals locals [int y] : 'a' ID # LocA | 'b' ID # LocB ;\n" +
			"withRet returns [int z] : 'a' ID # RetA | 'b' ID # RetB ;\n" +
			"withInit @init { } : 'a' ID # InitA | 'b' ID # InitB ;\n" +
			"withCatch : 'a' ID # CatchA | 'b' ID # CatchB ;\n" +
			"  catch [RecognitionException re] { }\n" +
			"withFinally : 'a' ID # FinA | 'b' ID # FinB ;\n" +
			"  finally { }\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("DeferReasons.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertFalse("Clean LL(1) labeled-alt rule must not emit PL202", anyMatches(eq.infos, "PL202", "rule clean"));
		assertHasLine(eq.infos, "PL202", "rule withArgs", "declares arguments");
		assertHasLine(eq.infos, "PL202", "rule withLocals", "declares locals");
		assertHasLine(eq.infos, "PL202", "rule withRet", "declares returns");
		assertHasLine(eq.infos, "PL202", "rule withInit", "@init action");
		assertHasLine(eq.infos, "PL202", "rule withCatch", "catch exception handler");
		assertHasLine(eq.infos, "PL202", "rule withFinally", "finally action");

		// Grammar-wide raw _ctx predicate disables deferredAltBlock on non-LL(1) labeled-alt rules only
		// (ANTLR emits RAW_JAVA_CONTEXT_IN_PREDICATE warning, so run without -Werror).
		String rawCtxGrammar =
			"grammar DeferRawCtx;\n" +
			"s : nonLl1RawCtx | ll1RawCtx | hasRawPred ;\n" +
			"nonLl1RawCtx : ID '=' INT # RawAssign | ID '(' ')' # RawCall ;\n" +
			"ll1RawCtx : 'x' ID # Ll1X | 'y' ID # Ll1Y ;\n" +
			"hasRawPred : {_ctx != null && _ctx.getChildCount() >= 0 && true}? ID | INT ;\n" +
			"ID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue rawEq = antlr("DeferRawCtx.g4", rawCtxGrammar, false, "-perf-lint");
		assertTrue(rawEq.errors.isEmpty());
		assertEquals(1, rawEq.warnings.size());
		assertFalse("LL(1) labeled-alt rule is unaffected by raw _ctx predicate",
			anyMatches(rawEq.infos, "PL202", "rule ll1RawCtx"));
		assertHasLine(rawEq.infos, "PL202", "rule nonLl1RawCtx", "raw parser context", "...");
		assertHasLine(rawEq.infos, "PL105", "rule hasRawPred", "...");

		// Also verify -Xforce-atn and baseContext with attributes
		String gBase =
			"grammar DeferBase;\n" +
			"base locals [int k] : ID # BaseAlt ;\n" +
			"sub options { baseContext = base; } : 'a' ID # SubA | 'b' ID # SubB ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqBase = antlr("DeferBase.g4", gBase, false, "-perf-lint", "-Werror", "-Xforce-atn");
		assertTrue(eqBase.errors.isEmpty());
		assertHasLine(eqBase.infos, "PL202", "rule sub", "-Xforce-atn", "baseContext rule 'base'");
	}

	@Test
	public void testPL203HugeRuleBytecodeApproachAndExceed() {
		StringBuilder sb = new StringBuilder();
		sb.append("grammar HugeRule;\n");
		sb.append("s : nearHuge | overHuge ;\n");
		// ~140 alts * (4 atoms * 12 = 48 B) ≈ 6,700 B -> approaches 8,000 B
		sb.append("nearHuge : ");
		for (int i = 0; i < 140; i++) {
			if (i > 0) sb.append(" | ");
			sb.append("'n").append(i).append("' ID ID ID");
		}
		sb.append(" ;\n");
		// ~200 alts * (4 atoms * 12 = 48 B) ≈ 9,600 B -> exceeds 8,000 B
		sb.append("overHuge : ");
		for (int i = 0; i < 200; i++) {
			if (i > 0) sb.append(" | ");
			sb.append("'h").append(i).append("' ID ID ID");
		}
		sb.append(" ;\n");
		sb.append("ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");

		ErrorQueue eq = antlr("HugeRule.g4", sb.toString(), false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertHasLine(eq.infos, "PL203", "rule nearHuge", "approaches HotSpot's DontCompileHugeMethods");
		assertHasLine(eq.infos, "PL203", "rule overHuge", "exceeds HotSpot's DontCompileHugeMethods");
	}

	@Test
	public void testPL301PL302PL303LexerFastPathQuantifiersAndUnusedFragments() {
		String lexerG =
			"lexer grammar LexCliffs;\n" +
			"ID : USED_A ;\n" +
			"PART : 'p' -> more ;\n" +
			"WS_CUSTOM : [ \\t\\r\\n]+ { skip(); } ;\n" +
			"NESTED_OPT : 'x' ('a'?)? ;\n" +
			"NESTED_PLUS_STAR : 'y' ('b'+)* ;\n" +
			"NESTED_STAR_OPT : 'z' ('c'*)? ;\n" +
			"RIGHT_REC : 'r' RIGHT_REC | 's' ;\n" +
			"fragment USED_A : USED_B ;\n" +
			"fragment USED_B : [a-z]+ ;\n" +
			"fragment UNUSED_SOLO : [0-9]+ ;\n" +
			"fragment DEAD_CALLER : DEAD_LEAF ;\n" +
			"fragment DEAD_LEAF : [A-Z]+ ;\n" +
			"mode PRED_MODE;\n" +
			"BOL1 : OPT_FRAG {getCharPositionInLine() == 0}? '#' ;\n" +
			"BOL2 : {getCharPositionInLine() == 0}? '!' ;\n" +
			"M_ID : [a-z]+ ;\n" +
			"fragment OPT_FRAG : 'q'? ;\n" +
			"mode CRLF_SKIP_MODE;\n" +
			"CRLF_WS : (' ' | '\\t' | '\\r'? '\\n')+ -> skip ;\n" +
			"C_ID : [a-z]+ ;\n" +
			"mode CRLF_HID_MODE;\n" +
			"HID_WS : (' ' | '\\t' | '\\r'? '\\n')+ -> channel(HIDDEN) ;\n" +
			"H_ID : [a-z]+ ;\n" +
			"mode SINGLE_WS_MODE;\n" +
			"ONE_WS : OPT_FRAG [ \\t] -> skip ;\n" +
			"S_ID : [a-z]+ ;\n";
		ErrorQueue eq = antlr("LexCliffs.g4", lexerG, false, "-perf-lint", "-Werror");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue("Unexpected warnings: " + eq.warnings, eq.warnings.isEmpty());

		assertHasLine(eq.infos, "PL301", "rule PART", "-> more", "KIND_SLOW");
		assertHasLine(eq.infos, "PL301", "rule WS_CUSTOM", "custom embedded action");
		assertHasLine(eq.infos, "PL301", "mode PRED_MODE", "BOL1, BOL2", "leading semantic predicate", "FlatLexerTable");
		assertHasLine(eq.infos, "PL301", "mode CRLF_SKIP_MODE", "rule CRLF_WS", "unsealed CR/CRLF", "fastSkipLo");
		assertHasLine(eq.infos, "PL301", "mode CRLF_HID_MODE", "rule HID_WS", "unsealed CR/CRLF", "fastHiddenLo");
		assertHasLine(eq.infos, "PL301", "mode SINGLE_WS_MODE", "rule ONE_WS", "disqualified from fastSkipLo");
		assertHasLine(eq.infos, "PL302", "rule NESTED_OPT", "(A?)?", "write A?");
		assertHasLine(eq.infos, "PL302", "rule NESTED_PLUS_STAR", "(A+)*", "write A*");
		assertHasLine(eq.infos, "PL302", "rule NESTED_STAR_OPT", "(A*)?", "write A*");
		assertHasLine(eq.infos, "PL102", "rule RIGHT_REC", "right-recursive");
		assertHasLine(eq.infos, "PL303", "fragment rule UNUSED_SOLO");
		assertHasLine(eq.infos, "PL303", "fragment rule DEAD_CALLER");
		assertHasLine(eq.infos, "PL303", "fragment rule DEAD_LEAF");
		assertFalse("Used fragment must not be reported", anyMatches(eq.infos, "PL303", "USED_A"));
		assertFalse("Used transitive fragment must not be reported", anyMatches(eq.infos, "PL303", "USED_B"));

		// Nullable token mode (accepting start state) disqualifies FlatLexerTable (run without -Werror due to EPSILON_TOKEN).
		String nullLex = "lexer grammar NullMode;\nEPS : 'a'? ;\nID : [b-z]+ ;\n";
		ErrorQueue nullEq = antlr("NullMode.g4", nullLex, false, "-perf-lint");
		assertTrue(nullEq.errors.isEmpty());
		assertHasLine(nullEq.infos, "PL301", "not statically eligible for FlatLexerTable");

		// Pure fragment-only library grammar must emit 0 PL303 advisories.
		String fragLib =
			"lexer grammar FragLib;\n" +
			"fragment DIGIT : [0-9] ;\n" +
			"fragment LETTER : [a-zA-Z] ;\n";
		ErrorQueue libEq = antlr("FragLib.g4", fragLib, false, "-perf-lint", "-Werror");
		assertTrue(libEq.errors.isEmpty());
		assertTrue(libEq.warnings.isEmpty());
		assertFalse("Fragment-only library must not emit PL303", anyContains(libEq.infos, "PL303"));
	}

	@Test
	public void testSmokeJavaAndGroovyLikeGrammarsWithWerror() throws Exception {
		File toolJava = findRepoFile("tool/test/org/antlr/v4/test/tool/Java.g4");
		ErrorQueue tjEq = runGrammarFile(toolJava);
		assertTrue(tjEq.errors.isEmpty());
		assertTrue(tjEq.warnings.isEmpty());
		assertHasLine(tjEq.infos, "0 advisories for lexer grammar JavaLexer");
		assertHasLine(tjEq.infos, "PL101", "[SLL(2)-resolvable]");
		assertHasLine(tjEq.infos, "PL101", "rule shiftOp", "[shared-prefix @leftfactor candidate]");
		assertHasLine(tjEq.infos, "PL101", "[unbounded ALL(*)]");
		assertHasLine(tjEq.infos, "PL102", "rule unaryExpression");
		assertFalse("Java.g4 statement must not be flagged as PL102",
			anyMatches(tjEq.infos, "PL102", "rule statement"));

		File perfJava = findRepoFile("perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4");
		ErrorQueue pjEq = runGrammarFile(perfJava);
		assertTrue(pjEq.errors.isEmpty());
		assertTrue(pjEq.warnings.isEmpty());
		assertHasLine(pjEq.infos, "0 advisories for lexer grammar JavaLexer");
		assertHasLine(pjEq.infos, "PL201", "rule expression", "exceed the 24-label", "'.'");

		File groovy = findRepoFile("perf-testsuite/src/org/antlr/v4/test/runtime/java/api/GroovyLike.g4");
		ErrorQueue grEq = runGrammarFile(groovy);
		assertTrue(grEq.errors.isEmpty());
		assertTrue(grEq.warnings.isEmpty());
		assertHasLine(grEq.infos, "0 advisories for lexer grammar GroovyLikeLexer");
		assertHasLine(grEq.infos, "PL101", "rule member", "[shared-prefix @leftfactor candidate]");
		assertFalse("GroovyLike expression qualifies for JavaPrecedenceSwitchOptimizer",
			anyMatches(grEq.infos, "PL201", "rule expression"));
	}

	private ErrorQueue runGrammarFile(File grammarFile) {
		File outDir = new File(tmpdir, grammarFile.getParentFile().getName() + "-" + grammarFile.getName());
		outDir.mkdirs();
		Tool tool = new Tool(new String[] {
			"-o", outDir.getAbsolutePath(),
			"-Xexact-output-dir",
			"-perf-lint",
			"-Werror",
			grammarFile.getAbsolutePath()
		});
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		tool.processGrammarsOnCommandLine();
		assertEquals("Tool error count must remain 0 under -perf-lint -Werror", 0, tool.getNumErrors());
		return eq;
	}

	private static File findRepoFile(String relativeFromRoot) {
		File f = new File(relativeFromRoot);
		if (f.exists()) {
			return f;
		}
		File fromModule = new File("..", relativeFromRoot);
		if (fromModule.exists()) {
			return fromModule;
		}
		throw new IllegalStateException("Cannot locate repo file: " + relativeFromRoot + " from " + new File(".").getAbsolutePath());
	}

	private static ProcessResult runToolSubprocess(boolean verboseClass, String... toolArgs) throws Exception {
		String javaBin = new File(new File(System.getProperty("java.home"), "bin"), "java").getAbsolutePath();
		List<String> cmd = new ArrayList<String>();
		cmd.add(javaBin);
		if (verboseClass) {
			cmd.add("-verbose:class");
		}
		cmd.add("-cp");
		cmd.add(System.getProperty("java.class.path"));
		cmd.add("org.antlr.v4.Tool");
		for (String a : toolArgs) {
			cmd.add(a);
		}
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.redirectErrorStream(true);
		Process p = pb.start();
		List<String> lines = new ArrayList<String>();
		StringBuilder all = new StringBuilder();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				lines.add(line);
				all.append(line).append('\n');
			}
		}
		int exit = p.waitFor();
		return new ProcessResult(exit, lines, all.toString());
	}

	private static void assertHasLine(List<String> lines, String... requiredSubstrings) {
		assertTrue("Expected advisory containing " + java.util.Arrays.toString(requiredSubstrings)
				+ " in:\n" + joinLines(lines),
			anyMatches(lines, requiredSubstrings));
	}

	private static boolean anyContains(List<String> lines, String needle) {
		return anyMatches(lines, needle);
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

	private static String joinLines(List<String> lines) {
		StringBuilder sb = new StringBuilder();
		for (String l : lines) {
			sb.append("  ").append(l).append('\n');
		}
		return sb.toString();
	}

	private static final class ProcessResult {
		final int exitCode;
		final List<String> lines;
		final String output;

		ProcessResult(int exitCode, List<String> lines, String output) {
			this.exitCode = exitCode;
			this.lines = lines;
			this.output = output;
		}
	}
}
