/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.BitSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Bounded shadow full-context DFA cache attached per decision to {@link ATN}
 * when {@link ParserATNSimulator#enable_global_context_dfa} is {@code false}.
 *
 * <p>Avoids repeating uncached transient full-context ATN simulations on
 * recurring SLL-conflict decisions while strictly bounding per-decision state
 * growth ({@value #MAX_SHADOW_STATES} states) and leaving the public
 * {@link DFA#states}, {@link DFA#s0full}, and {@code dumpDFA()} output
 * completely untouched. Any cap overflow, syntax error ({@link ATNSimulator#ERROR}),
 * or EOF cycle falls back transparently to
 * {@link ReachComputation#execTransientFullContextLL}; predicated accept states
 * whose predicates all evaluate to {@code false} throw
 * {@link ParserATNSimulator#noViableAlt} directly to avoid re-evaluating
 * predicates.</p>
 */
final class ShadowFullDFA {

	/** Per-decision hard cap on shadow full-context DFA states. */
	static final int MAX_SHADOW_STATES = 512;

	/** Sentinel precedence value denoting a non-precedence decision. */
	private static final int NON_PRECEDENCE = -1;

	final DFA shadowDfa;
	final int clearEpoch;
	final int structuralEpoch;
	final int[] invokingReturnStates;
	volatile boolean capped;

	private ShadowFullDFA(@NotNull DFA dfa,
						  int clearEpoch,
						  int structuralEpoch,
						  @NotNull int[] invokingReturnStates)
	{
		this.shadowDfa = new DFA(dfa.atnStartState, dfa.decision);
		this.clearEpoch = clearEpoch;
		this.structuralEpoch = structuralEpoch;
		this.invokingReturnStates = invokingReturnStates;
	}

	int stateCount() {
		return shadowDfa.states.size();
	}

	long estimateRetainedBytes() {
		return 32L + org.antlr.v4.runtime.dfa.DfaStats.estimateBytes(shadowDfa);
	}

	/**
	 * Cold-path scratch container keeping {@code expand} and {@code stepAndLink}
	 * within HotSpot's 6-register-argument budget. Pooled via
	 * {@link ThreadScratchPool.ThreadScratch#shadowExpand} with detach-on-borrow
	 * re-entrancy safety and full reference unbinding on release.
	 */
	static final class ExpandScratch {
		ParserATNSimulator sim;
		ShadowFullDFA shadow;
		PredictionContextCache contextCache;
		final ReachConfigSource configs = new ReachConfigSource();
		final ATNConfigSet reach = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
		final ATNConfigSet intermediate = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
		final IntegerList contextElements = new IntegerList(4);
		ATNConfigSet contextConfigs;
		ParserRuleContext rem;

		void bind(@NotNull ParserATNSimulator sim,
				  @NotNull ShadowFullDFA shadow,
				  @NotNull PredictionContextCache contextCache,
				  @NotNull ParserRuleContext rem)
		{
			this.sim = sim;
			this.shadow = shadow;
			this.contextCache = contextCache;
			this.rem = rem;
		}

		void unbind() {
			sim = null;
			shadow = null;
			contextCache = null;
			rem = null;
			configs.release();
			reach.clear();
			intermediate.clear();
			contextElements.clear();
			if (contextConfigs != null) {
				contextConfigs.clear();
			}
		}

		boolean isOversized(int maxCapacity) {
			return reach.isOversized(maxCapacity)
				|| intermediate.isOversized(maxCapacity)
				|| (contextConfigs != null && contextConfigs.isOversized(maxCapacity));
		}

		void trim(int maxCapacity) {
			configs.trim(maxCapacity);
			contextElements.trim(maxCapacity);
		}
	}

	/**
	 * Returns the shadow DFA for {@code dfa}, installing or growing the table when the slot is missing.
	 *
	 * @param atn ATN that owns the shadow table
	 * @param dfa decision DFA; a negative decision number returns {@code null}
	 * @return the current shadow, or {@code null} when the epoch changes during installation
	 */
	@Nullable
	static ShadowFullDFA getOrCreate(@NotNull ATN atn, @NotNull DFA dfa) {
		int decision = dfa.decision;
		if (decision < 0) {
			return null;
		}
		int epoch = dfa.getClearEpoch();
		int structuralEpoch = atn.structuralEpoch();
		AtomicReferenceArray<ShadowFullDFA> tables = atn.shadowFullDfas;
		if (tables != null && decision < tables.length()) {
			return getOrInstallInSlot(atn, tables, dfa, decision, epoch, structuralEpoch);
		}
		return allocateOrGrowAndGet(atn, dfa, decision, epoch, structuralEpoch);
	}

	/**
	 * Reuses the shared flat invoking-return-state table from any existing
	 * {@link ShadowFullDFA} in {@code tables} matching {@code structuralEpoch},
	 * or builds a fresh table once per {@link ATN} structural epoch.
	 *
	 * @param atn ATN whose shadows are searched
	 * @param tables existing shadow array, or {@code null}
	 * @param structuralEpoch epoch a reused table must match
	 * @return a shared or newly built invoking-return-state array
	 * @since 4.13.2.25
	 */
	@NotNull
	static int[] resolveInvokingReturnStates(@NotNull ATN atn,
											 @Nullable AtomicReferenceArray<ShadowFullDFA> tables,
											 int structuralEpoch)
	{
		if (tables != null) {
			for (int i = 0, n = tables.length(); i < n; i++) {
				ShadowFullDFA existing = tables.get(i);
				if (existing != null && existing.structuralEpoch == structuralEpoch) {
					return existing.invokingReturnStates;
				}
			}
		}
		return InvokingReturnStateSupport.buildInvokingReturnStates(atn);
	}

	@Nullable
	private static ShadowFullDFA getOrInstallInSlot(@NotNull ATN atn,
													@NotNull AtomicReferenceArray<ShadowFullDFA> tables,
													@NotNull DFA dfa,
													int decision,
													int epoch,
													int structuralEpoch)
	{
		ShadowFullDFA existing = tables.get(decision);
		if (existing != null && existing.clearEpoch == epoch && existing.structuralEpoch == structuralEpoch) {
			return existing;
		}
		ShadowFullDFA created = new ShadowFullDFA(dfa, epoch, structuralEpoch,
			resolveInvokingReturnStates(atn, tables, structuralEpoch));
		if (dfa.getClearEpoch() != epoch || atn.structuralEpoch() != structuralEpoch || atn.shadowFullDfas != tables) {
			return null;
		}
		if (tables.compareAndSet(decision, existing, created)) {
			if (atn.structuralEpoch() != structuralEpoch) {
				synchronized (atn.shadowFullDfaLock) {
					if (atn.shadowFullDfas == tables) {
						atn.shadowFullDfas = null;
					}
				}
				return null;
			}
			return created;
		}
		ShadowFullDFA winner = tables.get(decision);
		return (winner != null && winner.clearEpoch == epoch
			&& winner.structuralEpoch == structuralEpoch
			&& atn.structuralEpoch() == structuralEpoch) ? winner : null;
	}

	@Nullable
	private static ShadowFullDFA allocateOrGrowAndGet(@NotNull ATN atn,
													  @NotNull DFA dfa,
													  int decision,
													  int epoch,
													  int structuralEpoch)
	{
		synchronized (atn.shadowFullDfaLock) {
			if (dfa.getClearEpoch() != epoch || atn.structuralEpoch() != structuralEpoch) {
				return null;
			}
			AtomicReferenceArray<ShadowFullDFA> tables = atn.shadowFullDfas;
			if (tables != null && decision < tables.length()) {
				return getOrInstallInSlot(atn, tables, dfa, decision, epoch, structuralEpoch);
			}
			int count = Math.max(atn.decisionToDFA.length, decision + 1);
			AtomicReferenceArray<ShadowFullDFA> grown = new AtomicReferenceArray<ShadowFullDFA>(count);
			if (tables != null) {
				for (int i = 0, n = tables.length(); i < n; i++) {
					ShadowFullDFA e = tables.get(i);
					if (e != null && e.structuralEpoch == structuralEpoch) {
						grown.lazySet(i, e);
					}
				}
			}
			ShadowFullDFA created = new ShadowFullDFA(dfa, epoch, structuralEpoch,
				resolveInvokingReturnStates(atn, tables, structuralEpoch));
			if (dfa.getClearEpoch() != epoch || atn.structuralEpoch() != structuralEpoch) {
				return null;
			}
			grown.lazySet(decision, created);
			atn.shadowFullDfas = grown;
			if (atn.structuralEpoch() != structuralEpoch) {
				atn.shadowFullDfas = null;
				return null;
			}
			return created;
		}
	}

	/**
	 * Zero-allocation, lock-free warm shadow full-context prediction attempted
	 * before {@link TokenStream#mark()} and {@link ThreadScratchPool} checkout
	 * on {@link CommonTokenStream} inputs.
	 *
	 * @param sim simulator requesting the prediction
	 * @param dfa decision DFA
	 * @param input token stream; other stream classes are not attempted
	 * @param startIndex token index where prediction started
	 * @param outerContext invoking context
	 * @param precedence {@code true} when {@code dfa} is a precedence DFA
	 * @return the predicted alternative, or {@link ATN#INVALID_ALT_NUMBER} when this path does not apply
	 */
	static int tryWarmPredict(@NotNull ParserATNSimulator sim,
							  @NotNull DFA dfa,
							  @NotNull TokenStream input,
							  int startIndex,
							  @NotNull ParserRuleContext outerContext,
							  boolean precedence)
	{
		if (ATN.anyEvictorActive) {
			DfaEvictor.touchDecisionIfActive(sim.atn, dfa.decision);
		}
		if (sim.enable_global_context_dfa || !sim.isBaseSimulator
			|| ParserATNSimulator.debug || ParserATNSimulator.dfa_debug || sim.snapshotStartState()
			|| input.getClass() != CommonTokenStream.class
			|| sim.reportAmbiguities || sim.getPredictionMode() == PredictionMode.LL_EXACT_AMBIG_DETECTION
			|| ReachComputation.needsContextSensitivityReport(sim)) {
			return ATN.INVALID_ALT_NUMBER;
		}
		int decision = dfa.decision;
		if (decision < 0 || startIndex < 0) {
			return ATN.INVALID_ALT_NUMBER;
		}
		AtomicReferenceArray<ShadowFullDFA> tables = sim.atn.shadowFullDfas;
		if (tables == null || decision >= tables.length()) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ShadowFullDFA shadow = tables.get(decision);
		if (shadow == null || shadow.clearEpoch != dfa.getClearEpoch()
			|| shadow.structuralEpoch != sim.atn.structuralEpoch()) {
			return ATN.INVALID_ALT_NUMBER;
		}
		int prec = NON_PRECEDENCE;
		if (precedence) {
			if (sim.parser == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
			prec = sim.parser.getPrecedence();
			if (prec < 0) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}
		DFAState s = resolveWarmStart(shadow, prec);
		return s != null
			? walkWarmCommon(sim, s, shadow.invokingReturnStates, (CommonTokenStream) input, startIndex, outerContext)
			: ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Attempts bounded full-context prediction using the decision's shadow DFA.
	 *
	 * @param sim active {@link ParserATNSimulator}
	 * @param dfa decision {@link DFA} whose shadow cache is queried
	 * @param input input token stream
	 * @param startIndex token index at which decision prediction began
	 * @param outerContext parser rule context invoking the decision
	 * @param precedence {@code true} if {@code dfa} is a precedence DFA
	 * @return predicted alternative ({@code >= 1}), or {@link ATN#INVALID_ALT_NUMBER}
	 *         when the caller should fall back to {@link ReachComputation#execTransientFullContextLL}
	 */
	static int predict(@NotNull ParserATNSimulator sim,
					   @NotNull DFA dfa,
					   @NotNull TokenStream input,
					   int startIndex,
					   @NotNull ParserRuleContext outerContext,
					   boolean precedence)
	{
		if (startIndex < 0) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ShadowFullDFA shadow = getOrCreate(sim.atn, dfa);
		if (shadow == null) {
			return ATN.INVALID_ALT_NUMBER;
		}
		int prec = NON_PRECEDENCE;
		if (precedence) {
			if (sim.parser == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
			prec = sim.parser.getPrecedence();
			if (prec < 0) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}

		// Phase 1: lock-free, allocation-free warm walk (cursorless on CommonTokenStream).
		DFAState start = resolveWarmStart(shadow, prec);
		if (start != null) {
			int warm = input.getClass() == CommonTokenStream.class
				? walkWarmCommon(sim, start, shadow.invokingReturnStates, (CommonTokenStream) input, startIndex, outerContext)
				: walkWarmGeneric(sim, start, shadow.invokingReturnStates, input, startIndex, outerContext);
			if (warm != ATN.INVALID_ALT_NUMBER) {
				return warm;
			}
		}

		if (shadow.capped) {
			return ATN.INVALID_ALT_NUMBER;
		}
		// Phase 2: bounded cold expansion into shadow.shadowDfa.
		return expand(sim, shadow, input, startIndex, outerContext, prec);
	}

	@Nullable
	private static DFAState resolveWarmStart(@NotNull ShadowFullDFA shadow, int prec) {
		return prec >= 0
			? shadow.shadowDfa.getPrecedenceStartState(prec, true)
			: shadow.shadowDfa.s0full.get();
	}

	private static int fastReturnStateOrNeg(int[] retTable, ParserRuleContext rem) {
		int inv = rem.invokingState;
		return (inv >= 0 && inv < retTable.length) ? retTable[inv] : Integer.MIN_VALUE;
	}

	@Nullable
	private static ParserRuleContext nextParent(@NotNull ParserRuleContext rem) {
		return rem.isEmpty() ? null : rem.getParent();
	}

	/**
	 * Exception-free, 6-GPR cursorless warm walk on {@link CommonTokenStream}
	 * kept strictly below HotSpot C2's {@code FreqInlineSize} ({@code <= 325 B}).
	 */
	private static int walkWarmCommon(@NotNull ParserATNSimulator sim,
									  @NotNull DFAState s,
									  @NotNull int[] retTable,
									  @NotNull CommonTokenStream cts,
									  int startIndex,
									  @NotNull ParserRuleContext outerContext)
	{
		ParserRuleContext rem = outerContext;
		while (rem != null && s.isContextSensitive()) {
			int rs = fastReturnStateOrNeg(retTable, rem);
			if (rs < 0) {
				rem = InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, retTable, rem);
				rs = InvokingReturnStateSupport.resolveReturnStateSlow(sim, retTable, rem);
			}
			s = s.getContextTarget(rs);
			if (s == null) return ATN.INVALID_ALT_NUMBER;
			rem = nextParent(rem);
		}
		if (s.isContextSensitive()) return ATN.INVALID_ALT_NUMBER;
		if (s.isAcceptState()) return resolveAccept(sim, s, cts, outerContext, startIndex);
		int t = cts.LA(1);
		int bufIdx = cts.index();
		boolean sawEof = false;
		while (true) {
			DFAState prefetched = s.getTarget(t);
			if (s.contextSymbolAfterEdge(t)) {
				do {
					if (rem == null) return ATN.INVALID_ALT_NUMBER;
					int rs = fastReturnStateOrNeg(retTable, rem);
					if (rs < 0) {
						rem = InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, retTable, rem);
						rs = InvokingReturnStateSupport.resolveReturnStateSlow(sim, retTable, rem);
					}
					DFAState next = s.getContextTarget(rs);
					if (next == null) return ATN.INVALID_ALT_NUMBER;
					rem = nextParent(rem);
					s = next;
				} while (s.contextSymbolAfterEdge(t));
				if (s.isAcceptState()) return resolveAccept(sim, s, cts, outerContext, startIndex);
				prefetched = s.getTarget(t);
			}
			if (prefetched == null || prefetched == ATNSimulator.ERROR) return ATN.INVALID_ALT_NUMBER;
			s = prefetched;
			if (s.isAcceptState()) return resolveAccept(sim, s, cts, outerContext, startIndex);
			if (t != IntStream.EOF) {
				long packed = cts.nextOnChannelIndexAndType(bufIdx);
				if (packed < 0L) return ATN.INVALID_ALT_NUMBER;
				bufIdx = (int) (packed >>> 32);
				t = (int) packed;
			}
			else if (sawEof) return ATN.INVALID_ALT_NUMBER;
			else sawEof = true;
		}
	}

	private static int walkWarmGeneric(@NotNull ParserATNSimulator sim,
									   @NotNull DFAState s,
									   @NotNull int[] retTable,
									   @NotNull TokenStream input,
									   int startIndex,
									   @NotNull ParserRuleContext outerContext)
	{
		ParserRuleContext rem = outerContext;
		while (rem != null && s.isContextSensitive()) {
			int rs = fastReturnStateOrNeg(retTable, rem);
			if (rs < 0) {
				rem = InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, retTable, rem);
				rs = InvokingReturnStateSupport.resolveReturnStateSlow(sim, retTable, rem);
			}
			s = s.getContextTarget(rs);
			if (s == null) return ATN.INVALID_ALT_NUMBER;
			rem = nextParent(rem);
		}
		if (s.isContextSensitive()) return ATN.INVALID_ALT_NUMBER;
		int t = input.LA(1);
		boolean sawEof = false;
		try {
			if (s.isAcceptState()) return resolveAccept(sim, s, input, outerContext, startIndex);
			while (true) {
				DFAState prefetched = s.getTarget(t);
				while (s.contextSymbolAfterEdge(t)) {
					if (rem == null) return ATN.INVALID_ALT_NUMBER;
					int rs = fastReturnStateOrNeg(retTable, rem);
					if (rs < 0) {
						rem = InvokingReturnStateSupport.skipOptimizedTailCallsFast(sim, retTable, rem);
						rs = InvokingReturnStateSupport.resolveReturnStateSlow(sim, retTable, rem);
					}
					DFAState next = s.getContextTarget(rs);
					if (next == null) return ATN.INVALID_ALT_NUMBER;
					rem = nextParent(rem);
					s = next;
					prefetched = s.getTarget(t);
				}
				if (s.isAcceptState()) {
					if (input.index() != startIndex) {
						input.seek(startIndex);
					}
					return resolveAccept(sim, s, input, outerContext, startIndex);
				}
				if (prefetched == null || prefetched == ATNSimulator.ERROR) {
					return ATN.INVALID_ALT_NUMBER;
				}
				s = prefetched;
				if (s.isAcceptState()) {
					if (input.index() != startIndex) {
						input.seek(startIndex);
					}
					return resolveAccept(sim, s, input, outerContext, startIndex);
				}
				if (t != IntStream.EOF) {
					input.consume();
					t = input.LA(1);
				}
				else if (sawEof) {
					return ATN.INVALID_ALT_NUMBER;
				}
				else {
					sawEof = true;
				}
			}
		}
		finally {
			if (input.index() != startIndex) {
				input.seek(startIndex);
			}
		}
	}

	private static int resolveAccept(@NotNull ParserATNSimulator sim,
									 @NotNull DFAState s,
									 @NotNull TokenStream input,
									 @NotNull ParserRuleContext outerContext,
									 int startIndex)
	{
		DFAState.PredPrediction[] preds = s.predicates;
		if (preds == null) {
			return s.getPrediction();
		}
		int alt = sim.evalPredicatesFast(preds, s.getPredTree(), input, outerContext, false, sim.activePredMemo(startIndex));
		if (alt == ATN.INVALID_ALT_NUMBER) {
			throw sim.noViableAlt(input, outerContext, s.configs, startIndex);
		}
		return alt;
	}

	private static int expand(@NotNull ParserATNSimulator sim,
							  @NotNull ShadowFullDFA shadow,
							  @NotNull TokenStream input,
							  int startIndex,
							  @NotNull ParserRuleContext outerContext,
							  int prec)
	{
		final ParserATNSimulator.SimulatorScratch sc = sim.scratch;
		final ThreadScratchPool.ThreadScratch ts = sc != null ? sc.activePool : null;
		ExpandScratch ex = null;
		if (ts != null) {
			ex = ts.shadowExpand;
			if (ex != null) {
				// Detach before use so re-entrant semantic-predicate parses never alias this scratch.
				ts.shadowExpand = null;
			}
		}
		if (ex == null) {
			ex = new ExpandScratch();
		}
		ex.bind(sim, shadow, sim.obtainContextCache(), outerContext);

		try {
			DFAState s = resolveOrBuildStart(ex, outerContext, prec);
			if (s == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
			int t = input.LA(1);
			boolean sawEof = false;

			while (true) {
				DFAState prefetched = s.getTarget(t);
				boolean needContextStep = false;
				while (s.contextSymbolAfterEdge(t)) {
					if (ex.rem == null) {
						return ATN.INVALID_ALT_NUMBER;
					}
					ex.rem = InvokingReturnStateSupport.skipOptimizedTailCalls(sim.atn, ex.rem, sim.optimize_tail_calls);
					DFAState next = s.getContextTarget(sim.getReturnState(ex.rem));
					if (next == null) {
						needContextStep = true;
						break;
					}
					ex.rem = ex.rem.isEmpty() ? null : ex.rem.getParent();
					s = next;
					prefetched = s.getTarget(t);
				}
				if (!needContextStep && s.isAcceptState()) {
					if (input.index() != startIndex) {
						input.seek(startIndex);
					}
					return resolveAccept(sim, s, input, outerContext, startIndex);
				}
				if (!needContextStep && prefetched != null) {
					if (prefetched == ATNSimulator.ERROR) {
						return ATN.INVALID_ALT_NUMBER;
					}
					s = prefetched;
				}
				else {
					DFAState next = stepAndLink(ex, s, t);
					if (next == null) {
						return ATN.INVALID_ALT_NUMBER;
					}
					s = next;
				}

				if (s.isAcceptState()) {
					if (input.index() != startIndex) {
						input.seek(startIndex);
					}
					return resolveAccept(sim, s, input, outerContext, startIndex);
				}
				if (t != IntStream.EOF) {
					input.consume();
					t = input.LA(1);
				}
				else if (sawEof) {
					return ATN.INVALID_ALT_NUMBER;
				}
				else {
					sawEof = true;
				}
			}
		}
		finally {
			ex.unbind();
			if (ts != null && ts.shadowExpand == null) {
				ts.shadowExpand = ex;
				ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_SHADOW_EXPAND;
			}
			if (input.index() != startIndex) {
				input.seek(startIndex);
			}
		}
	}

	@Nullable
	private static DFAState resolveOrBuildStart(@NotNull ExpandScratch ex,
												@NotNull ParserRuleContext globalContext,
												int prec)
	{
		ParserATNSimulator sim = ex.sim;
		ShadowFullDFA shadow = ex.shadow;
		DFA sdfa = shadow.shadowDfa;
		boolean precedence = prec >= 0;
		DFAState s = precedence ? sdfa.getPrecedenceStartState(prec, true) : sdfa.s0full.get();
		ParserRuleContext rem = ex.rem;
		PredictionContext initialContext = PredictionContext.EMPTY_FULL;
		int previousContext = PredictionContext.EMPTY_FULL_STATE_KEY;
		int consumedFrames = 0;
		boolean sawMissingEdge = false;

		while (rem != null && s != null && s.isContextSensitive()) {
			rem = InvokingReturnStateSupport.skipOptimizedTailCalls(sim.atn, rem, sim.optimize_tail_calls);
			int retState = sim.getReturnState(rem);
			DFAState next = s.getContextTarget(retState);
			if (next == null) {
				// Rebuild initialContext for frames consumed so far, then append retState.
				initialContext = buildPrefixContext(sim, globalContext, consumedFrames, retState, ex.contextCache);
				previousContext = retState;
				rem = rem.isEmpty() ? null : rem.getParent();
				sawMissingEdge = true;
				break;
			}
			consumedFrames++;
			rem = rem.isEmpty() ? null : rem.getParent();
			s = next;
		}
		if (s != null) {
			if (!s.isContextSensitive()) {
				ex.rem = rem;
				return s;
			}
			if (rem == null && !sawMissingEdge) {
				// Exhausted caller context without hitting a missing edge while still on a
				// context-sensitive state: fall back safely rather than corrupting s.
				return null;
			}
		}

		ATNState p = sdfa.atnStartState;
		boolean filterPrec = precedence && sim.parser != null;
		EpsilonClosure ec = sim.epsilonClosure();
		ATNConfigSet startConfigs = ex.reach;
		ATNConfigSet precFiltered = filterPrec ? ex.intermediate : null;

		while (true) {
			startConfigs.clear();
			boolean hasMoreContext = rem != null;
			if (!hasMoreContext) {
				startConfigs.setOutermostConfigSet(true);
			}
			ec.closeStartTransitions(p, initialContext, startConfigs, hasMoreContext, ex.contextCache, filterPrec, globalContext);
			boolean stepIntoGlobal = startConfigs.getDipsIntoOuterContext();

			ATNConfigSet toStore;
			if (filterPrec) {
				precFiltered.clear();
				if (!hasMoreContext) {
					precFiltered.setOutermostConfigSet(true);
				}
				sim.applyPrecedenceFilterInto(startConfigs, globalContext, ex.contextCache, precFiltered);
				toStore = precFiltered;
			}
			else {
				toStore = startConfigs;
			}
			DFAState next = addShadowState(sim, shadow, toStore, ex.contextCache);
			if (next == null) {
				return null;
			}
			if (stepIntoGlobal) {
				next.setContextSensitive(sim.atn);
			}

			if (s == null) {
				if (!precedence) {
					AtomicReference<DFAState> ref = sdfa.s0full;
					if (!ref.compareAndSet(null, next)) {
						DFAState existing = ref.get();
						if (existing != null) {
							next = existing;
						}
					}
				}
				else {
					sdfa.setPrecedenceStartState(prec, true, next);
				}
			}
			else {
				s.setContextTarget(previousContext, next);
			}
			s = next;

			if (!stepIntoGlobal) {
				break;
			}
			rem = InvokingReturnStateSupport.skipOptimizedTailCalls(sim.atn, rem, sim.optimize_tail_calls);
			int nextCtxElem = sim.getReturnState(rem);
			rem = rem.isEmpty() ? null : rem.getParent();
			if (nextCtxElem != PredictionContext.EMPTY_FULL_STATE_KEY) {
				initialContext = initialContext.appendContext(nextCtxElem, ex.contextCache);
			}
			previousContext = nextCtxElem;
		}
		ex.rem = rem;
		return s;
	}

	@NotNull
	private static PredictionContext buildPrefixContext(@NotNull ParserATNSimulator sim,
														@NotNull ParserRuleContext globalContext,
														int consumedFrames,
														int nextRetState,
														@NotNull PredictionContextCache contextCache)
	{
		PredictionContext ctx = PredictionContext.EMPTY_FULL;
		ParserRuleContext cur = globalContext;
		for (int i = 0; i < consumedFrames && cur != null; i++) {
			cur = InvokingReturnStateSupport.skipOptimizedTailCalls(sim.atn, cur, sim.optimize_tail_calls);
			int r = sim.getReturnState(cur);
			if (r != PredictionContext.EMPTY_FULL_STATE_KEY) {
				ctx = ctx.appendContext(r, contextCache);
			}
			cur = cur.isEmpty() ? null : cur.getParent();
		}
		if (nextRetState != PredictionContext.EMPTY_FULL_STATE_KEY) {
			ctx = ctx.appendContext(nextRetState, contextCache);
		}
		return ctx;
	}

	@Nullable
	private static DFAState stepAndLink(@NotNull ExpandScratch ex, @NotNull DFAState s, int t) {
		ParserATNSimulator sim = ex.sim;
		ShadowFullDFA shadow = ex.shadow;
		PredictionContextCache contextCache = ex.contextCache;
		ReachConfigSource configs = ex.configs;
		ATNConfigSet reach = ex.reach;
		ATNConfigSet intermediate = ex.intermediate;
		IntegerList contextElements = ex.contextElements;
		ParserRuleContext rem = ex.rem;

		configs.reset(s.configs);
		contextElements.clear();

		ReachComputation rc = sim.reachComputation();
		EpsilonClosure ec = sim.epsilonClosure();
		ATNConfigSet result;
		boolean stepIntoGlobal;
		try {
			do {
				reach.clear();
				boolean hasMoreContext = rem != null;
				if (!hasMoreContext) {
					reach.setOutermostConfigSet(true);
				}
				result = rc.matchAndClose(
					configs.directArray(), configs, configs.size(), t,
					true, hasMoreContext, true, intermediate, reach, contextCache, ec);
				// When t == EOF and filterEofStopStates returned intermediate, dipsIntoOuterContext
				// lives on reach rather than intermediate: fall back to transient LL to preserve exact semantics.
				if (t == IntStream.EOF && hasMoreContext && reach.getDipsIntoOuterContext() && result != reach) {
					return null;
				}
				stepIntoGlobal = result.getDipsIntoOuterContext();
				if (stepIntoGlobal) {
					rem = InvokingReturnStateSupport.skipOptimizedTailCalls(sim.atn, rem, sim.optimize_tail_calls);
					int nextCtxElem = sim.getReturnState(rem);
					rem = rem.isEmpty() ? null : rem.getParent();
					contextElements.add(nextCtxElem);
					if (nextCtxElem != PredictionContext.EMPTY_FULL_STATE_KEY) {
						configs.appendContext(nextCtxElem, contextCache);
					}
				}
			} while (stepIntoGlobal);
		}
		finally {
			configs.release();
		}

		if (result.isEmpty()) {
			return null;
		}
		DFAState to = addShadowState(sim, shadow, result, contextCache);
		if (to == null) {
			return null;
		}

		DFAState from = s;
		int ctxCount = contextElements.size();
		for (int i = 0; i < ctxCount; i++) {
			int ctxElem = contextElements.get(i);
			if (ctxElem == PredictionContext.EMPTY_FULL_STATE_KEY && from.configs.isOutermostConfigSet()) {
				continue;
			}
			DFAState next = from.getContextTarget(ctxElem);
			if (next == null) {
				next = addShadowContextState(ex, from.configs, ctxElem);
				if (next == null) {
					return null;
				}
				from.setContextSensitive(sim.atn);
				from.setContextTarget(ctxElem, next);
			}
			else {
				from.setContextSensitive(sim.atn);
			}
			from.setContextSymbol(t);
			from = next;
		}
		from.setTarget(t, to);
		ex.rem = rem;
		return to;
	}

	/**
	 * Shared context-append core used by {@link ParserATNSimulator#addDFAContextState}
	 * and {@link #addShadowContextState} to append {@code returnContext} onto every
	 * config in {@code configs} while deduplicating repeated DAG contexts.
	 *
	 * @param sim active {@link ParserATNSimulator}
	 * @param configs source ATN configurations
	 * @param returnContext invoking return state appended to each configuration's context
	 * @param contextCache optional prediction-context interning cache, or {@code null}
	 * @param dest destination configuration set receiving transformed configurations
	 */
	static void appendContextToConfigs(@NotNull ParserATNSimulator sim,
									   @NotNull ATNConfigSet configs,
									   int returnContext,
									   @Nullable PredictionContextCache contextCache,
									   @NotNull ATNConfigSet dest)
	{
		final int n = configs.size();
		ContextIdentityMap visited = null;
		try {
			PredictionContextCache cache = contextCache != null ? contextCache : PredictionContextCache.UNCACHED;
			final PredictionContext fullSuffix = PredictionContext.EMPTY_FULL.getChild(returnContext);
			PredictionContext localSuffix = null;
			for (int i = 0; i < n; i++) {
				ATNConfig config = configs.get(i);
				PredictionContext ctx = config.getContext();
				PredictionContext appended;
				if (ctx == PredictionContext.EMPTY_FULL) {
					appended = fullSuffix;
				}
				else if (ctx == PredictionContext.EMPTY_LOCAL) {
					if (localSuffix == null) {
						localSuffix = PredictionContext.EMPTY_LOCAL.getChild(returnContext);
					}
					appended = localSuffix;
				}
				else {
					if (visited == null) {
						visited = sim.borrowOptimizeVisited();
					}
					appended = ArrayPredictionContext.appendContext(ctx, fullSuffix, visited, cache);
				}
				dest.add(config.transform(config.getState(), appended, false));
			}
		}
		finally {
			if (visited != null) {
				sim.returnOptimizeVisited(visited);
			}
		}
	}

	@Nullable
	private static DFAState addShadowContextState(@NotNull ExpandScratch ex,
												  @NotNull ATNConfigSet configs,
												  int returnContext)
	{
		if (returnContext == PredictionContext.EMPTY_FULL_STATE_KEY) {
			ATNConfigSet copy = configs.clone(true);
			copy.setOutermostConfigSet(true);
			return addShadowState(ex.sim, ex.shadow, copy, ex.contextCache);
		}
		ATNConfigSet contextConfigs = ex.contextConfigs;
		if (contextConfigs == null) {
			contextConfigs = new ATNConfigSet(configs.size());
			ex.contextConfigs = contextConfigs;
		}
		else {
			contextConfigs.clear();
		}
		appendContextToConfigs(ex.sim, configs, returnContext, ex.contextCache, contextConfigs);
		return addShadowState(ex.sim, ex.shadow, contextConfigs, ex.contextCache);
	}

	@Nullable
	private static DFAState addShadowState(@NotNull ParserATNSimulator sim,
										   @NotNull ShadowFullDFA shadow,
										   @NotNull ATNConfigSet configs,
										   @NotNull PredictionContextCache contextCache)
	{
		DFA sdfa = shadow.shadowDfa;
		DFAState probe = null;
		if (!sdfa.states.isEmpty()) {
			probe = new DFAState(sdfa, configs);
			DFAState existing = sdfa.states.get(probe);
			if (existing != null) {
				return existing;
			}
		}
		if (!configs.isReadOnly()) {
			if (configs.getConflictInfo() == null
				&& configs.getUniqueAlt() == ATN.INVALID_ALT_NUMBER
				&& configs.size() > 1) {
				ConflictInfo detected = sim.conflictDetector().detect(configs, contextCache, false);
				if (detected != null) {
					configs.setConflictInfo(detected);
					if (!sdfa.states.isEmpty()) {
						if (probe == null) {
							probe = new DFAState(sdfa, configs);
						}
						DFAState existing = sdfa.states.get(probe);
						if (existing != null) {
							return existing;
						}
					}
				}
			}
			configs.optimizeConfigs(sim);
		}
		if (sdfa.states.size() >= MAX_SHADOW_STATES) {
			shadow.capped = true;
			return null;
		}
		DFAState newState = new DFAState(sdfa, configs.clone(true));
		int predictedAlt = !configs.isEmpty() && configs.getUniqueAlt() != ATN.INVALID_ALT_NUMBER
			? configs.getUniqueAlt()
			: sim.getUniqueAlt(configs);
		if (predictedAlt != ATN.INVALID_ALT_NUMBER) {
			newState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(predictedAlt));
		}
		else {
			BitSet conflictingAlts = configs.getConflictingAlts();
			if (conflictingAlts != null) {
				newState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(conflictingAlts.nextSetBit(0)));
			}
		}
		if (newState.isAcceptState() && configs.hasSemanticContext()) {
			DecisionState ds = sim.atn.getDecisionState(sdfa.decision);
			sim.predicateDFAState(newState, configs, ds.getNumberOfTransitions());
		}
		return sdfa.addState(newState);
	}
}
