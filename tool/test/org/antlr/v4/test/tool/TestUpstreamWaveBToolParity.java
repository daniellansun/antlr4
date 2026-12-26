/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.gui.Interpreter;
import org.antlr.v4.runtime.RuntimeMetaData;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.unicode.UnicodeData;
import org.antlr.v4.unicode.UnicodeDataTemplateController;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end verification tests for Wave B tool features:
 * {@code U7} unreserved v3 identifiers, {@code U12} binary {@link UnicodeData},
 * {@code U13} hex bitmask inline set tests, {@code U14} {@link Interpreter} CLI,
 * {@code U18} {@link Tool#generateInterpreterData(Grammar)}, {@code U19}
 * {@code @SuppressWarnings("this-escape")}, and {@code U20a}
 * {@code MultiTokenAlternative}.
 */
public class TestUpstreamWaveBToolParity extends BaseTest {

	@Test
	public void u7PublicPrivateProtectedAndTreeUsableAsRuleAndLabelNames() throws Exception {
		// Grammar parser accepts public/private/protected/tree as rule identifiers (no v3 keyword reservation).
		String ruleNamesGrammar =
			"grammar TRules;\n" +
			"start : public private protected tree EOF ;\n" +
			"public : 'pub' ;\n" +
			"private : 'priv' ;\n" +
			"protected : 'prot' ;\n" +
			"tree : 'tr' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar gRules = new Grammar(ruleNamesGrammar);
		assertEquals(0, gRules.tool.getNumErrors());
		assertNotNull(gRules.getRule("public"));
		assertNotNull(gRules.getRule("private"));
		assertNotNull(gRules.getRule("protected"));
		assertNotNull(gRules.getRule("tree"));

		// Grammar parser also accepts public/private/protected/tree as element labels.
		String labelNamesGrammar =
			"grammar TLabels;\n" +
			"start : public='pub' private='priv' protected='prot' tree='tr' EOF ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar gLabels = new Grammar(labelNamesGrammar);
		assertEquals(0, gLabels.tool.getNumErrors());

		// 'tree' is also a valid Java identifier and executes end-to-end in generated Java code.
		String javaExecGrammar =
			"grammar TreeRule;\n" +
			"start : t=tree EOF { System.out.println($t.text); } ;\n" +
			"tree : 'tr' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String found = execParser("TreeRule.g4", javaExecGrammar, "TreeRuleParser", "TreeRuleLexer",
			"start", "tr", false);
		assertEquals("tr\n", found);
		assertNull(this.stderrDuringParse);
	}

	@Test
	@SuppressWarnings("unchecked")
	public void u12BinaryUnicodeDataMatchesIcuPropertyAndAliasTables() throws Exception {
		Map<String, Object> templateData = UnicodeDataTemplateController.getProperties();
		Map<String, IntervalSet> rawProps = (Map<String, IntervalSet>) templateData.get("propertyCodePointRanges");
		Map<String, String> rawAliases = (Map<String, String>) templateData.get("propertyAliases");
		assertFalse(rawProps.isEmpty());
		assertFalse(rawAliases.isEmpty());

		// Mirror exact normalized key semantics (last-write-wins in LinkedHashMap order,
		// canonical propertyCodePointRanges checked before propertyAliases).
		java.util.Map<String, IntervalSet> expectedProps = new java.util.LinkedHashMap<String, IntervalSet>();
		for (Map.Entry<String, IntervalSet> entry : rawProps.entrySet()) {
			expectedProps.put(entry.getKey().toLowerCase(Locale.ROOT).replace('-', '_'), entry.getValue());
		}
		java.util.Map<String, String> expectedAliases = new java.util.LinkedHashMap<String, String>();
		for (Map.Entry<String, String> entry : rawAliases.entrySet()) {
			expectedAliases.put(
				entry.getKey().toLowerCase(Locale.ROOT).replace('-', '_'),
				entry.getValue().toLowerCase(Locale.ROOT).replace('-', '_'));
		}

		for (String key : rawProps.keySet()) {
			String normalized = key.toLowerCase(Locale.ROOT).replace('-', '_');
			IntervalSet expected = expectedProps.get(normalized);
			IntervalSet actual = UnicodeData.getPropertyCodePoints(key);
			assertNotNull("Missing canonical property: " + key, actual);
			assertEquals("Mismatch for canonical property: " + key, expected, actual);
		}

		for (String alias : rawAliases.keySet()) {
			String normalized = alias.toLowerCase(Locale.ROOT).replace('-', '_');
			IntervalSet expected = expectedProps.get(normalized);
			if (expected == null) {
				String target = expectedAliases.get(normalized);
				expected = target != null ? expectedProps.get(target) : null;
			}
			assertNotNull("Missing expected set for alias: " + alias, expected);
			IntervalSet actual = UnicodeData.getPropertyCodePoints(alias);
			assertEquals("Mismatch for alias: " + alias, expected, actual);
		}

		// Verify binary header magic ("ANUD") and versioned section table with both Section 1 and Section 2.
		try (InputStream in = UnicodeData.class.getResourceAsStream("unicodedata.bin")) {
			assertNotNull("unicodedata.bin must exist on tool classpath", in);
			byte[] header = new byte[12];
			assertEquals(12, in.read(header));
			assertEquals('A', header[0]);
			assertEquals('N', header[1]);
			assertEquals('U', header[2]);
			assertEquals('D', header[3]);
			int version = ((header[4] & 0xFF) << 8) | (header[5] & 0xFF);
			int sectionCount = ((header[6] & 0xFF) << 8) | (header[7] & 0xFF);
			assertEquals(1, version);
			assertEquals(2, sectionCount);
		}
	}

	@Test
	public void u13CompactHexBitmaskTestsGenerateAndExecuteCleanly() throws Exception {
		StringBuilder tokens = new StringBuilder();
		StringBuilder alts = new StringBuilder();
		// Leave a 1-token gap at T33 so the 65-member set spans the 64-bit boundary
		// without collapsing into a single contiguous range under F14-COMPACT.
		for (int i = 1; i <= 66; i++) {
			tokens.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
			if (i == 33) {
				continue;
			}
			if (alts.length() > 0) {
				alts.append(" | ");
			}
			alts.append("T").append(i);
		}
		String grammar =
			"grammar HexMask;\n" +
			"s : (" + alts + ")+ EOF { System.out.println($text); } ;\n" +
			tokens +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		mkdir(tmpdir);
		ErrorQueue equeue = antlr("HexMask.g4", grammar, false);
		assertTrue("Unexpected tool errors: " + equeue.errors, equeue.errors.isEmpty());

		String generated = new String(
			Files.readAllBytes(Paths.get(tmpdir, "HexMaskParser.java")),
			StandardCharsets.UTF_8);
		assertTrue("Expected compact hex bitmask literal (_inMask/_matchSetMask with 0x...L) in generated parser",
			(generated.contains("_inMask(") || generated.contains("_matchSetMask("))
				&& generated.contains("0x") && generated.contains("L)"));
		assertFalse("Compact bitmask tests must not emit expanded (1L << ...) chains",
			generated.contains("(1L << "));

		assertTrue(compile("HexMaskLexer.java", "HexMaskParser.java", "HexMaskListener.java", "HexMaskBaseListener.java"));
		String found = execParser("HexMask.g4", grammar, "HexMaskParser", "HexMaskLexer",
			"s", "k1 k32 k63 k64 k66", false);
		assertEquals("k1k32k63k64k66\n", found);
		assertNull(this.stderrDuringParse);
	}

	@Test
	public void u14GuiInterpreterCombinedSplitProfileCsvAndErrorsUnderTurkishLocale() throws Exception {
		mkdir(tmpdir);
		String combined =
			"grammar Expr;\n" +
			"s : (ID | INT)+ EOF ;\n" +
			"ID : [a-zA-Z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String input = "alpha 42 beta\n";
		writeFile(tmpdir, "Expr.g4", combined);
		writeFile(tmpdir, "input.txt", input);
		File csvFile = new File(tmpdir, "profile.csv");

		Locale prev = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		try {
			ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
			ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
			TestInterpreter interp = new TestInterpreter(
				new String[] {
					new File(tmpdir, "Expr.g4").getPath(),
					"s",
					"-tokens", "-tree", "-trace",
					"-encoding", "UTF-8",
					"-profile", csvFile.getPath(),
					new File(tmpdir, "input.txt").getPath()
				},
				new PrintStream(outBuf, true, "UTF-8"),
				new PrintStream(errBuf, true, "UTF-8"));
			ParseInfo info = interp.runInterp();
			assertNotNull(info);

			String stdout = new String(outBuf.toByteArray(), StandardCharsets.UTF_8);
			String stderr = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
			assertTrue("stdout missing alpha: " + stdout + " / stderr=" + stderr, stdout.contains("alpha"));
			assertTrue("stdout missing tree: " + stdout + " / stderr=" + stderr, stdout.contains("(s:1 alpha 42 beta <EOF>)"));
			assertTrue(csvFile.isFile());
			String csv = new String(Files.readAllBytes(csvFile.toPath()), StandardCharsets.UTF_8);
			assertTrue("unexpected csv header: " + csv,
				csv.startsWith("Rule,Invocations,Time (ms),Total k,Max k,Ambiguities,DFA cache miss"));
			assertTrue("unexpected csv rows: " + csv, csv.contains("s:0,"));

			// Split lexer + parser grammars (passed in lexer-first order to exercise swap logic)
			writeFile(tmpdir, "SplitLexer.g4",
				"lexer grammar SplitLexer;\nID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
			writeFile(tmpdir, "SplitParser.g4",
				"parser grammar SplitParser;\noptions { tokenVocab=SplitLexer; }\ns : ID+ EOF ;\n");
			writeFile(tmpdir, "split.txt", "foo bar");
			ByteArrayOutputStream splitOut = new ByteArrayOutputStream();
			ByteArrayOutputStream splitErr = new ByteArrayOutputStream();
			TestInterpreter splitInterp = new TestInterpreter(
				new String[] {
					new File(tmpdir, "SplitLexer.g4").getPath(),
					new File(tmpdir, "SplitParser.g4").getPath(),
					"s", "-tree",
					new File(tmpdir, "split.txt").getPath()
				},
				new PrintStream(splitOut, true, "UTF-8"),
				new PrintStream(splitErr, true, "UTF-8"));
			assertNull(splitInterp.runInterp());
			assertEquals("(s:1 foo bar <EOF>)",
				new String(splitOut.toByteArray(), StandardCharsets.UTF_8).trim());

			// Unknown start rule and missing input file handling
			ByteArrayOutputStream badRuleErr = new ByteArrayOutputStream();
			TestInterpreter badRule = new TestInterpreter(
				new String[] {
					new File(tmpdir, "Expr.g4").getPath(),
					"noSuchRule",
					new File(tmpdir, "input.txt").getPath()
				},
				new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"),
				new PrintStream(badRuleErr, true, "UTF-8"));
			assertNull(badRule.runInterp());
			assertTrue(new String(badRuleErr.toByteArray(), StandardCharsets.UTF_8).contains("No such start rule: noSuchRule"));

			ByteArrayOutputStream missingErr = new ByteArrayOutputStream();
			TestInterpreter missingFile = new TestInterpreter(
				new String[] {
					new File(tmpdir, "Expr.g4").getPath(),
					"s",
					new File(tmpdir, "does-not-exist.txt").getPath()
				},
				new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"),
				new PrintStream(missingErr, true, "UTF-8"));
			try {
				missingFile.runInterp();
				fail("Expected NoSuchFileException for missing input");
			}
			catch (NoSuchFileException expected) {
				assertTrue(new String(missingErr.toByteArray(), StandardCharsets.UTF_8).contains("Can't find input file"));
			}
		}
		finally {
			Locale.setDefault(prev);
		}
	}

	@Test
	public void u18ToolGenerateInterpreterDataAndVersionFallback() throws Exception {
		mkdir(tmpdir);
		String grammar =
			"grammar InterpCheck;\n" +
			"s : ID EOF ;\n" +
			"ID : [a-z]+ ;\n";
		writeFile(tmpdir, "InterpCheck.g4", grammar);
		Tool tool = new Tool(new String[] { "-o", tmpdir, new File(tmpdir, "InterpCheck.g4").getPath() });
		tool.processGrammarsOnCommandLine();
		assertEquals(0, tool.getNumErrors());

		Grammar g = tool.loadGrammar(new File(tmpdir, "InterpCheck.g4").getPath());
		String generated = Tool.generateInterpreterData(g);
		String written = new String(Files.readAllBytes(Paths.get(tmpdir, "InterpCheck.interp")), StandardCharsets.UTF_8);
		assertEquals(written, generated);
		assertTrue(generated.contains("token literal names:\n"));
		assertTrue(generated.contains("rule names:\ns\n"));
		assertTrue(generated.contains("atn:\n["));

		assertNotNull(Tool.VERSION);
		assertFalse("Tool.VERSION must not fall back to literal 4.x", "4.x".equals(Tool.VERSION));
		assertEquals(RuntimeMetaData.getRuntimeVersion(), Tool.VERSION);
	}

	@Test
	public void u19GeneratedParserAndLexerSuppressThisEscape() throws Exception {
		mkdir(tmpdir);
		String grammar =
			"grammar EscapeCheck;\n" +
			"e : e '+' e # Add\n" +
			"  | INT     # Int\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue equeue = antlr("EscapeCheck.g4", grammar, false);
		assertTrue(equeue.errors.isEmpty());

		Path parserPath = Paths.get(tmpdir, "EscapeCheckParser.java");
		Path lexerPath = Paths.get(tmpdir, "EscapeCheckLexer.java");
		String parserSrc = new String(Files.readAllBytes(parserPath), StandardCharsets.UTF_8);
		String lexerSrc = new String(Files.readAllBytes(lexerPath), StandardCharsets.UTF_8);
		assertTrue("Parser must emit @SuppressWarnings(\"this-escape\")",
			parserSrc.contains("@SuppressWarnings(\"this-escape\")"));
		assertTrue("Lexer must emit @SuppressWarnings(\"this-escape\")",
			lexerSrc.contains("@SuppressWarnings(\"this-escape\")"));
		assertTrue(compile("EscapeCheckLexer.java", "EscapeCheckParser.java",
			"EscapeCheckListener.java", "EscapeCheckBaseListener.java"));
	}

	@Test
	public void u20aMultiTokenAlternative64Tokens() throws Exception {
		final int tokensCount = 64;
		StringBuilder rule = new StringBuilder("r1: ");
		StringBuilder tokens = new StringBuilder();
		StringBuilder input = new StringBuilder();
		StringBuilder expected = new StringBuilder();
		for (int i = 0; i < tokensCount; i++) {
			String tok = "T" + i;
			rule.append(tok);
			if (i < tokensCount - 1) {
				rule.append(" | ");
			}
			else {
				rule.append(';');
			}
			tokens.append(tok).append(": '").append(tok).append("';\n");
			input.append(tok).append(' ');
			expected.append(tok);
		}
		String lastTok = "T" + tokensCount;
		tokens.append(lastTok).append(": '").append(lastTok).append("';\n");
		input.append(lastTok).append(' ');
		expected.append(lastTok);

		String grammar =
			"grammar P;\n" +
			"r: (r1 | " + lastTok + ")+ EOF { System.out.println($text); };\n" +
			rule + "\n" +
			tokens +
			"WS: [ ]+ -> skip;\n";
		String found = execParser("P.g4", grammar, "PParser", "PLexer", "r", input.toString(), false);
		assertEquals(expected.toString() + "\n", found);
		assertNull(this.stderrDuringParse);
	}

	@Test
	public void u12MalformedBinaryHeadersAndVarintsThrowIllegalState() throws Exception {
		// Bad magic
		try {
			org.antlr.v4.unicode.UnicodeBinaryReader.readSection(
				new java.io.ByteArrayInputStream(new byte[] { 0, 1, 2, 3, 0, 1, 0, 1 }), 1);
			org.junit.Assert.fail("Expected IllegalStateException for invalid magic");
		}
		catch (IllegalStateException expected) {
			// expected
		}

		// Out-of-bounds section offset (< headerLen)
		byte[] badOffset = new byte[] {
			0x41, 0x4E, 0x55, 0x44, 0x00, 0x01, 0x00, 0x01,
			0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x02
		};
		try {
			org.antlr.v4.unicode.UnicodeBinaryReader.readSection(new java.io.ByteArrayInputStream(badOffset), 1);
			org.junit.Assert.fail("Expected IllegalStateException for overlapping section offset");
		}
		catch (IllegalStateException expected) {
			// expected
		}

		// >5-byte unterminated varint
		byte[] hugeVarint = new byte[] { (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01 };
		try {
			org.antlr.v4.unicode.UnicodeBinaryReader.readVarint(hugeVarint, new int[] { 0 }, hugeVarint.length);
			org.junit.Assert.fail("Expected IllegalStateException for >5-byte varint");
		}
		catch (IllegalStateException expected) {
			// expected
		}
	}

	@Test
	public void u14InterpreterMissingProfileArgContinuesParsingRemainingFlags() throws Exception {
		mkdir(tmpdir);
		File gFile = new File(tmpdir, "ProfIgnore.g4");
		File inFile = new File(tmpdir, "in.txt");
		writeFile(tmpdir, "ProfIgnore.g4", "grammar ProfIgnore;\ns : ID EOF ;\nID : [a-z]+ ;\n");
		writeFile(tmpdir, "in.txt", "hello");

		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		TestInterpreter interp = new TestInterpreter(
			new String[] { gFile.getAbsolutePath(), "s", "-profile", "-tree", inFile.getAbsolutePath() },
			new PrintStream(outBuf, true, "UTF-8"),
			new PrintStream(errBuf, true, "UTF-8"));
		assertNull(interp.runInterp());
		assertTrue("Should still print parse tree after ignoring missing -profile CSV arg",
			outBuf.toString("UTF-8").contains("(s:1 hello <EOF>)"));
		assertTrue(errBuf.toString("UTF-8").contains("missing CSV filename on -profile"));
	}

	private static final class TestInterpreter extends Interpreter {
		TestInterpreter(String[] args, PrintStream out, PrintStream err) {
			super(args, out, err);
		}

		ParseInfo runInterp() throws org.antlr.runtime.RecognitionException, java.io.IOException {
			return interp();
		}
	}
}
