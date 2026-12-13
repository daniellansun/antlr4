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
			assert depth > Integer.MIN_VALUE;
			ec.walk(t.target, predictionContext, c, depth - 1, collectPredicates);
		}
		else if (transitionType == Transition.RULE) {
			RuleTransition ruleTransition = (RuleTransition) t;
			final ParserATNSimulator sim = ec.simulator;
			boolean tailCall = sim.optimize_tail_calls
				&& ruleTransition.optimizedTailCall
				&& (!sim.tail_call_preserves_sll || !PredictionContext.isEmptyLocal(predictionContext));
			int returnState = ruleTransition.followState.stateNumber;
			if (!collectPredicates && ec.curIntermediate != null) {
				if (!tailCall && ec.curBfsWave >= 2 && ec.isFreshBfsReturnCycle(predictionContext, returnState)) {
					return;
				}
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
			int rs = predictionContext.getReturnState(i);
			ATNState returnState = atn.getCachedState(rs);
			assert depth > Integer.MIN_VALUE;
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
					assert newDepth > Integer.MIN_VALUE;
					newDepth--;
				}
				else if (transitionType == Transition.RULE) {
					RuleTransition ruleTransition = (RuleTransition) t;
					boolean tailCall = optimizeTailCalls && ruleTransition.optimizedTailCall
						&& (!tailCallPreservesSll || !PredictionContext.isEmptyLocal(predictionContext));
					if (tailCall) {
						assert c.getContext() == predictionContext;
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
}

