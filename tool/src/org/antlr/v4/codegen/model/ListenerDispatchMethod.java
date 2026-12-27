/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for an {@code enterRule} or {@code exitRule} dispatch
 * method on a generated context.
 */
public class ListenerDispatchMethod extends DispatchMethod {
	/**
	 * {@code true} for {@code enterRule}; {@code false} for {@code exitRule}.
	 */
	public boolean isEnter;

	/**
	 * Stores whether this method is the enter or exit dispatch.
	 *
	 * @param factory output-model factory building this method
	 * @param isEnter {@code true} for enter, {@code false} for exit
	 */
	public ListenerDispatchMethod(OutputModelFactory factory, boolean isEnter) {
		super(factory);
		this.isEnter = isEnter;
	}
}
