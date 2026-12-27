/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Clean-room runtime Hopcroft partition-refinement minimizer ({@code F01b}) for
 * large {@link FlatLexerTable} ASCII snapshots ({@code numNonTerminal > 128}).
 *
 * <p>Executes a strict Strip &rarr; Refine &rarr; Re-Partition &rarr; Recompute
 * pipeline in {@code O(M n log n)} time using primitive arrays only: strips
 * derived self-loop/sealed-exit bits, deduplicates identical-metadata terminal
 * states (keeping terminals strictly disjoint from non-terminals and treating
 * {@link FlatLexerTable#EDGE_MISS} and {@link FlatLexerTable#EDGE_ERROR} as
 * distinct sinks), compresses the 128-symbol ASCII alphabet, refines via
 * inverse-CSR Valmari-Lehtinen splits, pins {@code ds0} to {@code id = 1},
 * re-applies {@code B1} terminal ID partitioning, and recomputes
 * {@code selfMasks}, {@code FLAG_*_SELF_LOOP}, and {@code FLAG_SEALED_EXIT}.</p>
 *
 * @since 4.13.2.25
 */
final class FlatLexerHopcroftMinimizer {

	/** Non-terminal threshold above which runtime Hopcroft minimization activates. */
	static final int MINIMIZE_MIN_NON_TERMINAL = 128;

	/**
	 * Semantic metadata mask preserved across minimization; strips derived
	 * {@code FLAG_HAS_SELF_LOOP}, {@code FLAG_LF_SELF_LOOP},
	 * {@code FLAG_CR_SELF_LOOP}, and {@code FLAG_SEALED_EXIT}.
	 */
	static final int SEMANTIC_META_MASK = FlatLexerTable.META_TYPE_MASK
		| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)
		| (FlatLexerTable.META_CHANNEL_MASK << FlatLexerTable.META_CHANNEL_SHIFT)
		| FlatLexerTable.FLAG_EOF_ERROR;

	/**
	 * Minimized transition rows and the metadata recomputed for them.
	 */
	static final class Result {
		/**
		 * Minimized non-terminal transition rows.
		 */
		final short[] raw;
		/**
		 * Per-state metadata after minimization, including self-loop flags.
		 */
		final int[] meta;
		/**
		 * Self-loop masks recomputed for {@link #meta}.
		 */
		final long[] selfMasks;
		/**
		 * Number of non-terminal states in the minimized table.
		 */
		final int numNonTerminal;
		/**
		 * Total state count, including terminals.
		 */
		final int numStates;

		/**
		 * Stores the arrays returned by
		 * {@link FlatLexerHopcroftMinimizer#minimize(short[], int[], int, int)}.
		 *
		 * @param raw minimized non-terminal rows; not {@code null}
		 * @param meta minimized per-state metadata; not {@code null}
		 * @param selfMasks recomputed self-loop masks; not {@code null}
		 * @param numNonTerminal non-terminal state count
		 * @param numStates total state count, including terminals
		 */
		Result(@NotNull short[] raw, @NotNull int[] meta, @NotNull long[] selfMasks, int numNonTerminal, int numStates) {
			this.raw = raw;
			this.meta = meta;
			this.selfMasks = selfMasks;
			this.numNonTerminal = numNonTerminal;
			this.numStates = numStates;
		}
	}

	private FlatLexerHopcroftMinimizer() {
	}

	/**
	 * Minimizes the raw ASCII lexer transition table via Hopcroft partition
	 * refinement, or returns {@code null} when no non-terminal or terminal
	 * states can be merged.
	 *
	 * @param raw unminimized non-terminal transition rows ({@code (numNonTerminal + 1) << 7})
	 * @param meta unminimized per-state metadata ({@code numStates + 1})
	 * @param numNonTerminal number of non-terminal states ({@code 1..numNonTerminal})
	 * @param numStates total reachable states including terminals ({@code >= numNonTerminal})
	 * @return minimized snapshot arrays with recomputed self-loop metadata, or
	 *         {@code null} if already minimal
	 */
	@Nullable
	static Result minimize(@NotNull short[] raw, @NotNull int[] meta, int numNonTerminal, int numStates) {
		if (numNonTerminal < 1 || numStates < numNonTerminal || (numNonTerminal == 1 && numStates <= 2)) {
			return null;
		}
		final int numTerms = numStates - numNonTerminal;

		// Step 1: Strip derived self-loop/sealed-exit bits and deduplicate terminal classes.
		final int[] ntMeta = new int[numNonTerminal];
		for (int u = 0; u < numNonTerminal; u++) {
			ntMeta[u] = meta[u + 1] & SEMANTIC_META_MASK;
		}
		final int[] termGroupOf = new int[numTerms], termGroupMeta = new int[numTerms];
		final int numTermGroups = groupMaskedMeta(meta, numNonTerminal + 1, numTerms, termGroupOf, termGroupMeta);

		// Step 2: Compress 128 ASCII columns to M <= 128 symbols over normalized target IDs:
		// 0..N-1 non-terminals (0 == ds0), N == EDGE_ERROR, N+1 == EDGE_MISS, N+2.. merged terminals.
		final byte[] charToSym = new byte[128];
		final int[] repChar = new int[128];
		final int numSyms = compressAlphabet(raw, numNonTerminal, termGroupOf, charToSym, repChar);
		final int[] delta = new int[numNonTerminal * numSyms];
		for (int u = 0; u < numNonTerminal; u++) {
			for (int sym = 0, srcRow = (u + 1) << 7, dstRow = u * numSyms; sym < numSyms; sym++) {
				delta[dstRow + sym] = normTarget(raw[srcRow | repChar[sym]], numNonTerminal, termGroupOf);
			}
		}

		// Step 3: Build inverse-transition CSR graph and refine partition in O(M n log n).
		final int totalNodes = numNonTerminal + 2 + numTermGroups;
		final int[] blockOf = new int[totalNodes];
		final int numBlocks = refinePartition(ntMeta, numNonTerminal, numTermGroups, numSyms, delta, blockOf);
		final int minNumNonTerminal = numBlocks - (2 + numTermGroups);
		if (minNumNonTerminal == numNonTerminal && numTermGroups == numTerms) {
			return null;
		}

		// Step 4: Pin ds0 -> 1, re-apply B1 terminal partitioning, and recompute derived flags.
		return buildResult(ntMeta, termGroupMeta, numNonTerminal, numTermGroups, numSyms,
			charToSym, delta, blockOf, numBlocks, minNumNonTerminal);
	}

	private static int normTarget(short edge, int n, int[] termGroupOf) {
		if (edge > 0) {
			return edge - 1;
		}
		return edge == FlatLexerTable.EDGE_ERROR ? n
			: (edge == FlatLexerTable.EDGE_MISS ? n + 1 : n + 2 + termGroupOf[-edge - 2 - n]);
	}

	private static int compressAlphabet(short[] raw, int n, int[] termGroupOf, byte[] charToSym, int[] repChar) {
		final int[] colHash = new int[128];
		Arrays.fill(colHash, 1);
		for (int u = 0; u < n; u++) {
			int row = (u + 1) << 7;
			for (int c = 0; c < 128; c++) {
				colHash[c] = 31 * colHash[c] + normTarget(raw[row | c], n, termGroupOf);
			}
		}
		int numSyms = 0;
		for (int c = 0; c < 128; c++) {
			int h = colHash[c], found = -1;
			for (int s = 0; s < numSyms && found < 0; s++) {
				int rep = repChar[s];
				if (colHash[rep] == h) {
					boolean eq = true;
					for (int u = 0; u < n; u++) {
						int row = (u + 1) << 7;
						if (normTarget(raw[row | rep], n, termGroupOf) != normTarget(raw[row | c], n, termGroupOf)) {
							eq = false;
							break;
						}
					}
					if (eq) {
						found = s;
					}
				}
			}
			if (found < 0) {
				found = numSyms;
				repChar[numSyms++] = c;
			}
			charToSym[c] = (byte) found;
		}
		return numSyms;
	}

	private static int refinePartition(int[] ntMeta, int n, int numTermGroups, int numSyms, int[] delta, int[] blockOf) {
		final int totalNodes = n + 2 + numTermGroups;
		final int totalEdges = n * numSyms;

		// Inverse CSR: invStart[v]..invStart[v+1] holds packed (u << 7) | sym.
		final int[] invStart = new int[totalNodes + 1];
		for (int i = 0; i < totalEdges; i++) { invStart[delta[i] + 1]++; }
		for (int v = 0; v < totalNodes; v++) { invStart[v + 1] += invStart[v]; }
		final int[] invEdges = new int[totalEdges], invCursor = Arrays.copyOf(invStart, totalNodes);
		for (int u = 0; u < n; u++) {
			for (int sym = 0, row = u * numSyms, uShift = u << 7; sym < numSyms; sym++) {
				invEdges[invCursor[delta[row + sym]]++] = uShift | sym;
			}
		}

		final int[] elems = new int[totalNodes], loc = new int[totalNodes];
		final int[] first = new int[totalNodes], past = new int[totalNodes];
		final int initBlocks = initPartition(ntMeta, n, totalNodes, elems, loc, blockOf, first, past);

		// Seed worklist with every initial block with incoming edges except the heaviest one.
		final int[] worklist = new int[totalNodes], initInDeg = new int[initBlocks];
		int wlHead = 0, wlTail = 0, heaviestBlock = -1, maxInDeg = -1;
		for (int b = 0; b < initBlocks; b++) {
			int deg = 0;
			for (int i = first[b], end = past[b]; i < end; i++) {
				deg += invStart[elems[i] + 1] - invStart[elems[i]];
			}
			initInDeg[b] = deg;
			if (deg > maxInDeg) {
				maxInDeg = deg;
				heaviestBlock = b;
			}
		}
		for (int b = 0; b < initBlocks; b++) {
			if (b != heaviestBlock && initInDeg[b] > 0) {
				worklist[wlTail++] = b;
			}
		}

		final int[] symHead = new int[numSyms], touchedSyms = new int[numSyms];
		Arrays.fill(symHead, -1);
		final int[] edgeNext = new int[totalEdges], markCount = new int[totalNodes], touchedBlocks = new int[totalNodes];
		int numBlocks = initBlocks;
		while (wlHead < wlTail) {
			int splitter = worklist[wlHead++], touchedSymCount = 0;
			for (int i = first[splitter], end = past[splitter]; i < end; i++) {
				for (int v = elems[i], e = invStart[v], eEnd = invStart[v + 1]; e < eEnd; e++) {
					int sym = invEdges[e] & 0x7F, head = symHead[sym];
					if (head == -1) {
						touchedSyms[touchedSymCount++] = sym;
					}
					edgeNext[e] = head;
					symHead[sym] = e;
				}
			}
			for (int s = 0; s < touchedSymCount; s++) {
				int sym = touchedSyms[s], touchedCount = 0;
				for (int e = symHead[sym]; e != -1; e = edgeNext[e]) {
					int u = invEdges[e] >>> 7, b = blockOf[u], mc = markCount[b];
					if (mc == 0) {
						touchedBlocks[touchedCount++] = b;
					}
					int posU = loc[u], dst = first[b] + mc;
					if (posU != dst) {
						int other = elems[dst];
						elems[dst] = u;
						elems[posU] = other;
						loc[u] = dst;
						loc[other] = posU;
					}
					markCount[b] = mc + 1;
				}
				symHead[sym] = -1;
				for (int t = 0; t < touchedCount; t++) {
					int b = touchedBlocks[t], mc = markCount[b];
					markCount[b] = 0;
					int f = first[b], p = past[b], size = p - f;
					if (mc < size) {
						int newBlock = numBlocks++;
						int newF, newP;
						if (mc <= size - mc) {
							newF = f;
							newP = f + mc;
							first[b] = newP;
						}
						else {
							newF = f + mc;
							newP = p;
							past[b] = newF;
						}
						first[newBlock] = newF;
						past[newBlock] = newP;
						for (int k = newF; k < newP; k++) {
							blockOf[elems[k]] = newBlock;
						}
						worklist[wlTail++] = newBlock;
					}
				}
			}
		}
		return numBlocks;
	}

	private static int initPartition(int[] ntMeta, int n, int totalNodes,
									 int[] elems, int[] loc, int[] blockOf, int[] first, int[] past)
	{
		int[] initGroup = new int[n];
		int numNtGroups = groupMaskedMeta(ntMeta, 0, n, initGroup, null);
		int[] groupSize = new int[numNtGroups], cursor = new int[numNtGroups];
		for (int u = 0; u < n; u++) {
			groupSize[initGroup[u]]++;
		}
		int offset = 0;
		for (int g = 0; g < numNtGroups; g++) {
			first[g] = cursor[g] = offset;
			past[g] = (offset += groupSize[g]);
		}
		for (int u = 0; u < n; u++) {
			int g = initGroup[u], pos = cursor[g]++;
			elems[pos] = u;
			loc[u] = pos;
			blockOf[u] = g;
		}
		int b = numNtGroups;
		for (int v = n; v < totalNodes; v++, b++) {
			elems[offset] = v;
			loc[v] = offset;
			blockOf[v] = b;
			first[b] = offset;
			past[b] = ++offset;
		}
		return b;
	}

	private static Result buildResult(int[] ntMeta, int[] termGroupMeta, int n, int numTermGroups, int numSyms,
									  byte[] charToSym, int[] delta, int[] blockOf, int numBlocks, int minN)
	{
		final int[] blockToNewId = new int[numBlocks], repOfNewId = new int[minN + 1];
		blockToNewId[blockOf[0]] = 1;
		repOfNewId[1] = 0;
		int nextNtId = 2;
		for (int u = 1; u < n; u++) {
			int b = blockOf[u];
			if (blockToNewId[b] == 0) {
				int nid = nextNtId++;
				blockToNewId[b] = nid;
				repOfNewId[nid] = u;
			}
		}
		assert nextNtId - 1 == minN;

		final int minNumStates = minN + numTermGroups;
		final int[] minMeta = new int[minNumStates + 1];
		for (int id = 1; id <= minN; id++) {
			minMeta[id] = ntMeta[repOfNewId[id]];
		}
		System.arraycopy(termGroupMeta, 0, minMeta, minN + 1, numTermGroups);

		final short[] minRaw = new short[(minN + 1) << 7];
		final long[] minSelfMasks = new long[(minN + 1) << 1];
		for (int id = 1; id <= minN; id++) {
			int repRow = repOfNewId[id] * numSyms, dstRow = id << 7;
			long lo = 0L, hi = 0L;
			boolean lfLoop = false, crLoop = false, allNonSelfError = true;
			for (int c = 0; c < 128; c++) {
				int target = delta[repRow + (charToSym[c] & 0xFF)];
				short edge = target < n ? (short) blockToNewId[blockOf[target]]
					: (target == n ? FlatLexerTable.EDGE_ERROR
					: (target == n + 1 ? FlatLexerTable.EDGE_MISS
					: (short) -(minN + 2 + (target - n - 2))));
				minRaw[dstRow | c] = edge;
				if (edge == id) {
					if (c == '\n') { lfLoop = true; }
					else if (c == '\r') { crLoop = true; }
					else if (c < 64) { lo |= 1L << c; }
					else { hi |= 1L << (c - 64); }
				}
				else if (edge != FlatLexerTable.EDGE_ERROR) {
					allNonSelfError = false;
				}
			}
			minSelfMasks[id << 1] = lo;
			minSelfMasks[(id << 1) | 1] = hi;
			int m = minMeta[id];
			if ((lo | hi) != 0L || lfLoop || crLoop) {
				m |= FlatLexerTable.FLAG_HAS_SELF_LOOP
					| (lfLoop ? FlatLexerTable.FLAG_LF_SELF_LOOP : 0)
					| (crLoop ? FlatLexerTable.FLAG_CR_SELF_LOOP : 0);
				int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
				if (kind != FlatLexerTable.KIND_NONE && kind != FlatLexerTable.KIND_SLOW
						&& (m & FlatLexerTable.FLAG_EOF_ERROR) != 0 && !lfLoop && !crLoop && allNonSelfError) {
					m |= FlatLexerTable.FLAG_SEALED_EXIT;
				}
			}
			minMeta[id] = m;
		}
		return new Result(minRaw, minMeta, minSelfMasks, minN, minNumStates);
	}

	private static int groupMaskedMeta(int[] meta, int start, int count, int[] groupOf, @Nullable int[] repVal) {
		if (count == 0) {
			return 0;
		}
		int cap = 16;
		while (cap < (count << 1)) {
			cap <<= 1;
		}
		int[] keys = new int[cap], vals = new int[cap];
		int mask = cap - 1, groups = 0;
		for (int i = 0; i < count; i++) {
			int key = meta[start + i] & SEMANTIC_META_MASK;
			int slot = (key * 0x9E3779B9) & mask;
			while (true) {
				int v = vals[slot];
				if (v == 0) {
					keys[slot] = key;
					vals[slot] = groups + 1;
					if (repVal != null) {
						repVal[groups] = key;
					}
					groupOf[i] = groups++;
					break;
				}
				if (keys[slot] == key) {
					groupOf[i] = v - 1;
					break;
				}
				slot = (slot + 1) & mask;
			}
		}
		return groups;
	}
}
