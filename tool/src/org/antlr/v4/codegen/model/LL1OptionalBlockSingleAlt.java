/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** (A B C)? */
public class LL1OptionalBlockSingleAlt extends LL1Choice {
	/**
	 * Entry lookahead test, or {@code null} when the block uses a compact single-token optional.
	 */
	@ModelElement public SrcOp expr;
	/**
	 * FOLLOW lookahead test used by the exit edge. A template may not accept more than one operation.
	 */
	@ModelElement public List<SrcOp> followExpr; // might not work in template if size>1
	private final IntervalSet look;
	private MatchToken singleTokenCandidate;

	/**
	 * Stores the decision, entry and follow lookahead, and either a compact
	 * single-token candidate or the standard entry expression.
	 *
	 * @param factory output-model factory building this block
	 * @param blkAST optional-block AST
	 * @param alts code block for the single alternative
	 */
	public LL1OptionalBlockSingleAlt(OutputModelFactory factory,
									 GrammarAST blkAST,
									 List<CodeBlockForAlt> alts)
	{
		super(factory, blkAST, alts);
		this.decision = ((DecisionState)blkAST.atnState).decision;

		/** Lookahead for each alt 1..n */
//		IntervalSet[] altLookSets = LinearApproximator.getLL1LookaheadSets(dfa);
		IntervalSet[] altLookSets = factory.getGrammar().decisionLOOK.get(decision);
		altLook = getAltLookaheadAsStringLists(altLookSets);
		IntervalSet look = altLookSets[0];
		this.look = look;
		IntervalSet followLook = altLookSets[1];

		IntervalSet expecting = look.or(followLook);
		this.error = getThrowNoViableAlt(factory, blkAST, expecting);

		MatchToken candidate = factory.getGenerator().getTarget().supportsCompactSingleTokenOpt()
			? extractSingleTokenMatch(alts)
			: null;
		if (candidate != null && look.size() == 1 && look.getMinElement() == candidate.ttype) {
			singleTokenCandidate = candidate;
		}
		else {
			singleTokenCandidate = null;
			expr = addCodeForLookaheadTempVar(look);
		}
		followExpr = factory.getLL1Test(followLook, blkAST);
	}

	/**
	 * Appends a preamble operation and restores the standard lookahead
	 * expression when a compact single-token form is no longer valid.
	 *
	 * @param op preamble operation
	 */
	@Override
	public void addPreambleOp(SrcOp op) {
		super.addPreambleOp(op);
		ensureStandardExprIfNeeded();
	}

	/**
	 * Restores the standard lookahead expression and {@code _la} capture if a
	 * {@link org.antlr.v4.codegen.CodeGeneratorExtension} attaches a label or
	 * preamble operation after construction, so the template's non-compact
	 * branch always has a valid {@link #expr}.
	 */
	public void ensureStandardExprIfNeeded() {
		if (singleTokenCandidate != null
				&& (label != null || (preamble != null && !preamble.isEmpty()))) {
			singleTokenCandidate = null;
			if (expr == null) {
				expr = addCodeForLookaheadTempVar(look);
			}
		}
	}

	/**
	 * Non-null when this optional block matches solely a single unlabeled
	 * non-EOF token equal to its sole entry lookahead symbol and no extension
	 * added a label or preamble ops.
	 *
	 * @return the single token match, or {@code null} when the compact form does not apply
	 */
	public MatchToken getSingleTokenMatch() {
		if (singleTokenCandidate == null
				|| label != null
				|| (preamble != null && !preamble.isEmpty())) {
			return null;
		}
		return singleTokenCandidate;
	}
}
