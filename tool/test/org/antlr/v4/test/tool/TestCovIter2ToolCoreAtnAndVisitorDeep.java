/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and recovery coverage tests for legacy ANTLR 3 tree walkers
 * {@link ATNBuilder} and {@link GrammarTreeVisitor}.
 */
public class TestCovIter2ToolCoreAtnAndVisitorDeep {

	private static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static GrammarAST elemOpts() {
		GrammarAST eo = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST a = node(ANTLRParser.ASSIGN, "=");
		a.addChild(node(ANTLRParser.ID, "assoc"));
		a.addChild(node(ANTLRParser.ID, "right"));
		eo.addChild(a);
		return eo;
	}

	@Test
	public void testATNBuilderValidRareFormsAndDeepDecisionRecovery() throws Exception {
		Grammar g = new Grammar(
			"grammar AtnDeep;\n" +
			"r : sub[1] ID 'a' ;\n" +
			"sub[int x] : ID ;\n" +
			"ID : [a-z]+ ;\n",
			new SilentListener());
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		LexerGrammar lg = new LexerGrammar("lexer grammar AtnLexDeep; A : 'a'..'z' ;", new SilentListener());
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);

		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// 1. Valid rarely-hit ATNBuilder branches:
		//    - atom -> range (L1540-1545, L1860)
		GrammarAST rng = node(ANTLRParser.RANGE, "..");
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		ATNBuilder bRng = new ATNBuilder(new CommonTreeNodeStream(adaptor, rng), lf);
		assertNotNull(bRng.atom());
		assertEquals(0, bRng.getNumberOfSyntaxErrors());

		//    - ruleref with (RULE_REF ARG_ACTION elementOptions), (RULE_REF ARG_ACTION), (RULE_REF elementOptions) (L1686-1693)
		RuleRefAST rrArgOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rrArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		rrArgOpt.addChild(elemOpts());
		ATNBuilder bRr1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, rrArgOpt), pf);
		assertNotNull(bRr1.ruleref());
		assertEquals(0, bRr1.getNumberOfSyntaxErrors());

		RuleRefAST rrArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rrArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		ATNBuilder bRr2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, rrArg), pf);
		assertNotNull(bRr2.ruleref());
		assertEquals(0, bRr2.getNumberOfSyntaxErrors());

		RuleRefAST rrOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rrOpt.addChild(elemOpts());
		ATNBuilder bRr3 = new ATNBuilder(new CommonTreeNodeStream(adaptor, rrOpt), pf);
		assertNotNull(bRr3.ruleref());
		assertEquals(0, bRr3.getNumberOfSyntaxErrors());

		//    - terminal with (TOKEN_REF elementOptions), (STRING_LITERAL elementOptions), and bare forms (L1922-1923)
		TerminalAST tokWithOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokWithOpt.addChild(elemOpts());
		ATNBuilder bTerm1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, tokWithOpt), pf);
		assertNotNull(bTerm1.terminal());
		assertEquals(0, bTerm1.getNumberOfSyntaxErrors());

		TerminalAST strWithOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		strWithOpt.addChild(elemOpts());
		ATNBuilder bTerm2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, strWithOpt), pf);
		assertNotNull(bTerm2.terminal());
		assertEquals(0, bTerm2.getNumberOfSyntaxErrors());

		//    - DOT with terminal (STRING_LITERAL & TOKEN_REF) and DOT with ruleref
		GrammarAST dotTok = node(ANTLRParser.DOT, ".");
		dotTok.addChild(node(ANTLRParser.ID, "Imp"));
		dotTok.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		ATNBuilder bDot1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, dotTok), pf);
		assertNotNull(bDot1.atom());
		assertEquals(0, bDot1.getNumberOfSyntaxErrors());

		GrammarAST dotRule = node(ANTLRParser.DOT, ".");
		dotRule.addChild(node(ANTLRParser.ID, "Imp"));
		dotRule.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub")));
		ATNBuilder bDot2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, dotRule), pf);
		assertNotNull(bDot2.atom());
		assertEquals(0, bDot2.getNumberOfSyntaxErrors());

		// 2. Deep LA(2)/LA(3) NoViableAltException recovery in ATNBuilder: valid root node with unexpected child!
		GrammarAST badAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		badAct.addChild(node(ANTLRParser.COLON, ":"));
		PredAST badPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		badPred.addChild(node(ANTLRParser.COLON, ":"));
		g.sempreds.put(badPred, 0);
		GrammarAST badRr = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		badRr.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badRrArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		badRrArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		badRrArg.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badTok = term(ANTLRParser.TOKEN_REF, "ID");
		badTok.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badStr = term(ANTLRParser.STRING_LITERAL, "'a'");
		badStr.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badWild = node(ANTLRParser.WILDCARD, ".");
		badWild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badDot = node(ANTLRParser.DOT, ".");
		badDot.addChild(node(ANTLRParser.ID, "Imp"));
		badDot.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badAssign = node(ANTLRParser.ASSIGN, "=");
		badAssign.addChild(node(ANTLRParser.ID, "k"));
		badAssign.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badAlt = new AltAST(ANTLRParser.ALT);
		badAlt.addChild(elemOpts());
		badAlt.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badLexCmd = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		badLexCmd.addChild(node(ANTLRParser.ID, "mode"));
		badLexCmd.addChild(node(ANTLRParser.COLON, ":"));

		PrintStream origErr = System.err;
		int errCount = 0;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));

			ATNBuilder w1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badAct), pf);
			w1.element(); errCount += w1.getNumberOfSyntaxErrors();

			ATNBuilder w2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badPred), pf);
			w2.element(); errCount += w2.getNumberOfSyntaxErrors();

			ATNBuilder w3 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badRr), pf);
			w3.ruleref(); errCount += w3.getNumberOfSyntaxErrors();

			ATNBuilder w4 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badRrArg), pf);
			w4.ruleref(); errCount += w4.getNumberOfSyntaxErrors();

			ATNBuilder w5 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badTok), pf);
			w5.terminal(); errCount += w5.getNumberOfSyntaxErrors();

			ATNBuilder w6 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badStr), pf);
			w6.terminal(); errCount += w6.getNumberOfSyntaxErrors();

			ATNBuilder w7 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badWild), pf);
			w7.atom(); errCount += w7.getNumberOfSyntaxErrors();

			ATNBuilder w8 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badDot), pf);
			w8.atom(); errCount += w8.getNumberOfSyntaxErrors();

			ATNBuilder w9 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badAssign), pf);
			w9.elementOption(); errCount += w9.getNumberOfSyntaxErrors();

			ATNBuilder w10 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badAlt), pf);
			w10.alternative(); errCount += w10.getNumberOfSyntaxErrors();

			ATNBuilder w11 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badLexCmd), lf);
			w11.lexerCommand(); errCount += w11.getNumberOfSyntaxErrors();

			// Also test badRr/badTok/badStr directly through atom() and astOperand()
			ATNBuilder w12 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badRr), pf);
			w12.atom(); errCount += w12.getNumberOfSyntaxErrors();

			ATNBuilder w13 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badTok), pf);
			w13.astOperand(); errCount += w13.getNumberOfSyntaxErrors();

			ATNBuilder w14 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badStr), pf);
			w14.astOperand(); errCount += w14.getNumberOfSyntaxErrors();

			// L180-184: dummy() recovery; L282-283 & L531-532: empty BLOCK EarlyExitException; L782-813: bad LEXER_ALT_ACTION
			ATNBuilder wDummy = new ATNBuilder(new CommonTreeNodeStream(adaptor, node(ANTLRParser.COLON, ":")), pf);
			wDummy.dummy(); errCount += wDummy.getNumberOfSyntaxErrors();

			BlockAST emptyBlk = new BlockAST(ANTLRParser.BLOCK);
			ATNBuilder wEmptyRb = new ATNBuilder(new CommonTreeNodeStream(adaptor, emptyBlk), pf);
			wEmptyRb.ruleBlock(null); errCount += wEmptyRb.getNumberOfSyntaxErrors();

			ATNBuilder wEmptyB = new ATNBuilder(new CommonTreeNodeStream(adaptor, emptyBlk), pf);
			wEmptyB.block(null); errCount += wEmptyB.getNumberOfSyntaxErrors();

			GrammarAST badLaa = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
			badLaa.addChild(node(ANTLRParser.COLON, ":"));
			ATNBuilder wBadLaa = new ATNBuilder(new CommonTreeNodeStream(adaptor, badLaa), lf);
			wBadLaa.alternative(); errCount += wBadLaa.getNumberOfSyntaxErrors();
		}
		finally {
			System.setErr(origErr);
		}
		assertTrue("Expected ATNBuilder syntax errors on LA(2)/LA(3) mismatches: " + errCount, errCount >= 10);
	}

	@Test
	public void testGrammarTreeVisitorValidRareShapesAndDeepDecisionRecovery() throws Exception {
		final List<String> log = new ArrayList<String>();
		GrammarTreeVisitor v = new GrammarTreeVisitor() {
			@Override public void actionInAlt(ActionAST action) { log.add("act"); }
			@Override public void tokenRef(TerminalAST ref) { log.add("tr:" + ref.getText()); }
			@Override public void stringRef(TerminalAST ref) { log.add("sr:" + ref.getText()); }
			@Override public void ruleRef(GrammarAST ref, ActionAST arg) { log.add("rr:" + ref.getText()); }
			@Override public void elementOption(org.antlr.v4.tool.ast.GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) {
				log.add("eopt:" + ID.getText());
			}
		};

		// 1. Valid rarely-hit GrammarTreeVisitor branches:
		//    - alternative: ^(ALT elementOptions EPSILON) (L3320-3328)
		AltAST epsWithOpts = new AltAST(ANTLRParser.ALT);
		epsWithOpts.addChild(elemOpts());
		epsWithOpts.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
		v.visit(epsWithOpts, "alternative");
		assertEquals(0, v.getNumberOfSyntaxErrors());
		assertTrue(log.contains("eopt:assoc"));

		//    - element: ^(ACTION elementOptions) (L3527, L3668-3678)
		ActionAST actWithOpts = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int a; }"));
		actWithOpts.addChild(elemOpts());
		v.visit(actWithOpts, "element");
		assertEquals(0, v.getNumberOfSyntaxErrors());
		assertTrue(log.contains("act"));

		//    - element: ^(NOT ^(BLOCK (ALT 'z'))) (L3585, L3718-3724)
		GrammarAST notBlock = node(ANTLRParser.NOT, "~");
		BlockAST innerBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST innerAlt = new AltAST(ANTLRParser.ALT);
		innerAlt.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		innerBlk.addChild(innerAlt);
		notBlock.addChild(innerBlk);
		v.visit(notBlock, "element");
		assertEquals(0, v.getNumberOfSyntaxErrors());
		assertTrue(log.contains("sr:'z'"));

		//    - atom: ^(DOT ID terminal) (L4285-4291)
		GrammarAST dotTok = node(ANTLRParser.DOT, ".");
		dotTok.addChild(node(ANTLRParser.ID, "Imp"));
		dotTok.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		v.visit(dotTok, "atom");
		assertEquals(0, v.getNumberOfSyntaxErrors());
		assertTrue(log.contains("tr:ID"));

		GrammarAST dotStr = node(ANTLRParser.DOT, ".");
		dotStr.addChild(node(ANTLRParser.ID, "Imp"));
		dotStr.addChild(term(ANTLRParser.STRING_LITERAL, "'q'"));
		v.visit(dotStr, "atom");
		assertEquals(0, v.getNumberOfSyntaxErrors());
		assertTrue(log.contains("sr:'q'"));

		//    - actionElement with options on ACTION & SEMPRED
		PredAST predWithOpts = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		predWithOpts.addChild(elemOpts());
		v.visit(actWithOpts, "actionElement");
		v.visit(predWithOpts, "actionElement");
		assertEquals(0, v.getNumberOfSyntaxErrors());

		//    - ruleModifier: PUBLIC, PRIVATE, PROTECTED, FRAGMENT
		for (int mod : new int[] { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED, ANTLRParser.FRAGMENT }) {
			v.visit(node(mod, "mod"), "ruleModifier");
		}
		assertEquals(0, v.getNumberOfSyntaxErrors());

		// 2. Deep LA(2)/LA(3) NoViableAltException recovery across GrammarTreeVisitor rules
		GrammarAST badAt = node(ANTLRParser.AT, "@");
		badAt.addChild(node(ANTLRParser.ID, "a"));
		badAt.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badAct = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		badAct.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
		badPred.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badTok = term(ANTLRParser.TOKEN_REF, "ID");
		badTok.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badStr = term(ANTLRParser.STRING_LITERAL, "'a'");
		badStr.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badRr = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		badRr.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badRrArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		badRrArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		badRrArg.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badWild = node(ANTLRParser.WILDCARD, ".");
		badWild.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badDot = node(ANTLRParser.DOT, ".");
		badDot.addChild(node(ANTLRParser.ID, "Imp"));
		badDot.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badAssign = node(ANTLRParser.ASSIGN, "=");
		badAssign.addChild(node(ANTLRParser.ID, "k"));
		badAssign.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badNot = node(ANTLRParser.NOT, "~");
		badNot.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badLexAltAct = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
		badLexAltAct.addChild(node(ANTLRParser.COLON, ":"));
		GrammarAST badLexCmd = node(ANTLRParser.LEXER_ACTION_CALL, "LAC");
		badLexCmd.addChild(node(ANTLRParser.ID, "mode"));
		badLexCmd.addChild(node(ANTLRParser.COLON, ":"));

		PrintStream origErr = System.err;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			GrammarTreeVisitor errV = new GrammarTreeVisitor();
			errV.visit(badAt, "action");
			errV.visit(badAct, "actionElement");
			errV.visit(badPred, "actionElement");
			errV.visit(badAct, "element");
			errV.visit(badPred, "element");
			errV.visit(badNot, "element");
			errV.visit(badTok, "element");
			errV.visit(badStr, "element");
			errV.visit(badRr, "element");
			errV.visit(badWild, "element");
			errV.visit(badDot, "element");
			errV.visit(badTok, "lexerAtom");
			errV.visit(badStr, "lexerAtom");
			errV.visit(badWild, "lexerAtom");
			errV.visit(badNot, "lexerAtom");
			errV.visit(badTok, "atom");
			errV.visit(badStr, "atom");
			errV.visit(badRr, "atom");
			errV.visit(badWild, "atom");
			errV.visit(badDot, "atom");
			errV.visit(badRr, "ruleref");
			errV.visit(badRrArg, "ruleref");
			errV.visit(badTok, "terminal");
			errV.visit(badStr, "terminal");
			errV.visit(badAssign, "elementOption");
			errV.visit(badLexAltAct, "lexerAlternative");
			errV.visit(badLexCmd, "lexerCommand");
			errV.visit(badAssign, "labeledElement");
			errV.visit(badAssign, "labeledLexerElement");
			errV.visit(badTok, "astOperand");
			errV.visit(badStr, "astOperand");
			errV.visit(badNot, "astOperand");
			assertTrue("Expected GrammarTreeVisitor LA(2)/LA(3) syntax errors", errV.getNumberOfSyntaxErrors() >= 15);
		}
		finally {
			System.setErr(origErr);
		}
	}
}
