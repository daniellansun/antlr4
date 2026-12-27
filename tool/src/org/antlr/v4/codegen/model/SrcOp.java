/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.tool.ast.GrammarAST;

/** Base output model node for target-language statements and expressions inside rules. */
public abstract class SrcOp extends OutputModelObject {
	/**
	 * Token index of {@link #ast}, used to build unique variable names.
	 * Left at {@code 0} when {@code ast} is {@code null}.
	 */
	public int uniqueID; // TODO: do we need?

	/** All operations know in which block they live:
	 *
	 *  	CodeBlock, CodeBlockForAlt
	 *
	 *  Templates might need to know block nesting level or find
	 *  a specific declaration, etc...
	 */
	public CodeBlock enclosingBlock;

	/**
	 * Rule function that was current when this operation was created.
	 */
	public RuleFunction enclosingRuleRunction;

	/**
	 * Creates an operation with no grammar AST.
	 *
	 * @param factory output-model factory building this operation
	 */
	public SrcOp(OutputModelFactory factory) { this(factory,null); }
	/**
	 * Stores {@code ast}, sets {@link #uniqueID} from its token index, and
	 * records the factory's current block and rule function.
	 *
	 * @param factory output-model factory building this operation
	 * @param ast grammar node, or {@code null}
	 */
	public SrcOp(OutputModelFactory factory, GrammarAST ast) {
		super(factory,ast);
		if ( ast!=null ) uniqueID = ast.token.getTokenIndex();
		enclosingBlock = factory.getCurrentBlock();
		enclosingRuleRunction = factory.getCurrentRuleFunction();
	}

	/**
	 * Walk upwards in model tree, looking for outer alt's code block.
	 *
	 * @return the outermost alternative block that encloses this operation,
	 * or this node when it is already that block, or {@code null}
	 */
	public CodeBlockForOuterMostAlt getOuterMostAltCodeBlock() {
		if ( this instanceof CodeBlockForOuterMostAlt ) {
			return (CodeBlockForOuterMostAlt)this;
		}
		CodeBlock p = enclosingBlock;
		while ( p!=null ) {
			if ( p instanceof CodeBlockForOuterMostAlt ) {
				return (CodeBlockForOuterMostAlt)p;
			}
			p = p.enclosingBlock;
		}
		return null;
	}

	/**
	 * Return label alt or return name of rule.
	 *
	 * @return the outermost alternative label, or the enclosing rule name
	 * when that alternative is unlabeled
	 */
	public String getContextName() {
		CodeBlockForOuterMostAlt alt = getOuterMostAltCodeBlock();
		if ( alt!=null && alt.altLabel!=null ) return alt.altLabel;
		return enclosingRuleRunction.name;
	}
}
