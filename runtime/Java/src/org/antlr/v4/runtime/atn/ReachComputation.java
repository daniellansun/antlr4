/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;

/**
 * Package-private reach / target-state engine for adaptive LL(*) prediction.
 *
 * <p>
 * Owns the retained reach and intermediate {@link ATNConfigSet}s plus the
 * {@link ReachConfigSource} view used by a single
 * {@link ParserATNSimulator#computeTargetState} invocation. Extracted so
 * {@link ParserATNSimulator} stays focused on adaptivePredict / DFA
 * orchestration while allocation and release policy for edge computation live
 * in one place.</p>
 *
 * <p>
 * <strong>Ownership:</strong> one instance per {@link ParserATNSimulator}. A
 * simulator is used by one parser thread at a time during prediction, so
 * retained scratch is not shared across threads. Each
 * {@link #computeTargetState} binds scratch inside {@code try}/{@code finally}
 * and always {@link RetainedConfigSet#release() release}s after the edge is
 * cloned into the DFA.</p>
 *
 * <p>Not part of any {@code public} or {@code protected} API.</p>
 */
final class ReachComputation {

	@NotNull
	private final ParserATNSimulator simulator;

	/**
	 * Retained reach / intermediate sets.
	 * {@link RetainedConfigSet#obtain(int)} always returns empty;
	 * {@link RetainedConfigSet#release()} runs in {@code finally} after each edge.
	 */
	private final RetainedConfigSet retainedReach = new RetainedConfigSet(false);
	private final RetainedConfigSet retainedIntermediate = new RetainedConfigSet(false);

	/**
	 * Retained config view. {@link ReachConfigSource#reset} binds the source
	 * set; {@link ReachConfigSource#release()} runs in {@code finally} so the
	 * full-context rewrite list keeps capacity across predictions.
	 */
	private final ReachConfigSource retainedReachConfigs = new ReachConfigSource();

	/** Retained scratch buffers for full-context stop states and return-state sequences; cleared in {@code finally}. */
	private final ArrayList<ATNConfig> retainedSkippedStopStates = new ArrayList<>(4);
	private final IntegerList retainedContextElements = new IntegerList(4);

	ReachComputation(@NotNull ParserATNSimulator simulator) {
		this.simulator = simulator;
	}

	/**
	 * Retained config source after construction. Same-package tests may
	 * observe rewrite-list identity across full-context edges.
	 */
	@NotNull
	ReachConfigSource retainedReachConfigs() {
		return retainedReachConfigs;
	}

	/**
	 * Compute a target state for an edge in the DFA, returning the target state
	 * and updated remaining global context.
	 */
	@NotNull
	Tuple2<DFAState, ParserRuleContext> computeTargetState(
			@NotNull DFA dfa,
			@NotNull DFAState s,
			ParserRuleContext remainingGlobalContext,
			int t,
			boolean useContext,
			PredictionContextCache contextCache)
	{
		final int sourceConfigCount = s.configs.size();
		final ReachConfigSource configs = retainedReachConfigs;
		IntegerList contextElements = null;

		ATNConfigSet reach = null;
		ATNConfigSet intermediate = null;
		final boolean directClosure = simulator.isBaseSimulator;
		try {
			configs.reset(s.configs);
			reach = retainedReach.obtain(sourceConfigCount);
			intermediate = retainedIntermediate.obtain(sourceConfigCount);
			final ArrayList<ATNConfig> skippedStopStates = retainedSkippedStopStates;
			boolean stepIntoGlobal;
			do {
				boolean hasMoreContext = !useContext || remainingGlobalContext != null;
				if (!hasMoreContext) {
					reach.setOutermostConfigSet(true);
				}

				intermediate.clear();
				if (!skippedStopStates.isEmpty()) {
					skippedStopStates.clear();
				}

				final int configCount = configs.size();
				final int maxTokenType = simulator.atn.maxTokenType;
				for (int ci = 0; ci < configCount; ci++) {
					ATNConfig c = configs.get(ci);

					ATNState cState = c.getState();
					if (cState.stateType == ATNState.RULE_STOP) {
						assert c.getContext().isEmpty();
						if (useContext && !c.getReachesIntoOuterContext() || t == IntStream.EOF) {
							skippedStopStates.add(c);
						}

						continue;
					}

					if (directClosure) {
						Transition single = cState.singleNonEpsilonTransition;
						if (single != null) {
							ATNState target = matchDirectTransition(single, t, maxTokenType);
							if (target != null) {
								intermediate.addTransformed(target, c, contextCache);
							}
							continue;
						}
						if (cState.noNonEpsilonOptimizedTransitions) {
							continue;
						}
					}

					Transition[] frozen = cState.frozenOptimizedTransitions();
					int n = frozen != null ? frozen.length : cState.getNumberOfOptimizedTransitions();
					for (int ti = 0; ti < n; ti++) {               // for each optimized transition
						Transition trans = frozen != null ? frozen[ti] : cState.getOptimizedTransition(ti);
						ATNState target;
						if (directClosure) {
							if (trans.epsilon) {
								continue;
							}
							target = matchDirectTransition(trans, t, maxTokenType);
						}
						else {
							target = simulator.getReachableTarget(c, trans, t);
						}
						if (target != null) {
							if (directClosure) {
								intermediate.addTransformed(target, c, contextCache);
							}
							else {
								intermediate.add(c.transform(target, false), contextCache);
							}
						}
					}
				}

				/* This block optimizes the reach operation for intermediate sets which
				 * trivially indicate a termination state for the overall
				 * adaptivePredict operation.
				 *
				 * The conditions assume that intermediate
				 * contains all configurations relevant to the reach set, but this
				 * condition is not true when one or more configurations have been
				 * withheld in skippedStopStates, or when the current symbol is EOF.
				 */
				if (simulator.optimize_unique_closure && skippedStopStates.isEmpty() && t != Token.EOF) {
					if (intermediate.getUniqueAlt() != ATN.INVALID_ALT_NUMBER) {
						intermediate.setOutermostConfigSet(reach.isOutermostConfigSet());
						return Tuple.create(finishTargetEdge(dfa, s, t, contextElements, intermediate, contextCache, useContext), remainingGlobalContext);
					}
				}

				/* If the reach set could not be trivially determined, perform a closure
				 * operation on the intermediate set to compute its initial value.
				 */
				final boolean collectPredicates = false;
				boolean treatEofAsEpsilon = t == Token.EOF;
				simulator.closure(intermediate, reach, collectPredicates, hasMoreContext, contextCache, treatEofAsEpsilon);
				stepIntoGlobal = reach.getDipsIntoOuterContext();

				if (t == IntStream.EOF) {
					/* After consuming EOF no additional input is possible, so we are
					 * only interested in configurations which reached the end of the
					 * decision rule (local context) or end of the start rule (full
					 * context). Update reach to contain only these configurations. This
					 * handles both explicit EOF transitions in the grammar and implicit
					 * EOF transitions following the end of the decision or start rule.
					 *
					 * This is handled before the configurations in skippedStopStates,
					 * because any configurations potentially added from that list are
					 * already guaranteed to meet this condition whether or not it's
					 * required.
					 */
					reach = simulator.removeAllConfigsNotInRuleStopState(reach, contextCache);
				}

				/* If skippedStopStates is not empty, then it contains at least one
				 * configuration. For full-context reach operations, these
				 * configurations reached the end of the start rule, in which case we
				 * only add them back to reach if no configuration during the current
				 * closure operation reached such a state. This ensures adaptivePredict
				 * chooses an alternative matching the longest overall sequence when
				 * multiple alternatives are viable.
				 */
				if (!skippedStopStates.isEmpty() && (!useContext || !PredictionMode.hasConfigInRuleStopState(reach))) {
					for (int i = 0, n = skippedStopStates.size(); i < n; i++) {
						reach.add(skippedStopStates.get(i), contextCache);
					}
				}

				if (useContext && stepIntoGlobal) {
					reach.clear();

					remainingGlobalContext = simulator.skipTailCalls(remainingGlobalContext);
					int nextContextElement = simulator.getReturnState(remainingGlobalContext);
					if (contextElements == null) {
						contextElements = retainedContextElements;
						contextElements.clear();
					}

					if (remainingGlobalContext.isEmpty()) {
						remainingGlobalContext = null;
					} else {
						remainingGlobalContext = remainingGlobalContext.getParent();
					}

					contextElements.add(nextContextElement);
					if (nextContextElement != PredictionContext.EMPTY_FULL_STATE_KEY) {
						configs.appendContext(nextContextElement, contextCache);
					}
				}
			} while (useContext && stepIntoGlobal);

			return Tuple.create(finishTargetEdge(dfa, s, t, contextElements, reach, contextCache, useContext), remainingGlobalContext);
		}
		finally {
			if (!retainedSkippedStopStates.isEmpty()) {
				retainedSkippedStopStates.clear();
			}
			if (!retainedContextElements.isEmpty()) {
				retainedContextElements.clear();
			}
			retainedReachConfigs.release();
			retainedReach.release();
			retainedIntermediate.release();
		}
	}

	@Nullable
	private static ATNState matchDirectTransition(@NotNull Transition trans, int t, int maxTokenType) {
		switch (trans.serializationType) {
		case Transition.ATOM:
			return ((AtomTransition) trans).label == t ? trans.target : null;
		case Transition.SET:
			return ((SetTransition) trans).set.contains(t) ? trans.target : null;
		case Transition.NOT_SET:
			return (t >= 0 && t <= maxTokenType && !((SetTransition) trans).set.contains(t)) ? trans.target : null;
		case Transition.RANGE: {
			RangeTransition rt = (RangeTransition) trans;
			return (t >= rt.from && t <= rt.to) ? trans.target : null;
		}
		case Transition.WILDCARD:
			return (t >= 0 && t <= maxTokenType) ? trans.target : null;
		default:
			return trans.matches(t, 0, maxTokenType) ? trans.target : null;
		}
	}

	/**
	 * Install a DFA edge for the computed config set, or {@link ATNSimulator#ERROR} if empty.
	 * Skips synchronization and edge-map allocation on transient full-context states
	 * ({@code stateNumber < 0} when {@code !enable_global_context_dfa}) that are never
	 * stored in the DFA.
	 */
	@NotNull
	private DFAState finishTargetEdge(
			@NotNull DFA dfa,
			@NotNull DFAState s,
			int t,
			@Nullable IntegerList contextElements,
			@NotNull ATNConfigSet edgeConfigs,
			PredictionContextCache contextCache,
			boolean useContext)
	{
		final boolean transientFullContext = useContext
			&& !simulator.enable_global_context_dfa
			&& simulator.isBaseSimulator
			&& s.stateNumber < 0
			&& contextElements == null;
		if (edgeConfigs.isEmpty()) {
			if (!transientFullContext) {
				simulator.addDFAEdge(s, t, ATNSimulator.ERROR);
			}
			return ATNSimulator.ERROR;
		}

		if (transientFullContext) {
			return simulator.addDFAState(dfa, edgeConfigs, contextCache);
		}
		return simulator.addDFAEdge(dfa, s, t, contextElements, edgeConfigs, contextCache);
	}
}
