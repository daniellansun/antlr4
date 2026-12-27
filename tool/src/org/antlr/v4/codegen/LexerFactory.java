/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

/** Code-generation output model factory for ANTLR 4 lexer templates. */
public class LexerFactory extends DefaultOutputModelFactory {
	/**
	 * Creates a lexer output-model factory bound to {@code gen}.
	 *
	 * @param gen code generator that owns this factory
	 */
	public LexerFactory(CodeGenerator gen) { super(gen); }
}
