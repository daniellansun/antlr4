/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Parity of the zero-decode ISO-8859-1 / ASCII drain in
 * {@link CharStreams#bufferFromChannel} against the plain streaming
 * {@link CharsetDecoder} loop it replaces.
 */
public class TestCharStreamsChannelFastDrain {
	private static final Charset[] FAST = {
		StandardCharsets.UTF_8, StandardCharsets.US_ASCII, StandardCharsets.ISO_8859_1
	};
	private static final CodingErrorAction[] ACTIONS = {
		CodingErrorAction.REPLACE, CodingErrorAction.IGNORE, CodingErrorAction.REPORT
	};

	/** Channel serving at most {@code maxChunk} bytes per read, optionally interleaving empty reads. */
	private static final class ChunkedChannel implements ReadableByteChannel {
		private final byte[] data;
		private final int maxChunk;
		private final boolean emptyReads;
		private int pos;
		private boolean open = true;
		private boolean lastWasEmpty;

		ChunkedChannel(byte[] data, int maxChunk, boolean emptyReads) {
			this.data = data;
			this.maxChunk = maxChunk;
			this.emptyReads = emptyReads;
		}

		@Override
		public int read(ByteBuffer dst) throws IOException {
			if (!open) {
				throw new IOException("closed");
			}
			if (pos == data.length) {
				return -1;
			}
			if (emptyReads && !lastWasEmpty) {
				lastWasEmpty = true;
				return 0;
			}
			lastWasEmpty = false;
			int n = Math.min(Math.min(maxChunk, dst.remaining()), data.length - pos);
			dst.put(data, pos, n);
			pos += n;
			return n;
		}

		@Override public boolean isOpen() { return open; }
		@Override public void close() { open = false; }
	}

	/** The pre-fast-drain decoder loop, kept verbatim as the parity oracle. */
	private static CodePointBuffer reference(ReadableByteChannel channel, Charset charset, int bufferSize,
											 CodingErrorAction action, int initialSize) throws IOException
	{
		ByteBuffer in = ByteBuffer.allocate(bufferSize);
		char[] outChars = new char[bufferSize];
		CharBuffer out = CharBuffer.wrap(outChars);
		CodePointBuffer.Builder builder = CodePointBuffer.builder(initialSize);
		CharsetDecoder decoder = charset.newDecoder().onMalformedInput(action).onUnmappableCharacter(action);
		boolean eof = false;
		while (!eof) {
			eof = channel.read(in) == -1;
			in.flip();
			CoderResult result;
			do {
				result = decoder.decode(in, out, eof);
				if (result.isError() && action.equals(CodingErrorAction.REPORT)) {
					result.throwException();
				}
				out.flip();
				builder.appendChunk(outChars, 0, out.remaining());
				out.clear();
			} while (result.isOverflow());
			in.compact();
		}
		CoderResult flush;
		do {
			flush = decoder.flush(out);
			if (flush.isError() && action.equals(CodingErrorAction.REPORT)) {
				flush.throwException();
			}
			out.flip();
			builder.appendChunk(outChars, 0, out.remaining());
			out.clear();
		} while (flush.isOverflow());
		return builder.build();
	}

	private static int[] codePoints(CodePointBuffer buffer) {
		CodePointCharStream cs = CodePointCharStream.fromBuffer(buffer);
		int[] cps = new int[cs.size()];
		for (int i = 0; i < cps.length; i++) {
			cps[i] = cs.codePointAt(i);
		}
		return cps;
	}

	private static Object decodeOrError(ReadableByteChannel ch, Charset cs, int bufferSize,
										CodingErrorAction action, long inputSize, boolean useReference)
	{
		try {
			CodePointBuffer b = useReference
				? reference(ch, cs, bufferSize, action, inputSize == -1 ? bufferSize : (int) inputSize)
				: CharStreams.bufferFromChannel(ch, cs, bufferSize, action, inputSize);
			return b;
		}
		catch (IOException e) {
			return e.getClass();
		}
	}

	private static void assertParity(byte[] data, Charset cs, CodingErrorAction action, int bufferSize,
									 long inputSize, int maxChunk, boolean emptyReads)
	{
		String ctx = cs + "/" + action + "/buf=" + bufferSize + "/hint=" + inputSize + "/chunk=" + maxChunk
			+ "/empty=" + emptyReads + "/len=" + data.length;
		ChunkedChannel actualChannel = new ChunkedChannel(data, maxChunk, emptyReads);
		Object expected = decodeOrError(new ChunkedChannel(data, maxChunk, emptyReads), cs, bufferSize, action,
			inputSize, true);
		Object actual = decodeOrError(actualChannel, cs, bufferSize, action, inputSize, false);
		assertTrue(ctx + ": channel must be closed", !actualChannel.isOpen());
		if (expected instanceof Class) {
			assertEquals(ctx, expected, actual);
			return;
		}
		assertTrue(ctx + ": unexpected " + actual, actual instanceof CodePointBuffer);
		CodePointBuffer e = (CodePointBuffer) expected;
		CodePointBuffer a = (CodePointBuffer) actual;
		assertEquals(ctx, e.getType(), a.getType());
		assertArrayEquals(ctx, codePoints(e), codePoints(a));
	}

	private static void assertParityAllModes(byte[] data) {
		int[] chunks = {1, 3, 7, 4096, Integer.MAX_VALUE};
		long[] hints = {-1, 0, data.length, Math.max(0, data.length - 1), data.length + 5L};
		for (Charset cs : FAST) {
			for (CodingErrorAction action : ACTIONS) {
				for (int chunk : chunks) {
					for (long hint : hints) {
						assertParity(data, cs, action, 16, hint, chunk, false);
					}
					assertParity(data, cs, action, 4096, -1, chunk, true);
				}
			}
		}
	}

	private static byte[] concat(byte[]... parts) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] p : parts) {
			out.write(p, 0, p.length);
		}
		return out.toByteArray();
	}

	private static byte[] ascii(int len) {
		byte[] b = new byte[len];
		for (int i = 0; i < len; i++) {
			b[i] = (byte) ('a' + i % 26);
		}
		return b;
	}

	@Test
	public void emptyInput() {
		assertParityAllModes(new byte[0]);
	}

	@Test
	public void pureAscii() {
		assertParityAllModes("int x = 42;\r\n".getBytes(StandardCharsets.US_ASCII));
		assertParityAllModes(ascii(20000));
	}

	@Test
	public void latin1HighBytes() {
		byte[] all = new byte[256];
		for (int i = 0; i < all.length; i++) {
			all[i] = (byte) i;
		}
		assertParityAllModes(all);
		assertParityAllModes(concat(ascii(40), new byte[] {(byte) 0xE9}));
	}

	@Test
	public void utf8NonAsciiAtEveryBoundary() {
		byte[] tail = "é漢😀z".getBytes(StandardCharsets.UTF_8);
		for (int prefix = 0; prefix <= 18; prefix++) {
			assertParityAllModes(concat(ascii(prefix), tail, ascii(5)));
		}
		assertParityAllModes(concat(ascii(9000), tail, ascii(9000), tail));
	}

	@Test
	public void malformedAndTruncatedSequences() {
		assertParityAllModes(concat(ascii(17), new byte[] {(byte) 0xFF}, ascii(3)));
		assertParityAllModes(concat(ascii(17), new byte[] {(byte) 0x80, (byte) 0x80}));
		assertParityAllModes(concat(ascii(16), new byte[] {(byte) 0xE6, (byte) 0xBC}));
		assertParityAllModes(concat(ascii(16), new byte[] {(byte) 0xF0, (byte) 0x9F, (byte) 0x98}));
		assertParityAllModes(new byte[] {(byte) 0xC3});
	}

	@Test
	public void randomizedParity() {
		Random random = new Random(0xF24AL);
		for (int round = 0; round < 40; round++) {
			byte[] data = new byte[random.nextInt(300)];
			for (int i = 0; i < data.length; i++) {
				data[i] = (byte) (random.nextInt(10) < 8 ? 'a' + random.nextInt(26) : random.nextInt(256));
			}
			for (Charset cs : FAST) {
				for (CodingErrorAction action : ACTIONS) {
					assertParity(data, cs, action, 8, random.nextBoolean() ? -1 : data.length,
						1 + random.nextInt(64), random.nextBoolean());
				}
			}
		}
	}

	@Test
	public void tinyDecoderBufferStillDecodesTailLongerThanBuffer() throws IOException {
		byte[] data = concat(ascii(3), "ééé漢漢".getBytes(StandardCharsets.UTF_8), ascii(2));
		CodePointBuffer b = CharStreams.bufferFromChannel(new ChunkedChannel(data, 64, false),
			StandardCharsets.UTF_8, 4, CodingErrorAction.REPLACE, data.length);
		assertArrayEquals(new String(data, StandardCharsets.UTF_8).codePoints().toArray(), codePoints(b));
	}

	@Test
	public void asciiResultUsesExactlySizedByteStorage() throws IOException {
		byte[] data = ascii(1000);
		CodePointBuffer b = CharStreams.bufferFromChannel(new ChunkedChannel(data, 100, false),
			StandardCharsets.UTF_8, 64, CodingErrorAction.REPORT, data.length);
		assertEquals(CodePointBuffer.Type.BYTE, b.getType());
		assertEquals(0, b.position());
		assertEquals(1000, b.remaining());
		assertEquals(1000, b.byteArray().length);
	}

	@Test
	public void otherCharsetsUseDecoderPath() {
		byte[] utf16 = "aé漢😀".getBytes(StandardCharsets.UTF_16LE);
		for (CodingErrorAction action : ACTIONS) {
			assertParity(utf16, StandardCharsets.UTF_16LE, action, 16, -1, 3, false);
			assertParity(Arrays.copyOf(utf16, utf16.length - 1), StandardCharsets.UTF_16LE, action, 16, -1, 3, false);
		}
	}

	@Test
	public void reportRaisesCharacterCodingException() throws IOException {
		ChunkedChannel ch = new ChunkedChannel(concat(ascii(5), new byte[] {(byte) 0xFF}), 64, false);
		try {
			CharStreams.bufferFromChannel(ch, StandardCharsets.US_ASCII, 16, CodingErrorAction.REPORT, -1);
			fail("malformed US-ASCII must be reported");
		}
		catch (CharacterCodingException expected) {
			assertTrue(!ch.isOpen());
		}
	}

	@Test
	public void argumentErrorsAreUnchangedAndCloseChannel() throws IOException {
		ChunkedChannel ch = new ChunkedChannel(ascii(4), 64, false);
		try {
			CharStreams.bufferFromChannel(ch, StandardCharsets.UTF_8, -1, CodingErrorAction.REPLACE, -1);
			fail("negative buffer size");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(!ch.isOpen());
		}
		ch = new ChunkedChannel(ascii(4), 64, false);
		try {
			CharStreams.bufferFromChannel(ch, StandardCharsets.ISO_8859_1, 16, CodingErrorAction.REPLACE, -2);
			fail("invalid size hint");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(!ch.isOpen());
		}
		ch = new ChunkedChannel(ascii(4), 64, false);
		try {
			CharStreams.bufferFromChannel(ch, null, 16, CodingErrorAction.REPLACE, -1);
			fail("null charset");
		}
		catch (NullPointerException expected) {
			assertTrue(!ch.isOpen());
		}
		ch = new ChunkedChannel(ascii(4), 64, false);
		try {
			CharStreams.bufferFromChannel(ch, StandardCharsets.UTF_8, 16, null, -1);
			fail("null decodingErrorAction");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(!ch.isOpen());
		}
	}

	@Test
	public void fromChannelEntryPointsAgreeWithStringDecoding() throws IOException {
		String text = "x = \"é\"; // 漢 😀\n";
		byte[] data = text.getBytes(StandardCharsets.UTF_8);
		CharStream s1 = CharStreams.fromChannel(new ChunkedChannel(data, 5, true));
		assertEquals(text, s1.toString());
		CodePointCharStream s2 = CharStreams.fromChannel(new ChunkedChannel(data, 2, false), 8,
			CodingErrorAction.REPLACE, "named");
		assertEquals(text, s2.toString());
		assertEquals("named", s2.getSourceName());
		CharStream s3 = CharStreams.fromChannel(new ChunkedChannel(text.getBytes(StandardCharsets.ISO_8859_1), 3, false),
			StandardCharsets.ISO_8859_1);
		assertEquals(new String(text.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1), s3.toString());
	}
}
