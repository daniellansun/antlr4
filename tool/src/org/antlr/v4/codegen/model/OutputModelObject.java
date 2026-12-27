/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

/** Base class for all code-generation output model objects rendered via StringTemplate. */
public abstract class OutputModelObject {
	/**
	 * Factory that built this node, or {@code null} for a detached node.
	 */
	public OutputModelFactory factory;
	/**
	 * Grammar node this model object was built from, or {@code null}.
	 */
	public GrammarAST ast;

	/**
	 * Creates a detached node with no factory and no grammar AST.
	 */
	public OutputModelObject() {}

	/**
	 * Stores {@code factory} and leaves {@link #ast} unset.
	 *
	 * @param factory output-model factory building this node
	 */
	public OutputModelObject(OutputModelFactory factory) { this(factory, null); }

	/**
	 * Stores the factory and the grammar node.
	 *
	 * @param factory output-model factory building this node
	 * @param ast grammar node, or {@code null}
	 */
	public OutputModelObject(OutputModelFactory factory, GrammarAST ast) {
		this.factory = factory;
		this.ast = ast;
	}
}
