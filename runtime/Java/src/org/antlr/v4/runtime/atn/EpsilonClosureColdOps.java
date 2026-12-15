/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Outlined cold-path helper operations for {@link EpsilonClosure}, handling
 * precedence-loop summary tails, non-fast rule-stop transitions, rare
 * predicate/action/EOF transitions, and virtual {@link ParserATNSimulator}
 * subclass override dispatch.
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.</p>
 */
final class EpsilonClosureColdOps {
	private EpsilonClosureColdOps() {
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
			// closeRuleStop always normalizes RuleStopState follow context to EMPTY_LOCAL,
			// so isEmptyLocal(predictionContext) is true and no fresh return cycle can exist.
			boolean tailCall = sim.optimize_tail_calls
				&& ruleTransition.optimizedTailCall
				&& !sim.tail_call_preserves_sll;
			int returnState = ruleTransition.followState.stateNumber;
			if (!collectPredicates && ec.curIntermediate != null) {
				PredictionContext newContext = tailCall
					? predictionContext
					: ec.curContextCache.getChild(predictionContext, returnState);
				if (!ec.addRulePushVisited(ruleTransition.target, newContext, template, depth, false)) {
					return;
				}
				enqueueBfsRuleTarget(ec, ec.curIntermediate, ruleTransition.target, template, newContext, returnState, tailCall, 0);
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
		for (int i = 0; i < nonEmptySize; i++) {
			PredictionContext newContext = predictionContext.getParent(i);
			int rs = predictionContext.getReturnState(i);
			ATNState returnState = atn.getCachedState(rs);
			boolean popped = !direct && ec.popIfActiveReturnTop(rs);
			ec.curFreshId = savedFresh != 0 ? ec.popFresh(savedFresh, rs) : 0;
			try {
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
				ec.curFreshId = savedFresh;
				if (popped) {
					ec.restoreActiveReturn(rs);
				}
			}
		}
		ec.curEpsDepth = savedEps;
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
					if (!ec.addRulePushVisited(c.getState(), c.getContext(), c, depth, false)) {
						continue;
					}
					enqueueBfsVirtualTarget(ec, ec.curIntermediate, c, returnState, tailCall, ec.curFreshId);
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
	 * Enqueues a direct BFS rule target and records its wave-fresh history
	 * (called only when {@code ec.curTrackReturnCycles} is {@code true}).
	 */
	static void enqueueBfsRuleTarget(@NotNull EpsilonClosure ec,
									 @NotNull ATNConfigSet next,
									 @NotNull ATNState target,
									 @NotNull ATNConfig template,
									 @NotNull PredictionContext newCtx,
									 int returnState,
									 boolean isTail,
									 int parentFresh)
	{
		if (!isTail) {
			ec.visited.recordQueuedReturnState(returnState, ec.curBfsWave);
		}
		int prevSize = next.size();
		next.addTransformed(target, template, newCtx, ec.curContextCache);
		recordQueuedFresh(ec, next, prevSize, target, template.getAlt(),
			template.getSemanticContext(), returnState, isTail, parentFresh);
	}

	/**
	 * Enqueues a virtual-path BFS rule target and records its wave-fresh history.
	 */
	static void enqueueBfsVirtualTarget(@NotNull EpsilonClosure ec,
										@NotNull ATNConfigSet next,
										@NotNull ATNConfig c,
										int returnState,
										boolean isTail,
										int parentFresh)
	{
		if (!isTail) {
			ec.visited.recordQueuedReturnState(returnState, ec.curBfsWave);
		}
		int prevSize = next.size();
		next.add(c, ec.curContextCache);
		recordQueuedFresh(ec, next, prevSize, c.getState(), c.getAlt(),
			c.getSemanticContext(), returnState, isTail, parentFresh);
	}

	/**
	 * Records the wave-fresh push handle for a config just added or merged into
	 * the BFS {@code next} worklist. Only invoked when {@code ec.curTrackReturnCycles}
	 * is {@code true}.
	 */
	static void recordQueuedFresh(@NotNull EpsilonClosure ec,
								  @NotNull ATNConfigSet next,
								  int prevSize,
								  @NotNull ATNState target,
								  int alt,
								  @Nullable SemanticContext sem,
								  int returnState,
								  boolean isTail,
								  int parentFresh)
	{
		if (isTail && parentFresh == FreshReturnTracker.EMPTY_FRESH) {
			return;
		}
		ATNConfig slot = next.size() > prevSize
			? next.elementsArray()[prevSize]
			: next.findMatchingConfig(target, alt, sem);
		if (slot == null) {
			return;
		}
		FreshReturnTracker tracker = ec.returnTracker;
		if (tracker == null) {
			tracker = new FreshReturnTracker();
			ec.returnTracker = tracker;
		}
		int pushedFresh = isTail ? parentFresh : tracker.push(parentFresh, returnState);
		tracker.recordNextWaveFresh(slot, pushedFresh, ec.curNextIsBufferA);
	}

	/**
	 * Reusable stamped open-addressed identity map {@code ATNConfig -> int}
	 * extending {@link OpenTableBase} (power-of-two capacity, 0.5 load factor,
	 * O(1) epoch reset, and O(k) sparse key clearing on {@link #clearAndTrim()}).
	 */
	static final class StampedConfigTable extends OpenTableBase {
		static final int INITIAL_CAP = 32;
		static final int NOT_FOUND = -1;

		@Nullable ATNConfig[] keys;
		@Nullable int[] vals;
		@Nullable int[] stamps;
		int stamp;
		boolean dirty;

		private void alloc(int cap) {
			keys = new ATNConfig[cap];
			vals = new int[cap];
			stamps = new int[cap];
			initMeta(cap, true);
			assigned = 0;
			usedSlots = new int[DEFAULT_SPARSE_TRACK];
			usedCount = 0;
			stamp = 1;
		}

		void advanceStamp() {
			if (!dirty) {
				return;
			}
			assigned = 0;
			stamp = nextStamp(stamp, stamps);
		}

		int get(@NotNull ATNConfig key) {
			final ATNConfig[] kArr = keys;
			if (kArr == null) {
				return NOT_FOUND;
			}
			final int curStamp = stamp;
			final int[] sArr = stamps;
			final int m = mask;
			int slot = mix32(System.identityHashCode(key)) & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					return vals[slot];
				}
				slot = (slot + 1) & m;
			}
			return NOT_FOUND;
		}

		void put(@NotNull ATNConfig key, int val) {
			int[] sArr = stamps;
			if (sArr == null) {
				alloc(INITIAL_CAP);
				sArr = stamps;
			}
			else if (assigned >= resizeAt) {
				rehash();
				sArr = stamps;
			}
			final int curStamp = stamp;
			final int m = mask;
			final ATNConfig[] kArr = keys;
			int slot = mix32(System.identityHashCode(key)) & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					vals[slot] = val;
					return;
				}
				slot = (slot + 1) & m;
			}
			if (kArr[slot] == null) {
				recordUsedSlotGrowable(slot, DEFAULT_SPARSE_TRACK);
			}
			kArr[slot] = key;
			vals[slot] = val;
			sArr[slot] = curStamp;
			assigned++;
			dirty = true;
		}

		private void rehash() {
			disableTracking();
			final ATNConfig[] oldKeys = keys;
			final int oldCap = oldKeys.length;
			final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "StampedConfigTable");
			final int[] oldVals = vals;
			final int[] oldStamps = stamps;
			final int curStamp = stamp;
			final ATNConfig[] newKeys = new ATNConfig[newCap];
			final int[] newVals = new int[newCap];
			final int[] newStamps = new int[newCap];
			final int newMask = newCap - 1;
			int copied = 0;
			for (int i = 0; i < oldCap; i++) {
				if (oldStamps[i] == curStamp) {
					ATNConfig k = oldKeys[i];
					int slot = mix32(System.identityHashCode(k)) & newMask;
					while (newStamps[slot] == 1) {
						slot = (slot + 1) & newMask;
					}
					newKeys[slot] = k;
					newVals[slot] = oldVals[i];
					newStamps[slot] = 1;
					copied++;
				}
			}
			keys = newKeys;
			vals = newVals;
			stamps = newStamps;
			initMeta(newCap, true);
			assigned = copied;
			stamp = 1;
		}

		void clearAndTrim() {
			if (!dirty) {
				return;
			}
			final int cap = keys.length;
			if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
				keys = null;
				vals = null;
				stamps = null;
				usedSlots = null;
				usedCount = -1;
				mask = 0;
				resizeAt = 0;
				assigned = 0;
				stamp = 0;
				dirty = false;
				return;
			}
			if (canSparseClear(cap)) {
				final ATNConfig[] kArr = keys;
				final int[] slots = usedSlots;
				for (int i = 0, uc = usedCount; i < uc; i++) {
					kArr[slots[i]] = null;
				}
				usedCount = 0;
				assigned = 0;
				stamp = nextStamp(stamp, stamps);
				dirty = false;
				return;
			}
			Arrays.fill(keys, null);
			finishDenseClear(cap, MIN_CAPACITY, DEFAULT_SPARSE_TRACK);
			stamp = nextStamp(stamp, stamps);
			dirty = false;
		}

		boolean isOversized(int maxCap) {
			return keys != null && keys.length > maxCap;
		}
	}

	/**
	 * Wave-bounded exact fresh-return push tracker for BFS epsilon closures.
	 *
	 * <p>Records only the fresh {@link RuleTransition} pushes performed during
	 * the current {@link EpsilonClosure#close} call in a compact primitive DAG
	 * arena (handle {@code 0} denotes {@link #EMPTY_FRESH}, i.e. pre-existing
	 * {@link PredictionContext} frames). Never traverses pre-existing
	 * {@link PredictionContext} chains, keeping per-closure cycle checks
	 * strictly independent of input nesting depth {@code D} and fully iterative
	 * (zero Java recursion).</p>
	 */
	static final class FreshReturnTracker {
		static final int EMPTY_FRESH = 0;
		static final int UNION_TAG = Integer.MIN_VALUE;
		static final int INITIAL_NODE_CAP = 32;

		@Nullable int[] nodeRs;
		@Nullable int[] nodeLeft;
		@Nullable int[] nodeRight;
		int nodeCount = 1;

		@Nullable int[] memoStamp;
		@Nullable int[] memoVal;
		int memoEpoch;
		@Nullable int[] workStack;

		final StampedConfigTable waveA = new StampedConfigTable();
		final StampedConfigTable waveB = new StampedConfigTable();

		void reset() {
			nodeCount = 1;
			waveA.advanceStamp();
			waveB.advanceStamp();
		}

		void clearAndTrim() {
			nodeCount = 1;
			if (nodeRs != null && nodeRs.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
				nodeRs = null;
				nodeLeft = null;
				nodeRight = null;
				memoStamp = null;
				memoVal = null;
				memoEpoch = 0;
			}
			if (workStack != null && workStack.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
				workStack = null;
			}
			waveA.clearAndTrim();
			waveB.clearAndTrim();
		}

		boolean isOversized(int maxCap) {
			return (nodeRs != null && nodeRs.length > maxCap)
				|| (workStack != null && workStack.length > maxCap)
				|| waveA.isOversized(maxCap)
				|| waveB.isOversized(maxCap);
		}

		void advanceWave(boolean nextIsA) {
			if (nextIsA) {
				waveA.advanceStamp();
			}
			else {
				waveB.advanceStamp();
			}
		}

		int getCurrentWaveFresh(@NotNull ATNConfig cfg, boolean curIsA) {
			int id = (curIsA ? waveA : waveB).get(cfg);
			return id == StampedConfigTable.NOT_FOUND ? EMPTY_FRESH : id;
		}

		void recordNextWaveFresh(@NotNull ATNConfig slot, int freshId, boolean nextIsA) {
			StampedConfigTable tbl = nextIsA ? waveA : waveB;
			int existing = tbl.get(slot);
			if (existing == StampedConfigTable.NOT_FOUND) {
				tbl.put(slot, freshId);
			}
			else if (existing != freshId) {
				tbl.put(slot, union(existing, freshId));
			}
		}

		private int allocNode() {
			if (nodeRs == null) {
				nodeRs = new int[INITIAL_NODE_CAP];
				nodeLeft = new int[INITIAL_NODE_CAP];
				nodeRight = new int[INITIAL_NODE_CAP];
			}
			else if (nodeCount == nodeRs.length) {
				int newCap = nodeRs.length << 1;
				if (newCap <= 0) {
					throw new OutOfMemoryError("FreshReturnTracker arena capacity overflow");
				}
				nodeRs = Arrays.copyOf(nodeRs, newCap);
				nodeLeft = Arrays.copyOf(nodeLeft, newCap);
				nodeRight = Arrays.copyOf(nodeRight, newCap);
			}
			return nodeCount++;
		}

		int push(int parentId, int returnState) {
			int id = allocNode();
			nodeRs[id] = returnState;
			nodeLeft[id] = parentId;
			nodeRight[id] = 0;
			return id;
		}

		int union(int a, int b) {
			if (a == EMPTY_FRESH) {
				return b;
			}
			if (b == EMPTY_FRESH || a == b) {
				return a;
			}
			final int[] rs = nodeRs;
			if (rs[a] == UNION_TAG && (nodeLeft[a] == b || nodeRight[a] == b)) {
				return a;
			}
			if (rs[b] == UNION_TAG && (nodeLeft[b] == a || nodeRight[b] == a)) {
				return b;
			}
			int id = allocNode();
			nodeRs[id] = UNION_TAG;
			nodeLeft[id] = a;
			nodeRight[id] = b;
			return id;
		}

		/**
		 * Pops one frame matching {@code returnState} from the fresh history
		 * {@code id}. Pre-existing frames ({@link #EMPTY_FRESH}) remain
		 * {@link #EMPTY_FRESH}; top-level unions filter branches matching
		 * {@code returnState} iteratively without descending past PUSH nodes.
		 */
		int pop(int id, int returnState) {
			if (id <= EMPTY_FRESH) {
				return EMPTY_FRESH;
			}
			final int rs = nodeRs[id];
			if (rs != UNION_TAG) {
				return rs == returnState ? nodeLeft[id] : EMPTY_FRESH;
			}
			return popUnion(id, returnState);
		}

		private int popUnion(int rootId, int returnState) {
			final int curStamp = nextMemoStamp(rootId + 1, false);
			final int[] stamps = memoStamp;
			int[] stack = ensureStack(16);
			int sp = 0;
			stack[sp++] = rootId;
			int result = EMPTY_FRESH;
			while (sp > 0) {
				int u = stack[--sp];
				if (stamps[u] == curStamp) {
					continue;
				}
				stamps[u] = curStamp;
				int urs = nodeRs[u];
				if (urs == UNION_TAG) {
					if (sp + 2 > stack.length) {
						stack = ensureStack(sp + 2);
					}
					stack[sp++] = nodeRight[u];
					stack[sp++] = nodeLeft[u];
				}
				else if (urs == returnState) {
					result = union(result, nodeLeft[u]);
				}
			}
			return result;
		}

		/**
		 * Returns {@code true} iff some path in the fresh arena from
		 * {@code rootId} down to {@link #EMPTY_FRESH} already contains at least
		 * two fresh pushes of {@code returnState}.
		 */
		boolean hasTwoFresh(int rootId, int returnState) {
			if (rootId <= EMPTY_FRESH) {
				return false;
			}
			final int[] rsArr = nodeRs;
			final int[] leftArr = nodeLeft;
			int hits = 0;
			int cur = rootId;
			while (cur > EMPTY_FRESH) {
				int rs = rsArr[cur];
				if (rs == UNION_TAG) {
					return hasTwoFreshDag(cur, returnState, 2 - hits);
				}
				if (rs == returnState && ++hits >= 2) {
					return true;
				}
				cur = leftArr[cur];
			}
			return false;
		}

		private boolean hasTwoFreshDag(int startId, int returnState, int needed) {
			final int curStamp = nextMemoStamp(startId + 1, true);
			final int[] stamps = memoStamp;
			final int[] vals = memoVal;
			final int[] rsArr = nodeRs;
			final int[] leftArr = nodeLeft;
			final int[] rightArr = nodeRight;
			int[] stack = ensureStack(16);
			int sp = 0;
			stack[sp++] = startId;
			while (sp > 0) {
				int frame = stack[--sp];
				if (frame >= 0) {
					if (stamps[frame] == curStamp) {
						continue;
					}
					int rs = rsArr[frame];
					if (rs == UNION_TAG) {
						int a = leftArr[frame];
						int b = rightArr[frame];
						boolean aReady = stamps[a] == curStamp;
						boolean bReady = stamps[b] == curStamp;
						if (aReady && bReady) {
							int va = vals[a];
							int vb = vals[b];
							vals[frame] = va >= vb ? va : vb;
							stamps[frame] = curStamp;
						}
						else {
							if (sp + 3 > stack.length) {
								stack = ensureStack(sp + 3);
							}
							stack[sp++] = ~frame;
							if (!bReady) {
								stack[sp++] = b;
							}
							if (!aReady) {
								stack[sp++] = a;
							}
						}
					}
					else {
						int p = leftArr[frame];
						if (p == EMPTY_FRESH || stamps[p] == curStamp) {
							int v = (p == EMPTY_FRESH ? 0 : vals[p]) + (rs == returnState ? 1 : 0);
							vals[frame] = v > 2 ? 2 : v;
							stamps[frame] = curStamp;
						}
						else {
							if (sp + 2 > stack.length) {
								stack = ensureStack(sp + 2);
							}
							stack[sp++] = ~frame;
							stack[sp++] = p;
						}
					}
				}
				else {
					int u = ~frame;
					if (stamps[u] == curStamp) {
						continue;
					}
					int rs = rsArr[u];
					int v;
					if (rs == UNION_TAG) {
						int va = vals[leftArr[u]];
						int vb = vals[rightArr[u]];
						v = va >= vb ? va : vb;
					}
					else {
						int p = leftArr[u];
						v = (p == EMPTY_FRESH ? 0 : vals[p]) + (rs == returnState ? 1 : 0);
						if (v > 2) {
							v = 2;
						}
					}
					vals[u] = v;
					stamps[u] = curStamp;
				}
			}
			return vals[startId] >= needed;
		}

		private int nextMemoStamp(int minLen, boolean needVals) {
			if (memoStamp == null || memoStamp.length < minLen) {
				int cap = nodeRs.length;
				memoStamp = new int[cap];
				if (needVals) {
					memoVal = new int[cap];
				}
				memoEpoch = 1;
				return 1;
			}
			if (needVals && (memoVal == null || memoVal.length < minLen)) {
				memoVal = new int[memoStamp.length];
			}
			int next = memoEpoch + 1;
			if (next == 0) {
				Arrays.fill(memoStamp, 0);
				next = 1;
			}
			memoEpoch = next;
			return next;
		}

		private int[] ensureStack(int needed) {
			int[] st = workStack;
			if (st == null) {
				st = new int[INITIAL_NODE_CAP];
				workStack = st;
			}
			else if (st.length < needed) {
				int cap = st.length;
				while (cap < needed) {
					cap <<= 1;
				}
				st = Arrays.copyOf(st, cap);
				workStack = st;
			}
			return st;
		}
	}
}

