/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/**
 * Code-generation output model node representing an alternative choice block
 * {@code (alt1 | alt2 | ...)}.
 */
public class AltBlock extends Choice {
//	@ModelElement public ThrowNoViableAlt error;

	/** Tier 2b: non-null when this AltBlock belongs to a deferred labeled-alt rule. */
	public RuleFunction deferredRule;

	/** Tier 2b: non-null when this AltBlock is the primary choice of a deferred left-recursive rule. */
	public RuleFunction deferredLeftRecRule;

	/**
	 * {@code true} when this 2-alternative {@link AltBlock} can be emitted as
	 * a compact {@code if / else if} instead of a 2-arm {@code switch}.
	 */
	public boolean compactTwoAlt;

	/**
	 * Non-null when {@code BoundedLL2Optimizer} proved this choice to be
	 * bounded strong-{@code SLL(2)} and generated a private
	 * {@code _ll2Predict_*} dispatch helper.
	 *
	 * @since 4.13.2.25
	 */
	public DirectLL2Switch directLl2;

	/**
	 * Creates an alternative choice and stores the ATN decision number of
	 * {@code blkOrEbnfRootAST}.
	 *
	 * @param factory output-model factory building this choice
	 * @param blkOrEbnfRootAST block or subrule root whose ATN state holds the decision
	 * @param alts code blocks for the alternatives
	 */
	public AltBlock(OutputModelFactory factory,
					GrammarAST blkOrEbnfRootAST,
					List<CodeBlockForAlt> alts)
	{
		super(factory, blkOrEbnfRootAST, alts);
		decision = ((BlockStartState)blkOrEbnfRootAST.atnState).decision;
		// interp.predict() throws exception
//		this.error = new ThrowNoViableAlt(factory, blkOrEbnfRootAST, null);
	}
}
