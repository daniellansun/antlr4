/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

/**
 * Compiled binary decision tree over atomic
 * {@link org.antlr.v4.runtime.atn.SemanticContext.Predicate} operands (and
 * optionally mixed {@link org.antlr.v4.runtime.atn.SemanticContext.PrecedencePredicate}
 * operands) for predicated parser {@link DFAState} accept states.
 *
 * <p>Re-evaluates up to six context-independent ({@code !isCtxDependent})
 * atomic predicates at most once per decision (merging canonically equivalent
 * allow-listed pure predicates when a canonical ID mapper is supplied), prunes
 * redundant branches statically, caps total compiled nodes at {@code <= 63},
 * and answers both first-match ({@code needUnique == false}) and unique-match
 * ({@code needUnique == true}, returning {@code -1} on ambiguity) with zero
 * allocation. Stores no predicate booleans on the shared {@link DFAState}.</p>
 *
 * <p>For mixed precedence/semantic trees, precedence intervals are partitioned
 * across sorted {@code precThresholds} honoring ANTLR 4's exact polarity
 * ({@code p >= currentPrec}, where smaller {@code p} is stronger) and gated on
 * {@link Parser#_defaultPrecedence()} {@code >= 0}, returning
 * {@link #EVAL_BAIL} when a recognizer overrides {@code precpred} or is not a
 * {@link Parser}.</p>
 */
public final class PredDecisionTree {
	private static final int MAX_ATOMS = 6;
	private static final int MAX_NODES = 63;

	/**
	 * Sentinel returned by {@link #eval} on mixed-precedence trees when the
	 * recognizer is not a {@link Parser} or overrides {@code precpred}
	 * ({@link Parser#_defaultPrecedence()} {@code < 0}), instructing callers to
	 * fall back to general semantic-context evaluation.
	 *
	 * @since 4.13.2.25
	 */
	public static final int EVAL_BAIL = Integer.MIN_VALUE;

	@Nullable
	private final SemanticContext.Predicate test;
	@Nullable
	private final PredDecisionTree onTrue;
	@Nullable
	private final PredDecisionTree onFalse;
	@Nullable
	private final int[] precThresholds;
	@Nullable
	private final PredDecisionTree[] precRoots;
	private final int firstAlt;
	private final int uniqueAlt;
	private final boolean usesPureCse;

	/**
	 * Creates a predicate node or a leaf.
	 *
	 * <p>Precedence arrays are left null. {@code firstAlt} and
	 * {@code uniqueAlt} are the alternatives reported for a leaf.</p>
	 *
	 * @param test predicate tested at this node, or {@code null} for a leaf
	 * @param onTrue child taken when {@code test} is true, or {@code null}
	 * @param onFalse child taken when {@code test} is false, or {@code null}
	 * @param firstAlt first alternative stored on a leaf
	 * @param uniqueAlt unique alternative stored on a leaf
	 * @param usesPureCse {@code true} when the tree depends on pure-predicate
	 * commoning
	 */
	PredDecisionTree(@Nullable SemanticContext.Predicate test,
					 @Nullable PredDecisionTree onTrue,
					 @Nullable PredDecisionTree onFalse,
					 int firstAlt,
					 int uniqueAlt,
					 boolean usesPureCse)
	{
		this.test = test;
		this.onTrue = onTrue;
		this.onFalse = onFalse;
		this.precThresholds = null;
		this.precRoots = null;
		this.firstAlt = firstAlt;
		this.uniqueAlt = uniqueAlt;
		this.usesPureCse = usesPureCse;
	}

	/**
	 * Creates a precedence root with no predicate test.
	 *
	 * <p>{@code firstAlt} is {@code -1} and {@code uniqueAlt} is
	 * {@link ATN#INVALID_ALT_NUMBER}.</p>
	 *
	 * @param precThresholds ascending precedence bounds; not {@code null}
	 * @param precRoots tree selected for each bucket; not {@code null}
	 * @param usesPureCse {@code true} when a child depends on pure-predicate
	 * commoning
	 * @since 4.13.2.25
	 */
	PredDecisionTree(@NotNull int[] precThresholds,
					 @NotNull PredDecisionTree[] precRoots,
					 boolean usesPureCse)
	{
		this.test = null;
		this.onTrue = null;
		this.onFalse = null;
		this.precThresholds = precThresholds;
		this.precRoots = precRoots;
		this.firstAlt = -1;
		this.uniqueAlt = ATN.INVALID_ALT_NUMBER;
		this.usesPureCse = usesPureCse;
	}

	/**
	 * Returns {@code true} iff compilation merged canonically equivalent
	 * allow-listed predicates or reordered allow-listed pure atoms by
	 * frequency, requiring callers to verify that the active recognizer's
	 * {@code sempred}/{@code getSempredText} methods are unoverridden before
	 * executing this tree.
	 *
	 * @return {@code true} if this tree relies on allow-listed pure-predicate CSE
	 * @since 4.13.2.25
	 */
	public boolean usesPureCse() {
		return usesPureCse;
	}

	/**
	 * Attempts to compile {@code preds} into a {@link PredDecisionTree} without
	 * canonical predicate CSE. Returns {@code null} if {@code preds} has fewer
	 * than 2 entries, contains 0 context-independent atomic predicates, contains
	 * context-dependent or unsupported custom predicates, requires more than 6
	 * distinct atomic predicates, or exceeds the 63-node budget.
	 *
	 * @param preds accept-state predicate-to-alternative array
	 * @return compiled decision tree, or {@code null} if ineligible
	 */
	@Nullable
	public static PredDecisionTree compile(@NotNull DFAState.PredPrediction[] preds) {
		return compile(preds, null);
	}

	/**
	 * Attempts to compile {@code preds} into a {@link PredDecisionTree},
	 * optionally merging canonically equivalent allow-listed pure predicates
	 * via {@code canonicalIdMapper} (returning {@code > 0} for allow-listed
	 * pure predicates and {@code <= 0} otherwise).
	 *
	 * <p>Most-frequent-atom variable ordering is enabled strictly when every
	 * collected atomic predicate is allow-listed ({@code canonicalId > 0});
	 * otherwise exact grammar source discovery order is preserved.</p>
	 *
	 * @param preds accept-state predicate-to-alternative array
	 * @param canonicalIdMapper optional canonical ID mapper for allow-listed pure predicates
	 * @return compiled decision tree, or {@code null} if ineligible
	 * @since 4.13.2.25
	 */
	@Nullable
	public static PredDecisionTree compile(@NotNull DFAState.PredPrediction[] preds,
										   @Nullable ToIntFunction<SemanticContext.Predicate> canonicalIdMapper)
	{
		if (preds.length < 2) {
			return null;
		}
		CompileState state = new CompileState(canonicalIdMapper);
		for (int i = 0; i < preds.length; i++) {
			if (!state.collectAtoms(preds[i].pred)) {
				return null;
			}
		}
		int nAtoms = state.nAtoms;
		if (nAtoms == 0) {
			return null;
		}
		if (state.allPure) {
			state.sortAtomsByDescendingFreq();
		}
		boolean pureCse = state.mergedByCanon || state.reorderedByFreq;

		if (state.nPrec == 0) {
			return state.buildSubtree(preds, 0, 0, true, 0, pureCse);
		}

		int[] thresholds = state.sortedPrecThresholds();
		int m = thresholds.length;
		// Reserve 1 node for the root precedence-dispatch wrapper.
		state.nodeCount = 1;
		PredDecisionTree[] roots = new PredDecisionTree[m + 1];
		for (int bucket = 0; bucket <= m; bucket++) {
			boolean allFalse = (bucket == m);
			int minTrue = allFalse ? 0 : thresholds[bucket];
			PredDecisionTree root = state.buildSubtree(preds, 0, 0, allFalse, minTrue, pureCse);
			if (root == null) {
				return null;
			}
			roots[bucket] = root;
		}
		return new PredDecisionTree(thresholds, roots, pureCse);
	}

	/**
	 * Evaluates this compiled predicate decision tree with zero allocations.
	 *
	 * @param parser recognizer executing {@link Recognizer#sempred}
	 * @param ctx evaluation rule context
	 * @param needUnique {@code true} to distinguish unique match from multi-alt ambiguity
	 * @return winning alternative ({@code > 0}), {@link ATN#INVALID_ALT_NUMBER} ({@code 0})
	 *         if no alternative holds, {@code -1} when {@code needUnique} is {@code true}
	 *         and two or more distinct alternatives hold, or {@link #EVAL_BAIL} on a
	 *         mixed-precedence tree when default precedence evaluation is unavailable
	 */
	public int eval(@NotNull Recognizer<?, ?> parser, @Nullable RuleContext ctx, boolean needUnique) {
		PredDecisionTree node = this;
		if (node.precThresholds != null) {
			int prec;
			if (!(parser instanceof Parser) || (prec = ((Parser) parser)._defaultPrecedence()) < 0) {
				return EVAL_BAIL;
			}
			node = node.precRoots[selectPrecBucket(node.precThresholds, prec)];
		}
		if (!needUnique) {
			while (node.test != null && node.firstAlt < 0) {
				node = node.test.eval(parser, ctx) ? node.onTrue : node.onFalse;
			}
			return node.firstAlt;
		}
		while (node.test != null) {
			node = node.test.eval(parser, ctx) ? node.onTrue : node.onFalse;
		}
		return node.uniqueAlt;
	}

	/**
	 * Evaluates this compiled predicate decision tree using {@code atomEvaluator}
	 * to test each distinct atomic
	 * {@link org.antlr.v4.runtime.atn.SemanticContext.Predicate} against
	 * {@code parser}.
	 *
	 * <p>Allows {@link org.antlr.v4.runtime.atn.ParserATNSimulator} to consult
	 * its per-decision allow-list deduplication frame or cross-decision cache
	 * without bypassing the compiled decision tree.</p>
	 *
	 * @param parser active recognizer
	 * @param needUnique {@code true} to distinguish unique match from multi-alt ambiguity
	 * @param atomEvaluator predicate evaluator callback for atomic predicates
	 * @return winning alternative ({@code > 0}), {@link ATN#INVALID_ALT_NUMBER} ({@code 0}),
	 *         {@code -1} on ambiguity when {@code needUnique} is {@code true}, or
	 *         {@link #EVAL_BAIL} when mixed-precedence fast dispatch is unavailable
	 */
	public int eval(@NotNull Recognizer<?, ?> parser,
					boolean needUnique,
					@NotNull BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> atomEvaluator)
	{
		PredDecisionTree node = this;
		if (node.precThresholds != null) {
			int prec;
			if (!(parser instanceof Parser) || (prec = ((Parser) parser)._defaultPrecedence()) < 0) {
				return EVAL_BAIL;
			}
			node = node.precRoots[selectPrecBucket(node.precThresholds, prec)];
		}
		if (!needUnique) {
			while (node.test != null && node.firstAlt < 0) {
				node = atomEvaluator.test(parser, node.test) ? node.onTrue : node.onFalse;
			}
			return node.firstAlt;
		}
		while (node.test != null) {
			node = atomEvaluator.test(parser, node.test) ? node.onTrue : node.onFalse;
		}
		return node.uniqueAlt;
	}

	/**
	 * Returns the smallest bucket index {@code k} in {@code [0..thresholds.length]}
	 * such that {@code k == thresholds.length || prec <= thresholds[k]}.
	 * Under ANTLR 4's {@code p >= currentPrec} polarity, {@code thresholds[j] >= prec}
	 * holds iff {@code j >= k}.
	 *
	 * @param thresholds ascending precedence bounds
	 * @param prec precedence being classified
	 * @return the bucket index described above
	 * @since 4.13.2.25
	 */
	private static int selectPrecBucket(int[] thresholds, int prec) {
		int lo = 0;
		int hi = thresholds.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (prec > thresholds[mid]) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	/**
	 * Evaluates {@code sc} against a bit mask of atom truth values.
	 *
	 * <p>{@link SemanticContext#NONE} is true. A predicate is true when it
	 * equals {@code atoms[i]} for some {@code i < nAtoms} and bit {@code i}
	 * of {@code truthMask} is set. AND requires every operand, OR requires
	 * one operand, and any other context is false.</p>
	 *
	 * @param sc context to evaluate
	 * @param atoms atoms referenced by predicate bits
	 * @param nAtoms number of leading {@code atoms} entries that are valid
	 * @param truthMask bit {@code i} is the assumed value of {@code atoms[i]}
	 * @return the value of {@code sc} under that assignment
	 */
	static boolean evalUnderMask(SemanticContext sc,
								 SemanticContext.Predicate[] atoms,
								 int nAtoms,
								 int truthMask)
	{
		if (sc == SemanticContext.NONE) {
			return true;
		}
		if (sc instanceof SemanticContext.Predicate) {
			for (int i = 0; i < nAtoms; i++) {
				if (atoms[i].equals(sc)) {
					return (truthMask & (1 << i)) != 0;
				}
			}
			return false;
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!evalUnderMask(ops[i], atoms, nAtoms, truthMask)) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (evalUnderMask(ops[i], atoms, nAtoms, truthMask)) {
					return true;
				}
			}
			return false;
		}
		return false;
	}

	private static final class CompileState {
		@Nullable final ToIntFunction<SemanticContext.Predicate> canonicalIdMapper;
		final SemanticContext.Predicate[] atoms = new SemanticContext.Predicate[MAX_ATOMS];
		final int[] atomCanonIds = new int[MAX_ATOMS];
		final int[] atomFreq = new int[MAX_ATOMS];
		int nAtoms;
		boolean allPure;
		boolean mergedByCanon;
		boolean reorderedByFreq;

		int[] precBuf = new int[4];
		int nPrec;
		int nodeCount;
		final ArrayList<PredDecisionTree> leafCache = new ArrayList<PredDecisionTree>(8);

		CompileState(@Nullable ToIntFunction<SemanticContext.Predicate> canonicalIdMapper) {
			this.canonicalIdMapper = canonicalIdMapper;
			this.allPure = canonicalIdMapper != null;
		}

		boolean collectAtoms(@NotNull SemanticContext sc) {
			if (sc == SemanticContext.NONE) {
				return true;
			}
			if (sc instanceof SemanticContext.PrecedencePredicate) {
				return recordPrec(((SemanticContext.PrecedencePredicate) sc).precedence);
			}
			if (sc instanceof SemanticContext.Predicate) {
				SemanticContext.Predicate p = (SemanticContext.Predicate) sc;
				if (p.isCtxDependent) {
					return false;
				}
				int canonId = canonicalIdMapper != null ? canonicalIdMapper.applyAsInt(p) : 0;
				if (canonId <= 0) {
					allPure = false;
				}
				for (int i = 0; i < nAtoms; i++) {
					if (atoms[i].equals(p)) {
						atomFreq[i]++;
						return true;
					}
					if (canonId > 0 && atomCanonIds[i] == canonId) {
						atomFreq[i]++;
						mergedByCanon = true;
						return true;
					}
				}
				if (nAtoms >= MAX_ATOMS) {
					return false;
				}
				atoms[nAtoms] = p;
				atomCanonIds[nAtoms] = canonId;
				atomFreq[nAtoms] = 1;
				nAtoms++;
				return true;
			}
			if (sc instanceof SemanticContext.AND) {
				SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
				for (int i = 0; i < ops.length; i++) {
					if (!collectAtoms(ops[i])) {
						return false;
					}
				}
				return true;
			}
			if (sc instanceof SemanticContext.OR) {
				SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
				for (int i = 0; i < ops.length; i++) {
					if (!collectAtoms(ops[i])) {
						return false;
					}
				}
				return true;
			}
			return false;
		}

		private boolean recordPrec(int precedence) {
			for (int i = 0; i < nPrec; i++) {
				if (precBuf[i] == precedence) {
					return true;
				}
			}
			if (nPrec >= MAX_NODES) {
				return false;
			}
			if (nPrec == precBuf.length) {
				precBuf = Arrays.copyOf(precBuf, Math.min(precBuf.length << 1, MAX_NODES));
			}
			precBuf[nPrec++] = precedence;
			return true;
		}

		int[] sortedPrecThresholds() {
			int[] out = Arrays.copyOf(precBuf, nPrec);
			Arrays.sort(out);
			return out;
		}

		void sortAtomsByDescendingFreq() {
			// Stable insertion sort preserving source discovery order on ties.
			for (int i = 1; i < nAtoms; i++) {
				SemanticContext.Predicate keyAtom = atoms[i];
				int keyCanon = atomCanonIds[i];
				int keyFreq = atomFreq[i];
				int j = i - 1;
				while (j >= 0 && atomFreq[j] < keyFreq) {
					atoms[j + 1] = atoms[j];
					atomCanonIds[j + 1] = atomCanonIds[j];
					atomFreq[j + 1] = atomFreq[j];
					j--;
					reorderedByFreq = true;
				}
				atoms[j + 1] = keyAtom;
				atomCanonIds[j + 1] = keyCanon;
				atomFreq[j + 1] = keyFreq;
			}
		}

		@Nullable
		PredDecisionTree buildSubtree(DFAState.PredPrediction[] preds,
									  int idx,
									  int truthMask,
									  boolean precAllFalse,
									  int precMinTrue,
									  boolean pureCse)
		{
			if (idx == nAtoms) {
				int first = ATN.INVALID_ALT_NUMBER;
				int unique = ATN.INVALID_ALT_NUMBER;
				for (int i = 0; i < preds.length; i++) {
					if (evalCompiled(preds[i].pred, truthMask, precAllFalse, precMinTrue)) {
						int alt = preds[i].alt;
						if (first == ATN.INVALID_ALT_NUMBER) {
							first = alt;
							unique = alt;
						}
						else if (unique != alt) {
							unique = -1;
						}
					}
				}
				return internLeaf(first, unique, pureCse);
			}
			PredDecisionTree tBranch = buildSubtree(preds, idx + 1, truthMask | (1 << idx), precAllFalse, precMinTrue, pureCse);
			if (tBranch == null) {
				return null;
			}
			PredDecisionTree fBranch = buildSubtree(preds, idx + 1, truthMask, precAllFalse, precMinTrue, pureCse);
			if (fBranch == null) {
				return null;
			}
			if (tBranch == fBranch) {
				return tBranch;
			}
			if (nodeCount >= MAX_NODES) {
				return null;
			}
			nodeCount++;
			int commonFirst = (tBranch.firstAlt >= 0 && tBranch.firstAlt == fBranch.firstAlt)
				? tBranch.firstAlt : -1;
			return new PredDecisionTree(atoms[idx], tBranch, fBranch, commonFirst, ATN.INVALID_ALT_NUMBER, pureCse);
		}

		@Nullable
		private PredDecisionTree internLeaf(int first, int unique, boolean pureCse) {
			for (int i = 0, n = leafCache.size(); i < n; i++) {
				PredDecisionTree existing = leafCache.get(i);
				if (existing.firstAlt == first && existing.uniqueAlt == unique) {
					return existing;
				}
			}
			if (nodeCount >= MAX_NODES) {
				return null;
			}
			nodeCount++;
			PredDecisionTree leaf = new PredDecisionTree(null, null, null, first, unique, pureCse);
			leafCache.add(leaf);
			return leaf;
		}

		private boolean evalCompiled(SemanticContext sc, int truthMask, boolean precAllFalse, int precMinTrue) {
			if (sc == SemanticContext.NONE) {
				return true;
			}
			if (sc instanceof SemanticContext.PrecedencePredicate) {
				return !precAllFalse && ((SemanticContext.PrecedencePredicate) sc).precedence >= precMinTrue;
			}
			if (sc instanceof SemanticContext.Predicate) {
				SemanticContext.Predicate p = (SemanticContext.Predicate) sc;
				int canonId = canonicalIdMapper != null ? canonicalIdMapper.applyAsInt(p) : 0;
				for (int i = 0; i < nAtoms; i++) {
					if ((canonId > 0 && atomCanonIds[i] == canonId) || atoms[i].equals(p)) {
						return (truthMask & (1 << i)) != 0;
					}
				}
				return false;
			}
			if (sc instanceof SemanticContext.AND) {
				SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
				for (int i = 0; i < ops.length; i++) {
					if (!evalCompiled(ops[i], truthMask, precAllFalse, precMinTrue)) {
						return false;
					}
				}
				return true;
			}
			if (sc instanceof SemanticContext.OR) {
				SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
				for (int i = 0; i < ops.length; i++) {
					if (evalCompiled(ops[i], truthMask, precAllFalse, precMinTrue)) {
						return true;
					}
				}
				return false;
			}
			return false;
		}
	}
}
