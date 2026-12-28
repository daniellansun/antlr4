/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Layered copy-up {@link ToolFileSystem} combining a writable
 * {@link MemoryToolFileSystem} {@code upper} layer with a read-only POSIX-rooted
 * {@code lower} layer (such as a chrooted {@link NioToolFileSystem}, a mounted
 * JAR/ZIP archive, or an immutable {@link MemoryToolFileSystem#asReadOnlySnapshot()}).
 *
 * <p>All writes, directory creations, and whiteout deletions remain isolated in
 * the overlay and {@code upper}; {@code lower} is never mutated. Locking follows
 * a strictly acyclic hierarchy ({@code overlayLock -> upper.store.lock}) with
 * atomic whiteout/opaque-directory reconciliation.</p>
 *
 * @since 4.13.2.25
 */
public final class OverlayToolFileSystem implements ToolFileSystem, AutoCloseable {

	private static final String TRAILING_SEP_PREFIX = "Path ends with directory separator: ";

	private final MemoryToolFileSystem upper;
	private final ToolFileSystem lower;
	private final String workingDirectory;
	private final boolean closeLowerOnClose;
	private final AtomicBoolean closed = new AtomicBoolean(false);
	private final ReentrantReadWriteLock overlayLock = new ReentrantReadWriteLock();
	private final OverlayIndex index;

	/**
	 * Creates an overlay over {@code lower} using {@code upper}'s working
	 * directory without closing {@code lower} on {@link #close()}.
	 *
	 * @param upper writable in-memory upper layer
	 * @param lower read-only POSIX-rooted lower layer
	 */
	public OverlayToolFileSystem(MemoryToolFileSystem upper, ToolFileSystem lower) {
		this(upper, lower, upper != null ? upper.getWorkingDirectory() : "/", false);
	}

	/**
	 * Creates an overlay with explicit {@code workingDirectory} and lower-layer
	 * close ownership.
	 *
	 * @param upper             writable in-memory upper layer
	 * @param lower             read-only POSIX-rooted lower layer
	 * @param workingDirectory  absolute POSIX working directory
	 * @param closeLowerOnClose whether {@link #close()} closes {@code lower} if it implements {@link AutoCloseable}
	 */
	public OverlayToolFileSystem(MemoryToolFileSystem upper,
								 ToolFileSystem lower,
								 String workingDirectory,
								 boolean closeLowerOnClose) {
		this.upper = Objects.requireNonNull(upper, "upper");
		this.lower = Objects.requireNonNull(lower, "lower");
		this.workingDirectory = VirtualPathSupport.normalizeWorkingDirectory(workingDirectory);
		this.closeLowerOnClose = closeLowerOnClose;
		this.index = new OverlayIndex(this.upper, this.lower);
	}

	/**
	 * Returns the writable upper {@link MemoryToolFileSystem}.
	 *
	 * <p>Callers must not mutate the returned instance directly while concurrent
	 * overlay operations are in progress; direct mutations bypass overlay whiteout
	 * and opaque-directory tracking.</p>
	 *
	 * @return writable upper {@link MemoryToolFileSystem}
	 */
	public MemoryToolFileSystem getUpper() {
		return upper;
	}

	/**
	 * Returns the read-only lower {@link ToolFileSystem}.
	 *
	 * @return read-only lower {@link ToolFileSystem}
	 */
	public ToolFileSystem getLower() {
		return lower;
	}

	/**
	 * Returns this overlay's immutable absolute POSIX working directory.
	 *
	 * @return canonical absolute POSIX working directory
	 */
	public String getWorkingDirectory() {
		return workingDirectory;
	}

	@Override
	public String toAbsolutePath(String path) {
		return VirtualPathSupport.toAbsolutePath(workingDirectory, path);
	}

	@Override
	public boolean exists(String path) {
		Objects.requireNonNull(path, "path");
		try {
			VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
			overlayLock.readLock().lock();
			try {
				return index.existsMerged(np.canonicalPath, np.trailingSeparator);
			}
			finally {
				overlayLock.readLock().unlock();
			}
		}
		catch (InvalidPathException ex) {
			return false;
		}
	}

	@Override
	public boolean isDirectory(String path) {
		Objects.requireNonNull(path, "path");
		try {
			String canonical = VirtualPathSupport.toAbsolutePath(workingDirectory, path);
			overlayLock.readLock().lock();
			try {
				return index.isDirectoryMerged(canonical);
			}
			finally {
				overlayLock.readLock().unlock();
			}
		}
		catch (InvalidPathException ex) {
			return false;
		}
	}

	@Override
	public void createDirectories(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureUpperWritable(path);
		String canonical = VirtualPathSupport.toAbsolutePath(workingDirectory, path);
		overlayLock.writeLock().lock();
		try {
			List<String> chain = VirtualPathSupport.ancestorChain(canonical);
			for (int i = 0; i < chain.size(); i++) {
				String anc = chain.get(i);
				if (index.isRegularFileMerged(anc)) {
					throw new FileAlreadyExistsException(anc, null, "Path or ancestor is a regular file");
				}
			}
			try {
				upper.createDirectories(canonical);
			}
			finally {
				index.promoteCreatedAncestors(chain);
			}
		}
		finally {
			overlayLock.writeLock().unlock();
		}
	}

	@Override
	public InputStream openInputStream(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
		if (np.trailingSeparator) {
			throw new IOException(TRAILING_SEP_PREFIX + path);
		}
		boolean readFromUpper;
		overlayLock.readLock().lock();
		try {
			MemoryEntry upperEntry = upper.lookupCanonical(np.canonicalPath);
			if (upperEntry != null) {
				if (upperEntry.isDirectory()) {
					throw new IOException(OverlayIndex.IS_A_DIRECTORY_PREFIX + path);
				}
				readFromUpper = true;
			}
			else if (index.isMaskedInLower(np.canonicalPath)) {
				throw new FileNotFoundException(path);
			}
			else {
				readFromUpper = false;
			}
		}
		finally {
			overlayLock.readLock().unlock();
		}
		return readFromUpper ? upper.openInputStream(np.canonicalPath) : lower.openInputStream(np.canonicalPath);
	}

	@Override
	public OutputStream openOutputStream(String path) throws IOException {
		final String canonical = preflightWrite(path);
		int hint = VirtualPathSupport.binaryBufferSize(canonical);
		return MemoryStagingStreams.newOutputStream(hint, upper.getMaxFileBytes(), new MemoryStagingStreams.BytesCommitHandler() {
			@Override
			public void commitBytes(byte[] bytes) throws IOException {
				commitAtomic(canonical, null, 0L, bytes);
			}
		});
	}

	@Override
	public Writer openWriter(String path, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(path, "path");
		Charset charset = (encoding != null) ? VirtualPathSupport.resolveCharset(encoding) : null;
		final String canonical = preflightWrite(path);
		if (MemoryStagingStreams.isUtf8(charset)) {
			return MemoryStagingStreams.newTextWriter(canonical, upper.getMaxFileBytes(), new MemoryStagingStreams.TextCommitHandler() {
				@Override
				public void commitText(String text, long utf8ByteLen) throws IOException {
					commitAtomic(canonical, text, utf8ByteLen, null);
				}
			});
		}
		return MemoryStagingStreams.newNonUtf8Writer(canonical, charset, upper.getMaxFileBytes(), new MemoryStagingStreams.BytesCommitHandler() {
			@Override
			public void commitBytes(byte[] bytes) throws IOException {
				commitAtomic(canonical, null, 0L, bytes);
			}
		});
	}

	/**
	 * Deletes an existing regular file or empty directory in the merged view,
	 * recording a whiteout if the entry exists in {@code lower}.
	 *
	 * @param path entry path to delete
	 * @throws IOException if read-only, root {@code "/"}, absent, or a non-empty directory
	 */
	public void delete(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureUpperWritable(path);
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
		if ("/".equals(np.canonicalPath)) {
			throw new IOException("Cannot delete root directory");
		}
		overlayLock.writeLock().lock();
		try {
			if (!index.existsMerged(np.canonicalPath, false)) {
				throw new NoSuchFileException(path);
			}
			if (index.isDirectoryMerged(np.canonicalPath)) {
				if (!index.listMerged(np.canonicalPath).isEmpty()) {
					throw new DirectoryNotEmptyException(path);
				}
			}
			else if (np.trailingSeparator) {
				throw new IOException(TRAILING_SEP_PREFIX + path);
			}
			if (upper.lookupCanonical(np.canonicalPath) != null) {
				upper.delete(np.canonicalPath);
			}
			index.recordDeletion(np.canonicalPath);
		}
		finally {
			overlayLock.writeLock().unlock();
		}
	}

	@Override
	public List<String> list(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		String canonical = VirtualPathSupport.toAbsolutePath(workingDirectory, path);
		overlayLock.readLock().lock();
		try {
			if (!index.existsMerged(canonical, false)) {
				throw new NoSuchFileException(path);
			}
			if (!index.isDirectoryMerged(canonical)) {
				throw new IOException("Not a directory: " + path);
			}
			return index.listMerged(canonical);
		}
		finally {
			overlayLock.readLock().unlock();
		}
	}

	/**
	 * Idempotently closes this overlay, closing {@code lower} if configured with
	 * {@code closeLowerOnClose == true} and {@code lower} implements
	 * {@link AutoCloseable}.
	 *
	 * @throws IOException if closing the owned lower layer fails
	 */
	@Override
	public void close() throws IOException {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		if (closeLowerOnClose && lower instanceof AutoCloseable) {
			try {
				((AutoCloseable) lower).close();
			}
			catch (IOException ex) {
				throw ex;
			}
			catch (Exception ex) {
				throw new IOException("Failed to close lower ToolFileSystem", ex);
			}
		}
	}

	private String preflightWrite(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureUpperWritable(path);
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
		if (np.trailingSeparator) {
			throw new IOException(TRAILING_SEP_PREFIX + path);
		}
		if ("/".equals(np.canonicalPath)) {
			throw new IOException(OverlayIndex.IS_A_DIRECTORY_PREFIX + path);
		}
		overlayLock.readLock().lock();
		try {
			index.validateWriteTarget(np.canonicalPath);
		}
		finally {
			overlayLock.readLock().unlock();
		}
		return np.canonicalPath;
	}

	private void commitAtomic(String canonicalPath, @Nullable String text, long utf8ByteLen,
							  @Nullable byte[] bytes) throws IOException {
		overlayLock.writeLock().lock();
		try {
			index.validateWriteTarget(canonicalPath);
			String parent = VirtualPathSupport.parent(canonicalPath);
			String parentPath = parent != null ? parent : "/";
			if (upper.lookupCanonical(parentPath) == null) {
				upper.createDirectories(parentPath);
			}
			if (text != null) {
				upper.commitTextDirect(canonicalPath, text, utf8ByteLen);
			}
			else {
				upper.commitBytesDirect(canonicalPath, bytes);
			}
			index.clearWhiteout(canonicalPath);
		}
		finally {
			overlayLock.writeLock().unlock();
		}
	}

	private void ensureUpperWritable(String path) throws AccessDeniedException {
		if (upper.isReadOnly()) {
			throw new AccessDeniedException(path, null, "Overlay upper layer is read-only");
		}
	}
}
