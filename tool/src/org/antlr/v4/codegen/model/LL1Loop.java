/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/** Output model base node for LL(1)-dispatched star and plus closure loops. */
public abstract class LL1Loop extends Choice {
	/**
	 * ATN state number of the {@code (A|B|...)} block start, not the loop-back state.
	 */
	public int blockStartStateNumber;
	/**
	 * ATN state number of the loop-back state.
	 */
	public int loopBackStateNumber;

	/**
	 * Lookahead test that decides whether another iteration runs.
	 */
	@ModelElement public OutputModelObject loopExpr;
	/**
	 * Operations emitted on each subsequent iteration.
	 */
	@ModelElement public List<SrcOp> iteration;

	/**
	 * Stores the block AST and the loop alternatives. Subclasses fill the
	 * loop state numbers and lookahead expression.
	 *
	 * @param factory output-model factory building this loop
	 * @param blkAST loop block
	 * @param alts code blocks for the loop alternatives
	 */
	public LL1Loop(OutputModelFactory factory,
				   GrammarAST blkAST,
				   List<CodeBlockForAlt> alts)
	{
		super(factory, blkAST, alts);
	}

	/**
	 * Appends an operation to {@link #iteration}, creating the list if needed.
	 *
	 * @param op iteration operation
	 */
	public void addIterationOp(SrcOp op) {
		if ( iteration==null ) iteration = new ArrayList<SrcOp>();
		iteration.add(op);
	}

	/**
	 * Builds the lookahead test for {@code look} and records its token-type
	 * capture on {@link #iteration} rather than the choice preamble.
	 *
	 * @param look entry lookahead set
	 * @return the inline set test, or {@code null}
	 */
	public SrcOp addCodeForLoopLookaheadTempVar(IntervalSet look) {
		TestSetInline expr = addCodeForLookaheadTempVar(look);
		if (expr != null) {
			CaptureNextTokenType nextType = new CaptureNextTokenType(factory, expr.varName);
			addIterationOp(nextType);
		}
		return expr;
	}

	/**
	 * Returns the lookahead variable name when {@link #iteration} consists solely
	 * of a single {@link CaptureNextTokenType} operation and the target supports
	 * compact {@code _syncLa(state)} fusion.
	 *
	 * @return the lookahead variable name, or {@code null} when fusion does not apply
	 */
	public String getFusedIterSyncLaVar() {
		if (factory == null || !factory.getGenerator().getTarget().supportsCompactSyncLa()) {
			return null;
		}
		if (iteration != null && iteration.size() == 1
				&& iteration.get(0) instanceof CaptureNextTokenType) {
			return ((CaptureNextTokenType) iteration.get(0)).varName;
		}
		return null;
	}
}
