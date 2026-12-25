/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link CodePointCharStream}, {@link CharStreams}, and
 * {@link CodePointBuffer}.
 */
public class TestCovIter1RuntimeCoreCharStreams {

	@Rule
	public TemporaryFolder tmpDir = new TemporaryFolder();

	@Test
	public void testCodePointCharStreamBoundsMethodsAndNegativeSeek() {
		// computeTextLength overflow clamping (L90 clamped > Integer.MAX_VALUE)
		assertEquals(-1, CodePointCharStream.computeTextLength(-10, Integer.MAX_VALUE, -10, Integer.MAX_VALUE));
		assertEquals(-1, CodePointCharStream.computeTextLength(5, 2, 5, 10));

		// Base supportsFlatScan() returns false on 16-bit & 32-bit streams (L469, closes last uncovered method!)
		CodePointCharStream cs16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap(new char[]{ 'a', '\u0100', 'b' })), "");
		assertFalse(cs16.supportsFlatScan());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, cs16.getSourceName()); // L375 name.isEmpty()

		// 16-bit getText edge cases: len == 0 (L747-748), start < 0, len < 0 (L746)
		assertEquals("", cs16.getText(Interval.of(1, 0)));
		try { cs16.getText(-1, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}
		try { cs16.getText(2, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}

		// 8-bit getText error path: start < 0 and len < 0 (L635-636)
		CodePointCharStream cs8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap("abc".getBytes(StandardCharsets.ISO_8859_1))), "");
		assertTrue(cs8.supportsFlatScan());
		try { cs8.getText(-1, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}
		try { cs8.getText(2, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}

		// String stream getText error path: start < 0 and len < 0 (L502) and null source name (L375)
		CodePointCharStream csStr = CharStreams.fromString("abc", "");
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, csStr.getSourceName());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, CharStreams.fromString("abc", null).getSourceName());
		try { csStr.getText(-1, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}
		try { csStr.getText(2, 0); fail(); } catch (StringIndexOutOfBoundsException expected) {}

		// consume() at EOF (L326-327) and seek(-1) (L362, L366-367)
		csStr.seek(3);
		try { csStr.consume(); fail(); } catch (IllegalStateException expected) {}
		try { csStr.seek(-1); fail(); } catch (IllegalArgumentException expected) {}
	}

	@Test
	public void testCodePointBufferSurrogateAcross256CharChunkBoundary() {
		// Build a 260-char string with high surrogate at index 255 and low surrogate at index 256
		StringBuilder sb = new StringBuilder(260);
		for (int i = 0; i < 255; i++) {
			sb.append('a');
		}
		sb.append('\uD83D').append('\uDE00'); // U+1F600 split across 256-char boundary!
		sb.append("xy");
		String s = sb.toString();

		// 1. Builder.append(CharBuffer) with non-array read-only CharBuffer -> L294 prevHighSurrogate != -1
		CodePointBuffer.Builder b1 = CodePointBuffer.builder(16);
		b1.append(CharBuffer.wrap((CharSequence) s));
		CodePointBuffer buf1 = b1.build();
		assertEquals(258, buf1.remaining());
		assertEquals(0x1F600, buf1.get(255));

		// 2. Builder.append(String) -> L319 prevHighSurrogate != -1
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(16);
		b2.append(s);
		CodePointBuffer buf2 = b2.build();
		assertEquals(258, buf2.remaining());
		assertEquals(0x1F600, buf2.get(255));
	}

	/**
	 * Deterministic custom {@link Charset} that can exercise decode/flush
	 * {@link CoderResult#OVERFLOW}, incomplete-sequence buffer growth, and
	 * flush-time malformed-input errors across {@link CharStreams#fromStream}
	 * and {@link CharStreams#bufferFromChannel}.
	 */
	private static final class ScriptedCharset extends Charset {
		final boolean overflowDecodeOnce;
		final boolean overflowFlushOnce;
		final boolean flushError;
		final boolean stallUntilBig;

		ScriptedCharset(boolean overflowDecodeOnce, boolean overflowFlushOnce, boolean flushError, boolean stallUntilBig) {
			super("X-ANTLR-SCRIPTED", null);
			this.overflowDecodeOnce = overflowDecodeOnce;
			this.overflowFlushOnce = overflowFlushOnce;
			this.flushError = flushError;
			this.stallUntilBig = stallUntilBig;
		}

		@Override public boolean contains(Charset cs) { return false; }
		@Override public CharsetEncoder newEncoder() { throw new UnsupportedOperationException(); }

		@Override
		public CharsetDecoder newDecoder() {
			return new CharsetDecoder(this, 1.0f, 1.0f) {
				private boolean didDecodeOverflow;
				private boolean didFlushOverflow;
				private boolean didStall;

				@Override
				protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
					if (stallUntilBig && !didStall) {
						// Leave all bytes unconsumed on first full 4096-byte buffer to trigger L350-355 growth!
						if (in.remaining() >= 4096) {
							didStall = true;
							return CoderResult.UNDERFLOW;
						}
					}
					if (overflowDecodeOnce && !didDecodeOverflow && in.hasRemaining()) {
						didDecodeOverflow = true;
						if (out.hasRemaining()) {
							out.put((char) (in.get() & 0xFF));
						}
						return CoderResult.OVERFLOW;
					}
					while (in.hasRemaining() && out.hasRemaining()) {
						out.put((char) (in.get() & 0xFF));
					}
					return in.hasRemaining() ? CoderResult.OVERFLOW : CoderResult.UNDERFLOW;
				}

				@Override
				protected CoderResult implFlush(CharBuffer out) {
					if (flushError) {
						return CoderResult.malformedForLength(1);
					}
					if (overflowFlushOnce && !didFlushOverflow) {
						didFlushOverflow = true;
						if (out.hasRemaining()) {
							out.put('!');
						}
						return CoderResult.OVERFLOW;
					}
					return CoderResult.UNDERFLOW;
				}
			};
		}
	}

	private abstract static class StubFileChannel extends FileChannel {
		@Override public int read(ByteBuffer dst) { return -1; }
		@Override public long read(ByteBuffer[] dsts, int offset, int length) { return -1; }
		@Override public int write(ByteBuffer src) { return 0; }
		@Override public long write(ByteBuffer[] srcs, int offset, int length) { return 0; }
		@Override public FileChannel position(long newPosition) { return this; }
		@Override public FileChannel truncate(long size) { return this; }
		@Override public void force(boolean metaData) { }
		@Override public long transferTo(long position, long count, WritableByteChannel target) { return 0; }
		@Override public long transferFrom(ReadableByteChannel src, long position, long count) { return 0; }
		@Override public int read(ByteBuffer dst, long position) { return -1; }
		@Override public int write(ByteBuffer src, long position) { return 0; }
		@Override public MappedByteBuffer map(MapMode mode, long position, long size) { return null; }
		@Override public FileLock lock(long position, long size, boolean shared) { return null; }
		@Override public FileLock tryLock(long position, long size, boolean shared) { return null; }
		@Override protected void implCloseChannel() { }
	}

	@Test
	public void testCharStreamsFileChannelEdgeCasesZeroReadsOverflowsAndFlushErrors() throws IOException {
		// 1. fromStreamInternal L202 (rem < 0) and L207 (IOException from FileChannel.size())
		File f = tmpDir.newFile("sample.txt");
		try (FileOutputStream fos = new FileOutputStream(f)) {
			fos.write("hi".getBytes(StandardCharsets.UTF_8));
		}

		try (FileInputStream negRemFis = new FileInputStream(f) {
			@Override
			public FileChannel getChannel() {
				return new StubFileChannel() {
					@Override public long position() { return 10L; }
					@Override public long size() { return 2L; } // rem = -8 < 0 -> L202 false!
				};
			}
		}) {
			assertEquals("hi", CharStreams.fromStream(negRemFis, StandardCharsets.UTF_8).toString());
		}

		try (FileInputStream ioErrFis = new FileInputStream(f) {
			@Override
			public FileChannel getChannel() {
				return new StubFileChannel() {
					@Override public long position() throws IOException { throw new IOException("non-seekable"); }
					@Override public long size() throws IOException { throw new IOException("non-seekable"); }
				};
			}
		}) {
			assertEquals("hi", CharStreams.fromStream(ioErrFis, StandardCharsets.UTF_8).toString());
		}

		// 2. fromReader with 0-length read chunk (L421 n == 0)
		Reader zeroThenData = new Reader() {
			private int step;
			@Override
			public int read(char[] cbuf, int off, int len) {
				if (step == 0) { step++; return 0; }
				if (step == 1) { step++; cbuf[off] = 'Z'; return 1; }
				return -1;
			}
			@Override public void close() { }
		};
		assertEquals("Z", CharStreams.fromReader(zeroThenData).toString());

		// 3. decodeRemainingStream: n == 0 read (L337), decode OVERFLOW (L348), inBuf full growth (L350-355), flush OVERFLOW (L365)
		final byte[] big = new byte[4096];
		for (int i = 0; i < big.length; i++) big[i] = 'a';
		InputStream zeroAndBig = new InputStream() {
			private int pos;
			private boolean returnedZero;
			@Override public int read() { return pos < big.length ? (big[pos++] & 0xFF) : -1; }
			@Override
			public int read(byte[] b, int off, int len) {
				if (!returnedZero) {
					returnedZero = true;
					return 0; // L337 n == 0!
				}
				if (pos >= big.length) return -1;
				int n = Math.min(len, big.length - pos);
				System.arraycopy(big, pos, b, off, n);
				pos += n;
				return n;
			}
		};
		CharStream decoded = CharStreams.fromStream(zeroAndBig, new ScriptedCharset(true, true, false, true));
		assertEquals(4097, decoded.size()); // 4096 'a' + 1 '!' from flush

		// Full 4096-byte UTF-8 chunk starting with non-ASCII byte -> readAsciiFastStream hands full inBytes (position==capacity) to decodeRemainingStream (L332 false)!
		byte[] utf8Full = new byte[4096];
		utf8Full[0] = (byte) 0xC3;
		utf8Full[1] = (byte) 0xA9; // U+00E9
		for (int i = 2; i < utf8Full.length; i++) utf8Full[i] = 'a';
		CharStream utf8Stream = CharStreams.fromStream(new ByteArrayInputStream(utf8Full), StandardCharsets.UTF_8);
		assertEquals(4095, utf8Stream.size());

		// 4. bufferFromChannel:
		//    a) decode OVERFLOW (L514) & flush OVERFLOW (L528)
		CodePointBuffer ovBuf = CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream("abc".getBytes(StandardCharsets.ISO_8859_1))),
			new ScriptedCharset(true, true, false, false), 16, CodingErrorAction.REPLACE, -1);
		assertEquals(4, ovBuf.remaining());

		//    b) decode malformed with REPORT (L508-509 throws CharacterCodingException) & REPLACE (L508 false2)
		try {
			CharStreams.bufferFromChannel(
				Channels.newChannel(new ByteArrayInputStream(new byte[]{ (byte) 0xFF })),
				StandardCharsets.UTF_8, 16, CodingErrorAction.REPORT, -1);
			fail("expected CharacterCodingException");
		}
		catch (CharacterCodingException expected) {
		}
		CodePointBuffer repBuf = CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream(new byte[]{ (byte) 0xFF })),
			StandardCharsets.UTF_8, 16, CodingErrorAction.REPLACE, -1);
		assertEquals(1, repBuf.remaining());

		//    c) flush error with REPORT (L522-523 throws) AND with REPLACE (L522 false2, returns!)
		try {
			CharStreams.bufferFromChannel(
				Channels.newChannel(new ByteArrayInputStream("a".getBytes(StandardCharsets.ISO_8859_1))),
				new ScriptedCharset(false, false, true, false), 16, CodingErrorAction.REPORT, -1);
			fail("expected CharacterCodingException on flush");
		}
		catch (CharacterCodingException expected) {
		}
		CodePointBuffer flushIgnored = CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream("a".getBytes(StandardCharsets.ISO_8859_1))),
			new ScriptedCharset(false, false, true, false), 16, CodingErrorAction.REPLACE, -1);
		assertEquals(1, flushIgnored.remaining());
	}
}
