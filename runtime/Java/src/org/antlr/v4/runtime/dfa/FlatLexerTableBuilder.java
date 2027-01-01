/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Cold-path snapshot builder for {@link FlatLexerTable}.
 *
 * <p>Separated from {@link FlatLexerTable} so the hot scanner stays compact and
 * single-responsibility while construction performs BFS reachability,
 * static EOF-error proof, 1-char start dispatch specialization, and adaptive
 * direct-{@code byte[]} ({@code <= 126} states) vs equivalence-class
 * {@code short[]} ({@code > 126} states) compaction.</p>
 */
final class FlatLexerTableBuilder {

	/** Maximum state count eligible for uncompressed 128-wide signed {@code byte[]} transitions. */
	static final int DIRECT_BYTE_MAX_STATES = 126;

	/**
	 * Maximum lexer ATN rule count eligible for uncompressed {@code byte[]}
	 * transitions so large lexers (e.g. Java) select compressed {@code short[]}
	 * tables from their very first build instead of flipping from
	 * {@code walkDirect} to {@code walkCompressed} and triggering a HotSpot C2
	 * uncommon-trap deoptimization mid-run.
	 */
	static final int DIRECT_BYTE_MAX_ATN_RULES = 48;

	/** Maximum lexer ATN state count eligible for uncompressed {@code byte[]} transitions. */
	static final int DIRECT_BYTE_MAX_ATN_STATES = 512;

	/** Maximum token type encodable in 10-bit compact {@code type + 1} field ({@code 1..1022}). */
	static final int MAX_COMPACT_PLAIN_TYPE = 1022;

	private FlatLexerTableBuilder() {
	}

	/**
	 * Pair of a compiled immutable {@link FlatLexerTable} and its optional
	 * identity-bound {@code EF8} {@link FlatLexerNonAsciiWalker.NonAsciiSidecar}.
	 */
	static final class BuildResult {
		@NotNull final FlatLexerTable table;
		@Nullable final Object nonAsciiSidecar;

		BuildResult(@NotNull FlatLexerTable table, @Nullable Object nonAsciiSidecar) {
			this.table = table;
			this.nonAsciiSidecar = nonAsciiSidecar;
		}
	}

	/**
	 * Snapshots all reachable ASCII (and any materialized non-ASCII minterm)
	 * states of lexer mode {@code dfa} rooted at {@code ds0} into an immutable
	 * {@link FlatLexerTable}, or returns {@code null} when ineligible.
	 */
	@Nullable
	static FlatLexerTable build(@NotNull DFA dfa,
								@NotNull DFAState ds0,
								int epoch,
								int startEdgeTick)
	{
		BuildResult res = buildWithSidecar(dfa, ds0, epoch, startEdgeTick);
		return res != null ? res.table : null;
	}

	/**
	 * Builds an immutable {@link FlatLexerTable} together with its optional
	 * identity-bound {@code EF8} non-ASCII minterm sidecar (built strictly when
	 * materialized non-ASCII edges already exist in {@link org.antlr.v4.runtime.atn.LexerMintermEdgeCache}).
	 */
	@Nullable
	static BuildResult buildWithSidecar(@NotNull DFA dfa,
										@NotNull DFAState ds0,
										int epoch,
										int startEdgeTick)
	{
		if (ds0.isAcceptState() || ds0.predicates != null || !ds0.isStaticLexerStart()) {
			return null;
		}
		final org.antlr.v4.runtime.atn.LexerMintermEdgeCache mintermCache =
			org.antlr.v4.runtime.atn.LexerMintermEdgeCache.getForFlatBuild(dfa, ds0, epoch);
		final int numMinterms = (mintermCache != null
				&& mintermCache.hasMaterializedNonAsciiEdges()
				&& mintermCache.getMintermCount() > 0
				&& mintermCache.getMintermCount() <= FlatLexerNonAsciiWalker.MAX_FLAT_NON_ASCII_MINTERMS)
			? mintermCache.getMintermCount()
			: 0;

		final int stateSnapshot = dfa.stateCount();
		final IdentityObjectIntMap idMap = new IdentityObjectIntMap(
			Math.max(16, Math.min(stateSnapshot, FlatLexerTable.MAX_FLAT_STATES)));
		final DFAState[] queue = collectReachableStates(ds0, stateSnapshot, idMap, numMinterms > 0 ? mintermCache : null, numMinterms);
		int numStates = idMap.size();

		final LexerKeywordTable kwTable = LexerKeywordTable.getForModeStart(dfa.atnStartState);
		final int keywordIdType = kwTable != null ? kwTable.getIdentifierType() : -1;

		// B1: Snapshot terminal status once per discovered state to prevent any
		// race with volatile DFAState.terminalDemoted, then partition IDs into
		// 1..numNonTerminal (non-terminal rows) and numNonTerminal+1..numStates (terminals).
		final int[] rawMeta = new int[numStates + 1];
		final boolean[] isTerminal = new boolean[numStates + 1];
		int numNonTerminal = 0;
		for (int bfsId = 1; bfsId <= numStates; bfsId++) {
			DFAState s = queue[bfsId];
			int m = classifyAcceptState(s);
			int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
			if (keywordIdType > 0 && kind == FlatLexerTable.KIND_PLAIN
					&& (m & FlatLexerTable.META_TYPE_MASK) == keywordIdType) {
				m = (m & ~(FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT))
					| (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT);
				kind = FlatLexerTable.KIND_PLAIN_KEYWORD;
			}
			if (bfsId != 1 && kind != FlatLexerTable.KIND_NONE && kind != FlatLexerTable.KIND_SLOW
					&& s.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
				isTerminal[bfsId] = true;
				m |= FlatLexerTable.FLAG_EOF_ERROR;
			}
			else {
				numNonTerminal++;
			}
			rawMeta[bfsId] = m;
		}

		final int[] remap = new int[numStates + 1];
		final DFAState[] nonTermStates = new DFAState[numNonTerminal + 1];
		int[] meta = new int[numStates + 1];
		int nextNonTerm = 1;
		int nextTerm = numNonTerminal + 1;
		for (int bfsId = 1; bfsId <= numStates; bfsId++) {
			int newId = isTerminal[bfsId] ? nextTerm++ : nextNonTerm++;
			remap[bfsId] = newId;
			meta[newId] = rawMeta[bfsId];
			if (!isTerminal[bfsId]) {
				nonTermStates[newId] = queue[bfsId];
			}
		}

		long[] selfMasks = new long[(numNonTerminal + 1) << 1];
		short[] raw = buildRawTransitions(nonTermStates, numNonTerminal, idMap, remap, meta, selfMasks);
		short[] rawHi = numMinterms > 0
			? buildRawHiTransitions(nonTermStates, numNonTerminal, idMap, remap, mintermCache, numMinterms)
			: null;
		boolean[] nonAsciiSelfLoops = FlatLexerExclusionScanner.proveNonAsciiSelfLoops(
			dfa, nonTermStates, numNonTerminal, meta, selfMasks);
		if (numNonTerminal > FlatLexerHopcroftMinimizer.MINIMIZE_MIN_NON_TERMINAL) {
			FlatLexerHopcroftMinimizer.Result min = FlatLexerHopcroftMinimizer.minimize(
				raw, meta, numNonTerminal, numStates, nonAsciiSelfLoops, rawHi, rawHi != null ? numMinterms : 0);
			if (min != null) {
				raw = min.raw;
				meta = min.meta;
				selfMasks = min.selfMasks;
				numNonTerminal = min.numNonTerminal;
				numStates = min.numStates;
				nonAsciiSelfLoops = min.nonAsciiSelfLoops;
				rawHi = min.rawHi;
			}
		}
		selfMasks = FlatLexerExclusionScanner.tagExclusionStates(numNonTerminal, meta, selfMasks, nonAsciiSelfLoops);
		final short[] startTrans = buildStartDispatch(raw, meta, selfMasks);

		final int atnRules = dfa.atnStartState.atn.ruleToStartState != null
			? dfa.atnStartState.atn.ruleToStartState.length
			: 0;
		final int atnStates = dfa.atnStartState.atn.states.size();
		final boolean useDirect = numStates <= DIRECT_BYTE_MAX_STATES
			&& atnRules <= DIRECT_BYTE_MAX_ATN_RULES
			&& atnStates <= DIRECT_BYTE_MAX_ATN_STATES;

		final byte[] directTrans;
		final byte[] cClass;
		final int shift;
		final short[] compactTrans;
		if (useDirect) {
			directTrans = packDirectByteTransitions(raw, numNonTerminal);
			cClass = null;
			shift = 0;
			compactTrans = null;
		}
		else {
			directTrans = null;
			cClass = new byte[128];
			int[] shiftOut = new int[1];
			compactTrans = compressTransitions(raw, meta, numNonTerminal, cClass, shiftOut);
			shift = shiftOut[0];
		}

		long skipLo = dfa.getFastSkipLoWithLf();
		if (dfa.hasFastSkipCrSelfLoops()) {
			skipLo |= (1L << '\r');
		}
		long hiddenLo = dfa.getFastHiddenLoWithLf();
		if (dfa.hasFastHiddenCrSelfLoops()) {
			hiddenLo |= (1L << '\r');
		}
		int hiddenCh = dfa.getFastHiddenChannel();
		int hiddenEmitWord = resolveFastHiddenEmitWord(raw, meta, hiddenLo, hiddenCh);
		final boolean hasNonAscii = rawHi != null && numMinterms > 0;
		FlatLexerTable table = new FlatLexerTable(
			dfa, ds0, epoch, stateSnapshot, startEdgeTick,
			startTrans, directTrans, cClass, shift, compactTrans, meta, selfMasks,
			skipLo, dfa.isFastSkipCrFree(), ds0.hasFastSkipSpaceTabOnly(),
			hiddenLo, hiddenCh, dfa.isFastHiddenCrFree(), hiddenEmitWord,
			hasNonAscii ? FlatLexerTable.TFLAG_HAS_NON_ASCII : (byte) 0);
		Object sidecar = hasNonAscii
			? FlatLexerNonAsciiWalker.buildSidecar(table, mintermCache, rawHi, numNonTerminal, numMinterms)
			: null;
		return new BuildResult(table, sidecar);
	}

	/**
	 * Resolves the compact {@code ((type + 1) << 2) | channel} emit word for
	 * single-state sealed hidden whitespace runs ({@code hiddenLo != 0},
	 * {@code 0 <= hiddenCh <= 3}) whenever every materialized edge in
	 * {@code hiddenLo} points to the same {@link FlatLexerTable#KIND_CHANNEL}
	 * accept state with channel {@code hiddenCh}. Returns {@code 0} otherwise.
	 */
	private static int resolveFastHiddenEmitWord(@NotNull short[] raw,
												 @NotNull int[] meta,
												 long hiddenLo,
												 int hiddenCh)
	{
		if (hiddenLo == 0L || (hiddenCh & ~3) != 0) {
			return 0;
		}
		int sharedState = 0;
		long rem = hiddenLo;
		while (rem != 0L) {
			int c = Long.numberOfTrailingZeros(rem);
			rem &= rem - 1L;
			short edge = raw[(1 << 7) | c];
			if (edge == FlatLexerTable.EDGE_MISS) {
				continue;
			}
			if (edge <= 0) {
				return 0;
			}
			if (sharedState == 0) {
				sharedState = edge;
			}
			else if (sharedState != edge) {
				return 0;
			}
		}
		if (sharedState == 0) {
			return 0;
		}
		int m = meta[sharedState];
		int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		int ch = (m >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
		if (kind != FlatLexerTable.KIND_CHANNEL || ch != hiddenCh) {
			return 0;
		}
		int type = m & FlatLexerTable.META_TYPE_MASK;
		return (((type + 1) << 2) | ch);
	}

	private static DFAState[] collectReachableStates(@NotNull DFAState ds0,
													 int stateSnapshot,
													 @NotNull IdentityObjectIntMap idMap,
													 @Nullable org.antlr.v4.runtime.atn.LexerMintermEdgeCache mintermCache,
													 int numMinterms)
	{
		DFAState[] queue = new DFAState[Math.min(Math.max(32, stateSnapshot + 8), FlatLexerTable.MAX_FLAT_STATES + 1)];
		int numStates = 1;
		queue[1] = ds0;
		idMap.putIfAbsent(ds0, 1);
		for (int id = 1; id <= numStates; id++) {
			DFAState s = queue[id];
			DFAState[] ascii = s.asciiEdges;
			boolean fastAscii = ascii.length >= 128;
			for (int c = 0; c < 128; c++) {
				DFAState target = fastAscii ? ascii[c] : s.getLexerTarget(c);
				if (target == null || target == ATNSimulator.ERROR || target.predicates != null) {
					continue;
				}
				if (numStates < FlatLexerTable.MAX_FLAT_STATES && idMap.putIfAbsent(target, numStates + 1)) {
					int nextId = ++numStates;
					if (nextId >= queue.length) {
						queue = Arrays.copyOf(queue, Math.min(FlatLexerTable.MAX_FLAT_STATES + 1, queue.length << 1));
					}
					queue[nextId] = target;
				}
			}
			if (mintermCache != null) {
				for (int m = 0; m < numMinterms; m++) {
					DFAState target = mintermCache.getByMinterm(s, m);
					if (target == null || target == ATNSimulator.ERROR || target.predicates != null) {
						continue;
					}
					if (numStates < FlatLexerTable.MAX_FLAT_STATES && idMap.putIfAbsent(target, numStates + 1)) {
						int nextId = ++numStates;
						if (nextId >= queue.length) {
							queue = Arrays.copyOf(queue, Math.min(FlatLexerTable.MAX_FLAT_STATES + 1, queue.length << 1));
						}
						queue[nextId] = target;
					}
				}
			}
		}
		return queue;
	}

	@Nullable
	private static short[] buildRawHiTransitions(@NotNull DFAState[] nonTermStates,
												 int numNonTerminal,
												 @NotNull IdentityObjectIntMap idMap,
												 @NotNull int[] remap,
												 @NotNull org.antlr.v4.runtime.atn.LexerMintermEdgeCache mintermCache,
												 int numMinterms)
	{
		final short[] rawHi = new short[(numNonTerminal + 1) * numMinterms];
		Arrays.fill(rawHi, FlatLexerTable.EDGE_MISS);
		boolean anyMaterialized = false;
		for (int id = 1; id <= numNonTerminal; id++) {
			DFAState s = nonTermStates[id];
			int row = id * numMinterms;
			for (int m = 0; m < numMinterms; m++) {
				DFAState target = mintermCache.getByMinterm(s, m);
				if (target == ATNSimulator.ERROR) {
					rawHi[row + m] = FlatLexerTable.EDGE_ERROR;
					anyMaterialized = true;
				}
				else if (target != null && target.predicates == null) {
					int bfsId = idMap.get(target);
					if (bfsId != 0) {
						int tId = remap[bfsId];
						rawHi[row + m] = tId > numNonTerminal ? (short) -(tId + 1) : (short) tId;
						anyMaterialized = true;
					}
				}
			}
		}
		return anyMaterialized ? rawHi : null;
	}

	private static short[] buildRawTransitions(@NotNull DFAState[] nonTermStates,
											   int numNonTerminal,
											   @NotNull IdentityObjectIntMap idMap,
											   @NotNull int[] remap,
											   @NotNull int[] meta,
											   @NotNull long[] selfMasks)
	{
		final short[] raw = new short[(numNonTerminal + 1) << 7];
		for (int id = 1; id <= numNonTerminal; id++) {
			DFAState s = nonTermStates[id];
			int row = id << 7;
			DFAState.AsciiSelfLoopSnapshot snap = s.getAsciiSelfLoopSnapshot();
			long lo = snap.lo | snap.staticLo;
			long hi = snap.hi | snap.staticHi;
			boolean lfLoop = snap.lfSelfLoop;
			boolean crLoop = snap.crSelfLoop;
			boolean sealed = snap.sealed;
			boolean hasNonSelfEdge = false;
			boolean allNonSelfError = true;
			DFAState[] ascii = s.asciiEdges;
			boolean fastAscii = ascii.length >= 128;
			for (int c = 0; c < 128; c++) {
				DFAState target = fastAscii ? ascii[c] : s.getLexerTarget(c);
				if (target == ATNSimulator.ERROR) {
					raw[row | c] = FlatLexerTable.EDGE_ERROR;
				}
				else if (target != null) {
					if (target == s) {
						raw[row | c] = (short) id;
						if (c == '\n') {
							lfLoop = true;
						}
						else if (c == '\r') {
							crLoop = true;
						}
						else {
							if (c < 64) {
								lo |= (1L << c);
							}
							else {
								hi |= (1L << (c - 64));
							}
						}
					}
					else {
						hasNonSelfEdge = true;
						allNonSelfError = false;
						int bfsId = idMap.get(target);
						if (bfsId == 0) {
							raw[row | c] = FlatLexerTable.EDGE_MISS;
						}
						else {
							int tId = remap[bfsId];
							raw[row | c] = tId > numNonTerminal ? (short) -(tId + 1) : (short) tId;
						}
					}
				}
				else if (isInSelfLoop(c, lo, hi, lfLoop, crLoop)) {
					raw[row | c] = (short) id;
				}
				else if (sealed) {
					raw[row | c] = FlatLexerTable.EDGE_ERROR;
				}
				else {
					raw[row | c] = FlatLexerTable.EDGE_MISS;
					allNonSelfError = false;
				}
			}
			selfMasks[id << 1] = lo;
			selfMasks[(id << 1) | 1] = hi;
			int m = meta[id];
			if (s.isStaticEofError() || sealed || isStaticEofError(s)) {
				m |= FlatLexerTable.FLAG_EOF_ERROR;
			}
			if ((lo | hi) != 0L || lfLoop || crLoop) {
				m |= FlatLexerTable.FLAG_HAS_SELF_LOOP;
				if (lfLoop) {
					m |= FlatLexerTable.FLAG_LF_SELF_LOOP;
				}
				if (crLoop) {
					m |= FlatLexerTable.FLAG_CR_SELF_LOOP;
				}
				if (sealed && !lfLoop && !crLoop && allNonSelfError && !hasNonSelfEdge
						&& raw[row | '\r'] == FlatLexerTable.EDGE_ERROR
						&& raw[row | '\n'] == FlatLexerTable.EDGE_ERROR) {
					m |= FlatLexerTable.FLAG_SEALED_EXIT;
				}
			}
			meta[id] = m;
		}
		return raw;
	}

	/**
	 * Builds the 128-entry start-state dispatch table specializing:
	 * <ul>
	 *   <li>1-char horizontal {@link FlatLexerTable#KIND_PLAIN} terminals
	 *       ({@code c != '\n' && c != '\r'}, {@code type 1..1022}) as
	 *       {@code -(type + 2)} ({@code -3..-1024});</li>
	 *   <li>1-char {@code '\n'} {@link FlatLexerTable#KIND_PLAIN} terminals as
	 *       {@code -(type + START_PLAIN_LF_BASE)} ({@code -1026..-2047}) for
	 *       branchless line updates;</li>
	 *   <li>non-plain 1-char terminals (and 1-char {@code '\r'} plain terminals)
	 *       as {@code -(TERM_NON_PLAIN_BASE + tId)} ({@code -2049..-6144});</li>
	 *   <li>sealed non-LF/CR {@link FlatLexerTable#KIND_PLAIN} self-loop states
	 *       (where {@code c != '\n' && c != '\r'}, {@code FLAG_HAS_SELF_LOOP},
	 *       {@code FLAG_SEALED_EXIT}, {@code FLAG_EOF_ERROR}, no LF/CR loop, and
	 *       {@code raw[(s << 7) | '\r'] == EDGE_ERROR}) as
	 *       {@code s + START_SELF_LOOP_BASE} ({@code 4097..8192}).</li>
	 * </ul>
	 */
	private static short[] buildStartDispatch(@NotNull short[] raw, @NotNull int[] meta, @NotNull long[] selfMasks) {
		final short[] start = new short[128];
		final int row = 1 << 7;
		final int sealedPlainMask = FlatLexerTable.FLAG_HAS_SELF_LOOP
			| FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP
			| FlatLexerTable.FLAG_SEALED_EXIT
			| FlatLexerTable.FLAG_EOF_ERROR;
		final int sealedPlainWant = FlatLexerTable.FLAG_HAS_SELF_LOOP
			| FlatLexerTable.FLAG_SEALED_EXIT
			| FlatLexerTable.FLAG_EOF_ERROR;
		for (int c = 0; c < 128; c++) {
			short edge = raw[row | c];
			if (edge <= -2) {
				int tId = -edge - 1;
				int m = meta[tId];
				int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
				if (kind == FlatLexerTable.KIND_PLAIN && c != '\r') {
					int type = m & FlatLexerTable.META_TYPE_MASK;
					start[c] = c == '\n'
						? (short) -(type + FlatLexerTable.START_PLAIN_LF_BASE)
						: (short) -(type + 2);
				}
				else {
					start[c] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + tId);
				}
			}
			else if (edge > 0 && c != '\n' && c != '\r') {
				int m = meta[edge];
				int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
				if ((kind == FlatLexerTable.KIND_PLAIN || kind == FlatLexerTable.KIND_PLAIN_KEYWORD)
						&& (m & sealedPlainMask) == sealedPlainWant
						&& (selfMasks[edge << 1] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) == 0L
						&& raw[(edge << 7) | '\r'] == FlatLexerTable.EDGE_ERROR) {
					start[c] = (short) (edge + FlatLexerTable.START_SELF_LOOP_BASE);
				}
				else {
					start[c] = edge;
				}
			}
			else {
				start[c] = edge;
			}
		}
		return start;
	}

	private static byte[] packDirectByteTransitions(@NotNull short[] raw, int numNonTerminal) {
		final int len = (numNonTerminal + 1) << 7;
		final byte[] out = new byte[len];
		for (int i = 1 << 7; i < len; i++) {
			out[i] = (byte) raw[i];
		}
		return out;
	}

	private static short[] compressTransitions(@NotNull short[] raw,
											   @NotNull int[] meta,
											   int numNonTerminal,
											   @NotNull byte[] cClass,
											   @NotNull int[] shiftOut)
	{
		final int[] repChar = new int[128];
		final int[] colHash = new int[128];
		Arrays.fill(colHash, 1);
		for (int id = 1; id <= numNonTerminal; id++) {
			int row = id << 7;
			for (int c = 0; c < 128; c++) {
				colHash[c] = 31 * colHash[c] + raw[row | c];
			}
		}
		int numClasses = 0;
		for (int c = 0; c < 128; c++) {
			int h = colHash[c];
			int found = -1;
			for (int cls = 0; cls < numClasses; cls++) {
				int rep = repChar[cls];
				if (colHash[rep] == h && columnsEqual(raw, numNonTerminal, rep, c)) {
					found = cls;
					break;
				}
			}
			if (found < 0) {
				found = numClasses;
				repChar[numClasses++] = c;
			}
			cClass[c] = (byte) found;
		}
		int shift = 0;
		while ((1 << shift) < numClasses) {
			shift++;
		}
		shiftOut[0] = shift;
		final int needsMetaMask = FlatLexerTable.FLAG_HAS_SELF_LOOP
			| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT);
		final short[] compactTrans = new short[(numNonTerminal + 1) << shift];
		for (int id = 1; id <= numNonTerminal; id++) {
			int dstRow = id << shift;
			int srcRow = id << 7;
			for (int cls = 0; cls < numClasses; cls++) {
				short edge = raw[srcRow | repChar[cls]];
				if (edge > 0 && (meta[edge] & needsMetaMask) != 0) {
					edge = (short) (edge | FlatLexerTable.NEEDS_META_BIT);
				}
				compactTrans[dstRow | cls] = edge;
			}
		}
		return compactTrans;
	}

	private static boolean isInSelfLoop(int c, long lo, long hi, boolean lfLoop, boolean crLoop) {
		if (c == '\n') {
			return lfLoop;
		}
		if (c == '\r') {
			return crLoop;
		}
		return ((((c < 64 ? lo : hi) >>> c) & 1L) != 0L);
	}

	private static boolean columnsEqual(short[] raw, int numNonTerminal, int c1, int c2) {
		for (int id = 1; id <= numNonTerminal; id++) {
			int row = id << 7;
			if (raw[row | c1] != raw[row | c2]) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Statically proves that {@code s} cannot transition on {@link IntStream#EOF}
	 * by inspecting its already epsilon-closed, read-only {@link ATNConfigSet}.
	 */
	private static boolean isStaticEofError(@NotNull DFAState s) {
		ATNConfigSet configs = s.configs;
		if (configs == null || !configs.isReadOnly() || configs.isEmpty() || configs.hasSemanticContext()) {
			return false;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig cfg = configs.get(i);
			if (cfg.getSemanticContext() != org.antlr.v4.runtime.atn.SemanticContext.NONE) {
				return false;
			}
			ATNState st = cfg.getState();
			for (int j = 0, m = st.getNumberOfOptimizedTransitions(); j < m; j++) {
				Transition t = st.getOptimizedTransition(j);
				if (t.getSerializationType() == Transition.PREDICATE
						|| t.matches(IntStream.EOF, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
					return false;
				}
			}
		}
		return true;
	}

	private static int classifyAcceptState(@NotNull DFAState s) {
		if (!s.isAcceptState()) {
			return FlatLexerTable.KIND_NONE;
		}
		int pred = s.getPrediction();
		if (pred < 1 || pred > MAX_COMPACT_PLAIN_TYPE) {
			return FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT;
		}
		LexerActionExecutor exec = s.getLexerActionExecutor();
		if (exec == null) {
			return (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | pred;
		}
		LexerAction[] actions = exec.getLexerActions();
		if (actions != null && actions.length == 1) {
			LexerAction a = actions[0];
			if (a instanceof LexerSkipAction) {
				return (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | pred;
			}
			if (a instanceof LexerChannelAction) {
				int ch = ((LexerChannelAction) a).getChannel();
				if ((ch & ~0xFF) == 0) {
					return (ch << FlatLexerTable.META_CHANNEL_SHIFT)
						| (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
						| pred;
				}
			}
		}
		return FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT;
	}
}
