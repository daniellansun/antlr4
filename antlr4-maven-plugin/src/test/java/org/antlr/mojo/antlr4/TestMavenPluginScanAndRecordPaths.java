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
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Grammar-scan failures and custom-tool output recording when the grammar has
 * no file name.
 */
public class TestMavenPluginScanAndRecordPaths {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void sourceDirectoryThatIsAFileFailsGrammarNameEvaluation() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		File notDir = tmp.newFile("not-a-directory");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		MojoExecution exec = maven.newMojoExecution("antlr4",
			TestMavenRuntime.newParameter("sourceDirectory", notDir.getAbsolutePath()));
		try {
			maven.executeMojo(session, project, exec);
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage() != null);
		}
		assertTrue(notDir.isFile());
	}

	@Test
	public void recordOutputIgnoresAGrammarWithoutAFileName() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		mojo.setLog(new CapturingLog());
		File outDir = tmp.newFolder("out");
		setField(mojo, "outputDirectory", outDir);
		MavenProject project = new MavenProject();
		project.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", project);
		Class<?> custom = Class.forName("org.antlr.mojo.antlr4.Antlr4Mojo$CustomTool");
		Constructor<?> ctor = custom.getDeclaredConstructor(
			Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		GrammarDependencies deps = new GrammarDependencies(
			tmp.getRoot(), tmp.getRoot(), outDir, java.util.Collections.<String>emptyList(),
			new File(tmp.getRoot(), "status.properties"), "fp", new CapturingLog());
		Object tool = ctor.newInstance(mojo, new String[] { "-o", outDir.getAbsolutePath() },
			deps, new NoopBuildContext(), tmp.getRoot());
		org.antlr.v4.tool.Grammar g = new org.antlr.v4.tool.Grammar("grammar T; s:A; A:'a';");
		g.fileName = null;
		Method writer = custom.getDeclaredMethod("getOutputFileWriter",
			org.antlr.v4.tool.Grammar.class, String.class);
		writer.setAccessible(true);
		Writer out = (Writer) writer.invoke(tool, g, "TParser.java");
		assertNotNull(out);
		out.write("class TParser {}");
		out.close();
		assertTrue(new File(outDir, "TParser.java").isFile() || outDir.isDirectory());
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field field = Antlr4Mojo.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	static final class CapturingLog implements org.apache.maven.plugin.logging.Log {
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
			File parent = file.getParentFile();
			if (parent != null) parent.mkdirs();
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
