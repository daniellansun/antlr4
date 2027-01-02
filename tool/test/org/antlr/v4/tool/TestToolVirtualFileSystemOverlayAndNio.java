/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.antlr.v4.tool.TestToolVirtualFileSystem.ForwardingCloseableFs;
import static org.antlr.v4.tool.TestToolVirtualFileSystem.assertInvalidPath;
import static org.antlr.v4.tool.TestToolVirtualFileSystem.assertThrowsIAE;
import static org.antlr.v4.tool.TestToolVirtualFileSystem.assertThrowsIOE;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and security verification suite for {@link OverlayToolFileSystem},
 * {@link OverlayIndex}, {@link NioToolFileSystem}, {@link NioSandboxSupport},
 * and {@link NioAtomicOutputStream}.
 */
public class TestToolVirtualFileSystemOverlayAndNio {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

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

			// Delete dir tree + recreate ancestor promotes to opaqueDirs (prevents lower descendant resurrection)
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
	public void testOverlayEdgeCasesQuotaAtomicityAndShadowing() throws Exception {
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
		assertTrue(ov.exists("/udir/"));
		assertFalse(ov.exists("/file.g4/"));
		assertEquals(Collections.singletonList("/dir/low.g4"), ov.list("/dir"));
		assertThrowsIOE(IOException.class, () -> ov.openInputStream("/file.g4/"));
		assertThrowsIOE(IOException.class, () -> ov.openInputStream("/udir"));
		assertThrowsIOE(IOException.class, () -> ov.openInputStream("/dir"));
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

		// Write .tokens and .interp via openOutputStream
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

		// createDirectories quota failure MUST NOT resurrect whited-out lower files/dirs
		MemoryToolFileSystem qLower = MemoryToolFileSystem.create();
		qLower.putText("/whited.txt", "deleted-file");
		qLower.putText("/wdir/sub/f.txt", "deleted-descendant");
		MemoryToolFileSystem qLowerRo = qLower.asReadOnlySnapshot();
		MemoryToolFileSystem tinyUpper = MemoryToolFileSystem.builder().maxEntryCount(1).build();
		try (OverlayToolFileSystem qov = new OverlayToolFileSystem(tinyUpper, qLowerRo)) {
			qov.delete("/whited.txt");
			assertFalse(qov.exists("/whited.txt"));
			assertThrowsIOE(IOException.class, () -> qov.createDirectories("/whited.txt"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower file",
				qov.exists("/whited.txt"));

			qov.delete("/wdir/sub/f.txt");
			qov.delete("/wdir/sub");
			qov.delete("/wdir");
			assertFalse(qov.exists("/wdir"));
			assertThrowsIOE(IOException.class, () -> qov.createDirectories("/wdir/sub"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower dir",
				qov.exists("/wdir"));
			assertFalse("Quota failure on createDirectories must NOT resurrect whited-out lower descendant",
				qov.exists("/wdir/sub/f.txt"));
		}

		// Upper regular file shadowing lower directory + trailing slash checks
		MemoryToolFileSystem ovLow = MemoryToolFileSystem.create();
		ovLow.putText("/shadow/child.g4", "low");
		MemoryToolFileSystem ovUp = MemoryToolFileSystem.create();
		ovUp.putText("/shadow", "now-a-file");
		try (OverlayToolFileSystem ovShadow = new OverlayToolFileSystem(ovUp, ovLow.asReadOnlySnapshot())) {
			assertFalse(ovShadow.exists("/shadow/"));
			assertFalse(ovShadow.exists("/shadow/child.g4"));
			assertTrue(ovShadow.exists("/shadow"));
			assertThrowsIOE(IOException.class, () -> ovShadow.openOutputStream("/shadow/x.g4"));
		}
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
		assertEquals("class Atomic {}",
			new String(Files.readAllBytes(sandbox.resolve("src/Atomic.java")), StandardCharsets.UTF_8));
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
		assertFalse(zip1.exists("/grammars/Base.g4"));
		assertFalse(zip1.isDirectory("/grammars"));
		assertThrowsIOE(IOException.class, () -> zip1.openInputStream("/grammars/Base.g4"));
		assertThrowsIOE(IOException.class, () -> zip1.list("/grammars"));
	}

	@Test
	public void testNioSandboxSupportAtomicStreamsAndEdgeCases() throws Exception {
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
		try (FileSystem zfs = FileSystems.newFileSystem(zipFile, (ClassLoader) null)) {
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
		assertFalse("unjailed exists() on regular file with trailing '/' must return false",
			unjailed.exists("regular.txt/"));
		assertThrowsIOE(IOException.class, () -> unjailed.delete("regular.txt/"));
		assertTrue(unjailed.exists("regular.txt"));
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

		// Chrooted default factory, trailing-separator parity, per-segment drive rejection, empty-dir delete
		NioToolFileSystem chrootDefault = NioToolFileSystem.chrooted(rootDir);
		assertEquals("/a/b", chrootDefault.resolve("/a", "b"));
		assertTrue(chrootDefault.isAbsolute("/a"));
		assertEquals("/a", chrootDefault.parent("/a/b"));
		assertEquals("b", chrootDefault.fileName("/a/b"));
		assertEquals("/regular.txt", chrootDefault.toAbsolutePath("regular.txt"));
		assertTrue(chrootDefault.exists("/regular.txt"));
		assertFalse("exists() on regular file with trailing '/' must return false",
			chrootDefault.exists("/regular.txt/"));
		assertThrowsIOE(IOException.class, () -> chrootDefault.delete("/regular.txt/"));
		assertTrue("delete() rejection must leave regular file intact", chrootDefault.exists("/regular.txt"));
		assertThrowsIOE(IOException.class, () -> chrootDefault.openInputStream("/regular.txt/"));
		assertInvalidPath(() -> {
			try {
				chrootDefault.openInputStream("/sub/C:foo");
			}
			catch (IOException ex) {
				fail("Expected InvalidPathException, got " + ex);
			}
		});
		assertFalse(chrootDefault.exists("/sub/C:foo"));
		chrootDefault.createDirectories("/emptyToDel");
		chrootDefault.delete("/emptyToDel/");
		assertFalse(chrootDefault.exists("/emptyToDel"));
		chrootDefault.close();

		// Invalid non-zip archive + closed ZipFileSystem mutation translations
		assertThrowsIOE(IOException.class, () -> NioToolFileSystem.openZipArchive(regFile));
		Path closedZip = rootDir.resolve("closed.zip");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(closedZip))) {
			zos.putNextEntry(new ZipEntry("x.txt"));
			zos.write('x');
			zos.closeEntry();
		}
		FileSystem zfsClosed = FileSystems.newFileSystem(closedZip, (ClassLoader) null);
		NioToolFileSystem writableZipWrapper = NioToolFileSystem.of(zfsClosed, zfsClosed.getPath("/"), false, false);
		zfsClosed.close();
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.createDirectories("/d"));
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.openOutputStream("/a.txt"));
		assertThrowsIOE(IOException.class, () -> writableZipWrapper.delete("/x.txt"));

		// Atomic writer abort & NioAtomicOutputStream error-handling / temp-file cleanup
		NioToolFileSystem chrootAtomic = NioToolFileSystem.chrooted(rootDir, false, true);
		try {
			chrootAtomic.openWriter("/aborted.tokens", "x-JISAutoDetect");
			fail("Expected UnsupportedOperationException for decode-only charset");
		}
		catch (UnsupportedOperationException expected) {
			assertFalse(chrootAtomic.exists("/aborted.tokens"));
		}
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

		Path atomicTarget = rootDir.resolve("atomic-err.bin");
		Path tmp1 = Files.createTempFile(rootDir, ".antlr-test-", ".tmp");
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

		Path tmp2 = Files.createTempFile(rootDir, ".antlr-test-", ".tmp");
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

		Path srcMove = Files.createTempFile(rootDir, ".antlr-move-", ".tmp");
		Files.write(srcMove, "moved".getBytes(StandardCharsets.UTF_8));
		NioAtomicOutputStream.moveWithFallback(srcMove, atomicTarget);
		assertEquals("moved", new String(Files.readAllBytes(atomicTarget), StandardCharsets.UTF_8));
		assertFalse(Files.exists(srcMove));

		// NioSandboxSupport direct helper checks
		assertFalse(NioSandboxSupport.endsWithNonRootSeparator("/"));
		assertTrue(NioSandboxSupport.endsWithNonRootSeparator("a\\"));
		assertTrue(NioSandboxSupport.wrapReadOnly("/ro", new java.nio.file.ReadOnlyFileSystemException())
			instanceof AccessDeniedException);
		assertEquals(rootDir.toRealPath(), NioSandboxSupport.resolveRealOrNormalized(rootDir));
		assertEquals("/regular.txt", NioSandboxSupport.relativizeChrootedChild(rootDir, regFile));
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
}
