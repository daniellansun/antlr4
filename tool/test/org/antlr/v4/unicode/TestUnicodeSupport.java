/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import org.antlr.v4.codegen.UnicodeEscapes;
import org.antlr.v4.gui.Trees;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.test.tool.InterpreterTreeTextProvider;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarParserInterpreter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FilterInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Consolidated tests for ANTLR 4 Unicode support: {@link UnicodeBinaryReader},
 * {@link FrontCodedAsciiTable} (LCP block scan & strict validation),
 * {@link UnicodeData}, {@link UnicodeDataBinaryGenerator},
 * {@link UnicodeDataTemplateController}, {@link UnicodeEscapes}, and
 * Unicode BMP/SMP/surrogate/binary grammar parsing.
 */
public class TestUnicodeSupport {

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

	private static byte[] buildTable(int blockRatio, String[] keys, int[] vals, int[] customLcps) {
		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		int maxLen = 0;
		for (String k : keys) {
			if (k.length() > maxLen) {
				maxLen = k.length();
			}
		}
		for (int i = 0; i < keys.length; i++) {
			byte[] kb = keys[i].getBytes(StandardCharsets.US_ASCII);
			if (i % blockRatio == 0) {
				writeVarint(payload, kb.length);
				payload.write(kb, 0, kb.length);
				writeVarint(payload, vals[i]);
			}
			else {
				int lcp = 0;
				if (customLcps != null) {
					lcp = customLcps[i];
				}
				else {
					byte[] prev = keys[i - 1].getBytes(StandardCharsets.US_ASCII);
					int lim = Math.min(prev.length, kb.length);
					while (lcp < lim && prev[lcp] == kb[lcp]) {
						lcp++;
					}
				}
				int suffixLen = kb.length - lcp;
				writeVarint(payload, lcp);
				writeVarint(payload, suffixLen);
				payload.write(kb, lcp, suffixLen);
				writeVarint(payload, vals[i]);
			}
		}
		byte[] body = payload.toByteArray();
		ByteArrayOutputStream full = new ByteArrayOutputStream();
		writeVarint(full, keys.length);
		writeVarint(full, blockRatio);
		writeVarint(full, maxLen);
		writeVarint(full, body.length);
		full.write(body, 0, body.length);
		return full.toByteArray();
	}

	private static void assertBadTable(byte[] data, String msgPart) {
		try {
			new FrontCodedAsciiTable(data, 0);
			fail("Expected IllegalStateException" + (msgPart != null ? " containing " + msgPart : ""));
		}
		catch (IllegalStateException expected) {
			if (msgPart != null) {
				assertTrue("Got: " + expected.getMessage(), expected.getMessage().contains(msgPart));
			}
		}
	}

	@Test
	public void testUnicodeBinaryReaderValidationVarintsAndZeroSkip() throws Exception {
		int[][] varintTiers = { { 0, 1 }, { 0x7F, 1 }, { 0x80, 2 }, { 0x4000, 3 }, { 1 << 21, 4 }, { 1 << 28, 5 } };
		for (int[] t : varintTiers) {
			assertEquals(t[1], UnicodeBinaryReader.varintSize(t[0]));
		}

		ByteArrayOutputStream maxBuf = new ByteArrayOutputStream();
		writeVarint(maxBuf, Integer.MAX_VALUE);
		byte[] maxBytes = maxBuf.toByteArray();
		int[] cur = { 0 };
		assertEquals(Integer.MAX_VALUE, UnicodeBinaryReader.readVarint(maxBytes, cur, maxBytes.length));
		assertEquals(5, cur[0]);
		assertEquals(Integer.MAX_VALUE, UnicodeBinaryReader.readVarintInline(maxBytes, 0, maxBytes.length));
		assertEquals(5, UnicodeBinaryReader.skipVarint(maxBytes, 0, maxBytes.length));

		byte[][] badVarints = {
			{ (byte) 0x80 },
			{ (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x08 }
		};
		for (byte[] bv : badVarints) {
			try {
				UnicodeBinaryReader.readVarint(bv, new int[] { 0 }, bv.length);
				fail();
			}
			catch (IllegalStateException expected) { }
			try {
				UnicodeBinaryReader.readVarintInline(bv, 0, bv.length);
				fail();
			}
			catch (IllegalStateException expected) { }
			try {
				UnicodeBinaryReader.skipVarint(bv, 0, bv.length);
				fail();
			}
			catch (IllegalStateException expected) { }
		}

		byte[][] badHeaders = {
			buildAnudHeader(0x12345678, 1, 1, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 2, 1, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 0, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 65, new int[0][], null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 4, 1 } }, null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 20, -1 } }, null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, 20, 20 * 1024 * 1024 } }, null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 1, Integer.MAX_VALUE, 10 } }, null),
			buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1, new int[][] { { 99, 20, 2 } }, new byte[] { 1, 2 })
		};
		for (byte[] h : badHeaders) {
			try {
				UnicodeBinaryReader.readSection(new ByteArrayInputStream(h), 1);
				fail();
			}
			catch (IllegalStateException expected) { assertNotNull(expected.getMessage()); }
		}
		try {
			UnicodeBinaryReader.readSection(new ByteArrayInputStream(new byte[] { 1, 2 }), 1);
			fail();
		}
		catch (EOFException expected) { }

		byte[] validWithPad = buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1,
			new int[][] { { 1, 24, 3 } }, new byte[] { 0, 0, 0, 0, 10, 20, 30 });
		FilterInputStream zeroSkip = new FilterInputStream(new ByteArrayInputStream(validWithPad)) {
			@Override public long skip(long n) { return 0L; }
		};
		assertArrayEquals(new byte[] { 10, 20, 30 }, UnicodeBinaryReader.readSection(zeroSkip, 1));

		byte[] truncSkip = buildAnudHeader(UnicodeBinaryReader.MAGIC, 1, 1,
			new int[][] { { 1, 24, 3 } }, new byte[] { 0, 0 });
		FilterInputStream zeroSkipTrunc = new FilterInputStream(new ByteArrayInputStream(truncSkip)) {
			@Override public long skip(long n) { return 0L; }
		};
		try {
			UnicodeBinaryReader.readSection(zeroSkipTrunc, 1);
			fail();
		}
		catch (EOFException expected) { }
	}

	@Test
	public void testFrontCodedAsciiTableLcpScanAndValidation() throws Exception {
		// Bounds & header checks
		byte[] dummy = new byte[4];
		try {
			new FrontCodedAsciiTable(dummy, -1, 4);
			fail();
		}
		catch (IllegalStateException expected) { }
		try {
			new FrontCodedAsciiTable(dummy, 3, 2);
			fail();
		}
		catch (IllegalStateException expected) { }
		try {
			new FrontCodedAsciiTable(dummy, 0, 5);
			fail();
		}
		catch (IllegalStateException expected) { }

		ByteArrayOutputStream badRatio = new ByteArrayOutputStream();
		writeVarint(badRatio, 1);
		writeVarint(badRatio, 0);
		writeVarint(badRatio, 2);
		writeVarint(badRatio, 0);
		assertBadTable(badRatio.toByteArray(), null);
		ByteArrayOutputStream badLen = new ByteArrayOutputStream();
		writeVarint(badLen, 1);
		writeVarint(badLen, 2);
		writeVarint(badLen, 2);
		writeVarint(badLen, 99);
		assertBadTable(badLen.toByteArray(), null);

		// Empty table (valid & trailing byte)
		FrontCodedAsciiTable empty = new FrontCodedAsciiTable(buildTable(4, new String[0], new int[0], null), 0);
		assertEquals(0, empty.size());
		assertEquals(-1, empty.lookup("anything"));
		ByteArrayOutputStream emptyTrailing = new ByteArrayOutputStream();
		writeVarint(emptyTrailing, 0);
		writeVarint(emptyTrailing, 2);
		writeVarint(emptyTrailing, 0);
		writeVarint(emptyTrailing, 0);
		emptyTrailing.write(0);
		assertBadTable(emptyTrailing.toByteArray(), null);

		// 3-way LCP hits and all miss cases
		String[] keys = { "alpha", "alpha_a", "alpha_ab", "alpha_b", "alpha_c", "beta", "beta_1", "gamma" };
		int[] vals = { 10, 20, 30, 40, 50, 60, 70, 80 };
		FrontCodedAsciiTable lcpTbl = new FrontCodedAsciiTable(buildTable(5, keys, vals, null), 0);
		assertEquals(keys.length, lcpTbl.size());
		assertEquals(keys.length, lcpTbl.keys().size());
		for (int i = 0; i < keys.length; i++) {
			assertEquals(vals[i], lcpTbl.lookup(keys[i]));
		}
		for (String miss : new String[] {
			"alpha_z", "alpha_a_missing", "alpha_", "alpha_aa", "alpha_a0", "a", "zzz", "alpha_\u0100", "toolongkeyvalue"
		}) {
			assertEquals(miss, -1, lcpTbl.lookup(miss));
		}

		// Block-ratio 1 strict-extension anchor compareBytes & 2-entry + 1-entry blocks
		FrontCodedAsciiTable extTbl = new FrontCodedAsciiTable(buildTable(1, new String[] { "ab", "abc" }, new int[] { 10, 20 }, null), 0);
		assertEquals(10, extTbl.lookup("ab"));
		assertEquals(20, extTbl.lookup("abc"));
		FrontCodedAsciiTable smallTbl = new FrontCodedAsciiTable(buildTable(2, new String[] { "bb", "bc", "dd" }, new int[] { 1, 2, 3 }, null), 0);
		assertEquals(-1, smallTbl.lookup("de"));
		assertEquals(-1, smallTbl.lookup("ba"));
		assertEquals(-1, smallTbl.lookup("b"));
		assertEquals(-1, smallTbl.lookup("bz"));

		// Corruption checks: unsorted/duplicate anchor, zero suffix, non-maximal LCP, unsorted delta, over-max/truncated anchor/suffix, trailing payload
		assertBadTable(buildTable(2, new String[] { "beta", "beta_1", "alpha" }, new int[] { 1, 2, 3 }, null), null);
		assertBadTable(buildTable(1, new String[] { "ab", "ab" }, new int[] { 10, 20 }, null), "duplicate");
		assertBadTable(buildTable(4, new String[] { "alpha", "alpha" }, new int[] { 1, 2 }, null), "delta");
		assertBadTable(buildTable(4, new String[] { "alpha_a", "alpha_b" }, new int[] { 1, 2 }, new int[] { 0, 5 }), null);
		assertBadTable(buildTable(4, new String[] { "alpha_b", "alpha_a" }, new int[] { 1, 2 }, new int[] { 0, 6 }), null);

		// Raw binary payload & pre-indexed directory edge corruptions
		ByteArrayOutputStream badAnchLen = new ByteArrayOutputStream();
		writeVarint(badAnchLen, 1);
		writeVarint(badAnchLen, 2);
		writeVarint(badAnchLen, 1);
		writeVarint(badAnchLen, 4);
		writeVarint(badAnchLen, 2);
		badAnchLen.write('a');
		badAnchLen.write('b');
		writeVarint(badAnchLen, 0);
		assertBadTable(badAnchLen.toByteArray(), null);
		writeVarint(badAnchLen, 0); // pre-indexed bad anchorLen > maxKeyLen
		assertBadTable(badAnchLen.toByteArray(), null);

		ByteArrayOutputStream truncAnch = new ByteArrayOutputStream();
		writeVarint(truncAnch, 1);
		writeVarint(truncAnch, 2);
		writeVarint(truncAnch, 10);
		writeVarint(truncAnch, 2);
		writeVarint(truncAnch, 5);
		truncAnch.write('a');
		assertBadTable(truncAnch.toByteArray(), "anchor length");
		writeVarint(truncAnch, 0); // pre-indexed truncated anchor
		assertBadTable(truncAnch.toByteArray(), "anchor length");

		// lcp > prevLen, suffixLen > maxKeyLen - lcp, truncated suffix, trailing payload byte
		ByteArrayOutputStream d1 = new ByteArrayOutputStream();
		writeVarint(d1, 1);
		d1.write('a');
		writeVarint(d1, 0);
		writeVarint(d1, 5);
		writeVarint(d1, 1);
		d1.write('b');
		writeVarint(d1, 1);
		ByteArrayOutputStream t1 = new ByteArrayOutputStream();
		writeVarint(t1, 2);
		writeVarint(t1, 2);
		writeVarint(t1, 2);
		writeVarint(t1, d1.size());
		t1.write(d1.toByteArray(), 0, d1.size());
		assertBadTable(t1.toByteArray(), null);

		ByteArrayOutputStream d2 = new ByteArrayOutputStream();
		writeVarint(d2, 1);
		d2.write('a');
		writeVarint(d2, 0);
		writeVarint(d2, 1);
		writeVarint(d2, 2);
		d2.write('b');
		d2.write('c');
		writeVarint(d2, 1);
		ByteArrayOutputStream t2 = new ByteArrayOutputStream();
		writeVarint(t2, 2);
		writeVarint(t2, 2);
		writeVarint(t2, 2);
		writeVarint(t2, d2.size());
		t2.write(d2.toByteArray(), 0, d2.size());
		assertBadTable(t2.toByteArray(), "delta");

		ByteArrayOutputStream d3 = new ByteArrayOutputStream();
		writeVarint(d3, 1);
		d3.write('a');
		writeVarint(d3, 0);
		writeVarint(d3, 1);
		writeVarint(d3, 5);
		d3.write('b');
		ByteArrayOutputStream t3 = new ByteArrayOutputStream();
		writeVarint(t3, 2);
		writeVarint(t3, 2);
		writeVarint(t3, 10);
		writeVarint(t3, d3.size());
		t3.write(d3.toByteArray(), 0, d3.size());
		assertBadTable(t3.toByteArray(), "delta");

		ByteArrayOutputStream trailPay = new ByteArrayOutputStream();
		writeVarint(trailPay, 1);
		writeVarint(trailPay, 2);
		writeVarint(trailPay, 2);
		writeVarint(trailPay, 4);
		writeVarint(trailPay, 1);
		trailPay.write('a');
		writeVarint(trailPay, 0);
		trailPay.write(0);
		assertBadTable(trailPay.toByteArray(), null);

		// Pre-indexed block offsets validation
		ByteArrayOutputStream pay = new ByteArrayOutputStream();
		writeVarint(pay, 2);
		pay.write("bb".getBytes(StandardCharsets.US_ASCII), 0, 2);
		writeVarint(pay, 1);
		writeVarint(pay, 1);
		writeVarint(pay, 1);
		pay.write('c');
		writeVarint(pay, 2);
		int b1Off = pay.size();
		writeVarint(pay, 2);
		pay.write("dd".getBytes(StandardCharsets.US_ASCII), 0, 2);
		writeVarint(pay, 3);
		byte[] payBytes = pay.toByteArray();
		for (int[] deltas : new int[][] { { 1, b1Off }, { 0, 0 }, { 0, 999 } }) {
			ByteArrayOutputStream pre = new ByteArrayOutputStream();
			writeVarint(pre, 3);
			writeVarint(pre, 2);
			writeVarint(pre, 2);
			writeVarint(pre, payBytes.length);
			pre.write(payBytes, 0, payBytes.length);
			for (int d : deltas) writeVarint(pre, d);
			assertBadTable(pre.toByteArray(), null);
		}

		// Round-trip pre-indexed table from UnicodeDataBinaryGenerator
		byte[] bin = UnicodeDataBinaryGenerator.buildBinaryPayload();
		byte[] propsSection = UnicodeBinaryReader.readSection(new ByteArrayInputStream(bin), UnicodeBinaryReader.SECTION_PROPERTIES);
		int[] cursor = { 0 };
		int setCount = UnicodeBinaryReader.readVarint(propsSection, cursor, propsSection.length);
		for (int i = 0; i < setCount; i++) {
			int blobLen = UnicodeBinaryReader.readVarint(propsSection, cursor, propsSection.length);
			cursor[0] += blobLen;
		}
		FrontCodedAsciiTable realTbl = new FrontCodedAsciiTable(propsSection, cursor[0], propsSection.length);
		assertEquals(propsSection.length, realTbl.getEndOffset());
		assertTrue(realTbl.lookup("l") >= 0 && realTbl.lookup("lu") >= 0 && realTbl.lookup("inbasic_latin") >= 0);
		assertEquals(-1, realTbl.lookup("definitely_missing_prop"));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testUnicodeDataPropertiesTemplatesGeneratorAndEscapes() throws Exception {
		// General categories, BMP, SMP, aliases, binary/script/block/enumerated/emoji properties, case/dash insensitivity
		Object[][] propChecks = {
			{ "Lu", (int) 'X', true }, { "Lu", (int) 'x', false }, { "Ll", (int) 'x', true }, { "Ll", (int) 'X', false },
			{ "L", (int) 'X', true }, { "L", (int) 'x', true }, { "N", (int) '0', true }, { "Z", (int) ' ', true },
			{ "Lu", 0x1E3A, true }, { "Lu", 0x1E3B, false }, { "Ll", 0x1E3B, true }, { "N", 0x1BB0, true }, { "Z", 0x2028, true },
			{ "Lu", 0x1D5D4, true }, { "Ll", 0x1D770, true }, { "N", 0x11C50, true },
			{ "Lowercase_Letter", (int) 'x', true }, { "Letter", (int) '0', false }, { "Enclosing_Mark", 0x20E2, true },
			{ "Emoji", 0x1F4A9, true }, { "alnum", (int) '9', true }, { "Dash", (int) '-', true }, { "Hex", (int) 'D', true }, { "Hex", (int) 'Q', false },
			{ "Ideo", 0x611B, true }, { "Soft_Dotted", 0x0456, true }, { "Noncharacter_Code_Point", 0xFFFF, true },
			{ "Zyyy", (int) '0', true }, { "Latn", (int) 'X', true }, { "Hani", 0x4E04, true }, { "Cyrl", 0x0404, true },
			{ "Script=Zyyy", (int) '0', true }, { "Script=Latn", (int) 'X', true }, { "Script=Hani", 0x4E04, true }, { "Script=Cyrl", 0x0404, true },
			{ "Common", (int) '0', true }, { "Latin", (int) 'X', true }, { "Han", 0x4E04, true }, { "Cyrillic", 0x0404, true },
			{ "InASCII", (int) '0', true }, { "InCJK", 0x4E04, true }, { "InCyrillic", 0x0404, true }, { "InMisc_Pictographs", 0x1F4A9, true },
			{ "Block=ASCII", (int) '0', true }, { "Block=CJK", 0x4E04, true }, { "Block=Cyrillic", 0x0404, true }, { "Block=Misc_Pictographs", 0x1F4A9, true },
			{ "InBasic_Latin", (int) '0', true }, { "InMiscellaneous_Mathematical_Symbols_B", 0x29BE, true },
			{ "Grapheme_Cluster_Break=Extend", 0x0301, true }, { "Grapheme_Cluster_Break=Extend", 0x0041, false },
			{ "Grapheme_Cluster_Break=SpacingMark", 0x0E33, true }, { "Grapheme_Cluster_Break=SpacingMark", 0x1038, false },
			{ "East_Asian_Width=Ambiguous", 0x00A1, true }, { "East_Asian_Width=Ambiguous", 0x00A2, false },
			{ "Extended_Pictographic", 0x1F588, true }, { "Extended_Pictographic", (int) '0', false },
			{ "EmojiPresentation=EmojiDefault", 0x1F4A9, true }, { "EmojiPresentation=EmojiDefault", (int) '0', false },
			{ "EmojiPresentation=TextDefault", (int) '0', true }, { "EmojiPresentation=TextDefault", 0x1F4A9, false },
			{ "l", (int) 'x', true }, { "common", (int) '0', true }, { "Alnum", (int) '0', true },
			{ "InLatin-1", 0x00F0, true }, { "Uppercase-Letter", (int) 'A', true }
		};
		for (Object[] pc : propChecks) {
			assertEquals(pc[0] + " @ " + pc[1], pc[2], UnicodeData.getPropertyCodePoints((String) pc[0]).contains((Integer) pc[1]));
		}
		assertSame(UnicodeData.getPropertyCodePoints("L"), UnicodeData.getPropertyCodePoints("l"));
		// Readonly IntervalSet guard & missing-property sentinel cache
		try {
			UnicodeData.getPropertyCodePoints("L").add(0x12345);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertEquals("can't alter readonly IntervalSet", expected.getMessage());
		}
		for (String missing : new String[] { null, "", "\u00e9", "nonexistent_prop_cov1", "NONEXISTENT-PROP-COV1", "NONEXISTENT-PROP-COV1" }) {
			assertNull(UnicodeData.getPropertyCodePoints(missing));
		}

		// BinaryIndex validation
		ByteArrayOutputStream badBlob = new ByteArrayOutputStream();
		writeVarint(badBlob, 1);
		writeVarint(badBlob, 100);
		try {
			new UnicodeData.BinaryIndex(badBlob.toByteArray());
			fail();
		}
		catch (IllegalStateException expected) { }
		ByteArrayOutputStream trailIdx = new ByteArrayOutputStream();
		writeVarint(trailIdx, 0);
		writeVarint(trailIdx, 1);
		writeVarint(trailIdx, 2);
		writeVarint(trailIdx, 1);
		writeVarint(trailIdx, 3);
		writeVarint(trailIdx, 1);
		trailIdx.write('a');
		writeVarint(trailIdx, 0);
		writeVarint(trailIdx, 0);
		trailIdx.write(0x7F);
		try {
			new UnicodeData.BinaryIndex(trailIdx.toByteArray());
			fail();
		}
		catch (IllegalStateException expected) { }

		// UnicodeDataBinaryGenerator.main
		try {
			UnicodeDataBinaryGenerator.main(new String[0]);
			fail();
		}
		catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("Usage")); }
		File outFile = new File(new File(tmp.getRoot(), "nested"), "unicodedata.bin");
		UnicodeDataBinaryGenerator.main(new String[] { outFile.getAbsolutePath() });
		assertArrayEquals(UnicodeDataBinaryGenerator.buildBinaryPayload(), Files.readAllBytes(outFile.toPath()));

		// UnicodeDataTemplateController chunks & boundary
		Map<String, Object> props = UnicodeDataTemplateController.getProperties();
		Map<String, String> aliases = (Map<String, String>) props.get("propertyAliases");
		List<Map<String, String>> chunks = (List<Map<String, String>>) props.get("propertyAliasChunks");
		assertTrue(props.containsKey("propertyCodePointRanges") && !chunks.isEmpty());
		Map<String, String> rebuilt = new LinkedHashMap<String, String>();
		for (int i = 0; i < chunks.size(); i++) {
			Map<String, String> chunk = chunks.get(i);
			assertTrue(i < chunks.size() - 1
				? chunk.size() == UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK
				: chunk.size() <= UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK);
			rebuilt.putAll(chunk);
		}
		assertEquals(new ArrayList<Map.Entry<String, String>>(aliases.entrySet()),
			new ArrayList<Map.Entry<String, String>>(rebuilt.entrySet()));

		Method chunkMethod = UnicodeDataTemplateController.class.getDeclaredMethod("chunkPropertyAliases", Map.class);
		chunkMethod.setAccessible(true);
		assertTrue(((List<?>) chunkMethod.invoke(null, new LinkedHashMap<String, String>())).isEmpty());
		Map<String, String> exact = new LinkedHashMap<String, String>();
		for (int i = 0; i < UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK; i++) {
			exact.put("k" + i, "v" + i);
		}
		List<Map<String, String>> exactChunks = (List<Map<String, String>>) chunkMethod.invoke(null, exact);
		assertEquals(1, exactChunks.size());
		assertEquals(UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK, exactChunks.get(0).size());

		// UnicodeEscapes
		Object[][] escCases = { { 0x0061, "\\u0061" }, { 0xABCD, "\\uABCD" }, { 0x1F4A9, "\\uD83D\\uDCA9" } };
		for (Object[] ec : escCases) {
			StringBuilder sb = new StringBuilder();
			UnicodeEscapes.appendJavaStyleEscapedCodePoint((Integer) ec[0], sb);
			assertEquals(ec[1], sb.toString());
		}
	}

	@Test
	public void testUnicodeGrammarsBmpSmpSurrogateAndBinary() throws Exception {
		String smpHello = new StringBuilder("hello ").appendCodePoint(0x1F30E).toString();
		String[][] cases = {
			{ "grammar U; r : 'hello' W; W : ('world' | '\\u4E16\\u754C' | '\\u1000\\u1019\\u1039\\u1018\\u102C'); WS : [ \\t\\r\\n]+ -> skip;", "hello \u4E16\u754C" },
			{ "grammar U; r : 'hello' W; W : ('\\u{1F30D}' | '\\u{1F30E}' | '\\u{1F30F}'); WS : [ \\t\\r\\n]+ -> skip;", smpHello },
			{ "grammar U; r : 'hello' W; W : ('\\u{1F30D}'..'\\u{1F30F}'); WS : [ \\t\\r\\n]+ -> skip;", smpHello },
			{ "grammar U; r : 'hello' W; W : ('\\uD83C' | '\\uD83D' | '\\uD83E'); WS : [ \\t\\r\\n]+ -> skip;", "hello \uD83C" }
		};
		for (String[] c : cases) {
			Grammar g = new Grammar(c[0]);
			LexerInterpreter lex = g.createLexerInterpreter(CharStreams.fromString(c[1]));
			GrammarParserInterpreter parser = g.createGrammarParserInterpreter(new CommonTokenStream(lex));
			ParseTree tree = parser.parse(g.rules.get("r").index);
			assertEquals("(r:1 " + c[1] + ")", Trees.toStringTree(tree, new InterpreterTreeTextProvider(g.getRuleNames())));
		}

		// Binary ISO-8859-1 grammar
		byte[] raw = {
			0x02, 0x00, 0x01, 0x07,
			(byte) 0xD0, (byte) 0xD2, (byte) 0xD2, (byte) 0xD3, (byte) 0xD3, (byte) 0xD3,
			(byte) 0xD0, (byte) 0xD3, (byte) 0xD3, (byte) 0xD1, (byte) 0xFF
		};
		CharStream cs;
		try (InputStreamReader isr = new InputStreamReader(new ByteArrayInputStream(raw), StandardCharsets.ISO_8859_1)) {
			cs = CharStreams.fromReader(isr);
		}
		Grammar bg = new Grammar(
			"grammar Binary;\nr : HEADER PACKET+ FOOTER;\nHEADER : '\\u0002\\u0000\\u0001\\u0007';\n" +
			"PACKET : '\\u00D0' ('\\u00D1' | '\\u00D2' | '\\u00D3') +;\nFOOTER : '\\u00FF';\n");
		ParseTree bTree = bg.createGrammarParserInterpreter(new CommonTokenStream(bg.createLexerInterpreter(cs)))
			.parse(bg.rules.get("r").index);
		assertEquals("(r:1 \u0002\u0000\u0001\u0007 \u00D0\u00D2\u00D2\u00D3\u00D3\u00D3 \u00D0\u00D3\u00D3\u00D1 \u00FF)",
			Trees.toStringTree(bTree, new InterpreterTreeTextProvider(bg.getRuleNames())));
	}

	@Test
	public void testUnicodeDataNonAsciiAndBinaryReaderResourceFailures() throws Exception {
		// UnicodeData.normalizeAscii non-ASCII short-circuit (L135)
		assertNull(UnicodeData.getPropertyCodePoints("\u00E9"));
		assertNull(UnicodeData.getPropertyCodePoints("Latin\u00E9"));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints(null));

		// Child-first ClassLoader isolating UnicodeBinaryReader.loadSection(int)
		// to cover missing resource (L70-71) and IOException during stream read (L75-76)
		for (final boolean returnNull : new boolean[] { true, false }) {
			ClassLoader cl = new ClassLoader(UnicodeBinaryReader.class.getClassLoader()) {
				@Override
				protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
					if ("org.antlr.v4.unicode.UnicodeBinaryReader".equals(name)) {
						try (java.io.InputStream in = getParent().getResourceAsStream(
								"org/antlr/v4/unicode/UnicodeBinaryReader.class")) {
							java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
							byte[] buf = new byte[4096];
							int r;
							while ((r = in.read(buf)) >= 0) baos.write(buf, 0, r);
							byte[] bytes = baos.toByteArray();
							Class<?> c = defineClass(name, bytes, 0, bytes.length,
								UnicodeBinaryReader.class.getProtectionDomain());
							if (resolve) resolveClass(c);
							return c;
						}
						catch (java.io.IOException e) {
							throw new ClassNotFoundException(name, e);
						}
					}
					return super.loadClass(name, resolve);
				}

				@Override
				public java.io.InputStream getResourceAsStream(String name) {
					if ("org/antlr/v4/unicode/unicodedata.bin".equals(name)) {
						if (returnNull) {
							return null;
						}
						return new java.io.InputStream() {
							@Override
							public int read() throws java.io.IOException {
								throw new java.io.IOException("simulated bin read failure");
							}
						};
					}
					return super.getResourceAsStream(name);
				}
			};
			Class<?> readerCls = cl.loadClass("org.antlr.v4.unicode.UnicodeBinaryReader");
			Method loadSec = readerCls.getMethod("loadSection", int.class);
			try {
				loadSec.invoke(null, UnicodeBinaryReader.SECTION_PROPERTIES);
				fail("expected IllegalStateException for " + (returnNull ? "missing resource" : "IO error"));
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof IllegalStateException);
				assertTrue(expected.getCause().getMessage().contains(
					returnNull ? "Missing classpath resource" : "Failed to read"));
			}
		}
	}
}
