/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node that captures the next input token into a local variable.
 * This class does not write source text.
 */
public class CaptureNextToken extends SrcOp {
	/**
	 * Name of the local that receives the token.
	 */
	public String varName;
	/**
	 * Stores the local variable name.
	 *
	 * @param factory output-model factory building this operation
	 * @param varName name of the local that receives the token
	 */
	public CaptureNextToken(OutputModelFactory factory, String varName) {
		super(factory);
		this.varName = varName;
	}
}
