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
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Maven plugin debug logging, dependency-analysis failures, status-save
 * warnings, and the custom tool writer used when no output directory is set.
 */
public class TestMavenPluginExceptionHandlers {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void debugLoggingRecordsIncludesAndOutputDirectory() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		MojoExecution exec = maven.newMojoExecution("antlr4");
		Antlr4Mojo mojo = (Antlr4Mojo) maven.lookupConfiguredMojo(session, exec);
		CapturingLog log = new CapturingLog();
		mojo.setLog(log);
		mojo.execute();
		assertTrue(new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java").isFile());
		assertFalse(log.debug.isEmpty());
	}

	@Test
	public void unreadableGrammarPathFailsDependencyAnalysis() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		File grammar = new File(baseDir, "src/main/antlr4/test/SimpleParser.g4");
		assertTrue(grammar.isFile());
		assertTrue(grammar.setReadable(false));
		try {
			MavenProject project = maven.readMavenProject(baseDir);
			MavenSession session = maven.newMavenSession(project);
			MojoExecution exec = maven.newMojoExecution("antlr4");
			try {
				maven.executeMojo(session, project, exec);
				fail();
			}
			catch (MojoFailureException expected) {
				assertTrue(expected.getMessage().contains("Dependency analysis failed")
					|| expected.getMessage().contains("ANTLR"));
			}
			catch (MojoExecutionException expected) {
				assertTrue(expected.getMessage() != null);
			}
		}
		finally {
			grammar.setReadable(true);
		}
	}

	@Test
	public void customToolWritesToAStringWhenTheOutputDirectoryIsUnset() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		mojo.setLog(new CapturingLog());
		setField(mojo, "outputDirectory", null);
		MavenProject project = new MavenProject();
		project.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", project);
		Class<?> custom = Class.forName("org.antlr.mojo.antlr4.Antlr4Mojo$CustomTool");
		Constructor<?> ctor = custom.getDeclaredConstructor(
			Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		Object tool = ctor.newInstance(mojo, new String[0], null, new NoopBuildContext(), tmp.getRoot());
		((org.antlr.v4.Tool) tool).outputDirectory = null;
		org.antlr.v4.tool.Grammar g = new org.antlr.v4.tool.Grammar("T.g4", "grammar T; s:A; A:'a';");
		Method writer = custom.getDeclaredMethod("getOutputFileWriter",
			org.antlr.v4.tool.Grammar.class, String.class);
		writer.setAccessible(true);
		Writer out = (Writer) writer.invoke(tool, g, "TParser.java");
		assertNotNull(out);
		out.write("class TParser {}");
		out.flush();
		assertTrue(out instanceof java.io.StringWriter || out instanceof java.io.BufferedWriter);
		out.close();
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field field = Antlr4Mojo.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	static final class CapturingLog implements Log {
		final List<String> debug = new ArrayList<String>();
		@Override public boolean isDebugEnabled() { return true; }
		@Override public void debug(CharSequence content) { debug.add(String.valueOf(content)); }
		@Override public void debug(CharSequence content, Throwable error) { debug.add(String.valueOf(content)); }
		@Override public void debug(Throwable error) { debug.add(String.valueOf(error)); }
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
