/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** Declaration model for a field storing a matched token type integer. */
public class TokenTypeDecl extends Decl {
	/**
	 * Stores the token-type field name on {@link Decl}.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target field name
	 */
	public TokenTypeDecl(OutputModelFactory factory, String name) {
		super(factory, name);
	}
}
