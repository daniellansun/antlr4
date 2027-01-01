/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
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
 * Deep branch and tail-line coverage tests for {@link FlatCstBuilder},
 * {@link FlatCstBuilderOps}, {@link FlatCstTriviaIndex}, and
 * {@link FlatCstMaterializer}.
 */
public class TestCovTreeFlatDeepBranches {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", null },
		new String[] { null, "A", "B", "WS" }
	);

	private static final class SimpleParser extends Parser {
		private final ATN atn;

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "prog", "expr" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "FlatDeep.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class ZeroLengthTokenLexer extends Lexer {
		private final ATN atn;
		private int emitted;

		ZeroLengthTokenLexer(CharStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override
		public Token nextToken() {
			if (emitted == 0) {
				emitted++;
				CommonToken z = new CommonToken(_tokenFactorySourcePair, T_A, Token.DEFAULT_CHANNEL, 0, -1);
				z.setTokenIndex(0);
				return z;
			}
			CommonToken eof = new CommonToken(_tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL, 0, -1);
			eof.setTokenIndex(1);
			return eof;
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "ZeroLen.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ATN buildStarParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;

		StarLoopEntryState sle = new StarLoopEntryState();
		sle.decision = 0;
		StarBlockStartState sbs = new StarBlockStartState();
		BasicState sA = new BasicState();
		BlockEndState bEnd = new BlockEndState();
		StarLoopbackState slb = new StarLoopbackState();
		LoopEndState lEnd = new LoopEndState();
		BasicState sEof = new BasicState();
		sbs.endState = bEnd;
		bEnd.startState = sbs;
		sle.loopBackState = slb;
		lEnd.loopBackState = slb;

		ATNState[] all = { r0, sle, sbs, sA, bEnd, slb, lEnd, sEof, stop0 };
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
		// Connect lEnd directly to stop0 so nextTokens(sle) = {T_A, EPSILON} (nullable -> probe == 0 latches deferred!).
		lEnd.addTransition(new EpsilonTransition(stop0));
		sEof.addTransition(new AtomTransition(stop0, Token.EOF));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	private static ATN buildSimpleLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		atn.ruleToTokenType = new int[] { T_A };
		atn.ruleToStartState = new RuleStartState[1];
		atn.ruleToStopState = new RuleStopState[1];
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		RuleStopState re = new RuleStopState();
		re.ruleIndex = 0;
		rs.stopState = re;
		atn.addState(rs);
		atn.addState(re);
		rs.addTransition(new AtomTransition(re, 'a'));
		m0.addTransition(new EpsilonTransition(rs));
		atn.ruleToStartState[0] = rs;
		atn.ruleToStopState[0] = re;
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testFlatCstBuilderAndOpsDeferredExitUnboundPredictSlowMaskAndPoolBranches() throws RecognitionException {
		ATN atn = buildStarParserAtn();
		int sleState = 1; // StarLoopEntryState (nullable -> probe == 0 on T_B!)
		int r0State = 0;  // RuleStartState (non-decision -> tryFastSyncNoOp == true on T_B!)

		// 1. Fast exitRule with d < deferredLivePrefix (FlatCstBuilder L281) AND syncOrRecoverSlow tryFastSyncNoOp (Ops L636)!
		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(T_A, "a"),
			new CommonToken(T_B, "b"),
			new CommonToken(T_A, "a"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		SimpleParser parser = new SimpleParser(cts, atn);
		FlatCstBuilder b = FlatCstBuilder.begin(parser);
		b.enterRule(0, 0, r0State, -1); // depth = 1
		b.match(3, T_A);                // lastConsumedTokIdx = 0
		b.enterRule(1, 0, r0State, 1);  // depth = 2
		// syncLa(sleState) on T_B -> probe == 0 latches deferredSyncState = sleState, deferredLivePrefix = 2!
		assertEquals(T_B, b.syncLa(sleState));
		// Now match T_B so frame 1 has OFF_FIRST_LEAF == startTok (1) && OFF_LAST_LEAF == stopTok (1), then exitRule() -> d=1 < deferredLivePrefix(2) -> hits L281!
		b.match(3, T_B);
		b.exitRule();
		b.match(3, T_A);
		b.matchEOF(7);
		b.exitRule();
		FlatCst cst = b.finish();
		b.end();
		assertEquals(6, cst.getNodeCount());

		// Trigger Ops L636 (syncOrRecoverSlow where fastSyncProbe == -1 AND tryFastSyncNoOp == true)!
		CommonTokenStream ctsSync = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_B, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		ctsSync.fill();
		SimpleParser pSync = new SimpleParser(ctsSync, atn);
		org.antlr.v4.runtime.DefaultErrorStrategy des = (org.antlr.v4.runtime.DefaultErrorStrategy) pSync.getErrorHandler();
		pSync.setState(3);
		pSync.setContext(new ParserRuleContext(null, -1));
		des.reportError(pSync, new org.antlr.v4.runtime.InputMismatchException(pSync)); // inErrorRecoveryMode == true!
		FlatCstBuilder bSync = FlatCstBuilder.begin(pSync);
		bSync.enterRule(0, 0, r0State, -1);
		// State 3 expects T_A, LA(1) is T_B -> fastSyncProbe == -1; inErrorRecoveryMode -> tryFastSyncNoOp == true -> Ops L636!
		assertEquals(T_B, bSync.syncLa(3));
		// Also probe == 2 (non-decision state r0State) -> Ops B608 false!
		assertEquals(T_B, bSync.syncLa(r0State));
		// Also double deferred latch (deferredSyncState already >= 0 -> Ops B615 false!):
		assertEquals(T_B, bSync.syncLa(sleState));
		assertEquals(T_B, bSync.syncLa(sleState));
		bSync.exitRule();
		bSync.end();

		// Ops FLUSH_DEFERRED edge branches (B542 latState < 0, B548 p == null, B549 depth == 0) + ResilientErrorStrategy spine (B703):
		FlatCstBuilder bFlush = FlatCstBuilder.create(ctsSync, new String[] { "prog" });
		assertEquals(0, FlatCstBuilderOps.syncOrRecoverSlow(bFlush, FlatCstBuilderOps.FLUSH_DEFERRED, 0, null)); // B542
		bFlush.deferredSyncState = sleState;
		bFlush.deferredSyncDepth = 0;
		assertEquals(0, FlatCstBuilderOps.syncOrRecoverSlow(bFlush, FlatCstBuilderOps.FLUSH_DEFERRED, 0, null)); // B548 (p == null)
		SimpleParser pRes = new SimpleParser(ctsSync, atn);
		pRes.setErrorHandler(new org.antlr.v4.runtime.ResilientErrorStrategy());
		FlatCstBuilder bRes = FlatCstBuilder.begin(pRes);
		bRes.deferredSyncState = sleState;
		bRes.deferredSyncDepth = 0;
		assertEquals(0, FlatCstBuilderOps.syncOrRecoverSlow(bRes, FlatCstBuilderOps.FLUSH_DEFERRED, 0, null)); // B549 (d == 0)
		bRes.enterRule(0, 0, r0State, -1);
		assertNotNull(FlatCstBuilderOps.materializeActiveSpine(bRes)); // B703 (ResilientErrorStrategy)
		bRes.exitRule();
		bRes.end();

		// Builder fast/slow guard branches: unbound enterRecursionRule (B304 + Ops B258),
		// pushRecursion with idx < deferredLivePrefix (B339) & startState < 0 (B338) & isMatchedEOF (B339),
		// unrollRecursion with isMatchedEOF (B388) & d != recMark (B387), la1 with sessionState == null (B423),
		// laAt/match/matchKw/consume/matchSet2/matchSetMask with BufferedTokenStream (cts == null)!
		cts.seek(0);
		FlatCstBuilder bUnbRec = FlatCstBuilder.create(cts, new String[] { "prog", "expr" });
		int unbMark = bUnbRec.enterRecursionRule(0, -1, -1, 0); // B304 false + Ops B258 false!
		assertEquals(T_A, bUnbRec.la1()); // B423 sessionState == null!
		bUnbRec.unrollRecursion(unbMark);
		assertNotNull(bUnbRec.finish());

		CommonTokenStream recCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"),
			new CommonToken(T_B, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		recCts.fill();
		SimpleParser pRec = new SimpleParser(recCts, atn);
		FlatCstBuilder bRec = FlatCstBuilder.begin(pRec);
		bRec.enterRule(0, 0, r0State, -1);
		int rm = bRec.enterRecursionRule(1, r0State, 0, 0);
		bRec.match(3, T_A);
		// Latch deferred sync so deferredLivePrefix == 2 > idx (1) -> pushRecursion hits B339!
		assertEquals(T_B, bRec.syncLa(sleState));
		bRec.pushRecursion(1, 1, r0State);
		// startState < 0 -> B338 slow path!
		bRec.pushRecursion(1, 2, -1);
		// matchEOF sets isMatchedEOF == true -> pushRecursion & unrollRecursion hit B339 & B388!
		bRec.match(3, T_B);
		bRec.matchEOF(7);
		bRec.pushRecursion(1, 3, r0State);
		bRec.unrollRecursion(rm);
		bRec.exitRule();
		bRec.end();

		// 2. Unbound builder: adaptivePredict throws (L527), setAlt invalid alt throws (L255),
		//    materializeActiveSpine(depth==0) -> EMPTY (Ops L699), releaseScratch when poolSlot==null (Ops L124),
		//    pushRecursionSlow with parent >= 0 && prevSib < 0 (Ops L347)!
		FlatCstBuilder unbound = FlatCstBuilder.create(cts, new String[] { "prog", "expr" });
		assertEquals(ParserRuleContext.EMPTY, FlatCstBuilderOps.materializeActiveSpine(unbound));
		FlatCstBuilderOps.releaseScratch(unbound); // poolSlot == null -> Ops L124!
		boolean caughtUnboundPredict = false;
		try {
			unbound.adaptivePredict(0);
		}
		catch (IllegalStateException expected) {
			caughtUnboundPredict = true;
		}
		assertTrue(caughtUnboundPredict);

		boolean caughtBadAlt = false;
		try {
			unbound.setAlt(0); // no active rule frame -> L255!
		}
		catch (IllegalStateException expected) {
			caughtBadAlt = true;
		}
		assertTrue(caughtBadAlt);

		// Standalone pushRecursionSlow on first child of parent rule (parent >= 0 && prevSib < 0 -> Ops L347!):
		unbound.enterRule(0, 0);
		unbound.enterRule(1, 0); // first child -> prevSib == -1!
		int recIdx = unbound.pushRecursion(1, 2); // Ops L347: b.firstChild[parent] = recIdx!
		assertEquals(recIdx, unbound.firstChild[0]);
		// Invalid ruleIndex & altNum in pushRecursionSlow (Ops B313/316):
		boolean caughtBadRule = false;
		try {
			unbound.pushRecursion(-1, 0);
		}
		catch (IllegalArgumentException expected) {
			caughtBadRule = true;
		}
		assertTrue(caughtBadRule);
		boolean caughtBadRecAlt = false;
		try {
			unbound.pushRecursion(1, 99999);
		}
		catch (IllegalArgumentException expected) {
			caughtBadRecAlt = true;
		}
		assertTrue(caughtBadRecAlt);
		unbound.exitRule();
		unbound.exitRule();
		assertNotNull(unbound.finish());

		// 3. matchSetMask slow dispatch (FlatCstBuilder L834-835 + Ops B454 match, out-of-range miss, in-range miss)
		//    using BufferedTokenStream (fastCommon == null)!
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"),
			new CommonToken(T_B, "b"),
			new CommonToken(T_A, "a"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		SimpleParser pBts = new SimpleParser(bts, atn);
		FlatCstBuilder bBts = FlatCstBuilder.begin(pBts);
		bBts.enterRule(0, 0, r0State, -1);
		// matchSetMask hit (shift=0, mask has bit T_A) -> L834-835, Ops B454 true!
		bBts.matchSetMask(3, 0, 1L << T_A);
		// matchSetMask hit on T_B (shift=1, d=1, mask bit 1)
		bBts.matchSetMask(3, 1, 1L << 1);
		// matchSetMask miss with d out of 0..63 (shift=100, d = 1-100 = -99 -> (d & ~0x3f) != 0 -> Ops B454 false!)
		bBts.matchSetMask(3, 100, 1L);
		bBts.exitRule();
		bBts.end();

		// 4. FlatCstBuilderOps.releaseScratch non-uniform & oversized array branches (Ops B130/138/141):
		FlatCstBuilder bPool = FlatCstBuilder.begin(parser);
		bPool.frameStack = new int[65536];
		bPool.deferredFrames = new int[65536];
		bPool.parentIdx = new int[1]; // mismatched length vs kindAndPayload -> B130 false!
		bPool.end();
		assertNull(bPool.poolSlot);
	}

	@Test
	public void testFlatCstTriviaIndexAndMaterializerDeepBranches() {
		// 1. Empty FlatCst (L159: root == NONE || nodeCount == 0) + FlatCstMaterializer empty CST (B55/250)!
		CommonTokenStream emptyCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_WS, " ") {{ setChannel(Lexer.HIDDEN); setStartIndex(0); setStopIndex(0); }},
			new CommonToken(Token.EOF, "<EOF>") {{ setStartIndex(1); setStopIndex(0); }}
		)));
		emptyCts.fill();
		FlatCst emptyCst = FlatCstBuilder.create(emptyCts, new String[] { "r" }).finish();
		FlatCstTriviaIndex emptyIdx = FlatCstTriviaIndex.build(emptyCst, TriviaPolicy.ALL_LEADING);
		assertEquals(0, emptyIdx.getSyntaxTokenCount());
		assertEquals(0, emptyIdx.getRootTailTriviaStart());
		assertEquals(1, emptyIdx.getRootTailTriviaEnd());
		assertNull(FlatCstMaterializer.materialize(emptyCst));
		assertEquals("", FlatCstMaterializer.toStringTree(emptyCst));

		// 2. Double-root standalone FlatCstBuilder -> detached terminal node 1 (tokIdx=2) is NOT in syntaxTokIndices ([1])!
		//    Hits ALL FOUR slot < 0 lines: L281, L327, L350, L376!
		List<Token> dblToks = Arrays.<Token>asList(
			new CommonToken(T_WS, " ") {{ setChannel(Lexer.HIDDEN); setStartIndex(0); setStopIndex(0); }},
			new CommonToken(T_A, "a") {{ setStartIndex(1); setStopIndex(1); }},
			new CommonToken(T_B, "b") {{ setStartIndex(2); setStopIndex(2); }},
			new CommonToken(Token.EOF, "<EOF>") {{ setStartIndex(3); setStopIndex(2); }}
		);
		CommonTokenStream dblCts = new CommonTokenStream(new ListTokenSource(dblToks));
		dblCts.fill();
		FlatCstBuilder dblB = FlatCstBuilder.create(dblCts, new String[] { "r" });
		dblB.enterRule(0, 0); // node 0 (overwritten root)
		int detachedLeaf = dblB.addToken(2); // node 1, tokIdx = 2
		dblB.exitRule();
		dblB.enterRule(0, 0); // node 2 (actual root)
		dblB.addToken(1);     // node 3, tokIdx = 1
		dblB.exitRule();
		FlatCst dblCst = dblB.finish();
		FlatCstTriviaIndex dblIdx = FlatCstTriviaIndex.build(dblCst, TriviaPolicy.ALL_LEADING);
		assertEquals(1, dblIdx.getSyntaxTokenCount());
		assertEquals(2, dblIdx.getLeadingTriviaStart(detachedLeaf));  // L281!
		assertEquals(3, dblIdx.getTrailingTriviaEnd(detachedLeaf));   // L327!
		final int[] seen = new int[1];
		FlatCstTriviaIndex.TriviaVisitor counter = new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int idx, int type, int ch, int s, int e) { seen[0]++; }
		};
		dblIdx.forEachLeadingTrivia(detachedLeaf, counter);  // L350!
		dblIdx.forEachTrailingTrivia(detachedLeaf, counter); // L376!
		assertEquals(0, seen[0]);

		// 3. Lossless zero-length token (start=0, stop=-1 on empty CharStream "") -> hits FlatCstTriviaIndex L478-479!
		CharStream emptyCs = CharStreams.fromString("");
		ZeroLengthTokenLexer zLex = new ZeroLengthTokenLexer(emptyCs, buildSimpleLexerAtn());
		CommonTokenStream zCts = new CommonTokenStream(zLex);
		zCts.fill();
		FlatCstBuilder zB = FlatCstBuilder.create(zCts, new String[] { "r" });
		zB.enterRule(0, 0);
		int zLeaf = zB.addToken(0);
		zB.exitRule();
		FlatCst zCst = zB.finish();
		FlatCstTriviaIndex zIdx = FlatCstTriviaIndex.build(zCst, TriviaPolicy.ALL_LEADING);
		assertTrue(zIdx.isLosslessSource());
		assertEquals("", zIdx.getFullText(zLeaf)); // L478-479!

		// 4. Non-lossless getFullText with interior Token.EOF -> hits FlatCstTriviaIndex L486!
		//    Plus exact 16 syntax tokens (count == out.length -> B200) and null token text (FlatCstMaterializer B210/211/240/295).
		List<Token> eofMidToks = new ArrayList<Token>();
		for (int i = 0; i < 17; i++) {
			eofMidToks.add(new CommonToken(T_A, "a" + i));
		}
		eofMidToks.add(new CommonToken(Token.EOF, "<EOF>"));   // trailing EOF at index 17 (rawLimit = 17)
		CommonTokenStream eofMidCts = new CommonTokenStream(new ListTokenSource(eofMidToks));
		eofMidCts.fill();
		// Mutate token 8 to interior Token.EOF after fill() so rawLimit stays 17 while slot 8 is EOF!
		eofMidCts.getTokens().set(8, new CommonToken(Token.EOF, "<EOF>"));
		FlatCstBuilder eofMidB = FlatCstBuilder.create(eofMidCts, new String[] { "r" });
		eofMidB.enterRule(0, 0);
		for (int i = 0; i < 17; i++) {
			if (i != 8) {
				eofMidB.addToken(i); // 16 non-EOF leaves in 0..16 -> count == out.length (16) -> B200!
			}
		}
		eofMidB.exitRule();
		FlatCst eofMidCst = eofMidB.finish();
		FlatCstTriviaIndex eofMidIdx = FlatCstTriviaIndex.build(eofMidCst, TriviaPolicy.ALL_LEADING);
		assertFalse(eofMidIdx.isLosslessSource());
		String fullText = eofMidIdx.getFullText(eofMidCst.getRootIndex()); // skips interior EOF at i=8 -> L486!
		assertTrue(fullText.contains("a0"));
		assertTrue(fullText.contains("a16"));
		assertFalse(fullText.contains("<EOF>"));

		// FlatCstMaterializer: empty rule node (B128/229), OOB ruleIndex (B295), null token text (B210/211/240).
		FlatCstBuilder matB = FlatCstBuilder.create(null, new String[] { "r0" });
		matB.enterRule(5, 0); // ruleIndex=5 out of bounds for ruleNames.length=1 -> B295!
		matB.enterRule(0, 0); // empty child rule -> B128/229!
		matB.exitRule();
		CommonToken nullTextTok = new CommonToken(T_A, (String) null) {
			@Override public String getText() { return null; }
		};
		matB.addMissingToken(nullTextTok);
		matB.exitRule();
		FlatCst matCst = matB.finish();
		ParserRuleContext matRoot = FlatCstMaterializer.materialize(matCst);
		assertNotNull(matRoot);
		assertNull(matRoot.start);
		String treeStr = FlatCstMaterializer.toStringTree(matCst);
		assertTrue(treeStr.contains("rule#5"));
		assertTrue(treeStr.contains("null"));

		// 5. FlatCstTriviaIndex remaining branches (B119 non-EOF final token, B352/353 slot > 0 leading trivia,
		//    B417/435/459 empty non-root child, B489 null token text, B512 forEachTrivia OOB, B528/530 error child & nested empty child)!
		List<Token> noEofToks = Arrays.<Token>asList(
			new CommonToken(T_A, "a") {{ setStartIndex(0); setStopIndex(0); }},
			new CommonToken(T_WS, " ") {{ setChannel(Lexer.HIDDEN); setStartIndex(1); setStopIndex(1); }},
			new CommonToken(T_B, "b") {{ setStartIndex(2); setStopIndex(2); }},
			new CommonToken(T_A, (String) null) {
				@Override public String getText() { return null; }
			}
		);
		CommonTokenStream noEofCts = new CommonTokenStream(new ListTokenSource(noEofToks));
		noEofCts.fill();
		// Pop trailing auto-EOF? ListTokenSource appends EOF, so test non-EOF tail via a custom TokenStream with size 4!
		TokenStream customNoEof = new TokenStream() {
			@Override public Token LT(int k) { return k < 0 ? null : noEofToks.get(0); }
			@Override public Token get(int index) { return noEofToks.get(index); }
			@Override public org.antlr.v4.runtime.TokenSource getTokenSource() { return null; }
			@Override public String getText(org.antlr.v4.runtime.misc.Interval interval) { return ""; }
			@Override public String getText() { return ""; }
			@Override public String getText(org.antlr.v4.runtime.RuleContext ctx) { return ""; }
			@Override public String getText(Object start, Object stop) { return ""; }
			@Override public void consume() { }
			@Override public int LA(int i) { return T_A; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return 0; }
			@Override public void seek(int index) { }
			@Override public int size() { return noEofToks.size(); }
			@Override public String getSourceName() { return "no-eof"; }
		};
		FlatCstBuilder neB = FlatCstBuilder.create(customNoEof, new String[] { "r", "sub" });
		neB.enterRule(0, 0);
		int emptyChild = neB.enterRule(1, 0); // empty non-root child (B417/435/459/528)!
		neB.exitRule();
		int leaf0 = neB.addToken(0);
		int errRule = neB.enterRule(1, 0);
		int leaf2 = neB.addErrorToken(2);     // KIND_ERROR leaf (B530)!
		neB.addToken(3);                      // null-text token (B489)!
		neB.exitRule();
		neB.exitRule();
		FlatCst neCst = neB.finish();
		FlatCstTriviaIndex neIdx = FlatCstTriviaIndex.build(neCst, TriviaPolicy.ALL_LEADING);
		assertEquals(FlatCst.NONE, neIdx.getFullStartTokenIndex(emptyChild));
		assertEquals(FlatCst.NONE, neIdx.getFullStopTokenIndex(emptyChild));
		assertEquals("", neIdx.getFullText(emptyChild));
		assertEquals("a b", neIdx.getFullText(neCst.getRootIndex())); // skips null text at index 3 (B489)!
		final int[] trivSeen = new int[1];
		FlatCstTriviaIndex.TriviaVisitor v2 = new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int idx, int type, int ch, int s, int e) { trivSeen[0]++; }
		};
		neIdx.forEachLeadingTrivia(leaf2, v2);   // slot > 0 with leading WS at index 1 (B352/353 true!)
		assertEquals(1, trivSeen[0]);
		neIdx.forEachLeadingTrivia(leaf0, v2);   // slot 0 with 0 leading trivia
		neIdx.forEachTrivia(10, 20, v2);         // lo >= rawLimit (B512 false!)
		assertEquals(1, trivSeen[0]);
		assertEquals(1, neIdx.getLeadingTriviaStart(errRule));

		// 6. FlatNodeView (all 8 branches -> 100% B!), FlatCst, and FlatCstHybridSupport boundary branches!
		FlatNodeView view = new FlatNodeView(); // unbound (cst == null -> B202/214/225)
		assertNull(view.getToken());
		assertEquals(Token.INVALID_TYPE, view.getTokenType());
		assertNull(view.getText());
		neCst.readView(neCst.getRootIndex(), view);
		assertTrue(view.isRule());
		assertFalse(view.isTerminal());
		assertFalse(view.isError());
		assertEquals(0, view.getRuleIndex());
		assertEquals(0, view.getAltNumber());
		assertNull(view.getToken());
		assertEquals(Token.INVALID_TYPE, view.getTokenType());
		assertEquals("abnull", view.getText());
		neCst.readView(leaf0, view);
		assertFalse(view.isRule());
		assertTrue(view.isTerminal());
		assertFalse(view.isError());
		assertEquals(FlatCst.NONE, view.getRuleIndex());
		assertEquals(org.antlr.v4.runtime.atn.ATN.INVALID_ALT_NUMBER, view.getAltNumber());
		assertNotNull(view.getToken());
		assertEquals(T_A, view.getTokenType());
		assertEquals("a", view.getText());
		neCst.readView(leaf2, view); // KIND_ERROR -> isError() true!
		assertTrue(view.isError());
		// Also FlatCst non-rule queries & FlatCstHybridSupport OOB node queries:
		assertEquals(FlatCst.NONE, neCst.getRuleIndex(leaf0));
		assertEquals(org.antlr.v4.runtime.atn.ATN.INVALID_ALT_NUMBER, neCst.getAltNumber(leaf0));
		assertEquals(Token.INVALID_TYPE, neCst.getTokenType(neCst.getRootIndex()));
		assertEquals("abnull", neCst.getText(neCst.getRootIndex()));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(neB, -1));
		assertEquals(-1, FlatCstHybridSupport.nodeTokenIndex(neB, 999));
		assertNull(FlatCstHybridSupport.nodeTokenText(neB, -1));
		assertNull(FlatCstHybridSupport.nodeTokenText(neB, 999));
	}
}
