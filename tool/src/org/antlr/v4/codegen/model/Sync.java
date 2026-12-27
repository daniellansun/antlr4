/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

/** Output model operation emitting an error-recovery {@code sync} check at a loop or decision boundary. */
public class Sync extends SrcOp {
	/**
	 * Decision number passed to the generated sync call.
	 */
	public int decision;
//	public BitSetDecl expecting;
	/**
	 * Stores {@code decision} and the block AST. {@code expecting} and
	 * {@code position} are accepted for the historical expecting-set hook
	 * and are not stored.
	 *
	 * @param factory output-model factory building this operation
	 * @param blkOrEbnfRootAST block or subrule being synced
	 * @param expecting expected token set; not stored
	 * @param decision decision number
	 * @param position historical sync position label; not stored
	 */
	public Sync(OutputModelFactory factory,
				GrammarAST blkOrEbnfRootAST,
				IntervalSet expecting,
				int decision,
				String position)
	{
		super(factory, blkOrEbnfRootAST);
		this.decision = decision;
//		this.expecting = factory.createExpectingBitSet(ast, decision, expecting, position);
//		factory.defineBitSet(this.expecting);
	}
}
