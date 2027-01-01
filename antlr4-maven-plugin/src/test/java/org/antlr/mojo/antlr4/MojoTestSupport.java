/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import me.sunlan.antlr4_maven_plugin.HelpMojo;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.function.ThrowingRunnable;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Shared test utilities for {@code antlr4-maven-plugin}: reflection helpers,
 * quiet {@link Log} and {@link org.sonatype.plexus.build.incremental.BuildContext}
 * stubs, file/tree helpers, and a pure-JDK child-first {@link ClassLoader}
 * loader for synthetic {@link HelpMojo} descriptors.
 */
final class MojoTestSupport {
	private MojoTestSupport() { }

	static void setField(Object target, String name, Object value) throws Exception {
		findField(target.getClass(), name).set(target, value);
	}

	static Object getField(Object target, String name) throws Exception {
		return findField(target.getClass(), name).get(target);
	}

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				Field f = cur.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			}
			catch (NoSuchFieldException ignored) { }
		}
		throw new NoSuchFieldException(name);
	}

	static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
		Method m = target.getClass().getDeclaredMethod(name, types);
		m.setAccessible(true);
		return m.invoke(target, args);
	}

	static Object invokeStatic(Class<?> cls, String name, Class<?>[] types, Object... args) throws Exception {
		Method m = cls.getDeclaredMethod(name, types);
		m.setAccessible(true);
		return m.invoke(null, args);
	}

	static Antlr4Mojo configuredMojo(File src, File lib, File out, File status,
									 File projectRoot, Log log) throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "sourceDirectory", src);
		setField(mojo, "libDirectory", lib);
		setField(mojo, "outputDirectory", out);
		setField(mojo, "statusDirectory", status);
		if (projectRoot != null) {
			MavenProject proj = new MavenProject();
			proj.setFile(new File(projectRoot, "pom.xml"));
			setField(mojo, "project", proj);
		}
		setField(mojo, "buildContext", new DefaultBuildContext());
		setField(mojo, "outputEncoding", "UTF-8");
		mojo.setLog(log);
		return mojo;
	}

	static File writeUtf8(File file, String content) throws IOException {
		File parent = file.getParentFile();
		if (parent != null && !parent.exists()) assertTrue(parent.mkdirs());
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	static String readUtf8(File file) throws IOException {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	static Properties loadProperties(File file) throws IOException {
		Properties props = new Properties();
		try (InputStream in = Files.newInputStream(file.toPath())) { props.load(in); }
		return props;
	}

	static void withFileSuffix(File file, String suffix, ThrowingRunnable action) throws Throwable {
		byte[] original = Files.readAllBytes(file.toPath());
		try {
			writeUtf8(file, new String(original, StandardCharsets.UTF_8) + suffix);
			action.run();
		}
		finally {
			Files.write(file.toPath(), original);
		}
	}

	static byte[] readResourceBytes(Class<?> anchor, String resourcePath) throws IOException {
		try (InputStream in = anchor.getResourceAsStream(resourcePath)) {
			assertNotNull("Missing resource " + resourcePath, in);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		}
	}

	static void copyTree(File source, File target) throws IOException {
		if (source.isDirectory()) {
			Files.createDirectories(target.toPath());
			File[] children = source.listFiles();
			if (children != null) for (File c : children) copyTree(c, new File(target, c.getName()));
		}
		else Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
	}

	static void deleteTree(File root) throws IOException {
		if (root == null || !root.exists()) return;
		File[] children = root.listFiles();
		if (children != null) for (File c : children) deleteTree(c);
		Files.delete(root.toPath());
	}

	static String join(List<String> lines) {
		StringBuilder sb = new StringBuilder();
		for (String line : lines) sb.append(line).append('\n');
		return sb.toString();
	}

	static boolean containsText(List<String> lines, String fragment) {
		for (String line : lines) if (line != null && line.contains(fragment)) return true;
		return false;
	}

	static boolean containsPath(List<String> paths, String slashFragment) {
		for (String path : paths) {
			if (path != null && path.replace('\\', '/').contains(slashFragment)) return true;
		}
		return false;
	}

	/** Public static subclass reloaded child-first to override {@code plugin-help.xml}. */
	public static class HelpMojoChildStub extends HelpMojo { }

	static HelpMojo instantiateHelpMojoWithResource(final String xmlContent, final boolean failIo) throws Exception {
		final String subName = HelpMojoChildStub.class.getName();
		final byte[] bytecode = readResourceBytes(MojoTestSupport.class, "/" + subName.replace('.', '/') + ".class");
		ClassLoader cl = new ClassLoader(HelpMojo.class.getClassLoader()) {
			@Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (!subName.equals(name)) return super.loadClass(name, resolve);
				Class<?> defined = findLoadedClass(name);
				if (defined == null) defined = defineClass(name, bytecode, 0, bytecode.length);
				if (resolve) resolveClass(defined);
				return defined;
			}
			@Override public InputStream getResourceAsStream(String name) {
				if (!name.endsWith("plugin-help.xml")) return super.getResourceAsStream(name);
				if (failIo) return new InputStream() {
					@Override public int read() throws IOException { throw new IOException("simulated-io"); }
				};
				return xmlContent == null ? null : new ByteArrayInputStream(xmlContent.getBytes(StandardCharsets.UTF_8));
			}
		};
		return (HelpMojo) cl.loadClass(subName).getDeclaredConstructor().newInstance();
	}

	static final class CapturingLog implements Log {
		final boolean debugEnabled, infoEnabled;
		final List<String> debugs = new ArrayList<String>(), infos = new ArrayList<String>(),
			warns = new ArrayList<String>(), errors = new ArrayList<String>();

		CapturingLog() { this(true, true); }
		CapturingLog(boolean debugEnabled, boolean infoEnabled) {
			this.debugEnabled = debugEnabled;
			this.infoEnabled = infoEnabled;
		}
		int countWarnContaining(String fragment) {
			int n = 0;
			for (String msg : warns) if (msg != null && msg.contains(fragment)) n++;
			return n;
		}
		@Override public boolean isDebugEnabled() { return debugEnabled; }
		@Override public void debug(CharSequence c) { debugs.add(String.valueOf(c)); }
		@Override public void debug(CharSequence c, Throwable e) { debugs.add(c + ": " + e); }
		@Override public void debug(Throwable e) { debugs.add(String.valueOf(e)); }
		@Override public boolean isInfoEnabled() { return infoEnabled; }
		@Override public void info(CharSequence c) { infos.add(String.valueOf(c)); }
		@Override public void info(CharSequence c, Throwable e) { infos.add(c + ": " + e); }
		@Override public void info(Throwable e) { infos.add(String.valueOf(e)); }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence c) { warns.add(String.valueOf(c)); }
		@Override public void warn(CharSequence c, Throwable e) { warns.add(c + ": " + e); }
		@Override public void warn(Throwable e) { warns.add(String.valueOf(e)); }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence c) { errors.add(String.valueOf(c)); }
		@Override public void error(CharSequence c, Throwable e) { errors.add(c + ": " + e); }
		@Override public void error(Throwable e) { errors.add(String.valueOf(e)); }
	}

	static final class RecordingBuildContext extends DefaultBuildContext {
		final List<String> messages = new ArrayList<String>();
		@Override public void addMessage(File f, int l, int c, String msg, int sev, Throwable t) { messages.add(msg); }
	}
}
