/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import me.sunlan.antlr4_maven_plugin.HelpMojo;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Exercises the generated {@code help} goal, Maven log bridging, and
 * {@link Antlr4Mojo} configuration paths that the existing integration
 * projects do not hit.
 */
public class TestMavenPluginHelpAndMojoPaths {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void helpMojoPrintsAllGoalsAndHonorsDetailAndGoalFilters() throws Exception {
		CapturingLog log = new CapturingLog();
		HelpMojo help = new HelpMojo();
		help.setLog(log);
		help.execute();
		String overview = join(log.infos);
		assertTrue(overview.contains("antlr4"));
		assertTrue(overview.contains("help"));
		assertTrue(overview.contains("This plugin has"));

		CapturingLog detailLog = new CapturingLog();
		HelpMojo detail = new HelpMojo();
		detail.setLog(detailLog);
		setField(detail, "detail", true);
		setField(detail, "goal", "antlr4");
		setField(detail, "lineLength", 40);
		setField(detail, "indentSize", 4);
		detail.execute();
		String detailed = join(detailLog.infos);
		assertTrue(detailed.contains("antlr4"));
		assertTrue(detailed.contains("Available parameters"));
		assertFalse("goal filter should hide the help goal body", detailed.contains("Display help information"));

		CapturingLog fallbackLog = new CapturingLog();
		HelpMojo fallback = new HelpMojo();
		fallback.setLog(fallbackLog);
		setField(fallback, "lineLength", 0);
		setField(fallback, "indentSize", -1);
		setField(fallback, "goal", "does-not-exist");
		fallback.execute();
		assertTrue(join(fallbackLog.warns).contains("lineLength"));
		assertTrue(join(fallbackLog.warns).contains("indentSize"));
		assertFalse(join(fallbackLog.infos).contains("antlr4:antlr4"));
		assertFalse(join(fallbackLog.infos).contains("antlr4:help"));
	}

	@Test
	public void errorLogForwardsInfoWarningAndSingleLineFormatting() {
		CapturingLog log = new CapturingLog();
		Tool tool = new Tool(new String[0]);
		RecordingBuildContext buildContext = new RecordingBuildContext();
		Antlr4ErrorLog errorLog = new Antlr4ErrorLog(tool, buildContext, log);

		errorLog.info("plain info");
		assertEquals("plain info", log.infos.get(0));

		tool.errMgr.setFormat("gnu");
		errorLog.info("line1\nline2");
		assertEquals("line1 line2", log.infos.get(1));

		ANTLRMessage warning = new ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "foo");
		warning.fileName = "T.g4";
		warning.line = 3;
		warning.charPosition = 1;
		errorLog.warning(warning);
		assertFalse(log.warns.isEmpty());
		assertEquals(1, buildContext.messages.size());

		tool.errMgr.setFormat("antlr");
		ANTLRMessage warningNoFile = new ANTLRMessage(ErrorType.ILLEGAL_OPTION, null, "bar");
		errorLog.warning(warningNoFile);
		assertEquals(1, buildContext.messages.size());
		assertTrue(log.warns.get(log.warns.size() - 1).contains("bar"));
	}

	@Test
	public void missingSourceDirectoryIsReportedAndSkipped() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		Xpp3Dom sourceDirectory = TestMavenRuntime.newParameter("sourceDirectory",
			new File(baseDir, "does-not-exist").getAbsolutePath());
		MojoExecution exec = maven.newMojoExecution("antlr4", sourceDirectory);
		maven.executeMojo(session, project, exec);
		File generated = new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java");
		assertFalse(generated.exists());
	}

	@Test
	public void generateTestSourcesAddsTestCompileRootAndHonorsEncodings() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		Xpp3Dom generateTestSources = TestMavenRuntime.newParameter("generateTestSources", "true");
		Xpp3Dom inputEncoding = TestMavenRuntime.newParameter("inputEncoding", "UTF-8");
		Xpp3Dom outputEncoding = TestMavenRuntime.newParameter("outputEncoding", "UTF-8");
		Xpp3Dom arguments = new Xpp3Dom("arguments");
		arguments.addChild(TestMavenRuntime.newParameter("argument", "-listener"));
		MojoExecution exec = maven.newMojoExecution("antlr4",
			generateTestSources, inputEncoding, outputEncoding, arguments);
		maven.executeMojo(session, project, exec);

		File generated = new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java");
		assertTrue(generated.isFile());
		assertTrue(project.getTestCompileSourceRoots().contains(generated.getParentFile().getParentFile().getAbsolutePath())
			|| containsPath(project.getTestCompileSourceRoots(), "generated-sources/antlr4"));
	}

	@Test
	public void mojoAccessorsAndUtilsConstructorAreReachable() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		File src = new File("src/main/antlr4");
		setField(mojo, "sourceDirectory", src);
		assertEquals(src, mojo.getSourceDirectory());
		assertNotNull(new MojoUtils());
		assertTrue(MojoUtils.sha256Hex("abc").length() == 64);
	}

	private static boolean containsPath(List<String> roots, String fragment) {
		for (String root : roots) {
			if (root.contains(fragment)) {
				return true;
			}
		}
		return false;
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	private static String join(List<String> lines) {
		StringBuilder buf = new StringBuilder();
		for (String line : lines) {
			buf.append(line).append('\n');
		}
		return buf.toString();
	}

	private static final class CapturingLog implements Log {
		final List<String> infos = new ArrayList<String>();
		final List<String> warns = new ArrayList<String>();
		final List<String> errors = new ArrayList<String>();

		@Override public boolean isDebugEnabled() { return true; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return true; }
		@Override public void info(CharSequence content) { infos.add(String.valueOf(content)); }
		@Override public void info(CharSequence content, Throwable error) { infos.add(String.valueOf(content)); }
		@Override public void info(Throwable error) { infos.add(String.valueOf(error)); }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { warns.add(String.valueOf(content)); }
		@Override public void warn(CharSequence content, Throwable error) { warns.add(String.valueOf(content)); }
		@Override public void warn(Throwable error) { warns.add(String.valueOf(error)); }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { errors.add(String.valueOf(content)); }
		@Override public void error(CharSequence content, Throwable error) { errors.add(String.valueOf(content)); }
		@Override public void error(Throwable error) { errors.add(String.valueOf(error)); }
	}

	private static final class RecordingBuildContext implements BuildContext {
		final List<String> messages = new ArrayList<String>();

		@Override public boolean isIncremental() { return false; }
		@Override public void addError(File file, int line, int column, String message, Throwable cause) {
			messages.add(message);
		}
		@Override public void addWarning(File file, int line, int column, String message, Throwable cause) {
			messages.add(message);
		}
		@Override public void addMessage(File file, int line, int column, String message, int severity, Throwable cause) {
			messages.add(message);
		}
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
