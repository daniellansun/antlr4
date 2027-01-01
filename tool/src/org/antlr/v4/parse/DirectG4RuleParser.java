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
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;

/**
 * Clean-room rule, alternative, block, and element parser collaborator for
 * {@link DirectG4Parser}, mirroring {@code ANTLRParser.g}'s parser and lexer
 * rule AST rewrites 1-for-1.
 */
final class DirectG4RuleParser {
	private final DirectG4Parser p;

	DirectG4RuleParser(DirectG4Parser parser) {
		this.p = parser;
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
		ruleNode.addChild(parseRuleBlock(colon));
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

	private GrammarAST parseRuleAction() {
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

	private BlockAST parseRuleBlock(CommonToken colonTok) {
		CommonToken start = p.lt(1);
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK, colonTok, "BLOCK");
		blk.addChild(parseLabeledAlt());
		while (p.la(1) == ANTLRParser.OR) {
			p.consume();
			blk.addChild(parseLabeledAlt());
		}
		p.setBounds(blk, start);
		return blk;
	}

	private AltAST parseLabeledAlt() {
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
		ruleNode.addChild(parseLexerRuleBlock(colon));
		p.match(ANTLRParser.SEMI);

		p.setBounds(ruleNode, start);
		GrammarAST options = (GrammarAST) ruleNode.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null) {
			Grammar.setNodeOptions(ruleNode, options);
		}
		return ruleNode;
	}

	private BlockAST parseLexerRuleBlock(CommonToken colonTok) {
		CommonToken start = p.lt(1);
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK, colonTok, "BLOCK");
		blk.addChild(parseLexerAlt());
		while (p.la(1) == ANTLRParser.OR) {
			p.consume();
			blk.addChild(parseLexerAlt());
		}
		p.setBounds(blk, start);
		return blk;
	}

	private AltAST parseLexerAlt() {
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
		if (isLexerElementStart(p.la(1))) {
			while (isLexerElementStart(p.la(1))) {
				alt.addChild(parseLexerElement());
			}
		}
		else {
			alt.addChild(new GrammarAST(p.imaginaryToken(ANTLRParser.EPSILON, "EPSILON")));
		}
		p.setBounds(alt, start);
		return alt;
	}

	private static boolean isLexerElementStart(int t) {
		return t == ANTLRParser.TOKEN_REF
			|| t == ANTLRParser.STRING_LITERAL
			|| t == ANTLRParser.RULE_REF
			|| t == ANTLRParser.NOT
			|| t == ANTLRParser.DOT
			|| t == ANTLRParser.LEXER_CHAR_SET
			|| t == ANTLRParser.LPAREN
			|| t == ANTLRParser.ACTION
			|| t == ANTLRParser.SEMPRED;
	}

	private GrammarAST parseLexerElement() {
		CommonToken start = p.lt(1);
		int t1 = p.la(1);
		if (t1 == ANTLRParser.ACTION || t1 == ANTLRParser.SEMPRED) {
			return parseActionElement();
		}
		if (t1 == ANTLRParser.LPAREN) {
			BlockAST blk = parseLexerBlock();
			return applyEbnfToBlock(blk, start);
		}
		GrammarAST core;
		if ((t1 == ANTLRParser.RULE_REF || t1 == ANTLRParser.TOKEN_REF)
				&& (p.la(2) == ANTLRParser.ASSIGN || p.la(2) == ANTLRParser.PLUS_ASSIGN)) {
			GrammarAST id = p.parseId();
			CommonToken ass = p.consume();
			GrammarAST rhs = p.la(1) == ANTLRParser.LPAREN ? parseLexerBlock() : parseLexerAtom();
			core = new GrammarAST(ass);
			core.addChild(id);
			core.addChild(rhs);
			p.setBounds(core, start);
		}
		else {
			core = parseLexerAtom();
		}
		return applyEbnfToAtom(core, start);
	}

	private BlockAST parseLexerBlock() {
		p.enterDepth();
		try {
			CommonToken lp = p.match(ANTLRParser.LPAREN);
			BlockAST blk = new BlockAST(ANTLRParser.BLOCK, lp, "BLOCK");
			if (p.la(1) == ANTLRParser.OPTIONS) {
				blk.addChild(p.parseOptionsSpec());
				p.match(ANTLRParser.COLON);
			}
			blk.addChild(parseLexerAlt());
			while (p.la(1) == ANTLRParser.OR) {
				p.consume();
				blk.addChild(parseLexerAlt());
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

	private AltAST parseAlternative() {
		CommonToken start = p.lt(1);
		GrammarAST opts = null;
		if (p.la(1) == ANTLRParser.LT) {
			opts = parseElementOptions();
		}
		AltAST alt = new AltAST(p.imaginaryToken(ANTLRParser.ALT, "ALT"));
		if (opts != null) {
			alt.addChild(opts);
		}
		if (isElementStart(p.la(1))) {
			while (isElementStart(p.la(1))) {
				alt.addChild(parseElement());
			}
		}
		else {
			alt.addChild(new GrammarAST(p.imaginaryToken(ANTLRParser.EPSILON, "EPSILON")));
		}
		p.setBounds(alt, start);
		Grammar.setNodeOptions(alt, opts);
		return alt;
	}

	private static boolean isElementStart(int t) {
		return t == ANTLRParser.TOKEN_REF
			|| t == ANTLRParser.STRING_LITERAL
			|| t == ANTLRParser.RULE_REF
			|| t == ANTLRParser.NOT
			|| t == ANTLRParser.DOT
			|| t == ANTLRParser.LPAREN
			|| t == ANTLRParser.ACTION
			|| t == ANTLRParser.SEMPRED;
	}

	private GrammarAST parseElement() {
		CommonToken start = p.lt(1);
		int t1 = p.la(1);
		if (t1 == ANTLRParser.ACTION || t1 == ANTLRParser.SEMPRED) {
			return parseActionElement();
		}
		if (t1 == ANTLRParser.LPAREN) {
			BlockAST blk = parseBlock();
			return applyEbnfToBlock(blk, start);
		}
		GrammarAST core;
		if ((t1 == ANTLRParser.RULE_REF || t1 == ANTLRParser.TOKEN_REF)
				&& (p.la(2) == ANTLRParser.ASSIGN || p.la(2) == ANTLRParser.PLUS_ASSIGN)) {
			GrammarAST id = p.parseId();
			CommonToken ass = p.consume();
			GrammarAST rhs = p.la(1) == ANTLRParser.LPAREN ? parseBlock() : parseAtom();
			core = new GrammarAST(ass);
			core.addChild(id);
			core.addChild(rhs);
			p.setBounds(core, start);
		}
		else {
			core = parseAtom();
		}
		return applyEbnfToAtom(core, start);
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

	private GrammarAST parseLexerAtom() {
		int t1 = p.la(1);
		if (t1 == ANTLRParser.STRING_LITERAL && p.la(2) == ANTLRParser.RANGE) {
			return parseRange();
		}
		if (t1 == ANTLRParser.TOKEN_REF || t1 == ANTLRParser.STRING_LITERAL) {
			return parseTerminal();
		}
		if (t1 == ANTLRParser.RULE_REF) {
			CommonToken tok = p.consume();
			RuleRefAST node = new RuleRefAST(tok);
			p.setBounds(node, tok);
			return node;
		}
		if (t1 == ANTLRParser.NOT) {
			return parseNotSet();
		}
		if (t1 == ANTLRParser.DOT) {
			return parseWildcard();
		}
		if (t1 == ANTLRParser.LEXER_CHAR_SET) {
			CommonToken tok = p.consume();
			GrammarAST node = new GrammarAST(tok);
			p.setBounds(node, tok);
			return node;
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private GrammarAST parseAtom() {
		int t1 = p.la(1);
		if (t1 == ANTLRParser.STRING_LITERAL && p.la(2) == ANTLRParser.RANGE) {
			return parseRange();
		}
		if (t1 == ANTLRParser.TOKEN_REF || t1 == ANTLRParser.STRING_LITERAL) {
			return parseTerminal();
		}
		if (t1 == ANTLRParser.RULE_REF) {
			return parseRuleRef();
		}
		if (t1 == ANTLRParser.NOT) {
			return parseNotSet();
		}
		if (t1 == ANTLRParser.DOT) {
			return parseWildcard();
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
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

	private BlockAST parseBlock() {
		p.enterDepth();
		try {
			CommonToken lp = p.match(ANTLRParser.LPAREN);
			BlockAST blk = new BlockAST(ANTLRParser.BLOCK, lp, "BLOCK");
			if (p.la(1) == ANTLRParser.OPTIONS || p.la(1) == ANTLRParser.AT || p.la(1) == ANTLRParser.COLON) {
				if (p.la(1) == ANTLRParser.OPTIONS) {
					blk.addChild(p.parseOptionsSpec());
				}
				while (p.la(1) == ANTLRParser.AT) {
					blk.addChild(parseRuleAction());
				}
				p.match(ANTLRParser.COLON);
			}
			blk.addChild(parseAlternative());
			while (p.la(1) == ANTLRParser.OR) {
				p.consume();
				blk.addChild(parseAlternative());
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
			return parseBlock();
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

	private GrammarAST parseElementOptions() {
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
		int next = p.la(k + 1);
		if (next == ANTLRParser.LPAREN) {
			return scanBalanced(k + 1, ANTLRParser.LPAREN, ANTLRParser.RPAREN);
		}
		if (next == ANTLRParser.STRING_LITERAL && p.la(k + 2) == ANTLRParser.RANGE
				&& p.la(k + 3) == ANTLRParser.STRING_LITERAL) {
			return k + 4;
		}
		if (next == ANTLRParser.TOKEN_REF || next == ANTLRParser.STRING_LITERAL) {
			return p.la(k + 2) == ANTLRParser.LT ? scanBalanced(k + 2, ANTLRParser.LT, ANTLRParser.GT) : (k + 2);
		}
		return next == ANTLRParser.LEXER_CHAR_SET ? (k + 2) : -1;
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
