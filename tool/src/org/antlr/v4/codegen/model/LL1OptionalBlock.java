/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/** An optional block is just an alternative block where the last alternative
 *  is epsilon. The analysis takes care of adding to the empty alternative.
 *
 *  (A | B | C)?
 */
public class LL1OptionalBlock extends LL1AltBlock {
	/**
	 * Creates an LL(1) optional block and drops the trailing epsilon lookahead
	 * entry so FOLLOW tokens are not emitted as empty case labels.
	 *
	 * @param factory output-model factory building this block
	 * @param blkAST optional-block AST
	 * @param alts code blocks for the non-empty alternatives
	 */
	public LL1OptionalBlock(OutputModelFactory factory, GrammarAST blkAST, List<CodeBlockForAlt> alts) {
		super(factory, blkAST, alts);
		// Strip the trailing epsilon (FOLLOW-set) lookahead entry: the optional
		// block's default branch already exits without matching, so emitting
		// dozens of empty case labels for FOLLOW tokens only bloats bytecode.
		if (altLook != null && altLook.size() > alts.size()) {
			altLook = new ArrayList<String[]>(altLook.subList(0, alts.size()));
		}
	}
}
