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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.BiPredicate;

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
	 * Evaluates a context-independent {@link SemanticContext.Predicate} through
	 * {@code memo}, keying both per-decision memoization and (when top-level and
	 * eligible) the cross-decision token-index cache by canonical pure predicate
	 * ID. Never caches thrown exceptions.
	 */
	static boolean evalPureMemo(@NotNull ParserATNSimulator.PurePredicateMemo memo,
								@NotNull Recognizer<?, ?> parser,
								@NotNull SemanticContext.Predicate pred)
	{
		PredicateCseSupport.PredicateCseTable cse = memo.cseTable;
		if (cse == null) {
			cse = PredicateCseSupport.resolveForRecognizer(parser);
		}
		PredicateCseSupport.CrossDecisionPredCache cross = memo.parent == null ? memo.crossCache : null;
		if (cross != null && cross.isEvaluating()) {
			cross = null;
		}
		int canonicalId = cse.canonicalId(parser, pred);
		if (canonicalId <= 0) {
			if (cross != null) {
				cross.invalidate();
			}
			return pred.eval(parser, null);
		}
		final int[] keys = memo.keys;
		final byte[] vals = memo.vals;
		final int n = memo.count;
		for (int i = 0; i < n; i++) {
			if (keys[i] == canonicalId) {
				return vals[i] != 0;
			}
		}
		if (cross != null) {
			int hit = cross.lookup(canonicalId);
			if (hit >= 0) {
				boolean cached = hit != 0;
				if (n < ParserATNSimulator.PurePredicateMemo.CAPACITY) {
					keys[n] = canonicalId;
					vals[n] = (byte) hit;
					memo.count = n + 1;
				}
				return cached;
			}
		}
		boolean res = cross != null ? cross.evalUnderGuard(parser, pred) : pred.eval(parser, null);
		if (n < ParserATNSimulator.PurePredicateMemo.CAPACITY) {
			keys[n] = canonicalId;
			vals[n] = (byte) (res ? 1 : 0);
			memo.count = n + 1;
		}
		if (cross != null) {
			cross.store(canonicalId, res);
		}
		return res;
	}

	/**
	 * Evaluates a compiled {@link PredDecisionTree} on the warm SLL deferred
	 * fast path, verifying CSE subclass safety and consulting the sound
	 * cross-decision cache when eligible. Returns {@link PredDecisionTree#EVAL_BAIL}
	 * when the caller should fall back to linear predicate evaluation.
	 */
	static int evalPredTreeFast(@NotNull ParserATNSimulator sim,
								@NotNull PredDecisionTree tree,
								@Nullable TokenStream input,
								@Nullable ParserRuleContext outerContext,
								boolean needUnique)
	{
		Parser parser = sim.parser;
		if (parser == null) {
			return PredDecisionTree.EVAL_BAIL;
		}
		PredicateCseSupport.PredicateCseTable cse = PredicateCseSupport.resolveForSimulator(sim, input);
		if (tree.usesPureCse() && !cse.hasPurePreds) {
			return PredDecisionTree.EVAL_BAIL;
		}
		PredicateCseSupport.CrossDecisionPredCache cross = PredicateCseSupport.prepareCrossCache(sim, input, cse);
		return cross == null
			? tree.eval(parser, outerContext, needUnique)
			: tree.eval(parser, needUnique, cross);
	}

	/**
	 * Unified zero-allocation predicate evaluator for the base simulator.
	 * Uses a compiled {@link PredDecisionTree} whenever available and valid for
	 * the active recognizer, and consults {@code memo} and/or the sound
	 * {@code _input}-only cross-decision cache strictly for allow-listed
	 * context-independent predicates.
	 */
	static int evalPredicatesFast(@NotNull ParserATNSimulator sim,
								  @NotNull DFAState.PredPrediction[] predPredictions,
								  @Nullable PredDecisionTree tree,
								  @Nullable TokenStream input,
								  @Nullable ParserRuleContext outerContext,
								  boolean needUnique,
								  @Nullable ParserATNSimulator.PurePredicateMemo memo)
	{
		final Parser parser = sim.parser;
		final PredicateCseSupport.PredicateCseTable cse =
			parser != null ? PredicateCseSupport.resolveForSimulator(sim, input) : PredicateCseSupport.PredicateCseTable.DISABLED;
		final PredicateCseSupport.CrossDecisionPredCache cross =
			(memo == null || memo.parent == null)
				? PredicateCseSupport.prepareCrossCache(sim, input, cse)
				: null;
		final BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> atomEval;
		if (memo != null) {
			memo.bindCse(cse, cross);
			atomEval = memo;
		}
		else {
			atomEval = cross;
		}
		if (tree != null && parser != null && (!tree.usesPureCse() || cse.hasPurePreds)) {
			int res = (atomEval == null)
				? tree.eval(parser, outerContext, needUnique)
				: tree.eval(parser, needUnique, atomEval);
			if (res != PredDecisionTree.EVAL_BAIL) {
				return res;
			}
		}
		int matchedAlt = ATN.INVALID_ALT_NUMBER;
		for (int i = 0, n = predPredictions.length; i < n; i++) {
			DFAState.PredPrediction pair = predPredictions[i];
			if (pair.pred == SemanticContext.NONE
				|| evalWithAtomEval(parser, pair.pred, outerContext, atomEval, cross)) {
				if (!needUnique) {
					return pair.alt;
				}
				if (matchedAlt == ATN.INVALID_ALT_NUMBER) {
					matchedAlt = pair.alt;
				}
				else if (pair.alt != matchedAlt) {
					return -1;
				}
			}
		}
		return matchedAlt;
	}

	/**
	 * Evaluates {@code sc} consulting {@code atomEval} strictly for
	 * context-independent {@link SemanticContext.Predicate} leaves and
	 * invalidating {@code cross} if a context-dependent predicate executes.
	 */
	static boolean evalWithAtomEval(@Nullable Parser parser,
									@NotNull SemanticContext sc,
									@Nullable ParserRuleContext outerContext,
									@Nullable BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> atomEval,
									@Nullable PredicateCseSupport.CrossDecisionPredCache cross)
	{
		if (sc == SemanticContext.NONE) {
			return true;
		}
		if (atomEval == null || parser == null) {
			return sc.eval(parser, outerContext);
		}
		if (sc instanceof SemanticContext.Predicate) {
			SemanticContext.Predicate pred = (SemanticContext.Predicate) sc;
			if (pred.isCtxDependent) {
				if (cross != null) {
					cross.invalidate();
				}
				return pred.eval(parser, outerContext);
			}
			return atomEval.test(parser, pred);
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!evalWithAtomEval(parser, ops[i], outerContext, atomEval, cross)) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (evalWithAtomEval(parser, ops[i], outerContext, atomEval, cross)) {
					return true;
				}
			}
			return false;
		}
		return sc.eval(parser, outerContext);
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
		return evalWithAtomEval(parser, sc, outerContext, memo, memo != null && memo.parent == null ? memo.crossCache : null);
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

	/**
	 * Resolves a dead-end {@link SimulatorState} by recovering an alternative
	 * that dipped into outer context or reached a {@link RuleStopState}, using
	 * a zero-allocation ascending-alternative predicate path when eligible.
	 *
	 * @param sim active parser simulator
	 * @param input token stream
	 * @param startIndex decision start token index
	 * @param previous last viable simulator state before the dead end
	 * @return winning recovered alternative
	 */
	static int handleNoViableAlt(@NotNull ParserATNSimulator sim,
								 @NotNull TokenStream input,
								 int startIndex,
								 @NotNull SimulatorState previous)
	{
		if (previous.s0 != null) {
			ATNConfigSet configs = previous.s0.configs;
			ATNConfig[] arr = configs.elementsArray();
			int size = configs.size();
			long altMask = 0L;
			int minAlt = Integer.MAX_VALUE;
			int maxAlt = 0;
			int minUnpredicatedOuterAlt = Integer.MAX_VALUE;
			boolean hasHighAlt = false;
			int outerCount = 0;

			for (int i = 0; i < size; i++) {
				ATNConfig config = arr[i];
				if (isOuterConfig(config)) {
					int alt = config.getAlt();
					outerCount++;
					if (alt < minAlt) {
						minAlt = alt;
					}
					if (alt > maxAlt) {
						maxAlt = alt;
					}
					if (alt >= 0 && alt < 64) {
						altMask |= (1L << alt);
					}
					else {
						hasHighAlt = true;
					}
					if (config.getSemanticContext() == SemanticContext.NONE && alt < minUnpredicatedOuterAlt) {
						minUnpredicatedOuterAlt = alt;
					}
				}
			}

			if (outerCount > 0) {
				if ((!hasHighAlt && (altMask & (altMask - 1L)) == 0L) || !configs.hasSemanticContext()) {
					return minAlt;
				}
				if (isEligibleForZeroAllocFallback(sim, hasHighAlt, minAlt, maxAlt, outerCount)) {
					if (minUnpredicatedOuterAlt == minAlt) {
						return minAlt;
					}
					long candMask = minUnpredicatedOuterAlt < 64
						? (altMask & ((1L << minUnpredicatedOuterAlt) - 1L))
						: altMask;
					if (canEvalWithoutAbsorption(arr, size, candMask)) {
						int fallbackAlt = minUnpredicatedOuterAlt != Integer.MAX_VALUE
							? minUnpredicatedOuterAlt
							: minAlt;
						return evalPredicatedNoViableAltFast(sim, input, startIndex, previous, candMask, fallbackAlt);
					}
				}
				return evalPredicatedNoViableAltSlow(sim, input, startIndex, previous, arr, size, maxAlt);
			}
		}

		throw sim.noViableAlt(input, previous.outerContext,
			previous.s0 != null ? previous.s0.configs : new ATNConfigSet(), startIndex);
	}

	private static boolean isEligibleForZeroAllocFallback(ParserATNSimulator sim,
														  boolean hasHighAlt,
														  int minAlt,
														  int maxAlt,
														  int outerCount)
	{
		return sim.isBaseSimulator
			&& !ParserATNSimulator.debug
			&& !ParserATNSimulator.dfa_debug
			&& !hasHighAlt
			&& minAlt >= 1
			&& maxAlt < 64
			&& outerCount <= 64;
	}

	private static boolean isOuterConfig(ATNConfig config) {
		return config.getReachesIntoOuterContext() || config.getState() instanceof RuleStopState;
	}

	private static boolean canEvalWithoutAbsorption(ATNConfig[] arr, int size, long candMask) {
		for (long m = candMask; m != 0L; m &= (m - 1L)) {
			if (!isAltSafeWithoutAbsorption(arr, size, Long.numberOfTrailingZeros(m))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAltSafeWithoutAbsorption(ATNConfig[] arr, int size, int alt) {
		int distinctCount = 0;
		int distinctPrecCount = 0;
		boolean hasOperator = false;
		for (int i = 0; i < size; i++) {
			ATNConfig config = arr[i];
			if (config.getAlt() != alt || !isOuterConfig(config)) {
				continue;
			}
			SemanticContext sc = config.getSemanticContext();
			if (sc == null) {
				return false;
			}
			if (isDuplicatePredForAlt(arr, i, alt, sc)) {
				continue;
			}
			distinctCount++;
			if (sc instanceof SemanticContext.Operator) {
				hasOperator = true;
			}
			else if (sc instanceof SemanticContext.PrecedencePredicate) {
				distinctPrecCount++;
			}
			if ((hasOperator && distinctCount >= 2) || distinctPrecCount >= 2) {
				return false;
			}
		}
		return true;
	}

	private static boolean isDuplicatePredForAlt(ATNConfig[] arr, int limitIdx, int alt, SemanticContext sc) {
		for (int j = 0; j < limitIdx; j++) {
			ATNConfig prev = arr[j];
			if (prev.getAlt() == alt && isOuterConfig(prev)) {
				SemanticContext prevSc = prev.getSemanticContext();
				if (prevSc == sc || (prevSc != null && prevSc.equals(sc))) {
					return true;
				}
			}
		}
		return false;
	}

	private static int evalPredicatedNoViableAltFast(ParserATNSimulator sim,
													 TokenStream input,
													 int startIndex,
													 SimulatorState previous,
													 long candMask,
													 int fallbackAlt)
	{
		ATNConfigSet configs = previous.s0.configs;
		ATNConfig[] arr = configs.elementsArray();
		int size = configs.size();
		int stopIndex = input.index();
		try {
			input.seek(startIndex);
			for (long m = candMask; m != 0L; m &= (m - 1L)) {
				int alt = Long.numberOfTrailingZeros(m);
				if (evalAltPredicates(sim, arr, size, alt, previous.outerContext)) {
					return alt;
				}
			}
		}
		finally {
			input.seek(stopIndex);
		}
		return fallbackAlt;
	}

	private static boolean evalAltPredicates(ParserATNSimulator sim,
											 ATNConfig[] arr,
											 int size,
											 int alt,
											 ParserRuleContext outerContext)
	{
		for (int i = 0; i < size; i++) {
			ATNConfig config = arr[i];
			if (config.getAlt() != alt || !isOuterConfig(config)) {
				continue;
			}
			SemanticContext sc = config.getSemanticContext();
			if (isDuplicatePredForAlt(arr, i, alt, sc)) {
				continue;
			}
			if (sim.evalSemanticContext(sc, outerContext, alt)) {
				return true;
			}
		}
		return false;
	}

	private static int evalPredicatedNoViableAltSlow(ParserATNSimulator sim,
													 TokenStream input,
													 int startIndex,
													 SimulatorState previous,
													 ATNConfig[] arr,
													 int size,
													 int maxAlt)
	{
		BitSet alts = new BitSet(maxAlt + 1);
		ATNConfigSet filteredConfigs = new ATNConfigSet();
		for (int i = 0; i < size; i++) {
			ATNConfig config = arr[i];
			if (isOuterConfig(config)) {
				alts.set(config.getAlt());
				filteredConfigs.add(config);
			}
		}

		if (alts.cardinality() == 1) {
			return alts.nextSetBit(0);
		}

		SemanticContext[] altToPred = sim.getPredsForAmbigAlts(alts, filteredConfigs, maxAlt);
		if (altToPred != null) {
			DFAState.PredPrediction[] predicates = sim.getPredicatePredictions(alts, altToPred);
			if (predicates != null) {
				int stopIndex = input.index();
				try {
					input.seek(startIndex);
					BitSet filteredAlts = sim.evalSemanticContext(predicates, previous.outerContext, false);
					if (!filteredAlts.isEmpty()) {
						return filteredAlts.nextSetBit(0);
					}
				}
				finally {
					input.seek(stopIndex);
				}
			}
		}

		return alts.nextSetBit(0);
	}
}
