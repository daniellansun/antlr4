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

		// LabelElementPair L56: element containing neither token nor RULE_REF descendant
		GrammarAST actionElem = new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		LabelElementPair actPair = new LabelElementPair(parser, label, actionElem, ANTLRParser.ASSIGN);
		assertEquals(null, actPair.type);
	}

	@Test
	public void lexerAliasExtractorHandlesEmptyMalshapedAndDualCommands() throws Exception {
		// L38: grammar AST with zero rules returns null
		org.antlr.v4.tool.ast.GrammarRootAST emptyRoot = new org.antlr.v4.tool.ast.GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		assertEquals(null, GrammarLexerAliasExtractor.extract(emptyRoot));

		// Valid dual-command forms (L98 SEMPRED, L120 call2+0-child, 0-child+call2, 0-child+0-child, call2+call2 rejected)
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar AliasDual;\n" +
			"A : 'a' {true}? ;\n" +
			"B : 'b' -> skip, pushMode(M) ;\n" +
			"C : 'c' -> pushMode(M), skip ;\n" +
			"D : 'd' -> skip, popMode ;\n" +
			"E : 'e' -> pushMode(M), type(A) ;\n" +
			"mode M;\n" +
			"F : 'f' -> popMode ;\n");
		List<Tuple2<GrammarAST, GrammarAST>> extracted = GrammarLexerAliasExtractor.extract(lg.ast);
		assertTrue(extracted.size() >= 4);

		// Synthetic ASTs exercising defensive guards in extractLiteral (L70), extractAltLiteral (L98),
		// extractLexerAltActionLiteral (L108, L120), and isLexerActionCall2 (L126)
		org.antlr.v4.tool.ast.GrammarRootAST synthRoot = new org.antlr.v4.tool.ast.GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		GrammarAST rulesNode = new GrammarAST(new CommonToken(ANTLRParser.RULES, "RULES"));
		synthRoot.addChild(rulesNode);

		// Rule with null block (L70)
		GrammarAST rNullBlk = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rNullBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R1")));
		rNullBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		rNullBlk.getChildren().set(1, null);
		rulesNode.addChild(rNullBlk);

		// Rule with non-BLOCK 2nd child (L70)
		GrammarAST rNonBlk = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rNonBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R2")));
		rNonBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notBlk")));
		rulesNode.addChild(rNonBlk);

		// Rule with ACTION tail carrying a child (L98 tail.getChildCount() != 0)
		GrammarAST rActChild = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rActChild.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R3")));
		GrammarAST blk3 = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST alt3 = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt3.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		GrammarAST actWithKid = new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		actWithKid.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "k")));
		alt3.addChild(actWithKid);
		blk3.addChild(alt3);
		rActChild.addChild(blk3);
		rulesNode.addChild(rActChild);

		// Rule with LEXER_ALT_ACTION having non-ALT child(0) (L108) and non-LEXER_ACTION_CALL cmd with kids (L126)
		GrammarAST rBadLexAct = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rBadLexAct.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R4")));
		GrammarAST blk4 = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST laa1 = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		laa1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notAlt")));
		laa1.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "skip")));
		blk4.addChild(laa1);
		rBadLexAct.addChild(blk4);
		rulesNode.addChild(rBadLexAct);

		GrammarAST rBadCmd = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rBadCmd.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R5")));
		GrammarAST blk5 = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST laa2 = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		GrammarAST alt5 = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt5.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'y'")));
		laa2.addChild(alt5);
		GrammarAST nonCallWithKid = new GrammarAST(new CommonToken(ANTLRParser.ID, "bogus"));
		nonCallWithKid.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "k1")));
		laa2.addChild(nonCallWithKid);
		laa2.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "skip")));
		blk5.addChild(laa2);
		rBadCmd.addChild(blk5);
		rulesNode.addChild(rBadCmd);

		// R6: c1 has 0 kids, c2 is non-call with kids (L120 c1==0 && !c2Ok)
		GrammarAST rBadCmd2 = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rBadCmd2.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R6")));
		GrammarAST blk6 = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST laa3 = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		GrammarAST alt6 = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt6.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		laa3.addChild(alt6);
		laa3.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "skip")));
		laa3.addChild(nonCallWithKid.dupTree());
		blk6.addChild(laa3);
		rBadCmd2.addChild(blk6);
		rulesNode.addChild(rBadCmd2);

		// R7: c1 is valid LEXER_ACTION_CALL(type, FOO), c2 has kids (L120 isCall2(c1) && c2.childCount != 0)
		GrammarAST rBadCmd3 = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rBadCmd3.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "R7")));
		GrammarAST blk7 = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST laa4 = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		GrammarAST alt7 = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt7.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'w'")));
		laa4.addChild(alt7);
		GrammarAST validCall = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL"));
		validCall.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "type")));
		validCall.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "FOO")));
		laa4.addChild(validCall);
		laa4.addChild(nonCallWithKid.dupTree());
		blk7.addChild(laa4);
		rBadCmd3.addChild(blk7);
		rulesNode.addChild(rBadCmd3);

		assertTrue(GrammarLexerAliasExtractor.extract(synthRoot).isEmpty());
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
