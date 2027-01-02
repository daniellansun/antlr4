/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal edge-case coverage tests for {@code antlr4-maven-plugin}:
 * {@link ContentPreservingOutputWriter}, {@link StaleOutputPruner},
 * {@link Antlr4MojoConfigFingerprint}, {@link GrammarDependencies}, and
 * {@link MojoUtils}.
 */
public class TestCovMojoEdgeCases {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	private static final class RecordingLog implements Log {
		final List<String> warnings = new ArrayList<String>();
		final List<String> debugs = new ArrayList<String>();
		@Override public boolean isDebugEnabled() { return true; }
		@Override public void debug(CharSequence content) { debugs.add(String.valueOf(content)); }
		@Override public void debug(CharSequence content, Throwable error) { debugs.add(String.valueOf(content)); }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return false; }
		@Override public void info(CharSequence content) { }
		@Override public void info(CharSequence content, Throwable error) { }
		@Override public void info(Throwable error) { }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { warnings.add(String.valueOf(content)); }
		@Override public void warn(CharSequence content, Throwable error) { warnings.add(String.valueOf(content)); }
		@Override public void warn(Throwable error) { }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { }
		@Override public void error(CharSequence content, Throwable error) { }
		@Override public void error(Throwable error) { }
	}

	@Test
	public void testContentPreservingOutputWriterEncoderFallbackAndEdgeBranches() throws Exception {
		File outDir = tmp.newFolder("cpow");
		final AtomicInteger opens = new AtomicInteger();
		BuildContext ctx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				opens.incrementAndGet();
				return new FileOutputStream(file);
			}
		};

		// 1. ISO-8859-1 file containing non-ASCII 1-byte char (0xE9 == 'é') with fileSize == contentLen:
		//    hits compareAsciiChunked -> ASCII_FALLBACK_ENCODER -> isIdenticalViaEncoder (identical AND mismatch!)
		File latin1File = new File(outDir, "latin1.txt");
		String latin1Text = "caf\u00e9-unchanged";
		Files.write(latin1File.toPath(), latin1Text.getBytes(StandardCharsets.ISO_8859_1));
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				latin1File, StandardCharsets.ISO_8859_1, ctx, null, null, 64)) {
			w.write(latin1Text, 0, 0); // len == 0 no-op branch
			w.write(latin1Text);
		}
		assertEquals("Identical ISO-8859-1 non-ASCII content must skip rewrite", 0, opens.get());

		// Same length but different non-ASCII byte -> triggers mismatch in matchesNextBytes & rewrite
		String latin1Modified = "caf\u00e8-unchanged";
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				latin1File, StandardCharsets.ISO_8859_1, ctx, null, null, 64)) {
			w.write(latin1Modified);
		}
		assertEquals(1, opens.get());
		assertEquals(latin1Modified, new String(Files.readAllBytes(latin1File.toPath()), StandardCharsets.ISO_8859_1));

		// 2. Non-ASCII-compatible charset (UTF-16BE): write, identical skip, shorter-file EOF mismatch, longer-file mismatch
		File utf16File = new File(outDir, "utf16.txt");
		String u16 = "Hello \u2603 World";
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				utf16File, StandardCharsets.UTF_16BE, ctx, null, null, 32)) {
			w.write(u16);
		}
		assertEquals(1, opens.get());
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				utf16File, StandardCharsets.UTF_16BE, ctx, null, null, 32)) {
			w.write(u16);
		}
		assertEquals("Identical UTF-16BE content must skip rewrite", 1, opens.get());

		// Write longer UTF-16BE content against shorter disk file -> hits matchedBytes > fileSize
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				utf16File, StandardCharsets.UTF_16BE, ctx, null, null, 32)) {
			w.write(u16 + " extended!");
		}
		assertEquals(2, opens.get());

		// Write shorter UTF-16BE content against longer disk file -> hits matchedBytes != fileSize
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				utf16File, StandardCharsets.UTF_16BE, ctx, null, null, 32)) {
			w.write("Hi");
		}
		assertEquals(3, opens.get());

		// 3. Multi-chunk (> 8192) UTF-8 with ASCII prefix transitioning mid-chunk into encoder + split surrogate
		StringBuilder big = new StringBuilder(17000);
		for (int i = 0; i < 8191; i++) {
			big.append('a');
		}
		big.append("\uD83D\uDE00"); // surrogate pair straddling 8192 boundary
		for (int i = 0; i < 100; i++) {
			big.append('\u00e9');
		}
		File bigFile = new File(outDir, "big_utf8.txt");
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				bigFile, StandardCharsets.UTF_8, ctx, null, null, 64)) {
			w.write(big.toString());
		}
		assertEquals(1, opens.get());
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				bigFile, StandardCharsets.UTF_8, ctx, null, null, 64)) {
			w.write(big.toString());
		}
		assertEquals("Identical multi-chunk surrogate UTF-8 must skip rewrite", 1, opens.get());

		// 4. Empty file vs empty content (identical) AND directory target (not regular file)
		File emptyFile = new File(outDir, "empty.txt");
		Files.write(emptyFile.toPath(), new byte[0]);
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				emptyFile, StandardCharsets.UTF_8, ctx, null, null, 16)) {
			w.flush();
		}
		assertEquals("Empty content matching 0-byte file must skip rewrite", 0, opens.get());

		// 5. Partial String write after singleWrite triggers ensureBuffer promotion; non-String/SB copyChars branch
		File partialFile = new File(outDir, "partial.txt");
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				partialFile, StandardCharsets.UTF_8, ctx, null, null, 4)) {
			w.write("ab");
			w.write("xyz", 1, 2); // promotes singleWrite to StringBuilder with cap > initialCapacity
		}
		assertEquals("abyz", new String(Files.readAllBytes(partialFile.toPath()), StandardCharsets.UTF_8));

		// Exercise private copyChars fallback for non-String/non-StringBuilder CharSequence
		Method copyChars = ContentPreservingOutputWriter.class.getDeclaredMethod(
			"copyChars", CharSequence.class, int.class, int.class, char[].class, int.class);
		copyChars.setAccessible(true);
		char[] dst = new char[4];
		copyChars.invoke(null, CharBuffer.wrap("test"), 1, 4, dst, 0);
		assertEquals("est", new String(dst, 0, 3));

		// 6. Existing target is a directory -> isIdenticalRegularFile returns false, write throws IOException
		File dirTarget = tmp.newFolder("dir_as_file");
		try {
			try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
					dirTarget, StandardCharsets.UTF_8, ctx, null, null, 16)) {
				w.write("x");
			}
			fail("Writing to directory path should throw IOException");
		}
		catch (IOException expected) {
			// expected
		}

		// 7. Non-ASCII charset where fileSize == contentLen (bypasses ASCII fast path),
		//    rootless File (parent == null) via in-memory BuildContext (zero CWD writes),
		//    matchesNextBytes short-EOF guard, and stateful Charset with 0-byte lead encode + OVERFLOW flush.
		File sameLenUtf16 = new File(outDir, "same_len_utf16.txt");
		Files.write(sameLenUtf16.toPath(), new byte[] { 1, 2, 3, 4 }); // 4 bytes == 4 chars
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				sameLenUtf16, StandardCharsets.UTF_16BE, ctx, null, null, 16)) {
			w.write("abcd"); // 4 chars -> 8 bytes in UTF-16BE
		}
		assertEquals(1, opens.get());

		final ByteArrayOutputStream memSink = new ByteArrayOutputStream();
		BuildContext memCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) {
				return memSink;
			}
		};
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				new File("rootless-in-memory.java"), StandardCharsets.UTF_8, memCtx, null, null, 16)) {
			w.write("hello");
		}
		assertEquals("hello", new String(memSink.toByteArray(), StandardCharsets.UTF_8));

		Method matchesNextBytes = ContentPreservingOutputWriter.class.getDeclaredMethod(
			"matchesNextBytes", InputStream.class, byte[].class, int.class, byte[].class);
		matchesNextBytes.setAccessible(true);
		assertFalse((Boolean) matchesNextBytes.invoke(null,
			new ByteArrayInputStream(new byte[] { 1 }), new byte[] { 1, 2 }, 2, new byte[4]));

		Charset overflowFlushCharset = new Charset("X-TEST-OVERFLOW-FLUSH", null) {
			@Override public boolean contains(Charset cs) { return false; }
			@Override public CharsetDecoder newDecoder() { return StandardCharsets.US_ASCII.newDecoder(); }
			@Override public CharsetEncoder newEncoder() {
				return new CharsetEncoder(this, 1.0f, 2.0f) {
					private int flushStep;
					@Override
					protected CoderResult encodeLoop(CharBuffer in, ByteBuffer out) {
						while (in.hasRemaining()) {
							char c = in.get();
							if (c == '\u0001') {
								return CoderResult.UNDERFLOW; // 0-byte lead emit
							}
							if (!out.hasRemaining()) {
								in.position(in.position() - 1);
								return CoderResult.OVERFLOW;
							}
							out.put((byte) c);
						}
						return CoderResult.UNDERFLOW;
					}
					@Override
					protected CoderResult implFlush(ByteBuffer out) {
						if (flushStep == 0) {
							flushStep = 1;
							out.put((byte) '!');
							return CoderResult.OVERFLOW;
						}
						if (flushStep == 1) {
							flushStep = 2;
							out.put((byte) '.');
						}
						return CoderResult.UNDERFLOW;
					}
					@Override
					protected void implReset() {
						flushStep = 0;
					}
				};
			}
		};
		File flushFile = new File(outDir, "overflow_flush.txt");
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				flushFile, overflowFlushCharset, ctx, null, null, 16)) {
			w.write("\u0001"); // emits 0 bytes during encodeLoop, then "!." across two flush() calls
		}
		assertEquals(1, opens.get());
		assertEquals("!.", new String(Files.readAllBytes(flushFile.toPath()), StandardCharsets.US_ASCII));
		opens.set(0);
		try (ContentPreservingOutputWriter w = new ContentPreservingOutputWriter(
				flushFile, overflowFlushCharset, ctx, null, null, 16)) {
			w.write("\u0001"); // identical via isIdenticalViaEncoder (0-byte encode + OVERFLOW flush)
		}
		assertEquals("Identical stateful OVERFLOW-flush write must skip rewrite", 0, opens.get());
	}

	@Test
	public void testStaleOutputPrunerEdgeBranchesAndSecurityGuards() throws Exception {
		// 1. statusFileName branches: null, empty, "default", safe id, "h-" prefix, unsafe char, > 48 chars
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(null));
		MojoDescriptor desc = new MojoDescriptor();
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, "default")));
		assertEquals("dependencies.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, "")));
		assertEquals("dependencies-gen_1-a.properties", StaleOutputPruner.statusFileName(new MojoExecution(desc, "gen_1-a")));
		String hPrefixed = StaleOutputPruner.statusFileName(new MojoExecution(desc, "h-collide"));
		assertTrue(hPrefixed.startsWith("dependencies-h-") && hPrefixed.endsWith(".properties"));
		String upperId = StaleOutputPruner.statusFileName(new MojoExecution(desc, "UpperCase"));
		assertTrue(upperId.startsWith("dependencies-h-"));
		String longId = StaleOutputPruner.statusFileName(new MojoExecution(desc,
			"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
		assertTrue(longId.startsWith("dependencies-h-"));

		// 2. snapshotDeletedGrammars, pruneStaleOutputs, pruneDeletedGrammars edge cases
		File srcDir = tmp.newFolder("prune_src");
		File libDir = tmp.newFolder("prune_lib");
		File outDir = tmp.newFolder("prune_out");
		File statusDir = tmp.newFolder("prune_status");
		RecordingLog log = new RecordingLog();
		File emptyStatusFile = new File(statusDir, "empty.properties");
		GrammarDependencies emptyDeps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), emptyStatusFile, "cfg1", log);

		// Empty records -> empty snapshot & empty prunes
		assertTrue(StaleOutputPruner.snapshotDeletedGrammars(emptyDeps, null).isEmpty());
		assertTrue(StaleOutputPruner.pruneStaleOutputs(emptyDeps, new File(srcDir, "A.g4"), null).isEmpty());
		assertTrue(StaleOutputPruner.pruneStaleOutputs(emptyDeps, new File(srcDir, "A.g4"),
			Collections.<String>emptySet()).isEmpty());
		StaleOutputPruner.PruneResult emptyPrune = StaleOutputPruner.pruneDeletedGrammars(emptyDeps, null, false);
		assertFalse(emptyPrune.stateDirty);
		assertTrue(emptyPrune.deletedFiles.isEmpty());

		// Unloaded/mismatched status -> allowDiskDelete == false preserves disk files while cleaning records
		GrammarDependencies.GrammarRecord mismatchRec = new GrammarDependencies.GrammarRecord("sha-mm");
		mismatchRec.expectedOutputs.add("out:KeepMe.java");
		emptyDeps.getGrammarRecords().put("Mm.g4", mismatchRec);
		Map<String, StaleOutputPruner.DeletedGrammarSnapshot> mmSnaps =
			StaleOutputPruner.snapshotDeletedGrammars(emptyDeps, null);
		assertTrue("Mismatched dir must not queue disk deletes", mmSnaps.get("Mm.g4").outRefs.isEmpty());

		// Seed a valid v3 status file with matching output.dir and source.dir so allowDiskDelete == true
		File staleFile = new File(outDir, "OldParser.java");
		File sharedFile = new File(outDir, "Shared.tokens");
		File outsideFile = new File(tmp.getRoot(), "outside_secret.txt");
		Files.write(staleFile.toPath(), "old".getBytes(StandardCharsets.UTF_8));
		Files.write(sharedFile.toPath(), "shared".getBytes(StandardCharsets.UTF_8));
		Files.write(outsideFile.toPath(), "keep".getBytes(StandardCharsets.UTF_8));
		Path symlinkInside = new File(outDir, "link_escape.java").toPath();
		boolean symlinkCreated = false;
		try {
			Files.createSymbolicLink(symlinkInside, outsideFile.toPath());
			symlinkCreated = true;
		}
		catch (UnsupportedOperationException | IOException ignored) {
			// Host filesystem or OS policy does not permit symbolic links
		}

		File statusFile = new File(statusDir, "dependencies.properties");
		java.util.Properties props = new java.util.Properties();
		props.setProperty("format.version", "2");
		props.setProperty("config.sha256", "cfg1");
		props.setProperty("output.dir", MojoUtils.normalizedPathString(outDir));
		props.setProperty("source.dir", MojoUtils.normalizedPathString(srcDir));
		props.setProperty("dep.count", "0");
		props.setProperty("grammar.count", "0");
		try (FileOutputStream fos = new FileOutputStream(statusFile)) {
			props.store(fos, null);
		}
		GrammarDependencies deps = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), statusFile, "cfg1", log);

		GrammarDependencies.GrammarRecord oldRec = new GrammarDependencies.GrammarRecord("sha-old");
		oldRec.expectedOutputs.add("out:OldParser.java");
		oldRec.expectedOutputs.add("out:Shared.tokens");
		oldRec.expectedOutputs.add("out:../outside_secret.txt");
		if (symlinkCreated) {
			oldRec.expectedOutputs.add("out:link_escape.java");
		}
		oldRec.expectedOutputs.add("out:missing_file.java");
		oldRec.expectedOutputs.add("abs:/tmp/ignored_non_out.java");
		deps.getGrammarRecords().put("Old.g4", oldRec);

		GrammarDependencies.GrammarRecord liveRec = new GrammarDependencies.GrammarRecord("sha-live");
		liveRec.expectedOutputs.add("out:Shared.tokens");
		deps.getGrammarRecords().put("Live.g4", liveRec);

		File depFile = new File(libDir, "Common.tokens");
		deps.getDependencyRecords().put(depFile, new GrammarDependencies.DependencyRecord(
			"sha-dep", Collections.singletonList("Old.g4")));

		Map<String, StaleOutputPruner.DeletedGrammarSnapshot> snaps =
			StaleOutputPruner.snapshotDeletedGrammars(deps, Collections.singletonList(new File(srcDir, "Live.g4")));
		assertEquals(1, snaps.size());
		assertTrue(snaps.containsKey("Old.g4"));

		StaleOutputPruner.PruneResult pr = StaleOutputPruner.pruneDeletedGrammars(deps, snaps, false);
		assertTrue(pr.stateDirty);
		assertFalse("Stale output inside outDir must be deleted", staleFile.exists());
		assertTrue("Shared surviving output must be preserved", sharedFile.exists());
		assertTrue("Outside file must NEVER be deleted", outsideFile.exists());
		assertFalse("Deleted grammar record must be removed", deps.getGrammarRecords().containsKey("Old.g4"));
		assertFalse("Empty DependencyRecord must be removed when last usage is pruned",
			deps.getDependencyRecords().containsKey(depFile));
		assertFalse("Traversal warning should be captured quietly", log.warnings.isEmpty());

		// Non-existent outputDirectory -> resolveOutputDirRealPath returns null cleanly
		File missingOut = new File(tmp.getRoot(), "does_not_exist_out");
		GrammarDependencies missingDeps = new GrammarDependencies(
			srcDir, libDir, missingOut, Collections.<String>emptyList(),
			new File(statusDir, "missing.properties"), "cfg1", log);
		missingDeps.getGrammarRecords().put("Gone.g4", new GrammarDependencies.GrammarRecord("sha-g"));
		Set<String> prior = new LinkedHashSet<String>(Collections.singletonList("out:X.java"));
		assertTrue(StaleOutputPruner.pruneStaleOutputs(missingDeps, new File(srcDir, "Gone.g4"), prior).isEmpty());
	}

	@Test
	public void testConfigFingerprintAndGrammarDependenciesCorruptStatusGuards() throws Exception {
		File baseDir = tmp.newFolder("fp_base");
		File outDir = tmp.newFolder("fp_out");
		File libDir = tmp.newFolder("fp_lib");
		File specFile = new File(baseDir, "err.messages");
		Files.write(specFile.toPath(), "# spec\n".getBytes(StandardCharsets.UTF_8));

		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "libDirectory", libDir);
		MavenProject project = new MavenProject();
		project.setFile(new File(baseDir, "pom.xml"));
		mojo.project = project;
		mojo.staticLexerDfa = true;
		mojo.staticParserDfa = true;
		mojo.boundedLl2 = true;
		mojo.diagAmbiguity = true;
		mojo.requireFullCoverage = true;
		mojo.genAst = true;
		mojo.flatCst = true;
		mojo.perfLint = true;
		mojo.greenCst = true;
		mojo.compileErrorMessages = specFile;
		mojo.checkErrorMessages = baseDir; // directory (not isFile()) branch
		mojo.astSpec = null;
		Map<String, String> opts = new LinkedHashMap<String, String>();
		opts.put(null, "ignored");
		opts.put("superClass", "MyParser");
		mojo.options = opts;
		mojo.arguments = Arrays.asList(
			"-compile-error-messages", "err.messages",
			"-check-error-messages", specFile.getAbsolutePath(),
			"-ast-spec", "",
			"-ast-spec", null,
			"-ast-spec"); // trailing flag with no following value

		String fp1 = Antlr4MojoConfigFingerprint.compute(mojo);
		assertEquals(64, fp1.length());
		Files.write(specFile.toPath(), "# spec v2\n".getBytes(StandardCharsets.UTF_8));
		String fp2 = Antlr4MojoConfigFingerprint.compute(mojo);
		assertNotEquals("Spec file content edit must invalidate config fingerprint", fp1, fp2);

		// Relative spec argument with project == null (baseDir == null branch in appendArguments)
		mojo.project = null;
		mojo.arguments = Arrays.asList("-ast-spec", "relative-no-project.astspec");
		assertEquals(64, Antlr4MojoConfigFingerprint.compute(mojo).length());

		StringBuilder sb = new StringBuilder();
		Antlr4MojoConfigFingerprint.appendFileDigest(sb, "nullKey", null);
		assertEquals(0, sb.length());
		assertEquals("", Antlr4MojoConfigFingerprint.trimmedOrEmpty(null));
		assertEquals("utf-8", Antlr4MojoConfigFingerprint.trimmedOrEmpty(" utf-8 "));

		// GrammarDependencies: corrupt count, missing key, path escape, invalid status, cyclic findUsages
		File srcDir = tmp.newFolder("gd_src");
		File statusDir = tmp.newFolder("gd_status");
		RecordingLog log = new RecordingLog();

		// Status with missing config key
		File noCfgFile = new File(statusDir, "no-cfg.properties");
		Files.write(noCfgFile.toPath(), "format.version=2\n".getBytes(StandardCharsets.UTF_8));
		GrammarDependencies dNoCfg = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), noCfgFile, "cfg", log);
		assertTrue(dNoCfg.getGrammarRecords().isEmpty());

		// Status with out-of-bounds dep.count triggering corrupt reload catch
		File badCountFile = new File(statusDir, "bad-count.properties");
		Files.write(badCountFile.toPath(),
			"format.version=2\nconfig.sha256=cfg\ndep.count=99\n".getBytes(StandardCharsets.UTF_8));
		GrammarDependencies dBadCount = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), badCountFile, "cfg", log);
		assertTrue(dBadCount.getGrammarRecords().isEmpty());
		assertFalse("Corrupt status must log warning", log.warnings.isEmpty());

		// Status with missing grammar path property
		File badGramFile = new File(statusDir, "bad-gram.properties");
		Files.write(badGramFile.toPath(),
			"format.version=2\nconfig.sha256=cfg\ngrammar.count=1\ngrammar.0.sha256=abc\n".getBytes(StandardCharsets.UTF_8));
		GrammarDependencies dBadGram = new GrammarDependencies(
			srcDir, libDir, outDir, Collections.<String>emptyList(), badGramFile, "cfg", log);
		assertTrue(dBadGram.getGrammarRecords().isEmpty());

		// resolveWithinBase rejections (empty, absolute, escape, base-equal ".")
		for (String bad : new String[]{"", null, outDir.getAbsolutePath(), "../escape.java", "."}) {
			try {
				GrammarDependencies.resolveWithinBase(outDir, bad, "out:" + bad);
				fail("Expected IllegalArgumentException for: " + bad);
			}
			catch (IllegalArgumentException expected) {
				// expected
			}
		}

		// findUsages on unknown node and cyclic dependency graph
		assertTrue(dNoCfg.findUsages("Unknown.g4").isEmpty());
		dNoCfg.addDependencyEdgeForTest("A.g4", "B.g4");
		dNoCfg.addDependencyEdgeForTest("B.g4", "A.g4");
		assertEquals(Collections.singletonList("B.g4"), new ArrayList<String>(dNoCfg.findUsages("A.g4")));
		assertTrue(dNoCfg.getExpectedOutputsForTest(new File(srcDir, "Missing.g4")).isEmpty());
		assertNotNull(MojoUtils.sha256Hex("hello"));
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field f = target.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.set(target, value);
	}
}
