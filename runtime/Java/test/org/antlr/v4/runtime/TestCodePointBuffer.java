/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestCodePointBuffer {
	@Test
	public void withBytes() {
		ByteBuffer bb = ByteBuffer.wrap(new byte[]{65, 66, 67});
		CodePointBuffer buf = CodePointBuffer.withBytes(bb);
		assertEquals(0, buf.position());
		assertEquals(3, buf.remaining());
		assertEquals(65, buf.get(0));
		assertEquals(66, buf.get(1));
		buf.position(1);
		assertEquals(1, buf.position());
		assertEquals(2, buf.remaining());
	}

	@Test
	public void withChars() {
		CharBuffer cb = CharBuffer.wrap(new char[]{'x', 'y'});
		CodePointBuffer buf = CodePointBuffer.withChars(cb);
		assertEquals(2, buf.remaining());
		assertEquals('x', buf.get(0));
		assertEquals('y', buf.get(1));
	}

	@Test
	public void withInts() {
		IntBuffer ib = IntBuffer.wrap(new int[]{0x1F4A9, 0x61});
		CodePointBuffer buf = CodePointBuffer.withInts(ib);
		assertEquals(2, buf.remaining());
		assertEquals(0x1F4A9, buf.get(0));
		assertEquals(0x61, buf.get(1));
	}

	@Test
	public void computeCapacityCoversSmallGrowthClampingAndOverflow() {
		assertEquals(16, CodePointBuffer.Builder.computeNewCapacity(0, 0, 1));
		assertEquals(16, CodePointBuffer.Builder.computeNewCapacity(4, 4, 1));
		assertEquals(200, CodePointBuffer.Builder.computeNewCapacity(100, 100, 1));
		assertEquals(250, CodePointBuffer.Builder.computeNewCapacity(100, 80, 170));
		assertEquals(1_572_864, CodePointBuffer.Builder.computeNewCapacity(1 << 20, 1 << 20, 1));
		assertEquals(CodePointBuffer.Builder.MAX_ARRAY_SIZE,
			CodePointBuffer.Builder.computeNewCapacity(1_600_000_000, 1_600_000_000, 100));
		try {
			CodePointBuffer.Builder.computeNewCapacity(
				CodePointBuffer.Builder.MAX_ARRAY_SIZE, CodePointBuffer.Builder.MAX_ARRAY_SIZE, 1);
			org.junit.Assert.fail("Expected OutOfMemoryError on computeNewCapacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}

		assertEquals(32, CodePointBuffer.Builder.computeUpgradeCapacity(10, 5, 32));
		assertEquals(40, CodePointBuffer.Builder.computeUpgradeCapacity(10, 30, 16));
		assertEquals(CodePointBuffer.Builder.MAX_ARRAY_SIZE,
			CodePointBuffer.Builder.computeUpgradeCapacity(100, 100, Integer.MAX_VALUE));
		try {
			CodePointBuffer.Builder.computeUpgradeCapacity(CodePointBuffer.Builder.MAX_ARRAY_SIZE, 1, 16);
			org.junit.Assert.fail("Expected OutOfMemoryError on computeUpgradeCapacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}

		assertNotNull(CodePointBuffer.builder(0));
		assertNotNull(CodePointBuffer.builder(1));
	}

	@Test
	public void builderAsciiStaysByte() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(8);
		CharBuffer cb = CharBuffer.allocate(3);
		cb.put("abc");
		cb.flip();
		builder.append(cb);
		CodePointBuffer buf = builder.build();
		assertEquals(3, buf.remaining());
		assertEquals('a', buf.get(0));
		assertEquals('b', buf.get(1));
		assertEquals('c', buf.get(2));

		CodePointCharStream stream = CodePointCharStream.fromBuffer(buf);
		assertTrue(stream.getInternalStorage() instanceof byte[]);
	}

	@Test
	public void builderBmpUpgradesToChar() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(4);
		CharBuffer cb = CharBuffer.allocate(2);
		cb.put("\u611B\u597D");
		cb.flip();
		builder.append(cb);
		CodePointBuffer buf = builder.build();
		assertEquals(2, buf.remaining());
		assertEquals(0x611B, buf.get(0));
		assertEquals(0x597D, buf.get(1));

		CodePointCharStream stream = CodePointCharStream.fromBuffer(buf);
		assertTrue(stream.getInternalStorage() instanceof char[]);
	}

	@Test
	public void builderSmpUpgradesToInt() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(4);
		String emoji = new StringBuilder().appendCodePoint(0x1F600).toString();
		CharBuffer cb = CharBuffer.allocate(emoji.length());
		cb.put(emoji);
		cb.flip();
		builder.append(cb);
		CodePointBuffer buf = builder.build();
		assertEquals(1, buf.remaining());
		assertEquals(0x1F600, buf.get(0));

		CodePointCharStream stream = CodePointCharStream.fromBuffer(buf);
		assertTrue(stream.getInternalStorage() instanceof int[]);
	}

	@Test
	public void builderStringAppendMatchesCharBufferAppendForAllStorageTypes() {
		assertEquivalentAppendPaths("ascii-only-0123");
		assertEquivalentAppendPaths("");
		assertEquivalentAppendPaths("\u0100\u4E2D\u0101");
		assertEquivalentAppendPaths(
			"\u0100" + new StringBuilder().appendCodePoint(0x1F600).toString());
		assertEquivalentAppendPaths(
			"A" + new StringBuilder().appendCodePoint(0x1F600).append("B").toString());
		assertEquivalentAppendPaths(new String(new char[] {'A', '\uD83D', 'B'}));
		assertEquivalentAppendPaths(new String(new char[] {'A', '\uD83D', '\uD83D'}));
		assertEquivalentAppendPaths(new String(new char[] {'\uD83D'}));
		assertEquivalentAppendPaths(new String(new char[] {'\uD83D', '\uD83D', '\uDE00'}));
	}

	@Test
	public void builderAppendAcceptsReadOnlyStringWrappedCharBuffer() {
		// CharBuffer.wrap(String) is read-only and hasArray()==false; this used to throw.
		String input = "A\u4E2D" + new StringBuilder().appendCodePoint(0x1F600).toString();
		CodePointBuffer.Builder builder = CodePointBuffer.builder(input.length());
		CharBuffer readOnly = CharBuffer.wrap(input);
		assertFalse(readOnly.hasArray());
		builder.append(readOnly);
		assertEquals(0, readOnly.remaining());
		assertEquals(input, CodePointCharStream.fromBuffer(builder.build()).toString());
	}

	@Test
	public void builderStringAppendContinuesAcrossStorageTypes() {
		// BYTE then BMP upgrade on a later append
		CodePointBuffer.Builder byteThenChar = CodePointBuffer.builder(1);
		byteThenChar.append("AB");
		byteThenChar.append("\u0100");
		assertEquals("AB\u0100", CodePointCharStream.fromBuffer(byteThenChar.build()).toString());

		// CHAR then CHAR
		CodePointBuffer.Builder charBuilder = CodePointBuffer.builder(1);
		charBuilder.append("\u0100");
		charBuilder.append("\u0101");
		assertEquals("\u0100\u0101", CodePointCharStream.fromBuffer(charBuilder.build()).toString());

		// INT then BMP
		CodePointBuffer.Builder intBuilder = CodePointBuffer.builder(1);
		String emoji = new StringBuilder().appendCodePoint(0x1F600).toString();
		intBuilder.append(emoji);
		intBuilder.append("Z");
		assertEquals(emoji + "Z", CodePointCharStream.fromBuffer(intBuilder.build()).toString());

		// BYTE then SMP upgrade on a later append
		CodePointBuffer.Builder byteThenInt = CodePointBuffer.builder(2);
		byteThenInt.append("xy");
		byteThenInt.append(emoji);
		assertEquals("xy" + emoji, CodePointCharStream.fromBuffer(byteThenInt.build()).toString());
	}

	@Test
	public void builderAppendDoesNotPairSurrogatesAcrossCalls() {
		// Each append is a complete UTF-16 sequence: a high left at the end of
		// one call is stored as a lone unit and must not pair with a later low.
		CodePointBuffer.Builder stringBuilder = CodePointBuffer.builder(2);
		stringBuilder.append(new String(new char[] {'\uD83D'}));
		stringBuilder.append(new String(new char[] {'\uDE00'}));
		CodePointBuffer stringBuf = stringBuilder.build();
		assertEquals(2, stringBuf.remaining());
		assertEquals(0xD83D, stringBuf.get(0));
		assertEquals(0xDE00, stringBuf.get(1));

		CodePointBuffer.Builder arrayBuilder = CodePointBuffer.builder(2);
		arrayBuilder.append(CharBuffer.wrap(new char[] {'\uD83D'}));
		arrayBuilder.append(CharBuffer.wrap(new char[] {'\uDE00'}));
		CodePointBuffer arrayBuf = arrayBuilder.build();
		assertEquals(2, arrayBuf.remaining());
		assertEquals(0xD83D, arrayBuf.get(0));
		assertEquals(0xDE00, arrayBuf.get(1));

		CodePointBuffer.Builder wrapBuilder = CodePointBuffer.builder(2);
		wrapBuilder.append(CharBuffer.wrap(new String(new char[] {'\uD83D'})));
		wrapBuilder.append(CharBuffer.wrap(new String(new char[] {'\uDE00'})));
		CodePointBuffer wrapBuf = wrapBuilder.build();
		assertEquals(2, wrapBuf.remaining());
		assertEquals(0xD83D, wrapBuf.get(0));
		assertEquals(0xDE00, wrapBuf.get(1));
	}

	@Test
	public void builderAppendPairsSurrogatesWithinASingleCall() {
		String emoji = new StringBuilder().appendCodePoint(0x1F600).toString();
		CodePointBuffer.Builder b = CodePointBuffer.builder(2);
		b.append(emoji);
		CodePointBuffer buf = b.build();
		assertEquals(1, buf.remaining());
		assertEquals(0x1F600, buf.get(0));
	}

	@Test
	public void builderAppendLoneLowSurrogateIsStoredAsCodeUnit() {
		assertEquivalentAppendPaths(new String(new char[] {'\uDE00'}));
		CodePointBuffer.Builder b = CodePointBuffer.builder(1);
		b.append(new String(new char[] {'A', '\uDE00', 'B'}));
		CodePointBuffer buf = b.build();
		assertEquals(3, buf.remaining());
		assertEquals('A', buf.get(0));
		assertEquals(0xDE00, buf.get(1));
		assertEquals('B', buf.get(2));
	}

	@Test
	public void builderAppendConsumesCharBufferPosition() {
		CharBuffer cb = CharBuffer.wrap("abcd".toCharArray());
		cb.position(1);
		cb.limit(3); // "bc"
		CodePointBuffer.Builder builder = CodePointBuffer.builder(2);
		builder.append(cb);
		assertEquals(3, cb.position());
		assertEquals(0, cb.remaining());
		assertEquals("bc", CodePointCharStream.fromBuffer(builder.build()).toString());
	}

	@Test
	public void builderMixedAsciiThenBmp() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(4);
		CharBuffer a = CharBuffer.allocate(1);
		a.put("A");
		a.flip();
		builder.append(a);
		CharBuffer b = CharBuffer.allocate(1);
		b.put("\u4E2D");
		b.flip();
		builder.append(b);
		CodePointBuffer buf = builder.build();
		assertEquals(2, buf.remaining());
		assertEquals('A', buf.get(0));
		assertEquals(0x4E2D, buf.get(1));
	}

	@Test
	public void builderEnsureRemainingGrows() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(1);
		CharBuffer cb = CharBuffer.allocate(20);
		cb.put("abcdefghijklmnopqrst");
		cb.flip();
		builder.append(cb);
		CodePointBuffer buf = builder.build();
		assertEquals(20, buf.remaining());
		assertEquals('a', buf.get(0));
		assertEquals('t', buf.get(19));
	}

	@Test
	public void fromBufferPreservesName() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(2);
		CharBuffer cb = CharBuffer.allocate(1);
		cb.put("Z");
		cb.flip();
		builder.append(cb);
		CodePointCharStream s = CodePointCharStream.fromBuffer(builder.build(), "named");
		assertEquals("named", s.getSourceName());
		assertEquals(1, s.size());
	}

	@Test
	public void builderAccessorsAndEnsureRemainingAllTypes() throws Exception {
		// ASCII path: getType/getByteBuffer via package-private methods (same package)
		CodePointBuffer.Builder b1 = CodePointBuffer.builder(1);
		assertEquals(CodePointBuffer.Type.BYTE, b1.getType());
		assertNotNull(b1.getByteBuffer());
		CharBuffer ascii = CharBuffer.allocate(8);
		ascii.put("abcdefgh");
		ascii.flip();
		b1.append(ascii); // grows via ensureRemaining BYTE
		CodePointBuffer built1 = b1.build();
		assertEquals(8, built1.remaining());
		built1.position(2);
		assertEquals(2, built1.position());
		assertEquals(6, built1.remaining());
		assertEquals('c', built1.get(2));

		// BMP path: CHAR ensureRemaining growth
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(1);
		CharBuffer bmp = CharBuffer.allocate(4);
		bmp.put("\u0100\u0101\u0102\u0103");
		bmp.flip();
		b2.append(bmp);
		assertEquals(CodePointBuffer.Type.CHAR, b2.getType());
		assertNotNull(b2.getCharBuffer());
		CodePointBuffer built2 = b2.build();
		assertEquals(4, built2.remaining());
		built2.position(1);
		assertEquals(0x0101, built2.get(1));

		// SMP path: INT ensureRemaining growth + split surrogates across appends
		CodePointBuffer.Builder b3 = CodePointBuffer.builder(1);
		String emoji = new StringBuilder().appendCodePoint(0x1F600).appendCodePoint(0x1F601).toString();
		CharBuffer smp = CharBuffer.allocate(emoji.length());
		smp.put(emoji);
		smp.flip();
		b3.append(smp);
		assertEquals(CodePointBuffer.Type.INT, b3.getType());
		assertNotNull(b3.getIntBuffer());
		// force ensureRemaining on INT by appending more
		String more = new StringBuilder().appendCodePoint(0x1F602).appendCodePoint(0x1F603)
			.appendCodePoint(0x1F604).toString();
		CharBuffer moreCb = CharBuffer.allocate(more.length());
		moreCb.put(more);
		moreCb.flip();
		b3.append(moreCb);
		CodePointBuffer built3 = b3.build();
		assertEquals(5, built3.remaining());
		built3.position(0);
		assertEquals(0x1F600, built3.get(0));
		assertEquals(0, built3.arrayOffset());
	}

	@Test
	public void withIntsPositionAndArrayOffset() {
		IntBuffer ib = IntBuffer.wrap(new int[]{0x61, 0x62, 0x63});
		CodePointBuffer buf = CodePointBuffer.withInts(ib);
		assertEquals(3, buf.remaining());
		buf.position(1);
		assertEquals(1, buf.position());
		assertEquals(2, buf.remaining());
		assertEquals(0x62, buf.get(1));
		assertEquals(0, buf.arrayOffset());
	}

	@Test
	public void builderDanglingSurrogatesAndByteToIntUpgrade() {
		// high surrogate then non-low (dangling) on INT path
		CodePointBuffer.Builder b = CodePointBuffer.builder(8);
		// start with high surrogate alone then a BMP char via INT path after upgrade
		String highThenBmp = new String(new char[] { '\uD83D', 'A' }); // high + 'A' not low
		CharBuffer cb = CharBuffer.wrap(highThenBmp.toCharArray());
		b.append(cb);
		CodePointBuffer built = b.build();
		assertTrue(built.remaining() >= 1);

		// byte path upgrading to INT when high surrogate seen from ASCII buffer
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(4);
		CharBuffer ascii = CharBuffer.wrap("ab".toCharArray());
		b2.append(ascii);
		// now append high surrogate to force byte->int
		String emoji = new StringBuilder().appendCodePoint(0x1F4A9).toString();
		b2.append(CharBuffer.wrap(emoji.toCharArray()));
		CodePointBuffer built2 = b2.build();
		assertEquals(CodePointBuffer.Type.INT, built2.getType());
		assertTrue(built2.remaining() >= 3);

		// char path upgrading to INT
		CodePointBuffer.Builder b3 = CodePointBuffer.builder(2);
		b3.append(CharBuffer.wrap("\u0100\u0101".toCharArray()));
		assertEquals(CodePointBuffer.Type.CHAR, b3.getType());
		b3.append(CharBuffer.wrap(emoji.toCharArray()));
		assertEquals(CodePointBuffer.Type.INT, b3.getType());
		CodePointBuffer built3 = b3.build();
		assertTrue(built3.remaining() >= 3);

		// dangling high surrogate at end of INT append
		CodePointBuffer.Builder b4 = CodePointBuffer.builder(2);
		b4.append(CharBuffer.wrap(new char[] { '\uD83D' })); // lone high
		CodePointBuffer built4 = b4.build();
		assertTrue(built4.remaining() >= 1);

		// high then another high (dangling then new high)
		CodePointBuffer.Builder b5 = CodePointBuffer.builder(4);
		b5.append(CharBuffer.wrap(new char[] { '\uD83D', '\uD83D', '\uDE00' }));
		CodePointBuffer built5 = b5.build();
		assertTrue(built5.remaining() >= 1);

		// ensureRemaining on each type after small initial capacity
		CodePointBuffer.Builder b6 = CodePointBuffer.builder(1);
		b6.ensureRemaining(64);
		b6.append(CharBuffer.wrap("xy".toCharArray()));
		b6.ensureRemaining(128);
		assertNotNull(b6.build());
	}

	/**
	 * Asserts that {@link CodePointBuffer.Builder#append(String)},
	 * array-backed {@link CharBuffer}, and read-only
	 * {@link CharBuffer#wrap(CharSequence)} produce identical compact storage.
	 */
	private static void assertEquivalentAppendPaths(String input) {
		CodePointBuffer stringBuffer = buildViaString(input);
		CodePointBuffer arrayBuffer = buildViaArrayCharBuffer(input);
		CodePointBuffer wrapBuffer = buildViaWrappedString(input);

		assertBuffersEqual(arrayBuffer, stringBuffer);
		assertBuffersEqual(arrayBuffer, wrapBuffer);
		assertEquals(
			CodePointCharStream.fromBuffer(arrayBuffer).toString(),
			CodePointCharStream.fromBuffer(stringBuffer).toString());
		assertEquals(
			CodePointCharStream.fromBuffer(arrayBuffer).toString(),
			CodePointCharStream.fromBuffer(wrapBuffer).toString());
	}

	private static CodePointBuffer buildViaString(String input) {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(Math.max(1, input.length()));
		builder.append(input);
		return builder.build();
	}

	private static CodePointBuffer buildViaArrayCharBuffer(String input) {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(Math.max(1, input.length()));
		builder.append(CharBuffer.wrap(input.toCharArray()));
		return builder.build();
	}

	private static CodePointBuffer buildViaWrappedString(String input) {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(Math.max(1, input.length()));
		CharBuffer wrapped = CharBuffer.wrap(input);
		assertFalse("CharBuffer.wrap(String) should be a non-array view", wrapped.hasArray());
		builder.append(wrapped);
		return builder.build();
	}

	@Test
	public void appendNonArrayCharBufferWhileCharTyped() {
		CodePointBuffer.Builder builder = CodePointBuffer.builder(4);
		builder.append(CharBuffer.wrap(new char[] { '\u0100' }));
		assertEquals(CodePointBuffer.Type.CHAR, builder.getType());
		CharBuffer view = CharBuffer.wrap("ab");
		assertFalse(view.hasArray());
		builder.append(view);
		assertEquals(CodePointBuffer.Type.CHAR, builder.getType());
		assertEquals("\u0100ab", CodePointCharStream.fromBuffer(builder.build()).toString());
	}

	private static void assertBuffersEqual(CodePointBuffer expected, CodePointBuffer actual) {
		assertEquals(expected.getType(), actual.getType());
		assertEquals(expected.remaining(), actual.remaining());
		for (int i = 0; i < expected.remaining(); i++) {
			assertEquals(expected.get(i), actual.get(i));
		}
	}
}
