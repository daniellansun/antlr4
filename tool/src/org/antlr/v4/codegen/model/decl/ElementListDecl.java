/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Base codegen AST node for a declaration that collects repeated elements
 * into a list. The constructor stores {@code name} on {@link Decl}.
 */
public class ElementListDecl extends Decl {
	/**
	 * Stores the list declaration name.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target name of the list
	 */
	public ElementListDecl(OutputModelFactory factory, String name) {
		super(factory, name);
	}
}
