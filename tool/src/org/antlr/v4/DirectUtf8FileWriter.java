/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Single-buffer direct ASCII file {@link Writer} backed by a
 * {@link FileOutputStream} for ASCII-compatible charsets ({@code UTF-8},
 * {@code US-ASCII}, {@code ISO-8859-1}), lazily promoting to a standard
 * {@link OutputStreamWriter} on the first non-ASCII character.
 *
 * <p>Eliminates triple buffering ({@code BufferedWriter} &rarr;
 * {@code OutputStreamWriter}/{@code StreamEncoder} &rarr;
 * {@code BufferedOutputStream}) and avoids per-file {@code StreamEncoder} /
 * {@code CharsetEncoder} instantiation and {@code char[]} transcoding on
 * pure-ASCII generated recognizers, {@code .tokens}, and {@code .interp} files
 * while remaining byte-for-byte identical to {@link OutputStreamWriter} on all
 * Unicode code points and charsets.</p>
 */
final class DirectUtf8FileWriter extends Writer {
	private static final int BULK_THRESHOLD = 128;
	private static final int BULK_CHUNK_CHARS = 65536;
	private static final byte[] MIN_INT_BYTES = {
		'-', '2', '1', '4', '7', '4', '8', '3', '6', '4', '8'
	};

	private final FileOutputStream fos;
	private final Charset charset;
	private final byte[] buf;
	private int pos;
	private Writer fallback;
	private boolean closed;

	private DirectUtf8FileWriter(FileOutputStream fos, Charset charset, int bufSize) {
		this.fos = fos;
		this.charset = charset;
		this.buf = new byte[Math.max(1024, bufSize)];
	}

	/**
	 * Opens a direct ASCII-fast-path {@link Writer} when {@code charset} (or
	 * the platform default when {@code null}) is ASCII-compatible, or returns
	 * a standard buffered {@link OutputStreamWriter} otherwise.
	 *
	 * @param fos already-opened destination file output stream
	 * @param charset explicit target charset, or {@code null} for platform default
	 * @param bufSize byte buffer size hint
	 * @return ready-to-write {@link Writer} owning {@code fos}
	 */
	static Writer open(FileOutputStream fos, @Nullable Charset charset, int bufSize) {
		Charset effective = charset != null ? charset : Charset.defaultCharset();
		if (isAsciiCompatible(effective)) {
			return new DirectUtf8FileWriter(fos, effective, bufSize);
		}
		BufferedOutputStream bos = new BufferedOutputStream(fos, bufSize);
		return new BufferedWriter(new OutputStreamWriter(bos, effective), 8192);
	}

	private static boolean isAsciiCompatible(Charset cs) {
		return StandardCharsets.UTF_8.equals(cs)
			|| StandardCharsets.US_ASCII.equals(cs)
			|| StandardCharsets.ISO_8859_1.equals(cs);
	}

	@Override
	public void write(int c) throws IOException {
		ensureOpen();
		if (fallback != null) {
			fallback.write(c);
			return;
		}
		char ch = (char) c;
		if ((ch & ~0x7F) != 0) {
			promoteToFallback().write(c);
			return;
		}
		if (pos == buf.length) {
			flushBuf();
		}
		buf[pos++] = (byte) ch;
	}

	@Override
	public void write(char[] cbuf, int off, int len) throws IOException {
		ensureOpen();
		Objects.requireNonNull(cbuf, "cbuf");
		if (off < 0 || len < 0 || off > cbuf.length - len) {
			throw new IndexOutOfBoundsException();
		}
		if (len == 0) {
			return;
		}
		if (fallback != null) {
			fallback.write(cbuf, off, len);
			return;
		}
		int i = off;
		final int end = off + len;
		final byte[] b = this.buf;
		final int cap = b.length;
		while (i < end) {
			int avail = cap - pos;
			if (avail == 0) {
				flushBuf();
				avail = cap;
			}
			int limit = Math.min(end, i + avail);
			int p = pos;
			while (i < limit) {
				char c = cbuf[i];
				if ((c & ~0x7F) != 0) {
					pos = p;
					promoteToFallback().write(cbuf, i, end - i);
					return;
				}
				b[p++] = (byte) c;
				i++;
			}
			pos = p;
		}
	}

	@Override
	public void write(String str, int off, int len) throws IOException {
		ensureOpen();
		Objects.requireNonNull(str, "str");
		if (off < 0 || len < 0 || off > str.length() - len) {
			throw new IndexOutOfBoundsException();
		}
		if (len == 0) {
			return;
		}
		if (fallback != null) {
			fallback.write(str, off, len);
			return;
		}
		if (len >= BULK_THRESHOLD) {
			writeBulkChunked(str, off, off + len);
			return;
		}
		writeAsciiString(str, off, off + len);
	}

	@Override
	public Writer append(CharSequence csq) throws IOException {
		CharSequence s = csq != null ? csq : "null";
		return append(s, 0, s.length());
	}

	@Override
	public Writer append(CharSequence csq, int start, int end) throws IOException {
		ensureOpen();
		CharSequence s = csq != null ? csq : "null";
		if (start < 0 || end < start || end > s.length()) {
			throw new IndexOutOfBoundsException();
		}
		int len = end - start;
		if (len == 0) {
			return this;
		}
		if (fallback != null) {
			fallback.append(s, start, end);
			return this;
		}
		if (len >= BULK_THRESHOLD && (s instanceof String || s instanceof StringBuilder)) {
			writeBulkChunked(s, start, end);
			return this;
		}
		if (s instanceof String) {
			writeAsciiString((String) s, start, end);
			return this;
		}
		writeAsciiSequence(s, start, end);
		return this;
	}

	/**
	 * Writes the decimal ASCII representation of {@code value} without
	 * allocating a temporary {@link String}.
	 *
	 * @param value integer value to write
	 * @throws IOException if flushing to the underlying file fails
	 */
	void writeInt(int value) throws IOException {
		ensureOpen();
		if (fallback != null) {
			fallback.write(Integer.toString(value));
			return;
		}
		if (buf.length - pos < 12) {
			flushBuf();
		}
		pos = putInt(buf, pos, value);
	}

	/**
	 * Writes {@code values} formatted as {@code [v0, v1, ...]} directly into
	 * the byte buffer in a single loop, avoiding per-element virtual calls and
	 * intermediate {@link String} allocations on {@code .interp} emission.
	 *
	 * @param values serialized ATN integers to format
	 * @throws IOException if flushing to the underlying file fails
	 */
	void writeBracketedInts(int[] values) throws IOException {
		ensureOpen();
		final int n = values.length;
		if (fallback != null) {
			fallback.write('[');
			if (n > 0) {
				fallback.write(Integer.toString(values[0]));
				for (int i = 1; i < n; i++) {
					fallback.write(", ");
					fallback.write(Integer.toString(values[i]));
				}
			}
			fallback.write(']');
			return;
		}
		final byte[] b = this.buf;
		final int cap = b.length;
		int p = pos;
		if (cap - p < 14) {
			pos = p;
			flushBuf();
			p = 0;
		}
		b[p++] = '[';
		if (n > 0) {
			p = putInt(b, p, values[0]);
			for (int i = 1; i < n; i++) {
				if (cap - p < 14) {
					fos.write(b, 0, p);
					p = 0;
				}
				b[p++] = ',';
				b[p++] = ' ';
				p = putInt(b, p, values[i]);
			}
		}
		if (p == cap) {
			fos.write(b, 0, p);
			p = 0;
		}
		b[p++] = ']';
		pos = p;
	}

	private static int putInt(byte[] b, int p, int value) {
		if (value == Integer.MIN_VALUE) {
			System.arraycopy(MIN_INT_BYTES, 0, b, p, MIN_INT_BYTES.length);
			return p + MIN_INT_BYTES.length;
		}
		if (value < 0) {
			b[p++] = '-';
			value = -value;
		}
		if (value < 10) {
			b[p++] = (byte) ('0' + value);
			return p;
		}
		int start = p;
		int v = value;
		while (v > 0) {
			int q = v / 10;
			b[p++] = (byte) ('0' + (v - q * 10));
			v = q;
		}
		for (int lo = start, hi = p - 1; lo < hi; lo++, hi--) {
			byte tmp = b[lo];
			b[lo] = b[hi];
			b[hi] = tmp;
		}
		return p;
	}

	@Override
	public void flush() throws IOException {
		ensureOpen();
		if (fallback != null) {
			fallback.flush();
		}
		else {
			flushBuf();
		}
	}

	@Override
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		if (fallback != null) {
			fallback.close();
			return;
		}
		try {
			flushBuf();
		}
		finally {
			fos.close();
		}
	}

	private void writeBulkChunked(CharSequence s, int start, int end) throws IOException {
		flushBuf();
		int bodyEnd = end;
		boolean trailingHighSurrogate = Character.isHighSurrogate(s.charAt(end - 1));
		if (trailingHighSurrogate) {
			bodyEnd--;
		}
		final boolean isString = s instanceof String;
		int i = start;
		while (i < bodyEnd) {
			int chunkEnd = Math.min(bodyEnd, i + BULK_CHUNK_CHARS);
			if (chunkEnd < bodyEnd && chunkEnd > i + 1 && Character.isHighSurrogate(s.charAt(chunkEnd - 1))) {
				chunkEnd--;
			}
			String chunk;
			if (isString) {
				String str = (String) s;
				chunk = (i == 0 && chunkEnd == str.length()) ? str : str.substring(i, chunkEnd);
			}
			else {
				chunk = ((StringBuilder) s).substring(i, chunkEnd);
			}
			fos.write(chunk.getBytes(charset));
			i = chunkEnd;
		}
		if (trailingHighSurrogate) {
			promoteToFallback().write(s.charAt(bodyEnd));
		}
	}

	private void writeAsciiString(String s, int start, int end) throws IOException {
		int i = start;
		final byte[] b = this.buf;
		final int cap = b.length;
		while (i < end) {
			int avail = cap - pos;
			if (avail == 0) {
				flushBuf();
				avail = cap;
			}
			int limit = Math.min(end, i + avail);
			int p = pos;
			while (i < limit) {
				char c = s.charAt(i);
				if ((c & ~0x7F) != 0) {
					pos = p;
					promoteToFallback().write(s, i, end - i);
					return;
				}
				b[p++] = (byte) c;
				i++;
			}
			pos = p;
		}
	}

	private void writeAsciiSequence(CharSequence s, int start, int end) throws IOException {
		int i = start;
		final byte[] b = this.buf;
		final int cap = b.length;
		while (i < end) {
			int avail = cap - pos;
			if (avail == 0) {
				flushBuf();
				avail = cap;
			}
			int limit = Math.min(end, i + avail);
			int p = pos;
			while (i < limit) {
				char c = s.charAt(i);
				if ((c & ~0x7F) != 0) {
					pos = p;
					promoteToFallback().append(s, i, end);
					return;
				}
				b[p++] = (byte) c;
				i++;
			}
			pos = p;
		}
	}

	private Writer promoteToFallback() throws IOException {
		flushBuf();
		BufferedOutputStream bos = new BufferedOutputStream(fos, buf.length);
		fallback = new BufferedWriter(new OutputStreamWriter(bos, charset), 8192);
		return fallback;
	}

	private void flushBuf() throws IOException {
		if (pos > 0) {
			fos.write(buf, 0, pos);
			pos = 0;
		}
	}

	private void ensureOpen() throws IOException {
		if (closed) {
			throw new IOException("Stream closed");
		}
	}
}
