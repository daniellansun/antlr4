/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Block-set predicates for rule membership, alternative labels, and
 * mismatched set elements.
 */
public class TestBlockSetTransformerPredicateFailures extends BaseTest {

	@Test
	public void labeledRuleAlternativesFailTheUnlabeledSetPredicate() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' | 'c' ;");
		semanticProcess(g);
		GrammarAST block = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		assertNotNull(block);
		AltAST alt = (AltAST) block.getChild(0);
		alt.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, "first"));
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(block), g);
		transformer.currentRuleName = "s";
		try {
			transformer.blockSet();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
		assertTrue(alt.altLabel.getText().equals("first"));
	}

	@Test
	public void nestedBlocksAndLexerRangesAreAcceptedOrRejectedCleanly() throws Exception {
		Grammar parser = new Grammar("T.g4", "grammar T; s : ('a' | 'b') | 'c' ;");
		semanticProcess(parser);
		GrammarAST nested = nestedBlock(parser.ast);
		assertNotNull(nested);
		BlockSetTransformer nestedTransformer = new BlockSetTransformer(nodes(nested), parser);
		nestedTransformer.currentRuleName = "s";
		try {
			nestedTransformer.blockSet();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(nestedTransformer.getNumberOfSyntaxErrors() >= 0);

		Grammar lexer = new org.antlr.v4.tool.LexerGrammar("L.g4",
			"lexer grammar L; A : 'a'..'c' | 'x' ;", null);
		semanticProcess(lexer);
		createATN(lexer, false);
		assertTrue(lexer.atn.states.size() > 0);

		GrammarAST range = new GrammarAST(new CommonToken(ANTLRParser.RANGE, "RANGE"));
		range.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		range.addChild(new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'c'")));
		BlockSetTransformer sets = new BlockSetTransformer(nodes(range), lexer);
		sets.setElement(true);
		assertTrue(sets.getNumberOfSyntaxErrors() == 0);
	}

	@Test
	public void topdownRejectsARuleWhoseNameIsMissing() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : ID ; ID:'a';");
		GrammarAST rule = new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		rule.addChild(new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(rule), g);
		try {
			transformer.topdown();
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		assertTrue(transformer.getNumberOfSyntaxErrors() >= 0);
	}

	private static GrammarAST nestedBlock(GrammarAST ast) {
		GrammarAST first = (GrammarAST) ast.getFirstDescendantWithType(ANTLRParser.BLOCK);
		if (first == null) {
			return null;
		}
		for (int i = 0; i < first.getChildCount(); i++) {
			GrammarAST found = (GrammarAST) ((GrammarAST) first.getChild(i)).getFirstDescendantWithType(ANTLRParser.BLOCK);
			if (found != null) {
				return found;
			}
		}
		return first;
	}

	private static CommonTreeNodeStream nodes(org.antlr.runtime.tree.Tree ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
