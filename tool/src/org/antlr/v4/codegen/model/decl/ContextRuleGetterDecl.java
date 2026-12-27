/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** {@code public XContext X() { }} */
public class ContextRuleGetterDecl extends ContextGetterDecl {
	/**
	 * Context type name returned by the getter.
	 */
	public String ctxName;
	/**
	 * {@code true} when the referenced rule element is optional.
	 */
	public boolean optional;

	/**
	 * Stores the getter name, context type, and optionality.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name
	 * @param ctxName context type returned by the getter
	 * @param optional {@code true} when the element is optional
	 */
	public ContextRuleGetterDecl(OutputModelFactory factory, String name, String ctxName, boolean optional) {
		super(factory, name);
		this.ctxName = ctxName;
		this.optional = optional;
	}
}
