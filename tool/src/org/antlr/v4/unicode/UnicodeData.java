/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Utility enum mapping Unicode properties and property aliases to immutable
 * {@link IntervalSet} code point ranges, backed by the compact binary resource
 * {@code /org/antlr/v4/unicode/unicodedata.bin} with lazy, lock-free decoding.
 */
public enum UnicodeData {
	;

	static final int MAGIC = UnicodeBinaryReader.MAGIC;
	static final int FORMAT_VERSION = UnicodeBinaryReader.FORMAT_VERSION;
	static final int SECTION_PROPERTIES = UnicodeBinaryReader.SECTION_PROPERTIES;
	static final int SECTION_CASE_FOLD_RUNS = UnicodeBinaryReader.SECTION_CASE_FOLD_RUNS;
	private static final int MAX_LOOKUP_CACHE_SIZE = 2048;

	static final class BinaryIndex {
		final byte[] section;
		final int[] setOffsets;
		final int[] setLengths;
		final FrontCodedAsciiTable keyTable;
		final AtomicReferenceArray<IntervalSet> cache;
		final ConcurrentHashMap<String, IntervalSet> lookupCache;

		BinaryIndex(byte[] section) {
			this.section = section;
			int limit = section.length;
			int[] cursor = new int[] { 0 };
			int uniqueSetCount = UnicodeBinaryReader.readVarint(section, cursor, limit);
			int[] offsets = new int[uniqueSetCount];
			int[] lengths = new int[uniqueSetCount];
			for (int i = 0; i < uniqueSetCount; i++) {
				int blobLen = UnicodeBinaryReader.readVarint(section, cursor, limit);
				if (blobLen > limit - cursor[0]) {
					throw new IllegalStateException(
						"Invalid IntervalSet blob length " + blobLen + " at offset " + cursor[0]);
				}
				offsets[i] = cursor[0];
				lengths[i] = blobLen;
				cursor[0] += blobLen;
			}
			this.setOffsets = offsets;
			this.setLengths = lengths;
			this.keyTable = new FrontCodedAsciiTable(section, cursor[0], limit);
			if (this.keyTable.getEndOffset() != limit) {
				throw new IllegalStateException(
					"Trailing bytes in unicodedata.bin properties section: expected "
						+ limit + ", got " + this.keyTable.getEndOffset());
			}
			this.cache = new AtomicReferenceArray<IntervalSet>(uniqueSetCount);
			this.lookupCache = new ConcurrentHashMap<String, IntervalSet>(64);
		}
	}

	private static final BinaryIndex INDEX = new BinaryIndex(
		UnicodeBinaryReader.loadSection(UnicodeBinaryReader.SECTION_PROPERTIES));

	private static String normalizeAscii(String propertyCodeOrAlias) {
		if (propertyCodeOrAlias == null || propertyCodeOrAlias.isEmpty()) {
			return null;
		}
		int len = propertyCodeOrAlias.length();
		char[] buf = null;
		for (int i = 0; i < len; i++) {
			char c = propertyCodeOrAlias.charAt(i);
			if (c > 0x7F) {
				return null;
			}
			char mapped = c;
			if (c >= 'A' && c <= 'Z') {
				mapped = (char) (c + 32);
			}
			else if (c == '-') {
				mapped = '_';
			}
			if (mapped != c) {
				if (buf == null) {
					buf = propertyCodeOrAlias.toCharArray();
				}
				buf[i] = mapped;
			}
		}
		return buf == null ? propertyCodeOrAlias : new String(buf);
	}

	/**
	 * Given a Unicode property (general category code, binary property name,
	 * script name, or alias), returns the read-only {@link IntervalSet} of
	 * Unicode code point ranges having that property, or {@code null} if
	 * unrecognized.
	 *
	 * @param propertyCodeOrAlias Unicode property name or alias
	 * @return read-only {@link IntervalSet} of matching code points, or {@code null}
	 */
	public static IntervalSet getPropertyCodePoints(String propertyCodeOrAlias) {
		if (propertyCodeOrAlias == null || propertyCodeOrAlias.isEmpty()) {
			return null;
		}
		IntervalSet fastHit = INDEX.lookupCache.get(propertyCodeOrAlias);
		if (fastHit != null) {
			return fastHit;
		}
		String normalized = normalizeAscii(propertyCodeOrAlias);
		if (normalized == null) {
			return null;
		}
		IntervalSet result = null;
		if (!normalized.equals(propertyCodeOrAlias)) {
			result = INDEX.lookupCache.get(normalized);
		}
		if (result == null) {
			int setIndex = INDEX.keyTable.lookup(normalized);
			if (setIndex < 0 || setIndex >= INDEX.setOffsets.length) {
				return null;
			}
			result = INDEX.cache.get(setIndex);
			if (result == null) {
				IntervalSet decoded = decodeSet(INDEX.section, INDEX.setOffsets[setIndex], INDEX.setLengths[setIndex]);
				result = INDEX.cache.compareAndSet(setIndex, null, decoded)
					? decoded
					: INDEX.cache.get(setIndex);
			}
		}
		if (result != null && INDEX.lookupCache.size() < MAX_LOOKUP_CACHE_SIZE) {
			INDEX.lookupCache.putIfAbsent(propertyCodeOrAlias, result);
		}
		return result;
	}

	private static IntervalSet decodeSet(byte[] raw, int offset, int length) {
		int limit = offset + length;
		int[] cursor = new int[] { offset };
		int count = UnicodeBinaryReader.readVarint(raw, cursor, limit);
		if (count == 0) {
			return IntervalSet.EMPTY_SET;
		}
		IntervalSet set = new IntervalSet();
		int prevEnd = 0;
		for (int i = 0; i < count; i++) {
			int deltaStart = UnicodeBinaryReader.readVarint(raw, cursor, limit);
			int span = UnicodeBinaryReader.readVarint(raw, cursor, limit);
			int start = i == 0 ? deltaStart : (prevEnd + deltaStart);
			int end = start + span;
			set.add(start, end);
			prevEnd = end;
		}
		set.setReadonly(true);
		return set;
	}

	/**
	 * Returns all normalized property and alias keys stored in the binary index
	 * (package-private test accessor).
	 */
	static List<String> getAllPropertyKeys() {
		return INDEX.keyTable.keys();
	}
}
