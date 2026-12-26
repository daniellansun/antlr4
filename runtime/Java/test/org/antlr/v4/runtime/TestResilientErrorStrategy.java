/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Trees;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildStarPairAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTokens;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral, diagnostic, and edge-case tests for {@link ResilientErrorStrategy},
 * {@link StructuralTokens}, {@link NoViableAltException#getExpectedContinuationTokens()},
 * and missing-separator inference via {@link ParserDiagnostics#detectMissingSeparator}.
 */
public class TestResilientErrorStrategy {

	private static final int T_IF = 1;
	private static final int T_THEN = 2;
	private static final int T_END = 3;
	private static final int T_LBRACE = 4;
	private static final int T_RBRACE = 5;
	private static final int T_LPAREN = 6;
	private static final int T_RPAREN = 7;
	private static final int T_SEMI = 8;
	private static final int T_ID = 9;
	private static final int T_INT = 10;
	private static final int T_STR = 11;
	private static final int T_BOOL = 12;
	private static final int T_BAD = 13;
	private static final int T_COMMA = 14;

	private static final String[] LITERALS = {
		null, "'if'", "'then'", "'end'", "'{'", "'}'", "'('", "')'", "';'",
		null, null, null, null, null, "','"
	};
	private static final String[] SYMBOLICS = {
		null, "IF", "THEN", "END", "LBRACE", "RBRACE", "LPAREN", "RPAREN", "SEMI",
		"ID", "INT", "STR", "BOOL", "BAD", "COMMA"
	};
	private static final Vocabulary VOCAB = new VocabularyImpl(LITERALS, SYMBOLICS);

	private static BaseErrorListener captureMsgs(final List<String> out) {
		return new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				out.add(msg);
			}
		};
	}

	private static class LangParser extends Parser {
		ATN atn;
		Vocabulary vocab;
		final String[] rules;
		boolean sempredResult = true;

		LangParser(TokenStream input, ATN atn, Vocabulary vocab, String[] rules, List<String> errors) {
			super(input);
			this.atn = atn;
			this.vocab = vocab;
			this.rules = rules;
			if (atn != null) {
				setInterpreter(new ParserATNSimulator(this, atn));
			}
			removeErrorListeners();
			if (errors != null) {
				addErrorListener(captureMsgs(errors));
			}
		}

		@Override @Deprecated public String[] getTokenNames() { return SYMBOLICS; }
		@Override public String[] getRuleNames() { return rules; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return "Resilient.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext ctx, int ruleIndex, int actionIndex) { return sempredResult; }
	}

	private static LangParser newLangParser(ATN atn, List<Token> tokens, List<String> errors) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		return new LangParser(stream, atn, VOCAB, new String[] { "stmt", "expr" }, errors);
	}

	/** Builds {@code r0 (stmt): 'if' expr 'then' expr 'end' | '{' stmt '}'; r1 (expr): ID | INT | STR | BOOL}. */
	private static ATN buildLangAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_COMMA);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;

		BasicBlockStartState s0Dec = addState(atn, new BasicBlockStartState(), 0);
		BlockEndState s0End = addState(atn, new BlockEndState(), 0);
		s0Dec.endState = s0End;
		BasicState afterIf = addState(atn, new BasicState(), 0);
		BasicState afterCond = addState(atn, new BasicState(), 0);
		BasicState afterThen = addState(atn, new BasicState(), 0);
		BasicState afterBody = addState(atn, new BasicState(), 0);
		BasicState afterLBrace = addState(atn, new BasicState(), 0);
		BasicState afterInnerStmt = addState(atn, new BasicState(), 0);

		BasicBlockStartState eDec = addState(atn, new BasicBlockStartState(), 1);
		BlockEndState eEnd = addState(atn, new BlockEndState(), 1);
		eDec.endState = eEnd;
		BasicState eId = addState(atn, new BasicState(), 1);
		BasicState eInt = addState(atn, new BasicState(), 1);
		BasicState eStr = addState(atn, new BasicState(), 1);
		BasicState eBool = addState(atn, new BasicState(), 1);
		BasicState altIf = addState(atn, new BasicState(), 0);
		BasicState altBrace = addState(atn, new BasicState(), 0);

		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(s0Dec);
		atn.defineDecisionState(eDec);

		r0Start.addTransition(new EpsilonTransition(s0Dec));
		s0Dec.addTransition(new EpsilonTransition(altIf));
		s0Dec.addTransition(new EpsilonTransition(altBrace));
		altIf.addTransition(new AtomTransition(afterIf, T_IF));
		altBrace.addTransition(new AtomTransition(afterLBrace, T_LBRACE));
		afterIf.addTransition(new RuleTransition(r1Start, 1, 0, afterCond));
		afterCond.addTransition(new AtomTransition(afterThen, T_THEN));
		afterThen.addTransition(new RuleTransition(r1Start, 1, 0, afterBody));
		afterBody.addTransition(new AtomTransition(s0End, T_END));
		afterLBrace.addTransition(new RuleTransition(r0Start, 0, 0, afterInnerStmt));
		afterInnerStmt.addTransition(new AtomTransition(s0End, T_RBRACE));
		s0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(eDec));
		for (ATNState branch : new ATNState[] { eId, eInt, eStr, eBool }) {
			eDec.addTransition(new EpsilonTransition(branch));
		}
		eId.addTransition(new AtomTransition(eEnd, T_ID));
		eInt.addTransition(new AtomTransition(eEnd, T_INT));
		eStr.addTransition(new AtomTransition(eEnd, T_STR));
		eBool.addTransition(new AtomTransition(eEnd, T_BOOL));
		eEnd.addTransition(new EpsilonTransition(r1Stop));

		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	/** Builds Medeiros &amp; Mascarenhas SAC 2018 grammar: {@code 'if' expr 'then' (expr? | expr) 'end'}. */
	private static ATN buildSacIfThenAtn(boolean nullableBody) {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;

		BasicState afterIf = addState(atn, new BasicState(), 0);
		BasicState afterCond = addState(atn, new BasicState(), 0);
		BasicState afterThen = addState(atn, new BasicState(), 0);
		BasicState afterBody = addState(atn, new BasicState(), 0);

		BasicBlockStartState eDec = addState(atn, new BasicBlockStartState(), 1);
		BlockEndState eEnd = addState(atn, new BlockEndState(), 1);
		eDec.endState = eEnd;
		BasicState eCall = addState(atn, new BasicState(), 1);
		BasicState eId = addState(atn, new BasicState(), 1);
		BasicState eLParen = addState(atn, new BasicState(), 1);
		BasicState eStr = addState(atn, new BasicState(), 1);
		BasicState eInt = addState(atn, new BasicState(), 1);

		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(eDec);

		r0Start.addTransition(new AtomTransition(afterIf, T_IF));
		afterIf.addTransition(new RuleTransition(r1Start, 1, 0, afterCond));
		afterCond.addTransition(new AtomTransition(afterThen, T_THEN));
		if (nullableBody) {
			BasicBlockStartState bodyOpt = addState(atn, new BasicBlockStartState(), 0);
			BlockEndState bodyOptEnd = addState(atn, new BlockEndState(), 0);
			bodyOpt.endState = bodyOptEnd;
			BasicState bodyCall = addState(atn, new BasicState(), 0);
			atn.defineDecisionState(bodyOpt);
			afterThen.addTransition(new EpsilonTransition(bodyOpt));
			bodyOpt.addTransition(new EpsilonTransition(bodyCall));
			bodyOpt.addTransition(new EpsilonTransition(bodyOptEnd));
			bodyCall.addTransition(new RuleTransition(r1Start, 1, 0, bodyOptEnd));
			bodyOptEnd.addTransition(new EpsilonTransition(afterBody));
		}
		else {
			afterThen.addTransition(new RuleTransition(r1Start, 1, 0, afterBody));
		}
		afterBody.addTransition(new AtomTransition(r0Stop, T_END));

		r1Start.addTransition(new EpsilonTransition(eDec));
		eDec.addTransition(new EpsilonTransition(eCall));
		eDec.addTransition(new EpsilonTransition(eInt));
		eCall.addTransition(new AtomTransition(eId, T_ID));
		eId.addTransition(new AtomTransition(eLParen, T_LPAREN));
		eLParen.addTransition(new AtomTransition(eStr, T_STR));
		eStr.addTransition(new AtomTransition(eEnd, T_RPAREN));
		eInt.addTransition(new AtomTransition(eEnd, T_INT));
		eEnd.addTransition(new EpsilonTransition(r1Stop));

		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	private static ParserRuleContext parseInterpreted(ATN atn, List<Token> tokens, ANTLRErrorStrategy strategy, List<String> errors) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		ParserInterpreter interp = new ParserInterpreter("Res.g4", VOCAB, Arrays.asList("stmt", "expr"), atn, stream);
		interp.setErrorHandler(strategy);
		interp.setBuildParseTree(true);
		interp.removeErrorListeners();
		interp.addErrorListener(captureMsgs(errors));
		return interp.parse(0);
	}

	@Test
	public void anchorProtectionNonAnchorDeletionAndDelimiterScopedConsumeUntil() {
		ATN atn = buildLangAtn();
		int eDecState = atn.getDecisionState(1).stateNumber;

		// 1. Anchor 'then' deleted by DefaultErrorStrategy, protected by ResilientErrorStrategy
		List<Token> thenToks = Arrays.<Token>asList(
			new CommonToken(T_THEN, "then"), new CommonToken(T_ID, "x"), new CommonToken(T_END, "end"));
		Parser defP = newLangParser(atn, thenToks, new ArrayList<String>());
		defP.setState(eDecState);
		defP._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		Token delByDef = new DefaultErrorStrategy().singleTokenDeletion(defP);
		assertNotNull(delByDef);
		assertEquals(T_ID, delByDef.getType());

		Parser resP = newLangParser(atn, thenToks, new ArrayList<String>());
		resP.setState(eDecState);
		resP._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		assertFalse(strat.isCondenseExpectedRules());
		assertNull(strat.singleTokenDeletion(resP));
		assertEquals(T_THEN, resP.getInputStream().LA(1));

		// 2. Matching closer '}' protected when '{' is open on stack; junk BAD still deleted
		Parser braceP = newLangParser(atn, Arrays.<Token>asList(new CommonToken(T_RBRACE, "}"), new CommonToken(T_ID, "x")), null);
		braceP.setState(eDecState);
		ParserRuleContext outerBlock = new ParserRuleContext();
		outerBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), outerBlock));
		braceP._ctx = new ParserRuleContext(outerBlock, 6);
		assertNull(strat.singleTokenDeletion(braceP));

		Parser junkP = newLangParser(atn, Arrays.<Token>asList(new CommonToken(T_BAD, "?"), new CommonToken(T_ID, "x")), null);
		junkP.setState(eDecState);
		junkP._ctx = new ParserRuleContext();
		assertEquals(T_ID, strat.singleTokenDeletion(junkP).getType());

		// 3. Non-anchor keywords 'while'/'return' are still deleted when LA(2) matches
		Vocabulary kwVocab = new VocabularyImpl(
			new String[] { null, "'while'", "'return'", null },
			new String[] { null, "WHILE", "RETURN", "ID" });
		ATN kwAtn = ParserTestSupport.buildSequenceAtn(3, 3);
		for (int kwType : new int[] { 1, 2 }) {
			String txt = kwType == 1 ? "while" : "return";
			LangParser kwP = new LangParser(streamOfTokens(new CommonToken(kwType, txt), new CommonToken(3, "x")),
				kwAtn, kwVocab, new String[] { "r" }, null);
			kwP.setState(kwAtn.ruleToStartState[0].stateNumber);
			kwP._ctx = new ParserRuleContext();
			assertEquals(3, strat.singleTokenDeletion(kwP).getType());
		}

		// 4. Delimiter-scoped recovery set, interleaved openers, >8 stack growth, balanced frame
		Parser pScope = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), null);
		ParserRuleContext rootBlock = new ParserRuleContext(null, -1);
		rootBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), rootBlock));
		pScope._ctx = new ParserRuleContext(rootBlock, 6);
		assertTrue(strat.getErrorRecoverySet(pScope).contains(T_RBRACE));

		ParserRuleContext interleaved = new ParserRuleContext(null, -1);
		int[] seq = { T_LBRACE, T_LPAREN, T_RPAREN, T_LPAREN, T_LBRACE, T_RBRACE };
		String[] txtSeq = { "{", "(", ")", "(", "{", "}" };
		for (int i = 0; i < seq.length; i++) {
			interleaved.addChild(new TerminalNodeImpl(new CommonToken(seq[i], txtSeq[i]), interleaved));
		}
		pScope._ctx = new ParserRuleContext(interleaved, 6);
		IntervalSet recInter = strat.getErrorRecoverySet(pScope);
		assertTrue(recInter.contains(T_RPAREN));
		assertFalse(recInter.contains(T_RBRACE));

		ParserRuleContext deep = new ParserRuleContext(null, -1);
		for (int i = 0; i < 10; i++) {
			deep.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), deep));
		}
		pScope._ctx = new ParserRuleContext(deep, 6);
		assertTrue(strat.getErrorRecoverySet(pScope).contains(T_RPAREN));

		ParserRuleContext bal = new ParserRuleContext(null, -1);
		bal.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), bal));
		bal.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), bal));
		bal.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), bal));
		bal.addChild(new TerminalNodeImpl(new CommonToken(T_RBRACE, "}"), bal));
		pScope._ctx = new ParserRuleContext(bal, -1);
		IntervalSet recBal = strat.getErrorRecoverySet(pScope);
		assertFalse(recBal.contains(T_RBRACE) || recBal.contains(T_RPAREN));

		// 5. Balanced consumeUntil (>8 nesting + P0.9 mismatched closer top-frame-only pop)
		List<Token> nested = new ArrayList<Token>();
		nested.add(new CommonToken(T_BAD, "junk"));
		nested.add(new CommonToken(T_LBRACE, "{"));
		nested.add(new CommonToken(T_SEMI, ";"));
		nested.add(new CommonToken(T_LPAREN, "("));
		nested.add(new CommonToken(T_RPAREN, ")"));
		nested.add(new CommonToken(T_RBRACE, "}"));
		for (int i = 0; i < 10; i++) nested.add(new CommonToken(T_LPAREN, "("));
		nested.add(new CommonToken(T_SEMI, ";"));
		for (int i = 0; i < 10; i++) nested.add(new CommonToken(T_RPAREN, ")"));
		nested.add(new CommonToken(T_SEMI, ";"));
		nested.add(new CommonToken(T_ID, "after"));
		Parser pNest = newLangParser(atn, nested, null);
		pNest._ctx = new ParserRuleContext();
		strat.consumeUntil(pNest, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, pNest.getInputStream().LA(1));
		assertEquals(T_ID, pNest.getInputStream().LA(2));

		Parser pMis = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_LBRACE, "{"), new CommonToken(T_LPAREN, "("), new CommonToken(T_RBRACE, "}"),
			new CommonToken(T_SEMI, ";"), new CommonToken(T_RPAREN, ")"), new CommonToken(T_RBRACE, "}"),
			new CommonToken(T_SEMI, ";"), new CommonToken(T_ID, "done")), null);
		pMis._ctx = new ParserRuleContext();
		strat.consumeUntil(pMis, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, pMis.getInputStream().LA(1));
		assertEquals(T_ID, pMis.getInputStream().LA(2));
	}

	@Test
	public void sac2018RealParseOracleAndUnmatchedCloserParity() {
		List<String> rules = Arrays.asList("stmt", "expr");
		List<Token> sacTokens = Arrays.<Token>asList(
			new CommonToken(T_IF, "if"), new CommonToken(T_THEN, "then"), new CommonToken(T_ID, "print"),
			new CommonToken(T_LPAREN, "("), new CommonToken(T_STR, "\"that\""),
			new CommonToken(T_RPAREN, ")"), new CommonToken(T_END, "end"));

		for (boolean nullableBody : new boolean[] { true, false }) {
			ATN sacAtn = buildSacIfThenAtn(nullableBody);
			List<String> defErr = new ArrayList<String>();
			parseInterpreted(sacAtn, sacTokens, new DefaultErrorStrategy(), defErr);
			assertEquals(2, defErr.size());
			assertTrue(defErr.get(0).contains("extraneous input 'then'"));
			if (nullableBody) {
				assertTrue(defErr.get(1).contains("missing 'then' at 'end'"));
			}

			List<String> resErr = new ArrayList<String>();
			ParserRuleContext tree = parseInterpreted(sacAtn, sacTokens, new ResilientErrorStrategy(), resErr);
			assertEquals(1, resErr.size());
			assertFalse(resErr.get(0).contains("missing 'then' at 'end'"));
			assertEquals(5, tree.getChildCount());
			assertEquals("if", tree.getChild(0).getText());
			assertFalse(Trees.toStringTree(tree.getChild(1), rules).contains("print"));
			assertEquals("then", tree.getChild(2).getText());
			String body = Trees.toStringTree(tree.getChild(3), rules);
			assertTrue(body.contains("print") && (!nullableBody || body.contains("\"that\"")));
			assertEquals("end", tree.getChild(4).getText());
		}

		// P0.9: Unmatched extra ')' or '}' deleted once with exact DefaultErrorStrategy parity
		ATN langAtn = buildLangAtn();
		for (int closerType : new int[] { T_RPAREN, T_RBRACE }) {
			String txt = closerType == T_RPAREN ? ")" : "}";
			List<Token> input = Arrays.<Token>asList(
				new CommonToken(T_IF, "if"), new CommonToken(closerType, txt), new CommonToken(T_ID, "cond"),
				new CommonToken(T_THEN, "then"), new CommonToken(T_INT, "1"), new CommonToken(T_END, "end"));
			List<String> dErr = new ArrayList<String>(), rErr = new ArrayList<String>();
			CommonTokenStream ds = new CommonTokenStream(new ListTokenSource(input));
			ParserInterpreter dp = new ParserInterpreter("UC.g4", VOCAB, rules, langAtn, ds);
			dp.setErrorHandler(new DefaultErrorStrategy());
			dp.removeErrorListeners();
			dp.addErrorListener(captureMsgs(dErr));
			ParserRuleContext dt = dp.parse(0);

			CommonTokenStream rs = new CommonTokenStream(new ListTokenSource(input));
			ParserInterpreter rp = new ParserInterpreter("UC.g4", VOCAB, rules, langAtn, rs);
			rp.setErrorHandler(new ResilientErrorStrategy());
			rp.removeErrorListeners();
			rp.addErrorListener(captureMsgs(rErr));
			ParserRuleContext rt = rp.parse(0);

			assertEquals(1, dErr.size());
			assertEquals(1, rErr.size());
			assertEquals(ds.index(), rs.index());
			assertEquals(dt.toStringTree(rules), rt.toStringTree(rules));
		}

		// Matched ')' with open '(' on stack is protected
		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		Parser matchedParen = newLangParser(langAtn, Arrays.<Token>asList(
			new CommonToken(T_RPAREN, ")"), new CommonToken(T_ID, "x")), null);
		matchedParen.setState(langAtn.getDecisionState(1).stateNumber);
		ParserRuleContext openParen = new ParserRuleContext();
		openParen.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), openParen));
		matchedParen._ctx = new ParserRuleContext(openParen, 6);
		assertNull(strat.singleTokenDeletion(matchedParen));
	}

	@Test
	public void condensedDiagnosticsDirectErrHandlerSymmetryAndDefensiveContexts() {
		ATN atn = buildLangAtn();
		int eDecState = atn.getDecisionState(1).stateNumber;

		// 1. Condensed vs raw error formatting & suppression while in recovery mode
		List<String> condensedErr = new ArrayList<String>();
		Parser pCond = newLangParser(atn, Arrays.<Token>asList(new CommonToken(T_BAD, "???"), new CommonToken(T_END, "end")), condensedErr);
		pCond.setState(eDecState);
		pCond._ctx = new ParserRuleContext();
		ResilientErrorStrategy condStrat = new ResilientErrorStrategy(true);
		assertTrue(condStrat.isCondenseExpectedRules());
		pCond.setErrorHandler(condStrat);
		condStrat.reportInputMismatch(pCond, new InputMismatchException(pCond));
		condStrat.reportUnwantedToken(pCond);
		condStrat.endErrorCondition(pCond);
		condStrat.reportMissingToken(pCond);
		assertEquals(3, condensedErr.size());
		for (String msg : condensedErr) {
			assertTrue(msg.contains("expr"));
		}
		// Suppressed while already in error recovery mode
		condensedErr.clear();
		condStrat.beginErrorCondition(pCond);
		condStrat.reportUnwantedToken(pCond);
		condStrat.reportMissingToken(pCond);
		assertTrue(condensedErr.isEmpty());

		List<String> rawErr = new ArrayList<String>();
		Parser pRaw = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "???")), rawErr);
		pRaw.setState(eDecState);
		pRaw._ctx = new ParserRuleContext();
		ResilientErrorStrategy rawStrat = new ResilientErrorStrategy(false);
		rawStrat.reportInputMismatch(pRaw, new InputMismatchException(pRaw));
		rawStrat.reportUnwantedToken(pRaw);
		rawStrat.endErrorCondition(pRaw);
		rawStrat.reportMissingToken(pRaw);
		assertEquals(3, rawErr.size());
		assertTrue(rawErr.get(0).contains("ID"));

		// 2. Direct _errHandler reassignment symmetry (BP-5.2)
		final int[] calls = new int[2];
		Parser pDir = newLangParser(atn, Arrays.<Token>asList(new CommonToken(T_ID, "a"), new CommonToken(T_INT, "1")), null);
		pDir._ctx = new ParserRuleContext();
		pDir._errHandler = new DefaultErrorStrategy() {
			@Override public boolean isReportMatchRequired() { return true; }
			@Override public void reportMatch(Parser r) {
				calls[0]++;
				super.reportMatch(r);
			}
			@Override public void sync(Parser r) throws RecognitionException {
				calls[1]++;
				super.sync(r);
			}
		};
		pDir.setState(eDecState);
		pDir._syncLa(eDecState);
		pDir._consume(eDecState);
		pDir.consume();
		assertEquals(1, calls[1]);
		assertTrue(calls[0] >= 1);

		// 3. Fallback vocab cache (null ATN / null vocab / null staticSummary / vocab swap)
		ResilientErrorStrategy fbStrat = new ResilientErrorStrategy();
		LangParser nullAtnNullVocab = new LangParser(streamOfTokens(new CommonToken(T_SEMI, ";")), null, null, new String[] { "r" }, null);
		nullAtnNullVocab._ctx = new ParserRuleContext();
		fbStrat.consumeUntil(nullAtnNullVocab, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, nullAtnNullVocab.getInputStream().LA(1));

		ATN noSumAtn = new ATN(ATNType.LEXER, T_BAD);
		assertNull(noSumAtn.getStaticSummary());
		LangParser noSumP = new LangParser(streamOfTokens(
			new CommonToken(T_LPAREN, "("), new CommonToken(T_SEMI, ";"),
			new CommonToken(T_RPAREN, ")"), new CommonToken(T_SEMI, ";")), noSumAtn, VOCAB, new String[] { "r" }, null);
		noSumP._ctx = new ParserRuleContext();
		fbStrat.consumeUntil(noSumP, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, noSumP.getInputStream().LA(1));
		fbStrat.consumeUntil(noSumP, IntervalSet.of(T_SEMI)); // fallback cache hit
		noSumP.vocab = new VocabularyImpl(LITERALS, SYMBOLICS); // distinct vocab -> miss + rebuild
		fbStrat.consumeUntil(noSumP, IntervalSet.of(T_END));
		assertEquals(Token.EOF, noSumP.getInputStream().LA(1));

		// 4. Defensive getErrorRecoverySet / findUnclosedCloserInFrame / hasUnclosedOpenerOnStack
		ATN edgeAtn = buildLangAtn();
		BasicState removed = addState(edgeAtn, new BasicState(), 0);
		int removedNum = removed.stateNumber;
		edgeAtn.removeState(removed);
		BasicState nullFollow = addState(edgeAtn, new BasicState(), 0);
		RuleTransition rtNull = new RuleTransition(edgeAtn.ruleToStartState[1], 1, 0, edgeAtn.ruleToStopState[0]);
		rtNull.followState = null;
		nullFollow.addTransition(rtNull);
		edgeAtn.getStaticSummary();

		ResilientErrorStrategy edgeStrat = new ResilientErrorStrategy();
		Parser edgeP = newLangParser(edgeAtn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), null);
		edgeP._ctx = new ParserRuleContext(null, 6);
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).contains(T_THEN));

		ParserRuleContext plainParentCtx = new ParserRuleContext(null, 6);
		plainParentCtx.parent = new RuleContext(null, -1);
		edgeP._ctx = plainParentCtx;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).contains(T_THEN));

		for (int badInv : new int[] { 999, removedNum, edgeAtn.ruleToStopState[0].stateNumber, nullFollow.stateNumber }) {
			edgeP._ctx = new ParserRuleContext(null, badInv);
			assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());
		}

		// Empty children list & mixed/null-symbol frame
		ParserRuleContext emptyCh = new ParserRuleContext(null, -1);
		emptyCh.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), emptyCh));
		emptyCh.removeLastChild();
		edgeP._ctx = emptyCh;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		ParserRuleContext mixed = new ParserRuleContext(null, -1);
		mixed.addChild(new TerminalNodeImpl(null, mixed));
		mixed.addChild(new ParserRuleContext(mixed, -1));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "id"), mixed));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), mixed));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), mixed));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), mixed));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), mixed));
		mixed.addChild(new TerminalNodeImpl(new CommonToken(T_RBRACE, "}"), mixed));
		edgeP._ctx = mixed;
		assertTrue(edgeStrat.getErrorRecoverySet(edgeP).isNil());

		// Balanced pair with stray leading ')' and plain RuleContext grandparent
		Parser balP = newLangParser(atn, Arrays.<Token>asList(new CommonToken(T_RPAREN, ")"), new CommonToken(T_ID, "x")), null);
		balP.setState(eDecState);
		ParserRuleContext balParent = new ParserRuleContext(null, -1);
		balParent.parent = new RuleContext(null, -1);
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), balParent));
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_ID, "x"), balParent));
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_LPAREN, "("), balParent));
		balParent.addChild(new TerminalNodeImpl(new CommonToken(T_RPAREN, ")"), balParent));
		balP._ctx = balParent;
		assertEquals(T_ID, edgeStrat.singleTokenDeletion(balP).getType());
	}

	@Test
	public void missingSeparatorSyncMismatchAndBoundaryGuards() {
		// Rule 0: '(' ID (',' ID)* ')' ;  Rule 1: ID (',' ID)* (reaches EPSILON)
		ATN atn = new ATN(ATNType.PARSER, T_COMMA);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };

		BasicState afterLParen = addState(atn, new BasicState(), 0);
		StarLoopEntryState loopEntry0 = addState(atn, new StarLoopEntryState(), 0);
		StarBlockStartState blkStart0 = addState(atn, new StarBlockStartState(), 0);
		BlockEndState blkEnd0 = addState(atn, new BlockEndState(), 0);
		blkStart0.endState = blkEnd0;
		StarLoopbackState loopBack0 = addState(atn, new StarLoopbackState(), 0);
		LoopEndState loopEnd0 = addState(atn, new LoopEndState(), 0);
		loopEntry0.loopBackState = loopBack0;
		loopEnd0.loopBackState = loopBack0;
		BasicState sep0 = addState(atn, new BasicState(), 0);
		BasicState afterComma0 = addState(atn, new BasicState(), 0);
		r0Start.addTransition(new AtomTransition(afterLParen, T_LPAREN));
		afterLParen.addTransition(new AtomTransition(loopEntry0, T_ID));
		loopEntry0.addTransition(new EpsilonTransition(blkStart0));
		loopEntry0.addTransition(new EpsilonTransition(loopEnd0));
		blkStart0.addTransition(new EpsilonTransition(sep0));
		sep0.addTransition(new AtomTransition(afterComma0, T_COMMA));
		afterComma0.addTransition(new AtomTransition(blkEnd0, T_ID));
		blkEnd0.addTransition(new EpsilonTransition(loopBack0));
		loopBack0.addTransition(new EpsilonTransition(loopEntry0));
		loopEnd0.addTransition(new AtomTransition(r0Stop, T_RPAREN));
		atn.defineDecisionState(loopEntry0);

		StarLoopEntryState loopEntry1 = addState(atn, new StarLoopEntryState(), 1);
		StarBlockStartState blkStart1 = addState(atn, new StarBlockStartState(), 1);
		BlockEndState blkEnd1 = addState(atn, new BlockEndState(), 1);
		blkStart1.endState = blkEnd1;
		StarLoopbackState loopBack1 = addState(atn, new StarLoopbackState(), 1);
		LoopEndState loopEnd1 = addState(atn, new LoopEndState(), 1);
		loopEntry1.loopBackState = loopBack1;
		loopEnd1.loopBackState = loopBack1;
		BasicState afterComma1 = addState(atn, new BasicState(), 1);
		r1Start.addTransition(new AtomTransition(loopEntry1, T_ID));
		loopEntry1.addTransition(new EpsilonTransition(blkStart1));
		loopEntry1.addTransition(new EpsilonTransition(loopEnd1));
		blkStart1.addTransition(new AtomTransition(afterComma1, T_COMMA));
		afterComma1.addTransition(new AtomTransition(blkEnd1, T_ID));
		blkEnd1.addTransition(new EpsilonTransition(loopBack1));
		loopBack1.addTransition(new EpsilonTransition(loopEntry1));
		loopEnd1.addTransition(new EpsilonTransition(r1Stop));
		atn.defineDecisionState(loopEntry1);
		atn.clearDFA();

		// 1. Inline STAR_LOOP_BACK sync -> "missing ',' before 'b'"
		List<String> inlineMsgs = new ArrayList<String>();
		LangParser pInline = new LangParser(streamOfTokens(new CommonToken(T_ID, "b"), new CommonToken(T_RPAREN, ")")),
			atn, VOCAB, new String[] { "call", "idList" }, inlineMsgs);
		pInline.setState(loopBack0.stateNumber);
		pInline._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		ResilientErrorStrategy stratInline = new ResilientErrorStrategy(false);
		pInline.setErrorHandler(stratInline);
		stratInline.sync(pInline);
		assertEquals(Collections.singletonList("missing ',' before 'b'"), inlineMsgs);

		// 2. Separate-rule list: sync latches nextTokensState -> reportInputMismatch emits missing separator
		List<String> sepMsgs = new ArrayList<String>();
		LangParser pSep = new LangParser(streamOfTokens(new CommonToken(T_ID, "b"), new CommonToken(T_RPAREN, ")")),
			atn, VOCAB, new String[] { "call", "idList" }, sepMsgs);
		pSep.setState(loopEntry1.stateNumber);
		pSep._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		ResilientErrorStrategy stratSep = new ResilientErrorStrategy(false);
		pSep.setErrorHandler(stratSep);
		stratSep.sync(pSep);
		assertTrue(sepMsgs.isEmpty());
		pSep.setState(loopEnd0.stateNumber);
		stratSep.reportInputMismatch(pSep, new InputMismatchException(pSep));
		assertEquals(Collections.singletonList("missing ',' before 'b'"), sepMsgs);

		// 3. M1: stale nextTokensState after advancing stream must NOT emit missing separator
		List<String> staleMsgs = new ArrayList<String>();
		CommonTokenStream tsStale = streamOfTokens(new CommonToken(T_SEMI, ";"), new CommonToken(T_ID, "foo"));
		LangParser pStale = new LangParser(tsStale, atn, VOCAB, new String[] { "call", "idList" }, staleMsgs);
		pStale.setState(loopEntry1.stateNumber);
		pStale._ctx = new ParserRuleContext(ParserRuleContext.EMPTY, -1);
		ResilientErrorStrategy stratStale = new ResilientErrorStrategy(false);
		pStale.setErrorHandler(stratStale);
		stratStale.sync(pStale);
		tsStale.consume();
		pStale.setState(loopEnd0.stateNumber);
		stratStale.reportInputMismatch(pStale, new InputMismatchException(pStale, stratStale.nextTokensState, stratStale.nextTokensContext));
		assertTrue(staleMsgs.get(0).startsWith("mismatched input 'foo'"));

		// 4. sync & reportInputMismatch edge guards (M4, CovIter1 L109/L203-229/L291-312)
		stratInline.beginErrorCondition(pInline);
		stratInline.sync(pInline);
		stratInline.endErrorCondition(pInline);
		pInline.setState(loopBack0.stateNumber);
		pInline.setTokenStream(streamOfTokens(new CommonToken(T_COMMA, ",")));
		stratInline.sync(pInline); // expected LA(1) -> no new error
		assertEquals(1, inlineMsgs.size());

		LangParser nullAtnP = new LangParser(streamOfTokens(new CommonToken(T_COMMA, ",")), null, VOCAB, new String[0], null);
		try {
			new ResilientErrorStrategy(false).reportInputMismatch(nullAtnP, new InputMismatchException(nullAtnP));
			fail("expected NPE from super.reportInputMismatch");
		}
		catch (NullPointerException expected) {
			// guarded null ATN
		}
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(nullAtnP, loopEntry0));

		// sync() with nextTokensContext non-null and getInputStream() returning null on 2nd call
		ATN loopAtn = buildStarPairAtn(1, 2);
		ATN otherMax = buildStarPairAtn(1, 5);
		ResilientErrorStrategy covStrat = new ResilientErrorStrategy();
		LangParser pMax = new LangParser(streamOfTokens(tokAt(2, "a", 0)), loopAtn, VOCAB, new String[] { "start" }, null);
		pMax.setErrorHandler(covStrat);
		pMax.setState(2);
		assertNull(covStrat.singleTokenDeletion(pMax));
		pMax.atn = otherMax;
		pMax._interp = new ParserATNSimulator(pMax, otherMax);
		assertNull(covStrat.singleTokenDeletion(pMax)); // maxTok changed with same vocab (L109)
		pMax.atn = loopAtn;
		pMax._interp = new ParserATNSimulator(pMax, loopAtn);

		final int[] inCalls = { 0 };
		LangParser nullAfterFirst = new LangParser(streamOfTokens(tokAt(3, ";", 0)), loopAtn, VOCAB, new String[] { "start" }, null) {
			@Override
			public TokenStream getInputStream() {
				inCalls[0]++;
				return inCalls[0] >= 2 ? null : super.getInputStream();
			}
		};
		nullAfterFirst._ctx = new ParserRuleContext();
		nullAfterFirst.setErrorHandler(covStrat);
		nullAfterFirst.setState(loopAtn.getDecisionState(0).stateNumber);
		covStrat.nextTokensContext = null;
		covStrat.sync(nullAfterFirst);
		assertSame(nullAfterFirst._ctx, covStrat.nextTokensContext);
		pMax._ctx = new ParserRuleContext();
		pMax.setState(loopAtn.getDecisionState(0).stateNumber);
		covStrat.sync(pMax); // hadNextTokens == true
		assertSame(nullAfterFirst._ctx, covStrat.nextTokensContext);

		// findMissingSeparatorOnSync & resolveMismatchState across -1, 999, nullSlot, loopEntry, loopBack
		covStrat.reset(pMax);
		ATN withNullSt = buildStarPairAtn(1, 2);
		withNullSt.states.add(null);
		int nullSlot = withNullSt.states.size() - 1;
		int loopEntryNum = withNullSt.getDecisionState(0).stateNumber;
		int loopBackNum = ((StarLoopEntryState) withNullSt.getDecisionState(0)).loopBackState.stateNumber;
		LangParser pNullSt = new LangParser(streamOfTokens(tokAt(3, ";", 0)), withNullSt, VOCAB, new String[] { "start" }, null);
		pNullSt._ctx = new ParserRuleContext();
		pNullSt.setErrorHandler(covStrat);
		for (int badSt : new int[] { -1, 999 }) {
			pNullSt.setState(badSt);
			assertThrows(IndexOutOfBoundsException.class, () -> covStrat.sync(pNullSt));
		}
		pNullSt.setState(nullSlot);
		assertThrows(NullPointerException.class, () -> covStrat.sync(pNullSt));
		pNullSt.setState(loopBackNum);
		covStrat.sync(pNullSt); // STAR_LOOP_BACK reaching EPSILON
		assertFalse(covStrat.inErrorRecoveryMode(pNullSt));

		covStrat.reset(pNullSt);
		InputMismatchException imeNoSt = new InputMismatchException(pNullSt);
		imeNoSt.setOffendingState(ATNState.INVALID_STATE_NUMBER);
		for (int st : new int[] { -1, 999, nullSlot, loopEntryNum, loopBackNum }) {
			pNullSt.setState(st);
			assertThrows(IllegalArgumentException.class, () -> covStrat.reportInputMismatch(pNullSt, imeNoSt));
		}
		covStrat.nextTokensContext = new ParserRuleContext();
		covStrat.nextTokensState = ATNState.INVALID_STATE_NUMBER;
		assertThrows(IllegalArgumentException.class, () -> covStrat.reportInputMismatch(pNullSt, imeNoSt));
		covStrat.nextTokensState = loopEntryNum;
		LangParser nullInMis = new LangParser(null, loopAtn, VOCAB, new String[] { "start" }, null);
		nullInMis.setState(loopEntryNum);
		assertThrows(IllegalArgumentException.class, () -> covStrat.reportInputMismatch(nullInMis, imeNoSt));
	}

	@Test
	public void structuralTokensClassificationCachingConcurrencyAndCollisions() throws Exception {
		String[] literals = {
			null, "'('", "')'", "'{'", "'}'", "'['", "']'", "';'",
			"'then'", "'else'", "'elif'", "'elsif'", "'elseif'",
			"'end'", "'catch'", "'finally'", "'do'", "'fi'", "'done'", "'if'", "'id'"
		};
		StructuralTokens st = StructuralTokens.fromVocabulary(new VocabularyImpl(literals, new String[literals.length]), literals.length - 1);
		assertTrue(st.isOpener(1) && st.isCloser(2) && st.matchingCloser(1) == 2 && st.matchingOpener(2) == 1);
		assertTrue(st.isOpener(3) && st.isCloser(4) && st.matchingCloser(3) == 4 && st.matchingOpener(4) == 3);
		assertTrue(st.isOpener(5) && st.isCloser(6) && st.matchingCloser(5) == 6 && st.matchingOpener(6) == 5);
		assertFalse(st.isAnchor(2) || st.isAnchor(4) || st.isAnchor(6) || st.isAnchor(19) || st.isAnchor(20));
		for (int tok = 7; tok <= 18; tok++) {
			assertTrue(st.isAnchor(tok));
		}
		for (int oob : new int[] { 0, 999 }) {
			assertFalse(st.isOpener(oob) || st.isCloser(oob) || st.isAnchor(oob));
			assertEquals(Token.INVALID_TYPE, st.matchingCloser(oob));
			assertEquals(Token.INVALID_TYPE, st.matchingOpener(oob));
		}

		// Malformed literals & unpaired delimiter
		String[] edgeLits = {
			null, "", "'", "''", "abc", "'ab", "a'",
			"'('", "')'", "'('", "')'", "'{'", "'}'", "'{'", "'}'", "'['", "']'", "'['", "']'",
			"';'", "'x'", "'while'"
		};
		StructuralTokens edgeSt = StructuralTokens.fromVocabulary(new VocabularyImpl(edgeLits, new String[edgeLits.length]), edgeLits.length - 1);
		assertTrue(edgeSt.isOpener(7) && edgeSt.isCloser(8) && !edgeSt.isAnchor(5) && !edgeSt.isAnchor(21));
		StructuralTokens unpaired = StructuralTokens.fromVocabulary(new VocabularyImpl(new String[] { null, "'('", "'}'" }, new String[3]), 2);
		assertFalse(unpaired.isOpener(1) || unpaired.isCloser(2));

		// Cache hit/miss and 40k-iteration 2-thread concurrency stress
		final Vocabulary vocabA = new VocabularyImpl(
			new String[] { null, "'('", "')'", "'then'", "'id1'", "'id2'", "'id3'" },
			new String[] { null, "LP", "RP", "THEN", "ID1", "ID2", "ID3" });
		final Vocabulary vocabB = new VocabularyImpl(
			new String[] { null, "'id1'", "'id2'", "'id3'", "'{'", "'}'", "'end'" },
			new String[] { null, "ID1", "ID2", "ID3", "LB", "RB", "END" });
		assertSame(StructuralTokens.getCached(vocabA, 6), StructuralTokens.getCached(vocabA, 6));
		assertNotSame(StructuralTokens.getCached(vocabA, 6), StructuralTokens.getCached(vocabA, 3));

		final CyclicBarrier start = new CyclicBarrier(2);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		Thread tA = new Thread(new Runnable() {
			@Override public void run() {
				try {
					start.await();
					for (int i = 0; i < 40_000 && failure.get() == null; i++) {
						StructuralTokens c = StructuralTokens.getCached(vocabA, 6);
						if (!c.isOpener(1) || !c.isCloser(2) || !c.isAnchor(3)
							|| c.isAnchor(2) || c.isOpener(4) || c.isCloser(5) || c.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError("vocabA race at " + i));
							return;
						}
					}
				}
				catch (Throwable t) { failure.compareAndSet(null, t); }
			}
		}, "struct-tok-vocabA");
		Thread tB = new Thread(new Runnable() {
			@Override public void run() {
				try {
					start.await();
					for (int i = 0; i < 40_000 && failure.get() == null; i++) {
						StructuralTokens c = StructuralTokens.getCached(vocabB, 6);
						if (c.isOpener(1) || c.isCloser(2) || c.isAnchor(3)
							|| !c.isOpener(4) || !c.isCloser(5) || c.isAnchor(5) || !c.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError("vocabB race at " + i));
							return;
						}
					}
				}
				catch (Throwable t) { failure.compareAndSet(null, t); }
			}
		}, "struct-tok-vocabB");
		tA.start();
		tB.start();
		tA.join(30_000L);
		tB.join(30_000L);
		assertFalse(tA.isAlive() || tB.isAlive());
		if (failure.get() != null) {
			throw new AssertionError("Concurrent StructuralTokens.getCached race", failure.get());
		}

		// Null ATN fallback in singleTokenDeletion
		LangParser nullAtnP = new LangParser(streamOfTokens(new CommonToken(T_SEMI, ";")), null, VOCAB, new String[] { "s" }, null);
		ResilientErrorStrategy strat = new ResilientErrorStrategy();
		nullAtnP.setErrorHandler(strat);
		nullAtnP._ctx = new ParserRuleContext();
		assertThrows(NullPointerException.class, () -> strat.singleTokenDeletion(nullAtnP));

		// 64-slot table collision & strategy cache miss across (vocab, maxTok) pairs
		Vocabulary v0 = new VocabularyImpl(new String[] { null, "'('", "')'", "'a'", "';'" }, new String[] { null, "LP", "RP", "A", "SEMI" });
		int slot0 = structuralSlot(v0, 4);
		Vocabulary colliding = null;
		for (int attempt = 0; attempt < 2048; attempt++) {
			Vocabulary cand = new VocabularyImpl(new String[] { null, "'{'", "'}'", "'b'", "'end'" }, new String[] { null, "LB", "RB", "B", "END" });
			if (structuralSlot(cand, 4) == slot0) {
				colliding = cand;
				break;
			}
		}
		assertNotNull(colliding);
		StructuralTokens s0 = StructuralTokens.getCached(v0, 4);
		StructuralTokens s1 = StructuralTokens.getCached(colliding, 4);
		assertNotSame(s0, s1);
		assertTrue(s0.isOpener(1) && s1.isOpener(1) && StructuralTokens.getCached(v0, 4).isCloser(2));

		ATN atnSmall = new ATN(ATNType.PARSER, 4), atnLarge = new ATN(ATNType.PARSER, 6);
		ResilientErrorStrategy missStrat = new ResilientErrorStrategy();
		for (LangParser lp : new LangParser[] {
			new LangParser(streamOfTokens(new CommonToken(99, "t")), atnSmall, v0, new String[] { "s" }, null),
			new LangParser(streamOfTokens(new CommonToken(99, "t")), atnLarge, v0, new String[] { "s" }, null),
			new LangParser(streamOfTokens(new CommonToken(99, "t")), atnLarge, colliding, new String[] { "s" }, null)
		}) {
			lp.setErrorHandler(missStrat);
			lp._ctx = new ParserRuleContext();
			assertThrows(IllegalArgumentException.class, () -> missStrat.singleTokenDeletion(lp));
		}
		assertNull(missStrat.singleTokenDeletion(
			new LangParser(streamOfTokens(new CommonToken(4, "t")), atnLarge, colliding, new String[] { "s" }, null)));
	}

	private static int structuralSlot(Vocabulary vocab, int maxTok) {
		int h = System.identityHashCode(vocab) ^ (maxTok * 0x9E3779B9);
		h ^= (h >>> 16);
		return h & 63;
	}
}
