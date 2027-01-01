/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Headless coverage tests for {@link Interpreter} diagnostic listeners,
 * split grammar loading, profiling CSV export, and CLI argument handling.
 */
public class TestCovToolCoreInterpreter {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testInterpreterDiagnosticListenerProfileCsvAndSplitGrammars() throws Exception {
		File dir = tmp.newFolder("interp");
		// Grammar with a warning (duplicate lexer token pattern) + decision for profiling
		File gWarn = new File(dir, "WarnG.g4");
		Files.write(gWarn.toPath(), (
			"grammar WarnG;\n" +
			"options { language = Java; }\n" +
			"s : 'a' | 'b' ;\n" +
			"DEAD : 'c' ;\n" +
			"DEAD2 : 'c' ;\n").getBytes(StandardCharsets.UTF_8));
		File input = new File(dir, "in.txt");
		Files.write(input.toPath(), "a".getBytes(StandardCharsets.UTF_8));
		File csv = new File(dir, "prof.csv");

		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		ParseInfo info;
		ToolTestSupport.StdCapture traceCap = new ToolTestSupport.StdCapture();
		try {
			Interpreter interp = new Interpreter(
				new String[] {
					gWarn.getAbsolutePath(), "s",
					"-tokens", "-tree", "-trace",
					"-encoding", "UTF-8",
					"-profile", csv.getAbsolutePath(),
					input.getAbsolutePath()
				},
				new PrintStream(outBuf, true, "UTF-8"),
				new PrintStream(errBuf, true, "UTF-8"));
			info = interp.interp();
		}
		finally {
			traceCap.close();
		}
		assertNotNull(info);
		String outStr = outBuf.toString("UTF-8");
		assertTrue("unexpected out: " + outStr, outStr.contains("(s:1 a)"));
		assertTrue("trace output expected", traceCap.out().contains("enter   s"));
		assertTrue(csv.exists());
		String csvText = new String(Files.readAllBytes(csv.toPath()), StandardCharsets.UTF_8);
		assertTrue(csvText.startsWith("Rule,Invocations,Time (ms),Total k,Max k,Ambiguities,DFA cache miss"));

		// Grammar with an error triggers ANTLRToolListener.error() in createDiagnosticListener
		File gErr = new File(dir, "ErrG.g4");
		Files.write(gErr.toPath(), (
			"grammar ErrG;\n" +
			"s : UNDEFINED_RULE ;\n" +
			"A : 'a' ;\n").getBytes(StandardCharsets.UTF_8));
		ByteArrayOutputStream outErr = new ByteArrayOutputStream();
		ByteArrayOutputStream errErr = new ByteArrayOutputStream();
		ToolTestSupport.StdCapture errCap = new ToolTestSupport.StdCapture();
		try {
			Interpreter errInterp = new Interpreter(
				new String[] { gErr.getAbsolutePath(), "s", input.getAbsolutePath() },
				new PrintStream(outErr, true, "UTF-8"),
				new PrintStream(errErr, true, "UTF-8"));
			errInterp.interp();
		}
		finally {
			errCap.close();
		}
		assertTrue("error listener should capture undefined token/rule diagnostic",
			errErr.toString("UTF-8").contains("warning") || errErr.toString("UTF-8").contains("error"));

		// Lexer-first split grammar order swap + unknown start rule returns null
		File lexFile = new File(dir, "SplitLexer.g4");
		File parFile = new File(dir, "SplitParser.g4");
		Files.write(lexFile.toPath(), "lexer grammar SplitLexer; A : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(parFile.toPath(), "parser grammar SplitParser; options { tokenVocab = SplitLexer; } s : A ;".getBytes(StandardCharsets.UTF_8));
		ByteArrayOutputStream outSplit = new ByteArrayOutputStream();
		ByteArrayOutputStream errSplit = new ByteArrayOutputStream();
		Interpreter splitInterp = new Interpreter(
			new String[] { lexFile.getAbsolutePath(), parFile.getAbsolutePath(), "noSuchStartRule", input.getAbsolutePath() },
			new PrintStream(outSplit, true, "UTF-8"),
			new PrintStream(errSplit, true, "UTF-8"));
		assertNull(splitInterp.interp());
		assertTrue(errSplit.toString("UTF-8").contains("No such start rule: noSuchStartRule"));
	}
}
