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
	 * Statically proves whether every mode of lexer {@code atn} is free of
	 * semantic predicates and custom/position-dependent lexer actions, enabling
	 * line-free packed {@code TokenList} scanning ({@code EF3}).
	 */
	static boolean computeLexerAllModesLineFree(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.LEXER || atn.modeToStartState.isEmpty() || atn.maxTokenType > 1022) {
			return false;
		}
		LexerAction[] actions = atn.lexerActions;
		if (actions != null) {
			for (int i = 0; i < actions.length; i++) {
				LexerAction a = actions[i];
				if (a != null && (a.isPositionDependent()
						|| a instanceof LexerCustomAction
						|| a instanceof LexerIndexedCustomAction
						|| a.getActionType() == LexerActionType.CUSTOM)) {
					return false;
				}
			}
		}
		for (int m = 0, n = atn.modeToStartState.size(); m < n; m++) {
			if (!computeLexerModePredFree(atn, m)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Statically proves that lexer {@link DFAState} {@code s} cannot transition
	 * on {@link org.antlr.v4.runtime.IntStream#EOF} by inspecting its already
	 * epsilon-closed, read-only {@link ATNConfigSet}.
	 *
	 * @param s lexer DFA state being published
	 * @return {@code true} iff {@code EOF} is guaranteed to reach {@link ATNSimulator#ERROR}
	 */
	static boolean isStaticEofError(@NotNull DFAState s) {
		ATNConfigSet configs = s.configs;
		if (configs == null || !configs.isReadOnly() || configs.isEmpty() || configs.hasSemanticContext()) {
			return false;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig cfg = configs.get(i);
			if (cfg.getSemanticContext() != SemanticContext.NONE) {
				return false;
			}
			ATNState st = cfg.getState();
			if (st.noNonEpsilonOptimizedTransitions) {
				continue;
			}
			Transition[] frozen = st.frozenOptimizedTransitions();
			int m = frozen != null ? frozen.length : st.getNumberOfOptimizedTransitions();
			for (int j = 0; j < m; j++) {
				Transition t = frozen != null ? frozen[j] : st.getOptimizedTransition(j);
				if (t.serializationType == Transition.PREDICATE
						|| t.matches(org.antlr.v4.runtime.IntStream.EOF,
							org.antlr.v4.runtime.Lexer.MIN_CHAR_VALUE,
							org.antlr.v4.runtime.Lexer.MAX_CHAR_VALUE)) {
					return false;
				}
			}
		}
		return true;
	}

	private static final int MAX_BMP_SPLIT_POINTS = 128;

	/**
	 * Statically proves at the DFA-state level that every BMP non-ASCII code
	 * point {@code [128..0xFFFF]} self-loops back to {@code state} with zero
	 * semantic predicates or position-dependent lexer actions ({@code EF2}).
	 */
	static boolean isBmpNonAsciiSelfLoop(@NotNull DFA dfa, @NotNull DFAState state) {
		ATNConfigSet src = state.configs;
		if (dfa.atnStartState == null || dfa.atnStartState.atn == null
				|| state.predicates != null || src == null || !src.isReadOnly()
				|| src.isEmpty() || src.hasSemanticContext()) {
			return false;
		}
		final int nConfigs = src.size();
		int[] pts = new int[MAX_BMP_SPLIT_POINTS];
		int ptCount = 0;
		pts[ptCount++] = 128;
		pts[ptCount++] = 0x10000;
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNConfig c = src.get(ci);
			if (c.getSemanticContext() != SemanticContext.NONE) {
				return false;
			}
			LexerActionExecutor exec = c.getLexerActionExecutor();
			if (exec != null && exec.fixOffsetBeforeMatch(0) != exec) {
				return false;
			}
			ATNState st = c.getState();
			if (st.noNonEpsilonOptimizedTransitions) {
				continue;
			}
			Transition[] frozen = st.frozenOptimizedTransitions();
			int tn = frozen != null ? frozen.length : st.getNumberOfOptimizedTransitions();
			for (int ti = 0; ti < tn; ti++) {
				Transition tr = frozen != null ? frozen[ti] : st.getOptimizedTransition(ti);
				if (tr.epsilon) {
					continue;
				}
				ptCount = collectBmpSplitPoints(tr, pts, ptCount);
				if (ptCount < 0) {
					return false;
				}
			}
		}
		java.util.Arrays.sort(pts, 0, ptCount);
		int uniq = 1;
		for (int i = 1; i < ptCount; i++) {
			if (pts[i] != pts[uniq - 1]) {
				pts[uniq++] = pts[i];
			}
		}
		if (uniq < 2 || pts[0] != 128 || pts[uniq - 1] != 0x10000) {
			return false;
		}
		LexerATNSimulator sim = new LexerATNSimulator(dfa.atnStartState.atn);
		OrderedATNConfigSet reach = new OrderedATNConfigSet(Math.max(4, nConfigs));
		for (int i = 0; i < uniq - 1; i++) {
			reach.clear();
			if (!LexerStaticFastPathAnalyzer.computeStaticReachNoPred(sim, src, pts[i], reach)
					|| !reach.equals(src)) {
				return false;
			}
		}
		return true;
	}

	private static int collectBmpSplitPoints(@NotNull Transition tr, @NotNull int[] pts, int ptCount) {
		switch (tr.serializationType) {
		case Transition.ATOM: {
			int a = ((AtomTransition) tr).label;
			return addBmpInterval(a, a, pts, ptCount);
		}
		case Transition.RANGE: {
			RangeTransition rt = (RangeTransition) tr;
			return addBmpInterval(rt.from, rt.to, pts, ptCount);
		}
		case Transition.SET:
		case Transition.NOT_SET: {
			org.antlr.v4.runtime.misc.IntervalSet set = ((SetTransition) tr).set;
			if (set == null || set.isNil()) {
				return ptCount;
			}
			java.util.List<org.antlr.v4.runtime.misc.Interval> ivs = set.getIntervals();
			for (int i = 0, n = ivs.size(); i < n; i++) {
				org.antlr.v4.runtime.misc.Interval iv = ivs.get(i);
				if (iv.a > 0xFFFF) {
					break;
				}
				ptCount = addBmpInterval(iv.a, iv.b, pts, ptCount);
				if (ptCount < 0) {
					return -1;
				}
			}
			return ptCount;
		}
		case Transition.WILDCARD:
			return ptCount;
		default:
			return -1;
		}
	}

	private static int addBmpInterval(int from, int to, @NotNull int[] pts, int ptCount) {
		if (to < 128 || from > 0xFFFF) {
			return ptCount;
		}
		int lo = from < 128 ? 128 : from;
		int hi = to > 0xFFFF ? 0xFFFF : to;
		if (lo > 128) {
			if (ptCount >= pts.length) {
				return -1;
			}
			pts[ptCount++] = lo;
		}
		if (hi < 0xFFFF) {
			if (ptCount >= pts.length) {
				return -1;
			}
			pts[ptCount++] = hi + 1;
		}
		return ptCount;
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
