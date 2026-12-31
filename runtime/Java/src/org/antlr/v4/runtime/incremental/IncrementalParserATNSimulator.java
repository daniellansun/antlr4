/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.BitSet;

/**
 * Opt-in {@link ParserATNSimulator} subclass enforcing Invariant {@code P-4}
 * (observable SLL vs. full-context LL physical caller-frame depth) with zero
 * edits to frozen {@link ParserATNSimulator} ({@code NG11}).
 *
 * <p>Sets {@code optimize_tail_calls = false} so full-context LL never
 * undercounts physical caller frames, enables {@link #snapshotStartState()} so
 * even warm cached {@code 0xFD} full-context DFA hits are observed cleanly, and
 * exposes {@link #getLastPoppedFrames()} after each {@code adaptivePredict}
 * invocation for propagation into {@link org.antlr.v4.runtime.tree.green.GreenCstBuilder}.</p>
 *
 * @since 4.13.2.25
 */
public final class IncrementalParserATNSimulator extends ParserATNSimulator {
	private boolean lastUsedFullContext;
	private int lastPoppedFrames;

	/**
	 * Creates an incremental simulator over {@code atn} with tail-call
	 * optimization and global-context DFA disabled so every full-context LL
	 * caller dependency is strictly observed ({@code P-4}).
	 *
	 * @param parser owning parser
	 * @param atn parser ATN
	 */
	public IncrementalParserATNSimulator(@Nullable Parser parser, @NotNull ATN atn) {
		super(parser, atn);
		this.optimize_tail_calls = false;
		this.enable_global_context_dfa = false;
	}

	/**
	 * Copies prediction mode and simulator configuration flags from {@code source}
	 * while preserving {@code optimize_tail_calls = false} and
	 * {@code enable_global_context_dfa = false} required by Invariant {@code P-4}.
	 *
	 * @param source original parser interpreter
	 */
	void copyConfigurationFrom(@NotNull ParserATNSimulator source) {
		setPredictionMode(source.getPredictionMode());
		this.force_global_context = source.force_global_context;
		this.always_try_local_context = source.always_try_local_context;
		this.enable_global_context_dfa = false;
		this.optimize_unique_closure = source.optimize_unique_closure;
		this.optimize_ll1 = source.optimize_ll1;
		this.tail_call_preserves_sll = source.tail_call_preserves_sll;
		this.treat_sllk1_conflict_as_ambiguity = source.treat_sllk1_conflict_as_ambiguity;
		this.reportAmbiguities = source.reportAmbiguities;
	}

	/**
	 * Returns whether direct {@code LL(1)} precedence switch dispatch is sound
	 * under this incremental simulator (which preserves {@link ParserATNSimulator}
	 * {@code SLL(1)} precedence semantics and never consults caller context).
	 *
	 * @return {@code true} when direct precedence dispatch is eligible
	 * @since 4.13.2.25
	 */
	public boolean isIncrementalDirectPrecEligible() {
		return getPredictionMode() != PredictionMode.LL_EXACT_AMBIG_DETECTION
			&& optimize_ll1
			&& always_try_local_context
			&& !force_global_context
			&& !reportAmbiguities
			&& !debug
			&& !dfa_debug;
	}

	/**
	 * Returns {@code true} if the most recent {@link #adaptivePredict} entered full-context LL.
	 *
	 * @return {@code true} when full-context LL was consulted
	 */
	public boolean wasLastPredictionFullContext() {
		return lastUsedFullContext;
	}

	/**
	 * Returns the conservative physical caller-frame depth consulted on the last
	 * prediction ({@code 0} when SLL-clean).
	 *
	 * @return required physical caller-frame depth
	 */
	public int getLastPoppedFrames() {
		return lastPoppedFrames;
	}

	@Override
	protected boolean snapshotStartState() {
		return true;
	}

	@Override
	public int adaptivePredict(@NotNull TokenStream input, int decision, @Nullable ParserRuleContext outerContext) {
		lastUsedFullContext = false;
		lastPoppedFrames = 0;
		return super.adaptivePredict(input, decision, outerContext);
	}

	@Override
	public int adaptivePredict(@NotNull TokenStream input,
							   int decision,
							   @Nullable ParserRuleContext outerContext,
							   boolean useContext)
	{
		lastUsedFullContext = useContext;
		lastPoppedFrames = useContext ? Math.max(1, countCallerDepth(outerContext)) : 0;
		return super.adaptivePredict(input, decision, outerContext, useContext);
	}

	@Override
	protected int execDFA(@NotNull DFA dfa,
						  @NotNull TokenStream input,
						  int startIndex,
						  @NotNull SimulatorState state)
	{
		if (state.useContext) {
			recordFullContext(state.outerContext);
		}
		return super.execDFA(dfa, input, startIndex, state);
	}

	@Override
	@NotNull
	protected SimulatorState computeStartState(DFA dfa, ParserRuleContext globalContext, boolean useContext) {
		SimulatorState state = super.computeStartState(dfa, globalContext, useContext);
		if (useContext || state.useContext) {
			recordFullContext(globalContext);
		}
		return state;
	}

	@Override
	protected void reportAttemptingFullContext(@NotNull DFA dfa,
											   @Nullable BitSet conflictingAlts,
											   @NotNull SimulatorState conflictState,
											   int startIndex,
											   int stopIndex)
	{
		recordFullContext(conflictState.outerContext);
		super.reportAttemptingFullContext(dfa, conflictingAlts, conflictState, startIndex, stopIndex);
	}

	private void recordFullContext(@Nullable ParserRuleContext outer) {
		lastUsedFullContext = true;
		// Conservatively mark all enclosing caller frames so execATN/computeReachSet
		// context pops beyond computeStartState are never undercounted (Invariant P-4).
		int needed = Math.max(1, countCallerDepth(outer));
		if (needed > lastPoppedFrames) {
			lastPoppedFrames = needed;
		}
	}

	private static int countCallerDepth(@Nullable RuleContext ctx) {
		int d = 0;
		RuleContext cur = ctx;
		while (cur != null && cur.parent != null) {
			d++;
			cur = cur.parent;
		}
		return d;
	}
}
