/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.staticdfa.StaticDfaEncoder;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.StaticParserDfaSupport;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.StaticLexerDfaSupport;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end verification suite for Wave 3 {@code EF9} ({@code -static-lexer-dfa}
 * and {@code -static-parser-dfa}):
 * <ul>
 *   <li>Multi-segment Base64 / varint / RLE wire encoding and corrupt-blob resilience;</li>
 *   <li>0-byte ST4 vs {@link DirectJavaCodeEmitter} parity across lexer, monolithic parser,
 *       and {@code -split-parser} ({@code <P>DFA.java} placement, lean {@code <P>.java});</li>
 *   <li>Zero {@code CONSTANT_InvokeDynamic} and Java 8 major version {@code 52} in generated classes;</li>
 *   <li>Lazy {@code StaticDfaHolder} class initialization isolation;</li>
 *   <li>Token/tree/error/profiling bit-identity vs default-compiled recognizers across
 *       keywords, non-greedy comments, hidden/skip channels, streaming frontier scanning,
 *       non-ASCII {@code EDGE_MISS} escape, {@code ATN.clearDFA()} retention, SLL conflicts,
 *       left-recursive precedence cutoffs, {@code NoViableAltException} dead-end parity,
 *       and {@link WeakReference} custom {@link URLClassLoader} GC unloadability.</li>
 * </ul>
 */
public class TestWave3Ef9StaticDfaCodegen {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	private static final String COMBINED_GRAMMAR =
		"grammar Ef9Sample;\n" +
		"prog : (stmt ';')+ EOF ;\n" +
		"stmt : callA | callB | decl | expr ;\n" +
		"callA : ctxRule ',' ;\n" +
		"callB : ctxRule ':' ;\n" +
		"ctxRule : ID ID | ID ID ':' ;\n" +
		"decl : KW_LET ID '=' expr | KW_VAR ID '=' expr | KW_DEF ID '(' ')' '=' expr ;\n" +
		"expr : expr ('*'|'/') expr\n" +
		"     | expr ('+'|'-') expr\n" +
		"     | '(' expr ')'\n" +
		"     | ID\n" +
		"     | INT\n" +
		"     ;\n" +
		"KW_IF     : 'if' ;\n" +
		"KW_ELSE   : 'else' ;\n" +
		"KW_WHILE  : 'while' ;\n" +
		"KW_FOR    : 'for' ;\n" +
		"KW_RETURN : 'return' ;\n" +
		"KW_CLASS  : 'class' ;\n" +
		"KW_PUBLIC : 'public' ;\n" +
		"KW_STATIC : 'static' ;\n" +
		"KW_FINAL  : 'final' ;\n" +
		"KW_VOID   : 'void' ;\n" +
		"KW_LET    : 'let' ;\n" +
		"KW_VAR    : 'var' ;\n" +
		"KW_DEF    : 'def' ;\n" +
		"KW_TRUE   : 'true' ;\n" +
		"KW_FALSE  : 'false' ;\n" +
		"KW_NULL   : 'null' ;\n" +
		"ID        : [a-zA-Z_\\u00E0-\\u00F6] [a-zA-Z0-9_\\u00E0-\\u00F6]* ;\n" +
		"INT       : [0-9]+ ;\n" +
		"BLOCK_CMT : '/*' .*? '*/' -> channel(HIDDEN) ;\n" +
		"LINE_CMT  : '//' ~[\\r\\n]* -> channel(HIDDEN) ;\n" +
		"WS        : [ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void testEncoderMultiSegmentAndCorruptBlobFallback() throws Exception {
		// 1. Multi-segment > 65,532 chars Base64 split
		StaticDfaEncoder enc = new StaticDfaEncoder(64000);
		for (int i = 0; i < 60000; i++) {
			enc.writeByte(i & 0xFF);
		}
		List<String> segs = StaticDfaEncoder.toBase64Segments(enc.toByteArray());
		assertNotNull(segs);
		assertEquals(2, segs.size());
		for (String seg : segs) {
			assertTrue("Segment exceeds 65,532 chars: " + seg.length(),
				seg.length() <= StaticDfaEncoder.MAX_BASE64_SEGMENT_CHARS);
			assertEquals("Segment must be 4-aligned", 0, seg.length() % 4);
		}
		assertTrue(StaticDfaEncoder.toBase64Segments(new byte[0]).isEmpty());

		// 2. Corrupt/truncated lexer and parser blobs degrade gracefully without throwing
		Grammar g = new Grammar(COMBINED_GRAMMAR);
		g.tool.process(g, false);
		ATN parserAtn = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(g.atn, null));
		ATN lexerAtn = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(g.implicitLexer.atn, null));

		StaticLexerDfaSupport.BlobSource badLexSrc = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : null; }
		};
		StaticLexerDfaSupport.register(lexerAtn, badLexSrc);
		StaticParserDfaSupport.BlobSource badParseSrc = new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? "!!!bad!!!" : null; }
		};
		StaticParserDfaSupport.register(parserAtn, badParseSrc);

		// Null arguments & wrong ATN type must be harmless no-ops
		StaticLexerDfaSupport.register(null, badLexSrc);
		StaticLexerDfaSupport.register(lexerAtn, null);
		StaticLexerDfaSupport.register(parserAtn, badLexSrc);
		StaticParserDfaSupport.register(null, badParseSrc);
		StaticParserDfaSupport.register(parserAtn, null);
		StaticParserDfaSupport.register(lexerAtn, badParseSrc);

		// Invoke package-private decoders directly via reflection to verify graceful null/empty degradation
		Class<?> lexDec = Class.forName("org.antlr.v4.runtime.dfa.StaticLexerDfaDecoder");
		Method lexDecode = lexDec.getDeclaredMethod("decodeAndPublishAll",
			DFA.class, int.class, StaticLexerDfaSupport.BlobSource.class);
		lexDecode.setAccessible(true);
		assertNull(lexDecode.invoke(null, lexerAtn.modeToDFA[0], 0, badLexSrc));

		Class<?> parseDec = Class.forName("org.antlr.v4.runtime.atn.StaticParserDfaDecoder");
		Method parseDecode = parseDec.getDeclaredMethod("decode",
			ATN.class, StaticParserDfaSupport.BlobSource.class);
		parseDecode.setAccessible(true);
		Object parsed = parseDecode.invoke(null, parserAtn, badParseSrc);
		assertNull(parsed);
	}

	@Test
	public void testZeroByteSt4VsDirectJavaParityAndDefaultZeroEmission() throws Exception {
		// Base Target defaults are strictly false
		Grammar gDefault = new Grammar(COMBINED_GRAMMAR);
		gDefault.tool.process(gDefault, false);
		CodeGenerator defaultGen = new CodeGenerator(gDefault);
		Target defaultTarget = defaultGen.getTarget();
		assertTrue(defaultTarget instanceof JavaTarget);
		assertFalse(defaultTarget.supportsStaticLexerDfa());
		assertFalse(defaultTarget.supportsStaticParserDfa());
		String defaultParserCode = defaultGen.generateParser().render();
		assertFalse(defaultParserCode.contains("StaticDfaHolder"));
		assertFalse(defaultParserCode.contains("StaticParserDfaSupport"));

		// 1. Lexer ST4 vs DirectJava parity with -static-lexer-dfa
		Grammar gLex = new Grammar(COMBINED_GRAMMAR);
		gLex.tool.gen_static_lexer_dfa = true;
		gLex.tool.process(gLex, false);
		Grammar implicitLex = gLex.implicitLexer;
		CodeGenerator lexGen = new CodeGenerator(implicitLex);
		int lexWidth = lexGen.getTarget().getCompactLineWidth();
		OutputModelObject lexSt4Model = createLexerController(lexGen, false).buildLexerOutputModel(false);
		OutputModelObject lexDirModel = createLexerController(lexGen, true).buildLexerOutputModel(false);
		String lexSt4 = CodegenTestSupport.renderSt4(lexGen, lexSt4Model, SourceType.SOURCE, lexWidth);
		String lexDirect = DirectJavaCodeEmitter.renderToString(lexDirModel, SourceType.SOURCE, lexWidth);
		assertTrue("Lexer must emit StaticDfaHolder", lexSt4.contains("StaticDfaHolder"));
		assertTrue("Lexer must register via StaticLexerDfaSupport", lexSt4.contains("StaticLexerDfaSupport.register(_ATN"));
		assertEquals("Lexer ST4 vs DirectJava must be 0-byte identical", lexSt4, lexDirect);

		// 2. Monolithic Parser ST4 vs DirectJava parity with -static-parser-dfa
		Grammar gParse = new Grammar(COMBINED_GRAMMAR);
		gParse.tool.gen_static_parser_dfa = true;
		gParse.tool.process(gParse, false);
		CodeGenerator parseGen = new CodeGenerator(gParse);
		int parseWidth = parseGen.getTarget().getCompactLineWidth();
		OutputModelObject parseSt4Model = CodegenTestSupport.createController(parseGen, false).buildParserOutputModel(false);
		OutputModelObject parseDirModel = CodegenTestSupport.createController(parseGen, true).buildParserOutputModel(false);
		String parseSt4 = CodegenTestSupport.renderSt4(parseGen, parseSt4Model, SourceType.SOURCE, parseWidth);
		String parseDirect = DirectJavaCodeEmitter.renderToString(parseDirModel, SourceType.SOURCE, parseWidth);
		assertTrue("Parser must emit StaticDfaHolder", parseSt4.contains("StaticDfaHolder"));
		assertTrue("Parser must register via StaticParserDfaSupport", parseSt4.contains("StaticParserDfaSupport.register(_ATN"));
		assertEquals("Monolithic Parser ST4 vs DirectJava must be 0-byte identical", parseSt4, parseDirect);

		// 3. Split-Parser ST4 vs DirectJava parity with -split-parser -static-parser-dfa
		Grammar gSplit = new Grammar(COMBINED_GRAMMAR);
		gSplit.tool.gen_split_parser = true;
		gSplit.tool.gen_static_parser_dfa = true;
		gSplit.tool.process(gSplit, false);
		CodeGenerator splitGen = new CodeGenerator(gSplit);
		int splitWidth = splitGen.getTarget().getCompactLineWidth();
		OutputModelObject splitSt4Model = CodegenTestSupport.createController(splitGen, false).buildParserOutputModel(SourceType.SOURCE_LEAN);
		OutputModelObject splitDirModel = CodegenTestSupport.createController(splitGen, true).buildParserOutputModel(SourceType.SOURCE_LEAN);

		String dfaSt4 = CodegenTestSupport.renderSt4(splitGen, splitSt4Model, SourceType.SOURCE_DFA, splitWidth);
		String dfaDirect = DirectJavaCodeEmitter.renderToString(splitDirModel, SourceType.SOURCE_DFA, splitWidth);
		assertTrue("<P>DFA.java must embed StaticDfaHolder", dfaSt4.contains("StaticDfaHolder"));
		assertEquals("Split DFA ST4 vs DirectJava must be 0-byte identical", dfaSt4, dfaDirect);

		String leanSt4 = CodegenTestSupport.renderSt4(splitGen, splitSt4Model, SourceType.SOURCE_LEAN, splitWidth);
		String leanDirect = DirectJavaCodeEmitter.renderToString(splitDirModel, SourceType.SOURCE_LEAN, splitWidth);
		assertFalse("Lean <P>.java must NOT embed StaticDfaHolder", leanSt4.contains("StaticDfaHolder"));
		assertEquals("Split Lean ST4 vs DirectJava must be 0-byte identical", leanSt4, leanDirect);
	}

	@Test
	public void testEndToEndStaticDfaExecutionBitIdentityAndSplitParser() throws Exception {
		File defDir = tmp.newFolder("def_build");
		File aotDir = tmp.newFolder("aot_build");
		File splitDir = tmp.newFolder("split_build");

		generateAndCompile(defDir, COMBINED_GRAMMAR, "Ef9Sample.g4");
		generateAndCompile(aotDir, COMBINED_GRAMMAR, "Ef9Sample.g4", "-static-lexer-dfa", "-static-parser-dfa");
		generateAndCompile(splitDir, COMBINED_GRAMMAR, "Ef9Sample.g4", "-split-parser", "-static-lexer-dfa", "-static-parser-dfa");

		// Verify Java 8 major version (52) and ZERO CONSTANT_InvokeDynamic (tag 18) across ALL generated classes
		assertNoInvokeDynamicAndMajor52(aotDir);
		assertNoInvokeDynamicAndMajor52(splitDir);

		String validInput =
			"/* block comment */\n" +
			"let x = 1 + 2 * 3 - (4 / 2);\n" +
			"var café = x + 10; // line comment\n" +
			"def fn() = (café * 2) + 1;\n" +
			"a b ,;\n" +
			"a b : :;\n" +
			"foo bar :;\n";

		String errorInput = "let x = + * ;";

		try (TrackingClassLoader defCl = new TrackingClassLoader(defDir, getClass().getClassLoader());
			 TrackingClassLoader aotCl = new TrackingClassLoader(aotDir, getClass().getClassLoader());
			 TrackingClassLoader splitCl = new TrackingClassLoader(splitDir, getClass().getClassLoader())) {

			// Verify lazy StaticDfaHolder isolation: loading & initializing Ef9SampleLexer/Parser does NOT load StaticDfaHolder!
			Class<?> aotLexerCls = Class.forName("Ef9SampleLexer", true, aotCl);
			Class<?> aotParserCls = Class.forName("Ef9SampleParser", true, aotCl);
			assertNull("StaticDfaHolder must NOT load during lexer <clinit>",
				aotCl.checkLoaded("Ef9SampleLexer$StaticDfaHolder"));
			assertNull("StaticDfaHolder must NOT load during parser <clinit>",
				aotCl.checkLoaded("Ef9SampleParser$StaticDfaHolder"));

			// Token-by-token parity (standard CommonTokenStream + streaming frontier)
			List<String> defTokens = lexAll(defCl, "Ef9SampleLexer", validInput, false);
			List<String> aotTokens = lexAll(aotCl, "Ef9SampleLexer", validInput, false);
			List<String> aotStreamTokens = lexAll(aotCl, "Ef9SampleLexer", validInput, true);
			assertEquals("AOT lexer tokens must match default lexer", defTokens, aotTokens);
			assertEquals("AOT streaming frontier tokens must match default lexer", defTokens, aotStreamTokens);

			// Verify StaticDfaHolder WAS loaded lazily and AOT FlatLexerTable survives non-ASCII escape + clearDFA()
			assertNotNull("StaticDfaHolder should load on first lex",
				aotCl.checkLoaded("Ef9SampleLexer$StaticDfaHolder"));
			ATN aotLexAtn = (ATN) aotLexerCls.getField("_ATN").get(null);
			DFA mode0Dfa = aotLexAtn.modeToDFA[0];
			Object aotFlat = readField(mode0Dfa, "flatLexer");
			assertNotNull("AOT FlatLexerTable must be installed on mode 0", aotFlat);
			assertEquals("Installed table must be marked AOT", Boolean.TRUE, invokeNoArg(aotFlat, "isAot"));

			aotLexAtn.clearDFA();
			assertSame("ATN.clearDFA() must retain AOT FlatLexerTable without re-decoding",
				aotFlat, readField(aotLexAtn.modeToDFA[0], "flatLexer"));
			assertEquals("Post-clearDFA lex must remain bit-identical", defTokens, lexAll(aotCl, "Ef9SampleLexer", validInput, false));

			// Parse tree bit-identity across SLL, LL, ProfilingATNSimulator, and -split-parser
			for (PredictionMode mode : new PredictionMode[] { PredictionMode.SLL, PredictionMode.LL }) {
				String defTree = parseTree(defCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, mode, false);
				String aotTree = parseTree(aotCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, mode, false);
				String splitTree = parseTree(splitCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, mode, false);
				assertEquals("AOT parser tree mismatch in mode " + mode, defTree, aotTree);
				assertEquals("Split AOT parser tree mismatch in mode " + mode, defTree, splitTree);
			}
			// ProfilingATNSimulator parity
			String defProf = parseTree(defCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, PredictionMode.LL, true);
			String aotProf = parseTree(aotCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, PredictionMode.LL, true);
			assertEquals("ProfilingATNSimulator tree must match", defProf, aotProf);

			// Verify AOT parser table was lazily decoded, survives clearDFA(), and releases on invalidateClosureTables()
			ATN aotParseAtn = (ATN) aotParserCls.getField("_ATN").get(null);
			Object reg = invokeNoArg(aotParseAtn, "getOptRegistry");
			Object aotState = readField(reg, "aotState");
			Object[] nonPrecArr = aotState != null ? (Object[]) readField(aotState, "aotParserTables") : null;
			Object[] precArr = aotState != null ? (Object[]) readField(aotState, "aotPrecedenceTables") : null;
			boolean hadAnyFlat = false;
			if (nonPrecArr != null) {
				for (Object o : nonPrecArr) {
					if (o != null) { hadAnyFlat = true; break; }
				}
			}
			if (!hadAnyFlat && precArr != null) {
				for (Object o : precArr) {
					if (o != null) { hadAnyFlat = true; break; }
				}
			}
			assertTrue("At least one AOT parser flat/precedence table must be decoded", hadAnyFlat);
			aotParseAtn.clearDFA();
			Object postAotState = readField(reg, "aotState");
			assertSame("ATN.clearDFA() must retain decoded AOT parser tables without re-decoding",
				nonPrecArr, postAotState != null ? readField(postAotState, "aotParserTables") : null);
			assertEquals("Post-clearDFA parse must remain bit-identical",
				parseTree(defCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, PredictionMode.LL, false),
				parseTree(aotCl, "Ef9SampleLexer", "Ef9SampleParser", validInput, PredictionMode.LL, false));

			// Syntax error & NoViableAltException deadEndConfigs parity
			String defErr = parseErrorSummary(defCl, "Ef9SampleLexer", "Ef9SampleParser", errorInput);
			String aotErr = parseErrorSummary(aotCl, "Ef9SampleLexer", "Ef9SampleParser", errorInput);
			assertEquals("Syntax error and deadEndConfigs summary must match default parser", defErr, aotErr);

			// Release on invalidateClosureTables()
			invokeNoArg(aotLexAtn, "invalidateClosureTables");
			assertNull("invalidateClosureTables must drop AOT lexer table", readField(aotLexAtn.modeToDFA[0], "flatLexer"));
			invokeNoArg(aotParseAtn, "invalidateClosureTables");
		}
	}

	@Test
	public void testCustomClassLoaderUnloadabilityZeroPin() throws Exception {
		File gcDir = tmp.newFolder("gc_build");
		generateAndCompile(gcDir, COMBINED_GRAMMAR, "Ef9Sample.g4", "-static-lexer-dfa", "-static-parser-dfa");

		ReferenceQueue<ClassLoader> refQueue = new ReferenceQueue<ClassLoader>();
		WeakReference<ClassLoader> clRef = runAndReleaseInIsolatedClassLoader(gcDir, refQueue);
		for (int i = 0; i < 40 && clRef.get() != null; i++) {
			System.gc();
			if (refQueue.remove(100L) != null) {
				break;
			}
		}
		assertNull("AOT static DFA registration must NOT pin custom ClassLoaders", clRef.get());
	}

	@Test
	public void testPrecedenceCutoffClassesAndCompressedLexer() throws Exception {
		// 1. Multi-token left-recursive precedence decision (expr '.' ID '(' vs expr '.' ID)
		//    plus chained left-associative expressions (1*2*3, 1+2+3, 1*2+3*4)
		String precGrammar =
			"grammar Ef9Prec;\n" +
			"prog : (expr ';')+ EOF ;\n" +
			"expr : expr '.' ID '(' expr ')'\n" +
			"     | expr '.' ID\n" +
			"     | expr '*' expr\n" +
			"     | expr '+' expr\n" +
			"     | '(' expr ')'\n" +
			"     | ID\n" +
			"     | INT\n" +
			"     ;\n" +
			"ID  : [a-zA-Z_] [a-zA-Z0-9_]* ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";
		File defPrec = tmp.newFolder("def_prec");
		File aotPrec = tmp.newFolder("aot_prec");
		generateAndCompile(defPrec, precGrammar, "Ef9Prec.g4");
		generateAndCompile(aotPrec, precGrammar, "Ef9Prec.g4", "-static-lexer-dfa", "-static-parser-dfa");

		String exprInput = "a.b(c.d + e * f.g(1 + 2 * 3)) + x.y * z.w(4); 1 * 2 * 3; 1 + 2 + 3; 1 * 2 + 3 * 4; a.b.c;";
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defPrec.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotPrec.toURI().toURL() }, getClass().getClassLoader())) {
			for (PredictionMode mode : new PredictionMode[] { PredictionMode.SLL, PredictionMode.LL }) {
				assertEquals("Precedence AOT mismatch in " + mode,
					parseTree(defCl, "Ef9PrecLexer", "Ef9PrecParser", exprInput, mode, false),
					parseTree(aotCl, "Ef9PrecLexer", "Ef9PrecParser", exprInput, mode, false));
			}
			Class<?> aotParserCls = Class.forName("Ef9PrecParser", true, aotCl);
			ATN aotParseAtn = (ATN) aotParserCls.getField("_ATN").get(null);
			Object reg = invokeNoArg(aotParseAtn, "getOptRegistry");
			Object aotState = readField(reg, "aotState");
			Object[] precArr = aotState != null ? (Object[]) readField(aotState, "aotPrecedenceTables") : null;
			assertNotNull("Expected decoded aotPrecedenceTables array", precArr);
			boolean foundPrecEntry = false;
			for (Object o : precArr) {
				if (o != null) { foundPrecEntry = true; break; }
			}
			assertTrue("Expected at least one decoded PrecedenceAotEntry for multi-token left-recursive expr", foundPrecEntry);
		}

		// 2. Large (>126-state) compressed AOT lexer with fragment rules + non-keyword distinct prefixes
		StringBuilder bigLex = new StringBuilder("lexer grammar Ef9BigLex;\n");
		for (int i = 0; i < 40; i++) {
			String pfx = String.format("p%02d_%c%c%c", i, (char) ('a' + (i % 26)), (char) ('A' + ((i * 3) % 26)), (char) ('0' + (i % 10)));
			bigLex.append("T").append(i).append(" : '").append(pfx).append("' DIGIT+ ;\n");
		}
		bigLex.append("WORD : [a-zA-Z_]+ ;\n");
		bigLex.append("WS   : [ \\t\\r\\n]+ -> skip ;\n");
		bigLex.append("fragment DIGIT : [0-9] ;\n");
		File defBig = tmp.newFolder("def_big");
		File aotBig = tmp.newFolder("aot_big");
		generateAndCompile(defBig, bigLex.toString(), "Ef9BigLex.g4");
		generateAndCompile(aotBig, bigLex.toString(), "Ef9BigLex.g4", "-static-lexer-dfa");
		String bigInput = "p00_aA012 p15_pT599 p39_nN901 hello world";
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defBig.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotBig.toURI().toURL() }, getClass().getClassLoader())) {
			assertEquals("Compressed >126-state AOT lexer must match default",
				lexAll(defCl, "Ef9BigLex", bigInput, false),
				lexAll(aotCl, "Ef9BigLex", bigInput, false));
			ATN lexAtn = (ATN) Class.forName("Ef9BigLex", true, aotCl).getField("_ATN").get(null);
			Object flat = readField(lexAtn.modeToDFA[0], "flatLexer");
			assertNotNull("Expected compressed AOT FlatLexerTable", flat);
			assertNull("Expected compressed (>126 state) table, not direct byte[]", readField(flat, "directTrans"));
		}
	}

	@Test
	public void testRound1AotEdgeCasesPrecedenceGapsEofSplitMinAltKeywordsAndFragments() throws Exception {
		// 1. Gap-precedence grammar: unary '-' between '^' (right-assoc/high) and '+' (low)
		String gapPrec =
			"grammar Ef9GapPrec;\n" +
			"prog : (e ';')+ EOF ;\n" +
			"e : <assoc=right> e '^' e\n" +
			"  | '-' e\n" +
			"  | e '+' e\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";
		assertAotParserParity("Ef9GapPrec", gapPrec, "1 ^ 2 ^ 3; -1 + 2; -1 ^ 2; 1 + -2 + 3; 1 + 2 ^ 3 ^ 4;");

		// 2. Start rule without EOF + explicit EOF alt + split-minAlt non-conflict (A B | A (B | C) | A C D)
		String eofAndMinAlt =
			"grammar Ef9EdgeParser;\n" +
			"prog : start ;\n" +
			"start : 'a' 'b' | 'a' ;\n" +
			"eofRule : 'a' | 'a' EOF ;\n" +
			"splitMin : 'a' 'b' | 'a' ('b' | 'c') | 'a' 'c' 'd' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		File defEdge = tmp.newFolder("def_edge");
		File aotEdge = tmp.newFolder("aot_edge");
		generateAndCompile(defEdge, eofAndMinAlt, "Ef9EdgeParser.g4");
		generateAndCompile(aotEdge, eofAndMinAlt, "Ef9EdgeParser.g4", "-static-lexer-dfa", "-static-parser-dfa");
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defEdge.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotEdge.toURI().toURL() }, getClass().getClassLoader())) {
			for (PredictionMode mode : new PredictionMode[] { PredictionMode.SLL, PredictionMode.LL }) {
				assertEquals(parseRule(defCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "start", "a", mode),
					parseRule(aotCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "start", "a", mode));
				assertEquals(parseRule(defCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "start", "a b", mode),
					parseRule(aotCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "start", "a b", mode));
				assertEquals(parseRule(defCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "eofRule", "a", mode),
					parseRule(aotCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "eofRule", "a", mode));
				assertEquals(parseRule(defCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "splitMin", "a c d", mode),
					parseRule(aotCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "splitMin", "a c d", mode));
				assertEquals(parseRule(defCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "splitMin", "a b", mode),
					parseRule(aotCl, "Ef9EdgeParserLexer", "Ef9EdgeParserParser", "splitMin", "a b", mode));
			}
		}

		// 2b. Non-start & right-recursive RuleStopState retention (outerContextDepth == 0) in SLL and LL
		String stopStateGrammar =
			"grammar Ef9StopRetain;\n" +
			"start : r B* X ;\n" +
			"r : A | A B ;\n" +
			"rr : X A rr | X A ;\n" +
			"A : 'a' ; B : 'b' ; X : 'x' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		File defStop = tmp.newFolder("def_stop_retain");
		File aotStop = tmp.newFolder("aot_stop_retain");
		generateAndCompile(defStop, stopStateGrammar, "Ef9StopRetain.g4");
		generateAndCompile(aotStop, stopStateGrammar, "Ef9StopRetain.g4", "-static-parser-dfa");
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defStop.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotStop.toURI().toURL() }, getClass().getClassLoader())) {
			for (PredictionMode mode : new PredictionMode[] { PredictionMode.SLL, PredictionMode.LL }) {
				assertEquals("Non-start rule r on 'a b' must predict alt 2 in " + mode,
					parseRule(defCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "r", "a b", mode),
					parseRule(aotCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "r", "a b", mode));
				assertEquals("Non-start rule r on 'a' must match in " + mode,
					parseRule(defCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "r", "a", mode),
					parseRule(aotCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "r", "a", mode));
				assertEquals("Outer rule start on 'a b x' must match in " + mode,
					parseRule(defCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "start", "a b x", mode),
					parseRule(aotCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "start", "a b x", mode));
				assertEquals("Right-recursive rule rr on 'x a' must predict alt 2 in " + mode,
					parseRule(defCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "rr", "x a", mode),
					parseRule(aotCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "rr", "x a", mode));
				assertEquals("Right-recursive rule rr on 'x a x a' must match in " + mode,
					parseRule(defCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "rr", "x a x a", mode),
					parseRule(aotCl, "Ef9StopRetainLexer", "Ef9StopRetainParser", "rr", "x a x a", mode));
			}
		}

		// 3. Lexer: punctuation rule at index i right before keyword rule i+1 (0-based isSuppressedAlt),
		//    shared fragment with mixed ArrayPredictionContext (frag | frag 'x'), and explicit EOF rule!
		String edgeLex =
			"lexer grammar Ef9EdgeLex;\n" +
			"PUNCT_BEFORE_KW : '::' ;\n" +
			"KW_ALPHA : 'alpha' ;\n" +
			"KW_BETA  : 'beta' ;\n" +
			"KW_GAMMA : 'gamma' ;\n" +
			"KW_DELTA : 'delta' ;\n" +
			"KW_EPS   : 'epsilon' ;\n" +
			"KW_ZETA  : 'zeta' ;\n" +
			"KW_ETA   : 'eta' ;\n" +
			"KW_THETA : 'theta' ;\n" +
			"KW_IOTA  : 'iota' ;\n" +
			"KW_KAPPA : 'kappa' ;\n" +
			"KW_LAMB  : 'lambda' ;\n" +
			"KW_MU    : 'mu' ;\n" +
			"KW_NU    : 'nu' ;\n" +
			"KW_XI    : 'xi' ;\n" +
			"KW_OMIC  : 'omicron' ;\n" +
			"KW_PI    : 'pi' ;\n" +
			"FRAG_RULE : FRAG | FRAG 'x' ;\n" +
			"ID       : [a-zA-Z_]+ ;\n" +
			"WS       : [ \\t\\r\\n]+ -> skip ;\n" +
			"fragment FRAG : [0-9]+ ;\n";
		File defLex = tmp.newFolder("def_edge_lex");
		File aotLex = tmp.newFolder("aot_edge_lex");
		generateAndCompile(defLex, edgeLex, "Ef9EdgeLex.g4");
		generateAndCompile(aotLex, edgeLex, "Ef9EdgeLex.g4", "-static-lexer-dfa");
		String lexInput = ":: alpha beta 123 456x gamma foo :: pi";
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defLex.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotLex.toURI().toURL() }, getClass().getClassLoader())) {
			assertEquals("0-based keyword suppression & mixed fragment context must match default",
				lexAll(defCl, "Ef9EdgeLex", lexInput, false),
				lexAll(aotCl, "Ef9EdgeLex", lexInput, false));
			assertEquals("Streaming AOT frontier must match default",
				lexAll(defCl, "Ef9EdgeLex", lexInput, false),
				lexAll(aotCl, "Ef9EdgeLex", lexInput, true));
		}

		// 4. StaticLexerDfaMinimizer multi-step chain refinement + duplicate collapse + actionSig separation
		Class<?> minCls = Class.forName("org.antlr.v4.codegen.staticdfa.StaticLexerDfaMinimizer");
		Method minMethod = minCls.getDeclaredMethod("minimize",
			short[].class, int[].class, int[].class, boolean[].class, int.class, int.class);
		minMethod.setAccessible(true);
		int nNt = 8;
		short[] raw = new short[(nNt + 1) << 7];
		int[] meta = new int[nNt + 1];
		int[] actSig = new int[nNt + 1];
		boolean[] nonAsciiErr = new boolean[nNt + 1];
		// Two parallel 4-state chains (1->2->3->4 and 5->6->7->8) where 4 and 8 have identical meta+actionSig -> merge to 4!
		for (int s = 1; s <= 3; s++) raw[(s << 7) | 'a'] = (short) (s + 1);
		for (int s = 5; s <= 7; s++) raw[(s << 7) | 'a'] = (short) (s + 1);
		meta[4] = (1 << 10) | 1;
		meta[8] = (1 << 10) | 1;
		Object res = minMethod.invoke(null, raw, meta, actSig, nonAsciiErr, nNt, nNt);
		assertEquals("Duplicate 4-state chain must collapse from 8 to 4 non-terminals",
			Integer.valueOf(4), readField(res, "numNonTerminal"));
		// Now give state 8 a distinct actionSig -> chains must NOT merge (stays 8)!
		actSig[8] = 99;
		Object resDistinct = minMethod.invoke(null, raw, meta, actSig, nonAsciiErr, nNt, nNt);
		assertEquals("Distinct actionSig must prevent chain merging",
			Integer.valueOf(8), readField(resDistinct, "numNonTerminal"));
	}

	private void assertAotParserParity(String name, String grammarText, String input) throws Exception {
		File defDir = tmp.newFolder("def_" + name);
		File aotDir = tmp.newFolder("aot_" + name);
		generateAndCompile(defDir, grammarText, name + ".g4");
		generateAndCompile(aotDir, grammarText, name + ".g4", "-static-lexer-dfa", "-static-parser-dfa");
		try (URLClassLoader defCl = new URLClassLoader(new URL[] { defDir.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader aotCl = new URLClassLoader(new URL[] { aotDir.toURI().toURL() }, getClass().getClassLoader())) {
			for (PredictionMode mode : new PredictionMode[] { PredictionMode.SLL, PredictionMode.LL }) {
				assertEquals(name + " mismatch in " + mode,
					parseTree(defCl, name + "Lexer", name + "Parser", input, mode, false),
					parseTree(aotCl, name + "Lexer", name + "Parser", input, mode, false));
			}
		}
	}

	private static String parseRule(ClassLoader cl, String lexerName, String parserName,
									String ruleName, String input, PredictionMode mode) throws Exception {
		Lexer lexer = (Lexer) cl.loadClass(lexerName).getConstructor(CharStream.class)
			.newInstance(CharStreams.fromString(input));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) cl.loadClass(parserName).getConstructor(TokenStream.class)
			.newInstance(tokens);
		parser.getInterpreter().setPredictionMode(mode);
		ParseTree tree = (ParseTree) parser.getClass().getMethod(ruleName).invoke(parser);
		assertEquals("Unexpected syntax errors in " + ruleName + " (" + mode + ")", 0, parser.getNumberOfSyntaxErrors());
		return tree.toStringTree(parser);
	}

	private static WeakReference<ClassLoader> runAndReleaseInIsolatedClassLoader(File dir, ReferenceQueue<ClassLoader> q) throws Exception {
		URLClassLoader cl = new URLClassLoader(new URL[] { dir.toURI().toURL() }, TestWave3Ef9StaticDfaCodegen.class.getClassLoader());
		try {
			String tree = parseTree(cl, "Ef9SampleLexer", "Ef9SampleParser", "let a = 1 + 2 * 3;", PredictionMode.LL, false);
			assertTrue(tree.contains("prog"));
		}
		finally {
			cl.close();
		}
		return new WeakReference<ClassLoader>(cl, q);
	}

	private static OutputModelController createLexerController(CodeGenerator gen, boolean directJavaMode) {
		OutputModelFactory factory = new LexerFactory(gen);
		OutputModelController c = new OutputModelController(factory);
		c.directJavaMode = directJavaMode;
		factory.setController(c);
		return c;
	}

	private static Object readField(Object target, String name) throws Exception {
		java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static Object invokeNoArg(Object target, String name) throws Exception {
		Method m = target.getClass().getDeclaredMethod(name);
		m.setAccessible(true);
		return m.invoke(target);
	}

	private void generateAndCompile(File outDir, String grammarText, String fileName, String... extraFlags) throws Exception {
		File gFile = new File(outDir, fileName);
		Files.write(gFile.toPath(), grammarText.getBytes(StandardCharsets.UTF_8));
		List<String> args = new ArrayList<String>();
		args.add("-o");
		args.add(outDir.getAbsolutePath());
		args.add("-no-listener");
		args.add("-no-visitor");
		args.addAll(Arrays.asList(extraFlags));
		args.add(gFile.getAbsolutePath());
		Tool tool = new Tool(args.toArray(new String[0]));
		tool.processGrammarsOnCommandLine();
		assertEquals("ANTLR tool errors: " + tool.getNumErrors(), 0, tool.getNumErrors());

		File[] javaFiles = outDir.listFiles((d, name) -> name.endsWith(".java"));
		assertNotNull(javaFiles);
		assertTrue(javaFiles.length > 0);
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK compiler required", compiler);
		try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjects(javaFiles);
			List<String> opts = Arrays.asList("-source", "1.8", "-target", "1.8", "-Xlint:-options",
				"-cp", System.getProperty("java.class.path"), "-d", outDir.getAbsolutePath());
			assertTrue("javac failed for " + outDir, compiler.getTask(null, fm, null, opts, null, units).call());
		}
	}

	private static void assertNoInvokeDynamicAndMajor52(File dir) throws IOException {
		File[] classes = dir.listFiles((d, name) -> name.endsWith(".class"));
		assertNotNull(classes);
		assertTrue(classes.length > 0);
		for (File cls : classes) {
			try (DataInputStream in = new DataInputStream(new FileInputStream(cls))) {
				assertEquals("Bad classfile magic in " + cls.getName(), 0xCAFEBABE, in.readInt());
				in.readUnsignedShort(); // minor
				int major = in.readUnsignedShort();
				assertEquals("Classfile must target Java 8 (major 52): " + cls.getName(), 52, major);
				int cpCount = in.readUnsignedShort();
				for (int i = 1; i < cpCount; i++) {
					int tag = in.readUnsignedByte();
					assertFalse("Forbidden CONSTANT_InvokeDynamic in " + cls.getName(), tag == 18);
					switch (tag) {
						case 1: in.skipBytes(in.readUnsignedShort()); break;
						case 3: case 4: case 9: case 10: case 11: case 12: in.skipBytes(4); break;
						case 5: case 6: in.skipBytes(8); i++; break;
						case 7: case 8: case 16: in.skipBytes(2); break;
						case 15: in.skipBytes(3); break;
						default: throw new AssertionError("Unexpected CP tag " + tag + " in " + cls.getName());
					}
				}
			}
		}
	}

	private static final class TrackingClassLoader extends URLClassLoader {
		TrackingClassLoader(File dir, ClassLoader parent) throws IOException {
			super(new URL[] { dir.toURI().toURL() }, parent);
		}

		Class<?> checkLoaded(String name) {
			return findLoadedClass(name);
		}
	}

	private static List<String> lexAll(ClassLoader cl, String lexerName, String input, boolean streaming) throws Exception {
		Class<?> lexCls = cl.loadClass(lexerName);
		Constructor<?> ctor = lexCls.getConstructor(CharStream.class);
		Lexer lexer = (Lexer) ctor.newInstance(CharStreams.fromString(input));
		List<String> out = new ArrayList<String>();
		CommonTokenStream cts = new CommonTokenStream(lexer);
		if (streaming) {
			cts.LT(1);
		}
		cts.fill();
		for (Token t : cts.getTokens()) {
			out.add(formatToken(t));
		}
		return out;
	}

	private static String formatToken(Token t) {
		return t.getType() + ":" + t.getChannel() + ":" + t.getLine() + ":" + t.getCharPositionInLine()
			+ ":" + t.getStartIndex() + ":" + t.getStopIndex() + ":" + t.getText();
	}

	private static String parseTree(ClassLoader cl, String lexerName, String parserName,
									String input, PredictionMode mode, boolean profiling) throws Exception {
		Lexer lexer = (Lexer) cl.loadClass(lexerName).getConstructor(CharStream.class)
			.newInstance(CharStreams.fromString(input));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) cl.loadClass(parserName).getConstructor(TokenStream.class)
			.newInstance(tokens);
		if (profiling) {
			parser.setProfile(true);
			assertTrue(parser.getInterpreter() instanceof ProfilingATNSimulator);
		}
		parser.getInterpreter().setPredictionMode(mode);
		ParseTree tree = (ParseTree) parser.getClass().getMethod("prog").invoke(parser);
		assertEquals("Unexpected syntax errors in " + mode, 0, parser.getNumberOfSyntaxErrors());
		return tree.toStringTree(parser);
	}

	private static String parseErrorSummary(ClassLoader cl, String lexerName, String parserName, String input) throws Exception {
		Lexer lexer = (Lexer) cl.loadClass(lexerName).getConstructor(CharStream.class)
			.newInstance(CharStreams.fromString(input));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) cl.loadClass(parserName).getConstructor(TokenStream.class)
			.newInstance(tokens);
		parser.removeErrorListeners();
		final StringBuilder sb = new StringBuilder();
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line,
													  int charPositionInLine, String msg, RecognitionException e) {
				sb.append(line).append(':').append(charPositionInLine).append(':').append(msg);
				if (e instanceof NoViableAltException) {
					NoViableAltException nve = (NoViableAltException) e;
					sb.append("|dead=").append(nve.getDeadEndConfigs() != null ? nve.getDeadEndConfigs().size() : -1);
				}
				sb.append('\n');
			}
		});
		parser.getClass().getMethod("prog").invoke(parser);
		return sb.toString();
	}
}
