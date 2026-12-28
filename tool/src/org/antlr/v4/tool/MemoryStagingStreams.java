/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared lock-free staging writers, binary staging streams, and exact UTF-8
 * byte-length measurement helpers for {@link MemoryToolFileSystem} and
 * {@link OverlayToolFileSystem}.
 */
final class MemoryStagingStreams {

	private static final int SHORT_ASCII_THRESHOLD = 64;
	private static final int SCAN_CHUNK_CHARS = 1024;
	private static final int ASCII_MAX = 0x7F;
	private static final int ASCII_LIMIT = 0x80;
	private static final int TWO_BYTE_UTF8_MAX = 0x7FF;

	/**
	 * Lock-free single-slot reusable scratch buffer for {@link #utf8ByteLength(String)}.
	 * Holds at most one {@code 2 KiB} {@code char[]} JVM-wide with zero
	 * {@link ThreadLocal} entries and zero ClassLoader pinning.
	 */
	private static final AtomicReference<char[]> SCAN_BUF_CACHE = new AtomicReference<char[]>();

	/** Callback invoked atomically when a {@link MemoryTextWriter} commits on close. */
	interface TextCommitHandler {
		void commitText(String text, long utf8ByteLength) throws IOException;
	}

	/** Callback invoked atomically when a {@link StagingOutputStream} commits on close. */
	interface BytesCommitHandler {
		void commitBytes(byte[] bytes) throws IOException;
	}

	private MemoryStagingStreams() {
	}

	/** Returns {@code true} when {@code charset} is {@code null} or UTF-8. */
	static boolean isUtf8(@Nullable Charset charset) {
		return charset == null || StandardCharsets.UTF_8.equals(charset);
	}

	/**
	 * Computes the exact byte length of {@code text.getBytes(StandardCharsets.UTF_8)}
	 * matching JDK UTF-8 encoding semantics for valid surrogate pairs (+4) and
	 * unpaired surrogates (+1 for {@code '?'}).
	 *
	 * <p>Uses a zero-allocation direct loop for short strings and a pooled
	 * {@code 1024}-char {@link String#getChars} chunk scan for larger strings so
	 * HotSpot C2 checks Compact-String coder once per chunk across JDK 8/17/25
	 * with zero steady-state heap allocation.</p>
	 */
	static long utf8ByteLength(String text) {
		int len = text.length();
		if (len <= SHORT_ASCII_THRESHOLD) {
			for (int i = 0; i < len; i++) {
				if (text.charAt(i) >= ASCII_LIMIT) {
					return utf8ByteLengthNonAscii(text, i, len);
				}
			}
			return len;
		}
		char[] buf = SCAN_BUF_CACHE.getAndSet(null);
		if (buf == null) {
			buf = new char[SCAN_CHUNK_CHARS];
		}
		try {
			int pos = 0;
			while (pos < len) {
				int n = Math.min(SCAN_CHUNK_CHARS, len - pos);
				text.getChars(pos, pos + n, buf, 0);
				if (hasNonAscii(buf, n)) {
					return utf8ByteLengthNonAscii(text, pos, len);
				}
				pos += n;
			}
			return len;
		}
		finally {
			SCAN_BUF_CACHE.lazySet(buf);
		}
	}

	private static boolean hasNonAscii(char[] buf, int n) {
		int j = 0;
		int lim = n - 3;
		int or = 0;
		for (; j < lim; j += 4) {
			or |= buf[j] | buf[j + 1] | buf[j + 2] | buf[j + 3];
		}
		for (; j < n; j++) {
			or |= buf[j];
		}
		return or >= ASCII_LIMIT;
	}

	private static long utf8ByteLengthNonAscii(String text, int startIndex, int len) {
		long bytes = startIndex;
		for (int i = startIndex; i < len; i++) {
			char c = text.charAt(i);
			if (c <= ASCII_MAX) {
				bytes += 1L;
			}
			else if (c <= TWO_BYTE_UTF8_MAX) {
				bytes += 2L;
			}
			else if (Character.isHighSurrogate(c)) {
				if (i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1))) {
					bytes += 4L;
					i++;
				}
				else {
					bytes += 1L;
				}
			}
			else if (Character.isLowSurrogate(c)) {
				bytes += 1L;
			}
			else {
				bytes += 3L;
			}
		}
		return bytes;
	}

	/** Creates a zero-copy single-write UTF-8 staging {@link Writer}. */
	static Writer newTextWriter(String canonicalPath, long maxFileBytes, TextCommitHandler handler) {
		return newTextWriter(VirtualPathSupport.textBufferSize(canonicalPath), maxFileBytes, handler);
	}

	/** Creates a zero-copy single-write UTF-8 staging {@link Writer} with explicit buffer capacity. */
	static Writer newTextWriter(int initialCapacity, long maxFileBytes, TextCommitHandler handler) {
		return new MemoryTextWriter(initialCapacity, maxFileBytes, handler);
	}

	/** Creates a quota-enforcing binary staging {@link OutputStream}. */
	static StagingOutputStream newOutputStream(int initialCapacity, long maxFileBytes, BytesCommitHandler handler) {
		return new StagingOutputStream(initialCapacity, maxFileBytes, handler);
	}

	/**
	 * Opens an abort-safe non-UTF-8 buffered {@link Writer} backed by
	 * {@link StagingOutputStream}.
	 */
	static Writer newNonUtf8Writer(String canonicalPath,
								   Charset charset,
								   long maxFileBytes,
								   BytesCommitHandler bytesHandler) {
		int bufSize = VirtualPathSupport.textBufferSize(canonicalPath);
		StagingOutputStream staging = newOutputStream(bufSize, maxFileBytes, bytesHandler);
		return wrapNonUtf8Writer(staging, charset, bufSize);
	}

	/**
	 * Wraps a {@link StagingOutputStream} with an {@link OutputStreamWriter}
	 * and {@link BufferedWriter}, aborting the staging stream on any secondary
	 * wrapper failure so empty ghost entries are never committed.
	 */
	static Writer wrapNonUtf8Writer(StagingOutputStream staging, Charset charset, int bufSize) {
		try {
			OutputStreamWriter osw = new OutputStreamWriter(staging, charset);
			return new BufferedWriter(osw, bufSize);
		}
		catch (RuntimeException ex) {
			staging.abort();
			try {
				staging.close();
			}
			catch (Exception closeEx) {
				ex.addSuppressed(closeEx);
			}
			throw ex;
		}
	}

	/** Zero-copy single-write / lazy-{@link StringBuilder} UTF-8 staging writer. */
	private static final class MemoryTextWriter extends Writer {
		private final int initialCapacity;
		private final long maxFileBytes;
		private final TextCommitHandler handler;

		private String singleWrite;
		private StringBuilder buffer;
		private long charCount;
		private boolean closed;
		private boolean failed;

		MemoryTextWriter(int initialCapacity, long maxFileBytes, TextCommitHandler handler) {
			this.initialCapacity = initialCapacity;
			this.maxFileBytes = maxFileBytes;
			this.handler = handler;
		}

		@Override
		public void write(int c) throws IOException {
			ensureOpen();
			checkCharQuota(1);
			ensureBuffer(1).append((char) c);
			charCount += 1L;
		}

		@Override
		public void write(char[] cbuf, int off, int len) throws IOException {
			ensureOpen();
			requireArg(cbuf, "cbuf");
			checkRange(off, len, cbuf.length);
			if (len == 0) {
				return;
			}
			checkCharQuota(len);
			ensureBuffer(len).append(cbuf, off, len);
			charCount += len;
		}

		@Override
		public void write(String str) throws IOException {
			ensureOpen();
			requireArg(str, "str");
			int len = str.length();
			if (len == 0) {
				return;
			}
			checkCharQuota(len);
			if (singleWrite == null && buffer == null) {
				singleWrite = str;
			}
			else {
				ensureBuffer(len).append(str);
			}
			charCount += len;
		}

		@Override
		public void write(String str, int off, int len) throws IOException {
			ensureOpen();
			requireArg(str, "str");
			checkRange(off, len, str.length());
			if (len == 0) {
				return;
			}
			checkCharQuota(len);
			if (off == 0 && len == str.length() && singleWrite == null && buffer == null) {
				singleWrite = str;
			}
			else {
				ensureBuffer(len).append(str, off, off + len);
			}
			charCount += len;
		}

		@Override
		public void flush() throws IOException {
			ensureOpen();
		}

		@Override
		public void close() throws IOException {
			if (closed) {
				return;
			}
			closed = true;
			String text;
			try {
				if (failed) {
					return;
				}
				if (buffer != null) {
					text = buffer.toString();
				}
				else if (singleWrite != null) {
					text = singleWrite;
				}
				else {
					text = "";
				}
			}
			finally {
				singleWrite = null;
				buffer = null;
			}
			long byteLen = utf8ByteLength(text);
			if (byteLen > maxFileBytes) {
				throw new IOException("File size " + byteLen + " exceeds maxFileBytes quota " + maxFileBytes);
			}
			handler.commitText(text, byteLen);
		}

		private void ensureOpen() throws IOException {
			if (closed) {
				throw new IOException("Stream closed");
			}
		}

		private void requireArg(Object arg, String name) {
			if (arg == null) {
				failed = true;
				Objects.requireNonNull(arg, name);
			}
		}

		private void checkRange(int off, int len, int totalLen) {
			if (off < 0 || len < 0 || off > totalLen - len) {
				failed = true;
				throw new IndexOutOfBoundsException();
			}
		}

		private void checkCharQuota(int addedChars) throws IOException {
			// Every UTF-16 char encodes to >= 1 UTF-8 byte, so charCount > maxFileBytes
			// always guarantees UTF-8 byte length > maxFileBytes.
			if (addedChars > maxFileBytes - charCount) {
				failed = true;
				throw new IOException("Write exceeds maxFileBytes quota " + maxFileBytes);
			}
		}

		private StringBuilder ensureBuffer(int extraChars) {
			if (buffer == null) {
				int cap = initialCapacity;
				int needed = (singleWrite != null ? singleWrite.length() : 0) + extraChars;
				if (needed > cap) {
					cap = needed;
				}
				buffer = new StringBuilder(cap);
				if (singleWrite != null) {
					buffer.append(singleWrite);
					singleWrite = null;
				}
			}
			return buffer;
		}
	}

	/** Quota-enforcing, fail-safe binary staging stream committing atomically on {@link #close()}. */
	static final class StagingOutputStream extends OutputStream {
		private final long maxFileBytes;
		private final BytesCommitHandler handler;

		private ByteArrayOutputStream baos;
		private long byteCount;
		private boolean closed;
		private boolean failed;

		StagingOutputStream(int initialCapacity, long maxFileBytes, BytesCommitHandler handler) {
			this.maxFileBytes = maxFileBytes;
			this.handler = handler;
			this.baos = new ByteArrayOutputStream(initialCapacity);
		}

		void abort() {
			failed = true;
		}

		@Override
		public void write(int b) throws IOException {
			ensureOpen();
			checkQuota(1);
			baos.write(b);
			byteCount += 1L;
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			ensureOpen();
			if (b == null) {
				failed = true;
				Objects.requireNonNull(b, "b");
			}
			if (off < 0 || len < 0 || off > b.length - len) {
				failed = true;
				throw new IndexOutOfBoundsException();
			}
			if (len == 0) {
				return;
			}
			checkQuota(len);
			baos.write(b, off, len);
			byteCount += len;
		}

		@Override
		public void flush() throws IOException {
			ensureOpen();
		}

		@Override
		public void close() throws IOException {
			if (closed) {
				return;
			}
			closed = true;
			byte[] data;
			try {
				if (failed) {
					return;
				}
				data = baos.toByteArray();
			}
			finally {
				baos = null;
			}
			handler.commitBytes(data);
		}

		private void ensureOpen() throws IOException {
			if (closed) {
				throw new IOException("Stream closed");
			}
		}

		private void checkQuota(int addedBytes) throws IOException {
			if (addedBytes > maxFileBytes - byteCount) {
				failed = true;
				throw new IOException("File size exceeds maxFileBytes quota " + maxFileBytes);
			}
		}
	}
}
