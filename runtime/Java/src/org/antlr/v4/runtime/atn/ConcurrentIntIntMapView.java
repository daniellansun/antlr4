/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * JDK {@link ConcurrentMap} view backing {@link ATN#LL1Table} directly over
 * {@link ATN#ll1Table} plus the lazily allocated {@link ATN#ll1Overflow} map.
 *
 * <p>Entries whose packed key {@code (decision << 16) | token} fits inside
 * {@code ll1Table} and whose alternative lies in {@code 1..ATN.MAX_LL1_DENSE_ALT}
 * are stored directly in the dense primitive array (zero boxing, zero locks on
 * the parser hot path). Entries outside the dense table (before allocation,
 * out-of-range keys, {@code value <= 0}, or {@code value > ATN.MAX_LL1_DENSE_ALT})
 * are stored in {@code ll1Overflow}. All view mutations synchronize on
 * {@link ATN#ll1Lock} and publish a new {@link ATN.Ll1Table} copy whenever a
 * dense slot changes, so compound {@link ConcurrentMap} operations
 * ({@code putIfAbsent}, {@code replace}, conditional {@code remove}) are atomic,
 * readers never see a live non-zero slot mutated or zeroed by
 * {@code Arrays.fill}, and {@code ll1Table} never drifts from
 * {@code ll1Overflow}.</p>
 *
 * <p>Package-private; not part of any {@code public} or {@code protected} API.</p>
 */
final class ConcurrentIntIntMapView extends AbstractMap<Integer, Integer>
	implements ConcurrentMap<Integer, Integer> {

	private final ATN atn;
	private transient Set<Entry<Integer, Integer>> entrySet;

	/**
	 * Views {@code atn}'s LL(1) table and overflow map.
	 *
	 * @param atn ATN whose LL(1) storage is exposed
	 */
	ConcurrentIntIntMapView(ATN atn) {
		this.atn = atn;
	}

	private static void requireKeyValue(Integer key, Integer value) {
		if (key == null || value == null) {
			throw new NullPointerException();
		}
	}

	private ConcurrentHashMap<Integer, Integer> ensureOverflow() {
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow == null) {
			overflow = new ConcurrentHashMap<>();
			atn.ll1Overflow = overflow;
		}
		return overflow;
	}

	private Integer readLocked(int k) {
		ATN.Ll1Table table = atn.ll1Table;
		int idx = ATN.denseIndexForPacked(k, table);
		if (idx >= 0) {
			int v = table.dense[idx] & 0xFF;
			if (v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
				return Integer.valueOf(v);
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		return overflow != null ? overflow.get(Integer.valueOf(k)) : null;
	}

	private void publishDenseUpdateLocked(@NotNull ATN.Ll1Table table, int idx, byte newVal) {
		if (table.dense[idx] == newVal) {
			return;
		}
		byte[] next = table.dense.clone();
		next[idx] = newVal;
		atn.ll1Table = new ATN.Ll1Table(next, table.stride, table.decisionCount);
	}

	private void writeLocked(int k, int v) {
		ATN.Ll1Table table = atn.ll1Table;
		int idx = ATN.denseIndexForPacked(k, table);
		if (idx >= 0 && v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
			publishDenseUpdateLocked(table, idx, (byte) v);
			ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
			if (overflow != null) {
				overflow.remove(Integer.valueOf(k));
			}
		}
		else {
			ensureOverflow().put(Integer.valueOf(k), Integer.valueOf(v));
			if (idx >= 0) {
				publishDenseUpdateLocked(table, idx, (byte) 0);
			}
		}
	}

	private void removeLocked(int k) {
		ATN.Ll1Table table = atn.ll1Table;
		int idx = ATN.denseIndexForPacked(k, table);
		if (idx >= 0) {
			publishDenseUpdateLocked(table, idx, (byte) 0);
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow != null) {
			overflow.remove(Integer.valueOf(k));
		}
	}

	/**
	 * Returns the alternative stored for packed key {@code key}. A dense hit in {@code 1..ATN.MAX_LL1_DENSE_ALT} wins; otherwise the overflow map is read.
	 *
	 * @param key packed {@code (decision << 16) | token}, or a non-integer
	 * @return the alternative, or {@code null} when the key is absent or not an {@link Integer}
	 */
	@Override
	public Integer get(Object key) {
		if (!(key instanceof Integer)) {
			return null;
		}
		int k = ((Integer) key).intValue();
		ATN.Ll1Table table = atn.ll1Table;
		int idx = ATN.denseIndexForPacked(k, table);
		if (idx >= 0) {
			int v = table.dense[idx] & 0xFF;
			if (v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
				return Integer.valueOf(v);
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		return overflow != null ? overflow.get(key) : null;
	}

	/**
	 * Stores {@code value} for {@code key}, under {@link ATN#ll1Lock}. Values in the dense range replace the dense slot and drop any overflow entry.
	 *
	 * @param key packed key
	 * @param value alternative to store
	 * @return the previous alternative, or {@code null}
	 * @throws NullPointerException if {@code key} or {@code value} is {@code null}
	 */
	@Override
	public Integer put(Integer key, Integer value) {
		requireKeyValue(key, value);
		int k = key.intValue();
		int v = value.intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			writeLocked(k, v);
			return prev;
		}
	}

	/**
	 * Removes {@code key} from the dense table and the overflow map.
	 *
	 * @param key packed key, or a non-integer
	 * @return the previous alternative, or {@code null} when the key was absent or not an {@link Integer}
	 */
	@Override
	public Integer remove(Object key) {
		if (!(key instanceof Integer)) {
			return null;
		}
		int k = ((Integer) key).intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			if (prev != null) {
				removeLocked(k);
			}
			return prev;
		}
	}

	/**
	 * Replaces a non-empty dense table with a zeroed copy and clears the overflow map.
	 */
	@Override
	public void clear() {
		synchronized (atn.ll1Lock) {
			ATN.Ll1Table table = atn.ll1Table;
			if (table != null && table.dense.length > 0) {
				atn.ll1Table = new ATN.Ll1Table(new byte[table.dense.length], table.stride, table.decisionCount);
			}
			ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
			if (overflow != null) {
				overflow.clear();
			}
		}
	}

	/**
	 * Counts dense alternatives in range and the overflow entries.
	 *
	 * @return the number of stored alternatives
	 */
	@Override
	public int size() {
		int count = 0;
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null) {
			byte[] dense = table.dense;
			for (int i = 0; i < dense.length; i++) {
				int v = dense[i] & 0xFF;
				if (v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
					count++;
				}
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow != null) {
			count += overflow.size();
		}
		return count;
	}

	/**
	 * Returns whether neither the dense table nor the overflow map holds an alternative.
	 *
	 * @return {@code true} when no alternative is stored
	 */
	@Override
	public boolean isEmpty() {
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow != null && !overflow.isEmpty()) {
			return false;
		}
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null) {
			byte[] dense = table.dense;
			for (int i = 0; i < dense.length; i++) {
				int v = dense[i] & 0xFF;
				if (v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Returns whether {@link #get(Object)} finds {@code key}.
	 *
	 * @param key packed key
	 * @return {@code true} when an alternative is stored for {@code key}
	 */
	@Override
	public boolean containsKey(Object key) {
		return get(key) != null;
	}

	/**
	 * Returns whether {@code value} is stored in a dense slot or the overflow map.
	 *
	 * @param value alternative to find
	 * @return {@code true} when that alternative is present
	 */
	@Override
	public boolean containsValue(Object value) {
		if (!(value instanceof Integer)) {
			return false;
		}
		int target = ((Integer) value).intValue();
		if (target > 0 && target <= ATN.MAX_LL1_DENSE_ALT) {
			ATN.Ll1Table table = atn.ll1Table;
			if (table != null) {
				byte[] dense = table.dense;
				byte targetByte = (byte) target;
				for (int i = 0; i < dense.length; i++) {
					if (dense[i] == targetByte) {
						return true;
					}
				}
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		return overflow != null && overflow.containsValue(value);
	}

	/**
	 * Stores {@code value} only when {@code key} is absent.
	 *
	 * @param key packed key
	 * @param value alternative to store
	 * @return the existing alternative, or {@code null} when {@code value} was stored
	 * @throws NullPointerException if {@code key} or {@code value} is {@code null}
	 */
	@Override
	public Integer putIfAbsent(Integer key, Integer value) {
		requireKeyValue(key, value);
		int k = key.intValue();
		int v = value.intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			if (prev != null) {
				return prev;
			}
			writeLocked(k, v);
			return null;
		}
	}

	/**
	 * Removes {@code key} only when its current alternative equals {@code value}.
	 *
	 * @param key packed key
	 * @param value alternative that must match
	 * @return {@code true} when the entry was removed
	 */
	@Override
	public boolean remove(Object key, Object value) {
		if (!(key instanceof Integer) || !(value instanceof Integer)) {
			return false;
		}
		int k = ((Integer) key).intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			if (prev != null && prev.equals(value)) {
				removeLocked(k);
				return true;
			}
			return false;
		}
	}

	/**
	 * Replaces {@code key} when its current alternative equals {@code oldValue}.
	 *
	 * @param key packed key
	 * @param oldValue alternative that must match
	 * @param newValue alternative to store
	 * @return {@code true} when the entry was replaced
	 * @throws NullPointerException if any argument is {@code null}
	 */
	@Override
	public boolean replace(Integer key, Integer oldValue, Integer newValue) {
		if (key == null || oldValue == null || newValue == null) {
			throw new NullPointerException();
		}
		int k = key.intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			if (prev != null && prev.equals(oldValue)) {
				writeLocked(k, newValue.intValue());
				return true;
			}
			return false;
		}
	}

	/**
	 * Replaces the alternative for {@code key} when the key is already present.
	 *
	 * @param key packed key
	 * @param value alternative to store
	 * @return the previous alternative, or {@code null} when {@code key} was absent
	 * @throws NullPointerException if {@code key} or {@code value} is {@code null}
	 */
	@Override
	public Integer replace(Integer key, Integer value) {
		requireKeyValue(key, value);
		int k = key.intValue();
		synchronized (atn.ll1Lock) {
			Integer prev = readLocked(k);
			if (prev != null) {
				writeLocked(k, value.intValue());
			}
			return prev;
		}
	}

	/**
	 * Returns the cached entry-set view. Iteration snapshots the dense slots and overflow entries.
	 *
	 * @return the entry set
	 */
	@Override
	public Set<Entry<Integer, Integer>> entrySet() {
		Set<Entry<Integer, Integer>> es = entrySet;
		if (es == null) {
			es = new EntrySet();
			entrySet = es;
		}
		return es;
	}

	private List<Entry<Integer, Integer>> snapshotEntries() {
		List<Entry<Integer, Integer>> list = new ArrayList<>();
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null && table.stride > 0) {
			byte[] dense = table.dense;
			int stride = table.stride;
			for (int i = 0; i < dense.length; i++) {
				int v = dense[i] & 0xFF;
				if (v > 0 && v <= ATN.MAX_LL1_DENSE_ALT) {
					int decision = i / stride;
					int token = i - decision * stride;
					list.add(new LiveEntry((decision << 16) + token, v));
				}
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow != null) {
			for (Map.Entry<Integer, Integer> e : overflow.entrySet()) {
				list.add(new LiveEntry(e.getKey().intValue(), e.getValue().intValue()));
			}
		}
		return list;
	}

	private final class EntrySet extends AbstractSet<Entry<Integer, Integer>> {
		/**
		 * Returns an iterator over a snapshot of the current entries.
		 *
		 * @return the snapshot iterator
		 */
		@Override
		public Iterator<Entry<Integer, Integer>> iterator() {
			final List<Entry<Integer, Integer>> snap = snapshotEntries();
			return new Iterator<Entry<Integer, Integer>>() {
				private int cursor;
				private Entry<Integer, Integer> last;

				/**
				 * Returns whether the snapshot has another entry.
				 *
				 * @return {@code true} when the cursor has not reached the end
				 */
				@Override
				public boolean hasNext() {
					return cursor < snap.size();
				}

				/**
				 * Returns the next snapshot entry.
				 *
				 * @return the next entry
				 * @throws NoSuchElementException if the cursor is already at the end
				 */
				@Override
				public Entry<Integer, Integer> next() {
					if (cursor >= snap.size()) {
						throw new NoSuchElementException();
					}
					last = snap.get(cursor++);
					return last;
				}

				/**
				 * Removes the entry most recently returned by {@code next}.
				 *
				 * @throws IllegalStateException if {@code next} has not been called, or this entry was already removed
				 */
				@Override
				public void remove() {
					if (last == null) {
						throw new IllegalStateException();
					}
					ConcurrentIntIntMapView.this.remove(last.getKey());
					last = null;
				}
			};
		}

		/**
		 * Returns {@link ConcurrentIntIntMapView#size()}.
		 *
		 * @return the map size
		 */
		@Override
		public int size() {
			return ConcurrentIntIntMapView.this.size();
		}

		/**
		 * Returns {@link ConcurrentIntIntMapView#isEmpty()}.
		 *
		 * @return {@code true} when the map is empty
		 */
		@Override
		public boolean isEmpty() {
			return ConcurrentIntIntMapView.this.isEmpty();
		}

		/**
		 * Clears the map.
		 */
		@Override
		public void clear() {
			ConcurrentIntIntMapView.this.clear();
		}

		/**
		 * Returns whether {@code o} is an entry whose key and value are currently in the map.
		 *
		 * @param o candidate entry
		 * @return {@code true} when the map contains that entry
		 */
		@Override
		public boolean contains(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}
			Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
			Object val = ConcurrentIntIntMapView.this.get(e.getKey());
			return val != null && val.equals(e.getValue());
		}

		/**
		 * Removes the map entry equal to {@code o}.
		 *
		 * @param o candidate entry
		 * @return {@code true} when that key and value were removed
		 */
		@Override
		public boolean remove(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}
			Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
			return ConcurrentIntIntMapView.this.remove(e.getKey(), e.getValue());
		}
	}

	private final class LiveEntry implements Entry<Integer, Integer> {
		private final int key;
		private int value;

		/**
		 * Records one packed key and alternative.
		 *
		 * @param key packed {@code (decision << 16) + token}
		 * @param value stored alternative
		 */
		LiveEntry(int key, int value) {
			this.key = key;
			this.value = value;
		}

		/**
		 * Returns the packed key.
		 *
		 * @return the key
		 */
		@Override
		public Integer getKey() {
			return Integer.valueOf(key);
		}

		/**
		 * Returns the alternative stored in this entry.
		 *
		 * @return the alternative
		 */
		@Override
		public Integer getValue() {
			return Integer.valueOf(value);
		}

		/**
		 * Replaces this entry's alternative in the map and in this entry.
		 *
		 * @param newValue alternative to store
		 * @return the previous map value
		 * @throws NullPointerException if {@code newValue} is {@code null}
		 */
		@Override
		public Integer setValue(Integer newValue) {
			if (newValue == null) {
				throw new NullPointerException();
			}
			Integer prev = ConcurrentIntIntMapView.this.put(Integer.valueOf(key), newValue);
			this.value = newValue.intValue();
			return prev;
		}

		/**
		 * Compares key and value with another map entry.
		 *
		 * @param o object to compare
		 * @return {@code true} when {@code o} is an entry with the same key and value
		 */
		@Override
		public boolean equals(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}
			Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
			return Objects.equals(getKey(), e.getKey()) && Objects.equals(getValue(), e.getValue());
		}

		/**
		 * Returns {@code keyHash ^ valueHash}.
		 *
		 * @return the entry hash code
		 */
		@Override
		public int hashCode() {
			return Integer.hashCode(key) ^ Integer.hashCode(value);
		}

		/**
		 * Returns {@code key=value}.
		 *
		 * @return the entry text
		 */
		@Override
		public String toString() {
			return key + "=" + value;
		}
	}
}
