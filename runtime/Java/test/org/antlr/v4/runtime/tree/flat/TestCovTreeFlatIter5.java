/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.UnbufferedTokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.dfa.DFA;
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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link FlatCstBuilder},
 * {@link FlatCstBuilderOps}, {@link FlatCstTriviaIndex},
 * {@link FlatCstMaterializer}, {@link FlatCstHybridSupport},
 * {@link FlatCst}, and {@link FlatNodeView}.
 */
public class TestCovTreeFlatIter5 {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "' '" },
		new String[] { null, "A", "B", "WS" }
	);

	private static ATN buildParserAtn(ATNType type) {
		ATN atn = new ATN(type, 10);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		BasicBlockStartState opt = new BasicBlockStartState(); opt.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		opt.endState = end; end.startState = opt;
		atn.addState(start); atn.addState(opt); atn.addState(body); atn.addState(end); atn.addState(stop);
		atn.defineDecisionState(opt);
		start.addTransition(new EpsilonTransition(opt));
		opt.addTransition(new EpsilonTransition(body));
		opt.addTransition(new EpsilonTransition(end));
		body.addTransition(new AtomTransition(end, T_A));
		end.addTransition(new AtomTransition(stop, T_B));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	private static Parser newParser(TokenStream ts, final ATN atn) {
		Parser p = new Parser(ts) {
			@Override public ATN getATN() { return atn; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "T.g4"; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p.removeErrorListeners();
		return p;
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			CommonToken ct = new CommonToken(types[i], types[i] == T_A ? "a" : (types[i] == T_B ? "b" : " "));
			ct.setTokenIndex(i);
			ct.setStartIndex(i);
			ct.setStopIndex(i);
			if (types[i] == T_WS) {
				ct.setChannel(Token.HIDDEN_CHANNEL);
			}
			toks.add(ct);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		toks.add(eof);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	@Test
	public void testFlatCstBuilderOpsSyncLaL636PoolMismatchesAndGrowth() throws RecognitionException {
		// 1. Hit FlatCstBuilderOps L636 (return la;)!
		//    ATNType.LEXER -> summary == null -> fastSyncProbe returns -1,
		//    while DefaultErrorStrategy.tryFastSync(p, state) uses atn.nextTokens(s) and returns true!
		ATN noSumAtn = buildParserAtn(ATNType.LEXER);
		Parser pNoSum = newParser(streamOf(T_A, T_B), noSumAtn);
		pNoSum.setErrorHandler(new DefaultErrorStrategy());
		FlatCstBuilder bNoSum = FlatCstBuilder.begin(pNoSum);
		try {
			bNoSum.enterRule(0, 1, noSumAtn.states.get(0).stateNumber, -1);
			// At state 0 (start -> opt -> body -> T_A), nextTokens contains T_A -> tryFastSyncNoOp == true -> hits L636!
			assertEquals(T_A, bNoSum.syncLa(noSumAtn.states.get(0).stateNumber));
			bNoSum.exitRule();
		}
		finally {
			bNoSum.end();
		}

		// 2. Hit FlatCstBuilderOps L608 (probe == 2 in errorRecoveryMode) & L615 (second probe == 0 when deferredSyncState >= 0)
		//    & L703 (ResilientErrorStrategy attachOpeners with tokens != null)
		ATN parAtn = buildParserAtn(ATNType.PARSER);
		Parser pPar = newParser(streamOf(T_A, T_B), parAtn);
		final ResilientErrorStrategy res = new ResilientErrorStrategy() {
			void enterErr(Parser r) { beginErrorCondition(r); }
			void leaveErr(Parser r) { endErrorCondition(r); }
		};
		pPar.setErrorHandler(res);
		FlatCstBuilder bPar = FlatCstBuilder.begin(pPar);
		try {
			bPar.enterRule(0, 1, parAtn.states.get(0).stateNumber, -1);
			int optState = parAtn.states.get(1).stateNumber;
			// probe == 0 twice -> 1st latches deferredSyncState, 2nd sees deferredSyncState >= 0 (L615)!
			assertEquals(T_A, FlatCstBuilderOps.syncOrRecoverSlow(bPar, FlatCstBuilderOps.SYNC_LA, optState, null));
			assertEquals(T_A, FlatCstBuilderOps.syncOrRecoverSlow(bPar, FlatCstBuilderOps.SYNC_LA, optState, null));
			// In errorRecoveryMode -> fastSyncProbe returns 2 (probe > 0 && probe != 1 -> L608 false arm)!
			pPar.getErrorHandler().reportError(pPar, new org.antlr.v4.runtime.InputMismatchException(pPar));
			assertEquals(T_A, FlatCstBuilderOps.syncOrRecoverSlow(bPar, FlatCstBuilderOps.SYNC_LA, optState, null));
			pPar.getErrorHandler().reportMatch(pPar);
			bPar.exitRule();
		}
		finally {
			bPar.end();
		}

		// 3. Hit FlatCstBuilderOps L102, L123, L130 (EVERY array mismatch in POOLED releaseScratch!) & L138 (oversized frameStack)
		//    & L313 (ruleIndex < 0 & > MAX_RULE_INDEX) & L809 (growNodes past GROWTH_1_5X_NODE_THRESHOLD = 65536)!
		for (int badField = 0; badField < 8; badField++) {
			Parser pPool = newParser(streamOf(T_A, T_B), parAtn);
			FlatCstBuilder bm = FlatCstBuilder.begin(pPool); // pooled (poolSlot != null && poolBundle != null)!
			try {
				if (badField == 0) bm.kindAndPayload = null;
				else if (badField == 1) bm.parentIdx = null;
				else if (badField == 2) bm.firstChild = null;
				else if (badField == 3) bm.nextSibling = null;
				else if (badField == 4) bm.nextSibling = new int[4]; // mismatched length
				else if (badField == 5) bm.kindAndPayload = new int[40000]; // > MAX_POOLED_NODE_CAP
				else if (badField == 6) bm.frameStack = new int[10000]; // > MAX_POOLED_STACK_INTS (L138)!
				else bm.deferredFrames = new int[1000]; // > MAX_POOLED_DEFERRED_INTS
			}
			finally {
				bm.end();
			}
		}
		FlatCstBuilder bOob = FlatCstBuilder.create(null, new String[] { "r0" });
		try {
			try {
				bOob.enterRule(-1, 0, -1, -1);
				fail("expected negative ruleIndex");
			}
			catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().length() > 0);
			}
			bOob.enterRule(FlatCst.MAX_RULE_INDEX + 1, 0, -1, -1);
			fail("expected invalid ruleIndex");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().length() > 0);
		}
		finally {
			bOob.end();
		}

		// Also FlatCstBuilder with p == null (create) hitting p != null false arms across la1/syncLa/consume/match/matchKw/matchSet2/matchSetMask!
		FlatCstBuilder bUnbound = FlatCstBuilder.create(streamOf(T_A, T_B), new String[] { "r0" });
		try {
			assertEquals(T_A, bUnbound.la1());
			try { bUnbound.syncLa(0); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
			try { bUnbound.consume(0); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
			try { bUnbound.match(0, T_A); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
			try { bUnbound.matchKw(0, T_A, "a"); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
			try { bUnbound.matchSet2(0, T_A, T_B); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
			try { bUnbound.matchSetMask(0, T_A, 1L); fail(); } catch (IllegalStateException expected) { assertNotNull(expected); }
		}
		finally {
			bUnbound.end();
		}

		// Grow past 65,536 nodes -> hits L809 1.5x growth branch & L102 (> MAX_POOLED_NODE_CAP)!
		FlatCstBuilder big = FlatCstBuilder.create(null, new String[] { "r0" });
		try {
			big.enterRule(0, 1, -1, -1);
			for (int i = 0; i < 65540; i++) {
				big.addToken(0);
			}
			big.exitRule();
			assertTrue(big.kindAndPayload.length > 65536);
		}
		finally {
			big.end();
		}
	}

	@Test
	public void testFlatCstBuilderSlowPathGuardsAndHybridViewMaterializerBranches() throws RecognitionException {
		ATN parAtn = buildParserAtn(ATNType.PARSER);

		// 1. FlatCstBuilder slow-path guards: UnbufferedTokenStream (cts == null), BailErrorStrategy (!canDeferSyncLa),
		//    startState < 0, recursion pushNewRecursionContext where prev is NOT parent's lastChild, unrollRecursion recMark != d!
		UnbufferedTokenStream uts = new UnbufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(T_A, "a"), new CommonToken(T_B, "b"),
			new CommonToken(T_A, "a"), new CommonToken(T_B, "b"), new CommonToken(Token.EOF, "<EOF>")
		)));
		Parser p = newParser(uts, parAtn);
		p.setErrorHandler(new BailErrorStrategy());
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			b.enterRule(0, 1, -1, -1); // startState < 0 & cts == null (L210)
			assertEquals(T_A, b.la1()); // cts == null (L463)
			assertEquals(T_A, b.syncLa(parAtn.states.get(1).stateNumber)); // cts == null (L498)
			b.consume(parAtn.states.get(3).stateNumber); // cts == null (L592)
			b.match(parAtn.states.get(3).stateNumber, T_A); // cts == null (L614)
			b.matchKw(parAtn.states.get(4).stateNumber, T_B, "b"); // cts == null (L638)
			b.matchSet2(parAtn.states.get(3).stateNumber, T_A, T_B); // cts == null (L803)
			b.matchSetMask(parAtn.states.get(4).stateNumber, T_A, 3L); // cts == null (L826)
			int mark = b.enterRecursionRule(0, -1, -1, 0);
			b.pushRecursion(0, 1, -1);
			b.unrollRecursion(mark);
			b.exitRule();
			FlatCst cst = b.finish();
			assertNotNull(cst);
		}
		finally {
			b.end();
		}

		// 2. FlatCstBuilder with cts != null + deferredSyncState >= 0 + unrollRecursion recMark != d + FlatCstHybridSupport
		CommonTokenStream cts = streamOf(T_A, T_B);
		Parser p2 = newParser(cts, parAtn);
		p2.setErrorHandler(new DefaultErrorStrategy());
		FlatCstBuilder b2 = FlatCstBuilder.begin(p2);
		try {
			b2.enterRule(0, 1, parAtn.states.get(0).stateNumber, -1);
			// Arm deferred sync via opt state (probe == 0)
			assertEquals(T_A, b2.syncLa(parAtn.states.get(1).stateNumber));
			// Second syncLa sees deferredSyncState >= 0 -> L498 false arm!
			assertEquals(T_A, b2.syncLa(parAtn.states.get(1).stateNumber));
			// Enter recursion and push child so recMark != d on unroll (L387)
			int mark = b2.enterRecursionRule(0, parAtn.states.get(0).stateNumber, -1, 0);
			b2.enterRule(1, 1, -1, -1);
			b2.addMissingToken(new CommonToken(T_A, null)); // null text synthetic!
			// Test FlatCstHybridSupport synthetic bounds & TerminalNode & ATN checks (L63, L64, L118, L184, L207)
			int synNode = b2.nodeCount - 1;
			assertEquals(T_A, FlatCstHybridSupport.nodeTokenType(b2, synNode));
			assertNull(FlatCstHybridSupport.nodeTokenText(b2, synNode));
			// Out-of-bounds synthetic payload (payload >= syntheticCount -> L63, L64, L118 false arms!)
			b2.kindAndPayload[synNode] = (FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | 99;
			assertEquals(Token.INVALID_TYPE, FlatCstHybridSupport.nodeTokenType(b2, synNode));
			assertNull(FlatCstHybridSupport.nodeTokenText(b2, synNode));
			// Restore valid payload so build/materializer works cleanly
			b2.kindAndPayload[synNode] = (FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | 0;
			ParserRuleContext subCtx = new ParserRuleContext();
			subCtx.addChild(new TerminalNodeImpl(new CommonToken(T_A, "a")));
			FlatCstHybridSupport.spliceSubtree(b2, subCtx);
			try {
				b2.unrollRecursion(mark); // depth != mark -> L387 slow path rejects mismatched mark!
				fail("expected mismatched mark ISE");
			}
			catch (IllegalStateException expected) {
				assertTrue(expected.getMessage().contains("Mismatched unrollRecursion"));
			}
			b2.exitRule(); // close child rule 1
			b2.unrollRecursion(mark);
			b2.exitRule();
			FlatCst cst2 = b2.finish();

			// 3. FlatNodeView (L202, L214, L225 -> 100% L / 100% B!), FlatCst (L231, L248, L249, L266), FlatCstMaterializer (L55, L123, L124, L210, L211, L240, L250, L295)
			FlatNodeView emptyView = new FlatNodeView();
			assertNull(emptyView.getToken());
			assertEquals(Token.INVALID_TYPE, emptyView.getTokenType());
			assertNull(emptyView.getText());
			// cst != null && nodeIndex == FlatCst.NONE -> hits second short-circuit arm of L202, L214, L225!
			emptyView.populate(cst2, FlatCst.NONE, 0, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE);
			assertNull(emptyView.getToken());
			assertEquals(Token.INVALID_TYPE, emptyView.getTokenType());
			assertNull(emptyView.getText());
			cst2.readView(0, emptyView);
			assertEquals(0, emptyView.getNodeIndex());
			assertNull(emptyView.getToken()); // rule node -> null token
			assertEquals(Token.INVALID_TYPE, emptyView.getTokenType());

			// Materializer with null tokens & null ruleNames & out-of-range ruleIdx & empty rule node (L55, L123, L124, L210, L211, L240, L250, L295)
			FlatCst nullMetaCst = new FlatCst(
				new int[] {
					(FlatCst.KIND_RULE << FlatCst.KIND_SHIFT) | (5 << FlatCst.RULE_INDEX_SHIFT),
					(FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | 0
				},
				new int[] { FlatCst.NONE, 0 },
				new int[] { 1, FlatCst.NONE },
				new int[] { FlatCst.NONE, FlatCst.NONE },
				0, null, null, null, null, null, null
			);
			assertNotNull(FlatCstMaterializer.materialize(nullMetaCst));
			assertTrue(FlatCstMaterializer.toStringTree(nullMetaCst).contains("rule#5"));
			// ruleNames non-null with ruleIdx >= names.length (L295!) & empty rule node with tokens != null (L123/L124!)
			FlatCst oobRuleCst = new FlatCst(
				new int[] { (FlatCst.KIND_RULE << FlatCst.KIND_SHIFT) | (5 << FlatCst.RULE_INDEX_SHIFT) },
				new int[] { FlatCst.NONE },
				new int[] { FlatCst.NONE },
				new int[] { FlatCst.NONE },
				0, cts, new String[] { "r0" }, null, null, null, null
			);
			assertNotNull(FlatCstMaterializer.materialize(oobRuleCst));
			assertEquals("rule#5", FlatCstMaterializer.toStringTree(oobRuleCst));
			// FlatCst with root==0 but empty arrays (L55, L250 second arm!)
			FlatCst zeroLenCst = new FlatCst(
				new int[0], new int[0], new int[0], new int[0],
				0, cts, new String[] { "r0" }, null, null, null, null
			);
			assertNull(FlatCstMaterializer.materialize(zeroLenCst));
			assertEquals("", FlatCstMaterializer.toStringTree(zeroLenCst));
			// Empty rule node in FlatCstTriviaIndex (startTok == NONE -> L459!) + empty token stream (rawCount == 0 -> L119!)
			FlatCstTriviaIndex emptyRuleIdx = FlatCstTriviaIndex.build(oobRuleCst, TriviaPolicy.TRAILING_TO_NEWLINE);
			assertEquals("ab", emptyRuleIdx.getFullText(0));
			CommonTokenStream zeroRaw = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
			zeroRaw.fill();
			FlatCst zeroRawCst = new FlatCst(
				new int[] { (FlatCst.KIND_RULE << FlatCst.KIND_SHIFT) },
				new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE },
				0, zeroRaw, new String[] { "r0" }, null, null, null, null
			);
			assertEquals("", FlatCstTriviaIndex.build(zeroRawCst, TriviaPolicy.TRAILING_TO_NEWLINE).getFullText(0));

			// Synthetic token with null text -> Materializer L210/211/240 & FlatCst L266
			String treeText = FlatCstMaterializer.toStringTree(cst2);
			assertTrue(treeText.contains("null"));
			ParserRuleContext mat = FlatCstMaterializer.materialize(cst2);
			assertNotNull(mat);

			// Empty FlatCst (root == NONE) -> Materializer L55, L250 & TriviaIndex L158
			FlatCst emptyCst = FlatCstBuilder.create(cts, new String[] { "r0" }).finish();
			assertNull(FlatCstMaterializer.materialize(emptyCst));
			assertEquals("", FlatCstMaterializer.toStringTree(emptyCst));
			FlatCstTriviaIndex emptyIdx = FlatCstTriviaIndex.build(emptyCst, TriviaPolicy.TRAILING_TO_NEWLINE);
			assertNotNull(emptyIdx);
			assertEquals(FlatCst.NONE, emptyCst.getRootIndex());

			// Synthetic out-of-bounds payload & null synthetic token & null tokens in FlatCst (L231, L248, L249, L251)
			FlatCst badSynCst = new FlatCst(
				new int[] {
					(FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | 5,
					(FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | 0,
					(FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | 0
				},
				new int[] { FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
				new int[] { FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
				new int[] { FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
				0, null, new String[] { "r0" },
				new Token[] { null }, null, null, null
			);
			assertNull(badSynCst.getToken(0));
			assertEquals(Token.INVALID_TYPE, badSynCst.getTokenType(0));
			assertNull(badSynCst.getText(0));
			assertEquals(Token.INVALID_TYPE, badSynCst.getTokenType(1)); // syntheticTokens[0] == null -> L249!
			assertEquals(Token.INVALID_TYPE, badSynCst.getTokenType(2)); // tokens == null -> L251!
			assertEquals("<null>", FlatCstMaterializer.toStringTree(badSynCst));
		}
		finally {
			b2.end();
		}

		// 4. FlatCstTriviaIndex remaining branches (L119, L353, L417, L435, L459, L472, L475, L478, L489, L561, L563)
		CommonToken nullTextTok = new CommonToken(T_A, null);
		nullTextTok.setTokenIndex(0); nullTextTok.setStartIndex(-1); nullTextTok.setStopIndex(-1);
		CommonToken wsTok = new CommonToken(T_WS, " ");
		wsTok.setChannel(Token.HIDDEN_CHANNEL);
		wsTok.setTokenIndex(1); wsTok.setStartIndex(0); wsTok.setStopIndex(0);
		CommonTokenStream noEofCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(nullTextTok, wsTok)));
		noEofCts.fill();
		// Non-lossless stream (no CharStream source -> cs == null L472) with root tail trivia & null token text (L489)!
		FlatCstBuilder tb = FlatCstBuilder.create(noEofCts, new String[] { "r0" });
		tb.enterRule(0, 1, -1, -1);
		tb.addToken(0);
		tb.exitRule();
		FlatCst nonLossCst = tb.finish();
		tb.end();
		FlatCstTriviaIndex tidx = FlatCstTriviaIndex.build(nonLossCst, TriviaPolicy.TRAILING_TO_NEWLINE);
		assertEquals(" ", tidx.getFullText(0)); // root includes trailing wsTok; nullTextTok skipped (L489)!
		assertEquals(1, tidx.getTrailingTriviaEnd(0) - tidx.getTrailingTriviaStart(0)); // root tail range (L417, L435)!
		assertEquals(1, tidx.getTrailingTriviaEnd(1) - tidx.getTrailingTriviaStart(1)); // non-root node (L417/L435 false arm!)
	}

	@Test
	public void testFlatCstBuilderStandaloneGuardsThrowAndRecursionBranches() throws RecognitionException {
		ATN parAtn = buildParserAtn(ATNType.PARSER);
		BasicState predState = new BasicState();
		predState.ruleIndex = 0;
		parAtn.addState(predState);
		predState.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(parAtn.ruleToStopState[0], 0, 0, false));

		// 1. Standalone builder: setAlt errors, adaptivePredict/syncLa/laAt/match/consume with parser==null
		CommonTokenStream cts = streamOf(T_A, T_B, T_A);
		FlatCstBuilder standalone = FlatCstBuilder.create(cts, new String[] { "r0", "r1" });
		try {
			try { standalone.setAlt(1); fail("expected no active frame"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			standalone.enterRule(0, 1, -1, -1);
			try { standalone.setAlt(-1); fail("expected negative altNum"); } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.setAlt(0x4000); fail("expected huge altNum"); } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.adaptivePredict(0); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.syncLa(0); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.laAt(0); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.match(T_A); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.match(0, T_A); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			try { standalone.consume(0); fail("expected requireParser"); } catch (IllegalStateException expected) { assertTrue(expected.getMessage() != null); }
			standalone.exitRule();
			assertNotNull(standalone.finish());
		}
		finally {
			standalone.end();
		}

		// 2. Bound builder: throwNoViableAlt, throwFailedPredicate, enterRule slow/stack growth
		Parser p = newParser(cts, parAtn);
		p.setErrorHandler(new DefaultErrorStrategy());
		FlatCstBuilder b = FlatCstBuilder.begin(p);
		try {
			b.enterRule(0, 1, parAtn.states.get(0).stateNumber, -1);
			try { b.throwNoViableAlt(parAtn.states.get(1).stateNumber); fail("expected NoViableAltException"); } catch (RecognitionException expected) { assertSame(p, expected.getRecognizer()); }
			try { b.throwFailedPredicate(predState.stateNumber, "p()"); fail("expected FailedPredicateException"); } catch (RecognitionException expected) { assertTrue(expected.getMessage().contains("p()")); }
			try { b.throwFailedPredicate(predState.stateNumber, "p()", "msg"); fail("expected FailedPredicateException"); } catch (RecognitionException expected) { assertTrue(expected.getMessage().contains("msg")); }

			b.nodeCount = b.kindAndPayload.length;
			b.enterRule(1, 0, parAtn.states.get(0).stateNumber, 0);
			b.exitRule();
			for (int d = 0; d < 34; d++) {
				b.enterRule(1, 0, parAtn.states.get(0).stateNumber, 0);
			}
			for (int d = 0; d < 34; d++) {
				b.exitRule();
			}
			b.exitRule();
			assertTrue(b.frameStack.length > (32 << FlatCstBuilder.FRAME_SHIFT));
		}
		finally {
			b.end();
		}

		// 3. Recursion push/unroll, laAt/consume slow paths, sessionState==null, and matchEOF guards
		CommonTokenStream cts2 = streamOf(T_A, T_B, T_A, T_B, T_A);
		Parser p2 = newParser(cts2, parAtn);
		p2.setErrorHandler(new DefaultErrorStrategy());
		FlatCstBuilder b2 = FlatCstBuilder.begin(p2);
		try {
			b2.enterRule(0, 0, parAtn.states.get(0).stateNumber, -1);
			b2.enterRule(1, 0, parAtn.states.get(0).stateNumber, 0);
			b2.exitRule();
			int m0 = b2.enterRecursionRule(1, parAtn.states.get(0).stateNumber, 0, 0);
			b2.pushRecursion(1, 1, parAtn.states.get(0).stateNumber);
			b2.unrollRecursion(m0);

			b2.match(parAtn.states.get(3).stateNumber, T_A);
			int m1 = b2.enterRecursionRule(1, parAtn.states.get(0).stateNumber, 0, 0);
			b2.pushRecursion(1, 1, parAtn.states.get(0).stateNumber);
			b2.match(parAtn.states.get(4).stateNumber, T_B);
			b2.lastConsumedTokIdx = 0;
			b2.pushRecursion(1, 2, parAtn.states.get(0).stateNumber);
			b2.lastConsumedTokIdx = 1;
			int pLastOff = ((b2.depth - 2) << FlatCstBuilder.FRAME_SHIFT) + FlatCstBuilder.OFF_LAST_CHILD;
			int savedPLast = b2.frameStack[pLastOff];
			b2.frameStack[pLastOff] = FlatCst.NONE;
			b2.pushRecursion(1, 3, parAtn.states.get(0).stateNumber);
			b2.deferredLivePrefix = b2.depth;
			b2.pushRecursion(1, 4, parAtn.states.get(0).stateNumber);
			b2.frameStack[pLastOff] = savedPLast;
			b2.deferredLivePrefix = 0;
			try { b2.pushRecursion(FlatCst.MAX_RULE_INDEX + 1, 0, 0); fail("expected IllegalArgumentException"); } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("ruleIndex")); }
			b2.lastConsumedTokIdx = 0;
			b2.unrollRecursion(m1);
			b2.lastConsumedTokIdx = 1;

			int mFast = b2.enterRecursionRule(1, parAtn.states.get(0).stateNumber, 0, 0);
			b2.consume(parAtn.states.get(3).stateNumber);
			int pFastOff = ((b2.depth - 2) << FlatCstBuilder.FRAME_SHIFT) + FlatCstBuilder.OFF_LAST_CHILD;
			int savedPFast = b2.frameStack[pFastOff];
			b2.frameStack[pFastOff] = FlatCst.NONE;
			b2.pushRecursion(1, 3, parAtn.states.get(0).stateNumber);
			int savedN = b2.nodeCount;
			b2.nodeCount = b2.kindAndPayload.length;
			b2.pushRecursion(1, 4, parAtn.states.get(0).stateNumber);
			b2.nodeCount = savedN;
			b2.frameStack[pFastOff] = savedPFast;
			b2.unrollRecursion(mFast);

			p2.setErrorHandler(new DefaultErrorStrategy() {
				@Override public void sync(Parser recognizer) {}
			});
			assertEquals(T_B, b2.laAt(parAtn.states.get(1).stateNumber));
			b2.consume(parAtn.states.get(3).stateNumber);

			org.antlr.v4.runtime.FlatCstParserSupport.SessionState savedSt = b2.sessionState;
			b2.sessionState = null;
			p2.setErrorHandler(new DefaultErrorStrategy());
			assertEquals(T_A, b2.syncLa(parAtn.states.get(1).stateNumber));
			assertEquals(T_A, b2.laAt(parAtn.states.get(1).stateNumber));
			b2.match(T_A);
			b2.sessionState = savedSt;

			int mEof = b2.enterRecursionRule(1, parAtn.states.get(0).stateNumber, 0, 0);
			b2.matchEOF(parAtn.states.get(5).stateNumber);
			b2.pushRecursion(1, 0, parAtn.states.get(0).stateNumber);
			b2.unrollRecursion(mEof);
			b2.exitRule();
			assertNotNull(b2.finish());
		}
		finally {
			b2.end();
		}
	}

	@Test
	public void testFlatCstBuilderOpsReleaseScratchMaterializerAndHybridBranches() throws RecognitionException {
		ATN parAtn = buildParserAtn(ATNType.PARSER);
		CommonTokenStream cts = streamOf(T_A, T_B, T_A);

		// 1. FlatCstBuilderOps cold guards: releaseScratch, syncOrRecoverSlow, matchKwSlow, materializeActiveSpine, neg-idx stream
		FlatCstBuilder bRel = FlatCstBuilder.create(cts, new String[] { "r0" });
		Object[] slot1 = new Object[1];
		bRel.poolSlot = slot1;
		bRel.poolBundle = null;
		FlatCstBuilderOps.releaseScratch(bRel);
		assertNull(bRel.poolSlot);
		assertNull(bRel.poolBundle);
		assertNull(slot1[0]);

		Object[] slot2 = new Object[1];
		Object[] bundle2 = new Object[7];
		Object refMarker = new Object();
		bundle2[6] = refMarker;
		bRel.poolSlot = slot2;
		bRel.poolBundle = bundle2;
		bRel.kindAndPayload = null;
		bRel.frameStack = null;
		FlatCstBuilderOps.releaseScratch(bRel);
		assertNull(bRel.poolSlot);
		assertNull(bRel.poolBundle);
		assertNull(bundle2[0]);
		assertNull(bundle2[4]);
		assertSame(refMarker, slot2[0]);

		org.antlr.v4.runtime.BufferedTokenStream btsNull = new org.antlr.v4.runtime.BufferedTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>"))));
		btsNull.fill();
		Parser pBts = newParser(btsNull, parAtn);
		pBts.setErrorHandler(new DefaultErrorStrategy());
		FlatCstBuilder bBts = FlatCstBuilder.begin(pBts);
		try {
			bBts.enterRule(0, 0, parAtn.states.get(0).stateNumber, -1);
			assertEquals(T_A, bBts.syncLa(parAtn.states.get(1).stateNumber));
			assertEquals(T_A, bBts.syncLa(parAtn.states.get(1).stateNumber));
			pBts.setErrorHandler(new DefaultErrorStrategy() {
				@Override public Token recoverInline(Parser recognizer) {
					CommonToken syn = new CommonToken(T_B, "<missing>");
					syn.setTokenIndex(-1);
					return syn;
				}
			});
			bBts.matchKw(parAtn.states.get(4).stateNumber, T_B, "b");
			btsNull.seek(1);
			bBts.consume(parAtn.states.get(3).stateNumber);
			bBts.exitRule();
			assertNotNull(bBts.finish());
		}
		finally {
			bBts.end();
		}

		Parser pNoToks = newParser(null, parAtn);
		pNoToks.setErrorHandler(new ResilientErrorStrategy());
		FlatCstBuilder bNoToks = FlatCstBuilder.begin(pNoToks);
		try {
			bNoToks.enterRule(0, 0, parAtn.states.get(0).stateNumber, -1);
			assertNotNull(bNoToks.materializeActiveSpine());
			bNoToks.exitRule();
		}
		finally {
			bNoToks.end();
		}

		TokenStream negIdxStream = new UnbufferedTokenStream(
			new ListTokenSource(Collections.<Token>singletonList(new CommonToken(Token.EOF, "<EOF>")))) {
			@Override public int LA(int i) { return Token.EOF; }
			@Override public Token LT(int i) { return null; }
		};
		Parser pNeg = newParser(negIdxStream, parAtn);
		FlatCstBuilder bNeg = FlatCstBuilder.begin(pNeg);
		try {
			bNeg.enterRule(0, 0, parAtn.states.get(0).stateNumber, -1);
			bNeg.consume(parAtn.states.get(3).stateNumber);
			assertEquals(-1, bNeg.lastConsumedTokIdx);
			bNeg.matchEOF(parAtn.ruleToStopState[0].stateNumber);
			assertTrue(pNeg.isMatchedEOF());
			bNeg.exitRule();
			FlatCst negCst = bNeg.finish();
			assertNotNull(negCst);
			assertEquals(1, negCst.getNodeCount());
		}
		finally {
			bNeg.end();
		}

		// 2. FlatCstMaterializer (L123/124/210/211/240), FlatCst (L231/248/251), FlatCstHybridSupport (L184/207)
		FlatCst matEdge = new FlatCst(
			new int[] {
				(FlatCst.KIND_RULE << FlatCst.KIND_SHIFT),
				(FlatCst.KIND_RULE << FlatCst.KIND_SHIFT),
				(FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | 0,
				(FlatCst.KIND_TERMINAL << FlatCst.KIND_SHIFT) | 1,
				(FlatCst.KIND_SYNTHETIC << FlatCst.KIND_SHIFT) | 0
			},
			new int[] { FlatCst.NONE, 0, 1, 0, 0 },
			new int[] { 1, 2, FlatCst.NONE, FlatCst.NONE, FlatCst.NONE },
			new int[] { FlatCst.NONE, 3, FlatCst.NONE, 4, FlatCst.NONE },
			0, null, new String[] { "r0" }, null,
			new int[] { 0, 1 }, new int[] { -1, 0 }, new int[] { -1, -1 });
		assertEquals("null", FlatCstMaterializer.getRuleText(matEdge, 1));
		assertEquals("nullnullnull", FlatCstMaterializer.getRuleText(matEdge, 0));
		assertNull(matEdge.getToken(4));
		assertEquals(Token.INVALID_TYPE, matEdge.getTokenType(4));
		assertEquals(Token.INVALID_TYPE, matEdge.getTokenType(0));
		FlatCst negSpanWithToks = new FlatCst(
			new int[] { (FlatCst.KIND_RULE << FlatCst.KIND_SHIFT) },
			new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE }, new int[] { FlatCst.NONE },
			0, cts, new String[] { "r0" }, null,
			new int[] { 0 }, new int[] { -1 }, new int[] { -1 });
		ParserRuleContext negMat = FlatCstMaterializer.materialize(negSpanWithToks);
		assertNull(negMat.start);
		assertNull(negMat.stop);

		ParserRuleContext customChildCtx = new ParserRuleContext();
		customChildCtx.children = new ArrayList<org.antlr.v4.runtime.tree.ParseTree>();
		customChildCtx.children.add(new org.antlr.v4.runtime.tree.ParseTree() {
			@Override public org.antlr.v4.runtime.tree.ParseTree getParent() { return null; }
			@Override public void setParent(org.antlr.v4.runtime.RuleContext parent) {}
			@Override public Object getPayload() { return null; }
			@Override public org.antlr.v4.runtime.tree.ParseTree getChild(int i) { return null; }
			@Override public int getChildCount() { return 0; }
			@Override public org.antlr.v4.runtime.misc.Interval getSourceInterval() { return org.antlr.v4.runtime.misc.Interval.INVALID; }
			@Override public <T> T accept(org.antlr.v4.runtime.tree.ParseTreeVisitor<? extends T> visitor) { return null; }
			@Override public String getText() { return ""; }
			@Override public String toStringTree(Parser parser) { return ""; }
			@Override public String toStringTree() { return ""; }
		});
		ATN noStartsAtn = new ATN(ATNType.PARSER, 1);
		noStartsAtn.ruleToStartState = null;
		ATN nullSlotAtn = buildParserAtn(ATNType.PARSER);
		nullSlotAtn.ruleToStartState = new RuleStartState[] { null };
		for (ATN wAtn : new ATN[] { null, noStartsAtn, parAtn, nullSlotAtn }) {
			Parser wp = newParser(cts, wAtn);
			FlatCstBuilder wb = FlatCstBuilder.begin(wp);
			try {
				ParserRuleContext ctx = new ParserRuleContext() {
					@Override public int getRuleIndex() { return wAtn == parAtn ? 99 : 0; }
				};
				if (wAtn == null) {
					ctx.children = customChildCtx.children;
				}
				FlatCstHybridSupport.spliceSubtree(wb, ctx);
				FlatCst spliced = wb.finish();
				assertNotNull(spliced);
				assertEquals(1, spliced.getNodeCount());
				assertEquals(FlatCst.NONE, spliced.getFirstChild(spliced.getRootIndex()));
			}
			finally {
				wb.end();
			}
		}
	}
}
