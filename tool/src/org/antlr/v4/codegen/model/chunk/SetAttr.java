/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.decl.StructDecl;

import java.util.List;

/** Action chunk assigning a value to a rule attribute. */
public class SetAttr extends ActionChunk {
	/**
	 * Name of the attribute being assigned.
	 */
	public String name;
	/**
	 * Translated chunks of the right-hand side. The output walker visits these
	 * chunks; this node does not write source text.
	 */
	@ModelElement public List<ActionChunk> rhsChunks;

	/**
	 * Stores the enclosing context, the attribute name, and the translated
	 * right-hand side.
	 *
	 * @param ctx context that declares the attribute
	 * @param name attribute name on the left-hand side
	 * @param rhsChunks translated chunks of the assigned value
	 */
	public SetAttr(StructDecl ctx, String name, List<ActionChunk> rhsChunks) {
		super(ctx);
		this.name = name;
		this.rhsChunks = rhsChunks;
	}
}
