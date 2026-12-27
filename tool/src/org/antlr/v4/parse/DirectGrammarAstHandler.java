/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.List;

/**
 * Lightweight callback base class driven by {@link DirectGrammarAstWalker},
 * mirroring {@link GrammarTreeVisitor}'s context fields and lifecycle callbacks
 * without extending ANTLR 3's {@code TreeParser} or classloading its generated
 * DFA tables.
 *
 * @since 4.13.2.25
 */
public abstract class DirectGrammarAstHandler {
	/**
	 * Grammar name of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public String grammarName;
	/**
	 * Current rule AST of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public GrammarAST currentRuleAST;
	/**
	 * Current mode name of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public String currentModeName = LexerGrammar.DEFAULT_MODE_NAME;
	/**
	 * Current rule name of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public String currentRuleName;
	/**
	 * Current outer alt root of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public GrammarAST currentOuterAltRoot;
	/**
	 * Current outer alt number of this direct grammar AST handler.
	 * @since 4.13.2.25
	 */
	public int currentOuterAltNumber = 1;

	/**
	 * Called with the grammar root and its name before prequels are walked.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) { }
	/**
	 * Called after options, imports, tokens, and channels have been walked.
	 *
	 * @param firstPrequel first prequel construct, or {@code null} when the grammar has none
	 * @since 4.13.2.25
	 */
	public void finishPrequels(GrammarAST firstPrequel) { }
	/**
	 * Called after the whole grammar has been walked.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void finishGrammar(GrammarRootAST root, GrammarAST ID) { }

	/**
	 * Called for one grammar-level option assignment.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) { }
	/**
	 * Called for one rule-level option assignment.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) { }
	/**
	 * Called for one block-level option assignment.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	public void blockOption(GrammarAST ID, GrammarAST valueAST) { }
	/**
	 * Called for a name declared in a {@code tokens} block.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void defineToken(GrammarAST ID) { }
	/**
	 * Called for a name declared in a {@code channels} block.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void defineChannel(GrammarAST ID) { }
	/**
	 * Called for a named action such as {@code @header} or {@code @members}.
	 *
	 * @param scope scope of a named action, such as {@code header} or {@code members}
	 * @param ID the {@code GrammarAST} value
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) { }
	/**
	 * Called for one {@code import} of grammar {@code ID}, with {@code label} set when the import is labeled.
	 *
	 * @param label label AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void importGrammar(GrammarAST label, GrammarAST ID) { }

	/**
	 * Called when a {@code channels} block is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterChannelsSpec(GrammarAST tree) { }
	/**
	 * Called when a lexer mode is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterMode(GrammarAST tree) { }
	/**
	 * Called when a lexer mode is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitMode(GrammarAST tree) { }
	/**
	 * Called for the mode declaration itself.
	 *
	 * @param m the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void modeDef(GrammarAST m, GrammarAST ID) { }

	/**
	 * Called before the rules of a grammar or mode are walked.
	 *
	 * @param rules the rules
	 * @since 4.13.2.25
	 */
	public void discoverRules(GrammarAST rules) { }
	/**
	 * Called after the rules of a grammar or mode have been walked.
	 *
	 * @param rules the rules
	 * @since 4.13.2.25
	 */
	public void finishRules(GrammarAST rules) { }
	/**
	 * Called at the start of a parser rule, with its arguments, returns, locals, and block.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param arg argument of a lexer command or rule reference
	 * @param returns returns clause of the rule, or {@code null}
	 * @param thrws throws clause of the rule, or {@code null}
	 * @param options options block, or {@code null}
	 * @param locals locals clause of the rule, or {@code null}
	 * @param actions named actions on the rule
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	public void discoverRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns, GrammarAST thrws,
							 GrammarAST options, ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block) { }
	/**
	 * Called after a parser rule has been walked.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	public void finishRule(RuleAST rule, GrammarAST ID, GrammarAST block) { }
	/**
	 * Called at the start of a lexer rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block) { }
	/**
	 * Called at the start of a lexer rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param options options block, or {@code null}
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST options, GrammarAST block) {
		discoverLexerRule(rule, ID, modifiers, block);
	}
	/**
	 * Called after a lexer rule has been walked.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	public void finishLexerRule(RuleAST rule, GrammarAST ID, GrammarAST block) { }
	/**
	 * Called when the walker leaves a lexer rule node.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitLexerRule(GrammarAST tree) { }

	/**
	 * Called for a rule-level {@code catch} clause.
	 *
	 * @param arg argument of a lexer command or rule reference
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	public void ruleCatch(GrammarAST arg, ActionAST action) { }
	/**
	 * Called for a rule-level {@code finally} action.
	 *
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	public void finallyAction(ActionAST action) { }
	/**
	 * Called at the start of an outermost alternative.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	public void discoverOuterAlt(AltAST alt) { }
	/**
	 * Called after an outermost alternative has been walked.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	public void finishOuterAlt(AltAST alt) { }
	/**
	 * Called at the start of an alternative, including a nested one.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	public void discoverAlt(AltAST alt) { }
	/**
	 * Called after an alternative has been walked.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	public void finishAlt(AltAST alt) { }

	/**
	 * Called when an alternative node is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterAlternative(AltAST tree) { }
	/**
	 * Called when an alternative node is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitAlternative(AltAST tree) { }
	/**
	 * Called when a rule element is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterElement(GrammarAST tree) { }
	/**
	 * Called when a rule element is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitElement(GrammarAST tree) { }
	/**
	 * Called when a block set is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterBlockSet(GrammarAST tree) { }
	/**
	 * Called when a block set is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitBlockSet(GrammarAST tree) { }
	/**
	 * Called when a subrule is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitSubrule(GrammarAST tree) { }

	/**
	 * Called when a lexer alternative is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterLexerAlternative(GrammarAST tree) { }
	/**
	 * Called when a lexer alternative is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitLexerAlternative(GrammarAST tree) { }
	/**
	 * Called when a lexer element is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterLexerElement(GrammarAST tree) { }
	/**
	 * Called when a lexer element is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitLexerElement(GrammarAST tree) { }
	/**
	 * Called when a labeled lexer element is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterLabeledLexerElement(GrammarAST tree) { }
	/**
	 * Called when a lexer subrule is left.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void exitLexerSubrule(GrammarAST tree) { }
	/**
	 * Called when a lexer command is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterLexerCommand(GrammarAST tree) { }
	/**
	 * Called when a terminal is entered.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	public void enterTerminal(GrammarAST tree) { }

	/**
	 * Called for a rule reference, with {@code arg} set when arguments are present.
	 *
	 * @param ref referencing AST node
	 * @param arg argument of a lexer command or rule reference
	 * @since 4.13.2.25
	 */
	public void ruleRef(GrammarAST ref, ActionAST arg) { }
	/**
	 * Called for a token reference.
	 *
	 * @param ref referencing AST node
	 * @since 4.13.2.25
	 */
	public void tokenRef(TerminalAST ref) { }
	/**
	 * Called for an option on element {@code t}.
	 *
	 * @param t the {@code GrammarASTWithOptions} value
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) { }
	/**
	 * Called for a string literal used as a terminal.
	 *
	 * @param ref referencing AST node
	 * @since 4.13.2.25
	 */
	public void stringRef(TerminalAST ref) { }
	/**
	 * Called for a wildcard element.
	 *
	 * @param ref referencing AST node
	 * @since 4.13.2.25
	 */
	public void wildcardRef(GrammarAST ref) { }
	/**
	 * Called for an action embedded in an alternative.
	 *
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	public void actionInAlt(ActionAST action) { }
	/**
	 * Called for a semantic predicate embedded in an alternative.
	 *
	 * @param pred semantic predicate
	 * @since 4.13.2.25
	 */
	public void sempredInAlt(PredAST pred) { }
	/**
	 * Called for a label {@code ID} attached to {@code element} with operator {@code op}.
	 *
	 * @param op the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 * @param element element the label names
	 * @since 4.13.2.25
	 */
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) { }
	/**
	 * Called for a lexer command that takes an argument, in outer alternative {@code outerAltNumber}.
	 *
	 * @param outerAltNumber 1-based number of the enclosing outer alternative
	 * @param ID the {@code GrammarAST} value
	 * @param arg argument of a lexer command or rule reference
	 * @since 4.13.2.25
	 */
	public void lexerCallCommand(int outerAltNumber, GrammarAST ID, GrammarAST arg) { }
	/**
	 * Called for a lexer command with no argument, in outer alternative {@code outerAltNumber}.
	 *
	 * @param outerAltNumber 1-based number of the enclosing outer alternative
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	public void lexerCommand(int outerAltNumber, GrammarAST ID) { }
}
