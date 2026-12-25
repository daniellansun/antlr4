/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Exhaustive tests covering every valid AST shape and every malformed-AST
 * {@code null} fallback guard in {@link DirectATNBuilder}.
 */
public class TestCovIter1ToolCoreDirectATNBuilder {

	private static final class NullableChildAST extends GrammarAST {
		private final Tree[] children;

		NullableChildAST(int type, Tree... children) {
			super(new CommonToken(type, ANTLRParser.tokenNames[type]));
			this.children = children;
		}

		@Override
		public int getChildCount() {
			return children.length;
		}

		@Override
		public Tree getChild(int i) {
			return children[i];
		}
	}

	private static final class NullableChildBlockAST extends BlockAST {
		private final Tree[] children;

		NullableChildBlockAST(Tree... children) {
			super(ANTLRParser.BLOCK);
			this.children = children;
		}

		@Override
		public int getChildCount() {
			return children.length;
		}

		@Override
		public Tree getChild(int i) {
			return children[i];
		}
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static BlockAST blockWithSingleElem(GrammarAST elem) {
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		AltAST alt = new AltAST(ANTLRParser.ALT);
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}

	private static ParserATNFactory newParserFactory() throws Exception {
		Grammar g = new Grammar(
			"grammar DirectAtn;\n" +
			"r : ID | 'a' ;\n" +
			"ID : [a-z]+ ;\n");
		ParserATNFactory f = new ParserATNFactory(g);
		f.createATN();
		f.setCurrentRuleName("r");
		return f;
	}

	private static LexerATNFactory newLexerFactory() throws Exception {
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar DirectLexAtn;\n" +
			"channels { CH1 }\n" +
			"A : 'a'..'z' ;\n",
			new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { }
				@Override public void warning(ANTLRMessage msg) { }
			});
		LexerATNFactory f = new LexerATNFactory(lg);
		f.createATN();
		f.setCurrentRuleName("A");
		return f;
	}

	@Test
	public void testValidShapesIncludingDotAndRuleBlockOptions() throws Exception {
		ParserATNFactory pf = newParserFactory();

		// ruleBlock with leading OPTIONS + DOT(STRING_LITERAL, TOKEN_REF, RULE_REF) + subrule block with OPTIONS
		BlockAST rb = new BlockAST(ANTLRParser.BLOCK);
		rb.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST alt = new AltAST(ANTLRParser.ALT);
		alt.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));

		GrammarAST dotStr = node(ANTLRParser.DOT, ".");
		dotStr.addChild(node(ANTLRParser.ID, "G"));
		dotStr.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		alt.addChild(dotStr);

		GrammarAST dotTok = node(ANTLRParser.DOT, ".");
		dotTok.addChild(node(ANTLRParser.ID, "G"));
		dotTok.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		alt.addChild(dotTok);

		GrammarAST dotRule = node(ANTLRParser.DOT, ".");
		dotRule.addChild(node(ANTLRParser.ID, "G"));
		dotRule.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		alt.addChild(dotRule);

		BlockAST sub = new BlockAST(ANTLRParser.BLOCK);
		sub.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST subAlt = new AltAST(ANTLRParser.ALT);
		subAlt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
		sub.addChild(subAlt);
		alt.addChild(sub);

		rb.addChild(alt);
		ATNFactory.Handle h = DirectATNBuilder.buildRuleBlock(pf, rb);
		assertNotNull(h);
		assertNotNull(h.left);
		assertNotNull(h.right);

		// Lexer LEXER_ALT_ACTION where a command returns null handle (e.g. unrecognized command name)
		LexerATNFactory lf = newLexerFactory();
		BlockAST lexBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST laa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST inner = new AltAST(ANTLRParser.ALT);
		inner.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		laa.addChild(inner);
		laa.addChild(node(ANTLRParser.ID, "unknownCommandName"));
		laa.addChild(node(ANTLRParser.ID, "skip"));
		GrammarAST callInt = node(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL");
		callInt.addChild(node(ANTLRParser.ID, "channel"));
		callInt.addChild(node(ANTLRParser.INT, "2"));
		laa.addChild(callInt);
		GrammarAST callId = node(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL");
		callId.addChild(node(ANTLRParser.ID, "channel"));
		callId.addChild(node(ANTLRParser.ID, "CH1"));
		laa.addChild(callId);
		lexBlk.addChild(laa);

		ATNFactory.Handle lh = DirectATNBuilder.buildRuleBlock(lf, lexBlk);
		assertNotNull(lh);
	}

	@Test
	public void testAllMalformedAstFallbackNullGuards() throws Exception {
		ParserATNFactory pf = newParserFactory();

		// buildRuleBlock top-level guards
		assertNull(DirectATNBuilder.buildRuleBlock(pf, node(ANTLRParser.BLOCK, "BLOCK")));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, new BlockAST(ANTLRParser.ID)));

		// ruleBlock empty or options-only
		assertNull(DirectATNBuilder.buildRuleBlock(pf, new BlockAST(ANTLRParser.BLOCK)));
		BlockAST optsOnly = new BlockAST(ANTLRParser.BLOCK);
		optsOnly.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, optsOnly));

		// subrule block guards: non-BlockAST, wrong type, empty subrule block
		assertNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(node(ANTLRParser.BLOCK, "BLOCK"))));
		GrammarAST optBad = node(ANTLRParser.OPTIONAL, "?");
		optBad.addChild(new BlockAST(ANTLRParser.ID));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(optBad)));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(new BlockAST(ANTLRParser.BLOCK))));

		// alternative guards: null alt, wrong alt type, empty alt, options-only alt
		AltAST goodFirstAlt = new AltAST(ANTLRParser.ALT);
		goodFirstAlt.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, new NullableChildBlockAST(goodFirstAlt, null)));
		BlockAST badAltType = new BlockAST(ANTLRParser.BLOCK);
		badAltType.addChild(node(ANTLRParser.ID, "notAlt"));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, badAltType));
		BlockAST emptyAltBlk = new BlockAST(ANTLRParser.BLOCK);
		emptyAltBlk.addChild(new AltAST(ANTLRParser.ALT));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, emptyAltBlk));
		BlockAST optsOnlyAltBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST optsOnlyAlt = new AltAST(ANTLRParser.ALT);
		optsOnlyAlt.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		optsOnlyAltBlk.addChild(optsOnlyAlt);
		assertNull(DirectATNBuilder.buildRuleBlock(pf, optsOnlyAltBlk));

		// LEXER_ALT_ACTION guards: < 2 children, null command, bad LEXER_ACTION_CALL, ID with child, invalid cmd type
		BlockAST laaShortBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST laaShort = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		laaShort.addChild(new AltAST(ANTLRParser.ALT));
		laaShortBlk.addChild(laaShort);
		assertNull(DirectATNBuilder.buildRuleBlock(pf, laaShortBlk));

		AltAST validAlt = new AltAST(ANTLRParser.ALT);
		validAlt.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		assertNull(DirectATNBuilder.buildRuleBlock(pf,
			new NullableChildBlockAST(new NullableChildAST(ANTLRParser.LEXER_ALT_ACTION, validAlt, null))));

		GrammarAST[] badCmds = new GrammarAST[] {
			node(ANTLRParser.LEXER_ACTION_CALL, "call"), // 0 children
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, null, node(ANTLRParser.ID, "x")),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "x")),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "x"), null),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "x"), node(ANTLRParser.COLON, ":")),
			new NullableChildAST(ANTLRParser.ID, node(ANTLRParser.ID, "childOfId")),
			node(ANTLRParser.INT, "9")
		};
		for (GrammarAST badCmd : badCmds) {
			BlockAST b = new BlockAST(ANTLRParser.BLOCK);
			AltAST laa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
			AltAST inner = new AltAST(ANTLRParser.ALT);
			inner.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
			laa.addChild(inner);
			laa.addChild(badCmd);
			b.addChild(laa);
			assertNull(DirectATNBuilder.buildRuleBlock(pf, b));
		}

		// element guards: null elem, bad ASSIGN/PLUS_ASSIGN/ACTION/SEMPRED/NOT/OPTIONAL
		assertNull(DirectATNBuilder.buildRuleBlock(pf,
			new NullableChildBlockAST(new NullableChildAST(ANTLRParser.ALT, term(ANTLRParser.TOKEN_REF, "ID"), null))));

		GrammarAST[] badElems = new GrammarAST[] {
			node(ANTLRParser.ASSIGN, "="),
			node(ANTLRParser.PLUS_ASSIGN, "+="),
			node(ANTLRParser.ACTION, "{}"),
			node(ANTLRParser.SEMPRED, "{p}?"),
			node(ANTLRParser.NOT, "~"),
			node(ANTLRParser.OPTIONAL, "?"),
			node(ANTLRParser.SET, "SET"),
			new NullableChildAST(ANTLRParser.SET, (Tree) null),
			new NullableChildAST(ANTLRParser.SET, node(ANTLRParser.INT, "1")),
			node(ANTLRParser.RANGE, ".."),
			node(ANTLRParser.DOT, "."),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), null),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.STRING_LITERAL, "'a'")),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.TOKEN_REF, "ID")),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.INT, "1")),
			node(ANTLRParser.STRING_LITERAL, "'a'"),
			node(ANTLRParser.TOKEN_REF, "ID"),
			node(ANTLRParser.INT, "1")
		};
		for (GrammarAST badEl : badElems) {
			assertNull("Expected null fallback for " + badEl.toStringTree(),
				DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(badEl)));
		}

		// NOT with non-SET child
		GrammarAST notBad = node(ANTLRParser.NOT, "~");
		notBad.addChild(node(ANTLRParser.ID, "x"));
		assertNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(notBad)));

		// Verify real ActionAST / PredAST also succeed through DirectATNBuilder
		assertNotNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")))));
		PredAST realPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		pf.g.sempreds.put(realPred, 0);
		assertNotNull(DirectATNBuilder.buildRuleBlock(pf, blockWithSingleElem(realPred)));
	}
}
