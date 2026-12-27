/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** Output model node for single-alternative one-or-more ({@code +}) LL(1) loops. */
public class LL1PlusBlockSingleAlt extends LL1Loop {
	/**
	 * Creates a single-alternative {@code +} loop and stores the loop-back
	 * state, block-start state, decision, and loop-back lookahead expression.
	 *
	 * @param factory output-model factory building this loop
	 * @param plusRoot {@code +} subrule root
	 * @param alts code block for the single loop alternative
	 */
	public LL1PlusBlockSingleAlt(OutputModelFactory factory, GrammarAST plusRoot, List<CodeBlockForAlt> alts) {
		super(factory, plusRoot, alts);

		BlockAST blkAST = (BlockAST)plusRoot.getChild(0);
		PlusBlockStartState blkStart = (PlusBlockStartState)blkAST.atnState;

		stateNumber = blkStart.loopBackState.stateNumber;
		blockStartStateNumber = blkStart.stateNumber;
		PlusBlockStartState plus = (PlusBlockStartState)blkAST.atnState;
		this.decision = plus.loopBackState.decision;
		IntervalSet[] altLookSets = factory.getGrammar().decisionLOOK.get(decision);

		IntervalSet loopBackLook = altLookSets[0];
		TO_ADD_PREAMBLEOP.set(false);
		try {
			loopExpr = addCodeForLoopLookaheadTempVar(loopBackLook);
		} finally {
			TO_ADD_PREAMBLEOP.remove();
		}
	}
}
