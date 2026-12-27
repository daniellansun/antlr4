/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

/** An immutable inclusive interval a..b */
public class Interval {
	/**
	 * Largest inclusive endpoint stored in the shared {@code n..n} cache.
	 */
	public static final int INTERVAL_POOL_MAX_VALUE = 1000;

	/**
	 * Interval {@code -1..-2}, used when a source interval is not known.
	 */
	public static final Interval INVALID = new Interval(-1,-2);

	/**
	 * Shared {@code n..n} instances for {@code 0..INTERVAL_POOL_MAX_VALUE}.
	 * Filled during class initialization (JLS 12.4.2) so {@link #of} never
	 * publishes a slot under a data race. Upstream #4902 deleted this table
	 * because the previous lazy fill was not thread-safe and could hand
	 * {@link org.antlr.v4.runtime.CommonToken#getText()} a wrong range; eager
	 * init keeps the allocation win without that race.
	 */
	private static final Interval[] cache = new Interval[INTERVAL_POOL_MAX_VALUE + 1];

	static {
		for (int i = 0; i < cache.length; i++) {
			cache[i] = new Interval(i, i);
		}
	}

	/** The start of the interval. */
	public final int a;
	/** The end of the interval (inclusive). */
	public final int b;

	/**
	 * Creates the inclusive interval {@code a..b}.
	 *
	 * @param a start index
	 * @param b end index, inclusive
	 */
	public Interval(int a, int b) { this.a=a; this.b=b; }

	/**
	 * Returns a shared instance when {@code a == b} and
	 * {@code 0 <= a <= INTERVAL_POOL_MAX_VALUE}; otherwise a new interval.
	 * Callers must treat the result as immutable.
	 *
	 * @param a start index
	 * @param b end index, inclusive
	 * @return a shared or new interval covering {@code a..b}
	 */
	public static Interval of(int a, int b) {
		if (a == b && a >= 0 && a <= INTERVAL_POOL_MAX_VALUE) {
			return cache[a];
		}
		return new Interval(a, b);
	}

	/** return number of elements between a and b inclusively. x..x is length 1.
	 *  if b &lt; a, then length is 0.  9..10 has length 2.
	 *
	 * @return the inclusive length
	 */
	public int length() {
		if ( b<a ) return 0;
		return b-a+1;
	}

	/**
	 * Returns {@code true} when {@code o} is an interval with the same endpoints.
	 *
	 * @param o object to compare
	 * @return {@code true} when both endpoints are equal
	 */
	@Override
	public boolean equals(Object o) {
		if (o == this) {
			return true;
		}
		else if (!(o instanceof Interval)) {
			return false;
		}

		Interval other = (Interval)o;
		return this.a==other.a && this.b==other.b;
	}

	/**
	 * Returns a hash of {@link #a} and {@link #b}.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = 23;
		hash = hash * 31 + a;
		hash = hash * 31 + b;
		return hash;
	}

	/**
	 * Does this start completely before other? Disjoint.
	 *
	 * @param other interval to compare
	 * @return {@code true} when this interval ends before {@code other} starts
	 */
	public boolean startsBeforeDisjoint(Interval other) {
		return this.a<other.a && this.b<other.a;
	}

	/**
	 * Does this start at or before other? Nondisjoint.
	 *
	 * @param other interval to compare
	 * @return {@code true} when this interval starts at or before {@code other} and overlaps it
	 */
	public boolean startsBeforeNonDisjoint(Interval other) {
		return this.a<=other.a && this.b>=other.a;
	}

	/**
	 * Does this.a start after other.a? May or may not be disjoint.
	 *
	 * @param other interval to compare
	 * @return {@code true} when this interval starts after {@code other} starts
	 */
	public boolean startsAfter(Interval other) { return this.a>other.a; }

	/**
	 * Does this start completely after other? Disjoint.
	 *
	 * @param other interval to compare
	 * @return {@code true} when this interval starts after {@code other} ends
	 */
	public boolean startsAfterDisjoint(Interval other) {
		return this.a>other.b;
	}

	/**
	 * Does this start after other? NonDisjoint.
	 *
	 * @param other interval to compare
	 * @return {@code true} when this interval starts inside {@code other}
	 */
	public boolean startsAfterNonDisjoint(Interval other) {
		return this.a>other.a && this.a<=other.b; // this.b>=other.b implied
	}

	/**
	 * Are both ranges disjoint? I.e., no overlap?
	 *
	 * @param other interval to compare
	 * @return {@code true} when the intervals do not overlap
	 */
	public boolean disjoint(Interval other) {
		return startsBeforeDisjoint(other) || startsAfterDisjoint(other);
	}

	/**
	 * Are two intervals adjacent such as 0..41 and 42..42?
	 *
	 * @param other interval to compare
	 * @return {@code true} when the intervals touch without overlapping
	 */
	public boolean adjacent(Interval other) {
		return this.a == other.b+1 || this.b == other.a-1;
	}

	/**
	 * Returns {@code true} when {@code other} lies entirely inside this interval.
	 *
	 * @param other interval to test
	 * @return {@code true} when {@code other} is contained in this interval
	 */
	public boolean properlyContains(Interval other) {
		return other.a >= this.a && other.b <= this.b;
	}

	/**
	 * Return the interval computed from combining this and other.
	 *
	 * @param other interval to combine
	 * @return the interval from the lesser start to the greater end
	 */
	public Interval union(Interval other) {
		return Interval.of(Math.min(a, other.a), Math.max(b, other.b));
	}

	/**
	 * Return the interval in common between this and {@code other}.
	 *
	 * @param other interval to intersect
	 * @return the overlapping interval
	 */
	public Interval intersection(Interval other) {
		return Interval.of(Math.max(a, other.a), Math.min(b, other.b));
	}

	/** Return the interval with elements from {@code this} not in {@code other};
	 *  {@code other} must not be totally enclosed (properly contained)
	 *  within {@code this}, which would result in two disjoint intervals
	 *  instead of the single one returned by this method.
	 *
	 * @param other interval to subtract
	 * @return the single remaining interval, or {@code null} when neither overlap case applies
	 */
	public Interval differenceNotProperlyContained(Interval other) {
		Interval diff = null;
		// other.a to left of this.a (or same)
		if ( other.startsBeforeNonDisjoint(this) ) {
			diff = Interval.of(Math.max(this.a, other.b + 1),
							   this.b);
		}

		// other.a to right of this.a
		else if ( other.startsAfterNonDisjoint(this) ) {
			diff = Interval.of(this.a, other.a - 1);
		}
		return diff;
	}

	/**
	 * Returns {@code a..b}.
	 *
	 * @return the endpoint text
	 */
	@Override
	public String toString() {
		return a+".."+b;
	}
}
