/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.SoftReference;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Per-mode cache of predicate-guarded lexer DFA transitions and predicated
 * mode start states.
 *
 * <p>When {@link LexerATNSimulator#computeTargetState} or
 * {@link LexerATNSimulator#matchATN} traverses a {@link PredicateTransition},
 * standard ANTLR suppresses the static DFA edge or {@code dfa.s0} so the
 * predicate continues to be evaluated dynamically on every occurrence. Because
 * state configurations and ATN transition ordering are immutable, the resulting
 * {@link DFAState} (or {@link ATNSimulator#ERROR}) is a deterministic function
 * of the sequence of {@code (ruleIndex, predIndex)} boolean outcomes evaluated
 * in order. This table stores those binary decision trees lock-free so warm
 * lookups evaluate the exact same predicates in the exact same order without
 * running ATN reach or epsilon closure.</p>
 *
 * <p>Package-private: never exposed in any {@code public} or {@code protected}
 * API. Bound to both {@link #dfaS0} identity and {@link #clearEpoch} so direct
 * {@link DFA#clear()} calls invalidate stale entries immediately.</p>
 */
final class LexerPredEdgeTable {
	/** Maximum predicate decision depth cached for a single (state, char) edge or start state. */
	static final int MAX_PRED_DEPTH = 8;

	/** ASCII slot count (0..127). */
	private static final int ASCII_SLOTS = 128;

	/** Hard upper bound on lazily cached BMP non-ASCII {@code (stateNumber, codePoint)} roots. */
	static final int MAX_NON_ASCII_ENTRIES = 1024;

	/** Hard upper bound on dense ASCII predicate rows indexed by DFA state number. */
	static final int MAX_DENSE_STATES = 4096;

	/** Maximum retained {@link ATNConfigSet} capacity kept in {@link #LEXER_REACH_POOL}. */
	private static final int MAX_POOLED_LEXER_REACH_CAPACITY = 1024;

	/**
	 * Per-platform-thread bootstrap {@code Object[1]} holding a
	 * {@code SoftReference<RetainedConfigSet>} for cold lexer DFA misses,
	 * preventing per-file {@link RetainedConfigSet} churn without pinning
	 * dynamic classloaders or JDK 21+ virtual threads.
	 */
	private static final ThreadLocal<Object[]> LEXER_REACH_POOL = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	/**
	 * Decision tree node representing one predicate evaluation.
	 * Each branch points to either the next {@link PredNode}, a leaf
	 * {@link DFAState} (including {@link ATNSimulator#ERROR}), or {@code null}
	 * if that outcome branch has not been observed yet.
	 */
	static final class PredNode {
		final int ruleIndex;
		final int predIndex;
		volatile Object onTrue;
		volatile Object onFalse;

		PredNode(int ruleIndex, int predIndex) {
			this.ruleIndex = ruleIndex;
			this.predIndex = predIndex;
		}
	}

	/**
	 * Per-{@link LexerATNSimulator} predicate trace state for lookup replay and
	 * recording. Owned exclusively by a single simulator instance (never stored
	 * on the cross-thread shared {@link LexerPredEdgeTable}).
	 */
	static final class PredTrace {
		private int[] ruleTrace;
		private int[] indexTrace;
		private boolean[] resultTrace;
		boolean captureActive;
		private int replayLen;
		private int step;
		boolean recordAbort;

		void ensureBuffers() {
			if (ruleTrace == null) {
				ruleTrace = new int[MAX_PRED_DEPTH];
				indexTrace = new int[MAX_PRED_DEPTH];
				resultTrace = new boolean[MAX_PRED_DEPTH];
			}
		}

		/**
		 * Evaluates or replays a predicate transition while capture is active.
		 */
		boolean evaluateOrReplay(@NotNull LexerATNSimulator sim,
								 @NotNull CharStream input,
								 int ruleIndex,
								 int predIndex,
								 boolean speculative)
		{
			if (step < replayLen && !recordAbort) {
				if (ruleTrace[step] == ruleIndex && indexTrace[step] == predIndex) {
					return resultTrace[step++];
				}
				recordAbort = true;
				return sim.evaluatePredicate(input, ruleIndex, predIndex, speculative);
			}
			boolean predResult = sim.evaluatePredicate(input, ruleIndex, predIndex, speculative);
			if (!recordAbort) {
				if (step < MAX_PRED_DEPTH) {
					ruleTrace[step] = ruleIndex;
					indexTrace[step] = predIndex;
					resultTrace[step] = predResult;
					step++;
				}
				else {
					recordAbort = true;
				}
			}
			return predResult;
		}
	}

	/**
	 * Resolves a missing lexer DFA edge via {@link LexerPredEdgeTable} or
	 * ATN reach/closure, recording deterministic predicate trees for warm
	 * lock-free reuse.
	 *
	 * <p>Warm depth-1 and depth-2 predicate hits complete with zero
	 * {@link PredTrace} allocation or trace-array writes. Keeping the cold
	 * capture path in the same method keeps its bytecode size above HotSpot
	 * C2's {@code FreqInlineSize} (325 B) so it never pollutes register
	 * allocation in {@code CodePointLexerRunner}'s scanning loops.</p>
	 */
	@NotNull
	@SuppressWarnings("unchecked")
	static DFAState resolveFast(@NotNull LexerATNSimulator sim,
								@NotNull CharStream input,
								@NotNull DFAState ds0,
								@NotNull DFAState s,
								int t)
	{
		if (t == org.antlr.v4.runtime.IntStream.EOF && s.isStaticEofError()) {
			return ATNSimulator.ERROR;
		}
		if (sim.recog == null || !sim.optimize_tail_calls || (t & ~0xFFFF) != 0
			|| s.stateNumber < 0 || s.stateNumber == Integer.MAX_VALUE) {
			return sim.computeTargetState(input, s, t);
		}

		final boolean isAscii = (t & ~0x7F) == 0;
		final DFA dfa = sim.atn.modeToDFA[sim.mode];
		final DFAState anchor = dfa.s0.get();
		final int epoch = dfa.getClearEpoch();
		LexerPredEdgeTable table = sim.atn.getLexerPredEdgeTable(sim.mode, anchor, epoch);
		PredTrace pt = null;
		int replayed = 0;
		if (table != null) {
			PredNode pn = isAscii ? table.getRoot(s.stateNumber, t) : table.getNonAsciiRoot(s.stateNumber, t);
			if (pn != null) {
				int r0 = pn.ruleIndex;
				int p0 = pn.predIndex;
				boolean res0 = sim.evaluatePredicate(input, r0, p0, true);
				Object next = res0 ? pn.onTrue : pn.onFalse;
				if (next instanceof DFAState) {
					return (DFAState) next;
				}
				if (next instanceof PredNode) {
					PredNode pn1 = (PredNode) next;
					int r1 = pn1.ruleIndex;
					int p1 = pn1.predIndex;
					boolean res1 = sim.evaluatePredicate(input, r1, p1, true);
					Object next1 = res1 ? pn1.onTrue : pn1.onFalse;
					if (next1 instanceof DFAState) {
						return (DFAState) next1;
					}
					pt = sim.predTrace();
					pt.ensureBuffers();
					pt.ruleTrace[0] = r0;
					pt.indexTrace[0] = p0;
					pt.resultTrace[0] = res0;
					pt.ruleTrace[1] = r1;
					pt.indexTrace[1] = p1;
					pt.resultTrace[1] = res1;
					replayed = 2;
					Object cur = next1;
					while (cur instanceof PredNode) {
						PredNode pnk = (PredNode) cur;
						boolean resk = sim.evaluatePredicate(input, pnk.ruleIndex, pnk.predIndex, true);
						Object nextk = resk ? pnk.onTrue : pnk.onFalse;
						if (nextk instanceof DFAState) {
							return (DFAState) nextk;
						}
						if (replayed < MAX_PRED_DEPTH) {
							pt.ruleTrace[replayed] = pnk.ruleIndex;
							pt.indexTrace[replayed] = pnk.predIndex;
							pt.resultTrace[replayed] = resk;
							replayed++;
						}
						cur = nextk;
					}
				}
				else {
					pt = sim.predTrace();
					pt.ensureBuffers();
					pt.ruleTrace[0] = r0;
					pt.indexTrace[0] = p0;
					pt.resultTrace[0] = res0;
					replayed = 1;
				}
			}
		}

		if (pt == null) {
			pt = sim.predTrace();
			pt.ensureBuffers();
		}
		Object[] poolSlot = null;
		SoftReference<RetainedConfigSet> pooledRef = null;
		RetainedConfigSet pooledRcs = null;
		final ATNConfigSet reach;
		if (!ThreadScratchPool.isCurrentThreadVirtual()) {
			poolSlot = LEXER_REACH_POOL.get();
			pooledRef = (SoftReference<RetainedConfigSet>) poolSlot[0];
			pooledRcs = pooledRef != null ? pooledRef.get() : null;
			if (pooledRcs != null) {
				poolSlot[0] = null;
			}
			else {
				pooledRcs = new RetainedConfigSet(true);
				pooledRef = new SoftReference<>(pooledRcs);
			}
			reach = pooledRcs.obtain(s.configs.size());
		}
		else {
			reach = sim.obtainRetainedReach(s.configs.size());
		}
		pt.captureActive = true;
		pt.replayLen = replayed;
		pt.step = 0;
		pt.recordAbort = false;
		try {
			sim.getReachableConfigSet(input, s.configs, reach, t);

			boolean suppressEdge = reach.hasSemanticContext();
			DFAState target;
			if (reach.isEmpty()) {
				if (!suppressEdge) {
					sim.addDFAEdge(s, t, ATNSimulator.ERROR);
				}
				target = ATNSimulator.ERROR;
			}
			else {
				target = sim.addDFAEdge(s, t, reach);
			}

			if (suppressEdge && !pt.recordAbort && pt.step > 0) {
				LexerPredEdgeTable dst = sim.atn.getOrCreateLexerPredEdgeTable(sim.mode, anchor, epoch);
				if (isAscii) {
					dst.put(s.stateNumber, t, pt.ruleTrace, pt.indexTrace, pt.resultTrace, pt.step, target);
				}
				else {
					dst.putNonAscii(s.stateNumber, t, pt.ruleTrace, pt.indexTrace, pt.resultTrace, pt.step, target);
				}
			}
			return target;
		}
		finally {
			pt.captureActive = false;
			pt.replayLen = 0;
			if (pooledRcs != null) {
				pooledRcs.releaseAndTrim(MAX_POOLED_LEXER_REACH_CAPACITY);
				poolSlot[0] = pooledRef;
			}
			else {
				sim.releaseRetainedReach();
			}
		}
	}

	/**
	 * Resolves the start {@link DFAState} for lexer {@code mode} when
	 * {@code dfa.s0} is {@code null} (either cold first call or a mode with a
	 * leading semantic predicate whose start state cannot be stored statically
	 * in {@code dfa.s0}). Warm predicated-start hits avoid ATN closure and
	 * allow the caller to run directly in the fast {@code CodePointLexerRunner}
	 * scanning loops.
	 */
	@Nullable
	static DFAState resolveFastStartState(@NotNull LexerATNSimulator sim,
										  @NotNull CharStream input,
										  int mode)
	{
		if (sim.recog == null || !sim.optimize_tail_calls) {
			return null;
		}
		sim.mode = mode;
		sim.startIndex = input.index();
		final DFA dfa = sim.atn.modeToDFA[mode];
		final int epoch = dfa.getClearEpoch();
		ColdEdgeSingleFlight sf = null;
		ColdEdgeSingleFlight.InFlight sfFlight = null;
		if (ColdDfaSupport.canSingleFlightLexer(sim, mode)) {
			sf = sim.atn.getOptRegistry().getOrCreateSingleFlight();
			Object sfTok = sf.enterOrJoin(dfa, null, -1, epoch);
			if (sfTok instanceof DFAState) {
				return (DFAState) sfTok;
			}
			sfFlight = (ColdEdgeSingleFlight.InFlight) sfTok;
		}
		DFAState sfResult = null;
		try {
		if (sfFlight != null) {
			DFAState raced = dfa.s0.get();
			if (raced != null) {
				sfResult = raced;
				return raced;
			}
		}
		LexerPredEdgeTable table = sf != null ? null : sim.atn.getLexerPredEdgeTable(mode, null, epoch);
		PredTrace pt = null;
		int replayed = 0;
		if (table != null) {
			PredNode pn = table.predStartRoot;
			if (pn != null) {
				int r0 = pn.ruleIndex;
				int p0 = pn.predIndex;
				boolean res0 = sim.evaluatePredicate(input, r0, p0, false);
				Object next = res0 ? pn.onTrue : pn.onFalse;
				if (next instanceof DFAState) {
					return (DFAState) next;
				}
				pt = sim.predTrace();
				pt.ensureBuffers();
				pt.ruleTrace[0] = r0;
				pt.indexTrace[0] = p0;
				pt.resultTrace[0] = res0;
				replayed = 1;
				Object cur = next;
				while (cur instanceof PredNode) {
					PredNode pnk = (PredNode) cur;
					boolean resk = sim.evaluatePredicate(input, pnk.ruleIndex, pnk.predIndex, false);
					Object nextk = resk ? pnk.onTrue : pnk.onFalse;
					if (nextk instanceof DFAState) {
						return (DFAState) nextk;
					}
					if (replayed < MAX_PRED_DEPTH) {
						pt.ruleTrace[replayed] = pnk.ruleIndex;
						pt.indexTrace[replayed] = pnk.predIndex;
						pt.resultTrace[replayed] = resk;
						replayed++;
					}
					cur = nextk;
				}
			}
		}

		if (pt == null) {
			pt = sim.predTrace();
			pt.ensureBuffers();
		}
		pt.captureActive = true;
		pt.replayLen = replayed;
		pt.step = 0;
		pt.recordAbort = false;
		try {
			ATNState startState = sim.atn.modeToStartState.get(mode);
			ATNConfigSet s0Closure = sim.computeStartState(input, startState);
			boolean suppressEdge = s0Closure.hasSemanticContext();
			if (suppressEdge) {
				s0Closure.clearExplicitSemanticContext();
			}
			DFAState target;
			if (!suppressEdge && sim.isFastDFAEligible()) {
				target = sim.addStaticStartDFAState(s0Closure);
			}
			else {
				target = sim.addDFAState(s0Closure);
				if (!suppressEdge) {
					target.markStaticLexerStart();
				}
			}
			if (!suppressEdge) {
				target = ColdDfaSupport.publishStartState(dfa, false, target, epoch);
				sfResult = target;
			}
			else if (!pt.recordAbort && pt.step > 0) {
				sim.atn.getOrCreateLexerPredEdgeTable(mode, null, epoch)
					.putStart(pt.ruleTrace, pt.indexTrace, pt.resultTrace, pt.step, target);
			}
			return target;
		}
		finally {
			pt.captureActive = false;
			pt.replayLen = 0;
		}
		}
		finally {
			if (sfFlight != null) {
				ColdDfaSupport.completeIfEpoch(sf, sfFlight, dfa, epoch, sfResult);
			}
		}
	}

	/** Start-state identity of the owning mode DFA when this table was created (or {@code null} for predicated-start modes). */
	@Nullable
	final DFAState dfaS0;

	/** {@link DFA#getClearEpoch()} observed when this table was created. */
	final int clearEpoch;

	/** Root predicate tree for predicated mode start states, or {@code null}. */
	volatile PredNode predStartRoot;

	/**
	 * Indexed by {@link DFAState#stateNumber}; each non-null row is an
	 * {@code ASCII_SLOTS}-element {@link AtomicReferenceArray} of root
	 * {@link PredNode}s. Outer table is updated copy-on-write under
	 * {@code synchronized (this)} and row slots are published via
	 * {@link AtomicReferenceArray#set} so lock-free reads always have
	 * full JMM happens-before visibility on all architectures.
	 */
	@SuppressWarnings("unchecked")
	private volatile AtomicReferenceArray<PredNode>[] byState =
		(AtomicReferenceArray<PredNode>[]) new AtomicReferenceArray<?>[16];

	/**
	 * Lazily allocated, bounded lock-free cache of BMP non-ASCII
	 * ({@code 128..0xFFFF}) predicated transition roots keyed by
	 * {@code (((long) stateNumber) << 16) | (bmpChar & 0xFFFFL)}. Stays
	 * {@code null} on ASCII-only grammars and is bound to {@link #dfaS0} and
	 * {@link #clearEpoch}.
	 */
	@Nullable
	private volatile ConcurrentHashMap<Long, PredNode> nonAsciiRoots;

	LexerPredEdgeTable(@Nullable DFAState dfaS0) {
		this(dfaS0, 0);
	}

	LexerPredEdgeTable(@Nullable DFAState dfaS0, int clearEpoch) {
		this.dfaS0 = dfaS0;
		this.clearEpoch = clearEpoch;
	}

	/**
	 * Publishes or returns the {@link LexerPredEdgeTable} for lexer {@code mode}
	 * bound to {@code (ds0, clearEpoch)} under {@link ATN#modeToPredEdgesLock}.
	 */
	@NotNull
	static LexerPredEdgeTable getOrCreate(@NotNull ATN atn,
										  int mode,
										  @Nullable DFAState ds0,
										  int clearEpoch)
	{
		if (mode < 0) {
			return new LexerPredEdgeTable(ds0, clearEpoch);
		}
		synchronized (atn.modeToPredEdgesLock) {
			if (mode < atn.modeToDFA.length && atn.modeToDFA[mode] != null
					&& atn.modeToDFA[mode].getClearEpoch() != clearEpoch) {
				return new LexerPredEdgeTable(ds0, clearEpoch);
			}
			LexerPredEdgeTable[] tables = atn.modeToPredEdges;
			if (tables != null && mode < tables.length) {
				LexerPredEdgeTable current = tables[mode];
				if (current != null && current.dfaS0 == ds0 && current.clearEpoch == clearEpoch) {
					return current;
				}
			}
			int modeCount = Math.max(atn.modeToDFA.length, mode + 1);
			int nextLen = tables != null ? Math.max(tables.length, modeCount) : modeCount;
			LexerPredEdgeTable[] next = new LexerPredEdgeTable[nextLen];
			if (tables != null) {
				System.arraycopy(tables, 0, next, 0, tables.length);
			}
			LexerPredEdgeTable table = new LexerPredEdgeTable(ds0, clearEpoch);
			next[mode] = table;
			atn.modeToPredEdges = next;
			return table;
		}
	}

	/**
	 * Lock-free lookup of the predicate decision tree root for
	 * {@code (stateNumber, asciiChar)}. Returns {@code null} if none is cached.
	 */
	@Nullable
	PredNode getRoot(int stateNumber, int asciiChar) {
		if (stateNumber < 0 || (asciiChar & ~0x7F) != 0) {
			return null;
		}
		AtomicReferenceArray<PredNode>[] table = byState;
		if (stateNumber >= table.length) {
			return null;
		}
		AtomicReferenceArray<PredNode> row = table[stateNumber];
		if (row == null) {
			return null;
		}
		return row.get(asciiChar);
	}

	/**
	 * Lock-free lookup of a lazily cached BMP non-ASCII ({@code 128..0xFFFF})
	 * predicate decision tree root for {@code (stateNumber, bmpChar)}.
	 */
	@Nullable
	PredNode getNonAsciiRoot(int stateNumber, int bmpChar) {
		if (stateNumber < 0 || bmpChar < 128 || bmpChar > 0xFFFF) {
			return null;
		}
		ConcurrentHashMap<Long, PredNode> map = nonAsciiRoots;
		if (map == null) {
			return null;
		}
		return map.get(Long.valueOf((((long) stateNumber) << 16) | (bmpChar & 0xFFFFL)));
	}

	/**
	 * Installs a predicate decision path for a BMP non-ASCII
	 * {@code (stateNumber, bmpChar)} edge up to {@value #MAX_NON_ASCII_ENTRIES}
	 * distinct roots per mode table.
	 */
	synchronized void putNonAscii(int stateNumber,
								  int bmpChar,
								  int[] ruleIndices,
								  int[] predIndices,
								  boolean[] results,
								  int length,
								  @NotNull DFAState target)
	{
		if (stateNumber < 0 || length <= 0 || length > MAX_PRED_DEPTH || bmpChar < 128 || bmpChar > 0xFFFF) {
			return;
		}
		ConcurrentHashMap<Long, PredNode> map = nonAsciiRoots;
		if (map == null) {
			map = new ConcurrentHashMap<>(16, 0.75f, 2);
			nonAsciiRoots = map;
		}
		Long key = Long.valueOf((((long) stateNumber) << 16) | (bmpChar & 0xFFFFL));
		PredNode cur = map.get(key);
		if (cur == null) {
			if (map.size() >= MAX_NON_ASCII_ENTRIES) {
				return;
			}
			cur = new PredNode(ruleIndices[0], predIndices[0]);
			installChain(cur, ruleIndices, predIndices, results, 0, length, target);
			map.put(key, cur);
			return;
		}
		mergePath(cur, ruleIndices, predIndices, results, length, target);
	}

	/**
	 * Installs a predicate decision path for a predicated mode start state.
	 */
	synchronized void putStart(int[] ruleIndices,
							   int[] predIndices,
							   boolean[] results,
							   int length,
							   @NotNull DFAState target) {
		if (length <= 0 || length > MAX_PRED_DEPTH) {
			return;
		}
		PredNode root = predStartRoot;
		if (root == null) {
			root = new PredNode(ruleIndices[0], predIndices[0]);
			installChain(root, ruleIndices, predIndices, results, 0, length, target);
			predStartRoot = root;
			return;
		}
		mergePath(root, ruleIndices, predIndices, results, length, target);
	}

	/**
	 * Installs a predicate decision path leading to {@code target} (a
	 * {@link DFAState}, including {@link ATNSimulator#ERROR}) for
	 * {@code (stateNumber, asciiChar)}.
	 */
	synchronized void put(int stateNumber,
						  int asciiChar,
						  int[] ruleIndices,
						  int[] predIndices,
						  boolean[] results,
						  int length,
						  @NotNull DFAState target) {
		if (stateNumber < 0 || stateNumber >= MAX_DENSE_STATES
			|| length <= 0 || length > MAX_PRED_DEPTH || (asciiChar & ~0x7F) != 0) {
			return;
		}

		AtomicReferenceArray<PredNode>[] table = byState;
		AtomicReferenceArray<PredNode> row = stateNumber < table.length ? table[stateNumber] : null;
		if (row == null) {
			row = new AtomicReferenceArray<>(ASCII_SLOTS);
			PredNode root = new PredNode(ruleIndices[0], predIndices[0]);
			installChain(root, ruleIndices, predIndices, results, 0, length, target);
			row.set(asciiChar, root);
			int newLen = stateNumber >= table.length
				? Math.max(table.length * 2, stateNumber + 1)
				: table.length;
			AtomicReferenceArray<PredNode>[] nextTable = Arrays.copyOf(table, newLen);
			nextTable[stateNumber] = row;
			byState = nextTable;
			return;
		}

		PredNode cur = row.get(asciiChar);
		if (cur == null) {
			cur = new PredNode(ruleIndices[0], predIndices[0]);
			installChain(cur, ruleIndices, predIndices, results, 0, length, target);
			row.set(asciiChar, cur);
			return;
		}

		mergePath(cur, ruleIndices, predIndices, results, length, target);
	}

	private static void mergePath(PredNode cur,
								  int[] ruleIndices,
								  int[] predIndices,
								  boolean[] results,
								  int length,
								  DFAState target) {
		for (int i = 0; i < length; i++) {
			if (cur.ruleIndex != ruleIndices[i] || cur.predIndex != predIndices[i]) {
				// Defensive: non-matching predicate order; do not corrupt tree.
				return;
			}
			boolean r = results[i];
			Object next = r ? cur.onTrue : cur.onFalse;
			if (i == length - 1) {
				if (next == null) {
					if (r) {
						cur.onTrue = target;
					}
					else {
						cur.onFalse = target;
					}
				}
				return;
			}
			if (next == null) {
				PredNode child = new PredNode(ruleIndices[i + 1], predIndices[i + 1]);
				installChain(child, ruleIndices, predIndices, results, i + 1, length, target);
				if (r) {
					cur.onTrue = child;
				}
				else {
					cur.onFalse = child;
				}
				return;
			}
			if (!(next instanceof PredNode)) {
				// Existing leaf at shorter depth; leave intact.
				return;
			}
			cur = (PredNode) next;
		}
	}

	private static void installChain(PredNode start,
									 int[] ruleIndices,
									 int[] predIndices,
									 boolean[] results,
									 int startIdx,
									 int length,
									 DFAState target) {
		PredNode cur = start;
		for (int i = startIdx; i < length; i++) {
			boolean r = results[i];
			Object next;
			if (i == length - 1) {
				next = target;
			}
			else {
				next = new PredNode(ruleIndices[i + 1], predIndices[i + 1]);
			}
			if (r) {
				cur.onTrue = next;
			}
			else {
				cur.onFalse = next;
			}
			if (next instanceof PredNode) {
				cur = (PredNode) next;
			}
		}
	}
}
