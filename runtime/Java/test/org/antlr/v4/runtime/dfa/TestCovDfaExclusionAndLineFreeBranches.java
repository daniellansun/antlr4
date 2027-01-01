/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral line and branch coverage tests for {@link FlatLexerExclusionScanner},
 * {@link FlatLexerByteLineFreeScanner}, {@link FlatLexerByteTableSupport},
 * and {@link FlatLexerLineFreeScanner}.
 */
public class TestCovDfaExclusionAndLineFreeBranches {

	private static final int TOK_ID = 15;
	private static final int TOK_SEMI = 16;
	private static final int TOK_NL = 17;
	private static final int TOK_OP = 18;
	private static final int TOK_HID = 19;
	private static final int TOK_STR = 20;

	// =========================================================================
	// FlatLexerExclusionScanner
	// =========================================================================

	@Test
	public void testExclusionStopExtractionAndTaggingAllBranches() {
		// 1. All 128 ASCII chars in self-loop -> 0 stops -> returns 0L (line 122-123).
		assertEquals(0L, FlatLexerExclusionScanner.extractExclusionStops(~0L, ~0L));

		// 2. Single stop in low ASCII (no ctrl range, bit 0 set).
		long d1Lo = FlatLexerExclusionScanner.extractExclusionStops(~(1L << '"'), ~0L);
		assertEquals(1, (int) (d1Lo & 7L));
		assertEquals('"', (int) ((d1Lo >>> 8) & 0xFFL));
		assertEquals(0L, d1Lo & FlatLexerExclusionScanner.DESC_CTRL_RANGE);

		// 3. Single stop at bit 0 (runLen == 1 -> NOT a ctrl range; stays regular stop 0).
		long dBit0 = FlatLexerExclusionScanner.extractExclusionStops(~1L, ~0L);
		assertEquals(1, (int) (dBit0 & 7L));
		assertEquals(0, (int) ((dBit0 >>> 8) & 0xFFL));
		assertEquals(0L, dBit0 & FlatLexerExclusionScanner.DESC_CTRL_RANGE);

		// 4. Control range ONLY (0..31 clear, all 32..127 set): remCount == 0 && runLen >= 2!
		//    Splits top byte 31 out of lowStopMax (30) into explicit stop a=31 (lines 139..141!).
		long dCtrlOnly = FlatLexerExclusionScanner.extractExclusionStops(~0xFFFFFFFFL, ~0L);
		assertTrue((dCtrlOnly & FlatLexerExclusionScanner.DESC_CTRL_RANGE) != 0L);
		assertEquals(1, (int) (dCtrlOnly & 7L));
		assertEquals(31, (int) ((dCtrlOnly >>> 8) & 0xFFL));
		assertEquals(30, (int) ((dCtrlOnly >>> FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT) & 0xFFL));

		// 5. Run of > 33 cleared low bits (e.g. 0..35 clear -> clamped to runLen=33 -> 0..32 ctrl + 33,34,35 stops!).
		long mask0to35 = (1L << 36) - 1L;
		long dClamp = FlatLexerExclusionScanner.extractExclusionStops(~mask0to35, ~0L);
		assertTrue((dClamp & FlatLexerExclusionScanner.DESC_CTRL_RANGE) != 0L);
		assertEquals(3, (int) (dClamp & 7L));
		assertEquals(32, (int) ((dClamp >>> FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT) & 0xFFL));
		assertEquals(33, (int) ((dClamp >>> 8) & 0xFFL));
		assertEquals(34, (int) ((dClamp >>> 16) & 0xFFL));
		assertEquals(35, (int) ((dClamp >>> 24) & 0xFFL));

		// 6. > 4 remaining stops -> rejected (returns 0L).
		long fiveStops = ~((1L << 'a' - 64) | (1L << 'b' - 64) | (1L << 'c' - 64) | (1L << 'd' - 64) | (1L << 'e' - 64));
		assertEquals(0L, FlatLexerExclusionScanner.extractExclusionStops(~0L, fiveStops));

		// 7. 4 stops split across lo and hi (hits k==0,1,2,3 in BOTH remLo and remHi loops, including reconstructHi!).
		long fourLo = ~((1L << '\n') | (1L << '\r') | (1L << '"') | (1L << '\''));
		long d4Lo = FlatLexerExclusionScanner.extractExclusionStops(fourLo, ~0L);
		assertEquals(4, (int) (d4Lo & 7L));
		assertEquals(~0L, FlatLexerExclusionScanner.reconstructHi(d4Lo));

		long fourHi = ~((1L << ('A' - 64)) | (1L << ('B' - 64)) | (1L << ('\\' - 64)) | (1L << ('z' - 64)));
		long d4Hi = FlatLexerExclusionScanner.extractExclusionStops(~0L, fourHi);
		assertEquals(4, (int) (d4Hi & 7L));
		assertEquals(fourHi, FlatLexerExclusionScanner.reconstructHi(d4Hi));

		// Mixed 1 lo + 3 hi stops -> hits k=0 in remLo and k=1,2,3 in remHi!
		long mixLo = ~(1L << '"');
		long mixHi = ~((1L << ('\\' - 64)) | (1L << ('`' - 64)) | (1L << ('~' - 64)));
		long dMix = FlatLexerExclusionScanner.extractExclusionStops(mixLo, mixHi);
		assertEquals(4, (int) (dMix & 7L));
		assertEquals(mixHi, FlatLexerExclusionScanner.reconstructHi(dMix));

		// 8. proveNonAsciiSelfLoops and tagExclusionStates edge cases:
		//    - state without FLAG_HAS_SELF_LOOP
		//    - state with extractExclusionStops == 0L
		//    - null DFAState slot in nonTermStates
		//    - lfLoop / crLoop combinations for DESC_STOPS_ON_CRLF
		ATN atn = new ATN(ATNType.LEXER, 5);
		TokensStartState ts = new TokensStartState();
		ts.atn = atn;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		DFA dfa = new DFA(ts, 0);
		atn.modeToDFA = new DFA[] { dfa };
		DFAState[] nonTerm = new DFAState[5]; // 1..4; slot 3 intentionally null!
		int[] meta = new int[5];
		long[] sm = new long[10];

		// State 1: no self loop
		meta[1] = DfaTestHelpers.metaPlain(1, 0);
		// State 2: self loop with all 128 bits set -> extractExclusionStops == 0L
		meta[2] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP);
		sm[2 << 1] = ~((1L << '\n') | (1L << '\r'));
		sm[(2 << 1) | 1] = ~0L;
		// State 3: valid exclusion stops with lfLoop=true, crLoop=false, nonTerm[3] == null!
		meta[3] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP);
		sm[3 << 1] = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		sm[(3 << 1) | 1] = ~0L;
		// State 4: valid exclusion stops with lfLoop=false, crLoop=true, nonTerm[4] != null (not proven non-ASCII)
		meta[4] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP);
		sm[4 << 1] = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		sm[(4 << 1) | 1] = ~0L;
		nonTerm[4] = dfa.addState(new DFAState(dfa, new ATNConfigSet()));

		assertNull(FlatLexerExclusionScanner.proveNonAsciiSelfLoops(dfa, nonTerm, 4, meta, sm));
		long[] tagged = FlatLexerExclusionScanner.tagExclusionStates(4, meta, sm, new boolean[] { false, false, false, true, false });
		assertTrue(tagged.length > sm.length);
		long desc3 = FlatLexerExclusionScanner.descriptorOf(tagged, 3);
		long desc4 = FlatLexerExclusionScanner.descriptorOf(tagged, 4);
		assertTrue((desc3 & FlatLexerExclusionScanner.DESC_NON_ASCII) != 0L);
		assertEquals(0L, desc3 & FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF);
		assertEquals(0L, desc4 & FlatLexerExclusionScanner.DESC_NON_ASCII);
		assertEquals(0L, desc4 & FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF);

		// When no state is taggable, tagExclusionStates returns exact same array reference.
		int[] noLoopMeta = new int[3];
		long[] noLoopSm = new long[6];
		assertSame(noLoopSm, FlatLexerExclusionScanner.tagExclusionStates(2, noLoopMeta, noLoopSm, null));
	}

	@Test
	public void testExclusionScanStringAndScanBytesAllBranches() {
		// 1. scanString: stopCount == 1 && !hasCtrlRange && !nonAscii (lines 301..308 — previously 0% covered!)
		long singleStopNoNonAscii = FlatLexerExclusionScanner.extractExclusionStops(~(1L << '"'), ~0L);
		// Hit stop char '"'
		long rHit = FlatLexerExclusionScanner.scanString("abc\"def", 7, 0, singleStopNoNonAscii, true);
		assertEquals(3, (int) rHit);
		assertEquals('"', (int) (rHit >>> 32));
		// Hit non-ASCII char >= 128 -> stops because !nonAscii!
		long rNonAscii = FlatLexerExclusionScanner.scanString("ab\u00E9\"d", 5, 0, singleStopNoNonAscii, true);
		assertEquals(2, (int) rNonAscii);
		assertEquals(0x00E9, (int) (rNonAscii >>> 32));
		// Reach EOF -> returns (-1L << 32) | limit!
		long rEof = FlatLexerExclusionScanner.scanString("abcdef", 6, 0, singleStopNoNonAscii, true);
		assertEquals(6, (int) rEof);
		assertEquals(-1, (int) (rEof >>> 32));

		// 2. scanString: stopCount == 1 && !hasCtrlRange && nonAscii == true -> skips non-ASCII, hits stop & EOF.
		long singleStopNonAscii = singleStopNoNonAscii | FlatLexerExclusionScanner.DESC_NON_ASCII;
		long rSkipNa = FlatLexerExclusionScanner.scanString("a\u00E9b\"c", 5, 0, singleStopNonAscii, true);
		assertEquals(3, (int) rSkipNa);
		assertEquals('"', (int) (rSkipNa >>> 32));
		long rSkipEof = FlatLexerExclusionScanner.scanString("a\u00E9b", 3, 0, singleStopNonAscii, true);
		assertEquals(3, (int) rSkipEof);
		assertEquals(-1, (int) (rSkipEof >>> 32));

		// 3. scanString: multi-stop (stopCount=2) with stopHi != 0L AND nonAscii true/false, plus hasCtrlRange true!
		long twoStopsHi = FlatLexerExclusionScanner.extractExclusionStops(~(1L << '"'), ~(1L << ('\\' - 64)));
		// nonAscii == false: hit stopHi ('\\'), hit non-ASCII, hit EOF
		long r2Hi = FlatLexerExclusionScanner.scanString("ab\\cd", 5, 0, twoStopsHi, true);
		assertEquals(2, (int) r2Hi);
		assertEquals('\\', (int) (r2Hi >>> 32));
		long r2Na = FlatLexerExclusionScanner.scanString("ab\u00E9cd", 5, 0, twoStopsHi, true);
		assertEquals(2, (int) r2Na);
		assertEquals(0x00E9, (int) (r2Na >>> 32));
		long r2Eof = FlatLexerExclusionScanner.scanString("abcde", 5, 0, twoStopsHi, true);
		assertEquals(5, (int) r2Eof);
		assertEquals(-1, (int) (r2Eof >>> 32));

		// nonAscii == true with stopHi != 0L: skips non-ASCII, hits '\\', hits EOF
		long twoStopsHiNa = twoStopsHi | FlatLexerExclusionScanner.DESC_NON_ASCII;
		long r2HiNa = FlatLexerExclusionScanner.scanString("a\u00E9\\c", 4, 0, twoStopsHiNa, true);
		assertEquals(2, (int) r2HiNa);
		assertEquals('\\', (int) (r2HiNa >>> 32));
		long r2HiNaEof = FlatLexerExclusionScanner.scanString("a\u00E9bc", 4, 0, twoStopsHiNa, true);
		assertEquals(4, (int) r2HiNaEof);
		assertEquals(-1, (int) (r2HiNaEof >>> 32));

		// hasCtrlRange == true (0..31 ctrl + '"' + '\\'): hits ctrl char '\t', hits '"', hits '\\', hits non-ASCII, hits EOF
		long ctrlHi = FlatLexerExclusionScanner.extractExclusionStops(~(0xFFFFFFFFL | (1L << '"')), ~(1L << ('\\' - 64)));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanString("a\tb", 3, 0, ctrlHi, true));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanString("a\"b", 3, 0, ctrlHi, true));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanString("a\\b", 3, 0, ctrlHi, true));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanString("a\u00E9b", 3, 0, ctrlHi, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanString("abc", 3, 0, ctrlHi, true));

		// 4. scanBytes: nonAscii == true with stopHi == 0L (unrolled 4 lanes b0/b1/b2/b3 + tail + EOF + negative non-ASCII byte!)
		long loOnlyNa = FlatLexerExclusionScanner.extractExclusionStops(~((1L << '\n') | (1L << '"')), ~0L)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		// Stop in lane 0, lane 1, lane 2, lane 3, and tail; also skip negative bytes (0xE9 = -23)
		byte[] bLane0 = new byte[] { '"', 'a', 'b', 'c', 'd' };
		byte[] bLane1 = new byte[] { (byte) 0xE9, '"', 'b', 'c', 'd' };
		byte[] bLane2 = new byte[] { 'a', (byte) 0xE9, '"', 'c', 'd' };
		byte[] bLane3 = new byte[] { 'a', 'b', (byte) 0xE9, '"', 'd' };
		byte[] bTail = new byte[] { 'a', 'b', 'c', 'd', (byte) 0xE9, '"' };
		byte[] bEof = new byte[] { 'a', 'b', (byte) 0xE9, 'd', 'e' };
		assertEquals(0, (int) FlatLexerExclusionScanner.scanBytes(bLane0, bLane0.length, 0, loOnlyNa, true));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanBytes(bLane1, bLane1.length, 0, loOnlyNa, true));
		assertEquals(2, (int) FlatLexerExclusionScanner.scanBytes(bLane2, bLane2.length, 0, loOnlyNa, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanBytes(bLane3, bLane3.length, 0, loOnlyNa, true));
		assertEquals(5, (int) FlatLexerExclusionScanner.scanBytes(bTail, bTail.length, 0, loOnlyNa, true));
		long rByteEof = FlatLexerExclusionScanner.scanBytes(bEof, bEof.length, 0, loOnlyNa, true);
		assertEquals(5, (int) rByteEof);
		assertEquals(-1, (int) (rByteEof >>> 32));

		// 5. scanBytes: nonAscii == true with stopHi != 0L (unrolled 4 lanes + tail + EOF!)
		byte[] hiL0 = new byte[] { '\\', 'a', 'b', 'c', 'd' };
		byte[] hiL1 = new byte[] { (byte) 0xE9, '\\', 'b', 'c', 'd' };
		byte[] hiL2 = new byte[] { 'a', (byte) 0xE9, '\\', 'c', 'd' };
		byte[] hiL3 = new byte[] { 'a', 'b', (byte) 0xE9, '\\', 'd' };
		byte[] hiTail = new byte[] { 'a', 'b', 'c', 'd', (byte) 0xE9, '\\' };
		assertEquals(0, (int) FlatLexerExclusionScanner.scanBytes(hiL0, hiL0.length, 0, twoStopsHiNa, true));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanBytes(hiL1, hiL1.length, 0, twoStopsHiNa, true));
		assertEquals(2, (int) FlatLexerExclusionScanner.scanBytes(hiL2, hiL2.length, 0, twoStopsHiNa, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanBytes(hiL3, hiL3.length, 0, twoStopsHiNa, true));
		assertEquals(5, (int) FlatLexerExclusionScanner.scanBytes(hiTail, hiTail.length, 0, twoStopsHiNa, true));
		assertEquals(-1, (int) (FlatLexerExclusionScanner.scanBytes(bEof, bEof.length, 0, twoStopsHiNa, true) >>> 32));

		// 6. scanBytes: nonAscii == false (with and without ctrlRange, with and without stopHi, hitting negative byte, stop, EOF).
		long loOnlyAscii = FlatLexerExclusionScanner.extractExclusionStops(~((1L << '\n') | (1L << '"')), ~0L);
		long rNeg = FlatLexerExclusionScanner.scanBytes(bLane1, bLane1.length, 0, loOnlyAscii, false);
		assertEquals(0, (int) rNeg);
		assertEquals(0xE9, (int) (rNeg >>> 32));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanBytes("abc\"def".getBytes(StandardCharsets.ISO_8859_1), 7, 0, loOnlyAscii, false));
		assertEquals(-1, (int) (FlatLexerExclusionScanner.scanBytes("abcde".getBytes(StandardCharsets.ISO_8859_1), 5, 0, loOnlyAscii, false) >>> 32));

		// ctrlRange + stopHi + nonAscii==false in scanBytes (hits b < 0, b <= lowStopMax, stopHi, EOF).
		byte[] bCtrl = new byte[] { 'a', '\t', 'b' };
		assertEquals(1, (int) FlatLexerExclusionScanner.scanBytes(bCtrl, bCtrl.length, 0, ctrlHi, false));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanBytes(new byte[] { 'a', (byte) 0xE9, 'b' }, 3, 0, ctrlHi, false));
		assertEquals(1, (int) FlatLexerExclusionScanner.scanBytes(new byte[] { 'a', '\\', 'b' }, 3, 0, ctrlHi, false));
		assertEquals(-1, (int) (FlatLexerExclusionScanner.scanBytes(new byte[] { 'a', 'b', 'c' }, 3, 0, ctrlHi, false) >>> 32));

		// lineFree == false with DESC_STOPS_ON_CRLF cleared still stops on '\n'/'\r' in eager mode!
		long withLfAllowed = FlatLexerExclusionScanner.extractExclusionStops(~(1L << '"'), ~0L);
		long rEagerLf = FlatLexerExclusionScanner.scanBytes("ab\ncd\"".getBytes(StandardCharsets.ISO_8859_1), 6, 0, withLfAllowed, false);
		assertEquals(2, (int) rEagerLf);
		assertEquals('\n', (int) (rEagerLf >>> 32));
	}

	// =========================================================================
	// FlatLexerByteLineFreeScanner, FlatLexerByteTableSupport, FlatLexerLineFreeScanner
	// =========================================================================

	private static ATN buildKeywordAtn() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(24)
			.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		TokensStartState ts = b.mode("DEFAULT_MODE");
		String[] kws = {
			"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta",
			"theta", "iota", "kappa", "lambda", "mu", "nu", "xi"
		};
		for (int i = 0; i < kws.length; i++) {
			RuleStartState r = b.lexerRule(i, i + 1);
			eps(ts, r);
			ATNState cur = r;
			for (int j = 0; j < kws[i].length(); j++) {
				ATNState next = (j + 1 == kws[i].length()) ? r.stopState : b.basic(i);
				atom(cur, next, kws[i].charAt(j));
				cur = next;
			}
		}
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length, TOK_ID, idChars, -1);
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length + 1, TOK_HID, DfaTestHelpers.charsOf(' ', '\t', '\r', '\n'), 0);
		ATN atn = b.build();
		DfaTestHelpers.freezeOptimized(atn);
		Lexer lex = new Lexer(CharStreams.fromString("alpha beta xyz")) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "CovExcl.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		new CommonTokenStream(lex).fill();
		assertNotNull(LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static FlatLexerTable buildCompressedTable(DFA dfa, boolean spaceTabOnly,
													   long skipLo, boolean skipCrFree,
													   long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord,
													   boolean withNonAscii, boolean s1EofErr)
	{
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(500).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 12; // 1..11
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 2];

		meta[1] = s1EofErr ? FlatLexerTable.FLAG_EOF_ERROR : 0;

		// 1-char plain ';' and 1-char LF plain '\n'
		startTrans[';'] = (short) -(TOK_SEMI + 2);
		startTrans['\n'] = (short) -(FlatLexerTable.START_PLAIN_LF_BASE + TOK_NL);

		// State 2: START_SELF_LOOP_BASE KIND_PLAIN_KEYWORD ('a'..'z')
		meta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT)
			| TOK_ID | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		for (int c = 'a'; c <= 'z'; c++) {
			startTrans[c] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 2);
			sm[(2 << 1) | 1] |= 1L << (c - 64);
		}

		// State 3: multi-char KIND_PLAIN ('+' -> '+' -> state 4)
		meta[3] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[4] = DfaTestHelpers.metaPlain(TOK_OP, FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['+'] = 3;
		raw[(3 << 7) | '+'] = 4;

		// State 5: multi-char KIND_PLAIN_KEYWORD via walkCompressed ('$' -> state 5 -> 'a'..'z' self-loop)
		meta[5] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT)
			| TOK_ID | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		startTrans['$'] = 5;
		for (int c = 'a'; c <= 'z'; c++) {
			raw[(5 << 7) | c] = 5;
			sm[(5 << 1) | 1] |= 1L << (c - 64);
		}

		// State 6: multi-char KIND_SKIP ('#' -> '#' -> state 7)
		meta[6] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[7] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR;
		startTrans['#'] = 6;
		raw[(6 << 7) | '#'] = 7;

		// State 8: multi-char KIND_CHANNEL(ch=1) ('%' -> '%' -> state 9)
		meta[8] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[9] = DfaTestHelpers.metaChannel(TOK_HID, 1, FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['%'] = 8;
		raw[(8 << 7) | '%'] = 9;

		// State 10: multi-char KIND_CHANNEL(ch=5 > 3) ('@' -> '@' -> state 11)
		meta[10] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[11] = DfaTestHelpers.metaChannel(TOK_HID, 5, FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['@'] = 10;
		raw[(10 << 7) | '@'] = 11;

		FlatLexerTable base = DfaTestHelpers.buildFlatTable(dfa, s0, false, numStates, startTrans, raw, meta, sm,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
		if (!withNonAscii) {
			return base;
		}
		return new FlatLexerTable(
			dfa, s0, 0, numStates - 1, 0,
			base.startTrans, base.directTrans, base.charClass, base.classShift, base.trans, base.stateMeta, base.selfMasks,
			skipLo, skipCrFree, spaceTabOnly,
			hidLo, hidCh, hidCrFree, hidEmitWord,
			(byte) (base.tableFlags | FlatLexerTable.TFLAG_HAS_NON_ASCII));
	}

	@Test
	public void testCompressedSpaceTabOnlyGeneralAndCompressedExtNonAsciiAcrossAllThreeScanners() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// 1. Compressed table (directTrans == null) with spaceTabOnly == true!
		//    Forces dispatch == 0 -> scanPageGeneral with leadingSpaceTabOnly == true across:
		//      - FlatLexerByteTableSupport.scanPageGeneral (hits lines 335..341!)
		//      - FlatLexerByteLineFreeScanner.scanPage -> scanChunkGeneral (hits lines 625..631!)
		//      - FlatLexerLineFreeScanner.scanPage -> scanChunkGeneral (hits lines 606..612!)
		long spTabMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable tblSpaceTab = buildCompressedTable(
			dfa, true, spTabMask, true, 0L, -1, false, 0, false, true);

		String sInput = " \t alpha ; ++ $beta ## %% ; \t ";
		byte[] bInput = sInput.getBytes(StandardCharsets.ISO_8859_1);
		long[] out = new long[64];
		int packedSkip = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1; // keepEnc=1 (DEFAULT)

		// Byte eager scanPageGeneral (via FlatLexerByteScanner.scanPage -> dispatch 0 -> FlatLexerByteTableSupport.scanPageGeneral)
		sim.syncFastLinePos(1, 0);
		long resByteEager = FlatLexerByteScanner.scanPage(
			tblSpaceTab, bInput, (((long) bInput.length) << 32) | 0L, out, sim, packedSkip);
		assertTrue("Expected emitted tokens from byte eager general", (int) (resByteEager & 0xFFFFL) >= 4);

		// Byte line-free scanPage -> scanChunkGeneral with leadingSpaceTabOnly == true!
		long resByteLf = FlatLexerByteLineFreeScanner.scanPage(
			tblSpaceTab, bInput, (((long) bInput.length) << 32) | 0L, out, sim, packedSkip);
		assertTrue("Expected emitted tokens from byte line-free general", (int) (resByteLf & 0xFFFFL) >= 4);

		// String line-free scanPage -> scanChunkGeneral with leadingSpaceTabOnly == true!
		long resStrLf = FlatLexerLineFreeScanner.scanPage(
			tblSpaceTab, sInput, out, 0, sim, packedSkip);
		assertTrue("Expected emitted tokens from string line-free general", (int) (resStrLf & 0xFFFFL) >= 4);

		// Also hit trailing non-ASCII byte after space/tab (skipSpaceTab returns -1L -> falls through to non-ASCII -> STOP_MISS)!
		byte[] spNonAscii = new byte[] { ' ', '\t', (byte) 0xE9 };
		long rSpNaByte = FlatLexerByteLineFreeScanner.scanPage(
			tblSpaceTab, spNonAscii, (((long) spNonAscii.length) << 32) | 0L, out, sim, packedSkip);
		assertTrue((int) ((rSpNaByte >>> 16) & 0xFL) == FlatLexerTable.STOP_SLOW
			|| (int) ((rSpNaByte >>> 16) & 0xFL) == FlatLexerTable.STOP_MISS);

		// 2. Compressed table with hasExt == true (fastHiddenLo != 0, fastSkipLo == 0, NOT spaceTabOnly) ->
		//    routes to scanChunkCompressedExt with useSkipMask == false (hiddenEligible && keepChannel == 0)!
		//    Test:
		//    (a) t >= 128 without TFLAG_HAS_NON_ASCII -> STOP_MISS
		//    (b) t >= 128 WITH TFLAG_HAS_NON_ASCII -> WALK_NON_ASCII_START -> handleComplexToken!
		//    (c) KIND_CHANNEL skip on ch=1 != keepChannel=0 vs ch=5 != keepChannel=0
		//    (d) emitHidden == true (keepEnc == 0) in scanChunkGeneral across eager byte, line-free byte, line-free String!
		long hidMask = (1L << ' ') | (1L << '\t') | (1L << '\n') | (1L << '\r');
		int hidEmitWord = ((TOK_HID + 1) << 2) | 1; // channel 1
		FlatLexerTable tblExtNoNa = buildCompressedTable(
			dfa, false, 0L, false, hidMask, 1, false, hidEmitWord, false, true);
		FlatLexerTable tblExtWithNa = buildCompressedTable(
			dfa, false, 0L, false, hidMask, 1, false, hidEmitWord, true, true);

		// keepEnc=1 (keepChannel=0), FLAG_HIDDEN_ELIGIBLE -> dispatch 2 (scanPageCompressedExt with useSkipMask=false!)
		int packedHidDrop = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		byte[] nonAsciiStart = new byte[] { (byte) 0xE9, ';' };
		String nonAsciiStartStr = "\u00E9;";

		// (a) No non-ASCII flag -> STOP_MISS in FlatLexerByteTableSupport.scanChunkCompressedExt (lines 135..140!)
		long rMissEager = FlatLexerByteScanner.scanPage(
			tblExtNoNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rMissEager >>> 16) & 0xFL));
		// Also in FlatLexerByteLineFreeScanner & FlatLexerLineFreeScanner!
		long rMissByteLf = FlatLexerByteLineFreeScanner.scanPage(
			tblExtNoNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rMissByteLf >>> 16) & 0xFL));
		long rMissStrLf = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(
			tblExtNoNa, nonAsciiStartStr, out, 0, sim,
			(0 << 23) | (64 << 14) | FlatLexerTable.CHUNK_LINE_FREE | FlatLexerTable.CHUNK_SAFE_COORDS
				| (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rMissStrLf >>> 16) & 0xFL));

		// (b) WITH TFLAG_HAS_NON_ASCII -> WALK_NON_ASCII_START -> handleComplexToken!
		//     Exercise BOTH FlatLexerByteTableSupport.scanPageCompressedExt (lines 140..141)
		//     AND FlatLexerByteTableSupport.scanPageGeneral (lines 392..393)
		//     AND multi-chunk STOP_FULL on FlatLexerByteTableSupport.scanPageCompressedExt (line 62)!
		long rNaEager = FlatLexerByteScanner.scanPage(
			tblExtWithNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rNaEager >>> 16) & 0xFL)); // no sidecar installed -> WALK_SLOW
		int directExtHdr = (0 << 23) | (64 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		long rNaSupExt = FlatLexerByteTableSupport.scanPageCompressedExt(
			tblExtWithNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, directExtHdr);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rNaSupExt >>> 16) & 0xFL));
		int directGenHdr = (0 << 23) | (64 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| FlatLexerTable.CHUNK_EMIT_HIDDEN | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 0;
		long rNaSupGen = FlatLexerByteTableSupport.scanPageGeneral(
			tblExtWithNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, directGenHdr);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rNaSupGen >>> 16) & 0xFL));
		// Multi-chunk STOP_FULL (> CHUNK_TOKENS=64) in FlatLexerByteTableSupport.scanPageCompressedExt (line 62!)
		byte[] manySemiBytes = new byte[120];
		Arrays.fill(manySemiBytes, (byte) ';');
		long[] bigOut = new long[128];
		int multiChunkHdr = (0 << 23) | (100 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		sim.syncFastLinePos(1, 0);
		long rSupFull = FlatLexerByteTableSupport.scanPageCompressedExt(
			tblExtNoNa, manySemiBytes, (((long) manySemiBytes.length) << 32) | 0L, bigOut, sim, multiChunkHdr);
		assertEquals(100, (int) (rSupFull & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rSupFull >>> 16) & 0xFL));

		long rNaByteLf = FlatLexerByteLineFreeScanner.scanPage(
			tblExtWithNa, nonAsciiStart, (((long) nonAsciiStart.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rNaByteLf >>> 16) & 0xFL));
		// Also self-loop followed by non-ASCII byte with TFLAG_HAS_NON_ASCII (hits WALK_NON_ASCII_START after self-loop!)
		byte[] idThenNa = new byte[] { 'a', 'b', (byte) 0xE9 };
		long rIdNaEager = FlatLexerByteScanner.scanPage(
			tblExtWithNa, idThenNa, (((long) idThenNa.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rIdNaEager >>> 16) & 0xFL));
		long rIdNaLf = FlatLexerByteLineFreeScanner.scanPage(
			tblExtWithNa, idThenNa, (((long) idThenNa.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((rIdNaLf >>> 16) & 0xFL));

		// Eager mode bails EOF-ending leading hidden run to startTrans['\n'] (4 tokens: ++, $alpha, ;, \n),
		// whereas line-free mode with s1EofErr==true drops the trailing hidden '\n' at EOF (3 tokens: ++, $alpha, ;).
		String hidRunStr = " \n\r\n%% ++ $alpha ;\n";
		byte[] hidRunBytes = hidRunStr.getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rHidDropEager = FlatLexerByteScanner.scanPage(
			tblExtNoNa, hidRunBytes, (((long) hidRunBytes.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(4, (int) (rHidDropEager & 0xFFFFL)); // ++, $alpha, ;, \n
		assertEquals(FlatLexerTable.STOP_EOF, (int) ((rHidDropEager >>> 16) & 0xFL));

		long rHidDropLf = FlatLexerByteLineFreeScanner.scanPage(
			tblExtNoNa, hidRunBytes, (((long) hidRunBytes.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(3, (int) (rHidDropLf & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_EOF, (int) ((rHidDropLf >>> 16) & 0xFL));

		long rHidDropStrLf = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(
			tblExtNoNa, hidRunStr, out, 0, sim,
			(0 << 23) | (64 << 14) | FlatLexerTable.CHUNK_LINE_FREE | FlatLexerTable.CHUNK_SAFE_COORDS
				| (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1);
		assertEquals(3, (int) (rHidDropStrLf & 0xFFFFL));

		// (d) keepEnc=0 (emitHidden == true) -> dispatch 0 (scanPageGeneral with emitHidden=true!):
		//     Exercises single-char hidden fast path, multi-char leading hidden run with line breaks,
		//     KIND_CHANNEL(ch=1 <= 3) emitted directly, and KIND_CHANNEL(ch=5 > 3) bailing to handleComplexToken!
		int packedEmitHid = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 0;
		String emitStr = " ; \n\r\n++ %% @@";
		byte[] emitBytes = emitStr.getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rEmitEager = FlatLexerByteScanner.scanPage(
			tblExtNoNa, emitBytes, (((long) emitBytes.length) << 32) | 0L, out, sim, packedEmitHid);
		assertTrue("Expected hidden+plain tokens emitted (byte eager)", (int) (rEmitEager & 0xFFFFL) >= 5);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rEmitEager >>> 16) & 0xFL)); // @@ has ch=5 > 3 -> overflow!

		long rEmitByteLf = FlatLexerByteLineFreeScanner.scanPage(
			tblExtNoNa, emitBytes, (((long) emitBytes.length) << 32) | 0L, out, sim, packedEmitHid);
		assertTrue("Expected hidden+plain tokens emitted (byte lf)", (int) (rEmitByteLf & 0xFFFFL) >= 5);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rEmitByteLf >>> 16) & 0xFL));

		long rEmitStrLf = FlatLexerLineFreeScanner.scanPage(
			tblExtNoNa, emitStr, out, 0, sim, packedEmitHid);
		assertTrue("Expected hidden+plain tokens emitted (str lf)", (int) (rEmitStrLf & 0xFFFFL) >= 5);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rEmitStrLf >>> 16) & 0xFL));

		// (e) keepEnc > 1 -> STOP_SLOW guard in scanPage.
		int badKeepEnc = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 2;
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerByteLineFreeScanner.scanPage(tblExtNoNa, emitBytes, (((long) emitBytes.length) << 32), out, sim, badKeepEnc) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerLineFreeScanner.scanPage(tblExtNoNa, emitStr, out, 0, sim, badKeepEnc) >>> 16) & 0xFL));

		// (f) Overflow on 257-char token (len >= 256) in eager byte scanChunkCompressedExt & scanChunkGeneral.
		byte[] longIdent = new byte[260];
		Arrays.fill(longIdent, (byte) 'a');
		longIdent[259] = ';';
		sim.syncFastLinePos(1, 0);
		long rOvfExt = FlatLexerByteScanner.scanPage(
			tblExtNoNa, longIdent, (((long) longIdent.length) << 32) | 0L, out, sim, packedHidDrop);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rOvfExt >>> 16) & 0xFL));
		long rOvfGen = FlatLexerByteScanner.scanPage(
			tblExtNoNa, longIdent, (((long) longIdent.length) << 32) | 0L, out, sim, packedEmitHid);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rOvfGen >>> 16) & 0xFL));

		// (g) Uninitialized keyword table (hasKeywords == true on ATN with no keyword table) -> STOP_SLOW!
		ATN noKwAtn = new ATN(ATNType.LEXER, 24);
		TokensStartState noKwTs = new TokensStartState();
		noKwTs.atn = noKwAtn;
		noKwAtn.addState(noKwTs);
		noKwAtn.modeToStartState.add(noKwTs);
		DFA noKwDfa = new DFA(noKwTs, 0);
		noKwAtn.modeToDFA = new DFA[] { noKwDfa };
		FlatLexerTable noKwTbl = buildCompressedTable(noKwDfa, false, 0L, false, hidMask, 1, false, hidEmitWord, false, true);
		LexerATNSimulator noKwSim = new LexerATNSimulator(noKwAtn);
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerByteScanner.scanPage(noKwTbl, emitBytes, (((long) emitBytes.length) << 32), out, noKwSim, packedHidDrop) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerByteScanner.scanPage(noKwTbl, emitBytes, (((long) emitBytes.length) << 32), out, noKwSim, packedEmitHid) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerByteLineFreeScanner.scanPage(noKwTbl, emitBytes, (((long) emitBytes.length) << 32), out, noKwSim, packedHidDrop) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerByteLineFreeScanner.scanPage(noKwTbl, emitBytes, (((long) emitBytes.length) << 32), out, noKwSim, packedEmitHid) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((FlatLexerLineFreeScanner.scanPage(noKwTbl, emitStr, out, 0, noKwSim, packedEmitHid) >>> 16) & 0xFL));
	}
}
