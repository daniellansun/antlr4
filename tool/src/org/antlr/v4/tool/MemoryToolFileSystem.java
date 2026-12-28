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
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe, zero-disk-I/O in-memory implementation of {@link ToolFileSystem}
 * backed by immutable entries, lock-free reads, zero-copy UTF-8 text writes,
 * and configurable memory/entry quotas.
 *
 * <p>Callers typically configure an instance via {@link #create()} or
 * {@link #builder()}, seed input grammars via {@link #putText(String, String)},
 * pass the filesystem to {@link org.antlr.v4.Tool#Tool(String[], ToolFileSystem)},
 * and collect generated artifacts via {@link #snapshotText()} or
 * {@link #snapshotBytes()}.</p>
 *
 * @since 4.13.2.25
 */
public final class MemoryToolFileSystem implements ToolFileSystem, AutoCloseable {

	/**
	 * Default aggregate byte quota ({@code 64 MiB}).
	 */
	public static final long DEFAULT_MAX_TOTAL_BYTES = 64L * 1024L * 1024L;

	/**
	 * Default per-file byte quota ({@code 32 MiB}).
	 */
	public static final long DEFAULT_MAX_FILE_BYTES = 32L * 1024L * 1024L;

	/**
	 * Default maximum entry count ({@code 16,384} entries including directories).
	 */
	public static final int DEFAULT_MAX_ENTRY_COUNT = 16384;

	/**
	 * Fluent builder for {@link MemoryToolFileSystem}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Builder {
		private String workingDirectory = "/";
		private boolean caseSensitive = true;
		private boolean readOnly;
		private long maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
		private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;
		private int maxEntryCount = DEFAULT_MAX_ENTRY_COUNT;

		private Builder() {
		}

		/**
		 * Sets the absolute POSIX working directory (default {@code "/"}).
		 *
		 * @param workingDirectory absolute POSIX working directory
		 * @return {@code this} builder
		 */
		public Builder workingDirectory(String workingDirectory) {
			this.workingDirectory = VirtualPathSupport.normalizeWorkingDirectory(workingDirectory);
			return this;
		}

		/**
		 * Controls path case sensitivity (default {@code true}). When
		 * {@code false}, lookups fold using {@link java.util.Locale#ROOT}.
		 *
		 * @param caseSensitive {@code true} for POSIX case-sensitive lookup
		 * @return {@code this} builder
		 */
		public Builder caseSensitive(boolean caseSensitive) {
			this.caseSensitive = caseSensitive;
			return this;
		}

		/**
		 * Marks the constructed filesystem read-only (default {@code false}).
		 *
		 * @param readOnly {@code true} to reject all mutating operations
		 * @return {@code this} builder
		 */
		public Builder readOnly(boolean readOnly) {
			this.readOnly = readOnly;
			return this;
		}

		/**
		 * Sets the aggregate regular-file byte quota (default {@code 64 MiB}).
		 *
		 * @param maxTotalBytes maximum total bytes (must be {@code >= 0})
		 * @return {@code this} builder
		 */
		public Builder maxTotalBytes(long maxTotalBytes) {
			if (maxTotalBytes < 0L) {
				throw new IllegalArgumentException("maxTotalBytes must be >= 0: " + maxTotalBytes);
			}
			this.maxTotalBytes = maxTotalBytes;
			return this;
		}

		/**
		 * Sets the per-file byte quota (default {@code 32 MiB}).
		 *
		 * @param maxFileBytes maximum single-file bytes (must be {@code >= 0})
		 * @return {@code this} builder
		 */
		public Builder maxFileBytes(long maxFileBytes) {
			if (maxFileBytes < 0L) {
				throw new IllegalArgumentException("maxFileBytes must be >= 0: " + maxFileBytes);
			}
			this.maxFileBytes = maxFileBytes;
			return this;
		}

		/**
		 * Sets the maximum entry count including directories (default {@code 16,384}).
		 *
		 * @param maxEntryCount maximum entries (must be {@code >= 1})
		 * @return {@code this} builder
		 */
		public Builder maxEntryCount(int maxEntryCount) {
			if (maxEntryCount < 1) {
				throw new IllegalArgumentException("maxEntryCount must be >= 1: " + maxEntryCount);
			}
			this.maxEntryCount = maxEntryCount;
			return this;
		}

		/**
		 * Builds a new {@link MemoryToolFileSystem} with the configured options.
		 *
		 * @return the configured filesystem
		 */
		public MemoryToolFileSystem build() {
			return new MemoryToolFileSystem(this);
		}
	}

	private final String workingDirectory;
	private final boolean readOnly;
	private final MemoryFileStore store;

	private MemoryToolFileSystem(Builder builder) {
		this.workingDirectory = builder.workingDirectory;
		this.readOnly = builder.readOnly;
		this.store = new MemoryFileStore(
			builder.caseSensitive, builder.maxTotalBytes, builder.maxFileBytes, builder.maxEntryCount);
		if (!"/".equals(this.workingDirectory)) {
			try {
				this.store.createDirectories(this.workingDirectory);
			}
			catch (IOException ex) {
				throw new IllegalStateException("Failed to initialize working directory: " + this.workingDirectory, ex);
			}
		}
	}

	private MemoryToolFileSystem(String workingDirectory, MemoryFileStore readOnlyStore) {
		this.workingDirectory = workingDirectory;
		this.readOnly = true;
		this.store = readOnlyStore;
	}

	/**
	 * Creates a default writable, case-sensitive {@link MemoryToolFileSystem}
	 * rooted at {@code "/"}.
	 *
	 * @return a new default {@link MemoryToolFileSystem}
	 */
	public static MemoryToolFileSystem create() {
		return builder().build();
	}

	/**
	 * Returns a new {@link Builder} for customizing a {@link MemoryToolFileSystem}.
	 *
	 * @return a fresh {@link Builder}
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns this filesystem's immutable absolute POSIX working directory.
	 *
	 * @return canonical absolute POSIX working directory
	 */
	public String getWorkingDirectory() {
		return workingDirectory;
	}

	/**
	 * Returns {@code true} if path lookups are case-sensitive.
	 *
	 * @return {@code true} when case-sensitive
	 */
	public boolean isCaseSensitive() {
		return store.caseSensitive;
	}

	/**
	 * Returns {@code true} if this filesystem rejects mutating operations.
	 *
	 * @return {@code true} when read-only
	 */
	public boolean isReadOnly() {
		return readOnly;
	}

	/**
	 * Returns the current aggregate regular-file byte usage.
	 *
	 * @return total regular-file bytes currently stored
	 */
	public long getTotalBytes() {
		return store.getTotalBytes();
	}

	/**
	 * Returns the current number of stored entries (files and directories,
	 * including {@code "/"}).
	 *
	 * @return total entry count
	 */
	public int getEntryCount() {
		return store.getEntryCount();
	}

	@Override
	public String toAbsolutePath(String path) {
		return VirtualPathSupport.toAbsolutePath(workingDirectory, path);
	}

	@Override
	public boolean exists(String path) {
		return store.exists(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	@Override
	public boolean isDirectory(String path) {
		return store.isDirectory(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	/**
	 * Returns {@code true} if {@code path} exists and is a regular file.
	 *
	 * @param path file path to probe
	 * @return {@code true} if a regular file exists at {@code path}
	 */
	public boolean isRegularFile(String path) {
		return store.isRegularFile(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	@Override
	public void createDirectories(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		store.createDirectories(VirtualPathSupport.toAbsolutePath(workingDirectory, path));
	}

	@Override
	public InputStream openInputStream(String path) throws IOException {
		return store.openInputStream(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	@Override
	public OutputStream openOutputStream(String path) throws IOException {
		return store.openOutputStream(normalizeWritableFilePath(path));
	}

	@Override
	public Writer openWriter(String path, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(path, "path");
		Charset charset = (encoding != null) ? VirtualPathSupport.resolveCharset(encoding) : null;
		return store.openWriter(normalizeWritableFilePath(path), charset);
	}

	@Override
	public List<String> list(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		return store.list(path, VirtualPathSupport.toAbsolutePath(workingDirectory, path));
	}

	/**
	 * Stores UTF-8 {@code content} at {@code path}, atomically creating any
	 * missing parent directories.
	 *
	 * @param path    target file path
	 * @param content UTF-8 text content
	 * @throws IOException if read-only, target is a directory, or quota is exceeded
	 */
	public void putText(String path, String content) throws IOException {
		Objects.requireNonNull(content, "content");
		store.commitText(normalizeWritableFilePath(path), content, MemoryStagingStreams.utf8ByteLength(content), true);
	}

	/**
	 * Stores {@code content} encoded with {@code encoding} at {@code path},
	 * atomically creating any missing parent directories.
	 *
	 * @param path     target file path
	 * @param content  text content
	 * @param encoding charset name, or {@code null} for UTF-8
	 * @throws IOException if read-only, encoding is invalid, or quota is exceeded
	 */
	public void putText(String path, String content, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(content, "content");
		store.putTextEncoded(normalizeWritableFilePath(path), content, encoding);
	}

	/**
	 * Stores a defensive copy of {@code content} at {@code path}, atomically
	 * creating any missing parent directories.
	 *
	 * @param path    target file path
	 * @param content raw bytes
	 * @throws IOException if read-only, target is a directory, or quota is exceeded
	 */
	public void putBytes(String path, byte[] content) throws IOException {
		Objects.requireNonNull(content, "content");
		byte[] copy = content.length == 0 ? MemoryFileStore.EMPTY_BYTES : content.clone();
		store.commitBytes(normalizeWritableFilePath(path), copy, true);
	}

	/**
	 * Reads {@code path} as a UTF-8 {@link String}.
	 *
	 * @param path file path to read
	 * @return file text content
	 * @throws IOException if absent or a directory
	 */
	public String readText(String path) throws IOException {
		return store.readText(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	/**
	 * Reads {@code path} as a defensive {@code byte[]} copy.
	 *
	 * @param path file path to read
	 * @return fresh copy of the file's bytes
	 * @throws IOException if absent or a directory
	 */
	public byte[] readBytes(String path) throws IOException {
		return store.readBytes(workingDirectory, Objects.requireNonNull(path, "path"));
	}

	/**
	 * Deletes an existing regular file or empty directory at {@code path}.
	 *
	 * @param path entry path to delete
	 * @throws IOException if read-only, root {@code "/"}, absent, or a non-empty directory
	 */
	public void delete(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		store.delete(path, VirtualPathSupport.normalize(workingDirectory, path));
	}

	/**
	 * Returns an unmodifiable sorted map of all regular files decoded as UTF-8 text.
	 *
	 * @return unmodifiable sorted map from canonical path to UTF-8 text
	 */
	public Map<String, String> snapshotText() {
		return store.snapshotText();
	}

	/**
	 * Returns an unmodifiable sorted map of defensive {@code byte[]} copies
	 * for all regular files.
	 *
	 * @return unmodifiable sorted map from canonical path to defensive byte array copy
	 */
	public Map<String, byte[]> snapshotBytes() {
		return store.snapshotBytes();
	}

	/**
	 * Creates an immutable, read-only {@link MemoryToolFileSystem} sharing the
	 * underlying immutable entry records without copying file byte arrays.
	 *
	 * @return read-only snapshot suitable as a shared concurrent lower layer
	 */
	public MemoryToolFileSystem asReadOnlySnapshot() {
		return new MemoryToolFileSystem(workingDirectory, store.copyForReadOnlySnapshot());
	}

	/**
	 * Non-destructive close; leaves stored outputs readable for inspection.
	 */
	@Override
	public void close() {
		// Intentionally non-destructive so generated outputs remain inspectable.
	}

	long getMaxFileBytes() { return store.maxFileBytes; }
	String toKey(String canonicalPath) { return store.toKey(canonicalPath); }
	@Nullable MemoryEntry lookupCanonical(String canonicalPath) { return store.getEntry(canonicalPath); }

	void commitTextDirect(String canonicalPath, String text, long utf8ByteLen) throws IOException {
		ensureWritable(canonicalPath);
		store.commitText(canonicalPath, text, utf8ByteLen, false);
	}

	void commitBytesDirect(String canonicalPath, byte[] bytes) throws IOException {
		ensureWritable(canonicalPath);
		store.commitBytes(canonicalPath, bytes, false);
	}

	private String normalizeWritableFilePath(String path) throws IOException {
		Objects.requireNonNull(path, "path");
		ensureWritable(path);
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
		if (np.trailingSeparator) {
			throw new IOException("Path ends with directory separator: " + path);
		}
		return np.canonicalPath;
	}

	private void ensureWritable(String path) throws AccessDeniedException {
		if (readOnly) {
			throw new AccessDeniedException(path, null, "MemoryToolFileSystem is read-only");
		}
	}
}
