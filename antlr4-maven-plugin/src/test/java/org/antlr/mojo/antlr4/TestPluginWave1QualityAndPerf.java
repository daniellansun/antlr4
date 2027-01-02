/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.Grammar;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verification suite for Wave 1 Maven plugin performance and hygiene changes
 * ({@code CT-3}): {@link ContentPreservingOutputWriter#append(CharSequence)}
 * fast paths, leak-free stream closing on writer construction failure, and
 * {@link Files#createDirectories} error propagation.
 */
public class TestPluginWave1QualityAndPerf {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testContentPreservingWriterAppendCharSequenceAndSubrangeAndBounds() throws Exception {
		File target = new File(tmp.getRoot(), "Out.java");
		DefaultBuildContext ctx = new DefaultBuildContext();

		// 1. Initial write using append(CharSequence) & append(CharSequence, int, int)
		//    including singleWrite -> buffer transition, partial-String append, and StringBuilder/CharBuffer
		try (Writer w = ContentPreservingOutputWriter.open(target, "UTF-8", ctx, null, null, 65536)) {
			w.append("class Out {"); // full String -> singleWrite fast path
			w.append(" ", 0, 1); // full String with singleWrite != null -> promotes to buffer
			w.append("XXnull", 2, 6); // partial String (start != 0)
			w.append((CharSequence) null, 1, 3); // -> "ul"
			w.append(new StringBuilder(" // sb"), 0, 6);
			w.append(CharBuffer.wrap("XX_cb_YY"), 2, 6);
			w.append("ignored", 3, 3); // empty range no-op
			w.append(" }");
		}
		String expected = "class Out { nullul // sb_cb_ }";
		assertEquals(expected, new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));
		assertTrue(target.setLastModified(target.lastModified() - 5000L));
		long mtime = target.lastModified();

		// 1b. Single-write String append alone (singleWrite stays unpromoted through close)
		File singleTarget = new File(tmp.getRoot(), "Single.java");
		try (Writer w = ContentPreservingOutputWriter.open(singleTarget, "UTF-8", ctx, null, null, 1024)) {
			w.append("single-only");
		}
		assertEquals("single-only", new String(Files.readAllBytes(singleTarget.toPath()), StandardCharsets.UTF_8));
		try (Writer w = ContentPreservingOutputWriter.open(singleTarget, "UTF-8", ctx, null, null, 1024)) {
			w.append((CharSequence) null);
		}
		assertEquals("null", new String(Files.readAllBytes(singleTarget.toPath()), StandardCharsets.UTF_8));

		// 2. Identical rewrite via append(CharSequence) skips disk write and preserves mtime
		try (Writer w = ContentPreservingOutputWriter.open(target, "UTF-8", ctx, null, null, 65536)) {
			w.append(CharBuffer.wrap(expected));
		}
		assertEquals("unchanged file mtime must be preserved", mtime, target.lastModified());

		// 2b. Identical rewrite via StringBuilder directly (DirectJavaCodeEmitter w.append(content) path)
		try (Writer w = ContentPreservingOutputWriter.open(target, "UTF-8", ctx, null, null, 65536)) {
			w.append(new StringBuilder(expected));
		}
		assertEquals("unchanged file mtime must be preserved for StringBuilder", mtime, target.lastModified());

		// 3. Non-ASCII rewrite via append(CharSequence) updates bytes cleanly
		String unicode = "class Out { // \u00e9\u4e2d }";
		try (Writer w = ContentPreservingOutputWriter.open(target, "UTF-8", ctx, null, null, 65536)) {
			w.append(new StringBuilder(unicode));
		}
		assertArrayEquals(unicode.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));

		// 4. Bounds checks and closed-writer error on append(...)
		Writer w = ContentPreservingOutputWriter.open(target, "UTF-8", ctx, null, null, 1024);
		assertThrowsIobe(() -> w.append("abc", -1, 1));
		assertThrowsIobe(() -> w.append("abc", 2, 1));
		assertThrowsIobe(() -> w.append("abc", 0, 4));
		w.close();
		try {
			w.append("x");
			fail("expected IOException on closed writer");
		}
		catch (IOException expectedIo) {
			assertTrue(expectedIo.getMessage().contains("closed"));
		}
	}

	@Test
	public void testCustomToolClosesOutputStreamOnWriterSetupFailure() throws Exception {
		File srcDir = tmp.newFolder("src");
		File libDir = tmp.newFolder("lib");
		File outDir = tmp.newFolder("out");
		File statusDir = tmp.newFolder("status");

		final AtomicBoolean streamClosed = new AtomicBoolean(false);
		BuildContext trackingCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) {
				return new ByteArrayOutputStream() {
					@Override
					public void close() throws IOException {
						streamClosed.set(true);
						super.close();
					}
				};
			}
		};

		Antlr4Mojo mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), trackingCtx, false, "NO-SUCH-ENCODING-XYZ");
		GrammarDependencies deps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(),
			new File(statusDir, "deps.properties"), "fp", new QuietLog());
		Tool customTool = newCustomTool(mojo, new String[0], deps, trackingCtx, srcDir);
		Grammar g = new Grammar("grammar Dummy; s : 'a' ;");
		g.fileName = new File(srcDir, "Dummy.g4").getAbsolutePath();

		try {
			customTool.getOutputFileWriter(g, "DummyParser.java");
			fail("expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertNotNull(expected);
		}
		assertTrue("underlying OutputStream must be closed when OutputStreamWriter construction fails",
			streamClosed.get());

		// Also verify preserveUnchangedOutputs sizing for both .java (64 KiB) and non-.java (.tokens) outputs
		Antlr4Mojo preserveMojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), new DefaultBuildContext(), true, "UTF-8");
		Tool preserveTool = newCustomTool(preserveMojo, new String[] { "-o", outDir.getAbsolutePath() }, deps, new DefaultBuildContext(), srcDir);
		try (Writer wJava = preserveTool.getOutputFileWriter(g, "DummyParser.java");
			 Writer wTok = preserveTool.getOutputFileWriter(g, "Dummy.tokens")) {
			wJava.write("class DummyParser {}");
			wTok.write("A=1\n");
		}
		assertTrue(new File(outDir, "DummyParser.java").isFile());
		assertTrue(new File(outDir, "Dummy.tokens").isFile());
	}

	@Test
	public void testCreateDirectoriesFailurePropagatesInMojoAndGrammarDependencies() throws Exception {
		File srcDir = tmp.newFolder("src2");
		File libDir = tmp.newFolder("lib2");
		File blockingFile = tmp.newFile("not_a_dir");
		File statusDir = tmp.newFolder("status2");

		// 1. Antlr4Mojo fails cleanly when outputDirectory cannot be created (parent is a regular file)
		Files.write(new File(srcDir, "G.g4").toPath(), "grammar G; s : 'a' ;\n".getBytes(StandardCharsets.UTF_8));
		File impossibleOut = new File(blockingFile, "out_sub");
		Antlr4Mojo mojo = configuredMojo(srcDir, libDir, impossibleOut, statusDir, tmp.getRoot(), new DefaultBuildContext(), true, "UTF-8");
		try {
			mojo.execute();
			fail("expected MojoExecutionException when outputDirectory parent is a regular file");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Failed to create output directory"));
		}

		// 1b. Antlr4Mojo fails cleanly when statusDirectory cannot be created (parent is a regular file)
		File validOut = tmp.newFolder("out_valid");
		File impossibleStatusDir = new File(blockingFile, "status_sub");
		Antlr4Mojo mojoBadStatus = configuredMojo(srcDir, libDir, validOut, impossibleStatusDir, tmp.getRoot(), new DefaultBuildContext(), true, "UTF-8");
		try {
			mojoBadStatus.execute();
			fail("expected MojoExecutionException when statusDirectory parent is a regular file");
		}
		catch (MojoExecutionException expected) {
			assertTrue(expected.getMessage().contains("Failed to create status directory"));
		}

		// 2a. GrammarDependencies.save propagates Files.createDirectories failure when a missing
		//     parent directory lies beneath a regular file (requires a non-empty record so save()
		//     enters persistence instead of returning early via Files.deleteIfExists, which returns
		//     false on Windows ERROR_PATH_NOT_FOUND while throwing ENOTDIR on POSIX).
		File impossibleNestedStatus = new File(new File(blockingFile, "nested_status"), "deps.properties");
		GrammarDependencies nestedDeps = new GrammarDependencies(
			srcDir, libDir, tmp.newFolder("out2"), Collections.<String>emptyList(),
			impossibleNestedStatus, "fp", new QuietLog());
		nestedDeps.getGrammarRecords().put("G.g4", new GrammarDependencies.GrammarRecord("deadbeef"));
		try {
			nestedDeps.save();
			fail("expected IOException when status file parent directory cannot be created beneath a regular file");
		}
		catch (IOException expected) {
			assertFalse(impossibleNestedStatus.getParentFile().exists());
			assertFalse(impossibleNestedStatus.exists());
		}

		// 2b. GrammarDependencies.save also propagates IOException when statusFile's direct parent is a regular file
		File impossibleDirectStatus = new File(blockingFile, "deps.properties");
		GrammarDependencies directDeps = new GrammarDependencies(
			srcDir, libDir, tmp.newFolder("out3"), Collections.<String>emptyList(),
			impossibleDirectStatus, "fp", new QuietLog());
		directDeps.getGrammarRecords().put("G.g4", new GrammarDependencies.GrammarRecord("deadbeef"));
		try {
			directDeps.save();
			fail("expected IOException when status file direct parent is a regular file");
		}
		catch (IOException expected) {
			assertFalse(impossibleDirectStatus.exists());
		}
	}

	private static void assertThrowsIobe(IoAction action) {
		try {
			action.run();
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private interface IoAction {
		void run() throws IOException;
	}

	private static Antlr4Mojo configuredMojo(File srcDir, File libDir, File outDir, File statusDir,
											 File baseDir, BuildContext ctx,
											 boolean preserveUnchanged, String outputEncoding) throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "sourceDirectory", srcDir);
		setField(mojo, "libDirectory", libDir);
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "statusDirectory", statusDir);
		setField(mojo, "buildContext", ctx);
		setField(mojo, "preserveUnchangedOutputs", preserveUnchanged);
		setField(mojo, "inputEncoding", "UTF-8");
		setField(mojo, "outputEncoding", outputEncoding);
		MavenProject project = new MavenProject();
		project.setFile(new File(baseDir, "pom.xml"));
		setField(mojo, "project", project);
		mojo.setLog(new QuietLog());
		return mojo;
	}

	private static Tool newCustomTool(Antlr4Mojo mojo, String[] args, GrammarDependencies deps,
									  BuildContext ctx, File srcDir) throws Exception {
		Class<?> ctClass = Class.forName(Antlr4Mojo.class.getName() + "$CustomTool");
		Constructor<?> ctor = ctClass.getDeclaredConstructor(
			Antlr4Mojo.class, String[].class, GrammarDependencies.class, BuildContext.class, File.class);
		ctor.setAccessible(true);
		return (Tool) ctor.newInstance(mojo, args, deps, ctx, srcDir);
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Class<?> c = target.getClass();
		while (c != null) {
			try {
				Field f = c.getDeclaredField(name);
				f.setAccessible(true);
				f.set(target, value);
				return;
			}
			catch (NoSuchFieldException ex) {
				c = c.getSuperclass();
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static final class QuietLog implements Log {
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
