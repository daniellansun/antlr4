/* Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.Rule;

/**
 * Codegen AST node for a left-factoring variant rule whose name contains
 * {@code $nolf$}, covering alternatives that were not factored.
 * The constructor stores {@code r} through {@link RuleFunction}.
 *
 * @author Sam Harwell
 */
public class LeftUnfactoredRuleFunction extends RuleFunction {

	/**
	 * Stores the unfactored rule variant.
	 *
	 * @param factory output-model factory building this function
	 * @param r rule variant whose name contains {@code $nolf$}
	 */
	public LeftUnfactoredRuleFunction(OutputModelFactory factory, Rule r) {
		super(factory, r);
	}

}
