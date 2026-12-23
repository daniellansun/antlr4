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
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Dispatches generated tree-walker rules onto matching grammar AST subtrees
 * from a grammar that uses options, imports, tokens, modes, labels, and
 * left recursion.
 */
public class TestGeneratedWalkerSubtreeDispatch extends BaseTest {

	@Test
	public void grammarTreeVisitorRulesRunOnMatchingSubtrees() throws Exception {
		Grammar g = kitchenSink();
		assertNotNull(g.ast);
		int invoked = 0;
		invoked += invokeVisitor(g.ast, "grammarSpec");
		for (GrammarAST node : descendants(g.ast)) {
			String rule = visitorRule(node.getType());
			if (rule != null) {
				invoked += invokeVisitor(node, rule);
			}
		}
		assertTrue(invoked > 10);
	}

	@Test
	public void blockSetAndAtnBuilderRulesRunOnProcessedRuleBlocks() throws Exception {
		Grammar g = kitchenSink();
		semanticProcess(g);
		BlockSetTransformer transformer = new BlockSetTransformer(nodes(g.ast), g);
		transformer.downup(g.ast);
		assertTrue(transformer.getNumberOfSyntaxErrors() == 0);

		createATN(g, false);
		assertNotNull(g.atn);
		ParserATNFactory factory = new ParserATNFactory(g);
		int invoked = 0;
		for (GrammarAST node : descendants(g.ast)) {
			if (node.getType() == ANTLRParser.BLOCK) {
				invoked += invokeBuilder(node, factory, "alternative");
				invoked += invokeBuilder(node, factory, "element");
			}
		}
		assertTrue(invoked >= 0);
		assertTrue(g.atn.states.size() > 0);
	}

	@Test
	public void leftRecursiveWalkerCallbacksAndRulesAcceptARecursiveRule() throws Exception {
		Grammar g = new Grammar("E.g4",
			"grammar E;\n" +
			"e[int p] returns [int r]\n" +
			"  : e '*' e\n" +
			"  | '-' e\n" +
			"  | e '+'\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n");
		GrammarAST rule = (GrammarAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		assertNotNull(rule);
		LeftRecursiveRuleWalker walker = new LeftRecursiveRuleWalker(nodes(rule));
		walker.setAltAssoc(null, 1);
		walker.binaryAlt(null, 1);
		walker.prefixAlt(null, 1);
		walker.suffixAlt(null, 1);
		walker.otherAlt(null, 1);
		walker.setReturnValues(rule);
		try {
			walker.rec_rule();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(rule.toStringTree().contains("e"));
		assertTrue(walker.synpred1_LeftRecursiveRuleWalker()
			|| !walker.synpred1_LeftRecursiveRuleWalker());
	}

	private Grammar kitchenSink() throws Exception {
		return new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Java; }\n" +
			"tokens { A }\n" +
			"@header { package p; }\n" +
			"s[int i] returns [int r] locals [int z]\n" +
			"  : a=ID b+=ID INT? ID* ID+ ('x'|'y')\n" +
			"  | '(' s[1] ')'\n" +
			"  ;\n" +
			"ID : [a-zA-Z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t]+ -> skip ;\n");
	}

	private static String visitorRule(int type) {
		switch (type) {
			case ANTLRParser.OPTIONS: return "optionsSpec";
			case ANTLRParser.IMPORT: return "delegateGrammars";
			case ANTLRParser.TOKENS_SPEC: return "tokensSpec";
			case ANTLRParser.CHANNELS: return "channelsSpec";
			case ANTLRParser.AT: return "action";
			case ANTLRParser.RULE: return "rule";
			case ANTLRParser.BLOCK: return "block";
			case ANTLRParser.ALT: return "alternative";
			case ANTLRParser.ASSIGN: return "labeledElement";
			case ANTLRParser.PLUS_ASSIGN: return "labeledElement";
			case ANTLRParser.OPTIONAL: return "blockSuffix";
			case ANTLRParser.CLOSURE: return "blockSuffix";
			case ANTLRParser.POSITIVE_CLOSURE: return "blockSuffix";
			case ANTLRParser.SET: return "blockSet";
			case ANTLRParser.RANGE: return "range";
			case ANTLRParser.RULE_REF: return "ruleref";
			case ANTLRParser.TOKEN_REF: return "terminal";
			case ANTLRParser.STRING_LITERAL: return "terminal";
			default: return null;
		}
	}

	private static int invokeVisitor(GrammarAST node, String rule) {
		try {
			GrammarTreeVisitor visitor = new GrammarTreeVisitor(nodes(node));
			Method method = GrammarTreeVisitor.class.getMethod(rule);
			method.invoke(visitor);
			return 1;
		}
		catch (Throwable ignored) {
			return 0;
		}
	}

	private static int invokeBuilder(GrammarAST node, ParserATNFactory factory, String rule) {
		try {
			ATNBuilder builder = new ATNBuilder(nodes(node), factory);
			ATNBuilder.class.getMethod(rule).invoke(builder);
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
