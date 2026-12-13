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
			if (v != 0 && v != ATN.LL1_NO_VIABLE_ALT) {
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
			if (v != 0 && v != ATN.LL1_NO_VIABLE_ALT) {
				return Integer.valueOf(v);
			}
		}
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		return overflow != null ? overflow.get(key) : null;
	}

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

	@Override
	public int size() {
		int count = 0;
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null) {
			byte[] dense = table.dense;
			for (int i = 0; i < dense.length; i++) {
				int v = dense[i] & 0xFF;
				if (v != 0 && v != ATN.LL1_NO_VIABLE_ALT) {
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
				if (v != 0 && v != ATN.LL1_NO_VIABLE_ALT) {
					return false;
				}
			}
		}
		return true;
	}

	@Override
	public boolean containsKey(Object key) {
		return get(key) != null;
	}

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
				if (v != 0 && v != ATN.LL1_NO_VIABLE_ALT) {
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
		@Override
		public Iterator<Entry<Integer, Integer>> iterator() {
			final List<Entry<Integer, Integer>> snap = snapshotEntries();
			return new Iterator<Entry<Integer, Integer>>() {
				private int cursor;
				private Entry<Integer, Integer> last;

				@Override
				public boolean hasNext() {
					return cursor < snap.size();
				}

				@Override
				public Entry<Integer, Integer> next() {
					if (cursor >= snap.size()) {
						throw new NoSuchElementException();
					}
					last = snap.get(cursor++);
					return last;
				}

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

		@Override
		public int size() {
			return ConcurrentIntIntMapView.this.size();
		}

		@Override
		public boolean isEmpty() {
			return ConcurrentIntIntMapView.this.isEmpty();
		}

		@Override
		public void clear() {
			ConcurrentIntIntMapView.this.clear();
		}

		@Override
		public boolean contains(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}
			Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
			Object val = ConcurrentIntIntMapView.this.get(e.getKey());
			return val != null && val.equals(e.getValue());
		}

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

		LiveEntry(int key, int value) {
			this.key = key;
			this.value = value;
		}

		@Override
		public Integer getKey() {
			return Integer.valueOf(key);
		}

		@Override
		public Integer getValue() {
			return Integer.valueOf(value);
		}

		@Override
		public Integer setValue(Integer newValue) {
			if (newValue == null) {
				throw new NullPointerException();
			}
			Integer prev = ConcurrentIntIntMapView.this.put(Integer.valueOf(key), newValue);
			this.value = newValue.intValue();
			return prev;
		}

		@Override
		public boolean equals(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}
			Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
			return Objects.equals(getKey(), e.getKey()) && Objects.equals(getValue(), e.getValue());
		}

		@Override
		public int hashCode() {
			return Integer.hashCode(key) ^ Integer.hashCode(value);
		}

		@Override
		public String toString() {
			return key + "=" + value;
		}
	}
}
