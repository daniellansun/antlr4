/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.function.BiPredicate;

/**
 * Compiled binary decision tree over atomic
 * {@link org.antlr.v4.runtime.atn.SemanticContext.Predicate} operands for
 * predicated parser {@link DFAState} accept states.
 *
 * <p>Re-evaluates up to four context-independent ({@code !isCtxDependent})
 * atomic predicates at most once per decision, prunes redundant branches
 * statically, and answers both first-match ({@code needUnique == false}) and
 * unique-match ({@code needUnique == true}, returning {@code -1} on ambiguity)
 * with zero allocation. Stores no predicate booleans on the shared
 * {@link DFAState} and does not claim that those atoms are pure.</p>
 */
public final class PredDecisionTree {
	private static final int MAX_ATOMS = 4;

	@Nullable
	private final SemanticContext.Predicate test;
	@Nullable
	private final PredDecisionTree onTrue;
	@Nullable
	private final PredDecisionTree onFalse;
	private final int firstAlt;
	private final int uniqueAlt;

	private PredDecisionTree(@Nullable SemanticContext.Predicate test,
							 @Nullable PredDecisionTree onTrue,
							 @Nullable PredDecisionTree onFalse,
							 int firstAlt,
							 int uniqueAlt)
	{
		this.test = test;
		this.onTrue = onTrue;
		this.onFalse = onFalse;
		this.firstAlt = firstAlt;
		this.uniqueAlt = uniqueAlt;
	}

	/**
	 * Attempts to compile {@code preds} into a {@link PredDecisionTree}.
	 * Returns {@code null} if {@code preds} has fewer than 2 entries, contains
	 * context-dependent or non-atomic predicates (such as precedence predicates),
	 * or uses more than 4 distinct atomic predicates.
	 */
	@Nullable
	public static PredDecisionTree compile(@NotNull DFAState.PredPrediction[] preds) {
		if (preds.length < 2) {
			return null;
		}
		SemanticContext.Predicate[] atoms = new SemanticContext.Predicate[MAX_ATOMS];
		int[] countRef = new int[1];
		for (int i = 0; i < preds.length; i++) {
			if (!collectAtoms(preds[i].pred, atoms, countRef)) {
				return null;
			}
		}
		int nAtoms = countRef[0];
		if (nAtoms == 0) {
			return null;
		}
		return buildNode(preds, atoms, nAtoms, 0, 0);
	}

	/**
	 * Evaluates this compiled predicate decision tree with zero allocations.
	 *
	 * @param parser recognizer executing {@link Recognizer#sempred}
	 * @param ctx evaluation rule context
	 * @param needUnique {@code true} to distinguish unique match from multi-alt ambiguity
	 * @return winning alternative ({@code > 0}), {@link ATN#INVALID_ALT_NUMBER} ({@code 0})
	 *         if no alternative holds, or {@code -1} when {@code needUnique} is {@code true}
	 *         and two or more distinct alternatives hold
	 */
	public int eval(@NotNull Recognizer<?, ?> parser, @Nullable RuleContext ctx, boolean needUnique) {
		PredDecisionTree node = this;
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
	 * its thread-local allow-list deduplication frame for allow-listed atoms
	 * without bypassing the compiled decision tree or storing mutable parser
	 * references on the frame.</p>
	 */
	public int eval(@NotNull Recognizer<?, ?> parser,
					boolean needUnique,
					@NotNull BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> atomEvaluator)
	{
		PredDecisionTree node = this;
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

	private static boolean collectAtoms(@NotNull SemanticContext sc,
										SemanticContext.Predicate[] atoms,
										int[] countRef)
	{
		if (sc == SemanticContext.NONE) {
			return true;
		}
		if (sc instanceof SemanticContext.Predicate) {
			SemanticContext.Predicate p = (SemanticContext.Predicate) sc;
			if (p.isCtxDependent) {
				return false;
			}
			int n = countRef[0];
			for (int i = 0; i < n; i++) {
				if (atoms[i].equals(p)) {
					return true;
				}
			}
			if (n >= MAX_ATOMS) {
				return false;
			}
			atoms[n] = p;
			countRef[0] = n + 1;
			return true;
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!collectAtoms(ops[i], atoms, countRef)) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!collectAtoms(ops[i], atoms, countRef)) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	private static PredDecisionTree buildNode(DFAState.PredPrediction[] preds,
											  SemanticContext.Predicate[] atoms,
											  int nAtoms,
											  int idx,
											  int truthMask)
	{
		if (idx == nAtoms) {
			int first = ATN.INVALID_ALT_NUMBER;
			int unique = ATN.INVALID_ALT_NUMBER;
			for (int i = 0; i < preds.length; i++) {
				if (evalUnderMask(preds[i].pred, atoms, nAtoms, truthMask)) {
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
			return new PredDecisionTree(null, null, null, first, unique);
		}
		PredDecisionTree tBranch = buildNode(preds, atoms, nAtoms, idx + 1, truthMask | (1 << idx));
		PredDecisionTree fBranch = buildNode(preds, atoms, nAtoms, idx + 1, truthMask);
		if (tBranch.test == null && fBranch.test == null
			&& tBranch.firstAlt == fBranch.firstAlt && tBranch.uniqueAlt == fBranch.uniqueAlt) {
			return tBranch;
		}
		int commonFirst = (tBranch.firstAlt >= 0 && tBranch.firstAlt == fBranch.firstAlt)
			? tBranch.firstAlt : -1;
		return new PredDecisionTree(atoms[idx], tBranch, fBranch, commonFirst, ATN.INVALID_ALT_NUMBER);
	}

	private static boolean evalUnderMask(SemanticContext sc,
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
}
