/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Package-private directory-tree index owned by {@link MemoryFileStore} under
 * its {@code ReentrantReadWriteLock}, maintaining normalized direct-child sets
 * for deterministic directory listing, non-empty delete checks, and atomic
 * directory creation.
 */
final class MemoryDirectoryIndex {

	private final Map<String, Set<String>> childrenByDir;

	MemoryDirectoryIndex() {
		this.childrenByDir = new HashMap<String, Set<String>>();
		this.childrenByDir.put("/", new HashSet<String>());
	}

	private MemoryDirectoryIndex(MemoryDirectoryIndex source) {
		this.childrenByDir = new HashMap<String, Set<String>>(source.childrenByDir.size() * 2);
		for (Map.Entry<String, Set<String>> e : source.childrenByDir.entrySet()) {
			this.childrenByDir.put(e.getKey(), new HashSet<String>(e.getValue()));
		}
	}

	MemoryDirectoryIndex deepCopy() {
		return new MemoryDirectoryIndex(this);
	}

	void addChild(String parentKey, String childKey) {
		Set<String> children = childrenByDir.get(parentKey);
		if (children != null) {
			children.add(childKey);
		}
	}

	void removeChild(String parentKey, String childKey) {
		Set<String> children = childrenByDir.get(parentKey);
		if (children != null) {
			children.remove(childKey);
		}
	}

	void removeEmptyDirectory(String dirKey, String rawPath) throws IOException {
		Set<String> children = childrenByDir.get(dirKey);
		if (children != null && !children.isEmpty()) {
			throw new DirectoryNotEmptyException(rawPath);
		}
		childrenByDir.remove(dirKey);
	}

	List<String> listChildren(String dirKey,
							  String rawPath,
							  ConcurrentHashMap<String, MemoryEntry> entries) throws IOException {
		MemoryEntry dirEntry = entries.get(dirKey);
		if (dirEntry == null) {
			throw new NoSuchFileException(rawPath);
		}
		if (!dirEntry.isDirectory()) {
			throw new IOException("Not a directory: " + rawPath);
		}
		Set<String> childKeys = childrenByDir.get(dirKey);
		if (childKeys == null || childKeys.isEmpty()) {
			return Collections.emptyList();
		}
		List<String> result = new ArrayList<String>(childKeys.size());
		for (String childKey : childKeys) {
			MemoryEntry child = entries.get(childKey);
			if (child != null) {
				result.add(child.canonicalPath);
			}
		}
		Collections.sort(result);
		return Collections.unmodifiableList(result);
	}

	int countMissingDirectories(String canonicalPath,
								MemoryFileStore store,
								ConcurrentHashMap<String, MemoryEntry> entries) throws IOException {
		if ("/".equals(canonicalPath)) {
			return 0;
		}
		List<String> segments = VirtualPathSupport.splitCanonicalSegments(canonicalPath);
		int missing = 0;
		String currentCanonical = "/";
		for (int i = 0; i < segments.size(); i++) {
			String seg = segments.get(i);
			currentCanonical = "/".equals(currentCanonical) ? "/" + seg : currentCanonical + "/" + seg;
			MemoryEntry existing = entries.get(store.toKey(currentCanonical));
			if (existing == null) {
				missing += segments.size() - i;
				break;
			}
			if (!existing.isDirectory()) {
				throw new FileAlreadyExistsException(existing.canonicalPath, null, "Ancestor is a regular file");
			}
		}
		return missing;
	}

	void createDirectories(String canonicalPath,
						   MemoryFileStore store,
						   ConcurrentHashMap<String, MemoryEntry> entries) {
		List<String> segments = VirtualPathSupport.splitCanonicalSegments(canonicalPath);
		String currentCanonical = "/";
		String currentKey = "/";
		for (int i = 0; i < segments.size(); i++) {
			String seg = segments.get(i);
			String nextCanonical = "/".equals(currentCanonical) ? "/" + seg : currentCanonical + "/" + seg;
			String nextKey = store.toKey(nextCanonical);
			MemoryEntry existing = entries.get(nextKey);
			if (existing == null) {
				entries.put(nextKey, MemoryEntry.directory(nextCanonical));
				childrenByDir.put(nextKey, new HashSet<String>());
				childrenByDir.get(currentKey).add(nextKey);
				currentCanonical = nextCanonical;
				currentKey = nextKey;
			}
			else {
				currentCanonical = existing.canonicalPath;
				currentKey = nextKey;
			}
		}
	}
}
