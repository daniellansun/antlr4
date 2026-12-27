/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** {@code public Token X() { }} */
public class ContextTokenGetterDecl extends ContextGetterDecl {
	/**
	 * {@code true} when the token element is optional.
	 */
	public boolean optional;

	/**
	 * Stores the getter name and whether the token is optional.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name
	 * @param optional {@code true} when the token element is optional
	 */
	public ContextTokenGetterDecl(OutputModelFactory factory, String name, boolean optional) {
		super(factory, name);
		this.optional = optional;
	}
}
