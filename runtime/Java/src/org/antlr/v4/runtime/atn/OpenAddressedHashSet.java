/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Package-private monomorphic JDK {@link Set} backed directly by a pure-Java
 * 0.75-load-factor open-addressed table sharing {@link OpenTableBase} mixing,
 * O(1) empty {@link #clear()}, O(k) sparse clear, and dense-clear shrinking.
 *
 * <p>Every {@code public} / {@code protected} API surface speaks only JDK
 * {@link Set}.</p>
 *
 * @param <E> element type (value equality via {@link Object#equals} /
 * {@link Object#hashCode})
 */
final class OpenAddressedHashSet<E> extends AbstractSet<E> {

	private Object[] keys;
	private int mask;
	private int resizeAt;
	private int assigned;
	private boolean hasNull;
	private int[] usedSlots;
	private int usedCount = -1;

	OpenAddressedHashSet(int expectedElements) {
		int cap = OpenTableBase.capacityFor(expectedElements, false, OpenTableBase.MAX_CAPACITY);
		this.keys = new Object[cap];
		this.mask = cap - 1;
		this.resizeAt = OpenTableBase.resizeThreshold(cap, false);
	}

	int capacity() {
		return keys.length;
	}

	@Override
	public boolean add(E e) {
		if (e == null) {
			if (hasNull) {
				return false;
			}
			hasNull = true;
			return true;
		}
		final Object[] k = this.keys;
		final int m = this.mask;
		int slot = OpenTableBase.mix32(e.hashCode()) & m;
		Object existing;
		while ((existing = k[slot]) != null) {
			if (existing == e || existing.equals(e)) {
				return false;
			}
			slot = (slot + 1) & m;
		}
		if (assigned >= resizeAt) {
			usedCount = -1;
			insertAndRehash(slot, e);
			return true;
		}
		k[slot] = e;
		assigned++;
		int uc = usedCount;
		int[] slots = usedSlots;
		if (uc >= 0 && slots != null) {
			if (uc < slots.length) {
				slots[uc] = slot;
				usedCount = uc + 1;
			}
			else {
				usedCount = -1;
			}
		}
		return true;
	}

	private void insertAndRehash(int slot, E e) {
		final Object[] oldKeys = this.keys;
		final int oldCap = oldKeys.length;
		final int newCap = OpenTableBase.growCapacityOrThrow(
			oldCap, assigned, OpenTableBase.MAX_CAPACITY, "OpenAddressedHashSet");
		if (newCap == oldCap) {
			oldKeys[slot] = e;
			assigned++;
			return;
		}
		final int newMask = newCap - 1;
		final Object[] newKeys = new Object[newCap];
		for (int i = 0; i < oldCap; i++) {
			Object existing = oldKeys[i];
			if (existing != null) {
				int ns = OpenTableBase.mix32(existing.hashCode()) & newMask;
				while (newKeys[ns] != null) {
					ns = (ns + 1) & newMask;
				}
				newKeys[ns] = existing;
			}
		}
		int ns = OpenTableBase.mix32(e.hashCode()) & newMask;
		while (newKeys[ns] != null) {
			ns = (ns + 1) & newMask;
		}
		newKeys[ns] = e;
		assigned++;
		this.keys = newKeys;
		this.mask = newMask;
		this.resizeAt = OpenTableBase.resizeThreshold(newCap, false);
		this.usedCount = -1;
	}

	@Override
	public boolean contains(Object o) {
		if (o == null) {
			return hasNull;
		}
		final Object[] k = this.keys;
		final int m = this.mask;
		int slot = OpenTableBase.mix32(o.hashCode()) & m;
		Object existing;
		while ((existing = k[slot]) != null) {
			if (existing == o || existing.equals(o)) {
				return true;
			}
			slot = (slot + 1) & m;
		}
		return false;
	}

	@Override
	public boolean remove(Object o) {
		if (o == null) {
			if (!hasNull) {
				return false;
			}
			hasNull = false;
			return true;
		}
		final Object[] k = this.keys;
		final int m = this.mask;
		int slot = OpenTableBase.mix32(o.hashCode()) & m;
		Object existing;
		while ((existing = k[slot]) != null) {
			if (existing == o || existing.equals(o)) {
				usedCount = -1;
				int gap = slot;
				while (true) {
					slot = (slot + 1) & m;
					Object next = k[slot];
					if (next == null) {
						break;
					}
					int ideal = OpenTableBase.mix32(next.hashCode()) & m;
					if (((slot - ideal) & m) >= ((slot - gap) & m)) {
						k[gap] = next;
						gap = slot;
					}
				}
				k[gap] = null;
				assigned--;
				return true;
			}
			slot = (slot + 1) & m;
		}
		return false;
	}

	@Override
	public void clear() {
		if (assigned == 0 && !hasNull) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		hasNull = false;
		final Object[] k = this.keys;
		final int cap = k.length;
		if (usedCount >= 0 && usedSlots != null
			&& (long) usedCount * OpenTableBase.SPARSE_CLEAR_CAPACITY_FACTOR < cap) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				k[slots[i]] = null;
			}
			assigned = 0;
			usedCount = 0;
			return;
		}
		if (cap > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
			int minCap = OpenTableBase.MIN_CAPACITY;
			this.keys = new Object[minCap];
			this.mask = minCap - 1;
			this.resizeAt = OpenTableBase.resizeThreshold(minCap, false);
			this.usedSlots = null;
			this.usedCount = -1;
			this.assigned = 0;
			return;
		}
		Arrays.fill(k, null);
		assigned = 0;
		if (cap >= OpenTableBase.MIN_TRACK_TABLE_LEN) {
			if (usedSlots == null) {
				usedSlots = new int[OpenTableBase.DEFAULT_SPARSE_TRACK];
			}
			usedCount = 0;
		}
		else {
			usedCount = -1;
		}
	}

	@Override
	public int size() {
		return assigned + (hasNull ? 1 : 0);
	}

	@Override
	public boolean isEmpty() {
		return assigned == 0 && !hasNull;
	}

	/**
	 * Returns a snapshot iterator: structural changes made after this call
	 * (including {@link Iterator#remove()}, whose open-addressing deletion
	 * shifts later slots backwards) are never observed, so bulk
	 * {@link java.util.Collection} operations inherited from
	 * {@link AbstractSet} remain correct.
	 */
	@Override
	public Iterator<E> iterator() {
		return new SnapshotIterator(snapshot());
	}

	private Object[] snapshot() {
		Object[] out = new Object[size()];
		int n = 0;
		if (hasNull) {
			out[n++] = null;
		}
		final Object[] k = keys;
		for (int i = 0; i < k.length && n < out.length; i++) {
			if (k[i] != null) {
				out[n++] = k[i];
			}
		}
		return out;
	}

	private final class SnapshotIterator implements Iterator<E> {

		private final Object[] elements;
		private int index;
		private E lastReturned;
		private boolean canRemove;

		SnapshotIterator(Object[] elements) {
			this.elements = elements;
		}

		@Override
		public boolean hasNext() {
			return index < elements.length;
		}

		@Override
		@SuppressWarnings("unchecked")
		public E next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}
			lastReturned = (E) elements[index++];
			canRemove = true;
			return lastReturned;
		}

		@Override
		public void remove() {
			if (!canRemove) {
				throw new IllegalStateException();
			}
			OpenAddressedHashSet.this.remove(lastReturned);
			canRemove = false;
		}
	}
}
