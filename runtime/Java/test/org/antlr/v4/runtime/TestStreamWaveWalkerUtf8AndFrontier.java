/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.pattern.ParseTreeMatch;
import org.antlr.v4.runtime.tree.pattern.ParseTreePattern;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.channels.Channels;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.*;

/**
 * Targeted tests for {@code RS-3b} (zero-wrap immutable {@link ByteBuffer}
 * SWAR {@code findFirstNonAscii}, lazy {@code Builder.directScratch}, 64-byte
 * sequential UTF-8 {@code probeLeadingType}, {@link CodePointBuffer.Type}
 * parity, register-resident UTF-8 chunk decoding, and read-only fault
 * atomicity), {@code RS-ROLLBACK} walker parity + {@code S1066}
 * {@code SmallChildListWalker.releaseToStripes}, and {@code CQ-S2}
 * ({@link BufferedTokenStream} NPE, {@link Locale#ROOT}).
 */
public class TestStreamWaveWalkerUtf8AndFrontier {

	private static class Ctx0 extends ParserRuleContext {}
	private static class Ctx1 extends ParserRuleContext {}

	private static final class RecordingListener implements ParseTreeListener {
		final List<String> events = new ArrayList<String>();
		@Override public void visitTerminal(TerminalNode node) { events.add("T:" + node.getText()); }
		@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) { events.add("E:" + node.getText()); }
		@Override public void enterEveryRule(ParserRuleContext ctx) { events.add("+" + ctx.getClass().getSimpleName()); }
		@Override public void exitEveryRule(ParserRuleContext ctx) { events.add("-" + ctx.getClass().getSimpleName()); }
	}

	@Test
	public void testWalkerParityAndSmallChildListWalkerReleaseS1066() {
		ParserRuleContext root = new Ctx0();
		ParserRuleContext child = new Ctx1();
		child.addChild(new TerminalNodeImpl(new CommonToken(1, "k")));
		root.addChild(child);
		root.addChild(new Ctx1());

		RecordingListener defL = new RecordingListener();
		ParseTreeWalker.DEFAULT.walk(defL, root);
		RecordingListener iterL = new RecordingListener();
		IterativeParseTreeWalker.DEFAULT.walk(iterL, root);
		assertEquals(defL.events, iterL.events);

		// Virtual stripe pool release helper S1066 coverage (empty slot, cleared ref, busy slot)
		AtomicReferenceArray<SoftReference<Object[]>> stripes = new AtomicReferenceArray<SoftReference<Object[]>>(64);
		Object[] bundle = new Object[7];
		bundle[6] = new SoftReference<Object[]>(bundle);
		SmallChildListWalker.releaseToStripes(stripes, bundle, 1, 0);
		assertSame(bundle, SmallChildListWalker.borrowFromStripes(stripes, 1, 0));

		// Fill all 64 slots with live refs to exercise non-null live existing arm
		Object[] live = new Object[7];
		SoftReference<Object[]> liveRef = new SoftReference<Object[]>(live);
		for (int i = 0; i < 64; i++) {
			stripes.set(i, liveRef);
		}
		SmallChildListWalker.releaseToStripes(stripes, bundle, 1, 0);
		// Cleared SoftReference arm
		for (int i = 0; i < 64; i++) {
			stripes.set(i, new SoftReference<Object[]>(null));
		}
		SmallChildListWalker.releaseToStripes(stripes, bundle, 1, 0);
		assertSame(bundle, SmallChildListWalker.borrowFromStripes(stripes, 1, 0));
	}

	@Test
	public void testFindFirstNonAsciiByteBufferImmutabilityAndSliceIndexSpace() {
		// Verify zero mutation of order(), position(), limit() across heap, sliced, direct, direct-sliced, read-only
		byte[] raw = new byte[96];
		Arrays.fill(raw, (byte) 'A');
		raw[70] = (byte) 0xC3;

		for (ByteOrder ord : new ByteOrder[] { ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN }) {
			// 1. Heap sliced (arrayOffset > 0): buffer-relative [0, 64) has non-ASCII at 70-20 = 50
			ByteBuffer backing = ByteBuffer.wrap(raw, 20, 64).slice().order(ord);
			backing.position(4);
			backing.limit(60);
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAscii(backing, 4, 60));
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(backing, 4, 50));
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(backing, 4, 12)); // < 16 B scalar
			// Directly test monomorphic heap SWAR path (production JDK 9+ hot path, also verified on JDK 8)
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAsciiHeapSwar(backing, backing.array(), backing.arrayOffset(), 4, 60));
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAsciiHeapSwar(backing, backing.array(), backing.arrayOffset(), 4, 50));
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAsciiHeapSwar(backing, backing.array(), backing.arrayOffset(), 48, 52));
			assertEquals(ord, backing.order());
			assertEquals(4, backing.position());
			assertEquals(60, backing.limit());

			// 2. Direct sliced (>= 16 B SWAR on JDK 8/17/25 and < 16 B scalar)
			ByteBuffer dir = ByteBuffer.allocateDirect(96);
			dir.put(raw);
			dir.position(20);
			dir.limit(84);
			ByteBuffer dirSlice = dir.slice().order(ord);
			dirSlice.position(3);
			dirSlice.limit(58);
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAscii(dirSlice, 3, 58));
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(dirSlice, 3, 50));
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAscii(dirSlice, 45, 55)); // < 16 B with non-ASCII
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(dirSlice, 3, 10)); // < 16 B pure ASCII
			assertEquals(ord, dirSlice.order());
			assertEquals(3, dirSlice.position());
			assertEquals(58, dirSlice.limit());

			// 3. Read-only heap buffer (hasArray() == false, isDirect() == false)
			ByteBuffer ro = ByteBuffer.wrap(raw, 20, 64).slice().asReadOnlyBuffer().order(ord);
			ro.position(2);
			ro.limit(60);
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAscii(ro, 2, 60));
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(ro, 2, 50));
			assertEquals(50, CodePointUtf8ChunkDecoder.findFirstNonAscii(ro, 46, 54)); // < 16 B with non-ASCII
			assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(ro, 2, 10)); // < 16 B pure ASCII
			assertEquals(ord, ro.order());
			assertEquals(2, ro.position());
			assertEquals(60, ro.limit());
		}

		// Raw byte[] overload (>= 16 B and < 16 B, ASCII and non-ASCII)
		assertEquals(70, CodePointUtf8ChunkDecoder.findFirstNonAscii(raw, 0, raw.length));
		assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(raw, 0, 70));
		assertEquals(70, CodePointUtf8ChunkDecoder.findFirstNonAscii(raw, 65, 75));
		assertEquals(-1, CodePointUtf8ChunkDecoder.findFirstNonAscii(raw, 0, 10));
	}

	@Test
	public void testUtf8LookaheadTypeParityDirectScratchAndEdgeBranches() throws Exception {
		// 1. Pure ASCII >= 64 B and < 16 B -> Type.BYTE
		StringBuilder longAscii = new StringBuilder();
		for (int i = 0; i < 200; i++) {
			longAscii.append("public class Foo").append(i).append(" {}\n");
		}
		byte[] asciiBytes = longAscii.toString().getBytes(StandardCharsets.UTF_8);
		CodePointCharStream csLong = CharStreams.fromByteBuffer(ByteBuffer.wrap(asciiBytes));
		assertEquals(longAscii.toString(), csLong.toString());
		assertTrue(csLong instanceof CodePointCharStream.CodePoint8BitCharStream);

		CodePointCharStream csShort = CharStreams.fromByteBuffer(ByteBuffer.wrap("hi!".getBytes(StandardCharsets.UTF_8)));
		assertEquals("hi!", csShort.toString());
		assertTrue(csShort instanceof CodePointCharStream.CodePoint8BitCharStream);

		// 2. Type.BYTE parity: 0xC2..0xC3 Latin-1 stays Type.BYTE (both single buffer and 1-byte chunks)
		String latin1 = "0123456789abcdef_caf\u00E9_\u00A0_\u00FF_tail";
		byte[] latBytes = latin1.getBytes(StandardCharsets.UTF_8);
		CodePointCharStream csLat = CharStreams.fromByteBuffer(ByteBuffer.wrap(latBytes));
		assertEquals(latin1, csLat.toString());
		assertTrue(csLat instanceof CodePointCharStream.CodePoint8BitCharStream);

		CodePointBuffer.Builder bSplitLat = CodePointBuffer.builder(4);
		for (int i = 0; i < latBytes.length; i++) {
			bSplitLat.appendUtf8(ByteBuffer.wrap(latBytes, i, 1));
		}
		CodePointBuffer splitBuf = bSplitLat.build();
		assertEquals(CodePointBuffer.Type.BYTE, splitBuf.getType());
		assertEquals(latin1, CodePointCharStream.fromBuffer(splitBuf).toString());

		// 3. 64-byte sequential probeLeadingType: Latin-1 + Greek + CJK followed by valid 4-byte emoji -> direct INT!
		String mixedHead = "prefix_0123456789_caf\u00E9_\u03B1\u03B2_\u4E2D\u6587_\uD83D\uDE00_end";
		byte[] mixedHeadBytes = mixedHead.getBytes(StandardCharsets.UTF_8);
		CodePointCharStream csMixedInt = CharStreams.fromByteBuffer(ByteBuffer.wrap(mixedHeadBytes));
		assertEquals(mixedHead, csMixedInt.toString());
		assertTrue(csMixedInt instanceof CodePointCharStream.CodePoint32BitCharStream);

		// Streaming decodeArrayByte sees 0xC3 0xA9 (stays BYTE), then 0xCE 0xB1 followed within 64B by emoji -> direct BYTE->INT
		CodePointBuffer.Builder bJumpInt = CodePointBuffer.builder(4);
		bJumpInt.appendUtf8(ByteBuffer.wrap(mixedHeadBytes));
		assertEquals(CodePointBuffer.Type.INT, bJumpInt.getType());
		assertEquals(mixedHead, CodePointCharStream.fromBuffer(bJumpInt.build()).toString());

		// 4. probeLeadingType malformed sequences NEVER falsely select Type.INT; every malformed arm covered!
		byte[][] malformedOnlyChar = {
			new byte[] { 'a', 'b', (byte) 0xF0, ' ' },                              // malformed 4-byte
			new byte[] { 'a', 'b', (byte) 0xF5, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, // > 0xF4 invalid lead
			new byte[] { 'a', 'b', (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, // overlong 4-byte
			new byte[] { 'a', 'b', (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 }, // > U+10FFFF
			new byte[] { 'a', 'b', (byte) 0xF0, (byte) 0x9F },                      // truncated 4-byte
			new byte[] { 'a', 'b', (byte) 0xC2 },                                   // truncated 0xC2
			new byte[] { 'a', 'b', (byte) 0xC3, ' ' },                              // malformed 0xC3
			new byte[] { 'a', 'b', (byte) 0xC4, ' ' },                              // malformed 0xC4..0xDF
			new byte[] { 'a', 'b', (byte) 0xE0, (byte) 0x80, (byte) 0x80 },         // overlong 3-byte
			new byte[] { 'a', 'b', (byte) 0xED, (byte) 0xA0, (byte) 0x80 },         // surrogate 3-byte
			new byte[] { 'a', 'b', (byte) 0xE2, (byte) 0x82, ' ' },                 // bad 3rd byte
			new byte[] { 'a', 'b', (byte) 0xE2 },                                   // truncated 3-byte
			new byte[] { 'a', 'b', (byte) 0x80, (byte) 0xBF, (byte) 0xC1 }          // stray cont + invalid 0xC1
		};
		for (byte[] seq : malformedOnlyChar) {
			CodePointCharStream cs = CharStreams.fromByteBuffer(ByteBuffer.wrap(seq));
			assertTrue("Malformed sequence must stay CHAR, never INT",
				cs instanceof CodePointCharStream.CodePoint16BitCharStream);
			assertTrue(cs.toString().indexOf('\uFFFD') >= 0);
		}

		// Malformed 2/3-byte followed by valid 4-byte within 64B -> INT (matches maximal-subpart RFC 3629)
		byte[] malformedThenEmoji = new byte[] {
			'a', (byte) 0xC3, (byte) 0xE0, (byte) 0x80, (byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80
		};
		CodePointCharStream csMalEmoji = CharStreams.fromByteBuffer(ByteBuffer.wrap(malformedThenEmoji));
		assertTrue(csMalEmoji instanceof CodePointCharStream.CodePoint32BitCharStream);
		assertEquals("a\uFFFD\uFFFD\uFFFD\uD83D\uDE00", csMalEmoji.toString());

		// 5. Lazy Builder.directScratch: pure-ASCII direct leaves scratch null; growing direct chunks reuse scratch!
		Field scratchField = CodePointBuffer.Builder.class.getDeclaredField("directScratch");
		scratchField.setAccessible(true);
		CodePointBuffer.Builder bDir = CodePointBuffer.builder(16);
		ByteBuffer dAscii = ByteBuffer.allocateDirect(32);
		dAscii.put("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)).flip();
		bDir.appendUtf8(dAscii);
		assertNull("Pure-ASCII direct chunk must not allocate directScratch", scratchField.get(bDir));

		// Small 7-byte non-ASCII direct chunk ("a" ASCII prefix copied directly -> 6-byte non-ASCII tail allocates scratch)
		byte[] smallUtf8 = "a\u00E9\u20AC!".getBytes(StandardCharsets.UTF_8);
		ByteBuffer dSmall = ByteBuffer.allocateDirect(smallUtf8.length);
		dSmall.put(smallUtf8).flip();
		bDir.appendUtf8(dSmall);
		byte[] s1 = (byte[]) scratchField.get(bDir);
		assertNotNull(s1);
		assertEquals(smallUtf8.length - 1, s1.length);

		// Larger 128-byte direct chunk -> grows scratch
		byte[] medUtf8 = ("prefix_" + mixedHead + "_suffix_0123456789abcdef0123456789abcdef").getBytes(StandardCharsets.UTF_8);
		ByteBuffer dMed = ByteBuffer.allocateDirect(medUtf8.length);
		dMed.put(medUtf8).flip();
		bDir.appendUtf8(dMed);
		byte[] s2 = (byte[]) scratchField.get(bDir);
		assertTrue(s2.length >= medUtf8.length);

		// Next equally-sized direct chunk -> REUSES exact same byte[] instance!
		dMed.rewind();
		bDir.appendUtf8(dMed);
		assertSame("Subsequent direct chunks must reuse directScratch without reallocation", s2, scratchField.get(bDir));

		// Full 5 KiB direct chunk -> caps at DIRECT_CHUNK_SIZE (4096)
		byte[] hugeChunk = new byte[5000];
		Arrays.fill(hugeChunk, (byte) 'x');
		hugeChunk[10] = (byte) 0xE2; hugeChunk[11] = (byte) 0x82; hugeChunk[12] = (byte) 0xAC;
		ByteBuffer dHuge = ByteBuffer.allocateDirect(hugeChunk.length);
		dHuge.put(hugeChunk).flip();
		bDir.appendUtf8(dHuge);
		assertEquals(CodePointUtf8ChunkDecoder.DIRECT_CHUNK_SIZE, ((byte[]) scratchField.get(bDir)).length);
		assertTrue(bDir.build().remaining() > 5000);

		// 6. Tiny builder growth inside BYTE/CHAR/INT register loops + split-chunk transitions & CHAR->INT via drainSlowSequence
		StringBuilder big = new StringBuilder();
		for (int i = 0; i < 600; i++) {
			big.append("ascii_run_").append(i).append(" caf\u00E9 ");
		}
		for (int i = 0; i < 600; i++) {
			big.append("bmp_\u20AC_\u4E2D_").append(i).append(' ');
		}
		for (int i = 0; i < 400; i++) {
			big.append("sup_\uD83D\uDE00_\uD83C\uDF89_").append(i).append(' ');
		}
		String bigStr = big.toString();
		byte[] bigUtf8 = bigStr.getBytes(StandardCharsets.UTF_8);
		assertEquals(bigStr, CharStreams.fromByteBuffer(ByteBuffer.wrap(bigUtf8)).toString());
		ByteBuffer direct = ByteBuffer.allocateDirect(bigUtf8.length);
		direct.put(bigUtf8).flip();
		assertEquals(bigStr, CharStreams.fromByteBuffer(direct).toString());

		// Tiny initial builder(2) forcing outPos == outLim growth in BYTE (ASCII & Latin-1), CHAR (>4096), and INT (>4096) loops
		StringBuilder growByte = new StringBuilder("\u00E9");
		for (int i = 0; i < 40; i++) {
			growByte.append("abcd\u00E9");
		}
		CodePointBuffer.Builder bTinyByte = CodePointBuffer.builder(2);
		bTinyByte.appendUtf8(ByteBuffer.wrap(growByte.toString().getBytes(StandardCharsets.UTF_8)));
		assertEquals(growByte.toString(), CodePointCharStream.fromBuffer(bTinyByte.build()).toString());

		StringBuilder growChar = new StringBuilder();
		for (int i = 0; i < 8500; i++) {
			growChar.append('a');
		}
		growChar.append("\u4E2D");
		CodePointBuffer.Builder bTinyChar = CodePointBuffer.builder(2);
		bTinyChar.appendUtf8(ByteBuffer.wrap("\u20AC".getBytes(StandardCharsets.UTF_8)));
		bTinyChar.appendUtf8(ByteBuffer.wrap(growChar.toString().getBytes(StandardCharsets.UTF_8)));
		assertEquals("\u20AC" + growChar.toString(), CodePointCharStream.fromBuffer(bTinyChar.build()).toString());

		StringBuilder growInt = new StringBuilder();
		for (int i = 0; i < 8500; i++) {
			growInt.append('b');
		}
		growInt.append("\uD83C\uDF89");
		CodePointBuffer.Builder bTinyInt = CodePointBuffer.builder(2);
		bTinyInt.appendUtf8(ByteBuffer.wrap("\uD83D\uDE00".getBytes(StandardCharsets.UTF_8)));
		bTinyInt.appendUtf8(ByteBuffer.wrap(growInt.toString().getBytes(StandardCharsets.UTF_8)));
		assertEquals("\uD83D\uDE00" + growInt.toString(), CodePointCharStream.fromBuffer(bTinyInt.build()).toString());

		// Writable direct backing buffer inside Builder -> exercises 100% of decodeArrayGeneric & tryDecodeFullSeq!
		CodePointBuffer.Builder bGen = CodePointBuffer.builder(8);
		Field typeF = CodePointBuffer.Builder.class.getDeclaredField("type");
		typeF.setAccessible(true);
		Field bbF = CodePointBuffer.Builder.class.getDeclaredField("byteBuffer");
		bbF.setAccessible(true);
		Field ibF = CodePointBuffer.Builder.class.getDeclaredField("intBuffer");
		ibF.setAccessible(true);
		typeF.set(bGen, CodePointBuffer.Type.INT);
		bbF.set(bGen, null);
		ibF.set(bGen, ByteBuffer.allocateDirect(256).asIntBuffer());
		byte[] genInput = new byte[] {
			'a', (byte) 0xFF,
			(byte) 0xC4, (byte) 0x80,
			(byte) 0xC4, 'x',
			(byte) 0xE2, (byte) 0x82, (byte) 0xAC,
			(byte) 0xE0, (byte) 0x80, (byte) 0x80,
			(byte) 0xE2, (byte) 0x82, 'y',
			(byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80,
			(byte) 0xF0, 'z',
			(byte) 0xE2
		};
		bGen.appendUtf8(ByteBuffer.wrap(genInput));
		bGen.finishUtf8();
		CodePointBuffer genBuf = bGen.build();
		assertEquals(15, genBuf.remaining());
		assertEquals('a', genBuf.get(0));
		assertEquals(0xFFFD, genBuf.get(1));
		assertEquals(0x0100, genBuf.get(2));
		assertEquals(0x20AC, genBuf.get(5));
		assertEquals(0x1F600, genBuf.get(11));

		// Truncated prefixes in BYTE: valid completion vs invalid continuation followed by tail
		CodePointBuffer.Builder b4Ok = CodePointBuffer.builder(8);
		b4Ok.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xF0, (byte) 0x9F }));
		assertEquals(CodePointBuffer.Type.BYTE, b4Ok.getType());
		b4Ok.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0x98, (byte) 0x80, 'z' }));
		CodePointBuffer okBuf = b4Ok.build();
		assertEquals(CodePointBuffer.Type.INT, okBuf.getType());
		assertEquals("a\uD83D\uDE00z", CodePointCharStream.fromBuffer(okBuf).toString());

		// Truncated 4-byte in BYTE with bad 2nd byte in same chunk -> drainSlowSequence returns i < lim -> decodeArray tail
		CodePointBuffer.Builder b4Bad = CodePointBuffer.builder(8);
		b4Bad.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xF0, 'x' }));
		assertEquals("a\uFFFDx", CodePointCharStream.fromBuffer(b4Bad.build()).toString());

		// Truncated 2-byte and 3-byte prefixes in BYTE
		CodePointBuffer.Builder bTrunc2 = CodePointBuffer.builder(8);
		bTrunc2.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xC4 }));
		bTrunc2.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0x80, 'b' }));
		assertEquals("a\u0100b", CodePointCharStream.fromBuffer(bTrunc2.build()).toString());

		CodePointBuffer.Builder bTrunc3 = CodePointBuffer.builder(8);
		bTrunc3.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xE2, (byte) 0x82 }));
		bTrunc3.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0xAC, 'b' }));
		assertEquals("a\u20ACb", CodePointCharStream.fromBuffer(bTrunc3.build()).toString());

		// Truncated 3-byte in BYTE with bad 2nd byte in same chunk -> returns i < lim -> decodeArray tail
		CodePointBuffer.Builder bTrunc3Bad = CodePointBuffer.builder(8);
		bTrunc3Bad.appendUtf8(ByteBuffer.wrap(new byte[] { 'a', (byte) 0xE2, 'y' }));
		assertEquals("a\uFFFDy", CodePointCharStream.fromBuffer(bTrunc3Bad.build()).toString());

		// CHAR -> INT upgrade via cross-chunk pending 4-byte + trailing bytes in same chunk & malformed CHAR/INT runs
		CodePointBuffer.Builder bCharSplit4 = CodePointBuffer.builder(8);
		bCharSplit4.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0xE2, (byte) 0x82, (byte) 0xAC, (byte) 0xF0, (byte) 0x9F }));
		assertEquals(CodePointBuffer.Type.CHAR, bCharSplit4.getType());
		bCharSplit4.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0x98, (byte) 0x80, 'k', (byte) 0xE2, (byte) 0x82 }));
		assertEquals(CodePointBuffer.Type.INT, bCharSplit4.getType());
		bCharSplit4.appendUtf8(ByteBuffer.wrap(new byte[] { (byte) 0xAC }));
		assertEquals("\u20AC\uD83D\uDE00k\u20AC", CodePointCharStream.fromBuffer(bCharSplit4.build()).toString());

		// Malformed 2/3/4-byte sequences inside CHAR and INT register loops
		byte[] malformedMix = new byte[] {
			(byte) 0xE2, (byte) 0x82, (byte) 0xAC,
			(byte) 0xFF, 'x',
			(byte) 0xC4, 'y',
			(byte) 0xE2, (byte) 0x20, 'z',
			(byte) 0xF0, (byte) 0x20, 'w',
			(byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80,
			(byte) 0xFF, 'a',
			(byte) 0xC4, 'b',
			(byte) 0xE2, (byte) 0x20, 'c',
			(byte) 0xF0, (byte) 0x20, 'd',
			(byte) 0xF0, (byte) 0x9F // truncated at end of INT chunk (i >= lim return)
		};
		assertEquals("\u20AC\uFFFDx\uFFFDy\uFFFD z\uFFFD w\uD83D\uDE00\uFFFDa\uFFFDb\uFFFD c\uFFFD d\uFFFD",
			CharStreams.fromByteBuffer(ByteBuffer.wrap(malformedMix)).toString());

		// 7. decodeArrayGeneric & tryDecodeFullSeq fault-injection across BYTE, CHAR, INT (valid + invalid 2/3/4-byte)
		exerciseGenericReadOnly(CodePointBuffer.Type.BYTE, new byte[] { 'a' });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { 'a' });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xFF });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xC4, (byte) 0x80 });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xC4, 'x' });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xE2, (byte) 0x82, (byte) 0xAC });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0x80 });
		exerciseGenericReadOnly(CodePointBuffer.Type.CHAR, new byte[] { (byte) 0xE2, (byte) 0x82, 'x' });
		exerciseGenericReadOnly(CodePointBuffer.Type.INT, new byte[] { 'a' });
		exerciseGenericReadOnly(CodePointBuffer.Type.INT, new byte[] { (byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80 });
		exerciseGenericReadOnly(CodePointBuffer.Type.INT, new byte[] { (byte) 0xF0, 'x' });

		// 8. Large > 1 MiB ASCII prefix followed by non-ASCII tail (fromHeapUtf8 headroom cap)
		byte[] bigPrefixUtf8 = new byte[(1 << 20) + 12];
		Arrays.fill(bigPrefixUtf8, 0, (1 << 20) + 4, (byte) 'a');
		bigPrefixUtf8[(1 << 20) + 4] = (byte) 0xE2;
		bigPrefixUtf8[(1 << 20) + 5] = (byte) 0x82;
		bigPrefixUtf8[(1 << 20) + 6] = (byte) 0xAC;
		Arrays.fill(bigPrefixUtf8, (1 << 20) + 7, (1 << 20) + 12, (byte) 'z');
		CodePointCharStream bigPrefCs = CharStreams.fromByteBuffer(ByteBuffer.wrap(bigPrefixUtf8));
		assertEquals((1 << 20) + 10, bigPrefCs.size());
		assertEquals('\u20AC', bigPrefCs.LA((1 << 20) + 5));
	}

	private static void exerciseGenericReadOnly(CodePointBuffer.Type type, byte[] input) throws Exception {
		CodePointBuffer.Builder b = CodePointBuffer.builder(8);
		Field typeF = CodePointBuffer.Builder.class.getDeclaredField("type");
		typeF.setAccessible(true);
		Field bbF = CodePointBuffer.Builder.class.getDeclaredField("byteBuffer");
		bbF.setAccessible(true);
		Field cbF = CodePointBuffer.Builder.class.getDeclaredField("charBuffer");
		cbF.setAccessible(true);
		Field ibF = CodePointBuffer.Builder.class.getDeclaredField("intBuffer");
		ibF.setAccessible(true);
		typeF.set(b, type);
		bbF.set(b, type == CodePointBuffer.Type.BYTE ? ByteBuffer.allocate(8).asReadOnlyBuffer() : null);
		cbF.set(b, type == CodePointBuffer.Type.CHAR ? CharBuffer.allocate(8).asReadOnlyBuffer() : null);
		ibF.set(b, type == CodePointBuffer.Type.INT ? IntBuffer.allocate(8).asReadOnlyBuffer() : null);

		ByteBuffer in = ByteBuffer.wrap(input);
		try {
			b.appendUtf8(in);
			fail("Expected ReadOnlyBufferException for " + type);
		}
		catch (ReadOnlyBufferException expected) {
			assertTrue(in.position() <= input.length);
		}
	}

	@Test
	public void testCqS2BufferedTokenStreamNpeAndLocaleRoot() throws IOException {
		try {
			new BufferedTokenStream(null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertEquals("tokenSource cannot be null", expected.getMessage());
		}

		Locale prev = Locale.getDefault();
		try {
			Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
			assertEquals("\\u0001", LexerDiagnostics.escapeCodePoint(0x01));

			try {
				CharStreams.bufferFromChannel(
					Channels.newChannel(new ByteArrayInputStream(new byte[0])),
					StandardCharsets.UTF_8, 16, CodingErrorAction.REPLACE, Long.MAX_VALUE);
				fail("Expected IOException for oversized inputSize");
			}
			catch (IOException expected) {
				assertTrue(expected.getMessage().contains("larger than max"));
				assertTrue(expected.getMessage().matches(".*[0-9]+.*"));
			}

			TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(1, "a"));
			ParseTreeMatch m = new ParseTreeMatch(
				leaf, new ParseTreePattern(null, "a", 0, leaf), new MultiMap<String, ParseTree>(), null);
			assertEquals("Match succeeded; found 0 labels", m.toString());
		}
		finally {
			Locale.setDefault(prev);
		}
	}
}
