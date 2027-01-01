/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Clean-room recursive-descent {@code .g4} parser mirroring
 * {@code ANTLRParser.g} on valid ANTLR 4 grammars without loading ANTLR 3's
 * {@code ANTLRParser}, {@code ANTLRLexer}, {@code Parser}, {@code Lexer}, or
 * {@code *_return} classes.
 *
 * <p>Strictly fail-closed: any syntax error, legacy ANTLR v3 construct,
 * malformed escape, or excessive nesting throws the stackless
 * {@link DirectG4TokenStream.Fallback#INSTANCE} signal, rewinds the input
 * stream to index {@code 0}, and returns {@code null} so {@link Tool#parse} and
 * {@link org.antlr.v4.analysis.LeftRecursiveRuleTransformer#parseArtificialRule}
 * fall back transparently to {@link ToolANTLRLexer} and {@link ToolANTLRParser}
 * for identical diagnostics and error recovery.</p>
 *
 * @since 4.13.2.25
 */
public final class DirectG4Parser {
	static final int MAX_DEPTH = 64;

	final DirectG4TokenStream tokens;
	final CharStream charStream;
	boolean hasParameterizedConstructs;
	int depth;

	DirectG4Parser(DirectG4TokenStream tokens) {
		this.tokens = tokens;
		this.charStream = tokens.getCharStream();
	}

	/**
	 * Attempts to lex and parse a complete ANTLR 4 grammar directly.
	 *
	 * @param tool owning tool whose {@code grammarOptions} are attached on success
	 * @param in character stream containing grammar source
	 * @return parsed {@link GrammarRootAST}, or {@code null} to fall back to
	 *         {@link ToolANTLRParser}
	 */
	public static GrammarRootAST tryParse(Tool tool, CharStream in) {
		if (in == null) {
			return null;
		}
		int savedPos = in.index();
		if (savedPos != 0) {
			return null;
		}
		try {
			DirectG4TokenStream stream = DirectG4Lexer.tokenize(in);
			DirectG4Parser parser = new DirectG4Parser(stream);
			GrammarRootAST root = parser.parseGrammarSpec();
			root.hasErrors = false;
			if (tool != null && tool.grammarOptions != null) {
				root.cmdLineOptions = tool.grammarOptions;
			}
			return root;
		}
		catch (DirectG4TokenStream.Fallback fb) {
			in.seek(savedPos);
			return null;
		}
	}

	/**
	 * Attempts to lex and parse a single rule (used by
	 * {@link org.antlr.v4.analysis.LeftRecursiveRuleTransformer#parseArtificialRule}).
	 *
	 * @param ruleText grammar text for one parser or lexer rule
	 * @return parsed {@link RuleAST}, or {@code null} to fall back to
	 *         {@link ToolANTLRParser}
	 */
	public static RuleAST tryParseRule(String ruleText) {
		if (ruleText == null) {
			return null;
		}
		try {
			ANTLRStringStream in = new ANTLRStringStream(ruleText);
			DirectG4TokenStream stream = DirectG4Lexer.tokenize(in);
			DirectG4Parser parser = new DirectG4Parser(stream);
			DirectG4RuleParser ruleParser = new DirectG4RuleParser(parser);
			RuleAST rule = ruleParser.parseRule();
			if (parser.la(1) != Token.EOF) {
				throw DirectG4TokenStream.Fallback.INSTANCE;
			}
			return rule;
		}
		catch (DirectG4TokenStream.Fallback fb) {
			return null;
		}
	}

	private GrammarRootAST parseGrammarSpec() {
		hasParameterizedConstructs = false;
		CommonToken start = lt(1);

		GrammarRootAST root = parseGrammarType();
		GrammarAST name = parseId();
		match(ANTLRParser.SEMI);

		root.addChild(name);

		while (isPrequelStart(la(1))) {
			GrammarAST prequel = parsePrequelConstruct();
			if (prequel != null) {
				root.addChild(prequel);
			}
		}

		DirectG4RuleParser ruleParser = new DirectG4RuleParser(this);
		GrammarAST rulesNode = parseRules(ruleParser);
		root.addChild(rulesNode);

		while (la(1) == ANTLRParser.MODE) {
			root.addChild(parseModeSpec(ruleParser));
		}

		if (la(1) != Token.EOF) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		CommonToken eofTok = lt(1);
		root.setTokenStartIndex(start != null ? start.getTokenIndex() : 0);
		root.setTokenStopIndex(eofTok != null ? eofTok.getTokenIndex() : 0);

		GrammarAST options = (GrammarAST) root.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null) {
			Grammar.setNodeOptions(root, options);
		}
		root.parameterizedState = hasParameterizedConstructs
			? GrammarRootAST.PARAM_PRESENT
			: GrammarRootAST.PARAM_ABSENT;
		return root;
	}

	private GrammarRootAST parseGrammarType() {
		CommonToken start = lt(1);
		int t1 = la(1);
		GrammarRootAST root;
		if (t1 == ANTLRParser.LEXER) {
			consume();
			CommonToken gTok = match(ANTLRParser.GRAMMAR);
			root = new GrammarRootAST(ANTLRParser.GRAMMAR, gTok, "LEXER_GRAMMAR", tokens);
			root.grammarType = ANTLRParser.LEXER;
		}
		else if (t1 == ANTLRParser.PARSER) {
			consume();
			CommonToken gTok = match(ANTLRParser.GRAMMAR);
			root = new GrammarRootAST(ANTLRParser.GRAMMAR, gTok, "PARSER_GRAMMAR", tokens);
			root.grammarType = ANTLRParser.PARSER;
		}
		else if (t1 == ANTLRParser.GRAMMAR) {
			CommonToken gTok = consume();
			root = new GrammarRootAST(ANTLRParser.GRAMMAR, gTok, "COMBINED_GRAMMAR", tokens);
			root.grammarType = ANTLRParser.COMBINED;
		}
		else {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		setBounds(root, start);
		return root;
	}

	private static boolean isPrequelStart(int t) {
		return t == ANTLRParser.OPTIONS
			|| t == ANTLRParser.IMPORT
			|| t == ANTLRParser.TOKENS_SPEC
			|| t == ANTLRParser.CHANNELS
			|| t == ANTLRParser.AT;
	}

	private GrammarAST parsePrequelConstruct() {
		switch (la(1)) {
			case ANTLRParser.OPTIONS:
				return parseOptionsSpec();
			case ANTLRParser.IMPORT:
				return parseDelegateGrammars();
			case ANTLRParser.TOKENS_SPEC:
				return parseTokensSpec();
			case ANTLRParser.CHANNELS:
				return parseChannelsSpec();
			case ANTLRParser.AT:
				return parseAction();
			default:
				throw DirectG4TokenStream.Fallback.INSTANCE;
		}
	}

	GrammarAST parseOptionsSpec() {
		CommonToken optTok = match(ANTLRParser.OPTIONS);
		GrammarAST node = new GrammarAST(ANTLRParser.OPTIONS, optTok, "OPTIONS");
		while (la(1) != ANTLRParser.RBRACE) {
			if (la(1) == Token.EOF) {
				throw DirectG4TokenStream.Fallback.INSTANCE;
			}
			node.addChild(parseOption());
			match(ANTLRParser.SEMI);
		}
		consume(); // RBRACE
		setBounds(node, optTok);
		return node;
	}

	GrammarAST parseOption() {
		CommonToken start = lt(1);
		GrammarAST id = parseId();
		CommonToken assign = match(ANTLRParser.ASSIGN);
		GrammarAST val = parseOptionValue();
		GrammarAST node = new GrammarAST(assign);
		node.addChild(id);
		node.addChild(val);
		setBounds(node, start);
		return node;
	}

	GrammarAST parseOptionValue() {
		int t = la(1);
		if (t == ANTLRParser.RULE_REF || t == ANTLRParser.TOKEN_REF) {
			return parseQid();
		}
		if (t == ANTLRParser.STRING_LITERAL || t == ANTLRParser.INT) {
			CommonToken tok = consume();
			GrammarAST node = new GrammarAST(tok);
			setBounds(node, tok);
			return node;
		}
		if (t == ANTLRParser.ACTION) {
			CommonToken tok = consume();
			ActionAST node = new ActionAST(tok);
			setBounds(node, tok);
			return node;
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private GrammarAST parseDelegateGrammars() {
		CommonToken impTok = match(ANTLRParser.IMPORT);
		GrammarAST node = new GrammarAST(impTok);
		node.addChild(parseDelegateGrammar());
		while (la(1) == ANTLRParser.COMMA) {
			consume();
			node.addChild(parseDelegateGrammar());
		}
		match(ANTLRParser.SEMI);
		setBounds(node, impTok);
		return node;
	}

	private GrammarAST parseDelegateGrammar() {
		CommonToken start = lt(1);
		GrammarAST first = parseId();
		if (la(1) == ANTLRParser.ASSIGN) {
			CommonToken assign = consume();
			GrammarAST second = parseId();
			GrammarAST node = new GrammarAST(assign);
			node.addChild(first);
			node.addChild(second);
			setBounds(node, start);
			return node;
		}
		return first;
	}

	private GrammarAST parseTokensSpec() {
		CommonToken tokSpec = match(ANTLRParser.TOKENS_SPEC);
		if (la(1) == ANTLRParser.RBRACE) {
			consume();
			return null;
		}
		List<GrammarAST> ids = new ArrayList<GrammarAST>(8);
		ids.add(parseId());
		if (la(1) == ANTLRParser.ASSIGN || la(1) == ANTLRParser.SEMI) {
			throw DirectG4TokenStream.Fallback.INSTANCE; // legacy v3 tokens syntax
		}
		while (la(1) == ANTLRParser.COMMA) {
			consume();
			if (la(1) == ANTLRParser.RBRACE) {
				break;
			}
			ids.add(parseId());
		}
		match(ANTLRParser.RBRACE);
		GrammarAST node = new GrammarAST(tokSpec);
		for (int i = 0, n = ids.size(); i < n; i++) {
			node.addChild(ids.get(i));
		}
		setBounds(node, tokSpec);
		return node;
	}

	private GrammarAST parseChannelsSpec() {
		CommonToken chTok = match(ANTLRParser.CHANNELS);
		GrammarAST node = new GrammarAST(chTok);
		if (la(1) != ANTLRParser.RBRACE) {
			node.addChild(parseId());
			while (la(1) == ANTLRParser.COMMA) {
				consume();
				if (la(1) == ANTLRParser.RBRACE) {
					break;
				}
				node.addChild(parseId());
			}
		}
		match(ANTLRParser.RBRACE);
		setBounds(node, chTok);
		return node;
	}

	private GrammarAST parseAction() {
		CommonToken atTok = match(ANTLRParser.AT);
		GrammarAST node = new GrammarAST(atTok);
		if (la(2) == ANTLRParser.COLONCOLON) {
			node.addChild(parseActionScopeName());
			consume(); // COLONCOLON
		}
		node.addChild(parseId());
		CommonToken actTok = match(ANTLRParser.ACTION);
		ActionAST actNode = new ActionAST(actTok);
		setBounds(actNode, actTok);
		node.addChild(actNode);
		setBounds(node, atTok);
		return node;
	}

	private GrammarAST parseActionScopeName() {
		int t = la(1);
		if (t == ANTLRParser.LEXER || t == ANTLRParser.PARSER) {
			CommonToken tok = consume();
			GrammarAST node = new GrammarAST(ANTLRParser.ID, tok);
			setBounds(node, tok);
			return node;
		}
		return parseId();
	}

	private GrammarAST parseRules(DirectG4RuleParser ruleParser) {
		CommonToken start = lt(1);
		GrammarAST rulesNode = new GrammarAST(imaginaryToken(ANTLRParser.RULES, "RULES"));
		while (isRuleStart(la(1))) {
			rulesNode.addChild(ruleParser.parseRule());
		}
		setBounds(rulesNode, start);
		return rulesNode;
	}

	private GrammarAST parseModeSpec(DirectG4RuleParser ruleParser) {
		CommonToken modeTok = match(ANTLRParser.MODE);
		GrammarAST node = new GrammarAST(modeTok);
		node.addChild(parseId());
		match(ANTLRParser.SEMI);
		while (la(1) == ANTLRParser.FRAGMENT || la(1) == ANTLRParser.TOKEN_REF) {
			node.addChild(ruleParser.parseLexerRule());
		}
		setBounds(node, modeTok);
		return node;
	}

	static boolean isRuleStart(int t) {
		return t == ANTLRParser.RULE_REF || t == ANTLRParser.FRAGMENT || t == ANTLRParser.TOKEN_REF;
	}

	GrammarAST parseId() {
		int t = la(1);
		if (t != ANTLRParser.RULE_REF && t != ANTLRParser.TOKEN_REF) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		CommonToken tok = consume();
		GrammarAST node = new GrammarAST(ANTLRParser.ID, tok);
		setBounds(node, tok);
		return node;
	}

	GrammarAST parseQid() {
		CommonToken start = lt(1);
		parseId();
		while (la(1) == ANTLRParser.DOT) {
			consume();
			parseId();
		}
		CommonToken stop = tokens.lastConsumedToken();
		String text = tokens.toString(start, stop);
		GrammarAST node = new GrammarAST(ANTLRParser.ID, start, text);
		setBounds(node, start);
		return node;
	}

	int la(int k) {
		return tokens.peekType(k);
	}

	CommonToken lt(int k) {
		return tokens.peekToken(k);
	}

	CommonToken consume() {
		return tokens.consumeDefault();
	}

	CommonToken match(int expectedType) {
		if (la(1) != expectedType) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		return consume();
	}

	CommonToken imaginaryToken(int type, String text) {
		CommonToken tok = new CommonToken(type, text);
		tok.setInputStream(charStream);
		return tok;
	}

	void setBounds(GrammarAST node, Token startTok) {
		if (node == null) {
			return;
		}
		int startIdx = startTok != null ? startTok.getTokenIndex() : 0;
		CommonToken stopTok = tokens.lastConsumedToken();
		int stopIdx = stopTok != null ? stopTok.getTokenIndex() : 0;
		node.setTokenStartIndex(startIdx);
		node.setTokenStopIndex(stopIdx);
	}

	void setSingleTokenBounds(GrammarAST node, Token tok) {
		if (node == null) {
			return;
		}
		int idx = tok != null ? tok.getTokenIndex() : 0;
		node.setTokenStartIndex(idx);
		node.setTokenStopIndex(idx);
	}

	void enterDepth() {
		if (++depth > MAX_DEPTH) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
	}

	void leaveDepth() {
		depth--;
	}
}
