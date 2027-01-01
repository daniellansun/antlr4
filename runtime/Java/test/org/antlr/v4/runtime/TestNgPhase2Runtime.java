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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTokens;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Runtime unit tests for Phase P2 ({@code NG7} / {@code NG8}):
 * {@link DelimiterRecoveryTable}, {@link ErrorMessageContext},
 * {@link ErrorMessageCatalog}, {@link ResilientErrorStrategy} upgrades, and
 * {@link BoundedRepairErrorStrategy}.
 */
public class TestNgPhase2Runtime {

	private static final int T_BEGIN = 1;
	private static final int T_END = 2;
	private static final int T_SEMI = 3;
	private static final int T_ID = 4;
	private static final int T_EQ = 5;
	private static final int T_INT = 6;
	private static final int T_STOP = 7;
	private static final int T_BAD = 8;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'begin'", "'end'", "';'", null, "'='", null, "'stop'", null },
		new String[] { null, "BEGIN", "END", "SEMI", "ID", "EQ", "INT", "STOP", "BAD" }
	);

	private static class MiniParser extends Parser {
		private final ATN atn;

		MiniParser(TokenStream input, ATN atn, final List<String> errors) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
			removeErrorListeners();
			if (errors != null) {
				addErrorListener(new BaseErrorListener() {
					@Override
					public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
						errors.add(msg);
					}
				});
			}
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "stmt" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	/** Builds linear rule: stmt : ID '=' INT ';' EOF */
	private static ATN buildAssignAtn() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		RuleStartState start = addState(atn, new RuleStartState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		start.stopState = stop;
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		BasicState sEq = addState(atn, new BasicState(), 0);
		BasicState sInt = addState(atn, new BasicState(), 0);
		BasicState sSemi = addState(atn, new BasicState(), 0);
		BasicState sEof = addState(atn, new BasicState(), 0);
		start.addTransition(new AtomTransition(sEq, T_ID));
		sEq.addTransition(new AtomTransition(sInt, T_EQ));
		sInt.addTransition(new AtomTransition(sSemi, T_INT));
		sSemi.addTransition(new AtomTransition(sEof, T_SEMI));
		sEof.addTransition(new AtomTransition(stop, Token.EOF));
		atn.clearDFA();
		return atn;
	}

	@Test
	public void ng7DelimiterRecoveryTableValidationAndSubruleScan() {
		// Strict builder validation
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().pair(T_BEGIN, T_BEGIN));
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().pair(Token.EOF, T_END));
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().editCost(T_ID, 0, 1));
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().editCost(T_ID, 1, 0));
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().editCost(Token.EOF, 1, 1));
		assertThrows(IllegalArgumentException.class, () -> DelimiterRecoveryTable.builder().panicStopAnchor(Token.INVALID_TYPE));

		DelimiterRecoveryTable table = DelimiterRecoveryTable.builder()
			.pair(T_BEGIN, T_END)
			.anchor(T_SEMI)
			.panicStopAnchor(T_STOP)
			.editCost(T_EQ, 2, 3)
			.build();
		assertTrue(table.isOpener(T_BEGIN));
		assertTrue(table.isCloser(T_END));
		assertEquals(T_END, table.matchingCloser(T_BEGIN));
		assertEquals(T_BEGIN, table.matchingOpener(T_END));
		assertTrue(table.isAnchor(T_SEMI));
		assertTrue(table.isPanicStopAnchor(T_STOP));
		assertEquals(2, table.insertCost(T_EQ));
		assertEquals(3, table.deleteCost(T_EQ));
		assertEquals(Integer.MAX_VALUE, table.deleteCost(T_STOP));
		assertEquals(Integer.MAX_VALUE, table.insertCost(Token.EOF));

		// Subrule-nested opener protection via SmallChildList.rawGet (zero materialization)
		ATN atn = buildAssignAtn();
		CommonTokenStream ts = streamOfTokens(new CommonToken(T_END, "end"), new CommonToken(T_ID, "x"));
		MiniParser p = new MiniParser(ts, atn, new ArrayList<String>());
		ResilientErrorStrategy strat = new ResilientErrorStrategy(false, table);
		p.setErrorHandler(strat);
		p.setState(0);
		ParserRuleContext outer = new ParserRuleContext();
		ParserRuleContext sub = new ParserRuleContext(outer, 0);
		sub.children = SmallChildList.ofRawToken(sub, new CommonToken(T_BEGIN, "begin"));
		outer.addChild(sub);
		p._ctx = outer;
		// Opener inside subrule protects T_END from single-token deletion
		assertNull(strat.singleTokenDeletion(p));
		assertEquals(T_END, strat.findRecoveryStopToken(p, outer));

		// panicStopAnchor halts balanced consumeUntil at depth 0
		CommonTokenStream ts2 = streamOfTokens(
			new CommonToken(T_BAD, "a"), new CommonToken(T_BEGIN, "begin"),
			new CommonToken(T_STOP, "stop"), new CommonToken(T_END, "end"),
			new CommonToken(T_STOP, "stop"), new CommonToken(T_ID, "after"));
		MiniParser p2 = new MiniParser(ts2, atn, null);
		p2._ctx = new ParserRuleContext();
		p2.setErrorHandler(strat);
		strat.consumeUntil(p2, IntervalSet.of(T_SEMI));
		// Skips inner 'stop' inside begin..end, halts at depth-0 'stop'
		assertEquals(4, ts2.index());
		assertEquals(T_STOP, ts2.LA(1));
	}

	@Test
	public void ng8ErrorMessageContextSanitizationAndMinErrorDistance() {
		ATN atn = buildAssignAtn();
		StringBuilder big = new StringBuilder();
		for (int i = 0; i < 200; i++) {
			big.append('A');
		}
		CommonToken badTok = new CommonToken(T_BAD, "\u001b[31merr\r\n" + big.toString());
		badTok.setLine(7);
		badTok.setCharPositionInLine(4);
		MiniParser p = new MiniParser(streamOfTokens(badTok), atn, new ArrayList<String>());

		ErrorMessageContext ctx = new ErrorMessageContext(
			p, 0, 1, -1, 2, ErrorMessageContext.SiteKind.MATCH,
			T_EQ, T_BAD, IntervalSet.of(T_EQ), null, badTok);
		String found = ctx.formatFound();
		assertFalse("ANSI ESC must be escaped", found.indexOf('\u001b') >= 0);
		assertFalse("CR/LF must be escaped", found.indexOf('\n') >= 0 || found.indexOf('\r') >= 0);
		assertTrue("Must contain escaped ANSI sequence", found.contains("\\u001b"));
		assertTrue("Must truncate with ellipsis", found.endsWith("...'"));
		assertTrue("Must respect 128-char cap (+quotes/ellipsis)", found.length() <= 136);
		assertEquals("stmt", ctx.formatRule());
		assertEquals(7, ctx.getLine());
		assertEquals(4, ctx.getCharPositionInLine());

		// Surrogate pair boundary check: must not produce lone high surrogate
		StringBuilder surr = new StringBuilder();
		for (int i = 0; i < 63; i++) {
			surr.append('x');
		}
		surr.append("\uD83D\uDE00\uD83D\uDE00");
		String sanSurr = ErrorMessageContext.sanitize(surr.toString(), 64);
		assertTrue(sanSurr.endsWith("..."));
		assertFalse(Character.isHighSurrogate(sanSurr.charAt(sanSurr.length() - 4)));

		// ResilientErrorStrategy messageCatalog + minErrorDistance
		final List<String> errors = new ArrayList<String>();
		MiniParser p2 = new MiniParser(streamOfTokens(
			new CommonToken(T_BAD, "bad1"), new CommonToken(T_BAD, "bad2")), atn, errors);
		ResilientErrorStrategy strat = new ResilientErrorStrategy(false, null, new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext c) {
				return "CUSTOM:" + c.formatRule() + ":" + c.formatFound();
			}
		});
		strat.setMinErrorDistance(3);
		p2.setErrorHandler(strat);
		p2._ctx = new ParserRuleContext();
		p2.setState(0);
		strat.reportMissingToken(p2);
		assertEquals(1, errors.size());
		assertEquals("CUSTOM:stmt:'bad1'", errors.get(0));
		strat.endErrorCondition(p2);
		p2.consume(); // index 1 (< minErrorDistance 3)
		strat.reportMissingToken(p2);
		assertEquals("Error within minErrorDistance must be suppressed", 1, errors.size());
	}

	@Test
	public void ng7BoundedRepairPlanExecutionAndFastSync() {
		ATN atn = buildAssignAtn();
		// States: 0(ID)->2(EQ)->3(INT)->4(SEMI)->5(EOF)->1(stop)
		BoundedRepairErrorStrategy strat = new BoundedRepairErrorStrategy();
		assertThrows(IllegalArgumentException.class, () -> strat.setMaxEdits(0));
		assertThrows(IllegalArgumentException.class, () -> strat.setMaxEdits(5));
		assertThrows(IllegalArgumentException.class, () -> strat.setShiftHorizon(1));
		assertThrows(IllegalArgumentException.class, () -> strat.setShiftHorizon(6));
		assertThrows(IllegalArgumentException.class, () -> strat.setMaxExpandedNodes(8));
		assertThrows(IllegalArgumentException.class, () -> strat.setMaxTotalRepairNodesPerParse(64));

		// Case 1: [Delete x 2, Shift('=')] -> real '=' must NOT become ErrorNode!
		List<String> errs1 = new ArrayList<String>();
		CommonTokenStream ts1 = streamOfTokens(
			new CommonToken(T_ID, "x"),
			new CommonToken(T_BAD, "@1"), new CommonToken(T_BAD, "@2"),
			new CommonToken(T_EQ, "="), new CommonToken(T_INT, "42"), new CommonToken(T_SEMI, ";"));
		MiniParser p1 = new MiniParser(ts1, atn, errs1);
		p1.setErrorHandler(strat);
		assertSame("Exact BoundedRepairErrorStrategy must share fastErrorHandler for valid-input neutrality",
			strat, p1.fastErrorHandler);
		assertSame("BoundedRepairErrorStrategy must remain eligible for fastDirectPrecHandler",
			strat, p1.fastDirectPrecHandler);
		ParserRuleContext root1 = new ParserRuleContext();
		p1._ctx = root1;
		p1.setState(0);
		p1.match(T_ID);
		p1.setState(2);
		Token eqTok = p1.match(T_EQ);
		assertEquals(T_EQ, eqTok.getType());
		assertEquals("=", eqTok.getText());
		assertFalse("endErrorCondition must run before consuming real matched token", strat.inErrorRecoveryMode(p1));
		assertEquals(1, errs1.size());
		// Verify last child of root1 is a normal TerminalNode (NOT ErrorNode) for '='
		ParseTree lastChild = root1.getChild(root1.getChildCount() - 1);
		assertTrue("Real matched '=' must be TerminalNode", lastChild instanceof TerminalNode);
		assertFalse("Real matched '=' must NOT be ErrorNode", lastChild instanceof ErrorNode);

		// Case 2: Straight-line multi-insert [Insert('='), Insert(INT)] before ';'
		List<String> errs2 = new ArrayList<String>();
		CommonTokenStream ts2 = streamOfTokens(
			new CommonToken(T_ID, "x"), new CommonToken(T_SEMI, ";"));
		MiniParser p2 = new MiniParser(ts2, atn, errs2);
		BoundedRepairErrorStrategy strat2 = new BoundedRepairErrorStrategy();
		strat2.setShiftHorizon(2);
		p2.setErrorHandler(strat2);
		p2._ctx = new ParserRuleContext();
		p2.setState(0);
		p2.match(T_ID);
		p2.setState(2);
		Token insEq = p2.match(T_EQ);
		assertEquals(T_EQ, insEq.getType());
		assertTrue(insEq.getText().contains("missing"));
		p2.setState(3);
		Token insInt = p2.match(T_INT);
		assertEquals(T_INT, insInt.getType());
		assertTrue(insInt.getText().contains("missing"));
		p2.setState(4);
		Token realSemi = p2.match(T_SEMI);
		assertEquals(T_SEMI, realSemi.getType());
		assertEquals(";", realSemi.getText());
		assertFalse(strat2.inErrorRecoveryMode(p2));
		assertEquals("Single combined error reported for straight-line multi-insert", 1, errs2.size());

		// Case 3: Substitution [Delete(BAD), Insert('=')] keeping errorRecoveryMode until next real Shift
		List<String> errs3 = new ArrayList<String>();
		CommonTokenStream ts3 = streamOfTokens(
			new CommonToken(T_ID, "x"), new CommonToken(T_BAD, ":="),
			new CommonToken(T_INT, "7"), new CommonToken(T_SEMI, ";"));
		MiniParser p3 = new MiniParser(ts3, atn, errs3);
		BoundedRepairErrorStrategy strat3 = new BoundedRepairErrorStrategy();
		p3.setErrorHandler(strat3);
		p3._ctx = new ParserRuleContext();
		p3.setState(0);
		p3.match(T_ID);
		p3.setState(2);
		Token subEq = p3.match(T_EQ);
		assertEquals(T_EQ, subEq.getType());
		assertTrue("Substitution keeps errorRecoveryMode until next real Shift", strat3.inErrorRecoveryMode(p3));
		p3.setState(3);
		Token realInt = p3.match(T_INT);
		assertEquals("7", realInt.getText());
		assertFalse("Real Shift clears errorRecoveryMode", strat3.inErrorRecoveryMode(p3));
		assertEquals(1, errs3.size());
		assertTrue(strat3.getTotalNodesExpandedThisParse() > 0);
		assertNotNull(p3.getErrorHandler());

		// Case 4: Failed repair search MUST still charge expanded nodes to parse budget (anti-DoS)
		CommonTokenStream tsFail = streamOfTokens(
			new CommonToken(T_BAD, "b1"), new CommonToken(T_BAD, "b2"),
			new CommonToken(T_BAD, "b3"), new CommonToken(T_BAD, "b4"),
			new CommonToken(T_BAD, "b5"), new CommonToken(T_BAD, "b6"));
		MiniParser pFail = new MiniParser(tsFail, atn, new ArrayList<String>());
		BoundedRepairErrorStrategy stratFail = new BoundedRepairErrorStrategy();
		stratFail.setMaxEdits(1);
		pFail.setErrorHandler(stratFail);
		pFail._ctx = new ParserRuleContext();
		pFail.setState(2);
		assertThrows(InputMismatchException.class, () -> stratFail.recoverInline(pFail));
		assertTrue("Failed repair search must charge totalNodesExpandedThisParse",
			stratFail.getTotalNodesExpandedThisParse() > 0);
	}

	@Test
	public void ng7ResilientDeepSubruleAndBidiEscapingAndSoftKeywordCatalog() {
		ATN atn = buildAssignAtn();
		// Multi-opener + >8-child subrule scan in ResilientErrorStrategy
		DelimiterRecoveryTable table = DelimiterRecoveryTable.builder()
			.pair(T_BEGIN, T_END)
			.build();
		CommonTokenStream ts = streamOfTokens(new CommonToken(T_END, "end"), new CommonToken(T_ID, "x"));
		MiniParser p = new MiniParser(ts, atn, new ArrayList<String>());
		ResilientErrorStrategy strat = new ResilientErrorStrategy(false, table);
		p.setErrorHandler(strat);
		p.setState(0);
		ParserRuleContext outer = new ParserRuleContext();
		ParserRuleContext wide = new ParserRuleContext(outer, 0);
		for (int i = 0; i < 10; i++) {
			wide.addChild(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_ID, "k" + i)));
		}
		wide.addChild(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_BEGIN, "begin"))); // child #10 (> 8)
		outer.addChild(wide);
		p._ctx = outer;
		assertEquals("Opener beyond child index 8 in subrule must still protect matching closer",
			T_END, strat.findRecoveryStopToken(p, outer));

		// ErrorMessageContext BiDi control escaping & null vocabulary safety
		String bidi = "ok\u202Eevil\u2066\u200F\u061Cend";
		String san = ErrorMessageContext.sanitize(bidi, 128);
		assertFalse("BiDi RLO U+202E must be escaped", san.indexOf('\u202E') >= 0);
		assertFalse("BiDi LRI U+2066 must be escaped", san.indexOf('\u2066') >= 0);
		assertFalse("BiDi RLM U+200F must be escaped", san.indexOf('\u200F') >= 0);
		assertFalse("BiDi ALM U+061C must be escaped", san.indexOf('\u061C') >= 0);
		assertTrue(san.contains("\\u202e"));

		MiniParser nullVocabParser = new MiniParser(ts, atn, null) {
			@Override public Vocabulary getVocabulary() { return null; }
		};
		ErrorMessageContext nullVocabCtx = new ErrorMessageContext(
			nullVocabParser, 0, 1, -1, 0, ErrorMessageContext.SiteKind.MATCH,
			T_EQ, T_END, IntervalSet.of(T_EQ), null, new CommonToken(T_END, "end"));
		assertEquals(String.valueOf(T_END), nullVocabCtx.formatFoundType());
		assertTrue(nullVocabCtx.formatExpected().contains(String.valueOf(T_EQ)));

		// SoftKeywordSupport catalog formatting when ResilientErrorStrategy has messageCatalog
		final List<String> catMsgs = new ArrayList<String>();
		CommonTokenStream kwTs = streamOfTokens(new CommonToken(T_ID, "wrong"));
		MiniParser kwParser = new MiniParser(kwTs, atn, catMsgs);
		ResilientErrorStrategy kwStrat = new ResilientErrorStrategy(false, null, new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "SOFT:" + ctx.getSiteKind() + ":" + ctx.formatFound();
			}
		});
		kwParser.setErrorHandler(kwStrat);
		kwParser._ctx = new ParserRuleContext();
		kwParser.setState(0);
		SoftKeywordSupport.matchKw(kwParser, 0, T_ID, "var");
		assertEquals(1, catMsgs.size());
		assertEquals("SOFT:MATCH:'wrong'", catMsgs.get(0));

		// Custom ResilientErrorStrategy subclass overriding sync(Parser) must NOT be bypassed by _syncLa fast path
		final int[] customSyncCalls = new int[1];
		CommonTokenStream subTs = streamOfTokens(new CommonToken(T_ID, "x"), new CommonToken(T_EQ, "="),
			new CommonToken(T_INT, "1"), new CommonToken(T_SEMI, ";"));
		MiniParser subParser = new MiniParser(subTs, atn, new ArrayList<String>());
		subParser.setErrorHandler(new ResilientErrorStrategy() {
			@Override
			public void sync(Parser recognizer) {
				customSyncCalls[0]++;
				super.sync(recognizer);
			}
		});
		subParser._ctx = new ParserRuleContext();
		subParser.setState(0);
		assertEquals(T_ID, subParser._syncLa(0));
		assertEquals("Custom ResilientErrorStrategy subclass sync(Parser) must be invoked", 1, customSyncCalls[0]);

		// Concurrent ATN.setMaxDfaStates install/clear must stay race-free and clear cleanly
		final boolean[] evictorOk = new boolean[] { true };
		Thread[] threads = new Thread[4];
		for (int ti = 0; ti < threads.length; ti++) {
			threads[ti] = new Thread(() -> {
				ATN localAtn = buildAssignAtn();
				for (int iter = 0; iter < 50; iter++) {
					localAtn.setMaxDfaStates(16);
					if (localAtn.getMaxDfaStates() != 16) {
						evictorOk[0] = false;
					}
					localAtn.setMaxDfaStates(0);
					if (localAtn.getMaxDfaStates() != 0) {
						evictorOk[0] = false;
					}
				}
			});
			threads[ti].start();
		}
		for (Thread th : threads) {
			try {
				th.join(5000);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("Concurrent setMaxDfaStates install/clear must preserve per-ATN stats visibility", evictorOk[0]);
	}
}
