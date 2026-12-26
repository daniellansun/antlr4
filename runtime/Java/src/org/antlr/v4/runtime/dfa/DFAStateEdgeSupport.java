/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ConflictInfo;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Package-private cold edge-map and ASCII self-loop snapshot helpers extracted
 * from {@link DFAState} to keep {@link DFAState} compact and focused.
 */
final class DFAStateEdgeSupport {

	private static final long SPACE_TAB_MASK = (1L << ' ') | (1L << '\t');
	private static final long ABOVE_SPACE_LOW_ASCII_MASK = ~0x1FFFFFFFFL;

	private DFAStateEdgeSupport() {
	}

	static void syncStartMaskFlags(@NotNull DFAState state, long maskLo, boolean crFree, int clearMask,
								   int spaceTabFlag, int anyFlag, int aboveSpaceFlag) {
		synchronized (state) {
			int flags = (state.staticLexerStartFlags & 0xFF) & ~clearMask;
			if (crFree && maskLo == SPACE_TAB_MASK) {
				flags |= spaceTabFlag;
			}
			else if (maskLo != 0L) {
				flags |= anyFlag;
				if ((maskLo & ABOVE_SPACE_LOW_ASCII_MASK) != 0L) {
					flags |= aboveSpaceFlag;
				}
			}
			if ((flags & DFAState.MASK_LEADING_ABOVE_SPACE) != 0) {
				flags |= DFAState.FLAG_LEADING_ABOVE_SPACE;
			}
			else {
				flags &= ~DFAState.FLAG_LEADING_ABOVE_SPACE;
			}
			state.staticLexerStartFlags = (byte) flags;
		}
	}

	@SuppressWarnings("unchecked")
	static DFAState lookupEdge(@NotNull AbstractEdgeMap<DFAState> map, int symbol) {
		if (map instanceof SingletonEdgeMap) {
			return ((SingletonEdgeMap<DFAState>) map).getDfa(symbol);
		}
		if (map instanceof HashEdgeMap) {
			return ((HashEdgeMap<DFAState>) map).get(symbol);
		}
		return map.get(symbol);
	}

	/**
	 * Applies a non-ASCII (or parser) edge update to {@code cur}. Wide lexer
	 * states ({@code minIndex == 0 && maxIndex > 0xFFFF}) promote a single
	 * non-ASCII entry directly to {@link HashEdgeMap} rather than
	 * {@link SingletonEdgeMap} so {@link DFAState#getTarget(int)}'s parser
	 * {@link SingletonEdgeMap} fast path never needs to load {@code asciiEdges}.
	 */
	@SuppressWarnings("unchecked")
	@NotNull
	static AbstractEdgeMap<DFAState> putNonAsciiEdge(@NotNull AbstractEdgeMap<DFAState> cur,
													 int symbol,
													 @Nullable DFAState target)
	{
		AbstractEdgeMap<DFAState> next = cur.putUnderOwnerLock(symbol, target);
		if (next instanceof SingletonEdgeMap && next.minIndex == 0) {
			SingletonEdgeMap<DFAState> single = (SingletonEdgeMap<DFAState>) next;
			if (next.maxIndex > 0xFFFF) {
				return new HashEdgeMap<DFAState>(0, next.maxIndex, 8, next.dfaBacked)
					.putUnderOwnerLock(single.getKey(), single.getValue());
			}
			int k = single.getKey();
			int cap = k < 16 ? 16 : 32;
			if (next.dfaBacked && next.maxIndex < HashEdgeMap.COMPACT_RANGE_PROMOTION_LIMIT
					&& next.maxIndex >= cap && k >= 0 && k < 32) {
				return HashEdgeMap.ofDirectSingle(0, next.maxIndex, k, single.getValue(), cap);
			}
		}
		return next;
	}

	/**
	 * Verifies that {@code snap} is already consistent with a materialized ASCII
	 * edge {@code (symbol -> target)} on {@code owner}, allowing the pre-lock
	 * idempotent fast return in {@link DFAState#setTarget(int, DFAState)}.
	 */
	static boolean isAsciiSelfSnapshotConsistent(@NotNull DFAState owner,
												 @NotNull DFAState.AsciiSelfLoopSnapshot snap,
												 int symbol,
												 @Nullable DFAState target)
	{
		if (symbol == '\n') {
			if (snap.lfSelfLoop != (target == owner)) {
				return false;
			}
		}
		else if (symbol == '\r') {
			if (snap.crSelfLoop != (target == owner)) {
				return false;
			}
		}
		else {
			boolean hasBit = (((symbol < 64 ? snap.lo : snap.hi) >>> symbol) & 1L) != 0L;
			if (hasBit != (target == owner)) {
				return false;
			}
		}
		if (snap.sealed && target != ATNSimulator.ERROR
			&& (target != owner || (((symbol < 64 ? snap.staticLo : snap.staticHi) >>> symbol) & 1L) == 0L)) {
			return false;
		}
		return true;
	}

	/**
	 * Computes the updated immutable {@link DFAState.AsciiSelfLoopSnapshot} for
	 * an ASCII edge mutation {@code (symbol -> target)} inside
	 * {@code synchronized (owner)}, or returns {@code null} if {@code curSnap}
	 * is already up to date.
	 */
	@Nullable
	static DFAState.AsciiSelfLoopSnapshot computeUpdatedAsciiSelfSnapshot(@NotNull DFAState owner,
																		  @NotNull DFAState.AsciiSelfLoopSnapshot curSnap,
																		  int symbol,
																		  @Nullable DFAState target)
	{
		boolean isSelf = (target == owner);
		long newLo = curSnap.lo;
		long newHi = curSnap.hi;
		boolean newLfSelfLoop = curSnap.lfSelfLoop;
		boolean newCrSelfLoop = curSnap.crSelfLoop;
		if (symbol == '\n') {
			newLfSelfLoop = isSelf;
		}
		else if (symbol == '\r') {
			newCrSelfLoop = isSelf;
		}
		else {
			if (symbol < 64) {
				newLo = updateMaskBit(newLo, symbol, isSelf);
			}
			else {
				newHi = updateMaskBit(newHi, symbol, isSelf);
			}
		}
		boolean newSealed = nextSealedState(curSnap, symbol, target, isSelf);
		if (newLo == curSnap.lo && newHi == curSnap.hi && newSealed == curSnap.sealed
			&& newLfSelfLoop == curSnap.lfSelfLoop && newCrSelfLoop == curSnap.crSelfLoop) {
			return null;
		}
		if (newLo == 0L && newHi == 0L && !newSealed && !newLfSelfLoop && !newCrSelfLoop
			&& curSnap.staticLo == 0L && curSnap.staticHi == 0L) {
			return DFAState.AsciiSelfLoopSnapshot.EMPTY;
		}
		return new DFAState.AsciiSelfLoopSnapshot(newLo, newHi, newSealed, newLfSelfLoop, newCrSelfLoop, curSnap.staticLo, curSnap.staticHi);
	}

	private static long updateMaskBit(long mask, int symbol, boolean set) {
		long bit = 1L << symbol;
		return set ? (mask | bit) : (mask & ~bit);
	}

	private static boolean nextSealedState(@NotNull DFAState.AsciiSelfLoopSnapshot curSnap,
										   int symbol,
										   @Nullable DFAState target,
										   boolean isSelf)
	{
		if (!curSnap.sealed || target == ATNSimulator.ERROR) {
			return curSnap.sealed;
		}
		long staticWord = symbol < 64 ? curSnap.staticLo : curSnap.staticHi;
		return isSelf && ((staticWord >>> symbol) & 1L) != 0L;
	}

	/**
	 * Copy-on-write update of a lexer state's 128-slot {@code asciiEdges} array.
	 * When {@code target == null} clears the last remaining non-null slot, resets
	 * to {@code emptyAsciiSentinel} so {@link DFAState#isEdgesEmpty()} stays exact.
	 */
	@NotNull
	static DFAState[] updateAsciiEdgesArray(@NotNull DFAState[] prev,
											@NotNull DFAState[] emptyAsciiSentinel,
											int symbol,
											@Nullable DFAState target)
	{
		return updateAsciiEdgesArray(null, prev, emptyAsciiSentinel, symbol, target);
	}

	/**
	 * Updates a lexer state's 128-slot {@code asciiEdges} array while holding
	 * {@code synchronized (state)}.
	 *
	 * <p><strong>JMM visibility proof:</strong> When {@code prev != emptyAsciiSentinel}
	 * and {@code target} is either the {@code <clinit>}-published singleton
	 * {@link ATNSimulator#ERROR} or the already-published self-loop
	 * {@code state}, mutating {@code prev[symbol] = target} in place (followed
	 * by the caller's volatile write {@code state.asciiEdges = prev}) preserves
	 * full happens-before visibility on all architectures (x86, ARM64, POWER)
	 * while eliminating {@code 528 B} {@code DFAState[128].clone()} churn during
	 * cold DFA construction. Cross-state targets and {@code null} removals
	 * strictly preserve copy-on-write array cloning.</p>
	 */
	@NotNull
	static DFAState[] updateAsciiEdgesArray(@Nullable DFAState state,
											@NotNull DFAState[] prev,
											@NotNull DFAState[] emptyAsciiSentinel,
											int symbol,
											@Nullable DFAState target)
	{
		if (target == null) {
			for (int i = 0; i < prev.length; i++) {
				if (i != symbol && prev[i] != null) {
					DFAState[] nextAscii = prev.clone();
					nextAscii[symbol] = null;
					return nextAscii;
				}
			}
			return emptyAsciiSentinel;
		}
		if (prev != emptyAsciiSentinel && (target == ATNSimulator.ERROR || target == state)) {
			prev[symbol] = target;
			return prev;
		}
		DFAState[] nextAscii = prev == emptyAsciiSentinel ? new DFAState[128] : prev.clone();
		nextAscii[symbol] = target;
		return nextAscii;
	}

	/**
	 * Materializes a fresh sorted {@link Map} combining lexer ASCII edges from
	 * {@code ascii} with any non-ASCII edges from {@code edges}.
	 */
	@NotNull
	static Map<Integer, DFAState> buildAsciiEdgeMap(@NotNull DFAState[] ascii,
													@NotNull AbstractEdgeMap<DFAState> edges)
	{
		TreeMap<Integer, DFAState> map = new TreeMap<>();
		for (int i = 0; i < ascii.length; i++) {
			DFAState target = ascii[i];
			if (target != null) {
				map.put(i, target);
			}
		}
		if (!edges.isEmpty()) {
			map.putAll(edges.toMap());
		}
		return map;
	}

	@SuppressWarnings("unchecked")
	@Nullable
	static DFAState[] directDfaTableOf(@NotNull AbstractEdgeMap<DFAState> edgeMap) {
		if (edgeMap instanceof HashEdgeMap && edgeMap.minIndex == 0) {
			HashEdgeMap<DFAState> hm = (HashEdgeMap<DFAState>) edgeMap;
			if (hm.isDirectIndex()) {
				return hm.directDfaTable();
			}
		}
		return null;
	}

	static boolean isAllTerminalRuleStop(@Nullable ATNConfigSet configs) {
		if (configs == null || !configs.isReadOnly() || configs.size() == 0) {
			return false;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNState st = configs.get(i).getState();
			if (st.getStateType() != ATNState.RULE_STOP || st.getNumberOfOptimizedTransitions() != 0) {
				return false;
			}
		}
		return true;
	}

	static boolean isNonAsciiEdgeCacheConsistent(@NotNull AbstractEdgeMap<DFAState> cur,
												 @Nullable DFAState[] directValues,
												 @Nullable DFAState[] fastEdges,
												 int symbol,
												 @NotNull DFAState target)
	{
		if (cur.minIndex == 0 && cur.maxIndex > 0xFFFF) {
			if (cur.getClass() == HashEdgeMap.class && ((HashEdgeMap<?>) cur).isDirectIndex()) {
				return directValues != null && symbol >= 0 && symbol < directValues.length && directValues[symbol] == target;
			}
			return true;
		}
		if ((cur instanceof ArrayEdgeMap && cur.minIndex >= -1 && cur.minIndex <= 0)
			|| (cur.getClass() == HashEdgeMap.class && cur.minIndex == 0
				&& ((HashEdgeMap<?>) cur).isDirectIndex())) {
			int idx = symbol + 1;
			return fastEdges != null && idx >= 0 && idx < fastEdges.length && fastEdges[idx] == target;
		}
		return true;
	}

	static boolean setAsciiTargetLocked(@NotNull DFAState state,
										int symbol,
										@Nullable DFAState target,
										@NotNull DFAState[] emptyAsciiSentinel)
	{
		DFAState[] prev = state.asciiEdges;
		DFAState.AsciiSelfLoopSnapshot snap = state.asciiSelfSnapshot;
		if (target != null && prev[symbol] == target
				&& isAsciiSelfSnapshotConsistent(state, snap, symbol, target)) {
			return false;
		}
		DFAState.AsciiSelfLoopSnapshot pending = computeUpdatedAsciiSelfSnapshot(state, snap, symbol, target);
		boolean changed = prev[symbol] != target;
		if (changed) {
			state.asciiEdges = updateAsciiEdgesArray(state, prev, emptyAsciiSentinel, symbol, target);
		}
		if (pending != null) {
			state.asciiSelfSnapshot = pending;
		}
		return changed;
	}

	static void setNonAsciiTargetLocked(@NotNull DFAState state,
										@NotNull AbstractEdgeMap<DFAState> cur,
										int symbol,
										@Nullable DFAState target)
	{
		if (target != null && cur.get(symbol) == target
				&& isNonAsciiEdgeCacheConsistent(cur, state.directValues, state.fastEdges, symbol, target)) {
			return;
		}
		AbstractEdgeMap<DFAState> next = putNonAsciiEdge(cur, symbol, target);
		DFAState[] nextFast = computeNextFastEdges(next, state.fastEdges, symbol, target);
		if (state.fastEdges != nextFast) {
			state.fastEdges = nextFast;
		}
		DFAState[] nextDirect = directDfaTableOf(next);
		if (state.directValues != nextDirect) {
			state.directValues = nextDirect;
		}
		if (next != cur) {
			state.edges = next;
		}
	}

	@Nullable
	static DFAState[] computeNextFastEdges(@NotNull AbstractEdgeMap<DFAState> next,
										   @Nullable DFAState[] prevFastEdges,
										   int symbol,
										   @Nullable DFAState target)
	{
		if (next.minIndex == 0 && next.maxIndex > 0xFFFF) {
			return prevFastEdges;
		}
		if (next instanceof ArrayEdgeMap && next.minIndex == -1) {
			return ((ArrayEdgeMap<DFAState>) next).dfaTable();
		}
		if (next instanceof ArrayEdgeMap && next.minIndex == 0) {
			return updateShiftedFastEdges(((ArrayEdgeMap<DFAState>) next).dfaTable(), prevFastEdges, symbol, target);
		}
		if (next.getClass() == HashEdgeMap.class && next.minIndex == 0
			&& ((HashEdgeMap<?>) next).isDirectIndex()) {
			DFAState[] direct = ((HashEdgeMap<DFAState>) next).directDfaTable();
			DFAState[] shifted = new DFAState[direct.length + 1];
			System.arraycopy(direct, 0, shifted, 1, direct.length);
			return shifted;
		}
		return null;
	}

	@NotNull
	private static DFAState[] updateShiftedFastEdges(@NotNull DFAState[] src,
													 @Nullable DFAState[] prev,
													 int symbol,
													 @Nullable DFAState target)
	{
		int targetLen = src.length + 1;
		if (prev == null || prev.length != targetLen) {
			DFAState[] snapshot = new DFAState[targetLen];
			System.arraycopy(src, 0, snapshot, 1, src.length);
			return snapshot;
		}
		int idx = symbol + 1;
		if (idx > 0 && idx < prev.length && prev[idx] != target) {
			DFAState[] nextFast = prev.clone();
			nextFast[idx] = target;
			return nextFast;
		}
		return prev;
	}

	@NotNull
	static Map<Integer, DFAState> buildContextEdgeMap(@NotNull AbstractEdgeMap<DFAState> contextEdges) {
		Map<Integer, DFAState> map = contextEdges.toMap();
		if (map.containsKey(-1)) {
			if (map.size() == 1) {
				return Collections.singletonMap(PredictionContext.EMPTY_FULL_STATE_KEY, map.get(-1));
			}
			try {
				map.put(PredictionContext.EMPTY_FULL_STATE_KEY, map.remove(-1));
			}
			catch (UnsupportedOperationException ex) {
				map = new LinkedHashMap<>(map);
				map.put(PredictionContext.EMPTY_FULL_STATE_KEY, map.remove(-1));
			}
		}
		return map;
	}

	@Nullable
	static long[] setContextBit(@Nullable long[] bits, int word, long mask) {
		if (bits != null && word < bits.length && (bits[word] & mask) != 0L) {
			return null;
		}
		int newLen = bits == null ? word + 1 : Math.max(bits.length, word + 1);
		long[] copy = bits == null ? new long[newLen] : Arrays.copyOf(bits, newLen);
		copy[word] |= mask;
		return copy;
	}

	static void unsealAsciiSnapshotLocked(@NotNull DFAState state) {
		synchronized (state) {
			DFAState.AsciiSelfLoopSnapshot cur = state.asciiSelfSnapshot;
			DFAState.AsciiSelfLoopSnapshot next = unsealSnapshot(cur);
			if (next != cur) {
				state.asciiSelfSnapshot = next;
			}
		}
	}

	static void initStaticAsciiSelfLoopLocked(@NotNull DFAState state, long lo, long hi, boolean sealed) {
		if (isNoOpStaticAsciiSelfLoop(state, state.asciiSelfSnapshot, lo, hi, sealed)) {
			return;
		}
		synchronized (state) {
			DFAState.AsciiSelfLoopSnapshot cur = state.asciiSelfSnapshot;
			DFAState.AsciiSelfLoopSnapshot next = initStaticAsciiSelfLoop(state, cur, lo, hi, sealed);
			if (next != cur) {
				state.asciiSelfSnapshot = next;
			}
		}
	}

	@NotNull
	static DFAState.AsciiSelfLoopSnapshot unsealSnapshot(@NotNull DFAState.AsciiSelfLoopSnapshot cur) {
		if (!cur.sealed) {
			return cur;
		}
		return (cur.lo == 0L && cur.hi == 0L && !cur.lfSelfLoop && !cur.crSelfLoop && cur.staticLo == 0L && cur.staticHi == 0L)
			? DFAState.AsciiSelfLoopSnapshot.EMPTY
			: new DFAState.AsciiSelfLoopSnapshot(cur.lo, cur.hi, false, cur.lfSelfLoop, cur.crSelfLoop, cur.staticLo, cur.staticHi);
	}

	private static boolean computeStaticSealed(@NotNull DFAState state,
											   @NotNull DFAState.AsciiSelfLoopSnapshot cur,
											   long cleanLo,
											   long hi,
											   boolean sealed)
	{
		return (cleanLo | hi) != 0L && sealed && state.isAcceptState()
			&& !cur.lfSelfLoop && !cur.crSelfLoop
			&& ((cur.lo & ~cleanLo) | (cur.hi & ~hi)) == 0L;
	}

	static boolean isNoOpStaticAsciiSelfLoop(@NotNull DFAState state,
											 @NotNull DFAState.AsciiSelfLoopSnapshot cur,
											 long lo,
											 long hi,
											 boolean sealed)
	{
		long cleanLo = lo & ~((1L << '\n') | (1L << '\r'));
		return cur.staticLo == cleanLo && cur.staticHi == hi
			&& cur.sealed == computeStaticSealed(state, cur, cleanLo, hi, sealed);
	}

	static void setAcceptState(@NotNull DFAState state, @Nullable AcceptStateInfo acceptStateInfo) {
		state.acceptStateInfo = acceptStateInfo;
		if (acceptStateInfo != null) {
			int pred = acceptStateInfo.getPrediction();
			LexerActionExecutor exec = acceptStateInfo.getLexerActionExecutor();
			state.acceptPrediction = pred;
			state.acceptExecutor = exec;
			int flags = state.prePubFlags
				& ~(DFAState.FLAG_SINGLE_SKIP_ACCEPT | DFAState.FLAG_LOCAL_EXACT_CONFLICT | DFAState.FLAG_KEYWORD_CHECK);
			if (exec != null && exec.isSingleSkip()) {
				flags |= DFAState.FLAG_SINGLE_SKIP_ACCEPT;
			}
			ATNConfigSet configs = state.configs;
			boolean readOnly = configs != null && configs.isReadOnly();
			ConflictInfo conflictInfo = readOnly ? configs.getConflictInfo() : null;
			if (conflictInfo != null && !configs.getDipsIntoOuterContext()
				&& configs.isExactConflict() && !configs.hasSemanticContext()) {
				flags |= DFAState.FLAG_LOCAL_EXACT_CONFLICT;
			}
			state.prePubFlags = (byte) flags;
			state.acceptKind = computeAcceptKind(state);
			state.terminalDemoted = false;
			state.unconflictedPrediction = (readOnly && conflictInfo == null)
				? pred
				: ATN.INVALID_ALT_NUMBER;
		}
		else {
			state.acceptPrediction = ATN.INVALID_ALT_NUMBER;
			state.acceptExecutor = null;
			state.prePubFlags = (byte) (state.prePubFlags
				& ~(DFAState.FLAG_SINGLE_SKIP_ACCEPT | DFAState.FLAG_LOCAL_EXACT_CONFLICT | DFAState.FLAG_KEYWORD_CHECK));
			state.acceptKind = DFAState.ACCEPT_NONE;
			state.terminalDemoted = false;
			unsealAsciiSnapshotLocked(state);
			state.unconflictedPrediction = ATN.INVALID_ALT_NUMBER;
		}
	}

	static void setContextSymbol(@NotNull DFAState state, int symbol) {
		assert state.isContextSensitive();
		long bit = (long) symbol - (long) state.minEdgeIndex;
		if (bit < 0L) {
			return;
		}
		int word = (int) (bit >>> 6);
		long mask = 1L << (int) bit;
		synchronized (state) {
			long[] next = setContextBit(state.contextSymbolBits, word, mask);
			if (next != null) {
				state.contextSymbolBits = next;
			}
		}
	}

	static byte computeAcceptKind(@NotNull DFAState state) {
		DFAState[] ascii = state.asciiEdges;
		return (state.edges.minIndex == 0 && state.edges.maxIndex > 0xFFFF
			&& (ascii == DFAState.EMPTY_FAST_EDGES || ascii == DFAState.EMPTY_ASCII_EDGES)
			&& state.edges.isEmpty()
			&& isAllTerminalRuleStop(state.configs))
			? DFAState.ACCEPT_TERMINAL
			: DFAState.ACCEPT_CONTINUE;
	}

	static void setContextTarget(@NotNull DFAState state, int invokingState, @Nullable DFAState target) {
		if (!state.isContextSensitive()) {
			throw new IllegalStateException("The state is not context sensitive.");
		}
		if (invokingState == PredictionContext.EMPTY_FULL_STATE_KEY) {
			invokingState = -1;
		}
		if (target != null && state.contextEdges.get(invokingState) == target) {
			return;
		}
		synchronized (state) {
			AbstractEdgeMap<DFAState> cur = state.contextEdges;
			if (target != null && cur.get(invokingState) == target) {
				return;
			}
			AbstractEdgeMap<DFAState> next = cur.putUnderOwnerLock(invokingState, target);
			if (next != cur) {
				state.contextEdges = next;
			}
		}
	}

	@NotNull
	static DFAState.AsciiSelfLoopSnapshot initStaticAsciiSelfLoop(@NotNull DFAState state,
																  @NotNull DFAState.AsciiSelfLoopSnapshot cur,
																  long lo,
																  long hi,
																  boolean sealed)
	{
		long cleanLo = lo & ~((1L << '\n') | (1L << '\r'));
		boolean nextSealed = computeStaticSealed(state, cur, cleanLo, hi, sealed);
		if (cur.staticLo == cleanLo && cur.staticHi == hi && cur.sealed == nextSealed) {
			return cur;
		}
		return (cur.lo == 0L && cur.hi == 0L && !nextSealed && !cur.lfSelfLoop && !cur.crSelfLoop && cleanLo == 0L && hi == 0L)
			? DFAState.AsciiSelfLoopSnapshot.EMPTY
			: new DFAState.AsciiSelfLoopSnapshot(cur.lo, cur.hi, nextSealed, cur.lfSelfLoop, cur.crSelfLoop, cleanLo, hi);
	}

	@Nullable
	static Set<Integer> collectAltSet(@Nullable ATNConfigSet configs) {
		if (configs == null || configs.isEmpty()) {
			return null;
		}
		Set<Integer> alts = new HashSet<>();
		for (int i = 0, n = configs.size(); i < n; i++) {
			alts.add(configs.get(i).getAlt());
		}
		return alts;
	}

	static void setContextSensitive(@NotNull DFAState state) {
		assert !state.configs.isOutermostConfigSet();
		if (state.contextSymbolBits != null) {
			return;
		}
		synchronized (state) {
			if (state.contextSymbolBits == null) {
				state.contextSymbolBits = DFAState.EMPTY_CONTEXT_BITS;
			}
		}
	}

	/**
	 * Zero-boxing outgoing edge traversal over {@code state} restricted to
	 * {@code [minSymbol, maxSymbol]} (inclusive), avoiding {@link DFAState#getEdgeMap()}
	 * {@code TreeMap}/{@code Integer} allocations during flat DFA compilation.
	 */
	@SuppressWarnings("deprecation")
	static void forEachEdge(@NotNull DFAState state,
							int minSymbol,
							int maxSymbol,
							@NotNull DfaEdgeConsumer consumer)
	{
		if (minSymbol > maxSymbol) {
			return;
		}
		DFAState[] ascii = state.asciiEdges;
		boolean hasAscii = ascii != DFAState.EMPTY_FAST_EDGES && ascii != DFAState.EMPTY_ASCII_EDGES;
		if (hasAscii) {
			int lo = Math.max(0, minSymbol);
			int hi = Math.min(ascii.length - 1, maxSymbol);
			for (int i = lo; i <= hi; i++) {
				DFAState target = ascii[i];
				if (target != null) {
					consumer.accept(i, target);
				}
			}
		}
		AbstractEdgeMap<DFAState> map = state.edges;
		if (map.isEmpty()) {
			return;
		}
		if (map instanceof SingletonEdgeMap<?>) {
			SingletonEdgeMap<DFAState> s = (SingletonEdgeMap<DFAState>) map;
			DFAState v = s.getValue();
			int k = s.getKey();
			if (v != null && k >= minSymbol && k <= maxSymbol && (!hasAscii || (k & ~0x7F) != 0)) {
				consumer.accept(k, v);
			}
			return;
		}
		if (map instanceof ArrayEdgeMap<?>) {
			ArrayEdgeMap<DFAState> a = (ArrayEdgeMap<DFAState>) map;
			Object[] tbl = a.tableSnapshot();
			int base = a.minIndex;
			long loL = Math.max(0L, (long) minSymbol - base);
			long hiL = Math.min((long) (tbl.length - 1), (long) maxSymbol - base);
			if (loL <= hiL) {
				for (int i = (int) loL, hi = (int) hiL; i <= hi; i++) {
					DFAState v = (DFAState) tbl[i];
					int k = base + i;
					if (v != null && (!hasAscii || (k & ~0x7F) != 0)) {
						consumer.accept(k, v);
					}
				}
			}
			return;
		}
		if (map instanceof HashEdgeMap<?>) {
			HashEdgeMap<DFAState> h = (HashEdgeMap<DFAState>) map;
			Object[] vals = h.fastValuesSnapshot();
			if (h.isDirectIndex()) {
				int lo = Math.max(0, minSymbol);
				int hi = Math.min(vals.length - 1, maxSymbol);
				for (int i = lo; i <= hi; i++) {
					DFAState v = (DFAState) vals[i];
					if (v != null && (!hasAscii || (i & ~0x7F) != 0)) {
						consumer.accept(i, v);
					}
				}
			}
			else {
				int[] keys = h.getKeys();
				for (int i = 0, len = vals.length; i < len; i++) {
					DFAState v = (DFAState) vals[i];
					if (v != null) {
						int k = keys[i];
						if (k >= minSymbol && k <= maxSymbol && (!hasAscii || (k & ~0x7F) != 0)) {
							consumer.accept(k, v);
						}
					}
				}
			}
			return;
		}
		if (map instanceof SparseEdgeMap<?>) {
			SparseEdgeMap<DFAState> sp = (SparseEdgeMap<DFAState>) map;
			synchronized (sp) {
				int[] keys = sp.getKeys();
				List<DFAState> vals = sp.getValues();
				for (int i = 0, n = vals.size(); i < n; i++) {
					DFAState v = vals.get(i);
					int k = keys[i];
					if (v != null && k >= minSymbol && k <= maxSymbol && (!hasAscii || (k & ~0x7F) != 0)) {
						consumer.accept(k, v);
					}
				}
			}
			return;
		}
		for (Map.Entry<Integer, DFAState> e : map.toMap().entrySet()) {
			int k = e.getKey().intValue();
			DFAState v = e.getValue();
			if (v != null && k >= minSymbol && k <= maxSymbol && (!hasAscii || (k & ~0x7F) != 0)) {
				consumer.accept(k, v);
			}
		}
	}

	@SuppressWarnings("unchecked")
	@Nullable
	static DFAState lookupEdgeNonSingleton(@NotNull DFAState state,
										   @NotNull AbstractEdgeMap<DFAState> map,
										   int symbol)
	{
		if (state.minEdgeIndex != 0 && map instanceof HashEdgeMap) {
			return ((HashEdgeMap<DFAState>) map).get(symbol);
		}
		DFAState t = map.get(symbol);
		if (t != null || state.minEdgeIndex != 0) {
			return t;
		}
		DFAState[] ascii = state.asciiEdges;
		return (symbol >= 0 && symbol < ascii.length) ? ascii[symbol] : null;
	}

	@Nullable
	static DFAState getLexerTargetNonAscii(@NotNull DFAState state, int symbol) {
		DFAState[] direct = state.directValues;
		if (direct != null) {
			if (symbol >= 0 && symbol < direct.length) {
				return direct[symbol];
			}
			return null;
		}
		return lookupEdge(state.edges, symbol);
	}

	@NotNull
	static String formatState(@NotNull DFAState state) {
		StringBuilder buf = new StringBuilder();
		buf.append(state.stateNumber).append(":").append(state.configs);
		if (state.isAcceptState()) {
			buf.append("=>");
			if (state.predicates != null) {
				buf.append(Arrays.toString(state.predicates));
			}
			else {
				buf.append(state.getPrediction());
			}
		}
		return buf.toString();
	}
}
