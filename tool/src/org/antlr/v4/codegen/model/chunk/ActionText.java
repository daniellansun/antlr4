/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Output action chunk holding literal untranslated source text. */
public class ActionText extends ActionChunk {
	/**
	 * Literal action text copied into the output model without further
	 * attribute translation.
	 */
	public String text;

	/**
	 * Stores the enclosing context and the literal action text.
	 *
	 * @param ctx context that defines attributes visible to this chunk
	 * @param text untranslated source text from the grammar action
	 */
	public ActionText(StructDecl ctx, String text) {
		super(ctx);
		this.text = text;
	}
}
