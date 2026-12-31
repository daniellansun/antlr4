/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * Zero-allocation iterative cursor traversing a {@link GreenCst} while
 * computing exact absolute code-point and raw-token offsets on the fly
 * ({@code NG10}).
 *
 * <p>Transparently traverses {@link GreenSlab#KIND_SLICE_REF} stubs and
 * supports {@code O(depth * avg_arity)} offset lookup via
 * {@link #findNodeAtCharOffset(int)} with zero heap allocations.</p>
 *
 * @since 4.13.2.25
 */
public final class RedCursor {
	private static final int INITIAL_DEPTH = 32;

	@NotNull private final GreenCst cst;
	// Active resolved node frame stack (each frame stores the parent-slab slot for sibling stepping
	// as well as the resolved (slab, nodeIdx) when crossing a KIND_SLICE_REF).
	private GreenSlab[] hostSlabs;
	private int[] hostIdxs;
	private int[] hostEnds;
	private GreenSlab[] resolvedSlabs;
	private int[] resolvedIdxs;
	private int[] absCharStarts;
	private int[] absTokStarts;
	private int top;

	/**
	 * Creates a cursor positioned at the root of {@code cst}.
	 *
	 * @param cst target green CST
	 * @throws NullPointerException if {@code cst} is {@code null}
	 */
	public RedCursor(@NotNull GreenCst cst) {
		this.cst = Objects.requireNonNull(cst, "cst");
		this.hostSlabs = new GreenSlab[INITIAL_DEPTH];
		this.hostIdxs = new int[INITIAL_DEPTH];
		this.hostEnds = new int[INITIAL_DEPTH];
		this.resolvedSlabs = new GreenSlab[INITIAL_DEPTH];
		this.resolvedIdxs = new int[INITIAL_DEPTH];
		this.absCharStarts = new int[INITIAL_DEPTH];
		this.absTokStarts = new int[INITIAL_DEPTH];
		reset();
	}

	/**
	 * Resets this cursor to the root of {@link #getCst()}.
	 */
	public void reset() {
		int root = cst.getRootIndex();
		GreenSlab slab = cst.getRootSlab();
		if (root == GreenSlab.NONE || slab.getNodeCount() == 0) {
			top = -1;
			return;
		}
		top = 0;
		setFrame(0, slab, root, root + slab.getSubtreeCount(root), 0, 0);
	}

	/**
	 * Returns {@code true} if the cursor currently points to a valid node.
	 *
	 * @return {@code true} when positioned on a node
	 */
	public boolean isValid() {
		return top >= 0;
	}

	/**
	 * Returns the owning {@link GreenCst}.
	 *
	 * @return owning green CST
	 */
	@NotNull
	public GreenCst getCst() {
		return cst;
	}

	/**
	 * Returns the resolved {@link GreenSlab} holding the current node.
	 *
	 * @return resolved green slab
	 */
	@NotNull
	public GreenSlab getSlab() {
		return resolvedSlabs[top];
	}

	/**
	 * Returns the resolved node index inside {@link #getSlab()}.
	 *
	 * @return resolved pre-order node index
	 */
	public int getNodeIndex() {
		return resolvedIdxs[top];
	}

	/**
	 * Returns the inclusive absolute code-point start offset of the current node.
	 *
	 * @return inclusive code-point start offset
	 */
	public int getAbsCharStart() {
		return absCharStarts[top];
	}

	/**
	 * Returns the exclusive absolute code-point end offset of the current node.
	 *
	 * @return exclusive code-point end offset
	 */
	public int getAbsCharEnd() {
		return absCharStarts[top] + resolvedSlabs[top].getCharWidth(resolvedIdxs[top]);
	}

	/**
	 * Returns the inclusive absolute raw-token start index of the current node.
	 *
	 * @return inclusive raw-token start index
	 */
	public int getAbsTokStart() {
		return absTokStarts[top];
	}

	/**
	 * Returns the relative code-point width of the current node.
	 *
	 * @return code-point width
	 */
	public int getCharWidth() {
		return resolvedSlabs[top].getCharWidth(resolvedIdxs[top]);
	}

	/**
	 * Returns the relative raw-token width of the current node.
	 *
	 * @return raw-token width
	 */
	public int getTokenWidth() {
		return resolvedSlabs[top].getTokenWidth(resolvedIdxs[top]);
	}

	/**
	 * Returns the 3-bit node kind of the current node.
	 *
	 * @return {@link GreenSlab} kind constant
	 */
	public int getKind() {
		return resolvedSlabs[top].getKind(resolvedIdxs[top]);
	}

	/**
	 * Returns the rule index of the current node, or {@link GreenSlab#NONE}.
	 *
	 * @return rule index or {@link GreenSlab#NONE}
	 */
	public int getRuleIndex() {
		return resolvedSlabs[top].getRuleIndex(resolvedIdxs[top]);
	}

	/**
	 * Returns the outer alternative number of the current rule node.
	 *
	 * @return outer alternative number
	 */
	public int getAltNumber() {
		return resolvedSlabs[top].getAltNumber(resolvedIdxs[top]);
	}

	/**
	 * Returns the token type of the current leaf node, or {@link Token#INVALID_TYPE}.
	 *
	 * @return token type
	 */
	public int getTokenType() {
		return resolvedSlabs[top].getTokenType(resolvedIdxs[top]);
	}

	/**
	 * Returns the current tree depth ({@code 0} at root).
	 *
	 * @return cursor depth
	 */
	public int getDepth() {
		return top;
	}

	/**
	 * Returns the full text slice (including attached trivia) of the current node.
	 *
	 * @return full text slice
	 */
	@NotNull
	public String getFullText() {
		return cst.getText(absCharStarts[top], getCharWidth());
	}

	/**
	 * Returns the syntax text slice (excluding trivia for leaf tokens) of the current node.
	 *
	 * @return syntax text slice
	 */
	@NotNull
	public String getSyntaxText() {
		GreenSlab slab = resolvedSlabs[top];
		int idx = resolvedIdxs[top];
		int kind = slab.getKind(idx);
		if (kind == GreenSlab.KIND_SYNTHETIC) {
			Token t = slab.getSyntheticToken(idx);
			return t != null && t.getText() != null ? t.getText() : "";
		}
		if (kind == GreenSlab.KIND_TOKEN || kind == GreenSlab.KIND_ERROR) {
			int lead = slab.getLeadingTriviaCharWidth(idx);
			int trail = slab.getTrailingTriviaCharWidth(idx);
			int w = slab.getCharWidth(idx) - lead - trail;
			return w > 0 ? cst.getText(absCharStarts[top] + lead, w) : "";
		}
		return getFullText();
	}

	/**
	 * Lazily resolves the 1-based source line of the current node in
	 * {@code O(log L)} against the cached document {@code LineIndex}.
	 *
	 * @return 1-based source line
	 */
	public int getLine() {
		return (int) (cst.resolveLineAndCharPos(absCharStarts[top]) >>> 32);
	}

	/**
	 * Lazily resolves the 0-based column of the current node in
	 * {@code O(log L)} against the cached document {@code LineIndex}.
	 *
	 * @return 0-based character column
	 */
	public int getCharPositionInLine() {
		return (int) cst.resolveLineAndCharPos(absCharStarts[top]);
	}

	/**
	 * Moves this cursor to the first child of the current node in {@code O(1)}.
	 *
	 * @return {@code true} if moved to a child, {@code false} if leaf/empty
	 */
	public boolean moveToFirstChild() {
		if (top < 0) {
			return false;
		}
		GreenSlab slab = resolvedSlabs[top];
		int idx = resolvedIdxs[top];
		if (slab.getKind(idx) != GreenSlab.KIND_RULE) {
			return false;
		}
		int sub = slab.getSubtreeCount(idx);
		if (sub <= 1) {
			return false;
		}
		int nextDepth = top + 1;
		if (nextDepth == hostSlabs.length) {
			grow(nextDepth << 1);
		}
		setFrame(nextDepth, slab, idx + 1, idx + sub, absCharStarts[top], absTokStarts[top]);
		top = nextDepth;
		return true;
	}

	/**
	 * Moves this cursor to the next sibling of the current node in {@code O(1)},
	 * advancing absolute character and token offsets by the current node's widths.
	 *
	 * @return {@code true} if moved to a next sibling, {@code false} at last sibling
	 */
	public boolean moveToNextSibling() {
		if (top <= 0) {
			return false;
		}
		GreenSlab hSlab = hostSlabs[top];
		int hIdx = hostIdxs[top];
		int nextIdx = hIdx + hSlab.getSubtreeCount(hIdx);
		if (nextIdx >= hostEnds[top]) {
			return false;
		}
		int nextChar = absCharStarts[top] + resolvedSlabs[top].getCharWidth(resolvedIdxs[top]);
		int nextTok = absTokStarts[top] + resolvedSlabs[top].getTokenWidth(resolvedIdxs[top]);
		setFrame(top, hSlab, nextIdx, hostEnds[top], nextChar, nextTok);
		return true;
	}

	/**
	 * Moves this cursor to the parent of the current node in {@code O(1)}.
	 *
	 * @return {@code true} if moved to parent, {@code false} at root
	 */
	public boolean moveToParent() {
		if (top <= 0) {
			return false;
		}
		top--;
		return true;
	}

	/**
	 * Locates the deepest node spanning {@code targetCharOffset} in
	 * {@code O(depth * avg_arity)} with zero heap allocations.
	 *
	 * @param targetCharOffset 0-based code-point offset inside the document
	 * @return {@code true} if a covering node was found
	 */
	public boolean findNodeAtCharOffset(int targetCharOffset) {
		reset();
		if (top < 0 || targetCharOffset < 0) {
			return false;
		}
		int rootEnd = getAbsCharEnd();
		if (targetCharOffset > rootEnd || (rootEnd > 0 && targetCharOffset == rootEnd)) {
			return false;
		}
		while (moveToFirstChild()) {
			boolean matched = false;
			while (true) {
				int start = getAbsCharStart();
				int end = getAbsCharEnd();
				if (targetCharOffset >= start && (targetCharOffset < end || (start == end && targetCharOffset == start))) {
					matched = true;
					break;
				}
				if (!moveToNextSibling()) {
					break;
				}
			}
			if (!matched) {
				moveToParent();
				break;
			}
		}
		return true;
	}

	/**
	 * Materializes an ephemeral {@link RedNode} chain from root to the cursor's
	 * current position.
	 *
	 * @return materialized {@link RedNode}, or {@code null} if invalid
	 */
	@Nullable
	public RedNode materializeRedNode() {
		if (top < 0) {
			return null;
		}
		RedNode cur = null;
		for (int d = 0; d <= top; d++) {
			cur = new RedNode(cur, resolvedSlabs[d], cst, resolvedIdxs[d], absCharStarts[d]);
		}
		return cur;
	}

	private void setFrame(int depth, GreenSlab hSlab, int hIdx, int hEnd, int absChar, int absTok) {
		hostSlabs[depth] = hSlab;
		hostIdxs[depth] = hIdx;
		hostEnds[depth] = hEnd;
		absCharStarts[depth] = absChar;
		absTokStarts[depth] = absTok;
		if (hSlab.getKind(hIdx) == GreenSlab.KIND_SLICE_REF) {
			resolvedSlabs[depth] = hSlab.derefSlab(hIdx);
			resolvedIdxs[depth] = hSlab.derefTargetNode(hIdx);
		}
		else {
			resolvedSlabs[depth] = hSlab;
			resolvedIdxs[depth] = hIdx;
		}
	}

	private void grow(int newCap) {
		hostSlabs = Arrays.copyOf(hostSlabs, newCap);
		hostIdxs = Arrays.copyOf(hostIdxs, newCap);
		hostEnds = Arrays.copyOf(hostEnds, newCap);
		resolvedSlabs = Arrays.copyOf(resolvedSlabs, newCap);
		resolvedIdxs = Arrays.copyOf(resolvedIdxs, newCap);
		absCharStarts = Arrays.copyOf(absCharStarts, newCap);
		absTokStarts = Arrays.copyOf(absTokStarts, newCap);
	}
}
