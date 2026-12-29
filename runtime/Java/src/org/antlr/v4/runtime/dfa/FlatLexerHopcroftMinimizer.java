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

	/** Temporary initial-partition discriminator bit for BMP non-ASCII self-loop proofs (stripped before output). */
	private static final int NON_ASCII_DISC_BIT = 1 << 28;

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
		 * Optional minimized BMP non-ASCII self-loop proof flags indexed {@code 1..numNonTerminal}.
		 */
		@Nullable
		final boolean[] nonAsciiSelfLoops;
		/**
		 * Optional minimized non-ASCII minterm rows ({@code (minN + 1) * numMinterms}) when {@code numMinterms > 0}.
		 */
		@Nullable
		final short[] rawHi;

		Result(@NotNull short[] raw, @NotNull int[] meta, @NotNull long[] selfMasks, int numNonTerminal, int numStates) {
			this(raw, meta, selfMasks, numNonTerminal, numStates, null, null);
		}

		Result(@NotNull short[] raw, @NotNull int[] meta, @NotNull long[] selfMasks,
			   int numNonTerminal, int numStates, @Nullable boolean[] nonAsciiSelfLoops, @Nullable short[] rawHi)
		{
			this.raw = raw;
			this.meta = meta;
			this.selfMasks = selfMasks;
			this.numNonTerminal = numNonTerminal;
			this.numStates = numStates;
			this.nonAsciiSelfLoops = nonAsciiSelfLoops;
			this.rawHi = rawHi;
		}
	}

	private FlatLexerHopcroftMinimizer() {
	}

	@Nullable
	static Result minimize(@NotNull short[] raw, @NotNull int[] meta, int numNonTerminal, int numStates) {
		return minimize(raw, meta, numNonTerminal, numStates, null, null, 0);
	}

	@Nullable
	static Result minimize(@NotNull short[] raw,
						   @NotNull int[] meta,
						   int numNonTerminal,
						   int numStates,
						   @Nullable boolean[] nonAsciiSelfLoops)
	{
		return minimize(raw, meta, numNonTerminal, numStates, nonAsciiSelfLoops, null, 0);
	}

	/**
	 * Minimizes the raw ASCII plus optional non-ASCII minterm lexer transition
	 * table via 16-bit inverse-CSR Hopcroft partition refinement, preserving
	 * distinct {@code nonAsciiSelfLoops} proofs and recomputing derived flags.
	 */
	@Nullable
	static Result minimize(@NotNull short[] raw,
						   @NotNull int[] meta,
						   int numNonTerminal,
						   int numStates,
						   @Nullable boolean[] nonAsciiSelfLoops,
						   @Nullable short[] rawHi,
						   int numMinterms)
	{
		if (numNonTerminal < 1 || numStates < numNonTerminal || (numNonTerminal == 1 && numStates <= 2)) {
			return null;
		}
		final int hiCols = (rawHi != null && numMinterms > 0) ? numMinterms : 0;
		final int numTerms = numStates - numNonTerminal;

		// Step 1: Strip derived self-loop/sealed-exit bits and deduplicate terminal classes.
		final int[] ntMeta = new int[numNonTerminal];
		for (int u = 0; u < numNonTerminal; u++) {
			int m = meta[u + 1] & SEMANTIC_META_MASK;
			if (nonAsciiSelfLoops != null && (u + 1) < nonAsciiSelfLoops.length && nonAsciiSelfLoops[u + 1]) {
				m |= NON_ASCII_DISC_BIT;
			}
			ntMeta[u] = m;
		}
		final int[] termGroupOf = new int[numTerms], termGroupMeta = new int[numTerms];
		final int numTermGroups = groupMaskedMeta(
			meta, numNonTerminal + 1, numTerms, termGroupOf, termGroupMeta, SEMANTIC_META_MASK);

		// Step 2: Compress 128 + hiCols columns to M <= 128 + hiCols symbols (<= 65536).
		final short[] charToSym = new short[128];
		final short[] mintermToSym = hiCols > 0 ? new short[hiCols] : null;
		final int[] repCol = new int[128 + hiCols];
		final int numSyms = compressAlphabet(raw, rawHi, hiCols, numNonTerminal, termGroupOf, charToSym, mintermToSym, repCol);
		final int[] delta = new int[numNonTerminal * numSyms];
		for (int u = 0; u < numNonTerminal; u++) {
			int asciiRow = (u + 1) << 7;
			int hiRow = hiCols > 0 ? (u + 1) * hiCols : 0;
			int dstRow = u * numSyms;
			for (int sym = 0; sym < numSyms; sym++) {
				int col = repCol[sym];
				short edge = col < 128 ? raw[asciiRow | col] : rawHi[hiRow + (col - 128)];
				delta[dstRow + sym] = normTarget(edge, numNonTerminal, termGroupOf);
			}
		}

		// Step 3: Build 16-bit inverse-transition CSR graph and refine partition in O(M n log n).
		final int totalNodes = numNonTerminal + 2 + numTermGroups;
		final int[] blockOf = new int[totalNodes];
		final int numBlocks = refinePartition(ntMeta, numNonTerminal, numTermGroups, numSyms, delta, blockOf);
		final int minNumNonTerminal = numBlocks - (2 + numTermGroups);
		if (minNumNonTerminal == numNonTerminal && numTermGroups == numTerms) {
			return null;
		}

		// Step 4: Pin ds0 -> 1, re-apply B1 terminal partitioning, and recompute derived flags + rawHi.
		return buildResult(ntMeta, termGroupMeta, numNonTerminal, numTermGroups, numSyms,
			charToSym, mintermToSym, hiCols, delta, blockOf, numBlocks, minNumNonTerminal, nonAsciiSelfLoops != null);
	}

	private static int normTarget(short edge, int n, int[] termGroupOf) {
		if (edge > 0) {
			return edge - 1;
		}
		return edge == FlatLexerTable.EDGE_ERROR ? n
			: (edge == FlatLexerTable.EDGE_MISS ? n + 1 : n + 2 + termGroupOf[-edge - 2 - n]);
	}

	private static int compressAlphabet(short[] raw, @Nullable short[] rawHi, int hiCols, int n,
										int[] termGroupOf, short[] charToSym,
										@Nullable short[] mintermToSym, int[] repCol)
	{
		final int totalCols = 128 + hiCols;
		final int[] colHash = new int[totalCols];
		Arrays.fill(colHash, 1);
		for (int u = 0; u < n; u++) {
			int row = (u + 1) << 7;
			for (int c = 0; c < 128; c++) {
				colHash[c] = 31 * colHash[c] + normTarget(raw[row | c], n, termGroupOf);
			}
			if (hiCols > 0) {
				int hiRow = (u + 1) * hiCols;
				for (int m = 0; m < hiCols; m++) {
					colHash[128 + m] = 31 * colHash[128 + m] + normTarget(rawHi[hiRow + m], n, termGroupOf);
				}
			}
		}
		int numSyms = 0;
		for (int col = 0; col < totalCols; col++) {
			int h = colHash[col], found = -1;
			for (int s = 0; s < numSyms && found < 0; s++) {
				int rep = repCol[s];
				if (colHash[rep] == h && colsEqual(raw, rawHi, hiCols, n, termGroupOf, rep, col)) {
					found = s;
				}
			}
			if (found < 0) {
				found = numSyms;
				repCol[numSyms++] = col;
			}
			if (col < 128) {
				charToSym[col] = (short) found;
			}
			else {
				mintermToSym[col - 128] = (short) found;
			}
		}
		return numSyms;
	}

	private static boolean colsEqual(short[] raw, @Nullable short[] rawHi, int hiCols, int n,
									 int[] termGroupOf, int colA, int colB)
	{
		for (int u = 0; u < n; u++) {
			short eA = colA < 128 ? raw[((u + 1) << 7) | colA] : rawHi[(u + 1) * hiCols + (colA - 128)];
			short eB = colB < 128 ? raw[((u + 1) << 7) | colB] : rawHi[(u + 1) * hiCols + (colB - 128)];
			if (normTarget(eA, n, termGroupOf) != normTarget(eB, n, termGroupOf)) {
				return false;
			}
		}
		return true;
	}

	private static int refinePartition(int[] ntMeta, int n, int numTermGroups, int numSyms, int[] delta, int[] blockOf) {
		final int totalNodes = n + 2 + numTermGroups;
		final int totalEdges = n * numSyms;

		// 16-bit Inverse CSR: invStart[v]..invStart[v+1] holds packed (u << 16) | sym (u < 4096, sym < 65536).
		final int[] invStart = new int[totalNodes + 1];
		for (int i = 0; i < totalEdges; i++) { invStart[delta[i] + 1]++; }
		for (int v = 0; v < totalNodes; v++) { invStart[v + 1] += invStart[v]; }
		final int[] invEdges = new int[totalEdges], invCursor = Arrays.copyOf(invStart, totalNodes);
		for (int u = 0; u < n; u++) {
			for (int sym = 0, row = u * numSyms, uShift = u << 16; sym < numSyms; sym++) {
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
					int sym = invEdges[e] & 0xFFFF, head = symHead[sym];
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
					int u = invEdges[e] >>> 16, b = blockOf[u], mc = markCount[b];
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
		int numNtGroups = groupMaskedMeta(ntMeta, 0, n, initGroup, null, SEMANTIC_META_MASK | NON_ASCII_DISC_BIT);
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
									  short[] charToSym, @Nullable short[] mintermToSym, int hiCols,
									  int[] delta, int[] blockOf, int numBlocks, int minN,
									  boolean trackNonAscii)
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
		final boolean[] minNonAscii = trackNonAscii ? new boolean[minN + 1] : null;
		for (int id = 1; id <= minN; id++) {
			int rawM = ntMeta[repOfNewId[id]];
			minMeta[id] = rawM & SEMANTIC_META_MASK;
			if (minNonAscii != null && (rawM & NON_ASCII_DISC_BIT) != 0) {
				minNonAscii[id] = true;
			}
		}
		System.arraycopy(termGroupMeta, 0, minMeta, minN + 1, numTermGroups);

		final short[] minRaw = new short[(minN + 1) << 7];
		final short[] minRawHi = hiCols > 0 ? new short[(minN + 1) * hiCols] : null;
		final long[] minSelfMasks = new long[(minN + 1) << 1];
		for (int id = 1; id <= minN; id++) {
			int repRow = repOfNewId[id] * numSyms, dstRow = id << 7;
			long lo = 0L, hi = 0L;
			boolean lfLoop = false, crLoop = false, allNonSelfError = true;
			for (int c = 0; c < 128; c++) {
				int target = delta[repRow + (charToSym[c] & 0xFFFF)];
				short edge = decodeNormEdge(target, n, minN, blockOf, blockToNewId);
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
			if (minRawHi != null) {
				int dstHiRow = id * hiCols;
				for (int m = 0; m < hiCols; m++) {
					int target = delta[repRow + (mintermToSym[m] & 0xFFFF)];
					short edge = decodeNormEdge(target, n, minN, blockOf, blockToNewId);
					minRawHi[dstHiRow + m] = edge;
					if (edge != FlatLexerTable.EDGE_ERROR) {
						allNonSelfError = false;
					}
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
		return new Result(minRaw, minMeta, minSelfMasks, minN, minNumStates, minNonAscii, minRawHi);
	}

	private static short decodeNormEdge(int target, int n, int minN, int[] blockOf, int[] blockToNewId) {
		return target < n ? (short) blockToNewId[blockOf[target]]
			: (target == n ? FlatLexerTable.EDGE_ERROR
			: (target == n + 1 ? FlatLexerTable.EDGE_MISS
			: (short) -(minN + 2 + (target - n - 2))));
	}

	private static int groupMaskedMeta(int[] meta, int start, int count, int[] groupOf,
									   @Nullable int[] repVal, int maskBits)
	{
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
			int key = meta[start + i] & maskBits;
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
