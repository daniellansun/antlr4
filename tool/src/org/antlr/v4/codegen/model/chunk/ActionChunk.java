/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.decl.StructDecl;

/** Base node representing a translated slice of a grammar action or predicate. */
public class ActionChunk extends OutputModelObject {
	/** Where is the ctx that defines attrs,labels etc... for this action? */
	public StructDecl ctx;

	/**
	 * Stores the context structure that defines attributes and labels
	 * visible to this action chunk.
	 *
	 * @param ctx declaring context for the surrounding action
	 */
	public ActionChunk(StructDecl ctx) {
		this.ctx = ctx;
	}
}
