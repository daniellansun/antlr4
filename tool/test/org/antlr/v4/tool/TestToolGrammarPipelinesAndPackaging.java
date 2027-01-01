/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.TargetProvider;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.parse.ToolANTLRLexer;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTErrorNode;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.Permission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated Tool pipeline, startup/packaging, TargetProvider SPI,
 * header/plain/missing target codegen, OutputModelWalker, concurrency, and
 * grammar ancestry / import / vocab-sort verification suite.
 */
public class TestToolGrammarPipelinesAndPackaging extends BaseTest {

	private static final ANTLRToolListener SILENT = org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;

	@Test
	public void testStartupPackagingBytecodeAndColdJvm() throws Exception {
		// 1. Zero CONSTANT_InvokeDynamic in non-GUI tool classes and ATNSerializer
		File classesDir = new File(Tool.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		assertTrue("Expected tool classes directory: " + classesDir, classesDir.isDirectory());
		List<String> offenders = new ArrayList<String>();
		scanDirectoryForInvokeDynamic(classesDir, classesDir, offenders);
		assertEquals("Unexpected CONSTANT_InvokeDynamic: " + offenders, Collections.<String>emptyList(), offenders);
		assertEquals(0, countInvokeDynamic(readClassBytes(ATNSerializer.class)));

		// 2. Cold JVM startup on JavaLR.g4 loads zero java.time (and on JDK 8 zero LambdaMetafactory / ASM;
		//    on JDK 9+, java.base internals themselves load LambdaMetafactory from CDS while step 1 above
		//    still enforces zero CONSTANT_InvokeDynamic across all non-GUI tool bytecode).
		boolean isJdk8 = System.getProperty("java.specification.version", "").startsWith("1.");
		File javaBin = new File(System.getProperty("java.home"), "bin/java");
		File grammarFile = new File("test/org/antlr/v4/test/tool/JavaLR.g4");
		if (!grammarFile.isFile()) grammarFile = new File("tool/test/org/antlr/v4/test/tool/JavaLR.g4");
		assertTrue("Missing JavaLR.g4: " + grammarFile.getAbsolutePath(), grammarFile.isFile());
		File outDir = Files.createTempDirectory("antlr4-cold-").toFile();
		try {
			ProcessBuilder pb = new ProcessBuilder(javaBin.getAbsolutePath(), "-verbose:class",
				"-cp", System.getProperty("java.class.path"), "org.antlr.v4.Tool",
				"-visitor", "-listener", "-Xexact-output-dir", "-o", outDir.getAbsolutePath(), grammarFile.getAbsolutePath());
			pb.redirectErrorStream(true);
			Process p = pb.start();
			List<String> forbidden = new ArrayList<String>();
			StringBuilder tail = new StringBuilder();
			try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = br.readLine()) != null) {
					if (line.contains("java.time.")
						|| (isJdk8 && (line.contains("LambdaMetafactory") || line.contains("objectweb.asm")))) {
						forbidden.add(line);
					}
					if (tail.length() > 4000) tail.delete(0, 2000);
					tail.append(line).append('\n');
				}
			}
			assertEquals("Tool exited non-zero:\n" + tail, 0, p.waitFor());
			assertTrue(new File(outDir, "JavaLRParser.java").isFile()
				&& new File(outDir, "JavaLRVisitor.java").isFile()
				&& new File(outDir, "JavaLRListener.java").isFile());
			assertEquals("Forbidden cold-startup classes: " + forbidden, Collections.<String>emptyList(), forbidden);
		}
		finally { deleteRecursively(outDir); }

		// 3. Packaged tool and complete JAR invariants (when target JARs are present)
		File targetDir = new File("target");
		if (!targetDir.isDirectory()) targetDir = new File("tool/target");
		File[] jars = targetDir.listFiles();
		File toolJar = null, completeJar = null;
		if (jars != null) {
			for (File f : jars) {
				String n = f.getName();
				if (n.startsWith("antlr4-") && n.endsWith("-complete.jar")) completeJar = f;
				else if (n.startsWith("antlr4-") && n.endsWith(".jar") && !n.endsWith("-tests.jar")
					&& !n.endsWith("-sources.jar") && !n.endsWith("-javadoc.jar")) toolJar = f;
			}
		}
		if (toolJar != null && toolJar.isFile()) {
			try (JarFile jf = new JarFile(toolJar)) {
				Attributes a = jf.getManifest().getMainAttributes();
				assertEquals("org.antlr.v4.Tool", a.getValue("Main-Class"));
				assertEquals("org.antlr.antlr4", a.getValue("Automatic-Module-Name"));
				assertNotNull(jf.getJarEntry("META-INF/services/org.antlr.v4.codegen.TargetProvider"));
			}
		}
		if (completeJar != null && completeJar.isFile()) {
			try (JarFile jf = new JarFile(completeJar)) {
				Attributes a = jf.getManifest().getMainAttributes();
				assertEquals("org.antlr.v4.Tool", a.getValue("Main-Class"));
				assertEquals("org.antlr.antlr4.complete", a.getValue("Automatic-Module-Name"));
				assertNotNull(jf.getJarEntry("org/antlr/v4/codegen/target/JavaTarget.class"));
				assertNotNull(jf.getJarEntry("org/antlr/v4/gui/TestRig.class"));
				assertNotNull(jf.getJarEntry("META-INF/services/org.antlr.v4.codegen.TargetProvider"));
				for (Enumeration<JarEntry> en = jf.entries(); en.hasMoreElements(); ) {
					String n = en.nextElement().getName();
					assertFalse(n, n.startsWith("com/ibm/icu/") || n.startsWith("com/carrotsearch/") || n.endsWith("module-info.class"));
					if (n.startsWith("META-INF/")) assertFalse(n, n.endsWith(".SF") || n.endsWith(".DSA") || n.endsWith(".RSA"));
				}
			}
		}
	}

	@Test
	public void testLoggingImportsVocabSortAncestryAndMainExit() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		// 1. -Xlog off vs on across imports, modes, tokenVocab, left-recursion, actions, sempreds
		ToolTestSupport.writeUtf8(dir, "MyLex.tokens", "ID=1\nNUM=2\n");
		ToolTestSupport.writeUtf8(dir, "ImpLex.g4", "lexer grammar ImpLex; channels { CH1 } tokens { T1 } @members { int f; } A : 'a' ; mode M1; B : 'b' ;");
		File mainLex = ToolTestSupport.writeUtf8(dir, "MainLex.g4", "lexer grammar MainLex; import ImpLex; C : 'c' ;");
		ToolTestSupport.writeUtf8(dir, "ImpParser.g4", "parser grammar ImpParser; sub : ID ;");
		File mainPar = ToolTestSupport.writeUtf8(dir, "MainParser.g4",
			"parser grammar MainParser; import ImpParser; options { tokenVocab=MyLex; }\n" +
			"top returns [int r] locals [int loc] : x=ID ImpParser.sub { $r = 1; $loc = $x.line; int v = $r; } ;\n");
		File logG = ToolTestSupport.writeUtf8(dir, "LogCheck.g4",
			"grammar LogCheck; @header { } @lexer::members { } expr : expr '+' expr # Add | {true}? ID # Id ; ID : [a-z]+ { int x = 1; } ; WS " +
				": [ \\t\\r\\n]+ -> skip ;");
		ToolTestSupport.AntlrLogGuard logGuard = ToolTestSupport.guardAntlrLogs();
		try {
			for (boolean logOn : new boolean[] { false, true }) {
				List<String> args = new ArrayList<String>();
				if (logOn) args.add("-Xlog");
				args.addAll(Arrays.asList("-lib", tmpdir, "-o", tmpdir, "-listener", "-visitor",
					mainLex.getAbsolutePath(), mainPar.getAbsolutePath(), logG.getAbsolutePath()));
				Tool t = ToolTestSupport.newQuietTool(null, args.toArray(new String[0]));
				t.processGrammarsOnCommandLine();
				assertEquals(0, t.getNumErrors());
				assertEquals(!logOn, t.logMgr.toString().isEmpty());
				if (logOn) {
					String logged = t.logMgr.toString();
					assertTrue(logged.contains("LL1") && logged.contains("semantics") && logged.contains("grammar") && logged.contains("left-recursion"));
				}
			}
		}
		finally {
			logGuard.close();
		}

		// 2. Unwritable output, .interp generation, output dir / writer / Option reflection / generateATNs edges
		File notDir = ToolTestSupport.writeUtf8(dir, "not-a-dir", "x");
		ErrorQueue wEq = new ErrorQueue();
		Grammar gW = new Grammar("W.g4", "grammar W; a : 'x' ;", wEq);
		forceOutput(gW.tool, notDir.getAbsolutePath());
		gW.tool.grammarEncoding = "UTF-8";
		gW.tool.removeListeners();
		gW.tool.addListener(wEq);
		gW.tool.process(gW, true);
		assertTrue(has(wEq, ErrorType.CANNOT_WRITE_FILE));

		File nested = new File(tmpdir, "nested/out");
		ErrorQueue zEq = new ErrorQueue();
		LexerGrammar gZ = new LexerGrammar("Z.g4", "lexer grammar Z; A : 'a' -> channel(2) ;", zEq);
		nameFromAst(gZ);
		forceOutput(gZ.tool, nested.getAbsolutePath());
		gZ.tool.grammarEncoding = "UTF-8";
		gZ.tool.removeListeners();
		gZ.tool.addListener(zEq);
		gZ.tool.process(gZ, true);
		String interp = read(new File(nested, "Z.interp"));
		assertTrue(interp.contains("token literal names:") && interp.contains("channel names:") && interp.contains("mode names:") && interp.contains("atn:"));

		Field optF = Tool.Option.class.getDeclaredField("fieldName");
		optF.setAccessible(true);
		String savedF = (String) optF.get(Tool.optionDefs[0]);
		optF.set(Tool.optionDefs[0], "notARealField");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new Tool(new String[] { "-o", tmpdir });
			assertNotNull(std.err());
		}
		finally { optF.set(Tool.optionDefs[0], savedF); }
		OpenTool ot = new OpenTool(null);
		assertEquals(".", ot.getOutputDirectory(null).getPath());
		assertEquals("sub", ot.getOutputDirectory("sub/t.g4").getPath());
		ot.outputDirectory = tmpdir;
		ot.setHaveOutputDir(true);
		ot.exact_output_dir = true;
		assertEquals(new File(tmpdir).getPath(), ot.getOutputDirectory("/var/lib/t.g4").getPath());
		ot.exact_output_dir = false;
		assertEquals(new File(tmpdir).getPath(), ot.getOutputDirectory("~/lib/t.g4").getPath());
		assertEquals(new File(tmpdir).getPath(), ot.getOutputDirectory(new File(tmpdir, "var" + File.separator + "lib" + File.separator + "t.g4").getAbsolutePath()).getPath());
		ot.grammarEncoding = "UTF-8";
		Writer w1 = ot.getOutputFileWriter(gW, "U1.java");
		w1.close();
		ot.outputDirectory = null;
		Writer w2 = ot.getOutputFileWriter(gW, "U2.java");
		w2.close();
		ot.outputDirectory = notDir.getAbsolutePath();
		ot.setHaveOutputDir(true);
		ot.generate_ATN_dot = true;
		ot.removeListeners();
		ot.addListener(SILENT);
		ot.generateATNs(gW);
		assertTrue(ot.errMgr.getNumErrors() > 0);

		// 3. Imports merge (OPTIONS_IN_DELEGATE), import clashes, unreadable import dir, sortGrammarByTokenVocab, BuildDependencyGenerator
		ToolTestSupport.writeUtf8(dir, "ImpM.g4",
			"lexer grammar ImpM; options { language=Java; superClass=Imported; } channels { EXTRA }\n" +
			"@members { int a; } @members { int b; } ID : [a-z]+ ; mode M; M_A : 'a' ; M_B : 'b' ;");
		File rootM = ToolTestSupport.writeUtf8(dir, "RootM.g4",
			"lexer grammar RootM; import ImpM; options { language=Java; superClass=Other; } channels { EXTRA, MINE }\n" +
			"@members { int c; } ROOT : [A-Z]+ ; mode M; M_C : 'c' ;");
		ErrorQueue impEq = new ErrorQueue();
		LexerGrammar mergedL = new LexerGrammar(rootM.getAbsolutePath(), read(rootM), impEq);
		assertTrue(has(impEq, ErrorType.OPTIONS_IN_DELEGATE) && mergedL.getRule("M_A") != null && mergedL.getRule("M_C") != null);

		ToolTestSupport.writeUtf8(dir, "PC.g4", "parser grammar PC; a : 'a' ;");
		File lcF = ToolTestSupport.writeUtf8(dir, "LC.g4", "lexer grammar LC; import PC; A : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "ClashLexer.g4", "lexer grammar ClashLexer; A : 'a' ;");
		File clashF = ToolTestSupport.writeUtf8(dir, "Clash.g4", "grammar Clash; import ClashLexer; a : A ;");
		assertTrue(new File(tmpdir, "BadImp.g4").mkdirs());
		File hostF = ToolTestSupport.writeUtf8(dir, "HostImp.g4", "parser grammar HostImp; import BadImp; a : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "VSort.g4", "lexer grammar VSort; A : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "UseVSort.g4", "parser grammar UseVSort; options { tokenVocab='sub/VSort'; } a : A ;");
		ToolTestSupport.writeUtf8(dir, "Junk.g4", "not a grammar\n");
		OpenTool impTool = new OpenTool(new String[] { "-lib", tmpdir, "-o", tmpdir, "-listener", "-visitor" });
		impTool.removeListeners();
		impTool.addListener(SILENT);
		assertTrue(impTool.loadGrammar(lcF.getAbsolutePath()).tool.errMgr.getNumErrors() > 0);
		assertTrue(impTool.loadGrammar(clashF.getAbsolutePath()).tool.errMgr.getNumErrors() > 0);
		assertTrue(impTool.loadGrammar(hostF.getAbsolutePath()).tool.errMgr.getNumErrors() > 0);
		assertNotNull(impTool.sortGrammarByTokenVocab(Arrays.asList(
			new File(tmpdir, "UseVSort.g4").getAbsolutePath(), new File(tmpdir, "VSort.g4").getAbsolutePath(), new File(tmpdir, "Junk.g4").getAbsolutePath())));
		Grammar tvG = new Grammar("parser grammar Q; options { tokenVocab=VSort; } a : A ;", SILENT);
		tvG.tool.libDirectory = ".";
		assertEquals(1, new BuildDependencyGenerator(tvG.tool, tvG).getNonImportDependenciesFileList().size());
		tvG.tool.libDirectory = tmpdir;
		assertNotNull(new BuildDependencyGenerator(tvG.tool, tvG).getDependenciesFileList());
		assertNull(new BuildDependencyGenerator(gW.tool, gW).getDependenciesFileList());
		assertEquals("T.g4", new BuildDependencyGenerator(ot, gW).groomQualifiedFileName(".", "T.g4"));
		assertEquals("out\\ dir" + File.separator + "T.g4", new BuildDependencyGenerator(ot, gW).groomQualifiedFileName("out dir", "T.g4"));
	}

	@Test
	public void testGrammarAncestryAstScopeParserAtnFactoryAndMainExit() throws Exception {
		mkdir(tmpdir);
		// Grammar ancestry, interpreter guards, GrammarAST BFS/error/options, ScopeParser, GrammarTransformPipeline, UnicodeData keys
		Grammar root = new Grammar("grammar Root; a : 'a' ;", SILENT), mid = new Grammar("grammar Mid; b : 'b' ;", SILENT);
		Grammar leaf = new Grammar("Leaf.g4", "parser grammar Leaf; options { abstract=true; } c : 'c' ;", SILENT);
		nameFromAst(root);
		nameFromAst(mid);
		nameFromAst(leaf);
		leaf.parent = mid;
		mid.parent = root;
		assertNull(root.getGrammarAncestors());
		assertEquals(root, leaf.getOutermostGrammar());
		assertEquals(Arrays.asList(root, mid), leaf.getGrammarAncestors());
		assertEquals("AbstractLeaf", leaf.getRecognizerName());
		assertEquals("parser", leaf.getDefaultActionScope());
		leaf.ast.grammarType = 0;
		assertNull(leaf.getDefaultActionScope());
		Grammar comb = new Grammar("grammar C; a : ID ; ID : [a-z]+ ;", SILENT);
		nameFromAst(comb);
		assertEquals("CParser", comb.getRecognizerName());
		assertTrue(comb.getStringLiterals().isEmpty());
		assertNotNull(comb.createLexerInterpreter(CharStreams.fromString("ab")));
		comb.implicitLexer = null;
		try {
			comb.createLexerInterpreter(CharStreams.fromString("ab"));
			fail();
		}
		catch (IllegalStateException expected) { }
		Grammar par = new Grammar("parser grammar P; a : 'x' ;", SILENT);
		try {
			par.createLexerInterpreter(CharStreams.fromString("x"));
			fail();
		}
		catch (IllegalStateException expected) { }
		par.atn = null;
		assertSame(par.getATN(), par.getATN());
		LexerGrammar lexNoAtn = new LexerGrammar("lexer grammar L; A : 'a' ;", SILENT);
		lexNoAtn.atn = null;
		try {
			lexNoAtn.createLexerInterpreter(CharStreams.fromString("a"));
			fail();
		}
		catch (IllegalStateException expected) { }
		assertEquals(root.name, new Grammar(root.tool, root.ast).name);
		try {
			new Grammar(new Tool(), null);
			fail();
		}
		catch (NullPointerException expected) { }
		OpenGrammar og = new OpenGrammar("grammar OG; a : 'a' ;");
		assertEquals("a", og.baseContext("a"));
		assertEquals("missing", og.baseContext("missing"));
		og.setLookaheadDFA(0, new DFA(og.atn.states.get(0), 0));
		og.ast = null;
		assertEquals(0, og.getType());
		assertNull(og.getTokenStream());
		assertNull(og.getTypeString());
		og.loadImportedGrammars();
		assertTrue(Grammar.getStateToGrammarRegionMap(null, null).isEmpty());
		File loadLex = ToolTestSupport.writeUtf8(new File(tmpdir), "LoadLex.g4", "lexer grammar LoadLex; C : 'c' ;");
		assertNotNull(Grammar.load(loadLex.getAbsolutePath()));
		Grammar misnamed = new Grammar(new File(tmpdir, "WrongName.g4").getPath(), "grammar T; a : 'a' ;", SILENT);
		assertTrue(misnamed.tool.errMgr.getNumErrors() > 0);

		GrammarAST bfsRoot = new GrammarAST(new CommonToken(1, "root")), c1 = new GrammarAST(new CommonToken(2, "c1")), c2 = new GrammarAST(new CommonToken(2, "c2"));
		bfsRoot.addChild(c1);
		bfsRoot.getChildren().add(null);
		bfsRoot.addChild(c2);
		assertEquals(Arrays.asList(c1, c2), bfsRoot.getNodesWithType(IntervalSet.of(2)));
		assertEquals(Arrays.asList(bfsRoot, c1, c2), bfsRoot.getNodesWithType((IntervalSet) null));
		assertNotNull(new Grammar("grammar BadEsc; options { superClass='\\q'; } s : ID ; ID : 'a' ;", SILENT).ast.getOptionString("superClass"));
		CommonTokenStream errTs = new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream("???"), ToolTestSupport.newQuietTool(null)));
		errTs.fill();
		GrammarASTErrorNode errN = new GrammarASTErrorNode(errTs, errTs.LT(1), errTs.LT(1), new RecognitionException(errTs));
		assertNotNull(errN.getText());
		assertNotNull(errN.toString());
		errN.getType();
		errN.isNil();
		GrammarInterpreterRuleContext girc = new GrammarInterpreterRuleContext(null, 0, 10);
		girc.setOuterAltNum(2);
		assertEquals(2, girc.getAltNumber());
		girc.setAltNumber(3);
		assertEquals(3, girc.getOuterAltNum());
		Grammar gpiG = new Grammar("grammar Gpi; s : A ; A : 'a' ;", SILENT);
		org.antlr.v4.runtime.CommonTokenStream gpiTs = new org.antlr.v4.runtime.CommonTokenStream(gpiG.createLexerInterpreter(CharStreams.fromString("a")));
		assertEquals(0, new GrammarParserInterpreter(gpiG, gpiG.atn, gpiTs).getNumberOfSyntaxErrors());
		assertNotNull(new GrammarParserInterpreter(gpiG, gpiG.fileName, gpiG.getVocabulary(), Arrays.asList(gpiG.getRuleNames()), gpiG.atn, gpiTs));
		assertNull(ScopeParser.parseAttributeDef(null, Tuple.create((String) null, 0), root));
		GrammarTransformPipeline tp = new GrammarTransformPipeline(root, root.tool);
		GrammarAST ph = new GrammarAST(new CommonToken(3, "loop"));
		ph.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "ID")));
		tp.expandParameterizedLoops(ph);
		GrammarTransformPipeline.setGrammarPtr(root, null);
		Class<?> ud = Class.forName("org.antlr.v4.unicode.UnicodeData");
		Method allKeys = ud.getDeclaredMethod("getAllPropertyKeys");
		allKeys.setAccessible(true);
		Method getCp = ud.getMethod("getPropertyCodePoints", String.class);
		@SuppressWarnings("unchecked") List<String> keys = (List<String>) allKeys.invoke(null);
		assertTrue(keys.size() > 3000);
		for (String k : keys) {
			assertEquals(-1, k.indexOf('-'));
			assertNotNull(getCp.invoke(null, k));
		}
		assertNull(getCp.invoke(null, "this_property_does_not_exist_zz"));

		// 5. ParserATNFactory misuse guards
		ParserATNFactory patn = new ParserATNFactory(par);
		try {
			new ParserATNFactory(null);
			fail();
		}
		catch (NullPointerException expected) { assertEquals("g", expected.getMessage()); }
		assertEquals(-1, patn.newState(BasicState.class, null).ruleIndex);
		try {
			patn.newState(NoDefaultConstructor.class, null);
			fail();
		}
		catch (UnsupportedOperationException expected) { }
		try {
			patn.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "skip")));
			fail();
		}
		catch (UnsupportedOperationException expected) { }
		try {
			patn.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "mode")), new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
			fail();
		}
		catch (UnsupportedOperationException expected) { }
		try {
			patn.lexerAltCommands(null, null);
			fail();
		}
		catch (UnsupportedOperationException expected) { }

		// 6. Tool.main System.exit / -XdbgST / -Xlog return paths (JDK 8-17 where SecurityManager is supported)
		final SecurityManager prevSm = System.getSecurityManager();
		boolean smInstalled = false;
		try {
			System.setSecurityManager(new SecurityManager() {
				@Override public void checkPermission(Permission perm) { }
				@Override public void checkExit(int status) { throw new SecurityException("exit " + status); }
			});
			smInstalled = true;
		}
		catch (UnsupportedOperationException ignored) { }
		if (smInstalled) {
			ToolTestSupport.AntlrLogGuard mainLogGuard = ToolTestSupport.guardAntlrLogs();
			try {
				ToolTestSupport.withSTFlags(new ToolTestSupport.ThrowingRunnable() {
					@Override public void run() throws Exception {
						try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
							try {
								Tool.main(new String[0]);
								fail();
							}
							catch (SecurityException e) {
								assertEquals("exit 0", e.getMessage());
							}
							try {
								Tool.main(new String[] { "-not-an-option" });
								fail();
							}
							catch (SecurityException e) {
								assertEquals("exit 1", e.getMessage());
							}
							Tool.main(new String[] { "-XdbgST" });
							File mFile = ToolTestSupport.writeUtf8(new File(tmpdir), "MainOk.g4", "grammar MainOk; a : 'a' ;");
							try {
								Tool.main(new String[] { "-o", tmpdir, mFile.getAbsolutePath() });
								fail();
							}
							catch (SecurityException e) {
								assertEquals("exit 0", e.getMessage());
							}
							Tool.main(new String[] { "-Xlog", "-XdbgST" });
							assertTrue(std.out().contains("ANTLR Parser Generator"));
						}
					}
				});
			}
			finally {
				System.setSecurityManager(prevSm);
				mainLogGuard.close();
			}
		}
	}

	private static void nameFromAst(Grammar g) {
		if (g.name == null && g.ast != null && g.ast.getChildCount() > 0) g.name = g.ast.getChild(0).getText();
	}

	private static void forceOutput(Tool tool, String dir) throws Exception {
		tool.outputDirectory = dir;
		Field flag = Tool.class.getDeclaredField("haveOutputDir");
		flag.setAccessible(true);
		flag.setBoolean(tool, true);
	}

	private static boolean has(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage m : eq.all) if (m.getErrorType() == type) return true;
		for (ANTLRMessage m : eq.errors) if (m.getErrorType() == type) return true;
		return false;
	}

	private static String read(File f) throws Exception {
		assertTrue(f.getPath() + " missing", f.isFile());
		return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
	}

	private static void scanDirectoryForInvokeDynamic(File root, File dir, List<String> offenders) throws Exception {
		File[] children = dir.listFiles();
		if (children == null) return;
		for (File f : children) {
			if (f.isDirectory()) scanDirectoryForInvokeDynamic(root, f, offenders);
			else if (f.getName().endsWith(".class")) {
				String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
				if (!rel.startsWith("org/antlr/v4/gui/")) {
					int c = countInvokeDynamic(Files.readAllBytes(f.toPath()));
					if (c > 0) offenders.add(rel + "(" + c + ")");
				}
			}
		}
	}

	private static byte[] readClassBytes(Class<?> clazz) throws Exception {
		try (InputStream in = clazz.getResourceAsStream("/" + clazz.getName().replace('.', '/') + ".class")) {
			assertNotNull(in);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
			return bos.toByteArray();
		}
	}

	private static int countInvokeDynamic(byte[] bytes) throws Exception {
		DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
		assertEquals(0xCAFEBABE, dis.readInt());
		dis.readUnsignedShort();
		dis.readUnsignedShort();
		int cpCount = dis.readUnsignedShort(), indy = 0;
		for (int i = 1; i < cpCount; i++) {
			switch (dis.readUnsignedByte()) {
				case 1: dis.skipBytes(dis.readUnsignedShort());
				break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 17: dis.skipBytes(4);
				break;
				case 18: indy++;
				dis.skipBytes(4);
				break;
				case 5: case 6: dis.skipBytes(8);
				i++;
				break;
				case 7: case 8: case 16: case 19: case 20: dis.skipBytes(2);
				break;
				case 15: dis.skipBytes(3);
				break;
				default: throw new AssertionError("Unknown constant pool tag");
			}
		}
		return indy;
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) return;
		File[] kids = f.listFiles();
		if (kids != null) for (File c : kids) deleteRecursively(c);
		f.delete();
	}

	public static class OpenTool extends Tool {
		public OpenTool(String[] args) { super(args); }
		void setHaveOutputDir(boolean v) { haveOutputDir = v; }
	}
	public static class OpenGrammar extends Grammar {
		public OpenGrammar(String text) throws RecognitionException { super(text); }
		String baseContext(String name) { return getBaseContextName(name); }
	}
	public static final class NoDefaultConstructor extends org.antlr.v4.runtime.atn.ATNState {
		public NoDefaultConstructor(int ignored) { }
		@Override public int getStateType() { return INVALID_TYPE; }
	}
}
