/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Action chunk referencing a rule parameter argument in target code. */
public class ArgRef extends LocalRef {
	/**
	 * Stores the enclosing context and the parameter name on {@link LocalRef}.
	 *
	 * @param ctx context that defines the rule parameter
	 * @param name parameter name referenced by the action
	 */
	public ArgRef(StructDecl ctx, String name) {
		super(ctx, name);
	}
}
