/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive validation, malformed-blob hardening, and Format v2 decode
 * coverage suite for {@link StaticLexerDfaDecoder} and
 * {@link StaticLexerDfaV2Decoder}.
 */
public class TestCovDfaStaticLexerDecoders {

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int cur = v;
		while ((cur & ~0x7F) != 0) {
			out.write((cur & 0x7F) | 0x80);
			cur >>>= 7;
		}
		out.write(cur);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeULong(ByteArrayOutputStream out, long v) {
		long cur = v;
		while ((cur & ~0x7FL) != 0L) {
			out.write((int) ((cur & 0x7FL) | 0x80L));
			cur >>>= 7;
		}
		out.write((int) cur);
	}

	private static void writeRleBytesRun(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		out.write(val & 0xFF);
	}

	private static void writeRleShortsRun(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		writeSInt(out, val);
	}

	private static StaticLexerDfaSupport.BlobSource singleSeg(byte[] raw) {
		final String b64 = Base64.getEncoder().encodeToString(raw);
		return new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
		};
	}

	private static ATN createLexerAtn(int numModes, int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		atn.modeToDFA = new DFA[numModes];
		for (int m = 0; m < numModes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		return atn;
	}

	private static long buildValidEf2Desc(long lo, long hi, boolean lfLoop, boolean crLoop, boolean nonAscii) {
		long fullLo = lo | (lfLoop ? (1L << '\n') : 0L) | (crLoop ? (1L << '\r') : 0L);
		long base = FlatLexerExclusionScanner.extractExclusionStops(fullLo, hi);
		assertTrue("Expected valid EF2 base descriptor", base != 0L);
		return base
			| (nonAscii ? FlatLexerExclusionScanner.DESC_NON_ASCII : 0L)
			| ((!lfLoop && !crLoop) ? FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF : 0L);
	}

	@Test
	public void testStaticLexerDfaDecoderHelpersAndBase64AndVarintLimits() {
		// isValidStateMeta: all valid & invalid combinations
		int maxType = 10;
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(6 << FlatLexerTable.META_KIND_SHIFT, true, maxType)); // kind > 5
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(0, 0), true, maxType)); // type < 1
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(11, 0), true, maxType)); // type > maxType
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			(FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 0, true, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaChannel(11, 1, 0), true, maxType));
		// nonTerminal line-loop without HAS_SELF_LOOP
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(FlatLexerTable.FLAG_LF_SELF_LOOP, true, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(FlatLexerTable.FLAG_CR_SELF_LOOP, true, maxType));
		// nonTerminal FLAG_SEALED_EXIT invariants
		int goodSealed = DfaTestHelpers.metaPlain(1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		assertTrue(StaticLexerDfaDecoder.isValidStateMeta(goodSealed, true, maxType));
		assertTrue(StaticLexerDfaDecoder.isValidStateMeta(
			DfaTestHelpers.metaSlow(FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR),
			true, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR, true, maxType)); // KIND_NONE
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR), true, maxType)); // no HAS_SELF_LOOP
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT), true, maxType)); // no EOF_ERROR
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			goodSealed | FlatLexerTable.FLAG_LF_SELF_LOOP, true, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(
			goodSealed | FlatLexerTable.FLAG_CR_SELF_LOOP, true, maxType));
		// terminal state forbids self-loop / sealed / line-loop flags
		assertTrue(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR), false, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP), false, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_SEALED_EXIT), false, maxType));
		assertFalse(StaticLexerDfaDecoder.isValidStateMeta(DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_LF_SELF_LOOP), false, maxType));

		// isValidStartEdge: all branches
		int[] meta = new int[5];
		long[] sm = new long[10];
		meta[1] = goodSealed;
		meta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 2
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR;
		meta[3] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		meta[4] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(Short.MIN_VALUE - 1, 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(Short.MAX_VALUE + 1, 3, 4, maxType, meta, sm));
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.EDGE_ERROR, 3, 4, maxType, meta, sm));
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.EDGE_MISS, 3, 4, maxType, meta, sm));
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(2, 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(4, 3, 4, maxType, meta, sm)); // > numNonTerminal
		// START_SELF_LOOP_BASE checks
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 1, 3, 4, maxType, meta, sm));
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 2, 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 4, 3, 4, maxType, meta, sm)); // > numNonTerm
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 3, 3, 4, maxType, meta, sm)); // KIND_SKIP
		// Exclusion tag bit on START_SELF_LOOP_BASE state rejected
		sm[1 << 1] = FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 1, 3, 4, maxType, meta, sm));
		sm[1 << 1] = 0L;
		// Missing HAS_SELF_LOOP / SEALED_EXIT / EOF_ERROR on START_SELF_LOOP_BASE target
		meta[1] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 1, 3, 4, maxType, meta, sm));
		meta[1] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 1, 3, 4, maxType, meta, sm));
		meta[1] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT);
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(FlatLexerTable.START_SELF_LOOP_BASE + 1, 3, 4, maxType, meta, sm));
		// Negative start encodings: horiz plain, LF plain, non-plain terminal
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(-(1 + 2), 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-2, 3, 4, maxType, meta, sm)); // type == 0
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-(11 + 2), 3, 4, maxType, meta, sm)); // type > maxType
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(-(FlatLexerTable.START_PLAIN_LF_BASE + 1), 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-FlatLexerTable.START_PLAIN_LF_BASE, 3, 4, maxType, meta, sm)); // type == 0
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-(FlatLexerTable.START_PLAIN_LF_BASE + 11), 3, 4, maxType, meta, sm));
		assertTrue(StaticLexerDfaDecoder.isValidStartEdge(-(FlatLexerTable.TERM_NON_PLAIN_BASE + 4), 3, 4, maxType, meta, sm));
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-FlatLexerTable.TERM_NON_PLAIN_BASE, 3, 4, maxType, meta, sm)); // tId == 0
		assertFalse(StaticLexerDfaDecoder.isValidStartEdge(-(FlatLexerTable.TERM_NON_PLAIN_BASE + 5), 3, 4, maxType, meta, sm));

		// decodeAndPublishAll null/bad ATN, retired v1, bad magic, Base64 segment limits, varint overflow
		ATN detachAtn = createLexerAtn(1, 10);
		DFA detachedDfa = detachAtn.modeToDFA[0];
		detachedDfa.atnStartState.atn = null;
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(detachedDfa, 0, singleSeg(new byte[] { 0x41, 0x4C, 2, 0 })));
		ATN noModeDfaAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = noModeDfaAtn;
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(new DFA(orphanTs, 0), 0, singleSeg(new byte[] { 0x41, 0x4C, 2, 0 })));
		StaticLexerDfaDecoder.publishAllAbsent(noModeDfaAtn, new DFA(orphanTs, 0));

		ATN atn = createLexerAtn(1, 10);
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(atn.modeToDFA[0], 0, singleSeg(new byte[] { 0x41, 0x4C, 2 })));
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(atn.modeToDFA[0], 0, singleSeg(new byte[] { 0x00, 0x4C, 2, 0 })));
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(atn.modeToDFA[0], 0, singleSeg(new byte[] { 0x41, 0x00, 2, 0 })));
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(atn.modeToDFA[0], 0, singleSeg(new byte[] { 0x41, 0x4C, 1, 0 }))); // retired v1!

		// decodeBase64Segments: count <= 0, > 256, null seg, invalid Base64, multi-seg > 8 MiB
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 257; }
			@Override public String getSegment(int index) { return "AAAA"; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "!!!bad!!!"; }
		}));
		final String seg64k = Base64.getEncoder().encodeToString(new byte[64 * 1024]);
		assertNull(StaticLexerDfaDecoder.decodeBase64Segments(new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 130; }
			@Override public String getSegment(int index) { return seg64k; }
		}));

		// readByte / readUInt / readULong EOF and shift-overflow paths
		StaticLexerDfaDecoder emptyDec = new StaticLexerDfaDecoder(new byte[0]);
		assertEquals(-1, emptyDec.readByte());
		assertEquals(-1, emptyDec.readUInt());
		assertEquals(0L, emptyDec.readULong());

		byte[] cont12 = new byte[12];
		Arrays.fill(cont12, (byte) 0x80);
		StaticLexerDfaDecoder ovUInt = new StaticLexerDfaDecoder(cont12);
		assertEquals(-1, ovUInt.readUInt());
		assertTrue(ovUInt.pos > cont12.length);
		StaticLexerDfaDecoder ovULong = new StaticLexerDfaDecoder(cont12);
		assertEquals(0L, ovULong.readULong());
		assertTrue(ovULong.pos > cont12.length);
	}

	/** Writes a valid Format v2 mode payload with configurable options for testing valid & mutated blobs. */
	private static void writeValidV2Mode(ByteArrayOutputStream out,
										 boolean useDirect,
										 boolean withEf2,
										 boolean withCtrlRange,
										 boolean withEf8,
										 boolean withHiddenFast)
	{
		int numNonTerm = 2;
		int numStates = 3; // state 3 is terminal
		writeUInt(out, numNonTerm);
		writeUInt(out, numStates);
		out.write(withHiddenFast ? 7 : 0); // skipCrFree | skipSpaceTabOnly | hiddenCrFree
		writeSInt(out, withHiddenFast ? 1 : -1); // fastHiddenChannel
		writeUInt(out, withHiddenFast ? (((2 + 1) << 2) | 1) : 0); // fastHiddenEmitWord (type=2, ch=1)
		writeULong(out, withHiddenFast ? (1L << ' ') : 0L); // fastSkipLo
		writeULong(out, withHiddenFast ? (1L << '\t') : 0L); // fastHiddenLo

		// stateMeta[1..3]
		int m1 = FlatLexerTable.FLAG_EOF_ERROR;
		int m2 = withEf2
			? DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR)
			: DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		int m3 = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR);
		writeUInt(out, m1);
		writeUInt(out, m2);
		writeUInt(out, m3);

		// selfMasks for HAS_SELF_LOOP states + EF2
		if (withEf2) {
			long lo = withCtrlRange
				? (~((1L << '"') | ((1L << 32) - 1L))) // stops on [0..31] + '"'
				: (~((1L << '"') | (1L << '\n') | (1L << '\r')));
			long hi = ~0L;
			writeULong(out, lo);
			writeULong(out, hi);
			writeUInt(out, 1); // ef2Count = 1
			writeUInt(out, 2); // state 2
			writeULong(out, buildValidEf2Desc(lo, hi, false, false, true));
		}
		else {
			writeUInt(out, 0); // ef2Count = 0
		}

		// startTrans[128]
		writeRleShortsRun(out, 128, 2);

		// useDirect, classShift, numClasses, cClass[128], numUniqueRows, rowOffset[2], uniqueRows
		out.write(useDirect ? 1 : 0);
		writeUInt(out, 1); // classShift = 1
		writeUInt(out, 2); // numClasses = 2
		// Use literal RLE bytes for first 2 + run for remaining 126
		writeUInt(out, ((2 - 1) << 1) | 1);
		out.write(0);
		out.write(1);
		writeRleBytesRun(out, 126, 0);
		writeUInt(out, 2); // numUniqueRows = 2
		// Literal RLE shorts for rowOffset [0, 1]
		writeUInt(out, ((2 - 1) << 1) | 1);
		writeSInt(out, 0);
		writeSInt(out, 1);
		// uniqueRows (4 entries): [0, 2, -4 (terminal 3), -1 (EDGE_MISS)]
		writeUInt(out, ((4 - 1) << 1) | 1);
		writeSInt(out, FlatLexerTable.EDGE_ERROR);
		writeSInt(out, 2);
		writeSInt(out, -4); // terminal state 3 (-(-4)-1 == 3)
		writeSInt(out, FlatLexerTable.EDGE_MISS);

		// EF8
		out.write(withEf8 ? 1 : 0);
		if (withEf8) {
			writeUInt(out, 2); // ef8NumMinterms
			writeUInt(out, 128); // boundaries[0]
			writeUInt(out, 128); // delta -> boundaries[1] = 256
			writeUInt(out, 1); // ef8UniqueRows = 1
			writeRleShortsRun(out, numNonTerm, 0);
			writeRleShortsRun(out, 2, 2); // state 2 transition on non-ASCII
		}
	}

	@Test
	public void testV2ValidDirectCompressedEf2CtrlRangeAndEf8Decode() {
		// Multi-mode: mode 0 absent (present=0), mode 1 direct + EF2 + CTRL_RANGE + EF8 + hiddenFast
		ATN atn = createLexerAtn(2, 10);
		atn.getFixedLiteral(1); // initialize optRegistry so AOT publication lands
		ByteArrayOutputStream out = new ByteArrayOutputStream(256);
		out.write(StaticLexerDfaDecoder.MAGIC_0);
		out.write(StaticLexerDfaDecoder.MAGIC_1);
		out.write(StaticLexerDfaDecoder.FORMAT_VERSION_V2);
		writeUInt(out, 2); // numModes
		out.write(0); // mode 0 absent
		out.write(1); // mode 1 present
		writeValidV2Mode(out, true, true, true, true, true);

		FlatLexerTable m0 = StaticLexerDfaDecoder.decodeAndPublishAll(atn.modeToDFA[0], 0, singleSeg(out.toByteArray()));
		assertNull(m0); // mode 0 was absent!
		Object m1Slot = LexerMintermEdgeCache.getAotLexerTable(atn.modeToDFA[1]);
		assertTrue(m1Slot instanceof FlatLexerTable);
		FlatLexerTable m1 = (FlatLexerTable) m1Slot;
		assertNotNull(m1.directTrans);
		assertTrue(m1.isFastSkipCrFree());
		assertTrue(m1.isFastHiddenCrFree());
		assertNotNull(LexerMintermEdgeCache.getNonAsciiSidecar(atn.modeToDFA[1]));

		// Compressed mode 0 with EF2 (no CTRL_RANGE) + EF8
		ATN atn2 = createLexerAtn(1, 10);
		atn2.getFixedLiteral(1); // initialize optRegistry so AOT publication lands
		ByteArrayOutputStream out2 = new ByteArrayOutputStream(256);
		out2.write(StaticLexerDfaDecoder.MAGIC_0);
		out2.write(StaticLexerDfaDecoder.MAGIC_1);
		out2.write(StaticLexerDfaDecoder.FORMAT_VERSION_V2);
		writeUInt(out2, 1);
		out2.write(1);
		writeValidV2Mode(out2, false, true, false, true, false);
		FlatLexerTable comp = StaticLexerDfaDecoder.decodeAndPublishAll(atn2.modeToDFA[0], 0, singleSeg(out2.toByteArray()));
		assertNotNull(comp);
		assertNull(comp.directTrans);
		assertNotNull(comp.trans);
		assertNotNull(LexerMintermEdgeCache.getNonAsciiSidecar(atn2.modeToDFA[0]));
	}

	@Test
	public void testV2AllMalformedModeHeadersEf2Ef8RleAndDecompressionRejections() {
		// 1. Top-level V2 errors: numModes > actualModes, present == 2, truncated present, modeDfa == null, trailing byte
		ATN atn = createLexerAtn(2, 10);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0,
			new byte[] { 0x41, 0x4C, 2, 5 })); // numModes > actualModes
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0,
			new byte[] { 0x41, 0x4C, 2, 1 })); // truncated present (< 0)
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0,
			new byte[] { 0x41, 0x4C, 2, 1, 2 })); // present == 2
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0,
			new byte[] { 0x41, 0x4C, 2, 1, 0, 0x77 })); // trailing byte

		ATN nullDfaAtn = createLexerAtn(2, 10);
		nullDfaAtn.modeToDFA[1] = null;
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(nullDfaAtn.modeToDFA[0], nullDfaAtn, 0,
			new byte[] { 0x41, 0x4C, 2, 2, 0, 1 })); // modeDfa[1] == null

		// 2. Targeted mutations on decodeModeTable, decodeSelfMasksAndEf2, decodeEf8Data, readRleBytes/Shorts
		for (int kind = 1; kind <= 34; kind++) {
			ATN fresh = createLexerAtn(1, 10);
			byte[] bad = buildMalformedV2Mode(kind);
			assertNull("Expected null for malformed V2 kind=" + kind,
				StaticLexerDfaV2Decoder.decodeAndPublishAllV2(fresh.modeToDFA[0], fresh, 0, bad));
		}
	}

	private static byte[] buildMalformedV2Mode(int kind) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(256);
		out.write(0x41); out.write(0x4C); out.write(2);
		writeUInt(out, 1); // numModes
		out.write(1);      // present = 1
		int numNonTerm = (kind == 1) ? 0 : (kind == 2 ? 4097 : (kind == 14 ? 127 : 2));
		int numStates = (kind == 3) ? 1 : (kind == 4 ? 4097 : (kind == 14 ? 127 : 2));
		writeUInt(out, numNonTerm);
		writeUInt(out, numStates);
		if (kind <= 4) return out.toByteArray();

		out.write(kind == 5 ? 8 : 0); // bad flagsRaw
		if (kind == 5) return out.toByteArray();

		int fastHidCh = (kind == 9) ? -1 : (kind == 10 ? 4 : 1);
		int fastHidWord = (kind == 6) ? 0x1000 : (kind == 7 ? 4 : (kind == 8 ? ((12 + 1) << 2) : (kind == 11 ? (((2 + 1) << 2) | 2) : 0)));
		writeSInt(out, fastHidCh);
		writeUInt(out, fastHidWord);
		writeULong(out, 0L);
		writeULong(out, (kind >= 9 && kind <= 11) ? (1L << ' ') : 0L);
		if (kind >= 6 && kind <= 11) return out.toByteArray();

		// stateMeta[1..numStates]
		if (kind == 12) {
			writeUInt(out, 7 << FlatLexerTable.META_KIND_SHIFT); // invalid kind
			return out.toByteArray();
		}
		boolean s2SelfLoop = (kind >= 15 && kind <= 23);
		boolean s2LfLoop = (kind == 22);
		int m1 = FlatLexerTable.FLAG_EOF_ERROR;
		int m2 = DfaTestHelpers.metaPlain(1, (s2SelfLoop ? FlatLexerTable.FLAG_HAS_SELF_LOOP : 0)
			| (s2LfLoop ? FlatLexerTable.FLAG_LF_SELF_LOOP : 0)
			| FlatLexerTable.FLAG_EOF_ERROR);
		writeUInt(out, m1);
		for (int s = 2; s <= numStates; s++) writeUInt(out, m2);

		// selfMasks & EF2
		long baseLo = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long baseHi = ~0L;
		if (s2SelfLoop) {
			writeULong(out, kind == 15 ? (1L << '\n') : baseLo); // kind 15: forbidden '\n' in lo!
			writeULong(out, baseHi);
			if (kind == 15) return out.toByteArray();
		}
		if (kind == 16) {
			writeUInt(out, 99); // ef2Count > numNonTerm
			return out.toByteArray();
		}
		if (kind >= 17 && kind <= 23) {
			writeUInt(out, 1); // ef2Count = 1
			writeUInt(out, kind == 17 ? 99 : (kind == 18 ? 1 : 2)); // 17: s>numNonTerm, 18: s1 has no HAS_SELF_LOOP
			long badDesc;
			if (kind == 19) badDesc = (1L << 60) | 1L; // disallowed bits
			else if (kind == 20) badDesc = 5L; // stopCount == 5 > 4
			else if (kind == 21) badDesc = 1L | FlatLexerExclusionScanner.DESC_CTRL_RANGE | (40L << 40); // lowStopMax > 32
			else if (kind == 22) badDesc = buildValidEf2Desc(baseLo, baseHi, false, false, true); // STOPS_ON_CRLF mismatch with lfLoop
			else badDesc = 1L | (1L << 40); // !ctrlRange && lowStopMax != 0 (or stop byte >= 128)
			if (kind == 23) {
				// Also verify stop byte >= 128 in separate check below; here lowStopMax != 0 without ctrlRange
				badDesc = 1L | (1L << 40);
			}
			writeULong(out, badDesc);
			return out.toByteArray();
		}
		writeUInt(out, 0); // ef2Count = 0

		// startTrans[128]
		if (kind == 13) {
			writeRleShortsRun(out, 128, 999); // invalid start edge
			return out.toByteArray();
		}
		writeRleShortsRun(out, 128, 2);

		// useDirect
		out.write(kind == 24 ? 2 : (kind == 14 || kind == 29 ? 1 : 0));
		if (kind == 14 || kind == 24) return out.toByteArray();

		// classShift, numClasses
		writeUInt(out, kind == 25 ? 8 : 1);
		writeUInt(out, kind == 26 ? 3 : 2); // 3 > (1<<1)
		if (kind == 25 || kind == 26) return out.toByteArray();

		// cClass[128]: RLE byte failure for kind 27 (run v >= maxExclusive)
		if (kind == 27) {
			writeRleBytesRun(out, 128, 2); // v == numClasses
			return out.toByteArray();
		}
		writeRleBytesRun(out, 128, 0);

		// numUniqueRows, rowOffset, uniqueRows
		writeUInt(out, kind == 28 ? 5 : 1); // 5 > numNonTerm
		if (kind == 28) return out.toByteArray();

		writeRleShortsRun(out, numNonTerm, kind == 30 ? 2 : 0); // kind 30: ro >= numUniqueRows
		if (kind == 30) return out.toByteArray();

		if (kind == 29) {
			// useDirect == 1 with edge > Byte.MAX_VALUE (200)
			writeRleShortsRun(out, 2, 200);
			return out.toByteArray();
		}
		if (kind == 31) {
			// Invalid trans edge (> numNonTerm)
			writeRleShortsRun(out, 2, 99);
			return out.toByteArray();
		}
		writeRleShortsRun(out, 2, 0);

		// hasEf8 & EF8 rejections (kinds 32..34)
		if (kind == 32) {
			out.write(2); // invalid hasEf8
			return out.toByteArray();
		}
		out.write(1); // hasEf8 == 1
		if (kind == 33) {
			writeUInt(out, 2);
			writeUInt(out, 129); // boundaries[0] != 128
			return out.toByteArray();
		}
		// kind == 34: EF8 delta == 0 (non-ascending)
		writeUInt(out, 2);
		writeUInt(out, 128);
		writeUInt(out, 0);
		return out.toByteArray();
	}

	@Test
	public void testV2AdditionalEf2Ef8AndRleBoundaryRejections() {
		// Test stop byte >= 128 in EF2, EF8 numMinterms > 128, EF8 bad rowOff, EF8 bad hiTrans,
		// RLE byte literal v >= max, RLE byte count > remaining, RLE short out-of-short-range,
		// and RLE decompression OOM (> 16 MiB across modes).
		long baseLo = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long baseHi = ~0L;

		// 1. EF2 stop byte >= 128
		ATN a1 = createLexerAtn(1, 10);
		ByteArrayOutputStream o1 = new ByteArrayOutputStream(128);
		o1.write(0x41); o1.write(0x4C); o1.write(2); writeUInt(o1, 1); o1.write(1);
		writeUInt(o1, 1); writeUInt(o1, 1); o1.write(0); writeSInt(o1, -1); writeUInt(o1, 0); writeULong(o1, 0L); writeULong(o1, 0L);
		writeUInt(o1, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR));
		writeULong(o1, baseLo); writeULong(o1, baseHi);
		writeUInt(o1, 1); writeUInt(o1, 1);
		writeULong(o1, 1L | (0x80L << 8) | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a1.modeToDFA[0], a1, 0, o1.toByteArray()));

		// 2. RLE byte literal truncated / v >= maxExclusive & RLE short > Short.MAX_VALUE / hdr < 0 / count > len
		byte[][] rleBad = new byte[6][];
		for (int t = 0; t < 6; t++) {
			ByteArrayOutputStream o = new ByteArrayOutputStream(128);
			o.write(0x41); o.write(0x4C); o.write(2); writeUInt(o, 1); o.write(1);
			writeUInt(o, 1); writeUInt(o, 1); o.write(0); writeSInt(o, -1); writeUInt(o, 0); writeULong(o, 0L); writeULong(o, 0L);
			writeUInt(o, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(o, 0); // ef2Count = 0
			if (t == 0) {
				writeUInt(o, -1); // readRleShorts hdr < 0
			}
			else if (t == 1) {
				writeUInt(o, (200) << 1); writeSInt(o, 0); // readRleShorts count > 128
			}
			else if (t == 2) {
				writeUInt(o, (127) << 1); writeSInt(o, 40000); // readRleShorts run v > Short.MAX_VALUE
			}
			else if (t == 3) {
				writeUInt(o, ((1 - 1) << 1) | 1); writeSInt(o, -40000); // readRleShorts literal v < Short.MIN_VALUE
			}
			else {
				writeRleShortsRun(o, 128, 0);
				o.write(0); writeUInt(o, 1); writeUInt(o, 2);
				if (t == 4) {
					writeUInt(o, ((127) << 1) | 1); o.write(0); // readRleBytes literal truncated!
				}
				else {
					writeUInt(o, ((1 - 1) << 1) | 1); o.write(2); // readRleBytes literal v >= maxExclusive!
				}
			}
			rleBad[t] = o.toByteArray();
		}
		for (int t = 0; t < rleBad.length; t++) {
			ATN af = createLexerAtn(1, 10);
			assertNull("Expected null for RLE case " + t,
				StaticLexerDfaV2Decoder.decodeAndPublishAllV2(af.modeToDFA[0], af, 0, rleBad[t]));
		}

		// 3. EF8 bad numMinterms (> 128), bad ef8UniqueRows, bad ef8RowOff, bad ef8HiTrans edge
		for (int efCase = 0; efCase < 4; efCase++) {
			ATN af = createLexerAtn(1, 10);
			ByteArrayOutputStream o = new ByteArrayOutputStream(128);
			o.write(0x41); o.write(0x4C); o.write(2); writeUInt(o, 1); o.write(1);
			writeUInt(o, 1); writeUInt(o, 1); o.write(0); writeSInt(o, -1); writeUInt(o, 0); writeULong(o, 0L); writeULong(o, 0L);
			writeUInt(o, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(o, 0);
			writeRleShortsRun(o, 128, 0);
			o.write(0); writeUInt(o, 1); writeUInt(o, 1); writeRleBytesRun(o, 128, 0);
			writeUInt(o, 1); writeRleShortsRun(o, 1, 0); writeRleShortsRun(o, 1, 0);
			o.write(1); // hasEf8
			if (efCase == 0) {
				writeUInt(o, 129); // > MAX_EF8_MINTERMS
			}
			else if (efCase == 1) {
				writeUInt(o, 1); writeUInt(o, 128); writeUInt(o, 5); // ef8UniqueRows > numNonTerm
			}
			else if (efCase == 2) {
				writeUInt(o, 1); writeUInt(o, 128); writeUInt(o, 1); writeRleShortsRun(o, 1, 1); // ro >= uniqueRows
			}
			else {
				writeUInt(o, 1); writeUInt(o, 128); writeUInt(o, 1); writeRleShortsRun(o, 1, 0);
				writeRleShortsRun(o, 1, 99); // invalid trans edge in hiTrans!
			}
			assertNull("Expected null for EF8 case " + efCase,
				StaticLexerDfaV2Decoder.decodeAndPublishAllV2(af.modeToDFA[0], af, 0, o.toByteArray()));
		}

		// 4. Decompression bomb exceeding 16 MiB across modes (17 modes x ~1 MiB compressed trans each)
		ATN bombAtn = createLexerAtn(17, 10);
		ByteArrayOutputStream bomb = new ByteArrayOutputStream(4096);
		bomb.write(0x41); bomb.write(0x4C); bomb.write(2);
		writeUInt(bomb, 17);
		for (int m = 0; m < 17; m++) {
			bomb.write(1);
			writeUInt(bomb, 4096); // numNonTerminal
			writeUInt(bomb, 4096); // numStates
			bomb.write(0); writeSInt(bomb, -1); writeUInt(bomb, 0); writeULong(bomb, 0L); writeULong(bomb, 0L);
			for (int s = 1; s <= 4096; s++) writeUInt(bomb, FlatLexerTable.FLAG_EOF_ERROR);
			writeUInt(bomb, 0); // ef2Count = 0
			writeRleShortsRun(bomb, 128, 0);
			bomb.write(0); // compressed
			writeUInt(bomb, 7); // classShift = 7 -> (4097 << 7) * 2 = ~1 MiB per mode!
			writeUInt(bomb, 1);
			writeRleBytesRun(bomb, 128, 0);
			writeUInt(bomb, 1);
			writeRleShortsRun(bomb, 4096, 0);
			writeRleShortsRun(bomb, 1, 0);
			bomb.write(0); // hasEf8 = 0
		}
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(bombAtn.modeToDFA[0], bombAtn, 0, bomb.toByteArray()));
	}
}
