/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Set;

/**
 * Unified epsilon-closure engine for adaptive LL(*) prediction.
 *
 * <p>Combines:</p>
 * <ul>
 *   <li>Rebindable pooled scratch ownership ({@link #rebind}/{@link #unbind})
 *       so per-file parser instances share one warm engine per worker thread
 *       without leaking {@link ParserATNSimulator} or {@link ATN} references;</li>
 *   <li>Single unified {@link ClosureVisitedSet} extending {@link OpenTableBase}
 *       for zero-allocation rule-stop deduplication, intra-rule cycle guards,
 *       and configuration busy-set checks on every rule push (including all BFS
 *       waves and tail calls);</li>
 *   <li>A 2-fresh-occurrence return-state cycle bound (active push stack in
 *       recursive closure, static zero-token rule-call acyclicity bypass via
 *       {@link ATNStaticSummary#hasZeroTokenRuleCycle}, and wave-bounded
 *       iterative fresh-push arena in {@link FreshReturnTracker})
 *       preserving second-entry nullable follows while guaranteeing termination
 *       on left-recursive ATNs without traversing pre-existing
 *       {@link PredictionContext} chains;</li>
 *   <li>Epoch-validated {@link ATNStaticSummary.NoPredEpsilonSummary} dispatch
 *       for intra-rule epsilon collapses and one-hop predicate-blind SLL
 *       {@code EMPTY_LOCAL} rule-stop return memos via
 *       {@link #applyNoPredSummary};</li>
 *   <li>A single closure walker ({@link #walk}) shared between monomorphic base
 *       {@link ParserATNSimulator} execution and virtual overriding subclasses.</li>
 * </ul>
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.
 * {@link #closureBusy} is typed as {@link Set}{@code <ATNConfig>} at the
 * protected simulator SPI boundary so zero HPPC types leak.</p>
 */
final class EpsilonClosure {
	/** Hop threshold before engaging intra-rule cycle deduplication on cyclic ATNs. */
	static final int EPSILON_CYCLE_GUARD_THRESHOLD = 64;

	@Nullable
	ParserATNSimulator simulator;

	/** Retained busy set for right-recursion / EOF* guards (JDK {@link Set} at SPI). */
	private final OpenAddressedHashSet<ATNConfig> closureBusy =
		new OpenAddressedHashSet<>(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/** Unified zero-allocation visited set for rule-stop, rule-push, and intra-rule cycle guards. */
	final ClosureVisitedSet visited =
		new ClosureVisitedSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/** Retained double-buffered BFS wave worklist. */
	final BfsClosureWorklist bfsWorklist = new BfsClosureWorklist();

	/**
	 * Lazily allocated wave-bounded fresh-push tracker (allocated on the first
	 * tracked BFS rule push inside {@link #close} when {@code !direct},
	 * {@code treatEofAsEpsilon}, {@code summary == null}, or
	 * {@code hasZeroTokenRuleCycle}).
	 */
	@Nullable
	FreshReturnTracker returnTracker;

	/** True only while executing inside {@link #close} or {@link #closeStartTransitions}. */
	boolean inClose;

	// Call-scoped invariant closure state bound during a single traversal and cleared/restored in finally.
	ATNConfigSet curConfigs;
	ATNConfigSet curIntermediate;
	Set<ATNConfig> curBusy;
	PredictionContextCache curContextCache;
	ATNState[] curStates;
	ATNStaticSummary curSummary;
	int curSummaryEpoch;
	boolean curHasMoreContexts;
	boolean curTreatEofAsEpsilon;
	boolean curDirect;
	boolean curOptimizeTailCalls;
	boolean curTailCallPreservesSll;
	boolean curFilterPrecedence;
	boolean curTrackReturnCycles;
	boolean curNextIsBufferA;
	ParserRuleContext curPrecContext;
	int curEpsDepth;
	int curBfsWave;
	/**
	 * Active config's wave-fresh handle in {@link #returnTracker} ({@code 0} on
	 * acyclic/wave-0 paths). Callees read it and must preserve its entry value
	 * on normal return; {@link #walk}, {@link #closeRuleStop}, and
	 * {@link #closeOne} restore it whenever they pop or rebind it.
	 */
	int curFreshId;

	// Recursive non-tail push return-state stack (fresh pushes during this closure only; 0 cost in BFS).
	private int[] activePushReturns = new int[32];
	int activePushTop;

	/** Max pooled {@link ATNStaticSummary.MemoScratch} visited-stamp length (128 KiB inside SoftReference). */
	private static final int MAX_POOLED_MEMO_VISITED = 32768;

	@Nullable
	ATNStaticSummary.MemoScratch memoScratch;

	/**
	 * Returns the pooled memo scratch, creating it on first use.
	 * @return the scratch
	 */
	@NotNull
	ATNStaticSummary.MemoScratch memoScratch() {
		ATNStaticSummary.MemoScratch sc = memoScratch;
		if (sc == null) {
			sc = new ATNStaticSummary.MemoScratch();
			memoScratch = sc;
		}
		return sc;
	}

	/**
	 * Creates a closure engine bound to {@code simulator}.
	 * @param simulator owning simulator, or {@code null} before the first bind
	 */
	EpsilonClosure(@Nullable ParserATNSimulator simulator) { this.simulator = simulator; }

	/**
	 * Binds this pooled engine to {@code sim} for a single cold prediction session.
	 *
	 * @param sim simulator that owns this closure for the session
	 */
	void rebind(@NotNull ParserATNSimulator sim) { this.simulator = sim; }

	/** Drops the {@link ParserATNSimulator} reference on pool return and trims oversized memo scratch independently. */
	void unbind() {
		this.simulator = null;
		if (memoScratch != null
			&& memoScratch.isOversized(MAX_POOLED_MEMO_VISITED, ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY)) {
			memoScratch = null;
		}
		if (inClose) {
			unbindDirty();
		}
	}

	private void unbindDirty() {
		this.inClose = false;
		clearCallState();
		shrinkActivePushReturns();
		closureBusy.clear();
		visited.clear();
		bfsWorklist.clearBuffers();
		memoScratch = null;
		if (returnTracker != null) {
			returnTracker.clearAndTrim();
		}
	}

	void shrinkActivePushReturns() {
		if (activePushReturns.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
			activePushReturns = new int[32];
		}
	}

	boolean isOversized(int maxCap) {
		return visited.isOversized(maxCap)
			|| bfsWorklist.isOversized(maxCap)
			|| activePushReturns.length > maxCap
			|| (returnTracker != null && returnTracker.isOversized(maxCap));
	}

	private void clearCallState() {
		curConfigs = null;
		curIntermediate = null;
		curBusy = null;
		curContextCache = null;
		curStates = null;
		curSummary = null;
		curSummaryEpoch = 0;
		curFilterPrecedence = false;
		curTrackReturnCycles = false;
		curNextIsBufferA = false;
		curPrecContext = null;
		curEpsDepth = 0;
		curBfsWave = 0;
		curFreshId = 0;
		activePushTop = 0;
	}

	private void initCloseSession(@NotNull ParserATNSimulator sim, @NotNull ATNConfigSet configs,
								  @NotNull PredictionContextCache contextCache,
								  @Nullable ATNStaticSummary summary, int summaryEpoch,
								  boolean hasMoreContext, boolean treatEofAsEpsilon, boolean direct,
								  boolean filterPrecedence, @Nullable ParserRuleContext precContext,
								  boolean trackReturnCycles)
	{
		inClose = true;
		curConfigs = configs;
		curIntermediate = null;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = sim.atn.statesSnapshot;
		curSummary = summary;
		curSummaryEpoch = summaryEpoch;
		curHasMoreContexts = hasMoreContext;
		curTreatEofAsEpsilon = treatEofAsEpsilon;
		curDirect = direct;
		curOptimizeTailCalls = sim.optimize_tail_calls;
		curTailCallPreservesSll = sim.tail_call_preserves_sll;
		curFilterPrecedence = filterPrecedence;
		curTrackReturnCycles = trackReturnCycles;
		curNextIsBufferA = false;
		curPrecContext = precContext;
		curEpsDepth = 0;
		curBfsWave = 0;
		curFreshId = 0;
		activePushTop = 0;
		if (trackReturnCycles) {
			visited.resetReturnStates();
			if (returnTracker != null) {
				returnTracker.reset();
			}
		}
	}

	/**
	 * Computes the epsilon closure of every configuration in {@code sourceConfigs},
	 * adding the resulting non-epsilon (or EOF-as-epsilon) configurations to {@code configs}.
	 */
	void close(@NotNull ATNConfigSet sourceConfigs, @NotNull ATNConfigSet configs,
			   boolean collectPredicates, boolean hasMoreContext,
			   @NotNull PredictionContextCache contextCache, boolean treatEofAsEpsilon)
	{
		final int sourceSize = sourceConfigs.size();
		if (sourceSize == 0) {
			return;
		}
		final ParserATNSimulator sim = this.simulator;
		final boolean direct = sim.isBaseSimulator;
		final ATNStaticSummary summary = (!collectPredicates && direct && !treatEofAsEpsilon)
			? sim.atn.getStaticSummary()
			: null;
		final int summaryEpoch = summary != null ? summary.structuralEpoch : 0;
		final boolean trackCycles = !collectPredicates
			&& (!direct || treatEofAsEpsilon || summary == null || summary.hasZeroTokenRuleCycle);

		initCloseSession(sim, configs, contextCache, summary, summaryEpoch,
			hasMoreContext, treatEofAsEpsilon, direct, false, null, trackCycles);
		try {
			if (collectPredicates) {
				if (direct) {
					final ATNConfig[] arr = sourceConfigs.elementsArray();
					for (int i = 0; i < sourceSize; i++) {
						ATNConfig cfg = arr[i];
						ATNState st = cfg.getState();
						if (!treatEofAsEpsilon && st.pureLeaf) {
							configs.addTransformed(st, cfg, cfg.getContext(), contextCache);
							continue;
						}
						walk(st, cfg.getContext(), cfg, 0, true);
					}
				}
				else {
					for (int i = 0; i < sourceSize; i++) {
						sim.closure(sourceConfigs.get(i), configs, null, closureBusy, true, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
					}
				}
				return;
			}

			runWaves(sim, sourceConfigs, configs, summary,
				hasMoreContext, contextCache, treatEofAsEpsilon, direct);
		}
		finally {
			inClose = false;
			clearCallState();
			shrinkActivePushReturns();
			visited.clear();
			closureBusy.clear();
			bfsWorklist.clearBuffers();
			if (trackCycles && returnTracker != null) {
				returnTracker.clearAndTrim();
			}
		}
	}

	void runWaves(@NotNull ParserATNSimulator sim, @NotNull ATNConfigSet sourceConfigs,
				  @NotNull ATNConfigSet configs, @Nullable ATNStaticSummary summary,
				  boolean hasMoreContext, @NotNull PredictionContextCache contextCache,
				  boolean treatEofAsEpsilon, boolean direct)
	{
		final int hint = ATNConfigSet.scratchCapacity(sourceConfigs.size());
		final int liveEpoch = sim.atn.structuralEpoch();
		final boolean trackCycles = curTrackReturnCycles;
		ATNConfigSet current = sourceConfigs;
		ATNConfigSet next = bfsWorklist.prepareFirstNext(hint);
		boolean nextIsBufferA = true;
		int wave = 0;

		while (true) {
			curIntermediate = next;
			curBfsWave = wave;
			if (trackCycles) {
				curNextIsBufferA = nextIsBufferA;
			}
			final FreshReturnTracker tracker = (trackCycles && wave > 0) ? returnTracker : null;
			if (direct) {
				final ATNConfig[] arr = current.elementsArray();
				for (int i = 0, n = current.size(); i < n; i++) {
					ATNConfig cfg = arr[i];
					ATNState st = cfg.getState();
					PredictionContext ctx = cfg.getContext();
					if (!treatEofAsEpsilon) {
						if (st.pureLeaf) {
							configs.addTransformed(st, cfg, ctx, contextCache);
							continue;
						}
						if (summary != null && st.stateType != ATNState.RULE_STOP) {
							ATNStaticSummary.NoPredEpsilonSummary pec = resolveEpochValidSummary(summary, st);
							if (pec != null && pec.epoch == liveEpoch) {
								ATNState singleAdd = pec.singleAdd;
								if (singleAdd != null) {
									configs.addTransformed(singleAdd, cfg, ctx, contextCache);
									continue;
								}
								if (tracker != null) {
									curFreshId = tracker.getCurrentWaveFresh(cfg, !nextIsBufferA);
								}
								ATNState tailStop = applyNoPredSummary(pec, ctx, cfg, 0);
								if (tailStop != null) {
									walk(tailStop, ctx, cfg, 0, false);
								}
								continue;
							}
						}
					}
					if (tracker != null) {
						curFreshId = tracker.getCurrentWaveFresh(cfg, !nextIsBufferA);
					}
					walk(st, ctx, cfg, 0, false);
				}
			}
			else {
				for (int i = 0, n = current.size(); i < n; i++) {
					ATNConfig cfg = current.get(i);
					if (tracker != null) {
						curFreshId = tracker.getCurrentWaveFresh(cfg, !nextIsBufferA);
					}
					sim.closure(cfg, configs, next, closureBusy, false, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
				}
			}

			if (next.isEmpty()) {
				break;
			}
			wave++;
			current = next;
			next = bfsWorklist.swapNext(nextIsBufferA, hint);
			nextIsBufferA = !nextIsBufferA;
			if (trackCycles && returnTracker != null) {
				returnTracker.advanceWave(nextIsBufferA);
			}
		}
		if (trackCycles) {
			curFreshId = 0;
		}
	}

	@Nullable
	ATNStaticSummary.NoPredEpsilonSummary resolveEpochValidSummary(@NotNull ATNStaticSummary summary, @NotNull ATNState state) {
		ATNStaticSummary.NoPredEpsilonSummary pec = state.noPredClosure;
		if (pec == null || pec.epoch != curSummaryEpoch) {
			return summary.getNoPredClosure(state, memoScratch());
		}
		return pec.uncacheable ? null : pec;
	}

	/**
	 * Hot-path application of a non-singleAdd {@link ATNStaticSummary.NoPredEpsilonSummary}.
	 * Consults {@link #visited} ({@link #addRulePushVisited}) on every rule push
	 * across all BFS waves and tail calls, plus the wave-bounded
	 * 2-fresh-occurrence cycle guard on non-tail pushes when
	 * {@code curTrackReturnCycles && curBfsWave >= 2}.
	 *
	 * @return a single {@link RuleStopState} to tail-loop in caller, or {@code null}
	 */
	@Nullable
	ATNState applyNoPredSummary(@NotNull ATNStaticSummary.NoPredEpsilonSummary pec, @NotNull PredictionContext ctx,
								@NotNull ATNConfig template, int depth) {
		final ATNConfigSet configs = curConfigs;
		final PredictionContextCache contextCache = curContextCache;
		final ATNState[] adds = pec.addStates;
		for (int k = 0, m = adds.length; k < m; k++) {
			configs.addTransformed(adds[k], template, ctx, contextCache);
		}
		final ATNState[] ruleTargets = pec.ruleTargets;
		final int rn = ruleTargets.length;
		if (rn > 0) {
			final int[] follows = pec.ruleFollowStates;
			final int directCount = pec.directRuleCount;
			final ATNConfigSet next = curIntermediate;
			final boolean trackCycles = curTrackReturnCycles;
			final boolean checkCycle = trackCycles && curBfsWave >= 2
				&& curFreshId != 0 && visited.anyRepeatedReturnState;
			final boolean applyTail = pec.hasOptimizedTailCall && curOptimizeTailCalls
				&& (!curTailCallPreservesSll || ctx != PredictionContext.EMPTY_LOCAL);
			for (int k = 0; k < rn; k++) {
				int fs = follows[k];
				boolean isTail = fs < 0 && applyTail;
				int returnState = fs < 0 ? ~fs : fs;
				if (!isTail && checkCycle && isFreshBfsReturnCycleSlow(returnState)) {
					continue;
				}
				PredictionContext newCtx = isTail ? ctx : contextCache.getChild(ctx, returnState);
				ATNState target = ruleTargets[k];
				if (!addRulePushVisited(target, newCtx, template, depth, false)) {
					continue;
				}
				if (k < directCount) {
					configs.addTransformed(target, template, newCtx, contextCache);
				}
				else if (!trackCycles) {
					next.addTransformed(target, template, newCtx, contextCache);
				}
				else {
					EpsilonClosureColdOps.enqueueBfsRuleTarget(this, target, template, newCtx, returnState, isTail);
				}
			}
		}
		if (pec.precLoopStates.length > 0 || pec.ruleStopStates.length > 1) {
			EpsilonClosureColdOps.applyNoPredTailsSlow(this, pec, ctx, template, depth);
			return null;
		}
		return pec.ruleStopStates.length == 1 ? pec.ruleStopStates[0] : null;
	}

	/** Direct-path start-state closure for {@link ParserATNSimulator#computeStartState}. */
	void closeStartTransitions(@NotNull ATNState p, @NotNull PredictionContext initialContext, @NotNull ATNConfigSet configs,
							   boolean hasMoreContext, @NotNull PredictionContextCache contextCache) {
		closeStartTransitions(p, initialContext, configs, hasMoreContext, contextCache, false, null);
	}

	/** Direct-path start-state closure with optional depth-0 precedence pruning. */
	void closeStartTransitions(@NotNull ATNState p, @NotNull PredictionContext initialContext, @NotNull ATNConfigSet configs,
							   boolean hasMoreContext, @NotNull PredictionContextCache contextCache,
							   boolean filterPrecedence, @Nullable ParserRuleContext precContext) {
		final int n = p.getNumberOfTransitions();
		if (n == 0) {
			return;
		}
		final ParserATNSimulator sim = this.simulator;
		initCloseSession(sim, configs, contextCache, null, 0, hasMoreContext, false, true,
			filterPrecedence && sim.parser != null, precContext, false);
		try {
			for (int ti = 0; ti < n; ti++) {
				ATNState target = p.transition(ti).target;
				ATNConfig seed = ATNConfig.create(target, ti + 1, initialContext);
				if (target.pureLeaf) {
					configs.add(seed, contextCache);
					continue;
				}
				walk(target, initialContext, seed, 0, true);
			}
		}
		finally {
			inClose = false;
			clearCallState();
			shrinkActivePushReturns();
			visited.clear();
			closureBusy.clear();
		}
	}

	boolean hasIntermediateBuffers() { return bfsWorklist.hasIntermediateBuffers(); }
	@NotNull Set<ATNConfig> retainedBusy() { return closureBusy; }
	@Nullable ATNConfigSet retainedBufferA() { return bfsWorklist.retainedBufferA(); }
	@Nullable ATNConfigSet retainedBufferB() { return bfsWorklist.retainedBufferB(); }
	boolean isRetainedBufferAEmpty() { return bfsWorklist.isRetainedBufferAEmpty(); }

	/**
	 * Re-entrant entry point called from {@link ParserATNSimulator#closure}.
	 */
	void closeOne(@NotNull ATNConfig config, @NotNull ATNConfigSet configs, @Nullable ATNConfigSet intermediate,
				  @NotNull Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
				  @NotNull PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon)
	{
		EpsilonClosureColdOps.closeOne(this, config, configs, intermediate, closureBusy,
			collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
	}

	/**
	 * Single unified closure walker shared by base {@link ParserATNSimulator}
	 * ({@code curDirect == true}) and overriding subclasses ({@code curDirect == false}).
	 * Fits in 5 arguments (6 registers including {@code this}, zero x86-64 stack spills).
	 */
	void walk(@NotNull ATNState p, @NotNull PredictionContext predictionContext,
			  @NotNull ATNConfig template, int depth, boolean collectPredicates) {
		final boolean direct = curDirect;
		final int liveEpoch = simulator.atn.structuralEpoch();
		final int entryFresh = curFreshId;
		int freshId = entryFresh;
		int epsHops = curEpsDepth;
		outer:
		while (true) {
			if (direct && !curTreatEofAsEpsilon) {
				if (p.pureLeaf) {
					curConfigs.addTransformed(p, template, predictionContext, curContextCache);
					break outer;
				}
				if (!collectPredicates && curIntermediate != null && curSummary != null
					&& p.stateType != ATNState.RULE_STOP) {
					ATNStaticSummary.NoPredEpsilonSummary pec = resolveEpochValidSummary(curSummary, p);
					if (pec != null && pec.epoch == liveEpoch) {
						ATNState singleAdd = pec.singleAdd;
						if (singleAdd != null) {
							curConfigs.addTransformed(singleAdd, template, predictionContext, curContextCache);
							break outer;
						}
						ATNState tailStop = applyNoPredSummary(pec, predictionContext, template, depth);
						if (tailStop != null) {
							p = tailStop;
							epsHops = 0;
							continue outer;
						}
						break outer;
					}
				}
			}

			int stateType = p.stateType;
			if (stateType == ATNState.RULE_STOP) {
				if (direct && predictionContext instanceof SingletonPredictionContext) {
					SingletonPredictionContext spc = (SingletonPredictionContext) predictionContext;
					ATNState[] snap = curStates;
					int rs = spc.returnState;
					ATNState nextState = (snap != null && rs >= 0 && rs < snap.length) ? snap[rs] : simulator.atn.getCachedState(rs);
					PredictionContext nextCtx = spc.parent;
					depth--;
					if (depth < 0) {
						if (++epsHops >= EPSILON_CYCLE_GUARD_THRESHOLD
							&& !addIntraRuleVisited(nextState, nextCtx, template, depth, collectPredicates)) {
							break outer;
						}
					}
					else {
						epsHops = 0;
					}
					if (activePushTop > 0 && activePushReturns[activePushTop - 1] == rs) {
						activePushTop--;
						int savedEps = curEpsDepth;
						curEpsDepth = epsHops;
						try {
							walk(nextState, nextCtx, template, depth, collectPredicates);
						}
						finally {
							activePushReturns[activePushTop++] = rs;
							curEpsDepth = savedEps;
						}
						break outer;
					}
					if (freshId != 0) {
						freshId = popFresh(freshId, rs);
						curFreshId = freshId;
					}
					p = nextState;
					predictionContext = nextCtx;
					continue;
				}
				predictionContext = closeRuleStop(p, predictionContext, template, depth, collectPredicates);
				if (predictionContext == null) {
					break outer;
				}
				if (freshId != 0) {
					freshId = 0;
					curFreshId = 0;
				}
			}

			if (direct ? !p.epsilonOnlyTransitions : !p.onlyHasEpsilonTransitions()) {
				addConfig(p, predictionContext, template);
			}

			final Transition[] frozen = p.frozenOptimizedTransitions();
			final int n = frozen != null ? frozen.length : p.getNumberOfOptimizedTransitions();
			if (n == 0) {
				break outer;
			}

			final boolean configAtRuleStop = stateType == ATNState.RULE_STOP;
			final boolean maybeSuppressPrecedenceEdge =
				stateType == ATNState.STAR_LOOP_ENTRY
				&& ((StarLoopEntryState) p).precedenceRuleDecision
				&& !predictionContext.hasEmpty();

			if (!direct) {
				EpsilonClosureColdOps.walkVirtual(this, p, predictionContext, template, frozen, n, configAtRuleStop,
					maybeSuppressPrecedenceEdge, depth, collectPredicates);
				break outer;
			}

			if (configAtRuleStop) {
				walkRuleStopTransitions(p, predictionContext, template, frozen, n, depth, collectPredicates);
				break outer;
			}

			final int start = (maybeSuppressPrecedenceEdge
				&& shouldSuppressPrecedenceEdge((StarLoopEntryState) p, predictionContext)) ? 1 : 0;
			final boolean treatEof = curTreatEofAsEpsilon;
			for (int i = start; i < n; i++) {
				Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
				if (!treatEof && !t.epsilon) {
					continue;
				}

				final int transitionType = t.serializationType;
				if (transitionType == Transition.EPSILON) {
					if (i == n - 1) {
						if (++epsHops >= EPSILON_CYCLE_GUARD_THRESHOLD
							&& !addIntraRuleVisited(t.target, predictionContext, template, depth, collectPredicates)) {
							break outer;
						}
						p = t.target;
						continue outer;
					}
					int nextEps = epsHops + 1;
					if (nextEps >= EPSILON_CYCLE_GUARD_THRESHOLD
						&& !addIntraRuleVisited(t.target, predictionContext, template, depth, collectPredicates)) {
						continue;
					}
					curEpsDepth = nextEps;
					walk(t.target, predictionContext, template, depth, collectPredicates);
					curEpsDepth = epsHops;
				}
				else if (transitionType == Transition.RULE) {
					pushRuleTransition((RuleTransition) t, predictionContext, template, depth, epsHops, collectPredicates);
				}
				else {
					curEpsDepth = epsHops;
					EpsilonClosureColdOps.closeRareTransitionDirect(this, predictionContext, template, t, transitionType, false,
						depth, collectPredicates);
				}
			}
			break outer;
		}
		if (freshId != entryFresh) {
			curFreshId = entryFresh;
		}
	}

	/**
	 * Direct rule-push handler sitting directly on the push in {@link EpsilonClosure}.
	 * Always consults {@link #visited} ({@link #addRulePushVisited}) across all
	 * BFS waves and every recursive or tail-call push, plus the
	 * 2-fresh-occurrence cycle bound on non-tail pushes.
	 */
	private void pushRuleTransition(@NotNull RuleTransition rt, @NotNull PredictionContext ctx,
									@NotNull ATNConfig template, int depth, int epsHops, boolean collectPredicates) {
		final boolean tailCall = isTailCall(rt, ctx);
		final int returnState = rt.followState.stateNumber;

		if (!collectPredicates && curIntermediate != null) {
			final boolean trackCycles = curTrackReturnCycles;
			if (!tailCall && trackCycles && curBfsWave >= 2 && isFreshBfsReturnCycle(returnState)) {
				return;
			}
			PredictionContext newCtx = tailCall ? ctx : curContextCache.getChild(ctx, returnState);
			if (!addRulePushVisited(rt.target, newCtx, template, depth, false)) {
				return;
			}
			if (!trackCycles) {
				curIntermediate.addTransformed(rt.target, template, newCtx, curContextCache);
			}
			else {
				EpsilonClosureColdOps.enqueueBfsRuleTarget(this, rt.target, template, newCtx, returnState, tailCall);
			}
			return;
		}

		if (tailCall) {
			int newDepth = depth;
			ATNConfig nextTemplate = template;
			if (newDepth == 0) {
				newDepth--;
				if (!curTailCallPreservesSll && PredictionContext.isEmptyLocal(ctx)) {
					ATNConfig c = template.transformParser(rt.target, ctx);
					c.setOuterContextDepth(c.getOuterContextDepth() + 1);
					nextTemplate = c;
				}
			}
			if (!addRulePushVisited(rt.target, ctx, nextTemplate, newDepth, collectPredicates)) {
				return;
			}
			curEpsDepth = epsHops + 1;
			walk(rt.target, ctx, nextTemplate, newDepth, collectPredicates);
			curEpsDepth = epsHops;
			return;
		}

		if (countActivePushReturn(returnState) >= 2) {
			return;
		}
		final PredictionContext newCtx = curContextCache.getChild(ctx, returnState);
		final int nextDepth = depth < 0 ? depth : depth + 1;
		if (!addRulePushVisited(rt.target, newCtx, template, nextDepth, collectPredicates)) {
			return;
		}
		pushActiveReturn(returnState);
		curEpsDepth = depth < 0 ? epsHops + 1 : 0;
		try {
			walk(rt.target, newCtx, template, nextDepth, collectPredicates);
		}
		finally {
			activePushTop--;
			curEpsDepth = epsHops;
		}
	}

	int countActivePushReturn(int returnState) {
		int count = 0;
		final int[] stack = activePushReturns;
		for (int i = activePushTop - 1; i >= 0; i--) {
			if (stack[i] == returnState && ++count >= 2) {
				return 2;
			}
		}
		return count;
	}

	void pushActiveReturn(int returnState) {
		int top = activePushTop;
		if (top == activePushReturns.length) {
			activePushReturns = Arrays.copyOf(activePushReturns, top << 1);
		}
		activePushReturns[top] = returnState;
		activePushTop = top + 1;
	}

	void popActiveReturn() { activePushTop--; }

	boolean popIfActiveReturnTop(int returnState) {
		if (activePushTop > 0 && activePushReturns[activePushTop - 1] == returnState) {
			activePushTop--;
			return true;
		}
		return false;
	}

	void restoreActiveReturn(int returnState) { activePushReturns[activePushTop++] = returnState; }

	boolean isTailCall(@NotNull RuleTransition rt, @NotNull PredictionContext ctx) {
		return curOptimizeTailCalls && rt.optimizedTailCall
			&& (!curTailCallPreservesSll || !PredictionContext.isEmptyLocal(ctx));
	}

	/** Fast inlineable gate ({@code <= 35 B} HotSpot C2 {@code MaxInlineSize}) for BFS cycle checks. */
	boolean isFreshBfsReturnCycle(int returnState) {
		if (curFreshId == 0 || !visited.anyRepeatedReturnState) {
			return false;
		}
		return isFreshBfsReturnCycleSlow(returnState);
	}

	private boolean isFreshBfsReturnCycleSlow(int returnState) {
		FreshReturnTracker tracker = returnTracker;
		assert curTrackReturnCycles && tracker != null;
		return visited.wasReturnStateRepeated(returnState)
			&& tracker.hasTwoFresh(curFreshId, returnState);
	}

	int popFresh(int freshId, int returnState) {
		FreshReturnTracker tracker = returnTracker;
		return tracker != null ? tracker.pop(freshId, returnState) : FreshReturnTracker.EMPTY_FRESH;
	}

	boolean addRulePushVisited(@NotNull ATNState target, @NotNull PredictionContext newCtx,
								 @NotNull ATNConfig template, int depth, boolean collectPredicates) {
		int flags = ClosureVisitedSet.packIntraRuleFlags(
			template.isPrecedenceFilterSuppressed(), collectPredicates, depth, template.getReachesIntoOuterContext());
		long key = ClosureVisitedSet.packKey(target.stateNumber, template.getAlt(), flags, ClosureVisitedSet.KIND_RULE_PUSH);
		return visited.addWithContext(key, newCtx, template.getSemanticContext());
	}

	boolean addIntraRuleVisited(@NotNull ATNState target, @NotNull PredictionContext ctx,
								  @NotNull ATNConfig template, int depth, boolean collectPredicates) {
		int flags = ClosureVisitedSet.packIntraRuleFlags(
			template.isPrecedenceFilterSuppressed(), collectPredicates, depth, template.getReachesIntoOuterContext());
		long key = ClosureVisitedSet.packKey(target.stateNumber, template.getAlt(), flags, ClosureVisitedSet.KIND_INTRA_RULE);
		return visited.addWithContext(key, ctx, template.getSemanticContext());
	}

	boolean isUsingRetainedBusy() { return curBusy == this.closureBusy; }

	boolean addClosureBusy(@NotNull ATNConfig c) {
		return curBusy == this.closureBusy ? this.closureBusy.add(c) : curBusy.add(c);
	}

	boolean addDirectBusy(@NotNull ATNConfig c) {
		if (inClose && curBusy == this.closureBusy && c.getReachesIntoOuterContext()
			&& c.getContext() == PredictionContext.EMPTY_LOCAL && c.getSemanticContext() == SemanticContext.NONE) {
			long key = ClosureVisitedSet.packKey(
				c.getState().stateNumber, c.getAlt(), c.isPrecedenceFilterSuppressed() ? 1 : 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET);
			return visited.addFast(key);
		}
		return curBusy.add(c);
	}

	/**
	 * Direct-path FOLLOW transition loop for {@link RuleStopState}, including
	 * one-hop predicate-blind SLL {@code EMPTY_LOCAL} return memos (stopping at
	 * enclosing {@link RuleStopState}s so shared caller diamonds are
	 * deduplicated via {@link #visited} in O(1)).
	 */
	private void walkRuleStopTransitions(@NotNull ATNState p, @NotNull PredictionContext predictionContext,
										 @NotNull ATNConfig template, @Nullable Transition[] frozen,
										 int n, int depth, boolean collectPredicates) {
		final boolean fastRuleStopBusy = inClose && curBusy == this.closureBusy
			&& predictionContext == PredictionContext.EMPTY_LOCAL && template.getSemanticContext() == SemanticContext.NONE;
		final boolean templateSuppressed = template.isPrecedenceFilterSuppressed();
		final boolean treatEof = curTreatEofAsEpsilon;
		if (fastRuleStopBusy && !treatEof && (!collectPredicates || depth <= 0) && p.stateNumber >= 0) {
			int entryFlags = ClosureVisitedSet.packRuleStopFlags(templateSuppressed, collectPredicates);
			long entryKey = ClosureVisitedSet.packKey(p.stateNumber, template.getAlt(), entryFlags, ClosureVisitedSet.KIND_RULE_STOP_ENTRY);
			if (!visited.addFast(entryKey)) {
				return;
			}
		}
		final int precRuleIndex = templateSuppressed ? -1 : precRuleIndexForStop();
		final int nextDepth = depth - 1;

		// One-hop caller-FOLLOW memo for SLL EMPTY_LOCAL returns: collapses
		// direct caller continuations into one flat loop and hands enclosing
		// RuleStopStates back to walk() for O(1) diamond deduplication.
		if (fastRuleStopBusy && !collectPredicates && !treatEof && curIntermediate != null
			&& curSummary != null && precRuleIndex < 0 && p instanceof RuleStopState) {
			ATNStaticSummary.NoPredEpsilonSummary retSummary = curSummary.getSllEmptyReturn((RuleStopState) p, memoScratch());
			if (retSummary != null && retSummary.epoch == simulator.atn.structuralEpoch()) {
				ATNConfig stepped = createSteppedRuleStopTemplate(p, predictionContext, template, false);
				ATNState singleAdd = retSummary.singleAdd;
				if (singleAdd != null) {
					curConfigs.addTransformed(singleAdd, stepped, predictionContext, curContextCache);
					return;
				}
				ATNState tailStop = applyNoPredSummary(retSummary, predictionContext, stepped, nextDepth);
				if (tailStop != null) {
					walk(tailStop, predictionContext, stepped, nextDepth, false);
				}
				return;
			}
		}

		ATNConfig steppedNormal = null;
		ATNConfig steppedSuppressed = null;
		final int savedEps = curEpsDepth;
		curEpsDepth = 0;
		for (int i = 0; i < n; i++) {
			Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
			if (!treatEof && !t.epsilon) {
				continue;
			}
			int transitionType = t.serializationType;
			if (fastRuleStopBusy && transitionType == Transition.EPSILON) {
				boolean suppressPrec = templateSuppressed
					|| (precRuleIndex >= 0 && ((EpsilonTransition) t).outermostPrecedenceReturn() == precRuleIndex);
				long targetKey = ClosureVisitedSet.packKey(
					t.target.stateNumber, template.getAlt(), suppressPrec ? 1 : 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET);
				if (!visited.addFast(targetKey)) {
					continue;
				}
				ATNConfig stepped = (suppressPrec && !templateSuppressed)
					? (steppedSuppressed != null ? steppedSuppressed
						: (steppedSuppressed = createSteppedRuleStopTemplate(t.target, predictionContext, template, true)))
					: (steppedNormal != null ? steppedNormal
						: (steppedNormal = createSteppedRuleStopTemplate(t.target, predictionContext, template, false)));
				walk(t.target, predictionContext, stepped, nextDepth, collectPredicates);
				continue;
			}
			EpsilonClosureColdOps.walkRuleStopTransitionSlow(this, t, transitionType, predictionContext,
				template, templateSuppressed, precRuleIndex, depth, collectPredicates);
		}
		curEpsDepth = savedEps;
	}

	private int precRuleIndexForStop() {
		DFA dfaForStop = simulator.getDfaForClosure();
		return (dfaForStop != null && dfaForStop.isPrecedenceDfa()) ? dfaForStop.atnStartState.ruleIndex : -1;
	}

	static ATNConfig createSteppedRuleStopTemplate(@NotNull ATNState target, @NotNull PredictionContext predictionContext,
												   @NotNull ATNConfig template, boolean suppressPrec) {
		ATNConfig stepped = template.transformParser(target, predictionContext);
		if (suppressPrec) {
			stepped.setPrecedenceFilterSuppressed(true);
		}
		stepped.setOuterContextDepth(stepped.getOuterContextDepth() + 1);
		return stepped;
	}

	/** Shared rule-stop handler used by both direct and subclass paths. */
	@Nullable
	private PredictionContext closeRuleStop(@NotNull ATNState configState, @NotNull PredictionContext predictionContext,
											@NotNull ATNConfig template, int depth, boolean collectPredicates) {
		if (curDirect && predictionContext instanceof ArrayPredictionContext) {
			ArrayPredictionContext apc = (ArrayPredictionContext) predictionContext;
			final int[] returnStates = apc.returnStates;
			final int len = returnStates.length;
			final boolean hasEmpty = returnStates[len - 1] == PredictionContext.EMPTY_FULL_STATE_KEY;
			final int nonEmptySize = hasEmpty ? len - 1 : len;
			final PredictionContext[] parents = apc.parents;
			final ATNState[] snap = curStates;
			final ATN atn = simulator.atn;
			final int nextDepth = depth - 1;
			assert depth > Integer.MIN_VALUE;
			final int savedEps = curEpsDepth;
			final int savedFresh = curFreshId;
			final int childEps = nextDepth < 0 ? savedEps + 1 : 0;
			final int snapLen = snap != null ? snap.length : 0;
			try {
				for (int i = 0; i < nonEmptySize; i++) {
					int rs = returnStates[i];
					ATNState returnState = (snap != null && rs >= 0 && rs < snapLen) ? snap[rs] : atn.getCachedState(rs);
					if (childEps >= EPSILON_CYCLE_GUARD_THRESHOLD
						&& !addIntraRuleVisited(returnState, parents[i], template, nextDepth, collectPredicates)) {
						continue;
					}
					curEpsDepth = childEps;
					if (savedFresh != 0) {
						curFreshId = popFresh(savedFresh, rs);
					}
					walk(returnState, parents[i], template, nextDepth, collectPredicates);
				}
			}
			finally {
				curEpsDepth = savedEps;
				if (savedFresh != 0) {
					curFreshId = savedFresh;
				}
			}
			return (hasEmpty && curHasMoreContexts) ? PredictionContext.EMPTY_LOCAL : null;
		}
		if (!predictionContext.isEmpty()) {
			boolean hasEmpty = predictionContext.hasEmpty();
			int nonEmptySize = predictionContext.size() - (hasEmpty ? 1 : 0);
			EpsilonClosureColdOps.closeRuleStopFallback(this, predictionContext, nonEmptySize, template, depth, collectPredicates);
			return (hasEmpty && curHasMoreContexts) ? PredictionContext.EMPTY_LOCAL : null;
		}
		else if (!curHasMoreContexts) {
			addConfig(configState, predictionContext, template);
			return null;
		}
		else {
			if (predictionContext == PredictionContext.EMPTY_FULL) {
				return PredictionContext.EMPTY_LOCAL;
			}
			if (!template.getReachesIntoOuterContext() && PredictionContext.isEmptyLocal(predictionContext)) {
				addConfig(configState, predictionContext, template);
			}
			return predictionContext;
		}
	}

	private void addConfig(@NotNull ATNState state, @NotNull PredictionContext predictionContext, @NotNull ATNConfig template) {
		if (curDirect) {
			curConfigs.addTransformed(state, template, predictionContext, curContextCache);
		}
		else {
			ATNConfig c = (template.getState() == state && template.getContext() == predictionContext)
				? template : template.transformParser(state, predictionContext);
			curConfigs.add(c, curContextCache);
		}
	}

	static boolean shouldSuppressPrecedenceEdge(@NotNull StarLoopEntryState precedenceDecision,
												@NotNull PredictionContext predictionContext) {
		for (int j = 0, predictionContextSize = predictionContext.size(); j < predictionContextSize; j++) {
			if (!precedenceDecision.precedenceLoopbackStates.get(predictionContext.getReturnState(j))) {
				return false;
			}
		}
		return true;
	}
}
