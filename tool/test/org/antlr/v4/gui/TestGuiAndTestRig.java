/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenFactory;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.DecisionInfo;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarInterpreterRuleContext;
import org.antlr.v4.tool.GrammarParserInterpreter;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.junit.Test;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated headless-safe tests for the {@code org.antlr.v4.gui} package:
 * {@link Interpreter}, {@link TestRig}, {@link TreeViewer}, {@link Trees},
 * {@link TreePostScriptGenerator}, {@link TreeLayoutAdaptor},
 * {@link PostScriptDocument}, {@link GraphicsSupport},
 * {@link BasicFontMetrics}, {@link SystemFontMetrics},
 * {@link JFileChooserConfirmOverwrite}, and {@link GrammarParserInterpreter}.
 */
public class TestGuiAndTestRig extends BaseTest {

	public static final class DummyTestRigLexer extends Lexer {
		public DummyTestRigLexer(CharStream input) { super(input); }
		@Override public Token nextToken() { return getTokenFactory().create(Token.EOF, "<EOF>"); }
		@Override public String[] getRuleNames() { return new String[] { "T" }; }
		@Override public String getGrammarFileName() { return "DummyTestRigLexer.g4"; }
		@Override public ATN getATN() { return null; }
	}

	private static final class DummyFontMetrics extends BasicFontMetrics {
		DummyFontMetrics() {
			maxCharHeight = 1000;
			widths['m'] = 500;
			widths['a'] = 400;
		}
	}

	private static ParseTree sampleTree() throws Exception {
		Grammar g = new Grammar("grammar T;\ns : e ('+' e)* ;\ne : ID ;\nID : [a-z]+ ;\nWS : [ \\n]+ -> skip ;\n", SILENT);
		LexerInterpreter lex = g.implicitLexer.createLexerInterpreter(CharStreams.fromString("a + b"));
		ParserInterpreter parser = g.createParserInterpreter(new CommonTokenStream(lex));
		parser.setBuildParseTree(true);
		ParseTree tree = parser.parse(g.getRule("s").index);
		assertNotNull(tree);
		return tree;
	}

	@Test
	public void testTreeViewerPaintPostScriptLayoutFontsAndGraphicsSupport() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		ParseTree tree = sampleTree();
		List<String> ruleNames = Arrays.asList("s", "e");

		// 1. TreeViewer paint (curved/straight, highlighted, error node, failed empty context, null tree, parented scale)
		CommonToken start = new CommonToken(1, "rule\nname");
		start.setTokenIndex(0);
		CommonToken stop = new CommonToken(1, "end");
		stop.setTokenIndex(4);
		ParserRuleContext root = new ParserRuleContext() { @Override public int getRuleIndex() { return 0; } };
		root.start = start;
		root.stop = stop;
		TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(2, "ID"));
		ErrorNodeImpl errNode = new ErrorNodeImpl(new CommonToken(Token.INVALID_TYPE, "<missing>"));
		ParserRuleContext failed = new ParserRuleContext() { @Override public int getRuleIndex() { return 1; } };
		CommonToken fs = new CommonToken(3, "z");
		fs.setTokenIndex(5);
		CommonToken fe = new CommonToken(3, "z");
		fe.setTokenIndex(1);
		failed.start = fs;
		failed.stop = fe;
		failed.exception = new RecognitionException("matched nothing", null, null, failed) { };
		root.addChild(leaf);
		root.addChild(errNode);
		root.addChild(failed);

		TreeViewer tv = new TreeViewer(Arrays.asList("r", "id"), root);
		tv.setTreeTextProvider(new TreeViewer.DefaultTreeTextProvider(Arrays.asList("r", "id")));
		tv.setFontName("Dialog");
		tv.setFontSize(12);
		tv.setFont(new Font("Dialog", Font.PLAIN, 12));
		tv.setArcSize(4);
		assertEquals(4, tv.getArcSize());
		tv.setBoxColor(Color.WHITE);
		assertEquals(Color.WHITE, tv.getBoxColor());
		tv.setBorderColor(Color.BLACK);
		assertEquals(Color.BLACK, tv.getBorderColor());
		tv.setTextColor(Color.BLUE);
		assertEquals(Color.BLUE, tv.getTextColor());
		tv.setHighlightedBoxColor(Color.YELLOW);
		assertEquals(Color.YELLOW, tv.getHighlightedBoxColor());
		tv.setUseCurvedEdges(true);
		assertTrue(tv.getUseCurvedEdges());
		tv.addHighlightedNodes(Collections.<Tree>singletonList(leaf));
		tv.setScale(1.5);
		assertEquals(1.5, tv.getScale(), 0.001);
		tv.setScale(0);
		assertEquals(1.0, tv.getScale(), 0.001);
		JPanel parent = new JPanel();
		parent.add(tv);
		tv.setScale(1.1);
		assertSame(parent, tv.getParent());

		int w = Math.max(40, tv.getPreferredSize().width), h = Math.max(40, tv.getPreferredSize().height);
		tv.setSize(w, h);
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g2 = img.createGraphics();
		g2.setColor(Color.WHITE);
		g2.fillRect(0, 0, w, h);
		tv.paint(g2);
		g2.dispose();
		int ink = 0;
		for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (img.getRGB(x, y) != Color.WHITE.getRGB()) ink++;
		assertTrue("expected non-white pixels, ink=" + ink, ink > 20);

		tv.removeHighlightedNodes(Collections.<Tree>singletonList(leaf));
		tv.removeHighlightedNodes(Collections.<Tree>singletonList(root));
		tv.setUseCurvedEdges(false);
		tv.setBoxColor(null);
		tv.setBorderColor(null);
		Graphics2D g3 = img.createGraphics();
		tv.paint(g3);
		g3.dispose();
		assertNotNull(tv.getTreeTextProvider().getText(root));
		assertNotNull(tv.getTreeTextProvider().getText(errNode));
		assertTrue(tv.getTreeTextProvider().getText(leaf).contains("ID"));

		tv.setTree(null);
		Graphics2D g4 = img.createGraphics();
		tv.paint(g4);
		g4.dispose();
		TreeViewer nullTv = new TreeViewer(Collections.singletonList("r0"), null);
		nullTv.removeHighlightedNodes(Collections.<Tree>emptyList());
		assertEquals(-1, nullTv.getHighlightedNodeIndex(leaf));
		tv.setTree(tree);
		File tvPng = new File(dir, "tree.png");
		if (GraphicsEnvironment.isHeadless()) {
			try {
				tv.save(tvPng.getAbsolutePath());
				fail("Expected HeadlessException");
			}
			catch (java.awt.HeadlessException expected) { assertNotNull(expected); }
		}
		else {
			tv.save(tvPng.getAbsolutePath());
			assertTrue(tvPng.isFile() && tvPng.length() > 0);
		}
		ToolTestSupport.verifyDialogOpen(tv.open());

		// 2. TreePostScriptGenerator (including ErrorNode highlight), PostScriptDocument, Trees helpers, GraphicsSupport
		TreePostScriptGenerator psgen = new TreePostScriptGenerator(ruleNames, tree);
		assertTrue(psgen.getPS().length() > 0);
		assertNotNull(psgen.getTreeTextProvider());
		psgen.setTreeTextProvider(new TreeViewer.DefaultTreeTextProvider(ruleNames));
		assertNotNull(new TreePostScriptGenerator(ruleNames, tree, "Helvetica", 14).getPS());
		assertTrue(new TreePostScriptGenerator(Arrays.asList("r", "id"), root).getPS().length() > 0);
		assertNotNull(Trees.getPS(tree, ruleNames));
		assertNotNull(Trees.getPS(tree, ruleNames, "Courier", 10));
		File f1 = new File(dir, "t1.ps"), f2 = new File(dir, "t2.ps"), f3 = new File(dir, "t3.ps"), f4 = new File(dir, "t4.ps");
		Trees.writePS(tree, ruleNames, f1.getAbsolutePath());
		Trees.writePS(tree, ruleNames, f2.getAbsolutePath(), "Helvetica", 12);
		Trees.save(tree, (Parser) null, f3.getAbsolutePath());
		Trees.save(tree, (Parser) null, f4.getAbsolutePath(), "Dialog", 11);
		assertTrue(f1.length() > 0 && f2.length() > 0 && f3.length() > 0 && f4.length() > 0);
		assertNotNull(Trees.toStringTree(tree, new TreeViewer.DefaultTreeTextProvider(ruleNames)));
		assertEquals("null", Trees.toStringTree(null, new TreeViewer.DefaultTreeTextProvider(ruleNames)));
		ToolTestSupport.verifyDialogOpen(Trees.inspect(leaf, (Parser) null));

		PostScriptDocument ps = new PostScriptDocument();
		ps.boundingBox(200, 100);
		ps.line(0, 0, 10, 10);
		ps.rect(1, 1, 20, 20);
		ps.highlight(2, 2, 5, 5);
		ps.lineWidth(1.5);
		ps.text("a\\b(c)d", 10.0, 20.0);
		assertTrue(ps.getPS().contains("(a\\\\b\\(c\\)d) show"));
		assertTrue(ps.getWidth('A') > 0 && ps.getWidth("AB") > ps.getWidth('A') && ps.getLineHeight() > 0 && ps.getFontSize() > 0);
		ps.close();
		assertNotNull(ps.getPS());
		assertNotNull(new PostScriptDocument("Helvetica", 12).getPS());

		new GraphicsSupport();
		JPanel bigPanel = new JPanel();
		bigPanel.setBounds(0, 0, 2000, 2000);
		bigPanel.setSize(2000, 2000);
		JPanel tallPanel = new JPanel();
		tallPanel.setBounds(0, 0, 40, 2000);
		tallPanel.setSize(40, 2000);
		JPanel smallPanel = new JPanel();
		smallPanel.setPreferredSize(new Dimension(40, 20));
		smallPanel.setSize(40, 20);
		File gsPng = new File(dir, "panel.png"), gsPs = new File(dir, "scaled.ps"), gsPsSm = new File(dir, "small.ps"),
			gsPsTall = new File(dir, "tall.ps"), gsEps = new File(dir, "scaled.eps"), gsBad = new File(dir, "bad.unknownfmt");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			GraphicsSupport.saveImage(smallPanel, gsPng.getAbsolutePath());
			GraphicsSupport.saveImage(bigPanel, gsPs.getAbsolutePath());
			GraphicsSupport.saveImage(smallPanel, gsPsSm.getAbsolutePath());
			GraphicsSupport.saveImage(tallPanel, gsPsTall.getAbsolutePath());
			GraphicsSupport.saveImage(bigPanel, gsEps.getAbsolutePath());
			GraphicsSupport.saveImage(smallPanel, gsBad.getAbsolutePath());
			assertTrue(std.err().contains("Now imager for unknownfmt"));
		}
		assertTrue(gsPng.length() > 0 && gsPs.length() > 0 && gsPsSm.length() > 0 && gsEps.length() > 0);
	}

	@Test
	public void testTreeLayoutAdaptorSvgHelpersAndFontMetrics() throws Exception {
		ParseTree tree = sampleTree();
		List<String> ruleNames = Arrays.asList("s", "e");
		TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(2, "ID"));
		TreeViewer tv = new TreeViewer(ruleNames, tree);

		// TreeLayoutAdaptor iterators, TreeViewer SVG/internal helpers, FontMetrics
		TreeLayoutAdaptor ad = new TreeLayoutAdaptor(tree);
		assertSame(tree, ad.getRoot());
		assertFalse(ad.isLeaf(tree));
		assertNotNull(ad.getFirstChild(tree));
		assertNotNull(ad.getLastChild(tree));
		assertTrue(ad.isChildOfParent(tree.getChild(0), tree));
		assertFalse(ad.isChildOfParent(tree, tree));
		int fc = 0, rc = 0;
		for (Tree c : ad.getChildren(tree)) {
			assertNotNull(c);
			fc++;
		}
		for (Tree c : ad.getChildrenReverse(tree)) {
			assertNotNull(c);
			rc++;
		}
		assertEquals(fc, rc);
		for (Iterator<Tree> it : Arrays.asList(ad.getChildren(tree).iterator(), ad.getChildrenReverse(tree).iterator())) {
			while (it.hasNext()) it.next();
			try {
				it.next();
				fail();
			}
			catch (NoSuchElementException expected) { }
		}
		for (Iterator<Tree> it : Arrays.asList(ad.getChildren(tree).iterator(), ad.getChildrenReverse(tree).iterator())) {
			it.next();
			try {
				it.remove();
				fail();
			}
			catch (UnsupportedOperationException expected) { }
		}
		assertTrue(new TreeLayoutAdaptor(leaf).isLeaf(leaf));

		// TreeViewer SVG generation, TreeNodeWrapper, EmptyIcon
		tv.setRuleNames(ruleNames);
		assertNotNull(tv.getTreeLayoutAdaptor(tree));
		tv.text(new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB).createGraphics(), "x", 0, 0);
		java.io.StringWriter sw = new java.io.StringWriter();
		Method ge = TreeViewer.class.getDeclaredMethod("generateEdges", java.io.Writer.class, Tree.class);
		ge.setAccessible(true);
		ge.invoke(tv, sw, tree);
		Method gb = TreeViewer.class.getDeclaredMethod("generateBox", java.io.Writer.class, Tree.class);
		gb.setAccessible(true);
		gb.invoke(tv, sw, tree);
		Method psvg = TreeViewer.class.getDeclaredMethod("paintSVG", java.io.Writer.class);
		psvg.setAccessible(true);
		psvg.invoke(tv, sw);
		assertTrue(sw.toString().contains("<rect") && sw.toString().contains("<text"));
		Method mLine = TreeViewer.class.getDeclaredMethod("line", String.class, String.class, String.class, String.class, String.class);
		mLine.setAccessible(true);
		assertNotNull(mLine.invoke(null, "0", "0", "1", "1", "s"));
		Method mRect = TreeViewer.class.getDeclaredMethod("rect", String.class, String.class, String.class, String.class, String.class, String.class);
		mRect.setAccessible(true);
		assertNotNull(mRect.invoke(null, "0", "0", "1", "1", "s", ""));
		Method mText = TreeViewer.class.getDeclaredMethod("text", String.class, String.class, String.class, String.class);
		mText.setAccessible(true);
		assertNotNull(mText.invoke(null, "0", "0", "s", "hi"));
		Method mGenF = TreeViewer.class.getDeclaredMethod("generateNonExistingFile", String.class);
		mGenF.setAccessible(true);
		assertNotNull(mGenF.invoke(null, ".svg"));
		Class<?> wrapCls = Class.forName("org.antlr.v4.gui.TreeViewer$TreeNodeWrapper");
		java.lang.reflect.Constructor<?> wCtor = wrapCls.getDeclaredConstructor(Tree.class, TreeViewer.class);
		wCtor.setAccessible(true);
		Object wn = wCtor.newInstance(tree, tv);
		assertNotNull(wn.toString());
		Method mFill = TreeViewer.class.getDeclaredMethod("fillTree", wrapCls, Tree.class, TreeViewer.class);
		mFill.setAccessible(true);
		mFill.invoke(null, wn, tree, tv);
		mFill.invoke(null, wn, null, tv);
		Class<?> emptyCls = Class.forName("org.antlr.v4.gui.TreeViewer$EmptyIcon");
		java.lang.reflect.Constructor<?> eCtor = emptyCls.getDeclaredConstructor();
		eCtor.setAccessible(true);
		Object icon = eCtor.newInstance();
		Method mIw = emptyCls.getMethod("getIconWidth");
		mIw.setAccessible(true);
		assertEquals(0, mIw.invoke(icon));
		Method mIh = emptyCls.getMethod("getIconHeight");
		mIh.setAccessible(true);
		assertEquals(0, mIh.invoke(icon));
		Method mPi = emptyCls.getMethod("paintIcon", java.awt.Component.class, java.awt.Graphics.class, int.class, int.class);
		mPi.setAccessible(true);
		mPi.invoke(icon, null, null, 0, 0);

		DummyFontMetrics fm = new DummyFontMetrics();
		assertEquals(4.0, fm.getWidth('a', 10), 0.001);
		assertEquals(0.5, fm.getWidth('\u0100', 10), 0.001);
		assertEquals(9.0, fm.getWidth("am", 10), 0.001);
		assertEquals(10.0, fm.getLineHeight(10), 0.001);
		SystemFontMetrics sfm = new SystemFontMetrics("Dialog");
		assertTrue(sfm.getWidth("test", 12) > 0 && sfm.getLineHeight(12) > 0);
	}

	@Test
	public void testInterpreterCliDiagnosticsSwapAndMain() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		PrintStream out = new PrintStream(outBuf, true, "UTF-8");
		PrintStream err = new PrintStream(errBuf, true, "UTF-8");

		for (String[] bad : new String[][] {
			null, { "OnlyOne.g4" }, { null, "s" }, { "G.g4", null },
			{ "P.g4", "L.g4" }, { "P.g4", "L.g4", null },
			{ "G.g4", "s", "-encoding" }, { "G.g4", "s", "-encoding", null }
		}) {
			assertNull(new Interpreter(bad, out, err).interp());
		}
		assertTrue(errBuf.toString("UTF-8").contains("missing encoding"));

		File gFile = ToolTestSupport.writeUtf8(dir, "Simple.g4", "grammar Simple; s : ID ; ID : [a-z]+ ;");
		File inFile = ToolTestSupport.writeUtf8(dir, "in.txt", "abc");
		File prof = new File(dir, "prof.txt");
		errBuf.reset();
		outBuf.reset();
		ParseInfo info = new Interpreter(new String[] {
			gFile.getAbsolutePath(), "s", null, "", "-profile", "-profile", null, "-profile", "-tree",
			"-profile", prof.getAbsolutePath(), "-encoding", "UTF-8", "-unknownFlag", inFile.getAbsolutePath()
		}, out, err).interp();
		assertNotNull(info);
		assertTrue(prof.exists());
		assertTrue(errBuf.toString("UTF-8").contains("missing CSV filename")
			&& errBuf.toString("UTF-8").contains("missing '.csv' suffix")
			&& errBuf.toString("UTF-8").contains("unknown option: -unknownFlag"));
		assertTrue(outBuf.toString("UTF-8").contains("(s:1 abc)"));
		new Interpreter(new String[] { gFile.getAbsolutePath(), "s", "-profile" }, out, err);
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			assertNull(new Interpreter(new String[0]).interp());
			assertNull(new Interpreter(new String[0], null, null).interp());
			assertTrue(std.err().contains("startRuleName"));
		}

		// Split grammar swap, stdin, warning grammar, headless -gui, missing file, getValue default, main()
		File lexFile = ToolTestSupport.writeUtf8(dir, "SwapLexer.g4", "lexer grammar SwapLexer; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		File parFile = ToolTestSupport.writeUtf8(dir, "SwapParser.g4", "parser grammar SwapParser; options { tokenVocab = SwapLexer; } s : ID ;");
		File swapIn = ToolTestSupport.writeUtf8(dir, "swap.in", "hello");
		InputStream origIn = System.in;
		try {
			outBuf.reset();
			System.setIn(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));
			assertNull(new Interpreter(new String[] { lexFile.getAbsolutePath(), parFile.getAbsolutePath(), "s", "-tokens", "-tree" }, out, err).interp());
			assertTrue(outBuf.toString("UTF-8").contains("(s:1 hello)"));
		}
		finally { System.setIn(origIn); }

		File warnG = ToolTestSupport.writeUtf8(dir, "WarnG.g4", "grammar WarnG; options { bogusOpt = 1; } s : ID ; ID : [a-z]+ ;");
		errBuf.reset();
		assertNull(new Interpreter(new String[] { warnG.getAbsolutePath(), "s", swapIn.getAbsolutePath() }, out, err).interp());
		assertFalse(errBuf.toString("UTF-8").isEmpty());
		try {
			assertNull(new Interpreter(new String[] { warnG.getAbsolutePath(), "s", "-gui", swapIn.getAbsolutePath() }, out, err).interp());
		}
		finally {
			if (!GraphicsEnvironment.isHeadless()) {
				disposeInspectorDialogs();
			}
		}
		try {
			new Interpreter(new String[] { warnG.getAbsolutePath(), "s", new File(dir, "missing.txt").getAbsolutePath() }, out, err).interp();
			fail();
		}
		catch (NoSuchFileException expected) { assertTrue(errBuf.toString("UTF-8").contains("Can't find input file")); }
		assertEquals("n/a", Interpreter.getValue(new DecisionInfo(0), new String[] { "s" }, 0, 99));

		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			Interpreter.main(new String[] { lexFile.getAbsolutePath(), parFile.getAbsolutePath(), "s", "-tree", swapIn.getAbsolutePath() });
			assertTrue(std.out().contains("(s:1 hello)"));
		}
	}

	@Test
	public void testTestRigAllModesMsllCompiledAndGrammarInterpreters() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		File f1 = ToolTestSupport.writeUtf8(dir, "f1.txt", "alpha");
		File f2 = ToolTestSupport.writeUtf8(dir, "f2.txt", "beta");

		// 1. Direct TestRig options, main, DummyTestRigLexer stdin + multi-file
		InputStream origIn = System.in;
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] {});
			new TestRig(new String[] { "G", "r", "-encoding" });
			new TestRig(new String[] { "G", "r", "-ps" });
			TestRig.main(new String[] {});
			try {
				new TestRig(new String[] { "MissingGrammar", "s", "-tree", "-tokens", "-trace", "-SLL", "-diagnostics",
					"-encoding", "UTF-8", "-ps", new File(dir, "o.ps").getAbsolutePath(), "-gui", f1.getAbsolutePath() }).process();
			}
			catch (Throwable ignored) { }
			String lexCls = DummyTestRigLexer.class.getName();
			System.setIn(new ByteArrayInputStream("hi".getBytes(StandardCharsets.UTF_8)));
			new TestRig(new String[] { lexCls, "tokens", "-tokens" }).process();
			new TestRig(new String[] { lexCls, "tokens", f1.getAbsolutePath(), f2.getAbsolutePath() }).process();
			assertTrue(std.err().contains("f1.txt") && std.err().contains("f2.txt"));
		}
		finally { System.setIn(origIn); }

		// 2. Compiled grammar execution with TestRig + -msll bypass/valid/pred/all CLI branches
		writeFile(tmpdir, "MsllOk.g4", "grammar MsllOk; s : ID+ ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		assertTrue(antlr("MsllOk.g4", false).errors.isEmpty());
		javax.tools.JavaCompiler javac = javax.tools.ToolProvider.getSystemJavaCompiler();
		try (javax.tools.StandardJavaFileManager fm = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			assertTrue(javac.getTask(null, fm, null, Arrays.asList("-proc:none", "-d", tmpdir, "-cp", System.getProperty("java.class.path")),
				null, fm.getJavaFileObjects(new File(dir, "MsllOkLexer.java"), new File(dir, "MsllOkParser.java"),
					new File(dir, "MsllOkListener.java"), new File(dir, "MsllOkBaseListener.java"))).call());
		}
		File okIn = ToolTestSupport.writeUtf8(dir, "ok.txt", "hello world");

		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, prevCl)) {
			Thread.currentThread().setContextClassLoader(cl);
			try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
				new TestRig(new String[] { "MsllOk", "s", "-tokens", "-tree", "-trace", "-SLL", "-diagnostics", "-encoding", "UTF-8", okIn.getAbsolutePath() }).process();
				assertTrue(std.out().contains("(s hello world)"));
			}
			try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
				new TestRig(new String[] { "MsllOk", "s", "-msll", "-tree", okIn.getAbsolutePath() }).process();
				assertTrue(std.out().isEmpty() && std.err().contains("Usage error") && !std.err().contains("Can't load"));
			}
		}
		finally { Thread.currentThread().setContextClassLoader(prevCl); }

		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { new File(dir, "MsllOk.g4").getAbsolutePath(), "s", "-msll", "-tree", "-diagnostics", okIn.getAbsolutePath() }).process();
			assertTrue(std.out().contains("(s hello world)") && std.err().contains("MSLL: trees=1") && std.err().contains("success=true"));
		}

		File predG = ToolTestSupport.writeUtf8(dir, "MsllPred.g4", "grammar MsllPred; s : {true}? ID | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { predG.getAbsolutePath(), "s", "-msll", "-tree", "-diagnostics", f1.getAbsolutePath() }).process();
			assertTrue(std.err().contains("semantic predicate not supported"));
		}

		File ambG = ToolTestSupport.writeUtf8(dir, "MsllCli.g4", "grammar MsllCli; s : p1 | p2 ; p1 : ID ; p2 : ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		String g4 = ambG.getAbsolutePath();
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { null, "s", "-msll" }).process();
			assertTrue(std.err().contains("Usage error"));
		}
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { new File(dir, "Missing.g4").getAbsolutePath(), "s", "-msll", f1.getAbsolutePath() }).process();
			assertTrue(std.err().contains("Can't load grammar"));
		}
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { g4, "noSuchRule", "-msll", f1.getAbsolutePath() }).process();
			assertTrue(std.err().contains("No rule noSuchRule"));
		}
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			System.setIn(new ByteArrayInputStream("gamma".getBytes(StandardCharsets.UTF_8)));
			new TestRig(new String[] { g4, "tokens", "-msll", "-tokens", "-encoding", "UTF-8" }).process();
			assertTrue(std.out().contains("gamma"));
		}
		finally { System.setIn(origIn); }
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { g4, "s", "-msll", f1.getAbsolutePath(), f2.getAbsolutePath() }).process();
			assertTrue(std.out().isEmpty() && std.err().contains("f1.txt") && std.err().contains("f2.txt"));
		}
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			new TestRig(new String[] { g4, "s", "-msll", "-tree", "-tokens", f1.getAbsolutePath() }).process();
			assertTrue(std.out().contains("Ambiguous parse #1:") && std.out().contains("Ambiguous parse #2:"));
		}

		// printTokens with custom non-CommonToken
		LexerGrammar tokLg = new LexerGrammar("lexer grammar TokFmtLex; A : 'a' ;", SILENT);
		tokLg.tool.process(tokLg, false);
		LexerInterpreter lexInt = tokLg.createLexerInterpreter(CharStreams.fromString("a"));
		lexInt.setTokenFactory(new TokenFactory() {
			@Override public Token create(Tuple2<? extends TokenSource, CharStream> s, final int type, String text, int ch, int a, int b, int l, int c) {
				final String t = text != null ? text : "<custom>";
				return new Token() {
					@Override public String getText() { return t; }
					@Override public int getType() { return type; }
					@Override public int getLine() { return 1; }
					@Override public int getCharPositionInLine() { return 0; }
					@Override public int getChannel() { return 0; }
					@Override public int getTokenIndex() { return 0; }
					@Override public int getStartIndex() { return 0; }
					@Override public int getStopIndex() { return 0; }
					@Override public TokenSource getTokenSource() { return null; }
					@Override public CharStream getInputStream() { return null; }
					@Override public String toString() { return "CUSTOM:" + t + ":" + type; }
				};
			}
			@Override public Token create(int type, String text) { return create(null, type, text, 0, -1, -1, 0, 0); }
		});
		CommonTokenStream customToks = new CommonTokenStream(lexInt);
		customToks.fill();
		Method printM = TestRig.class.getDeclaredMethod("printTokens", Lexer.class, CommonTokenStream.class);
		printM.setAccessible(true);
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			printM.invoke(new TestRig(new String[] { g4, "tokens", "-msll" }), lexInt, customToks);
			assertEquals("", std.out());
			printM.invoke(new TestRig(new String[] { g4, "tokens", "-msll", "-tokens" }), lexInt, customToks);
			assertTrue(std.out().contains("CUSTOM:"));
		}

		// 3. GrammarParserInterpreter (plain & left-recursive outerAltNum) + LexerGrammar MSLL rejection + DOTGenerator populated DFA + Tool -Xlog
		LexerGrammar lrLg = new LexerGrammar("lexer grammar LRL; MULT:'*'; PLUS:'+'; INT:[0-9]+; ID:[a-z]+; WS:[ \\t\\r\\n]+->skip;", SILENT);
		Grammar lrG = new Grammar("parser grammar LR; e : e MULT e | e PLUS e | INT | ID ;", lrLg);
		GrammarParserInterpreter gpi = lrG.createGrammarParserInterpreter(new CommonTokenStream(lrLg.createLexerInterpreter(CharStreams.fromString("1 + 2 * a"))));
		gpi.setBuildParseTree(true);
		ParserRuleContext lrTree = gpi.parse(lrG.getRule("e").index);
		assertEquals("(e:2 (e:3 1) + (e:1 (e:3 2) * (e:4 a)))", lrTree.toStringTree(Arrays.asList(lrG.getRuleNames())));
		assertEquals(2, ((GrammarInterpreterRuleContext) lrTree).getOuterAltNum());
		assertEquals(3, ((GrammarInterpreterRuleContext) lrTree.getChild(0)).getOuterAltNum());
		assertEquals(1, ((GrammarInterpreterRuleContext) lrTree.getChild(2)).getOuterAltNum());
		assertEquals(4, ((GrammarInterpreterRuleContext) lrTree.getChild(2).getChild(2)).getOuterAltNum());
		assertNotNull(lrG.createParserInterpreter(new CommonTokenStream(lrLg.createLexerInterpreter(CharStreams.fromString("1")))).parse(lrG.getRule("e").index));
		try {
			lrLg.createMSLLParserInterpreter(null);
			fail();
		}
		catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("MSLL")); }

		LexerGrammar dfaLg = new LexerGrammar("lexer grammar DL; A : 'ab' | 'ac' | 'x'+ ; WS : [ \\n]+ -> skip ;", SILENT);
		dfaLg.tool.process(dfaLg, false);
		LexerInterpreter dfaLex = dfaLg.createLexerInterpreter(CharStreams.fromString("ab ac xxx"));
		while (dfaLex.nextToken().getType() != -1) { /* populate DFA */ }
		DOTGenerator dot = new DOTGenerator(dfaLg);
		for (DFA dfa : dfaLg.atn.decisionToDFA) if (dfa != null && dfa.s0.get() != null) assertNotNull(dot.getDOT(dfa, true));
		for (Rule r : dfaLg.rules.values()) assertNotNull(dot.getDOT(dfaLg.atn.ruleToStartState[r.index], true));

		File hi = ToolTestSupport.writeUtf8(dir, "Hi.g4", "grammar Hi; r : 'hi' ;");
		ToolTestSupport.AntlrLogGuard logGuard = ToolTestSupport.guardAntlrLogs();
		try {
			ErrorQueue xlogEq = new ErrorQueue();
			ToolTestSupport.newQuietTool(xlogEq, "-o", tmpdir, "-lib", tmpdir, "-Xlog", hi.getAbsolutePath()).processGrammarsOnCommandLine();
			assertTrue(xlogEq.errors.isEmpty());
		}
		finally {
			logGuard.close();
		}
	}

	@Test
	public void testFileChooserExportHelpersFontMetricsAndTreesSaveNull() throws Exception {
		final File dir = new File(tmpdir);
		mkdir(tmpdir);
		BasicFontMetrics bfm = new BasicFontMetrics() {
			{ widths['x'] = 500; }
		};
		assertTrue(bfm.getWidth('x', 12) > 0);
		assertTrue(bfm.getWidth('y', 12) >= 0);
		assertTrue(bfm.getWidth('\u0100', 12) >= 0);

		final boolean headless = GraphicsEnvironment.isHeadless();
		final Method getFc = TreeViewer.class.getDeclaredMethod("getFileChooser", String.class, String.class);
		getFc.setAccessible(true);
		final File collision = new File(".", "antlr4_parse_tree.covtmp");
		boolean createdCollision = collision.createNewFile();
		assertTrue("Expected collision probe file to exist", createdCollision || collision.isFile());
		try {
			final Exception[] edtFailure = new Exception[1];
			Runnable chooserChecks = new Runnable() {
				@Override
				public void run() {
					try {
						JFileChooserConfirmOverwrite fc = new JFileChooserConfirmOverwrite();
						fc.setSelectedFile(new File(dir, "nonexistent.txt"));
						fc.approveSelection();
						javax.swing.JFileChooser chooser = (javax.swing.JFileChooser) getFc.invoke(null, ".covtmp", "Cov files");
						assertNotNull(chooser.getSelectedFile());
						assertTrue(chooser.getSelectedFile().getName().endsWith("_1.covtmp"));
						javax.swing.filechooser.FileFilter ff = chooser.getFileFilter();
						assertTrue(ff.accept(collision));
						File other = ToolTestSupport.writeUtf8(dir, "other.txt", "x");
						assertFalse(ff.accept(other));
						assertTrue(ff.accept(dir));
						assertTrue(ff.getDescription().contains("Cov files"));
					}
					catch (Exception ex) {
						edtFailure[0] = ex;
					}
				}
			};
			// Always run Swing JFileChooser creation/navigation on the EDT, even in headless mode,
			// so BasicDirectoryModel$FilesLoader updates cannot race with BasicListUI.updateLayoutState.
			javax.swing.SwingUtilities.invokeAndWait(chooserChecks);
			if (edtFailure[0] != null) {
				throw edtFailure[0];
			}
		}
		finally {
			if (createdCollision) {
				collision.delete();
			}
		}

		final TreeViewer viewer = new TreeViewer(Arrays.asList("r"), new TerminalNodeImpl(new CommonToken(1, "a")));
		// Unlaid-out 0x0 viewer fails fast in new BufferedImage(0, 0, ...) before showSaveDialog, so this never blocks on non-headless AWT.
		Method genPng = TreeViewer.class.getDeclaredMethod("generatePNGFile", TreeViewer.class, javax.swing.JDialog.class);
		genPng.setAccessible(true);
		try {
			genPng.invoke(null, viewer, null);
			fail("Expected IllegalArgumentException for 0x0 TreeViewer PNG export");
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue("Unexpected cause: " + expected.getCause(), expected.getCause() instanceof IllegalArgumentException);
		}

		final Method genSvg = TreeViewer.class.getDeclaredMethod("generateSVGFile", TreeViewer.class, javax.swing.JDialog.class);
		genSvg.setAccessible(true);
		if (headless) {
			// Run generateSVGFile on EDT too: it instantiates JFileChooserConfirmOverwrite before showSaveDialog throws HeadlessException.
			final Throwable[] svgHeadlessErr = new Throwable[1];
			javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
				@Override
				public void run() {
					try {
						genSvg.invoke(null, viewer, null);
					}
					catch (Throwable ex) {
						svgHeadlessErr[0] = ex;
					}
				}
			});
			assertTrue("Expected InvocationTargetException(HeadlessException) in headless SVG export, got: " + svgHeadlessErr[0],
				svgHeadlessErr[0] instanceof java.lang.reflect.InvocationTargetException
					&& ToolTestSupport.hasCause(svgHeadlessErr[0], java.awt.HeadlessException.class));
		}
		else {
			final Throwable[] svgErr = new Throwable[1];
			final javax.swing.Timer autoClose = new javax.swing.Timer(30, new java.awt.event.ActionListener() {
				@Override
				public void actionPerformed(java.awt.event.ActionEvent e) {
					for (java.awt.Window w : java.awt.Window.getWindows()) {
						if (w instanceof javax.swing.JDialog && w.isShowing()) {
							w.dispose();
						}
					}
				}
			});
			autoClose.setRepeats(true);
			autoClose.start();
			try {
				javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
					@Override
					public void run() {
						try {
							genSvg.invoke(null, viewer, null);
						}
						catch (Throwable ex) {
							svgErr[0] = ex;
						}
					}
				});
			}
			finally {
				autoClose.stop();
			}
			if (svgErr[0] != null) {
				throw new AssertionError("Unexpected EDT failure in generateSVGFile", svgErr[0]);
			}
		}

		final Method showDlg = TreeViewer.class.getDeclaredMethod("showInDialog", TreeViewer.class);
		showDlg.setAccessible(true);
		if (headless) {
			try {
				showDlg.invoke(null, viewer);
				fail("Expected HeadlessException in headless showInDialog");
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertTrue("Expected HeadlessException in cause chain, got: " + expected.getCause(),
					ToolTestSupport.hasCause(expected, java.awt.HeadlessException.class));
			}
		}
		else {
			final Throwable[] dlgErr = new Throwable[1];
			javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
				@Override
				public void run() {
					try {
						Object dlg = showDlg.invoke(null, viewer);
						assertTrue(dlg instanceof javax.swing.JDialog);
						((javax.swing.JDialog) dlg).dispose();
					}
					catch (Throwable ex) {
						dlgErr[0] = ex;
					}
				}
			});
			if (dlgErr[0] != null) {
				throw new AssertionError("Unexpected EDT failure in showInDialog", dlgErr[0]);
			}
		}

		File psOut = new File(dir, "null_parser.ps");
		Trees.save(new TerminalNodeImpl(new CommonToken(1, "a")), (Parser) null, psOut.getAbsolutePath());
		assertTrue(psOut.isFile());
		Grammar psG = new Grammar("grammar PsG;\ns : 'a' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		psG.tool.process(psG, false);
		ParserInterpreter psP = psG.createParserInterpreter(new CommonTokenStream(psG.createLexerInterpreter(CharStreams.fromString("a"))));
		ParseTree psTree = psP.parse(0);
		File psOut2 = new File(dir, "nonnull_parser.ps");
		Trees.save(psTree, psP, psOut2.getAbsolutePath());
		assertTrue(psOut2.isFile());
		ToolTestSupport.verifyDialogOpen(Trees.inspect(psTree, psP));
	}

	private static void disposeInspectorDialogs() throws Exception {
		final boolean[] disposed = new boolean[1];
		for (int attempt = 0; attempt < 250 && !disposed[0]; attempt++) {
			javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
				@Override
				public void run() {
					for (java.awt.Window w : java.awt.Window.getWindows()) {
						if (w instanceof javax.swing.JDialog && w.isShowing()) {
							w.dispose();
							disposed[0] = true;
						}
					}
				}
			});
			if (!disposed[0]) {
				Thread.sleep(20);
			}
		}
	}
}
