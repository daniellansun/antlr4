/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.ActionFn;
import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link CommonTokenStreamCursor} fast paths, frontier
 * advances, {@code nextOnChannel*} scans, mid-loop flips, and cold edge cases.
 */
public class TestCommonTokenStreamCursorFastPaths {

	private static CommonToken ct(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static TokenSource sourceOf(Token... tokens) {
		return new ListTokenSource(Arrays.asList(tokens));
	}

	private static ATN buildActionAtn() {
		return new AtnBuilder()
			.actions(new LexerChannelAction(Lexer.HIDDEN), new LexerCustomAction(2, 0), new LexerCustomAction(3, 1))
			.atom(1, 'a')
			.atom(2, ' ', 0)
			.atom(3, 'x', 1)
			.atom(4, 'y', 2)
			.build();
	}


	@Test
	public void testCommonTokenStreamCursorFrontierAdvanceNextOnChannelAndMidLoopFlips() {
		ATN atn = buildActionAtn();

		// 1. advanceNonEOF: _text override, hidden-channel EOF, non-default channel stream, null _input, null slot
		TestLexer lexOverEof = new TestLexer(atn, bytesStream("axy"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) {
				if (a == 0) lex.setText("override");
				else {
					lex.setChannel(1);
					lex.setType(Token.EOF);
				}
			}
		}, null);
		CommonTokenStream ctsAdv = new CommonTokenStream(lexOverEof);
		assertEquals(1, ctsAdv.LT(1).getType());
		ctsAdv.consume();
		assertEquals("override", ctsAdv.LT(1).getText());
		ctsAdv.consume();
		assertEquals(Token.EOF, ctsAdv.LT(1).getType());
		assertTrue(ctsAdv.fetchedEOF);

		CommonTokenStream ctsCh1 = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("   ")), 1);
		assertEquals(2, ctsCh1.LT(1).getType());
		ctsCh1.consume();
		assertEquals(2, ctsCh1.LT(1).getType());

		// Null lexer _input at p == -1 and at next == sz (seeded 1 token)
		final CommonTokenStream ctsNullM1 = new CommonTokenStream(new TestLexer(atn, null));
		ctsNullM1.p = -1;
		assertThrows(IllegalStateException.class, () -> ctsNullM1.consumeNonEOF(ct(1, 0, "a", 0)));
		final CommonTokenStream ctsNullSeed = new CommonTokenStream(new TestLexer(atn, null));
		final CommonToken seed = ct(1, 0, "a", 0);
		ctsNullSeed.fastTokens.appendFast(seed);
		ctsNullSeed.p = 0;
		ctsNullSeed.cachedLT1 = seed;
		assertThrows(IllegalStateException.class, () -> ctsNullSeed.consumeNonEOF(seed));

		// Null slot at index 1 in object-mode list: NPE on base stream AND clean skip via adjustSeekIndex override
		final CommonTokenStream ctsNullSlot = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(1, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)
		));
		ctsNullSlot.fill();
		ctsNullSlot.fastTokens.set(1, null);
		ctsNullSlot.p = 0;
		ctsNullSlot.cachedLT1 = ctsNullSlot.fastTokens.get(0);
		assertThrows(NullPointerException.class, () -> ctsNullSlot.consumeNonEOF(ctsNullSlot.fastTokens.get(0)));

		CommonTokenStream ctsSkipNull = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(1, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)
		)) {
			@Override protected int adjustSeekIndex(int i) { return i == 1 ? 2 : super.adjustSeekIndex(i); }
		};
		ctsSkipNull.fill();
		Token t0 = ctsSkipNull.fastTokens.get(0);
		ctsSkipNull.fastTokens.set(1, null);
		ctsSkipNull.p = 0;
		ctsSkipNull.cachedLT1 = t0;
		CommonTokenStreamCursor.advanceNonEOF(ctsSkipNull, t0);
		assertEquals(2, ctsSkipNull.p);
		assertEquals(Token.EOF, ctsSkipNull.LT(1).getType());

		// Non-CommonToken hidden -> non-CommonToken EOF on hidden channel, and not-ready fastPackedLexer
		CommonTokenStream ctsRoSlow = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), new NonWritableToken(2, 1, " ", 1), new NonWritableToken(Token.EOF, 1, "<EOF>", 2)
		));
		ctsRoSlow.fill();
		ctsRoSlow.p = 0;
		ctsRoSlow.cachedLT1 = ctsRoSlow.fastTokens.get(0);
		ctsRoSlow.consume();
		assertEquals(Token.EOF, ctsRoSlow.LT(1).getType());

		TestLexer notReadyLex = new TestLexer(atn, CharStreams.fromString("a"));
		notReadyLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsNotReady = new CommonTokenStream(notReadyLex);
		ctsNotReady.fastTokens.appendFast(ct(1, 0, "init", 0));
		ctsNotReady.fastTokens.appendFast(ct(2, 1, " ", 1));
		ctsNotReady.p = 0;
		ctsNotReady.cachedLT1 = ctsNotReady.fastTokens.get(0);
		ctsNotReady.consume();
		assertEquals(1, ctsNotReady.LT(1).getType());

		// 2. nextOnChannel / nextOnChannelIndexAndType / nextOnChannelIndexAndTypeCold edges
		CommonTokenStream ctsHidEof = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 1, "<EOF>", 1)));
		ctsHidEof.fill();
		assertEquals(Token.EOF, ctsHidEof.nextOnChannel(0).getType());
		assertEquals(Token.EOF, (int) ctsHidEof.nextOnChannelIndexAndType(0));
		assertEquals(-1L, ctsHidEof.nextOnChannelIndexAndType(1));
		assertEquals(-1L, ctsHidEof.nextOnChannelIndexAndType(5));

		// Custom TokenFactory (!isDirectPackedRuntimeReady) + object-mode fast-ready lexer
		TestLexer customFacLex = new TestLexer(atn, CharStreams.fromString("aa"));
		customFacLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsCustomFac = new CommonTokenStream(customFacLex);
		assertEquals(1, ctsCustomFac.LT(1).getType());
		assertTrue(ctsCustomFac.nextOnChannelIndexAndType(0) >= 0L);

		TestLexer notReadyPackedLex = new TestLexer(atn, bytesStream("a"));
		notReadyPackedLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsNotReadyPacked = new CommonTokenStream(notReadyPackedLex);
		ctsNotReadyPacked.fastTokens.appendPacked(notReadyPackedLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertTrue(ctsNotReadyPacked.nextOnChannelIndexAndType(0) >= 0L);

		CommonTokenStream ctsObjReady = new CommonTokenStream(new TestLexer(atn, bytesStream("a")));
		ctsObjReady.fastTokens.appendFast(ct(1, 0, "init", 0));
		ctsObjReady.fastTokens.appendFast(ct(2, 1, " ", 1));
		long objReadyHit = ctsObjReady.nextOnChannelIndexAndType(0);
		assertEquals(2, (int) (objReadyHit >>> 32));
		assertEquals(1, (int) objReadyHit);

		// Lexer action emits NonWritableToken (non-EOF & EOF) and mismatched-index CommonToken
		TestLexer customTokLex = new TestLexer(atn, bytesStream("xy"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) {
				lex.setToken(a == 0 ? new NonWritableToken(3, 0, "cx", 99) : new NonWritableToken(Token.EOF, 0, "<cEOF>", 99));
			}
		}, null);
		CommonTokenStream ctsCustomTok = new CommonTokenStream(customTokLex);
		assertEquals(-1L, ctsCustomTok.nextOnChannelIndexAndType(-1));
		assertEquals(-1L, ctsCustomTok.nextOnChannelIndexAndType(0));
		assertTrue(ctsCustomTok.fetchedEOF);

		TestLexer badIdxLex = new TestLexer(atn, bytesStream("x"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) { lex.setToken(ct(3, 0, "x", 777)); }
		}, null);
		assertTrue(new CommonTokenStream(badIdxLex).nextOnChannelIndexAndType(-1) >= 0L);

		// Object-mode all-hidden buffered -> pull from source, plus ReadOnlyToken EOF & packSlotIfValid
		CommonTokenStream ctsColdObj = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(1, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)
		));
		ctsColdObj.fastTokens.appendFast(ct(1, 0, "a", 0));
		ctsColdObj.fastTokens.appendFast(ct(2, 1, " ", 1));
		assertTrue(ctsColdObj.nextOnChannelIndexAndType(0) >= 0L);

		CommonTokenStream ctsColdRo = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsColdRo.fastTokens.appendFast(ct(1, 0, "a", 0));
		ctsColdRo.fastTokens.appendFast(new NonWritableToken(2, 1, " ", 1));
		ctsColdRo.fastTokens.appendFast(new NonWritableToken(Token.EOF, 1, "<EOF>", 2));
		ctsColdRo.fetchedEOF = true;
		assertEquals(-1L, ctsColdRo.nextOnChannelIndexAndType(0));
		assertEquals(-1L, CommonTokenStreamCursor.packSlotIfValid(ctsColdRo.fastTokens, 1));

		// Mid-loop eligibility flip in nextOnChannelIndexAndTypeCold (CommonToken + NonWritableToken + discardOff)
		TestLexer flipLex = new TestLexer(atn, bytesStream("xa"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) {
				lex.setChannel(1);
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		}, null);
		CommonTokenStream ctsFlip = new CommonTokenStream(flipLex);
		ctsFlip.fastTokens.appendPacked(flipLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(1, (int) ctsFlip.nextOnChannelIndexAndType(0));

		TestLexer flipRoLex = new TestLexer(atn, bytesStream("xy"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) {
				if (a == 0) {
					lex.setChannel(1);
					lex.setTokenFactory(new CommonTokenFactory(true));
				}
				else lex.setToken(new NonWritableToken(4, 0, "ro-y", 0));
			}
		}, null);
		CommonTokenStream ctsFlipRo = new CommonTokenStream(flipRoLex);
		ctsFlipRo.fastTokens.appendPacked(flipRoLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(-1L, ctsFlipRo.nextOnChannelIndexAndType(0));

		TestLexer discLex = new TestLexer(atn, bytesStream(" a"));
		CommonTokenStream ctsDisc = new CommonTokenStream(discLex);
		ctsDisc.setDiscardOffChannelTokens(true);
		ctsDisc.fastTokens.appendPacked(discLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(1, (int) ctsDisc.nextOnChannelIndexAndType(0));

		// 3. ltCommonSlow p >= size, ltForwardFast fetchedEOF & mid-loop flips, pullNextMatchIndexFrontier
		CommonTokenStream ctsPastP = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		ctsPastP.fill();
		ctsPastP.p = 2;
		assertNull(ctsPastP.LT(2));

		CommonTokenStream ctsFwdEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsFwdEof.fastTokens.appendFast(ct(1, 0, "a", 0));
		ctsFwdEof.fastTokens.appendFast(ct(2, 1, " ", 1));
		ctsFwdEof.fetchedEOF = true;
		ctsFwdEof.p = 0;
		assertEquals("a", ctsFwdEof.LT(2).getText());

		ActionFn flipFactory = new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) { lex.setTokenFactory(new CommonTokenFactory(true)); }
		};
		TestLexer fwdPackedLex = new TestLexer(atn, bytesStream(" xaa"), flipFactory, null);
		CommonTokenStream ctsFwdPacked = new CommonTokenStream(fwdPackedLex);
		ctsFwdPacked.fastTokens.appendPacked(fwdPackedLex._tokenFactorySourcePair, 1, 0, 0, 0, 1, 0, null);
		ctsFwdPacked.p = 0;
		assertEquals(1, ctsFwdPacked.LT(4).getType());

		TestLexer fwdDiscLex = new TestLexer(atn, bytesStream(" a a a"));
		CommonTokenStream ctsFwdDisc = new CommonTokenStream(fwdDiscLex);
		ctsFwdDisc.setDiscardOffChannelTokens(true);
		ctsFwdDisc.fastTokens.appendPacked(fwdDiscLex._tokenFactorySourcePair, 1, 0, 0, 0, 1, 0, null);
		ctsFwdDisc.p = 0;
		assertEquals(1, ctsFwdDisc.LT(3).getType());

		CommonTokenStream ctsFwdObj = new CommonTokenStream(new TestLexer(atn, bytesStream("xaa"), flipFactory, null));
		ctsFwdObj.fastTokens.appendFast(ct(1, 0, "init", 0));
		ctsFwdObj.p = 0;
		assertEquals(1, ctsFwdObj.LT(4).getType());

		TestLexer pullPackedLex = new TestLexer(atn, bytesStream("xa"), new ActionFn() {
			@Override public void run(TestLexer lex, int r, int a) {
				lex.setChannel(1);
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		}, null);
		CommonTokenStream ctsPullPacked = new CommonTokenStream(pullPackedLex);
		ctsPullPacked.fastTokens.appendPacked(pullPackedLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(2, CommonTokenStreamCursor.pullNextMatchIndex(ctsPullPacked, ctsPullPacked.fastTokens, 2, 0));

		CommonTokenStream ctsPullObj = new CommonTokenStream(new TestLexer(atn, bytesStream("xaaa"), flipFactory, null));
		ctsPullObj.fastTokens.appendFast(ct(1, 0, "init", 0));
		assertEquals(3, CommonTokenStreamCursor.pullNextMatchIndex(ctsPullObj, ctsPullObj.fastTokens, 3, 0));
	}


	@Test
	public void testCommonTokenStreamAndCursorRemainingEdgeBranches() {
		// 1. seek(-1) ISE, seek on empty stream ISE, seek target >= sz, seek off-channel adjustment, seek on swapped/subclass
		final CommonTokenStream cts = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		assertThrows(IllegalArgumentException.class, () -> cts.seek(-1));
		cts.seek(1); // off-channel -> adjusts to 2
		assertEquals(2, cts.index());
		cts.seek(2); // already at adjusted -> early return
		cts.seek(99); // target >= sz -> clamps to EOF
		assertEquals(3, cts.index());

		final CommonTokenStream emptyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyCts.fetchedEOF = true;
		assertEquals(0, emptyCts.getNumberOfOnChannelTokens());
		assertThrows(IllegalStateException.class, () -> emptyCts.seek(0));

		CommonTokenStream subCts = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))) {};
		subCts.seek(0);
		assertEquals(1, subCts.LA(1));
		assertEquals(-1L, subCts.nextOnChannelIndexAndType(0)); // !isBaseStream
		assertEquals(Token.EOF, subCts.nextOnChannel(0).getType());

		// 2. Swapped tokens list in seek, consume, consumeNonEOF, LT, nextOnChannel, nextOnChannelIndexAndType
		CommonTokenStream swapped = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		swapped.fill();
		swapped.tokens = new ArrayList<Token>(swapped.fastTokens);
		swapped.seek(0);
		assertEquals(1, swapped.LT(1).getType());
		assertEquals(3, swapped.LT(2).getType());
		assertEquals(3, swapped.nextOnChannel(0).getType());
		assertEquals(-1L, swapped.nextOnChannelIndexAndType(0));
		swapped.consume();
		assertEquals(3, swapped.LT(1).getType());
		swapped.consumeNonEOF(swapped.LT(1));
		assertEquals(Token.EOF, swapped.LA(1));

		// 3. consume() when p is off-channel or >= sz -> super.consume(); consumeNonEOF edge guards
		CommonTokenStream offP = new CommonTokenStream(sourceOf(
			ct(2, 1, " ", 0), ct(1, 0, "a", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		offP.fill();
		offP.p = 0; // points at off-channel token -> consume() falls back to super.consume()
		offP.cachedLT1 = null;
		offP.consume();
		assertEquals(1, offP.index());

		CommonTokenStream cneEdge = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		cneEdge.fill();
		cneEdge.p = 0;
		cneEdge.cachedLT1 = null;
		cneEdge.consumeNonEOF(ct(1, 0, "other", 0)); // getExistingObject(p) != current
		cneEdge.p = 0;
		cneEdge.cachedLT1 = null;
		cneEdge.consumeNonEOF(cneEdge.fastTokens.getObjectFast(0)); // cachedLT1 == null && exact match
		assertEquals(Token.EOF, cneEdge.LA(1));
		// next >= sz triggers consumeSuper() in advanceNonEOF
		CommonTokenStream endStream = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0)));
		endStream.fastTokens.appendFast(ct(1, 0, "a", 0));
		endStream.fetchedEOF = true;
		endStream.p = 0;
		endStream.cachedLT1 = endStream.fastTokens.getObjectFast(0);
		endStream.consumeNonEOF(endStream.cachedLT1);

		// 4. nextOnChannel / nextOnChannelSlow / nextOnChannelIndexAndTypeSlow:
		//    afterIndex < -1, Integer.MAX_VALUE overflow, chunk boundary (260 hidden tokens), null slot, packed -2L, frontier EOF
		assertThrows(IllegalArgumentException.class, () -> cts.nextOnChannel(-2));
		assertEquals(-1L, cts.nextOnChannelIndexAndType(-2));
		assertEquals(-1L, cts.nextOnChannelIndexAndType(Integer.MAX_VALUE));
		CommonTokenStream ovNext = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		assertEquals(Token.EOF, ovNext.nextOnChannel(Integer.MAX_VALUE).getType());

		// >256 hidden tokens crossing chunk boundary in scanObjectOnChannel & nextOnChannelIndexAndTypeSlow
		List<Token> chunkCross = new ArrayList<Token>(270);
		chunkCross.add(ct(1, 0, "first", 0));
		for (int i = 1; i <= 260; i++) chunkCross.add(ct(2, 1, " ", i));
		chunkCross.add(ct(3, 0, "afterChunk", 261));
		chunkCross.add(ct(Token.EOF, 0, "<EOF>", 262));
		CommonTokenStream ccStream = new CommonTokenStream(new ListTokenSource(chunkCross));
		ccStream.fill();
		assertEquals(3, ccStream.nextOnChannel(0).getType());
		long ccPacked = ccStream.nextOnChannelIndexAndType(0);
		assertEquals(261, (int) (ccPacked >>> 32));
		assertEquals(3, (int) ccPacked);

		// Pull beyond current buffer (sz <= afterIndex) & null slot in TokenList
		CommonTokenStream pullCts = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(3, 0, "c", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		assertEquals(3, pullCts.nextOnChannel(1).getType());
		CommonTokenStream pullIdx = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(3, 0, "c", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		long pHit = pullIdx.nextOnChannelIndexAndType(1);
		assertEquals(2, (int) (pHit >>> 32));
		assertEquals(3, (int) pHit);

		CommonTokenStream nullSlot = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		nullSlot.fastTokens.appendFast(ct(1, 0, "a", 0));
		nullSlot.fastTokens.appendFast(null);
		nullSlot.fetchedEOF = true;
		assertEquals(-1L, nullSlot.nextOnChannelIndexAndType(0));

		// Mismatched CommonToken.index in nextOnChannelIndexAndType fast path & packSlotIfValid
		CommonTokenStream badIdx = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		badIdx.fastTokens.appendFast(ct(1, 0, "a", 0));
		badIdx.fastTokens.appendFast(ct(3, 0, "b", 99)); // ct.index == 99 != next (1)
		badIdx.fetchedEOF = true;
		assertEquals(-1L, badIdx.nextOnChannelIndexAndType(0));

		// Packed-mode nextOnChannel + fetchNextOnChannelFrontier EOF (both CommonToken & NonWritableToken)
		ATN atn = new AtnBuilder().actions(new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.atom(1, 'a').plus(2, IntervalSet.of(' '), 0).build();
		CommonTokenStream packNext = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a   a")));
		assertEquals(1, packNext.LA(1));
		assertEquals(1, packNext.nextOnChannel(0).getType());

		CommonTokenStream frontEof1 = new CommonTokenStream(sourceOf(ct(2, 1, " ", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		assertEquals(Token.EOF, frontEof1.nextOnChannel(-1).getType());
		CommonTokenStream frontEof2 = new CommonTokenStream(sourceOf(
			new NonWritableToken(2, 1, " ", 0), new NonWritableToken(Token.EOF, 0, "<EOF>", 1)));
		assertEquals(Token.EOF, frontEof2.nextOnChannel(-1).getType());

		// Packed-mode nextOnChannelIndexAndTypeSlow with materialized delta slot
		CommonTokenStream packDelta = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a a")));
		packDelta.LA(1);
		packDelta.fastTokens.appendPacked(packDelta.fastTokens.packedSource, 2, 1, 1, 1, 1, 1, null);
		packDelta.fastTokens.appendPacked(packDelta.fastTokens.packedSource, 1, 0, 2, 2, 1, 2, null);
		packDelta.fastTokens.getFast(2); // materialize slot 2 so packSlotIfValid hits existing != null
		long matHit = packDelta.nextOnChannelIndexAndType(0);
		assertEquals(2, (int) (matHit >>> 32));
		assertEquals(1, (int) matHit);
		assertTrue(CommonTokenStreamCursor.packSlotIfValid(packDelta.fastTokens, 2) >= 0L);

		// nextOnChannelPacked: on-channel hit (L355-356), off-channel fallback (L358), EOF hit, and object next==sz && fetchedEOF (L345/541)
		CommonTokenStream packNext2 = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("aa a")));
		packNext2.fill();
		assertEquals(1, packNext2.nextOnChannel(0).getType());
		assertEquals(1, packNext2.nextOnChannel(1).getType());
		assertEquals(Token.EOF, packNext2.nextOnChannel(3).getType());
		assertEquals(Token.EOF, packNext2.nextOnChannel(4).getType());
		CommonTokenStream frontNext = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		frontNext.sync(1);
		assertEquals(3, frontNext.nextOnChannel(0).getType());
	}

	@Test
	public void testCommonTokenStreamCursorConsumeAndFrontierEdges() {
		ATN atn = new AtnBuilder().actions(new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.atom(1, 'a').plus(2, IntervalSet.of(' '), 0).build();
		CommonTokenStream subCts = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))) {};
		subCts.seek(0);

		// CommonTokenStreamCursor: seekOnChannelBase to EOF on channel 99, swapped tokens, chunk crossing, non-ready lexer, packed frontier EOF, setup/fill
		CommonTokenStream seekCh99 = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)), 99);
		seekCh99.fill();
		seekCh99.seek(1);
		assertEquals(Token.EOF, seekCh99.LA(1));

		CommonTokenStream swapLt1 = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		swapLt1.tokens = new ArrayList<Token>();
		assertEquals(1, swapLt1.LT(1).getType());

		CommonTokenStream lazyBase = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		lazyBase.lazyInit();
		assertEquals(0, lazyBase.index());

		CommonTokenStream preBuf = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		preBuf.fastTokens.appendFast(ct(1, 0, "a", 0));
		preBuf.fill();
		assertTrue(preBuf.size() >= 2);

		List<Token> chunkEof = new ArrayList<Token>(265);
		chunkEof.add(ct(1, 0, "start", 0));
		for (int i = 1; i <= 260; i++) chunkEof.add(ct(2, 1, " ", i));
		chunkEof.add(ct(Token.EOF, 0, "<EOF>", 261));
		CommonTokenStream ccAdvance = new CommonTokenStream(new ListTokenSource(chunkEof));
		ccAdvance.fill();
		ccAdvance.seek(0);
		ccAdvance.consumeNonEOF(ccAdvance.LT(1));
		assertEquals(Token.EOF, ccAdvance.LA(1));

		TestLexer nonReadyLex = new TestLexer(atn, CharStreams.fromString("a a"));
		nonReadyLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream nrCts = new CommonTokenStream(nonReadyLex);
		assertEquals(1, nrCts.LT(1).getType());
		nrCts.consumeNonEOF(nrCts.LT(1));
		assertEquals(1, nrCts.LT(1).getType());

		CommonTokenStream packEof = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a   ")));
		assertEquals(1, packEof.LT(1).getType());
		packEof.consumeNonEOF(packEof.LT(1));
		assertEquals(Token.EOF, packEof.LA(1));
		assertEquals(Token.EOF, new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))).LT(3).getType());

		// nextOnChannelIndexAndType packed -2L -> -1L & packSlotIfValid non-CommonToken -> -1L
		CommonTokenStream packNeg2 = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a a")));
		packNeg2.fill();
		packNeg2.fastTokens.getFast(0);
		packNeg2.fastTokens.chunks[0][2] = new NonWritableToken(1, 0, "custom", 2);
		assertEquals(-1L, packNeg2.nextOnChannelIndexAndType(0));
		assertEquals(-1L, CommonTokenStreamCursor.packSlotIfValid(packNeg2.fastTokens, 2));

		// TokenStreamCursor.lbIndexForLA: p - k < 0 & i == 0 mid-loop
		final CommonTokenStream lbCts = new CommonTokenStream(sourceOf(
			ct(2, 1, " ", 0), ct(2, 1, " ", 1), ct(1, 0, "a", 2), ct(1, 0, "b", 3), ct(Token.EOF, 0, "<EOF>", 4)));
		lbCts.fill();
		lbCts.seek(3);
		assertThrows(NullPointerException.class, () -> lbCts.LA(-5));
		assertThrows(NullPointerException.class, () -> lbCts.LA(-3));
		assertThrows(NullPointerException.class, () -> lbCts.LA(Integer.MIN_VALUE));
		assertEquals(1, lbCts.LA(-1));

		// Final CommonTokenStream & CommonTokenStreamCursor exact branches
		final CommonTokenStream ch99 = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)), 99);
		ch99.fill();
		assertEquals(Token.EOF, ch99.nextOnChannel(0).getType());
		ch99.p = 1;
		ch99.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> ch99.consume());
		ch99.p = 99;
		ch99.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> ch99.consume());
		ch99.p = -2;
		ch99.cachedLT1 = null;
		assertThrows(IndexOutOfBoundsException.class, () -> ch99.consume());
		subCts.consumeNonEOF(subCts.LT(1));

		final CommonTokenStream defEof = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		defEof.fill();
		assertEquals(3, defEof.nextOnChannel(0).getType());
		assertEquals(Token.EOF, defEof.nextOnChannel(2).getType());
		defEof.p = 1;
		defEof.cachedLT1 = null;
		defEof.consumeNonEOF(defEof.fastTokens.getFast(1));
		defEof.p = 3;
		defEof.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> defEof.consumeNonEOF(defEof.fastTokens.getFast(3)));
		defEof.p = -1;
		defEof.cachedLT1 = null;
		defEof.consumeNonEOF(defEof.fastTokens.getFast(0));
		defEof.p = 99;
		defEof.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> defEof.consumeNonEOF(defEof.fastTokens.getFast(0)));

		CommonTokenStream consCachedDiff = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		consCachedDiff.LT(1);
		consCachedDiff.consumeNonEOF(ct(1, 0, "diff", 0));
		CommonTokenStream consSwap = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		consSwap.tokens = new ArrayList<Token>(Collections.<Token>singletonList(ct(1, 0, "a", 0)));
		consSwap.fetchedEOF = true;
		assertEquals(1, consSwap.getNumberOfOnChannelTokens());
		consSwap.tokens.add(ct(Token.EOF, 0, "<EOF>", 1));
		assertEquals(2, consSwap.getNumberOfOnChannelTokens());
		consSwap.p = 0;
		consSwap.cachedLT1 = null;
		consSwap.consumeNonEOF(consSwap.tokens.get(0));

		CommonTokenStream packCh99 = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a")), 99);
		packCh99.fill();
		assertEquals(Token.EOF, packCh99.nextOnChannel(0).getType());

		final CommonTokenStream coldEmpty = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		coldEmpty.fetchedEOF = true;
		assertThrows(IndexOutOfBoundsException.class, () -> coldEmpty.LT(1));
		CommonTokenStream coldNonEmpty = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		coldNonEmpty.fastTokens.appendFast(ct(1, 0, "a", 0));
		assertEquals(1, coldNonEmpty.LT(1).getType());
		CommonTokenStream zeroFetch = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0))) {
			@Override protected int fetch(int n) { return 0; }
		};
		zeroFetch.fastTokens.appendFast(ct(1, 0, "a", 0));
		assertEquals(1, zeroFetch.nextOnChannel(Integer.MAX_VALUE).getType());

		CommonTokenStream ch99Imm = new CommonTokenStream(sourceOf(ct(1, 99, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)), 99);
		ch99Imm.fill();
		ch99Imm.seek(0);
		ch99Imm.consumeNonEOF(ch99Imm.LT(1));
		List<Token> ch99Chunk = new ArrayList<Token>(265);
		ch99Chunk.add(ct(1, 99, "s", 0));
		for (int i = 1; i <= 260; i++) ch99Chunk.add(ct(2, 1, " ", i));
		ch99Chunk.add(ct(Token.EOF, 0, "<EOF>", 261));
		CommonTokenStream ch99Cross = new CommonTokenStream(new ListTokenSource(ch99Chunk), 99);
		ch99Cross.fill();
		ch99Cross.seek(0);
		ch99Cross.consumeNonEOF(ch99Cross.LT(1));

		// advanceNonEOFBuffered frontier fallback across packed/non-ready/object streams
		CommonTokenStream bufLexNonEof = new CommonTokenStream(new TestLexer(atn, bytesStream("a a")));
		bufLexNonEof.sync(1);
		bufLexNonEof.consumeNonEOF(bufLexNonEof.LT(1));
		CommonTokenStream bufLexEof = new CommonTokenStream(new TestLexer(atn, bytesStream("a ")));
		bufLexEof.sync(1);
		bufLexEof.consumeNonEOF(bufLexEof.LT(1));
		TestLexer bufNrLex = new TestLexer(atn, bytesStream("a a"));
		bufNrLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream bufNrCts = new CommonTokenStream(bufNrLex);
		bufNrCts.sync(1);
		bufNrCts.consumeNonEOF(bufNrCts.LT(1));
		CommonTokenStream bufListFront = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		bufListFront.sync(1);
		bufListFront.consumeNonEOF(bufListFront.LT(1));

		CommonTokenStream packHidMiss = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a   ")));
		packHidMiss.sync(1);
		assertEquals(Token.EOF, (int) packHidMiss.nextOnChannelIndexAndType(0));
		assertEquals(-1L, new CommonTokenStream(sourceOf(ct(Token.EOF, 0, "<EOF>", 0))).nextOnChannelIndexAndType(1));
		CommonTokenStream ltPackEof = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a")));
		assertEquals(1, ltPackEof.LT(1).getType());
		assertEquals(Token.EOF, ltPackEof.LT(3).getType());
		CommonTokenStream ltObjEof = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		assertEquals(1, ltObjEof.LT(1).getType());
		assertEquals(Token.EOF, ltObjEof.LT(3).getType());
	}
}
