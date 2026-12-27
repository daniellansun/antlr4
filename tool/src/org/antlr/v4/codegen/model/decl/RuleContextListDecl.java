/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for a list of child rule contexts collected by a
 * {@code +=} label. The constructor stores {@code name} and {@code ctxName}
 * and sets {@link RuleContextDecl#isImplicit} to {@code false}.
 */
public class RuleContextListDecl extends RuleContextDecl {
	/**
	 * Stores the list name and element context type, and marks the label explicit.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target list name
	 * @param ctxName context type of each list element
	 */
	public RuleContextListDecl(OutputModelFactory factory, String name, String ctxName) {
		super(factory, name, ctxName);
		isImplicit = false;
	}
}
