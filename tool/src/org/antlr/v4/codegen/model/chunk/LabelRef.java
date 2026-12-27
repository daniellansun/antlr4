/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Codegen AST node for a reference to an element label inside a grammar
 * action, such as {@code $x} on {@code x=ID} or an unlabeled rule reference.
 */
public class LabelRef extends ActionChunk {
	/**
	 * Target name of the labeled element.
	 */
	public String name;

	/**
	 * Stores the enclosing context and the label name.
	 *
	 * @param ctx context that declares the label
	 * @param name label or implicit label referenced by the action
	 */
	public LabelRef(StructDecl ctx, String name) {
		super(ctx);
		this.name = name;
	}
}
