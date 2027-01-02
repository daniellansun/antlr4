/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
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
 * Core window, mark/seek/eviction, channel, and text-contract tests for
 * {@link SlidingWindowTokenStream} and {@link SlidingWindowTokenSupport} ({@code F24b}).
 * Lexer pairing parity, constant-RAM soak, and parser integration live in
 * {@link TestSlidingWindowTokenStreamLexerParity}.
 */
public class TestSlidingWindowTokenStream {
	/** Synthetic streaming TokenSource with configurable hidden-channel density. */
	static final class SyntheticSource implements TokenSource {
		private final int total;
		private final int hiddenPeriod;
		private final int customChannelPeriod;
		private final String sourceName;
		private int next;

		SyntheticSource(int total, int hiddenPeriod, int customChannelPeriod, String sourceName) {
			this.total = total;
			this.hiddenPeriod = hiddenPeriod;
			this.customChannelPeriod = customChannelPeriod;
			this.sourceName = sourceName;
		}

		@Override
		public Token nextToken() {
			if (next >= total) {
				return new CommonToken(Token.EOF, "<EOF>");
			}
			int i = next++;
			int ch = Token.DEFAULT_CHANNEL;
			if (hiddenPeriod > 0 && (i % hiddenPeriod) == 0) {
				ch = Token.HIDDEN_CHANNEL;
			}
			else if (customChannelPeriod > 0 && (i % customChannelPeriod) == 0) {
				ch = 2;
			}
			CommonToken t = new CommonToken((i % 7) + 1, "t" + i);
			t.setChannel(ch);
			return t;
		}

		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public CharStream getInputStream() { return null; }
		@Override public String getSourceName() { return sourceName; }
		@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		@Override public void setTokenFactory(TokenFactory factory) { }
	}

	private static Token[] makeTokens(int count, int channel) {
		Token[] arr = new Token[count];
		for (int i = 0; i < count; i++) {
			CommonToken t = new CommonToken((i % 5) + 1, "k" + i);
			t.setChannel(channel);
			arr[i] = t;
		}
		return arr;
	}

	private static void consume(TokenStream s, int count) {
		for (int i = 0; i < count; i++) {
			s.consume();
		}
	}

	@Test
	public void constructorsGettersSettersAndValidation() {
		try {
			new SlidingWindowTokenStream(null);
			fail("null tokenSource must throw NPE");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		TokenSource named = new SyntheticSource(5, 0, 0, "file.java");
		SlidingWindowTokenStream s1 = new SlidingWindowTokenStream(named);
		assertSame(named, s1.getTokenSource());
		assertEquals("file.java", s1.getSourceName());
		assertEquals(Token.DEFAULT_CHANNEL, s1.getChannel());
		assertTrue(s1.isDiscardOffChannelTokens());
		assertEquals(0, s1.index());
		assertEquals(0, s1.getBaseIndex());
		assertEquals(0, s1.getBufferedTokenCount());

		s1.setDiscardOffChannelTokens(false);
		assertFalse(s1.isDiscardOffChannelTokens());
		assertEquals(1, s1.LA(1));
		try {
			s1.setDiscardOffChannelTokens(true);
			fail("setDiscardOffChannelTokens after fetch must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}

		SlidingWindowTokenStream s2 = new SlidingWindowTokenStream(new SyntheticSource(2, 0, 0, ""), 2);
		assertEquals(2, s2.getChannel());
		assertTrue(s2.isDiscardOffChannelTokens());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s2.getSourceName());

		SlidingWindowTokenStream s3 = new SlidingWindowTokenStream(new SyntheticSource(2, 0, 0, null), 1, false);
		assertEquals(1, s3.getChannel());
		assertFalse(s3.isDiscardOffChannelTokens());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s3.getSourceName());

		try {
			s1.size();
			fail("size() must throw UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void multiPageWraparoundEvictionGrowAndShrink() {
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(5000, 0, 0, "soak"));
		// Stream 2000 tokens without marks: ring stays at initial capacity 4 and wraps around repeatedly
		for (int i = 0; i < 2000; i++) {
			Token t = s.LT(1);
			assertEquals("t" + i, t.getText());
			assertEquals(i, t.getTokenIndex());
			assertEquals(i, s.index());
			s.consume();
			assertTrue("buffered count must stay <= 256 without marks", s.getBufferedTokenCount() <= 256);
			assertEquals(4, s.ringCapacity());
			assertEquals((i + 1) & ~255, s.getBaseIndex());
		}
		assertEquals("t1999", s.LT(-1).getText());

		// Pin at 2000 with mark(), consume 2100 tokens -> 10 pages -> ring grows 4 -> 8 -> 16
		int baseBeforeMark = s.getBaseIndex();
		int m = s.mark();
		consume(s, 2100);
		assertEquals(baseBeforeMark, s.getBaseIndex());
		assertTrue("ring must have grown to >= 16", s.ringCapacity() >= 16);
		assertEquals("t2000", s.get(2000).getText());

		// Release mark -> immediate eviction & shrink straight back to 4
		s.release(m);
		assertEquals(4100 & ~255, s.getBaseIndex());
		assertEquals(4, s.ringCapacity());
		assertTrue(s.getBufferedTokenCount() <= 256);
		assertEquals("t4100", s.LT(1).getText());
		assertEquals("t4099", s.LT(-1).getText());

		// Partial shrink: grow to 32 (17 pages), release with 5 live pages -> shrinks 32 -> 16
		SlidingWindowTokenStream s2 = new SlidingWindowTokenStream(new SyntheticSource(5000, 0, 0, "shrink"));
		int mOuter = s2.mark();
		s2.LT(17 * 256);
		assertEquals(32, s2.ringCapacity());
		consume(s2, 12 * 256); // 5 pages remaining ahead of currentIndex
		s2.release(mOuter);
		assertEquals(16, s2.ringCapacity());

		// doubledCapacity boundary & overflow checks
		assertEquals(8, SlidingWindowTokenSupport.doubledCapacity(4, 16));
		assertEquals(15, SlidingWindowTokenSupport.doubledCapacity(10, 15));
		try {
			SlidingWindowTokenSupport.doubledCapacity(16, 16);
			fail("expected OutOfMemoryError on capacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void nestedMarksSeekAndLtMinus1RecoveryAcrossEvictions() {
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(2000, 0, 0, "marks"));
		// Advance right onto page 1 boundary (index 256): page 0 [0..255] is evicted!
		consume(s, 256);
		assertEquals(256, s.getBaseIndex());
		assertEquals("t255", s.LT(-1).getText());

		// Mark at evicted page boundary 256, consume across page 2, seek back to 256 -> LT(-1) == t255!
		int m1 = s.mark();
		consume(s, 300); // index 556
		assertEquals(256, s.getBaseIndex());
		assertEquals("t555", s.LT(-1).getText());

		int m2 = s.mark(); // at 556
		consume(s, 20); // index 576
		// Seek to outer mark (non-top markStack entry) while m2 is still active!
		s.seek(256);
		assertEquals("t256", s.LT(1).getText());
		assertEquals("t255", s.LT(-1).getText());
		// Seek to inner mark 556
		s.seek(556);
		assertEquals("t556", s.LT(1).getText());
		assertEquals("t555", s.LT(-1).getText());
		// Seek to non-mark index > base (560)
		s.seek(560);
		assertEquals("t560", s.LT(1).getText());
		assertEquals("t559", s.LT(-1).getText());
		// Seek back to 256 and release both marks
		s.seek(256);
		s.release(m2);
		s.release(m1);
		assertEquals("t255", s.LT(-1).getText());

		// With markDepth == 0, consume to 260 (still in page 1, base==256), seek back to 256 -> lastTokenAtBase!
		consume(s, 4);
		assertEquals(256, s.getBaseIndex());
		s.seek(256);
		assertEquals("t256", s.LT(1).getText());
		assertEquals("t255", s.LT(-1).getText());

		// Seek to same index when cachedLT1 is null (right after consume at frontier)
		consume(s, 512); // now at 768, base=768, size=768, cachedLT1==null
		s.seek(768);
		assertEquals("t768", s.LT(1).getText());
		s.seek(768); // same index when cachedLT1 != null

		// Forward seek past current size & past EOF
		s.seek(1500);
		assertEquals("t1500", s.LT(1).getText());
		assertEquals("t1499", s.LT(-1).getText());
		assertEquals(1500 & ~255, s.getBaseIndex());
		s.seek(99999);
		assertEquals(Token.EOF, s.LA(1));
		assertEquals("t1999", s.LT(-1).getText());

		// Non-monotone nested marks: mOuter at 300, seek backward to 100, mInner at 100, consume to 400
		SlidingWindowTokenStream nm = new SlidingWindowTokenStream(new SyntheticSource(600, 0, 0, "nm"));
		int keep0 = nm.mark(); // pin 0
		consume(nm, 300);
		int mOuter = nm.mark(); // at 300
		nm.seek(100);
		int mInner = nm.mark(); // at 100 (< mOuter!)
		nm.release(mInner);
		nm.release(mOuter);
		nm.release(keep0);

		// Deep nested marks (> 16) grow markStack & markLastToken cleanly
		SlidingWindowTokenStream deep = new SlidingWindowTokenStream(new SyntheticSource(100, 0, 0, "deep"));
		int[] markers = new int[20];
		for (int i = 0; i < markers.length; i++) {
			markers[i] = deep.mark();
			deep.consume();
		}
		deep.seek(0);
		assertNull(deep.LT(-1));
		assertEquals("t0", deep.LT(1).getText());
		for (int i = markers.length - 1; i >= 0; i--) {
			deep.release(markers[i]);
		}

		// Invalid release markers
		try {
			deep.release(-1);
			fail("release with no active marks must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}
		int m = deep.mark();
		try {
			deep.release(m - 1);
			fail("release with wrong marker must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}
		deep.release(m);
	}

	@Test
	public void hiddenChannelDiscardVsKeepAndLookbehindEdgeCases() {
		// Hidden-channel retain mode (discardOffChannelTokens == false):
		// leading 300 hidden tokens -> page 0 evicted with lastTokenAtBase == null!
		List<Token> toks = new ArrayList<>();
		toks.addAll(Arrays.asList(makeTokens(300, Token.HIDDEN_CHANNEL)));
		CommonToken on0 = new CommonToken(1, "ON0");
		toks.add(on0);
		toks.addAll(Arrays.asList(makeTokens(300, Token.HIDDEN_CHANNEL))); // hidden-only page 1!
		CommonToken on1 = new CommonToken(2, "ON1");
		toks.add(on1);
		toks.add(new CommonToken(3, "ON2"));
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(
			new ListTokenSource(toks), Token.DEFAULT_CHANNEL, false);

		assertSame(on0, s.LT(1));
		assertEquals(300, s.index());
		assertEquals(256, s.getBaseIndex());
		assertNull(s.LT(-1));
		assertNull(s.LT(-2)); // lastTokenAtBase == null proves no on-channel token before base!
		assertNull(s.LT(0));
		try {
			s.LA(0);
			fail("LA(0) must throw NPE like CommonTokenStream");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		assertSame(on1, s.LT(2));
		assertEquals("ON2", s.LT(3).getText());
		assertEquals(Token.EOF, s.LT(4).getType());
		assertEquals(Token.EOF, s.LT(99).getType());

		// Advance past ON0 across 300 hidden tokens -> page 1 evicted (has ON0 at idx 300), page 2 has hidden only
		s.consume();
		assertSame(on1, s.LT(1));
		assertSame(on0, s.LT(-1));
		assertEquals(601, s.index());
		assertEquals(512, s.getBaseIndex());
		// Seek to a hidden index 550 (in window >= 512) -> adjusts forward to 601 == currentIndex!
		s.seek(550);
		assertEquals(601, s.index());
		assertSame(on0, s.LT(-1));

		// Consume ON1 -> at ON2 (idx 602), LT(-1) == ON1, LT(-2) crosses evicted base -> UOE!
		s.consume();
		assertEquals("ON2", s.LT(1).getText());
		assertSame(on1, s.LT(-1));
		try {
			s.LT(-2);
			fail("lookbehind across evicted non-empty base must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// Seek to 601 -> recovers lastTokenAtBase (ON0) scanning past hidden indices 600..512!
		s.seek(601);
		assertSame(on1, s.LT(1));
		assertSame(on0, s.LT(-1));

		// Retain mode starting at base==0: backward lookbehind before start returns null, in-window succeeds
		SlidingWindowTokenStream sSmall = new SlidingWindowTokenStream(
			new ListTokenSource(Arrays.<Token>asList(
				new CommonToken(1, "A"),
				hiddenToken("H1"),
				new CommonToken(2, "B"),
				hiddenToken("H2"),
				new CommonToken(3, "C"))),
			Token.DEFAULT_CHANNEL, false);
		assertEquals("A", sSmall.LT(1).getText());
		sSmall.consume();
		sSmall.consume();
		assertEquals("C", sSmall.LT(1).getText());
		assertEquals("B", sSmall.LT(-1).getText());
		assertEquals("A", sSmall.LT(-2).getText());
		assertNull(sSmall.LT(-3));
		// Seek back to 2 (B) -> scans past H1 and recovers A
		sSmall.seek(2);
		assertEquals("B", sSmall.LT(1).getText());
		assertEquals("A", sSmall.LT(-1).getText());
		// Seek to 0 -> recovers null
		sSmall.seek(0);
		assertEquals("A", sSmall.LT(1).getText());
		assertNull(sSmall.LT(-1));
		// Seek past EOF -> clamps to EOF and recovers C
		sSmall.seek(50);
		assertEquals(Token.EOF, sSmall.LA(1));
		assertEquals("C", sSmall.LT(-1).getText());
		assertEquals(Token.EOF, sSmall.LT(2).getType());

		// Discard mode lookbehind edge cases (including Integer.MIN_VALUE and evicted target)
		SlidingWindowTokenStream d = new SlidingWindowTokenStream(new SyntheticSource(400, 0, 0, "d"));
		assertEquals("t0", d.LT(1).getText());
		assertNull(d.LT(-1));
		assertNull(d.LT(-5));
		assertNull(d.LT(Integer.MIN_VALUE));
		consume(d, 260);
		assertEquals("t258", d.LT(-2).getText());
		try {
			d.LT(-5); // target = 255 < base = 256
			fail("evicted lookbehind in discard mode must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
	}

	private static CommonToken hiddenToken(String text) {
		CommonToken t = new CommonToken(9, text);
		t.setChannel(Token.HIDDEN_CHANNEL);
		return t;
	}

	@Test
	public void emptyStreamEofGetAndGetTextContracts() {
		// Empty stream in both discard=true and discard=false
		for (boolean discard : new boolean[] { true, false }) {
			SlidingWindowTokenStream empty = new SlidingWindowTokenStream(new ListTokenSource(Collections.<Token>emptyList()), 0, discard);
			assertEquals(Token.EOF, empty.LA(1));
			assertEquals(Token.EOF, empty.LT(5).getType());
			assertNull(empty.LT(-1));
			try {
				empty.consume();
				fail("consume at EOF must throw");
			}
			catch (IllegalStateException expected) {
				assertNotNull(expected);
			}
			empty.seek(0);
			empty.seek(10);
			assertEquals(Token.EOF, empty.LA(1));
		}

		// Explicit lazyInit via LT(3), cached in-window LT(2) (target < size && !fetchedEOF), seek(), and mark()
		SlidingWindowTokenStream freshLt2 = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fl2"));
		assertEquals("t2", freshLt2.LT(3).getText());
		assertEquals("t1", freshLt2.LT(2).getText());
		assertEquals(Token.EOF, freshLt2.LT(10).getType());
		assertEquals(Token.EOF, freshLt2.LT(20).getType()); // target >= size with fetchedEOF == true
		SlidingWindowTokenStream freshSeek = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fs"));
		freshSeek.seek(2);
		assertEquals("t2", freshSeek.LT(1).getText());
		SlidingWindowTokenStream freshMark = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fm"));
		int fm = freshMark.mark();
		assertEquals("t0", freshMark.LT(1).getText());
		freshMark.release(fm);

		// get() and seek() exceptions
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(300, 0, 0, "g"));
		try {
			s.get(-1);
			fail("negative get must throw IAE");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		try {
			s.get(0); // size == 0 before init
			fail("unfetched get must throw IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			s.seek(-1);
			fail("negative seek must throw IAE");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		consume(s, 260);
		assertEquals("t260", s.LT(1).getText());
		assertEquals("t260", s.get(260).getText());
		try {
			s.get(0);
			fail("evicted get must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.seek(0);
			fail("evicted seek must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// getText overloads
		assertEquals("", s.getText());
		s.LT(50); // fetch through EOF (total 300 + EOF at 300)
		assertEquals("t260t261", s.getText(Interval.of(260, 261)));
		assertEquals("t299", s.getText(Interval.of(299, 300))); // stops before EOF
		assertEquals("", s.getText(Interval.of(-1, 260)));
		assertEquals("", s.getText(Interval.of(260, -1)));
		assertEquals("", s.getText(Interval.of(262, 261)));
		ParserRuleContext ctx = new ParserRuleContext();
		ctx.start = s.get(260);
		ctx.stop = s.get(261);
		assertEquals("t260t261", s.getText(ctx));
		assertEquals("t260t261", s.getText(s.get(260), s.get(261)));
		try {
			s.getText(s.get(260), "not-token");
			fail("non-token stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText("not", "tokens");
			fail("non-token start/stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText(Interval.of(0, 260));
			fail("evicted interval start must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText(Interval.of(260, 999));
			fail("oob interval stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// Non-WritableToken Token implementation
		final Token nonWritable = new Token() {
			@Override public String getText() { return "ro"; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 1; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		SlidingWindowTokenStream ro = new SlidingWindowTokenStream(new ListTokenSource(Collections.singletonList(nonWritable)));
		assertSame(nonWritable, ro.LT(1));
		ro.consume();
		assertEquals(Token.EOF, ro.LA(1));

		// Evict boundary where basePage == headPage on release()
		SlidingWindowTokenStream emptyPageRel = new SlidingWindowTokenStream(new SyntheticSource(300, 0, 0, "epr"));
		consume(emptyPageRel, 256); // basePage==1, headPage==1
		assertEquals(256, emptyPageRel.getBaseIndex());
		int mk = emptyPageRel.mark();
		emptyPageRel.release(mk);
	}
}
