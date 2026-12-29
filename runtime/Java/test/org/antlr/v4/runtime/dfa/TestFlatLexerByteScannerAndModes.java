/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildLexerMatchA;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.addPlusSetRule;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.buildFlatTable;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.charsOf;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.countOf;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.freezeOptimized;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaChannel;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaPlain;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaSkip;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaSlow;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newDirectLexer;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.repeatChar;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.scanBytes;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.scanStr;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.stopOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Cohesive unit and end-to-end tests for {@link FlatLexerByteScanner},
 * {@link FlatLexerTable} chunk specializations ({@code DirectSpaceTab},
 * {@code DirectExt}, {@code CompressedExt}, {@code General},
 * {@code CompressedEmitHidden}), {@link FlatLexerTableSupport}, and real-ATN
 * warmup/non-ASCII/overflow scans.
 */
public class TestFlatLexerByteScannerAndModes {

	private static final int NL_START_PLAIN = 0;
	private static final int NL_NON_PLAIN_TERM = 1;
	private static final int NL_TO_SKIP_STATE = 2;

	private static final class SynthEnv {
		final ATN atn;
		final DFA dfa;
		final DFAState s0;
		final LexerATNSimulator sim;
		final long[] out = new long[32];

		SynthEnv() {
			this.atn = buildLexerMatchA();
			this.dfa = atn.modeToDFA[0];
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
			this.s0 = new DFAState(dfa, cs.clone(true));
			this.s0.stateNumber = 0;
			this.dfa.s0.set(this.s0);
			this.sim = new LexerATNSimulator(atn);
		}

		void resetPos(int line, int col) {
			setPos(sim, line, col);
		}

		void assertStr(FlatLexerTable tbl, String s, int ch, boolean skip, boolean hid, int expStop) {
			assertEquals(expStop, stopOf(scanStr(tbl, s, 0, sim, ch, skip, hid, out)));
		}

		void assertStrAll(FlatLexerTable tbl, int ch, int expStop, String... inputs) {
			for (String s : inputs) {
				assertStr(tbl, s, ch, true, true, expStop);
			}
		}

		void assertBytes(FlatLexerTable tbl, byte[] bs, int ch, boolean skip, boolean hid, int expStop) {
			assertEquals(expStop, stopOf(scanBytes(tbl, bs, 0, bs.length, sim, ch, skip, hid, out)));
		}

		void assertByteStrAll(FlatLexerTable tbl, int ch, int expStop, String... inputs) {
			for (String s : inputs) {
				assertBytes(tbl, iso(s), ch, true, true, expStop);
			}
		}
	}

	private static FlatLexerTable buildSynth(SynthEnv env, boolean direct,
											 long skipLo, boolean skipCrFree, boolean spaceTabOnly,
											 long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord,
											 int nlMode) {
		int numStates = 16;
		int[] meta = new int[numStates + 1];
		long[] selfMasks = new long[(numStates + 1) << 1];
		int eofErr = FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = metaPlain(1, eofErr);
		meta[3] = eofErr;
		meta[4] = metaPlain(2, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | eofErr);
		selfMasks[(4 << 1) | 1] = 1L << ('s' - 64);
		meta[5] = metaPlain(3, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | eofErr);
		selfMasks[(5 << 1) | 1] = 1L << ('l' - 64);
		meta[6] = metaPlain(4, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | eofErr);
		selfMasks[(6 << 1) | 1] = 1L << ('r' - 64);
		meta[7] = metaPlain(5, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | eofErr);
		selfMasks[(7 << 1) | 1] = 1L << ('b' - 64);
		meta[8] = metaPlain(6, eofErr);
		meta[9] = metaSkip(eofErr);
		meta[10] = metaChannel(7, 1, eofErr);
		meta[11] = metaChannel(8, 4, eofErr);
		meta[12] = metaSlow(eofErr);
		meta[13] = metaChannel(9, 0, eofErr);
		meta[14] = 0;
		meta[15] = metaPlain(10, FlatLexerTable.FLAG_SEALED_EXIT | eofErr);
		meta[16] = metaPlain(11, eofErr);

		short[] st = new short[128];
		st['a'] = 2;
		st['n'] = 3;
		st['s'] = 4;
		st['l'] = 5;
		st['r'] = 6;
		st['b'] = 7;
		st['k'] = 9;
		st['h'] = 10;
		st['H'] = 11;
		st['w'] = 12;
		st['Z'] = 13;
		st['x'] = 14;
		st['W'] = 15;
		st['N'] = 16;
		st['\t'] = 9;
		st['Q'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 4);
		st['p'] = (short) (-1 - 1);
		st['1'] = (short) (-2 - 1);
		st['q'] = (short) (FlatLexerTable.START_PLAIN_MIN - 1);
		st['!'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 9);
		st['X'] = FlatLexerTable.EDGE_ERROR;
		if (nlMode == NL_NON_PLAIN_TERM) {
			st['\n'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 10);
			st['\r'] = st['\n'];
		}
		else if (nlMode == NL_TO_SKIP_STATE) {
			st['\n'] = 9;
			st['\r'] = 9;
		}
		else {
			st['\n'] = (short) -(FlatLexerTable.START_PLAIN_LF_BASE + 1);
			st['\r'] = 2;
		}

		short[] raw = new short[(numStates + 1) << 7];
		Arrays.fill(raw, 2 << 7, (numStates + 1) << 7, FlatLexerTable.EDGE_ERROR);
		raw[(2 << 7) | 'a'] = 2;
		raw[(2 << 7) | '\n'] = 2;
		raw[(2 << 7) | '\r'] = 2;
		raw[(2 << 7) | 'z'] = (short) (-8 - 1);
		raw[(2 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		raw[(2 << 7) | 'k'] = 9;
		raw[(3 << 7) | 'y'] = 2;
		raw[(3 << 7) | '\n'] = 3;
		raw[(3 << 7) | '\r'] = (short) (-8 - 1);
		raw[(3 << 7) | 't'] = (short) (-8 - 1);
		raw[(3 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		raw[(4 << 7) | 's'] = 4;
		raw[(5 << 7) | 'l'] = 5;
		raw[(5 << 7) | '\n'] = 5;
		raw[(5 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;
		raw[(6 << 7) | 'r'] = 6;
		raw[(6 << 7) | '\r'] = 6;
		raw[(7 << 7) | 'b'] = 7;
		raw[(7 << 7) | '\n'] = 7;
		raw[(7 << 7) | '\r'] = 7;
		raw[(9 << 7) | 'k'] = 9;
		raw[(9 << 7) | '\n'] = 9;
		raw[(9 << 7) | '\r'] = 9;
		raw[(10 << 7) | 'h'] = 10;
		raw[(10 << 7) | '\n'] = 10;
		raw[(10 << 7) | '\r'] = 10;
		raw[(11 << 7) | 'H'] = 11;
		raw[(12 << 7) | 'w'] = 12;
		raw[(13 << 7) | 'Z'] = 13;
		raw[(14 << 7) | 'y'] = 2;
		raw[(14 << 7) | '\n'] = (short) (-8 - 1);
		raw[(14 << 7) | '\r'] = (short) (-8 - 1);
		raw[(15 << 7) | 'W'] = 15;
		raw[(16 << 7) | '\n'] = 16;
		raw[(16 << 7) | '\r'] = 16;

		return buildFlatTable(env.dfa, env.s0, direct, numStates, st, raw, meta, selfMasks,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
	}

	private static byte[] iso(String s) {
		return s.getBytes(StandardCharsets.ISO_8859_1);
	}

	private static void setPos(LexerATNSimulator sim, int line, int col) {
		sim.setLine(line);
		sim.setCharPositionInLine(col);
	}

	@Test
	public void testSyntheticByteScannerWalksSelfLoopsLineBreaksAndChannels() {
		SynthEnv env = new SynthEnv();

		for (boolean direct : new boolean[] { true, false }) {
			FlatLexerTable tbl = buildSynth(env, direct, 0L, true, false, 0L, -1, true, 0, NL_START_PLAIN);
			env.resetPos(1, 0);
			long r1 = scanBytes(tbl, iso("aaazsssp\nQss"), 0, 12, env.sim, 0, true, true, env.out);
			assertEquals(FlatLexerTable.STOP_EOF, stopOf(r1));
			assertTrue(countOf(r1) >= 4);
			env.assertByteStrAll(tbl, 0, FlatLexerTable.STOP_SLOW, "nx", "n");
			env.assertByteStrAll(tbl, 0, FlatLexerTable.STOP_MISS, "am", "ss\u00e9", "\u00e9");

			env.resetPos(1, 0);
			long rLb = scanBytes(tbl, iso("a\na\r\na\ra"), 0, 8, env.sim, 0, true, true, env.out);
			assertEquals(FlatLexerTable.STOP_EOF, stopOf(rLb));
			assertEquals(1, countOf(rLb));
			assertEquals(4, env.sim.getLine());
		}

		FlatLexerTable tbl = buildSynth(env, true, 0L, true, false, 0L, -1, true, 0, NL_NON_PLAIN_TERM);
		env.resetPos(1, 0);
		env.assertByteStrAll(tbl, -1, FlatLexerTable.STOP_EOF, "l\nl\rp", "r\rr\r\np", "n\n\rp", "n\n\r\np", "n\ntp", "a\na");
		env.assertByteStrAll(tbl, -1, FlatLexerTable.STOP_MISS, "l\nm", "l\n\u00e9");

		env.resetPos(1, 0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanBytes(tbl, iso("b\nb\r\nb\rb"), 0, 8, env.sim, -1, true, true, env.out)));
		assertEquals(4, env.sim.getLine());

		env.resetPos(1, 0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanBytes(tbl, iso("\n\r\r\n!p"), 0, 6, env.sim, -1, true, true, env.out)));
		assertEquals(4, env.sim.getLine());

		tbl.stateMeta[2] &= ~FlatLexerTable.FLAG_EOF_ERROR;
		env.assertBytes(tbl, iso("a\n"), -1, true, true, FlatLexerTable.STOP_MISS);
		tbl.stateMeta[2] |= FlatLexerTable.FLAG_EOF_ERROR;

		short[] stArr = tbl.startTransTable();
		short savedLf = stArr['\n'];
		stArr['\n'] = 5;
		tbl.stateMeta[5] |= FlatLexerTable.FLAG_SEALED_EXIT;
		env.assertBytes(tbl, iso("\nllp"), -1, true, true, FlatLexerTable.STOP_EOF);
		tbl.stateMeta[5] &= ~FlatLexerTable.FLAG_SEALED_EXIT;
		stArr['\n'] = savedLf;

		env.assertBytes(tbl, iso("a\n" + repeatChar('a', 268)), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertByteStrAll(tbl, -1, FlatLexerTable.STOP_SLOW, "a\n" + repeatChar('a', 2098), "b" + repeatChar('\n', 16399));

		long stMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable stTbl = buildSynth(env, true, stMask, true, true, 0L, -1, true, 0, NL_START_PLAIN);
		assertTrue(countOf(scanBytes(stTbl, iso("\t p  \tp  "), 0, 9, env.sim, 0, true, true, env.out)) >= 2);

		FlatLexerTable crTbl = buildSynth(env, true, (1L << ' ') | (1L << '\r'), false, false, 0L, -1, false, 0, NL_NON_PLAIN_TERM);
		env.assertByteStrAll(crTbl, 0, FlatLexerTable.STOP_EOF, " \rp", "\r\np");
		env.assertBytes(crTbl, iso("\r"), 0, true, true, FlatLexerTable.STOP_SLOW);

		FlatLexerTable lfSkipTbl = buildSynth(env, true, (1L << ' ') | (1L << '\n') | (1L << '\r'), true, false, 0L, -1, true, 0, NL_START_PLAIN);
		env.assertBytes(lfSkipTbl, iso(repeatChar('\n', 16390) + "p"), 0, true, true, FlatLexerTable.STOP_OVERFLOW);

		int emitWord = ((7 + 1) << 2) | 1;
		FlatLexerTable hidTbl = buildSynth(env, false, 0L, true, false, (1L << ' ') | (1L << '\n'), 1, true, emitWord, NL_START_PLAIN);
		env.resetPos(1, 0);
		env.assertBytes(hidTbl, iso(" hh kk p"), -1, true, true, FlatLexerTable.STOP_EOF);
		env.assertByteStrAll(hidTbl, -1, FlatLexerTable.STOP_OVERFLOW, "HHp", repeatChar('h', 269) + "p");
		env.assertBytes(hidTbl, iso("wwp"), -1, true, true, FlatLexerTable.STOP_SLOW);
		assertEquals(1, countOf(scanBytes(hidTbl, iso("hhp"), 0, 3, env.sim, 0, false, true, env.out)));
		env.assertBytes(hidTbl, iso("kkp"), 0, false, true, FlatLexerTable.STOP_SLOW);
		env.assertBytes(hidTbl, iso("hhp"), 0, true, false, FlatLexerTable.STOP_SLOW);
		env.resetPos(16380, 0);
		env.assertBytes(hidTbl, iso("ppppp"), 0, true, true, FlatLexerTable.STOP_EOF);
	}

	@Test
	public void testSyntheticStringScanModesDirectExtCompressedExtGeneralAndHighOffsets() {
		SynthEnv env = new SynthEnv();
		long stMask = (1L << ' ') | (1L << '\t');
		long skipCrFreeMask = stMask | (1L << '\n');
		long skipWithCrMask = stMask | (1L << '\r');
		int emitWord = ((7 + 1) << 2) | 1;

		FlatLexerTable directSt = buildSynth(env, true, stMask, true, true, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compSt = buildSynth(env, false, stMask, true, true, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable directExtCrFree = buildSynth(env, true, skipCrFreeMask, true, false, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable directExtCr = buildSynth(env, true, skipWithCrMask, false, false, 0L, -1, false, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compExtCrFree = buildSynth(env, false, skipCrFreeMask, true, false, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compExtCr = buildSynth(env, false, skipWithCrMask, false, false, 0L, -1, false, 0, NL_TO_SKIP_STATE);
		FlatLexerTable directExtEmit = buildSynth(env, true, 0L, true, false, (1L << ' ') | (1L << '\r'), 1, false, emitWord, NL_START_PLAIN);
		FlatLexerTable compExtEmit = buildSynth(env, false, 0L, true, false, (1L << ' ') | (1L << '\r'), 1, false, emitWord, NL_START_PLAIN);
		FlatLexerTable noLead = buildSynth(env, true, 0L, true, false, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable hidOnly = buildSynth(env, false, 0L, true, false, stMask, 1, true, emitWord, NL_TO_SKIP_STATE);

		// 1. DirectSpaceTab, DirectExt, CompressedExt, General, HiddenEmit, channel filtering
		env.resetPos(1, 0);
		env.assertStrAll(directSt, 0, FlatLexerTable.STOP_EOF, " kk ss\rp", "\np", "\rp", "hp");
		env.assertStrAll(directSt, -1, FlatLexerTable.STOP_EOF, " p", "p");
		env.assertStr(directSt, " p", 0, true, false, FlatLexerTable.STOP_EOF);
		env.assertStr(directSt, " p", 0, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(directSt, " p", 0, false, false, FlatLexerTable.STOP_SLOW);
		env.assertStr(directSt, "k", 0, true, true, FlatLexerTable.STOP_SLOW);
		env.assertStrAll(directSt, 0, FlatLexerTable.STOP_OVERFLOW, repeatChar('a', 265), repeatChar('s', 260));

		env.assertStrAll(directExtCrFree, 0, FlatLexerTable.STOP_EOF, " 1", "  p", " \rp", "\np", "\rp");
		env.assertStrAll(directExtCrFree, -1, FlatLexerTable.STOP_EOF, " 1", " \r1", "\n1", "N\r");
		env.assertStrAll(directExtCrFree, 0, FlatLexerTable.STOP_SLOW, " ", " \u00e9", " q", "q");
		env.assertStr(directExtCrFree, " x", 0, true, true, FlatLexerTable.STOP_MISS);
		env.assertStr(directExtCrFree, "k1", 0, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(directExtCrFree, "W\r", -1, true, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(directExtCrFree, repeatChar('s', 260), 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(directExtCr, " \rp", 0, true, true, FlatLexerTable.STOP_EOF);
		env.assertStr(noLead, "p", 0, true, true, FlatLexerTable.STOP_EOF);
		env.assertStr(hidOnly, " p", 0, false, true, FlatLexerTable.STOP_EOF);

		env.assertStrAll(compExtCrFree, 0, FlatLexerTable.STOP_EOF, " \nkk hh ss\r\np", " 1", " \r1", "hp");
		env.assertStrAll(compExtCrFree, -1, FlatLexerTable.STOP_EOF, "\n1", "l\nl\rp", "x\np", "x\rp", "x\r\np");
		env.assertStrAll(compExtCrFree, 0, FlatLexerTable.STOP_SLOW, " ", "ZZ kk");
		env.assertStr(compExtCrFree, "k1", -1, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(compExtCrFree, "hp", 1, true, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(compExtCr, "\tp", 0, true, false, FlatLexerTable.STOP_EOF);
		env.assertStr(compExtCr, " \rp", 0, true, true, FlatLexerTable.STOP_EOF);
		env.assertStrAll(compExtCr, 0, FlatLexerTable.STOP_SLOW, " \u00e9", "q", "k");
		env.assertStrAll(compExtCr, -1, FlatLexerTable.STOP_SLOW, "k", "nz");
		env.assertStr(compExtCr, "s\u00e9", -1, true, true, FlatLexerTable.STOP_MISS);

		env.assertStr(compSt, "\tp", -1, true, true, FlatLexerTable.STOP_EOF);
		assertTrue(countOf(scanStr(compSt, " \t kk p  ", 0, env.sim, 0, true, true, env.out)) >= 1);
		env.assertStr(compSt, "  ", 0, true, true, FlatLexerTable.STOP_SLOW);

		// Hidden-emit string modes (covers scanChunkGeneral non-ASCII/KIND_SKIP/KIND_CHANNEL AND scanChunkCompressedEmitHidden)
		env.assertStrAll(directExtEmit, -1, FlatLexerTable.STOP_EOF, " \r\nhh\np", " \r\nhh p", "", "kkp");
		env.assertStr(directExtEmit, "\u00e9", -1, true, true, FlatLexerTable.STOP_MISS);
		env.assertStr(directExtEmit, "kkp", -1, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(directExtEmit, "kk", -1, true, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(directExtEmit, "HHp", -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(compExtEmit, " \rhh kk p", 0, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(compExtEmit, " \rhh kk p", 0, true, false, FlatLexerTable.STOP_SLOW);
		env.assertStr(compExtEmit, " \r\np", 0, true, true, FlatLexerTable.STOP_EOF);
		env.assertStrAll(compExtEmit, -1, FlatLexerTable.STOP_SLOW, " \r\nhh kk", "q", "nz");
		env.assertStr(compExtEmit, "kkp", -1, false, true, FlatLexerTable.STOP_SLOW);
		env.assertStr(compExtEmit, "HHp", -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(compExtEmit, "h", 0, true, true, FlatLexerTable.STOP_SLOW);

		// 2. Sealed exit on '\r'/'\u00e9', walkWithLineBreaks, advanceLineSelfLoop, scanLeadingRun, packNonPlain, isLineBreak
		env.assertStrAll(directExtCr, 0, FlatLexerTable.STOP_SLOW, "s\r", "h");
		env.assertStr(directExtCr, "s\u00e9", 0, true, true, FlatLexerTable.STOP_MISS);
		env.assertStrAll(directExtCr, -1, FlatLexerTable.STOP_SLOW, " \u00e9", "q", "nz");
		env.assertStrAll(directExtCr, -1, FlatLexerTable.STOP_EOF, "\tp", "N\r\np", "b\rp");

		FlatLexerTable compPlainNl = buildSynth(env, false, skipCrFreeMask, false, false, 0L, -1, false, 0, NL_START_PLAIN);
		compPlainNl.stateMeta[5] |= FlatLexerTable.FLAG_SEALED_EXIT;
		env.assertStr(compPlainNl, "l\nl\r", -1, true, true, FlatLexerTable.STOP_EOF);
		compPlainNl.stateMeta[5] &= ~FlatLexerTable.FLAG_SEALED_EXIT;
		env.assertStr(compExtCrFree, "a\n" + repeatChar('a', 265), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStrAll(compExtCrFree, -1, FlatLexerTable.STOP_SLOW, "a\n" + repeatChar('a', 2100), "b" + repeatChar('\n', 16395));
		env.assertStr(directExtCrFree, "N" + repeatChar('\n', 16385) + "p", -1, true, true, FlatLexerTable.STOP_SLOW);

		FlatLexerTable skipLfTbl = buildSynth(env, true, (1L << ' ') | (1L << '\n') | (1L << '\r'), false, false, 0L, -1, false, 0, NL_TO_SKIP_STATE);
		env.assertStr(skipLfTbl, repeatChar('\n', 16390) + "p", -1, true, true, FlatLexerTable.STOP_SLOW);

		long maskCrNoLf = (1L << '\r') | (1L << ' ');
		for (String s : new String[] { "\r\np", " \r\np", "\rp", " \rp" }) {
			assertTrue(FlatLexerLineBreakWalker.scanLeadingRun(s, s.length(), 0, maskCrNoLf, true) >= 0L);
		}
		assertEquals(-1L, FlatLexerLineBreakWalker.scanLeadingRun(repeatChar('\n', 16395) + "p", 16396, 0, (1L << '\n'), true));

		long[] scratch = new long[1];
		int baseBoth = ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1;
		int baseNoSkip = (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(scratch, metaSkip(0), baseNoSkip, (2L << 32), 5, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(scratch, metaSkip(0), baseBoth, (5L << 32), 5, 1L << 32));
		assertEquals(-FlatLexerTable.STOP_SLOW, FlatLexerTableSupport.packNonPlain(scratch, metaChannel(6, 1, 0), baseBoth, (5L << 32), 5, 1L << 32));
		assertEquals(1, FlatLexerTableSupport.packNonPlain(scratch, metaChannel(6, 0, 0), baseBoth, (2L << 32), 5, 1L << 32));
		assertFalse(FlatLexerLineBreakWalker.isLineBreak("a", 1, 0, 'a'));
		assertFalse((Boolean) invokeStatic(FlatLexerByteScanner.class, "isLineBreak",
			new Class<?>[] { byte[].class, int.class, int.class, int.class }, new byte[] { 'a' }, 1, 0, (int) 'a'));

		// 3. Unsafe coords, remaining byte-scanner branches, and high pos >= (1 << 20) 1 MiB buffer
		env.resetPos(-1, 0);
		env.assertStr(directSt, "p", 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertBytes(directExtCr, iso("p"), 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.resetPos(1, 1030);
		env.assertStr(directSt, "p", 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(directExtCrFree, "p", -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.resetPos(1, 2100);
		env.assertStr(compExtCr, "p", 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(directExtCr, "s\rp", -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertBytes(directExtCr, iso("N\np"), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.resetPos(1, -1);
		env.assertStr(directExtCr, "N\np", -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertBytes(directExtCr, iso("N\np"), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.resetPos(16380, 0);
		env.assertStr(directSt, "pp", 0, true, true, FlatLexerTable.STOP_EOF);
		env.assertStr(directExtEmit, repeatChar('a', 265), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertStr(compExtEmit, repeatChar('a', 265), -1, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.resetPos((1 << 19) - 2, 0);
		env.assertStr(directSt, "pppp", 0, true, true, FlatLexerTable.STOP_OVERFLOW);
		env.assertBytes(directSt, iso("pppp"), 0, true, true, FlatLexerTable.STOP_OVERFLOW);

		env.resetPos(1, 0);
		env.assertByteStrAll(directExtCrFree, 0, FlatLexerTable.STOP_SLOW, "xx", " ");
		env.assertByteStrAll(directExtCrFree, 0, FlatLexerTable.STOP_EOF, "W", " 1", " \r1", "hp");
		env.assertBytes(directExtCrFree, iso("W\rp"), -1, true, true, FlatLexerTable.STOP_EOF);
		env.assertBytes(directExtCrFree, iso("hp"), 1, true, true, FlatLexerTable.STOP_SLOW);
		env.assertBytes(directExtCrFree, iso("x\u00e9"), 0, true, true, FlatLexerTable.STOP_MISS);
		env.assertBytes(directExtCrFree, iso("W\u00e9"), -1, true, true, FlatLexerTable.STOP_MISS);
		env.assertBytes(directExtCrFree, iso("N" + repeatChar('\n', 16385) + "p"), -1, true, true, FlatLexerTable.STOP_SLOW);
		env.assertBytes(directExtCr, iso("k"), 0, true, true, FlatLexerTable.STOP_SLOW);
		env.assertByteStrAll(directExtCr, 0, FlatLexerTable.STOP_EOF, "\tp", " \rp");
		env.assertBytes(directExtCr, iso("N\r\np"), -1, true, true, FlatLexerTable.STOP_EOF);
		directExtCr.stateMeta[4] &= ~FlatLexerTable.FLAG_EOF_ERROR;
		env.assertBytes(directExtCr, iso("s\u00e9"), 0, true, true, FlatLexerTable.STOP_MISS);
		directExtCr.stateMeta[4] |= FlatLexerTable.FLAG_EOF_ERROR;

		int base = (1 << 20) - 4;
		char[] hiC = new char[base + 16];
		byte[] hiB = new byte[base + 16];
		Arrays.fill(hiC, base, base + 8, ' ');
		Arrays.fill(hiB, base, base + 8, (byte) ' ');
		char[] tail = { 'b', '\n', 'N', '\n', 'p' };
		for (int i = 0; i < tail.length; i++) {
			hiC[base + 8 + i] = tail[i];
			hiB[base + 8 + i] = (byte) tail[i];
		}
		int hiLim = base + 13;
		String hiStr = new String(hiC, 0, hiLim);
		for (int off : new int[] { base, base + 8, base + 10 }) {
			assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directExtCrFree, hiStr, off, env.sim, -1, true, true, env.out)));
			assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanBytes(directExtCrFree, hiB, off, hiLim, env.sim, -1, true, true, env.out)));
		}
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(directSt, hiStr, base + 12, env.sim, 0, true, true, env.out)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanBytes(directSt, hiB, base + 12, hiLim, env.sim, 0, true, true, env.out)));
	}

	@Test
	public void testRealAtnWarmupNonAsciiSpaceSkipMultiOrComplexAndCoordOverflow() {
		long[] page = new long[256];
		IntervalSet spTab = charsOf(' ', '\t');
		IntervalSet spTabNl = charsOf(' ', '\t', '\n');

		// 1. ID-only leading non-ASCII
		ATN idOnlyAtn = buildSimpleAtn(1, null, false);
		List<String> idOnlyNames = Arrays.asList("ID");
		boolean idOnlyReady = tryWarmLexer(idOnlyAtn, "abc def abc def ", idOnlyNames, 8, 64, 64);
		DFA idOnlyDfa = idOnlyAtn.modeToDFA[0];
		LexerATNSimulator idProbe = newLexerInterp(idOnlyAtn, "\u00e9abc", idOnlyNames).getInterpreter();
		int p0 = FlatLexerTable.packPageParams(0, 16, 0, -1);
		if (idOnlyReady) {
			assertEquals(FlatLexerTable.STOP_MISS, stopOf(idOnlyDfa.scanFlatStringPage("\u00e9abc", page, 0, idProbe, p0)));
		}
		else {
			assertEquals(-1L, idOnlyDfa.scanFlatStringPage("abc", page, 0, idProbe, p0));
		}

		// 2. ID + WS(space/tab skip) trailing-space warmup (covers CodePointFrontierScanner & CodePointLexerRunner)
		ATN wsAtn = buildSimpleAtn(2, spTab, false, LexerSkipAction.INSTANCE);
		assertTrue(tryWarmLexer(wsAtn, "abc def abc def ", Arrays.asList("ID", "WS"), 10, 64, 128));

		// 3. ID + WS(skip with \n) + CMT(hidden) warmup (covers CodePointFrontierScanner extended space fast-skip)
		ATN hAtn = buildSimpleAtn(3, spTabNl, true, LexerSkipAction.INSTANCE, new LexerChannelAction(1));
		List<String> hNames = Arrays.asList("ID", "WS", "CMT");
		assertTrue(tryWarmLexer(hAtn, repeat("abc //x\n def ", 3), hNames, 8, 64, 256));
		int bothP = FlatLexerTable.packPageParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		assertTrue(countOf(hAtn.modeToDFA[0].scanFlatStringPage("  abc //x\n", page, 0,
			newLexerInterp(hAtn, "  abc //x\n", hNames).getInterpreter(), bothP)) >= 1);

		// 4. ID + NL + WS(skip) direct Lexer warmup, compact decode, non-ASCII, overflow, CodePointTokenBatcher EOF/partial paths
		AtnBuilder b2 = AtnBuilder.lexer(128);
		TokensStartState ts2 = b2.mode("DEFAULT_MODE");
		addRangeLoopRule(b2, ts2, 0, 1, 'a', 'z');
		addAtomRule(b2, ts2, 1, 2, '\n');
		addSetActionLoopRule(b2, ts2, 2, 3, spTab, 0);
		b2.lexerActions(LexerSkipAction.INSTANCE);
		ATN miniAtn = b2.buildRaw();
		Lexer miniLex = newDirectLexer(miniAtn, "a b\n", false);
		String miniWarm = repeat("abc \t xyz\n", 400);
		for (int r = 0; r < 4; r++) {
			miniLex.setInputStream(CharStreams.fromString(miniWarm));
			new CommonTokenStream(miniLex).fill();
		}
		DFA miniDfa = miniAtn.modeToDFA[0];
		assertNotNull(miniDfa.rawFlatLexer());
		assertEquals(2, fillDirect(miniAtn, "abc ").size());
		assertTrue(fillDirect(miniAtn, "abc \u00e9 def").size() >= 3);
		CommonTokenStream oneTokCts = new CommonTokenStream(newDirectLexer(miniAtn, "abc", true));
		assertEquals(1, oneTokCts.LA(1));
		assertEquals(Token.EOF, oneTokCts.LA(2));

		LexerATNSimulator miniSim = miniLex.getInterpreter();
		int skipParams = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_SKIP_ELIGIBLE, -1);
		setPos(miniSim, 1, 0);
		assertEquals(2, countOf(miniDfa.scanFlatStringPage(" a\n", page, 0, miniSim, skipParams)));
		assertCompactRecord(page[0], 1, 1, 1, 1, 1);
		assertCompactRecord(page[1], 2, 1, 2, 1, 2);
		for (String miss : new String[] { " \u00e9", "\u00e9ab", "aaa\u00e9", "ab \u00e9" }) {
			setPos(miniSim, 1, 0);
			assertEquals(FlatLexerTable.STOP_MISS, stopOf(miniDfa.scanFlatStringPage(miss, page, 0, miniSim, skipParams)));
		}
		for (int[] coords : new int[][] { { 17000, 0 }, { 1, 1100 } }) {
			setPos(miniSim, coords[0], coords[1]);
			assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(miniDfa.scanFlatStringPage("\n", page, 0, miniSim, skipParams)));
			assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(miniDfa.scanFlatStringPage("abc ", page, 0, miniSim, skipParams)));
		}

		// 5. Wide 133-rule compressed lexer warmup + non-ASCII + nextToken()
		AtnBuilder b3 = AtnBuilder.lexer(200);
		TokensStartState ts3 = b3.mode("DEFAULT_MODE");
		List<String> wideNames = new ArrayList<String>();
		for (int i = 0; i < 130; i++) {
			wideNames.add("T" + i);
			int[] kw = i >= 10
				? new int[] { 'k', 'w', '0' + (i % 10), 'a' + (i % 26) }
				: new int[] { 'k', 'w', '0' + (i % 10) };
			addAtomRule(b3, ts3, i, i + 1, kw);
		}
		wideNames.addAll(Arrays.asList("ID", "WS", "CMT"));
		addRangeLoopRule(b3, ts3, 130, 131, 'a', 'z');
		addSetActionLoopRule(b3, ts3, 131, 132, spTabNl, 0);
		addSlashCommentRule(b3, ts3, 132, 133, 1);
		b3.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(1));
		ATN wideAtn = b3.build();
		assertTrue(tryWarmLexer(wideAtn, "kw0 id //c\n  kw0 id //c\n  ", wideNames, 12, 80, 512));
		DFA wideDfa = wideAtn.modeToDFA[0];
		LexerATNSimulator wideSim = newLexerInterp(wideAtn, "id\u00e9", wideNames).getInterpreter();
		assertTrue(wideDfa.scanFlatStringPage("  id\u00e9 //c\n", page, 0, wideSim, bothP) != -1L);
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(wideDfa.scanFlatStringPage("\u00e9id", page, 0, wideSim, bothP)));
		assertTrue(countOf(wideDfa.scanFlatStringPage("kw0 id", page, 0, wideSim, bothP)) >= 1);
		LexerInterpreter fullLex = newLexerInterp(wideAtn, "kw1 id", wideNames);
		List<Integer> types = new ArrayList<Integer>();
		for (Token t = fullLex.nextToken(); t.getType() != Token.EOF; t = fullLex.nextToken()) {
			types.add(t.getType());
		}
		assertEquals(Integer.valueOf(2), types.get(0));
		assertTrue(types.contains(Integer.valueOf(131)));

		// 6. 6-rule multi-or-complex lexer + syncLex._token/_text + hidden WS activeExtendedMask
		AtnBuilder b4 = AtnBuilder.lexer(6);
		TokensStartState ts4 = b4.mode("DEFAULT_MODE");
		addRangeLoopRule(b4, ts4, 0, 1, 'a', 'z');
		addRangeLoopRule(b4, ts4, 1, 2, '0', '9');
		addAtomRule(b4, ts4, 2, 3, '(');
		addAtomRule(b4, ts4, 3, 4, '=', '=');
		addSetActionLoopRule(b4, ts4, 4, 5, charsOf(' ', '\t', '\r', '\n'), 0);
		addSlashCommentRule(b4, ts4, 5, 6, 0);
		b4.lexerActions(LexerSkipAction.INSTANCE);
		ATN mcAtn = b4.build();
		List<String> mcNames = Arrays.asList("ID", "NUM", "LP", "EQ", "WS", "CMT");
		assertTrue(tryWarmLexer(mcAtn, repeat(" ( 123 == //note \n abc \n ", 60), mcNames, 4, 64, 256));
		DFA mcDfa = mcAtn.modeToDFA[0];
		LexerATNSimulator mcSim = newLexerInterp(mcAtn, "( 123 == //note \n abc", mcNames).getInterpreter();
		assertEquals(4, countOf(mcDfa.scanFlatStringPage("( 123 == //note \n abc", page, 0, mcSim, skipParams)));
		assertCompactRecord(page[0], 0, 1, 3, 1, 0);
		assertCompactRecord(page[1], 2, 3, 2, 1, 2);
		assertCompactRecord(page[2], 6, 2, 4, 1, 6);
		assertCompactRecord(page[3], 18, 3, 1, 2, 1);
		setPos(mcSim, 1, 0);
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(mcDfa.scanFlatStringPage("123\u00e9", page, 0, mcSim, skipParams)));
		setPos(mcSim, 20000, 0);
		for (String ov : new String[] { "(", "123 ", "== " }) {
			assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(mcDfa.scanFlatStringPage(ov, page, 0, mcSim, skipParams)));
		}
		LexerInterpreter syncLex = newLexerInterp(mcAtn, "( 123 == abc", mcNames);
		syncLex._token = new CommonToken(1, "stale");
		syncLex._text = "stale";
		CommonTokenStream syncCts = new CommonTokenStream(syncLex);
		syncCts.fill();
		assertEquals(5, syncCts.size());
		assertNull(syncLex._token);
		assertNull(syncLex._text);

		ATN hidAtn = buildSimpleAtn(2, charsOf(' ', '\n'), false, new LexerChannelAction(Lexer.HIDDEN));
		List<String> hidNames = Arrays.asList("ID", "WS");
		assertTrue(tryWarmLexer(hidAtn, repeat("abc \n def ", 60), hidNames, 4, 64, 256));
		LexerATNSimulator hSim = newLexerInterp(hidAtn, " \nabc \ndef", hidNames).getInterpreter();
		int keepAll = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		int keepDef = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0);
		assertEquals(4, countOf(hidAtn.modeToDFA[0].scanFlatStringPage(" \nabc \ndef", page, 0, hSim, keepAll)));
		setPos(hSim, 1, 0);
		assertEquals(2, countOf(hidAtn.modeToDFA[0].scanFlatStringPage(" \nabc \ndef", page, 0, hSim, keepDef)));
	}

	@Test
	public void testRealAtnDirectCompressedAndCompressedEmitHiddenSpecializations() {
		ATN directAtn = buildWave5Atn(4, false, true);
		List<Token> directTokens = lexViaFlatTable(directAtn, repeat("foo bar\t+;\n", 120) + "end\n", -1, true, false);
		assertTrue(directTokens.size() > 400);
		assertEquals("foo", directTokens.get(0).getText());
		assertEquals("+", directTokens.get(2).getText());

		ATN compAtn = buildWave5Atn(52, false, false);
		List<Token> compTokens = lexViaFlatTable(compAtn, repeat("alpha \r\n\t beta + ;\n", 120) + "omega", -1, false, false);
		assertEquals("alpha", compTokens.get(0).getText());
		assertEquals(2, compTokens.get(1).getLine());

		ATN hiddenAtn = buildWave5Atn(52, true, false);
		String hiddenSrc = "id\r\nid2\r + ;\r\n" + repeat("id \n\t id2 + ;\r\n", 120) + "tail";
		List<Token> keepTokens = lexViaFlatTable(hiddenAtn, hiddenSrc, -1, false, true);
		assertEquals("id", keepTokens.get(0).getText());
		assertEquals("\r\n", keepTokens.get(1).getText());
		assertEquals("\r ", keepTokens.get(3).getText());
		assertEquals(Lexer.HIDDEN, keepTokens.get(1).getChannel());
		List<Token> discardTokens = lexViaFlatTable(hiddenAtn, hiddenSrc, Token.DEFAULT_CHANNEL, false, true);
		assertEquals("id2", discardTokens.get(1).getText());
		for (int i = 0; i < discardTokens.size() - 1; i++) {
			assertEquals(Token.DEFAULT_CHANNEL, discardTokens.get(i).getChannel());
		}

		long rec = FlatLexerTable.packCompactRecord(1234, 7, ((5 + 1) << 2) | 1, 42, 19);
		assertCompactRecord(rec, 1234, 7, 5, 42, 19);
		assertEquals(1, (int) ((rec >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0x3L));

		ATN chAtn = buildCompressedHiddenAtn(260);
		DFA chDfa = chAtn.modeToDFA[0];
		new CommonTokenStream(newDirectLexer(chAtn,
			"foo bar123 abcdef1234567890 if ; //note\n#x #a\r\n   \t  baz if ; //hi\n", false)).fill();
		FlatLexerTable tbl = chDfa.buildAndPublishFlatLexer(chDfa.s0.get());
		assertNull(tbl.directTrans);
		assertTrue(tbl.fastHiddenEmitWord != 0);

		String sample = "  \r\n\tfoo if; //note\n#x bar12 \n  baz";
		long[] out = new long[128];
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int params = FlatLexerTable.packPageParams(0, out.length, flags, -1);
		long res = tbl.scanPage(sample, out, 0, newDirectLexer(chAtn, sample, false).getInterpreter(), params);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(res));
		int count = countOf(res);
		assertTrue(count >= 10);
		CommonTokenStream flatCts = new CommonTokenStream(newDirectLexer(chAtn, sample, false));
		flatCts.fill();
		assertEquals(count + 1, flatCts.getTokens().size());

		for (String miss : new String[] { "foo\u00E9 bar", "\u00E9foo" }) {
			assertEquals(FlatLexerTable.STOP_MISS,
				stopOf(tbl.scanPage(miss, out, 0, newDirectLexer(chAtn, miss, false).getInterpreter(), params)));
		}

		String ovf = repeat("a; ", 400) + "abcdef1234567890;";
		Lexer lexOvf = newDirectLexer(chAtn, ovf, false);
		long[] ovfOut = new long[256];
		int pos = 0;
		int ovfStop = -1;
		while (pos < ovf.length()) {
			long r = tbl.scanPage(ovf, ovfOut, pos, lexOvf.getInterpreter(), FlatLexerTable.packPageParams(0, ovfOut.length, flags, -1));
			ovfStop = stopOf(r);
			int nextPos = (int) (r >>> 32);
			if (ovfStop != FlatLexerTable.STOP_FULL || nextPos <= pos) {
				break;
			}
			pos = nextPos;
		}
		assertEquals(FlatLexerTable.STOP_OVERFLOW, ovfStop);
	}

	private static void addAtomRule(AtnBuilder b, TokensStartState ts, int idx, int type, int... chars) {
		RuleStartState r = b.lexerRule(idx, type);
		eps(ts, r);
		b.chainAtoms(idx, r, r.stopState, chars);
	}

	private static void addRangeLoopRule(AtnBuilder b, TokensStartState ts, int idx, int type, int lo, int hi) {
		java.io.PrintStream origErr = org.antlr.v4.runtime.atn.ATNTestHelpers.muteErr();
		try {
			RuleStartState r = b.lexerRule(idx, type);
			BasicState mid = b.basic(idx);
			eps(ts, r);
			range(r, mid, lo, hi);
			range(mid, mid, lo, hi);
			eps(mid, r.stopState);
		}
		finally {
			System.setErr(origErr);
		}
	}

	private static void addSetActionLoopRule(AtnBuilder b, TokensStartState ts, int idx, int type, IntervalSet chars, int actIdx) {
		java.io.PrintStream origErr = org.antlr.v4.runtime.atn.ATNTestHelpers.muteErr();
		try {
			RuleStartState r = b.lexerRule(idx, type);
			BasicState mid = b.basic(idx);
			BasicState act = b.basic(idx);
			eps(ts, r);
			set(r, mid, chars);
			set(mid, mid, chars);
			action(mid, act, idx, actIdx, false);
			eps(act, r.stopState);
		}
		finally {
			System.setErr(origErr);
		}
	}

	private static void addSlashCommentRule(AtnBuilder b, TokensStartState ts, int idx, int type, int actIdx) {
		java.io.PrintStream origErr = org.antlr.v4.runtime.atn.ATNTestHelpers.muteErr();
		try {
			RuleStartState r = b.lexerRule(idx, type);
			BasicState c1 = b.basic(idx);
			BasicState c2 = b.basic(idx);
			BasicState c3 = b.basic(idx);
			BasicState act = b.basic(idx);
			eps(ts, r);
			atom(r, c1, '/');
			atom(c1, c2, '/');
			range(c2, c3, 'a', 'z');
			range(c3, c3, 'a', 'z');
			action(c3, act, idx, actIdx, false);
			eps(act, r.stopState);
		}
		finally {
			System.setErr(origErr);
		}
	}

	private static TokensStartState initAlnumWs(AtnBuilder b, IntervalSet ws) {
		TokensStartState ts = b.mode("DEFAULT_MODE");
		b.atn.defineDecisionState(ts);
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState mid = b.basic(0);
		PlusBlockStartState tail = b.plusLoop(0);
		ATNState loopEnd = tail.loopBackState.transition(1).target;
		eps(ts, r0);
		range(r0, mid, 'a', 'z');
		eps(mid, tail);
		eps(mid, r0.stopState);
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		set(tail, tail.endState, idChars);
		eps(loopEnd, r0.stopState);
		addPlusSetRule(b, ts, 1, 2, ws, 0);
		return ts;
	}

	private static ATN buildWave5Atn(int totalRules, boolean hiddenWs, boolean spaceTabOnly) {
		AtnBuilder b = AtnBuilder.lexer(totalRules);
		TokensStartState ts = initAlnumWs(b, spaceTabOnly ? charsOf(' ', '\t') : charsOf(' ', '\t', '\r', '\n'));
		addAtomRule(b, ts, 2, 3, '+');
		RuleStartState r3 = b.lexerRule(3, 4);
		atom(r3, r3.stopState, ';');
		if (spaceTabOnly) {
			atom(r3, r3.stopState, '\n');
		}
		eps(ts, r3);
		for (int i = 4; i < totalRules; i++) {
			addAtomRule(b, ts, i, i + 1, 0x0100 + i);
		}
		b.lexerActions(hiddenWs ? new LexerChannelAction(Lexer.HIDDEN) : LexerSkipAction.INSTANCE);
		ATN atn = b.buildRaw();
		freezeOptimized(atn);
		return atn;
	}

	private static ATN buildCompressedHiddenAtn(int totalRules) {
		AtnBuilder b = AtnBuilder.lexer(0);
		TokensStartState ts = initAlnumWs(b, charsOf(' ', '\t', '\r', '\n'));
		addAtomRule(b, ts, 2, 3, 'i', 'f');
		addAtomRule(b, ts, 3, 4, ';');
		addSlashCommentRule(b, ts, 4, 5, 0);
		RuleStartState r5 = b.lexerRule(5, 6);
		BasicState s1 = b.basic(5);
		BasicState sAct = b.basic(5);
		eps(ts, r5);
		atom(r5, s1, '#');
		range(s1, sAct, 'a', 'z');
		action(sAct, r5.stopState, 5, 1, false);
		StringBuilder extra = new StringBuilder();
		for (int i = 6; i < totalRules; i++) {
			int c0 = 'A' + ((i - 6) % 26);
			int c1 = '0' + (((i - 6) / 26) % 10);
			int c2 = 'a' + (((i - 6) / 260) % 26);
			addAtomRule(b, ts, i, i + 1, c0, c1, c2);
			extra.append((char) c0).append((char) c1).append((char) c2).append(' ');
		}
		b.lexerActions(new LexerChannelAction(Lexer.HIDDEN), LexerSkipAction.INSTANCE);
		ATN atn = b.buildRaw();
		freezeOptimized(atn);
		fillDirect(atn, extra.toString());
		return atn;
	}

	private static CommonTokenStream fillDirect(ATN atn, String text) {
		CommonTokenStream cts = new CommonTokenStream(newDirectLexer(atn, text, true));
		cts.fill();
		return cts;
	}

	private static List<Token> lexViaFlatTable(ATN atn, String text, int keepChannel,
											   boolean expectDirect, boolean expectHiddenEmit) {
		fillDirect(atn, text);
		DFA dfa = atn.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl);
		assertEquals(expectDirect, tbl.directTrans != null);
		assertTrue(expectDirect || tbl.trans != null);
		assertTrue(!expectHiddenEmit || tbl.fastHiddenEmitWord != 0);
		dfa.casFlatLexer(dfa.rawFlatLexer(), tbl);
		CommonTokenStream cts = new CommonTokenStream(newDirectLexer(atn, text, true));
		if (keepChannel >= 0) {
			cts.setDiscardOffChannelTokens(true);
		}
		cts.fill();
		return cts.getTokens();
	}

	private static ATN buildSimpleAtn(int rules, IntervalSet wsChars, boolean slashCmt, LexerAction... actions) {
		AtnBuilder b = AtnBuilder.lexer(rules);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		addRangeLoopRule(b, ts, 0, 1, 'a', 'z');
		if (wsChars != null) {
			addSetActionLoopRule(b, ts, 1, 2, wsChars, 0);
		}
		if (slashCmt) {
			addSlashCommentRule(b, ts, 2, 3, 1);
		}
		if (actions.length > 0) {
			b.lexerActions(actions);
		}
		return b.build();
	}

	private static LexerInterpreter newLexerInterp(ATN atn, String text, List<String> ruleNames) {
		return new LexerInterpreter("T.g4", VocabularyImpl.EMPTY_VOCABULARY,
			ruleNames, Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(text));
	}

	private static boolean tryWarmLexer(ATN atn, String warmText, List<String> ruleNames,
										int rounds, int maxProbes, int tokensHint) {
		for (int i = 0; i < rounds; i++) {
			CommonTokenStream cts = new CommonTokenStream(newLexerInterp(atn, warmText, ruleNames));
			cts.fill();
			assertTrue(cts.size() > 1);
		}
		boolean ready = false;
		for (int i = 0; i < maxProbes && !ready; i++) {
			ready = atn.modeToDFA[0].ensureFlatLexerReady(tokensHint);
		}
		return ready;
	}

	private static String repeat(String s, int n) {
		StringBuilder sb = new StringBuilder(s.length() * n);
		for (int i = 0; i < n; i++) {
			sb.append(s);
		}
		return sb.toString();
	}

	private static void assertCompactRecord(long rec, int start, int len, int type, int line, int col) {
		assertEquals(start, (int) ((rec >>> FlatLexerTable.COMPACT_START_SHIFT) & 0x7FFFFL));
		assertEquals(len, (int) ((rec >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL));
		assertEquals(type, (int) (((rec >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1));
		assertEquals(line, (int) ((rec >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL));
		assertEquals(col, (int) (rec & 0x3FFL));
	}
}
