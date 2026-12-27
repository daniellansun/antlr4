/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.SplitParserCodeGenSupport;

/**
 * Private typed-context helper method emitted only for semantic predicates
 * whose expression references {@code _localctx} with a rule-specific subtype.
 */
public class FlatSempredHelper extends OutputModelObject {
	/**
	 * Global predicate index this helper implements.
	 */
	public final int index;
	/**
	 * Simple context type name of the rule that owns the predicate.
	 */
	public final String ctxType;
	/**
	 * Context type name qualified with {@code <Parser>Contexts.} when
	 * {@code -split-parser} is enabled, or equal to {@link #ctxType} otherwise.
	 *
	 * @since 4.13.2.25
	 */
	public final String qualifiedCtxType;
	/**
	 * Predicate action rendered as the helper body.
	 */
	@ModelElement public final Action action;

	/**
	 * Stores the predicate index, context type, and action, and qualifies
	 * the context type for split-parser output.
	 *
	 * @param factory output-model factory building this helper
	 * @param index global predicate index
	 * @param ctxType simple context type of the owning rule
	 * @param action predicate action
	 */
	public FlatSempredHelper(OutputModelFactory factory, int index, String ctxType, Action action) {
		super(factory);
		this.index = index;
		this.ctxType = ctxType;
		this.qualifiedCtxType = SplitParserCodeGenSupport.qualifyContextType(factory, ctxType);
		this.action = action;
	}
}
