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

	/**
	 * Magic of this Unicode data.
	 */
	static final int MAGIC = UnicodeBinaryReader.MAGIC;
	/**
	 * Format version of this Unicode data.
	 */
	static final int FORMAT_VERSION = UnicodeBinaryReader.FORMAT_VERSION;
	/**
	 * Section properties of this Unicode data.
	 */
	static final int SECTION_PROPERTIES = UnicodeBinaryReader.SECTION_PROPERTIES;
	/**
	 * Section case fold runs of this Unicode data.
	 */
	static final int SECTION_CASE_FOLD_RUNS = UnicodeBinaryReader.SECTION_CASE_FOLD_RUNS;
	private static final int MAX_LOOKUP_CACHE_SIZE = 2048;
	private static final int MAX_MISSING_CACHE_SIZE = 1024;

	/**
	 * In-memory index of one section of {@code unicodedata.bin}.
	 */
	static final class BinaryIndex {
		/**
		 * Section of this binary index.
		 */
		final byte[] section;
		/**
		 * Set offsets of this binary index.
		 */
		final int[] setOffsets;
		/**
		 * Set lengths of this binary index.
		 */
		final int[] setLengths;
		/**
		 * Key table of this binary index.
		 */
		final FrontCodedAsciiTable keyTable;
		/**
		 * Cache of this binary index.
		 */
		final AtomicReferenceArray<IntervalSet> cache;
		/**
		 * Lookup cache of this binary index.
		 */
		final ConcurrentHashMap<String, IntervalSet> lookupCache;
		/**
		 * Missing cache of this binary index.
		 */
		volatile ConcurrentHashMap<String, Boolean> missingCache;

		/**
		 * Creates a binary index from {@code section}.
		 *
		 * @param section the section
		 */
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

		/**
		 * Returns the or create missing cache.
		 *
		 * @return the or create missing cache
		 */
		ConcurrentHashMap<String, Boolean> getOrCreateMissingCache() {
			ConcurrentHashMap<String, Boolean> m = missingCache;
			if (m != null) {
				return m;
			}
			synchronized (this) {
				m = missingCache;
				if (m == null) {
					m = new ConcurrentHashMap<String, Boolean>(16);
					missingCache = m;
				}
				return m;
			}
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
		if (propertyCodeOrAlias == null) {
			return null;
		}
		IntervalSet fastHit = INDEX.lookupCache.get(propertyCodeOrAlias);
		if (fastHit != null) {
			return fastHit;
		}
		return getPropertyCodePointsSlow(propertyCodeOrAlias);
	}

	private static IntervalSet getPropertyCodePointsSlow(String propertyCodeOrAlias) {
		if (propertyCodeOrAlias.isEmpty()) {
			return null;
		}
		ConcurrentHashMap<String, Boolean> missing = INDEX.missingCache;
		if (missing != null && missing.containsKey(propertyCodeOrAlias)) {
			return null;
		}
		String normalized = normalizeAscii(propertyCodeOrAlias);
		if (normalized == null) {
			cacheMissing(propertyCodeOrAlias);
			return null;
		}
		IntervalSet result = null;
		if (!normalized.equals(propertyCodeOrAlias)) {
			result = INDEX.lookupCache.get(normalized);
			if (result == null && missing != null && missing.containsKey(normalized)) {
				cacheMissing(propertyCodeOrAlias);
				return null;
			}
		}
		if (result == null) {
			int setIndex = INDEX.keyTable.lookup(normalized);
			if (setIndex < 0 || setIndex >= INDEX.setOffsets.length) {
				cacheMissing(normalized);
				if (!normalized.equals(propertyCodeOrAlias)) {
					cacheMissing(propertyCodeOrAlias);
				}
				return null;
			}
			result = INDEX.cache.get(setIndex);
			if (result == null) {
				IntervalSet decoded = decodeSet(INDEX.section, INDEX.setOffsets[setIndex], INDEX.setLengths[setIndex]);
				result = INDEX.cache.compareAndSet(setIndex, null, decoded)
					? decoded
					: INDEX.cache.get(setIndex);
			}
			cachePositive(normalized, result);
		}
		if (!normalized.equals(propertyCodeOrAlias)) {
			cachePositive(propertyCodeOrAlias, result);
		}
		return result;
	}

	private static void cachePositive(String key, IntervalSet value) {
		if (INDEX.lookupCache.size() < MAX_LOOKUP_CACHE_SIZE) {
			INDEX.lookupCache.putIfAbsent(key, value);
		}
	}

	private static void cacheMissing(String key) {
		ConcurrentHashMap<String, Boolean> missing = INDEX.getOrCreateMissingCache();
		if (missing.size() < MAX_MISSING_CACHE_SIZE) {
			missing.putIfAbsent(key, Boolean.TRUE);
		}
	}

	private static IntervalSet decodeSet(byte[] raw, int offset, int length) {
		int limit = offset + length;
		int pos = offset;
		int count = UnicodeBinaryReader.readVarintInline(raw, pos, limit);
		pos += UnicodeBinaryReader.varintSize(count);
		if (count == 0) {
			return IntervalSet.EMPTY_SET;
		}
		IntervalSet set = new IntervalSet();
		int prevEnd = 0;
		for (int i = 0; i < count; i++) {
			int deltaStart = UnicodeBinaryReader.readVarintInline(raw, pos, limit);
			pos += UnicodeBinaryReader.varintSize(deltaStart);
			int span = UnicodeBinaryReader.readVarintInline(raw, pos, limit);
			pos += UnicodeBinaryReader.varintSize(span);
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
	 *
	 * @return all normalized property and alias keys stored in the binary index (package-private test accessor)
	 */
	static List<String> getAllPropertyKeys() {
		return INDEX.keyTable.keys();
	}
}
