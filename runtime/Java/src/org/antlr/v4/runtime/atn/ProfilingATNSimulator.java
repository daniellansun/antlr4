/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.BitSet;

/**
 * Records {@link DecisionInfo} for each decision while predicting.
 *
 * @since 4.3
 */
public class ProfilingATNSimulator extends ParserATNSimulator {
	/**
	 * Profiling record for each decision, indexed by decision number.
	 */
	protected final DecisionInfo[] decisions;

	/**
	 * Number of decisions in {@link #decisions}.
	 */
	protected int numDecisions;

	/**
	 * Input of the prediction currently being profiled.
	 */
	protected TokenStream _input;

	/**
	 * Token index at which the current prediction started.
	 */
	protected int _startIndex;

	/**
	 * Token index reached by SLL for the current prediction, or unchanged when SLL did not run.
	 */
	protected int _sllStopIndex;

	/**
	 * Token index reached during LL. A profiled prediction sets this to -1 and then to the input index when LL consumes input.
	 */
	protected int _llStopIndex;

	/**
	 * Decision number currently being predicted.
	 */
	protected int currentDecision;

	/**
	 * Simulator position of the prediction in flight, or {@code null} before one is recorded.
	 */
	protected SimulatorState currentState;

	/**
	 * Lazily materialized components of {@link #currentState} populated by the
	 * cursorless warm-SLL fast path to avoid allocating intermediate
	 * {@link SimulatorState} snapshots unless {@link #getCurrentState()} is
	 * observed.
	 */
	private ParserRuleContext deferredOuterContext;
	private DFAState deferredState;

 	/** At the point of LL failover, we record how SLL would resolve the conflict so that
	 *  we can determine whether or not a decision / input pair is context-sensitive.
	 *  If LL gives a different result than SLL's predicted alternative, we have a
	 *  context sensitivity for sure. The converse is not necessarily true, however.
	 *  It's possible that after conflict resolution chooses minimum alternatives,
	 *  SLL could get the same answer as LL. Regardless of whether or not the result indicates
	 *  an ambiguity, it is not treated as a context sensitivity because LL prediction
	 *  was not required in order to produce a correct prediction for this decision and input sequence.
	 *  It may in fact still be a context sensitivity but we don't know by looking at the
	 *  minimum alternatives for the current input.
 	 */
	protected int conflictingAltResolvedBySLL;

	/**
	 * Profiles {@code parser}'s ATN. LL(1) optimization is off and ambiguities are reported.
	 *
	 * @param parser parser whose interpreter ATN is profiled
	 */
	public ProfilingATNSimulator(Parser parser) {
		super(parser, parser.getInterpreter().atn);
		optimize_ll1 = false;
		reportAmbiguities = true;
		numDecisions = atn.decisionToState.size();
		decisions = new DecisionInfo[numDecisions];
		for (int i=0; i<numDecisions; i++) {
			decisions[i] = new DecisionInfo(i);
		}
	}

	/**
	 * Cursorless warm-SLL profiling entry for {@link ProfilingATNSimulator}.
	 *
	 * <p>Intentionally sized above HotSpot C2's {@code FreqInlineSize}
	 * ({@code > 325 B}) so once {@link ProfilingATNSimulator} loads and turns
	 * {@link ParserATNSimulator#adaptivePredict} bimorphic, HotSpot C2 inlines
	 * only {@link ParserATNSimulator#adaptivePredict} into non-profiling parser
	 * rules instead of bloating generated rules past {@code InlineSmallCode}
	 * with profiling IR. When profiling is active, this method compiles once
	 * into a dedicated Tier-4 native entry while preserving bit-identical
	 * {@link DecisionInfo} metrics and lazy {@link #getCurrentState()}
	 * snapshots.</p>
	 *
	 * @param input input to predict
	 * @param decision decision number
	 * @param outerContext invoking context
	 * @return the predicted alternative
	 */
	@Override
	public int adaptivePredict(TokenStream input, int decision, ParserRuleContext outerContext) {
		if (getClass() == ProfilingATNSimulator.class
			&& always_try_local_context
			&& !debug && !dfa_debug && !force_global_context && !optimize_ll1
			&& predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION
			&& input != null && input.getClass() == CommonTokenStream.class
			&& decision >= 0 && decision < decisions.length) {
			CommonTokenStream cts = (CommonTokenStream) input;
			if (cts.index() >= 0) {
				DFA dfa = atn.decisionToDFA[decision];
				DFAState s = dfa.isPrecedenceDfa()
					? dfa.getPrecedenceStartState(parser.getPrecedence(), false)
					: dfa.s0.get();
				if (s != null && !s.isAcceptState()) {
					long start = System.nanoTime();
					int t = cts.LA(1);
					DFAState target = s.getTarget(t);
					if (target != null && target != ERROR) {
						if (!target.isAcceptState()) {
							int multiAlt = finishProfileWarmSllMulti(cts, outerContext, target,
								(((long) decision) << 32) | (t & 0xFFFFFFFFL), start);
							if (multiAlt != ATN.INVALID_ALT_NUMBER) {
								return multiAlt;
							}
						}
						else {
							int allowConflictMask = (outerContext == null || dfa.isSllDecision())
								? -1 : sllAllowConflictMask;
							int alt = target.predicates == null
								? acceptFastSllUnpredicated(target, allowConflictMask)
								: acceptWarmSllPred(target.predicates, true);
							if (alt > 0) {
								long elapsed = System.nanoTime() - start;
								int idx = cts.index();
								this._startIndex = idx;
								this._sllStopIndex = idx;
								this.deferredState = target;
								this.currentDecision = -1;
								this._llStopIndex = -1;
								this.conflictingAltResolvedBySLL = ATN.INVALID_ALT_NUMBER;
								this.currentState = null;
								this.deferredOuterContext = outerContext;
								DecisionInfo info = decisions[decision];
								info.timeInPrediction += elapsed;
								info.invocations++;
								info.SLL_DFATransitions++;
								info.SLL_TotalLook++;
								if (info.SLL_MinLook != 1L) {
									info.SLL_MinLook = 1L;
								}
								if (info.SLL_MaxLook < 1L) {
									recordSllMaxLook(info, decision, alt, cts, idx, idx, 1);
								}
								return alt;
							}
						}
					}
				}
			}
		}
		return adaptivePredictSlow(input, decision, outerContext);
	}

	private int adaptivePredictSlow(TokenStream input, int decision, ParserRuleContext outerContext) {
		try {
			this._input = input;
			this._startIndex = input.index();
			// it's possible for SLL to reach a conflict state without consuming any input
			this._sllStopIndex = _startIndex - 1;
			this._llStopIndex = -1;
			this.currentDecision = decision;
			this.currentState = null;
			this.deferredOuterContext = null;
			this.deferredState = null;
			this.conflictingAltResolvedBySLL = ATN.INVALID_ALT_NUMBER;
			long start = System.nanoTime(); // expensive but useful info
			int alt = super.adaptivePredict(input, decision, outerContext, false);
			long stop = System.nanoTime();
			decisions[decision].timeInPrediction += (stop-start);
			decisions[decision].invocations++;

			int SLL_k = _sllStopIndex - _startIndex + 1;
			decisions[decision].SLL_TotalLook += SLL_k;
			decisions[decision].SLL_MinLook = decisions[decision].SLL_MinLook==0 ? SLL_k : Math.min(decisions[decision].SLL_MinLook, SLL_k);
			if ( SLL_k > decisions[decision].SLL_MaxLook ) {
				decisions[decision].SLL_MaxLook = SLL_k;
				decisions[decision].SLL_MaxLookEvent =
						new LookaheadEventInfo(decision, null, alt, input, _startIndex, _sllStopIndex, false);
			}

			if (_llStopIndex >= 0) {
				int LL_k = _llStopIndex - _startIndex + 1;
				decisions[decision].LL_TotalLook += LL_k;
				decisions[decision].LL_MinLook = decisions[decision].LL_MinLook==0 ? LL_k : Math.min(decisions[decision].LL_MinLook, LL_k);
				if ( LL_k > decisions[decision].LL_MaxLook ) {
					decisions[decision].LL_MaxLook = LL_k;
					decisions[decision].LL_MaxLookEvent =
							new LookaheadEventInfo(decision, null, alt, input, _startIndex, _llStopIndex, true);
				}
			}

			return alt;
		}
		finally {
			this._input = null;
			this.currentDecision = -1;
		}
	}

	/**
	 * Isolated 6-GPR multi-token warm-SLL profiling walk + profile commit
	 * intentionally sized above HotSpot C2's {@code FreqInlineSize}
	 * ({@code > 325 B}) so {@link #adaptivePredict} stays strictly single-token
	 * without inlining the multi-token loop or {@code nextOnChannelIndexAndType}.
	 */
	private int finishProfileWarmSllMulti(@NotNull CommonTokenStream cts,
										  ParserRuleContext outerContext,
										  @NotNull DFAState s,
										  long decisionAndLa,
										  long startNanos)
	{
		final int decision = (int) (decisionAndLa >>> 32);
		final int startIndex = cts.index();
		int bufIdx = startIndex;
		int t = (int) decisionAndLa;
		int steps = 1;
		while (true) {
			if (t == IntStream.EOF) {
				return ATN.INVALID_ALT_NUMBER;
			}
			long packed = cts.nextOnChannelIndexAndType(bufIdx);
			if (packed < 0L) {
				return ATN.INVALID_ALT_NUMBER;
			}
			bufIdx = (int) (packed >>> 32);
			t = (int) packed;
			DFAState target = s.getTarget(t);
			if (target == null || target == ERROR) {
				return ATN.INVALID_ALT_NUMBER;
			}
			steps++;
			s = target;
			if (s.isAcceptState()) {
				int allowConflictMask = (outerContext == null || atn.decisionToDFA[decision].isSllDecision())
					? -1 : sllAllowConflictMask;
				int alt = s.predicates == null
					? acceptFastSllUnpredicated(s, allowConflictMask)
					: acceptWarmSllPred(s.predicates, true);
				if (alt <= 0) {
					return ATN.INVALID_ALT_NUMBER;
				}
				long elapsed = System.nanoTime() - startNanos;
				this._startIndex = startIndex;
				this._sllStopIndex = bufIdx;
				this.deferredState = s;
				this.currentDecision = -1;
				this._llStopIndex = -1;
				this.conflictingAltResolvedBySLL = ATN.INVALID_ALT_NUMBER;
				this.currentState = null;
				this.deferredOuterContext = outerContext;
				DecisionInfo info = decisions[decision];
				int sllK = bufIdx - startIndex + 1;
				info.timeInPrediction += elapsed;
				info.invocations++;
				info.SLL_DFATransitions += steps;
				info.SLL_TotalLook += sllK;
				long curMin = info.SLL_MinLook;
				if (curMin == 0L || sllK < curMin) {
					info.SLL_MinLook = sllK;
				}
				if (sllK > info.SLL_MaxLook) {
					recordSllMaxLook(info, decision, alt, cts, startIndex, bufIdx, sllK);
				}
				return alt;
			}
		}
	}

	private static void recordSllMaxLook(@NotNull DecisionInfo info,
										 int decision,
										 int alt,
										 @NotNull TokenStream input,
										 int startIndex,
										 int stopIndex,
										 int sllK)
	{
		info.SLL_MaxLook = sllK;
		info.SLL_MaxLookEvent = new LookaheadEventInfo(decision, null, alt, input, startIndex, stopIndex, false);
	}

	/**
	 * Profiling always keeps the start-state snapshot.
	 *
	 * @return {@code true}
	 */
	@Override
	protected boolean snapshotStartState() {
		return true;
	}

	/**
	 * Computes the start state and stores it in {@link #currentState}.
	 *
	 * @param dfa decision DFA
	 * @param input input being predicted
	 * @param outerContext invoking context
	 * @param useContext {@code true} for full-context prediction
	 * @return the start state
	 */
	@Override
	protected SimulatorState getStartState(DFA dfa, TokenStream input, ParserRuleContext outerContext, boolean useContext) {
		SimulatorState state = super.getStartState(dfa, input, outerContext, useContext);
		currentState = state;
		return state;
	}

	/**
	 * Computes the start state and stores it in {@link #currentState}.
	 *
	 * @param dfa decision DFA
	 * @param globalContext invoking context
	 * @param useContext {@code true} for full-context prediction
	 * @return the start state
	 */
	@Override
	protected SimulatorState computeStartState(DFA dfa, ParserRuleContext globalContext, boolean useContext) {
		SimulatorState state = super.computeStartState(dfa, globalContext, useContext);
		currentState = state;
		return state;
	}

	/**
	 * Computes the reach set and records an {@link ErrorInfo} when {@code t} has no reach.
	 *
	 * @param dfa decision DFA
	 * @param previous state before consuming {@code t}
	 * @param t lookahead symbol
	 * @param contextCache context cache passed to the superclass
	 * @return the reached state, or {@code null} when there is no reach
	 */
	@Override
	protected SimulatorState computeReachSet(DFA dfa, SimulatorState previous, int t, PredictionContextCache contextCache) {
		SimulatorState reachState = super.computeReachSet(dfa, previous, t, contextCache);
		if (reachState == null) {
			// no reach on current lookahead symbol. ERROR.
			decisions[currentDecision].errors.add(
				new ErrorInfo(currentDecision, previous, _input, _startIndex, _input.index())
			);
		}

		currentState = reachState;
		return reachState;
	}

	/**
	 * Looks up an existing DFA edge, advances the SLL or LL stop index, and counts the DFA transition.
	 *
	 * @param previousD DFA state before the edge
	 * @param t lookahead symbol
	 * @return the existing target, or {@code null} when the edge is missing
	 */
	@Override
	protected DFAState getExistingTargetState(DFAState previousD, int t) {
		// this method is called after each time the input position advances
		if (currentState.useContext) {
			_llStopIndex = _input.index();
		}
		else {
			_sllStopIndex = _input.index();
		}

		DFAState existingTargetState = super.getExistingTargetState(previousD, t);
		if ( existingTargetState!=null ) {
			// this method is directly called by execDFA; must construct a SimulatorState
			// to represent the current state for this case
			currentState = new SimulatorState(currentState.outerContext, existingTargetState, currentState.useContext, currentState.remainingOuterContext);

			if (currentState.useContext) {
				decisions[currentDecision].LL_DFATransitions++;
			}
			else {
				decisions[currentDecision].SLL_DFATransitions++; // count only if we transition over a DFA state
			}

			if ( existingTargetState==ERROR ) {
				SimulatorState state = new SimulatorState(currentState.outerContext, previousD, currentState.useContext, currentState.remainingOuterContext);
				decisions[currentDecision].errors.add(
					new ErrorInfo(currentDecision, state, _input, _startIndex, _input.index())
				);
			}
		}

		return existingTargetState;
	}

	/**
	 * Computes a missing DFA edge and counts an ATN transition.
	 *
	 * @param dfa decision DFA
	 * @param s DFA state that needs the edge
	 * @param remainingGlobalContext context still to match
	 * @param t lookahead symbol
	 * @param useContext {@code true} when the transition is an LL transition
	 * @param contextCache context cache passed to the superclass
	 * @return the computed target and remaining context
	 */
	@Override
	protected Tuple2<DFAState, ParserRuleContext> computeTargetState(DFA dfa, DFAState s, ParserRuleContext remainingGlobalContext, int t, boolean useContext, PredictionContextCache contextCache) {
		Tuple2<DFAState, ParserRuleContext> targetState = super.computeTargetState(dfa, s, remainingGlobalContext, t, useContext, contextCache);

		if (useContext) {
			decisions[currentDecision].LL_ATNTransitions++;
		}
		else {
			decisions[currentDecision].SLL_ATNTransitions++;
		}

		return targetState;
	}

	/**
	 * Evaluates {@code pred} and records a {@link PredicateEvalInfo} unless it is a precedence predicate.
	 *
	 * @param pred predicate to evaluate
	 * @param parserCallStack context passed to the predicate
	 * @param alt alternative guarded by the predicate
	 * @return the predicate result
	 */
	@Override
	protected boolean evalSemanticContext(SemanticContext pred, ParserRuleContext parserCallStack, int alt) {
		boolean result = super.evalSemanticContext(pred, parserCallStack, alt);
		if (!(pred instanceof SemanticContext.PrecedencePredicate)) {
			boolean fullContext = _llStopIndex >= 0;
			int stopIndex = fullContext ? _llStopIndex : _sllStopIndex;
			decisions[currentDecision].predicateEvals.add(
				new PredicateEvalInfo(currentState, currentDecision, _input, _startIndex, stopIndex, pred, result, alt)
			);
		}

		return result;
	}

	/**
	 * Records a context sensitivity when {@code prediction} differs from the SLL-resolved alternative.
	 *
	 * @param dfa decision DFA
	 * @param prediction alternative chosen by full-context prediction
	 * @param acceptState accepting simulator state
	 * @param startIndex token index where prediction started
	 * @param stopIndex token index where prediction stopped
	 */
	@Override
	protected void reportContextSensitivity(DFA dfa, int prediction, SimulatorState acceptState, int startIndex, int stopIndex) {
		if ( prediction != conflictingAltResolvedBySLL ) {
			decisions[currentDecision].contextSensitivities.add(
				new ContextSensitivityInfo(currentDecision, acceptState, _input, startIndex, stopIndex)
			);
		}
		super.reportContextSensitivity(dfa, prediction, acceptState, startIndex, stopIndex);
	}

	/**
	 * Records an LL fallback and remembers the minimum SLL alternative.
	 *
	 * @param dfa decision DFA
	 * @param conflictingAlts SLL conflict alternatives, or {@code null} to read them from {@code conflictState}
	 * @param conflictState simulator state at the SLL conflict
	 * @param startIndex token index where prediction started
	 * @param stopIndex token index where the conflict was found
	 */
	@Override
	protected void reportAttemptingFullContext(DFA dfa, BitSet conflictingAlts, SimulatorState conflictState, int startIndex, int stopIndex) {
		if ( conflictingAlts!=null ) {
			conflictingAltResolvedBySLL = conflictingAlts.nextSetBit(0);
		}
		else {
			conflictingAltResolvedBySLL = conflictState.s0.configs.getRepresentedAlternatives().nextSetBit(0);
		}
		decisions[currentDecision].LL_Fallback++;
		super.reportAttemptingFullContext(dfa, conflictingAlts, conflictState, startIndex, stopIndex);
	}

	/**
	 * Records the ambiguity. A context sensitivity is also recorded when the minimum ambiguous alternative differs from the SLL alternative.
	 *
	 * @param dfa decision DFA
	 * @param D DFA state at which the ambiguity was found
	 * @param startIndex token index where prediction started
	 * @param stopIndex token index where the ambiguity was found
	 * @param exact {@code true} when the conflict is exact
	 * @param ambigAlts ambiguous alternatives
	 * @param configs configurations that conflict
	 */
	@Override
	protected void reportAmbiguity(@NotNull DFA dfa, DFAState D, int startIndex, int stopIndex, boolean exact, @NotNull BitSet ambigAlts, @NotNull ATNConfigSet configs) {
		int prediction;
		if ( ambigAlts!=null ) {
			prediction = ambigAlts.nextSetBit(0);
		}
		else {
			prediction = configs.getRepresentedAlternatives().nextSetBit(0);
		}
		if ( conflictingAltResolvedBySLL != ATN.INVALID_ALT_NUMBER && prediction != conflictingAltResolvedBySLL ) {
			// Even though this is an ambiguity we are reporting, we can
			// still detect some context sensitivities.  Both SLL and LL
			// are showing a conflict, hence an ambiguity, but if they resolve
			// to different minimum alternatives we have also identified a
			// context sensitivity.
			decisions[currentDecision].contextSensitivities.add(
					new ContextSensitivityInfo(currentDecision, currentState, _input, startIndex, stopIndex)
			);
		}
		decisions[currentDecision].ambiguities.add(
			new AmbiguityInfo(currentDecision, currentState, ambigAlts, _input, startIndex, stopIndex)
		);
		super.reportAmbiguity(dfa, D, startIndex, stopIndex, exact, ambigAlts, configs);
	}

	// ---------------------------------------------------------------------

	/**
	 * Returns the profiling record for every decision.
	 *
	 * @return {@link #decisions}
	 */
	public DecisionInfo[] getDecisionInfo() {
		return decisions;
	}

	/**
	 * Simulator position for the prediction most recently in flight (or just
	 * completed). The returned object is not reused; later predictions do not
	 * mutate a previously returned instance.
	 *
	 * @return the current simulator state, or a state built from the deferred warm-SLL cursor
	 */
	public SimulatorState getCurrentState() {
		SimulatorState cur = currentState;
		if (cur == null && deferredState != null) {
			ParserRuleContext ctx = deferredOuterContext != null ? deferredOuterContext : ParserRuleContext.emptyContext();
			cur = new SimulatorState(ctx, deferredState, false, ctx);
			currentState = cur;
			deferredOuterContext = null;
			deferredState = null;
		}
		return cur;
	}
}
