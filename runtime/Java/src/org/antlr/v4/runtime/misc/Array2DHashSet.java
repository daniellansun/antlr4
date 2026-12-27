/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * {@link Set} implementation with closed hashing (open addressing).
 *
 * @param <T> element type
 */
public class Array2DHashSet<T> implements Set<T> {
	/**
	 * Default number of buckets. Must be a power of two.
	 */
	public static final int INITAL_CAPACITY = 16; // must be power of 2

	/**
	 * Default length of a newly created bucket.
	 */
	public static final int INITAL_BUCKET_CAPACITY = 8;

	/**
	 * Fraction of the bucket count at which {@link #expand()} runs.
	 */
	public static final double LOAD_FACTOR = 0.75;

	/**
	 * Comparator used for bucket lookup. A {@code null} constructor argument
	 * is replaced with {@link ObjectEqualityComparator#INSTANCE}.
	 */
	@NotNull
	protected final AbstractEqualityComparator<? super T> comparator;

	/**
	 * Buckets of elements. A {@code null} bucket is empty. A {@code null} slot ends the occupied prefix.
	 */
	protected T[][] buckets;

	/**
	 * How many elements are in the set.
	 */
	protected int n = 0;

	/**
	 * Increased by 4 each time {@link #expand()} runs.
	 */
	protected int currentPrime = 1; // jump by 4 primes each expand or whatever

	/**
	 * Element count at which the next insertion expands the table.
	 */
	protected int threshold;

	/**
	 * Bucket count passed to the constructor and restored by {@link #clear()}.
	 */
	protected final int initialCapacity;

	/**
	 * Bucket length passed to the constructor.
	 */
	protected final int initialBucketCapacity;

	/**
	 * Creates a set that uses {@link ObjectEqualityComparator#INSTANCE}.
	 */
	public Array2DHashSet() {
		this(null, INITAL_CAPACITY, INITAL_BUCKET_CAPACITY);
	}

	/**
	 * Creates a set with the default capacities.
	 *
	 * @param comparator element comparator, or {@code null} for {@link ObjectEqualityComparator#INSTANCE}
	 */
	public Array2DHashSet(@Nullable AbstractEqualityComparator<? super T> comparator) {
		this(comparator, INITAL_CAPACITY, INITAL_BUCKET_CAPACITY);
	}

	/**
	 * Creates a set with the given capacities.
	 *
	 * @param comparator element comparator, or {@code null} for {@link ObjectEqualityComparator#INSTANCE}
	 * @param initialCapacity number of buckets
	 * @param initialBucketCapacity length of a newly created bucket
	 */
	public Array2DHashSet(@Nullable AbstractEqualityComparator<? super T> comparator, int initialCapacity, int initialBucketCapacity) {
		if (comparator == null) {
			comparator = ObjectEqualityComparator.INSTANCE;
		}

		this.comparator = comparator;
		this.initialCapacity = initialCapacity;
		this.initialBucketCapacity = initialBucketCapacity;
		this.buckets = createBuckets(initialCapacity);
		this.threshold = (int)Math.floor(initialCapacity * LOAD_FACTOR);
	}

	/**
	 * Add {@code o} to set if not there; return existing value if already
	 * there. This method performs the same operation as {@link #add} aside from
	 * the return value.
	 *
	 * @param o element to add
	 * @return the element already stored, or {@code o} when it was added
	 */
	public final T getOrAdd(T o) {
		if ( n > threshold ) expand();
		return getOrAddImpl(o);
	}

	/**
	 * Adds {@code o} without checking {@link #threshold}.
	 *
	 * @param o element to add
	 * @return the element already stored, or {@code o} when it was added
	 */
	protected T getOrAddImpl(T o) {
		int b = getBucket(o);
		T[] bucket = buckets[b];

		// NEW BUCKET
		if ( bucket==null ) {
			bucket = createBucket(initialBucketCapacity);
			bucket[0] = o;
			buckets[b] = bucket;
			n++;
			return o;
		}

		// LOOK FOR IT IN BUCKET
		for (int i=0; i<bucket.length; i++) {
			T existing = bucket[i];
			if ( existing==null ) { // empty slot; not there, add.
				bucket[i] = o;
				n++;
				return o;
			}
			if ( comparator.equals(existing, o) ) return existing; // found existing, quit
		}

		// FULL BUCKET, expand and add to end
		int oldLength = bucket.length;
		bucket = Arrays.copyOf(bucket, bucket.length * 2);
		buckets[b] = bucket;
		bucket[oldLength] = o; // add to end
		n++;
		return o;
	}

	/**
	 * Returns the stored element equal to {@code o}.
	 *
	 * @param o element to look up
	 * @return the stored element, or {@code null} when {@code o} is {@code null} or absent
	 */
	public T get(T o) {
		if ( o==null ) return o;
		int b = getBucket(o);
		T[] bucket = buckets[b];
		if ( bucket==null ) return null; // no bucket
		for (T e : bucket) {
			if ( e==null ) return null; // empty slot; not there
			if ( comparator.equals(e, o) ) return e;
		}
		return null;
	}

	/**
	 * Returns the bucket index for {@code o}.
	 *
	 * @param o element to hash
	 * @return {@code comparator.hashCode(o)} masked to the bucket count
	 */
	protected final int getBucket(T o) {
		int hash = comparator.hashCode(o);
		int b = hash & (buckets.length-1); // assumes len is power of 2
		return b;
	}

	/**
	 * Returns a MurmurHash of the stored elements.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		for (T[] bucket : buckets) {
			if ( bucket==null ) continue;
			for (T o : bucket) {
				if ( o==null ) break;
				hash = MurmurHash.update(hash, comparator.hashCode(o));
			}
		}

		hash = MurmurHash.finish(hash, size());
		return hash;
	}

	/**
	 * Returns {@code true} when {@code o} is an {@code Array2DHashSet} of the same size
	 * whose elements are all contained in this set.
	 *
	 * @param o object to compare
	 * @return {@code true} when the sets contain the same elements
	 */
	@Override
	public boolean equals(Object o) {
		if (o == this) return true;
		if ( !(o instanceof Array2DHashSet) ) return false;
		Array2DHashSet<?> other = (Array2DHashSet<?>)o;
		if ( other.size() != size() ) return false;
		boolean same = this.containsAll(other);
		return same;
	}

	/**
	 * Doubles the bucket count and rehashes every stored element.
	 */
	protected void expand() {
		T[][] old = buckets;
		currentPrime += 4;
		int newCapacity = buckets.length * 2;
		T[][] newTable = createBuckets(newCapacity);
		int[] newBucketLengths = new int[newTable.length];
		buckets = newTable;
		threshold = (int)(newCapacity * LOAD_FACTOR);
//		System.out.println("new size="+newCapacity+", thres="+threshold);
		// rehash all existing entries
		int oldSize = size();
		for (T[] bucket : old) {
			if ( bucket==null ) {
				continue;
			}

			for (T o : bucket) {
				if ( o==null ) {
					break;
				}

				int b = getBucket(o);
				int bucketLength = newBucketLengths[b];
				T[] newBucket;
				if (bucketLength == 0) {
					// new bucket
					newBucket = createBucket(initialBucketCapacity);
					newTable[b] = newBucket;
				}
				else {
					newBucket = newTable[b];
					if (bucketLength == newBucket.length) {
						// expand
						newBucket = Arrays.copyOf(newBucket, newBucket.length * 2);
						newTable[b] = newBucket;
					}
				}

				newBucket[bucketLength] = o;
				newBucketLengths[b]++;
			}
		}

		assert n == oldSize;
	}

	/**
	 * Adds {@code t} when no equal element is stored.
	 *
	 * @param t element to add
	 * @return {@code true} when {@code t} itself was stored
	 */
	@Override
	public final boolean add(T t) {
		T existing = getOrAdd(t);
		return existing==t;
	}

	/**
	 * Returns the number of stored elements.
	 *
	 * @return {@link #n}
	 */
	@Override
	public final int size() {
		return n;
	}

	/**
	 * Returns {@code true} when no elements are stored.
	 *
	 * @return {@code true} when {@link #n} is 0
	 */
	@Override
	public final boolean isEmpty() {
		return n==0;
	}

	/**
	 * Returns {@code true} when an element equal to {@code o} is stored.
	 *
	 * @param o element to test
	 * @return {@code true} when {@code o} is present
	 */
	@Override
	public final boolean contains(Object o) {
		return containsFast(asElementType(o));
	}

	/**
	 * Returns {@code true} when {@code obj} is stored. A {@code null} argument returns {@code false}.
	 *
	 * @param obj element to test
	 * @return {@code true} when {@code obj} is present
	 */
	public boolean containsFast(@Nullable T obj) {
		if (obj == null) {
			return false;
		}

		return get(obj) != null;
	}

	/**
	 * Returns an iterator over a snapshot from {@link #toArray()}.
	 *
	 * @return the iterator
	 */
	@Override
	public Iterator<T> iterator() {
		return new SetIterator(toArray());
	}

	/**
	 * Returns the stored elements in a new array of length {@link #size()}.
	 *
	 * @return the elements
	 */
	@Override
	public T[] toArray() {
		T[] a = createBucket(size());
		int i = 0;
		for (T[] bucket : buckets) {
			if ( bucket==null ) {
				continue;
			}

			for (T o : bucket) {
				if ( o==null ) {
					break;
				}

				a[i++] = o;
			}
		}

		return a;
	}

	/**
	 * Copies the stored elements into {@code a}, allocating a larger array when {@code a} is too short.
	 *
	 * @param a destination array
	 * @param <U> array component type
	 * @return {@code a}, or a new array of the same type when {@code a} is too short
	 */
	@Override
	public <U> U[] toArray(U[] a) {
		if (a.length < size()) {
			a = Arrays.copyOf(a, size());
		}

		int i = 0;
		for (T[] bucket : buckets) {
			if ( bucket==null ) {
				continue;
			}

			for (T o : bucket) {
				if ( o==null ) {
					break;
				}

				@SuppressWarnings("unchecked") // array store will check this
				U targetElement = (U)o;
				a[i++] = targetElement;
			}
		}
		return a;
	}

	/**
	 * Removes the element equal to {@code o}.
	 *
	 * @param o element to remove
	 * @return {@code true} when an element was removed
	 */
	@Override
	public final boolean remove(Object o) {
		return removeFast(asElementType(o));
	}

	/**
	 * Removes {@code obj}. A {@code null} argument returns {@code false}.
	 * Later elements in the same bucket shift down one slot.
	 *
	 * @param obj element to remove
	 * @return {@code true} when an element was removed
	 */
	public boolean removeFast(@Nullable T obj) {
		if (obj == null) {
			return false;
		}

		int b = getBucket(obj);
		T[] bucket = buckets[b];
		if ( bucket==null ) {
			// no bucket
			return false;
		}

		for (int i=0; i<bucket.length; i++) {
			T e = bucket[i];
			if ( e==null ) {
				// empty slot; not there
				return false;
			}

			if ( comparator.equals(e, obj) ) {          // found it
				// shift all elements to the right down one
				System.arraycopy(bucket, i+1, bucket, i, bucket.length-i-1);
				bucket[bucket.length - 1] = null;
				n--;
				return true;
			}
		}

		return false;
	}

	/**
	 * Returns {@code true} when every element of {@code collection} is stored.
	 *
	 * @param collection elements to test
	 * @return {@code true} when this set contains all of them
	 */
	@Override
	public boolean containsAll(Collection<?> collection) {
		if ( collection instanceof Array2DHashSet ) {
			Array2DHashSet<?> s = (Array2DHashSet<?>)collection;
			for (Object[] bucket : s.buckets) {
				if ( bucket==null ) continue;
				for (Object o : bucket) {
					if ( o==null ) break;
					if ( !this.containsFast(asElementType(o)) ) return false;
				}
			}
		}
		else {
			for (Object o : collection) {
				if ( !this.containsFast(asElementType(o)) ) return false;
			}
		}
		return true;
	}

	/**
	 * Adds each element of {@code c}.
	 * Returns {@code true} when {@link #getOrAdd} returns a different object for any element.
	 *
	 * @param c elements to add
	 * @return {@code true} when any element was already stored
	 */
	@Override
	public boolean addAll(Collection<? extends T> c) {
		boolean changed = false;
		for (T o : c) {
			T existing = getOrAdd(o);
			if ( existing!=o ) changed=true;
		}
		return changed;
	}

	/**
	 * Removes elements that {@code c} does not contain.
	 *
	 * @param c elements to keep
	 * @return {@code true} when the size changed
	 */
	@Override
	public boolean retainAll(Collection<?> c) {
		int newsize = 0;
		for (T[] bucket : buckets) {
			if (bucket == null) {
				continue;
			}

			int i;
			int j;
			for (i = 0, j = 0; i < bucket.length; i++) {
				if (bucket[i] == null) {
					break;
				}

				if (!c.contains(bucket[i])) {
					// removed
					continue;
				}

				// keep
				if (i != j) {
					bucket[j] = bucket[i];
				}

				j++;
			}

			newsize += j;

			while (j < i) {
				bucket[j] = null;
				j++;
			}
		}

		boolean changed = newsize != n;
		n = newsize;
		return changed;
	}

	/**
	 * Removes each element of {@code c}.
	 *
	 * @param c elements to remove
	 * @return {@code true} when any element was removed
	 */
	@Override
	public boolean removeAll(Collection<?> c) {
		boolean changed = false;
		for (Object o : c) {
			changed |= removeFast(asElementType(o));
		}

		return changed;
	}

	/**
	 * Removes every element and allocates a new bucket array of {@link #initialCapacity}.
	 */
	@Override
	public void clear() {
		n = 0;
		buckets = createBuckets(this.initialCapacity);
		threshold = (int)Math.floor(this.initialCapacity * LOAD_FACTOR);
	}

	/**
	 * Returns the elements in braces, separated by commas. An empty set returns {@code {}}.
	 *
	 * @return the set text
	 */
	@Override
	public String toString() {
		if ( size()==0 ) return "{}";

		StringBuilder buf = new StringBuilder();
		buf.append('{');
		boolean first = true;
		for (T[] bucket : buckets) {
			if ( bucket==null ) continue;
			for (T o : bucket) {
				if ( o==null ) break;
				if ( first ) first=false;
				else buf.append(", ");
				buf.append(o);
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
		for (T[] bucket : buckets) {
			if ( bucket==null ) {
				buf.append("null\n");
				continue;
			}
			buf.append('[');
			boolean first = true;
			for (T o : bucket) {
				if ( first ) first=false;
				else buf.append(" ");
				if ( o==null ) buf.append("_");
				else buf.append(o);
			}
			buf.append("]\n");
		}
		return buf.toString();
	}

	/**
	 * Return {@code o} as an instance of the element type {@code T}. If
	 * {@code o} is non-null but known to not be an instance of {@code T}, this
	 * method returns {@code null}. The base implementation does not perform any
	 * type checks; override this method to provide strong type checks for the
	 * {@link #contains} and {@link #remove} methods to ensure the arguments to
	 * the {@link EqualityComparator} for the set always have the expected
	 * types.
	 *
	 * @param o the object to try and cast to the element type of the set
	 * @return {@code o} if it could be an instance of {@code T}, otherwise
	 * {@code null}.
	 */
	@SuppressWarnings("unchecked")
	protected T asElementType(Object o) {
		return (T)o;
	}

	/**
	 * Return an array of {@code T[]} with length {@code capacity}.
	 *
	 * @param capacity the length of the array to return
	 * @return the newly constructed array
	 */
	@SuppressWarnings("unchecked")
	protected T[][] createBuckets(int capacity) {
		return (T[][])new Object[capacity][];
	}

	/**
	 * Return an array of {@code T} with length {@code capacity}.
	 *
	 * @param capacity the length of the array to return
	 * @return the newly constructed array
	 */
	@SuppressWarnings("unchecked")
	protected T[] createBucket(int capacity) {
		return (T[])new Object[capacity];
	}

	/**
	 * Iterator over a fixed array snapshot.
	 */
	protected class SetIterator implements Iterator<T> {
		final T[] data;
		int nextIndex = 0;
		boolean removed = true;

		/**
		 * Creates an iterator over {@code data}.
		 *
		 * @param data elements to walk
		 */
		public SetIterator(T[] data) {
			this.data = data;
		}

		/**
		 * Returns {@code true} when {@link #next()} can return another element.
		 *
		 * @return {@code true} when the snapshot still has an element
		 */
		@Override
		public boolean hasNext() {
			return nextIndex < data.length;
		}

		/**
		 * Returns the next snapshot element.
		 *
		 * @return the next element
		 * @throws NoSuchElementException when {@link #hasNext()} is {@code false}
		 */
		@Override
		public T next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}

			removed = false;
			return data[nextIndex++];
		}

		/**
		 * Removes the element last returned by {@link #next()} from the enclosing set.
		 *
		 * @throws IllegalStateException when {@link #next()} has not been called,
		 * or {@link #remove()} was already called for that element
		 */
		@Override
		public void remove() {
			if (removed) {
				throw new IllegalStateException();
			}

			Array2DHashSet.this.remove(data[nextIndex - 1]);
			removed = true;
		}
	}
}
