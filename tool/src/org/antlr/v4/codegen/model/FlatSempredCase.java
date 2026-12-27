/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.SplitParserCodeGenSupport;

/**
 * Single case entry for flat dense {@code switch (predIndex)} dispatch in
 * generated {@code sempred(RuleContext, int, int)}.
 */
public class FlatSempredCase extends OutputModelObject {
	/**
	 * Global predicate index used as the {@code case} label.
	 */
	public final int index;
	/**
	 * Simple context type name of the rule that owns the predicate.
	 */
	public final String ctxType;
	/**
	 * Context type name qualified with {@code <Parser>Contexts.} when
	 * {@code -split-parser} is enabled and {@link #needsTypedCtx} is {@code true}.
	 *
	 * @since 4.13.2.25
	 */
	public final String qualifiedCtxType;
	/**
	 * {@code true} when the predicate reads {@code _localctx} as a rule-specific context.
	 */
	public final boolean needsTypedCtx;
	/**
	 * {@code true} when the predicate body is emitted in a typed helper instead of inline.
	 */
	public final boolean outlined;
	/**
	 * Predicate action rendered for this case or helper.
	 */
	@ModelElement public final Action action;

	/**
	 * Stores the predicate index, context type, and action. {@link #qualifiedCtxType}
	 * is the split-parser qualified name when {@code needsTypedCtx} is set.
	 *
	 * @param factory output-model factory building this case
	 * @param index global predicate index
	 * @param ctxType simple context type of the owning rule
	 * @param needsTypedCtx {@code true} when the predicate needs a typed context
	 * @param outlined {@code true} when the body is emitted in a helper
	 * @param action predicate action
	 */
	public FlatSempredCase(OutputModelFactory factory, int index, String ctxType, boolean needsTypedCtx, boolean outlined, Action action) {
		super(factory);
		this.index = index;
		this.ctxType = ctxType;
		this.qualifiedCtxType = needsTypedCtx
			? SplitParserCodeGenSupport.qualifyContextType(factory, ctxType)
			: ctxType;
		this.needsTypedCtx = needsTypedCtx;
		this.outlined = outlined;
		this.action = action;
	}
}
