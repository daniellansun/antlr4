/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;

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
 * Compact, monomorphic, mutable {@link List} of {@link ParseTree} children used
 * internally by {@link ParserRuleContext#children}.
 *
 * <p>Holds up to 3 children inline in object fields ({@link #first},
 * {@link #second}, {@link #thirdOrTail}) inside an exact 32-byte CompressedOops
 * layout (covering ~93.7% of real Java/Groovy rule nodes with zero
 * {@code Object[]} allocation) and starts tail arrays at capacity
 * {@value #INITIAL_TAIL_CAPACITY} (holding up to 8 children in a 40-byte
 * CompressedOops array without resizing).</p>
 *
 * <p>Supports lazy {@link TerminalNodeImpl} materialization in place without
 * class conversion or bimorphic dispatch: rule-only parents keep
 * {@link #owner} as {@code null} (skipping {@code instanceof Token} checks on
 * reads and avoiding cyclic GC card marks), while the first raw {@link Token}
 * leaf simply records {@link #owner} in place and stores the raw {@link Token}
 * until first observation.</p>
 *
 * <p>Canonical representation invariant (maintained across all mutators,
 * including {@code null} elements):</p>
 * <ul>
 *   <li>{@code size == 0}: {@code first == null && second == null && thirdOrTail == null}</li>
 *   <li>{@code size == 1}: {@code first == elem[0] && second == null && thirdOrTail == null}</li>
 *   <li>{@code size == 2}: {@code first == elem[0] && second == elem[1] && thirdOrTail == null}</li>
 *   <li>{@code size == 3}: {@code first == elem[0] && second == elem[1] && thirdOrTail == elem[2]} (never an {@code Object[]})</li>
 *   <li>{@code size >= 4}: {@code first == elem[0]}, {@code second == elem[1]}, and {@code thirdOrTail} is an {@code Object[]} of length {@code >= size - 2} holding {@code elem[2..size-1]} with {@code null} in unused trailing slots.</li>
 * </ul>
 *
 * <p>Package-private: exposed to callers strictly through the standard
 * {@link List}{@code <ParseTree>} interface on {@link ParserRuleContext#children}.
 * Packs a 24-bit element count (up to 16,777,215 direct children per rule node)
 * alongside an 8-bit structural modification counter in {@link #sizeAndMod} so
 * fail-fast iterators and {@link #subList} views detect concurrent modification
 * without inflating the 32-byte layout.</p>
 */
final class SmallChildList implements List<ParseTree>, RandomAccess {
	/**
	 * Initial tail array length (combined with {@link #first} and
	 * {@link #second}, holds 8 children in a 40-byte CompressedOops tail array
	 * without resizing).
	 */
	static final int INITIAL_TAIL_CAPACITY = 6;
	static final int SIZE_MASK = 0x00FFFFFF;
	private static final int MOD_INC = 1 << 24;
	static final int MOD_AND_SIZE_INC = MOD_INC + 1;

	/**
	 * Lower 24 bits: list size ({@code 0..SIZE_MASK}); upper 8 bits:
	 * structural {@code modCount}.
	 */
	int sizeAndMod;
	Object first;
	Object second;
	Object thirdOrTail;
	/**
	 * Owning context once any raw {@link Token} leaf has been stored, or
	 * {@code null} for rule-only nodes.
	 */
	ParserRuleContext owner;

	SmallChildList() {
	}

	SmallChildList(Object first) {
		this.first = first;
		this.sizeAndMod = 1;
	}

	SmallChildList(ParserRuleContext owner, Object firstToken) {
		this.owner = owner;
		this.first = firstToken;
		this.sizeAndMod = 1;
	}

	static SmallChildList of(Object first) {
		return new SmallChildList(first);
	}

	static SmallChildList ofRawToken(ParserRuleContext owner, Token firstToken) {
		return new SmallChildList(owner, firstToken);
	}

	final int modCount() {
		return sizeAndMod >>> 24;
	}

	private void setSizeAndBumpMod(int newSize) {
		sizeAndMod = ((sizeAndMod + MOD_INC) & ~SIZE_MASK) | newSize;
	}

	/**
	 * Raw slot read without triggering lazy {@link Token} materialization.
	 * Callers must pass {@code size == size()} and a valid {@code 0 <= index < size}.
	 *
	 * @param index slot index in {@code [0, size)}
	 * @param size current list size
	 * @return raw slot contents (a {@link ParseTree}, unmaterialized {@link Token}, or {@code null})
	 */
	final Object rawGet(int index, int size) {
		if (index == 0) {
			return first;
		}
		if (index == 1) {
			return second;
		}
		Object t = thirdOrTail;
		return size == 3 ? t : ((Object[]) t)[index - 2];
	}

	/**
	 * Raw slot write in place (also used to cache materialized
	 * {@link TerminalNodeImpl} leaves).
	 *
	 * @param index slot index in {@code [0, size)}
	 * @param size current list size
	 * @param value raw value to store at {@code index}
	 */
	final void rawSet(int index, int size, Object value) {
		if (index == 0) {
			first = value;
		}
		else if (index == 1) {
			second = value;
		}
		else if (size == 3) {
			thirdOrTail = value;
		}
		else {
			((Object[]) thirdOrTail)[index - 2] = value;
		}
	}

	/**
	 * Returns {@code true} only when {@code raw} is an unmaterialized raw
	 * {@link Token} leaf owned by this list (never a hybrid {@link ParseTree}
	 * implementation that also implements {@link Token}).
	 *
	 * @param raw slot value to inspect
	 * @return {@code true} if {@code raw} requires lazy {@link TerminalNodeImpl} materialization
	 */
	final boolean isRawToken(Object raw) {
		return owner != null && raw instanceof Token && !(raw instanceof ParseTree);
	}

	/**
	 * Materializes a raw {@link Token} at {@code index} and caches the resulting
	 * {@link TerminalNodeImpl} in place without incrementing {@code modCount}.
	 *
	 * @param index slot index in {@code [0, size)}
	 * @param size current list size
	 * @param raw unmaterialized token stored at {@code index}
	 * @return the newly created and cached {@link TerminalNodeImpl}
	 */
	final ParseTree materializeAt(int index, int size, Token raw) {
		TerminalNodeImpl node = new TerminalNodeImpl(raw, owner);
		rawSet(index, size, node);
		return node;
	}

	/**
	 * Materializes a detached raw {@link Token} being returned from
	 * {@link #set} or {@link #remove}.
	 *
	 * @param raw unmaterialized token removed from the list
	 * @return a detached {@link TerminalNodeImpl} wrapping {@code raw}
	 */
	private static ParseTree materializeRaw(Token raw) {
		return new TerminalNodeImpl(raw);
	}

	/**
	 * Eagerly materializes every raw {@link Token} slot in place without
	 * incrementing {@code modCount}.
	 */
	final void materializeAllSlots() {
		ParserRuleContext o = owner;
		if (o == null) {
			return;
		}
		int s = sizeAndMod & SIZE_MASK;
		if (s == 0) {
			owner = null;
			return;
		}
		if (isRawToken(first)) {
			first = new TerminalNodeImpl((Token) first, o);
		}
		if (s == 1) {
			owner = null;
			return;
		}
		if (isRawToken(second)) {
			second = new TerminalNodeImpl((Token) second, o);
		}
		if (s == 2) {
			owner = null;
			return;
		}
		if (s == 3) {
			if (isRawToken(thirdOrTail)) {
				thirdOrTail = new TerminalNodeImpl((Token) thirdOrTail, o);
			}
			owner = null;
			return;
		}
		Object[] arr = (Object[]) thirdOrTail;
		for (int i = 0, n = s - 2; i < n; i++) {
			Object elem = arr[i];
			if (isRawToken(elem)) {
				arr[i] = new TerminalNodeImpl((Token) elem, o);
			}
		}
		owner = null;
	}

	/**
	 * Copies children from {@code src} during {@link ParserRuleContext#copyFrom},
	 * re-parenting any {@link ErrorNodeImpl} instances to {@code newParent} and
	 * preserving unmaterialized raw {@link Token} leaves without allocating
	 * {@link TerminalNodeImpl} wrappers.
	 *
	 * @param src source child list to copy
	 * @param newParent owning context for the copied child list
	 * @return a new {@link SmallChildList} containing the copied children
	 */
	static SmallChildList copyForCopyFrom(List<ParseTree> src, ParserRuleContext newParent) {
		SmallChildList scl = src instanceof SmallChildList ? (SmallChildList) src : null;
		int n = src.size();
		if (n > SIZE_MASK) {
			throw new OutOfMemoryError();
		}
		SmallChildList dest = new SmallChildList();
		if (scl != null && scl.owner != null) {
			dest.owner = newParent;
		}
		if (n == 0) {
			return dest;
		}
		dest.first = reparentError(readSource(src, scl, 0, n), newParent);
		if (n == 1) {
			dest.sizeAndMod = 1;
			return dest;
		}
		dest.second = reparentError(readSource(src, scl, 1, n), newParent);
		if (n == 2) {
			dest.sizeAndMod = 2;
			return dest;
		}
		Object c2 = reparentError(readSource(src, scl, 2, n), newParent);
		if (n == 3) {
			dest.thirdOrTail = c2;
			dest.sizeAndMod = 3;
			return dest;
		}
		Object[] arr = new Object[Math.max(INITIAL_TAIL_CAPACITY, n - 2)];
		arr[0] = c2;
		for (int i = 3; i < n; i++) {
			arr[i - 2] = reparentError(readSource(src, scl, i, n), newParent);
		}
		dest.thirdOrTail = arr;
		dest.sizeAndMod = n;
		return dest;
	}

	private static Object readSource(List<ParseTree> src, SmallChildList scl, int index, int size) {
		return scl != null ? scl.rawGet(index, size) : src.get(index);
	}

	private static Object reparentError(Object child, ParserRuleContext newParent) {
		if (child instanceof ErrorNodeImpl) {
			((ErrorNodeImpl) child).setParent(newParent);
		}
		assert !(child instanceof ParseTree) || newParent.checkParentInvariant((ParseTree) child);
		return child;
	}

	/**
	 * Hot append path handling {@code 1->2} and {@code 2->3} inline with zero
	 * allocations and zero array checkcasts, outlining {@code 0->1},
	 * {@code 3->4} tail allocation, and {@code 4+} stores to
	 * {@link SmallChildListOps#addTailOrInsert} ({@code > 325 B FreqInlineSize}).
	 *
	 * @param e child element (or raw {@link Token}) to append
	 */
	final void addFast(Object e) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (s == 1) {
			second = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		if (s == 2) {
			thirdOrTail = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		SmallChildListOps.addTailOrInsert(this, e, sm, s, s);
	}

	final void addRawTokenFast(ParserRuleContext parent, Object e) {
		if (owner == null) {
			owner = parent;
		}
		addFast(e);
	}

	/**
	 * Replaces the most recently added child in place, or appends {@code e} if
	 * this list is empty.
	 *
	 * @param e replacement (or newly appended) child node
	 */
	final void replaceLast(ParseTree e) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (s == 0) {
			first = e;
			sizeAndMod = sm + MOD_AND_SIZE_INC;
			return;
		}
		rawSet(s - 1, s, e);
	}

	/**
	 * Shared last-element pop maintaining the canonical 3-inline-slot layout.
	 *
	 * @return the removed raw slot value
	 */
	private Object popLastRaw() {
		int s = sizeAndMod & SIZE_MASK;
		if (s == 0) {
			throw oob(-1);
		}
		Object old;
		if (s == 1) {
			old = first;
			first = null;
		}
		else if (s == 2) {
			old = second;
			second = null;
		}
		else if (s == 3) {
			old = thirdOrTail;
			thirdOrTail = null;
		}
		else {
			Object[] arr = (Object[]) thirdOrTail;
			if (s == 4) {
				old = arr[1];
				thirdOrTail = arr[0];
			}
			else {
				int last = s - 3;
				old = arr[last];
				arr[last] = null;
			}
		}
		setSizeAndBumpMod(s - 1);
		return old;
	}

	/**
	 * Discards the last child without materializing a raw {@link Token}.
	 */
	final void discardLast() {
		popLastRaw();
	}

	/**
	 * Removes and returns the last child, materializing a detached raw
	 * {@link Token} if needed.
	 *
	 * @return the removed {@link ParseTree} child
	 */
	final ParseTree removeLast() {
		Object old = popLastRaw();
		return isRawToken(old) ? materializeRaw((Token) old) : (ParseTree) old;
	}

	private ParseTree resolveSlot(Object raw, int index, int s) {
		if (owner == null || raw instanceof ParserRuleContext) {
			return (ParseTree) raw;
		}
		return materializeOrResolveSlot(raw, index, s);
	}

	private ParseTree materializeOrResolveSlot(Object raw, int index, int s) {
		if (raw == null) {
			return null;
		}
		Class<?> cls = raw.getClass();
		if (cls == TerminalNodeImpl.class) {
			return (ParseTree) raw;
		}
		if (cls == CommonToken.class) {
			TerminalNodeImpl node = new TerminalNodeImpl((CommonToken) raw, owner);
			rawSet(index, s, node);
			return node;
		}
		return materializeSlow(raw, index, s);
	}

	private ParseTree materializeSlow(Object raw, int index, int s) {
		if (isRawToken(raw)) {
			return materializeAt(index, s, (Token) raw);
		}
		return (ParseTree) raw;
	}

	/**
	 * Bounds-checked lookup returning {@code null} when {@code index} is out of
	 * range, materializing raw {@link Token} leaves lazily in place.
	 *
	 * @param index child index to look up
	 * @return child at {@code index}, or {@code null} if out of range
	 */
	final ParseTree getOrNull(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) {
			return null;
		}
		return resolveSlot(rawGet(index, s), index, s);
	}

	/**
	 * Trims any excess tail-array capacity to match {@code size - 2}.
	 */
	final void trimToSize() {
		int s = sizeAndMod & SIZE_MASK;
		if (s >= 4) {
			Object[] arr = (Object[]) thirdOrTail;
			int used = s - 2;
			if (arr.length > used) {
				thirdOrTail = Arrays.copyOf(arr, used);
			}
		}
	}

	/**
	 * Visible for same-package unit tests verifying tail-array growth and
	 * trimming.
	 *
	 * @return current tail array length, or {@code 0} when stored inline
	 */
	final int tailArrayCapacity() {
		return (sizeAndMod & SIZE_MASK) >= 4 ? ((Object[]) thirdOrTail).length : 0;
	}

	final IndexOutOfBoundsException oob(int index) {
		return new IndexOutOfBoundsException("Index: " + index + ", Size: " + (sizeAndMod & SIZE_MASK));
	}

	/**
	 * Returns the number of children.
	 * @return the masked size
	 */
	@Override
	public final int size() { return sizeAndMod & SIZE_MASK; }

	/**
	 * Returns {@code true} when {@link #size()} is 0.
	 * @return whether this list is empty
	 */
	@Override
	public final boolean isEmpty() { return (sizeAndMod & SIZE_MASK) == 0; }

	/**
	 * Returns the child at {@code index}. A raw token slot is materialized.
	 * @param index child index
	 * @return the child
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	@Override
	public final ParseTree get(int index) {
		int s = size();
		if (index < 0 || index >= s) {
			throw oob(index);
		}
		return resolveSlot(rawGet(index, s), index, s);
	}

	/**
	 * Replaces the child at {@code index}. A raw token previously stored there is materialized.
	 * @param index child index
	 * @param element replacement child
	 * @return the previous child
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	@Override
	public final ParseTree set(int index, ParseTree element) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) {
			throw oob(index);
		}
		Object old = rawGet(index, s);
		rawSet(index, s, element);
		return isRawToken(old) ? materializeRaw((Token) old) : (ParseTree) old;
	}

	/**
	 * Appends {@code e}.
	 * @param e child to append
	 * @return {@code true}
	 */
	@Override
	public final boolean add(ParseTree e) {
		addFast(e);
		return true;
	}

	/**
	 * Inserts {@code element} at {@code index}. An index equal to {@link #size()} appends.
	 * @param index insertion index
	 * @param element child to insert
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	@Override
	public final void add(int index, ParseTree element) {
		int sm = sizeAndMod;
		int s = sm & SIZE_MASK;
		if (index < 0 || index > s) throw oob(index);
		if (index == s) {
			addFast(element);
			return;
		}
		SmallChildListOps.addTailOrInsert(this, element, sm, s, index);
	}

	/**
	 * Removes the child at {@code index}. A raw token is materialized in the result.
	 * @param index child index
	 * @return the removed child
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	@Override
	public final ParseTree remove(int index) {
		int s = sizeAndMod & SIZE_MASK;
		if (index < 0 || index >= s) throw oob(index);
		if (index == s - 1) return removeLast();
		Object old;
		if (s == 2) {
			old = first;
			first = second;
			second = null;
		}
		else if (s == 3) {
			if (index == 0) {
				old = first;
				first = second;
			}
			else {
				old = second;
			}
			second = thirdOrTail;
			thirdOrTail = null;
		}
		else if (s == 4) {
			Object[] arr = (Object[]) thirdOrTail;
			if (index == 0) {
				old = first;
				first = second;
				second = arr[0];
			}
			else if (index == 1) {
				old = second;
				second = arr[0];
			}
			else {
				old = arr[0];
			}
			thirdOrTail = arr[1];
		}
		else {
			Object[] arr = (Object[]) thirdOrTail;
			int tailLen = s - 2;
			if (index == 0) {
				old = first;
				first = second;
				second = arr[0];
				System.arraycopy(arr, 1, arr, 0, tailLen - 1);
			}
			else if (index == 1) {
				old = second;
				second = arr[0];
				System.arraycopy(arr, 1, arr, 0, tailLen - 1);
			}
			else {
				int tIdx = index - 2;
				old = arr[tIdx];
				System.arraycopy(arr, tIdx + 1, arr, tIdx, tailLen - tIdx - 1);
			}
			arr[tailLen - 1] = null;
		}
		setSizeAndBumpMod(s - 1);
		return isRawToken(old) ? materializeRaw((Token) old) : (ParseTree) old;
	}

	/**
	 * Removes the first child equal to {@code o}.
	 * @param o child to remove
	 * @return {@code true} when a child was removed
	 */
	@Override
	public boolean remove(Object o) {
		int idx = indexOf(o);
		if (idx < 0) return false;
		remove(idx);
		return true;
	}

	/**
	 * Drops every child and resets the size to 0.
	 */
	@Override
	public void clear() {
		first = null;
		second = null;
		thirdOrTail = null;
		setSizeAndBumpMod(0);
	}

	/**
	 * Returns {@code true} when a child equals {@code o}.
	 * @param o child to find
	 * @return {@code true} when {@link #indexOf(Object)} is non-negative
	 */
	@Override
	public boolean contains(Object o) { return indexOf(o) >= 0; }

	/**
	 * Returns the first index of a child equal to {@code o}, or -1.
	 * @param o child to find
	 * @return the index, or -1
	 */
	@Override
	public int indexOf(Object o) {
		for (int i = 0, s = size(); i < s; i++) {
			if (Objects.equals(o, get(i))) return i;
		}
		return -1;
	}

	/**
	 * Returns the last index of a child equal to {@code o}, or -1.
	 * @param o child to find
	 * @return the index, or -1
	 */
	@Override
	public int lastIndexOf(Object o) {
		for (int i = size() - 1; i >= 0; i--) {
			if (Objects.equals(o, get(i))) return i;
		}
		return -1;
	}

	/**
	 * Copies the children into a new array.
	 * @return the children
	 */
	@Override
	public Object[] toArray() {
		Object[] out = new Object[size()];
		copyInto(out);
		return out;
	}

	/**
	 * Copies the children into {@code a}, allocating a larger array when {@code a} is too short.
	 * A spare slot after the children is set to {@code null}.
	 * @param a destination array
	 * @param <T> array component type
	 * @return {@code a}, or a new array when {@code a} is too short
	 */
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
		if (owner == null) {
			out[0] = first;
			if (s >= 2) out[1] = second;
			if (s == 3) out[2] = thirdOrTail;
			else if (s >= 4) System.arraycopy(thirdOrTail, 0, out, 2, s - 2);
			return;
		}
		for (int i = 0; i < s; i++) {
			out[i] = get(i);
		}
	}

	/**
	 * Returns {@code true} when every element of {@code c} is a child.
	 * @param c elements to test
	 * @return {@code true} when all are contained
	 */
	@Override
	public boolean containsAll(Collection<?> c) {
		for (Object e : c) if (!contains(e)) return false;
		return true;
	}

	/**
	 * Appends every element of {@code c}.
	 * @param c children to append
	 * @return {@code false} when {@code c} is empty
	 */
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

	/**
	 * Returns an iterator starting at the first child.
	 * @return the iterator
	 */
	@Override
	public Iterator<ParseTree> iterator() { return new Iter(0); }

	/**
	 * Returns a list iterator starting at the first child.
	 * @return the list iterator
	 */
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

	/**
	 * Returns {@code true} when {@code o} is a list of the same children in order.
	 * @param o object to compare
	 * @return {@code true} when the lists are equal
	 */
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

	/**
	 * Returns the standard list hash of the children.
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int h = 1;
		for (int i = 0, s = size(); i < s; i++) {
			ParseTree e = get(i);
			h = 31 * h + (e == null ? 0 : e.hashCode());
		}
		return h;
	}

	/**
	 * Returns the children in brackets. This list itself is rendered as {@code (this Collection)}.
	 * @return the list text
	 */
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
