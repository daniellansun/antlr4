/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.misc.Utils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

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
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
 * {@link OverlayToolFileSystem}, and {@link NioToolFileSystem}.
 */
public class TestToolVirtualFileSystem {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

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
		assertTrue(VirtualPathSupport.isAbsolute("\\\\srv\\share"));
		assertFalse(VirtualPathSupport.isAbsolute(""));
		assertFalse(VirtualPathSupport.isAbsolute("C:foo"));
		assertFalse(VirtualPathSupport.isAbsolute("~draft.g4"));

		assertNull(VirtualPathSupport.parent(""));
		assertNull(VirtualPathSupport.parent("/"));
		assertNull(VirtualPathSupport.parent("\\"));
		assertNull(VirtualPathSupport.parent("Expr.g4"));
		assertEquals("/", VirtualPathSupport.parent("/Expr.g4"));
		assertEquals("/", VirtualPathSupport.parent("///Expr.g4"));
		assertEquals("/a", VirtualPathSupport.parent("\\a\\b"));
		assertEquals("/src", VirtualPathSupport.parent("/src/Expr.g4"));
		assertEquals("/src", VirtualPathSupport.parent("/src/sub/"));
		assertEquals("Expr.g4", VirtualPathSupport.fileName("/src/Expr.g4"));

		assertEquals(".", VirtualPathSupport.resolve(null, ""));
		assertEquals("/work", VirtualPathSupport.resolve("/work", ""));
		assertEquals("/work/sub", VirtualPathSupport.resolve("\\work\\sub", ""));
		assertEquals("a/b", VirtualPathSupport.resolve(null, "a\\b"));
		assertEquals("a/b", VirtualPathSupport.resolve(".", "a/b"));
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

		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize("/work", "sub/./a/../b/");
		assertEquals("/work/sub/b", np.canonicalPath);
		assertTrue(np.trailingSeparator);
		assertEquals("/", VirtualPathSupport.normalize("/work", "/").canonicalPath);
		assertFalse(VirtualPathSupport.normalize("/work", "/").trailingSeparator);
		assertEquals("/work", VirtualPathSupport.normalize("/work", "").canonicalPath);
		assertEquals(Arrays.asList("/", "/a", "/a/b"), VirtualPathSupport.ancestorChain("/a/b"));

		// Fail-closed rejections: traversal, NUL, drive qualifier (in both base and child), UNC
		assertInvalidPath(() -> VirtualPathSupport.normalize("/", "../etc/passwd"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "../../etc/passwd"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "a\u0000b"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "C:/Windows/win.ini"));
		assertInvalidPath(() -> VirtualPathSupport.normalize("/work", "C:foo"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "C:foo"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("C:\\evil", ""));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "\\\\srv\\share\\a.g4"));
		assertInvalidPath(() -> VirtualPathSupport.resolve("/work", "//srv/share/a.g4"));
		assertInvalidPath(() -> VirtualPathSupport.normalizeWorkingDirectory("relative"));

		assertEquals(StandardCharsets.UTF_8, VirtualPathSupport.resolveCharset("UTF-8"));
		try {
			VirtualPathSupport.resolveCharset("NO-SUCH-CHARSET-999");
			fail("Expected UnsupportedEncodingException");
		}
		catch (UnsupportedEncodingException expected) {
			assertNotNull(expected.getCause());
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
		assertTrue(fs.isDirectory("/work/"));
		assertFalse(fs.exists("../escape"));
		assertFalse(fs.isDirectory("a\u0000b"));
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
		// Second read hits cachedUtf8Bytes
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
		// Overwriting same file with 200 bytes again must succeed even near entry limit with 0 entry/byte drift
		fs.putBytes("/work/src/Raw.bin", new byte[200]);
		assertEquals(entriesBeforeOverwrite, fs.getEntryCount());
		assertEquals(totalBytesBeforeOverwrite, fs.getTotalBytes());

		// Exceed maxFileBytes in MemoryTextWriter (incremental charCount guard + failed latch skips commit)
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

		// Exceed maxFileBytes in StagingOutputStream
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
		assertThrowsIOE(FileAlreadyExistsException.class, () -> fs.createDirectories("/work/src/Single.java/sub"));
		assertThrowsIOE(DirectoryNotEmptyException.class, () -> fs.delete("/work/src"));
		assertThrowsIOE(IOException.class, () -> fs.delete("/"));
		assertThrowsIOE(NoSuchFileException.class, () -> fs.delete("/work/missing"));
		assertThrowsIOE(NoSuchFileException.class, () -> fs.list("/work/missing"));
		assertThrowsIOE(IOException.class, () -> fs.list("/work/src/Single.java"));

		// Delete file & empty directory; snapshot remains unaffected (deep-copied childrenByDir)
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
		Locale.setDefault(new Locale("tr", "TR"));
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
		}
		finally {
			Locale.setDefault(prev);
		}
	}

	@Test
	public void testOverlayToolFileSystemCopyUpWhiteoutsOpaqueDirsAndIsolation() throws Exception {
		MemoryToolFileSystem lower = MemoryToolFileSystem.create();
		lower.putText("/lib/Common.g4", "lower-common");
		lower.putText("/lib/OnlyLower.g4", "only-lower");
		lower.putText("/dir/sub/Deep.g4", "deep");
		MemoryToolFileSystem lowerRo = lower.asReadOnlySnapshot();

		MemoryToolFileSystem upper = MemoryToolFileSystem.create();
		final boolean[] lowerClosed = { false };
		ToolFileSystem closeTrackingLower = new ForwardingCloseableFs(lowerRo, lowerClosed);

		try (OverlayToolFileSystem ov = new OverlayToolFileSystem(upper, closeTrackingLower, "/", true)) {
			assertSame(upper, ov.getUpper());
			assertSame(closeTrackingLower, ov.getLower());
			assertEquals("/", ov.getWorkingDirectory());
			assertTrue(ov.exists("/lib/Common.g4"));
			assertTrue(ov.isDirectory("/lib"));
			assertFalse(ov.exists("../escape"));
			assertFalse(ov.isDirectory("../escape"));

			// Copy-up write in lower-only directory + zero leakage to lower
			try (Writer w = ov.openWriter("/lib/Generated.java", "UTF-8")) {
				w.write("class Generated {}");
			}
			assertFalse(lowerRo.exists("/lib/Generated.java"));
			assertTrue(ov.exists("/lib/Generated.java"));
			assertEquals(
				Arrays.asList("/lib/Common.g4", "/lib/Generated.java", "/lib/OnlyLower.g4"),
				ov.list("/lib"));

			// Non-UTF-8 writer & binary OutputStream on overlay
			try (Writer w = ov.openWriter("/lib/Latin.txt", "ISO-8859-1")) {
				w.write("caf\u00e9");
			}
			try (OutputStream os = ov.openOutputStream("/lib/Raw.bin")) {
				os.write(new byte[] { 1, 2, 3 });
			}
			assertTrue(ov.exists("/lib/Raw.bin"));

			// Whiteout delete of lower file masks lower without touching lower
			ov.delete("/lib/OnlyLower.g4");
			assertFalse(ov.exists("/lib/OnlyLower.g4"));
			assertTrue(lowerRo.exists("/lib/OnlyLower.g4"));
			assertThrowsIOE(FileNotFoundException.class, () -> ov.openInputStream("/lib/OnlyLower.g4"));

			// Recreating whiteout file clears whiteout
			try (Writer w = ov.openWriter("/lib/OnlyLower.g4", "UTF-8")) {
				w.write("recreated");
			}
			assertTrue(ov.exists("/lib/OnlyLower.g4"));
			assertEquals("recreated", upper.readText("/lib/OnlyLower.g4"));

			// Delete dir tree + recreate ancestor promotes to opaqueDirs (prevents lower descendant resurrection!)
			assertThrowsIOE(DirectoryNotEmptyException.class, () -> ov.delete("/dir"));
			ov.delete("/dir/sub/Deep.g4");
			ov.delete("/dir/sub");
			ov.delete("/dir");
			assertFalse(ov.exists("/dir"));
			assertFalse(ov.exists("/dir/sub/Deep.g4"));

			ov.createDirectories("/dir/sub/newChild");
			assertTrue(ov.isDirectory("/dir/sub/newChild"));
			assertFalse("Deleted lower descendant must not resurrect under opaque dir",
				ov.exists("/dir/sub/Deep.g4"));
			assertEquals(Collections.singletonList("/dir/sub/newChild"), ov.list("/dir/sub"));

			// File shadowing a deleted lower directory
			ov.delete("/dir/sub/newChild");
			ov.delete("/dir/sub");
			try (Writer w = ov.openWriter("/dir/sub", "UTF-8")) {
				w.write("now-a-file");
			}
			assertFalse(ov.isDirectory("/dir/sub"));
			assertFalse(ov.exists("/dir/sub/Deep.g4"));
			assertThrowsIOE(FileAlreadyExistsException.class, () -> ov.createDirectories("/dir/sub/x"));

			// Root delete rejected
			assertThrowsIOE(IOException.class, () -> ov.delete("/"));
		}
		assertTrue(lowerClosed[0]);
	}

	@Test
	public void testNioToolFileSystemUnjailedChrootedZipAndSymlinks() throws Exception {
		Path hostDir = tmp.newFolder("nio-host").toPath();
		Path outsideFile = tmp.newFile("outside-secret.txt").toPath();
		Files.write(outsideFile, "SECRET".getBytes(StandardCharsets.UTF_8));

		// 1. Unjailed mode with native Path overrides
		NioToolFileSystem unjailed = NioToolFileSystem.of(FileSystems.getDefault(), hostDir);
		assertFalse(unjailed.isChrooted());
		assertFalse(unjailed.isReadOnly());
		assertFalse(unjailed.isAtomicWrites());
		assertTrue(unjailed.isAbsolute(hostDir.toString()));
		assertEquals(hostDir.resolve("a.g4").toString(), unjailed.resolve(hostDir.toString(), "a.g4"));
		assertEquals(hostDir.toString(), unjailed.parent(hostDir.resolve("a.g4").toString()));
		assertEquals("a.g4", unjailed.fileName(hostDir.resolve("a.g4").toString()));
		assertEquals(hostDir.resolve("rel.g4").toString(), unjailed.toAbsolutePath("rel.g4"));
		unjailed.createDirectories("sub");
		try (Writer w = unjailed.openWriter("sub/Hello.g4", "UTF-8")) {
			w.write("grammar Hello; a : 'a' ;");
		}
		assertTrue(unjailed.exists("sub/Hello.g4"));
		assertTrue(unjailed.isDirectory("sub"));
		assertEquals(Collections.singletonList(hostDir.resolve("sub/Hello.g4").toString()), unjailed.list("sub"));
		unjailed.close(); // must NOT close default FileSystem

		NioToolFileSystem hostDef = NioToolFileSystem.hostDefault();
		assertFalse(hostDef.isChrooted());
		hostDef.close();

		// 2. Chrooted mode with atomicWrites=true + symlink/dangling-symlink containment
		Path sandbox = tmp.newFolder("nio-sandbox").toPath();
		NioToolFileSystem chroot = NioToolFileSystem.chrooted(sandbox, false, true);
		assertTrue(chroot.isChrooted());
		assertTrue(chroot.isAtomicWrites());
		chroot.createDirectories("/src");
		try (Writer w = chroot.openWriter("/src/Atomic.java", "UTF-8")) {
			w.write("class Atomic {}");
		}
		assertEquals("class Atomic {}", new String(Files.readAllBytes(sandbox.resolve("src/Atomic.java")), StandardCharsets.UTF_8));
		assertEquals(Collections.singletonList("/src/Atomic.java"), chroot.list("/src"));
		assertThrowsIOE(FileNotFoundException.class, () -> chroot.openInputStream("/src/missing.java"));
		assertThrowsIOE(IOException.class, () -> chroot.openInputStream("/src"));
		assertThrowsIOE(IOException.class, () -> chroot.openOutputStream("/src"));
		assertThrowsIOE(IOException.class, () -> chroot.delete("/"));
		assertInvalidPath(() -> chroot.toAbsolutePath("../outside-secret.txt"));
		assertFalse(chroot.exists("../outside-secret.txt"));

		// AtomicOutputStream double-close idempotency
		OutputStream aos = chroot.openOutputStream("/src/DoubleClose.bin");
		aos.write(new byte[] { 9, 8 });
		aos.flush();
		aos.close();
		aos.close();
		assertArrayEquals(new byte[] { 9, 8 }, Files.readAllBytes(sandbox.resolve("src/DoubleClose.bin")));

		// Symlink security checks (guarded per OS/FS capability)
		Path escapeLink = sandbox.resolve("escape.txt");
		Path danglingLink = sandbox.resolve("dangling.java");
		Path insideLink = sandbox.resolve("inside.java");
		boolean symlinksSupported = true;
		try {
			Files.createSymbolicLink(escapeLink, outsideFile);
			Files.createSymbolicLink(danglingLink, sandbox.resolve("nonexistent-target.java"));
			Files.createSymbolicLink(insideLink, sandbox.resolve("src/Atomic.java"));
		}
		catch (UnsupportedOperationException | IOException ex) {
			symlinksSupported = false;
		}
		if (symlinksSupported) {
			assertThrowsIOE(AccessDeniedException.class, () -> chroot.openInputStream("/escape.txt"));
			assertThrowsIOE(AccessDeniedException.class, () -> chroot.openOutputStream("/dangling.java"));
			assertThrowsIOE(AccessDeniedException.class, () -> chroot.openInputStream("/dangling.java"));
			assertThrowsIOE(AccessDeniedException.class, () -> chroot.openOutputStream("/inside.java"));
			assertThrowsIOE(AccessDeniedException.class, () -> chroot.delete("/inside.java"));
			// Reading an existing symlink pointing strictly inside the sandbox is allowed
			try (InputStream is = chroot.openInputStream("/inside.java")) {
				ByteArrayOutputStream buf = new ByteArrayOutputStream();
				byte[] chunk = new byte[64];
				int n;
				while ((n = is.read(chunk)) != -1) {
					buf.write(chunk, 0, n);
				}
				assertEquals("class Atomic {}", new String(buf.toByteArray(), StandardCharsets.UTF_8));
			}
		}

		chroot.delete("/src/DoubleClose.bin");
		assertFalse(chroot.exists("/src/DoubleClose.bin"));

		// Read-only chroot rejects writes
		NioToolFileSystem chrootRo = NioToolFileSystem.chrootedReadOnly(sandbox);
		assertTrue(chrootRo.isReadOnly());
		assertThrowsIOE(AccessDeniedException.class, () -> chrootRo.openOutputStream("/src/fail.java"));
		assertThrowsIOE(AccessDeniedException.class, () -> chrootRo.createDirectories("/newDir"));
		assertThrowsIOE(AccessDeniedException.class, () -> chrootRo.delete("/src/Atomic.java"));

		// 3. ZipFileSystem JAR archive (including path containing '!' and concurrent double mount)
		Path bangDir = tmp.newFolder("dir!with!bang").toPath();
		Path jarPath = bangDir.resolve("grammars.jar");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarPath))) {
			zos.putNextEntry(new ZipEntry("grammars/Base.g4"));
			zos.write("lexer grammar Base; ID : [a-z]+ ;".getBytes(StandardCharsets.UTF_8));
			zos.closeEntry();
		}
		NioToolFileSystem zip1 = NioToolFileSystem.openZipArchive(jarPath);
		NioToolFileSystem zip2 = NioToolFileSystem.openZipArchive(jarPath);
		try {
			assertTrue(zip1.isReadOnly());
			assertTrue(zip1.exists("/grammars/Base.g4"));
			assertTrue(zip2.exists("/grammars/Base.g4"));
			assertEquals(Collections.singletonList("/grammars/Base.g4"), zip1.list("/grammars"));
			assertThrowsIOE(AccessDeniedException.class, () -> zip1.openOutputStream("/grammars/Out.java"));
		}
		finally {
			zip1.close();
			zip1.close(); // idempotent
			zip2.close();
		}
		// Closed ZipFileSystem translates ClosedFileSystemException -> IOException
		assertFalse(zip1.exists("/grammars/Base.g4"));
		assertFalse(zip1.isDirectory("/grammars"));
		assertThrowsIOE(IOException.class, () -> zip1.openInputStream("/grammars/Base.g4"));
		assertThrowsIOE(IOException.class, () -> zip1.list("/grammars"));
	}

	@Test
	public void testStagingStreamsAndToolFileSystemCleanupEdgeCases() throws Exception {
		// 1. Default ToolFileSystem.openWriter secondary wrapper failure closes stream & suppresses close failure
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

		// 2. MemoryStagingStreams: MemoryTextWriter bounds, promotion, empty write, multi-byte close quota, closed write
		MemoryToolFileSystem small = MemoryToolFileSystem.builder()
			.maxFileBytes(4L)
			.maxTotalBytes(6L)
			.maxEntryCount(4)
			.build();
		// Empty writer commits ""
		try (Writer w = small.openWriter("/empty.java", "UTF-8")) {
			w.flush();
		}
		assertEquals("", small.readText("/empty.java"));

		// Single write -> promoted to buffer exceeding initial capacity via second write
		MemoryToolFileSystem roomy = MemoryToolFileSystem.create();
		try (Writer w = MemoryStagingStreams.newTextWriter(2, 100L, (t, n) -> roomy.putText("/promo.txt", t))) {
			w.write("ab");
			w.write("cdef");
			w.write("ghij", 1, 2);
		}
		assertEquals("abcdefhi", roomy.readText("/promo.txt"));

		// Multi-byte UTF-8 passes charCount <= 4 yet exceeds maxFileBytes=4 on close (2 * 3 bytes = 6 > 4)
		try {
			Writer w = small.openWriter("/cjk.txt", "UTF-8");
			w.write("\u4e2d\u6587");
			w.close();
			fail("Expected close-time UTF-8 maxFileBytes IOException");
		}
		catch (IOException expected) {
			assertFalse(small.exists("/cjk.txt"));
		}

		// MemoryTextWriter NPE, IOOBE, and write-after-close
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
		mw.close(); // failed == true => skips commit
		assertThrowsIOE(IOException.class, () -> mw.write('x'));

		// StagingOutputStream NPE, IOOBE, abort, write-after-close, and wrapNonUtf8Writer cleanup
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

		// 3. MemoryToolFileSystem Builder.readOnly(true), trailing sep, maxTotalBytes, maxEntryCount on mkdir & write
		MemoryToolFileSystem roBuilt = MemoryToolFileSystem.builder().readOnly(true).build();
		assertTrue(roBuilt.isReadOnly());
		assertThrowsIOE(AccessDeniedException.class, () -> roBuilt.putText("/a", "1"));
		assertThrowsIOE(IOException.class, () -> small.putText("/bad/", "x"));
		assertThrowsIOE(IOException.class, () -> small.delete("/empty.java/"));
		small.putBytes("/f1", new byte[] { 1, 2, 3, 4 });
		// Exceed maxTotalBytes=6 (4 + 3 = 7)
		assertThrowsIOE(IOException.class, () -> small.putBytes("/f2", new byte[] { 1, 2, 3 }));
		// Exceed maxFileBytes=4 on direct putBytes & putText
		assertThrowsIOE(IOException.class, () -> small.putBytes("/big", new byte[5]));
		assertThrowsIOE(IOException.class, () -> small.putText("/bigt", "12345"));
		// Exceed maxEntryCount=4 (currently /, /empty.java, /f1 => 3; add /d1 => 4; next fails for both dir and file)
		small.createDirectories("/d1");
		assertThrowsIOE(IOException.class, () -> small.createDirectories("/d2"));
		assertThrowsIOE(IOException.class, () -> small.putBytes("/f3", new byte[1]));
		assertThrowsIOE(IOException.class, () -> small.openWriter("/d1", "UTF-8"));
		assertThrowsIOE(IOException.class, () -> small.putText("/", "x"));
		assertThrowsIOE(IOException.class, () -> small.openOutputStream("/"));

		// VirtualPathSupport remaining edge branches (colon not at index 1, trailing slash in parent, resolve null/empty)
		assertEquals("foo:bar", VirtualPathSupport.fileName("/a/foo:bar"));
		assertEquals("x.g4", VirtualPathSupport.resolve(null, "x.g4"));
		assertEquals("/a", VirtualPathSupport.resolve("/a", ""));
		assertEquals(".", VirtualPathSupport.resolve("", ""));
		assertEquals("/", VirtualPathSupport.parent("/a"));
		assertNull(VirtualPathSupport.parent("/"));
		assertEquals("", VirtualPathSupport.fileName("/"));
		assertEquals(StandardCharsets.UTF_8, VirtualPathSupport.resolveCharset("UTF-8"));
		assertThrowsIOE(UnsupportedEncodingException.class, () -> VirtualPathSupport.resolveCharset("   "));
	}

	@Test
	public void testOverlayAndNioRemainingEdgeCases() throws Exception {
		// 1. OverlayToolFileSystem edge cases
		MemoryToolFileSystem lower = MemoryToolFileSystem.create();
		lower.putText("/dir/low.g4", "low");
		lower.putText("/file.g4", "f");
		MemoryToolFileSystem roUpper = MemoryToolFileSystem.builder().readOnly(true).build();
		OverlayToolFileSystem roOverlay = new OverlayToolFileSystem(roUpper, lower);
		assertThrowsIOE(AccessDeniedException.class, () -> roOverlay.createDirectories("/x"));
		assertThrowsIOE(AccessDeniedException.class, () -> roOverlay.openOutputStream("/x.java"));
		assertThrowsIOE(AccessDeniedException.class, () -> roOverlay.delete("/file.g4"));
		roOverlay.close();

		MemoryToolFileSystem upper = MemoryToolFileSystem.create();
		upper.createDirectories("/udir");
		OverlayToolFileSystem ov = new OverlayToolFileSystem(upper, lower);
		assertFalse(ov.exists("/file.g4/"));
		assertThrowsIOE(IOException.class, () -> ov.openInputStream("/file.g4/"));
		assertThrowsIOE(IOException.class, () -> ov.openInputStream("/udir"));
		assertThrowsIOE(NoSuchFileException.class, () -> ov.delete("/absent"));
		assertThrowsIOE(IOException.class, () -> ov.delete("/file.g4/"));
		assertThrowsIOE(NoSuchFileException.class, () -> ov.list("/absent"));
		assertThrowsIOE(IOException.class, () -> ov.list("/file.g4"));
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/udir/a.java/"));
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/"));
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/missingDir/a.java"));
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/udir"));
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/file.g4/child"));
		// Deleted ancestor blocks child writes
		ov.delete("/dir/low.g4");
		ov.delete("/dir");
		assertThrowsIOE(IOException.class, () -> ov.openOutputStream("/dir/new.g4"));
		// Write .tokens and .interp via openOutputStream and openWriter
		try (OutputStream os = ov.openOutputStream("/udir/A.tokens")) {
			os.write("T=1".getBytes(StandardCharsets.UTF_8));
		}
		try (OutputStream os = ov.openOutputStream("/udir/A.interp")) {
			os.write("I".getBytes(StandardCharsets.UTF_8));
		}
		assertEquals(Arrays.asList("/udir/A.interp", "/udir/A.tokens"), ov.list("/udir"));
		ov.close();
		ov.close(); // idempotent

		// Lower close() throwing IOException and non-IOException Exception
		ToolFileSystem ioFailLower = new FailingCloseFs(lower, new IOException("io-close"));
		OverlayToolFileSystem ovIoFail = new OverlayToolFileSystem(MemoryToolFileSystem.create(), ioFailLower, "/", true);
		assertThrowsIOE(IOException.class, ovIoFail::close);
		ToolFileSystem exFailLower = new FailingCloseFs(lower, new Exception("checked-close"));
		OverlayToolFileSystem ovExFail = new OverlayToolFileSystem(MemoryToolFileSystem.create(), exFailLower, "/", true);
		assertThrowsIOE(IOException.class, ovExFail::close);

		// 2. NioToolFileSystem + NioSandboxSupport + NioAtomicOutputStream edge cases
		Path rootDir = tmp.newFolder("nio-edge").toPath();
		Path regFile = rootDir.resolve("regular.txt");
		Files.write(regFile, "hi".getBytes(StandardCharsets.UTF_8));
		assertThrowsIOE(IOException.class, () -> NioToolFileSystem.chrooted(regFile));

		// Mismatched FileSystem validation using a ZipFileSystem path vs default FileSystem
		Path zipFile = rootDir.resolve("m.zip");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile))) {
			zos.putNextEntry(new ZipEntry("a.txt"));
			zos.write('a');
			zos.closeEntry();
		}
		try (java.nio.file.FileSystem zfs = java.nio.file.FileSystems.newFileSystem(zipFile, (ClassLoader) null)) {
			assertThrowsIAE(() -> NioToolFileSystem.of(zfs, rootDir));
		}

		// Unjailed path helpers & error paths
		NioToolFileSystem unjailed = NioToolFileSystem.of(rootDir.getFileSystem(), rootDir);
		assertEquals(".", unjailed.resolve(null, ""));
		assertEquals("sub", unjailed.resolve("sub", ""));
		assertEquals("a.g4", unjailed.resolve(".", "a.g4"));
		assertEquals(rootDir.toString(), unjailed.resolve("sub", rootDir.toString()));
		assertNull(unjailed.parent("/"));
		assertEquals("", unjailed.fileName("/"));
		assertThrowsIOE(IOException.class, () -> unjailed.openInputStream("regular.txt/"));
		assertThrowsIOE(IOException.class, () -> unjailed.openOutputStream("regular.txt/"));
		unjailed.createDirectories("existingDir");
		unjailed.createDirectories("existingDir"); // idempotent
		assertThrowsIOE(IOException.class, () -> unjailed.createDirectories("regular.txt"));
		assertThrowsIOE(NoSuchFileException.class, () -> unjailed.list("no-such-dir"));
		assertThrowsIOE(IOException.class, () -> unjailed.list("regular.txt"));
		try (Writer w = unjailed.openWriter("defaultEnc.txt", null)) {
			w.write("def");
		}
		assertTrue(unjailed.exists("defaultEnc.txt"));

		// Chrooted default factory, path helpers, trailing separator, and atomic writer failure abort cleanup
		NioToolFileSystem chrootDefault = NioToolFileSystem.chrooted(rootDir);
		assertEquals("/a/b", chrootDefault.resolve("/a", "b"));
		assertTrue(chrootDefault.isAbsolute("/a"));
		assertEquals("/a", chrootDefault.parent("/a/b"));
		assertEquals("b", chrootDefault.fileName("/a/b"));
		assertEquals("/regular.txt", chrootDefault.toAbsolutePath("regular.txt"));
		assertThrowsIOE(IOException.class, () -> chrootDefault.openInputStream("/regular.txt/"));
		chrootDefault.close();

		NioToolFileSystem chrootAtomic = NioToolFileSystem.chrooted(rootDir, false, true);
		try {
			chrootAtomic.openWriter("/aborted.tokens", "x-JISAutoDetect");
			fail("Expected UnsupportedOperationException for decode-only charset");
		}
		catch (UnsupportedOperationException expected) {
			assertFalse(chrootAtomic.exists("/aborted.tokens"));
		}
		// NioAtomicOutputStream direct lifecycle: missing parent, write(int), abort(), and target-becomes-dir on close
		assertThrowsIOE(IOException.class, () -> new NioAtomicOutputStream(rootDir.resolve("noParent/x.bin")));
		NioAtomicOutputStream abortedAtomic = new NioAtomicOutputStream(rootDir.resolve("willAbort.bin"));
		abortedAtomic.write(65);
		abortedAtomic.write(new byte[] { 66, 67 }, 0, 2);
		abortedAtomic.flush();
		abortedAtomic.abort();
		abortedAtomic.close();
		assertFalse(Files.exists(rootDir.resolve("willAbort.bin")));

		Path raceDir = rootDir.resolve("raceDirTarget");
		NioAtomicOutputStream raceAtomic = new NioAtomicOutputStream(raceDir);
		raceAtomic.write(42);
		Files.createDirectory(raceDir);
		assertThrowsIOE(IOException.class, raceAtomic::close);

		// NioSandboxSupport helper methods direct checks
		assertFalse(NioSandboxSupport.endsWithNonRootSeparator("/"));
		assertTrue(NioSandboxSupport.endsWithNonRootSeparator("a\\"));
		assertTrue(NioSandboxSupport.wrapReadOnly("/ro", new java.nio.file.ReadOnlyFileSystemException()) instanceof AccessDeniedException);
		assertEquals(rootDir.toRealPath(), NioSandboxSupport.resolveRealOrNormalized(rootDir));
	}

	@Test
	public void testRound2SecurityAtomicityAndCoverageClosures() throws Exception {
		// 1. OverlayToolFileSystem.createDirectories quota failure MUST NOT resurrect whited-out lower files/dirs
		MemoryToolFileSystem lower = MemoryToolFileSystem.create();
		lower.putText("/whited.txt", "deleted-file");
		lower.putText("/wdir/sub/f.txt", "deleted-descendant");
		MemoryToolFileSystem lowerRo = lower.asReadOnlySnapshot();

		// Quota allows only root "/" (1 entry) so any upper directory creation fails with IOException
		MemoryToolFileSystem tinyUpper = MemoryToolFileSystem.builder().maxEntryCount(1).build();
		try (OverlayToolFileSystem ov = new OverlayToolFileSystem(tinyUpper, lowerRo)) {
			ov.delete("/whited.txt");
			assertFalse(ov.exists("/whited.txt"));
			assertThrowsIOE(IOException.class, () -> ov.createDirectories("/whited.txt"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower file",
				ov.exists("/whited.txt"));

			ov.delete("/wdir/sub/f.txt");
			ov.delete("/wdir/sub");
			ov.delete("/wdir");
			assertFalse(ov.exists("/wdir"));
			assertThrowsIOE(IOException.class, () -> ov.createDirectories("/wdir/sub"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower dir",
				ov.exists("/wdir"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower descendant",
				ov.exists("/wdir/sub/f.txt"));
		}

		// 2. MemoryFileStore atomic parent-directory rollback on quota failure (no orphan parents left behind)
		MemoryToolFileSystem quotaEntryFs = MemoryToolFileSystem.builder().maxEntryCount(3).build();
		// "/" is 1; "/a/b/c/file.txt" needs 4 new entries (/a, /a/b, /a/b/c, file) -> total 5 > 3
		assertThrowsIOE(IOException.class, () -> quotaEntryFs.putText("/a/b/c/file.txt", "hi"));
		assertFalse("Orphan parent /a must not exist after entry-quota failure", quotaEntryFs.exists("/a"));
		assertEquals(1, quotaEntryFs.getEntryCount());

		MemoryToolFileSystem quotaBytesFs = MemoryToolFileSystem.builder().maxTotalBytes(3L).build();
		assertThrowsIOE(IOException.class, () -> quotaBytesFs.putText("/p/q/big.txt", "12345"));
		assertFalse("Orphan parent /p must not exist after byte-quota failure", quotaBytesFs.exists("/p"));
		assertEquals(1, quotaBytesFs.getEntryCount());

		// 3. MemoryStagingStreams.utf8ByteLength on > 64 ASCII, > 1024 ASCII, > 64 non-ASCII, and chunk-boundary surrogate pair
		char[] ascii2000 = new char[2000];
		Arrays.fill(ascii2000, 'a');
		assertEquals(2000L, MemoryStagingStreams.utf8ByteLength(new String(ascii2000)));
		// Place surrogate pair straddling index 1023..1024 (SCAN_CHUNK_CHARS = 1024)
		char[] straddle = new char[1100];
		Arrays.fill(straddle, 'b');
		straddle[1023] = '\uD83D';
		straddle[1024] = '\uDE00';
		String straddleStr = new String(straddle);
		assertEquals(straddleStr.getBytes(StandardCharsets.UTF_8).length,
			MemoryStagingStreams.utf8ByteLength(straddleStr));

		// 4. NioToolFileSystem trailing-separator parity on exists/delete (chrooted + unjailed) & per-segment drive rejection
		Path dir = tmp.newFolder("nio-round2").toPath();
		Path reg = dir.resolve("regular.txt");
		Files.write(reg, "data".getBytes(StandardCharsets.UTF_8));
		NioToolFileSystem chroot = NioToolFileSystem.chrooted(dir);
		assertTrue(chroot.exists("/regular.txt"));
		assertFalse("exists() on regular file with trailing '/' must return false", chroot.exists("/regular.txt/"));
		assertThrowsIOE(IOException.class, () -> chroot.delete("/regular.txt/"));
		assertTrue("delete() rejection must leave regular file intact", chroot.exists("/regular.txt"));
		assertInvalidPath(() -> {
			try {
				chroot.openInputStream("/sub/C:foo");
			}
			catch (IOException ex) {
				fail("Expected InvalidPathException, got " + ex);
			}
		});
		assertFalse(chroot.exists("/sub/C:foo"));

		NioToolFileSystem unjailed = NioToolFileSystem.of(dir.getFileSystem(), dir);
		assertFalse("unjailed exists() on regular file with trailing '/' must return false", unjailed.exists("regular.txt/"));
		assertThrowsIOE(IOException.class, () -> unjailed.delete("regular.txt/"));
		assertTrue(unjailed.exists("regular.txt"));

		// Invalid non-zip archive file throws IOException cleanly
		assertThrowsIOE(IOException.class, () -> NioToolFileSystem.openZipArchive(reg));

		// Closed ZipFileSystem translates ClosedFileSystemException on createDirectories/openOutputStream/delete
		Path zipFile = dir.resolve("closed.zip");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile))) {
			zos.putNextEntry(new ZipEntry("x.txt"));
			zos.write('x');
			zos.closeEntry();
		}
		FileSystem zfs = FileSystems.newFileSystem(zipFile, (ClassLoader) null);
		NioToolFileSystem writableZipWrapper = NioToolFileSystem.of(zfs, zfs.getPath("/"), false, false);
		zfs.close();
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.createDirectories("/d"));
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.openOutputStream("/a.txt"));
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.delete("/x.txt"));

		// 5. NioAtomicOutputStream error-handling & temp-file cleanup (IOException + unchecked RuntimeException on write/flush/close)
		Path atomicTarget = dir.resolve("atomic-err.bin");
		Path tmp1 = Files.createTempFile(dir, ".antlr-test-", ".tmp");
		NioAtomicOutputStream ioFailStream = new NioAtomicOutputStream(atomicTarget, tmp1, new OutputStream() {
			@Override public void write(int b) throws IOException { throw new IOException("write1-io"); }
			@Override public void write(byte[] b, int off, int len) throws IOException { throw new IOException("writeN-io"); }
			@Override public void flush() throws IOException { throw new IOException("flush-io"); }
			@Override public void close() throws IOException { throw new IOException("close-io"); }
		});
		assertThrowsIOE(IOException.class, () -> ioFailStream.write(1));
		assertThrowsIOE(IOException.class, () -> ioFailStream.write(new byte[2], 0, 2));
		assertThrowsIOE(IOException.class, ioFailStream::flush);
		assertThrowsIOE(IOException.class, ioFailStream::close);
		assertFalse("Temp file must be deleted when delegate.close throws IOException", Files.exists(tmp1));

		Path tmp2 = Files.createTempFile(dir, ".antlr-test-", ".tmp");
		NioAtomicOutputStream rteFailStream = new NioAtomicOutputStream(atomicTarget, tmp2, new OutputStream() {
			@Override public void write(int b) { }
			@Override public void close() { throw new IllegalStateException("close-rte"); }
		});
		try {
			rteFailStream.close();
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertFalse("Temp file must be deleted when delegate.close throws RuntimeException", Files.exists(tmp2));
		}

		// Atomic move success via package-private moveWithFallback
		Path srcMove = Files.createTempFile(dir, ".antlr-move-", ".tmp");
		Files.write(srcMove, "moved".getBytes(StandardCharsets.UTF_8));
		NioAtomicOutputStream.moveWithFallback(srcMove, atomicTarget);
		assertEquals("moved", new String(Files.readAllBytes(atomicTarget), StandardCharsets.UTF_8));
		assertFalse(Files.exists(srcMove));

		// NioSandboxSupport.relativizeChrootedChild with root & trailing path check
		assertEquals("/regular.txt", NioSandboxSupport.relativizeChrootedChild(dir, reg));

		// FastAutoIndentWriter StringBuilderWriter write overloads + flush/close via ST render
		org.antlr.v4.codegen.FastAutoIndentWriter fw = new org.antlr.v4.codegen.FastAutoIndentWriter(new java.io.StringWriter());
		assertEquals(3, fw.write("abc"));
		org.stringtemplate.v4.ST st = new org.stringtemplate.v4.ST("hello\nworld");
		org.antlr.v4.Tool t = new org.antlr.v4.Tool(new String[] { "-o", "/out" }, MemoryToolFileSystem.create());
		Grammar g = new Grammar(t, t.parseGrammarFromString("grammar F; s : 'a' ;"));
		org.antlr.v4.codegen.CodeGenerator cg = new org.antlr.v4.codegen.CodeGenerator(t, g, "Java");
		cg.write(st, "Rendered.java");
		assertEquals("hello" + System.lineSeparator() + "world",
			((MemoryToolFileSystem) t.getFileSystem()).readText("/out/Rendered.java"));
		// Exercise StringBuilderWriter.write(int), write(char[], off, len), and flush() via custom ST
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

		// 6. Close remaining reachable JaCoCo branches across VirtualPathSupport, MemoryFileStore,
		//    MemoryStagingStreams, OverlayIndex, and NioToolFileSystem
		// VirtualPathSupport: clean out.close() on wrapper error, lowercase/non-letter drive check, backslash in fast-path, pop to "/"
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
		assertTrue(VirtualPathSupport.isAbsolute("c:/lower"));
		assertFalse(VirtualPathSupport.isAbsolute("1:/digit"));
		assertEquals("/a/b", VirtualPathSupport.normalize("/", "/a\\b").canonicalPath);
		assertEquals("/", VirtualPathSupport.normalize("/a", "..").canonicalPath);

		// MemoryStagingStreams: trailing high surrogate at end of string + write(str, 0, len) after singleWrite
		assertEquals("a\uD83D".getBytes(StandardCharsets.UTF_8).length, MemoryStagingStreams.utf8ByteLength("a\uD83D"));
		MemoryToolFileSystem extraMem = MemoryToolFileSystem.create();
		try (Writer w = extraMem.openWriter("/multi2.txt", "UTF-8")) {
			w.write("first");
			w.write("second", 0, 6);
		}
		assertEquals("firstsecond", extraMem.readText("/multi2.txt"));

		// MemoryFileStore: putText(..., null), commit when parent deleted / target became dir mid-write, case-insensitive root file
		extraMem.putText("/nullEnc.txt", "abc", null);
		assertEquals("abc", extraMem.readText("/nullEnc.txt"));
		assertFalse(extraMem.isRegularFile("bad\u0000path"));
		extraMem.createDirectories("/vanish");
		Writer orphanW = extraMem.openWriter("/vanish/f.txt", "UTF-8");
		extraMem.delete("/vanish");
		orphanW.write("x");
		assertThrowsIOE(IOException.class, orphanW::close);
		Writer dirRaceW = extraMem.openWriter("/becomesDir", "UTF-8");
		extraMem.createDirectories("/becomesDir");
		dirRaceW.write("x");
		assertThrowsIOE(IOException.class, dirRaceW::close);
		MemoryToolFileSystem ciRoot = MemoryToolFileSystem.builder().caseSensitive(false).build();
		ciRoot.putText("/TopFile.g4", "v1");
		assertTrue(ciRoot.exists("/topfile.g4"));

		// OverlayIndex: upper regular file with trailing slash & upper regular file shadowing lower directory
		MemoryToolFileSystem ovLow = MemoryToolFileSystem.create();
		ovLow.putText("/shadow/child.g4", "low");
		MemoryToolFileSystem ovUp = MemoryToolFileSystem.create();
		ovUp.putText("/shadow", "now-a-file");
		try (OverlayToolFileSystem ovShadow = new OverlayToolFileSystem(ovUp, ovLow.asReadOnlySnapshot())) {
			assertFalse(ovShadow.exists("/shadow/"));
			assertFalse(ovShadow.exists("/shadow/child.g4"));
			assertTrue(ovShadow.exists("/shadow"));
		}

		// NioToolFileSystem: deleting an empty directory WITH trailing slash succeeds
		chroot.createDirectories("/emptyToDel");
		chroot.delete("/emptyToDel/");
		assertFalse(chroot.exists("/emptyToDel"));
	}

	private static void assertThrowsNPE(IoRunnable action) {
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

	private static void assertThrowsIOOBE(IoRunnable action) {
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

	private static void assertInvalidPath(Runnable action) {
		try {
			action.run();
			fail("Expected InvalidPathException");
		}
		catch (InvalidPathException expected) {
			// expected
		}
	}

	private static void assertThrowsIAE(Runnable action) {
		try {
			action.run();
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
	}

	private interface IoRunnable {
		void run() throws IOException;
	}

	private static final class CheckedCloseException extends Exception {
		CheckedCloseException(String message) {
			super(message);
		}
	}

	private static final class FailingCloseFs implements ToolFileSystem, AutoCloseable {
		private final ToolFileSystem delegate;
		private final IOException ioFailure;
		private final CheckedCloseException checkedFailure;

		FailingCloseFs(ToolFileSystem delegate, Exception closeFailure) {
			this.delegate = delegate;
			if (closeFailure instanceof IOException) {
				this.ioFailure = (IOException) closeFailure;
				this.checkedFailure = null;
			}
			else {
				this.ioFailure = null;
				this.checkedFailure = new CheckedCloseException(closeFailure.getMessage());
			}
		}

		@Override public boolean exists(String path) { return delegate.exists(path); }
		@Override public boolean isDirectory(String path) { return delegate.isDirectory(path); }
		@Override public void createDirectories(String path) throws IOException { delegate.createDirectories(path); }
		@Override public InputStream openInputStream(String path) throws IOException { return delegate.openInputStream(path); }
		@Override public OutputStream openOutputStream(String path) throws IOException { return delegate.openOutputStream(path); }
		@Override public String toAbsolutePath(String path) { return delegate.toAbsolutePath(path); }
		@Override
		public void close() throws IOException, CheckedCloseException {
			if (ioFailure != null) {
				throw ioFailure;
			}
			throw checkedFailure;
		}
	}

	private static <T extends IOException> void assertThrowsIOE(Class<T> type, IoRunnable action) {
		try {
			action.run();
			fail("Expected " + type.getSimpleName());
		}
		catch (IOException ex) {
			assertTrue("Expected " + type.getSimpleName() + " but got " + ex.getClass().getName(),
				type.isInstance(ex));
		}
	}

	private static final class ForwardingCloseableFs implements ToolFileSystem, AutoCloseable {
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
