/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.SourceType;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.tool.BuildDependencyGenerator;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive verification suite for {@code -split-parser} ({@code U21}):
 * monolithic zero-overhead invariance, full Java feature-matrix execution parity,
 * strict {@code -Xlint:all -Xlint:-serial -Werror} compilation, zero ATN leakage
 * in lean parser, zero {@code <clinit>} in contexts, lazy {@code *DFA} loading,
 * {@code -depend} listing, and standalone {@link SourceType} generation.
 */
public class TestSplitParser extends BaseTest {

	private static String readUtf8(File file) throws IOException {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	private void compileStrict(File dir, String... fileNames) throws IOException {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler required", compiler);
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		StandardJavaFileManager fm = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);
		try {
			List<File> files = new ArrayList<File>(fileNames.length);
			for (String name : fileNames) {
				File f = new File(dir, name);
				assertTrue("Missing generated file: " + f, f.isFile());
				files.add(f);
			}
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(files);
			List<String> opts = Arrays.asList(
				"-g", "-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror",
				"-d", dir.getAbsolutePath(),
				"-cp", dir.getAbsolutePath() + File.pathSeparator + CLASSPATH
			);
			Boolean ok = compiler.getTask(null, fm, diagnostics, opts, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				StringBuilder sb = new StringBuilder("Strict javac failed:\n");
				for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
					sb.append(d).append('\n');
				}
				throw new AssertionError(sb.toString());
			}
		}
		finally {
			fm.close();
		}
	}

	/**
	 * Minimal JVM classfile inspector checking whether a compiled {@code .class}
	 * declares a {@code <clinit>} method (JVMS §4.1).
	 */
	private static boolean classHasClinit(File classFile) throws IOException {
		try (DataInputStream in = new DataInputStream(Files.newInputStream(classFile.toPath()))) {
			int magic = in.readInt();
			assertEquals("Invalid classfile magic", 0xCAFEBABE, magic);
			in.readUnsignedShort(); // minor
			in.readUnsignedShort(); // major
			int cpCount = in.readUnsignedShort();
			String[] utf8 = new String[cpCount];
			for (int i = 1; i < cpCount; i++) {
				int tag = in.readUnsignedByte();
				switch (tag) {
					case 1: // CONSTANT_Utf8
						utf8[i] = in.readUTF();
						break;
					case 3: // Integer
					case 4: // Float
					case 9: // Fieldref
					case 10: // Methodref
					case 11: // InterfaceMethodref
					case 12: // NameAndType
					case 17: // Dynamic
					case 18: // InvokeDynamic
						in.skipBytes(4);
						break;
					case 5: // Long
					case 6: // Double
						in.skipBytes(8);
						i++;
						break;
					case 7: // Class
					case 8: // String
					case 16: // MethodType
					case 19: // Module
					case 20: // Package
						in.skipBytes(2);
						break;
					case 15: // MethodHandle
						in.skipBytes(3);
						break;
					default:
						throw new IOException("Unsupported constant pool tag: " + tag);
				}
			}
			in.readUnsignedShort(); // access_flags
			in.readUnsignedShort(); // this_class
			in.readUnsignedShort(); // super_class
			int interfacesCount = in.readUnsignedShort();
			in.skipBytes(interfacesCount * 2);
			int fieldsCount = in.readUnsignedShort();
			for (int i = 0; i < fieldsCount; i++) {
				in.skipBytes(6);
				int attrCount = in.readUnsignedShort();
				for (int j = 0; j < attrCount; j++) {
					in.readUnsignedShort();
					int attrLen = in.readInt();
					in.skipBytes(attrLen);
				}
			}
			int methodsCount = in.readUnsignedShort();
			for (int i = 0; i < methodsCount; i++) {
				in.readUnsignedShort(); // access_flags
				int nameIdx = in.readUnsignedShort();
				in.readUnsignedShort(); // descriptor_index
				if ("<clinit>".equals(utf8[nameIdx])) {
					return true;
				}
				int attrCount = in.readUnsignedShort();
				for (int j = 0; j < attrCount; j++) {
					in.readUnsignedShort();
					int attrLen = in.readInt();
					in.skipBytes(attrLen);
				}
			}
			return false;
		}
	}

	@Test
	public void monolithicOutputIsUnchangedAndSplitTemplatesRemainUnloaded() throws Exception {
		String grammar =
			"grammar Mono;\n" +
			"s : expr EOF ;\n" +
			"expr : expr '*' expr #Mul\n" +
			"     | expr '+' expr #Add\n" +
			"     | INT #Int\n" +
			"     ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		Field splitField = JavaTarget.class.getDeclaredField("targetSplitTemplates");
		splitField.setAccessible(true);
		@SuppressWarnings("unchecked")
		ThreadLocal<?> tl = (ThreadLocal<?>) splitField.get(null);
		tl.remove();

		ErrorQueue eq = antlr("Mono.g4", grammar, false, "-visitor");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertNull("JavaSplitParser.stg must not be loaded when -split-parser is disabled", tl.get());

		File dir = new File(tmpdir);
		assertFalse(new File(dir, "MonoParserContexts.java").exists());
		assertFalse(new File(dir, "MonoParserDFA.java").exists());
		String parserSrc = readUtf8(new File(dir, "MonoParser.java"));
		assertFalse(parserSrc.contains("MonoParserContexts"));
		assertFalse(parserSrc.contains("MonoParserDFA"));
		assertTrue(parserSrc.contains("public static final String _serializedATN"));
	}

	@Test
	public void splitParserFullFeatureMatrixCompileAndExecute() throws Exception {
		String grammar =
			"grammar Rich;\n" +
			"@parser::members {\n" +
			"    public boolean allowGuard = true;\n" +
			"}\n" +
			"prog returns [int total]\n" +
			"    locals [int count = 0]\n" +
			"    : (s+=stmt)+ EOF { $total = $count; }\n" +
			"    ;\n" +
			"stmt\n" +
			"    : ID '=' e=expr ';' { $prog::count += $e.val; } #Assign\n" +
			"    | 'guard' id=ID { allowGuard && $id.text.equals(\"ok\") }? ';' { $prog::count += 100; } #Guarded\n" +
			"    | 'calc' v=calc[10] ';' { $prog::count += $v.val; } #CalcStmt\n" +
			"    | ';' #Empty\n" +
			"    ;\n" +
			"calc[int base] returns [int val]\n" +
			"    : n=INT { $val = $base + Integer.parseInt($n.text); }\n" +
			"    ;\n" +
			"expr returns [int val]\n" +
			"    : l=expr '*' r=expr { $val = $l.val * $r.val; } #Mul\n" +
			"    | l=expr '+' r=expr { $val = $l.val + $r.val; } #Add\n" +
			"    | '(' e=expr ')' { $val = $e.val; } #Paren\n" +
			"    | n=INT { $val = Integer.parseInt($n.text); } #Int\n" +
			"    ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		File monoDir = new File(tmpdir, "mono");
		File splitDir = new File(tmpdir, "split");
		assertTrue(monoDir.mkdirs());
		assertTrue(splitDir.mkdirs());
		writeFile(monoDir.getAbsolutePath(), "Rich.g4", grammar);
		writeFile(splitDir.getAbsolutePath(), "Rich.g4", grammar);

		Tool monoTool = new Tool(new String[] {
			"-o", monoDir.getAbsolutePath(), "-visitor", "-listener",
			new File(monoDir, "Rich.g4").getAbsolutePath()
		});
		ErrorQueue monoEq = new ErrorQueue(monoTool);
		monoTool.addListener(monoEq);
		monoTool.processGrammarsOnCommandLine();
		assertTrue("Monolithic errors: " + monoEq.errors, monoEq.errors.isEmpty());

		Tool splitTool = new Tool(new String[] {
			"-o", splitDir.getAbsolutePath(), "-visitor", "-listener", "-split-parser",
			new File(splitDir, "Rich.g4").getAbsolutePath()
		});
		ErrorQueue splitEq = new ErrorQueue(splitTool);
		splitTool.addListener(splitEq);
		splitTool.processGrammarsOnCommandLine();
		assertTrue("Split errors: " + splitEq.errors, splitEq.errors.isEmpty());
		assertEquals("Split warnings must match monolithic warnings", monoEq.warnings.size(), splitEq.warnings.size());
		for (org.antlr.v4.tool.ANTLRMessage w : splitEq.warnings) {
			assertFalse("Unexpected template warning: " + w,
				w.getErrorType() == org.antlr.v4.tool.ErrorType.STRING_TEMPLATE_WARNING);
		}

		compileStrict(monoDir,
			"RichLexer.java", "RichParser.java",
			"RichListener.java", "RichBaseListener.java",
			"RichVisitor.java", "RichBaseVisitor.java");
		compileStrict(splitDir,
			"RichLexer.java", "RichParser.java",
			"RichParserContexts.java", "RichParserDFA.java",
			"RichListener.java", "RichBaseListener.java",
			"RichVisitor.java", "RichBaseVisitor.java");

		// Verify Listener/Visitor use RichParserContexts.*Context while Javadoc still links RichParser.
		String listenerSrc = readUtf8(new File(splitDir, "RichListener.java"));
		assertTrue(listenerSrc.contains("RichParserContexts.ProgContext"));
		assertTrue(listenerSrc.contains("RichParserContexts.MulContext"));
		assertTrue(listenerSrc.contains("{@link RichParser}"));
		String visitorSrc = readUtf8(new File(splitDir, "RichVisitor.java"));
		assertTrue(visitorSrc.contains("RichParserContexts.AddContext"));
		assertTrue(visitorSrc.contains("{@link RichParser}"));

		String input = "x = (2 + 3) * 4; guard ok; calc 5; ;";
		String[] monoResult = runRichParser(monoDir, input);
		String[] splitResult = runRichParser(splitDir, input);

		assertEquals("Parse tree must match identically", monoResult[0], splitResult[0]);
		assertEquals("Return/non-local attribute total must match", "135", splitResult[1]);
		assertEquals("Return/non-local attribute total parity", monoResult[1], splitResult[1]);
		assertEquals("Serialized ATN must match identically", monoResult[2], splitResult[2]);
		assertEquals("Listener walk must match identically", monoResult[3], splitResult[3]);
	}

	private static String[] runRichParser(File dir, String input) throws Exception {
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, TestSplitParser.class.getClassLoader())) {
			Class<?> lexClass = cl.loadClass("RichLexer");
			Class<?> parserClass = cl.loadClass("RichParser");
			Constructor<?> lexCtor = lexClass.getConstructor(CharStream.class);
			Constructor<?> parserCtor = parserClass.getConstructor(TokenStream.class);

			Lexer lexer = (Lexer) lexCtor.newInstance(CharStreams.fromString(input));
			Parser parser = (Parser) parserCtor.newInstance(new CommonTokenStream(lexer));
			Method progMethod = parserClass.getMethod("prog");
			ParserRuleContext tree = (ParserRuleContext) progMethod.invoke(parser);

			assertEquals(0, parser.getNumberOfSyntaxErrors());
			int total = tree.getClass().getField("total").getInt(tree);
			String treeStr = tree.toStringTree(parser);
			String atn = parser.getSerializedATN();

			Class<?> baseListenerClass = cl.loadClass("RichBaseListener");
			final StringBuilder walkLog = new StringBuilder();
			ParseTreeListener listener = (ParseTreeListener) baseListenerClass.getDeclaredConstructor().newInstance();
			// Verify ParseTreeWalker invokes enterRule/exitRule on split contexts cleanly.
			ParseTreeWalker.DEFAULT.walk(new ParseTreeListener() {
				@Override
				public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode node) {
					walkLog.append('T').append(node.getText()).append('|');
				}
				@Override
				public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) {
					walkLog.append('E');
				}
				@Override
				public void enterEveryRule(ParserRuleContext ctx) {
					walkLog.append('+').append(ctx.getRuleIndex()).append(':').append(ctx.getClass().getSimpleName()).append('|');
				}
				@Override
				public void exitEveryRule(ParserRuleContext ctx) {
					walkLog.append('-').append(ctx.getRuleIndex()).append('|');
				}
			}, tree);
			ParseTreeWalker.DEFAULT.walk(listener, tree);
			return new String[] { treeStr, String.valueOf(total), atn, walkLog.toString() };
		}
	}

	@Test
	public void splitParserOptionsMatrixBaseContextAccessLevelAndContextSuperClass() throws Exception {
		String customSuper =
			"package demo;\n" +
			"import org.antlr.v4.runtime.ParserRuleContext;\n" +
			"public class CustomRuleCtx extends ParserRuleContext {\n" +
			"    public CustomRuleCtx() { super(); }\n" +
			"    public CustomRuleCtx(ParserRuleContext parent, int invokingState) { super(parent, invokingState); }\n" +
			"}\n";
		String grammar =
			"grammar Opts;\n" +
			"options { contextSuperClass = CustomRuleCtx; accessLevel = package; }\n" +
			"entry : (a | b) EOF ;\n" +
			"a : 'a' ID ;\n" +
			"b options { baseContext = a; } : 'b' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		File pkgDir = new File(tmpdir, "demo");
		assertTrue(pkgDir.mkdirs());
		writeFile(pkgDir.getAbsolutePath(), "CustomRuleCtx.java", customSuper);
		writeFile(tmpdir, "Opts.g4", grammar);

		Tool tool = new Tool(new String[] {
			"-o", pkgDir.getAbsolutePath(),
			"-package", "demo",
			"-visitor", "-listener", "-split-parser",
			new File(tmpdir, "Opts.g4").getAbsolutePath()
		});
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		tool.processGrammarsOnCommandLine();
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());

		// Verify package-private access level on all split parser classes.
		String parserSrc = readUtf8(new File(pkgDir, "OptsParser.java"));
		String ctxSrc = readUtf8(new File(pkgDir, "OptsParserContexts.java"));
		String dfaSrc = readUtf8(new File(pkgDir, "OptsParserDFA.java"));
		assertTrue(parserSrc.contains("\nclass OptsParser extends Parser"));
		assertTrue(ctxSrc.contains("\nfinal class OptsParserContexts"));
		assertTrue(dfaSrc.contains("\nfinal class OptsParserDFA"));

		compileStrict(new File(tmpdir),
			"demo/CustomRuleCtx.java",
			"demo/OptsLexer.java", "demo/OptsParser.java",
			"demo/OptsParserContexts.java", "demo/OptsParserDFA.java",
			"demo/OptsListener.java", "demo/OptsBaseListener.java",
			"demo/OptsVisitor.java", "demo/OptsBaseVisitor.java");

		try (URLClassLoader cl = new URLClassLoader(new URL[] { new File(tmpdir).toURI().toURL() }, getClass().getClassLoader())) {
			Class<?> lexClass = cl.loadClass("demo.OptsLexer");
			Class<?> parserClass = cl.loadClass("demo.OptsParser");
			Class<?> superClass = cl.loadClass("demo.CustomRuleCtx");
			Constructor<?> lexCtor = lexClass.getDeclaredConstructor(CharStream.class);
			lexCtor.setAccessible(true);
			Constructor<?> parserCtor = parserClass.getDeclaredConstructor(TokenStream.class);
			parserCtor.setAccessible(true);

			Lexer lex = (Lexer) lexCtor.newInstance(CharStreams.fromString("b hello"));
			Parser parser = (Parser) parserCtor.newInstance(new CommonTokenStream(lex));
			Method entry = parserClass.getMethod("entry");
			entry.setAccessible(true);
			ParseTree tree = (ParseTree) entry.invoke(parser);
			assertTrue("Generated split context must extend contextSuperClass", superClass.isInstance(tree));
			assertEquals("demo.OptsParserContexts$AContext", tree.getChild(0).getClass().getName());
			assertEquals("(entry (a b hello) <EOF>)", tree.toStringTree(parser));
		}
	}

	@Test
	public void splitParserForceAtnAndDeferredChoicesCompileAndExecute() throws Exception {
		String grammar =
			"grammar Defer;\n" +
			"start : decl+ EOF ;\n" +
			"decl\n" +
			"    : ID ID ';' #TwoId\n" +
			"    | ID INT ';' #IdInt\n" +
			"    | '(' expr ')' ';' #Group\n" +
			"    ;\n" +
			"expr\n" +
			"    : expr '+' expr #Plus\n" +
			"    | expr '-' expr #Minus\n" +
			"    | INT #Num\n" +
			"    | ID #Var\n" +
			"    ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		File deferDir = new File(tmpdir, "defer");
		File forceDir = new File(tmpdir, "force");
		assertTrue(deferDir.mkdirs());
		assertTrue(forceDir.mkdirs());
		writeFile(deferDir.getAbsolutePath(), "Defer.g4", grammar);
		writeFile(forceDir.getAbsolutePath(), "Defer.g4", grammar);

		Tool t1 = new Tool(new String[] { "-o", deferDir.getAbsolutePath(), "-split-parser", "-visitor", new File(deferDir, "Defer.g4").getAbsolutePath() });
		ErrorQueue eq1 = new ErrorQueue(t1);
		t1.addListener(eq1);
		t1.processGrammarsOnCommandLine();
		assertTrue("Defer errors: " + eq1.errors, eq1.errors.isEmpty());

		Tool t2 = new Tool(new String[] { "-o", forceDir.getAbsolutePath(), "-split-parser", "-Xforce-atn", "-visitor", new File(forceDir, "Defer.g4").getAbsolutePath() });
		ErrorQueue eq2 = new ErrorQueue(t2);
		t2.addListener(eq2);
		t2.processGrammarsOnCommandLine();
		assertTrue("Force-ATN errors: " + eq2.errors, eq2.errors.isEmpty());

		String[] files = {
			"DeferLexer.java", "DeferParser.java", "DeferParserContexts.java", "DeferParserDFA.java",
			"DeferListener.java", "DeferBaseListener.java", "DeferVisitor.java", "DeferBaseVisitor.java"
		};
		compileStrict(deferDir, files);
		compileStrict(forceDir, files);

		String input = "a b; x 42; (1 + y - 3);";
		assertEquals(parseTreeWith(deferDir, "DeferLexer", "DeferParser", "start", input),
			parseTreeWith(forceDir, "DeferLexer", "DeferParser", "start", input));
	}

	private static String parseTreeWith(File dir, String lexerName, String parserName, String startRule, String input) throws Exception {
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, TestSplitParser.class.getClassLoader())) {
			Lexer lex = (Lexer) cl.loadClass(lexerName).getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
			Class<?> pClass = cl.loadClass(parserName);
			Parser parser = (Parser) pClass.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			ParseTree tree = (ParseTree) pClass.getMethod(startRule).invoke(parser);
			assertEquals(0, parser.getNumberOfSyntaxErrors());
			return tree.toStringTree(parser);
		}
	}

	@Test
	public void splitParserHasZeroClinitInContextsAndLazyDfaLoading() throws Exception {
		String grammar =
			"grammar Lazy;\n" +
			"s : item+ EOF ;\n" +
			"item : ID #IdItem | INT #IntItem ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		ErrorQueue eq = antlr("Lazy.g4", grammar, false, "-split-parser", "-visitor");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());

		File dir = new File(tmpdir);
		String leanSrc = readUtf8(new File(dir, "LazyParser.java"));
		assertFalse("Lean parser must not embed _serializedATN", leanSrc.contains("_serializedATN"));
		assertFalse("Lean parser must not embed _ATN field", leanSrc.contains("public static final ATN _ATN"));
		assertTrue("Lean parser must delegate getSerializedATN() to *DFA", leanSrc.contains("LazyParserDFA.getSerializedATN()"));

		compileStrict(dir,
			"LazyLexer.java", "LazyParser.java",
			"LazyParserContexts.java", "LazyParserDFA.java",
			"LazyListener.java", "LazyBaseListener.java",
			"LazyVisitor.java", "LazyBaseVisitor.java");

		// Verify 0 <clinit> in LazyParserContexts and every nested *Context class.
		File[] classFiles = dir.listFiles();
		assertNotNull(classFiles);
		int checkedContexts = 0;
		for (File cf : classFiles) {
			if (cf.getName().startsWith("LazyParserContexts") && cf.getName().endsWith(".class")) {
				assertFalse("Contexts class must have zero <clinit>: " + cf.getName(), classHasClinit(cf));
				checkedContexts++;
			}
		}
		assertTrue("Expected LazyParserContexts + nested context classes", checkedContexts >= 4);

		// Verify lazy *DFA loading: touching LazyParser.VOCABULARY / ruleNames must NOT load LazyParserDFA.
		final Set<String> loaded = new HashSet<String>();
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader()) {
			@Override
			protected Class<?> findClass(String name) throws ClassNotFoundException {
				loaded.add(name);
				return super.findClass(name);
			}
		}) {
			Class<?> parserClass = cl.loadClass("LazyParser");
			assertNotNull(parserClass.getField("VOCABULARY").get(null));
			assertNotNull(parserClass.getField("ruleNames").get(null));
			assertFalse("LazyParserDFA must not be loaded before parser instantiation",
				loaded.contains("LazyParserDFA"));

			Class<?> lexClass = cl.loadClass("LazyLexer");
			Lexer lex = (Lexer) lexClass.getConstructor(CharStream.class).newInstance(CharStreams.fromString("abc 123"));
			Parser parser = (Parser) parserClass.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			assertTrue("LazyParserDFA must be loaded once parser is instantiated",
				loaded.contains("LazyParserDFA"));
			ParseTree tree = (ParseTree) parserClass.getMethod("s").invoke(parser);
			assertEquals("(s (item abc) (item 123) <EOF>)", tree.toStringTree(parser));
		}
	}

	@Test
	public void splitParserDependAndStandaloneSourceTypeGenerationAndLexerNoOp() throws Exception {
		String parserGrammar =
			"grammar Dep;\n" +
			"s : expr EOF ;\n" +
			"expr : expr '+' expr | INT ;\n" +
			"INT : [0-9]+ ;\n";

		mkdir(tmpdir);
		writeFile(tmpdir, "Dep.g4", parserGrammar);

		// 1. Verify BuildDependencyGenerator lists all 3 split parser files when -split-parser is set.
		Tool splitTool = new Tool(new String[] { "-o", tmpdir, "-split-parser", "-no-listener", new File(tmpdir, "Dep.g4").getAbsolutePath() });
		Grammar g = splitTool.loadGrammar(new File(tmpdir, "Dep.g4").getAbsolutePath());
		splitTool.process(g, false);
		BuildDependencyGenerator depGen = new BuildDependencyGenerator(splitTool, g);
		List<File> genFiles = depGen.getGeneratedFileList();
		Set<String> names = new HashSet<String>();
		for (File f : genFiles) {
			names.add(f.getName());
		}
		assertTrue("Expected DepParser.java in -depend", names.contains("DepParser.java"));
		assertTrue("Expected DepParserContexts.java in -depend", names.contains("DepParserContexts.java"));
		assertTrue("Expected DepParserDFA.java in -depend", names.contains("DepParserDFA.java"));

		// 2. Verify standalone CodeGenerator.generateParser(SourceType) for each split type.
		CodeGenerator cg = new CodeGenerator(g);
		ST dfa = cg.generateParser(SourceType.SOURCE_DFA);
		ST ctxs = cg.generateParser(SourceType.SOURCE_CONTEXTS);
		ST lean = cg.generateParser(SourceType.SOURCE_LEAN);
		assertTrue(dfa.render().contains("final class DepParserDFA"));
		assertTrue(ctxs.render().contains("final class DepParserContexts"));
		assertTrue(lean.render().contains("DepParserDFA._ATN"));

		// 3. Verify -split-parser is a clean no-op for pure lexer grammars.
		String lexerGrammar =
			"lexer grammar PureLex;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue lexEq = antlr("PureLex.g4", lexerGrammar, false, "-split-parser");
		assertTrue("Unexpected lexer errors: " + lexEq.errors, lexEq.errors.isEmpty());
		assertTrue(new File(tmpdir, "PureLex.java").isFile());
		assertFalse(new File(tmpdir, "PureLexDFA.java").exists());
		assertFalse(new File(tmpdir, "PureLexContexts.java").exists());
	}

	@Test
	public void splitParserHeaderDeclaredPackageAndStandaloneApiWithoutFlag() throws Exception {
		// 1. @header { package hdrpkg; } without -package must emit package in *DFA.java too.
		String hdrGrammar =
			"grammar Hdr;\n" +
			"@header { package hdrpkg; }\n" +
			"s : ID EOF ;\n" +
			"ID : [a-z]+ ;\n";
		File pkgDir = new File(tmpdir, "hdrpkg");
		assertTrue(pkgDir.mkdirs());
		writeFile(tmpdir, "Hdr.g4", hdrGrammar);
		Tool hdrTool = new Tool(new String[] {
			"-o", pkgDir.getAbsolutePath(), "-split-parser", "-visitor",
			new File(tmpdir, "Hdr.g4").getAbsolutePath()
		});
		ErrorQueue hdrEq = new ErrorQueue(hdrTool);
		hdrTool.addListener(hdrEq);
		hdrTool.processGrammarsOnCommandLine();
		assertTrue("Unexpected errors: " + hdrEq.errors, hdrEq.errors.isEmpty());
		assertTrue(readUtf8(new File(pkgDir, "HdrParserDFA.java")).contains("package hdrpkg;"));
		compileStrict(new File(tmpdir),
			"hdrpkg/HdrLexer.java", "hdrpkg/HdrParser.java",
			"hdrpkg/HdrParserContexts.java", "hdrpkg/HdrParserDFA.java",
			"hdrpkg/HdrListener.java", "hdrpkg/HdrBaseListener.java",
			"hdrpkg/HdrVisitor.java", "hdrpkg/HdrBaseVisitor.java");

		// 2. Direct CodeGenerator.generateParser(SourceType.*) MUST produce compilable split code
		//    even when tool.gen_split_parser == false!
		String plainGrammar =
			"grammar Direct;\n" +
			"s : expr EOF ;\n" +
			"expr : expr '+' expr #Plus | INT #Num ;\n" +
			"INT : [0-9]+ ;\n";
		File directDir = new File(tmpdir, "direct");
		assertTrue(directDir.mkdirs());
		writeFile(directDir.getAbsolutePath(), "Direct.g4", plainGrammar);
		Tool defaultTool = new Tool(new String[] { "-o", directDir.getAbsolutePath(), "-no-listener", new File(directDir, "Direct.g4").getAbsolutePath() });
		assertFalse("Default tool must have gen_split_parser == false", defaultTool.gen_split_parser);
		Grammar g = defaultTool.loadGrammar(new File(directDir, "Direct.g4").getAbsolutePath());
		CodeGenerator cg = new CodeGenerator(g);
		writeFile(directDir.getAbsolutePath(), "DirectLexer.java", new CodeGenerator(g.implicitLexer).generateLexer().render());
		writeFile(directDir.getAbsolutePath(), "DirectParserDFA.java", cg.generateParser(SourceType.SOURCE_DFA).render());
		writeFile(directDir.getAbsolutePath(), "DirectParserContexts.java", cg.generateParser(SourceType.SOURCE_CONTEXTS).render());
		writeFile(directDir.getAbsolutePath(), "DirectParser.java", cg.generateParser(SourceType.SOURCE_LEAN).render());
		compileStrict(directDir, "DirectLexer.java", "DirectParser.java", "DirectParserContexts.java", "DirectParserDFA.java");
		assertEquals("(s (expr (expr 1) + (expr 2)) <EOF>)",
			parseTreeWith(directDir, "DirectLexer", "DirectParser", "s", "1+2"));
	}
}
