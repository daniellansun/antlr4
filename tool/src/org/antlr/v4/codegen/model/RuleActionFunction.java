/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.SplitParserCodeGenSupport;
import org.antlr.v4.tool.Rule;

import java.util.LinkedHashMap;

/**
 * Codegen AST node for the per-rule action or predicate dispatcher
 * ({@code action} or {@code sempred}) of one rule.
 */
public class RuleActionFunction extends OutputModelObject {
	/**
	 * Rule name.
	 */
	public String name;
	/**
	 * Simple context type name passed to the action method.
	 */
	public String ctxType;
	/**
	 * Context type name qualified with {@code <Parser>Contexts.} when
	 * {@code -split-parser} is enabled, or equal to {@link #ctxType} otherwise.
	 *
	 * @since 4.13.2.25
	 */
	public final String qualifiedCtxType;
	/**
	 * Index of the rule in the grammar.
	 */
	public int ruleIndex;

	/** Map actionIndex to Action */
	@ModelElement public LinkedHashMap<Integer, Action> actions =
		new LinkedHashMap<Integer, Action>();

	/**
	 * Stores the rule name, rule index, and context type, and qualifies the
	 * context type for split-parser output.
	 *
	 * @param factory output-model factory building this function
	 * @param r rule that owns the actions
	 * @param ctxType simple context type name
	 */
	public RuleActionFunction(OutputModelFactory factory, Rule r, String ctxType) {
		super(factory);
		name = r.name;
		ruleIndex = r.index;
		this.ctxType = ctxType;
		this.qualifiedCtxType = SplitParserCodeGenSupport.qualifyContextType(factory, ctxType);
	}
}
