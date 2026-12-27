/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Direct recursive-descent AST walker mirroring
 * {@link org.antlr.v4.parse.ATNBuilder} without allocating per-rule
 * {@link org.antlr.runtime.tree.CommonTreeNodeStream}s or classloading ANTLR 3
 * tree-parser DFAs on valid grammar trees.
 *
 * <p>Returns {@code null} via an internal sentinel exception if an unexpected
 * malformed AST shape is encountered so callers can fall back to the legacy
 * ANTLR 3 {@code ATNBuilder} for identical diagnostic handling.</p>
 */
final class DirectATNBuilder {
	private static final class UnsupportedAstShape extends RuntimeException {
		private static final long serialVersionUID = 1L;
		/**
		 * Instance of this unsupported AST shape.
		 */
		static final UnsupportedAstShape INSTANCE = new UnsupportedAstShape();

		private UnsupportedAstShape() {
			super(null, null, false, false);
		}
	}

	private final ATNFactory factory;

	private DirectATNBuilder(ATNFactory factory) {
		this.factory = factory;
	}

	/**
	 * Builds the ATN handle for a top-level rule {@link BlockAST}, returning
	 * {@code null} only if {@code blk} contains an unexpected AST structure
	 * requiring legacy {@code ATNBuilder} fallback.
	 *
	 * @param factory target ATN factory
	 * @param blk rule block AST
	 * @return constructed rule block handle, or {@code null} to trigger fallback
	 */
	static ATNFactory.Handle buildRuleBlock(ATNFactory factory, GrammarAST blk) {
		if (!(blk instanceof BlockAST) || blk.getType() != ANTLRParser.BLOCK) {
			return null;
		}
		try {
			return new DirectATNBuilder(factory).ruleBlock((BlockAST) blk, null);
		}
		catch (UnsupportedAstShape fallback) {
			return null;
		}
	}

	private ATNFactory.Handle ruleBlock(BlockAST blk, GrammarAST ebnfRoot) {
		int n = blk.getChildCount();
		int idx = 0;
		if (idx < n && blk.getChild(idx).getType() == ANTLRParser.OPTIONS) {
			idx++;
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		List<ATNFactory.Handle> alts = new ArrayList<ATNFactory.Handle>(n - idx);
		int alt = 1;
		factory.setCurrentOuterAlt(alt);
		for (; idx < n; idx++) {
			alts.add(alternative((GrammarAST) blk.getChild(idx)));
			factory.setCurrentOuterAlt(++alt);
		}
		return factory.block(blk, ebnfRoot, alts);
	}

	private ATNFactory.Handle block(GrammarAST blkNode, GrammarAST ebnfRoot) {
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
		List<ATNFactory.Handle> alts = new ArrayList<ATNFactory.Handle>(n - idx);
		for (; idx < n; idx++) {
			alts.add(alternative((GrammarAST) blk.getChild(idx)));
		}
		return factory.block(blk, ebnfRoot, alts);
	}

	private ATNFactory.Handle alternative(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int type = node.getType();
		if (type == ANTLRParser.LEXER_ALT_ACTION) {
			int n = node.getChildCount();
			if (n < 2) {
				throw UnsupportedAstShape.INSTANCE;
			}
			ATNFactory.Handle altHandle = alternative((GrammarAST) node.getChild(0));
			List<ATNFactory.Handle> cmds = new ArrayList<ATNFactory.Handle>(n - 1);
			for (int i = 1; i < n; i++) {
				ATNFactory.Handle cmd = lexerCommand((GrammarAST) node.getChild(i));
				if (cmd != null) {
					cmds.add(cmd);
				}
			}
			ATNFactory.Handle cmdsHandle = factory.alt(cmds);
			return factory.lexerAltCommands(altHandle, cmdsHandle);
		}
		if (type != ANTLRParser.ALT) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		int idx = 0;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			idx++;
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		if (idx == n - 1 && node.getChild(idx).getType() == ANTLRParser.EPSILON) {
			return factory.epsilon((GrammarAST) node.getChild(idx));
		}
		List<ATNFactory.Handle> els = new ArrayList<ATNFactory.Handle>(n - idx);
		for (; idx < n; idx++) {
			els.add(element((GrammarAST) node.getChild(idx)));
		}
		return factory.alt(els);
	}

	private ATNFactory.Handle lexerCommand(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int type = node.getType();
		if (type == ANTLRParser.LEXER_ACTION_CALL && node.getChildCount() == 2) {
			GrammarAST id = (GrammarAST) node.getChild(0);
			GrammarAST expr = (GrammarAST) node.getChild(1);
			if (id != null && id.getType() == ANTLRParser.ID && expr != null
					&& (expr.getType() == ANTLRParser.ID || expr.getType() == ANTLRParser.INT)) {
				return factory.lexerCallCommand(id, expr);
			}
			throw UnsupportedAstShape.INSTANCE;
		}
		if (type == ANTLRParser.ID && node.getChildCount() == 0) {
			return factory.lexerCommand(node);
		}
		throw UnsupportedAstShape.INSTANCE;
	}

	private ATNFactory.Handle element(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		switch (node.getType()) {
			case ANTLRParser.ASSIGN:
				if (node.getChildCount() != 2) throw UnsupportedAstShape.INSTANCE;
				return factory.label(element((GrammarAST) node.getChild(1)));
			case ANTLRParser.PLUS_ASSIGN:
				if (node.getChildCount() != 2) throw UnsupportedAstShape.INSTANCE;
				return factory.listLabel(element((GrammarAST) node.getChild(1)));
			case ANTLRParser.ACTION:
				if (!(node instanceof ActionAST)) throw UnsupportedAstShape.INSTANCE;
				return factory.action((ActionAST) node);
			case ANTLRParser.SEMPRED:
				if (!(node instanceof PredAST)) throw UnsupportedAstShape.INSTANCE;
				return factory.sempred((PredAST) node);
			case ANTLRParser.NOT:
				if (node.getChildCount() != 1) throw UnsupportedAstShape.INSTANCE;
				return blockSet((GrammarAST) node.getChild(0), true);
			case ANTLRParser.LEXER_CHAR_SET:
				return factory.charSetLiteral(node);
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				if (node.getChildCount() != 1) throw UnsupportedAstShape.INSTANCE;
				return block((GrammarAST) node.getChild(0), node);
			case ANTLRParser.BLOCK:
				return block(node, null);
			default:
				return atom(node);
		}
	}

	private ATNFactory.Handle blockSet(GrammarAST node, boolean invert) {
		if (node == null || node.getType() != ANTLRParser.SET || node.getChildCount() == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		List<GrammarAST> alts = new ArrayList<GrammarAST>(n);
		for (int i = 0; i < n; i++) {
			GrammarAST el = (GrammarAST) node.getChild(i);
			if (el == null) {
				throw UnsupportedAstShape.INSTANCE;
			}
			int et = el.getType();
			if (et != ANTLRParser.STRING_LITERAL && et != ANTLRParser.TOKEN_REF
					&& et != ANTLRParser.RANGE && et != ANTLRParser.LEXER_CHAR_SET) {
				throw UnsupportedAstShape.INSTANCE;
			}
			alts.add(el);
		}
		return factory.set(node, alts, invert);
	}

	private ATNFactory.Handle atom(GrammarAST node) {
		switch (node.getType()) {
			case ANTLRParser.RANGE:
				if (node.getChildCount() != 2) throw UnsupportedAstShape.INSTANCE;
				return factory.range((GrammarAST) node.getChild(0), (GrammarAST) node.getChild(1));
			case ANTLRParser.DOT:
				if (node.getChildCount() != 2) throw UnsupportedAstShape.INSTANCE;
				return dotTarget((GrammarAST) node.getChild(1));
			case ANTLRParser.WILDCARD:
				return factory.wildcard(node);
			case ANTLRParser.SET:
				return blockSet(node, false);
			case ANTLRParser.STRING_LITERAL:
				if (!(node instanceof TerminalAST)) throw UnsupportedAstShape.INSTANCE;
				return factory.stringLiteral((TerminalAST) node);
			case ANTLRParser.TOKEN_REF:
				if (!(node instanceof TerminalAST)) throw UnsupportedAstShape.INSTANCE;
				return factory.tokenRef((TerminalAST) node);
			case ANTLRParser.RULE_REF:
				return factory.ruleRef(node);
			default:
				throw UnsupportedAstShape.INSTANCE;
		}
	}

	private ATNFactory.Handle dotTarget(GrammarAST target) {
		if (target == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int t = target.getType();
		if (t == ANTLRParser.STRING_LITERAL && target instanceof TerminalAST) {
			return factory.stringLiteral((TerminalAST) target);
		}
		if (t == ANTLRParser.TOKEN_REF && target instanceof TerminalAST) {
			return factory.tokenRef((TerminalAST) target);
		}
		if (t == ANTLRParser.RULE_REF) {
			return factory.ruleRef(target);
		}
		throw UnsupportedAstShape.INSTANCE;
	}
}
