/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive tests for reactive {@link CharStreams#fromByteBuffer} and
 * non-blocking incremental {@link CodePointBuffer.Builder#appendUtf8} /
 * {@link CodePointBuffer.Builder#finishUtf8} (RFC 3629 maximal-subpart
 * replacement, defensive aliasing isolation, direct/sliced/read-only buffers,
 * mixed-mode builder transitions, and overflow guards).
 */
public class TestReactiveByteBufferAndUtf8Chunking {

	private static List<Integer> readAllCodePoints(CodePointCharStream cs) {
		List<Integer> cps = new ArrayList<Integer>(cs.size());
		for (int i = 1; i <= cs.size(); i++) {
			cps.add(cs.LA(i));
		}
		assertEquals(IntStream.EOF, cs.LA(cs.size() + 1));
		return cps;
	}

	private static List<Integer> decodeChunked(byte[] bytes, int chunkSize, boolean direct) {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(8);
		for (int off = 0; off < bytes.length; off += chunkSize) {
			int len = Math.min(chunkSize, bytes.length - off);
			ByteBuffer buf;
			if (direct) {
				buf = ByteBuffer.allocateDirect(len);
				buf.put(bytes, off, len);
				buf.flip();
			}
			else {
				// Use a non-zero arrayOffset slice to verify offset arithmetic.
				byte[] padded = new byte[len + 5];
				System.arraycopy(bytes, off, padded, 3, len);
				buf = ByteBuffer.wrap(padded, 3, len).slice();
			}
			builder.appendUtf8(buf);
			assertEquals("appendUtf8 must consume all remaining bytes", buf.limit(), buf.position());
		}
		CodePointBuffer cpb = builder.build();
		return readAllCodePoints(CodePointCharStream.fromBuffer(cpb, "chunked"));
	}

	@Test
	public void testFromByteBufferHeapSlicedReadOnlyDirectEmptyAndDefensiveCopy() {
		// 1. Empty buffers (heap and direct)
		ByteBuffer emptyHeap = ByteBuffer.allocate(0);
		CodePointCharStream emptyCs = CharStreams.fromByteBuffer(emptyHeap);
		assertEquals(0, emptyCs.size());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, emptyCs.getSourceName());
		assertEquals("", emptyCs.toString());

		ByteBuffer emptyDirect = ByteBuffer.allocateDirect(0);
		CodePointCharStream emptyDirectCs = CharStreams.fromByteBuffer(emptyDirect, StandardCharsets.UTF_8, "empty");
		assertEquals(0, emptyDirectCs.size());
		assertEquals("empty", emptyDirectCs.getSourceName());

		// 2. Heap buffer: defensive copy prevents caller mutation from corrupting stream
		byte[] asciiBacking = "XXpublic class Foo {}YY".getBytes(StandardCharsets.UTF_8);
		ByteBuffer sliced = ByteBuffer.wrap(asciiBacking, 2, asciiBacking.length - 4).slice();
		CodePointCharStream csHeap = CharStreams.fromByteBuffer(sliced, StandardCharsets.UTF_8, "Foo.java");
		assertEquals(sliced.limit(), sliced.position());
		assertEquals("Foo.java", csHeap.getSourceName());
		assertTrue(csHeap instanceof CodePointCharStream.CodePoint8BitCharStream);
		Arrays.fill(asciiBacking, (byte) '!');
		assertEquals("public class Foo {}", csHeap.toString());

		// 3. Read-only buffer (hasArray() == false)
		byte[] roSrc = "hello \u00E9 \u20AC \uD83D\uDE00!".getBytes(StandardCharsets.UTF_8);
		ByteBuffer roBuf = ByteBuffer.wrap(roSrc).asReadOnlyBuffer();
		assertFalse(roBuf.hasArray());
		CodePointCharStream csRo = CharStreams.fromByteBuffer(roBuf);
		assertEquals(roBuf.limit(), roBuf.position());
		assertEquals("hello \u00E9 \u20AC \uD83D\uDE00!", csRo.toString());
		assertTrue(csRo instanceof CodePointCharStream.CodePoint32BitCharStream);

		// 4. Direct off-heap buffer (pure ASCII > 4096 bytes + defensive overwrite check)
		StringBuilder bigSb = new StringBuilder(5000);
		for (int i = 0; i < 5000; i++) {
			bigSb.append((char) ('a' + (i % 26)));
		}
		String bigAscii = bigSb.toString();
		byte[] bigBytes = bigAscii.getBytes(StandardCharsets.UTF_8);
		ByteBuffer directAscii = ByteBuffer.allocateDirect(bigBytes.length);
		directAscii.put(bigBytes);
		directAscii.flip();
		CodePointCharStream csDirectAscii = CharStreams.fromByteBuffer(directAscii, StandardCharsets.UTF_8, "direct");
		assertEquals(directAscii.limit(), directAscii.position());
		assertTrue(csDirectAscii instanceof CodePointCharStream.CodePoint8BitCharStream);
		directAscii.clear();
		while (directAscii.hasRemaining()) {
			directAscii.put((byte) 'Z');
		}
		assertEquals(bigAscii, csDirectAscii.toString());

		// 5. Direct off-heap buffer with non-ASCII straddling 4095/4096 chunk boundary
		StringBuilder mixedSb = new StringBuilder(4200);
		for (int i = 0; i < 4095; i++) {
			mixedSb.append('a');
		}
		mixedSb.append("\u20AC\uD83D\uDE00tail");
		String mixedStr = mixedSb.toString();
		byte[] mixedBytes = mixedStr.getBytes(StandardCharsets.UTF_8);
		ByteBuffer directMixed = ByteBuffer.allocateDirect(mixedBytes.length);
		directMixed.put(mixedBytes);
		directMixed.flip();
		CodePointCharStream csDirectMixed = CharStreams.fromByteBuffer(directMixed);
		assertEquals(directMixed.limit(), directMixed.position());
		assertEquals(mixedStr, csDirectMixed.toString());

		// 6. ISO_8859_1 (all 256 byte values, defensive copy)
		byte[] latin1 = new byte[256];
		for (int i = 0; i < 256; i++) {
			latin1[i] = (byte) i;
		}
		ByteBuffer latinBuf = ByteBuffer.wrap(latin1);
		CodePointCharStream csLatin = CharStreams.fromByteBuffer(latinBuf, StandardCharsets.ISO_8859_1);
		assertEquals(latinBuf.limit(), latinBuf.position());
		Arrays.fill(latin1, (byte) 0);
		assertEquals(256, csLatin.size());
		for (int i = 0; i < 256; i++) {
			assertEquals(i, csLatin.LA(i + 1));
		}

		// 7. US_ASCII (pure ASCII fast path + non-ASCII fallback via CharsetDecoder)
		ByteBuffer pureUsAscii = ByteBuffer.wrap("abc123".getBytes(StandardCharsets.US_ASCII));
		assertEquals("abc123", CharStreams.fromByteBuffer(pureUsAscii, StandardCharsets.US_ASCII).toString());
		ByteBuffer badUsAscii = ByteBuffer.wrap(new byte[] { 'a', (byte) 0xFF, 'b' });
		assertEquals("a\uFFFDb", CharStreams.fromByteBuffer(badUsAscii, StandardCharsets.US_ASCII).toString());

		// 8. UTF-16BE charset fallback
		String utf16Text = "caf\u00E9 \u4E2D\u6587 \uD83D\uDE80";
		ByteBuffer utf16Buf = ByteBuffer.wrap(utf16Text.getBytes(StandardCharsets.UTF_16BE));
		CodePointCharStream csUtf16 = CharStreams.fromByteBuffer(utf16Buf, StandardCharsets.UTF_16BE, "u16");
		assertEquals(utf16Buf.limit(), utf16Buf.position());
		assertEquals(utf16Text, csUtf16.toString());
	}

	@Test
	public void testFromByteBufferAndAppendUtf8NullChecks() {
		try {
			CharStreams.fromByteBuffer(null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
		}
		try {
			CharStreams.fromByteBuffer(ByteBuffer.allocate(1), null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
		}
		try {
			CodePointBuffer.builder(8).appendUtf8(null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
		}
	}

	@Test
	public void testAppendUtf8ValidStorageTiersAndArbitraryChunkSplits() {
		// Tier 1: Pure ASCII + Latin-1 (U+0080..U+00FF via 2-byte UTF-8) stays compact Type.BYTE!
		String latin1Text = "abc\u0080\u00A9\u00E9\u00FFxyz";
		byte[] latin1Bytes = latin1Text.getBytes(StandardCharsets.UTF_8);
		CodePointBuffer.Builder bByte = CodePointBuffer.builder(4);
		bByte.appendUtf8(ByteBuffer.wrap(latin1Bytes));
		CodePointBuffer cpbByte = bByte.build();
		assertEquals(CodePointBuffer.Type.BYTE, cpbByte.getType());
		assertEquals(latin1Text, CodePointCharStream.fromBuffer(cpbByte).toString());

		// Tier 2: BMP U+0100..U+FFFF stays Type.CHAR (covers 2-byte U+0100..U+07FF & 3-byte U+0800..U+FFFF)
		String bmpText = "a\u00FF\u0100\u07FF\u0800\u20AC\uD7FF\uE000\uFFFFz";
		byte[] bmpBytes = bmpText.getBytes(StandardCharsets.UTF_8);
		CodePointBuffer.Builder bChar = CodePointBuffer.builder(4);
		bChar.appendUtf8(ByteBuffer.wrap(bmpBytes));
		CodePointBuffer cpbChar = bChar.build();
		assertEquals(CodePointBuffer.Type.CHAR, cpbChar.getType());
		assertEquals(bmpText, CodePointCharStream.fromBuffer(cpbChar).toString());

		// Tier 3: Supplementary U+10000..U+10FFFF upgrades to Type.INT
		String fullText = "A\u007F\u0080\u00FF\u0100\u07FF\u0800\u20AC\uD7FF\uE000\uFFFF"
			+ "\uD800\uDC00\uD83D\uDE00\uDBFF\uDFFF_end";
		byte[] fullBytes = fullText.getBytes(StandardCharsets.UTF_8);
		List<Integer> expected = new ArrayList<Integer>();
		for (int i = 0; i < fullText.length(); ) {
			int cp = fullText.codePointAt(i);
			expected.add(cp);
			i += Character.charCount(cp);
		}
		for (int chunkSize : new int[] { 1, 2, 3, 4, 5, 7, 16, fullBytes.length }) {
			assertEquals("Heap chunkSize=" + chunkSize, expected, decodeChunked(fullBytes, chunkSize, false));
			assertEquals("Direct chunkSize=" + chunkSize, expected, decodeChunked(fullBytes, chunkSize, true));
		}
	}

	@Test
	public void testRfc3629MaximalSubpartMalformedSequencesAllChunkSizes() {
		final int R = 0xFFFD;
		Object[][] cases = {
			// Truncated valid 2-byte prefix of 3-byte sequence followed by ASCII: E0 A0 'a' -> 1 U+FFFD + 'a'
			{ new byte[] { (byte) 0xE0, (byte) 0xA0, 'a' }, Arrays.asList(R, (int) 'a') },
			// Truncated valid 3-byte prefix of 4-byte sequence followed by ASCII: F0 90 80 'x' -> 1 U+FFFD + 'x'
			{ new byte[] { (byte) 0xF0, (byte) 0x90, (byte) 0x80, 'x' }, Arrays.asList(R, (int) 'x') },
			// Truncated valid 2-byte prefix of 4-byte sequence followed by ASCII
			{ new byte[] { (byte) 0xF0, (byte) 0x90, 'y' }, Arrays.asList(R, (int) 'y') },
			// Truncated 2-byte lead followed by ASCII
			{ new byte[] { (byte) 0xC2, 'z' }, Arrays.asList(R, (int) 'z') },
			// Overlong 2-byte: C0 80, C1 BF -> 2 U+FFFD each
			{ new byte[] { (byte) 0xC0, (byte) 0x80 }, Arrays.asList(R, R) },
			{ new byte[] { (byte) 0xC1, (byte) 0xBF }, Arrays.asList(R, R) },
			// Overlong 3-byte: E0 80 80, E0 9F BF -> 3 U+FFFD each
			{ new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0x80 }, Arrays.asList(R, R, R) },
			{ new byte[] { (byte) 0xE0, (byte) 0x9F, (byte) 0xBF }, Arrays.asList(R, R, R) },
			// Overlong 4-byte: F0 80 80 80, F0 8F BF BF -> 4 U+FFFD each
			{ new byte[] { (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, Arrays.asList(R, R, R, R) },
			{ new byte[] { (byte) 0xF0, (byte) 0x8F, (byte) 0xBF, (byte) 0xBF }, Arrays.asList(R, R, R, R) },
			// UTF-16 surrogates: ED A0 80 (U+D800), ED BF BF (U+DFFF) -> 3 U+FFFD each
			{ new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0x80 }, Arrays.asList(R, R, R) },
			{ new byte[] { (byte) 0xED, (byte) 0xBF, (byte) 0xBF }, Arrays.asList(R, R, R) },
			// Out of Unicode range (> U+10FFFF): F4 90 80 80, F5 80 80 80, FF
			{ new byte[] { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 }, Arrays.asList(R, R, R, R) },
			{ new byte[] { (byte) 0xF5, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, Arrays.asList(R, R, R, R) },
			{ new byte[] { (byte) 0xFF, (byte) 0x80, '!' }, Arrays.asList(R, R, (int) '!') },
			// Valid prefix truncated at EOF (1, 2, and 3 pending bytes -> single U+FFFD each)
			{ new byte[] { 'a', (byte) 0xC3 }, Arrays.asList((int) 'a', R) },
			{ new byte[] { 'a', (byte) 0xE2, (byte) 0x82 }, Arrays.asList((int) 'a', R) },
			{ new byte[] { 'a', (byte) 0xF0, (byte) 0x9F, (byte) 0x98 }, Arrays.asList((int) 'a', R) },
			// Valid non-ASCII directly after truncated prefix (no byte swallowed!)
			{ new byte[] { (byte) 0xE2, (byte) 0x82, (byte) 0xC3, (byte) 0xA9 }, Arrays.asList(R, 0x00E9) }
		};

		for (int c = 0; c < cases.length; c++) {
			byte[] input = (byte[]) cases[c][0];
			@SuppressWarnings("unchecked")
			List<Integer> expected = (List<Integer>) cases[c][1];
			for (int chunkSize : new int[] { 1, 2, 3, input.length }) {
				assertEquals("Malformed case " + c + " heap chunk=" + chunkSize,
					expected, decodeChunked(input, chunkSize, false));
				assertEquals("Malformed case " + c + " direct chunk=" + chunkSize,
					expected, decodeChunked(input, chunkSize, true));
			}
		}
	}

	@Test
	public void testMixedModeBuilderIdempotentFinishAndOverflowGuard() {
		// 1. Repeated finishUtf8() is strictly idempotent (only 1 U+FFFD emitted)
		CodePointBuffer.Builder b1 = CodePointBuffer.builder(4);
		b1.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xE2, (byte) 0x82 }));
		b1.finishUtf8();
		b1.finishUtf8();
		b1.appendUtf8(ByteBuffer.allocate(0));
		assertEquals("a\uFFFD", CodePointCharStream.fromBuffer(b1.build()).toString());

		// 2. Switching appendUtf8 (pending bytes) -> append(CharBuffer) auto-flushes U+FFFD cleanly
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(4);
		b2.appendUtf8(ByteBuffer.wrap(new byte[] { 'x', (byte) 0xF0, (byte) 0x9F }));
		b2.append(CharBuffer.wrap("yz"));
		assertEquals("x\uFFFDyz", CodePointCharStream.fromBuffer(b2.build()).toString());

		// 3. Switching appendChunk (lone high surrogate) -> appendUtf8 auto-flushes surrogate cleanly
		CodePointBuffer.Builder b3 = CodePointBuffer.builder(4);
		b3.appendChunk(new char[] { '\uD83D' }, 0, 1);
		b3.appendUtf8(ByteBuffer.wrap("ab\u00E9".getBytes(StandardCharsets.UTF_8)));
		CodePointCharStream cs3 = CodePointCharStream.fromBuffer(b3.build());
		assertEquals(Arrays.asList(0xD83D, (int) 'a', (int) 'b', 0x00E9), readAllCodePoints(cs3));

		// 4. Overflow guard on MAX_ARRAY_SIZE
		try {
			CodePointBuffer.Builder.computeNewCapacity(1024, CodePointBuffer.Builder.MAX_ARRAY_SIZE, 1);
			fail("Expected OutOfMemoryError on MAX_ARRAY_SIZE overflow");
		}
		catch (OutOfMemoryError expected) {
		}

		// 5. Interleaved appendUtf8 -> append(CharBuffer) -> appendUtf8 must never splice across UTF-16 boundary
		CodePointBuffer.Builder b4 = CodePointBuffer.builder(8);
		b4.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0xE2, (byte) 0x82 }));
		b4.append(CharBuffer.wrap("mid"));
		b4.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0xAC, 'z' }));
		assertEquals("\uFFFDmid\uFFFDz", CodePointCharStream.fromBuffer(b4.build()).toString());
	}

	@Test
	public void testAtomicPositionAndBuilderStrongExceptionSafetyOnOom() throws Exception {
		// 1. tryCopyHeapAscii: read-only returns null, non-ASCII returns null without advancing, ASCII copies & advances
		ByteBuffer ro = ByteBuffer.wrap("abc".getBytes(StandardCharsets.US_ASCII)).asReadOnlyBuffer();
		assertNull(CodePointUtf8ChunkDecoder.tryCopyHeapAscii(ro));
		assertEquals(0, ro.position());
		ByteBuffer nonAscii = ByteBuffer.wrap("a\u00E9b".getBytes(StandardCharsets.UTF_8));
		assertNull(CodePointUtf8ChunkDecoder.tryCopyHeapAscii(nonAscii));
		assertEquals(0, nonAscii.position());
		ByteBuffer pure = ByteBuffer.wrap("hello".getBytes(StandardCharsets.US_ASCII));
		CodePointBuffer copied = CodePointUtf8ChunkDecoder.tryCopyHeapAscii(pure);
		assertNotNull(copied);
		assertEquals(pure.limit(), pure.position());
		assertEquals("hello", CodePointCharStream.fromBuffer(copied).toString());

		// 2. Atomic ByteBuffer.position() + utf8Pending on mid-decode exception (heap & direct):
		//    install a read-only CharBuffer in Type.CHAR so ensureRemaining succeeds without reallocating
		//    and the first write throws ReadOnlyBufferException, then swap in a writable buffer and resume!
		Field charBufField = CodePointBuffer.Builder.class.getDeclaredField("charBuffer");
		charBufField.setAccessible(true);

		// 2a. Heap ASCII burst fails before writing: position stays at startPos (offset 2 in sliced buffer)
		byte[] padAscii = new byte[] { 'X', 'X', 'a', 'b', 'c', 'Y' };
		ByteBuffer heapAscii = ByteBuffer.wrap(padAscii, 2, 3);
		CodePointBuffer.Builder bAscii = CodePointBuffer.builder(8);
		bAscii.append(CharBuffer.wrap("\u0100")); // promote to Type.CHAR
		charBufField.set(bAscii, CharBuffer.wrap(new char[16]).asReadOnlyBuffer());
		try {
			bAscii.appendUtf8(heapAscii);
			fail("Expected ReadOnlyBufferException");
		}
		catch (ReadOnlyBufferException expected) {
		}
		assertEquals("ASCII failure must not consume source bytes", 2, heapAscii.position());
		assertEquals(0, bAscii.utf8Pending);

		// 2b. In-chunk 3-byte UTF-8 (E2 82 AC): failure leaves position at 0 and utf8Pending == 0;
		//     cross-chunk split ([E2, 82] then [AC]): failure on AC leaves position at 0 with E2,82 in utf8Pending;
		//     resuming on a writable CharBuffer yields exact "\u20AC" with zero lost or duplicated bytes!
		for (boolean direct : new boolean[] { false, true }) {
			byte[] euro = new byte[] { (byte) 0xE2, (byte) 0x82, (byte) 0xAC };
			ByteBuffer src = direct ? ByteBuffer.allocateDirect(3) : ByteBuffer.allocate(3);
			src.put(euro);
			src.flip();
			CodePointBuffer.Builder b = CodePointBuffer.builder(8);
			b.append(CharBuffer.wrap("\u0100"));
			charBufField.set(b, CharBuffer.wrap(new char[16]).asReadOnlyBuffer());
			try {
				b.appendUtf8(src);
				fail("Expected ReadOnlyBufferException on in-chunk euro");
			}
			catch (ReadOnlyBufferException expected) {
			}
			assertEquals("In-chunk failure must leave position at 0 (direct=" + direct + ")", 0, src.position());
			assertEquals(0, b.utf8Pending);
			charBufField.set(b, CharBuffer.allocate(16));
			b.appendUtf8(src);
			assertEquals(3, src.position());
			assertEquals("\u20AC", CodePointCharStream.fromBuffer(b.build()).toString());

			// Cross-chunk split: chunk 1 records E2 82 in pending (no write); chunk 2 fails on AC without consuming AC
			ByteBuffer c1 = direct ? ByteBuffer.allocateDirect(2) : ByteBuffer.allocate(2);
			c1.put(new byte[] { (byte) 0xE2, (byte) 0x82 }).flip();
			ByteBuffer c2 = direct ? ByteBuffer.allocateDirect(1) : ByteBuffer.allocate(1);
			c2.put(new byte[] { (byte) 0xAC }).flip();
			CodePointBuffer.Builder bSplit = CodePointBuffer.builder(8);
			bSplit.append(CharBuffer.wrap("\u0100"));
			charBufField.set(bSplit, CharBuffer.wrap(new char[16]).asReadOnlyBuffer());
			bSplit.appendUtf8(c1);
			assertEquals(2, c1.position());
			assertTrue(bSplit.utf8Pending != 0);
			try {
				bSplit.appendUtf8(c2);
				fail("Expected ReadOnlyBufferException on split euro");
			}
			catch (ReadOnlyBufferException expected) {
			}
			assertEquals("Split failure on 3rd byte must rewind position to 0 (direct=" + direct + ")", 0, c2.position());
			assertTrue(bSplit.utf8Pending != 0);
			charBufField.set(bSplit, CharBuffer.allocate(16));
			bSplit.appendUtf8(c2);
			assertEquals(1, c2.position());
			assertEquals("\u20AC", CodePointCharStream.fromBuffer(bSplit.build()).toString());
		}

		// 2c. Heap truncated 2-byte prefix (E2) followed by ASCII 'x': failure on U+FFFD keeps E2 in pending & pos at 'x'
		ByteBuffer truncSrc = ByteBuffer.wrap(new byte[] { (byte) 0xE2, 'x' });
		CodePointBuffer.Builder bTrunc = CodePointBuffer.builder(8);
		bTrunc.append(CharBuffer.wrap("\u0100"));
		charBufField.set(bTrunc, CharBuffer.wrap(new char[16]).asReadOnlyBuffer());
		try {
			bTrunc.appendUtf8(truncSrc);
			fail("Expected ReadOnlyBufferException on U+FFFD");
		}
		catch (ReadOnlyBufferException expected) {
		}
		assertEquals(1, truncSrc.position());
		assertTrue(bTrunc.utf8Pending != 0);
		charBufField.set(bTrunc, CharBuffer.allocate(16));
		bTrunc.appendUtf8(truncSrc);
		assertEquals("\uFFFDx", CodePointCharStream.fromBuffer(bTrunc.build()).toString());

		// 2d. Heap invalid lead byte (0xFF) fails without advancing position
		ByteBuffer badLead = ByteBuffer.wrap(new byte[] { (byte) 0xFF, 'z' });
		CodePointBuffer.Builder bBad = CodePointBuffer.builder(8);
		bBad.append(CharBuffer.wrap("\u0100"));
		charBufField.set(bBad, CharBuffer.wrap(new char[16]).asReadOnlyBuffer());
		try {
			bBad.appendUtf8(badLead);
			fail("Expected ReadOnlyBufferException on invalid lead");
		}
		catch (ReadOnlyBufferException expected) {
		}
		assertEquals(0, badLead.position());

		// 3. CodePointBuffer.Builder upgrade methods allocate strictly before flip() -> strong exception safety on OOM
		Method byteToChar = CodePointBuffer.Builder.class.getDeclaredMethod("byteToCharBuffer", int.class);
		Method byteToInt = CodePointBuffer.Builder.class.getDeclaredMethod("byteToIntBuffer", int.class);
		Method charToInt = CodePointBuffer.Builder.class.getDeclaredMethod("charToIntBuffer", int.class);
		byteToChar.setAccessible(true);
		byteToInt.setAccessible(true);
		charToInt.setAccessible(true);

		CodePointBuffer.Builder up1 = CodePointBuffer.builder(8);
		up1.append(CharBuffer.wrap("abc"));
		try {
			byteToChar.invoke(up1, Integer.MAX_VALUE);
			fail("Expected OOM in byteToCharBuffer");
		}
		catch (InvocationTargetException e) {
			assertTrue(e.getCause() instanceof OutOfMemoryError);
		}
		assertEquals(CodePointBuffer.Type.BYTE, up1.getType());
		assertEquals(3, up1.getByteBuffer().position());
		assertEquals(up1.getByteBuffer().capacity(), up1.getByteBuffer().limit());
		assertEquals("abc", CodePointCharStream.fromBuffer(up1.build()).toString());

		CodePointBuffer.Builder up2 = CodePointBuffer.builder(8);
		up2.append(CharBuffer.wrap("xyz"));
		try {
			byteToInt.invoke(up2, Integer.MAX_VALUE);
			fail("Expected OOM in byteToIntBuffer");
		}
		catch (InvocationTargetException e) {
			assertTrue(e.getCause() instanceof OutOfMemoryError);
		}
		assertEquals(CodePointBuffer.Type.BYTE, up2.getType());
		assertEquals(3, up2.getByteBuffer().position());
		assertEquals("xyz", CodePointCharStream.fromBuffer(up2.build()).toString());

		CodePointBuffer.Builder up3 = CodePointBuffer.builder(8);
		up3.append(CharBuffer.wrap("a\u20ACb"));
		try {
			charToInt.invoke(up3, Integer.MAX_VALUE);
			fail("Expected OOM in charToIntBuffer");
		}
		catch (InvocationTargetException e) {
			assertTrue(e.getCause() instanceof OutOfMemoryError);
		}
		assertEquals(CodePointBuffer.Type.CHAR, up3.getType());
		assertEquals(3, up3.getCharBuffer().position());
		assertEquals("a\u20ACb", CodePointCharStream.fromBuffer(up3.build()).toString());
	}

	@Test
	public void testDirectCharsetsAndLargeCharsetDecoderOverflowLoops() {
		// Direct ISO_8859_1
		ByteBuffer dLat = ByteBuffer.allocateDirect(4);
		dLat.put(new byte[] { 'a', (byte) 0xE9, (byte) 0xFF, 'z' }).flip();
		assertEquals("a\u00E9\u00FFz", CharStreams.fromByteBuffer(dLat, StandardCharsets.ISO_8859_1).toString());
		assertEquals(4, dLat.position());

		// Direct US_ASCII (pure & malformed -> CharsetDecoder)
		ByteBuffer dAsc = ByteBuffer.allocateDirect(4);
		dAsc.put("test".getBytes(StandardCharsets.US_ASCII)).flip();
		assertEquals("test", CharStreams.fromByteBuffer(dAsc, StandardCharsets.US_ASCII).toString());
		ByteBuffer dBadAsc = ByteBuffer.allocateDirect(3);
		dBadAsc.put(new byte[] { 'x', (byte) 0x80, 'y' }).flip();
		assertEquals("x\uFFFDy", CharStreams.fromByteBuffer(dBadAsc, StandardCharsets.US_ASCII).toString());

		// Large > 5,000-char direct UTF-16BE exercising drainDecoderStep overflow loop & flushDecoder
		StringBuilder sb = new StringBuilder(5200);
		for (int i = 0; i < 2600; i++) {
			sb.append("a\u20AC");
		}
		String expected = sb.toString();
		byte[] u16 = expected.getBytes(StandardCharsets.UTF_16BE);
		ByteBuffer dU16 = ByteBuffer.allocateDirect(u16.length);
		dU16.put(u16).flip();
		CodePointCharStream cs = CharStreams.fromByteBuffer(dU16, StandardCharsets.UTF_16BE, "big16");
		assertEquals(dU16.limit(), dU16.position());
		assertEquals(expected, cs.toString());

		// REPORT mode via fromChannel exercises drainDecoderStep error throwing
		try {
			CharStreams.fromChannel(
				java.nio.channels.Channels.newChannel(new java.io.ByteArrayInputStream(new byte[] { (byte) 0xFF })),
				StandardCharsets.UTF_8, 64, java.nio.charset.CodingErrorAction.REPORT, "bad", -1L);
			fail("Expected CharacterCodingException in REPORT mode");
		}
		catch (java.nio.charset.CharacterCodingException expectedEx) {
		}
		catch (java.io.IOException unexpected) {
			fail("Expected CharacterCodingException, got " + unexpected);
		}
	}
}
