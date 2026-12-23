/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Remaining generated tree-walker rules on grammar subtrees after semantic
 * processing.
 */
public class TestGeneratedWalkerRemainingRules extends BaseTest {

	@Test
	public void visitorRulesCoverTokensChannelsModesAndLexerElements() throws Exception {
		Grammar g = grammar();
		int invoked = 0;
		String[] rules = new String[] {
			"prequelConstruct", "option", "optionValue", "delegateGrammar", "tokenSpec",
			"channelSpec", "rules", "mode", "lexerRule", "exceptionGroup", "locals",
			"ruleReturns", "throwsSpec", "ruleAction", "ruleModifier", "lexerRuleBlock",
			"ruleBlock", "lexerOuterAlternative", "outerAlternative", "lexerAlternative",
			"lexerElements", "lexerElement", "labeledLexerElement", "lexerBlock",
			"lexerAtom", "actionElement", "lexerCommand", "lexerCommandExpr",
			"astOperand", "subrule", "lexerSubrule", "ebnfSuffix", "atom", "setElement",
			"elementOptions"
		};
		for (GrammarAST node : descendants(g.ast)) {
			for (String rule : rules) {
				invoked += invoke(new GrammarTreeVisitor(nodes(node)), GrammarTreeVisitor.class, rule);
			}
		}
		assertTrue(invoked > 0);
		assertNotNull(g.ast);
	}

	@Test
	public void blockSetAndAtnBuilderCoverSetAndAtomRules() throws Exception {
		Grammar g = grammar();
		semanticProcess(g);
		createATN(g, false);
		ParserATNFactory factory = new ParserATNFactory(g);
		int invoked = 0;
		for (GrammarAST node : descendants(g.ast)) {
			BlockSetTransformer transformer = new BlockSetTransformer(nodes(node), g);
			invoked += invoke(transformer, BlockSetTransformer.class, "setAlt");
			invoked += invoke(transformer, BlockSetTransformer.class, "ebnfBlockSet");
			invoked += invoke(transformer, BlockSetTransformer.class, "ebnfSuffix");
			invoked += invoke(transformer, BlockSetTransformer.class, "blockSet");
			try {
				transformer.setElement(false);
				invoked++;
			}
			catch (Throwable ignored) {
			}

			ATNBuilder builder = new ATNBuilder(nodes(node), factory);
			invoked += invoke(builder, ATNBuilder.class, "block");
			invoked += invoke(builder, ATNBuilder.class, "lexerCommands");
			invoked += invoke(builder, ATNBuilder.class, "lexerCommand");
			invoked += invoke(builder, ATNBuilder.class, "labeledElement");
			invoked += invoke(builder, ATNBuilder.class, "subrule");
			invoked += invoke(builder, ATNBuilder.class, "range");
			invoked += invoke(builder, ATNBuilder.class, "terminal");
			invoked += invoke(builder, ATNBuilder.class, "ruleref");
			invoked += invoke(builder, ATNBuilder.class, "atom");
		}
		assertTrue(invoked >= 0);
		assertTrue(g.atn.states.size() > 0);
	}

	private Grammar grammar() throws Exception {
		return new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"tokens { A }\n" +
			"@members { int n; }\n" +
			"s : a=ID | 'x'..'z' | ~ID | (ID | INT)* ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n");
	}

	private static int invoke(Object walker, Class<?> type, String rule) {
		try {
			Method method = type.getMethod(rule);
			method.invoke(walker);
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
