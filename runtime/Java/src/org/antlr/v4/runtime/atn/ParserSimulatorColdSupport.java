/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;

/**
 * Package-private cold diagnostics, static no-viable-alt construction, flat
 * SLL-conflict full-context handoff, and repeated-EOF cycle detection helpers
 * extracted from {@link ParserATNSimulator}.
 */
final class ParserSimulatorColdSupport {

	private ParserSimulatorColdSupport() {
	}

	/**
	 * Out-of-line ({@code > 325 B FreqInlineSize}) full-context conflict handoff
	 * invoked when {@link FlatParserDfaTable#walkOrWarm} returns
	 * {@link FlatParserDfaTable#WALK_SLL_CONFLICT} or an {@code EF7} guard slot
	 * code ({@code <= -FlatParserDfaTable.GUARD_RETURN_BASE}) in
	 * {@link PredictionMode#LL} mode. Hosts the identity-checked {@code EF7}
	 * guard evaluation, fast {@link ShadowFullDFA} warm hit, cold LL
	 * escalation, and guard-failed live {@link DFAState} fallback so its
	 * {@code try/finally} handlers never inline into
	 * {@link ParserATNSimulator#execDFASllWarmMulti}.
	 *
	 * @param sim active parser simulator
	 * @param dfa decision DFA
	 * @param flat exact {@link FlatParserDfaTable} instance walked for this call
	 * @param input token stream positioned at the decision start index
	 * @param outerContext non-null outer rule context
	 * @param flatAlt conflict or guarded return code from {@link FlatParserDfaTable#walkOrWarm}
	 * @return final predicted alternative
	 */
	static int handleFlatSllConflict(@NotNull ParserATNSimulator sim,
									 @NotNull DFA dfa,
									 @Nullable FlatParserDfaTable flat,
									 @NotNull CommonTokenStream input,
									 @Nullable ParserRuleContext outerContext,
									 int flatAlt)
	{
		if (outerContext == null) {
			outerContext = ParserRuleContext.emptyContext();
		}
		if (!sim.userWantsCtxSensitive) {
			sim.userWantsCtxSensitive = true;
		}
		final int startIndex = input.index();
		if (sim.isBaseSimulator && !ParserATNSimulator.debug && !ParserATNSimulator.dfa_debug
				&& !sim.enable_global_context_dfa && !sim.reportAmbiguities
				&& !(sim.treat_sllk1_conflict_as_ambiguity && input.LA(1) == IntStream.EOF)
				&& dfa.s0full.get() == null && dfa.atnStartState instanceof DecisionState) {
			if (flat != null && flatAlt <= -FlatParserDfaTable.GUARD_RETURN_BASE
					&& sim.tail_call_preserves_sll
					&& !ReachComputation.needsContextSensitivityReport(sim)) {
				AtnOptRegistry reg = sim.atn.optRegistry;
				if (reg != null) {
					MultiHopContextGuard.FlatGuardSet gs = reg.getFlatParserGuardSet(dfa.decision);
					int slot = -flatAlt - FlatParserDfaTable.GUARD_RETURN_BASE;
					if (gs != null && gs.ownerToken == flat
							&& slot >= 0 && slot < gs.guards.length) {
						int guardAlt = gs.guards[slot].eval(sim, gs.invokingReturnStates, outerContext);
						if (guardAlt != ATN.INVALID_ALT_NUMBER) {
							return guardAlt;
						}
					}
				}
			}
			if (input.index() != startIndex) {
				input.seek(startIndex);
			}
			int fastAlt = tryFastFullContext(sim, dfa, input, startIndex, outerContext, false);
			if (fastAlt != ATN.INVALID_ALT_NUMBER) {
				return fastAlt;
			}
			return sim.adaptivePredictSlowAfterWarmShadow(dfa, input, outerContext, true, false, false);
		}
		// Guard failed (custom subclass, debug, global-context DFA, s0full != null, or reportAmbiguities):
		// replay through the live DFAState walker identically to execDFASllWarmSlow(kind == 1).
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			return sim.adaptivePredictSlowAfterWarmShadow(dfa, input, outerContext, false, false, false);
		}
		final int m = input.mark();
		final int idx = input.index();
		final DFA prevDfa = sim.dfa;
		sim.dfa = dfa;
		final byte poolMode = sim.enterPoolSession();
		ParserATNSimulator.PurePredicateMemo pushedMemo = null;
		try {
			if (sim.isBaseSimulator && !ParserATNSimulator.debug && !ParserATNSimulator.dfa_debug && sim.parser != null) {
				pushedMemo = sim.pushPredMemoFrame(idx);
			}
			return sim.execDFA(dfa, input, idx, outerContext, s0, false, outerContext);
		}
		finally {
			if (pushedMemo != null) {
				sim.popPredMemoFrame(pushedMemo);
			}
			sim.dfa = prevDfa;
			sim.exitPoolSession(poolMode);
			if (input.index() != idx) {
				input.seek(idx);
			}
			input.release(m);
		}
	}

	/**
	 * Attempts fast full-context LL resolution at {@code startIndex} without
	 * building a full-context ATN closure: first via post-SLL {@code F07-1Hop}
	 * ({@link ContextFollowAnalyzer#probeOnFullContext}) on non-precedence
	 * decisions with no {@code s0full}, then via a warm {@link ShadowFullDFA}
	 * probe when {@link ATN#shadowFullDfas} is initialized.
	 *
	 * @param sim active parser simulator
	 * @param dfa decision DFA
	 * @param input token stream positioned at {@code startIndex}
	 * @param startIndex token index where prediction began
	 * @param outerContext non-null outer rule context
	 * @param precedence whether {@code dfa} is a precedence decision DFA
	 * @return predicted alternative ({@code > 0}), or {@link ATN#INVALID_ALT_NUMBER}
	 *         on miss
	 */
	static int tryFastFullContext(@NotNull ParserATNSimulator sim,
								  @NotNull DFA dfa,
								  @NotNull TokenStream input,
								  int startIndex,
								  @NotNull ParserRuleContext outerContext,
								  boolean precedence)
	{
		if (!precedence && dfa.s0full.get() == null) {
			int ctxAlt = ContextFollowAnalyzer.probeOnFullContext(sim, dfa.decision, outerContext, input.LA(1));
			if (ctxAlt > 0) {
				return ctxAlt;
			}
		}
		if (sim.atn.shadowFullDfas != null) {
			final DFA prevDfa = sim.dfa;
			sim.dfa = dfa;
			try {
				int warmAlt = ShadowFullDFA.tryWarmPredict(sim, dfa, input, startIndex, outerContext, precedence);
				if (warmAlt != ATN.INVALID_ALT_NUMBER) {
					sim.publishStaticLl1Seeds();
					return warmAlt;
				}
			}
			finally {
				sim.dfa = prevDfa;
			}
		}
		return ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Resolves a cold full-context escalation from {@link ParserATNSimulator#execATN}
	 * when no {@code s0full} start state exists yet: first attempts the unified
	 * {@link #tryFastFullContext} path (post-SLL {@code F07-1Hop} and warm
	 * {@link ShadowFullDFA}), then falls back to transient full-context LL.
	 *
	 * @param sim active parser simulator
	 * @param dfa decision DFA
	 * @param input token stream positioned at {@code startIndex}
	 * @param startIndex token index where prediction began
	 * @param outerContext caller rule context, or {@code null}
	 * @param precedence whether {@code dfa} is a precedence decision DFA
	 * @return final predicted alternative
	 */
	static int execFastOrTransientFullContext(@NotNull ParserATNSimulator sim,
											  @NotNull DFA dfa,
											  @NotNull TokenStream input,
											  int startIndex,
											  @Nullable ParserRuleContext outerContext,
											  boolean precedence)
	{
		ParserRuleContext ctx = outerContext != null ? outerContext : ParserRuleContext.emptyContext();
		int fastAlt = tryFastFullContext(sim, dfa, input, startIndex, ctx, precedence);
		if (fastAlt != ATN.INVALID_ALT_NUMBER) {
			return fastAlt;
		}
		return sim.reachComputation().execTransientFullContextLL(dfa, input, startIndex, ctx, precedence);
	}

	@NotNull
	static NoViableAltException createStaticNoViableAlt(@NotNull ParserATNSimulator sim,
														@NotNull TokenStream input,
														int decision,
														@Nullable ParserRuleContext outerContext)
	{
		ATN atn = sim.atn;
		int idx = input.index();
		DFAState s0 = (decision >= 0 && decision < atn.decisionToDFA.length)
			? atn.decisionToDFA[decision].s0.get()
			: null;
		ATNConfigSet deadConfigs = s0 != null ? s0.configs : ATNConfigSet.EMPTY_READONLY;
		ParserRuleContext ctx = outerContext != null ? outerContext : ParserRuleContext.emptyContext();
		if (sim.isBaseSimulator) {
			ATNStaticSummary summary = atn.staticSummary;
			DecisionState ds = (summary != null && decision >= 0 && decision < atn.decisionToState.size())
				? atn.decisionToState.get(decision) : null;
			IntervalSet expected = ds != null ? summary.getStateNextTokens(ds.stateNumber) : IntervalSet.EMPTY_SET;
			return new NoViableAltException(sim.parser, input, input.get(idx), input.LT(1), deadConfigs, ctx, expected);
		}
		return sim.noViableAlt(input, ctx, deadConfigs, idx);
	}

	/**
	 * Cold repeated-EOF cycle detector extracted from {@link ParserATNSimulator}.
	 */
	static boolean repeatedEof(@NotNull ArrayList<DFAState> states,
							   @Nullable ArrayList<ParserRuleContext> contexts,
							   @NotNull DFAState state,
							   @Nullable ParserRuleContext ctx,
							   boolean useContext)
	{
		for (int i = 0; i < states.size(); i++) {
			if (useContext && contexts != null && contexts.get(i) != ctx) {
				continue;
			}
			DFAState seen = states.get(i);
			if (seen == state) {
				return true;
			}
			if (state.stateNumber < 0 && seen.stateNumber < 0 && seen.configs.equals(state.configs)) {
				return true;
			}
		}
		states.add(state);
		if (contexts != null) {
			contexts.add(useContext ? ctx : null);
		}
		return false;
	}

	/**
	 * Cold token-name formatter extracted from {@link ParserATNSimulator#getTokenName(int)}.
	 */
	@NotNull
	static String getTokenName(@Nullable Parser parser, int t) {
		if (t == Token.EOF) {
			return "EOF";
		}
		Vocabulary vocabulary = parser != null ? parser.getVocabulary() : VocabularyImpl.EMPTY_VOCABULARY;
		String displayName = vocabulary.getDisplayName(t);
		if (displayName.equals(Integer.toString(t))) {
			return displayName;
		}
		return displayName + "<" + t + ">";
	}

	/**
	 * Cold dead-end configuration dumper extracted from {@link ParserATNSimulator#dumpDeadEndConfigs}.
	 */
	static void dumpDeadEndConfigs(@NotNull ParserATNSimulator sim, @NotNull NoViableAltException nvae) {
		System.err.println("dead end configs: ");
		for (ATNConfig c : nvae.getDeadEndConfigs()) {
			String trans = "no edges";
			if (c.getState().getNumberOfOptimizedTransitions() > 0) {
				Transition t = c.getState().getOptimizedTransition(0);
				if (t instanceof AtomTransition) {
					AtomTransition at = (AtomTransition) t;
					trans = "Atom " + sim.getTokenName(at.label);
				}
				else if (t instanceof SetTransition) {
					SetTransition st = (SetTransition) t;
					boolean not = st instanceof NotSetTransition;
					trans = (not ? "~" : "") + "Set " + st.set.toString();
				}
			}
			System.err.println(c.toString(sim.parser, true) + ":" + trans);
		}
	}

	@NotNull
	static ATNConfigSet removeAllConfigsNotInRuleStopState(@NotNull ATNConfigSet configs,
														   PredictionContextCache contextCache)
	{
		if (PredictionMode.allConfigsInRuleStopStates(configs)) {
			return configs;
		}
		ATNConfigSet result = new ATNConfigSet(configs.size());
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig config = configs.get(i);
			if (!(config.getState() instanceof RuleStopState)) {
				continue;
			}
			result.add(config, contextCache);
		}
		return result;
	}

	@NotNull
	static BitSet evalSemanticContext(@NotNull ParserATNSimulator sim,
									  @NotNull DFAState.PredPrediction[] predPredictions,
									  ParserRuleContext outerContext,
									  boolean complete)
	{
		BitSet predictions = new BitSet();
		for (DFAState.PredPrediction pair : predPredictions) {
			if (pair.pred == SemanticContext.NONE) {
				predictions.set(pair.alt);
				if (!complete) {
					break;
				}
				continue;
			}

			boolean evaluatedResult = sim.evalSemanticContext(pair.pred, outerContext, pair.alt);
			if (ParserATNSimulator.debug || ParserATNSimulator.dfa_debug) {
				System.out.println("eval pred " + pair + "=" + evaluatedResult);
			}

			if (evaluatedResult) {
				if (ParserATNSimulator.debug || ParserATNSimulator.dfa_debug) {
					System.out.println("PREDICT " + pair.alt);
				}
				predictions.set(pair.alt);
				if (!complete) {
					break;
				}
			}
		}
		return predictions;
	}

	static int getUniqueAlt(@NotNull Collection<ATNConfig> configs) {
		if (configs instanceof ATNConfigSet) {
			ATNConfigSet set = (ATNConfigSet) configs;
			int n = set.size();
			if (n == 0) {
				return ATN.INVALID_ALT_NUMBER;
			}
			int alt = set.get(0).getAlt();
			for (int i = 1; i < n; i++) {
				if (set.get(i).getAlt() != alt) {
					return ATN.INVALID_ALT_NUMBER;
				}
			}
			return alt;
		}
		int alt = ATN.INVALID_ALT_NUMBER;
		for (ATNConfig c : configs) {
			if (alt == ATN.INVALID_ALT_NUMBER) {
				alt = c.getAlt();
			}
			else if (c.getAlt() != alt) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}
		return alt;
	}

	static boolean configWithAltAtStopState(@NotNull Collection<ATNConfig> configs, int alt) {
		for (ATNConfig c : configs) {
			if (c.getAlt() == alt && c.getState() instanceof RuleStopState) {
				return true;
			}
		}
		return false;
	}

	static void reportAttemptingFullContext(@NotNull ParserATNSimulator sim,
											@NotNull DFA dfa,
											@Nullable BitSet conflictingAlts,
											@NotNull SimulatorState conflictState,
											int startIndex,
											int stopIndex)
	{
		if (ParserATNSimulator.debug || ParserATNSimulator.retry_debug) {
			sim.logReport("reportAttemptingFullContext decision=" + dfa.decision + ":", startIndex, stopIndex, conflictState.s0.configs);
		}
		if (sim.parser != null) {
			sim.parser.getErrorListenerDispatch().reportAttemptingFullContext(sim.parser, dfa, startIndex, stopIndex, conflictingAlts, conflictState);
		}
	}

	static void reportContextSensitivity(@NotNull ParserATNSimulator sim,
										 @NotNull DFA dfa,
										 int prediction,
										 @NotNull SimulatorState acceptState,
										 int startIndex,
										 int stopIndex)
	{
		if (ParserATNSimulator.debug || ParserATNSimulator.retry_debug) {
			sim.logReport("reportContextSensitivity decision=" + dfa.decision + ":", startIndex, stopIndex, acceptState.s0.configs);
		}
		if (sim.parser != null) {
			sim.parser.getErrorListenerDispatch().reportContextSensitivity(sim.parser, dfa, startIndex, stopIndex, prediction, acceptState);
		}
	}

	static void reportAmbiguity(@NotNull ParserATNSimulator sim,
								@NotNull DFA dfa,
								DFAState D,
								int startIndex,
								int stopIndex,
								boolean exact,
								@NotNull BitSet ambigAlts,
								@NotNull ATNConfigSet configs)
	{
		if (ParserATNSimulator.debug || ParserATNSimulator.retry_debug) {
			sim.logReport("reportAmbiguity " + ambigAlts + ":", startIndex, stopIndex, configs);
		}
		if (sim.parser != null) {
			sim.parser.getErrorListenerDispatch().reportAmbiguity(sim.parser, dfa, startIndex, stopIndex, exact, ambigAlts, configs);
		}
	}
}
