/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link StaticLexerDfaV2Decoder}, {@link FlatLexerState},
 * {@link DfaFlatSupport}, {@link FlatLexerTableBuilder},
 * {@link FlatLexerCharChunkMultilineWalker}, {@link FlatLexerTableSupport},
 * {@link FlatLexerByteTableSupport}, {@link FlatLexerLineFreeScanner}, and
 * {@link FlatLexerByteLineFreeScanner}.
 */
public class TestCovDfaStaticV2AndScannerBranchesIter4 {

	private static ATN newLexerAtn(int modes, int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		atn.modeToDFA = new DFA[modes];
		for (int m = 0; m < modes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		atn.getFixedLiteral(1);
		return atn;
	}

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;

		SimpleLexer(ATN atn) {
			super(CharStreams.fromString(""));
			this.atn = atn;
			setInterpreter(new LexerATNSimulator(this, atn));
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "T" }; }
		@Override public String getGrammarFileName() { return "CovDfaV2.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	// =========================================================================
	// Minimal Format v2 encoder helpers for StaticLexerDfaV2Decoder testing
	// =========================================================================

	private static final class V2Buf {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();

		void raw(int b) { out.write(b & 0xFF); }

		void uInt(int v) {
			long u = v & 0xFFFFFFFFL;
			while ((u & ~0x7FL) != 0L) {
				out.write((int) ((u & 0x7FL) | 0x80L));
				u >>>= 7;
			}
			out.write((int) u);
		}

		void sInt(int v) {
			int zz = (v << 1) ^ (v >> 31);
			uInt(zz);
		}

		void uLong(long v) {
			while ((v & ~0x7FL) != 0L) {
				out.write((int) ((v & 0x7FL) | 0x80L));
				v >>>= 7;
			}
			out.write((int) v);
		}

		void rleBytesRun(int count, int val) {
			uInt((count - 1) << 1);
			raw(val);
		}

		void rleBytesLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) {
				raw(v);
			}
		}

		void rleShortsRun(int count, int val) {
			uInt((count - 1) << 1);
			sInt(val);
		}

		void rleShortsLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) {
				sInt(v);
			}
		}

		byte[] bytes() { return out.toByteArray(); }
	}

	private static void writeV2Header(V2Buf b, int numModes) {
		b.raw('A'); b.raw('L'); b.raw(2);
		b.uInt(numModes);
	}

	/** Writes a minimal valid v2 mode table prefix through selfMasks/ef2/startTrans/trans/ef8 with customizable mutations. */
	private static byte[] buildV2Blob(
		int numModes,
		int numNonTerm,
		int numStates,
		int flagsRaw,
		int fastHiddenCh,
		int fastHiddenEmit,
		long fastSkipLo,
		long fastHiddenLo,
		int[] stateMeta,
		long[] selfLo,
		long[] selfHi,
		int[] ef2States,
		long[] ef2Descs,
		int startFill,
		int useDirect,
		int classShift,
		int numClasses,
		boolean litClassBytes,
		int badClassVal,
		int numUniqueRows,
		int rowOffVal,
		int transFill,
		boolean litTransShorts,
		int hasEf8,
		int ef8Minterms,
		int ef8First,
		int ef8Delta,
		int ef8UniqueRows,
		int ef8RowOff,
		int ef8TransVal)
	{
		V2Buf b = new V2Buf();
		writeV2Header(b, numModes);
		b.raw(1); // mode 0 present
		b.uInt(numNonTerm);
		b.uInt(numStates);
		b.raw(flagsRaw);
		b.sInt(fastHiddenCh);
		b.uInt(fastHiddenEmit);
		b.uLong(fastSkipLo);
		b.uLong(fastHiddenLo);
		for (int s = 1; s <= numStates; s++) {
			b.uInt(stateMeta[s]);
		}
		for (int s = 1; s <= numNonTerm; s++) {
			if ((stateMeta[s] & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				b.uLong(selfLo[s]);
				b.uLong(selfHi[s]);
			}
		}
		b.uInt(ef2States.length);
		for (int i = 0; i < ef2States.length; i++) {
			b.uInt(ef2States[i]);
			b.uLong(ef2Descs[i]);
		}
		b.rleShortsRun(128, startFill);
		b.raw(useDirect);
		b.uInt(classShift);
		b.uInt(numClasses);
		if (litClassBytes) {
			int[] lit = new int[128];
			lit[0] = badClassVal;
			b.rleBytesLit(lit);
		}
		else {
			b.rleBytesRun(128, badClassVal);
		}
		b.uInt(numUniqueRows);
		b.rleShortsRun(numNonTerm, rowOffVal);
		int uniqueCells = numUniqueRows * numClasses;
		if (litTransShorts) {
			int[] lit = new int[uniqueCells];
			Arrays.fill(lit, transFill);
			b.rleShortsLit(lit);
		}
		else {
			b.rleShortsRun(uniqueCells, transFill);
		}
		b.raw(hasEf8);
		if (hasEf8 == 1) {
			b.uInt(ef8Minterms);
			b.uInt(ef8First);
			for (int k = 1; k < ef8Minterms; k++) {
				b.uInt(ef8Delta);
			}
			b.uInt(ef8UniqueRows);
			b.rleShortsRun(numNonTerm, ef8RowOff);
			b.rleShortsRun(ef8UniqueRows * ef8Minterms, ef8TransVal);
		}
		return b.bytes();
	}

	private static FlatLexerTable decodeFreshV2(int modes, int maxTok, byte[] blob) {
		ATN atn = newLexerAtn(modes, maxTok);
		return StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, blob);
	}

	// =========================================================================
	// 1. StaticLexerDfaV2Decoder exhaustive validation & decode branch matrix
	// =========================================================================

	@Test
	public void testStaticLexerDfaV2DecoderValidAndInvalidBranches() {
		int[] validMeta = new int[] { 0, FlatLexerTable.FLAG_EOF_ERROR,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR
				| (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1 };
		long[] zeroLo = new long[3];
		long[] zeroHi = new long[3];
		// Valid exclusion descriptor for state 2: stops on '"' and '\n','\r' (DESC_STOPS_ON_CRLF + DESC_CTRL_RANGE lowStopMax=1)
		long exclLoCtrl = (~((1L << '"') | (1L << 0) | (1L << 1) | (1L << '\n') | (1L << '\r')));
		long exclHi = ~0L;
		long validCtrlDesc = FlatLexerExclusionScanner.extractExclusionStops(exclLoCtrl, exclHi)
			| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF | FlatLexerExclusionScanner.DESC_NON_ASCII;
		assertTrue((validCtrlDesc & FlatLexerExclusionScanner.DESC_CTRL_RANGE) != 0L);

		long[] sLo = new long[] { 0L, 0L, exclLoCtrl };
		long[] sHi = new long[] { 0L, 0L, exclHi };

		// 1a. Valid compressed v2 table WITH literal class bytes, literal trans shorts, EF2 ctrlRange, AND EF8 sidecar!
		byte[] validBlob = buildV2Blob(
			1, 2, 2, 7, 1, (2 << 2) | 1, 1L << ' ', 1L << '\t',
			validMeta, sLo, sHi, new int[] { 2 }, new long[] { validCtrlDesc },
			2, 0, 1, 2, true, 0, 2, 0, 2, true,
			1, 2, 128, 64, 1, 0, 2);
		FlatLexerTable decodedOk = decodeFreshV2(1, 10, validBlob);
		assertNotNull(decodedOk);
		assertTrue(decodedOk.isAot());
		assertNotNull(LexerMintermEdgeCache.getNonAsciiSidecar(decodedOk.owner));

		// 1b. Valid direct v2 table (useDirect=1) with non-zero EF2 without ctrlRange (stops only on '"' + CRLF)!
		long exclLoPlain = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long validPlainDesc = FlatLexerExclusionScanner.extractExclusionStops(exclLoPlain, exclHi)
			| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		byte[] directBlob = buildV2Blob(
			1, 2, 2, 0, -1, 0, 0L, 0L,
			validMeta, new long[] { 0L, 0L, exclLoPlain }, sHi,
			new int[] { 2 }, new long[] { validPlainDesc },
			2, 1, 0, 1, false, 0, 1, 0, FlatLexerTable.EDGE_ERROR, false,
			0, 0, 0, 0, 0, 0, 0);
		FlatLexerTable decodedDirect = decodeFreshV2(1, 10, directBlob);
		assertNotNull(decodedDirect);
		assertNotNull(decodedDirect.directTrans);

		// 1c. Header / mode / trailing-byte rejections
		assertNull(decodeFreshV2(1, 10, new byte[] { 'A', 'L', 2 })); // truncated before numModes (line 59)
		assertNull(decodeFreshV2(1, 10, new byte[] { 'A', 'L', 2, 2 })); // numModes > actualModes
		assertNull(decodeFreshV2(1, 10, new byte[] { 'A', 'L', 2, 1 })); // truncated present byte
		assertNull(decodeFreshV2(1, 10, new byte[] { 'A', 'L', 2, 1, 2 })); // invalid present==2
		assertNull(decodeFreshV2(1, 10, new byte[] { 'A', 'L', 2, 1, 0, 0 })); // trailing byte
		// modeDfa == null check (line 74)
		ATN nullModeAtn = newLexerAtn(1, 10);
		nullModeAtn.modeToDFA[0] = null;
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(new DFA(nullModeAtn.modeToStartState.get(0), 0),
			nullModeAtn, 0, directBlob));

		// 1d. fastHiddenLo / fastHiddenChannel / fastHiddenEmitWord / flagsRaw / useDirect / classShift / numClasses / uniqueRows rejections
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 8, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // flagsRaw=8
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 1L << ' ', validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // fastHiddenChannel < 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, 4, 0, 0L, 1L << ' ', validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // fastHiddenChannel > 3
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, 1, (2 << 2) | 2, 0L, 1L << ' ', validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // emit channel mismatch
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, 1, 0x2000, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // fastHiddenEmitWord > 0xFFF
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 2, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // useDirect == 2
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 8, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // classShift > 7
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 0, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // numClasses == 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 2, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // numClasses > (1<<shift)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 1, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // RLE byte run >= maxExclusive
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, true, 1, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // RLE byte lit >= maxExclusive
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // numUniqueRows == 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 3, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // numUniqueRows > numNonTerm
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, -1, 0, false, 0, 0, 0, 0, 0, 0, 0))); // rowOff < 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 1, 0, false, 0, 0, 0, 0, 0, 0, 0))); // rowOff >= numUniqueRows
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 1, 0, 1, false, 0, 1, 0, 200, false, 0, 0, 0, 0, 0, 0, 0))); // direct edge > Byte.MAX_VALUE
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 1, 0, 1, false, 0, 1, 0, -200, false, 0, 0, 0, 0, 0, 0, 0))); // direct edge < Byte.MIN_VALUE
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 5, false, 0, 0, 0, 0, 0, 0, 0))); // trans edge > numNonTerm
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, -10, false, 0, 0, 0, 0, 0, 0, 0))); // trans neg tId > numStates
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 40000, false, 0, 0, 0, 0, 0, 0, 0))); // RLE short run > Short.MAX
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, -40000, true, 0, 0, 0, 0, 0, 0, 0))); // RLE short lit < Short.MIN
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 0, 0, 1, false, 0, 1, 0, 0, false, 2, 0, 0, 0, 0, 0, 0))); // hasEf8 == 2

		// useDirect == 1 with numStates = 127 (> 126) -> line 176!
		int[] bigMeta = new int[128];
		bigMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		for (int i = 2; i <= 127; i++) {
			bigMeta[i] = FlatLexerTable.FLAG_EOF_ERROR | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;
		}
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 127, 0, -1, 0, 0L, 0L, bigMeta, zeroLo, zeroHi,
			new int[0], new long[0], 0, 1, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0)));
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 127, 127, 0, -1, 0, 0L, 0L, bigMeta, new long[128], new long[128],
			new int[0], new long[0], 0, 1, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0)));

		// 1e. Self-masks & EF2 rejections (forbiddenLoMask, ef2Count, s<=prev, s>numNonTerm, all isValidEf2Descriptor branches!)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta,
			new long[] { 0L, 0L, 1L << '\n' }, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // forbidden '\n' in lo (line 305)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi,
			new int[] { 1, 2, 3 }, new long[] { 0L, 0L, 0L },
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // ef2Count > numNonTerm (line 325)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi,
			new int[] { 0 }, new long[] { validCtrlDesc },
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // s <= prevState (line 333)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi,
			new int[] { 3 }, new long[] { validCtrlDesc },
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // s > numNonTerm
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi,
			new int[] { 1 }, new long[] { validCtrlDesc },
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0))); // state 1 lacks FLAG_HAS_SELF_LOOP (line 440)
		long[] badDescs = new long[] {
			validCtrlDesc | (1L << 60), // unknown high bit (~ALLOWED_EF2_MASK)
			validCtrlDesc & ~7L, // stopCount == 0
			(validCtrlDesc & ~7L) | 5L, // stopCount == 5
			(validCtrlDesc & ~(0xFFL << FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT))
				| (99L << FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT), // lowStopMax > MAX_LOW_STOP_MAX
			validPlainDesc | (1L << FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT), // !ctrlRange && lowStopMax != 0
			(validPlainDesc & ~(0xFFL << 8)) | (128L << 8), // stop byte >= 128
			validPlainDesc & ~FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF, // DESC_STOPS_ON_CRLF mismatch
			validPlainDesc ^ (1L << 8) // expectedBase != actualBase
		};
		for (long badDesc : badDescs) {
			assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta,
				new long[] { 0L, 0L, exclLoPlain }, sHi, new int[] { 2 }, new long[] { badDesc },
				0, 0, 0, 1, false, 0, 1, 0, 0, false, 0, 0, 0, 0, 0, 0, 0)));
		}

		// 1f. EF8 rejections (numMinterms 0 / 129, first != 128, delta 0 / overflow, uniqueRows 0 / >numNonTerm, rowOff <0 / >=unique, invalid trans edge)
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 0, 128, 1, 1, 0, 0))); // ef8Minterms == 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 129, 128, 1, 1, 0, 0))); // ef8Minterms > 128
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 129, 1, 1, 0, 0))); // first != 128
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 2, 128, 0, 1, 0, 0))); // delta == 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 2, 128, Character.MAX_CODE_POINT, 1, 0, 0))); // delta overflow
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 128, 1, 0, 0, 0))); // ef8UniqueRows == 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 128, 1, 3, 0, 0))); // ef8UniqueRows > numNonTerm
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 128, 1, 1, -1, 0))); // ef8RowOff < 0
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 128, 1, 1, 1, 0))); // ef8RowOff >= ef8UniqueRows
		assertNull(decodeFreshV2(1, 10, buildV2Blob(1, 2, 2, 0, -1, 0, 0L, 0L, validMeta, sLo, sHi, new int[0], new long[0],
			0, 0, 0, 1, false, 0, 1, 0, 0, false, 1, 1, 128, 1, 1, 0, 5))); // ef8HiTrans invalid edge

		// 1g. Truncation sweep at every prefix of validBlob + RLE count overflow -> covers all dec.pos > buf.length checks!
		for (int cut = 4; cut < validBlob.length; cut += 3) {
			assertNull(decodeFreshV2(1, 10, Arrays.copyOf(validBlob, cut)));
		}
		// RLE count > len - i on readRleBytes & readRleShorts
		V2Buf badRle = new V2Buf();
		writeV2Header(badRle, 1);
		badRle.raw(1); badRle.uInt(2); badRle.uInt(2); badRle.raw(0);
		badRle.sInt(-1); badRle.uInt(0); badRle.uLong(0L); badRle.uLong(0L);
		badRle.uInt(validMeta[1]); badRle.uInt(validMeta[2]);
		badRle.uLong(0L); badRle.uLong(0L);
		badRle.uInt(0); // ef2Count=0
		badRle.rleShortsRun(129, 0); // count=129 > len=128!
		assertNull(decodeFreshV2(1, 10, badRle.bytes()));
	}

	// =========================================================================
	// 2. FlatLexerState, DfaFlatSupport, FlatLexerTableBuilder branches
	// =========================================================================

	@Test
	public void testFlatLexerStateAndDfaFlatSupportBranches() {
		ATN atn = newLexerAtn(1, 16);
		DFA dfa = atn.modeToDFA[0];
		FlatLexerState fs = dfa.rawFlatState();
		assertNotNull(fs);

		// armProbing twice -> second call hits missesAndRebuilds < 0 (line 162!)
		fs.armProbing();
		fs.armProbing();
		// resetAfterInvalidate saturating REBUILD_MASK + negative curStates + > STATE_MASK
		fs.resetAfterInvalidate(-5);
		for (int i = 0; i < 12; i++) {
			fs.resetAfterInvalidate(20000);
		}
		// advanceStability: curStates <= 1, > STATE_MASK, tokensHint <= 0, clearEpoch > 0, epochEdges > 128
		assertFalse(fs.advanceStability(1, 10));
		assertFalse(fs.advanceStability(20000, 0, 1));
		for (int i = 0; i < 140; i++) {
			fs.noteAsciiEdge();
		}
		assertFalse(fs.advanceStability(20000, 0, 1)); // tick changed
		assertFalse(fs.advanceStability(20000, 0, 1)); // credits 1 (< threshold)
		assertFalse(fs.advanceStability(20000, 10, 0)); // epoch 0 with shift > 0

		// recordMissAndShouldInvalidate saturation (lines 330, 339, 341, 342) + recordMiss fast-return (line 448)
		fs.resetForClear();
		short[] stArr = new short[128];
		Arrays.fill(stArr, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[] { 0, FlatLexerTable.FLAG_EOF_ERROR,
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT) };
		long[] sm = new long[] { 0L, 0L, 0L, 0L, 0L, 1L << ('a' - 64) };
		FlatLexerTable dummyTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, dfa.getClearEpoch(), 100, fs.edgeTick,
			stArr, null, new byte[128], 0, new short[4], meta, sm,
			0L, false, false, 0L, -1, false, 0, (byte) 0);
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; i++) {
			fs.recordMiss(dfa, dummyTbl);
		}
		// Now saturated (cur == missThreshold); bump edgeTick so slow path invalidates!
		fs.armProbing();
		fs.noteAsciiEdge();
		assertTrue(fs.recordMissAndShouldInvalidate(dfa, 100, dummyTbl.buildEdgeTick));

		// buildAndPublish: existing marker (startState == null -> returns null!) and existing same ds0 (returns existing!)
		BasicState b0 = new BasicState(); atn.addState(b0);
		ATNConfigSet cfg0 = new ATNConfigSet();
		cfg0.add(ATNConfig.create(b0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState ds0 = dfa.addState(new DFAState(dfa, cfg0.clone(true)));
		ds0.markStaticLexerStart();
		dfa.s0.set(ds0);
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(dfa.getClearEpoch());
		assertTrue(dfa.casFlatLexer(null, marker));
		assertNull(fs.buildAndPublish(dfa, ds0)); // hits existing.startState == null (line 394!)
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(dfa, ds0, 10)); // hits tbl.startState == null (line 75!)
		assertTrue(dfa.casFlatLexer(marker, null));

		// DfaFlatSupport.tryAttachAotLexer: detached DFA -> resolveMode(dfa) < 0 (line 50!)
		LexerMintermEdgeCache.registerAotLexerSource(atn, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "QUwCAA=="; }
		});
		TokensStartState detachedTs = new TokensStartState();
		detachedTs.atn = atn;
		DFA detachedDfa = new DFA(detachedTs, 0);
		assertNull(DfaFlatSupport.tryAttachAotLexer(detachedDfa));

		// DfaFlatSupport.scanAotSingleStringToken comprehensive branch sweep!
		SimpleLexer lex = new SimpleLexer(atn);
		short[] aotStart = new short[128];
		Arrays.fill(aotStart, FlatLexerTable.EDGE_ERROR);
		// Separate non-sealed state 8 (no FLAG_SEALED_EXIT) for 'm' -> 'a'* -> '\n' -> state 7 (type 6) via walkWithLineBreaks!
		int[] aotMeta = new int[9];
		aotMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		aotMeta[2] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT);
		aotMeta[3] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 2;
		aotMeta[4] = (1 << FlatLexerTable.META_CHANNEL_SHIFT) | (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 3;
		aotMeta[5] = DfaTestHelpers.metaPlain(4, FlatLexerTable.FLAG_EOF_ERROR
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT);
		aotMeta[6] = (FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 5;
		aotMeta[7] = DfaTestHelpers.metaPlain(6, FlatLexerTable.FLAG_EOF_ERROR);
		aotMeta[8] = FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP;
		long[] aotSm = new long[18];
		aotSm[(2 << 1) | 1] = 1L << ('a' - 64);
		aotSm[(5 << 1) | 1] = 1L << ('k' - 64);
		aotSm[(8 << 1) | 1] = 1L << ('a' - 64);
		byte[] aotCc = new byte[128];
		for (int c = 0; c < 128; c++) aotCc[c] = (byte) c;
		short[] aotComp = new short[9 << 7];
		Arrays.fill(aotComp, FlatLexerTable.EDGE_ERROR);
		aotComp[(8 << 7) | '\n'] = (short) -(7 + 1); // triggers walkWithLineBreaks when walked!
		aotStart[';'] = (short) -(1 + 2); // horizontal plain 1-char
		aotStart['\n'] = (short) -(1 + FlatLexerTable.START_PLAIN_LF_BASE); // LF plain 1-char
		aotStart['a'] = (short) (2 + FlatLexerTable.START_SELF_LOOP_BASE); // sealed self-loop plain
		aotStart['k'] = (short) (5 + FlatLexerTable.START_SELF_LOOP_BASE); // sealed self-loop keyword
		aotStart['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 3); // 1-char skip on CR
		aotStart['h'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 4); // 1-char channel 1
		aotStart['s'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 6); // 1-char KIND_SLOW
		aotStart['m'] = 8; // non-sealed entry -> walkCompressed -> hits '\n' -> walkWithLineBreaks!

		FlatLexerTable aotTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 8, 0,
			aotStart, null, aotCc, 7, aotComp, aotMeta, aotSm,
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		assertTrue(dfa.casFlatLexer(dfa.rawFlatLexer(), aotTbl));
		int fSkipHidKeepAll = (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12); // keepChannel = -1
		int fSkipHidKeepDef = fSkipHidKeepAll | 1; // keepChannel = 0

		// Invalid bounds / non-ASCII
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "a", 1, 0, 5)); // keepChannel > 0
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "a", 1, -1, fSkipHidKeepDef));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "a", 0, 0, fSkipHidKeepDef));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\u00E9", 1, 0, fSkipHidKeepDef));
		// 1-char plain horizontal & LF
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(dfa, lex, ";", 1, 0, fSkipHidKeepDef) > 0L);
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\n", 1, 0, fSkipHidKeepDef) > 0L);
		// Sealed self-loop stopping on non-ASCII -> Long.MIN_VALUE; plain self-loop -> accept
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa\u00E9", 3, 0, fSkipHidKeepDef));
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa;", 3, 0, fSkipHidKeepDef) > 0L);
		// Skip CR followed by ';' (ld=1 skip loop!), and CR at EOF -> Long.MIN_VALUE
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\r;", 2, 0, fSkipHidKeepDef) > 0L);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\r", 1, 0, fSkipHidKeepDef));
		// Channel 1: keepChannel=-1 emits ch=1; keepChannel=0 skips when more input, returns MIN_VALUE at EOF; hiddenEligible=false -> MIN_VALUE
		long rHidEmit = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "h;", 2, 0, fSkipHidKeepAll);
		assertEquals(1, (int) (rHidEmit & 0xFFFFL));
		long rHidSkip = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "h;", 2, 0, fSkipHidKeepDef);
		assertEquals(1, (int) ((rHidSkip >>> 16) & 0xFFFFL)); // emitted ';' type 1
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "h", 1, 0, fSkipHidKeepDef));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "h;", 2, 0, 1));
		// KIND_SLOW -> MIN_VALUE; multiline walkWithLineBreaks via 'm' + 'a' + '\n' -> type 6!
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "s", 1, 0, fSkipHidKeepDef));
		long rMl = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "ma\n", 3, 0, fSkipHidKeepDef);
		assertEquals(6, (int) ((rMl >>> 16) & 0xFFFFL));
		// Keyword table missing (KIND_PLAIN_KEYWORD sets TFLAG_HAS_KEYWORDS with no registered keyword table -> line 143!)
		int[] kwMissMeta = Arrays.copyOf(aotMeta, aotMeta.length);
		kwMissMeta[5] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | 4;
		FlatLexerTable kwMissTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 8, 0,
			aotStart, null, aotCc, 7, aotComp, kwMissMeta, aotSm,
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		assertTrue(dfa.casFlatLexer(aotTbl, kwMissTbl));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "kk;", 3, 0, fSkipHidKeepDef));
	}

	@Test
	public void testFlatLexerTableBuilderStaticEofClassifyAndStartDispatchBranches() {
		ATN atn = newLexerAtn(1, 2000);
		TokensStartState ts = atn.modeToStartState.get(0);
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		for (int i = 0; i < 4; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = stop;
			ts.addTransition(new EpsilonTransition(rs));
		}
		DFA dfa = atn.modeToDFA[0];
		BasicState bs0 = new BasicState(); atn.addState(bs0);
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(bs0, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa.addState(new DFAState(dfa, s0Cfg.clone(true)));
		s0.markStaticLexerStart();
		dfa.s0.set(s0);

		// State with PredicateTransition -> isStaticEofError returns false (line 611!)
		BasicState bsPred = new BasicState(); atn.addState(bsPred);
		bsPred.addTransition(new PredicateTransition(atn.ruleToStopState[0], 0, 0, false));
		ATNConfigSet predCfg = new ATNConfigSet();
		predCfg.add(ATNConfig.create(bsPred, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sPred = dfa.addState(new DFAState(dfa, predCfg.clone(true)));
		sPred.setAcceptState(new AcceptStateInfo(1));
		s0.setTarget('p', sPred);

		// 1-char '\n' plain terminal -> START_PLAIN_LF_BASE; 1-char '\r' plain terminal -> TERM_NON_PLAIN_BASE
		// Mark sLf and sCr as true terminals (RuleStopState config only -> no outgoing transitions -> isTerminal() == true!)
		ATNConfigSet lfCfg = new ATNConfigSet(); lfCfg.add(ATNConfig.create(atn.ruleToStopState[1], 1, PredictionContext.EMPTY_LOCAL));
		DFAState sLf = dfa.addState(new DFAState(dfa, lfCfg.clone(true)));
		sLf.setAcceptState(new AcceptStateInfo(2));
		s0.setTarget('\n', sLf);

		ATNConfigSet crCfg = new ATNConfigSet(); crCfg.add(ATNConfig.create(atn.ruleToStopState[2], 1, PredictionContext.EMPTY_LOCAL));
		DFAState sCr = dfa.addState(new DFAState(dfa, crCfg.clone(true)));
		sCr.setAcceptState(new AcceptStateInfo(3));
		s0.setTarget('\r', sCr);

		// classifyAcceptState branches: channel > 255 (KIND_SLOW), 2 actions (KIND_SLOW), pred > MAX_COMPACT_PLAIN_TYPE (KIND_SLOW), skip, valid channel
		BasicState b1 = new BasicState(); atn.addState(b1);
		ATNConfigSet c1 = new ATNConfigSet(); c1.add(ATNConfig.create(b1, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sBigCh = dfa.addState(new DFAState(dfa, c1.clone(true)));
		sBigCh.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(300) })));
		s0.setTarget('c', sBigCh);

		BasicState b2 = new BasicState(); atn.addState(b2);
		ATNConfigSet c2 = new ATNConfigSet(); c2.add(ATNConfig.create(b2, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sTwoAct = dfa.addState(new DFAState(dfa, c2.clone(true)));
		sTwoAct.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE, new LexerCustomAction(0, 0) })));
		s0.setTarget('d', sTwoAct);

		BasicState b3 = new BasicState(); atn.addState(b3);
		ATNConfigSet c3 = new ATNConfigSet(); c3.add(ATNConfig.create(b3, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sBigType = dfa.addState(new DFAState(dfa, c3.clone(true)));
		sBigType.setAcceptState(new AcceptStateInfo(FlatLexerTableBuilder.MAX_COMPACT_PLAIN_TYPE + 5));
		s0.setTarget('e', sBigType);

		// Sealed self-loop with '\r' transition to ERROR vs non-ERROR, and LF/CR self-loop (line 440 branches!)
		BasicState b4 = new BasicState(); atn.addState(b4);
		b4.addTransition(new AtomTransition(b4, 'x'));
		ATNConfigSet c4 = new ATNConfigSet(); c4.add(ATNConfig.create(b4, 1, PredictionContext.EMPTY_LOCAL));
		DFAState sLoop = dfa.addState(new DFAState(dfa, c4.clone(true)));
		sLoop.setAcceptState(new AcceptStateInfo(4));
		sLoop.setTarget('x', sLoop);
		sLoop.setTarget('\n', sLoop);
		sLoop.setTarget('\r', sLoop);
		s0.setTarget('x', sLoop);

		FlatLexerTable built = FlatLexerTableBuilder.build(dfa, s0, dfa.getClearEpoch(), 0);
		assertNotNull(built);
		assertEquals((short) -(2 + FlatLexerTable.START_PLAIN_LF_BASE), built.startTrans['\n']);
		assertTrue(built.startTrans['\r'] < FlatLexerTable.START_PLAIN_MIN);
	}

	// =========================================================================
	// 3. FlatLexerCharChunkMultilineWalker, FlatLexerTableSupport,
	//    FlatLexerByteTableSupport, and LineFree scanner branch sweeps
	// =========================================================================

	@Test
	public void testMultilineWalkerTableSupportAndByteTableSupportBranches() {
		ATN atn = newLexerAtn(1, 20);
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[64];

		// 3a. FlatLexerCharChunkMultilineWalker.scanExclMultilineChars all branches!
		final int exclFlagCrLoop = 1;
		final int exclFlagLastWindow = 2;
		final long exclResultRefill = 1L << 40;
		long descNoNonAscii = FlatLexerExclusionScanner.extractExclusionStops(~(1L << '"'), ~0L);
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("abc".toCharArray(), 0, 3, descNoNonAscii,
			exclFlagCrLoop));
		long desc1 = descNoNonAscii | FlatLexerExclusionScanner.DESC_NON_ASCII;
		// stopCount == 1, crLoop == false -> -2L
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("abc".toCharArray(), 0, 3, desc1, 0));
		// stopCount == 1, crLoop == true: '\r\n' inside window, standalone '\r' inside window, '\r' at end !lastWindow (REFILL), '\r' at end lastWindow
		long rCrlf = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("a\r\nb\rc\"d".toCharArray(), 0, 8, desc1,
			exclFlagCrLoop | exclFlagLastWindow);
		assertEquals(6, (int) (rCrlf & 0x1FFFL));
		assertEquals(2, (int) ((rCrlf >>> 26) & 0x3FFFL));
		long rTrailCrNotLast = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("ab\r".toCharArray(), 0, 3, desc1,
			exclFlagCrLoop);
		assertEquals(2, (int) (rTrailCrNotLast & 0x1FFFL));
		assertTrue((rTrailCrNotLast & exclResultRefill) != 0L);
		long rTrailCrLast = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("ab\r".toCharArray(), 0, 3, desc1,
			exclFlagCrLoop | exclFlagLastWindow);
		assertEquals(1, (int) ((rTrailCrLast >>> 26) & 0x3FFFL));
		// stopCount == 2 && !crLoop && a == '\r' (stopChar = '"'): stops on '\r', counts '\n', stops on '"'
		long desc2 = FlatLexerExclusionScanner.extractExclusionStops(~((1L << '\r') | (1L << '"')), ~0L)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		long rStopCr = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars("a\nb\rc".toCharArray(), 0, 5, desc2,
			exclFlagLastWindow);
		assertEquals(3, (int) (rStopCr & 0x1FFFL));
		assertEquals(1, (int) ((rStopCr >>> 26) & 0x3FFFL));

		// 3b. FlatLexerCharChunkMultilineWalker.finishLineBreakToken: KIND_PLAIN_KEYWORD with null kwTable (line 350!)
		//     + eager STOP_OVERFLOW (len >= 256) + non-plain skip/channel!
		short[] st = new short[128];
		Arrays.fill(st, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[8];
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[3] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT);
		meta[4] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 3;
		meta[5] = (1 << FlatLexerTable.META_CHANNEL_SHIFT) | (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 4;
		meta[6] = (5 << FlatLexerTable.META_CHANNEL_SHIFT) | (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 5;
		meta[7] = (FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 6;
		long[] sm = new long[16];
		sm[(3 << 1) | 1] = 1L << ('z' - 64);
		byte[] cc = new byte[128];
		for (int c = 0; c < 128; c++) cc[c] = (byte) c;
		short[] comp = new short[8 << 7];
		Arrays.fill(comp, FlatLexerTable.EDGE_ERROR);
		st[';'] = (short) -(2 + 2);
		st['\n'] = (short) -(2 + FlatLexerTable.START_PLAIN_LF_BASE);
		st['z'] = 3;
		st['h'] = 5;
		st['b'] = 6;
		st['k'] = 4;
		st['w'] = (short) (3 + FlatLexerTable.START_SELF_LOOP_BASE);
		FlatLexerTable tbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			st, null, cc, 7, comp, meta, sm,
			(1L << ' ') | (1L << '\t') | (1L << '\n'), false, false,
			(1L << ' ') | (1L << '\t') | (1L << '\n'), 1, false, ((4 + 1) << 2) | 1, (byte) 0);
		int[] kwMeta = Arrays.copyOf(meta, meta.length);
		kwMeta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR | 1;
		FlatLexerTable kwTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			st, null, cc, 7, comp, kwMeta, sm,
			0L, false, false, 0L, -1, false, 0, (byte) 0);
		sim.syncFastLinePos(1, 0);
		long mlKw = (5L << 13) | 2L;
		long resKwNull = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "hello", out, sim, 1L, mlKw);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((resKwNull >>> 16) & 0xFL));
		// Overflow len=300 on eager mode
		StringBuilder s300 = new StringBuilder(300);
		for (int i = 0; i < 300; i++) s300.append('a');
		long resOvf = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(tbl, s300.toString(), out, sim, 1L, (300L << 13) | 3L);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((resOvf >>> 16) & 0xFL));
		// Non-plain skip in finishLineBreakToken -> returns wrote=0
		int skipParams = (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1;
		long resSkip = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(tbl, "ab;c", out, sim, skipParams, (2L << 13) | 4L);
		assertEquals(0, (int) (resSkip & 1L));
		assertEquals(2, (int) (resSkip >>> 32));

		// 3c. FlatLexerTableSupport.packNonPlain all branch combinations (lines 46..85)
		int pLineFree = FlatLexerTable.CHUNK_LINE_FREE | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		// KIND_SKIP: ineligible, zero-len, at-EOF eager (fail), at-EOF lineFree with allowEofSkip (0), at-EOF lineFree without allowEofSkip (fail)
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[4], 1, (2L << 32), 10, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[4], skipParams, 0L, 10, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[4], skipParams, (10L << 32), 10 | Integer.MIN_VALUE, 1L << 32));
		assertEquals(0, FlatLexerTableSupport.packNonPlain(out, meta[4], pLineFree, (10L << 32), 10 | Integer.MIN_VALUE, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[4], pLineFree, (10L << 32), 10, 1L << 32));
		// KIND_CHANNEL: hiddenEligible=false, ch!=keepChannel (skip/EOF), ch>3 overflow in lineFree & eager, KIND_SLOW
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[5], 1, (2L << 32), 10, 1L << 32));
		assertEquals(0, FlatLexerTableSupport.packNonPlain(out, meta[5], pLineFree, (2L << 32), 10, 1L << 32));
		assertEquals(0, FlatLexerTableSupport.packNonPlain(out, meta[5], pLineFree, (10L << 32), 10 | Integer.MIN_VALUE, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[5], pLineFree, (10L << 32), 10, 1L << 32));
		int pKeepAllLf = FlatLexerTable.CHUNK_LINE_FREE | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12);
		assertEquals(-FlatLexerTable.STOP_OVERFLOW, FlatLexerTableSupport.packNonPlain(out, meta[6], pKeepAllLf, (2L << 32), 10, 1L << 32));
		assertEquals(1, FlatLexerTableSupport.packNonPlain(out, meta[5], pKeepAllLf, (2L << 32), 10, 1L << 32));
		int pKeepAllEager = FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12;
		assertEquals(-FlatLexerTable.STOP_OVERFLOW, FlatLexerTableSupport.packNonPlain(out, meta[6], pKeepAllEager, (2L << 32), 10, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(out, meta[7], pKeepAllEager, (2L << 32), 10, 1L << 32));

		// 3d. FlatLexerTableSupport.scanChunkCompressedEmitHidden & FlatLexerByteTableSupport.scanChunkGeneral sweeps!
		// Pure hidden-emit table (fastSkipLo = 0L, fastHiddenLo != 0L, keepChannel = -1) activates scanChunkCompressedEmitHidden!
		FlatLexerTable hidTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			st, null, cc, 7, comp, meta, sm,
			0L, false, false,
			(1L << ' ') | (1L << '\t') | (1L << '\n'), 1, false, ((4 + 1) << 2) | 1, (byte) 0);
		int hidParams = (0 << 23) | (32 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12); // keepChannel=-1
		String hidInput = " ;  \n;zz;h;k;ww;\u00E9";
		sim.syncFastLinePos(1, 0);
		long rHidStr = hidTbl.scanPage(hidInput, out, 0, sim, hidParams);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rHidStr >>> 16) & 0xFL));
		assertTrue((int) (rHidStr & 0xFFFFL) >= 5);

		// ByteTableSupport: emitHidden mode (keepChannel=-1) + skip ext mode (keepChannel=0) + non-ASCII stop after self-loop!
		byte[] hidBytes = hidInput.getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rByteHid = FlatLexerByteScanner.scanPage(hidTbl, hidBytes, ((long) hidBytes.length) << 32, out, sim, hidParams);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rByteHid >>> 16) & 0xFL));
		assertTrue((int) (rByteHid & 0xFFFFL) >= 5);

		int skipKeepDef = (0 << 23) | (32 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		byte[] skipBytes = " ;  \n;h;k;ww\u00E9".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rByteSkip = FlatLexerByteScanner.scanPage(tbl, skipBytes, ((long) skipBytes.length) << 32, out, sim, skipKeepDef);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rByteSkip >>> 16) & 0xFL));
		assertTrue((int) (rByteSkip & 0xFFFFL) >= 2);

		// Also scanChunkGeneral with spaceTabOnly = true hitting EOF inside skipSpaceTab!
		FlatLexerTable spTabTbl = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, 7, 0,
			st, null, cc, 7, comp, meta, sm,
			(1L << ' ') | (1L << '\t'), true, true, 0L, -1, false, 0, (byte) 0);
		byte[] trailingWs = " ;  ".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rSpEof = FlatLexerByteScanner.scanPage(spTabTbl, trailingWs, ((long) trailingWs.length) << 32, out, sim, skipKeepDef);
		assertEquals(1, (int) (rSpEof & 0xFFFFL));

		// Line-free hidden emit + space-tab skip + non-ASCII miss on both String and byte[] line-free scanners!
		long rLfHidStr = FlatLexerLineFreeScanner.scanPage(hidTbl, hidInput, out, 0, sim, hidParams);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rLfHidStr >>> 16) & 0xFL));
		long rLfHidByte = FlatLexerByteLineFreeScanner.scanPage(hidTbl, hidBytes, ((long) hidBytes.length) << 32, out, sim, hidParams);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rLfHidByte >>> 16) & 0xFL));
		long rLfSkipByte = FlatLexerByteLineFreeScanner.scanPage(tbl, skipBytes, ((long) skipBytes.length) << 32, out, sim, skipKeepDef);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rLfSkipByte >>> 16) & 0xFL));
	}
}
