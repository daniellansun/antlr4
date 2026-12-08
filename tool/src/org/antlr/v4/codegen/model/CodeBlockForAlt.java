/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.CodeBlock;

/** Contains Rewrite block (usually as last op) */
public class CodeBlockForAlt extends CodeBlock {
	/**
	 * {@code true} when Java codegen can safely omit the redundant outer
	 * {@code { ... }} braces around this alternative block (already enclosed
	 * by a braced construct or provably local-variable-free inside a switch).
	 */
	public boolean omitBraces;

	public CodeBlockForAlt(OutputModelFactory factory) {
		super(factory);
	}
}
