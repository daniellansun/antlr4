/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Action chunk referencing a qualified rule return attribute value. */
public class QRetValueRef extends RetValueRef {
	/**
	 * Label of the invoked rule whose return value is qualified.
	 * {@code $r.x} stores {@code r} here and {@code x} on {@link RetValueRef#name}.
	 */
	public String dict;
	/**
	 * Stores the enclosing context, the rule label, and the return-value name.
	 *
	 * @param ctx context of the action that contains the reference
	 * @param dict label of the rule invocation that defines the return value
	 * @param name return-value attribute name
	 */
	public QRetValueRef(StructDecl ctx, String dict, String name) {
		super(ctx,name);
		this.dict = dict;
	}
}
