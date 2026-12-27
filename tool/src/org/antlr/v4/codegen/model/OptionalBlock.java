/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** Output model node representing an optional {@code (...)?} grammar subrule. */
public class OptionalBlock extends AltBlock {
	private final MatchToken singleTokenCandidate;

	/**
	 * Creates an optional subrule and records a single-token candidate when
	 * the target allows a compact optional match and ATN forcing is off.
	 *
	 * @param factory output-model factory building this block
	 * @param questionAST {@code ?} subrule root
	 * @param alts code blocks for the optional alternatives
	 */
	public OptionalBlock(OutputModelFactory factory,
						 GrammarAST questionAST,
						 List<CodeBlockForAlt> alts)
	{
		super(factory, questionAST, alts);
		singleTokenCandidate = !factory.getGrammar().tool.force_atn
				&& factory.getGenerator().getTarget().supportsCompactSingleTokenOpt()
			? extractSingleTokenMatch(alts)
			: null;
	}

	/**
	 * Non-null when this optional block matches solely a single unlabeled
	 * non-EOF token and has no label or preamble ops, so Java codegen can emit
	 * a compact {@code _matchOptPredict(...)} call.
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
