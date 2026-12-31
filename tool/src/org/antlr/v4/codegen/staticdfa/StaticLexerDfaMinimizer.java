/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Clean-room tool-side Hopcroft partition-refinement minimizer for opt-in
 * {@code -static-lexer-dfa} ASCII tables ({@code EF9}).
 *
 * <p>Distinguishes full accepting state signatures
 * {@code (metaWord, actionExecutorSignature, nonAsciiEdgeSignature)} in the
 * initial partition so states with distinct mode commands (e.g.,
 * {@code pushMode(M1)} vs {@code pushMode(M2)}) or non-ASCII behavior never
 * merge, and preserves start state {@code 1} at ID {@code 1} while
 * partitioning non-terminal and terminal states cleanly.</p>
 */
final class StaticLexerDfaMinimizer {

	private static final int ALPHA = 128;

	private StaticLexerDfaMinimizer() {
	}

	static final class Result {
		final short[] raw;
		final int[] meta;
		final boolean[] nonAsciiAllError;
		final int numNonTerminal;
		final int numStates;
		final int[] stateRemap;

		Result(short[] raw, int[] meta, boolean[] nonAsciiAllError, int numNonTerminal, int numStates, int[] stateRemap) {
			this.raw = raw;
			this.meta = meta;
			this.nonAsciiAllError = nonAsciiAllError;
			this.numNonTerminal = numNonTerminal;
			this.numStates = numStates;
			this.stateRemap = stateRemap;
		}
	}

	private static int[] identityRemap(int numStates) {
		int[] id = new int[numStates + 1];
		for (int i = 1; i <= numStates; i++) {
			id[i] = i;
		}
		return id;
	}

	/**
	 * Minimizes an AOT ASCII lexer DFA over {@code 1..numStates} where
	 * {@code 1..numNonTerminal} have transition rows in {@code raw} and
	 * {@code numNonTerminal+1..numStates} are terminal accept states.
	 *
	 * @param raw raw transition matrix {@code [(numNonTerminal + 1) << 7]}
	 * @param meta per-state metadata {@code [numStates + 1]}
	 * @param actionSig per-state opaque action-executor signature (prevents merging distinct mode actions)
	 * @param nonAsciiAllError per-non-terminal proof that all non-ASCII code points transition to ERROR
	 * @param numNonTerminal number of non-terminal states
	 * @param numStates total state count (non-terminal + terminal)
	 * @return minimized result (always non-null; returns equivalent compacted tables)
	 */
	static Result minimize(short[] raw,
						   int[] meta,
						   int[] actionSig,
						   boolean[] nonAsciiAllError,
						   int numNonTerminal,
						   int numStates)
	{
		if (numNonTerminal <= 2) {
			return new Result(raw, meta, nonAsciiAllError, numNonTerminal, numStates, identityRemap(numStates));
		}

		// 1. Canonicalize identical terminal states by (meta, actionSig)
		int numTerm = numStates - numNonTerminal;
		int[] termRemap = new int[numStates + 1];
		int[] uniqTermMeta = new int[numTerm + 1];
		int uniqTermCount = 0;
		if (numTerm > 0) {
			Map<Long, Integer> termMap = new HashMap<Long, Integer>(numTerm * 2);
			for (int t = numNonTerminal + 1; t <= numStates; t++) {
				long key = (((long) meta[t]) << 32) | (actionSig[t] & 0xFFFFFFFFL);
				Integer existing = termMap.get(key);
				if (existing == null) {
					int nt = ++uniqTermCount;
					termMap.put(key, Integer.valueOf(nt));
					uniqTermMeta[nt] = meta[t];
					termRemap[t] = nt;
				}
				else {
					termRemap[t] = existing.intValue();
				}
			}
		}

		// 2. Build active symbol classes over 0..127 (identical columns collapsed for faster refinement)
		int[] colHash = new int[ALPHA];
		Arrays.fill(colHash, 1);
		for (int s = 1; s <= numNonTerminal; s++) {
			int row = s << 7;
			for (int c = 0; c < ALPHA; c++) {
				int e = raw[row | c];
				int norm = e <= -2 ? -(termRemap[-e - 1] + 1) : e;
				colHash[c] = 31 * colHash[c] + norm;
			}
		}
		int[] symToChar = new int[ALPHA];
		int numSyms = 0;
		for (int c = 0; c < ALPHA; c++) {
			int h = colHash[c];
			int found = -1;
			for (int k = 0; k < numSyms; k++) {
				if (colHash[symToChar[k]] == h && colsEqual(raw, termRemap, numNonTerminal, symToChar[k], c)) {
					found = k;
					break;
				}
			}
			if (found < 0) {
				symToChar[numSyms++] = c;
			}
		}

		// 3. Initial partition of non-terminal states 1..numNonTerminal:
		//    group by (meta[s], actionSig[s], nonAsciiAllError[s], sink/terminal/miss pattern)
		int[] blockOf = new int[numNonTerminal + 1];
		Map<String, Integer> initGroups = new HashMap<String, Integer>(numNonTerminal * 2);
		int numBlocks = 0;
		for (int s = 1; s <= numNonTerminal; s++) {
			StringBuilder key = new StringBuilder(32);
			key.append(meta[s]).append(':').append(actionSig[s]).append(':').append(nonAsciiAllError[s] ? '1' : '0');
			int row = s << 7;
			for (int k = 0; k < numSyms; k++) {
				int e = raw[row | symToChar[k]];
				if (e <= 0) {
					int norm = e <= -2 ? -(termRemap[-e - 1] + 1) : e;
					key.append(',').append(k).append('=').append(norm);
				}
			}
			String ks = key.toString();
			Integer bid = initGroups.get(ks);
			if (bid == null) {
				bid = Integer.valueOf(numBlocks++);
				initGroups.put(ks, bid);
			}
			blockOf[s] = bid.intValue();
		}

		if (numBlocks == numNonTerminal && uniqTermCount == numTerm) {
			return new Result(raw, meta, nonAsciiAllError, numNonTerminal, numStates, identityRemap(numStates));
		}

		// 4. Build inverse CSR for positive transitions (target v -> packed (u << 16) | sym)
		int[] invCount = new int[numNonTerminal + 1];
		int totalPos = 0;
		for (int u = 1; u <= numNonTerminal; u++) {
			int row = u << 7;
			for (int k = 0; k < numSyms; k++) {
				int v = raw[row | symToChar[k]];
				if (v > 0) {
					invCount[v]++;
					totalPos++;
				}
			}
		}
		int[] invHead = new int[numNonTerminal + 2];
		for (int v = 1; v <= numNonTerminal; v++) {
			invHead[v + 1] = invHead[v] + invCount[v];
		}
		int[] invCursor = Arrays.copyOf(invHead, numNonTerminal + 1);
		int[] invEdges = new int[totalPos];
		for (int u = 1; u <= numNonTerminal; u++) {
			int row = u << 7;
			for (int k = 0; k < numSyms; k++) {
				int v = raw[row | symToChar[k]];
				if (v > 0) {
					invEdges[invCursor[v]++] = (u << 16) | k;
				}
			}
		}

		// 5. Partition representation + Hopcroft worklist refinement
		int[] elems = new int[numNonTerminal];
		int[] posInElems = new int[numNonTerminal + 1];
		int[] blockStart = new int[numNonTerminal + 1];
		int[] blockEnd = new int[numNonTerminal + 1];
		int[] bCnt = new int[numBlocks];
		for (int s = 1; s <= numNonTerminal; s++) {
			bCnt[blockOf[s]]++;
		}
		int off = 0;
		for (int b = 0; b < numBlocks; b++) {
			blockStart[b] = off;
			off += bCnt[b];
			blockEnd[b] = off;
			bCnt[b] = blockStart[b];
		}
		for (int s = 1; s <= numNonTerminal; s++) {
			int p = bCnt[blockOf[s]]++;
			elems[p] = s;
			posInElems[s] = p;
		}

		int[] worklist = new int[numNonTerminal + 2];
		boolean[] inWorklist = new boolean[numNonTerminal + 1];
		int wlHead = 0;
		int wlTail = 0;
		for (int b = 0; b < numBlocks; b++) {
			worklist[wlTail++] = b;
			inWorklist[b] = true;
		}

		int[] symTouchHead = new int[numSyms];
		Arrays.fill(symTouchHead, -1);
		int[] symNext = new int[Math.max(16, totalPos + 1)];
		int[] symSource = new int[Math.max(16, totalPos + 1)];
		int[] touchedSyms = new int[numSyms];

		int[] splitCount = new int[numNonTerminal + 1];
		int[] touchedBlocks = new int[numNonTerminal + 1];

		while (wlHead != wlTail) {
			int splitter = worklist[wlHead++];
			if (wlHead == worklist.length) {
				wlHead = 0;
			}
			inWorklist[splitter] = false;

			int touchedSymCount = 0;
			int edgeIdx = 0;
			for (int idx = blockStart[splitter], end = blockEnd[splitter]; idx < end; idx++) {
				int v = elems[idx];
				for (int e = invHead[v], eEnd = invHead[v + 1]; e < eEnd; e++) {
					int packed = invEdges[e];
					int u = packed >>> 16;
					int sym = packed & 0xFFFF;
					if (symTouchHead[sym] == -1) {
						touchedSyms[touchedSymCount++] = sym;
					}
					if (edgeIdx >= symNext.length) {
						int nextLen = symNext.length << 1;
						symNext = Arrays.copyOf(symNext, nextLen);
						symSource = Arrays.copyOf(symSource, nextLen);
					}
					symSource[edgeIdx] = u;
					symNext[edgeIdx] = symTouchHead[sym];
					symTouchHead[sym] = edgeIdx++;
				}
			}

			for (int ts = 0; ts < touchedSymCount; ts++) {
				int sym = touchedSyms[ts];
				int touchedBlockCount = 0;
				for (int node = symTouchHead[sym]; node != -1; node = symNext[node]) {
					int u = symSource[node];
					int b = blockOf[u];
					if (splitCount[b] == 0) {
						touchedBlocks[touchedBlockCount++] = b;
					}
					int p = posInElems[u];
					int swapPos = blockStart[b] + splitCount[b];
					if (p != swapPos) {
						int other = elems[swapPos];
						elems[swapPos] = u;
						elems[p] = other;
						posInElems[u] = swapPos;
						posInElems[other] = p;
					}
					splitCount[b]++;
				}
				symTouchHead[sym] = -1;

				for (int tb = 0; tb < touchedBlockCount; tb++) {
					int b = touchedBlocks[tb];
					int cnt = splitCount[b];
					splitCount[b] = 0;
					int bSize = blockEnd[b] - blockStart[b];
					if (cnt > 0 && cnt < bSize) {
						int newB = numBlocks++;
						int oldStart = blockStart[b];
						int mid = oldStart + cnt;
						if (cnt <= bSize - cnt) {
							blockStart[newB] = oldStart;
							blockEnd[newB] = mid;
							blockStart[b] = mid;
						}
						else {
							blockStart[newB] = mid;
							blockEnd[newB] = blockEnd[b];
							blockEnd[b] = mid;
						}
						for (int k = blockStart[newB], ke = blockEnd[newB]; k < ke; k++) {
							blockOf[elems[k]] = newB;
						}
						if (inWorklist[b]) {
							worklist[wlTail++] = newB;
							if (wlTail == worklist.length) wlTail = 0;
							inWorklist[newB] = true;
						}
						else {
							int smaller = (blockEnd[newB] - blockStart[newB]) <= (blockEnd[b] - blockStart[b]) ? newB : b;
							worklist[wlTail++] = smaller;
							if (wlTail == worklist.length) wlTail = 0;
							inWorklist[smaller] = true;
						}
					}
				}
			}
		}

		if (numBlocks == numNonTerminal && uniqTermCount == numTerm) {
			return new Result(raw, meta, nonAsciiAllError, numNonTerminal, numStates, identityRemap(numStates));
		}

		// 6. Remap blocks ensuring start state 1 maps to new ID 1
		int[] blockToNewId = new int[numBlocks];
		int startBlock = blockOf[1];
		blockToNewId[startBlock] = 1;
		int nextId = 2;
		for (int b = 0; b < numBlocks; b++) {
			if (b != startBlock) {
				blockToNewId[b] = nextId++;
			}
		}

		int newNonTerm = numBlocks;
		int newTotal = newNonTerm + uniqTermCount;
		int[] stateRemap = new int[numStates + 1];
		for (int s = 1; s <= numNonTerminal; s++) {
			stateRemap[s] = blockToNewId[blockOf[s]];
		}
		for (int t = numNonTerminal + 1; t <= numStates; t++) {
			stateRemap[t] = newNonTerm + termRemap[t];
		}
		short[] newRaw = new short[(newNonTerm + 1) << 7];
		int[] newMeta = new int[newTotal + 1];
		boolean[] newNonAsciiErr = new boolean[newNonTerm + 1];
		for (int b = 0; b < numBlocks; b++) {
			int rep = elems[blockStart[b]];
			int newId = blockToNewId[b];
			newMeta[newId] = meta[rep];
			newNonAsciiErr[newId] = nonAsciiAllError[rep];
			int srcRow = rep << 7;
			int dstRow = newId << 7;
			for (int c = 0; c < ALPHA; c++) {
				int e = raw[srcRow | c];
				if (e > 0) {
					newRaw[dstRow | c] = (short) blockToNewId[blockOf[e]];
				}
				else if (e <= -2) {
					int newT = newNonTerm + termRemap[-e - 1];
					newRaw[dstRow | c] = (short) -(newT + 1);
				}
				else {
					newRaw[dstRow | c] = (short) e;
				}
			}
		}
		for (int t = 1; t <= uniqTermCount; t++) {
			newMeta[newNonTerm + t] = uniqTermMeta[t];
		}
		return new Result(newRaw, newMeta, newNonAsciiErr, newNonTerm, newTotal, stateRemap);
	}

	private static boolean colsEqual(short[] raw, int[] termRemap, int numNonTerminal, int c1, int c2) {
		for (int s = 1; s <= numNonTerminal; s++) {
			int row = s << 7;
			int e1 = raw[row | c1];
			int e2 = raw[row | c2];
			int n1 = e1 <= -2 ? -(termRemap[-e1 - 1] + 1) : e1;
			int n2 = e2 <= -2 ? -(termRemap[-e2 - 1] + 1) : e2;
			if (n1 != n2) {
				return false;
			}
		}
		return true;
	}
}
