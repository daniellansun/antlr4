/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link BufferedTokenStream}, {@link TokenStreamCursor},
 * and {@link UnbufferedTokenStream}, covering lookahead/lookbehind, channel queries,
 * {@code fill()}, custom {@code tokens} lists, subclass overrides, sliding-window
 * marks, and overflow-safe growth.
 */
public class TestBufferedAndUnbufferedTokenStreams {

	private static CommonToken ct(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static TokenSource sourceOf(Token... tokens) {
		return new ListTokenSource(Arrays.asList(tokens));
	}

	private static ATN buildIdWsAtn() {
		return new AtnBuilder()
			.actions(new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.plusRange(1, 'a', 'z')
			.plusRange(2, ' ', ' ', 0)
			.build();
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testBufferedTokenStreamCoreApisRangesHiddenTokensAndText() {
		TokenSource src = sourceOf(
			ct(1, 0, "a", 0),
			ct(2, 1, " ", 1),
			ct(3, 2, "/*c*/", 2),
			ct(4, 0, "b", 3),
			ct(2, 1, "\t", 4),
			ct(5, 0, "c", 5),
			ct(Token.EOF, 0, "<EOF>", 6)
		);
		final BufferedTokenStream bts = new BufferedTokenStream(src);
		assertSame(src, bts.getTokenSource());
		assertEquals("List", bts.getSourceName());
		assertEquals(0, bts.mark());
		bts.release(0);

		assertEquals(0, bts.size());
		// getTokens calls lazyInit (fetching 1 token) then throws IOOBE because stop=1 >= size=1
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getTokens(0, 1));
		assertEquals(1, bts.size());
		assertEquals(1, bts.LA(1));
		assertEquals(2, bts.LA(2));
		assertNull(bts.LT(0));
		assertThrows(NullPointerException.class, () -> bts.LA(0));
		assertNull(bts.LT(-1));
		assertEquals(Token.EOF, bts.LA(99));
		assertEquals(Token.EOF, bts.LT(99).getType());

		// consume, lookbehind, seek, reset
		bts.consume();
		assertEquals(1, bts.index());
		assertEquals(2, bts.LA(1));
		assertEquals(1, bts.LA(-1));
		assertEquals("a", bts.LT(-1).getText());
		bts.seek(3);
		assertEquals("b", bts.LT(1).getText());
		bts.reset();
		assertEquals(0, bts.index());

		// get(i), get(start, stop), getTokens variants
		bts.fill();
		assertEquals(7, bts.size());
		assertEquals("a", bts.get(0).getText());
		assertThrows(IndexOutOfBoundsException.class, () -> bts.get(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.get(99));
		assertNull(bts.get(-1, 2));
		assertNull(bts.get(0, -1));
		assertEquals(3, bts.get(0, 2).size());
		assertEquals(6, bts.get(0, 99).size());
		assertEquals(7, bts.getTokens().size());
		assertEquals(3, bts.getTokens(0, 2).size());
		assertEquals(2, bts.getTokens(0, 5, 2).size());
		java.util.BitSet wantTypes = new java.util.BitSet();
		wantTypes.set(1);
		wantTypes.set(5);
		assertEquals(2, bts.getTokens(0, 5, wantTypes).size());
		java.util.BitSet missTypes = new java.util.BitSet();
		missTypes.set(999);
		assertNull(bts.getTokens(0, 5, missTypes));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getTokens(-1, 2));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getTokens(0, 99));
		assertNull(bts.getTokens(4, 2));

		// getText overloads (full, Interval, RuleContext, Token/Token, invalid Object)
		assertEquals("a /*c*/b\tc", bts.getText());
		assertEquals("a /*c*/b", bts.getText(Interval.of(0, 3)));
		assertEquals("", bts.getText(Interval.of(-1, 2)));
		assertEquals("", bts.getText(Interval.of(0, -1)));
		assertEquals("a /*c*/b", bts.getText(bts.get(0), bts.get(3)));
		assertEquals("", bts.getText(null, bts.get(3)));
		assertEquals("", bts.getText(bts.get(0), null));
		assertEquals("", bts.getText(bts.get(0), "notAToken"));
		ParserRuleContext ctx = new ParserRuleContext();
		ctx.start = bts.get(0);
		ctx.stop = bts.get(3);
		assertEquals("a /*c*/b", bts.getText(ctx));

		// getHiddenTokensToRight / Left (all channels, specific channel, adjacent, OOB)
		assertEquals(2, bts.getHiddenTokensToRight(0).size());
		assertEquals(1, bts.getHiddenTokensToRight(0, 1).size());
		assertEquals(1, bts.getHiddenTokensToRight(0, 2).size());
		assertNull(bts.getHiddenTokensToRight(0, 9));
		assertEquals(2, bts.getHiddenTokensToLeft(3).size());
		assertEquals(1, bts.getHiddenTokensToLeft(3, 2).size());
		assertNull(bts.getHiddenTokensToLeft(0));
		assertNull(bts.getHiddenTokensToLeft(0, 1));
		assertNull(bts.getHiddenTokensToRight(5));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getHiddenTokensToRight(-1, -1));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getHiddenTokensToRight(99, -1));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getHiddenTokensToLeft(-1, -1));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getHiddenTokensToLeft(99, -1));

		// Consume to EOF and verify cannot consume past EOF
		bts.seek(6);
		assertEquals(Token.EOF, bts.LA(1));
		assertThrows(IllegalStateException.class, () -> bts.consume());

		// setTokenSource resets buffer and cursor
		bts.setTokenSource(sourceOf(ct(9, 0, "new", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		assertEquals(9, bts.LA(1));
		assertThrows(NullPointerException.class, () -> new BufferedTokenStream(null));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testBufferedTokenStreamSwappedListSubclassesCapacityAndFillEdges() {
		ATN idWsAtn = buildIdWsAtn();
		List<Token> raw = Arrays.<Token>asList(
			ct(1, 0, "a", 0),
			ct(2, 1, " ", 1),
			ct(1, 0, "b", 2),
			ct(Token.EOF, 1, "<EOF>", 3)
		);

		// 1. ensureTokenCapacityFromCharStream with tokens = ArrayList (null, large, tiny, UnbufferedCharStream UOE)
		BufferedTokenStream bNullChars = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(Token.EOF, bNullChars.LA(1));

		BufferedTokenStream bBigChars = new BufferedTokenStream(new TestLexer(idWsAtn, CharStreams.fromString("a a a a a a a a"))) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bBigChars.LA(1));

		BufferedTokenStream bTinyChars = new BufferedTokenStream(new TestLexer(idWsAtn, CharStreams.fromString("a"))) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bTinyChars.LA(1));

		BufferedTokenStream bUnbufChars = new BufferedTokenStream(
				new TestLexer(idWsAtn, new UnbufferedCharStream(new StringReader("a a")))) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bUnbufChars.LA(1));

		// 2. Swapped tokens ArrayList: fetchBatch with non-WritableToken, next/previousTokenOnChannel, laOneSlow, LB
		BufferedTokenStream bArrRo = new BufferedTokenStream(sourceOf(
			new NonWritableToken(1, 0, "ro", -1), new NonWritableToken(Token.EOF, 0, "<EOF>", -1)
		)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		bArrRo.fill();
		assertEquals(2, bArrRo.size());
		assertEquals(-1, bArrRo.get(0).getTokenIndex());
		assertEquals(1, bArrRo.LA(1));
		assertEquals(1, bArrRo.LT(1).getType());

		BufferedTokenStream bArr = new BufferedTokenStream(new ListTokenSource(raw)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(2, bArr.nextTokenOnChannel(1, 0));
		assertEquals(3, bArr.nextTokenOnChannel(3, 0));

		BufferedTokenStream bPrev = new BufferedTokenStream(new ListTokenSource(raw)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(0, bPrev.previousTokenOnChannel(1, 0));
		assertEquals(3, bPrev.previousTokenOnChannel(99, 0));
		assertEquals(3, bPrev.previousTokenOnChannel(3, 0));
		assertEquals(-1, bPrev.previousTokenOnChannel(-1, 0));

		// Swapped tokens list with base class instance (isBaseStream=true, tokens != fastTokens)
		BufferedTokenStream bSwap = new BufferedTokenStream(new ListTokenSource(raw));
		bSwap.fastTokens.appendFast(ct(1, 0, "a", 0));
		bSwap.tokens = new ArrayList<Token>(Collections.<Token>singletonList(ct(1, 0, "a", 0)));
		bSwap.p = 0;
		assertEquals(1, bSwap.laOneSlow());
		assertEquals(1, bSwap.LA(1));
		assertEquals("a", bSwap.LT(1).getText());
		bSwap.seek(0);
		bSwap.seek(0);

		// 3. Subclass overrides: adjustSeekIndex -> MODE_LEGACY, nextTokenOnChannel -> -1, sync -> false
		final BufferedTokenStream bLegacy = new BufferedTokenStream(new ListTokenSource(raw)) {
			@Override protected int adjustSeekIndex(int i) { return i; }
		};
		assertEquals(1, bLegacy.laOneSlow());
		assertNull(bLegacy.LB(5));
		bLegacy.p = 10;
		assertThrows(IndexOutOfBoundsException.class, () -> bLegacy.LB(1));
		bLegacy.p = 0;
		bLegacy.consume();
		bLegacy.cachedLTMinus1 = ct(1, 0, "a", 0);
		assertEquals("a", bLegacy.LT(-1).getText());

		BufferedTokenStream bHid = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(1, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)
		)) {
			@Override protected int nextTokenOnChannel(int i, int ch) { return -1; }
		};
		bHid.fill();
		assertNull(bHid.getHiddenTokensToRight(0, -1));
		assertNull(bHid.getHiddenTokensToLeft(1, -1));

		// Consume before lazyInit with sync returning false
		final boolean[] failSync = { true };
		final BufferedTokenStream bSyncFalse = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))) {
			@Override protected boolean sync(int i) { return !failSync[0] && super.sync(i); }
		};
		assertThrows(IndexOutOfBoundsException.class, () -> bSyncFalse.consume());

		// 4. fill() edges: non-CodePointCharStream lexer, already-populated, pre-fetchedEOF, mutating p during fetch, throwing TokenSource
		BufferedTokenStream bAisFill = new BufferedTokenStream(new TestLexer(idWsAtn, new ANTLRInputStream("a a")));
		bAisFill.fill();
		assertEquals(4, bAisFill.size());
		bAisFill.fill();

		BufferedTokenStream bPrefetched = new BufferedTokenStream(new ListTokenSource(raw));
		bPrefetched.fetchedEOF = true;
		bPrefetched.fill();

		final BufferedTokenStream[] holder = new BufferedTokenStream[1];
		TokenSource mutSrc = new TokenSource() {
			boolean emitted;
			@Override public Token nextToken() {
				if (!emitted) {
					emitted = true;
					holder[0].p = 0;
					return ct(1, 0, "a", 0);
				}
				return ct(Token.EOF, 0, "<EOF>", 1);
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "mut"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		BufferedTokenStream bMut = new BufferedTokenStream(mutSrc);
		holder[0] = bMut;
		bMut.fill();
		assertEquals(0, bMut.p);
		assertEquals(2, bMut.size());

		final BufferedTokenStream bThrow = new BufferedTokenStream(new TokenSource() {
			@Override public Token nextToken() { throw new IllegalStateException("boom"); }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "throw"; }
			@Override public void setTokenFactory(TokenFactory f) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		});
		assertEquals("boom", assertThrows(IllegalStateException.class, new ThrowingRunnable() {
			@Override public void run() { bThrow.fill(); }
		}).getMessage());
		assertEquals(0, bThrow.fastTokens.size);

		// 5. Large fill (>1000 tokens) + zero-allocation cold LA on packed BufferedTokenStream
		StringBuilder big = new StringBuilder();
		for (int i = 0; i < 600; i++) big.append("a ");
		BufferedTokenStream bigFill = new BufferedTokenStream(new TestLexer(idWsAtn, CharStreams.fromString(big.toString())));
		bigFill.fill();
		assertEquals(1201, bigFill.size());

		BufferedTokenStream packedCold = new BufferedTokenStream(new TestLexer(idWsAtn, CharStreams.fromString("aa bb cc")));
		assertEquals(1, packedCold.LA(1));
		assertEquals(2, packedCold.LA(2));
		assertEquals(1, packedCold.LA(3));
		assertEquals(1, packedCold.LA(5));
		assertEquals(Token.EOF, packedCold.LA(Integer.MAX_VALUE));
		assertNull(packedCold.cachedLT1());
		packedCold.seek(2);
		assertEquals(2, packedCold.LA(-1));
		assertTrue(packedCold.fastTokens.packedMode);
		for (int i = 0; i < packedCold.fastTokens.size; i++) {
			assertNull(packedCold.fastTokens.getExistingObject(i));
		}
	}

	@Test
	public void testTokenStreamCursorColdEofBoundaryAndSubclassFallbacks() {
		// Non-WritableToken fetchBatch, cached & uncached consume at EOF
		final BufferedTokenStream bRo = new BufferedTokenStream(sourceOf(
			new NonWritableToken(1, 0, "x", 0), ct(Token.EOF, 0, "<EOF>", 1)
		));
		bRo.fill();
		assertEquals(1, bRo.LA(1));
		assertEquals(1, TokenStreamCursor.laSlow(bRo, 1));
		assertNull(bRo.LT(-2));
		bRo.consume();
		assertEquals(Token.EOF, bRo.LA(1));
		bRo.cachedLTMinus1 = null;
		assertEquals(1, bRo.LT(-1).getType());
		assertThrows(IllegalStateException.class, () -> bRo.consume());
		bRo.seek(1);
		assertThrows(IllegalStateException.class, () -> bRo.consume());

		// prepareConsumeUncached: !fetchedEOF && p >= sz, fetchedEOF && p == sz - 1, overridden LA != EOF with p < 0 or p >= count
		final BufferedTokenStream bUnsynced = new BufferedTokenStream(sourceOf(ct(Token.EOF, 0, "<EOF>", 0)));
		bUnsynced.fastTokens.appendFast(ct(1, 0, "a", 0));
		bUnsynced.p = 1;
		bUnsynced.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> TokenStreamCursor.prepareConsumeUncached(bUnsynced));

		final BufferedTokenStream bCons = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		bCons.fill();
		bCons.p = 1;
		bCons.cachedLT1 = null;
		assertThrows(IllegalStateException.class, () -> bCons.consume());

		BufferedTokenStream bFakeLa = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public int LA(int i) { return 1; }
		};
		bFakeLa.p = -1;
		assertNull(TokenStreamCursor.prepareConsumeUncached(bFakeLa));
		bFakeLa.p = 5;
		assertNull(TokenStreamCursor.prepareConsumeUncached(bFakeLa));

		// Empty fetchedEOF BufferedTokenStream: laSlow/ltSlowBuffered/LA/LT bounds
		final BufferedTokenStream emptySub = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override protected int fetch(int n) {
				fetchedEOF = true;
				return 0;
			}
		};
		assertThrows(IllegalStateException.class, () -> emptySub.seek(0));
		assertThrows(IndexOutOfBoundsException.class, () -> emptySub.LT(1));
		assertThrows(IndexOutOfBoundsException.class, () -> emptySub.LT(5));

		final BufferedTokenStream emptyFast = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyFast.fetchedEOF = true;
		emptyFast.p = 0;
		assertThrows(IndexOutOfBoundsException.class, () -> emptyFast.LA(5));
		assertThrows(IndexOutOfBoundsException.class, () -> emptyFast.LA(Integer.MAX_VALUE));
		assertThrows(IndexOutOfBoundsException.class, () -> emptyFast.LT(1));
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(emptyFast, Integer.MAX_VALUE));
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(emptyFast, 2));
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.ltSlowBuffered(emptyFast, 2));
		emptyFast.p = -2;
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(emptyFast, 2));
		emptyFast.p = 5;
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(emptyFast, -1));

		// Negative adjusted index and same-index seek in subclass
		final BufferedTokenStream negP = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return -1; }
		};
		assertThrows(IndexOutOfBoundsException.class, () -> negP.LT(1));
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(negP, 1));

		BufferedTokenStream flipAdj = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return i == 1 ? -1 : super.adjustSeekIndex(i); }
		};
		flipAdj.seek(0);
		flipAdj.seek(0);
		flipAdj.consume();
		assertEquals(1, flipAdj.LT(1).getType());

		// Subclass LT(-1) when cachedLTMinus1 is populated
		BufferedTokenStream plainSub = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {};
		plainSub.consume();
		assertEquals(1, plainSub.LT(-1).getType());
	}

	@Test
	public void testUnbufferedTokenStreamNavigationMarksGrowthAndErrors() {
		List<Token> toks = new ArrayList<Token>();
		for (int i = 0; i < 10; i++) toks.add(ct(i + 1, 0, "t" + i, i));
		TokenSource src = new ListTokenSource(toks, "unbuf-src");
		final UnbufferedTokenStream uts = new UnbufferedTokenStream(src, 2);

		assertSame(src, uts.getTokenSource());
		assertEquals("unbuf-src", uts.getSourceName());
		assertThrows(UnsupportedOperationException.class, () -> uts.size());
		assertEquals(0, uts.index());
		assertThrows(IndexOutOfBoundsException.class, () -> uts.LT(0));
		assertEquals(1, uts.LA(1));
		assertEquals("t0", uts.LT(1).getText());
		assertEquals("", uts.getText());

		// Mark grows buffer across 10 tokens + nested marks + seek + getText(Interval/RuleContext)
		int m1 = uts.mark();
		for (int i = 1; i <= 10; i++) {
			assertEquals("t" + (i - 1), uts.LT(i).getText());
		}
		assertEquals(Token.EOF, uts.LA(11));
		assertEquals(Token.EOF, uts.LT(25).getType());
		assertEquals("t0t1t2", uts.getText(Interval.of(0, 2)));
		assertEquals("t0t1t2t3t4t5t6t7t8t9", uts.getText(Interval.of(0, 9)));
		ParserRuleContext ctx = new ParserRuleContext();
		ctx.start = uts.get(1);
		ctx.stop = uts.get(3);
		assertEquals("t1t2t3", uts.getText(ctx));
		assertEquals("t1t2", uts.getText(uts.get(1), uts.get(2)));

		uts.seek(3);
		assertEquals(3, uts.index());
		assertEquals("t3", uts.LT(1).getText());
		assertEquals("t2", uts.LT(-1).getText());
		final int m2 = uts.mark();
		uts.seek(0);
		assertEquals("t0", uts.LT(1).getText());
		assertNull(uts.LT(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> uts.LT(-2));
		assertThrows(IllegalStateException.class, () -> uts.release(m2 + 99));
		uts.release(m2);
		uts.release(m1);

		// Consume without mark on a fresh stream drops old window -> get/seek/getText out-of-window throws
		final UnbufferedTokenStream evicted = new UnbufferedTokenStream(new ListTokenSource(toks), 2);
		evicted.consume();
		evicted.consume();
		assertEquals(2, evicted.index());
		assertThrows(IndexOutOfBoundsException.class, () -> evicted.get(0));
		assertThrows(IndexOutOfBoundsException.class, () -> evicted.get(99));
		assertThrows(IllegalArgumentException.class, () -> evicted.seek(0));
		assertThrows(UnsupportedOperationException.class, () -> evicted.getText(Interval.of(0, 2)));
		assertThrows(UnsupportedOperationException.class, () -> evicted.getText(Interval.of(2, 99)));
		assertThrows(UnsupportedOperationException.class, () -> evicted.getText(evicted.LT(1), "notAToken"));
		assertThrows(UnsupportedOperationException.class, () -> evicted.getText("notAToken", evicted.LT(1)));

		// Seek past buffered tokens throws UnsupportedOperationException
		final UnbufferedTokenStream past = new UnbufferedTokenStream(new ListTokenSource(toks), 4);
		past.currentTokenIndex = 10;
		past.p = 5;
		past.n = 1;
		assertThrows(UnsupportedOperationException.class, () -> past.seek(6));

		// Empty / consume EOF throws + NonWritableToken does not require WritableToken
		final UnbufferedTokenStream emptyUts = new UnbufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		assertEquals("", emptyUts.getText());
		assertEquals(Token.EOF, emptyUts.LA(1));
		assertThrows(IllegalStateException.class, () -> emptyUts.consume());

		UnbufferedTokenStream roUts = new UnbufferedTokenStream(sourceOf(
			new NonWritableToken(1, 0, "a", 0),
			new NonWritableToken(2, 0, "b", 1),
			new NonWritableToken(Token.EOF, 0, "<EOF>", 2)
		));
		assertEquals("a", roUts.LT(1).getText());
		roUts.consume();
		assertEquals("b", roUts.LT(1).getText());
		assertThrows(IndexOutOfBoundsException.class, () -> roUts.get(0));

		// UnbufferedTokenStream: mark -> consume -> release shifts window (p > 0), seek(current), fill EOF break
		UnbufferedTokenStream shiftUts = new UnbufferedTokenStream(new ListTokenSource(toks.subList(0, 3)), 4);
		int sm = shiftUts.mark();
		shiftUts.consume(); // p == 1 with mark active
		shiftUts.seek(shiftUts.index()); // no-op seek(currentTokenIndex)
		shiftUts.release(sm); // p > 0 & numMarkers == 0 -> System.arraycopy shift!
		assertEquals("t1", shiftUts.LT(1).getText());
		assertEquals(Token.EOF, shiftUts.LA(5)); // fill hits EOF mid-batch
	}

	@Test
	public void testBufferedTokenStreamAndCursorRemainingEdgeBranches() {
		// 1. sync(-1) / syncForLA(-1) assert guards + Integer.MAX_VALUE overflow clamping + syncForLA already-synced
		final BufferedTokenStream bts = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)));
		if (BufferedTokenStream.class.desiredAssertionStatus()) {
			assertThrows(AssertionError.class, () -> bts.sync(-1));
			assertThrows(AssertionError.class, () -> bts.syncForLA(-1));
		}
		org.junit.Assert.assertFalse(bts.sync(Integer.MAX_VALUE)); // needed > Integer.MAX_VALUE clamp
		assertTrue(bts.syncForLA(0));             // already synced -> needed <= 0 returns true
		org.junit.Assert.assertFalse(bts.syncForLA(Integer.MAX_VALUE));

		// getTokens(start, stop, ttype): invalid ttype < EOF, reversed range, miss returning null
		assertThrows(IllegalArgumentException.class, () -> bts.getTokens(0, 1, -2));
		assertNull(bts.getTokens(2, 0, 1));
		assertNull(bts.getTokens(0, 2, 999));

		// getText(Interval) clamping stop >= tokens.size()
		assertEquals("a b", bts.getText(Interval.of(0, 99)));

		// nextTokenOnChannel / previousTokenOnChannel edge paths on fastTokens & swapped ArrayList
		assertEquals(3, bts.nextTokenOnChannel(99, 0)); // i >= size && !sync(i) -> size - 1
		assertEquals(3, bts.nextTokenOnChannel(3, 0));  // EOF hit
		assertEquals(3, bts.nextTokenOnChannel(1, 9));  // scan past hidden to EOF
		assertEquals(3, bts.previousTokenOnChannel(99, 0)); // i >= size -> sync -> size - 1
		assertEquals(3, bts.previousTokenOnChannel(3, 9));  // EOF match
		assertEquals(-1, bts.previousTokenOnChannel(1, 9)); // walk down to -1

		// Swapped ArrayList tokens: filterForChannel (channel == -1 & specific), nextTokenOnChannel, laSlow
		BufferedTokenStream swapped = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(3, 2, "c", 2), ct(4, 0, "b", 3), ct(Token.EOF, 0, "<EOF>", 4)));
		swapped.fill();
		swapped.tokens = new ArrayList<Token>(swapped.fastTokens);
		assertEquals(2, swapped.getHiddenTokensToRight(0).size());
		assertEquals(1, swapped.getHiddenTokensToRight(0, 2).size());
		assertEquals(4, swapped.nextTokenOnChannel(99, 0));
		assertEquals(1, swapped.LA(1));
		swapped.consume();
		assertEquals(2, swapped.LA(1));
		assertEquals(1, swapped.LA(-1)); // cachedLTMinus1 hit & laSlow swapped

		// 2. TokenStreamCursor: appendNextObjectToken discardOff + custom off-channel/EOF, seekFast, laOneSlow, laSlow overflow
		BufferedTokenStream discCustom = new BufferedTokenStream(sourceOf(
			ct(2, 1, " ", 0), new NonWritableToken(2, 1, " ", 1), new NonWritableToken(Token.EOF, 0, "<EOF>", 2)));
		assertEquals(Token.EOF, TokenStreamCursor.appendNextObjectToken(discCustom, discCustom.tokenSource, discCustom.fastTokens, 0, true).getType());

		// seekFast when p == -1, target >= sz clamp, and empty-stream ISE
		BufferedTokenStream seekFresh = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		seekFresh.seek(99); // p == -1 -> syncForLA(0), target >= sz -> clamp
		assertEquals(1, seekFresh.index());

		final BufferedTokenStream seekEmpty = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		seekEmpty.fetchedEOF = true;
		assertThrows(IllegalStateException.class, () -> seekEmpty.seek(0));
		assertThrows(IndexOutOfBoundsException.class, () -> seekEmpty.LA(1));

		// laOneSlow with p >= sz clamp + laSlow idx < 0 NPE + Integer.MAX_VALUE overflow + LT(Integer.MAX_VALUE)
		BufferedTokenStream laEdge = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		laEdge.fill();
		laEdge.p = 99;
		assertEquals(Token.EOF, laEdge.LA(1)); // p >= sz clamp
		laEdge.seek(0);
		assertThrows(NullPointerException.class, () -> laEdge.LA(-5));
		BufferedTokenStream ovStream = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		ovStream.LA(1);
		assertEquals(Token.EOF, ovStream.LA(Integer.MAX_VALUE));
		assertEquals(Token.EOF, ovStream.LT(Integer.MAX_VALUE).getType());

		// BufferedTokenStream consumeSlow with EOF & out-of-range p
		BufferedTokenStream consEdge = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		consEdge.p = 0;
		consEdge.consume(); // lazy sync + advance
		assertEquals(1, consEdge.index());

		// BufferedTokenStream: negative seek, empty syncForLA(MAX), EOF-less nextTokenOnChannel, negative i,
		// swapped previousTokenOnChannel returning -1, and legacy subclass fill/seek/LA/LT/consume
		assertThrows(IllegalArgumentException.class, () -> bts.seek(-1));
		BufferedTokenStream emptySync = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptySync.fetchedEOF = true;
		assertTrue(!emptySync.syncForLA(Integer.MAX_VALUE));
		BufferedTokenStream noEofBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		noEofBts.fastTokens.appendFast(ct(1, 0, "a", 0));
		noEofBts.fetchedEOF = true;
		assertEquals(0, noEofBts.nextTokenOnChannel(0, 99)); // i >= size && !sync(i) inside while loop
		noEofBts.p = 0;
		noEofBts.consume(); // !sync(p + 1) leaves p clamped or triggers else branch
		assertEquals(0, noEofBts.index());
		BufferedTokenStream swapNext = new BufferedTokenStream(sourceOf(ct(2, 1, " ", 0), ct(1, 0, "a", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		swapNext.tokens = new ArrayList<Token>();
		assertEquals(1, swapNext.nextTokenOnChannel(0, 0)); // tokens != fastTokens && startedInRange==false

		BufferedTokenStream swapPrev = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		swapPrev.tokens = new ArrayList<Token>(Collections.<Token>singletonList(ct(1, 0, "a", 0)));
		swapPrev.fetchedEOF = true;
		assertEquals(-1, swapPrev.previousTokenOnChannel(0, 99));

		// Legacy BufferedTokenStream subclass: fill, seekLegacy (empty ISE, clamp, no-op, move), LA(k) legacy
		final BufferedTokenStream legacyEmpty = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override protected int adjustSeekIndex(int i) { return super.adjustSeekIndex(i); }
		};
		legacyEmpty.fetchedEOF = true;
		assertThrows(IllegalStateException.class, () -> legacyEmpty.seek(0));

		BufferedTokenStream legacySub = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return super.adjustSeekIndex(i); }
		};
		legacySub.fill();
		legacySub.seek(99); // clamp target >= newSz
		assertEquals(2, legacySub.index());
		legacySub.seek(2);  // s.p == adjusted early return
		legacySub.seek(0);  // updates p & clears cachedLTMinus1
		assertEquals(1, legacySub.LA(1));
		assertEquals(2, legacySub.LA(2));

		// TokenStreamCursor: laBufferedBase p < 0, overflow target >= Integer.MAX_VALUE with p == 1, fetchBatch discardOff EOF
		BufferedTokenStream laFresh = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		laFresh.LA(1);
		laFresh.consume(); // p == 1
		assertEquals(Token.EOF, laFresh.LA(Integer.MAX_VALUE));
		assertEquals(Token.EOF, laFresh.LT(Integer.MAX_VALUE).getType());
		laFresh.seek(0);
		assertNull(laFresh.LT(-5));

		CommonTokenStream discEof = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 1, " ", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		discEof.setDiscardOffChannelTokens(true);
		assertEquals(2, TokenStreamCursor.fetchBatch(discEof, 4, true));
		assertEquals(Token.EOF, discEof.fastTokens.getFast(1).getType());

		// Remaining BufferedTokenStream & TokenStreamCursor branches:
		// nextTokenOnChannel(-1) (L503/L519), previousTokenOnChannel syncing in-range (L567), fill() non-aligned arms (L732),
		// seekBufferedBase & seekLegacy target < sz (L181/L203), advanceAfterConsume p < 0 / >= sz (L238), laOneCold p < 0 (L265-276)
		if (BufferedTokenStream.class.desiredAssertionStatus()) {
			assertThrows(AssertionError.class, () -> noEofBts.nextTokenOnChannel(-1, 0));
		}
		BufferedTokenStream prevSync = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		assertEquals(1, prevSync.previousTokenOnChannel(1, 0)); // i >= size before sync, i < size after sync (L567)

		BufferedTokenStream fillSwap = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		fillSwap.tokens = new ArrayList<Token>();
		fillSwap.fill(); // tokens != fastTokens (L732)
		BufferedTokenStream fillDone = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		fillDone.fetchedEOF = true;
		fillDone.fill(); // fetchedEOF == true (L732)
		BufferedTokenStream seekInRange = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		seekInRange.LA(1); // buffers sz == 1
		seekInRange.seek(2); // target (2) >= sz (1) -> syncs to sz == 3 -> target (2) < sz (3) (L181 false)
		BufferedTokenStream legInRange = new BufferedTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return super.adjustSeekIndex(i); }
		};
		legInRange.LA(1); // buffers sz == 1
		legInRange.seek(2); // target (2) >= sz (1) -> syncs to newSz == 3 -> target (2) < newSz (3) (L203 false)
		CommonTokenStream oobLa = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		oobLa.fill();
		oobLa.p = 99;
		assertEquals(Token.EOF, oobLa.LA(2)); // L338 i >= list.size -> L341
		final CommonTokenStream emptyLa2 = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyLa2.fetchedEOF = true;
		assertThrows(IndexOutOfBoundsException.class, () -> emptyLa2.LA(2)); // L338 i < 0
		BufferedTokenStream loopSync = new BufferedTokenStream(sourceOf(
			ct(2, 1, " ", 0), ct(1, 0, "a", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		assertEquals(1, loopSync.nextTokenOnChannel(0, 0)); // L513 i >= list.size && !sync(i) == false
		BufferedTokenStream negAdjust = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return -1; }
		};
		negAdjust.p = 0;
		TokenStreamCursor.advanceAfterConsume(negAdjust, ct(1, 0, "a", 0)); // s.p < 0 (L238)
		BufferedTokenStream oobAdjust = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2))) {
			@Override protected int adjustSeekIndex(int i) { return 99; }
		};
		oobAdjust.p = 0;
		TokenStreamCursor.advanceAfterConsume(oobAdjust, ct(1, 0, "a", 0)); // s.p >= tokenCount() (L238)
		final BufferedTokenStream negP = new BufferedTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1)));
		negP.p = -2;
		assertThrows(IndexOutOfBoundsException.class, () -> negP.LA(1)); // L265-276

		// UnbufferedTokenStream: mark() prevents buffer flush (L151), LA(2)->consume hits p != n-1 (L151), getText spanning EOF (L308-309)
		UnbufferedTokenStream uts = new UnbufferedTokenStream(sourceOf(
			ct(1, 0, "x", 0), ct(2, 0, "y", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		int mk = uts.mark();
		uts.consume();
		uts.consume();
		assertEquals("xy", uts.getText(Interval.of(0, 2)));
		uts.release(mk);
		UnbufferedTokenStream uts2 = new UnbufferedTokenStream(sourceOf(
			ct(1, 0, "x", 0), ct(2, 0, "y", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		assertEquals(2, uts2.LA(2)); // fills n == 2 while p == 0
		uts2.consume(); // p != n - 1
		assertEquals(2, uts2.LA(1));
	}
}
