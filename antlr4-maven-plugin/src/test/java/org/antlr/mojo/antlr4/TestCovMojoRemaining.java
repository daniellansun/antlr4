/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.junit.Test;
import org.sonatype.plexus.build.incremental.BuildContext;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for remaining edge branches in
 * {@link ContentPreservingOutputWriter}, {@link StaleOutputPruner}, and
 * {@link GrammarDependencies}.
 */
public class TestCovMojoRemaining {

	private static final class QuietLog extends SystemStreamLog {
		final List<String> debugs = new ArrayList<String>();
		final List<String> warns = new ArrayList<String>();
		boolean debugEnabled;

		QuietLog(boolean debugEnabled) {
			this.debugEnabled = debugEnabled;
		}

		@Override
		public boolean isDebugEnabled() {
			return debugEnabled;
		}

		@Override
		public void debug(CharSequence content) {
			debugs.add(String.valueOf(content));
		}

		@Override
		public void info(CharSequence content) {
		}

		@Override
		public void warn(CharSequence content) {
			warns.add(String.valueOf(content));
		}

		@Override
		public void error(CharSequence content) {
		}
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		List<Path> paths = new ArrayList<Path>();
		java.util.stream.Stream<Path> walk = Files.walk(root);
		try {
			for (Path p : (Iterable<Path>) walk::iterator) {
				paths.add(p);
			}
		}
		finally {
			walk.close();
		}
		Collections.reverse(paths);
		for (Path p : paths) {
			p.toFile().setWritable(true);
			Files.deleteIfExists(p);
		}
	}

	@Test
	public void testContentPreservingWriterFlushDrainEncoderMismatchAndClosedGuards() throws Exception {
		Path tmpDir = Files.createTempDirectory("mojo-cpow-rem");
		try {
			final AtomicInteger opens = new AtomicInteger();
			BuildContext ctx = new DefaultBuildContext() {
				@Override
				public OutputStream newFileOutputStream(File file) throws IOException {
					opens.incrementAndGet();
					return new FileOutputStream(file);
				}
			};

			// 1) Stateful charset ISO-2022-JP: encoder.flush(outBuf) emits ESC ( B shift-out bytes,
			// exercising BOTH streamEncodedViaEncoder flush loop AND isIdenticalViaEncoder flush loop!
			Charset iso2022jp = Charset.forName("ISO-2022-JP");
			File jpFile = tmpDir.resolve("jp.txt").toFile();
			String jpText = "\u4E2D\u6587\u65E5\u672C\u8A9E";
			byte[] expectedJp = jpText.getBytes(iso2022jp);

			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					jpFile, iso2022jp, ctx, null, null, 64)) {
				w.write(jpText);
			}
			assertEquals(1, opens.get());
			assertArrayEquals(expectedJp, Files.readAllBytes(jpFile.toPath()));

			// Re-writing identical ISO-2022-JP content preserves file via isIdenticalViaEncoder (including flush!)
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					jpFile, iso2022jp, ctx, null, null, 64)) {
				w.write(jpText);
			}
			assertEquals("Identical ISO-2022-JP write should be skipped", 0, opens.get());

			// Truncate last 2 bytes (inside the flush ESC ( B sequence) -> isIdenticalViaEncoder flush mismatch -> rewrite!
			Files.write(jpFile.toPath(), Arrays.copyOf(expectedJp, expectedJp.length - 2));
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					jpFile, iso2022jp, ctx, null, null, 64)) {
				w.write(jpText);
			}
			assertEquals("Truncated ISO-2022-JP file must be rewritten", 1, opens.get());
			assertArrayEquals(expectedJp, Files.readAllBytes(jpFile.toPath()));

			// Corrupt last byte (inside the flush ESC ( B sequence, same length) -> flush byte mismatch -> rewrite!
			byte[] badFlush = Arrays.copyOf(expectedJp, expectedJp.length);
			badFlush[badFlush.length - 1] ^= 0x01;
			Files.write(jpFile.toPath(), badFlush);
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					jpFile, iso2022jp, ctx, null, null, 64)) {
				w.write(jpText);
			}
			assertEquals("Corrupted flush byte must trigger rewrite", 1, opens.get());
			assertArrayEquals(expectedJp, Files.readAllBytes(jpFile.toPath()));

			// Append 1 extra byte to file -> matchedBytes < fileSize -> rewrite!
			byte[] longer = Arrays.copyOf(expectedJp, expectedJp.length + 1);
			longer[longer.length - 1] = '!';
			Files.write(jpFile.toPath(), longer);
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					jpFile, iso2022jp, ctx, null, null, 64)) {
				w.write(jpText);
			}
			assertEquals("Longer ISO-2022-JP file must be rewritten", 1, opens.get());
			assertArrayEquals(expectedJp, Files.readAllBytes(jpFile.toPath()));

			// Large multi-byte UTF-8 (>COMPARE_CHUNK_BYTES=8192 bytes) to exercise overflow loops
			File utf8File = tmpDir.resolve("big_utf8.txt").toFile();
			StringBuilder big = new StringBuilder(6000);
			for (int i = 0; i < 4000; i++) {
				big.append('\u4E2D'); // 3 bytes each -> 12,000 bytes > 8,192
			}
			String bigStr = big.toString();
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					utf8File, StandardCharsets.UTF_8, ctx, null, null, 64)) {
				w.write(bigStr);
			}
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					utf8File, StandardCharsets.UTF_8, ctx, null, null, 64)) {
				w.write(bigStr);
			}
			assertEquals(0, opens.get());
			byte[] mutated = Files.readAllBytes(utf8File.toPath());
			mutated[mutated.length / 2] ^= 0x01;
			Files.write(utf8File.toPath(), mutated);
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					utf8File, StandardCharsets.UTF_8, ctx, null, null, 64)) {
				w.write(bigStr);
			}
			assertEquals(1, opens.get());

			// 2) requireArg null check & ensureOpen after close()
			File guardFile = tmpDir.resolve("guard.txt").toFile();
			ContentPreservingOutputWriter wNull = new ContentPreservingOutputWriter(
				guardFile, StandardCharsets.UTF_8, ctx, null, null, 64);
			try {
				wNull.write((String) null, 0, 0);
				fail("Expected NullPointerException");
			}
			catch (NullPointerException expected) {
				// expected
			}
			finally {
				wNull.close();
			}
			assertFalse("Failed writer must not commit file", guardFile.exists());

			ContentPreservingOutputWriter wClosed = new ContentPreservingOutputWriter(
				guardFile, StandardCharsets.UTF_8, ctx, null, null, 64);
			wClosed.write("ok");
			wClosed.close();
			try {
				wClosed.write("after close");
				fail("Expected IOException on closed writer");
			}
			catch (IOException expected) {
				assertTrue(expected.getMessage().contains("closed"));
			}
		}
		finally {
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testStaleOutputPrunerAndGrammarDependenciesEdgeBranches() throws Exception {
		// StaleOutputPruner.statusFileName edge cases
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(null));
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(null, "")));
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(null, "default")));
		assertEquals("dependencies-my_exec-1.properties",
			StaleOutputPruner.statusFileName(new MojoExecution(null, "my_exec-1")));
		String hPrefix = StaleOutputPruner.statusFileName(new MojoExecution(null, "h-reserved"));
		assertTrue(hPrefix.startsWith("dependencies-h-") && hPrefix.endsWith(".properties"));
		String upper = StaleOutputPruner.statusFileName(new MojoExecution(null, "UpperCase"));
		assertTrue(upper.startsWith("dependencies-h-") && upper.endsWith(".properties"));

		Path tmpDir = Files.createTempDirectory("mojo-prune-rem");
		Path lockedSubDir = null;
		try {
			File srcDir = tmpDir.resolve("src").toFile();
			File libDir = tmpDir.resolve("lib").toFile();
			File outDir = tmpDir.resolve("out").toFile();
			File statusFile = tmpDir.resolve("status/dependencies.properties").toFile();
			assertTrue(srcDir.mkdirs() && libDir.mkdirs() && outDir.mkdirs() && statusFile.getParentFile().mkdirs());

			QuietLog log = new QuietLog(true);

			// Exercise GrammarDependencies.analyze with libDirectory .g4 AND .tokens resolution + stripPath
			File gA = new File(srcDir, "A.g4");
			File gB = new File(srcDir, "B.g4");
			File libLex = new File(libDir, "LibLex.g4");
			File tokOnly = new File(libDir, "TokOnly.tokens");
			Files.write(gA.toPath(),
				"parser grammar A;\noptions { tokenVocab = 'sub/LibLex'; }\nr : ID ;\n".getBytes(StandardCharsets.UTF_8));
			Files.write(gB.toPath(),
				"parser grammar B;\noptions { tokenVocab = TokOnly; }\nr : ID ;\n".getBytes(StandardCharsets.UTF_8));
			Files.write(libLex.toPath(), "lexer grammar LibLex;\nID : [a-z]+ ;\n".getBytes(StandardCharsets.UTF_8));
			Files.write(tokOnly.toPath(), "ID=1\n".getBytes(StandardCharsets.UTF_8));

			GrammarDependencies deps = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg-1", log);
			org.antlr.v4.Tool antlrTool = new org.antlr.v4.Tool();
			antlrTool.removeListeners();
			Set<File> grammars = new LinkedHashSet<File>(Arrays.asList(gA, gB));
			deps.analyze(grammars, Collections.singleton(libLex), antlrTool);
			deps.recordGeneratedOutput(gA, new File(outDir, "A.java"));
			deps.save();

			// Exercise resolveWithinBase invalid path (NUL char -> InvalidPathException)
			try {
				GrammarDependencies.resolveWithinBase(outDir, "bad\u0000name.java", "out:bad");
				fail("Expected IllegalArgumentException for NUL path");
			}
			catch (IllegalArgumentException expected) {
				// expected
			}

			// Reload deps so isSameOutputDirectory() && isSameSourceDirectory() == true
			GrammarDependencies loaded = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg-1", log);

			// Create a non-regular file (directory) and an escaping ref + a deletable stale file
			File dirEntry = new File(outDir, "subDirAsFile");
			assertTrue(dirEntry.mkdirs());
			File regularStale = new File(outDir, "OldGen.java");
			Files.write(regularStale.toPath(), "class OldGen {}".getBytes(StandardCharsets.UTF_8));

			Set<String> prior = new LinkedHashSet<String>();
			prior.add("out:../escape.java");
			prior.add("out:subDirAsFile");
			prior.add("out:OldGen.java");
			prior.add("out:missingFile.java");
			prior.add("nonout:ignore.java");
			List<File> pruned = StaleOutputPruner.pruneStaleOutputs(loaded, gA, prior);
			assertEquals(1, pruned.size());
			assertFalse(regularStale.exists());

			// Exercise failed-delete retry retention when parent subdir is non-writable (non-root POSIX)
			lockedSubDir = outDir.toPath().resolve("locked");
			Files.createDirectories(lockedSubDir);
			Path lockedFile = lockedSubDir.resolve("Stubborn.java");
			Path lockedFile2 = lockedSubDir.resolve("Stubborn2.java");
			Files.write(lockedFile, "class Stubborn {}".getBytes(StandardCharsets.UTF_8));
			Files.write(lockedFile2, "class Stubborn2 {}".getBytes(StandardCharsets.UTF_8));
			if (lockedSubDir.toFile().setWritable(false) && !Files.isWritable(lockedSubDir)) {
				Set<String> lockedRef = Collections.singleton("out:locked/Stubborn.java");
				List<File> none = StaleOutputPruner.pruneStaleOutputs(loaded, gA, lockedRef);
				assertTrue(none.isEmpty());
				assertTrue(loaded.getGrammarRecords().get("A.g4").expectedOutputs.contains("out:locked/Stubborn.java"));

				Set<String> lockedRef2 = Collections.singleton("out:locked/Stubborn2.java");
				Map<String, StaleOutputPruner.DeletedGrammarSnapshot> snaps =
					new LinkedHashMap<String, StaleOutputPruner.DeletedGrammarSnapshot>();
				snaps.put("DeletedEmptySha.g4", new StaleOutputPruner.DeletedGrammarSnapshot("", lockedRef2));
				snaps.put("DeletedWithSha.g4", new StaleOutputPruner.DeletedGrammarSnapshot("abc123", lockedRef2));
				StaleOutputPruner.PruneResult pr = StaleOutputPruner.pruneDeletedGrammars(loaded, snaps, false);
				assertTrue(pr.stateDirty);
				assertTrue(pr.deletedFiles.isEmpty());
				assertNotNull(loaded.getGrammarRecords().get("DeletedEmptySha.g4"));
				assertNotNull(loaded.getGrammarRecords().get("DeletedWithSha.g4"));

				lockedSubDir.toFile().setWritable(true);
			}

			// pruneDeletedGrammars when outputDir does not exist -> skips disk delete cleanly
			File missingOut = tmpDir.resolve("does-not-exist-out").toFile();
			GrammarDependencies depsMissingOut = new GrammarDependencies(
				srcDir, libDir, missingOut, Collections.<String>emptyList(), statusFile, "cfg-1", log);
			Map<String, StaleOutputPruner.DeletedGrammarSnapshot> missSnap =
				Collections.singletonMap("Gone.g4",
					new StaleOutputPruner.DeletedGrammarSnapshot("sha", Collections.singleton("out:Gone.java")));
			StaleOutputPruner.PruneResult missRes =
				StaleOutputPruner.pruneDeletedGrammars(depsMissingOut, missSnap, true);
			assertTrue(missRes.deletedFiles.isEmpty());
		}
		finally {
			if (lockedSubDir != null) {
				lockedSubDir.toFile().setWritable(true);
			}
			deleteTree(tmpDir);
		}
	}
}
