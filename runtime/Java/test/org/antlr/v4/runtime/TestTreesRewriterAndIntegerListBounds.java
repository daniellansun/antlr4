/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Trees;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Parse-tree text extraction, token-stream rewrite deletion descriptions,
 * and IntegerList range checks.
 */
public class TestTreesRewriterAndIntegerListBounds {

	@Test
	public void nodeTextUsesRuleNamesAndTerminalSymbols() {
		ParserRuleContext rule = new ParserRuleContext() {
			@Override public int getRuleIndex() { return 0; }
		};
		rule.addChild(new TerminalNodeImpl(new CommonToken(1, "x")));
		assertEquals("s", Trees.getNodeText(rule, Arrays.asList("s")));
		assertEquals("x", Trees.getNodeText(rule.getChild(0), Arrays.asList("s")));
		assertEquals("x", Trees.getNodeText(rule.getChild(0), (Parser) null));
	}

	@Test
	public void rewriterDeleteDescribesTheRemovedTokenRange() {
		LexerInterpreter lexer = new LexerInterpreter("L",
			new VocabularyImpl(new String[] { null, "A" }, new String[] { null, "'a'" }),
			Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"),
			buildMatchA(),
			CharStreams.fromString("aa"));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		tokens.fill();
		TokenStreamRewriter rewriter = new TokenStreamRewriter(tokens);
		rewriter.delete(0, 1);
		String text = rewriter.getText();
		assertEquals("", text);
		assertTrue(rewriter.getTokenStream().size() >= 2);
	}

	@Test
	public void integerListRejectsOutOfRangeRemovals() {
		IntegerList list = new IntegerList();
		list.add(1);
		list.add(2);
		list.add(3);
		try {
			list.removeRange(-1, 1);
			fail();
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(3, list.size());
		}
		try {
			list.removeRange(2, 1);
			fail();
		}
		catch (IllegalArgumentException expected) {
			assertEquals(3, list.size());
		}
		list.removeRange(1, 2);
		assertEquals(2, list.size());
		assertEquals(1, list.get(0));
		assertEquals(3, list.get(1));
	}

	private static org.antlr.v4.runtime.atn.ATN buildMatchA() {
		org.antlr.v4.runtime.atn.ATN atn = new org.antlr.v4.runtime.atn.ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 1);
		org.antlr.v4.runtime.atn.TokensStartState tokensStart = new org.antlr.v4.runtime.atn.TokensStartState();
		tokensStart.ruleIndex = -1;
		org.antlr.v4.runtime.atn.RuleStartState ruleStart = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.BasicState mid = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.RuleStopState ruleStop = new org.antlr.v4.runtime.atn.RuleStopState();
		ruleStart.ruleIndex = 0;
		mid.ruleIndex = 0;
		ruleStop.ruleIndex = 0;
		ruleStart.stopState = ruleStop;
		atn.addState(tokensStart);
		atn.addState(ruleStart);
		atn.addState(mid);
		atn.addState(ruleStop);
		tokensStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStart));
		ruleStart.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(mid, 'a'));
		mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStop));
		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { ruleStart };
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { ruleStop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}
}
