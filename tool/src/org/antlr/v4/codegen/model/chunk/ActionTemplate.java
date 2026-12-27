/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;
import org.stringtemplate.v4.ST;

/**
 * Codegen AST node for a nested StringTemplate embedded in a translated
 * grammar action. The node stores the template; it does not write source text.
 */
public class ActionTemplate extends ActionChunk {
	/**
	 * Nested template for this slice of the action.
	 */
	public ST st;

	/**
	 * Stores the enclosing context and the nested template.
	 *
	 * @param ctx context that defines attributes visible to this chunk
	 * @param st nested StringTemplate for this slice of the action
	 */
	public ActionTemplate(StructDecl ctx, ST st) {
		super(ctx);
		this.st = st;
	}
}
