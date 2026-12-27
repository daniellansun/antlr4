/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.ANTLRErrorListener;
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
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end parser throughput and checksum determinism smoke test over
 * {@code JDK_SOURCE_ROOT} using the left-recursive {@code JavaLR.g4} grammar.
 */
public class TestPerformance extends BaseTest {
	private static final String TOP_PACKAGE = System.getProperty("performance.package", "java.lang");
	private static final int PASSES = 4;

	@Test
	public void compileJdk() throws Exception {
		String jdkSourceRoot = System.getenv("JDK_SOURCE_ROOT");
		if (jdkSourceRoot == null) {
			jdkSourceRoot = System.getProperty("JDK_SOURCE_ROOT");
		}
		Assume.assumeTrue("JDK_SOURCE_ROOT is not set", jdkSourceRoot != null && !jdkSourceRoot.isEmpty());

		compileJavaParser(true);

		if (!TOP_PACKAGE.isEmpty()) {
			jdkSourceRoot = jdkSourceRoot + '/' + TOP_PACKAGE.replace('.', '/');
		}
		File directory = new File(jdkSourceRoot);
		assertTrue(directory.isDirectory());

		List<CharStream> sources = new ArrayList<CharStream>();
		loadJavaSources(directory, sources);
		assertTrue("Expected Java sources under " + directory, !sources.isEmpty());

		URLClassLoader loader = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() }, ClassLoader.getSystemClassLoader());
		try {
			Class<? extends Lexer> lexerClass = loader.loadClass("JavaLRLexer").asSubclass(Lexer.class);
			Class<? extends Parser> parserClass = loader.loadClass("JavaLRParser").asSubclass(Parser.class);
			Constructor<? extends Lexer> lexerCtor = lexerClass.getConstructor(CharStream.class);
			Constructor<? extends Parser> parserCtor = parserClass.getConstructor(TokenStream.class);
			Method entryMethod = parserClass.getMethod("compilationUnit");

			// Warm up ATN deserialization once before running passes.
			parserCtor.newInstance(new CommonTokenStream(lexerCtor.newInstance(CharStreams.fromString(""))));

			int expectedChecksum = 0;
			int expectedTokens = 0;
			for (int pass = 0; pass < PASSES; pass++) {
				int passChecksum = MurmurHash.initialize();
				int passTokens = 0;
				for (CharStream input : sources) {
					input.seek(0);
					int[] res = parseFile(input, lexerCtor, parserCtor, entryMethod);
					passChecksum = MurmurHash.update(passChecksum, res[0]);
					passTokens += res[1];
				}
				passChecksum = MurmurHash.finish(passChecksum, sources.size());
				if (pass == 0) {
					expectedChecksum = passChecksum;
					expectedTokens = passTokens;
				}
				else {
					assertEquals("Token count mismatch on pass " + pass, expectedTokens, passTokens);
					assertEquals("Checksum mismatch on pass " + pass, expectedChecksum, passChecksum);
				}
			}
		}
		finally {
			loader.close();
		}
	}

	protected void compileJavaParser(boolean leftRecursive) throws IOException {
		String grammarFile = leftRecursive ? "JavaLR.g4" : "Java.g4";
		String parserName = leftRecursive ? "JavaLRParser" : "JavaParser";
		String lexerName = leftRecursive ? "JavaLRLexer" : "JavaLexer";
		String body = load(grammarFile, null);
		assertTrue(rawGenerateAndBuildRecognizer(
			grammarFile, body, parserName, lexerName, true, "-Werror", "-atn", "-visitor"));
	}

	private static void loadJavaSources(File dir, List<CharStream> out) throws IOException {
		File[] entries = dir.listFiles();
		if (entries == null) {
			return;
		}
		for (File f : entries) {
			if (f.isDirectory()) {
				loadJavaSources(f, out);
			}
			else if (f.isFile() && f.getName().toLowerCase().endsWith(".java")) {
				out.add(CharStreams.fromPath(f.toPath(), StandardCharsets.UTF_8));
			}
		}
	}

	private static int[] parseFile(CharStream input,
								   Constructor<? extends Lexer> lexerCtor,
								   Constructor<? extends Parser> parserCtor,
								   Method entryMethod) throws Exception
	{
		final int[] hash = { MurmurHash.initialize(), 0 };
		Lexer lexer = lexerCtor.newInstance(input);
		lexer.removeErrorListeners();
		lexer.addErrorListener(QUIET_LEXER_LISTENER);
		lexer.getInterpreter().optimize_tail_calls = true;

		CommonTokenStream tokens = new CommonTokenStream(lexer);
		tokens.fill();
		for (Token t : tokens.getTokens()) {
			updateTokenHash(hash, t);
		}

		int postLexHash = hash[0];
		int postLexCount = hash[1];
		Parser parser = configureParser(parserCtor.newInstance(tokens), PredictionMode.SLL, true, hash);
		Object tree;
		try {
			tree = entryMethod.invoke(parser);
		}
		catch (InvocationTargetException ex) {
			if (!(ex.getCause() instanceof ParseCancellationException)) {
				throw ex;
			}
			hash[0] = postLexHash;
			hash[1] = postLexCount;
			tokens.seek(0);
			parser = configureParser(parserCtor.newInstance(tokens), PredictionMode.LL, false, hash);
			tree = entryMethod.invoke(parser);
		}
		assertThat(tree, instanceOf(ParseTree.class));
		return new int[] { MurmurHash.finish(hash[0], hash[1]), tokens.size() };
	}

	private static Parser configureParser(Parser parser, PredictionMode mode, boolean sllStage, final int[] hash) {
		parser.removeParseListeners();
		parser.removeErrorListeners();
		parser.getInterpreter().setPredictionMode(mode);
		parser.getInterpreter().always_try_local_context = true;
		parser.getInterpreter().optimize_ll1 = true;
		parser.getInterpreter().optimize_unique_closure = true;
		parser.getInterpreter().optimize_tail_calls = true;
		parser.getInterpreter().tail_call_preserves_sll = true;
		parser.setBuildParseTree(false);
		if (sllStage) {
			parser.setErrorHandler(new BailErrorStrategy());
		}
		else {
			parser.addErrorListener(QUIET_PARSER_LISTENER);
		}
		parser.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { updateTokenHash(hash, node.getSymbol()); }
			@Override public void visitErrorNode(ErrorNode node) { updateTokenHash(hash, node.getSymbol()); }
			@Override public void enterEveryRule(ParserRuleContext ctx) { updateIntHash(hash, ctx.getRuleIndex()); }
			@Override public void exitEveryRule(ParserRuleContext ctx) { updateIntHash(hash, ctx.getRuleIndex()); }
		});
		return parser;
	}

	private static void updateIntHash(int[] hash, int v) {
		hash[0] = MurmurHash.update(hash[0], v);
		hash[1]++;
	}

	private static void updateTokenHash(int[] hash, Token t) {
		if (t == null) {
			updateIntHash(hash, 0);
			return;
		}
		updateIntHash(hash, t.getStartIndex());
		updateIntHash(hash, t.getStopIndex());
		updateIntHash(hash, t.getLine());
		updateIntHash(hash, t.getCharPositionInLine());
		updateIntHash(hash, t.getType());
		updateIntHash(hash, t.getChannel());
	}

	private static final ANTLRErrorListener<Integer> QUIET_LEXER_LISTENER = new ANTLRErrorListener<Integer>() {
		@Override
		public <T extends Integer> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
		}
	};

	private static final BaseErrorListener QUIET_PARSER_LISTENER = new BaseErrorListener() {
		@Override
		public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
		}
	};

	@Test(timeout = 20000)
	public void testExponentialInclude() {
		String grammarFormat =
			"parser grammar Level_%d_%d;\n" +
			"\n" +
			"%s import Level_%d_1, Level_%d_2;\n" +
			"\n" +
			"rule_%d_%d : EOF;\n";

		mkdir(tmpdir);

		int levels = 20;
		for (int level = 0; level < levels; level++) {
			String leafPrefix = level == levels - 1 ? "//" : "";
			String grammar1 = String.format(grammarFormat, level, 1, leafPrefix, level + 1, level + 1, level, 1);
			writeFile(tmpdir, "Level_" + level + "_1.g4", grammar1);
			if (level > 0) {
				String grammar2 = String.format(grammarFormat, level, 2, leafPrefix, level + 1, level + 1, level, 1);
				writeFile(tmpdir, "Level_" + level + "_2.g4", grammar2);
			}
		}

		ErrorQueue equeue = antlr("Level_0_1.g4", false);
		assertTrue(equeue.errors.isEmpty());
	}
}
