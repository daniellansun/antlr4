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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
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
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.assertThrowsContaining;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link CodePointBuffer}, {@link CodePointCharStream},
 * and {@link CharStreams}, covering 8/16/32-bit storage upgrades, surrogate pairs
 * across chunk boundaries, fast paths, file/channel/stream decoding, and bounds guards.
 */
public class TestCharStreamsAndCodePointBuffer {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static String codePointStr(int... cps) {
		StringBuilder sb = new StringBuilder();
		for (int cp : cps) sb.appendCodePoint(cp);
		return sb.toString();
	}

	@Test
	public void codePointBufferDirectWrapCapacityAndStorageUpgrades() {
		// Direct BYTE / CHAR / INT wrapping & position/remaining/arrayOffset
		CodePointBuffer bb = CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 65, 66, 67 }));
		assertEquals(0, bb.position());
		assertEquals(3, bb.remaining());
		assertEquals(65, bb.get(0));
		bb.position(1);
		assertEquals(1, bb.position());
		assertEquals(2, bb.remaining());

		CodePointBuffer cb = CodePointBuffer.withChars(CharBuffer.wrap(new char[] { 'x', 'y' }));
		assertEquals(2, cb.remaining());
		assertEquals('y', cb.get(1));
		cb.position(1);
		assertEquals(1, cb.position());

		CodePointBuffer ib = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 0x1F4A9, 0x61, 0x62 }));
		assertEquals(3, ib.remaining());
		assertEquals(0x1F4A9, ib.get(0));
		ib.position(1);
		assertEquals(2, ib.remaining());
		assertEquals(0, ib.arrayOffset());

		// Capacity growth, clamping, and overflow checks
		assertEquals(16, CodePointBuffer.Builder.computeNewCapacity(0, 0, 1));
		assertEquals(16, CodePointBuffer.Builder.computeNewCapacity(4, 4, 1));
		assertEquals(200, CodePointBuffer.Builder.computeNewCapacity(100, 100, 1));
		assertEquals(250, CodePointBuffer.Builder.computeNewCapacity(100, 80, 170));
		assertEquals(1_572_864, CodePointBuffer.Builder.computeNewCapacity(1 << 20, 1 << 20, 1));
		assertEquals(CodePointBuffer.Builder.MAX_ARRAY_SIZE,
			CodePointBuffer.Builder.computeNewCapacity(1_600_000_000, 1_600_000_000, 100));
		assertThrowsContaining(OutOfMemoryError.class, "overflow", new ThrowingRunnable() {
			@Override public void run() {
				CodePointBuffer.Builder.computeNewCapacity(
					CodePointBuffer.Builder.MAX_ARRAY_SIZE, CodePointBuffer.Builder.MAX_ARRAY_SIZE, 1);
			}
		});
		assertEquals(32, CodePointBuffer.Builder.computeUpgradeCapacity(10, 5, 32));
		assertEquals(40, CodePointBuffer.Builder.computeUpgradeCapacity(10, 30, 16));
		assertEquals(CodePointBuffer.Builder.MAX_ARRAY_SIZE,
			CodePointBuffer.Builder.computeUpgradeCapacity(100, 100, Integer.MAX_VALUE));
		assertThrowsContaining(OutOfMemoryError.class, "overflow", 
			() -> CodePointBuffer.Builder.computeUpgradeCapacity(CodePointBuffer.Builder.MAX_ARRAY_SIZE, 1, 16));
		assertNotNull(CodePointBuffer.builder(0));

		// Builder accessors, ensureRemaining, and BYTE -> CHAR -> INT / BYTE -> INT upgrades
		CodePointBuffer.Builder b = CodePointBuffer.builder(1);
		assertEquals(CodePointBuffer.Type.BYTE, b.getType());
		assertNotNull(b.getByteBuffer());
		b.ensureRemaining(64);
		b.append("abcdefgh");
		b.append("\u4E2D\u6587\u6D4B\u8BD5");
		assertEquals(CodePointBuffer.Type.CHAR, b.getType());
		assertNotNull(b.getCharBuffer());
		b.append(codePointStr(0x1F600, 0x1F601, 0x1F602, 0x1F603, 0x1F604));
		assertEquals(CodePointBuffer.Type.INT, b.getType());
		assertNotNull(b.getIntBuffer());
		b.append("Z");
		CodePointBuffer built = b.build();
		assertEquals(18, built.remaining());
		assertEquals('a', built.get(0));
		assertEquals(0x4E2D, built.get(8));
		assertEquals(0x1F600, built.get(12));
		assertEquals('Z', built.get(17));

		// Direct BYTE -> INT upgrade, CHAR + array/non-array CharBuffer, INT + CharBuffer
		CodePointBuffer.Builder byteToInt = CodePointBuffer.builder(2);
		byteToInt.append("hi");
		byteToInt.append(codePointStr(0x1F680));
		assertEquals(CodePointBuffer.Type.INT, byteToInt.build().getType());

		CodePointBuffer.Builder charView = CodePointBuffer.builder(4);
		charView.append(CharBuffer.wrap(new char[] { '\u0100' }));
		charView.append(CharBuffer.wrap("ab")); // read-only non-array CharBuffer
		charView.append(CharBuffer.wrap("cd".toCharArray()));
		assertEquals(CodePointBuffer.Type.CHAR, charView.getType());
		assertEquals("\u0100abcd", CodePointCharStream.fromBuffer(charView.build()).toString());

		CodePointBuffer.Builder intMore = CodePointBuffer.builder(4);
		intMore.append(CharBuffer.wrap("\uD83D\uDE00".toCharArray()));
		intMore.append(CharBuffer.wrap("x".toCharArray()));
		assertEquals(CodePointBuffer.Type.INT, intMore.build().getType());

		// CharBuffer position/limit slice consumption
		CharBuffer slice = CharBuffer.wrap("abcd".toCharArray());
		slice.position(1);
		slice.limit(3);
		CodePointBuffer.Builder sliceB = CodePointBuffer.builder(2);
		sliceB.append(slice);
		assertEquals(3, slice.position());
		assertEquals("bc", CodePointCharStream.fromBuffer(sliceB.build()).toString());
	}

	@Test
	public void codePointBufferAppendEquivalenceAndSurrogates() {
		String emoji = codePointStr(0x1F600);
		String[] samples = {
			"", "ascii-only-0123", "\u0100\u4E2D\u0101", "\u0100" + emoji,
			"A" + emoji + "B", "A\uD83DB", "A\uD83D\uD83D", "\uD83D",
			"\uD83D\uD83D\uDE00", "\uDE00", "A\uDE00B"
		};
		for (String input : samples) {
			CodePointBuffer bStr = buildAppend(input, 0);
			CodePointBuffer bArr = buildAppend(input, 1);
			CodePointBuffer bRo = buildAppend(input, 2);
			assertBuffersEqual(bArr, bStr);
			assertBuffersEqual(bArr, bRo);
			assertEquals(CodePointCharStream.fromBuffer(bArr).toString(), CodePointCharStream.fromBuffer(bStr).toString());
			assertEquals(CodePointCharStream.fromBuffer(bArr).toString(), CodePointCharStream.fromBuffer(bRo).toString());
		}

		// Separate append calls do NOT pair surrogates across calls
		for (int mode = 0; mode < 3; mode++) {
			CodePointBuffer.Builder b = CodePointBuffer.builder(2);
			if (mode == 0) {
				b.append("\uD83D");
				b.append("\uDE00");
			}
			else if (mode == 1) {
				b.append(CharBuffer.wrap(new char[] { '\uD83D' }));
				b.append(CharBuffer.wrap(new char[] { '\uDE00' }));
			}
			else {
				b.append(CharBuffer.wrap("\uD83D"));
				b.append(CharBuffer.wrap("\uDE00"));
			}
			CodePointBuffer res = b.build();
			assertEquals(2, res.remaining());
			assertEquals(0xD83D, res.get(0));
			assertEquals(0xDE00, res.get(1));
		}

		// High/low surrogate split across 256-char internal chunk boundary
		StringBuilder sb = new StringBuilder(260);
		for (int i = 0; i < 255; i++) sb.append('a');
		sb.append("\uD83D\uDE00xy");
		String split256 = sb.toString();
		CodePointBuffer.Builder bRo256 = CodePointBuffer.builder(16);
		bRo256.append(CharBuffer.wrap((CharSequence) split256));
		assertEquals(0x1F600, bRo256.build().get(255));
		CodePointBuffer.Builder bStr256 = CodePointBuffer.builder(16);
		bStr256.append(split256);
		assertEquals(0x1F600, bStr256.build().get(255));

		// appendChunk: empty no-op, cross-chunk surrogate pair, BMP/SMP upgrade, trailing lone high flush
		CodePointBuffer.Builder chunkB = CodePointBuffer.builder(4);
		chunkB.appendChunk(new char[0], 0, 0);
		chunkB.appendChunk(new char[] { 'a', '\uD83D' }, 0, 2);
		chunkB.appendChunk(new char[] { '\uDE00', '\u4e2d', '\uD800' }, 0, 3);
		CodePointCharStream cs = CodePointCharStream.fromBuffer(chunkB.build(), "named");
		assertEquals("named", cs.getSourceName());
		assertEquals(4, cs.size());
		assertEquals('a', cs.LA(1));
		assertEquals(0x1F600, cs.LA(2));
		assertEquals(0x4e2d, cs.LA(3));
		assertEquals(0xD800, cs.LA(4));
	}

	@Test
	public void codePointCharStreamAllWidthsNavigationGetTextAndBounds() {
		// Empty stream
		final CodePointCharStream empty = CharStreams.fromString("");
		assertEquals(0, empty.size());
		assertEquals(0, empty.index());
		assertEquals("", empty.toString());
		assertEquals("", empty.getText(0, -1));
		assertEquals(IntStream.EOF, empty.LA(1));
		assertThrowsContaining(IllegalStateException.class, "cannot consume EOF", () -> empty.consume());

		// Parameterized verification across 8-bit Latin-1, 16-bit BMP, and 32-bit SMP streams
		String[][] widthCases = {
			{ "0123456789", "34567", "5" },
			{ "01234\u40946789", "34\u409467", "\u4094" },
			{ "01234" + codePointStr(0x1F522) + "6789", "34" + codePointStr(0x1F522) + "67", codePointStr(0x1F522) }
		};
		Class<?>[] expectedTypes = { byte[].class, char[].class, int[].class };
		for (int w = 0; w < widthCases.length; w++) {
			final CodePointCharStream s = CharStreams.fromString(widthCases[w][0]);
			assertEquals(expectedTypes[w], s.getInternalStorage().getClass());
			assertEquals(10, s.size());
			assertEquals(widthCases[w][0], s.toString());
			assertEquals(widthCases[w][1], s.getText(Interval.of(3, 7)));
			int cp5 = widthCases[w][2].codePointAt(0);
			assertEquals(cp5, s.LA(6));
			assertEquals(0, s.LA(0));
			assertEquals(IntStream.EOF, s.LA(-1));
			assertEquals(IntStream.EOF, s.LA(15));
			int mark = s.mark();
			s.seek(5);
			assertEquals(cp5, s.LA(1));
			s.consume();
			assertEquals(cp5, s.LA(-1));
			s.seek(100);
			assertEquals(10, s.index());
			assertEquals(IntStream.EOF, s.LA(1));
			assertThrowsContaining(IllegalStateException.class, "cannot consume EOF", () -> s.consume());
			assertThrowsContaining(IllegalArgumentException.class, "negative", () -> s.seek(-1));
			s.release(mark);
		}

		// getText fast paths, CRLF, lone surrogates, overflow clamping, and OOB errors on 8/16/32/String
		assertEquals(-1, CodePointCharStream.computeTextLength(-10, Integer.MAX_VALUE, -10, Integer.MAX_VALUE));
		assertEquals(-1, CodePointCharStream.computeTextLength(5, 2, 5, 10));

		final CodePointCharStream s8 = CharStreams.fromString("abcd\r\n\u00e9xyz");
		assertEquals("a", s8.getText(0, 0));
		assertEquals("\u00e9", s8.getText(6, 6));
		assertEquals("\r\n", s8.getText(4, 5));
		assertEquals("", s8.getText(2, 1));
		assertEquals("abcd\r\n\u00e9xyz", s8.getText(0, Integer.MAX_VALUE));

		final CodePointCharStream s16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap("a\r\n\u4e2d\u6587b".toCharArray())), "");
		assertFalse(s16.supportsFlatScan());
		assertTrue(s16.getInternalStorage() instanceof char[]);
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s16.getSourceName());
		assertEquals("\r\n", s16.getText(1, 2));
		assertEquals("\u4e2d\u6587", s16.getText(3, 4));
		assertEquals("", s16.getText(Interval.of(1, 0)));
		assertEquals("a\r\n\u4e2d\u6587b", s16.getText(0, Integer.MAX_VALUE));

		final CodePointCharStream cs8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap("abc".getBytes(StandardCharsets.ISO_8859_1))), "");
		assertTrue(cs8.supportsFlatScan());
		assertTrue(cs8.getInternalStorage() instanceof byte[]);

		final CodePointCharStream csStr = CharStreams.fromString("abc", "");
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, csStr.getSourceName());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, CharStreams.fromString("abc", null).getSourceName());
		assertEquals("custom", CharStreams.fromString("a", "custom").getSourceName());

		String smpMixed = "x\uD83D\uDE00\uD800a\uDC00\uD800\uD801\uDE00\uD83D";
		final CodePointCharStream s32 = CharStreams.fromString(smpMixed);
		assertEquals(smpMixed, s32.getText(0, Integer.MAX_VALUE));
		assertEquals(0x1F600, s32.LA(2));
		assertEquals(0xD800, s32.LA(3));
		assertEquals(0xDC00, s32.LA(5));
		assertEquals(Character.toCodePoint('\uD801', '\uDE00'), s32.LA(7));
		assertEquals(0xD83D, s32.LA(8));

		for (final CodePointCharStream st : new CodePointCharStream[] { s8, s16, cs8, csStr, s32 }) {
			assertThrows(StringIndexOutOfBoundsException.class, () -> st.getText(-1, 0));
			assertThrows(StringIndexOutOfBoundsException.class, () -> st.getText(2, Integer.MIN_VALUE));
		}
		assertThrows(StringIndexOutOfBoundsException.class, () -> s16.getText(2, 0));
		assertThrows(StringIndexOutOfBoundsException.class, () -> cs8.getText(2, 0));
		assertThrows(StringIndexOutOfBoundsException.class, () -> csStr.getText(2, 0));

		// CompactStrings explicit dispatch
		assertEquals(byte[].class, CodePointCharStream.fromString("hello world", "c8", true).getInternalStorage().getClass());
		assertEquals(char[].class, CodePointCharStream.fromString("a\u4e2db", "c16", true).getInternalStorage().getClass());
		assertEquals(int[].class, CodePointCharStream.fromString("x\uD83D\uDE00y", "c32", true).getInternalStorage().getClass());
		CodePointCharStream compactLone = CodePointCharStream.fromString("a\uD800b", "cl", true);
		assertEquals(0xD800, ((int[]) compactLone.getInternalStorage())[1]);
	}

	@Test
	public void charStreamsFilesReadersStreamsChannelsAndDecoders() throws Exception {
		// Reader & File & Path & FileName & FileInputStream
		String mixed = "mix-\u00E9-\u4E2D-" + codePointStr(0x1F4A9);
		assertEquals(mixed, CharStreams.fromReader(new StringReader(mixed), "r").toString());
		assertEquals("r", CharStreams.fromReader(new StringReader(mixed), "r").getSourceName());
		assertEquals("rd", CharStreams.fromReader(new StringReader("rd")).toString());

		File utf8File = tmp.newFile("utf8.txt");
		Files.write(utf8File.toPath(), mixed.getBytes(StandardCharsets.UTF_8));
		assertEquals(mixed, CharStreams.fromPath(utf8File.toPath()).toString());
		assertEquals(mixed, CharStreams.fromFile(utf8File).toString());
		assertEquals(mixed, CharStreams.fromFile(utf8File, StandardCharsets.UTF_8).toString());
		assertEquals(mixed, CharStreams.fromFileName(utf8File.getAbsolutePath()).toString());
		assertTrue(CharStreams.fromFileName(utf8File.getAbsolutePath()).getSourceName().contains("utf8.txt"));
		try (FileInputStream fis = new FileInputStream(utf8File)) {
			assertEquals(mixed, CharStreams.fromStream(fis, StandardCharsets.UTF_8).toString());
		}

		File latinFile = tmp.newFile("latin1.txt");
		Files.write(latinFile.toPath(), "na\u00EFve".getBytes(StandardCharsets.ISO_8859_1));
		assertEquals("na\u00EFve", CharStreams.fromFileName(latinFile.getAbsolutePath(), StandardCharsets.ISO_8859_1).toString());
		assertEquals("Gr\u00FC\u00DFe", CharStreams.fromStream(
			new ByteArrayInputStream("Gr\u00FC\u00DFe".getBytes(StandardCharsets.ISO_8859_1)),
			StandardCharsets.ISO_8859_1).toString());
		assertEquals("caf\u00E9", CharStreams.fromStream(
			new ByteArrayInputStream("caf\u00E9".getBytes(StandardCharsets.UTF_8))).toString());

		// ISO-8859-1 & UTF-8 fast paths (empty, exact hint, 0 hint, >8KiB, non-ASCII at 0/probe/mid, US_ASCII, UTF-16BE, huge hint)
		byte[] isoBytes = new byte[5000];
		for (int i = 0; i < isoBytes.length; i++) isoBytes[i] = (byte) (i & 0xFF);
		assertEquals("", CharStreams.fromStream(new ByteArrayInputStream(new byte[0]), StandardCharsets.ISO_8859_1, "e", 0).toString());
		assertEquals(0xFF, CharStreams.fromStream(new ByteArrayInputStream(isoBytes), StandardCharsets.ISO_8859_1, "x", isoBytes.length).LA(256));
		assertEquals(isoBytes.length, CharStreams.fromStream(new ByteArrayInputStream(isoBytes), StandardCharsets.ISO_8859_1, "z", 0).size());

		StringBuilder asciiSb = new StringBuilder(10000);
		for (int i = 0; i < 10000; i++) asciiSb.append((char) ('a' + (i % 26)));
		String bigAscii = asciiSb.toString();
		byte[] bigAsciiBytes = bigAscii.getBytes(StandardCharsets.UTF_8);
		assertEquals("", CharStreams.fromStream(new ByteArrayInputStream(new byte[0]), StandardCharsets.UTF_8, "e", 0).toString());
		assertEquals(bigAscii, CharStreams.fromStream(new ByteArrayInputStream(bigAsciiBytes), StandardCharsets.UTF_8, "x", bigAsciiBytes.length).toString());
		assertEquals(bigAscii, CharStreams.fromStream(new ByteArrayInputStream(bigAsciiBytes), StandardCharsets.UTF_8, "z", 0).toString());

		String leadUni = "\u4e2d\u6587\uD83D\uDE00abc";
		assertEquals(leadUni, CharStreams.fromStream(new ByteArrayInputStream(leadUni.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, "l", 0).toString());
		String tailUni = "abcdef\u00E9!";
		assertEquals(tailUni, CharStreams.fromStream(new ByteArrayInputStream(tailUni.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, "t", 6).toString());
		String midUni = bigAscii.substring(0, 50) + "\uD83D\uDE00" + bigAscii.substring(0, 50);
		assertEquals(midUni, CharStreams.fromStream(new ByteArrayInputStream(midUni.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, "m", -1).toString());
		assertEquals("ab\uFFFDc", CharStreams.fromStream(new ByteArrayInputStream(new byte[] { 'a', 'b', (byte) 0xFF, 'c' }), StandardCharsets.US_ASCII).toString());
		String utf16 = "hello \u4e2d\u6587 \uD83D\uDE00 world";
		assertEquals(utf16, CharStreams.fromStream(new ByteArrayInputStream(utf16.getBytes(StandardCharsets.UTF_16BE)), StandardCharsets.UTF_16BE).toString());
		assertEquals("tiny", CharStreams.fromStream(
			new ByteArrayInputStream("tiny".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, "h", 10L << 20).toString());
		assertThrows(IOException.class, 
			() -> CharStreams.fromStream(new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, "ov", Long.MAX_VALUE));

		// Cross-4096-char surrogate pair via Reader and tiny-buffer Channel
		StringBuilder splitSb = new StringBuilder(4105);
		for (int i = 0; i < 4095; i++) splitSb.append('x');
		splitSb.append("\uD83D\uDE00tail");
		String split4096 = splitSb.toString();
		CharStream rdSplit = CharStreams.fromReader(new StringReader(split4096), "sr");
		assertEquals(0x1F600, rdSplit.LA(4096));
		assertEquals(split4096, rdSplit.toString());
		byte[] splitUtf8 = split4096.getBytes(StandardCharsets.UTF_8);
		CharStream chSplit = CharStreams.fromChannel(Channels.newChannel(new ByteArrayInputStream(splitUtf8)),
			StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, "sc", splitUtf8.length);
		assertEquals(split4096, chSplit.toString());

		// Custom 0-chunk stream + close-on-error + FileChannel negative remaining / IOException
		final AtomicBoolean zeroOnce = new AtomicBoolean(false);
		final byte[] pay = "0123456789\u00E9".getBytes(StandardCharsets.UTF_8);
		assertEquals("0123456789\u00E9", CharStreams.fromStream(new InputStream() {
			int idx;
			@Override public int read() { return idx < pay.length ? (pay[idx++] & 0xFF) : -1; }
			@Override public int read(byte[] b, int off, int len) {
				if (zeroOnce.compareAndSet(false, true)) return 0;
				if (idx >= pay.length) return -1;
				int n = Math.min(len, Math.min(3, pay.length - idx));
				System.arraycopy(pay, idx, b, off, n);
				idx += n;
				return n;
			}
		}, StandardCharsets.UTF_8).toString());

		final AtomicBoolean closed = new AtomicBoolean(false);
		assertThrows(IOException.class, new ThrowingRunnable() {
			@Override public void run() throws IOException {
				CharStreams.fromStream(new InputStream() {
					@Override public int read() throws IOException { throw new IOException("boom"); }
					@Override public int read(byte[] b, int off, int len) throws IOException { throw new IOException("boom"); }
					@Override public void close() { closed.set(true); }
				}, StandardCharsets.UTF_8);
			}
		});
		assertTrue(closed.get());

		File hiFile = tmp.newFile("hi.txt");
		Files.write(hiFile.toPath(), "hi".getBytes(StandardCharsets.UTF_8));
		try (FileInputStream negRem = new FileInputStream(hiFile) {
			@Override public FileChannel getChannel() {
				return new StubFileChannel() {
					@Override public long position() { return 10L; }
					@Override public long size() { return 2L; }
				};
			}
		}) {
			assertEquals("hi", CharStreams.fromStream(negRem, StandardCharsets.UTF_8).toString());
		}
		try (FileInputStream errCh = new FileInputStream(hiFile) {
			@Override public FileChannel getChannel() {
				return new StubFileChannel() {
					@Override public long position() throws IOException { throw new IOException("ns"); }
					@Override public long size() throws IOException { throw new IOException("ns"); }
				};
			}
		}) {
			assertEquals("hi", CharStreams.fromStream(errCh, StandardCharsets.UTF_8).toString());
		}

		// Zero-length Reader read
		assertEquals("Z", CharStreams.fromReader(new Reader() {
			int step;
			@Override public int read(char[] c, int o, int l) {
				if (step == 0) {
					step++;
					return 0;
				}
				if (step == 1) {
					step++;
					c[o] = 'Z';
					return 1;
				}
				return -1;
			}
			@Override public void close() {}
		}).toString());

		// decodeRemainingStream + bufferFromChannel OVERFLOW, flush errors, REPORT/REPLACE, and bounds
		final byte[] big4096 = new byte[4096];
		for (int i = 0; i < big4096.length; i++) big4096[i] = 'a';
		CharStream decoded = CharStreams.fromStream(new InputStream() {
			int pos;
			boolean z;
			@Override public int read() { return pos < big4096.length ? (big4096[pos++] & 0xFF) : -1; }
			@Override public int read(byte[] b, int o, int l) {
				if (!z) {
					z = true;
					return 0;
				}
				if (pos >= big4096.length) return -1;
				int n = Math.min(l, big4096.length - pos);
				System.arraycopy(big4096, pos, b, o, n);
				pos += n;
				return n;
			}
		}, new ScriptedCharset(true, true, false, true));
		assertEquals(4097, decoded.size());

		byte[] utf8Full = new byte[4096];
		utf8Full[0] = (byte) 0xC3;
		utf8Full[1] = (byte) 0xA9;
		for (int i = 2; i < utf8Full.length; i++) utf8Full[i] = 'a';
		assertEquals(4095, CharStreams.fromStream(new ByteArrayInputStream(utf8Full), StandardCharsets.UTF_8).size());

		assertEquals(4, CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream("abc".getBytes(StandardCharsets.ISO_8859_1))),
			new ScriptedCharset(true, true, false, false), 16, CodingErrorAction.REPLACE, -1).remaining());

		assertThrows(CharacterCodingException.class, new ThrowingRunnable() {
			@Override public void run() throws IOException {
				CharStreams.fromChannel(Channels.newChannel(new ByteArrayInputStream(new byte[] { (byte) 0xFF })),
					16, CodingErrorAction.REPORT, "bad");
			}
		});
		assertEquals(1, CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream(new byte[] { (byte) 0xFF })),
			StandardCharsets.UTF_8, 16, CodingErrorAction.REPLACE, -1).remaining());
		assertThrows(CharacterCodingException.class, new ThrowingRunnable() {
			@Override public void run() throws IOException {
				CharStreams.bufferFromChannel(Channels.newChannel(new ByteArrayInputStream("a".getBytes(StandardCharsets.ISO_8859_1))),
					new ScriptedCharset(false, false, true, false), 16, CodingErrorAction.REPORT, -1);
			}
		});
		assertEquals(1, CharStreams.bufferFromChannel(
			Channels.newChannel(new ByteArrayInputStream("a".getBytes(StandardCharsets.ISO_8859_1))),
			new ScriptedCharset(false, false, true, false), 16, CodingErrorAction.REPLACE, -1).remaining());

		assertThrowsContaining(IllegalArgumentException.class, "inputSize", new ThrowingRunnable() {
			@Override public void run() throws IOException {
				CharStreams.bufferFromChannel(Channels.newChannel(new ByteArrayInputStream(new byte[] { 'A' })),
					StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, -2);
			}
		});
		assertThrowsContaining(IOException.class, "inputSize", new ThrowingRunnable() {
			@Override public void run() throws IOException {
				CharStreams.bufferFromChannel(Channels.newChannel(new ByteArrayInputStream(new byte[] { 'A' })),
					StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, Integer.MAX_VALUE - 7L);
			}
		});
	}

	@Test
	public void testFromStringSimdBoundaries8BitGetTextAndScanAsciiSelfLoop() {
		assertFalse(CodePointCharStream.isCompactStringsSpecVersion("1.8"));
		assertTrue(CodePointCharStream.isCompactStringsSpecVersion("25"));

		// Compact-strings & JDK 8 scan modes across 0..17000 boundaries and high-BMP false-positive surrogate masks
		for (int len : new int[] { 0, 1, 255, 256, 257, 1024, 2047, 2048, 2049, 8191, 8192, 8193, 17000 }) {
			StringBuilder sb = new StringBuilder(len);
			for (int i = 0; i < len; i++) {
				sb.append((char) ((i % 255) + 1));
			}
			String s = sb.toString();
			CodePointCharStream cs = CodePointCharStream.fromString(s, "latin1", false);
			assertEquals(CodePointCharStream.CodePointStringCharStream.class, cs.getClass());
			assertEquals(len, cs.size());
			if (len > 0) {
				assertEquals(s.charAt(0), cs.LA(1));
				assertEquals(s, cs.getText(0, len - 1));
			}
		}
		for (int pos : new int[] { 0, 100, 2999, 8191, 8192 }) {
			char[] chars = new char[8500];
			Arrays.fill(chars, 'a');
			chars[pos] = '\u4e2d';
			CodePointCharStream cs = CodePointCharStream.fromString(new String(chars), "bmp", false);
			assertEquals(CodePointCharStream.CodePointStringCharStream.class, cs.getClass());
			assertEquals(8500, cs.size());
			assertEquals('\u4e2d', cs.codePointAt(pos));
		}
		String[] bmpSamples = { "", "abc", "abcdefgh", "abcdefghijk", "abcdefgh\u00E9\u4E2D\uD7FF", "\u5800\u8000abcdef", "ab\u8000\uFFFDcd" };
		for (String sample : bmpSamples) {
			CodePointCharStream cs = CodePointCharStream.fromString(sample, "bmp", false);
			assertEquals(sample.length(), cs.size());
			assertEquals(sample, cs.getText(Interval.of(0, sample.length() - 1)));
		}
		assertEquals(10, CodePointCharStream.fromString("abcdefghij", "compact", true).size());
		assertEquals(0x1F600, CodePointCharStream.fromString("ab\uD83D\uDE00cd", "compact", true).LA(3));
		assertEquals(0x1F600, CodePointCharStream.fromString("abcdefgh\uD83D\uDE00z", "jdk8", false).LA(9));

		// Surrogate pair & lone high surrogates spanning 8191..8192 chunk boundary
		char[] sp = new char[8200];
		Arrays.fill(sp, 'x');
		sp[8191] = '\uD83D';
		sp[8192] = '\uDE00';
		CodePointCharStream csPair = CodePointCharStream.fromString(new String(sp), "pair", false);
		assertEquals(CodePointCharStream.CodePoint32BitCharStream.class, csPair.getClass());
		assertEquals(8199, csPair.size());
		assertEquals(0x1F600, csPair.codePointAt(8191));

		char[] loneMid = new char[8200];
		Arrays.fill(loneMid, 'y');
		loneMid[8191] = '\uD800';
		CodePointCharStream csLoneMid = CodePointCharStream.fromString(new String(loneMid), "loneMid", false);
		assertEquals(8200, csLoneMid.size());
		assertEquals('\uD800', csLoneMid.codePointAt(8191));
		assertEquals('y', csLoneMid.codePointAt(8192));

		char[] loneEnd = new char[8192];
		Arrays.fill(loneEnd, 'z');
		loneEnd[8191] = '\uDBFF';
		CodePointCharStream csLoneEnd = CodePointCharStream.fromString(new String(loneEnd), "loneEnd", false);
		assertEquals(8192, csLoneEnd.size());
		assertEquals('\uDBFF', csLoneEnd.codePointAt(8191));
		assertEquals("z\uDBFF", csLoneEnd.getText(8190, 8191));

		// 8-bit getText edge cases + scanAsciiSelfLoop on String & 8-bit streams
		String mixedLatin1 = "a\u00e9\r\nhello \u00a9\u00ff world";
		byte[] l1Bytes = mixedLatin1.getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream bcs = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(l1Bytes)));
		assertEquals("", bcs.getText(Interval.of(2, 1)));
		assertEquals("a", bcs.getText(Interval.of(0, 0)));
		assertEquals("\u00e9", bcs.getText(Interval.of(1, 1)));
		assertEquals("\r\n", bcs.getText(Interval.of(2, 3)));
		assertEquals(mixedLatin1, bcs.getText(Interval.of(0, l1Bytes.length - 1)));
		assertEquals("hello \u00a9\u00ff", bcs.getText(Interval.of(4, 11)));

		long loMask = (1L << '0') | (1L << '1');
		long hiMask = (1L << ('a' - 64)) | (1L << ('b' - 64));
		CodePointCharStream strStream = CharStreams.fromString("01ab\u00E9z");
		assertEquals(0, strStream.scanAsciiSelfLoop(0, 0, loMask, hiMask));
		assertEquals(4, strStream.scanAsciiSelfLoop(0, strStream.size(), loMask, hiMask));
		assertEquals(4, strStream.scanAsciiSelfLoop(0, 4, loMask, hiMask));
		CodePointCharStream strMiss = CharStreams.fromString("0!az");
		assertEquals(1, strMiss.scanAsciiSelfLoop(0, strMiss.size(), loMask, hiMask));
		assertEquals(3, strMiss.scanAsciiSelfLoop(2, strMiss.size(), loMask, hiMask));
		byte[] latin1 = new byte[] { '0', 'a', (byte) 0xE9, '!', 'z' };
		CodePointCharStream eightBit = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)));
		assertEquals(2, eightBit.scanAsciiSelfLoop(0, eightBit.size(), loMask, hiMask));
		assertEquals(3, eightBit.scanAsciiSelfLoop(3, eightBit.size(), loMask, hiMask));
		assertEquals(4, eightBit.scanAsciiSelfLoop(4, eightBit.size(), loMask, hiMask));
	}

	private static CodePointBuffer buildAppend(String input, int mode) {
		CodePointBuffer.Builder b = CodePointBuffer.builder(Math.max(1, input.length()));
		if (mode == 0) b.append(input);
		else if (mode == 1) b.append(CharBuffer.wrap(input.toCharArray()));
		else {
			CharBuffer ro = CharBuffer.wrap(input);
			assertFalse(ro.hasArray());
			b.append(ro);
		}
		return b.build();
	}

	private static void assertBuffersEqual(CodePointBuffer a, CodePointBuffer b) {
		assertEquals(a.getType(), b.getType());
		assertEquals(a.remaining(), b.remaining());
		for (int i = 0; i < a.remaining(); i++) assertEquals(a.get(i), b.get(i));
	}

	private static final class ScriptedCharset extends Charset {
		final boolean overflowDecodeOnce, overflowFlushOnce, flushError, stallUntilBig;
		ScriptedCharset(boolean od, boolean of, boolean fe, boolean stall) {
			super("X-ANTLR-SCRIPTED", null);
			this.overflowDecodeOnce = od;
			this.overflowFlushOnce = of;
			this.flushError = fe;
			this.stallUntilBig = stall;
		}
		@Override public boolean contains(Charset cs) { return false; }
		@Override public CharsetEncoder newEncoder() { throw new UnsupportedOperationException(); }
		@Override public CharsetDecoder newDecoder() {
			return new CharsetDecoder(this, 1.0f, 1.0f) {
				boolean didDecOv, didFlOv, didStall;
				@Override protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
					if (stallUntilBig && !didStall && in.remaining() >= 4096) {
						didStall = true;
						return CoderResult.UNDERFLOW;
					}
					if (overflowDecodeOnce && !didDecOv && in.hasRemaining()) {
						didDecOv = true;
						if (out.hasRemaining()) out.put((char) (in.get() & 0xFF));
						return CoderResult.OVERFLOW;
					}
					while (in.hasRemaining() && out.hasRemaining()) out.put((char) (in.get() & 0xFF));
					return in.hasRemaining() ? CoderResult.OVERFLOW : CoderResult.UNDERFLOW;
				}
				@Override protected CoderResult implFlush(CharBuffer out) {
					if (flushError) return CoderResult.malformedForLength(1);
					if (overflowFlushOnce && !didFlOv) {
						didFlOv = true;
						if (out.hasRemaining()) out.put('!');
						return CoderResult.OVERFLOW;
					}
					return CoderResult.UNDERFLOW;
				}
			};
		}
	}

	private abstract static class StubFileChannel extends FileChannel {
		@Override public int read(ByteBuffer dst) { return -1; }
		@Override public long read(ByteBuffer[] dsts, int o, int l) { return -1; }
		@Override public int write(ByteBuffer src) { return 0; }
		@Override public long write(ByteBuffer[] srcs, int o, int l) { return 0; }
		@Override public FileChannel position(long p) { return this; }
		@Override public FileChannel truncate(long s) { return this; }
		@Override public void force(boolean m) {}
		@Override public long transferTo(long p, long c, WritableByteChannel t) { return 0; }
		@Override public long transferFrom(ReadableByteChannel s, long p, long c) { return 0; }
		@Override public int read(ByteBuffer dst, long p) { return -1; }
		@Override public int write(ByteBuffer src, long p) { return 0; }
		@Override public MappedByteBuffer map(MapMode m, long p, long s) { return null; }
		@Override public FileLock lock(long p, long s, boolean sh) { return null; }
		@Override public FileLock tryLock(long p, long s, boolean sh) { return null; }
		@Override protected void implCloseChannel() {}
	}

	@Test
	public void testCharStreamsZipFsFromChannelOverloadsAndCodePointBufferNullTypeGuards() throws Exception {
		// 1. Non-default NIO FileSystem (ZipFileSystem) + 3-arg fromStream + fromChannel overloads & errors
		java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("antlr4-charstreams-zip");
		try {
			java.nio.file.Path utf8File = tmpDir.resolve("utf8.txt");
			java.nio.file.Files.write(utf8File, "hello \u4e16\u754c \uD83D\uDE00".getBytes(StandardCharsets.UTF_8));
			CharStream cs1 = CharStreams.fromPath(utf8File);
			assertEquals("hello \u4e16\u754c \uD83D\uDE00", cs1.getText(Interval.of(0, cs1.size() - 1)));
			assertEquals(utf8File.toString(), cs1.getSourceName());

			java.nio.file.Path zipPath = tmpDir.resolve("sample.zip");
			java.net.URI zipUri = java.net.URI.create("jar:" + zipPath.toUri());
			try (java.nio.file.FileSystem zfs = java.nio.file.FileSystems.newFileSystem(
					zipUri, Collections.singletonMap("create", "true"))) {
				java.nio.file.Path inside = zfs.getPath("/dir/inside.txt");
				java.nio.file.Files.createDirectories(inside.getParent());
				java.nio.file.Files.write(inside, "zip-content".getBytes(StandardCharsets.UTF_8));
				CharStream csZip = CharStreams.fromPath(inside);
				assertEquals("zip-content", csZip.getText(Interval.of(0, csZip.size() - 1)));
			}

			byte[] raw = "stream-data".getBytes(StandardCharsets.UTF_8);
			CharStream cs3 = CharStreams.fromStream(new ByteArrayInputStream(raw), StandardCharsets.UTF_8, raw.length);
			assertEquals("stream-data", cs3.getText(Interval.of(0, cs3.size() - 1)));
			assertEquals(IntStream.UNKNOWN_SOURCE_NAME, cs3.getSourceName());

			java.nio.file.Path chFile = tmpDir.resolve("ch.txt");
			java.nio.file.Files.write(chFile, "hello".getBytes(StandardCharsets.UTF_8));
			try (ReadableByteChannel ch = java.nio.file.Files.newByteChannel(chFile)) {
				assertEquals("hello", CharStreams.fromChannel(ch).toString());
			}
			try (ReadableByteChannel ch = java.nio.file.Files.newByteChannel(chFile)) {
				assertEquals("hello", CharStreams.fromChannel(ch, StandardCharsets.UTF_8).toString());
			}
			try (ReadableByteChannel ch = java.nio.file.Files.newByteChannel(chFile)) {
				CharStream named = CharStreams.fromChannel(ch, 16, CodingErrorAction.REPLACE, "named");
				assertEquals("hello", named.toString());
				assertEquals("named", named.getSourceName());
			}
			try (ReadableByteChannel ch = java.nio.file.Files.newByteChannel(chFile)) {
				CharStreams.bufferFromChannel(ch, StandardCharsets.UTF_8, 8,
					CodingErrorAction.REPLACE, (long) Integer.MAX_VALUE + 1L);
				fail("expected IOException for oversized inputSize");
			}
			catch (IOException expected) {
				assertTrue(expected.getMessage().contains("inputSize"));
			}
		}
		finally {
			try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(tmpDir)) {
				List<java.nio.file.Path> paths = new ArrayList<java.nio.file.Path>();
				walk.sorted(Collections.reverseOrder()).forEach(paths::add);
				for (java.nio.file.Path p : paths) {
					java.nio.file.Files.deleteIfExists(p);
				}
			}
		}

		// 2. CodePointBuffer null-type reflection switch defaults, non-zero arrayOffset, and wrong-type array guards
		CodePointBuffer bytes = CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 'x' }));
		java.lang.reflect.Field typeField = CodePointBuffer.class.getDeclaredField("type");
		typeField.setAccessible(true);
		typeField.set(bytes, null);
		assertThrows(RuntimeException.class, () -> bytes.position());
		assertThrows(RuntimeException.class, () -> bytes.position(0));
		assertThrows(RuntimeException.class, () -> bytes.remaining());
		assertThrows(RuntimeException.class, () -> bytes.get(0));
		assertThrows(RuntimeException.class, () -> bytes.arrayOffset());
		assertThrows(RuntimeException.class, () -> CodePointCharStream.fromBuffer(bytes));

		final CodePointBuffer slicedBytes = CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 0, 'z' }, 1, 1).slice());
		final CodePointBuffer offChars = CodePointBuffer.withChars(CharBuffer.wrap(new char[] { 0, 'y' }, 1, 1));
		final CodePointBuffer slicedChars = CodePointBuffer.withChars(CharBuffer.wrap(new char[] { 0, 'y' }, 1, 1).slice());
		final CodePointBuffer offInts = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 0, 'q' }, 1, 1));
		final CodePointBuffer slicedInts = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 0, 'q' }, 1, 1).slice());
		if (CodePointCharStream.class.desiredAssertionStatus()) {
			assertThrows(AssertionError.class, () -> CodePointCharStream.fromBuffer(slicedBytes));
			assertThrows(AssertionError.class, () -> CodePointCharStream.fromBuffer(offChars));
			assertThrows(AssertionError.class, () -> CodePointCharStream.fromBuffer(slicedChars));
			assertThrows(AssertionError.class, () -> CodePointCharStream.fromBuffer(offInts));
			assertThrows(AssertionError.class, () -> CodePointCharStream.fromBuffer(slicedInts));
		}
		else {
			assertEquals(1, CodePointCharStream.fromBuffer(slicedBytes).size());
			assertEquals(1, CodePointCharStream.fromBuffer(offChars).size());
			assertEquals(1, CodePointCharStream.fromBuffer(offInts).size());
		}

		final CodePointBuffer chars = CodePointBuffer.withChars(CharBuffer.wrap(new char[] { 'a' }));
		final CodePointBuffer ints = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 'A' }));
		Class<? extends Throwable> wrongTypeEx = CodePointBuffer.class.desiredAssertionStatus()
			? AssertionError.class
			: NullPointerException.class;
		assertThrows(wrongTypeEx, () -> bytes.charArray());
		assertThrows(wrongTypeEx, () -> bytes.intArray());
		assertThrows(wrongTypeEx, () -> chars.byteArray());
		assertThrows(wrongTypeEx, () -> chars.intArray());
		assertThrows(wrongTypeEx, () -> ints.byteArray());
		assertThrows(wrongTypeEx, () -> ints.charArray());
	}

	@Test
	public void testCodePointCharStreamEofSeekErrorsAndCharStreamsReportDecoderErrors() throws IOException {
		// 1. CodePointCharStream: consume() at EOF (L203), seek(-1) (L258, L262-263),
		//    and out-of-bounds getText(-1, 0) / getText(0, -2) on String (L444), 8Bit (L604), 16Bit (L752)!
		CodePointCharStream sStream = CharStreams.fromString("ab");
		sStream.consume();
		sStream.consume();
		assertThrows(IllegalStateException.class, () -> sStream.consume()); // L203!
		assertThrows(IllegalArgumentException.class, () -> sStream.seek(-1)); // L262-263!
		assertThrows(StringIndexOutOfBoundsException.class, () -> ((CodePointCharStream.CodePointStringCharStream) sStream).getText(-1, 0));

		CodePointCharStream bStream = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 'a', 'b' })));
		assertThrows(StringIndexOutOfBoundsException.class, () -> ((CodePointCharStream.CodePoint8BitCharStream) bStream).getText(-1, 0));

		CodePointCharStream cStream = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap(new char[] { '\u0100', 'b' })));
		assertThrows(StringIndexOutOfBoundsException.class, () -> ((CodePointCharStream.CodePoint16BitCharStream) cStream).getText(-1, 0));

		// 2. CharStreams.fromStream > 131,072 bytes pure ASCII (L335 chunkLimit >= 131072)
		byte[] bigAscii = new byte[150_000];
		java.util.Arrays.fill(bigAscii, (byte) 'a');
		CharStream bigCs = CharStreams.fromStream(new ByteArrayInputStream(bigAscii), StandardCharsets.UTF_8);
		assertEquals(150_000, bigCs.size());

		// 3. CharStreams.fromChannel with CodingErrorAction.REPORT:
		//    (a) malformed UTF-8 triggers drainDecoderStep result.throwException() (L400)!
		try (ReadableByteChannel badUtf8 = Channels.newChannel(new ByteArrayInputStream(new byte[] { (byte) 0xFF, (byte) 0xFE }))) {
			CharStreams.fromChannel(badUtf8, StandardCharsets.UTF_8, 16, CodingErrorAction.REPORT, "bad-utf8", -1L);
			fail("expected MalformedInputException");
		}
		catch (java.nio.charset.CharacterCodingException expected) {
			assertTrue(expected instanceof java.nio.charset.MalformedInputException);
			assertEquals(1, ((java.nio.charset.MalformedInputException) expected).getInputLength());
		}

		//    (b) custom Charset whose CharsetDecoder.implFlush returns malformedForLength(1) -> flushResult.throwException() (L418)!
		java.nio.charset.Charset flushErrorCharset = new java.nio.charset.Charset("X-FlushErr", null) {
			@Override public boolean contains(java.nio.charset.Charset cs) { return false; }
			@Override public java.nio.charset.CharsetEncoder newEncoder() { throw new UnsupportedOperationException(); }
			@Override public java.nio.charset.CharsetDecoder newDecoder() {
				return new java.nio.charset.CharsetDecoder(this, 1.0f, 1.0f) {
					@Override protected java.nio.charset.CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
						while (in.hasRemaining() && out.hasRemaining()) {
							out.put((char) (in.get() & 0xFF));
						}
						return in.hasRemaining() ? java.nio.charset.CoderResult.OVERFLOW : java.nio.charset.CoderResult.UNDERFLOW;
					}
					@Override protected java.nio.charset.CoderResult implFlush(CharBuffer out) {
						return java.nio.charset.CoderResult.malformedForLength(1);
					}
				};
			}
		};
		try (ReadableByteChannel ch = Channels.newChannel(new ByteArrayInputStream(new byte[] { 'a', 'b' }))) {
			CharStreams.fromChannel(ch, flushErrorCharset, 16, CodingErrorAction.REPORT, "flush-err", -1L);
			fail("expected CharacterCodingException from flush");
		}
		catch (java.nio.charset.CharacterCodingException expected) {
			assertTrue(expected instanceof java.nio.charset.MalformedInputException);
			assertEquals(1, ((java.nio.charset.MalformedInputException) expected).getInputLength());
		}
	}
}
