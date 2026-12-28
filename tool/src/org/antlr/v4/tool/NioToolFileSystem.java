/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.ClosedFileSystemException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.ReadOnlyFileSystemException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link java.nio.file.FileSystem}-backed {@link ToolFileSystem} adapter
 * supporting unjailed NIO providers (including host disk, Jimfs, or custom
 * {@code FileSystemProvider}s), POSIX-rooted chrooted sandboxes with
 * component-walk symlink containment, optional atomic sibling-temp-file writes,
 * and read-only JAR/ZIP archive mounts via {@link #openZipArchive(Path)}.
 *
 * <p>Uses {@link java.nio.file.Files} exclusively (zero {@code Path.toFile()},
 * {@code new File(...)}, or {@code Paths.get(...)} calls) so non-default NIO
 * filesystems work seamlessly across OpenJDK 8, 17, and 25.</p>
 *
 * @since 4.13.2.25
 */
public final class NioToolFileSystem implements ToolFileSystem, AutoCloseable {

	private final FileSystem fileSystem;
	private final Path workingDirectory;
	private final Path sandboxRoot;
	private final Path sandboxRootReal;
	private final String virtualWorkingDirectory;
	private final boolean readOnly;
	private final boolean atomicWrites;
	private final boolean closeFileSystemOnClose;
	private final AtomicBoolean closed = new AtomicBoolean(false);

	private NioToolFileSystem(FileSystem fileSystem,
							  Path workingDirectory,
							  @Nullable Path sandboxRoot,
							  String virtualWorkingDirectory,
							  boolean requestedReadOnly,
							  boolean atomicWrites,
							  boolean closeFileSystemOnClose) throws IOException {
		this.fileSystem = Objects.requireNonNull(fileSystem, "fileSystem");
		this.workingDirectory = Objects.requireNonNull(workingDirectory, "workingDirectory").toAbsolutePath().normalize();
		if (this.workingDirectory.getFileSystem() != this.fileSystem) {
			throw new IllegalArgumentException("workingDirectory belongs to a different FileSystem");
		}
		if (sandboxRoot != null) {
			Path normalizedRoot = sandboxRoot.toAbsolutePath().normalize();
			if (normalizedRoot.getFileSystem() != this.fileSystem) {
				throw new IllegalArgumentException("sandboxRoot belongs to a different FileSystem");
			}
			if (!Files.isDirectory(normalizedRoot)) {
				throw new IOException("Sandbox root is not an existing directory: " + sandboxRoot);
			}
			this.sandboxRoot = normalizedRoot;
			this.sandboxRootReal = NioSandboxSupport.resolveRealOrNormalized(normalizedRoot);
			this.virtualWorkingDirectory = VirtualPathSupport.normalizeWorkingDirectory(virtualWorkingDirectory);
		}
		else {
			this.sandboxRoot = null;
			this.sandboxRootReal = null;
			this.virtualWorkingDirectory = "/";
		}
		this.readOnly = requestedReadOnly || this.fileSystem.isReadOnly();
		this.atomicWrites = atomicWrites;
		this.closeFileSystemOnClose = closeFileSystemOnClose && this.fileSystem != FileSystems.getDefault();
	}

	/**
	 * Creates an unjailed {@link NioToolFileSystem} over the default host
	 * {@link FileSystem} capturing the current {@code user.dir} once at creation.
	 *
	 * @return host-backed {@link NioToolFileSystem}
	 */
	public static NioToolFileSystem hostDefault() {
		FileSystem fs = FileSystems.getDefault();
		Path cwd = fs.getPath(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
		return of(fs, cwd);
	}

	/**
	 * Creates a writable unjailed adapter over {@code fileSystem} with an
	 * instance-local {@code workingDirectory} (does not close {@code fileSystem}).
	 *
	 * @param fileSystem       backing NIO filesystem
	 * @param workingDirectory working directory belonging to {@code fileSystem}
	 * @return unjailed {@link NioToolFileSystem}
	 */
	public static NioToolFileSystem of(FileSystem fileSystem, Path workingDirectory) {
		return of(fileSystem, workingDirectory, false, false);
	}

	/**
	 * Creates an unjailed adapter over {@code fileSystem} with configurable
	 * read-only and atomic-write behavior (does not close {@code fileSystem}).
	 *
	 * @param fileSystem       backing NIO filesystem
	 * @param workingDirectory working directory belonging to {@code fileSystem}
	 * @param readOnly         when {@code true}, rejects all mutating operations
	 * @param atomicWrites     when {@code true}, stages writes via sibling temp files + {@code ATOMIC_MOVE}
	 * @return unjailed {@link NioToolFileSystem}
	 */
	public static NioToolFileSystem of(FileSystem fileSystem, Path workingDirectory,
									   boolean readOnly, boolean atomicWrites) {
		try {
			return new NioToolFileSystem(fileSystem, workingDirectory, null, "/", readOnly, atomicWrites, false);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * Creates a writable POSIX-rooted chrooted sandbox mapped strictly onto
	 * existing directory {@code rootDir}.
	 *
	 * @param rootDir existing sandbox root directory
	 * @return writable chrooted {@link NioToolFileSystem}
	 * @throws IOException if {@code rootDir} is not an existing directory
	 */
	public static NioToolFileSystem chrooted(Path rootDir) throws IOException {
		return chrooted(rootDir, false, false);
	}

	/**
	 * Creates a read-only POSIX-rooted chrooted sandbox mapped strictly onto
	 * existing directory {@code rootDir} (ideal as a shared lower layer for
	 * {@link OverlayToolFileSystem}).
	 *
	 * @param rootDir existing sandbox root directory
	 * @return read-only chrooted {@link NioToolFileSystem}
	 * @throws IOException if {@code rootDir} is not an existing directory
	 */
	public static NioToolFileSystem chrootedReadOnly(Path rootDir) throws IOException {
		return chrooted(rootDir, true, false);
	}

	/**
	 * Creates a POSIX-rooted chrooted sandbox mapped onto {@code rootDir} with
	 * explicit read-only and atomic-write settings.
	 *
	 * @param rootDir      existing sandbox root directory
	 * @param readOnly     when {@code true}, rejects all mutations
	 * @param atomicWrites when {@code true}, uses sibling temp files + {@code ATOMIC_MOVE}
	 * @return chrooted {@link NioToolFileSystem}
	 * @throws IOException if {@code rootDir} is not an existing directory
	 */
	public static NioToolFileSystem chrooted(Path rootDir, boolean readOnly, boolean atomicWrites) throws IOException {
		Objects.requireNonNull(rootDir, "rootDir");
		return new NioToolFileSystem(rootDir.getFileSystem(), rootDir, rootDir, "/", readOnly, atomicWrites, false);
	}

	/**
	 * Opens a JAR or ZIP archive at {@code jarPath} as a read-only POSIX-rooted
	 * {@link NioToolFileSystem} owning and closing its backing {@code ZipFileSystem}
	 * on {@link #close()}.
	 *
	 * <p>Uses {@code FileSystems.newFileSystem(jarPath, (ClassLoader) null)} so
	 * concurrent mounts of the same archive never collide in the global ZIP URI
	 * map and paths containing {@code "!/"} are handled safely across JDK 8/17/25.</p>
	 *
	 * @param jarPath path to the JAR or ZIP archive
	 * @return owning read-only {@link NioToolFileSystem}
	 * @throws IOException if the archive cannot be opened
	 */
	public static NioToolFileSystem openZipArchive(Path jarPath) throws IOException {
		Objects.requireNonNull(jarPath, "jarPath");
		FileSystem zipFs = NioSandboxSupport.openZipFileSystem(jarPath);
		try {
			Path root = zipFs.getPath("/");
			return new NioToolFileSystem(zipFs, root, root, "/", true, false, true);
		}
		catch (IOException | RuntimeException ex) {
			try {
				zipFs.close();
			}
			catch (Exception closeEx) {
				ex.addSuppressed(closeEx);
			}
			throw ex;
		}
	}

	/**
	 * Returns {@code true} if this adapter rejects all mutating operations.
	 *
	 * @return {@code true} when read-only
	 */
	public boolean isReadOnly() {
		return readOnly;
	}

	/**
	 * Returns {@code true} if this adapter is chrooted to a sandbox root directory.
	 *
	 * @return {@code true} when chrooted
	 */
	public boolean isChrooted() {
		return sandboxRoot != null;
	}

	/**
	 * Returns {@code true} if writes stage through sibling temp files and
	 * {@code ATOMIC_MOVE}.
	 *
	 * @return {@code true} when atomic writes are enabled
	 */
	public boolean isAtomicWrites() {
		return atomicWrites;
	}

	@Override
	public String resolve(@Nullable String base, String child) {
		return sandboxRoot != null
			? VirtualPathSupport.resolve(base, child)
			: NioSandboxSupport.resolveUnjailed(fileSystem, base, child);
	}

	@Override
	public boolean isAbsolute(String path) {
		if (sandboxRoot != null) {
			return VirtualPathSupport.isAbsolute(path);
		}
		Objects.requireNonNull(path, "path");
		return fileSystem.getPath(path).isAbsolute();
	}

	@Override
	@Nullable
	public String parent(String path) {
		return sandboxRoot != null
			? VirtualPathSupport.parent(path)
			: NioSandboxSupport.parentUnjailed(fileSystem, path);
	}

	@Override
	public String fileName(String path) {
		return sandboxRoot != null
			? VirtualPathSupport.fileName(path)
			: NioSandboxSupport.fileNameUnjailed(fileSystem, path);
	}

	@Override
	public String toAbsolutePath(String path) {
		if (sandboxRoot != null) {
			return VirtualPathSupport.toAbsolutePath(virtualWorkingDirectory, path);
		}
		Objects.requireNonNull(path, "path");
		return NioSandboxSupport.resolveUnjailedPath(fileSystem, workingDirectory, path).toString();
	}

	@Override
	public boolean exists(String path) {
		Objects.requireNonNull(path, "path");
		try {
			Path target = resolvePathChecked(path, false, false);
			if (NioSandboxSupport.endsWithNonRootSeparator(path)) {
				return Files.isDirectory(target);
			}
			return Files.exists(target);
		}
		catch (InvalidPathException | IOException | ClosedFileSystemException ex) {
			return false;
		}
	}

	@Override
	public boolean isDirectory(String path) {
		Objects.requireNonNull(path, "path");
		try {
			return Files.isDirectory(resolvePathChecked(path, false, false));
		}
		catch (InvalidPathException | IOException | ClosedFileSystemException ex) {
			return false;
		}
	}

	@Override
	public void createDirectories(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		try {
			Path target = resolvePathChecked(path, true, false);
			if (Files.isDirectory(target)) {
				return;
			}
			if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Path already exists and is not a directory: " + path);
			}
			Files.createDirectories(target);
		}
		catch (ReadOnlyFileSystemException ex) {
			throw NioSandboxSupport.wrapReadOnly(path, ex);
		}
		catch (ClosedFileSystemException ex) {
			throw NioSandboxSupport.wrapClosed(path, ex);
		}
	}

	@Override
	public InputStream openInputStream(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		try {
			Path target = resolvePathChecked(path, false, true);
			if (Files.isDirectory(target)) {
				throw new IOException("Is a directory: " + path);
			}
			return Files.newInputStream(target);
		}
		catch (NoSuchFileException ex) {
			throw NioSandboxSupport.wrapNotFound(path, ex);
		}
		catch (ClosedFileSystemException ex) {
			throw NioSandboxSupport.wrapClosed(path, ex);
		}
	}

	@Override
	public OutputStream openOutputStream(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		try {
			Path target = resolvePathChecked(path, true, true);
			if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Is a directory: " + path);
			}
			return atomicWrites ? new NioAtomicOutputStream(target) : Files.newOutputStream(target);
		}
		catch (ReadOnlyFileSystemException ex) {
			throw NioSandboxSupport.wrapReadOnly(path, ex);
		}
		catch (ClosedFileSystemException ex) {
			throw NioSandboxSupport.wrapClosed(path, ex);
		}
	}

	@Override
	public Writer openWriter(String path, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(path, "path");
		Charset charset = (encoding != null) ? VirtualPathSupport.resolveCharset(encoding) : null;
		OutputStream out = openOutputStream(path);
		return NioSandboxSupport.wrapWriter(path, out, charset);
	}

	@Override
	public List<String> list(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		try {
			return NioSandboxSupport.listDirectory(resolvePathChecked(path, false, false), sandboxRoot, path);
		}
		catch (ClosedFileSystemException ex) {
			throw NioSandboxSupport.wrapClosed(path, ex);
		}
	}

	/**
	 * Deletes an existing regular file or empty directory at {@code path}.
	 *
	 * @param path entry path to delete
	 * @throws IOException if read-only, root in chrooted mode, symlink target in chrooted mode, or deletion fails
	 */
	public void delete(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		try {
			Path target = resolvePathChecked(path, true, false);
			if (sandboxRoot != null && target.equals(sandboxRoot)) {
				throw new IOException("Cannot delete sandbox root directory");
			}
			if (NioSandboxSupport.endsWithNonRootSeparator(path)
					&& Files.exists(target, LinkOption.NOFOLLOW_LINKS)
					&& !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Path ends with directory separator: " + path);
			}
			if (!fileSystem.isOpen()) {
				throw new ClosedFileSystemException();
			}
			Files.delete(target);
		}
		catch (ReadOnlyFileSystemException ex) {
			throw NioSandboxSupport.wrapReadOnly(path, ex);
		}
		catch (ClosedFileSystemException ex) {
			throw NioSandboxSupport.wrapClosed(path, ex);
		}
	}

	/**
	 * Idempotently closes this adapter, closing the underlying {@link FileSystem}
	 * only when owned by this instance (such as archives opened via
	 * {@link #openZipArchive(Path)}). Never closes {@link FileSystems#getDefault()}.
	 *
	 * @throws IOException if closing the owned {@link FileSystem} fails
	 */
	@Override
	public void close() throws IOException {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		if (closeFileSystemOnClose) {
			fileSystem.close();
		}
	}

	private Path resolvePathChecked(String rawPath, boolean forWriteOrDelete, boolean rejectTrailingSep)
			throws IOException {
		if (sandboxRoot == null) {
			if (rejectTrailingSep && NioSandboxSupport.endsWithNonRootSeparator(rawPath)) {
				throw new IOException("Path ends with directory separator: " + rawPath);
			}
			return NioSandboxSupport.resolveUnjailedPath(fileSystem, workingDirectory, rawPath);
		}
		return NioSandboxSupport.resolveChrooted(
			sandboxRoot, sandboxRootReal, virtualWorkingDirectory, rawPath, forWriteOrDelete, rejectTrailingSep);
	}

	private void ensureWritable(String path) throws AccessDeniedException {
		if (readOnly) {
			throw new AccessDeniedException(path, null, "NioToolFileSystem is read-only");
		}
	}
}
