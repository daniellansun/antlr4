/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import me.sunlan.antlr4_maven_plugin.HelpMojo;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.apache.maven.plugin.logging.Log;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Direct contracts for incremental grammar dependency tracking and the
 * generated help goal's formatting helpers.
 */
public class TestGrammarDependenciesAndHelpFormatting {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void recordGeneratedOutputCreatesARecordAndSaveCreatesParentDirectories() throws Exception {
		File source = tmp.newFolder("src");
		File lib = tmp.newFolder("lib");
		File output = tmp.newFolder("out");
		File statusParent = new File(tmp.getRoot(), "status-dir");
		File status = new File(statusParent, "dependencies.properties");
		CapturingLog log = new CapturingLog();

		GrammarDependencies deps = new GrammarDependencies(
			source, lib, output, Collections.<String>emptyList(), status, "fp", log);
		File grammar = new File(source, "T.g4");
		Files.write(grammar.toPath(), "grammar T; s:A; A:'a';".getBytes(StandardCharsets.UTF_8));
		File generated = new File(output, "TParser.java");
		Files.write(generated.toPath(), "class TParser {}".getBytes(StandardCharsets.UTF_8));

		deps.recordGeneratedOutput(null, generated);
		deps.recordGeneratedOutput(grammar, null);
		deps.recordGeneratedOutput(grammar, generated);
		assertTrue(deps.getExpectedOutputsForTest(grammar).size() >= 1);

		deps.save();
		assertTrue(status.isFile());
		String text = new String(Files.readAllBytes(status.toPath()), StandardCharsets.UTF_8);
		assertTrue(text.contains("format.version"));
	}

	@Test
	public void emptyStatusIsNotWrittenAndAnalyzeTracksTokenVocabAndImports() throws Exception {
		File source = tmp.newFolder("src2");
		File lib = tmp.newFolder("lib2");
		File output = tmp.newFolder("out2");
		File status = new File(tmp.getRoot(), "empty-status.properties");
		CapturingLog log = new CapturingLog();
		GrammarDependencies empty = new GrammarDependencies(
			source, lib, output, Collections.<String>emptyList(), status, null, log);
		empty.save();
		assertFalse(status.exists());

		File lexer = new File(source, "L.g4");
		Files.write(lexer.toPath(), "lexer grammar L; A:'a';".getBytes(StandardCharsets.UTF_8));
		File parser = new File(source, "P.g4");
		Files.write(parser.toPath(),
			"parser grammar P; options { tokenVocab=L; } s:A;".getBytes(StandardCharsets.UTF_8));
		File importer = new File(source, "I.g4");
		Files.write(importer.toPath(),
			"grammar I; import L; s:A;".getBytes(StandardCharsets.UTF_8));

		GrammarDependencies deps = new GrammarDependencies(
			source, lib, output, Collections.singletonList("-package"), status, "cfg", log);
		Tool tool = new Tool();
		Set<File> grammars = new HashSet<File>();
		grammars.add(parser);
		grammars.add(importer);
		Set<File> imports = new HashSet<File>();
		imports.add(lexer);
		deps.analyze(grammars, imports, tool);
		assertTrue(deps.hasGrammarRecord(parser));
		assertTrue(deps.hasGrammarRecord(importer));
		deps.save();
		assertTrue(status.isFile());
	}

	@Test
	public void errorLogRewritesNewlinesWhenTheGnuFormatIsSelected() {
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool(new String[0]);
		tool.errMgr.setFormat("gnu");
		Antlr4ErrorLog errorLog = new Antlr4ErrorLog(tool, new NoopBuildContext(), log);
		ANTLRMessage error = new ANTLRMessage(ErrorType.SYNTAX_ERROR, null, "boom\nagain");
		error.fileName = "T.g4";
		error.line = 1;
		error.charPosition = 0;
		errorLog.error(error);
		assertFalse(log.errors.isEmpty());
		assertFalse(log.errors.get(0).contains("\n"));
	}

	@Test
	public void helpFormattingHelpersSplitTabsAndExtractMavenProperties() throws Exception {
		Method indent = HelpMojo.class.getDeclaredMethod("getIndentLevel", String.class);
		indent.setAccessible(true);
		assertEquals(0, indent.invoke(null, "plain"));
		assertEquals(2, indent.invoke(null, "\t\tbody"));
		assertTrue(((Integer) indent.invoke(null, "\tbody\tmore")).intValue() >= 1);

		Method property = HelpMojo.class.getDeclaredMethod("getPropertyFromExpression", String.class);
		property.setAccessible(true);
		assertEquals("foo", property.invoke(null, "${foo}"));
		assertEquals(null, property.invoke(null, "foo"));
		assertEquals(null, property.invoke(null, "${a}${b}"));

		Method toLines = HelpMojo.class.getDeclaredMethod("toLines", String.class, int.class, int.class, int.class);
		toLines.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> lines = (List<String>) toLines.invoke(null, "word\twith\u00A0nbsp and a long description that should wrap", 1, 2, 20);
		assertFalse(lines.isEmpty());
		assertNotNull(lines.get(0));
	}

	private static final class CapturingLog implements Log {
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

	private static final class NoopBuildContext implements BuildContext {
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
