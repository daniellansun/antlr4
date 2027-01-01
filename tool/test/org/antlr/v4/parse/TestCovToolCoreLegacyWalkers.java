/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietATNBuilder;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietActionSplitter;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietBlockSetTransformer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietLeftRecursiveRuleWalker;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietSourceGenTriggers;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.RecordingSplitterListener;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.act;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.alt;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.block;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.down;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.elemOptsAll;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.nodesOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.pred;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.ruleRef;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.set;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.streamOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.term;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tok;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tree;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.up;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral and backtracking-branch coverage tests for ANTLR 3 generated
 * {@link BlockSetTransformer}, {@link LeftRecursiveRuleWalker},
 * {@link ATNBuilder}, {@link org.antlr.v4.codegen.SourceGenTriggers},
 * {@link ANTLRLexer}, and {@link ActionSplitter}.
 */
public class TestCovToolCoreLegacyWalkers {

	private interface BstCall {
		void call(QuietBlockSetTransformer t) throws RecognitionException;
	}

	private interface LrCall {
		void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException;
	}

	private static int sweepBstBt1(Grammar g, String ruleName, boolean inLexer, BstCall call, Object... validStream)
		throws Exception
	{
		int failures = 0;
		for (int cut = 0; cut < validStream.length; cut++) {
			Object[] bad = Arrays.copyOf(validStream, validStream.length);
			bad[cut] = tok(ANTLRParser.COLON);
			QuietBlockSetTransformer bst = new QuietBlockSetTransformer(nodesOf(bad), g, ruleName);
			bst.setBacktrackingLevel(1);
			try {
				call.call(bst);
				if (bst.failed()) {
					failures++;
				}
			}
			catch (RecognitionException expected) {
				failures++;
			}
		}
		// Also test bt=0 on full stream and on truncated stream
		QuietBlockSetTransformer ok = new QuietBlockSetTransformer(nodesOf(validStream), g, ruleName);
		call.call(ok);
		return failures;
	}

	private static int sweepLrBt1(LrCall call, Object... validStream) throws Exception {
		int failures = 0;
		for (int cut = 0; cut < validStream.length; cut++) {
			Object[] bad = Arrays.copyOf(validStream, validStream.length);
			bad[cut] = tok(ANTLRParser.COLON);
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(nodesOf(bad), "e");
			w.setBacktrackingLevel(1);
			try {
				call.call(w);
				if (w.failed()) {
					failures++;
				}
			}
			catch (RecognitionException expected) {
				failures++;
			}
		}
		return failures;
	}

	@Test
	public void testBlockSetTransformerBacktrackingPredicatesAndRewrites() throws Exception {
		Grammar g = new Grammar("grammar BstCov; r : 'a' | 'b' ; ID : 'x' ;", SILENT);
		LexerGrammar lg = new LexerGrammar("lexer grammar BstLexCov; L : 'a' | 'b' ;", SILENT);

		// 1. blockSet with isInRule() == true (inRule: parent of BLOCK is RULE) AND isInRule() == false:
		//    Also hit EarlyExitException when blockSet has < 2 alts (at bt=0 & bt=1)
		BlockAST oneAltBlk = block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")));
		RuleAST parentRule = new RuleAST(ANTLRParser.RULE);
		parentRule.addChild(ruleRef("r"));
		parentRule.addChild(oneAltBlk);
		QuietBlockSetTransformer bstRuleEarly0 = new QuietBlockSetTransformer(streamOf(oneAltBlk), g, "r");
		bstRuleEarly0.blockSet();
		assertFalse("single-alt blockSet in rule must report EarlyExit at bt=0", bstRuleEarly0.errors.isEmpty());

		QuietBlockSetTransformer bstRuleEarly1 = new QuietBlockSetTransformer(streamOf(oneAltBlk), g, "r");
		bstRuleEarly1.setBacktrackingLevel(1);
		bstRuleEarly1.blockSet();
		assertTrue("single-alt blockSet in rule must fail at bt=1", bstRuleEarly1.failed());

		BlockAST detachedOneAlt = block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")));
		QuietBlockSetTransformer bstDetEarly0 = new QuietBlockSetTransformer(streamOf(detachedOneAlt), g, "r");
		bstDetEarly0.blockSet();
		assertFalse(bstDetEarly0.errors.isEmpty());

		QuietBlockSetTransformer bstDetEarly1 = new QuietBlockSetTransformer(streamOf(detachedOneAlt), g, "r");
		bstDetEarly1.setBacktrackingLevel(1);
		bstDetEarly1.blockSet();
		assertTrue(bstDetEarly1.failed());

		// 2. setElement predicates at bt=0 and bt=1:
		//    - TOKEN_REF in lexer (!inLexer fails)
		//    - multi-char STRING_LITERAL 'ab' in lexer (len == 1 fails)
		//    - SET in lexer (!inLexer fails)
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer tTok = new QuietBlockSetTransformer(
				streamOf(term(ANTLRParser.TOKEN_REF, "ID")), lg, "L");
			tTok.setBacktrackingLevel(bt);
			tTok.setElement(true);
			assertTrue(bt == 0 ? !tTok.errors.isEmpty() : tTok.failed());

			QuietBlockSetTransformer tMulti = new QuietBlockSetTransformer(
				streamOf(term(ANTLRParser.STRING_LITERAL, "'ab'")), lg, "L");
			tMulti.setBacktrackingLevel(bt);
			tMulti.setElement(true);
			assertTrue(bt == 0 ? !tMulti.errors.isEmpty() : tMulti.failed());

			QuietBlockSetTransformer tSet = new QuietBlockSetTransformer(
				streamOf(set(term(ANTLRParser.STRING_LITERAL, "'a'"))), lg, "L");
			tSet.setBacktrackingLevel(bt);
			tSet.setElement(true);
			assertTrue(bt == 0 ? !tSet.errors.isEmpty() : tSet.failed());

			// TOKEN_REF with ELEMENT_OPTIONS + option("text", ...) in parser mode fails text==null predicate (L1355-1356)
			GrammarAST tokWithTextOpt = term(ANTLRParser.TOKEN_REF, "ID");
			((org.antlr.v4.tool.ast.GrammarASTWithOptions) tokWithTextOpt)
				.setOption("text", node(ANTLRParser.STRING_LITERAL, "'x'"));
			tokWithTextOpt.addChild(elemOptsAll());
			QuietBlockSetTransformer tTextOpt = new QuietBlockSetTransformer(streamOf(tokWithTextOpt), g, "r");
			tTextOpt.setBacktrackingLevel(bt);
			tTextOpt.setElement(false);
			assertTrue(bt == 0 ? !tTextOpt.errors.isEmpty() : tTextOpt.failed());

			// Direct DFA10.specialStateTransition(-1, ...) hits L2078-2082 at both bt=0 and bt=1
			QuietBlockSetTransformer tDfa = new QuietBlockSetTransformer(
				nodesOf(block(), down(), tok(ANTLRParser.COLON), up()), g, "r");
			tDfa.setBacktrackingLevel(bt);
			if (bt == 1) {
				Object s = ScriptedTreeTestSupport.invoke(
					tDfa.dfa10, "specialStateTransition",
					new Class<?>[] { int.class, org.antlr.runtime.IntStream.class },
					-1, tDfa.getTreeNodeStream());
				assertEquals(Integer.valueOf(-1), s);
				assertTrue(tDfa.failed());
			}
			else {
				try {
					ScriptedTreeTestSupport.invoke(
						tDfa.dfa10, "specialStateTransition",
						new Class<?>[] { int.class, org.antlr.runtime.IntStream.class },
						-1, tDfa.getTreeNodeStream());
					fail("expected NoViableAltException from BlockSetTransformer.DFA10");
				}
				catch (Exception expected) {
					assertTrue(expected.getCause() instanceof org.antlr.runtime.NoViableAltException);
				}
			}
		}

		// Nil-parent wrapped subtrees at bt=1 exercise adaptor.isNil(adaptor.getParent(retval.tree))
		// across topdown/ebnfBlockSet/blockSet (L676, L799/L867/L893/topdown).
		// Note: BaseTree.addChild on a nil parent does not assign child.parent, so setParent(nil) is explicit.
		GrammarASTAdaptor astAdaptor = new GrammarASTAdaptor();
		GrammarAST nilForEbnf = astAdaptor.nil();
		GrammarAST optBlk = tree(ANTLRParser.OPTIONAL, "?",
			block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")), alt(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		nilForEbnf.addChild(optBlk);
		optBlk.setParent(nilForEbnf);
		QuietBlockSetTransformer bstNilEbnf = new QuietBlockSetTransformer(streamOf(optBlk), g, "r");
		bstNilEbnf.setBacktrackingLevel(1);
		assertNotNull(bstNilEbnf.ebnfBlockSet().getTree());

		GrammarAST nilForBlk = astAdaptor.nil();
		AltAST aOpt1 = alt(elemOptsAll(), term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST aOpt2 = alt(elemOptsAll(), term(ANTLRParser.STRING_LITERAL, "'b'"));
		BlockAST blkNil = block(aOpt1, aOpt2);
		nilForBlk.addChild(blkNil);
		blkNil.setParent(nilForBlk);
		QuietBlockSetTransformer bstNilBlk = new QuietBlockSetTransformer(streamOf(blkNil), g, "r");
		bstNilBlk.setBacktrackingLevel(1);
		assertNotNull(bstNilBlk.blockSet().getTree());

		GrammarAST nilForTdBlk = astAdaptor.nil();
		BlockAST blkNilTd = block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")), alt(term(ANTLRParser.STRING_LITERAL, "'b'")));
		nilForTdBlk.addChild(blkNilTd);
		blkNilTd.setParent(nilForTdBlk);
		QuietBlockSetTransformer bstNilTdBlk = new QuietBlockSetTransformer(streamOf(blkNilTd), g, "r");
		bstNilTdBlk.setBacktrackingLevel(1);
		assertNotNull(bstNilTdBlk.topdown().getTree());

		// Also sweep topdown (RULE with TOKEN_REF and RULE_REF), setAlt, ebnfBlockSet, and in-rule blockSet at bt=1
		assertTrue(sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.topdown(); }
		}, tok(ANTLRParser.RULE), down(), term(ANTLRParser.TOKEN_REF, "ID"), tok(ANTLRParser.BLOCK), up()) > 0);

		assertTrue(sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.topdown(); }
		}, tok(ANTLRParser.RULE), down(), ruleRef("r"), tok(ANTLRParser.BLOCK), up()) > 0);

		assertTrue(sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.setAlt(); }
		}, alt(), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up()) > 0);

		assertTrue(sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.ebnfBlockSet(); }
		}, tok(ANTLRParser.OPTIONAL), down(), block(), down(),
			alt(), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
			alt(), down(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(),
			up(), up()) > 0);

		// 3. Prefix-cut bt=1 sweeps across blockSet, setElement, elementOption, elementOptions, setAlt, topdown
		int c1 = sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.blockSet(); }
		}, block(), down(),
			alt(), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
			alt(), down(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(),
			up());
		assertTrue(c1 > 0);

		int c2 = sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.elementOptions(); }
		}, tok(ANTLRParser.ELEMENT_OPTIONS), down(),
			node(ANTLRParser.ID, "flag"),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), node(ANTLRParser.ID, "v"), up(),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), term(ANTLRParser.STRING_LITERAL, "'s'"), up(),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), act("{1}"), up(),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), node(ANTLRParser.INT, "2"), up(),
			up());
		assertTrue(c2 > 0);

		// setElement with ELEMENT_OPTIONS (TOKEN_REF, STRING_LITERAL, RANGE, LEXER_CHAR_SET)
		int c3 = sweepBstBt1(g, "r", false, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.setElement(false); }
		}, term(ANTLRParser.STRING_LITERAL, "'a'"), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "flag"), up(),
			up());
		assertTrue(c3 > 0);

		int c4 = sweepBstBt1(lg, "L", true, new BstCall() {
			@Override public void call(QuietBlockSetTransformer t) throws RecognitionException { t.setElement(true); }
		}, tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up());
		assertTrue(c4 > 0);

		// DFA10 NoViableAltException at bt=0 and bt=1 (BLOCK followed by non-ALT child)
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer dfaBad = new QuietBlockSetTransformer(
				nodesOf(block(), down(), tok(ANTLRParser.COLON), up()), g, "r");
			dfaBad.setBacktrackingLevel(bt);
			dfaBad.blockSet();
			assertTrue(bt == 0 ? !dfaBad.errors.isEmpty() : dfaBad.failed());
		}

		// Direct downup with real parented AST so adaptor.getParent(retval.tree) executes on non-nil parents
		GrammarAST parentedBlk = tree(ANTLRParser.RULE, "RULE",
			ruleRef("r"),
			block(alt(term(ANTLRParser.STRING_LITERAL, "'a'")), alt(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		QuietBlockSetTransformer downupBst = new QuietBlockSetTransformer(streamOf(parentedBlk), g, "r");
		assertNotNull(downupBst.downup(parentedBlk));
	}

	@Test
	public void testLeftRecursiveRuleWalkerMissedLinesAndBranchSweeps() throws Exception {
		// 1. prefix() with 0 elements before recurse -> EarlyExitException (L792-793)
		try {
			QuietLeftRecursiveRuleWalker wPref = new QuietLeftRecursiveRuleWalker(
				nodesOf(alt(), down(), ruleRef("e"), up()), "e");
			wPref.prefix();
			fail("expected EarlyExitException on empty prefix before recurse");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		// 2. element() with RULE_REF followed by invalid LA(2) (not DOWN, not valid follow) -> NoViableAltException (L1484-1491)
		try {
			QuietLeftRecursiveRuleWalker wEl = new QuietLeftRecursiveRuleWalker(
				nodesOf(ruleRef("sub"), tok(ANTLRParser.SEMI)), "e");
			wEl.element();
			fail("expected NoViableAltException in element()");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		// 3. Comprehensive prefix-cut sweeps at bt=1 covering rec_rule, ruleBlock, outerAlternative,
		//    binary, prefix, postfix, suffix, recurse, recurseNoLabel, token (all 6 alts), atom, elementOption, etc.
		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.rec_rule(); }
		}, tok(ANTLRParser.RULE), down(), ruleRef("e"),
			tok(ANTLRParser.PUBLIC),
			tok(ANTLRParser.RETURNS), down(), tok(ANTLRParser.ARG_ACTION), up(),
			tok(ANTLRParser.LOCALS), down(), tok(ANTLRParser.ARG_ACTION), up(),
			tok(ANTLRParser.OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act("{}"), up(),
			block(), down(), alt(), down(), term(ANTLRParser.TOKEN_REF, "ID"), up(), up(),
			up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.ruleBlock(); }
		}, block(), down(), alt(), down(), term(ANTLRParser.TOKEN_REF, "ID"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.binary(); }
		}, alt(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
			ruleRef("e"), term(ANTLRParser.STRING_LITERAL, "'+'"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.prefix(); }
		}, alt(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
			term(ANTLRParser.STRING_LITERAL, "'-'"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.outerAlternative(); }
		}, alt(), down(), ruleRef("e"), term(ANTLRParser.STRING_LITERAL, "'+'"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.outerAlternative(); }
		}, alt(), down(), term(ANTLRParser.STRING_LITERAL, "'-'"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.outerAlternative(); }
		}, alt(), down(), ruleRef("e"), term(ANTLRParser.STRING_LITERAL, "'!'"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.recurse(); }
		}, tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "lhs"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.recurse(); }
		}, tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), ruleRef("e"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.recurseNoLabel(); }
		}, ruleRef("e")) > 0);

		Object[][] tokenForms = {
			{ tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "op"), term(ANTLRParser.STRING_LITERAL, "'+'"), up() },
			{ tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "ops"), term(ANTLRParser.TOKEN_REF, "ID"), up() },
			{ term(ANTLRParser.STRING_LITERAL, "'+'"), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), up() },
			{ term(ANTLRParser.STRING_LITERAL, "'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up() }
		};
		for (Object[] form : tokenForms) {
			QuietLeftRecursiveRuleWalker wTok0 = new QuietLeftRecursiveRuleWalker(nodesOf(form), "e");
			assertNotNull(wTok0.token());
			assertTrue(sweepLrBt1(new LrCall() {
				@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.token(); }
			}, form) > 0);
		}
		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.atom(); }
		}, ruleRef("sub"), down(), tok(ANTLRParser.ARG_ACTION), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.atom(); }
		}, tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "p"), term(ANTLRParser.TOKEN_REF, "ID"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.token(); }
		}, term(ANTLRParser.STRING_LITERAL, "'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.token(); }
		}, term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.elementOption(); }
		}, tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), node(ANTLRParser.INT, "1"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.elementOption(); }
		}, tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), act("{1}"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.elementOption(); }
		}, tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), term(ANTLRParser.STRING_LITERAL, "'v'"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.epsilonElement(); }
		}, pred("{ok}?"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.epsilonElement(); }
		}, act("{}"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.setElement(); }
		}, term(ANTLRParser.STRING_LITERAL, "'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.element(); }
		}, tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.element(); }
		}, tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), term(ANTLRParser.TOKEN_REF, "ID"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.suffix(); }
		}, alt(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), ruleRef("e"), term(ANTLRParser.STRING_LITERAL, "'+'"), up()) > 0);

		assertTrue(sweepLrBt1(new LrCall() {
			@Override public void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException { w.ebnf(); }
		}, tok(ANTLRParser.OPTIONAL), down(), block(), down(), alt(), down(), term(ANTLRParser.TOKEN_REF, "ID"), up(), up(), up()) > 0);
	}

	@Test
	public void testAtnBuilderSourceGenTriggersAntlrLexerAndActionSplitter() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = new Grammar("grammar WalkCov; s : r[1] | 'a'; r[int x] : 'b';", SILENT);

		// 1. ATNBuilder missed lines:
		//    - dummy() catch (L182-186)
		//    - alternative() empty ALT -> EarlyExitException (L533-534)
		//    - ruleref() ^(RULE_REF ARG_ACTION) (L1693-1695 alt23=2!) + malformed ruleref/elementOptions/terminal/atom/astOperand
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.createATN();
		factory.setCurrentRuleName("s");

		QuietATNBuilder abDummy = new QuietATNBuilder(nodesOf(tok(ANTLRParser.SEMI)), factory);
		abDummy.dummy();
		assertFalse(abDummy.errors.isEmpty());

		QuietATNBuilder abAlt = new QuietATNBuilder(nodesOf(alt(), down(), up()), factory);
		abAlt.alternative();
		assertFalse(abAlt.errors.isEmpty());

		GrammarAST rrArgOnly = ruleRef("r");
		rrArgOnly.addChild(tok(ANTLRParser.ARG_ACTION));
		QuietATNBuilder abRr = new QuietATNBuilder(streamOf(rrArgOnly), factory);
		assertNotNull(abRr.ruleref());
		assertEquals(0, abRr.errors.size());

		GrammarAST rrOptOnly = ruleRef("r");
		rrOptOnly.addChild(elemOptsAll());
		QuietATNBuilder abRrOpt = new QuietATNBuilder(streamOf(rrOptOnly), factory);
		assertNotNull(abRrOpt.ruleref());
		assertEquals(0, abRrOpt.errors.size());

		// ^(RULE_REF) with empty child list (DOWN followed immediately by UP) hits ATNBuilder L1693-1695!
		QuietATNBuilder abRrEmptyChildren = new QuietATNBuilder(
			nodesOf(ruleRef("r"), down(), up()), factory);
		assertNotNull(abRrEmptyChildren.ruleref());
		assertEquals(0, abRrEmptyChildren.errors.size());

		// ^(ALT ^(ELEMENT_OPTIONS ...)) with 0 elements after ELEMENT_OPTIONS hits EarlyExitException (L533-534)
		QuietATNBuilder abAltOptsEmpty = new QuietATNBuilder(
			nodesOf(alt(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up()),
			factory);
		abAltOptsEmpty.alternative();
		assertFalse(abAltOptsEmpty.errors.isEmpty());

		QuietATNBuilder abBadRr = new QuietATNBuilder(
			nodesOf(ruleRef("r"), down(), tok(ANTLRParser.SEMI), up()), factory);
		abBadRr.ruleref();
		assertFalse(abBadRr.errors.isEmpty());

		// 2. SourceGenTriggers missed lines:
		//    - dummy() catch (L190-194)
		//    - alternative() catch (L356-358)
		//    - alt() empty ALT -> EarlyExitException (L447-448)
		//    - subrule() NoViableAltException (L975-977)
		//    - malformed blockSet, range, elementOptions, elementOption
		CodeGenerator gen = new CodeGenerator(tool, g, "Java");
		OutputModelController omc = new OutputModelController(new ParserFactory(gen));

		QuietSourceGenTriggers sgDummy = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgDummy.dummy();
		assertFalse(sgDummy.errors.isEmpty());

		QuietSourceGenTriggers sgAltEmpty = new QuietSourceGenTriggers(nodesOf(alt(), down(), up()), omc);
		sgAltEmpty.alt(false);
		assertFalse(sgAltEmpty.errors.isEmpty());

		QuietSourceGenTriggers sgSub = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgSub.subrule();
		assertFalse(sgSub.errors.isEmpty());

		QuietSourceGenTriggers sgBs = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgBs.blockSet(null, false);
		assertFalse(sgBs.errors.isEmpty());

		QuietSourceGenTriggers sgRange = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgRange.range(null);
		assertFalse(sgRange.errors.isEmpty());

		QuietSourceGenTriggers sgEo = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgEo.elementOptions();
		assertFalse(sgEo.errors.isEmpty());

		QuietSourceGenTriggers sgEopt = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.SEMI)), omc);
		sgEopt.elementOption();
		assertFalse(sgEopt.errors.isEmpty());

		// 3. ANTLRLexer branch sweeps (mTokens, DFA2, angleDepth, comments, actions, escapes, charsets, Unicode & boundary chars)
		String[] lexSamples = {
			"/* a * b \u0000\t\u000B\f\u000E\uFFFF */ /** doc */ // ln \u0000\t\u000B\f\u000E\uFFFF\r\n",
			"grammar G; r[int a[0], \"s\\\"\\a\u0000\uFFFF\", '\\'\\b\u0000\uFFFF', \u0000\t\u000B\f\u000E\uFFFF] : " +
				"{ // ln\n /* c * d */ \"q\\\"\\\\\u0000\uFFFF\" 'c\\'\\\\\u0000\uFFFF' { } \u0000\t\u000B\f\u000E\uFFFF }? " +
				"{ true } \t\f\r\n => 'a\\b\\t\\n\\f\\r\\\"\\'\\\\\\u0041\\u0aF9\\x\u0000\t\u000B\f\u000E\uFFFF' ;",
			"lexer grammar L; A : [a-z\\]\\\\\\u0041\\u0aF9\u0000\t\u000B\f\u000E\uFFFF] | 'a'..'z' -> skip ;",
			"grammar Angles; r<T> : f<a, b> > ;",
			"r : \u00C0\u0370\u200C\u2070\u2C00\u3001\uF900\uFDF0\uFF00\uFFFD\u00B7\u0300\u203F ;"
		};
		for (String src : lexSamples) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(src));
			int tokCount = 0;
			for (Token t = lex.nextToken(); t.getType() != Token.EOF; t = lex.nextToken()) {
				tokCount++;
			}
			assertTrue(tokCount > 0);
		}

		// 4. ActionSplitter branch sweeps (mTEXT, mATTR_VALUE_EXPR, mLINE_COMMENT, mCOMMENT, mWS, mTokens)
		String[] actionSamples = {
			"// line with crlf\r\n/* blk * star */ $a = 1 + (2); $b.c = (x = y); $d::e = 3; $f::g; $h; plain \\$text \\x",
			"// line ending at eof without newline",
			"/* multi * * star */ \t\r\n $x = foo(a, \"s\\\"\", 'c') ;"
		};
		for (String actSrc : actionSamples) {
			RecordingSplitterListener listener = new RecordingSplitterListener();
			QuietActionSplitter sp = new QuietActionSplitter(new ANTLRStringStream(actSrc), listener);
			sp.getActionTokens();
			assertFalse("ActionSplitter should emit events for: " + actSrc, listener.events.isEmpty());
		}
	}
}
