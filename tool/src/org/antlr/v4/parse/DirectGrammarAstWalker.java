/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Direct recursive-descent AST walker mirroring {@link GrammarTreeVisitor}
 * without classloading ANTLR 3's 57-class {@code GrammarTreeVisitor} / DFA
 * hierarchy or allocating {@code CommonTreeNodeStream}s on valid grammar trees.
 *
 * <p>Throws {@link UnsupportedAstShape} on unexpected malformed AST nodes so
 * callers can fall back to {@link GrammarTreeVisitor} for identical error
 * recovery.</p>
 *
 * @since 4.13.2.25
 */
public final class DirectGrammarAstWalker {
	/**
	 * Scope grammar of this direct grammar AST walker.
	 */
	static final int SCOPE_GRAMMAR = 0;
	/**
	 * Scope rule of this direct grammar AST walker.
	 */
	static final int SCOPE_RULE = 1;
	/**
	 * Scope block of this direct grammar AST walker.
	 */
	static final int SCOPE_BLOCK = 2;

	/**
	 * Stackless internal signal thrown when a malformed AST shape requires
	 * fallback to legacy {@link GrammarTreeVisitor}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class UnsupportedAstShape extends RuntimeException {
		private static final long serialVersionUID = 1L;
		/**
		 * Instance of this unsupported AST shape.
		 * @since 4.13.2.25
		 */
		public static final UnsupportedAstShape INSTANCE = new UnsupportedAstShape();

		private UnsupportedAstShape() {
			super(null, null, false, false);
		}
	}

	private final DirectGrammarAstHandler handler;
	private final DirectGrammarBodyWalker body;

	private DirectGrammarAstWalker(DirectGrammarAstHandler handler) {
		this.handler = handler;
		this.body = new DirectGrammarBodyWalker(handler);
	}

	/**
	 * Walks a full {@code GRAMMAR} root AST, invoking callbacks on {@code handler}.
	 *
	 * @param root grammar root AST
	 * @param handler callback receiver
	 * @throws UnsupportedAstShape if {@code root} has an unexpected malformed structure
	 * @since 4.13.2.25
	 */
	public static void visitGrammar(GrammarAST root, DirectGrammarAstHandler handler) {
		new DirectGrammarAstWalker(handler).grammarSpec(root);
	}

	/**
	 * Walks a single parser {@code RULE} AST, invoking callbacks on {@code handler}.
	 *
	 * @param ruleAST parser rule AST
	 * @param handler callback receiver
	 * @throws UnsupportedAstShape if {@code ruleAST} has an unexpected malformed structure
	 * @since 4.13.2.25
	 */
	public static void visitRule(GrammarAST ruleAST, DirectGrammarAstHandler handler) {
		new DirectGrammarAstWalker(handler).rule(ruleAST);
	}

	/**
	 * Walks a single parser outer alternative {@link AltAST}, invoking callbacks on {@code handler}.
	 *
	 * @param altAST outer alternative AST
	 * @param handler callback receiver
	 * @throws UnsupportedAstShape if {@code altAST} has an unexpected malformed structure
	 * @since 4.13.2.25
	 */
	public static void visitOuterAlternative(AltAST altAST, DirectGrammarAstHandler handler) {
		new DirectGrammarBodyWalker(handler).outerAlternative(altAST);
	}

	/**
	 * Walks options spec.
	 *
	 * @param handler the handler
	 * @param node grammar AST node for this construct
	 * @param scope scope of a named action, such as {@code header} or {@code members}
	 */
	static void walkOptionsSpec(DirectGrammarAstHandler handler, GrammarAST node, int scope) {
		if (node.getType() != ANTLRParser.OPTIONS) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST opt = (GrammarAST) node.getChild(i);
			if (opt == null || opt.getType() != ANTLRParser.ASSIGN || opt.getChildCount() != 2) {
				throw UnsupportedAstShape.INSTANCE;
			}
			GrammarAST id = (GrammarAST) opt.getChild(0);
			GrammarAST val = (GrammarAST) opt.getChild(1);
			if (id == null || id.getType() != ANTLRParser.ID || val == null || !isOptionValue(val.getType())) {
				throw UnsupportedAstShape.INSTANCE;
			}
			if (scope == SCOPE_BLOCK) {
				handler.blockOption(id, val);
			}
			else if (scope == SCOPE_RULE) {
				handler.ruleOption(id, val);
			}
			else {
				handler.grammarOption(id, val);
			}
		}
	}

	/**
	 * Returns whether option value.
	 *
	 * @param type token type or result kind
	 * @return {@code true} when option value
	 */
	static boolean isOptionValue(int type) {
		return type == ANTLRParser.ID
			|| type == ANTLRParser.STRING_LITERAL
			|| type == ANTLRParser.INT
			|| type == ANTLRParser.ACTION;
	}

	private void grammarSpec(GrammarAST root) {
		if (!(root instanceof GrammarRootAST) || root.getType() != ANTLRParser.GRAMMAR || root.getChildCount() < 2) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST id = (GrammarAST) root.getChild(0);
		if (id == null || id.getType() != ANTLRParser.ID) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.grammarName = id.getText();
		handler.discoverGrammar((GrammarRootAST) root, id);

		int n = root.getChildCount();
		int idx = 1;
		GrammarAST firstPrequel = null;
		while (idx < n && isPrequel(root.getChild(idx).getType())) {
			GrammarAST prequel = (GrammarAST) root.getChild(idx++);
			if (firstPrequel == null) {
				firstPrequel = prequel;
			}
			prequelConstruct(prequel);
		}
		handler.finishPrequels(firstPrequel);

		if (idx >= n || root.getChild(idx).getType() != ANTLRParser.RULES) {
			throw UnsupportedAstShape.INSTANCE;
		}
		rules((GrammarAST) root.getChild(idx++));

		while (idx < n) {
			GrammarAST m = (GrammarAST) root.getChild(idx++);
			if (m == null || m.getType() != ANTLRParser.MODE) {
				throw UnsupportedAstShape.INSTANCE;
			}
			mode(m);
		}
		handler.finishGrammar((GrammarRootAST) root, id);
	}

	private static boolean isPrequel(int type) {
		return type == ANTLRParser.OPTIONS
			|| type == ANTLRParser.IMPORT
			|| type == ANTLRParser.TOKENS_SPEC
			|| type == ANTLRParser.CHANNELS
			|| type == ANTLRParser.AT;
	}

	private void prequelConstruct(GrammarAST node) {
		switch (node.getType()) {
			case ANTLRParser.OPTIONS:
				walkOptionsSpec(handler, node, SCOPE_GRAMMAR);
				break;
			case ANTLRParser.IMPORT:
				delegateGrammars(node);
				break;
			case ANTLRParser.TOKENS_SPEC:
				tokensSpec(node);
				break;
			case ANTLRParser.CHANNELS:
				channelsSpec(node);
				break;
			case ANTLRParser.AT:
				globalAction(node);
				break;
			default:
				throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void delegateGrammars(GrammarAST node) {
		int n = node.getChildCount();
		if (n == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (int i = 0; i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null) {
				throw UnsupportedAstShape.INSTANCE;
			}
			if (c.getType() == ANTLRParser.ASSIGN && c.getChildCount() == 2) {
				GrammarAST label = (GrammarAST) c.getChild(0);
				GrammarAST id = (GrammarAST) c.getChild(1);
				if (label == null || id == null || label.getType() != ANTLRParser.ID || id.getType() != ANTLRParser.ID) {
					throw UnsupportedAstShape.INSTANCE;
				}
				handler.importGrammar(label, id);
			}
			else if (c.getType() == ANTLRParser.ID && c.getChildCount() == 0) {
				handler.importGrammar(null, c);
			}
			else {
				throw UnsupportedAstShape.INSTANCE;
			}
		}
	}

	private void tokensSpec(GrammarAST node) {
		int n = node.getChildCount();
		if (n == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (int i = 0; i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() != ANTLRParser.ID || c.getChildCount() != 0) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.defineToken(c);
		}
	}

	private void channelsSpec(GrammarAST node) {
		handler.enterChannelsSpec(node);
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() != ANTLRParser.ID || c.getChildCount() != 0) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.defineChannel(c);
		}
	}

	private void globalAction(GrammarAST node) {
		int n = node.getChildCount();
		if (n == 2) {
			GrammarAST name = (GrammarAST) node.getChild(0);
			GrammarAST act = (GrammarAST) node.getChild(1);
			if (name == null || name.getType() != ANTLRParser.ID || !(act instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.globalNamedAction(null, name, (ActionAST) act);
		}
		else if (n == 3) {
			GrammarAST sc = (GrammarAST) node.getChild(0);
			GrammarAST name = (GrammarAST) node.getChild(1);
			GrammarAST act = (GrammarAST) node.getChild(2);
			if (sc == null || sc.getType() != ANTLRParser.ID
					|| name == null || name.getType() != ANTLRParser.ID
					|| !(act instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.globalNamedAction(sc, name, (ActionAST) act);
		}
		else {
			throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void rules(GrammarAST node) {
		handler.discoverRules(node);
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST r = (GrammarAST) node.getChild(i);
			if (r == null || r.getType() != ANTLRParser.RULE || r.getChildCount() < 2) {
				throw UnsupportedAstShape.INSTANCE;
			}
			int idType = r.getChild(0).getType();
			if (idType == ANTLRParser.TOKEN_REF) {
				lexerRule(r);
			}
			else if (idType == ANTLRParser.RULE_REF) {
				rule(r);
			}
			else {
				throw UnsupportedAstShape.INSTANCE;
			}
		}
		handler.finishRules(node);
	}

	private void mode(GrammarAST node) {
		handler.enterMode(node);
		int n = node.getChildCount();
		if (n < 1 || node.getChild(0).getType() != ANTLRParser.ID) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST id = (GrammarAST) node.getChild(0);
		handler.currentModeName = id.getText();
		handler.modeDef(node, id);
		for (int i = 1; i < n; i++) {
			lexerRule((GrammarAST) node.getChild(i));
		}
		handler.exitMode(node);
	}

	private void lexerRule(GrammarAST node) {
		if (!(node instanceof RuleAST) || node.getType() != ANTLRParser.RULE || node.getChildCount() < 2) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST id = (GrammarAST) node.getChild(0);
		if (id == null || id.getType() != ANTLRParser.TOKEN_REF) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.currentOuterAltNumber = 0;
		handler.currentRuleName = id.getText();
		handler.currentRuleAST = node;

		List<GrammarAST> mods = Collections.emptyList();
		int n = node.getChildCount();
		int idx = 1;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.RULEMODIFIERS) {
			GrammarAST rm = (GrammarAST) node.getChild(idx++);
			if (rm.getChildCount() != 1 || rm.getChild(0).getType() != ANTLRParser.FRAGMENT) {
				throw UnsupportedAstShape.INSTANCE;
			}
			mods = new ArrayList<GrammarAST>(1);
			mods.add((GrammarAST) rm.getChild(0));
		}
		GrammarAST lastOpts = null;
		while (idx < n && node.getChild(idx).getType() == ANTLRParser.OPTIONS) {
			lastOpts = (GrammarAST) node.getChild(idx++);
			walkOptionsSpec(handler, lastOpts, SCOPE_RULE);
		}
		if (idx != n - 1 || node.getChild(idx).getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST blk = (GrammarAST) node.getChild(idx);
		handler.discoverLexerRule((RuleAST) node, id, mods, lastOpts, blk);
		body.lexerRuleBlock(blk);
		handler.finishLexerRule((RuleAST) node, id, blk);
		handler.currentRuleName = null;
		handler.currentRuleAST = null;
		handler.exitLexerRule(node);
	}

	private void rule(GrammarAST node) {
		if (!(node instanceof RuleAST) || node.getType() != ANTLRParser.RULE || node.getChildCount() < 2) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST id = (GrammarAST) node.getChild(0);
		if (id == null || id.getType() != ANTLRParser.RULE_REF) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.currentOuterAltNumber = 0;
		handler.currentRuleName = id.getText();
		handler.currentRuleAST = node;

		List<GrammarAST> mods = Collections.emptyList();
		List<GrammarAST> actions = Collections.emptyList();
		ActionAST arg = null;
		ActionAST ret = null;
		GrammarAST thr = null;
		ActionAST loc = null;
		GrammarAST opts = null;

		int n = node.getChildCount();
		int idx = 1;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.RULEMODIFIERS) {
			GrammarAST rm = (GrammarAST) node.getChild(idx++);
			int mn = rm.getChildCount();
			if (mn == 0) {
				throw UnsupportedAstShape.INSTANCE;
			}
			mods = new ArrayList<GrammarAST>(mn);
			for (int i = 0; i < mn; i++) {
				GrammarAST m = (GrammarAST) rm.getChild(i);
				int mt = m.getType();
				if (mt != ANTLRParser.PUBLIC && mt != ANTLRParser.PRIVATE
						&& mt != ANTLRParser.PROTECTED && mt != ANTLRParser.FRAGMENT) {
					throw UnsupportedAstShape.INSTANCE;
				}
				mods.add(m);
			}
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.RULE_PARAMS) {
			idx++;
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.ARG_ACTION) {
			GrammarAST a = (GrammarAST) node.getChild(idx++);
			if (!(a instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			arg = (ActionAST) a;
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.RETURNS) {
			GrammarAST rNode = (GrammarAST) node.getChild(idx++);
			if (rNode.getChildCount() != 1 || !(rNode.getChild(0) instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			ret = (ActionAST) rNode.getChild(0);
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.THROWS) {
			thr = (GrammarAST) node.getChild(idx++);
			if (thr.getChildCount() == 0) {
				throw UnsupportedAstShape.INSTANCE;
			}
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.LOCALS) {
			GrammarAST lNode = (GrammarAST) node.getChild(idx++);
			if (lNode.getChildCount() != 1 || !(lNode.getChild(0) instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			loc = (ActionAST) lNode.getChild(0);
		}
		while (idx < n) {
			int t = node.getChild(idx).getType();
			if (t == ANTLRParser.OPTIONS) {
				opts = (GrammarAST) node.getChild(idx++);
				walkOptionsSpec(handler, opts, SCOPE_RULE);
			}
			else if (t == ANTLRParser.AT) {
				GrammarAST a = (GrammarAST) node.getChild(idx++);
				if (a.getChildCount() == 1 && a.getChild(0).getType() == ANTLRParser.ID
						&& "inline".equals(a.getChild(0).getText())) {
					if (actions.isEmpty()) {
						actions = new ArrayList<GrammarAST>(2);
					}
					actions.add(a);
				}
				else if (a.getChildCount() == 2 && a.getChild(0).getType() == ANTLRParser.ID
						&& a.getChild(1).getType() == ANTLRParser.ACTION) {
					if (actions.isEmpty()) {
						actions = new ArrayList<GrammarAST>(2);
					}
					actions.add(a);
				}
				else {
					throw UnsupportedAstShape.INSTANCE;
				}
			}
			else {
				break;
			}
		}
		if (idx >= n || node.getChild(idx).getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarAST blk = (GrammarAST) node.getChild(idx++);
		handler.discoverRule((RuleAST) node, id, mods, arg, ret, thr, opts, loc, actions, blk);
		body.ruleBlock(blk);

		while (idx < n && node.getChild(idx).getType() == ANTLRParser.CATCH) {
			GrammarAST c = (GrammarAST) node.getChild(idx++);
			if (c.getChildCount() != 2 || c.getChild(0).getType() != ANTLRParser.ARG_ACTION
					|| !(c.getChild(1) instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.ruleCatch((GrammarAST) c.getChild(0), (ActionAST) c.getChild(1));
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.FINALLY) {
			GrammarAST f = (GrammarAST) node.getChild(idx++);
			if (f.getChildCount() != 1 || !(f.getChild(0) instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.finallyAction((ActionAST) f.getChild(0));
		}
		if (idx != n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.finishRule((RuleAST) node, id, blk);
		handler.currentRuleName = null;
		handler.currentRuleAST = null;
	}
}
