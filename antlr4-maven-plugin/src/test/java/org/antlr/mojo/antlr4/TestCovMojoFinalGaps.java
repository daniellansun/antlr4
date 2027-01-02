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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Branch-completion coverage tests for final reachable gaps in
 * {@link ContentPreservingOutputWriter}, {@link StaleOutputPruner}, and
 * {@link GrammarDependencies}.
 */
public class TestCovMojoFinalGaps {

	private static final class SilentLog extends SystemStreamLog {
		@Override public boolean isDebugEnabled() { return false; }
		@Override public void debug(CharSequence content) { }
		@Override public void info(CharSequence content) { }
		@Override public void warn(CharSequence content) { }
		@Override public void error(CharSequence content) { }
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
			Files.deleteIfExists(p);
		}
	}

	@Test
	public void testContentPreservingWriterWriteSubrangesEmptyAndDirectoryFallback() throws Exception {
		Path tmpDir = Files.createTempDirectory("mojo-cpow-fin");
		try {
			final AtomicInteger opens = new AtomicInteger();
			BuildContext ctx = new DefaultBuildContext() {
				@Override
				public OutputStream newFileOutputStream(File file) throws IOException {
					opens.incrementAndGet();
					return new FileOutputStream(file);
				}
			};

			// 1) All branches of write(String, off, len), write(char[], off, len), write(int), flush(), double close()
			File f1 = tmpDir.resolve("sub.txt").toFile();
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					f1, StandardCharsets.UTF_8, ctx, null, null, 8)) {
				w.write(""); // empty string no-op
				w.write("abcdef", 1, 2); // off != 0 -> buffer path
				w.write("abcdef", 0, 2); // off == 0, len != length
				w.write("xy", 0, 2); // buffer already non-null
				w.write('!');
				w.write("z".toCharArray(), 0, 0); // len == 0
				w.write("z".toCharArray(), 0, 1);
				w.flush();
			}
			assertEquals("bcabxy!z", new String(Files.readAllBytes(f1.toPath()), StandardCharsets.UTF_8));

			// singleWrite != null followed by write(String, 0, len)
			File f2 = tmpDir.resolve("single_then_sub.txt").toFile();
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					f2, StandardCharsets.UTF_8, ctx, null, null, 4)) {
				w.write("first", 0, 5); // singleWrite fast path
				w.write("second", 0, 6); // promotes singleWrite -> buffer
			}
			assertEquals("firstsecond", new String(Files.readAllBytes(f2.toPath()), StandardCharsets.UTF_8));

			// Empty content (contentLen == 0) vs empty file (match -> skip!) vs non-empty file (mismatch -> rewrite!)
			File emptyFile = tmpDir.resolve("empty.txt").toFile();
			Files.write(emptyFile.toPath(), new byte[0]);
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					emptyFile, StandardCharsets.UTF_8, ctx, null, null, 16)) {
				w.flush();
			}
			assertEquals("Empty content matching empty file must skip rewrite", 0, opens.get());

			Files.write(emptyFile.toPath(), "nonempty".getBytes(StandardCharsets.UTF_8));
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					emptyFile, StandardCharsets.UTF_8, ctx, null, null, 16)) {
				w.flush();
			}
			assertEquals("Empty content replacing non-empty file must rewrite", 1, opens.get());
			assertEquals(0L, Files.size(emptyFile.toPath()));

			// Bounds-check failure paths on write(char[],...) and write(String,...) -> failed=true skips commit
			File oobFile = tmpDir.resolve("oob.txt").toFile();
			ContentPreservingOutputWriter wOob1 = new ContentPreservingOutputWriter(
				oobFile, StandardCharsets.UTF_8, ctx, null, null, 16);
			try {
				wOob1.write("ab".toCharArray(), -1, 1);
				fail("Expected IndexOutOfBoundsException");
			}
			catch (IndexOutOfBoundsException expected) {
				// expected
			}
			finally {
				wOob1.close();
				wOob1.close(); // second close is no-op
			}
			assertFalse(oobFile.exists());

			ContentPreservingOutputWriter wOob2 = new ContentPreservingOutputWriter(
				oobFile, StandardCharsets.UTF_8, ctx, null, null, 16);
			try {
				wOob2.write("ab", 0, 5);
				fail("Expected IndexOutOfBoundsException");
			}
			catch (IndexOutOfBoundsException expected) {
				// expected
			}
			finally {
				wOob2.close();
			}
			assertFalse(oobFile.exists());

			// Unpaired high surrogate in UTF-8 (CodingErrorAction.REPLACE) + >16 KiB multi-chunk ASCII/non-ASCII mix
			File mixFile = tmpDir.resolve("mix.txt").toFile();
			StringBuilder mix = new StringBuilder(17000);
			for (int i = 0; i < 8300; i++) {
				mix.append('a');
			}
			mix.append('\uD800'); // lone high surrogate -> replaced with '?'
			for (int i = 0; i < 8300; i++) {
				mix.append('b');
			}
			String mixStr = mix.toString();
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					mixFile, StandardCharsets.UTF_8, ctx, null, null, 16)) {
				w.write(mixStr);
			}
			opens.set(0);
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					mixFile, StandardCharsets.UTF_8, ctx, null, null, 16)) {
				w.write(mixStr);
			}
			assertEquals("Identical >16 KiB mixed ASCII+surrogate rewrite should be skipped", 0, opens.get());
		}
		finally {
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testStaleOutputPrunerAndGrammarDependenciesRemainingBranches() throws Exception {
		// MojoExecution with null executionId
		assertEquals("dependencies.properties",
			StaleOutputPruner.statusFileName(new MojoExecution(null, (String) null)));

		Path tmpDir = Files.createTempDirectory("mojo-dep-fin");
		try {
			File srcDir = tmpDir.resolve("src").toFile();
			File libDir = tmpDir.resolve("lib").toFile();
			File outDir = tmpDir.resolve("out").toFile();
			File statusFile = tmpDir.resolve("status/dependencies.properties").toFile();
			assertTrue(srcDir.mkdirs() && libDir.mkdirs() && outDir.mkdirs() && statusFile.getParentFile().mkdirs());
			SilentLog log = new SilentLog();

			// 1) Import edges + cyclic dependency graph exploration + unknown node exploration
			File subG = new File(libDir, "Sub.g4");
			File mainG = new File(srcDir, "Main.g4");
			Files.write(subG.toPath(), "grammar Sub; s : 'x' ;\n".getBytes(StandardCharsets.UTF_8));
			Files.write(mainG.toPath(), "grammar Main; import Sub; r : s ;\n".getBytes(StandardCharsets.UTF_8));

			GrammarDependencies deps = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg-f", log);
			assertTrue(StaleOutputPruner.snapshotDeletedGrammars(deps, null).isEmpty());
			org.antlr.v4.Tool tool = new org.antlr.v4.Tool();
			tool.removeListeners();
			deps.analyze(Collections.singleton(mainG), Collections.singleton(subG), tool);
			deps.addDependencyEdgeForTest("CycleA.g4", "CycleB.g4");
			deps.addDependencyEdgeForTest("CycleB.g4", "CycleA.g4");
			Collection<String> cyc = deps.findUsages("CycleA.g4");
			assertTrue(cyc.contains("CycleB.g4"));
			assertTrue(deps.findUsages("NeverAdded.g4").isEmpty());

			// 2) StaleOutputPruner null / empty / partial-usage / allowDiskDelete=false branches
			assertTrue(StaleOutputPruner.pruneStaleOutputs(deps, mainG, null).isEmpty());
			assertTrue(StaleOutputPruner.pruneStaleOutputs(deps, mainG, Collections.<String>emptySet()).isEmpty());
			assertFalse(StaleOutputPruner.pruneDeletedGrammars(deps, null, false).stateDirty);
			assertFalse(StaleOutputPruner.pruneDeletedGrammars(deps,
				Collections.<String, StaleOutputPruner.DeletedGrammarSnapshot>emptyMap(), false).stateDirty);

			// Seed record with null value and activeGrammarFiles==null while allowDiskDelete==false
			deps.getGrammarRecords().put("NullRec.g4", null);
			GrammarDependencies.GrammarRecord r1 = new GrammarDependencies.GrammarRecord("sha1");
			r1.expectedOutputs.add("out:Keep.java");
			r1.expectedOutputs.add("abs:/tmp/ignore.java");
			deps.getGrammarRecords().put("Gone1.g4", r1);
			// DependencyRecord with 2 usages so removing 1 keeps it non-empty (doesn't remove entry!)
			File dep1 = new File(libDir, "SharedDep.g4");
			deps.getDependencyRecords().put(dep1, new GrammarDependencies.DependencyRecord(
				"sha-d", new ArrayList<String>(Arrays.asList("Gone1.g4", "Survivor.g4"))));

			Map<String, StaleOutputPruner.DeletedGrammarSnapshot> snaps =
				StaleOutputPruner.snapshotDeletedGrammars(deps, null);
			assertEquals(3, snaps.size());
			assertTrue(snaps.get("Gone1.g4").outRefs.isEmpty()); // allowDiskDelete was false

			StaleOutputPruner.PruneResult pr = StaleOutputPruner.pruneDeletedGrammars(deps, snaps, false);
			assertTrue(pr.stateDirty);
			assertTrue("Shared dependency with surviving usage must remain",
				deps.getDependencyRecords().containsKey(dep1));
			assertEquals(1, deps.getDependencyRecords().get(dep1).usages.size());

			// Null outputDirectory guard in resolveOutputDirRealPath (via both pruneDeletedGrammars & pruneStaleOutputs L307-308!)
			GrammarDependencies nullOutDeps = new GrammarDependencies(
				srcDir, libDir, null, Collections.<String>emptyList(), statusFile, "cfg-f", log);
			Map<String, StaleOutputPruner.DeletedGrammarSnapshot> nonOutSnap =
				Collections.singletonMap("X.g4",
					new StaleOutputPruner.DeletedGrammarSnapshot("sha",
						new LinkedHashSet<String>(Arrays.asList("abs:/ignore", "out:X.java"))));
			assertFalse(StaleOutputPruner.pruneDeletedGrammars(nullOutDeps, nonOutSnap, true).stateDirty);
			assertTrue(StaleOutputPruner.pruneStaleOutputs(nullOutDeps, mainG, Collections.singleton("out:X.java")).isEmpty());

			// GrammarDependencies: isSameSourceDirectory (null sourceDir / null loadedSourceDir),
			// empty save with null statusFile, save with null parent, and save with null sourceDirectory
			GrammarDependencies nullSrcDeps = new GrammarDependencies(
				null, null, outDir, Collections.<String>emptyList(), null, "cfg-f", log);
			assertFalse(nullSrcDeps.isSameSourceDirectory());
			nullSrcDeps.save(); // empty records + null statusFile -> safe no-op
			File nullSrcStatus = tmpDir.resolve("null-src-status.properties").toFile();
			File nullParentStatus = new File(nullSrcStatus.getAbsolutePath()) {
				@Override
				public File getParentFile() {
					return null;
				}
			};
			GrammarDependencies nullSrcSave = new GrammarDependencies(
				null, null, outDir, Collections.<String>emptyList(), nullParentStatus, "cfg-f", log);
			nullSrcSave.getGrammarRecords().put("G.g4", new GrammarDependencies.GrammarRecord("sha-g"));
			nullSrcSave.save();
			assertTrue(nullSrcStatus.isFile());
			GrammarDependencies reloadNoSrc = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), nullSrcStatus, "cfg-f", log);
			assertFalse("Status file saved without source.dir must report isSameSourceDirectory() == false",
				reloadNoSrc.isSameSourceDirectory());

			// StaleOutputPruner: isSafeExecutionId ASCII boundary chars, allowDiskDelete && rec == null,
			// collectSurvivingOutputs with null record value, and outputDirExists && outputDirReal == null
			for (String unsafe : new String[] { "bad/char", "bad:char", "bad{char", "bad@char" }) {
				assertTrue(StaleOutputPruner.statusFileName(new MojoExecution(null, unsafe))
					.startsWith("dependencies-h-"));
			}
			assertEquals("dependencies-az09-_.properties",
				StaleOutputPruner.statusFileName(new MojoExecution(null, "az09-_")));

			File matchedStatus = tmpDir.resolve("matched-status.properties").toFile();
			GrammarDependencies seed = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), matchedStatus, "cfg-m", log);
			seed.getGrammarRecords().put("Keep.g4", new GrammarDependencies.GrammarRecord("sha-k"));
			seed.save();
			GrammarDependencies allowDeps = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), matchedStatus, "cfg-m", log);
			assertTrue(allowDeps.isSameOutputDirectory() && allowDeps.isSameSourceDirectory());
			allowDeps.getGrammarRecords().put("NullDel.g4", null);
			allowDeps.getGrammarRecords().put("NullSurvive.g4", null);
			Map<String, StaleOutputPruner.DeletedGrammarSnapshot> allowSnaps =
				StaleOutputPruner.snapshotDeletedGrammars(
					allowDeps, Arrays.asList(new File(srcDir, "Keep.g4"), new File(srcDir, "NullSurvive.g4")));
			assertTrue(allowSnaps.containsKey("NullDel.g4"));
			assertTrue(allowSnaps.get("NullDel.g4").outRefs.isEmpty());
			StaleOutputPruner.pruneDeletedGrammars(allowDeps, allowSnaps, false);

			// Phantom outputDir (exists() == true while toRealPath() throws IOException) -> outputDirReal == null
			// plus null snap.sha256 -> retry record uses RETRY_PLACEHOLDER_SHA256
			File phantomOut = new File(tmpDir.toFile(), "phantom-missing-out") {
				@Override
				public boolean exists() {
					return true;
				}
			};
			GrammarDependencies phantomDeps = new GrammarDependencies(
				srcDir, libDir, phantomOut, Collections.<String>emptyList(), matchedStatus, "cfg-m", log);
			Map<String, StaleOutputPruner.DeletedGrammarSnapshot> phantomSnaps =
				Collections.singletonMap("Ghost.g4",
					new StaleOutputPruner.DeletedGrammarSnapshot(null, Collections.singleton("out:Ghost.java")));
			StaleOutputPruner.PruneResult phantomRes =
				StaleOutputPruner.pruneDeletedGrammars(phantomDeps, phantomSnaps, false);
			assertTrue(phantomRes.stateDirty);
			assertTrue(phantomRes.deletedFiles.isEmpty());
			assertNotNull(phantomDeps.getGrammarRecords().get("Ghost.g4"));
			assertFalse(phantomDeps.getGrammarRecords().get("Ghost.g4").sha256.isEmpty());
		}
		finally {
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testPrunerSymlinkEscapeAndBrokenLinkFailClosed() throws Exception {
		Path tmpDir = Files.createTempDirectory("mojo-sec-fin");
		try {
			File srcDir = tmpDir.resolve("src").toFile();
			File libDir = tmpDir.resolve("lib").toFile();
			File outDir = tmpDir.resolve("out").toFile();
			File statusFile = tmpDir.resolve("status/matched-status.properties").toFile();
			assertTrue(srcDir.mkdirs() && libDir.mkdirs() && outDir.mkdirs() && statusFile.getParentFile().mkdirs());
			SilentLog log = new SilentLog();

			File mainG = new File(srcDir, "Main.g4");
			Files.write(mainG.toPath(), "grammar Main; r : 'a' ;\n".getBytes(StandardCharsets.UTF_8));
			GrammarDependencies seed = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg-s", log);
			seed.getGrammarRecords().put("Main.g4", new GrammarDependencies.GrammarRecord("sha-m"));
			seed.save();
			GrammarDependencies allowDeps = new GrammarDependencies(
				srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg-s", log);
			assertTrue(allowDeps.isSameOutputDirectory() && allowDeps.isSameSourceDirectory());

			// Symlinked subdirectory inside outDir pointing outside outDir with matching src/out dirs ->
			// pruneSingleStaleOutput refuses delete (!realCandidate.startsWith(outputDirReal))
			Path outsideDir = Files.createTempDirectory("mojo-prune-outside");
			try {
				Path outsideFile = outsideDir.resolve("Escape.java");
				Files.write(outsideFile, "// outside\n".getBytes(StandardCharsets.UTF_8));
				Path linkDir = outDir.toPath().resolve("linked");
				boolean linkCreated = false;
				try {
					Files.createSymbolicLink(linkDir, outsideDir);
					linkCreated = true;
				}
				catch (UnsupportedOperationException | IOException ignored) {
					// Non-privileged Windows environments may disallow symlinks
				}
				if (linkCreated) {
					List<File> pruned = StaleOutputPruner.pruneStaleOutputs(
						allowDeps, mainG, Collections.singleton("out:linked/Escape.java"));
					assertTrue("Must refuse to delete file escaping outputDirectory via symlinked parent", pruned.isEmpty());
					assertTrue("Outside file must remain intact", Files.exists(outsideFile));
				}
			}
			finally {
				deleteTree(outsideDir);
			}

			// GrammarFileScanner broken symlink re-stat fail-closed path
			Path scanDir = tmpDir.resolve("scan-broken");
			Files.createDirectories(scanDir);
			Path brokenLink = scanDir.resolve("Broken.g4");
			boolean brokenCreated = false;
			try {
				Files.createSymbolicLink(brokenLink, scanDir.resolve("DoesNotExist.g4"));
				brokenCreated = true;
			}
			catch (UnsupportedOperationException | IOException ignored) {
				// Non-privileged Windows environments may disallow symlinks
			}
			if (brokenCreated) {
				try {
					GrammarFileScanner.scan(scanDir.toFile(), Collections.singleton("**/*.g4"), Collections.<String>emptySet());
					fail("Expected IOException for broken symbolic link");
				}
				catch (IOException expected) {
					assertNotNull(expected);
				}
			}
		}
		finally {
			deleteTree(tmpDir);
		}
	}
}
