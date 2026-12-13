/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link BufferedTokenStream} ({@code tokenCount}, {@code tokenAt},
 * {@code laOneSlow}/{@code ltOneSlow}, bounds guards, custom backing lists) and
 * {@link CommonTokenStream} ({@code nextOnChannel}, {@code fetchNextOnChannel},
 * {@code ltForwardFast}, {@code seek}, {@code consume}, {@code LB} override guard).
 */
public class TestBufferedAndCommonTokenStreamFastPaths {

	private static CommonToken tok(int type, int channel, String text) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		return t;
	}

	private static TokenSource sourceOf(final Token... toks) {
		return new TokenSource() {
			int i = 0;
			@Override
			public Token nextToken() {
				return i < toks.length ? toks[i++] : tok(Token.EOF, 0, "<EOF>");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "mock"; }
			@Override public void setTokenFactory(TokenFactory factory) {}
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
	}

	private static final class ReadOnlyToken implements Token {
		final int type;
		final int channel;
		final String text;
		ReadOnlyToken(int type, int channel, String text) {
			this.type = type; this.channel = channel; this.text = text;
		}
		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return -1; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	private static final class CustomWritableToken extends CommonToken {
		CustomWritableToken(int type, int channel, String text) {
			super(type, text);
			setChannel(channel);
		}
	}

	@Test
	public void testBufferedTokenStreamAccessorsBoundsAndCustomList() {
		BufferedTokenStream bts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "ws"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		assertEquals(1, bts.LA(1));
		bts.clearCachedLT1();
		assertEquals(1, bts.LA(1));
		bts.clearCachedLT1();
		assertEquals("a", bts.LT(1).getText());
		assertNull(bts.LT(0));
		bts.consume();
		assertEquals("a", bts.LT(-1).getText());
		assertEquals(Token.EOF, bts.LT(Integer.MAX_VALUE).getType());

		bts.seek(99);
		bts.clearCachedLT1();
		assertEquals(Token.EOF, bts.LT(1).getType());
		try { bts.consume(); fail("Expected IllegalStateException"); } catch (IllegalStateException expected) {}

		// Subclass overriding LB(1) must not be bypassed by cachedLTMinus1
		final boolean[] lbCalled = new boolean[1];
		BufferedTokenStream subBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			@Override protected Token LB(int k) { lbCalled[0] = true; return super.LB(k); }
		};
		subBts.LT(1);
		subBts.consume();
		assertEquals("a", subBts.LT(-1).getText());
		assertTrue(lbCalled[0]);

		// Subclass replacing tokens with custom ArrayList exercises tokenCount()/tokenAt() fallback
		BufferedTokenStream customListStream = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, customListStream.LA(1));
		customListStream.consume();
		assertEquals(2, customListStream.nextTokenOnChannel(1, 0));
		assertEquals(3, customListStream.LA(2));
		customListStream.seek(50);
		customListStream.clearCachedLT1();
		assertEquals(Token.EOF, customListStream.LA(1));
		customListStream.clearCachedLT1();
		assertEquals(Token.EOF, customListStream.LT(1).getType());
		assertEquals(customListStream.size() - 1, customListStream.nextTokenOnChannel(999, 0));

		// Negative index rejected in nextTokenOnChannel
		try {
			bts.nextTokenOnChannel(-1, 0);
			fail("Expected AssertionError or IndexOutOfBoundsException");
		}
		catch (AssertionError expected) {}
		catch (IndexOutOfBoundsException expected) {}

		// LB when tokens externally shortened throws IOOBE
		BufferedTokenStream shortStream = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(3, 0, "c"), tok(Token.EOF, 0, "<EOF>")
		));
		shortStream.fill();
		shortStream.seek(2);
		shortStream.getTokens().clear();
		try { shortStream.LB(1); fail(); } catch (IndexOutOfBoundsException expected) {}
	}

	@Test
	public void testCommonTokenStreamSeekConsumeLtForwardFastAndLbGuard() {
		CommonTokenStream cts = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"),
			new CustomWritableToken(2, 0, "w1"),
			new ReadOnlyToken(3, 1, "rh2"),
			new ReadOnlyToken(4, 0, "r3"),
			tok(5, 0, "c4"),
			new ReadOnlyToken(Token.EOF, 0, "<EOF>")
		));
		assertEquals("w1", cts.LT(1).getText());
		assertEquals("r3", cts.LT(2).getText());
		assertEquals("c4", cts.LT(3).getText());
		assertEquals(Token.EOF, cts.LT(4).getType());
		assertEquals(Token.EOF, cts.LT(10).getType());

		cts.clearCachedLT1();
		cts.seek(cts.index());
		assertEquals("w1", cts.LT(1).getText());
		cts.seek(4);
		assertEquals("c4", cts.LT(1).getText());
		cts.seek(0);
		assertEquals(1, cts.index());

		// Streaming consume() fused frontier fetch across custom token types
		CommonTokenStream stream2 = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"),
			new CustomWritableToken(2, 1, "h"),
			new ReadOnlyToken(3, 0, "b"),
			new CustomWritableToken(Token.EOF, 0, "<EOF>")
		));
		assertEquals("a", stream2.LT(1).getText());
		stream2.consume();
		assertEquals("b", stream2.LT(1).getText());
		assertEquals("a", stream2.LT(-1).getText());
		stream2.consume();
		assertEquals(Token.EOF, stream2.LT(1).getType());
		try { stream2.consume(); fail(); } catch (IllegalStateException expected) {}

		// Subclass overriding LB(1)
		final boolean[] subLb = new boolean[1];
		CommonTokenStream subCts = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			@Override protected Token LB(int k) { subLb[0] = true; return super.LB(k); }
		};
		subCts.LT(1);
		subCts.consume();
		assertEquals("a", subCts.LT(-1).getText());
		assertTrue(subLb[0]);

		// Truncated stream seek throws
		CommonTokenStream trunc = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		trunc.fill();
		trunc.seek(1);
		trunc.getTokens().clear();
		try { trunc.seek(1); fail(); } catch (IllegalStateException expected) {}
	}

	@Test
	public void testCommonTokenStreamNextOnChannelAllEdgeCases() {
		// 1. Uninitialized stream: afterIndex == -1 fetches first on-channel token without mutating p/cachedLT1
		CommonTokenStream cts = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"),
			tok(2, 0, "a1"),
			new CustomWritableToken(3, 1, "h2"),
			new ReadOnlyToken(4, 0, "b3"),
			tok(5, 0, "c4"),
			tok(Token.EOF, 0, "<EOF>")
		));
		assertEquals(-1, cts.index());
		assertNull(cts.cachedLT1);

		Token first = cts.nextOnChannel(-1);
		assertEquals("a1", first.getText());
		assertEquals(-1, cts.index());
		assertNull(cts.cachedLT1);

		// Frontier fetch from afterIndex == 1 skips hidden h2 -> returns b3 (index 3)
		Token second = cts.nextOnChannel(1);
		assertEquals("b3", second.getText());
		assertEquals(-1, cts.index());

		// Frontier fetch with afterIndex > current buffer size (afterIndex == 3 -> c4; afterIndex == 4 -> EOF)
		assertEquals("c4", cts.nextOnChannel(3).getText());
		// Skip ahead past unbuffered frontier (e.g. afterIndex == 10 before EOF fetched -> returns EOF!)
		CommonTokenStream farAhead = new CommonTokenStream(sourceOf(
			tok(1, 0, "x0"), tok(2, 0, "x1"), tok(Token.EOF, 0, "<EOF>")
		));
		assertEquals(Token.EOF, farAhead.nextOnChannel(10).getType());
		assertEquals(-1, farAhead.index());

		// Buffered hidden-skip & buffered adjacent hit
		assertEquals("a1", cts.nextOnChannel(-1).getText());
		assertEquals("b3", cts.nextOnChannel(1).getText());
		assertEquals("c4", cts.nextOnChannel(3).getText());
		assertEquals(Token.EOF, cts.nextOnChannel(4).getType());

		// Already fetchedEOF: index at or past EOF clamps to EOF, including Integer.MAX_VALUE
		assertEquals(Token.EOF, cts.nextOnChannel(5).getType());
		assertEquals(Token.EOF, cts.nextOnChannel(999).getType());
		assertEquals(Token.EOF, cts.nextOnChannel(Integer.MAX_VALUE).getType());

		// Invalid negative index (< -1) throws IllegalArgumentException
		try {
			cts.nextOnChannel(-2);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}
		try {
			cts.nextOnChannel(Integer.MIN_VALUE);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}

		// Verify nextOnChannel preserves p, cachedLT1, and cachedLTMinus1 across lookahead
		cts.LT(1);
		cts.consume(); // p now at b3, cachedLTMinus1 == a1
		Token savedLt1 = cts.cachedLT1;
		Token savedPrev = cts.cachedLTMinus1;
		int savedP = cts.index();
		assertEquals("c4", cts.nextOnChannel(savedP).getText());
		assertEquals(savedP, cts.index());
		assertSame(savedLt1, cts.cachedLT1);
		assertSame(savedPrev, cts.cachedLTMinus1);

		// Subclass / custom backing list fallback preserves p & cachedLT1 (does NOT call lazyInit())
		CommonTokenStream subStream = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(3, 0, "b2"), tok(Token.EOF, 0, "<EOF>")
		)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(-1, subStream.index());
		assertEquals("a1", subStream.nextOnChannel(-1).getText());
		assertEquals(-1, subStream.index());
		assertNull(subStream.cachedLT1);
		assertEquals("b2", subStream.nextOnChannel(1).getText());
		assertEquals(Token.EOF, subStream.nextOnChannel(Integer.MAX_VALUE).getType());

		// Cover buffered multi-hidden-skip inside CommonTokenStream.nextOnChannel (lines 312-317) + LB(2) (line 216)
		CommonTokenStream bufferedHidden = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"),
			tok(2, 1, "h1"),
			tok(3, 1, "h2"),
			tok(4, 0, "b3"),
			tok(5, 0, "c4"),
			tok(Token.EOF, 0, "<EOF>")
		));
		bufferedHidden.fill();
		// Already filled -> nextOnChannel(0) scans buffered h1, h2 -> returns b3!
		assertEquals("b3", bufferedHidden.nextOnChannel(0).getText());
		bufferedHidden.seek(4); // c4
		assertEquals("a0", bufferedHidden.LT(-2).getText()); // LB(2) -> line 216!

		// Cover BufferedTokenStream lines 205 (same-index seek with cachedLT1==null), 436 (ltOneSlow p>=sz),
		// 448 (ltOneSlow fallback when sz==0 / subclass), 646 (nextTokenOnChannel when !sync(i)), and CommonTokenStream:216
		BufferedTokenStream btsEdge = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		btsEdge.fill();
		btsEdge.seek(1);
		btsEdge.clearCachedLT1();
		btsEdge.seek(1); // p == adjusted && cachedLT1 == null -> populates cachedLT1 (line 205)
		assertEquals("b", btsEdge.LT(1).getText());
		btsEdge.p = 50;
		btsEdge.clearCachedLT1();
		assertEquals(Token.EOF, btsEdge.LT(1).getType()); // line 436: ltOneSlow clamps p >= sz
		assertEquals(2, btsEdge.nextTokenOnChannel(50, 0)); // line 646: !sync(50) -> tokenCount() - 1

		// Subclass CommonTokenStream calling LT(2) bypasses ltForwardFast and hits CommonTokenStream line 216
		CommonTokenStream subLt2 = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 1, "h1"), tok(3, 0, "b2"), tok(Token.EOF, 0, "<EOF>")
		)) {
			// anonymous subclass -> getClass() != CommonTokenStream.class
		};
		assertEquals("b2", subLt2.LT(2).getText());

		// Regression: nextOnChannel(Integer.MAX_VALUE) and nextOnChannel(Integer.MAX_VALUE - 1) on
		// uninitialized base and subclass streams must NOT overflow sync() and must NOT mutate p/cachedLT1!
		CommonTokenStream uninitBase = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(Token.EOF, 0, "<EOF>")
		));
		assertEquals(Token.EOF, uninitBase.nextOnChannel(Integer.MAX_VALUE).getType());
		assertEquals(-1, uninitBase.index());
		assertNull(uninitBase.cachedLT1);

		CommonTokenStream uninitSub = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(Token.EOF, 0, "<EOF>")
		)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(Token.EOF, uninitSub.nextOnChannel(Integer.MAX_VALUE - 1).getType());
		assertEquals(-1, uninitSub.index());
		assertNull(uninitSub.cachedLT1);
		assertEquals(Token.EOF, uninitSub.nextOnChannel(Integer.MAX_VALUE).getType());
		assertEquals(-1, uninitSub.index());
		assertNull(uninitSub.cachedLT1);
	}

	@Test
	public void testLaSubclassOverrideGuardAndBoundaryEdgeCases() {
		// 1. CommonTokenStream subclass overriding LT(int) must NOT be bypassed by laOneSlow/laSlow
		final int[] subCtsLtCalls = new int[1];
		CommonTokenStream subCts = new CommonTokenStream(sourceOf(
			tok(1, 1, "h"), tok(2, 0, "a"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			@Override
			public Token LT(int k) {
				subCtsLtCalls[0]++;
				return super.LT(k);
			}
		};
		assertEquals(2, subCts.LA(1));
		assertEquals(3, subCts.LA(2));
		assertTrue("CommonTokenStream subclass LT override must be invoked by LA", subCtsLtCalls[0] >= 2);

		// 2. BufferedTokenStream subclass overriding LT(int) must NOT be bypassed by laOneSlow/laSlow
		final int[] subBtsLtCalls = new int[1];
		BufferedTokenStream subBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			@Override
			public Token LT(int k) {
				subBtsLtCalls[0]++;
				return super.LT(k);
			}
		};
		assertEquals(1, subBts.LA(1));
		assertEquals(2, subBts.LA(2));
		assertTrue("BufferedTokenStream subclass LT override must be invoked by LA", subBtsLtCalls[0] >= 2);

		// 3. LA(0) and LA(Integer.MIN_VALUE) preserve NullPointerException parity on both streams
		CommonTokenStream cts = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		try { cts.LA(0); fail("Expected NPE on CommonTokenStream.LA(0)"); } catch (NullPointerException expected) {}
		try { cts.LA(Integer.MIN_VALUE); fail("Expected NPE on CommonTokenStream.LA(MIN_VALUE)"); } catch (NullPointerException expected) {}
		try { cts.LA(-5); fail("Expected NPE on CommonTokenStream.LA(-5)"); } catch (NullPointerException expected) {}

		BufferedTokenStream bts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		try { bts.LA(0); fail("Expected NPE on BufferedTokenStream.LA(0)"); } catch (NullPointerException expected) {}
		try { bts.LA(-1); fail("Expected NPE on BufferedTokenStream.LA(-1) at index 0"); } catch (NullPointerException expected) {}

		// 4. Unfilled-cachedLT1 consumeNonEOF over already-buffered off-channel tokens
		cts.fill();
		cts.seek(0);
		assertNull(cts.cachedLT1);
		Token first = cts.get(0);
		cts.consumeNonEOF(first);
		assertEquals("b", cts.cachedLT1.getText());
		assertSame(first, cts.LT(-1));
		assertEquals(1, cts.LA(-1));

		// 5. Uninitialized base CommonTokenStream 0-arg consume() on EOF throws IllegalStateException
		CommonTokenStream eofOnly = new CommonTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		try {
			eofOnly.consume();
			fail("Expected IllegalStateException consuming EOF");
		}
		catch (IllegalStateException expected) {
		}

		// 6. Uncached consume() after seek to EOF throws IllegalStateException
		cts.seek(3);
		assertNull(cts.cachedLT1);
		try {
			cts.consume();
			fail("Expected IllegalStateException consuming uncached EOF");
		}
		catch (IllegalStateException expected) {
		}

		// 7. consumeNonEOF fallback when caller passes a mismatched token while cachedLT1 == null
		cts.seek(0);
		assertNull(cts.cachedLT1);
		cts.consumeNonEOF(tok(99, 0, "wrong"));
		assertEquals("b", cts.cachedLT1.getText());

		// 8. MAJOR-5 consistency: LA(1) == LT(1).getType() before & after LT(1) when p is mutated to HIDDEN
		CommonTokenStream mutCts = new CommonTokenStream(sourceOf(
			tok(10, 0, "first"), tok(20, 1, "hid"), tok(30, 0, "second"), tok(Token.EOF, 0, "<EOF>")
		));
		mutCts.fill();
		mutCts.seek(0);
		assertNull(mutCts.cachedLT1);
		((WritableToken) mutCts.get(0)).setChannel(Token.HIDDEN_CHANNEL);
		assertEquals(10, mutCts.LA(1));
		assertEquals(10, mutCts.LT(1).getType());
		assertEquals(10, mutCts.LA(1));
		mutCts.clearCachedLT1();
		assertEquals(10, mutCts.LA(1));
		mutCts.seek(0); // seek re-aligns p past hidden slot 0 & 1 to slot 2
		assertEquals(2, mutCts.index());
		assertEquals(30, mutCts.LA(1));
		assertEquals(30, mutCts.LT(1).getType());

		// 9. laOneCommonCold & laOneCold direct out-of-range p clamping
		CommonTokenStream clampCts = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		clampCts.p = 99;
		assertEquals(Token.EOF, clampCts.LA(1));

		BufferedTokenStream clampBts = new BufferedTokenStream(sourceOf(tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")));
		clampBts.p = 99;
		assertEquals(Token.EOF, clampBts.LA(1));

		// 10. BufferedTokenStream: LA(Integer.MAX_VALUE) on fresh stream, cachedLTMinus1 LA(-1), syncForLA buffered, empty seek
		BufferedTokenStream freshBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		assertEquals(Token.EOF, freshBts.LA(Integer.MAX_VALUE));
		assertTrue(freshBts.syncForLA(1));
		freshBts.seek(0);
		freshBts.consume();
		assertEquals(1, freshBts.LA(-1)); // hits cachedLTMinus1 fast path
		try { freshBts.LA(-5); fail("Expected NPE on BufferedTokenStream.LA(-5)"); } catch (NullPointerException expected) {}

		BufferedTokenStream emptyBts = new BufferedTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		emptyBts.fill();
		emptyBts.tokens.clear();
		try {
			emptyBts.seek(0);
			fail("Expected IllegalStateException on empty BufferedTokenStream seek");
		}
		catch (IllegalStateException expected) {
		}

		// 11. BufferedTokenStream custom tokens list filterForChannel (channel == -1 and explicit channel)
		BufferedTokenStream customListBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h1"), tok(3, 2, "h2"), tok(4, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		customListBts.fill();
		List<Token> allHidden = customListBts.getHiddenTokensToRight(0);
		assertEquals(2, allHidden.size());
		List<Token> ch2Hidden = customListBts.getHiddenTokensToRight(0, 2);
		assertEquals(1, ch2Hidden.size());
		assertEquals("h2", ch2Hidden.get(0).getText());

		// 12. CommonTokenStream appendNextNonPackedToken with non-CommonToken WritableToken & discardOffChannelTokens=true
		class CustomWritableToken extends CommonToken {
			CustomWritableToken(int type, int channel, String text) {
				super(type, text);
				setChannel(channel);
			}
		}
		List<Token> customToks = new ArrayList<Token>();
		customToks.add(new CustomWritableToken(1, Token.HIDDEN_CHANNEL, "skip1"));
		customToks.add(new CustomWritableToken(2, Token.DEFAULT_CHANNEL, "keep1"));
		customToks.add(new CustomWritableToken(3, Token.HIDDEN_CHANNEL, "skip2"));
		customToks.add(new CustomWritableToken(4, Token.DEFAULT_CHANNEL, "keep2"));
		customToks.add(new CustomWritableToken(Token.EOF, Token.DEFAULT_CHANNEL, "<EOF>"));
		CommonTokenStream discardCustom = new CommonTokenStream(new ListTokenSource(customToks));
		discardCustom.setDiscardOffChannelTokens(true);
		assertEquals(2, discardCustom.LA(1));
		assertEquals(4, discardCustom.LA(2));
		assertEquals(Token.EOF, discardCustom.LA(3));
		assertEquals(3, discardCustom.size());
		assertEquals(0, discardCustom.get(0).getTokenIndex());
		assertEquals(1, discardCustom.get(1).getTokenIndex());
	}

	@Test
	public void testBaseStreamsWithSwappedTokensListAndBoundaryBranches() {
		// 1. Exact base CommonTokenStream with protected tokens swapped to ArrayList (isBaseStream == true && tokens != fastTokens)
		CommonTokenStream swappedCts = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(3, 0, "b2"), tok(Token.EOF, 0, "<EOF>")
		));
		swappedCts.tokens = new ArrayList<Token>();
		assertEquals(2, swappedCts.LA(1));        // setup + laOneCommonCold tokens != fastTokens
		assertEquals(3, swappedCts.LA(2));        // laSlow tokens != fastTokens
		swappedCts.clearCachedLT1();
		assertEquals(2, swappedCts.LA(1));        // laOneSlow tokens != fastTokens
		assertEquals("a1", swappedCts.LT(1).getText());
		swappedCts.seek(2);                       // seek tokens != fastTokens
		assertEquals("b2", swappedCts.LT(1).getText());
		swappedCts.seek(1);
		swappedCts.consume();                     // consume tokens != fastTokens
		assertEquals("b2", swappedCts.LT(1).getText());
		assertEquals("b2", swappedCts.nextOnChannel(1).getText()); // nextOnChannel & nextOnChannelSlow tokens != fastTokens
		assertEquals(Token.EOF, swappedCts.nextOnChannel(2).getType());
		assertEquals(3, swappedCts.getNumberOfOnChannelTokens());  // getNumberOfOnChannelTokens tokens != fastTokens

		// ltOneCommonCold with tokens != fastTokens (p == -1)
		CommonTokenStream swappedCtsLt = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")
		));
		swappedCtsLt.tokens = new ArrayList<Token>();
		assertEquals("a", swappedCtsLt.LT(1).getText());

		// advanceNonEOF & advanceNonEOFBuffered with tokens != fastTokens (cachedLT1 == current while tokens swapped!)
		CommonTokenStream swappedAdvance = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		Token curA = swappedAdvance.LT(1);
		swappedAdvance.tokens = new ArrayList<Token>(swappedAdvance.fastTokens);
		swappedAdvance.consumeNonEOF(curA);
		assertEquals("b", swappedAdvance.LT(1).getText());

		// 2. Exact base BufferedTokenStream with protected tokens swapped to ArrayList (isBaseBufferedStream == true && tokens != fastTokens)
		BufferedTokenStream swappedBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		swappedBts.tokens = new ArrayList<Token>();
		assertEquals(1, swappedBts.LA(1));        // laOneCold tokens != fastTokens
		assertEquals(2, swappedBts.LA(2));        // laSlow tokens != fastTokens
		swappedBts.clearCachedLT1();
		assertEquals(1, swappedBts.LA(1));        // laOneSlow tokens != fastTokens
		swappedBts.seek(2);                       // seek tokens != fastTokens
		assertEquals(3, swappedBts.LA(1));
		assertEquals(1, swappedBts.fetchForLA(1));
		assertEquals(2, swappedBts.previousTokenOnChannel(2, 0)); // previousTokenOnChannel tokens != fastTokens

		// 3. CommonTokenStream setup() branches: fastTokens.size > 0, and size == 0 && fetchedEOF == true
		CommonTokenStream prefetched = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")
		));
		prefetched.fetch(1);
		prefetched.setup(); // fastTokens.size != 0 -> super.setup()
		assertEquals(0, prefetched.index());

		CommonTokenStream emptyEofSetup = new CommonTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		emptyEofSetup.fetchedEOF = true;
		try { emptyEofSetup.setup(); } catch (IndexOutOfBoundsException expected) {}

		// 4. EOF token on HIDDEN channel: seek(), consumeUncached(), advanceNonEOFBuffered(), consumeBufferedOffChannel(), scanBufferedOnChannelIndex()
		CommonTokenStream hiddenEofSeek = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h"), tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		hiddenEofSeek.fill();
		hiddenEofSeek.seek(2); // L185: channelAtFast(2) != channel && typeAtFast(2) == EOF
		assertEquals(2, hiddenEofSeek.index());
		assertNull(hiddenEofSeek.cachedLT1);
		try {
			hiddenEofSeek.consume(); // L222: consumeUncached() on EOF with HIDDEN channel -> rejectConsumeEof
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}
		hiddenEofSeek.seek(0);
		hiddenEofSeek.LT(1);
		hiddenEofSeek.consume(); // L320: non-packed consumeBufferedOffChannel hits EOF on HIDDEN channel
		assertEquals(Token.EOF, hiddenEofSeek.LT(1).getType());

		CommonTokenStream hiddenEofAdjacent = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		hiddenEofAdjacent.fill();
		hiddenEofAdjacent.LT(1);
		hiddenEofAdjacent.consume(); // L274: buffered adjacent object EOF on HIDDEN channel
		assertEquals(Token.EOF, hiddenEofAdjacent.LT(1).getType());

		CommonTokenStream hiddenEofScan = new CommonTokenStream(sourceOf(
			tok(1, 1, "h"), tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		hiddenEofScan.fill();
		assertEquals(Token.EOF, hiddenEofScan.LA(1)); // L368: scanBufferedOnChannelIndex hits EOF on HIDDEN channel

		// 5. consumeUncached() fallback arms: p < 0, p >= list.size, and p at off-channel non-EOF
		CommonTokenStream uncEmpty = new CommonTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		uncEmpty.fetchedEOF = true; // p == -1 -> nextOnChannelIndexForLA(0) returns -1 -> p < 0
		try { uncEmpty.consume(); fail("Expected exception"); } catch (AssertionError expected) {} catch (RuntimeException expected) {}

		CommonTokenStream uncOob = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		uncOob.fill();
		uncOob.p = 99;
		uncOob.clearCachedLT1();
		try { uncOob.consume(); fail("Expected IllegalStateException"); } catch (IllegalStateException expected) {}

		CommonTokenStream uncOff = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(Token.EOF, 0, "<EOF>")
		));
		uncOff.fill();
		uncOff.p = 0; // off-channel non-EOF!
		uncOff.clearCachedLT1();
		uncOff.consume(); // falls through L222 to super.consume()
		assertEquals("a1", uncOff.LT(1).getText());

		// 6. consumeNonEOF() on subclass with cachedLT1 == current (L238) and all consumeNonEOFSlow arms (L246-250)
		CommonTokenStream subCts = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) { };
		Token subFirst = subCts.LT(1);
		subCts.consumeNonEOF(subFirst); // L238: cachedLT1 == current && !isBaseStream -> consumeNonEOFSlow (!isBaseStream)
		assertEquals("b", subCts.LT(1).getText());

		CommonTokenStream slowCts = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 0, "a1"), tok(3, 0, "b2"), tok(Token.EOF, 0, "<EOF>")
		));
		slowCts.fill();
		// tokens != fastTokens
		CommonTokenStream slowSwap = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")));
		slowSwap.tokens = new ArrayList<Token>();
		slowSwap.fill();
		slowSwap.p = 0;
		slowSwap.consumeNonEOF(slowSwap.tokens.get(0));
		assertEquals("b", slowSwap.LT(1).getText());
		// cachedLT1 != null (passing mismatched token)
		slowCts.seek(1);
		slowCts.LT(1);
		slowCts.consumeNonEOF(tok(99, 0, "other"));
		assertEquals("b2", slowCts.LT(1).getText());
		// cachedLT1 == null && p < 0
		CommonTokenStream slowNegP = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")));
		slowNegP.consumeNonEOF(tok(1, 0, "a"));
		assertEquals("b", slowNegP.LT(1).getText());
		// cachedLT1 == null && p >= fastTokens.size
		CommonTokenStream slowBigP = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		slowBigP.fill();
		slowBigP.p = 50;
		slowBigP.clearCachedLT1();
		try { slowBigP.consumeNonEOF(tok(1, 0, "a")); fail(); } catch (IllegalStateException expected) {}
		// getExistingObject(p) == current && current.getChannel() != channel
		slowCts.p = 0; // h0 (HIDDEN)
		slowCts.clearCachedLT1();
		slowCts.consumeNonEOF(slowCts.get(0));
		assertEquals("a1", slowCts.LT(1).getText());
		// getExistingObject(p) == current && current.getChannel() == channel && current.getType() == EOF
		slowCts.seek(3);
		slowCts.clearCachedLT1();
		try {
			slowCts.consumeNonEOF(slowCts.get(3));
			fail("Expected IllegalStateException on EOF consumeNonEOF");
		}
		catch (IllegalStateException expected) {
		}

		// 7. advanceNonEOF/advanceNonEOFBuffered with next == list.size && fetchedEOF == true (no EOF token at end)
		CommonTokenStream noEofBuf = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")));
		noEofBuf.fetch(1);
		noEofBuf.fetchedEOF = true;
		assertEquals("a", noEofBuf.LT(1).getText());
		noEofBuf.consume(); // next == 1 == list.size && fetchedEOF == true -> advanceNonEOFBuffered -> super.consume()
		assertNull(noEofBuf.cachedLT1);

		// 8. consumeBufferedOffChannel with j >= sz (off-channel token at very end of buffer, !fetchedEOF)
		CommonTokenStream tailOff = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 1, "h"), tok(3, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		tailOff.fetch(2); // [a, h], !fetchedEOF
		assertEquals("a", tailOff.LT(1).getText());
		tailOff.consume(); // next=1 (h), j=2 == sz -> skips if (j < sz), fetches frontier b!
		assertEquals("b", tailOff.LT(1).getText());

		// 9. scanBufferedOnChannelIndex across CHUNK_SIZE (> 256 hidden tokens) + exhausting buffer without finding on-channel
		Token[] manyHidden = new Token[305];
		for (int i = 0; i < 300; i++) {
			manyHidden[i] = tok(1, Token.HIDDEN_CHANNEL, "h" + i);
		}
		manyHidden[300] = tok(2, Token.DEFAULT_CHANNEL, "hit");
		manyHidden[301] = tok(Token.EOF, Token.DEFAULT_CHANNEL, "<EOF>");
		for (int i = 302; i < manyHidden.length; i++) {
			manyHidden[i] = tok(Token.EOF, Token.DEFAULT_CHANNEL, "<EOF>");
		}
		CommonTokenStream chunkScan = new CommonTokenStream(sourceOf(manyHidden));
		chunkScan.fetch(290); // 290 hidden tokens buffered (> CHUNK_SIZE=256), !fetchedEOF
		assertEquals(2, chunkScan.LA(1)); // scans across chunk boundary, exhausts 290 buffered hidden, fetches frontier to 300!

		// 10. ltOneCommonCold, laOneCommonCold, laSlow, lbIndexForLA, fetchNextOnChannelIndexForLA, nextOnChannelSlow edge branches
		CommonTokenStream ltColdPre = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		ltColdPre.fetch(1);
		assertEquals("a", ltColdPre.LT(1).getText()); // p == -1 && fastTokens.size != 0

		CommonTokenStream emptyFetched = new CommonTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		emptyFetched.fetchedEOF = true;
		try { emptyFetched.LT(1); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}
		try { emptyFetched.LA(1); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}
		try { emptyFetched.LA(2); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}
		emptyFetched.p = 5;
		try { emptyFetched.LA(1); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}
		try { emptyFetched.LA(2); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}

		CommonTokenStream negPLa1 = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		negPLa1.p = -2;
		try { negPLa1.LA(1); fail(); } catch (AssertionError expected) {} catch (IndexOutOfBoundsException expected) {}

		// lbIndexForLA exiting while (n <= k && i > 0) because i <= 0 while n <= k
		CommonTokenStream lbExit = new CommonTokenStream(sourceOf(
			tok(1, 1, "h0"), tok(2, 1, "h1"), tok(3, 0, "a2"), tok(Token.EOF, 0, "<EOF>")
		));
		lbExit.fill();
		lbExit.seek(2);
		try { lbExit.LA(-2); fail("Expected NPE when no on-channel token behind index 2"); } catch (NullPointerException expected) {}

		// fetchNextOnChannelIndexForLA non-packed with startIdx > 0 (idx < startIdx)
		CommonTokenStream seekUninit = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 0, "a1"), tok(3, 1, "h2"), tok(4, 0, "a3"), tok(Token.EOF, 0, "<EOF>")
		));
		seekUninit.seek(2); // syncForLA(2), then nextOnChannelIndexForLA(2) -> idx=2 is hidden, fetches a3
		assertEquals(3, seekUninit.index());
		CommonTokenStream seekFar = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 0, "a1"), tok(3, 1, "h2"), tok(4, 0, "a3"), tok(Token.EOF, 0, "<EOF>")
		));
		seekFar.fetch(1);
		assertEquals("a3", seekFar.nextOnChannel(2).getText()); // fetchNextOnChannel non-packed: idx <= afterIndex, hidden, then on-channel

		// nextOnChannelSlow with sz > afterIndex (off-channel at next == sz - 1, !fetchedEOF -> frontier fetch)
		CommonTokenStream slowFrontier = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 1, "h1"), tok(3, 0, "b2"), tok(Token.EOF, 0, "<EOF>")
		));
		slowFrontier.fetch(2); // [a0, h1], !fetchedEOF
		assertEquals("b2", slowFrontier.nextOnChannel(0).getText()); // next=1 < sz=2, h1 off-channel -> nextOnChannelSlow with sz > afterIndex!

		// nextOnChannel(Integer.MAX_VALUE) when subclass fetch() returns 0 while !fetchedEOF
		CommonTokenStream zeroFetchSub = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(Token.EOF, 0, "<EOF>")
		)) {
			@Override protected int fetch(int n) { return 0; }
		};
		zeroFetchSub.fastTokens.appendFast(tok(1, 0, "a0"));
		assertEquals("a0", zeroFetchSub.nextOnChannel(Integer.MAX_VALUE).getText());

		// getNumberOfOnChannelTokens exiting loop without seeing EOF token
		CommonTokenStream noEofCount = new CommonTokenStream(sourceOf(tok(1, 0, "a0"), tok(Token.EOF, 0, "<EOF>")));
		noEofCount.fetch(1);
		noEofCount.fetchedEOF = true;
		assertEquals(1, noEofCount.getNumberOfOnChannelTokens());
	}

	@Test
	public void testBufferedTokenStreamExhaustiveBranchCoverage() {
		// 1. syncForLA(-1) assertion (when -ea) & syncForLA(Integer.MAX_VALUE) clamping needed > Integer.MAX_VALUE
		BufferedTokenStream btsSync = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		if (BufferedTokenStream.class.desiredAssertionStatus()) {
			try {
				btsSync.syncForLA(-1);
				fail("Expected AssertionError for syncForLA(-1)");
			}
			catch (AssertionError expected) {
			}
		}
		assertFalse(btsSync.syncForLA(Integer.MAX_VALUE)); // needed == 2^31 > Integer.MAX_VALUE -> clamps want to MAX_VALUE
		assertEquals(3, btsSync.size());

		// 2. fetch() with discardOff == true (via CommonTokenStream) on non-direct-packed CommonToken, CustomWritableToken, and ReadOnlyToken
		CommonTokenStream discardFetch = new CommonTokenStream(sourceOf(
			tok(1, Token.HIDDEN_CHANNEL, "hCommon"),
			tok(2, Token.DEFAULT_CHANNEL, "kCommon"),
			new CustomWritableToken(3, Token.HIDDEN_CHANNEL, "hWrite"),
			new CustomWritableToken(4, Token.DEFAULT_CHANNEL, "kWrite"),
			new ReadOnlyToken(5, Token.HIDDEN_CHANNEL, "hRo"),
			new ReadOnlyToken(6, Token.DEFAULT_CHANNEL, "kRo"),
			new ReadOnlyToken(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		discardFetch.setDiscardOffChannelTokens(true);
		discardFetch.fill(); // invokes BufferedTokenStream.fetch(1000) directly!
		assertEquals(4, discardFetch.size());
		assertEquals("kCommon", discardFetch.get(0).getText());
		assertEquals("kWrite", discardFetch.get(1).getText());
		assertEquals("kRo", discardFetch.get(2).getText());
		assertEquals(Token.EOF, discardFetch.get(3).getType());

		// Also fetch() with CommonToken EOF when discardOff == true
		CommonTokenStream discardCommonEof = new CommonTokenStream(sourceOf(
			tok(1, Token.HIDDEN_CHANNEL, "h"),
			tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		discardCommonEof.setDiscardOffChannelTokens(true);
		discardCommonEof.fill();
		assertEquals(1, discardCommonEof.size());
		assertEquals(Token.EOF, discardCommonEof.get(0).getType());

		// 3. laOneCold & laSlow: empty fetchedEOF, p = -2, p = -5, p = 10 + LA(-1), p = 1 + LA(Integer.MAX_VALUE)
		BufferedTokenStream emptyBts = new BufferedTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		emptyBts.fetchedEOF = true;
		try { emptyBts.LA(1); fail(); } catch (IndexOutOfBoundsException expected) {}
		emptyBts.p = 0;
		try { emptyBts.LA(2); fail(); } catch (IndexOutOfBoundsException expected) {}
		emptyBts.p = 1;
		try { emptyBts.LA(Integer.MAX_VALUE); fail(); } catch (IndexOutOfBoundsException expected) {}

		BufferedTokenStream negPBts = new BufferedTokenStream(sourceOf(tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")));
		negPBts.p = -2;
		try { negPBts.LA(1); fail(); } catch (AssertionError expected) {} catch (IndexOutOfBoundsException expected) {}
		negPBts.p = -5;
		try { negPBts.LA(2); fail(); } catch (IndexOutOfBoundsException expected) {}

		BufferedTokenStream oobLookback = new BufferedTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		oobLookback.fill();
		oobLookback.p = 10;
		try { oobLookback.LA(-1); fail("Expected IOOBE for idx >= list.size"); } catch (IndexOutOfBoundsException expected) {}

		BufferedTokenStream maxLookahead = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		));
		maxLookahead.seek(1);
		assertEquals(Token.EOF, maxLookahead.LA(Integer.MAX_VALUE)); // target >= Integer.MAX_VALUE while !fetchedEOF

		// 4. nextTokenOnChannel loop hitting i >= list.size && !sync(i) (no EOF token, fetchedEOF == true)
		BufferedTokenStream noEofNext = new BufferedTokenStream(sourceOf(tok(1, 1, "h0"), tok(Token.EOF, 0, "<EOF>")));
		noEofNext.fetch(1); // [h0]
		noEofNext.fetchedEOF = true;
		assertEquals(0, noEofNext.nextTokenOnChannel(0, 0));

		// 5. previousTokenOnChannel: i >= list.size syncing into range, clamping past EOF, and EOF on non-matching channel
		BufferedTokenStream prevBts = new BufferedTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 1, "h1"), tok(3, 0, "b2"), tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		// i >= list.size -> sync(2) brings index 2 into range (i < list.size after sync)
		assertEquals(2, prevBts.previousTokenOnChannel(2, 0));
		// i >= list.size -> sync(50) hits EOF and clamps to list.size - 1
		assertEquals(3, prevBts.previousTokenOnChannel(50, 0));
		// Starting directly at EOF token (index 3, channel == HIDDEN) searching for channel 0 hits typeAtFast(i) == EOF
		assertEquals(3, prevBts.previousTokenOnChannel(3, 0));

		// 6. Direct fetch() with discardOff==true on CommonToken (on-channel, hidden, EOF) + discardOff==false on ReadOnlyToken (L394, L401)
		CommonTokenStream directDiscardCommon = new CommonTokenStream(sourceOf(
			tok(1, Token.HIDDEN_CHANNEL, "hc"),
			tok(2, Token.DEFAULT_CHANNEL, "kc"),
			tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		directDiscardCommon.setDiscardOffChannelTokens(true);
		assertEquals(2, directDiscardCommon.fetch(10)); // hits BufferedTokenStream.fetch L394 directly for CommonToken!
		assertEquals("kc", directDiscardCommon.get(0).getText());
		assertEquals(Token.EOF, directDiscardCommon.get(1).getType());

		BufferedTokenStream nonDiscardRo = new BufferedTokenStream(sourceOf(
			new ReadOnlyToken(1, Token.HIDDEN_CHANNEL, "hRo"),
			new ReadOnlyToken(Token.EOF, Token.DEFAULT_CHANNEL, "<EOF>")
		));
		assertEquals(2, nonDiscardRo.fetch(10)); // hits BufferedTokenStream.fetch L401 discardOff==false!

		// 7. BufferedTokenStream valid LA(-2) (L541 true) and base fastTokens filterForChannel (L983 all 6 branches)
		BufferedTokenStream baseFilter = new BufferedTokenStream(sourceOf(
			tok(1, Token.DEFAULT_CHANNEL, "a"),
			tok(2, Token.HIDDEN_CHANNEL, "h1"),
			tok(3, 2, "h2"),
			tok(4, Token.DEFAULT_CHANNEL, "b"),
			tok(Token.EOF, Token.DEFAULT_CHANNEL, "<EOF>")
		));
		baseFilter.fill();
		baseFilter.seek(3);
		assertEquals(2, baseFilter.LA(-2)); // valid idx < list.size in laSlow (L541 true)
		assertEquals(2, baseFilter.getHiddenTokensToRight(0).size());     // channel == -1 on fastTokens (default + non-default)
		assertEquals(1, baseFilter.getHiddenTokensToRight(0, 2).size());  // channel == 2 on fastTokens (match + non-match)
		assertNull(baseFilter.getHiddenTokensToLeft(0));                  // default channel at index 0

		// 8. CommonTokenStream final remaining branches: seek(-1), subclass seek & uncached LA(1), scanBufferedOnChannelIndex hidden EOF,
		//    fresh emptyFetched LA(1) (L459), valid LA(-2) (L488), fetchNextOnChannelIndexForLA idx < startIdx (L553),
		//    fetchNextOnChannel hidden token after afterIndex (L743)
		CommonTokenStream ctsNegSeek = new CommonTokenStream(sourceOf(tok(1, 0, "a"), tok(Token.EOF, 0, "<EOF>")));
		try { ctsNegSeek.seek(-1); fail("Expected IllegalArgumentException"); } catch (IllegalArgumentException expected) {}

		CommonTokenStream subCtsSeek = new CommonTokenStream(sourceOf(
			tok(1, 0, "a"), tok(2, 0, "b"), tok(Token.EOF, 0, "<EOF>")
		)) { };
		subCtsSeek.seek(1); // L166 !isBaseStream
		subCtsSeek.clearCachedLT1();
		assertEquals(2, subCtsSeek.LA(1)); // L444 idx >= 0 && !isBaseStream

		CommonTokenStream hiddenEofBufferedScan = new CommonTokenStream(sourceOf(
			tok(1, Token.HIDDEN_CHANNEL, "h"), tok(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>")
		));
		hiddenEofBufferedScan.fetch(2); // p remains -1, buffer has [h, EOF(HIDDEN)]
		assertEquals(Token.EOF, hiddenEofBufferedScan.LA(1)); // L368 scanBufferedOnChannelIndex hits EOF on HIDDEN channel!

		CommonTokenStream freshEmptyEof = new CommonTokenStream(sourceOf(tok(Token.EOF, 0, "<EOF>")));
		freshEmptyEof.fetchedEOF = true; // p == -1 -> L459 p < 0!
		try { freshEmptyEof.LA(1); fail(); } catch (AssertionError expected) {} catch (RuntimeException expected) {}

		CommonTokenStream validLb = new CommonTokenStream(sourceOf(
			tok(10, 0, "a0"), tok(20, 0, "a1"), tok(30, 0, "a2"), tok(Token.EOF, 0, "<EOF>")
		));
		validLb.fill();
		validLb.seek(2);
		assertEquals(10, validLb.LA(-2)); // L488 idx >= 0 TRUE!

		CommonTokenStream startIdxNonPacked = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 0, "a1"), tok(3, 0, "a2"), tok(4, 0, "a3"), tok(Token.EOF, 0, "<EOF>")
		));
		startIdxNonPacked.p = 2; // list.size == 0 -> laSlow(2) calls nextOnChannelIndexForLA(3) -> fetchNextOnChannelIndexForLA(list, 3): tokens 0,1,2 have idx < startIdx (L553)!
		assertEquals(4, startIdxNonPacked.LA(2));

		CommonTokenStream hiddenAfterIdx = new CommonTokenStream(sourceOf(
			tok(1, 0, "a0"), tok(2, 0, "a1"), tok(3, 0, "a2"), tok(4, Token.HIDDEN_CHANNEL, "h3"), tok(5, 0, "a4"), tok(Token.EOF, 0, "<EOF>")
		));
		hiddenAfterIdx.fetch(1);
		assertEquals("a4", hiddenAfterIdx.nextOnChannel(2).getText()); // L743: h3 has list.size-1 (3) > afterIndex (2) && channel != ch!
	}
}
