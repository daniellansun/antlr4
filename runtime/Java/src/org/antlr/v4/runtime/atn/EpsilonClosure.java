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

import java.util.BitSet;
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
 *       for zero-allocation rule-stop deduplication and intra-rule cycle guards;</li>
 *   <li>CoStar fuel-free active-spine left-recursion detection (128-bit inline
 *       rule mask + lazy overflow {@link BitSet} in recursive closure, plus
 *       return-state spine guard in deep BFS closure) guaranteeing termination
 *       on unrewritten direct or indirect left-recursive ATNs;</li>
 *   <li>Mode-typed {@link ATNStaticSummary.NoPredEpsilonSummary} dispatch for
 *       both intra-rule epsilon collapses and CoStar §3.5 inter-rule SLL
 *       {@code EMPTY_LOCAL} rule-stop return collapses via one shared
 *       {@link #applyNoPredSummary} helper;</li>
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

	/** BFS wave threshold before checking return-state cycles on unrewritten left-recursive ATNs. */
	static final int BFS_CYCLE_GUARD_WAVE = 16;

	/** Hard ceiling on BFS return-state spine scan depth. */
	static final int MAX_BFS_SPINE_SCAN = 128;

	@Nullable
	ParserATNSimulator simulator;

	/** Retained busy set for right-recursion / EOF* guards (JDK {@link Set} at SPI). */
	private final OpenAddressedHashSet<ATNConfig> closureBusy =
		new OpenAddressedHashSet<>(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/** Unified zero-allocation visited set for rule-stop and intra-rule cycle guards. */
	final ClosureVisitedSet visited =
		new ClosureVisitedSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);

	/** Double-buffer scratch sets for BFS rule-transition layering when {@code !collectPredicates}. */
	@Nullable
	private ATNConfigSet bufferA;
	@Nullable
	private ATNConfigSet bufferB;

	/** True only while executing inside {@link #close} or {@link #closeStartTransitions}. */
	boolean inClose;

	// Call-scoped invariant closure state bound during a single traversal and cleared/restored in finally.
	ATNConfigSet curConfigs;
	ATNConfigSet curIntermediate;
	ATNConfigSet curSourceConfigs;
	Set<ATNConfig> curBusy;
	PredictionContextCache curContextCache;
	ATNState[] curStates;
	ATNStaticSummary curSummary;
	boolean curHasMoreContexts;
	boolean curTreatEofAsEpsilon;
	boolean curDirect;
	boolean curOptimizeTailCalls;
	boolean curTailCallPreservesSll;
	boolean curFilterPrecedence;
	ParserRuleContext curPrecContext;
	int curEpsDepth;
	int curBfsWave;
	int curMaxSourceCtxDepth = -1;

	// CoStar active-spine left-recursion guard (touched ONLY in recursive closure; 0 cost on BFS!).
	long curSpineLo;
	long curSpineHi;
	@Nullable
	BitSet curSpineOverflow;

	EpsilonClosure(@Nullable ParserATNSimulator simulator) {
		this.simulator = simulator;
	}

	/** Binds this pooled engine to {@code sim} for a single cold prediction session. */
	void rebind(@NotNull ParserATNSimulator sim) {
		this.simulator = sim;
	}

	/** Drops the {@link ParserATNSimulator} reference on pool return (buffers already cleared by close/closeStartTransitions finally). */
	void unbind() {
		this.simulator = null;
		if (inClose) {
			unbindDirty();
		}
	}

	private void unbindDirty() {
		this.inClose = false;
		clearCallState();
		closureBusy.clear();
		visited.clear();
		if (bufferA != null) {
			bufferA.clear();
		}
		if (bufferB != null) {
			bufferB.clear();
		}
	}

	boolean isOversized(int maxCap) {
		return visited.isOversized(maxCap)
			|| (bufferA != null && bufferA.isOversized(maxCap))
			|| (bufferB != null && bufferB.isOversized(maxCap));
	}

	private void clearCallState() {
		curConfigs = null;
		curIntermediate = null;
		curSourceConfigs = null;
		curBusy = null;
		curContextCache = null;
		curStates = null;
		curSummary = null;
		curFilterPrecedence = false;
		curPrecContext = null;
		curEpsDepth = 0;
		curBfsWave = 0;
		curMaxSourceCtxDepth = -1;
		curSpineLo = 0L;
		curSpineHi = 0L;
		if (curSpineOverflow != null && !curSpineOverflow.isEmpty()) {
			curSpineOverflow.clear();
		}
	}

	/**
	 * Computes the epsilon closure of every configuration in {@code sourceConfigs},
	 * adding the resulting non-epsilon (or EOF-as-epsilon) configurations to {@code configs}.
	 */
	void close(@NotNull ATNConfigSet sourceConfigs,
			   @NotNull ATNConfigSet configs,
			   boolean collectPredicates,
			   boolean hasMoreContext,
			   @NotNull PredictionContextCache contextCache,
			   boolean treatEofAsEpsilon)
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

		inClose = true;
		curConfigs = configs;
		curIntermediate = null;
		curSourceConfigs = sourceConfigs;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = sim.atn.statesSnapshot;
		curSummary = summary;
		curHasMoreContexts = hasMoreContext;
		curTreatEofAsEpsilon = treatEofAsEpsilon;
		curDirect = direct;
		curOptimizeTailCalls = sim.optimize_tail_calls;
		curTailCallPreservesSll = sim.tail_call_preserves_sll;
		curFilterPrecedence = false;
		curPrecContext = null;
		curEpsDepth = 0;
		curBfsWave = 0;
		curMaxSourceCtxDepth = -1;
		curSpineLo = 0L;
		curSpineHi = 0L;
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

			final int hint = ATNConfigSet.scratchCapacity(sourceSize);
			if (bufferA == null) {
				bufferA = new ATNConfigSet(hint);
			}

			ATNConfigSet current = sourceConfigs;
			ATNConfigSet next = bufferA;
			boolean nextIsBufferA = true;
			next.clear();
			int wave = 0;

			while (true) {
				curIntermediate = next;
				curBfsWave = wave;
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
								ATNStaticSummary.NoPredEpsilonSummary pec = st.noPredClosure;
								if (pec == null) {
									pec = summary.getNoPredClosure(st);
								}
								else if (pec == ATNStaticSummary.NoPredEpsilonSummary.UNCACHEABLE) {
									pec = null;
								}
								if (pec != null) {
									ATNState singleAdd = pec.singleAdd;
									if (singleAdd != null) {
										configs.addTransformed(singleAdd, cfg, ctx, contextCache);
									}
									else {
										ATNState tailStop = applyNoPredSummary(pec, ctx, cfg, 0);
										if (tailStop != null) {
											walk(tailStop, ctx, cfg, 0, false);
										}
									}
									continue;
								}
							}
						}
						walk(st, ctx, cfg, 0, false);
					}
				}
				else {
					for (int i = 0, n = current.size(); i < n; i++) {
						sim.closure(current.get(i), configs, next, closureBusy, false, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
					}
				}

				if (next.isEmpty()) {
					break;
				}
				wave++;
				current = next;
				if (nextIsBufferA) {
					if (bufferB == null) {
						bufferB = new ATNConfigSet(hint);
					}
					else {
						bufferB.clear();
					}
					next = bufferB;
					nextIsBufferA = false;
				}
				else {
					bufferA.clear();
					next = bufferA;
					nextIsBufferA = true;
				}
			}
		}
		finally {
			inClose = false;
			clearCallState();
			visited.clear();
			closureBusy.clear();
			if (bufferA != null) {
				bufferA.clear();
			}
			if (bufferB != null) {
				bufferB.clear();
			}
		}
	}

	/**
	 * Hot-path application of a non-singleAdd {@link ATNStaticSummary.NoPredEpsilonSummary},
	 * kept compact so C2 inlines it directly into {@link #close} and {@link #walk}.
	 * Handles both normal and full-context LL optimized tail-call rule transitions
	 * via sign-encoded {@code ruleFollowStates} with zero {@link RuleTransition}
	 * dereferences, outlining only rare deep BFS cycle checks and multi-stop/prec-loop tails.
	 *
	 * @return a single {@link RuleStopState} to tail-loop in caller, or {@code null}
	 */
	@Nullable
	private ATNState applyNoPredSummary(@NotNull ATNStaticSummary.NoPredEpsilonSummary pec,
										@NotNull PredictionContext ctx,
										@NotNull ATNConfig template,
										int depth)
	{
		final ATNConfigSet configs = curConfigs;
		final PredictionContextCache contextCache = curContextCache;
		final ATNState[] adds = pec.addStates;
		for (int k = 0, m = adds.length; k < m; k++) {
			configs.addTransformed(adds[k], template, ctx, contextCache);
		}
		final ATNState[] ruleTargets = pec.ruleTargets;
		final int rn = ruleTargets.length;
		if (rn > 0) {
			if (curBfsWave <= BFS_CYCLE_GUARD_WAVE) {
				final int[] follows = pec.ruleFollowStates;
				final int directCount = pec.directRuleCount;
				final ATNConfigSet next = curIntermediate;
				final boolean applyTail = pec.hasOptimizedTailCall
					&& curOptimizeTailCalls
					&& (!curTailCallPreservesSll || ctx != PredictionContext.EMPTY_LOCAL);
				for (int k = 0; k < rn; k++) {
					int fs = follows[k];
					PredictionContext newCtx = (fs < 0 && applyTail)
						? ctx
						: contextCache.getChild(ctx, fs < 0 ? ~fs : fs);
					(k < directCount ? configs : next).addTransformed(ruleTargets[k], template, newCtx, contextCache);
				}
			}
			else {
				EpsilonClosureColdOps.applyNoPredRulesSlow(this, pec, ctx, template);
			}
		}
		if (pec.precLoopStates.length > 0 || pec.ruleStopStates.length > 1) {
			applyNoPredTailsSlow(pec, ctx, template, depth);
			return null;
		}
		return pec.ruleStopStates.length == 1 ? pec.ruleStopStates[0] : null;
	}

	private void applyNoPredTailsSlow(@NotNull ATNStaticSummary.NoPredEpsilonSummary pec,
									  @NotNull PredictionContext ctx,
									  @NotNull ATNConfig template,
									  int depth)
	{
		if (pec.precLoopStates.length > 0) {
			EpsilonClosureColdOps.applyNoPredPrecLoops(this, pec.precLoopStates, ctx, template, depth, 0);
		}
		final ATNState[] stops = pec.ruleStopStates;
		for (int k = 0, m = stops.length; k < m; k++) {
			walk(stops[k], ctx, template, depth, false);
		}
	}

	/**
	 * Direct-path start-state closure for {@link ParserATNSimulator#computeStartState}.
	 */
	void closeStartTransitions(@NotNull ATNState p,
							   @NotNull PredictionContext initialContext,
							   @NotNull ATNConfigSet configs,
							   boolean hasMoreContext,
							   @NotNull PredictionContextCache contextCache)
	{
		closeStartTransitions(p, initialContext, configs, hasMoreContext, contextCache, false, null);
	}

	/**
	 * Direct-path start-state closure with optional CoStar++ depth-0 precedence pruning.
	 */
	void closeStartTransitions(@NotNull ATNState p,
							   @NotNull PredictionContext initialContext,
							   @NotNull ATNConfigSet configs,
							   boolean hasMoreContext,
							   @NotNull PredictionContextCache contextCache,
							   boolean filterPrecedence,
							   @Nullable ParserRuleContext precContext)
	{
		final int n = p.getNumberOfTransitions();
		if (n == 0) {
			return;
		}
		final ParserATNSimulator sim = this.simulator;
		inClose = true;
		curConfigs = configs;
		curIntermediate = null;
		curSourceConfigs = null;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = sim.atn.statesSnapshot;
		curSummary = null;
		curHasMoreContexts = hasMoreContext;
		curTreatEofAsEpsilon = false;
		curDirect = true;
		curFilterPrecedence = filterPrecedence && sim.parser != null;
		curPrecContext = precContext;
		curEpsDepth = 0;
		curBfsWave = 0;
		curMaxSourceCtxDepth = -1;
		curSpineLo = 0L;
		curSpineHi = 0L;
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
			visited.clear();
			closureBusy.clear();
		}
	}

	boolean hasIntermediateBuffers() {
		return bufferA != null;
	}

	@NotNull
	Set<ATNConfig> retainedBusy() {
		return closureBusy;
	}

	@Nullable
	ATNConfigSet retainedBufferA() {
		return bufferA;
	}

	@Nullable
	ATNConfigSet retainedBufferB() {
		return bufferB;
	}

	boolean isRetainedBufferAEmpty() {
		return bufferA == null || bufferA.isEmpty();
	}

	/**
	 * Re-entrant entry point called from {@link ParserATNSimulator#closure}.
	 */
	void closeOne(@NotNull ATNConfig config,
				  @NotNull ATNConfigSet configs,
				  @Nullable ATNConfigSet intermediate,
				  @NotNull Set<ATNConfig> closureBusy,
				  boolean collectPredicates,
				  boolean hasMoreContexts,
				  @NotNull PredictionContextCache contextCache,
				  int depth,
				  boolean treatEofAsEpsilon)
	{
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		final ParserATNSimulator sim = this.simulator;
		final ATNConfigSet prevConfigs = curConfigs;
		final ATNConfigSet prevIntermediate = curIntermediate;
		final ATNConfigSet prevSource = curSourceConfigs;
		final Set<ATNConfig> prevBusy = curBusy;
		final PredictionContextCache prevCache = curContextCache;
		final ATNState[] prevStates = curStates;
		final ATNStaticSummary prevSummary = curSummary;
		final boolean prevHasMore = curHasMoreContexts;
		final boolean prevTreatEof = curTreatEofAsEpsilon;
		final boolean prevDirect = curDirect;
		final boolean prevFilterPrec = curFilterPrecedence;
		final ParserRuleContext prevPrecCtx = curPrecContext;
		final int prevEpsDepth = curEpsDepth;
		final int prevMaxSrcDepth = curMaxSourceCtxDepth;
		final long prevSpineLo = curSpineLo;
		final long prevSpineHi = curSpineHi;

		final boolean nestedSameSession = (prevConfigs == configs && prevBusy == closureBusy);
		final int nextEps = nestedSameSession ? prevEpsDepth + 1 : 0;
		if (nestedSameSession && nextEps >= EPSILON_CYCLE_GUARD_THRESHOLD
			&& !addIntraRuleVisited(config.getState(), config.getContext(), config, depth, collectPredicates)) {
			return;
		}

		curConfigs = configs;
		curIntermediate = intermediate;
		curSourceConfigs = null;
		curBusy = closureBusy;
		curContextCache = contextCache;
		curStates = sim.atn.statesSnapshot;
		curSummary = null;
		curHasMoreContexts = hasMoreContexts;
		curTreatEofAsEpsilon = treatEofAsEpsilon;
		curDirect = sim.isBaseSimulator;
		curFilterPrecedence = false;
		curPrecContext = null;
		curEpsDepth = nextEps;
		curMaxSourceCtxDepth = -1;
		try {
			walk(config.getState(), config.getContext(), config, depth, collectPredicates);
		}
		finally {
			curConfigs = prevConfigs;
			curIntermediate = prevIntermediate;
			curSourceConfigs = prevSource;
			curBusy = prevBusy;
			curContextCache = prevCache;
			curStates = prevStates;
			curSummary = prevSummary;
			curHasMoreContexts = prevHasMore;
			curTreatEofAsEpsilon = prevTreatEof;
			curDirect = prevDirect;
			curFilterPrecedence = prevFilterPrec;
			curPrecContext = prevPrecCtx;
			curEpsDepth = prevEpsDepth;
			curMaxSourceCtxDepth = prevMaxSrcDepth;
			curSpineLo = prevSpineLo;
			curSpineHi = prevSpineHi;
			if (!inClose && !nestedSameSession) {
				visited.clear();
				if (curSpineOverflow != null && !curSpineOverflow.isEmpty()) {
					curSpineOverflow.clear();
				}
			}
		}
	}

	/**
	 * Single unified closure walker shared by base {@link ParserATNSimulator}
	 * ({@code curDirect == true}) and overriding subclasses ({@code curDirect == false}).
	 * Fits in 5 arguments (6 registers including {@code this}, zero x86-64 stack spills).
	 */
	void walk(@NotNull ATNState p,
			  @NotNull PredictionContext predictionContext,
			  @NotNull ATNConfig template,
			  int depth,
			  boolean collectPredicates)
	{
		final boolean direct = curDirect;
		int epsHops = curEpsDepth;
		outer:
		while (true) {
			if (direct && !curTreatEofAsEpsilon) {
				if (p.pureLeaf) {
					curConfigs.addTransformed(p, template, predictionContext, curContextCache);
					return;
				}
				if (!collectPredicates && curIntermediate != null && curSummary != null
					&& p.stateType != ATNState.RULE_STOP) {
					ATNStaticSummary.NoPredEpsilonSummary pec = p.noPredClosure;
					if (pec == null) {
						pec = curSummary.getNoPredClosure(p);
					}
					else if (pec == ATNStaticSummary.NoPredEpsilonSummary.UNCACHEABLE) {
						pec = null;
					}
					if (pec != null) {
						ATNState singleAdd = pec.singleAdd;
						if (singleAdd != null) {
							curConfigs.addTransformed(singleAdd, template, predictionContext, curContextCache);
							return;
						}
						ATNState tailStop = applyNoPredSummary(pec, predictionContext, template, depth);
						if (tailStop != null) {
							p = tailStop;
							epsHops = 0;
							continue outer;
						}
						return;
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
					assert depth > Integer.MIN_VALUE;
					depth--;
					if (depth < 0) {
						if (++epsHops >= EPSILON_CYCLE_GUARD_THRESHOLD
							&& !addIntraRuleVisited(nextState, nextCtx, template, depth, collectPredicates)) {
							return;
						}
					}
					else {
						epsHops = 0;
					}
					if ((curSpineLo | curSpineHi) != 0L || curSpineOverflow != null) {
						int poppedRule = p.ruleIndex;
						if (isSpineRuleActive(poppedRule)) {
							EpsilonClosureColdOps.popSpineAndWalk(this, poppedRule, nextState, nextCtx, template, depth, epsHops, collectPredicates);
							return;
						}
					}
					p = nextState;
					predictionContext = nextCtx;
					continue;
				}
				predictionContext = closeRuleStop(p, predictionContext, template, depth, collectPredicates);
				if (predictionContext == null) {
					return;
				}
			}

			if (direct ? !p.epsilonOnlyTransitions : !p.onlyHasEpsilonTransitions()) {
				addConfig(p, predictionContext, template);
			}

			final Transition[] frozen = p.frozenOptimizedTransitions();
			final int n = frozen != null ? frozen.length : p.getNumberOfOptimizedTransitions();
			if (n == 0) {
				return;
			}

			final boolean configAtRuleStop = stateType == ATNState.RULE_STOP;
			final boolean maybeSuppressPrecedenceEdge =
				stateType == ATNState.STAR_LOOP_ENTRY
				&& ((StarLoopEntryState) p).precedenceRuleDecision
				&& !predictionContext.hasEmpty();

			if (!direct) {
				EpsilonClosureColdOps.walkVirtual(this, p, predictionContext, template, frozen, n, configAtRuleStop,
					maybeSuppressPrecedenceEdge, depth, collectPredicates);
				return;
			}

			if (configAtRuleStop) {
				walkRuleStopTransitions(p, predictionContext, template, frozen, n, depth, collectPredicates);
				return;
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
							return;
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
					RuleTransition rt = (RuleTransition) t;
					if (!collectPredicates && curIntermediate != null && curBfsWave <= BFS_CYCLE_GUARD_WAVE) {
						boolean tailCall = rt.optimizedTailCall && simulator.optimize_tail_calls
							&& (!simulator.tail_call_preserves_sll || predictionContext != PredictionContext.EMPTY_LOCAL);
						PredictionContext newCtx = tailCall
							? predictionContext
							: curContextCache.getChild(predictionContext, rt.followState.stateNumber);
						curIntermediate.addTransformed(rt.target, template, newCtx, curContextCache);
					}
					else {
						EpsilonClosureColdOps.walkRuleTransitionSlow(this, rt, predictionContext, template, depth, epsHops, collectPredicates);
					}
				}
				else {
					curEpsDepth = epsHops;
					EpsilonClosureColdOps.closeRareTransitionDirect(this, predictionContext, template, t, transitionType, false,
						depth, collectPredicates);
				}
			}
			return;
		}
	}

	boolean isSpineRuleActive(int ruleIndex) {
		if (ruleIndex < 0) {
			return false;
		}
		if (ruleIndex < 64) {
			return (curSpineLo & (1L << ruleIndex)) != 0L;
		}
		if (ruleIndex < 128) {
			return (curSpineHi & (1L << (ruleIndex - 64))) != 0L;
		}
		return curSpineOverflow != null && curSpineOverflow.get(ruleIndex);
	}

	boolean addIntraRuleVisited(@NotNull ATNState target,
								@NotNull PredictionContext ctx,
								@NotNull ATNConfig template,
								int depth,
								boolean collectPredicates)
	{
		int flags = ClosureVisitedSet.packIntraRuleFlags(
			template.isPrecedenceFilterSuppressed(),
			collectPredicates,
			depth,
			template.getReachesIntoOuterContext());
		long key = ClosureVisitedSet.packKey(target.stateNumber, template.getAlt(), flags, ClosureVisitedSet.KIND_INTRA_RULE);
		return visited.addWithContext(key, ctx, template.getSemanticContext());
	}

	boolean isUsingRetainedBusy() {
		return curBusy == this.closureBusy;
	}

	boolean addClosureBusy(@NotNull ATNConfig c) {
		return curBusy == this.closureBusy ? this.closureBusy.add(c) : curBusy.add(c);
	}

	boolean addDirectBusy(@NotNull ATNConfig c) {
		if (inClose && curBusy == this.closureBusy
			&& c.getReachesIntoOuterContext()
			&& c.getContext() == PredictionContext.EMPTY_LOCAL
			&& c.getSemanticContext() == SemanticContext.NONE) {
			long key = ClosureVisitedSet.packKey(
				c.getState().stateNumber, c.getAlt(), c.isPrecedenceFilterSuppressed() ? 1 : 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET);
			return visited.addFast(key);
		}
		return curBusy.add(c);
	}

	/**
	 * Direct-path FOLLOW transition loop for {@link RuleStopState}, including
	 * CoStar §3.5 1-hop inter-rule SLL {@code EMPTY_LOCAL} stable-return summaries
	 * (stopping at enclosing {@link RuleStopState}s so shared caller diamonds are
	 * deduplicated via {@link #visited} in O(1)).
	 */
	private void walkRuleStopTransitions(@NotNull ATNState p,
										 @NotNull PredictionContext predictionContext,
										 @NotNull ATNConfig template,
										 @Nullable Transition[] frozen,
										 int n,
										 int depth,
										 boolean collectPredicates)
	{
		final boolean fastRuleStopBusy = inClose && curBusy == this.closureBusy
			&& predictionContext == PredictionContext.EMPTY_LOCAL
			&& template.getSemanticContext() == SemanticContext.NONE;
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
		assert depth > Integer.MIN_VALUE;

		// CoStar §3.5 1-hop caller-FOLLOW summary for SLL EMPTY_LOCAL returns:
		// collapses all direct caller continuations into one flat loop and hands
		// enclosing RuleStopStates back to walk() for O(1) diamond deduplication.
		if (fastRuleStopBusy && !collectPredicates && !treatEof && curIntermediate != null
			&& curSummary != null && precRuleIndex < 0 && p instanceof RuleStopState) {
			ATNStaticSummary.NoPredEpsilonSummary retSummary = curSummary.getSllEmptyReturn((RuleStopState) p);
			if (retSummary != null) {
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
				ATNConfig stepped;
				if (suppressPrec && !templateSuppressed) {
					stepped = steppedSuppressed != null ? steppedSuppressed
						: (steppedSuppressed = createSteppedRuleStopTemplate(t.target, predictionContext, template, true));
				}
				else {
					stepped = steppedNormal != null ? steppedNormal
						: (steppedNormal = createSteppedRuleStopTemplate(t.target, predictionContext, template, false));
				}
				walk(t.target, predictionContext, stepped, nextDepth, collectPredicates);
				continue;
			}
			EpsilonClosureColdOps.walkRuleStopTransitionSlow(this, t, transitionType, predictionContext, template,
				templateSuppressed, precRuleIndex, depth, collectPredicates);
		}
		curEpsDepth = savedEps;
	}

	private int precRuleIndexForStop() {
		DFA dfaForStop = simulator.getDfaForClosure();
		return (dfaForStop != null && dfaForStop.isPrecedenceDfa())
			? dfaForStop.atnStartState.ruleIndex
			: -1;
	}

	static ATNConfig createSteppedRuleStopTemplate(@NotNull ATNState target,
												   @NotNull PredictionContext predictionContext,
												   @NotNull ATNConfig template,
												   boolean suppressPrec)
	{
		ATNConfig stepped = template.transformParser(target, predictionContext);
		if (suppressPrec) {
			stepped.setPrecedenceFilterSuppressed(true);
		}
		stepped.setOuterContextDepth(stepped.getOuterContextDepth() + 1);
		return stepped;
	}

	/**
	 * Shared rule-stop handler used by both direct and subclass paths.
	 */
	@Nullable
	private PredictionContext closeRuleStop(@NotNull ATNState configState,
											@NotNull PredictionContext predictionContext,
											@NotNull ATNConfig template,
											int depth,
											boolean collectPredicates)
	{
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
			final int childEps = nextDepth < 0 ? savedEps + 1 : 0;
			final int snapLen = snap != null ? snap.length : 0;
			final int poppedRule = configState.ruleIndex;
			final long savedLo = curSpineLo;
			final long savedHi = curSpineHi;
			boolean clearedOverflow = false;
			if (poppedRule >= 0) {
				if (poppedRule < 64) {
					curSpineLo = savedLo & ~(1L << poppedRule);
				}
				else if (poppedRule < 128) {
					curSpineHi = savedHi & ~(1L << (poppedRule - 64));
				}
				else if (curSpineOverflow != null && curSpineOverflow.get(poppedRule)) {
					curSpineOverflow.clear(poppedRule);
					clearedOverflow = true;
				}
			}
			try {
				for (int i = 0; i < nonEmptySize; i++) {
					int rs = returnStates[i];
					ATNState returnState = (snap != null && rs >= 0 && rs < snapLen) ? snap[rs] : atn.getCachedState(rs);
					if (childEps >= EPSILON_CYCLE_GUARD_THRESHOLD
						&& !addIntraRuleVisited(returnState, parents[i], template, nextDepth, collectPredicates)) {
						continue;
					}
					curEpsDepth = childEps;
					walk(returnState, parents[i], template, nextDepth, collectPredicates);
				}
			}
			finally {
				curSpineLo = savedLo;
				curSpineHi = savedHi;
				if (clearedOverflow) {
					curSpineOverflow.set(poppedRule);
				}
				curEpsDepth = savedEps;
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

	private void addConfig(@NotNull ATNState state,
						   @NotNull PredictionContext predictionContext,
						   @NotNull ATNConfig template)
	{
		if (curDirect) {
			curConfigs.addTransformed(state, template, predictionContext, curContextCache);
		}
		else {
			ATNConfig c = (template.getState() == state && template.getContext() == predictionContext)
				? template
				: template.transformParser(state, predictionContext);
			curConfigs.add(c, curContextCache);
		}
	}

	static boolean shouldSuppressPrecedenceEdge(@NotNull StarLoopEntryState precedenceDecision,
												@NotNull PredictionContext predictionContext)
	{
		for (int j = 0, predictionContextSize = predictionContext.size(); j < predictionContextSize; j++) {
			if (!precedenceDecision.precedenceLoopbackStates.get(predictionContext.getReturnState(j))) {
				return false;
			}
		}
		return true;
	}
}
