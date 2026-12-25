/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.apache.maven.plugin.logging.SystemStreamLog;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Iteration 2 {@code antlr4-maven-plugin} optimizations
 * ({@code M1}: per-execution SHA-256 digest cache with strict eviction on
 * generated outputs, regex-free path/quote normalization, and per-execution
 * one-shot AST cache).
 */
public class TestSwarmIter2MojoPerf {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testDigestCacheInvalidationDetectsSameMillisecondSameLengthMutation() throws Exception {
		File srcDir = tmp.newFolder("src");
		File libDir = tmp.newFolder("lib");
		File outDir = tmp.newFolder("out");
		File status = new File(tmp.newFolder("status"), "dependencies.properties");

		File lexerFile = new File(srcDir, "MyLex.g4");
		File parserFile = new File(srcDir, "MyPar.g4");
		File tokFile = new File(libDir, "MyLex.tokens");

		writeUtf8(lexerFile, "lexer grammar MyLex; A : 'a'; B : 'b';");
		writeUtf8(parserFile, "parser grammar MyPar; options { tokenVocab = MyLex; } s : A B;");
		writeUtf8(tokFile, "A=1\nB=2\n");

		GrammarDependencies deps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), status, "cfg-1", new SystemStreamLog());

		Set<File> grammars = new LinkedHashSet<File>();
		grammars.add(lexerFile);
		grammars.add(parserFile);
		Set<File> imports = Collections.singleton(tokFile);

		deps.analyze(grammars, imports, new org.antlr.v4.Tool());
		assertFalse("Unchanged grammar must not report changed", deps.isGrammarChanged(parserFile));
		assertFalse("Unchanged tokenVocab must not report changed", deps.isDependencyChanged(parserFile));

		// Rewrite MyLex.g4 with SAME length and preserve exact mtime to simulate sub-ms write
		long origMtime = lexerFile.lastModified();
		writeUtf8(lexerFile, "lexer grammar MyLex; A : 'x'; B : 'y';");
		assertTrue(lexerFile.setLastModified(origMtime));

		// Without invalidation, same-(mtime, length) cache entry would mask it;
		// explicit eviction (as triggered when a generated file is written) MUST detect immediately.
		deps.invalidateDigestCache(lexerFile);
		assertTrue("Invalidated same-length same-mtime dependency must be detected as changed",
			deps.isDependencyChanged(parserFile));

		// recordGeneratedOutput also automatically invalidates the written .tokens output path
		File impTokFile = new File(libDir, "ImportedLex.tokens");
		writeUtf8(impTokFile, "A=1\nB=2\n");
		File parserOnly = new File(srcDir, "OnlyPar.g4");
		writeUtf8(parserOnly, "parser grammar OnlyPar; options { tokenVocab = ImportedLex; } s : A;");
		GrammarDependencies deps2 = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), status, "cfg-1", new SystemStreamLog());
		deps2.analyze(Collections.singleton(parserOnly), Collections.singleton(impTokFile), new org.antlr.v4.Tool());
		assertFalse(deps2.isDependencyChanged(parserOnly));

		long tokMtime2 = impTokFile.lastModified();
		writeUtf8(impTokFile, "A=3\nB=4\n");
		assertTrue(impTokFile.setLastModified(tokMtime2));
		deps2.recordGeneratedOutput(parserOnly, impTokFile);
		assertTrue("recordGeneratedOutput must evict generated .tokens file from SHA-256 cache",
			deps2.isDependencyChanged(parserOnly));
	}

	@Test
	public void testRegexFreeStripPathAndStripQuotesParity() throws Exception {
		Method stripPath = GrammarDependencies.class.getDeclaredMethod("stripPath", String.class);
		Method stripQuotes = GrammarDependencies.class.getDeclaredMethod("stripQuotes", String.class);
		stripPath.setAccessible(true);
		stripQuotes.setAccessible(true);

		String[] pathCases = {
			"", "Foo", "/Foo", "a/b/c/Foo", "C:\\dir\\sub\\Foo", "a/b\\c/Bar", "trailing/"
		};
		for (String s : pathCases) {
			String expected = s.replaceAll("^.*[/\\\\]", "");
			assertEquals("stripPath mismatch for: " + s, expected, stripPath.invoke(null, s));
		}

		String[] quoteCases = {
			"", "'", "''", "'Foo'", "'Foo", "Foo'", "F'oo", "'''a'''", "'a/b/Foo'"
		};
		for (String s : quoteCases) {
			String expected = s.replaceAll("\\A'|'\\Z", "");
			assertEquals("stripQuotes mismatch for: " + s, expected, stripQuotes.invoke(null, s));
		}
	}

	private static void writeUtf8(File file, String content) throws Exception {
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
	}
}
