/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for a listener or visitor dispatch method declared
 * on a generated context. The constructor stores {@code factory} only.
 */
public class DispatchMethod extends OutputModelObject {
	/**
	 * Stores the output-model factory.
	 *
	 * @param factory output-model factory building this method
	 */
	public DispatchMethod(OutputModelFactory factory) {
		super(factory);
	}
}
