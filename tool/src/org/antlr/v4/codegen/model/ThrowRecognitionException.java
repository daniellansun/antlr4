/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

/** Base output model statement for throwing parser recognition exceptions. */
public class ThrowRecognitionException extends SrcOp {
	/**
	 * Decision number. The constructor does not assign this field.
	 */
	public int decision;
	/**
	 * Grammar file name copied from the factory's grammar.
	 */
	public String grammarFile;
	/**
	 * Source position from {@code ast}. The constructor assigns
	 * {@code ast.getLine()} and then overwrites this field with
	 * {@code ast.getCharPositionInLine()}.
	 */
	public int grammarLine;
	/**
	 * Character position in the grammar line. The constructor does not
	 * assign this field.
	 */
	public int grammarCharPosInLine;

	/**
	 * Stores the grammar file name and writes the AST line, then the AST
	 * character position, into {@link #grammarLine}. {@code expecting} is not stored.
	 *
	 * @param factory output-model factory building this statement
	 * @param ast grammar node that failed
	 * @param expecting expected token set; not stored
	 */
	public ThrowRecognitionException(OutputModelFactory factory, GrammarAST ast, IntervalSet expecting) {
		super(factory, ast);
		//this.decision = ((BlockStartState)ast.ATNState).decision;
		grammarLine = ast.getLine();
		grammarLine = ast.getCharPositionInLine();
		grammarFile = factory.getGrammar().fileName;
		//this.expecting = factory.createExpectingBitSet(ast, decision, expecting, "error");
//		factory.defineBitSet(this.expecting);
	}
}
