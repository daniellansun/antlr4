/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@code F24a}: {@link UnbufferedTokenStream} must not keep flushed tokens (or a
 * grown token array) reachable after the window moves past them.
 */
public class TestUnbufferedTokenStreamRetention {
	/** Emits {@code count} tokens with text {@code "t<i>"} and types {@code 1..count}, then EOF. */
	private static final class CountingSource implements TokenSource {
		private final int count;
		private int next;

		CountingSource(int count) {
			this.count = count;
		}

		@Override
		public Token nextToken() {
			if (next < count) {
				int i = next++;
				return new CommonToken(i + 1, "t" + i);
			}
			return new CommonToken(Token.EOF, "<EOF>");
		}

		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public CharStream getInputStream() { return null; }
		@Override public String getSourceName() { return "counting"; }
		@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		@Override public void setTokenFactory(TokenFactory factory) { }
	}

	private static void assertTailCleared(UnbufferedTokenStream s) {
		for (int i = s.n; i < s.tokens.length; i++) {
			assertNull("slot " + i + " beyond n=" + s.n + " must be null", s.tokens[i]);
		}
	}

	private static void consume(UnbufferedTokenStream s, int times) {
		for (int i = 0; i < times; i++) {
			s.consume();
		}
	}

	@Test
	public void streamingConsumeClearsFlushedSingleSlot() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(10), 4);
		for (int i = 0; i < 9; i++) {
			assertEquals("t" + i, s.LT(1).getText());
			s.consume();
			assertEquals(1, s.n);
			assertEquals(0, s.p);
			assertTailCleared(s);
			assertEquals("t" + i, s.LT(-1).getText());
		}
		assertEquals("t9", s.LT(1).getText());
		assertEquals(4, s.tokens.length);
	}

	@Test
	public void flushAfterLookaheadClearsEverySlot() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(20), 64);
		assertEquals("t4", s.LT(5).getText());
		assertEquals(5, s.n);
		consume(s, 5);
		assertEquals(1, s.n);
		assertTailCleared(s);
		assertEquals("t5", s.LT(1).getText());
		assertEquals("t4", s.LT(-1).getText());
		assertEquals(5, s.index());
		assertEquals(64, s.tokens.length);
	}

	@Test
	public void consumeShrinksOversizedArrayAfterLookaheadBurst() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 16);
		assertEquals("t4999", s.LT(5000).getText());
		assertTrue(s.tokens.length > 4096);
		consume(s, 4999);
		assertTrue("array must stay while tokens are still buffered", s.tokens.length > 4096);
		s.consume();
		assertEquals(16, s.tokens.length);
		assertEquals(1, s.n);
		assertTailCleared(s);
		assertEquals("t5000", s.LT(1).getText());
		assertEquals("t4999", s.LT(-1).getText());
		assertEquals(5000, s.index());
		assertSame(s.tokens[0], s.get(5000));
	}

	@Test
	public void consumeKeepsLargeInitialArray() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 8192);
		assertEquals("t4999", s.LT(5000).getText());
		consume(s, 5000);
		assertEquals(8192, s.tokens.length);
		assertTailCleared(s);
		assertEquals("t5000", s.LT(1).getText());
	}

	@Test
	public void consumeShrinksToZeroCapacityAndRegrows() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 0);
		assertEquals("t4999", s.LT(5000).getText());
		consume(s, 5000);
		assertEquals(1, s.n);
		assertTrue(s.tokens.length >= 1 && s.tokens.length < 4096);
		assertEquals("t5000", s.LT(1).getText());
		s.consume();
		assertEquals("t5001", s.LT(1).getText());
	}

	@Test
	public void releaseShiftClearsVacatedTail() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(20), 64);
		int m = s.mark();
		assertEquals("t5", s.LT(6).getText());
		consume(s, 3);
		assertEquals(6, s.n);
		s.release(m);
		assertEquals(3, s.n);
		assertEquals(0, s.p);
		assertTailCleared(s);
		assertEquals("t3", s.LT(1).getText());
		assertEquals("t2", s.LT(-1).getText());
		assertEquals("t5", s.get(5).getText());
		assertEquals(3, s.index());
	}

	@Test
	public void releaseShiftClearsSingleVacatedSlot() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(20), 64);
		int m = s.mark();
		assertEquals("t1", s.LT(2).getText());
		s.consume();
		s.release(m);
		assertEquals(1, s.n);
		assertNull(s.tokens[1]);
		assertEquals("t1", s.LT(1).getText());
	}

	@Test
	public void releaseShrinksOversizedArrayWhenTailFits() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 16);
		int m = s.mark();
		assertEquals("t4999", s.LT(5000).getText());
		consume(s, 4995);
		s.release(m);
		assertEquals(16, s.tokens.length);
		assertEquals(5, s.n);
		assertEquals(0, s.p);
		assertTailCleared(s);
		for (int i = 0; i < 5; i++) {
			assertEquals("t" + (4995 + i), s.LT(i + 1).getText());
			assertEquals("t" + (4995 + i), s.get(4995 + i).getText());
		}
		assertEquals("t4994", s.LT(-1).getText());
		assertEquals(4995, s.index());
		consume(s, 1005);
		assertEquals(Token.EOF, s.LA(1));
	}

	@Test
	public void releaseKeepsOversizedArrayWhileTailIsLarge() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 16);
		int m = s.mark();
		assertEquals("t4999", s.LT(5000).getText());
		consume(s, 10);
		int capacity = s.tokens.length;
		s.release(m);
		assertEquals(capacity, s.tokens.length);
		assertEquals(4990, s.n);
		assertTailCleared(s);
		assertEquals("t10", s.LT(1).getText());
	}

	@Test
	public void releaseWithoutConsumeLeavesBufferUntouched() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(20), 16);
		int m = s.mark();
		assertEquals("t2", s.LT(3).getText());
		Token[] before = s.tokens;
		s.release(m);
		assertSame(before, s.tokens);
		assertEquals(3, s.n);
		assertEquals("t0", s.LT(1).getText());
	}

	@Test
	public void nestedMarksDeferShiftUntilOutermostRelease() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(20), 16);
		int outer = s.mark();
		s.consume();
		int inner = s.mark();
		s.consume();
		s.release(inner);
		assertEquals(2, s.p);
		assertEquals("t0", s.get(0).getText());
		s.seek(1);
		assertEquals("t1", s.LT(1).getText());
		assertEquals("t0", s.LT(-1).getText());
		s.release(outer);
		assertEquals(0, s.p);
		assertTailCleared(s);
		assertEquals("t1", s.LT(1).getText());
		assertEquals(1, s.index());
	}

	@Test
	public void seekAfterReleaseShrinkStaysWithinNewWindow() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(6000), 16);
		int m = s.mark();
		s.LT(5000);
		consume(s, 4998);
		s.release(m);
		int m2 = s.mark();
		s.consume();
		s.seek(4998);
		assertEquals("t4998", s.LT(1).getText());
		assertEquals("t4997", s.LT(-1).getText());
		try {
			s.seek(4000);
			fail("tokens before the shrunk window are gone");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("negative index"));
		}
		s.release(m2);
	}

	@Test(expected = IllegalStateException.class)
	public void invalidReleaseStillRejected() {
		UnbufferedTokenStream s = new UnbufferedTokenStream(new CountingSource(3), 16);
		int m = s.mark();
		s.release(m - 1);
	}
}
