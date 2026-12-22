/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

/**
 * Package-private out-of-line tail allocation, growth, and mid-list insertion
 * operations extracted from {@link SmallChildList}.
 *
 * <p>Keeping {@link #addTailOrInsert} strictly above HotSpot C2's
 * {@code FreqInlineSize} ({@code > 325 B}, 5 GPRs) prevents C2 from inlining
 * tail-array allocation, {@link System#arraycopy}, and {@link OutOfMemoryError}
 * paths into {@link SmallChildList#addFast(Object)},
 * {@link ParserRuleContext#addAnyChild}, or
 * {@link ParserDiagnostics#attachConsumedToken}, eliminating JDK 8
 * {@code InlineSmallCode} ({@code 2,000 B}) rejections on tree-building hot
 * paths while keeping {@link SmallChildList} well below the 1,000-LOC
 * maintainability ceiling.</p>
 */
final class SmallChildListOps {
	private static final int MAX_TAIL_ARRAY_SIZE = SmallChildList.SIZE_MASK - 2;

	private SmallChildListOps() {
	}

	/**
	 * Handles non-inline appends ({@code index == s} with {@code s == 0},
	 * {@code s == 3}, or {@code s >= 4}) and mid-list insertions
	 * ({@code 0 <= index < s}) on {@code list}, preserving exact
	 * {@code new Object[]} + {@link System#arraycopy} growth without generic
	 * {@code Arrays.copyOf} type checks.
	 *
	 * @param list target {@link SmallChildList} to mutate
	 * @param e element (or raw {@link Token}) to append or insert
	 * @param sm cached {@code list.sizeAndMod} snapshot
	 * @param s cached list size ({@code sm & SmallChildList.SIZE_MASK})
	 * @param index insertion position in {@code [0, s]} ({@code index == s} for append)
	 */
	static void addTailOrInsert(SmallChildList list, Object e, int sm, int s, int index) {
		if (index == s) {
			if (s >= 4) {
				Object[] arr = (Object[]) list.thirdOrTail;
				int idx = s - 2;
				if (idx < arr.length) {
					arr[idx] = e;
					list.sizeAndMod = sm + SmallChildList.MOD_AND_SIZE_INC;
					return;
				}
				if (s >= SmallChildList.SIZE_MASK) {
					throw new OutOfMemoryError();
				}
				int minCap = idx + 1;
				int oldCap = arr.length;
				int newCap = oldCap < 16 ? (oldCap << 1) : (oldCap + (oldCap >> 1));
				if (newCap < minCap) {
					newCap = minCap;
				}
				if (newCap > MAX_TAIL_ARRAY_SIZE) {
					newCap = MAX_TAIL_ARRAY_SIZE;
				}
				Object[] grown = new Object[newCap];
				System.arraycopy(arr, 0, grown, 0, oldCap);
				grown[idx] = e;
				list.thirdOrTail = grown;
				list.sizeAndMod = sm + SmallChildList.MOD_AND_SIZE_INC;
				return;
			}
			if (s == 3) {
				Object[] arr = new Object[SmallChildList.INITIAL_TAIL_CAPACITY];
				arr[0] = list.thirdOrTail;
				arr[1] = e;
				list.thirdOrTail = arr;
				list.sizeAndMod = sm + SmallChildList.MOD_AND_SIZE_INC;
				return;
			}
			list.first = e;
			list.sizeAndMod = sm + SmallChildList.MOD_AND_SIZE_INC;
			return;
		}
		if (s >= SmallChildList.SIZE_MASK) {
			throw new OutOfMemoryError();
		}
		if (s == 1) {
			list.second = list.first;
			list.first = e;
		}
		else if (s == 2) {
			list.thirdOrTail = list.second;
			if (index == 0) {
				list.second = list.first;
				list.first = e;
			}
			else {
				list.second = e;
			}
		}
		else if (s == 3) {
			Object[] arr = new Object[SmallChildList.INITIAL_TAIL_CAPACITY];
			arr[1] = list.thirdOrTail;
			if (index == 0) {
				arr[0] = list.second;
				list.second = list.first;
				list.first = e;
			}
			else if (index == 1) {
				arr[0] = list.second;
				list.second = e;
			}
			else {
				arr[0] = e;
			}
			list.thirdOrTail = arr;
		}
		else {
			Object[] arr = (Object[]) list.thirdOrTail;
			int tailLen = s - 2;
			int minCap = s - 1;
			if (minCap > arr.length) {
				int oldCap = arr.length;
				int newCap = oldCap < 16 ? (oldCap << 1) : (oldCap + (oldCap >> 1));
				if (newCap < minCap) {
					newCap = minCap;
				}
				if (newCap > MAX_TAIL_ARRAY_SIZE) {
					newCap = MAX_TAIL_ARRAY_SIZE;
				}
				Object[] grown = new Object[newCap];
				System.arraycopy(arr, 0, grown, 0, oldCap);
				arr = grown;
				list.thirdOrTail = arr;
			}
			if (index == 0) {
				System.arraycopy(arr, 0, arr, 1, tailLen);
				arr[0] = list.second;
				list.second = list.first;
				list.first = e;
			}
			else if (index == 1) {
				System.arraycopy(arr, 0, arr, 1, tailLen);
				arr[0] = list.second;
				list.second = e;
			}
			else {
				int tIdx = index - 2;
				System.arraycopy(arr, tIdx, arr, tIdx + 1, tailLen - tIdx);
				arr[tIdx] = e;
			}
		}
		list.sizeAndMod = sm + SmallChildList.MOD_AND_SIZE_INC;
	}
}
