/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.parse.DirectG4ElementParser.ElementSyntax;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;

/**
 * Clean-room rule, alternative, and lexer-command parser collaborator for
 * {@link DirectG4Parser}, delegating element, atom, block, set, and
 * template-argument parsing to {@link DirectG4ElementParser}.
 */
final class DirectG4RuleParser {
	private final DirectG4Parser p;
	private final DirectG4ElementParser elem;

	DirectG4RuleParser(DirectG4Parser parser) {
		this.p = parser;
		this.elem = new DirectG4ElementParser(parser, this);
	}

	RuleAST parseRule() {
		int t = p.la(1);
		if (t == ANTLRParser.RULE_REF) {
			return parseParserRule();
		}
		if (t == ANTLRParser.FRAGMENT || t == ANTLRParser.TOKEN_REF) {
			return parseLexerRule();
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private RuleAST parseParserRule() {
		CommonToken start = p.lt(1);
		CommonToken ruleRef = p.match(ANTLRParser.RULE_REF);
		RuleAST ruleNode = new RuleAST(p.imaginaryToken(ANTLRParser.RULE, "RULE"));
		GrammarAST nameNode = new GrammarAST(ruleRef);
		p.setBounds(nameNode, ruleRef);
		ruleNode.addChild(nameNode);

		if (p.la(1) == ANTLRParser.LT) {
			CommonToken lp = p.consume();
			GrammarAST params = new GrammarAST(ANTLRParser.RULE_PARAMS, lp, "RULE_PARAMS");
			params.addChild(p.parseId());
			while (p.la(1) == ANTLRParser.COMMA) {
				p.consume();
				params.addChild(p.parseId());
			}
			p.match(ANTLRParser.GT);
			p.hasParameterizedConstructs = true;
			ruleNode.addChild(params);
		}

		if (p.la(1) == ANTLRParser.ARG_ACTION) {
			CommonToken argTok = p.consume();
			ActionAST argNode = new ActionAST(argTok);
			p.setBounds(argNode, argTok);
			ruleNode.addChild(argNode);
		}

		if (p.la(1) == ANTLRParser.RETURNS) {
			CommonToken retTok = p.consume();
			CommonToken argTok = p.match(ANTLRParser.ARG_ACTION);
			GrammarAST retNode = new GrammarAST(retTok);
			ActionAST argNode = new ActionAST(argTok);
			p.setBounds(argNode, argTok);
			retNode.addChild(argNode);
			p.setBounds(retNode, retTok);
			ruleNode.addChild(retNode);
		}

		if (p.la(1) == ANTLRParser.THROWS) {
			CommonToken thTok = p.consume();
			GrammarAST thNode = new GrammarAST(thTok);
			thNode.addChild(p.parseQid());
			while (p.la(1) == ANTLRParser.COMMA) {
				p.consume();
				thNode.addChild(p.parseQid());
			}
			p.setBounds(thNode, thTok);
			ruleNode.addChild(thNode);
		}

		if (p.la(1) == ANTLRParser.LOCALS) {
			CommonToken locTok = p.consume();
			CommonToken argTok = p.match(ANTLRParser.ARG_ACTION);
			GrammarAST locNode = new GrammarAST(locTok);
			ActionAST argNode = new ActionAST(argTok);
			p.setBounds(argNode, argTok);
			locNode.addChild(argNode);
			p.setBounds(locNode, locTok);
			ruleNode.addChild(locNode);
		}

		while (p.la(1) == ANTLRParser.OPTIONS || p.la(1) == ANTLRParser.AT) {
			if (p.la(1) == ANTLRParser.OPTIONS) {
				ruleNode.addChild(p.parseOptionsSpec());
			}
			else {
				ruleNode.addChild(parseRuleAction());
			}
		}

		CommonToken colon = p.match(ANTLRParser.COLON);
		ruleNode.addChild(parseRuleBlock(colon, ElementSyntax.PARSER));
		p.match(ANTLRParser.SEMI);

		while (p.la(1) == ANTLRParser.CATCH) {
			CommonToken catchTok = p.consume();
			CommonToken argTok = p.match(ANTLRParser.ARG_ACTION);
			CommonToken actTok = p.match(ANTLRParser.ACTION);
			GrammarAST cNode = new GrammarAST(catchTok);
			ActionAST argNode = new ActionAST(argTok);
			p.setSingleTokenBounds(argNode, argTok);
			ActionAST actNode = new ActionAST(actTok);
			p.setSingleTokenBounds(actNode, actTok);
			cNode.addChild(argNode);
			cNode.addChild(actNode);
			p.setBounds(cNode, catchTok);
			ruleNode.addChild(cNode);
		}
		if (p.la(1) == ANTLRParser.FINALLY) {
			CommonToken finTok = p.consume();
			CommonToken actTok = p.match(ANTLRParser.ACTION);
			GrammarAST fNode = new GrammarAST(finTok);
			ActionAST actNode = new ActionAST(actTok);
			p.setBounds(actNode, actTok);
			fNode.addChild(actNode);
			p.setBounds(fNode, finTok);
			ruleNode.addChild(fNode);
		}

		p.setBounds(ruleNode, start);
		GrammarAST options = (GrammarAST) ruleNode.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null) {
			Grammar.setNodeOptions(ruleNode, options);
		}
		return ruleNode;
	}

	GrammarAST parseRuleAction() {
		CommonToken atTok = p.match(ANTLRParser.AT);
		GrammarAST id = p.parseId();
		GrammarAST node = new GrammarAST(atTok);
		node.addChild(id);
		if ("inline".equals(id.getText())) {
			if (p.la(1) == ANTLRParser.ACTION) {
				CommonToken actTok = p.consume();
				ActionAST actNode = new ActionAST(actTok);
				p.setBounds(actNode, actTok);
				node.addChild(actNode);
			}
		}
		else {
			CommonToken actTok = p.match(ANTLRParser.ACTION);
			ActionAST actNode = new ActionAST(actTok);
			p.setBounds(actNode, actTok);
			node.addChild(actNode);
		}
		p.setBounds(node, atTok);
		return node;
	}

	private BlockAST parseRuleBlock(CommonToken colonTok, ElementSyntax syntax) {
		CommonToken start = p.lt(1);
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK, colonTok, "BLOCK");
		blk.addChild(syntax.parseRuleBlockAlt(this));
		while (p.la(1) == ANTLRParser.OR) {
			p.consume();
			blk.addChild(syntax.parseRuleBlockAlt(this));
		}
		p.setBounds(blk, start);
		return blk;
	}

	AltAST parseLabeledAlt() {
		CommonToken start = p.lt(1);
		AltAST alt = parseAlternative();
		if (p.la(1) == ANTLRParser.POUND) {
			p.consume();
			alt.altLabel = p.parseId();
			p.setBounds(alt, start);
		}
		return alt;
	}

	RuleAST parseLexerRule() {
		CommonToken start = p.lt(1);
		CommonToken fragTok = null;
		if (p.la(1) == ANTLRParser.FRAGMENT) {
			fragTok = p.consume();
		}
		CommonToken tokRef = p.match(ANTLRParser.TOKEN_REF);
		RuleAST ruleNode = new RuleAST(p.imaginaryToken(ANTLRParser.RULE, "RULE"));
		GrammarAST nameNode = new GrammarAST(tokRef);
		p.setBounds(nameNode, tokRef);
		ruleNode.addChild(nameNode);

		if (fragTok != null) {
			GrammarAST mods = new GrammarAST(p.imaginaryToken(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS"));
			GrammarAST fNode = new GrammarAST(fragTok);
			p.setSingleTokenBounds(fNode, fragTok);
			mods.addChild(fNode);
			ruleNode.addChild(mods);
		}

		if (p.la(1) == ANTLRParser.OPTIONS) {
			ruleNode.addChild(p.parseOptionsSpec());
		}

		CommonToken colon = p.match(ANTLRParser.COLON);
		ruleNode.addChild(parseRuleBlock(colon, ElementSyntax.LEXER));
		p.match(ANTLRParser.SEMI);

		p.setBounds(ruleNode, start);
		GrammarAST options = (GrammarAST) ruleNode.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null) {
			Grammar.setNodeOptions(ruleNode, options);
		}
		return ruleNode;
	}

	AltAST parseLexerAlt() {
		CommonToken start = p.lt(1);
		AltAST elems = parseLexerElements();
		if (p.la(1) == ANTLRParser.RARROW) {
			CommonToken rarrow = p.consume();
			AltAST altAct = new AltAST(p.imaginaryToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
			altAct.addChild(elems);
			GrammarAST firstCmd = parseLexerCommand();
			altAct.addChild(firstCmd);
			boolean multi = false;
			while (p.la(1) == ANTLRParser.COMMA) {
				multi = true;
				p.consume();
				altAct.addChild(parseLexerCommand());
			}
			if (!multi) {
				p.setBounds(firstCmd, rarrow);
			}
			p.setBounds(altAct, start);
			return altAct;
		}
		return elems;
	}

	private AltAST parseLexerElements() {
		CommonToken start = p.lt(1);
		AltAST alt = new AltAST(p.imaginaryToken(ANTLRParser.ALT, "ALT"));
		if (DirectG4ElementParser.isElementStart(p.la(1), ElementSyntax.LEXER)) {
			while (DirectG4ElementParser.isElementStart(p.la(1), ElementSyntax.LEXER)) {
				alt.addChild(elem.parseElement(ElementSyntax.LEXER));
			}
		}
		else {
			alt.addChild(new GrammarAST(p.imaginaryToken(ANTLRParser.EPSILON, "EPSILON")));
		}
		p.setBounds(alt, start);
		return alt;
	}

	private GrammarAST parseLexerCommand() {
		CommonToken start = p.lt(1);
		GrammarAST name = parseLexerCommandName();
		if (p.la(1) == ANTLRParser.LPAREN) {
			p.consume();
			GrammarAST expr;
			if (p.la(1) == ANTLRParser.INT) {
				CommonToken intTok = p.consume();
				expr = new GrammarAST(intTok);
				p.setBounds(expr, intTok);
			}
			else {
				expr = p.parseId();
			}
			p.match(ANTLRParser.RPAREN);
			GrammarAST call = new GrammarAST(p.imaginaryToken(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL"));
			call.addChild(name);
			call.addChild(expr);
			p.setBounds(call, start);
			return call;
		}
		return name;
	}

	private GrammarAST parseLexerCommandName() {
		if (p.la(1) == ANTLRParser.MODE) {
			CommonToken tok = p.consume();
			GrammarAST node = new GrammarAST(ANTLRParser.ID, tok);
			p.setBounds(node, tok);
			return node;
		}
		return p.parseId();
	}

	AltAST parseAlternative() {
		CommonToken start = p.lt(1);
		GrammarAST opts = null;
		if (p.la(1) == ANTLRParser.LT) {
			opts = elem.parseElementOptions();
		}
		AltAST alt = new AltAST(p.imaginaryToken(ANTLRParser.ALT, "ALT"));
		if (opts != null) {
			alt.addChild(opts);
		}
		if (DirectG4ElementParser.isElementStart(p.la(1), ElementSyntax.PARSER)) {
			while (DirectG4ElementParser.isElementStart(p.la(1), ElementSyntax.PARSER)) {
				alt.addChild(elem.parseElement(ElementSyntax.PARSER));
			}
		}
		else {
			alt.addChild(new GrammarAST(p.imaginaryToken(ANTLRParser.EPSILON, "EPSILON")));
		}
		p.setBounds(alt, start);
		Grammar.setNodeOptions(alt, opts);
		return alt;
	}
}
