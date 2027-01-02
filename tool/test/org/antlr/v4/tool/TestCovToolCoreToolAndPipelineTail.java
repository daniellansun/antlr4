/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.WitnessSentenceBuilder;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.lang.reflect.Method;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tail line and branch coverage for {@link Tool}, {@code ToolOptionDispatcher},
 * {@link NioSandboxSupport}, {@link GrammarTransformPipeline}, and
 * {@link WitnessSentenceBuilder}.
 */
public class TestCovToolCoreToolAndPipelineTail {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	/** Custom Tool subclass exposing extra public option fields for reflective dispatch fallback. */
	public static final class CustomOptionTool extends Tool {
		public boolean customFlag;
		public String customStr;

		CustomOptionTool(ErrorQueue eq, String... args) {
			super(args);
			removeListeners();
			addListener(eq);
		}

		int grammarFileCount() {
			return grammarFiles.size();
		}
	}

	@Test
	public void testToolOptionDispatcherToolEdgesAndNioSandbox() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. Reflective option fallback in ToolOptionDispatcher (L96-104, L172, L206, L215-228)
		//    plus duplicate grammar file dedup on Tool CLI (Tool L497)
		CustomOptionTool ct = new CustomOptionTool(eq, "Dup.g4", "Dup.g4");
		assertEquals(1, ct.grammarFileCount());

		Class<?> dispCls = Class.forName("org.antlr.v4.ToolOptionDispatcher");
		Method applyOpt = dispCls.getDeclaredMethod(
			"applyOptionField", Tool.class, String.class, String.class, String.class);
		applyOpt.setAccessible(true);

		applyOpt.invoke(null, ct, "customFlag", "-custom", null);
		assertTrue(ct.customFlag);
		applyOpt.invoke(null, ct, "customFlag", "-no-custom", null);
		assertFalse(ct.customFlag);
		applyOpt.invoke(null, ct, "customStr", "-cstr", "hello");
		assertEquals("hello", ct.customStr);
		// Missing field triggers INTERNAL_ERROR catch block cleanly
		applyOpt.invoke(null, ct, "noSuchField", "-bad", "x");
		assertEquals(1, eq.errors.size());
		assertEquals(ErrorType.INTERNAL_ERROR, eq.errors.get(0).getErrorType());

		// 2. Tool.stripTrailingSeparator Windows drive-letter branches (Tool L538)
		Method stripM = Tool.class.getDeclaredMethod("stripTrailingSeparator", String.class);
		stripM.setAccessible(true);
		assertEquals("C:\\", stripM.invoke(null, "C:\\"));
		assertEquals("c:/", stripM.invoke(null, "c:/"));
		assertEquals("1:", stripM.invoke(null, "1:\\"));

		// 3. Tool.sortGrammarByTokenVocab empty/null list (Tool L692) and syntax-error grammar file (Dispatcher L270-277)
		assertTrue(ct.sortGrammarByTokenVocab(Collections.<String>emptyList()).isEmpty());
		assertTrue(ct.sortGrammarByTokenVocab(null).isEmpty());
		File badG4 = tmp.newFile("BadVocab.g4");
		Files.write(badG4.toPath(), "grammar BadVocab; r : ; ; ; @@@".getBytes("UTF-8"));
		File okG4 = tmp.newFile("OkVocab.g4");
		Files.write(okG4.toPath(), "grammar OkVocab; options { tokenVocab = 'Other'; } s : ID ; ID : 'a' ;".getBytes("UTF-8"));
		List<GrammarRootAST> sorted = ct.sortGrammarByTokenVocab(Arrays.asList(badG4.getAbsolutePath(), okG4.getAbsolutePath()));
		assertEquals(1, sorted.size());

		// 4. Tool.getOutputFileWriter failure when outputDirectory points beneath a regular file (Tool L880-885)
		File blockingFile = tmp.newFile("notADir");
		File impossibleOut = new File(blockingFile, "sub");
		Tool writerTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", impossibleOut.getAbsolutePath());
		Grammar gDummy = writerTool.createGrammar(writerTool.parse("W.g4", new ANTLRStringStream("grammar W; s : 'a' ;")));
		gDummy.fileName = "W.g4";
		try {
			writerTool.getOutputFileWriter(gDummy, "W.java");
			fail("expected IOException when output directory cannot be created");
		}
		catch (FileNotFoundException expected) {
			assertNotNull(expected.getMessage());
		}

		// 5. NioSandboxSupport: symlink escape (L76-77), relativizeChrootedChild (L113-116),
		//    and resolveUnjailed edge cases (L122-125)
		Path sandbox = tmp.newFolder("sbRoot").toPath().toRealPath();
		Path outsideFile = tmp.newFile("outsideSecret.g4").toPath().toRealPath();
		Path linkInside = sandbox.resolve("evilLink.g4");
		boolean symlinkCreated = false;
		try {
			Files.createSymbolicLink(linkInside, outsideFile);
			symlinkCreated = true;
		}
		catch (UnsupportedOperationException | java.io.IOException ignored) {
			// Host filesystem or OS policy does not permit symbolic links
		}
		if (symlinkCreated) {
			try {
				NioSandboxSupport.resolveChrooted(sandbox, sandbox, "/", "evilLink.g4", false, false);
				fail("expected AccessDeniedException for symlink escape");
			}
			catch (AccessDeniedException expected) {
				assertTrue(expected.getMessage().contains("escapes sandbox"));
			}
		}

		// relativizeChrootedChild & resolveUnjailed null / empty / "." / absolute child
		assertEquals("/", NioSandboxSupport.relativizeChrootedChild(sandbox, sandbox));
		assertEquals("/sub", NioSandboxSupport.relativizeChrootedChild(sandbox, sandbox.resolve("sub")));

		assertEquals("a.g4", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), null, "a.g4"));
		assertEquals("a.g4", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "", "a.g4"));
		assertEquals("a.g4", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), ".", "a.g4"));
		String absChild = sandbox.resolve("a.g4").toAbsolutePath().toString();
		assertEquals(absChild, NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "sub", absChild));
		assertEquals("sub" + File.separator + "a.g4", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "sub", "a.g4"));
	}

	@Test
	public void testGrammarTransformPipelineAndWitnessSentenceBuilderTail() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. GrammarTransformPipeline.hasParameterizedConstructs with PARAM_UNKNOWN (L85-96 -> 0 L_miss!)
		GrammarRootAST root = tool.parse("Ptp.g4", new ANTLRStringStream(
			"grammar Ptp; wrap<X> : X ; s : wrap<ID> ; ID : [a-z]+ ;"));
		root.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		Method hasParamM = GrammarTransformPipeline.class.getDeclaredMethod("hasParameterizedConstruct", GrammarRootAST.class);
		hasParamM.setAccessible(true);
		assertEquals(Boolean.TRUE, hasParamM.invoke(null, root));

		GrammarRootAST plainRoot = tool.parse("Plain.g4", new ANTLRStringStream("grammar Plain; s : ID ; ID : [a-z]+ ;"));
		plainRoot.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		assertEquals(Boolean.FALSE, hasParamM.invoke(null, plainRoot));

		// 2. WitnessSentenceBuilder: null ATN / null ruleToTokenType (L240-241), null RuleStartState (L254-255),
		//    dead-end lexer rule returning null (L292), symbolic INT/NUM/DIGIT/OTHER fallbacks (L229),
		//    and null state in format/lookup helpers (L74-75)
		Grammar g = tool.createGrammar(tool.parse("Wsb.g4", new ANTLRStringStream(
			"grammar Wsb;\n" +
			"s : INT_TOK NUM_TOK DIGIT_TOK OTHER_TOK 'lit' ;\n" +
			"INT_TOK : [0-9]+ ;\n" +
			"NUM_TOK : [0-9]+ ;\n" +
			"DIGIT_TOK : [0-9] ;\n" +
			"OTHER_TOK : [a-z]+ ;\n")));
		g.fileName = "Wsb.g4";
		tool.process(g, false);
		String txt = WitnessSentenceBuilder.toConcreteSourceText(g, new int[] {
			g.getTokenType("INT_TOK"), g.getTokenType("NUM_TOK"),
			g.getTokenType("DIGIT_TOK"), g.getTokenType("OTHER_TOK"), g.getTokenType("'lit'")
		});
		assertNotNull(txt);
		assertTrue(txt.contains("lit"));

		// Test synthetic symbolic fallback without implicitLexer (hits L229 INT/NUM/DIGIT/other branches)
		Grammar parserOnly = tool.createGrammar(tool.parse("Po.g4", new ANTLRStringStream(
			"parser grammar Po;\n" +
			"tokens { MY_INT, MY_NUM, MY_DIGIT, MY_WORD }\n" +
			"s : MY_INT MY_NUM MY_DIGIT MY_WORD ;\n")));
		parserOnly.fileName = "Po.g4";
		tool.process(parserOnly, false);
		String poTxt = WitnessSentenceBuilder.toConcreteSourceText(parserOnly, new int[] {
			parserOnly.getTokenType("MY_INT"), parserOnly.getTokenType("MY_NUM"),
			parserOnly.getTokenType("MY_DIGIT"), parserOnly.getTokenType("MY_WORD")
		});
		assertEquals("1 1 1 my_word", poTxt);

		// Direct reflection tests of synthesizeShortestLexeme (L240-292)
		Method sampleM = WitnessSentenceBuilder.class.getDeclaredMethod(
			"synthesizeShortestLexeme", LexerGrammar.class, int.class);
		sampleM.setAccessible(true);
		LexerGrammar lexHelper = new LexerGrammar("lexer grammar LexHelp; A : 'a' ;");
		lexHelper.atn = null;
		assertNull(sampleM.invoke(null, lexHelper, 1));

		ATN noMapAtn = new ATN(ATNType.LEXER, 128);
		lexHelper.atn = noMapAtn;
		assertNull(sampleM.invoke(null, lexHelper, 1));

		ATN nullStartAtn = new ATN(ATNType.LEXER, 128);
		nullStartAtn.ruleToTokenType = new int[] { 1 };
		nullStartAtn.ruleToStartState = new RuleStartState[] { null };
		nullStartAtn.ruleToStopState = new RuleStopState[] { new RuleStopState() };
		lexHelper.atn = nullStartAtn;
		assertNull(sampleM.invoke(null, lexHelper, 1));

		// Dead-end lexer rule (start state never reaches RuleStopState) -> L292 return null
		ATN deadAtn = new ATN(ATNType.LEXER, 128);
		RuleStartState deadStart = new RuleStartState(); deadStart.ruleIndex = 0;
		RuleStopState deadStop = new RuleStopState(); deadStop.ruleIndex = 0;
		BasicState deadMid = new BasicState(); deadMid.ruleIndex = 0;
		deadStart.stopState = deadStop;
		deadAtn.addState(deadStart);
		deadAtn.addState(deadStop);
		deadAtn.addState(deadMid);
		deadAtn.ruleToTokenType = new int[] { 1 };
		deadAtn.ruleToStartState = new RuleStartState[] { deadStart };
		deadAtn.ruleToStopState = new RuleStopState[] { deadStop };
		lexHelper.atn = deadAtn;
		assertNull(sampleM.invoke(null, lexHelper, 1));

		// Verify ATN with null state slot in WitnessSentenceBuilder (L74-75)
		g.atn.states.add(null);
		String disp = WitnessSentenceBuilder.formatTokenDisplay(g, new int[] { g.getTokenType("'lit'") });
		assertTrue(disp.contains("lit"));
	}

	@Test
	public void testToolCachedOutputDirDispatcherGrammarAndVocabEdges() throws Exception {
		// 1. Tool.openOutputFileStream cached lastVerifiedOutputDir recovery & FNFE rethrow (Tool L878, L883)
		File outParent = tmp.newFolder("cachedOutParent");
		File outDir = new File(outParent, "gen");
		Tool outTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", outDir.getAbsolutePath());
		Grammar gOut = outTool.createGrammar(outTool.parse("OutT.g4", new ANTLRStringStream("grammar OutT; s : 'a' ;")));
		gOut.fileName = "OutT.g4";
		// First write populates lastVerifiedOutputDir = outDir
		try (java.io.Writer w = outTool.getOutputFileWriter(gOut, "First.java")) {
			w.write("// ok");
		}
		// Target path collides with existing directory -> outputDir.exists() == true -> rethrows FNFE (L878, L883)
		File collidingDir = new File(outDir, "Collide.java");
		assertTrue(collidingDir.mkdir());
		try {
			outTool.getOutputFileWriter(gOut, "Collide.java");
			fail("expected FileNotFoundException when target is a directory");
		}
		catch (FileNotFoundException expected) {
			assertNotNull(expected);
		}
		// Re-populate lastVerifiedOutputDir, then delete outDir so !outputDir.exists() && outputDir.mkdirs() recovers
		try (java.io.Writer w = outTool.getOutputFileWriter(gOut, "Second.java")) {
			w.write("// ok");
		}
		assertTrue(new File(outDir, "First.java").delete());
		assertTrue(new File(outDir, "Second.java").delete());
		assertTrue(collidingDir.delete());
		assertTrue(outDir.delete());
		try (java.io.Writer w = outTool.getOutputFileWriter(gOut, "Recovered.java")) {
			w.write("// recreated");
		}
		// Now replace outParent with a regular file so !outputDir.exists() && !outputDir.mkdirs() throws FNFE (L878, L883)
		assertTrue(new File(outDir, "Recovered.java").delete());
		assertTrue(outDir.delete());
		assertTrue(outParent.delete());
		assertTrue(outParent.createNewFile());
		try {
			outTool.getOutputFileWriter(gOut, "Impossible.java");
			fail("expected FileNotFoundException when mkdirs() fails");
		}
		catch (FileNotFoundException expected) {
			assertNotNull(expected);
		}

		// 2. Tool.stripTrailingSeparator boundary chars (L536) & sortGrammarByTokenVocab single/multi-file (Tool L697, Dispatcher L271, L277)
		Method stripM = Tool.class.getDeclaredMethod("stripTrailingSeparator", String.class);
		stripM.setAccessible(true);
		assertEquals("@:", stripM.invoke(null, "@:/"));
		assertEquals("[:" , stripM.invoke(null, "[:/"));
		assertEquals("~:", stripM.invoke(null, "~:/"));
		assertEquals("ab", stripM.invoke(null, "ab/"));

		ErrorQueue sortEq = new ErrorQueue();
		File missingG4 = new File(tmp.getRoot(), "NoSuchGrammar.g4");
		File validG4 = tmp.newFile("ValidSort.g4");
		Files.write(validG4.toPath(), "grammar ValidSort; s : 'a' ;".getBytes("UTF-8"));
		File errOnlyG4 = tmp.newFile("ErrOnly.g4");
		Files.write(errOnlyG4.toPath(), "grammar ErrOnly; s : 'b' ;".getBytes("UTF-8"));
		final String errOnlyPath = errOnlyG4.getAbsolutePath();
		Tool errInjectingTool = new Tool() {
			@Override
			public GrammarRootAST parseGrammar(String fileName) {
				GrammarRootAST ast = super.parseGrammar(fileName);
				if (errOnlyPath.equals(fileName)) {
					errMgr.toolError(ErrorType.INTERNAL_ERROR, "injected parse error");
				}
				return ast;
			}
		};
		errInjectingTool.removeListeners();
		errInjectingTool.addListener(sortEq);
		assertTrue(errInjectingTool.sortGrammarByTokenVocab(Collections.singletonList(missingG4.getAbsolutePath())).isEmpty());
		assertTrue(errInjectingTool.sortGrammarByTokenVocab(Collections.singletonList(errOnlyPath)).isEmpty());
		// Multi-file list hits ToolOptionDispatcher L271 (t == null) & L277 (errMgr.getNumErrors() > errorsBefore)
		List<GrammarRootAST> multiSorted = errInjectingTool.sortGrammarByTokenVocab(
			Arrays.asList(missingG4.getAbsolutePath(), errOnlyPath, validG4.getAbsolutePath()));
		assertEquals(1, multiSorted.size());

		// 3. Tool.loadImportedGrammar syntax error (L793) & getImportedGrammarFile in inputDirectory vs libDirectory (L897, L902)
		File impInDir = tmp.newFolder("impIn");
		File impLibDir = tmp.newFolder("impLib");
		File inSub = new File(impInDir, "InImp.g4");
		Files.write(inSub.toPath(), "grammar InImp; r1 : 'a' ;".getBytes("UTF-8"));
		File libSub = new File(impLibDir, "LibImp.g4");
		Files.write(libSub.toPath(), "grammar LibImp; r2 : 'b' ;".getBytes("UTF-8"));
		File badImp = new File(impLibDir, "BadImp.g4");
		Files.write(badImp.toPath(), "grammar BadImp; r : ; ; ; @@@".getBytes("UTF-8"));

		Tool impTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		impTool.inputDirectory = impInDir;
		impTool.libDirectory = impLibDir.getAbsolutePath();
		Grammar hostG = impTool.createGrammar(impTool.parse("Host.g4", new ANTLRStringStream(
			"grammar Host; import BadImp; s : 'x' ;")));
		hostG.fileName = new File(tmp.getRoot(), "Host.g4").getAbsolutePath();
		assertEquals(inSub, impTool.getImportedGrammarFile(hostG, "InImp.g4"));
		assertEquals(libSub, impTool.getImportedGrammarFile(hostG, "LibImp.g4"));
		assertNull(impTool.getImportedGrammarFile(hostG, "Missing.g4"));
		hostG.loadImportedGrammars(); // BadImp has syntax errors -> returns null on L793

		// 4. Grammar.java: L415 (circular import), L468 (defineAction scopes),
		//    L728/L746/L769 (lexer & parser token display/name bounds), L874 (literalNames bounds),
		//    L1101 (setTokenForType literal overwrite), L1246 (getTokenStream when ast == null)
		// Circular import: CircA -> CircB -> CircA (L415)
		File circDir = tmp.newFolder("circImp");
		File circA = new File(circDir, "CircA.g4");
		File circB = new File(circDir, "CircB.g4");
		Files.write(circA.toPath(), "grammar CircA; import CircB; a : b ;".getBytes("UTF-8"));
		Files.write(circB.toPath(), "grammar CircB; import CircA; b : 'x' ;".getBytes("UTF-8"));
		Tool circTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		circTool.libDirectory = circDir.getAbsolutePath();
		Grammar gCirc = circTool.loadGrammar(circA.getAbsolutePath());
		assertNotNull(gCirc);
		// Calling loadImportedGrammars(visiting) with this.name already present exercises L415 directly too
		Method loadImpM = Grammar.class.getDeclaredMethod("loadImportedGrammars", java.util.Set.class);
		loadImpM.setAccessible(true);
		loadImpM.invoke(gCirc, new java.util.HashSet<String>(Collections.singleton(gCirc.name)));

		// Action scope matching on parser vs lexer vs combined grammars (L468)
		Grammar parserScoped = new Grammar(
			"parser grammar PScoped;\n" +
			"tokens { A }\n" +
			"@lexer::members { int ignored = 0; }\n" +
			"@parser::members { int kept = 1; }\n" +
			"s : A ;\n");
		assertTrue(parserScoped.namedActions.containsKey("members"));
		LexerGrammar lexScoped = new LexerGrammar(
			"lexer grammar LScoped;\n" +
			"@parser::members { int ignored = 0; }\n" +
			"@lexer::members { int kept = 1; }\n" +
			"A : 'a' ;\n");
		assertTrue(lexScoped.namedActions.containsKey("members"));

		// getTokenDisplayName / getTokenName bounds (L728, L746, L769), getTokenLiteralNames (L874), setTokenForType (L1101)
		assertEquals("-5", lexScoped.getTokenDisplayName(-5));
		assertEquals(String.valueOf(Character.MAX_CODE_POINT + 1), lexScoped.getTokenDisplayName(Character.MAX_CODE_POINT + 1));
		assertEquals(Grammar.INVALID_TOKEN_NAME, lexScoped.getTokenName(-5));
		assertEquals(Grammar.INVALID_TOKEN_NAME, lexScoped.getTokenName(Character.MAX_CODE_POINT + 1));
		assertEquals("-5", parserScoped.getTokenDisplayName(-5));
		assertEquals("999", parserScoped.getTokenDisplayName(999));
		assertEquals(Grammar.INVALID_TOKEN_NAME, parserScoped.getTokenName(-5));
		assertEquals(Grammar.INVALID_TOKEN_NAME, parserScoped.getTokenName(999));

		parserScoped.stringLiteralToTypeMap.put("'oob'", Integer.valueOf(999));
		parserScoped.stringLiteralToTypeMap.put("'neg'", Integer.valueOf(-2));
		assertNotNull(parserScoped.getTokenLiteralNames());

		parserScoped.setTokenForType(9, "'lit'");
		parserScoped.setTokenForType(9, "SYM"); // overwrites literal prevToken (L1101)
		assertEquals("SYM", parserScoped.getTokenName(9));
		parserScoped.setTokenForType(9, "OTHER"); // keeps existing symbolic name (L1101 false)
		assertEquals("SYM", parserScoped.getTokenName(9));

		parserScoped.ast = null;
		assertNull(parserScoped.getTokenStream()); // L1246

		// 5. TokenVocabParser.getImportedVocabFile finding .tokens in tool.outputDirectory (TokenVocabParser L199)
		File tvOutDir = tmp.newFolder("tvOut");
		File tvLibDir = tmp.newFolder("tvLib");
		File tokensInOut = new File(tvOutDir, "MyVocab.tokens");
		Files.write(tokensInOut.toPath(), "TOK_A=1\n".getBytes("UTF-8"));
		Tool tvTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", tvOutDir.getAbsolutePath(), "-lib", tvLibDir.getAbsolutePath());
		Grammar tvG = tvTool.createGrammar(tvTool.parse("TvUse.g4", new ANTLRStringStream(
			"parser grammar TvUse; options { tokenVocab = MyVocab; } s : TOK_A ;")));
		tvG.fileName = "TvUse.g4";
		org.antlr.v4.parse.TokenVocabParser tvp = new org.antlr.v4.parse.TokenVocabParser(tvG);
		assertEquals(tokensInOut.getPath(), tvp.getImportedVocabFile().getPath());
	}

	@Test
	public void testToolErrorManagerGrammarStdMacrosAndFallbackClosures() throws Exception {
		// 1. Tool.getOutputFileWriter RuntimeException cleanup (L865-867) via decode-only charset
		File outDir = tmp.newFolder("jis-out");
		Tool jisTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-o", outDir.getAbsolutePath());
		jisTool.grammarEncoding = "x-JISAutoDetect";
		Grammar gJis = jisTool.createGrammar(jisTool.parse("Jis.g4", new ANTLRStringStream("grammar Jis; s : 'a' ;")));
		gJis.fileName = "Jis.g4";
		try {
			jisTool.getOutputFileWriter(gJis, "Jis.java");
			fail("expected UnsupportedOperationException for decode-only charset");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// 2. Grammar.getStateToGrammarRegion when ast == null returns null for unknown state
		Grammar gNullReg = jisTool.createGrammar(jisTool.parse("NullReg.g4", new ANTLRStringStream("grammar NullReg; s : 'a' ;")));
		gNullReg.ast = null;
		assertNull(gNullReg.getStateToGrammarRegion(0));

		// 3. ErrorManager & ErrorFormatLoader init-error path (ErrorManager L183, L376, L412-414; ErrorFormatLoader L37)
		Tool emTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		ErrorManager freshEm = new ErrorManager(emTool);
		assertFalse(ErrorFormatLoader.hasInitErrors(freshEm)); // initSTListener == null (L37)
		freshEm.format = null;
		freshEm.setFormat("antlr");
		freshEm.setFormat("antlr"); // pendingDefaultAntlrFormat fast-return (L376)
		// Trigger getLoadedFormat() when format == null && !pendingDefaultAntlrFormat (L183)
		ErrorManager uninitEm = new ErrorManager(emTool);
		assertNull(uninitEm.format);
		try {
			uninitEm.getMessageFormat();
			fail("expected NullPointerException when format is uninitialized");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		// Corrupt .stg populates initSTListener and exercises ErrorManager L412-415 & ErrorFormatLoader.hasInitErrors,
		// and a subsequent valid setFormat("gnu") resets initSTListener without stale-error poisoning.
		ErrorManager errFmtEm = new ErrorManager(emTool);
		ClassLoader prevFmtCl = Thread.currentThread().getContextClassLoader();
		final byte[] brokenStg = "location(file) ::= <<unterminated".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		ClassLoader brokenCl = new ClassLoader(prevFmtCl) {
			@Override
			public java.net.URL getResource(String name) {
				if ("org/antlr/v4/tool/templates/messages/formats/broken_tail.stg".equals(name)) {
					try {
						return new java.net.URL("memory", "localhost", 0, "/broken_tail.stg", new java.net.URLStreamHandler() {
							@Override
							protected java.net.URLConnection openConnection(java.net.URL u) {
								return new java.net.URLConnection(u) {
									@Override public void connect() {}
									@Override public java.io.InputStream getInputStream() {
										return new java.io.ByteArrayInputStream(brokenStg);
									}
								};
							}
						});
					}
					catch (java.io.IOException e) {
						throw new RuntimeException(e);
					}
				}
				return super.getResource(name);
			}
		};
		try (ToolTestSupport.StdCapture cap = ToolTestSupport.captureStd()) {
			Thread.currentThread().setContextClassLoader(brokenCl);
			try {
				errFmtEm.setFormat("broken_tail");
				fail("expected panic Error on initSTListener errors");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}
			finally {
				Thread.currentThread().setContextClassLoader(prevFmtCl);
			}
			assertTrue(ErrorFormatLoader.hasInitErrors(errFmtEm));
			assertTrue(cap.err().contains("ANTLR installation corrupted"));
		}
		errFmtEm.setFormat("gnu");
		assertFalse(ErrorFormatLoader.hasInitErrors(errFmtEm));

		// 4. BuildDependencyGenerator: non-Java target with compile_error_messages (L177) & null outputDir virtual path (L237, L240)
		ErrorQueue depEq = new ErrorQueue();
		Tool pyDepTool = ToolTestSupport.newQuietTool(depEq, "-compile-error-messages", "x.messages");
		Grammar pyDepG = pyDepTool.createGrammar(pyDepTool.parse("PyDep.g4", new ANTLRStringStream(
			"grammar PyDep;\noptions { language = Python3; }\ns : 'a' ;\n")));
		pyDepG.fileName = "PyDep.g4";
		pyDepTool.process(pyDepG, false);
		List<File> pyDepFiles = new BuildDependencyGenerator(pyDepTool, pyDepG).getGeneratedFileList();
		assertNotNull(pyDepFiles);
		for (File f : pyDepFiles) {
			assertFalse("Python3 must not emit Java ErrorMessages file", f.getName().endsWith("ErrorMessages.java"));
		}
		MemoryToolFileSystem memFs = MemoryToolFileSystem.create();
		Tool nullOutDirTool = new Tool(null, memFs) {
			@Override
			public File getOutputDirectory(String fileNameWithPath) {
				return null;
			}
		};
		nullOutDirTool.removeListeners();
		nullOutDirTool.addListener(new ErrorQueue());
		Grammar vDepG = nullOutDirTool.createGrammar(nullOutDirTool.parse("/VDep.g4", new ANTLRStringStream(
			"grammar VDep; s : 'a' ;")));
		vDepG.fileName = "/VDep.g4";
		nullOutDirTool.process(vDepG, false);
		File virtOut = new BuildDependencyGenerator(nullOutDirTool, vDepG).getOutputFile("VDepParser.java");
		assertEquals(new File("VDepParser.java").getPath(), virtOut.getPath());

		// 5. ToolOptionDispatcher: tokenVocab len < 2 & quote mismatch (L290), empty options {} (L317), non-ASSIGN option (L320)
		File fShort = tmp.newFile("OptShort.g4");
		Files.write(fShort.toPath(), "parser grammar OptShort; options { tokenVocab = A; } s : 'a' ;".getBytes("UTF-8"));
		File fEmpty = tmp.newFile("OptEmpty.g4");
		Files.write(fEmpty.toPath(), "grammar OptEmpty; options {} s : 'a' ;".getBytes("UTF-8"));
		File fQuoted = tmp.newFile("OptQuoted.g4");
		Files.write(fQuoted.toPath(), "parser grammar OptQuoted; options { tokenVocab = 'OptEmpty'; } s : 'a' ;".getBytes("UTF-8"));
		Tool optTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		List<GrammarRootAST> sortedOpts = optTool.sortGrammarByTokenVocab(
			Arrays.asList(fShort.getAbsolutePath(), fEmpty.getAbsolutePath(), fQuoted.getAbsolutePath()));
		assertEquals(3, sortedOpts.size());
		GrammarRootAST fakeOptRoot = new GrammarRootAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.GRAMMAR, "grammar"), gJis.tokenStream);
		org.antlr.v4.tool.ast.GrammarAST optsNode = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.OPTIONS, "OPTIONS"));
		optsNode.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "notAssign")));
		fakeOptRoot.addChild(optsNode);
		assertNull(Tool.findOptionValueAST(fakeOptRoot, "tokenVocab"));

		// 6. DirectAltLabelExtractor L145 & DirectRuleIssueChecker L193: throwing AST triggers reportVisitFailure -> getErrorManager()
		ErrorQueue boomEq = new ErrorQueue();
		Tool boomTool = ToolTestSupport.newQuietTool(boomEq);
		GrammarRootAST boomAst = new GrammarRootAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.GRAMMAR, "grammar"), gJis.tokenStream)
		{
			@Override
			public int getChildCount() {
				throw new IllegalStateException("synthetic visit failure");
			}
		};
		Grammar boomG = boomTool.createGrammar(boomTool.parse("Boom.g4", new ANTLRStringStream("grammar Boom; s : 'a' ;")));
		boomG.ast = boomAst;
		Class<?> altFbCls = Class.forName("org.antlr.v4.tool.DirectAltLabelExtractor$LegacyStringLiteralFallback");
		Method altFbM = altFbCls.getDeclaredMethod("collect", GrammarRootAST.class, ErrorManager.class);
		altFbM.setAccessible(true);
		altFbM.invoke(null, boomAst, boomTool.errMgr);
		int errsAfterAlt = boomEq.errors.size();
		assertTrue("expected INTERNAL_ERROR via DirectAltLabelExtractor.getErrorManager()", errsAfterAlt > 0);

		Class<?> ruleFbCls = Class.forName("org.antlr.v4.DirectRuleIssueChecker$LegacyFallback");
		Method ruleFbM = ruleFbCls.getDeclaredMethod("check", Grammar.class, java.util.Map.class, ErrorManager.class);
		ruleFbM.setAccessible(true);
		ruleFbM.invoke(null, boomG, Collections.<String, org.antlr.v4.tool.ast.RuleAST>emptyMap(), boomTool.errMgr);
		assertTrue("expected INTERNAL_ERROR via DirectRuleIssueChecker.getErrorManager()", boomEq.errors.size() > errsAfterAlt);

		// 7. ParameterizedStdMacros: all 5 occupied macro names (L49..L79) + syntheticToken null branches (L93)
		ErrorQueue stdEq = new ErrorQueue();
		Tool stdTool = ToolTestSupport.newQuietTool(stdEq);
		Grammar stdShadow = stdTool.createGrammar(stdTool.parse("StdShadow.g4", new ANTLRStringStream(
			"grammar StdShadow;\n" +
			"options { stdMacros = true; }\n" +
			"wrap<X> : X ;\n" +
			"s : wrap<'a'> delimited separatedNonEmptyList separatedList optTrailingNonEmptyList optTrailingList ;\n" +
			"delimited : 'd' ;\n" +
			"separatedNonEmptyList : 'n' ;\n" +
			"separatedList : 'l' ;\n" +
			"optTrailingNonEmptyList : 'o' ;\n" +
			"optTrailingList : 't' ;\n")));
		stdShadow.fileName = "StdShadow.g4";
		stdTool.process(stdShadow, false);
		assertEquals("user rules shadowing all 5 stdMacros must compile cleanly", 0, stdEq.errors.size());
		assertNotNull(ParameterizedStdMacros.syntheticToken(null, org.antlr.v4.parse.ANTLRParser.ID, "a"));
		Grammar nullAstG = stdTool.createGrammar(stdTool.parse("NullTokG.g4", new ANTLRStringStream("grammar NullTokG; s : 'a' ;")));
		nullAstG.ast.token = null;
		assertNotNull(ParameterizedStdMacros.syntheticToken(nullAstG, org.antlr.v4.parse.ANTLRParser.ID, "b"));
		nullAstG.ast = null;
		assertNotNull(ParameterizedStdMacros.syntheticToken(nullAstG, org.antlr.v4.parse.ANTLRParser.ID, "c"));

		// 8. ParamRuleMangler > 80 char truncation & collision + GrammarParserInterpreter single-alt & overrideDecision mismatch
		java.util.Set<String> occ = new java.util.HashSet<String>();
		ParamRuleMangler mangler = new ParamRuleMangler(occ);
		String longBase = "very_long_parameterized_rule_name_exceeding_eighty_characters_for_truncation_test";
		List<org.antlr.v4.tool.ast.GrammarAST> mArgs = Collections.<org.antlr.v4.tool.ast.GrammarAST>singletonList(
			new org.antlr.v4.tool.ast.TerminalAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID_09_Z")));
		String m1 = mangler.mangleRuleName(longBase, mArgs, "ID_09_Z");
		assertTrue(m1.length() <= ParamRuleMangler.MAX_MANGLED_NAME_LEN);
		occ.add("r__A1");
		String m2 = mangler.mangleRuleName("r", Collections.<org.antlr.v4.tool.ast.GrammarAST>singletonList(
			new org.antlr.v4.tool.ast.TerminalAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "A1"))), "A1");
		assertFalse("collision must append hash suffix", "r__A1".equals(m2));
		assertNotNull(mangler.mangleAltLabel("r", "Alt_09$#"));

		ErrorQueue gpiEq = new ErrorQueue();
		Tool gpiTool = ToolTestSupport.newQuietTool(gpiEq);
		Grammar gpiG = gpiTool.createGrammar(gpiTool.parse("GpiEdge.g4", new ANTLRStringStream(
			"grammar GpiEdge; s : item item ; item : 'a' | 'b' ;")));
		gpiG.fileName = "GpiEdge.g4";
		gpiTool.process(gpiG, false);
		org.antlr.v4.runtime.CommonTokenStream gpiTokens = new org.antlr.v4.runtime.CommonTokenStream(
			gpiG.createLexerInterpreter(org.antlr.v4.runtime.CharStreams.fromString("ab")));
		GrammarParserInterpreter gpi = gpiG.createGrammarParserInterpreter(gpiTokens);
		// Decision 0 is `item : 'a' | 'b'`; set overrideDecision=0 at inputIndex=1 so visit at index=0 misses L211!
		gpi.addDecisionOverride(0, 1, 2);
		assertNotNull(gpi.parse(gpiG.getRule("s").index));
		// Also visitDecisionState on a 1-transition DecisionState (L208 false)
		org.antlr.v4.runtime.atn.BasicBlockStartState oneAlt = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		oneAlt.ruleIndex = 0;
		oneAlt.stateNumber = 0;
		oneAlt.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(gpiG.atn.ruleToStopState[0]));
		assertEquals(1, gpi.visitDecisionState(oneAlt));
	}

	@Test
	public void testIter4ToolIoDispatcherAndErrorManagerClosures() throws Exception {
		// 1. ErrorManager L376: setFormat(null) hits formatName != null false (silence stderr cleanly)
		ErrorQueue emEq = new ErrorQueue();
		Tool emTool = ToolTestSupport.newQuietTool(emEq);
		try (ToolTestSupport.StdCapture cap = ToolTestSupport.captureStd()) {
			emTool.errMgr.setFormat(null);
			assertTrue(cap.err().contains("no such message format file"));
		}

		// 2. BuildDependencyGenerator L177: lexer grammar with -compile-error-messages (!g.isLexer() == false)
		Tool lexDepTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-compile-error-messages", "x.messages");
		Grammar lexDepG = lexDepTool.createGrammar(lexDepTool.parse("LexDep.g4", new ANTLRStringStream(
			"lexer grammar LexDep;\nA : 'a' ;\n")));
		lexDepG.fileName = "LexDep.g4";
		lexDepTool.process(lexDepG, false);
		List<File> lexDepFiles = new BuildDependencyGenerator(lexDepTool, lexDepG).getGeneratedFileList();
		assertNotNull(lexDepFiles);
		for (File f : lexDepFiles) {
			assertFalse(f.getName().endsWith("ErrorMessages.java"));
		}

		// 3. Tool L647 (parser with sempred that ALSO has an indirect left-recursion error in AnalysisPipeline -> getNumErrors() != prevErrors)
		ErrorQueue predErrEq = new ErrorQueue();
		Tool predErrTool = ToolTestSupport.newQuietTool(predErrEq);
		Grammar predErrG = predErrTool.createGrammar(predErrTool.parse("PredErr.g4", new ANTLRStringStream(
			"grammar PredErr;\na : b | {ok()}? 'a' ;\nb : a ;\n")));
		predErrG.fileName = "PredErr.g4";
		predErrTool.process(predErrG, false);
		assertFalse(predErrEq.errors.isEmpty());

		// 4. Tool L697 (single-file sortGrammarByTokenVocab returning null & GrammarASTErrorNode)
		//    + ToolOptionDispatcher L270-271 (2-file sortGrammarByTokenVocab with nonexistent file)
		//    + ToolOptionDispatcher L290 (tokenVocab with leading '\'' and non-quote tail "'abc")
		File validF = tmp.newFile("SortValid.g4");
		Files.write(validF.toPath(), "grammar SortValid; s : 'a' ;".getBytes("UTF-8"));
		Tool sortTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		assertTrue(sortTool.sortGrammarByTokenVocab(Collections.singletonList(
			new File(tmp.getRoot(), "MissingSingle.g4").getAbsolutePath())).isEmpty());
		List<GrammarRootAST> twoSort = sortTool.sortGrammarByTokenVocab(Arrays.asList(
			validF.getAbsolutePath(), new File(tmp.getRoot(), "MissingSecond.g4").getAbsolutePath()));
		assertEquals(1, twoSort.size());

		// GrammarASTErrorNode returned from parseGrammar (Tool L697 & ToolOptionDispatcher L270)
		Tool errNodeTool = new Tool() {
			@Override
			public GrammarRootAST parseGrammar(String fileName) {
				return null;
			}
		};
		errNodeTool.removeListeners();
		errNodeTool.addListener(new ErrorQueue());
		assertTrue(errNodeTool.sortGrammarByTokenVocab(Collections.singletonList("a.g4")).isEmpty());

		// TokenVocab with leading '\'' and different last char ("'unclosed") -> ToolOptionDispatcher L290!
		final GrammarRootAST fakeQuoteRoot = sortTool.parse("Fq.g4", new ANTLRStringStream(
			"parser grammar Fq; options { tokenVocab = X; } s : 'a' ;"));
		org.antlr.v4.tool.ast.GrammarAST tvVal = Tool.findOptionValueAST(fakeQuoteRoot, "tokenVocab");
		tvVal.token = new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "'unclosed");
		Tool fakeQuoteTool = new Tool() {
			@Override
			public GrammarRootAST parseGrammar(String fileName) {
				return "Fq.g4".equals(fileName) ? fakeQuoteRoot : sortTool.parseGrammar(fileName);
			}
		};
		fakeQuoteTool.removeListeners();
		fakeQuoteTool.addListener(new ErrorQueue());
		assertEquals(2, fakeQuoteTool.sortGrammarByTokenVocab(Arrays.asList("Fq.g4", validF.getAbsolutePath())).size());

		// 5. Tool L793 (loadImportedGrammar on real filesystem: syntax-error import & parse returning null)
		File impDir = tmp.newFolder("impReal");
		File badImp = new File(impDir, "BadImp.g4");
		Files.write(badImp.toPath(), "grammar BadImp; s : ;;; ???".getBytes("UTF-8"));
		File okImp = new File(impDir, "OkImp.g4");
		Files.write(okImp.toPath(), "grammar OkImp; r : 'a' ;".getBytes("UTF-8"));
		Tool realImpTool = ToolTestSupport.newQuietTool(new ErrorQueue(), "-lib", impDir.getAbsolutePath());
		Grammar hostReal = realImpTool.createGrammar(realImpTool.parse("HostR.g4", new ANTLRStringStream(
			"grammar HostR; import BadImp; s : 'a' ;")));
		hostReal.fileName = new File(impDir, "HostR.g4").getAbsolutePath();
		assertNull(realImpTool.loadImportedGrammar(hostReal,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "BadImp"))));

		Tool nullParseRealTool = new Tool(new String[] { "-lib", impDir.getAbsolutePath() }) {
			@Override
			public GrammarRootAST parse(String fileName, org.antlr.runtime.CharStream in) {
				return null;
			}
		};
		nullParseRealTool.removeListeners();
		nullParseRealTool.addListener(new ErrorQueue());
		assertNull(nullParseRealTool.loadImportedGrammar(hostReal,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "OkImp"))));

		Tool errLogRealTool = new Tool(new String[] { "-lib", impDir.getAbsolutePath() }) {
			@Override
			public GrammarRootAST parse(String fileName, org.antlr.runtime.CharStream in) {
				GrammarRootAST r = super.parse(fileName, in);
				errMgr.toolError(ErrorType.INTERNAL_ERROR, "synthetic parse error");
				return r;
			}
		};
		errLogRealTool.removeListeners();
		errLogRealTool.addListener(new ErrorQueue());
		assertNull(errLogRealTool.loadImportedGrammar(hostReal,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "OkImp"))));

		// 6. ToolIoSupport L85 (absolute path with inputDirectory != null & relative path with inputDirectory == null),
		//    L118 (VFS loadImportedGrammar with syntax error & parse returning null),
		//    L225 (generateATNs when ruleToStartState[r.index] == null -> dot == null)
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		vfs.createDirectories("/in");
		vfs.putText("/in/Rel.g4", "grammar Rel; s : 'a' ;");
		vfs.putText("/Abs.g4", "grammar Abs; s : 'a' ;");
		vfs.putText("/in/BadVfsImp.g4", "grammar BadVfsImp; s : ;;; ???");
		vfs.putText("/in/OkVfsImp.g4", "grammar OkVfsImp; r : 'a' ;");
		Tool vfsTool = new Tool(new String[] { "-lib", "/in" }, vfs);
		vfsTool.removeListeners();
		vfsTool.addListener(new ErrorQueue());
		vfsTool.inputDirectory = new File("/in");
		assertNotNull(vfsTool.parseGrammar("/Abs.g4")); // isAbsolute == true with inputDirectory != null -> L85!
		vfsTool.inputDirectory = null;
		assertNotNull(vfsTool.parseGrammar("in/Rel.g4")); // isAbsolute == false with inputDirectory == null -> L85!

		Grammar hostVfs = vfsTool.createGrammar(vfsTool.parse("/in/HostV.g4", new ANTLRStringStream(
			"grammar HostV; s : 'a' ;")));
		hostVfs.fileName = "/in/HostV.g4";
		assertNull(vfsTool.loadImportedGrammar(hostVfs,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "BadVfsImp"))));

		Tool nullParseVfsTool = new Tool(new String[] { "-lib", "/in" }, vfs) {
			@Override
			public GrammarRootAST parse(String fileName, org.antlr.runtime.CharStream in) {
				return null;
			}
		};
		nullParseVfsTool.removeListeners();
		nullParseVfsTool.addListener(new ErrorQueue());
		assertNull(nullParseVfsTool.loadImportedGrammar(hostVfs,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "OkVfsImp"))));

		Tool errLogVfsTool = new Tool(new String[] { "-lib", "/in" }, vfs) {
			@Override
			public GrammarRootAST parse(String fileName, org.antlr.runtime.CharStream in) {
				GrammarRootAST r = super.parse(fileName, in);
				errMgr.toolError(ErrorType.INTERNAL_ERROR, "synthetic vfs parse error");
				return r;
			}
		};
		errLogVfsTool.removeListeners();
		errLogVfsTool.addListener(new ErrorQueue());
		assertNull(errLogVfsTool.loadImportedGrammar(hostVfs,
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "OkVfsImp"))));

		// ToolIoSupport L225: generateATNs with null ruleToStartState[0] -> dotGenerator.getDOT returns null
		vfsTool.process(hostVfs, false);
		int entriesBeforeDot = vfs.getEntryCount();
		hostVfs.atn.ruleToStartState[0] = null;
		vfsTool.generateATNs(hostVfs);
		assertEquals("Null start state must prevent writing any .dot file to VFS",
			entriesBeforeDot, vfs.getEntryCount());
		assertFalse(vfs.exists("/in/HostV.s.dot"));
	}
}
