/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.MutableInt;

import java.util.Arrays;

/**
 * Package-private primitive open-addressed {@code String -> int} counter map
 * backing {@link ElementFrequenciesVisitor}. Eliminates {@code MutableInt}
 * boxing, {@code HashMap$Node} churn, and the {@code O(K^2)} full-parent copy
 * on every element/alternative merge via reusable in-place merges
 * ({@link #addAndClipInPlace}, {@link #mergeMaxInPlace},
 * {@link #mergeMinInPlace}).
 */
final class StringIntCounterMap {
	private static final int INITIAL_CAPACITY = 8;
	private static final int MAX_CAPACITY = 1 << 30;

	private String[] keys;
	private int[] counts;
	private int mask;
	private int resizeAt;
	private int size;
	private boolean hasNullKey;
	private int nullCount;
	private boolean uncapped;

	StringIntCounterMap() {
		this.keys = new String[INITIAL_CAPACITY];
		this.counts = new int[INITIAL_CAPACITY];
		this.mask = INITIAL_CAPACITY - 1;
		this.resizeAt = INITIAL_CAPACITY >>> 1;
	}

	private static int mix(int h) {
		h ^= h >>> 16;
		h *= 0x85EBCA6B;
		h ^= h >>> 13;
		return h;
	}

	int size() {
		return size + (hasNullKey ? 1 : 0);
	}

	boolean isEmpty() {
		return size == 0 && !hasNullKey;
	}

	void clear() {
		if (size > 0) {
			Arrays.fill(keys, null);
			size = 0;
		}
		hasNullKey = false;
		nullCount = 0;
		uncapped = false;
	}

	int count(String key) {
		if (key == null) {
			return hasNullKey ? nullCount : 0;
		}
		if (size == 0) {
			return 0;
		}
		String[] ks = this.keys;
		int m = this.mask;
		int slot = mix(key.hashCode()) & m;
		while (true) {
			String existing = ks[slot];
			if (existing == null) {
				return 0;
			}
			if (existing == key || existing.equals(key)) {
				return counts[slot];
			}
			slot = (slot + 1) & m;
		}
	}

	/**
	 * Looks up non-null {@code key}; returns its slot index ({@code >= 0}) if
	 * already present, or reserves a fresh slot (rehashing first if at load
	 * limit), writes {@code keys[slot] = key}, increments {@code size}, and
	 * returns {@code ~slot} ({@code < 0}).
	 */
	private int probeOrReserve(String key) {
		String[] ks = this.keys;
		int m = this.mask;
		int hash = mix(key.hashCode());
		int slot = hash & m;
		while (true) {
			String existing = ks[slot];
			if (existing == null) {
				break;
			}
			if (existing == key || existing.equals(key)) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
		if (size >= resizeAt) {
			rehash();
			ks = this.keys;
			m = this.mask;
			slot = hash & m;
			while (ks[slot] != null) {
				slot = (slot + 1) & m;
			}
		}
		ks[slot] = key;
		size++;
		return ~slot;
	}

	void increment(String key) {
		if (key == null) {
			hasNullKey = true;
			int next = ++nullCount;
			if (next > 2) {
				uncapped = true;
			}
			return;
		}
		int slot = probeOrReserve(key);
		if (slot >= 0) {
			int next = ++counts[slot];
			if (next > 2) {
				uncapped = true;
			}
		}
		else {
			counts[~slot] = 1;
		}
	}

	void setAllTo(int value) {
		if (hasNullKey) {
			nullCount = value;
		}
		if (size > 0) {
			String[] ks = this.keys;
			int[] cs = this.counts;
			for (int i = 0; i < ks.length; i++) {
				if (ks[i] != null) {
					cs[i] = value;
				}
			}
		}
		uncapped = value > 2;
	}

	void addAndClipInPlace(StringIntCounterMap child, int clip) {
		if (uncapped || clip < 2) {
			clipExisting(clip);
		}
		if (child.hasNullKey && child.nullCount > 0) {
			long sum = (long) (hasNullKey ? nullCount : 0) + (long) child.nullCount;
			hasNullKey = true;
			nullCount = (int) Math.min(sum, (long) clip);
		}
		if (child.size > 0) {
			String[] cks = child.keys;
			int[] ccs = child.counts;
			for (int i = 0; i < cks.length; i++) {
				String k = cks[i];
				if (k != null && ccs[i] > 0) {
					int slot = probeOrReserve(k);
					if (slot >= 0) {
						long sum = (long) counts[slot] + (long) ccs[i];
						counts[slot] = (int) Math.min(sum, (long) clip);
					}
					else {
						counts[~slot] = Math.min(ccs[i], clip);
					}
				}
			}
		}
		uncapped = clip > 2;
	}

	private void clipExisting(int clip) {
		if (hasNullKey && nullCount > clip) {
			nullCount = clip;
		}
		if (size > 0) {
			String[] ks = this.keys;
			int[] cs = this.counts;
			for (int i = 0; i < ks.length; i++) {
				if (ks[i] != null && cs[i] > clip) {
					cs[i] = clip;
				}
			}
		}
		uncapped = clip > 2;
	}

	void mergeMaxInPlace(StringIntCounterMap child) {
		if (child.hasNullKey) {
			int cur = hasNullKey ? nullCount : 0;
			hasNullKey = true;
			nullCount = Math.max(cur, child.nullCount);
			if (nullCount > 2) {
				uncapped = true;
			}
		}
		if (child.size > 0) {
			String[] cks = child.keys;
			int[] ccs = child.counts;
			for (int i = 0; i < cks.length; i++) {
				String k = cks[i];
				if (k != null) {
					int otherCount = ccs[i];
					int slot = probeOrReserve(k);
					if (slot >= 0) {
						if (otherCount > counts[slot]) {
							counts[slot] = otherCount;
							if (otherCount > 2) {
								uncapped = true;
							}
						}
					}
					else {
						counts[~slot] = otherCount;
						if (otherCount > 2) {
							uncapped = true;
						}
					}
				}
			}
		}
	}

	void mergeMinInPlace(StringIntCounterMap child) {
		if (hasNullKey) {
			int c = child.hasNullKey ? child.nullCount : 0;
			if (c < nullCount) {
				nullCount = c;
			}
		}
		if (size > 0) {
			String[] ks = this.keys;
			int[] cs = this.counts;
			for (int i = 0; i < ks.length; i++) {
				String k = ks[i];
				if (k != null && cs[i] > 0) {
					int c = child.count(k);
					if (c < cs[i]) {
						cs[i] = c;
					}
				}
			}
		}
	}

	FrequencySet<String> toFrequencySet() {
		FrequencySet<String> out = new FrequencySet<String>();
		if (hasNullKey && nullCount > 0) {
			out.put(null, new MutableInt(nullCount));
		}
		if (size > 0) {
			String[] ks = this.keys;
			int[] cs = this.counts;
			for (int i = 0; i < ks.length; i++) {
				String k = ks[i];
				if (k != null && cs[i] > 0) {
					out.put(k, new MutableInt(cs[i]));
				}
			}
		}
		return out;
	}

	private void rehash() {
		String[] oldKeys = this.keys;
		int[] oldCounts = this.counts;
		int oldCap = oldKeys.length;
		if (oldCap >= MAX_CAPACITY) {
			throw new OutOfMemoryError("StringIntCounterMap capacity overflow");
		}
		int newCap = oldCap << 1;
		int newMask = newCap - 1;
		String[] newKeys = new String[newCap];
		int[] newCounts = new int[newCap];
		for (int i = 0; i < oldCap; i++) {
			String k = oldKeys[i];
			if (k != null) {
				int slot = mix(k.hashCode()) & newMask;
				while (newKeys[slot] != null) {
					slot = (slot + 1) & newMask;
				}
				newKeys[slot] = k;
				newCounts[slot] = oldCounts[i];
			}
		}
		this.keys = newKeys;
		this.counts = newCounts;
		this.mask = newMask;
		this.resizeAt = newCap >>> 1;
	}
}
