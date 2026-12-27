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
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/**
 * Base factory whose element methods return {@code null} or the input unchanged.
 * Subclasses override only the operations they implement.
 */
public abstract class BlankOutputModelFactory implements OutputModelFactory {
	/**
	 * Returns no parser file.
	 *
	 * @param fileName ignored
	 * @return {@code null}
	 */
	@Override
	public ParserFile parserFile(String fileName) { return null; }

	/**
	 * Returns no parser model.
	 *
	 * @param file ignored
	 * @return {@code null}
	 */
	@Override
	public Parser parser(ParserFile file) { return null; }

	/**
	 * Returns no rule function.
	 *
	 * @param r ignored
	 * @return {@code null}
	 */
	@Override
	public RuleFunction rule(Rule r) { return null; }

	/**
	 * Returns no rule postamble.
	 *
	 * @param function ignored
	 * @param r ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> rulePostamble(RuleFunction function, Rule r) { return null; }

	/**
	 * Returns no lexer file.
	 *
	 * @param fileName ignored
	 * @return {@code null}
	 */
	@Override
	public LexerFile lexerFile(String fileName) { return null; }

	/**
	 * Returns no lexer model.
	 *
	 * @param file ignored
	 * @return {@code null}
	 */
	@Override
	public Lexer lexer(LexerFile file) { return null; }

	// ALTERNATIVES / ELEMENTS

	/**
	 * Returns no alternative block.
	 *
	 * @param alt ignored
	 * @param outerMost ignored
	 * @return {@code null}
	 */
	@Override
	public CodeBlockForAlt alternative(Alternative alt, boolean outerMost) { return null; }

	/**
	 * Returns {@code blk} without storing {@code ops}.
	 *
	 * @param blk alternative block
	 * @param ops ignored
	 * @return {@code blk}
	 */
	@Override
	public CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, List<SrcOp> ops) { return blk; }

	/**
	 * Returns no empty-alternative block.
	 *
	 * @param alt ignored
	 * @param outerMost ignored
	 * @return {@code null}
	 */
	@Override
	public CodeBlockForAlt epsilon(Alternative alt, boolean outerMost) { return null; }

	/**
	 * Returns no rule-reference operations.
	 *
	 * @param ID ignored
	 * @param label ignored
	 * @param args ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> ruleRef(GrammarAST ID, GrammarAST label, GrammarAST args) { return null; }

	/**
	 * Returns no token-reference operations.
	 *
	 * @param ID ignored
	 * @param label ignored
	 * @param args ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> tokenRef(GrammarAST ID, GrammarAST label, GrammarAST args) { return null; }

	/**
	 * Delegates to {@link #tokenRef} with no argument action.
	 *
	 * @param ID string-literal node
	 * @param label label, or {@code null}
	 * @return result of {@link #tokenRef}
	 */
	@Override
	public List<SrcOp> stringRef(GrammarAST ID, GrammarAST label) { return tokenRef(ID, label, null); }

	/**
	 * Returns no set-match operations.
	 *
	 * @param setAST ignored
	 * @param label ignored
	 * @param invert ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> set(GrammarAST setAST, GrammarAST label, boolean invert) {	return null; }

	/**
	 * Returns no wildcard operations.
	 *
	 * @param ast ignored
	 * @param labelAST ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> wildcard(GrammarAST ast, GrammarAST labelAST) { return null; }

	// ACTIONS

	/**
	 * Returns no action operations.
	 *
	 * @param ast ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> action(ActionAST ast) { return null; }

	/**
	 * Returns no predicate operations.
	 *
	 * @param ast ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> sempred(ActionAST ast) { return null; }

	// BLOCKS

	/**
	 * Returns no choice block.
	 *
	 * @param blkAST ignored
	 * @param alts ignored
	 * @param label ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts, GrammarAST label) { return null; }

	/**
	 * Returns no subrule block.
	 *
	 * @param ebnfRoot ignored
	 * @param alts ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) { return null; }

	/**
	 * Returns no LL(1) choice.
	 *
	 * @param blkAST ignored
	 * @param alts ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getLL1ChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts) { return null; }

	/**
	 * Returns no full-ATN choice.
	 *
	 * @param blkAST ignored
	 * @param alts ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getComplexChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts) { return null; }

	/**
	 * Returns no LL(1) subrule.
	 *
	 * @param ebnfRoot ignored
	 * @param alts ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getLL1EBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) { return null; }

	/**
	 * Returns no full-ATN subrule.
	 *
	 * @param ebnfRoot ignored
	 * @param alts ignored
	 * @return {@code null}
	 */
	@Override
	public Choice getComplexEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) { return null; }

	/**
	 * Returns no lookahead test.
	 *
	 * @param look ignored
	 * @param blkAST ignored
	 * @return {@code null}
	 */
	@Override
	public List<SrcOp> getLL1Test(IntervalSet look, GrammarAST blkAST) { return null; }

	/**
	 * Reports that no implicit label is required.
	 *
	 * @param ID ignored
	 * @param op ignored
	 * @return {@code false}
	 */
	@Override
	public boolean needsImplicitLabel(GrammarAST ID, LabeledOp op) { return false; }
}

