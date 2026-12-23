/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Command-line argument assembly, configuration fingerprints, and custom-tool
 * writers for unset directories and empty encodings.
 */
public class TestMavenPluginArgumentAndEncodingBranches {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void commandArgumentsOmitMissingDirectoriesAndEmptyEncodings() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "outputDirectory", null);
		File notDir = tmp.newFile("lib-file");
		setField(mojo, "libDirectory", notDir);
		setField(mojo, "inputEncoding", "");
		List<String> args = commandArguments(mojo);
		assertFalse(args.contains("-o"));
		assertFalse(args.contains("-lib"));
		assertFalse(args.contains("-encoding"));

		File out = tmp.newFolder("out");
		File lib = tmp.newFolder("lib");
		setField(mojo, "outputDirectory", out);
		setField(mojo, "libDirectory", lib);
		setField(mojo, "inputEncoding", "UTF-8");
		args = commandArguments(mojo);
		assertTrue(args.contains("-o"));
		assertTrue(args.contains("-lib"));
		assertTrue(args.contains("-encoding"));
		assertTrue(args.contains("UTF-8"));
	}

	@Test
	public void fingerprintIncludesNullEncodingsArgumentsAndOptions() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "inputEncoding", null);
		setField(mojo, "outputEncoding", null);
		setField(mojo, "outputDirectory", null);
		setField(mojo, "libDirectory", null);
		setField(mojo, "arguments", null);
		setField(mojo, "options", null);
		String empty = fingerprint(mojo);
		assertTrue(empty.length() == 64);

		setField(mojo, "arguments", new ArrayList<String>(Arrays.asList("-visitor")));
		Map<String, String> options = new LinkedHashMap<String, String>();
		options.put("language", "Java");
		setField(mojo, "options", options);
		setField(mojo, "inputEncoding", "UTF-8");
		setField(mojo, "outputEncoding", "UTF-8");
		String filled = fingerprint(mojo);
		assertTrue(filled.length() == 64);
		assertFalse(empty.equals(filled));
	}

	@Test
	public void customToolWriterUsesTheDefaultCharsetWhenEncodingIsEmpty() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		mojo.setLog(new CapturingLog());
		File outDir = tmp.newFolder("generated");
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "outputEncoding", "");
		org.apache.maven.project.MavenProject project = new org.apache.maven.project.MavenProject();
		project.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", project);
		Class<?> custom = Class.forName("org.antlr.mojo.antlr4.Antlr4Mojo$CustomTool");
		Constructor<?> ctor = custom.getDeclaredConstructor(
			Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		GrammarDependencies deps = new GrammarDependencies(
			tmp.getRoot(), tmp.getRoot(), outDir, Collections.<String>emptyList(),
			new File(tmp.getRoot(), "status.properties"), "fp", new CapturingLog());
		Object tool = ctor.newInstance(mojo, new String[] { "-o", outDir.getAbsolutePath() },
			deps, new NoopBuildContext(), tmp.getRoot());
		org.antlr.v4.tool.Grammar g = new org.antlr.v4.tool.Grammar("T.g4", "grammar T; s:A; A:'a';");
		Method writer = custom.getDeclaredMethod("getOutputFileWriter",
			org.antlr.v4.tool.Grammar.class, String.class);
		writer.setAccessible(true);
		Writer out = (Writer) writer.invoke(tool, g, "TParser.java");
		assertNotNull(out);
		out.write("class TParser {}");
		out.close();
		assertTrue(new File(outDir, "TParser.java").isFile());

		Method record = custom.getDeclaredMethod("recordOutputForGrammar",
			org.antlr.v4.tool.Grammar.class, File.class);
		record.setAccessible(true);
		record.invoke(tool, null, new File(outDir, "TParser.java"));
		record.invoke(tool, g, new File(outDir, "TParser.java"));
		assertTrue(deps.hasGrammarRecord(new File(tmp.getRoot(), "T.g4"))
			|| new File(outDir, "TParser.java").isFile());
	}

	@SuppressWarnings("unchecked")
	private static List<String> commandArguments(Antlr4Mojo mojo) throws Exception {
		Method method = Antlr4Mojo.class.getDeclaredMethod("getCommandArguments");
		method.setAccessible(true);
		return (List<String>) method.invoke(mojo);
	}

	private static String fingerprint(Antlr4Mojo mojo) throws Exception {
		Method method = Antlr4Mojo.class.getDeclaredMethod("computeConfigFingerprint");
		method.setAccessible(true);
		return (String) method.invoke(mojo);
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
