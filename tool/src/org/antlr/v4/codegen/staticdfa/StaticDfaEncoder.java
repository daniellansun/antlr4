/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Zigzag-LEB128 + RLE binary writer and 4-aligned {@code 65,532}-byte Base64
 * segmenter for opt-in {@code EF9} AOT static lexer and parser DFA blobs.
 *
 * <p>Each Base64 segment encodes at most {@value #MAX_RAW_BYTES_PER_SEGMENT}
 * raw bytes ({@code 16,383 * 3 == 49,149 B -> 65,532} ASCII Base64 chars, an
 * exact multiple of 4 strictly below the JVM {@code 65,535}-byte
 * {@code CONSTANT_Utf8} limit), enabling zero-concatenation streaming decode
 * in {@code StaticLexerDfaDecoder} and {@code StaticParserDfaDecoder}.</p>
 *
 * @since 4.13.2.25
 */
public final class StaticDfaEncoder {

	/**
	 * Maximum Base64 characters per Java string constant ({@code 4 * 16,383}).
	 *
	 * @since 4.13.2.25
	 */
	public static final int MAX_BASE64_SEGMENT_CHARS = 65532;

	/**
	 * Raw byte chunk producing exactly {@link #MAX_BASE64_SEGMENT_CHARS} Base64 chars.
	 *
	 * @since 4.13.2.25
	 */
	public static final int MAX_RAW_BYTES_PER_SEGMENT = (MAX_BASE64_SEGMENT_CHARS / 4) * 3;

	/**
	 * Default per-mode lexer / parser AOT binary blob budget (128 KiB).
	 *
	 * @since 4.13.2.25
	 */
	public static final int MAX_BLOB_BYTES = 128 * 1024;

	private final ByteArrayOutputStream out;

	/**
	 * Creates a new binary encoder with at least {@code 64} bytes initial capacity.
	 *
	 * @param initialCapacity initial byte buffer capacity hint
	 * @since 4.13.2.25
	 */
	public StaticDfaEncoder(int initialCapacity) {
		this.out = new ByteArrayOutputStream(Math.max(64, initialCapacity));
	}

	/**
	 * Returns the number of bytes written to this encoder so far.
	 *
	 * @return encoded byte count
	 * @since 4.13.2.25
	 */
	public int size() {
		return out.size();
	}

	/**
	 * Appends the low 8 bits of {@code b}.
	 *
	 * @param b byte value to write
	 * @since 4.13.2.25
	 */
	public void writeByte(int b) {
		out.write(b & 0xFF);
	}

	/**
	 * Appends {@code len} raw bytes starting at {@code data[off]}.
	 *
	 * @param data source byte array
	 * @param off starting index in {@code data}
	 * @param len number of bytes to write
	 * @since 4.13.2.25
	 */
	public void writeBytes(byte[] data, int off, int len) {
		out.write(data, off, len);
	}

	/**
	 * Appends an unsigned 32-bit integer encoded as LEB128 varint.
	 *
	 * @param v unsigned 32-bit value
	 * @since 4.13.2.25
	 */
	public void writeUInt(int v) {
		int cur = v;
		while ((cur & ~0x7F) != 0) {
			out.write((cur & 0x7F) | 0x80);
			cur >>>= 7;
		}
		out.write(cur);
	}

	/**
	 * Appends a signed 32-bit integer encoded via zigzag + LEB128 varint.
	 *
	 * @param v signed 32-bit value
	 * @since 4.13.2.25
	 */
	public void writeSInt(int v) {
		writeUInt((v << 1) ^ (v >> 31));
	}

	/**
	 * Appends an unsigned 64-bit integer encoded as LEB128 varint.
	 *
	 * @param v unsigned 64-bit value
	 * @since 4.13.2.25
	 */
	public void writeULong(long v) {
		long cur = v;
		while ((cur & ~0x7FL) != 0L) {
			out.write((int) ((cur & 0x7FL) | 0x80L));
			cur >>>= 7;
		}
		out.write((int) cur);
	}

	/**
	 * Run-length encodes {@code data[off .. off + len)} matching
	 * {@code StaticParserDfaDecoder.readRleBytes}: header bit 0 = {@code 0} for
	 * runs of {@code (hdr >>> 1) + 1} identical bytes, or {@code 1} for literal
	 * slices.
	 *
	 * @param data source byte array
	 * @param off starting index in {@code data}
	 * @param len number of bytes to encode
	 * @since 4.13.2.25
	 */
	public void writeRleBytes(byte[] data, int off, int len) {
		int i = 0;
		while (i < len) {
			byte cur = data[off + i];
			int run = 1;
			while (i + run < len && data[off + i + run] == cur) {
				run++;
			}
			if (run >= 3) {
				writeUInt((run - 1) << 1);
				writeByte(cur);
				i += run;
			}
			else {
				int litStart = i;
				i += run;
				while (i < len) {
					byte c = data[off + i];
					int nextRun = 1;
					while (i + nextRun < len && data[off + i + nextRun] == c) {
						nextRun++;
					}
					if (nextRun >= 3) {
						break;
					}
					i += nextRun;
				}
				int litLen = i - litStart;
				writeUInt(((litLen - 1) << 1) | 1);
				writeBytes(data, off + litStart, litLen);
			}
		}
	}

	/**
	 * Run-length encodes {@code data[off .. off + len)} matching
	 * {@code StaticParserDfaDecoder.readRleShortsInto}.
	 *
	 * @param data source short array
	 * @param off starting index in {@code data}
	 * @param len number of shorts to encode
	 * @since 4.13.2.25
	 */
	public void writeRleShorts(short[] data, int off, int len) {
		int i = 0;
		while (i < len) {
			short cur = data[off + i];
			int run = 1;
			while (i + run < len && data[off + i + run] == cur) {
				run++;
			}
			if (run >= 3) {
				writeUInt((run - 1) << 1);
				writeSInt(cur);
				i += run;
			}
			else {
				int litStart = i;
				i += run;
				while (i < len) {
					short c = data[off + i];
					int nextRun = 1;
					while (i + nextRun < len && data[off + i + nextRun] == c) {
						nextRun++;
					}
					if (nextRun >= 3) {
						break;
					}
					i += nextRun;
				}
				int litLen = i - litStart;
				writeUInt(((litLen - 1) << 1) | 1);
				for (int k = 0; k < litLen; k++) {
					writeSInt(data[off + litStart + k]);
				}
			}
		}
	}

	/**
	 * Returns a copy of all bytes written to this encoder.
	 *
	 * @return encoded payload bytes
	 * @since 4.13.2.25
	 */
	public byte[] toByteArray() {
		return out.toByteArray();
	}

	/**
	 * Splits {@code raw} into 4-aligned Base64 segments each at most
	 * {@link #MAX_BASE64_SEGMENT_CHARS} characters long.
	 *
	 * @param raw raw binary payload
	 * @return list of Base64 string segments
	 * @since 4.13.2.25
	 */
	public static List<String> toBase64Segments(byte[] raw) {
		List<String> segments = new ArrayList<String>((raw.length / MAX_RAW_BYTES_PER_SEGMENT) + 1);
		Base64.Encoder encoder = Base64.getEncoder();
		if (raw.length == 0) {
			return segments;
		}
		if (raw.length <= MAX_RAW_BYTES_PER_SEGMENT) {
			segments.add(encoder.encodeToString(raw));
			return segments;
		}
		byte[] chunk = new byte[MAX_RAW_BYTES_PER_SEGMENT];
		int off = 0;
		while (off < raw.length) {
			int len = Math.min(MAX_RAW_BYTES_PER_SEGMENT, raw.length - off);
			if (len == chunk.length) {
				System.arraycopy(raw, off, chunk, 0, len);
				segments.add(encoder.encodeToString(chunk));
			}
			else {
				byte[] tail = new byte[len];
				System.arraycopy(raw, off, tail, 0, len);
				segments.add(encoder.encodeToString(tail));
			}
			off += len;
		}
		return segments;
	}
}
