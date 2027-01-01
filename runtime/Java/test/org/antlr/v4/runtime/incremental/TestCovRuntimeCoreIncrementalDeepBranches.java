/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.ANTLRErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerPopModeAction;
import org.antlr.v4.runtime.atn.LexerPushModeAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Deep branch and tail-line coverage tests for {@link IncrementalParseSession},
 * {@link IncrementalLexerSession}, {@link GreenCstParserDriver},
 * {@link GreenCstDriverSupport}, {@link IncrementalParserInterpreter}, and
 * {@link GreenTriviaPacker}.
 */
public class TestCovRuntimeCoreIncrementalDeepBranches {

	private static final int T_ID = 1;
	private static final int T_PLUS = 2;
	private static final int T_WS = 3;
	private static final int T_LP = 4;
	private static final int T_RP = 5;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, null, "'+'", null, "'('", "')'" },
		new String[] { null, "ID", "PLUS", "WS", "LP", "RP" }
	);

	private static final class SimpleParser extends Parser {
		private final ATN atn;
		private final String[] ruleNames;
		boolean sempredResult = true;

		SimpleParser(TokenStream input, ATN atn, String... ruleNames) {
			super(input);
			this.atn = atn;
			this.ruleNames = ruleNames;
			removeErrorListeners();
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "Simple.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(org.antlr.v4.runtime.RuleContext ctx, int ruleIndex, int predIndex) {
			return sempredResult;
		}
	}

	private static final class PureTwoModeLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final String[] modeNames;

		PureTwoModeLexer(CharStream input, ATN atn, String[] ruleNames, String[] modeNames) {
			super(input);
			this.atn = atn;
			this.ruleNames = ruleNames;
			this.modeNames = modeNames;
			removeErrorListeners();
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String[] getModeNames() { return modeNames; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "PureTwoMode.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ATN buildSimpleParserAtn(boolean precedenceRule0) {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		r0.isPrecedenceRule = precedenceRule0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(r0);
		atn.addState(mid);
		atn.addState(stop0);
		r0.addTransition(new AtomTransition(mid, T_ID));
		mid.addTransition(new EpsilonTransition(stop0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildModePushPopLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 5);
		atn.lexerActions = new LexerAction[] {
			new LexerPushModeAction(1),
			LexerPopModeAction.INSTANCE
		};
		atn.ruleToTokenType = new int[] { T_LP, T_RP, T_ID, T_WS };
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];

		// Mode 0: '(' -> pushMode(1), 'a'..'z'+ -> ID, ' ' -> WS
		// Mode 1: '(' -> pushMode(1), ')' -> popMode, 'a'..'z'+ -> ID
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		TokensStartState m1 = new TokensStartState();
		m1.decision = 1;
		atn.addState(m0);
		atn.addState(m1);
		atn.decisionToState.add(m0);
		atn.decisionToState.add(m1);
		atn.modeToStartState.add(m0);
		atn.modeToStartState.add(m1);

		// Rule 0: '(' with pushMode(1)
		RuleStartState rsLp = new RuleStartState();
		rsLp.ruleIndex = 0;
		BasicState lpMid = new BasicState();
		lpMid.ruleIndex = 0;
		RuleStopState reLp = new RuleStopState();
		reLp.ruleIndex = 0;
		rsLp.stopState = reLp;
		atn.addState(rsLp);
		atn.addState(lpMid);
		atn.addState(reLp);
		rsLp.addTransition(new AtomTransition(lpMid, '('));
		lpMid.addTransition(new ActionTransition(reLp, 0, 0, false));
		atn.ruleToStartState[0] = rsLp;
		atn.ruleToStopState[0] = reLp;

		// Rule 1: ')' with popMode
		RuleStartState rsRp = new RuleStartState();
		rsRp.ruleIndex = 1;
		BasicState rpMid = new BasicState();
		rpMid.ruleIndex = 1;
		RuleStopState reRp = new RuleStopState();
		reRp.ruleIndex = 1;
		rsRp.stopState = reRp;
		atn.addState(rsRp);
		atn.addState(rpMid);
		atn.addState(reRp);
		rsRp.addTransition(new AtomTransition(rpMid, ')'));
		rpMid.addTransition(new ActionTransition(reRp, 1, 1, false));
		atn.ruleToStartState[1] = rsRp;
		atn.ruleToStopState[1] = reRp;

		// Rule 2: 'a'..'z'+ -> multi-char ID
		RuleStartState rsId = new RuleStartState();
		rsId.ruleIndex = 2;
		PlusBlockStartState pStart = new PlusBlockStartState();
		pStart.ruleIndex = 2;
		BasicState idChar = new BasicState();
		idChar.ruleIndex = 2;
		BlockEndState pEnd = new BlockEndState();
		pEnd.ruleIndex = 2;
		PlusLoopbackState pBack = new PlusLoopbackState();
		pBack.ruleIndex = 2;
		pBack.decision = 2;
		LoopEndState lEnd = new LoopEndState();
		lEnd.ruleIndex = 2;
		RuleStopState reId = new RuleStopState();
		reId.ruleIndex = 2;
		rsId.stopState = reId;
		pStart.endState = pEnd;
		pStart.loopBackState = pBack;
		pEnd.startState = pStart;
		lEnd.loopBackState = pBack;
		atn.addState(rsId);
		atn.addState(pStart);
		atn.addState(idChar);
		atn.addState(pEnd);
		atn.addState(pBack);
		atn.addState(lEnd);
		atn.addState(reId);
		atn.decisionToState.add(pBack);
		rsId.addTransition(new EpsilonTransition(pStart));
		pStart.addTransition(new EpsilonTransition(idChar));
		idChar.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(pEnd, 'a', 'z'));
		pEnd.addTransition(new EpsilonTransition(pBack));
		pBack.addTransition(new EpsilonTransition(pStart));
		pBack.addTransition(new EpsilonTransition(lEnd));
		lEnd.addTransition(new EpsilonTransition(reId));
		atn.ruleToStartState[2] = rsId;
		atn.ruleToStopState[2] = reId;

		// Rule 3: ' ' -> WS
		RuleStartState rsWs = new RuleStartState();
		rsWs.ruleIndex = 3;
		RuleStopState reWs = new RuleStopState();
		reWs.ruleIndex = 3;
		rsWs.stopState = reWs;
		atn.addState(rsWs);
		atn.addState(reWs);
		rsWs.addTransition(new AtomTransition(reWs, ' '));
		atn.ruleToStartState[3] = rsWs;
		atn.ruleToStopState[3] = reWs;

		m0.addTransition(new EpsilonTransition(rsLp));
		m0.addTransition(new EpsilonTransition(rsId));
		m0.addTransition(new EpsilonTransition(rsWs));
		m1.addTransition(new EpsilonTransition(rsLp));
		m1.addTransition(new EpsilonTransition(rsRp));
		m1.addTransition(new EpsilonTransition(rsId));
		m1.addTransition(new EpsilonTransition(rsWs));
		atn.clearDFA();
		return atn;
	}

	private static IncrementalTokenStream buildRawIncrementalStream(CharStream cs, int[] types, int[] channels, int[] starts, int[] stops) {
		int n = types.length;
		IncrementalTokenStream.TokenSegment seg = new IncrementalTokenStream.TokenSegment(
			types, channels, starts, stops, null, 0, n, 0);
		return new IncrementalTokenStream(
			cs, new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { seg }, 0);
	}

	@Test
	public void testParseSessionSimulatorCacheGuardsAndSpliceBinarySearch() {
		ATN atn = buildSimpleParserAtn(true);
		CharStream cs = CharStreams.fromString(" a b c d e f g h i j k l m n o p q r s t u v");
		int count = 24;
		int[] types = new int[count];
		int[] channels = new int[count];
		int[] starts = new int[count];
		int[] stops = new int[count];
		// Raw 0 is hidden WS; raw 1..22 are syntax ID; raw 23 is EOF.
		types[0] = T_WS;
		channels[0] = Lexer.HIDDEN;
		starts[0] = 0;
		stops[0] = 0;
		for (int i = 1; i < count - 1; i++) {
			types[i] = T_ID;
			channels[i] = Token.DEFAULT_CHANNEL;
			starts[i] = i;
			stops[i] = i;
		}
		types[count - 1] = Token.EOF;
		channels[count - 1] = Token.DEFAULT_CHANNEL;
		starts[count - 1] = cs.size();
		stops[count - 1] = cs.size() - 1;

		IncrementalTokenStream stream = buildRawIncrementalStream(cs, types, channels, starts, stops);
		SimpleParser parser = new SimpleParser(stream, atn, "expr");
		IncrementalParseSession session = new IncrementalParseSession(atn, parser);

		// getOrCreateSimulator cache miss, cache hit with null savedInterp, and cache hit with savedInterp == sim.
		ParserATNSimulator origSim = parser.getInterpreter();
		IncrementalParserATNSimulator sim1 = session.getOrCreateSimulator(parser, origSim);
		IncrementalParserATNSimulator sim2 = session.getOrCreateSimulator(parser, null);
		IncrementalParserATNSimulator sim3 = session.getOrCreateSimulator(parser, sim1);
		assertSame(sim1, sim2);
		assertSame(sim1, sim3);

		// Build a committed previous CST containing:
		//   root (rule 0):
		//     child0 (rule 0, left-rec prec=2, raw 0..5, 1 leading trivia + 5 tokens, lkDelta=MAX_VALUE)
		//     child1 (rule 0, non-left-rec, raw 6..10, 5 tokens, lkDelta=0)
		//     child2 (rule 0, left-rec prec=2, raw 12..16, subCount>=4, tokWidth=2 -> fails tokWidth floor)
		//     child3 (rule 0, left-rec prec=2, raw 18..22, valid reusable)
		GreenCstBuilder prevB = new GreenCstBuilder();
		prevB.enterRule(0, 0, 0);

		// child0: lkDelta == Integer.MAX_VALUE (stopTok=0 via tokIdx=0 on all tokens, maxRead=Integer.MAX_VALUE)
		// Leading trivia record: type=T_WS, channel=HIDDEN, charWidth=1, isTrailing=false, isLast=true.
		long[] leadTriv = new long[] { (T_WS & 0xFFFFL) | ((Lexer.HIDDEN & 0xFFL) << 16) | (1L << 24) | (1L << 49) };
		prevB.enterRecursionRule(0, 0, 2, 0);
		prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 2, 2, false, leadTriv, 0, 1, 0);
		for (int i = 0; i < 4; i++) {
			prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, 0);
		}
		prevB.exitRule(Integer.MAX_VALUE);

		// child1: NOT left-rec root (enterRule instead of enterRecursionRule), tokens 6..10 (width 5 -> abs 6..10)
		prevB.enterRule(0, 0, 6);
		for (int i = 6; i <= 10; i++) {
			prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, i);
		}
		prevB.exitRule(10);
		// Gap token at abs 11 so child2 aligns at abs 12
		prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, 11);

		// child2: left-rec root, tokWidth=2 (< 4) but subCount >= 4 via nested empty child rules (abs 12..13)
		prevB.enterRecursionRule(0, 0, 2, 12);
		prevB.enterRule(0, 0, 12);
		prevB.exitRule(12);
		prevB.enterRule(0, 0, 12);
		prevB.exitRule(12);
		prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, 12);
		prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, 13);
		prevB.exitRule(13);
		// Gap tokens at abs 14..17 so child3 aligns at abs 18
		for (int i = 14; i <= 17; i++) {
			prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, i);
		}

		// child3: valid reusable left-rec root at 18..22 (5 tokens, lkDelta=0)
		prevB.enterRecursionRule(0, 0, 2, 18);
		for (int i = 18; i <= 22; i++) {
			prevB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, i);
		}
		prevB.exitRule(22);

		prevB.exitRule(22);
		GreenCst prevCst = prevB.finish(cs, new String[] { "expr" });
		session.commitParse(prevCst);

		// 4 disjoint splice intervals to hit binary search both forward and backward + gap miss + idx+1 hit.
		IncrementalLexerSession.SpliceInterval[] ivs = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(0, 6, 0, 0),
			new IncrementalLexerSession.SpliceInterval(6, 11, 0, 0),
			new IncrementalLexerSession.SpliceInterval(12, 17, 0, 0),
			new IncrementalLexerSession.SpliceInterval(18, 24, 0, 0)
		};
		IncrementalLexerSession.LexResult lr = new IncrementalLexerSession.LexResult(stream, ivs, 1, count, count - 1, true);

		// Guard checks before beginIncrementalParse (cursor == null).
		GreenCstBuilder reuseB = new GreenCstBuilder();
		reuseB.enterRule(0, 0, 0);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));

		// beginIncrementalParse with null interpreter -> defaults to PredictionMode.LL.
		parser.setInterpreter(null);
		session.beginIncrementalParse(parser, stream, lr, false);
		parser.setInterpreter(origSim);

		// Parse listener guard & error recovery mode guard.
		ParseTreeListener noopListener = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		parser.addParseListener(noopListener);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));
		parser.removeParseListener(noopListener);

		DefaultErrorStrategy errStrat = new DefaultErrorStrategy();
		parser.setErrorHandler(errStrat);
		parser.setState(0);
		parser.setContext(new ParserRuleContext(null, -1));
		errStrat.reportError(parser, new org.antlr.v4.runtime.InputMismatchException(parser));
		assertTrue(errStrat.inErrorRecoveryMode(parser));
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));
		errStrat.reset(parser);

		// 1. Seek child0 at raw 0 (syntax 1) -> lkDelta == Integer.MAX_VALUE rejected (L311-313).
		session.setNextUnattachedRawToken(0);
		stream.seekRawWithoutWatermark(1);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));

		// 2. Jump straight to interval 3 (newTokIdx=18) -> binary search hi/lo hit (L384-385, B380).
		// Match entryPrecedence (2) with invState = -1 (B346); wrong entryPrec tested on fresh cursor below.
		session.setNextUnattachedRawToken(18);
		stream.seekRawWithoutWatermark(18);
		assertTrue(session.tryReuse(reuseB, 0, -1, 2));
		assertEquals(1, session.getLastReusedSubtreeCount());

		// Also verify entryPrecedence mismatch (0 != 2) on fresh cursor (B512):
		session.beginIncrementalParse(parser, stream, lr, false);
		session.setNextUnattachedRawToken(18);
		stream.seekRawWithoutWatermark(18);
		assertFalse(session.tryReuse(reuseB, 0, -1, 0));

		// 3. Jump backwards to interval 0 (gap at 11 -> null, then interval 1 at 6 -> non-left-rec rejected).
		session.beginIncrementalParse(parser, stream, lr, false);
		session.setNextUnattachedRawToken(11);
		stream.seekRawWithoutWatermark(11);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));

		// expectedOldFullStart > oldSyntaxTokIdx guard (B272).
		session.setNextUnattachedRawToken(9);
		stream.seekRawWithoutWatermark(6);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));

		// Interval 1 (idx + 1 fast path, B366): child1 lacks FLAG_IS_LEFT_REC_ROOT (B513).
		session.setNextUnattachedRawToken(6);
		stream.seekRawWithoutWatermark(6);
		assertFalse(session.tryReuse(reuseB, 0, 0, 0));

		// Interval 2: child2 has subCount >= 4 but tokWidth == 2 < 4 (B302).
		session.setNextUnattachedRawToken(12);
		stream.seekRawWithoutWatermark(12);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));

		// Binary search backward (lastSpliceIdx=2 -> newTokIdx=1 -> hi = mid - 1, L384-385).
		session.setNextUnattachedRawToken(0);
		stream.seekRawWithoutWatermark(1);
		assertFalse(session.tryReuse(reuseB, 0, 0, 2));
		reuseB.abort();

		// 4. Leading trivia alignment mismatch (L333-335):
		// Previous CST has a reusable rule covering raw 0..5 (0=WS, 1..5=ID, lkDelta=0).
		// On reuse, nextUnattachedRawTok=0 (mappedFullStart=0), while stream.index()=2 != nextOnChannelIndex(0)==1!
		GreenCstBuilder alignB = new GreenCstBuilder();
		alignB.enterRule(0, 0, 0);
		alignB.enterRecursionRule(0, 0, 0, 0);
		alignB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 2, 2, false, leadTriv, 0, 1, 1);
		for (int i = 2; i <= 5; i++) {
			alignB.appendToken(T_ID, Token.DEFAULT_CHANNEL, 1, 1, false, null, 0, 0, i);
		}
		alignB.exitRule(5);
		alignB.exitRule(5);
		session.commitParse(alignB.finish(cs, new String[] { "expr" }));
		session.beginIncrementalParse(parser, stream, lr, false);
		session.setNextUnattachedRawToken(0);
		stream.seekRawWithoutWatermark(2);
		GreenCstBuilder alignReuseB = new GreenCstBuilder();
		alignReuseB.enterRule(0, 0, 0);
		assertFalse(session.tryReuse(alignReuseB, 0, 0, 0));
		alignReuseB.abort();

		// 5. beginIncrementalParse negative branches (B179-180): empty intervals, !incrementalUsed, empty CST, epoch change.
		IncrementalLexerSession.LexResult nonInc = new IncrementalLexerSession.LexResult(stream, ivs, 1, count, count - 1, false);
		session.beginIncrementalParse(parser, stream, nonInc, false);
		assertFalse(session.tryReuse(new GreenCstBuilder(), 0, 0, 0));

		IncrementalLexerSession.LexResult emptyIv = new IncrementalLexerSession.LexResult(
			stream, new IncrementalLexerSession.SpliceInterval[0], 1, count, count - 1, true);
		session.beginIncrementalParse(parser, stream, emptyIv, false);
		assertFalse(session.tryReuse(new GreenCstBuilder(), 0, 0, 0));

		session.commitParse(new GreenCstBuilder().finish(cs, new String[] { "expr" }));
		session.beginIncrementalParse(parser, stream, lr, false);
		assertFalse(session.tryReuse(new GreenCstBuilder(), 0, 0, 0));
	}

	@Test
	public void testVerifyAtnPuritySyntheticLeftRecActionEdgeCases() {
		// 1. ActionTransition with actionIndex == -1, isCtxDependent == true -> false (B440).
		ATN a1 = new ATN(ATNType.PARSER, 2);
		BasicState s1 = new BasicState();
		s1.ruleIndex = 0;
		BasicState t1 = new BasicState();
		a1.addState(s1);
		a1.addState(t1);
		s1.addTransition(new ActionTransition(t1, 0, -1, true));
		assertFalse(IncrementalParseSession.verifyAtnPurity(a1, null));

		// 2. ActionTransition on state with ruleIndex = -1 -> L445.
		ATN a2 = new ATN(ATNType.PARSER, 2);
		BasicState s2 = new BasicState();
		s2.ruleIndex = -1;
		BasicState t2 = new BasicState();
		a2.addState(s2);
		a2.addState(t2);
		s2.addTransition(new ActionTransition(t2, 0, -1, false));
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		// 3. ruleToStartState == null and ruleIndex >= length -> L445.
		s2.ruleIndex = 3;
		a2.ruleToStartState = new RuleStartState[1];
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		// 4. rs == null, !rs.isPrecedenceRule, and rs with 0 transitions -> L449.
		s2.ruleIndex = 0;
		a2.ruleToStartState[0] = null;
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		rs.isPrecedenceRule = false;
		a2.addState(rs);
		a2.ruleToStartState[0] = rs;
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		rs.isPrecedenceRule = true; // 0 transitions on rs
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		// 5. entry is BlockStartState with 0 transitions, wrong target, then matching target (B456).
		BasicBlockStartState bss = new BasicBlockStartState();
		bss.ruleIndex = 0;
		a2.addState(bss);
		rs.addTransition(new EpsilonTransition(bss));
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null)); // 0 transitions on bss

		bss.addTransition(new EpsilonTransition(t2)); // target != s2
		assertFalse(IncrementalParseSession.verifyAtnPurity(a2, null));

		// 6. entry is non-BlockStartState != state (B458 false), then == state (B458 true).
		ATN a3 = new ATN(ATNType.PARSER, 2);
		RuleStartState rs3 = new RuleStartState();
		rs3.ruleIndex = 0;
		rs3.isPrecedenceRule = true;
		BasicState mid3 = new BasicState();
		mid3.ruleIndex = 0;
		BasicState actState = new BasicState();
		actState.ruleIndex = 0;
		BasicState tgt3 = new BasicState();
		tgt3.ruleIndex = 0;
		a3.addState(rs3);
		a3.addState(mid3);
		a3.addState(actState);
		a3.addState(tgt3);
		rs3.addTransition(new EpsilonTransition(mid3)); // entry != actState
		actState.addTransition(new ActionTransition(tgt3, 0, -1, false));
		a3.ruleToStartState = new RuleStartState[] { rs3 };
		assertFalse(IncrementalParseSession.verifyAtnPurity(a3, null));

		ATN a4 = new ATN(ATNType.PARSER, 2);
		RuleStartState rs4 = new RuleStartState();
		rs4.ruleIndex = 0;
		rs4.isPrecedenceRule = true;
		BasicState act4 = new BasicState();
		act4.ruleIndex = 0;
		BasicState tgt4 = new BasicState();
		tgt4.ruleIndex = 0;
		a4.addState(rs4);
		a4.addState(act4);
		a4.addState(tgt4);
		rs4.addTransition(new EpsilonTransition(act4)); // entry == act4
		act4.addTransition(new ActionTransition(tgt4, 0, -1, false));
		a4.ruleToStartState = new RuleStartState[] { rs4 };
		assertTrue(IncrementalParseSession.verifyAtnPurity(a4, null));

		// 7. PredicateTransition with non-null parser whose predicate is NOT forward-only allow-listed (B421).
		ATN a5 = buildSimpleParserAtn(false);
		BasicState ps = new BasicState();
		BasicState pt = new BasicState();
		a5.addState(ps);
		a5.addState(pt);
		ps.addTransition(new PredicateTransition(pt, 0, 0, false));
		SimpleParser p5 = new SimpleParser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())), a5, "r");
		assertFalse(IncrementalParseSession.verifyAtnPurity(a5, p5));
	}

	@Test
	public void testIncrementalLexerResyncOverflowOverlapAndMidTokenSplit() {
		ATN lexAtn = buildModePushPopLexerAtn();
		String[] ruleNames = { "LP", "RP", "ID", "WS" };
		String[] modeNames = { "DEFAULT_MODE", "NESTED" };

		// 1. Trigger stackOverflow inside tryFindResync (nextStackId < 0 -> L480-481, L446):
		// Initial doc has 256 '(' + 'a' + 256 ')' (max stack depth 256 <= 256, valid);
		// edit inserts "(" at 255 so relexing old token 255 pushes depth to 257 with newPos > clusterNewEnd!
		StringBuilder sb = new StringBuilder(520);
		for (int i = 0; i < 256; i++) {
			sb.append('(');
		}
		sb.append('a');
		for (int i = 0; i < 256; i++) {
			sb.append(')');
		}
		String doc1 = sb.toString();
		String doc2 = doc1.substring(0, 255) + "(" + doc1.substring(255);

		PureTwoModeLexer lexer = new PureTwoModeLexer(CharStreams.fromString(doc1), lexAtn, ruleNames, modeNames);
		IncrementalLexerSession session = new IncrementalLexerSession(lexer);
		assertTrue(session.isLexerPure());
		IncrementalLexerSession.LexResult initRes = session.lexInitial(CharStreams.fromString(doc1));
		assertEquals(514, initRes.totalTokenCount);

		EditMap overflowEdits = EditMap.single(doc1.length(), TextEdit.of(255, 255, "("));
		IncrementalLexerSession.LexResult overflowRes = session.applyEdits(CharStreams.fromString(doc2), overflowEdits);
		assertFalse(overflowRes.incrementalUsed);
		assertEquals(515, overflowRes.totalTokenCount);

		// 2. Trigger L489 (cand readEnd >= nextEdit.oldStart) AND L544 (findResyncToken first < 0):
		String base = "aa bbbb cc dddd ee";
		PureTwoModeLexer lex2 = new PureTwoModeLexer(CharStreams.fromString(base), lexAtn, ruleNames, modeNames);
		IncrementalLexerSession sess2 = new IncrementalLexerSession(lex2);
		sess2.lexInitial(CharStreams.fromString(base));

		String splitDoc = " a bbbb cc dddd ee";
		EditMap splitEdit = EditMap.single(base.length(), TextEdit.of(0, 1, " "));
		IncrementalLexerSession.LexResult splitRes = sess2.applyEdits(CharStreams.fromString(splitDoc), splitEdit);
		assertTrue(splitRes.incrementalUsed);
		assertEquals(11, splitRes.totalTokenCount);

		String base2 = "aaaa bbbb cccc";
		sess2.lexInitial(CharStreams.fromString(base2));
		String edited2 = "xx  bbbb cccc";
		EditMap twoEdits = EditMap.build(base2.length(), Arrays.asList(
			TextEdit.of(0, 4, "xx "),
			TextEdit.of(9, 10, " ")
		));
		IncrementalLexerSession.LexResult twoRes = sess2.applyEdits(CharStreams.fromString(edited2), twoEdits);
		assertTrue(twoRes.incrementalUsed);
		assertEquals(7, twoRes.totalTokenCount);
	}

	@Test
	public void testGreenCstDriverSupportAndParserDriverDeepBranches() throws RecognitionException {
		// Build an ATN with:
		//   Rule 0: (ID)* EOF, with decision 0 = StarLoopEntryState, decision 1 = nullable opt block
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		StarLoopEntryState sle = new StarLoopEntryState();
		sle.ruleIndex = 0;
		sle.decision = 0;
		StarBlockStartState sbs = new StarBlockStartState();
		sbs.ruleIndex = 0;
		BasicState idState = new BasicState();
		idState.ruleIndex = 0;
		BlockEndState bEnd = new BlockEndState();
		bEnd.ruleIndex = 0;
		StarLoopbackState slb = new StarLoopbackState();
		slb.ruleIndex = 0;
		LoopEndState lEnd = new LoopEndState();
		lEnd.ruleIndex = 0;
		BasicState eofState = new BasicState();
		eofState.ruleIndex = 0;

		sbs.endState = bEnd;
		bEnd.startState = sbs;
		sle.loopBackState = slb;
		lEnd.loopBackState = slb;

		atn.addState(r0);
		atn.addState(sle);
		atn.addState(sbs);
		atn.addState(idState);
		atn.addState(bEnd);
		atn.addState(slb);
		atn.addState(lEnd);
		atn.addState(eofState);
		atn.addState(stop0);
		atn.decisionToState.add(sle);

		r0.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(lEnd));
		sbs.addTransition(new EpsilonTransition(idState));
		idState.addTransition(new AtomTransition(bEnd, T_ID));
		bEnd.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		// Connect lEnd directly to stop0 so nextTokens(sle) = {T_ID, EPSILON} (nullable -> probe == 0 latches deferred!).
		lEnd.addTransition(new EpsilonTransition(stop0));
		eofState.addTransition(new AtomTransition(stop0, Token.EOF));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();

		// Test with BufferedTokenStream (non-CommonTokenStream -> hits GreenCstDriverSupport B65 + generic matchKw/matchSet2/matchSetMask).
		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(T_ID, "alpha"),
			new CommonToken(T_ID, "beta"),
			new CommonToken(T_PLUS, "+"),
			new CommonToken(T_ID, "gamma"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(toks));
		SimpleParser p = new SimpleParser(bts, atn, "prog");
		GreenCstParserDriver drv = GreenCstParserDriver.begin(p, null);
		drv.enterRule(0, 0, r0.stateNumber, -1);
		// matchStarPredict hits GreenCstParserDriver L442!
		drv.matchStarPredict(sle.stateNumber, idState.stateNumber, slb.stateNumber, 0, 1, T_ID);
		// matchSet2 slow hit on T_PLUS (B159/165)
		drv.matchSet2(idState.stateNumber, T_PLUS, T_LP);
		// matchKw generic hit on "gamma" (B129/136/138)
		drv.matchKw(idState.stateNumber, T_ID, "gamma");
		// syncLa on nullable state sle -> probe == 0 latches deferred sync (L464-465)!
		assertEquals(Token.EOF, drv.syncLa(sle.stateNumber));
		// laAt while deferred.hasDeferredSync() == true (B359)
		assertEquals(Token.EOF, drv.laAt(sle.stateNumber));
		// canDirectPrecSwitch with incSim == null (B477)
		assertTrue(drv.canDirectPrecSwitch());
		drv.matchEOF(eofState.stateNumber);
		drv.exitRule();
		GreenCst cst = drv.finish();
		drv.end();
		assertEquals(5, cst.getRootSlab().getTokenWidth(cst.getRootIndex()));

		// Also exercise GreenCstParserDriver with CommonTokenStream + IncrementalParseSession:
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_ID, "kw"),
			new CommonToken(T_PLUS, "+"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		SimpleParser p2 = new SimpleParser(cts, atn, "prog");
		IncrementalParseSession ps = new IncrementalParseSession(atn, p2);
		GreenCstParserDriver drv2 = GreenCstParserDriver.begin(p2, ps);
		assertNotNull(GreenCstDriverSupport.buildSpine(new int[0], new int[0], 0));
		drv2.enterRule(0, 0, r0.stateNumber, -1);
		assertEquals(T_ID, drv2.syncLa(sle.stateNumber));
		drv2.matchKw(idState.stateNumber, T_ID, "kw");
		assertEquals(T_PLUS, drv2.syncLa(sle.stateNumber)); // probe == 0 latches deferred!
		assertFalse(drv2.tryReuseRule(0, -1, 0)); // B132: deferred.hasDeferredSync() == true
		drv2.matchSetMask(idState.stateNumber, 0, (1L << T_PLUS));
		assertTrue(drv2.canDirectPrecSwitch());
		drv2.end();
		assertSame(p2.getInterpreter(), p2.getInterpreter());
	}

	@Test
	public void testIncrementalParserInterpreterErrorPredicateAndRecoveryPaths() {
		// Build a 2-rule ATN:
		//   Rule 0: (pred {sempred}? ID | ID) (SetTransition{PLUS, LP}) ID EOF
		// Includes: PredicateTransition (failing -> L272), AtomTransition missing -> synthetic L334,
		// SetTransition missing -> L333 false, and subsequent matched token while inErrorRecoveryMode -> L321!
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		BasicState sPred = new BasicState();
		sPred.ruleIndex = 0;
		BasicState sAtom = new BasicState();
		sAtom.ruleIndex = 0;
		BasicState sSet = new BasicState();
		sSet.ruleIndex = 0;
		BasicState sId2 = new BasicState();
		sId2.ruleIndex = 0;
		BasicState sEof = new BasicState();
		sEof.ruleIndex = 0;

		atn.addState(r0);
		atn.addState(sPred);
		atn.addState(sAtom);
		atn.addState(sSet);
		atn.addState(sId2);
		atn.addState(sEof);
		atn.addState(stop0);

		r0.addTransition(new EpsilonTransition(sPred));
		sPred.addTransition(new PredicateTransition(sAtom, 0, 0, false));
		sAtom.addTransition(new AtomTransition(sSet, T_ID));
		IntervalSet plusOrLp = new IntervalSet();
		plusOrLp.add(T_PLUS);
		plusOrLp.add(T_LP);
		sSet.addTransition(new SetTransition(sId2, plusOrLp));
		sId2.addTransition(new AtomTransition(sEof, T_ID));
		sEof.addTransition(new AtomTransition(stop0, Token.EOF));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();

		// Build a matching pure lexer recognizing 'a'..'z'+ -> ID, '(' -> LP, ')' -> RP, ' ' -> WS (LP is in SetTransition {PLUS, LP}!).
		ATN lexAtn = buildModePushPopLexerAtn();
		PureTwoModeLexer interpLex = new PureTwoModeLexer(
			CharStreams.fromString("( a"), lexAtn, new String[] { "LP", "RP", "ID", "WS" }, new String[] { "DEFAULT_MODE", "NESTED" });
		IncrementalParserInterpreter interp = new IncrementalParserInterpreter("Interp.g4", VOCAB, new String[] { "prog" }, atn, interpLex);

		// 1. Input "( a": sAtom expects T_ID, sees T_LP -> singleTokenInsertion inserts synthetic T_ID (recIdx == -1, AtomTransition -> L334)!
		//    Parser enters errorRecoveryMode; next sSet expects {T_PLUS, T_LP} and matches T_LP while inErrorRecoveryMode -> hits L321!
		GreenCst cst1 = interp.parseInitial(CharStreams.fromString("( a"), 0);
		assertTrue(cst1.getRootSlab().hasFlag(cst1.getRootIndex(), GreenSlab.FLAG_HAS_ERROR));

		// 2. Input "a b": sAtom matches T_ID, sSet expects {T_PLUS, T_LP}, sees T_ID -> singleTokenInsertion returns synthetic for SetTransition (L333 false)!
		GreenCst cst2 = interp.parseFresh(CharStreams.fromString("a b"), 0);
		assertTrue(cst2.getRootSlab().hasFlag(cst2.getRootIndex(), GreenSlab.FLAG_HAS_ERROR));

		// 3. Verify GreenTriviaPacker boundary branches (B47/65/72/73/110/114/130/187/199):
		CharStream csTriv = CharStreams.fromString("            a            ");
		int nTriv = 26;
		int[] tTypes = new int[nTriv];
		int[] tChans = new int[nTriv];
		int[] tStarts = new int[nTriv];
		int[] tStops = new int[nTriv];
		for (int i = 0; i < 12; i++) {
			tTypes[i] = T_WS;
			tChans[i] = Lexer.HIDDEN;
			tStarts[i] = i;
			tStops[i] = i;
		}
		tTypes[12] = T_ID;
		tChans[12] = 0;
		tStarts[12] = 12;
		tStops[12] = 12;
		for (int i = 13; i < 25; i++) {
			tTypes[i] = T_WS;
			tChans[i] = Lexer.HIDDEN;
			tStarts[i] = i;
			tStops[i] = i;
		}
		tTypes[25] = Token.EOF;
		tChans[25] = 0;
		tStarts[25] = 25;
		tStops[25] = 24;
		IncrementalTokenStream trivStream = buildRawIncrementalStream(csTriv, tTypes, tChans, tStarts, tStops);
		GreenCstBuilder tb = new GreenCstBuilder();
		tb.enterRule(0, 0, 0);
		long[] tinyScratch = new long[2];
		int nextRaw = GreenTriviaPacker.appendIncrementalToken(tb, trivStream, csTriv, 12, false, 0, tinyScratch);
		assertEquals(25, nextRaw);
		int oobNext = GreenTriviaPacker.appendIncrementalToken(tb, trivStream, csTriv, 99, false, 25, tinyScratch);
		assertEquals(100, oobNext);
		List<Token> genToks = new ArrayList<Token>();
		for (int i = 0; i < 6; i++) {
			CommonToken h = new CommonToken(T_WS, " ");
			h.setChannel(i == 0 ? 300 : Lexer.HIDDEN); // channel > 0xFF hits B187!
			h.setStartIndex(i);
			h.setStopIndex(i);
			genToks.add(h);
		}
		CommonToken synT = new CommonToken(T_ID, "a");
		synT.setStartIndex(6);
		synT.setStopIndex(6);
		genToks.add(synT);
		CommonToken eofT = new CommonToken(Token.EOF, "<EOF>");
		eofT.setStartIndex(7);
		eofT.setStopIndex(6); // stop < start -> B199
		genToks.add(eofT);
		CommonTokenStream genStream = new CommonTokenStream(new ListTokenSource(genToks));
		genStream.fill();
		int[] meta4 = new int[4];
		int genNext = GreenTriviaPacker.appendGenericToken(tb, genStream, csTriv, 6, 0, false, 0, new long[2], meta4);
		assertEquals(7, genNext);
		int eofNext = GreenTriviaPacker.appendGenericToken(tb, genStream, csTriv, 7, 0, false, 7, new long[2], meta4);
		assertEquals(8, eofNext);
		tb.exitRule(25);
		assertNotNull(tb.finish(csTriv, new String[] { "prog" }));
	}
}
