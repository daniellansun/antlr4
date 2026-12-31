/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.antlr.v4.runtime.tree.flat.TriviaPolicy;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Phase P1 Tool and end-to-end verification suite covering:
 * <ul>
 *   <li>{@code NG4}: AOT lexer Format v2 ({@code EF2} {@code DESC_CTRL_RANGE} +
 *       {@code EF8} UTF-8 sidecar + row-dedup/RLE), AOT parser warm continuity
 *       across cold bailouts and {@code clearDFA()}, and opt-in
 *       {@code -bounded-ll2} across {@code AltBlock}, {@code OptionalBlock},
 *       and greedy non-precedence {@code StarBlock} with 0-byte ST4 parity and
 *       0-line default recognizer diff;</li>
 *   <li>{@code NG5}: expanded {@code -flat-cst} ({@code args}, {@code locals},
 *       {@code @init}/{@code @after}/{@code catch}/{@code finally}, read-only
 *       token labels {@code $op.type}/{@code text}/{@code index}, hybrid island
 *       bridge, lossless {@link FlatCstTriviaIndex}, and
 *       {@link ResilientErrorStrategy} opener protection without duplicate
 *       terminals);</li>
 *   <li>{@code NG6}: {@code -diag-ambiguity} ({@code PL106} verified ambiguity
 *       with dual trees, {@code PL107} verified SLL-to-LL failover, hard
 *       predicate gate), CoStar++ {@code PL108} inter-procedural post-predicate,
 *       {@code PL109} action-mutated predicate, and {@code PL104} LR nullable
 *       loop refinement.</li>
 * </ul>
 */
public class TestNgPhase1Tool extends BaseTest {

	private static String readFile(File f) throws Exception {
		return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
	}

	private static byte[] extractStaticDfaBlob(String javaSrc) {
		Pattern p = Pattern.compile("\"([A-Za-z0-9+/=]{8,})\"");
		Matcher m = p.matcher(javaSrc);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			String s = m.group(1);
			if (s.startsWith("QU") || sb.length() > 0) {
				sb.append(s);
			}
		}
		assertTrue("Expected Base64 static DFA blob in generated source", sb.length() > 0);
		return Base64.getDecoder().decode(sb.toString());
	}

	@Test
	public void ng4AotLexerV2AndParserWarmContinuityAndBoundedLl2StarBlockParity() throws Exception {
		String grammar =
			"grammar Ng4Demo;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : (ID '=')* expr ';' ;\n" +
			"expr : ID '(' argList? ')'\n" +
			"     | ID '[' expr ']'\n" +
			"     | ID\n" +
			"     | STR\n" +
			"     | INT\n" +
			"     ;\n" +
			"argList : expr (',' expr)* ;\n" +
			"STR : '\"' (~[\"\\\\\\u0000-\\u001F] | '\\\\' .)* '\"' ;\n" +
			"ID  : [a-zA-Z_\\u00E0-\\u00F6][a-zA-Z0-9_\\u00E0-\\u00F6]* ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";

		// 1. Default compilation emits ZERO _ll2Predict_ helpers and ZERO static DFA blobs
		File defaultDir = new File(tmpdir, "ng4_default");
		defaultDir.mkdirs();
		File gFile = new File(tmpdir, "Ng4Demo.g4");
		writeFile(tmpdir, "Ng4Demo.g4", grammar);
		Tool tDef = new Tool(new String[] { "-o", defaultDir.getAbsolutePath(), gFile.getAbsolutePath() });
		tDef.processGrammarsOnCommandLine();
		assertEquals(0, tDef.getNumErrors());
		String defParser = readFile(new File(defaultDir, "Ng4DemoParser.java"));
		assertFalse("Default mode must not emit _ll2Predict_", defParser.contains("_ll2Predict_"));
		assertFalse("Default mode must not emit StaticDfaHolder", defParser.contains("StaticDfaHolder"));

		// 2. Opt-in -static-lexer-dfa -static-parser-dfa -bounded-ll2 (DirectJava AND ST4 0-byte parity!)
		File optDir = new File(tmpdir, "ng4_opt");
		optDir.mkdirs();
		Tool tOpt = new Tool(new String[] {
			"-o", optDir.getAbsolutePath(),
			"-static-lexer-dfa", "-static-parser-dfa", "-bounded-ll2",
			gFile.getAbsolutePath()
		});
		tOpt.processGrammarsOnCommandLine();
		assertEquals(0, tOpt.getNumErrors());

		String optLexer = readFile(new File(optDir, "Ng4DemoLexer.java"));
		String optParser = readFile(new File(optDir, "Ng4DemoParser.java"));
		byte[] lexBlob = extractStaticDfaBlob(optLexer);
		assertEquals('A', lexBlob[0]);
		assertEquals('L', lexBlob[1]);
		assertEquals("AOT lexer must emit Format v2", 2, lexBlob[2]);
		assertTrue("Opt-in -bounded-ll2 must emit _ll2Predict_ helper", optParser.contains("_ll2Predict_"));
		assertTrue("Greedy non-precedence StarBlock must use parameterized state _ll2Predict_(int _s)",
			optParser.contains("_ll2Predict_") && optParser.contains("(int _s)"));

		// Verify 0-byte ST4 parity under -static-lexer-dfa -static-parser-dfa -bounded-ll2
		Tool tSt4 = new Tool(new String[] {
			"-static-lexer-dfa", "-static-parser-dfa", "-bounded-ll2"
		});
		org.antlr.v4.tool.Grammar gSt4 = tSt4.createGrammar(tSt4.parseGrammarFromString(grammar));
		gSt4.fileName = gFile.getAbsolutePath();
		tSt4.process(gSt4, false);
		assertEquals(0, tSt4.getNumErrors());
		CodeGenerator lexGenSt4 = new CodeGenerator(gSt4.implicitLexer);
		CodeGenerator parGenSt4 = new CodeGenerator(gSt4);
		assertEquals("0-byte DirectJava vs ST4 parity for -static-lexer-dfa",
			optLexer, renderWithWidth(lexGenSt4.generateLexer(), lexGenSt4.getTarget().getCompactLineWidth()));
		assertEquals("0-byte DirectJava vs ST4 parity for -static-parser-dfa -bounded-ll2",
			optParser, renderWithWidth(parGenSt4.generateParser(), parGenSt4.getTarget().getCompactLineWidth()));

		// 3. Compile both default and opt-in recognizers, compare exact trees across ASCII + UTF-8 + clearDFA()
		String sample = "a = b = f(x, \"hello \\\"world\\\"\", \u00E9l\u00E8ve[1]);\n" +
			"c = \"plain string\";\n" +
			"\u00E9l\u00E8ve(1, 2);\n";
		String defTree = compileAndParseTree(defaultDir, "Ng4DemoLexer", "Ng4DemoParser", "prog", sample, false);
		String optTree1 = compileAndParseTree(optDir, "Ng4DemoLexer", "Ng4DemoParser", "prog", sample, false);
		String optTreeAfterClear = compileAndParseTree(optDir, "Ng4DemoLexer", "Ng4DemoParser", "prog", sample, true);
		assertEquals("Opt-in AOT v2 + bounded-ll2 tree must match default bit-for-bit", defTree, optTree1);
		assertEquals("AOT parser/lexer must preserve exact trees after clearDFA() re-seeding", defTree, optTreeAfterClear);
	}

	private static String renderWithWidth(org.stringtemplate.v4.ST st, int lineWidth) throws Exception {
		java.io.StringWriter sw = new java.io.StringWriter(4096);
		org.stringtemplate.v4.AutoIndentWriter wr = new org.stringtemplate.v4.AutoIndentWriter(sw, "\n");
		wr.setLineWidth(lineWidth);
		st.write(wr);
		return sw.toString();
	}

	@Test
	public void ng5ExpandedFlatCstFeaturesTriviaAndResilientSpineParity() throws Exception {
		// Exercises args, locals, @init/@after, read-only token labels ($op.type/text/index),
		// catch/finally, hybrid island bridge (rule with returns), hidden trivia, and ResilientErrorStrategy!
		String grammar =
			"grammar Ng5Broad;\n" +
			"@members {\n" +
			"  public final StringBuilder log = new StringBuilder();\n" +
			"}\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : '(' item[1] ')' ';' ;\n" +
			"item[int tag]\n" +
			"locals [int seen = 0]\n" +
			"@init { log.append(\"init:\").append($tag).append(';'); }\n" +
			"@after { log.append(\"after:\").append($seen).append(';'); }\n" +
			"  : op=ID { $seen = $op.type; log.append($op.text).append('@').append($op.index).append(';'); } island\n" +
			"  ;\n" +
			"island returns [int v] : n=INT { $v = ($n != null && $n.getTokenIndex() >= 0) ? Integer.parseInt($n.text) : -1; } ;\n" +
			"ID  : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

		File outDir = new File(tmpdir, "ng5_broad");
		outDir.mkdirs();
		File gFile = new File(tmpdir, "Ng5Broad.g4");
		writeFile(tmpdir, "Ng5Broad.g4", grammar);

		Tool t = new Tool(new String[] { "-o", outDir.getAbsolutePath(), "-flat-cst", "-Werror", gFile.getAbsolutePath() });
		t.processGrammarsOnCommandLine();
		assertEquals("Expanded -flat-cst must compile grammar with 0 errors", 0, t.getNumErrors());

		String parserSrc = readFile(new File(outDir, "Ng5BroadParser.java"));
		assertTrue("Expected progFlat() entry", parserSrc.contains("public final FlatCst progFlat()"));
		assertTrue("Expected FlatCstHybridSupport bridge for island rule",
			parserSrc.contains("FlatCstHybridSupport.spliceSubtree"));
		assertTrue("Expected _item_flat(FlatCstBuilder _fc, int _inv, int tag)",
			parserSrc.contains("_item_flat(FlatCstBuilder _fc, int _inv, int tag)"));

		// Verify 0-byte ST4 parity
		Tool tSt4 = new Tool(new String[] { "-flat-cst", "-Werror" });
		org.antlr.v4.tool.Grammar gSt4 = tSt4.createGrammar(tSt4.parseGrammarFromString(grammar));
		gSt4.fileName = gFile.getAbsolutePath();
		tSt4.process(gSt4, false);
		assertEquals(0, tSt4.getNumErrors());
		CodeGenerator ng5GenSt4 = new CodeGenerator(gSt4);
		assertEquals("Expanded -flat-cst must keep 0-byte ST4 parity",
			parserSrc, renderWithWidth(ng5GenSt4.generateParser(), ng5GenSt4.getTarget().getCompactLineWidth()));

		// Compile and execute valid + broken (ResilientErrorStrategy opener protection) inputs!
		assertTrue("javac must compile expanded -flat-cst parser cleanly", compileDir(outDir));
		URLClassLoader cl = new URLClassLoader(new URL[] { outDir.toURI().toURL() }, getClass().getClassLoader());
		try {
			Class<?> lexCls = cl.loadClass("Ng5BroadLexer");
			Class<?> parCls = cl.loadClass("Ng5BroadParser");
			Constructor<?> lexCtor = lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parCtor = parCls.getConstructor(TokenStream.class);

			String input = " ( foo 42 ) ; \n ( bar 7 ) ; ";
			Lexer lex1 = (Lexer) lexCtor.newInstance(CharStreams.fromString(input));
			CommonTokenStream ts1 = new CommonTokenStream(lex1);
			Parser p1 = (Parser) parCtor.newInstance(ts1);
			ParseTree stdTree = (ParseTree) parCls.getMethod("prog").invoke(p1);
			String stdLog = parCls.getField("log").get(p1).toString();

			Lexer lex2 = (Lexer) lexCtor.newInstance(CharStreams.fromString(input));
			CommonTokenStream ts2 = new CommonTokenStream(lex2);
			Parser p2 = (Parser) parCtor.newInstance(ts2);
			FlatCst flat = (FlatCst) parCls.getMethod("progFlat").invoke(p2);
			String flatLog = parCls.getField("log").get(p2).toString();

			assertEquals("Action/label/init/after trace must match standard parse exactly", stdLog, flatLog);
			assertEquals("FlatCst materialized tree must match standard parse tree",
				Trees.toStringTree(stdTree, Arrays.asList(p1.getRuleNames())),
				flat.toStringTree());

			FlatCstTriviaIndex trivia = FlatCstTriviaIndex.build(flat, TriviaPolicy.TRAILING_TO_NEWLINE);
			assertTrue(trivia.isLosslessSource());
			assertEquals("Lossless FlatCstTriviaIndex must reconstruct exact input",
				input, trivia.getFullText(flat.getRootIndex()));

			// ResilientErrorStrategy opener protection in FlatCst without duplicate terminals:
			// Missing INT before ')' -> ')' MUST NOT be deleted because '(' is open on spine!
			String broken = "( foo ) ; ( bar 7 ) ;";
			Lexer lexR1 = (Lexer) lexCtor.newInstance(CharStreams.fromString(broken));
			Parser pR1 = (Parser) parCtor.newInstance(new CommonTokenStream(lexR1));
			pR1.removeErrorListeners();
			pR1.setErrorHandler(new ResilientErrorStrategy());
			ParseTree stdBroken = (ParseTree) parCls.getMethod("prog").invoke(pR1);

			Lexer lexR2 = (Lexer) lexCtor.newInstance(CharStreams.fromString(broken));
			Parser pR2 = (Parser) parCtor.newInstance(new CommonTokenStream(lexR2));
			pR2.removeErrorListeners();
			pR2.setErrorHandler(new ResilientErrorStrategy());
			FlatCst flatBroken = (FlatCst) parCls.getMethod("progFlat").invoke(pR2);

			assertEquals("ResilientErrorStrategy syntax error count must match",
				pR1.getNumberOfSyntaxErrors(), pR2.getNumberOfSyntaxErrors());
			assertEquals("ResilientErrorStrategy FlatCst must not duplicate opener/error nodes",
				Trees.toStringTree(stdBroken, Arrays.asList(pR1.getRuleNames())),
				flatBroken.toStringTree());
		}
		finally {
			cl.close();
		}
	}

	@Test
	public void ng6StaticCounterexamplesPL106PL107AndCoStarDiagnosticsPL108PL109() throws Exception {
		// 1. PL106: genuine ambiguity verified with 2 distinct parse trees
		String ambigGrammar =
			"grammar StaticAmbig;\n" +
			"prog : expr EOF ;\n" +
			"expr : a | b ;\n" +
			"a : ID ;\n" +
			"b : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqAmbig = antlr("StaticAmbig.g4", ambigGrammar, false, "-diag-ambiguity", "-Werror");
		assertTrue("Unexpected errors: " + eqAmbig.errors, eqAmbig.errors.isEmpty());
		assertTrue("Unexpected warnings: " + eqAmbig.warnings, eqAmbig.warnings.isEmpty());
		assertTrue("Expected verified PL106 ambiguity with dual trees, got: " + eqAmbig.infos,
			anyContainsAll(eqAmbig.infos, "PL106", "verified static ambiguity", "derivation 1:", "derivation 2:"));

		// 2. PL107: genuine SLL-to-LL context-sensitive failover (unambiguous in LL!)
		String sllToLlGrammar =
			"grammar SllToLlOnly;\n" +
			"prog : ('p' sub 'x' 'z' | 'q' sub 'z') EOF ;\n" +
			"sub : ID 'x' | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqSll = antlr("SllToLlOnly.g4", sllToLlGrammar, false, "-diag-ambiguity", "-Werror");
		assertTrue(eqSll.errors.isEmpty());
		assertTrue(eqSll.warnings.isEmpty());
		assertTrue("Expected verified PL107 SLL-to-LL failover (not false PL106), got: " + eqSll.infos,
			anyContainsAll(eqSll.infos, "PL107", "verified SLL-to-LL")
				&& !anyContainsAll(eqSll.infos, "PL106"));

		// 3. Hard predicate soundness gate: un-allow-listed predicate MUST NEVER emit false PL106!
		String predAmbigGrammar =
			"grammar PredGuarded;\n" +
			"@members { boolean mode = false; }\n" +
			"prog : expr EOF ;\n" +
			"expr : {mode}? ID | {!mode}? ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqPred = antlr("PredGuarded.g4", predAmbigGrammar, false, "-diag-ambiguity", "-Werror");
		assertTrue(eqPred.errors.isEmpty());
		assertFalse("Predicated conflict must NEVER produce false-positive PL106: " + eqPred.infos,
			anyContainsAll(eqPred.infos, "PL106"));

		// 4. CoStar++ PL108 (inter-procedural post-token predicate) & PL109 (action-mutated predicate)
		String costarGrammar =
			"grammar CoStarChecks;\n" +
			"@members { int flag = 0; }\n" +
			"prog : (outer | stmt) EOF ;\n" +
			"outer : callee 'x' | ID 'y' ;\n" +
			"callee : ID {flag > 0}? ;\n" +
			"stmt : {flag = 1;} ID {flag > 0}? ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqCoStar = antlr("CoStarChecks.g4", costarGrammar, false, "-perf-lint", "-Werror");
		assertTrue(eqCoStar.errors.isEmpty());
		assertTrue(eqCoStar.warnings.isEmpty());
		assertTrue("Expected PL108 inter-procedural post-predicate diagnostic, got: " + eqCoStar.infos,
			anyContainsAll(eqCoStar.infos, "PL108", "callee"));
		assertTrue("Expected PL109 action-mutated predicate diagnostic mentioning 'flag', got: " + eqCoStar.infos,
			anyContainsAll(eqCoStar.infos, "PL109", "flag"));

		// 5. Mutually exclusive allow-listed predicates MUST NOT emit false-positive PL106!
		String allowPredGrammar =
			"grammar AllowPredDisjoint;\n" +
			"prog : stmt EOF ;\n" +
			"stmt : {_kw(1, \"var\")}? ID {System.out.println(1);}\n" +
			"     | {!_kw(1, \"var\")}? ID {System.out.println(2);}\n" +
			"     ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eqAllow = antlr("AllowPredDisjoint.g4", allowPredGrammar, false, "-diag-ambiguity", "-Werror");
		assertTrue("Unexpected errors: " + eqAllow.errors, eqAllow.errors.isEmpty());
		assertFalse("Mutually exclusive allow-listed _kw predicates must NEVER emit false PL106: " + eqAllow.infos,
			anyContainsAll(eqAllow.infos, "PL106"));

		// 6. Tarjan SCC ZeroTokenCycleLint must report only true cyclic SCCs (c1a, c1b, c2a, c2b),
		//    NEVER a non-SCC bridge rule connecting two disjoint zero-token cycles!
		org.antlr.v4.tool.Grammar sccG = new org.antlr.v4.tool.Grammar(
			"parser grammar SccBridge;\n" +
			"tokens { A, B, C, D }\n" +
			"c1a : c1b A | A ;\n" +
			"c1b : c1a B | bridge ;\n" +
			"bridge : c2a ;\n" +
			"c2a : c2b C | C ;\n" +
			"c2b : c2a D | D ;\n");
		sccG.atn = new org.antlr.v4.automata.ParserATNFactory(sccG).createATN();
		List<String> sccOut = org.antlr.v4.semantics.GrammarPerfLinter.analyze(sccG);
		assertTrue("Expected PL104 on cyclic SCCs c1a/c1b/c2a/c2b, got: " + sccOut,
			anyContainsAll(sccOut, "PL104", "c1a", "c1b", "c2a", "c2b"));
		assertFalse("Non-SCC bridge rule 'bridge' between disjoint cycles must NOT be reported in PL104: " + sccOut,
			anyContainsAll(sccOut, "PL104", "bridge"));
	}

	private static boolean anyContainsAll(List<String> lines, String... needles) {
		for (String line : lines) {
			boolean ok = true;
			for (String n : needles) {
				if (!line.contains(n)) {
					ok = false;
					break;
				}
			}
			if (ok) return true;
		}
		return false;
	}

	private boolean compileDir(File dir) throws Exception {
		File[] files = dir.listFiles();
		List<String> javaNames = new ArrayList<String>();
		if (files != null) {
			for (File f : files) {
				if (f.getName().endsWith(".java")) {
					javaNames.add(f.getName());
				}
			}
		}
		String saved = tmpdir;
		try {
			tmpdir = dir.getAbsolutePath();
			return compile(javaNames.toArray(new String[javaNames.size()]));
		}
		finally {
			tmpdir = saved;
		}
	}

	private String compileAndParseTree(File dir, String lexName, String parName, String ruleName,
									   String input, boolean clearDfaFirst) throws Exception {
		assertTrue("javac failed in " + dir, compileDir(dir));
		URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader());
		try {
			Class<?> lexCls = cl.loadClass(lexName);
			Class<?> parCls = cl.loadClass(parName);
			Lexer lex = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
				.newInstance(CharStreams.fromString(input));
			CommonTokenStream ts = new CommonTokenStream(lex);
			Parser par = (Parser) parCls.getConstructor(TokenStream.class).newInstance(ts);
			if (clearDfaFirst) {
				lex.getATN().clearDFA();
				par.getATN().clearDFA();
			}
			Method m = parCls.getMethod(ruleName);
			ParseTree tree = (ParseTree) m.invoke(par);
			assertEquals("Expected 0 syntax errors", 0, par.getNumberOfSyntaxErrors());
			return Trees.toStringTree(tree, Arrays.asList(par.getRuleNames()));
		}
		finally {
			cl.close();
		}
	}
}
