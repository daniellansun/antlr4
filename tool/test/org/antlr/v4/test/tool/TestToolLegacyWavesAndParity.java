/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursionDetector;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.ATNOptimizer;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.gui.Interpreter;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.RuntimeMetaData;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.unicode.UnicodeBinaryReader;
import org.antlr.v4.unicode.UnicodeData;
import org.antlr.v4.unicode.UnicodeDataTemplateController;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated Wave A/B upstream parity, tool collection/detector/optimizer
 * invariants, and tool-module review regression tests.
 */
public class TestToolLegacyWavesAndParity extends BaseTest {

	@Test
	public void testWaveAFixesAndCollections() throws Exception {
		// 1. VisitorFile/ListenerFile scoped named actions & ActionAST.dupNode copies scope
		ActionAST act = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{int x;}"));
		GrammarAST scope = new GrammarAST(new CommonToken(ANTLRParser.ID, "parser"));
		act.setScope(scope);
		assertSame(scope, act.dupNode().getScope());
		Grammar gScope = new Grammar("grammar T; @header { } @parser::members { int p; } @lexer::members { int l; } a : ID ; ID : [a-z]+ ;");
		OutputModelFactory pf = new ParserFactory(new CodeGenerator(gScope));
		pf.setController(new OutputModelController(pf));
		ListenerFile lf = new ListenerFile(pf, "TListener.java");
		VisitorFile vf = new VisitorFile(pf, "TVisitor.java");
		assertTrue(lf.namedActions.containsKey("header") && !lf.namedActions.containsKey("members"));
		assertTrue(vf.namedActions.containsKey("header") && !vf.namedActions.containsKey("members"));

		// 2. Empty Unicode properties rejected; valid accepted
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape("\\p{Emoji_Keycap_Sequence}", 0).type);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape("\\P{Emoji_Keycap_Sequence}", 0).type);
		assertEquals(EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape("\\p{sc=Blis}", 0).type);
		assertEquals(EscapeSequenceParsing.Result.Type.PROPERTY, EscapeSequenceParsing.parseEscape("\\p{L}", 0).type);

		// 3. Lexer EPSILON_CLOSURE vs allowed optional-inside-optional
		testErrors(new String[] { "lexer grammar LStar;\nA : ('a'?)* 'b' ;\n",
			"error(" + ErrorType.EPSILON_CLOSURE.code + "): LStar.g4:2:0: rule 'A' contains a closure with at least one alternative that can " +
				"match an empty string\n" }, false);
		testErrors(new String[] { "lexer grammar LPlus;\nA : ('a'?)+ 'b' ;\n",
			"error(" + ErrorType.EPSILON_CLOSURE.code + "): LPlus.g4:2:0: rule 'A' contains a closure with at least one alternative that can " +
				"match an empty string\n" }, false);
		testErrors(new String[] { "lexer grammar LOpt;\nA : ('a'?)? 'b' ;\n", "" }, false);

		// 4. ParserATNFactory & LexerATNFactory null safety guards
		Grammar gp = new Grammar("grammar P; a : 'x';", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		ParserATNFactory patn = new ParserATNFactory(gp);
		patn.createATN();
		ATNFactory.Handle valid = new ATNFactory.Handle(new BasicState(), new BasicState());
		assertNull(patn.elemList(Collections.<ATNFactory.Handle>emptyList()));
		assertNull(patn.elemList(Arrays.asList((ATNFactory.Handle) null)));
		assertNull(patn.elemList(Arrays.asList(valid, null)));
		assertNull(patn.elemList(Arrays.asList(null, valid)));
		assertNotNull(patn.elemList(Arrays.asList(valid, null, valid)));
		BlockAST blk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		assertNull(patn.block(blk, null, Collections.<ATNFactory.Handle>singletonList(null)));
		assertNotNull(patn.block(blk, null, Arrays.asList(null, new ATNFactory.Handle(null, null), valid)));
		assertNotNull(patn.rule(gp.getRule("a").ast, "a", null));
		LexerATNFactory latn = new LexerATNFactory(new LexerGrammar("lexer grammar L; A : 'a';", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT));
		latn.createATN();
		assertSame(valid, latn.lexerAltCommands(null, valid));
		assertSame(valid, latn.lexerAltCommands(valid, null));
		assertNull(latn.lexerAltCommands(null, null));

		// 5. Windows & UNC backslash grammarFileName normalization
		Grammar gw = new Grammar("grammar T; a : 'x' ;", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		OutputModelFactory wf = new ParserFactory(new CodeGenerator(gw));
		wf.setController(new OutputModelController(wf));
		gw.fileName = "C:\\users\\dev\\u0001\\T.g4";
		ParserFile pf1 = new ParserFile(wf, "TParser.java");
		assertEquals("C:/users/dev/u0001/T.g4", pf1.grammarFileName);
		assertEquals("T.g4", new org.antlr.v4.codegen.model.Parser(wf, pf1).grammarFileName);
		gw.fileName = "\\\\u0001\\T.g4";
		ParserFile pf2 = new ParserFile(wf, "TParser.java");
		assertEquals("//u0001/T.g4", pf2.grammarFileName);
		assertEquals("T.g4", new org.antlr.v4.codegen.model.Parser(wf, pf2).grammarFileName);

		// 6. OrderedHashMap overwrite/putIfAbsent/remove/putAll/clear, LeftRecursionDetector fallbacks, ATNOptimizer collisions
		OrderedHashMap<String, Integer> map = new OrderedHashMap<String, Integer>() {
			private static final long serialVersionUID = 1L;
		};
		assertNull(map.put("a", 1));
		assertNull(map.put("b", 2));
		assertEquals(Integer.valueOf(1), map.put("a", 10));
		assertEquals(2, map.size());
		assertEquals(Integer.valueOf(10), map.getElement(0));
		assertNull(map.putIfAbsent("c", 3));
		assertEquals(Integer.valueOf(3), map.putIfAbsent("c", 30));
		map.put("n", null);
		assertNull(map.putIfAbsent("n", 99));
		assertEquals(Integer.valueOf(99), map.get("n"));
		assertNull(map.remove("missing"));
		assertEquals(Integer.valueOf(2), map.remove("b"));
		assertEquals(3, map.size());
		Map<String, Integer> extra = new LinkedHashMap<String, Integer>();
		extra.put("a", 100);
		extra.put("d", 4);
		map.putAll(extra);
		assertEquals(4, map.size());
		assertEquals(Integer.valueOf(100), map.getElement(0));
		map.clear();
		assertTrue(map.isEmpty() && map.values().isEmpty());

		Grammar lrG = new Grammar("grammar LR; a : b | 'x' ; b : c 'y' ; c : a | ;", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		LeftRecursionDetector subDet = new LeftRecursionDetector(lrG, lrG.atn) {
			@Override public boolean check(Rule r, ATNState s, Set<ATNState> vis) { return super.check(r, s, vis); }
		};
		subDet.check();
		assertFalse(subDet.listOfRecursiveCycles.isEmpty());
		LeftRecursionDetector stampDet = new LeftRecursionDetector(lrG, lrG.atn);
		stampDet.check();
		assertFalse(stampDet.listOfRecursiveCycles.isEmpty());
		ATN syn = new ATN(lrG.atn.grammarType, lrG.atn.maxTokenType);
		RuleStartState fs = new RuleStartState();
		fs.stateNumber = 0;
		fs.ruleIndex = 0;
		BasicState det = new BasicState();
		det.stateNumber = 999;
		det.ruleIndex = 0;
		syn.addState(fs);
		fs.addTransition(new RuleTransition(fs, 0, 0, det));
		syn.ruleToStartState = new RuleStartState[] { fs };
		LeftRecursionDetector fbDet = new LeftRecursionDetector(lrG, syn);
		fbDet.check();
		assertFalse(fbDet.listOfRecursiveCycles.isEmpty());

		StringBuilder alt1 = new StringBuilder();
		for (int i = 0; i < 16; i++) {
			if (i > 0) alt1.append(" | ");
			char c = (char) (0x0100 + i * 4);
			alt1.append(String.format("'\\u%04x'..'\\u%04x'", (int) c, c + 1));
		}
		LexerGrammar ovLg = new LexerGrammar("lexer grammar Overlap;\nR1 : 'a'..'z' | " + alt1 + " | ('c'..'d' | 'h'..'j' | " +
			"'\\u013c'..'\\u013d') | 'e' | ('\\u0300'..'\\u0302' | '\\u0310'..'\\u0312') ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		final List<String> colls = new ArrayList<String>();
		ovLg.tool.removeListeners();
		ovLg.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String m) { }
			@Override public void error(ANTLRMessage m) { }
			@Override public void warning(ANTLRMessage m) {
				if (m.getErrorType() == ErrorType.CHARACTERS_COLLISION_IN_SET) colls.add(String.valueOf(m.getArgs()[0]));
			}
		});
		ATN ovAtn = new LexerATNFactory(ovLg).createATN();
		ATNOptimizer.optimize(ovLg, ovAtn);
		assertEquals(Arrays.asList("'c'", "'h'", "'\\u013C'", "'e'"), colls);
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testWaveBParityUnicodeBitmaskInterpreterAndMultiToken() throws Exception {
		// 1. U7 unreserved v3 identifiers (public/private/protected/tree)
		Grammar gRules = new Grammar("grammar TRules; start : public private protected tree EOF ; public : 'pub' ; private : 'priv' ; " +
			"protected : 'prot' ; tree : 'tr' ; WS : [ \\t\\r\\n]+ -> skip ;");
		assertEquals(0, gRules.tool.getNumErrors());
		assertNotNull(gRules.getRule("public"));
		assertNotNull(gRules.getRule("private"));
		assertNotNull(gRules.getRule("protected"));
		assertNotNull(gRules.getRule("tree"));
		assertEquals(0,
			new Grammar("grammar TLabels; start : public='pub' private='priv' protected='prot' tree='tr' EOF ; WS : [ \\t\\r\\n]+ -> skip ;").tool.getNumErrors());
		assertEquals("tr\n",
			execParser("TreeRule.g4", "grammar TreeRule; start : t=tree EOF { System.out.println($t.text); } ; tree : 'tr' ; WS : [ " +
				"\\t\\r\\n]+ -> skip ;", "TreeRuleParser", "TreeRuleLexer", "start", "tr", false));
		assertNull(stderrDuringParse);

		// 2. U12 binary UnicodeData full table parity + header magic + malformed headers/varints
		Map<String, Object> td = UnicodeDataTemplateController.getProperties();
		Map<String, IntervalSet> rawP = (Map<String, IntervalSet>) td.get("propertyCodePointRanges");
		Map<String, String> rawA = (Map<String, String>) td.get("propertyAliases");
		Map<String, IntervalSet> expP = new LinkedHashMap<String, IntervalSet>();
		for (Map.Entry<String, IntervalSet> e : rawP.entrySet()) expP.put(e.getKey().toLowerCase(Locale.ROOT).replace('-', '_'), e.getValue());
		Map<String, String> expA = new LinkedHashMap<String, String>();
		for (Map.Entry<String, String> e : rawA.entrySet()) expA.put(e.getKey().toLowerCase(Locale.ROOT).replace('-', '_'),
			e.getValue().toLowerCase(Locale.ROOT).replace('-', '_'));
		for (String k : rawP.keySet()) assertEquals(k, expP.get(k.toLowerCase(Locale.ROOT).replace('-', '_')), UnicodeData.getPropertyCodePoints(k));
		for (String al : rawA.keySet()) {
			String n = al.toLowerCase(Locale.ROOT).replace('-', '_');
			IntervalSet exp = expP.get(n);
			if (exp == null) exp = expP.get(expA.get(n));
			assertEquals(al, exp, UnicodeData.getPropertyCodePoints(al));
		}
		try (InputStream in = UnicodeData.class.getResourceAsStream("unicodedata.bin")) {
			byte[] h = new byte[12];
			assertEquals(12, in.read(h));
			assertEquals('A', h[0]);
			assertEquals('N', h[1]);
			assertEquals('U', h[2]);
			assertEquals('D', h[3]);
			assertEquals(1, ((h[4] & 0xFF) << 8) | (h[5] & 0xFF));
			assertEquals(2, ((h[6] & 0xFF) << 8) | (h[7] & 0xFF));
		}
		try {
			UnicodeBinaryReader.readSection(new ByteArrayInputStream(new byte[] { 0, 1, 2, 3, 0, 1, 0, 1 }), 1);
			fail();
		}
		catch (IllegalStateException expected) { }
		try {
			UnicodeBinaryReader.readSection(new ByteArrayInputStream(new byte[] { 0x41, 0x4E, 0x55, 0x44, 0, 1, 0, 1, 0, 0, 0, 1, 0, 0, 0, 4, 0, 0, 0, 2 }), 1);
			fail();
		}
		catch (IllegalStateException expected) { }
		try {
			UnicodeBinaryReader.readVarint(new byte[] { (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 1 }, new int[] { 0 }, 6);
			fail();
		}
		catch (IllegalStateException expected) { }

		// 3. U13 compact hex bitmask (65 non-contiguous tokens leaving gap at T33 under F14-COMPACT) + U19 @SuppressWarnings("this-escape") + U20a 64-token multi-alt
		mkdir(tmpdir);
		StringBuilder hmT = new StringBuilder(), hmA = new StringBuilder();
		for (int i = 1; i <= 66; i++) {
			hmT.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
			if (i == 33) continue;
			if (hmA.length() > 0) hmA.append(" | ");
			hmA.append("T").append(i);
		}
		String hmG = "grammar HexMask; s : (" + hmA + ")+ EOF { System.out.println($text); } ;\n" + hmT + "WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertTrue(antlr("HexMask.g4", hmG, false).errors.isEmpty());
		String hmSrc = new String(Files.readAllBytes(Paths.get(tmpdir, "HexMaskParser.java")), StandardCharsets.UTF_8);
		String hmLex = new String(Files.readAllBytes(Paths.get(tmpdir, "HexMaskLexer.java")), StandardCharsets.UTF_8);
		assertTrue((hmSrc.contains("_inMask(") || hmSrc.contains("_matchSetMask(")) && hmSrc.contains("0x") && hmSrc.contains("L)") && !hmSrc.contains("(1L << "));
		assertTrue(hmSrc.contains("@SuppressWarnings(\"this-escape\")") && hmLex.contains("@SuppressWarnings(\"this-escape\")"));
		assertEquals("k1k32k63k64k66\n", execParser("HexMask.g4", hmG, "HexMaskParser", "HexMaskLexer", "s", "k1 k32 k63 k64 k66", false));
		assertNull(stderrDuringParse);

		StringBuilder mRule = new StringBuilder("r1: "), mToks = new StringBuilder(), mIn = new StringBuilder(), mExp = new StringBuilder();
		for (int i = 0; i < 64; i++) {
			String tk = "T" + i;
			mRule.append(tk).append(i < 63 ? " | " : ";");
			mToks.append(tk).append(": '").append(tk).append("';\n");
			mIn.append(tk).append(' ');
			mExp.append(tk);
		}
		mToks.append("T64: 'T64';\n");
		mIn.append("T64 ");
		mExp.append("T64");
		String pGrammar = "grammar P; r: (r1 | T64)+ EOF { System.out.println($text); };\n"
			+ mRule + "\n" + mToks + "WS: [ ]+ -> skip;\n";
		assertEquals(mExp + "\n", execParser("P.g4", pGrammar, "PParser", "PLexer", "r", mIn.toString(), false));

		// 4. U14 GUI Interpreter under Turkish locale (combined, split lexer-first, -profile, missing arg/rule/file) + U18 Tool.generateInterpreterData & VERSION
		writeFile(tmpdir, "Expr.g4", "grammar Expr; s : (ID | INT)+ EOF ; ID : [a-zA-Z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		writeFile(tmpdir, "input.txt", "alpha 42 beta\n");
		File csvF = new File(tmpdir, "profile.csv");
		Locale prevLoc = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		try {
			ByteArrayOutputStream out1 = new ByteArrayOutputStream();
			ByteArrayOutputStream err1 = new ByteArrayOutputStream();
			try (ToolTestSupport.StdCapture traceStd = ToolTestSupport.captureStd()) {
				String[] fullArgs = {
					new File(tmpdir, "Expr.g4").getPath(), "s", "-tokens", "-tree", "-trace",
					"-encoding", "UTF-8", "-profile", csvF.getPath(), new File(tmpdir, "input.txt").getPath()
				};
				assertNotNull(new TestInterpreter(fullArgs, out1, err1).runInterp());
				assertTrue(traceStd.out().contains("enter"));
			}
			String s1 = out1.toString("UTF-8");
			assertTrue(s1.contains("alpha") && s1.contains("(s:1 alpha 42 beta <EOF>)"));
			String csv = new String(Files.readAllBytes(csvF.toPath()), StandardCharsets.UTF_8);
			assertTrue(csv.startsWith("Rule,Invocations,Time (ms),Total k,Max k,Ambiguities,DFA cache miss") && csv.contains("s:0,"));

			writeFile(tmpdir, "SplitLexer.g4", "lexer grammar SplitLexer; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
			writeFile(tmpdir, "SplitParser.g4", "parser grammar SplitParser; options { tokenVocab=SplitLexer; } s : ID+ EOF ;");
			writeFile(tmpdir, "split.txt", "foo bar");
			ByteArrayOutputStream out2 = new ByteArrayOutputStream();
			ByteArrayOutputStream err2 = new ByteArrayOutputStream();
			String[] splitArgs = {
				new File(tmpdir, "SplitLexer.g4").getPath(), new File(tmpdir, "SplitParser.g4").getPath(),
				"s", "-tree", new File(tmpdir, "split.txt").getPath()
			};
			assertNull(new TestInterpreter(splitArgs, out2, err2).runInterp());
			assertEquals("(s:1 foo bar <EOF>)", out2.toString("UTF-8").trim());

			ByteArrayOutputStream eRule = new ByteArrayOutputStream();
			ByteArrayOutputStream eMiss = new ByteArrayOutputStream();
			ByteArrayOutputStream oProf = new ByteArrayOutputStream();
			ByteArrayOutputStream eProf = new ByteArrayOutputStream();
			String[] badRuleArgs = {
				new File(tmpdir, "Expr.g4").getPath(), "noSuchRule", new File(tmpdir, "input.txt").getPath()
			};
			assertNull(new TestInterpreter(badRuleArgs, new ByteArrayOutputStream(), eRule).runInterp());
			assertTrue(eRule.toString("UTF-8").contains("No such start rule: noSuchRule"));
			try {
				new TestInterpreter(new String[] { new File(tmpdir, "Expr.g4").getPath(), "s", new File(tmpdir, "does-not-exist.txt").getPath() },
					new ByteArrayOutputStream(), eMiss).runInterp();
				fail();
			}
			catch (NoSuchFileException expected) { assertTrue(eMiss.toString("UTF-8").contains("Can't find input file")); }
			String[] noCsvArgs = {
				new File(tmpdir, "Expr.g4").getPath(), "s", "-profile", "-tree", new File(tmpdir, "input.txt").getPath()
			};
			assertNull(new TestInterpreter(noCsvArgs, oProf, eProf).runInterp());
			assertTrue(oProf.toString("UTF-8").contains("(s:1 alpha 42 beta <EOF>)") && eProf.toString("UTF-8").contains("missing CSV filename on -profile"));
		}
		finally { Locale.setDefault(prevLoc); }

		writeFile(tmpdir, "InterpCheck.g4", "grammar InterpCheck; s : ID EOF ; ID : [a-z]+ ;");
		Tool t18 = new Tool(new String[] { "-o", tmpdir, new File(tmpdir, "InterpCheck.g4").getPath() });
		t18.processGrammarsOnCommandLine();
		assertEquals(0, t18.getNumErrors());
		String genInterp = Tool.generateInterpreterData(t18.loadGrammar(new File(tmpdir, "InterpCheck.g4").getPath()));
		assertEquals(new String(Files.readAllBytes(Paths.get(tmpdir, "InterpCheck.interp")), StandardCharsets.UTF_8), genInterp);
		assertEquals(RuntimeMetaData.getRuntimeVersion(), Tool.VERSION);
		assertFalse("4.x".equals(Tool.VERSION));
	}

	@Test
	public void testToolReviewFixesAndChannelRoundTrip() throws Exception {
		// 1. Hyphen after range, -> type on single alt, parser args after lexer rule, locals trailing backslash, ys+=.
		String hyp = execLexer("L.g4", "lexer grammar L;\nID : [a-zA-Z0-9-_]+ ;\n", "L", "a-Z_9!");
		assertTrue(hyp.startsWith("[@0,0:4='a-Z_9',<1>,1:0]") && stderrDuringParse != null && stderrDuringParse.contains("token recognition error at: '!'"));
		String typ = execLexer("L.g4", "lexer grammar L;\nFOO : 'a' -> type(BAR) ;\nBAR : 'c' ;\n", "L", "a");
		assertTrue(typ.contains("='a',<1>") && !typ.contains("='a',<0>"));
		String afterLex = "grammar T; A : 'a' ; b[int x] returns [int y] locals [int z] : A ;";
		assertEquals("", antlr("T.g4", afterLex, false).toString(true));
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", afterLex, "TParser", "TLexer"));
		String bsLoc = "grammar T; a locals [String s=\"\\\\\", int x] : ID ; ID : [a-z]+ ;";
		assertEquals("", antlr("T.g4", bsLoc, false).toString(true));
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", bsLoc, "TParser", "TLexer"));
		String bsSrc = new String(Utils.readFile(tmpdir + "/TParser.java"));
		assertTrue(bsSrc.contains("int x") && bsSrc.contains("String s"));
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", "grammar T; s : ys+=. ; A : 'a' ;", "TParser", "TLexer"));

		// 2. Partial alt label, action-valued option, JavaTarget escapes, CharSupport, ScopeParser backslash
		String partialLblErr = antlr("T.g4", "grammar T; a : A | B #lab ; A : 'a' ; B : 'b' ;", false).toString(true);
		assertTrue(partialLblErr.contains("error(" + ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS.code + ")"));
		String actOpt = antlr("T.g4", "grammar T; options { foo={bar}; } s : 'a' ;", false).toString(true);
		assertTrue(!actOpt.contains("internal error") && actOpt.contains("unsupported option"));
		CodeGenerator gen = new CodeGenerator(new Grammar("grammar T; s : 'a' ;"));
		JavaTarget jt = (JavaTarget) gen.getTarget();
		assertEquals("\"\\u00C9\"", jt.getTargetStringLiteralFromString("\u00C9"));
		assertTrue(jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u000A'", true).contains("\\n"));
		assertTrue(jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u0022'", true).contains("\\\""));
		assertTrue(jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'a\\u{110000}b'", true).contains("\\\\u{110000}"));
		assertEquals("\"\\\\u123\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u123'", true));
		assertEquals("\"a\\\\u12\\\"b\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'a\\u12\"b'", true));
		assertEquals("\"a\\\\u12\\nb\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'a\\u12\\u000Ab'", true));
		assertEquals(-1, CharSupport.getCharValueFromCharInGrammarLiteral("\\u{110000}"));
		assertEquals(-1, CharSupport.getCharValueFromCharInGrammarLiteral("\\\u00FF"));
		assertTrue(CharSupport.getANTLRCharLiteralForChar(0x10041).contains("\\u{010041}"));
		List<Tuple2<String, Integer>> ds = ScopeParser.splitDecls("String s=\"\\\\\", int x", ',');
		assertEquals(2, ds.size());
		assertEquals("int x", ds.get(1).getItem1());

		// 3. Circular import, parser-only combined lexer refusal, missing -o value + -depend, channel holes & dense .interp
		mkdir(tmpdir);
		writeFile(tmpdir, "A.g4", "grammar A; import B; a : 'a' ;");
		writeFile(tmpdir, "B.g4", "grammar B; import A; b : 'b' ;");
		Tool circT = newTool(new String[] { "-o", tmpdir, "-lib", tmpdir, tmpdir + "/A.g4" });
		circT.processGrammarsOnCommandLine();
		assertEquals(0, circT.errMgr.getNumErrors());
		assertTrue(new String(Utils.readFile(tmpdir + "/AParser.java")).contains("a()"));
		try {
			new Grammar("grammar T; s : EOF ;").createLexerInterpreter(CharStreams.fromString(""));
			fail();
		}
		catch (IllegalStateException expected) { }
		Tool missO;
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			missO = newTool(new String[] { "-o" });
			assertNotNull(std.err());
		}
		assertTrue(missO.errMgr.getNumErrors() > 0 && ".".equals(missO.outputDirectory));
		writeFile(tmpdir, "DepA.g4", "grammar DepA; options { tokenVocab=Foo; } a : B ;");
		writeFile(tmpdir, "Foo.tokens", "B=1\n");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			Tool depT = newTool(new String[] { "-depend", new File(tmpdir, "DepA.g4").getAbsolutePath(), "-o" });
			depT.processGrammarsOnCommandLine();
			assertTrue(depT.errMgr.getNumErrors() > 0 && std.out().contains("Foo.tokens"));
		}

		LexerGrammar holeLg = new LexerGrammar("lexer grammar L; A : 'a' ;");
		holeLg.defineChannelName("A");
		holeLg.defineChannelName("Z", 5);
		assertEquals(Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN", "A", "", "", "Z"), holeLg.getInterpreterChannelNames());
		assertEquals("\"\"", Grammar.interpreterChannelLine(null));
		assertEquals("\"\"", Grammar.interpreterChannelLine(""));
		assertEquals("A", Grammar.interpreterChannelLine("A"));
		LexerInterpreter holeLx = holeLg.createLexerInterpreter(CharStreams.fromString("a"));
		assertEquals("", holeLx.getChannelNames()[3]);
		assertEquals("Z", holeLx.getChannelNames()[5]);
		writeFile(tmpdir, "DenseL.g4", "lexer grammar DenseL; channels { CHA, CHB } T : 'a' -> channel(CHA) ;");
		Tool dlT = newTool(new String[] { "-o", tmpdir, new File(tmpdir, "DenseL.g4").getAbsolutePath() });
		dlT.processGrammarsOnCommandLine();
		assertEquals(0, dlT.errMgr.getNumErrors());
		String dlInterp = new String(Utils.readFile(tmpdir + "/DenseL.interp"));
		assertTrue(dlInterp.contains("channel names:\nDEFAULT_TOKEN_CHANNEL\nHIDDEN\nCHA\nCHB\n\nmode names:\nDEFAULT_MODE\n"));
	}

	private static final class TestInterpreter extends Interpreter {
		TestInterpreter(String[] args, ByteArrayOutputStream out, ByteArrayOutputStream err) throws Exception {
			super(args, new PrintStream(out, true, "UTF-8"), new PrintStream(err, true, "UTF-8"));
		}
		ParseInfo runInterp() throws org.antlr.runtime.RecognitionException, java.io.IOException { return interp(); }
	}
}
