/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;

/** {@code public List<XContext> X() { }
 *  public XContext X(int i) { }}
 */
public class ContextRuleListGetterDecl extends ContextGetterDecl {
	/**
	 * Context type name of each element in the list.
	 */
	public String ctxName;
	/**
	 * Stores the getter name and the element context type.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name
	 * @param ctxName context type of each list element
	 */
	public ContextRuleListGetterDecl(OutputModelFactory factory, String name, String ctxName) {
		super(factory, name);
		this.ctxName = ctxName;
	}
}
