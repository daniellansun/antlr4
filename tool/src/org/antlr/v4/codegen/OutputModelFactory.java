/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/**
 * Builds the code-generation output model for one grammar.
 * A controller walks the grammar and calls these methods; extensions
 * may wrap the results afterward.
 */
public interface OutputModelFactory {
	/**
	 * Returns the grammar being generated.
	 *
	 * @return grammar bound to this factory
	 */
	Grammar getGrammar();

	/**
	 * Returns the code generator that owns this factory.
	 *
	 * @return owning code generator
	 */
	@NotNull
	CodeGenerator getGenerator();

	/**
	 * Returns the target that names files and renders labels.
	 *
	 * @return code-generation target
	 */
	@NotNull
	Target getTarget();

	/**
	 * Binds the controller that is driving this factory.
	 *
	 * @param controller active output-model controller
	 */
	void setController(OutputModelController controller);

	/**
	 * Returns the controller bound by {@link #setController}.
	 *
	 * @return active controller, or {@code null} when none has been set
	 */
	OutputModelController getController();

	/**
	 * Builds the parser file model.
	 *
	 * @param fileName target file name
	 * @return parser file model
	 */
	ParserFile parserFile(String fileName);

	/**
	 * Builds the parser recognizer model nested in {@code file}.
	 *
	 * @param file enclosing parser file
	 * @return parser model
	 */
	Parser parser(ParserFile file);

	/**
	 * Builds the lexer file model.
	 *
	 * @param fileName target file name
	 * @return lexer file model
	 */
	LexerFile lexerFile(String fileName);

	/**
	 * Builds the lexer recognizer model nested in {@code file}.
	 *
	 * @param file enclosing lexer file
	 * @return lexer model
	 */
	Lexer lexer(LexerFile file);

	/**
	 * Builds, or returns the already built, rule-function model for {@code r}.
	 *
	 * @param r grammar rule
	 * @return rule-function model
	 */
	RuleFunction rule(Rule r);

	/**
	 * Builds operations emitted after the body of {@code r}.
	 *
	 * @param function rule function being finished
	 * @param r grammar rule
	 * @return postamble operations, or {@code null} when the rule has none
	 */
	List<SrcOp> rulePostamble(RuleFunction function, Rule r);

	// ELEMENT TRIGGERS

	/**
	 * Starts the code block for one alternative.
	 *
	 * @param alt grammar alternative
	 * @param outerMost {@code true} when {@code alt} is an outermost alternative
	 * @return alternative block
	 */
	CodeBlockForAlt alternative(Alternative alt, boolean outerMost);

	/**
	 * Finishes {@code blk} with the operations collected for that alternative.
	 *
	 * @param blk alternative block to finish
	 * @param ops operations that form the alternative body
	 * @return finished block
	 */
	CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, List<SrcOp> ops);

	/**
	 * Builds the block for an empty alternative.
	 *
	 * @param alt empty alternative
	 * @param outerMost {@code true} when {@code alt} is an outermost alternative
	 * @return alternative block
	 */
	CodeBlockForAlt epsilon(Alternative alt, boolean outerMost);

	/**
	 * Builds the operations for a rule reference.
	 *
	 * @param ID rule-reference node
	 * @param label label on the reference, or {@code null}
	 * @param args argument action, or {@code null}
	 * @return operations that invoke the rule
	 */
	List<SrcOp> ruleRef(GrammarAST ID, GrammarAST label, GrammarAST args);

	/**
	 * Builds the operations for a token reference.
	 *
	 * @param ID token-reference node
	 * @param label label on the reference, or {@code null}
	 * @param args argument action, or {@code null}
	 * @return operations that match the token
	 */
	List<SrcOp> tokenRef(GrammarAST ID, GrammarAST label, GrammarAST args);

	/**
	 * Builds the operations for a string-literal reference.
	 *
	 * @param ID string-literal node
	 * @param label label on the literal, or {@code null}
	 * @return operations that match the literal
	 */
	List<SrcOp> stringRef(GrammarAST ID, GrammarAST label);

	/**
	 * Builds the operations for a set match, optionally complemented.
	 *
	 * @param setAST set element
	 * @param label label on the set, or {@code null}
	 * @param invert {@code true} for a complemented set ({@code ~})
	 * @return operations that match the set
	 */
	List<SrcOp> set(GrammarAST setAST, GrammarAST label, boolean invert);

	/**
	 * Builds the operations for a wildcard element.
	 *
	 * @param ast wildcard node
	 * @param labelAST label on the wildcard, or {@code null}
	 * @return operations that match the wildcard
	 */
	List<SrcOp> wildcard(GrammarAST ast, GrammarAST labelAST);

	/**
	 * Builds the operations for an embedded action.
	 *
	 * @param ast action node
	 * @return operations that hold the action
	 */
	List<SrcOp> action(ActionAST ast);

	/**
	 * Builds the operations for a semantic predicate.
	 *
	 * @param ast predicate action
	 * @return operations that hold the predicate
	 */
	List<SrcOp> sempred(ActionAST ast);

	/**
	 * Builds the choice for an alternative block, choosing LL(1) or full ATN.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @param label label on the block, or {@code null}
	 * @return choice model
	 */
	Choice getChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts, GrammarAST label);

	/**
	 * Builds the choice for a {@code ?}, {@code *}, or {@code +} subrule.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return loop or optional choice
	 */
	Choice getEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts);

	/**
	 * Builds an LL(1) alternative block.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @return LL(1) choice
	 */
	Choice getLL1ChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts);

	/**
	 * Builds a full-ATN alternative block.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @return complex choice
	 */
	Choice getComplexChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts);

	/**
	 * Builds an LL(1) subrule.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return LL(1) loop or optional
	 */
	Choice getLL1EBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts);

	/**
	 * Builds a full-ATN subrule.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return complex loop or optional
	 */
	Choice getComplexEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts);

	/**
	 * Builds the inline lookahead test for {@code look}.
	 *
	 * @param look lookahead set
	 * @param blkAST block the test guards
	 * @return test operations
	 */
	List<SrcOp> getLL1Test(IntervalSet look, GrammarAST blkAST);

	/**
	 * Returns whether {@code ID} needs an implicit label because an action
	 * refers to it and {@code op} has no explicit label.
	 *
	 * @param ID referenced element
	 * @param op element operation that would carry the label
	 * @return {@code true} when an implicit label is required
	 */
	boolean needsImplicitLabel(GrammarAST ID, LabeledOp op);

	// CONTEXT INFO

	/**
	 * Returns the root model currently being built.
	 *
	 * @return root model, normally a parser or lexer file
	 */
	OutputModelObject getRoot();

	/**
	 * Returns the rule function currently being built.
	 *
	 * @return current rule function, or {@code null} when none is active
	 */
	RuleFunction getCurrentRuleFunction();

	/**
	 * Returns the outermost alternative currently being built.
	 *
	 * @return current outermost alternative, or {@code null}
	 */
	Alternative getCurrentOuterMostAlt();

	/**
	 * Returns the code block currently being filled.
	 *
	 * @return current block, or {@code null}
	 */
	CodeBlock getCurrentBlock();

	/**
	 * Returns the outermost alternative block currently being filled.
	 *
	 * @return current outermost block, or {@code null}
	 */
	CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock();

	/**
	 * Returns the nesting depth of the code block currently being walked.
	 *
	 * @return code-block nesting level
	 */
	int getCodeBlockLevel();

	/**
	 * Returns the grammar-tree depth of the element currently being walked.
	 *
	 * @return grammar-tree depth
	 */
	int getTreeLevel();

}
