/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for {@code FA2} in {@code org.antlr.v4.runtime.misc}:
 * {@link IntegerList} outlining, {@link IntegerList#trim(int)}, exact copy/toString/1.5x growth,
 * {@link Utils#readFile} partial-read/EOF/overflow hardening, and
 * {@link InterpreterDataReader} 16-bit char range validation.
 */
public class TestIntegerListAndUtilsHardening {

	@Test
	public void testIntegerListTrimOutliningCopyToStringAndGrowth() {
		// Copy ctor exact sizing (empty and non-empty)
		IntegerList empty = new IntegerList(16);
		IntegerList emptyCopy = new IntegerList(empty);
		assertEquals(0, emptyCopy.size());
		assertEquals("[]", emptyCopy.toString());
		empty.trimToSize();
		assertEquals(0, empty.size());

		// Single-element growth (1 -> 2 -> 3 -> 4 -> 6) and toString
		IntegerList one = new IntegerList(1);
		one.add(10);
		assertEquals("[10]", one.toString());
		one.add(20);
		one.add(30);
		one.add(40);
		one.add(50);
		assertEquals("[10, 20, 30, 40, 50]", one.toString());
		assertEquals(20, one.set(1, 25));
		assertEquals(25, one.get(1));
		try {
			one.set(-1, 0);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			one.set(5, 0);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}

		IntegerList copy = new IntegerList(one);
		assertEquals(one, copy);
		copy.removeRange(1, 3);
		assertEquals("[10, 40, 50]", copy.toString());
		copy.trimToSize();
		assertEquals("[10, 40, 50]", copy.toString());
		copy.trimToSize(); // already exact

		// trim(int maxRetained): negative IAE, no-op, target==0, _size==0 && target>0, _size>0 && target>=_size
		IntegerList list = new IntegerList(256);
		try {
			list.trim(-1);
			fail("Expected IllegalArgumentException for maxRetained < 0");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("maxRetained"));
		}
		list.trim(256); // no-op
		list.trim(64);  // _size == 0, target == 64
		list.trim(0);   // _size == 0, target == 0 -> EMPTY_DATA
		for (int i = 0; i < 100; i++) {
			list.add(i);
		}
		list.ensureCapacity(512);
		list.trim(128); // _size == 100, target == 128 -> preserves elements
		assertEquals(100, list.size());
		assertEquals(99, list.get(99));
		list.trim(32);  // _size == 100 > maxRetained == 32 -> clamps to _size == 100
		assertEquals(100, list.size());
		assertEquals(0, list.get(0));
		assertEquals(99, list.get(99));

		// computeGrownLength direct boundary & MAX_ARRAY_SIZE clamp coverage (including > MAX_ARRAY_SIZE termination)
		assertEquals(4, IntegerList.computeGrownLength(0, 1));
		assertEquals(Integer.MAX_VALUE - 8, IntegerList.computeGrownLength(1_600_000_000, 1_600_000_001));
		assertEquals(Integer.MAX_VALUE - 8, IntegerList.computeGrownLength(1_600_000_000, Integer.MAX_VALUE));
	}

	@Test
	public void testUtilsReadFilePartialReadsGrowingStreamAndOverflowGuards() throws IOException {
		// 1. Empty file, exact ASCII file, and multi-byte UTF-8 file
		File tmpEmpty = File.createTempFile("antlr-empty-", ".txt");
		File tmpAscii = File.createTempFile("antlr-ascii-", ".txt");
		File tmpUtf8 = File.createTempFile("antlr-utf8-", ".txt");
		try {
			Files.write(tmpAscii.toPath(), "hello world".getBytes(StandardCharsets.UTF_8));
			Files.write(tmpUtf8.toPath(), "\u4E2D\u6587\u00E9abc".getBytes(StandardCharsets.UTF_8));

			assertArrayEquals(new char[0], Utils.readFile(tmpEmpty.getAbsolutePath()));
			assertArrayEquals("hello world".toCharArray(), Utils.readFile(tmpAscii.getAbsolutePath()));
			assertArrayEquals("\u4E2D\u6587\u00E9abc".toCharArray(),
				Utils.readFile(tmpUtf8.getAbsolutePath(), "UTF-8"));

			// Invalid encoding must throw and cleanly close FileInputStream
			try {
				Utils.readFile(tmpAscii.getAbsolutePath(), "NO-SUCH-CHARSET-XYZ");
				fail("Expected UnsupportedEncodingException");
			}
			catch (IOException expected) {
				assertNotNull(expected);
			}
		}
		finally {
			tmpEmpty.delete();
			tmpAscii.delete();
			tmpUtf8.delete();
		}

		// 2. Partial-read Reader returning 2 chars per call + growing beyond initialCap=0
		final char[] payload = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();
		Reader chunked = new Reader() {
			int pos;
			@Override
			public int read(char[] cbuf, int off, int len) {
				if (pos >= payload.length) {
					return -1;
				}
				int n = Math.min(2, Math.min(len, payload.length - pos));
				System.arraycopy(payload, pos, cbuf, off, n);
				pos += n;
				return n;
			}
			@Override
			public void close() {
			}
		};
		assertArrayEquals(payload, Utils.readAllChars(chunked, 0));

		// 3. Growth & overflow helpers
		assertEquals(0, Utils.checkedInitialCapacity(0L));
		assertEquals(123, Utils.checkedInitialCapacity(123L));
		try {
			Utils.checkedInitialCapacity((long) Integer.MAX_VALUE);
			fail("Expected IOException for file larger than MAX_ARRAY_SIZE");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("too large"));
		}
		assertEquals(256, Utils.growCharBuffer(0, 0));
		assertEquals(2, Utils.growCharBuffer(1, 1));
		assertEquals(150, Utils.growCharBuffer(100, 100));
		assertEquals(Integer.MAX_VALUE - 8, Utils.growCharBuffer(1_600_000_000, 1_600_000_000));
		try {
			Utils.growCharBuffer(Integer.MAX_VALUE - 8, Integer.MAX_VALUE - 8);
			fail("Expected OutOfMemoryError");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("maximum"));
		}
	}

	@Test
	public void testInterpreterDataReaderRejectsOutOfCharRangeValues() throws IOException {
		for (String badVal : Arrays.asList("-1", "65536", "70000")) {
			File tmp = File.createTempFile("antlr-interp-bad-", ".interp");
			try {
				String content = "token literal names:\n\ntoken symbolic names:\n\nrule names:\nr\n\n\natn:\n[" + badVal + "]\n";
				Files.write(tmp.toPath(), content.getBytes(StandardCharsets.UTF_8));
				try {
					InterpreterDataReader.parseFile(tmp.getAbsolutePath());
					fail("Expected IllegalArgumentException for ATN value " + badVal);
				}
				catch (IllegalArgumentException expected) {
					assertTrue(expected.getMessage().contains(badVal));
				}
			}
			finally {
				tmp.delete();
			}
		}
	}
}
