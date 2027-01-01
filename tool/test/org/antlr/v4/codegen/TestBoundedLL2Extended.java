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
}
