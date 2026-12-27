/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.QuantifierAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Codegen AST node for a subrule loop ({@code *} or {@code +}).
 * The constructor records the exit and continue alternative numbers
 * from greediness and the number of alternatives.
 */
public class Loop extends Choice {
	/**
	 * ATN state number of the loop's block start.
	 */
	public int blockStartStateNumber;
	/**
	 * ATN state number of the loop-back state.
	 */
	public int loopBackStateNumber;
	/**
	 * Alternative number that exits the loop. Greedy loops exit on
	 * {@code alts.size() + 1}; nongreedy loops exit on alt 1.
	 */
	public final int exitAlt;

	/**
	 * Alternative number that continues the loop. Greedy {@code *}/{@code +}
	 * continue on alt 1; nongreedy continue on alt 2. Generated star/plus
	 * loops compare against this instead of {@code != exitAlt && != INVALID}.
	 */
	public final int continueAlt;

	/**
	 * Operations emitted on each subsequent iteration.
	 */
	@ModelElement public List<SrcOp> iteration;

	/**
	 * Stores the alternatives and computes {@link #exitAlt} and
	 * {@link #continueAlt} from whether the quantifier is nongreedy.
	 *
	 * @param factory output-model factory building this loop
	 * @param blkOrEbnfRootAST loop or block root
	 * @param alts code blocks for the loop alternatives
	 */
	public Loop(OutputModelFactory factory,
				GrammarAST blkOrEbnfRootAST,
				List<CodeBlockForAlt> alts)
	{
		super(factory, blkOrEbnfRootAST, alts);
		boolean nongreedy = (blkOrEbnfRootAST instanceof QuantifierAST) && !((QuantifierAST)blkOrEbnfRootAST).isGreedy();
		exitAlt = nongreedy ? 1 : alts.size() + 1;
		continueAlt = nongreedy ? 2 : 1;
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
}
