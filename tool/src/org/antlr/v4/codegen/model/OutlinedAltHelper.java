/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

import java.util.List;

/**
 * Output model for a {@code private final void} helper method extracted from
 * an oversized parser rule's switch arm by {@code HugeRuleOutliner} to keep
 * the enclosing rule method below HotSpot's {@code 8,000 B}
 * {@code DontCompileHugeMethods} ceiling.
 *
 * @since 4.13.2.25
 */
public class OutlinedAltHelper extends OutputModelObject {
	/** Collision-proof Java helper method name. */
	public final String helperName;

	/** Enclosing rule context simple class name (qualified via {@code parser.ctxPrefix}). */
	public final String ctxType;

	/** {@code true} when the helper body references left-recursive precedence {@code _p}. */
	public final boolean needsPrecParam;

	/** {@code true} when the helper body reads or writes local {@code int _la}. */
	public final boolean needsLaLocal;

	/** {@code true} when the helper body reads or writes local {@code int _alt}. */
	public final boolean needsAltLocal;

	/** Outlined body operations rendered inside the helper method. */
	@ModelElement public final List<SrcOp> ops;

	/**
	 * Creates an outlined switch-arm helper method model.
	 *
	 * @param factory active output-model factory
	 * @param helperName collision-proof method name
	 * @param ctxType simple context class name of the enclosing rule
	 * @param needsPrecParam whether {@code int _p} must be passed
	 * @param needsLaLocal whether {@code int _la;} must be declared
	 * @param needsAltLocal whether {@code int _alt;} must be declared
	 * @param ops body operations moved into the helper
	 */
	public OutlinedAltHelper(OutputModelFactory factory,
							 String helperName,
							 String ctxType,
							 boolean needsPrecParam,
							 boolean needsLaLocal,
							 boolean needsAltLocal,
							 List<SrcOp> ops)
	{
		super(factory);
		this.helperName = helperName;
		this.ctxType = ctxType;
		this.needsPrecParam = needsPrecParam;
		this.needsLaLocal = needsLaLocal;
		this.needsAltLocal = needsAltLocal;
		this.ops = ops;
	}
}
