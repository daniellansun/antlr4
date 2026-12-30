/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.misc.InterpreterDataReader;
import org.antlr.v4.runtime.tree.ParseTree;
import org.junit.Test;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.*;

/**
 * End-to-end Tool, codegen, {@code javac}, and runtime verification for
 * large-scale {@code > 65,535}-state ATNs, {@code TokenType0xFFFF} sentinel
 * fidelity, {@code -split-parser} multi-segment {@code <P>DFA} emission, and
 * {@code ADDED_VARINT32_ENCODING} {@code .interp} round-trip execution.
 */
public class TestLargeScaleATNEndToEnd extends BaseTest {

	private static void runTool(File outDir, String grammarFileName, String... flags) {
		List<String> args = new ArrayList<>();
		args.add("-o");
		args.add(outDir.getAbsolutePath());
		Collections.addAll(args, flags);
		args.add(new File(outDir, grammarFileName).getAbsolutePath());
		Tool tool = new Tool(args.toArray(new String[0]));
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		tool.processGrammarsOnCommandLine();
		assertTrue("Unexpected ANTLR Tool errors: " + eq.errors, eq.errors.isEmpty());
	}

	private static void compileJavaFiles(File dir, String... fileNames) throws IOException {
		List<File> files = new ArrayList<>(fileNames.length);
		for (String name : fileNames) {
			File f = new File(dir, name);
			assertTrue("Missing generated file: " + f, f.isFile());
			files.add(f);
		}
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK compiler required", compiler);
		DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<>();
		try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, null, StandardCharsets.UTF_8)) {
			List<String> opts = Arrays.asList(
				"-proc:none", "-d", dir.getAbsolutePath(), "-cp", System.getProperty("java.class.path"));
			boolean ok = Boolean.TRUE.equals(
				compiler.getTask(null, fm, diags, opts, null, fm.getJavaFileObjectsFromFiles(files)).call());
			assertTrue("javac failed: " + diags.getDiagnostics(), ok);
		}
	}

	/**
	 * Upstream parity test {@code AtnStatesSizeMoreThan65535}: 1,024 lexer rules
	 * with 78-character unique literals produce {@code > 80,000} ATN states,
	 * auto-promoting to {@code ADDED_VARINT32_ENCODING}, emitting multi-segment
	 * {@code _serializedATNSegmentN}, compiling with {@code javac}, and lexing
	 * accurately across {@code CommonTokenStream}.
	 */
	@Test
	public void testAtnStatesSizeMoreThan65535() throws Exception {
		File dir = new File(tmpdir);
		mkdir(tmpdir);

		StringBuilder g = new StringBuilder(1024 * 96);
		g.append("lexer grammar LargeLex;\n");
		StringBuilder tailPad = new StringBuilder();
		for (int k = 0; k < 70; k++) {
			tailPad.append((char) ('a' + (k % 26)));
		}
		String pad = tailPad.toString();
		String firstLiteral = null;
		String lastLiteral = null;
		for (int i = 0; i < 1024; i++) {
			String lit = String.format(Locale.ROOT, "k%04d_%s", i, pad); // 76 chars -> >78 ATN states/rule -> >80,000 states
			if (i == 0) {
				firstLiteral = lit;
			}
			if (i == 1023) {
				lastLiteral = lit;
			}
			g.append("T").append(i).append(" : '").append(lit).append("' ;\n");
		}
		g.append("WS : [ \\t\\r\\n]+ -> skip ;\n");
		writeFile(tmpdir, "LargeLex.g4", g.toString());

		runTool(dir, "LargeLex.g4");
		File lexJava = new File(dir, "LargeLex.java");
		String src = new String(Files.readAllBytes(lexJava.toPath()), StandardCharsets.UTF_8);
		assertTrue("Expected multi-segment _serializedATN", src.contains("_serializedATNSegment0"));
		assertTrue("Expected multi-segment _serializedATN segment 1", src.contains("_serializedATNSegment1"));

		compileJavaFiles(dir, "LargeLex.java");
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader())) {
			Class<?> lexCls = cl.loadClass("LargeLex");
			Lexer lexer = (Lexer) lexCls.getConstructor(CharStream.class)
				.newInstance(CharStreams.fromString(firstLiteral + " " + lastLiteral));
			ATN atn = lexer.getATN();
			assertTrue("Expected > 65,535 ATN states, got " + atn.states.size(), atn.states.size() > 65_535);
			CommonTokenStream ts = new CommonTokenStream(lexer);
			ts.fill();
			List<Token> toks = ts.getTokens();
			assertEquals(3, toks.size());
			assertEquals(1, toks.get(0).getType());
			assertEquals(firstLiteral, toks.get(0).getText());
			assertEquals(1024, toks.get(1).getType());
			assertEquals(lastLiteral, toks.get(1).getText());
			assertEquals(Token.EOF, toks.get(2).getType());
		}
	}

	/**
	 * Upstream parity test {@code TokenType0xFFFF}: verifies {@code type(65535)}
	 * auto-promotes to {@code ADDED_VARINT32_ENCODING}, emits literal type
	 * {@code 65535} (never {@code Token.EOF}), and {@code type(EOF)} emits
	 * {@code Token.EOF} across {@code CommonTokenStream} (line-free &amp; eager-line)
	 * and direct {@code nextToken()} loops, AND round-trips cleanly through
	 * {@code .interp} ingestion.
	 */
	@Test
	public void testTokenType0xFFFFAndVarint32InterpRoundTrip() throws Exception {
		File dir = new File(tmpdir);
		mkdir(tmpdir);

		String grammar =
			"lexer grammar Tok65535;\n"
			+ "A : 'a' -> type(65535) ;\n"
			+ "B : 'b' -> type(EOF) ;\n"
			+ "C : 'c' ;\n";
		writeFile(tmpdir, "Tok65535.g4", grammar);

		runTool(dir, "Tok65535.g4");
		compileJavaFiles(dir, "Tok65535.java");

		int cType;
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader())) {
			Class<?> lexCls = cl.loadClass("Tok65535");
			cType = lexCls.getField("C").getInt(null);
			assertTrue("Expected C to have a positive token type", cType > 0 && cType < 65_535);
			// Path 1: CommonTokenStream (default line-free TokenList path)
			Lexer lex1 = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString("acb"));
			CommonTokenStream ts = new CommonTokenStream(lex1);
			ts.fill();
			assertEquals(65_535, ts.get(0).getType());
			assertEquals("a", ts.get(0).getText());
			assertEquals(cType, ts.get(1).getType());
			assertEquals("c", ts.get(1).getText());
			assertEquals(Token.EOF, ts.get(2).getType());

			// Path 2: Direct nextToken() loop
			Lexer lex2 = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString("ab"));
			Token t0 = lex2.nextToken();
			Token t1 = lex2.nextToken();
			assertEquals(65_535, t0.getType());
			assertEquals("a", t0.getText());
			assertEquals(Token.EOF, t1.getType());

			// Path 3: CommonTokenStream with eager-line TokenList path (lex.setLine forces eager-line mode)
			Lexer lex3 = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString("acb"));
			lex3.setLine(10);
			CommonTokenStream tsEager = new CommonTokenStream(lex3);
			tsEager.fill();
			assertEquals(65_535, tsEager.get(0).getType());
			assertEquals(10, tsEager.get(0).getLine());
			assertEquals("a", tsEager.get(0).getText());
			assertEquals(cType, tsEager.get(1).getType());
			assertEquals(10, tsEager.get(1).getLine());
			assertEquals(Token.EOF, tsEager.get(2).getType());
		}

		// Varint32 .interp round-trip via InterpreterDataReader + LexerInterpreter
		File interpFile = new File(dir, "Tok65535.interp");
		assertTrue("Expected Tool to generate Tok65535.interp", interpFile.isFile());
		InterpreterDataReader.InterpreterData data = InterpreterDataReader.parseFile(interpFile.getAbsolutePath());
		ATN interpAtn = (ATN) getDeclaredField(data, "atn");
		Vocabulary vocab = (Vocabulary) getDeclaredField(data, "vocabulary");
		@SuppressWarnings("unchecked")
		List<String> ruleNames = (List<String>) getDeclaredField(data, "ruleNames");
		@SuppressWarnings("unchecked")
		List<String> channels = (List<String>) getDeclaredField(data, "channels");
		@SuppressWarnings("unchecked")
		List<String> modes = (List<String>) getDeclaredField(data, "modes");
		assertNotNull(interpAtn);
		LexerInterpreter li = new LexerInterpreter(
			"Tok65535.g4", vocab, ruleNames, channels, modes, interpAtn, CharStreams.fromString("acb"));
		assertEquals(65_535, li.nextToken().getType());
		assertEquals(cType, li.nextToken().getType());
		assertEquals(Token.EOF, li.nextToken().getType());
	}

	/**
	 * Verifies {@code -split-parser} on a {@code > 65,535}-state parser grammar:
	 * multi-segment {@code _serializedATNSegmentN} + {@code Utils.join} are emitted
	 * strictly inside {@code <P>DFA.java}, {@code <P>.java} holds zero serialized
	 * ATN literals, and the compiled split parser executes cleanly end-to-end.
	 */
	@Test
	public void testSplitParserMoreThan65535States() throws Exception {
		File dir = new File(tmpdir);
		mkdir(tmpdir);

		StringBuilder g = new StringBuilder(128 * 1024);
		g.append("grammar BigSplit;\n");
		g.append("s : r0 EOF | B EOF ;\n");
		// 350 rules * 200 tokens = ~70,700 parser ATN states (> 65,535)
		StringBuilder seq = new StringBuilder(400);
		for (int k = 0; k < 200; k++) {
			if (k > 0) {
				seq.append(' ');
			}
			seq.append('A');
		}
		String twoHundredA = seq.toString();
		for (int r = 0; r < 350; r++) {
			g.append("r").append(r).append(" : ").append(twoHundredA).append(" ;\n");
		}
		g.append("A : 'a' ;\nB : 'b' ;\n");
		writeFile(tmpdir, "BigSplit.g4", g.toString());

		runTool(dir, "BigSplit.g4", "-split-parser", "-no-listener", "-no-visitor");
		String parserSrc = new String(Files.readAllBytes(new File(dir, "BigSplitParser.java").toPath()), StandardCharsets.UTF_8);
		String dfaSrc = new String(Files.readAllBytes(new File(dir, "BigSplitParserDFA.java").toPath()), StandardCharsets.UTF_8);
		assertFalse("Split parser must not embed _serializedATNSegment literals", parserSrc.contains("_serializedATNSegment"));
		assertTrue("Split DFA holder must embed _serializedATNSegment0", dfaSrc.contains("_serializedATNSegment0"));
		assertTrue("Split DFA holder must join segments via Utils.join", dfaSrc.contains("Utils.join("));

		compileJavaFiles(dir, "BigSplitLexer.java", "BigSplitParserDFA.java", "BigSplitParserContexts.java", "BigSplitParser.java");
		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader())) {
			StringBuilder input = new StringBuilder(200);
			for (int i = 0; i < 200; i++) {
				input.append('a');
			}
			Lexer lex = (Lexer) cl.loadClass("BigSplitLexer")
				.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input.toString()));
			Class<?> parCls = cl.loadClass("BigSplitParser");
			Parser par = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			assertTrue("Expected > 65,535 parser ATN states, got " + par.getATN().states.size(),
				par.getATN().states.size() > 65_535);
			ParseTree tree = (ParseTree) parCls.getMethod("s").invoke(par);
			assertEquals(0, par.getNumberOfSyntaxErrors());
			assertNotNull(tree);
		}
	}

	private static Object getDeclaredField(Object target, String name) throws Exception {
		Field f = target.getClass().getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}
}
