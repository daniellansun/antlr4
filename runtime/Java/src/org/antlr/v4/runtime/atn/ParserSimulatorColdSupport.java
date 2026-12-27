/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;

/**
 * Package-private cold diagnostics, static no-viable-alt construction, and
 * repeated-EOF cycle detection helpers extracted from {@link ParserATNSimulator}.
 */
final class ParserSimulatorColdSupport {

	private ParserSimulatorColdSupport() {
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
}
