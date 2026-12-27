/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.Attribute;

/** Declaration model for a rule argument, return value, or local attribute field. */
public class AttributeDecl extends Decl {
	/**
	 * Target type of the attribute, copied from the grammar attribute.
	 */
	public String type;
	/**
	 * Initializer expression text, copied from the grammar attribute.
	 */
	public String initValue;
	/**
	 * Stores the attribute name, full declaration text, type, and initializer
	 * copied from {@code a}.
	 *
	 * @param factory output-model factory building this declaration
	 * @param a grammar attribute for a rule argument, return value, or local
	 */
	public AttributeDecl(OutputModelFactory factory, Attribute a) {
		super(factory, a.name, a.decl);
		this.type = a.type;
		this.initValue = a.initValue;
	}
}
