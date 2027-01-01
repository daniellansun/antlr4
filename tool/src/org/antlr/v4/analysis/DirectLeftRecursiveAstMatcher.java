/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Pure static AST shape recognizer mirroring the structural grammar rules of
 * {@code LeftRecursiveRuleWalker.g} without loading ANTLR 3's
 * {@code TreeParser}.
 */
final class DirectLeftRecursiveAstMatcher {
	private DirectLeftRecursiveAstMatcher() {
	}

	static boolean matchExceptionGroup(GrammarAST ruleAST, int idx, int n) {
		while (idx < n && ruleAST.getChild(idx).getType() == ANTLRParser.CATCH) {
			GrammarAST c = (GrammarAST) ruleAST.getChild(idx++);
			if (c.getChildCount() != 2
					|| !isLeafOfType(c.getChild(0), ANTLRParser.ARG_ACTION)
					|| !isLeafOfType(c.getChild(1), ANTLRParser.ACTION)) {
				return false;
			}
		}
		if (idx < n && ruleAST.getChild(idx).getType() == ANTLRParser.FINALLY) {
			GrammarAST f = (GrammarAST) ruleAST.getChild(idx++);
			if (f.getChildCount() != 1 || !isLeafOfType(f.getChild(0), ANTLRParser.ACTION)) {
				return false;
			}
		}
		return idx == n;
	}

	static boolean isRuleModifier(GrammarAST node) {
		if (node == null || node.getChildCount() != 0) {
			return false;
		}
		int t = node.getType();
		return t == ANTLRParser.PUBLIC || t == ANTLRParser.PRIVATE || t == ANTLRParser.PROTECTED;
	}

	static boolean isLeafOfType(Tree node, int type) {
		return node != null && node.getType() == type && node.getChildCount() == 0;
	}

	static boolean isRecurse(GrammarAST node, String activeRuleName) {
		if (node == null) {
			return false;
		}
		int t = node.getType();
		if (t == ANTLRParser.RULE_REF) {
			return node.getChildCount() == 0 && activeRuleName.equals(node.getText());
		}
		if ((t == ANTLRParser.ASSIGN || t == ANTLRParser.PLUS_ASSIGN) && node.getChildCount() == 2) {
			Tree lhs = node.getChild(0);
			Tree rhs = node.getChild(1);
			return isLeafOfType(lhs, ANTLRParser.ID)
				&& rhs != null
				&& rhs.getType() == ANTLRParser.RULE_REF
				&& rhs.getChildCount() == 0
				&& activeRuleName.equals(rhs.getText());
		}
		return false;
	}

	static boolean isElementOptions(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.ELEMENT_OPTIONS) {
			return false;
		}
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST opt = (GrammarAST) node.getChild(i);
			if (opt == null) {
				return false;
			}
			int t = opt.getType();
			if (t == ANTLRParser.ID && opt.getChildCount() == 0) {
				continue;
			}
			if (t == ANTLRParser.ASSIGN && opt.getChildCount() == 2
					&& isLeafOfType(opt.getChild(0), ANTLRParser.ID)) {
				Tree val = opt.getChild(1);
				if (val != null && val.getChildCount() == 0) {
					int vt = val.getType();
					if (vt == ANTLRParser.ID || vt == ANTLRParser.STRING_LITERAL
							|| vt == ANTLRParser.ACTION || vt == ANTLRParser.INT) {
						continue;
					}
				}
			}
			return false;
		}
		return true;
	}

	static boolean isEpsilonElement(GrammarAST node) {
		if (node == null) {
			return false;
		}
		int t = node.getType();
		int c = node.getChildCount();
		if (t == ANTLRParser.EPSILON) {
			return c == 0;
		}
		if (t == ANTLRParser.ACTION || t == ANTLRParser.SEMPRED) {
			return c == 0 || (c == 1 && isElementOptions((GrammarAST) node.getChild(0)));
		}
		return false;
	}

	static boolean isElement(GrammarAST node) {
		if (node == null) {
			return false;
		}
		int t = node.getType();
		int c = node.getChildCount();
		switch (t) {
			case ANTLRParser.RULE_REF:
				return c == 0 || isRuleRefAtomWithChildren(node);
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.TOKEN_REF:
			case ANTLRParser.WILDCARD:
				return c == 0 || (c == 1 && isElementOptions((GrammarAST) node.getChild(0)));
			case ANTLRParser.DOT:
				return c == 2 && isLeafOfType(node.getChild(0), ANTLRParser.ID)
					&& isElement((GrammarAST) node.getChild(1));
			case ANTLRParser.NOT:
				return c == 1 && isElement((GrammarAST) node.getChild(0));
			case ANTLRParser.RANGE:
				return c == 2 && isAtom((GrammarAST) node.getChild(0)) && isAtom((GrammarAST) node.getChild(1));
			case ANTLRParser.ASSIGN:
			case ANTLRParser.PLUS_ASSIGN:
				return c == 2 && isLeafOfType(node.getChild(0), ANTLRParser.ID)
					&& isElement((GrammarAST) node.getChild(1));
			case ANTLRParser.SET:
				if (c == 0) {
					return false;
				}
				for (int i = 0; i < c; i++) {
					if (!isSetElement((GrammarAST) node.getChild(i))) {
						return false;
					}
				}
				return true;
			case ANTLRParser.BLOCK:
				return isBlock(node);
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				return c == 1 && isBlock((GrammarAST) node.getChild(0));
			case ANTLRParser.ACTION:
			case ANTLRParser.SEMPRED:
			case ANTLRParser.EPSILON:
				return isEpsilonElement(node);
			default:
				return false;
		}
	}

	private static boolean isAtom(GrammarAST node) {
		if (node == null) {
			return false;
		}
		int t = node.getType();
		int c = node.getChildCount();
		switch (t) {
			case ANTLRParser.RULE_REF:
				return isRuleRefAtomWithChildren(node);
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.TOKEN_REF:
			case ANTLRParser.WILDCARD:
				return c == 0 || (c == 1 && isElementOptions((GrammarAST) node.getChild(0)));
			case ANTLRParser.DOT:
				return c == 2 && isLeafOfType(node.getChild(0), ANTLRParser.ID)
					&& isElement((GrammarAST) node.getChild(1));
			default:
				return false;
		}
	}

	private static boolean isRuleRefAtomWithChildren(GrammarAST node) {
		int c = node.getChildCount();
		if (c == 1) {
			Tree ch = node.getChild(0);
			return isLeafOfType(ch, ANTLRParser.ARG_ACTION) || isElementOptions((GrammarAST) ch);
		}
		return c == 2
			&& isLeafOfType(node.getChild(0), ANTLRParser.ARG_ACTION)
			&& isElementOptions((GrammarAST) node.getChild(1));
	}

	private static boolean isSetElement(GrammarAST node) {
		if (node == null) {
			return false;
		}
		int t = node.getType();
		if (t != ANTLRParser.STRING_LITERAL && t != ANTLRParser.TOKEN_REF) {
			return false;
		}
		int c = node.getChildCount();
		return c == 0 || (c == 1 && isElementOptions((GrammarAST) node.getChild(0)));
	}

	private static boolean isBlock(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.BLOCK) {
			return false;
		}
		int c = node.getChildCount();
		int idx = 0;
		if (idx < c && isLeafOfType(node.getChild(idx), ANTLRParser.ACTION)) {
			idx++;
		}
		if (idx >= c) {
			return false;
		}
		for (; idx < c; idx++) {
			if (!isAlternative((GrammarAST) node.getChild(idx))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAlternative(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.ALT) {
			return false;
		}
		int c = node.getChildCount();
		int idx = 0;
		if (idx < c && node.getChild(idx).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			if (!isElementOptions((GrammarAST) node.getChild(idx++))) {
				return false;
			}
		}
		if (idx >= c) {
			return false;
		}
		for (; idx < c; idx++) {
			if (!isElement((GrammarAST) node.getChild(idx))) {
				return false;
			}
		}
		return true;
	}
}
