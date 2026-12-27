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
	public String grammarName;
	public GrammarAST currentRuleAST;
	public String currentModeName = LexerGrammar.DEFAULT_MODE_NAME;
	public String currentRuleName;
	public GrammarAST currentOuterAltRoot;
	public int currentOuterAltNumber = 1;

	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) { }
	public void finishPrequels(GrammarAST firstPrequel) { }
	public void finishGrammar(GrammarRootAST root, GrammarAST ID) { }

	public void grammarOption(GrammarAST ID, GrammarAST valueAST) { }
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) { }
	public void blockOption(GrammarAST ID, GrammarAST valueAST) { }
	public void defineToken(GrammarAST ID) { }
	public void defineChannel(GrammarAST ID) { }
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) { }
	public void importGrammar(GrammarAST label, GrammarAST ID) { }

	public void enterChannelsSpec(GrammarAST tree) { }
	public void enterMode(GrammarAST tree) { }
	public void exitMode(GrammarAST tree) { }
	public void modeDef(GrammarAST m, GrammarAST ID) { }

	public void discoverRules(GrammarAST rules) { }
	public void finishRules(GrammarAST rules) { }
	public void discoverRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns, GrammarAST thrws,
							 GrammarAST options, ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block) { }
	public void finishRule(RuleAST rule, GrammarAST ID, GrammarAST block) { }
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block) { }
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST options, GrammarAST block) {
		discoverLexerRule(rule, ID, modifiers, block);
	}
	public void finishLexerRule(RuleAST rule, GrammarAST ID, GrammarAST block) { }
	public void exitLexerRule(GrammarAST tree) { }

	public void ruleCatch(GrammarAST arg, ActionAST action) { }
	public void finallyAction(ActionAST action) { }
	public void discoverOuterAlt(AltAST alt) { }
	public void finishOuterAlt(AltAST alt) { }
	public void discoverAlt(AltAST alt) { }
	public void finishAlt(AltAST alt) { }

	public void enterAlternative(AltAST tree) { }
	public void exitAlternative(AltAST tree) { }
	public void enterElement(GrammarAST tree) { }
	public void exitElement(GrammarAST tree) { }
	public void enterBlockSet(GrammarAST tree) { }
	public void exitBlockSet(GrammarAST tree) { }
	public void exitSubrule(GrammarAST tree) { }

	public void enterLexerAlternative(GrammarAST tree) { }
	public void exitLexerAlternative(GrammarAST tree) { }
	public void enterLexerElement(GrammarAST tree) { }
	public void exitLexerElement(GrammarAST tree) { }
	public void enterLabeledLexerElement(GrammarAST tree) { }
	public void exitLexerSubrule(GrammarAST tree) { }
	public void enterLexerCommand(GrammarAST tree) { }
	public void enterTerminal(GrammarAST tree) { }

	public void ruleRef(GrammarAST ref, ActionAST arg) { }
	public void tokenRef(TerminalAST ref) { }
	public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) { }
	public void stringRef(TerminalAST ref) { }
	public void wildcardRef(GrammarAST ref) { }
	public void actionInAlt(ActionAST action) { }
	public void sempredInAlt(PredAST pred) { }
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) { }
	public void lexerCallCommand(int outerAltNumber, GrammarAST ID, GrammarAST arg) { }
	public void lexerCommand(int outerAltNumber, GrammarAST ID) { }
}
