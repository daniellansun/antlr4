/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RangeAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;

/**
 * Clean-room element, atom, block, set, option, and template-argument parser
 * collaborator for {@link DirectG4RuleParser}, unifying parser and lexer
 * element/atom/block handling via a zero-lambda {@link ElementSyntax} strategy
 * with exact {@code ANTLRParser.g} AST parity.
 */
final class DirectG4ElementParser {

	/**
	 * Varying parser vs. lexer syntax hooks (zero-lambda {@code static final}
	 * singletons to avoid {@code LambdaMetafactory} on Cold Tool paths).
	 */
	abstract static class ElementSyntax {
		static final ElementSyntax PARSER = new ElementSyntax() {
			@Override
			AltAST parseRuleBlockAlt(DirectG4RuleParser rp) {
				return rp.parseLabeledAlt();
			}

			@Override
			AltAST parseSubBlockAlt(DirectG4RuleParser rp) {
				return rp.parseAlternative();
			}

			@Override
			void parseBlockHeader(DirectG4ElementParser ep, DirectG4RuleParser rp, BlockAST blk) {
				int t1 = ep.p.la(1);
				if (t1 == ANTLRParser.OPTIONS || t1 == ANTLRParser.AT || t1 == ANTLRParser.COLON) {
					if (ep.p.la(1) == ANTLRParser.OPTIONS) {
						blk.addChild(ep.p.parseOptionsSpec());
					}
					while (ep.p.la(1) == ANTLRParser.AT) {
						blk.addChild(rp.parseRuleAction());
					}
					ep.p.match(ANTLRParser.COLON);
				}
			}

			@Override
			GrammarAST parseRuleRefAtom(DirectG4ElementParser ep) {
				return ep.parseRuleRef();
			}

			@Override
			boolean allowsLexerCharSet() {
				return false;
			}
		};

		static final ElementSyntax LEXER = new ElementSyntax() {
			@Override
			AltAST parseRuleBlockAlt(DirectG4RuleParser rp) {
				return rp.parseLexerAlt();
			}

			@Override
			AltAST parseSubBlockAlt(DirectG4RuleParser rp) {
				return rp.parseLexerAlt();
			}

			@Override
			void parseBlockHeader(DirectG4ElementParser ep, DirectG4RuleParser rp, BlockAST blk) {
				if (ep.p.la(1) == ANTLRParser.OPTIONS) {
					blk.addChild(ep.p.parseOptionsSpec());
					ep.p.match(ANTLRParser.COLON);
				}
			}

			@Override
			GrammarAST parseRuleRefAtom(DirectG4ElementParser ep) {
				CommonToken tok = ep.p.consume();
				RuleRefAST node = new RuleRefAST(tok);
				ep.p.setBounds(node, tok);
				return node;
			}

			@Override
			boolean allowsLexerCharSet() {
				return true;
			}
		};

		abstract AltAST parseRuleBlockAlt(DirectG4RuleParser rp);

		abstract AltAST parseSubBlockAlt(DirectG4RuleParser rp);

		abstract void parseBlockHeader(DirectG4ElementParser ep, DirectG4RuleParser rp, BlockAST blk);

		abstract GrammarAST parseRuleRefAtom(DirectG4ElementParser ep);

		abstract boolean allowsLexerCharSet();
	}

	private final DirectG4Parser p;
	private final DirectG4RuleParser rp;

	DirectG4ElementParser(DirectG4Parser parser, DirectG4RuleParser ruleParser) {
		this.p = parser;
		this.rp = ruleParser;
	}

	static boolean isElementStart(int t, ElementSyntax syntax) {
		return t == ANTLRParser.TOKEN_REF
			|| t == ANTLRParser.STRING_LITERAL
			|| t == ANTLRParser.RULE_REF
			|| t == ANTLRParser.NOT
			|| t == ANTLRParser.DOT
			|| t == ANTLRParser.LPAREN
			|| t == ANTLRParser.ACTION
			|| t == ANTLRParser.SEMPRED
			|| (syntax.allowsLexerCharSet() && t == ANTLRParser.LEXER_CHAR_SET);
	}

	GrammarAST parseElement(ElementSyntax syntax) {
		CommonToken start = p.lt(1);
		int t1 = p.la(1);
		if (t1 == ANTLRParser.ACTION || t1 == ANTLRParser.SEMPRED) {
			return parseActionElement();
		}
		if (t1 == ANTLRParser.LPAREN) {
			BlockAST blk = parseBlock(syntax);
			return applyEbnfToBlock(blk, start);
		}
		GrammarAST core;
		if ((t1 == ANTLRParser.RULE_REF || t1 == ANTLRParser.TOKEN_REF)
				&& (p.la(2) == ANTLRParser.ASSIGN || p.la(2) == ANTLRParser.PLUS_ASSIGN)) {
			GrammarAST id = p.parseId();
			CommonToken ass = p.consume();
			GrammarAST rhs = p.la(1) == ANTLRParser.LPAREN ? parseBlock(syntax) : parseAtom(syntax);
			core = new GrammarAST(ass);
			core.addChild(id);
			core.addChild(rhs);
			p.setBounds(core, start);
		}
		else {
			core = parseAtom(syntax);
		}
		return applyEbnfToAtom(core, start);
	}

	BlockAST parseBlock(ElementSyntax syntax) {
		p.enterDepth();
		try {
			CommonToken lp = p.match(ANTLRParser.LPAREN);
			BlockAST blk = new BlockAST(ANTLRParser.BLOCK, lp, "BLOCK");
			syntax.parseBlockHeader(this, rp, blk);
			blk.addChild(syntax.parseSubBlockAlt(rp));
			while (p.la(1) == ANTLRParser.OR) {
				p.consume();
				blk.addChild(syntax.parseSubBlockAlt(rp));
			}
			p.match(ANTLRParser.RPAREN);
			p.setBounds(blk, lp);
			GrammarAST options = (GrammarAST) blk.getFirstChildWithType(ANTLRParser.OPTIONS);
			if (options != null) {
				Grammar.setNodeOptions(blk, options);
			}
			return blk;
		}
		finally {
			p.leaveDepth();
		}
	}

	private GrammarAST parseAtom(ElementSyntax syntax) {
		int t1 = p.la(1);
		if (t1 == ANTLRParser.STRING_LITERAL && p.la(2) == ANTLRParser.RANGE) {
			return parseRange();
		}
		if (t1 == ANTLRParser.TOKEN_REF || t1 == ANTLRParser.STRING_LITERAL) {
			return parseTerminal();
		}
		if (t1 == ANTLRParser.RULE_REF) {
			return syntax.parseRuleRefAtom(this);
		}
		if (t1 == ANTLRParser.NOT) {
			return parseNotSet();
		}
		if (t1 == ANTLRParser.DOT) {
			return parseWildcard();
		}
		if (t1 == ANTLRParser.LEXER_CHAR_SET && syntax.allowsLexerCharSet()) {
			CommonToken tok = p.consume();
			GrammarAST node = new GrammarAST(tok);
			p.setBounds(node, tok);
			return node;
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private GrammarAST parseActionElement() {
		CommonToken tok = p.consume();
		GrammarAST node = tok.getType() == ANTLRParser.SEMPRED ? new PredAST(tok) : new ActionAST(tok);
		if (p.la(1) == ANTLRParser.LT) {
			GrammarAST opts = parseElementOptions();
			node.addChild(opts);
			Grammar.setNodeOptions(node, opts);
		}
		p.setBounds(node, tok);
		return node;
	}

	private GrammarAST applyEbnfToAtom(GrammarAST elem, CommonToken elemStart) {
		GrammarAST suffix = tryParseEbnfSuffix();
		if (suffix == null) {
			return elem;
		}
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK, elemStart, "BLOCK");
		AltAST alt = new AltAST(p.imaginaryToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(elem);
		blk.addChild(alt);
		suffix.addChild(blk);
		p.setBounds(suffix, elemStart);
		return suffix;
	}

	private GrammarAST applyEbnfToBlock(BlockAST blk, CommonToken blkStart) {
		GrammarAST suffix = tryParseEbnfSuffix();
		if (suffix == null) {
			return blk;
		}
		suffix.addChild(blk);
		p.setBounds(suffix, blkStart);
		return suffix;
	}

	private GrammarAST tryParseEbnfSuffix() {
		int t = p.la(1);
		if (t != ANTLRParser.QUESTION && t != ANTLRParser.STAR && t != ANTLRParser.PLUS) {
			return null;
		}
		CommonToken op = p.consume();
		CommonToken nongreedy = p.la(1) == ANTLRParser.QUESTION ? p.consume() : null;
		GrammarAST node;
		if (t == ANTLRParser.QUESTION) {
			node = new OptionalBlockAST(ANTLRParser.OPTIONAL, op, nongreedy);
		}
		else if (t == ANTLRParser.STAR) {
			node = new StarBlockAST(ANTLRParser.CLOSURE, op, nongreedy);
		}
		else {
			node = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, op, nongreedy);
		}
		p.setBounds(node, op);
		return node;
	}

	private TerminalAST parseWildcard() {
		CommonToken dot = p.match(ANTLRParser.DOT);
		TerminalAST node = new TerminalAST(ANTLRParser.WILDCARD, dot);
		if (p.la(1) == ANTLRParser.LT) {
			GrammarAST opts = parseElementOptions();
			node.addChild(opts);
			Grammar.setNodeOptions(node, opts);
		}
		p.setBounds(node, dot);
		return node;
	}

	private NotAST parseNotSet() {
		CommonToken notTok = p.match(ANTLRParser.NOT);
		NotAST node = new NotAST(ANTLRParser.NOT, notTok);
		if (p.la(1) == ANTLRParser.LPAREN) {
			CommonToken lp = p.consume();
			SetAST set = new SetAST(ANTLRParser.SET, lp, "SET");
			set.addChild(parseSetElement());
			while (p.la(1) == ANTLRParser.OR) {
				p.consume();
				set.addChild(parseSetElement());
			}
			p.match(ANTLRParser.RPAREN);
			p.setBounds(set, lp);
			node.addChild(set);
		}
		else {
			CommonToken elemStart = p.lt(1);
			GrammarAST elem = parseSetElement();
			SetAST set = new SetAST(ANTLRParser.SET, elemStart, "SET");
			set.addChild(elem);
			p.setBounds(set, elemStart);
			node.addChild(set);
		}
		p.setBounds(node, notTok);
		return node;
	}

	private GrammarAST parseSetElement() {
		int t1 = p.la(1);
		if (t1 == ANTLRParser.STRING_LITERAL && p.la(2) == ANTLRParser.RANGE) {
			return parseRange();
		}
		if (t1 == ANTLRParser.TOKEN_REF || t1 == ANTLRParser.STRING_LITERAL) {
			CommonToken tok = p.consume();
			TerminalAST node = new TerminalAST(tok);
			if (p.la(1) == ANTLRParser.LT) {
				node.addChild(parseElementOptions());
			}
			p.setBounds(node, tok);
			return node;
		}
		if (t1 == ANTLRParser.LEXER_CHAR_SET) {
			CommonToken tok = p.consume();
			GrammarAST node = new GrammarAST(tok);
			p.setBounds(node, tok);
			return node;
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private RuleRefAST parseRuleRef() {
		CommonToken refTok = p.match(ANTLRParser.RULE_REF);
		RuleRefAST node = new RuleRefAST(refTok);
		if (isTemplateArgsAhead()) {
			node.addChild(parseTemplateArgs());
		}
		if (p.la(1) == ANTLRParser.ARG_ACTION) {
			CommonToken argTok = p.consume();
			ActionAST argNode = new ActionAST(argTok);
			p.setBounds(argNode, argTok);
			node.addChild(argNode);
		}
		if (p.la(1) == ANTLRParser.LT) {
			GrammarAST opts = parseElementOptions();
			node.addChild(opts);
			Grammar.setNodeOptions(node, opts);
		}
		p.setBounds(node, refTok);
		return node;
	}

	private GrammarAST parseTemplateArgs() {
		p.enterDepth();
		try {
			CommonToken ltTok = p.match(ANTLRParser.LT);
			GrammarAST node = new GrammarAST(ANTLRParser.TEMPLATE_ARGS, ltTok, "TEMPLATE_ARGS");
			node.addChild(parseTemplateArg());
			while (p.la(1) == ANTLRParser.COMMA) {
				p.consume();
				node.addChild(parseTemplateArg());
			}
			p.match(ANTLRParser.GT);
			p.hasParameterizedConstructs = true;
			p.setBounds(node, ltTok);
			return node;
		}
		finally {
			p.leaveDepth();
		}
	}

	private GrammarAST parseTemplateArg() {
		int t1 = p.la(1);
		if (t1 == ANTLRParser.RULE_REF) {
			CommonToken tok = p.consume();
			RuleRefAST node = new RuleRefAST(tok);
			if (isTemplateArgsAhead()) {
				node.addChild(parseTemplateArgs());
			}
			p.setBounds(node, tok);
			return node;
		}
		if (t1 == ANTLRParser.TOKEN_REF || t1 == ANTLRParser.STRING_LITERAL) {
			CommonToken tok = p.consume();
			TerminalAST node = new TerminalAST(tok);
			p.setBounds(node, tok);
			return node;
		}
		if (t1 == ANTLRParser.NOT) {
			return parseNotSet();
		}
		if (t1 == ANTLRParser.LPAREN) {
			return parseBlock(ElementSyntax.PARSER);
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private RangeAST parseRange() {
		CommonToken s1 = p.match(ANTLRParser.STRING_LITERAL);
		CommonToken rangeTok = p.match(ANTLRParser.RANGE);
		CommonToken s2 = p.match(ANTLRParser.STRING_LITERAL);
		RangeAST node = new RangeAST(rangeTok);
		TerminalAST left = new TerminalAST(s1);
		p.setSingleTokenBounds(left, s1);
		TerminalAST right = new TerminalAST(s2);
		p.setSingleTokenBounds(right, s2);
		node.addChild(left);
		node.addChild(right);
		p.setBounds(node, s1);
		return node;
	}

	private TerminalAST parseTerminal() {
		CommonToken tok = p.consume();
		TerminalAST node = new TerminalAST(tok);
		if (p.la(1) == ANTLRParser.LT) {
			GrammarAST opts = parseElementOptions();
			node.addChild(opts);
			Grammar.setNodeOptions(node, opts);
		}
		p.setBounds(node, tok);
		return node;
	}

	GrammarAST parseElementOptions() {
		CommonToken ltTok = p.match(ANTLRParser.LT);
		GrammarAST node = new GrammarAST(ANTLRParser.ELEMENT_OPTIONS, ltTok, "ELEMENT_OPTIONS");
		if (p.la(1) != ANTLRParser.GT) {
			node.addChild(parseElementOption());
			while (p.la(1) == ANTLRParser.COMMA) {
				p.consume();
				node.addChild(parseElementOption());
			}
		}
		p.match(ANTLRParser.GT);
		p.setBounds(node, ltTok);
		return node;
	}

	private GrammarAST parseElementOption() {
		int t1 = p.la(1);
		if ((t1 == ANTLRParser.RULE_REF || t1 == ANTLRParser.TOKEN_REF) && p.la(2) == ANTLRParser.ASSIGN) {
			CommonToken start = p.lt(1);
			GrammarAST id = p.parseId();
			CommonToken assign = p.consume();
			GrammarAST val = p.parseOptionValue();
			GrammarAST node = new GrammarAST(assign);
			node.addChild(id);
			node.addChild(val);
			p.setBounds(node, start);
			return node;
		}
		return p.parseQid();
	}

	private boolean isTemplateArgsAhead() {
		return p.la(1) == ANTLRParser.LT && scanTemplateArgs(1, 0) > 0;
	}

	private int scanTemplateArgs(int k, int depth) {
		if (depth > DirectG4Parser.MAX_DEPTH || p.la(k) != ANTLRParser.LT) {
			return -1;
		}
		k++;
		while (true) {
			k = scanTemplateArg(k, depth);
			if (k < 0) {
				return -1;
			}
			int la = p.la(k);
			if (la == ANTLRParser.COMMA) {
				k++;
				continue;
			}
			return la == ANTLRParser.GT ? (k + 1) : -1;
		}
	}

	private int scanTemplateArg(int k, int depth) {
		int la = p.la(k);
		if (la == ANTLRParser.RULE_REF) {
			return p.la(k + 1) == ANTLRParser.LT ? scanTemplateArgs(k + 1, depth + 1) : (k + 1);
		}
		if (la == ANTLRParser.TOKEN_REF || la == ANTLRParser.STRING_LITERAL) {
			return k + 1;
		}
		if (la == ANTLRParser.LPAREN) {
			return scanBalanced(k, ANTLRParser.LPAREN, ANTLRParser.RPAREN);
		}
		if (la != ANTLRParser.NOT) {
			return -1;
		}
		return scanNegatedTemplateArg(k + 1);
	}

	private int scanNegatedTemplateArg(int nextPos) {
		int next = p.la(nextPos);
		if (next == ANTLRParser.LPAREN) {
			return scanBalanced(nextPos, ANTLRParser.LPAREN, ANTLRParser.RPAREN);
		}
		if (next == ANTLRParser.STRING_LITERAL && p.la(nextPos + 1) == ANTLRParser.RANGE
				&& p.la(nextPos + 2) == ANTLRParser.STRING_LITERAL) {
			return nextPos + 3;
		}
		if (next == ANTLRParser.TOKEN_REF || next == ANTLRParser.STRING_LITERAL) {
			return p.la(nextPos + 1) == ANTLRParser.LT
				? scanBalanced(nextPos + 1, ANTLRParser.LT, ANTLRParser.GT)
				: (nextPos + 1);
		}
		return next == ANTLRParser.LEXER_CHAR_SET ? (nextPos + 1) : -1;
	}

	private int scanBalanced(int k, int openTok, int closeTok) {
		if (p.la(k) != openTok) {
			return -1;
		}
		int depth = 1;
		k++;
		while (depth > 0) {
			int la = p.la(k);
			if (la == Token.EOF) {
				return -1;
			}
			if (la == openTok) {
				depth++;
			}
			else if (la == closeTok) {
				depth--;
			}
			k++;
		}
		return k;
	}
}
