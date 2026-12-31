/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Ephemeral on-demand Red facade over a {@link GreenSlab} node providing
 * parent navigation, absolute code-point offsets, and lazy {@code O(log L)}
 * line/column lookup ({@code NG10}).
 *
 * <p><strong>Locked 7-mode JOL layout:</strong> strictly 3 reference fields
 * ({@link #parent}, {@link #slab}, {@link #cst}) + 2 {@code int} fields
 * ({@link #nodeIdx}, {@link #absCharStart}) = {@code 32 B} COOPS, {@code 48 B}
 * Non-COOPS, and {@code 32 B} CompactObjectHeaders across OpenJDK 8/17/25.</p>
 *
 * @since 4.13.2.25
 */
public final class RedNode {
	@Nullable private final RedNode parent;
	@NotNull private final GreenSlab slab;
	@NotNull private final GreenCst cst;
	private final int nodeIdx;
	private final int absCharStart;

	RedNode(@Nullable RedNode parent,
			@NotNull GreenSlab slab,
			@NotNull GreenCst cst,
			int nodeIdx,
			int absCharStart)
	{
		this.parent = parent;
		this.slab = slab;
		this.cst = cst;
		this.nodeIdx = nodeIdx;
		this.absCharStart = absCharStart;
	}

	/**
	 * Returns the parent {@link RedNode}, or {@code null} at the root.
	 *
	 * @return parent node, or {@code null}
	 */
	@Nullable
	public RedNode getParent() {
		return parent;
	}

	/**
	 * Returns the underlying {@link GreenSlab} holding this node.
	 *
	 * @return backing green slab
	 */
	@NotNull
	public GreenSlab getSlab() {
		return slab;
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
	 * Returns this node's index inside {@link #getSlab()}.
	 *
	 * @return pre-order node index inside the backing slab
	 */
	public int getNodeIndex() {
		return nodeIdx;
	}

	/**
	 * Returns this node's inclusive absolute code-point start offset (including leading trivia).
	 *
	 * @return 0-based inclusive code-point start offset
	 */
	public int getAbsCharStart() {
		return absCharStart;
	}

	/**
	 * Returns this node's exclusive absolute code-point end offset (including trailing trivia).
	 *
	 * @return 0-based exclusive code-point end offset
	 */
	public int getAbsCharEnd() {
		return absCharStart + slab.getCharWidth(nodeIdx);
	}

	/**
	 * Returns this node's relative code-point width (including attached trivia).
	 *
	 * @return code-point width
	 */
	public int getCharWidth() {
		return slab.getCharWidth(nodeIdx);
	}

	/**
	 * Returns this node's relative raw-token count (including attached trivia).
	 *
	 * @return raw-token width
	 */
	public int getTokenWidth() {
		return slab.getTokenWidth(nodeIdx);
	}

	/**
	 * Returns the 3-bit {@link GreenSlab} node kind.
	 *
	 * @return node kind constant
	 */
	public int getKind() {
		return slab.getKind(nodeIdx);
	}

	/**
	 * Returns {@code true} iff this node is a rule node.
	 *
	 * @return {@code true} for {@link GreenSlab#KIND_RULE}
	 */
	public boolean isRule() {
		return slab.getKind(nodeIdx) == GreenSlab.KIND_RULE;
	}

	/**
	 * Returns {@code true} iff this node is a normal token leaf.
	 *
	 * @return {@code true} for {@link GreenSlab#KIND_TOKEN}
	 */
	public boolean isToken() {
		return slab.getKind(nodeIdx) == GreenSlab.KIND_TOKEN;
	}

	/**
	 * Returns {@code true} iff this node is an error or synthetic leaf.
	 *
	 * @return {@code true} for {@link GreenSlab#KIND_ERROR} or {@link GreenSlab#KIND_SYNTHETIC}
	 */
	public boolean isError() {
		int k = slab.getKind(nodeIdx);
		return k == GreenSlab.KIND_ERROR || k == GreenSlab.KIND_SYNTHETIC;
	}

	/**
	 * Returns the rule index, or {@link GreenSlab#NONE} for non-rules.
	 *
	 * @return rule index or {@link GreenSlab#NONE}
	 */
	public int getRuleIndex() {
		return slab.getRuleIndex(nodeIdx);
	}

	/**
	 * Returns the outer alternative number for rule nodes.
	 *
	 * @return outer alternative number
	 */
	public int getAltNumber() {
		return slab.getAltNumber(nodeIdx);
	}

	/**
	 * Returns the token type for leaf nodes, or {@link Token#INVALID_TYPE}.
	 *
	 * @return token type
	 */
	public int getTokenType() {
		return slab.getTokenType(nodeIdx);
	}

	/**
	 * Returns the token channel for leaf nodes.
	 *
	 * @return token channel
	 */
	public int getChannel() {
		return slab.getChannel(nodeIdx);
	}

	/**
	 * Returns the full text slice (including attached leading/trailing trivia)
	 * directly from the current document's {@link org.antlr.v4.runtime.CharStream}.
	 *
	 * @return full text slice
	 */
	@NotNull
	public String getFullText() {
		return cst.getText(absCharStart, slab.getCharWidth(nodeIdx));
	}

	/**
	 * Returns the syntax text slice (excluding leading/trailing trivia for leaf
	 * tokens, or full rule text for rules).
	 *
	 * @return text slice
	 */
	@NotNull
	public String getText() {
		int kind = slab.getKind(nodeIdx);
		if (kind == GreenSlab.KIND_SYNTHETIC) {
			Token syn = slab.getSyntheticToken(nodeIdx);
			return syn != null && syn.getText() != null ? syn.getText() : "";
		}
		if (kind == GreenSlab.KIND_TOKEN || kind == GreenSlab.KIND_ERROR) {
			int lead = slab.getLeadingTriviaCharWidth(nodeIdx);
			int trail = slab.getTrailingTriviaCharWidth(nodeIdx);
			int w = slab.getCharWidth(nodeIdx) - lead - trail;
			return w > 0 ? cst.getText(absCharStart + lead, w) : "";
		}
		return getFullText();
	}

	/**
	 * Lazily resolves the 1-based source line of {@link #getAbsCharStart()}
	 * in {@code O(log L)} against the cached document {@code LineIndex}.
	 *
	 * @return 1-based line number
	 */
	public int getLine() {
		return (int) (cst.resolveLineAndCharPos(absCharStart) >>> 32);
	}

	/**
	 * Lazily resolves the 0-based character column of {@link #getAbsCharStart()}
	 * in {@code O(log L)} against the cached document {@code LineIndex}.
	 *
	 * @return 0-based column
	 */
	public int getCharPositionInLine() {
		return (int) cst.resolveLineAndCharPos(absCharStart);
	}

	/**
	 * Materializes the first direct child of this node, transparently
	 * dereferencing any 1-hop {@link GreenSlab#KIND_SLICE_REF} stub.
	 *
	 * @return first child {@link RedNode}, or {@code null} if leaf/empty
	 */
	@Nullable
	public RedNode getFirstChild() {
		if (slab.getKind(nodeIdx) != GreenSlab.KIND_RULE || slab.getSubtreeCount(nodeIdx) <= 1) {
			return null;
		}
		int cIdx = nodeIdx + 1;
		if (slab.getKind(cIdx) == GreenSlab.KIND_SLICE_REF) {
			return new RedNode(this, slab.derefSlab(cIdx), cst, slab.derefTargetNode(cIdx), absCharStart);
		}
		return new RedNode(this, slab, cst, cIdx, absCharStart);
	}

	/**
	 * Returns the number of direct children of this node.
	 *
	 * @return direct child count
	 */
	public int getChildCount() {
		if (slab.getKind(nodeIdx) != GreenSlab.KIND_RULE) {
			return 0;
		}
		int end = nodeIdx + slab.getSubtreeCount(nodeIdx);
		int count = 0;
		for (int c = nodeIdx + 1; c < end; c += slab.getSubtreeCount(c)) {
			count++;
		}
		return count;
	}

	/**
	 * Materializes the {@code index}-th direct child of this node.
	 *
	 * @param index 0-based child index
	 * @return child {@link RedNode}, or {@code null} if out of range
	 */
	@Nullable
	public RedNode getChild(int index) {
		if (index < 0 || slab.getKind(nodeIdx) != GreenSlab.KIND_RULE) {
			return null;
		}
		int end = nodeIdx + slab.getSubtreeCount(nodeIdx);
		int offset = absCharStart;
		int i = 0;
		for (int c = nodeIdx + 1; c < end; c += slab.getSubtreeCount(c)) {
			if (i == index) {
				if (slab.getKind(c) == GreenSlab.KIND_SLICE_REF) {
					return new RedNode(this, slab.derefSlab(c), cst, slab.derefTargetNode(c), offset);
				}
				return new RedNode(this, slab, cst, c, offset);
			}
			offset += slab.getCharWidth(c);
			i++;
		}
		return null;
	}
}
