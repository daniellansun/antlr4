/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Set;

/**
 * Outlined cold-path helper operations for {@link EpsilonClosure}, handling
 * re-entrant {@link #closeOne} session save/restore, precedence-loop summary
 * tails, non-fast rule-stop transitions, rare predicate/action/EOF transitions,
 * virtual {@link ParserATNSimulator} subclass override dispatch, and BFS
 * fresh-push enqueue coordination with {@link FreshReturnTracker}.
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.</p>
 */
final class EpsilonClosureColdOps {
	private EpsilonClosureColdOps() {
	}

	/**
	 * Re-entrant closure entry point backing {@link EpsilonClosure#closeOne}.
	 */
	static void closeOne(@NotNull EpsilonClosure ec, @NotNull ATNConfig config, @NotNull ATNConfigSet configs,
						 @Nullable ATNConfigSet intermediate, @NotNull Set<ATNConfig> closureBusy,
						 boolean collectPredicates, boolean hasMoreContexts,
						 @Nullable PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon)
	{
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		final ParserATNSimulator sim = ec.simulator;
		final ATNConfigSet prevConfigs = ec.curConfigs;
		final ATNConfigSet prevIntermediate = ec.curIntermediate;
		final Set<ATNConfig> prevBusy = ec.curBusy;
		final PredictionContextCache prevCache = ec.curContextCache;
		final ATNState[] prevStates = ec.curStates;
		final ATNStaticSummary prevSummary = ec.curSummary;
		final int prevSummaryEpoch = ec.curSummaryEpoch;
		final boolean prevHasMore = ec.curHasMoreContexts;
		final boolean prevTreatEof = ec.curTreatEofAsEpsilon;
		final boolean prevDirect = ec.curDirect;
		final boolean prevOptTail = ec.curOptimizeTailCalls;
		final boolean prevTailPreserves = ec.curTailCallPreservesSll;
		final boolean prevFilterPrec = ec.curFilterPrecedence;
		final boolean prevTrackCycles = ec.curTrackReturnCycles;
		final boolean prevNextIsA = ec.curNextIsBufferA;
		final ParserRuleContext prevPrecCtx = ec.curPrecContext;
		final int prevEpsDepth = ec.curEpsDepth;
		final int prevBfsWave = ec.curBfsWave;
		final int prevFreshId = ec.curFreshId;
		final int prevPushTop = ec.activePushTop;

		// Preserve BFS wave polarity, fresh-push handle, and recursive active-spine
		// stack even when an overriding subclass substitutes closureBusy (e.g. a
		// copied HashSet) across close() or standalone recursive closeOne() calls.
		final boolean nestedSameSession = prevConfigs == configs
			&& (prevIntermediate == intermediate || prevBusy == closureBusy);
		final int nextEps = nestedSameSession ? prevEpsDepth + 1 : 0;
		if (nestedSameSession && nextEps >= EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD
			&& !ec.addIntraRuleVisited(config.getState(), config.getContext(), config, depth, collectPredicates)) {
			return;
		}

		ec.curConfigs = configs;
		ec.curIntermediate = intermediate;
		ec.curBusy = closureBusy;
		ec.curContextCache = contextCache;
		ec.curStates = sim.atn.statesSnapshot;
		ec.curSummary = null;
		ec.curSummaryEpoch = 0;
		ec.curHasMoreContexts = hasMoreContexts;
		ec.curTreatEofAsEpsilon = treatEofAsEpsilon;
		ec.curDirect = sim.isBaseSimulator;
		ec.curOptimizeTailCalls = sim.optimize_tail_calls;
		ec.curTailCallPreservesSll = sim.tail_call_preserves_sll;
		ec.curFilterPrecedence = false;
		ec.curPrecContext = null;
		ec.curEpsDepth = nextEps;
		if (!nestedSameSession) {
			// Avoid writing into an enclosing runWaves() session's waveA/waveB
			// tables if an unrelated nested closure runs while inClose is true.
			ec.curTrackReturnCycles = !ec.inClose;
			ec.curNextIsBufferA = false;
			ec.curBfsWave = 0;
			ec.curFreshId = 0;
			ec.activePushTop = 0;
		}
		try {
			ec.walk(config.getState(), config.getContext(), config, depth, collectPredicates);
		}
		finally {
			ec.curConfigs = prevConfigs;
			ec.curIntermediate = prevIntermediate;
			ec.curBusy = prevBusy;
			ec.curContextCache = prevCache;
			ec.curStates = prevStates;
			ec.curSummary = prevSummary;
			ec.curSummaryEpoch = prevSummaryEpoch;
			ec.curHasMoreContexts = prevHasMore;
			ec.curTreatEofAsEpsilon = prevTreatEof;
			ec.curDirect = prevDirect;
			ec.curOptimizeTailCalls = prevOptTail;
			ec.curTailCallPreservesSll = prevTailPreserves;
			ec.curFilterPrecedence = prevFilterPrec;
			ec.curTrackReturnCycles = prevTrackCycles;
			ec.curNextIsBufferA = prevNextIsA;
			ec.curPrecContext = prevPrecCtx;
			ec.curEpsDepth = prevEpsDepth;
			ec.curBfsWave = prevBfsWave;
			ec.curFreshId = prevFreshId;
			ec.activePushTop = prevPushTop;
			if (!ec.inClose && !nestedSameSession) {
				ec.shrinkActivePushReturns();
				ec.visited.clear();
				if (ec.returnTracker != null) {
					ec.returnTracker.clearAndTrim();
				}
			}
		}
	}

	static void applyNoPredTailsSlow(@NotNull EpsilonClosure ec,
									 @NotNull ATNStaticSummary.NoPredEpsilonSummary pec,
									 @NotNull PredictionContext ctx,
									 @NotNull ATNConfig template,
									 int depth)
	{
		if (pec.precLoopStates.length > 0) {
			applyNoPredPrecLoops(ec, pec.precLoopStates, ctx, template, depth, 0);
		}
		final ATNState[] stops = pec.ruleStopStates;
		for (int k = 0, m = stops.length; k < m; k++) {
			ec.walk(stops[k], ctx, template, depth, false);
		}
	}

	/**
	 * Outlined handler for precedence-loop entries surfaced by a
	 * {@link ATNStaticSummary.NoPredEpsilonSummary}.
	 */
	static void applyNoPredPrecLoops(@NotNull EpsilonClosure ec,
									 @NotNull ATNState[] precLoops,
									 @NotNull PredictionContext ctx,
									 @NotNull ATNConfig template,
									 int depth,
									 int epsHops)
	{
		int nextEps = epsHops + 1;
		for (int k = 0, m = precLoops.length; k < m; k++) {
			ATNState pl = precLoops[k];
			if (nextEps >= EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD
				&& !ec.addIntraRuleVisited(pl, ctx, template, depth, false)) {
				continue;
			}
			ec.curEpsDepth = nextEps;
			ec.walk(pl, ctx, template, depth, false);
			ec.curEpsDepth = epsHops;
		}
	}

	static void walkRuleStopTransitionSlow(@NotNull EpsilonClosure ec,
										   @NotNull Transition t,
										   int transitionType,
										   @NotNull PredictionContext predictionContext,
										   @NotNull ATNConfig template,
										   boolean templateSuppressed,
										   int precRuleIndex,
										   int depth,
										   boolean collectPredicates)
	{
		if (transitionType == Transition.EPSILON) {
			boolean suppressPrec = templateSuppressed
				|| (precRuleIndex >= 0 && ((EpsilonTransition) t).outermostPrecedenceReturn() == precRuleIndex);
			ATNConfig c = EpsilonClosure.createSteppedRuleStopTemplate(t.target, predictionContext, template, suppressPrec);
			if (!ec.addClosureBusy(c)) {
				return;
			}
			ec.walk(t.target, predictionContext, c, depth - 1, collectPredicates);
		}
		else if (transitionType == Transition.RULE) {
			RuleTransition ruleTransition = (RuleTransition) t;
			final ParserATNSimulator sim = ec.simulator;
			// walk() already reset curFreshId = 0 on empty-context RuleStopState return,
			// so this push cannot already carry two prior fresh occurrences (though it may
			// initiate a cycle on subsequent waves, which BFS still tracks when enabled).
			boolean tailCall = sim.optimize_tail_calls
				&& ruleTransition.optimizedTailCall
				&& !sim.tail_call_preserves_sll;
			int returnState = ruleTransition.followState.stateNumber;
			if (!collectPredicates && ec.curIntermediate != null) {
				PredictionContext newContext = tailCall
					? predictionContext
					: ec.curContextCache.getChild(predictionContext, returnState);
				ATNConfig stepped = EpsilonClosure.createSteppedRuleStopTemplate(
					ruleTransition.target, newContext, template, false);
				if (!ec.addRulePushVisited(ruleTransition.target, newContext, stepped, depth - 1, false)) {
					return;
				}
				if (!ec.curTrackReturnCycles) {
					ec.curIntermediate.addTransformed(ruleTransition.target, stepped, newContext, ec.curContextCache);
				}
				else {
					enqueueBfsRuleTarget(ec, ruleTransition.target, stepped, newContext, returnState, tailCall);
				}
				return;
			}
			PredictionContext newContext = tailCall
				? predictionContext
				: ec.curContextCache.getChild(predictionContext, returnState);
			if (ec.inClose && ec.isUsingRetainedBusy()
				&& newContext == PredictionContext.EMPTY_LOCAL
				&& template.getSemanticContext() == SemanticContext.NONE) {
				long key = ClosureVisitedSet.packKey(
					ruleTransition.target.stateNumber, template.getAlt(), templateSuppressed ? 1 : 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET);
				if (!ec.visited.addFast(key)) {
					return;
				}
				ATNConfig stepped = EpsilonClosure.createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
				ec.walk(ruleTransition.target, newContext, stepped, depth - 1, collectPredicates);
				return;
			}
			ATNConfig c = EpsilonClosure.createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
			if (!ec.addClosureBusy(c)) {
				return;
			}
			ec.walk(ruleTransition.target, newContext, c, depth - 1, collectPredicates);
		}
		else {
			closeRareTransitionDirect(ec, predictionContext, template, t, transitionType, true, depth, collectPredicates);
		}
	}

	static void closeRuleStopFallback(@NotNull EpsilonClosure ec,
									  @NotNull PredictionContext predictionContext,
									  int nonEmptySize,
									  @NotNull ATNConfig template,
									  int depth,
									  boolean collectPredicates)
	{
		final ParserATNSimulator sim = ec.simulator;
		final ATN atn = sim.atn;
		final boolean direct = ec.curDirect;
		final int savedEps = ec.curEpsDepth;
		final int savedFresh = ec.curFreshId;
		ec.curEpsDepth = 0;
		try {
			for (int i = 0; i < nonEmptySize; i++) {
				PredictionContext newContext = predictionContext.getParent(i);
				int rs = predictionContext.getReturnState(i);
				ATNState returnState = atn.getCachedState(rs);
				boolean popped = !direct && ec.popIfActiveReturnTop(rs);
				try {
					if (savedFresh != 0) {
						ec.curFreshId = ec.popFresh(savedFresh, rs);
					}
					if (direct) {
						ec.walk(returnState, newContext, template, depth - 1, collectPredicates);
					}
					else {
						ATNConfig c = template.transform(returnState, newContext, false);
						sim.closure(c, ec.curConfigs, ec.curIntermediate, ec.curBusy, collectPredicates,
							ec.curHasMoreContexts, ec.curContextCache, depth - 1, ec.curTreatEofAsEpsilon);
					}
				}
				finally {
					if (savedFresh != 0) {
						ec.curFreshId = savedFresh;
					}
					if (popped) {
						ec.restoreActiveReturn(rs);
					}
				}
			}
		}
		finally {
			ec.curEpsDepth = savedEps;
		}
	}

	/**
	 * Outlined cold handler for non-epsilon/non-rule direct transitions
	 * (predicates, actions, precedence predicates, and EOF-as-epsilon).
	 */
	static void closeRareTransitionDirect(@NotNull EpsilonClosure ec,
										  @NotNull PredictionContext predictionContext,
										  @NotNull ATNConfig template,
										  @NotNull Transition t,
										  int transitionType,
										  boolean configAtRuleStop,
										  int depth,
										  boolean collectPredicates)
	{
		final boolean inContext = depth == 0;
		boolean continueCollecting = collectPredicates;
		ATNConfig nextTemplate = template;
		switch (transitionType) {
		case Transition.PREDICATE: {
			PredicateTransition pt = (PredicateTransition) t;
			if (collectPredicates && (!pt.isCtxDependent || inContext)) {
				SemanticContext curSem = template.getSemanticContext();
				SemanticContext newSemCtx = SemanticContext.and(curSem, pt.getPredicate());
				if (newSemCtx != curSem) {
					nextTemplate = template.transformParser(pt.target, predictionContext, newSemCtx);
				}
			}
			break;
		}
		case Transition.ACTION:
			continueCollecting = false;
			break;
		case Transition.PRECEDENCE: {
			PrecedencePredicateTransition pt = (PrecedencePredicateTransition) t;
			if (collectPredicates && inContext) {
				if (!configAtRuleStop && ec.curFilterPrecedence && template.getAlt() == 1) {
					if (!ec.simulator.parser.precpred(ec.curPrecContext, pt.precedence)) {
						return;
					}
					break;
				}
				SemanticContext curSem = template.getSemanticContext();
				SemanticContext newSemCtx = SemanticContext.and(curSem, pt.getPredicate());
				if (newSemCtx != curSem) {
					nextTemplate = template.transformParser(pt.target, predictionContext, newSemCtx);
				}
			}
			break;
		}
		case Transition.ATOM:
		case Transition.RANGE:
		case Transition.SET:
			if (ec.curTreatEofAsEpsilon && t.matches(Token.EOF, 0, 1)) {
				break;
			}
			return;
		default:
			return;
		}

		int newDepth = depth;
		if (configAtRuleStop) {
			ATNConfig c = nextTemplate == template
				? template.transformParser(t.target, predictionContext)
				: nextTemplate;
			c.setOuterContextDepth(c.getOuterContextDepth() + 1);
			if (!ec.addDirectBusy(c)) {
				return;
			}
			newDepth--;
			nextTemplate = c;
		}
		else if (!t.epsilon) {
			ATNConfig c = template.transformParser(t.target, predictionContext);
			if (!ec.addDirectBusy(c)) {
				return;
			}
			nextTemplate = c;
		}

		final int savedEps = ec.curEpsDepth;
		if (!configAtRuleStop && t.epsilon) {
			int nextEps = savedEps + 1;
			if (nextEps >= EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD
				&& !ec.addIntraRuleVisited(t.target, predictionContext, nextTemplate, newDepth, continueCollecting)) {
				return;
			}
			ec.curEpsDepth = nextEps;
		}
		else {
			ec.curEpsDepth = 0;
		}
		ec.walk(t.target, predictionContext, nextTemplate, newDepth, continueCollecting);
		ec.curEpsDepth = savedEps;
	}

	/**
	 * Outlined virtual-override edge walk for {@link ParserATNSimulator} subclasses.
	 */
	static void walkVirtual(@NotNull EpsilonClosure ec,
							@NotNull ATNState p,
							@NotNull PredictionContext predictionContext,
							@NotNull ATNConfig template,
							@Nullable Transition[] frozen,
							int n,
							boolean configAtRuleStop,
							boolean maybeSuppressPrecedenceEdge,
							int depth,
							boolean collectPredicates)
	{
		final ParserATNSimulator sim = ec.simulator;
		final ATNConfig config = (template.getState() == p && template.getContext() == predictionContext)
			? template
			: template.transformParser(p, predictionContext);
		final DFA dfa = sim.getDfaForClosure();
		final boolean optimizeTailCalls = sim.optimize_tail_calls;
		final boolean tailCallPreservesSll = sim.tail_call_preserves_sll;
		final boolean inContext = depth == 0;
		final boolean treatEof = ec.curTreatEofAsEpsilon;

		for (int i = 0; i < n; i++) {
			if (i == 0 && maybeSuppressPrecedenceEdge
				&& EpsilonClosure.shouldSuppressPrecedenceEdge((StarLoopEntryState) p, predictionContext)) {
				continue;
			}

			Transition t = frozen != null ? frozen[i] : p.getOptimizedTransition(i);
			if (!treatEof && !t.epsilon) {
				continue;
			}

			final int transitionType = t.serializationType;
			boolean continueCollecting = transitionType != Transition.ACTION && collectPredicates;
			ATNConfig c = sim.getEpsilonTarget(config, t, continueCollecting, inContext, ec.curContextCache, treatEof);
			if (c != null) {
				if (transitionType == Transition.RULE && ec.curIntermediate != null && !collectPredicates) {
					RuleTransition rt = (RuleTransition) t;
					boolean tailCall = optimizeTailCalls && rt.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));
					int returnState = rt.followState.stateNumber;
					if (!tailCall && ec.curBfsWave >= 2 && ec.isFreshBfsReturnCycle(returnState)) {
						continue;
					}
					int pushDepth = depth;
					if (configAtRuleStop) {
						c.setOuterContextDepth(c.getOuterContextDepth() + 1);
						pushDepth = depth - 1;
					}
					if (!ec.addRulePushVisited(c.getState(), c.getContext(), c, pushDepth, false)) {
						continue;
					}
					if (!ec.curTrackReturnCycles) {
						ec.curIntermediate.add(c, ec.curContextCache);
					}
					else {
						enqueueBfsVirtualTarget(ec, c, returnState, tailCall);
					}
					continue;
				}

				int newDepth = depth;
				int pushedReturn = -1;
				if (configAtRuleStop) {
					if (transitionType == Transition.EPSILON && dfa != null && dfa.isPrecedenceDfa()) {
						int outermostPrecedenceReturn = ((EpsilonTransition) t).outermostPrecedenceReturn();
						if (outermostPrecedenceReturn == dfa.atnStartState.ruleIndex) {
							c.setPrecedenceFilterSuppressed(true);
						}
					}
					c.setOuterContextDepth(c.getOuterContextDepth() + 1);
					if (!ec.curBusy.add(c)) {
						continue;
					}
					newDepth--;
				}
				else if (transitionType == Transition.RULE) {
					RuleTransition ruleTransition = (RuleTransition) t;
					boolean tailCall = optimizeTailCalls && ruleTransition.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));
					if (tailCall) {
						if (newDepth == 0) {
							newDepth--;
							if (!tailCallPreservesSll && PredictionContext.isEmptyLocal(predictionContext)) {
								c.setOuterContextDepth(c.getOuterContextDepth() + 1);
							}
						}
					}
					else {
						int returnState = ruleTransition.followState.stateNumber;
						if (ec.countActivePushReturn(returnState) >= 2) {
							continue;
						}
						if (newDepth >= 0) {
							newDepth++;
						}
						pushedReturn = returnState;
					}
					if (!ec.addRulePushVisited(c.getState(), c.getContext(), c, newDepth, continueCollecting)) {
						continue;
					}
				}
				else if (!t.epsilon && !ec.curBusy.add(c)) {
					continue;
				}

				if (pushedReturn >= 0) {
					ec.pushActiveReturn(pushedReturn);
					try {
						sim.closure(c, ec.curConfigs, ec.curIntermediate, ec.curBusy, continueCollecting,
							ec.curHasMoreContexts, ec.curContextCache, newDepth, treatEof);
					}
					finally {
						ec.popActiveReturn();
					}
				}
				else {
					sim.closure(c, ec.curConfigs, ec.curIntermediate, ec.curBusy, continueCollecting,
						ec.curHasMoreContexts, ec.curContextCache, newDepth, treatEof);
				}
			}
		}
	}

	/**
	 * Enqueues a direct BFS rule target into {@code ec.curIntermediate} and
	 * records its wave-fresh history (only invoked when
	 * {@code ec.curTrackReturnCycles} is {@code true}).
	 */
	static void enqueueBfsRuleTarget(@NotNull EpsilonClosure ec,
									 @NotNull ATNState target,
									 @NotNull ATNConfig template,
									 @NotNull PredictionContext newCtx,
									 int returnState,
									 boolean isTail)
	{
		final ATNConfigSet next = ec.curIntermediate;
		final int parentFresh = ec.curFreshId;
		if (isTail && parentFresh == FreshReturnTracker.EMPTY_FRESH) {
			next.addTransformed(target, template, newCtx, ec.curContextCache);
			return;
		}
		ATNConfig slot = next.addTransformedReturningSlot(target, template, newCtx, ec.curContextCache);
		recordQueuedPush(ec, slot, returnState, isTail, parentFresh);
	}

	/**
	 * Enqueues a virtual-path BFS rule target into {@code ec.curIntermediate}
	 * and records its wave-fresh history (only invoked when
	 * {@code ec.curTrackReturnCycles} is {@code true}).
	 */
	static void enqueueBfsVirtualTarget(@NotNull EpsilonClosure ec,
										@NotNull ATNConfig c,
										int returnState,
										boolean isTail)
	{
		final ATNConfigSet next = ec.curIntermediate;
		final int parentFresh = ec.curFreshId;
		if (isTail && parentFresh == FreshReturnTracker.EMPTY_FRESH) {
			next.add(c, ec.curContextCache);
			return;
		}
		ATNConfig slot = next.addReturningSlot(c, ec.curContextCache);
		recordQueuedPush(ec, slot, returnState, isTail, parentFresh);
	}

	/**
	 * Records the wave-fresh history handle for a config just added or merged
	 * into the BFS {@code next} worklist.
	 */
	static void recordQueuedPush(@NotNull EpsilonClosure ec,
								 @Nullable ATNConfig slot,
								 int returnState,
								 boolean isTail,
								 int parentFresh)
	{
		if (!isTail) {
			ec.visited.recordQueuedReturnState(returnState, ec.curBfsWave);
		}
		if (slot == null) {
			return;
		}
		FreshReturnTracker tracker = ec.returnTracker;
		if (tracker == null) {
			tracker = new FreshReturnTracker();
			ec.returnTracker = tracker;
		}
		tracker.recordNextWavePush(slot, parentFresh, returnState, isTail, ec.curNextIsBufferA);
	}
}
