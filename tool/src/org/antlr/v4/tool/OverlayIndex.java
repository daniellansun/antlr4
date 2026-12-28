/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private whiteout, opaque-directory, and merged-view query engine
 * owned by {@link OverlayToolFileSystem} under its {@code overlayLock}.
 */
final class OverlayIndex {

	static final String IS_A_DIRECTORY_PREFIX = "Is a directory: ";

	private final MemoryToolFileSystem upper;
	private final ToolFileSystem lower;
	private final Set<String> deletedPaths = new HashSet<String>();
	private final Set<String> opaqueDirs = new HashSet<String>();

	OverlayIndex(MemoryToolFileSystem upper, ToolFileSystem lower) {
		this.upper = upper;
		this.lower = lower;
	}

	void clearWhiteout(String canonicalPath) {
		if (!deletedPaths.isEmpty()) {
			deletedPaths.remove(upper.toKey(canonicalPath));
		}
	}

	void recordDeletion(String canonicalPath) {
		String key = upper.toKey(canonicalPath);
		opaqueDirs.remove(key);
		if (lower.exists(canonicalPath)) {
			deletedPaths.add(key);
		}
	}

	void promoteCreatedAncestors(List<String> chain) {
		if (deletedPaths.isEmpty()) {
			return;
		}
		for (int i = 0; i < chain.size(); i++) {
			String anc = chain.get(i);
			MemoryEntry created = upper.lookupCanonical(anc);
			if (created != null && created.isDirectory()) {
				String ancKey = upper.toKey(anc);
				if (deletedPaths.remove(ancKey)) {
					opaqueDirs.add(ancKey);
				}
			}
		}
	}

	void validateWriteTarget(String canonicalPath) throws IOException {
		String parent = VirtualPathSupport.parent(canonicalPath);
		String parentPath = parent != null ? parent : "/";
		for (String cur = parentPath; cur != null; cur = VirtualPathSupport.parent(cur)) {
			MemoryEntry upperAnc = upper.lookupCanonical(cur);
			if ((upperAnc != null && !upperAnc.isDirectory())
					|| (!deletedPaths.isEmpty() && deletedPaths.contains(upper.toKey(cur)))) {
				throw new IOException("Parent directory does not exist: " + canonicalPath);
			}
		}
		if (!isDirectoryMerged(parentPath)) {
			throw new IOException("Parent directory does not exist: " + canonicalPath);
		}
		if (isDirectoryMerged(canonicalPath)) {
			throw new IOException(IS_A_DIRECTORY_PREFIX + canonicalPath);
		}
	}

	boolean existsMerged(String canonicalPath, boolean requireDirectory) {
		MemoryEntry upperEntry = upper.lookupCanonical(canonicalPath);
		if (upperEntry != null) {
			return !requireDirectory || upperEntry.isDirectory();
		}
		if (isMaskedInLower(canonicalPath)) {
			return false;
		}
		return requireDirectory ? lower.isDirectory(canonicalPath) : lower.exists(canonicalPath);
	}

	boolean isDirectoryMerged(String canonicalPath) {
		MemoryEntry upperEntry = upper.lookupCanonical(canonicalPath);
		if (upperEntry != null) {
			return upperEntry.isDirectory();
		}
		return !isMaskedInLower(canonicalPath) && lower.isDirectory(canonicalPath);
	}

	boolean isRegularFileMerged(String canonicalPath) {
		MemoryEntry upperEntry = upper.lookupCanonical(canonicalPath);
		if (upperEntry != null) {
			return !upperEntry.isDirectory();
		}
		return !isMaskedInLower(canonicalPath) && lower.exists(canonicalPath) && !lower.isDirectory(canonicalPath);
	}

	boolean isMaskedInLower(String canonicalPath) {
		if (!deletedPaths.isEmpty() && deletedPaths.contains(upper.toKey(canonicalPath))) {
			return true;
		}
		return hasMaskedAncestor(VirtualPathSupport.parent(canonicalPath));
	}

	boolean hasMaskedAncestor(@Nullable String start) {
		boolean checkSets = !deletedPaths.isEmpty() || !opaqueDirs.isEmpty();
		String cur = start;
		while (cur != null) {
			MemoryEntry upperAnc = upper.lookupCanonical(cur);
			if (upperAnc != null && !upperAnc.isDirectory()) {
				return true;
			}
			if (checkSets) {
				String curKey = upper.toKey(cur);
				if (deletedPaths.contains(curKey) || opaqueDirs.contains(curKey)) {
					return true;
				}
			}
			cur = VirtualPathSupport.parent(cur);
		}
		return false;
	}

	List<String> listMerged(String canonicalDir) throws IOException {
		Map<String, String> merged = new LinkedHashMap<String, String>();
		if (!hasMaskedAncestor(canonicalDir) && lower.isDirectory(canonicalDir)) {
			List<String> lowerChildren = lower.list(canonicalDir);
			for (int i = 0; i < lowerChildren.size(); i++) {
				String child = VirtualPathSupport.toAbsolutePath("/", lowerChildren.get(i));
				String childKey = upper.toKey(child);
				if (!deletedPaths.contains(childKey)) {
					merged.put(childKey, child);
				}
			}
		}
		MemoryEntry upperDir = upper.lookupCanonical(canonicalDir);
		if (upperDir != null && upperDir.isDirectory()) {
			List<String> upperChildren = upper.list(canonicalDir);
			for (int i = 0; i < upperChildren.size(); i++) {
				String child = upperChildren.get(i);
				merged.put(upper.toKey(child), child);
			}
		}
		if (merged.isEmpty()) {
			return Collections.emptyList();
		}
		List<String> sorted = new ArrayList<String>(merged.values());
		Collections.sort(sorted);
		return Collections.unmodifiableList(sorted);
	}
}
