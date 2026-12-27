/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

/** A simple visitor, based upon the classic double dispatch method,
 *  for walking GrammarAST trees resulting from parsing ANTLR grammars.
 *  There is also the GrammarTreeVisitor.g tree grammar that looks for
 *  subtree patterns and fires off high-level events as opposed to
 *  "found node" events like this visitor does. Also, like all
 *  visitors, the users of this interface are required to implement
 *  the node visitation of the children. The GrammarTreeVisitor mechanism
 *  fires events and the user is not required to do any walking code.
 *
 *  GrammarAST t = ...;
 *  GrammarASTVisitor v = new ...;
 *  t.visit(v);
 */
public interface GrammarASTVisitor {
	/** This is the generic visitor method that will be invoked
	 *  for any other kind of AST node not covered by the other visit methods.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(GrammarAST node);

	/**
	 * Visits the root of a grammar.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(GrammarRootAST node);
	/**
	 * Visits a rule node.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(RuleAST node);

	/**
	 * Visits a block node.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(BlockAST node);
	/**
	 * Visits an optional block.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(OptionalBlockAST node);
	/**
	 * Visits a one-or-more block.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(PlusBlockAST node);
	/**
	 * Visits a zero-or-more block.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(StarBlockAST node);

	/**
	 * Visits an alternative.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(AltAST node);

	/**
	 * Visits a negated element.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(NotAST node);
	/**
	 * Visits a semantic predicate.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(PredAST node);
	/**
	 * Visits a character range.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(RangeAST node);
	/**
	 * Visits a lexer set.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(SetAST node);
	/**
	 * Visits a rule reference.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(RuleRefAST node);
	/**
	 * Visits a terminal.
	 *
	 * @param node grammar AST node for this construct
	 * @return the value returned by the visitor
	 */
	Object visit(TerminalAST node);
}
