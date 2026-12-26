/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;
import java.util.BitSet;

/**
 * Unified reach / target-state engine for adaptive LL(*) prediction.
 *
 * <p>Owns the retained reach and intermediate {@link ATNConfigSet}s, the
 * ping-pong {@link ATNConfigSet} buffers for transient full-context LL
 * execution, and the {@link ReachConfigSource} view used by both DFA edge
 * creation ({@link #computeTargetState}) and transient full-context LL stepping
 * ({@link #stepTransientFullContext}) through one shared {@link #matchAndClose}
 * core so transition matching, unique-closure shortcuts, EOF rule-stop
 * filtering, and skipped stop-state re-insertion can never diverge.</p>
 *
 * <p><strong>Rebindable pooled ownership:</strong> {@link #rebind}/{@link #unbind}
 * allow {@link ParserATNSimulator}'s per-thread scratch pool to reuse one warm
 * instance across files without retaining any reference to {@link ParserATNSimulator}
 * or {@link ATN} after the prediction finishes.</p>
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.</p>
 */
final class ReachComputation {

	static final int MAX_RETAINED_SMALL_LIST = 64;

	@Nullable
	private ParserATNSimulator simulator;

	private final RetainedConfigSet retainedReach = new RetainedConfigSet(false);
	private final RetainedConfigSet retainedIntermediate = new RetainedConfigSet(false);
	private final ReachConfigSource retainedReachConfigs = new ReachConfigSource();
	private ArrayList<ATNConfig> retainedSkippedStopStates = new ArrayList<>(4);
	private boolean skippedStopStatesOversized;
	private final IntegerList retainedContextElements = new IntegerList(4);
	@Nullable private ATNConfigSet llBufA;
	@Nullable private ATNConfigSet llBufB;
	@Nullable private ATNConfigSet llBufInter;
	private boolean llBuffersInUse;
	private boolean llBuffersDirty;

	ReachComputation(@Nullable ParserATNSimulator simulator) {
		this.simulator = simulator;
	}

	/** Binds this pooled engine to {@code sim} for a single cold prediction session. */
	void rebind(@NotNull ParserATNSimulator sim) {
		this.simulator = sim;
	}

	/** Clears {@link #retainedSkippedStopStates} and latches {@link #skippedStopStatesOversized} if oversized. */
	private void clearSkippedStopStates() {
		ArrayList<ATNConfig> skipped = this.retainedSkippedStopStates;
		if (!skipped.isEmpty()) {
			if (skipped.size() > MAX_RETAINED_SMALL_LIST) {
				skippedStopStatesOversized = true;
			}
			skipped.clear();
		}
	}

	/** Drops the {@link ParserATNSimulator} reference and trims oversized pooled transient buffers on pool return. */
	void unbind() {
		this.simulator = null;
		if (skippedStopStatesOversized || retainedSkippedStopStates.size() > MAX_RETAINED_SMALL_LIST) {
			retainedSkippedStopStates = new ArrayList<>(4);
			skippedStopStatesOversized = false;
		}
		else if (!retainedSkippedStopStates.isEmpty()) {
			retainedSkippedStopStates.clear();
		}
		retainedContextElements.clear();
		retainedContextElements.trim(MAX_RETAINED_SMALL_LIST);
		retainedReachConfigs.trim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
		retainedReach.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
		retainedIntermediate.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
		if (llBuffersDirty) {
			llBuffersDirty = false;
			llBuffersInUse = false;
			llBufA = trimLlBuf(llBufA);
			llBufB = trimLlBuf(llBufB);
			llBufInter = trimLlBuf(llBufInter);
		}
	}

	@Nullable
	private static ATNConfigSet trimLlBuf(@Nullable ATNConfigSet buf) {
		return (buf != null && buf.isOversized(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY)) ? null : buf;
	}

	@NotNull
	ReachConfigSource retainedReachConfigs() {
		return retainedReachConfigs;
	}

	/**
	 * Computes a target state for an edge in the DFA, returning the target state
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
		final ParserATNSimulator sim = this.simulator;
		if (!useContext && s.stateNumber >= 0
			&& s.configs.size() >= ColdDfaSupport.MIN_SF_PARSER_EDGE_CONFIGS
			&& ColdDfaSupport.canSingleFlightSll(sim)) {
			return computeTargetStateSingleFlight(sim, dfa, s, remainingGlobalContext, t, contextCache);
		}
		return computeTargetStateCore(sim, dfa, s, remainingGlobalContext, t, useContext, contextCache);
	}

	@NotNull
	private Tuple2<DFAState, ParserRuleContext> computeTargetStateSingleFlight(
			@NotNull ParserATNSimulator sim,
			@NotNull DFA dfa,
			@NotNull DFAState s,
			ParserRuleContext remainingGlobalContext,
			int t,
			PredictionContextCache contextCache)
	{
		final int sfEpoch = dfa.getClearEpoch();
		final ColdEdgeSingleFlight sf = sim.atn.getOptRegistry().getOrCreateSingleFlight();
		final Object sfTok = sf.enterOrJoin(dfa, s, t, sfEpoch);
		if (sfTok instanceof DFAState) {
			return Tuple.create((DFAState) sfTok, remainingGlobalContext);
		}
		final ColdEdgeSingleFlight.InFlight sfFlight = (ColdEdgeSingleFlight.InFlight) sfTok;
		DFAState sfResult = null;
		try {
			if (sfFlight != null) {
				DFAState raced = s.getTarget(t);
				if (raced != null) {
					sfResult = raced;
					return Tuple.create(raced, remainingGlobalContext);
				}
			}
			Tuple2<DFAState, ParserRuleContext> res =
				computeTargetStateCore(sim, dfa, s, remainingGlobalContext, t, false, contextCache);
			sfResult = res.getItem1();
			return res;
		}
		finally {
			if (sfFlight != null) {
				ColdDfaSupport.completeIfEpoch(sf, sfFlight, dfa, sfEpoch, sfResult);
			}
		}
	}

	@NotNull
	private Tuple2<DFAState, ParserRuleContext> computeTargetStateCore(
			@NotNull ParserATNSimulator sim,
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

		final boolean directClosure = sim.isBaseSimulator;
		final EpsilonClosure ec = directClosure ? sim.epsilonClosure() : null;
		try {
			configs.reset(s.configs);
			ATNConfigSet reach = retainedReach.obtain(sourceConfigCount);
			ATNConfigSet intermediate = retainedIntermediate.obtain(sourceConfigCount);
			boolean stepIntoGlobal;
			do {
				boolean hasMoreContext = !useContext || remainingGlobalContext != null;
				if (!hasMoreContext) {
					reach.setOutermostConfigSet(true);
				}

				ATNConfig[] arr = configs.directArray();
				ATNConfigSet result = matchAndClose(
					arr, configs, configs.size(), t, useContext, hasMoreContext, directClosure,
					intermediate, reach, contextCache, ec);
				if (result == intermediate) {
					return Tuple.create(finishTargetEdge(dfa, s, t, contextElements, intermediate, contextCache, useContext), remainingGlobalContext);
				}
				reach = result;
				stepIntoGlobal = reach.getDipsIntoOuterContext();

				if (useContext && stepIntoGlobal) {
					reach.clear();

					remainingGlobalContext = sim.skipTailCalls(remainingGlobalContext);
					int nextContextElement = sim.getReturnState(remainingGlobalContext);
					if (contextElements == null) {
						contextElements = retainedContextElements;
						contextElements.clear();
					}

					if (remainingGlobalContext.isEmpty()) {
						remainingGlobalContext = null;
					}
					else {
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
			clearSkippedStopStates();
			if (!retainedContextElements.isEmpty()) {
				retainedContextElements.clear();
			}
			retainedReachConfigs.release();
			retainedReach.release();
			retainedIntermediate.release();
		}
	}

	/**
	 * Single-token reach + epsilon-closure step for transient full-context LL
	 * prediction ({@code useContext && !enable_global_context_dfa && isBaseSimulator}).
	 */
	@Nullable
	ATNConfigSet stepTransientFullContext(
			@NotNull ATNConfigSet source,
			@NotNull ATNConfigSet dest,
			@NotNull ATNConfigSet intermediate,
			int t,
			@NotNull PredictionContextCache contextCache,
			@NotNull EpsilonClosure ec)
	{
		dest.clear();
		dest.setOutermostConfigSet(true);
		ATNConfigSet result = matchAndClose(
			source.elementsArray(), null, source.size(), t, true, false, true,
			intermediate, dest, contextCache, ec);
		return result.isEmpty() ? null : result;
	}

	/**
	 * Shared transition-matching, unique-closure shortcut, epsilon-closure, EOF
	 * rule-stop filtering, and skipped stop-state re-insertion core used by both
	 * {@link #computeTargetState} and {@link #stepTransientFullContext}.
	 * Kept under HotSpot's 325-byte {@code FreqInlineSize} so C2 inlines it
	 * monomorphically into both callers with full constant folding.
	 */
	@NotNull
	ATNConfigSet matchAndClose(
			@Nullable ATNConfig[] sourceArr,
			@Nullable ReachConfigSource sourceView,
			int configCount,
			int t,
			boolean useContext,
			boolean hasMoreContext,
			boolean directClosure,
			@NotNull ATNConfigSet intermediate,
			@NotNull ATNConfigSet reach,
			@NotNull PredictionContextCache contextCache,
			@Nullable EpsilonClosure ec)
	{
		final ParserATNSimulator sim = this.simulator;
		final ArrayList<ATNConfig> skippedStopStates = this.retainedSkippedStopStates;
		intermediate.clear();
		clearSkippedStopStates();

		final int maxTokenType = sim.atn.maxTokenType;
		if (directClosure && sourceArr != null) {
			matchDirectLoop(sim, sourceArr, configCount, t, maxTokenType, useContext, intermediate, skippedStopStates, contextCache);
		}
		else {
			matchSlowLoop(sim, sourceArr, sourceView, configCount, t, maxTokenType, useContext, directClosure, intermediate, skippedStopStates, contextCache);
		}

		if (sim.optimize_unique_closure && skippedStopStates.isEmpty() && t != Token.EOF
			&& intermediate.getUniqueAlt() != ATN.INVALID_ALT_NUMBER) {
			intermediate.setOutermostConfigSet(reach.isOutermostConfigSet());
			return intermediate;
		}

		final boolean treatEofAsEpsilon = t == Token.EOF;
		if (directClosure) {
			ec.close(intermediate, reach, false, hasMoreContext, contextCache, treatEofAsEpsilon);
		}
		else {
			sim.closure(intermediate, reach, false, hasMoreContext, contextCache, treatEofAsEpsilon);
		}

		if (t == IntStream.EOF || !skippedStopStates.isEmpty()) {
			if (skippedStopStates.size() > MAX_RETAINED_SMALL_LIST) {
				skippedStopStatesOversized = true;
			}
			return finishMatchPostClose(sim, reach, intermediate, skippedStopStates, t, useContext, !directClosure, contextCache);
		}
		return reach;
	}

	private static void matchDirectLoop(@NotNull ParserATNSimulator sim,
										@NotNull ATNConfig[] sourceArr,
										int configCount,
										int t,
										int maxTokenType,
										boolean useContext,
										@NotNull ATNConfigSet intermediate,
										@NotNull ArrayList<ATNConfig> skippedStopStates,
										@NotNull PredictionContextCache contextCache)
	{
		for (int ci = 0; ci < configCount; ci++) {
			ATNConfig c = sourceArr[ci];
			ATNState cState = c.getState();
			if (cState.stateType == ATNState.RULE_STOP) {
				if ((useContext && !c.getReachesIntoOuterContext()) || t == IntStream.EOF) {
					skippedStopStates.add(c);
				}
				continue;
			}
			Transition single = cState.singleNonEpsilonTransition;
			if (single != null) {
				ATNState target = single.serializationType == Transition.ATOM
					? (((AtomTransition) single).label == t ? single.target : null)
					: matchDirectTransition(single, t, maxTokenType);
				if (target != null) {
					intermediate.addTransformed(target, c, contextCache);
				}
			}
			else if (!cState.noNonEpsilonOptimizedTransitions) {
				matchMultiTransitions(sim, c, cState, t, maxTokenType, true, intermediate, contextCache);
			}
		}
	}

	private static void matchSlowLoop(@NotNull ParserATNSimulator sim,
									  @Nullable ATNConfig[] sourceArr,
									  @Nullable ReachConfigSource sourceView,
									  int configCount,
									  int t,
									  int maxTokenType,
									  boolean useContext,
									  boolean directClosure,
									  @NotNull ATNConfigSet intermediate,
									  @NotNull ArrayList<ATNConfig> skippedStopStates,
									  @NotNull PredictionContextCache contextCache)
	{
		for (int ci = 0; ci < configCount; ci++) {
			ATNConfig c = sourceArr != null ? sourceArr[ci] : sourceView.get(ci);
			ATNState cState = c.getState();
			if (cState.stateType == ATNState.RULE_STOP) {
				if ((useContext && !c.getReachesIntoOuterContext()) || t == IntStream.EOF) {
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
			matchMultiTransitions(sim, c, cState, t, maxTokenType, directClosure, intermediate, contextCache);
		}
	}

	@NotNull
	private static ATNConfigSet finishMatchPostClose(@NotNull ParserATNSimulator sim,
													 @NotNull ATNConfigSet reach,
													 @NotNull ATNConfigSet intermediate,
													 @NotNull ArrayList<ATNConfig> skippedStopStates,
													 int t,
													 boolean useContext,
													 boolean useVirtualClosure,
													 @NotNull PredictionContextCache contextCache)
	{
		ATNConfigSet result = t == IntStream.EOF
			? filterEofStopStates(sim, reach, intermediate, contextCache, useVirtualClosure)
			: reach;
		if (!skippedStopStates.isEmpty()) {
			reinsertSkippedStops(result, skippedStopStates, useContext, contextCache);
			skippedStopStates.clear();
		}
		return result;
	}

	private static void matchMultiTransitions(@NotNull ParserATNSimulator sim,
											  @NotNull ATNConfig c,
											  @NotNull ATNState cState,
											  int t,
											  int maxTokenType,
											  boolean directClosure,
											  @NotNull ATNConfigSet intermediate,
											  @NotNull PredictionContextCache contextCache)
	{
		Transition[] frozen = cState.frozenOptimizedTransitions();
		int n = frozen != null ? frozen.length : cState.getNumberOfOptimizedTransitions();
		for (int ti = 0; ti < n; ti++) {
			Transition trans = frozen != null ? frozen[ti] : cState.getOptimizedTransition(ti);
			if (directClosure) {
				if (trans.epsilon) {
					continue;
				}
				ATNState target = matchDirectTransition(trans, t, maxTokenType);
				if (target != null) {
					intermediate.addTransformed(target, c, contextCache);
				}
			}
			else {
				ATNState target = sim.getReachableTarget(c, trans, t);
				if (target != null) {
					intermediate.add(c.transform(target, false), contextCache);
				}
			}
		}
	}

	private static ATNConfigSet filterEofStopStates(@NotNull ParserATNSimulator sim,
													@NotNull ATNConfigSet reach,
													@NotNull ATNConfigSet intermediate,
													@NotNull PredictionContextCache contextCache,
													boolean useVirtualClosure)
	{
		if (useVirtualClosure) {
			return sim.removeAllConfigsNotInRuleStopState(reach, contextCache);
		}
		if (PredictionMode.allConfigsInRuleStopStates(reach)) {
			return reach;
		}
		intermediate.clear();
		// Same contract as removeAllConfigsNotInRuleStopState: the filtered set is a
		// fresh non-outermost set, so stop configs that reached into the outer
		// context remain admissible.
		intermediate.setOutermostConfigSet(false);
		ATNConfig[] rArr = reach.elementsArray();
		for (int i = 0, n = reach.size(); i < n; i++) {
			ATNConfig cfg = rArr[i];
			if (cfg.getState().stateType == ATNState.RULE_STOP) {
				intermediate.add(cfg, contextCache);
			}
		}
		return intermediate;
	}

	private static void reinsertSkippedStops(@NotNull ATNConfigSet result,
											 @NotNull ArrayList<ATNConfig> skippedStopStates,
											 boolean useContext,
											 @NotNull PredictionContextCache contextCache)
	{
		if (!useContext || !PredictionMode.hasConfigInRuleStopState(result)) {
			for (int i = 0, n = skippedStopStates.size(); i < n; i++) {
				result.add(skippedStopStates.get(i), contextCache);
			}
		}
	}

	@Nullable
	private static ATNState matchDirectTransition(@NotNull Transition trans, int t, int maxTokenType) {
		switch (trans.serializationType) {
		case Transition.ATOM:
			return ((AtomTransition) trans).label == t ? trans.target : null;
		case Transition.SET:
		case Transition.NOT_SET: {
			boolean inSet = ((SetTransition) trans).set.contains(t);
			boolean ok = trans.serializationType == Transition.SET
				? inSet
				: (t >= 0 && t <= maxTokenType && !inSet);
			return ok ? trans.target : null;
		}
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
		final ParserATNSimulator sim = this.simulator;
		final boolean transientFullContext = useContext
			&& !sim.enable_global_context_dfa
			&& sim.isBaseSimulator
			&& s.stateNumber < 0
			&& contextElements == null;
		if (edgeConfigs.isEmpty()) {
			if (!transientFullContext) {
				sim.addDFAEdge(s, t, ATNSimulator.ERROR);
			}
			return ATNSimulator.ERROR;
		}

		if (transientFullContext) {
			return sim.addDFAState(dfa, edgeConfigs, contextCache);
		}
		return sim.addDFAEdge(dfa, s, t, contextElements, edgeConfigs, contextCache);
	}

	/**
	 * Zero-allocation transient full-context LL(*) ATN interpreter for the base
	 * simulator when {@code !enable_global_context_dfa} and no full-context DFA
	 * start state exists. Operates directly on three reusable ping-pong
	 * {@link ATNConfigSet} buffers, eliminating per-token {@link DFAState},
	 * {@link ATNConfigSet#clone(boolean)}, {@link Tuple2}, and
	 * {@link SimulatorState} allocations and skipping accept-state
	 * materialization when {@link ParserATNSimulator#reportContextSensitivity}
	 * is a provable no-op.
	 */
	int execTransientFullContextLL(@NotNull DFA dfa, @NotNull TokenStream input, int startIndex,
								   @NotNull ParserRuleContext outerContext, boolean precedence) {
		final ParserATNSimulator sim = this.simulator;
		final boolean borrowed = !llBuffersInUse;
		ATNConfigSet cur;
		ATNConfigSet next;
		ATNConfigSet inter;
		if (borrowed) {
			llBuffersInUse = true;
			llBuffersDirty = true;
			cur = (llBufA != null) ? llBufA : (llBufA = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR));
			next = (llBufB != null) ? llBufB : (llBufB = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR));
			inter = (llBufInter != null) ? llBufInter : (llBufInter = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR));
		}
		else {
			cur = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
			next = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
			inter = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
		}

		final ATNConfigSet bufA = cur;
		final ATNConfigSet bufB = next;
		final ATNConfigSet bufInter = inter;
		try {
			PredictionContextCache contextCache = sim.obtainContextCache();
			PredictionContext initialContext = sim.buildFullContextInitial(outerContext, contextCache);

			final EpsilonClosure ec = sim.epsilonClosure();
			final ConflictDetector cd = sim.conflictDetector();
			cur.clear();
			cur.setOutermostConfigSet(true);
			final boolean filterPrec = precedence && sim.parser != null;
			ec.closeStartTransitions(dfa.atnStartState, initialContext, cur, false, contextCache, filterPrec, outerContext);
			if (filterPrec) {
				next.clear();
				next.setOutermostConfigSet(true);
				sim.applyPrecedenceFilterInto(cur, outerContext, contextCache, next);
				ATNConfigSet tmp = cur;
				cur = next;
				next = tmp;
			}

			final boolean computeExact = sim.reportAmbiguities || sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION;
			int startUniqueAlt = cur.getUniqueAlt();
			ConflictInfo startConflict = null;
			if (startUniqueAlt == ATN.INVALID_ALT_NUMBER && cur.size() > 1) {
				startConflict = cd.detect(cur, contextCache, computeExact);
				if (startConflict != null) {
					cur.setConflictInfo(startConflict);
				}
			}
			if (startUniqueAlt != ATN.INVALID_ALT_NUMBER
				|| (startConflict != null && (sim.predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION || startConflict.isExact()))) {
				return finishTransientFullContextAccept(sim, dfa, input, outerContext, cur, startIndex, startIndex, false);
			}

			int t = input.LA(1);
			while (true) {
				ATNConfigSet reached = stepTransientFullContext(cur, next, inter, t, contextCache, ec);
				if (reached == null) {
					return handleTransientNoViableAlt(sim, dfa, input, startIndex, outerContext, cur);
				}

				int uniqueAlt = reached.getUniqueAlt();
				ConflictInfo conflictInfo = null;
				if (uniqueAlt == ATN.INVALID_ALT_NUMBER) {
					conflictInfo = cd.detect(reached, contextCache, computeExact);
					if (conflictInfo != null) {
						reached.setConflictInfo(conflictInfo);
					}
				}

				if (uniqueAlt != ATN.INVALID_ALT_NUMBER
					|| (conflictInfo != null && (sim.predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION || conflictInfo.isExact()))) {
					return finishTransientFullContextAccept(sim, dfa, input, outerContext, reached, startIndex, input.index(), true);
				}

				// Both optimize_unique_closure and EOF filterEofStopStates only return
				// inter when the prediction already resolves above, so past the return
				// above reached == next and t != IntStream.EOF always hold.
				ATNConfigSet prev = cur;
				cur = next;
				next = prev;
				input.consume();
				t = input.LA(1);
			}
		}
		finally {
			bufA.clear();
			bufB.clear();
			bufInter.clear();
			if (borrowed) {
				llBuffersInUse = false;
			}
		}
	}

	/** Bit 0 of {@link Parser#_getErrorListenerReportMask()} ({@code reportContextSensitivity}). */
	private static final int REPORT_CONTEXT_SENSITIVITY_BIT = 1;

	static boolean needsContextSensitivityReport(@NotNull ParserATNSimulator sim) {
		if (!sim.isBaseSimulator) {
			return true;
		}
		if (ParserATNSimulator.debug || ParserATNSimulator.retry_debug) {
			return true;
		}
		Parser p = sim.parser;
		return p != null && (p._getErrorListenerReportMask() & REPORT_CONTEXT_SENSITIVITY_BIT) != 0;
	}

	private static int handleTransientNoViableAlt(@NotNull ParserATNSimulator sim, @NotNull DFA dfa,
												  @NotNull TokenStream input, int startIndex,
												  @NotNull ParserRuleContext outerContext,
												  @NotNull ATNConfigSet prevConfigs) {
		DFAState prevState = sim.createDFAState(dfa, prevConfigs.clone(true));
		return sim.handleNoViableAlt(input, startIndex, new SimulatorState(outerContext, prevState, true, null));
	}

	private static int finishTransientFullContextAccept(@NotNull ParserATNSimulator sim, @NotNull DFA dfa,
														@NotNull TokenStream input,
														@NotNull ParserRuleContext outerContext,
														@NotNull ATNConfigSet reached,
														int startIndex, int stopIndex, boolean fromStep) {
		BitSet conflictingAlts = reached.getConflictingAlts();
		int predictedAlt = conflictingAlts == null ? reached.getUniqueAlt() : ATN.INVALID_ALT_NUMBER;
		if (fromStep && predictedAlt != ATN.INVALID_ALT_NUMBER && sim.always_try_local_context
			&& needsContextSensitivityReport(sim)) {
			DFAState d = sim.createDFAState(dfa, reached.clone(true));
			d.setAcceptState(ParserATNSimulator.acceptInfoForAlt(predictedAlt));
			if (reached.hasSemanticContext()) {
				sim.predicateDFAState(d, reached, sim.atn.getDecisionState(dfa.decision).getNumberOfTransitions());
			}
			sim.reportContextSensitivity(dfa, predictedAlt, new SimulatorState(outerContext, d, true, null), startIndex, stopIndex);
		}

		if (predictedAlt == ATN.INVALID_ALT_NUMBER) {
			predictedAlt = conflictingAlts.nextSetBit(0);
		}

		if (reached.hasSemanticContext()) {
			DecisionState decisionState = sim.atn.getDecisionState(dfa.decision);
			int nalts = decisionState.getNumberOfTransitions();
			BitSet predAlts = sim.getConflictingAltsFromConfigSet(reached);
			SemanticContext[] altToPred = sim.getPredsForAmbigAlts(predAlts, reached, nalts);
			DFAState.PredPrediction[] predPredictions = altToPred != null
				? sim.getPredicatePredictions(predAlts, altToPred) : null;
			if (predPredictions != null) {
				if (stopIndex != startIndex) {
					input.seek(startIndex);
				}
				boolean complete = sim.reportAmbiguities
					&& (fromStep || sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION);
				if (!complete) {
					int fastAlt = sim.evalPredicatesFast(predPredictions, null, input, outerContext, false, sim.activePredMemo(startIndex));
					if (fastAlt == ATN.INVALID_ALT_NUMBER) {
						throw sim.noViableAlt(input, outerContext, reached.clone(true), startIndex);
					}
					return fastAlt;
				}
				BitSet alts = sim.evalSemanticContext(predPredictions, outerContext, true);
				switch (alts.cardinality()) {
				case 0:
					throw sim.noViableAlt(input, outerContext, reached.clone(true), startIndex);
				case 1:
					return alts.nextSetBit(0);
				default:
					if (stopIndex != startIndex) {
						input.seek(stopIndex);
					}
					ATNConfigSet snapshot = reached.clone(true);
					DFAState d = sim.createDFAState(dfa, snapshot);
					d.predicates = predPredictions;
					d.setAcceptState(ParserATNSimulator.acceptInfoForAlt(alts.nextSetBit(0)));
					sim.reportAmbiguity(dfa, d, startIndex, stopIndex, snapshot.isExactConflict(), alts, snapshot);
					return alts.nextSetBit(0);
				}
			}
		}

		if (fromStep && conflictingAlts != null && sim.reportAmbiguities) {
			ATNConfigSet snapshot = reached.clone(true);
			DFAState d = sim.createDFAState(dfa, snapshot);
			d.setAcceptState(ParserATNSimulator.acceptInfoForAlt(predictedAlt));
			sim.reportAmbiguity(dfa, d, startIndex, stopIndex, snapshot.isExactConflict(), conflictingAlts, snapshot);
		}

		return predictedAlt;
	}
}
