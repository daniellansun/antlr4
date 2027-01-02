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

	@Test
	public void testDriverExceptionsConstructorRollbackPrecSwitchAndSessionGuards() throws RecognitionException {
		ATN lexAtn = buildAbLexerAtn();
		ATN pAtn = buildNullableLoopParserAtn();
		// Add an auxiliary state with a PredicateTransition so throwFailedPredicate constructs FailedPredicateException cleanly.
		BasicState predState = new BasicState();
		predState.ruleIndex = 0;
		pAtn.addState(predState);
		predState.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(pAtn.ruleToStopState[0], 0, 0, false));
		SimpleLexer lex = new SimpleLexer(CharStreams.fromString("ab"), lexAtn);
		CommonTokenStream cts = new CommonTokenStream(lex);
		SimpleParser p = new SimpleParser(cts, pAtn);
		IncrementalParseSession sess = new IncrementalParseSession(pAtn, p);

		// 1. GreenCstParserDriver: throwNoViableAlt, throwFailedPredicate (2-arg & 3-arg),
		//    tryReuseRule(3-arg, session==null), laAt with deferred sync latched, canDirectPrecSwitch with incSim,
		//    matchSetEOF at EOF with err==false, syncLaSlow with tryFastSyncNoOp==false, match packed miss!
		GreenCstParserDriver d = GreenCstParserDriver.begin(p, null);
		try {
			d.enterRule(0, 0, pAtn.ruleToStartState[0].stateNumber, -1);
			assertFalse(d.tryReuseRule(0, 0, 1)); // session == null -> L128!
			// Latch deferred sync, then call laAt() -> enters syncLa() slow path (L359)!
			d.deferred.latchIfAbsent(3, 1);
			assertEquals(T_A, d.laAt(3));
			// syncLaSlow where tryFastSyncNoOp returns false -> calls syncAndDrain (GreenCstDriverSupport L217)!
			p.setErrorHandler(new DefaultErrorStrategy() {
				@Override
				public void sync(Parser recognizer) {
					// intentionally non-DefaultErrorStrategy subclass -> fastSyncProbe == -1 & tryFastSyncNoOp == false!
				}
			});
			assertEquals(T_A, d.syncLa(3));
			// match() packed miss on fastCommon (ttype=T_B while LA(1)=T_A -> tryMatchPacked < 0 -> L100)!
			p.setErrorHandler(new DefaultErrorStrategy() {
				@Override
				public Token recoverInline(Parser recognizer) {
					return recognizer.consume();
				}
			});
			d.match(3, T_B);
			// throwNoViableAlt, throwFailedPredicate(2-arg), throwFailedPredicate(3-arg) (L521-547 & Support L360-370)!
			try {
				d.throwNoViableAlt(3);
				org.junit.Assert.fail("expected NoViableAltException");
			}
			catch (RecognitionException expected) {
				assertTrue(expected instanceof org.antlr.v4.runtime.NoViableAltException);
				org.junit.Assert.assertSame(p, expected.getRecognizer());
			}
			try {
				d.throwFailedPredicate(predState.stateNumber, "pred()");
				org.junit.Assert.fail("expected FailedPredicateException");
			}
			catch (RecognitionException expected) {
				assertTrue(expected.getMessage().contains("pred()"));
			}
			try {
				d.throwFailedPredicate(predState.stateNumber, "pred()", "custom msg");
				org.junit.Assert.fail("expected FailedPredicateException");
			}
			catch (RecognitionException expected) {
				assertTrue(expected.getMessage().contains("custom msg"));
			}
			// Advance to EOF and matchSetEOF with err == false (GreenCstDriverSupport L201)!
			cts.seek(cts.size() - 1);
			d.matchSetEOF(3, true);
			d.exitRule();
		}
		finally {
			d.end();
		}

		// 2. GreenCstParserDriver constructor rollback (L82: installedSim[0] && savedInterp != null AND savedInterp == null)
		//    + end() with savedInterp == null (GreenCstDriverSupport L274) + canDirectPrecSwitch with incSim (L477)!
		TokenStream throwingStream = new org.antlr.v4.runtime.BufferedTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(Token.EOF, "<EOF>")))) {
			@Override
			public void fill() {
				throw new IllegalStateException("boom fill");
			}
		};
		Parser pThrow = new SimpleParser(throwingStream, pAtn);
		ParserATNSimulator origInterp = pThrow.getInterpreter();
		try {
			GreenCstParserDriver.begin(pThrow, sess);
			org.junit.Assert.fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("boom fill", expected.getMessage());
			assertEquals(origInterp, pThrow.getInterpreter()); // restored!
		}
		// Same with savedInterp == null:
		pThrow.setInterpreter(null);
		try {
			GreenCstParserDriver.begin(pThrow, sess);
			org.junit.Assert.fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("boom fill", expected.getMessage());
		}

		// Normal begin/end with UnbufferedTokenStream (non-Buffered -> Support L65), savedInterp == null (Support L274),
		// enterRecursionRule & unrollRecursion with fastCommon == null (Support L322/L344), and canDirectPrecSwitch with incSim (L477):
		TokenStream unbufOk = new org.antlr.v4.runtime.UnbufferedTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")))) {
			@Override
			public int size() {
				return 2;
			}
		};
		Parser pUnbuf = new SimpleParser(unbufOk, pAtn);
		pUnbuf.setInterpreter(null);
		GreenCstParserDriver dUnbuf = GreenCstParserDriver.begin(pUnbuf, sess);
		try {
			// incSim != null: eligible -> true; then force_global_context -> false; then custom errHandler -> false (L477)!
			assertTrue(dUnbuf.canDirectPrecSwitch());
			dUnbuf.incSim.force_global_context = true;
			assertFalse(dUnbuf.canDirectPrecSwitch());
			dUnbuf.incSim.force_global_context = false;
			pUnbuf.setErrorHandler(new DefaultErrorStrategy() {});
			assertFalse(dUnbuf.canDirectPrecSwitch());
			int mark = dUnbuf.enterRecursionRule(0, pAtn.ruleToStartState[0].stateNumber, -1, 0);
			dUnbuf.unrollRecursion(mark);
		}
		finally {
			dUnbuf.end();
		}

		// matchKw slow path where LT(1) returns null once (GreenCstDriverSupport L138), then real token for recovery!
		final boolean[] firstLt = new boolean[] { true };
		TokenStream nullLtStream = new org.antlr.v4.runtime.UnbufferedTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_A, "a")))) {
			@Override public int size() { return 1; }
			@Override public int LA(int i) { return T_A; }
			@Override public Token LT(int i) {
				if (firstLt[0]) {
					firstLt[0] = false;
					return null;
				}
				return new CommonToken(T_A, "a");
			}
		};
		Parser pNullLt = new SimpleParser(nullLtStream, pAtn);
		pNullLt.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser recognizer) { return new CommonToken(T_A, "a"); }
		});
		GreenCstParserDriver dNullLt = GreenCstParserDriver.begin(pNullLt, null);
		try {
			dNullLt.enterRule(0, 0, pAtn.ruleToStartState[0].stateNumber, -1);
			dNullLt.matchKw(3, T_A, "a");
			dNullLt.exitRule();
		}
		finally {
			dNullLt.end();
		}

		// 3. IncrementalParseSession: cachedSim hit on same parser (L91), configCompatible==false (PredictionMode change L179),
		//    parse listener & errorRecoveryMode guards (L260), expectedOldFullStart < iv.oldTokStart (L272),
		//    null ruleToStartState[1] (L277), invState >= 0 reuse + tryReuseSlow nextRaw <= nextUnattachedRaw (Driver L136),
		//    and OldTreeCursor empty rule with tokWidth > 0 hitting L519/522-523 & descendOrSkip L532-533!
		IncrementalParserATNSimulator sim1 = sess.getOrCreateSimulator(p, origInterp);
		IncrementalParserATNSimulator sim2 = sess.getOrCreateSimulator(p, origInterp);
		assertTrue(sim1 == sim2); // cachedSimParser == parser && cachedSim != null (L91)!
		// Different parser instance after cache populated -> cachedSimParser != parser && cachedSim != null (L91)!
		SimpleParser pOther = new SimpleParser(cts, pAtn);
		IncrementalParserATNSimulator sim3 = sess.getOrCreateSimulator(pOther, origInterp);
		assertTrue(sim3 != sim1);
		// Impure ATN (user ActionTransition) -> beginIncrementalParse hits atnPure == false (L179)!
		ATN impureAtn = buildNullableLoopParserAtn();
		BasicState impAct = new BasicState(); impAct.ruleIndex = 0;
		impureAtn.addState(impAct);
		impAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(impureAtn.ruleToStopState[0], 0, 5, false));
		IncrementalParseSession impureSess = new IncrementalParseSession(impureAtn, p);
		assertFalse(impureSess.isAtnPure());
		GreenCstBuilder impB = new GreenCstBuilder();
		impB.enterRule(0, 0, 0); impB.appendToken(T_A, 0, 1, 1, false, null, 0, 0, 0); impB.exitRule(0);
		impureSess.commitParse(impB.finish(CharStreams.fromString("a"), new String[] { "prog" }));
		IncrementalTokenStream impIts = new IncrementalTokenStream(
			CharStreams.fromString("a"), new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] {
				new IncrementalTokenStream.TokenSegment(new int[] { T_A, Token.EOF }, new int[] { 0, 0 }, new int[] { 0, 1 }, new int[] { 0, 0 }, null, 0, 2, 0)
			}, 0);
		impureSess.beginIncrementalParse(p, impIts,
			new IncrementalLexerSession.LexResult(impIts, new IncrementalLexerSession.SpliceInterval[] {
				new IncrementalLexerSession.SpliceInterval(0, 2, 0, 0)
			}, 0, 2, 1, true), false);
		impureSess.abortParse();
		// Direct IncrementalParserATNSimulator L149/L179: computeStartState with useContext=true & 2-deep caller chain + null ctx
		ParserRuleContext grand = new ParserRuleContext(null, -1);
		ParserRuleContext parent = new ParserRuleContext(grand, -1);
		ParserRuleContext child = new ParserRuleContext(parent, -1);
		cts.seek(0);
		assertEquals(1, sim1.adaptivePredict(cts, 0, child, true));
		assertTrue(sim1.wasLastPredictionFullContext());
		assertEquals(2, sim1.getLastPoppedFrames());
		assertEquals(1, sim1.adaptivePredict(cts, 0, null, true));
		assertEquals(1, sim1.getLastPoppedFrames());
	}

	@Test
	public void testIncrementalSessionReuseGuardsDriverRollbackAndWildcardInsert() throws RecognitionException {
		// ATN with null ruleToStartState[1] (L277) + empty rule node with tokWidth=5 & FLAG_HAS_ERROR (L522-523 & L533)!
		ATN twoRuleAtn = buildNullableLoopParserAtn();
		twoRuleAtn.ruleToStartState = new RuleStartState[] { twoRuleAtn.ruleToStartState[0], null };
		twoRuleAtn.ruleToStopState = new RuleStopState[] { twoRuleAtn.ruleToStopState[0], null };
		CharStream cs8 = CharStreams.fromString("aaaaaaaa");
		int[] t8 = { T_A, T_A, T_A, T_A, T_A, T_A, T_A, Token.EOF };
		int[] c8 = { 0, 0, 0, 0, 0, 0, 0, 0 };
		int[] s8 = { 0, 1, 2, 3, 4, 5, 6, 7 };
		int[] e8 = { 0, 1, 2, 3, 4, 5, 6, 6 };
		IncrementalTokenStream its8 = new IncrementalTokenStream(
			cs8, new ListTokenSource(Collections.<Token>emptyList()),
			new IncrementalTokenStream.TokenSegment[] {
				new IncrementalTokenStream.TokenSegment(t8, c8, s8, e8, null, 0, 8, 0)
			}, 0);
		SimpleParser p8 = new SimpleParser(its8, twoRuleAtn);
		IncrementalParseSession s8Sess = new IncrementalParseSession(twoRuleAtn, p8);

		// Build a 1-node empty error rule slab with tokWidth=6 so:
		// (a) seeking wrong ruleIndex enters moveToFirstChild()==false -> skipCurrent() (L522-523)!
		// (b) seeking matching ruleIndex with FLAG_HAS_ERROR enters descendOrSkip() -> moveToFirstChild()==false -> skipCurrent() (L533)!
		GreenCstBuilder emptyRuleB = new GreenCstBuilder();
		emptyRuleB.enterRule(0, 0, 0);
		emptyRuleB.appendToken(T_A, 0, 1, 1, false, null, 0, 0, 0);
		emptyRuleB.exitRule(0);
		// Build a real slab containing a root rule (sub=2) with child 1 = childless rule (sub=1, tokWidth=6, FLAG_HAS_ERROR)
		GreenCstBuilder errSubB = new GreenCstBuilder();
		errSubB.enterRule(0, 0, 0);
		errSubB.enterRule(0, 0, 0);
		for (int i = 0; i < 5; i++) {
			errSubB.appendToken(T_A, 0, 1, 1, false, null, 0, 0, i);
		}
		errSubB.exitRule(4);
		errSubB.exitRule(4);
		GreenCst reusableCst = errSubB.finish(cs8, new String[] { "prog", "sub" });
		s8Sess.commitParse(reusableCst);

		IncrementalLexerSession.SpliceInterval[] ivMid = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(1, 7, 0, 0)
		};
		IncrementalLexerSession.LexResult lrMid = new IncrementalLexerSession.LexResult(its8, ivMid, 0, 8, 7, true);

		// (1) PredictionMode mismatch -> configCompatible == false (L179)!
		p8.getInterpreter().setPredictionMode(org.antlr.v4.runtime.atn.PredictionMode.SLL);
		s8Sess.beginIncrementalParse(p8, its8, lrMid, false);
		GreenCstBuilder bTmp = new GreenCstBuilder();
		assertFalse(s8Sess.tryReuse(bTmp, 0, 0, 0));
		bTmp.abort();
		s8Sess.abortParse();
		p8.getInterpreter().setPredictionMode(org.antlr.v4.runtime.atn.PredictionMode.LL);

		// (2) Parse listener attached & errorRecoveryMode guards (L260) + expectedOldFullStart < iv.oldTokStart (L272) + null ruleToStartState[1] (L277):
		s8Sess.beginIncrementalParse(p8, its8, lrMid, false);
		org.antlr.v4.runtime.tree.ParseTreeListener noopL = new org.antlr.v4.runtime.tree.ParseTreeListener() {
			@Override public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode node) {}
			@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {}
			@Override public void exitEveryRule(ParserRuleContext ctx) {}
		};
		p8.addParseListener(noopL);
		GreenCstBuilder bG = new GreenCstBuilder();
		assertFalse(s8Sess.tryReuse(bG, 0, 0, 0)); // hasParseListeners -> L260!
		p8.removeParseListener(noopL);
		// Put parser into errorRecoveryMode -> L260!
		DefaultErrorStrategy dErr = new DefaultErrorStrategy();
		p8.setErrorHandler(dErr);
		p8.setState(0);
		p8.setContext(new ParserRuleContext(null, -1));
		dErr.reportError(p8, new InputMismatchException(p8));
		assertFalse(s8Sess.tryReuse(bG, 0, 0, 0)); // isInErrorRecoveryMode -> L260!
		dErr.reset(p8);
		// expectedOldFullStart (0) < iv.oldTokStart (1) while newSyntaxTokIdx (1) is inside iv [1, 7) -> L272!
		its8.seekRawWithoutWatermark(1);
		s8Sess.setNextUnattachedRawToken(0);
		assertFalse(s8Sess.tryReuse(bG, 0, 0, 0));
		// null ruleToStartState[1] (L277)!
		s8Sess.setNextUnattachedRawToken(1);
		assertFalse(s8Sess.tryReuse(bG, 1, 0, 0));
		bG.abort();
		s8Sess.abortParse();

		// (3) Successful reuse with invState >= 0 (L346) AND tryReuseSlow where nextRaw <= nextUnattachedRaw (Driver L136)!
		IncrementalLexerSession.SpliceInterval[] ivFull = new IncrementalLexerSession.SpliceInterval[] {
			new IncrementalLexerSession.SpliceInterval(0, 7, 0, 0)
		};
		IncrementalLexerSession.LexResult lrFull = new IncrementalLexerSession.LexResult(its8, ivFull, 0, 8, 7, true);
		its8.seekRawWithoutWatermark(0);
		s8Sess.beginIncrementalParse(p8, its8, lrFull, false);
		GreenCstParserDriver dReuse = GreenCstParserDriver.begin(p8, s8Sess);
		try {
			dReuse.nextUnattachedRaw = 99; // > mappedStopTok + 1 (5) -> hits Driver L136 false arm!
			assertTrue(dReuse.tryReuseRule(0, 3)); // invState=3 >= 0 -> L346!
			assertEquals(3, p8.getState());
			// Unroll recursion on IncrementalTokenStream -> Support L344 incTokens != null!
			int m = dReuse.enterRecursionRule(0, 0, 3, 0);
			dReuse.unrollRecursion(m);
		}
		finally {
			dReuse.end();
		}

		// (4) Childless rule with tokWidth=6 in GreenSlab -> hits OldTreeCursor L519/522-523 & descendOrSkip L532-533!
		GreenSlab childlessErrSlab = org.antlr.v4.runtime.tree.green.TestCovTreeGreenRedAndSlab
			.createChildlessErrorRuleSlabForTest(0, 6);
		GreenCst ceCst = GreenCst.create(childlessErrSlab, 0, cs8, new String[] { "prog", "sub" }, 1L);
		s8Sess.commitParse(ceCst);
		its8.seekRawWithoutWatermark(0);
		s8Sess.beginIncrementalParse(p8, its8, lrFull, false);
		GreenCstBuilder bCe1 = new GreenCstBuilder();
		// Wrong ruleIndex=1 on childless rule 0 (tokWidth=6 > 0) -> moveToFirstChild()==false -> skipCurrent() L522-523!
		assertFalse(s8Sess.tryReuse(bCe1, 1, 0, 0));
		bCe1.abort();
		s8Sess.abortParse();

		// Matching ruleIndex=0 with FLAG_HAS_ERROR on childless rule -> descendOrSkip() -> moveToFirstChild()==false -> skipCurrent() L533!
		its8.seekRawWithoutWatermark(0);
		s8Sess.beginIncrementalParse(p8, its8, lrFull, false);
		GreenCstBuilder bCe2 = new GreenCstBuilder();
		assertFalse(s8Sess.tryReuse(bCe2, 0, 0, 0));
		bCe2.abort();
		s8Sess.abortParse();

		// (5) IncrementalParseSession L91 (different parser), L256 (inactive/empty intervals), L260/L346 (parser==null & invState<0),
		//     L272 (nextUnattachedRawTok > stream.index()), L471 (empty GreenCst), plus GreenCstParserDriver L82/128/359 & Support L217/283
		GreenCstBuilder bIdle = new GreenCstBuilder();
		assertFalse(s8Sess.tryReuse(bIdle, 0, 0, 0)); // cur == null -> L256!
		// Empty intervals array -> L256 intervals.length == 0
		IncrementalLexerSession.LexResult lrEmptyIv = new IncrementalLexerSession.LexResult(
			its8, new IncrementalLexerSession.SpliceInterval[0], 0, 8, 7, true);
		s8Sess.beginIncrementalParse(p8, its8, lrEmptyIv, false);
		assertFalse(s8Sess.tryReuse(bIdle, 0, 0, 0));
		s8Sess.abortParse();
		// Second parser instance hits L91 cachedSimParser != parser
		Parser p8Other = new SimpleParser(its8, twoRuleAtn);
		s8Sess.commitParse(reusableCst);
		its8.seekRawWithoutWatermark(0);
		s8Sess.beginIncrementalParse(p8Other, its8, lrFull, false);
		// nextUnattachedRawTok > stream.index() -> expectedOldFullStart > oldSyntaxTokIdx (L272)!
		s8Sess.setNextUnattachedRawToken(5);
		assertFalse(s8Sess.tryReuse(bIdle, 0, 0, 0));
		// Successful reuse with invState == -1 -> L346 invState >= 0 false!
		s8Sess.setNextUnattachedRawToken(0);
		assertTrue(s8Sess.tryReuse(bIdle, 0, -1, 0));
		s8Sess.abortParse();
		// beginIncrementalParse with empty GreenCst -> OldTreeCursor L471 !red.isValid() == true!
		GreenCst emptyCst = new GreenCstBuilder().finish(cs8, new String[] { "prog" });
		s8Sess.commitParse(emptyCst);
		s8Sess.beginIncrementalParse(p8, its8, lrFull, false);
		assertFalse(s8Sess.tryReuse(bIdle, 0, 0, 0));
		s8Sess.abortParse();
		bIdle.abort();

		// GreenCstParserDriver L82 (constructor rollback with savedInterp==null & installedSim[0]==false),
		// L91 (getOrCreateSimulator with second parser), L128 (3-arg tryReuseRule with session==null),
		// L359 (laAt with !canDeferSyncLa & deferredSync), Support L217 (tryFastSyncNoOp==true)
		Parser pNoInterp = new SimpleParser(its8, twoRuleAtn);
		pNoInterp.setInterpreter(null);
		GreenCstParserDriver dNoInterp = GreenCstParserDriver.begin(pNoInterp, null);
		assertFalse(dNoInterp.tryReuseRule(0, 0));
		assertFalse(dNoInterp.tryReuseRule(0, 0, 0)); // 3-arg L128!
		dNoInterp.end();
		// Constructor catch rollback with installedSim[0] == false (pre-installed IncrementalParserATNSimulator) & throwing stream
		TokenStream boomStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public int size() { throw new IllegalStateException("ctor-boom"); }
		};
		Parser pBoomPreSim = new SimpleParser(boomStream, twoRuleAtn);
		pBoomPreSim.setInterpreter(new IncrementalParserATNSimulator(pBoomPreSim, twoRuleAtn));
		try {
			GreenCstParserDriver.begin(pBoomPreSim, null);
			org.junit.Assert.fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("ctor-boom", expected.getMessage());
		}
		Parser pBoomNullInterp = new SimpleParser(boomStream, twoRuleAtn);
		pBoomNullInterp.setInterpreter(null);
		try {
			GreenCstParserDriver.begin(pBoomNullInterp, null);
			org.junit.Assert.fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("ctor-boom", expected.getMessage());
		}

		// getOrCreateSimulator with second parser (IncrementalParseSession L91) + laAt with !canDeferSyncLa (L359) + Support L217
		Parser pPreSim = new SimpleParser(its8, twoRuleAtn);
		pPreSim.setErrorHandler(new DefaultErrorStrategy() {}); // !canDeferSyncLa (L359) & syncSlow -> tryFastSyncNoOp (L217)
		GreenCstParserDriver dPreSim = GreenCstParserDriver.begin(pPreSim, s8Sess);
		dPreSim.enterRule(0, 0, 0, -1);
		dPreSim.laAt(0); // !canDeferSyncLa -> syncLa -> syncSlow -> tryFastSyncNoOp(RuleStartState) == true (L359 & L217)!
		dPreSim.exitRule();
		dPreSim.end();

		// IncrementalParserInterpreter L181 (!finished && !incremental + incremental) & L333 (WildcardTransition single-token insertion)
		ATN wildP = new ATN(ATNType.PARSER, 1); // maxTokenType==1 so WildcardTransition has 1 expected token -> singleTokenInsertion -> L333!
		RuleStartState wr0 = new RuleStartState(); wr0.ruleIndex = 0;
		RuleStopState ws0 = new RuleStopState(); ws0.ruleIndex = 0;
		wr0.stopState = ws0;
		wildP.addState(wr0); wildP.addState(ws0);
		wr0.addTransition(new org.antlr.v4.runtime.atn.WildcardTransition(ws0));
		wildP.ruleToStartState = new RuleStartState[] { wr0 };
		wildP.ruleToStopState = new RuleStopState[] { ws0 };
		ATN lexSimple = new ATN(ATNType.LEXER, 1);
		org.antlr.v4.runtime.atn.TokensStartState lTs = new org.antlr.v4.runtime.atn.TokensStartState(); lTs.ruleIndex = -1;
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		RuleStopState ls0 = new RuleStopState(); ls0.ruleIndex = 0;
		lr0.stopState = ls0;
		lexSimple.addState(lTs); lexSimple.addState(lr0); lexSimple.addState(ls0);
		lTs.addTransition(new EpsilonTransition(lr0));
		lr0.addTransition(new AtomTransition(ls0, 'a'));
		lexSimple.ruleToStartState = new RuleStartState[] { lr0 };
		lexSimple.ruleToStopState = new RuleStopState[] { ls0 };
		lexSimple.ruleToTokenType = new int[] { 1 };
		lexSimple.defineMode("DEFAULT_MODE", lTs);
		lexSimple.clearDFA();
		Lexer wLex = new Lexer(CharStreams.fromString("")) {
			{ setInterpreter(new LexerATNSimulator(this, lexSimple)); }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "W.g4"; }
			@Override public ATN getATN() { return lexSimple; }
		};
		IncrementalParserInterpreter wInterp = new IncrementalParserInterpreter(
			"W.g4", VocabularyImpl.EMPTY_VOCABULARY, new String[] { "w" }, wildP, wLex);
		GreenCst wInit = wInterp.parseInitial(CharStreams.fromString(""), 0); // WildcardTransition singleTokenInsertion -> L333!
		assertNotNull(wInit);
		try {
			wInterp.parseInitial(CharStreams.fromString("a"), 99); // !finished && !incremental -> L181!
			org.junit.Assert.fail("expected ArrayIndexOutOfBoundsException");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			assertTrue(expected.getMessage().contains("99"));
		}
		try {
			wInterp.applyEdits(CharStreams.fromString("a"), EditMap.single(0, TextEdit.of(0, 0, "a")), 99); // !finished && incremental -> L181!
			org.junit.Assert.fail("expected ArrayIndexOutOfBoundsException on OOB startRuleIndex");
		}
		catch (ArrayIndexOutOfBoundsException expected) {
			assertTrue(expected.getMessage().contains("99"));
		}
	}
}
