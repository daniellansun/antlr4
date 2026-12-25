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
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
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
 * Scripted {@link CommonTreeNodeStream} tests driving {@link GrammarTreeVisitor}
 * across all {@code LA(2)}/{@code LA(3)}/{@code LA(4)} lookahead recovery,
 * early-exit, rule catch-block, and follow-set disjunction branches with quiet
 * error capture.
 */
public class TestCovIter3ToolCoreGrammarTreeVisitorScripted {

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

	private static final class QuietVisitor extends GrammarTreeVisitor {
		final List<String> errors = new ArrayList<String>();

		QuietVisitor(TreeNodeStream input) {
			super(input);
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}

	private interface VisitorCall {
		void call(QuietVisitor v) throws RecognitionException;
	}

	private static void assertRecovery(VisitorCall call, Object... nodes) throws Exception {
		QuietVisitor v = new QuietVisitor(new ScriptedTreeNodeStream(nodes));
		call.call(v);
		assertFalse("Expected recognition error to be recorded", v.errors.isEmpty());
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

	private static ActionAST act() {
		return new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
	}

	private static PredAST pred() {
		return new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
	}

	private static TerminalAST str() {
		return new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
	}

	private static TerminalAST tref() {
		return new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
	}

	@Test
	public void testGrammarTreeVisitorLookaheadEarlyExitAndRuleCatchRecovery() throws Exception {
		GrammarAST colon = tok(ANTLRParser.COLON);
		GrammarAST iTok = tok(ANTLRParser.INT);

		// 1. EarlyExitException paths across loop rules:
		//    - prequelConstructs (L562-563)
		//    - alternative (L3301-3302): ^(ALT INT)
		//    - blockSet (L4414-4415): ^(SET INT)
		//    - block (L4711-4712): ^(BLOCK INT)
		//    - rules / lexerElements / elementOptions / option / tokenSpec / channelsSpec
		assertRecovery(v -> v.prequelConstructs(), iTok);
		assertRecovery(v -> v.optionsSpec(), tok(ANTLRParser.OPTIONS), down(), iTok, up());
		assertRecovery(v -> v.alternative(), new AltAST(ANTLRParser.ALT), down(), iTok, up());
		assertRecovery(v -> v.blockSet(), tok(ANTLRParser.SET), down(), iTok, up());
		assertRecovery(v -> v.block(), new BlockAST(ANTLRParser.BLOCK), down(), iTok, up());
		assertRecovery(v -> v.rules(), tok(ANTLRParser.RULES), down(), iTok, up());
		assertRecovery(v -> v.lexerElements(), iTok);
		assertRecovery(v -> v.elementOptions(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), iTok, up());

		// 2. LA(2)/LA(3)/LA(4) NoViableAltException paths:
		//    - element (L3534..3612): ACTION/SEMPRED/NOT followed by INT
		assertRecovery(v -> v.element(), act(), iTok);
		assertRecovery(v -> v.element(), pred(), iTok);
		assertRecovery(v -> v.element(), tok(ANTLRParser.NOT), iTok);

		//    - lexerElement (L2651..): ACTION/SEMPRED followed by INT
		assertRecovery(v -> v.lexerElement(), act(), iTok);
		assertRecovery(v -> v.lexerElement(), pred(), iTok);

		//    - actionElement (L3137..): ACTION/SEMPRED followed by INT
		assertRecovery(v -> v.actionElement(), act(), iTok);
		assertRecovery(v -> v.actionElement(), pred(), iTok);

		//    - lexerAtom (L2984..): WILDCARD followed by INT
		assertRecovery(v -> v.lexerAtom(), tok(ANTLRParser.WILDCARD), iTok);

		//    - astOperand (L3794..): STRING_LITERAL/TOKEN_REF followed by INT
		assertRecovery(v -> v.astOperand(), str(), iTok);
		assertRecovery(v -> v.astOperand(), tref(), iTok);

		//    - atom (L4203..4250): DOT DOWN non-ID, DOT non-DOWN, WILDCARD followed by INT
		assertRecovery(v -> v.atom(), tok(ANTLRParser.DOT), down(), iTok, up());
		assertRecovery(v -> v.atom(), tok(ANTLRParser.DOT), iTok);
		assertRecovery(v -> v.atom(), tok(ANTLRParser.WILDCARD), iTok);

		//    - terminal (L4893..4922): STRING_LITERAL/TOKEN_REF followed by INT
		assertRecovery(v -> v.terminal(), str(), iTok);
		assertRecovery(v -> v.terminal(), tref(), iTok);

		//    - elementOption (L5115..5162): LA(4), LA(3), LA(2), LA(1)
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), colon, up());
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), down(), colon, up());
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), colon);
		assertRecovery(v -> v.elementOption(tref()), colon);

		// 3. Direct rule catch (RecognitionException) coverage for every top/mid-level GrammarTreeVisitor rule
		assertRecovery(v -> v.grammarSpec(), colon);
		assertRecovery(v -> v.prequelConstruct(), colon);
		assertRecovery(v -> v.optionsSpec(), colon);
		assertRecovery(v -> v.option(), colon);
		assertRecovery(v -> v.optionValue(), colon);
		assertRecovery(v -> v.delegateGrammars(), colon);
		assertRecovery(v -> v.delegateGrammar(), colon);
		assertRecovery(v -> v.tokensSpec(), colon);
		assertRecovery(v -> v.tokenSpec(), colon);
		assertRecovery(v -> v.channelsSpec(), colon);
		assertRecovery(v -> v.action(), colon);
		assertRecovery(v -> v.mode(), colon);
		assertRecovery(v -> v.lexerRule(), colon);
		assertRecovery(v -> v.rule(), colon);
		assertRecovery(v -> v.exceptionGroup(), tok(ANTLRParser.CATCH), colon);
		assertRecovery(v -> v.exceptionHandler(), colon);
		assertRecovery(v -> v.finallyClause(), colon);
		assertRecovery(v -> v.ruleReturns(), colon);
		assertRecovery(v -> v.throwsSpec(), colon);
		assertRecovery(v -> v.ruleAction(), colon);
		assertRecovery(v -> v.ruleModifier(), colon);
		assertRecovery(v -> v.ruleBlock(), colon);
		assertRecovery(v -> v.lexerRuleBlock(), colon);
		assertRecovery(v -> v.lexerOuterAlternative(), new AltAST(ANTLRParser.COLON));
		assertRecovery(v -> v.outerAlternative(), new AltAST(ANTLRParser.COLON));
		assertRecovery(v -> v.lexerAlternative(), colon);
		assertRecovery(v -> v.lexerCommand(), colon);
		assertRecovery(v -> v.labeledLexerElement(), colon);
		assertRecovery(v -> v.labeledElement(), colon);
		assertRecovery(v -> v.ebnfSuffix(), colon);
		assertRecovery(v -> v.blockSuffix(), colon);
		assertRecovery(v -> v.lexerSubrule(), colon);
		assertRecovery(v -> v.subrule(), colon);
		assertRecovery(v -> v.setElement(), colon);
		assertRecovery(v -> v.range(), colon);
		assertRecovery(v -> v.ruleref(), colon);

		// 4. Additional valid option/lexerCommand/labeledLexerElement/setElement/rule branches
		QuietVisitor vOpt = new QuietVisitor(new ScriptedTreeNodeStream(
			tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), tok(ANTLRParser.STRING_LITERAL), up()));
		vOpt.option();
		assertTrue(vOpt.errors.isEmpty());

		QuietVisitor vLle = new QuietVisitor(new ScriptedTreeNodeStream(
			tok(ANTLRParser.PLUS_ASSIGN), down(), tok(ANTLRParser.ID),
				new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(),
			up()));
		vLle.labeledLexerElement();
		assertTrue(vLle.errors.isEmpty());

		QuietVisitor vLc = new QuietVisitor(new ScriptedTreeNodeStream(
			tok(ANTLRParser.LEXER_ACTION_CALL), down(), tok(ANTLRParser.ID), tok(ANTLRParser.INT), up()));
		vLc.lexerCommand();
		assertTrue(vLc.errors.isEmpty());
	}

	@Test
	public void testGrammarTreeVisitorFollowSetBranchMatrix() throws Exception {
		// Sweep every token in GrammarTreeVisitor follow sets after ACTION, SEMPRED, WILDCARD, STRING_LITERAL, TOKEN_REF
		int[] parserFollowTokens = new int[] {
			Token.UP,
			ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : parserFollowTokens) {
			QuietVisitor vAct = new QuietVisitor(new ScriptedTreeNodeStream(act(), tok(ft)));
			vAct.element();
			assertTrue("element ACTION follow " + ft, vAct.errors.isEmpty());

			QuietVisitor vPred = new QuietVisitor(new ScriptedTreeNodeStream(pred(), tok(ft)));
			vPred.element();
			assertTrue("element SEMPRED follow " + ft, vPred.errors.isEmpty());

			QuietVisitor vWc = new QuietVisitor(new ScriptedTreeNodeStream(tok(ANTLRParser.WILDCARD), tok(ft)));
			vWc.atom();
			assertTrue("atom WILDCARD follow " + ft, vWc.errors.isEmpty());

			QuietVisitor vStr = new QuietVisitor(new ScriptedTreeNodeStream(str(), tok(ft)));
			vStr.terminal();
			assertTrue("terminal STRING_LITERAL follow " + ft, vStr.errors.isEmpty());

			QuietVisitor vTok = new QuietVisitor(new ScriptedTreeNodeStream(tref(), tok(ft)));
			vTok.terminal();
			assertTrue("terminal TOKEN_REF follow " + ft, vTok.errors.isEmpty());
		}

		// Lexer follow tokens for lexerElement (ACTION, SEMPRED) and lexerAtom (WILDCARD)
		int[] lexerFollowTokens = new int[] {
			Token.UP,
			ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.LEXER_CHAR_SET,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.SEMPRED,
			ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : lexerFollowTokens) {
			QuietVisitor vLAct = new QuietVisitor(new ScriptedTreeNodeStream(act(), tok(ft)));
			vLAct.lexerElement();
			assertTrue("lexerElement ACTION follow " + ft, vLAct.errors.isEmpty());

			QuietVisitor vLPred = new QuietVisitor(new ScriptedTreeNodeStream(pred(), tok(ft)));
			vLPred.lexerElement();
			assertTrue("lexerElement SEMPRED follow " + ft, vLPred.errors.isEmpty());

			QuietVisitor vLWc = new QuietVisitor(new ScriptedTreeNodeStream(tok(ANTLRParser.WILDCARD), tok(ft)));
			vLWc.lexerAtom();
			assertTrue("lexerAtom WILDCARD follow " + ft, vLWc.errors.isEmpty());
		}

		// Also cover astOperand follow tokens & setElement STRING_LITERAL/TOKEN_REF with options & without
		for (int ft : new int[] { Token.UP, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.RANGE, ANTLRParser.LEXER_CHAR_SET }) {
			QuietVisitor vSeStr = new QuietVisitor(new ScriptedTreeNodeStream(str(), tok(ft)));
			vSeStr.setElement();
			assertTrue("setElement STRING_LITERAL follow " + ft, vSeStr.errors.isEmpty());

			QuietVisitor vSeTok = new QuietVisitor(new ScriptedTreeNodeStream(tref(), tok(ft)));
			vSeTok.setElement();
			assertTrue("setElement TOKEN_REF follow " + ft, vSeTok.errors.isEmpty());
		}

		// ruleref with ARG_ACTION only, elementOptions only, both, and bare
		QuietVisitor vRr1 = new QuietVisitor(new ScriptedTreeNodeStream(
			new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")), down(),
				new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(),
			up()));
		vRr1.ruleref();
		assertTrue(vRr1.errors.isEmpty());

		QuietVisitor vRr2 = new QuietVisitor(new ScriptedTreeNodeStream(
			new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(),
			up()));
		vRr2.ruleref();
		assertTrue(vRr2.errors.isEmpty());

		// Also cover actionElement with EOF follow on ACTION & SEMPRED
		QuietVisitor vAe1 = new QuietVisitor(new ScriptedTreeNodeStream(act()));
		vAe1.actionElement();
		assertTrue(vAe1.errors.isEmpty());
		QuietVisitor vAe2 = new QuietVisitor(new ScriptedTreeNodeStream(pred()));
		vAe2.actionElement();
		assertTrue(vAe2.errors.isEmpty());

		// Childless CHANNELS (L1247), childless mode (L1307), and rule with all 4 modifiers (L1602)
		QuietVisitor vChanNoDown = new QuietVisitor(new ScriptedTreeNodeStream(tok(ANTLRParser.CHANNELS)));
		vChanNoDown.channelsSpec();
		assertTrue(vChanNoDown.errors.isEmpty());

		QuietVisitor vChanEmpty = new QuietVisitor(new ScriptedTreeNodeStream(tok(ANTLRParser.CHANNELS), down(), up()));
		vChanEmpty.channelsSpec();
		assertTrue(vChanEmpty.errors.isEmpty());

		QuietVisitor vModeEmpty = new QuietVisitor(new ScriptedTreeNodeStream(
			tok(ANTLRParser.MODE), down(), tok(ANTLRParser.ID), up()));
		vModeEmpty.mode();
		assertTrue(vModeEmpty.errors.isEmpty());

		for (int mod : new int[] { ANTLRParser.FRAGMENT, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED, ANTLRParser.PUBLIC }) {
			QuietVisitor vModRule = new QuietVisitor(new ScriptedTreeNodeStream(
				new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE), down(),
					new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")),
					tok(ANTLRParser.RULEMODIFIERS), down(), tok(mod), up(),
					new BlockAST(ANTLRParser.BLOCK), down(),
						new AltAST(ANTLRParser.ALT), down(), str(), up(),
					up(),
				up()));
			vModRule.rule();
			assertTrue("rule with modifier " + mod, vModRule.errors.isEmpty());
		}
	}
}
