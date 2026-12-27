/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Walker that dumps a {@link DFA} to a serialized edge list.
 */
public class DFASerializer {
	@NotNull
	private final DFA dfa;
	@NotNull
	private final Vocabulary vocabulary;
	/**
	 * Rule names used by {@link #getContextLabel(int)}, or {@code null} when
	 * context edges are labeled with state numbers only.
	 */
	@Nullable
	final String[] ruleNames;
	/**
	 * ATN used to resolve a context edge's rule, or {@code null} when rule
	 * names cannot be looked up.
	 */
	@Nullable
	final ATN atn;

	/**
	 * Builds a serializer from literal token names.
	 *
	 * @param dfa DFA to dump; not {@code null}
	 * @param tokenNames token names passed to
	 * {@link VocabularyImpl#fromTokenNames(String[])}; may be {@code null}
	 * @deprecated Use {@link #DFASerializer(DFA, Vocabulary)} instead.
	 */
	@Deprecated
	public DFASerializer(@NotNull DFA dfa, @Nullable String[] tokenNames) {
		this(dfa, VocabularyImpl.fromTokenNames(tokenNames), null, null);
	}

	/**
	 * Builds a serializer that labels symbol edges from {@code vocabulary}.
	 *
	 * @param dfa DFA to dump; not {@code null}
	 * @param vocabulary display names for edge symbols; not {@code null}
	 */
	public DFASerializer(@NotNull DFA dfa, @NotNull Vocabulary vocabulary) {
		this(dfa, vocabulary, null, null);
	}

	/**
	 * Builds a serializer from a recognizer's vocabulary, rule names, and ATN.
	 *
	 * <p>A null {@code parser} uses {@link VocabularyImpl#EMPTY_VOCABULARY}
	 * and stores no rule names or ATN.</p>
	 *
	 * @param dfa DFA to dump; not {@code null}
	 * @param parser source of the vocabulary, rule names, and ATN, or
	 * {@code null}
	 */
	public DFASerializer(@NotNull DFA dfa, @Nullable Recognizer<?, ?> parser) {
		this(dfa,
			 parser != null ? parser.getVocabulary() : VocabularyImpl.EMPTY_VOCABULARY,
			 parser != null ? parser.getRuleNames() : null,
			 parser != null ? parser.getATN() : null);
	}

	/**
	 * Builds a serializer from literal token names, rule names, and an ATN.
	 *
	 * @param dfa DFA to dump; not {@code null}
	 * @param tokenNames token names passed to
	 * {@link VocabularyImpl#fromTokenNames(String[])}; may be {@code null}
	 * @param ruleNames rule names for context-edge labels, or {@code null}
	 * @param atn ATN used to map a context state to a rule, or {@code null}
	 * @deprecated Use {@link #DFASerializer(DFA, Vocabulary, String[], ATN)} instead.
	 */
	@Deprecated
	public DFASerializer(@NotNull DFA dfa, @Nullable String[] tokenNames, @Nullable String[] ruleNames, @Nullable ATN atn) {
		this(dfa, VocabularyImpl.fromTokenNames(tokenNames), ruleNames, atn);
	}

	/**
	 * Builds a serializer that labels symbol edges from {@code vocabulary}
	 * and context edges from {@code ruleNames} and {@code atn}.
	 *
	 * @param dfa DFA to dump; not {@code null}
	 * @param vocabulary display names for edge symbols; not {@code null}
	 * @param ruleNames rule names for context-edge labels, or {@code null}
	 * @param atn ATN used to map a context state to a rule, or {@code null}
	 */
	public DFASerializer(@NotNull DFA dfa, @NotNull Vocabulary vocabulary, @Nullable String[] ruleNames, @Nullable ATN atn) {
		this.dfa = dfa;
		this.vocabulary = vocabulary;
		this.ruleNames = ruleNames;
		this.atn = atn;
	}

	/**
	 * Returns one line per edge, or {@code null} when the DFA has no start
	 * state or the text would be empty.
	 *
	 * <p>A symbol edge is written as {@code state-label->target}. A
	 * context-sensitive state also emits {@code state-ctx->target} lines.
	 * State text comes from {@link #getStateString(DFAState)}.</p>
	 *
	 * @return the serialized edges, or {@code null} when there is nothing
	 * to dump
	 */
	@Override
	public String toString() {
		if ( dfa.s0.get()==null ) return null;
		StringBuilder buf = new StringBuilder();

		if ( dfa.states!=null ) {
			List<DFAState> states = dfa.getStates();

			for (DFAState s : states) {
				Map<Integer, DFAState> edges = s.getEdgeMap();
				Map<Integer, DFAState> contextEdges = s.getContextEdgeMap();
				for (Map.Entry<Integer, DFAState> entry : edges.entrySet()) {
					if ((entry.getValue() == null || entry.getValue() == ATNSimulator.ERROR) && !s.isContextSymbol(entry.getKey())) {
						continue;
					}

					boolean contextSymbol = false;
					buf.append(getStateString(s)).append("-").append(getEdgeLabel(entry.getKey())).append("->");
					if (s.isContextSymbol(entry.getKey())) {
						buf.append("!");
						contextSymbol = true;
					}

					DFAState t = entry.getValue();
					if ( t!=null && t.stateNumber != Integer.MAX_VALUE ) {
						buf.append(getStateString(t)).append('\n');
					}
					else if (contextSymbol) {
						buf.append("ctx\n");
					}
				}

				if (s.isContextSensitive()) {
					for (Map.Entry<Integer, DFAState> entry : contextEdges.entrySet()) {
						buf.append(getStateString(s))
							.append("-")
							.append(getContextLabel(entry.getKey()))
							.append("->")
							.append(getStateString(entry.getValue()))
							.append("\n");
					}
				}
			}
		}
		String output = buf.toString();
		if ( output.length()==0 ) return null;
		//return Utils.sortLinesInString(output);
		return output;
	}

	/**
	 * Returns the label for context edge {@code i}.
	 *
	 * <p>{@link PredictionContext#EMPTY_FULL_STATE_KEY} is
	 * {@code ctx:EMPTY_FULL} and
	 * {@link PredictionContext#EMPTY_LOCAL_STATE_KEY} is
	 * {@code ctx:EMPTY_LOCAL}. Any other key is {@code ctx:} plus the
	 * number, with the rule name in parentheses when {@link #atn} and
	 * {@link #ruleNames} can resolve that state.</p>
	 *
	 * @param i invoking-state key of the context edge
	 * @return the context-edge label
	 */
	protected String getContextLabel(int i) {
		if (i == PredictionContext.EMPTY_FULL_STATE_KEY) {
			return "ctx:EMPTY_FULL";
		}
		else if (i == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
			return "ctx:EMPTY_LOCAL";
		}

		if (atn != null && i >= 0 && i < atn.states.size()) {
			ATNState state = atn.states.get(i);
			if (state != null) {
				int ruleIndex = state.ruleIndex;
				if (ruleNames != null && ruleIndex >= 0 && ruleIndex < ruleNames.length) {
					return "ctx:" + i + "(" + ruleNames[ruleIndex] + ")";
				}
			}
		}

		return "ctx:" + i;
	}

	/**
	 * Returns the vocabulary display name of symbol {@code i}.
	 *
	 * @param i edge symbol
	 * @return {@link Vocabulary#getDisplayName(int)} for {@code i}
	 */
	protected String getEdgeLabel(int i) {
		return vocabulary.getDisplayName(i);
	}

	/**
	 * Formats {@code s} for serialized DFA output.
	 *
	 * @param s DFA state to format
	 * @return formatted state label
	 * @since 4.13.2.25
	 */
	protected String getStateString(DFAState s) {
		if (s == ATNSimulator.ERROR) {
			return "ERROR";
		}

		int n = s.stateNumber;
		String stateStr = "s"+n;
		if ( s.isAcceptState() ) {
            if ( s.predicates!=null ) {
                stateStr = ":s"+n+"=>"+Arrays.toString(s.predicates);
            }
            else {
                stateStr = ":s"+n+"=>"+s.getPrediction();
            }
		}

		if ( s.isContextSensitive() ) {
			stateStr += "*";
			for (ATNConfig config : s.configs) {
				if (config.getReachesIntoOuterContext()) {
					stateStr += "*";
					break;
				}
			}
		}
		return stateStr;
	}
}
