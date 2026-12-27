/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * A growable list of primitive {@code int} values.
 *
 * @author Sam Harwell
 */
public class IntegerList {

	private static final int[] EMPTY_DATA = new int[0];

	private static final int INITIAL_SIZE = 4;
	private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

	@NotNull
	private int[] _data;

	private int _size;
	/**
	 * Cached top element ({@code _data[_size - 1]} when {@code _size > 0}).
	 * Fits inside the 4-byte CompressedOops alignment gap so the 24-byte object
	 * layout is unchanged.
	 */
	private int _top;

	/**
	 * Creates an empty list.
	 */
	public IntegerList() {
		_data = EMPTY_DATA;
	}

	/**
	 * Creates an empty list with room for {@code capacity} values.
	 * @param capacity initial backing-array length
	 * @throws IllegalArgumentException when {@code capacity} is negative
	 */
	public IntegerList(int capacity) {
		if (capacity < 0) {
			throw new IllegalArgumentException();
		}

		if (capacity == 0) {
			_data = EMPTY_DATA;
		}
		else {
			_data = new int[capacity];
		}
	}

	/**
	 * Copies {@code list}.
	 * @param list list to copy
	 */
	public IntegerList(@NotNull IntegerList list) {
		_size = list._size;
		_data = _size == 0 ? EMPTY_DATA : Arrays.copyOf(list._data, _size);
		_top = list._top;
	}

	/**
	 * Copies {@code list}.
	 * @param list values to copy
	 * @throws NullPointerException when an element of {@code list} is {@code null}
	 */
	public IntegerList(@NotNull Collection<Integer> list) {
		this(list.size());
		for (Integer value : list) {
			add(value);
		}
	}

	/**
	 * Appends {@code value}.
	 * @param value value to append
	 */
	public final void add(int value) {
		int s = _size;
		int[] d = _data;
		if (s == d.length) {
			d = growOne();
		}
		d[s] = value;
		_size = s + 1;
		_top = value;
	}

	private int[] growOne() {
		ensureCapacity(_size + 1);
		return _data;
	}

	/**
	 * Appends every element of {@code array}.
	 * @param array values to append
	 */
	public final void addAll(int[] array) {
		ensureCapacity(_size + array.length);
		System.arraycopy(array, 0, _data, _size, array.length);
		_size += array.length;
		if (array.length > 0) {
			_top = array[array.length - 1];
		}
	}

	/**
	 * Appends every element of {@code list}.
	 * @param list values to append
	 */
	public final void addAll(IntegerList list) {
		ensureCapacity(_size + list._size);
		System.arraycopy(list._data, 0, _data, _size, list._size);
		_size += list._size;
		if (list._size > 0) {
			_top = list._top;
		}
	}

	/**
	 * Appends every element of {@code list}.
	 * @param list values to append
	 * @throws NullPointerException when an element of {@code list} is {@code null}
	 */
	public final void addAll(Collection<Integer> list) {
		ensureCapacity(_size + list.size());
		int current = 0;
		for (int x : list) {
			_data[_size + current] = x;
			current++;
		}

		_size += list.size();
		if (_size > 0) {
			_top = _data[_size - 1];
		}
	}

	/**
	 * Returns the value at {@code index}.
	 * @param index element index
	 * @return the value
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	public final int get(int index) {
		if (index < 0 || index >= _size) {
			throw new IndexOutOfBoundsException();
		}

		return _data[index];
	}

	/**
	 * Returns {@code true} when {@code value} occurs in this list.
	 * @param value value to find
	 * @return {@code true} when the value is present
	 */
	public final boolean contains(int value) {
		for (int i = 0; i < _size; i++) {
			if (_data[i] == value) {
				return true;
			}
		}

		return false;
	}

	/**
	 * Replaces the value at {@code index}.
	 * @param index element index
	 * @param value new value
	 * @return the previous value
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	public final int set(int index, int value) {
		if (index < 0 || index >= _size) {
			throw outOfBounds();
		}

		int previous = _data[index];
		_data[index] = value;
		if (index == _size - 1) {
			_top = value;
		}
		return previous;
	}

	private static IndexOutOfBoundsException outOfBounds() {
		return new IndexOutOfBoundsException();
	}

	/**
	 * Removes the value at {@code index} and shifts the tail down.
	 * @param index element index
	 * @return the removed value
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	public final int removeAt(int index) {
		int value = get(index);
		int tail = _size - index - 1;
		if (tail > 0) {
			System.arraycopy(_data, index + 1, _data, index, tail);
		}
		_size--;
		if (_size > 0) {
			_top = _data[_size - 1];
		}
		return value;
	}

	/**
	 * Package-private O(1) stack pop for {@link IntegerStack#pop()} without
	 * invoking {@link System#arraycopy} ({@code 41 B <= 325 B FreqInlineSize},
	 * single branch for {@code _size >= 2} such as
	 * {@code Parser._precedenceStack}).
	 */
	final int removeLast() {
		int next = _size - 1;
		if (next > 0) {
			int value = _top;
			_size = next;
			_top = _data[next - 1];
			return value;
		}
		return removeLastBoundary(next);
	}

	private int removeLastBoundary(int next) {
		if (next < 0) {
			throw outOfBounds();
		}
		int value = _top;
		_size = 0;
		return value;
	}

	/**
	 * Package-private O(1) stack peek for {@link IntegerStack#peek()} directly
	 * from {@link #_top} (zero array load, zero bounds check).
	 */
	final int getLast() {
		if (_size == 0) {
			throw outOfBounds();
		}
		return _top;
	}

	/**
	 * Package-private O(1) stack peek returning {@code defaultValue} when empty
	 * ({@code 16 B}, {@code <= 35 B MaxInlineSize}, zero array load, zero
	 * exception path).
	 */
	final int getLastOrDefault(int defaultValue) {
		return _size == 0 ? defaultValue : _top;
	}

	/**
	 * Removes elements from {@code fromIndex}, inclusive, to {@code toIndex}, exclusive.
	 * @param fromIndex first index to remove
	 * @param toIndex index after the last element to remove
	 * @throws IndexOutOfBoundsException when an index is outside {@code 0..size}
	 * @throws IllegalArgumentException when {@code fromIndex} is greater than {@code toIndex}
	 */
	public final void removeRange(int fromIndex, int toIndex) {
		if (fromIndex < 0 || toIndex < 0 || fromIndex > _size || toIndex > _size) {
			throw new IndexOutOfBoundsException();
		}
		if (fromIndex > toIndex) {
			throw new IllegalArgumentException();
		}

		System.arraycopy(_data, toIndex, _data, fromIndex, _size - toIndex);
		_size -= (toIndex - fromIndex);
		if (_size > 0) {
			_top = _data[_size - 1];
		}
	}

	/**
	 * Returns {@code true} when no elements are stored.
	 * @return {@code true} when the size is 0
	 */
	public final boolean isEmpty() {
		return _size == 0;
	}

	/**
	 * Returns the number of elements.
	 * @return the size
	 */
	public final int size() {
		return _size;
	}

	/**
	 * Shrinks the backing array to {@link #size()}.
	 */
	public final void trimToSize() {
		if (_data.length == _size) {
			return;
		}

		_data = _size == 0 ? EMPTY_DATA : Arrays.copyOf(_data, _size);
	}

	/**
	 * Shrinks the backing array when its capacity exceeds both
	 * {@code maxRetained} and the current {@link #size()}, bounding retained
	 * heap on recycled scratch buffers without discarding live elements.
	 *
	 * @param maxRetained maximum backing array capacity to retain ({@code >= 0})
	 * @throws IllegalArgumentException if {@code maxRetained < 0}
	 * @since 4.13.2.24
	 */
	public final void trim(int maxRetained) {
		if (maxRetained < 0) {
			throw new IllegalArgumentException("maxRetained must be >= 0: " + maxRetained);
		}
		int target = Math.max(_size, maxRetained);
		if (_data.length <= target) {
			return;
		}
		if (target == 0) {
			_data = EMPTY_DATA;
		}
		else if (_size == 0) {
			_data = new int[target];
		}
		else {
			_data = Arrays.copyOf(_data, target);
		}
	}

	/**
	 * Sets the size to 0. The backing array is kept.
	 */
	public final void clear() {
		// Primitive int[] holds no object references; resetting _size suffices.
		_size = 0;
	}

	/**
	 * Returns a copy of the elements. An empty list returns a shared empty array.
	 * @return the elements
	 */
	public final int[] toArray() {
		if (_size == 0) {
			return EMPTY_DATA;
		}

		return Arrays.copyOf(_data, _size);
	}

	/**
	 * Sorts the elements into ascending order.
	 */
	public final void sort() {
		Arrays.sort(_data, 0, _size);
		if (_size > 0) {
			_top = _data[_size - 1];
		}
	}

	/**
	 * Compares the specified object with this list for equality.  Returns
	 * {@code true} if and only if the specified object is also an {@link IntegerList},
	 * both lists have the same size, and all corresponding pairs of elements in
	 * the two lists are equal.  In other words, two lists are defined to be
	 * equal if they contain the same elements in the same order.
	 * <p>
	 * This implementation first checks if the specified object is this
	 * list. If so, it returns {@code true}; if not, it checks if the
	 * specified object is an {@link IntegerList}. If not, it returns {@code false};
	 * if so, it checks the size of both lists. If the lists are not the same size,
	 * it returns {@code false}; otherwise it iterates over both lists, comparing
	 * corresponding pairs of elements.  If any comparison returns {@code false},
	 * this method returns {@code false}.
	 *
	 * @param o the object to be compared for equality with this list
	 * @return {@code true} if the specified object is equal to this list
	 */
	@Override
	public boolean equals(Object o) {
		if (o == this) {
			return true;
		}

		if (!(o instanceof IntegerList)) {
			return false;
		}

		IntegerList other = (IntegerList)o;
		if (_size != other._size) {
			return false;
		}

		for (int i = 0; i < _size; i++) {
			if (_data[i] != other._data[i]) {
				return false;
			}
		}

		return true;
	}

	/**
	 * Returns the hash code value for this list.
	 *
	 * <p>This implementation uses exactly the code that is used to define the
	 * list hash function in the documentation for the {@link List#hashCode}
	 * method.</p>
	 *
	 * @return the hash code value for this list
	 */
	@Override
	public int hashCode() {
		int hashCode = 1;
		for (int i = 0; i < _size; i++) {
			hashCode = 31*hashCode + _data[i];
		}

		return hashCode;
	}

	/**
	 * Returns a string representation of this list.
	 * @return the elements in brackets
	 */
	@Override
	public String toString() {
		int n = _size;
		if (n == 0) {
			return "[]";
		}
		int initCap = (int) Math.min((long) n * 4L + 2L, (long) MAX_ARRAY_SIZE);
		StringBuilder sb = new StringBuilder(initCap);
		sb.append('[').append(_data[0]);
		for (int i = 1; i < n; i++) {
			sb.append(", ").append(_data[i]);
		}
		return sb.append(']').toString();
	}

	/**
	 * Searches the sorted list for {@code key}.
	 * @param key value to find
	 * @return the index, or a negative insertion point as defined by {@link Arrays#binarySearch(int[], int, int, int)}
	 */
	public final int binarySearch(int key) {
		return Arrays.binarySearch(_data, 0, _size, key);
	}

	/**
	 * Searches {@code fromIndex}, inclusive, through {@code toIndex}, exclusive, for {@code key}.
	 * @param fromIndex first index to search
	 * @param toIndex index after the last element to search
	 * @param key value to find
	 * @return the index, or a negative insertion point
	 * @throws IndexOutOfBoundsException when an index is outside {@code 0..size}
	 * @throws IllegalArgumentException when {@code fromIndex} is greater than {@code toIndex}
	 */
	public final int binarySearch(int fromIndex, int toIndex, int key) {
		if (fromIndex < 0 || toIndex < 0 || fromIndex > _size || toIndex > _size) {
			throw new IndexOutOfBoundsException();
		}
		if (fromIndex > toIndex) {
			throw new IllegalArgumentException();
		}

		return Arrays.binarySearch(_data, fromIndex, toIndex, key);
	}

	static int computeGrownLength(int currentLen, int minCapacity) {
		long newLength = currentLen == 0 ? INITIAL_SIZE : currentLen;
		while (newLength < minCapacity) {
			newLength += Math.max(1L, newLength >>> 1);
			if (newLength >= MAX_ARRAY_SIZE) {
				return MAX_ARRAY_SIZE;
			}
		}
		return (int) newLength;
	}

	private static final char[] EMPTY_CHAR_ARRAY = new char[0];

	/**
	 * Converts this list of Unicode code points into a UTF-16 encoded
	 * {@code char[]}. Code points in the BMP occupy one {@code char};
	 * supplementary code points are encoded as surrogate pairs.
	 *
	 * @return UTF-16 {@code char[]} representing this list
	 * @throws IllegalArgumentException if any element is not a valid Unicode code point
	 * @since 4.13.2.25
	 */
	@NotNull
	public final char[] toCharArray() {
		final int n = _size;
		if (n == 0) {
			return EMPTY_CHAR_ARRAY;
		}
		final int[] data = _data;
		char[] resultArray = new char[n];
		int resultIdx = 0;
		boolean calculatedPreciseResultSize = false;
		for (int i = 0; i < n; i++) {
			int codePoint = data[i];
			if (!calculatedPreciseResultSize && Character.isSupplementaryCodePoint(codePoint)) {
				resultArray = Arrays.copyOf(resultArray, charArraySize(data, n));
				calculatedPreciseResultSize = true;
			}
			resultIdx += Character.toChars(codePoint, resultArray, resultIdx);
		}
		return resultArray;
	}

	private static int charArraySize(int[] data, int n) {
		int result = 0;
		for (int i = 0; i < n; i++) {
			result += Character.charCount(data[i]);
			if (result < 0 || result > MAX_ARRAY_SIZE) {
				throw new OutOfMemoryError();
			}
		}
		return result;
	}

	/**
	 * Ensures that the backing array can hold at least {@code minCapacity}
	 * elements without reallocating. No-op when the current backing array
	 * already satisfies {@code minCapacity}.
	 *
	 * @param minCapacity minimum required capacity
	 * @throws OutOfMemoryError if {@code minCapacity < 0} (e.g., signed size
	 * overflow) or exceeds the maximum array size
	 * @since 4.13.2.20
	 */
	public final void ensureCapacity(int minCapacity) {
		if (minCapacity < 0 || minCapacity > MAX_ARRAY_SIZE) {
			throw new OutOfMemoryError();
		}
		if (minCapacity <= _data.length) {
			return;
		}

		_data = Arrays.copyOf(_data, computeGrownLength(_data.length, minCapacity));
	}

}
