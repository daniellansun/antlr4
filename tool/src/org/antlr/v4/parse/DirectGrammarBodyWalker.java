/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.v4.parse.DirectGrammarAstWalker.UnsupportedAstShape;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.TerminalAST;

/**
 * Package-private collaborator for {@link DirectGrammarAstWalker} handling
 * parser and lexer rule bodies, alternatives, elements, sets, atoms, and
 * element options.
 */
final class DirectGrammarBodyWalker {
	private final DirectGrammarAstHandler handler;

	/**
	 * Creates a direct grammar body walker from {@code handler}.
	 *
	 * @param handler the handler
	 */
	DirectGrammarBodyWalker(DirectGrammarAstHandler handler) {
		this.handler = handler;
	}

	/**
	 * Builds the lexer construct rule block.
	 *
	 * @param blk ATN fragment for the quantified element
	 */
	void lexerRuleBlock(GrammarAST blk) {
		int n = blk.getChildCount();
		if (n == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (int i = 0; i < n; i++) {
			GrammarAST alt = (GrammarAST) blk.getChild(i);
			if (!(alt instanceof AltAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.currentOuterAltRoot = alt;
			handler.currentOuterAltNumber++;
			handler.discoverOuterAlt((AltAST) alt);
			lexerAlternative(alt);
			handler.finishOuterAlt((AltAST) alt);
		}
	}

	/**
	 * Builds the ATN fragment for the rule block.
	 *
	 * @param blk ATN fragment for the quantified element
	 */
	void ruleBlock(GrammarAST blk) {
		int n = blk.getChildCount();
		if (n == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (int i = 0; i < n; i++) {
			GrammarAST alt = (GrammarAST) blk.getChild(i);
			if (!(alt instanceof AltAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.currentOuterAltRoot = alt;
			handler.currentOuterAltNumber++;
			outerAlternative((AltAST) alt);
		}
	}

	/**
	 * Outer alternative.
	 *
	 * @param alt alternative being built
	 */
	void outerAlternative(AltAST alt) {
		handler.discoverOuterAlt(alt);
		alternative(alt);
		handler.finishOuterAlt(alt);
	}

	private void lexerAlternative(GrammarAST node) {
		handler.enterLexerAlternative(node);
		int t = node.getType();
		if (t == ANTLRParser.LEXER_ALT_ACTION) {
			int n = node.getChildCount();
			if (n < 2) {
				throw UnsupportedAstShape.INSTANCE;
			}
			lexerElements((GrammarAST) node.getChild(0));
			for (int i = 1; i < n; i++) {
				lexerCommand((GrammarAST) node.getChild(i));
			}
		}
		else if (t == ANTLRParser.ALT) {
			lexerElements(node);
		}
		else {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.exitLexerAlternative(node);
	}

	private void lexerElements(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.ALT || node.getChildCount() == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			lexerElement((GrammarAST) node.getChild(i));
		}
	}

	private void lexerCommand(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterLexerCommand(node);
		int t = node.getType();
		if (t == ANTLRParser.LEXER_ACTION_CALL && node.getChildCount() == 2) {
			GrammarAST id = (GrammarAST) node.getChild(0);
			GrammarAST expr = (GrammarAST) node.getChild(1);
			if (id == null || id.getType() != ANTLRParser.ID || expr == null
					|| (expr.getType() != ANTLRParser.ID && expr.getType() != ANTLRParser.INT)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			handler.lexerCallCommand(handler.currentOuterAltNumber, id, expr);
		}
		else if (t == ANTLRParser.ID && node.getChildCount() == 0) {
			handler.lexerCommand(handler.currentOuterAltNumber, node);
		}
		else {
			throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void lexerElement(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterLexerElement(node);
		switch (node.getType()) {
			case ANTLRParser.ASSIGN:
			case ANTLRParser.PLUS_ASSIGN: {
				if (node.getChildCount() != 2 || node.getChild(0).getType() != ANTLRParser.ID) {
					throw UnsupportedAstShape.INSTANCE;
				}
				handler.enterLabeledLexerElement(node);
				GrammarAST rhs = (GrammarAST) node.getChild(1);
				if (rhs.getType() == ANTLRParser.BLOCK) {
					block(rhs);
				}
				else {
					lexerAtom(rhs);
				}
				break;
			}
			case ANTLRParser.ACTION:
				if (!(node instanceof ActionAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				optionalElementOptions(node);
				handler.actionInAlt((ActionAST) node);
				break;
			case ANTLRParser.SEMPRED:
				if (!(node instanceof PredAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				optionalElementOptions(node);
				handler.sempredInAlt((PredAST) node);
				break;
			case ANTLRParser.EPSILON:
				break;
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				lexerBlock((GrammarAST) node.getChild(0));
				handler.exitLexerSubrule(node);
				break;
			case ANTLRParser.BLOCK:
				lexerBlock(node);
				handler.exitLexerSubrule(node);
				break;
			default:
				lexerAtom(node);
				break;
		}
		handler.exitLexerElement(node);
	}

	private void lexerBlock(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		int idx = 0;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.OPTIONS) {
			DirectGrammarAstWalker.walkOptionsSpec(handler, (GrammarAST) node.getChild(idx++), DirectGrammarAstWalker.SCOPE_BLOCK);
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (; idx < n; idx++) {
			lexerAlternative((GrammarAST) node.getChild(idx));
		}
	}

	private void lexerAtom(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		switch (node.getType()) {
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.TOKEN_REF:
				terminal(node);
				break;
			case ANTLRParser.NOT:
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				blockSet((GrammarAST) node.getChild(0));
				break;
			case ANTLRParser.SET:
				blockSet(node);
				break;
			case ANTLRParser.WILDCARD:
				optionalElementOptions(node);
				break;
			case ANTLRParser.LEXER_CHAR_SET:
				break;
			case ANTLRParser.RANGE:
				verifyRange(node);
				break;
			case ANTLRParser.RULE_REF:
				ruleref(node);
				break;
			default:
				throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void alternative(AltAST alt) {
		if (alt == null || alt.getType() != ANTLRParser.ALT) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterAlternative(alt);
		handler.discoverAlt(alt);
		int n = alt.getChildCount();
		int idx = 0;
		if (idx < n && alt.getChild(idx).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			elementOptions((GrammarAST) alt.getChild(idx++));
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		if (!(idx == n - 1 && alt.getChild(idx).getType() == ANTLRParser.EPSILON)) {
			for (; idx < n; idx++) {
				element((GrammarAST) alt.getChild(idx));
			}
		}
		handler.finishAlt(alt);
		handler.exitAlternative(alt);
	}

	private void element(GrammarAST node) {
		if (node == null) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterElement(node);
		switch (node.getType()) {
			case ANTLRParser.ASSIGN:
			case ANTLRParser.PLUS_ASSIGN: {
				if (node.getChildCount() != 2 || node.getChild(0).getType() != ANTLRParser.ID) {
					throw UnsupportedAstShape.INSTANCE;
				}
				GrammarAST id = (GrammarAST) node.getChild(0);
				GrammarAST rhs = (GrammarAST) node.getChild(1);
				element(rhs);
				handler.label(node, id, rhs);
				break;
			}
			case ANTLRParser.ACTION:
				if (!(node instanceof ActionAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				optionalElementOptions(node);
				handler.actionInAlt((ActionAST) node);
				break;
			case ANTLRParser.SEMPRED:
				if (!(node instanceof PredAST)) {
					throw UnsupportedAstShape.INSTANCE;
				}
				optionalElementOptions(node);
				handler.sempredInAlt((PredAST) node);
				break;
			case ANTLRParser.RANGE:
				verifyRange(node);
				break;
			case ANTLRParser.NOT: {
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				GrammarAST target = (GrammarAST) node.getChild(0);
				if (target.getType() == ANTLRParser.SET) {
					blockSet(target);
				}
				else if (target.getType() == ANTLRParser.BLOCK) {
					block(target);
				}
				else {
					throw UnsupportedAstShape.INSTANCE;
				}
				break;
			}
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				if (node.getChildCount() != 1) {
					throw UnsupportedAstShape.INSTANCE;
				}
				block((GrammarAST) node.getChild(0));
				handler.exitSubrule(node);
				break;
			case ANTLRParser.BLOCK:
				block(node);
				handler.exitSubrule(node);
				break;
			default:
				atom(node);
				break;
		}
		handler.exitElement(node);
	}

	private void atom(GrammarAST node) {
		switch (node.getType()) {
			case ANTLRParser.DOT: {
				if (node.getChildCount() != 2 || node.getChild(0).getType() != ANTLRParser.ID) {
					throw UnsupportedAstShape.INSTANCE;
				}
				GrammarAST target = (GrammarAST) node.getChild(1);
				int tt = target.getType();
				if (tt == ANTLRParser.STRING_LITERAL || tt == ANTLRParser.TOKEN_REF) {
					terminal(target);
				}
				else if (tt == ANTLRParser.RULE_REF) {
					ruleref(target);
				}
				else {
					throw UnsupportedAstShape.INSTANCE;
				}
				break;
			}
			case ANTLRParser.WILDCARD:
				optionalElementOptions(node);
				handler.wildcardRef(node);
				break;
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.TOKEN_REF:
				terminal(node);
				break;
			case ANTLRParser.SET:
				blockSet(node);
				break;
			case ANTLRParser.RULE_REF:
				ruleref(node);
				break;
			default:
				throw UnsupportedAstShape.INSTANCE;
		}
	}

	private void blockSet(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.SET || node.getChildCount() == 0) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterBlockSet(node);
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST el = (GrammarAST) node.getChild(i);
			if (el == null) {
				throw UnsupportedAstShape.INSTANCE;
			}
			int et = el.getType();
			if (et == ANTLRParser.STRING_LITERAL && el instanceof TerminalAST) {
				optionalElementOptions(el);
				handler.stringRef((TerminalAST) el);
			}
			else if (et == ANTLRParser.TOKEN_REF && el instanceof TerminalAST) {
				optionalElementOptions(el);
				handler.tokenRef((TerminalAST) el);
			}
			else if (et == ANTLRParser.RANGE) {
				verifyRange(el);
				handler.stringRef((TerminalAST) el.getChild(0));
				handler.stringRef((TerminalAST) el.getChild(1));
			}
			else if (et != ANTLRParser.LEXER_CHAR_SET) {
				throw UnsupportedAstShape.INSTANCE;
			}
		}
		handler.exitBlockSet(node);
	}

	private void block(GrammarAST node) {
		if (node == null || node.getType() != ANTLRParser.BLOCK) {
			throw UnsupportedAstShape.INSTANCE;
		}
		int n = node.getChildCount();
		int idx = 0;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.OPTIONS) {
			DirectGrammarAstWalker.walkOptionsSpec(handler, (GrammarAST) node.getChild(idx++), DirectGrammarAstWalker.SCOPE_BLOCK);
		}
		while (idx < n && node.getChild(idx).getType() == ANTLRParser.AT) {
			idx++;
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.ACTION) {
			idx++;
		}
		if (idx >= n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		for (; idx < n; idx++) {
			GrammarAST alt = (GrammarAST) node.getChild(idx);
			if (!(alt instanceof AltAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			alternative((AltAST) alt);
		}
	}

	private void ruleref(GrammarAST node) {
		int n = node.getChildCount();
		int idx = 0;
		ActionAST arg = null;
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.TEMPLATE_ARGS) {
			idx++;
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.ARG_ACTION) {
			GrammarAST a = (GrammarAST) node.getChild(idx++);
			if (!(a instanceof ActionAST)) {
				throw UnsupportedAstShape.INSTANCE;
			}
			arg = (ActionAST) a;
		}
		if (idx < n && node.getChild(idx).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			elementOptions((GrammarAST) node.getChild(idx++));
		}
		if (idx != n) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.ruleRef(node, arg);
		if (arg != null) {
			handler.actionInAlt(arg);
		}
	}

	private void terminal(GrammarAST node) {
		if (!(node instanceof TerminalAST)) {
			throw UnsupportedAstShape.INSTANCE;
		}
		handler.enterTerminal(node);
		optionalElementOptions(node);
		if (node.getType() == ANTLRParser.STRING_LITERAL) {
			handler.stringRef((TerminalAST) node);
		}
		else {
			handler.tokenRef((TerminalAST) node);
		}
	}

	private void optionalElementOptions(GrammarAST node) {
		int n = node.getChildCount();
		if (n == 0) {
			return;
		}
		if (n == 1 && node.getChild(0).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			elementOptions((GrammarAST) node.getChild(0));
			return;
		}
		throw UnsupportedAstShape.INSTANCE;
	}

	private void elementOptions(GrammarAST node) {
		GrammarAST parent = (GrammarAST) node.getParent();
		if (!(parent instanceof GrammarASTWithOptions)) {
			throw UnsupportedAstShape.INSTANCE;
		}
		GrammarASTWithOptions owner = (GrammarASTWithOptions) parent;
		int n = node.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST opt = (GrammarAST) node.getChild(i);
			if (opt == null) {
				throw UnsupportedAstShape.INSTANCE;
			}
			if (opt.getType() == ANTLRParser.ID && opt.getChildCount() == 0) {
				handler.elementOption(owner, opt, null);
			}
			else if (opt.getType() == ANTLRParser.ASSIGN && opt.getChildCount() == 2) {
				GrammarAST id = (GrammarAST) opt.getChild(0);
				GrammarAST val = (GrammarAST) opt.getChild(1);
				if (id == null || id.getType() != ANTLRParser.ID || val == null
						|| !DirectGrammarAstWalker.isOptionValue(val.getType())) {
					throw UnsupportedAstShape.INSTANCE;
				}
				handler.elementOption(owner, id, val);
			}
			else {
				throw UnsupportedAstShape.INSTANCE;
			}
		}
	}

	private static void verifyRange(GrammarAST node) {
		if (node.getChildCount() != 2
				|| !(node.getChild(0) instanceof TerminalAST)
				|| !(node.getChild(1) instanceof TerminalAST)
				|| node.getChild(0).getType() != ANTLRParser.STRING_LITERAL
				|| node.getChild(1).getType() != ANTLRParser.STRING_LITERAL) {
			throw UnsupportedAstShape.INSTANCE;
		}
	}
}
