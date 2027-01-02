/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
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
			boolean completedOrHandedOff = false;
			try {
				DFAState raced = precDfa ? (startSynth != null ? startSynth.getTarget(prec) : null) : dfa.s0.get();
				if (raced != null) {
					completeIfEpoch(sf, flight, dfa, startEpoch, raced);
					completedOrHandedOff = true;
					return raced;
				}
				completedOrHandedOff = true;
			}
			finally {
				if (!completedOrHandedOff) {
					sf.complete(flight, null);
				}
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

	/**
	 * Cold start-state construction extracted from
	 * {@link ParserATNSimulator#computeStartState}.
	 */
	@NotNull
	static SimulatorState computeStartState(@NotNull ParserATNSimulator sim,
											@NotNull DFA dfa,
											ParserRuleContext globalContext,
											boolean useContext)
	{
		final boolean precDfa = dfa.isPrecedenceDfa();
		final int startEpoch = dfa.getClearEpoch();
		final DFAState startSynth = precDfa ? (useContext ? dfa.s0full.get() : dfa.s0.get()) : null;
		final int prec = precDfa ? sim.parser.getPrecedence() : -1;
		DFAState s0 = precDfa ? (startSynth != null ? startSynth.getTarget(prec) : null)
			: (useContext ? dfa.s0full.get() : dfa.s0.get());

		if (s0 != null) {
			if (!useContext) return new SimulatorState(globalContext, s0, useContext, globalContext);
			s0.setContextSensitive(sim.atn);
		}

		ColdEdgeSingleFlight sf = null;
		ColdEdgeSingleFlight.InFlight sfFlight = null;
		if (s0 == null && !useContext && globalContext != null && canSingleFlightSll(sim)) {
			sf = sim.atn.getOptRegistry().getOrCreateSingleFlight();
			Object sfTok = tryEnterParserStartSingleFlight(sim, sf, dfa, precDfa, prec, startEpoch, startSynth);
			if (sfTok instanceof DFAState) return new SimulatorState(globalContext, (DFAState) sfTok, false, globalContext);
			sfFlight = (ColdEdgeSingleFlight.InFlight) sfTok;
		}
		DFAState sfResult = null;
		try {
			@NotNull
			final ATNState p = dfa.atnStartState;

			int previousContext = 0;
			ParserRuleContext remainingGlobalContext = globalContext;
			PredictionContext initialContext = useContext ? PredictionContext.EMPTY_FULL : PredictionContext.EMPTY_LOCAL;
			PredictionContextCache contextCache = sim.obtainContextCache();
			if (useContext) {
				if (!sim.enable_global_context_dfa) {
					initialContext = buildFullContextInitial(sim, remainingGlobalContext, contextCache);
					previousContext = PredictionContext.EMPTY_FULL_STATE_KEY;
					remainingGlobalContext = null;
				}

				while (s0 != null && s0.isContextSensitive() && remainingGlobalContext != null) {
					DFAState next;
					remainingGlobalContext = sim.skipTailCalls(remainingGlobalContext);
					if (remainingGlobalContext.isEmpty()) {
						next = s0.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY);
						previousContext = PredictionContext.EMPTY_FULL_STATE_KEY;
						remainingGlobalContext = null;
					}
					else {
						previousContext = sim.getReturnState(remainingGlobalContext);
						next = s0.getContextTarget(previousContext);
						initialContext = initialContext.appendContext(previousContext, contextCache);
						remainingGlobalContext = remainingGlobalContext.getParent();
					}

					if (next == null) {
						break;
					}

					s0 = next;
				}
			}

			if (s0 != null && !s0.isContextSensitive()) {
				return new SimulatorState(globalContext, s0, useContext, remainingGlobalContext);
			}

			final int n = p.getNumberOfTransitions();
			final ParserATNSimulator.SimulatorScratch sc = sim.scratch();
			final ThreadScratchPool.ThreadScratch pool = sc.activePool;
			final RetainedConfigSet startHolder;
			if (pool != null) {
				if (pool.startConfigs == null) {
					pool.startConfigs = new RetainedConfigSet(false);
				}
				pool.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_START;
				startHolder = pool.startConfigs;
			}
			else {
				if (sc.retainedStartConfigs == null) {
					sc.retainedStartConfigs = new RetainedConfigSet(false);
				}
				startHolder = sc.retainedStartConfigs;
			}
			final ATNConfigSet startConfigs = startHolder.obtain(n);
			ATNConfigSet reachIntermediate = null;
			if (!sim.isBaseSimulator) {
				if (sc.retainedStartIntermediate == null) {
					sc.retainedStartIntermediate = new RetainedConfigSet(false);
				}
				reachIntermediate = sc.retainedStartIntermediate.obtain(n);
			}
			final boolean filterPrec = precDfa && sim.parser != null;
			try {
				ATNConfigSet configs = startConfigs;
				while (true) {
					boolean hasMoreContext = remainingGlobalContext != null;
					if (!hasMoreContext) {
						configs.setOutermostConfigSet(true);
					}

					if (sim.isBaseSimulator) {
						sim.epsilonClosure().closeStartTransitions(p, initialContext, configs, hasMoreContext, contextCache, filterPrec, globalContext);
					}
					else {
						reachIntermediate.clear();
						for (int ti = 0; ti < n; ti++) {
							ATNState target = p.transition(ti).target;
							reachIntermediate.add(ATNConfig.create(target, ti + 1, initialContext));
						}
						sim.closure(reachIntermediate, configs, true, hasMoreContext, contextCache, false);
					}
					boolean stepIntoGlobal = configs.getDipsIntoOuterContext();

					DFAState next;
					if (useContext && !sim.enable_global_context_dfa) {
						if (filterPrec) {
							configs = sim.filterStartPrecedence(configs, globalContext, contextCache);
						}
						s0 = sim.addDFAState(dfa, configs, contextCache);
						break;
					}
					else if (s0 == null) {
						if (!precDfa) {
							next = publishStartState(dfa, useContext, sim.addDFAState(dfa, configs, contextCache), startEpoch);
						}
						else {
							configs = sim.filterStartPrecedence(configs, globalContext, contextCache);
							next = sim.addDFAState(dfa, configs, contextCache);
							publishPrecedenceStartState(dfa, useContext, prec, next, startEpoch, startSynth);
						}
					}
					else {
						if (precDfa) {
							configs = sim.filterStartPrecedence(configs, globalContext, contextCache);
						}
						next = sim.addDFAState(dfa, configs, contextCache);
						s0.setContextTarget(previousContext, next);
					}

					s0 = next;
					if (!useContext || !stepIntoGlobal) {
						break;
					}
					next.setContextSensitive(sim.atn);
					startConfigs.clear();
					configs = startConfigs;
					remainingGlobalContext = sim.skipTailCalls(remainingGlobalContext);
					int nextContextElement = sim.getReturnState(remainingGlobalContext);
					if (remainingGlobalContext.isEmpty()) {
						remainingGlobalContext = null;
					}
					else {
						remainingGlobalContext = remainingGlobalContext.getParent();
					}
					if (nextContextElement != PredictionContext.EMPTY_FULL_STATE_KEY) {
						initialContext = initialContext.appendContext(nextContextElement, contextCache);
					}
					previousContext = nextContextElement;
				}
				sfResult = s0;
			}
			finally {
				startHolder.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
				if (sc.retainedStartIntermediate != null) {
					sc.retainedStartIntermediate.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
				}
				if (pool != null && pool.precedenceConfigs != null) {
					pool.precedenceConfigs.release();
				}
				if (sc.retainedPrecedenceConfigs != null) {
					sc.retainedPrecedenceConfigs.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
				}
			}
			return new SimulatorState(globalContext, s0, useContext, remainingGlobalContext);
		}
		finally {
			if (sfFlight != null) {
				completeIfEpoch(sf, sfFlight, dfa, startEpoch, sfResult);
			}
		}
	}

	/**
	 * O(D) bottom-up singleton stack construction for full-context prediction
	 * when {@code !enable_global_context_dfa}, avoiding O(D^2) chain copies.
	 */
	@NotNull
	static PredictionContext buildFullContextInitial(@NotNull ParserATNSimulator sim,
													 @Nullable ParserRuleContext remainingGlobalContext,
													 @NotNull PredictionContextCache contextCache)
	{
		PredictionContext initialContext = PredictionContext.EMPTY_FULL;
		if (remainingGlobalContext == null || remainingGlobalContext.isEmpty()) {
			return initialContext;
		}
		ParserATNSimulator.SimulatorScratch sc = sim.scratch();
		int[] initialStack = obtainStartReturnStack(sc);
		int[] stack = initialStack != null ? initialStack : new int[32];
		final boolean skipOptimizedTailCalls = sim.optimize_tail_calls;
		int depth = 0;
		while (remainingGlobalContext != null && !remainingGlobalContext.isEmpty()) {
			RuleTransition transition = (RuleTransition) sim.atn.getCachedState(remainingGlobalContext.invokingState).transition(0);
			remainingGlobalContext = remainingGlobalContext.getParent();
			if (skipOptimizedTailCalls && transition.tailCall && transition.optimizedTailCall) {
				continue;
			}
			if (depth == stack.length) {
				stack = Arrays.copyOf(stack, stack.length << 1);
			}
			stack[depth++] = transition.followState.stateNumber;
		}
		if (stack != initialStack) {
			storeStartReturnStack(sc, stack);
		}
		for (int i = depth - 1; i >= 0; i--) {
			initialContext = contextCache.getChild(initialContext, stack[i]);
		}
		return initialContext;
	}

	@Nullable
	private static int[] obtainStartReturnStack(@NotNull ParserATNSimulator.SimulatorScratch sc) {
		ThreadScratchPool.ThreadScratch pool = sc.activePool;
		if (pool == null) {
			return sc.startReturnStates;
		}
		pool.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_START_RET;
		return pool.startReturnStates;
	}

	private static void storeStartReturnStack(@NotNull ParserATNSimulator.SimulatorScratch sc, @NotNull int[] stack) {
		ThreadScratchPool.ThreadScratch pool = sc.activePool;
		if (pool != null) {
			pool.startReturnStates = stack;
		}
		else {
			sc.startReturnStates = stack;
		}
	}

	/**
	 * Cold precedence-filter loop extracted from
	 * {@link ParserATNSimulator#applyPrecedenceFilterInto}.
	 */
	static void applyPrecedenceFilterInto(@NotNull ParserATNSimulator sim,
										  @NotNull ATNConfigSet configs,
										  ParserRuleContext globalContext,
										  PredictionContextCache contextCache,
										  @NotNull ATNConfigSet configSet)
	{
		final int configCount = configs.size();
		ParserATNSimulator.SimulatorScratch sc = sim.scratch();
		ThreadScratchPool.ThreadScratch pool = sc.activePool;
		ClearableIntObjectHashMap<PredictionContext> statesFromAlt1;
		if (pool != null) {
			statesFromAlt1 = pool.precedenceAlt1;
			if (statesFromAlt1 == null) {
				statesFromAlt1 = new ClearableIntObjectHashMap<>();
				pool.precedenceAlt1 = statesFromAlt1;
				pool.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_PREC_ALT1;
			}
			else {
				pool.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_PREC_ALT1;
				statesFromAlt1.clear();
			}
		}
		else {
			statesFromAlt1 = sc.retainedPrecedenceAlt1;
			if (statesFromAlt1 == null) {
				statesFromAlt1 = new ClearableIntObjectHashMap<>();
				sc.retainedPrecedenceAlt1 = statesFromAlt1;
			}
			else {
				statesFromAlt1.clear();
			}
		}
		try {
			for (int i = 0; i < configCount; i++) {
				ATNConfig config = configs.get(i);
				if (config.getAlt() != 1) {
					continue;
				}

				SemanticContext updatedContext = ParserPredicateSupport.evalPrecedence(
					config.getSemanticContext(), sim.parser, globalContext);
				if (updatedContext == null) {
					continue;
				}

				statesFromAlt1.put(config.getState().stateNumber, config.getContext());
				if (updatedContext != config.getSemanticContext()) {
					configSet.add(config.transform(config.getState(), updatedContext, false), contextCache);
				}
				else {
					configSet.add(config, contextCache);
				}
			}

			for (int i = 0; i < configCount; i++) {
				ATNConfig config = configs.get(i);
				if (config.getAlt() == 1) {
					continue;
				}

				if (!config.isPrecedenceFilterSuppressed()) {
					PredictionContext context = statesFromAlt1.get(config.getState().stateNumber);
					if (context != null && context.equals(config.getContext())) {
						continue;
					}
				}

				configSet.add(config, contextCache);
			}
		}
		finally {
			statesFromAlt1.clear();
		}
	}

	/**
	 * Cold start-state snapshot lookup extracted from
	 * {@link ParserATNSimulator#getStartState}.
	 */
	@Nullable
	static SimulatorState getStartState(@NotNull ParserATNSimulator sim,
										@NotNull DFA dfa,
										@NotNull ParserRuleContext outerContext,
										boolean useContext)
	{
		if (!useContext) {
			if (dfa.isPrecedenceDfa()) {
				DFAState state = dfa.getPrecedenceStartState(sim.parser.getPrecedence(), false);
				return state == null ? null : new SimulatorState(outerContext, state, false, outerContext);
			}
			DFAState s0State = dfa.s0.get();
			return s0State == null ? null : new SimulatorState(outerContext, s0State, false, outerContext);
		}

		if (!sim.enable_global_context_dfa) {
			return null;
		}

		ParserRuleContext remainingContext = outerContext;
		assert outerContext != null;
		DFAState s0 = dfa.isPrecedenceDfa()
			? dfa.getPrecedenceStartState(sim.parser.getPrecedence(), true)
			: dfa.s0full.get();

		while (remainingContext != null && s0 != null && s0.isContextSensitive()) {
			remainingContext = sim.skipTailCalls(remainingContext);
			s0 = s0.getContextTarget(sim.getReturnState(remainingContext));
			if (remainingContext.isEmpty()) {
				assert s0 == null || !s0.isContextSensitive();
			}
			else {
				remainingContext = remainingContext.getParent();
			}
		}

		return s0 == null ? null : new SimulatorState(outerContext, s0, true, remainingContext);
	}

	/**
	 * Cold DFA state deduplication, conflict detection, predication, and
	 * publication extracted from {@link ParserATNSimulator#addDFAState}.
	 */
	@NotNull
	static DFAState addDFAState(@NotNull ParserATNSimulator sim,
								@NotNull DFA dfa,
								@NotNull ATNConfigSet configs,
								PredictionContextCache contextCache)
	{
		final boolean enableDfa = sim.enable_global_context_dfa || !configs.isOutermostConfigSet();
		DFAState proposed = null;
		if (enableDfa && !dfa.states.isEmpty()) {
			proposed = sim.createDFAState(dfa, configs);
			DFAState existing = dfa.states.get(proposed);
			if (existing != null) {
				return existing;
			}
		}

		if (!configs.isReadOnly()) {
			if (configs.getConflictInfo() == null
				&& configs.getUniqueAlt() == ATN.INVALID_ALT_NUMBER
				&& configs.size() > 1) {
				final boolean computeExact = enableDfa || sim.reportAmbiguities
					|| sim.predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION || !sim.isBaseSimulator;
				ConflictInfo detected = sim.conflictDetector().detect(configs, contextCache, computeExact);
				if (detected != null) {
					configs.setConflictInfo(detected);
					if (enableDfa && !dfa.states.isEmpty()) {
						if (proposed == null) {
							proposed = sim.createDFAState(dfa, configs);
						}
						DFAState existing = dfa.states.get(proposed);
						if (existing != null) {
							return existing;
						}
					}
				}
			}
			if (enableDfa) {
				configs.optimizeConfigs(sim);
			}
		}

		DFAState newState = (sim.isBaseSimulator && proposed != null && configs.isReadOnly())
			? proposed : sim.createDFAState(dfa, configs.clone(true));
		int predictedAlt = sim.isBaseSimulator && !configs.isEmpty() && configs.getUniqueAlt() != ATN.INVALID_ALT_NUMBER
			? configs.getUniqueAlt() : sim.getUniqueAlt(configs);
		if (predictedAlt != ATN.INVALID_ALT_NUMBER) {
			newState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(predictedAlt));
		}
		else if (configs.getConflictingAlts() != null) {
			newState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(newState.configs.getConflictingAlts().nextSetBit(0)));
		}

		if (newState.isAcceptState() && configs.hasSemanticContext()) {
			sim.predicateDFAState(newState, configs, sim.atn.getDecisionState(dfa.decision).getNumberOfTransitions());
		}

		if (!enableDfa) {
			return newState;
		}

		DFAState added = dfa.addState(newState);
		if (ParserATNSimulator.debug && added == newState) {
			System.out.println("adding new DFA state: " + newState);
		}
		return added;
	}
}
