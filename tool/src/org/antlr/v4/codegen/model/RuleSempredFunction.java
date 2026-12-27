/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.Rule;

/**
 * Codegen AST node for the per-rule {@code sempred} dispatcher.
 * The constructor stores {@code r} and {@code ctxType} on {@link RuleActionFunction}.
 */
public class RuleSempredFunction extends RuleActionFunction {
	/**
	 * Stores the rule and context type for the predicate dispatcher.
	 *
	 * @param factory output-model factory building this function
	 * @param r rule that owns the predicates
	 * @param ctxType simple context type name
	 */
	public RuleSempredFunction(OutputModelFactory factory, Rule r, String ctxType) {
		super(factory, r, ctxType);
	}
}
