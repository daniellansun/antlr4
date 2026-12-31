/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Package-private persistent parent-pointer mode-stack trie and token-segment
 * snapshot backing {@link IncrementalLexerSession} ({@code NG11}).
 *
 * <p>Interning lexer mode stacks via a hash-consed parent-pointer trie bounds
 * memory strictly to {@code O(distinct_nodes)} (eliminating quadratic
 * {@code O(D^2)} per-depth array copying on deep mode nesting) and explicitly
 * reports {@link #OVERFLOW_STACK_ID} when the 16-bit table fills instead of
 * aliasing distinct stacks to empty stack ID {@code 0}.</p>
 */
final class IncrementalLexerStateTable {
	/** Hard cap on distinct mode-stack trie nodes (fits unsigned 16-bit {@code short}). */
	static final int MAX_STACK_NODES = 0xFFFE;
	/** Hard per-token mode-stack depth cap preventing {@code O(N * D)} CPU DoS on adversarial nesting. */
	static final int MAX_INCREMENTAL_MODE_STACK_DEPTH = 256;
	/** Sentinel returned when the mode-stack trie exceeds {@link #MAX_STACK_NODES} or {@link #MAX_INCREMENTAL_MODE_STACK_DEPTH}. */
	static final int OVERFLOW_STACK_ID = -1;

	private int[] parentIds;
	private int[] modeValues;
	private int nodeCount;
	// Open-addressing hash map from packed (parentId, mode) -> nodeId (0 = empty slot).
	private long[] edgeKeys;
	private int[] edgeNodeIds;
	private int edgeMask;
	private int[] restoreScratch = new int[16];

	IncrementalLexerStateTable() {
		reset();
	}

	/**
	 * Resets the mode-stack trie to node {@code 0} (the empty stack).
	 */
	void reset() {
		parentIds = new int[16];
		modeValues = new int[16];
		parentIds[0] = -1;
		modeValues[0] = 0;
		nodeCount = 1;
		edgeKeys = new long[32];
		edgeNodeIds = new int[32];
		edgeMask = 31;
	}

	/**
	 * Interns {@code stack} into the persistent parent-pointer trie in bounded
	 * {@code O(min(stack.size(), MAX_INCREMENTAL_MODE_STACK_DEPTH))} time,
	 * returning {@link #OVERFLOW_STACK_ID} if depth or {@link #MAX_STACK_NODES}
	 * would be exceeded.
	 */
	int intern(@Nullable IntegerStack stack) {
		if (stack == null || stack.isEmpty()) {
			return 0;
		}
		int sz = stack.size();
		if (sz > MAX_INCREMENTAL_MODE_STACK_DEPTH) {
			return OVERFLOW_STACK_ID;
		}
		int cur = 0;
		for (int i = 0; i < sz; i++) {
			cur = internStep(cur, stack.get(i));
			if (cur < 0) {
				return OVERFLOW_STACK_ID;
			}
		}
		return cur;
	}

	/**
	 * Restores the mode stack represented by {@code stackId} into {@code dst}.
	 */
	void restore(int stackId, @NotNull IntegerStack dst) {
		dst.clear();
		if (stackId <= 0 || stackId >= nodeCount) {
			return;
		}
		int depth = 0;
		int cur = stackId;
		while (cur > 0) {
			if (depth == restoreScratch.length) {
				restoreScratch = Arrays.copyOf(restoreScratch, depth << 1);
			}
			restoreScratch[depth++] = modeValues[cur];
			cur = parentIds[cur];
		}
		for (int i = depth - 1; i >= 0; i--) {
			dst.push(restoreScratch[i]);
		}
	}

	private int internStep(int parentId, int mode) {
		long key = packEdgeKey(parentId, mode);
		int slot = mixKey(key) & edgeMask;
		while (true) {
			int existing = edgeNodeIds[slot];
			if (existing == 0) {
				break;
			}
			if (edgeKeys[slot] == key) {
				return existing;
			}
			slot = (slot + 1) & edgeMask;
		}
		if (nodeCount >= MAX_STACK_NODES) {
			return OVERFLOW_STACK_ID;
		}
		int id = nodeCount++;
		if (id == parentIds.length) {
			int nc = Math.min(MAX_STACK_NODES + 1, parentIds.length << 1);
			parentIds = Arrays.copyOf(parentIds, nc);
			modeValues = Arrays.copyOf(modeValues, nc);
		}
		parentIds[id] = parentId;
		modeValues[id] = mode;
		edgeKeys[slot] = key;
		edgeNodeIds[slot] = id;
		if ((nodeCount - 1) * 2 >= edgeKeys.length) {
			rehashEdges();
		}
		return id;
	}

	private void rehashEdges() {
		int newCap = edgeKeys.length << 1;
		int newMask = newCap - 1;
		long[] newKeys = new long[newCap];
		int[] newIds = new int[newCap];
		for (int i = 0; i < edgeKeys.length; i++) {
			int id = edgeNodeIds[i];
			if (id != 0) {
				long k = edgeKeys[i];
				int slot = mixKey(k) & newMask;
				while (newIds[slot] != 0) {
					slot = (slot + 1) & newMask;
				}
				newKeys[slot] = k;
				newIds[slot] = id;
			}
		}
		edgeKeys = newKeys;
		edgeNodeIds = newIds;
		edgeMask = newMask;
	}

	private static long packEdgeKey(int parentId, int mode) {
		return (((long) parentId) << 32) | (mode & 0xFFFFFFFFL);
	}

	private static int mixKey(long k) {
		long h = k ^ (k >>> 33);
		h *= 0xff51afd7ed558ccdL;
		h ^= (h >>> 33);
		return (int) h;
	}

	static final class LexSegment {
		final IncrementalTokenStream.TokenSegment tokSeg;
		final int[] lexReadStarts;
		final int[] lexReadEnds;
		final short[] startModes;
		final short[] startModeStackIds;

		LexSegment(IncrementalTokenStream.TokenSegment tokSeg,
				   int[] lexReadStarts,
				   int[] lexReadEnds,
				   short[] startModes,
				   short[] startModeStackIds)
		{
			this.tokSeg = tokSeg;
			this.lexReadStarts = lexReadStarts;
			this.lexReadEnds = lexReadEnds;
			this.startModes = startModes;
			this.startModeStackIds = startModeStackIds;
		}

		LexSegment slice(int localStart, int len, int addDeltaChar) {
			IncrementalTokenStream.TokenSegment ts = new IncrementalTokenStream.TokenSegment(
				tokSeg.types, tokSeg.channels, tokSeg.starts, tokSeg.stops,
				tokSeg.explicitTexts, tokSeg.segOffset + localStart, len, tokSeg.deltaChar + addDeltaChar);
			return new LexSegment(ts, lexReadStarts, lexReadEnds, startModes, startModeStackIds);
		}
	}

	static final class LexSnapshot {
		final LexSegment[] segments;
		final int[] segGlobalStarts;
		final int totalTokens;
		final int maxLookaheadSpan;
		final boolean reusable;

		LexSnapshot(LexSegment[] segments, int maxLookaheadSpan, boolean reusable) {
			this.segments = segments;
			this.segGlobalStarts = new int[segments.length];
			int sum = 0;
			for (int i = 0; i < segments.length; i++) {
				segGlobalStarts[i] = sum;
				sum += segments[i].tokSeg.length;
			}
			this.totalTokens = sum;
			this.maxLookaheadSpan = maxLookaheadSpan;
			this.reusable = reusable;
		}

		int findSeg(int idx) {
			int n = segments.length;
			if (n == 1) {
				return 0;
			}
			int lo = 0;
			int hi = n - 1;
			while (lo <= hi) {
				int mid = (lo + hi) >>> 1;
				int s = segGlobalStarts[mid];
				if (idx < s) {
					hi = mid - 1;
				}
				else if (idx >= s + segments[mid].tokSeg.length) {
					lo = mid + 1;
				}
				else {
					return mid;
				}
			}
			return n - 1;
		}

		int readStart(int idx) {
			int s = findSeg(idx);
			LexSegment seg = segments[s];
			return seg.lexReadStarts[seg.tokSeg.segOffset + (idx - segGlobalStarts[s])] + seg.tokSeg.deltaChar;
		}

		int readEnd(int idx) {
			int s = findSeg(idx);
			LexSegment seg = segments[s];
			return seg.lexReadEnds[seg.tokSeg.segOffset + (idx - segGlobalStarts[s])] + seg.tokSeg.deltaChar;
		}

		int startMode(int idx) {
			int s = findSeg(idx);
			LexSegment seg = segments[s];
			return seg.startModes[seg.tokSeg.segOffset + (idx - segGlobalStarts[s])] & 0xFFFF;
		}

		int startModeStackId(int idx) {
			int s = findSeg(idx);
			LexSegment seg = segments[s];
			return seg.startModeStackIds[seg.tokSeg.segOffset + (idx - segGlobalStarts[s])] & 0xFFFF;
		}

		void appendSlice(List<LexSegment> out, int fromIdx, int toExcl, int addDeltaChar) {
			if (fromIdx >= toExcl) {
				return;
			}
			int pos = fromIdx;
			while (pos < toExcl) {
				int s = findSeg(pos);
				LexSegment seg = segments[s];
				int segStart = segGlobalStarts[s];
				int localStart = pos - segStart;
				int avail = seg.tokSeg.length - localStart;
				int take = Math.min(avail, toExcl - pos);
				out.add(seg.slice(localStart, take, addDeltaChar));
				pos += take;
			}
		}
	}

	static LexSegment flattenSegments(LexSegment[] segs, int total) {
		int[] types = new int[total];
		int[] channels = new int[total];
		int[] starts = new int[total];
		int[] stops = new int[total];
		String[] explicitTexts = null;
		int[] readStarts = new int[total];
		int[] readEnds = new int[total];
		short[] modes = new short[total];
		short[] stacks = new short[total];
		int pos = 0;
		for (int s = 0; s < segs.length; s++) {
			LexSegment ls = segs[s];
			IncrementalTokenStream.TokenSegment ts = ls.tokSeg;
			int off = ts.segOffset;
			int len = ts.length;
			int dc = ts.deltaChar;
			for (int i = 0; i < len; i++, pos++) {
				int src = off + i;
				types[pos] = ts.types[src];
				channels[pos] = ts.channels[src];
				starts[pos] = ts.starts[src] >= 0 ? ts.starts[src] + dc : ts.starts[src];
				stops[pos] = ts.stops[src] >= 0 ? ts.stops[src] + dc : ts.stops[src];
				if (ts.explicitTexts != null && ts.explicitTexts[src] != null) {
					if (explicitTexts == null) {
						explicitTexts = new String[total];
					}
					explicitTexts[pos] = ts.explicitTexts[src];
				}
				readStarts[pos] = ls.lexReadStarts[src] + dc;
				readEnds[pos] = ls.lexReadEnds[src] + dc;
				modes[pos] = ls.startModes[src];
				stacks[pos] = ls.startModeStackIds[src];
			}
		}
		IncrementalTokenStream.TokenSegment flatTok = new IncrementalTokenStream.TokenSegment(
			types, channels, starts, stops, explicitTexts, 0, total, 0);
		return new LexSegment(flatTok, readStarts, readEnds, modes, stacks);
	}

	static final class LexBuf {
		int[] types;
		int[] channels;
		int[] starts;
		int[] stops;
		@Nullable String[] explicitTexts;
		int[] readStarts;
		int[] readEnds;
		short[] modes;
		short[] stacks;
		int count;

		LexBuf(int cap) {
			int c = Math.max(8, cap);
			types = new int[c];
			channels = new int[c];
			starts = new int[c];
			stops = new int[c];
			readStarts = new int[c];
			readEnds = new int[c];
			modes = new short[c];
			stacks = new short[c];
		}

		void add(@NotNull Token tok, int rStart, int rEnd, int mode, int stackId) {
			int i = count;
			if (i == types.length) {
				int nc = types.length + (types.length >>> 1) + 8;
				types = Arrays.copyOf(types, nc);
				channels = Arrays.copyOf(channels, nc);
				starts = Arrays.copyOf(starts, nc);
				stops = Arrays.copyOf(stops, nc);
				if (explicitTexts != null) {
					explicitTexts = Arrays.copyOf(explicitTexts, nc);
				}
				readStarts = Arrays.copyOf(readStarts, nc);
				readEnds = Arrays.copyOf(readEnds, nc);
				modes = Arrays.copyOf(modes, nc);
				stacks = Arrays.copyOf(stacks, nc);
			}
			count = i + 1;
			types[i] = tok.getType();
			channels[i] = tok.getChannel();
			starts[i] = tok.getStartIndex();
			stops[i] = tok.getStopIndex();
			String explicit = RuntimeTreeSupport.getExplicitTokenText(tok);
			if (explicit != null) {
				if (explicitTexts == null) {
					explicitTexts = new String[types.length];
				}
				explicitTexts[i] = explicit;
			}
			readStarts[i] = rStart;
			readEnds[i] = rEnd;
			modes[i] = (short) mode;
			stacks[i] = (short) stackId;
		}

		LexSegment toSegment() {
			IncrementalTokenStream.TokenSegment ts = new IncrementalTokenStream.TokenSegment(
				Arrays.copyOf(types, count),
				Arrays.copyOf(channels, count),
				Arrays.copyOf(starts, count),
				Arrays.copyOf(stops, count),
				explicitTexts != null ? Arrays.copyOf(explicitTexts, count) : null,
				0, count, 0);
			return new LexSegment(
				ts,
				Arrays.copyOf(readStarts, count),
				Arrays.copyOf(readEnds, count),
				Arrays.copyOf(modes, count),
				Arrays.copyOf(stacks, count));
		}
	}
}
