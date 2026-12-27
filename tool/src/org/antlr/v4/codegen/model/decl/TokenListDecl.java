/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** Declaration model for a list field collecting repeated labeled tokens. */
public class TokenListDecl extends TokenDecl {
	/**
	 * Stores the list variable name on {@link TokenDecl}.
	 *
	 * @param factory output-model factory building this declaration
	 * @param varName target list name
	 */
	public TokenListDecl(OutputModelFactory factory, String varName) {
		super(factory, varName);
	}
}
