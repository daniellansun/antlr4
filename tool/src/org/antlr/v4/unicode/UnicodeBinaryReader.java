/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Shared, bounds-checked reader for the compact {@code ANUD} binary resource
 * ({@code /org/antlr/v4/unicode/unicodedata.bin}) and its unsigned LEB128
 * varints.
 *
 * <p>Allows independent sections (such as Section 1 Unicode properties and
 * Section 2 Unicode 16.0 case-folding runs) to be loaded lazily without
 * triggering initialization of sibling caches.</p>
 *
 * @since 4.13.2.25
 */
public final class UnicodeBinaryReader {
	/**
	 * "ANUD".
	 * @since 4.13.2.25
	 */
	public static final int MAGIC = 0x414E5544; // "ANUD"
	/**
	 * Format version of this Unicode binary reader.
	 * @since 4.13.2.25
	 */
	public static final int FORMAT_VERSION = 1;
	/**
	 * Section properties of this Unicode binary reader.
	 * @since 4.13.2.25
	 */
	public static final int SECTION_PROPERTIES = 1;
	/**
	 * Section case fold runs of this Unicode binary reader.
	 * @since 4.13.2.25
	 */
	public static final int SECTION_CASE_FOLD_RUNS = 2;
	/**
	 * Resource path of this Unicode binary reader.
	 * @since 4.13.2.25
	 */
	public static final String RESOURCE_PATH = "/org/antlr/v4/unicode/unicodedata.bin";

	private static final int MAX_SECTIONS = 64;
	private static final int MAX_SECTION_BYTES = 16 * 1024 * 1024;

	private UnicodeBinaryReader() {
	}

	/**
	 * Loads the raw payload bytes of {@code sectionId} from the bundled
	 * {@code unicodedata.bin} classpath resource, skipping earlier sections
	 * without materializing them in memory.
	 *
	 * @param sectionId section identifier ({@link #SECTION_PROPERTIES} or
	 *                  {@link #SECTION_CASE_FOLD_RUNS})
	 * @return exact section payload bytes
	 * @throws IllegalStateException if the resource is missing, truncated, or malformed
	 * @since 4.13.2.25
	 */
	public static byte[] loadSection(int sectionId) {
		try (InputStream in = UnicodeBinaryReader.class.getResourceAsStream(RESOURCE_PATH)) {
			if (in == null) {
				throw new IllegalStateException("Missing classpath resource: " + RESOURCE_PATH);
			}
			return readSection(in, sectionId);
		}
		catch (IOException e) {
			throw new IllegalStateException("Failed to read " + RESOURCE_PATH + " section " + sectionId, e);
		}
	}

	/**
	 * Parses the {@code ANUD} v1 header and section directory from {@code in}
	 * and returns the validated byte slice for {@code sectionId}.
	 *
	 * @param in stream positioned at the start of an {@code ANUD} v1 binary
	 * @param sectionId requested section identifier
	 * @return exact section payload bytes
	 * @throws IOException if the underlying stream fails to read
	 * @throws IllegalStateException if the header, section directory, or bounds are invalid
	 * @since 4.13.2.25
	 */
	public static byte[] readSection(InputStream in, int sectionId) throws IOException {
		byte[] header = readExact(in, 8);
		if (readIntBE(header, 0) != MAGIC) {
			throw new IllegalStateException("Invalid unicodedata.bin magic header");
		}
		int version = readUnsignedShortBE(header, 4);
		if (version != FORMAT_VERSION) {
			throw new IllegalStateException("Unsupported unicodedata.bin format version: " + version);
		}
		int sectionCount = readUnsignedShortBE(header, 6);
		if (sectionCount <= 0 || sectionCount > MAX_SECTIONS) {
			throw new IllegalStateException("Invalid unicodedata.bin section count: " + sectionCount);
		}
		int headerLen = 8 + sectionCount * 12;
		byte[] dir = readExact(in, sectionCount * 12);
		int targetOffset = -1;
		int targetLen = -1;
		for (int i = 0; i < sectionCount; i++) {
			int base = i * 12;
			int id = readIntBE(dir, base);
			int off = readIntBE(dir, base + 4);
			int len = readIntBE(dir, base + 8);
			if (off < headerLen || len < 0 || len > MAX_SECTION_BYTES || off > Integer.MAX_VALUE - len) {
				throw new IllegalStateException(
					"Invalid unicodedata.bin section bounds for id=" + id + ": offset=" + off + ", len=" + len);
			}
			if (id == sectionId) {
				targetOffset = off;
				targetLen = len;
			}
		}
		if (targetOffset < 0) {
			throw new IllegalStateException("Missing section " + sectionId + " in unicodedata.bin");
		}
		skipExact(in, targetOffset - headerLen);
		return readExact(in, targetLen);
	}

	/**
	 * Decodes a bounded non-negative LEB128 varint starting at {@code cursor[0]}
	 * up to {@code limit}, advancing {@code cursor[0]}.
	 *
	 * @param data source byte array
	 * @param cursor single-element cursor holding the current byte offset
	 * @param limit exclusive upper byte bound
	 * @return decoded non-negative 32-bit integer
	 * @throws IllegalStateException on truncation, &gt;5-byte encoding, or negative overflow
	 * @since 4.13.2.25
	 */
	public static int readVarint(byte[] data, int[] cursor, int limit) {
		int pos = cursor[0];
		int result = 0;
		int shift = 0;
		while (true) {
			if (pos >= limit) {
				throw new IllegalStateException("Truncated varint at offset " + pos);
			}
			int b = data[pos++] & 0xFF;
			if (shift == 28 && (b & 0xF8) != 0) {
				throw new IllegalStateException("Varint exceeds 31-bit non-negative int at offset " + (pos - 1));
			}
			result |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				cursor[0] = pos;
				return result;
			}
			shift += 7;
			if (shift >= 35) {
				throw new IllegalStateException("Unterminated >5-byte varint at offset " + (pos - 1));
			}
		}
	}

	/**
	 * Decodes a bounded non-negative LEB128 varint at {@code pos} without
	 * allocating a cursor array.
	 *
	 * @param data source byte array
	 * @param pos starting byte offset
	 * @param limit exclusive upper byte bound
	 * @return decoded non-negative 32-bit integer
	 * @since 4.13.2.25
	 */
	public static int readVarintInline(byte[] data, int pos, int limit) {
		int result = 0;
		int shift = 0;
		while (true) {
			if (pos >= limit) {
				throw new IllegalStateException("Truncated varint at offset " + pos);
			}
			int b = data[pos++] & 0xFF;
			if (shift == 28 && (b & 0xF8) != 0) {
				throw new IllegalStateException("Varint exceeds 31-bit non-negative int at offset " + (pos - 1));
			}
			result |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return result;
			}
			shift += 7;
			if (shift >= 35) {
				throw new IllegalStateException("Unterminated >5-byte varint at offset " + (pos - 1));
			}
		}
	}

	/**
	 * Skips a bounded LEB128 varint starting at {@code pos}, returning the next
	 * byte offset.
	 *
	 * @param data source byte array
	 * @param pos starting byte offset
	 * @param limit exclusive upper byte bound
	 * @return byte offset immediately after the varint
	 * @since 4.13.2.25
	 */
	public static int skipVarint(byte[] data, int pos, int limit) {
		int count = 0;
		while (true) {
			if (pos >= limit) {
				throw new IllegalStateException("Truncated varint at offset " + pos);
			}
			int b = data[pos++] & 0xFF;
			count++;
			if (count == 5 && (b & 0xF8) != 0) {
				throw new IllegalStateException("Varint exceeds 31-bit non-negative int at offset " + (pos - 1));
			}
			if ((b & 0x80) == 0) {
				return pos;
			}
			if (count >= 5) {
				throw new IllegalStateException("Unterminated >5-byte varint at offset " + (pos - 1));
			}
		}
	}

	/**
	 * Returns the encoded LEB128 byte length of a non-negative 32-bit integer.
	 *
	 * @param value non-negative integer
	 * @return encoded byte count in {@code [1..5]}
	 * @since 4.13.2.25
	 */
	public static int varintSize(int value) {
		if ((value & ~0x7F) == 0) {
			return 1;
		}
		if ((value & ~0x3FFF) == 0) {
			return 2;
		}
		if ((value & ~0x1FFFFF) == 0) {
			return 3;
		}
		if ((value & ~0x0FFFFFFF) == 0) {
			return 4;
		}
		return 5;
	}

	private static byte[] readExact(InputStream in, int length) throws IOException {
		byte[] buf = new byte[length];
		int offset = 0;
		while (offset < length) {
			int n = in.read(buf, offset, length - offset);
			if (n < 0) {
				throw new EOFException("Unexpected EOF reading unicodedata.bin");
			}
			offset += n;
		}
		return buf;
	}

	private static void skipExact(InputStream in, long bytesToSkip) throws IOException {
		long remaining = bytesToSkip;
		while (remaining > 0) {
			long skipped = in.skip(remaining);
			if (skipped > 0) {
				remaining -= skipped;
			}
			else {
				if (in.read() < 0) {
					throw new EOFException("Unexpected EOF skipping unicodedata.bin");
				}
				remaining--;
			}
		}
	}

	private static int readIntBE(byte[] b, int off) {
		return ((b[off] & 0xFF) << 24)
			| ((b[off + 1] & 0xFF) << 16)
			| ((b[off + 2] & 0xFF) << 8)
			| (b[off + 3] & 0xFF);
	}

	private static int readUnsignedShortBE(byte[] b, int off) {
		return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
	}
}
