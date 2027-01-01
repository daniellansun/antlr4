/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DiagnosticErrorListener;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.UnbufferedTokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.WritableToken;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted tests for {@code Polish1 F05a-runtime}: deferred epsilon-sync
 * latching across rule exits/recursions, Win B fused match helpers
 * ({@code matchOpt}/{@code matchStar}/{@code matchOptPredict}/{@code matchStarPredict}),
 * transient {@code predictSpine} reuse &amp; exception detachment, thread-pooled
 * scratch lifecycle/re-entrancy/caps, and pure-packed compact lookup/advance
 * edge cases.
 */
public class TestFlatCstPolishOpt {
	private static final int T_ID = 1;
	private static final int T_INT = 2;
	private static final int T_PLUS = 3;
	private static final int T_SEMI = 5;
	private static final int T_EQ = 6;
	private static final int T_RPAREN = 8;
	private static final int T_BANG = 10;
	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, null, null, "'+'", "'*'", "';'", "'='", "'('", "')'", null, "'!'" },
		new String[] { null, "ID", "INT", "PLUS", "STAR", "SEMI", "EQ", "LP", "RP", "WS", "BANG" });

	/**
	 * Minimal parser with nullable optional rule {@code optPart : ID? ;}
	 * followed by {@code SEMI}, plus star/opt/predict helpers to test deferred
	 * epsilon-sync latching and Win B fused helpers against standard ANTLR.
	 */
	private static final class OptSyncParser extends Parser {
		static final String[] RULE_NAMES = { "prog", "optPart", "wrap" };
		static final ATN SHARED_ATN = buildAtn();
		static int sProgStart, sOptStart, sOptDec, sOptTok, sSemi, sStarStart, sStarTok, sStarBack, sEof, sWrapStart;

		private static ATN buildAtn() {
			ATN atn = new ATN(ATNType.PARSER, T_BANG);
			RuleStartState rProg = new RuleStartState(); rProg.ruleIndex = 0; atn.addState(rProg);
			RuleStopState rProgStop = new RuleStopState(); rProgStop.ruleIndex = 0; atn.addState(rProgStop);
			rProg.stopState = rProgStop;
			RuleStartState rOpt = new RuleStartState(); rOpt.ruleIndex = 1; atn.addState(rOpt);
			RuleStopState rOptStop = new RuleStopState(); rOptStop.ruleIndex = 1; atn.addState(rOptStop);
			rOpt.stopState = rOptStop;
			RuleStartState rWrap = new RuleStartState(); rWrap.ruleIndex = 2; atn.addState(rWrap);
			RuleStopState rWrapStop = new RuleStopState(); rWrapStop.ruleIndex = 2; atn.addState(rWrapStop);
			rWrap.stopState = rWrapStop;

			atn.ruleToStartState = new RuleStartState[] { rProg, rOpt, rWrap };
			atn.ruleToStopState = new RuleStopState[] { rProgStop, rOptStop, rWrapStop };
			sProgStart = rProg.stateNumber;
			sOptStart = rOpt.stateNumber;
			sWrapStart = rWrap.stateNumber;

			// optPart : ID? ;
			BasicBlockStartState optDec = new BasicBlockStartState(); optDec.ruleIndex = 1; atn.addState(optDec);
			BasicState optTok = new BasicState(); optTok.ruleIndex = 1; atn.addState(optTok);
			BlockEndState optEnd = new BlockEndState(); optEnd.ruleIndex = 1; atn.addState(optEnd);
			optDec.endState = optEnd;
			atn.defineDecisionState(optDec);
			rOpt.addTransition(new EpsilonTransition(optDec));
			optDec.addTransition(new EpsilonTransition(optTok));
			optDec.addTransition(new EpsilonTransition(optEnd));
			optTok.addTransition(new AtomTransition(optEnd, T_ID));
			optEnd.addTransition(new EpsilonTransition(rOptStop));
			sOptDec = optDec.stateNumber;
			sOptTok = optTok.stateNumber;

			// prog : optPart '+'* ';' EOF ;
			BasicState callOpt = new BasicState(); callOpt.ruleIndex = 0; atn.addState(callOpt);
			BasicState afterOpt = new BasicState(); afterOpt.ruleIndex = 0; atn.addState(afterOpt);
			StarLoopEntryState starEntry = new StarLoopEntryState(); starEntry.ruleIndex = 0; atn.addState(starEntry);
			StarBlockStartState starBody = new StarBlockStartState(); starBody.ruleIndex = 0; atn.addState(starBody);
			BasicState starTok = new BasicState(); starTok.ruleIndex = 0; atn.addState(starTok);
			BlockEndState starEnd = new BlockEndState(); starEnd.ruleIndex = 0; atn.addState(starEnd);
			StarLoopbackState starBack = new StarLoopbackState(); starBack.ruleIndex = 0; atn.addState(starBack);
			BasicState semiSt = new BasicState(); semiSt.ruleIndex = 0; atn.addState(semiSt);
			BasicState eofSt = new BasicState(); eofSt.ruleIndex = 0; atn.addState(eofSt);
			starBody.endState = starEnd;
			starEntry.loopBackState = starBack;
			atn.defineDecisionState(starEntry);
			atn.defineDecisionState(starBody);

			rProg.addTransition(new EpsilonTransition(callOpt));
			callOpt.addTransition(new RuleTransition(rOpt, 0, 0, afterOpt));
			afterOpt.addTransition(new EpsilonTransition(starEntry));
			starEntry.addTransition(new EpsilonTransition(starBody));
			starEntry.addTransition(new EpsilonTransition(semiSt));
			starBody.addTransition(new EpsilonTransition(starTok));
			starTok.addTransition(new AtomTransition(starEnd, T_PLUS));
			starEnd.addTransition(new EpsilonTransition(starBack));
			starBack.addTransition(new EpsilonTransition(starEntry));
			semiSt.addTransition(new AtomTransition(eofSt, T_SEMI));
			eofSt.addTransition(new AtomTransition(rProgStop, Token.EOF));

			// wrap : optPart ;
			rWrap.addTransition(new RuleTransition(rOpt, 0, 0, rWrapStop));

			sStarStart = starEntry.stateNumber;
			sStarTok = starTok.stateNumber;
			sStarBack = starBack.stateNumber;
			sSemi = semiSt.stateNumber;
			sEof = eofSt.stateNumber;
			atn.clearDFA();
			return atn;
		}

		OptSyncParser(TokenStream input) {
			super(input);
			setInterpreter(new ParserATNSimulator(this, SHARED_ATN));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String[] getRuleNames() { return RULE_NAMES; }
		@Override public String getGrammarFileName() { return "OptSync.g4"; }
		@Override public ATN getATN() { return SHARED_ATN; }

		ParserRuleContext progStd(boolean usePredict) throws RecognitionException {
			ParserRuleContext ctx = new ParserRuleContext(null, -1) {
				@Override public int getRuleIndex() { return 0; }
			};
			enterRule(ctx, sProgStart, 0);
			try {
				setState(sProgStart);
				optPartStd(usePredict);
				if (usePredict) {
					_matchStarPredict(sStarStart, sStarTok, sStarBack, 1, 1, T_PLUS);
				}
				else {
					_matchStar(sStarStart, sStarTok, sStarBack, T_PLUS);
				}
				_match(sSemi, T_SEMI);
				setState(sEof);
				match(Token.EOF);
			}
			catch (RecognitionException re) {
				_recover(ctx, re);
			}
			finally {
				exitRule();
			}
			return ctx;
		}

		private void optPartStd(boolean usePredict) throws RecognitionException {
			ParserRuleContext ctx = new ParserRuleContext(_ctx, getState()) {
				@Override public int getRuleIndex() { return 1; }
			};
			enterRule(ctx, sOptStart, 1);
			try {
				if (usePredict) {
					_matchOptPredict(sOptDec, sOptTok, 0, 1, T_ID);
				}
				else {
					_matchOpt(sOptDec, sOptTok, T_ID);
				}
			}
			catch (RecognitionException re) {
				_recover(ctx, re);
			}
			finally {
				exitRule();
			}
		}

		FlatCst progFlat(boolean usePredict) throws RecognitionException {
			FlatCstBuilder fc = FlatCstBuilder.begin(this);
			try {
				fc.enterRule(0, 1, sProgStart, -1);
				try {
					fc.enterRule(1, 1, sOptStart, sProgStart);
					try {
						if (usePredict) {
							fc.matchOptPredict(sOptDec, sOptTok, 0, 1, T_ID);
						}
						else {
							fc.matchOpt(sOptDec, sOptTok, T_ID);
						}
					}
					catch (RecognitionException re) {
						fc.recover(re);
					}
					finally {
						fc.exitRule();
					}
					if (usePredict) {
						fc.matchStarPredict(sStarStart, sStarTok, sStarBack, 1, 1, T_PLUS);
					}
					else {
						fc.matchStar(sStarStart, sStarTok, sStarBack, T_PLUS);
					}
					fc.match(sSemi, T_SEMI);
					fc.matchEOF(sEof);
				}
				catch (RecognitionException re) {
					fc.recover(re);
				}
				finally {
					fc.exitRule();
				}
				return fc.finish();
			}
			finally {
				fc.end();
			}
		}
	}

	@Test
	public void winBFusedHelpersAndDeferredSyncUnwindParity() throws Exception {
		String[] inputs = {
			";",
			"a;",
			"+;",
			"+++;",
			"a+++;",
			"=",     // mismatches after optPart exited with deferred epsilon latch!
			"a =",   // mismatches after star exited with deferred epsilon latch!
			"1 ;"    // extraneous/mismatch token triggering deferred nextTokensContext!
		};
		for (boolean usePredict : new boolean[] { false, true }) {
			for (String src : inputs) {
				final List<String> stdErrors = new ArrayList<>();
				OptSyncParser stdP = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer(src)));
				stdP.removeErrorListeners();
				stdP.addErrorListener(new BaseErrorListener() {
					@Override
					public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String msg, RecognitionException e) {
						stdErrors.add(l + ":" + c + ":" + msg + ":" + (e != null ? e.getOffendingState() : -1));
					}
				});
				ParserRuleContext stdTree = stdP.progStd(usePredict);

				final List<String> flatErrors = new ArrayList<>();
				OptSyncParser flatP = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer(src)));
				flatP.removeErrorListeners();
				flatP.addErrorListener(new BaseErrorListener() {
					@Override
					public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String msg, RecognitionException e) {
						flatErrors.add(l + ":" + c + ":" + msg + ":" + (e != null ? e.getOffendingState() : -1));
					}
				});
				FlatCst flatCst = flatP.progFlat(usePredict);

				assertEquals("Error parity mismatch for usePredict=" + usePredict + " input=" + src,
					stdErrors, flatErrors);
				TestFlatCst.assertExactTreeParity(stdTree, flatCst.materializeParseTree());
			}
		}
	}

	@Test
	public void deferredSyncDeepUnwindPartialEndAndNoSyncStrategy() throws Exception {
		// Deep unwind (> 32 frames) after latching deferredSyncState at depth 40 triggers growDeferredFrames
		OptSyncParser p = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer("=")));
		p.removeErrorListeners();
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			for (int i = 0; i < 40; i++) {
				b.enterRule(1, 1, OptSyncParser.sOptStart, i == 0 ? -1 : OptSyncParser.sOptStart);
			}
			// Triggers probe == 0 (EPSILON) at depth 40
			assertEquals(T_EQ, b.syncLa(OptSyncParser.sOptDec));
			assertEquals(OptSyncParser.sOptDec, b.deferredSyncState);
			assertEquals(40, b.deferredSyncDepth);
			// Exercise laAt when deferredSyncState >= 0 (must route through syncLa)
			assertEquals(T_EQ, b.laAt(OptSyncParser.sOptDec));
			// Unwind 36 frames -> grows deferredFrames beyond 64 ints
			for (int i = 0; i < 36; i++) {
				b.exitRule();
			}
			assertEquals(4, b.deferredLivePrefix);
			assertNotNull(b.deferredFrames);
			assertTrue(b.deferredFrames.length >= 80);
			// Partial-rule exit (not matchedEOF): end() must flush deferred sync onto DefaultErrorStrategy
			for (int i = 0; i < 4; i++) {
				b.exitRule();
			}
			b.finish();
		}
		finally {
			b.end();
			b.end(); // idempotent second end()
		}

		// BailErrorStrategy (fastNoSyncHandler) -> fastSyncProbe returns 2 without latching
		OptSyncParser bailP = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer(";")));
		bailP.setErrorHandler(new BailErrorStrategy());
		FlatCstBuilder bb = FlatCstBuilder.begin(bailP);
		try {
			bb.enterRule(0, 1, OptSyncParser.sProgStart, -1);
			assertEquals(T_SEMI, bb.syncLa(OptSyncParser.sOptDec));
			assertEquals(-1, bb.deferredSyncState);
			bb.exitRule();
			bb.finish();
		}
		finally {
			bb.end();
		}
	}

	@Test
	public void scratchPoolReuseReentrancyAndCapEviction() throws Exception {
		// 1. Sequential parses reuse pooled scratch arrays on platform thread
		TestFlatCst.MiniParser p1 = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1;")));
		FlatCstBuilder b1 = FlatCstBuilder.begin(p1);
		int[] firstKp = b1.kindAndPayload;
		int[] firstFs = b1.frameStack;
		b1.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
		b1.exitRule();
		b1.finish();
		b1.end();

		TestFlatCst.MiniParser p2 = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("b = 2;")));
		FlatCstBuilder b2 = FlatCstBuilder.begin(p2);
		assertSame("Sequential platform-thread parses should reuse pooled kindAndPayload", firstKp, b2.kindAndPayload);
		assertSame("Sequential platform-thread parses should reuse pooled frameStack", firstFs, b2.frameStack);

		// 2. Re-entrant nested FlatCstBuilder.begin() on same thread gets completely disjoint arrays
		TestFlatCst.MiniParser pNested = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("c = 3;")));
		FlatCstBuilder bNested = FlatCstBuilder.begin(pNested);
		try {
			assertNotSame("Re-entrant nested builder must not alias outer kindAndPayload",
				b2.kindAndPayload, bNested.kindAndPayload);
			assertNotSame("Re-entrant nested builder must not alias outer frameStack",
				b2.frameStack, bNested.frameStack);
			bNested.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
			bNested.match(TestFlatCst.MiniParser.S_STMT_ID, T_ID);
			bNested.exitRule();
			assertEquals(2, bNested.finish().getNodeCount());
		}
		finally {
			bNested.end();
		}
		b2.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
		b2.match(TestFlatCst.MiniParser.S_STMT_ID, T_ID);
		b2.exitRule();
		assertEquals(2, b2.finish().getNodeCount());
		b2.end();

		// 3. Oversized node array (> 32768) & deep stack (> 256 frames) are NOT retained in pool
		TestFlatCst.MiniParser pBig = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1;")));
		FlatCstBuilder bBig = FlatCstBuilder.begin(pBig);
		try {
			for (int d = 0; d < 260; d++) {
				bBig.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
			}
			for (int i = 0; i < 33000; i++) {
				bBig.addToken(0);
			}
			assertTrue(bBig.kindAndPayload.length > 32768);
			assertTrue(bBig.frameStack.length > (256 << FlatCstBuilder.FRAME_SHIFT));
			for (int d = 0; d < 260; d++) {
				bBig.exitRule();
			}
			assertEquals(33260, bBig.finish().getNodeCount());
		}
		finally {
			bBig.end();
		}

		TestFlatCst.MiniParser pAfter = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("x = 1;")));
		FlatCstBuilder bAfter = FlatCstBuilder.begin(pAfter);
		try {
			assertTrue("Pool must cap retained node array <= 32768", bAfter.kindAndPayload.length <= 32768);
			assertTrue("Pool must cap retained frameStack <= 2048 ints",
				bAfter.frameStack.length <= (256 << FlatCstBuilder.FRAME_SHIFT));
		}
		finally {
			bAfter.end();
		}
	}

	@Test
	public void predictSpineReuseExceptionDetachmentAndCustomDiagnostics() throws Exception {
		// 1. Default listeners & empty listeners qualify for transient predictSpine reuse
		TestFlatCst.MiniParser p = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1 + 2;")));
		assertTrue(FlatCstParserSupport.canReusePredictSpine(p));
		p.removeErrorListeners();
		assertTrue(FlatCstParserSupport.canReusePredictSpine(p));

		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			// Build depth 36 (> 32 initial predictSpine array) and trigger predictSlow twice
			for (int i = 0; i < 36; i++) {
				b.enterRule(2, 1, TestFlatCst.MiniParser.S_EXPR_START, i == 0 ? -1 : TestFlatCst.MiniParser.S_EXPR_START);
			}
			int alt1 = FlatCstBuilderOps.predictSlow(b, 0);
			ParserRuleContext[] poolRef = b.predictSpine;
			assertNotNull(poolRef);
			assertTrue(poolRef.length >= 36);
			ParserRuleContext firstSlot = poolRef[0];
			int alt2 = FlatCstBuilderOps.predictSlow(b, 0);
			assertEquals(alt1, alt2);
			assertSame("Second predictSlow must reuse same SpineContext instance", firstSlot, b.predictSpine[0]);

			// Detach predictSpine if adaptivePredict throws NoViableAltException
			b.predictSpine = poolRef;
			for (int i = 0; i < 36; i++) {
				b.exitRule();
			}
		}
		finally {
			b.end();
		}

		// 2. Exception thrown during predictSlow detaches predictSpine so exception.ctx is never mutated
		TestFlatCst.MiniParser badP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("!")));
		badP.removeErrorListeners();
		FlatCstBuilder badB = FlatCstBuilder.begin(badP);
		try {
			badB.enterRule(2, 1, TestFlatCst.MiniParser.S_EXPR_START, -1);
			NoViableAltException caught = null;
			try {
				FlatCstBuilderOps.predictSlow(badB, 0);
			}
			catch (NoViableAltException ex) {
				caught = ex;
			}
			assertNotNull(caught);
			assertNull("predictSpine must be detached on exception", badB.predictSpine);
			assertEquals(2, caught.getCtx().getRuleIndex());
			badB.exitRule();
		}
		finally {
			badB.end();
		}

		// 3. Custom error listener / ProfilingATNSimulator disables predictSpine reuse
		TestFlatCst.MiniParser diagP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1;")));
		diagP.addErrorListener(new DiagnosticErrorListener());
		assertFalse(FlatCstParserSupport.canReusePredictSpine(diagP));

		TestFlatCst.MiniParser profP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1;")));
		profP.removeErrorListeners();
		profP.setInterpreter(new ProfilingATNSimulator(profP));
		assertFalse(FlatCstParserSupport.canReusePredictSpine(profP));
		FlatCst profCst = profP.progFlat();
		assertTrue(profCst.getNodeCount() > 0);
	}

	@Test
	public void packedFastPathsPageBoundariesSetMatchesAndEstimateCaps() throws Exception {
		// estimateInitialNodeCap edge cases
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(null));
		CommonToken tok = new CommonToken(T_ID, "x");
		CommonTokenStream smallFilled = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok)));
		smallFilled.fill();
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(smallFilled));
		List<Token> many = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			many.add(new CommonToken(T_ID, "x"));
		}
		CommonTokenStream medFilled = new CommonTokenStream(new ListTokenSource(many));
		medFilled.fill();
		assertTrue(FlatCstParserSupport.estimateInitialNodeCap(medFilled) >= 300);

		CommonTokenStream emptyListTs = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(emptyListTs));

		CommonTokenStream smallChars = new CommonTokenStream(new TestFlatCst.MiniLexer("a = 1;"));
		assertEquals(256, FlatCstParserSupport.estimateInitialNodeCap(smallChars));
		StringBuilder bigSrc = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			bigSrc.append("a = 1 + 2 + 3; ");
		}
		CommonTokenStream bigChars = new CommonTokenStream(new TestFlatCst.MiniLexer(bigSrc.toString()));
		assertTrue(FlatCstParserSupport.estimateInitialNodeCap(bigChars) > 256);

		UnbufferedTokenStream unbuf = new UnbufferedTokenStream(new TestFlatCst.MiniLexer("a = 1;"));
		assertEquals(64, FlatCstParserSupport.estimateInitialNodeCap(unbuf));

		// Cross 256-token packed page boundaries with match, consume, matchSet2, matchSetMask, pushRecursion, unrollRecursion
		StringBuilder expr300 = new StringBuilder("a = 1");
		for (int i = 0; i < 160; i++) {
			expr300.append(" + 1");
		}
		expr300.append(";");
		String src300 = expr300.toString();

		TestFlatCst.MiniParser stdP = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer(src300)));
		ParserRuleContext stdTree = stdP.progStd();
		CommonTokenStream flatTs = new CommonTokenStream(new TestFlatCst.MiniLexer(src300));
		TestFlatCst.MiniParser flatP = new TestFlatCst.MiniParser(flatTs);
		FlatCst flatCst = flatP.progFlat();
		TestFlatCst.assertExactTreeParity(stdTree, flatCst.materializeParseTree());

		// Pure-packed nextOnChannelIndexAndType on compact page + after materializing WritableToken mutation
		CommonTokenStream packedTs = new CommonTokenStream(new TestFlatCst.MiniLexer("a + b"));
		TestFlatCst.MiniParser pp = new TestFlatCst.MiniParser(packedTs);
		FlatCstBuilder pfc = FlatCstBuilder.begin(pp);
		try {
			pfc.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
			assertEquals(T_ID, pfc.la(1));
			assertEquals(T_PLUS, pfc.la(2));
			long nextPacked = packedTs.nextOnChannelIndexAndType(0);
			assertTrue(nextPacked >= 0L);
			assertEquals(T_PLUS, (int) nextPacked);
			// Exercise matchSet2 & matchSetMask fast paths
			pfc.matchSet2(TestFlatCst.MiniParser.S_STMT_ID, T_ID, T_INT);
			pfc.matchSetMask(TestFlatCst.MiniParser.S_EXPR_OP, 0, 1L << T_PLUS);
			// Materialize token #2 and mutate via WritableToken -> slow path reflects mutated type!
			Token mat = packedTs.LT(1);
			((WritableToken) mat).setType(T_INT);
			assertEquals(T_INT, pfc.la1());
			pfc.match(TestFlatCst.MiniParser.S_EXPR_ATOM, T_INT);
			pfc.matchEOF(TestFlatCst.MiniParser.S_PROG_EOF);
			pfc.exitRule();
			assertEquals(5, pfc.finish().getNodeCount());
		}
		finally {
			pfc.end();
		}

		// Exercise matchWildcard, matchSet, matchSetEOF, match(ttype) EOF & mismatch, throwFailedPredicate(3-arg), pushRecursionSlow guards
		TestFlatCst.MiniParser mp = new TestFlatCst.MiniParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a + 1")));
		mp.removeErrorListeners();
		FlatCstBuilder mfc = FlatCstBuilder.begin(mp);
		try {
			mfc.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
			mfc.matchWildcard(TestFlatCst.MiniParser.S_STMT_ID);
			mfc.matchSet(TestFlatCst.MiniParser.S_EXPR_OP, true);
			mfc.matchSetEOF(TestFlatCst.MiniParser.S_EXPR_ATOM, true);
			mfc.match(Token.EOF); // match(ttype) with Token.EOF
			// pushRecursionSlow deferredLivePrefix + root-level (d == 1)
			mfc.deferredSyncState = TestFlatCst.MiniParser.S_PROG_START;
			mfc.deferredSyncDepth = 1;
			mfc.deferredLivePrefix = 1;
			int rec = mfc.pushRecursion(0, 2, TestFlatCst.MiniParser.S_PROG_START);
			assertTrue(rec > 0);
			assertEquals(0, mfc.deferredLivePrefix);
			mfc.exitRule();
			mfc.finish();
		}
		finally {
			mfc.end();
		}
	}

	@Test
	public void unbufferedStreamAndFallbackBranchesCoverage() throws Exception {
		// Exercise generic (non-CommonTokenStream) fastCommon == null paths
		UnbufferedTokenStream uts = new UnbufferedTokenStream(new TestFlatCst.MiniLexer("a=1;"));
		TestFlatCst.MiniParser up = new TestFlatCst.MiniParser(uts);
		up.removeErrorListeners();
		FlatCstBuilder ufc = FlatCstBuilder.begin(up);
		try {
			ufc.enterRule(0, 1, TestFlatCst.MiniParser.S_PROG_START, -1);
			assertEquals(T_ID, ufc.la1());
			ufc.match(TestFlatCst.MiniParser.S_STMT_ID, T_ID);
			ufc.match(T_EQ);
			ufc.consume(TestFlatCst.MiniParser.S_EXPR_ATOM);
			ufc.matchSet2(TestFlatCst.MiniParser.S_STMT_SEMI, T_SEMI, T_RPAREN);
			ufc.matchSetEOF(TestFlatCst.MiniParser.S_PROG_EOF, true);
			ufc.exitRule();
			assertTrue(ufc.finish().getNodeCount() >= 6);
		}
		finally {
			ufc.end();
		}

		// pushRecursion invalid args on slow path
		FlatCstBuilder sb = FlatCstBuilder.create(null, new String[] { "r0" });
		sb.enterRule(0, 1);
		try {
			sb.pushRecursion(-1, 0);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		try {
			sb.pushRecursion(0, -1);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		sb.exitRule();
		sb.finish();

		// Unbound adaptivePredict throws IllegalStateException
		try {
			sb.adaptivePredict(0);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}

		// Fast-path exitRule & unrollRecursion with deferredLivePrefix, first-child pushRecursion, sparse unroll,
		// depth-0 appendTerminalFast, matchSetMask miss, matchSetEOF(false), match(EOF) miss, predictSpine growth!
		OptSyncParser op = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a++a;")));
		op.removeErrorListeners();
		FlatCstBuilder ofc = FlatCstBuilder.begin(op);
		try {
			// depth == 0 appendTerminalFast
			ofc.match(OptSyncParser.sOptTok, T_ID);
			assertEquals(T_PLUS, ofc.syncLa(OptSyncParser.sStarTok));

			ofc.enterRule(0, 1, OptSyncParser.sProgStart, -1);
			// Enter recursion as first child of prog, consume '+', pushRecursion fast path (firstChild branch!)
			int rm = ofc.enterRecursionRule(2, OptSyncParser.sWrapStart, OptSyncParser.sProgStart, 0);
			ofc.consume(OptSyncParser.sStarTok);
			int recNode = ofc.pushRecursion(2, 2, OptSyncParser.sWrapStart);
			assertTrue(recNode > 0);
			// Latch deferredSyncState (optDec is nullable on '+') -> unrollRecursion fast path saves deferred frame & propagates firstLeaf!
			assertEquals(T_PLUS, ofc.syncLa(OptSyncParser.sOptDec));
			ofc.unrollRecursion(rm);
			ofc.consume(OptSyncParser.sStarTok);

			// Child rule exiting on fast path with deferredLivePrefix active
			ofc.enterRule(1, 1, OptSyncParser.sOptStart, OptSyncParser.sProgStart);
			ofc.match(OptSyncParser.sOptTok, T_ID);
			assertEquals(T_SEMI, ofc.syncLa(OptSyncParser.sOptDec));
			ofc.exitRule();

			// Empty recursion rule unroll -> sparse span slow path
			int rmEmpty = ofc.enterRecursionRule(2, OptSyncParser.sWrapStart, OptSyncParser.sProgStart, 0);
			// pushRecursion on empty rule triggers sparse fallback
			ofc.pushRecursion(2, 1, OptSyncParser.sWrapStart);
			ofc.unrollRecursion(rmEmpty);

			// matchSetMask miss, matchSetEOF(false), match(Token.EOF) miss
			try { ofc.matchSetMask(OptSyncParser.sSemi, 0, 1L << T_ID); } catch (RecognitionException ignored) {}
			try { ofc.matchSetEOF(OptSyncParser.sSemi, false); } catch (RecognitionException ignored) {}
			try { ofc.match(Token.EOF); } catch (RecognitionException ignored) {}
			ofc.exitRule();
			ofc.finish();
		}
		finally {
			ofc.end();
		}

		// UnbufferedTokenStream syncLaSlow probe == 0 + predictSpine growth (depth 4 -> 40) & depth 0
		OptSyncParser up2 = new OptSyncParser(new UnbufferedTokenStream(new TestFlatCst.MiniLexer(";")));
		up2.removeErrorListeners();
		FlatCstBuilder b2 = FlatCstBuilder.begin(up2);
		try {
			// depth == 0 predictSlow
			assertEquals(2, FlatCstBuilderOps.predictSlow(b2, 0));
			b2.enterRule(0, 1, OptSyncParser.sProgStart, -1);
			// syncLaSlow on non-fastCommon stream hitting probe == 0 (deferred latch) then probe > 0
			assertEquals(T_SEMI, b2.syncLa(OptSyncParser.sOptDec));
			assertEquals(OptSyncParser.sOptDec, b2.deferredSyncState);
			assertEquals(T_SEMI, b2.syncLa(OptSyncParser.sSemi));
			assertEquals(-1, b2.deferredSyncState);
			// Trigger predictSpine growth from 32 -> 64
			FlatCstBuilderOps.predictSlow(b2, 0);
			for (int i = 0; i < 36; i++) {
				b2.enterRule(1, 1, OptSyncParser.sOptStart, OptSyncParser.sProgStart);
			}
			FlatCstBuilderOps.predictSlow(b2, 0);
			for (int i = 0; i < 37; i++) {
				b2.exitRule();
			}
			b2.finish();
		}
		finally {
			b2.end();
		}

		// fastSyncProbe clearing an already-installed DefaultErrorStrategy.nextTokensContext
		OptSyncParser desP = new OptSyncParser(new CommonTokenStream(new TestFlatCst.MiniLexer("a;")));
		FlatCstParserSupport.installDeferredNextTokens(desP, OptSyncParser.sOptDec, ParserRuleContext.EMPTY);
		assertEquals(1, FlatCstParserSupport.fastSyncProbe(desP, OptSyncParser.sOptTok, T_ID));
	}
}
