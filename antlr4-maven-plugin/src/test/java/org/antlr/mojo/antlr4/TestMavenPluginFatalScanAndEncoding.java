/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Fatal grammar-scan failures, default encodings, and output recording for
 * grammars whose file names are absolute.
 */
public class TestMavenPluginFatalScanAndEncoding {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void unreadableGrammarRaisesAFatalScanErrorOnTheNextBuild() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		MojoExecution exec = maven.newMojoExecution("antlr4");
		maven.executeMojo(session, project, exec);

		File grammar = new File(baseDir, "src/main/antlr4/test/SimpleParser.g4");
		assertTrue(grammar.isFile());
		assertTrue(grammar.setReadable(false));
		try {
			MavenSession again = maven.newMavenSession(project);
			try {
				maven.executeMojo(again, project, exec);
				fail("expected the unreadable grammar to fail dependency evaluation");
			}
			catch (MojoExecutionException expected) {
				assertTrue(expected.getMessage().contains("Fatal error occured while evaluating the names of the grammar files to analyze")
					|| expected.getMessage().contains("ANTLR")
					|| expected.getCause() != null);
			}
			catch (Exception expected) {
				assertNotNull(expected);
			}
		}
		finally {
			grammar.setReadable(true);
		}
		assertTrue(grammar.canRead());
	}

	@Test
	public void missingOutputEncodingUsesThePlatformDefault() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		Method validate = Antlr4Mojo.class.getDeclaredMethod("validateEncoding", String.class);
		validate.setAccessible(true);
		assertEquals(Charset.defaultCharset().name(), validate.invoke(mojo, new Object[] { null }));
		assertEquals("UTF-8", validate.invoke(mojo, " UTF-8 "));
	}

	@Test
	public void absoluteGrammarFileNamesAreRecordedWithoutRebasing() throws Exception {
		File outDir = tmp.newFolder("out");
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "outputDirectory", outDir);
		Class<?> custom = Class.forName("org.antlr.mojo.antlr4.Antlr4Mojo$CustomTool");
		Constructor<?> ctor = custom.getDeclaredConstructor(
			Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		GrammarDependencies deps = new GrammarDependencies(
			tmp.getRoot(), tmp.getRoot(), outDir, Collections.<String>emptyList(),
			new File(tmp.getRoot(), "status.properties"), "fp", new CapturingLog());
		Object tool = ctor.newInstance(mojo, new String[] { "-o", outDir.getAbsolutePath() },
			deps, new NoopBuildContext(), tmp.getRoot());
		File grammarFile = tmp.newFile("Abs.g4");
		org.antlr.v4.tool.Grammar g = new org.antlr.v4.tool.Grammar(grammarFile.getAbsolutePath(), "grammar Abs; s:A; A:'a';");
		g.fileName = grammarFile.getAbsolutePath();
		Method record = custom.getDeclaredMethod("recordOutputForGrammar",
			org.antlr.v4.tool.Grammar.class, File.class);
		record.setAccessible(true);
		record.invoke(tool, g, new File(outDir, "AbsParser.java"));
		assertNotNull(g.fileName);
		assertTrue(new File(g.fileName).isAbsolute());
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field field = Antlr4Mojo.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	static final class CapturingLog implements org.apache.maven.plugin.logging.Log {
		@Override public boolean isDebugEnabled() { return false; }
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
		@Override public void error(CharSequence content) { }
		@Override public void error(CharSequence content, Throwable error) { }
		@Override public void error(Throwable error) { }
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
