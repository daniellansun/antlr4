/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.runtime.misc.OrderedHashSet;

import java.util.ArrayList;
import java.util.List;

/**
 * Codegen AST node for a nested block of target statements inside a rule.
 * The output walker visits {@link #locals}, {@link #preamble}, and {@link #ops}.
 * This class does not write source text.
 */
public class CodeBlock extends SrcOp {
	/**
	 * Nesting depth of this block among generated code blocks.
	 */
	public int codeBlockLevel;
	/**
	 * Depth of this block in the grammar tree.
	 */
	public int treeLevel;

	/**
	 * Local declarations introduced in this block.
	 */
	/**
	 * Operations emitted before {@link #ops}, such as lookahead captures.
	 */
	/**
	 * Statements and expressions that make up the block body.
	 */
	@ModelElement public OrderedHashSet<Decl> locals;
	/**
	 * Operations emitted before {@link #ops}, such as lookahead captures.
	 */
	@ModelElement public List<SrcOp> preamble;
	/**
	 * Statements and expressions that make up the block body.
	 */
	@ModelElement public List<SrcOp> ops;

	/**
	 * Creates an empty block. {@link SrcOp} records the factory's current
	 * block as {@code enclosingBlock}.
	 *
	 * @param factory output-model factory building this block
	 */
	public CodeBlock(OutputModelFactory factory) {
		super(factory);
	}

	/**
	 * Creates an empty block and stores the grammar-tree and code-block depths.
	 *
	 * @param factory output-model factory building this block
	 * @param treeLevel depth of this block in the grammar tree
	 * @param codeBlockLevel nesting depth among generated code blocks
	 */
	public CodeBlock(OutputModelFactory factory, int treeLevel, int codeBlockLevel) {
		super(factory);
		this.treeLevel = treeLevel;
		this.codeBlockLevel = codeBlockLevel;
	}

	/**
	 * Adds a local declaration to {@link #locals} and marks it local.
	 *
	 * @param d declaration to add
	 */
	public void addLocalDecl(Decl d) {
		if ( locals==null ) locals = new OrderedHashSet<Decl>();
		locals.add(d);
		d.isLocal = true;
	}

	/**
	 * Appends an operation to {@link #preamble}, creating the list if needed.
	 *
	 * @param op preamble operation
	 */
	public void addPreambleOp(SrcOp op) {
		if ( preamble==null ) preamble = new ArrayList<SrcOp>();
		preamble.add(op);
	}

	/**
	 * Appends an operation to {@link #ops}, creating the list if needed.
	 *
	 * @param op body operation
	 */
	public void addOp(SrcOp op) {
		if ( ops==null ) ops = new ArrayList<SrcOp>();
		ops.add(op);
	}

	/**
	 * Inserts an operation at index {@code i} of {@link #ops}.
	 *
	 * @param i index at which to insert
	 * @param op body operation
	 */
	public void insertOp(int i, SrcOp op) {
		if ( ops==null ) ops = new ArrayList<SrcOp>();
		ops.add(i, op);
	}

	/**
	 * Appends every operation in {@code ops} to {@link #ops}.
	 *
	 * @param ops operations to append
	 */
	public void addOps(List<SrcOp> ops) {
		if ( this.ops==null ) this.ops = new ArrayList<SrcOp>();
		this.ops.addAll(ops);
	}
}
