/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.ArrayList;
import java.util.List;

/**
 * Package-private multi-interval set algebra helpers extracted from
 * {@link IntervalSet} to keep {@code IntervalSet.java} well below 1,000 LOC
 * while providing zero-allocation {@link #intersects} / {@link #isSubsetOf},
 * linear-time coalescing {@link #addAll}, and index-0/binary-search
 * {@link #remove}.
 */
final class IntervalSetOps {

	private IntervalSetOps() {
	}

	/**
	 * Returns {@code true} iff {@code a} and {@code b} share at least one element,
	 * allocating zero heap objects.
	 */
	static boolean intersects(@Nullable IntervalSet a, @Nullable IntervalSet b) {
		if (a == null || b == null || a.isNil() || b.isNil()) {
			return false;
		}
		final long[] aBits = a.fastBits;
		final long[] bBits = b.fastBits;
		if (aBits != null && bBits != null) {
			final int n = Math.min(aBits.length, bBits.length);
			for (int i = 0; i < n; i++) {
				if ((aBits[i] & bBits[i]) != 0L) {
					return true;
				}
			}
			return false;
		}
		if (a.hasAsciiMask && b.hasAsciiMask
			&& (((a.asciiLo & b.asciiLo) | (a.asciiHi & b.asciiHi)) != 0L)) {
			return true;
		}
		if (a == b && (aBits != null || a.hasAsciiMask)) {
			return true;
		}
		return intersectsIntervals(a.intervals, b.intervals);
	}

	private static boolean intersectsIntervals(List<Interval> aList, List<Interval> bList) {
		final int aSize = aList.size();
		final int bSize = bList.size();
		int ia = 0;
		int ib = 0;
		while (ia < aSize && ib < bSize) {
			Interval ivA = aList.get(ia);
			if (ivA == null || ivA.a > ivA.b) {
				ia++;
				continue;
			}
			Interval ivB = bList.get(ib);
			if (ivB == null || ivB.a > ivB.b) {
				ib++;
				continue;
			}
			if (ivA.b < ivB.a) {
				if (aSize - ia > ((bSize - ib) << 2)) {
					ia = advanceGallop(aList, ia + 1, aSize, ivB.a);
				}
				else {
					ia++;
				}
			}
			else if (ivB.b < ivA.a) {
				if (bSize - ib > ((aSize - ia) << 2)) {
					ib = advanceGallop(bList, ib + 1, bSize, ivA.a);
				}
				else {
					ib++;
				}
			}
			else {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns {@code true} iff every element of {@code sub} is contained in
	 * {@code sup} ({@code sub ⊆ sup}), allocating zero heap objects.
	 */
	static boolean isSubsetOf(@Nullable IntervalSet sub, @Nullable IntervalSet sup) {
		if (sub == null || sub.isNil()) {
			return true;
		}
		if (sup == null || sup.isNil()) {
			return false;
		}
		if (sub == sup) {
			return true;
		}
		final long[] subBits = sub.fastBits;
		final long[] supBits = sup.fastBits;
		if (subBits != null && supBits != null) {
			if (subBits.length > supBits.length) {
				return false;
			}
			for (int i = 0; i < subBits.length; i++) {
				if ((subBits[i] & ~supBits[i]) != 0L) {
					return false;
				}
			}
			return true;
		}
		if (sub.hasAsciiMask && sup.hasAsciiMask
			&& (((sub.asciiLo & ~sup.asciiLo) | (sub.asciiHi & ~sup.asciiHi)) != 0L)) {
			return false;
		}
		return isSubsetOfIntervals(sub.intervals, sup.intervals);
	}

	private static boolean isSubsetOfIntervals(List<Interval> subList, List<Interval> supList) {
		final int aSize = subList.size();
		final int bSize = supList.size();
		int ia = 0;
		int ib = 0;
		while (ia < aSize) {
			Interval ivA = subList.get(ia);
			if (ivA == null || ivA.a > ivA.b) {
				ia++;
				continue;
			}
			int remA = ivA.a;
			final int aEnd = ivA.b;
			while (true) {
				if (ib >= bSize) {
					return false;
				}
				Interval ivB = supList.get(ib);
				if (ivB == null || ivB.a > ivB.b) {
					ib++;
					continue;
				}
				if (ivB.b < remA) {
					if (bSize - ib > ((aSize - ia) << 2)) {
						ib = advanceGallop(supList, ib + 1, bSize, remA);
					}
					else {
						ib++;
					}
					continue;
				}
				if (ivB.a > remA) {
					return false;
				}
				if (ivB.b >= aEnd) {
					ia++;
					break;
				}
				// ivB.b < aEnd <= Integer.MAX_VALUE, so ivB.b + 1 cannot overflow.
				remA = ivB.b + 1;
				ib++;
			}
		}
		return true;
	}

	/**
	 * Exponential galloping search returning the smallest index in
	 * {@code [start, size)} whose valid interval satisfies {@code iv.b >= target},
	 * or {@code size} if no such interval exists.
	 */
	static int advanceGallop(List<Interval> list, int start, int size, int target) {
		int prev = start;
		while (prev < size) {
			Interval iv = list.get(prev);
			if (iv == null || iv.a > iv.b) {
				prev++;
				continue;
			}
			if (iv.b >= target) {
				return prev;
			}
			break;
		}
		if (prev >= size) {
			return size;
		}
		int step = 1;
		int bound = prev + 1;
		while (bound < size) {
			Interval iv = list.get(bound);
			if (iv == null || iv.a > iv.b) {
				return linearAdvance(list, prev + 1, size, target);
			}
			if (iv.b >= target) {
				break;
			}
			prev = bound;
			if (step <= 0 || step > size - bound) {
				bound = size;
				break;
			}
			bound += step;
			step <<= 1;
		}
		int lo = prev + 1;
		int hi = Math.min(bound, size);
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			Interval iv = list.get(mid);
			if (iv == null || iv.a > iv.b) {
				return linearAdvance(list, lo, hi, target);
			}
			if (iv.b < target) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	private static int linearAdvance(List<Interval> list, int idx, int end, int target) {
		while (idx < end) {
			Interval iv = list.get(idx);
			if (iv != null && iv.a <= iv.b && iv.b >= target) {
				return idx;
			}
			idx++;
		}
		return end;
	}

	/**
	 * Adds all intervals from {@code other} into {@code target}, using zero-alloc
	 * fast paths for empty, single, tail-append, and small-N merges, and an
	 * O(N + M) sorted two-pointer coalescing merge for larger overlapping sets.
	 */
	static void addAll(@NotNull IntervalSet target, @NotNull IntervalSet other) {
		final List<Interval> otherIntervals = other.intervals;
		if (otherIntervals == null || otherIntervals.isEmpty()) {
			return;
		}
		if (target.isReadonly()) {
			throw new IllegalStateException("can't alter readonly IntervalSet");
		}
		if (other == target) {
			return;
		}
		final int otherSize = otherIntervals.size();
		if (target.getClass() != IntervalSet.class || otherSize == 1) {
			addAllOneByOne(target, otherIntervals, otherSize);
			return;
		}

		final List<Interval> myIntervals = target.intervals;
		final int mySize = myIntervals.size();
		if (mySize == 0) {
			if (!appendMonotonicInPlace(myIntervals, otherIntervals, otherSize)) {
				myIntervals.clear();
				addAllOneByOne(target, otherIntervals, otherSize);
			}
			return;
		}

		// Zero-allocation small-N fast path (avoids temporary ArrayList on tiny merges).
		if (otherSize <= 2 && mySize <= 8) {
			addAllOneByOne(target, otherIntervals, otherSize);
			return;
		}

		// Zero-allocation tail-append fast path when other starts at or after target's last interval.
		if (myIntervals != otherIntervals) {
			Interval lastMine = myIntervals.get(mySize - 1);
			Interval firstOther = otherIntervals.get(0);
			if (lastMine != null && lastMine.a <= lastMine.b
				&& firstOther != null && firstOther.a <= firstOther.b
				&& firstOther.a >= lastMine.a) {
				if (tryTailMergeInPlace(myIntervals, mySize, otherIntervals, otherSize)) {
					return;
				}
			}
		}

		// General O(N + M) sorted two-pointer coalescing merge (in-place when safe, spilling once if needed).
		mergeSortedCoalescing(target, myIntervals, mySize, otherIntervals, otherSize);
	}

	private static void addAllOneByOne(IntervalSet target, List<Interval> otherIntervals, int n) {
		for (int i = 0; i < n; i++) {
			target.add(otherIntervals.get(i));
		}
	}

	private static boolean appendMonotonicInPlace(List<Interval> dest, List<Interval> src, int n) {
		boolean hasCur = false;
		int curA = 0;
		int curB = 0;
		Interval curIv = null;
		int prevSrcA = Integer.MIN_VALUE;
		for (int i = 0; i < n; i++) {
			Interval iv = src.get(i);
			if (iv == null || iv.b < iv.a) {
				continue;
			}
			if (hasCur) {
				if (iv.a < prevSrcA) {
					return false;
				}
				prevSrcA = iv.a;
				if ((long) curB + 1L >= (long) iv.a) {
					if (iv.b > curB) {
						curB = iv.b;
						curIv = null;
					}
				}
				else {
					dest.add(curIv != null ? curIv : Interval.of(curA, curB));
					curA = iv.a;
					curB = iv.b;
					curIv = iv;
				}
			}
			else {
				hasCur = true;
				prevSrcA = iv.a;
				curA = iv.a;
				curB = iv.b;
				curIv = iv;
			}
		}
		if (hasCur) {
			dest.add(curIv != null ? curIv : Interval.of(curA, curB));
		}
		return true;
	}

	private static boolean tryTailMergeInPlace(List<Interval> myIntervals, int mySize,
											   List<Interval> otherIntervals, int otherSize) {
		// Verify otherIntervals is monotonically non-decreasing before mutating myIntervals.
		int prevA = Integer.MIN_VALUE;
		boolean hasPrev = false;
		for (int i = 0; i < otherSize; i++) {
			Interval iv = otherIntervals.get(i);
			if (iv == null || iv.b < iv.a) {
				continue;
			}
			if (hasPrev && iv.a < prevA) {
				return false;
			}
			prevA = iv.a;
			hasPrev = true;
		}
		if (!hasPrev) {
			return true;
		}
		int lastIdx = mySize - 1;
		Interval cur = myIntervals.get(lastIdx);
		int curA = cur.a;
		int curB = cur.b;
		boolean modifiedLast = false;
		for (int i = 0; i < otherSize; i++) {
			Interval iv = otherIntervals.get(i);
			if (iv == null || iv.b < iv.a) {
				continue;
			}
			if ((long) curB + 1L >= (long) iv.a) {
				if (iv.b > curB) {
					curB = iv.b;
					modifiedLast = true;
				}
			}
			else {
				if (modifiedLast) {
					myIntervals.set(lastIdx, Interval.of(curA, curB));
					modifiedLast = false;
				}
				myIntervals.add(iv);
				lastIdx++;
				curA = iv.a;
				curB = iv.b;
			}
		}
		if (modifiedLast) {
			myIntervals.set(lastIdx, Interval.of(curA, curB));
		}
		return true;
	}

	private static boolean isSortedValid(List<Interval> list, int n) {
		Interval first = list.get(0);
		if (first == null || first.a > first.b) {
			return false;
		}
		int prevA = first.a;
		for (int i = 1; i < n; i++) {
			Interval iv = list.get(i);
			if (iv == null || iv.a > iv.b || iv.a < prevA) {
				return false;
			}
			prevA = iv.a;
		}
		return true;
	}

	private static void mergeSortedCoalescing(IntervalSet target,
											  List<Interval> aList, int aSize,
											  List<Interval> bList, int bSize) {
		if (!isSortedValid(aList, aSize) || !isSortedValid(bList, bSize)) {
			addAllOneByOne(target, bList, bSize);
			return;
		}
		ArrayList<Interval> out = (aList.getClass() == ArrayList.class && aList != bList)
			? null
			: new ArrayList<>(Math.max(aSize, bSize));
		mergeTwoLists(target, aList, aSize, bList, bSize, out);
	}

	private static Interval materialize(@Nullable Interval curIv, int curA, int curB) {
		return curIv != null ? curIv : Interval.of(curA, curB);
	}

	@Nullable
	private static Interval getOrNull(List<Interval> list, int idx, int size) {
		return idx < size ? list.get(idx) : null;
	}

	private static void mergeTwoLists(IntervalSet target,
									  List<Interval> a, int aSize,
									  List<Interval> b, int bSize,
									  @Nullable ArrayList<Interval> out) {
		int ia = 0;
		int ib = 0;
		int w = 0;
		Interval ivA = a.get(0);
		Interval ivB = b.get(0);
		Interval curIv = ivA.a <= ivB.a ? ivA : ivB;
		if (curIv == ivA) {
			ivA = getOrNull(a, ++ia, aSize);
		}
		else {
			ivB = getOrNull(b, ++ib, bSize);
		}
		int curA = curIv.a;
		int curB = curIv.b;
		while (ivA != null || ivB != null) {
			final Interval next;
			if (ivB == null || (ivA != null && ivA.a <= ivB.a)) {
				next = ivA;
				ivA = getOrNull(a, ++ia, aSize);
			}
			else {
				next = ivB;
				ivB = getOrNull(b, ++ib, bSize);
			}
			if ((long) curB + 1L >= (long) next.a) {
				if (next.b > curB) {
					curB = next.b;
					curIv = null;
				}
			}
			else {
				Interval emit = materialize(curIv, curA, curB);
				if (out == null && w < ia) {
					a.set(w++, emit);
				}
				else {
					out = emitOverflow(a, bSize, ia == aSize, w++, out, emit);
				}
				curA = next.a;
				curB = next.b;
				curIv = next;
			}
		}
		finishMerge(target, a, aSize, out, w, materialize(curIv, curA, curB));
	}

	private static ArrayList<Interval> emitOverflow(List<Interval> a, int bSize,
													boolean aExhausted, int written,
													@Nullable ArrayList<Interval> out,
													Interval emit) {
		if (out != null) {
			out.add(emit);
			return out;
		}
		if (aExhausted) {
			a.add(emit);
			return null;
		}
		int cap = (int) Math.min((long) a.size() + (long) bSize, Integer.MAX_VALUE - 8L);
		ArrayList<Interval> spilled = new ArrayList<>(Math.max(cap, written + 4));
		for (int i = 0; i < written; i++) {
			spilled.add(a.get(i));
		}
		spilled.add(emit);
		return spilled;
	}

	private static void finishMerge(IntervalSet target, List<Interval> a, int aSize,
									@Nullable ArrayList<Interval> out, int w, Interval last) {
		if (out != null) {
			out.add(last);
			if (a.getClass() == ArrayList.class) {
				target.intervals = out;
			}
			else {
				a.clear();
				a.addAll(out);
			}
			return;
		}
		if (w < aSize) {
			a.set(w++, last);
			if (w < aSize) {
				a.subList(w, aSize).clear();
			}
		}
		else {
			a.add(last);
		}
	}

	/**
	 * Computes the set difference {@code left - right} in O(N + M).
	 */
	@NotNull
	static IntervalSet subtract(@Nullable IntervalSet left, @Nullable IntervalSet right) {
		if (left == null || left.isNil()) {
			return new IntervalSet();
		}
		if (right == null || right.isNil()) {
			return new IntervalSet(left);
		}

		final List<Interval> leftList = left.intervals;
		final List<Interval> rightList = right.intervals;
		final int leftSize = leftList.size();
		final int rightSize = rightList.size();
		final List<Interval> out = new ArrayList<>(leftSize);

		int li = 0;
		int ri = 0;
		int curA = leftList.get(0).a;
		int curB = leftList.get(0).b;
		boolean hasCur = true;

		while (hasCur && ri < rightSize) {
			Interval rightInterval = rightList.get(ri);
			if (rightInterval.b < curA) {
				ri++;
				continue;
			}
			if (rightInterval.a > curB) {
				out.add(Interval.of(curA, curB));
				li++;
				if (li < leftSize) {
					Interval nextLeft = leftList.get(li);
					curA = nextLeft.a;
					curB = nextLeft.b;
				}
				else {
					hasCur = false;
				}
				continue;
			}

			if (rightInterval.a > curA) {
				out.add(Interval.of(curA, rightInterval.a - 1));
			}
			if (rightInterval.b < curB) {
				curA = rightInterval.b + 1;
				ri++;
			}
			else {
				li++;
				if (li < leftSize) {
					Interval nextLeft = leftList.get(li);
					curA = nextLeft.a;
					curB = nextLeft.b;
				}
				else {
					hasCur = false;
				}
			}
		}

		if (hasCur) {
			out.add(Interval.of(curA, curB));
			for (int i = li + 1; i < leftSize; i++) {
				out.add(leftList.get(i));
			}
		}

		return new IntervalSet(out);
	}

	/**
	 * Computes the intersection {@code left ∩ right} in O(N + M).
	 */
	@NotNull
	static IntervalSet and(@NotNull IntervalSet left, @NotNull IntervalSet right) {
		List<Interval> myIntervals = left.intervals;
		List<Interval> theirIntervals = right.intervals;
		IntervalSet intersection = null;
		int mySize = myIntervals.size();
		int theirSize = theirIntervals.size();
		int i = 0;
		int j = 0;
		while (i < mySize && j < theirSize) {
			Interval mine = myIntervals.get(i);
			Interval theirs = theirIntervals.get(j);
			if (mine.startsBeforeDisjoint(theirs)) {
				i++;
			}
			else if (theirs.startsBeforeDisjoint(mine)) {
				j++;
			}
			else if (mine.properlyContains(theirs)) {
				if (intersection == null) {
					intersection = new IntervalSet();
				}
				intersection.add(mine.intersection(theirs));
				j++;
			}
			else if (theirs.properlyContains(mine)) {
				if (intersection == null) {
					intersection = new IntervalSet();
				}
				intersection.add(mine.intersection(theirs));
				i++;
			}
			else if (!mine.disjoint(theirs)) {
				if (intersection == null) {
					intersection = new IntervalSet();
				}
				intersection.add(mine.intersection(theirs));
				if (mine.startsAfterNonDisjoint(theirs)) {
					j++;
				}
				else if (theirs.startsAfterNonDisjoint(mine)) {
					i++;
				}
			}
		}
		if (intersection == null) {
			return new IntervalSet();
		}
		return intersection;
	}

	/**
	 * Removes {@code el} from sorted disjoint {@code ivals} with an O(1)
	 * index-0 fast path (covering {@code remove(Token.EPSILON)}) followed by
	 * O(log N) binary search.
	 */
	static void remove(@Nullable List<Interval> ivals, int el) {
		if (ivals == null) {
			return;
		}
		final int n = ivals.size();
		if (n == 0) {
			return;
		}
		Interval first = ivals.get(0);
		if (el <= first.b) {
			if (el >= first.a) {
				removeAt(ivals, 0, first, el);
			}
			return;
		}
		int lo = 1;
		int hi = n - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			Interval iv = ivals.get(mid);
			if (el < iv.a) {
				hi = mid - 1;
			}
			else if (el > iv.b) {
				lo = mid + 1;
			}
			else {
				removeAt(ivals, mid, iv, el);
				return;
			}
		}
	}

	private static void removeAt(List<Interval> ivals, int index, Interval interval, int el) {
		int a = interval.a;
		int b = interval.b;
		if (el == a && el == b) {
			ivals.remove(index);
		}
		else if (el == a) {
			ivals.set(index, Interval.of(a + 1, b));
		}
		else if (el == b) {
			ivals.set(index, Interval.of(a, b - 1));
		}
		else {
			ivals.set(index, Interval.of(a, el - 1));
			ivals.add(index + 1, Interval.of(el + 1, b));
		}
	}
}
