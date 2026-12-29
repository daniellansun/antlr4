/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end codegen, bytecode-size, HotSpot C2 ceiling, ST4/DirectJava parity,
 * and runtime parse-tree verification for {@code F04-HUGE}
 * ({@link Target#supportsHugeRuleOutlining()}) and {@code F14-COMPACT}
 * ({@link Target#supportsCompactSwitchLowering()}).
 */
public class TestHugeRuleOutliningAndCompactSwitch extends BaseTest {

	private static final java.util.concurrent.atomic.AtomicLong DIR_SEQ =
		new java.util.concurrent.atomic.AtomicLong();

	@Test
	public void testRealGrammarsZeroByteDiffAndCalibrationWithin15Percent() throws Exception {
		File perfJava = findRepoFile("perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4");
		File perfGroovy = findRepoFile("perf-testsuite/src/org/antlr/v4/test/runtime/java/api/GroovyLike.g4");
		File toolJava = findRepoFile("tool/test/org/antlr/v4/test/tool/Java.g4");

		// 1. perf/Java.g4 and perf/GroovyLike.g4 MUST produce 0-byte diff with F04+F14 enabled vs disabled
		//    AND 0-byte ST4 vs DirectJava parity (monolithic + split).
		for (File gfile : new File[]{ perfJava, perfGroovy }) {
			Map<String, String> withNew = generateFilesFromFile(gfile, false, false, true, true, true);
			Map<String, String> withoutNew = generateFilesFromFile(gfile, false, false, false, false, true);
			assertEquals("Expected 0-byte diff on " + gfile.getName(), withoutNew, withNew);
			assertSt4DirectParityFromFile(gfile, false);
			assertSt4DirectParityFromFile(gfile, true);
			assertCalibrationWithin15Percent(gfile);
		}

		// 2. tool/Java.g4: unaryExpression triggers F14 giant-arm extraction, shrinks bytecode,
		//    and keeps 0-byte ST4/DirectJava parity (monolithic + split).
		assertSt4DirectParityFromFile(toolJava, false);
		assertSt4DirectParityFromFile(toolJava, true);
		Map<String, String> toolWith = generateFilesFromFile(toolJava, false, false, true, true, true);
		Map<String, String> toolWithout = generateFilesFromFile(toolJava, false, false, false, false, true);
		assertTrue("Expected giant-arm switch rewrite in tool/Java.g4 unaryExpression",
			toolWith.get("JavaParser.java").contains("switch (_la = _laAt("));
		Map<String, Integer> lenWith = compileAndMeasureMethodLengths(toolWith, "JavaParser");
		Map<String, Integer> lenWithout = compileAndMeasureMethodLengths(toolWithout, "JavaParser");
		assertTrue("Expected unaryExpression to shrink with F14 giant-arm extraction: with="
				+ lenWith.get("unaryExpression") + " without=" + lenWithout.get("unaryExpression"),
			lenWith.get("unaryExpression") < lenWithout.get("unaryExpression"));
		assertTrue("Expected unaryExpression <= 325 B C2 FreqInlineSize after F14: " + lenWith.get("unaryExpression"),
			lenWith.get("unaryExpression") <= 325);
	}

	@Test
	public void testContiguousRangeFoldingMatchSetMatchNotSetAndMixedSets() throws Exception {
		// 85 contiguous tokens K01..K85 plus 2 isolated tokens LO1, LO2 and HI1, HI2.
		StringBuilder g = new StringBuilder();
		g.append("grammar RangeFold;\n");
		g.append("prog : pureSet mixedSet notSet optRange starRange EOF ;\n");
		g.append("pureSet : (");
		appendTokenRange(g, "K", 1, 70, " | ");
		g.append(") ;\n");
		g.append("mixedSet : (LO1 | LO2 | ");
		appendTokenRange(g, "K", 1, 70, " | ");
		g.append(") ;\n");
		g.append("notSet : ~(");
		appendTokenRange(g, "K", 1, 70, " | ");
		g.append(") ;\n");
		g.append("optRange : (");
		appendTokenRange(g, "K", 1, 70, " | ");
		g.append(")? HI1 ;\n");
		g.append("starRange : (");
		appendTokenRange(g, "K", 1, 70, " | ");
		g.append(")* HI2 ;\n");
		g.append("LO1 : 'lo1' ;\nLO2 : 'lo2' ;\n");
		for (int i = 1; i <= 70; i++) {
			g.append("K").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		g.append("HI1 : 'hi1' ;\nHI2 : 'hi2' ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		String grammar = g.toString();

		Map<String, String> optFiles = generateFiles("RangeFold.g4", grammar, false, false, true, true, true);
		Map<String, String> baseFiles = generateFiles("RangeFold.g4", grammar, false, false, false, false, true);
		assertSt4DirectParity("RangeFold.g4", grammar, false);
		assertSt4DirectParity("RangeFold.g4", grammar, true);

		String parserSrc = optFiles.get("RangeFoldParser.java");
		assertTrue("Expected parenthesized range test", parserSrc.contains("(_la >= K1 && _la <= K70)"));
		assertFalse("Mixed bitset+range MatchSet must NOT collapse to _matchSet2", parserSrc.contains("_matchSet2("));
		assertFalse("Mixed bitset+range MatchSet must NOT collapse to _matchSetMask", parserSrc.contains("_matchSetMask("));
		assertTrue("MatchNotSet must wrap range in negation",
			parserSrc.contains("_la > 0 && !((_la >= K1 && _la <= K70))"));

		// Compile strictly (-Werror) and execute BOTH optimized & legacy parsers on diverse valid & boundary inputs.
		File dirOpt = compileStrict(optFiles);
		File dirBase = compileStrict(baseFiles);
		String[] inputs = {
			"k1 lo1 hi1 hi1 hi2",
			"k70 k35 lo2 k70 hi1 k5 k69 hi2",
			"k42 lo2 hi2 hi1 hi2",
			"k1 k70 lo1 k70 hi1 k1 hi2"
		};
		for (String in : inputs) {
			String treeOpt = runGeneratedParser(dirOpt, "RangeFold", "prog", in, false);
			String treeBase = runGeneratedParser(dirBase, "RangeFold", "prog", in, false);
			assertEquals("Parse tree mismatch on input: " + in, treeBase, treeOpt);
		}
	}

	@Test
	public void testGiantArmExtractionAllModesParityAndErrorRecovery() throws Exception {
		// Build a grammar with 3 sparse >= 128 B lookupswitch LL1AltBlocks:
		//  1) deferredSync outer LL1 choice (rule sDeferredSync)
		//  2) deferredRule outer LL1 choice with # AltLabels (rule sDeferredRule)
		//  3) standard inner LL1 choice inside a rule with leading token (rule sStandard)
		//  4) LL1OptionalBlock with identical sparse shape (MUST NOT extract giant arm!)
		StringBuilder g = new StringBuilder();
		g.append("grammar SparseGiant;\n");
		g.append("prog : sDeferredSync sDeferredRule sStandard sOptBlock EOF ;\n");
		// Place arms with widely spaced tokens so span + 5 > 3 + 2 * N (lookupswitch >= 128 B)
		// while giant arm has 20 contiguous tokens (K1..K20 -> 1 bitmask word, 1*3 < 20, saves > 100 B).
		g.append("sDeferredSync : S1 | S2 | S3 | (");
		appendTokenRange(g, "K", 1, 20, " | ");
		g.append(") ;\n");
		g.append("sDeferredRule : S1 # DR1 | S2 # DR2 | S3 # DR3 | (");
		appendTokenRange(g, "K", 1, 20, " | ");
		g.append(") # DRGiant ;\n");
		// Control-flow action in one arm disables deferredSync -> exercises switch (_la = _syncLa(...))!
		g.append("sStandard : MARK (S1 { if (false) return _localctx; } | S2 | S3 | (");
		appendTokenRange(g, "K", 1, 20, " | ");
		g.append(")) ;\n");
		g.append("sOptBlock : (S1 | S2 | S3 | (");
		appendTokenRange(g, "K", 1, 20, " | ");
		g.append("))? END ;\n");

		g.append("MARK : 'mark' ;\nEND : 'end' ;\nS1 : 's1' ;\n");
		// Add 60 spacer tokens between S1, S2, S3, and K1..K20 to guarantee sparse lookupswitch!
		for (int i = 1; i <= 25; i++) g.append("PAD_A").append(i).append(" : 'pa").append(i).append("' ;\n");
		g.append("S2 : 's2' ;\n");
		for (int i = 1; i <= 25; i++) g.append("PAD_B").append(i).append(" : 'pb").append(i).append("' ;\n");
		g.append("S3 : 's3' ;\n");
		for (int i = 1; i <= 25; i++) g.append("PAD_C").append(i).append(" : 'pc").append(i).append("' ;\n");
		for (int i = 1; i <= 20; i++) g.append("K").append(i).append(" : 'k").append(i).append("' ;\n");
		g.append("BAD : 'bad' ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		String grammar = g.toString();

		// Verify 0-byte ST4 vs DirectJava parity across monolithic & split.
		assertSt4DirectParity("SparseGiant.g4", grammar, false);
		assertSt4DirectParity("SparseGiant.g4", grammar, true);

		Map<String, String> optFiles = generateFiles("SparseGiant.g4", grammar, false, false, true, true, true);
		Map<String, String> baseFiles = generateFiles("SparseGiant.g4", grammar, false, false, false, false, true);
		Map<String, String> nonCompactFiles = generateFiles("SparseGiant.g4", grammar, false, true, true, true, false);
		String src = optFiles.get("SparseGiantParser.java");
		assertTrue("Expected deferredSync switch (_la = _laAt(", src.contains("switch (_la = _laAt("));
		assertTrue("Expected deferredRule switch (_la = _input.LA(1))", src.contains("switch (_la = _input.LA(1))"));
		assertTrue("Expected standard switch (_la = _syncLa(", src.contains("switch (_la = _syncLa("));

		// LL1OptionalBlock MUST NOT have giant-arm extraction (no "switch (_la =" inside sOptBlock).
		int optStart = src.indexOf("sOptBlock()");
		int optEnd = src.indexOf("return _localctx; }", optStart);
		assertFalse("LL1OptionalBlock must never extract giant arm",
			src.substring(optStart, optEnd).contains("switch (_la ="));

		// Verify bytecode reduction on all 3 extracted rules and strict javac compile.
		Map<String, Integer> lenOpt = compileAndMeasureMethodLengths(optFiles, "SparseGiantParser");
		Map<String, Integer> lenBase = compileAndMeasureMethodLengths(baseFiles, "SparseGiantParser");
		for (String rule : new String[]{ "sDeferredSync", "sDeferredRule", "sStandard" }) {
			assertTrue("Expected bytecode savings in " + rule + ": opt=" + lenOpt.get(rule) + " base=" + lenBase.get(rule),
				lenOpt.get(rule) < lenBase.get(rule));
		}

		// Execute valid AND syntax-error recovery inputs (single-token deletion triggers _syncChoiceMiss / !_synced retry!).
		File dirOpt = compileStrict(optFiles);
		File dirBase = compileStrict(baseFiles);
		File dirNonCompact = compileStrict(nonCompactFiles);
		String[] inputs = {
			"k1 k20 mark k10 k5 end",
			"s1 s2 mark s3 end",
			"bad k15 bad k7 mark bad k3 end",   // triggers deferredSync & deferredRule recovery retry refreshing _la!
			"bad s2 bad k1 mark bad s1 end"
		};
		for (String in : inputs) {
			String treeOpt = runGeneratedParser(dirOpt, "SparseGiant", "prog", in, true);
			String treeBase = runGeneratedParser(dirBase, "SparseGiant", "prog", in, true);
			String treeNonCompact = runGeneratedParser(dirNonCompact, "SparseGiant", "prog", in, true);
			assertEquals("Parse/recovery tree mismatch (compact) on: " + in, treeBase, treeOpt);
			assertEquals("Parse/recovery tree mismatch (non-compact) on: " + in, treeBase, treeNonCompact);
		}
	}

	@Test
	public void testHugeNormalRuleOutliningC2CeilingSplitParserAndDedup() throws Exception {
		// Build a synthetic > 10,000 B rule with:
		//  - repeated >= 3-term TestSetInline (triggering Pass 1 _inSet_* dedup!)
		//  - @members colliding with _inSet_bigStmt_0 and _bigStmt_alt_0 (proving collision avoidance!)
		//  - 45 heavy LL(1) switch arms (some with # AltLabels, nested loops using _la/_alt,
		//    and 2 arms containing user Action / rule-arg that MUST stay inline!).
		StringBuilder g = new StringBuilder();
		g.append("grammar HugeNormal;\n");
		g.append("@members {\n");
		g.append("    private static boolean _inSet_bigStmt_0(int x) { return x == 0; }\n");
		g.append("    private void _bigStmt_alt_0() {}\n");
		g.append("    int sideEffect = 0;\n");
		g.append("}\n");
		g.append("prog : bigStmt+ EOF ;\n");
		g.append("bigStmt\n");
		// Arm 0: unsafe user action -> must NOT be outlined
		g.append("    : A0 { sideEffect++; } leaf leaf leaf # Arm0\n");
		// Arm 1: unsafe InvokeRule with arg -> must NOT be outlined
		g.append("    | A1 subWithArg[1] leaf leaf # Arm1\n");
		// Arms 2..45: safe heavy arms with repeated 3-word set test, labels, nested optional/star blocks
		String threeWordSet = "(A0 | A1 | A2 | A3 | K70 | K71 | K72 | K73 | K140 | K141 | K142 | K143)";
		for (int i = 2; i <= 45; i++) {
			g.append("    | A").append(i).append(" x=leaf ");
			if (i % 4 == 0) {
				g.append(threeWordSet).append(" ");
			}
			if (i % 5 == 0) {
				g.append("(leaf | leaf leaf)? ");
			}
			for (int k = 0; k < 12; k++) {
				g.append("leaf ");
			}
			g.append("# Arm").append(i).append("\n");
		}
		g.append("    ;\n");
		g.append("subWithArg[int n] : leaf ;\n");
		g.append("leaf : ID ;\n");
		for (int i = 0; i <= 45; i++) {
			g.append("A").append(i).append(" : 'a").append(i).append("' ;\n");
		}
		for (int i = 46; i <= 145; i++) {
			g.append("K").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		g.append("ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		String grammar = g.toString();

		// 1. Verify 0-byte ST4 vs DirectJava parity (monolithic AND -split-parser!).
		assertSt4DirectParity("HugeNormal.g4", grammar, false);
		assertSt4DirectParity("HugeNormal.g4", grammar, true);

		// 2. Measure actual bytecode code_length without vs with F04-HUGE outlining.
		Map<String, String> unoutlined = generateFiles("HugeNormal.g4", grammar, false, false, false, true, true);
		Map<String, String> outlined = generateFiles("HugeNormal.g4", grammar, false, false, true, true, true);
		Map<String, String> outlinedSplit = generateFiles("HugeNormal.g4", grammar, true, false, true, true, true);

		Map<String, Integer> lenRaw = compileAndMeasureMethodLengths(unoutlined, "HugeNormalParser");
		Map<String, Integer> lenOpt = compileAndMeasureMethodLengths(outlined, "HugeNormalParser");
		Map<String, Integer> lenSplit = compileAndMeasureMethodLengths(outlinedSplit, "HugeNormalParser");

		assertTrue("Raw huge rule must exceed 8,000 B C2 cliff to test F04-HUGE, got: " + lenRaw.get("bigStmt"),
			lenRaw.get("bigStmt") > 8000);
		assertTrue("Outlined bigStmt must be strictly < 8,000 B, got: " + lenOpt.get("bigStmt"),
			lenOpt.get("bigStmt") < 8000);
		assertTrue("Split-parser outlined bigStmt must be strictly < 8,000 B, got: " + lenSplit.get("bigStmt"),
			lenSplit.get("bigStmt") < 8000);

		int helperCount = 0;
		int inSetCount = 0;
		for (Map.Entry<String, Integer> e : lenOpt.entrySet()) {
			if (e.getKey().startsWith("_bigStmt_alt_")) {
				helperCount++;
				assertTrue("Outlined helper " + e.getKey() + " must be < 8,000 B: " + e.getValue(),
					e.getValue() < 8000);
			}
			if (e.getKey().startsWith("_inSet_bigStmt_")) {
				inSetCount++;
			}
		}
		assertTrue("Expected outlined switch-arm helpers", helperCount >= 5);
		assertTrue("Expected deduplicated _inSet helper", inSetCount >= 1);

		String optSrc = outlined.get("HugeNormalParser.java");
		assertTrue("Collision-proof naming must skip @members _inSet_bigStmt_0", optSrc.contains("_inSet_bigStmt_1("));
		assertTrue("Collision-proof naming must skip @members _bigStmt_alt_0", optSrc.contains("_bigStmt_alt_1("));
		assertTrue("Split-parser helper must qualify context with HugeNormalParserContexts.",
			outlinedSplit.get("HugeNormalParser.java").contains("HugeNormalParserContexts.BigStmtContext _localctx"));

		// 3. Execute unoutlined, outlined monolithic, and outlined split parsers on inputs exercising
		//    unsafe arms (A0, A1), dedup set arms (A4), nested-alt arms (A5), and normal outlined arms (A20, A45).
		File dirRaw = compileStrict(unoutlined);
		File dirOpt = compileStrict(outlined);
		File dirSplit = compileStrict(outlinedSplit);
		String input = "a0 id id id  a1 id id id  a4 id k70 id id id id id id id id id id id id  "
			+ "a5 id id id id id id id id id id id id id id  a45 id id id id id id id id id id id id id";
		String treeRaw = runGeneratedParser(dirRaw, "HugeNormal", "prog", input, false);
		String treeOpt = runGeneratedParser(dirOpt, "HugeNormal", "prog", input, false);
		String treeSplit = runGeneratedParser(dirSplit, "HugeNormal", "prog", input, false);
		assertEquals("Outlined monolithic parse tree mismatch", treeRaw, treeOpt);
		assertEquals("Outlined split-parser parse tree mismatch", treeRaw, treeSplit);
	}

	@Test
	public void testHugeLeftRecursiveRuleOutliningParityAndExecution() throws Exception {
		// > 24 binary/postfix left-recursive operator arms (disqualifies directPrecSwitch -> tests
		// inner AltBlock arms with leading RecRuleAltStartAction + direct precedence SemPred!).
		StringBuilder g = new StringBuilder();
		g.append("grammar HugeLeftRec;\n");
		g.append("prog : expr EOF ;\n");
		g.append("expr\n");
		g.append("    : ID # AtomId\n");
		g.append("    | INT # AtomInt\n");
		for (int i = 1; i <= 48; i++) {
			g.append("    | left=expr OP").append(i)
				.append(" ID ID ID ID ID ID ID ID ID ID right=expr # BinOp").append(i).append("\n");
		}
		g.append("    ;\n");
		for (int i = 1; i <= 48; i++) {
			g.append("OP").append(i).append(" : 'op").append(i).append("' ;\n");
		}
		g.append("ID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		String grammar = g.toString();

		assertSt4DirectParity("HugeLeftRec.g4", grammar, false);
		assertSt4DirectParity("HugeLeftRec.g4", grammar, true);

		Map<String, String> raw = generateFiles("HugeLeftRec.g4", grammar, false, false, false, true, true);
		Map<String, String> opt = generateFiles("HugeLeftRec.g4", grammar, false, false, true, true, true);
		Map<String, String> split = generateFiles("HugeLeftRec.g4", grammar, true, false, true, true, true);

		Map<String, Integer> lenRaw = compileAndMeasureMethodLengths(raw, "HugeLeftRecParser");
		Map<String, Integer> lenOpt = compileAndMeasureMethodLengths(opt, "HugeLeftRecParser");
		assertTrue("Raw huge left-rec expr must exceed 8,000 B, got: " + lenRaw.get("expr"), lenRaw.get("expr") > 8000);
		assertTrue("Outlined left-rec expr must be < 8,000 B, got: " + lenOpt.get("expr"), lenOpt.get("expr") < 8000);

		File dirRaw = compileStrict(raw);
		File dirOpt = compileStrict(opt);
		File dirSplit = compileStrict(split);
		String input = "x op1 a b c d e f g h i j 1 op32 a b c d e f g h i j y op5 a b c d e f g h i j 2";
		String treeRaw = runGeneratedParser(dirRaw, "HugeLeftRec", "prog", input, false);
		String treeOpt = runGeneratedParser(dirOpt, "HugeLeftRec", "prog", input, false);
		String treeSplit = runGeneratedParser(dirSplit, "HugeLeftRec", "prog", input, false);
		assertEquals("Left-rec outlined parse tree mismatch", treeRaw, treeOpt);
		assertEquals("Left-rec split parse tree mismatch", treeRaw, treeSplit);
	}

	private static void appendTokenRange(StringBuilder sb, String prefix, int from, int to, String sep) {
		for (int i = from; i <= to; i++) {
			if (i > from) sb.append(sep);
			sb.append(prefix).append(i);
		}
	}

	private void assertCalibrationWithin15Percent(File grammarFile) throws Exception {
		File outDir = new File(tmpdir, "calib-" + grammarFile.getName() + "-" + System.nanoTime() + "-" + DIR_SEQ.incrementAndGet());
		assertTrue(outDir.mkdirs());
		Tool tool = new Tool(new String[]{
			"-o", outDir.getAbsolutePath(), "-Xexact-output-dir", grammarFile.getAbsolutePath()
		});
		GrammarRootAST ast = tool.parseGrammar(grammarFile.getAbsolutePath());
		Grammar g = tool.createGrammar(ast);
		g.fileName = grammarFile.getAbsolutePath();
		tool.process(g, true);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);

		Method estMethod = Class.forName("org.antlr.v4.codegen.RuleBytecodeEstimator")
			.getDeclaredMethod("estimate", RuleFunction.class, Grammar.class);
		estMethod.setAccessible(true);

		Map<String, String> generated = readJavaFiles(outDir);
		String parserClass = file.parser.name;
		Map<String, Integer> actual = compileAndMeasureMethodLengths(generated, parserClass);

		int checked = 0;
		for (RuleFunction rf : file.parser.funcs) {
			Integer act = actual.get(rf.name);
			if (act == null || act < 200) continue;
			int est = (Integer) estMethod.invoke(null, rf, g);
			double pct = Math.abs(est - act) * 100.0 / act;
			assertTrue(grammarFile.getName() + "." + rf.name + " estimation error " + pct
					+ "% exceeds 15% (actual=" + act + ", est=" + est + ")",
				pct <= 15.0);
			checked++;
		}
		assertTrue("Expected rules >= 200 B in " + grammarFile.getName(), checked >= 4);
	}

	private void assertSt4DirectParityFromFile(File grammarFile, boolean splitParser) throws Exception {
		Map<String, String> direct = generateFromGrammarFile(grammarFile, splitParser, false, true, true, true);
		Map<String, String> st4 = generateFromGrammarFile(grammarFile, splitParser, true, true, true, true);
		assertEquals("File set mismatch for " + grammarFile.getName() + " (split=" + splitParser + ")",
			st4.keySet(), direct.keySet());
		for (String f : st4.keySet()) {
			assertEquals("ST4 vs DirectJava byte diff in " + f + " (split=" + splitParser + ")",
				st4.get(f), direct.get(f));
		}
	}

	private void assertSt4DirectParity(String fileName, String grammar, boolean splitParser) throws Exception {
		File gfile = writeGrammarFile(fileName, grammar);
		assertSt4DirectParityFromFile(gfile, splitParser);
	}

	private Map<String, String> generateFilesFromFile(File grammarFile, boolean splitParser, boolean forceSt4,
													  boolean hugeOutlining, boolean compactSwitch,
													  boolean compactControlFlow) throws Exception
	{
		return generateFromGrammarFile(grammarFile, splitParser, forceSt4,
			hugeOutlining, compactSwitch, compactControlFlow);
	}

	private Map<String, String> generateFiles(String fileName, String grammar, boolean splitParser,
											  boolean forceSt4, final boolean hugeOutlining,
											  final boolean compactSwitch, final boolean compactControlFlow)
		throws Exception
	{
		return generateFromGrammarFile(writeGrammarFile(fileName, grammar), splitParser, forceSt4,
			hugeOutlining, compactSwitch, compactControlFlow);
	}

	private File writeGrammarFile(String fileName, String grammar) throws IOException {
		File gdir = new File(tmpdir, "gram-" + fileName.replace('.', '_'));
		if (!gdir.exists()) assertTrue(gdir.mkdirs());
		File gfile = new File(gdir, fileName);
		try (FileOutputStream fos = new FileOutputStream(gfile)) {
			fos.write(grammar.getBytes(StandardCharsets.UTF_8));
		}
		return gfile;
	}

	private Map<String, String> generateFromGrammarFile(File gfile, boolean splitParser,
														boolean forceSt4, final boolean hugeOutlining,
														final boolean compactSwitch, final boolean compactControlFlow)
		throws Exception
	{
		File dir = new File(tmpdir, "out-" + System.nanoTime() + "-" + DIR_SEQ.incrementAndGet());
		assertTrue(dir.mkdirs());
		boolean prevTrack = STGroup.trackCreationEvents;
		STGroup.trackCreationEvents = forceSt4;
		try {
			List<String> args = new ArrayList<String>();
			args.add("-o");
			args.add(dir.getAbsolutePath());
			args.add("-Xexact-output-dir");
			if (splitParser) args.add("-split-parser");
			args.add(gfile.getAbsolutePath());
			Tool tool = new Tool(args.toArray(new String[0]));
			ErrorQueue eq = new ErrorQueue(tool);
			tool.addListener(eq);
			GrammarRootAST ast = tool.parseGrammar(gfile.getAbsolutePath());
			Grammar g = tool.createGrammar(ast);
			g.fileName = gfile.getAbsolutePath();
			if (hugeOutlining && compactSwitch && compactControlFlow) {
				tool.process(g, true);
				assertTrue("Unexpected grammar errors: " + eq.errors, eq.errors.isEmpty());
				return readJavaFiles(dir);
			}
			tool.process(g, false);
			assertTrue("Unexpected grammar errors: " + eq.errors, eq.errors.isEmpty());

			if (g.implicitLexer != null) {
				new org.antlr.v4.codegen.CodeGenPipeline(g.implicitLexer).process();
			}
			CodeGenerator pgen = new CodeGenerator(g) {
				private Target customTarget;

				@Override
				public Target getTarget() {
					if (customTarget == null) {
						customTarget = new JavaTarget(this) {
							@Override public boolean supportsHugeRuleOutlining() { return hugeOutlining; }
							@Override public boolean supportsCompactSwitchLowering() { return compactSwitch; }
							@Override public boolean supportsCompactControlFlow() { return compactControlFlow; }
						};
					}
					return customTarget;
				}
			};
			pgen.write(pgen.generateParser(false), pgen.getRecognizerFileName(false));
			if (tool.gen_listener) {
				pgen.write(pgen.generateListener(false), pgen.getListenerFileName(false));
				pgen.write(pgen.generateBaseListener(false), pgen.getBaseListenerFileName(false));
			}
			return readJavaFiles(dir);
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
		}
	}

	private static Map<String, String> readJavaFiles(File dir) throws IOException {
		Map<String, String> files = new TreeMap<String, String>();
		File[] list = dir.listFiles();
		if (list != null) {
			for (File f : list) {
				if (f.isFile() && f.getName().endsWith(".java")) {
					files.put(f.getName(), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
				}
			}
		}
		return files;
	}

	private File compileStrict(Map<String, String> sources) throws Exception {
		File dir = new File(tmpdir, "cls-" + System.nanoTime() + "-" + DIR_SEQ.incrementAndGet());
		assertTrue(dir.mkdirs());
		List<File> javaFiles = new ArrayList<File>();
		for (Map.Entry<String, String> e : sources.entrySet()) {
			File f = new File(dir, e.getKey());
			try (FileOutputStream fos = new FileOutputStream(f)) {
				fos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
			}
			javaFiles.add(f);
		}
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK compiler required", compiler);
		DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
		try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, null, StandardCharsets.UTF_8)) {
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(javaFiles);
			List<String> opts = Arrays.asList(
				"-source", "1.8", "-target", "1.8",
				"-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror", "-proc:none",
				"-cp", System.getProperty("java.class.path"),
				"-d", dir.getAbsolutePath()
			);
			Boolean ok = compiler.getTask(null, fm, diags, opts, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				StringBuilder msg = new StringBuilder("Strict javac failed:\n");
				for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
					msg.append(d.toString()).append('\n');
				}
				throw new AssertionError(msg.toString());
			}
		}
		return dir;
	}

	private Map<String, Integer> compileAndMeasureMethodLengths(Map<String, String> sources, String className)
		throws Exception
	{
		File dir = compileStrict(sources);
		File clsFile = new File(dir, className + ".class");
		assertTrue("Missing compiled class " + clsFile, clsFile.isFile());
		return parseClassMethodCodeLengths(Files.readAllBytes(clsFile.toPath()));
	}

	private static Map<String, Integer> parseClassMethodCodeLengths(byte[] bytes) throws IOException {
		DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
		assertEquals(0xCAFEBABE, in.readInt());
		in.readUnsignedShort(); // minor
		int major = in.readUnsignedShort();
		assertEquals("Expected Java 8 classfile major 52", 52, major);
		int cpCount = in.readUnsignedShort();
		String[] cpUtf8 = new String[cpCount];
		for (int i = 1; i < cpCount; i++) {
			int tag = in.readUnsignedByte();
			switch (tag) {
				case 1: cpUtf8[i] = in.readUTF(); break;
				case 7: case 8: case 16: case 19: case 20: in.skipBytes(2); break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 18: in.skipBytes(4); break;
				case 5: case 6: in.skipBytes(8); i++; break;
				case 15: in.skipBytes(3); break;
				default: throw new IOException("Unexpected CP tag: " + tag);
			}
		}
		in.skipBytes(6); // access, this, super
		int ifCount = in.readUnsignedShort();
		in.skipBytes(ifCount * 2);
		int fieldCount = in.readUnsignedShort();
		for (int i = 0; i < fieldCount; i++) {
			in.skipBytes(6);
			int ac = in.readUnsignedShort();
			for (int a = 0; a < ac; a++) {
				in.skipBytes(2);
				in.skipBytes(in.readInt());
			}
		}
		int methodCount = in.readUnsignedShort();
		Map<String, Integer> lengths = new LinkedHashMap<String, Integer>();
		for (int i = 0; i < methodCount; i++) {
			in.skipBytes(2); // access
			String name = cpUtf8[in.readUnsignedShort()];
			in.skipBytes(2); // desc
			int ac = in.readUnsignedShort();
			for (int a = 0; a < ac; a++) {
				String attr = cpUtf8[in.readUnsignedShort()];
				int attrLen = in.readInt();
				if ("Code".equals(attr)) {
					in.skipBytes(4); // max_stack, max_locals
					int codeLen = in.readInt();
					in.skipBytes(attrLen - 8);
					Integer prev = lengths.get(name);
					if (prev == null || codeLen > prev) {
						lengths.put(name, codeLen);
					}
				}
				else {
					in.skipBytes(attrLen);
				}
			}
		}
		return lengths;
	}

	private static String runGeneratedParser(File classDir, String grammarName, String startRule,
											 String input, boolean allowErrors) throws Exception
	{
		try (URLClassLoader cl = new URLClassLoader(
				new URL[]{ classDir.toURI().toURL() },
				TestHugeRuleOutliningAndCompactSwitch.class.getClassLoader())) {
			Class<?> lexerCls = cl.loadClass(grammarName + "Lexer");
			Class<?> parserCls = cl.loadClass(grammarName + "Parser");
			Lexer lexer = (Lexer) lexerCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
			CommonTokenStream tokens = new CommonTokenStream(lexer);
			Parser parser = (Parser) parserCls.getConstructor(TokenStream.class).newInstance(tokens);
			lexer.removeErrorListeners();
			parser.removeErrorListeners();
			ParserRuleContext ctx = (ParserRuleContext) parserCls.getMethod(startRule).invoke(parser);
			if (!allowErrors) {
				assertEquals("Unexpected syntax errors", 0, parser.getNumberOfSyntaxErrors());
			}
			return ctx.toStringTree(parser) + "|errs=" + parser.getNumberOfSyntaxErrors();
		}
	}

	private static File findRepoFile(String relativePath) {
		File cur = new File(System.getProperty("user.dir"));
		for (int i = 0; i < 6 && cur != null; i++) {
			File candidate = new File(cur, relativePath);
			if (candidate.isFile()) return candidate;
			cur = cur.getParentFile();
		}
		throw new AssertionError("Could not locate " + relativePath + " from " + System.getProperty("user.dir"));
	}
}
