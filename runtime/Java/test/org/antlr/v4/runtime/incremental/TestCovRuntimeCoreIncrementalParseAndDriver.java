/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.FailedPredicateException;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession.LexResult;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession.SpliceInterval;
import org.antlr.v4.runtime.misc.Interval;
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
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link GreenCstParserDriver},
 * {@link GreenCstDriverSupport}, {@link IncrementalParseSession},
 * {@link IncrementalParserInterpreter}, and {@link IncrementalParserATNSimulator}.
 */
public class TestCovRuntimeCoreIncrementalParseAndDriver {

	private static final int T_ID = 1;
	private static final int T_WS = 2;
	private static final int T_LBR = 3;
	private static final int T_RBR = 4;
	private static final int T_M1ID = 5;
	private static final int T_PAIR = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "' '", "'['", "']'", "'m'", "'ab'" },
		new String[] { null, "ID", "WS", "LBR", "RBR", "M1ID", "PAIR" });

	private static final String[] RULE_NAMES = new String[] { "prog", "stmt", "expr" };

	private static void addState(ATN atn, ATNState s, int ruleIdx) {
		s.stateNumber = atn.states.size();
		s.ruleIndex = ruleIdx;
		atn.addState(s);
	}

	/**
	 * Builds a rich parser ATN with 3 rules:
	 * - rule 0 (prog): stmt* EOF
	 * - rule 1 (stmt): ID ID ID ID  (width 4 >= MIN_REUSE_GRANULARITY so subtrees are reusable!)
	 * - rule 2 (expr, isPrecedenceRule): ID ( {precpred(2)}? LBR ID )*
	 */
	private static ATN buildReusableParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, T_PAIR);

		// Rule 0: prog -> StarLoopEntry(dec 0): alt1=stmt -> loopback, alt2=loopEnd -> EOF -> stop
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = new RuleStopState();
		r0Start.stopState = r0Stop;
		StarLoopEntryState r0Entry = new StarLoopEntryState();
		StarBlockStartState r0Blk = new StarBlockStartState();
		BasicState r0Call = new BasicState();
		BlockEndState r0BlkEnd = new BlockEndState();
		StarLoopbackState r0Back = new StarLoopbackState();
		LoopEndState r0End = new LoopEndState();
		BasicState r0Eof = new BasicState();
		r0Blk.endState = r0BlkEnd;
		r0Entry.loopBackState = r0Back;
		r0End.loopBackState = r0Back;
		for (ATNState st : new ATNState[] { r0Start, r0Entry, r0Blk, r0Call, r0BlkEnd, r0Back, r0End, r0Eof, r0Stop }) {
			addState(atn, st, 0);
		}
		r0Entry.decision = 0;
		atn.decisionToState.add(r0Entry);

		// Rule 1: stmt -> ID ID ID ID
		RuleStartState r1Start = new RuleStartState();
		RuleStopState r1Stop = new RuleStopState();
		r1Start.stopState = r1Stop;
		BasicState r1a = new BasicState();
		BasicState r1b = new BasicState();
		BasicState r1c = new BasicState();
		BasicState r1d = new BasicState();
		for (ATNState st : new ATNState[] { r1Start, r1a, r1b, r1c, r1d, r1Stop }) {
			addState(atn, st, 1);
		}
		r1Start.addTransition(new EpsilonTransition(r1a));
		r1a.addTransition(new AtomTransition(r1b, T_ID));
		r1b.addTransition(new AtomTransition(r1c, T_ID));
		r1c.addTransition(new AtomTransition(r1d, T_ID));
		r1d.addTransition(new AtomTransition(r1Stop, T_ID));

		// Wire rule 0
		r0Start.addTransition(new EpsilonTransition(r0Entry));
		r0Entry.addTransition(new EpsilonTransition(r0Blk));
		r0Entry.addTransition(new EpsilonTransition(r0End));
		r0Blk.addTransition(new EpsilonTransition(r0Call));
		r0Call.addTransition(new RuleTransition(r1Start, 1, 0, r0BlkEnd));
		r0BlkEnd.addTransition(new EpsilonTransition(r0Back));
		r0Back.addTransition(new EpsilonTransition(r0Entry));
		r0End.addTransition(new EpsilonTransition(r0Eof));
		r0Eof.addTransition(new AtomTransition(r0Stop, Token.EOF));

		// Rule 2: precedence rule expr -> ID ( {precpred(2)}? LBR ID )*
		RuleStartState r2Start = new RuleStartState();
		RuleStopState r2Stop = new RuleStopState();
		r2Start.stopState = r2Stop;
		r2Start.isPrecedenceRule = true;
		BasicState r2Id = new BasicState();
		StarLoopEntryState r2Loop = new StarLoopEntryState();
		r2Loop.precedenceRuleDecision = true;
		StarBlockStartState r2Blk = new StarBlockStartState();
		BasicState r2Prec = new BasicState();
		BasicState r2Lbr = new BasicState();
		BasicState r2Id2 = new BasicState();
		BlockEndState r2BlkEnd = new BlockEndState();
		StarLoopbackState r2Back = new StarLoopbackState();
		LoopEndState r2End = new LoopEndState();
		r2Blk.endState = r2BlkEnd;
		r2Loop.loopBackState = r2Back;
		r2End.loopBackState = r2Back;
		for (ATNState st : new ATNState[] { r2Start, r2Id, r2Loop, r2Blk, r2Prec, r2Lbr, r2Id2, r2BlkEnd, r2Back, r2End, r2Stop }) {
			addState(atn, st, 2);
		}
		r2Loop.decision = 1;
		atn.decisionToState.add(r2Loop);
		r2Start.addTransition(new EpsilonTransition(r2Id));
		r2Id.addTransition(new AtomTransition(r2Loop, T_ID));
		r2Loop.addTransition(new EpsilonTransition(r2Blk));
		r2Loop.addTransition(new EpsilonTransition(r2End));
		r2Blk.addTransition(new EpsilonTransition(r2Prec));
		r2Prec.addTransition(new PrecedencePredicateTransition(r2Lbr, 2));
		r2Lbr.addTransition(new AtomTransition(r2Id2, T_LBR));
		r2Id2.addTransition(new AtomTransition(r2BlkEnd, T_ID));
		r2BlkEnd.addTransition(new EpsilonTransition(r2Back));
		r2Back.addTransition(new EpsilonTransition(r2Loop));
		r2End.addTransition(new EpsilonTransition(r2Stop));

		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, r2Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop };
		atn.clearDFA();
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Parser makeParser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return RULE_NAMES; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Inc.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> makeToks(int... types) {
		List<Token> out = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String txt = t == T_ID ? "a" : (t == T_LBR ? "[" : (t == T_RBR ? "]" : " "));
			CommonToken ct = new CommonToken(t, txt);
			if (t == T_WS) ct.setChannel(Lexer.HIDDEN);
			out.add(ct);
		}
		out.add(new CommonToken(Token.EOF, "<EOF>"));
		return out;
	}

	@Test
	public void testGreenCstParserDriverAndSupportFullSurface() {
		ATN pAtn = buildReusableParserAtn();
		ATN lAtn = TestCovRuntimeCoreIncrementalEditsAndLexer.buildMiniLexerAtn(false);

		// 1. Packed CommonTokenStream (> 32 tokens hits prepareTokensAndInitCap > 32 branch!)
		StringBuilder longSrc = new StringBuilder();
		for (int i = 0; i < 40; i++) longSrc.append("a ");
		CommonTokenStream packed = new CommonTokenStream(
			TestCovRuntimeCoreIncrementalEditsAndLexer.createMiniLexer(lAtn, CharStreams.fromString(longSrc.toString())));
		Parser p = makeParser(pAtn, packed);

		GreenCstParserDriver d = GreenCstParserDriver.begin(p, null);
		try {
			assertFalse(d.tryReuseRule(0, -1));
			assertFalse(d.tryReuseRule(2, -1, 1));
			assertTrue(d.canDirectPrecSwitch());
			assertEquals(T_ID, d.la1());
			assertEquals(T_ID, d.la(1));
			assertEquals(T_ID, d.la(2));

			d.enterRule(0, 0, -1); // 3-arg enterRule
			d.setAlt(1);

			// First latch at small depth (4) & exit 1 frame -> allocates savedFrames[64];
			// then nest > 32 deep, latch & exit -> doubles savedFrames beyond 64 (lines 480-481)!
			for (int k = 0; k < 4; k++) d.enterRule(1, 1, 9, 3);
			d.deferred.latchIfAbsent(1, d.depth);
			d.exitRule();
			d.deferred.clear();
			for (int k = 0; k < 3; k++) d.exitRule();

			for (int k = 0; k < 36; k++) {
				d.enterRule(1, 1, 9, 3);
			}
			// Latch deferred sync at depth 37, then exit all 36 frames so savedFrames grows > 64!
			d.deferred.latchIfAbsent(1, d.depth);
			d.deferred.latchIfAbsent(1, d.depth); // already latched -> no-op
			assertTrue(d.deferred.hasDeferredSync());
			for (int k = 0; k < 36; k++) {
				d.exitRule();
			}
			// Flush deferred sync mixing live + saved frames, plus flush when state < 0
			d.deferred.flush(p, d.ruleStack, d.invStateStack);
			d.deferred.flush(p, d.ruleStack, d.invStateStack);

			// Left-recursion enterRecursionRule / precpred / pushRecursion / unrollRecursion (with deferred latch!)
			int mark = d.enterRecursionRule(2, 15, 3, 2);
			assertTrue(d.precpred(2));
			assertFalse(d.precpred(1));
			d.pushRecursion(2, 1, 17);
			d.deferred.latchIfAbsent(1, d.depth);
			d.unrollRecursion(mark);
			d.deferred.clear();

			// All packed matchers: consume, match, matchKw, matchWildcard, matchSet2, matchSetMask, matchSet, matchSetEOF
			d.consume(10);
			d.match(10, T_ID);
			d.matchKw(10, T_ID, "a");
			d.matchWildcard(10);
			d.matchSet2(10, T_ID, T_LBR);
			d.matchSetMask(10, 0, (1L << T_ID));
			d.matchSet(10, true);
			d.matchSetEOF(10, true);

			// sync, laAt (fast deferred vs slow), matchOpt (hit & miss), matchStar, matchOptPredict, matchStarPredict, syncPredict, adaptivePredict
			d.sync(1); // state 1 is nullable r0Entry
			assertEquals(T_ID, d.laAt(1));
			d.matchOpt(1, 10, T_ID);
			d.matchOpt(1, 10, T_LBR); // miss
			d.matchStar(1, 10, 1, T_LBR); // 0 iterations
			d.matchStar(1, 10, 1, T_ID);  // >= 1 iterations (consumes remaining IDs!)
			packed.seek(0);
			d.matchOptPredict(1, 10, 0, 1, T_ID); // hit
			d.matchOptPredict(1, 10, 0, 99, T_ID); // miss
			d.matchStarPredict(1, 10, 1, 0, 99, T_ID); // 0 iterations
			// Run 1 iteration of matchStarPredict by advancing to last ID before EOF
			packed.seek(packed.size() - 2);
			d.matchStarPredict(1, 10, 1, 0, 1, T_ID);
			packed.seek(0);
			assertEquals(1, d.syncPredict(1, 0));
			assertEquals(1, d.adaptivePredict(0)); // tryFastSll warm hit!

			// Consume remaining IDs until EOF, then matchSetEOF(true) on EOF & matchEOF!
			while (d.la1() != Token.EOF) {
				d.consume(10);
			}
			// Exercise matchSetEOF on EOF while in errorRecoveryMode == true, plus custom recoverInline returning normally
			p.setErrorHandler(new DefaultErrorStrategy() {
				@Override public boolean inErrorRecoveryMode(Parser r) { return true; }
				@Override public Token recoverInline(Parser r) { return new CommonToken(T_ID, "<rec>"); }
			});
			d.matchSetEOF(8, true); // on EOF in error recovery!
			d.matchWildcard(10);    // returns normally via custom recoverInline -> hits lines 292-293!
			p.setErrorHandler(new DefaultErrorStrategy());
			d.matchEOF(8);
			// LeafSink callbacks directly
			d.acceptToken(0);
			d.acceptErrorToken(0);
			d.acceptMissingToken(new CommonToken(T_ID, "<missing>"));

			// Deferred sync cleared when matchedEOF == true during end()
			d.deferred.latchIfAbsent(1, d.depth);
			d.exitRule();
			GreenCst cst = d.finish();
			assertTrue(cst.getLiveNodeCount() > 10L);
		}
		finally {
			d.end();
			d.end(); // idempotent second end()
		}

		// 2. Non-fast Generic TokenStream (null TokenSource -> resolveCharStream == null) + slow/recovery paths!
		List<Token> genList = makeToks(T_ID, T_LBR, T_ID, T_ID, T_LBR, T_ID, T_ID);
		for (int i = 0; i < genList.size(); i++) ((CommonToken) genList.get(i)).setTokenIndex(i);
		TokenStream customStream = new BufferedTokenStream(new ListTokenSource(genList)) {
			@Override public TokenSource getTokenSource() { return null; }
		};
		assertNull(GreenCstDriverSupport.resolveCharStream(null));
		assertNull(GreenCstDriverSupport.resolveCharStream(customStream));

		Parser pSlow = makeParser(pAtn, new CommonTokenStream(new ListTokenSource(genList)) { }); // subclass -> fastCommon == null!
		GreenCstParserDriver ds = GreenCstParserDriver.begin(pSlow, null);
		try {
			ds.enterRule(0, 0, -1);
			// Exercise syncLa probe == 0 (nullable state 1 with unexpected T_LBR) & probe == -1 (syncLaSlow on state 10)!
			pSlow.getInputStream().seek(1); // T_LBR
			assertEquals(T_LBR, ds.syncLa(10)); // non-nullable state 10 -> probe -1 -> syncLaSlow!
			pSlow.getErrorHandler().reset(pSlow);
			pSlow.getInputStream().seek(0);
			// Slow match / matchKw / consume in errorRecoveryMode == true
			pSlow.setErrorHandler(new DefaultErrorStrategy() {
				@Override public boolean inErrorRecoveryMode(Parser r) { return true; }
			});
			ds.consume(10);
			pSlow.getInputStream().seek(0);
			ds.match(10, T_ID);
			pSlow.getInputStream().seek(0);
			ds.matchKw(10, T_ID, "a");
			pSlow.setErrorHandler(new DefaultErrorStrategy());
			pSlow.getInputStream().seek(0);
			// Slow match / matchKw / matchSet2 / matchSetMask / matchSet / matchSetEOF / matchWildcard
			ds.match(10, T_ID);       // slow match hit on "a"
			ds.match(10, T_ID);       // mismatch on "[" -> recoverInlineAt(true)
			ds.matchKw(10, T_ID, "a");// slow matchKw hit
			ds.matchSet2(10, T_LBR, T_ID);
			ds.matchSetMask(10, 0, 1L << T_ID);
			try { ds.matchSet(10, false); } catch (RecognitionException expected) { /* recoverInlineAt(false) */ }
			try { ds.matchSetEOF(10, false); } catch (RecognitionException expected) { /* recoverInlineAt(false) */ }
			try {
				ds.matchKw(10, T_ID, "z");// slow matchKw mismatch -> matchKwAndDrain!
			}
			catch (RecognitionException expected) {
				ds.recover(expected);
			}
			// Slow syncLa (probe == -1 on non-nullable state 10 expecting T_ID when LA(1) != T_ID)
			ds.deferred.latchIfAbsent(1, ds.depth);
			ds.laAt(1); // deferred active -> falls through to syncLa
			ds.syncLa(10);
			ds.syncChoiceMiss();
			// throwNoViableAlt, throwFailedPredicate (2-arg & 3-arg), recover(re)
			try { ds.throwNoViableAlt(1); fail(); } catch (NoViableAltException nve) { ds.recover(nve); }
			try { ds.throwFailedPredicate(19, "p()"); fail(); } catch (FailedPredicateException expected) {}
			try { ds.throwFailedPredicate(19, "p()", "bad pred"); fail(); } catch (FailedPredicateException expected) {}
			// Match wildcard on EOF -> recoverInlineAt(true)
			while (ds.la1() != Token.EOF) ds.consume(10);
			try {
				ds.matchWildcard(10);
				fail("expected InputMismatchException on EOF wildcard");
			}
			catch (RecognitionException expected) {}
			// Leave deferred sync active with !matchedEOF so end() flushes it!
			ds.deferred.latchIfAbsent(1, 0); // depth=0 flush test
			ds.exitRule();
			GreenCst slowCst = ds.finish();
			assertNotNull(slowCst);
		}
		finally {
			ds.end();
		}

		// 3. Constructor catch (Throwable) cleanup (with session != null so installedSim[0] == true!) & abort
		IncrementalParseSession sess = new IncrementalParseSession(pAtn, p);
		Parser pThrow = makeParser(pAtn, new CommonTokenStream(new ListTokenSource(genList)) {
			@Override public void fill() { throw new RuntimeException("boom-fill"); }
		});
		ParserATNSimulator throwOrigInterp = pThrow.getInterpreter();
		try {
			GreenCstParserDriver.begin(pThrow, sess);
			fail("expected boom-fill");
		}
		catch (RuntimeException expected) {
			assertEquals("boom-fill", expected.getMessage());
			assertSame(throwOrigInterp, pThrow.getInterpreter());
		}

		// Driver with IncrementalParseSession that aborts without finish() + already-installed incSim + full-context adaptivePredict
		ParserATNSimulator origInterp = p.getInterpreter();
		GreenCstParserDriver dAbort = GreenCstParserDriver.begin(p, sess);
		assertTrue(dAbort.canDirectPrecSwitch());
		dAbort.enterRule(0, 0, -1);
		dAbort.incSim.force_global_context = true;
		assertTrue(dAbort.adaptivePredict(0) >= 1); // records full-context depth!
		dAbort.incSim.force_global_context = false;
		// Also begin with parser already carrying an IncrementalParserATNSimulator (line 50)
		GreenCstParserDriver dSameSim = GreenCstParserDriver.begin(p, sess);
		dSameSim.end();
		dAbort.end(); // unfinished -> session.abortParse() + restores origInterp!
		assertSame(origInterp, p.getInterpreter());
	}

	@Test
	public void testIncrementalParseSessionPurityReuseRejectionAndTelemetry() {
		ATN pureAtn = buildReusableParserAtn();
		ATN lexAtn = TestCovRuntimeCoreIncrementalEditsAndLexer.buildMiniLexerAtn(false);

		// 1. verifyAtnPurity matrix:
		// (a) pure ATN -> true
		assertTrue(IncrementalParseSession.verifyAtnPurity(pureAtn, null));
		// (b) null state slot skipped; user ActionTransition -> false
		ATN actAtn = new ATN(ATNType.PARSER, T_PAIR);
		actAtn.states.add(null);
		RuleStartState aStart = new RuleStartState();
		RuleStopState aStop = new RuleStopState();
		aStart.stopState = aStop;
		addState(actAtn, aStart, 0);
		addState(actAtn, aStop, 0);
		aStart.addTransition(new ActionTransition(aStop, 0, 0, false)); // user action index 0 -> impure!
		actAtn.ruleToStartState = new RuleStartState[] { aStart };
		actAtn.ruleToStopState = new RuleStopState[] { aStop };
		assertFalse(IncrementalParseSession.verifyAtnPurity(actAtn, null));

		// (c) synthetic left-rec preamble ActionTransition (-1, !isCtxDependent):
		//     both via BlockStartState AND direct entry -> pure!
		ATN lrBlockAtn = new ATN(ATNType.PARSER, T_PAIR);
		RuleStartState lrS = new RuleStartState(); lrS.isPrecedenceRule = true;
		BasicBlockStartState lrBlk = new BasicBlockStartState();
		BasicState lrPre = new BasicState();
		BlockEndState lrEnd = new BlockEndState(); lrBlk.endState = lrEnd;
		RuleStopState lrStop = new RuleStopState(); lrS.stopState = lrStop;
		for (ATNState st : new ATNState[] { lrS, lrBlk, lrPre, lrEnd, lrStop }) addState(lrBlockAtn, st, 0);
		lrS.addTransition(new EpsilonTransition(lrBlk));
		lrBlk.addTransition(new EpsilonTransition(lrPre));
		lrPre.addTransition(new ActionTransition(lrEnd, 0, -1, false));
		lrEnd.addTransition(new EpsilonTransition(lrStop));
		lrBlockAtn.ruleToStartState = new RuleStartState[] { lrS };
		lrBlockAtn.ruleToStopState = new RuleStopState[] { lrStop };
		assertTrue(IncrementalParseSession.verifyAtnPurity(lrBlockAtn, null));

		ATN lrDirectAtn = new ATN(ATNType.PARSER, T_PAIR);
		RuleStartState lrdS = new RuleStartState(); lrdS.isPrecedenceRule = true;
		BasicState lrdPre = new BasicState();
		RuleStopState lrdStop = new RuleStopState(); lrdS.stopState = lrdStop;
		for (ATNState st : new ATNState[] { lrdS, lrdPre, lrdStop }) addState(lrDirectAtn, st, 0);
		lrdS.addTransition(new EpsilonTransition(lrdPre));
		lrdPre.addTransition(new ActionTransition(lrdStop, 0, -1, false));
		lrDirectAtn.ruleToStartState = new RuleStartState[] { lrdS };
		lrDirectAtn.ruleToStopState = new RuleStopState[] { lrdStop };
		assertTrue(IncrementalParseSession.verifyAtnPurity(lrDirectAtn, null));

		// (d) PredicateTransition: ctxDependent -> false, parser==null -> false, un-allowlisted -> false, forward-only -> true
		ATN predAtn = new ATN(ATNType.PARSER, T_PAIR);
		RuleStartState ps = new RuleStartState();
		RuleStopState pe = new RuleStopState(); ps.stopState = pe;
		addState(predAtn, ps, 0); addState(predAtn, pe, 0);
		ps.addTransition(new PredicateTransition(pe, 0, 0, true)); // ctxDependent
		predAtn.ruleToStartState = new RuleStartState[] { ps };
		predAtn.ruleToStopState = new RuleStopState[] { pe };
		assertFalse(IncrementalParseSession.verifyAtnPurity(predAtn, null));

		ps.removeTransition(0);
		ps.addTransition(new PredicateTransition(pe, 0, 0, false));
		assertFalse(IncrementalParseSession.verifyAtnPurity(predAtn, null)); // parser == null
		@SuppressWarnings("deprecation")
		Parser allowParser = new Parser(null) {
			@Override public boolean sempred(RuleContext ctx, int r, int idx) { return true; }
			@Override public String getSempredText(int r, int idx) { return "_input.LA(1) == 1"; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return predAtn; }
		};
		assertTrue(IncrementalParseSession.verifyAtnPurity(predAtn, allowParser));

		// 2. Session API edge paths: setNextUnattachedRawToken(<0), commitParse without active mode, config/epoch change
		IncrementalParseSession sess = new IncrementalParseSession(pureAtn);
		assertTrue(sess.isAtnPure());
		assertNull(sess.getPreviousCst());
		try { sess.setNextUnattachedRawToken(-1); fail(); } catch (IllegalArgumentException expected) {}
		sess.setNextUnattachedRawToken(3);
		assertEquals(3, sess.getNextUnattachedRawToken());

		// Build a baseline CST with multiple reusable & non-reusable subtrees:
		// stmt0 (error), stmt1 (reqCtxDepth=1), stmt2 (small <4), stmt3 (overflow lk=MAX_VALUE), stmt4 (clean reusable!), stmt5 (clean reusable!)
		StringBuilder docSb = new StringBuilder();
		for (int i = 0; i < 40; i++) docSb.append('a');
		CharStream cs = CharStreams.fromString(docSb.toString());
		IncrementalLexerSession lexSess = new IncrementalLexerSession(
			TestCovRuntimeCoreIncrementalEditsAndLexer.createMiniLexer(lexAtn, cs));
		LexResult lex0 = lexSess.lexInitial(cs);

		GreenCstBuilder b0 = new GreenCstBuilder();
		b0.enterRule(0, 1, 0);
		// stmt0 (tokens 0..3): FLAG_HAS_ERROR
		b0.enterRule(1, 1, 0);
		b0.markError();
		for (int i = 0; i < 4; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(3);
		// stmt1 (tokens 4..7): reqCtxDepth = 1
		b0.enterRule(1, 1, 4);
		b0.recordFullContextDepth(1);
		for (int i = 4; i < 8; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(7);
		// stmt2 (tokens 8..9): tokWidth = 2 < MIN_REUSE_GRANULARITY (4)
		b0.enterRule(1, 1, 8);
		for (int i = 8; i < 10; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(9);
		// stmt3 (tokens 10..13): lkDelta = Integer.MAX_VALUE
		b0.enterRule(1, 1, 10);
		for (int i = 10; i < 14; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(Integer.MAX_VALUE);
		// stmt4 (tokens 14..17): clean reusable!
		b0.enterRule(1, 1, 14);
		for (int i = 14; i < 18; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(17);
		// stmt5 (tokens 18..21): clean reusable!
		b0.enterRule(1, 1, 18);
		for (int i = 18; i < 22; i++) b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, i);
		b0.exitRule(21);
		// trailing leaf at 22 + EOF at 40
		b0.appendToken(T_ID, 0, 1, 1, false, null, 0, 0, 22);
		b0.appendToken(Token.EOF, 0, 0, 1, false, null, 0, 0, 40);
		b0.exitRule(40);
		GreenCst baseCst = b0.finish(cs, RULE_NAMES);
		sess.commitParse(baseCst); // activePredictionMode == null branch
		assertSame(baseCst, sess.getPreviousCst());

		// Prepare synthetic 4-interval SpliceInterval array to exercise findSpliceForNewToken (cached, next, binary search, miss)
		SpliceInterval[] fourIv = new SpliceInterval[] {
			new SpliceInterval(0, 14, 0, 0),
			new SpliceInterval(14, 19, 0, 0), // stmt4 (14..17) fits cleanly (reqStop=18 < 19)!
			new SpliceInterval(19, 24, 0, 0),
			new SpliceInterval(25, 35, 0, 0)
		};
		LexResult fakeLex = new LexResult(lex0.tokenStream, fourIv, 1, lex0.totalTokenCount, 40, true);
		Parser p = makeParser(pureAtn, lex0.tokenStream);
		// Verify PredictionMode change & ATN epoch change disable reuse
		p.getInterpreter().setPredictionMode(PredictionMode.LL);
		sess.beginIncrementalParse(p, lex0.tokenStream, fakeLex, false);
		sess.commitParse(baseCst); // locks lastPredictionMode = LL
		p.getInterpreter().setPredictionMode(PredictionMode.SLL);
		sess.beginIncrementalParse(p, lex0.tokenStream, fakeLex, false);
		GreenCstBuilder bProbe = new GreenCstBuilder();
		try {
			bProbe.enterRule(0, 1, 0);
			assertFalse(sess.tryReuse(bProbe, 1, 3, 0)); // disabled by PredictionMode mismatch!
			bProbe.exitRule(0);
		}
		finally { bProbe.abort(); }

		// Restore LL mode and bump ATN epoch via addState -> disables reuse
		p.getInterpreter().setPredictionMode(PredictionMode.LL);
		BasicState extraState = new BasicState();
		extraState.stateNumber = pureAtn.states.size();
		pureAtn.addState(extraState);
		sess.beginIncrementalParse(p, lex0.tokenStream, fakeLex, false);
		GreenCstBuilder bEpoch = new GreenCstBuilder();
		try {
			bEpoch.enterRule(0, 1, 0);
			assertFalse(sess.tryReuse(bEpoch, 1, 3, 0));
			bEpoch.exitRule(0);
		}
		finally { bEpoch.abort(); }
		sess.commitParse(baseCst); // updates lastAtnStructuralEpoch!

		// Now exercise every rejection & acceptance gate in tryReuse!
		sess.beginIncrementalParse(p, lex0.tokenStream, fakeLex, true);
		GreenCstBuilder bReuse = new GreenCstBuilder();
		try {
			bReuse.enterRule(0, 1, 0);
			// P-1 listener attached blocks reuse
			ParseTreeListener dummyL = new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode n) {}
				@Override public void visitErrorNode(ErrorNode n) {}
				@Override public void enterEveryRule(ParserRuleContext ctx) {}
				@Override public void exitEveryRule(ParserRuleContext ctx) {}
			};
			p.addParseListener(dummyL);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			p.removeParseListener(dummyL);

			// stmt0 at 0 (FLAG_HAS_ERROR) -> false & descend
			lex0.tokenStream.seek(0); sess.setNextUnattachedRawToken(0);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// stmt1 at 4 (reqCtxDepth > 0) -> false & descend
			lex0.tokenStream.seek(4); sess.setNextUnattachedRawToken(4);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// stmt2 at 8 (tokWidth < 4) -> false & descend
			lex0.tokenStream.seek(8); sess.setNextUnattachedRawToken(8);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// stmt3 at 10 (lkDelta == MAX_VALUE) -> false & descend
			lex0.tokenStream.seek(10); sess.setNextUnattachedRawToken(10);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// expectedOldFullStart < iv.oldTokStart -> false (line 274)
			lex0.tokenStream.seek(14); sess.setNextUnattachedRawToken(0);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// stmt4 at 14: SUCCESSFUL REUSE! (also exercises next-interval hit in findSpliceForNewToken!)
			lex0.tokenStream.seek(14); sess.setNextUnattachedRawToken(14);
			assertTrue(sess.tryReuse(bReuse, 1, 3, 0));
			assertEquals(1, sess.getLastReusedSubtreeCount());
			assertEquals(5L, sess.getLastReusedNodeCount());
			assertEquals(18, sess.getNextUnattachedRawToken());
			// stmt5 at 18 inside interval [14, 19): reqStop = 22 >= 19 -> false & descend (lines 312-313)
			lex0.tokenStream.seek(18); sess.setNextUnattachedRawToken(18);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// Leaf at 22: OldTreeCursor lands on leaf -> returns false (line 526)
			lex0.tokenStream.seek(22); sess.setNextUnattachedRawToken(22);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// Token in gap (24) -> findSpliceForNewToken binary search miss -> null -> false
			lex0.tokenStream.seek(24); sess.setNextUnattachedRawToken(24);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			// Token in interval 3 (30) -> binary search hit, cursor reaches exhaustion
			lex0.tokenStream.seek(30); sess.setNextUnattachedRawToken(30);
			assertFalse(sess.tryReuse(bReuse, 1, 3, 0));
			bReuse.exitRule(30);
		}
		finally {
			bReuse.abort();
			sess.abortParse();
		}

		// eofAppended rejection (lines 322-323): oldEofTokIdx == 18 with eofAppended == true rejects stmt4 (14..17, reqStop=18)!
		LexResult eofLex = new LexResult(lex0.tokenStream, new SpliceInterval[] { new SpliceInterval(0, 35, 0, 0) }, 1, lex0.totalTokenCount, 18, true);
		sess.beginIncrementalParse(p, lex0.tokenStream, eofLex, true);
		GreenCstBuilder bEofRej = new GreenCstBuilder();
		try {
			bEofRej.enterRule(0, 1, 0);
			lex0.tokenStream.seek(14); sess.setNextUnattachedRawToken(14);
			assertFalse(sess.tryReuse(bEofRej, 1, 3, 0));
			// Also test tokStart > expectedOldFullStart (line 504): seek back to 12 after cursor passed 14!
			lex0.tokenStream.seek(12); sess.setNextUnattachedRawToken(12);
			assertFalse(sess.tryReuse(bEofRej, 1, 3, 0));
			bEofRej.exitRule(14);
		}
		finally {
			bEofRej.abort();
			sess.abortParse();
		}
	}

	@Test
	public void testIncrementalParserInterpreterAndSimulator() {
		ATN pAtn = buildReusableParserAtn();
		ATN lAtn = TestCovRuntimeCoreIncrementalEditsAndLexer.buildMiniLexerAtn(false);
		Lexer lex = TestCovRuntimeCoreIncrementalEditsAndLexer.createMiniLexer(lAtn, CharStreams.fromString(""));

		// 1. IncrementalParserInterpreter end-to-end: parseInitial -> applyEdits (with reuse!) -> parseFresh bit-identity
		IncrementalParserInterpreter interp = new IncrementalParserInterpreter(
			"Inc.g4", VOCAB, RULE_NAMES, pAtn, lex);
		assertNotNull(interp.getLexerSession());
		assertNotNull(interp.getParseSession());

		String d0 = "a a a a  a a a a  a a a a"; // 3 stmt subtrees of width 4
		GreenCst c0 = interp.parseInitial(CharStreams.fromString(d0), 0);
		assertEquals(d0, c0.getText(0, d0.length()));

		// Edit first stmt -> second & third stmts reused!
		EditMap e1 = EditMap.single(d0.length(), TextEdit.of(0, 1, "b"));
		String d1 = e1.apply(d0);
		GreenCst c1 = interp.applyEdits(CharStreams.fromString(d1), e1, 0);
		GreenCst fresh1 = interp.parseFresh(CharStreams.fromString(d1), 0);
		assertEquals(fresh1.toStringTree(), c1.toStringTree());
		assertTrue("Expected subtree reuse on untouched trailing stmts",
			interp.getParseSession().getLastReusedSubtreeCount() >= 1);

		// Edit touching EOF (eofTouched = true) + precedence rule 2 (enterRecursionRule + pushNewRecursionContext)
		EditMap eEnd = EditMap.single(d1.length(), TextEdit.of(d1.length(), d1.length(), " a a a a"));
		String d2 = eEnd.apply(d1);
		GreenCst c2 = interp.applyEdits(CharStreams.fromString(d2), eEnd, 0);
		assertEquals(d2, c2.getText(0, d2.length()));

		// Parse precedence rule 2 directly ("a [a [a")
		GreenCst precCst = interp.parseFresh(CharStreams.fromString("a [a [a"), 2);
		assertTrue(precCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_IS_LEFT_REC_ROOT));

		// 2. Interpreter error/predicate/set/action/dead-state paths:
		//    Rule 0: Decision(1-alt) -> Action -> SetTransition(ID|LBR) -> Predicate(fails) -> Atom(ID) -> deadState(0 trans)
		ATN richAtn = new ATN(ATNType.PARSER, T_PAIR);
		RuleStartState rs = new RuleStartState();
		RuleStopState re = new RuleStopState(); rs.stopState = re;
		BasicBlockStartState oneAlt = new BasicBlockStartState();
		BlockEndState oneEnd = new BlockEndState(); oneAlt.endState = oneEnd;
		BasicState sAct = new BasicState();
		BasicState sSet = new BasicState();
		BasicState sAtom = new BasicState();
		BasicState sPred = new BasicState();
		BasicState sDead = new BasicState();
		for (ATNState st : new ATNState[] { rs, oneAlt, sAct, sSet, sAtom, sPred, oneEnd, sDead, re }) {
			addState(richAtn, st, 0);
		}
		oneAlt.decision = 0;
		richAtn.decisionToState.add(oneAlt);
		rs.addTransition(new EpsilonTransition(oneAlt));
		oneAlt.addTransition(new EpsilonTransition(sAct)); // 1 transition DecisionState!
		sAct.addTransition(new ActionTransition(sSet, 0, 0, false));
		sSet.addTransition(new SetTransition(sAtom, IntervalSet.of(T_ID, T_LBR)));
		sAtom.addTransition(new AtomTransition(sPred, T_ID));
		sPred.addTransition(new PredicateTransition(sDead, 0, 0, false));
		// sDead has 0 transitions -> hits p.getNumberOfTransitions() == 0 break!
		richAtn.ruleToStartState = new RuleStartState[] { rs };
		richAtn.ruleToStopState = new RuleStopState[] { re };
		richAtn.clearDFA();

		IncrementalParserInterpreter richInterp = new IncrementalParserInterpreter(
			"Rich.g4", VOCAB, new String[] { "r0" }, richAtn, lex);
		// Valid input hits Action, SetTransition, AtomTransition, PredicateTransition (FLAG_HAS_PREDICATE), and sDead
		GreenCst okCst = richInterp.parseInitial(CharStreams.fromString("a a"), 0);
		assertTrue(okCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_PREDICATE));
		// Set miss ('[' is in set, so use 'a' then '[' on AtomTransition(T_ID) for single-token deletion!)
		// Note: 'ab' is T_PAIR (not in {T_ID, T_LBR}) -> Set miss!
		GreenCst errCst = richInterp.parseFresh(CharStreams.fromString("ab a"), 0);
		assertTrue(errCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_ERROR));
		// Single-token deletion on AtomTransition: "a ab a" -> skips T_PAIR as error token & consumes 'a'
		GreenCst delCst = richInterp.parseFresh(CharStreams.fromString("a ab a"), 0);
		assertTrue(delCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_ERROR));
		// Single-token insertion (synthetic missing token on AtomTransition): "a" -> missing second ID!
		GreenCst insCst = richInterp.parseFresh(CharStreams.fromString("a"), 0);
		assertTrue(insCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_ERROR));
		// Unchecked exception inside applyEdits (invalid startRuleIndex) exercises finally abort cleanup (lines 180-182)!
		try {
			interp.applyEdits(CharStreams.fromString(d1), EditMap.build(d1.length(), Collections.<TextEdit>emptyList()), 99);
			fail("expected ArrayIndexOutOfBoundsException");
		}
		catch (ArrayIndexOutOfBoundsException expected) {}

		// PrecedencePredicateTransition failure throws FailedPredicateException caught & recovered by parseRule
		ATN failPrecAtn = new ATN(ATNType.PARSER, T_PAIR);
		RuleStartState fpS = new RuleStartState(); fpS.isPrecedenceRule = true;
		RuleStopState fpE = new RuleStopState(); fpS.stopState = fpE;
		BasicState fpMid = new BasicState();
		addState(failPrecAtn, fpS, 0); addState(failPrecAtn, fpMid, 0); addState(failPrecAtn, fpE, 0);
		fpS.addTransition(new PrecedencePredicateTransition(fpMid, -1)); // -1 < entryPrec(0) -> FailedPredicateException!
		fpMid.addTransition(new AtomTransition(fpE, T_ID));
		failPrecAtn.ruleToStartState = new RuleStartState[] { fpS };
		failPrecAtn.ruleToStopState = new RuleStopState[] { fpE };
		failPrecAtn.clearDFA();
		IncrementalParserInterpreter fpInterp = new IncrementalParserInterpreter(
			"FP.g4", VOCAB, new String[] { "r0" }, failPrecAtn, lex);
		GreenCst fpCst = fpInterp.parseInitial(CharStreams.fromString("a"), 0);
		assertTrue(fpCst.getRootSlab().hasFlag(0, GreenSlab.FLAG_HAS_ERROR));

		// 3. IncrementalParserATNSimulator: copyConfigurationFrom, isIncrementalDirectPrecEligible (all 7 flags),
		//    4-arg adaptivePredict(useContext=true/false), computeStartState(useContext=true), reportAttemptingFullContext
		CommonTokenStream simCts = new CommonTokenStream(new ListTokenSource(makeToks(T_ID, T_ID)));
		Parser simP = makeParser(pAtn, simCts);
		IncrementalParserATNSimulator sim = new IncrementalParserATNSimulator(simP, pAtn);
		ParserATNSimulator srcSim = new ParserATNSimulator(simP, pAtn);
		srcSim.setPredictionMode(PredictionMode.SLL);
		sim.copyConfigurationFrom(srcSim);
		assertEquals(PredictionMode.SLL, sim.getPredictionMode());
		assertTrue(sim.snapshotStartState());
		assertTrue(sim.isIncrementalDirectPrecEligible());

		// Toggle each of the 7 flags in isIncrementalDirectPrecEligible
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(sim.isIncrementalDirectPrecEligible());
		sim.setPredictionMode(PredictionMode.LL);
		sim.optimize_ll1 = false; assertFalse(sim.isIncrementalDirectPrecEligible()); sim.optimize_ll1 = true;
		sim.always_try_local_context = false; assertFalse(sim.isIncrementalDirectPrecEligible()); sim.always_try_local_context = true;
		sim.force_global_context = true; assertFalse(sim.isIncrementalDirectPrecEligible()); sim.force_global_context = false;
		sim.reportAmbiguities = true; assertFalse(sim.isIncrementalDirectPrecEligible()); sim.reportAmbiguities = false;
		assertTrue(sim.isIncrementalDirectPrecEligible());

		// Multi-level caller chain for countCallerDepth & adaptivePredict(4-arg) & reportAttemptingFullContext
		ParserRuleContext grand = new ParserRuleContext(null, -1);
		ParserRuleContext parent = new ParserRuleContext(grand, 3);
		ParserRuleContext child = new ParserRuleContext(parent, 3);
		assertEquals(1, sim.adaptivePredict(simCts, 0, child, false));
		assertFalse(sim.wasLastPredictionFullContext());
		assertEquals(0, sim.getLastPoppedFrames());

		assertEquals(1, sim.adaptivePredict(simCts, 0, child, true));
		assertTrue(sim.wasLastPredictionFullContext());
		assertEquals(2, sim.getLastPoppedFrames());

		// Calling adaptivePredict(3-arg) with force_global_context=true triggers computeStartState/execDFA useContext=true
		sim.force_global_context = true;
		assertEquals(1, sim.adaptivePredict(simCts, 0, child));
		assertTrue(sim.wasLastPredictionFullContext());
		assertEquals(2, sim.getLastPoppedFrames());
	}
}
