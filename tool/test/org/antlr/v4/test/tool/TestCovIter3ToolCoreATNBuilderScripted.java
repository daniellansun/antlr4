/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.GrammarASTAdaptor;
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

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Scripted {@link CommonTreeNodeStream} tests driving {@link ATNBuilder}
 * across all {@code LA(2)}/{@code LA(3)}/{@code LA(4)} lookahead recovery,
 * early-exit, and follow-set disjunction branches with quiet error capture.
 */
public class TestCovIter3ToolCoreATNBuilderScripted {

	private static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	private static final class ScriptedTreeNodeStream extends CommonTreeNodeStream {
		private final Object[] scriptedNodes;
		private int nextIdx;

		ScriptedTreeNodeStream(Object... nodes) {
			super(new GrammarASTAdaptor(), new GrammarAST(new CommonToken(Token.INVALID_TOKEN_TYPE, "ROOT")));
			this.eof = new GrammarAST(new CommonToken(Token.EOF, "EOF"));
			this.scriptedNodes = nodes;
			this.nextIdx = 0;
		}

		@Override
		public boolean isEOF(Object o) {
			return o == eof || (o instanceof GrammarAST && ((GrammarAST) o).getType() == Token.EOF);
		}

		@Override
		public Object nextElement() {
			if (nextIdx < scriptedNodes.length) {
				Object next = scriptedNodes[nextIdx++];
				return isEOF(next) ? eof : next;
			}
			return eof;
		}
	}

	private static final class QuietATNBuilder extends ATNBuilder {
		final List<String> errors = new ArrayList<String>();

		QuietATNBuilder(TreeNodeStream input, ATNFactory factory) {
			super(input, factory);
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}

	private interface BuilderCall {
		void call(QuietATNBuilder b) throws RecognitionException;
	}

	private static void assertRecovery(ATNFactory f, BuilderCall call, Object... nodes) throws Exception {
		QuietATNBuilder b = new QuietATNBuilder(new ScriptedTreeNodeStream(nodes), f);
		call.call(b);
		assertFalse("Expected recognition error to be recorded", b.errors.isEmpty());
	}

	private static GrammarAST tok(int type) {
		return new GrammarAST(new CommonToken(type, "T" + type));
	}

	private static GrammarAST down() {
		return new GrammarAST(new CommonToken(Token.DOWN, "DOWN"));
	}

	private static GrammarAST up() {
		return new GrammarAST(new CommonToken(Token.UP, "UP"));
	}

	private static GrammarAST eof() {
		return new GrammarAST(new CommonToken(Token.EOF, "EOF"));
	}

	@Test
	public void testATNBuilderLookaheadEarlyExitAndValidRareDecisionPaths() throws Exception {
		Tool tool = new Tool();
		tool.addListener(new SilentListener());
		Grammar g = new Grammar(
			"grammar AtnScr;\n" +
			"r : sub[1] ID 'a' . ;\n" +
			"sub[int x] : ID ;\n" +
			"ID : [a-z]+ ;\n",
			new SilentListener());
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		PredAST pred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		g.sempreds.put(pred, 0);
		ActionAST act = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int a; }"));
		RuleRefAST subRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		TerminalAST idTok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		TerminalAST aStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST wc = new GrammarAST(new CommonToken(ANTLRParser.WILDCARD, "."));

		// 1. ruleBlock EarlyExitException (L282-283): ^(BLOCK INT)
		assertRecovery(pf, b -> b.ruleBlock(null), new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.INT), up());

		// 2. alternative EarlyExitException (L531-532): ^(ALT INT) & ^(ALT ^(ELEMENT_OPTIONS ID) INT)
		assertRecovery(pf, b -> b.alternative(), new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.alternative(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(),
				tok(ANTLRParser.INT),
			up());

		// 3. element LA(2) NoViableAltException (L782-789 ACTION, L806-813 SEMPRED)
		assertRecovery(pf, b -> b.element(), act.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.element(), pred.dupNode(), tok(ANTLRParser.INT));

		// 4. setElement LA(2) NoViableAltException (L1286-1293 STRING_LITERAL, L1310-1317 TOKEN_REF)
		assertRecovery(pf, b -> b.setElement(), aStr.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.setElement(), idTok.dupNode(), tok(ANTLRParser.INT));

		// 5. atom LA(2)/LA(3) NoViableAltException (L1461-1470 DOT DOWN non-ID, L1477-1484 DOT non-DOWN, L1501-1508 WILDCARD)
		assertRecovery(pf, b -> b.atom(), tok(ANTLRParser.DOT), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.atom(), tok(ANTLRParser.DOT), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.atom(), wc.dupNode(), tok(ANTLRParser.INT));

		// 6. ruleref:
		//    - valid alt23=2: ^(RULE_REF ARG_ACTION) followed by UP (L1691-1693)
		//    - LA(2) non-DOWN/non-follow (L1713-1720)
		//    - LA(3) DOWN ARG_ACTION EOF & DOWN EOF
		QuietATNBuilder bRrArg = new QuietATNBuilder(new ScriptedTreeNodeStream(
			subRef.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), up()), pf);
		assertNotNull(bRrArg.ruleref());
		assertTrue(bRrArg.errors.isEmpty());

		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.ruleref(),
			subRef.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), eof());
		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), down(), eof());

		// 7. terminal:
		//    - valid alt24=4: ^(TOKEN_REF ARG_ACTION) followed by UP (L1922-1923)
		//    - valid alt24=3: ^(TOKEN_REF ARG_ACTION ELEMENT_OPTIONS) (with ACTION..WILDCARD)
		//    - LA(2) STRING_LITERAL non-follow (L1901-1908)
		//    - LA(4) TOKEN_REF DOWN ARG_ACTION EOF (L1927-1936)
		//    - LA(3) TOKEN_REF DOWN EOF (L1946-1955)
		//    - LA(2) TOKEN_REF non-follow (L1965-1972)
		QuietATNBuilder bTermArgOnly = new QuietATNBuilder(new ScriptedTreeNodeStream(
			idTok.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), up()), pf);
		assertNotNull(bTermArgOnly.terminal());
		assertTrue(bTermArgOnly.errors.isEmpty());

		QuietATNBuilder bTermActionChild = new QuietATNBuilder(new ScriptedTreeNodeStream(
			idTok.dupNode(), down(), act.dupNode(), up()), pf);
		assertNotNull(bTermActionChild.terminal());
		assertTrue(bTermActionChild.errors.isEmpty());

		assertRecovery(pf, b -> b.terminal(), aStr.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.terminal(),
			idTok.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), eof());
		assertRecovery(pf, b -> b.terminal(), idTok.dupNode(), down(), eof());
		assertRecovery(pf, b -> b.terminal(), idTok.dupNode(), tok(ANTLRParser.INT));

		// 8. elementOption: ASSIGN DOWN non-ID (L2154-2163) & ASSIGN non-DOWN (L2170-2177)
		assertRecovery(pf, b -> b.elementOption(), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.elementOption(), tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT));

		// 9. LexerATNFactory: LEXER_CHAR_SET in atom/setElement + range + lexerCommands recovery
		LexerGrammar lg = new LexerGrammar("lexer grammar AtnScrLex; A : [a-z] | '0'..'9' ;", new SilentListener());
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);
		assertRecovery(lf, b -> b.lexerCommands(), tok(ANTLRParser.LEXER_ACTION_CALL), down(), tok(ANTLRParser.INT), up());
	}

	@Test
	public void testATNBuilderFollowSetBranchMatrix() throws Exception {
		Grammar g = new Grammar(
			"grammar AtnFoll;\n" +
			"r : sub ID 'a' . ;\n" +
			"sub : ID ;\n" +
			"ID : [a-z]+ ;\n",
			new SilentListener());
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		PredAST pred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		g.sempreds.put(pred, 0);
		ActionAST act = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		RuleRefAST subRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		TerminalAST idTok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		TerminalAST aStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST wc = new GrammarAST(new CommonToken(ANTLRParser.WILDCARD, "."));

		// Sweep every token in ATNBuilder follow sets after ACTION, SEMPRED, WILDCARD, RULE_REF, STRING_LITERAL, TOKEN_REF
		int[] followTokens = new int[] {
			Token.UP,
			ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.LEXER_CHAR_SET,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : followTokens) {
			QuietATNBuilder bAct = new QuietATNBuilder(new ScriptedTreeNodeStream(act.dupNode(), tok(ft)), pf);
			assertNotNull(bAct.element());
			assertTrue("ACTION follow " + ft, bAct.errors.isEmpty());

			QuietATNBuilder bPred = new QuietATNBuilder(new ScriptedTreeNodeStream(pred, tok(ft)), pf);
			assertNotNull(bPred.element());
			assertTrue("SEMPRED follow " + ft, bPred.errors.isEmpty());

			QuietATNBuilder bWc = new QuietATNBuilder(new ScriptedTreeNodeStream(wc.dupNode(), tok(ft)), pf);
			assertNotNull(bWc.atom());
			assertTrue("WILDCARD follow " + ft, bWc.errors.isEmpty());

			QuietATNBuilder bRr = new QuietATNBuilder(new ScriptedTreeNodeStream(subRef.dupNode(), tok(ft)), pf);
			assertNotNull(bRr.ruleref());
			assertTrue("RULE_REF follow " + ft, bRr.errors.isEmpty());

			QuietATNBuilder bStr = new QuietATNBuilder(new ScriptedTreeNodeStream(aStr.dupNode(), tok(ft)), pf);
			assertNotNull(bStr.terminal());
			assertTrue("STRING_LITERAL follow " + ft, bStr.errors.isEmpty());

			QuietATNBuilder bTok = new QuietATNBuilder(new ScriptedTreeNodeStream(idTok.dupNode(), tok(ft)), pf);
			assertNotNull(bTok.terminal());
			assertTrue("TOKEN_REF follow " + ft, bTok.errors.isEmpty());
		}

		// Sweep astOperand & labeledElement branches (ASSIGN/PLUS_ASSIGN with BLOCK vs atom; astOperand with SET/NOT/RANGE/WILDCARD)
		QuietATNBuilder bAstWc = new QuietATNBuilder(new ScriptedTreeNodeStream(wc.dupNode(), up()), pf);
		assertNotNull(bAstWc.astOperand());
		assertTrue(bAstWc.errors.isEmpty());

		QuietATNBuilder bAstNot = new QuietATNBuilder(new ScriptedTreeNodeStream(
			tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), aStr.dupNode(), up(), up(), up()), pf);
		assertNotNull(bAstNot.astOperand());
		assertTrue(bAstNot.errors.isEmpty());

		QuietATNBuilder bAstStr = new QuietATNBuilder(new ScriptedTreeNodeStream(aStr.dupNode(), up()), pf);
		assertNotNull(bAstStr.astOperand());
		assertTrue(bAstStr.errors.isEmpty());

		QuietATNBuilder bAstTok = new QuietATNBuilder(new ScriptedTreeNodeStream(idTok.dupNode(), up()), pf);
		assertNotNull(bAstTok.astOperand());
		assertTrue(bAstTok.errors.isEmpty());

		// Also cover block with multiple alts and single alt + blockSet with multiple setElements
		QuietATNBuilder bSet = new QuietATNBuilder(new ScriptedTreeNodeStream(
			tok(ANTLRParser.SET), down(), aStr.dupNode(), idTok.dupNode(), up()), pf);
		assertNotNull(bSet.blockSet(false));
		assertTrue(bSet.errors.isEmpty());

		// Childless OPTIONS & empty OPTIONS inside ruleBlock & block (L223/233, L334/344)
		QuietATNBuilder bRbNoDown = new QuietATNBuilder(new ScriptedTreeNodeStream(
			new BlockAST(ANTLRParser.BLOCK), down(),
				tok(ANTLRParser.OPTIONS),
				new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(),
			up()), pf);
		assertNotNull(bRbNoDown.ruleBlock(null));
		assertTrue(bRbNoDown.errors.isEmpty());

		QuietATNBuilder bBlkNoDown = new QuietATNBuilder(new ScriptedTreeNodeStream(
			new BlockAST(ANTLRParser.BLOCK), down(),
				tok(ANTLRParser.OPTIONS),
				new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(),
			up()), pf);
		assertNotNull(bBlkNoDown.block(null));
		assertTrue(bBlkNoDown.errors.isEmpty());

		QuietATNBuilder bRbEmptyOpt = new QuietATNBuilder(new ScriptedTreeNodeStream(
			new BlockAST(ANTLRParser.BLOCK), down(),
				tok(ANTLRParser.OPTIONS), down(), up(),
				new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(),
			up()), pf);
		assertNotNull(bRbEmptyOpt.ruleBlock(null));
		assertTrue(bRbEmptyOpt.errors.isEmpty());

		// labeledElement full RHS matrix (L951): DOT, RULE_REF, STRING_LITERAL, TOKEN_REF, WILDCARD, BLOCK, SET, NOT
		Object[][] lblRhs = new Object[][] {
			{ tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), idTok.dupNode(), up() },
			{ subRef.dupNode() },
			{ aStr.dupNode() },
			{ idTok.dupNode() },
			{ wc.dupNode() },
			{ new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up() },
			{ tok(ANTLRParser.SET), down(), aStr.dupNode(), up() },
			{ tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), aStr.dupNode(), up(), up() }
		};
		for (Object[] rhs : lblRhs) {
			Object[] full = new Object[rhs.length + 4];
			full[0] = tok(ANTLRParser.ASSIGN);
			full[1] = down();
			full[2] = tok(ANTLRParser.ID);
			System.arraycopy(rhs, 0, full, 3, rhs.length);
			full[full.length - 1] = up();
			QuietATNBuilder bLbl = new QuietATNBuilder(new ScriptedTreeNodeStream(full), pf);
			assertNotNull(bLbl.labeledElement());
			assertTrue(bLbl.errors.isEmpty());
		}
	}
}
