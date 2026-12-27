/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for the indexed getter {@code X(int i)} that returns
 * one context from a list label. The constructor stores {@code name} and
 * {@code ctxName} on {@link ContextRuleListGetterDecl}.
 */
public class ContextRuleListIndexedGetterDecl extends ContextRuleListGetterDecl {
	/**
	 * Stores the getter name and the element context type.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name
	 * @param ctxName context type of each list element
	 */
	public ContextRuleListIndexedGetterDecl(OutputModelFactory factory, String name, String ctxName) {
		super(factory, name, ctxName);
	}

	/**
	 * Returns the index argument type used to keep this getter distinct
	 * from the no-argument list getter.
	 *
	 * @return {@code "int"}
	 */
	@Override
	public String getArgType() {
		return "int";
	}
}
