/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Reusable flyweight view over a single node in a {@link FlatCst}.
 *
 * <p>Callers may allocate one {@link FlatNodeView} per traversal and repopulate
 * it in place via {@link FlatCst#readView(int, FlatNodeView)} or
 * {@link FlatCstCursor#readView(FlatNodeView)} with zero per-node allocation.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatNodeView {
	@Nullable
	private FlatCst cst;
	private int nodeIndex = FlatCst.NONE;
	private int kindAndPayload;
	private int parentIndex = FlatCst.NONE;
	private int firstChildIndex = FlatCst.NONE;
	private int nextSiblingIndex = FlatCst.NONE;

	/**
	 * Creates an unpopulated flyweight node view ready for reuse with
	 * {@link FlatCst#readView(int, FlatNodeView)}.
	 *
	 * @since 4.13.2.25
	 */
	public FlatNodeView() {
	}

	void populate(FlatCst cst,
				  int nodeIndex,
				  int kindAndPayload,
				  int parentIndex,
				  int firstChildIndex,
				  int nextSiblingIndex)
	{
		this.cst = cst;
		this.nodeIndex = nodeIndex;
		this.kindAndPayload = kindAndPayload;
		this.parentIndex = parentIndex;
		this.firstChildIndex = firstChildIndex;
		this.nextSiblingIndex = nextSiblingIndex;
	}

	/**
	 * Returns the owning {@link FlatCst}, or {@code null} if unpopulated.
	 *
	 * @return owning {@link FlatCst}, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public FlatCst getCst() {
		return cst;
	}

	/**
	 * Returns the viewed node index, or {@link FlatCst#NONE} if unpopulated.
	 *
	 * @return node index
	 * @since 4.13.2.25
	 */
	public int getNodeIndex() {
		return nodeIndex;
	}

	/**
	 * Returns the 2-bit node kind constant.
	 *
	 * @return kind constant ({@link FlatCst#KIND_RULE}..{@link FlatCst#KIND_SYNTHETIC})
	 * @since 4.13.2.25
	 */
	public int getKind() {
		return kindAndPayload >>> FlatCst.KIND_SHIFT;
	}

	/**
	 * Returns {@code true} if the viewed node is a rule node.
	 *
	 * @return {@code true} for {@link FlatCst#KIND_RULE}
	 * @since 4.13.2.25
	 */
	public boolean isRule() {
		return getKind() == FlatCst.KIND_RULE;
	}

	/**
	 * Returns {@code true} if the viewed node is a normal terminal leaf.
	 *
	 * @return {@code true} for {@link FlatCst#KIND_TERMINAL}
	 * @since 4.13.2.25
	 */
	public boolean isTerminal() {
		return getKind() == FlatCst.KIND_TERMINAL;
	}

	/**
	 * Returns {@code true} if the viewed node is an error or synthetic missing
	 * leaf.
	 *
	 * @return {@code true} for {@link FlatCst#KIND_ERROR} or {@link FlatCst#KIND_SYNTHETIC}
	 * @since 4.13.2.25
	 */
	public boolean isError() {
		int k = getKind();
		return k == FlatCst.KIND_ERROR || k == FlatCst.KIND_SYNTHETIC;
	}

	/**
	 * Returns {@code true} if the viewed node is a synthetic missing token leaf.
	 *
	 * @return {@code true} for {@link FlatCst#KIND_SYNTHETIC}
	 * @since 4.13.2.25
	 */
	public boolean isSynthetic() {
		return getKind() == FlatCst.KIND_SYNTHETIC;
	}

	/**
	 * Returns the grammar rule index, or {@link FlatCst#NONE} for leaf nodes.
	 *
	 * @return rule index, or {@link FlatCst#NONE}
	 * @since 4.13.2.25
	 */
	public int getRuleIndex() {
		return isRule() ? ((kindAndPayload & FlatCst.PAYLOAD_MASK) >>> FlatCst.RULE_INDEX_SHIFT) : FlatCst.NONE;
	}

	/**
	 * Returns the recorded outer alternative number for a rule node, or
	 * {@link ATN#INVALID_ALT_NUMBER} otherwise.
	 *
	 * @return alternative number ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getAltNumber() {
		return isRule() ? (kindAndPayload & FlatCst.ALT_NUM_MASK) : ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Returns the {@code TokenStream} index for terminal/error leaves, or
	 * {@link FlatCst#NONE} for rules and synthetic tokens.
	 *
	 * @return token index, or {@link FlatCst#NONE}
	 * @since 4.13.2.25
	 */
	public int getTokenIndex() {
		int k = getKind();
		return (k == FlatCst.KIND_TERMINAL || k == FlatCst.KIND_ERROR)
			? (kindAndPayload & FlatCst.PAYLOAD_MASK)
			: FlatCst.NONE;
	}

	/**
	 * Returns the parent node index, or {@link FlatCst#NONE} for the root.
	 *
	 * @return parent node index
	 * @since 4.13.2.25
	 */
	public int getParentIndex() {
		return parentIndex;
	}

	/**
	 * Returns the first child node index, or {@link FlatCst#NONE} if leaf/empty.
	 *
	 * @return first child node index
	 * @since 4.13.2.25
	 */
	public int getFirstChildIndex() {
		return firstChildIndex;
	}

	/**
	 * Returns the next sibling node index, or {@link FlatCst#NONE} if last child.
	 *
	 * @return next sibling node index
	 * @since 4.13.2.25
	 */
	public int getNextSiblingIndex() {
		return nextSiblingIndex;
	}

	/**
	 * Returns the leaf {@link Token}, or {@code null} for rule nodes or when
	 * unpopulated.
	 *
	 * @return leaf token, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public Token getToken() {
		return (cst != null && nodeIndex != FlatCst.NONE) ? cst.getToken(nodeIndex) : null;
	}

	/**
	 * Returns the leaf token type without materializing a {@code CommonToken}
	 * when possible, or {@link Token#INVALID_TYPE} for rule nodes or when
	 * unpopulated.
	 *
	 * @return token type, or {@link Token#INVALID_TYPE}
	 * @since 4.13.2.25
	 */
	public int getTokenType() {
		return (cst != null && nodeIndex != FlatCst.NONE) ? cst.getTokenType(nodeIndex) : Token.INVALID_TYPE;
	}

	/**
	 * Returns the text of the viewed node, or {@code null} when unpopulated.
	 *
	 * @return node text
	 * @since 4.13.2.25
	 */
	@Nullable
	public String getText() {
		return (cst != null && nodeIndex != FlatCst.NONE) ? cst.getText(nodeIndex) : null;
	}
}
