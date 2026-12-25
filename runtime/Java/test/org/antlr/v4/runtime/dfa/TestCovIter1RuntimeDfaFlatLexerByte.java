/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 1 coverage tests for {@link FlatLexerByteScanner}, exercising
 * direct and compressed walks, sealed/non-sealed self-loops, line-break and
 * CRLF self-loops, overflow/miss/slow complex token paths, extended/hidden
 * leading runs, and high-channel/skip filtering.
 */
public class TestCovIter1RuntimeDfaFlatLexerByte {

	private static final class Fixture {
		final ATN atn;
		final DFA dfa;
		final DFAState s0;
		final LexerATNSimulator interp;

		Fixture() {
			atn = new ATN(ATNType.LEXER, 10);
			TokensStartState ts = new TokensStartState();
			ts.ruleIndex = -1;
			RuleStartState r0 = new RuleStartState();
			BasicState mid = new BasicState();
			RuleStopState e0 = new RuleStopState();
			r0.ruleIndex = 0;
			mid.ruleIndex = 0;
			e0.ruleIndex = 0;
			r0.stopState = e0;
			atn.addState(ts);
			atn.addState(r0);
			atn.addState(mid);
			atn.addState(e0);
			atn.ruleToStartState = new RuleStartState[] { r0 };
			atn.ruleToStopState = new RuleStopState[] { e0 };
			atn.ruleToTokenType = new int[] { 1 };
			atn.defineMode("DEFAULT_MODE", ts);
			atn.clearDFA();
			dfa = atn.modeToDFA[0];
			s0 = new DFAState(dfa, new ATNConfigSet());
			dfa.s0.set(s0);
			interp = new LexerATNSimulator(atn);
		}
	}

	private static int metaPlain(int type, int flags) {
		return (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | type | flags;
	}

	private static int metaSkip(int flags) {
		return (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | flags;
	}

	private static int metaChannel(int type, int ch, int flags) {
		return (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
			| ((ch & FlatLexerTable.META_CHANNEL_MASK) << FlatLexerTable.META_CHANNEL_SHIFT)
			| type | flags;
	}

	private static int metaSlow(int flags) {
		return (FlatLexerTable.KIND_SLOW << FlatLexerTable.META_KIND_SHIFT) | flags;
	}

	private static int packParams(int outOff, int outLimit, int flags, int keepChannel) {
		return ((outOff & 0xFF) << 23) | ((outLimit & 0x1FF) << 14) | ((flags & 3) << 12) | ((keepChannel + 1) & 0xFFF);
	}

	/**
	 * Builds a versatile {@link FlatLexerTable} (direct or compressed) whose
	 * ASCII start characters dispatch into every scanner path:
	 * <ul>
	 *   <li>{@code 'a'}: state 2 (plain accept type 1, non-self-loop; {@code 'a'}->state 2, {@code 'b'}->ERROR,
	 *       {@code 'z'}->terminal -state 8, {@code '\n'}->state 2, {@code 'm'}->EDGE_MISS)</li>
	 *   <li>{@code 'n'}: state 3 (non-accept, {@code 'x'}->ERROR -> WALK_SLOW; {@code 'y'}->state 2; {@code 'e'}->EOF_ERROR)</li>
	 *   <li>{@code 's'}: state 4 (sealed self-loop plain accept on {@code 's'}, FLAG_SEALED_EXIT)</li>
	 *   <li>{@code 'l'}: state 5 (LF-only self-loop plain accept on {@code 'l','\n'})</li>
	 *   <li>{@code 'r'}: state 6 (CR-only self-loop plain accept on {@code 'r','\r'})</li>
	 *   <li>{@code 'b'}: state 7 (LF+CR self-loop plain accept on {@code 'b','\n','\r'}, FLAG_EOF_ERROR)</li>
	 *   <li>{@code 'k'}: state 9 (KIND_SKIP multi-char accept on {@code 'k'})</li>
	 *   <li>{@code 'h'}: state 10 (KIND_CHANNEL ch=1 accept on {@code 'h'})</li>
	 *   <li>{@code 'H'}: state 11 (KIND_CHANNEL ch=4 accept on {@code 'H'}, ch &gt; 3)</li>
	 *   <li>{@code 'w'}: state 12 (KIND_SLOW accept on {@code 'w'})</li>
	 *   <li>{@code '\n'}: START_PLAIN LF 1-char token (or non-plain terminal if {@code lfNonPlainTerm})</li>
	 *   <li>{@code '\r'}: non-plain terminal token (state 10) for handleComplexToken L381-389</li>
	 *   <li>{@code '!'}: non-plain terminal token (state 9, KIND_SKIP)</li>
	 *   <li>{@code 'Q'}: START_SELF_LOOP -> state 4</li>
	 * </ul>
	 */
	private static FlatLexerTable buildSyntheticTable(Fixture fx, boolean direct,
													  long fastSkipLo, boolean skipCrFree, boolean spaceTabOnly,
													  long fastHiddenLo, int fastHiddenCh, boolean hiddenCrFree,
													  int fastHiddenEmitWord, boolean lfNonPlainTerm) {
		int numStates = 12;
		int[] meta = new int[numStates + 1];
		long[] selfMasks = new long[(numStates + 1) << 1];
		meta[1] = 0; // start
		meta[2] = metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[3] = FlatLexerTable.FLAG_EOF_ERROR; // KIND_NONE
		meta[4] = metaPlain(2, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(4 << 1) | 1] = 1L << ('s' - 64);
		meta[5] = metaPlain(3, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(5 << 1) | 1] = 1L << ('l' - 64);
		meta[6] = metaPlain(4, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(6 << 1) | 1] = 1L << ('r' - 64);
		meta[7] = metaPlain(5, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(7 << 1) | 1] = 1L << ('b' - 64);
		meta[8] = metaPlain(6, FlatLexerTable.FLAG_EOF_ERROR); // terminal target
		meta[9] = metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		meta[10] = metaChannel(7, 1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[11] = metaChannel(8, 4, FlatLexerTable.FLAG_EOF_ERROR); // ch=4 > 3
		meta[12] = metaSlow(FlatLexerTable.FLAG_EOF_ERROR);

		short[] startTrans = new short[128];
		startTrans['a'] = 2;
		startTrans['n'] = 3;
		startTrans['s'] = 4;
		startTrans['l'] = 5;
		startTrans['r'] = 6;
		startTrans['b'] = 7;
		startTrans['k'] = 9;
		startTrans['h'] = 10;
		startTrans['H'] = 11;
		startTrans['w'] = 12;
		startTrans['Q'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 4);
		startTrans['p'] = (short) (-1 - 1); // START_PLAIN horiz type 1
		if (lfNonPlainTerm) {
			startTrans['\n'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 10);
		}
		else {
			startTrans['\n'] = (short) -(FlatLexerTable.START_PLAIN_LF_BASE + 1); // START_PLAIN LF type 1
		}
		startTrans['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 10);
		startTrans['!'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 9);
		startTrans['X'] = FlatLexerTable.EDGE_ERROR;

		// Build full 128-wide transition table
		short[] raw = new short[(numStates + 1) << 7];
		// State 2: 'a'->2, '\n'->2, '\r'->2, 'b'->ERROR, 'z'->terminal(8), 'm'->MISS(0), 'E'->no-eof-error
		Arrays.fill(raw, 2 << 7, 3 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(2 << 7) | 'a'] = 2;
		raw[(2 << 7) | '\n'] = 2;
		raw[(2 << 7) | '\r'] = 2;
		raw[(2 << 7) | 'z'] = (short) (-8 - 1);
		raw[(2 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		raw[(2 << 7) | 'k'] = 9;
		// State 3 (non-accept): 'x'->ERROR, 'y'->2, '\n'->3, '\r'->terminal(8), 'm'->MISS
		Arrays.fill(raw, 3 << 7, 4 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(3 << 7) | 'y'] = 2;
		raw[(3 << 7) | '\n'] = 3;
		raw[(3 << 7) | '\r'] = (short) (-8 - 1);
		raw[(3 << 7) | 't'] = (short) (-8 - 1);
		raw[(3 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		// State 4 (sealed self-loop on 's')
		Arrays.fill(raw, 4 << 7, 5 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(4 << 7) | 's'] = 4;
		// State 5 (LF-only self-loop on 'l', '\n'), 'r'->ERROR, '\r'->ERROR, 'm'->MISS
		Arrays.fill(raw, 5 << 7, 6 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(5 << 7) | 'l'] = 5;
		raw[(5 << 7) | '\n'] = 5;
		raw[(5 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		// State 6 (CR-only self-loop on 'r', '\r')
		Arrays.fill(raw, 6 << 7, 7 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(6 << 7) | 'r'] = 6;
		raw[(6 << 7) | '\r'] = 6;
		// State 7 (LF+CR self-loop on 'b', '\n', '\r')
		Arrays.fill(raw, 7 << 7, 8 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(7 << 7) | 'b'] = 7;
		raw[(7 << 7) | '\n'] = 7;
		raw[(7 << 7) | '\r'] = 7;
		// State 9 (skip): 'k'->9, rest ERROR
		Arrays.fill(raw, 9 << 7, 10 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(9 << 7) | 'k'] = 9;
		// State 10 (channel 1): 'h'->10, rest ERROR
		Arrays.fill(raw, 10 << 7, 11 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(10 << 7) | 'h'] = 10;
		// State 11 (channel 4): 'H'->11, rest ERROR
		Arrays.fill(raw, 11 << 7, 12 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(11 << 7) | 'H'] = 11;
		// State 12 (slow): 'w'->12, rest ERROR
		Arrays.fill(raw, 12 << 7, 13 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(12 << 7) | 'w'] = 12;

		byte[] directTrans = null;
		byte[] charClass = null;
		int shift = 0;
		short[] compactTrans = null;
		if (direct) {
			directTrans = new byte[raw.length];
			for (int i = 0; i < raw.length; i++) {
				directTrans[i] = (byte) raw[i];
			}
		}
		else {
			charClass = new byte[128];
			for (int c = 0; c < 128; c++) {
				charClass[c] = (byte) c;
			}
			shift = 7;
			compactTrans = raw;
		}

		return new FlatLexerTable(
			fx.dfa, fx.s0, fx.dfa.getClearEpoch(), 12, 0,
			startTrans, directTrans, charClass, shift, compactTrans, meta, selfMasks,
			fastSkipLo, skipCrFree, spaceTabOnly,
			fastHiddenLo, fastHiddenCh, hiddenCrFree, fastHiddenEmitWord);
	}

	private static long runScan(FlatLexerTable tbl, byte[] data, int pos, int limit,
								LexerATNSimulator interp, int flags, int keepChannel, long[] out) {
		long posAndLimit = (((long) limit) << 32) | (pos & 0xFFFFFFFFL);
		int params = packParams(0, out.length, flags, keepChannel);
		return FlatLexerByteScanner.scanPage(tbl, data, posAndLimit, out, interp, params);
	}

	private static int stopOf(long res) {
		return (int) ((res >>> 16) & 0xFL);
	}

	private static int countOf(long res) {
		return (int) (res & 0xFFFFL);
	}

	@Test
	public void testDirectAndCompressedWalksSelfLoopsAndNonAscii() {
		Fixture fx = new Fixture();
		long[] out = new long[32];
		int bothFlags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;

		for (boolean direct : new boolean[] { true, false }) {
			FlatLexerTable tbl = buildSyntheticTable(fx, direct, 0L, true, false, 0L, -1, true, 0, false);

			// 1. Plain multi-char walk ending on EDGE_ERROR ('b' stops 'aa'), terminal ('az'), sealed self-loop ('sss'),
			//    START_PLAIN horiz ('p'), START_PLAIN LF ('\n'), START_SELF_LOOP ('Qss')
			fx.interp.setLine(1);
			fx.interp.setCharPositionInLine(0);
			byte[] data1 = "aaazsssp\nQss".getBytes(StandardCharsets.ISO_8859_1);
			long r1 = runScan(tbl, data1, 0, data1.length, fx.interp, bothFlags, 0, out);
			assertEquals(FlatLexerTable.STOP_EOF, stopOf(r1));
			assertTrue(countOf(r1) >= 4);

			// 2. Non-accept state hitting EDGE_ERROR -> WALK_SLOW -> STOP_SLOW ('nx')
			byte[] dataSlow = "nx".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(tbl, dataSlow, 0, dataSlow.length, fx.interp, bothFlags, 0, out)));

			// 3. Non-accept state hitting EOF with FLAG_EOF_ERROR -> WALK_SLOW ('n')
			byte[] dataNonAccEof = "n".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(tbl, dataNonAccEof, 0, dataNonAccEof.length, fx.interp, bothFlags, 0, out)));

			// 4. Plain walk hitting EDGE_MISS -> WALK_MISS -> STOP_MISS ('am')
			byte[] dataMiss = "am".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, dataMiss, 0, dataMiss.length, fx.interp, bothFlags, 0, out)));

			// 5. Non-ASCII inside sealed self-loop ('ss\u00e9') -> finishWalkNonAscii -> STOP_MISS
			byte[] dataNonAsciiSelf = new byte[] { 's', 's', (byte) 0xE9 };
			assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, dataNonAsciiSelf, 0, dataNonAsciiSelf.length, fx.interp, bothFlags, 0, out)));

			// 6. Non-ASCII right at start token ('\u00e9') -> scanChunk L584-586 STOP_MISS
			byte[] dataStartNonAscii = new byte[] { (byte) 0xE9 };
			assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, dataStartNonAscii, 0, dataStartNonAscii.length, fx.interp, bothFlags, 0, out)));

			// 7. State 2 hitting '\n' and '\r' inside walkDirect/walkCompressed -> WALK_LINE_BREAK -> walkWithLineBreaks!
			fx.interp.setLine(1);
			fx.interp.setCharPositionInLine(0);
			byte[] dataLb = "a\na\r\na\ra".getBytes(StandardCharsets.ISO_8859_1);
			long rLb = runScan(tbl, dataLb, 0, dataLb.length, fx.interp, bothFlags, 0, out);
			assertEquals(FlatLexerTable.STOP_EOF, stopOf(rLb));
			assertEquals(1, countOf(rLb));
			assertEquals(4, fx.interp.getLine());
		}
	}

	@Test
	public void testWalkWithLineBreaksAdvanceLineSelfLoopsAndOverflows() {
		Fixture fx = new Fixture();
		long[] out = new long[32];
		int bothFlags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;

		// Build compressed table with extra state 4 having FLAG_SEALED_EXIT + LF self-loop on state 5/6/7
		FlatLexerTable tbl = buildSyntheticTable(fx, true, 0L, true, false, 0L, -1, true, 0, true);

		// 1. State 5 (LF-only self-loop): hit '\n', then '\r' (!crLoop -> L171-172), and 'm' (WALK_MISS -> L300, L394-396)
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		byte[] lfOnlyCr = "l\nl\rp".getBytes(StandardCharsets.ISO_8859_1);
		long rLfCr = runScan(tbl, lfOnlyCr, 0, lfOnlyCr.length, fx.interp, bothFlags, -1, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rLfCr));
		assertTrue(countOf(rLfCr) >= 2);

		// State 5 hitting EDGE_MISS ('l\nm') -> walkWithLineBreaks L300 -> handleComplexToken L394-396 STOP_MISS
		byte[] lfMiss = "l\nm".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, lfMiss, 0, lfMiss.length, fx.interp, bothFlags, -1, out)));

		// State 5 hitting non-ASCII ('l\n\u00e9') -> walkWithLineBreaks L277-278 WALK_MISS -> STOP_MISS
		byte[] lfNonAscii = new byte[] { 'l', '\n', (byte) 0xE9 };
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, lfNonAscii, 0, lfNonAscii.length, fx.interp, bothFlags, -1, out)));

		// 2. State 6 (CR-only self-loop): hit '\r', then '\n' (!lfLoop -> L163-164) and "\r\n" (!lfLoop -> L175-176)
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		byte[] crOnly = "r\rr\r\np".getBytes(StandardCharsets.ISO_8859_1);
		long rCr = runScan(tbl, crOnly, 0, crOnly.length, fx.interp, bothFlags, -1, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rCr));

		// 3. State 7 (LF+CR self-loop): hit '\n', "\r\n", standalone '\r', and EOF
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		byte[] bothLoops = "b\nb\r\nb\rb".getBytes(StandardCharsets.ISO_8859_1);
		long rBoth = runScan(tbl, bothLoops, 0, bothLoops.length, fx.interp, bothFlags, -1, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rBoth));
		assertEquals(1, countOf(rBoth));
		assertEquals(4, fx.interp.getLine());

		// 4. Non-self-loop state inside walkWithLineBreaks:
		//    a) 'n\n' then '\r' (terminal -8 on '\r' -> L288-294!), 'n\n\r\n' (CRLF on terminal!), 'n\nt' (non-lb terminal!)
		byte[] termCr = "n\n\rp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(tbl, termCr, 0, termCr.length, fx.interp, bothFlags, -1, out)));
		byte[] termCrlf = "n\n\r\np".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(tbl, termCrlf, 0, termCrlf.length, fx.interp, bothFlags, -1, out)));
		byte[] termPlain = "n\ntp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(tbl, termPlain, 0, termPlain.length, fx.interp, bothFlags, -1, out)));
		//    b) 'a\nb' hits non-self-loop accept state (L262-267)
		byte[] nonSelfAcc = "a\na".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(tbl, nonSelfAcc, 0, nonSelfAcc.length, fx.interp, bothFlags, -1, out)));

		// 5. handleComplexToken L381-389: single-char non-plain terminal tokens on '\n', '\r', "\r\n", '!'
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		byte[] nonPlainTerms = "\n\r\r\n!p".getBytes(StandardCharsets.ISO_8859_1);
		long rNpt = runScan(tbl, nonPlainTerms, 0, nonPlainTerms.length, fx.interp, bothFlags, -1, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rNpt));
		assertEquals(4, fx.interp.getLine());

		// 6. walkWithLineBreaks EOF without FLAG_EOF_ERROR (L272-273) & sealed exit inside walkWithLineBreaks (L256-257)
		//    Clear FLAG_EOF_ERROR on state 2 -> 'a\n' at EOF returns WALK_MISS -> STOP_MISS!
		tbl.stateMeta[2] &= ~FlatLexerTable.FLAG_EOF_ERROR;
		byte[] noEofErr = "a\n".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(runScan(tbl, noEofErr, 0, noEofErr.length, fx.interp, bothFlags, -1, out)));
		tbl.stateMeta[2] |= FlatLexerTable.FLAG_EOF_ERROR;

		// Add FLAG_SEALED_EXIT to state 5 and route startTrans['\n'] -> 5 so walkWithLineBreaks enters state 5 directly (L256-257)!
		short[] stArr = tbl.startTransTable();
		short savedLfStart = stArr['\n'];
		stArr['\n'] = 5;
		tbl.stateMeta[5] |= FlatLexerTable.FLAG_SEALED_EXIT;
		byte[] sealedLb = "\nllp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(tbl, sealedLb, 0, sealedLb.length, fx.interp, bothFlags, -1, out)));
		tbl.stateMeta[5] &= ~FlatLexerTable.FLAG_SEALED_EXIT;
		stArr['\n'] = savedLfStart;

		// 7. Overflows:
		//    a) handleComplexToken KIND_PLAIN len >= 256 -> L421-422 STOP_OVERFLOW
		byte[] longPlain = new byte[270];
		Arrays.fill(longPlain, (byte) 'a');
		longPlain[1] = '\n';
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(runScan(tbl, longPlain, 0, longPlain.length, fx.interp, bothFlags, -1, out)));

		//    b) walkWithLineBreaks acceptCol >= 2048 -> L307-308 WALK_SLOW -> STOP_SLOW
		byte[] wideLine = new byte[2100];
		wideLine[0] = 'a';
		wideLine[1] = '\n';
		Arrays.fill(wideLine, 2, wideLine.length, (byte) 'a');
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(tbl, wideLine, 0, wideLine.length, fx.interp, bothFlags, -1, out)));

		//    c) advanceLineSelfLoop lineDelta >= 16384 -> L198-199 -> L241-242 WALK_SLOW -> STOP_SLOW
		byte[] manyLines = new byte[16400];
		manyLines[0] = 'b';
		Arrays.fill(manyLines, 1, manyLines.length, (byte) '\n');
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(tbl, manyLines, 0, manyLines.length, fx.interp, bothFlags, -1, out)));
	}

	@Test
	public void testLeadingRunsHiddenSkipChannelsAndStopCodes() {
		Fixture fx = new Fixture();
		long[] out = new long[32];
		int bothFlags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int skipOnlyFlags = FlatLexerTable.FLAG_SKIP_ELIGIBLE;
		int hiddenOnlyFlags = FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;

		// 1. leadingSpaceTabOnly mode with ' ', '\t', and trailing spaces
		long spaceTabMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable stTbl = buildSyntheticTable(fx, true, spaceTabMask, true, true, 0L, -1, true, 0, false);
		byte[] stData = "\t p  \tp  ".getBytes(StandardCharsets.ISO_8859_1);
		long rSt = runScan(stTbl, stData, 0, stData.length, fx.interp, bothFlags, 0, out);
		assertTrue(countOf(rSt) >= 2);

		// 2. Extended skip mode with crFree=false and '\r' without '\n' in mask (scanLeadingRun L329-348, scanChunk L543-546)
		long skipNoLfMask = (1L << ' ') | (1L << '\r');
		FlatLexerTable crTbl = buildSyntheticTable(fx, true, skipNoLfMask, false, false, 0L, -1, false, 0, false);
		byte[] crData1 = " \rp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(crTbl, crData1, 0, crData1.length, fx.interp, bothFlags, 0, out)));
		byte[] crData2 = "\r\np".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(crTbl, crData2, 0, crData2.length, fx.interp, bothFlags, 0, out)));
		byte[] crData3 = "\r".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(crTbl, crData3, 0, crData3.length, fx.interp, bothFlags, 0, out)));

		// Extended skip with '\n' + '\r' in mask hitting lineDelta >= 16384 in scanLeadingRun (L344 false!)
		long skipFullMask = (1L << ' ') | (1L << '\n') | (1L << '\r');
		FlatLexerTable lfSkipTbl = buildSyntheticTable(fx, true, skipFullMask, true, false, 0L, -1, true, 0, false);
		byte[] hugeSkip = new byte[16400];
		Arrays.fill(hugeSkip, 0, 16390, (byte) '\n');
		hugeSkip[16390] = 'p';
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(runScan(lfSkipTbl, hugeSkip, 0, hugeSkip.length, fx.interp, bothFlags, 0, out)));

		// 3. Channel emit & discard paths (L505-507, L626-639, L442)
		int emitWord = ((7 + 1) << 2) | 1;
		FlatLexerTable hidTbl = buildSyntheticTable(fx, false, 0L, true, false,
			(1L << ' ') | (1L << '\n'), 1, true, emitWord, false);
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		byte[] hidData = " hh kk p".getBytes(StandardCharsets.ISO_8859_1);
		long rHid = runScan(hidTbl, hidData, 0, hidData.length, fx.interp, bothFlags, -1, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rHid));
		assertTrue(countOf(rHid) >= 3);

		// High channel ch=4 > 3 -> L628 false -> handleComplexToken -> packNonPlain returns -3L -> STOP_OVERFLOW (L442 true)
		byte[] highCh = "HHp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(runScan(hidTbl, highCh, 0, highCh.length, fx.interp, bothFlags, -1, out)));

		// KIND_SLOW -> handleComplexToken -> packNonPlain returns -1L -> STOP_SLOW (L442 false)
		byte[] slowTok = "wwp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(hidTbl, slowTok, 0, slowTok.length, fx.interp, bothFlags, -1, out)));

		// Channel discard mode (keepChannel=0): 'hh' discarded in-place (L635-638), 'kk' with skipEligible=false (L634 false!)
		byte[] discData = "hhp".getBytes(StandardCharsets.ISO_8859_1);
		long rDisc = runScan(hidTbl, discData, 0, discData.length, fx.interp, hiddenOnlyFlags, 0, out);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rDisc));
		assertEquals(1, countOf(rDisc));

		// KIND_SKIP with skipEligible == false -> falls into handleComplexToken -> STOP_SLOW!
		byte[] skipInelig = "kkp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(hidTbl, skipInelig, 0, skipInelig.length, fx.interp, hiddenOnlyFlags, 0, out)));

		// KIND_CHANNEL with hiddenEligible == false in discard mode -> L635 false -> handleComplexToken -> STOP_SLOW!
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(runScan(hidTbl, discData, 0, discData.length, fx.interp, skipOnlyFlags, 0, out)));

		// KIND_CHANNEL overflow (len >= 256) in emit mode -> handleComplexToken packNonPlain returns -3L -> STOP_OVERFLOW
		byte[] longHid = new byte[270];
		Arrays.fill(longHid, (byte) 'h');
		longHid[269] = 'p';
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(runScan(hidTbl, longHid, 0, longHid.length, fx.interp, bothFlags, -1, out)));

		// Non-safeCoords branch (L465): startLine near 1<<14
		fx.interp.setLine(16380);
		fx.interp.setCharPositionInLine(0);
		byte[] unsafeData = "ppppp".getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(runScan(hidTbl, unsafeData, 0, unsafeData.length, fx.interp, bothFlags, 0, out)));
	}
}
