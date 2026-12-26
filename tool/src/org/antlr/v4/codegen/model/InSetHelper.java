/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Output model for a {@code private static boolean _inSet_*(int _la)} helper
 * emitted by {@code HugeRuleOutliner} to deduplicate repeated multi-word
 * {@link TestSetInline} expressions within an oversized parser rule method.
 *
 * @since 4.13.2.25
 */
public class InSetHelper extends OutputModelObject {
	/** Collision-proof Java method name for this helper. */
	public final String helperName;

	/** Underlying inline set test rendered as the helper's return expression. */
	@ModelElement public final TestSetInline expr;

	/**
	 * Creates a deduplicated inline set helper model.
	 *
	 * @param factory active output-model factory
	 * @param helperName unique private helper method name
	 * @param expr un-delegated {@link TestSetInline} body expression
	 */
	public InSetHelper(OutputModelFactory factory, String helperName, TestSetInline expr) {
		super(factory);
		this.helperName = helperName;
		this.expr = expr;
	}
}
