/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Immutable data-oriented Struct-of-Arrays (SoA) concrete syntax tree
 * ({@code F05a}) storing each node in {@code 16 B} across four
 * {@code final int[]} columns with zero per-node object headers, zero per-node
 * reference fields, and zero G1GC write barriers.
 *
 * <p>All backing arrays are {@code final} (JLS §17.5), allowing lock-free
 * concurrent traversal across threads via independent {@link FlatCstCursor}
 * instances. Because {@code O(1)} left-recursion reparenting allocates a new
 * parent at a higher index than its adopted left child, traverse via
 * {@link #getFirstChild(int)} / {@link #getNextSibling(int)} or
 * {@link FlatCstCursor}.</p>
 *
 * @since 4.13.2.25
 */
public final class FlatCst {
	/** Sentinel index denoting absence of a node or token. */
	public static final int NONE = -1;
	/** Rule node kind ({@code 00} in bits {@code 31..30}). */
	public static final int KIND_RULE = 0;
	/** Normal terminal leaf kind ({@code 01} in bits {@code 31..30}). */
	public static final int KIND_TERMINAL = 1;
	/** Extraneous/error terminal leaf kind ({@code 10} in bits {@code 31..30}). */
	public static final int KIND_ERROR = 2;
	/** Synthetic missing token leaf kind ({@code 11} in bits {@code 31..30}). */
	public static final int KIND_SYNTHETIC = 3;

	static final int KIND_SHIFT = 30;
	static final int PAYLOAD_MASK = 0x3FFFFFFF;
	static final int RULE_INDEX_SHIFT = 14;
	static final int MAX_RULE_INDEX = 0xFFFF;
	static final int ALT_NUM_MASK = 0x3FFF;

	final int[] kindAndPayload;
	final int[] parentIdx;
	final int[] firstChild;
	final int[] nextSibling;
	final int rootIndex;
	@Nullable final TokenStream tokens;
	@Nullable final String[] ruleNames;
	@Nullable final Token[] syntheticTokens;
	@Nullable final int[] sparseRuleNodes;
	@Nullable final int[] sparseStartTok;
	@Nullable final int[] sparseStopTok;

	FlatCst(@NotNull int[] kindAndPayload,
			@NotNull int[] parentIdx,
			@NotNull int[] firstChild,
			@NotNull int[] nextSibling,
			int rootIndex,
			@Nullable TokenStream tokens,
			@Nullable String[] ruleNames,
			@Nullable Token[] syntheticTokens,
			@Nullable int[] sparseRuleNodes,
			@Nullable int[] sparseStartTok,
			@Nullable int[] sparseStopTok)
	{
		this.kindAndPayload = kindAndPayload;
		this.parentIdx = parentIdx;
		this.firstChild = firstChild;
		this.nextSibling = nextSibling;
		this.rootIndex = rootIndex;
		this.tokens = tokens;
		this.ruleNames = ruleNames;
		this.syntheticTokens = syntheticTokens;
		this.sparseRuleNodes = sparseRuleNodes;
		this.sparseStartTok = sparseStartTok;
		this.sparseStopTok = sparseStopTok;
	}

	/**
	 * Returns the total number of nodes in this tree.
	 * @return node count ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getNodeCount() { return kindAndPayload.length; }

	/**
	 * Returns the root node index, or {@link #NONE} if empty.
	 * @return root node index
	 * @since 4.13.2.25
	 */
	public int getRootIndex() { return rootIndex; }

	/**
	 * Returns the 2-bit kind of {@code nodeIndex}.
	 * @param nodeIndex node index
	 * @return kind constant ({@link #KIND_RULE}..{@link #KIND_SYNTHETIC})
	 * @since 4.13.2.25
	 */
	public int getKind(int nodeIndex) { return kindAndPayload[nodeIndex] >>> KIND_SHIFT; }

	/**
	 * Returns {@code true} if {@code nodeIndex} is a rule node.
	 * @param nodeIndex node index
	 * @return {@code true} for {@link #KIND_RULE}
	 * @since 4.13.2.25
	 */
	public boolean isRule(int nodeIndex) { return (kindAndPayload[nodeIndex] >>> KIND_SHIFT) == KIND_RULE; }

	/**
	 * Returns {@code true} if {@code nodeIndex} is a normal terminal leaf.
	 * @param nodeIndex node index
	 * @return {@code true} for {@link #KIND_TERMINAL}
	 * @since 4.13.2.25
	 */
	public boolean isTerminal(int nodeIndex) { return (kindAndPayload[nodeIndex] >>> KIND_SHIFT) == KIND_TERMINAL; }

	/**
	 * Returns {@code true} if {@code nodeIndex} is an error or synthetic leaf.
	 * @param nodeIndex node index
	 * @return {@code true} for {@link #KIND_ERROR} or {@link #KIND_SYNTHETIC}
	 * @since 4.13.2.25
	 */
	public boolean isError(int nodeIndex) {
		int k = kindAndPayload[nodeIndex] >>> KIND_SHIFT;
		return k == KIND_ERROR || k == KIND_SYNTHETIC;
	}

	/**
	 * Returns {@code true} if {@code nodeIndex} is a synthetic missing leaf.
	 * @param nodeIndex node index
	 * @return {@code true} for {@link #KIND_SYNTHETIC}
	 * @since 4.13.2.25
	 */
	public boolean isSynthetic(int nodeIndex) { return (kindAndPayload[nodeIndex] >>> KIND_SHIFT) == KIND_SYNTHETIC; }

	/**
	 * Returns the rule index for a rule node, or {@link #NONE} otherwise.
	 * @param nodeIndex node index
	 * @return rule index, or {@link #NONE}
	 * @since 4.13.2.25
	 */
	public int getRuleIndex(int nodeIndex) {
		int kp = kindAndPayload[nodeIndex];
		return (kp >>> KIND_SHIFT) == KIND_RULE ? ((kp & PAYLOAD_MASK) >>> RULE_INDEX_SHIFT) : NONE;
	}

	/**
	 * Returns the outer alternative number for a rule node, or {@link ATN#INVALID_ALT_NUMBER}.
	 * @param nodeIndex node index
	 * @return alternative number ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getAltNumber(int nodeIndex) {
		int kp = kindAndPayload[nodeIndex];
		return (kp >>> KIND_SHIFT) == KIND_RULE ? (kp & ALT_NUM_MASK) : ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Returns the token stream index for a terminal/error leaf, or {@link #NONE}.
	 * @param nodeIndex node index
	 * @return token index, or {@link #NONE}
	 * @since 4.13.2.25
	 */
	public int getTokenIndex(int nodeIndex) {
		int kp = kindAndPayload[nodeIndex];
		int kind = kp >>> KIND_SHIFT;
		return (kind == KIND_TERMINAL || kind == KIND_ERROR) ? (kp & PAYLOAD_MASK) : NONE;
	}

	/**
	 * Returns the parent node index, or {@link #NONE} for the root.
	 * @param nodeIndex node index
	 * @return parent node index
	 * @since 4.13.2.25
	 */
	public int getParent(int nodeIndex) { return parentIdx[nodeIndex]; }

	/**
	 * Returns the first child node index, or {@link #NONE} if none.
	 * @param nodeIndex node index
	 * @return first child index
	 * @since 4.13.2.25
	 */
	public int getFirstChild(int nodeIndex) { return firstChild[nodeIndex]; }

	/**
	 * Returns the next sibling node index, or {@link #NONE} if last child.
	 * @param nodeIndex node index
	 * @return next sibling index
	 * @since 4.13.2.25
	 */
	public int getNextSibling(int nodeIndex) { return nextSibling[nodeIndex]; }

	/**
	 * Counts direct children of {@code nodeIndex}.
	 * @param nodeIndex node index
	 * @return child count ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getChildCount(int nodeIndex) {
		int count = 0;
		for (int c = firstChild[nodeIndex]; c != NONE; c = nextSibling[c]) {
			count++;
		}
		return count;
	}

	/**
	 * Returns the {@link Token} for a leaf node (materializing lazily from
	 * packed storage if needed), or {@code null} for rules.
	 * @param nodeIndex node index
	 * @return leaf token, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public Token getToken(int nodeIndex) {
		int kp = kindAndPayload[nodeIndex];
		int kind = kp >>> KIND_SHIFT;
		int payload = kp & PAYLOAD_MASK;
		if (kind == KIND_SYNTHETIC) {
			return syntheticTokens != null && payload < syntheticTokens.length ? syntheticTokens[payload] : null;
		}
		return (kind == KIND_TERMINAL || kind == KIND_ERROR) && tokens != null ? tokens.get(payload) : null;
	}

	/**
	 * Returns the leaf token type without materializing a {@code CommonToken}
	 * when backed by packed storage, or {@link Token#INVALID_TYPE}.
	 * @param nodeIndex node index
	 * @return token type
	 * @since 4.13.2.25
	 */
	public int getTokenType(int nodeIndex) {
		int kp = kindAndPayload[nodeIndex];
		int kind = kp >>> KIND_SHIFT;
		int payload = kp & PAYLOAD_MASK;
		if (kind == KIND_SYNTHETIC) {
			Token t = syntheticTokens != null && payload < syntheticTokens.length ? syntheticTokens[payload] : null;
			return t != null ? t.getType() : Token.INVALID_TYPE;
		}
		return (kind == KIND_TERMINAL || kind == KIND_ERROR) && tokens != null
			? FlatCstParserSupport.tokenTypeAt(tokens, payload)
			: Token.INVALID_TYPE;
	}

	/**
	 * Returns the text of {@code nodeIndex} matching {@code ParseTree.getText()}.
	 * @param nodeIndex node index
	 * @return node text
	 * @since 4.13.2.25
	 */
	@Nullable
	public String getText(int nodeIndex) {
		if (!isRule(nodeIndex)) {
			Token t = getToken(nodeIndex);
			return t != null ? t.getText() : null;
		}
		return FlatCstMaterializer.getRuleText(this, nodeIndex);
	}

	/**
	 * Returns the start token index of rule node {@code nodeIndex}.
	 * @param nodeIndex node index
	 * @return start token index, or {@link #NONE}
	 * @since 4.13.2.25
	 */
	public int getRuleStartTokenIndex(int nodeIndex) {
		return FlatCstMaterializer.resolveRuleStartTokenIndex(this, nodeIndex);
	}

	/**
	 * Returns the stop token index of rule node {@code nodeIndex} (preserving
	 * ANTLR empty-rule {@code LT(-1)} semantics).
	 * @param nodeIndex node index
	 * @return stop token index, or {@link #NONE}
	 * @since 4.13.2.25
	 */
	public int getRuleStopTokenIndex(int nodeIndex) {
		return FlatCstMaterializer.resolveRuleStopTokenIndex(this, nodeIndex);
	}

	/**
	 * Returns a defensive copy of the grammar rule names, or {@code null}.
	 * @return copy of rule names, or {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public String[] getRuleNames() { return ruleNames != null ? ruleNames.clone() : null; }

	/**
	 * Returns the backing {@link TokenStream}, or {@code null}.
	 * @return backing token stream
	 * @since 4.13.2.25
	 */
	@Nullable
	public TokenStream getTokenStream() { return tokens; }

	/**
	 * Creates a zero-allocation cursor positioned at {@link #getRootIndex()}.
	 * @return new cursor at root
	 * @since 4.13.2.25
	 */
	@NotNull
	public FlatCstCursor newCursor() { return new FlatCstCursor(this, rootIndex); }

	/**
	 * Creates a zero-allocation cursor positioned at {@code nodeIndex}.
	 * @param nodeIndex initial node index
	 * @return new cursor
	 * @since 4.13.2.25
	 */
	@NotNull
	public FlatCstCursor newCursor(int nodeIndex) { return new FlatCstCursor(this, nodeIndex); }

	/**
	 * Returns a newly populated {@link FlatNodeView} for {@code nodeIndex}.
	 * @param nodeIndex node index
	 * @return populated node view
	 * @since 4.13.2.25
	 */
	@NotNull
	public FlatNodeView getNodeView(int nodeIndex) {
		FlatNodeView view = new FlatNodeView();
		readView(nodeIndex, view);
		return view;
	}

	/**
	 * Populates an existing flyweight {@link FlatNodeView} in place (zero alloc).
	 * @param nodeIndex node index
	 * @param out reusable target view
	 * @since 4.13.2.25
	 */
	public void readView(int nodeIndex, @NotNull FlatNodeView out) {
		out.populate(this, nodeIndex, kindAndPayload[nodeIndex],
			parentIdx[nodeIndex], firstChild[nodeIndex], nextSibling[nodeIndex]);
	}

	/**
	 * Materializes a standard {@link ParserRuleContext} tree bit-identical to a
	 * normal ANTLR parse tree.
	 * @return root {@link ParserRuleContext}, or {@code null} if empty
	 * @since 4.13.2.25
	 */
	@Nullable
	public ParserRuleContext materializeParseTree() { return FlatCstMaterializer.materialize(this); }

	/**
	 * Formats this tree in LISP parse-tree notation matching {@code Trees.toStringTree}.
	 * @return LISP tree representation
	 * @since 4.13.2.25
	 */
	@NotNull
	public String toStringTree() { return FlatCstMaterializer.toStringTree(this); }

	int findSparseSpanSlot(int nodeIndex) {
		int[] nodes = sparseRuleNodes;
		return nodes != null ? Arrays.binarySearch(nodes, nodeIndex) : -1;
	}
}
