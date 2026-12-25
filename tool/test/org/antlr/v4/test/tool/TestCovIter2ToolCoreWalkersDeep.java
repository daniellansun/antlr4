/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.ActionSplitterListener;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and recovery coverage tests for legacy ANTLR 3 walkers
 * {@link BlockSetTransformer}, {@link LeftRecursiveRuleWalker}, and
 * {@link ActionSplitter}.
 */
public class TestCovIter2ToolCoreWalkersDeep {

	private static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	private static final class RecordingSplitterListener implements ActionSplitterListener {
		final List<String> events = new ArrayList<String>();

		@Override public void qualifiedAttr(String expr, Token x, Token y) { events.add("q:" + expr); }
		@Override public void setAttr(String expr, Token x, Token rhs) { events.add("set:" + expr); }
		@Override public void attr(String expr, Token x) { events.add("attr:" + expr); }
		@Override public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) { events.add("setnl:" + expr); }
		@Override public void nonLocalAttr(String expr, Token x, Token y) { events.add("nl:" + expr); }
		@Override public void text(String text) { events.add("txt:" + text); }
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static GrammarAST elemOptsAll() {
		GrammarAST eo = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		eo.addChild(node(ANTLRParser.ID, "flag"));
		GrammarAST a1 = node(ANTLRParser.ASSIGN, "=");
		a1.addChild(node(ANTLRParser.ID, "k1"));
		a1.addChild(node(ANTLRParser.ID, "v1"));
		eo.addChild(a1);
		GrammarAST a2 = node(ANTLRParser.ASSIGN, "=");
		a2.addChild(node(ANTLRParser.ID, "k2"));
		a2.addChild(term(ANTLRParser.STRING_LITERAL, "'s'"));
		eo.addChild(a2);
		GrammarAST a3 = node(ANTLRParser.ASSIGN, "=");
		a3.addChild(node(ANTLRParser.ID, "k3"));
		a3.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{1}")));
		eo.addChild(a3);
		GrammarAST a4 = node(ANTLRParser.ASSIGN, "=");
		a4.addChild(node(ANTLRParser.ID, "k4"));
		a4.addChild(node(ANTLRParser.INT, "9"));
		eo.addChild(a4);
		return eo;
	}

	@Test
	public void testBlockSetTransformerAllAltsBacktrackingAndRecovery() throws Exception {
		Tool tool = new Tool();
		tool.addListener(new SilentListener());
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// 1. Rich parser & lexer grammars covering:
		//    - BLOCK with ALT carrying elementOptions (<assoc=right> 'a' | <assoc=left> 'b')
		//    - BLOCK with options header (non-reducible)
		//    - BLOCK with labeled alts, multi-element alts, epsilon alts, rule refs, actions
		//    - EBNF blocks (?, *, +, ??, *?, +?) over reducible and non-reducible sets
		//    - Lexer sets with STRING_LITERAL, RANGE, LEXER_CHAR_SET, multi-char literals
		String[] grammars = new String[] {
			"grammar BstParser;\n" +
			"r1 : <assoc=right> 'a' | <assoc=left> 'b' ;\n" +
			"r2 : (<assoc=right> 'a' | <assoc=left> 'b') ;\n" +
			"r3 : (options { k = 1; } : 'a' | 'b') ;\n" +
			"r4 : ('a'<k=v, flag, s='q', a={1}, n=2> | ID<k=v>) ;\n" +
			"r5 : ('a' | 'b')? ('c' | 'd')* ('e' | 'f')+ ;\n" +
			"r6 : ('a' | 'b')?? ('c' | 'd')*? ('e' | 'f')+? ;\n" +
			"r7 : (r8 | 'a') ('a' 'b' | 'c') ({ } | 'd') ('a' | ) ;\n" +
			"r8 : ID #l1 | NUM #l2 ;\n" +
			"ID : [a-z] ;\n" +
			"NUM : [0-9] ;\n",
			"lexer grammar BstLexer;\n" +
			"L1 : ('a' | 'b' | '0'..'9' | [x-z]) ;\n" +
			"L2 : ('ab' | 'cd') ;\n" +
			"L3 : ('a'..'c' | 'd'..'f')+ ;\n" +
			"L4 : (<assoc=right> 'a' | <assoc=left> 'b') ;\n" +
			"L5 : ('a'<k=v> | 'b') ;\n" +
			"L6 : (L1 | 'z') ;\n"
		};
		for (String text : grammars) {
			GrammarRootAST root = tool.parseGrammarFromString(text);
			Grammar g = root.grammarType == ANTLRParser.LEXER
				? new LexerGrammar(tool, root)
				: new Grammar(tool, root);
			BlockSetTransformer bst = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, root), g);
			bst.setTreeAdaptor(adaptor);
			Object res = bst.downup(root);
			assertNotNull(res);
		}

		// 2. Direct rule calls on BlockSetTransformer: valid & malformed trees at backtracking=0 and backtracking=1
		Grammar g = new Grammar("grammar BstDir; r : 'a' | 'b' ; ID : 'x' ;", new SilentListener());
		LexerGrammar lg = new LexerGrammar("lexer grammar BstDirLex; L : 'a' | 'b' ;", new SilentListener());

		// Valid setElement forms: STRING_LITERAL (plain & with opts), TOKEN_REF (plain & with opts), RANGE, LEXER_CHAR_SET
		TerminalAST strOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		strOpt.addChild(elemOptsAll());
		TerminalAST tokOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokOpt.addChild(elemOptsAll());
		GrammarAST rng = node(ANTLRParser.RANGE, "..");
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		// Valid setElement forms with DOWN..UP children (strOpt, rng) and parser TOKEN_REF with opts (tokOpt)
		for (GrammarAST se : new GrammarAST[] { strOpt, rng }) {
			BlockSetTransformer tLex = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, se), lg);
			tLex.setTreeAdaptor(adaptor);
			tLex.currentRuleName = "L";
			assertNotNull(tLex.setElement(true));
			assertEquals(0, tLex.getNumberOfSyntaxErrors());
		}
		BlockSetTransformer tParOpt = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, tokOpt), g);
		tParOpt.setTreeAdaptor(adaptor);
		tParOpt.currentRuleName = "r";
		assertNotNull(tParOpt.setElement(false));
		assertEquals(0, tParOpt.getNumberOfSyntaxErrors());

		// Valid ebnfSuffix forms: OPTIONAL, CLOSURE, POSITIVE_CLOSURE
		for (int sufType : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			BlockSetTransformer tSuf = new BlockSetTransformer(
				new CommonTreeNodeStream(adaptor, node(sufType, "?")), g);
			tSuf.setTreeAdaptor(adaptor);
			tSuf.currentRuleName = "r";
			assertNotNull(tSuf.ebnfSuffix());
			assertEquals(0, tSuf.getNumberOfSyntaxErrors());
		}

		// Valid blockSet with ALT containing elementOptions (covers L1002-1017, L1066-1081!)
		BlockAST optAltBlock = new BlockAST(ANTLRParser.BLOCK);
		AltAST a1 = new AltAST(ANTLRParser.ALT);
		a1.addChild(elemOptsAll());
		a1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST a2 = new AltAST(ANTLRParser.ALT);
		a2.addChild(elemOptsAll());
		a2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		optAltBlock.addChild(a1);
		optAltBlock.addChild(a2);
		BlockSetTransformer tOptBlk = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, optAltBlock), g);
		tOptBlk.setTreeAdaptor(adaptor);
		tOptBlk.currentRuleName = "r";
		assertNotNull(tOptBlk.blockSet());

		// Malformed trees on direct calls (both backtracking == 0 and backtracking == 1)
		GrammarAST badColon = node(ANTLRParser.COLON, ":");
		GrammarAST badStrChild = term(ANTLRParser.STRING_LITERAL, "'a'");
		badStrChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badTokChild = term(ANTLRParser.TOKEN_REF, "ID");
		badTokChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badOptAssign = node(ANTLRParser.ASSIGN, "=");
		badOptAssign.addChild(node(ANTLRParser.ID, "k"));
		badOptAssign.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badBlock = new BlockAST(ANTLRParser.BLOCK);
		badBlock.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badBlock2 = new BlockAST(ANTLRParser.BLOCK);
		AltAST badAlt = new AltAST(ANTLRParser.ALT);
		badAlt.addChild(node(ANTLRParser.COLON, ":"));
		badBlock2.addChild(badAlt);

		PrintStream origErr = System.err;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			for (int bt = 0; bt <= 1; bt++) {
				GrammarAST[] badInputs = new GrammarAST[] { badColon, badStrChild, badTokChild, badOptAssign, badBlock, badBlock2 };
				for (GrammarAST inp : badInputs) {
					BlockSetTransformer w1 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w1.setTreeAdaptor(adaptor); w1.currentRuleName = "r"; w1.setBacktrackingLevel(bt);
					assertNotNull(w1.topdown());

					BlockSetTransformer w2 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w2.setTreeAdaptor(adaptor); w2.currentRuleName = "r"; w2.setBacktrackingLevel(bt);
					assertNotNull(w2.blockSet());

					BlockSetTransformer w3 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w3.setTreeAdaptor(adaptor); w3.currentRuleName = "r"; w3.setBacktrackingLevel(bt);
					assertNotNull(w3.setElement(false));

					BlockSetTransformer w4 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w4.setTreeAdaptor(adaptor); w4.currentRuleName = "r"; w4.setBacktrackingLevel(bt);
					assertNotNull(w4.elementOption());

					BlockSetTransformer w5 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w5.setTreeAdaptor(adaptor); w5.currentRuleName = "r"; w5.setBacktrackingLevel(bt);
					assertNotNull(w5.elementOptions());

					BlockSetTransformer w6 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w6.setTreeAdaptor(adaptor); w6.currentRuleName = "r"; w6.setBacktrackingLevel(bt);
					assertNotNull(w6.ebnfSuffix());

					BlockSetTransformer w7 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w7.setTreeAdaptor(adaptor); w7.currentRuleName = "r"; w7.setBacktrackingLevel(bt);
					assertNotNull(w7.ebnfBlockSet());

					BlockSetTransformer w8 = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, inp), g);
					w8.setTreeAdaptor(adaptor); w8.currentRuleName = "r"; w8.setBacktrackingLevel(bt);
					assertNotNull(w8.setAlt());
				}
			}

			// Cover L359-361 (empty ebnfBlockSet)
			GrammarAST optEmptyBlk = node(ANTLRParser.OPTIONAL, "?");
			optEmptyBlk.addChild(new BlockAST(ANTLRParser.BLOCK));
			BlockSetTransformer wEmptyEbnf = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, optEmptyBlk), g);
			wEmptyEbnf.setTreeAdaptor(adaptor); wEmptyEbnf.currentRuleName = "r";
			assertNotNull(wEmptyEbnf.ebnfBlockSet());
		}
		finally {
			System.setErr(origErr);
		}
	}

	@Test
	public void testLeftRecursiveRuleWalkerBacktrackingMismatchAndRecovery() throws Exception {
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// Valid full rec_rule with modifier (PUBLIC/PRIVATE/PROTECTED), ARG_ACTION, RETURNS, LOCALS, OPTIONS, AT action
		for (int mod : new int[] { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED }) {
			org.antlr.v4.tool.ast.RuleAST fullRec = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
			fullRec.addChild(node(ANTLRParser.RULE_REF, "e"));
			fullRec.addChild(node(mod, "mod"));
			GrammarAST rets = node(ANTLRParser.RETURNS, "returns");
			rets.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int v")));
			fullRec.addChild(rets);
			GrammarAST locs = node(ANTLRParser.LOCALS, "locals");
			locs.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l")));
			fullRec.addChild(locs);
			GrammarAST opts = node(ANTLRParser.OPTIONS, "OPTIONS");
			GrammarAST optAssign = node(ANTLRParser.ASSIGN, "=");
			optAssign.addChild(node(ANTLRParser.ID, "k"));
			optAssign.addChild(node(ANTLRParser.INT, "1"));
			opts.addChild(optAssign);
			fullRec.addChild(opts);
			GrammarAST atAct = node(ANTLRParser.AT, "@");
			atAct.addChild(node(ANTLRParser.ID, "init"));
			atAct.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
			fullRec.addChild(atAct);
			BlockAST rb = new BlockAST(ANTLRParser.BLOCK);
			AltAST altBin = new AltAST(ANTLRParser.ALT);
			altBin.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
			altBin.addChild(term(ANTLRParser.STRING_LITERAL, "'+'"));
			altBin.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
			AltAST altPrim = new AltAST(ANTLRParser.ALT);
			altPrim.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
			rb.addChild(altBin);
			rb.addChild(altPrim);
			fullRec.addChild(rb);
			LeftRecursiveRuleWalker wFull = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, fullRec));
			assertTrue(wFull.rec_rule());
			assertEquals(0, wFull.getNumberOfSyntaxErrors());
		}

		// Malformed & edge AST shapes triggering LA(2)/LA(3) NoViableAltException (at bt=0)
		// and state.failed=true short-circuits (at bt=1) across every rule of LeftRecursiveRuleWalker.
		GrammarAST badColon = node(ANTLRParser.COLON, ":");
		GrammarAST badAssign = node(ANTLRParser.ASSIGN, "=");
		badAssign.addChild(node(ANTLRParser.ID, "x"));
		badAssign.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badPlusAssign = node(ANTLRParser.PLUS_ASSIGN, "+=");
		badPlusAssign.addChild(node(ANTLRParser.ID, "x"));
		badPlusAssign.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badTokChild = term(ANTLRParser.TOKEN_REF, "ID");
		badTokChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badStrChild = term(ANTLRParser.STRING_LITERAL, "'a'");
		badStrChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badRuleChild = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e"));
		badRuleChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badWildChild = node(ANTLRParser.WILDCARD, ".");
		badWildChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badActChild = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		badActChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badPredChild = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		badPredChild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badDot = node(ANTLRParser.DOT, ".");
		badDot.addChild(node(ANTLRParser.ID, "G"));
		badDot.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badNot = node(ANTLRParser.NOT, "~");
		badNot.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badAlt = new AltAST(ANTLRParser.ALT);
		badAlt.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badBlk = new BlockAST(ANTLRParser.BLOCK);
		badBlk.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST assignStrOpt = node(ANTLRParser.ASSIGN, "=");
		assignStrOpt.addChild(node(ANTLRParser.ID, "x"));
		assignStrOpt.addChild(badStrChild);
		GrammarAST assignTokOpt = node(ANTLRParser.ASSIGN, "=");
		assignTokOpt.addChild(node(ANTLRParser.ID, "x"));
		assignTokOpt.addChild(badTokChild);

		// Valid setElement / epsilonElement / elementOption / ruleModifier forms
		GrammarAST validSetElemRange = node(ANTLRParser.RANGE, "..");
		validSetElemRange.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		validSetElemRange.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		GrammarAST actWithOpts = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		actWithOpts.addChild(elemOptsAll());
		GrammarAST predWithOpts = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		predWithOpts.addChild(elemOptsAll());
		GrammarAST ruleWithArgOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		ruleWithArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		ruleWithArgOpt.addChild(elemOptsAll());
		GrammarAST dotRule = node(ANTLRParser.DOT, ".");
		dotRule.addChild(node(ANTLRParser.ID, "Imp"));
		dotRule.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub")));
		GrammarAST dotStr = node(ANTLRParser.DOT, ".");
		dotStr.addChild(node(ANTLRParser.ID, "Imp"));
		dotStr.addChild(term(ANTLRParser.STRING_LITERAL, "'x'"));
		GrammarAST epsNode = node(ANTLRParser.EPSILON, "EPSILON");

		// Valid calls first (bt=0): actWithOpts/predWithOpts/epsNode directly; bare ACTION/SEMPRED inside AltAST
		for (GrammarAST ve : new GrammarAST[] { actWithOpts, predWithOpts, epsNode }) {
			LeftRecursiveRuleWalker w = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, ve));
			w.epsilonElement();
			assertEquals(0, w.getNumberOfSyntaxErrors());
		}
		AltAST altWithBareEps = new AltAST(ANTLRParser.ALT);
		altWithBareEps.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		altWithBareEps.addChild(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?")));
		LeftRecursiveRuleWalker wBareEps = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, altWithBareEps));
		wBareEps.alternative();
		assertEquals(0, wBareEps.getNumberOfSyntaxErrors());

		for (GrammarAST va : new GrammarAST[] { ruleWithArgOpt, dotRule, dotStr }) {
			LeftRecursiveRuleWalker w = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, va));
			w.atom();
			assertEquals(0, w.getNumberOfSyntaxErrors());
		}
		GrammarAST validSet = node(ANTLRParser.SET, "SET");
		validSet.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		validSet.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		TerminalAST tokWithOpts = term(ANTLRParser.TOKEN_REF, "ID");
		tokWithOpts.addChild(elemOptsAll());
		TerminalAST strWithOpts = term(ANTLRParser.STRING_LITERAL, "'b'");
		strWithOpts.addChild(elemOptsAll());
		validSet.addChild(tokWithOpts);
		validSet.addChild(strWithOpts);
		LeftRecursiveRuleWalker wSet = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, validSet));
		wSet.element();
		assertEquals(0, wSet.getNumberOfSyntaxErrors());

		// Mismatch / backtracking paths across every rule (include bare ACTION/SEMPRED & RANGE for NoViableAlt)
		GrammarAST[] badTrees = new GrammarAST[] {
			badColon, badAssign, badPlusAssign, badTokChild, badStrChild, badRuleChild,
			badWildChild, badActChild, badPredChild, badDot, badNot, badAlt, badBlk,
			assignStrOpt, assignTokOpt, validSetElemRange,
			new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")),
			new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"))
		};

		int failures = 0;
		for (int bt = 0; bt <= 1; bt++) {
			for (GrammarAST bad : badTrees) {
				for (int ruleIdx = 0; ruleIdx < 16; ruleIdx++) {
					LeftRecursiveRuleWalker w = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, bad));
					w.setBacktrackingLevel(bt);
					try {
						switch (ruleIdx) {
							case 0: w.rec_rule(); break;
							case 1: w.ruleModifier(); break;
							case 2: w.ruleBlock(); break;
							case 3: w.outerAlternative(); break;
							case 4: w.binary(); break;
							case 5: w.prefix(); break;
							case 6: w.suffix(); break;
							case 7: w.nonLeftRecur(); break;
							case 8: w.recurse(); break;
							case 9: w.token(); break;
							case 10: w.elementOptions(); break;
							case 11: w.elementOption(); break;
							case 12: w.alternative(); break;
							case 13: w.element(); break;
							case 14: w.epsilonElement(); break;
							case 15: w.atom(); break;
							default: break;
						}
						if (bt == 1 && w.failed()) {
							failures++;
						}
					}
					catch (RecognitionException expected) {
						failures++;
					}
				}
			}
		}
		assertTrue("Expected backtracking/recognition failures across malformed trees: " + failures, failures > 100);

		// Also cover ebnf, block, setElement mismatches
		int subFailures = 0;
		for (int bt = 0; bt <= 1; bt++) {
			for (GrammarAST bad : new GrammarAST[] { badColon, badBlk, badAlt, badNot }) {
				for (int k = 0; k < 3; k++) {
					LeftRecursiveRuleWalker w = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, bad));
					w.setBacktrackingLevel(bt);
					try {
						if (k == 0) w.ebnf();
						else if (k == 1) w.block();
						else w.setElement();
						if (bt == 1 && w.failed()) subFailures++;
					}
					catch (RecognitionException expected) {
						subFailures++;
					}
				}
			}
		}
		assertTrue(subFailures > 10);

		// Truncated/corrupted valid prefixes at backtracking=1 cover deep `if (state.failed) return;` branches
		// inside LeftRecursiveRuleWalker (rec_rule, ruleBlock, outerAlternative, binary, prefix, suffix, element, block, atom, token, elementOption)
		// and BlockSetTransformer (topdown, blockSet, setElement, elementOptions, elementOption).
		GrammarAST rBadRet = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		rBadRet.addChild(node(ANTLRParser.RULE_REF, "e"));
		GrammarAST badRet = node(ANTLRParser.RETURNS, "returns");
		badRet.addChild(node(ANTLRParser.COLON, ":"));
		rBadRet.addChild(badRet);

		GrammarAST rBadLoc = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		rBadLoc.addChild(node(ANTLRParser.RULE_REF, "e"));
		GrammarAST badLoc = node(ANTLRParser.LOCALS, "locals");
		badLoc.addChild(node(ANTLRParser.COLON, ":"));
		rBadLoc.addChild(badLoc);

		GrammarAST rBadAt = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		rBadAt.addChild(node(ANTLRParser.RULE_REF, "e"));
		GrammarAST badAt = node(ANTLRParser.AT, "@");
		badAt.addChild(node(ANTLRParser.ID, "init"));
		badAt.addChild(node(ANTLRParser.COLON, ":"));
		rBadAt.addChild(badAt);

		GrammarAST rBadMod = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		rBadMod.addChild(node(ANTLRParser.RULE_REF, "e"));
		rBadMod.addChild(node(ANTLRParser.PUBLIC, "public"));
		rBadMod.addChild(node(ANTLRParser.COLON, ":"));

		GrammarAST rBadBlk = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		rBadBlk.addChild(node(ANTLRParser.RULE_REF, "e"));
		BlockAST rbBad = new BlockAST(ANTLRParser.BLOCK);
		rbBad.addChild(badAlt.dupTree());
		rBadBlk.addChild(rbBad);

		GrammarAST altRecMidFail = new AltAST(ANTLRParser.ALT);
		altRecMidFail.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		altRecMidFail.addChild(term(ANTLRParser.STRING_LITERAL, "'+'"));
		altRecMidFail.addChild(node(ANTLRParser.COLON, ":"));

		GrammarAST altPrefMidFail = new AltAST(ANTLRParser.ALT);
		altPrefMidFail.addChild(term(ANTLRParser.STRING_LITERAL, "'-'"));
		altPrefMidFail.addChild(node(ANTLRParser.COLON, ":"));

		GrammarAST altOptMidFail = new AltAST(ANTLRParser.ALT);
		GrammarAST badEo = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST badEoAss = node(ANTLRParser.ASSIGN, "=");
		badEoAss.addChild(node(ANTLRParser.ID, "k"));
		badEoAss.addChild(node(ANTLRParser.COLON, ":"));
		badEo.addChild(badEoAss);
		altOptMidFail.addChild(badEo);
		altOptMidFail.addChild(term(ANTLRParser.TOKEN_REF, "ID"));

		GrammarAST optBlkBad = node(ANTLRParser.OPTIONAL, "?");
		optBlkBad.addChild(rbBad.dupTree());
		GrammarAST starBlkBad = node(ANTLRParser.CLOSURE, "*");
		starBlkBad.addChild(rbBad.dupTree());
		GrammarAST plusBlkBad = node(ANTLRParser.POSITIVE_CLOSURE, "+");
		plusBlkBad.addChild(rbBad.dupTree());
		GrammarAST setBad = node(ANTLRParser.SET, "SET");
		setBad.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST notSetBad = node(ANTLRParser.NOT, "~");
		notSetBad.addChild(setBad.dupTree());
		GrammarAST rangeBad = node(ANTLRParser.RANGE, "..");
		rangeBad.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rangeBad.addChild(node(ANTLRParser.COLON, ":"));

		GrammarAST[] prefixCorrupted = new GrammarAST[] {
			rBadRet, rBadLoc, rBadAt, rBadMod, rBadBlk,
			altRecMidFail, altPrefMidFail, altOptMidFail,
			optBlkBad, starBlkBad, plusBlkBad, setBad, notSetBad, rangeBad, badEo, badEoAss
		};
		int bt1MidFails = 0;
		for (GrammarAST tree : prefixCorrupted) {
			for (int rIdx = 0; rIdx < 16; rIdx++) {
				LeftRecursiveRuleWalker w = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, tree));
				w.setBacktrackingLevel(1);
				try {
					switch (rIdx) {
						case 0: w.rec_rule(); break;
						case 1: w.ruleBlock(); break;
						case 2: w.outerAlternative(); break;
						case 3: w.binary(); break;
						case 4: w.prefix(); break;
						case 5: w.suffix(); break;
						case 6: w.nonLeftRecur(); break;
						case 7: w.alternative(); break;
						case 8: w.element(); break;
						case 9: w.ebnf(); break;
						case 10: w.block(); break;
						case 11: w.atom(); break;
						case 12: w.token(); break;
						case 13: w.elementOptions(); break;
						case 14: w.elementOption(); break;
						case 15: w.setElement(); break;
						default: break;
					}
					if (w.failed()) bt1MidFails++;
				}
				catch (RecognitionException expected) {
					bt1MidFails++;
				}
			}
		}
		assertTrue("Expected bt=1 mid-rule failures in LeftRecursiveRuleWalker: " + bt1MidFails, bt1MidFails >= 80);

		// Same truncated-prefix bt=1 sweep for BlockSetTransformer (topdown, blockSet, ebnfBlockSet, setAlt, setElement, elementOptions, elementOption)
		Grammar gBst = new Grammar("grammar BstMid; r : 'a' | 'b' ; ID : 'x' ;", new SilentListener());
		GrammarAST ruleTokBad = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		ruleTokBad.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		ruleTokBad.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST ruleParBad = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		ruleParBad.addChild(node(ANTLRParser.RULE_REF, "r"));
		ruleParBad.addChild(node(ANTLRParser.COLON, ":"));
		BlockAST blk2MidFail = new BlockAST(ANTLRParser.BLOCK);
		AltAST goodAlt = new AltAST(ANTLRParser.ALT);
		goodAlt.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		blk2MidFail.addChild(goodAlt);
		blk2MidFail.addChild(altOptMidFail.dupTree());
		GrammarAST optSetMidFail = node(ANTLRParser.OPTIONAL, "?");
		optSetMidFail.addChild(blk2MidFail.dupTree());
		GrammarAST[] bstCorrupted = new GrammarAST[] {
			ruleTokBad, ruleParBad, blk2MidFail, optSetMidFail, altOptMidFail, badEo, badEoAss, rangeBad
		};
		int bstMidFails = 0;
		for (GrammarAST tree : bstCorrupted) {
			for (int k = 0; k < 7; k++) {
				BlockSetTransformer w = new BlockSetTransformer(new CommonTreeNodeStream(adaptor, tree), gBst);
				w.setTreeAdaptor(adaptor);
				w.currentRuleName = "r";
				w.setBacktrackingLevel(1);
				if (k == 0) w.topdown();
				else if (k == 1) w.blockSet();
				else if (k == 2) w.ebnfBlockSet();
				else if (k == 3) w.setAlt();
				else if (k == 4) w.setElement(true);
				else if (k == 5) w.elementOptions();
				else w.elementOption();
				if (w.failed()) bstMidFails++;
			}
		}
		assertTrue("Expected bt=1 mid-rule failures in BlockSetTransformer: " + bstMidFails, bstMidFails >= 20);
	}

	@Test
	public void testActionSplitterAllSynpredsNearMissesAndBacktrackingGuards() throws Exception {
		// Near-miss token prefixes exercising every synpred1..7 failure & backtrack inside ActionSplitter.mTokens()
		String[] nearMissInputs = new String[] {
			"/",
			"/*",
			"/* a * b */",
			"// line without newline",
			"// line with cr\r",
			"// line with nl\n",
			"$",
			"$9",
			"$x",
			"$x.",
			"$x.y",
			"$x.y(",
			"$x:",
			"$x::",
			"$x::y",
			"$x::y=",
			"$x::y = 1;",
			"$x=",
			"$x==",
			"$x = 1;",
			"$x = a(1,2);",
			"\\$",
			"\\q",
			"plain text with $a, $b.c, $d = 1;, $S::e, $S::f = 2; // end\n /* c */"
		};
		for (String inp : nearMissInputs) {
			RecordingSplitterListener l = new RecordingSplitterListener();
			ActionSplitter sp = new ActionSplitter(new ANTLRStringStream(inp), l);
			List<Token> toks = sp.getActionTokens();
			assertNotNull(toks);
			assertFalse("Expected at least one event or token for: " + inp, l.events.isEmpty() && toks.isEmpty());
		}
		// Lone trailing backslash at EOF is skipped by filter=true without matching TEXT
		RecordingSplitterListener bsListener = new RecordingSplitterListener();
		ActionSplitter loneBs = new ActionSplitter(new ANTLRStringStream("\\"), bsListener);
		assertTrue(loneBs.getActionTokens().isEmpty());
		assertTrue(bsListener.events.isEmpty());

		// Direct rule calls with state.backtracking = 1 to cover every backtracking > 0 early-return branch
		String[][] bt1Failures = new String[][] {
			{ "COMMENT", "x" },
			{ "COMMENT", "/* unclosed *" },
			{ "LINE_COMMENT", "x" },
			{ "LINE_COMMENT", "//eof" },
			{ "SET_NONLOCAL_ATTR", "$x" },
			{ "NONLOCAL_ATTR", "$x" },
			{ "QUALIFIED_ATTR", "$x" },
			{ "SET_ATTR", "$x" },
			{ "ATTR", "x" },
			{ "TEXT", "$x" },
			{ "TEXT", "\\$" },
			{ "ID", "9" },
			{ "ATTR_VALUE_EXPR", ";end" },
			{ "WS", "x" }
		};
		int bt1FailedCount = 0;
		for (String[] pair : bt1Failures) {
			ActionSplitter sp = new ActionSplitter(new ANTLRStringStream(pair[1]), new RecordingSplitterListener());
			sp.setBacktrackingLevel(1);
			if ("COMMENT".equals(pair[0])) sp.mCOMMENT();
			else if ("LINE_COMMENT".equals(pair[0])) sp.mLINE_COMMENT();
			else if ("SET_NONLOCAL_ATTR".equals(pair[0])) sp.mSET_NONLOCAL_ATTR();
			else if ("NONLOCAL_ATTR".equals(pair[0])) sp.mNONLOCAL_ATTR();
			else if ("QUALIFIED_ATTR".equals(pair[0])) sp.mQUALIFIED_ATTR();
			else if ("SET_ATTR".equals(pair[0])) sp.mSET_ATTR();
			else if ("ATTR".equals(pair[0])) sp.mATTR();
			else if ("TEXT".equals(pair[0])) sp.mTEXT();
			else if ("ID".equals(pair[0])) sp.mID();
			else if ("ATTR_VALUE_EXPR".equals(pair[0])) sp.mATTR_VALUE_EXPR();
			else if ("WS".equals(pair[0])) sp.mWS();
			if (sp.failed()) {
				bt1FailedCount++;
			}
		}
		assertTrue("Expected state.failed on bt=1 mismatches, got " + bt1FailedCount, bt1FailedCount >= 12);

		// Also cover mTEXT on "\\" (trailing backslash at EOF) and mLINE_COMMENT with \r\n
		ActionSplitter lineCrLf = new ActionSplitter(new ANTLRStringStream("// hi\r\n"), new RecordingSplitterListener());
		lineCrLf.mLINE_COMMENT();
		assertEquals(7, lineCrLf.getCharIndex());
	}
}
