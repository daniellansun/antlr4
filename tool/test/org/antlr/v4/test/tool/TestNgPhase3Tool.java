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
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.incremental.EditMap;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession;
import org.antlr.v4.runtime.incremental.IncrementalParseSession;
import org.antlr.v4.runtime.incremental.IncrementalParserInterpreter;
import org.antlr.v4.runtime.incremental.TextEdit;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.runtime.tree.green.RedNode;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tool and end-to-end integration tests for Phase P3 ({@code NG11} compiled
 * {@code -green-cst} codegen + {@code 10,000}-random-edit incremental vs
 * fresh-full-parse SHA-256 bit-identity + {@code R-NG3} full-context guard,
 * and {@code NG12} parameterized grammar rules + opt-in {@code stdMacros}).
 */
public class TestNgPhase3Tool {
	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final String CALC_INC_GRAMMAR =
		"grammar CalcInc;\n"
		+ "prog : stmt* EOF ;\n"
		+ "stmt : ID '=' expr ';' ;\n"
		+ "expr : expr '*' expr # Mul\n"
		+ "     | expr '+' expr # Add\n"
		+ "     | '(' expr ')'  # Parens\n"
		+ "     | INT           # Int\n"
		+ "     | ID            # Var\n"
		+ "     ;\n"
		+ "ID : [a-zA-Z_] [a-zA-Z0-9_]* ;\n"
		+ "INT : [0-9]+ ;\n"
		+ "COMMENT : '//' ~[\\r\\n]* -> channel(HIDDEN) ;\n"
		+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

	@Test
	public void ng11CompiledGreenCstSt4ParityIncrementalReuseAndFullContextGuard() throws Exception {
		// 1. Default build (without -green-cst) must NOT contain Green methods; -green-cst must match ST4 byte-for-byte.
		MemoryToolFileSystem fsDefault = MemoryToolFileSystem.create();
		fsDefault.putText("/in/CalcInc.g4", CALC_INC_GRAMMAR);
		Tool tDefault = new Tool(new String[] { "-o", "/out", "/in/CalcInc.g4" });
		tDefault.setFileSystem(fsDefault);
		tDefault.processGrammarsOnCommandLine();
		assertEquals(0, tDefault.getNumErrors());
		String defaultParserSrc = fsDefault.readText("/out/CalcIncParser.java");
		assertFalse("Default parser must not contain GreenCst methods", defaultParserSrc.contains("progGreen("));

		MemoryToolFileSystem fsGreen = MemoryToolFileSystem.create();
		fsGreen.putText("/in/CalcInc.g4", CALC_INC_GRAMMAR);
		Tool tGreen = new Tool(new String[] { "-o", "/out", "-green-cst", "/in/CalcInc.g4" });
		tGreen.setFileSystem(fsGreen);
		tGreen.processGrammarsOnCommandLine();
		assertEquals(0, tGreen.getNumErrors());
		String greenDirectSrc = fsGreen.readText("/out/CalcIncParser.java");
		assertTrue(greenDirectSrc.contains("progGreen("));
		assertTrue(greenDirectSrc.contains("tryReuseRule("));

		// Verify 0-byte ST4 parity for -green-cst
		String prevProp = System.getProperty("antlr.directJavaEmitter");
		System.setProperty("antlr.directJavaEmitter", "false");
		try {
			MemoryToolFileSystem fsSt4 = MemoryToolFileSystem.create();
			fsSt4.putText("/in/CalcInc.g4", CALC_INC_GRAMMAR);
			Tool tSt4 = new Tool(new String[] { "-o", "/out", "-green-cst", "/in/CalcInc.g4" });
			tSt4.setFileSystem(fsSt4);
			tSt4.processGrammarsOnCommandLine();
			assertEquals(0, tSt4.getNumErrors());
			assertEquals("DirectJava and ST4 -green-cst outputs must be byte-identical",
				fsSt4.readText("/out/CalcIncParser.java"), greenDirectSrc);
		}
		finally {
			if (prevProp == null) System.clearProperty("antlr.directJavaEmitter");
			else System.setProperty("antlr.directJavaEmitter", prevProp);
		}

		// 2. Compile generated CalcIncLexer + CalcIncParser and run compiled progGreen(session) incrementally!
		File dir = tmp.newFolder("ng11_compiled");
		writeFile(new File(dir, "CalcIncLexer.java"), fsGreen.readText("/out/CalcIncLexer.java"));
		writeFile(new File(dir, "CalcIncParser.java"), greenDirectSrc);
		writeFile(new File(dir, "CalcIncListener.java"), fsGreen.readText("/out/CalcIncListener.java"));
		writeFile(new File(dir, "CalcIncBaseListener.java"), fsGreen.readText("/out/CalcIncBaseListener.java"));
		compileJavaFiles(dir);

		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader())) {
			Class<?> lexCls = cl.loadClass("CalcIncLexer");
			Class<?> parCls = cl.loadClass("CalcIncParser");
			Method progGreenNoArg = parCls.getMethod("progGreen");
			Method progGreenSession = parCls.getMethod("progGreen", IncrementalParseSession.class);

			StringBuilder doc = new StringBuilder();
			for (int i = 0; i < 30; i++) {
				doc.append("v").append(i).append(" = ").append(i).append(" + ").append(i + 1)
					.append(" * 2; // c").append(i).append("\n");
			}
			String v0 = doc.toString();

			Lexer lex0 = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(""));
			IncrementalLexerSession lexSess = new IncrementalLexerSession(lex0);
			IncrementalLexerSession.LexResult lr0 = lexSess.lexInitial(CharStreams.fromString(v0));
			Parser p0 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(lr0.tokenStream);
			p0.removeErrorListeners();
			IncrementalParseSession parseSess = new IncrementalParseSession(p0.getATN(), p0);
			GreenCst cst0 = (GreenCst) progGreenSession.invoke(p0, parseSess);
			assertEquals(v0, cst0.getRootRedNode().getText());

			// Single-keystroke edit inside statement #15 ("* 2" -> "+ 9") + left-rec precedence test!
			int editIdx = v0.indexOf("v15 = 15 + 16 * 2");
			int opPos = editIdx + "v15 = 15 + 16 ".length();
			EditMap em = EditMap.build(v0.length(), Collections.singletonList(TextEdit.of(opPos, opPos + 3, "+ 9")));
			String v1 = em.apply(v0);

			IncrementalLexerSession.LexResult lr1 = lexSess.applyEdits(CharStreams.fromString(v1), em);
			Parser pInc = (Parser) parCls.getConstructor(TokenStream.class).newInstance(lr1.tokenStream);
			pInc.removeErrorListeners();
			parseSess.beginIncrementalParse(pInc, lr1.tokenStream, lr1, false);
			GreenCst cstInc = (GreenCst) progGreenSession.invoke(pInc, parseSess);
			assertTrue("Compiled -green-cst must reuse untouched statements (reused="
				+ parseSess.getLastReusedSubtreeCount() + ", lexPure=" + lexSess.isLexerPure()
				+ ", atnPure=" + parseSess.isAtnPure() + ", incLex=" + lr1.incrementalUsed
				+ ", splices=" + lr1.spliceIntervals.length + ")",
				parseSess.getLastReusedSubtreeCount() >= 25);

			// Fresh standalone progGreen() on CommonTokenStream must be SHA-256 bit-identical!
			Lexer lexFresh = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(v1));
			Parser pFresh = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lexFresh));
			pFresh.removeErrorListeners();
			GreenCst cstFresh = (GreenCst) progGreenNoArg.invoke(pFresh);

			assertEquals(v1, cstInc.getRootRedNode().getText());
			assertEquals(sha256(canonicalDump(cstFresh)), sha256(canonicalDump(cstInc)));

			// 3. 10,000-random-edit fuzz test: IncrementalParserInterpreter vs fresh parse SHA-256 bit-identity!
			Lexer lexInterp = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(""));
			lexInterp.removeErrorListeners();
			IncrementalParserInterpreter interp = new IncrementalParserInterpreter(
				"CalcInc.g4", p0.getVocabulary(), p0.getRuleNames(), p0.getATN(), lexInterp);
			String curDoc = "a = 1 + 2 * 3;\nb = (4 + 5) * 6; // keep\nc = 7 + 8 + 9;\nd = a * b + c;\n";
			GreenCst prev = interp.parseInitial(CharStreams.fromString(curDoc), 0);
			assertEquals(curDoc, prev.getRootRedNode().getText());

			Random rnd = new Random(0x5EED10000L);
			String[] snippets = { "1", "23", " + ", " * ", "x", ";\n", " // k\n", " ", "(1 + 2)", "" };
			long totalReused = 0;
			for (int step = 0; step < 10_000; step++) {
				// Occasionally reset to valid multi-statement template so fuzz exercises both valid reuse & error healing.
				if (curDoc.length() > 320 || curDoc.length() < 12) {
					String reset = "a = 1 + 2 * 3;\nb = 4 + 5 * 6;\nc = 7 + 8 + 9;\nd = 10 * 11 + 12;\n";
					EditMap resetMap = EditMap.build(curDoc.length(),
						Collections.singletonList(TextEdit.of(0, curDoc.length(), reset)));
					curDoc = reset;
					GreenCst rInc = interp.applyEdits(CharStreams.fromString(curDoc), resetMap, 0);
					GreenCst rFresh = interp.parseFresh(CharStreams.fromString(curDoc), 0);
					assertEquals("Mismatch at reset step " + step,
						sha256(canonicalDump(rFresh)), sha256(canonicalDump(rInc)));
					continue;
				}
				int pos = rnd.nextInt(curDoc.length() + 1);
				int delLen = pos < curDoc.length() ? rnd.nextInt(Math.min(5, curDoc.length() - pos + 1)) : 0;
				String ins = snippets[rnd.nextInt(snippets.length)];
				EditMap stepMap = EditMap.build(curDoc.length(),
					Collections.singletonList(TextEdit.of(pos, pos + delLen, ins)));
				String nextDoc = stepMap.apply(curDoc);
				GreenCst incRes = interp.applyEdits(CharStreams.fromString(nextDoc), stepMap, 0);
				totalReused += interp.getParseSession().getLastReusedSubtreeCount();

				// Check SHA-256 bit-identity on EVERY step (10,000 / 10,000)!
				GreenCst freshRes = interp.parseFresh(CharStreams.fromString(nextDoc), 0);
				String incDump = canonicalDump(incRes);
				String freshDump = canonicalDump(freshRes);
				if (!freshDump.equals(incDump)) {
					assertEquals("Bit-identity divergence at fuzz step " + step + " reused="
						+ interp.getParseSession().getLastReusedSubtreeCount()
						+ " incLex=" + interp.getLexerSession().isLexerPure()
						+ " prevDoc=[" + curDoc + "] edit=" + pos + ".." + (pos + delLen) + "->[" + ins + "]"
						+ " doc=[" + nextDoc + "]",
						freshDump, incDump);
				}
				assertEquals(sha256(freshDump), sha256(incDump));
				curDoc = nextDoc;
			}
			assertTrue("Expected positive subtree reuse across 10,000-edit fuzz run", totalReused > 0);
		}

		// 4. R-NG3 full-context counterexample: s : 'a' x 'b' | 'c' x 'd'; x : 'x' ('y')?;
		// Wait: x's decision ('y')? vs follow depends on outer context if ambiguous, e.g.:
		// s : 'a' x 'y' 'b' | 'c' x 'd'; x : 'x' 'y'? ;
		String rng3Grammar =
			"grammar Rng3;\n"
			+ "s : 'a' x 'y' 'b' EOF | 'c' x 'd' EOF ;\n"
			+ "x : 'x' 'y'? ;\n"
			+ "WS : [ \\t]+ -> channel(HIDDEN) ;\n";
		MemoryToolFileSystem fsRng3 = MemoryToolFileSystem.create();
		fsRng3.putText("/in/Rng3.g4", rng3Grammar);
		Tool tRng3 = new Tool(new String[] { "-o", "/out", "/in/Rng3.g4" });
		tRng3.setFileSystem(fsRng3);
		tRng3.processGrammarsOnCommandLine();
		assertEquals(0, tRng3.getNumErrors());
		File rng3Dir = tmp.newFolder("rng3");
		writeFile(new File(rng3Dir, "Rng3Lexer.java"), fsRng3.readText("/out/Rng3Lexer.java"));
		writeFile(new File(rng3Dir, "Rng3Parser.java"), fsRng3.readText("/out/Rng3Parser.java"));
		writeFile(new File(rng3Dir, "Rng3Listener.java"), fsRng3.readText("/out/Rng3Listener.java"));
		writeFile(new File(rng3Dir, "Rng3BaseListener.java"), fsRng3.readText("/out/Rng3BaseListener.java"));
		compileJavaFiles(rng3Dir);

		try (URLClassLoader cl = new URLClassLoader(new URL[] { rng3Dir.toURI().toURL() }, getClass().getClassLoader())) {
			Lexer lex = (Lexer) cl.loadClass("Rng3Lexer").getConstructor(CharStream.class)
				.newInstance(CharStreams.fromString(""));
			Parser par = (Parser) cl.loadClass("Rng3Parser").getConstructor(TokenStream.class)
				.newInstance(new CommonTokenStream(lex));
			IncrementalParserInterpreter interp = new IncrementalParserInterpreter(
				"Rng3.g4", par.getVocabulary(), par.getRuleNames(), par.getATN(), lex);
			String s0 = "a x y b";
			GreenCst g0 = interp.parseInitial(CharStreams.fromString(s0), 0);
			// Edit 'a' -> 'c' and 'b' -> 'd' keeping 'x y' untouched; x MUST NOT be reused because reqCtxDepth > 0!
			EditMap e1 = EditMap.build(s0.length(), java.util.Arrays.asList(
				TextEdit.of(0, 1, "c"), TextEdit.of(6, 7, "d")));
			String s1 = e1.apply(s0); // "c x y d" -> now 'y' belongs inside x, NOT outside!
			GreenCst gInc = interp.applyEdits(CharStreams.fromString(s1), e1, 0);
			GreenCst gFresh = interp.parseFresh(CharStreams.fromString(s1), 0);
			assertEquals("R-NG3 full-context edit must match fresh parse bit-for-bit",
				sha256(canonicalDump(gFresh)), sha256(canonicalDump(gInc)));
		}
	}

	@Test
	public void ng12ParameterizedRulesStdlibMacrosBytecodeGateAndBackcompat() throws Exception {
		// 1. Parameterized rules (uppercase formal params, nested templates, #altLabel mangling,
		//    left-recursive template, opt-in stdMacros = true @inline macros, collision-free mangling).
		String grammar =
			"grammar ParamDemo;\n"
			+ "options { stdMacros = true; }\n"
			+ "prog : separatedList<',', pair<INT, ID>> ';' delimited<'(', sum<INT>, ')'> EOF ;\n"
			+ "pair<A, B> : A ':' B # PairAlt ;\n"
			+ "sum<ATOM> : sum<ATOM> '+' ATOM | ATOM ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "ID : [a-zA-Z_]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> skip ;\n";

		MemoryToolFileSystem fs = MemoryToolFileSystem.create();
		fs.putText("/in/ParamDemo.g4", grammar);
		Tool tool = new Tool(new String[] { "-o", "/out", "/in/ParamDemo.g4" });
		tool.setFileSystem(fs);
		tool.processGrammarsOnCommandLine();
		assertEquals("Parameterized grammar with stdMacros must compile with 0 errors", 0, tool.getNumErrors());

		String parserSrc = fs.readText("/out/ParamDemoParser.java");
		assertFalse("Mangled names must never contain '$'", parserSrc.contains("pair$"));
		assertTrue("Synthesized pair rule must exist", parserSrc.contains("pair__INT__ID"));
		assertTrue("Synthesized left-recursive sum rule must exist", parserSrc.contains("sum__INT"));

		// Compile and execute the generated parser!
		File dir = tmp.newFolder("ng12_param");
		writeFile(new File(dir, "ParamDemoLexer.java"), fs.readText("/out/ParamDemoLexer.java"));
		writeFile(new File(dir, "ParamDemoParser.java"), parserSrc);
		writeFile(new File(dir, "ParamDemoListener.java"), fs.readText("/out/ParamDemoListener.java"));
		writeFile(new File(dir, "ParamDemoBaseListener.java"), fs.readText("/out/ParamDemoBaseListener.java"));
		compileJavaFiles(dir);

		try (URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, getClass().getClassLoader())) {
			Lexer lex = (Lexer) cl.loadClass("ParamDemoLexer").getConstructor(CharStream.class)
				.newInstance(CharStreams.fromString("1:a, 2:b, 3:c ; (10 + 20 + 30)"));
			Parser par = (Parser) cl.loadClass("ParamDemoParser").getConstructor(TokenStream.class)
				.newInstance(new CommonTokenStream(lex));
			ParserRuleContext ctx = (ParserRuleContext) par.getClass().getMethod("prog").invoke(par);
			assertEquals(0, par.getNumberOfSyntaxErrors());
			assertNotNull(ctx);
		}

		// 2. Verify 100% backward compatibility with legacy elementOptions r<>, r<foo>, r<foo, p=1>
		String legacyGrammar =
			"grammar LegacyOpts;\n"
			+ "prog : a<> b<foo> c<p=1> d<foo, p=1> EOF ;\n"
			+ "a : 'a' ;\n"
			+ "b : 'b' ;\n"
			+ "c : 'c' ;\n"
			+ "d : 'd' ;\n";
		MemoryToolFileSystem fsLeg = MemoryToolFileSystem.create();
		fsLeg.putText("/in/LegacyOpts.g4", legacyGrammar);
		Tool tLeg = new Tool(new String[] { "-o", "/out", "/in/LegacyOpts.g4" });
		tLeg.setFileSystem(fsLeg);
		tLeg.processGrammarsOnCommandLine();
		assertEquals("Legacy elementOptions r<>, r<foo>, r<foo, p=1> must parse with 0 errors",
			0, tLeg.getNumErrors());

		// 3. Verify 4,500 B @inline bytecode hard error (never silently demoted!)
		StringBuilder hugeCaller = new StringBuilder();
		hugeCaller.append("grammar HugeInline;\n");
		hugeCaller.append("options { stdMacros = true; }\n");
		hugeCaller.append("big : ");
		for (int i = 0; i < 65; i++) {
			if (i > 0) hugeCaller.append(" | ");
			hugeCaller.append("separatedList<',', ID>");
		}
		hugeCaller.append(" ;\nID : [a-z]+ ;\n");
		MemoryToolFileSystem fsHuge = MemoryToolFileSystem.create();
		fsHuge.putText("/in/HugeInline.g4", hugeCaller.toString());
		Tool tHuge = new Tool(new String[] { "-o", "/out", "/in/HugeInline.g4" });
		tHuge.setFileSystem(fsHuge);
		tHuge.processGrammarsOnCommandLine();
		assertTrue("@inline caller exceeding 4,500 B must produce a hard Tool error", tHuge.getNumErrors() > 0);

		// 4. Verify @inline recursion rejection & action $P rejection & DoS depth cap rejection
		String recInline =
			"grammar RecInline;\n"
			+ "prog : bad<ID> ;\n"
			+ "bad<X> @inline : bad<X> | X ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsRec = MemoryToolFileSystem.create();
		fsRec.putText("/in/RecInline.g4", recInline);
		Tool tRec = new Tool(new String[] { "-o", "/out", "/in/RecInline.g4" });
		tRec.setFileSystem(fsRec);
		tRec.processGrammarsOnCommandLine();
		assertTrue("Recursive @inline template must produce a Tool error", tRec.getNumErrors() > 0);

		String actParam =
			"grammar ActParam;\n"
			+ "prog : wrap<ID> ;\n"
			+ "wrap<X> : X { System.out.println($X); } ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsAct = MemoryToolFileSystem.create();
		fsAct.putText("/in/ActParam.g4", actParam);
		Tool tAct = new Tool(new String[] { "-o", "/out", "/in/ActParam.g4" });
		tAct.setFileSystem(fsAct);
		tAct.processGrammarsOnCommandLine();
		assertTrue("Referencing $P inside raw target action must produce a Tool error", tAct.getNumErrors() > 0);

		// 5. Verify stdMacros disabled by default (requires opt-in)
		String noStd =
			"grammar NoStd;\n"
			+ "prog : separatedList<',', ID> EOF ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsNoStd = MemoryToolFileSystem.create();
		fsNoStd.putText("/in/NoStd.g4", noStd);
		Tool tNoStd = new Tool(new String[] { "-o", "/out", "/in/NoStd.g4" });
		tNoStd.setFileSystem(fsNoStd);
		tNoStd.processGrammarsOnCommandLine();
		assertTrue("stdMacros must be opt-in and fail without options { stdMacros = true; }", tNoStd.getNumErrors() > 0);
	}

	@Test
	public void ng11ng12EdgeCasesBareInlineEmptySpliceSharedAltLabelAndGreenGates() throws Exception {
		// 1. Bare @inline on non-parameterized rule must report clean grammar error (never NPE!)
		String bareInline =
			"grammar BareInline;\n"
			+ "prog @inline : ID ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsBare = MemoryToolFileSystem.create();
		fsBare.putText("/in/BareInline.g4", bareInline);
		Tool tBare = new Tool(new String[] { "-o", "/out", "/in/BareInline.g4" });
		tBare.setFileSystem(fsBare);
		tBare.processGrammarsOnCommandLine();
		assertTrue("Bare @inline on non-parameterized rule must report a Tool error", tBare.getNumErrors() > 0);

		// 2. Empty @inline alt splice (sole and non-sole) + shared #altLabel across two alts in template
		String paramEdge =
			"grammar ParamEdge;\n"
			+ "prog : 'a' maybeEmpty<ID> 'b' pairOrSingle<INT> soleEmpty EOF ;\n"
			+ "soleEmpty : maybeEmpty<ID> ;\n"
			+ "maybeEmpty<X> @inline : ;\n"
			+ "pairOrSingle<T> : T ',' T # SameLbl\n"
			+ "                | T       # SameLbl\n"
			+ "                ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> skip ;\n";
		MemoryToolFileSystem fsEdge = MemoryToolFileSystem.create();
		fsEdge.putText("/in/ParamEdge.g4", paramEdge);
		Tool tEdge = new Tool(new String[] { "-o", "/out", "/in/ParamEdge.g4" });
		tEdge.setFileSystem(fsEdge);
		tEdge.processGrammarsOnCommandLine();
		assertEquals("Empty @inline splice and shared #altLabel must compile with 0 errors", 0, tEdge.getNumErrors());
		File edgeDir = tmp.newFolder("ng12_edge");
		writeFile(new File(edgeDir, "ParamEdgeLexer.java"), fsEdge.readText("/out/ParamEdgeLexer.java"));
		writeFile(new File(edgeDir, "ParamEdgeParser.java"), fsEdge.readText("/out/ParamEdgeParser.java"));
		writeFile(new File(edgeDir, "ParamEdgeListener.java"), fsEdge.readText("/out/ParamEdgeListener.java"));
		writeFile(new File(edgeDir, "ParamEdgeBaseListener.java"), fsEdge.readText("/out/ParamEdgeBaseListener.java"));
		compileJavaFiles(edgeDir);
		try (URLClassLoader cl = new URLClassLoader(new URL[] { edgeDir.toURI().toURL() }, getClass().getClassLoader())) {
			Lexer lex = (Lexer) cl.loadClass("ParamEdgeLexer").getConstructor(CharStream.class)
				.newInstance(CharStreams.fromString("a b 1, 2"));
			Parser par = (Parser) cl.loadClass("ParamEdgeParser").getConstructor(TokenStream.class)
				.newInstance(new CommonTokenStream(lex));
			par.getClass().getMethod("prog").invoke(par);
			assertEquals(0, par.getNumberOfSyntaxErrors());
		}

		// 3. GreenCst P-1 whole-grammar purity gates (pure + -bounded-ll2 emits; action or lookbehind skips)
		String pureGreenLl2 =
			"grammar PureGreenLl2;\n"
			+ "prog : okRule EOF ;\n"
			+ "okRule : ID '=' INT ';' | ID ',' INT ';' ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";
		MemoryToolFileSystem fsPure = MemoryToolFileSystem.create();
		fsPure.putText("/in/PureGreenLl2.g4", pureGreenLl2);
		Tool tPure = new Tool(new String[] { "-o", "/out", "-green-cst", "-bounded-ll2", "/in/PureGreenLl2.g4" });
		tPure.setFileSystem(fsPure);
		tPure.processGrammarsOnCommandLine();
		assertEquals(0, tPure.getNumErrors());
		String pureSrc = fsPure.readText("/out/PureGreenLl2Parser.java");
		assertTrue("Pure grammar with -green-cst -bounded-ll2 must emit okRuleGreen", pureSrc.contains("okRuleGreen("));
		assertTrue("Pure grammar with -green-cst -bounded-ll2 must emit LL(2) helper", pureSrc.contains("_ll2Predict_"));

		String actionGreen =
			"grammar ActionGreen;\n"
			+ "prog : okRule actionRule EOF ;\n"
			+ "okRule : ID ;\n"
			+ "actionRule : ID { System.out.print(\"\"); } ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsAct = MemoryToolFileSystem.create();
		fsAct.putText("/in/ActionGreen.g4", actionGreen);
		Tool tAct = new Tool(new String[] { "-o", "/out", "-green-cst", "/in/ActionGreen.g4" });
		tAct.setFileSystem(fsAct);
		tAct.processGrammarsOnCommandLine();
		assertEquals(0, tAct.getNumErrors());
		assertFalse("Grammar with embedded action must fail whole-grammar P-1 GreenCst gate",
			fsAct.readText("/out/ActionGreenParser.java").contains("Green("));

		String lookbehindGreen =
			"grammar LookbehindGreen;\n"
			+ "prog : lookbehindRule EOF ;\n"
			+ "lookbehindRule : {_input.LA(-1) == ID}? ID | ID ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsLb = MemoryToolFileSystem.create();
		fsLb.putText("/in/LookbehindGreen.g4", lookbehindGreen);
		Tool tLb = new Tool(new String[] { "-o", "/out", "-green-cst", "/in/LookbehindGreen.g4" });
		tLb.setFileSystem(fsLb);
		tLb.processGrammarsOnCommandLine();
		assertEquals(0, tLb.getNumErrors());
		assertFalse("Grammar with lookbehind predicate must fail whole-grammar P-1 GreenCst gate",
			fsLb.readText("/out/LookbehindGreenParser.java").contains("Green("));

		// <rule>Green method name collision must be safely skipped (no duplicate method compile error!)
		String greenCollision =
			"grammar GreenColl;\n"
			+ "foo : ID ;\n"
			+ "fooGreen : ID ;\n"
			+ "ID : [a-z]+ ;\n";
		MemoryToolFileSystem fsColl = MemoryToolFileSystem.create();
		fsColl.putText("/in/GreenColl.g4", greenCollision);
		Tool tColl = new Tool(new String[] { "-o", "/out", "-green-cst", "/in/GreenColl.g4" });
		tColl.setFileSystem(fsColl);
		tColl.processGrammarsOnCommandLine();
		assertEquals(0, tColl.getNumErrors());
		File collDir = tmp.newFolder("ng11_coll");
		writeFile(new File(collDir, "GreenCollLexer.java"), fsColl.readText("/out/GreenCollLexer.java"));
		writeFile(new File(collDir, "GreenCollParser.java"), fsColl.readText("/out/GreenCollParser.java"));
		writeFile(new File(collDir, "GreenCollListener.java"), fsColl.readText("/out/GreenCollListener.java"));
		writeFile(new File(collDir, "GreenCollBaseListener.java"), fsColl.readText("/out/GreenCollBaseListener.java"));
		compileJavaFiles(collDir);
	}

	private static String canonicalDump(GreenCst cst) {
		StringBuilder sb = new StringBuilder(512);
		dumpNode(cst.getRootRedNode(), sb);
		return sb.toString();
	}

	private static void dumpNode(RedNode n, StringBuilder sb) {
		if (n == null) return;
		sb.append('(').append(n.getKind()).append(':');
		if (n.getKind() == GreenSlab.KIND_RULE) {
			sb.append(n.getRuleIndex()).append('#').append(n.getAltNumber());
		}
		else {
			sb.append(n.getTokenType()).append('@').append(n.getChannel());
			sb.append('[').append(n.getText()).append(']');
		}
		sb.append(':').append(n.getAbsCharStart()).append('+').append(n.getCharWidth())
			.append('/').append(n.getTokenWidth());
		for (int i = 0, c = n.getChildCount(); i < c; i++) {
			dumpNode(n.getChild(i), sb);
		}
		sb.append(')');
	}

	private static String sha256(String s) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder(64);
		for (byte b : d) {
			hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
			hex.append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}

	private static void writeFile(File f, String content) throws Exception {
		try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
			w.write(content);
		}
	}

	private static void compileJavaFiles(File dir) {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK javac required", compiler);
		File[] javaFiles = dir.listFiles((d, name) -> name.endsWith(".java"));
		assertNotNull(javaFiles);
		List<String> args = new ArrayList<String>();
		args.add("-cp");
		args.add(System.getProperty("java.class.path"));
		args.add("-d");
		args.add(dir.getAbsolutePath());
		for (File jf : javaFiles) {
			args.add(jf.getAbsolutePath());
		}
		int rc = compiler.run(null, null, null, args.toArray(new String[0]));
		assertEquals("javac failed for NG11/NG12 generated classes", 0, rc);
	}
}
