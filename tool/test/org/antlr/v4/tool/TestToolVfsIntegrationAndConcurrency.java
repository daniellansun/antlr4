/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.TokenVocabParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.InMemoryJavaCompilerSupport;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STWriter;

import java.io.File;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end integration, security, concurrency, and zero-disk
 * {@code JavaCompiler} verification for {@link ToolFileSystem} wiring in
 * {@link Tool}, {@link TokenVocabParser}, {@link ErrorManager},
 * {@link BuildDependencyGenerator}, and {@link CodeGenerator}.
 */
public class TestToolVfsIntegrationAndConcurrency {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testMultiFileImportTokenVocabSplitFlatCstAtnDependAndXlogInMemory() throws Exception {
		MemoryToolFileSystem fs = MemoryToolFileSystem.builder()
			.workingDirectory("/ws")
			.build();
		fs.putText("/ws/lib/BaseLex.g4",
			"lexer grammar BaseLex;\n"
			+ "ID : [a-z]+ ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> skip ;\n");
		fs.putText("/ws/src/Sub.g4",
			"parser grammar Sub;\n"
			+ "atom : ID | INT ;\n");
		fs.putText("/ws/src/MainParser.g4",
			"parser grammar MainParser;\n"
			+ "options { tokenVocab = BaseLex; }\n"
			+ "import Sub;\n"
			+ "prog : atom+ EOF ;\n");

		// 1. Generate lexer first, then split-parser + flat-cst + visitor + -atn + -Xlog
		Tool tool = new Tool(new String[] {
			"-lib", "/ws/lib",
			"-o", "/ws/out",
			"-visitor",
			"-split-parser",
			"-flat-cst",
			"-atn",
			"-Xlog",
			"/ws/lib/BaseLex.g4",
			"/ws/src/MainParser.g4"
		}, fs);
		assertTrue(tool.hasFileSystem());
		assertSame(fs, tool.getFileSystem());
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		tool.processGrammarsOnCommandLine();
		assertEquals("Unexpected errors: " + eq.errors, 0, eq.errors.size());

		assertTrue(fs.isRegularFile("/ws/out/BaseLex.java"));
		assertTrue(fs.isRegularFile("/ws/out/BaseLex.tokens"));
		assertTrue(fs.isRegularFile("/ws/out/MainParser.java"));
		assertTrue(fs.isRegularFile("/ws/out/MainParserContexts.java"));
		assertTrue(fs.isRegularFile("/ws/out/MainParserDFA.java"));
		assertTrue(fs.isRegularFile("/ws/out/MainParserVisitor.java"));
		assertTrue(fs.isRegularFile("/ws/out/MainParser.prog.dot"));

		// -Xlog saved strictly inside virtual filesystem
		String logName = tool.saveLogFile();
		assertTrue(logName.startsWith("antlr-") && logName.endsWith(".log"));
		assertTrue(fs.isRegularFile("/ws/" + logName));

		// 2. BuildDependencyGenerator with virtual paths (no absolute-path doubling!)
		Grammar loaded = tool.loadGrammar("/ws/src/MainParser.g4");
		BuildDependencyGenerator depGen = new BuildDependencyGenerator(tool, loaded);
		List<File> deps = depGen.getDependenciesFileList();
		assertNotNull(deps);
		boolean sawTokens = false;
		boolean sawSub = false;
		for (File f : deps) {
			String p = f.getPath().replace('\\', '/');
			assertFalse("Absolute path must not be doubled: " + p, p.contains("//"));
			if (p.endsWith("/BaseLex.tokens")) {
				sawTokens = true;
			}
			if (p.equals("/ws/src/Sub.g4")) {
				sawSub = true;
			}
		}
		assertTrue("Expected BaseLex.tokens dependency", sawTokens);
		assertTrue("Expected /ws/src/Sub.g4 import dependency", sawSub);
		assertEquals("/ws/src/Sub.g4", depGen.groomQualifiedFileName("/ws/lib", "/ws/src/Sub.g4"));
		assertEquals("/ws/my\\ lib/Sub.g4", depGen.groomQualifiedFileName("/ws/my lib", "Sub.g4"));
		assertEquals("Sub.g4", depGen.groomQualifiedFileName(".", "Sub.g4"));
		List<File> generatedFiles = depGen.getGeneratedFileList();
		assertNotNull(generatedFiles);
		assertFalse(generatedFiles.isEmpty());
		assertEquals("/ws/out/MainParser.java", depGen.getOutputFile("MainParser.java").getPath().replace('\\', '/'));
		assertEquals("/abs/Custom.java", depGen.getOutputFile("/abs/Custom.java").getPath().replace('\\', '/'));
		String renderedDeps = depGen.getDependencies().render();
		assertTrue(renderedDeps.contains("MainParser.java"));
		assertTrue(renderedDeps.contains("BaseLex.tokens"));

		// Virtual BuildDependencyGenerator with spaces in output dir and relative "." fallback
		MemoryToolFileSystem depFs = MemoryToolFileSystem.create();
		depFs.createDirectories("/out dir");
		depFs.putText("/Simple.g4", "grammar Simple; s : 'a' ;");
		Tool spaceTool = new Tool(new String[] { "-o", "/out dir" }, depFs);
		Grammar simpleG = spaceTool.loadGrammar("/Simple.g4");
		BuildDependencyGenerator spaceDep = new BuildDependencyGenerator(spaceTool, simpleG);
		assertEquals(File.separator + "out\\ dir" + File.separator + "SimpleParser.java",
			spaceDep.getOutputFile("SimpleParser.java").getPath());
		Tool dotOutTool = new Tool(new String[0], depFs) {
			@Override
			public File getOutputDirectory(String fileNameWithPath) {
				return new File(".");
			}
		};
		BuildDependencyGenerator dotDep = new BuildDependencyGenerator(dotOutTool, simpleG);
		assertEquals("SimpleParser.java", dotDep.getOutputFile("SimpleParser.java").getPath());
		Tool dotSuffixTool = new Tool(new String[0], depFs) {
			@Override
			public File getOutputDirectory(String fileNameWithPath) {
				return new File("/sub/.");
			}
		};
		BuildDependencyGenerator dotSuffixDep = new BuildDependencyGenerator(dotSuffixTool, simpleG);
		assertEquals("/sub/SimpleParser.java",
			dotSuffixDep.getOutputFile("SimpleParser.java").getPath().replace('\\', '/'));

		// 3. Compile ALL generated Java files directly in RAM with strict -proc:none -Werror and execute
		List<String> javaSources = new ArrayList<String>();
		for (String path : fs.snapshotText().keySet()) {
			if (path.startsWith("/ws/out/") && path.endsWith(".java")) {
				javaSources.add(path);
			}
		}
		Map<String, String> sourceMap = new LinkedHashMap<String, String>();
		for (String path : javaSources) {
			String simple = fs.fileName(path);
			sourceMap.put(simple.substring(0, simple.length() - 5), fs.readText(path));
		}
		sourceMap.put("Driver",
			"import org.antlr.v4.runtime.*;\n"
			+ "public class Driver {\n"
			+ "    public static void main(String[] args) {\n"
			+ "        BaseLex lex = new BaseLex(CharStreams.fromString(args[0]));\n"
			+ "        MainParser p = new MainParser(new CommonTokenStream(lex));\n"
			+ "        System.out.print(p.prog().toStringTree(p));\n"
			+ "    }\n"
			+ "}\n");
		Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
		List<String> diags = new ArrayList<String>();
		boolean compiled = InMemoryJavaCompilerSupport.compileSources(
			sourceMap, classes,
			Arrays.asList("-g", "-proc:none", "-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror"),
			diags);
		assertTrue("Strict in-memory javac failed: " + diags, compiled);

		ClassLoader loader = InMemoryJavaCompilerSupport.newClassLoader(classes, getClass().getClassLoader());
		InMemoryJavaCompilerSupport.CapturedOutput run =
			InMemoryJavaCompilerSupport.runMainCaptured(loader, "Driver", new String[] { "abc 123" });
		assertEquals("(prog (atom abc) (atom 123) <EOF>)", run.stdout);
		assertEquals("", run.stderr);
	}

	@Test
	public void testIdeOverlayPerfLintDryRunAndInterpreterZeroDiskWrites() throws Exception {
		Path workspace = tmp.newFolder("ide-workspace").toPath();
		Path savedGrammar = workspace.resolve("Saved.g4");
		Files.write(savedGrammar,
			"grammar Saved;\nexpr : ID ;\nID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n"
				.getBytes(StandardCharsets.UTF_8));
		long mtimeBefore = Files.getLastModifiedTime(savedGrammar).toMillis();

		try (NioToolFileSystem lower = NioToolFileSystem.chrootedReadOnly(workspace)) {
			MemoryToolFileSystem dirty = MemoryToolFileSystem.create();
			// Unsaved IDE buffer shadows Saved.g4 and introduces right-recursive PL102 + unused-fragment PL303 advisories
			dirty.putText("/Saved.g4",
				"grammar Saved;\n"
				+ "expr : expr '+' expr | ID ;\n"
				+ "rlist : ID rlist | ID ;\n"
				+ "ID : [a-z]+ ;\n"
				+ "fragment UNUSED_FRAG : 'z' ;\n"
				+ "WS : [ \\t\\r\\n]+ -> skip ;\n");
			try (OverlayToolFileSystem overlay = new OverlayToolFileSystem(dirty, lower)) {
				Tool tool = new Tool(new String[] { "-perf-lint", "/Saved.g4" }, overlay);
				final List<String> infos = new ArrayList<String>();
				tool.addListener(new ANTLRToolListener() {
					@Override public void info(String msg) { infos.add(msg); }
					@Override public void error(ANTLRMessage msg) { fail("Unexpected error: " + msg); }
					@Override public void warning(ANTLRMessage msg) { }
				});
				Grammar g = tool.loadGrammar("/Saved.g4");
				assertNotNull(g);
				boolean sawPl102 = false;
				boolean sawPl303 = false;
				for (String info : infos) {
					if (info.contains("PL102")) {
						sawPl102 = true;
					}
					if (info.contains("PL303")) {
						sawPl303 = true;
					}
				}
				assertTrue("Expected PL102 advisory in unsaved overlay, got: " + infos, sawPl102);
				assertTrue("Expected PL303 advisory in unsaved overlay, got: " + infos, sawPl303);
				// Zero disk mutations on workspace & zero generated files in dirty upper layer
				assertEquals(mtimeBefore, Files.getLastModifiedTime(savedGrammar).toMillis());
				assertEquals(Collections.singleton("/Saved.g4"), dirty.snapshotText().keySet());

				// Live parse-tree preview via GrammarParserInterpreter
				LexerGrammar lg = g.getImplicitLexer();
				org.antlr.v4.runtime.LexerInterpreter lexInterp =
					lg.createLexerInterpreter(CharStreams.fromString("a + b"));
				GrammarParserInterpreter parserInterp =
					g.createGrammarParserInterpreter(new CommonTokenStream(lexInterp));
				ParseTree tree = parserInterp.parse(g.getRule("expr").index);
				assertEquals("(expr:1 (expr:1 a) + (expr:1 b))", tree.toStringTree(parserInterp));
			}
		}
	}

	@Test
	public void testJarBundledZipFsWithOverlayAndZeroUnpacking() throws Exception {
		Path jarPath = tmp.newFolder("jar-dir").toPath().resolve("common-grammars.jar");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarPath))) {
			zos.putNextEntry(new ZipEntry("grammars/CommonLex.g4"));
			zos.write("lexer grammar CommonLex; NUM : [0-9]+ ; WS : [ ]+ -> skip ;".getBytes(StandardCharsets.UTF_8));
			zos.closeEntry();
		}

		try (NioToolFileSystem zipLower = NioToolFileSystem.openZipArchive(jarPath)) {
			MemoryToolFileSystem upper = MemoryToolFileSystem.create();
			upper.putText("/app/Calc.g4",
				"parser grammar Calc;\n"
				+ "options { tokenVocab = CommonLex; }\n"
				+ "s : NUM+ EOF ;\n");
			try (OverlayToolFileSystem overlay = new OverlayToolFileSystem(upper, zipLower)) {
				Tool tool = new Tool(new String[] {
					"-lib", "/grammars",
					"-o", "/out",
					"/grammars/CommonLex.g4",
					"/app/Calc.g4"
				}, overlay);
				ErrorQueue eq = new ErrorQueue(tool);
				tool.addListener(eq);
				tool.processGrammarsOnCommandLine();
				assertEquals("Unexpected errors: " + eq.errors, 0, eq.errors.size());
				assertTrue(upper.isRegularFile("/out/CommonLex.java"));
				assertTrue(upper.isRegularFile("/out/Calc.java"));
			}
		}
	}

	@Test
	public void testEdgeCasesBc1Bc2Bc4Bc5TraversalErrorManagerAndSubclasses() throws Exception {
		// BC-1: -o / and -lib / preserve root "/"
		MemoryToolFileSystem rootFs = MemoryToolFileSystem.create();
		Tool rootTool = new Tool(new String[] { "-o", "/", "-lib", "/" }, rootFs);
		assertEquals("/", rootTool.outputDirectory);
		assertEquals("/", rootTool.libDirectory);
		assertEquals(0, rootTool.getNumErrors());

		// ToolIoSupport validation error paths: OUTPUT_DIR_IS_FILE & DIR_NOT_FOUND
		rootFs.putText("/notADir", "file");
		Tool badDirsTool = new Tool(new String[] { "-o", "/notADir", "-lib", "/missingLib" }, rootFs);
		assertEquals(".", badDirsTool.outputDirectory);
		assertEquals(".", badDirsTool.libDirectory);
		assertTrue(badDirsTool.getNumErrors() >= 2);

		// ToolIoSupport: parseGrammar with inputDirectory, missing file (CANNOT_OPEN_FILE), and > 8 KiB chunk read
		StringBuilder bigGrammar = new StringBuilder(10000);
		bigGrammar.append("grammar BigG;\ns : ID EOF ;\n// ");
		for (int i = 0; i < 9000; i++) {
			bigGrammar.append('x');
		}
		bigGrammar.append("\nID : [a-z]+ ;\n");
		rootFs.putText("/in/BigG.g4", bigGrammar.toString());
		rootFs.putText("/in/Imp.g4", "parser grammar Imp; atom : ID ;");
		rootFs.putText("/in/HasMissingImport.g4", "grammar HasMissingImport; import DoesNotExist; s : 'a' ;");
		Tool ioTool = new Tool(new String[] { "-o", "/out" }, rootFs);
		ioTool.inputDirectory = new File("/in");
		ErrorQueue ioEq = new ErrorQueue(ioTool);
		ioTool.addListener(ioEq);
		assertNotNull(ioTool.parseGrammar("BigG.g4"));
		assertNull(ioTool.parseGrammar("Missing.g4"));
		assertTrue(hasError(ioEq, ErrorType.CANNOT_OPEN_FILE));
		assertNotNull(ioTool.getImportedGrammarFile(new Grammar(ioTool, ioTool.parseGrammar("BigG.g4")), "Imp.g4"));
		assertNull(ioTool.getImportedGrammarFile(new Grammar(ioTool, ioTool.parseGrammar("BigG.g4")), "NoSuch.g4"));
		// Missing import reports CANNOT_FIND_IMPORTED_GRAMMAR
		ErrorQueue missImpEq = new ErrorQueue(ioTool);
		ioTool.removeListeners();
		ioTool.addListener(missImpEq);
		ioTool.loadGrammar("/in/HasMissingImport.g4");
		assertTrue(hasError(missImpEq, ErrorType.CANNOT_FIND_IMPORTED_GRAMMAR));

		// ToolIoSupport: outputDirectory == null returns StringWriter; getOutputDirectory variations
		Tool nullOutTool = new Tool(new String[0], rootFs);
		nullOutTool.outputDirectory = null;
		Grammar dummy = new Grammar("grammar Keep; a : 'a' ;");
		try (Writer sw = nullOutTool.getOutputFileWriter(dummy, "NullOut.java")) {
			sw.write("ok");
		}
		assertEquals("sub", new Tool(new String[0], rootFs).getOutputDirectory("sub/T.g4").getPath());
		assertEquals("/out/sub", new Tool(new String[] { "-o", "/out" }, rootFs).getOutputDirectory("sub/T.g4").getPath().replace('\\', '/'));
		assertEquals("/out", new Tool(new String[] { "-o", "/out" }, rootFs).getOutputDirectory("\\dir\\T.g4").getPath().replace('\\', '/'));
		assertEquals("/out", new Tool(new String[] { "-o", "/out" }, rootFs).getOutputDirectory("~/T.g4").getPath().replace('\\', '/'));

		// BC-2: Invalid -encoding MUST NOT create/truncate file on host disk OR commit ghost file on VFS
		File hostOutDir = tmp.newFolder("bc2-host");
		File existingHostFile = new File(hostOutDir, "Keep.java");
		Files.write(existingHostFile.toPath(), "ORIGINAL".getBytes(StandardCharsets.UTF_8));
		Tool hostBadEnc = new Tool(new String[] { "-o", hostOutDir.getAbsolutePath(), "-encoding", "NO-SUCH-ENC-7" });
		try {
			hostBadEnc.getOutputFileWriter(dummy, "Keep.java");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertEquals("ORIGINAL", new String(Files.readAllBytes(existingHostFile.toPath()), StandardCharsets.UTF_8));
		}

		rootFs.putText("/Keep.java", "VFS-ORIGINAL");
		Tool vfsBadEnc = new Tool(new String[] { "-o", "/", "-encoding", "NO-SUCH-ENC-7" }, rootFs);
		try {
			vfsBadEnc.getOutputFileWriter(dummy, "Keep.java");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertEquals("VFS-ORIGINAL", rootFs.readText("/Keep.java"));
		}

		// T7 / BC-4: Mid-render ST4 exception in CodeGenerator.write MUST NOT open or truncate output
		final boolean[] writerOpened = { false };
		Tool guardTool = new Tool(new String[] { "-o", "/" }, rootFs) {
			@Override
			public Writer getOutputFileWriter(Grammar g, String fileName) throws IOException {
				writerOpened[0] = true;
				return super.getOutputFileWriter(g, fileName);
			}
		};
		ErrorQueue cgEq = new ErrorQueue(guardTool);
		guardTool.addListener(cgEq);
		Grammar cgG = new Grammar(guardTool, guardTool.parseGrammarFromString("grammar T; a : 'a' ;"));
		CodeGenerator cg = new CodeGenerator(guardTool, cgG, "Java");
		ST failingTemplate = new ST("ok") {
			@Override
			public int write(STWriter out) throws IOException {
				out.write("PARTIAL");
				throw new IOException("mid-render boom");
			}
		};
		cg.write(failingTemplate, "NeverCreated.java");
		assertFalse("getOutputFileWriter must not be called when ST4 render fails", writerOpened[0]);
		assertFalse(rootFs.exists("/NeverCreated.java"));
		assertEquals(1, cgEq.errors.size());

		// TokenVocabParser traversal attack (fail-closed -> ERROR_READING_TOKENS_FILE), BC-5 DirVocab,
		// public getImportedVocabFile(), step-3 parent-dir fallback, and subclass override
		MemoryToolFileSystem secFs = MemoryToolFileSystem.create();
		secFs.createDirectories("/lib/DirVocab.tokens");
		secFs.putText("/src/LocalVocab.tokens", "TOK=1\n");
		secFs.putText("/src/Trav.g4",
			"parser grammar Trav; options { tokenVocab = '../../../etc/passwd'; } a : 'a' ;");
		secFs.putText("/src/DirV.g4",
			"parser grammar DirV; options { tokenVocab = DirVocab; } a : 'a' ;");
		secFs.putText("/src/LocalV.g4",
			"parser grammar LocalV; options { tokenVocab = LocalVocab; } a : TOK ;");
		Tool secTool = new Tool(new String[] { "-lib", "/lib", "-o", "/out" }, secFs);
		ErrorQueue secEq = new ErrorQueue(secTool);
		secTool.addListener(secEq);

		Grammar travG = new Grammar(secTool, secTool.parseGrammar("/src/Trav.g4"));
		travG.fileName = "/src/Trav.g4";
		assertTrue(new TokenVocabParser(travG).load().isEmpty());
		assertTrue("Expected ERROR_READING_TOKENS_FILE for traversal",
			hasError(secEq, ErrorType.ERROR_READING_TOKENS_FILE));

		ErrorQueue dirEq = new ErrorQueue(secTool);
		secTool.removeListeners();
		secTool.addListener(dirEq);
		Grammar dirG = new Grammar(secTool, secTool.parseGrammar("/src/DirV.g4"));
		dirG.fileName = "/src/DirV.g4";
		assertTrue(new TokenVocabParser(dirG).load().isEmpty());
		assertTrue("Expected ERROR_READING_TOKENS_FILE for directory vocab in VFS (BC-5)",
			hasError(dirEq, ErrorType.ERROR_READING_TOKENS_FILE));

		// Step-3 parent-dir vocab lookup + public getImportedVocabFile() + subclass override
		Grammar localG = new Grammar(secTool, secTool.parseGrammar("/src/LocalV.g4"));
		localG.fileName = "/src/LocalV.g4";
		TokenVocabParser localVp = new TokenVocabParser(localG);
		assertEquals("/src/LocalVocab.tokens", localVp.getImportedVocabFile().getPath().replace('\\', '/'));
		assertEquals(Integer.valueOf(1), localVp.load().get("TOK"));
		TokenVocabParser customVp = new TokenVocabParser(localG) {
			@Override
			public File getImportedVocabFile() {
				return new File("/src/LocalVocab.tokens");
			}
		};
		assertEquals(Integer.valueOf(1), customVp.load().get("TOK"));

		// T3: ErrorManager "antlr" format shortens existing virtual path & ignores malformed path safely
		secFs.putText("/src/Err.g4", "grammar WrongName; a : 'a' ;");
		secTool.errMgr.setFormat("antlr");
		String renderedExist = secTool.errMgr.getMessageTemplate(
			new GrammarSemanticsMessage(ErrorType.FILE_AND_GRAMMAR_NAME_DIFFER, "/src/Err.g4", null, "WrongName", "Err.g4")).render();
		assertTrue("Expected shortened leaf filename in antlr format: " + renderedExist,
			renderedExist.contains("Err.g4") && !renderedExist.contains("/src/Err.g4"));
		String renderedBad = secTool.errMgr.getMessageTemplate(
			new GrammarSemanticsMessage(ErrorType.FILE_AND_GRAMMAR_NAME_DIFFER, "../bad\u0000path", null, "A", "B")).render();
		assertTrue(renderedBad.contains("../bad\u0000path"));

		// T5: Subclass override hooks (getOutputDirectory + getImportedGrammarFile) + setFileSystem(null) reversion
		secFs.putText("/customLib/HookImp.g4", "parser grammar HookImp; atom : 'x' ;");
		secFs.putText("/lib/LibImp.g4", "parser grammar LibImp; atom : 'y' ;");
		secFs.putText("/lib/BrokenImp.g4", "parser grammar BrokenImp; broken : ;;; ;");
		secFs.putText("/src/UseHook.g4", "grammar UseHook; import HookImp; s : atom ;");
		secFs.putText("/src/UseLibImp.g4", "grammar UseLibImp; import LibImp; s : atom ;");
		secFs.putText("/src/UseBrokenImp.g4", "grammar UseBrokenImp; import BrokenImp; s : 'a' ;");
		Tool libProbeTool = new Tool(new String[] { "-lib", "/lib", "-o", "/out", "-Xexact-output-dir" }, secFs);
		assertEquals("/out", libProbeTool.getOutputDirectory("sub/UseLibImp.g4").getPath().replace('\\', '/'));
		assertNotNull(libProbeTool.loadGrammar("/src/UseLibImp.g4"));
		assertEquals(0, libProbeTool.getNumErrors());
		// Delegate grammar with syntax error returns null cleanly
		ErrorQueue brokenEq = new ErrorQueue(libProbeTool);
		libProbeTool.addListener(brokenEq);
		libProbeTool.loadGrammar("/src/UseBrokenImp.g4");
		assertFalse(brokenEq.errors.isEmpty());

		Tool subTool = new Tool(new String[] { "-o", "/out" }, secFs) {
			@Override
			public File getOutputDirectory(String fileNameWithPath) {
				return "nullDir".equals(fileNameWithPath) ? null : new File("/customOut");
			}

			@Override
			public File getImportedGrammarFile(Grammar g, String fileName) {
				return "HookImp.g4".equals(fileName) ? new File("/customLib/HookImp.g4") : null;
			}
		};
		Grammar hookedG = subTool.loadGrammar("/src/UseHook.g4");
		assertNotNull(hookedG);
		assertEquals(0, subTool.getNumErrors());
		// Subclass returning null from getImportedGrammarFile for all extensions reports missing import
		secFs.putText("/src/UseAbsentHook.g4", "grammar UseAbsentHook; import NeverFound; s : 'a' ;");
		ErrorQueue absentHookEq = new ErrorQueue(subTool);
		subTool.addListener(absentHookEq);
		subTool.loadGrammar("/src/UseAbsentHook.g4");
		assertTrue(hasError(absentHookEq, ErrorType.CANNOT_FIND_IMPORTED_GRAMMAR));
		// Subclass returning null from getOutputDirectory falls back to "."
		Grammar nullDirG = new Grammar(subTool, subTool.parseGrammarFromString("grammar ND; a : 'a' ;"));
		nullDirG.fileName = "nullDir";
		try (Writer w = subTool.getOutputFileWriter(nullDirG, "DotFallback.java")) {
			w.write("class DotFallback {}");
		}
		assertEquals("class DotFallback {}", secFs.readText("/DotFallback.java"));
		try (Writer w = subTool.getOutputFileWriter(dirG, "Hooked.java")) {
			w.write("class Hooked {}");
		}
		assertEquals("class Hooked {}", secFs.readText("/customOut/Hooked.java"));
		subTool.setFileSystem(null);
		assertFalse(subTool.hasFileSystem());
		assertNull(subTool.getFileSystem());
	}

	@Test
	public void testOptInBaseTestInMemoryPipeline() throws Exception {
		InMemoryBaseTestHarness harness = new InMemoryBaseTestHarness();
		harness.setUp();
		try {
			String out = harness.runSampleParser();
			assertEquals("ok:42\n", out);
			assertFalse("In-memory BaseTest pipeline should not materialize temp dir",
				new File(harness.tmpdir).exists());
		}
		finally {
			harness.cleanup();
		}
	}

	@Test
	public void testConcurrentToolExecutionAndOverlayRaces() throws Exception {
		final String grammarSrc =
			"grammar Conc;\n"
			+ "prog : item+ EOF ;\n"
			+ "item : ID '=' INT ';' ;\n"
			+ "ID : [a-zA-Z_][a-zA-Z_0-9]* ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> skip ;\n";

		Path jarPath = tmp.newFolder("conc-jar").toPath().resolve("shared.jar");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarPath))) {
			zos.putNextEntry(new ZipEntry("src/Conc.g4"));
			zos.write(grammarSrc.getBytes(StandardCharsets.UTF_8));
			zos.closeEntry();
		}

		// Reference SHA-256
		final String expectedSha = compileGrammarAndHash(grammarSrc);

		final int threads = 8;
		final int iters = 25;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		final CountDownLatch ready = new CountDownLatch(threads);
		final CountDownLatch start = new CountDownLatch(1);
		List<Future<Void>> futures = new ArrayList<Future<Void>>(threads);

		try (final NioToolFileSystem sharedZip = NioToolFileSystem.openZipArchive(jarPath)) {
			for (int t = 0; t < threads; t++) {
				final int tid = t;
				futures.add(pool.submit(() -> {
					ready.countDown();
					assertTrue("Start latch timed out", start.await(15, TimeUnit.SECONDS));
					for (int i = 0; i < iters; i++) {
						MemoryToolFileSystem upper = MemoryToolFileSystem.create();
						try (OverlayToolFileSystem ov = new OverlayToolFileSystem(upper, sharedZip)) {
							Tool tool = new Tool(new String[] { "-o", "/out", "-atn", "/src/Conc.g4" }, ov);
							ErrorQueue eq = new ErrorQueue(tool);
							tool.addListener(eq);
							tool.processGrammarsOnCommandLine();
							assertEquals("Thread " + tid + " iter " + i + " errors: " + eq.errors, 0, eq.errors.size());
							String sha = sha256(upper.readText("/out/ConcParser.java") + upper.readText("/out/ConcLexer.java"));
							assertEquals(expectedSha, sha);
						}
					}
					return null;
				}));
			}
			assertTrue("Ready latch timed out", ready.await(15, TimeUnit.SECONDS));
			start.countDown();
			for (Future<Void> f : futures) {
				f.get(90, TimeUnit.SECONDS);
			}
		}
		finally {
			start.countDown();
			pool.shutdown();
			assertTrue("Executor did not terminate", pool.awaitTermination(30, TimeUnit.SECONDS));
		}

		// Concurrent copy-up vs file & parent-directory delete race on shared OverlayToolFileSystem
		MemoryToolFileSystem baseLower = MemoryToolFileSystem.create();
		baseLower.putText("/dir/seed.txt", "seed");
		baseLower.createDirectories("/racedir");
		MemoryToolFileSystem lowerRo = baseLower.asReadOnlySnapshot();
		MemoryToolFileSystem raceUpper = MemoryToolFileSystem.create();
		try (final OverlayToolFileSystem sharedOv = new OverlayToolFileSystem(raceUpper, lowerRo)) {
			ExecutorService racePool = Executors.newFixedThreadPool(4);
			final CountDownLatch raceReady = new CountDownLatch(4);
			final CountDownLatch raceStart = new CountDownLatch(1);
			List<Future<Void>> raceFutures = new ArrayList<Future<Void>>(4);
			try {
				for (int t = 0; t < 4; t++) {
					final int tid = t;
					raceFutures.add(racePool.submit(() -> {
						raceReady.countDown();
						assertTrue(raceStart.await(10, TimeUnit.SECONDS));
						for (int i = 0; i < 40; i++) {
							try {
								if (tid == 0 || tid == 2) {
									sharedOv.createDirectories("/dir");
									try (Writer w = sharedOv.openWriter("/dir/f" + tid + ".txt", "UTF-8")) {
										w.write("v" + i);
									}
									sharedOv.createDirectories("/racedir");
									try (Writer w = sharedOv.openWriter("/racedir/c.txt", "UTF-8")) {
										w.write("r" + i);
									}
								}
								else if (tid == 1) {
									sharedOv.list("/dir");
									if (sharedOv.exists("/dir/f0.txt")) {
										sharedOv.delete("/dir/f0.txt");
									}
								}
								else {
									if (sharedOv.exists("/racedir/c.txt")) {
										sharedOv.delete("/racedir/c.txt");
									}
									if (sharedOv.isDirectory("/racedir")) {
										sharedOv.delete("/racedir");
									}
								}
							}
							catch (IOException expectedUnderRace) {
								// Expected concurrent ENOENT / ENOTEMPTY / parent-deleted contention.
							}
						}
						return null;
					}));
				}
				assertTrue(raceReady.await(10, TimeUnit.SECONDS));
				raceStart.countDown();
				for (Future<Void> f : raceFutures) {
					f.get(30, TimeUnit.SECONDS);
				}
			}
			finally {
				raceStart.countDown();
				racePool.shutdown();
				assertTrue(racePool.awaitTermination(30, TimeUnit.SECONDS));
			}

			// Strong post-race invariants: lower untouched, /dir/seed.txt intact, merged view consistent with upper
			assertEquals("seed", lowerRo.readText("/dir/seed.txt"));
			assertFalse(lowerRo.exists("/dir/f0.txt"));
			assertTrue(sharedOv.isDirectory("/dir"));
			assertTrue(sharedOv.exists("/dir/seed.txt"));
			assertTrue(sharedOv.list("/dir").contains("/dir/seed.txt"));
			if (sharedOv.exists("/dir/f2.txt")) {
				assertEquals("v39", raceUpper.readText("/dir/f2.txt"));
			}
		}
	}

	private static String compileGrammarAndHash(String grammarSrc) throws Exception {
		MemoryToolFileSystem fs = MemoryToolFileSystem.create();
		fs.putText("/src/Conc.g4", grammarSrc);
		Tool tool = new Tool(new String[] { "-o", "/out", "/src/Conc.g4" }, fs);
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		tool.processGrammarsOnCommandLine();
		assertEquals(0, eq.errors.size());
		return sha256(fs.readText("/out/ConcParser.java") + fs.readText("/out/ConcLexer.java"));
	}

	private static String sha256(String text) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
		StringBuilder sb = new StringBuilder(digest.length * 2);
		for (byte b : digest) {
			sb.append(String.format("%02x", b & 0xFF));
		}
		return sb.toString();
	}

	private static boolean hasError(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage m : eq.errors) {
			if (m.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}

	/** Minimal opt-in subclass verifying BaseTest.useInMemoryPipeline(). */
	private static final class InMemoryBaseTestHarness extends BaseTest {
		@Override
		protected boolean testInSameProcess() {
			return true;
		}

		@Override
		protected boolean useInMemoryPipeline() {
			return true;
		}

		String runSampleParser() {
			String grammar =
				"grammar Mini;\n"
				+ "s : INT { System.out.println(\"ok:\" + $INT.text); } EOF ;\n"
				+ "INT : [0-9]+ ;\n";
			return execParser("Mini.g4", grammar, "MiniParser", "MiniLexer", "s", "42", false);
		}

		void cleanup() {
			eraseTempDir();
		}
	}
}
