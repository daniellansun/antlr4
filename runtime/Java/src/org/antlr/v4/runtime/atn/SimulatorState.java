/* Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Immutable snapshot of DFA simulation position for
 * {@link ParserATNSimulator#execDFA} / {@link ParserATNSimulator#execATN}.
 *
 * <p>Each call to {@link ParserATNSimulator#getStartState} returns a fresh
 * instance. Callers (including {@link ProfilingATNSimulator} and
 * {@link DecisionEventInfo}) may retain the reference after prediction
 * returns.</p>
 *
 * @author Sam Harwell
 */
public class SimulatorState {
	/**
	 * Outer context supplied to prediction. A {@code null} constructor argument
	 * is stored as {@link ParserRuleContext#emptyContext()}.
	 */
	public final ParserRuleContext outerContext;

	/**
	 * DFA state at which simulation starts.
	 */
	public final DFAState s0;

	/**
	 * {@code true} when prediction is using full (LL) context rather than SLL.
	 */
	public final boolean useContext;

	/**
	 * Portion of {@link #outerContext} not yet consumed while walking the DFA.
	 */
	public final ParserRuleContext remainingOuterContext;

	/**
	 * Captures one DFA simulation position.
	 *
	 * @param outerContext invoking context; {@code null} is stored as
	 * {@link ParserRuleContext#emptyContext()}
	 * @param s0 DFA state where simulation starts
	 * @param useContext {@code true} for full-context prediction
	 * @param remainingOuterContext outer context still to be matched
	 */
	public SimulatorState(ParserRuleContext outerContext, @NotNull DFAState s0, boolean useContext, ParserRuleContext remainingOuterContext) {
		this.outerContext = outerContext != null ? outerContext : ParserRuleContext.emptyContext();
		this.s0 = s0;
		this.useContext = useContext;
		this.remainingOuterContext = remainingOuterContext;
	}
}
