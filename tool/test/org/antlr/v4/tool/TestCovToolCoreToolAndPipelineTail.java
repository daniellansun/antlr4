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
		deadAtn.addState(deadStart); deadAtn.addState(deadStop); deadAtn.addState(deadMid);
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
}
