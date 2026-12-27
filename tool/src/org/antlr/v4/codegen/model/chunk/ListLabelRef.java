/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Codegen AST node for a reference to a list label ({@code $ids} on
 * {@code ids+=ID}) inside a grammar action. The constructor stores
 * {@code ctx} and {@code name} on {@link LabelRef}.
 */
public class ListLabelRef extends LabelRef {
	/**
	 * Stores the enclosing context and the list-label name.
	 *
	 * @param ctx context that declares the list label
	 * @param name list label referenced by the action
	 */
	public ListLabelRef(StructDecl ctx, String name) { super(ctx, name); }
}
