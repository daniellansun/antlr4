/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.STGroup;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive codegen, ST4 vs {@code DirectJava} 0-byte parity, default-rule
 * invariance, split-parser, and strict {@code javac -Werror} compilation tests
 * for opt-in {@code -flat-cst} ({@link Target#supportsFlatCst()}).
 */
public class TestFlatCstCodegen {

	private static final String FLAT_CST_STUB =
		"package org.antlr.v4.runtime.tree.flat;\n" +
		"import org.antlr.v4.runtime.Parser;\n" +
		"import org.antlr.v4.runtime.ParserRuleContext;\n" +
		"import org.antlr.v4.runtime.RecognitionException;\n" +
		"import org.antlr.v4.runtime.Token;\n" +
		"public final class FlatCst { }\n";

	private static final String FLAT_CST_BUILDER_STUB =
		"package org.antlr.v4.runtime.tree.flat;\n" +
		"import org.antlr.v4.runtime.Parser;\n" +
		"import org.antlr.v4.runtime.ParserRuleContext;\n" +
		"import org.antlr.v4.runtime.RecognitionException;\n" +
		"import org.antlr.v4.runtime.Token;\n" +
		"import org.antlr.v4.runtime.misc.NotNull;\n" +
		"import org.antlr.v4.runtime.misc.Nullable;\n" +
		"public final class FlatCstBuilder {\n" +
		"  public static FlatCstBuilder begin(@NotNull Parser p) { return new FlatCstBuilder(); }\n" +
		"  public FlatCst finish() { return new FlatCst(); }\n" +
		"  public void end() {}\n" +
		"  public int enterRule(int r, int s, int ps) { return 0; }\n" +
		"  public int enterRule(int r, int a, int s, int ps) { return 0; }\n" +
		"  public void setAlt(int a) {}\n" +
		"  public void exitRule() {}\n" +
		"  public int enterRecursionRule(int r, int s, int ps, int p) { return 0; }\n" +
		"  public int pushRecursion(int r, int a, int s) { return 0; }\n" +
		"  public void unrollRecursion(int m) {}\n" +
		"  public int la1() { return 0; }\n" +
		"  public int la(int k) { return 0; }\n" +
		"  public void sync(int s) throws RecognitionException {}\n" +
		"  public int syncLa(int s) throws RecognitionException { return 0; }\n" +
		"  public int laAt(int s) throws RecognitionException { return 0; }\n" +
		"  public boolean syncChoiceMiss() throws RecognitionException { return false; }\n" +
		"  public int adaptivePredict(int d) { return 0; }\n" +
		"  public int syncPredict(int s, int d) throws RecognitionException { return 0; }\n" +
		"  public boolean canDirectPrecSwitch() { return true; }\n" +
		"  public boolean precpred(int p) { return true; }\n" +
		"  public boolean sempred(int r, int p) { return true; }\n" +
		"  public void match(int s, int t) throws RecognitionException {}\n" +
		"  public void matchEOF(int s) throws RecognitionException {}\n" +
		"  public void matchWildcard(int s) throws RecognitionException {}\n" +
		"  public void consume(int s) {}\n" +
		"  public void matchOpt(int ds, int ms, int t) throws RecognitionException {}\n" +
		"  public void matchStar(int ss, int ms, int lbs, int t) throws RecognitionException {}\n" +
		"  public void matchOptPredict(int ds, int ms, int dec, int a, int t) throws RecognitionException {}\n" +
		"  public void matchStarPredict(int ss, int ms, int lbs, int dec, int ca, int t) throws RecognitionException {}\n" +
		"  public void matchSet(int s, boolean m) throws RecognitionException {}\n" +
		"  public void matchSet2(int s, int t1, int t2) throws RecognitionException {}\n" +
		"  public void matchSetMask(int s, int sh, long m) throws RecognitionException {}\n" +
		"  public void matchSetEOF(int s, boolean m) throws RecognitionException {}\n" +
		"  public void recover(@NotNull RecognitionException re) {}\n" +
		"  public void throwNoViableAlt(int s) throws RecognitionException {}\n" +
		"  public void throwFailedPredicate(int s, @Nullable String p) throws RecognitionException {}\n" +
		"  public void throwFailedPredicate(int s, @Nullable String p, @Nullable String m) throws RecognitionException {}\n" +
		"}\n";

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testFullFeatureMatrixParityAndStrictCompileMonolithicAndSplit() throws Exception {
		String grammar =
			"grammar FlatKitchen;\n" +
			"@members { int hits = 0; boolean ok() { return true; } }\n" +
			"prog : stmt+ emptyRule EOF ;\n" +
			"emptyRule : ;\n" +
			"stmt\n" +
			"  : t=ID '=' e=expr ';'                         # AssignStmt\n" +
			"  | 'return' expr? ';'                          # ReturnStmt\n" +
			"  | 'check' predRule ';'                        # PredStmt\n" +
			"  | 'loop' (ID* SEMI? COMMA+ | (ID | INT)+) ';' # LoopStmt\n" +
			"  | 'ng' ID+? INT*? (SEMI | COMMA)?? ';'        # NonGreedyStmt\n" +
			"  | 'optP' SEMI? SEMI ';'                       # OptPredSingleStmt\n" +
			"  | 'starP' ID* ID ';'                          # StarPredSingleStmt\n" +
			"  | 'sets' ~(SEMI | COMMA) . (ID | INT | SEMI | COMMA | EOF) ';' # SetStmt\n" +
			"  | 'opt2' (ID | INT)? ';'                      # OptMultiStmt\n" +
			"  | 'optAmb' (ID '=' ID | ID ':' INT)? ';'      # OptAmbMultiStmt\n" +
			"  | 'plusAmb' (ID '=' ID | ID ':' INT)+ ';'     # PlusAmbMultiStmt\n" +
			"  | 'll1if' ((ID | INT | SEMI) ID | (COMMA | '=' | ':') INT) ';' # Ll1IfStmt\n" +
			"  | 'll1opt' (ID ID | INT INT)? 'end' # Ll1OptIfStmt\n" +
			"  | 'll1optSw' (ID '=' ID | INT ':' INT | SEMI '+' SEMI | COMMA '-' COMMA)? 'end' # Ll1OptSwitchStmt\n" +
			"  | 'eofAlt' eofOrSemi ';'                      # EofAltStmt\n" +
			"  | 'priv' privHelper ';'                       # PrivStmt\n" +
			"  | 'act' (ID { int localA = 1; hits += localA; } | INT { int localA = 2; hits += localA; }) ';' # ActStmt\n" +
			"  | 'amb' ambChoice ';'                         # AmbStmt\n" +
			"  ;\n" +
			"privHelper : ID ;\n" +
			"eofOrSemi : SEMI ID | EOF ;\n" +
			"ambChoice\n" +
			"  : ID '(' ID ')' # CallForm\n" +
			"  | ID '[' ID ']' # IndexForm\n" +
			"  | ID '.' ID     # DotForm\n" +
			"  ;\n" +
			"predRule\n" +
			"  : {ok()}? ID\n" +
			"  | {ok()}?<fail='fixed'> INT\n" +
			"  | {ok()}?<fail={\"dyn\" + hits}> SEMI\n" +
			"  ;\n" +
			"expr\n" +
			"  : a=expr op=('*' | '/') b=expr  # MulDiv\n" +
			"  | a=expr op=('+' | '-') b=expr  # AddSub\n" +
			"  | '(' expr ')'                  # Parens\n" +
			"  | xs+=ID+                       # IdList\n" +
			"  | INT                           # IntLit\n" +
			"  ;\n" +
			"SEMI  : ';' ;\n" +
			"COMMA : ',' ;\n" +
			"ID    : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT   : [0-9]+ ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n";

		File gFile = writeGrammar("FlatKitchen.g4", grammar);
		Map<String, String> mono = assertFlatParityVsSt4(gFile, false, "-package", "org.example.flat");
		Map<String, String> split = assertFlatParityVsSt4(gFile, true, "-package", "org.example.flat");

		String monoParser = mono.get("FlatKitchenParser.java");
		assertTrue(monoParser.contains("import org.antlr.v4.runtime.tree.flat.FlatCst;"));
		assertTrue(monoParser.contains("public final FlatCst progFlat() throws RecognitionException"));
		assertTrue(monoParser.contains("private void _expr_flat(FlatCstBuilder _fc, int _inv, int _p)"));
		assertTrue(monoParser.contains("_fc.pushRecursion(RULE_expr,"));
		assertTrue(monoParser.contains("_fc.unrollRecursion(_recMark);"));
		assertTrue(monoParser.contains("_fc.matchWildcard("));
		assertTrue(monoParser.contains("_fc.matchEOF("));
		assertTrue(monoParser.contains("_fc.matchOpt("));
		assertTrue(monoParser.contains("_fc.matchStar("));
		assertTrue(monoParser.contains("_fc.matchOptPredict("));
		assertTrue(monoParser.contains("_fc.matchStarPredict("));
		assertTrue(monoParser.contains("_fc.throwFailedPredicate("));
		assertTrue(monoParser.contains("_precSwitchFlat"));
		assertFalse("Flat rule invocations must pass _inv directly instead of setState(...); _*_flat",
			monoParser.contains("); _expr_flat("));
		// EOF arm in LL(1) choice must never be promoted to _fc.consume(...)
		String nl = System.lineSeparator();
		int eofRuleStart = monoParser.indexOf("private void _eofOrSemi_flat(");
		assertTrue(eofRuleStart > 0);
		String eofRuleEndMarker = nl + "\t}" + nl;
		int eofRuleEnd = monoParser.indexOf(eofRuleEndMarker, eofRuleStart);
		assertTrue("Expected end of _eofOrSemi_flat", eofRuleEnd > eofRuleStart);
		String eofRuleSrc = monoParser.substring(eofRuleStart, eofRuleEnd + eofRuleEndMarker.length());
		assertTrue("EOF arm must keep _fc.matchEOF", eofRuleSrc.contains("_fc.matchEOF("));
		assertTrue("Non-EOF arm in eofOrSemi must promote to _fc.consume", eofRuleSrc.contains("_fc.consume("));
		assertFalse("Contexts file must not import FlatCst",
			split.get("FlatKitchenParserContexts.java").contains("FlatCst"));
		assertFalse("DFA file must not import FlatCst",
			split.get("FlatKitchenParserDFA.java").contains("FlatCst"));

		compileAllWithStubs(mono, "mono_kitchen");
		compileAllWithStubs(split, "split_kitchen");
	}

	@Test
	public void testJavaAndGroovyLikeFlatParityDefaultInvarianceAndStrictCompile() throws Exception {
		String nl = System.lineSeparator();
		for (String rel : new String[]{
			"perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4",
			"perf-testsuite/src/org/antlr/v4/test/runtime/java/api/GroovyLike.g4"
		}) {
			File gFile = resolveRepoFile(rel);
			String baseName = gFile.getName().replace(".g4", "");
			String parserFile = baseName + "Parser.java";

			// Default OFF vs Flat ON comparison
			File defDir = tmp.newFolder("def_" + baseName);
			runTool(gFile, defDir, false, false, false);
			Map<String, String> defFiles = readAllFiles(defDir);
			assertFalse("Default build must not contain FlatCst",
				defFiles.get(parserFile).contains("FlatCst"));

			Map<String, String> flatMono = assertFlatParityVsSt4(gFile, false);
			Map<String, String> flatSplit = assertFlatParityVsSt4(gFile, true);

			// Default rule methods must remain 100% character-for-character untouched
			String defSrc = defFiles.get(parserFile);
			String flatSrc = flatMono.get(parserFile);
			int firstFlatIdx = flatSrc.indexOf(nl + "\tpublic final FlatCst ");
			assertTrue("Expected FlatCst entries in " + parserFile, firstFlatIdx > 0);
			if ("JavaParser.java".equals(parserFile)) {
				assertTrue("Expected _fc.matchOpt in JavaParser flat methods",
					flatSrc.substring(firstFlatIdx).contains("_fc.matchOpt("));
				assertTrue("Expected _fc.matchOptPredict in JavaParser flat methods",
					flatSrc.substring(firstFlatIdx).contains("_fc.matchOptPredict("));
				assertFalse("Flat JavaParser must promote verified MatchSet in _classOrInterfaceModifier_flat to consume",
					flatSrc.substring(firstFlatIdx).contains("_fc.matchSetMask(276,"));
			}
			String defWithoutImport = defSrc;
			String flatPrefixStripped = flatSrc.substring(0, firstFlatIdx)
				.replace("import org.antlr.v4.runtime.tree.flat.FlatCst;" + nl, "")
				.replace("import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;" + nl, "");
			assertTrue("Every default rule method before flat entries must be untouched in " + parserFile,
				defWithoutImport.startsWith(flatPrefixStripped));

			compileAllWithStubs(flatMono, "mono_" + baseName);
			compileAllWithStubs(flatSplit, "split_" + baseName);
		}
	}

	@Test
	public void testHugeRuleOutliningCompactSwitchLl2AndCustomSuperClassFlatCompile() throws Exception {
		// 1. Custom superClass disables direct precedence -> exercises _fc.precpred(k) fallback
		String customSuper =
			"grammar CustomSuperLr;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"s : e EOF ;\n" +
			"e : e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		File csFile = writeGrammar("CustomSuperLr.g4", customSuper);
		Map<String, String> csMono = assertFlatParityVsSt4(csFile, false);
		String csSrc = csMono.get("CustomSuperLrParser.java");
		assertTrue("Custom superClass LR rule must setState before _fc.precpred",
			csSrc.contains("); if (!_fc.precpred("));
		compileAllWithStubs(csMono, "custom_super");

		// 1b. Direct precedence predicate followed by action (!deferSetState) must preserve setState parity
		String lrActionAfterPred =
			"grammar LrPrecState;\n" +
			"@members { int seen = 0; }\n" +
			"s : e EOF ;\n" +
			"e : e { seen += getState(); } '+' e | ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		File lrActFile = writeGrammar("LrPrecState.g4", lrActionAfterPred);
		Map<String, String> lrActMono = assertFlatParityVsSt4(lrActFile, false);
		String lrActSrc = lrActMono.get("LrPrecStateParser.java");
		assertTrue("Non-deferred direct precedence pred must emit setState before if (_p > ...)",
			lrActSrc.contains("); if (_p > "));
		compileAllWithStubs(lrActMono, "lr_prec_state");

		// 2. Huge rule triggering HugeRuleOutliner + CompactSwitchOptimizer giant arm
		StringBuilder huge = new StringBuilder();
		huge.append("grammar HugeFlat;\n");
		huge.append("start : big EOF ;\n");
		huge.append("big\n");
		for (int a = 0; a < 48; a++) {
			huge.append(a == 0 ? "  : " : "  | ");
			if (a == 0) {
				huge.append("(");
				for (int k = 0; k < 20; k++) {
					if (k > 0) huge.append(" | ");
					huge.append("G").append(k);
				}
				huge.append(") ");
			}
			else {
				huge.append("K").append(a).append(' ');
			}
			for (int s = 0; s < 24; s++) {
				huge.append("K").append((a + s) % 47 + 1).append(' ');
			}
			huge.append('\n');
		}
		huge.append("  ;\n");
		for (int k = 0; k < 20; k++) {
			huge.append("G").append(k).append(" : 'g").append(k).append("' ;\n");
		}
		for (int a = 1; a <= 47; a++) {
			huge.append("K").append(a).append(" : 'k").append(a).append("' ;\n");
		}
		huge.append("WS : [ \\t\\r\\n]+ -> skip ;\n");
		File hugeFile = writeGrammar("HugeFlat.g4", huge.toString());
		Map<String, String> hugeMono = assertFlatParityVsSt4(hugeFile, false);
		assertTrue("Huge rule must emit flat outlined helpers",
			hugeMono.get("HugeFlatParser.java").contains("_big_alt_0_flat(_fc)"));
		compileAllWithStubs(hugeMono, "huge_flat");

		// 3. Bounded LL(2) target flag + FlatCst together
		String ll2Grammar =
			"grammar Ll2Flat;\n" +
			"start : decl EOF ;\n" +
			"decl : ID '=' INT ';' | ID '(' ')' ';' | INT ';' ;\n" +
			"ID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		Tool ll2Tool = new Tool(new String[]{ "-flat-cst", "-no-listener" });
		GrammarRootAST root = ll2Tool.parseGrammarFromString(ll2Grammar);
		Grammar g = ll2Tool.createGrammar(root);
		g.fileName = "Ll2Flat.g4";
		ll2Tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g) {
			private final JavaTarget jt = new JavaTarget(this) {
				@Override public boolean supportsBoundedLL2Dispatch() { return true; }
			};
			@Override public Target getTarget() { return jt; }
		};
		String ll2Src = gen.generateParser(false).render();
		assertTrue("Expected flat LL(2) helper", ll2Src.contains("_ll2Predict_") && ll2Src.contains("_flat(FlatCstBuilder _fc)"));
		Map<String, String> ll2Map = new TreeMap<String, String>();
		ll2Map.put("Ll2FlatParser.java", ll2Src);
		compileAllWithStubs(ll2Map, "ll2_flat");
	}

	@Test
	public void testIneligibleGrammarSkipsFlatCstCleanlyWithWerrorAndUnsupportedOpFallback() throws Exception {
		String bad =
			"grammar IneligibleFlat;\n" +
			"start[int x] : ID EOF ;\n" +
			"ID : [a-z]+ ;\n";
		File gFile = writeGrammar("IneligibleFlat.g4", bad);
		File outDefault = tmp.newFolder("inelig_def");
		File outFlat = tmp.newFolder("inelig_flat");

		runTool(gFile, outDefault, false, false, false, "-Werror");
		List<String> infos = new ArrayList<String>();
		List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();
		Tool t = new Tool(new String[]{ "-o", outFlat.getAbsolutePath(), "-flat-cst", "-Werror", gFile.getAbsolutePath() });
		t.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { infos.add(msg); }
			@Override public void error(ANTLRMessage msg) {}
			@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
		});
		t.processGrammarsOnCommandLine();
		assertEquals("Ineligible -flat-cst must not error even under -Werror", 0, t.getNumErrors());
		assertTrue("Ineligible -flat-cst must not warn: " + warnings, warnings.isEmpty());
		assertTrue("Expected informational skip message, got: " + infos,
			!infos.isEmpty() && infos.get(0).contains("Skipping -flat-cst"));
		assertEquals("Ineligible -flat-cst output must match default byte-for-byte",
			readAllFiles(outDefault), readAllFiles(outFlat));

		// Defensive UnsupportedFlatOp fallback on custom Sync SrcOp
		Tool t2 = new Tool(new String[]{ "-flat-cst" });
		Grammar g2 = t2.createGrammar(t2.parseGrammarFromString("grammar CustomOp; s : ID ; ID : [a-z]+ ;"));
		g2.fileName = "CustomOp.g4";
		t2.process(g2, false);
		CodeGenerator gen2 = new CodeGenerator(g2);
		OutputModelController ctrl = gen2.createControllerForSplit();
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		pf.parser.flatCstEnabled = false;
		pf.parser.flatCstMethods = null;
		pf.parser.funcs.get(0).code.add(new Sync(ctrl.delegate, g2.getRule("s").ast, IntervalSet.of(1), 1, "s"));
		FlatCstCodeGenSupport.populateFlatCst(ctrl.delegate, g2, pf.parser);
		assertFalse("Unsupported custom SrcOp must cleanly abort FlatCst", pf.parser.flatCstEnabled);
		assertNull(pf.parser.flatCstMethods);

		// -Xforce-atn must disable flat verified LL(1) consume promotion and still compile cleanly
		String forceAtnGrammar =
			"grammar ForceAtnFlat;\n" +
			"s : (A B | B A) EOF ;\n" +
			"A : 'a' ;\nB : 'b' ;\n";
		File faFile = writeGrammar("ForceAtnFlat.g4", forceAtnGrammar);
		Map<String, String> faMono = assertFlatParityVsSt4(faFile, false, "-Xforce-atn");
		assertFalse("-Xforce-atn must not emit _fc.consume(", faMono.get("ForceAtnFlatParser.java").contains("_fc.consume("));
		compileAllWithStubs(faMono, "force_atn_flat");

		// ThrowNoViableAlt without ATN state must preserve active getState() instead of clobbering with startState
		RuleFunction rf = pf.parser.funcs.get(0);
		ThrowNoViableAlt noStateErr = new ThrowNoViableAlt(ctrl.delegate, g2.getRule("s").ast, IntervalSet.of(1));
		noStateErr.ast = null;
		java.io.StringWriter sw = new java.io.StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, "\n", -1);
		FlatCstRuleEmitter.EmitContext ectx = new FlatCstRuleEmitter.EmitContext(pf.parser, g2, rf, false);
		FlatCstOpEmitter.emitSrcOp(dw, ectx, noStateErr);
		assertEquals("_fc.throwNoViableAlt(getState());", sw.toString());
	}

	private Map<String, String> assertFlatParityVsSt4(File gFile, boolean split, String... extraArgs) throws Exception {
		File st4Dir = tmp.newFolder("st4_" + (split ? "split_" : "mono_") + gFile.getName());
		File directDir = tmp.newFolder("dir_" + (split ? "split_" : "mono_") + gFile.getName());
		runTool(gFile, st4Dir, true, split, true, extraArgs);
		runTool(gFile, directDir, false, split, true, extraArgs);

		Map<String, String> expected = readAllFiles(st4Dir);
		Map<String, String> actual = readAllFiles(directDir);
		assertEquals("Generated file set mismatch (split=" + split + ") for " + gFile.getName(),
			expected.keySet(), actual.keySet());
		for (Map.Entry<String, String> entry : expected.entrySet()) {
			assertEquals("ST4 vs DirectJava byte diff in " + entry.getKey() + " (split=" + split + ")",
				entry.getValue(), actual.get(entry.getKey()));
		}
		return actual;
	}

	private static void runTool(File gFile, File outDir, boolean forceSt4, boolean split, boolean flatCst,
								String... extraArgs) {
		boolean prevTrack = STGroup.trackCreationEvents;
		STGroup.trackCreationEvents = forceSt4;
		try {
			List<String> args = new ArrayList<String>();
			args.add("-o");
			args.add(outDir.getAbsolutePath());
			if (split) {
				args.add("-split-parser");
			}
			if (flatCst) {
				args.add("-flat-cst");
			}
			Collections.addAll(args, extraArgs);
			args.add(gFile.getAbsolutePath());
			Tool tool = new Tool(args.toArray(new String[0]));
			tool.processGrammarsOnCommandLine();
			assertEquals("Unexpected tool errors (forceSt4=" + forceSt4 + ", split=" + split + ") for " + gFile.getName(),
				0, tool.getNumErrors());
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
		}
	}

	private void compileAllWithStubs(Map<String, String> files, String tag) throws Exception {
		File srcDir = tmp.newFolder("src_" + tag);
		File outDir = tmp.newFolder("cls_" + tag);
		List<File> javaFiles = new ArrayList<File>();

		File stubDir = new File(srcDir, "org/antlr/v4/runtime/tree/flat");
		assertTrue(stubDir.mkdirs());
		File stub1 = new File(stubDir, "FlatCst.java");
		File stub2 = new File(stubDir, "FlatCstBuilder.java");
		Files.write(stub1.toPath(), FLAT_CST_STUB.getBytes(StandardCharsets.UTF_8));
		Files.write(stub2.toPath(), FLAT_CST_BUILDER_STUB.getBytes(StandardCharsets.UTF_8));
		javaFiles.add(stub1);
		javaFiles.add(stub2);

		for (Map.Entry<String, String> entry : files.entrySet()) {
			if (!entry.getKey().endsWith(".java")) {
				continue;
			}
			File target = new File(srcDir, entry.getKey());
			Files.write(target.toPath(), entry.getValue().getBytes(StandardCharsets.UTF_8));
			javaFiles.add(target);
		}

		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler required", compiler);
		DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
		StandardJavaFileManager fm = compiler.getStandardFileManager(diags, null, StandardCharsets.UTF_8);
		try {
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(javaFiles);
			List<String> opts = Arrays.asList(
				"-d", outDir.getAbsolutePath(),
				"-cp", System.getProperty("java.class.path"),
				"-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror", "-proc:none"
			);
			boolean ok = Boolean.TRUE.equals(compiler.getTask(null, fm, diags, opts, null, units).call());
			if (!ok) {
				StringBuilder sb = new StringBuilder("Strict javac failed for " + tag + ":\n");
				for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
					sb.append(d.toString()).append('\n');
				}
				assertTrue(sb.toString(), false);
			}
		}
		finally {
			fm.close();
		}
	}

	private File writeGrammar(String fileName, String content) throws Exception {
		File dir = tmp.newFolder("g_" + fileName.replace('.', '_'));
		File file = new File(dir, fileName);
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	private static File resolveRepoFile(String rel) {
		File f = new File(rel);
		return f.exists() ? f : new File("..", rel);
	}

	private static Map<String, String> readAllFiles(File dir) throws Exception {
		Map<String, String> map = new TreeMap<String, String>();
		File[] files = dir.listFiles();
		assertNotNull(files);
		Arrays.sort(files);
		for (File f : files) {
			if (f.isFile()) {
				map.put(f.getName(), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
			}
		}
		return map;
	}

	@Test
	public void testFlatCstRuleChoiceAndOpEmitterDeepEdgeBranches() throws Exception {
		// Grammar exercising LL1OptionalBlock (both altTests & switch forms), MatchSet verified vs unverified,
		// empty arms, broad args/locals/namedActions/catch/finally, and SemPred failChunks/msg!
		String gText =
			"grammar FlatDeepEmit;\n" +
			"optSmall : (A | B)? EOF ;\n" +
			"optBig : (A | B | C | D | E | F)? EOF ;\n" +
			"setArm : (A | B) C | (D | E) F ;\n" +
			"setEof : (~A) B ;\n" +
			"predMsg : {true}?<fail={'custom'}> A | {true}?<fail='literal'> B ;\n" +
			"starR : (A B)* ;\n" +
			"plusR : (A B)+ ;\n" +
			"entryBroad : broadR[1] ;\n" +
			"broadR[int a] locals [int loc = 0]\n" +
			"  @init { loc = $a; }\n" +
			"  @after { loc++; }\n" +
			"  : A { loc += $a; } ;\n" +
			"  catch [RecognitionException re] { loc = -1; }\n" +
			"  finally { loc = 0; }\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f';\n";
		Tool tool = new Tool();
		CodegenTestSupport.installQuietListener(tool, new ArrayList<org.antlr.v4.tool.ANTLRMessage>(), null);
		tool.gen_flat_cst = true;
		Grammar g = CodegenTestSupport.parseAndProcess(tool, gText);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = CodegenTestSupport.createController(gen, true);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		org.antlr.v4.codegen.model.ParserFile model = (org.antlr.v4.codegen.model.ParserFile) ctrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.Parser parser = model.parser;
		assertTrue(parser.flatCstEnabled);
		assertNotNull(parser.flatCstMethods);
		String allFlat = parser.flatCstMethods.toString();
		// LL1OptionalBlock altTests path in scanLl1ChoiceNeeds declares int _la;
		assertTrue(allFlat.contains("optSmallFlat") && allFlat.contains("optBigFlat"));
		assertTrue(allFlat.contains("entryBroadFlat") && allFlat.contains("broadR"));

		// Direct FlatCstChoiceEmitter & FlatCstOpEmitter & FlatCstRuleEmitter edge matrix
		org.antlr.v4.codegen.model.RuleFunction optRf = parser.funcs.get(0);
		ctrl.currentRule.push(optRf);
		try {
		FlatCstRuleEmitter.EmitContext ctx = new FlatCstRuleEmitter.EmitContext(parser, g, optRf, false);
		org.antlr.v4.tool.ast.GrammarAST blkAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("setArm").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		org.antlr.v4.tool.ast.GrammarAST starAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("starR").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.CLOSURE);
		org.antlr.v4.tool.ast.GrammarAST plusAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("plusR").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.POSITIVE_CLOSURE);
		org.antlr.v4.codegen.model.TestSetInline tsi =
			new org.antlr.v4.codegen.model.TestSetInline(pf, blkAst, org.antlr.v4.runtime.misc.IntervalSet.of(1), 1);

		// Empty CodeBlockForAlt (omitBraces=true, no ops -> emitArmBody returns false)
		org.antlr.v4.codegen.model.CodeBlockForAlt emptyAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(pf);
		emptyAlt.omitBraces = true;
		org.antlr.v4.codegen.model.CodeBlockForAlt bracedEmptyAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(pf);
		bracedEmptyAlt.omitBraces = false;
		org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt nullOuterAlt =
			new org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt(pf, g.getRule("optSmall").alt[1]);
		nullOuterAlt.alt = null;
		nullOuterAlt.omitBraces = true;
		nullOuterAlt.flatRecOpAltNum = 2;

		// 1. FlatCstChoiceEmitter: empty arms in LL1AltBlock(defaultArmAlt), LL1OptionalBlock(altTests empty vs null),
		//    LL1OptionalBlockSingleAlt, LL1StarBlockSingleAlt, LL1PlusBlockSingleAlt, StarBlock(directLl2 & plain), PlusBlock(single)
		org.antlr.v4.codegen.model.LL1AltBlock ll1Def = new org.antlr.v4.codegen.model.LL1AltBlock(
			pf, blkAst, Collections.singletonList(emptyAlt));
		ll1Def.altTests = Collections.emptyList();
		ll1Def.altLook = Collections.singletonList(new String[]{"A"});
		ll1Def.defaultArmTest = tsi;
		ll1Def.defaultArmAlt = emptyAlt;
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1AltBlock(w, ctx, ll1Def)).contains("default:"));

		org.antlr.v4.codegen.model.LL1OptionalBlock ll1OptEmpty = new org.antlr.v4.codegen.model.LL1OptionalBlock(
			pf, blkAst, Collections.singletonList(emptyAlt));
		ll1OptEmpty.altTests = Collections.emptyList();
		ll1OptEmpty.altLook = Collections.singletonList(new String[]{"A"});
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1OptionalBlock(w, ctx, ll1OptEmpty)).contains("switch ("));
		ll1OptEmpty.altTests = null;
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1OptionalBlock(w, ctx, ll1OptEmpty)).contains("switch ("));

		// Verify scanLocalNeeds on LL1OptionalBlock with both non-empty and empty altTests (FlatCstRuleEmitter L463-467!)
		FlatCstRuleEmitter.LocalNeeds ln1 = new FlatCstRuleEmitter.LocalNeeds();
		ll1OptEmpty.altTests = Collections.singletonList(tsi);
		FlatCstRuleEmitter.scanLocalNeeds(Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(ll1OptEmpty), ln1);
		assertTrue(ln1.needsLa);
		FlatCstRuleEmitter.LocalNeeds ln2 = new FlatCstRuleEmitter.LocalNeeds();
		ll1OptEmpty.altTests = Collections.emptyList();
		FlatCstRuleEmitter.scanLocalNeeds(Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(ll1OptEmpty), ln2);
		assertFalse(ln2.needsLa);

		org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt optS =
			new org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt(pf, blkAst, Collections.singletonList(emptyAlt));
		optS.expr = tsi;
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, ctx, optS)).contains("if ("));

		org.antlr.v4.codegen.model.LL1StarBlockSingleAlt starS =
			new org.antlr.v4.codegen.model.LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(emptyAlt));
		starS.loopExpr = tsi;
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1StarBlockSingleAlt(w, ctx, starS)).contains("for (_la ="));

		org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt plusS =
			new org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt(pf, plusAst, Collections.singletonList(emptyAlt));
		plusS.loopExpr = tsi;
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitLL1PlusBlockSingleAlt(w, ctx, plusS)).contains("do {"));

		org.antlr.v4.codegen.model.StarBlock starPlain =
			new org.antlr.v4.codegen.model.StarBlock(pf, starAst, Collections.singletonList(emptyAlt));
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitStarBlock(w, ctx, starPlain)).contains("while (_alt =="));
		starPlain.directLl2 = new org.antlr.v4.codegen.model.DirectLL2Switch(pf, 0, 1, "_ll2_f",
			Collections.singletonList(new org.antlr.v4.codegen.model.DirectLL2Switch.DirectCase(new String[]{"A"}, 1)), null);
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitStarBlock(w, ctx, starPlain)).contains("_ll2_f"));

		org.antlr.v4.codegen.model.PlusBlock plusSingle =
			new org.antlr.v4.codegen.model.PlusBlock(pf, plusAst, Collections.singletonList(emptyAlt));
		assertTrue(CodegenTestSupport.emitDirect(w -> FlatCstChoiceEmitter.emitPlusBlock(w, ctx, plusSingle)).contains("do {"));

		// 2. FlatCstChoiceEmitter.getFlatVerifiedLookSets & findFlatVerifiedFirstOp edge branches
		FlatCstRuleEmitter.EmitContext nullGCtx = new FlatCstRuleEmitter.EmitContext(parser, null, optRf, false);
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "getFlatVerifiedLookSets",
			new Class<?>[]{FlatCstRuleEmitter.EmitContext.class, org.antlr.v4.codegen.model.Choice.class, boolean.class},
			nullGCtx, ll1Def, Boolean.FALSE));
		tool.force_atn = true;
		try {
			assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "getFlatVerifiedLookSets",
				new Class<?>[]{FlatCstRuleEmitter.EmitContext.class, org.antlr.v4.codegen.model.Choice.class, boolean.class},
				ctx, ll1Def, Boolean.FALSE));
		}
		finally {
			tool.force_atn = false;
		}
		Class<?>[] fvSig = new Class<?>[]{org.antlr.v4.codegen.model.CodeBlockForAlt.class, org.antlr.v4.runtime.misc.IntervalSet.class};
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			null, org.antlr.v4.runtime.misc.IntervalSet.of(1)));
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			emptyAlt, null));
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			emptyAlt, new org.antlr.v4.runtime.misc.IntervalSet()));
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			emptyAlt, org.antlr.v4.runtime.misc.IntervalSet.of(-1)));
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			nullOuterAlt, org.antlr.v4.runtime.misc.IntervalSet.of(1)));

		// MatchSet in findFlatVerifiedFirstOp: verified subset vs non-subset vs setContainsEOF
		org.antlr.v4.tool.ast.GrammarAST setAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("setArm").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.SET);
		org.antlr.v4.codegen.model.MatchSet ms = new org.antlr.v4.codegen.model.MatchSet(pf, setAst);
		org.antlr.v4.codegen.model.CodeBlockForAlt msAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(pf);
		msAlt.addOp(ms);
		assertSame(ms, CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			msAlt, org.antlr.v4.runtime.misc.IntervalSet.of(g.getTokenType("A"))));
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			msAlt, org.antlr.v4.runtime.misc.IntervalSet.of(g.getTokenType("F"))));
		CodegenTestSupport.setField(ms, "setContainsEOF", Boolean.TRUE);
		assertNull(CodegenTestSupport.invokeStatic(FlatCstChoiceEmitter.class, "findFlatVerifiedFirstOp", fvSig,
			msAlt, org.antlr.v4.runtime.misc.IntervalSet.of(g.getTokenType("A"))));

		// 3. FlatCstOpEmitter edges: InlineOpGroup null/empty, Action chunks null/empty/nullText, OutlinedAltCall args,
		//    emitArmBody bracedEmpty & nullOuterAlt, emitMatchSet setContainsEOF, emitSemPred empty failChunks/msg
		org.antlr.v4.codegen.model.InlineOpGroup nullGrp = new org.antlr.v4.codegen.model.InlineOpGroup(pf, null);
		org.antlr.v4.codegen.model.InlineOpGroup emptyGrp = new org.antlr.v4.codegen.model.InlineOpGroup(
			pf, Collections.<org.antlr.v4.codegen.model.SrcOp>emptyList());
		org.antlr.v4.codegen.model.Action aNull = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		aNull.chunks = null;
		org.antlr.v4.codegen.model.Action aEmpty = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		aEmpty.chunks = Collections.emptyList();
		org.antlr.v4.codegen.model.Action aNullTxt = new org.antlr.v4.codegen.model.Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		aNullTxt.chunks = Arrays.<org.antlr.v4.codegen.model.chunk.ActionChunk>asList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, null),
			new org.antlr.v4.codegen.model.chunk.ActionText(null, ""));
		org.antlr.v4.codegen.model.OutlinedAltCall call1 = new org.antlr.v4.codegen.model.OutlinedAltCall(pf, "_h1", Collections.singletonList("_localctx"));
		org.antlr.v4.codegen.model.OutlinedAltCall call2 = new org.antlr.v4.codegen.model.OutlinedAltCall(pf, "_h2", Arrays.asList("_localctx", "_p"));
		org.antlr.v4.codegen.model.SemPred spEmpty = new org.antlr.v4.codegen.model.SemPred(
			pf, (org.antlr.v4.tool.ast.ActionAST) g.getRule("predMsg").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.SEMPRED));
		spEmpty.failChunks = Collections.emptyList();
		spEmpty.msg = "";
		ms.verifiedLL1 = false;
		CodegenTestSupport.setField(ms, "compactSetT1", null);
		CodegenTestSupport.setField(ms, "compactSetBitset", null);

		String opOut = CodegenTestSupport.emitDirect(w -> {
			assertTrue(FlatCstOpEmitter.isSkippedFlatOp(nullGrp));
			assertTrue(FlatCstOpEmitter.isSkippedFlatOp(emptyGrp));
			assertTrue(FlatCstOpEmitter.isSkippedFlatOp(aNull));
			assertTrue(FlatCstOpEmitter.isSkippedFlatOp(aEmpty));
			assertTrue(FlatCstOpEmitter.isSkippedFlatOp(aNullTxt));
			FlatCstOpEmitter.emitSrcOps(w, ctx, Arrays.<org.antlr.v4.codegen.model.SrcOp>asList(
				call1, call2, bracedEmptyAlt, nullOuterAlt, ms, spEmpty), false);
		});
		assertTrue(opOut.contains("_h1_flat(_fc);") && opOut.contains("_h2_flat(_fc, _p);")
			&& opOut.contains("matchSetEOF(") && opOut.contains("pushRecursion("));

		// 4. FlatCstRuleEmitter empty rule body + outlinedAltHelpers empty vs non-empty + skipped finallyAction
		org.antlr.v4.codegen.model.RuleFunction emptyBodyRf = new org.antlr.v4.codegen.model.RuleFunction(pf, g.getRule("optSmall"));
		emptyBodyRf.code = Collections.emptyList();
		emptyBodyRf.outlinedAltHelpers = Collections.emptyList();
		emptyBodyRf.finallyAction = aEmpty;
		List<String> outEmpty = new ArrayList<String>();
		FlatCstRuleEmitter.emitRule(parser, g, emptyBodyRf, null, outEmpty);
		assertEquals(2, outEmpty.size());
		emptyBodyRf.code = null;
		outEmpty.clear();
		FlatCstRuleEmitter.emitRule(parser, g, emptyBodyRf, null, outEmpty);
		assertEquals(2, outEmpty.size());
		}
		finally {
			ctrl.currentRule.pop();
		}
	}
}
