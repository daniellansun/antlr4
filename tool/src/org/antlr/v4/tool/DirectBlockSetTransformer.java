/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Direct single-pass Java AST transformer replacing ANTLR 3's backtracking
 * {@link org.antlr.v4.parse.BlockSetTransformer} tree rewriter on the default
 * {@link GrammarTransformPipeline#reduceBlocksToSets} path.
 *
 * <p>Performs the exact same block-to-{@code SET} reductions (both top-level
 * rule blocks and nested / EBNF blocks, preserving lexer vs. parser element
 * eligibility and alternative ordering) without classloading ANTLR 3's
 * {@code TreeRewriter} or allocating per-node {@code CommonTreeNodeStream}s.</p>
 */
final class DirectBlockSetTransformer {
	private DirectBlockSetTransformer() {
	}

	/**
	 * Reduces eligible multi-alternative terminal blocks under {@code root}
	 * into {@code SET} AST nodes in place.
	 *
	 * @param g owning grammar
	 * @param root grammar or rule AST root to transform
	 */
	static void transform(Grammar g, GrammarAST root) {
		if (root == null) {
			return;
		}
		String initialRuleName = extractRuleName(root);
		transformNode(g, root, initialRuleName);
	}

	private static void transformNode(Grammar g, GrammarAST node, String currentRuleName) {
		if (node == null) {
			return;
		}
		int childCount = node.getChildCount();
		if (childCount == 0) {
			return;
		}
		boolean nodeIsRule = node.getType() == ANTLRParser.RULE;
		String activeRuleName = nodeIsRule ? extractRuleName(node) : currentRuleName;

		for (int i = 0; i < childCount; i++) {
			GrammarAST child = (GrammarAST) node.getChild(i);
			if (child == null) {
				continue;
			}
			int childType = child.getType();
			if (childType == ANTLRParser.RULE) {
				transformNode(g, child, extractRuleName(child));
				continue;
			}

			if (activeRuleName != null) {
				boolean inLexer = Grammar.isTokenName(activeRuleName);
				if (isEbnfSuffix(childType) && child.getChildCount() == 1) {
					GrammarAST blk = (GrammarAST) child.getChild(0);
					GrammarAST reducedSet = tryReduceBlockToSet(g, blk, false, inLexer);
					if (reducedSet != null) {
						BlockAST newBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
						AltAST newAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
						newAlt.addChild(reducedSet);
						newBlk.addChild(newAlt);
						GrammarTransformPipeline.setGrammarPtr(g, newBlk);
						GrammarAST dupSuffix = child.dupNode();
						dupSuffix.addChild(newBlk);
						dupSuffix.g = g;
						node.setChild(i, dupSuffix);
						continue;
					}
				}
				else if (childType == ANTLRParser.BLOCK) {
					GrammarAST reduced = tryReduceBlockToSet(g, child, nodeIsRule, inLexer);
					if (reduced != null) {
						node.setChild(i, reduced);
						continue;
					}
				}
			}

			transformNode(g, child, activeRuleName);
		}
	}

	private static String extractRuleName(GrammarAST node) {
		if (node.getType() == ANTLRParser.RULE && node.getChildCount() >= 2) {
			GrammarAST id = (GrammarAST) node.getChild(0);
			if (id != null) {
				int idType = id.getType();
				if (idType == ANTLRParser.TOKEN_REF || idType == ANTLRParser.RULE_REF) {
					return id.getText();
				}
			}
		}
		return null;
	}

	private static boolean isEbnfSuffix(int type) {
		return type == ANTLRParser.OPTIONAL
			|| type == ANTLRParser.CLOSURE
			|| type == ANTLRParser.POSITIVE_CLOSURE;
	}

	private static GrammarAST tryReduceBlockToSet(Grammar g,
												  GrammarAST block,
												  boolean isInRule,
												  boolean inLexer)
	{
		if (block == null || block.getType() != ANTLRParser.BLOCK) {
			return null;
		}
		int nAlts = block.getChildCount();
		if (nAlts < 2) {
			return null;
		}
		List<GrammarAST> elements = new ArrayList<GrammarAST>(nAlts);
		for (int i = 0; i < nAlts; i++) {
			GrammarAST alt = (GrammarAST) block.getChild(i);
			if (alt == null || alt.getType() != ANTLRParser.ALT) {
				return null;
			}
			if (isInRule && alt instanceof AltAST && ((AltAST) alt).altLabel != null) {
				return null;
			}
			GrammarAST elem = extractSetElement(alt, inLexer);
			if (elem == null) {
				return null;
			}
			elements.add(elem);
		}

		GrammarAST setNode = new GrammarAST(ANTLRParser.SET, block.token, "SET");
		setNode.g = g;
		for (int i = 0; i < nAlts; i++) {
			GrammarAST elem = elements.get(i);
			GrammarTransformPipeline.setGrammarPtr(g, elem);
			setNode.addChild(elem);
		}

		if (isInRule) {
			BlockAST newBlk = new BlockAST(ANTLRParser.BLOCK, block.token);
			AltAST newAlt = new AltAST(ANTLRParser.ALT, block.token, "ALT");
			newBlk.g = g;
			newAlt.g = g;
			newAlt.addChild(setNode);
			newBlk.addChild(newAlt);
			return newBlk;
		}
		return setNode;
	}

	private static GrammarAST extractSetElement(GrammarAST alt, boolean inLexer) {
		int n = alt.getChildCount();
		GrammarAST elem;
		if (n == 1) {
			elem = (GrammarAST) alt.getChild(0);
		}
		else if (n == 2) {
			GrammarAST opt = (GrammarAST) alt.getChild(0);
			if (!isValidElementOptions(opt)) {
				return null;
			}
			elem = (GrammarAST) alt.getChild(1);
		}
		else {
			return null;
		}
		return isValidSetElement(elem, inLexer) ? elem : null;
	}

	private static boolean isValidSetElement(GrammarAST elem, boolean inLexer) {
		if (elem == null) {
			return false;
		}
		int type = elem.getType();
		int cc = elem.getChildCount();
		if (type == ANTLRParser.STRING_LITERAL) {
			if (cc > 1 || (cc == 1 && !isValidElementOptions((GrammarAST) elem.getChild(0)))) {
				return false;
			}
			return !inLexer || CharSupport.getCharValueFromGrammarCharLiteral(elem.getText()) != -1;
		}
		if (type == ANTLRParser.TOKEN_REF) {
			if (inLexer) {
				return false;
			}
			if (cc == 0) {
				return true;
			}
			if (cc == 1) {
				GrammarAST opts = (GrammarAST) elem.getChild(0);
				return isValidElementOptions(opts) && !hasOptionNamed(opts, "text");
			}
			return false;
		}
		if (type == ANTLRParser.RANGE) {
			if (!inLexer || cc != 2) {
				return false;
			}
			GrammarAST a = (GrammarAST) elem.getChild(0);
			GrammarAST b = (GrammarAST) elem.getChild(1);
			return a != null && b != null
				&& a.getType() == ANTLRParser.STRING_LITERAL && a.getChildCount() == 0
				&& b.getType() == ANTLRParser.STRING_LITERAL && b.getChildCount() == 0
				&& CharSupport.getCharValueFromGrammarCharLiteral(a.getText()) != -1
				&& CharSupport.getCharValueFromGrammarCharLiteral(b.getText()) != -1;
		}
		return false;
	}

	private static boolean isValidElementOptions(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.ELEMENT_OPTIONS) {
			return false;
		}
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST opt = (GrammarAST) node.getChild(i);
			if (opt == null) {
				return false;
			}
			int ot = opt.getType();
			if (ot == ANTLRParser.ID) {
				if (opt.getChildCount() != 0) {
					return false;
				}
			}
			else if (ot == ANTLRParser.ASSIGN && opt.getChildCount() == 2) {
				GrammarAST k = (GrammarAST) opt.getChild(0);
				GrammarAST v = (GrammarAST) opt.getChild(1);
				if (k == null || v == null || k.getType() != ANTLRParser.ID || k.getChildCount() != 0 || v.getChildCount() != 0) {
					return false;
				}
				int vt = v.getType();
				if (vt != ANTLRParser.ID && vt != ANTLRParser.STRING_LITERAL
						&& vt != ANTLRParser.ACTION && vt != ANTLRParser.INT) {
					return false;
				}
			}
			else {
				return false;
			}
		}
		return true;
	}

	private static boolean hasOptionNamed(GrammarAST opts, String name) {
		if (opts == null || opts.getType() != ANTLRParser.ELEMENT_OPTIONS) {
			return false;
		}
		int n = opts.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST opt = (GrammarAST) opts.getChild(i);
			if (opt != null && opt.getType() == ANTLRParser.ASSIGN && opt.getChildCount() == 2) {
				GrammarAST k = (GrammarAST) opt.getChild(0);
				if (k != null && name.equals(k.getText())) {
					return true;
				}
			}
		}
		return false;
	}
}
