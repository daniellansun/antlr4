/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 branch-exhaustive coverage tests for {@link FlatLexerTable},
 * {@link FlatLexerTableSupport}, {@link FlatLexerByteScanner}, and
 * {@link FlatLexerTableBuilder}.
 */
public class TestCovIter3RuntimeDfaFlatLexerExhaustive {

	private static int stopOf(long packed) {
		return (int) ((packed >>> 16) & 0xFFFFL);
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

	private static ATN buildLexerMatchA() {
		ATN atn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0;
		atn.addState(ts); atn.addState(r0); atn.addState(e0);
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(e0, 'a'));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", ts);
		atn.clearDFA();
		return atn;
	}

	private static FlatLexerTable buildTable(ATN atn, boolean direct,
											 long skipLo, boolean skipCrFree, boolean spaceTabOnly,
											 long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord) {
		DFA dfa = atn.modeToDFA[0];
		ATNConfigSet cs = new ATNConfigSet();
		cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = new DFAState(dfa, cs.clone(true));
		s0.stateNumber = 0;
		dfa.s0.set(s0);

		int numStates = 8;
		int[] meta = new int[numStates];
		long[] selfMasks = new long[numStates * 2];
		// State 2: plain 'a'+ (self-loop on 'a', SEALED_EXIT)
		meta[2] = metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(2 << 1) | 1] = 1L << ('a' - 64);
		// State 3: skip ('s', '\n', '\r')
		meta[3] = metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		// State 4: channel 1 ('h')
		meta[4] = metaChannel(3, 1, FlatLexerTable.FLAG_EOF_ERROR);
		// State 5: non-accept ('x')
		meta[5] = 0;
		// State 6: plain 'w' (NO self-loop, SEALED_EXIT -> enters walkDirect & walkWithLineBreaks directly!)
		meta[6] = metaPlain(4, FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		// State 7: multi-char line break ('n' + '\n' + '\r')
		meta[7] = metaPlain(5, FlatLexerTable.FLAG_EOF_ERROR);

		short[] startTrans = new short[128];
		startTrans['p'] = (short) (-1 - 1);
		startTrans['1'] = (short) (-2 - 1);
		startTrans['q'] = (short) (FlatLexerTable.START_PLAIN_MIN - 1); // < START_PLAIN_MIN!
		startTrans['a'] = 2;
		startTrans['s'] = 3;
		startTrans['h'] = 4;
		startTrans['x'] = 5;
		startTrans['w'] = 6;
		startTrans['n'] = 7;
		startTrans['\n'] = 3;
		startTrans['\r'] = 3;

		byte[] directTrans = null;
		byte[] charClass = null;
		int classShift = 0;
		short[] compTrans = null;
		if (direct) {
			directTrans = new byte[numStates * 128];
			Arrays.fill(directTrans, (byte) FlatLexerTable.EDGE_ERROR);
			directTrans[(2 << 7) | 'a'] = 2;
			directTrans[(3 << 7) | 's'] = 3;
			directTrans[(3 << 7) | '\n'] = 3;
			directTrans[(3 << 7) | '\r'] = 3;
			directTrans[(4 << 7) | 'h'] = 4;
			directTrans[(5 << 7) | 'y'] = 2;
			directTrans[(6 << 7) | 'w'] = 6;
			directTrans[(7 << 7) | '\n'] = 7;
			directTrans[(7 << 7) | '\r'] = 7;
		}
		else {
			charClass = new byte[128];
			for (int i = 0; i < 128; i++) charClass[i] = (byte) i;
			classShift = 7;
			compTrans = new short[numStates * 128];
			Arrays.fill(compTrans, FlatLexerTable.EDGE_ERROR);
			compTrans[(2 << 7) | 'a'] = 2;
			compTrans[(3 << 7) | 's'] = 3;
			compTrans[(3 << 7) | '\n'] = 3;
			compTrans[(3 << 7) | '\r'] = 3;
			compTrans[(4 << 7) | 'h'] = 4;
			compTrans[(5 << 7) | 'y'] = 2;
			compTrans[(6 << 7) | 'w'] = 6;
			compTrans[(7 << 7) | '\n'] = 7;
			compTrans[(7 << 7) | '\r'] = 7;
		}
		return new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), numStates, 0,
			startTrans, directTrans, charClass, classShift, compTrans,
			meta, selfMasks, skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
	}

	private static int pp(int outLimit, int ch, boolean skipElig, boolean hidElig) {
		int flags = (skipElig ? FlatLexerTable.FLAG_SKIP_ELIGIBLE : 0)
			| (hidElig ? FlatLexerTable.FLAG_HIDDEN_ELIGIBLE : 0);
		return FlatLexerTable.packPageParams(0, outLimit, flags, ch);
	}

	@Test
	public void testFlatLexerDirectExtGeneralAndByteScannerRemainingBranches() {
		ATN atn = buildLexerMatchA();
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[32];

		long extSkipCrFree = (1L << ' ') | (1L << '\t') | (1L << '\n');
		long extSkipWithCr = (1L << ' ') | (1L << '\t') | (1L << '\r');
		long spaceTab = (1L << ' ') | (1L << '\t');

		// directExt (targetChannel == 0 -> hits FlatLexerTableSupport.scanChunkDirectExt L485-587!)
		FlatLexerTable directExtCrFree = buildTable(atn, true, extSkipCrFree, true, false, 0L, -1, true, 0);
		FlatLexerTable directExtCr = buildTable(atn, true, extSkipWithCr, false, false, 0L, -1, false, 0);
		// compExt (targetChannel == 0 -> hits FlatLexerTable.scanChunkCompressedExt L714-796!)
		FlatLexerTable compExtCrFree = buildTable(atn, false, extSkipCrFree, true, false, 0L, -1, true, 0);
		// directSt (spaceTabOnly -> hits FlatLexerTable.scanChunkDirectSpaceTab L630-672 & Support.scanChunkGeneral L643-735!)
		FlatLexerTable directSt = buildTable(atn, true, spaceTab, true, true, 0L, -1, true, 0);
		// hasExt == false with !leadingSpaceTabOnly (L238!)
		FlatLexerTable noLeadingMask = buildTable(atn, true, 0L, true, false, 0L, -1, true, 0);
		// Hidden-only with skipEligible=false (L238!)
		FlatLexerTable hidOnly = buildTable(atn, false, 0L, true, false,
			(1L << ' ') | (1L << '\t'), 1, true, ((3 + 1) << 2) | 1);

		// 1. FlatLexerTableSupport.scanChunkDirectExt (L485, L486, L493, L509, L529, L571, L587)
		//    NOTE: targetChannel == 0 selects scanChunkDirectExt when direct && !spaceTabOnly && hasExt!
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage(" ", out, 0, sim, pp(32, 0, true, true)))); // L485 nextP==limit!
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage(" 1", out, 0, sim, pp(32, 0, true, true)))); // L486 c<64 not in mask
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage("  p", out, 0, sim, pp(32, 0, true, true)))); // L486 c<64 IN mask
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage(" \rp", out, 0, sim, pp(32, 0, true, true)))); // L486 c=='\r' && extCrFree
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCr.scanPage(" \rp", out, 0, sim, pp(32, 0, true, true)))); // L486 c=='\r' && !extCrFree
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage(" \u00e9", out, 0, sim, pp(32, 0, true, true)))); // L486 c>=128
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage("\np", out, 0, sim, pp(32, 0, true, true)))); // L485 t<' ' & L529 t=='\n'
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage("\rp", out, 0, sim, pp(32, 0, true, true)))); // L529 t=='\r'
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(directExtCrFree.scanPage(" x", out, 0, sim, pp(32, 0, true, true)))); // L493 r < 0L!
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage(" q", out, 0, sim, pp(32, 0, true, true)))); // L509 edge < START_PLAIN_MIN!
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage("q", out, 0, sim, pp(32, 0, true, true)))); // L587 outOff==start && pos==start!
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(noLeadingMask.scanPage("p", out, 0, sim, pp(32, 0, true, true)))); // L238 hasExt==false!
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(hidOnly.scanPage(" p", out, 0, sim, pp(32, 0, false, true)))); // L238 skipElig==false, hidElig==true!

		// 2. FlatLexerTable L672 & Support L571: safeCoords==true with len >= 256 (260 'a's -> (len >>> 8) != 0!)
		char[] longA = new char[260];
		Arrays.fill(longA, 'a');
		String longAStr = new String(longA);
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directSt.scanPage(longAStr, out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directExtCrFree.scanPage(longAStr, out, 0, sim, pp(32, 0, true, true))));

		// 3. FlatLexerTable L498 & ByteScanner L465: startLine + (limit - pos) >= (1 << 19)!
		sim.setLine((1 << 19) - 2);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directSt.scanPage("pppp", out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			stopOf(FlatLexerByteScanner.scanPage(directSt, "pppp".getBytes(StandardCharsets.ISO_8859_1), (4L << 32), out, sim, pp(32, 0, true, true))));

		// 4. FlatLexerTable L739 & ByteScanner L545: single space " " at EOF (nextP == limit!)
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(compExtCrFree.scanPage(" ", out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, " ".getBytes(StandardCharsets.ISO_8859_1), (1L << 32), out, sim, pp(32, 0, true, true))));

		// 5. FlatLexerTableSupport L197 & ByteScanner L307: acceptLineDelta >= (1 << 14) inside walkWithLineBreaks (state 7 'n' + 16385 '\n'!)
		char[] walkLines = new char[16387];
		walkLines[0] = 'n';
		Arrays.fill(walkLines, 1, 16386, '\n');
		walkLines[16386] = 'p';
		String walkLinesStr = new String(walkLines);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage(walkLinesStr, out, 0, sim, pp(32, -1, true, true))));
		byte[] walkLinesBytes = walkLinesStr.getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, walkLinesBytes, (((long) walkLinesBytes.length) << 32), out, sim, pp(32, -1, true, true))));

		// 6. FlatLexerTableSupport L146 (walkDirect/walkCompressed SEALED_EXIT with t == '\r'!),
		//    L181 (walkWithLineBreaks '\r' at EOF), L274/L282 (KIND_SKIP/CHANNEL at EOF), L643 (scanChunkGeneral t==' ' vs '\t' vs 'p'),
		//    FlatLexerTable L645 (KIND_CHANNEL in DirectSpaceTab) & L796 (KIND_CHANNEL in CompressedExt matching/non-matching channel)
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExtCrFree.scanPage("w\r", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExtCrFree.scanPage("n\r", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directSt.scanPage("hp", out, 0, sim, pp(32, 0, true, true)))); // L645 KIND_CHANNEL != KIND_SKIP
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(compExtCrFree.scanPage("hp", out, 0, sim, pp(32, 0, true, true)))); // L796 KIND_CHANNEL filtered out
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(compExtCrFree.scanPage("hp", out, 0, sim, pp(32, 1, true, true)))); // L796 KIND_CHANNEL kept!
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directSt.scanPage(" p", out, 0, sim, pp(32, -1, true, true)))); // L643 t==' '
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directSt.scanPage("p", out, 0, sim, pp(32, -1, true, true))));  // L643 t!=' ' && t!='\t'

		// 7. FlatLexerByteScanner L99 (walkDirect EOF with acceptState != 0 on "w"!) & L256 (SEALED_EXIT on "w" + (byte) 0xE9 & "w\r")
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, "w".getBytes(StandardCharsets.ISO_8859_1), (1L << 32), out, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, new byte[] { 'w', (byte) 0xE9 }, (2L << 32), out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, "w\rp".getBytes(StandardCharsets.ISO_8859_1), (3L << 32), out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, "hp".getBytes(StandardCharsets.ISO_8859_1), (2L << 32), out, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(directExtCrFree, "hp".getBytes(StandardCharsets.ISO_8859_1), (2L << 32), out, sim, pp(32, 1, true, true))));
	}

	@Test
	public void testFlatLexerTableBuilderRemainingBranches() {
		// Cover FlatLexerTableBuilder L302 (sealed with lfLoop, crLoop, non-error non-self), L361 (plain > MAX_START_PLAIN), L489 (actions.length==0)
		ATN lex = buildLexerMatchA();
		DFA dfa = lex.modeToDFA[0];
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(lex.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState bs0 = new DFAState(dfa, s0Cfg.clone(true));
		bs0.stateNumber = 0;
		bs0.markStaticLexerStart();
		dfa.states.put(bs0, bs0);
		dfa.s0.set(bs0);

		// State 1: sealed with lfLoop == true (L302!)
		ATNConfigSet c1 = new ATNConfigSet(); c1.add(ATNConfig.create(lex.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState st1 = new DFAState(dfa, c1.clone(true)); st1.stateNumber = 1;
		st1.initStaticAsciiSelfLoop(1L << '\n', 0L, true);
		st1.setTarget('\n', st1);
		st1.setAcceptState(new AcceptStateInfo(1));
		dfa.states.put(st1, st1);
		bs0.setTarget('a', st1);

		// State 2: sealed with crLoop == true (L302!)
		ATNConfigSet c2 = new ATNConfigSet(); c2.add(ATNConfig.create(lex.ruleToStopState[0], 2, PredictionContext.EMPTY_LOCAL));
		DFAState st2 = new DFAState(dfa, c2.clone(true)); st2.stateNumber = 2;
		st2.initStaticAsciiSelfLoop(1L << '\r', 0L, true);
		st2.setTarget('\r', st2);
		st2.setAcceptState(new AcceptStateInfo(2));
		dfa.states.put(st2, st2);
		bs0.setTarget('b', st2);

		// State 3: empty LexerActionExecutor (actions.length == 0 -> L489!)
		ATNConfigSet c3 = new ATNConfigSet(); c3.add(ATNConfig.create(lex.ruleToStopState[0], 3, PredictionContext.EMPTY_LOCAL));
		DFAState st3 = new DFAState(dfa, c3.clone(true)); st3.stateNumber = 3;
		st3.setAcceptState(new AcceptStateInfo(3, new LexerActionExecutor(new LexerAction[0])));
		dfa.states.put(st3, st3);
		bs0.setTarget('c', st3);

		// State 4: plain token with type > 32000 (L361!)
		ATNConfigSet c4 = new ATNConfigSet(); c4.add(ATNConfig.create(lex.ruleToStopState[0], 4, PredictionContext.EMPTY_LOCAL));
		DFAState st4 = new DFAState(dfa, c4.clone(true)); st4.stateNumber = 4;
		st4.setAcceptState(new AcceptStateInfo(40000));
		dfa.states.put(st4, st4);
		bs0.setTarget('d', st4);

		FlatLexerTable built = FlatLexerTableBuilder.build(dfa, bs0, dfa.getClearEpoch(), 0);
		assertNotNull(built);
		assertTrue(built.stateMeta.length >= 5);
	}
}
