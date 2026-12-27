/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;


import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** Filter list of SrcOps and return; default is pass-through filter */
public class CodeGeneratorExtension {
	/**
	 * Factory whose results this extension filters.
	 */
	public OutputModelFactory factory;

	/**
	 * Stores the factory this extension filters.
	 *
	 * @param factory output-model factory
	 */
	public CodeGeneratorExtension(OutputModelFactory factory) {
		this.factory = factory;
	}

	/**
	 * Returns the parser file unchanged.
	 *
	 * @param f parser file model
	 * @return {@code f}
	 */
	public ParserFile parserFile(ParserFile f) { return f; }

	/**
	 * Returns the parser model unchanged.
	 *
	 * @param p parser model
	 * @return {@code p}
	 */
	public Parser parser(Parser p) { return p; }

	/**
	 * Returns the lexer file unchanged.
	 *
	 * @param f lexer file model
	 * @return {@code f}
	 */
	public LexerFile lexerFile(LexerFile f) { return f; }

	/**
	 * Returns the lexer model unchanged.
	 *
	 * @param l lexer model
	 * @return {@code l}
	 */
	public Lexer lexer(Lexer l) { return l; }

	/**
	 * Returns the rule function unchanged.
	 *
	 * @param rf rule function
	 * @return {@code rf}
	 */
	public RuleFunction rule(RuleFunction rf) { return rf; }

	/**
	 * Returns the rule postamble unchanged.
	 *
	 * @param ops postamble operations
	 * @return {@code ops}
	 */
	public List<SrcOp> rulePostamble(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the alternative block unchanged.
	 *
	 * @param blk alternative block
	 * @param outerMost {@code true} when the block is outermost
	 * @return {@code blk}
	 */
	public CodeBlockForAlt alternative(CodeBlockForAlt blk, boolean outerMost) { return blk; }

	/**
	 * Returns the finished alternative unchanged.
	 *
	 * @param blk alternative block
	 * @param outerMost {@code true} when the block is outermost
	 * @return {@code blk}
	 */
	public CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, boolean outerMost) { return blk; }

	/**
	 * Returns the empty-alternative block unchanged.
	 *
	 * @param blk empty-alternative block
	 * @return {@code blk}
	 */
	public CodeBlockForAlt epsilon(CodeBlockForAlt blk) { return blk; }

	/**
	 * Returns the rule-reference operations unchanged.
	 *
	 * @param ops rule-reference operations
	 * @return {@code ops}
	 */
	public List<SrcOp> ruleRef(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the token-reference operations unchanged.
	 *
	 * @param ops token-reference operations
	 * @return {@code ops}
	 */
	public List<SrcOp> tokenRef(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the set-match operations unchanged.
	 *
	 * @param ops set-match operations
	 * @return {@code ops}
	 */
	public List<SrcOp> set(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the string-literal operations unchanged.
	 *
	 * @param ops string-literal operations
	 * @return {@code ops}
	 */
	public List<SrcOp> stringRef(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the wildcard operations unchanged.
	 *
	 * @param ops wildcard operations
	 * @return {@code ops}
	 */
	public List<SrcOp> wildcard(List<SrcOp> ops) { return ops; }

	// ACTIONS

	/**
	 * Returns the action operations unchanged.
	 *
	 * @param ops action operations
	 * @return {@code ops}
	 */
	public List<SrcOp> action(List<SrcOp> ops) { return ops; }

	/**
	 * Returns the predicate operations unchanged.
	 *
	 * @param ops predicate operations
	 * @return {@code ops}
	 */
	public List<SrcOp> sempred(List<SrcOp> ops) { return ops; }

	// BLOCKS

	/**
	 * Returns the choice unchanged.
	 *
	 * @param c choice model
	 * @return {@code c}
	 */
	public Choice getChoiceBlock(Choice c) { return c; }

	/**
	 * Returns the subrule choice unchanged.
	 *
	 * @param c subrule choice
	 * @return {@code c}
	 */
	public Choice getEBNFBlock(Choice c) { return c; }

	/**
	 * Does not request an extra implicit label.
	 *
	 * @param ID referenced element
	 * @param op element operation
	 * @return {@code false}
	 */
	public boolean needsImplicitLabel(GrammarAST ID, LabeledOp op) { return false; }
}
