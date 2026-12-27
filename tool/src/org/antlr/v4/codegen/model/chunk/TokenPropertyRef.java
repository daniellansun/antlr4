/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Base action chunk referencing a built-in property of a labeled token. */
public class TokenPropertyRef extends ActionChunk {
	/**
	 * Label of the token whose built-in property is referenced.
	 */
	public String label;

	/**
	 * Stores the enclosing context and the token label.
	 *
	 * @param ctx context of the action that contains the reference
	 * @param label token label whose property is referenced
	 */
	public TokenPropertyRef(StructDecl ctx, String label) {
		super(ctx);
		this.label = label;
	}
}
