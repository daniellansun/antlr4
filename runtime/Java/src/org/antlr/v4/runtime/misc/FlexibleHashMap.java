/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A limited map (many unsupported operations) that lets me use
 * varying hashCode/equals.
 *
 * @param <K> key type
 * @param <V> value type
 */
public class FlexibleHashMap<K,V> implements Map<K, V> {
	/**
	 * Default number of buckets. The constructor rounds the requested size up to a power of two.
	 */
	public static final int INITAL_CAPACITY = 16; // must be power of 2

	/**
	 * Default bucket-capacity constant kept for callers that pass it to the constructor.
	 */
	public static final int INITAL_BUCKET_CAPACITY = 8;

	/**
	 * Fraction of the bucket count at which {@link #expand()} runs.
	 */
	public static final double LOAD_FACTOR = 0.75;
	private static final int MAXIMUM_CAPACITY = 1 << 30;

	/**
	 * One key and value stored in a bucket.
	 *
	 * @param <K> key type
	 * @param <V> value type
	 */
	public static class Entry<K, V> {
		/**
		 * The key. It is not replaced after construction.
		 */
		public final K key;

		/**
		 * The value. {@link FlexibleHashMap#put} replaces it in place.
		 */
		public V value;

		/**
		 * Creates an entry.
		 *
		 * @param key stored key
		 * @param value stored value
		 */
		public Entry(K key, V value) { this.key = key; this.value = value; }

		/**
		 * Returns {@code key:value}.
		 *
		 * @return the entry text
		 */
		@Override
		public String toString() {
			return key.toString()+":"+value.toString();
		}
	}

	/**
	 * Comparator used for key lookup. A {@code null} constructor argument
	 * is replaced with {@link ObjectEqualityComparator#INSTANCE}.
	 */
	@NotNull
	protected final AbstractEqualityComparator<? super K> comparator;

	/**
	 * Buckets of entries. A {@code null} bucket is empty.
	 */
	protected LinkedList<Entry<K, V>>[] buckets;

	/**
	 * How many entries are stored.
	 */
	protected int n = 0;

	/**
	 * Increased by 4 when {@link #expand()} installs a larger table.
	 */
	protected int currentPrime = 1; // jump by 4 primes each expand or whatever

	/**
	 * Entry count at which the next insertion expands the table.
	 */
	protected int threshold;

	/**
	 * Bucket count installed by the constructor and restored by {@link #clear()}.
	 */
	protected final int initialCapacity;

	/**
	 * Bucket-capacity value stored from the constructor. It is not used to size the linked lists.
	 */
	protected final int initialBucketCapacity;

	/**
	 * Creates a map that uses {@link ObjectEqualityComparator#INSTANCE}.
	 */
	public FlexibleHashMap() {
		this(null, INITAL_CAPACITY, INITAL_BUCKET_CAPACITY);
	}

	/**
	 * Creates a map with the default capacities.
	 *
	 * @param comparator key comparator, or {@code null} for {@link ObjectEqualityComparator#INSTANCE}
	 */
	public FlexibleHashMap(@Nullable AbstractEqualityComparator<? super K> comparator) {
		this(comparator, INITAL_CAPACITY, INITAL_BUCKET_CAPACITY);
	}

	/**
	 * Creates a map. {@code initialCapacity} is rounded up to a power of two.
	 *
	 * @param comparator key comparator, or {@code null} for {@link ObjectEqualityComparator#INSTANCE}
	 * @param initialCapacity requested bucket count
	 * @param initialBucketCapacity stored but not used to size the linked lists
	 */
	public FlexibleHashMap(@Nullable AbstractEqualityComparator<? super K> comparator, int initialCapacity, int initialBucketCapacity) {
		if (comparator == null) {
			comparator = ObjectEqualityComparator.INSTANCE;
		}

		int capacity = tableSizeFor(initialCapacity);
		this.comparator = comparator;
		this.initialCapacity = capacity;
		this.initialBucketCapacity = initialBucketCapacity;
		this.threshold = (int)Math.floor(capacity * LOAD_FACTOR);
		this.buckets = createEntryListArray(capacity);
	}

	private static int tableSizeFor(int cap) {
		if (cap <= 1) {
			return 1;
		}
		if (cap >= MAXIMUM_CAPACITY) {
			return MAXIMUM_CAPACITY;
		}
		return Integer.highestOneBit(cap - 1) << 1;
	}

	private static <K, V> LinkedList<Entry<K, V>>[] createEntryListArray(int length) {
		@SuppressWarnings("unchecked")
		LinkedList<Entry<K, V>>[] result = (LinkedList<Entry<K, V>>[])new LinkedList<?>[length];
		return result;
	}

	/**
	 * Returns the bucket index for {@code key}.
	 *
	 * @param key key to hash
	 * @return {@code comparator.hashCode(key)} masked to the bucket count
	 */
	protected int getBucket(K key) {
		int hash = comparator.hashCode(key);
		int b = hash & (buckets.length-1); // assumes len is power of 2
		return b;
	}

	/**
	 * Returns the value stored for {@code key}. A {@code null} key returns {@code null}.
	 *
	 * @param key key to look up
	 * @return the stored value, or {@code null} when the key is absent or {@code null}
	 */
	@Override
	public V get(Object key) {
		@SuppressWarnings("unchecked")
		K typedKey = (K)key;
		if ( key==null ) return null;
		int b = getBucket(typedKey);
		LinkedList<Entry<K, V>> bucket = buckets[b];
		if ( bucket==null ) return null; // no bucket
		for (Entry<K, V> e : bucket) {
			if ( comparator.equals(e.key, typedKey) ) {
				return e.value;
			}
		}
		return null;
	}

	/**
	 * Stores {@code value} under {@code key}. A {@code null} key is ignored.
	 * An existing key is updated in place.
	 *
	 * @param key key to store
	 * @param value value to store
	 * @return the previous value, or {@code null} when the key was absent or {@code null}
	 */
	@Override
	public V put(K key, V value) {
		if ( key==null ) return null;
		if ( n > threshold ) expand();
		int b = getBucket(key);
		LinkedList<Entry<K, V>> bucket = buckets[b];
		if ( bucket==null ) {
			bucket = buckets[b] = new LinkedList<>();
		}
		for (Entry<K, V> e : bucket) {
			if ( comparator.equals(e.key, key) ) {
				V prev = e.value;
				e.value = value;
				return prev;
			}
		}
		// not there
		bucket.add(new Entry<>(key, value));
		n++;
		return null;
	}

	/**
	 * This operation is not supported.
	 *
	 * @param key key that would be removed
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public V remove(Object key) {
		throw new UnsupportedOperationException();
	}

	/**
	 * This operation is not supported.
	 *
	 * @param m map that would be copied
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		throw new UnsupportedOperationException();
	}

	/**
	 * This operation is not supported.
	 *
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public Set<K> keySet() {
		throw new UnsupportedOperationException();
	}

	/**
	 * Returns the stored values in a new list.
	 *
	 * @return the values
	 */
	@Override
	public Collection<V> values() {
		List<V> a = new ArrayList<>(size());
		for (LinkedList<Entry<K, V>> bucket : buckets) {
			if ( bucket==null ) continue;
			for (Entry<K, V> e : bucket) {
				a.add(e.value);
			}
		}
		return a;
	}

	/**
	 * This operation is not supported.
	 *
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public Set<Map.Entry<K, V>> entrySet() {
		throw new UnsupportedOperationException();
	}

	/**
	 * Returns {@code true} when {@link #get(Object)} returns non-null.
	 * A stored {@code null} value is reported as absent.
	 *
	 * @param key key to test
	 * @return {@code true} when {@code get} returns non-null
	 */
	@Override
	public boolean containsKey(Object key) {
		return get(key)!=null;
	}

	/**
	 * This operation is not supported.
	 *
	 * @param value value that would be tested
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public boolean containsValue(Object value) {
		throw new UnsupportedOperationException();
	}

	/**
	 * Returns a MurmurHash of the stored keys.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		for (LinkedList<Entry<K, V>> bucket : buckets) {
			if ( bucket==null ) continue;
			for (Entry<K, V> e : bucket) {
				if ( e==null ) break;
				hash = MurmurHash.update(hash, comparator.hashCode(e.key));
			}
		}

		hash = MurmurHash.finish(hash, size());
		return hash;
	}

	/**
	 * This operation is not supported.
	 *
	 * @param o object that would be compared
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public boolean equals(Object o) {
		throw new UnsupportedOperationException();
	}

	/**
	 * Doubles the bucket count and rehashes every entry.
	 * At {@code MAXIMUM_CAPACITY} the threshold becomes {@link Integer#MAX_VALUE} and the table is left unchanged.
	 * A failure while rehashing restores the previous table.
	 */
	protected void expand() {
		LinkedList<Entry<K, V>>[] old = buckets;
		if (old.length >= MAXIMUM_CAPACITY) {
			threshold = Integer.MAX_VALUE;
			return;
		}
		int oldThreshold = threshold;
		int oldPrime = currentPrime;
		int newCapacity = old.length >= (MAXIMUM_CAPACITY >>> 1) ? MAXIMUM_CAPACITY : old.length << 1;
		LinkedList<Entry<K, V>>[] newTable = createEntryListArray(newCapacity);
		currentPrime = oldPrime + 4;
		buckets = newTable;
		threshold = (int)(newCapacity * LOAD_FACTOR);
		boolean completed = false;
		try {
			for (LinkedList<Entry<K, V>> bucket : old) {
				if (bucket != null) {
					rehashBucket(bucket, newTable);
				}
			}
			completed = true;
		}
		finally {
			if (!completed) {
				buckets = old;
				threshold = oldThreshold;
				currentPrime = oldPrime;
			}
		}
	}

	private void rehashBucket(LinkedList<Entry<K, V>> bucket, LinkedList<Entry<K, V>>[] newTable) {
		for (Entry<K, V> e : bucket) {
			if (e == null) {
				break;
			}
			int b = getBucket(e.key);
			LinkedList<Entry<K, V>> target = newTable[b];
			if (target == null) {
				target = new LinkedList<>();
				newTable[b] = target;
			}
			target.add(e);
		}
	}

	/**
	 * Returns the number of stored entries.
	 *
	 * @return {@link #n}
	 */
	@Override
	public int size() {
		return n;
	}

	/**
	 * Returns {@code true} when no entries are stored.
	 *
	 * @return {@code true} when {@link #n} is 0
	 */
	@Override
	public boolean isEmpty() {
		return n==0;
	}

	/**
	 * Drops every entry and allocates a new bucket array of {@link #initialCapacity}.
	 */
	@Override
	public void clear() {
		buckets = createEntryListArray(this.initialCapacity);
		n = 0;
		threshold = (int)Math.floor(this.initialCapacity * LOAD_FACTOR);
	}

	/**
	 * Returns the entries in braces, separated by commas. An empty map returns {@code {}}.
	 *
	 * @return the map text
	 */
	@Override
	public String toString() {
		if ( size()==0 ) return "{}";

		StringBuilder buf = new StringBuilder();
		buf.append('{');
		boolean first = true;
		for (LinkedList<Entry<K, V>> bucket : buckets) {
			if ( bucket==null ) continue;
			for (Entry<K, V> e : bucket) {
				if ( e==null ) break;
				if ( first ) first=false;
				else buf.append(", ");
				buf.append(e);
			}
		}
		buf.append('}');
		return buf.toString();
	}

	/**
	 * Returns one line per bucket. An empty slot is {@code _} and a missing bucket is {@code null}.
	 *
	 * @return the bucket dump
	 */
	public String toTableString() {
		StringBuilder buf = new StringBuilder();
		for (LinkedList<Entry<K, V>> bucket : buckets) {
			if ( bucket==null ) {
				buf.append("null\n");
				continue;
			}
			buf.append('[');
			boolean first = true;
			for (Entry<K, V> e : bucket) {
				if ( first ) first=false;
				else buf.append(" ");
				if ( e==null ) buf.append("_");
				else buf.append(e);
			}
			buf.append("]\n");
		}
		return buf.toString();
	}
}
