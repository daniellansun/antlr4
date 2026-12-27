/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Package-private cold-path coordination helpers for Wave P2B
 * ({@code F25-EVICT} ghost-{@code s0} epoch-checked publication and
 * {@code F27-SF} single-flight eligibility / lexer predicate-free proof).
 */
final class ColdDfaSupport {
	/**
	 * Minimum source {@link ATNConfigSet} cardinality required to engage
	 * {@link ColdEdgeSingleFlight} on cold parser DFA edges. Below this floor,
	 * local L1d scratch closure completes in microseconds where cross-thread
	 * deduplication and contention hurt 2-core cold runs.
	 */
	static final int MIN_SF_PARSER_EDGE_CONFIGS = 64;

	private ColdDfaSupport() {
	}

	/**
	 * Epoch-checked Dekker publication of a newly created non-precedence start
	 * state into {@code dfa.s0} or {@code dfa.s0full}. If {@link DFA#clear()}
	 * advanced {@code clearEpoch} concurrently, skips (or rolls back) the
	 * installation so a cleared graph can never be anchored as a ghost
	 * {@code s0} while {@code dfa.states} is empty.
	 */
	@NotNull
	static DFAState publishStartState(@NotNull DFA dfa,
									  boolean useContext,
									  @NotNull DFAState next,
									  int startEpoch)
	{
		if (dfa.getClearEpoch() != startEpoch) {
			return next;
		}
		AtomicReference<DFAState> ref = useContext ? dfa.s0full : dfa.s0;
		if (ref.compareAndSet(null, next)) {
			if (dfa.getClearEpoch() != startEpoch) {
				ref.compareAndSet(next, null);
			}
			return next;
		}
		DFAState existing = ref.get();
		return existing != null ? existing : next;
	}

	/**
	 * Epoch-checked publication of a precedence start state into the synthetic
	 * start holder {@code expectedSynth} captured before {@code addDFAState}.
	 * Because {@link DFA#clear()} replaces {@code dfa.s0}/{@code dfa.s0full}
	 * with a fresh synthetic holder, writing strictly to {@code expectedSynth}
	 * while {@code clearEpoch == startEpoch && ref.get() == expectedSynth}
	 * guarantees a cleared start state can never leak into a newer epoch.
	 */
	static void publishPrecedenceStartState(@NotNull DFA dfa,
											boolean useContext,
											int precedence,
											@NotNull DFAState next,
											int startEpoch,
											@Nullable DFAState expectedSynth)
	{
		if (precedence < 0 || expectedSynth == null || dfa.getClearEpoch() != startEpoch) {
			return;
		}
		AtomicReference<DFAState> ref = useContext ? dfa.s0full : dfa.s0;
		if (ref.get() != expectedSynth || expectedSynth.getTarget(precedence) == next) {
			return;
		}
		synchronized (ref) {
			if (dfa.getClearEpoch() == startEpoch && ref.get() == expectedSynth) {
				expectedSynth.setTarget(precedence, next);
			}
		}
	}

	/** Returns {@code true} when pure-SLL cold builds may safely engage {@link ColdEdgeSingleFlight}. */
	@SuppressWarnings("deprecation")
	static boolean canSingleFlightSll(@NotNull ParserATNSimulator sim) {
		return sim.isBaseSimulator && !ParserATNSimulator.debug && !ParserATNSimulator.dfa_debug
			&& sim.optimize_tail_calls && sim.tail_call_preserves_sll
			&& sim.optimize_unique_closure && !sim.optimize_hidden_conflicted_configs;
	}

	/**
	 * Returns {@code true} when lexer {@code mode} may safely engage
	 * {@link ColdEdgeSingleFlight} (fast DFA eligible, default tail-call
	 * optimization enabled, non-debugging, and statically free of predicates
	 * and position-dependent lexer actions).
	 */
	static boolean canSingleFlightLexer(@NotNull LexerATNSimulator sim, int mode) {
		return sim.isFastDFAEligible() && sim.optimize_tail_calls
			&& !LexerATNSimulator.debug && !LexerATNSimulator.dfa_debug
			&& sim.atn.getOptRegistry().isLexerModePredFree(mode);
	}

	/**
	 * Attempts pure-SLL cold start-state single-flight deduplication for
	 * {@link ParserATNSimulator#computeStartState}. Returns {@code null} on
	 * bypass/ineligibility, a {@link DFAState} on follower hit (or post-claim
	 * race hit), or an active {@link ColdEdgeSingleFlight.InFlight} leader handle.
	 */
	@Nullable
	static Object tryEnterParserStartSingleFlight(@NotNull ParserATNSimulator sim,
												  @NotNull ColdEdgeSingleFlight sf,
												  @NotNull DFA dfa,
												  boolean precDfa,
												  int prec,
												  int startEpoch,
												  @Nullable DFAState startSynth)
	{
		int sfSym = precDfa ? (sim.parser != null ? sim.parser._defaultPrecedence() : Integer.MIN_VALUE) : -1;
		if (precDfa && sfSym < 0) {
			return null;
		}
		Object sfTok = sf.enterOrJoin(dfa, null, sfSym, startEpoch);
		if (sfTok instanceof ColdEdgeSingleFlight.InFlight) {
			ColdEdgeSingleFlight.InFlight flight = (ColdEdgeSingleFlight.InFlight) sfTok;
			try {
				DFAState raced = precDfa ? (startSynth != null ? startSynth.getTarget(prec) : null) : dfa.s0.get();
				if (raced != null) {
					completeIfEpoch(sf, flight, dfa, startEpoch, raced);
					return raced;
				}
			}
			catch (Throwable ex) {
				sf.complete(flight, null);
				throw ex;
			}
		}
		return sfTok;
	}

	/**
	 * Completes an active {@link ColdEdgeSingleFlight.InFlight} handle,
	 * publishing {@code result} only when {@code dfa.getClearEpoch() == epoch}
	 * so waiting followers never receive a state from a cleared epoch.
	 */
	static void completeIfEpoch(@NotNull ColdEdgeSingleFlight sf,
								@NotNull ColdEdgeSingleFlight.InFlight flight,
								@NotNull DFA dfa,
								int epoch,
								@Nullable DFAState result)
	{
		sf.complete(flight, (result != null && dfa.getClearEpoch() == epoch) ? result : null);
	}

	/**
	 * Statically proves whether lexer {@code mode} is completely free of
	 * reachable {@link AbstractPredicateTransition}s and position-dependent
	 * {@link ActionTransition}s ({@link LexerAction#isPositionDependent()}).
	 * Only statically deterministic modes may engage {@link ColdEdgeSingleFlight}.
	 */
	static boolean computeLexerModePredFree(@NotNull ATN atn, int mode) {
		if (atn.grammarType != ATNType.LEXER || mode < 0 || mode >= atn.modeToStartState.size()) {
			return false;
		}
		ATNState start = atn.modeToStartState.get(mode);
		if (start == null) {
			return false;
		}
		int nStates = atn.states.size();
		if (start.stateNumber < 0 || start.stateNumber >= nStates) {
			return false;
		}
		boolean[] visited = new boolean[nStates];
		int[] stack = new int[Math.min(Math.max(16, nStates), 256)];
		int sp = 0;
		visited[start.stateNumber] = true;
		stack[sp++] = start.stateNumber;
		LexerAction[] actions = atn.lexerActions;
		while (sp > 0) {
			ATNState s = atn.getCachedState(stack[--sp]);
			if (s == null) {
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (tr instanceof AbstractPredicateTransition) {
					return false;
				}
				if (tr instanceof ActionTransition) {
					int idx = ((ActionTransition) tr).actionIndex;
					if (idx < 0 || actions == null || idx >= actions.length || actions[idx] == null
						|| actions[idx].isPositionDependent()) {
						return false;
					}
				}
				if (tr.target != null) {
					int sn = tr.target.stateNumber;
					if (sn >= 0 && sn < nStates && !visited[sn]) {
						visited[sn] = true;
						if (sp == stack.length) {
							stack = java.util.Arrays.copyOf(stack, stack.length << 1);
						}
						stack[sp++] = sn;
					}
				}
				if (tr instanceof RuleTransition) {
					ATNState fol = ((RuleTransition) tr).followState;
					if (fol != null) {
						int sn = fol.stateNumber;
						if (sn >= 0 && sn < nStates && !visited[sn]) {
							visited[sn] = true;
							if (sp == stack.length) {
								stack = java.util.Arrays.copyOf(stack, stack.length << 1);
							}
							stack[sp++] = sn;
						}
					}
				}
			}
		}
		return true;
	}

	/**
	 * Cold full-context DFA state construction extracted from
	 * {@link ParserATNSimulator#addDFAContextState}.
	 */
	@NotNull
	static DFAState addDFAContextState(@NotNull ParserATNSimulator sim,
									   @NotNull DFA dfa,
									   @NotNull ATNConfigSet configs,
									   int returnContext,
									   PredictionContextCache contextCache)
	{
		if (returnContext != PredictionContext.EMPTY_FULL_STATE_KEY) {
			final int n = configs.size();
			final boolean reuse = sim.isBaseSimulator;
			final ParserATNSimulator.SimulatorScratch sc = reuse ? sim.scratch() : null;
			final ATNConfigSet contextConfigs;
			if (reuse) {
				if (sc.retainedContextConfigs == null) {
					sc.retainedContextConfigs = new RetainedConfigSet(false);
				}
				contextConfigs = sc.retainedContextConfigs.obtain(n);
			}
			else {
				contextConfigs = new ATNConfigSet(n);
			}
			try {
				ShadowFullDFA.appendContextToConfigs(sim, configs, returnContext, contextCache, contextConfigs);
				return sim.addDFAState(dfa, contextConfigs, contextCache);
			}
			finally {
				if (reuse) {
					sc.retainedContextConfigs.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
				}
			}
		}
		else {
			assert !configs.isOutermostConfigSet() : "Shouldn't be adding a duplicate edge.";
			configs = configs.clone(true);
			configs.setOutermostConfigSet(true);
			return sim.addDFAState(dfa, configs, contextCache);
		}
	}
}
