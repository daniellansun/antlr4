/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.misc.Utils;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and security verification suite for {@link Utils#extractFileName},
 * {@link VirtualPathSupport}, {@link ToolFileSystem}, {@link MemoryToolFileSystem},
 * {@link MemoryFileStore}, and {@link MemoryStagingStreams}.
 *
 * <p>Overlay and NIO filesystem verification lives in the cohesive sibling suite
 * {@link TestToolVirtualFileSystemOverlayAndNio}.</p>
 */
public class TestToolVirtualFileSystem {

	@Test
	public void testUtilsExtractFileNameCrossOs() {
		assertNull(Utils.extractFileName(null));
		assertEquals("", Utils.extractFileName(""));
		assertEquals("", Utils.extractFileName("/"));
		assertEquals("", Utils.extractFileName("///"));
		assertEquals("", Utils.extractFileName("\\"));
		assertEquals("", Utils.extractFileName("C:"));
		assertEquals("", Utils.extractFileName("C:/"));
		assertEquals("", Utils.extractFileName("C:\\"));
		assertEquals("", Utils.extractFileName("//"));
		assertEquals("", Utils.extractFileName("\\\\"));
		assertEquals("T.g4", Utils.extractFileName("//u0001/T.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("/src/Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("sub\\Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("C:Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("c:\\dir\\Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("//srv/share/Expr.g4"));
		assertEquals("Expr.g4", Utils.extractFileName("\\\\srv\\share\\sub\\Expr.g4"));
		assertEquals("sub", Utils.extractFileName("/dir/sub/"));
	}

	@Test
	public void testVirtualPathSupportNormalizationAndSecurity() throws Exception {
		assertTrue(VirtualPathSupport.isAbsolute("/a"));
		assertTrue(VirtualPathSupport.isAbsolute("\\a"));
		assertTrue(VirtualPathSupport.isAbsolute("C:/a"));
		assertTrue(VirtualPathSupport.isAbsolute("C:\\a"));
		assertTrue(VirtualPathSupport.isAbsolute("c:/lower"));
		assertTrue(VirtualPathSupport.isAbsolute("\\\\srv\\share"));
		assertFalse(VirtualPathSupport.isAbsolute(""));
		assertFalse(VirtualPathSupport.isAbsolute("C:"));
		assertFalse(VirtualPathSupport.isAbsolute("C:foo"));
		assertFalse(VirtualPathSupport.isAbsolute("1:/digit"));
		assertFalse(VirtualPathSupport.isAbsolute("[:/bracket"));
		assertFalse(VirtualPathSupport.isAbsolute("{:/brace"));
		assertFalse(VirtualPathSupport.isAbsolute("~draft.g4"));

		assertNull(VirtualPathSupport.parent(""));
		assertNull(VirtualPathSupport.parent("/"));
		assertNull(VirtualPathSupport.parent("\\"));
		assertNull(VirtualPathSupport.parent("a"));
		assertNull(VirtualPathSupport.parent("Expr.g4"));
		assertEquals("/", VirtualPathSupport.parent("/Expr.g4"));
		assertEquals("/", VirtualPathSupport.parent("///Expr.g4"));
		assertEquals("/a", VirtualPathSupport.parent("\\a\\b"));
		assertEquals("/src", VirtualPathSupport.parent("/src/Expr.g4"));
		assertEquals("/src", VirtualPathSupport.parent("/src/sub/"));
		assertEquals("Expr.g4", VirtualPathSupport.fileName("/src/Expr.g4"));
		assertEquals("foo:bar", VirtualPathSupport.fileName("/a/foo:bar"));
		assertEquals("", VirtualPathSupport.fileName("/"));

		assertEquals(".", VirtualPathSupport.resolve(null, ""));
		assertEquals(".", VirtualPathSupport.resolve("", ""));
		assertEquals("x.g4", VirtualPathSupport.resolve(null, "x.g4"));
		assertEquals("/work", VirtualPathSupport.resolve("/work", ""));
		assertEquals("/work/sub", VirtualPathSupport.resolve("\\work\\sub", ""));
		assertEquals("a/b", VirtualPathSupport.resolve(null, "a\\b"));
		assertEquals("a/b", VirtualPathSupport.resolve(".", "a/b"));
		assertEquals("a/b", VirtualPathSupport.resolve("a/", "b"));
		assertEquals("/a", VirtualPathSupport.resolve("/", "a"));
		assertEquals("/work/a", VirtualPathSupport.resolve("/work/", "a"));
		assertEquals("/abs/x", VirtualPathSupport.resolve("/work", "/abs/x"));
		assertEquals("/dir", VirtualPathSupport.resolve("/out", "\\dir"));

		// Canonical fast-path + normalization edge cases
		VirtualPathSupport.NormalizedPath fast = VirtualPathSupport.normalize("/", "/work/sub/Expr.g4");
		assertSame("/work/sub/Expr.g4", fast.canonicalPath);
		assertFalse(fast.trailingSeparator);
		assertEquals("/work/sub", VirtualPathSupport.normalize("/", "/work//sub").canonicalPath);
		assertEquals("/work/sub", VirtualPathSupport.normalize("/", "/work/./sub").canonicalPath);
		assertEquals("/work", VirtualPathSupport.normalize("/", "/work/sub/..").canonicalPath);
		assertEquals("/a/b", VirtualPathSupport.normalize("/", "/a\\b").canonicalPath);
		assertEquals("/", VirtualPathSupport.normalize("/a", "..").canonicalPath);
		VirtualPathSupport.NormalizedPath rootSlash = VirtualPathSupport.normalize("/", "/a/../");
		assertEquals("/", rootSlash.canonicalPath);
		assertFalse(rootSlash.trailingSeparator);

		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize("/work", "sub/./a/../b/");
		assertEquals("/work/sub/b", np.canonicalPath);
		assertTrue(np.trailingSeparator);
		assertEquals("/", VirtualPathSupport.normalize("/work", "/").canonicalPath);
		assertFalse(VirtualPathSupport.normalize("/work", "/").trailingSeparator);
		assertEquals("/work", VirtualPathSupport.normalize("/work", "").canonicalPath);
		assertEquals(Arrays.asList("/", "/a", "/a/b"), VirtualPathSupport.ancestorChain("/a/b"));

		// Fail-closed rejections: traversal, NUL (including canonical-looking prefix), drive qualifier, UNC
		assertInvalidPath(() -> VirtualPathSupport.normalize("/", "../etc/passwd"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "../../etc/passwd"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "a\u0000b"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/", "/a\u0000b"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "C:/Windows/win.ini"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "C:foo"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "C:foo"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("C:\\evil", ""));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "\\\\srv\\share\\a.g4"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "//srv/share/a.g4"));
		assertInvalidPath(() -> VirtualPathSupport.normalizeWorkingDirectory("relative"));

		assertEquals(StandardCharsets.UTF_8, VirtualPathSupport.resolveCharset("UTF-8"));
		assertThrowsIOE(UnsupportedEncodingException.class, () -> VirtualPathSupport.resolveCharset("   "));
		try {
			VirtualPathSupport.resolveCharset("NO-SUCH-CHARSET-999");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertNotNull(expected.getCause());
		}

		// Clean out.close() on wrapper error
		final boolean[] cleanClosed = { false };
		try {
			VirtualPathSupport.wrapBufferedWriter("/f.java", new OutputStream() {
				@Override public void write(int b) { }
				@Override public void close() { cleanClosed[0] = true; }
			}, java.nio.charset.Charset.forName("x-JISAutoDetect"));
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(cleanClosed[0]);
		}
	}

	@Test
	public void testToolFileSystemDefaultMethodsAndEagerCharsetValidation() throws Exception {
		final boolean[] opened = { false };
		final ByteArrayOutputStream captured = new ByteArrayOutputStream();
		ToolFileSystem minimal = new ToolFileSystem() {
			@Override public boolean exists(String path) { return false; }
			@Override public boolean isDirectory(String path) { return false; }
			@Override public void createDirectories(String path) { }
			@Override public InputStream openInputStream(String path) { return new ByteArrayInputStream(new byte[0]); }
			@Override public OutputStream openOutputStream(String path) {
				opened[0] = true;
				return captured;
			}
			@Override public String toAbsolutePath(String path) { return VirtualPathSupport.toAbsolutePath("/", path); }
		};

		assertEquals(Collections.emptyList(), minimal.list("/"));
		assertEquals("/a/b", minimal.resolve("/a", "b"));
		assertTrue(minimal.isAbsolute("/a"));
		assertEquals("/a", minimal.parent("/a/b"));
		assertEquals("b", minimal.fileName("/a/b"));

		// Invalid encoding MUST fail BEFORE calling openOutputStream
		try {
			minimal.openWriter("/x.java", "INVALID-CHARSET-42");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertFalse("openOutputStream must not be called on invalid charset", opened[0]);
		}

		// Valid default openWriter writes UTF-8 and default encoding cleanly
		try (Writer w = minimal.openWriter("/x.tokens", "UTF-8")) {
			w.write("A=1\n");
		}
		assertTrue(opened[0]);
		assertEquals("A=1\n", new String(captured.toByteArray(), StandardCharsets.UTF_8));

		captured.reset();
		try (Writer w = minimal.openWriter("/x.java", null)) {
			w.write("class X {}");
		}
		assertEquals("class X {}", new String(captured.toByteArray(), StandardCharsets.UTF_8));

		// Default openWriter secondary wrapper failure closes stream & suppresses close failure
		final boolean[] closed = new boolean[] { false };
		ToolFileSystem badCloseFs = new ToolFileSystem() {
			@Override public boolean exists(String path) { return false; }
			@Override public boolean isDirectory(String path) { return false; }
			@Override public void createDirectories(String path) { }
			@Override public InputStream openInputStream(String path) throws IOException { throw new FileNotFoundException(path); }
			@Override public String toAbsolutePath(String path) { return path; }
			@Override public OutputStream openOutputStream(String path) {
				return new OutputStream() {
					@Override public void write(int b) { }
					@Override public void close() throws IOException {
						closed[0] = true;
						throw new IOException("close-boom");
					}
				};
			}
		};
		try {
			badCloseFs.openWriter("/x.tokens", "x-JISAutoDetect");
			fail("Expected UnsupportedOperationException for decode-only charset");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(closed[0]);
			assertEquals(1, expected.getSuppressed().length);
		}

		// .interp buffer size branch on default openWriter
		MemoryToolFileSystem memBase = MemoryToolFileSystem.create();
		ToolFileSystem minimalInterp = new ForwardingCloseableFs(memBase, new boolean[1]);
		try (Writer w = minimalInterp.openWriter("/G.interp", "UTF-8")) {
			w.write("interp");
		}
		assertEquals("interp", memBase.readText("/G.interp"));
	}

	@Test
	public void testMemoryToolFileSystemCoreTextBinaryQuotasAndSnapshots() throws Exception {
		// Builder validation
		assertThrowsIAE(() -> MemoryToolFileSystem.builder().maxTotalBytes(-1L));
		assertThrowsIAE(() -> MemoryToolFileSystem.builder().maxFileBytes(-1L));
		assertThrowsIAE(() -> MemoryToolFileSystem.builder().maxEntryCount(0));

		MemoryToolFileSystem fs = MemoryToolFileSystem.builder()
			.workingDirectory("/work")
			.maxTotalBytes(1024L)
			.maxFileBytes(256L)
			.maxEntryCount(13)
			.build();
		assertEquals("/work", fs.getWorkingDirectory());
		assertTrue(fs.isCaseSensitive());
		assertFalse(fs.isReadOnly());
		assertTrue(fs.exists("/work"));
		assertTrue(fs.exists("/work/"));
		assertTrue(fs.isDirectory("/work/"));
		assertFalse(fs.exists("../escape"));
		assertFalse(fs.isDirectory("a\u0000b"));
		assertFalse(fs.isRegularFile("/work"));
		assertFalse(fs.isRegularFile("/work/"));
		assertFalse(fs.isRegularFile("../escape"));

		// Exact UTF-8 byte length: ASCII (+1), 2-byte (+2), 3-byte (+3), surrogate pair (+4), unpaired high/low (+1)
		String mixed = "a\u00e9\u4e2d\uD83D\uDE00\uD800\uDC00\uD800x\uDC00";
		assertEquals(mixed.getBytes(StandardCharsets.UTF_8).length, MemoryStagingStreams.utf8ByteLength(mixed));

		// putText zero-copy + lazy UTF-8 bytes + readBytes defensive copy
		fs.putText("src/A.g4", mixed);
		assertTrue(fs.isRegularFile("/work/src/A.g4"));
		assertFalse(fs.exists("/work/src/A.g4/"));
		assertEquals(mixed, fs.readText("src/A.g4"));
		byte[] b1 = fs.readBytes("src/A.g4");
		assertArrayEquals(mixed.getBytes(StandardCharsets.UTF_8), b1);
		b1[0] = (byte) 'Z';
		assertEquals(mixed, fs.readText("src/A.g4"));
		assertArrayEquals(mixed.getBytes(StandardCharsets.UTF_8), fs.readBytes("src/A.g4"));

		// Non-UTF-8 putText + binary putBytes (including empty)
		fs.putText("src/Latin.txt", "caf\u00e9", "ISO-8859-1");
		fs.putText("src/Utf8Explicit.txt", "hello", "UTF-8");
		fs.putBytes("src/Empty.bin", new byte[0]);
		assertEquals(0, fs.readBytes("src/Empty.bin").length);
		assertEquals("", fs.readText("src/Empty.bin"));
		assertArrayEquals("caf\u00e9".getBytes(StandardCharsets.ISO_8859_1), fs.readBytes("src/Latin.txt"));

		// Zero-copy MemoryTextWriter single-write + multi-write + all write overloads + double close
		try (Writer w = fs.openWriter("/work/src/Single.java", "UTF-8")) {
			w.write("");
			w.write("single", 0, 0);
			w.write("single");
			w.flush();
		}
		assertEquals("single", fs.readText("/work/src/Single.java"));

		Writer sliceWriter = fs.openWriter("/work/src/SliceZeroCopy.tokens", null);
		try {
			sliceWriter.write("T=1", 0, 3);
		}
		finally {
			sliceWriter.close();
		}
		sliceWriter.close(); // idempotent second close
		assertEquals("T=1", fs.readText("/work/src/SliceZeroCopy.tokens"));

		try (Writer w = fs.openWriter("/work/src/Multi.java", "UTF-8")) {
			w.write('a');
			w.write(new char[] { 'b', 'c', 'd' }, 1, 2);
			w.write(new char[0], 0, 0);
			w.write("ef", 0, 2);
			w.write("gh");
		}
		assertEquals("acdefgh", fs.readText("/work/src/Multi.java"));

		// Non-UTF-8 openWriter & openOutputStream
		try (Writer w = fs.openWriter("/work/src/NonUtf8.txt", "ISO-8859-1")) {
			w.write("caf\u00e9");
		}
		assertArrayEquals("caf\u00e9".getBytes(StandardCharsets.ISO_8859_1), fs.readBytes("/work/src/NonUtf8.txt"));
		OutputStream rawOut = fs.openOutputStream("/work/src/Raw.bin");
		try {
			rawOut.write(65);
			rawOut.write(new byte[] { 66, 67 }, 0, 2);
			rawOut.write(new byte[0], 0, 0);
			rawOut.flush();
		}
		finally {
			rawOut.close();
		}
		rawOut.close(); // idempotent second close
		assertArrayEquals(new byte[] { 65, 66, 67 }, fs.readBytes("/work/src/Raw.bin"));

		// Snapshot & read-only snapshot deep-copy isolation
		MemoryToolFileSystem roSnap = fs.asReadOnlySnapshot();
		assertTrue(roSnap.isReadOnly());
		assertEquals("single", roSnap.readText("/work/src/Single.java"));
		assertEquals(fs.snapshotText(), roSnap.snapshotText());
		assertEquals(fs.snapshotBytes().keySet(), roSnap.snapshotBytes().keySet());

		// Overwrite delta math & quota enforcement
		fs.putBytes("/work/src/Raw.bin", new byte[200]);
		int entriesBeforeOverwrite = fs.getEntryCount();
		long totalBytesBeforeOverwrite = fs.getTotalBytes();
		assertTrue(totalBytesBeforeOverwrite >= 200);
		fs.putBytes("/work/src/Raw.bin", new byte[200]);
		assertEquals(entriesBeforeOverwrite, fs.getEntryCount());
		assertEquals(totalBytesBeforeOverwrite, fs.getTotalBytes());

		// Exceed maxFileBytes in MemoryTextWriter & StagingOutputStream
		try {
			Writer w = fs.openWriter("/work/src/Single.java", "UTF-8");
			try {
				char[] big = new char[300];
				Arrays.fill(big, 'x');
				w.write(new String(big));
				fail("Expected maxFileBytes IOException");
			}
			finally {
				w.close(); // failed=true => must NOT overwrite Single.java
			}
		}
		catch (IOException expected) {
			assertEquals("single", fs.readText("/work/src/Single.java"));
		}
		try {
			OutputStream os = fs.openOutputStream("/work/src/Single.java");
			try {
				os.write(new byte[300]);
				fail("Expected maxFileBytes IOException");
			}
			finally {
				os.close();
			}
		}
		catch (IOException expected) {
			assertEquals("single", fs.readText("/work/src/Single.java"));
		}

		// Read-only rejection on snapshot (AccessDeniedException)
		assertThrowsIOE(AccessDeniedException.class, () -> roSnap.putText("/x", "1"));
		assertThrowsIOE(AccessDeniedException.class, () -> roSnap.createDirectories("/d"));
		assertThrowsIOE(AccessDeniedException.class, () -> roSnap.delete("/work/src/Single.java"));

		// Directory/missing/trailing-slash error contracts
		assertThrowsIOE(FileNotFoundException.class, () -> fs.openInputStream("/work/nope.g4"));
		assertThrowsIOE(IOException.class, () -> fs.openInputStream("/work/src"));
		assertThrowsIOE(IOException.class, () -> fs.openInputStream("/work/src/Single.java/"));
		assertThrowsIOE(IOException.class, () -> fs.openOutputStream("/work/src"));
		assertThrowsIOE(IOException.class, () -> fs.openOutputStream("/work/missingParent/a.java"));
		assertThrowsIOE(IOException.class, () -> fs.openOutputStream("/work/src/Single.java/child.java"));
		assertThrowsIOE(FileAlreadyExistsException.class, () -> fs.createDirectories("/work/src/Single.java/sub"));
		assertThrowsIOE(DirectoryNotEmptyException.class, () -> fs.delete("/work/src"));
		assertThrowsIOE(IOException.class, () -> fs.delete("/"));
		assertThrowsIOE(NoSuchFileException.class, () -> fs.delete("/work/missing"));
		assertThrowsIOE(NoSuchFileException.class, () -> fs.list("/work/missing"));
		assertThrowsIOE(IOException.class, () -> fs.list("/work/src/Single.java"));

		// Delete file & empty directory; snapshot remains unaffected
		fs.createDirectories("/work/emptyDir");
		assertEquals(Collections.emptyList(), fs.list("/work/emptyDir"));
		fs.delete("/work/emptyDir");
		assertFalse(fs.exists("/work/emptyDir"));
		fs.delete("/work/src/Single.java");
		assertFalse(fs.exists("/work/src/Single.java"));
		assertTrue(roSnap.exists("/work/src/Single.java"));
		fs.close(); // non-destructive
		assertTrue(fs.exists("/work/src/Multi.java"));
	}

	@Test
	public void testMemoryToolFileSystemCaseInsensitiveTurkishLocale() throws Exception {
		Locale prev = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		try {
			MemoryToolFileSystem fs = MemoryToolFileSystem.builder()
				.caseSensitive(false)
				.build();
			assertFalse(fs.isCaseSensitive());
			fs.createDirectories("/Src/Imports");
			// Ancestor casing adoption + Turkish 'I'/'i' Locale.ROOT folding
			fs.putText("/src/imports/Id.g4", "v1");
			assertTrue(fs.exists("/SRC/IMPORTS/ID.G4"));
			assertEquals(Collections.singletonList("/Src/Imports/Id.g4"), fs.list("/src/imports"));
			// In-place overwrite preserves existing canonicalPath casing
			fs.putText("/SRC/IMPORTS/id.g4", "v2");
			assertEquals("v2", fs.readText("/Src/Imports/Id.g4"));
			assertEquals(Collections.singletonList("/Src/Imports/Id.g4"), fs.list("/Src/Imports"));
			// Root-level case-insensitive file
			fs.putText("/TopFile.g4", "v1");
			assertTrue(fs.exists("/topfile.g4"));
		}
		finally {
			Locale.setDefault(prev);
		}
	}

	@Test
	public void testMemoryStagingStreamsBoundsQuotasAndRollback() throws Exception {
		MemoryToolFileSystem small = MemoryToolFileSystem.builder()
			.maxFileBytes(4L)
			.maxTotalBytes(6L)
			.maxEntryCount(4)
			.build();
		try (Writer w = small.openWriter("/empty.java", "UTF-8")) {
			w.flush();
		}
		assertEquals("", small.readText("/empty.java"));

		// Single write -> promoted to buffer; plus non-zero off, partial len, and post-buffer full-string writes
		MemoryToolFileSystem roomy = MemoryToolFileSystem.create();
		try (Writer w = MemoryStagingStreams.newTextWriter(2, 100L, (t, n) -> roomy.putText("/promo.txt", t))) {
			w.write("ab");
			w.write("cdef");
			w.write("ghij", 1, 2);
			w.write("kl", 0, 2);
		}
		assertEquals("abcdefhikl", roomy.readText("/promo.txt"));
		try (Writer w = roomy.openWriter("/sliceOff.txt", "UTF-8")) {
			w.write("abcdef", 1, 3);
		}
		assertEquals("bcd", roomy.readText("/sliceOff.txt"));
		try (Writer w = roomy.openWriter("/sliceLen.txt", "UTF-8")) {
			w.write("abcdef", 0, 3);
		}
		assertEquals("abc", roomy.readText("/sliceLen.txt"));
		try (Writer w = roomy.openWriter("/multi2.txt", "UTF-8")) {
			w.write("first");
			w.write("second", 0, 6);
		}
		assertEquals("firstsecond", roomy.readText("/multi2.txt"));

		// Multi-byte UTF-8 passes charCount <= 4 yet exceeds maxFileBytes=4 on close
		try {
			Writer w = small.openWriter("/cjk.txt", "UTF-8");
			w.write("\u4e2d\u6587");
			w.close();
			fail("Expected close-time UTF-8 maxFileBytes IOException");
		}
		catch (IOException expected) {
			assertFalse(small.exists("/cjk.txt"));
		}

		// MemoryTextWriter & StagingOutputStream NPE, IOOBE, abort, and write-after-close
		Writer mw = MemoryStagingStreams.newTextWriter(4, 100L, (t, n) -> fail("Must not commit after failure"));
		assertThrowsNPE(() -> mw.write((String) null));
		assertThrowsNPE(() -> mw.write((String) null, 0, 0));
		assertThrowsNPE(() -> mw.write((char[]) null, 0, 0));
		assertThrowsIOOBE(() -> mw.write(new char[2], -1, 1));
		assertThrowsIOOBE(() -> mw.write(new char[2], 0, -1));
		assertThrowsIOOBE(() -> mw.write(new char[2], 1, 2));
		assertThrowsIOOBE(() -> mw.write("ab", -1, 1));
		assertThrowsIOOBE(() -> mw.write("ab", 0, -1));
		assertThrowsIOOBE(() -> mw.write("ab", 1, 2));
		mw.close();
		assertThrowsIOE(IOException.class, () -> mw.write('x'));

		MemoryStagingStreams.StagingOutputStream sos =
			MemoryStagingStreams.newOutputStream(4, 100L, b -> fail("Must not commit aborted stream"));
		assertThrowsNPE(() -> sos.write((byte[]) null, 0, 0));
		assertThrowsIOOBE(() -> sos.write(new byte[2], -1, 1));
		assertThrowsIOOBE(() -> sos.write(new byte[2], 0, -1));
		assertThrowsIOOBE(() -> sos.write(new byte[2], 1, 2));
		sos.abort();
		sos.close();
		assertThrowsIOE(IOException.class, () -> sos.write(1));

		try {
			roomy.openWriter("/bad-enc.txt", "x-JISAutoDetect");
			fail("Expected UnsupportedOperationException for decode-only charset");
		}
		catch (UnsupportedOperationException expected) {
			assertFalse(roomy.exists("/bad-enc.txt"));
		}

		// Builder.readOnly(true), quotas, atomic parent rollback, and mid-write race rejections
		MemoryToolFileSystem roBuilt = MemoryToolFileSystem.builder().readOnly(true).build();
		assertTrue(roBuilt.isReadOnly());
		assertThrowsIOE(AccessDeniedException.class, () -> roBuilt.putText("/a", "1"));
		assertThrowsIOE(IOException.class, () -> small.putText("/bad/", "x"));
		assertThrowsIOE(IOException.class, () -> small.delete("/empty.java/"));
		small.putBytes("/f1", new byte[] { 1, 2, 3, 4 });
		assertThrowsIOE(IOException.class, () -> small.putBytes("/f2", new byte[] { 1, 2, 3 }));
		assertThrowsIOE(IOException.class, () -> small.putBytes("/big", new byte[5]));
		assertThrowsIOE(IOException.class, () -> small.putText("/bigt", "12345"));
		small.createDirectories("/d1");
		assertThrowsIOE(IOException.class, () -> small.createDirectories("/d2"));
		assertThrowsIOE(IOException.class, () -> small.putBytes("/f3", new byte[1]));
		assertThrowsIOE(IOException.class, () -> small.openWriter("/d1", "UTF-8"));
		assertThrowsIOE(IOException.class, () -> small.putText("/", "x"));
		assertThrowsIOE(IOException.class, () -> small.openOutputStream("/"));

		MemoryToolFileSystem quotaEntryFs = MemoryToolFileSystem.builder().maxEntryCount(3).build();
		assertThrowsIOE(IOException.class, () -> quotaEntryFs.putText("/a/b/c/file.txt", "hi"));
		assertFalse("Orphan parent /a must not exist after entry-quota failure", quotaEntryFs.exists("/a"));
		assertEquals(1, quotaEntryFs.getEntryCount());

		MemoryToolFileSystem quotaBytesFs = MemoryToolFileSystem.builder().maxTotalBytes(3L).build();
		assertThrowsIOE(IOException.class, () -> quotaBytesFs.putText("/p/q/big.txt", "12345"));
		assertFalse("Orphan parent /p must not exist after byte-quota failure", quotaBytesFs.exists("/p"));
		assertEquals(1, quotaBytesFs.getEntryCount());

		// utf8ByteLength > 1024 ASCII, chunk-boundary surrogate pair, trailing high surrogate
		char[] ascii2000 = new char[2000];
		Arrays.fill(ascii2000, 'a');
		assertEquals(2000L, MemoryStagingStreams.utf8ByteLength(new String(ascii2000)));
		char[] straddle = new char[1100];
		Arrays.fill(straddle, 'b');
		straddle[1023] = '\uD83D';
		straddle[1024] = '\uDE00';
		String straddleStr = new String(straddle);
		assertEquals(straddleStr.getBytes(StandardCharsets.UTF_8).length,
			MemoryStagingStreams.utf8ByteLength(straddleStr));
		assertEquals("a\uD83D".getBytes(StandardCharsets.UTF_8).length,
			MemoryStagingStreams.utf8ByteLength("a\uD83D"));

		// MemoryFileStore null charset, parent vanish/replaced-with-file race, target becomes dir race
		roomy.putText("/nullEnc.txt", "abc", null);
		assertEquals("abc", roomy.readText("/nullEnc.txt"));
		assertFalse(roomy.isRegularFile("bad\u0000path"));
		roomy.createDirectories("/vanish");
		Writer orphanW = roomy.openWriter("/vanish/f.txt", "UTF-8");
		roomy.delete("/vanish");
		orphanW.write("x");
		assertThrowsIOE(IOException.class, orphanW::close);
		roomy.createDirectories("/parentBecomesFile");
		Writer parentFileW = roomy.openWriter("/parentBecomesFile/f.txt", "UTF-8");
		roomy.delete("/parentBecomesFile");
		roomy.putText("/parentBecomesFile", "file-now");
		parentFileW.write("x");
		assertThrowsIOE(IOException.class, parentFileW::close);
		Writer dirRaceW = roomy.openWriter("/becomesDir", "UTF-8");
		roomy.createDirectories("/becomesDir");
		dirRaceW.write("x");
		assertThrowsIOE(IOException.class, dirRaceW::close);

		// Working directory initialization quota failure throws IllegalStateException (MemoryToolFileSystem L166-167)
		try {
			MemoryToolFileSystem.builder().workingDirectory("/a/b/c").maxEntryCount(2).build();
			fail("Expected IllegalStateException when working directory exceeds maxEntryCount");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("/a/b/c"));
		}

		// MemoryDirectoryIndex defensive branches: missing parent key, empty dir removal, stale child key
		MemoryDirectoryIndex dirIdx = new MemoryDirectoryIndex();
		dirIdx.addChild("/noSuchParent", "/noSuchParent/child");
		dirIdx.removeChild("/noSuchParent", "/noSuchParent/child");
		dirIdx.removeEmptyDirectory("/noSuchParent", "/noSuchParent");
		java.util.concurrent.ConcurrentHashMap<String, MemoryEntry> entryMap =
			new java.util.concurrent.ConcurrentHashMap<String, MemoryEntry>();
		entryMap.put("/orphanDir", MemoryEntry.directory("/orphanDir"));
		assertEquals(Collections.emptyList(), dirIdx.listChildren("/orphanDir", "/orphanDir", entryMap));
		dirIdx.addChild("/", "/ghost");
		entryMap.put("/", MemoryEntry.directory("/"));
		assertEquals(Collections.emptyList(), dirIdx.listChildren("/", "/", entryMap));
	}

	@Test
	public void testFastAutoIndentWriterMemoryVfsOverloads() throws Exception {
		org.antlr.v4.codegen.FastAutoIndentWriter fw =
			new org.antlr.v4.codegen.FastAutoIndentWriter(new java.io.StringWriter());
		assertEquals(3, fw.write("abc"));
		org.stringtemplate.v4.ST st = new org.stringtemplate.v4.ST("hello\nworld");
		org.antlr.v4.Tool t = new org.antlr.v4.Tool(new String[] { "-o", "/out" }, MemoryToolFileSystem.create());
		Grammar g = new Grammar(t, t.parseGrammarFromString("grammar F; s : 'a' ;"));
		org.antlr.v4.codegen.CodeGenerator cg = new org.antlr.v4.codegen.CodeGenerator(t, g, "Java");
		cg.write(st, "Rendered.java");
		assertEquals("hello" + System.lineSeparator() + "world",
			((MemoryToolFileSystem) t.getFileSystem()).readText("/out/Rendered.java"));
		final org.stringtemplate.v4.ST customOutSt = new org.stringtemplate.v4.ST("x") {
			@Override
			public int write(org.stringtemplate.v4.STWriter out) throws IOException {
				try {
					java.lang.reflect.Field f = org.stringtemplate.v4.AutoIndentWriter.class.getDeclaredField("out");
					f.setAccessible(true);
					Writer w = (Writer) f.get(out);
					w.write('A');
					w.write(new char[] { 'B', 'C' }, 0, 2);
					w.flush();
				}
				catch (ReflectiveOperationException ex) {
					throw new IOException(ex);
				}
				return 3;
			}
		};
		cg.write(customOutSt, "CustomWriterOverloads.java");
		assertEquals("ABC", ((MemoryToolFileSystem) t.getFileSystem()).readText("/out/CustomWriterOverloads.java"));
	}

	static void assertThrowsNPE(IoRunnable action) {
		try {
			action.run();
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}
		catch (IOException ex) {
			fail("Expected NullPointerException, got " + ex);
		}
	}

	static void assertThrowsIOOBE(IoRunnable action) {
		try {
			action.run();
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		catch (IOException ex) {
			fail("Expected IndexOutOfBoundsException, got " + ex);
		}
	}

	static void assertInvalidPath(Runnable action) {
		try {
			action.run();
			fail("Expected InvalidPathException");
		}
		catch (InvalidPathException expected) {
			// expected
		}
	}

	static void assertThrowsIAE(Runnable action) {
		try {
			action.run();
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
	}

	static <T extends IOException> void assertThrowsIOE(Class<T> type, IoRunnable action) {
		try {
			action.run();
			fail("Expected " + type.getSimpleName());
		}
		catch (IOException ex) {
			assertTrue("Expected " + type.getSimpleName() + " but got " + ex.getClass().getName(),
				type.isInstance(ex));
		}
	}

	interface IoRunnable {
		void run() throws IOException;
	}

	static final class ForwardingCloseableFs implements ToolFileSystem, AutoCloseable {
		private final ToolFileSystem delegate;
		private final boolean[] closedFlag;

		ForwardingCloseableFs(ToolFileSystem delegate, boolean[] closedFlag) {
			this.delegate = delegate;
			this.closedFlag = closedFlag;
		}

		@Override public boolean exists(String path) { return delegate.exists(path); }
		@Override public boolean isDirectory(String path) { return delegate.isDirectory(path); }
		@Override public void createDirectories(String path) throws IOException { delegate.createDirectories(path); }
		@Override public InputStream openInputStream(String path) throws IOException { return delegate.openInputStream(path); }
		@Override public OutputStream openOutputStream(String path) throws IOException { return delegate.openOutputStream(path); }
		@Override public String toAbsolutePath(String path) { return delegate.toAbsolutePath(path); }
		@Override public List<String> list(String path) throws IOException { return delegate.list(path); }
		@Override public void close() { closedFlag[0] = true; }
	}
}
