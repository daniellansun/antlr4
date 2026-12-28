/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.nio.charset.StandardCharsets;

/**
 * Immutable regular-file or directory record stored inside {@link MemoryFileStore}.
 *
 * <p>Text entries retain their UTF-8 {@link String} directly and materialize
 * {@link #cachedUtf8Bytes} lazily via a JMM-safe {@code volatile} benign race
 * only when raw bytes are requested.</p>
 */
final class MemoryEntry {

	final String canonicalPath;
	final String utf8Text;
	final byte[] rawBytes;
	final long byteSize;
	private volatile byte[] cachedUtf8Bytes;

	private MemoryEntry(String canonicalPath,
						@Nullable String utf8Text,
						@Nullable byte[] rawBytes,
						long byteSize) {
		this.canonicalPath = canonicalPath;
		this.utf8Text = utf8Text;
		this.rawBytes = rawBytes;
		this.byteSize = byteSize;
	}

	static MemoryEntry directory(String canonicalPath) {
		return new MemoryEntry(canonicalPath, null, null, 0L);
	}

	static MemoryEntry text(String canonicalPath, String text, long utf8ByteLen) {
		return new MemoryEntry(canonicalPath, text, null, utf8ByteLen);
	}

	static MemoryEntry bytes(String canonicalPath, byte[] bytes) {
		return new MemoryEntry(canonicalPath, null, bytes, bytes.length);
	}

	boolean isDirectory() {
		return utf8Text == null && rawBytes == null;
	}

	byte[] bytesView() {
		if (rawBytes != null) {
			return rawBytes;
		}
		byte[] cached = cachedUtf8Bytes;
		if (cached == null) {
			cached = utf8Text.getBytes(StandardCharsets.UTF_8);
			cachedUtf8Bytes = cached;
		}
		return cached;
	}

	String textView() {
		if (utf8Text != null) {
			return utf8Text;
		}
		return new String(rawBytes, StandardCharsets.UTF_8);
	}
}
