/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Compact, read-only, front-coded ASCII string-to-{@code int} lookup table
 * backed directly by a validated byte slice of {@code unicodedata.bin}.
 *
 * <p>Keys are stored sorted in unsigned-byte ASCII order in fixed-size blocks
 * ({@code blockRatio} entries per block, first entry stored uncompressed as a
 * binary-search anchor, subsequent entries prefix-compressed against the
 * preceding key). Lookups run in {@code O(log(N / R) + R)} with zero per-key
 * heap objects and zero allocation on anchor hits.</p>
 */
final class FrontCodedAsciiTable {
	private final byte[] data;
	private final int keyCount;
	private final int blockRatio;
	private final int maxKeyLen;
	private final int[] blockOffsets;
	private final int endOffset;
	private final int totalEndOffset;

	/**
	 * Creates a front coded ascii table from {@code data}, {@code offset}.
	 *
	 * @param data the data
	 * @param offset the offset
	 */
	FrontCodedAsciiTable(byte[] data, int offset) {
		this(data, offset, data.length);
	}

	/**
	 * Creates a front coded ascii table from {@code data}, {@code offset}, {@code limit}.
	 *
	 * @param data the data
	 * @param offset the offset
	 * @param limit the limit
	 */
	FrontCodedAsciiTable(byte[] data, int offset, int limit) {
		if (offset < 0 || limit < offset || limit > data.length) {
			throw new IllegalStateException("Invalid front-coded table bounds: offset=" + offset + ", limit=" + limit);
		}
		this.data = data;
		int[] cursor = new int[] { offset };
		this.keyCount = UnicodeBinaryReader.readVarint(data, cursor, limit);
		this.blockRatio = UnicodeBinaryReader.readVarint(data, cursor, limit);
		this.maxKeyLen = UnicodeBinaryReader.readVarint(data, cursor, limit);
		int keyDataLen = UnicodeBinaryReader.readVarint(data, cursor, limit);
		int payloadStart = cursor[0];
		if (blockRatio <= 0 || keyCount < 0 || maxKeyLen < 0 || keyDataLen < 0 || keyDataLen > limit - payloadStart) {
			throw new IllegalStateException(
				"Invalid front-coded table header: keyCount=" + keyCount + ", blockRatio=" + blockRatio
					+ ", maxKeyLen=" + maxKeyLen + ", keyDataLen=" + keyDataLen);
		}
		this.endOffset = payloadStart + keyDataLen;

		int blockCount = keyCount == 0 ? 0 : ((keyCount - 1) / blockRatio) + 1;
		int[] offsets = new int[blockCount];
		if (keyCount == 0) {
			if (endOffset != limit) {
				throw new IllegalStateException("Trailing bytes in empty front-coded table");
			}
			this.blockOffsets = offsets;
			this.totalEndOffset = endOffset;
			return;
		}
		if (endOffset < limit) {
			this.totalEndOffset = readPreindexedBlockOffsets(data, payloadStart, endOffset, limit, maxKeyLen, offsets);
			this.blockOffsets = offsets;
			return;
		}
		byte[] prevBuf = new byte[maxKeyLen];
		int pos = payloadStart;
		int prevLen = 0;
		for (int i = 0; i < keyCount; i++) {
			int inBlock = i % blockRatio;
			if (inBlock == 0) {
				offsets[i / blockRatio] = pos;
				int anchorLen = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
				pos += UnicodeBinaryReader.varintSize(anchorLen);
				if (anchorLen > maxKeyLen || anchorLen > endOffset - pos) {
					throw new IllegalStateException("Invalid anchor length " + anchorLen + " at offset " + pos);
				}
				if (i > 0 && compareBytes(data, pos, anchorLen, prevBuf, 0, prevLen) <= 0) {
					throw new IllegalStateException("Unsorted or duplicate front-coded anchor at entry " + i);
				}
				System.arraycopy(data, pos, prevBuf, 0, anchorLen);
				pos += anchorLen;
				pos = UnicodeBinaryReader.skipVarint(data, pos, endOffset);
				prevLen = anchorLen;
			}
			else {
				int lcp = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
				pos += UnicodeBinaryReader.varintSize(lcp);
				int suffixLen = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
				pos += UnicodeBinaryReader.varintSize(suffixLen);
				if (lcp > prevLen || suffixLen <= 0 || suffixLen > maxKeyLen - lcp || suffixLen > endOffset - pos) {
					throw new IllegalStateException(
						"Invalid delta entry (lcp=" + lcp + ", suffixLen=" + suffixLen + ") at offset " + pos);
				}
				if (lcp < prevLen && (data[pos] & 0xFF) <= (prevBuf[lcp] & 0xFF)) {
					throw new IllegalStateException(
						"Non-maximal LCP or unsorted delta entry at index " + i);
				}
				System.arraycopy(data, pos, prevBuf, lcp, suffixLen);
				pos += suffixLen;
				pos = UnicodeBinaryReader.skipVarint(data, pos, endOffset);
				prevLen = lcp + suffixLen;
			}
		}
		if (pos != endOffset) {
			throw new IllegalStateException("Corrupt front-coded ASCII table: expected end " + endOffset + ", got " + pos);
		}
		this.blockOffsets = offsets;
		this.totalEndOffset = endOffset;
	}

	private static int readPreindexedBlockOffsets(byte[] data,
												  int payloadStart,
												  int payloadEnd,
												  int limit,
												  int maxKeyLen,
												  int[] offsets)
	{
		int pos = payloadEnd;
		int relOff = 0;
		for (int b = 0; b < offsets.length; b++) {
			int delta = UnicodeBinaryReader.readVarintInline(data, pos, limit);
			pos += UnicodeBinaryReader.varintSize(delta);
			if (b == 0) {
				if (delta != 0) {
					throw new IllegalStateException("First front-coded block offset must be 0, got " + delta);
				}
			}
			else if (delta <= 0) {
				throw new IllegalStateException("Non-increasing front-coded block offset at block " + b);
			}
			relOff += delta;
			int absOff = payloadStart + relOff;
			if (absOff < payloadStart || absOff >= payloadEnd) {
				throw new IllegalStateException("Out-of-bounds front-coded block offset at block " + b + ": " + absOff);
			}
			int anchorLen = UnicodeBinaryReader.readVarintInline(data, absOff, payloadEnd);
			int keyPos = absOff + UnicodeBinaryReader.varintSize(anchorLen);
			if (anchorLen > maxKeyLen || anchorLen > payloadEnd - keyPos) {
				throw new IllegalStateException("Invalid anchor length " + anchorLen + " at block " + b);
			}
			offsets[b] = absOff;
		}
		return pos;
	}

	/**
	 * Returns {@code totalEndOffset}.
	 *
	 * @return {@code totalEndOffset}
	 */
	int getEndOffset() {
		return totalEndOffset;
	}

	/**
	 * Returns {@code keyCount}.
	 *
	 * @return {@code keyCount}
	 */
	int size() {
		return keyCount;
	}

	/**
	 * Looks up an already-normalized ASCII key and returns its non-negative
	 * mapped integer value, or {@code -1} if absent.
	 *
	 * @param key key to look up
	 * @return the resulting {@code int}
	 */
	int lookup(String key) {
		int keyLen = key.length();
		if (keyCount == 0 || keyLen > maxKeyLen) {
			return -1;
		}
		int lo = 0;
		int hi = blockOffsets.length - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			int pos = blockOffsets[mid];
			int anchorLen = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
			int anchorStart = pos + UnicodeBinaryReader.varintSize(anchorLen);
			int cmp = compareAscii(key, data, anchorStart, anchorLen);
			if (cmp == 0) {
				return UnicodeBinaryReader.readVarintInline(data, anchorStart + anchorLen, endOffset);
			}
			if (cmp < 0) {
				hi = mid - 1;
			}
			else {
				lo = mid + 1;
			}
		}
		if (hi < 0) {
			return -1;
		}
		return scanBlock(hi, key);
	}

	private int scanBlock(int blockIndex, String key) {
		int entriesInBlock = Math.min(blockRatio, keyCount - blockIndex * blockRatio);
		if (entriesInBlock <= 1) {
			return -1;
		}
		final byte[] bytes = this.data;
		final int end = this.endOffset;
		final int keyLen = key.length();
		int pos = blockOffsets[blockIndex];
		int anchorLen = UnicodeBinaryReader.readVarintInline(bytes, pos, end);
		pos += UnicodeBinaryReader.varintSize(anchorLen);
		// Invariant: key > prev (initially the anchor), and key[0..matched) == prev[0..matched).
		int matched = commonPrefixLen(key, keyLen, bytes, pos, anchorLen);
		pos += anchorLen;
		pos = UnicodeBinaryReader.skipVarint(bytes, pos, end);

		for (int k = 1; k < entriesInBlock; k++) {
			int lcp = UnicodeBinaryReader.readVarintInline(bytes, pos, end);
			pos += UnicodeBinaryReader.varintSize(lcp);
			int suffixLen = UnicodeBinaryReader.readVarintInline(bytes, pos, end);
			pos += UnicodeBinaryReader.varintSize(suffixLen);

			if (lcp > matched) {
				// cur agrees with prev at index matched, where prev[matched] < key[matched] => cur < key.
				pos += suffixLen;
				pos = UnicodeBinaryReader.skipVarint(bytes, pos, end);
				continue;
			}
			if (lcp < matched) {
				// Constructor validated maximal LCP & strict order: cur[lcp] > prev[lcp] == key[lcp] => cur > key.
				return -1;
			}

			// lcp == matched: compare suffix directly against key[lcp..keyLen) with zero allocation.
			int remKey = keyLen - lcp;
			int limit = Math.min(remKey, suffixLen);
			int s = 0;
			while (s < limit && key.charAt(lcp + s) == (bytes[pos + s] & 0xFF)) {
				s++;
			}
			if (s == limit) {
				if (remKey == suffixLen) {
					return UnicodeBinaryReader.readVarintInline(bytes, pos + suffixLen, end);
				}
				if (remKey < suffixLen) {
					return -1;
				}
				matched = lcp + suffixLen;
			}
			else {
				if (key.charAt(lcp + s) < (bytes[pos + s] & 0xFF)) {
					return -1;
				}
				matched = lcp + s;
			}
			pos += suffixLen;
			pos = UnicodeBinaryReader.skipVarint(bytes, pos, end);
		}
		return -1;
	}

	private static int commonPrefixLen(String key, int keyLen, byte[] bytes, int offset, int len) {
		int limit = Math.min(keyLen, len);
		int i = 0;
		while (i < limit && key.charAt(i) == (bytes[offset + i] & 0xFF)) {
			i++;
		}
		return i;
	}

	private static int compareBytes(byte[] a, int aOff, int aLen, byte[] b, int bOff, int bLen) {
		int limit = Math.min(aLen, bLen);
		for (int i = 0; i < limit; i++) {
			int diff = (a[aOff + i] & 0xFF) - (b[bOff + i] & 0xFF);
			if (diff != 0) {
				return diff;
			}
		}
		return aLen - bLen;
	}

	/**
	 * Decodes all stored keys in sorted order (used by unit tests verifying
	 * complete lookup coverage).
	 *
	 * @return the resulting {@code List}
	 */
	List<String> keys() {
		List<String> out = new ArrayList<String>(keyCount);
		byte[] buf = new byte[maxKeyLen];
		for (int b = 0; b < blockOffsets.length; b++) {
			int entriesInBlock = Math.min(blockRatio, keyCount - b * blockRatio);
			int pos = blockOffsets[b];
			int anchorLen = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
			pos += UnicodeBinaryReader.varintSize(anchorLen);
			System.arraycopy(data, pos, buf, 0, anchorLen);
			pos += anchorLen;
			pos = UnicodeBinaryReader.skipVarint(data, pos, endOffset);
			out.add(new String(buf, 0, anchorLen, StandardCharsets.US_ASCII));
			for (int k = 1; k < entriesInBlock; k++) {
				int lcp = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
				pos += UnicodeBinaryReader.varintSize(lcp);
				int suffixLen = UnicodeBinaryReader.readVarintInline(data, pos, endOffset);
				pos += UnicodeBinaryReader.varintSize(suffixLen);
				System.arraycopy(data, pos, buf, lcp, suffixLen);
				pos += suffixLen;
				pos = UnicodeBinaryReader.skipVarint(data, pos, endOffset);
				out.add(new String(buf, 0, lcp + suffixLen, StandardCharsets.US_ASCII));
			}
		}
		return out;
	}

	private static int compareAscii(String key, byte[] bytes, int offset, int len) {
		int keyLen = key.length();
		int limit = Math.min(keyLen, len);
		for (int i = 0; i < limit; i++) {
			int diff = key.charAt(i) - (bytes[offset + i] & 0xFF);
			if (diff != 0) {
				return diff;
			}
		}
		return keyLen - len;
	}
}
