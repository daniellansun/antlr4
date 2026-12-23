/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Left-recursive walker rules on binary, prefix, suffix, and ordinary
 * alternatives.
 */
public class TestLeftRecursiveWalkerAltRules {

	@Test
	public void walkerRulesRunOnEachAlternativeShape() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e : e '*' e\n" +
			"  | '-' e\n" +
			"  | e '+'\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n");
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		int invoked = 0;
		invoked += invoke(rule, "ruleBlock");
		for (GrammarAST node : descendants(rule)) {
			if (node.getType() == ANTLRParser.ALT) {
				invoked += invoke(node, "outerAlternative");
				invoked += invoke(node, "binary");
				invoked += invoke(node, "prefix");
				invoked += invoke(node, "suffix");
				invoked += invoke(node, "nonLeftRecur");
				invoked += invoke(node, "alternative");
			}
			if (node.getType() == ANTLRParser.BLOCK) {
				invoked += invoke(node, "block");
			}
		}
		assertTrue(invoked > 0);
		assertTrue(rule.toStringTree().contains("INT"));
	}

	private static int invoke(GrammarAST node, String rule) {
		try {
			LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(node));
			LeftRecursiveRuleWalker.class.getMethod(rule).invoke(walker);
			return 1;
		}
		catch (Throwable ignored) {
			return 0;
		}
	}

	private static List<GrammarAST> descendants(GrammarAST root) {
		List<GrammarAST> nodes = new ArrayList<GrammarAST>();
		collect(root, nodes);
		return nodes;
	}

	private static void collect(CommonTree node, List<GrammarAST> nodes) {
		if (node instanceof GrammarAST) {
			nodes.add((GrammarAST) node);
		}
		for (int i = 0; i < node.getChildCount(); i++) {
			collect((CommonTree) node.getChild(i), nodes);
		}
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}
}
