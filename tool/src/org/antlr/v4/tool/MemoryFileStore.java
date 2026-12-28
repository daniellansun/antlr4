/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Package-private backing store for {@link MemoryToolFileSystem}, managing
 * immutable {@link MemoryEntry} records, lock-free reads, atomic
 * overwrite-delta quotas, and deep-copied read-only snapshots.
 */
final class MemoryFileStore {

	static final byte[] EMPTY_BYTES = new byte[0];
	private static final String IS_A_DIRECTORY_PREFIX = "Is a directory: ";

	final boolean caseSensitive;
	final long maxTotalBytes;
	final long maxFileBytes;
	final int maxEntryCount;

	private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
	private final ConcurrentHashMap<String, MemoryEntry> entries;
	private final MemoryDirectoryIndex directoryIndex;
	private volatile long totalBytes;

	MemoryFileStore(boolean caseSensitive, long maxTotalBytes, long maxFileBytes, int maxEntryCount) {
		this.caseSensitive = caseSensitive;
		this.maxTotalBytes = maxTotalBytes;
		this.maxFileBytes = maxFileBytes;
		this.maxEntryCount = maxEntryCount;
		this.entries = new ConcurrentHashMap<String, MemoryEntry>();
		this.directoryIndex = new MemoryDirectoryIndex();
		this.entries.put("/", MemoryEntry.directory("/"));
	}

	private MemoryFileStore(MemoryFileStore source) {
		this.caseSensitive = source.caseSensitive;
		this.maxTotalBytes = source.maxTotalBytes;
		this.maxFileBytes = source.maxFileBytes;
		this.maxEntryCount = source.maxEntryCount;
		source.lock.readLock().lock();
		try {
			this.entries = new ConcurrentHashMap<String, MemoryEntry>(source.entries);
			this.directoryIndex = source.directoryIndex.deepCopy();
			this.totalBytes = source.totalBytes;
		}
		finally {
			source.lock.readLock().unlock();
		}
	}

	MemoryFileStore copyForReadOnlySnapshot() {
		return new MemoryFileStore(this);
	}

	String toKey(String canonicalPath) {
		return caseSensitive ? canonicalPath : canonicalPath.toLowerCase(Locale.ROOT);
	}

	@Nullable
	MemoryEntry getEntry(String canonicalPath) {
		return entries.get(toKey(canonicalPath));
	}

	long getTotalBytes() {
		return totalBytes;
	}

	int getEntryCount() {
		return entries.size();
	}

	boolean exists(String workingDirectory, String path) {
		try {
			VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
			MemoryEntry entry = entries.get(toKey(np.canonicalPath));
			return entry != null && (!np.trailingSeparator || entry.isDirectory());
		}
		catch (InvalidPathException ex) {
			return false;
		}
	}

	boolean isDirectory(String workingDirectory, String path) {
		try {
			MemoryEntry entry = entries.get(toKey(VirtualPathSupport.toAbsolutePath(workingDirectory, path)));
			return entry != null && entry.isDirectory();
		}
		catch (InvalidPathException ex) {
			return false;
		}
	}

	boolean isRegularFile(String workingDirectory, String path) {
		try {
			VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, path);
			if (np.trailingSeparator) {
				return false;
			}
			MemoryEntry entry = entries.get(toKey(np.canonicalPath));
			return entry != null && !entry.isDirectory();
		}
		catch (InvalidPathException ex) {
			return false;
		}
	}

	InputStream openInputStream(String workingDirectory, String path) throws IOException {
		return new ByteArrayInputStream(requireRegularFile(workingDirectory, path).bytesView());
	}

	String readText(String workingDirectory, String path) throws IOException {
		return requireRegularFile(workingDirectory, path).textView();
	}

	byte[] readBytes(String workingDirectory, String path) throws IOException {
		byte[] view = requireRegularFile(workingDirectory, path).bytesView();
		return view.length == 0 ? EMPTY_BYTES : view.clone();
	}

	OutputStream openOutputStream(final String canonicalPath) throws IOException {
		preflightRegularFileWrite(canonicalPath);
		int hint = VirtualPathSupport.binaryBufferSize(canonicalPath);
		return MemoryStagingStreams.newOutputStream(hint, maxFileBytes, new MemoryStagingStreams.BytesCommitHandler() {
			@Override
			public void commitBytes(byte[] bytes) throws IOException {
				MemoryFileStore.this.commitBytes(canonicalPath, bytes, false);
			}
		});
	}

	Writer openWriter(final String canonicalPath, @Nullable Charset charset) throws IOException {
		preflightRegularFileWrite(canonicalPath);
		if (MemoryStagingStreams.isUtf8(charset)) {
			return MemoryStagingStreams.newTextWriter(canonicalPath, maxFileBytes, new MemoryStagingStreams.TextCommitHandler() {
				@Override
				public void commitText(String text, long utf8ByteLen) throws IOException {
					MemoryFileStore.this.commitText(canonicalPath, text, utf8ByteLen, false);
				}
			});
		}
		return MemoryStagingStreams.newNonUtf8Writer(canonicalPath, charset, maxFileBytes, new MemoryStagingStreams.BytesCommitHandler() {
			@Override
			public void commitBytes(byte[] bytes) throws IOException {
				MemoryFileStore.this.commitBytes(canonicalPath, bytes, false);
			}
		});
	}

	void putTextEncoded(String canonicalPath, String content, @Nullable String encoding) throws IOException {
		if (encoding == null) {
			commitText(canonicalPath, content, MemoryStagingStreams.utf8ByteLength(content), true);
			return;
		}
		Charset charset = VirtualPathSupport.resolveCharset(encoding);
		if (StandardCharsets.UTF_8.equals(charset)) {
			commitText(canonicalPath, content, MemoryStagingStreams.utf8ByteLength(content), true);
			return;
		}
		commitBytes(canonicalPath, content.getBytes(charset), true);
	}

	void createDirectories(String canonicalPath) throws IOException {
		lock.writeLock().lock();
		try {
			int missing = directoryIndex.countMissingDirectories(canonicalPath, this, entries);
			if (missing == 0) {
				return;
			}
			if (missing > maxEntryCount - entries.size()) {
				throw new IOException("Entry count exceeds maxEntryCount quota " + maxEntryCount);
			}
			directoryIndex.createDirectories(canonicalPath, this, entries);
		}
		finally {
			lock.writeLock().unlock();
		}
	}

	void commitText(String canonicalPath, String text, long utf8ByteLen, boolean autoCreateParents)
			throws IOException {
		if (utf8ByteLen > maxFileBytes) {
			throw new IOException("File size " + utf8ByteLen + " exceeds maxFileBytes quota " + maxFileBytes);
		}
		lock.writeLock().lock();
		try {
			commitEntryLocked(canonicalPath, text, null, utf8ByteLen, autoCreateParents);
		}
		finally {
			lock.writeLock().unlock();
		}
	}

	void commitBytes(String canonicalPath, byte[] bytes, boolean autoCreateParents) throws IOException {
		long newSize = bytes.length;
		if (newSize > maxFileBytes) {
			throw new IOException("File size " + newSize + " exceeds maxFileBytes quota " + maxFileBytes);
		}
		lock.writeLock().lock();
		try {
			commitEntryLocked(canonicalPath, null, bytes, newSize, autoCreateParents);
		}
		finally {
			lock.writeLock().unlock();
		}
	}

	void delete(String rawPath, VirtualPathSupport.NormalizedPath np) throws IOException {
		if ("/".equals(np.canonicalPath)) {
			throw new IOException("Cannot delete root directory");
		}
		String key = toKey(np.canonicalPath);
		lock.writeLock().lock();
		try {
			MemoryEntry existing = entries.get(key);
			if (existing == null) {
				throw new NoSuchFileException(rawPath);
			}
			if (existing.isDirectory()) {
				directoryIndex.removeEmptyDirectory(key, rawPath);
			}
			else {
				if (np.trailingSeparator) {
					throw new IOException("Path ends with directory separator: " + rawPath);
				}
				totalBytes -= existing.byteSize;
			}
			entries.remove(key);
			String parent = VirtualPathSupport.parent(existing.canonicalPath);
			directoryIndex.removeChild(toKey(parent != null ? parent : "/"), key);
		}
		finally {
			lock.writeLock().unlock();
		}
	}

	List<String> list(String rawPath, String canonicalDir) throws IOException {
		String dirKey = toKey(canonicalDir);
		lock.readLock().lock();
		try {
			return directoryIndex.listChildren(dirKey, rawPath, entries);
		}
		finally {
			lock.readLock().unlock();
		}
	}

	Map<String, String> snapshotText() {
		TreeMap<String, String> out = new TreeMap<String, String>();
		lock.readLock().lock();
		try {
			for (MemoryEntry entry : entries.values()) {
				if (!entry.isDirectory()) {
					out.put(entry.canonicalPath, entry.textView());
				}
			}
		}
		finally {
			lock.readLock().unlock();
		}
		return Collections.unmodifiableMap(out);
	}

	Map<String, byte[]> snapshotBytes() {
		TreeMap<String, byte[]> out = new TreeMap<String, byte[]>();
		lock.readLock().lock();
		try {
			for (MemoryEntry entry : entries.values()) {
				if (!entry.isDirectory()) {
					byte[] b = entry.bytesView();
					out.put(entry.canonicalPath, b.length == 0 ? EMPTY_BYTES : b.clone());
				}
			}
		}
		finally {
			lock.readLock().unlock();
		}
		return Collections.unmodifiableMap(out);
	}

	private MemoryEntry requireRegularFile(String workingDirectory, String rawPath) throws IOException {
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(workingDirectory, rawPath);
		if (np.trailingSeparator) {
			throw new IOException("Path ends with directory separator: " + rawPath);
		}
		MemoryEntry entry = entries.get(toKey(np.canonicalPath));
		if (entry == null) {
			throw new FileNotFoundException(rawPath);
		}
		if (entry.isDirectory()) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + rawPath);
		}
		return entry;
	}

	private void preflightRegularFileWrite(String canonicalPath) throws IOException {
		if ("/".equals(canonicalPath)) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + canonicalPath);
		}
		String parent = VirtualPathSupport.parent(canonicalPath);
		String parentPath = parent != null ? parent : "/";
		MemoryEntry parentEntry = entries.get(toKey(parentPath));
		if (parentEntry == null || !parentEntry.isDirectory()) {
			throw new IOException("Parent directory does not exist: " + canonicalPath);
		}
		MemoryEntry targetEntry = entries.get(toKey(canonicalPath));
		if (targetEntry != null && targetEntry.isDirectory()) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + canonicalPath);
		}
	}

	private void commitEntryLocked(String canonicalPath,
								   @Nullable String text,
								   @Nullable byte[] bytes,
								   long newSize,
								   boolean autoCreateParents) throws IOException {
		if ("/".equals(canonicalPath)) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + "/");
		}
		String parent = VirtualPathSupport.parent(canonicalPath);
		String parentPath = parent != null ? parent : "/";
		int missingParents = autoCreateParents
			? directoryIndex.countMissingDirectories(parentPath, this, entries)
			: 0;

		String parentKey = toKey(parentPath);
		MemoryEntry parentEntry = entries.get(parentKey);
		if (!autoCreateParents && (parentEntry == null || !parentEntry.isDirectory())) {
			throw new IOException("Parent directory does not exist: " + canonicalPath);
		}

		String key = toKey(canonicalPath);
		MemoryEntry existing = entries.get(key);
		if (existing != null && existing.isDirectory()) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + canonicalPath);
		}
		enforceQuotaLocked(existing, newSize, missingParents);

		if (missingParents > 0) {
			directoryIndex.createDirectories(parentPath, this, entries);
			parentEntry = entries.get(parentKey);
		}
		String finalCanonical = resolveCanonicalPathLocked(canonicalPath, parentEntry, existing);
		MemoryEntry newEntry = (text != null)
			? MemoryEntry.text(finalCanonical, text, newSize)
			: MemoryEntry.bytes(finalCanonical, bytes);
		long prevSize = existing != null ? existing.byteSize : 0L;
		entries.put(key, newEntry);
		totalBytes = totalBytes - prevSize + newEntry.byteSize;
		directoryIndex.addChild(parentKey, key);
	}

	private String resolveCanonicalPathLocked(String canonicalPath,
											  MemoryEntry parentEntry,
											  @Nullable MemoryEntry existing) {
		if (existing != null) {
			return existing.canonicalPath;
		}
		if (caseSensitive) {
			return canonicalPath;
		}
		String leaf = VirtualPathSupport.fileName(canonicalPath);
		return "/".equals(parentEntry.canonicalPath)
			? "/" + leaf
			: parentEntry.canonicalPath + "/" + leaf;
	}

	private void enforceQuotaLocked(@Nullable MemoryEntry existing, long newSize, int missingParents)
			throws IOException {
		long prevSize = existing != null ? existing.byteSize : 0L;
		long delta = newSize - prevSize;
		if (delta > maxTotalBytes - totalBytes) {
			throw new IOException("Total size " + (totalBytes + delta) + " exceeds maxTotalBytes quota " + maxTotalBytes);
		}
		int addedEntries = missingParents + (existing == null ? 1 : 0);
		if (addedEntries > maxEntryCount - entries.size()) {
			throw new IOException("Entry count exceeds maxEntryCount quota " + maxEntryCount);
		}
	}
}
