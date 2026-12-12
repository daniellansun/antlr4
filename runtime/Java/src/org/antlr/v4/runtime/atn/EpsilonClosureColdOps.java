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

import java.util.BitSet;

/**
 * Outlined cold-path helper operations for {@link EpsilonClosure}, keeping the
 * hot closure engine compact ({@code < 1,000} lines) while preserving exact
 * CoStar active-spine termination, CoStar++ depth-0 precedence pruning,
 * rare transition handling, and virtual {@link ParserATNSimulator} subclass
 * override dispatch.
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.</p>
 */
final class EpsilonClosureColdOps {
	private EpsilonClosureColdOps() {
	}

	/**
	 * Outlined spine-restore helper called only when popping a rule pushed
	 * during recursive closure.
	 */
	static void popSpineAndWalk(@NotNull EpsilonClosure ec,
								int poppedRule,
								@NotNull ATNState nextState,
								@NotNull PredictionContext nextCtx,
								@NotNull ATNConfig template,
								int depth,
								int epsHops,
								boolean collectPredicates)
	{
		final long savedLo = ec.curSpineLo;
		final long savedHi = ec.curSpineHi;
		final int savedEps = ec.curEpsDepth;
		boolean clearedOverflow = false;
		if (poppedRule < 64) {
			ec.curSpineLo = savedLo & ~(1L << poppedRule);
		}
		else if (poppedRule < 128) {
			ec.curSpineHi = savedHi & ~(1L << (poppedRule - 64));
		}
		else if (ec.curSpineOverflow != null && ec.curSpineOverflow.get(poppedRule)) {
			ec.curSpineOverflow.clear(poppedRule);
			clearedOverflow = true;
		}
		ec.curEpsDepth = epsHops;
		ec.walk(nextState, nextCtx, template, depth, collectPredicates);
		ec.curSpineLo = savedLo;
		ec.curSpineHi = savedHi;
		if (clearedOverflow) {
			ec.curSpineOverflow.set(poppedRule);
		}
		ec.curEpsDepth = savedEps;
	}

	/**
	 * Outlined slow path for {@link EpsilonClosure#applyNoPredSummary} when
	 * optimized tail calls or deep BFS cycle checks apply.
	 */
	static void applyNoPredRulesSlow(@NotNull EpsilonClosure ec,
									 @NotNull ATNStaticSummary.NoPredEpsilonSummary pec,
									 @NotNull PredictionContext ctx,
									 @NotNull ATNConfig template)
	{
		final RuleTransition[] rules = pec.ruleTransitions;
		final ParserATNSimulator sim = ec.simulator;
		final boolean optimizeTailCalls = sim.optimize_tail_calls;
		final boolean tailCallPreservesSll = sim.tail_call_preserves_sll;
		final PredictionContextCache contextCache = ec.curContextCache;
		final ATNConfigSet next = ec.curIntermediate;
		final boolean checkCycle = ec.curBfsWave > EpsilonClosure.BFS_CYCLE_GUARD_WAVE;
		for (int k = 0, m = rules.length; k < m; k++) {
			RuleTransition rt = rules[k];
			boolean tailCall = optimizeTailCalls && rt.optimizedTailCall
				&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(ctx));
			if (!tailCall && checkCycle && isFreshBfsCycle(ec, ctx, rt.followState.stateNumber)) {
				continue;
			}
			PredictionContext newCtx = tailCall
				? ctx
				: contextCache.getChild(ctx, rt.followState.stateNumber);
			next.addTransformed(rt.target, template, newCtx, contextCache);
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

	/**
	 * Full direct {@link RuleTransition} handler for recursive closure, tail
	 * calls, and deep BFS cycle-guarded waves.
	 */
	static void walkRuleTransitionSlow(@NotNull EpsilonClosure ec,
									   @NotNull RuleTransition ruleTransition,
									   @NotNull PredictionContext predictionContext,
									   @NotNull ATNConfig template,
									   int depth,
									   int epsHops,
									   boolean collectPredicates)
	{
		final ParserATNSimulator sim = ec.simulator;
		final boolean optimizeTailCalls = sim.optimize_tail_calls;
		final boolean tailCallPreservesSll = sim.tail_call_preserves_sll;
		final boolean tailCall = optimizeTailCalls
			&& ruleTransition.optimizedTailCall
			&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));

		if (!collectPredicates && ec.curIntermediate != null) {
			if (!tailCall && ec.curBfsWave > EpsilonClosure.BFS_CYCLE_GUARD_WAVE
				&& isFreshBfsCycle(ec, predictionContext, ruleTransition.followState.stateNumber)) {
				return;
			}
			PredictionContext newContext = tailCall
				? predictionContext
				: ec.curContextCache.getChild(predictionContext, ruleTransition.followState.stateNumber);
			ec.curIntermediate.addTransformed(ruleTransition.target, template, newContext, ec.curContextCache);
			return;
		}

		// CoStar fuel-free active-spine cycle guard for recursive rule pushes:
		// tracks only rules pushed during THIS epsilon closure (never frames from initialContext).
		final int calleeRule = ruleTransition.target.ruleIndex;
		if (!tailCall && ec.isSpineRuleActive(calleeRule)) {
			return;
		}

		final PredictionContext newContext = tailCall
			? predictionContext
			: ec.curContextCache.getChild(predictionContext, ruleTransition.followState.stateNumber);

		int newDepth = depth;
		ATNConfig nextTemplate = template;
		if (tailCall) {
			int nextEps = epsHops + 1;
			if (newDepth == 0) {
				newDepth--;
				if (!tailCallPreservesSll && PredictionContext.isEmptyLocal(predictionContext)) {
					ATNConfig c = template.transformParser(ruleTransition.target, newContext);
					c.setOuterContextDepth(c.getOuterContextDepth() + 1);
					nextTemplate = c;
				}
			}
			if (nextEps >= EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD
				&& !ec.addIntraRuleVisited(ruleTransition.target, newContext, nextTemplate, newDepth, collectPredicates)) {
				return;
			}
			ec.curEpsDepth = nextEps;
			ec.walk(ruleTransition.target, newContext, nextTemplate, newDepth, collectPredicates);
			ec.curEpsDepth = epsHops;
			return;
		}

		final int nextDepth;
		final int nextEps;
		if (depth < 0) {
			nextEps = epsHops + 1;
			if (nextEps >= EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD
				&& !ec.addIntraRuleVisited(ruleTransition.target, newContext, template, depth, collectPredicates)) {
				return;
			}
			nextDepth = depth;
		}
		else {
			nextEps = 0;
			nextDepth = depth + 1;
		}

		final long savedLo = ec.curSpineLo;
		final long savedHi = ec.curSpineHi;
		boolean addedOverflow = false;
		if (calleeRule >= 0) {
			if (calleeRule < 64) {
				ec.curSpineLo = savedLo | (1L << calleeRule);
			}
			else if (calleeRule < 128) {
				ec.curSpineHi = savedHi | (1L << (calleeRule - 64));
			}
			else {
				if (ec.curSpineOverflow == null) {
					ec.curSpineOverflow = new BitSet(calleeRule + 16);
				}
				if (!ec.curSpineOverflow.get(calleeRule)) {
					ec.curSpineOverflow.set(calleeRule);
					addedOverflow = true;
				}
			}
		}
		ec.curEpsDepth = nextEps;
		ec.walk(ruleTransition.target, newContext, template, nextDepth, collectPredicates);
		ec.curSpineLo = savedLo;
		ec.curSpineHi = savedHi;
		if (addedOverflow) {
			ec.curSpineOverflow.clear(calleeRule);
		}
		ec.curEpsDepth = epsHops;
	}

	/**
	 * Exact CoStar fresh-frame cycle guard for deep BFS closures: lazily bounds
	 * the maximum {@link PredictionContext} depth present in {@code curSourceConfigs}
	 * at wave 0 and inspects <em>exclusively</em> singleton frames strictly deeper
	 * than that bound (guaranteed pushed during this epsilon closure, never from
	 * an outer caller's {@code initialContext}).
	 */
	static boolean isFreshBfsCycle(@NotNull EpsilonClosure ec,
								   @NotNull PredictionContext ctx,
								   int returnState)
	{
		int maxSrc = ec.curMaxSourceCtxDepth;
		if (maxSrc < 0) {
			maxSrc = computeMaxSourceContextDepth(ec.curSourceConfigs);
			ec.curMaxSourceCtxDepth = maxSrc;
		}
		int prefixLen = 0;
		PredictionContext tail = ctx;
		while (tail instanceof SingletonPredictionContext && prefixLen < EpsilonClosure.MAX_BFS_SPINE_SCAN) {
			tail = ((SingletonPredictionContext) tail).parent;
			prefixLen++;
		}
		if (prefixLen == 0) {
			return false;
		}
		int totalDepth = prefixLen + maxContextDepth(tail, 0);
		int fresh = totalDepth - maxSrc;
		if (fresh <= 0) {
			return false;
		}
		int limit = Math.min(fresh, prefixLen);
		PredictionContext cur = ctx;
		for (int i = 0; i < limit; i++) {
			SingletonPredictionContext spc = (SingletonPredictionContext) cur;
			if (spc.returnState == returnState) {
				return true;
			}
			cur = spc.parent;
		}
		return false;
	}

	private static int computeMaxSourceContextDepth(@Nullable ATNConfigSet source) {
		if (source == null) {
			return 0;
		}
		int max = 0;
		ATNConfig[] arr = source.elementsArray();
		for (int i = 0, n = source.size(); i < n; i++) {
			int d = maxContextDepth(arr[i].getContext(), 0);
			if (d > max) {
				max = d;
			}
		}
		return max;
	}

	private static int maxContextDepth(@Nullable PredictionContext ctx, int guard) {
		int depth = 0;
		PredictionContext cur = ctx;
		while (cur != null && !cur.isEmpty()) {
			if (cur instanceof SingletonPredictionContext) {
				depth++;
				cur = ((SingletonPredictionContext) cur).parent;
				if (depth + guard >= 4096) {
					return depth;
				}
			}
			else if (cur instanceof ArrayPredictionContext) {
				ArrayPredictionContext apc = (ArrayPredictionContext) cur;
				int maxChild = 0;
				PredictionContext[] parents = apc.parents;
				if (depth + guard < 4096) {
					for (int i = 0; i < parents.length; i++) {
						int cd = maxContextDepth(parents[i], depth + guard + 1);
						if (cd > maxChild) {
							maxChild = cd;
						}
					}
				}
				return depth + 1 + maxChild;
			}
			else {
				break;
			}
		}
		return depth;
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
			assert depth > Integer.MIN_VALUE;
			ec.walk(t.target, predictionContext, c, depth - 1, collectPredicates);
		}
		else if (transitionType == Transition.RULE) {
			RuleTransition ruleTransition = (RuleTransition) t;
			final ParserATNSimulator sim = ec.simulator;
			boolean tailCall = sim.optimize_tail_calls
				&& ruleTransition.optimizedTailCall
				&& (!sim.tail_call_preserves_sll || !PredictionContext.isEmptyLocal(predictionContext));
			PredictionContext newContext = tailCall
				? predictionContext
				: ec.curContextCache.getChild(predictionContext, ruleTransition.followState.stateNumber);
			if (!collectPredicates && ec.curIntermediate != null) {
				ec.curIntermediate.addTransformed(ruleTransition.target, template, newContext, ec.curContextCache);
				return;
			}
			if (ec.inClose && ec.isUsingRetainedBusy()
				&& newContext == PredictionContext.EMPTY_LOCAL
				&& template.getSemanticContext() == SemanticContext.NONE) {
				long key = ClosureVisitedSet.packKey(
					ruleTransition.target.stateNumber, template.getAlt(), templateSuppressed ? 1 : 0, ClosureVisitedSet.KIND_RULE_STOP_TARGET);
				if (!ec.visited.addFast(key)) {
					return;
				}
				ATNConfig stepped = EpsilonClosure.createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
				assert depth > Integer.MIN_VALUE;
				ec.walk(ruleTransition.target, newContext, stepped, depth - 1, collectPredicates);
				return;
			}
			ATNConfig c = EpsilonClosure.createSteppedRuleStopTemplate(ruleTransition.target, newContext, template, false);
			if (!ec.addClosureBusy(c)) {
				return;
			}
			assert depth > Integer.MIN_VALUE;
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
			ATNState returnState = atn.getCachedState(predictionContext.getReturnState(i));
			assert depth > Integer.MIN_VALUE;
			if (direct) {
				ec.walk(returnState, newContext, template, depth - 1, collectPredicates);
			}
			else {
				ATNConfig c = template.transform(returnState, newContext, false);
				sim.closure(c, ec.curConfigs, ec.curIntermediate, ec.curBusy, collectPredicates,
					ec.curHasMoreContexts, ec.curContextCache, depth - 1, ec.curTreatEofAsEpsilon);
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
			assert newDepth > Integer.MIN_VALUE;
			newDepth--;
			nextTemplate = c;
		}
		else if (!t.epsilon) {
			ATNConfig c = nextTemplate == template
				? template.transformParser(t.target, predictionContext)
				: nextTemplate;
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
					ec.curIntermediate.add(c, ec.curContextCache);
					continue;
				}

				int newDepth = depth;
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
					assert newDepth > Integer.MIN_VALUE;
					newDepth--;
				}
				else if (transitionType == Transition.RULE) {
					RuleTransition ruleTransition = (RuleTransition) t;
					if (optimizeTailCalls && ruleTransition.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext))) {
						assert c.getContext() == predictionContext;
						if (newDepth == 0) {
							newDepth--;
							if (!tailCallPreservesSll && PredictionContext.isEmptyLocal(predictionContext)) {
								c.setOuterContextDepth(c.getOuterContextDepth() + 1);
							}
						}
					}
					else if (newDepth >= 0) {
						newDepth++;
					}
				}
				else if (!t.epsilon && !ec.curBusy.add(c)) {
					continue;
				}

				sim.closure(c, ec.curConfigs, ec.curIntermediate, ec.curBusy, continueCollecting,
					ec.curHasMoreContexts, ec.curContextCache, newDepth, treatEof);
			}
		}
	}
}
