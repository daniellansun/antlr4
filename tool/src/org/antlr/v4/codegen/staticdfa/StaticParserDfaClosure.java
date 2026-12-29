/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private bounded context-tainted SLL closure and reachability helper
 * for {@link StaticParserDfaBuilder} and {@link StaticPrecedenceDfaBuilder}
 * ({@code EF9}).
 *
 * <p>Implements iterative-deepening context widening (tainting configurations
 * that exceed {@code MAX_EXACT_DEPTH}), exact {@code RuleStopState} return-pop
 * and outer-FOLLOW handling, {@code StarLoopEntryState} loopback suppression,
 * Pass-2 precedence filter elimination, and active-token extraction while
 * bailing conservatively on semantic predicates or unevaluable precedence
 * predicates.</p>
 */
final class StaticParserDfaClosure {

	static final int MAX_EXACT_DEPTH = 4;
	static final int VISIT_BUDGET = 2_000_000;

	private StaticParserDfaClosure() {
	}

	private static final class VisitKey {
		final ATNConfig config;
		final int depthClass;
		final boolean reachesOuter;
		final boolean suppressed;
		final boolean collectPreds;
		final int hash;

		VisitKey(ATNConfig config, int depthClass, boolean reachesOuter, boolean suppressed, boolean collectPreds) {
			this.config = config;
			this.depthClass = depthClass;
			this.reachesOuter = reachesOuter;
			this.suppressed = suppressed;
			this.collectPreds = collectPreds;
			int h = config.hashCode();
			h = 31 * h + depthClass;
			h = 31 * h + (reachesOuter ? 1 : 0);
			h = 31 * h + (suppressed ? 2 : 0);
			h = 31 * h + (collectPreds ? 4 : 0);
			this.hash = h;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof VisitKey)) return false;
			VisitKey o = (VisitKey) obj;
			return hash == o.hash
				&& depthClass == o.depthClass
				&& reachesOuter == o.reachesOuter
				&& suppressed == o.suppressed
				&& collectPreds == o.collectPreds
				&& config.equals(o.config);
		}
	}

	static StaticParserDfaBuilder.TaintedState computeStartState(ATN atn,
																 DecisionState ds,
																 boolean isPrecedence,
																 int precCutoff,
																 int decisionRuleIndex,
																 StaticParserDfaBuilder.WorkBudget budget)
	{
		ATNConfigSet exact = new ATNConfigSet();
		ATNConfigSet widened = new ATNConfigSet();
		boolean[] flags = new boolean[3]; // [0]=hasPred, [1]=widened, [2]=dipsOuter
		Set<VisitKey> visitedExact = new HashSet<VisitKey>();
		Set<VisitKey> visitedWidened = new HashSet<VisitKey>();
		int nAlts = ds.getNumberOfTransitions();
		for (int i = 0; i < nAlts; i++) {
			ATNState target = ds.transition(i).target;
			ATNConfig c = ATNConfig.create(target, i + 1, PredictionContext.EMPTY_LOCAL);
			closure(atn, c, exact, widened, visitedExact, visitedWidened,
				0, 0, false, isPrecedence, precCutoff, decisionRuleIndex, true, flags, budget);
			if (flags[0] || budget.exhausted) {
				return null;
			}
		}
		if (isPrecedence) {
			if (flags[1]) {
				// Do not attempt precedence filter elimination over widened start configs.
				return null;
			}
			exact = applyPrecedenceFilter(exact);
		}
		return new StaticParserDfaBuilder.TaintedState(exact.clone(true), widened.clone(true), flags[0], flags[1], flags[2]);
	}

	/**
	 * Replicates {@code ParserATNSimulator.applyPrecedenceFilterInto} Pass 2:
	 * eliminates any non-suppressed {@code alt > 1} configuration whose
	 * {@code (stateNumber, context)} matches a surviving {@code alt == 1}
	 * configuration.
	 */
	private static ATNConfigSet applyPrecedenceFilter(ATNConfigSet configs) {
		Map<Integer, PredictionContext> statesFromAlt1 = new HashMap<Integer, PredictionContext>();
		ATNConfigSet filtered = new ATNConfigSet();
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getAlt() == 1) {
				statesFromAlt1.put(Integer.valueOf(c.getState().stateNumber), c.getContext());
				filtered.add(c);
			}
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getAlt() == 1) {
				continue;
			}
			if (!c.isPrecedenceFilterSuppressed()) {
				PredictionContext alt1Ctx = statesFromAlt1.get(Integer.valueOf(c.getState().stateNumber));
				if (alt1Ctx != null && alt1Ctx.equals(c.getContext())) {
					continue;
				}
			}
			filtered.add(c);
		}
		return filtered;
	}

	static StaticParserDfaBuilder.TaintedState computeReachState(ATN atn,
																 StaticParserDfaBuilder.TaintedState src,
																 int tok,
																 boolean isPrecedence,
																 int precCutoff,
																 int decisionRuleIndex,
																 StaticParserDfaBuilder.WorkBudget budget)
	{
		ATNConfigSet exact = new ATNConfigSet();
		ATNConfigSet widened = new ATNConfigSet();
		boolean[] flags = new boolean[3]; // [0]=hasPred, [1]=widened, [2]=dipsOuter
		flags[1] = src.hasWideningTaint;
		flags[2] = src.dipsIntoOuterContext;
		Set<VisitKey> visitedExact = new HashSet<VisitKey>();
		Set<VisitKey> visitedWidened = new HashSet<VisitKey>();

		stepConfigSet(atn, src.exactConfigs, tok, false, exact, widened,
			visitedExact, visitedWidened, isPrecedence, precCutoff, decisionRuleIndex, flags, budget);
		if (flags[0] || budget.exhausted) {
			return null;
		}
		stepConfigSet(atn, src.widenedConfigs, tok, true, exact, widened,
			visitedExact, visitedWidened, isPrecedence, precCutoff, decisionRuleIndex, flags, budget);
		if (flags[0] || budget.exhausted) {
			return null;
		}
		if (exact.isEmpty() && widened.isEmpty()) {
			return null;
		}
		return new StaticParserDfaBuilder.TaintedState(exact.clone(true), widened.clone(true), flags[0], flags[1], flags[2]);
	}

	private static void stepConfigSet(ATN atn, ATNConfigSet src, int tok, boolean isWidened,
									  ATNConfigSet exactOut, ATNConfigSet widenedOut,
									  Set<VisitKey> visitedExact, Set<VisitKey> visitedWidened,
									  boolean isPrecedence, int precCutoff, int decisionRuleIndex,
									  boolean[] flags, StaticParserDfaBuilder.WorkBudget budget)
	{
		for (int i = 0, n = src.size(); i < n; i++) {
			ATNConfig c = src.get(i);
			ATNState s = c.getState();
			if (s instanceof RuleStopState) {
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (t.isEpsilon()) continue;
				if (t.matches(tok, 1, atn.maxTokenType)) {
					ATNConfig next = copyConfig(t.target, c, c.getContext());
					// ReachComputation calls closure with collectPredicates == false
					closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
						0, 0, isWidened, isPrecedence, precCutoff, decisionRuleIndex, false, flags, budget);
					if (flags[0] || budget.exhausted) {
						return;
					}
				}
			}
		}
	}

	private static ATNConfig copyConfig(ATNState target, ATNConfig from, PredictionContext ctx) {
		ATNConfig next = ATNConfig.create(target, from.getAlt(), ctx);
		if (from.getOuterContextDepth() > 0) {
			next.setOuterContextDepth(from.getOuterContextDepth());
		}
		if (from.isPrecedenceFilterSuppressed()) {
			next.setPrecedenceFilterSuppressed(true);
		}
		return next;
	}

	private static void closure(ATN atn,
								ATNConfig config,
								ATNConfigSet exactOut,
								ATNConfigSet widenedOut,
								Set<VisitKey> visitedExact,
								Set<VisitKey> visitedWidened,
								int depth,
								int ctxDepth,
								boolean isWidened,
								boolean isPrecedence,
								int precCutoff,
								int decisionRuleIndex,
								boolean collectPredicates,
								boolean[] flags,
								StaticParserDfaBuilder.WorkBudget budget)
	{
		if (++budget.visits > VISIT_BUDGET) {
			budget.exhausted = true;
			return;
		}
		if (ctxDepth > MAX_EXACT_DEPTH) {
			// Iterative-deepening context widening: widen context to EMPTY_LOCAL and taint,
			// preserving outerContextDepth and precedenceFilterSuppressed.
			isWidened = true;
			flags[1] = true;
			ctxDepth = 0;
			config = copyConfig(config.getState(), config, PredictionContext.EMPTY_LOCAL);
		}
		Set<VisitKey> vis = isWidened ? visitedWidened : visitedExact;
		int depthClass = depth < 0 ? -1 : (depth == 0 ? 0 : 1);
		if (!vis.add(new VisitKey(config, depthClass, config.getReachesIntoOuterContext(),
				config.isPrecedenceFilterSuppressed(), collectPredicates))) {
			return;
		}
		ATNState p = config.getState();
		if (p instanceof RuleStopState) {
			PredictionContext ctx = config.getContext();
			if (ctx != null && !ctx.isEmpty()) {
				boolean hasEmpty = false;
				for (int i = 0, sz = ctx.size(); i < sz; i++) {
					int retState = ctx.getReturnState(i);
					if (retState == PredictionContext.EMPTY_LOCAL_STATE_KEY
							|| retState == PredictionContext.EMPTY_FULL_STATE_KEY) {
						hasEmpty = true;
						continue;
					}
					ATNState rs = atn.states.get(retState);
					ATNConfig popped = copyConfig(rs, config, ctx.getParent(i));
					closure(atn, popped, exactOut, widenedOut, visitedExact, visitedWidened,
						depth - 1, Math.max(0, ctxDepth - 1), isWidened, isPrecedence, precCutoff,
						decisionRuleIndex, collectPredicates, flags, budget);
					if (flags[0] || budget.exhausted) return;
				}
				if (!hasEmpty) {
					return;
				}
				config = copyConfig(p, config, PredictionContext.EMPTY_LOCAL);
			}
			// Empty-context RuleStopState: retain when !onlyHasEpsilonTransitions() OR
			// !getReachesIntoOuterContext() (matching EpsilonClosure.closeRuleStop),
			// then exit via FOLLOW transitions.
			if (!p.onlyHasEpsilonTransitions() || !config.getReachesIntoOuterContext()) {
				if (isWidened) {
					widenedOut.add(config);
				}
				else {
					exactOut.add(config);
				}
			}
			int nt = p.getNumberOfTransitions();
			if (nt > 0) {
				flags[2] = true;
				int nextDepth = depth - 1;
				for (int k = 0; k < nt; k++) {
					Transition tr = p.transition(k);
					ATNConfig up = copyConfig(tr.target, config, PredictionContext.EMPTY_LOCAL);
					up.setOuterContextDepth(config.getOuterContextDepth() + 1);
					if (isPrecedence && tr instanceof EpsilonTransition
							&& ((EpsilonTransition) tr).outermostPrecedenceReturn() == decisionRuleIndex) {
						up.setPrecedenceFilterSuppressed(true);
					}
					closure(atn, up, exactOut, widenedOut, visitedExact, visitedWidened,
						nextDepth, ctxDepth, isWidened, isPrecedence, precCutoff,
						decisionRuleIndex, collectPredicates, flags, budget);
					if (flags[0] || budget.exhausted) return;
				}
			}
			return;
		}

		if (!p.onlyHasEpsilonTransitions()) {
			if (isWidened) {
				widenedOut.add(config);
			}
			else {
				exactOut.add(config);
			}
		}

		int startTransIdx = 0;
		if (p instanceof StarLoopEntryState
				&& ((StarLoopEntryState) p).precedenceRuleDecision
				&& config.getContext() != null
				&& !config.getContext().hasEmpty()) {
			StarLoopEntryState sle = (StarLoopEntryState) p;
			PredictionContext ctx = config.getContext();
			boolean allLoopback = true;
			for (int j = 0, sz = ctx.size(); j < sz; j++) {
				if (!sle.precedenceLoopbackStates.get(ctx.getReturnState(j))) {
					allLoopback = false;
					break;
				}
			}
			if (allLoopback) {
				startTransIdx = 1;
			}
		}

		int nt = p.getNumberOfTransitions();
		for (int i = startTransIdx; i < nt; i++) {
			Transition t = p.transition(i);
			switch (t.getSerializationType()) {
				case Transition.RULE: {
					RuleTransition rt = (RuleTransition) t;
					PredictionContext newCtx = config.getContext().getChild(rt.followState.stateNumber);
					ATNConfig next = copyConfig(t.target, config, newCtx);
					int nextDepth = depth < 0 ? depth : depth + 1;
					closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
						nextDepth, ctxDepth + 1, isWidened, isPrecedence, precCutoff,
						decisionRuleIndex, collectPredicates, flags, budget);
					break;
				}
				case Transition.PREDICATE:
					// Semantic predicate -> bail conservatively
					flags[0] = true;
					return;
				case Transition.PRECEDENCE: {
					PrecedencePredicateTransition pt = (PrecedencePredicateTransition) t;
					if (!collectPredicates || depth != 0) {
						// Matches EpsilonClosureColdOps: when !collectPredicates or !inContext (depth != 0),
						// PrecedencePredicateTransition acts as an unconditional epsilon transition.
						ATNConfig next = copyConfig(t.target, config, config.getContext());
						closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
							depth, ctxDepth, isWidened, isPrecedence, precCutoff,
							decisionRuleIndex, collectPredicates, flags, budget);
					}
					else if (isPrecedence && config.getAlt() == 1) {
						if (pt.precedence >= precCutoff) {
							ATNConfig next = copyConfig(t.target, config, config.getContext());
							closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
								depth, ctxDepth, isWidened, true, precCutoff,
								decisionRuleIndex, true, flags, budget);
						}
						// else pruned!
					}
					else {
						// Unevaluable in-context PrecedencePredicateTransition -> bail conservatively!
						flags[0] = true;
						return;
					}
					break;
				}
				case Transition.ACTION: {
					if (isPrecedence) {
						flags[0] = true;
						return;
					}
					ATNConfig next = copyConfig(t.target, config, config.getContext());
					closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
						depth, ctxDepth, isWidened, false, precCutoff,
						decisionRuleIndex, false, flags, budget);
					break;
				}
				case Transition.EPSILON: {
					ATNConfig next = copyConfig(t.target, config, config.getContext());
					closure(atn, next, exactOut, widenedOut, visitedExact, visitedWidened,
						depth, ctxDepth, isWidened, isPrecedence, precCutoff,
						decisionRuleIndex, collectPredicates, flags, budget);
					break;
				}
				default:
					break;
			}
			if (flags[0] || budget.exhausted) return;
		}
	}

	static BitSet collectActiveTokens(StaticParserDfaBuilder.TaintedState st, int maxTok) {
		BitSet bs = new BitSet(maxTok + 2);
		collectActiveFromSet(st.exactConfigs, maxTok, bs);
		collectActiveFromSet(st.widenedConfigs, maxTok, bs);
		return bs;
	}

	private static void collectActiveFromSet(ATNConfigSet set, int maxTok, BitSet out) {
		for (int i = 0, n = set.size(); i < n; i++) {
			ATNState s = set.get(i).getState();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (t.isEpsilon()) continue;
				if (t.getSerializationType() == Transition.WILDCARD) {
					out.set(2, maxTok + 2); // 1..maxTok shifted by +1 -> 2..maxTok+1
					continue;
				}
				if (t.getSerializationType() == Transition.NOT_SET) {
					IntervalSet excl = t.label();
					for (int tok = 1; tok <= maxTok; tok++) {
						if (excl == null || !excl.contains(tok)) {
							out.set(tok + 1);
						}
					}
					continue;
				}
				IntervalSet label = t.label();
				if (label != null) {
					List<Interval> ivs = label.getIntervals();
					for (int k = 0; k < ivs.size(); k++) {
						Interval iv = ivs.get(k);
						int lo = Math.max(Token.EOF, iv.a);
						int hi = Math.min(maxTok, iv.b);
						for (int tok = lo; tok <= hi; tok++) {
							if (tok == Token.EOF || tok >= Token.MIN_USER_TOKEN_TYPE) {
								out.set(tok + 1);
							}
						}
					}
				}
			}
		}
	}
}
