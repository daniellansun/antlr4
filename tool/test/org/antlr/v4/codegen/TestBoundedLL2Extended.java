/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Extended verification tests for {@code C2.3} bounded strong-{@code SLL(2)}
 * dispatch:
 * <ul>
 *   <li>grammar-wide verified synthetic empty-{@code {}} left-recursive action
 *       propagation vs. strict rejection of real non-empty user actions;</li>
 *   <li>strictly positive 1-alt fast-exit on 2-alt greedy {@code StarBlock} /
 *       {@code OptionalBlock} decisions (zero bare {@code else});</li>
 *   <li>valid, colliding, and malformed/truncated parse-tree, error-count,
 *       listener, and {@link BailErrorStrategy} parity across default,
 *       {@code -bounded-ll2}, {@code -bounded-ll2 -split-parser}, and
 *       {@code -bounded-ll2 -flat-cst};</li>
 *   <li>{@code Java.g4} hot-decision promotion coverage.</li>
 * </ul>
 */
public class TestBoundedLL2Extended {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	private static final String FAST_EXIT_AND_LR_GRAMMAR =
		"grammar FastExitLr;\n" +
		"prog : (stmt | decl)* EOF ;\n" +
		"decl : mod* type ID ('(' params? ')')? ';' ;\n" +
		"mod  : 'public' | 'static' | '@' ID ;\n" +
		"type : ('int' | 'void' | ID) ('[' ']')* ;\n" +
		"params : param (',' param)* (',' lastParam)? | lastParam ;\n" +
		"param : type ID ;\n" +
		"lastParam : type '...' ID ;\n" +
		"stmt : 'if' '(' expr ')' stmt ('else' stmt)?\n" +
		"     | '{' stmt* '}'\n" +
		"     | expr ';'\n" +
		"     ;\n" +
		"expr : primary\n" +
		"     | 'new' type '[' expr ']'\n" +
		"     | '(' type ')' expr\n" +
		"     | ('+' | '-') expr\n" +
		"     | expr '.' ID\n" +
		"     | expr '+' expr\n" +
		"     ;\n" +
		"primary : '(' expr ')' | ID | INT ;\n" +
		"ID : [a-zA-Z_][a-zA-Z_0-9]* ;\n" +
		"INT : [0-9]+ ;\n" +
		"WS : [ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void testSyntheticEmptyLrActionBitSetRejectsRealUserActions() throws Exception {
		File gDir = tmp.newFolder("lr_action_guard");
		File cleanFile = new File(gDir, "CleanLr.g4");
		Files.write(cleanFile.toPath(), (
			"grammar CleanLr;\n" +
			"prog : expr EOF ;\n" +
			"expr : expr '+' expr | ID | '(' expr ')' ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n"
		).getBytes(StandardCharsets.UTF_8));
		Grammar cleanG = new Tool(new String[]{"-bounded-ll2"}).loadGrammar(cleanFile.getAbsolutePath());
		BitSet cleanBits = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(cleanG);
		assertNotNull("Pure left-recursive rule should be eligible", cleanBits);
		assertTrue(cleanBits.get(cleanG.getRule("expr").index));

		File sideEffectFile = new File(gDir, "RealActLr.g4");
		Files.write(sideEffectFile.toPath(), (
			"grammar RealActLr;\n" +
			"prog : expr EOF ;\n" +
			"expr : expr '+' { int x = 1; } expr | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n"
		).getBytes(StandardCharsets.UTF_8));
		Grammar realActG = new Tool(new String[]{"-bounded-ll2"}).loadGrammar(sideEffectFile.getAbsolutePath());
		BitSet realBits = BoundedLL2Lookahead.buildSyntheticEmptyActionRules(realActG);
		assertTrue("Left-recursive rule with real user action must be excluded",
			realBits == null || !realBits.get(realActG.getRule("expr").index));
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(null));
	}

	@Test
	public void testPositiveOneAltFastExitAndLrEntryParityAllModes() throws Exception {
		File gFile = new File(tmp.newFolder("g_src"), "FastExitLr.g4");
		Files.write(gFile.toPath(), FAST_EXIT_AND_LR_GRAMMAR.getBytes(StandardCharsets.UTF_8));

		File defDir = tmp.newFolder("m_default");
		File ll2Dir = tmp.newFolder("m_ll2");
		File splitDir = tmp.newFolder("m_ll2_split");
		File flatDir = tmp.newFolder("m_ll2_flat");

		runTool(defDir, gFile);
		runTool(ll2Dir, gFile, "-bounded-ll2");
		runTool(splitDir, gFile, "-bounded-ll2", "-split-parser");
		runTool(flatDir, gFile, "-bounded-ll2", "-flat-cst");

		String ll2Src = readUtf8(new File(ll2Dir, "FastExitLrParser.java"));
		assertTrue("Expected _ll2Predict helpers", ll2Src.contains("private int _ll2Predict_"));
		assertZeroBareElseInLl2Helpers(ll2Src);

		compileDir(defDir);
		compileDir(ll2Dir);
		compileDir(splitDir);
		compileDir(flatDir);

		String[] inputs = new String[] {
			// Valid fast-exit + colliding + nested inputs
			"public static int x; int[] a; int[][] b;",
			"public int f(int a, int[] b, int... rest);",
			"int g(int... only);",
			"if (a) x; if (a) if (b) x; else y;",
			"new int[a + 1]; (int) x; (a + b) + -1; +x.y;",
			"@ann public static void m(MyType[] xs);",
			// Malformed / truncated / unexpected-token inputs for error-recovery & BailErrorStrategy parity
			"int x",
			"int[;",
			"if (a) ; else",
			"if (a) @ ;",
			"int f(int a, );",
			"(int x + ;",
			"new int[ ;",
			"; ; )",
		};

		try (URLClassLoader clDef = new URLClassLoader(new URL[]{defDir.toURI().toURL()}, getClass().getClassLoader());
			 URLClassLoader clLl2 = new URLClassLoader(new URL[]{ll2Dir.toURI().toURL()}, getClass().getClassLoader());
			 URLClassLoader clSplit = new URLClassLoader(new URL[]{splitDir.toURI().toURL()}, getClass().getClassLoader());
			 URLClassLoader clFlat = new URLClassLoader(new URL[]{flatDir.toURI().toURL()}, getClass().getClassLoader())) {

			for (String input : inputs) {
				Outcome baseDef = runStandard(clDef, "FastExitLr", "prog", input, false, false);
				Outcome ll2Def = runStandard(clLl2, "FastExitLr", "prog", input, false, false);
				Outcome splitDef = runStandard(clSplit, "FastExitLr", "prog", input, false, false);
				Outcome flatStd = runStandard(clFlat, "FastExitLr", "prog", input, false, false);
				assertEquals("Default vs -bounded-ll2 tree on: " + input, baseDef, ll2Def);
				assertEquals("Default vs -split-parser tree on: " + input, baseDef, splitDef);
				assertEquals("Default vs -flat-cst standard entry on: " + input, baseDef, flatStd);

				Outcome baseList = runStandard(clDef, "FastExitLr", "prog", input, true, false);
				Outcome ll2List = runStandard(clLl2, "FastExitLr", "prog", input, true, false);
				Outcome splitList = runStandard(clSplit, "FastExitLr", "prog", input, true, false);
				assertEquals("Listener parity (-bounded-ll2) on: " + input, baseList, ll2List);
				assertEquals("Listener parity (-split-parser) on: " + input, baseList, splitList);

				Outcome baseBail = runStandard(clDef, "FastExitLr", "prog", input, false, true);
				Outcome ll2Bail = runStandard(clLl2, "FastExitLr", "prog", input, false, true);
				Outcome splitBail = runStandard(clSplit, "FastExitLr", "prog", input, false, true);
				assertEquals("BailErrorStrategy parity (-bounded-ll2) on: " + input, baseBail, ll2Bail);
				assertEquals("BailErrorStrategy parity (-split-parser) on: " + input, baseBail, splitBail);

				// Flat-CST fast entry parity (valid inputs have 0 errors and match standard CST)
				if (baseDef.errors == 0) {
					assertFlatCstMatchesStandard(clFlat, "FastExitLr", "prog", input, baseDef.tree);
				}
			}
		}
	}

	@Test
	public void testJavaGrammarHotDecisionPromotionsAndParity() throws Exception {
		File javaG4 = new File("tool/test/org/antlr/v4/test/tool/Java.g4");
		if (!javaG4.isFile()) {
			javaG4 = new File("test/org/antlr/v4/test/tool/Java.g4");
		}
		assertTrue("Java.g4 test grammar must exist", javaG4.isFile());

		File defDir = tmp.newFolder("java_def");
		File ll2Dir = tmp.newFolder("java_ll2");
		File flatDir = tmp.newFolder("java_flat");

		runTool(defDir, javaG4);
		runTool(ll2Dir, javaG4, "-bounded-ll2");
		runTool(flatDir, javaG4, "-bounded-ll2", "-flat-cst");

		String ll2Src = readUtf8(new File(ll2Dir, "JavaParser.java"));
		assertZeroBareElseInLl2Helpers(ll2Src);
		// Verify C2.3 promoted the hot unpromoted Java.g4 decisions (classBodyDeclaration,
		// type arrays, classOrInterfaceType, statement else?, expression primary, etc.).
		int[] expectedHelpers = {12, 38, 39, 40, 103, 136, 143, 154};
		for (int dec : expectedHelpers) {
			assertTrue("Expected _ll2Predict_" + dec + " in JavaParser.java",
				ll2Src.contains("private int _ll2Predict_" + dec + "("));
		}

		compileDir(defDir);
		compileDir(ll2Dir);
		compileDir(flatDir);

		String[] samples = new String[] {
			"package p.q; import java.util.List; " +
				"public class C { static { int x = 1; } @SuppressWarnings(\"a\") private int[][] arr; " +
				"int m(int a, String... b) { if (a > 0) return (int) (a + 1); else if (a < 0) return -a; " +
				"int[] xs = new int[a + 2]; List<String> ls = null; return xs.length; } }",
			"public class Err { void f(int a, ) { if (x) a = ; else } }",
			"public class Trunc { int[] x = new int[",
		};
		try (URLClassLoader clDef = new URLClassLoader(new URL[]{defDir.toURI().toURL()}, getClass().getClassLoader());
			 URLClassLoader clLl2 = new URLClassLoader(new URL[]{ll2Dir.toURI().toURL()}, getClass().getClassLoader());
			 URLClassLoader clFlat = new URLClassLoader(new URL[]{flatDir.toURI().toURL()}, getClass().getClassLoader())) {
			for (String s : samples) {
				Outcome oDef = runStandard(clDef, "Java", "compilationUnit", s, true, false);
				Outcome oLl2 = runStandard(clLl2, "Java", "compilationUnit", s, true, false);
				Outcome oFlat = runStandard(clFlat, "Java", "compilationUnit", s, true, false);
				assertEquals("Java.g4 parity (-bounded-ll2) on: " + s, oDef, oLl2);
				assertEquals("Java.g4 parity (-bounded-ll2 -flat-cst) on: " + s, oDef, oFlat);

				Outcome bDef = runStandard(clDef, "Java", "compilationUnit", s, false, true);
				Outcome bLl2 = runStandard(clLl2, "Java", "compilationUnit", s, false, true);
				assertEquals("Java.g4 BailErrorStrategy parity on: " + s, bDef, bLl2);
			}
		}
	}

	private static void assertZeroBareElseInLl2Helpers(String parserSource) {
		Pattern p = Pattern.compile("private int _ll2Predict_\\w+\\([^)]*\\)[^\\{]*\\{");
		Matcher m = p.matcher(parserSource);
		int count = 0;
		while (m.find()) {
			count++;
			int start = m.end();
			int depth = 1;
			int i = start;
			while (i < parserSource.length() && depth > 0) {
				char c = parserSource.charAt(i++);
				if (c == '{') depth++;
				else if (c == '}') depth--;
			}
			String body = parserSource.substring(start, i - 1);
			assertFalse("Bare else forbidden in _ll2Predict helper: " + body, body.contains("else"));
		}
		assertTrue("Expected at least one _ll2Predict helper", count > 0);
	}

	private static void runTool(File outDir, File grammarFile, String... extraFlags) {
		List<String> args = new ArrayList<String>();
		args.add("-Xexact-output-dir");
		args.add("-o");
		args.add(outDir.getAbsolutePath());
		args.addAll(Arrays.asList(extraFlags));
		args.add(grammarFile.getAbsolutePath());
		Tool tool = new Tool(args.toArray(new String[0]));
		tool.processGrammarsOnCommandLine();
		assertEquals("Tool reported errors", 0, tool.errMgr.getNumErrors());
	}

	private static void compileDir(File dir) throws Exception {
		File[] list = dir.listFiles();
		assertNotNull(list);
		List<File> javaFiles = new ArrayList<File>();
		for (File f : list) {
			if (f.getName().endsWith(".java")) {
				javaFiles.add(f);
			}
		}
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler required", compiler);
		DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
		try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(javaFiles);
			List<String> opts = Arrays.asList(
				"-source", "1.8", "-target", "1.8",
				"-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror", "-proc:none",
				"-classpath", System.getProperty("java.class.path"),
				"-d", dir.getAbsolutePath());
			Boolean ok = compiler.getTask(null, fm, diags, opts, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				StringBuilder sb = new StringBuilder("javac failed:\n");
				for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
					sb.append("  ").append(d).append('\n');
				}
				fail(sb.toString());
			}
		}
	}

	private static Outcome runStandard(ClassLoader cl, String grammarName, String ruleName,
									   String input, boolean withListener, boolean bail) throws Exception
	{
		Class<?> lexCls = Class.forName(grammarName + "Lexer", true, cl);
		Class<?> parCls = Class.forName(grammarName + "Parser", true, cl);
		Lexer lexer = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
		lexer.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) parCls.getConstructor(TokenStream.class).newInstance(tokens);
		parser.removeErrorListeners();
		final int[] errors = new int[1];
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line,
													  int charPositionInLine, String msg, RecognitionException e)
			{
				errors[0]++;
			}
		});
		final int[] events = new int[1];
		if (withListener) {
			parser.addParseListener(new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode node) { events[0]++; }
				@Override public void visitErrorNode(ErrorNode node) { events[0]++; }
				@Override public void enterEveryRule(ParserRuleContext ctx) { events[0]++; }
				@Override public void exitEveryRule(ParserRuleContext ctx) { events[0]++; }
			});
		}
		if (bail) {
			parser.setErrorHandler(new BailErrorStrategy());
		}
		Method entry = parCls.getMethod(ruleName);
		boolean bailed = false;
		String tree = null;
		try {
			ParserRuleContext ctx = (ParserRuleContext) entry.invoke(parser);
			tree = ctx.toStringTree(parser);
		}
		catch (InvocationTargetException ite) {
			if (ite.getCause() instanceof ParseCancellationException) {
				bailed = true;
			}
			else {
				throw ite;
			}
		}
		return new Outcome(tree, errors[0], events[0], bailed);
	}

	private static void assertFlatCstMatchesStandard(ClassLoader cl, String grammarName, String ruleName,
													 String input, String expectedTree) throws Exception
	{
		Class<?> lexCls = Class.forName(grammarName + "Lexer", true, cl);
		Class<?> parCls = Class.forName(grammarName + "Parser", true, cl);
		Lexer lexer = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
		lexer.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) parCls.getConstructor(TokenStream.class).newInstance(tokens);
		parser.removeErrorListeners();
		Method flatEntry = parCls.getMethod(ruleName + "Flat");
		Object flatTree = flatEntry.invoke(parser);
		assertNotNull("Expected non-null FlatCst", flatTree);
		Method toStr = flatTree.getClass().getMethod("toStringTree");
		assertEquals("Flat CST tree mismatch on: " + input, expectedTree, toStr.invoke(flatTree));
	}

	private static String readUtf8(File f) throws Exception {
		return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
	}

	private static final class Outcome {
		final String tree;
		final int errors;
		final int events;
		final boolean bailed;

		Outcome(String tree, int errors, int events, boolean bailed) {
			this.tree = tree;
			this.errors = errors;
			this.events = events;
			this.bailed = bailed;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof Outcome)) return false;
			Outcome other = (Outcome) o;
			return errors == other.errors
				&& events == other.events
				&& bailed == other.bailed
				&& (tree == null ? other.tree == null : tree.equals(other.tree));
		}

		@Override
		public int hashCode() {
			return (tree != null ? tree.hashCode() : 0) * 31 + errors * 7 + events * 3 + (bailed ? 1 : 0);
		}

		@Override
		public String toString() {
			return "Outcome{errors=" + errors + ", events=" + events + ", bailed=" + bailed + ", tree=" + tree + "}";
		}
	}

	@Test
	public void testBoundedLL2OptimizerLookaheadPrecedenceAndOutputOptimizerEdges() throws Exception {
		// 1. BoundedLL2PrecedenceOptimizer: null/force_atn/superClass/alreadyOptimized/nonPureEpsilon/altCount<2/precOutOfRange/firstBounds
		Grammar lrG = CodegenTestSupport.buildGrammar(
			"grammar Ll2PrecEdge;\n" +
			"e : e '+' e | e '-' e | A ;\n" +
			"A : 'a' ;\n", false, false, false);
		CodeGenerator lrGen = new CodeGenerator(lrG);
		OutputModelController lrCtrl = CodegenTestSupport.createController(lrGen, false);
		ParserFactory lrPf = (ParserFactory) lrCtrl.delegate;
		org.antlr.v4.codegen.model.ParserFile lrModel = (org.antlr.v4.codegen.model.ParserFile) lrCtrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.LeftRecursiveRuleFunction lrf =
			(org.antlr.v4.codegen.model.LeftRecursiveRuleFunction) lrModel.parser.funcs.get(0);
		org.antlr.v4.runtime.atn.LL1Analyzer ll1 = new org.antlr.v4.runtime.atn.LL1Analyzer(lrG.atn);
		Target target = lrGen.getTarget();

		BoundedLL2PrecedenceOptimizer.optimize(null, lrPf, lrG, target, ll1);
		BoundedLL2PrecedenceOptimizer.optimize(lrf, lrPf, null, target, ll1);
		org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch savedDps = lrf.directPrecSwitch;
		lrf.directPrecSwitch = null;
		lrG.tool.force_atn = true;
		try {
			BoundedLL2PrecedenceOptimizer.optimize(lrf, lrPf, lrG, target, ll1);
			assertNull(lrf.directPrecSwitch);
		}
		finally {
			lrG.tool.force_atn = false;
		}

		// superClass option blocks BoundedLL2PrecedenceOptimizer (L64)
		Grammar supG = CodegenTestSupport.buildGrammar(
			"grammar Ll2Sup; options { superClass = Parser; } e : e '+' e | e '-' e | A ; A : 'a' ;", false, false, false);
		OutputModelController supCtrl = CodegenTestSupport.createController(new CodeGenerator(supG), false);
		org.antlr.v4.codegen.model.ParserFile supPf = (org.antlr.v4.codegen.model.ParserFile) supCtrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.LeftRecursiveRuleFunction supLrf =
			(org.antlr.v4.codegen.model.LeftRecursiveRuleFunction) supPf.parser.funcs.get(0);
		supLrf.directPrecSwitch = null;
		BoundedLL2PrecedenceOptimizer.optimize(supLrf, supCtrl.delegate, supG, new CodeGenerator(supG).getTarget(),
			new org.antlr.v4.runtime.atn.LL1Analyzer(supG.atn));
		assertNull(supLrf.directPrecSwitch);

		// Build a fresh LeftRecursiveRuleFunction whose inner AltBlock has NOT been stripped by JavaPrecedenceSwitchOptimizer
		Grammar rawLrG = CodegenTestSupport.buildGrammar(
			"grammar RawLrPrec;\n" +
			"e : e '+' e | e '-' e | A ;\n" +
			"A : 'a' ;\n", false, false, false);
		CodeGenerator rawGen = new CodeGenerator(rawLrG) {
			@Override public Target getTarget() {
				return new CodegenTestSupport.ConfigurableJavaTarget(this)
					.set(CodegenTestSupport.TargetFlag.DIRECT_PRECEDENCE_SWITCH, false)
					.set(CodegenTestSupport.TargetFlag.COMPACT_SYNC_LA, false);
			}
		};
		OutputModelController rawCtrl = CodegenTestSupport.createController(rawGen, false);
		org.antlr.v4.codegen.model.ParserFile rawPf = (org.antlr.v4.codegen.model.ParserFile) rawCtrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.LeftRecursiveRuleFunction rawLrf =
			(org.antlr.v4.codegen.model.LeftRecursiveRuleFunction) rawPf.parser.funcs.get(0);
		org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt rawOuter =
			(org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt) rawLrf.code.get(0);
		org.antlr.v4.codegen.model.StarBlock rawStar =
			JavaPrecedenceSwitchOptimizer.findEligibleStar(rawOuter.ops, rawLrf.rule.index);
		assertNotNull(rawStar);
		org.antlr.v4.codegen.model.AltBlock rawInner =
			JavaPrecedenceSwitchOptimizer.extractEligibleInnerAlt(rawStar.alts.get(0));
		assertNotNull(rawInner);
		org.antlr.v4.runtime.atn.LL1Analyzer rawLl1 = new org.antlr.v4.runtime.atn.LL1Analyzer(rawLrG.atn);

		// (a) altCount > MAX_ALT_COUNT (L85-86): innerState transition count must match rawInner.alts.size() (256)
		org.antlr.v4.runtime.atn.BlockStartState innerSt = (org.antlr.v4.runtime.atn.BlockStartState) rawInner.ast.atnState;
		List<org.antlr.v4.codegen.model.CodeBlockForAlt> origInnerAlts = rawInner.alts;
		int origInnerTrCount = innerSt.getNumberOfTransitions();
		try {
			while (innerSt.getNumberOfTransitions() < 256) {
				innerSt.addTransition(innerSt.transition(0));
			}
			rawInner.alts = java.util.Collections.nCopies(256, origInnerAlts.get(0));
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			assertNull(rawLrf.directPrecSwitch);
		}
		finally {
			rawInner.alts = origInnerAlts;
			while (innerSt.getNumberOfTransitions() > origInnerTrCount) {
				innerSt.removeTransition(innerSt.getNumberOfTransitions() - 1);
			}
		}

		// (a2) L62-64 guard branches: directPrecSwitch != null, g.atn == null, code == null, code.size() != 1, non-outerAlt
		org.antlr.v4.runtime.atn.ATN origRawAtn = rawLrG.atn;
		List<org.antlr.v4.codegen.model.SrcOp> origRawCode = rawLrf.code;
		try {
			rawLrf.directPrecSwitch = savedDps;
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			rawLrf.directPrecSwitch = null;

			rawLrG.atn = null;
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			rawLrG.atn = origRawAtn;

			rawLrf.code = null;
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			rawLrf.code = java.util.Collections.emptyList();
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			rawLrf.code = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(
				new org.antlr.v4.codegen.model.CaptureNextToken(rawCtrl.delegate, "t"));
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			assertNull(rawLrf.directPrecSwitch);
		}
		finally {
			rawLrG.atn = origRawAtn;
			rawLrf.code = origRawCode;
			rawLrf.directPrecSwitch = null;
		}

		// (b) reachesOnlyTargetPureEpsilon returns false (L80-82): interpose a branching BasicState before innerSt
		org.antlr.v4.runtime.atn.StarLoopEntryState rawStarSt = (org.antlr.v4.runtime.atn.StarLoopEntryState) rawStar.ast.atnState;
		org.antlr.v4.runtime.atn.Transition origStarT0 = rawStarSt.transition(0);
		int origStateCount = rawLrG.atn.states.size();
		org.antlr.v4.runtime.atn.BasicState midSt = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.BasicState deadSt = new org.antlr.v4.runtime.atn.BasicState();
		rawLrG.atn.addState(midSt);
		rawLrG.atn.addState(deadSt);
		midSt.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(origStarT0.target));
		midSt.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(deadSt));
		rawStarSt.setTransition(0, new org.antlr.v4.runtime.atn.EpsilonTransition(midSt));
		try {
			BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
			assertNull(rawLrf.directPrecSwitch);
		}
		finally {
			rawStarSt.setTransition(0, origStarT0);
			while (rawLrG.atn.states.size() > origStateCount) {
				rawLrG.atn.states.remove(rawLrG.atn.states.size() - 1);
			}
		}

		// (c) prec <= 0, prec > MAX_PRECEDENCE, first.getMinElement() <= 0, first.getMaxElement() > MAX_TABLE_TOKEN_TYPE (L96-102)
		org.antlr.v4.runtime.atn.ATNState alt0St = innerSt.transition(0).target;
		org.antlr.v4.runtime.atn.PrecedencePredicateTransition precTr = null;
		for (int ti = 0; ti < alt0St.getNumberOfTransitions(); ti++) {
			if (alt0St.transition(ti) instanceof org.antlr.v4.runtime.atn.PrecedencePredicateTransition) {
				precTr = (org.antlr.v4.runtime.atn.PrecedencePredicateTransition) alt0St.transition(ti);
				break;
			}
		}
		if (precTr != null) {
			int origPrec = precTr.precedence;
			try {
				CodegenTestSupport.setField(precTr, "precedence", Integer.valueOf(0));
				BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
				assertNull(rawLrf.directPrecSwitch);
				CodegenTestSupport.setField(precTr, "precedence", Integer.valueOf(200));
				BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
				assertNull(rawLrf.directPrecSwitch);
			}
			finally {
				CodegenTestSupport.setField(precTr, "precedence", Integer.valueOf(origPrec));
			}
			// Mutate operator AtomTransition label to Token.EOF (-1) and 600 (> MAX_TABLE_TOKEN_TYPE)
			org.antlr.v4.runtime.atn.ATNState afterPrec = precTr.target;
			for (int ti = 0; ti < afterPrec.getNumberOfTransitions(); ti++) {
				if (afterPrec.transition(ti) instanceof org.antlr.v4.runtime.atn.AtomTransition) {
					org.antlr.v4.runtime.atn.AtomTransition atomTr =
						(org.antlr.v4.runtime.atn.AtomTransition) afterPrec.transition(ti);
					int origLbl = atomTr.label;
					try {
						CodegenTestSupport.setField(atomTr, "label", Integer.valueOf(Token.EOF));
						BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
						assertNull(rawLrf.directPrecSwitch);
						CodegenTestSupport.setField(atomTr, "label", Integer.valueOf(600));
						BoundedLL2PrecedenceOptimizer.optimize(rawLrf, rawCtrl.delegate, rawLrG, target, rawLl1);
						assertNull(rawLrf.directPrecSwitch);
					}
					finally {
						CodegenTestSupport.setField(atomTr, "label", Integer.valueOf(origLbl));
					}
					break;
				}
			}
		}
		lrf.directPrecSwitch = savedDps;

		// 2. BoundedLL2Optimizer & BoundedLL2Lookahead defensive edge guards
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(lrPf, org.antlr.v4.runtime.misc.IntervalSet.of(Token.EOF), 1, "_la"));
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(lrPf, org.antlr.v4.runtime.misc.IntervalSet.of(-2), 1, "_la"));
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(null));
		Grammar emptyRulesG = CodegenTestSupport.buildGrammar("grammar Ll2Look; s : A B | A C ; A:'a'; B:'b'; C:'c';", false, false, false);
		assertNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(emptyRulesG));
		assertNotNull(BoundedLL2Lookahead.buildSyntheticEmptyActionRules(lrG));
		CodeGenerator ll2Gen = new CodeGenerator(emptyRulesG);
		OutputModelController ll2Ctrl = CodegenTestSupport.createController(ll2Gen, false);
		ParserFactory ll2Pf = (ParserFactory) ll2Ctrl.delegate;
		org.antlr.v4.codegen.model.ParserFile ll2PfModel = (org.antlr.v4.codegen.model.ParserFile) ll2Ctrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.RuleFunction ll2Rf = ll2PfModel.parser.funcs.get(0);
		org.antlr.v4.tool.ast.GrammarAST ll2BlkAst = (org.antlr.v4.tool.ast.GrammarAST)
			emptyRulesG.getRule("s").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);

		// Choice rejection guards: label != null, preamble non-empty, alts empty, directLl2 != null, nonGreedy ds, mismatched stateNumber
		org.antlr.v4.codegen.model.AltBlock abGuard = new org.antlr.v4.codegen.model.AltBlock(
			ll2Pf, ll2BlkAst, Arrays.asList(new org.antlr.v4.codegen.model.CodeBlockForAlt(ll2Pf), new org.antlr.v4.codegen.model.CodeBlockForAlt(ll2Pf)));
		abGuard.label = new org.antlr.v4.codegen.model.decl.TokenDecl(ll2Pf, "lbl");
		org.antlr.v4.codegen.model.RuleFunction guardRf = new org.antlr.v4.codegen.model.RuleFunction(ll2Pf, emptyRulesG.getRule("s"));
		guardRf.code = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(abGuard);
		BoundedLL2Optimizer.optimize(guardRf, ll2Pf, emptyRulesG);
		assertNull(abGuard.directLl2);

		abGuard.label = null;
		abGuard.preamble = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(new org.antlr.v4.codegen.model.CaptureNextToken(ll2Pf, "t"));
		BoundedLL2Optimizer.optimize(guardRf, ll2Pf, emptyRulesG);
		assertNull(abGuard.directLl2);

		abGuard.preamble = java.util.Collections.emptyList();
		abGuard.stateNumber = 99999; // ds.stateNumber != c.stateNumber
		BoundedLL2Optimizer.optimize(guardRf, ll2Pf, emptyRulesG);
		assertNull(abGuard.directLl2);

		// 3. JavaOutputModelOptimizer & LeftRecursiveOutputModelSupport flag & precondition edges
		Grammar optEdgeG = CodegenTestSupport.buildGrammar(
			"grammar OptEdgeG;\n" +
			"e @init { int k = 0; } : e '+' e # Add | A # Atom ;\n" +
			"baseR : A # BaseA ;\n" +
			"subR options { baseContext = baseR; } : subR '*' subR # Mul | A # Id ;\n" +
			"setArm : (A | B) C | (C | D) A ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n", false, false, false);
		CodeGenerator noPrecGen = new CodeGenerator(optEdgeG) {
			@Override public Target getTarget() {
				return new CodegenTestSupport.ConfigurableJavaTarget(this)
					.set(CodegenTestSupport.TargetFlag.DIRECT_PRECEDENCE_SWITCH, false);
			}
		};
		assertNotNull(CodegenTestSupport.createController(noPrecGen, false).buildParserOutputModel(false));
		CodeGenerator noSyncGen = new CodeGenerator(optEdgeG) {
			@Override public Target getTarget() {
				return new CodegenTestSupport.ConfigurableJavaTarget(this)
					.set(CodegenTestSupport.TargetFlag.COMPACT_SYNC_LA, false);
			}
		};
		assertNotNull(CodegenTestSupport.createController(noSyncGen, false).buildParserOutputModel(false));
		assertNotNull(ll2Rf);
	}

	@Test
	public void testBoundedLL2OptimizerAndLookaheadDeepBranchSweep() throws Exception {
		Grammar g = CodegenTestSupport.buildGrammar(
			"grammar Ll2DeepSw;\n" +
			"@members { int _ll2Predict_0; }\n" +
			"s : A B | A C ;\n" +
			"ng : (A B | A C)*? D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = CodegenTestSupport.createController(gen, false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		org.antlr.v4.codegen.model.ParserFile pfModel = (org.antlr.v4.codegen.model.ParserFile) ctrl.buildParserOutputModel(false);
		org.antlr.v4.codegen.model.RuleFunction sRf = pfModel.parser.funcs.get(0);
		org.antlr.v4.tool.ast.GrammarAST blkAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("s").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		org.antlr.v4.tool.ast.GrammarAST ngStarAst = (org.antlr.v4.tool.ast.GrammarAST)
			g.getRule("ng").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.CLOSURE);

		// BoundedLL2Optimizer choice guards: alts==null, alts.isEmpty(), directLl2!=null, null alt, nonGreedy ds,
		// tryBuildMaskCase > MAX_MASK_TERMS, allocateHelperName colliding with @members, buildMaskAssistedArm/tryAppendMaskArm
		org.antlr.v4.codegen.model.AltBlock ab = new org.antlr.v4.codegen.model.AltBlock(
			pf, blkAst, Arrays.asList(null, new org.antlr.v4.codegen.model.CodeBlockForAlt(pf)));
		org.antlr.v4.codegen.model.RuleFunction rf = new org.antlr.v4.codegen.model.RuleFunction(pf, g.getRule("s"));
		rf.code = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(ab);
		BoundedLL2Optimizer.optimize(rf, pf, g);
		ab.alts = null;
		BoundedLL2Optimizer.optimize(rf, pf, g);
		ab.alts = java.util.Collections.emptyList();
		BoundedLL2Optimizer.optimize(rf, pf, g);
		ab.alts = Arrays.asList(new org.antlr.v4.codegen.model.CodeBlockForAlt(pf), new org.antlr.v4.codegen.model.CodeBlockForAlt(pf));
		ab.directLl2 = new org.antlr.v4.codegen.model.DirectLL2Switch(pf, 0, 1, "_x", null, null);
		BoundedLL2Optimizer.optimize(rf, pf, g);
		ab.directLl2 = null;

		// Non-greedy StarBlock rejected at L176
		org.antlr.v4.codegen.model.StarBlock ngStar = new org.antlr.v4.codegen.model.StarBlock(
			pf, ngStarAst, Arrays.asList(new org.antlr.v4.codegen.model.CodeBlockForAlt(pf)));
		rf.code = java.util.Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(ngStar);
		BoundedLL2Optimizer.optimize(rf, pf, g);
		assertNull(ngStar.directLl2);

		// tryBuildMaskCase: > MAX_MASK_TERMS (5 disjoint 64-bit buckets) -> null (L623)
		org.antlr.v4.runtime.misc.IntervalSet manyWords = new org.antlr.v4.runtime.misc.IntervalSet();
		for (int w = 0; w < 5; w++) {
			manyWords.add(w * 64 + 1, w * 64 + 5);
		}
		assertNull(BoundedLL2Optimizer.tryBuildMaskCase(pf, manyWords, 1, "_la"));

		// allocateHelperName skips name mentioned in @members (L639!)
		String hName = (String) CodegenTestSupport.invokeStatic(BoundedLL2Optimizer.class, "allocateHelperName",
			new Class<?>[]{int.class, java.util.Set.class, Grammar.class},
			Integer.valueOf(0), new java.util.HashSet<String>(), g);
		assertEquals("_ll2Predict_0_1", hName);

		// buildMaskAssistedArm with null factory & empty uniqueArms (L507) + tryAppendMaskArm with precedenceMode & EOF (L578-579)
		BoundedLL2Optimizer.CollisionArmSpec nullFacSpec = new BoundedLL2Optimizer.CollisionArmSpec(
			null, g, gen.getTarget(), null, false);
		assertNull(CodegenTestSupport.invokeStatic(BoundedLL2Optimizer.class, "buildMaskAssistedArm",
			new Class<?>[]{BoundedLL2Optimizer.CollisionArmSpec.class, String.class, List.class, int.class, boolean.class},
			nullFacSpec, "A", java.util.Collections.emptyList(), Integer.valueOf(0), Boolean.FALSE));
		BoundedLL2Optimizer.CollisionArmSpec precSpec = new BoundedLL2Optimizer.CollisionArmSpec(
			pf, g, gen.getTarget(), null, true);
		org.antlr.v4.runtime.misc.IntervalSet eofPlus = org.antlr.v4.runtime.misc.IntervalSet.of(Token.EOF);
		eofPlus.add(1, 4);
		Class<?> atCls = Class.forName("org.antlr.v4.codegen.BoundedLL2Optimizer$AltTokens");
		Object atObj = CodegenTestSupport.newInstance(atCls,
			new Class<?>[]{int.class, int.class, org.antlr.v4.runtime.misc.IntervalSet.class},
			Integer.valueOf(1), Integer.valueOf(1), eofPlus);
		assertEquals(0, ((Integer) CodegenTestSupport.invokeStatic(BoundedLL2Optimizer.class, "tryAppendMaskArm",
			new Class<?>[]{BoundedLL2Optimizer.CollisionArmSpec.class, atCls, List.class},
			precSpec, atObj, new java.util.ArrayList<Object>())).intValue());

		// BoundedLL2Lookahead deep branches: empty rules, null/empty rule actions, ctx-dep PredicateTransition,
		// SetTransition with null set, StepNode.equals null vs non-null ctx
		assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(null));
		org.antlr.v4.tool.Rule sRule = g.getRule("s");
		List<org.antlr.v4.tool.ast.ActionAST> origActs = sRule.actions;
		try {
			sRule.actions = null;
			assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(sRule));
			sRule.actions = java.util.Collections.emptyList();
			assertTrue(BoundedLL2Lookahead.hasOnlySyntheticEmptyActions(sRule));
		}
		finally {
			sRule.actions = origActs;
		}
		org.antlr.v4.runtime.atn.PredicateTransition ctxPred =
			new org.antlr.v4.runtime.atn.PredicateTransition(new org.antlr.v4.runtime.atn.BasicState(), 0, 0, true);
		org.antlr.v4.runtime.atn.PredicateTransition nonCtxPred =
			new org.antlr.v4.runtime.atn.PredicateTransition(new org.antlr.v4.runtime.atn.BasicState(), 0, 0, false);
		assertFalse(((Boolean) CodegenTestSupport.invokeStatic(BoundedLL2Lookahead.class, "isBlockedPredicate",
			new Class<?>[]{org.antlr.v4.runtime.atn.Transition.class, int.class}, ctxPred, Integer.valueOf(1))).booleanValue());
		assertTrue(((Boolean) CodegenTestSupport.invokeStatic(BoundedLL2Lookahead.class, "isBlockedPredicate",
			new Class<?>[]{org.antlr.v4.runtime.atn.Transition.class, int.class}, nonCtxPred, Integer.valueOf(1))).booleanValue());
		org.antlr.v4.runtime.atn.SetTransition nullSetTr =
			new org.antlr.v4.runtime.atn.SetTransition(new org.antlr.v4.runtime.atn.BasicState(), null);
		CodegenTestSupport.setField(nullSetTr, "set", null);
		org.antlr.v4.runtime.misc.IntervalSet dstSet = new org.antlr.v4.runtime.misc.IntervalSet();
		CodegenTestSupport.invokeStatic(BoundedLL2Lookahead.class, "addTerminalTokens",
			new Class<?>[]{org.antlr.v4.runtime.atn.ATN.class, org.antlr.v4.runtime.atn.Transition.class, org.antlr.v4.runtime.misc.IntervalSet.class},
			g.atn, nullSetTr, dstSet);
		assertTrue(dstSet.isNil());

		// StepNode.equals: null ctx vs non-null ctx
		org.antlr.v4.runtime.atn.ATNState st0 = g.atn.states.get(0);
		BoundedLL2Lookahead.StepNode snNull = new BoundedLL2Lookahead.StepNode(st0, null, 0);
		BoundedLL2Lookahead.StepNode snNonNull = new BoundedLL2Lookahead.StepNode(st0, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL, 0);
		assertFalse(snNull.equals(snNonNull));
		assertTrue(snNull.equals(new BoundedLL2Lookahead.StepNode(st0, null, 0)));
		assertNotNull(sRf);
	}
}
