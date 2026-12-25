/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.*;

/**
 * Exhaustive branch and edge-case tests for {@link DirectBlockSetTransformer}
 * and {@link DirectAltLabelExtractor}.
 */
public class TestCovIter1ToolCoreDirectToolWalkers {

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

		@Override
		public void setChild(int i, Tree t) {
			children[i] = t;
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

	private static GrammarAST makeParserRule(String name, GrammarAST blk) {
		RuleAST r = new RuleAST(ANTLRParser.RULE);
		r.addChild(node(ANTLRParser.RULE_REF, name));
		r.addChild(blk);
		return r;
	}

	private static GrammarAST makeLexerRule(String name, GrammarAST blk) {
		RuleAST r = new RuleAST(ANTLRParser.RULE);
		r.addChild(node(ANTLRParser.TOKEN_REF, name));
		r.addChild(blk);
		return r;
	}

	private static GrammarAST blockOfAlts(GrammarAST... alts) {
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		for (GrammarAST a : alts) {
			blk.addChild(a);
		}
		return blk;
	}

	private static AltAST altOf(GrammarAST... elems) {
		AltAST a = new AltAST(ANTLRParser.ALT);
		for (GrammarAST e : elems) {
			a.addChild(e);
		}
		return a;
	}

	@Test
	public void testDirectBlockSetTransformerAllGuardsAndElementOptionForms() throws Exception {
		Tool tool = new Tool();
		GrammarRootAST parsed = tool.parseGrammarFromString("grammar Dbs; r : 'a' | 'b'; ID : 'x';");
		Grammar g = new Grammar(tool, parsed);

		// null root -> no-op
		DirectBlockSetTransformer.transform(g, null);

		// null child in container node
		GrammarAST withNullChild = new NullableChildAST(ANTLRParser.RULES, (Tree) null);
		DirectBlockSetTransformer.transform(g, withNullChild);
		assertNull(withNullChild.getChild(0));

		// RULE with null id, < 2 children, or non-RULE_REF/TOKEN_REF id
		GrammarAST ruleNullId = new NullableChildAST(ANTLRParser.RULE, null, new BlockAST(ANTLRParser.BLOCK));
		DirectBlockSetTransformer.transform(g, ruleNullId);
		assertEquals(ANTLRParser.BLOCK, ruleNullId.getChild(1).getType());
		GrammarAST ruleShort = new RuleAST(ANTLRParser.RULE);
		ruleShort.addChild(node(ANTLRParser.RULE_REF, "r"));
		DirectBlockSetTransformer.transform(g, ruleShort);
		assertEquals(1, ruleShort.getChildCount());
		GrammarAST ruleBadId = new RuleAST(ANTLRParser.RULE);
		ruleBadId.addChild(node(ANTLRParser.INT, "1"));
		ruleBadId.addChild(blockOfAlts(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		DirectBlockSetTransformer.transform(g, ruleBadId);
		assertEquals(2, ruleBadId.getChild(1).getChildCount());

		// EBNF suffix with != 1 child or non-BLOCK child
		GrammarAST optEmpty = node(ANTLRParser.OPTIONAL, "?");
		GrammarAST optNonBlk = node(ANTLRParser.OPTIONAL, "?");
		optNonBlk.addChild(node(ANTLRParser.ID, "notBlk"));
		GrammarAST optNotBlockInRule = makeParserRule("r", blockOfAlts(altOf(optEmpty, optNonBlk)));
		DirectBlockSetTransformer.transform(g, optNotBlockInRule);
		assertEquals(ANTLRParser.BLOCK, optNotBlockInRule.getChild(1).getType());

		// Block with null alt or non-ALT child or labeled alt or non-AltAST alt
		GrammarAST blkNullAlt = new NullableChildBlockAST(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), null);
		GrammarAST rNullAlt = makeParserRule("r", blkNullAlt);
		DirectBlockSetTransformer.transform(g, rNullAlt);
		assertEquals(2, rNullAlt.getChild(1).getChildCount());

		GrammarAST blkBadChild = blockOfAlts(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), node(ANTLRParser.ID, "notAlt"));
		GrammarAST rBadChild = makeParserRule("r", blkBadChild);
		DirectBlockSetTransformer.transform(g, rBadChild);
		assertEquals(2, rBadChild.getChild(1).getChildCount());

		GrammarAST plainAlt1 = node(ANTLRParser.ALT, "ALT");
		plainAlt1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST plainAlt2 = node(ANTLRParser.ALT, "ALT");
		plainAlt2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		GrammarAST rPlainAlts = makeParserRule("r", blockOfAlts(plainAlt1, plainAlt2));
		DirectBlockSetTransformer.transform(g, rPlainAlts);
		assertEquals(1, rPlainAlts.getChild(1).getChildCount());
		assertEquals(ANTLRParser.SET, rPlainAlts.getChild(1).getChild(0).getChild(0).getType());

		// Alt with null element, alt with 2 children where first is not valid ELEMENT_OPTIONS
		GrammarAST altNullElem = new NullableChildAST(ANTLRParser.ALT, (Tree) null);
		GrammarAST rNullElem = makeParserRule("r", blockOfAlts(altNullElem, altOf(term(ANTLRParser.STRING_LITERAL, "'a'"))));
		DirectBlockSetTransformer.transform(g, rNullElem);
		assertEquals(2, rNullElem.getChild(1).getChildCount());
		GrammarAST rNotOpts = makeParserRule("r", blockOfAlts(
			altOf(node(ANTLRParser.ID, "notOpts"), term(ANTLRParser.STRING_LITERAL, "'a'")),
			altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		DirectBlockSetTransformer.transform(g, rNotOpts);
		assertEquals(2, rNotOpts.getChild(1).getChildCount());

		// STRING_LITERAL with > 1 child or invalid single child
		TerminalAST strTwoKids = term(ANTLRParser.STRING_LITERAL, "'a'");
		strTwoKids.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		strTwoKids.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		TerminalAST strBadKid = term(ANTLRParser.STRING_LITERAL, "'a'");
		strBadKid.addChild(node(ANTLRParser.ID, "bad"));
		GrammarAST rStrTwo = makeParserRule("r", blockOfAlts(altOf(strTwoKids), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		DirectBlockSetTransformer.transform(g, rStrTwo);
		assertEquals(2, rStrTwo.getChild(1).getChildCount());
		GrammarAST rStrBad = makeParserRule("r", blockOfAlts(altOf(strBadKid), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		DirectBlockSetTransformer.transform(g, rStrBad);
		assertEquals(2, rStrBad.getChild(1).getChildCount());

		// TOKEN_REF with valid/invalid element options in parser rule and in lexer rule
		TerminalAST tokTwoKids = term(ANTLRParser.TOKEN_REF, "ID");
		tokTwoKids.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		tokTwoKids.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		TerminalAST tokBadKid = term(ANTLRParser.TOKEN_REF, "ID");
		tokBadKid.addChild(node(ANTLRParser.ID, "bad"));
		GrammarAST rTokTwo = makeParserRule("r", blockOfAlts(altOf(tokTwoKids), altOf(term(ANTLRParser.TOKEN_REF, "ID"))));
		DirectBlockSetTransformer.transform(g, rTokTwo);
		assertEquals(2, rTokTwo.getChild(1).getChildCount());
		GrammarAST rTokBad = makeParserRule("r", blockOfAlts(altOf(tokBadKid), altOf(term(ANTLRParser.TOKEN_REF, "ID"))));
		DirectBlockSetTransformer.transform(g, rTokBad);
		assertEquals(2, rTokBad.getChild(1).getChildCount());

		// RANGE in parser (rejected), RANGE in lexer with != 2 children, null child, non-STRING_LITERAL, child with children, multi-char literal
		GrammarAST rngParser = node(ANTLRParser.RANGE, "..");
		rngParser.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rngParser.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		GrammarAST rRngParser = makeParserRule("r", blockOfAlts(altOf(rngParser), altOf(term(ANTLRParser.STRING_LITERAL, "'x'"))));
		DirectBlockSetTransformer.transform(g, rRngParser);
		assertEquals(2, rRngParser.getChild(1).getChildCount());

		GrammarAST[] badLexerRanges = new GrammarAST[] {
			node(ANTLRParser.RANGE, ".."),
			new NullableChildAST(ANTLRParser.RANGE, null, term(ANTLRParser.STRING_LITERAL, "'z'")),
			new NullableChildAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), null),
			new NullableChildAST(ANTLRParser.RANGE, node(ANTLRParser.ID, "a"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new NullableChildAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), node(ANTLRParser.ID, "z")),
			new NullableChildAST(ANTLRParser.RANGE, new NullableChildAST(ANTLRParser.STRING_LITERAL, node(ANTLRParser.ID, "x")), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new NullableChildAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), new NullableChildAST(ANTLRParser.STRING_LITERAL, node(ANTLRParser.ID, "x"))),
			new NullableChildAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'ab'"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new NullableChildAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'yz'"))
		};
		for (GrammarAST br : badLexerRanges) {
			GrammarAST lr = makeLexerRule("L", blockOfAlts(altOf(br), altOf(term(ANTLRParser.STRING_LITERAL, "'c'"))));
			DirectBlockSetTransformer.transform(g, lr);
			assertEquals(2, lr.getChild(1).getChildCount());
		}

		// isValidElementOptions edge cases: null opt, ID with child, ASSIGN with != 2 kids, null k/v, non-ID k, k/v with child, invalid val type, non-ID/non-ASSIGN
		GrammarAST idWithChild = node(ANTLRParser.ID, "flag");
		idWithChild.addChild(node(ANTLRParser.ID, "nested"));
		GrammarAST vWithChild = node(ANTLRParser.ID, "val");
		vWithChild.addChild(node(ANTLRParser.ID, "nested"));

		GrammarAST[] badOptionNodes = new GrammarAST[] {
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, (Tree) null),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, idWithChild),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, node(ANTLRParser.ASSIGN, "=")),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v"))),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null)),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "v"))),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, idWithChild, node(ANTLRParser.ID, "v"))),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), vWithChild)),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), node(ANTLRParser.COLON, ":"))),
			new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, node(ANTLRParser.INT, "99"))
		};
		for (GrammarAST badEo : badOptionNodes) {
			TerminalAST s1 = term(ANTLRParser.STRING_LITERAL, "'a'");
			s1.addChild(badEo);
			GrammarAST pr = makeParserRule("r", blockOfAlts(altOf(s1), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
			DirectBlockSetTransformer.transform(g, pr);
			assertEquals(2, pr.getChild(1).getChildCount());
		}

		// Valid element options with ID flag + all 4 ASSIGN value types (ID, STRING_LITERAL, ACTION, INT)
		GrammarAST goodEo = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		goodEo.addChild(node(ANTLRParser.ID, "flag"));
		for (GrammarAST val : new GrammarAST[] {
				node(ANTLRParser.ID, "v"),
				term(ANTLRParser.STRING_LITERAL, "'s'"),
				new ActionAST(new CommonToken(ANTLRParser.ACTION, "{x}")),
				node(ANTLRParser.INT, "7") }) {
			GrammarAST asgn = node(ANTLRParser.ASSIGN, "=");
			asgn.addChild(node(ANTLRParser.ID, "k"));
			asgn.addChild(val);
			goodEo.addChild(asgn);
		}
		TerminalAST sGood = term(ANTLRParser.STRING_LITERAL, "'a'");
		sGood.addChild(goodEo);
		GrammarAST rGood = makeParserRule("r", blockOfAlts(altOf(sGood), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		DirectBlockSetTransformer.transform(g, rGood);
		assertEquals(1, rGood.getChild(1).getChildCount());
		assertEquals(ANTLRParser.SET, rGood.getChild(1).getChild(0).getChild(0).getType());
	}

	@Test
	public void testDirectAltLabelExtractorNullMissingBlockNonAltAndLegacyFallback() throws Exception {
		// null RuleAST and RuleAST without BLOCK
		assertTrue(DirectAltLabelExtractor.getUnlabeledAlternatives(null).isEmpty());
		assertTrue(DirectAltLabelExtractor.getLabeledAlternatives(null).isEmpty());

		RuleAST noBlock = new RuleAST(ANTLRParser.RULE);
		noBlock.addChild(node(ANTLRParser.RULE_REF, "empty"));
		assertTrue(DirectAltLabelExtractor.getUnlabeledAlternatives(noBlock).isEmpty());
		assertTrue(DirectAltLabelExtractor.getLabeledAlternatives(noBlock).isEmpty());

		// RuleAST whose BLOCK has a non-AltAST child alongside real AltASTs
		RuleAST mixed = new RuleAST(ANTLRParser.RULE);
		mixed.addChild(node(ANTLRParser.RULE_REF, "m"));
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		blk.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST unlabeled = new AltAST(ANTLRParser.ALT);
		AltAST labeled = new AltAST(ANTLRParser.ALT);
		labeled.altLabel = node(ANTLRParser.ID, "L1");
		blk.addChild(unlabeled);
		blk.addChild(labeled);
		mixed.addChild(blk);
		assertEquals(1, DirectAltLabelExtractor.getUnlabeledAlternatives(mixed).size());
		assertEquals(1, DirectAltLabelExtractor.getLabeledAlternatives(mixed).size());

		// collectStringLiterals(null, errMgr) -> empty set
		Tool tool = new Tool();
		assertTrue(DirectAltLabelExtractor.collectStringLiterals(null, tool.errMgr).isEmpty());

		// Trigger LegacyStringLiteralFallback by appending a trailing bogus node after RULES
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST ast = tool.parseGrammarFromString("grammar StrFall; r : 'hello' | 'world';");
		ast.addChild(node(ANTLRParser.INT, "999"));
		java.io.PrintStream origErr = System.err;
		try {
			System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
			Set<String> literals = DirectAltLabelExtractor.collectStringLiterals(ast, tool.errMgr);
			assertTrue(literals.contains("'hello'"));
			assertTrue(literals.contains("'world'"));
		}
		finally {
			System.setErr(origErr);
		}
	}
}
