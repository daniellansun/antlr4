/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.*;
import static org.junit.Assert.*;

/**
 * Consolidated coverage for ANTLR 3 generated {@link LeftRecursiveRuleWalker}:
 * binary/prefix/suffix/other alternative detection, modifiers and prequels,
 * follow-set matrices, malformed-tree recovery, and exhaustive prefix-cut
 * backtracking coverage.
 */
public class TestLegacyLeftRecRuleWalker {

	private static final class RecordingLRWalker extends QuietLeftRecursiveRuleWalker {
		final List<String> events = new ArrayList<String>();

		RecordingLRWalker(TreeNodeStream input) {
			super(input);
		}

		@Override public void setAltAssoc(AltAST altTree, int alt) {
			super.setAltAssoc(altTree, alt);
			events.add("assoc:" + alt);
		}
		@Override public void binaryAlt(AltAST altTree, int alt) {
			super.binaryAlt(altTree, alt);
			events.add("binary:" + alt);
		}
		@Override public void prefixAlt(AltAST altTree, int alt) {
			super.prefixAlt(altTree, alt);
			events.add("prefix:" + alt);
		}
		@Override public void suffixAlt(AltAST altTree, int alt) {
			super.suffixAlt(altTree, alt);
			events.add("suffix:" + alt);
		}
		@Override public void otherAlt(AltAST altTree, int alt) {
			super.otherAlt(altTree, alt);
			events.add("other:" + alt);
		}
		@Override public void setReturnValues(GrammarAST t) {
			super.setReturnValues(t);
			events.add("returns:" + t.getText());
		}
	}

	private interface WalkerCall {
		void call(QuietLeftRecursiveRuleWalker w) throws RecognitionException;
	}

	private static TerminalAST str(String s) {
		return term(ANTLRParser.STRING_LITERAL, s);
	}

	private static TerminalAST tref(String s) {
		return term(ANTLRParser.TOKEN_REF, s);
	}

	private static void assertRecoveryBothBt(WalkerCall call, Object... nodes) throws Exception {
		QuietLeftRecursiveRuleWalker w0 = new QuietLeftRecursiveRuleWalker(nodesOf(nodes), "e");
		try {
			call.call(w0);
			fail("Expected RecognitionException at bt=0");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		QuietLeftRecursiveRuleWalker w1 = new QuietLeftRecursiveRuleWalker(nodesOf(nodes), "e");
		w1.setBacktrackingLevel(1);
		call.call(w1);
		assertTrue("Expected state.failed at bt=1", w1.failed());
	}

	private static int sweepPrefixCutsAtBt1(WalkerCall call, Object... validStream) throws Exception {
		int failedCount = 0;
		for (int cut = 0; cut < validStream.length; cut++) {
			Object[] corrupted = Arrays.copyOf(validStream, validStream.length);
			corrupted[cut] = tok(ANTLRParser.COLON);
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(nodesOf(corrupted), "e");
			w.setBacktrackingLevel(1);
			try {
				call.call(w);
				if (w.failed()) {
					failedCount++;
				}
			}
			catch (RecognitionException expected) {
				failedCount++;
			}
		}
		return failedCount;
	}

	@Test
	public void testAllRuleFormsCallbacksAndValidCraftedShapes() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);
		String grammarText =
			"grammar RichLR;\n" +
			"expr returns [int v] locals [int tmp]\noptions { k = 1; }\n@init { tmp = 0; }\n" +
			"    : <assoc=right> l=expr ('+' | '-') r=expr { tmp++; } { true }?<fail='m'>\n" +
			"    | <assoc=left> xs+=expr '*' xs+=expr { tmp--; }\n" +
			"    | '-'<flag, k=v, s='q', a={2}, i=3> ~('a' | 'b') ID<flag> 'lit'<k=1> .<flag> . sub[1]<flag> Imp.ID ('x' | 'y')? ('a')* ('b')+ " +
				"('c') expr { tmp = 1; }\n" +
			"    | expr '++'<flag> a=ID b+=NUM\n" +
			"    | ~ID ('a' | 'b')? ('c')* ('d')+ (ID | NUM) .<flag> . sub[1] Imp.ID { tmp = 2; } { true }?<fail='x'>\n" +
			"    | ID\n    ;\n" +
			"catch [Exception e] { tmp = -1; }\nfinally { v = tmp; }\n" +
			"sub[int a] : ID ;\nID : [a-z]+ ;\nNUM : [0-9]+ ;\n";

		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		RuleAST exprRule = (RuleAST) root.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		RecordingLRWalker walker = new RecordingLRWalker(streamOf(exprRule));
		assertTrue(walker.rec_rule());
		assertEquals(6, walker.numAlts);
		assertTrue(walker.events.contains("binary:1") && walker.events.contains("binary:2"));
		assertTrue(walker.events.contains("prefix:3") && walker.events.contains("suffix:4"));
		assertTrue(walker.events.contains("other:5") && walker.events.contains("other:6"));
		assertTrue(walker.events.contains("returns:int v"));
		assertNotNull(walker.getTokenNames());
		assertEquals("org/antlr/v4/parse/LeftRecursiveRuleWalker.g", walker.getGrammarFileName().replace('\\', '/'));

		// Non-left-recursive rule returns false
		GrammarRootAST plainRoot = tool.parseGrammarFromString("grammar Plain; s : ID ; ID : 'a' ;");
		RuleAST plainRule = (RuleAST) plainRoot.getFirstChildWithType(ANTLRParser.RULES).getChild(0);
		assertFalse(new QuietLeftRecursiveRuleWalker(streamOf(plainRule)).rec_rule());

		// Modifiers (PUBLIC/PRIVATE/PROTECTED) + RETURNS/LOCALS/OPTIONS/AT + crafted SET/RANGE/BLOCK/EPSILON/DOT/atoms
		for (int mod : new int[] { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED }) {
			RuleAST fullRec = new RuleAST(ANTLRParser.RULE);
			fullRec.addChild(ruleRef("e"));
			fullRec.addChild(node(mod, ANTLRParser.tokenNames[mod]));
			fullRec.addChild(tree(ANTLRParser.RETURNS, "returns", new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int v"))));
			fullRec.addChild(tree(ANTLRParser.LOCALS, "locals", new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l"))));
			fullRec.addChild(tree(ANTLRParser.OPTIONS, "OPTIONS",
				tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.INT, "1"))));
			fullRec.addChild(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init"), act("{}")));

			TerminalAST sOpt = str("'a'");
			sOpt.addChild(elemOptsAll());
			TerminalAST tOpt = tref("ID");
			tOpt.addChild(elemOptsAll());
			RuleRefAST rrArgOpt = ruleRef("other");
			rrArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[1]")));
			rrArgOpt.addChild(elemOptsAll());
			ActionAST actOpt = act("{}");
			actOpt.addChild(elemOptsAll());
			PredAST predOpt = pred("{t}?");
			predOpt.addChild(elemOptsAll());

			AltAST alt1 = alt(elemOptsAll(),
				tree(ANTLRParser.SET, "SET", sOpt, tOpt, str("'b'"), tref("NUM")),
				tree(ANTLRParser.RANGE, "..", str("'a'"), str("'z'")),
				block(act("{int k;}"), alt(elemOptsAll(), node(ANTLRParser.EPSILON, "EPSILON"))),
				rrArgOpt, ruleRef("e"), actOpt.dupTree(), predOpt.dupTree());
			AltAST alt2 = alt(ruleRef("e"), str("'+'"), ruleRef("e"));
			AltAST alt3 = alt(tref("ID"));
			fullRec.addChild(block(alt1, alt2, alt3));

			QuietLeftRecursiveRuleWalker wFull = new QuietLeftRecursiveRuleWalker(streamOf(fullRec));
			assertTrue(wFull.rec_rule());
			assertTrue(wFull.errors.isEmpty());
		}

		// Valid direct calls on epsilonElement, alternative, atom, element
		ActionAST actOpt = act("{}");
		actOpt.addChild(elemOptsAll());
		PredAST predOpt = pred("{t}?");
		predOpt.addChild(elemOptsAll());
		for (GrammarAST ve : new GrammarAST[] { actOpt, predOpt, node(ANTLRParser.EPSILON, "EPSILON") }) {
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(streamOf(ve));
			w.epsilonElement();
			assertTrue(w.errors.isEmpty());
		}
		QuietLeftRecursiveRuleWalker wBareEps = new QuietLeftRecursiveRuleWalker(streamOf(alt(act("{}"), pred("{t}?"))));
		wBareEps.alternative();
		assertTrue(wBareEps.errors.isEmpty());

		RuleRefAST rrArgOpt = ruleRef("sub");
		rrArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		rrArgOpt.addChild(elemOptsAll());
		for (GrammarAST va : new GrammarAST[] {
			rrArgOpt,
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), ruleRef("sub")),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), str("'x'"))
		}) {
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(streamOf(va));
			w.atom();
			assertTrue(w.errors.isEmpty());
		}
	}

	@Test
	public void testEarlyExitsLookaheadFollowMatrixAndMalformedTrees() throws Exception {
		GrammarAST iTok = tok(ANTLRParser.INT);
		GrammarAST colon = tok(ANTLRParser.COLON);

		// 1. EarlyExitException & NVAE at bt=0 & bt=1
		assertRecoveryBothBt(w -> w.prefix(), new AltAST(ANTLRParser.ALT), down(), colon, up());
		assertRecoveryBothBt(w -> w.suffix(), new AltAST(ANTLRParser.ALT), down(), ruleRef("e"), colon, up());
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.SET), down(), colon, up());
		assertRecoveryBothBt(w -> w.elementOption(), tok(ANTLRParser.ASSIGN), down(), colon, up());
		assertRecoveryBothBt(w -> w.elementOption(), tok(ANTLRParser.ASSIGN), colon);
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.ASSIGN), colon);
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.PLUS_ASSIGN), colon);
		assertRecoveryBothBt(w -> w.setElement(), str("'a'"), iTok);
		assertRecoveryBothBt(w -> w.setElement(), tref("ID"), iTok);
		assertRecoveryBothBt(w -> w.token(), str("'a'"), iTok);
		assertRecoveryBothBt(w -> w.token(), tref("ID"), iTok);

		// 2. Follow-set disjunction matrices
		int[] follow = {
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : follow) {
			QuietLeftRecursiveRuleWalker w1 = new QuietLeftRecursiveRuleWalker(nodesOf(str("'a'"), tok(ft)), "e");
			w1.atom();
			assertTrue(w1.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w2 = new QuietLeftRecursiveRuleWalker(nodesOf(tref("ID"), tok(ft)), "e");
			w2.atom();
			assertTrue(w2.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w3 = new QuietLeftRecursiveRuleWalker(nodesOf(ruleRef("sub"), tok(ft)), "e");
			w3.atom();
			assertTrue(w3.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w4 = new QuietLeftRecursiveRuleWalker(nodesOf(tok(ANTLRParser.WILDCARD), tok(ft)), "e");
			w4.atom();
			assertTrue(w4.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w5 = new QuietLeftRecursiveRuleWalker(nodesOf(act(), tok(ft)), "e");
			w5.epsilonElement();
			assertTrue(w5.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w6 = new QuietLeftRecursiveRuleWalker(nodesOf(pred("{t}?"), tok(ft)), "e");
			w6.epsilonElement();
			assertTrue(w6.errors.isEmpty());
		}
		assertNotNull(new QuietLeftRecursiveRuleWalker(nodesOf(str("'a'"), up()), "e").token());
		assertNotNull(new QuietLeftRecursiveRuleWalker(nodesOf(tref("ID"), up()), "e").token());
		for (int ft : new int[] { Token.UP, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF }) {
			QuietLeftRecursiveRuleWalker w1 = new QuietLeftRecursiveRuleWalker(nodesOf(str("'a'"), tok(ft)), "e");
			w1.setElement();
			assertTrue(w1.errors.isEmpty());
			QuietLeftRecursiveRuleWalker w2 = new QuietLeftRecursiveRuleWalker(nodesOf(tref("ID"), tok(ft)), "e");
			w2.setElement();
			assertTrue(w2.errors.isEmpty());
		}

		// 3. Broad malformed tree sweep across all 19 rules at bt=0 & bt=1
		GrammarAST badColon = node(ANTLRParser.COLON, ":");
		GrammarAST badAssign = tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), badColon.dupNode());
		GrammarAST badPlusAssign = tree(ANTLRParser.PLUS_ASSIGN, "+=", node(ANTLRParser.ID, "x"), badColon.dupNode());
		GrammarAST badTok = tref("ID");
		badTok.addChild(badColon.dupNode());
		GrammarAST badStr = str("'a'");
		badStr.addChild(badColon.dupNode());
		GrammarAST badRr = ruleRef("e");
		badRr.addChild(badColon.dupNode());
		GrammarAST badWc = node(ANTLRParser.WILDCARD, ".");
		badWc.addChild(badColon.dupNode());
		GrammarAST badAct = act();
		badAct.addChild(badColon.dupNode());
		GrammarAST badPred = pred("{t}?");
		badPred.addChild(badColon.dupNode());
		GrammarAST badDot = tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), badColon.dupNode());
		GrammarAST badNot = tree(ANTLRParser.NOT, "~", badColon.dupNode());
		GrammarAST badAlt = alt(badColon.dupNode());
		GrammarAST badBlk = block(badColon.dupNode());
		GrammarAST badRange = tree(ANTLRParser.RANGE, "..", str("'a'"), str("'z'"));
		GrammarAST[] badTrees = {
			badColon, badAssign, badPlusAssign, badTok, badStr, badRr, badWc, badAct, badPred,
			badDot, badNot, badAlt, badBlk,
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), badStr.dupTree()),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), badTok.dupTree()),
			badRange, act(), pred("{t}?")
		};
		int fails = 0;
		for (int bt = 0; bt <= 1; bt++) {
			for (GrammarAST bad : badTrees) {
				for (int idx = 0; idx < 19; idx++) {
					QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(streamOf(bad));
					w.setBacktrackingLevel(bt);
					try {
						switch (idx) {
							case 0: w.rec_rule();
							break;
							case 1: w.ruleModifier();
							break;
							case 2: w.ruleBlock();
							break;
							case 3: w.outerAlternative();
							break;
							case 4: w.binary();
							break;
							case 5: w.prefix();
							break;
							case 6: w.suffix();
							break;
							case 7: w.nonLeftRecur();
							break;
							case 8: w.recurse();
							break;
							case 9: w.token();
							break;
							case 10: w.elementOptions();
							break;
							case 11: w.elementOption();
							break;
							case 12: w.alternative();
							break;
							case 13: w.element();
							break;
							case 14: w.epsilonElement();
							break;
							case 15: w.atom();
							break;
							case 16: w.ebnf();
							break;
							case 17: w.block();
							break;
							default: w.setElement();
							break;
						}
						if (bt == 1 && w.failed()) fails++;
					}
					catch (RecognitionException expected) {
						fails++;
					}
				}
			}
		}
		assertTrue("Expected > 100 failures, got " + fails, fails > 100);
	}

	@Test
	public void testExhaustivePrefixCutBacktrackingMatrix() throws Exception {
		int totalFails = 0;
		totalFails += sweepPrefixCutsAtBt1(w -> w.rec_rule(),
			new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"), tok(ANTLRParser.PUBLIC),
			tok(ANTLRParser.RETURNS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int r")), up(),
			tok(ANTLRParser.LOCALS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l")), up(),
			tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.INT), up(), up(),
			tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
			new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), ruleRef("e"), str("'+'"), ruleRef("e"), up(),
				new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(),
			up(),
			tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up(),
			tok(ANTLRParser.FINALLY), down(), act(), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.exceptionHandler(),
			tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.finallyClause(), tok(ANTLRParser.FINALLY), down(), act(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.binary(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			ruleRef("e"), str("'+'"), ruleRef("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.prefix(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			str("'-'"), ruleRef("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.suffix(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			ruleRef("e"), str("'++'"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.nonLeftRecur(),
			new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), ruleRef("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(), tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), ruleRef("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(), ruleRef("e"));
		totalFails += sweepPrefixCutsAtBt1(w -> w.token(), tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.token(), str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), str("'a'"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.NOT), down(), new BlockAST(ANTLRParser.BLOCK), down(),
			new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.SET), down(), str("'a'"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(), tok(ANTLRParser.RANGE), down(), str("'a'"), str("'z'"), up());
		for (int q : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			totalFails += sweepPrefixCutsAtBt1(w -> w.ebnf(), tok(q), down(), new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(), up(), up());
		}
		totalFails += sweepPrefixCutsAtBt1(w -> w.block(), new BlockAST(ANTLRParser.BLOCK), down(),
			tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.INT), up(), up(),
			tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
			new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(), ruleRef("sub"), down(),
			new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(), tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"), ruleRef("sub"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(), tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"), str("'x'"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(), tok(ANTLRParser.WILDCARD), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(),
			node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.elementOptions(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up());
		for (GrammarAST val : new GrammarAST[] { node(ANTLRParser.ID, "v"), str("'s'"), act(), tok(ANTLRParser.INT) }) {
			totalFails += sweepPrefixCutsAtBt1(w -> w.elementOption(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), val, up());
		}
		totalFails += sweepPrefixCutsAtBt1(w -> w.epsilonElement(), act(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.epsilonElement(), pred("{t}?"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(),
			node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.setElement(), str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.setElement(), tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.alternative(), new AltAST(ANTLRParser.ALT), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), tok(ANTLRParser.EPSILON), up());
		assertTrue("Expected prefix-cut fails >= 120, got " + totalFails, totalFails >= 120);

		// Valid full rec_rule at bt=1
		QuietLeftRecursiveRuleWalker wValidBt1 = new QuietLeftRecursiveRuleWalker(nodesOf(
			new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"), tok(ANTLRParser.PUBLIC),
			tok(ANTLRParser.RETURNS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int r")), up(),
			tok(ANTLRParser.LOCALS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l")), up(),
			tok(ANTLRParser.OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
			new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), ruleRef("e"), str("'+'"), ruleRef("e"), up(),
				new AltAST(ANTLRParser.ALT), down(), str("'-'"), ruleRef("e"), up(),
				new AltAST(ANTLRParser.ALT), down(), ruleRef("e"), str("'++'"), up(),
				new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(),
			up(),
			tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up(),
			tok(ANTLRParser.FINALLY), down(), act(), up(), up()), "e");
		wValidBt1.setBacktrackingLevel(1);
		wValidBt1.rec_rule();
		assertFalse(wValidBt1.failed());
		assertEquals(0, wValidBt1.getDelegates().length);

		// Direct token() bt=0 & bt=1 prefix cuts for ASSIGN/PLUS_ASSIGN/optioned forms + ruleBlock/elementOptions/rec_rule AT bt=1 failures
		Object[][] tokForms = {
			{ tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), str("'a'"), up() },
			{ tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), tref("ID"), up() },
			{ str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() }
		};
		for (Object[] tf : tokForms) {
			QuietLeftRecursiveRuleWalker wt0 = new QuietLeftRecursiveRuleWalker(nodesOf(tf), "e");
			assertNotNull(wt0.token());
			assertTrue(wt0.errors.isEmpty());
			assertTrue(sweepPrefixCutsAtBt1(w -> w.token(), tf) >= 2);
		}
		QuietLeftRecursiveRuleWalker wRbFail = new QuietLeftRecursiveRuleWalker(
			nodesOf(new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.COLON), up(), up()), "e");
		wRbFail.setBacktrackingLevel(1);
		wRbFail.ruleBlock();
		assertTrue(wRbFail.failed());
		QuietLeftRecursiveRuleWalker wEoFail = new QuietLeftRecursiveRuleWalker(
			nodesOf(tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.COLON), up(), up()), "e");
		wEoFail.setBacktrackingLevel(1);
		wEoFail.elementOptions();
		assertTrue(wEoFail.failed());
		QuietLeftRecursiveRuleWalker wAtFail = new QuietLeftRecursiveRuleWalker(
			nodesOf(new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"),
				tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), tok(ANTLRParser.COLON), up(), up()), "e");
		wAtFail.setBacktrackingLevel(1);
		wAtFail.rec_rule();
		assertTrue(wAtFail.failed());
		// EPSILON follow tokens on atom, epsilonElement, prefix, suffix, nonLeftRecur, alternative
		QuietLeftRecursiveRuleWalker wEpsAtom = new QuietLeftRecursiveRuleWalker(nodesOf(str("'a'"), tok(ANTLRParser.EPSILON)), "e");
		wEpsAtom.atom();
		assertTrue(wEpsAtom.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wEpsEl = new QuietLeftRecursiveRuleWalker(nodesOf(act(), tok(ANTLRParser.EPSILON)), "e");
		wEpsEl.epsilonElement();
		assertTrue(wEpsEl.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wPreEps = new QuietLeftRecursiveRuleWalker(
			nodesOf(new AltAST(ANTLRParser.ALT), down(), str("'a'"), ruleRef("e"), tok(ANTLRParser.EPSILON), up()), "e");
		wPreEps.prefix();
		assertTrue(wPreEps.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wSufEps = new QuietLeftRecursiveRuleWalker(
			nodesOf(new AltAST(ANTLRParser.ALT), down(), ruleRef("e"), tok(ANTLRParser.EPSILON), up()), "e");
		wSufEps.suffix();
		assertTrue(wSufEps.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wNlrEps = new QuietLeftRecursiveRuleWalker(
			nodesOf(new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.EPSILON), up()), "e");
		wNlrEps.nonLeftRecur();
		assertTrue(wNlrEps.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wPredEps = new QuietLeftRecursiveRuleWalker(nodesOf(pred("{t}?"), tok(ANTLRParser.EPSILON)), "e");
		wPredEps.epsilonElement();
		assertTrue(wPredEps.errors.isEmpty());
		QuietLeftRecursiveRuleWalker wElemEps = new QuietLeftRecursiveRuleWalker(nodesOf(tref("ID"), tok(ANTLRParser.EPSILON)), "e");
		wElemEps.element();
		assertTrue(wElemEps.errors.isEmpty());
		for (int q : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			BlockAST qBlk = block(alt(str("'a'")));
			GrammarAST qNode = tree(q, "?", qBlk);
			QuietLeftRecursiveRuleWalker wSufQ = new QuietLeftRecursiveRuleWalker(streamOf(alt(ruleRef("e"), qNode.dupTree())), "e");
			wSufQ.suffix();
			assertTrue(wSufQ.errors.isEmpty());
			QuietLeftRecursiveRuleWalker wNlrQ = new QuietLeftRecursiveRuleWalker(streamOf(alt(qNode.dupTree())), "e");
			wNlrQ.nonLeftRecur();
			assertTrue(wNlrQ.errors.isEmpty());
			QuietLeftRecursiveRuleWalker wAltQ = new QuietLeftRecursiveRuleWalker(streamOf(alt(qNode)), "e");
			wAltQ.alternative();
			assertTrue(wAltQ.errors.isEmpty());
		}
		int[] elemFollow = { Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN,
			ANTLRParser.RANGE, ANTLRParser.RULE_REF, ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.EPSILON, ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE,
			ANTLRParser.SET, ANTLRParser.WILDCARD };
		for (int ft : elemFollow) {
			QuietLeftRecursiveRuleWalker wEl = new QuietLeftRecursiveRuleWalker(nodesOf(ruleRef("sub"), tok(ft)), "e");
			wEl.element();
			assertTrue(wEl.errors.isEmpty());
		}
		GrammarAST[] altElems = { act(), pred("{t}?"), tree(ANTLRParser.SET, "SET", str("'a'")), tok(ANTLRParser.WILDCARD),
			tree(ANTLRParser.RANGE, "..", str("'a'"), str("'z'")), tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), tref("ID")),
			tree(ANTLRParser.NOT, "~", tree(ANTLRParser.SET, "SET", str("'a'"))), block(alt(str("'a'"))),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), tref("ID")),
			tree(ANTLRParser.PLUS_ASSIGN, "+=", node(ANTLRParser.ID, "xs"), tref("ID")), ruleRef("sub"), str("'a'"), tref("ID") };
		for (GrammarAST ae : altElems) {
			QuietLeftRecursiveRuleWalker wn = new QuietLeftRecursiveRuleWalker(streamOf(alt(ae.dupTree())), "e");
			wn.nonLeftRecur();
			assertTrue(wn.errors.isEmpty());
			QuietLeftRecursiveRuleWalker wa = new QuietLeftRecursiveRuleWalker(streamOf(alt(ae)), "e");
			wa.alternative();
			assertTrue(wa.errors.isEmpty());
		}
	}

	@Test
	public void testDfaDescriptionsAndTokenNvaeRecovery() throws Exception {
		int[] heads = { ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.WILDCARD };
		for (int head : heads) {
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(
				nodesOf(new TerminalAST(new CommonToken(head, "x")), tok(ANTLRParser.COLON)), "e");
			try {
				w.atom();
				fail("Expected RecognitionException for bad LA(2) after token type " + head);
			}
			catch (RecognitionException expected) {
				assertNotNull(expected);
			}
		}
		int[] follow = {
			ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN,
			ANTLRParser.RANGE, ANTLRParser.RULE_REF, ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL,
			ANTLRParser.TOKEN_REF, ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.EPSILON,
			ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : follow) {
			new QuietLeftRecursiveRuleWalker(nodesOf(tok(ANTLRParser.WILDCARD), tok(ft)), "e").atom();
		}
		QuietLeftRecursiveRuleWalker dfaOwner = new QuietLeftRecursiveRuleWalker(nodesOf(tok(ANTLRParser.WILDCARD), up()), "e");
		dfaOwner.atom();
		assertTrue(invokeDfaDescriptions(dfaOwner) > 0);
	}

	@Test
	public void testRemainingBacktrackingFollowAndSuffixBranches() throws Exception {
		// 1. Valid token() calls across all 6 forms at bt=1 (exercises state.backtracking==0 false branch)
		Object[][] validTokenForms = {
			{ tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "op"), str("'+'"), up() },
			{ tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "ops"), tref("ID"), up() },
			{ str("'+'"), up() },
			{ str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up() },
			{ tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(), up() },
			{ tref("ID"), up() }
		};
		for (Object[] form : validTokenForms) {
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(nodesOf(form), "e");
			w.setBacktrackingLevel(1);
			assertNull("token() must not assign return value while backtracking", w.token());
			assertFalse(w.failed());
		}

		// 2. rec_rule() modifier lookahead > PUBLIC (WILDCARD), binary() trailing EPSILON
		QuietLeftRecursiveRuleWalker wModHi = new QuietLeftRecursiveRuleWalker(
			nodesOf(new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"), tok(ANTLRParser.WILDCARD), up()), "e");
		try {
			wModHi.rec_rule();
			fail("Expected RecognitionException for WILDCARD in rec_rule body");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}
		QuietLeftRecursiveRuleWalker wBinEps = new QuietLeftRecursiveRuleWalker(
			nodesOf(alt(), down(), ruleRef("e"), str("'+'"), ruleRef("e"), tok(ANTLRParser.EPSILON), up()), "e");
		wBinEps.binary();
		assertTrue(wBinEps.errors.isEmpty());

		// 3. suffix() loop17 covering every element-start token type
		GrammarAST[] suffixElems = {
			act("{}"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), tref("ID")),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), tref("ID")),
			tree(ANTLRParser.NOT, "~", set(str("'a'"))),
			tree(ANTLRParser.PLUS_ASSIGN, "+=", node(ANTLRParser.ID, "xs"), tref("ID")),
			tree(ANTLRParser.RANGE, "..", str("'a'"), str("'z'")),
			ruleRef("sub"),
			pred("{ ok }?"),
			str("'++'"),
			tref("ID"),
			block(alt(str("'a'"))),
			tree(ANTLRParser.CLOSURE, "*", block(alt(str("'a'")))),
			tok(ANTLRParser.EPSILON),
			tree(ANTLRParser.OPTIONAL, "?", block(alt(str("'a'")))),
			tree(ANTLRParser.POSITIVE_CLOSURE, "+", block(alt(str("'a'")))),
			set(str("'a'")),
			tok(ANTLRParser.WILDCARD)
		};
		for (GrammarAST elem : suffixElems) {
			QuietLeftRecursiveRuleWalker ws = new QuietLeftRecursiveRuleWalker(
				streamOf(alt(ruleRef("e"), elem)), "e");
			ws.suffix();
			assertTrue("Unexpected errors in suffix for " + elem.getText(), ws.errors.isEmpty());
		}

		// 4. EOF (< UP) NVAE follow checks in element() (RULE_REF) and atom() (STRING_LITERAL, TOKEN_REF, WILDCARD)
		assertRecoveryBothBt(w -> w.element(), ruleRef("sub"), eof());
		assertRecoveryBothBt(w -> w.atom(), str("'a'"), eof());
		assertRecoveryBothBt(w -> w.atom(), tref("ID"), eof());
		assertRecoveryBothBt(w -> w.atom(), tok(ANTLRParser.WILDCARD), eof());

		// 5. All 17 remaining reachable state.failed returns at bt=1
		Object[][] bt1FailCases = {
			// rec_rule -> exceptionGroup -> exceptionHandler failure (L367, L328)
			{ "rec_rule", new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"),
				tok(ANTLRParser.OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(), up(),
				tok(ANTLRParser.CATCH), tok(ANTLRParser.COLON), up() },
			// rec_rule -> exceptionGroup -> finallyClause failure (L389, L328)
			{ "rec_rule", new RuleAST(ANTLRParser.RULE), down(), ruleRef("e"),
				new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(), up(),
				tok(ANTLRParser.FINALLY), tok(ANTLRParser.COLON), up() },
			// binary trailing epsilonElement failure (L718)
			{ "binary", alt(), down(), ruleRef("e"), str("'+'"), ruleRef("e"),
				act(), down(), tok(ANTLRParser.COLON), up(), up() },
			// prefix trailing epsilonElement failure (L818)
			{ "prefix", alt(), down(), str("'-'"), ruleRef("e"),
				act(), down(), tok(ANTLRParser.COLON), up(), up() },
			// suffix closing UP failure (L906)
			{ "suffix", alt(), down(), ruleRef("e"), tok(ANTLRParser.EPSILON), tok(ANTLRParser.COLON) },
			// nonLeftRecur closing UP failure (L979)
			{ "nonLeftRecur", alt(), down(), tok(ANTLRParser.EPSILON), tok(ANTLRParser.COLON) },
			// recurseNoLabel matching text but non-RULE_REF token (L1082)
			{ "recurseNoLabel", node(ANTLRParser.ID, "e") },
			// token ASSIGN & PLUS_ASSIGN closing UP failure (L1187, L1202)
			{ "token", tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"),
				str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up(),
				tok(ANTLRParser.COLON) },
			{ "token", tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"),
				tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up(),
				tok(ANTLRParser.COLON) },
			// element RANGE, ASSIGN, PLUS_ASSIGN, SET closing UP failures (L1587, L1601, L1615, L1654)
			{ "element", tok(ANTLRParser.RANGE), down(),
				str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up(),
				str("'z'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up(),
				tok(ANTLRParser.COLON) },
			{ "element", tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"),
				tok(ANTLRParser.EPSILON), tok(ANTLRParser.COLON) },
			{ "element", tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"),
				tok(ANTLRParser.EPSILON), tok(ANTLRParser.COLON) },
			{ "element", tok(ANTLRParser.SET), down(),
				str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up(),
				tok(ANTLRParser.COLON) },
			// atom ^(STRING_LITERAL opts), ^(TOKEN_REF opts), ^(DOT ID elem) closing UP failures (L2320, L2339, L2378)
			{ "atom", str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				tok(ANTLRParser.COLON) },
			{ "atom", tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				tok(ANTLRParser.COLON) },
			{ "atom", tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"),
				tok(ANTLRParser.EPSILON), tok(ANTLRParser.COLON) }
		};
		for (int i = 0; i < bt1FailCases.length; i++) {
			String rule = (String) bt1FailCases[i][0];
			Object[] nodes = Arrays.copyOfRange(bt1FailCases[i], 1, bt1FailCases[i].length);
			QuietLeftRecursiveRuleWalker w = new QuietLeftRecursiveRuleWalker(nodesOf(nodes), "e");
			w.setBacktrackingLevel(1);
			if ("rec_rule".equals(rule)) w.rec_rule();
			else if ("binary".equals(rule)) w.binary();
			else if ("prefix".equals(rule)) w.prefix();
			else if ("suffix".equals(rule)) w.suffix();
			else if ("nonLeftRecur".equals(rule)) w.nonLeftRecur();
			else if ("recurseNoLabel".equals(rule)) w.recurseNoLabel();
			else if ("token".equals(rule)) w.token();
			else if ("element".equals(rule)) w.element();
			else w.atom();
			assertTrue("Expected state.failed=true for case " + i + " (" + rule + ")", w.failed());
		}
	}
}
