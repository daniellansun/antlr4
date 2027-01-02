/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.antlr.mojo.antlr4.MojoTestSupport.CapturingLog;
import org.antlr.mojo.antlr4.MojoTestSupport.RecordingBuildContext;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.takari.maven.testing.TestMavenRuntime.newParameter;
import static org.antlr.mojo.antlr4.MojoTestSupport.configuredMojo;
import static org.antlr.mojo.antlr4.MojoTestSupport.containsPath;
import static org.antlr.mojo.antlr4.MojoTestSupport.containsText;
import static org.antlr.mojo.antlr4.MojoTestSupport.invoke;
import static org.antlr.mojo.antlr4.MojoTestSupport.invokeStatic;
import static org.antlr.mojo.antlr4.MojoTestSupport.setField;
import static org.antlr.mojo.antlr4.MojoTestSupport.withFileSuffix;
import static org.antlr.mojo.antlr4.MojoTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Core integration and unit tests for {@link Antlr4Mojo}, {@code CustomTool},
 * and {@link Antlr4ErrorLog}: standard/custom import layouts, dependency
 * removal, configuration/encoding/argument assembly, error handling, and
 * fail-fast unreadable source and symlink-loop handling.
 */
public class Antlr4MojoTest {

	private static final Class<?>[] CREATE_TOOL_3 = {List.class, GrammarDependencies.class, Log.class};
	private static final Class<?>[] CREATE_TOOL_4 = {List.class, GrammarDependencies.class, Map.class, Log.class};

	@Rule public final TestResources resources = new TestResources();
	@Rule public final TestMavenRuntime maven = new TestMavenRuntime();
	@Rule public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void importTokens() throws Throwable {
		File baseDir = resources.getBasedir("importTokens");
		final File genParser = new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java");
		final MavenProject project = maven.readMavenProject(baseDir);
		final MavenSession session = maven.newMavenSession(project);
		final MojoExecution exec = maven.newMojoExecution("antlr4");

		assertFalse(genParser.exists());
		maven.executeMojo(session, project, exec);
		assertTrue(genParser.isFile());

		final byte[] sum = MojoUtils.checksum(genParser);
		maven.executeMojo(session, project, exec);
		assertTrue(Arrays.equals(sum, MojoUtils.checksum(genParser)));

		withFileSuffix(new File(baseDir, "src/main/antlr4/imports/SimpleLexer.tokens"), "DOT=4", () -> {
			maven.executeMojo(session, project, exec);
			assertFalse(Arrays.equals(sum, MojoUtils.checksum(genParser)));
		});
	}

	@Test
	public void importsCustomLayout() throws Throwable {
		File baseDir = resources.getBasedir("importsCustom");
		File antlrDir = new File(baseDir, "src/main/antlr4"), genDir = new File(baseDir, "src/main/java/foo");
		File[] outputs = {new File(genDir, "TestLexer.java"), new File(genDir, "TestParser.java"), new File(genDir, "HelloParser.java")};
		verifyImportLayout(baseDir, outputs, maven.newMojoExecution("antlr4",
			newParameter("outputDirectory", "src/main/java/foo"), domList("arguments", "argument", "-package", "foo")),
			new Object[][]{
				{new File(antlrDir, "imports/TestBaseLexer.g4"), "DOT: '.' ;", new boolean[]{true, true, false}, false, false},
				{new File(antlrDir, "TestLexer.g4"), "fragment DOT : '.';", new boolean[]{true, true, false}, false, false},
				{new File(antlrDir, "TestParser.g4"), " t : WS* ;", new boolean[]{false, true, false}, false, true}
			});
	}

	@Test
	public void importsStandardLayout() throws Throwable {
		File baseDir = resources.getBasedir("importsStandard");
		File antlrDir = new File(baseDir, "src/main/antlr4"), genDir = new File(baseDir, "target/generated-sources/antlr4/test");
		File[] outputs = {new File(genDir, "TestLexer.java"), new File(genDir, "TestParser.java"), new File(genDir, "HelloParser.java")};
		verifyImportLayout(baseDir, outputs, maven.newMojoExecution("antlr4"),
			new Object[][]{
				{new File(antlrDir, "imports/TestBaseLexer.g4"), "DOT: '.' ;", new boolean[]{true, true, false}, true, false},
				{new File(antlrDir, "imports/TestBaseLexer2.g4"), "BANG: '!' ;", new boolean[]{true, true, false}, true, false},
				{new File(antlrDir, "test/TestLexer.g4"), "FOO: 'foo' ;", new boolean[]{true, true, false}, true, false},
				{new File(antlrDir, "test/TestParser.g4"), " t : WS* ;", new boolean[]{false, true, false}, true, false}
			});
	}

	@Test
	public void processWhenDependencyRemoved() throws Throwable {
		File baseDir = resources.getBasedir("dependencyRemoved");
		final File baseGrammar = new File(baseDir, "src/main/antlr4/imports/HelloBase.g4");
		final MavenProject project = maven.readMavenProject(baseDir);
		final MavenSession session = maven.newMavenSession(project);
		final MojoExecution exec = maven.newMojoExecution("antlr4");

		maven.executeMojo(session, project, exec);
		withFileSuffix(baseGrammar, "\n", () -> {
			assertTrue(baseGrammar.delete());
			Throwable t = assertThrows(MojoExecutionException.class, () -> maven.executeMojo(session, project, exec));
			assertEquals("ANTLR 4 caught 1 build errors.", t.getMessage());
		});
	}

	@Test
	public void testSourceDirsTestRootsIncludesExcludesAndDebugLogging() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		maven.executeMojo(session, project, maven.newMojoExecution("antlr4",
			newParameter("sourceDirectory", new File(baseDir, "does-not-exist").getAbsolutePath())));
		File generated = new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java");
		assertFalse(generated.exists());

		maven.executeMojo(session, project, maven.newMojoExecution("antlr4",
			newParameter("generateTestSources", "true"), newParameter("inputEncoding", "UTF-8"),
			newParameter("outputEncoding", "UTF-8"), domList("arguments", "argument", "-listener")));
		assertTrue(generated.isFile());
		assertTrue("Expected test compile source root containing generated-sources/antlr4, got: "
			+ project.getTestCompileSourceRoots(),
			containsPath(project.getTestCompileSourceRoots(), "generated-sources/antlr4"));
		assertTrue(containsPath(
			Collections.singletonList("D:\\a\\antlr4\\target\\generated-sources\\antlr4"),
			"generated-sources/antlr4"));

		Antlr4Mojo mojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4",
			domList("includes", "include", "**/*.g4"), domList("excludes", "exclude", "**/Skip.g4")));
		CapturingLog log = new CapturingLog();
		mojo.setLog(log);
		mojo.execute();
		assertTrue(containsText(log.debugs, "ANTLR: Include:") && containsText(log.debugs, "ANTLR: Exclude:"));

		Antlr4Mojo fresh = new Antlr4Mojo();
		assertEquals(Collections.singleton("**/*.g4"), fresh.getIncludesPatterns());
		setField(fresh, "includes", new LinkedHashSet<String>());
		assertEquals(Collections.singleton("**/*.g4"), fresh.getIncludesPatterns());
		Set<String> custom = new LinkedHashSet<String>(Collections.singleton("**/*.g"));
		setField(fresh, "includes", custom);
		assertEquals(custom, fresh.getIncludesPatterns());
	}

	@Test
	public void testAccessorsArgumentsFingerprintPackageNameAndEncoding() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		File src = new File("src/main/antlr4");
		setField(mojo, "sourceDirectory", src);
		assertEquals(src, mojo.getSourceDirectory());
		assertTrue(Modifier.isPrivate(MojoUtils.class.getDeclaredConstructor().getModifiers()));
		assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", MojoUtils.sha256Hex("abc"));

		setField(mojo, "libDirectory", new File("/no/such/antlr/imports"));
		@SuppressWarnings("unchecked")
		Set<File> imports = (Set<File>) invoke(mojo, "getImportFiles", new Class<?>[0]);
		assertTrue(imports.isEmpty());

		assertEquals("org.example", invokeStatic(Antlr4Mojo.class, "getPackageName", new Class<?>[]{String.class}, "org/example"));
		assertEquals("org.example", invokeStatic(Antlr4Mojo.class, "getPackageName", new Class<?>[]{String.class}, "org\\example\\"));
		assertEquals("org.example", invokeStatic(Antlr4Mojo.class, "getPackageName", new Class<?>[]{String.class}, "/org//example/"));
		InvocationTargetException ite = assertThrows(InvocationTargetException.class,
			() -> invokeStatic(Antlr4Mojo.class, "getPackageName", new Class<?>[]{String.class}, "org/../example"));
		assertTrue(ite.getCause() instanceof UnsupportedOperationException && ite.getCause().getMessage().contains(".."));
		assertEquals(Charset.defaultCharset().name(),
			invoke(mojo, "validateEncoding", new Class<?>[]{String.class}, new Object[]{null}));
		assertEquals("UTF-8", invoke(mojo, "validateEncoding", new Class<?>[]{String.class}, " UTF-8 "));

		setField(mojo, "outputDirectory", null);
		setField(mojo, "libDirectory", tmp.newFile("lib-file"));
		setField(mojo, "inputEncoding", "");
		setField(mojo, "outputEncoding", null);
		setField(mojo, "arguments", null);
		setField(mojo, "options", null);
		assertFalse(cmdArgs(mojo).contains("-o") || cmdArgs(mojo).contains("-lib") || cmdArgs(mojo).contains("-encoding"));
		assertEquals(64, fingerprint(mojo).length());

		setField(mojo, "libDirectory", null);
		setField(mojo, "inputEncoding", null);
		setField(mojo, "arguments", Collections.<String>emptyList());
		setField(mojo, "options", Collections.<String, String>emptyMap());
		assertFalse(cmdArgs(mojo).contains("-lib") || cmdArgs(mojo).contains("-encoding"));
		String fpEmpty = fingerprint(mojo);
		assertEquals(64, fpEmpty.length());

		File outDir = tmp.newFolder("out");
		File libDir = tmp.newFolder("lib");
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "libDirectory", libDir);
		setField(mojo, "inputEncoding", "UTF-8");
		setField(mojo, "outputEncoding", "UTF-8");
		setField(mojo, "atn", true);
		setField(mojo, "listener", true);
		setField(mojo, "visitor", true);
		setField(mojo, "treatWarningsAsErrors", true);
		setField(mojo, "forceATN", true);
		setField(mojo, "exactOutputDir", true);
		setField(mojo, "messageFormat", " gnu ");
		setField(mojo, "longMessages", true);
		setField(mojo, "splitParser", true);
		setField(mojo, "arguments", new ArrayList<String>(Collections.singletonList("-Xlog")));
		Map<String, String> opts = new LinkedHashMap<String, String>();
		opts.put("superClass", "MyParser");
		opts.put("language", "Java");
		setField(mojo, "options", opts);
		assertEquals(Arrays.asList(
			"-o", outDir.getAbsolutePath(),
			"-lib", libDir.getAbsolutePath(),
			"-encoding", "UTF-8",
			"-atn", "-listener", "-visitor", "-Werror", "-Xforce-atn", "-Xexact-output-dir",
			"-message-format", "gnu", "-long-messages", "-split-parser",
			"-DsuperClass=MyParser", "-Dlanguage=Java", "-Xlog"), cmdArgs(mojo));
		String expectedFp = MojoUtils.sha256Hex(
			"version=" + Tool.VERSION + "\n"
			+ "atn=true\nlistener=true\nvisitor=true\ntreatWarningsAsErrors=true\n"
			+ "forceATN=true\nexactOutputDir=true\nmessageFormat=gnu\nlongMessages=true\n"
			+ "splitParser=true\ninputEncoding=UTF-8\noutputEncoding=UTF-8\n"
			+ "outputDir=" + MojoUtils.normalizedPathString(outDir) + "\n"
			+ "libDir=" + MojoUtils.normalizedPathString(libDir) + "\n"
			+ "opt:language=Java\nopt:superClass=MyParser\narg:-Xlog\n");
		String fpFull = fingerprint(mojo);
		assertEquals(expectedFp, fpFull);
		assertFalse(fpEmpty.equals(fpFull));
	}

	@Test
	public void testProjectNullSubdirPackagingRootGrammarAndCustomToolBranches() throws Exception {
		File srcDir = tmp.newFolder("mSrc"), libDir = tmp.newFolder("mLib");
		File outDir = tmp.newFolder("mOut"), statusDir = tmp.newFolder("mStatus");
		File subA = writeUtf8(new File(srcDir, "pkg/a/GA.g4"), "grammar GA; a : 'a' ;");
		writeUtf8(new File(srcDir, "pkg/b/GB.g4"), "grammar GB; b : 'b' ;");
		File rootG = writeUtf8(new File(srcDir, "RootG.g4"), "grammar RootG; s : 'a' ;");
		File badG = writeUtf8(new File(tmp.getRoot(), "Bad.g4"), "grammar Bad; s : ;;;");
		final CapturingLog log = new CapturingLog(false, false);

		final Antlr4Mojo mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), log);
		mojo.execute();
		assertTrue(new File(outDir, "pkg/a/GAParser.java").isFile()
			&& new File(outDir, "pkg/b/GBParser.java").isFile() && new File(outDir, "RootGParser.java").isFile());

		// Empty outputEncoding inherits non-empty inputEncoding; null libDirectory skips import scan;
		// project with null basedir logs full output path when debug is enabled.
		File encOut = tmp.newFolder("encOut");
		CapturingLog debugLog = new CapturingLog(true, true);
		Antlr4Mojo encMojo = configuredMojo(srcDir, null, encOut, tmp.newFolder("encStatus"), null, debugLog);
		encMojo.project = new MavenProject(); // basedir == null
		setField(encMojo, "inputEncoding", "UTF-8");
		setField(encMojo, "outputEncoding", "");
		encMojo.execute();
		assertEquals("UTF-8", encMojo.outputEncoding);
		assertTrue(containsText(debugLog.debugs, "Writing file:"));

		// Null outputEncoding with empty inputEncoding (and null inputEncoding) falls through to default charset validation
		Antlr4Mojo emptyInEncMojo = configuredMojo(
			tmp.newFolder("emptyEncSrc"), null, tmp.newFolder("emptyEncOut"), tmp.newFolder("emptyEncStatus"), null, log);
		setField(emptyInEncMojo, "inputEncoding", "");
		setField(emptyInEncMojo, "outputEncoding", null);
		emptyInEncMojo.execute();
		assertEquals(Charset.defaultCharset().name(), emptyInEncMojo.outputEncoding);
		setField(emptyInEncMojo, "inputEncoding", null);
		setField(emptyInEncMojo, "outputEncoding", null);
		emptyInEncMojo.execute();
		assertEquals(Charset.defaultCharset().name(), emptyInEncMojo.outputEncoding);

		// Unreadable spec file during config fingerprint computation wraps IOException in MojoExecutionException
		File lockedSpec = writeUtf8(new File(tmp.getRoot(), "locked.astspec"), "rule s -> S;");
		try {
			if (lockedSpec.setReadable(false) && !Files.isReadable(lockedSpec.toPath())) {
				Antlr4Mojo fpErrMojo = configuredMojo(
					srcDir, null, tmp.newFolder("fpErrOut"), tmp.newFolder("fpErrStatus"), null, log);
				fpErrMojo.astSpec = lockedSpec;
				MojoExecutionException fpEx = assertThrows(MojoExecutionException.class, fpErrMojo::execute);
				assertTrue(fpEx.getMessage().contains("Failed to compute ANTLR 4 configuration digest"));
			}
		}
		finally {
			lockedSpec.setReadable(true);
		}

		// Capturing parsed AST when lexer-only error increments getNumErrors() while parser AST has !hasErrors -> must NOT cache
		File lexErrG = writeUtf8(new File(tmp.getRoot(), "LexErr.g4"), "grammar LexErr; s : 'a' ; \u0007");
		Map<String, GrammarRootAST> lexErrCache = new HashMap<String, GrammarRootAST>();
		Tool ctLexErr = (Tool) invoke(mojo, "createToolInstance", CREATE_TOOL_4,
			Arrays.asList("-o", outDir.getAbsolutePath()), null, lexErrCache, log);
		ctLexErr.removeListeners();
		ctLexErr.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void warning(ANTLRMessage msg) { }
			@Override public void error(ANTLRMessage msg) { }
		});
		invoke(ctLexErr, "setCapturingParsedAsts", new Class<?>[]{boolean.class}, Boolean.TRUE);
		GrammarRootAST lexErrAst = ctLexErr.parseGrammar(lexErrG.getAbsolutePath());
		assertNotNull(lexErrAst);
		assertTrue(ctLexErr.getNumErrors() > 0);
		assertTrue("AST parsed with lexer errors must not be cached", lexErrCache.isEmpty());

		File outDir2 = tmp.newFolder("mOut2");
		setField(mojo, "outputDirectory", outDir2);
		setField(mojo, "statusDirectory", tmp.newFolder("mStatus2"));
		setField(mojo, "arguments", Arrays.asList("-package", "custom.override"));
		mojo.execute();
		assertTrue(new File(outDir2, "pkg/a/GAParser.java").isFile());

		configuredMojo(tmp.newFolder("emptySrc"), libDir, outDir, statusDir, null, log).execute();

		GrammarDependencies freshDeps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), null, "cfg", log);
		assertTrue((Boolean) invoke(mojo, "needsProcessing",
			new Class<?>[]{File.class, GrammarDependencies.class, boolean.class}, subA, freshDeps, false));

		InvocationTargetException ctErr = assertThrows(InvocationTargetException.class,
			() -> invoke(mojo, "createToolInstance", CREATE_TOOL_3, null, null, log));
		assertTrue(ctErr.getCause() instanceof MojoFailureException || ctErr.getCause() instanceof RuntimeException);
		List<String> validArgs = Arrays.asList("-o", outDir.getAbsolutePath());
		assertNotNull(invoke(mojo, "createToolInstance", CREATE_TOOL_3, validArgs, null, log));

		Tool ctNull = (Tool) invoke(mojo, "createToolInstance", CREATE_TOOL_4, validArgs, null, null, log);
		assertNotNull(ctNull.parseGrammar(subA.getAbsolutePath()));
		Grammar gObj = ctNull.createGrammar(ctNull.parseGrammarFromString("grammar M; s : 'a' ;"));
		gObj.fileName = subA.getAbsolutePath();
		try (Writer w = ctNull.getOutputFileWriter(gObj, "MOut.java")) { w.write("// ok"); }
		assertTrue(new File(outDir, "MOut.java").isFile());

		Map<String, GrammarRootAST> cache = new HashMap<String, GrammarRootAST>();
		final Tool ct = (Tool) invoke(mojo, "createToolInstance", CREATE_TOOL_4, validArgs, null, cache, log);
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		ct.removeListeners();
		ct.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void warning(ANTLRMessage msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
		});
		invoke(ct, "setCapturingParsedAsts", new Class<?>[]{boolean.class}, Boolean.TRUE);
		assertNotNull(ct.parseGrammar(subA.getAbsolutePath()));
		assertEquals(1, cache.size());
		assertNotNull(ct.parseGrammar(subA.getAbsolutePath()));
		ct.parseGrammar(badG.getAbsolutePath());
		assertEquals(1, cache.size());
		invoke(ct, "setCapturingParsedAsts", new Class<?>[]{boolean.class}, Boolean.FALSE);
		ct.inputDirectory = null;
		assertNotNull(ct.parseGrammar("pkg/a/GA.g4"));
		invoke(ct, "setCapturingParsedAsts", new Class<?>[]{boolean.class}, Boolean.TRUE);
		assertNull(ct.parseGrammar("pkg/a/DoesNotExist.g4"));
		assertFalse(errs.isEmpty());
		ct.errMgr.toolError(ErrorType.INTERNAL_ERROR, "pre-existing");
		assertNotNull(ct.parseGrammar(rootG.getAbsolutePath()));
		assertThrows(NullPointerException.class, () -> ct.parseGrammar(null));

		File ctOut = tmp.newFolder("ctOut");
		setField(mojo, "outputDirectory", ctOut);
		setField(mojo, "outputEncoding", "");
		GrammarDependencies ctDeps = new GrammarDependencies(tmp.getRoot(), tmp.getRoot(), ctOut,
			Collections.<String>emptyList(), new File(tmp.getRoot(), "ctStatus.properties"), "fp", log);
		Tool custom = newCustomTool(mojo, new String[]{"-o", ctOut.getAbsolutePath()},
			ctDeps, new RecordingBuildContext(), tmp.getRoot());
		Grammar gT = new Grammar("T.g4", "grammar T; s:A; A:'a';");
		try (Writer w = custom.getOutputFileWriter(gT, "TParser.java")) { w.write("class TParser {}"); }
		assertTrue(new File(ctOut, "TParser.java").isFile());
		Class<?>[] recTypes = {Grammar.class, File.class};
		invoke(custom, "recordOutputForGrammar", recTypes, null, new File(ctOut, "TParser.java"));
		invoke(custom, "recordOutputForGrammar", recTypes, gT, new File(ctOut, "TParser.java"));
		setField(mojo, "outputEncoding", null);
		Grammar gNoName = new Grammar("grammar T; s:A; A:'a';");
		gNoName.fileName = null;
		try (Writer w = custom.getOutputFileWriter(gNoName, "NoName.java")) { w.write("class NoName {}"); }
		File absG = tmp.newFile("Abs.g4");
		Grammar gAbs = new Grammar(absG.getAbsolutePath(), "grammar Abs; s:A; A:'a';");
		gAbs.fileName = absG.getAbsolutePath();
		invoke(custom, "recordOutputForGrammar", recTypes, gAbs, new File(ctOut, "AbsParser.java"));

		setField(mojo, "outputDirectory", null);
		assertNull(mojo.getOutputDirectory());
		Tool nullOutTool = newCustomTool(mojo, new String[0], null, new RecordingBuildContext(), tmp.getRoot());
		nullOutTool.outputDirectory = null;
		Writer sw = nullOutTool.getOutputFileWriter(gT, "TParser.java");
		assertTrue(sw instanceof StringWriter);
		sw.write("ok");
		assertTrue(sw.toString().contains("ok"));
	}

	@Test
	public void testErrorLogAndFailureModes() throws Exception {
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool(new String[0]);
		RecordingBuildContext buildContext = new RecordingBuildContext();
		Antlr4ErrorLog errorLog = new Antlr4ErrorLog(tool, buildContext, log);

		errorLog.info("plain info");
		assertEquals("plain info", log.infos.get(0));
		tool.errMgr.setFormat("gnu");
		errorLog.info("line1\nline2");
		assertEquals("line1 line2", log.infos.get(1));

		ANTLRMessage warning = new ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "foo");
		warning.fileName = "T.g4";
		warning.line = 3;
		warning.charPosition = 1;
		errorLog.warning(warning);
		ANTLRMessage gnuErr = new ANTLRMessage(ErrorType.SYNTAX_ERROR, null, "boom\nagain");
		gnuErr.fileName = "T.g4";
		errorLog.error(gnuErr);
		assertFalse(log.errors.get(0).contains("\n"));

		tool.errMgr.setFormat("antlr");
		errorLog.warning(new ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "bar"));
		assertTrue(log.warns.get(log.warns.size() - 1).contains("bar"));
		errorLog.error(new ANTLRMessage(ErrorType.SYNTAX_ERROR, null, "nofile"));
		assertEquals(2, buildContext.messages.size());

		File baseDir = resources.getBasedir("importTokens");
		File blockedStatusDir = tmp.newFolder("blockedStatus");
		assertTrue(new File(blockedStatusDir, "dependencies.properties").mkdir());
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		Antlr4Mojo statusMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4",
			newParameter("statusDirectory", blockedStatusDir.getAbsolutePath())));
		CapturingLog statusLog = new CapturingLog();
		statusMojo.setLog(statusLog);
		statusMojo.execute();
		assertTrue(new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java").isFile()
			&& containsText(statusLog.warns, "Could not save grammar dependency status"));

		File notDir = tmp.newFile("not-a-directory");
		File notDirOut = new File(tmp.getRoot(), "notDirOut");
		Antlr4Mojo notDirMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, maven.newMojoExecution("antlr4",
			newParameter("sourceDirectory", notDir.getAbsolutePath()),
			newParameter("outputDirectory", notDirOut.getAbsolutePath())));
		CapturingLog notDirLog = new CapturingLog();
		notDirMojo.setLog(notDirLog);
		notDirMojo.execute();
		assertTrue(containsText(notDirLog.infos, "No ANTLR 4 grammars to compile in"));
		assertFalse(notDirOut.exists());

		// Populate default status first so unreadable grammar hits processGrammarFiles catch
		maven.executeMojo(maven.newMavenSession(project), project, maven.newMojoExecution("antlr4"));
		File grammar = new File(baseDir, "src/main/antlr4/test/SimpleParser.g4");
		try {
			if (grammar.setReadable(false) && !Files.isReadable(grammar.toPath())) {
				MojoExecutionException scanErr = assertThrows(MojoExecutionException.class,
					() -> maven.executeMojo(maven.newMavenSession(project), project, maven.newMojoExecution("antlr4")));
				assertTrue(scanErr.getMessage().contains(
					"Fatal error occured while evaluating the names of the grammar files to analyze"));
				File freshStatus = tmp.newFolder("freshUnreadableStatus");
				MojoFailureException depErr = assertThrows(MojoFailureException.class,
					() -> maven.executeMojo(maven.newMavenSession(project), project, maven.newMojoExecution("antlr4",
						newParameter("statusDirectory", freshStatus.getAbsolutePath()))));
				assertTrue(depErr.getMessage().contains("Dependency analysis failed."));
			}
		}
		finally {
			grammar.setReadable(true);
		}

		File srcDir = new File(baseDir, "src/main/antlr4");
		try {
			if (srcDir.setReadable(false) && srcDir.setExecutable(false) && !Files.isReadable(srcDir.toPath())) {
				Antlr4Mojo dirMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(
					maven.newMavenSession(project), maven.newMojoExecution("antlr4"));
				CapturingLog dirLog = new CapturingLog();
				dirMojo.setLog(dirLog);
				MojoExecutionException dirErr = assertThrows(MojoExecutionException.class, dirMojo::execute);
				assertTrue(dirErr.getMessage().contains(
					"Fatal error occured while evaluating the names of the grammar files to analyze"));
				assertTrue("Expected IOException cause for unreadable sourceDirectory, got: " + dirErr.getCause(),
					dirErr.getCause() instanceof IOException);
				assertFalse(dirLog.errors.isEmpty());
			}
		}
		finally {
			srcDir.setExecutable(true);
			srcDir.setReadable(true);
		}

		// Symlink cycles in sourceDirectory (getGrammarFiles) and libDirectory (getImportFiles) fail fast
		File loopSrcDir = tmp.newFolder("loop-src");
		writeUtf8(new File(loopSrcDir, "Good.g4"), "grammar Good; g : 'g';");
		Path srcLoop = new File(loopSrcDir, "loop").toPath();
		File loopLibDir = tmp.newFolder("loop-lib");
		Path libLoop = new File(loopLibDir, "loop").toPath();
		try {
			boolean loopsCreated = false;
			try {
				Files.createSymbolicLink(srcLoop, loopSrcDir.toPath());
				Files.createSymbolicLink(libLoop, loopLibDir.toPath());
				loopsCreated = true;
			}
			catch (UnsupportedOperationException | IOException ignored) {
				// Filesystem or OS privilege policy does not allow symlink creation
			}
			if (loopsCreated) {
				Antlr4Mojo srcLoopMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(
					maven.newMavenSession(project), maven.newMojoExecution("antlr4",
						newParameter("sourceDirectory", loopSrcDir.getAbsolutePath())));
				CapturingLog srcLoopLog = new CapturingLog();
				srcLoopMojo.setLog(srcLoopLog);
				MojoExecutionException srcLoopErr = assertThrows(MojoExecutionException.class, srcLoopMojo::execute);
				assertTrue("Expected FileSystemLoopException cause from getGrammarFiles, got: " + srcLoopErr.getCause(),
					srcLoopErr.getCause() instanceof FileSystemLoopException);
				assertFalse(srcLoopLog.errors.isEmpty());

				Antlr4Mojo libLoopMojo = (Antlr4Mojo) maven.lookupConfiguredMojo(
					maven.newMavenSession(project), maven.newMojoExecution("antlr4",
						newParameter("libDirectory", loopLibDir.getAbsolutePath())));
				CapturingLog libLoopLog = new CapturingLog();
				libLoopMojo.setLog(libLoopLog);
				MojoExecutionException libLoopErr = assertThrows(MojoExecutionException.class, libLoopMojo::execute);
				assertTrue("Expected FileSystemLoopException cause from getImportFiles, got: " + libLoopErr.getCause(),
					libLoopErr.getCause() instanceof FileSystemLoopException);
				assertFalse(libLoopLog.errors.isEmpty());
			}
		}
		finally {
			Files.deleteIfExists(libLoop);
			Files.deleteIfExists(srcLoop);
		}
	}

	@Test
	public void testEncodingValidationAndOutputStreamClosedOnWriterError() throws Exception {
		File missingSrc = new File(tmp.getRoot(), "missing-encoding-src");
		File libDir = tmp.newFolder("encLib");
		File outDir = tmp.newFolder("encOut");
		File statusDir = tmp.newFolder("encStatus");
		CapturingLog log = new CapturingLog(false, true);

		// execute() validates non-empty inputEncoding (canonicalizing valid values and failing fast on invalid ones)
		Antlr4Mojo validInputMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(validInputMojo, "inputEncoding", " utf-8 ");
		validInputMojo.execute();
		assertEquals("UTF-8", validInputMojo.inputEncoding);

		Antlr4Mojo emptyInputMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(emptyInputMojo, "inputEncoding", "");
		emptyInputMojo.execute();
		assertEquals("", emptyInputMojo.inputEncoding);

		Antlr4Mojo invalidInputMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(invalidInputMojo, "inputEncoding", "NO-SUCH-CHARSET-42");
		assertThrows(UnsupportedCharsetException.class, invalidInputMojo::execute);

		Antlr4Mojo blankInputMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(blankInputMojo, "inputEncoding", "   ");
		assertThrows(IllegalCharsetNameException.class, blankInputMojo::execute);

		Antlr4Mojo invalidOutputMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(invalidOutputMojo, "outputEncoding", "NO-SUCH-CHARSET-42");
		assertThrows(UnsupportedCharsetException.class, invalidOutputMojo::execute);

		// CustomTool.getOutputFileWriter closes the underlying OutputStream if OutputStreamWriter fails
		final int[] closeCount = {0};
		final boolean[] failOnClose = {false};
		BuildContext trackingContext = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) {
				return new ByteArrayOutputStream() {
					@Override
					public void close() throws IOException {
						closeCount[0]++;
						if (failOnClose[0]) {
							throw new IOException("close-failed");
						}
						super.close();
					}
				};
			}
		};

		Antlr4Mojo writerMojo = configuredMojo(missingSrc, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(writerMojo, "outputEncoding", "NO-SUCH-CHARSET-42");
		Tool customTool = newCustomTool(writerMojo, new String[]{"-o", outDir.getAbsolutePath()},
			null, trackingContext, tmp.getRoot());
		Grammar g = new Grammar("LeakCheck.g4", "grammar LeakCheck; s : 'a' ;");

		UnsupportedEncodingException ex = assertThrows(UnsupportedEncodingException.class,
			() -> customTool.getOutputFileWriter(g, "LeakCheckParser.java"));
		assertEquals(1, closeCount[0]);
		assertEquals(0, ex.getSuppressed().length);

		failOnClose[0] = true;
		UnsupportedEncodingException suppressedEx = assertThrows(UnsupportedEncodingException.class,
			() -> customTool.getOutputFileWriter(g, "LeakCheckSuppressed.java"));
		assertEquals(2, closeCount[0]);
		assertEquals(1, suppressedEx.getSuppressed().length);
		assertTrue(suppressedEx.getSuppressed()[0] instanceof IOException);
		assertEquals("close-failed", suppressedEx.getSuppressed()[0].getMessage());
	}

	@Test
	public void testIndependentInputAndOutputEncodingsAndFallback() throws Exception {
		// 1. Args builder preserves explicit distinct outputEncoding without clobbering
		Antlr4Mojo distinctArgsMojo = new Antlr4Mojo();
		distinctArgsMojo.inputEncoding = "ISO-8859-1";
		distinctArgsMojo.outputEncoding = "UTF-8";
		List<String> distinctArgs = Antlr4MojoArgsBuilder.buildCommandArguments(distinctArgsMojo);
		int encIdx = distinctArgs.indexOf("-encoding");
		assertTrue(encIdx >= 0 && encIdx + 1 < distinctArgs.size());
		assertEquals("ISO-8859-1", distinctArgs.get(encIdx + 1));
		assertEquals("UTF-8", distinctArgsMojo.outputEncoding);

		// 2. Args builder falls back outputEncoding to inputEncoding when null or empty
		Antlr4Mojo nullOutMojo = new Antlr4Mojo();
		nullOutMojo.inputEncoding = "ISO-8859-1";
		nullOutMojo.outputEncoding = null;
		Antlr4MojoArgsBuilder.buildCommandArguments(nullOutMojo);
		assertEquals("ISO-8859-1", nullOutMojo.outputEncoding);

		Antlr4Mojo emptyOutMojo = new Antlr4Mojo();
		emptyOutMojo.inputEncoding = "UTF-16BE";
		emptyOutMojo.outputEncoding = "";
		Antlr4MojoArgsBuilder.buildCommandArguments(emptyOutMojo);
		assertEquals("UTF-16BE", emptyOutMojo.outputEncoding);

		// 3. End-to-end execute(): read ISO-8859-1 grammar, emit UTF-8 and UTF-16BE outputs independently
		File srcDir = tmp.newFolder("indepEncSrc");
		File libDir = tmp.newFolder("indepEncLib");
		File outDir = tmp.newFolder("indepEncOut");
		File statusDir = tmp.newFolder("indepEncStatus");
		File grammar = new File(srcDir, "EncDemo.g4");
		String grammarSrc = "grammar EncDemo;\n@header { /* caf\u00E9 */ }\ns : 'a' ;\n";
		Files.write(grammar.toPath(), grammarSrc.getBytes(StandardCharsets.ISO_8859_1));
		CapturingLog log = new CapturingLog(false, false);

		Antlr4Mojo utf8Mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(utf8Mojo, "inputEncoding", "ISO-8859-1");
		setField(utf8Mojo, "outputEncoding", "UTF-8");
		utf8Mojo.execute();
		assertEquals("ISO-8859-1", utf8Mojo.inputEncoding);
		assertEquals("UTF-8", utf8Mojo.outputEncoding);
		File parserFile = new File(outDir, "EncDemoParser.java");
		assertTrue(parserFile.isFile());
		byte[] utf8Bytes = Files.readAllBytes(parserFile.toPath());
		assertTrue("Expected UTF-8 encoded output bytes",
			containsBytes(utf8Bytes, "caf\u00E9".getBytes(StandardCharsets.UTF_8)));
		assertFalse("Output must not be clobbered to ISO-8859-1",
			containsBytes(utf8Bytes, "caf\u00E9".getBytes(StandardCharsets.ISO_8859_1)));

		// Changing only outputEncoding invalidates config fingerprint and re-encodes output
		Antlr4Mojo utf16Mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), log);
		setField(utf16Mojo, "inputEncoding", "ISO-8859-1");
		setField(utf16Mojo, "outputEncoding", "UTF-16BE");
		utf16Mojo.execute();
		assertEquals("UTF-16BE", utf16Mojo.outputEncoding);
		assertTrue(new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_16BE).contains("caf\u00E9"));

		// 4. End-to-end execute(): unset (null) or empty outputEncoding falls back to inputEncoding
		for (String unsetOutput : new String[] { null, "" }) {
			File fallbackOut = tmp.newFolder(unsetOutput == null ? "fbNullOut" : "fbEmptyOut");
			File fallbackStatus = tmp.newFolder(unsetOutput == null ? "fbNullStatus" : "fbEmptyStatus");
			Antlr4Mojo fbMojo = configuredMojo(srcDir, libDir, fallbackOut, fallbackStatus, tmp.getRoot(), log);
			setField(fbMojo, "inputEncoding", "ISO-8859-1");
			setField(fbMojo, "outputEncoding", unsetOutput);
			fbMojo.execute();
			assertEquals("ISO-8859-1", fbMojo.outputEncoding);
			byte[] fbBytes = Files.readAllBytes(new File(fallbackOut, "EncDemoParser.java").toPath());
			assertTrue("Unset outputEncoding must fall back to inputEncoding",
				containsBytes(fbBytes, "caf\u00E9".getBytes(StandardCharsets.ISO_8859_1)));
		}
	}

	private static boolean containsBytes(byte[] haystack, byte[] needle) {
		for (int i = 0, limit = haystack.length - needle.length; i <= limit; i++) {
			boolean match = true;
			for (int j = 0; j < needle.length; j++) {
				if (haystack[i + j] != needle[j]) {
					match = false;
					break;
				}
			}
			if (match) {
				return true;
			}
		}
		return false;
	}

	private void verifyImportLayout(File baseDir, File[] outputs, final MojoExecution exec, Object[][] steps) throws Throwable {
		final MavenProject project = maven.readMavenProject(baseDir);
		final MavenSession session = maven.newMavenSession(project);
		for (File out : outputs) assertFalse(out.exists());
		maven.executeMojo(session, project, exec);
		byte[][] origSums = checksums(outputs);
		maven.executeMojo(session, project, exec);
		assertChecksumDeltas(outputs, origSums, new boolean[]{false, false, false}, false);

		for (Object[] step : steps) {
			final boolean[] expect = (boolean[]) step[2];
			final boolean verifyRestore = (Boolean) step[3], assumeFirst = (Boolean) step[4];
			final byte[][] before = checksums(outputs);
			withFileSuffix((File) step[0], (String) step[1], () -> {
				maven.executeMojo(session, project, exec);
				assertChecksumDeltas(outputs, before, expect, assumeFirst);
			});
			if (verifyRestore) {
				maven.executeMojo(session, project, exec);
				assertChecksumDeltas(outputs, before, new boolean[]{false, false, false}, false);
			}
		}
	}

	private static Tool newCustomTool(Antlr4Mojo mojo, String[] args, GrammarDependencies deps,
									  BuildContext ctx, File srcDir) throws Exception {
		Constructor<?> ctor = Class.forName("org.antlr.mojo.antlr4.Antlr4Mojo$CustomTool")
			.getDeclaredConstructor(Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		return (Tool) ctor.newInstance(mojo, args, deps, ctx, srcDir);
	}

	private static Xpp3Dom domList(String parent, String child, String... values) {
		Xpp3Dom node = new Xpp3Dom(parent);
		for (String v : values) node.addChild(newParameter(child, v));
		return node;
	}

	@SuppressWarnings("unchecked")
	private static List<String> cmdArgs(Antlr4Mojo mojo) throws Exception {
		return (List<String>) invoke(mojo, "getCommandArguments", new Class<?>[0]);
	}

	private static String fingerprint(Antlr4Mojo mojo) throws Exception {
		return (String) invoke(mojo, "computeConfigFingerprint", new Class<?>[0]);
	}

	private static byte[][] checksums(File[] files) throws IOException {
		byte[][] res = new byte[files.length][];
		for (int i = 0; i < files.length; i++) {
			assertTrue(files[i].isFile());
			res[i] = MojoUtils.checksum(files[i]);
		}
		return res;
	}

	private static void assertChecksumDeltas(File[] files, byte[][] baseline, boolean[] expectChanged,
											 boolean assumeFirstUnchanged) throws IOException {
		for (int i = 0; i < files.length; i++) {
			boolean same = Arrays.equals(baseline[i], MojoUtils.checksum(files[i]));
			if (i == 0 && assumeFirstUnchanged && !expectChanged[i]) assumeTrue(same);
			else if (expectChanged[i]) assertFalse("Expected change in " + files[i].getName(), same);
			else assertTrue("Expected no change in " + files[i].getName(), same);
		}
	}
}
