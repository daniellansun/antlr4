/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * This class implements the {@link IntSet} backed by a sorted array of
 * non-overlapping intervals. It is particularly efficient for representing
 * large collections of numbers, where the majority of elements appear as part
 * of a sequential range of numbers that are all part of the set. For example,
 * the set { 1, 2, 3, 4, 7, 8 } may be represented as { [1, 4], [7, 8] }.
 *
 * <p>
 * This class is able to represent sets containing any combination of values in
 * the range {@link Integer#MIN_VALUE} to {@link Integer#MAX_VALUE}
 * (inclusive).</p>
 */
public class IntervalSet implements IntSet {
	/**
	 * Read-only set of every character from {@link Lexer#MIN_CHAR_VALUE} through {@link Lexer#MAX_CHAR_VALUE}.
	 */
	public static final IntervalSet COMPLETE_CHAR_SET = IntervalSet.of(Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE);
	static {
		COMPLETE_CHAR_SET.setReadonly(true);
	}

	/**
	 * Read-only set with no elements.
	 */
	public static final IntervalSet EMPTY_SET = new IntervalSet();
	static {
		EMPTY_SET.setReadonly(true);
	}

	/** The list of sorted, disjoint intervals. */
    protected List<Interval> intervals;

	/**
	 * When {@code true}, mutating methods throw {@link IllegalStateException}.
	 */
    protected boolean readonly;

    /**
     * Compact bitmask materialized when {@link #setReadonly(boolean) setReadonly(true)}
     * is called on a multi-interval set whose elements fit in
     * {@code [Token.EPSILON (-2), FAST_BITS_MAX_ELEMENT]}. Bit {@code (el + 2)}
     * records membership so {@link #contains(int)} runs in O(1) without binary
     * search or pointer chasing.
     */
    static final int FAST_BITS_OFFSET = 2; // Token.EPSILON == -2 -> bit 0
    private static final int FAST_BITS_MAX_ELEMENT = 511;
    long[] fastBits;

    /**
     * Inline 128-bit ASCII bitmask ({@code 0..127}) materialized when
     * {@link #setReadonly(boolean) setReadonly(true)} is called on a large
     * multi-interval set (such as Unicode lexer character classes whose
     * {@code max > 511} skips {@link #fastBits}). Eliminates binary search over
     * dozens of Unicode intervals on ASCII code points with zero heap allocation.
     */
    boolean hasAsciiMask;
    long asciiLo;
    long asciiHi;

    /**
     * Flattened {@code [a0, b0, a1, b1, ...]} bounds array materialized when
     * {@link #setReadonly(boolean) setReadonly(true)} is called on a valid
     * sorted-disjoint set that falls outside the {@link #fastBits} range.
     * Eliminates {@link List} and {@link Interval} object dereferences during
     * non-ASCII binary search in {@link #contains(int)}.
     */
    int[] flatBounds;

	/**
	 * Uses {@code intervals} as the interval list. The list is not copied.
	 * @param intervals sorted disjoint intervals
	 */
	public IntervalSet(List<Interval> intervals) {
		this.intervals = intervals;
	}

	/**
	 * Copies the intervals of {@code set}. A {@code null} or empty set yields an empty list.
	 * @param set set to copy
	 */
	public IntervalSet(IntervalSet set) {
		if (set == null || set.isNil()) {
			this.intervals = new ArrayList<>(2);
		}
		else {
			this.intervals = new ArrayList<>(set.intervals);
		}
	}

	/**
	 * Adds each value in {@code els}. A {@code null} or empty array yields an empty set.
	 * @param els elements to add
	 */
	public IntervalSet(int... els) {
		if (els == null || els.length == 0) {
			intervals = new ArrayList<>(2); // most sets are 1 or 2 elements
		} else {
			intervals = new ArrayList<>(els.length);
			for (int e : els) add(e);
		}
	}

	/**
	 * Create a set with a single element, {@code a}.
	 * @param a the element
	 * @return the new set
	 */
    @NotNull
    public static IntervalSet of(int a) {
		IntervalSet s = new IntervalSet();
        s.add(a);
        return s;
    }

	/**
	 * Create a set with all ints within range [a..b] (inclusive).
	 * @param a inclusive start
	 * @param b inclusive end
	 * @return the new set
	 */
	public static IntervalSet of(int a, int b) {
		IntervalSet s = new IntervalSet();
		s.add(a,b);
		return s;
	}

	/**
	 * Removes every interval.
	 * @throws IllegalStateException when this set is read-only
	 */
	public void clear() {
        if ( readonly ) throw new IllegalStateException("can't alter readonly IntervalSet");
		intervals.clear();
	}

    /** Add a single element to the set.  An isolated element is stored
     *  as a range el..el.
     */
    @Override
    public void add(int el) {
        if ( readonly ) throw new IllegalStateException("can't alter readonly IntervalSet");
        add(el,el);
    }

    /** Add interval; i.e., add all integers from a to b to set.
     *  If b&lt;a, do nothing.
     *  Keep list in sorted order (by left range value).
     *  If overlap, combine ranges.  For example,
     *  If this is {1..5, 10..20}, adding 6..7 yields
     *  {1..5, 6..7, 10..20}.  Adding 4..8 yields {1..8, 10..20}.
     */
    public void add(int a, int b) {
        add(Interval.of(a, b));
    }

	// copy on write so we can cache a..a intervals and sets of that
	/**
	 * Inserts {@code addition}, merging it with any overlapping or adjacent intervals.
	 * An interval whose end is before its start is ignored.
	 * @param addition interval to add
	 * @throws IllegalStateException when this set is read-only
	 */
	protected void add(Interval addition) {
		if (readonly) throw new IllegalStateException("can't alter readonly IntervalSet");
		if (addition.b < addition.a) {
			return;
		}
		final List<Interval> ivals = intervals;
		final int n = ivals.size();
		if (n == 0) {
			ivals.add(addition);
			return;
		}
		// O(1) tail fast path for sorted appends (ATNDeserializer, LL1Analyzer, set unions).
		final Interval last = ivals.get(n - 1);
		if ((long) last.b + 1L < (long) addition.a) {
			ivals.add(addition);
			return;
		}
		if (last.b >= addition.b && last.a <= addition.a) {
			return;
		}
		if (addition.a >= last.a && (long) addition.a <= (long) last.b + 1L) {
			if (addition.b > last.b) {
				ivals.set(n - 1, Interval.of(last.a, addition.b));
			}
			return;
		}

		// Binary search for the first interval whose right edge + 1 >= addition.a
		int lo = 0;
		int hi = n;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if ((long) ivals.get(mid).b + 1L < (long) addition.a) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}

		if (lo == n) {
			ivals.add(addition);
			return;
		}
		final Interval r = ivals.get(lo);
		if ((long) addition.b + 1L < (long) r.a) {
			ivals.add(lo, addition);
			return;
		}
		if (addition.a >= r.a && addition.b <= r.b) {
			return;
		}
		int mergedA = Math.min(addition.a, r.a);
		int mergedB = Math.max(addition.b, r.b);
		int end = lo + 1;
		while (end < n) {
			Interval next = ivals.get(end);
			if ((long) mergedB + 1L < (long) next.a) {
				break;
			}
			if (next.b > mergedB) {
				mergedB = next.b;
			}
			end++;
		}
		ivals.set(lo, Interval.of(mergedA, mergedB));
		if (end > lo + 1) {
			ivals.subList(lo + 1, end).clear();
		}
	}

	/** combine all sets in the array returned the or'd value */
	public static IntervalSet or(IntervalSet[] sets) {
		IntervalSet r = new IntervalSet();
		for (IntervalSet s : sets) r.addAll(s);
		return r;
	}

	/**
	 * Adds every element of {@code set}. A {@code null} set leaves this set unchanged.
	 * @param set elements to add
	 * @return this set
	 */
	@Override
	public IntervalSet addAll(IntSet set) {
		if (set == null) {
			return this;
		}

		if (set instanceof IntervalSet) {
			IntervalSetOps.addAll(this, (IntervalSet) set);
		}
		else {
			for (int value : set.toList()) {
				add(value);
			}
		}

		return this;
	}

	/**
	 * Returns the complement of this set within {@code minElement..maxElement}.
	 * @param minElement inclusive lower bound of the universe
	 * @param maxElement inclusive upper bound of the universe
	 * @return the complement
	 */
    public IntervalSet complement(int minElement, int maxElement) {
        return this.complement(IntervalSet.of(minElement,maxElement));
    }

    /** {@inheritDoc} */
    @Override
    public IntervalSet complement(IntSet vocabulary) {
		if ( vocabulary==null || vocabulary.isNil() ) {
			return null; // nothing in common with null set
		}

		IntervalSet vocabularyIS;
		if (vocabulary instanceof IntervalSet) {
			vocabularyIS = (IntervalSet)vocabulary;
		}
		else {
			vocabularyIS = new IntervalSet();
			vocabularyIS.addAll(vocabulary);
		}

		return vocabularyIS.subtract(this);
    }

	/**
	 * Returns a new set containing the elements of this set that are not in {@code a}.
	 * A {@code null} or empty {@code a} copies this set.
	 * @param a elements to remove
	 * @return the difference
	 */
	@Override
	public IntervalSet subtract(IntSet a) {
		if (a == null || a.isNil()) {
			return new IntervalSet(this);
		}

		if (a instanceof IntervalSet) {
			return subtract(this, (IntervalSet)a);
		}

		IntervalSet other = new IntervalSet();
		other.addAll(a);
		return subtract(this, other);
	}

	/**
	 * Compute the set difference between two interval sets. The specific
	 * operation is {@code left - right}. If either of the input sets is
	 * {@code null}, it is treated as though it was an empty set.
	 *
	 * @param left the minuend interval set, or {@code null} for empty
	 * @param right the subtrahend interval set, or {@code null} for empty
	 * @return a new {@link IntervalSet} containing elements in {@code left} but not in {@code right}
	 */
	@NotNull
	public static IntervalSet subtract(@Nullable IntervalSet left, @Nullable IntervalSet right) {
		return IntervalSetOps.subtract(left, right);
	}

	/**
	 * Returns a new set that contains this set and {@code a}.
	 * @param a set to union
	 * @return the union
	 */
	@Override
	public IntervalSet or(IntSet a) {
		IntervalSet o = new IntervalSet(this);
		o.addAll(a);
		return o;
	}

	/** {@inheritDoc} */
	@Override
	public IntervalSet and(IntSet other) {
		if (other == null) {
			return null; // nothing in common with null set
		}
		return IntervalSetOps.and(this, (IntervalSet) other);
	}

	/**
	 * Returns {@code true} if this set and {@code other} have at least one
	 * element in common, without allocating an intermediate intersection set.
	 *
	 * @param other the set to test for overlap, or {@code null}
	 * @return {@code true} if the intersection of this set and {@code other} is non-empty
	 * @since 4.13.2.25
	 */
	public boolean intersects(@Nullable IntSet other) {
		if (other == null || other.isNil() || isNil()) {
			return false;
		}
		if (other instanceof IntervalSet) {
			return IntervalSetOps.intersects(this, (IntervalSet) other);
		}
		for (int value : other.toList()) {
			if (contains(value)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns {@code true} if this set contains every element of {@code other}
	 * ({@code other ⊆ this}), without allocating an intermediate difference set.
	 * A {@code null} or empty {@code other} set is considered a subset of every set.
	 *
	 * @param other the candidate subset, or {@code null}
	 * @return {@code true} if every element of {@code other} belongs to this set
	 * @since 4.13.2.25
	 */
	public boolean containsAll(@Nullable IntSet other) {
		if (other == null || other.isNil()) {
			return true;
		}
		if (isNil()) {
			return false;
		}
		if (other instanceof IntervalSet) {
			return IntervalSetOps.isSubsetOf((IntervalSet) other, this);
		}
		for (int value : other.toList()) {
			if (!contains(value)) {
				return false;
			}
		}
		return true;
	}

    /** {@inheritDoc} */
    @Override
    public boolean contains(int el) {
		long[] bits = fastBits;
		if (bits != null) {
			// Unsigned shift maps negative bit values (el < -2 or int wraparound at MAX_VALUE - 1..MAX_VALUE)
			// to word >= 0x02000000, strictly exceeding bits.length (<= 9).
			int bit = el + FAST_BITS_OFFSET;
			int word = bit >>> 6;
			return word < bits.length && (bits[word] & (1L << bit)) != 0L;
		}
		if (hasAsciiMask && (el & ~0x7F) == 0) {
			return (((el < 64 ? asciiLo : asciiHi) >>> el) & 1L) != 0L;
		}
		final int[] fb = flatBounds;
		if (fb != null) {
			int l = 0;
			int r = (fb.length >>> 1) - 1;
			while (l <= r) {
				int m = (l + r) >>> 1;
				int idx = m << 1;
				if (fb[idx + 1] < el) {
					l = m + 1;
				}
				else if (fb[idx] > el) {
					r = m - 1;
				}
				else {
					return true;
				}
			}
			return false;
		}
		return containsIntervals(el);
    }

	private boolean containsIntervals(int el) {
		final List<Interval> ivals = intervals;
		final int n = ivals.size();
		// PERF: FIRST/FOLLOW sets used by DefaultErrorStrategy.sync and
		// nextTokens commonly hold 1–2 intervals. Specialize n==1 / n==2
		// (dominant in generated sync() probes) then fall through to a short
		// linear scan for n<=4; binary search only for larger sets.
		if (n == 1) {
			Interval I = ivals.get(0);
			return el >= I.a && el <= I.b;
		}
		if (n == 2) {
			Interval I0 = ivals.get(0);
			if (el < I0.a) {
				return false;
			}
			if (el <= I0.b) {
				return true;
			}
			Interval I1 = ivals.get(1);
			return el >= I1.a && el <= I1.b;
		}
		if (n <= 4) {
			for (int i = 0; i < n; i++) {
				Interval I = ivals.get(i);
				if (el < I.a) {
					return false; // sorted disjoint intervals
				}
				if (el <= I.b) {
					return true;
				}
			}
			return false;
		}
		int l = 0;
		int r = n - 1;
		// Binary search for the element in the (sorted,
		// disjoint) array of intervals.
		while (l <= r) {
			int m = (l + r) >>> 1;
			Interval I = ivals.get(m);
			int a = I.a;
			int b = I.b;
			if ( b<el ) {
				l = m + 1;
			} else if ( a>el ) {
				r = m - 1;
			} else { // el >= a && el <= b
				return true;
			}
		}
		return false;
	}

    /** {@inheritDoc} */
    @Override
    public boolean isNil() {
        return intervals==null || intervals.isEmpty();
    }

	/** {@inheritDoc} */
	@Override
	public int getSingleElement() {
		if ( intervals!=null && intervals.size()==1 ) {
			Interval I = intervals.get(0);
			if ( I.a == I.b ) {
				return I.a;
			}
		}
		return Token.INVALID_TYPE;
	}

	/**
	 * Returns the maximum value contained in the set.
	 *
	 * @return the maximum value contained in the set. If the set is empty, this
	 * method returns {@link Token#INVALID_TYPE}.
	 */
	public int getMaxElement() {
		if ( isNil() ) {
			return Token.INVALID_TYPE;
		}
		Interval last = intervals.get(intervals.size()-1);
		return last.b;
	}

	/**
	 * Returns the minimum value contained in the set.
	 *
	 * @return the minimum value contained in the set. If the set is empty, this
	 * method returns {@link Token#INVALID_TYPE}.
	 */
	public int getMinElement() {
		if ( isNil() ) {
			return Token.INVALID_TYPE;
		}

		return intervals.get(0).a;
	}

	/**
	 * Return a list of Interval objects.
	 * @return {@link #intervals}
	 */
    public List<Interval> getIntervals() {
        return intervals;
    }

	/**
	 * Returns a MurmurHash of every interval endpoint.
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		final List<Interval> ivals = intervals;
		final int n = ivals.size();
		int hash = MurmurHash.initialize();
		for (int i = 0; i < n; i++) {
			Interval I = ivals.get(i);
			hash = MurmurHash.update(hash, I.a);
			hash = MurmurHash.update(hash, I.b);
		}

		return MurmurHash.finish(hash, n << 1);
	}

	/** Are two IntervalSets equal?  Because all intervals are sorted
     *  and disjoint, equals is a simple linear walk over both lists
     *  to make sure they are the same.
     * @param obj object to compare
     * @return {@code true} when both interval lists match
     */
    @Override
    public boolean equals(Object obj) {
        if (obj == this) {
            return true;
        }
        if (!(obj instanceof IntervalSet)) {
            return false;
        }
        final List<Interval> a = this.intervals;
        final List<Interval> b = ((IntervalSet) obj).intervals;
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        final int n = a.size();
        if (n != b.size()) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            Interval ia = a.get(i);
            Interval ib = b.get(i);
            if (ia != ib && (ia == null || ib == null || ia.a != ib.a || ia.b != ib.b)) {
                return false;
            }
        }
        return true;
    }

	/**
	 * Returns the intervals as numbers. A single interval is not wrapped in braces.
	 * @return the set text
	 */
	@Override
	public String toString() { return toString(false); }

	/**
	 * Returns the intervals. When {@code elemAreChar} is set, elements are quoted code points.
	 * EOF is written as {@code <EOF>}.
	 * @param elemAreChar whether to render elements as characters
	 * @return the set text
	 */
	public String toString(boolean elemAreChar) {
		if ( this.intervals==null || this.intervals.isEmpty() ) {
			return "{}";
		}
		final boolean multi = this.size() > 1;
		StringBuilder buf = new StringBuilder();
		if ( multi ) {
			buf.append("{");
		}
		for (int i = 0, n = this.intervals.size(); i < n; i++) {
			Interval I = this.intervals.get(i);
			int a = I.a;
			int b = I.b;
			if ( a==b ) {
				if ( a==Token.EOF ) buf.append("<EOF>");
				else if ( elemAreChar ) buf.append("'").appendCodePoint(a).append("'");
				else buf.append(a);
			}
			else {
				if ( elemAreChar ) buf.append("'").appendCodePoint(a).append("'..'").appendCodePoint(b).append("'");
				else buf.append(a).append("..").append(b);
			}
			if ( i + 1 < n ) {
				buf.append(", ");
			}
		}
		if ( multi ) {
			buf.append("}");
		}
		return buf.toString();
	}

	/**
	 * @deprecated Use {@link #toString(Vocabulary)} instead.
	 */
	@Deprecated
	public String toString(String[] tokenNames) {
		return toString(VocabularyImpl.fromTokenNames(tokenNames));
	}

	/**
	 * Returns the elements using {@code vocabulary} display names.
	 * A range is expanded to one name per element.
	 * @param vocabulary vocabulary that names token types
	 * @return the set text
	 */
	public String toString(@NotNull Vocabulary vocabulary) {
		if ( this.intervals==null || this.intervals.isEmpty() ) {
			return "{}";
		}
		final boolean multi = this.size() > 1;
		StringBuilder buf = new StringBuilder();
		if ( multi ) {
			buf.append("{");
		}
		for (int idx = 0, n = this.intervals.size(); idx < n; idx++) {
			Interval I = this.intervals.get(idx);
			int a = I.a;
			int b = I.b;
			if ( a==b ) {
				buf.append(elementName(vocabulary, a));
			}
			else {
				for (int i = a; ; i++) {
					if ( i>a ) buf.append(", ");
                    buf.append(elementName(vocabulary, i));
					if ( i == b ) break;
				}
			}
			if ( idx + 1 < n ) {
				buf.append(", ");
			}
		}
		if ( multi ) {
			buf.append("}");
		}
        return buf.toString();
    }

	/**
	 * @deprecated Use {@link #elementName(Vocabulary, int)} instead.
	 */
	@Deprecated
	protected String elementName(String[] tokenNames, int a) {
		return elementName(VocabularyImpl.fromTokenNames(tokenNames), a);
	}

	@NotNull
	/**
	 * Returns the display name of element {@code a}.
	 * EOF and epsilon use {@code <EOF>} and {@code <EPSILON>}.
	 * @param vocabulary vocabulary that names other elements
	 * @param a element to name
	 * @return the display name
	 */
	protected String elementName(@NotNull Vocabulary vocabulary, int a) {
		if (a == Token.EOF) {
			return "<EOF>";
		}
		else if (a == Token.EPSILON) {
			return "<EPSILON>";
		}
		else {
			return vocabulary.getDisplayName(a);
		}
	}

    @Override
	/**
	 * Returns the number of integer elements, not the number of intervals.
	 * @return the element count
	 */
	public int size() {
		int numIntervals = intervals.size();
		if (numIntervals == 1) {
			Interval firstInterval = intervals.get(0);
			return firstInterval.b - firstInterval.a + 1;
		}
		int n = 0;
		for (int i = 0; i < numIntervals; i++) {
			Interval interval = intervals.get(i);
			n += (interval.b - interval.a + 1);
		}
		return n;
	}

	/**
	 * Returns the {@code i}-th element in ascending sorted order across all
	 * intervals in this set in {@code O(numIntervals)} time, or {@code -1} if
	 * {@code i < 0} or {@code i >= size()}.
	 *
	 * <p>Callers that need to distinguish an out-of-range return value
	 * ({@code -1}) from {@link Token#EOF} ({@code -1}) must bounds-check
	 * {@code i} against {@link #size()} first.</p>
	 *
	 * @param i zero-based element index
	 * @return the {@code i}-th element, or {@code -1} if out of range
	 * @since 4.13.2.24
	 */
	public int get(int i) {
		if (i < 0 || intervals == null) {
			return -1;
		}
		long offset = i;
		for (int idx = 0, n = intervals.size(); idx < n; idx++) {
			Interval interval = intervals.get(idx);
			long span = (long) interval.b - (long) interval.a + 1L;
			if (span <= 0L) {
				continue;
			}
			if (offset < span) {
				return (int) ((long) interval.a + offset);
			}
			offset -= span;
		}
		return -1;
	}

	/**
	 * Returns every element in ascending order.
	 * @return the elements
	 */
	public IntegerList toIntegerList() {
		IntegerList values = new IntegerList(size());
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval interval = intervals.get(i);
			int a = interval.a;
			int b = interval.b;
			for (int v = a; ; v++) {
				values.add(v);
				if (v == b) break;
			}
		}
		return values;
	}

    @Override
	/**
	 * Returns every element in ascending order.
	 * @return the elements
	 */
    public List<Integer> toList() {
		List<Integer> values = new ArrayList<>(size());
        for (int i = 0, n = intervals.size(); i < n; i++) {
            Interval interval = intervals.get(i);
            int a = interval.a;
            int b = interval.b;
            for (int v = a; ; v++) {
                values.add(v);
                if (v == b) break;
            }
        }
		return values;
	}

	/**
	 * Returns every element in a set.
	 * @return the elements
	 */
	public Set<Integer> toSet() {
		Set<Integer> s = new HashSet<>(size());
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval I = intervals.get(i);
			int a = I.a;
			int b = I.b;
			for (int v = a; ; v++) {
				s.add(v);
				if (v == b) break;
			}
		}
		return s;
	}

	/**
	 * Returns every element in ascending order.
	 * @return the elements
	 */
	public int[] toArray() {
		int[] result = new int[size()];
		int pos = 0;
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval interval = intervals.get(i);
			int a = interval.a;
			int b = interval.b;
			for (int v = a; ; v++) {
				result[pos++] = v;
				if (v == b) break;
			}
		}
		return result;
	}

	@Override
	/**
	 * Removes {@code el}.
	 * @param el element to remove
	 * @throws IllegalStateException when this set is read-only
	 */
	public void remove(int el) {
		if (readonly) throw new IllegalStateException("can't alter readonly IntervalSet");
		IntervalSetOps.remove(intervals, el);
	}

	/**
	 * Returns whether mutating methods are rejected.
	 * @return {@link #readonly}
	 */
    public boolean isReadonly() {
        return readonly;
    }

	/**
	 * Sets the read-only flag. Turning it on builds the fast membership tables.
	 * Clearing it on an already read-only set is rejected.
	 * @param readonly {@code true} to freeze this set
	 * @throws IllegalStateException when clearing the flag of a read-only set
	 */
    public void setReadonly(boolean readonly) {
        if ( this.readonly && !readonly ) throw new IllegalStateException("can't alter readonly IntervalSet");
        if (readonly && !this.readonly) {
            buildFastBits();
        }
        this.readonly = readonly;
    }

    private void buildFastBits() {
        List<Interval> ivals = intervals;
        if (ivals == null || ivals.isEmpty()) {
            return;
        }
        final int n = ivals.size();
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int prevB = Integer.MIN_VALUE;
        int validCount = 0;
        boolean sortedDisjoint = true;
        for (int i = 0; i < n; i++) {
            Interval iv = ivals.get(i);
            if (iv == null || iv.a > iv.b) {
                continue;
            }
            if (validCount > 0 && iv.a <= prevB) {
                sortedDisjoint = false;
            }
            if (iv.a < min) {
                min = iv.a;
            }
            if (iv.b > max) {
                max = iv.b;
            }
            prevB = iv.b;
            validCount++;
        }
        if (validCount == 0) {
            return;
        }
        if (min >= -FAST_BITS_OFFSET && max <= FAST_BITS_MAX_ELEMENT) {
            int maxBit = max + FAST_BITS_OFFSET;
            long[] bits = new long[(maxBit >>> 6) + 1];
            for (int i = 0; i < n; i++) {
                Interval iv = ivals.get(i);
                if (iv == null || iv.a > iv.b) {
                    continue;
                }
                for (int el = iv.a; ; el++) {
                    int bit = el + FAST_BITS_OFFSET;
                    bits[bit >>> 6] |= (1L << bit);
                    if (el == iv.b) {
                        break;
                    }
                }
            }
            this.fastBits = bits;
            return;
        }
        // Populate zero-allocation inline 128-bit ASCII mask and flat bounds array
        // for large Unicode/character sets outside the fastBits range. Pure-ASCII
        // intervals [0..127] are answered in O(1) by asciiLo/asciiHi before
        // containsSlow is ever reached, so flatBounds omits them to halve memory
        // footprint and binary-search depth on Unicode probes.
        long lo = 0L;
        long hi = 0L;
        int nonAsciiCount = 0;
        if (sortedDisjoint) {
            for (int i = 0; i < n; i++) {
                Interval iv = ivals.get(i);
                if (iv != null && iv.a <= iv.b && (iv.a < 0 || iv.b > 127)) {
                    nonAsciiCount++;
                }
            }
        }
        int[] fb = sortedDisjoint ? new int[nonAsciiCount << 1] : null;
        int fbPos = 0;
        for (int i = 0; i < n; i++) {
            Interval iv = ivals.get(i);
            if (iv == null || iv.a > iv.b) {
                continue;
            }
            if (fb != null && (iv.a < 0 || iv.b > 127)) {
                fb[fbPos++] = iv.a;
                fb[fbPos++] = iv.b;
            }
            if (iv.a > 127 || iv.b < 0) {
                continue;
            }
            int from = Math.max(0, iv.a);
            int to = Math.min(127, iv.b);
            for (int el = from; el <= to; el++) {
                if (el < 64) {
                    lo |= (1L << el);
                }
                else {
                    hi |= (1L << el);
                }
            }
        }
        this.asciiLo = lo;
        this.asciiHi = hi;
        this.hasAsciiMask = true;
        this.flatBounds = fb;
    }
}
