/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral line and branch coverage tests for {@link StaticLexerDfaV2Decoder},
 * {@link FlatLexerTableSupport}, and {@link FlatLexerCharChunkScanner}.
 */
public class TestCovDfaStaticV2AndSupportBranches {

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

	private static void writeRleBytesLit(ByteArrayOutputStream out, byte... vals) {
		writeUInt(out, ((vals.length - 1) << 1) | 1);
		out.write(vals, 0, vals.length);
	}

	private static void writeRleShortsRun(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		writeSInt(out, val);
	}

	private static void writeRleShortsLit(ByteArrayOutputStream out, int... vals) {
		writeUInt(out, ((vals.length - 1) << 1) | 1);
		for (int v : vals) {
			writeSInt(out, v);
		}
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
		atn.getFixedLiteral(1); // initialize optRegistry so AOT/sidecar publication succeeds
		return atn;
	}

	/**
	 * Writes one valid compressed V2 mode with {@code numNonTerm} states and
	 * {@code classShift}, consuming a controlled amount of {@code expandedBytes}
	 * in very few wire bytes via RLE.
	 */
	private static void writeFillerCompressedMode(ByteArrayOutputStream out, int numNonTerm, int classShift) {
		out.write(1); // present = 1
		writeUInt(out, numNonTerm);
		writeUInt(out, numNonTerm);
		out.write(0); // flagsRaw
		writeSInt(out, -1); // fastHiddenChannel
		writeUInt(out, 0);  // fastHiddenEmitWord
		writeULong(out, 0L); // fastSkipLo
		writeULong(out, 0L); // fastHiddenLo
		int m = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		for (int s = 1; s <= numNonTerm; s++) {
			writeUInt(out, m);
		}
		writeUInt(out, 0); // ef2Count = 0
		writeRleShortsRun(out, 128, 1); // startTrans
		out.write(0); // useDirect = 0 (compressed)
		writeUInt(out, classShift);
		writeUInt(out, 1); // numClasses = 1
		writeRleBytesRun(out, 128, 0); // cClass[128]
		writeUInt(out, 1); // numUniqueRows = 1
		writeRleShortsRun(out, numNonTerm, 0); // rowOffset
		writeRleShortsRun(out, 1, 0); // uniqueRows
		out.write(0); // hasEf8 = 0
	}

	@Test
	public void testV2DecoderDecompressionBudgetLimitsAtAllFourReserveSites() {
		// Each filler mode with numNonTerm=4000, classShift=7 reserves:
		//   stateMeta: 4001 * 4 + 256 = 16,260 B
		//   baseSelfMasks: 4001 * 2 * 8 = 64,016 B
		//   expandedTrans: 128 + (4001 << 7) * 2 = 1,024,384 B
		//   Total per filler mode = 1,104,660 B.
		// 15 filler modes = 16,569,900 B (MAX_EXPANDED_TABLE_BYTES = 16,777,216 B -> 207,316 B left!).
		// Wait: 16,777,216 - 16,569,900 = 207,316 B left!
		// Let's also add a small mode to dial remaining bytes precisely before each of the 4 reserve sites:
		// Site 1 (line 151): reserve stateMeta ((numStates+1)*4 + 256)
		// Site 2 (line 317): reserve baseSelfMasks ((numNonTerm+1)*16)
		// Site 3 (line 340): reserve EF2 tail ((numNonTerm+1)*8)
		// Site 4 (line 390): reserve EF8 bytes (ef8UniqueRows*ef8NumMinterms*2 + (numNonTerm+1)*4 + 4096)

		// Site 4 (line 390 - EF8 reserveExpanded): 15 fillers leave 207,316 B; final mode with numNonTerm=1000,
		// classShift=5 uses ~16+16+64 = ~96 KiB, leaving ~111 KiB, then EF8 with 1000 uniqueRows * 128 minterms * 2 = 256 KiB -> REJECTED!
		{
			ATN atn = createLexerAtn(16, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 16);
			for (int i = 0; i < 15; i++) {
				writeFillerCompressedMode(out, 4000, 7);
			}
			// Final mode: numNonTerm=1000, classShift=5 (expandedTrans=64,192 B), EF8 = 1000*128*2 = 256,000 B > remaining!
			int nn = 1000;
			out.write(1);
			writeUInt(out, nn); writeUInt(out, nn); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			int m = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
			for (int s = 1; s <= nn; s++) writeUInt(out, m);
			writeUInt(out, 0); // ef2Count
			writeRleShortsRun(out, 128, 1);
			out.write(0); writeUInt(out, 5); writeUInt(out, 1);
			writeRleBytesRun(out, 128, 0);
			writeUInt(out, 1); writeRleShortsRun(out, nn, 0); writeRleShortsRun(out, 1, 0);
			out.write(1); // hasEf8 = 1
			writeUInt(out, 128); // ef8NumMinterms
			writeUInt(out, 128); // first = 128
			for (int k = 1; k < 128; k++) writeUInt(out, 1);
			writeUInt(out, nn); // ef8UniqueRows = 1000 -> exceeds remaining budget at line 390!
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
		}

		// Site 3 (line 340 - EF2 tail reserveExpanded):
		// Add 15 fillers (16,569,900 B) + 1 medium mode (numNonTerm=740, classShift=7 -> 3,220 + 11,856 + 189,824 = 204,900 B;
		// total = 16,774,800 B -> only 2,416 B left!).
		// Wait: let's target exact remaining ~18,000 B for Site 3 (numNonTerm=700 -> stateMeta 3,060 + baseSelfMasks 11,216 = 14,276 B,
		// leaving ~3,724 B, then EF2 tail needs 701 * 8 = 5,608 B -> REJECTED at line 340!).
		// 16,777,216 - 16,569,900 = 207,316 B. Medium filler with numNonTerm=684, classShift=7:
		//   stateMeta = 685*4+256 = 2,996; selfMasks = 685*16 = 10,960; trans = 128 + 685*256 = 175,488; total = 189,444 B!
		// Remaining after 15 big + 1 medium = 207,316 - 189,444 = 17,872 B!
		{
			ATN atn = createLexerAtn(17, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 17);
			for (int i = 0; i < 15; i++) writeFillerCompressedMode(out, 4000, 7);
			writeFillerCompressedMode(out, 684, 7); // leaves 17,872 B
			// Final mode: numNonTerm=700 -> stateMeta(3,060) OK, baseSelfMasks(11,216) OK (3,596 left), EF2(5,608) FAILS line 340!
			int nn = 700;
			out.write(1);
			writeUInt(out, nn); writeUInt(out, nn); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			int m = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
			for (int s = 1; s <= nn; s++) writeUInt(out, m);
			writeUInt(out, 1); // ef2Count = 1 -> triggers line 340 reserveExpanded!
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
		}

		// Site 2 (line 317 - baseSelfMasks reserveExpanded):
		// Same 17,872 B left -> final mode numNonTerm=2000 -> stateMeta(8,260) OK (9,612 left), baseSelfMasks(32,016) FAILS line 317!
		{
			ATN atn = createLexerAtn(17, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 17);
			for (int i = 0; i < 15; i++) writeFillerCompressedMode(out, 4000, 7);
			writeFillerCompressedMode(out, 684, 7); // leaves 17,872 B
			int nn = 2000;
			out.write(1);
			writeUInt(out, nn); writeUInt(out, nn); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			int m = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
			for (int s = 1; s <= nn; s++) writeUInt(out, m);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
		}

		// Site 1 (line 151 - stateMeta reserveExpanded):
		// 15 fillers + medium(745, classShift=7 -> 3,240+11,936+191,104 = 206,280 B) leaves 1,036 B!
		// Final mode numNonTerm=400 -> stateMeta(1,860) FAILS line 151!
		{
			ATN atn = createLexerAtn(17, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 17);
			for (int i = 0; i < 15; i++) writeFillerCompressedMode(out, 4000, 7);
			writeFillerCompressedMode(out, 745, 7); // leaves 1,036 B
			out.write(1);
			writeUInt(out, 400); writeUInt(out, 400); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
		}
	}

	@Test
	public void testV2DecoderTruncatedRleAndLiteralPaths() {
		// 1. Truncated readRleBytes header (line 470) & readRleBytes count > remaining (line 474)
		//    & literal RLE byte/short paths & truncated rowOffset (line 201), uniqueRows (line 215),
		//    ef8RowOff (line 394), ef8HiTrans (line 406).
		for (int kind = 1; kind <= 11; kind++) {
			ATN atn = createLexerAtn(1, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(256);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 1); out.write(1);
			writeUInt(out, 2); writeUInt(out, 2);
			out.write(0); writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			writeUInt(out, FlatLexerTable.FLAG_EOF_ERROR);
			writeUInt(out, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(out, 0); // ef2Count
			writeRleShortsRun(out, 128, 2); // startTrans
			out.write(0); // useDirect = 0
			writeUInt(out, 1); // classShift
			writeUInt(out, 2); // numClasses

			if (kind == 1) {
				// Truncated readRleBytes (pos > len -> line 470)
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			if (kind == 2) {
				// readRleBytes count = 200 > 128 (line 474)
				writeUInt(out, (200 - 1) << 1);
				out.write(0);
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			if (kind == 3) {
				// readRleBytes literal mode truncated (count > buf.length - pos)
				writeUInt(out, ((10 - 1) << 1) | 1);
				out.write(0);
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			if (kind == 4) {
				// readRleBytes literal mode with value >= maxExclusive
				writeRleBytesLit(out, (byte) 0, (byte) 5);
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			// Valid cClass using literal + run mix!
			writeRleBytesLit(out, (byte) 0, (byte) 1);
			writeRleBytesRun(out, 126, 0);
			writeUInt(out, 1); // numUniqueRows

			if (kind == 5) {
				// Truncated rowOffset (line 201!)
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			if (kind == 6) {
				// rowOffset < 0
				writeRleShortsLit(out, -1, 0);
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			writeRleShortsLit(out, 0, 0); // rowOffset via literal RLE shorts!

			if (kind == 7) {
				// Truncated uniqueRows (line 215!)
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			if (kind == 8) {
				// readRleShorts literal out-of-short-range (40000 > Short.MAX_VALUE)
				writeRleShortsLit(out, 0, 40000);
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			// Valid uniqueRows with negative terminal edge (-2 => tId=1) and EDGE_ERROR (0)
			writeRleShortsLit(out, 0, -2);
			out.write(1); // hasEf8 = 1
			writeUInt(out, 2); // ef8NumMinterms
			writeUInt(out, 128);
			writeUInt(out, 128);
			writeUInt(out, 1); // ef8UniqueRows

			if (kind == 9) {
				// Truncated ef8RowOff (line 394!)
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			writeRleShortsRun(out, 2, 0); // ef8RowOff

			if (kind == 10) {
				// Truncated ef8HiTrans (line 406!)
				assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray()));
				continue;
			}
			// kind == 11: valid complete V2 table with literal RLE shorts & bytes + EF8 sidecar!
			writeRleShortsLit(out, 0, 2);
			FlatLexerTable tbl = StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, out.toByteArray());
			assertNotNull(tbl);
			assertNotNull(LexerMintermEdgeCache.getNonAsciiSidecar(atn.modeToDFA[0]));
		}
	}

	// =========================================================================
	// FlatLexerTableSupport & FlatLexerCharChunkScanner remaining missed lines
	// =========================================================================

	@Test
	public void testTableSupportAndCharChunkScannerEdgeLines() {
		ATN atn = createLexerAtn(1, 20);
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DfaTestHelpers.DfaStateFactory(600).addLexerState(dfa, 0, null, false);
		dfa.s0.set(s0);
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// Build a compressed table with:
		//   - fastSkipLo = ' ' | '\t' | '\n' | '\r' (NOT spaceTabOnly, skipCrFree=false)
		//   - ';' -> 1-char plain token type 1
		//   - 'a' -> self-loop state 2 (plain token type 2)
		//   - 'x' -> state 3 -> '\n' -> state 4 (plain token type 3, exercises WALK_EXT -> WALK_LINE_BREAK!)
		int numStates = 5;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		byte[] charClass = new byte[128];
		for (int c = 0; c < 128; c++) charClass[c] = (byte) c;
		short[] trans = new short[numStates << 7];
		Arrays.fill(trans, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 2];

		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		startTrans[';'] = (short) -(1 + 2);
		meta[2] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['a'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 2);
		sm[(2 << 1) | 1] = 1L << ('a' - 64);

		// State 3 ('x') -> '\n' -> state 4 (plain)
		meta[3] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[4] = DfaTestHelpers.metaPlain(3, FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['x'] = 3;
		trans[(3 << 7) | '\n'] = 4;

		long skipLo = (1L << ' ') | (1L << '\t') | (1L << '\n') | (1L << '\r');
		FlatLexerTable tblNoNa = new FlatLexerTable(
			dfa, s0, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, trans, meta, sm,
			skipLo, false, false, 0L, -1, false, 0, (byte) 0);
		FlatLexerTable tblWithNa = new FlatLexerTable(
			dfa, s0, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, trans, meta, sm,
			skipLo, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);

		long[] out = new long[256];

		// 1. FlatLexerTableSupport.handleComplexToken line 123-124: WALK_NON_ASCII_START without TFLAG_HAS_NON_ASCII!
		int baseParams = (0 << 23) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1;
		long rMiss = FlatLexerTableSupport.handleComplexToken(
			tblNoNa, "\u00E9", out, sim, (0L << 32) | baseParams, FlatLexerTable.WALK_NON_ASCII_START);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rMiss >>> 16) & 0xFL));

		// 2. FlatLexerTableSupport.handleComplexToken line 135: WALK_EXT (-(edge + COMPLEX_EXT_OFFSET)) hitting
		//    WALK_LINE_BREAK inside walkExtendedString on eager mode!
		//    State 3 has '\n' transition; with a non-ASCII sidecar attached, walkExtendedString on "x\n" returns WALK_LINE_BREAK!
		LexerMintermEdgeCache sideCache = LexerMintermEdgeCache.createAotMintermCache(dfa, new int[] { 128 });
		short[] hiTrans = new short[numStates];
		int[] stateOff = new int[numStates];
		FlatLexerNonAsciiWalker.NonAsciiSidecar sidecar = new FlatLexerNonAsciiWalker.NonAsciiSidecar(
			tblWithNa, sideCache, hiTrans, stateOff, 1);
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(dfa, sidecar));
		long extEncoded = -(3L + FlatLexerTable.COMPLEX_EXT_OFFSET);
		sim.syncFastLinePos(1, 0);
		long rExtLb = FlatLexerTableSupport.handleComplexToken(
			tblWithNa, "x\n", out, sim, (0L << 32) | baseParams, extEncoded);
		assertEquals(1, (int) (rExtLb & 0xFFFFL));
		assertEquals(2, (int) (rExtLb >>> 32));
		assertEquals(2, sim.getLine());

		// 3. FlatLexerTableSupport.scanPageCompressedExt line 250 (multi-chunk full fill) AND line 327-328
		//    (t >= 128 WITH TFLAG_HAS_NON_ASCII inside scanChunkCompressedExt!).
		StringBuilder manySemi = new StringBuilder(140);
		for (int i = 0; i < 140; i++) {
			manySemi.append(';');
		}
		int pageHeaderFull = (0 << 23) | (100 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1;
		sim.syncFastLinePos(1, 0);
		long rFull = FlatLexerTableSupport.scanPageCompressedExt(
			tblNoNa, manySemi.toString(), out, 0, sim, pageHeaderFull);
		assertEquals(100, (int) (rFull & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rFull >>> 16) & 0xFL));

		// Line 327-328: t >= 128 with TFLAG_HAS_NON_ASCII in FlatLexerTableSupport.scanChunkCompressedExt!
		long rNaTblSup = FlatLexerTableSupport.scanPageCompressedExt(
			tblWithNa, "\u00E9;", out, 0, sim, pageHeaderFull);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rNaTblSup >>> 16) & 0xFL));

		// 4. FlatLexerCharChunkScanner:
		//    - Line 201: STOP_FULL across multiple chunks (> CHUNK_TOKENS) in scanPageWithScratch!
		//    - Line 786-787: '\n' inside scanLeadingRunChars (eager mode leading skip run containing '\n')!
		StringBuilder charChunkData = new StringBuilder(300);
		charChunkData.append(" \n \n"); // leading skip run with '\n' -> exercises lines 786..787!
		for (int i = 0; i < 140; i++) {
			charChunkData.append(';');
		}
		sim.syncFastLinePos(1, 0);
		long rCharChunkFull = FlatLexerCharChunkScanner.scanPageCompressedExt(
			tblNoNa, charChunkData.toString(), out, 0, sim, pageHeaderFull);
		assertEquals(100, (int) (rCharChunkFull & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rCharChunkFull >>> 16) & 0xFL));
		assertEquals(3, sim.getLine());

		// Also run FlatLexerCharChunkScanner line-free path across > 1 chunk (line 201 in lineFree mode).
		int pageHeaderLf = (0 << 23) | (100 << 14) | FlatLexerTable.CHUNK_LINE_FREE | FlatLexerTable.CHUNK_SAFE_COORDS
			| (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1;
		long rCharChunkLf = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(
			tblNoNa, charChunkData.toString(), out, 0, sim, pageHeaderLf);
		assertEquals(100, (int) (rCharChunkLf & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rCharChunkLf >>> 16) & 0xFL));

		// 5. DfaFlatSupport edge lines:
		//    - tryAttachAotLexer when registered AOT source is NOT a BlobSource (line 50!)
		//    - scanAotSingleStringToken hitting WALK_LINE_BREAK failing (line 200!) and KIND_SLOW -> Long.MIN_VALUE (line 258!)
		ATN nonBlobAtn = createLexerAtn(1, 10);
		LexerMintermEdgeCache.registerAotLexerSource(nonBlobAtn, "not-a-blob-source");
		assertNull(DfaFlatSupport.tryAttachAotLexer(nonBlobAtn.modeToDFA[0]));

		// Publish an AOT-flagged FlatLexerTable with a KIND_SLOW state ('s') and a broken line-break walk ('x' followed by 'z' error).
		short[] aotStart = new short[128];
		Arrays.fill(aotStart, FlatLexerTable.EDGE_ERROR);
		short[] aotTrans = new short[4 << 7];
		Arrays.fill(aotTrans, FlatLexerTable.EDGE_ERROR);
		int[] aotMeta = new int[4];
		aotMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		aotMeta[2] = DfaTestHelpers.metaSlow(FlatLexerTable.FLAG_EOF_ERROR);
		aotMeta[3] = FlatLexerTable.FLAG_EOF_ERROR; // non-accepting -> walkWithLineBreaks returns negative!
		aotStart['s'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 2); // 1-char KIND_SLOW terminal
		aotStart['x'] = 3; // multi-char starting on 'x' -> '\n' -> non-accepting state 3 -> WALK_LINE_BREAK -> line 200!
		aotTrans[(3 << 7) | '\n'] = 3;
		FlatLexerTable aotTbl = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 3, 0,
			aotStart, null, charClass, 7, aotTrans, aotMeta, new long[8],
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		dfa.casFlatLexer(dfa.rawFlatLexer(), aotTbl);
		org.antlr.v4.runtime.Lexer dummyRecog = new org.antlr.v4.runtime.Lexer(org.antlr.v4.runtime.CharStreams.fromString("s")) {
			{ setInterpreter(sim); }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "D.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		assertEquals(Long.MIN_VALUE,
			DfaFlatSupport.scanAotSingleStringToken(dfa, dummyRecog, "s", 1, 0, 1));
		assertEquals(Long.MIN_VALUE,
			DfaFlatSupport.scanAotSingleStringToken(dfa, dummyRecog, "x\n", 2, 0, 1));
	}

	@Test
	public void testV2DecoderRemainingBranchesDfaFlatSupportAndCharChunkEndBounds() {
		// 1. StaticLexerDfaV2Decoder L59 (numModes < 0 via malformed 5-byte varint),
		//    L146 (fastHiddenLo != 0 with fastHiddenChannel = -1, 4, valid emitWord == 0, valid matching, mismatch),
		//    L469 & L506 (hdr < 0 in readRleBytes & readRleShorts via malformed 5-byte 0x80 varint).
		ATN v2Atn = createLexerAtn(1, 10);
		// L59: bad varint for numModes -> readUInt() returns -1 -> numModes < 0
		byte[] badModes = new byte[] { 0x41, 0x4C, 2, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80 };
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(v2Atn.modeToDFA[0], v2Atn, 0, badModes));

		// L146 cases: fastHiddenLo != 0L with channel=-1, channel=4, channel=1 & emitWord=0 (valid!),
		//             channel=1 & emitWord matching (valid!), channel=1 & emitWord mismatched (invalid!).
		int[][] hiddenCases = new int[][] {
			{ -1, 0, 0 },
			{ 4, 0, 0 },
			{ 1, 0, 1 },
			{ 1, ((1 + 1) << 2) | 1, 1 },
			{ 1, ((1 + 1) << 2) | 2, 0 },
		};
		for (int[] hc : hiddenCases) {
			ATN a = createLexerAtn(1, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(256);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 1);
			out.write(1); // present
			writeUInt(out, 1); writeUInt(out, 1);
			out.write(0);
			writeSInt(out, hc[0]); // fastHiddenChannel
			writeUInt(out, hc[1]); // fastHiddenEmitWord
			writeULong(out, 0L);
			writeULong(out, 1L << ' '); // fastHiddenLo != 0L
			writeUInt(out, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(out, 0); // ef2Count
			writeRleShortsRun(out, 128, 1);
			out.write(0); writeUInt(out, 1); writeUInt(out, 1);
			writeRleBytesRun(out, 128, 0);
			writeUInt(out, 1); writeRleShortsRun(out, 1, 0); writeRleShortsRun(out, 1, 0);
			out.write(0); // hasEf8
			FlatLexerTable decoded = StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a.modeToDFA[0], a, 0, out.toByteArray());
			if (hc[2] == 1) {
				assertNotNull("Expected valid V2 table for hiddenChannel=" + hc[0] + ", emitWord=" + hc[1], decoded);
			}
			else {
				assertNull("Expected rejection for hiddenChannel=" + hc[0] + ", emitWord=" + hc[1], decoded);
			}
		}

		// L506: hdr < 0 in readRleShorts (startTrans has 5 continuation bytes -> readUInt() == -1)
		{
			ATN a = createLexerAtn(1, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(128);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 1);
			out.write(1); writeUInt(out, 1); writeUInt(out, 1); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			writeUInt(out, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(out, 0);
			for (int k = 0; k < 5; k++) out.write(0x80); // hdr < 0 in readRleShorts
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a.modeToDFA[0], a, 0, out.toByteArray()));
		}
		// L469: hdr < 0 in readRleBytes (cClass has 5 continuation bytes -> readUInt() == -1)
		{
			ATN a = createLexerAtn(1, 10);
			ByteArrayOutputStream out = new ByteArrayOutputStream(128);
			out.write(0x41); out.write(0x4C); out.write(2);
			writeUInt(out, 1);
			out.write(1); writeUInt(out, 1); writeUInt(out, 1); out.write(0);
			writeSInt(out, -1); writeUInt(out, 0); writeULong(out, 0L); writeULong(out, 0L);
			writeUInt(out, DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR));
			writeUInt(out, 0);
			writeRleShortsRun(out, 128, 1);
			out.write(0); writeUInt(out, 1); writeUInt(out, 1);
			for (int k = 0; k < 5; k++) out.write(0x80); // hdr < 0 in readRleBytes
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a.modeToDFA[0], a, 0, out.toByteArray()));
		}

		// 2. DfaFlatSupport L36 (existing != null && !existing.isAot()), L119 (keepChannel > 0, pos < 0, limit > len),
		//    L180 (edge > 0 with '\n' / '\r'), L220 (KIND_SKIP !skipEligible & acceptPos == limit),
		//    L230-231 (KIND_CHANNEL keepChannel==0 & channel==0 vs channel!=0 at limit).
		ATN aotAtn = createLexerAtn(1, 10);
		DFA aotDfa = aotAtn.modeToDFA[0];
		LexerATNSimulator aotSim = new LexerATNSimulator(aotAtn);
		byte[] idCls = new byte[128];
		for (int i = 0; i < 128; i++) idCls[i] = (byte) i;
		short[] aotSt = new short[128];
		Arrays.fill(aotSt, FlatLexerTable.EDGE_ERROR);
		short[] aotTr = new short[8 << 7];
		Arrays.fill(aotTr, FlatLexerTable.EDGE_ERROR);
		int[] aotMeta = new int[8];
		aotMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		aotMeta[2] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		aotMeta[3] = DfaTestHelpers.metaChannel(2, 0, FlatLexerTable.FLAG_EOF_ERROR); // channel 0
		aotMeta[4] = DfaTestHelpers.metaChannel(3, 1, FlatLexerTable.FLAG_EOF_ERROR); // channel 1
		aotMeta[5] = DfaTestHelpers.metaPlain(4, FlatLexerTable.FLAG_EOF_ERROR);
		aotMeta[6] = DfaTestHelpers.metaSkip(0); // no FLAG_EOF_ERROR
		aotSt['%'] = 2; aotTr[(2 << 7) | 'x'] = 2;
		aotSt['$'] = 3; aotTr[(3 << 7) | 'x'] = 3;
		aotSt['#'] = 4; aotTr[(4 << 7) | 'x'] = 4;
		aotSt[';'] = (short) -(4 + 2);
		aotSt['\n'] = 5; // edge > 0 && t == '\n' -> WALK_LINE_BREAK
		aotSt['\r'] = 5; // edge > 0 && t == '\r' -> WALK_LINE_BREAK
		aotSt['~'] = 6; aotTr[(6 << 7) | 'x'] = 6;

		// Non-AOT existing table on tryAttachAotLexer (L36 existing != null && !existing.isAot())
		FlatLexerTable nonAotTbl = new FlatLexerTable(
			aotDfa, new DFAState(aotDfa, new org.antlr.v4.runtime.atn.ATNConfigSet()), 0, 7, 0,
			aotSt, null, idCls, 7, aotTr, aotMeta, new long[16],
			0L, false, false, 0L, -1, false, 0, (byte) 0);
		aotDfa.casFlatLexer(null, nonAotTbl);
		LexerMintermEdgeCache.registerAotLexerSource(aotAtn, "non-blob");
		assertNull(DfaFlatSupport.tryAttachAotLexer(aotDfa));

		FlatLexerTable aotTbl = new FlatLexerTable(
			aotDfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			aotSt, null, idCls, 7, aotTr, aotMeta, new long[16],
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		aotDfa.casFlatLexer(aotDfa.rawFlatLexer(), aotTbl);
		org.antlr.v4.runtime.Lexer dummy = new org.antlr.v4.runtime.Lexer(org.antlr.v4.runtime.CharStreams.fromString(";")) {
			{ setInterpreter(aotSim); }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return aotAtn; }
		};
		int fBoth = ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1; // keepChannel = 0
		int fHidOnly = (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		// L119 invalid bounds: keepChannel=1 (flagsAndKeep=2), pos=-1, limit > len
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, ";", 1, 0, 2));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, ";", 1, -1, fBoth));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, ";", 5, 0, fBoth));
		// L180: edge > 0 with '\n' and '\r'
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "\n;", 2, 0, fBoth) > 0L);
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "\r;", 2, 0, fBoth) > 0L);
		// L220: KIND_SKIP !skipEligible, and KIND_SKIP at acceptPos == limit
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "%x;", 3, 0, fHidOnly));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "%x", 2, 0, fBoth));
		// L230-231: KIND_CHANNEL keepChannel==0 matching channel==0 (emits!), and channel==1 at acceptPos==limit (returns MIN_VALUE!)
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "$x;", 3, 0, fBoth) > 0L);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, dummy, "#x", 2, 0, fBoth));

		// 3. FlatLexerCharChunkScanner L453 & L631: walked KIND_SKIP in non-final chunk (>1024 chars -> !isFinalChunk true)
		//    AND at final-chunk EOF WITH and WITHOUT FLAG_EOF_ERROR!
		long[] out = new long[256];
		StringBuilder longInput = new StringBuilder(1200);
		for (int i = 0; i < 1020; i++) longInput.append(';');
		longInput.append("%xx"); // crosses/sits near 1024 boundary (non-final chunk!)
		longInput.append(";");
		int hEager = (0 << 23) | (64 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1;
		int hLf = hEager | FlatLexerTable.CHUNK_LINE_FREE;
		aotSim.syncFastLinePos(1, 0);
		// Walked skip in non-final chunk (pos=1020, total len=1024 -> make len=2050 so first chunk is non-final!)
		StringBuilder nonFinalSkip = new StringBuilder(2050);
		nonFinalSkip.append("%xx");
		for (int i = 0; i < 2047; i++) nonFinalSkip.append(';');
		long rNfE = FlatLexerCharChunkScanner.scanPageCompressedExt(aotTbl, nonFinalSkip.toString(), out, 0, aotSim, hEager);
		assertEquals(64, (int) (rNfE & 0xFFFFL));
		long rNfL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(aotTbl, nonFinalSkip.toString(), out, 0, aotSim, hLf);
		assertEquals(64, (int) (rNfL & 0xFFFFL));
		// Final-chunk EOF on walked KIND_SKIP WITH eofErr=true (aotMeta[1] has FLAG_EOF_ERROR) and WITH eofErr=false!
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerCharChunkScanner.scanPageCompressedExt(aotTbl, "%xx", out, 0, aotSim, hEager) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_EOF,
			(int) ((FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(aotTbl, "%xx", out, 0, aotSim, hLf) >>> 16) & 0xFL));
		int[] noEofErrMeta = Arrays.copyOf(aotMeta, aotMeta.length);
		noEofErrMeta[1] = 0; // eofErr == false on start state while state 2 retains FLAG_EOF_ERROR
		FlatLexerTable noEofErrTbl = new FlatLexerTable(
			aotDfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			aotSt, null, idCls, 7, aotTr, noEofErrMeta, new long[16],
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noEofErrTbl, "%xx", out, 0, aotSim, hLf) >>> 16) & 0xFL));
	}
}
