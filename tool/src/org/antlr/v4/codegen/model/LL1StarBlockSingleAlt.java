/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** Output model node for single-alternative zero-or-more ({@code *}) LL(1) loops. */
public class LL1StarBlockSingleAlt extends LL1Loop {
	private final IntervalSet enterLook;
	private MatchToken singleTokenCandidate;
	/**
	 * When {@code true}, the loop body contains no user actions (so no raw
	 * {@code continue;} can alter update semantics) and may render in compact
	 * {@code for (...; cond; _la = _syncLa(...))} form under
	 * {@link org.antlr.v4.codegen.Target#supportsCompactControlFlow()}.
	 *
	 * @since 4.13.2.24
	 */
	public boolean compactForLoop;

	/**
	 * Stores the loop-back state, decision, and either a compact single-token
	 * candidate or the standard entry lookahead expression.
	 *
	 * @param factory output-model factory building this loop
	 * @param starRoot {@code *} subrule root
	 * @param alts code block for the single loop alternative
	 */
	public LL1StarBlockSingleAlt(OutputModelFactory factory, GrammarAST starRoot, List<CodeBlockForAlt> alts) {
		super(factory, starRoot, alts);

		StarLoopEntryState star = (StarLoopEntryState)starRoot.atnState;
		loopBackStateNumber = star.loopBackState.stateNumber;
		this.decision = star.decision;
		IntervalSet[] altLookSets = factory.getGrammar().decisionLOOK.get(decision);
		assert altLookSets.length == 2;
		IntervalSet enterLook = altLookSets[0];
		this.enterLook = enterLook;
		@SuppressWarnings("unused")
		IntervalSet exitLook = altLookSets[1];
		MatchToken candidate = factory.getGenerator().getTarget().supportsCompactSingleTokenStarLoop()
				? extractSingleTokenMatch(alts)
				: null;
		if (candidate != null && enterLook.size() == 1 && enterLook.getMinElement() == candidate.ttype) {
			singleTokenCandidate = candidate;
		}
		else {
			singleTokenCandidate = null;
			loopExpr = addCodeForLoopLookaheadTempVar(enterLook);
		}
	}

	/**
	 * Appends a preamble operation and restores the standard loop expression
	 * when a compact single-token form is no longer valid.
	 *
	 * @param op preamble operation
	 */
	@Override
	public void addPreambleOp(SrcOp op) {
		super.addPreambleOp(op);
		ensureStandardLoopExprIfNeeded();
	}

	/**
	 * Appends an iteration operation and restores the standard loop expression
	 * when a compact single-token form is no longer valid.
	 *
	 * @param op iteration operation
	 */
	@Override
	public void addIterationOp(SrcOp op) {
		super.addIterationOp(op);
		ensureStandardLoopExprIfNeeded();
	}

	/**
	 * Restores the standard loop lookahead expression if a
	 * {@link org.antlr.v4.codegen.CodeGeneratorExtension} attaches a label,
	 * preamble op, or iteration op after construction.
	 */
	public void ensureStandardLoopExprIfNeeded() {
		if (singleTokenCandidate != null
				&& (label != null
					|| (preamble != null && !preamble.isEmpty())
					|| (iteration != null && !iteration.isEmpty()))) {
			singleTokenCandidate = null;
			if (loopExpr == null) {
				loopExpr = addCodeForLoopLookaheadTempVar(enterLook);
			}
		}
	}

	/**
	 * Returns the single matched token when this star loop matches solely an
	 * unlabeled non-EOF token whose type equals the sole entry lookahead symbol
	 * (for example, {@code NL*}), and no extension has added a label or
	 * preamble/iteration operations.
	 *
	 * @return the eligible {@link MatchToken}, or {@code null} if not eligible
	 */
	public MatchToken getSingleTokenMatch() {
		if (singleTokenCandidate == null || label != null) {
			return null;
		}
		if ((preamble != null && !preamble.isEmpty()) || (iteration != null && !iteration.isEmpty())) {
			return null;
		}
		return singleTokenCandidate;
	}
}
