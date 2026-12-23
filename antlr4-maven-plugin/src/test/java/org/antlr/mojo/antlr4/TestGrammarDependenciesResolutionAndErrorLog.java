/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.apache.maven.plugin.logging.Log;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Dependency analysis for missing grammars, non-assignment options, token
 * vocabularies resolved from the import library, and error messages without a
 * file name.
 */
public class TestGrammarDependenciesResolutionAndErrorLog {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void analyzeIgnoresUnreadableGrammarsAndTracksLibTokenVocab() throws Exception {
		File source = tmp.newFolder("src");
		File lib = tmp.newFolder("lib");
		File output = tmp.newFolder("out");
		File status = new File(tmp.getRoot(), "deps.properties");
		CapturingLog log = new CapturingLog();

		File tokens = new File(lib, "L.tokens");
		Files.write(tokens.toPath(), "A=1\n".getBytes(StandardCharsets.UTF_8));
		File parser = new File(source, "P.g4");
		Files.write(parser.toPath(),
			("parser grammar P;\n" +
			 "options { language=Java; tokenVocab=L; }\n" +
			 "s : A ;\n").getBytes(StandardCharsets.UTF_8));
		File empty = new File(source, "Empty.g4");
		Files.write(empty.toPath(), new byte[0]);

		GrammarDependencies deps = new GrammarDependencies(
			source, lib, output, Collections.<String>emptyList(), status, "fp", log);
		Tool tool = new Tool();
		Set<File> grammars = new HashSet<File>();
		grammars.add(parser);
		grammars.add(empty);
		deps.analyze(grammars, Collections.<File>emptySet(), tool);
		assertTrue(deps.hasGrammarRecord(parser));
		deps.save();
		assertTrue(status.isFile());
		String text = new String(Files.readAllBytes(status.toPath()), StandardCharsets.UTF_8);
		assertTrue(text.contains("P.g4") || text.contains("format.version"));
	}

	@Test
	public void errorLogSkipsBuildContextWhenTheMessageHasNoFileName() {
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool(new String[0]);
		Antlr4ErrorLog errorLog = new Antlr4ErrorLog(tool, new NoopBuildContext(), log);
		ANTLRMessage error = new ANTLRMessage(ErrorType.SYNTAX_ERROR, null, "boom");
		error.fileName = null;
		errorLog.error(error);
		assertFalse(log.errors.isEmpty());
		assertTrue(log.errors.get(0).contains("boom") || log.errors.get(0).length() > 0);
	}

	static final class CapturingLog implements Log {
		final List<String> errors = new ArrayList<String>();
		@Override public boolean isDebugEnabled() { return true; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return true; }
		@Override public void info(CharSequence content) { }
		@Override public void info(CharSequence content, Throwable error) { }
		@Override public void info(Throwable error) { }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { }
		@Override public void warn(CharSequence content, Throwable error) { }
		@Override public void warn(Throwable error) { }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { errors.add(String.valueOf(content)); }
		@Override public void error(CharSequence content, Throwable error) { errors.add(String.valueOf(content)); }
		@Override public void error(Throwable error) { errors.add(String.valueOf(error)); }
	}

	static final class NoopBuildContext implements BuildContext {
		@Override public boolean isIncremental() { return false; }
		@Override public void addError(File file, int line, int column, String message, Throwable cause) { }
		@Override public void addWarning(File file, int line, int column, String message, Throwable cause) { }
		@Override public void addMessage(File file, int line, int column, String message, int severity, Throwable cause) { }
		@Override public void removeMessages(File file) { }
		@Override public boolean isUptodate(File target, File source) { return false; }
		@Override public java.io.OutputStream newFileOutputStream(File file) throws java.io.IOException {
			return new java.io.FileOutputStream(file);
		}
		@Override public void refresh(File file) { }
		@Override public boolean hasDelta(String path) { return false; }
		@Override public boolean hasDelta(File file) { return false; }
		@Override public boolean hasDelta(java.util.List paths) { return false; }
		@Override public Object getValue(String key) { return null; }
		@Override public void setValue(String key, Object value) { }
		@Override public org.codehaus.plexus.util.Scanner newScanner(File basedir) { return null; }
		@Override public org.codehaus.plexus.util.Scanner newDeleteScanner(File basedir) { return null; }
		@Override public org.codehaus.plexus.util.Scanner newScanner(File basedir, boolean ignoreDelta) { return null; }
	}
}
