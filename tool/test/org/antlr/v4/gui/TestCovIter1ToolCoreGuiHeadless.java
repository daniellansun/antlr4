/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.atn.DecisionInfo;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Tree;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.swing.JPanel;
import java.awt.HeadlessException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

/**
 * Headless-safe coverage tests for {@link Interpreter}, {@link PostScriptDocument},
 * {@link GraphicsSupport}, {@link TreeViewer}, and {@link Trees}.
 */
public class TestCovIter1ToolCoreGuiHeadless {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private File writeFile(String name, String content) throws Exception {
		File f = tmp.newFile(name);
		Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return f;
	}

	@Test
	public void testInterpreterCliArgParsingEdgeCasesAndUsage() throws Exception {
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		PrintStream out = new PrintStream(outBuf, true, "UTF-8");
		PrintStream err = new PrintStream(errBuf, true, "UTF-8");

		// Null / short / null-element args -> printUsage() and interp() returns null
		assertNull(new Interpreter(null, out, err).interp());
		assertNull(new Interpreter(new String[] { "OnlyOne.g4" }, out, err).interp());
		assertNull(new Interpreter(new String[] { null, "s" }, out, err).interp());
		assertNull(new Interpreter(new String[] { "G.g4", null }, out, err).interp());
		assertTrue(errBuf.toString("UTF-8").contains("startRuleName"));

		// Two grammars with missing or null start rule -> clearGrammarTargets + printUsage
		errBuf.reset();
		assertNull(new Interpreter(new String[] { "P.g4", "L.g4" }, out, err).interp());
		assertNull(new Interpreter(new String[] { "P.g4", "L.g4", null }, out, err).interp());
		assertTrue(errBuf.toString("UTF-8").contains("Omitting input-filename"));

		// Missing -encoding argument -> parseFlag returns -1 -> clearGrammarTargets -> interp() returns null
		errBuf.reset();
		assertNull(new Interpreter(new String[] { "G.g4", "s", "-encoding" }, out, err).interp());
		assertTrue(errBuf.toString("UTF-8").contains("missing encoding"));

		errBuf.reset();
		assertNull(new Interpreter(new String[] { "G.g4", "s", "-encoding", null }, out, err).interp());
		assertTrue(errBuf.toString("UTF-8").contains("missing encoding"));

		// -profile missing / null / next-is-flag / missing .csv suffix, null flag, empty input name, unknown option
		errBuf.reset();
		File gFile = writeFile("Simple.g4", "grammar Simple; s : ID ; ID : [a-z]+ ;");
		File inFile = writeFile("in.txt", "abc");
		File nonCsvProf = new File(tmp.getRoot(), "prof.txt");
		Interpreter interp = new Interpreter(
			new String[] {
				gFile.getAbsolutePath(), "s",
				null,
				"",
				"-profile",
				"-profile", null,
				"-profile", "-tree",
				"-profile", nonCsvProf.getAbsolutePath(),
				"-encoding", "UTF-8",
				"-unknownFlag",
				inFile.getAbsolutePath()
			}, out, err);
		ParseInfo info = interp.interp();
		assertNotNull(info);
		assertTrue(nonCsvProf.exists());
		String errText = errBuf.toString("UTF-8");
		assertTrue(errText.contains("missing CSV filename"));
		assertTrue(errText.contains("warning: missing '.csv' suffix"));
		assertTrue(errText.contains("unknown option: -unknownFlag"));
		assertTrue("outBuf=" + outBuf.toString("UTF-8") + " errBuf=" + errText,
			outBuf.toString("UTF-8").contains("(s:1 abc)"));

		// Also test -profile as final argument (index >= args.length)
		errBuf.reset();
		new Interpreter(new String[] { gFile.getAbsolutePath(), "s", "-profile" }, out, err);
		assertTrue(errBuf.toString("UTF-8").contains("missing CSV filename"));

		// Default constructors (null out/err fall back to System.out/System.err; 1-arg ctor)
		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		ByteArrayOutputStream capOut = new ByteArrayOutputStream();
		ByteArrayOutputStream capErr = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(capOut, true, "UTF-8"));
			System.setErr(new PrintStream(capErr, true, "UTF-8"));
			assertNull(new Interpreter(new String[0]).interp());
			assertNull(new Interpreter(new String[0], null, null).interp());
		}
		finally {
			System.setOut(origOut);
			System.setErr(origErr);
		}
		assertTrue(capErr.toString("UTF-8").contains("startRuleName"));
	}

	@Test
	public void testInterpreterSplitGrammarSwapStdinDiagnosticsGuiAndMain() throws Exception {
		// Split grammar passed in Lexer-first order triggers parser/lexer filename swap
		File lexFile = writeFile("SwapLexer.g4",
			"lexer grammar SwapLexer;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		File parserFile = writeFile("SwapParser.g4",
			"parser grammar SwapParser;\n" +
			"options { tokenVocab = SwapLexer; }\n" +
			"s : ID ;\n");
		File inFile = writeFile("swap.in", "hello");

		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		PrintStream out = new PrintStream(outBuf, true, "UTF-8");
		PrintStream err = new PrintStream(errBuf, true, "UTF-8");

		// Pass Lexer first, Parser second, omit inputFileName to read from System.in
		InputStream origIn = System.in;
		try {
			System.setIn(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));
			Interpreter stdinInterp = new Interpreter(
				new String[] { lexFile.getAbsolutePath(), parserFile.getAbsolutePath(), "s", "-tokens", "-tree" },
				out, err);
			ParseInfo info = stdinInterp.interp();
			assertNull(info); // -profile not enabled
			assertTrue(outBuf.toString("UTF-8").contains("(s:1 hello)"));
		}
		finally {
			System.setIn(origIn);
		}

		// Grammar with a warning (unknown option) exercises diagnostic listener warning/error callbacks
		File warnGrammar = writeFile("WarnG.g4",
			"grammar WarnG;\n" +
			"options { bogusOpt = 1; }\n" +
			"s : ID ;\n" +
			"ID : [a-z]+ ;\n");
		errBuf.reset();
		Interpreter warnInterp = new Interpreter(
			new String[] { warnGrammar.getAbsolutePath(), "s", inFile.getAbsolutePath() }, out, err);
		assertNull(warnInterp.interp());
		assertFalse(errBuf.toString("UTF-8").isEmpty());

		// -gui and Trees.inspect: handle both headless (assert HeadlessException in cause chain) and non-headless desktops
		if (java.awt.GraphicsEnvironment.isHeadless()) {
			Interpreter guiInterp = new Interpreter(
				new String[] { warnGrammar.getAbsolutePath(), "s", "-gui", inFile.getAbsolutePath() }, out, err);
			assertNull(guiInterp.interp());

			java.util.concurrent.Future<javax.swing.JDialog> inspectFuture =
				Trees.inspect(new TerminalNodeImpl(new CommonToken(1, "leaf")), (org.antlr.v4.runtime.Parser) null);
			try {
				inspectFuture.get();
				fail("Expected ExecutionException wrapping HeadlessException");
			}
			catch (java.util.concurrent.ExecutionException expected) {
				boolean sawHeadless = false;
				for (Throwable t = expected.getCause(); t != null; t = t.getCause()) {
					if (t instanceof HeadlessException) {
						sawHeadless = true;
						break;
					}
				}
				assertTrue("Expected HeadlessException in cause chain, got: " + expected.getCause(), sawHeadless);
			}
		}
		else {
			java.util.concurrent.Future<javax.swing.JDialog> inspectFuture =
				Trees.inspect(new TerminalNodeImpl(new CommonToken(1, "leaf")), (org.antlr.v4.runtime.Parser) null);
			final javax.swing.JDialog dialog = inspectFuture.get();
			assertNotNull(dialog);
			javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
				@Override
				public void run() {
					dialog.dispose();
				}
			});
		}

		// Missing input file throws NoSuchFileException and prints diagnostic
		errBuf.reset();
		File missing = new File(tmp.getRoot(), "does-not-exist.txt");
		try {
			new Interpreter(new String[] { warnGrammar.getAbsolutePath(), "s", missing.getAbsolutePath() }, out, err).interp();
			fail("Expected NoSuchFileException");
		}
		catch (NoSuchFileException expected) {
			assertTrue(errBuf.toString("UTF-8").contains("Can't find input file"));
		}

		// getValue default column branch ("n/a")
		assertEquals("n/a", Interpreter.getValue(new DecisionInfo(0), new String[] { "s" }, 0, 99));

		// main() happy path (valid grammar & input; does not call System.exit)
		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		ByteArrayOutputStream mainOut = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(mainOut, true, "UTF-8"));
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			Interpreter.main(new String[] {
				lexFile.getAbsolutePath(), parserFile.getAbsolutePath(), "s", "-tree", inFile.getAbsolutePath()
			});
		}
		finally {
			System.setOut(origOut);
			System.setErr(origErr);
		}
		assertTrue(mainOut.toString("UTF-8").contains("(s:1 hello)"));
	}

	@Test
	public void testPostScriptEscapingGraphicsSupportAndHeadlessTreeViewer() throws Exception {
		// PostScriptDocument escaping of \, (, and )
		PostScriptDocument ps = new PostScriptDocument();
		ps.text("a\\b(c)d", 10.0, 20.0);
		String doc = ps.getPS();
		assertTrue("Expected escaped PS text, got: " + doc, doc.contains("(a\\\\b\\(c\\)d) show"));

		// GraphicsSupport.saveImage: oversized component triggers scaling to imageable page size (.ps and .eps)
		JPanel bigPanel = new JPanel();
		bigPanel.setBounds(0, 0, 2000, 2000);
		bigPanel.setSize(2000, 2000);
		File psOut = new File(tmp.getRoot(), "scaled.ps");
		File epsOut = new File(tmp.getRoot(), "scaled.eps");
		File badImgOut = new File(tmp.getRoot(), "unsupported.unknownfmt");
		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		ByteArrayOutputStream capErr = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			System.setErr(new PrintStream(capErr, true, "UTF-8"));
			GraphicsSupport.saveImage(bigPanel, psOut.getAbsolutePath());
			GraphicsSupport.saveImage(bigPanel, epsOut.getAbsolutePath());
			assertTrue(psOut.length() > 0);
			assertTrue(epsOut.length() > 0);

			JPanel smallPanel = new JPanel();
			smallPanel.setBounds(0, 0, 20, 20);
			smallPanel.setSize(20, 20);
			GraphicsSupport.saveImage(smallPanel, badImgOut.getAbsolutePath());
		}
		finally {
			System.setOut(origOut);
			System.setErr(origErr);
		}
		assertTrue(capErr.toString("UTF-8").contains("Now imager for unknownfmt"));

		// TreeViewer headless-safe paths: setTree(null), highlightedNodes == null, failed empty ParserRuleContext
		TreeViewer tv = new TreeViewer(Arrays.asList("r0"), null);
		tv.setTree(null);
		tv.removeHighlightedNodes(Collections.<Tree>emptyList());
		assertEquals(-1, tv.getHighlightedNodeIndex(new TerminalNodeImpl(new CommonToken(1, "x"))));

		// Failed rule context where stop.tokenIndex < start.tokenIndex
		ParserRuleContext failedCtx = new ParserRuleContext() {
			@Override
			public int getRuleIndex() {
				return 0;
			}
		};
		CommonToken startTok = new CommonToken(1, "a");
		startTok.setTokenIndex(5);
		CommonToken stopTok = new CommonToken(1, "b");
		stopTok.setTokenIndex(4);
		failedCtx.start = startTok;
		failedCtx.stop = stopTok;
		failedCtx.exception = new RecognitionException("err", null, null, failedCtx) { };
		TreeViewer tvFailed = new TreeViewer(Arrays.asList("r0"), failedCtx);
		tvFailed.setBounds(0, 0, 200, 200);
		tvFailed.setSize(200, 200);
		java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(200, 200, java.awt.image.BufferedImage.TYPE_INT_RGB);
		tvFailed.paint(bi.getGraphics());

		// Trees.save (3-arg and 5-arg) with parser == null
		File treePs = new File(tmp.getRoot(), "nullparser.ps");
		Trees.save(new TerminalNodeImpl(new CommonToken(1, "leaf")), (org.antlr.v4.runtime.Parser) null, treePs.getAbsolutePath());
		assertTrue(treePs.exists() && treePs.length() > 0);
		File treePs2 = new File(tmp.getRoot(), "nullparser5.ps");
		Trees.save(new TerminalNodeImpl(new CommonToken(1, "leaf")), (org.antlr.v4.runtime.Parser) null, treePs2.getAbsolutePath(), "Helvetica", 12);
		assertTrue(treePs2.exists() && treePs2.length() > 0);
	}

	/** Minimal standalone Lexer for exercising {@link TestRig} direct lexer-class loading without "Lexer" suffix. */
	public static final class DummyTestRigLexer extends org.antlr.v4.runtime.Lexer {
		public DummyTestRigLexer(org.antlr.v4.runtime.CharStream input) {
			super(input);
		}

		@Override
		public org.antlr.v4.runtime.Token nextToken() {
			return getTokenFactory().create(Token.EOF, "<EOF>");
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "T" };
		}

		@Override
		public String getGrammarFileName() {
			return "DummyTestRigLexer.g4";
		}

		@Override
		public org.antlr.v4.runtime.atn.ATN getATN() {
			return null;
		}
	}

	@Test
	public void testTestRigDirectLexerFallbackStdinAndMultiFile() throws Exception {
		String lexerClassName = DummyTestRigLexer.class.getName();
		File f1 = writeFile("tr1.txt", "a");
		File f2 = writeFile("tr2.txt", "b");

		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		InputStream origIn = System.in;
		ByteArrayOutputStream capErr = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			System.setErr(new PrintStream(capErr, true, "UTF-8"));

			// 1. No input files -> reads from System.in (lines 160, 182-184)
			System.setIn(new ByteArrayInputStream("hi".getBytes(StandardCharsets.UTF_8)));
			new TestRig(new String[] { lexerClassName, "tokens", "-tokens" }).process();

			// 2. Multiple input files -> prints each filename to System.err (line 189)
			new TestRig(new String[] { lexerClassName, "tokens", f1.getAbsolutePath(), f2.getAbsolutePath() }).process();
		}
		finally {
			System.setIn(origIn);
			System.setOut(origOut);
			System.setErr(origErr);
		}
		assertTrue(capErr.toString("UTF-8").contains("tr1.txt"));
		assertTrue(capErr.toString("UTF-8").contains("tr2.txt"));
	}
}
