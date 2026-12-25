/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Exhaustive tests for {@link UnicodeBinaryReader}, {@link FrontCodedAsciiTable},
 * {@link UnicodeData}, and {@link UnicodeDataBinaryGenerator}.
 */
public class TestCovIter1ToolCoreUnicode {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static void writeIntBE(ByteArrayOutputStream out, int v) {
		out.write((v >>> 24) & 0xFF);
		out.write((v >>> 16) & 0xFF);
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}

	private static void writeShortBE(ByteArrayOutputStream out, int v) {
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}

	private static void writeVarint(ByteArrayOutputStream out, int value) {
		int v = value;
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	private static byte[] buildAnudHeader(int magic, int version, int sectionCount, int[][] sections, byte[] trailing) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		writeIntBE(out, magic);
		writeShortBE(out, version);
		writeShortBE(out, sectionCount);
		for (int[] s : sections) {
			writeIntBE(out, s[0]);
			writeIntBE(out, s[1]);
			writeIntBE(out, s[2]);
		}
		if (trailing != null) {
			out.write(trailing, 0, trailing.length);
		}
		return out.toByteArray();
	}

	@Test
	public void testUnicodeBinaryReaderValidationVarintsAndZeroSkipStream() throws Exception {
		// varintSize across all 5 byte-width tiers
		assertEquals(1, UnicodeBinaryReader.varintSize(0));
		assertEquals(1, UnicodeBinaryReader.varintSize(0x7F));
		assertEquals(2, UnicodeBinaryReader.varintSize(0x80));
		assertEquals(3, UnicodeBinaryReader.varintSize(0x4000));
		assertEquals(4, UnicodeBinaryReader.varintSize(1 << 21));
		assertEquals(5, UnicodeBinaryReader.varintSize(1 << 28));

		// readVarint / readVarintInline / skipVarint: valid 5-byte max int & error cases
		ByteArrayOutputStream maxBuf = new ByteArrayOutputStream();
		writeVarint(maxBuf, Integer.MAX_VALUE);
		byte[] maxBytes = maxBuf.toByteArray();
		int[] cur = new int[] { 0 };
		assertEquals(Integer.MAX_VALUE, UnicodeBinaryReader.readVarint(maxBytes, cur, maxBytes.length));
		assertEquals(5, cur[0]);
		assertEquals(Integer.MAX_VALUE, UnicodeBinaryReader.readVarintInline(maxBytes, 0, maxBytes.length));
		assertEquals(5, UnicodeBinaryReader.skipVarint(maxBytes, 0, maxBytes.length));

		// Truncated varints
		byte[] trunc = new byte[] { (byte) 0x80 };
		try { UnicodeBinaryReader.readVarint(trunc, new int[] { 0 }, 1); fail(); } catch (IllegalStateException expected) { }
		try { UnicodeBinaryReader.readVarintInline(trunc, 0, 1); fail(); } catch (IllegalStateException expected) { }
		try { UnicodeBinaryReader.skipVarint(trunc, 0, 1); fail(); } catch (IllegalStateException expected) { }

		// 5th-byte overflow (> 31-bit non-negative int)
		byte[] overflow = new byte[] { (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x08 };
		try { UnicodeBinaryReader.readVarint(overflow, new int[] { 0 }, 5); fail(); } catch (IllegalStateException expected) { }
		try { UnicodeBinaryReader.readVarintInline(overflow, 0, 5); fail(); } catch (IllegalStateException expected) { }
		try { UnicodeBinaryReader.skipVarint(overflow, 0, 5); fail(); } catch (IllegalStateException expected) { }

		// readSection: bad magic, bad version, bad sectionCount (0 and 65), bad section bounds, missing section
		byte[][] badHeaders = new byte[][] {
			buildAnudHeader(0x12345678, 1, 1, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 2, 1, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 0, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 65, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 4, 1 } }, null), // off < headerLen
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 20, -1 } }, null), // len < 0
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 20, 20 * 1024 * 1024 } }, null), // len > MAX
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, Integer.MAX_VALUE, 10 } }, null), // off > MAX - len
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 99, 20, 2 } }, new byte[] { 1, 2 }) // missing id=1
		};
		for (byte[] h : badHeaders) {
			try {
				UnicodeBinaryReader.readSection(new ByteArrayInputStream(h), 1);
				fail("Expected IllegalStateException");
			}
			catch (IllegalStateException expected) {
				assertNotNull(expected.getMessage());
			}
		}

		// Truncated header -> EOFException in readExact
		try {
			UnicodeBinaryReader.readSection(new ByteArrayInputStream(new byte[] { 1, 2 }), 1);
			fail("Expected EOFException");
		}
		catch (EOFException expected) { }

		// Stream whose skip() always returns 0 exercises fallback read() loop in skipExact (both success and EOF)
		byte[] validWithPad = buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1,
			new int[][] { { 1, 24, 3 } }, new byte[] { 0, 0, 0, 0, 10, 20, 30 });
		FilterInputStream zeroSkipStream = new FilterInputStream(new ByteArrayInputStream(validWithPad)) {
			@Override
			public long skip(long n) {
				return 0L;
			}
		};
		assertArrayEquals(new byte[] { 10, 20, 30 }, UnicodeBinaryReader.readSection(zeroSkipStream, 1));

		byte[] truncSkip = buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1,
			new int[][] { { 1, 24, 3 } }, new byte[] { 0, 0 });
		FilterInputStream zeroSkipTrunc = new FilterInputStream(new ByteArrayInputStream(truncSkip)) {
			@Override
			public long skip(long n) {
				return 0L;
			}
		};
		try {
			UnicodeBinaryReader.readSection(zeroSkipTrunc, 1);
			fail("Expected EOFException on truncated skip");
		}
		catch (EOFException expected) { }
	}

	@Test
	public void testFrontCodedAsciiTableAllValidationAndLookupBranches() {
		// Invalid bounds (offset < 0, limit < offset, limit > data.length)
		byte[] dummy = new byte[4];
		try { new FrontCodedAsciiTable(dummy, -1, 4); fail(); } catch (IllegalStateException expected) { }
		try { new FrontCodedAsciiTable(dummy, 3, 2); fail(); } catch (IllegalStateException expected) { }
		try { new FrontCodedAsciiTable(dummy, 0, 5); fail(); } catch (IllegalStateException expected) { }

		// Invalid header (blockRatio == 0, keyDataLen > remaining)
		ByteArrayOutputStream badRatio = new ByteArrayOutputStream();
		writeVarint(badRatio, 1); writeVarint(badRatio, 0); writeVarint(badRatio, 2); writeVarint(badRatio, 0);
		try { new FrontCodedAsciiTable(badRatio.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream badLen = new ByteArrayOutputStream();
		writeVarint(badLen, 1); writeVarint(badLen, 2); writeVarint(badLen, 2); writeVarint(badLen, 99);
		try { new FrontCodedAsciiTable(badLen.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		// Empty table: valid AND with trailing bytes
		ByteArrayOutputStream emptyOk = new ByteArrayOutputStream();
		writeVarint(emptyOk, 0); writeVarint(emptyOk, 2); writeVarint(emptyOk, 0); writeVarint(emptyOk, 0);
		FrontCodedAsciiTable emptyTable = new FrontCodedAsciiTable(emptyOk.toByteArray(), 0);
		assertEquals(0, emptyTable.size());
		assertEquals(-1, emptyTable.lookup("a"));

		ByteArrayOutputStream emptyTrailing = new ByteArrayOutputStream();
		writeVarint(emptyTrailing, 0); writeVarint(emptyTrailing, 2); writeVarint(emptyTrailing, 0); writeVarint(emptyTrailing, 0);
		emptyTrailing.write(0);
		try { new FrontCodedAsciiTable(emptyTrailing.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		// Build a 3-entry, blockRatio=2 payload-only table ("bb"->1, "bc"->2, "dd"->3) so block 0 has 2 entries and block 1 has 1 entry!
		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		// block 0 anchor "bb" -> 1
		writeVarint(payload, 2); payload.write("bb".getBytes(StandardCharsets.US_ASCII), 0, 2); writeVarint(payload, 1);
		// block 0 delta lcp=1, suffix="c" -> 2
		writeVarint(payload, 1); writeVarint(payload, 1); payload.write('c'); writeVarint(payload, 2);
		int b1Off = payload.size();
		// block 1 anchor "dd" -> 3
		writeVarint(payload, 2); payload.write("dd".getBytes(StandardCharsets.US_ASCII), 0, 2); writeVarint(payload, 3);
		byte[] payBytes = payload.toByteArray();

		ByteArrayOutputStream tableBytes = new ByteArrayOutputStream();
		writeVarint(tableBytes, 3); writeVarint(tableBytes, 2); writeVarint(tableBytes, 2); writeVarint(tableBytes, payBytes.length);
		tableBytes.write(payBytes, 0, payBytes.length);
		FrontCodedAsciiTable t = new FrontCodedAsciiTable(tableBytes.toByteArray(), 0);
		assertEquals(3, t.size());
		assertEquals(1, t.lookup("bb"));
		assertEquals(2, t.lookup("bc"));
		assertEquals(3, t.lookup("dd"));
		assertEquals(-1, t.lookup("toolong")); // keyLen > maxKeyLen
		assertEquals(-1, t.lookup("aa"));      // hi < 0
		assertEquals(-1, t.lookup("de"));      // scanBlock entriesInBlock <= 1
		assertEquals(-1, t.lookup("ba"));      // before block 0
		assertEquals(-1, t.lookup("b"));       // shorter than anchor
		assertEquals(-1, t.lookup("bz"));      // after last entry in block 0
		List<String> keys = t.keys();
		assertEquals(3, keys.size());

		// Payload-only corruption checks: anchorLen > maxKeyLen, unsorted anchor, invalid delta, non-maximal LCP, trailing payload byte
		ByteArrayOutputStream badAnchorLen = new ByteArrayOutputStream();
		writeVarint(badAnchorLen, 1); writeVarint(badAnchorLen, 2); writeVarint(badAnchorLen, 1); writeVarint(badAnchorLen, 4);
		writeVarint(badAnchorLen, 2); badAnchorLen.write('a'); badAnchorLen.write('b'); writeVarint(badAnchorLen, 0);
		try { new FrontCodedAsciiTable(badAnchorLen.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream unsortedAnchor = new ByteArrayOutputStream();
		ByteArrayOutputStream upay = new ByteArrayOutputStream();
		writeVarint(upay, 1); upay.write('b'); writeVarint(upay, 0);
		writeVarint(upay, 1); upay.write('a'); writeVarint(upay, 1);
		writeVarint(unsortedAnchor, 2); writeVarint(unsortedAnchor, 1); writeVarint(unsortedAnchor, 1); writeVarint(unsortedAnchor, upay.size());
		unsortedAnchor.write(upay.toByteArray(), 0, upay.size());
		try { new FrontCodedAsciiTable(unsortedAnchor.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream badDelta = new ByteArrayOutputStream();
		ByteArrayOutputStream dpay = new ByteArrayOutputStream();
		writeVarint(dpay, 1); dpay.write('a'); writeVarint(dpay, 0);
		writeVarint(dpay, 5); writeVarint(dpay, 1); dpay.write('b'); writeVarint(dpay, 1); // lcp > prevLen
		writeVarint(badDelta, 2); writeVarint(badDelta, 2); writeVarint(badDelta, 2); writeVarint(badDelta, dpay.size());
		badDelta.write(dpay.toByteArray(), 0, dpay.size());
		try { new FrontCodedAsciiTable(badDelta.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream badLcp = new ByteArrayOutputStream();
		ByteArrayOutputStream lpay = new ByteArrayOutputStream();
		writeVarint(lpay, 2); lpay.write('a'); lpay.write('b'); writeVarint(lpay, 0);
		writeVarint(lpay, 1); writeVarint(lpay, 1); lpay.write('b'); writeVarint(lpay, 1); // non-maximal LCP (same char 'b')
		writeVarint(badLcp, 2); writeVarint(badLcp, 2); writeVarint(badLcp, 2); writeVarint(badLcp, lpay.size());
		badLcp.write(lpay.toByteArray(), 0, lpay.size());
		try { new FrontCodedAsciiTable(badLcp.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream trailingPayload = new ByteArrayOutputStream();
		writeVarint(trailingPayload, 1); writeVarint(trailingPayload, 2); writeVarint(trailingPayload, 2); writeVarint(trailingPayload, 4);
		writeVarint(trailingPayload, 1); trailingPayload.write('a'); writeVarint(trailingPayload, 0); trailingPayload.write(0);
		try { new FrontCodedAsciiTable(trailingPayload.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }

		// Pre-indexed block offset error checks (first delta != 0, non-increasing delta == 0, out-of-bounds offset, bad anchorLen)
		int[][] badPreindexed = new int[][] {
			{ 1, b1Off },   // first delta != 0
			{ 0, 0 },       // second delta <= 0
			{ 0, 999 }      // absOff >= payloadEnd
		};
		for (int[] deltas : badPreindexed) {
			ByteArrayOutputStream pre = new ByteArrayOutputStream();
			writeVarint(pre, 3); writeVarint(pre, 2); writeVarint(pre, 2); writeVarint(pre, payBytes.length);
			pre.write(payBytes, 0, payBytes.length);
			for (int d : deltas) writeVarint(pre, d);
			try { new FrontCodedAsciiTable(pre.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }
		}
		// Pre-indexed bad anchorLen (> maxKeyLen)
		ByteArrayOutputStream preBadAnch = new ByteArrayOutputStream();
		writeVarint(preBadAnch, 1); writeVarint(preBadAnch, 2); writeVarint(preBadAnch, 1); writeVarint(preBadAnch, 4);
		writeVarint(preBadAnch, 2); preBadAnch.write('a'); preBadAnch.write('b'); writeVarint(preBadAnch, 0);
		writeVarint(preBadAnch, 0);
		try { new FrontCodedAsciiTable(preBadAnch.toByteArray(), 0); fail(); } catch (IllegalStateException expected) { }
	}

	@Test
	public void testUnicodeDataBinaryIndexErrorsMissingCacheAndGeneratorMain() throws Exception {
		// BinaryIndex validation: blobLen > remaining, trailing bytes after keyTable
		ByteArrayOutputStream badBlob = new ByteArrayOutputStream();
		writeVarint(badBlob, 1);
		writeVarint(badBlob, 100);
		try { new UnicodeData.BinaryIndex(badBlob.toByteArray()); fail(); } catch (IllegalStateException expected) { }

		ByteArrayOutputStream trailingIndex = new ByteArrayOutputStream();
		writeVarint(trailingIndex, 0); // 0 sets
		// 1-entry pre-indexed keyTable + 1 extra trailing byte
		writeVarint(trailingIndex, 1); writeVarint(trailingIndex, 2); writeVarint(trailingIndex, 1); writeVarint(trailingIndex, 3);
		writeVarint(trailingIndex, 1); trailingIndex.write('a'); writeVarint(trailingIndex, 0);
		writeVarint(trailingIndex, 0); // block 0 offset
		trailingIndex.write(0x7F);     // extra trailing byte!
		try { new UnicodeData.BinaryIndex(trailingIndex.toByteArray()); fail(); } catch (IllegalStateException expected) { }

		// UnicodeData.getPropertyCodePoints edge cases: null, empty, non-ASCII, missing lowercase then mixed-case (hits missing.containsKey(normalized))
		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints("\u00e9"));
		assertNull(UnicodeData.getPropertyCodePoints("nonexistent_prop_cov1"));
		assertNull(UnicodeData.getPropertyCodePoints("NONEXISTENT-PROP-COV1")); // hits normalized in missingCache!
		assertNull(UnicodeData.getPropertyCodePoints("NONEXISTENT-PROP-COV1")); // hits raw in missingCache!
		IntervalSet lu = UnicodeData.getPropertyCodePoints("Uppercase-Letter");
		assertNotNull(lu);
		assertTrue(lu.contains('A'));

		// UnicodeDataBinaryGenerator.main: bad args & valid generation into temporary subfolder
		try {
			UnicodeDataBinaryGenerator.main(new String[0]);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Usage"));
		}

		File outFile = new File(new File(tmp.getRoot(), "nested"), "unicodedata.bin");
		UnicodeDataBinaryGenerator.main(new String[] { outFile.getAbsolutePath() });
		assertTrue(outFile.exists());
		byte[] generated = Files.readAllBytes(outFile.toPath());
		assertArrayEquals(UnicodeDataBinaryGenerator.buildBinaryPayload(), generated);
	}
}
