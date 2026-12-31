/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Validated, strictly ordered, non-overlapping batch of {@link TextEdit}s
 * providing {@code O(log E)} bidirectional code-point coordinate mapping and
 * adversarial edit-storm bypass detection ({@code NG11}).
 *
 * @since 4.13.2.25
 */
public final class EditMap {
	/** Default cap above which incremental search bypasses directly to full re-lex/re-parse. */
	public static final int MAX_INCREMENTAL_EDITS = 1_024;

	private final int oldDocLength;
	private final int newDocLength;
	private final int dirtyCharCount;
	private final TextEdit[] edits;
	private final int[] newStarts;
	private final int[] newEnds;
	private final int[] cumDeltasAfter;

	private EditMap(int oldDocLength,
					int newDocLength,
					int dirtyCharCount,
					TextEdit[] edits,
					int[] newStarts,
					int[] newEnds,
					int[] cumDeltasAfter)
	{
		this.oldDocLength = oldDocLength;
		this.newDocLength = newDocLength;
		this.dirtyCharCount = dirtyCharCount;
		this.edits = edits;
		this.newStarts = newStarts;
		this.newEnds = newEnds;
		this.cumDeltasAfter = cumDeltasAfter;
	}

	/**
	 * Convenience factory for a single {@link TextEdit}.
	 *
	 * @param oldDocCodePointLength code-point length of the old document
	 * @param edit single edit to apply
	 * @return validated {@link EditMap}
	 * @throws NullPointerException if {@code edit} is {@code null}
	 */
	@NotNull
	public static EditMap single(int oldDocCodePointLength, @NotNull TextEdit edit) {
		Objects.requireNonNull(edit, "edit");
		return build(oldDocCodePointLength, Collections.singletonList(edit));
	}

	/**
	 * Validates and builds an {@link EditMap} over {@code edits}.
	 *
	 * <p>Strictly rejects negative or out-of-bounds spans, unsorted or
	 * overlapping edits, duplicate zero-width insertions at identical offsets,
	 * and {@code int} document-length overflow.</p>
	 *
	 * @param oldDocCodePointLength code-point length of the old document ({@code >= 0})
	 * @param edits strictly ascending non-overlapping edits
	 * @return validated immutable {@link EditMap}
	 * @throws NullPointerException if {@code edits} or any element is {@code null}
	 * @throws IllegalArgumentException if coordinates are out of range, unsorted, overlapping, or overflow {@code int}
	 */
	@NotNull
	public static EditMap build(int oldDocCodePointLength, @NotNull List<TextEdit> edits) {
		if (oldDocCodePointLength < 0) {
			throw new IllegalArgumentException("oldDocCodePointLength must be >= 0: " + oldDocCodePointLength);
		}
		Objects.requireNonNull(edits, "edits");
		int n = edits.size();
		TextEdit[] arr = new TextEdit[n];
		int[] nStarts = new int[n];
		int[] nEnds = new int[n];
		int[] deltas = new int[n];
		long cumDelta = 0L;
		long dirty = 0L;

		for (int i = 0; i < n; i++) {
			TextEdit e = Objects.requireNonNull(edits.get(i), "edits[" + i + "]");
			if (e.getOldEnd() > oldDocCodePointLength) {
				throw new IllegalArgumentException(
					"Edit " + e + " exceeds oldDocCodePointLength=" + oldDocCodePointLength);
			}
			if (i > 0) {
				TextEdit prev = arr[i - 1];
				if (e.getOldStart() < prev.getOldEnd()) {
					throw new IllegalArgumentException("Overlapping or unsorted edits: " + prev + " and " + e);
				}
				if (e.getOldStart() == prev.getOldStart() && e.getOldEnd() == prev.getOldEnd()) {
					throw new IllegalArgumentException("Duplicate zero-width insertion at offset " + e.getOldStart());
				}
			}
			long ns = e.getOldStart() + cumDelta;
			long ne = ns + e.getNewCodePointLength();
			cumDelta += (long) e.getNewCodePointLength() - (long) (e.getOldEnd() - e.getOldStart());
			if (ns < 0L || ne > Integer.MAX_VALUE) {
				throw new IllegalArgumentException("Resulting document length overflows int");
			}
			arr[i] = e;
			nStarts[i] = (int) ns;
			nEnds[i] = (int) ne;
			deltas[i] = (int) cumDelta;
			dirty += Math.max(e.getOldEnd() - e.getOldStart(), e.getNewCodePointLength());
		}

		long totalNew = (long) oldDocCodePointLength + cumDelta;
		if (totalNew < 0L || totalNew > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Resulting document length out of range: " + totalNew);
		}
		int cappedDirty = (int) Math.min(Integer.MAX_VALUE, dirty);
		return new EditMap(oldDocCodePointLength, (int) totalNew, cappedDirty, arr, nStarts, nEnds, deltas);
	}

	/**
	 * Returns the old document code-point length.
	 *
	 * @return old document code-point length
	 */
	public int getOldDocLength() {
		return oldDocLength;
	}

	/**
	 * Returns the new document code-point length.
	 *
	 * @return new document code-point length
	 */
	public int getNewDocLength() {
		return newDocLength;
	}

	/**
	 * Returns the total code-point delta across all edits.
	 *
	 * @return signed code-point length delta
	 */
	public int getTotalDelta() {
		return newDocLength - oldDocLength;
	}

	/**
	 * Returns the number of edits in this batch.
	 *
	 * @return edit count
	 */
	public int getEditCount() {
		return edits.length;
	}

	/**
	 * Returns the {@code index}-th edit.
	 *
	 * @param index 0-based edit index
	 * @return edit at {@code index}
	 */
	@NotNull
	public TextEdit getEdit(int index) {
		return edits[index];
	}

	/**
	 * Returns the inclusive new-document start code-point offset of edit {@code index}.
	 *
	 * @param index 0-based edit index
	 * @return inclusive new-document start offset
	 */
	public int getNewStart(int index) {
		return newStarts[index];
	}

	/**
	 * Returns the exclusive new-document end code-point offset of edit {@code index}.
	 *
	 * @param index 0-based edit index
	 * @return exclusive new-document end offset
	 */
	public int getNewEnd(int index) {
		return newEnds[index];
	}

	/**
	 * Returns {@code true} when the edit batch is too large ({@code > 1,024}
	 * edits or {@code > 50%} dirty characters) and should bypass directly to
	 * full {@code O(n)} re-lex &amp; re-parse.
	 *
	 * @return {@code true} to bypass incremental reuse
	 */
	public boolean shouldBypassIncremental() {
		if (edits.length == 0) {
			return false;
		}
		if (edits.length > MAX_INCREMENTAL_EDITS) {
			return true;
		}
		return oldDocLength > 0 && (long) dirtyCharCount * 2L > (long) oldDocLength;
	}

	/**
	 * Maps a new-document code-point offset back to its corresponding old-document
	 * code-point offset, or {@code -1} if {@code newCpOffset} falls strictly inside
	 * a newly inserted edit span.
	 *
	 * @param newCpOffset code-point offset in {@code [0, newDocLength]}
	 * @return corresponding old-document offset, or {@code -1} if inside inserted text
	 */
	public int mapNewToOld(int newCpOffset) {
		if (newCpOffset < 0 || newCpOffset > newDocLength) {
			return -1;
		}
		int n = edits.length;
		if (n == 0) {
			return newCpOffset;
		}
		int lo = 0;
		int hi = n - 1;
		int lastBefore = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			if (newCpOffset < newStarts[mid]) {
				hi = mid - 1;
			}
			else if (newCpOffset < newEnds[mid]) {
				return -1;
			}
			else {
				lastBefore = mid;
				lo = mid + 1;
			}
		}
		if (lastBefore < 0) {
			return newCpOffset;
		}
		return newCpOffset - cumDeltasAfter[lastBefore];
	}

	/**
	 * Maps an old-document code-point offset to its corresponding new-document
	 * code-point offset, or {@code -1} if {@code oldCpOffset} falls strictly inside
	 * a replaced/deleted span.
	 *
	 * @param oldCpOffset code-point offset in {@code [0, oldDocLength]}
	 * @return corresponding new-document offset, or {@code -1} if deleted/replaced
	 */
	public int mapOldToNew(int oldCpOffset) {
		if (oldCpOffset < 0 || oldCpOffset > oldDocLength) {
			return -1;
		}
		int n = edits.length;
		if (n == 0) {
			return oldCpOffset;
		}
		int lo = 0;
		int hi = n - 1;
		int lastBefore = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			TextEdit e = edits[mid];
			if (oldCpOffset < e.getOldStart()) {
				hi = mid - 1;
			}
			else if (oldCpOffset < e.getOldEnd()) {
				return -1;
			}
			else {
				lastBefore = mid;
				lo = mid + 1;
			}
		}
		if (lastBefore < 0) {
			return oldCpOffset;
		}
		return oldCpOffset + cumDeltasAfter[lastBefore];
	}

	/**
	 * Returns {@code true} iff any edit intersects the closed old-document
	 * code-point interval {@code [oldStart, oldEndInclusive]}.
	 *
	 * @param oldStart inclusive start code-point index
	 * @param oldEndInclusive inclusive end code-point index
	 * @return {@code true} if dirty, or {@code false} if no edits or inverted range
	 */
	public boolean intersectsAnyEdit(int oldStart, int oldEndInclusive) {
		int n = edits.length;
		if (n == 0 || oldStart > oldEndInclusive) {
			return false;
		}
		int lo = 0;
		int hi = n - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			TextEdit e = edits[mid];
			if (e.getOldEnd() < oldStart) {
				lo = mid + 1;
			}
			else if (e.getOldStart() > oldEndInclusive) {
				hi = mid - 1;
			}
			else {
				return true;
			}
		}
		return false;
	}

	/**
	 * Applies this edit batch to {@code oldDocument}, properly respecting
	 * supplementary Unicode code points.
	 *
	 * @param oldDocument previous document text
	 * @return updated document text
	 * @throws NullPointerException if {@code oldDocument} is {@code null}
	 */
	@NotNull
	public String apply(@NotNull String oldDocument) {
		Objects.requireNonNull(oldDocument, "oldDocument");
		if (edits.length == 0) {
			return oldDocument;
		}
		long cap = (long) oldDocument.length() + Math.max(0L, (long) getTotalDelta()) + 16L;
		int initialCap = (int) Math.min(Integer.MAX_VALUE - 8, cap);
		StringBuilder sb = new StringBuilder(initialCap);
		int cpCursor = 0;
		int utf16Cursor = 0;
		for (int i = 0; i < edits.length; i++) {
			TextEdit e = edits[i];
			int utf16Start = oldDocument.offsetByCodePoints(utf16Cursor, e.getOldStart() - cpCursor);
			sb.append(oldDocument, utf16Cursor, utf16Start);
			sb.append(e.getNewText());
			utf16Cursor = oldDocument.offsetByCodePoints(utf16Start, e.getOldEnd() - e.getOldStart());
			cpCursor = e.getOldEnd();
		}
		sb.append(oldDocument, utf16Cursor, oldDocument.length());
		return sb.toString();
	}
}
