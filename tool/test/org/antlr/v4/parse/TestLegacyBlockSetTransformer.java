/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.*;
import static org.junit.Assert.*;

/**
 * Consolidated coverage for ANTLR 3 generated {@link BlockSetTransformer}:
 * parity with {@link GrammarTransformPipeline#reduceBlocksToSets}, nil-parent
 * backtracking rewrites, predicate failures, LA(2)/LA(3) recovery, and
 * prefix-cut backtracking matrices.
 */
public class TestLegacyBlockSetTransformer {

	@Test
	public void testParityWithDirectPipelineAndRichGrammars() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);
		String[] grammars = {
			"grammar BstParser;\n" +
			"r1 : <assoc=right> 'a' | <assoc=left> 'b' ;\n" +
			"r2 : (<assoc=right> 'a' | <assoc=left> 'b') ;\n" +
			"r3 : (options { k = 1; } : 'a' | 'b') ;\n" +
			"r4 : ('a'<k=v, flag, s='q', a={1}, n=2> | ID<k=v>) ;\n" +
			"r5 : ('a' | 'b')? ('c' | 'd')* ('e' | 'f')+ ;\n" +
			"r6 : ('a' | 'b')?? ('c' | 'd')*? ('e' | 'f')+? ;\n" +
			"r7 : (r8 | 'a') ('a' 'b' | 'c') ({ } | 'd') ('a' | ) ;\n" +
			"r8 : ID #l1 | NUM #l2 ;\n" +
			"r9 : ('a' | 'b' | ('c' | 'd')) ;\n" +
			"ID : [a-z] ;\nNUM : [0-9] ;\n",
			"lexer grammar BstLexer;\n" +
			"L1 : ('a' | 'b' | '0'..'9' | [x-z]) ;\n" +
			"L2 : ('ab' | 'cd') ;\n" +
			"L3 : ('a'..'c' | 'd'..'f')+ ;\n" +
			"L4 : (<assoc=right> 'a' | <assoc=left> 'b') ;\n" +
			"L5 : ('a'<k=v> | 'b') ;\n" +
			"L6 : (L1 | 'z') ;\n" +
			"L7 : ~[0-9] ;\n"
		};
		for (String text : grammars) {
			GrammarRootAST root1 = tool.parseGrammarFromString(text);
			GrammarRootAST root2 = tool.parseGrammarFromString(text);
			Grammar g = root1.grammarType == ANTLRParser.LEXER
				? new LexerGrammar(tool, root1)
				: new Grammar(tool, root1);
			QuietBlockSetTransformer legacy = new QuietBlockSetTransformer(streamOf(root1), g, null);
			assertNotNull(legacy.downup(root1));
			assertNotNull(legacy.getTokenNames());
			assertEquals("org/antlr/v4/parse/BlockSetTransformer.g", legacy.getGrammarFileName().replace('\\', '/'));
			new GrammarTransformPipeline(g, tool).reduceBlocksToSets(root2);
			assertEquals(root1.toStringTree(), root2.toStringTree());
		}

		// Direct elementOptions & elementOption non-rewriting calls
		Grammar g = new Grammar("grammar Small; r : 'a' | 'b'; ID : 'x' ;", SILENT);
		QuietBlockSetTransformer bstEo = new QuietBlockSetTransformer(streamOf(elemOptsAll()), g, "r");
		BlockSetTransformer.elementOptions_return eoRet = bstEo.elementOptions();
		assertNotNull(eoRet);
		assertTrue(bstEo.errors.isEmpty());
		assertNull(eoRet.getTree());

		QuietBlockSetTransformer bstOpt = new QuietBlockSetTransformer(streamOf(node(ANTLRParser.ID, "flag")), g, "r");
		BlockSetTransformer.elementOption_return optRet = bstOpt.elementOption();
		assertNotNull(optRet);
		assertTrue(bstOpt.errors.isEmpty());
		assertNull(optRet.getTree());
	}

	@Test
	public void testNilParentBacktrackingAndBt0AcrossAllRules() throws Exception {
		Grammar g = new Grammar("grammar BstNil; r : 'a' | 'b' ; ID : 'x' ;", SILENT);
		LexerGrammar lg = new LexerGrammar("lexer grammar BstNilLex; L : 'a' | 'b' ;", SILENT);

		// 1. topdown RULE (TOKEN_REF & RULE_REF) with nil parent at bt=1 and bt=0
		RuleAST lexRule = new RuleAST(ANTLRParser.RULE);
		lexRule.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		lexRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		QuietBlockSetTransformer t1 = new QuietBlockSetTransformer(streamOf(nilWrap(lexRule.dupTree())), lg, "L");
		t1.setBacktrackingLevel(1);
		assertTrue(t1.topdown().getTree().isNil());
		new QuietBlockSetTransformer(streamOf(lexRule), lg, "L").topdown();

		RuleAST parRule = new RuleAST(ANTLRParser.RULE);
		parRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		parRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		QuietBlockSetTransformer t2 = new QuietBlockSetTransformer(streamOf(nilWrap(parRule.dupTree())), g, "r");
		t2.setBacktrackingLevel(1);
		assertTrue(t2.topdown().getTree().isNil());
		new QuietBlockSetTransformer(streamOf(parRule), g, "r").topdown();

		// 2. ebnfSuffix (OPTIONAL, CLOSURE, POSITIVE_CLOSURE) at bt=1 (nil-parent) & bt=0
		for (int suf : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			QuietBlockSetTransformer ts1 = new QuietBlockSetTransformer(streamOf(nilWrap(tok(suf))), g, "r");
			ts1.setBacktrackingLevel(1);
			assertNotNull(ts1.ebnfSuffix().getTree());
			assertFalse(ts1.failed());
			QuietBlockSetTransformer ts0 = new QuietBlockSetTransformer(streamOf(tok(suf)), g, "r");
			assertNotNull(ts0.ebnfSuffix());
			assertTrue(ts0.errors.isEmpty());
		}

		// 3. elementOption (all 5 forms) & elementOptions at bt=1 (nil-parent) & bt=0
		GrammarAST eoAll = elemOptsAll();
		GrammarAST[] opts = {
			node(ANTLRParser.ID, "flag"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k1"), node(ANTLRParser.ID, "v1")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k2"), term(ANTLRParser.STRING_LITERAL, "'s'")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k3"), act("{1}")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k4"), node(ANTLRParser.INT, "9"))
		};
		for (GrammarAST opt : opts) {
			QuietBlockSetTransformer to1 = new QuietBlockSetTransformer(streamOf(nilWrap(opt.dupTree())), g, "r");
			to1.setBacktrackingLevel(1);
			assertTrue(to1.elementOption().getTree().isNil());
			new QuietBlockSetTransformer(streamOf(opt), g, "r").elementOption();
		}
		QuietBlockSetTransformer tEos = new QuietBlockSetTransformer(streamOf(nilWrap(eoAll.dupTree())), g, "r");
		tEos.setBacktrackingLevel(1);
		assertTrue(tEos.elementOptions().getTree().isNil());
		new QuietBlockSetTransformer(streamOf(eoAll.dupTree()), g, "r").elementOptions();

		// 4. setElement (STRING_LITERAL plain/opt, TOKEN_REF plain/opt, RANGE) at bt=1 & bt=0
		TerminalAST strOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		strOpt.addChild(eoAll.dupTree());
		TerminalAST tokOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokOpt.addChild(eoAll.dupTree());
		GrammarAST rng = tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"));
		for (GrammarAST se : new GrammarAST[] { strOpt, rng }) {
			QuietBlockSetTransformer tr1 = new QuietBlockSetTransformer(streamOf(nilWrap(se.dupTree())), lg, "L");
			tr1.setBacktrackingLevel(1);
			assertNotNull(tr1.setElement(true));
			assertFalse(tr1.failed());
			assertNotNull(new QuietBlockSetTransformer(streamOf(se.dupTree()), lg, "L").setElement(true));
		}
		QuietBlockSetTransformer tPlainStr = new QuietBlockSetTransformer(nodesOf(nilWrap(term(ANTLRParser.STRING_LITERAL, "'a'")), up()), lg, "L");
		tPlainStr.setBacktrackingLevel(1);
		assertNotNull(tPlainStr.setElement(true));
		assertFalse(tPlainStr.failed());
		new QuietBlockSetTransformer(nodesOf(term(ANTLRParser.STRING_LITERAL, "'a'"), up()), lg, "L").setElement(true);

		QuietBlockSetTransformer tPlainTok = new QuietBlockSetTransformer(nodesOf(nilWrap(term(ANTLRParser.TOKEN_REF, "ID")), up()), g, "r");
		tPlainTok.setBacktrackingLevel(1);
		assertNotNull(tPlainTok.setElement(false));
		assertFalse(tPlainTok.failed());
		new QuietBlockSetTransformer(nodesOf(term(ANTLRParser.TOKEN_REF, "ID"), up()), g, "r").setElement(false);

		QuietBlockSetTransformer tTokOpt = new QuietBlockSetTransformer(streamOf(nilWrap(tokOpt.dupTree())), g, "r");
		tTokOpt.setBacktrackingLevel(1);
		assertNotNull(tTokOpt.setElement(false));
		assertFalse(tTokOpt.failed());
		new QuietBlockSetTransformer(streamOf(tokOpt), g, "r").setElement(false);

		// 5. blockSet, ebnfBlockSet, setAlt (inRule & notInRule) at bt=1 & bt=0
		BlockAST setBlk = block(alt(eoAll.dupTree(), term(ANTLRParser.STRING_LITERAL, "'a'")),
			alt(eoAll.dupTree(), term(ANTLRParser.STRING_LITERAL, "'b'")));
		QuietBlockSetTransformer tBlk1 = new QuietBlockSetTransformer(streamOf(nilWrap(setBlk.dupTree())), g, "r");
		tBlk1.setBacktrackingLevel(1);
		assertNotNull(tBlk1.blockSet());
		assertFalse(tBlk1.failed());
		QuietBlockSetTransformer tTopBlk1 = new QuietBlockSetTransformer(streamOf(nilWrap(setBlk.dupTree())), g, "r");
		tTopBlk1.setBacktrackingLevel(1);
		assertNotNull(tTopBlk1.topdown());
		assertFalse(tTopBlk1.failed());
		new QuietBlockSetTransformer(streamOf(setBlk.dupTree()), g, "r").topdown();
		new QuietBlockSetTransformer(streamOf(setBlk), g, "r").blockSet();

		GrammarAST optBlk = tree(ANTLRParser.OPTIONAL, "?", block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")),
			alt(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		QuietBlockSetTransformer tEbnf1 = new QuietBlockSetTransformer(streamOf(nilWrap(optBlk.dupTree())), g, "r");
		tEbnf1.setBacktrackingLevel(1);
		assertNotNull(tEbnf1.ebnfBlockSet());
		QuietBlockSetTransformer tTopEbnf1 = new QuietBlockSetTransformer(streamOf(nilWrap(optBlk.dupTree())), g, "r");
		tTopEbnf1.setBacktrackingLevel(1);
		assertNotNull(tTopEbnf1.topdown());
		new QuietBlockSetTransformer(streamOf(optBlk.dupTree()), g, "r").topdown();
		new QuietBlockSetTransformer(streamOf(optBlk), g, "r").ebnfBlockSet();

		RuleAST saRule = new RuleAST(ANTLRParser.RULE);
		saRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST saBlk = block();
		AltAST altWithSet = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
		saBlk.addChild(altWithSet);
		saRule.addChild(saBlk);
		QuietBlockSetTransformer tSa1 = new QuietBlockSetTransformer(streamOf(altWithSet), g, "r");
		tSa1.setBacktrackingLevel(1);
		assertNotNull(tSa1.setAlt().getTree());
		assertFalse(tSa1.failed());
		QuietBlockSetTransformer tTopSa1 = new QuietBlockSetTransformer(streamOf(altWithSet), g, "r");
		tTopSa1.setBacktrackingLevel(1);
		assertNotNull(tTopSa1.topdown().getTree());
		assertFalse(tTopSa1.failed());
		new QuietBlockSetTransformer(streamOf(altWithSet), g, "r").topdown();
		new QuietBlockSetTransformer(streamOf(altWithSet), g, "r").setAlt();

		// Valid RULE -> BLOCK (isInRule == true)
		RuleAST inRule = new RuleAST(ANTLRParser.RULE);
		inRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST inRuleBlk = block(alt(eoAll.dupTree(), term(ANTLRParser.STRING_LITERAL, "'a'")),
			alt(eoAll.dupTree(), term(ANTLRParser.STRING_LITERAL, "'b'")));
		inRule.addChild(inRuleBlk);
		QuietBlockSetTransformer tInRule0 = new QuietBlockSetTransformer(streamOf(inRuleBlk), g, "r");
		assertNotNull(tInRule0.blockSet());
		assertTrue(tInRule0.errors.isEmpty());
	}

	@Test
	public void testPredicateFailuresRecoveryAndPrefixCutMatrix() throws Exception {
		Grammar g = new Grammar("grammar BstScr; r : 'a' | 'b' ; ID : 'x' ;", SILENT);
		LexerGrammar lg = new LexerGrammar("lexer grammar BstScrLex; L : 'a' | 'b' ;", SILENT);

		// 1. setElement predicate failures (multi-char literal, TOKEN_REF in lexer, multi-char range) at bt=0 & bt=1
		Object[][] predFails = {
			{ term(ANTLRParser.STRING_LITERAL, "'ab'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.STRING_LITERAL, "'ab'"), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'ab'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'yz'"), up() }
		};
		for (Object[] stream : predFails) {
			QuietBlockSetTransformer b0 = new QuietBlockSetTransformer(nodesOf(stream), lg, "L");
			b0.setElement(true);
			assertFalse(b0.errors.isEmpty());
			QuietBlockSetTransformer b1 = new QuietBlockSetTransformer(nodesOf(stream), lg, "L");
			b1.setBacktrackingLevel(1);
			b1.setElement(true);
			assertTrue(b1.failed());
		}

		// 2. Labeled alts, empty rule, LA(2)/LA(3) NVAE, EarlyExitException, orphan setAlt at bt=0 & bt=1
		for (int which = 0; which < 2; which++) {
			RuleAST r = new RuleAST(ANTLRParser.RULE);
			r.addChild(node(ANTLRParser.RULE_REF, "r"));
			AltAST a1 = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
			AltAST a2 = alt(term(ANTLRParser.STRING_LITERAL, "'b'"));
			if (which == 0) a1.altLabel = node(ANTLRParser.ID, "l1");
			else a2.altLabel = node(ANTLRParser.ID, "l2");
			BlockAST b = block(a1, a2);
			r.addChild(b);
			for (int bt = 0; bt <= 1; bt++) {
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(streamOf(b), g, "r");
				w.setBacktrackingLevel(bt);
				w.blockSet();
				assertTrue(bt == 0 ? !w.errors.isEmpty() : w.failed());
			}
		}

		AltAST orphanAlt = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
		block(orphanAlt);
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wEmptyRule = new QuietBlockSetTransformer(
				nodesOf(tok(ANTLRParser.RULE), down(), node(ANTLRParser.TOKEN_REF, "L"), up()), lg, "L");
			wEmptyRule.setBacktrackingLevel(bt);
			wEmptyRule.topdown();
			assertTrue(bt == 0 ? !wEmptyRule.errors.isEmpty() : wEmptyRule.failed());

			QuietBlockSetTransformer wBadRule = new QuietBlockSetTransformer(
				nodesOf(tok(ANTLRParser.RULE), down(), tok(ANTLRParser.INT), up()), g, "r");
			wBadRule.setBacktrackingLevel(bt);
			wBadRule.topdown();
			assertTrue(bt == 0 ? !wBadRule.errors.isEmpty() : wBadRule.failed());

			QuietBlockSetTransformer wStr = new QuietBlockSetTransformer(nodesOf(term(ANTLRParser.STRING_LITERAL, "'a'"), tok(ANTLRParser.INT)), g, "r");
			wStr.setBacktrackingLevel(bt);
			wStr.setElement(false);
			assertTrue(bt == 0 ? !wStr.errors.isEmpty() : wStr.failed());

			QuietBlockSetTransformer wTok = new QuietBlockSetTransformer(nodesOf(term(ANTLRParser.TOKEN_REF, "ID"), tok(ANTLRParser.INT)), g, "r");
			wTok.setBacktrackingLevel(bt);
			wTok.setElement(false);
			assertTrue(bt == 0 ? !wTok.errors.isEmpty() : wTok.failed());

			QuietBlockSetTransformer wEo1 = new QuietBlockSetTransformer(nodesOf(tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)), g, "r");
			wEo1.setBacktrackingLevel(bt);
			wEo1.elementOption();
			assertTrue(bt == 0 ? !wEo1.errors.isEmpty() : wEo1.failed());

			QuietBlockSetTransformer wEo2 = new QuietBlockSetTransformer(nodesOf(tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()), g, "r");
			wEo2.setBacktrackingLevel(bt);
			wEo2.elementOption();
			assertTrue(bt == 0 ? !wEo2.errors.isEmpty() : wEo2.failed());

			QuietBlockSetTransformer wLoop9 = new QuietBlockSetTransformer(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(), tok(ANTLRParser.INT), up()), g, "r");
			wLoop9.setBacktrackingLevel(bt);
			wLoop9.blockSet();
			assertTrue(bt == 0 ? !wLoop9.errors.isEmpty() : wLoop9.failed());

			QuietBlockSetTransformer wOrphan = new QuietBlockSetTransformer(streamOf(orphanAlt), g, "r");
			wOrphan.setBacktrackingLevel(bt);
			assertNotNull(wOrphan.setAlt());
		}

		// Malformed trees across all 8 rules at bt=0 and bt=1
		GrammarAST badColon = node(ANTLRParser.COLON, ":");
		GrammarAST badStrChild = term(ANTLRParser.STRING_LITERAL, "'a'");
		badStrChild.addChild(badColon.dupNode());
		GrammarAST badTokChild = term(ANTLRParser.TOKEN_REF, "ID");
		badTokChild.addChild(badColon.dupNode());
		GrammarAST badOptAssign = tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), badColon.dupNode());
		GrammarAST badBlk = block(badColon.dupNode());
		GrammarAST badBlk2 = block(alt(badColon.dupNode()));
		GrammarAST optEmptyBlk = tree(ANTLRParser.OPTIONAL, "?", new BlockAST(ANTLRParser.BLOCK));
		for (int bt = 0; bt <= 1; bt++) {
			for (GrammarAST inp : new GrammarAST[] { badColon, badStrChild, badTokChild, badOptAssign, badBlk, badBlk2, optEmptyBlk }) {
				for (int m = 0; m < 8; m++) {
					QuietBlockSetTransformer w = new QuietBlockSetTransformer(streamOf(inp), g, "r");
					w.setBacktrackingLevel(bt);
					if (m == 0) assertNotNull(w.topdown());
					else if (m == 1) assertNotNull(w.blockSet());
					else if (m == 2) assertNotNull(w.setElement(false));
					else if (m == 3) assertNotNull(w.elementOption());
					else if (m == 4) assertNotNull(w.elementOptions());
					else if (m == 5) assertNotNull(w.ebnfSuffix());
					else if (m == 6) assertNotNull(w.ebnfBlockSet());
					else assertNotNull(w.setAlt());
				}
			}
		}
	}

	@Test
	public void testPrefixCutMatrixAndRemainingBlockSetEdgeBranches() throws Exception {
		Grammar g = new Grammar("grammar BstScr; r : 'a' | 'b' ; ID : 'x' ;", SILENT);
		LexerGrammar lg = new LexerGrammar("lexer grammar BstScrLex; L : 'a' | 'b' ;", SILENT);

		// Exhaustive prefix-cut bt=1 matrix covering every `if (state.failed) return retval;`
		int cutFails = 0;
		Object[][] bstStreams = {
			{ tok(ANTLRParser.RULE), down(), node(ANTLRParser.TOKEN_REF, "L"), tok(ANTLRParser.BLOCK), up() },
			{ tok(ANTLRParser.RULE), down(), node(ANTLRParser.RULE_REF, "r"), tok(ANTLRParser.BLOCK), up() },
			{ tok(ANTLRParser.OPTIONAL), down(), new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
				new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(), up(), up() },
			{ new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID,
					"f"), up(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
				new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID,
					"f"), up(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(), up() }
		};
		for (int s = 0; s < bstStreams.length; s++) {
			for (int cut = 0; cut < bstStreams[s].length; cut++) {
				Object[] c = Arrays.copyOf(bstStreams[s], bstStreams[s].length);
				c[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(nodesOf(c), g, "r");
				w.setBacktrackingLevel(1);
				if (s <= 1) w.topdown();
				else if (s == 2) w.ebnfBlockSet();
				else w.blockSet();
				if (w.failed()) cutFails++;
			}
		}
		Object[][] seStreams = {
			{ term(ANTLRParser.STRING_LITERAL, "'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up() }
		};
		for (int s = 0; s < seStreams.length; s++) {
			boolean inLex = (s == 2);
			for (int cut = 0; cut < seStreams[s].length; cut++) {
				Object[] c = Arrays.copyOf(seStreams[s], seStreams[s].length);
				c[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(nodesOf(c), inLex ? lg : g, inLex ? "L" : "r");
				w.setBacktrackingLevel(1);
				w.setElement(inLex);
				if (w.failed()) cutFails++;
			}
		}
		for (GrammarAST val : new GrammarAST[] { node(ANTLRParser.ID, "v"), term(ANTLRParser.STRING_LITERAL, "'s'"), act("{1}"), tok(ANTLRParser.INT) }) {
			Object[] valid = { tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), val, up() };
			for (int cut = 0; cut < valid.length; cut++) {
				Object[] c = Arrays.copyOf(valid, valid.length);
				c[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(nodesOf(c), g, "r");
				w.setBacktrackingLevel(1);
				w.elementOption();
				if (w.failed()) cutFails++;
			}
		}
		Object[] eoValid = { tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up() };
		for (int cut = 0; cut < eoValid.length; cut++) {
			Object[] c = Arrays.copyOf(eoValid, eoValid.length);
			c[cut] = tok(ANTLRParser.COLON);
			QuietBlockSetTransformer w = new QuietBlockSetTransformer(nodesOf(c), g, "r");
			w.setBacktrackingLevel(1);
			w.elementOptions();
			if (w.failed()) cutFails++;
		}
		assertTrue("Expected prefix-cut fails >= 40, got " + cutFails, cutFails >= 40);

		// inRule blockSet prefix cuts
		BlockAST inRuleBlk = new BlockAST(ANTLRParser.BLOCK);
		RuleAST inRuleP = new RuleAST(ANTLRParser.RULE);
		inRuleP.addChild(node(ANTLRParser.RULE_REF, "r"));
		inRuleP.addChild(inRuleBlk);
		Object[] inRuleValid = {
			inRuleBlk, down(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID,
				"f"), up(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID,
				"f"), up(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(), up()
		};
		int inRuleCuts = 0;
		for (int cut = 1; cut < inRuleValid.length; cut++) {
			Object[] c = Arrays.copyOf(inRuleValid, inRuleValid.length);
			c[cut] = tok(ANTLRParser.COLON);
			QuietBlockSetTransformer w = new QuietBlockSetTransformer(nodesOf(c), g, "r");
			w.setBacktrackingLevel(1);
			w.blockSet();
			if (w.failed()) inRuleCuts++;
		}
		assertTrue(inRuleCuts >= 10);

		// Metadata, orphan setAlt (parent == null), ebnfSuffix range bounds, non-nil TOKEN_REF at bt=1, failing setElement/elementOptions at bt=1
		QuietBlockSetTransformer meta = new QuietBlockSetTransformer(streamOf(tok(ANTLRParser.OPTIONAL)), g, "r");
		assertEquals(0, meta.getDelegates().length);
		assertNotNull(meta.getTreeAdaptor());
		assertNotNull(new QuietBlockSetTransformer(streamOf(alt(term(ANTLRParser.STRING_LITERAL, "'a'"))), g, "r").setAlt());
		for (int t : new int[] { ANTLRParser.INT, ANTLRParser.WILDCARD }) {
			QuietBlockSetTransformer ws = new QuietBlockSetTransformer(nodesOf(tok(t)), g, "r");
			ws.ebnfSuffix();
			assertFalse(ws.errors.isEmpty());
		}
		TerminalAST parentedTok = term(ANTLRParser.TOKEN_REF, "ID");
		block(parentedTok);
		QuietBlockSetTransformer wNonNilTok = new QuietBlockSetTransformer(nodesOf(parentedTok, up()), g, "r");
		wNonNilTok.setBacktrackingLevel(1);
		assertNotNull(wNonNilTok.setElement(false));
		QuietBlockSetTransformer wEoFail = new QuietBlockSetTransformer(nodesOf(
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.COLON), up(), up()), g, "r");
		wEoFail.setBacktrackingLevel(1);
		wEoFail.elementOptions();
		assertTrue(wEoFail.failed());
		QuietBlockSetTransformer wLexSetFail = new QuietBlockSetTransformer(nodesOf(
			new BlockAST(ANTLRParser.BLOCK), down(),
			new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'ab'"), up(),
			new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'c'"), up(), up()), lg, "L");
		wLexSetFail.setBacktrackingLevel(1);
		wLexSetFail.blockSet();
		assertTrue(wLexSetFail.failed());

		// L185 (parent != null && parent != BLOCK), L623 (ebnfBlockSet finally on exception), L813 (inRule lexer setElement fail at bt=1)
		RuleAST nonBlkParent = new RuleAST(ANTLRParser.RULE);
		AltAST altUnderRule = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
		nonBlkParent.addChild(altUnderRule);
		assertNotNull(new QuietBlockSetTransformer(streamOf(altUnderRule), g, "r").setAlt());
		QuietBlockSetTransformer wNullAd = new QuietBlockSetTransformer(
			streamOf(tree(ANTLRParser.OPTIONAL, "?", block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")), alt(term(ANTLRParser.STRING_LITERAL, "'b'"))))), g, "r");
		wNullAd.setTreeAdaptor(null);
		wNullAd.setBacktrackingLevel(1);
		try {
			wNullAd.ebnfBlockSet();
			fail("Expected NullPointerException when tree adaptor is null");
		}
		catch (NullPointerException expected) {
			// Expected because adaptor is null while backtracking
		}
		RuleAST lexInRule = new RuleAST(ANTLRParser.RULE);
		lexInRule.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		BlockAST lexInRuleBlk = block(alt(term(ANTLRParser.STRING_LITERAL, "'ab'")), alt(term(ANTLRParser.STRING_LITERAL, "'c'")));
		lexInRule.addChild(lexInRuleBlk);
		QuietBlockSetTransformer wLexInRuleFail = new QuietBlockSetTransformer(streamOf(lexInRuleBlk), lg, "L");
		wLexInRuleFail.setBacktrackingLevel(1);
		wLexInRuleFail.blockSet();
		assertTrue(wLexInRuleFail.failed());
	}

	@Test
	public void testSingleArgCtorAndDfaDescriptions() throws Exception {
		BlockSetTransformer bst = new BlockSetTransformer(nodesOf(tok(ANTLRParser.SEMI)));
		assertNotNull(bst.getTokenNames());
		assertTrue(invokeDfaDescriptions(bst) > 0);
	}
}
