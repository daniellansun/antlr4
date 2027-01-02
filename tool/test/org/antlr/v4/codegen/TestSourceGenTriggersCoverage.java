/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScriptedTreeTestSupport.QuietSourceGenTriggers;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.act;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.alt;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.block;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.down;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.eof;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.nodesOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.pred;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.ruleRef;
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
 * Cohesive branch and exception-exit coverage for legacy ANTLR 3 tree walker
 * {@link SourceGenTriggers}: direct EBNF {@code block(label, ebnfRoot)} walks
 * for {@link PlusBlock} and {@link StarBlock}, full element/follow-set token
 * matrices, {@code TOKEN_REF} child lookahead boundaries, and {@code finally}
 * exception-exit paths.
 */
public class TestSourceGenTriggersCoverage {

	private static final int OUT_OF_RANGE_TOK = SourceGenTriggers.WILDCARD + 1;

	private static OutputModelController initControllerForRule(Grammar g, String ruleName) {
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = ctrl.parserFile(gen.getRecognizerFileName(false));
		ctrl.setRoot(file);
		file.parser = ctrl.parser(file);
		Rule r = g.getRule(ruleName);
		RuleFunction rf = ctrl.rule(r);
		ctrl.pushCurrentRule(rf);
		ctrl.setCurrentOuterMostAlt(r.alt[1]);
		CodeBlockForAlt blk = ctrl.alternative(r.alt[1], true);
		ctrl.setCurrentBlock(blk);
		return ctrl;
	}

	private static GrammarAST findFirstType(GrammarAST root, int type) {
		if (root == null) {
			return null;
		}
		if (root.getType() == type) {
			return root;
		}
		for (int i = 0; i < root.getChildCount(); i++) {
			Object ch = root.getChild(i);
			if (ch instanceof GrammarAST) {
				GrammarAST found = findFirstType((GrammarAST) ch, type);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	@Test
	public void testDirectEbnfPlusAndStarBlocksAndOptionsUpperBound() throws Exception {
		// Non-LL(1) multi-alt EBNF blocks ensure getEBNFBlock returns PlusBlock and StarBlock.
		Grammar g = new Grammar(
			"grammar SgtEbnf;\n" +
			"s : (A B | A C)+ (A B | A C)* (A B | A C)? ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n", SILENT);
		OutputModelController ctrl = initControllerForRule(g, "s");
		GrammarAST ruleAst = g.getRule("s").ast;

		GrammarAST plusAst = findFirstType(ruleAst, ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST starAst = findFirstType(ruleAst, ANTLRParser.CLOSURE);
		GrammarAST optAst = findFirstType(ruleAst, ANTLRParser.OPTIONAL);
		assertNotNull(plusAst);
		assertNotNull(starAst);
		assertNotNull(optAst);

		QuietSourceGenTriggers tPlus = new QuietSourceGenTriggers(
			streamOf((GrammarAST) plusAst.getFirstChildWithType(ANTLRParser.BLOCK)), ctrl);
		List<? extends SrcOp> plusOps = tPlus.block(null, plusAst);
		assertTrue(tPlus.errors.isEmpty());
		assertEquals(1, plusOps.size());
		assertTrue("Expected PlusBlock from block(null, plusAst)", plusOps.get(0) instanceof PlusBlock);
		assertTrue(tPlus.hasLookaheadBlock);

		QuietSourceGenTriggers tStar = new QuietSourceGenTriggers(
			streamOf((GrammarAST) starAst.getFirstChildWithType(ANTLRParser.BLOCK)), ctrl);
		List<? extends SrcOp> starOps = tStar.block(null, starAst);
		assertTrue(tStar.errors.isEmpty());
		assertEquals(1, starOps.size());
		assertTrue("Expected StarBlock from block(null, starAst)", starOps.get(0) instanceof StarBlock);
		assertTrue(tStar.hasLookaheadBlock);

		QuietSourceGenTriggers tOpt = new QuietSourceGenTriggers(
			streamOf((GrammarAST) optAst.getFirstChildWithType(ANTLRParser.BLOCK)), ctrl);
		List<? extends SrcOp> optOps = tOpt.block(null, optAst);
		assertTrue(tOpt.errors.isEmpty());
		assertEquals(1, optOps.size());
		assertFalse(tOpt.hasLookaheadBlock);

		// Hit LA1_0 > WILDCARD upper bound in ^(OPTIONS (.)+) loop (L235)
		QuietSourceGenTriggers tBadOpt = new QuietSourceGenTriggers(nodesOf(
			new BlockAST(ANTLRParser.BLOCK), down(),
			tok(ANTLRParser.OPTIONS), down(), tok(OUT_OF_RANGE_TOK), up(),
			new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.TOKEN_REF, "A"), up(),
			up()), ctrl);
		tBadOpt.block(null, null);
		assertFalse("Expected EarlyExitException on out-of-range OPTIONS token", tBadOpt.errors.isEmpty());
	}

	@Test
	public void testFullElementStarterAndFollowSetTokenMatrices() throws Exception {
		Grammar g = new Grammar(
			"grammar SgtMatrix;\n" +
			"s : a=A b+=B 'k' . sub { int x = 0; } { true }? ~(A | B) (A B | B A) (A)* (B)? (A)+ ;\n" +
			"sub : A ;\n" +
			"A : 'a' ; B : 'b' ;\n", SILENT);
		OutputModelController ctrl = initControllerForRule(g, "s");

		ActionAST realAct = findFirstType(g.getRule("s").ast, ANTLRParser.ACTION) instanceof ActionAST
			? (ActionAST) findFirstType(g.getRule("s").ast, ANTLRParser.ACTION) : act("{ int z = 1; }");
		PredAST realPred = (PredAST) findFirstType(g.getRule("s").ast, ANTLRParser.SEMPRED);
		TerminalAST tokA = (TerminalAST) findFirstType(g.getRule("s").ast, ANTLRParser.TOKEN_REF);
		TerminalAST strK = (TerminalAST) findFirstType(g.getRule("s").ast, ANTLRParser.STRING_LITERAL);
		GrammarAST wild = findFirstType(g.getRule("s").ast, ANTLRParser.WILDCARD);
		GrammarAST subRef = findFirstType(g.getRule("s").ast, ANTLRParser.RULE_REF);
		assertNotNull(realPred);
		assertNotNull(tokA);
		assertNotNull(strK);
		assertNotNull(wild);
		assertNotNull(subRef);

		// 1) Alt containing every one of the 16 element starters (closes L429 32/32)
		GrammarAST rangeAst = tree(ANTLRParser.RANGE, "..",
			term(ANTLRParser.STRING_LITERAL, "'k'"), term(ANTLRParser.STRING_LITERAL, "'k'"));
		GrammarAST assignAst = findFirstType(g.getRule("s").ast, ANTLRParser.ASSIGN);
		GrammarAST plusAssignAst = findFirstType(g.getRule("s").ast, ANTLRParser.PLUS_ASSIGN);
		GrammarAST notAst = findFirstType(g.getRule("s").ast, ANTLRParser.NOT);
		GrammarAST setAst = findFirstType(g.getRule("s").ast, ANTLRParser.SET);
		GrammarAST blkAst = findFirstType((GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK), ANTLRParser.CLOSURE);
		GrammarAST optAst = findFirstType(g.getRule("s").ast, ANTLRParser.OPTIONAL);
		GrammarAST plusAst = findFirstType(g.getRule("s").ast, ANTLRParser.POSITIVE_CLOSURE);
		GrammarAST dotAst = tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), tokA.dupTree());
		GrammarAST nestedBlk = null;
		GrammarAST topBlk = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		for (int i = 0; i < topBlk.getChildCount(); i++) {
			GrammarAST c = (GrammarAST) topBlk.getChild(i);
			for (int j = 0; j < c.getChildCount(); j++) {
				GrammarAST gc = (GrammarAST) c.getChild(j);
				if (gc.getType() == ANTLRParser.BLOCK) {
					nestedBlk = gc;
					break;
				}
			}
		}
		assertNotNull(assignAst);
		assertNotNull(plusAssignAst);
		assertNotNull(notAst);
		assertNotNull(setAst);
		assertNotNull(blkAst);
		assertNotNull(optAst);
		assertNotNull(plusAst);
		assertNotNull(nestedBlk);
		AltAST syntheticAlt = alt(
			realAct.dupTree(),
			realPred.dupTree(),
			rangeAst,
			dotAst,
			assignAst.dupTree(),
			plusAssignAst.dupTree(),
			notAst.dupTree(),
			setAst.dupTree(),
			nestedBlk.dupTree(),
			blkAst.dupTree(),
			optAst.dupTree(),
			plusAst.dupTree(),
			tokA.dupTree(),
			strK.dupTree(),
			wild.dupTree(),
			subRef.dupTree());
		QuietSourceGenTriggers tAlt = new QuietSourceGenTriggers(streamOf(syntheticAlt), ctrl);
		SourceGenTriggers.alt_return altRet = tAlt.alt(false);
		assertNotNull(altRet.altCodeBlock);
		assertTrue("Expected zero syntax errors on full-starter alt", tAlt.errors.isEmpty());

		// 2) Exhaustive follow-set matrix for ACTION (L553), SEMPRED (L577), WILDCARD (L1204), STRING_LITERAL (L1488)
		int[] followTypes = {
			Token.EOF, Token.UP, SourceGenTriggers.ACTION, SourceGenTriggers.ASSIGN,
			SourceGenTriggers.DOT, SourceGenTriggers.NOT, SourceGenTriggers.PLUS_ASSIGN,
			SourceGenTriggers.RANGE, SourceGenTriggers.RULE_REF, SourceGenTriggers.SEMPRED,
			SourceGenTriggers.STRING_LITERAL, SourceGenTriggers.TOKEN_REF,
			SourceGenTriggers.BLOCK, SourceGenTriggers.CLOSURE, SourceGenTriggers.OPTIONAL,
			SourceGenTriggers.POSITIVE_CLOSURE, SourceGenTriggers.SET,
			SourceGenTriggers.WILDCARD, SourceGenTriggers.COLON, OUT_OF_RANGE_TOK
		};
		for (int ft : followTypes) {
			boolean validFollow = ft != Token.EOF && ft != SourceGenTriggers.COLON && ft != OUT_OF_RANGE_TOK;

			QuietSourceGenTriggers bAct = new QuietSourceGenTriggers(nodesOf(realAct.dupNode(), tok(ft)), ctrl);
			bAct.element();
			assertEquals(validFollow, bAct.errors.isEmpty());

			QuietSourceGenTriggers bPred = new QuietSourceGenTriggers(nodesOf(realPred, tok(ft)), ctrl);
			bPred.element();
			assertEquals(validFollow, bPred.errors.isEmpty());

			QuietSourceGenTriggers bWild = new QuietSourceGenTriggers(nodesOf(wild.dupNode(), tok(ft)), ctrl);
			bWild.atom(null, false);
			assertEquals(validFollow, bWild.errors.isEmpty());

			QuietSourceGenTriggers bStr = new QuietSourceGenTriggers(nodesOf(strK.dupNode(), tok(ft)), ctrl);
			bStr.terminal(null);
			assertEquals(validFollow, bStr.errors.isEmpty());
		}

		// 3) TOKEN_REF child lookahead boundaries (L1511, L1514, L1533)
		int[] la16_7Cases = {
			SourceGenTriggers.ID, OUT_OF_RANGE_TOK, Token.DOWN, Token.UP, Token.EOF
		};
		for (int t7 : la16_7Cases) {
			boolean expectedOk = t7 == SourceGenTriggers.ID || t7 == Token.UP;
			QuietSourceGenTriggers b = new QuietSourceGenTriggers(nodesOf(
				tokA.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), tok(t7), up()), ctrl);
			b.terminal(null);
			assertEquals("Unexpected error state for LA16_7 token " + t7 + ": " + b.errors,
				expectedOk, b.errors.isEmpty());
		}
		int[] la16_5Cases = {
			Token.EOF, SourceGenTriggers.ACTION, SourceGenTriggers.ACTION_STRING_LITERAL,
			SourceGenTriggers.ARG_OR_CHARSET, SourceGenTriggers.WILDCARD, OUT_OF_RANGE_TOK
		};
		for (int t5 : la16_5Cases) {
			boolean expectedOk = t5 != Token.EOF && t5 != OUT_OF_RANGE_TOK;
			QuietSourceGenTriggers b = new QuietSourceGenTriggers(nodesOf(
				tokA.dupNode(), down(), tok(t5), up()), ctrl);
			b.terminal(null);
			assertEquals("Unexpected error state for LA16_5 token " + t5 + ": " + b.errors,
				expectedOk, b.errors.isEmpty());
		}
	}

	@Test
	public void testFinallyExceptionExitPaths() throws Exception {
		Grammar g = new Grammar("grammar SgtFin; s : A ; A : 'a' ;", SILENT);
		OutputModelController ctrl = initControllerForRule(g, "s");

		// dummy() finally exit (L194) via null controller on valid BLOCK AST
		expectException(NullPointerException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				new QuietSourceGenTriggers(streamOf(block(alt(term(ANTLRParser.TOKEN_REF, "A")))), null).dummy();
			}
		});

		// subrule() finally exit (L1039) via null controller on ^(CLOSURE ^(BLOCK ^(ALT TOKEN_REF)))
		expectException(NullPointerException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				GrammarAST closure = tree(ANTLRParser.CLOSURE, "*", block(alt(term(ANTLRParser.TOKEN_REF, "A"))));
				new QuietSourceGenTriggers(streamOf(closure), null).subrule();
			}
		});

		// blockSet() finally exit (L1101) via null controller on ^(SET TOKEN_REF)
		expectException(NullPointerException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				GrammarAST setTree = tree(ANTLRParser.SET, "SET", term(ANTLRParser.TOKEN_REF, "A"));
				new QuietSourceGenTriggers(streamOf(setTree), null).blockSet(null, false);
			}
		});

		// range() finally exit (L1457) via non-GrammarAST CommonTree child triggering ClassCastException
		expectException(ClassCastException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				CommonTree nonGrammarStr = new CommonTree(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
				new QuietSourceGenTriggers(nodesOf(
					tok(ANTLRParser.RANGE), down(), nonGrammarStr, nonGrammarStr, up()), ctrl).range(null);
			}
		});

		// elementOptions() (L1688) and elementOption() (L1841) finally exits via null TreeNodeStream
		expectException(NullPointerException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				new QuietSourceGenTriggers(null, ctrl).elementOptions();
			}
		});
		expectException(NullPointerException.class, new ThrowingCall() {
			@Override public void run() throws Exception {
				new QuietSourceGenTriggers(null, ctrl).elementOption();
			}
		});
	}

	private interface ThrowingCall {
		void run() throws Exception;
	}

	private static <T extends Throwable> void expectException(Class<T> type, ThrowingCall call) throws Exception {
		try {
			call.run();
			fail("Expected " + type.getSimpleName());
		}
		catch (Throwable t) {
			if (t instanceof AssertionError && type != AssertionError.class) {
				throw (AssertionError) t;
			}
			if (!type.isInstance(t)) {
				throw new AssertionError("Expected " + type.getName() + " but got " + t, t);
			}
		}
	}
}
