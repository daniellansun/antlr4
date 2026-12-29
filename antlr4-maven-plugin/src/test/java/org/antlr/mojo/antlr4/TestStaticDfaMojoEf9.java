/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.junit.Rule;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static io.takari.maven.testing.TestMavenRuntime.newParameter;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Targeted tests for Wave 3 {@code EF9} Maven plugin integration:
 * {@code staticLexerDfa} and {@code staticParserDfa} parameters, default
 * zero-emission, incremental config-fingerprint invalidation, and
 * {@code splitParser} placement.
 */
public class TestStaticDfaMojoEf9 {

	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void staticDfaFlagsEmitAndTriggerIncrementalRebuild() throws Exception {
		File basedir = resources.getBasedir("importTokens");
		// Replace grammar with a clean combined grammar that has a multi-token decision
		File srcDir = new File(basedir, "src/main/antlr4/test");
		File[] existing = srcDir.listFiles();
		if (existing != null) {
			for (File f : existing) {
				if (f.isFile()) {
					assertTrue(f.delete());
				}
			}
		}
		File grammar = new File(srcDir, "StaticCalc.g4");
		Files.write(grammar.toPath(), (
			"grammar StaticCalc;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : ID ID ';' | ID ID ',' | KW_A expr ';' ;\n" +
			"expr : expr '*' expr | expr '+' expr | ID | INT ;\n" +
			"KW_A : 'alpha' ; KW_B : 'beta' ; KW_C : 'gamma' ;\n" +
			"ID : [a-zA-Z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;\n"
		).getBytes(StandardCharsets.UTF_8));

		File genDir = new File(basedir, "target/generated-sources/antlr4/test");
		File lexerFile = new File(genDir, "StaticCalcLexer.java");
		File parserFile = new File(genDir, "StaticCalcParser.java");
		File dfaFile = new File(genDir, "StaticCalcParserDFA.java");

		// 1. Default run: staticLexerDfa=false, staticParserDfa=false -> zero static DFA code emitted
		maven.executeMojo(basedir, "antlr4");
		assertTrue(lexerFile.isFile());
		assertTrue(parserFile.isFile());
		String defLexer = new String(Files.readAllBytes(lexerFile.toPath()), StandardCharsets.UTF_8);
		String defParser = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertFalse(defLexer.contains("StaticDfaHolder"));
		assertFalse(defParser.contains("StaticDfaHolder"));

		// 2. Flip staticLexerDfa=true & staticParserDfa=true -> config fingerprint changes -> rebuilds!
		maven.executeMojo(basedir, "antlr4",
			newParameter("staticLexerDfa", "true"),
			newParameter("staticParserDfa", "true"));
		String aotLexer = new String(Files.readAllBytes(lexerFile.toPath()), StandardCharsets.UTF_8);
		String aotParser = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertTrue("Expected StaticLexerDfaSupport in generated lexer",
			aotLexer.contains("StaticLexerDfaSupport.register(_ATN"));
		assertTrue("Expected StaticParserDfaSupport in generated parser",
			aotParser.contains("StaticParserDfaSupport.register(_ATN"));

		// 3. Combine with splitParser=true -> <P>DFA.java gets StaticParserDfaSupport, <P>.java stays lean
		maven.executeMojo(basedir, "antlr4",
			newParameter("splitParser", "true"),
			newParameter("staticLexerDfa", "true"),
			newParameter("staticParserDfa", "true"));
		assertTrue(dfaFile.isFile());
		String splitDfa = new String(Files.readAllBytes(dfaFile.toPath()), StandardCharsets.UTF_8);
		String splitLean = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertTrue("<P>DFA.java must register static parser DFA",
			splitDfa.contains("StaticParserDfaSupport.register(_ATN"));
		assertFalse("Lean <P>.java must not duplicate StaticDfaHolder",
			splitLean.contains("StaticDfaHolder"));

		// 4. Delete grammar -> EF10 stale pruning removes split DFA, parser, and lexer outputs
		assertTrue("StaticCalc.g4 must be deleted", grammar.delete());
		maven.executeMojo(basedir, "antlr4",
			newParameter("splitParser", "true"),
			newParameter("staticLexerDfa", "true"),
			newParameter("staticParserDfa", "true"));
		assertFalse("Deleted grammar's <P>DFA.java must be pruned", dfaFile.exists());
		assertFalse("Deleted grammar's <P>.java must be pruned", parserFile.exists());
		assertFalse("Deleted grammar's <L>.java must be pruned", lexerFile.exists());
	}
}
