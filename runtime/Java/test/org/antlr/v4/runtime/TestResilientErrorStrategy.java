/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for {@link ResilientErrorStrategy} (Medeiros &amp; Mascarenhas
 * anchor-protected deletion, delimiter-scoped recovery sets, balanced-nesting
 * {@code consumeUntil}, and rule-condensed expected diagnostics) and direct
 * {@link Parser#_errHandler} reassignment symmetry on {@link DefaultErrorStrategy}.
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

	private static final String[] LITERALS = new String[] {
		null, "'if'", "'then'", "'end'", "'{'", "'}'", "'('", "')'", "';'", null, null, null, null, null
	};
	private static final String[] SYMBOLICS = new String[] {
		null, "IF", "THEN", "END", "LBRACE", "RBRACE", "LPAREN", "RPAREN", "SEMI", "ID", "INT", "STR", "BOOL", "BAD"
	};
	private static final Vocabulary VOCAB = new VocabularyImpl(LITERALS, SYMBOLICS);

	/**
	 * Builds a parser ATN:
	 * <pre>
	 *   r0 (stmt):  'if' expr 'then' expr 'end' | '{' stmt '}'
	 *   r1 (expr):  ID | INT | STR | BOOL
	 * </pre>
	 */
	private static ATN buildLangAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		BasicBlockStartState s0Dec = new BasicBlockStartState(); s0Dec.ruleIndex = 0;
		BlockEndState s0End = new BlockEndState(); s0End.ruleIndex = 0; s0Dec.endState = s0End;
		BasicState afterIf = new BasicState(); afterIf.ruleIndex = 0;
		BasicState afterCond = new BasicState(); afterCond.ruleIndex = 0;
		BasicState afterThen = new BasicState(); afterThen.ruleIndex = 0;
		BasicState afterBody = new BasicState(); afterBody.ruleIndex = 0;

		BasicState afterLBrace = new BasicState(); afterLBrace.ruleIndex = 0;
		BasicState afterInnerStmt = new BasicState(); afterInnerStmt.ruleIndex = 0;

		BasicBlockStartState eDec = new BasicBlockStartState(); eDec.ruleIndex = 1;
		BlockEndState eEnd = new BlockEndState(); eEnd.ruleIndex = 1; eDec.endState = eEnd;
		BasicState eId = new BasicState(); eId.ruleIndex = 1;
		BasicState eInt = new BasicState(); eInt.ruleIndex = 1;
		BasicState eStr = new BasicState(); eStr.ruleIndex = 1;
		BasicState eBool = new BasicState(); eBool.ruleIndex = 1;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			s0Dec, s0End, afterIf, afterCond, afterThen, afterBody, afterLBrace, afterInnerStmt,
			eDec, eEnd, eId, eInt, eStr, eBool
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(s0Dec);
		atn.defineDecisionState(eDec);

		r0Start.addTransition(new EpsilonTransition(s0Dec));
		s0Dec.addTransition(new AtomTransition(afterIf, T_IF));
		s0Dec.addTransition(new AtomTransition(afterLBrace, T_LBRACE));
		afterIf.addTransition(new RuleTransition(r1Start, 1, 0, afterCond));
		afterCond.addTransition(new AtomTransition(afterThen, T_THEN));
		afterThen.addTransition(new RuleTransition(r1Start, 1, 0, afterBody));
		afterBody.addTransition(new AtomTransition(s0End, T_END));

		afterLBrace.addTransition(new RuleTransition(r0Start, 0, 0, afterInnerStmt));
		afterInnerStmt.addTransition(new AtomTransition(s0End, T_RBRACE));
		s0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(eDec));
		eDec.addTransition(new EpsilonTransition(eId));
		eDec.addTransition(new EpsilonTransition(eInt));
		eDec.addTransition(new EpsilonTransition(eStr));
		eDec.addTransition(new EpsilonTransition(eBool));
		eId.addTransition(new AtomTransition(eEnd, T_ID));
		eInt.addTransition(new AtomTransition(eEnd, T_INT));
		eStr.addTransition(new AtomTransition(eEnd, T_STR));
		eBool.addTransition(new AtomTransition(eEnd, T_BOOL));
		eEnd.addTransition(new EpsilonTransition(r1Stop));

		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	private static Parser newLangParser(final ATN atn, List<Token> tokens, final List<String> errors) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser p = new Parser(stream) {
			@Override public String[] getTokenNames() { return SYMBOLICS; }
			@Override public String[] getRuleNames() { return new String[] { "stmt", "expr" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Resilient.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
				errors.add(msg);
			}
		});
		return p;
	}

	@Test
	public void testAnchorAndMatchingCloserProtectedFromSingleTokenDeletion() {
		ATN atn = buildLangAtn();
		// Simulate Medeiros "if then id end": parser expects expr (state eDec) and sees THEN followed by ID
		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(T_THEN, "then"),
			new CommonToken(T_ID, "x"),
			new CommonToken(T_END, "end"));

		// DefaultErrorStrategy deletes 'then' because LA(2) == ID matches expr!
		List<String> defErrors = new ArrayList<String>();
		Parser defParser = newLangParser(atn, toks, defErrors);
		defParser.setState(atn.getDecisionState(1).stateNumber); // eDec
		defParser._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		DefaultErrorStrategy defStrat = new DefaultErrorStrategy();
		Token deletedByDefault = defStrat.singleTokenDeletion(defParser);
		assertNotNull("DefaultErrorStrategy deletes THEN when LA(2) matches", deletedByDefault);
		assertEquals(T_ID, deletedByDefault.getType());

		// ResilientErrorStrategy refuses to delete structural anchor 'then'
		List<String> resErrors = new ArrayList<String>();
		Parser resParser = newLangParser(atn, toks, resErrors);
		resParser.setState(atn.getDecisionState(1).stateNumber);
		resParser._ctx = new ParserRuleContext(ParserRuleContext.emptyContext(), -1);
		ResilientErrorStrategy resStrat = new ResilientErrorStrategy();
		assertFalse(resStrat.isCondenseExpectedRules());
		assertNull("ResilientErrorStrategy must never delete structural anchor 'then'",
			resStrat.singleTokenDeletion(resParser));
		assertEquals(T_THEN, resParser.getInputStream().LA(1));

		// ResilientErrorStrategy refuses to delete closing '}' when an unclosed '{' is on the active context stack
		List<Token> braceToks = Arrays.<Token>asList(
			new CommonToken(T_RBRACE, "}"),
			new CommonToken(T_ID, "x"));
		Parser braceParser = newLangParser(atn, braceToks, new ArrayList<String>());
		braceParser.setState(atn.getDecisionState(1).stateNumber);
		ParserRuleContext outerBlock = new ParserRuleContext();
		outerBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), outerBlock));
		ParserRuleContext innerExpr = new ParserRuleContext(outerBlock, 6);
		braceParser._ctx = innerExpr;
		assertNull("ResilientErrorStrategy must protect matching closer '}'",
			resStrat.singleTokenDeletion(braceParser));

		// Non-anchor junk token BAD followed by ID IS still deleted cleanly
		List<Token> junkToks = Arrays.<Token>asList(
			new CommonToken(T_BAD, "?"),
			new CommonToken(T_ID, "x"));
		Parser junkParser = newLangParser(atn, junkToks, new ArrayList<String>());
		junkParser.setState(atn.getDecisionState(1).stateNumber);
		junkParser._ctx = new ParserRuleContext();
		Token matchedAfterDel = resStrat.singleTokenDeletion(junkParser);
		assertNotNull(matchedAfterDel);
		assertEquals(T_ID, matchedAfterDel.getType());
	}

	@Test
	public void testDelimiterScopedRecoverySetAndBalancedConsumeUntil() {
		ATN atn = buildLangAtn();
		ResilientErrorStrategy strat = new ResilientErrorStrategy();

		// 1. Nested rule frame inside a root block owning an unclosed '{' scopes recovery set to '}'
		Parser p1 = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "?")), new ArrayList<String>());
		ParserRuleContext rootBlock = new ParserRuleContext(null, -1);
		rootBlock.addChild(new TerminalNodeImpl(new CommonToken(T_LBRACE, "{"), rootBlock));
		ParserRuleContext inner = new ParserRuleContext(rootBlock, 6);
		p1._ctx = inner;
		IntervalSet recSet = strat.getErrorRecoverySet(p1);
		assertTrue("Unclosed '{' on root frame must add '}' to recovery set", recSet.contains(T_RBRACE));

		// 2. Balanced consumeUntil skips inner '{ ; }' and deeply nested '((((((((((;))))))))))' before stopping at outer ';'
		List<Token> nestedTokens = new ArrayList<Token>();
		nestedTokens.add(new CommonToken(T_BAD, "junk"));
		nestedTokens.add(new CommonToken(T_LBRACE, "{"));
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // inner semicolon: must be skipped!
		nestedTokens.add(new CommonToken(T_LPAREN, "("));
		nestedTokens.add(new CommonToken(T_RBRACE, "}")); // mismatched closer unwinds to outer '{'
		for (int i = 0; i < 10; i++) {
			nestedTokens.add(new CommonToken(T_LPAREN, "(")); // grows openStack > 8
		}
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // inside 10 parens: must be skipped!
		for (int i = 0; i < 10; i++) {
			nestedTokens.add(new CommonToken(T_RPAREN, ")"));
		}
		nestedTokens.add(new CommonToken(T_SEMI, ";")); // outer stop target!
		nestedTokens.add(new CommonToken(T_ID, "after"));

		Parser p2 = newLangParser(atn, nestedTokens, new ArrayList<String>());
		p2._ctx = new ParserRuleContext();
		strat.consumeUntil(p2, IntervalSet.of(T_SEMI));
		assertEquals(T_SEMI, p2.getInputStream().LA(1));
		assertEquals("Must stop at the outer ';' right before 'after'",
			T_ID, p2.getInputStream().LA(2));
	}

	@Test
	public void testCondenseExpectedRulesDiagnosticsAndDirectErrHandlerReassignmentSymmetry() {
		ATN atn = buildLangAtn();
		List<String> condensedErrors = new ArrayList<String>();
		Parser p = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_BAD, "???"),
			new CommonToken(T_END, "end")), condensedErrors);
		p.setState(atn.getDecisionState(1).stateNumber); // eDec expects {ID, INT, STR} == FIRST(expr)
		p._ctx = new ParserRuleContext();

		ResilientErrorStrategy condensed = new ResilientErrorStrategy(true);
		assertTrue(condensed.isCondenseExpectedRules());
		p.setErrorHandler(condensed);

		condensed.reportInputMismatch(p, new InputMismatchException(p));
		condensed.reportUnwantedToken(p);
		condensed.endErrorCondition(p);
		condensed.reportMissingToken(p);
		assertEquals(3, condensedErrors.size());
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(0),
			condensedErrors.get(0).contains("expr"));
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(1),
			condensedErrors.get(1).contains("expr"));
		assertTrue("Expected condensed rule name 'expr' in: " + condensedErrors.get(2),
			condensedErrors.get(2).contains("expr"));

		// Verify non-condensed mode delegates to standard DefaultErrorStrategy formatting
		List<String> rawErrors = new ArrayList<String>();
		Parser pRaw = newLangParser(atn, Collections.<Token>singletonList(new CommonToken(T_BAD, "???")), rawErrors);
		pRaw.setState(atn.getDecisionState(1).stateNumber);
		pRaw._ctx = new ParserRuleContext();
		ResilientErrorStrategy rawStrat = new ResilientErrorStrategy(false);
		rawStrat.reportInputMismatch(pRaw, new InputMismatchException(pRaw));
		rawStrat.reportUnwantedToken(pRaw);
		rawStrat.endErrorCondition(pRaw);
		rawStrat.reportMissingToken(pRaw);
		assertEquals(3, rawErrors.size());
		assertTrue(rawErrors.get(0).contains("ID"));

		// Seam 2 / BP-5.2: direct protected _errHandler reassignment (bypassing setErrorHandler)
		// must still invoke reportMatch() and sync() on the newly assigned strategy!
		final int[] reportMatchCalls = new int[1];
		final int[] syncCalls = new int[1];
		Parser directAssignParser = newLangParser(atn, Arrays.<Token>asList(
			new CommonToken(T_ID, "a"), new CommonToken(T_INT, "1")), new ArrayList<String>());
		directAssignParser._ctx = new ParserRuleContext();
		directAssignParser._errHandler = new DefaultErrorStrategy() {
			@Override
			public boolean isReportMatchRequired() {
				return true;
			}
			@Override
			public void reportMatch(Parser recognizer) {
				reportMatchCalls[0]++;
				super.reportMatch(recognizer);
			}
			@Override
			public void sync(Parser recognizer) throws RecognitionException {
				syncCalls[0]++;
				super.sync(recognizer);
			}
		};
		directAssignParser.setState(atn.getDecisionState(1).stateNumber);
		directAssignParser._syncLa(atn.getDecisionState(1).stateNumber);
		directAssignParser._consume(atn.getDecisionState(1).stateNumber);
		directAssignParser.consume();
		assertEquals("Direct _errHandler assignment must invoke sync()", 1, syncCalls[0]);
		assertTrue("Direct _errHandler assignment must invoke reportMatch() on consume", reportMatchCalls[0] >= 1);
	}
}
