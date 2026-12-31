/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Immutable relative-width pre-order 5-column Struct-of-Arrays (SoA) green
 * syntax tree slab ({@code NG10}).
 *
 * <p>Stores each node in 20 bytes across five {@code final int[]} columns with
 * zero per-node object headers, zero per-node reference fields, and zero
 * absolute source offsets. Never retains a {@link org.antlr.v4.runtime.CharStream}
 * reference (owned exclusively by {@link GreenCst}) so reused historical slabs
 * never pin old document text buffers.</p>
 *
 * <p>Structural sharing uses {@link #KIND_SLICE_REF} stubs pointing into
 * {@link #referencedSlabs}; stub-to-stub indirection is flattened eagerly during
 * linearization so dereferencing a stub never lands on another
 * {@link #KIND_SLICE_REF} (throwing {@link IllegalStateException} otherwise),
 * while reused rule subtrees may contain descendant stubs tracked transitively
 * for anti-pinning compaction.</p>
 *
 * @since 4.13.2.25
 */
public final class GreenSlab {
	/** Sentinel index denoting absence of a node. */
	public static final int NONE = -1;

	/** Rule node kind (bits {@code 31..29 = 0}). */
	public static final int KIND_RULE = 0;
	/** Normal syntax token leaf kind (bits {@code 31..29 = 1}). */
	public static final int KIND_TOKEN = 1;
	/** Error / extraneous token leaf kind (bits {@code 31..29 = 2}). */
	public static final int KIND_ERROR = 2;
	/** Synthetic missing token leaf kind (bits {@code 31..29 = 3}). */
	public static final int KIND_SYNTHETIC = 3;
	/** Single-hop reused subtree slice reference kind (bits {@code 31..29 = 4}). */
	public static final int KIND_SLICE_REF = 4;

	static final int KIND_SHIFT = 29;
	static final int PAYLOAD_MASK = 0x1FFFFFFF;

	// KIND_RULE 29-bit packing: 15-bit ruleIndex (0..32,767) + 14-bit altNum (0..16,383).
	static final int RULE_INDEX_SHIFT = 14;
	/** Maximum rule index representable in a {@code GreenSlab}. */
	public static final int MAX_RULE_INDEX = 0x7FFF;
	/** Maximum outer alternative number representable in a {@code GreenSlab}. */
	public static final int MAX_ALT_NUM = 0x3FFF;

	// KIND_TOKEN / KIND_ERROR 29-bit packing: 13-bit channel (0..8,191) + 16-bit tokenType (0xFFFF == EOF).
	static final int CHANNEL_SHIFT = 16;
	/** Maximum token channel representable in a {@code GreenSlab}. */
	public static final int MAX_CHANNEL = 0x1FFF;
	static final int TOKEN_TYPE_MASK = 0xFFFF;
	/** Reserved 16-bit tokenType encoding for {@link Token#EOF}. */
	public static final int ENCODED_EOF_TOKEN_TYPE = 0xFFFF;
	/** Maximum user token type representable in a {@code GreenSlab}. */
	public static final int MAX_USER_TOKEN_TYPE = 0xFFFE;

	// metaFlags bits 31..24.
	/** Subtree contains at least one error or synthetic node. */
	public static final int FLAG_HAS_ERROR = 1 << 31;
	/** Subtree required full-context LL prediction. */
	public static final int FLAG_USED_FULL_LL = 1 << 30;
	/** Subtree evaluated a semantic predicate. */
	public static final int FLAG_HAS_PREDICATE = 1 << 29;
	/** Node is the outermost root of a left-recursive precedence expression. */
	public static final int FLAG_IS_LEFT_REC_ROOT = 1 << 28;
	/** Token node has packed trivia entries in {@link #triviaRecords}. */
	public static final int FLAG_HAS_TRIVIA = 1 << 27;
	/** Subtree contains an {@link Token#EOF} token. */
	public static final int FLAG_HAS_EOF = 1 << 26;
	/** Rule lookahead delta exceeded 24 bits and lives in sparse overflow sidecar. */
	public static final int FLAG_HAS_OVERFLOW_LOOKAHEAD = 1 << 25;

	static final int META_PAYLOAD_MASK = 0x00FFFFFF;
	static final int OVERFLOW_LOOKAHEAD_SENTINEL = 0x00FFFFFF;

	// Packed 64-bit trivia record layout:
	// type:16 (0..15) | channel:8 (16..23) | charWidth:24 (24..47) | isTrailing:1 (48) | isLastTrivia:1 (49)
	static final long TRIVIA_FLAG_TRAILING = 1L << 48;
	static final long TRIVIA_FLAG_LAST = 1L << 49;
	static final int MAX_PACKED_TRIVIA_CHANNEL = 0xFF;
	static final int MAX_PACKED_TRIVIA_CHAR_WIDTH = 0xFFFFFF;

	final int[] kindAndPayload;
	final int[] subtreeCount;
	final int[] charWidth;
	final int[] tokenWidth;
	final int[] metaFlags;

	@Nullable final Token[] syntheticTokens;
	@Nullable final GreenSlab[] referencedSlabs;
	@Nullable final int[] refSlabIdx;
	@Nullable final int[] refTargetNodeIdx;
	@Nullable final int[] sliceStubNodes;
	@Nullable final long[] sliceStubPrefixExtra;
	@Nullable final long[] triviaRecords;
	@Nullable final int[] leftRecNodes;
	@Nullable final int[] leftRecEntryPrecedence;
	@Nullable final int[] overflowLookaheadNodes;
	@Nullable final int[] overflowLookaheadDeltas;
	@Nullable final int[] reqCtxNodes;
	@Nullable final int[] reqCtxDepths;

	GreenSlab(@NotNull int[] kindAndPayload,
			  @NotNull int[] subtreeCount,
			  @NotNull int[] charWidth,
			  @NotNull int[] tokenWidth,
			  @NotNull int[] metaFlags,
			  @Nullable Token[] syntheticTokens,
			  @Nullable GreenSlab[] referencedSlabs,
			  @Nullable int[] refSlabIdx,
			  @Nullable int[] refTargetNodeIdx,
			  @Nullable int[] sliceStubNodes,
			  @Nullable long[] sliceStubPrefixExtra,
			  @Nullable long[] triviaRecords,
			  @Nullable int[] leftRecNodes,
			  @Nullable int[] leftRecEntryPrecedence,
			  @Nullable int[] overflowLookaheadNodes,
			  @Nullable int[] overflowLookaheadDeltas,
			  @Nullable int[] reqCtxNodes,
			  @Nullable int[] reqCtxDepths)
	{
		this.kindAndPayload = kindAndPayload;
		this.subtreeCount = subtreeCount;
		this.charWidth = charWidth;
		this.tokenWidth = tokenWidth;
		this.metaFlags = metaFlags;
		this.syntheticTokens = syntheticTokens;
		this.referencedSlabs = referencedSlabs;
		this.refSlabIdx = refSlabIdx;
		this.refTargetNodeIdx = refTargetNodeIdx;
		this.sliceStubNodes = sliceStubNodes;
		this.sliceStubPrefixExtra = sliceStubPrefixExtra;
		this.triviaRecords = triviaRecords;
		this.leftRecNodes = leftRecNodes;
		this.leftRecEntryPrecedence = leftRecEntryPrecedence;
		this.overflowLookaheadNodes = overflowLookaheadNodes;
		this.overflowLookaheadDeltas = overflowLookaheadDeltas;
		this.reqCtxNodes = reqCtxNodes;
		this.reqCtxDepths = reqCtxDepths;
	}

	/**
	 * Packs a {@link #KIND_RULE} header word.
	 *
	 * @param ruleIndex rule index in {@code [0, MAX_RULE_INDEX]}
	 * @param altNum outer alternative number in {@code [0, MAX_ALT_NUM]}
	 * @return packed {@code kindAndPayload} word
	 */
	public static int packRule(int ruleIndex, int altNum) {
		return GreenSlabOps.packRule(ruleIndex, altNum);
	}

	/**
	 * Packs a {@link #KIND_TOKEN} or {@link #KIND_ERROR} header word.
	 *
	 * @param kind {@link #KIND_TOKEN} or {@link #KIND_ERROR}
	 * @param channel non-negative token channel in {@code [0, MAX_CHANNEL]}
	 * @param tokenType token type ({@link Token#EOF} or {@code [0, MAX_USER_TOKEN_TYPE]})
	 * @return packed {@code kindAndPayload} word
	 */
	public static int packToken(int kind, int channel, int tokenType) {
		return GreenSlabOps.packToken(kind, channel, tokenType);
	}

	/**
	 * Packs a {@link #KIND_SYNTHETIC} header word referencing {@code syntheticIndex}.
	 *
	 * @param syntheticIndex index into {@code syntheticTokens}
	 * @return packed {@code kindAndPayload} word
	 */
	public static int packSynthetic(int syntheticIndex) {
		if (syntheticIndex < 0 || syntheticIndex > PAYLOAD_MASK) {
			throw new IllegalArgumentException("syntheticIndex out of range: " + syntheticIndex);
		}
		return (KIND_SYNTHETIC << KIND_SHIFT) | syntheticIndex;
	}

	/**
	 * Packs a {@link #KIND_SLICE_REF} header word referencing {@code refStubIndex}.
	 *
	 * @param refStubIndex index into {@code refSlabIdx} / {@code refTargetNodeIdx}
	 * @return packed {@code kindAndPayload} word
	 */
	public static int packSliceRef(int refStubIndex) {
		if (refStubIndex < 0 || refStubIndex > PAYLOAD_MASK) {
			throw new IllegalArgumentException("refStubIndex out of range: " + refStubIndex);
		}
		return (KIND_SLICE_REF << KIND_SHIFT) | refStubIndex;
	}

	/**
	 * Packs a single 64-bit trivia record.
	 *
	 * @param tokenType trivia token type ({@link Token#EOF} or {@code 0..MAX_USER_TOKEN_TYPE})
	 * @param channel trivia channel ({@code 0..255})
	 * @param charWidth trivia code-point width ({@code 0..0xFFFFFF})
	 * @param isTrailing {@code true} for trailing trivia, {@code false} for leading
	 * @param isLast {@code true} for the final trivia item attached to a token
	 * @return packed 64-bit record
	 * @throws IllegalArgumentException if {@code tokenType}, {@code channel}, or {@code charWidth} is out of range
	 */
	public static long packTriviaRecord(int tokenType, int channel, int charWidth, boolean isTrailing, boolean isLast) {
		return GreenSlabOps.packTriviaRecord(tokenType, channel, charWidth, isTrailing, isLast);
	}

	/**
	 * Returns the number of local pre-order entries stored in this slab.
	 *
	 * @return local node entry count
	 */
	public int getNodeCount() {
		return kindAndPayload.length;
	}

	/**
	 * Returns the 3-bit node kind at {@code nodeIdx}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return node kind constant
	 */
	public int getKind(int nodeIdx) {
		return kindAndPayload[nodeIdx] >>> KIND_SHIFT;
	}

	/**
	 * Returns the local pre-order entry count rooted at {@code nodeIdx}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return local subtree slot count
	 */
	public int getSubtreeCount(int nodeIdx) {
		return subtreeCount[nodeIdx];
	}

	long getLogicalSubtreeCount(int nodeIdx) {
		return GreenSlabOps.getLogicalSubtreeCount(this, nodeIdx);
	}

	/**
	 * Returns the relative code-point width (including attached trivia) of {@code nodeIdx}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return relative code-point width
	 */
	public int getCharWidth(int nodeIdx) {
		return charWidth[nodeIdx];
	}

	/**
	 * Returns the relative raw-token count (including attached trivia) of {@code nodeIdx}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return relative raw-token count
	 */
	public int getTokenWidth(int nodeIdx) {
		return tokenWidth[nodeIdx];
	}

	/**
	 * Returns the raw {@code metaFlags} word at {@code nodeIdx}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return raw metadata flags word
	 */
	public int getMetaFlags(int nodeIdx) {
		return metaFlags[nodeIdx];
	}

	/**
	 * Returns {@code true} iff {@code (metaFlags[nodeIdx] & flagMask) != 0}.
	 *
	 * @param nodeIdx pre-order node index
	 * @param flagMask bitmask of {@code FLAG_*} constants
	 * @return {@code true} when any bit in {@code flagMask} is set
	 */
	public boolean hasFlag(int nodeIdx, int flagMask) {
		return (metaFlags[nodeIdx] & flagMask) != 0;
	}

	/**
	 * Returns the rule index for a {@link #KIND_RULE} node, or {@link #NONE}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return rule index or {@link #NONE}
	 */
	public int getRuleIndex(int nodeIdx) {
		int kp = kindAndPayload[nodeIdx];
		return (kp >>> KIND_SHIFT) == KIND_RULE ? ((kp & PAYLOAD_MASK) >>> RULE_INDEX_SHIFT) : NONE;
	}

	/**
	 * Returns the outer alternative number for a {@link #KIND_RULE} node, or
	 * {@link ATN#INVALID_ALT_NUMBER}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return outer alternative number
	 */
	public int getAltNumber(int nodeIdx) {
		int kp = kindAndPayload[nodeIdx];
		return (kp >>> KIND_SHIFT) == KIND_RULE ? (kp & MAX_ALT_NUM) : ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Returns the decoded token type for a token/error/synthetic leaf, or
	 * {@link Token#INVALID_TYPE}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return token type
	 */
	public int getTokenType(int nodeIdx) {
		int kp = kindAndPayload[nodeIdx];
		int kind = kp >>> KIND_SHIFT;
		if (kind == KIND_TOKEN || kind == KIND_ERROR) {
			int enc = kp & TOKEN_TYPE_MASK;
			return enc == ENCODED_EOF_TOKEN_TYPE ? Token.EOF : enc;
		}
		if (kind == KIND_SYNTHETIC) {
			Token t = getSyntheticToken(nodeIdx);
			return t != null ? t.getType() : Token.INVALID_TYPE;
		}
		return Token.INVALID_TYPE;
	}

	/**
	 * Returns the channel for a token/error leaf, or {@link Token#DEFAULT_CHANNEL}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return token channel
	 */
	public int getChannel(int nodeIdx) {
		int kp = kindAndPayload[nodeIdx];
		int kind = kp >>> KIND_SHIFT;
		return (kind == KIND_TOKEN || kind == KIND_ERROR)
			? ((kp & PAYLOAD_MASK) >>> CHANNEL_SHIFT) : Token.DEFAULT_CHANNEL;
	}

	/**
	 * Returns the synthetic {@link Token} for a {@link #KIND_SYNTHETIC} node, or {@code null}.
	 *
	 * @param nodeIdx pre-order node index
	 * @return synthetic token, or {@code null}
	 */
	@Nullable
	public Token getSyntheticToken(int nodeIdx) {
		int kp = kindAndPayload[nodeIdx];
		if ((kp >>> KIND_SHIFT) != KIND_SYNTHETIC || syntheticTokens == null) {
			return null;
		}
		int idx = kp & PAYLOAD_MASK;
		return idx < syntheticTokens.length ? syntheticTokens[idx] : null;
	}

	/**
	 * Resolves the target {@link GreenSlab} for a {@link #KIND_SLICE_REF} stub
	 * and validates that stub-to-stub indirection was flattened.
	 *
	 * @param stubNodeIdx index of a {@link #KIND_SLICE_REF} entry in this slab
	 * @return target {@link GreenSlab}
	 * @throws IllegalStateException if the node is not a slice ref or points to another slice ref
	 */
	@NotNull
	public GreenSlab derefSlab(int stubNodeIdx) {
		return GreenSlabOps.derefSlab(this, stubNodeIdx);
	}

	/**
	 * Resolves the target node index inside {@link #derefSlab(int)} for a
	 * {@link #KIND_SLICE_REF} stub.
	 *
	 * @param stubNodeIdx index of a {@link #KIND_SLICE_REF} entry in this slab
	 * @return target node index inside the referenced slab
	 */
	public int derefTargetNode(int stubNodeIdx) {
		int kp = kindAndPayload[stubNodeIdx];
		if ((kp >>> KIND_SHIFT) != KIND_SLICE_REF || refTargetNodeIdx == null) {
			throw new IllegalStateException("Node " + stubNodeIdx + " is not a valid KIND_SLICE_REF");
		}
		return refTargetNodeIdx[kp & PAYLOAD_MASK];
	}

	/**
	 * Returns the exact lookahead token delta inspected past {@link #getTokenWidth(int)}
	 * for rule node {@code nodeIdx}.
	 *
	 * @param nodeIdx rule node index
	 * @return lookahead token delta ({@code >= 0})
	 */
	public int getLookaheadTokDelta(int nodeIdx) {
		int mf = metaFlags[nodeIdx];
		return (mf & FLAG_HAS_OVERFLOW_LOOKAHEAD) != 0
			? GreenSlabOps.getOverflowLookaheadDelta(this, nodeIdx) : (mf & META_PAYLOAD_MASK);
	}

	/**
	 * Returns the entry precedence for a {@link #FLAG_IS_LEFT_REC_ROOT} rule node,
	 * or {@code 0} when absent.
	 *
	 * @param nodeIdx rule node index
	 * @return entry precedence
	 */
	public int getEntryPrecedence(int nodeIdx) {
		if ((metaFlags[nodeIdx] & FLAG_IS_LEFT_REC_ROOT) == 0
			|| leftRecNodes == null || leftRecEntryPrecedence == null) {
			return 0;
		}
		int pos = Arrays.binarySearch(leftRecNodes, nodeIdx);
		return pos >= 0 ? leftRecEntryPrecedence[pos] : 0;
	}

	/**
	 * Returns the required physical caller context depth ({@code P-4}) for rule
	 * node {@code nodeIdx}, or {@code 0} when SLL-clean.
	 *
	 * @param nodeIdx rule node index
	 * @return required caller context depth ({@code >= 0})
	 */
	public int getRequiredContextDepth(int nodeIdx) {
		if (reqCtxNodes == null || reqCtxDepths == null) {
			return 0;
		}
		int pos = Arrays.binarySearch(reqCtxNodes, nodeIdx);
		return pos >= 0 ? reqCtxDepths[pos] : 0;
	}

	/**
	 * Returns the packed trivia start index in {@code triviaRecords}, or {@code -1}
	 * when this token has no packed trivia.
	 *
	 * @param nodeIdx token or error node index
	 * @return start index into trivia array, or {@code -1}
	 */
	public int getTriviaStartIndex(int nodeIdx) {
		return ((metaFlags[nodeIdx] & FLAG_HAS_TRIVIA) == 0 || triviaRecords == null)
			? -1 : (metaFlags[nodeIdx] & META_PAYLOAD_MASK);
	}

	/**
	 * Returns the number of packed trivia records attached to {@code nodeIdx}.
	 *
	 * @param nodeIdx token or error node index
	 * @return attached trivia count ({@code >= 0})
	 */
	public int getTriviaCount(int nodeIdx) {
		return GreenSlabOps.getTriviaCount(this, nodeIdx);
	}

	/**
	 * Returns the raw 64-bit trivia record at {@code recordIdx}.
	 *
	 * @param recordIdx index in {@code [0, triviaRecords.length)}
	 * @return packed trivia record
	 */
	public long getTriviaRecord(int recordIdx) {
		return triviaRecords[recordIdx];
	}

	/**
	 * Returns the decoded token type from a packed trivia record.
	 *
	 * @param record packed 64-bit trivia record
	 * @return decoded token type
	 */
	public static int triviaType(long record) {
		int enc = (int) (record & 0xFFFFL);
		return enc == ENCODED_EOF_TOKEN_TYPE ? Token.EOF : enc;
	}

	/**
	 * Returns the decoded channel from a packed trivia record.
	 *
	 * @param record packed 64-bit trivia record
	 * @return decoded token channel
	 */
	public static int triviaChannel(long record) {
		return (int) ((record >>> 16) & 0xFFL);
	}

	/**
	 * Returns the decoded code-point width from a packed trivia record.
	 *
	 * @param record packed 64-bit trivia record
	 * @return decoded code-point width
	 */
	public static int triviaCharWidth(long record) {
		return (int) ((record >>> 24) & 0xFFFFFFL);
	}

	/**
	 * Returns {@code true} if the packed trivia record is trailing trivia.
	 *
	 * @param record packed 64-bit trivia record
	 * @return {@code true} for trailing trivia, {@code false} for leading trivia
	 */
	public static boolean triviaIsTrailing(long record) {
		return (record & TRIVIA_FLAG_TRAILING) != 0L;
	}

	/**
	 * Returns {@code true} if the packed trivia record terminates its token's trivia run.
	 *
	 * @param record packed 64-bit trivia record
	 * @return {@code true} for the final trivia record attached to a token
	 */
	public static boolean triviaIsLast(long record) {
		return (record & TRIVIA_FLAG_LAST) != 0L;
	}

	/**
	 * Returns the leading trivia code-point width for token {@code nodeIdx}.
	 *
	 * @param nodeIdx token or error node index
	 * @return leading trivia code-point width
	 */
	public int getLeadingTriviaCharWidth(int nodeIdx) {
		return GreenSlabOps.sumTriviaCharWidth(this, nodeIdx, false);
	}

	/**
	 * Returns the trailing trivia code-point width for token {@code nodeIdx}.
	 *
	 * @param nodeIdx token or error node index
	 * @return trailing trivia code-point width
	 */
	public int getTrailingTriviaCharWidth(int nodeIdx) {
		return GreenSlabOps.sumTriviaCharWidth(this, nodeIdx, true);
	}

	/**
	 * Returns the number of directly referenced historical slabs pinned by this slab.
	 *
	 * @return directly referenced slab count
	 */
	public int getReferencedSlabCount() {
		return referencedSlabs != null ? referencedSlabs.length : 0;
	}

	void computeTransitiveRetention(@NotNull long[] outPinnedAndSlabCount) {
		GreenSlabOps.computeTransitiveRetention(this, outPinnedAndSlabCount);
	}
}
