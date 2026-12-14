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
				if (!tailCall) {
					ec.recordBfsQueuedReturnState(returnState);
				}
				ec.curIntermediate.addTransformed(ruleTransition.target, template, newContext, ec.curContextCache);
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
		ec.curEpsDepth = 0;
		for (int i = 0; i < nonEmptySize; i++) {
			PredictionContext newContext = predictionContext.getParent(i);
			int rs = predictionContext.getReturnState(i);
			ATNState returnState = atn.getCachedState(rs);
			boolean popped = !direct && ec.popIfActiveReturnTop(rs);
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
					if (!tailCall && ec.curBfsWave >= 2
						&& ec.isFreshBfsReturnCycle(predictionContext, rt.followState.stateNumber)) {
						continue;
					}
					if (!ec.addRulePushVisited(c.getState(), c.getContext(), c, depth, false)) {
						continue;
					}
					if (!tailCall) {
						ec.recordBfsQueuedReturnState(rt.followState.stateNumber);
					}
					ec.curIntermediate.add(c, ec.curContextCache);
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
	 * Reusable stamped open-addressed identity map {@code PredictionContext -> int}
	 * extending {@link OpenTableBase} (power-of-two capacity, 0.5 load factor,
	 * O(1) epoch reset, and O(k) sparse key clearing on {@link #clearAndTrim()}).
	 */
	static final class StampedContextTable extends OpenTableBase {
		static final int INITIAL_CAP = 32;
		static final int NOT_FOUND = -1;

		@Nullable PredictionContext[] keys;
		@Nullable int[] vals;
		@Nullable int[] stamps;
		int stamp;
		boolean dirty;

		private void alloc(int cap) {
			keys = new PredictionContext[cap];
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

		int get(@NotNull PredictionContext key) {
			final PredictionContext[] kArr = keys;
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

		void put(@NotNull PredictionContext key, int val) {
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
			final PredictionContext[] kArr = keys;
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
			final PredictionContext[] oldKeys = keys;
			final int oldCap = oldKeys.length;
			final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "StampedContextTable");
			final int[] oldVals = vals;
			final int[] oldStamps = stamps;
			final int curStamp = stamp;
			final PredictionContext[] newKeys = new PredictionContext[newCap];
			final int[] newVals = new int[newCap];
			final int[] newStamps = new int[newCap];
			final int newMask = newCap - 1;
			int copied = 0;
			for (int i = 0; i < oldCap; i++) {
				if (oldStamps[i] == curStamp) {
					PredictionContext k = oldKeys[i];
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
				final PredictionContext[] kArr = keys;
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
	 * Lazy DAG-aware fresh-return cycle tracker allocated only on closures whose
	 * BFS return states repeat across two distinct waves.
	 */
	static final class FreshReturnTracker {
		private int maxSourceCtxDepth = -1;
		final StampedContextTable depthTable = new StampedContextTable();
		final StampedContextTable hitsTable = new StampedContextTable();

		void reset() {
			if (maxSourceCtxDepth >= 0) {
				maxSourceCtxDepth = -1;
			}
			depthTable.advanceStamp();
		}

		void clearAndTrim() {
			if (maxSourceCtxDepth >= 0) {
				maxSourceCtxDepth = -1;
			}
			depthTable.clearAndTrim();
			hitsTable.clearAndTrim();
		}

		boolean isOversized(int maxCap) {
			return depthTable.isOversized(maxCap) || hitsTable.isOversized(maxCap);
		}

		boolean isFreshReturnCycle(@Nullable ATNConfigSet sourceConfigs,
								   @NotNull PredictionContext ctx,
								   int returnState)
		{
			if (ctx.isEmpty()) {
				return false;
			}
			int maxSrc = maxSourceCtxDepth;
			if (maxSrc < 0) {
				maxSrc = computeMaxSourceContextDepth(sourceConfigs);
				maxSourceCtxDepth = maxSrc;
			}

			int prefixLen = 0;
			PredictionContext cur = ctx;
			while (cur instanceof SingletonPredictionContext) {
				prefixLen++;
				cur = ((SingletonPredictionContext) cur).parent;
			}
			if (cur.isEmpty()) {
				int fresh = prefixLen - maxSrc;
				if (fresh < 2) {
					return false;
				}
				int hits = 0;
				PredictionContext scan = ctx;
				for (int i = 0; i < fresh; i++) {
					SingletonPredictionContext spc = (SingletonPredictionContext) scan;
					if (spc.returnState == returnState && ++hits >= 2) {
						return true;
					}
					scan = spc.parent;
				}
				return false;
			}

			int tailDepth = computeNodeDepth(cur);
			int fresh = prefixLen + tailDepth - maxSrc;
			if (fresh < 2) {
				return false;
			}
			int prefixFresh = prefixLen < fresh ? prefixLen : fresh;
			int prefixHits = 0;
			if (prefixFresh > 0) {
				PredictionContext scan = ctx;
				for (int i = 0; i < prefixFresh; i++) {
					SingletonPredictionContext spc = (SingletonPredictionContext) scan;
					if (spc.returnState == returnState && ++prefixHits >= 2) {
						return true;
					}
					scan = spc.parent;
				}
			}
			if (tailDepth <= maxSrc) {
				return false;
			}
			hitsTable.advanceStamp();
			return prefixHits + computeMaxFreshHits(cur, returnState, maxSrc) >= 2;
		}

		private int computeMaxSourceContextDepth(@Nullable ATNConfigSet source) {
			if (source == null) {
				return 0;
			}
			int max = 0;
			PredictionContext prev = null;
			ATNConfig[] arr = source.elementsArray();
			for (int i = 0, n = source.size(); i < n; i++) {
				PredictionContext c = arr[i].getContext();
				if (c == prev || c.isEmpty()) {
					continue;
				}
				prev = c;
				int d = 0;
				PredictionContext scan = c;
				while (scan instanceof SingletonPredictionContext) {
					d++;
					scan = ((SingletonPredictionContext) scan).parent;
				}
				if (!scan.isEmpty()) {
					d += computeNodeDepth(scan);
				}
				if (d > max) {
					max = d;
				}
			}
			return max;
		}

		private int computeNodeDepth(@NotNull PredictionContext ctx) {
			if (ctx.isEmpty()) {
				return 0;
			}
			int cached = depthTable.get(ctx);
			if (cached != StampedContextTable.NOT_FOUND) {
				return cached;
			}
			int prefix = 0;
			PredictionContext tail = ctx;
			while (tail instanceof SingletonPredictionContext) {
				int tailCached = depthTable.get(tail);
				if (tailCached != StampedContextTable.NOT_FOUND) {
					int res = prefix + tailCached;
					depthTable.put(ctx, res);
					return res;
				}
				prefix++;
				tail = ((SingletonPredictionContext) tail).parent;
			}
			int tailDepth = 0;
			if (tail instanceof ArrayPredictionContext) {
				int arrCached = depthTable.get(tail);
				if (arrCached != StampedContextTable.NOT_FOUND) {
					tailDepth = arrCached;
				}
				else {
					ArrayPredictionContext apc = (ArrayPredictionContext) tail;
					int maxChild = 0;
					int[] rss = apc.returnStates;
					PredictionContext[] parents = apc.parents;
					for (int i = 0; i < rss.length; i++) {
						if (rss[i] == PredictionContext.EMPTY_FULL_STATE_KEY) {
							continue;
						}
						int cd = 1 + computeNodeDepth(parents[i]);
						if (cd > maxChild) {
							maxChild = cd;
						}
					}
					tailDepth = maxChild;
					depthTable.put(tail, tailDepth);
				}
			}
			int total = prefix + tailDepth;
			depthTable.put(ctx, total);
			return total;
		}

		private int computeMaxFreshHits(@NotNull PredictionContext ctx, int returnState, int maxSrc) {
			if (ctx.isEmpty()) {
				return 0;
			}
			int d = computeNodeDepth(ctx);
			if (d <= maxSrc) {
				return 0;
			}
			int cached = hitsTable.get(ctx);
			if (cached != StampedContextTable.NOT_FOUND) {
				return cached;
			}
			int hits = 0;
			PredictionContext cur = ctx;
			int curDepth = d;
			while (cur instanceof SingletonPredictionContext && curDepth > maxSrc) {
				int curCached = hitsTable.get(cur);
				if (curCached != StampedContextTable.NOT_FOUND) {
					int res = hits + curCached;
					hitsTable.put(ctx, res);
					return res;
				}
				SingletonPredictionContext spc = (SingletonPredictionContext) cur;
				if (spc.returnState == returnState && ++hits >= 2) {
					hitsTable.put(ctx, 2);
					return 2;
				}
				cur = spc.parent;
				curDepth--;
			}
			int tailHits = (cur instanceof ArrayPredictionContext && curDepth > maxSrc)
				? computeArrayFreshHits((ArrayPredictionContext) cur, returnState, maxSrc)
				: 0;
			int total = hits + tailHits;
			if (total > 2) {
				total = 2;
			}
			hitsTable.put(ctx, total);
			return total;
		}

		private int computeArrayFreshHits(@NotNull ArrayPredictionContext apc, int returnState, int maxSrc) {
			int arrCached = hitsTable.get(apc);
			if (arrCached != StampedContextTable.NOT_FOUND) {
				return arrCached;
			}
			int[] rss = apc.returnStates;
			PredictionContext[] parents = apc.parents;
			int best = 0;
			for (int i = 0; i < rss.length; i++) {
				if (rss[i] == PredictionContext.EMPTY_FULL_STATE_KEY) {
					continue;
				}
				PredictionContext parent = parents[i];
				int branchDepth = 1 + computeNodeDepth(parent);
				if (branchDepth <= maxSrc) {
					continue;
				}
				int h = (rss[i] == returnState ? 1 : 0)
					+ computeMaxFreshHits(parent, returnState, maxSrc);
				if (h > best) {
					best = h;
					if (best >= 2) {
						best = 2;
						break;
					}
				}
			}
			hitsTable.put(apc, best);
			return best;
		}
	}
}

