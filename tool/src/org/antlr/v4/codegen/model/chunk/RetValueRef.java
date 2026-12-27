/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Action chunk referencing a rule return value attribute. */
public class RetValueRef extends ActionChunk {
	/**
	 * Name of the return-value attribute.
	 */
	public String name;

	/**
	 * Stores the enclosing context and the return-value name.
	 *
	 * @param ctx rule context that declares the return value
	 * @param name return-value attribute name
	 */
	public RetValueRef(StructDecl ctx, String name) {
		super(ctx);
		this.name = name;
	}

}
