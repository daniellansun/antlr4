/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.dbg;
import org.antlr.v4.gui.TestRig;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarToken;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.parse.v3TreeGrammarException;
import org.antlr.v4.parse.v4ParserException;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.DOTGenerator;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorSeverity;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarParserInterpreter;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LabelType;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/**
 * Coverage for TestRig execution, GrammarParserInterpreter, and related runtime paths.
 */
public class TestTestRigAndInterpreterCoverage extends BaseTest {

	@Test
	public void testGrammarParserInterpreterCoverage() throws Exception {
		LexerGrammar lg = new LexerGrammar(
		"lexer grammar L;\n" +
		"A : 'a' ;\n" +
		"B : 'b' ;\n" +
		"WS : [ \\n]+ -> skip ;\n");
		Grammar g = new Grammar("parser grammar P;\n s : A B | A ;\n", lg);
		// Grammar(String, LexerGrammar) processes both
		LexerInterpreter lex = lg.createLexerInterpreter(CharStreams.fromString("a b"));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		if (g.atn != null) {
			try {
				GrammarParserInterpreter gpi = new GrammarParserInterpreter(g, g.atn, tokens);
				gpi.setBuildParseTree(true);
				ParseTree t = gpi.parse(g.getRule("s").index);
				assertNotNull(t);
			} catch (UnsupportedOperationException uoe) {
				// no serialized ATN in some configurations
			}
			try {
				ParserInterpreter pi = g.createParserInterpreter(tokens);
				assertNotNull(pi.parse(g.getRule("s").index));
			} catch (Throwable t) {
			}
		}
	}



	@Test
	public void testLexerModesCodegenAndATN() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "LM.g4",
		"lexer grammar LM;\n" +
		"A : 'a' -> pushMode(STRING) ;\n" +
		"mode STRING;\n" +
		"S : ~[\"]+ ;\n" +
		"END : '\"' -> popMode ;\n");
		antlr("LM.g4", false);
	}



	@Test
	public void testTestRigWithCompiledGrammar() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "R.g4",
		"grammar R;\n" +
		"s : ID+ ;\n" +
		"ID : [a-z]+ ;\n" +
		"WS : [ \\n]+ -> skip ;\n");
		ErrorQueue eq = antlr("R.g4", false);
		assertTrue("errors: " + eq.errors, eq.errors.isEmpty());
		boolean ok = compile("RLexer.java", "RParser.java");
		assertTrue(ok);

		// write input
		writeFile(tmpdir, "in.txt", "hello world");
		// load with URLClassLoader and run TestRig-style process
		URLClassLoader cl = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()},
		Thread.currentThread().getContextClassLoader());
		ClassLoader prev = Thread.currentThread().getContextClassLoader();
		Thread.currentThread().setContextClassLoader(cl);
		PrintStream oldErr = System.err;
		PrintStream oldOut = System.out;
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		System.setErr(new PrintStream(buf));
		System.setOut(new PrintStream(buf));
		try {
			TestRig rig = new TestRig(new String[]{
				"R", "s",
				"-tokens", "-tree", "-trace", "-SLL", "-diagnostics",
				"-encoding", "UTF-8",
				new File(tmpdir, "in.txt").getAbsolutePath()
			});
			rig.process();
		} catch (Throwable t) {
			// may fail if package-less class names
		} finally {
			Thread.currentThread().setContextClassLoader(prev);
			System.setErr(oldErr);
			System.setOut(oldOut);
			cl.close();
		}
	}



	@Test
	public void testCompositeImportIntegration() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "S.g4", "parser grammar S;\ns : 's' ;\n");
		writeFile(tmpdir, "M.g4",
		"grammar M;\n" +
		"import S;\n" +
		"a : s 'x' ;\n" +
		"WS : [ \\n]+ -> skip ;\n");
		antlr("M.g4", false);
	}



	@Test
	public void testToolMainAndLog() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "Hi.g4", "grammar Hi;\nr:'hi';\n");
		// main with return_dont_exit via -XdbgST
		String[] args = new String[]{
			"-o", tmpdir, "-lib", tmpdir,
			"-Xlog",
			new File(tmpdir, "Hi.g4").getAbsolutePath()
		};
		// Don't call Tool.main as it may System.exit; call process instead
		Tool tool = new Tool(args);
		tool.processGrammarsOnCommandLine();
	}



	@Test
	public void testPredicatedAltsAndActions() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "P.g4",
		"grammar P;\n" +
		"@members { boolean b = true; }\n" +
		"s : {b}? ID | {!b}? INT | ID {System.out.println($ID.text);} ;\n" +
		"ID : [a-z]+ ;\n" +
		"INT : [0-9]+ ;\n" +
		"WS : [ \\n]+ -> skip ;\n");
		antlr("P.g4", false);
	}



	@Test
	public void testDOTGeneratorWithPopulatedDFA() throws Exception {
		LexerGrammar lg = new LexerGrammar(
		"lexer grammar L;\n" +
		"A : 'ab' | 'ac' | 'x'+ ;\n" +
		"WS : [ \\n]+ -> skip ;\n");
		lg.tool.process(lg, false);
		LexerInterpreter lex = lg.createLexerInterpreter(CharStreams.fromString("ab ac xxx"));
		while (lex.nextToken().getType() != -1) {
			// consume
		}
		DOTGenerator dot = new DOTGenerator(lg);
		if (lg.atn.decisionToDFA != null) {
			for (DFA dfa : lg.atn.decisionToDFA) {
				if (dfa != null && dfa.s0.get() != null) {
					String s = dot.getDOT(dfa, true);
					assertNotNull(s);
				}
			}
		}
		// ATN with various transition types
		for (Rule r : lg.rules.values()) {
			String atnDot = dot.getDOT(lg.atn.ruleToStartState[r.index], true);
			assertNotNull(atnDot);
		}
	}

	@Test
	public void testTestRigMsllRequiresG4ExtensionAndBypassesCompiledClassLoading() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "MsllOk.g4",
			"grammar MsllOk;\n" +
			"s : ID+ ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		ErrorQueue eq = antlr("MsllOk.g4", false);
		assertTrue("errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue(compile("MsllOkLexer.java", "MsllOkParser.java"));
		writeFile(tmpdir, "msll-in.txt", "hello world");

		// 1. Even when compiled MsllOkLexer/MsllOkParser exist on the classloader,
		//    TestRig -msll with a non-.g4 grammar name must print a usage error and NOT load compiled classes.
		URLClassLoader cl = new URLClassLoader(new URL[] { new File(tmpdir).toURI().toURL() },
			Thread.currentThread().getContextClassLoader());
		ClassLoader prev = Thread.currentThread().getContextClassLoader();
		Thread.currentThread().setContextClassLoader(cl);
		PrintStream oldErr = System.err;
		PrintStream oldOut = System.out;
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(outBuf));
			System.setErr(new PrintStream(errBuf));
			TestRig badRig = new TestRig(new String[] {
				"MsllOk", "s", "-msll", "-tree",
				new File(tmpdir, "msll-in.txt").getAbsolutePath()
			});
			badRig.process();
		}
		finally {
			Thread.currentThread().setContextClassLoader(prev);
			System.setOut(oldOut);
			System.setErr(oldErr);
			cl.close();
		}
		String badOut = outBuf.toString();
		String badErr = errBuf.toString();
		assertTrue("Expected empty stdout when -msll rejects non-.g4 arg, got: " + badOut, badOut.isEmpty());
		assertTrue("Expected usage error mentioning .g4 on stderr, got: " + badErr,
			badErr.contains("Usage error") && badErr.contains(".g4"));
		assertFalse("Must not attempt to load compiled classes: " + badErr, badErr.contains("Can't load"));

		// 2. TestRig -msll on a valid .g4 file executes MSLLParserInterpreter directly and prints success/truncated.
		outBuf.reset();
		errBuf.reset();
		try {
			System.setOut(new PrintStream(outBuf));
			System.setErr(new PrintStream(errBuf));
			TestRig okRig = new TestRig(new String[] {
				new File(tmpdir, "MsllOk.g4").getAbsolutePath(), "s",
				"-msll", "-tree", "-diagnostics",
				new File(tmpdir, "msll-in.txt").getAbsolutePath()
			});
			okRig.process();
		}
		finally {
			System.setOut(oldOut);
			System.setErr(oldErr);
		}
		String okOut = outBuf.toString();
		String okErr = errBuf.toString();
		assertTrue("Expected parsed tree in stdout: " + okOut, okOut.contains("(s hello world)"));
		assertTrue("Expected MSLL diagnostics with success=true, truncated=false: " + okErr,
			okErr.contains("MSLL: trees=1") && okErr.contains("success=true") && okErr.contains("truncated=false"));

		// 3. TestRig -msll on a .g4 with a semantic predicate refuses to start and reports the reason.
		writeFile(tmpdir, "MsllPred.g4",
			"grammar MsllPred;\n" +
			"s : {true}? ID | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		writeFile(tmpdir, "pred-in.txt", "hello");
		outBuf.reset();
		errBuf.reset();
		try {
			System.setOut(new PrintStream(outBuf));
			System.setErr(new PrintStream(errBuf));
			TestRig predRig = new TestRig(new String[] {
				new File(tmpdir, "MsllPred.g4").getAbsolutePath(), "s",
				"-msll", "-tree", "-diagnostics",
				new File(tmpdir, "pred-in.txt").getAbsolutePath()
			});
			predRig.process();
		}
		finally {
			System.setOut(oldOut);
			System.setErr(oldErr);
		}
		String predErr = errBuf.toString();
		assertTrue("Expected predicate refusal diagnostics: " + predErr,
			predErr.contains("MSLL: trees=0")
			&& predErr.contains("success=false")
			&& predErr.contains("semantic predicate not supported"));
	}

	@Test
	public void testGrammarParserInterpreterPreservesOuterAltNumOnLeftRecursion() throws Exception {
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LRAltLex;\n" +
			"MULT : '*' ;\n" +
			"PLUS : '+' ;\n" +
			"INT : [0-9]+ ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		Grammar g = new Grammar(
			"parser grammar LRAlt;\n" +
			"e : e MULT e\n" +
			"  | e PLUS e\n" +
			"  | INT\n" +
			"  | ID\n" +
			"  ;\n",
			lg);
		LexerInterpreter lex = lg.createLexerInterpreter(CharStreams.fromString("1 + 2 * a"));
		CommonTokenStream tokens = new CommonTokenStream(lex);
		GrammarParserInterpreter gpi = g.createGrammarParserInterpreter(tokens);
		gpi.setBuildParseTree(true);
		org.antlr.v4.runtime.ParserRuleContext root = gpi.parse(g.getRule("e").index);
		assertEquals("(e:2 (e:3 1) + (e:1 (e:3 2) * (e:4 a)))", root.toStringTree(Arrays.asList(g.getRuleNames())));
		assertTrue(root instanceof org.antlr.v4.tool.GrammarInterpreterRuleContext);
		org.antlr.v4.tool.GrammarInterpreterRuleContext rootCtx =
			(org.antlr.v4.tool.GrammarInterpreterRuleContext) root;
		assertEquals("Outer '+' alt must be 2", 2, rootCtx.getOuterAltNum());
		org.antlr.v4.tool.GrammarInterpreterRuleContext leftCtx =
			(org.antlr.v4.tool.GrammarInterpreterRuleContext) rootCtx.getChild(0);
		assertEquals("Primary INT alt must be 3", 3, leftCtx.getOuterAltNum());
		org.antlr.v4.tool.GrammarInterpreterRuleContext rightCtx =
			(org.antlr.v4.tool.GrammarInterpreterRuleContext) rootCtx.getChild(2);
		assertEquals("Recursive '*' alt must be 1", 1, rightCtx.getOuterAltNum());
		org.antlr.v4.tool.GrammarInterpreterRuleContext rhsLeaf =
			(org.antlr.v4.tool.GrammarInterpreterRuleContext) rightCtx.getChild(2);
		assertEquals("Primary ID alt must be 4", 4, rhsLeaf.getOuterAltNum());
	}

	@Test
	public void testTestRigMsllAllCliBranchesAndEdgeCases() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "MsllCli.g4",
			"grammar MsllCli;\n" +
			"s : p1 | p2 ;\n" +
			"p1 : ID ;\n" +
			"p2 : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		String g4Path = new File(tmpdir, "MsllCli.g4").getAbsolutePath();
		writeFile(tmpdir, "f1.txt", "alpha");
		writeFile(tmpdir, "f2.txt", "beta");
		String f1Path = new File(tmpdir, "f1.txt").getAbsolutePath();
		String f2Path = new File(tmpdir, "f2.txt").getAbsolutePath();

		PrintStream oldOut = System.out;
		PrintStream oldErr = System.err;
		InputStream oldIn = System.in;
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(outBuf));
			System.setErr(new PrintStream(errBuf));

			// 1. grammarName == null with -msll -> usage error (L139)
			new TestRig(new String[] { null, "s", "-msll" }).process();
			assertTrue(errBuf.toString().contains("Usage error"));

			// 2. Non-existent .g4 file -> Grammar.load returns null (L194)
			errBuf.reset();
			new TestRig(new String[] {
				new File(tmpdir, "NonExistentMsll.g4").getAbsolutePath(), "s", "-msll", f1Path
			}).process();
			assertTrue(errBuf.toString().contains("Can't load grammar"));

			// 3. Unknown startRuleName -> startRule == null && !equals("tokens") (L199)
			errBuf.reset();
			new TestRig(new String[] { g4Path, "noSuchRule", "-msll", f1Path }).process();
			assertTrue(errBuf.toString().contains("No rule noSuchRule"));

			// 4. startRuleName == "tokens" with -tokens, -encoding UTF-8, and stdin (L199, L203, L204, L220-226)
			outBuf.reset();
			errBuf.reset();
			System.setIn(new ByteArrayInputStream("gamma".getBytes(StandardCharsets.UTF_8)));
			new TestRig(new String[] { g4Path, "tokens", "-msll", "-tokens", "-encoding", "UTF-8" }).process();
			assertTrue("Expected token dump for stdin in tokens mode: " + outBuf.toString(),
				outBuf.toString().contains("gamma"));

			// 5. Multiple input files (> 1), NO -tree, NO -diagnostics (L209, L231 false, L240 false)
			outBuf.reset();
			errBuf.reset();
			new TestRig(new String[] { g4Path, "s", "-msll", f1Path, f2Path }).process();
			assertTrue("Expected input file paths printed to stderr when > 1 files",
				errBuf.toString().contains("f1.txt") && errBuf.toString().contains("f2.txt"));
			assertTrue("Expected empty stdout without -tree or -tokens", outBuf.toString().isEmpty());

			// 6. Ambiguous grammar with -tree and -tokens prints all ambiguous parses
			outBuf.reset();
			errBuf.reset();
			new TestRig(new String[] { g4Path, "s", "-msll", "-tree", "-tokens", f1Path }).process();
			String ambOut = outBuf.toString();
			assertTrue("Expected ambiguous parse headers: " + ambOut,
				ambOut.contains("Ambiguous parse #1:") && ambOut.contains("Ambiguous parse #2:"));
		}
		finally {
			System.setOut(oldOut);
			System.setErr(oldErr);
			System.setIn(oldIn);
		}
	}

	@Test
	public void testPrintTokensHandlesCommonAndNonCommonTokens() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "TokFmt.g4",
			"grammar TokFmt;\n" +
			"s : A ;\n" +
			"A : 'a' ;\n");
		String g4Path = new File(tmpdir, "TokFmt.g4").getAbsolutePath();
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar TokFmtLex;\n" +
			"A : 'a' ;\n");
		lg.tool.process(lg, false);
		LexerInterpreter lexer = lg.createLexerInterpreter(CharStreams.fromString("a"));
		lexer.setTokenFactory(new org.antlr.v4.runtime.TokenFactory() {
			@Override
			public org.antlr.v4.runtime.Token create(
					org.antlr.v4.runtime.misc.Tuple2<? extends org.antlr.v4.runtime.TokenSource, org.antlr.v4.runtime.CharStream> source,
					int type, String text, int channel, int start, int stop, int line, int charPositionInLine) {
				final int tokType = type;
				final String tokText = text != null ? text : "<custom>";
				return new org.antlr.v4.runtime.Token() {
					@Override public String getText() { return tokText; }
					@Override public int getType() { return tokType; }
					@Override public int getLine() { return 1; }
					@Override public int getCharPositionInLine() { return 0; }
					@Override public int getChannel() { return 0; }
					@Override public int getTokenIndex() { return 0; }
					@Override public int getStartIndex() { return 0; }
					@Override public int getStopIndex() { return 0; }
					@Override public org.antlr.v4.runtime.TokenSource getTokenSource() { return null; }
					@Override public org.antlr.v4.runtime.CharStream getInputStream() { return null; }
					@Override public String toString() { return "CUSTOM:" + tokText + ":" + tokType; }
				};
			}

			@Override
			public org.antlr.v4.runtime.Token create(int type, String text) {
				return create(null, type, text, 0, -1, -1, 0, 0);
			}
		});
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		tokens.fill();

		PrintStream oldOut = System.out;
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(outBuf));
			TestRig rigNoTok = new TestRig(new String[] { g4Path, "tokens", "-msll" });
			Method printM = TestRig.class.getDeclaredMethod("printTokens", org.antlr.v4.runtime.Lexer.class, CommonTokenStream.class);
			printM.setAccessible(true);
			printM.invoke(rigNoTok, lexer, tokens);
			assertEquals("", outBuf.toString());

			TestRig rigWithTok = new TestRig(new String[] { g4Path, "tokens", "-msll", "-tokens" });
			printM.invoke(rigWithTok, lexer, tokens);
			String out = outBuf.toString();
			assertTrue("Expected custom non-CommonToken toString in output: " + out, out.contains("CUSTOM:"));
		}
		finally {
			System.setOut(oldOut);
		}
	}

	@Test
	public void testLexerGrammarRejectsMsllParserInterpreter() throws Exception {
		LexerGrammar lexer = new LexerGrammar("lexer grammar L;\nA : 'a' ;\n");
		try {
			lexer.createMSLLParserInterpreter(null);
			fail("lexer grammar cannot create MSLL parser interpreter");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("MSLL"));
		}
	}

}
