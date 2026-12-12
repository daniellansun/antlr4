/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Lexer element-frequency paths are not used by the Java parser codegen
 * walker. These tests drive them with a real grammar and check the counts.
 */
public class TestElementFrequenciesVisitorBehavior {

	@Test
	public void lexerAlternativeClipsRepeatedElementsAndClearsClosureMinimum() throws Exception {
		Grammar g = new org.antlr.v4.tool.LexerGrammar("lexer grammar L;\nA : 'a' ;\n");
		ElementFrequenciesVisitor visitor = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));
		TerminalAST a = null;
		for (org.antlr.v4.tool.ast.GrammarAST node : g.ast.getAllChildrenWithType(ANTLRParser.STRING_LITERAL)) {
			if (node instanceof TerminalAST) a = (TerminalAST) node;
		}
		if (a == null) {
			for (org.antlr.v4.tool.ast.GrammarAST node : g.ast.getNodesWithType(ANTLRParser.STRING_LITERAL)) {
				if (node instanceof TerminalAST) a = (TerminalAST) node;
			}
		}
		assertNotNull(a);
		GrammarAST closure = new GrammarAST(new CommonToken(ANTLRParser.CLOSURE, "*"));

		visitor.enterLexerAlternative(closure);
		visitor.enterLexerElement(closure);
		visitor.stringRef(a);
		visitor.stringRef(a);
		visitor.exitLexerElement(closure);
		visitor.exitLexerSubrule(closure);
		visitor.exitLexerAlternative(closure);

		assertEquals(visitor.frequencies.toString(), 1, visitor.frequencies.peek().size());
		String literal = visitor.frequencies.peek().keySet().iterator().next();
		assertEquals(2, visitor.frequencies.peek().count(literal));
		assertEquals(0, visitor.getMinFrequencies().count(literal));

		GrammarAST plus = new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"));
		visitor.enterLexerAlternative(plus);
		visitor.enterLexerElement(plus);
		visitor.stringRef(a);
		visitor.exitLexerElement(plus);
		visitor.exitLexerSubrule(plus);
		visitor.exitLexerAlternative(plus);
		assertEquals(2, visitor.frequencies.peek().count(literal));
	}

	@Test
	public void suppressedAccessorRuleRefIsNotCounted() throws Exception {
		Grammar g = new Grammar("grammar T;\na : b ;\nb : 'x' ;\n");
		ElementFrequenciesVisitor visitor = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));
		RuleRefAST ref = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "b"));
		ref.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR,
			new GrammarAST(new CommonToken(ANTLRParser.ID, "true")));
		GrammarAST alt = new GrammarAST(new CommonToken(ANTLRParser.ALT, "alt"));
		visitor.enterLexerAlternative(alt);
		int before = visitor.frequencies.peek().size();
		visitor.ruleRef(ref, null);
		assertEquals(before, visitor.frequencies.peek().size());

		RuleRefAST counted = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "b"));
		visitor.ruleRef(counted, null);
		assertTrue(visitor.frequencies.peek().count("b") >= 1);
		visitor.exitLexerAlternative(alt);
		assertTrue(visitor.getMinFrequencies().count("b") >= 1);
	}
}
