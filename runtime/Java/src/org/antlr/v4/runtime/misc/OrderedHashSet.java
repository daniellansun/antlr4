/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * A set that remembers the order in which elements were added.
 * {@link #set(int, Object)} replaces the element at an index.
 *
 * @param <T> element type
 */
public class OrderedHashSet<T> extends LinkedHashSet<T> {
	private static final long serialVersionUID = 5281944403755906761L;

    /**
     * Elements in insertion order.
     */
    protected ArrayList<T> elements = new ArrayList<>();

    /**
     * Returns the element at index {@code i}.
     *
     * @param i index in insertion order
     * @return the element at {@code i}
     */
    public T get(int i) {
        return elements.get(i);
    }

    /**
     * Replace an existing value with a new value; updates the element
     * list and the set, but not the key as that has not changed.
     *
     * @param i index of the element to replace
     * @param value new element
     * @return the element previously at {@code i}
     */
    public T set(int i, T value) {
        T oldElement = elements.get(i);
        elements.set(i,value); // update list
        super.remove(oldElement); // now update the set: remove/add
        super.add(value);
        return oldElement;
    }

	/**
	 * Removes the element at index {@code i}.
	 *
	 * @param i index in insertion order
	 * @return {@code true} when the set contained that element
	 */
	public boolean remove(int i) {
		T o = elements.remove(i);
        return super.remove(o);
	}

    /**
     * Add a value to the set and, when it was not already present, to the
     * insertion-order list.
     *
     * @param value element to add
     * @return {@code true} when {@code value} was not already in the set
     */
    @Override
    public boolean add(T value) {
        boolean result = super.add(value);
		if ( result ) {  // only track if new element not in set
			elements.add(value);
		}
		return result;
    }

	/**
	 * This operation is not supported. Use {@link #remove(int)}.
	 *
	 * @param o element that would be removed
	 * @return nothing; this method always throws
	 * @throws UnsupportedOperationException always
	 */
	@Override
	public boolean remove(Object o) {
		throw new UnsupportedOperationException();
    }

	/**
	 * Removes every element from the set and the insertion-order list.
	 */
	@Override
	public void clear() {
        elements.clear();
        super.clear();
    }

	/**
	 * Returns the hash code of the insertion-order list.
	 *
	 * @return the list hash code
	 */
	@Override
	public int hashCode() {
		return elements.hashCode();
	}

	/**
	 * Returns {@code true} when {@code o} is an {@code OrderedHashSet} with the
	 * same elements in the same order.
	 *
	 * @param o object to compare
	 * @return {@code true} when the insertion-order lists are equal
	 */
	@Override
	public boolean equals(Object o) {
		if (!(o instanceof OrderedHashSet<?>)) {
			return false;
		}

//		System.out.print("equals " + this + ", " + o+" = ");
		boolean same = elements!=null && elements.equals(((OrderedHashSet<?>)o).elements);
//		System.out.println(same);
		return same;
	}

	/**
	 * Returns an iterator over the insertion-order list.
	 *
	 * @return the list iterator
	 */
	@Override
	public Iterator<T> iterator() {
		return elements.iterator();
	}

	/**
	 * Return the list holding the table elements. Note that you are
	 * not getting a copy so don't write to the list.
	 *
	 * @return the live insertion-order list
	 */
    public List<T> elements() {
        return elements;
    }

    /**
     * Returns a copy whose element list is a new {@link ArrayList}.
     *
     * @return the cloned set
     */
    @Override
    public Object clone() {
        @SuppressWarnings("unchecked") // safe (result of clone)
        OrderedHashSet<T> dup = (OrderedHashSet<T>)super.clone();
        dup.elements = new ArrayList<>(this.elements);
        return dup;
    }

    /**
     * Returns the insertion-order elements as an array.
     *
     * @return a new array of the elements
     */
    @Override
	public Object[] toArray() {
		return elements.toArray();
	}

	/**
	 * Returns the insertion-order list text.
	 *
	 * @return {@code elements.toString()}
	 */
	@Override
	public String toString() {
        return elements.toString();
    }
}
