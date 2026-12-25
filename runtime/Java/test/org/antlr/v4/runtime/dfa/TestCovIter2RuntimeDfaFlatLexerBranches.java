/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Iteration 2 branch-focused coverage tests for {@link FlatLexerTable},
 * {@link FlatLexerTableSupport}, {@link FlatLexerByteScanner},
 * {@link FlatLexerState}, and {@link FlatLexerTableBuilder}.
 */
public class TestCovIter2RuntimeDfaFlatLexerBranches {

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

	private static final class Fixture {
		final ATN atn;
		final DFA dfa;
		final DFAState s0;
		final LexerATNSimulator sim;

		Fixture() {
			this.atn = buildLexerMatchA();
			this.dfa = atn.modeToDFA[0];
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
			this.s0 = new DFAState(dfa, cs.clone(true));
			this.s0.stateNumber = 0;
			this.dfa.s0.set(this.s0);
			this.sim = new LexerATNSimulator(atn);
		}
	}

	/**
	 * Builds an 8-state synthetic {@link FlatLexerTable}:
	 * 2=plain('a'+, SEALED_EXIT), 3=skip('s'+'\n'+'\r'), 4=channel('h'+'\r'+'\n', ch=1),
	 * 5=non-accept('x'), 6=lineLoop('l'+'\n'+'\r'), 7=multiLine('n'+'\n'+'\r').
	 */
	private static FlatLexerTable buildSynth(Fixture fx,
											 boolean direct,
											 long skipLo,
											 boolean skipCrFree,
											 boolean spaceTabOnly,
											 long hidLo,
											 int hidChannel,
											 boolean hidCrFree,
											 int hidEmitWord) {
		int numStates = 8;
		int[] stateMeta = new int[numStates];
		long[] selfMasks = new long[numStates * 2];

		stateMeta[2] = metaPlain(1, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(2 << 1) | 1] = 1L << ('a' - 64);
		stateMeta[3] = metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		stateMeta[4] = metaChannel(3, 1, FlatLexerTable.FLAG_EOF_ERROR);
		stateMeta[5] = FlatLexerTable.FLAG_EOF_ERROR; // non-accept
		stateMeta[6] = metaPlain(4, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		stateMeta[7] = metaPlain(5, FlatLexerTable.FLAG_EOF_ERROR);

		short[] startTrans = new short[128];
		startTrans['p'] = (short) (-1 - 1); // START_PLAIN horiz (token 1)
		startTrans['q'] = (short) (FlatLexerTable.START_PLAIN_MIN - 1); // < START_PLAIN_MIN!
		startTrans['a'] = 2;
		startTrans['s'] = 3;
		startTrans['h'] = 4;
		startTrans['x'] = 5;
		startTrans['l'] = 6;
		startTrans['n'] = 7;
		startTrans['\t'] = 3;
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
			directTrans[(4 << 7) | '\r'] = 4;
			directTrans[(4 << 7) | '\n'] = 4;
			directTrans[(5 << 7) | 'y'] = 2;
			directTrans[(6 << 7) | '\n'] = 6;
			directTrans[(6 << 7) | '\r'] = 6;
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
			compTrans[(4 << 7) | '\r'] = 4;
			compTrans[(4 << 7) | '\n'] = 4;
			compTrans[(5 << 7) | 'y'] = 2;
			compTrans[(6 << 7) | '\n'] = 6;
			compTrans[(6 << 7) | '\r'] = 6;
			compTrans[(7 << 7) | '\n'] = 7;
			compTrans[(7 << 7) | '\r'] = 7;
		}

		return new FlatLexerTable(
			fx.dfa, fx.s0, fx.dfa.getClearEpoch(), numStates, 0,
			startTrans, directTrans, charClass, classShift, compTrans,
			stateMeta, selfMasks,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidChannel, hidCrFree, hidEmitWord);
	}

	private static int packParams(int outLimit, int targetChannel, boolean skipElig, boolean hidElig) {
		int flags = (skipElig ? FlatLexerTable.FLAG_SKIP_ELIGIBLE : 0)
			| (hidElig ? FlatLexerTable.FLAG_HIDDEN_ELIGIBLE : 0);
		return FlatLexerTable.packPageParams(0, outLimit, flags, targetChannel);
	}

	private static long scanStr(FlatLexerTable tbl, String s, int pos,
								LexerATNSimulator sim, int targetChannel,
								boolean skipElig, boolean hidElig, long[] out) {
		return tbl.scanPage(s, out, pos, sim, packParams(out.length, targetChannel, skipElig, hidElig));
	}

	private static long scanBytes(FlatLexerTable tbl, byte[] data, int pos, int limit,
								  LexerATNSimulator sim, int targetChannel,
								  boolean skipElig, boolean hidElig, long[] out) {
		long posAndLimit = (((long) limit) << 32) | (pos & 0xFFFFFFFFL);
		return FlatLexerByteScanner.scanPage(tbl, data, posAndLimit, out, sim,
			packParams(out.length, targetChannel, skipElig, hidElig));
	}

	@Test
	public void testFlatLexerTableAndSupportAndByteScannerBranches() throws Exception {
		Fixture fx = new Fixture();
		long[] out = new long[32];

		long skipCrMask = (1L << ' ') | (1L << '\t') | (1L << '\r');
		long stMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable directCr = buildSynth(fx, true, skipCrMask, false, false, 0L, -1, false, 0);
		FlatLexerTable compCr = buildSynth(fx, false, skipCrMask, false, false, 0L, -1, false, 0);
		FlatLexerTable directSt = buildSynth(fx, true, stMask, true, true, 0L, -1, true, 0);
		FlatLexerTable compSt = buildSynth(fx, false, stMask, true, true, 0L, -1, true, 0);
		FlatLexerTable compHid = buildSynth(fx, false, 0L, true, false,
			(1L << ' ') | (1L << '\r'), 1, false, ((3 + 1) << 2) | 1);

		// startLine < 0 -> safeBit == 0 (FlatLexerTable L498!)
		fx.sim.setLine(-1);
		fx.sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(directSt, "p", 0, fx.sim, 0, true, true, out)));
		// startCharPos >= 2048 -> col overflow (L672 / L571 / L197!)
		fx.sim.setLine(1);
		fx.sim.setCharPositionInLine(2100);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(directSt, "p", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(compCr, "p", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(directCr, "a\rp", 0, fx.sim, -1, true, true, out)));
		// startCharPos < 0 -> acceptCol < 0 (L197!)
		fx.sim.setCharPositionInLine(-1);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanStr(directCr, "n\np", 0, fx.sim, -1, true, true, out)));

		fx.sim.setLine(1);
		fx.sim.setCharPositionInLine(0);
		// SEALED_EXIT followed by '\r' & '\u00e9' (L408, L146)
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, "a\r", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(scanStr(directCr, "a\u00e9", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(scanStr(compCr, "a\u00e9", 0, fx.sim, -1, true, true, out)));
		// Leading '\t' (t < ' ') & c == '\u00e9' & c == '\r' with extCrFree=false (L714, L739/740, L485/486, L643/654)
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(compCr, "\tp", 0, fx.sim, 0, true, false, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compCr, " \u00e9", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(compCr, " \rp", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(compSt, "\tp", 0, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, " \u00e9", 0, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(directCr, "\tp", 0, fx.sim, -1, true, true, out)));
		// edge < START_PLAIN_MIN ('q') -> L766 / L509
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compCr, "q", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, "q", 0, fx.sim, -1, true, true, out)));
		// edge > 0 on '\n' and '\r' (L634, L785, L529, L717) & KIND_SKIP/KIND_CHANNEL at EOF (L645, L796, L274, L282, L735)
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(directSt, "\np", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(directSt, "\rp", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directSt, "s", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compCr, "s", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compCr, "s", 0, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compHid, "h", 0, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, "h", 0, fx.sim, 0, true, true, out)));
		// Non-accept 'x' -> 'z' (L493 r < 0L & L587 immediate SLOW)
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, "xz", 0, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(compCr, "xz", 0, fx.sim, -1, true, true, out)));
		// '\r\n' in walkWithLineBreaks (L181) & '\r' in advanceLineSelfLoop (L798)
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(directCr, "n\r\np", 0, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanStr(directCr, "l\rp", 0, fx.sim, -1, true, true, out)));
		// lineDelta >= 16384 in advanceLineSelfLoop (L811) and scanLeadingRun (L252)
		char[] manyLf = new char[16395];
		Arrays.fill(manyLf, 0, 16390, '\n');
		manyLf[0] = 'l';
		manyLf[16390] = 'p';
		String manyLfStr = new String(manyLf, 0, 16391);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(directCr, manyLfStr, 0, fx.sim, -1, true, true, out)));
		char[] manySkipLf = new char[16395];
		Arrays.fill(manySkipLf, 0, 16390, '\n');
		manySkipLf[16390] = 'p';
		FlatLexerTable skipLfTbl = buildSynth(fx, true, (1L << ' ') | (1L << '\n') | (1L << '\r'), false, false, 0L, -1, false, 0);
		String manySkipStr = new String(manySkipLf, 0, 16391);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanStr(skipLfTbl, manySkipStr, 0, fx.sim, -1, true, true, out)));

		// FlatLexerByteScanner branches (L29, L99, L103, L198, L256, L291, L307, L344, L465, L545, L546, L633)
		fx.sim.setLine(1);
		fx.sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanBytes(directCr, "x".getBytes(StandardCharsets.ISO_8859_1), 0, 1, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(scanBytes(directCr, new byte[] { 'a', (byte) 0xE9 }, 0, 2, fx.sim, 0, true, true, out)));
		directCr.stateMeta[2] &= ~FlatLexerTable.FLAG_EOF_ERROR;
		assertEquals(FlatLexerTable.STOP_MISS, stopOf(scanBytes(directCr, new byte[] { 'a', (byte) 0xE9 }, 0, 2, fx.sim, 0, true, true, out)));
		directCr.stateMeta[2] |= FlatLexerTable.FLAG_EOF_ERROR;
		byte[] manyLfBytes = manyLfStr.getBytes(StandardCharsets.ISO_8859_1);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanBytes(directCr, manyLfBytes, 0, manyLfBytes.length, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanBytes(directCr, "n\r\np".getBytes(StandardCharsets.ISO_8859_1), 0, 4, fx.sim, -1, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanBytes(directCr, "\tp".getBytes(StandardCharsets.ISO_8859_1), 0, 2, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scanBytes(directCr, " \rp".getBytes(StandardCharsets.ISO_8859_1), 0, 3, fx.sim, 0, true, true, out)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scanBytes(directCr, "s".getBytes(StandardCharsets.ISO_8859_1), 0, 1, fx.sim, 0, true, true, out)));
		fx.sim.setLine(-1);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanBytes(directCr, "p".getBytes(StandardCharsets.ISO_8859_1), 0, 1, fx.sim, 0, true, true, out)));
		fx.sim.setLine(1);
		fx.sim.setCharPositionInLine(-1);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanBytes(directCr, "n\np".getBytes(StandardCharsets.ISO_8859_1), 0, 3, fx.sim, -1, true, true, out)));
		fx.sim.setCharPositionInLine(2100);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scanBytes(directCr, "n\np".getBytes(StandardCharsets.ISO_8859_1), 0, 3, fx.sim, -1, true, true, out)));
		Method byteLineBreakM = FlatLexerByteScanner.class.getDeclaredMethod("isLineBreak", byte[].class, int.class, int.class, int.class);
		byteLineBreakM.setAccessible(true);
		assertFalse((Boolean) byteLineBreakM.invoke(null, new byte[] { 'a' }, 1, 0, 'a'));
		assertFalse(FlatLexerTableSupport.isLineBreak("a", 1, 0, 'a'));
	}

	@Test
	public void testFlatLexerStateConcurrencyAndTableBuilderBranches() throws Exception {
		final ATN lexAtn = buildLexerMatchA();
		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		final DFA dfa = lexAtn.modeToDFA[0];
		final DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);

		Field fsF = DFA.class.getDeclaredField("flatState");
		fsF.setAccessible(true);
		final FlatLexerState fs = (FlatLexerState) fsF.get(dfa);
		assertNotNull(fs);
		Method actProbeM = FlatLexerState.class.getDeclaredMethod("activateProbing");
		actProbeM.setAccessible(true);
		actProbeM.invoke(fs);
		actProbeM.invoke(fs); // packed < 0 -> L152!

		FlatLexerTable built = fs.buildAndPublish(dfa, ds0);
		assertNotNull(built);
		ATNConfigSet extraCfg = new ATNConfigSet();
		extraCfg.add(ATNConfig.create(lexAtn.ruleToStopState[0], 99, PredictionContext.EMPTY_LOCAL));
		DFAState extraSt = new DFAState(dfa, extraCfg.clone(true));
		extraSt.stateNumber = 99;
		dfa.states.put(extraSt, extraSt);
		fs.recordMiss(dfa, built); // dfa.stateCount() > expected.buildStateCount -> L322!

		// Deterministic 4-thread race on FlatLexerState.buildAndPublish() & dfa.clear() -> L286-288, L294-295, L301-303!
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int round = 0; round < 60; round++) {
							if (idx == 0) {
								dfa.casFlatLexer(dfa.rawFlatLexer(), null);
								dfa.s0.set(ds0);
							}
							barrier.await();
							if (idx == 3 && (round & 3) == 0) {
								dfa.clear();
								dfa.s0.set(ds0);
							}
							else {
								fs.buildAndPublish(dfa, ds0);
							}
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("FlatLexerState race failed", errs[ti]);
			}
		}

		// FlatLexerTableBuilder >64 states compressed (L92), crLoop with lo|hi==0 (L294), sealed with non-self edge (L302),
		// pred < 1 & > MAX_COMPACT_PLAIN_TYPE (L481), actions.length == 2 (L489)!
		ATN bigLex = buildLexerMatchA();
		DFA bigDfa = bigLex.modeToDFA[0];
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(bigLex.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState bs0 = new DFAState(bigDfa, s0Cfg.clone(true));
		bs0.stateNumber = 0;
		bs0.markStaticLexerStart();
		bigDfa.states.put(bs0, bs0);
		bigDfa.s0.set(bs0);

		DFAState prev = bs0;
		for (int i = 1; i <= 130; i++) {
			ATNConfigSet c = new ATNConfigSet();
			c.add(ATNConfig.create(bigLex.ruleToStopState[0], i, PredictionContext.EMPTY_LOCAL));
			DFAState st = new DFAState(bigDfa, c.clone(true));
			st.stateNumber = i;
			if (i == 1) {
				st.setTarget('\r', st);
				st.setAcceptState(new AcceptStateInfo(1));
			}
			else if (i == 2) {
				st.initStaticAsciiSelfLoop(0L, 0L, true);
				st.setTarget('b', bs0);
				st.setAcceptState(new AcceptStateInfo(1));
			}
			else if (i == 3) {
				st.setAcceptState(new AcceptStateInfo(0));
			}
			else if (i == 4) {
				st.setAcceptState(new AcceptStateInfo(100000));
			}
			else if (i == 5) {
				LexerActionExecutor twoAct = new LexerActionExecutor(
					new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(1) });
				st.setAcceptState(new AcceptStateInfo(1, twoAct));
			}
			else {
				st.setAcceptState(new AcceptStateInfo(1));
			}
			bigDfa.states.put(st, st);
			prev.setTarget('a', st);
			prev = st;
		}
		FlatLexerTable compBuilt = FlatLexerTableBuilder.build(bigDfa, bs0, bigDfa.getClearEpoch(), 0);
		assertNotNull(compBuilt);
		assertNull(compBuilt.directTrans);
	}
}
