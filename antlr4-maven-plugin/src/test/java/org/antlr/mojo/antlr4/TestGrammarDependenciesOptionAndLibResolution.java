/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Dependency analysis of token vocabularies resolved from the library
 * directory, and of option blocks that are not simple assignments.
 */
public class TestGrammarDependenciesOptionAndLibResolution {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void tokenVocabFallsBackToTheLibraryAndIgnoresNonAssignmentOptions() throws Exception {
		File source = tmp.newFolder("src");
		File lib = tmp.newFolder("lib");
		File output = tmp.newFolder("out");
		File status = new File(tmp.getRoot(), "deps.properties");

		File lexer = new File(lib, "L.g4");
		Files.write(lexer.toPath(), "lexer grammar L; A:'a';".getBytes(StandardCharsets.UTF_8));
		File parser = new File(source, "P.g4");
		Files.write(parser.toPath(),
			("parser grammar P;\n" +
			 "options { tokenVocab=L; language=Java; }\n" +
			 "s:A;\n").getBytes(StandardCharsets.UTF_8));

		GrammarDependencies deps = new GrammarDependencies(
			source, lib, output, Collections.<String>emptyList(), status, "cfg", new CapturingLog());
		Set<File> grammars = new HashSet<File>();
		grammars.add(parser);
		Set<File> imports = new HashSet<File>();
		imports.add(lexer);
		deps.analyze(grammars, imports, new Tool());

		assertTrue(deps.hasGrammarRecord(parser));
		assertFalse(deps.isGrammarChanged(parser));
		deps.save();
		assertTrue(status.isFile());
		String text = new String(Files.readAllBytes(status.toPath()), StandardCharsets.UTF_8);
		assertTrue(text.contains("P.g4"));
	}

	private static final class CapturingLog implements org.apache.maven.plugin.logging.Log {
		@Override public boolean isDebugEnabled() { return false; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return false; }
		@Override public void info(CharSequence content) { }
		@Override public void info(CharSequence content, Throwable error) { }
		@Override public void info(Throwable error) { }
		@Override public boolean isWarnEnabled() { return false; }
		@Override public void warn(CharSequence content) { }
		@Override public void warn(CharSequence content, Throwable error) { }
		@Override public void warn(Throwable error) { }
		@Override public boolean isErrorEnabled() { return false; }
		@Override public void error(CharSequence content) { }
		@Override public void error(CharSequence content, Throwable error) { }
		@Override public void error(Throwable error) { }
	}
}
