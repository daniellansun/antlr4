/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.junit.Rule;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.assertThrowsContaining;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link UnbufferedCharStream}, {@link ANTLRInputStream},
 * and {@link ANTLRFileStream}, including sliding-window mark/release/seek,
 * partial reads, overflow-safe growth, and non-character code units.
 */
public class TestLegacyAndUnbufferedCharStreams {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void unbufferedCharStreamCoreNavigationGrowthAndErrors() throws Exception {
		// U+FFFF non-character is not EOF
		UnbufferedCharStream nonChar = new UnbufferedCharStream(new StringReader("\uFFFFX"));
		assertFalse(nonChar.supportsUnicodeCodePoints());
		assertEquals(0xFFFF, nonChar.LA(1));
		assertEquals('X', nonChar.LA(2));
		int m0 = nonChar.mark();
		assertEquals("\uFFFFX", nonChar.getText(Interval.of(0, 1)));
		nonChar.release(m0);
		nonChar.consume();
		assertEquals('X', nonChar.LA(1));
		nonChar.consume();
		assertEquals(IntStream.EOF, nonChar.LA(1));

		// Empty / consume EOF / unsupported size / ctors / sourceName
		final UnbufferedCharStream empty = new UnbufferedCharStream(new StringReader(""));
		assertEquals(IntStream.EOF, empty.LA(1));
		assertThrows(IllegalStateException.class, () -> empty.consume());
		assertThrows(UnsupportedOperationException.class, () -> empty.size());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, new UnbufferedCharStream().getSourceName());
		assertEquals(0, new UnbufferedCharStream(8).index());

		UnbufferedCharStream named = new UnbufferedCharStream(new StringReader("z"));
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, named.getSourceName());
		named.name = "custom";
		assertEquals("custom", named.getSourceName());
		named.name = "";
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, named.getSourceName());
		assertEquals(IntStream.EOF, named.LA(2));

		// InputStream constructors
		byte[] hi = "hi".getBytes(StandardCharsets.UTF_8);
		UnbufferedCharStream is1 = new UnbufferedCharStream(new ByteArrayInputStream(hi));
		assertEquals('h', is1.LA(1));
		is1.consume();
		assertEquals('i', is1.LA(1));
		assertEquals('h', new UnbufferedCharStream(new ByteArrayInputStream(hi), 4).LA(1));

		// Partial 1-char-at-a-time reader + buffer growth + nested marks + lookbehind
		UnbufferedCharStream partial = new UnbufferedCharStream(new Reader() {
			final String data = "abcdef";
			int i;
			@Override public int read(char[] cbuf, int off, int len) {
				if (i >= data.length()) return -1;
				if (len <= 0) return 0;
				cbuf[off] = data.charAt(i++);
				return 1;
			}
			@Override public int read() { return i >= data.length() ? -1 : data.charAt(i++); }
			@Override public void close() {}
		}, 2);
		int pm = partial.mark();
		assertEquals('a', partial.LA(1));
		assertEquals('f', partial.LA(6));
		assertEquals(IntStream.EOF, partial.LA(7));
		assertEquals(IntStream.EOF, partial.LA(20)); // index >= n after EOF (L236)
		assertEquals(0, partial.fill(2)); // already hitEOF -> immediate return 0 (L194-195)
		for (int i = 0; i < 6; i++) partial.consume();
		assertEquals(IntStream.EOF, partial.LA(1));
		partial.release(pm);

		// Nested marks, seek forward/backward/same, getText within marked buffer, release invalid marker
		final UnbufferedCharStream nav = new UnbufferedCharStream(new StringReader("abcd"), 32);
		final int m1 = nav.mark();
		assertEquals(-1, nav.LA(-1));
		assertEquals('d', nav.LA(4));
		nav.seek(0);
		nav.seek(3);
		assertEquals('d', nav.LA(1));
		nav.seek(1);
		assertEquals('b', nav.LA(1));
		assertEquals('a', nav.LA(-1));
		int m2 = nav.mark();
		nav.consume();
		assertEquals("ab", nav.getText(Interval.of(0, 1)));
		assertThrows(IllegalArgumentException.class, () -> nav.getText(Interval.of(-1, 0)));
		assertThrows(IllegalArgumentException.class, () -> nav.getText(Interval.of(0, -2)));
		assertThrows(IllegalStateException.class, () -> nav.release(m2 + 99));
		nav.release(m2);
		nav.seek(0);
		assertEquals('a', nav.LA(1));
		nav.release(m1);

		// Consume without mark resets buffer; seek/getText before buffer throws
		final UnbufferedCharStream sliding = new UnbufferedCharStream(new StringReader("abcdef"), 8);
		sliding.consume();
		sliding.consume();
		assertEquals('c', sliding.LA(1));
		assertEquals('b', sliding.LA(-1));
		assertThrows(IllegalArgumentException.class, () -> sliding.seek(0));
		assertThrows(UnsupportedOperationException.class, () -> sliding.getText(Interval.of(0, 0)));
		assertThrows(IndexOutOfBoundsException.class, () -> sliding.LA(-5));

		// Seek past buffered window
		final UnbufferedCharStream past = new UnbufferedCharStream(new StringReader("abcdef"));
		assertEquals('a', past.LA(1));
		past.currentCharIndex = 10;
		past.p = 5;
		past.n = 1;
		assertThrowsContaining(UnsupportedOperationException.class, "outside buffer", () -> past.seek(6));

		// IOException wrapped as RuntimeException
		RuntimeException wrapped = assertThrows(RuntimeException.class, new ThrowingRunnable() {
			@Override public void run() {
				new UnbufferedCharStream(new Reader() {
					@Override public int read(char[] c, int o, int l) throws IOException { throw new IOException("boom"); }
					@Override public int read() throws IOException { throw new IOException("boom"); }
					@Override public void close() {}
				}, 4);
			}
		});
		assertTrue(wrapped.getCause() instanceof IOException);

		// growBufferLength safety & live growth
		assertEquals(1, UnbufferedCharStream.growBufferLength(0, 1));
		assertEquals(2, UnbufferedCharStream.growBufferLength(1, 2));
		assertEquals(384, UnbufferedCharStream.growBufferLength(256, 257));
		assertEquals(500, UnbufferedCharStream.growBufferLength(100, 500));
		assertEquals(Integer.MAX_VALUE - 8, UnbufferedCharStream.growBufferLength(1_600_000_000, 1_600_000_001));
		assertThrowsContaining(OutOfMemoryError.class, "overflow", () -> UnbufferedCharStream.growBufferLength(16, -1));
		assertThrowsContaining(OutOfMemoryError.class, "overflow", () -> UnbufferedCharStream.growBufferLength(Integer.MAX_VALUE - 8, Integer.MAX_VALUE - 7));
		UnbufferedCharStream grow = new UnbufferedCharStream(new StringReader("abcdefghij"), 2);
		int gm = grow.mark();
		for (int i = 1; i <= 10; i++) assertEquals('a' + i - 1, grow.LA(i));
		grow.release(gm);

		// hitEOF with real U+FFFF earlier in buffer + U+FFFF at end before EOF + getText OOB arms
		final UnbufferedCharStream ucs1 = new UnbufferedCharStream(new StringReader("\uFFFFa"));
		assertThrows(IndexOutOfBoundsException.class, () -> ucs1.LA(0));
		assertEquals('\uFFFF', ucs1.LA(1));
		assertEquals('a', ucs1.LA(2));
		assertEquals(IntStream.EOF, ucs1.LA(3));
		assertEquals('\uFFFF', ucs1.LA(1));
		assertEquals("\uFFFFa", ucs1.getText(Interval.of(0, 1)));
		assertEquals("", ucs1.getText(Interval.of(1, 0)));
		assertThrows(IllegalArgumentException.class, () -> ucs1.getText(Interval.of(0, 5)));

		final UnbufferedCharStream ucs2 = new UnbufferedCharStream(new StringReader("a\uFFFFb"));
		assertEquals('a', ucs2.LA(1));
		assertEquals('\uFFFF', ucs2.LA(2));
		assertEquals("a\uFFFF", ucs2.getText(Interval.of(0, 1)));
		assertThrows(UnsupportedOperationException.class, () -> ucs2.getText(Interval.of(0, 5)));
		ucs2.consume();
		ucs2.consume();
		assertThrows(UnsupportedOperationException.class, () -> ucs2.getText(Interval.of(0, 2)));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void antlrInputAndFileStreamContracts() throws IOException {
		ANTLRInputStream s = new ANTLRInputStream("abc");
		assertEquals(3, s.size());
		assertEquals(0, s.index());
		assertEquals('a', s.LA(1));
		assertEquals('b', s.LA(2));
		assertEquals('c', s.LT(3));
		assertEquals(IntStream.EOF, s.LA(4));
		assertEquals(0, s.LA(0));
		assertEquals("abc", s.toString());
		assertFalse(s.supportsUnicodeCodePoints());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s.getSourceName());
		s.name = "";
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s.getSourceName());
		s.name = "test-src";
		assertEquals("test-src", s.getSourceName());
		assertEquals(-1, s.mark());
		s.release(0);

		s.consume();
		assertEquals('a', s.LA(-1));
		assertEquals(IntStream.EOF, s.LA(-2));
		s.consume();
		s.seek(1);
		assertEquals('b', s.LA(1));
		s.seek(100);
		assertEquals(3, s.index());
		assertEquals(IntStream.EOF, s.LA(1));
		s.reset();
		assertEquals(0, s.index());

		final ANTLRInputStream empty = new ANTLRInputStream("");
		assertThrows(IllegalStateException.class, () -> empty.consume());
		assertThrowsContaining(IllegalArgumentException.class, "negative", () -> empty.seek(-1));

		// Char array, Reader, InputStream, load(), getText clamping
		ANTLRInputStream fromArr = new ANTLRInputStream(new char[] { 'h', 'i', '!' }, 2);
		assertEquals(2, fromArr.size());
		assertEquals("hi", fromArr.getText(Interval.of(0, 1)));
		assertEquals("hi", fromArr.getText(Interval.of(0, 100)));
		assertEquals("", fromArr.getText(Interval.of(50, 60)));

		assertEquals("from-reader", new ANTLRInputStream(new StringReader("from-reader")).getText(Interval.of(0, 10)));
		assertEquals(4, new ANTLRInputStream(new StringReader("abcd"), 1024).size());
		byte[] bytes = "0123456789ABCDEFGHIJ".getBytes(StandardCharsets.UTF_8);
		assertEquals(20, new ANTLRInputStream(new ByteArrayInputStream(bytes)).size());
		assertEquals(20, new ANTLRInputStream(new ByteArrayInputStream(bytes), 1024).size());
		assertEquals(20, new ANTLRInputStream(new ByteArrayInputStream(bytes), 8, 4).size());

		ANTLRInputStream target = new ANTLRInputStream();
		target.load(null, 0, 0);
		assertEquals(0, target.size());
		target.load(new StringReader("z"), 0, 0);
		assertEquals('z', target.LA(1));

		// UnbufferedCharStream L310 & L447: real U+FFFF data before EOF vs EOF sentinel & n == 0 empty-interval getText
		UnbufferedCharStream freshUcs = new UnbufferedCharStream(new StringReader("a"));
		assertEquals("", freshUcs.getText(Interval.of(0, -1))); // L447 n == 0!
		UnbufferedCharStream uffff = new UnbufferedCharStream(new StringReader("\uFFFFa"));
		int umark = uffff.mark();
		assertEquals('\uFFFF', uffff.LA(1));
		// Before hitEOF, data[n-1] == U+FFFF -> getText must succeed (L447 hitEOF==false)
		assertEquals("\uFFFF", uffff.getText(Interval.of(0, 0)));
		uffff.consume();
		assertEquals('a', uffff.LA(1));
		uffff.consume();
		assertEquals(IntStream.EOF, uffff.LA(1)); // now hitEOF == true, n == 3, data[0] == U+FFFF
		uffff.seek(0);
		assertEquals('\uFFFF', uffff.LA(1)); // L310: hitEOF && index != n - 1 && c == 0xFFFF -> returns real U+FFFF!
		uffff.release(umark);

		// ANTLRFileStream
		File f = tmp.newFile("antlr-file.txt");
		Files.write(f.toPath(), "file-data".getBytes(StandardCharsets.UTF_8));
		ANTLRFileStream fs = new ANTLRFileStream(f.getAbsolutePath());
		assertEquals("file-data", fs.toString());
		assertEquals(f.getAbsolutePath(), fs.getSourceName());
		assertEquals("file-data", new ANTLRFileStream(f.getAbsolutePath(), "UTF-8").toString());
	}
}
