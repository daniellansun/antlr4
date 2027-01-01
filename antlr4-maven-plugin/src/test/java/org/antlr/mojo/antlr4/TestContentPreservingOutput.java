/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.Grammar;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.BuildContext;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verification suite for {@code VFS-7} opt-in {@code antlr4.preserveUnchangedOutputs}
 * and {@link ContentPreservingOutputWriter} in {@link Antlr4Mojo}.
 */
public class TestContentPreservingOutput {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testCommentEditPreservesMtimeAndSkipsNewFileOutputStream() throws Exception {
		File srcDir = tmp.newFolder("src");
		File libDir = tmp.newFolder("lib");
		File outDir = tmp.newFolder("out");
		File statusDir = tmp.newFolder("status");
		File grammar = writeUtf8(new File(srcDir, "Sample.g4"),
			"grammar Sample;\n"
			+ "prog : ID EOF ;\n"
			+ "ID : [a-z]+ ;\n");

		final AtomicInteger writeStreamOpens = new AtomicInteger();
		BuildContext countingCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				writeStreamOpens.incrementAndGet();
				return new FileOutputStream(file);
			}
		};

		Antlr4Mojo mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), countingCtx, true, false);
		mojo.execute();

		File parserFile = new File(outDir, "SampleParser.java");
		File lexerFile = new File(outDir, "SampleLexer.java");
		File tokensFile = new File(outDir, "Sample.tokens");
		assertTrue(parserFile.isFile() && lexerFile.isFile() && tokensFile.isFile());
		int initialOpens = writeStreamOpens.get();
		assertTrue("Initial build must write outputs", initialOpens >= 3);

		// Backdate output mtimes by 10 seconds to avoid OpenJDK 8 Linux 1-second truncation
		long backdated = System.currentTimeMillis() - 10_000L;
		assertTrue(parserFile.setLastModified(backdated));
		assertTrue(lexerFile.setLastModified(backdated));
		assertTrue(tokensFile.setLastModified(backdated));
		long expectedParserMtime = parserFile.lastModified();
		long expectedLexerMtime = lexerFile.lastModified();
		long expectedTokensMtime = tokensFile.lastModified();

		// Comment-only edit triggers rebuild (SHA-256 of .g4 changed), yet generated outputs are byte-identical!
		writeUtf8(grammar,
			"// comment-only change\n"
			+ "grammar Sample;\n"
			+ "prog : ID EOF ;\n"
			+ "ID : [a-z]+ ;\n");
		writeStreamOpens.set(0);
		mojo.execute();

		assertEquals("Byte-identical outputs must skip BuildContext.newFileOutputStream", 0, writeStreamOpens.get());
		assertEquals("Parser mtime must be preserved", expectedParserMtime, parserFile.lastModified());
		assertEquals("Lexer mtime must be preserved", expectedLexerMtime, lexerFile.lastModified());
		assertEquals("Tokens mtime must be preserved", expectedTokensMtime, tokensFile.lastModified());
		// Preserved files must NOT be pruned as stale!
		assertTrue(parserFile.isFile() && lexerFile.isFile() && tokensFile.isFile());
	}

	@Test
	public void testSplitParserPartialChangeAndDeletedDfaRegeneration() throws Exception {
		File srcDir = tmp.newFolder("sp-src");
		File libDir = tmp.newFolder("sp-lib");
		File outDir = tmp.newFolder("sp-out");
		File statusDir = tmp.newFolder("sp-status");
		File grammar = writeUtf8(new File(srcDir, "Split.g4"),
			"grammar Split;\n"
			+ "prog : ID EOF ;\n"
			+ "ID : [a-z]+ ;\n");

		final Map<String, AtomicInteger> opensByName = new HashMap<String, AtomicInteger>();
		BuildContext trackingCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				AtomicInteger cnt = opensByName.get(file.getName());
				if (cnt == null) {
					cnt = new AtomicInteger();
					opensByName.put(file.getName(), cnt);
				}
				cnt.incrementAndGet();
				return new FileOutputStream(file);
			}
		};

		Antlr4Mojo mojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(), trackingCtx, true, true);
		mojo.execute();
		File parser = new File(outDir, "SplitParser.java");
		File contexts = new File(outDir, "SplitParserContexts.java");
		File dfa = new File(outDir, "SplitParserDFA.java");
		assertTrue(parser.isFile() && contexts.isFile() && dfa.isFile());

		long backdated = System.currentTimeMillis() - 10_000L;
		assertTrue(parser.setLastModified(backdated));
		assertTrue(contexts.setLastModified(backdated));
		long origParserMtime = parser.lastModified();
		long origContextsMtime = contexts.lastModified();

		// Delete SplitParserDFA.java only: rebuild must regenerate ONLY the deleted file and preserve sibling mtimes
		assertTrue(dfa.delete());
		opensByName.clear();
		mojo.execute();
		assertTrue(dfa.isFile());
		assertEquals(1, opensByName.get("SplitParserDFA.java").get());
		assertFalse(opensByName.containsKey("SplitParser.java"));
		assertFalse(opensByName.containsKey("SplitParserContexts.java"));
		assertEquals(origParserMtime, parser.lastModified());
		assertEquals(origContextsMtime, contexts.lastModified());

		// Real semantic change must overwrite changed outputs cleanly
		writeUtf8(grammar,
			"grammar Split;\n"
			+ "prog : ID INT EOF ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "INT : [0-9]+ ;\n");
		opensByName.clear();
		mojo.execute();
		assertTrue(opensByName.containsKey("SplitParser.java"));
		assertTrue(opensByName.containsKey("Split.tokens"));
	}

	@Test
	public void testEagerCharsetValidationSymlinkFallbackNullProjectAndWriterEdgeCases() throws Exception {
		File outDir = tmp.newFolder("edge-out");
		File existing = writeUtf8(new File(outDir, "Target.java"), "CONTENT");
		final AtomicInteger opens = new AtomicInteger();
		BuildContext ctx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				opens.incrementAndGet();
				return new FileOutputStream(file);
			}
		};

		// Invalid charset throws checked UnsupportedEncodingException without opening stream
		try {
			ContentPreservingOutputWriter.resolveCharset("NO-SUCH-CHARSET-88");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertNotNull(expected.getCause());
		}
		assertEquals(StandardCharsets.UTF_8, ContentPreservingOutputWriter.resolveCharset("UTF-8"));
		assertNotNull(ContentPreservingOutputWriter.resolveCharset(null));
		assertNotNull(ContentPreservingOutputWriter.resolveCharset(""));

		// Writer edge cases: single-write identical skips write, double-close idempotent
		Writer identicalW = new ContentPreservingOutputWriter(existing, StandardCharsets.UTF_8, ctx, null, null, 64);
		try {
			identicalW.write("");
			identicalW.write("CONTENT", 0, 0);
			identicalW.write("CONTENT", 0, 7);
			identicalW.flush();
		}
		finally {
			identicalW.close();
		}
		identicalW.close();
		assertEquals(0, opens.get());

		// Empty existing file + empty writer skips write; missing parent directory is created
		File emptyExisting = writeUtf8(new File(outDir, "Empty.java"), "");
		try (Writer w = new ContentPreservingOutputWriter(emptyExisting, StandardCharsets.UTF_8, ctx, null, null, 8)) {
			w.flush();
		}
		assertEquals(0, opens.get());

		File nestedNew = new File(new File(outDir, "nested/sub"), "New.java");
		try (Writer w = new ContentPreservingOutputWriter(nestedNew, StandardCharsets.UTF_8, ctx, null, null, 4)) {
			w.write("first");
			w.write("second-longer", 0, 13); // full-slice write after singleWrite promotes buffer
			w.write("xyz", 1, 1);            // non-full slice
		}
		assertEquals(1, opens.get());
		assertEquals("firstsecond-longery", new String(Files.readAllBytes(nestedNew.toPath()), StandardCharsets.UTF_8));

		// Same-size multi-chunk (> 8 KiB) content mismatch in second chunk triggers write
		char[] bigChars = new char[10000];
		java.util.Arrays.fill(bigChars, 'A');
		String bigA = new String(bigChars);
		bigChars[9500] = 'B';
		String bigB = new String(bigChars);
		File bigFile = writeUtf8(new File(outDir, "Big.java"), bigA);
		opens.set(0);
		try (Writer w = new ContentPreservingOutputWriter(bigFile, StandardCharsets.UTF_8, ctx, null, null, 64)) {
			w.write(bigA);
		}
		assertEquals(0, opens.get());
		try (Writer w = new ContentPreservingOutputWriter(bigFile, StandardCharsets.UTF_8, ctx, null, null, 64)) {
			w.write(bigB);
		}
		assertEquals(1, opens.get());
		assertEquals(bigB, new String(Files.readAllBytes(bigFile.toPath()), StandardCharsets.UTF_8));

		opens.set(0);
		try (Writer w = new ContentPreservingOutputWriter(existing, StandardCharsets.UTF_8, ctx, null, null, 8)) {
			w.write('N');
			w.write(new char[] { 'E', 'W' }, 0, 2);
			w.write(new char[0], 0, 0);
			w.write("!");
		}
		assertEquals(1, opens.get());
		assertEquals("NEW!", new String(Files.readAllBytes(existing.toPath()), StandardCharsets.UTF_8));

		// Null & bounds errors latch failed=true and skip commit on close
		opens.set(0);
		Writer failWriter = new ContentPreservingOutputWriter(existing, StandardCharsets.UTF_8, ctx, null, null, 16);
		try { failWriter.write((String) null); fail("Expected NPE"); } catch (NullPointerException expected) { }
		try { failWriter.write((String) null, 0, 0); fail("Expected NPE"); } catch (NullPointerException expected) { }
		try { failWriter.write((char[]) null, 0, 0); fail("Expected NPE"); } catch (NullPointerException expected) { }
		try { failWriter.write(new char[2], -1, 1); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		try { failWriter.write(new char[2], 0, -1); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		try { failWriter.write(new char[2], 1, 2); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		try { failWriter.write("ab", -1, 1); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		try { failWriter.write("ab", 0, -1); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		try { failWriter.write("ab", 1, 2); fail("Expected IOOBE"); } catch (IndexOutOfBoundsException expected) { }
		failWriter.close();
		assertEquals(0, opens.get());
		assertEquals("NEW!", new String(Files.readAllBytes(existing.toPath()), StandardCharsets.UTF_8));

		// Closed writer rejects flush/write
		try {
			failWriter.flush();
			fail("Expected IOException on closed writer");
		}
		catch (IOException expected) {
			// expected
		}

		// Symlink target always falls through to write (never skips symlink via isRegularFile NOFOLLOW_LINKS)
		File realFile = writeUtf8(new File(outDir, "Real.java"), "SAME");
		File symFile = new File(outDir, "Link.java");
		boolean symOk = true;
		try {
			Files.createSymbolicLink(symFile.toPath(), realFile.toPath());
		}
		catch (UnsupportedOperationException | IOException ex) {
			symOk = false;
		}
		if (symOk) {
			opens.set(0);
			try (Writer w = new ContentPreservingOutputWriter(symFile, StandardCharsets.UTF_8, ctx, null, null, 32)) {
				w.write("SAME");
			}
			assertEquals("Symlink must always fall through to write", 1, opens.get());
		}

		// CustomTool with preserveUnchangedOutputs=true & project==null debug logging does not throw NPE
		Antlr4Mojo mojo = configuredMojo(tmp.newFolder("n-src"), tmp.newFolder("n-lib"),
			outDir, tmp.newFolder("n-st"), null, ctx, true, false);
		setField(mojo, "project", null);
		Tool ct = newCustomTool(mojo, new String[] { "-o", outDir.getAbsolutePath() }, null, ctx, tmp.getRoot());
		Grammar g = new Grammar("NullProj.g4", "grammar NullProj; s : 'a' ;");
		try (Writer w = ct.getOutputFileWriter(g, "NullProjParser.java")) {
			w.write("class NullProjParser {}");
		}
		assertTrue(new File(outDir, "NullProjParser.java").isFile());

		// CustomTool with preserveUnchangedOutputs=true and invalid outputEncoding fails eagerly
		setField(mojo, "outputEncoding", "NO-SUCH-ENC-99");
		Tool badEncCt = newCustomTool(mojo, new String[] { "-o", outDir.getAbsolutePath() }, null, ctx, tmp.getRoot());
		try {
			badEncCt.getOutputFileWriter(g, "ShouldNotCreate.java");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertFalse(new File(outDir, "ShouldNotCreate.java").exists());
		}
	}

	@Test
	public void testCacheInvalidationSameMsRewritePartialFailureAndAbortBeforePrune() throws Exception {
		File srcDir = tmp.newFolder("inv-src");
		File libDir = tmp.newFolder("inv-lib");
		File outDir = tmp.newFolder("inv-out");
		File statusDir = tmp.newFolder("inv-status");

		// 1. Same-millisecond, same-length .tokens rewrite invalidates GrammarDependencies digest cache
		//    and parsedAstCache in finally
		File tokensFile = writeUtf8(new File(outDir, "Same.tokens"), "AA=1\n");
		long fixedMtime = tokensFile.lastModified();
		GrammarDependencies deps = new GrammarDependencies(
			srcDir, libDir, outDir, java.util.Collections.<String>emptyList(),
			new File(statusDir, "dependencies.properties"), "", new QuietDebugLog());
		java.lang.reflect.Method shaMethod = GrammarDependencies.class.getDeclaredMethod("sha256HexCached", File.class);
		shaMethod.setAccessible(true);
		String digestBefore = (String) shaMethod.invoke(deps, tokensFile);
		Map<String, org.antlr.v4.tool.ast.GrammarRootAST> astCache =
			new HashMap<String, org.antlr.v4.tool.ast.GrammarRootAST>();
		String cacheKey = MojoUtils.normalizedPathString(tokensFile);
		org.antlr.v4.tool.ast.GrammarRootAST dummyAst =
			new Tool().parseGrammarFromString("grammar Dummy; s : 'a' ;");
		astCache.put(cacheKey, dummyAst);

		BuildContext sameMtimeCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				return new FileOutputStream(file) {
					@Override
					public void close() throws IOException {
						super.close();
						assertTrue(file.setLastModified(fixedMtime));
					}
				};
			}
		};
		try (Writer w = ContentPreservingOutputWriter.open(tokensFile, "UTF-8", sameMtimeCtx, deps, astCache, 64)) {
			w.write("BB=1\n");
		}
		assertFalse("parsedAstCache entry must be evicted on actual write", astCache.containsKey(cacheKey));
		assertEquals(fixedMtime, tokensFile.lastModified());
		assertEquals("BB=1\n".length(), tokensFile.length());
		String digestAfter = (String) shaMethod.invoke(deps, tokensFile);
		assertFalse("Same-ms same-length rewrite must invalidate digest cache", digestBefore.equals(digestAfter));

		// 2. Partial write failure (opened == true) MUST invalidate caches; failed open (opened == false) MUST NOT
		File partialTarget = writeUtf8(new File(outDir, "Partial.tokens"), "OLD=1\n");
		astCache.put(MojoUtils.normalizedPathString(partialTarget), dummyAst);
		BuildContext partialFailCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) {
				return new OutputStream() {
					@Override
					public void write(int b) throws IOException {
						throw new IOException("disk full mid-write");
					}

					@Override
					public void write(byte[] b, int off, int len) throws IOException {
						throw new IOException("disk full mid-write");
					}
				};
			}
		};
		try {
			try (Writer w = ContentPreservingOutputWriter.open(partialTarget, "UTF-8", partialFailCtx, deps, astCache, 32)) {
				w.write("NEW=2\n");
			}
			fail("Expected IOException on partial write");
		}
		catch (IOException expected) {
			assertFalse("Partial write (opened=true) must still evict parsedAstCache",
				astCache.containsKey(MojoUtils.normalizedPathString(partialTarget)));
		}

		astCache.put(MojoUtils.normalizedPathString(partialTarget), dummyAst);
		BuildContext openFailCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				throw new IOException("cannot open stream");
			}
		};
		try {
			try (Writer w = ContentPreservingOutputWriter.open(partialTarget, "UTF-8", openFailCtx, deps, astCache, 32)) {
				w.write("NEW=3\n");
			}
			fail("Expected IOException on open failure");
		}
		catch (IOException expected) {
			assertTrue("Failed open (opened=false) must NOT evict parsedAstCache",
				astCache.containsKey(MojoUtils.normalizedPathString(partialTarget)));
		}

		// 3. close() IOException during Antlr4Mojo.execute() aborts build BEFORE pruneStaleOutputs
		File g1 = writeUtf8(new File(srcDir, "KeepMe.g4"), "grammar KeepMe; s : 'a' ;");
		File g2 = writeUtf8(new File(srcDir, "FailMe.g4"), "grammar FailMe; s : 'b' ;");
		Antlr4Mojo initialMojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(),
			new DefaultBuildContext(), true, false);
		initialMojo.execute();
		File keepParser = new File(outDir, "KeepMeParser.java");
		assertTrue(keepParser.isFile());
		// Remove KeepMe.g4 (making KeepMeParser.java stale) and force FailMeParser.java write failure on close()
		assertTrue(g1.delete());
		writeUtf8(g2, "grammar FailMe; s : 'b' 'c' ;");
		BuildContext failWriteCtx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				if (file.getName().equals("FailMeParser.java")) {
					throw new IOException("simulated close failure");
				}
				return new FileOutputStream(file);
			}
		};
		Antlr4Mojo failingMojo = configuredMojo(srcDir, libDir, outDir, statusDir, tmp.getRoot(),
			failWriteCtx, true, false);
		try {
			failingMojo.execute();
			fail("Expected MojoExecutionException when close() fails");
		}
		catch (org.apache.maven.plugin.MojoExecutionException expected) {
			assertTrue("Stale output must NOT be pruned when build aborts on close() IOException",
				keepParser.isFile());
		}
	}

	@Test
	public void testStreamingCharsetParitySurrogatesUnmappableAndTruncation() throws Exception {
		File outDir = tmp.newFolder("charset-out");
		final AtomicInteger opens = new AtomicInteger();
		BuildContext ctx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				opens.incrementAndGet();
				return new FileOutputStream(file);
			}
		};

		// Build a > 16 KiB string placing a UTF-16 surrogate pair directly across the 8192-byte boundary,
		// plus lone high/low surrogates and non-Latin1 Unicode characters.
		StringBuilder complex = new StringBuilder(17000);
		for (int i = 0; i < 8191; i++) {
			complex.append('x');
		}
		complex.append("\uD83D\uDE00"); // supplementary emoji split across 8192 chunk edge
		complex.append("loneHigh:\uD800;loneLow:\uDC00;snow:\u2603;latin:\u00E9;");
		for (int i = 0; i < 8200; i++) {
			complex.append((char) ('a' + (i % 26)));
		}
		String payload = complex.toString();

		java.nio.charset.Charset[] charsets = new java.nio.charset.Charset[] {
			StandardCharsets.UTF_8,
			StandardCharsets.US_ASCII,
			StandardCharsets.ISO_8859_1,
			StandardCharsets.UTF_16,
			StandardCharsets.UTF_16BE,
			StandardCharsets.UTF_16LE
		};

		for (int ci = 0; ci < charsets.length; ci++) {
			java.nio.charset.Charset cs = charsets[ci];
			byte[] expected = payload.getBytes(cs);
			File f = new File(outDir, "enc-" + ci + ".txt");

			// 1. Fresh streaming write must be bit-identical to String.getBytes(cs)
			opens.set(0);
			try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
				w.write(payload.substring(0, 100));
				w.write(payload.substring(100));
			}
			assertEquals("Initial write must open output stream for " + cs, 1, opens.get());
			org.junit.Assert.assertArrayEquals("Bit-identity mismatch for " + cs, expected, Files.readAllBytes(f.toPath()));

			// 2. Identical streaming comparison must skip write completely
			opens.set(0);
			try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
				w.write(payload.substring(0, 100));
				w.write(payload.substring(100));
			}
			assertEquals("Identical streaming content must skip write for " + cs, 0, opens.get());

			// 3. Existing file with trailing extra byte must trigger rewrite
			byte[] withExtra = new byte[expected.length + 1];
			System.arraycopy(expected, 0, withExtra, 0, expected.length);
			withExtra[expected.length] = (byte) 'Z';
			Files.write(f.toPath(), withExtra);
			opens.set(0);
			try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
				w.write(payload);
			}
			assertEquals("Extra trailing byte must trigger rewrite for " + cs, 1, opens.get());
			org.junit.Assert.assertArrayEquals(expected, Files.readAllBytes(f.toPath()));

			// 4. Truncating non-empty file to empty must trigger write
			opens.set(0);
			try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
				w.flush(); // write nothing -> empty content
			}
			assertEquals("Truncating non-empty file must open stream for " + cs, 1, opens.get());
			assertEquals(0L, f.length());
		}
	}

	@Test
	public void testAsciiFastPathAndChunkBoundarySurrogateFallbackParity() throws Exception {
		File dir = tmp.newFolder("ascii-fast-surrogates");
		final AtomicInteger opens = new AtomicInteger();
		BuildContext ctx = new DefaultBuildContext() {
			@Override
			public OutputStream newFileOutputStream(File file) throws IOException {
				opens.incrementAndGet();
				return super.newFileOutputStream(file);
			}
		};

		// Pure ASCII > 2 chunks (20 KiB) via StringBuilder (multi-write) and single-write String
		StringBuilder asciiSb = new StringBuilder(20_000);
		for (int i = 0; i < 20_000; i++) {
			asciiSb.append((char) (' ' + (i % 95)));
		}
		String pureAscii = asciiSb.toString();

		// 10 KiB ASCII prefix + ISO-8859-1 / US-ASCII / UTF-8 non-ASCII tail (tests fileSize == len AND != len)
		StringBuilder midNonAscii = new StringBuilder(10_500);
		for (int i = 0; i < 10_000; i++) {
			midNonAscii.append((char) ('a' + (i % 26)));
		}
		midNonAscii.append("\u00E9\u00FC\u00F1-tail-\u2603-\uD83D\uDE80");

		// Surrogate pair straddling exact 8191/8192 char[] chunk boundary
		StringBuilder splitPair = new StringBuilder(8210);
		for (int i = 0; i < 8191; i++) {
			splitPair.append('A');
		}
		splitPair.append("\uD83D\uDE00tail");

		// Lone high surrogate at exact index 8191 (end of first chunk, followed by ASCII)
		StringBuilder loneAt8191 = new StringBuilder(8200);
		for (int i = 0; i < 8191; i++) {
			loneAt8191.append('B');
		}
		loneAt8191.append('\uD800').append("after");

		// Lone high surrogate at exact index 8191 as final char of input (length == 8192)
		StringBuilder loneFinal8191 = new StringBuilder(8192);
		for (int i = 0; i < 8191; i++) {
			loneFinal8191.append('C');
		}
		loneFinal8191.append('\uD800');

		// Lone high surrogate at exact index 8192 (start of second chunk)
		StringBuilder loneAt8192 = new StringBuilder(8193);
		for (int i = 0; i < 8192; i++) {
			loneAt8192.append('D');
		}
		loneAt8192.append('\uD800');

		// Same-byte-length ISO-8859-1 / US-ASCII file with non-ASCII chars (triggers fileSize == contentLen fallback!)
		StringBuilder sameLenNonAscii = new StringBuilder(9000);
		for (int i = 0; i < 8500; i++) {
			sameLenNonAscii.append('E');
		}
		sameLenNonAscii.append("\u00E9\u00FF\u00A9end");

		String[] payloads = new String[] {
			pureAscii,
			midNonAscii.toString(),
			splitPair.toString(),
			loneAt8191.toString(),
			loneFinal8191.toString(),
			loneAt8192.toString(),
			sameLenNonAscii.toString()
		};
		java.nio.charset.Charset[] charsets = new java.nio.charset.Charset[] {
			StandardCharsets.UTF_8,
			StandardCharsets.US_ASCII,
			StandardCharsets.ISO_8859_1,
			StandardCharsets.UTF_16,
			StandardCharsets.UTF_16BE,
			StandardCharsets.UTF_16LE
		};

		for (int p = 0; p < payloads.length; p++) {
			String payload = payloads[p];
			for (java.nio.charset.Charset cs : charsets) {
				byte[] expected = payload.getBytes(cs);
				File f = new File(dir, "case-" + p + "-" + cs.name() + ".txt");

				// Write via multi-write StringBuilder path
				opens.set(0);
				try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
					w.write(payload.substring(0, 64));
					w.write(payload.substring(64));
				}
				assertEquals("Initial write must open stream: case " + p + " " + cs, 1, opens.get());
				org.junit.Assert.assertArrayEquals("Write parity mismatch: case " + p + " " + cs,
					expected, Files.readAllBytes(f.toPath()));

				// Re-write identical via multi-write -> must skip write
				opens.set(0);
				try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
					w.write(payload.substring(0, 64));
					w.write(payload.substring(64));
				}
				assertEquals("Identical content must skip write: case " + p + " " + cs, 0, opens.get());

				// Mutate last byte on disk -> must detect mismatch and rewrite cleanly
				byte[] mutated = expected.clone();
				mutated[mutated.length - 1] = (byte) (mutated[mutated.length - 1] ^ 0x01);
				Files.write(f.toPath(), mutated);
				opens.set(0);
				try (Writer w = new ContentPreservingOutputWriter(f, cs, ctx, null, null, 64)) {
					w.write(payload);
				}
				assertEquals("Single-bit tail diff must rewrite: case " + p + " " + cs, 1, opens.get());
				org.junit.Assert.assertArrayEquals("Rewrite parity mismatch: case " + p + " " + cs,
					expected, Files.readAllBytes(f.toPath()));
			}
		}
	}

	@Test
	public void testConcurrentGrammarDependenciesInstanceScopedDigestReuse() throws Exception {
		final int threads = 8;
		final int iterations = 15;
		final File root = tmp.newFolder("conc-deps");
		final File[] files = new File[threads];
		final String[] expectedDigests = new String[threads];
		for (int t = 0; t < threads; t++) {
			String content = "grammar G" + t + ";\nr" + t + " : 'tok" + t + "' EOF ;\n";
			files[t] = writeUtf8(new File(root, "G" + t + ".g4"), content);
			expectedDigests[t] = MojoUtils.sha256Hex(files[t]);
		}

		final java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
		final java.util.concurrent.atomic.AtomicReference<Throwable> failure =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread[] workers = new Thread[threads];
		for (int t = 0; t < threads; t++) {
			final int tid = t;
			workers[t] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						for (int it = 0; it < iterations; it++) {
							File status = new File(root, "status-" + tid + "-" + it + ".properties");
							GrammarDependencies deps = new GrammarDependencies(
								root, root, root, java.util.Collections.<String>emptyList(),
								status, "fp-" + tid, new QuietDebugLog());
							java.util.Set<File> gSet = new java.util.HashSet<File>();
							gSet.add(files[tid]);
							gSet.add(files[(tid + 1) % threads]);
							deps.analyze(gSet, java.util.Collections.<File>emptySet(), new Tool());
							assertFalse(deps.isGrammarChanged(files[tid]));
							assertFalse(deps.isGrammarChanged(files[(tid + 1) % threads]));
							assertEquals(expectedDigests[tid], MojoUtils.sha256Hex(files[tid]));
						}
					}
					catch (Throwable ex) {
						failure.compareAndSet(null, ex);
					}
				}
			});
			workers[t].start();
		}
		start.countDown();
		for (int t = 0; t < threads; t++) {
			workers[t].join(30_000L);
			assertFalse("Worker thread timed out", workers[t].isAlive());
		}
		if (failure.get() != null) {
			throw new AssertionError("Concurrent GrammarDependencies failure", failure.get());
		}
	}

	private static Antlr4Mojo configuredMojo(File srcDir, File libDir, File outDir, File statusDir,
											 File baseDir, BuildContext ctx,
											 boolean preserveUnchanged, boolean splitParser) throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		setField(mojo, "sourceDirectory", srcDir);
		setField(mojo, "libDirectory", libDir);
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "statusDirectory", statusDir);
		setField(mojo, "buildContext", ctx);
		setField(mojo, "preserveUnchangedOutputs", preserveUnchanged);
		setField(mojo, "splitParser", splitParser);
		setField(mojo, "listener", true);
		setField(mojo, "visitor", false);
		setField(mojo, "inputEncoding", "UTF-8");
		setField(mojo, "outputEncoding", "UTF-8");
		if (baseDir != null) {
			MavenProject project = new MavenProject();
			project.setFile(new File(baseDir, "pom.xml"));
			setField(mojo, "project", project);
		}
		mojo.setLog(new QuietDebugLog());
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

	private static File writeUtf8(File file, String content) throws IOException {
		File parent = file.getParentFile();
		if (parent != null && !parent.exists()) {
			assertTrue(parent.mkdirs());
		}
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	private static final class QuietDebugLog implements Log {
		@Override public boolean isDebugEnabled() { return true; }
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
