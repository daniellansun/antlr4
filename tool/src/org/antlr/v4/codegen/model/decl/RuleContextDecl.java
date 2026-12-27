/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** Declaration model for a local or context field holding a child {@code RuleContext}. */
public class RuleContextDecl extends Decl {
	/**
	 * Context type name stored in the field.
	 */
	public String ctxName;
	/**
	 * {@code true} when the label was invented for an unlabeled rule reference.
	 */
	public boolean isImplicit;

	/**
	 * Stores the field name and the child context type. {@link #isImplicit}
	 * stays at its default until a caller sets it.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target field name
	 * @param ctxName context type name stored in the field
	 */
	public RuleContextDecl(OutputModelFactory factory, String name, String ctxName) {
		super(factory, name);
		this.ctxName = ctxName;
	}
}
