/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link RuleBytecodeEstimator} and
 * {@link JavaFastPathPerfLint} guard branches.
 */
public class TestRuleBytecodeEstimator {

	@Test
	public void testEstimateBoundsAndMonotonicity() {
		Tool tool = new Tool();
		String text =
			"grammar EstTest;\n" +
			"@members { boolean p() { return true; } }\n" +
			"small : ID ;\n" +
			"medium : (ID | INT) { int x = 1; } ({p()}? 'a' | 'b') small ;\n" +
			"setRule : ('a' | 'b' | 'c' | 'd') ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n";
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		g.fileName = "EstTest.g4";
		tool.process(g, false);

		int smallEst = RuleBytecodeEstimator.estimate(g, g.getRule("small").index);
		int mediumEst = RuleBytecodeEstimator.estimate(g, g.getRule("medium").index);
		int setEst = RuleBytecodeEstimator.estimate(g, g.getRule("setRule").index);

		assertTrue("small rule estimate must exceed BASE_COST", smallEst > RuleBytecodeEstimator.BASE_COST);
		assertTrue("medium rule must exceed small rule (" + mediumEst + " vs " + smallEst + ")",
			mediumEst > smallEst);
		assertTrue("set rule estimate must exceed BASE_COST", setEst > RuleBytecodeEstimator.BASE_COST);
		assertEquals(0, RuleBytecodeEstimator.estimate(g, -1));
		assertEquals(0, RuleBytecodeEstimator.estimate(g, 999));

		// Null ATN guard
		g.atn = null;
		assertEquals(0, RuleBytecodeEstimator.estimate(g, 0));
		assertTrue(JavaFastPathPerfLint.analyze(null).isEmpty());
		assertTrue(JavaFastPathPerfLint.analyze(g).isEmpty());
	}

	@Test
	public void testJavaFastPathPerfLintSkipsLexerGrammar() {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString("lexer grammar L; A : 'a' ;");
		Grammar lg = tool.createGrammar(root);
		assertTrue(lg instanceof LexerGrammar);
		tool.process(lg, false);
		assertTrue(JavaFastPathPerfLint.analyze(lg).isEmpty());
	}
}
