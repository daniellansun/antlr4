/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Direct recursive-descent AST walker mirroring {@link SourceGenTriggers}
 * without allocating per-rule
 * {@link org.antlr.runtime.tree.CommonTreeNodeStream}s or classloading ANTLR 3
 * tree-parser DFAs.
 *
 * <p>Throws an internal stackless fallback signal if an unexpected malformed
 * AST node is encountered so {@link OutputModelController} can fall back to
 * {@link SourceGenTriggers} with identical error behavior.</p>
 */
final class DirectSourceGenTriggers {
	static final class UnsupportedAstShape extends RuntimeException {
		private static final long serialVersionUID = 1L;
		static final UnsupportedAstShape INSTANCE = new UnsupportedAstShape();

		private UnsupportedAstShape() {
			super(null, null, false, false);
		}
	}

	private final OutputModelController controller;
	boolean hasLookaheadBlock;

	DirectSourceGenTriggers(OutputModelController controller) {
		this.controller = controller;
	}

	/**
	 * Walks a rule's top-level {@link BlockAST} and builds its output-model
	 * operations, setting {@link #hasLookaheadBlock}.
	 *
	 * @param blk rule block AST
	 * @return list of generated {@link SrcOp}s for the rule
	 */
	List<? extends SrcOp> walkRuleBlock(GrammarAST blk) {
		if (!(blk instanceof BlockAST) || blk.getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		return block((BlockAST) blk, null, null);
	}

	private List<? extends SrcOp> block(GrammarAST blkNode, GrammarAST label, GrammarAST ebnfRoot) {
		if (!(blkNode instanceof BlockAST) || blkNode.getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		BlockAST blk = (BlockAST) blkNode;
		int n = blk.getChildCount();
		int idx = 0;
		if (idx < n && blk.getChild(idx).getType() == ANTLRParser.OPTIONS) {
			idx++;
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		boolean outerMost = blk.getParent() != null && blk.getParent().getType() == ANTLRParser.RULE;
		List<CodeBlockForAlt> alts = new ArrayList<CodeBlockForAlt>(n - idx);
		for (; idx < n; idx++) {
			alts.add(alternative((GrammarAST) blk.getChild(idx), outerMost));
		}
		if (alts.size() == 1 && ebnfRoot == null) {
			return alts;
		}
		if (ebnfRoot == null) {
			return DefaultOutputModelFactory.list(controller.getChoiceBlock(blk, alts, label));
		}
		Choice choice = controller.getEBNFBlock(ebnfRoot, alts);
		hasLookaheadBlock |= choice instanceof PlusBlock || choice instanceof StarBlock;
		return DefaultOutputModelFactory.list(choice);
	}

	private CodeBlockForAlt alternative(GrammarAST node, boolean outerMost) {
		if (!(node instanceof AltAST) || node.getType() != ANTLRParser.ALT) {
			throw UnsupportedAstShape.INSTANCE;
		}
		AltAST altAST = (AltAST) node;
		if (outerMost) {
			controller.setCurrentOuterMostAlt(altAST.alt);
		}
		int n = altAST.getChildCount();
		int idx = 0;
		if (idx < n && altAST.getChild(idx).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			idx++;
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}

		CodeBlockForAlt altCodeBlock;
		List<SrcOp> ops;
		if (idx == n - 1 && altAST.getChild(idx).getType() == ANTLRParser.EPSILON) {
			altCodeBlock = controller.epsilon(controller.getCurrentOuterMostAlt(), outerMost);
			ops = null;
		}
		else {
			List<SrcOp> elems = new ArrayList<SrcOp>(n - idx);
			altCodeBlock = controller.alternative(controller.getCurrentOuterMostAlt(), outerMost);
			altCodeBlock.ops = ops = elems;
			controller.setCurrentBlock(altCodeBlock);
			for (; idx < n; idx++) {
				List<? extends SrcOp> omos = element((GrammarAST) altAST.getChild(idx));
				if (omos != null) {
					elems.addAll(omos);
				}
			}
		}
		controller.finishAlternative(altCodeBlock, ops, outerMost);
		return altCodeBlock;
	}

	private List<? extends SrcOp> element(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		switch (node.getType()) {
			case ANTLRParser.ASSIGN:
			case ANTLRParser.PLUS_ASSIGN: {
				if (node.getChildCount() != 2) {
					throw UnsupportedAstShape.INSTANCE;
				}
				GrammarAST id = (GrammarAST) node.getChild(0);
				GrammarAST rhs = (GrammarAST) node.getChild(1);
				if (rhs == null) {
					throw UnsupportedAstShape.INSTANCE;
				}
				if (rhs.getType() == ANTLRParser.BLOCK) {
					return block(rhs, id, null);
				}
				return atom(rhs, id, false);
			}
			case ANTLRParser.ACTION:
				if (!(node instanceof ActionAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				return controller.action((ActionAST) node);
			case ANTLRParser.SEMPRED:
				if (!(node instanceof ActionAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				return controller.sempred((ActionAST) node);
			case ANTLRParser.OPTIONAL:
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				return block((GrammarAST) node.getChild(0), null, node);
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE: {
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				List<? extends SrcOp> body = block((GrammarAST) node.getChild(0), null, null);
				List<CodeBlockForAlt> alts = new ArrayList<CodeBlockForAlt>(1);
				SrcOp blkOp = body.get(0);
				CodeBlockForAlt alt = new CodeBlockForAlt(controller.delegate);
				alt.addOp(blkOp);
				alts.add(alt);
				SrcOp loop = controller.getEBNFBlock(node, alts);
				hasLookaheadBlock |= loop instanceof PlusBlock || loop instanceof StarBlock;
				return DefaultOutputModelFactory.list(loop);
			}
			case ANTLRParser.BLOCK:
				return block(node, null, null);
			default:
				return atom(node, null, false);
		}
	}

	private List<SrcOp> atom(GrammarAST node, GrammarAST label, boolean invert) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		switch (node.getType()) {
			case ANTLRParser.NOT:
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				return atom((GrammarAST) node.getChild(0), label, true);
			case ANTLRParser.RANGE:
				if (node.getChildCount() != 2) {
					throw UnsupportedAstShape.INSTANCE;
				}
				return null;
			case ANTLRParser.DOT:
				if (node.getChildCount() != 2) {
					throw UnsupportedAstShape.INSTANCE;
				}
				dotTarget((GrammarAST) node.getChild(1), label);
				return null;
			case ANTLRParser.WILDCARD:
				return controller.wildcard(node, label);
			case ANTLRParser.STRING_LITERAL:
				return controller.stringRef(node, label);
			case ANTLRParser.TOKEN_REF: {
				GrammarAST arg = (node.getChildCount() == 2
						&& node.getChild(0).getType() == ANTLRParser.ARG_ACTION)
					? (GrammarAST) node.getChild(0)
					: null;
				return controller.tokenRef(node, label, arg);
			}
			case ANTLRParser.RULE_REF: {
				GrammarAST arg = (node.getChildCount() >= 1
						&& node.getChild(0).getType() == ANTLRParser.ARG_ACTION)
					? (GrammarAST) node.getChild(0)
					: null;
				return controller.ruleRef(node, label, arg);
			}
			case ANTLRParser.SET: {
				int n = node.getChildCount();
				if (n == 0) {
					throw UnsupportedAstShape.INSTANCE;
				}
				for (int i = 0; i < n; i++) {
					atom((GrammarAST) node.getChild(i), label, invert);
				}
				return controller.set(node, label, invert);
			}
			default:
				throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void dotTarget(GrammarAST target, GrammarAST label) {
		if (target == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int t = target.getType();
		if (t == ANTLRParser.STRING_LITERAL || t == ANTLRParser.TOKEN_REF || t == ANTLRParser.RULE_REF) {
			atom(target, label, false);
			return;
		}
		throw UnsupportedAstShape.INSTANCE;
	}
}
