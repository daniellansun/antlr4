/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.Map;

/**
 * Direct AST checker for undefined rule references in {@link Tool#checkForRuleIssues},
 * replacing the anonymous {@link GrammarTreeVisitor} subclass without classloading
 * ANTLR 3's 57-class visitor hierarchy on valid grammar trees.
 */
final class DirectRuleIssueChecker {
	private DirectRuleIssueChecker() {
	}

	static boolean hasUndefinedRefs(final Grammar g,
									final Map<String, RuleAST> ruleToAST,
									final ErrorManager errMgr)
	{
		final boolean[] badref = new boolean[] { false };
		DirectGrammarAstHandler checker = new DirectGrammarAstHandler() {
			@Override
			public void tokenRef(TerminalAST ref) {
				if (checkTokenRef(g, ruleToAST, errMgr, ref, currentRuleName)) {
					badref[0] = true;
				}
			}

			@Override
			public void ruleRef(GrammarAST ref, ActionAST arg) {
				if (checkRuleRef(ruleToAST, errMgr, ref, currentRuleName)) {
					badref[0] = true;
				}
			}
		};
		try {
			DirectGrammarAstWalker.visitGrammar(g.ast, checker);
			return badref[0];
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacyFallback.check(g, ruleToAST, errMgr);
		}
	}

	static boolean checkTokenRef(Grammar g,
								 Map<String, RuleAST> ruleToAST,
								 ErrorManager errMgr,
								 TerminalAST ref,
								 String currentRuleName)
	{
		return !"EOF".equals(ref.getText())
			&& g.isLexer()
			&& checkRuleRef(ruleToAST, errMgr, ref, currentRuleName);
	}

	static boolean checkRuleRef(Map<String, RuleAST> ruleToAST,
								ErrorManager errMgr,
								GrammarAST ref,
								String currentRuleName)
	{
		RuleAST ruleAST = ruleToAST.get(ref.getText());
		String fileName = ref.getToken().getInputStream().getSourceName();
		if (Character.isUpperCase(currentRuleName.charAt(0))
				&& Character.isLowerCase(ref.getText().charAt(0))) {
			errMgr.grammarError(ErrorType.PARSER_RULE_REF_IN_LEXER_RULE,
								fileName, ref.getToken(), ref.getText(), currentRuleName);
			return true;
		}
		if (ruleAST == null) {
			errMgr.grammarError(ErrorType.UNDEFINED_RULE_REF,
								fileName, ref.token, ref.getText());
			return true;
		}
		return false;
	}

	private static final class LegacyFallback {
		static boolean check(final Grammar g,
							 final Map<String, RuleAST> ruleToAST,
							 final ErrorManager errMgr)
		{
			final boolean[] badref = new boolean[] { false };
			GrammarTreeVisitor chk = new GrammarTreeVisitor() {
				@Override
				public void tokenRef(TerminalAST ref) {
					if (checkTokenRef(g, ruleToAST, errMgr, ref, currentRuleName)) {
						badref[0] = true;
					}
				}

				@Override
				public void ruleRef(GrammarAST ref, ActionAST arg) {
					if (checkRuleRef(ruleToAST, errMgr, ref, currentRuleName)) {
						badref[0] = true;
					}
				}

				@Override
				public ErrorManager getErrorManager() {
					return errMgr;
				}
			};
			chk.visitGrammar(g.ast);
			return badref[0];
		}
	}
}
