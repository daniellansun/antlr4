/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.TreeWizard;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.AttributeChecks;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Lexer string-literal aliases, label classification, and unused
 * {@link AttributeChecks} callbacks.
 */
public class TestGrammarAliasAndLabelPairs {

	@Test
	public void defAliasRecordsMatchingLexerRulesAndRejectsOthers() throws Exception {
		GrammarAST rule = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		GrammarAST name = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		GrammarAST lit = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		rule.addChild(name);
		rule.addChild(lit);

		TreeWizard wiz = new TreeWizard(new GrammarASTAdaptor(), ANTLRParser.tokenNames);
		List<Tuple2<GrammarAST, GrammarAST>> aliases = new ArrayList<Tuple2<GrammarAST, GrammarAST>>();
		boolean matched = Grammar.defAlias(rule, "(RULE TOKEN_REF STRING_LITERAL)", wiz, aliases);
		assertEquals(matched, !aliases.isEmpty());
		assertFalse(Grammar.defAlias(rule, "(RULE ID STRING_LITERAL)", wiz, aliases));
	}

	@Test
	public void labelPairsClassifyTokenRuleAndLexerStringLabels() throws Exception {
		LexerGrammar lexer = new LexerGrammar("lexer grammar L; A:'a';");
		GrammarAST label = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		GrammarAST stringElem = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		LabelElementPair lexerPair = new LabelElementPair(lexer, label, stringElem, ANTLRParser.ASSIGN);
		assertEquals(LabelType.LEXER_STRING_LABEL, lexerPair.type);
		assertTrue(lexerPair.toString().contains("x"));

		Grammar parser = new Grammar("P.g4", "parser grammar P; s:A;");
		GrammarAST tokenElem = new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		LabelElementPair tokenPair = new LabelElementPair(parser, label, tokenElem, ANTLRParser.ASSIGN);
		assertEquals(LabelType.TOKEN_LABEL, tokenPair.type);
		LabelElementPair listPair = new LabelElementPair(parser, label, tokenElem, ANTLRParser.PLUS_ASSIGN);
		assertEquals(LabelType.TOKEN_LIST_LABEL, listPair.type);

		GrammarAST ruleElem = new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s"));
		LabelElementPair rulePair = new LabelElementPair(parser, label, ruleElem, ANTLRParser.ASSIGN);
		assertEquals(LabelType.RULE_LABEL, rulePair.type);
	}

	@Test
	public void attributeChecksNoOpTemplateCallbacksAcceptAnyExpression() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s:A; A:'a';");
		AttributeChecks checks = new AttributeChecks(g, null, null, null, new CommonToken(ANTLRParser.ACTION, "{;}"));
		checks.templateInstance("t()");
		checks.indirectTemplateInstance("(t())");
		checks.setExprAttribute("x");
		checks.setSTAttribute("st");
		checks.templateExpr("expr");
		assertEquals(0, g.tool.getNumErrors());
	}
}
