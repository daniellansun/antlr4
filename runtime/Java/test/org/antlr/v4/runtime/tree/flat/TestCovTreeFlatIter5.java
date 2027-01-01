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
}
