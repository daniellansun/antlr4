/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.Decl;

/** Output model operation appending a matched token or rule context to a list label. */
public class AddToLabelList extends SrcOp {
	/**
	 * Declaration of the element appended to the list.
	 */
	public Decl label;
	/**
	 * Target name of the list label that receives the element.
	 */
	public String listName;

	/**
	 * Stores the list name and the element declaration.
	 *
	 * @param factory output-model factory building this operation
	 * @param listName target name of the list label
	 * @param label declaration of the element to append
	 */
	public AddToLabelList(OutputModelFactory factory, String listName, Decl label) {
		super(factory);
		this.label = label;
		this.listName = listName;
	}
}
