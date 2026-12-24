/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Package-private semantic and precedence predicate evaluation helpers
 * extracted from {@link ParserATNSimulator} to keep {@code ParserATNSimulator}
 * modular and its warm SLL leaves within HotSpot C2's {@code MaxInlineSize}
 * ({@code <= 35 B}) budget.
 */
final class ParserPredicateSupport {

	private ParserPredicateSupport() {
	}

	static SemanticContext evalPrecedence(@NotNull SemanticContext sc,
										  @Nullable Recognizer<?, ?> parser,
										  @Nullable RuleContext outerContext) {
		return sc == SemanticContext.NONE ? SemanticContext.NONE : sc.evalPrecedence(parser, outerContext);
	}

	/**
	 * Evaluates a warm SLL accept state's {@link DFAState#predicates} array
	 * directly when every visited entry is {@link SemanticContext#NONE} or an
	 * exact {@link SemanticContext.PrecedencePredicate}. Dispatches single-entry
	 * arrays to a {@code <= 35 B} leaf ({@link #evalSinglePrec}) and multi-entry
	 * arrays to {@link #evalPurePrecedenceMulti}.
	 *
	 * @param preds non-empty accept-state predicate array
	 * @param prec active parser precedence ({@code >= 0}, validated via
	 *             {@link Parser#_defaultPrecedence()})
	 * @param needUnique {@code true} when full-context failover, exact ambiguity
	 *                   reporting, or profiling requires a unique winning
	 *                   alternative across all entries
	 * @return the winning alternative ({@code >= 1}), or
	 *         {@link ATN#INVALID_ALT_NUMBER} ({@code 0}) to bail to full
	 *         predicate evaluation
	 */
	static int evalPurePrecedence(@NotNull DFAState.PredPrediction[] preds, int prec, boolean needUnique) {
		return preds.length == 1
			? evalSinglePrec(preds[0], prec)
			: evalPurePrecedenceMulti(preds, prec, needUnique);
	}

	private static int evalSinglePrec(@NotNull DFAState.PredPrediction pair, int prec) {
		SemanticContext pred = pair.pred;
		return (pred.getClass() == SemanticContext.PrecedencePredicate.class
				&& ((SemanticContext.PrecedencePredicate) pred).precedence >= prec)
			? pair.alt
			: ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Evaluates a multi-entry pure-precedence predicate array without allocating
	 * a {@link java.util.BitSet} or touching {@link Parser#precpred}.
	 *
	 * <p>When {@code needUnique} is {@code false}, returns the first matching
	 * alternative (matching {@link ParserATNSimulator#evalPredicatesFast} under
	 * non-complete evaluation). When {@code needUnique} is {@code true}, scans
	 * every entry and returns the winning alternative strictly when exactly one
	 * alternative matches and no non-precedence predicate is present.</p>
	 *
	 * @param preds predicate-to-alternative array
	 * @param prec active parser precedence ({@code >= 0})
	 * @param needUnique whether a unique winning alternative is required
	 * @return the winning alternative ({@code >= 1}), or
	 *         {@link ATN#INVALID_ALT_NUMBER} ({@code 0}) to bail out
	 */
	static int evalPurePrecedenceMulti(@NotNull DFAState.PredPrediction[] preds, int prec, boolean needUnique) {
		int matchedAlt = ATN.INVALID_ALT_NUMBER;
		for (int i = 0, n = preds.length; i < n; i++) {
			DFAState.PredPrediction pair = preds[i];
			SemanticContext pred = pair.pred;
			boolean ok;
			if (pred == SemanticContext.NONE) {
				ok = true;
			}
			else if (pred.getClass() == SemanticContext.PrecedencePredicate.class) {
				ok = ((SemanticContext.PrecedencePredicate) pred).precedence >= prec;
			}
			else {
				return ATN.INVALID_ALT_NUMBER;
			}
			if (ok) {
				if (!needUnique) {
					return pair.alt;
				}
				if (matchedAlt == ATN.INVALID_ALT_NUMBER) {
					matchedAlt = pair.alt;
				}
				else if (pair.alt != matchedAlt) {
					return ATN.INVALID_ALT_NUMBER;
				}
			}
		}
		return matchedAlt;
	}

	/**
	 * Returns {@code true} iff {@code sc} contains only context-independent
	 * predicates (no {@link SemanticContext.Predicate#isCtxDependent} atoms).
	 *
	 * @param sc semantic context tree to inspect
	 * @return {@code true} when {@code sc} is context-independent
	 */
	static boolean isContextIndependent(@NotNull SemanticContext sc) {
		if (sc == SemanticContext.NONE || sc instanceof SemanticContext.PrecedencePredicate) {
			return true;
		}
		if (sc instanceof SemanticContext.Predicate) {
			return !((SemanticContext.Predicate) sc).isCtxDependent;
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!isContextIndependent(ops[i])) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!isContextIndependent(ops[i])) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.Operator) {
			for (SemanticContext op : ((SemanticContext.Operator) sc).getOperands()) {
				if (!isContextIndependent(op)) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * Evaluates {@code sc} consulting the active {@link ParserATNSimulator.PurePredicateMemo}
	 * frame strictly for context-independent {@link SemanticContext.Predicate} leaves.
	 *
	 * @param parser active parser instance, or {@code null}
	 * @param sc semantic context to evaluate
	 * @param outerContext invoking rule context, or {@code null}
	 * @param memo active memo frame, or {@code null}
	 * @return semantic predicate evaluation outcome
	 */
	static boolean evalWithMemo(@Nullable Parser parser,
								@NotNull SemanticContext sc,
								@Nullable ParserRuleContext outerContext,
								@Nullable ParserATNSimulator.PurePredicateMemo memo)
	{
		if (sc == SemanticContext.NONE) {
			return true;
		}
		if (memo == null || parser == null) {
			return sc.eval(parser, outerContext);
		}
		if (sc instanceof SemanticContext.Predicate) {
			SemanticContext.Predicate pred = (SemanticContext.Predicate) sc;
			return pred.isCtxDependent ? pred.eval(parser, outerContext) : memo.eval(parser, pred);
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!evalWithMemo(parser, ops[i], outerContext, memo)) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (evalWithMemo(parser, ops[i], outerContext, memo)) {
					return true;
				}
			}
			return false;
		}
		return sc.eval(parser, outerContext);
	}

	/**
	 * Collects the per-alternative semantic predicate disjunction for the
	 * ambiguous alternatives in {@code configs}.
	 *
	 * @param ambigAlts conflicting alternative bitset
	 * @param configs ATN configuration set
	 * @param nalts highest alternative number
	 * @return array indexed by alternative, or {@code null} when no predicates exist
	 */
	@Nullable
	static SemanticContext[] getPredsForAmbigAlts(@NotNull BitSet ambigAlts,
												  @NotNull ATNConfigSet configs,
												  int nalts)
	{
		SemanticContext[] altToPred = new SemanticContext[nalts + 1];
		int n = altToPred.length;
		for (ATNConfig c : configs) {
			if (ambigAlts.get(c.getAlt())) {
				altToPred[c.getAlt()] = SemanticContext.or(altToPred[c.getAlt()], c.getSemanticContext());
			}
		}

		int nPredAlts = 0;
		for (int i = 0; i < n; i++) {
			if (altToPred[i] == null) {
				altToPred[i] = SemanticContext.NONE;
			}
			else if (altToPred[i] != SemanticContext.NONE) {
				nPredAlts++;
			}
		}

		return nPredAlts == 0 ? null : altToPred;
	}

	/**
	 * Converts an {@code altToPred} table into the ordered array of
	 * {@link DFAState.PredPrediction} entries stored on a predicated DFA accept
	 * state.
	 *
	 * @param ambigAlts conflicting alternative bitset, or {@code null}
	 * @param altToPred per-alternative semantic contexts
	 * @return ordered predicate predictions, or {@code null} when unpredicated
	 */
	@Nullable
	static DFAState.PredPrediction[] getPredicatePredictions(@Nullable BitSet ambigAlts,
															 @NotNull SemanticContext[] altToPred)
	{
		List<DFAState.PredPrediction> pairs = new ArrayList<>();
		boolean containsPredicate = false;
		for (int i = 1; i < altToPred.length; i++) {
			SemanticContext pred = altToPred[i];
			assert pred != null;
			if (ambigAlts != null && ambigAlts.get(i) && pred == SemanticContext.NONE) {
				pairs.add(new DFAState.PredPrediction(pred, i));
			}
			else if (pred != SemanticContext.NONE) {
				containsPredicate = true;
				pairs.add(new DFAState.PredPrediction(pred, i));
			}
		}
		return containsPredicate ? pairs.toArray(new DFAState.PredPrediction[0]) : null;
	}
}
