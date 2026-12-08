/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * Compact, mutable {@link List} of {@link ParseTree} children used internally
 * by {@link ParserRuleContext#children}.
 *
 * <p>Most rule contexts in real-world grammars (Java, Groovy, SQL, etc.) hold
 * 1 or 2 children. Storing up to 2 children inline directly in object fields
 * ({@link #first} and {@link #tail}) keeps this object to 24 bytes under
 * CompressedOops with zero backing-array allocation (versus 56 bytes for an
 * {@code ArrayList(4)} plus its {@code Object[4]}). Contexts with 3..5 children
 * allocate a single {@code ParseTree[4]} tail array (holding elements
 * {@code 1..4} alongside {@link #first}, so 5 children fit in 56 bytes).</p>
 *
 * <p>Canonical representation invariant (maintained across all mutators,
 * including {@code null} elements):</p>
 * <ul>
 *   <li>{@code size == 0}: {@code first == null && tail == null}</li>
 *   <li>{@code size == 1}: {@code first == elem[0] && tail == null}</li>
 *   <li>{@code size == 2}: {@code first == elem[0] && tail == elem[1]} (a {@link ParseTree} or {@code null}, never a {@code ParseTree[]})</li>
 *   <li>{@code size >= 3}: {@code first == elem[0]} and {@code tail} is a {@code ParseTree[]} of length {@code >= size - 1} holding {@code elem[1..size-1]} with {@code null} in unused trailing slots.</li>
 * </ul>
 * <p>Package-private: exposed to callers strictly through the standard
 * {@link List}{@code <ParseTree>} interface on {@link ParserRuleContext#children}.
 * Packs a 24-bit element count (up to 16,777,215 direct children per rule node)
 * alongside an 8-bit structural modification counter in {@code sizeAndMod} so
 * fail-fast iterators and {@link #subList} views detect concurrent modification
 * without inflating the 24-byte layout.</p>
 */
final class SmallChildList implements List<ParseTree>, RandomAccess {
	/** Initial tail array length (combined with {@link #first}, holds 5 children). */
	private static final int INITIAL_TAIL_CAPACITY = 4;
	private static final int SIZE_MASK = 0x00FFFFFF;
	private static final int MOD_INC = 1 << 24;
	private static final int MOD_AND_SIZE_INC = MOD_INC + 1;
	private static final int MAX_TAIL_ARRAY_SIZE = SIZE_MASK - 1;

	/** Lower 24 bits: list size ({@code 0..SIZE_MASK}); upper 8 bits: structural modCount. */
	private int sizeAndMod;
	private ParseTree first;
	private Object tail;

	SmallChildList() {
	}

	SmallChildList(ParseTree first) {
		this.first = first;
		this.sizeAndMod = 1;
	}

	private int modCount() {
		return sizeAndMod >>> 24;
	}

	private void setSizeAndBumpMod(int newSize) {
		sizeAndMod = ((sizeAndMod + MOD_INC) & ~SIZE_MASK) | newSize;
	}

	/**
	 * Copies children from {@code src} during {@link ParserRuleContext#copyFrom},
	 * re-parenting any {@link ErrorNodeImpl} instances to {@code newParent}.
	 */
	static SmallChildList copyForCopyFrom(List<ParseTree> src, ParserRuleContext newParent) {
		int n = src.size();
		if (n > SIZE_MASK) {
			throw new OutOfMemoryError();
		}
		SmallChildList dest = new SmallChildList();
		if (n == 0) {
			return dest;
		}
		ParseTree c0 = reparentErrorNode(src.get(0), newParent);
		assert newParent.checkParentInvariant(c0);
		dest.first = c0;
		if (n == 1) {
			dest.sizeAndMod = 1;
			return dest;
		}
		ParseTree c1 = reparentErrorNode(src.get(1), newParent);
		assert newParent.checkParentInvariant(c1);
		if (n == 2) {
			dest.tail = c1;
			dest.sizeAndMod = 2;
			return dest;
		}
		ParseTree[] arr = new ParseTree[Math.max(INITIAL_TAIL_CAPACITY, n - 1)];
		arr[0] = c1;
		for (int i = 2; i < n; i++) {
			ParseTree ci = reparentErrorNode(src.get(i), newParent);
			assert newParent.checkParentInvariant(ci);
			arr[i - 1] = ci;
		}
		dest.tail = arr;
		dest.sizeAndMod = n;
		return dest;
	}

	private static ParseTree reparentErrorNode(ParseTree child, ParserRuleContext newParent) {
		if (child instanceof ErrorNodeImpl) {
			((ErrorNodeImpl) child).setParent(newParent);
		}
		return child;
	}

	/**
	 * Compact append fast path for {@link ParserRuleContext#addAnyChild}.
	 * Handles the hot {@code 1->2} inline store and 3+ in-capacity array store
	 * inline; outlines {@code 0->1}, {@code 2->3} tail allocation, and growth so
	 * the fast path stays small for C2 inlining.
	 */
	void addFast(ParseTree e) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (s == 1) {
			tail = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		if (s >= 3) {
			ParseTree[] arr = (ParseTree[]) tail;
			int idx = s - 1;
			if (idx < arr.length) {
				arr[idx] = e;
				sizeAndMod = sm + MOD_AND_SIZE_INC;
				return;
			}
		}
		addSlow(e, sm, s);
	}

	private void addSlow(ParseTree e, int sm, int s) {
		if (s == 2) {
			ParseTree[] arr = new ParseTree[INITIAL_TAIL_CAPACITY];
			arr[0] = (ParseTree) tail;
			arr[1] = e;
			tail = arr;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
		}
		else if (s == 0) {
			first = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
		}
		else {
			growAndAdd(e, sm, s);
		}
	}

	private void growAndAdd(ParseTree e, int sm, int s) {
		if (s >= SIZE_MASK) {
			throw new OutOfMemoryError();
		}
		ParseTree[] arr = (ParseTree[]) tail;
		int idx = s - 1;
		ParseTree[] grown = Arrays.copyOf(arr, nextTailCapacity(arr.length, idx + 1));
		grown[idx] = e;
		tail = grown;
		sizeAndMod = sm + MOD_AND_SIZE_INC;
	}

	private ParseTree[] ensureTailCapacity(int minTailCap) {
		ParseTree[] arr = (ParseTree[]) tail;
		if (minTailCap > arr.length) {
			arr = Arrays.copyOf(arr, nextTailCapacity(arr.length, minTailCap));
			tail = arr;
		}
		return arr;
	}

	private static int nextTailCapacity(int oldCap, int minCap) {
		if (minCap < 0 || minCap > MAX_TAIL_ARRAY_SIZE) {
			throw new OutOfMemoryError();
		}
		int newCap = oldCap + (oldCap >> 1);
		if (newCap < minCap) {
			newCap = minCap;
		}
		return Math.min(newCap, MAX_TAIL_ARRAY_SIZE);
	}

	/**
	 * Replaces the most recently added child in place, or appends if empty.
	 */
	void replaceLast(ParseTree e) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (s == 1) {
			first = e;
		}
		else if (s == 2) {
			tail = e;
		}
		else if (s >= 3) {
			((ParseTree[]) tail)[s - 2] = e;
		}
		else {
			first = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
		}
	}

	/**
	 * Removes and returns the last child, maintaining the canonical inline layout.
	 */
	ParseTree removeLast() {
		int s = sizeAndMod & SIZE_MASK;
		if (s == 0) {
			throw oob(-1);
		}
		if (s == 1) {
			ParseTree old = first;
			first = null;
			setSizeAndBumpMod(0);
			return old;
		}
		if (s == 2) {
			ParseTree old = (ParseTree) tail;
			tail = null;
			setSizeAndBumpMod(1);
			return old;
		}
		ParseTree[] arr = (ParseTree[]) tail;
		if (s == 3) {
			ParseTree old = arr[1];
			tail = arr[0];
			setSizeAndBumpMod(2);
			return old;
		}
		int last = s - 2;
		ParseTree old = arr[last];
		arr[last] = null;
		setSizeAndBumpMod(s - 1);
		return old;
	}

	/**
	 * Bounds-checked lookup returning {@code null} when out of range.
	 */
	ParseTree getOrNull(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) {
			return null;
		}
		if (index == 0) {
			return first;
		}
		if (s == 2) {
			return (ParseTree) tail;
		}
		return ((ParseTree[]) tail)[index - 1];
	}

	/**
	 * Trims any excess tail-array capacity to match {@code size - 1}.
	 */
	void trimToSize() {
		int s = sizeAndMod & SIZE_MASK;
		if (s >= 3) {
			ParseTree[] arr = (ParseTree[]) tail;
			int used = s - 1;
			if (arr.length > used) {
				tail = Arrays.copyOf(arr, used);
			}
		}
	}

	/** Visible for same-package unit tests. */
	int tailArrayCapacity() {
		return (sizeAndMod & SIZE_MASK) >= 3 ? ((ParseTree[]) tail).length : 0;
	}

	private IndexOutOfBoundsException oob(int index) {
		return new IndexOutOfBoundsException("Index: " + index + ", Size: " + (sizeAndMod & SIZE_MASK));
	}

	@Override
	public int size() { return sizeAndMod & SIZE_MASK; }

	@Override
	public boolean isEmpty() { return (sizeAndMod & SIZE_MASK) == 0; }

	@Override
	public ParseTree get(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) throw oob(index);
		if (index == 0) return first;
		return s == 2 ? (ParseTree) tail : ((ParseTree[]) tail)[index - 1];
	}

	@Override
	public ParseTree set(int index, ParseTree element) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) throw oob(index);
		if (index == 0) {
			ParseTree old = first;
			first = element;
			return old;
		}
		if (s == 2) {
			ParseTree old = (ParseTree) tail;
			tail = element;
			return old;
		}
		ParseTree[] arr = (ParseTree[]) tail;
		ParseTree old = arr[index - 1];
		arr[index - 1] = element;
		return old;
	}

	@Override
	public boolean add(ParseTree e) {
		addFast(e);
		return true;
	}

	@Override
	public void add(int index, ParseTree element) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (index < 0 || index > s) throw oob(index);
		if (index == s) {
			addFast(element);
			return;
		}
		if (s >= SIZE_MASK) {
			throw new OutOfMemoryError();
		}
		if (s == 1) {
			tail = first;
			first = element;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		if (s == 2) {
			ParseTree[] arr = new ParseTree[INITIAL_TAIL_CAPACITY];
			arr[1] = (ParseTree) tail;
			if (index == 0) {
				arr[0] = first;
				first = element;
			}
			else {
				arr[0] = element;
			}
			tail = arr;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		ParseTree[] arr = ensureTailCapacity(s);
		if (index == 0) {
			System.arraycopy(arr, 0, arr, 1, s - 1);
			arr[0] = first;
			first = element;
		}
		else {
			int tIdx = index - 1;
			System.arraycopy(arr, tIdx, arr, tIdx + 1, (s - 1) - tIdx);
			arr[tIdx] = element;
		}
		sizeAndMod = sm + MOD_AND_SIZE_INC;
	}

	@Override
	public ParseTree remove(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) throw oob(index);
		if (index == s - 1) return removeLast();
		if (s == 2) {
			ParseTree old = first;
			first = (ParseTree) tail;
			tail = null;
			setSizeAndBumpMod(1);
			return old;
		}
		ParseTree[] arr = (ParseTree[]) tail;
		if (s == 3) {
			ParseTree old = index == 0 ? first : arr[0];
			if (index == 0) first = arr[0];
			tail = arr[1];
			setSizeAndBumpMod(2);
			return old;
		}
		int tailLen = s - 1;
		ParseTree old;
		if (index == 0) {
			old = first;
			first = arr[0];
			System.arraycopy(arr, 1, arr, 0, tailLen - 1);
		}
		else {
			int tIdx = index - 1;
			old = arr[tIdx];
			int moved = tailLen - tIdx - 1;
			if (moved > 0) System.arraycopy(arr, tIdx + 1, arr, tIdx, moved);
		}
		arr[tailLen - 1] = null;
		setSizeAndBumpMod(s - 1);
		return old;
	}

	@Override
	public boolean remove(Object o) {
		int idx = indexOf(o);
		if (idx < 0) return false;
		remove(idx);
		return true;
	}

	@Override
	public void clear() {
		first = null;
		tail = null;
		setSizeAndBumpMod(0);
	}

	@Override
	public boolean contains(Object o) { return indexOf(o) >= 0; }

	@Override
	public int indexOf(Object o) {
		for (int i = 0, s = size(); i < s; i++) {
			if (Objects.equals(o, get(i))) return i;
		}
		return -1;
	}

	@Override
	public int lastIndexOf(Object o) {
		for (int i = size() - 1; i >= 0; i--) {
			if (Objects.equals(o, get(i))) return i;
		}
		return -1;
	}

	@Override
	public Object[] toArray() {
		Object[] out = new Object[size()];
		copyInto(out);
		return out;
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T[] toArray(T[] a) {
		int s = size();
		T[] out = a.length >= s
			? a
			: (T[]) java.lang.reflect.Array.newInstance(a.getClass().getComponentType(), s);
		copyInto(out);
		if (out.length > s) out[s] = null;
		return out;
	}

	private void copyInto(Object[] out) {
		int s = size();
		if (s == 0) return;
		out[0] = first;
		if (s == 2) out[1] = tail;
		else if (s >= 3) System.arraycopy(tail, 0, out, 1, s - 1);
	}

	@Override
	public boolean containsAll(Collection<?> c) {
		for (Object e : c) if (!contains(e)) return false;
		return true;
	}

	@Override
	public boolean addAll(Collection<? extends ParseTree> c) {
		return addAll(size(), c);
	}

	@Override
	public boolean addAll(int index, Collection<? extends ParseTree> c) {
		int s = size();
		if (index < 0 || index > s) throw oob(index);
		Object[] src = c.toArray();
		if (src.length == 0) return false;
		for (int i = 0; i < src.length; i++) {
			add(index + i, (ParseTree) src[i]);
		}
		return true;
	}

	@Override
	public boolean removeAll(Collection<?> c) { return batchRemove(Objects.requireNonNull(c), false); }

	@Override
	public boolean retainAll(Collection<?> c) { return batchRemove(Objects.requireNonNull(c), true); }

	private boolean batchRemove(Collection<?> c, boolean retain) {
		boolean modified = false;
		for (int i = size() - 1; i >= 0; i--) {
			if (c.contains(get(i)) != retain) {
				remove(i);
				modified = true;
			}
		}
		return modified;
	}

	@Override
	public Iterator<ParseTree> iterator() { return new Iter(0); }

	@Override
	public ListIterator<ParseTree> listIterator() { return new Iter(0); }

	@Override
	public ListIterator<ParseTree> listIterator(int index) {
		if (index < 0 || index > size()) throw oob(index);
		return new Iter(index);
	}

	@Override
	public List<ParseTree> subList(int fromIndex, int toIndex) {
		int s = size();
		if (fromIndex < 0) throw new IndexOutOfBoundsException("fromIndex = " + fromIndex);
		if (toIndex > s) throw new IndexOutOfBoundsException("toIndex = " + toIndex);
		if (fromIndex > toIndex) throw new IllegalArgumentException("fromIndex(" + fromIndex + ") > toIndex(" + toIndex + ")");
		return new SubList(this, fromIndex, toIndex - fromIndex);
	}

	@Override
	public boolean equals(Object o) {
		if (o == this) return true;
		if (!(o instanceof List)) return false;
		List<?> other = (List<?>) o;
		int s = size();
		if (other.size() != s) return false;
		if (other instanceof RandomAccess) {
			for (int i = 0; i < s; i++) {
				if (!Objects.equals(get(i), other.get(i))) return false;
			}
			return true;
		}
		Iterator<?> it = other.iterator();
		for (int i = 0; i < s; i++) {
			if (!it.hasNext() || !Objects.equals(get(i), it.next())) return false;
		}
		return !it.hasNext();
	}

	@Override
	public int hashCode() {
		int h = 1;
		for (int i = 0, s = size(); i < s; i++) {
			ParseTree e = get(i);
			h = 31 * h + (e == null ? 0 : e.hashCode());
		}
		return h;
	}

	@Override
	public String toString() {
		int s = size();
		if (s == 0) return "[]";
		StringBuilder sb = new StringBuilder().append('[');
		for (int i = 0; i < s; i++) {
			if (i > 0) sb.append(", ");
			ParseTree e = get(i);
			sb.append(e == (Object) this ? "(this Collection)" : e);
		}
		return sb.append(']').toString();
	}

	private final class Iter implements ListIterator<ParseTree> {
		private int cursor;
		private int lastRet = -1;
		private int expectedMod;

		Iter(int index) {
			this.cursor = index;
			this.expectedMod = modCount();
		}

		private void checkForComodification() {
			if (expectedMod != modCount()) {
				throw new ConcurrentModificationException();
			}
		}

		@Override public boolean hasNext() { return cursor < size(); }
		@Override public boolean hasPrevious() { return cursor > 0; }
		@Override public int nextIndex() { return cursor; }
		@Override public int previousIndex() { return cursor - 1; }

		@Override
		public ParseTree next() {
			checkForComodification();
			if (cursor >= size()) throw new NoSuchElementException();
			return get(lastRet = cursor++);
		}

		@Override
		public ParseTree previous() {
			checkForComodification();
			if (cursor <= 0) throw new NoSuchElementException();
			return get(lastRet = --cursor);
		}

		@Override
		public void remove() {
			if (lastRet < 0) throw new IllegalStateException();
			checkForComodification();
			SmallChildList.this.remove(lastRet);
			if (lastRet < cursor) cursor--;
			lastRet = -1;
			expectedMod = modCount();
		}

		@Override
		public void set(ParseTree e) {
			if (lastRet < 0) throw new IllegalStateException();
			checkForComodification();
			SmallChildList.this.set(lastRet, e);
		}

		@Override
		public void add(ParseTree e) {
			checkForComodification();
			SmallChildList.this.add(cursor++, e);
			lastRet = -1;
			expectedMod = modCount();
		}
	}

	private static final class SubList extends AbstractList<ParseTree> implements RandomAccess {
		private final SmallChildList root;
		private final int offset;
		private int subSize;
		private int expectedRootMod;

		SubList(SmallChildList root, int offset, int subSize) {
			this.root = root;
			this.offset = offset;
			this.subSize = subSize;
			this.expectedRootMod = root.modCount();
		}

		private void checkForComodification() {
			if (expectedRootMod != root.modCount()) {
				throw new ConcurrentModificationException();
			}
		}

		private void rangeCheck(int index, int maxExclusive) {
			if (index < 0 || index >= maxExclusive) {
				throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + subSize);
			}
		}

		@Override
		public int size() {
			checkForComodification();
			return subSize;
		}

		@Override
		public ParseTree get(int index) {
			checkForComodification();
			rangeCheck(index, subSize);
			return root.get(offset + index);
		}

		@Override
		public ParseTree set(int index, ParseTree element) {
			checkForComodification();
			rangeCheck(index, subSize);
			return root.set(offset + index, element);
		}

		@Override
		public void add(int index, ParseTree element) {
			checkForComodification();
			rangeCheck(index, subSize + 1);
			root.add(offset + index, element);
			subSize++;
			this.modCount++;
			expectedRootMod = root.modCount();
		}

		@Override
		public ParseTree remove(int index) {
			checkForComodification();
			rangeCheck(index, subSize);
			ParseTree old = root.remove(offset + index);
			subSize--;
			this.modCount++;
			expectedRootMod = root.modCount();
			return old;
		}
	}
}
