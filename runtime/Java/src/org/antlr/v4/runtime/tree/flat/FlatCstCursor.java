/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Objects;

/**
 * Zero-allocation mutable traversal cursor over an immutable {@link FlatCst}.
 *
 * <p>Multiple threads may read the same published {@link FlatCst} concurrently
 * without synchronization by allocating independent cursors via
 * {@link FlatCst#newCursor()}.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCstCursor {
	@NotNull
	private final FlatCst cst;
	private int nodeIndex;

	FlatCstCursor(@NotNull FlatCst cst, int nodeIndex) {
		this.cst = Objects.requireNonNull(cst, "cst");
		validatePosition(cst, nodeIndex);
		this.nodeIndex = nodeIndex;
	}

	private static void validatePosition(@NotNull FlatCst cst, int index) {
		if (index != FlatCst.NONE && (index < 0 || index >= cst.kindAndPayload.length)) {
			throw new IndexOutOfBoundsException("nodeIndex out of range: " + index);
		}
	}

	/**
	 * Returns the underlying immutable {@link FlatCst}.
	 * @return backing tree
	 * @since 4.13.2.25
	 */
	@NotNull
	public FlatCst getCst() { return cst; }

	/**
	 * Returns the current node index, or {@link FlatCst#NONE}.
	 * @return current node index
	 * @since 4.13.2.25
	 */
	public int getNodeIndex() { return nodeIndex; }

	/**
	 * Resets this cursor to {@link FlatCst#getRootIndex()}.
	 * @since 4.13.2.25
	 */
	public void reset() { this.nodeIndex = cst.rootIndex; }

	/**
	 * Repositions this cursor directly to {@code nodeIndex}.
	 * @param nodeIndex target node index ({@link FlatCst#NONE} or valid index)
	 * @since 4.13.2.25
	 */
	public void reset(int nodeIndex) {
		validatePosition(cst, nodeIndex);
		this.nodeIndex = nodeIndex;
	}

	/**
	 * Moves to the first child of the current node if present.
	 * @return {@code true} if moved; {@code false} (unchanged) otherwise
	 * @since 4.13.2.25
	 */
	public boolean moveToFirstChild() {
		int cur = nodeIndex;
		if (cur == FlatCst.NONE) {
			return false;
		}
		int child = cst.firstChild[cur];
		if (child == FlatCst.NONE) {
			return false;
		}
		nodeIndex = child;
		return true;
	}

	/**
	 * Moves to the next sibling of the current node if present.
	 * @return {@code true} if moved; {@code false} (unchanged) otherwise
	 * @since 4.13.2.25
	 */
	public boolean moveToNextSibling() {
		int cur = nodeIndex;
		if (cur == FlatCst.NONE) {
			return false;
		}
		int sib = cst.nextSibling[cur];
		if (sib == FlatCst.NONE) {
			return false;
		}
		nodeIndex = sib;
		return true;
	}

	/**
	 * Moves to the parent of the current node if present.
	 * @return {@code true} if moved; {@code false} (unchanged) otherwise
	 * @since 4.13.2.25
	 */
	public boolean moveToParent() {
		int cur = nodeIndex;
		if (cur == FlatCst.NONE) {
			return false;
		}
		int parent = cst.parentIdx[cur];
		if (parent == FlatCst.NONE) {
			return false;
		}
		nodeIndex = parent;
		return true;
	}

	/**
	 * Returns the 2-bit kind of the current node.
	 * @return node kind constant
	 * @since 4.13.2.25
	 */
	public int getKind() { return cst.getKind(nodeIndex); }

	/**
	 * Returns {@code true} if the current node is a rule node.
	 * @return {@code true} for {@link FlatCst#KIND_RULE}
	 * @since 4.13.2.25
	 */
	public boolean isRule() { return cst.isRule(nodeIndex); }

	/**
	 * Returns {@code true} if the current node is a normal terminal leaf.
	 * @return {@code true} for {@link FlatCst#KIND_TERMINAL}
	 * @since 4.13.2.25
	 */
	public boolean isTerminal() { return cst.isTerminal(nodeIndex); }

	/**
	 * Returns {@code true} if the current node is an error or synthetic leaf.
	 * @return {@code true} for error/synthetic leaves
	 * @since 4.13.2.25
	 */
	public boolean isError() { return cst.isError(nodeIndex); }

	/**
	 * Returns {@code true} if the current node is a synthetic missing leaf.
	 * @return {@code true} for {@link FlatCst#KIND_SYNTHETIC}
	 * @since 4.13.2.25
	 */
	public boolean isSynthetic() { return cst.isSynthetic(nodeIndex); }

	/**
	 * Returns the rule index of the current node, or {@link FlatCst#NONE}.
	 * @return rule index
	 * @since 4.13.2.25
	 */
	public int getRuleIndex() { return cst.getRuleIndex(nodeIndex); }

	/**
	 * Returns the outer alternative number of the current node.
	 * @return alternative number ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getAltNumber() { return cst.getAltNumber(nodeIndex); }

	/**
	 * Returns the token stream index of the current node, or {@link FlatCst#NONE}.
	 * @return token index
	 * @since 4.13.2.25
	 */
	public int getTokenIndex() { return cst.getTokenIndex(nodeIndex); }

	/**
	 * Returns the leaf token type without materializing a {@code CommonToken}.
	 * @return token type
	 * @since 4.13.2.25
	 */
	public int getTokenType() { return cst.getTokenType(nodeIndex); }

	/**
	 * Returns the leaf {@link Token}, or {@code null}.
	 * @return leaf token
	 * @since 4.13.2.25
	 */
	@Nullable
	public Token getToken() { return cst.getToken(nodeIndex); }

	/**
	 * Returns the text of the current node.
	 * @return node text
	 * @since 4.13.2.25
	 */
	@Nullable
	public String getText() { return cst.getText(nodeIndex); }

	/**
	 * Counts direct children of the current node.
	 * @return child count
	 * @since 4.13.2.25
	 */
	public int getChildCount() { return cst.getChildCount(nodeIndex); }

	/**
	 * Populates {@code out} with the current node's fields (zero allocation).
	 * @param out reusable flyweight view
	 * @since 4.13.2.25
	 */
	public void readView(@NotNull FlatNodeView out) { cst.readView(nodeIndex, out); }
}
