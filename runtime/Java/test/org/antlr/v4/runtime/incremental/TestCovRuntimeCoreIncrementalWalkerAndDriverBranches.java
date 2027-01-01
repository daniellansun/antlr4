/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.InputMismatchException;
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
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted Pass-2 coverage tests for {@link IncrementalLexerWalker},
 * {@link IncrementalParseSession}, {@link GreenCstDriverSupport},
 * {@link GreenCstParserDriver}, and {@link IncrementalParserInterpreter}.
 */
public class TestCovRuntimeCoreIncrementalWalkerAndDriverBranches {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", null },
		new String[] { null, "A", "B", "WS" }
	);

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;

		SimpleLexer(CharStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "WalkLex.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class SimpleParser extends Parser {
		private final ATN atn;

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "prog", "sub" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "WalkParse.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ATN buildAbLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		atn.ruleToTokenType = new int[] { T_A, T_B };
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);
		int[] chars = { 'a', 'b' };
		for (int i = 0; i < 2; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState re = new RuleStopState();
			re.ruleIndex = i;
			rs.stopState = re;
			atn.addState(rs);
			atn.addState(re);
			rs.addTransition(new AtomTransition(re, chars[i]));
			m0.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = re;
		}
		atn.clearDFA();
		return atn;
	}

	private static ATN buildNullableLoopParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		RuleStopState stop0 = new RuleStopState();
		r0.stopState = stop0;
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.decision = 0;
		StarBlockStartState sbs = new StarBlockStartState();
		BasicState sA = new BasicState();
		BlockEndState bEnd = new BlockEndState();
		StarLoopbackState slb = new StarLoopbackState();
		LoopEndState lEnd = new LoopEndState();
		sbs.endState = bEnd;
		bEnd.startState = sbs;
		sle.loopBackState = slb;
		lEnd.loopBackState = slb;
		ATNState[] all = { r0, sle, sbs, sA, bEnd, slb, lEnd, stop0 };
		for (ATNState st : all) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		atn.decisionToState.add(sle);
		r0.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(lEnd));
		sbs.addTransition(new EpsilonTransition(sA));
		sA.addTransition(new AtomTransition(bEnd, T_A));
		bEnd.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		lEnd.addTransition(new EpsilonTransition(stop0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testIncrementalLexerWalkerAllLinesAndBranches() {
		CharStream cs = CharStreams.fromString("abcdefghij");
		IncrementalLexerWalker.TrackingCharStream tracking = new IncrementalLexerWalker.TrackingCharStream(cs);
		// L95 size(), L100 getSourceName(), B64 LA(<=0)
		assertEquals(10, tracking.size());
		assertNotNull(tracking.getSourceName());
		assertEquals(0, tracking.LA(0));
		assertEquals(CharStream.EOF, tracking.LA(-1));

		// L57 consume() when cur > maxInspected!
		tracking.seek(3);
		tracking.resetTracker(0);
		tracking.consume();
		assertEquals(3, tracking.getMaxInspected());

		// L123 (tok.getStopIndex() > readEnd) AND L126 (tracking.index() > readEnd) in nextTrackedToken!
		ATN lexAtn = buildAbLexerAtn();
		final int[] mode = new int[1];
		Lexer customLex = new Lexer(tracking) {
			@Override
			public Token nextToken() {
				if (mode[0] == 0) {
					CommonToken t = new CommonToken(T_A, "a");
					t.setStartIndex(0);
					t.setStopIndex(7); // stopIndex (7) > readEnd (0) -> L123!
					return t;
				}
				tracking.seek(9); // tracking.index() (9) > readEnd (0) -> L126!
				CommonToken t = new CommonToken(T_B, "b");
				t.setStartIndex(0);
				t.setStopIndex(1);
				return t;
			}
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "CustomWalk.g4"; }
			@Override public ATN getATN() { return lexAtn; }
		};
		int[] range = new int[2];
		tracking.seek(0);
		mode[0] = 0;
		Token t0 = IncrementalLexerWalker.nextTrackedToken(customLex, tracking, range);
		assertEquals(T_A, t0.getType());
		assertEquals(7, range[1]);

		tracking.seek(0);
		mode[0] = 1;
		Token t1 = IncrementalLexerWalker.nextTrackedToken(customLex, tracking, range);
		assertEquals(T_B, t1.getType());
		assertEquals(9, range[1]);
	}

	@Test
	public void testParseSessionTriviaMismatchEofAppendedAndAtnNullStartState() {
		ATN atn = buildNullableLoopParserAtn();
		CharStream cs = CharStreams.fromString(" a b c d e f g h");
		int count = 10;
		int[] types = { T_WS, T_A, T_A, T_A, T_A, T_A, T_A, T_A, T_A, Token.EOF };
		int[] chans = { Lexer.HIDDEN, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
		int[] starts = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 };
		int[] stops = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 8 };
		IncrementalTokenStream stream = new IncrementalTokenStream(
			cs, new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] {
				new IncrementalTokenStream.TokenSegment(types, chans, starts, stops, null, 0, count, 0)
			}, 0);
		SimpleParser parser = new SimpleParser(stream, atn);
		IncrementalParseSession session = new IncrementalParseSession(atn, parser);

		// Build previous CST with child rule covering raw 0..5 (1 leading trivia + 5 syntax tokens, width=6, lkDelta=0).
		long[] leadTriv = new long[] { (T_WS & 0xFFFFL) | ((Lexer.HIDDEN & 0xFFL) << 16) | (1L << 24) | (1L << 49) };
		GreenCstBuilder prevB = new GreenCstBuilder();
		prevB.enterRule(0, 0, 0);
		prevB.enterRule(0, 0, 0);
		prevB.appendToken(T_A, 0, 2, 2, false, leadTriv, 0, 1, 1);
		for (int i = 2; i <= 5; i++) {
			prevB.appendToken(T_A, 0, 1, 1, false, null, 0, 0, i);
		}
		prevB.exitRule(5);
		for (int i = 6; i <= 8; i++) {
			prevB.appendToken(T_A, 0, 1, 1, false, null, 0, 0, i);
		}
		prevB.exitRule(8);
		session.commitParse(prevB.finish(cs, new String[] { "prog" }));

		// Widen splice interval to [0, 10) so reqStop=6 < 10 passes P-3 and hits L333-335 (leading trivia alignment mismatch)!
		IncrementalLexerSession.SpliceInterval[] wideIv = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(0, 10, 0, 0)
		};
		IncrementalLexerSession.LexResult lr = new IncrementalLexerSession.LexResult(stream, wideIv, 0, count, 6, true);
		session.beginIncrementalParse(parser, stream, lr, false);
		session.setNextUnattachedRawToken(0);
		stream.seekRawWithoutWatermark(2); // mappedFullStart=0 != 2 AND nextOnChannelIndex(0)==1 != 2 -> L333-335!
		GreenCstBuilder b1 = new GreenCstBuilder();
		b1.enterRule(0, 0, 0);
		assertFalse(session.tryReuse(b1, 0, 0, 0));
		b1.abort();

		// Now test eofAppended == true && oldEofTokIdx == 6 <= reqStop (6) -> B321!
		session.beginIncrementalParse(parser, stream, lr, true);
		session.setNextUnattachedRawToken(0);
		stream.seekRawWithoutWatermark(1);
		GreenCstBuilder b2 = new GreenCstBuilder();
		b2.enterRule(0, 0, 0);
		assertFalse(session.tryReuse(b2, 0, 0, 0));
		// Also test ruleIndex < 0 and ruleIndex >= ruleToStartState.length (B277):
		assertFalse(session.tryReuse(b2, -1, 0, 0));
		assertFalse(session.tryReuse(b2, 99, 0, 0));
		b2.abort();

		// verifyAtnPurity with ruleToStartState == null on ActionTransition (B444):
		ATN nullRsAtn = new ATN(ATNType.PARSER, 2);
		BasicState s = new BasicState();
		s.ruleIndex = 0;
		BasicState t = new BasicState();
		nullRsAtn.addState(s);
		nullRsAtn.addState(t);
		s.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(t, 0, -1, false));
		nullRsAtn.ruleToStartState = null;
		assertFalse(IncrementalParseSession.verifyAtnPurity(nullRsAtn, null));
	}

	@Test
	public void testGreenCstDriverSupportPackedAndInterpreterFullContextAndWildcard() throws RecognitionException {
		// 1. Packed CommonTokenStream on GreenCstParserDriver -> hits fastCommon packed match/consume/matchKw/matchSet2/matchSetMask,
		//    mismatch arms, syncLaSlow tryFastSyncNoOp==true (B217), end() without finish() (B269), unrollRecursion inv<0 (B351), exitRule depth==0 (B332)!
		ATN lexAtn = buildAbLexerAtn();
		SimpleLexer lex = new SimpleLexer(CharStreams.fromString("ababab"), lexAtn);
		CommonTokenStream cts = new CommonTokenStream(lex);
		ATN pAtn = buildNullableLoopParserAtn();
		SimpleParser p = new SimpleParser(cts, pAtn);
		IncrementalParseSession ps = new IncrementalParseSession(pAtn, p);
		GreenCstParserDriver drv = GreenCstParserDriver.begin(p, ps);
		int recMark = drv.enterRecursionRule(0, 0, -1, 0);
		drv.match(3, T_A);                                // fast packed match hit (B81)
		drv.consume(3);                                   // fast packed consume hit (B100)
		drv.matchKw(3, T_A, "a");                         // fast packed matchKw hit (B129/131)
		drv.matchSet2(3, T_A, T_B);                       // fast packed matchSet2 hit on t2 (B159/165)
		drv.matchSetMask(3, 0, (1L << T_A));              // fast packed matchSetMask hit (B174)
		// Trigger syncLaSlow where tryFastSyncNoOp returns true (inErrorRecoveryMode == true -> B217):
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		p.setState(3);
		p.setContext(new ParserRuleContext(null, -1));
		des.reportError(p, new InputMismatchException(p));
		assertEquals(T_B, drv.syncLa(3));                 // fastSyncProbe == -1, tryFastSyncNoOp == true (B217)!
		// matchKw while inErrorRecoveryMode == true (B201) & wrong text fallback (B138):
		drv.matchKw(3, T_B, "b");
		drv.unrollRecursion(recMark);                     // inv < 0 (B351)
		drv.exitRule();                                   // depth == 0 (B332)
		drv.end();                                        // !finished && session != null (B269)

		// 2. IncrementalParserInterpreter: TRUE SLL-vs-LL full-context decision ->
		//    hits IncrementalParserATNSimulator L162-164 (reportAttemptingFullContext), IncrementalParserInterpreter L237, & GreenCstDriverSupport B236!
		// Grammar:
		//   prog: 'a' sub 'a' EOF | 'b' sub 'a' 'a' EOF
		//   sub:  'a' | 'a' 'a'
		// On "baaa": at sub, SLL merges prog's two follow paths ('a' EOF and 'a' 'a' EOF), so BOTH alt 1 ('a') and alt 2 ('a' 'a')
		// match "aaa EOF" -> guaranteed SLL conflict -> triggers full-context LL which uniquely resolves alt 1!
		ATN fcAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		BasicBlockStartState d0 = new BasicBlockStartState();
		d0.ruleIndex = 0;
		d0.decision = 0;
		BasicState alt1Lead = new BasicState();
		BasicState alt1Call = new BasicState();
		BasicState alt1A = new BasicState();
		BasicState alt1Eof = new BasicState();
		BasicState alt2Lead = new BasicState();
		BasicState alt2Call = new BasicState();
		BasicState alt2A1 = new BasicState();
		BasicState alt2A2 = new BasicState();
		BasicState alt2Eof = new BasicState();
		BlockEndState d0End = new BlockEndState();
		d0.endState = d0End;
		d0End.startState = d0;
		ATNState[] r0States = { r0, d0, alt1Lead, alt1Call, alt1A, alt1Eof, alt2Lead, alt2Call, alt2A1, alt2A2, alt2Eof, d0End, stop0 };
		for (ATNState st : r0States) {
			st.ruleIndex = 0;
			fcAtn.addState(st);
		}

		RuleStartState r1 = new RuleStartState();
		r1.ruleIndex = 1;
		RuleStopState stop1 = new RuleStopState();
		stop1.ruleIndex = 1;
		r1.stopState = stop1;
		BasicBlockStartState d1 = new BasicBlockStartState();
		d1.ruleIndex = 1;
		d1.decision = 1;
		BasicState sub1A = new BasicState();
		BasicState sub2A1 = new BasicState();
		BasicState sub2A2 = new BasicState();
		BlockEndState d1End = new BlockEndState();
		d1.endState = d1End;
		d1End.startState = d1;
		ATNState[] r1States = { r1, d1, sub1A, sub2A1, sub2A2, d1End, stop1 };
		for (ATNState st : r1States) {
			st.ruleIndex = 1;
			fcAtn.addState(st);
		}

		fcAtn.decisionToState.add(d0);
		fcAtn.decisionToState.add(d1);
		r0.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(alt1Lead));
		d0.addTransition(new EpsilonTransition(alt2Lead));
		alt1Lead.addTransition(new AtomTransition(alt1Call, T_A));
		alt1Call.addTransition(new RuleTransition(r1, 1, 0, alt1A));
		alt1A.addTransition(new AtomTransition(alt1Eof, T_A));
		alt1Eof.addTransition(new AtomTransition(d0End, Token.EOF));
		alt2Lead.addTransition(new AtomTransition(alt2Call, T_B));
		alt2Call.addTransition(new RuleTransition(r1, 1, 0, alt2A1));
		alt2A1.addTransition(new AtomTransition(alt2Eof, T_A));
		alt2Eof.addTransition(new AtomTransition(d0End, Token.EOF));
		d0End.addTransition(new EpsilonTransition(stop0));

		// Nullable sub ('a' | empty) with RuleStopState follow edges into both callers ->
		// guaranteed SLL conflict -> full-context LL (hits IncrementalParserATNSimulator L162-164,
		// IncrementalParserInterpreter L237, & GreenCstDriverSupport B236)!
		r1.addTransition(new EpsilonTransition(d1));
		d1.addTransition(new EpsilonTransition(sub1A));
		d1.addTransition(new EpsilonTransition(d1End));
		sub1A.addTransition(new AtomTransition(d1End, T_A));
		d1End.addTransition(new EpsilonTransition(stop1));
		stop1.addTransition(new EpsilonTransition(alt1A));
		stop1.addTransition(new EpsilonTransition(alt2A1));

		fcAtn.ruleToStartState = new RuleStartState[] { r0, r1 };
		fcAtn.ruleToStopState = new RuleStopState[] { stop0, stop1 };
		fcAtn.clearDFA();

		SimpleLexer fcLex = new SimpleLexer(CharStreams.fromString("ba"), lexAtn);
		IncrementalParserInterpreter fcInterp = new IncrementalParserInterpreter(
			"FullCtx.g4", VOCAB, new String[] { "prog", "sub" }, fcAtn, fcLex);
		GreenCst fcCst = fcInterp.parseInitial(CharStreams.fromString("ba"), 0);
		assertEquals(3, fcCst.getRootSlab().getTokenWidth(fcCst.getRootIndex()));
		// Node 0 = prog, node 1 = 'b', node 2 = sub (full-context LL resolved alt 2 = empty!).
		assertTrue(fcCst.getRootSlab().hasFlag(2, GreenSlab.FLAG_USED_FULL_LL));

		// Also run GreenCstParserDriver with reportAmbiguities=true on a fresh DFA ->
		// hits IncrementalParserATNSimulator L162-164 (reportAttemptingFullContext) & GreenCstDriverSupport B236!
		fcAtn.clearDFA();
		SimpleLexer fcLex2 = new SimpleLexer(CharStreams.fromString("ba"), lexAtn);
		CommonTokenStream fcCts2 = new CommonTokenStream(fcLex2);
		SimpleParser fcP2 = new SimpleParser(fcCts2, fcAtn);
		fcP2.getInterpreter().reportAmbiguities = true;
		IncrementalParseSession fcPs2 = new IncrementalParseSession(fcAtn, fcP2);
		GreenCstParserDriver fcDrv = GreenCstParserDriver.begin(fcP2, fcPs2);
		fcDrv.enterRule(0, 0, r0.stateNumber, -1);
		fcDrv.match(alt2Lead.stateNumber, T_B);
		fcDrv.enterRule(1, 0, r1.stateNumber, alt2Call.stateNumber);
		assertEquals(2, fcDrv.syncPredict(d1.stateNumber, 1)); // full-context LL resolves alt 2 (empty)!
		fcDrv.exitRule();
		fcDrv.match(alt2A1.stateNumber, T_A);
		fcDrv.matchEOF(alt2Eof.stateNumber);
		fcDrv.exitRule();
		GreenCst fcCst2 = fcDrv.finish();
		fcDrv.end();
		assertTrue(fcCst2.getRootSlab().hasFlag(2, GreenSlab.FLAG_USED_FULL_LL));

		// IncrementalTokenStream multi-segment OOB & edge branches (B316/329/358/408/429):
		IncrementalTokenStream.TokenSegment segA = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, T_B }, new int[] { 0, 0 }, new int[] { 0, 99 }, new int[] { 0, 99 }, null, 0, 2, 0);
		IncrementalTokenStream.TokenSegment segB = new IncrementalTokenStream.TokenSegment(
			new int[] { T_A, Token.EOF }, new int[] { 0, 0 }, new int[] { 1, 2 }, new int[] { 1, 1 }, null, 0, 2, 0);
		IncrementalTokenStream multiSeg = new IncrementalTokenStream(
			CharStreams.fromString("ab"), new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] { segA, segB }, 0);
		assertEquals(Token.EOF, multiSeg.rawTokenType(-1));
		assertEquals(Token.EOF, multiSeg.rawTokenType(99));
		assertEquals(Token.DEFAULT_CHANNEL, multiSeg.rawTokenChannel(-1));
		assertEquals(Token.DEFAULT_CHANNEL, multiSeg.rawTokenChannel(99));
		assertEquals("", multiSeg.getText(org.antlr.v4.runtime.misc.Interval.of(2, 1)));
		assertNotNull(multiSeg.get(1)); // start=99 > charStream.size() -> B358!
		assertEquals(Token.EOF, multiSeg.LA(10)); // scans past EOF -> B429!

		// WildcardTransition miss (B333) in IncrementalParserInterpreter:
		ATN wcAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState wr0 = new RuleStartState();
		RuleStopState wstop0 = new RuleStopState();
		wr0.stopState = wstop0;
		BasicState wState = new BasicState();
		wcAtn.addState(wr0);
		wcAtn.addState(wState);
		wcAtn.addState(wstop0);
		wr0.addTransition(new EpsilonTransition(wState));
		wState.addTransition(new WildcardTransition(wstop0));
		wcAtn.ruleToStartState = new RuleStartState[] { wr0 };
		wcAtn.ruleToStopState = new RuleStopState[] { wstop0 };
		wcAtn.clearDFA();
		SimpleLexer wcLex = new SimpleLexer(CharStreams.fromString(""), lexAtn);
		IncrementalParserInterpreter wcInterp = new IncrementalParserInterpreter(
			"Wild.g4", VOCAB, new String[] { "prog" }, wcAtn, wcLex);
		GreenCst wcCst = wcInterp.parseInitial(CharStreams.fromString(""), 0);
		assertTrue(wcCst.getRootSlab().hasFlag(wcCst.getRootIndex(), GreenSlab.FLAG_HAS_ERROR));
	}
}
