/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for the indexed getter {@code X(int i)} that returns
 * one token from a list label. The constructor stores {@code name} on
 * {@link ContextTokenListGetterDecl}.
 */
public class ContextTokenListIndexedGetterDecl extends ContextTokenListGetterDecl {
	/**
	 * Stores the getter name.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name
	 */
	public ContextTokenListIndexedGetterDecl(OutputModelFactory factory, String name) {
		super(factory, name);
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
