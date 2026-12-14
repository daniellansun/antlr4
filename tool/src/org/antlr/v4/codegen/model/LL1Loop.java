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
	/** The state associated wih the (A|B|...) block not loopback, which
	 *  is super.stateNumber
	 */
	public int blockStartStateNumber;
	public int loopBackStateNumber;

	@ModelElement public OutputModelObject loopExpr;
	@ModelElement public List<SrcOp> iteration;

	public LL1Loop(OutputModelFactory factory,
				   GrammarAST blkAST,
				   List<CodeBlockForAlt> alts)
	{
		super(factory, blkAST, alts);
	}

	public void addIterationOp(SrcOp op) {
		if ( iteration==null ) iteration = new ArrayList<SrcOp>();
		iteration.add(op);
	}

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
