/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/** Output model operation capturing {@code LA(1)} into a local prediction variable. */
public class CaptureNextTokenType extends SrcOp {
	/**
	 * Name of the local that receives {@code LA(1)}.
	 */
	public String varName;
	/**
	 * Stores the local variable name.
	 *
	 * @param factory output-model factory building this operation
	 * @param varName name of the local that receives the token type
	 */
	public CaptureNextTokenType(OutputModelFactory factory, String varName) {
		super(factory);
		this.varName = varName;
	}
}
