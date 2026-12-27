/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.CodeBlock;

/** Contains Rewrite block (usually as last op) */
public class CodeBlockForAlt extends CodeBlock {
	/**
	 * {@code true} when Java codegen can safely omit the redundant outer
	 * {@code { ... }} braces around this alternative block (already enclosed
	 * by a braced construct or provably local-variable-free inside a switch).
	 */
	public boolean omitBraces;

	/**
	 * {@code true} when this alternative ends with a guaranteed single-line,
	 * comment-free statement so a enclosing {@code switch} arm may cuddle
	 * {@code break;} on the same line without any risk of being commented out.
	 *
	 * @since 4.13.2.24
	 */
	public boolean inlineBreak;

	/**
	 * Original grammar alternative number when this block is a primary
	 * alternative of a left-recursive rule, or {@code 0} otherwise.
	 *
	 * @since 4.13.2.25
	 */
	public int flatRecPrimaryAltNum;

	/**
	 * Original grammar alternative number when this block is a recursive
	 * operator alternative of a left-recursive rule, or {@code 0} otherwise.
	 *
	 * @since 4.13.2.25
	 */
	public int flatRecOpAltNum;

	/**
	 * Creates an empty alternative block.
	 *
	 * @param factory output-model factory building this block
	 */
	public CodeBlockForAlt(OutputModelFactory factory) {
		super(factory);
	}
}
