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
	public final int index;
	public final String ctxType;
	/**
	 * Context type name qualified with {@code <Parser>Contexts.} when
	 * {@code -split-parser} is enabled and {@link #needsTypedCtx} is {@code true}.
	 *
	 * @since 4.13.2.25
	 */
	public final String qualifiedCtxType;
	public final boolean needsTypedCtx;
	public final boolean outlined;
	@ModelElement public final Action action;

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
