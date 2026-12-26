/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Internal runtime support: proves which lexer token types always match one
 * fixed multi-character literal.
 *
 * <p>A token type {@code T} gets a literal only when every condition below
 * holds:</p>
 * <ul>
 *   <li>exactly one lexer rule produces {@code T}, and no
 *       {@link LexerTypeAction} anywhere in the ATN targets {@code T};</li>
 *   <li>the rule's ATN body is a single deterministic chain. Every state on the
 *       path from the {@link RuleStartState} to its {@link RuleStopState} has
 *       exactly one outgoing transition, and that transition is an epsilon, an
 *       {@link AtomTransition}, or a text-neutral lexer command
 *       ({@code channel}, {@code mode}, {@code pushMode}, {@code popMode}).
 *       Set transitions (including {@code caseInsensitive} folding),
 *       alternatives, loops, predicates, rule references, and the {@code type},
 *       {@code more}, {@code skip} and custom commands all disqualify the
 *       rule;</li>
 *   <li>the literal has at least two characters, and every character is a BMP
 *       non-surrogate ({@code 0x0000..0xFFFF} excluding
 *       {@code 0xD800..0xDFFF}), so {@code literal.length()} equals the token's
 *       code-point length {@code stop - start + 1}.</li>
 * </ul>
 *
 * <p>A literal only supplies a candidate answer. Callers must still check the
 * actual input with a read-only comparison before returning it, which keeps the
 * shortcut sound under token mutation, {@code setText}, and custom actions.</p>
 *
 * <p>Package-private: the only public read path is
 * {@link ATN#getFixedLiteral(int)}, which caches {@link #build(ATN)} in the
 * shared ATN optimization registry.</p>
 */
final class FixedLiteralAnalyzer {
	/** Shared result for ATNs that carry no provable fixed literal. */
	static final String[] EMPTY = new String[0];

	/** Upper bound on token types indexed in the fixed-literal table. */
	private static final int MAX_FIXED_LITERAL_TYPE = 65535;

	private FixedLiteralAnalyzer() {
	}

	/**
	 * Builds the fixed-literal table of a lexer ATN.
	 *
	 * @param atn the lexer ATN to inspect
	 * @return an array indexed by token type, or {@link #EMPTY} when no token
	 * type qualifies; never mutated after it is returned
	 */
	@NotNull
	static String[] build(@NotNull ATN atn) {
		RuleStartState[] starts = atn.ruleToStartState;
		int[] ruleToTokenType = atn.ruleToTokenType;
		if (atn.grammarType != ATNType.LEXER || starts == null || ruleToTokenType == null) {
			return EMPTY;
		}
		int ruleCount = Math.min(starts.length, ruleToTokenType.length);
		int maxType = maxTokenType(ruleToTokenType, ruleCount);
		if (maxType <= 0) {
			return EMPTY;
		}
		boolean[] ambiguous = ambiguousTypes(atn.lexerActions, ruleToTokenType, ruleCount, maxType);
		String[] literals = null;
		int stepLimit = atn.states.size();
		for (int r = 0; r < ruleCount; r++) {
			int type = ruleToTokenType[r];
			if (type <= 0 || type > maxType || ambiguous[type] || starts[r] == null) {
				continue;
			}
			String literal = literalOfRule(starts[r], atn.lexerActions, stepLimit);
			if (literal != null) {
				if (literals == null) {
					literals = new String[maxType + 1];
				}
				literals[type] = literal;
			}
		}
		return literals != null ? literals : EMPTY;
	}

	private static int maxTokenType(@NotNull int[] ruleToTokenType, int ruleCount) {
		int maxType = 0;
		for (int r = 0; r < ruleCount; r++) {
			int type = ruleToTokenType[r];
			if (type > maxType && type <= MAX_FIXED_LITERAL_TYPE) {
				maxType = type;
			}
		}
		return maxType;
	}

	/**
	 * Marks token types produced by more than one rule, or targeted by any
	 * {@code -> type(T)} command, as ambiguous.
	 */
	@NotNull
	private static boolean[] ambiguousTypes(@Nullable LexerAction[] actions, @NotNull int[] ruleToTokenType,
											int ruleCount, int maxType)
	{
		boolean[] seen = new boolean[maxType + 1];
		boolean[] ambiguous = new boolean[maxType + 1];
		for (int r = 0; r < ruleCount; r++) {
			int type = ruleToTokenType[r];
			if (type > 0 && type <= maxType) {
				if (seen[type]) {
					ambiguous[type] = true;
				}
				else {
					seen[type] = true;
				}
			}
		}
		if (actions != null) {
			for (LexerAction action : actions) {
				LexerAction unwrapped = action;
				while (unwrapped instanceof LexerIndexedCustomAction) {
					unwrapped = ((LexerIndexedCustomAction) unwrapped).getAction();
				}
				if (unwrapped instanceof LexerTypeAction) {
					int target = ((LexerTypeAction) unwrapped).getType();
					if (target > 0 && target <= maxType) {
						ambiguous[target] = true;
					}
				}
			}
		}
		return ambiguous;
	}

	/**
	 * Walks the single deterministic chain of {@code start}, returning the
	 * matched literal, or {@code null} when the rule does not qualify.
	 */
	@Nullable
	static String literalOfRule(@NotNull RuleStartState start, @Nullable LexerAction[] actions, int stepLimit) {
		StringBuilder text = new StringBuilder();
		ATNState state = start;
		for (int steps = 0; steps <= stepLimit; steps++) {
			if (state == null) {
				return null;
			}
			if (state instanceof RuleStopState) {
				if (start.stopState != null && state != start.stopState) {
					return null;
				}
				return text.length() >= 2 ? text.toString() : null;
			}
			if (state.getNumberOfOptimizedTransitions() != 1) {
				return null;
			}
			Transition t = state.getOptimizedTransition(0);
			if (t instanceof AtomTransition) {
				int c = ((AtomTransition) t).label;
				if (c < 0 || c > 0xFFFF || (c >= 0xD800 && c <= 0xDFFF)) {
					return null;
				}
				text.append((char) c);
			}
			else if (t instanceof ActionTransition) {
				if (!isTextNeutralCommand(actions, ((ActionTransition) t).actionIndex)) {
					return null;
				}
			}
			else if (!(t instanceof EpsilonTransition)) {
				return null;
			}
			state = t.target;
		}
		return null;
	}

	private static boolean isTextNeutralCommand(@Nullable LexerAction[] actions, int actionIndex) {
		if (actions == null || actionIndex < 0 || actionIndex >= actions.length || actions[actionIndex] == null) {
			return false;
		}
		// Identity comparisons instead of an enum switch avoid a synthetic
		// FixedLiteralAnalyzer$1 switch-map class.
		LexerActionType type = actions[actionIndex].getActionType();
		return type == LexerActionType.CHANNEL
			|| type == LexerActionType.MODE
			|| type == LexerActionType.PUSH_MODE
			|| type == LexerActionType.POP_MODE;
	}
}
