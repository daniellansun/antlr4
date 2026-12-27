/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** x=ID or implicit _tID label */
public class TokenDecl extends Decl {
	/**
	 * {@code true} when the label was invented for an unlabeled token reference.
	 */
	public boolean isImplicit;

	/**
	 * Stores the token variable name. {@link #isImplicit} stays at its default
	 * until a caller sets it.
	 *
	 * @param factory output-model factory building this declaration
	 * @param varName target variable name
	 */
	public TokenDecl(OutputModelFactory factory, String varName) {
		super(factory, varName);
	}
}
