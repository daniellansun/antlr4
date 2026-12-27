/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/** Action chunk referencing the {@code parser} property of a labeled rule invocation. */
public class RulePropertyRef_parser extends RulePropertyRef {
	/**
	 * Stores the enclosing context and the label of the invoked rule.
	 *
	 * @param ctx context of the action that contains the reference
	 * @param label label of the rule element whose property is referenced
	 */
	public RulePropertyRef_parser(StructDecl ctx, String label) {
		super(ctx, label);
	}
}
