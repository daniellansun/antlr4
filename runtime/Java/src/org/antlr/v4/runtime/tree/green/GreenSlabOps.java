/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * Package-private packing, trivia-width aggregation, logical subtree counting,
 * and transitive slab-retention helpers for {@link GreenSlab} ({@code NG10}).
 */
final class GreenSlabOps {
	private GreenSlabOps() {
	}

	static int packRule(int ruleIndex, int altNum) {
		if (ruleIndex < 0 || ruleIndex > GreenSlab.MAX_RULE_INDEX) {
			throw new IllegalArgumentException("ruleIndex out of GreenSlab range: " + ruleIndex);
		}
		if (altNum < 0 || altNum > GreenSlab.MAX_ALT_NUM) {
			throw new IllegalArgumentException("altNum out of GreenSlab range: " + altNum);
		}
		return (GreenSlab.KIND_RULE << GreenSlab.KIND_SHIFT) | (ruleIndex << GreenSlab.RULE_INDEX_SHIFT) | altNum;
	}

	static int packToken(int kind, int channel, int tokenType) {
		if (kind != GreenSlab.KIND_TOKEN && kind != GreenSlab.KIND_ERROR) {
			throw new IllegalArgumentException("Expected KIND_TOKEN or KIND_ERROR: " + kind);
		}
		if (channel < 0 || channel > GreenSlab.MAX_CHANNEL) {
			throw new IllegalArgumentException("channel out of GreenSlab range: " + channel);
		}
		int encodedType;
		if (tokenType == Token.EOF) {
			encodedType = GreenSlab.ENCODED_EOF_TOKEN_TYPE;
		}
		else if (tokenType >= 0 && tokenType <= GreenSlab.MAX_USER_TOKEN_TYPE) {
			encodedType = tokenType;
		}
		else {
			throw new IllegalArgumentException("tokenType out of GreenSlab range: " + tokenType);
		}
		return (kind << GreenSlab.KIND_SHIFT) | (channel << GreenSlab.CHANNEL_SHIFT) | encodedType;
	}

	static long packTriviaRecord(int tokenType, int channel, int charWidth, boolean isTrailing, boolean isLast) {
		int encType;
		if (tokenType == Token.EOF) {
			encType = GreenSlab.ENCODED_EOF_TOKEN_TYPE;
		}
		else if (tokenType >= 0 && tokenType <= GreenSlab.MAX_USER_TOKEN_TYPE) {
			encType = tokenType;
		}
		else {
			throw new IllegalArgumentException("trivia tokenType out of range: " + tokenType);
		}
		if (channel < 0 || channel > GreenSlab.MAX_PACKED_TRIVIA_CHANNEL) {
			throw new IllegalArgumentException("trivia channel out of range: " + channel);
		}
		if (charWidth < 0 || charWidth > GreenSlab.MAX_PACKED_TRIVIA_CHAR_WIDTH) {
			throw new IllegalArgumentException("trivia charWidth out of range: " + charWidth);
		}
		long v = (encType & 0xFFFFL)
			| (((long) channel) << 16)
			| (((long) charWidth) << 24);
		if (isTrailing) {
			v |= GreenSlab.TRIVIA_FLAG_TRAILING;
		}
		if (isLast) {
			v |= GreenSlab.TRIVIA_FLAG_LAST;
		}
		return v;
	}

	static long getLogicalSubtreeCount(@NotNull GreenSlab slab, int nodeIdx) {
		int sub = slab.subtreeCount[nodeIdx];
		int[] stubNodes = slab.sliceStubNodes;
		long[] prefixExtra = slab.sliceStubPrefixExtra;
		if (stubNodes == null || prefixExtra == null || stubNodes.length == 0) {
			return sub;
		}
		int lo = lowerBound(stubNodes, nodeIdx);
		int hi = lowerBound(stubNodes, nodeIdx + sub);
		if (hi <= lo) {
			return sub;
		}
		long extra = prefixExtra[hi - 1] - (lo > 0 ? prefixExtra[lo - 1] : 0L);
		return sub + extra;
	}

	private static int lowerBound(int[] sorted, int target) {
		int lo = 0;
		int hi = sorted.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (sorted[mid] < target) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	@NotNull
	static GreenSlab derefSlab(@NotNull GreenSlab slab, int stubNodeIdx) {
		int kp = slab.kindAndPayload[stubNodeIdx];
		if ((kp >>> GreenSlab.KIND_SHIFT) != GreenSlab.KIND_SLICE_REF
			|| slab.referencedSlabs == null || slab.refSlabIdx == null || slab.refTargetNodeIdx == null) {
			throw new IllegalStateException("Node " + stubNodeIdx + " is not a valid KIND_SLICE_REF");
		}
		int refId = kp & GreenSlab.PAYLOAD_MASK;
		GreenSlab targetSlab = slab.referencedSlabs[slab.refSlabIdx[refId]];
		int targetIdx = slab.refTargetNodeIdx[refId];
		if (targetSlab.getKind(targetIdx) == GreenSlab.KIND_SLICE_REF) {
			throw new IllegalStateException("Nested KIND_SLICE_REF violates flattened stub invariant");
		}
		return targetSlab;
	}

	static int getOverflowLookaheadDelta(@NotNull GreenSlab slab, int nodeIdx) {
		if (slab.overflowLookaheadNodes != null && slab.overflowLookaheadDeltas != null) {
			int pos = Arrays.binarySearch(slab.overflowLookaheadNodes, nodeIdx);
			if (pos >= 0) {
				return slab.overflowLookaheadDeltas[pos];
			}
		}
		return Integer.MAX_VALUE;
	}

	static int getTriviaCount(@NotNull GreenSlab slab, int nodeIdx) {
		int start = slab.getTriviaStartIndex(nodeIdx);
		long[] recs = slab.triviaRecords;
		if (start < 0 || recs == null) {
			return 0;
		}
		int count = 0;
		for (int i = start; i < recs.length; i++) {
			count++;
			if ((recs[i] & GreenSlab.TRIVIA_FLAG_LAST) != 0L) {
				break;
			}
		}
		return count;
	}

	static int sumTriviaCharWidth(@NotNull GreenSlab slab, int nodeIdx, boolean trailing) {
		int start = slab.getTriviaStartIndex(nodeIdx);
		long[] recs = slab.triviaRecords;
		if (start < 0 || recs == null) {
			return 0;
		}
		int sum = 0;
		for (int i = start; i < recs.length; i++) {
			long rec = recs[i];
			if (GreenSlab.triviaIsTrailing(rec) == trailing) {
				sum += GreenSlab.triviaCharWidth(rec);
			}
			if (GreenSlab.triviaIsLast(rec)) {
				break;
			}
		}
		return sum;
	}

	static void computeTransitiveRetention(@NotNull GreenSlab root, @NotNull long[] outPinnedAndSlabCount) {
		if (root.referencedSlabs == null || root.referencedSlabs.length == 0) {
			outPinnedAndSlabCount[0] = root.kindAndPayload.length;
			outPinnedAndSlabCount[1] = 0L;
			return;
		}
		IdentityHashMap<GreenSlab, Boolean> visited = new IdentityHashMap<GreenSlab, Boolean>(16);
		ArrayDeque<GreenSlab> queue = new ArrayDeque<GreenSlab>(16);
		visited.put(root, Boolean.TRUE);
		queue.add(root);
		long totalNodes = 0L;
		long refSlabs = 0L;
		while (!queue.isEmpty()) {
			GreenSlab cur = queue.poll();
			totalNodes += cur.kindAndPayload.length;
			if (cur != root) {
				refSlabs++;
			}
			GreenSlab[] refs = cur.referencedSlabs;
			if (refs != null) {
				for (int i = 0; i < refs.length; i++) {
					GreenSlab next = refs[i];
					if (next != null && visited.put(next, Boolean.TRUE) == null) {
						queue.add(next);
					}
				}
			}
		}
		outPinnedAndSlabCount[0] = totalNodes;
		outPinnedAndSlabCount[1] = refSlabs;
	}
}
