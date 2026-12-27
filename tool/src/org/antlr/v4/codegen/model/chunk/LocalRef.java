/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Codegen AST node for a reference to a rule {@code locals} attribute
 * inside a grammar action.
 */
public class LocalRef extends ActionChunk {
	/**
	 * Name of the local attribute.
	 */
	public String name;

	/**
	 * Stores the enclosing context and the local attribute name.
	 *
	 * @param ctx context that declares the local
	 * @param name local attribute name referenced by the action
	 */
	public LocalRef(StructDecl ctx, String name) {
		super(ctx);
		this.name = name;
	}
}
