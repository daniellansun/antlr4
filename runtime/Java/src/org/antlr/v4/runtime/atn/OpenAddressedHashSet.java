/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.ObjectHashSet;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Package-private JDK {@link Set} over an open-addressed HPPC table with
 * O(1) empty {@link #clear()}.
 *
 * <p>
 * Used on the epsilon-closure busy-set hot path so production code keeps the
 * open-addressed storage (no per-element entry objects) while every
 * {@code public}/{@code protected} API surface speaks only JDK collection
 * interfaces. Subclasses of {@link ParserATNSimulator} therefore override
 * {@link ParserATNSimulator#closure(ATNConfig, ATNConfigSet, ATNConfigSet, Set, boolean, boolean, PredictionContextCache, int, boolean)}
 * with a standard {@link Set} parameter and never depend on HPPC types.</p>
 *
 * <p>
 * PERF: {@link #add}, {@link #contains}, {@link #remove}, {@link #clear},
 * {@link #size}, and {@link #isEmpty} are thin delegates. {@link #clear()} is
 * O(1) when the set is already empty (stock HPPC always
 * {@link java.util.Arrays#fill fills} the table); only a non-empty table pays
 * bulk zero. The set object is allocated once per {@link EpsilonClosure} and
 * retained across predictions; only the underlying open-addressed table
 * grows.</p>
 *
 * <p>
 * Not part of the published API. Same-package tests exercise this type via
 * {@link EpsilonClosure#retainedBusy()} and direct construction.</p>
 *
 * @param <E> element type (value equality via {@link Object#equals} /
 * {@link Object#hashCode}, matching HPPC's default strategy)
 */
final class OpenAddressedHashSet<E> extends AbstractSet<E> {

	/**
	 * Private HPPC subclass adding O(k) slot-tracked sparse {@link #clear()}
	 * while keeping {@link OpenAddressedHashSet} a composition-only JDK
	 * {@link Set} adapter (not assignable from {@link ObjectHashSet}).
	 */
	private static final class TrackedObjectHashSet<E> extends ObjectHashSet<E> {
		private static final int MAX_SPARSE_TRACK = 64;
		private static final int MIN_TRACK_TABLE_LEN = 64;

		private int[] touchedSlots;
		private int trackedCount;

		TrackedObjectHashSet(int expectedElements) {
			super(expectedElements);
		}

		@Override
		protected void allocateBuffers(int arraySize) {
			super.allocateBuffers(arraySize);
			trackedCount = isEmpty() ? 0 : -1;
			if (arraySize >= MIN_TRACK_TABLE_LEN && touchedSlots == null) {
				touchedSlots = new int[MAX_SPARSE_TRACK];
			}
		}

		@Override
		public boolean add(E e) {
			int idx = indexOf(e);
			if (idx >= 0) {
				return false;
			}
			int tc = trackedCount;
			int[] slots = touchedSlots;
			if (tc >= 0 && slots != null && e != null) {
				if (tc < slots.length && assigned != resizeAt) {
					slots[tc] = ~idx;
					trackedCount = tc + 1;
				}
				else {
					trackedCount = -1;
				}
			}
			indexInsert(idx, e);
			return true;
		}

		@Override
		public boolean remove(E e) {
			trackedCount = -1;
			return super.remove(e);
		}

		@Override
		public void clear() {
			if (isEmpty()) {
				trackedCount = 0;
				return;
			}
			int tc = trackedCount;
			int[] slots = touchedSlots;
			if (tc >= 0 && slots != null
				&& (long) tc * ATNConfigSet.SPARSE_CLEAR_CAPACITY_FACTOR < keys.length) {
				final Object[] k = this.keys;
				for (int i = 0; i < tc; i++) {
					k[slots[i]] = null;
				}
				hasEmptyKey = false;
				assigned = 0;
				trackedCount = 0;
				return;
			}
			super.clear();
			trackedCount = 0;
		}
	}

	private final TrackedObjectHashSet<E> storage;

	/**
	 * @param expectedElements expected element count used as a capacity hint
	 * for the underlying open-addressed table (same contract as
	 * {@link ObjectHashSet#ObjectHashSet(int)})
	 */
	OpenAddressedHashSet(int expectedElements) {
		this.storage = new TrackedObjectHashSet<>(expectedElements);
	}

	@Override
	public boolean add(E e) {
		return storage.add(e);
	}

	@Override
	@SuppressWarnings("unchecked")
	public boolean contains(Object o) {
		// HPPC erases KType to Object; the cast is the standard Set pattern.
		return storage.contains((E)o);
	}

	@Override
	@SuppressWarnings("unchecked")
	public boolean remove(Object o) {
		return storage.remove((E)o);
	}

	/**
	 * Clears all elements. Already-empty sets return immediately; sparse large
	 * tables clear only the tracked slots in O(k).
	 */
	@Override
	public void clear() {
		storage.clear();
	}

	@Override
	public int size() {
		return storage.size();
	}

	@Override
	public boolean isEmpty() {
		return storage.isEmpty();
	}

	@Override
	public Object[] toArray() {
		return storage.toArray();
	}

	/**
	 * Iterator over a snapshot of current members. {@link Iterator#remove()} is
	 * supported by delegating to {@link #remove(Object)}. A snapshot avoids
	 * concurrent-modification hazards against HPPC's open-addressed table
	 * (whose native cursor iterator does not support removal).
	 *
	 * <p>Iteration order is unspecified and may change after structural
	 * modification, matching typical hash-set contracts. Snapshot iterators do
	 * not reflect elements added after the iterator was created.</p>
	 */
	@Override
	public Iterator<E> iterator() {
		return new SnapshotIterator(storage.toArray());
	}

	/**
	 * Snapshot iterator over elements present when {@link #iterator()} was
	 * called. Removal mutates the live set, not the snapshot array.
	 */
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
			lastReturned = (E)elements[index++];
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
