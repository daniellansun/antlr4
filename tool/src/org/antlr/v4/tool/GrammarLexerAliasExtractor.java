/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Direct O(1)-per-rule AST matcher for {@link Grammar#getStringLiteralAliasesFromLexerRules},
 * replacing 8 sequential {@link org.antlr.runtime.tree.TreeWizard#parse} pattern
 * parses per lexer rule with zero-regex tree inspection.
 */
final class GrammarLexerAliasExtractor {

	private GrammarLexerAliasExtractor() {
	}

	/**
	 * Extracts {@code (TOKEN_REF, STRING_LITERAL)} alias pairs from lexer rules
	 * in {@code ast} without invoking {@link org.antlr.runtime.tree.TreeWizard}.
	 *
	 * @param ast root AST of the lexer or combined grammar
	 * @return list of extracted alias pairs, or {@code null} if {@code ast} contains no rules
	 */
	static List<Tuple2<GrammarAST, GrammarAST>> extract(GrammarRootAST ast) {
		List<GrammarAST> ruleNodes = ast.getNodesWithType(ANTLRParser.RULE);
		if (ruleNodes == null || ruleNodes.isEmpty()) {
			return null;
		}
		List<Tuple2<GrammarAST, GrammarAST>> result = new ArrayList<Tuple2<GrammarAST, GrammarAST>>();
		for (GrammarAST r : ruleNodes) {
			int childCount = r.getChildCount();
			if (childCount != 2 && childCount != 3) {
				continue;
			}
			Tree name = r.getChild(0);
			if (name.getType() != ANTLRParser.TOKEN_REF || name.getChildCount() != 0) {
				continue;
			}
			Tree block;
			if (childCount == 2) {
				block = r.getChild(1);
			}
			else if (r.getChild(1).getType() == ANTLRParser.OPTIONS) {
				block = r.getChild(2);
			}
			else {
				continue;
			}
			GrammarAST lit = extractLiteral(block);
			if (lit != null) {
				result.add(Tuple.create((GrammarAST) name, lit));
			}
		}
		return result;
	}

	private static GrammarAST extractLiteral(Tree block) {
		if (block == null || block.getType() != ANTLRParser.BLOCK || block.getChildCount() != 1) {
			return null;
		}
		Tree body = block.getChild(0);
		int type = body.getType();
		if (type == ANTLRParser.ALT) {
			return extractAltLiteral(body);
		}
		if (type == ANTLRParser.LEXER_ALT_ACTION) {
			return extractLexerAltActionLiteral(body);
		}
		return null;
	}

	private static GrammarAST extractAltLiteral(Tree alt) {
		int n = alt.getChildCount();
		if (n != 1 && n != 2) {
			return null;
		}
		Tree lit = alt.getChild(0);
		if (lit.getType() != ANTLRParser.STRING_LITERAL || lit.getChildCount() != 0) {
			return null;
		}
		if (n == 1) {
			return (GrammarAST) lit;
		}
		Tree tail = alt.getChild(1);
		int tailType = tail.getType();
		return (tailType == ANTLRParser.ACTION || tailType == ANTLRParser.SEMPRED) && tail.getChildCount() == 0
			? (GrammarAST) lit : null;
	}

	private static GrammarAST extractLexerAltActionLiteral(Tree node) {
		int n = node.getChildCount();
		if (n != 2 && n != 3) {
			return null;
		}
		Tree alt = node.getChild(0);
		if (alt.getType() != ANTLRParser.ALT || alt.getChildCount() != 1) {
			return null;
		}
		Tree lit = alt.getChild(0);
		if (lit.getType() != ANTLRParser.STRING_LITERAL || lit.getChildCount() != 0) {
			return null;
		}
		Tree c1 = node.getChild(1);
		if (n == 2) {
			return (c1.getChildCount() == 0 || isLexerActionCall2(c1)) ? (GrammarAST) lit : null;
		}
		Tree c2 = node.getChild(2);
		boolean ok = (c1.getChildCount() == 0 && (c2.getChildCount() == 0 || isLexerActionCall2(c2)))
			|| (isLexerActionCall2(c1) && c2.getChildCount() == 0);
		return ok ? (GrammarAST) lit : null;
	}

	private static boolean isLexerActionCall2(Tree node) {
		return node.getType() == ANTLRParser.LEXER_ACTION_CALL
			&& node.getChildCount() == 2
			&& node.getChild(0).getChildCount() == 0
			&& node.getChild(1).getChildCount() == 0;
	}
}
