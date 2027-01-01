/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildLexerMatchA;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.setField;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.DfaStateFactory;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.addPlusSetRule;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.charsOf;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createLexerDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.freezeOptimized;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaChannel;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.metaPlain;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newDirectLexer;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.repeatChar;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.setEdges;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.stopOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Cohesive unit and concurrency tests for {@link FlatLexerTable},
 * {@link FlatLexerTableBuilder}, {@link FlatLexerTableSupport} batch bridges,
 * and {@link FlatLexerState} warmup/backoff/invalidation/CAS races.
 */
public class TestFlatLexerTableAndBuilder {

	private static int scanBatch(DFA dfa, String text, int limit, long[] out, int outLimit,
								 int[] cur, int keepChannel, int flags) {
		cur[0] = 0;
		cur[1] = 1;
		cur[2] = 0;
		cur[3] = keepChannel;
		cur[4] = flags;
		cur[5] = 0;
		return dfa.scanFlatStringBatch(text, limit, out, outLimit, cur);
	}

	private static void assertBatch(DFA dfa, String text, long[] out, int[] cur,
									int keepCh, int flags, int expCount, int expStop) {
		assertEquals(expCount, scanBatch(dfa, text, text.length(), out, out.length, cur, keepCh, flags));
		assertEquals(expStop, cur[3]);
	}

	private static LexerActionExecutor execOf(LexerAction... actions) {
		return new LexerActionExecutor(actions);
	}

	private static DFAState newStart(DFA dfa, DfaStateFactory sf) {
		DFAState s0 = sf.addLexerState(dfa, 0, null, false);
		s0.markStaticLexerStart();
		dfa.s0.set(s0);
		return s0;
	}

	private static int kindOf(int meta) {
		return (meta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
	}

	private static DFAState addEdgeWithErr(DFA dfa, DfaStateFactory sf, DFAState from, int sym,
										   int type, LexerActionExecutor exec, int... errSyms) {
		DFAState st = sf.addLexerState(dfa, type, exec, false);
		from.setTarget(sym, st);
		setEdges(st, ATNSimulator.ERROR, errSyms);
		return st;
	}

	private static void assertStableAfter(FlatLexerState st, int states, int tokens, int clearEpoch, int falseCount) {
		for (int i = 0; i < falseCount; i++) {
			assertFalse(st.advanceStability(states, tokens, clearEpoch));
		}
		assertTrue(st.advanceStability(states, tokens, clearEpoch));
	}

	@Test
	public void testBuildEligibilityWarmupDirectFullScanAndLeadingRuns() {
		DfaStateFactory sf = new DfaStateFactory(10);
		DFA dfa = createLexerDfa(20);
		int[] cur = new int[6];
		long[] out = new long[32];

		// Eligibility guards: null s0, non-static s0, accepting s0, predicated s0
		assertEquals(-1, scanBatch(dfa, "a", 1, out, 16, cur, -1, 3));
		DFAState nonStatic = sf.addLexerState(dfa, 0, null, false);
		dfa.s0.set(nonStatic);
		assertNull(dfa.buildAndPublishFlatLexer(nonStatic));
		DFAState acceptStart = sf.addLexerState(dfa, 1, null, false);
		acceptStart.markStaticLexerStart();
		dfa.s0.set(acceptStart);
		assertNull(dfa.buildAndPublishFlatLexer(acceptStart));
		DFAState predStart = newStart(dfa, sf);
		predStart.predicates = new DFAState.PredPrediction[0];
		assertNull(dfa.buildAndPublishFlatLexer(predStart));

		// Warmup stability gate, invalidation, and clear
		DFAState warmS0 = newStart(dfa, sf);
		warmS0.setTarget(';', sf.addLexerState(dfa, 5, null, true));
		assertEquals(-1, scanBatch(dfa, ";", 1, out, 16, cur, -1, 3));
		for (int i = 0; i < 40; i++) {
			cur[5] = 0;
			int r = dfa.scanFlatStringBatch(";", 1, out, 16, cur);
			if (r >= 0) {
				assertEquals(1, r);
				break;
			}
		}
		assertEquals(1, scanBatch(dfa, ";", 1, out, 16, cur, -1, 3));
		assertEquals(1, cur[0]);
		FlatLexerTable built = dfa.buildAndPublishFlatLexer(warmS0);
		assertNotNull(built);
		dfa.invalidateFlatLexerIfSame(built);
		dfa.invalidateFlatLexerIfSame(built);
		dfa.clear();
		assertEquals(-1, scanBatch(dfa, ";", 1, out, 16, cur, -1, 3));

		// Full direct-table scan: terminals, sealed ID, multi-line comment, skip WS, slow/pred/EOF/ch5/overflow/miss
		DFA full = createLexerDfa(20);
		DFAState ds0 = newStart(full, sf);
		ds0.setTarget(';', sf.addLexerState(full, 1, null, true));
		ds0.setTarget('\n', sf.addLexerState(full, 2, null, true));
		ds0.setTarget('\r', sf.addLexerState(full, 3, null, true));

		DFAState id = sf.addLexerState(full, 10, null, false);
		long idHi = 0L;
		for (int c = 'a'; c <= 'z'; c++) {
			idHi |= (1L << (c - 64));
			ds0.setTarget(c, id);
		}
		id.initStaticAsciiSelfLoop(0L, idHi, true);

		DFAState comment = addEdgeWithErr(full, sf, ds0, '#', 11, execOf(new LexerChannelAction(1)), ';', IntStream.EOF);
		setEdges(comment, comment, ' ', 'x', '\n');

		DFAState ws = sf.addLexerState(full, 12, execOf(LexerSkipAction.INSTANCE), false);
		setEdges(ds0, ws, ' ', '\t');
		setEdges(ws, ws, ' ', '\t');
		ws.initStaticAsciiSelfLoop((1L << ' ') | (1L << '\t'), 0L, true);
		full.initStaticFastSkipLo((1L << ' ') | (1L << '\t'), false);

		addEdgeWithErr(full, sf, ds0, '!', 13, execOf(LexerMoreAction.INSTANCE), ';', IntStream.EOF);

		DFAState eq1 = addEdgeWithErr(full, sf, ds0, '=', 0, null, ';');
		eq1.setTarget('=', sf.addLexerState(full, 14, null, true));

		DFAState predTgt = sf.addLexerState(full, 15, null, false);
		predTgt.predicates = new DFAState.PredPrediction[0];
		ds0.setTarget('?', predTgt);
		ds0.setTarget('@', ATNSimulator.ERROR);

		addEdgeWithErr(full, sf, ds0, '$', 70000, null, ';');
		addEdgeWithErr(full, sf, ds0, '%', 16, execOf(new LexerChannelAction(300)), ';');

		DFAState plus = sf.addLexerState(full, 17, null, false);
		plus.configs.get(0).getState().addTransition(new AtomTransition(new RuleStopState(), IntStream.EOF));
		ds0.setTarget('+', plus);

		DFAState ch2 = sf.addLexerState(full, 18, execOf(new LexerChannelAction(2)), false);
		ds0.setTarget('~', ch2);
		ch2.initStaticAsciiSelfLoop(0L, 1L << ('~' - 64), true);

		addEdgeWithErr(full, sf, ds0, '^', 19, execOf(new LexerChannelAction(5)), ';', IntStream.EOF);

		assertNotNull(full.buildAndPublishFlatLexer(ds0));

		String happy = "  \tabc;==#xx\n x;\r\n\rdef";
		assertBatch(full, happy, out, cur, -1, 3, 9, FlatLexerTable.STOP_EOF);
		assertEquals(happy.length(), cur[0]);
		assertEquals(4, cur[1]);

		assertEquals(4, scanBatch(full, "abc #x\nx;~;def", 14, out, out.length, cur, 0, 3));
		assertBatch(full, "abc~", out, cur, 0, 3, 1, FlatLexerTable.STOP_SLOW);
		assertBatch(full, "abc   ", out, cur, -1, 3, 1, FlatLexerTable.STOP_SLOW);
		for (String s : new String[] { " abc", "~;" }) {
			assertBatch(full, s, out, cur, -1, 0, 0, FlatLexerTable.STOP_SLOW);
		}
		for (String s : new String[] { "!;", "@", "=;", "$;", "%;" }) {
			assertBatch(full, s, out, cur, -1, 3, 0, FlatLexerTable.STOP_SLOW);
		}
		for (String s : new String[] { "^;", repeatChar('a', 300) }) {
			assertBatch(full, s, out, cur, -1, 3, 0, FlatLexerTable.STOP_OVERFLOW);
		}
		for (String s : new String[] { "\u00e9", "?", "+", "a\u00e9", "=a" }) {
			assertBatch(full, s, out, cur, -1, 3, 0, FlatLexerTable.STOP_MISS);
		}
		assertEquals(2, scanBatch(full, ";;;", 3, out, 2, cur, -1, 3));
		assertEquals(FlatLexerTable.STOP_FULL, cur[3]);

		// Growth + miss threshold invalidates flat lexer
		sf.addLexerState(full, 20, null, true);
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 2; i++) {
			scanBatch(full, "?", 1, out, out.length, cur, -1, 3);
		}
		assertEquals(-1, scanBatch(full, ";", 1, out, 1, cur, -1, 3));

		// Leading skip with newlines + leading hidden pre-scan + EOF fallthrough
		DFA lead = createLexerDfa(20);
		DFAState lds0 = newStart(lead, sf);
		lds0.setTarget(';', sf.addLexerState(lead, 1, null, true));
		lead.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'), true);
		lead.initStaticFastHiddenLo((1L << ' ') | (1L << '\n'), 1, true);
		assertNotNull(lead.buildAndPublishFlatLexer(lds0));
		assertEquals(1, scanBatch(lead, " \n\r\n\r;", 6, out, out.length, cur, -1, 3));
		assertEquals(4, cur[1]);
		assertEquals(1, scanBatch(lead, " \n\r\n\r;", 6, out, out.length, cur, 0, 2));
		assertEquals(4, cur[1]);
		assertEquals(0, scanBatch(lead, "  \n", 3, out, out.length, cur, -1, 3));
		assertTrue(cur[3] == FlatLexerTable.STOP_MISS || cur[3] == FlatLexerTable.STOP_SLOW);
	}

	@Test
	public void testCompressedOver126StatesWalkHashCollisionAndStateCap() {
		DfaStateFactory sf = new DfaStateFactory(100);
		DFA dfa = createLexerDfa(1025);
		DFAState ds0 = newStart(dfa, sf);

		DFAState curSt = sf.addLexerState(dfa, 11, null, false);
		ds0.setTarget('a', curSt);
		for (int i = 0; i < 130; i++) {
			DFAState nxt = sf.addLexerState(dfa, i == 60 ? 12 : 0, null, false);
			curSt.setTarget('b', nxt);
			curSt.setTarget(';', ATNSimulator.ERROR);
			curSt = nxt;
		}
		curSt.setTarget('c', sf.addLexerState(dfa, 10, null, true));
		curSt.setTarget(';', ATNSimulator.ERROR);

		DFAState sl = addEdgeWithErr(dfa, sf, ds0, 'x', 13, null, ';');
		setEdges(sl, sl, 'x', '\n');

		DFAState sealed = sf.addLexerState(dfa, 14, null, false);
		ds0.setTarget('z', sealed);
		sealed.initStaticAsciiSelfLoop(0L, 1L << ('z' - 64), true);

		DFAState qSt = sf.addLexerState(dfa, 15, null, false);
		qSt.configs.get(0).getState().addTransition(new AtomTransition(new RuleStopState(), IntStream.EOF));
		ds0.setTarget('q', qSt);

		addEdgeWithErr(dfa, sf, ds0, 'k', 0, null, ';');
		ds0.setTarget('!', sf.addLexerState(dfa, 20, execOf(LexerSkipAction.INSTANCE), true));
		ds0.setTarget(';', sf.addLexerState(dfa, 1, null, true));

		DFAState m1 = sf.addLexerState(dfa, 22, null, false);
		DFAState m2 = sf.addLexerState(dfa, 0, null, false);
		DFAState mTerm = sf.addLexerState(dfa, 21, null, true);
		ds0.setTarget('m', m1);
		m1.setTarget('\n', m2);
		m2.setTarget('\n', mTerm);
		m2.setTarget(';', ATNSimulator.ERROR);

		DFAState wLoop = addEdgeWithErr(dfa, sf, ds0, 'w', 23, null, ';');
		wLoop.setTarget('w', wLoop);
		wLoop.setTarget('\r', mTerm);

		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);
		assertNull(tbl.directTrans);
		assertNotNull(tbl.trans);

		long[] out = new long[32];
		int[] cur = new int[6];
		String text = "a" + repeatChar('b', 130) + "c;!zzz;xxx;xx\nx;m\n\n;w\r;";
		assertTrue(scanBatch(dfa, text, text.length(), out, out.length, cur, -1, 3) >= 9);
		assertEquals(FlatLexerTable.STOP_EOF, cur[3]);

		assertBatch(dfa, "xxx", out, cur, -1, 3, 1, FlatLexerTable.STOP_EOF);
		for (String miss : new String[] { "q", "x\u00e9", "x?", "m\n\u00e9", "m\n?" }) {
			assertBatch(dfa, miss, out, cur, -1, 3, 0, FlatLexerTable.STOP_MISS);
		}
		for (String slow : new String[] { "k;", "k" }) {
			assertBatch(dfa, slow, out, cur, -1, 3, 0, FlatLexerTable.STOP_SLOW);
		}
		assertEquals(1, scanBatch(dfa, "w\r\n", 2, out, out.length, cur, -1, 3));
		assertEquals(2, cur[1]);
		assertEquals(1, scanBatch(dfa, "m\n;", 3, out, out.length, cur, -1, 3));

		// Queue resize + exact 32-bit polynomial hash collision in columnsEqual ('y' vs 'z')
		DFA colDfa = createLexerDfa(1025);
		DFAState cds0 = newStart(colDfa, sf);
		DFAState[] chain = new DFAState[132];
		for (int i = 0; i < chain.length; i++) {
			chain[i] = sf.unindexedLexerState(colDfa, false);
			(i == 0 ? cds0 : chain[i - 1]).setTarget('x', chain[i]);
		}
		chain[32].setTarget('y', chain[0]);
		chain[32].setTarget('z', chain[1]);
		chain[33].setTarget('y', chain[31]);
		chain[33].setTarget('z', chain[0]);
		FlatLexerTable colTbl = colDfa.buildAndPublishFlatLexer(cds0);
		assertNull(colTbl.directTrans);
		assertTrue(colTbl.charClass['y'] != colTbl.charClass['z']);

		// > MAX_FLAT_STATES (4096) capped cleanly at MAX_FLAT_STATES
		DFA bigDfa = createLexerDfa(1025);
		DFAState bs0 = newStart(bigDfa, sf);
		DFAState prev = bs0;
		for (int i = 0; i <= FlatLexerTable.MAX_FLAT_STATES + 2; i++) {
			DFAState nxt = sf.addLexerState(bigDfa, 1, null, false);
			prev.setTarget('a', nxt);
			prev = nxt;
		}
		assertEquals(FlatLexerTable.MAX_FLAT_STATES + 1, bigDfa.buildAndPublishFlatLexer(bs0).stateMeta.length);
	}

	@Test
	public void testDirectWalkLineBreaksBatchBridgesKeepChannelAndEdgeTick() {
		DfaStateFactory sf = new DfaStateFactory(500);
		DFA dfa = createLexerDfa(1025);
		DFAState ds0 = newStart(dfa, sf);
		ds0.setTarget(';', sf.addLexerState(dfa, 1, null, true));
		ds0.setTarget('\n', sf.addLexerState(dfa, 2, execOf(LexerSkipAction.INSTANCE), true));
		addEdgeWithErr(dfa, sf, ds0, '&', 3, execOf(LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE), ';');

		DFAState predTrans = sf.addLexerState(dfa, 4, null, false);
		predTrans.configs.get(0).getState().addTransition(new PredicateTransition(new BasicState(), 0, 0, false));
		ds0.setTarget('p', predTrans);

		ATNConfigSet semCfgs = new ATNConfigSet();
		BasicState semSt = new BasicState();
		semSt.stateNumber = 9001;
		semCfgs.add(ATNConfig.create(semSt, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFAState semState = dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), semCfgs.clone(true)));
		semState.setAcceptState(new AcceptStateInfo(5));
		ds0.setTarget('s', semState);

		ATNConfigSet mutCfgs = new ATNConfigSet();
		BasicState mutSt = new BasicState();
		mutSt.stateNumber = 9002;
		mutCfgs.add(ATNConfig.create(mutSt, 1, PredictionContext.EMPTY_LOCAL));
		DFAState mutState = dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), mutCfgs));
		mutState.setAcceptState(new AcceptStateInfo(6));
		ds0.setTarget('u', mutState);

		DFAState badMl = addEdgeWithErr(dfa, sf, ds0, '~', 0, null, ';');
		badMl.setTarget('\n', badMl);

		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), true);
		assertNotNull(dfa.buildAndPublishFlatLexer(ds0).directTrans);

		long[] out = new long[300];
		int[] cur = new int[] { 0, 1, 0, -1, 3, 10 };
		assertEquals(0, dfa.scanFlatStringBatch(";;;", 3, out, 10, cur));
		assertEquals(FlatLexerTable.STOP_FULL, cur[3]);

		LexerATNSimulator interp = new LexerATNSimulator(dfa.atnStartState.atn);
		for (int badKeep : new int[] { -2, 1, 5 }) {
			assertBatch(dfa, ";", out, cur, badKeep, 3, 0, FlatLexerTable.STOP_SLOW);
		}
		for (int wrapKeep : new int[] { 2, 4095, 4096, -2 }) {
			assertEquals(FlatLexerTable.STOP_SLOW,
				stopOf(dfa.scanFlatStringPage(";", out, 0, interp, FlatLexerTable.packPageParams(0, 16, 3, wrapKeep))));
		}

		assertEquals(270, scanBatch(dfa, repeatChar(';', 280), 270, out, 280, cur, -1, 3));
		assertEquals(FlatLexerTable.STOP_EOF, cur[3]);
		assertEquals(1, scanBatch(dfa, "\n\n ;", 4, out, 16, cur, -1, 3));
		assertEquals(3, cur[1]);

		for (String s : new String[] { "&;", "~\n;" }) {
			assertBatch(dfa, s, out, cur, -1, 3, 0, FlatLexerTable.STOP_SLOW);
		}
		for (String s : new String[] { "p", "s", "u" }) {
			assertBatch(dfa, s, out, cur, -1, 3, 0, FlatLexerTable.STOP_MISS);
		}

		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; i++) {
			scanBatch(dfa, "p", 1, out, 16, cur, -1, 3);
		}
		assertTrue(dfa.ensureFlatLexerReady(1));
		dfa.onLexerAsciiEdgeAdded();
		scanBatch(dfa, "p", 1, out, 16, cur, -1, 3);
		assertEquals(-1L, dfa.scanFlatStringPage(";", out, 0, interp, FlatLexerTable.packPageParams(0, 16, 3, -1)));

		// Direct table multi-step walk, spaceTab skip, sealed mid-token LF, LF overflow, tab line preservation
		DFA dirDfa = createLexerDfa(1025);
		DFAState dds0 = newStart(dirDfa, sf);
		dds0.setTarget(';', sf.addLexerState(dirDfa, 1, null, true));
		DFAState s1 = sf.addLexerState(dirDfa, 2, null, false);
		DFAState s2 = sf.addLexerState(dirDfa, 0, null, false);
		DFAState s3Sealed = sf.addLexerState(dirDfa, 4, null, false);
		dds0.setTarget('a', s1);
		s1.setTarget('b', s2);
		s2.setTarget('c', sf.addLexerState(dirDfa, 3, null, true));
		s2.setTarget(';', ATNSimulator.ERROR);
		s1.setTarget('\n', s3Sealed);
		s3Sealed.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), true);

		DFAState mlEofMiss = sf.addLexerState(dirDfa, 5, null, false);
		mlEofMiss.configs.get(0).getState().addTransition(new AtomTransition(new RuleStopState(), IntStream.EOF));
		dds0.setTarget('e', mlEofMiss);
		mlEofMiss.setTarget('\n', mlEofMiss);

		DFAState lfLoop = sf.addLexerState(dirDfa, 6, null, false);
		dds0.setTarget('#', lfLoop);
		setEdges(lfLoop, lfLoop, 'a', '\n');
		lfLoop.setTarget(';', ATNSimulator.ERROR);

		setEdges(dds0, sf.addLexerState(dirDfa, 7, execOf(new LexerChannelAction(1)), true), '\n', '\r');

		DFAState zSealed = sf.addLexerState(dirDfa, 8, null, false);
		dds0.setTarget('z', zSealed);
		zSealed.initStaticAsciiSelfLoop(0L, 1L << ('z' - 64), true);

		dirDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'), false);
		assertTrue(dds0.hasFastSkipSpaceTabOnly());
		assertNotNull(dirDfa.buildAndPublishFlatLexer(dds0).directTrans);

		String s = "  \t abc;a\naaa;\n\r\nzz\r;";
		assertTrue(scanBatch(dirDfa, s, s.length(), out, 32, cur, -1, 3) >= 7);
		assertEquals(FlatLexerTable.STOP_EOF, cur[3]);
		for (String miss : new String[] { "   ", "  \u00e9", "e\n" }) {
			assertBatch(dirDfa, miss, out, cur, -1, 3, 0, FlatLexerTable.STOP_MISS);
		}
		cur = new int[] { 0, 16384, 0, -1, 3, 0 };
		assertEquals(0, dirDfa.scanFlatStringBatch(";", 1, out, 32, cur));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, cur[3]);

		assertBatch(dirDfa, "a\n" + repeatChar('a', 2100) + ";", out, cur, -1, 3, 0, FlatLexerTable.STOP_SLOW);
		String manyLf = "#" + repeatChar('\n', 16390) + ";";
		assertBatch(dirDfa, manyLf, out, cur, -1, 3, 0, FlatLexerTable.STOP_SLOW);
		assertEquals(-1L, FlatLexerLineBreakWalker.scanLeadingRun(manyLf, manyLf.length(), 1, (1L << '\n'), true));

		// Tab inside multi-char token stays on line 1; leading hidden ld==0 and ld!=0
		DFA tabDfa = createLexerDfa(1025);
		DFAState tds0 = newStart(tabDfa, sf);
		DFAState tabMid = addEdgeWithErr(tabDfa, sf, tds0, '\t', 1, null, ';');
		tabMid.setTarget('\t', tabMid);
		tabMid.setTarget('x', sf.addLexerState(tabDfa, 1, null, true));
		assertNotNull(tabDfa.buildAndPublishFlatLexer(tds0));
		assertEquals(1, scanBatch(tabDfa, "\t\tx", 3, out, 32, cur, -1, 3));
		assertEquals(1, cur[1]);

		DFA hidDfa = createLexerDfa(1025);
		DFAState hds0 = newStart(hidDfa, sf);
		hds0.setTarget(';', sf.addLexerState(hidDfa, 1, null, true));
		hidDfa.initStaticFastHiddenLo((1L << ' ') | (1L << '\n'), 1, true);
		assertNotNull(hidDfa.buildAndPublishFlatLexer(hds0));
		assertEquals(2, scanBatch(hidDfa, " ; \n ;", 6, out, 32, cur, 0, 3));
		assertEquals(2, cur[1]);

		// Building marker & stale epoch/startState guards
		int epoch = ((Integer) getField(dirDfa, "clearEpoch")).intValue();
		setField(dirDfa, "flatLexer", FlatLexerTable.newBuildingMarker(epoch));
		assertNull(dirDfa.buildAndPublishFlatLexer(dds0));
		setField(dirDfa, "flatLexer", FlatLexerTable.newBuildingMarker(epoch - 1));
		assertNotNull(dirDfa.buildAndPublishFlatLexer(dds0));

		int pp = FlatLexerTable.packPageParams(0, 16, 3, -1);
		DFAState altStart = sf.addLexerState(dirDfa, 0, null, false);
		altStart.markStaticLexerStart();
		dirDfa.s0.set(altStart);
		assertStaleGuards(dirDfa, out, cur, interp, pp);

		dirDfa.s0.set(dds0);
		setField(dirDfa, "clearEpoch", Integer.valueOf(epoch + 1));
		assertStaleGuards(dirDfa, out, cur, interp, pp);
	}

	private static void assertStaleGuards(DFA dfa, long[] out, int[] cur, LexerATNSimulator interp, int pp) {
		assertEquals(-1L, dfa.scanFlatStringPage(";", out, 0, interp, pp));
		assertEquals(-1L, dfa.scanFlatBytePage(new byte[] { ';' }, (1L << 32), out, interp, pp));
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1, scanBatch(dfa, ";", 1, out, 16, cur, -1, 3));
	}

	@Test
	public void testBuilderEdgePathsAtnRuleGateAndReflectiveProbes() {
		ATN lexAtn = buildLexerMatchA();
		DFA dfa = lexAtn.modeToDFA[0];

		Class<?>[] hidSig = new Class<?>[] { short[].class, int[].class, long.class, int.class };
		short[] raw = new short[4 << 7];
		int[] meta = new int[4];
		assertEquals(0, ((Integer) invokeStatic(FlatLexerTableBuilder.class, "resolveFastHiddenEmitWord", hidSig, raw, meta, 1L << ' ', 4)).intValue());
		raw[(1 << 7) | ' '] = FlatLexerTable.EDGE_ERROR;
		assertEquals(0, ((Integer) invokeStatic(FlatLexerTableBuilder.class, "resolveFastHiddenEmitWord", hidSig, raw, meta, 1L << ' ', 1)).intValue());
		raw[(1 << 7) | ' '] = 2;
		raw[(1 << 7) | '\t'] = 3;
		assertEquals(0, ((Integer) invokeStatic(FlatLexerTableBuilder.class, "resolveFastHiddenEmitWord",
			hidSig, raw, meta, (1L << ' ') | (1L << '\t'), 1)).intValue());
		meta[2] = metaPlain(1, 0);
		assertEquals(0, ((Integer) invokeStatic(FlatLexerTableBuilder.class, "resolveFastHiddenEmitWord", hidSig, raw, meta, 1L << ' ', 1)).intValue());
		meta[2] = metaChannel(1, 2, 0);
		assertEquals(0, ((Integer) invokeStatic(FlatLexerTableBuilder.class, "resolveFastHiddenEmitWord", hidSig, raw, meta, 1L << ' ', 1)).intValue());

		Class<?>[] stSig = new Class<?>[] { DFAState.class };
		Class<?> coldDfaCls;
		try {
			coldDfaCls = Class.forName("org.antlr.v4.runtime.atn.ColdDfaSupport");
		}
		catch (ClassNotFoundException e) {
			throw new AssertionError(e);
		}
		assertFalse(org.antlr.v4.runtime.atn.LexerMintermEdgeCache.isStaticEofError(null));
		for (ATNConfigSet cs : new ATNConfigSet[] { null, new ATNConfigSet(), new ATNConfigSet().clone(true) }) {
			assertFalse((Boolean) invokeStatic(coldDfaCls, "isStaticEofError", stSig, new DFAState(dfa, cs)));
		}
		ATNConfigSet semSet = new ATNConfigSet();
		semSet.add(ATNConfig.create(lexAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		assertFalse((Boolean) invokeStatic(coldDfaCls, "isStaticEofError", stSig, new DFAState(dfa, semSet.clone(true))));

		ATNConfigSet okSet = new ATNConfigSet();
		okSet.add(ATNConfig.create(lexAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		DFAState bigPred = new DFAState(dfa, okSet.clone(true));
		bigPred.setAcceptState(new AcceptStateInfo(100000));
		assertEquals(FlatLexerTable.KIND_SLOW, kindOf((Integer) invokeStatic(FlatLexerTableBuilder.class, "classifyAcceptState", stSig, bigPred)));
		DFAState twoAct = new DFAState(dfa, okSet.clone(true));
		twoAct.setAcceptState(new AcceptStateInfo(1, execOf(LexerSkipAction.INSTANCE, new LexerChannelAction(1))));
		assertEquals(FlatLexerTable.KIND_SLOW, kindOf((Integer) invokeStatic(FlatLexerTableBuilder.class, "classifyAcceptState", stSig, twoAct)));

		// fastAscii == false (EMPTY_FAST_EDGES + SingletonEdgeMap) & >126 states with cr/lf sealed, pred=0/1022/100000
		DFAState startNoAscii = new DFAState(dfa, okSet.clone(true));
		startNoAscii.markStaticLexerStart();
		DFAState prev = startNoAscii;
		for (int i = 0; i < 130; i++) {
			ATNConfigSet c = new ATNConfigSet();
			c.add(ATNConfig.create(lexAtn.ruleToStopState[0], i + 1, PredictionContext.EMPTY_LOCAL));
			DFAState nxt = new DFAState(dfa, c.clone(true));
			nxt.stateNumber = i + 1;
			if (i == 0) {
				nxt.setAcceptState(new AcceptStateInfo(1022));
				startNoAscii.edges = new SingletonEdgeMap<DFAState>(0, 127, 'a', nxt);
				startNoAscii.asciiEdges = DFAState.EMPTY_FAST_EDGES;
			}
			else {
				if (i == 1) {
					nxt.setTarget('\r', nxt);
				}
				else if (i == 2) {
					nxt.initStaticAsciiSelfLoop(0L, 0L, true);
					nxt.setTarget('b', startNoAscii);
				}
				AcceptStateInfo acc = i == 3 ? new AcceptStateInfo(0)
					: (i == 4 ? new AcceptStateInfo(100000)
					: (i == 5 ? new AcceptStateInfo(1, execOf(LexerSkipAction.INSTANCE, new LexerChannelAction(1)))
					: new AcceptStateInfo(1)));
				nxt.setAcceptState(acc);
				prev.setTarget('a', nxt);
			}
			prev = nxt;
		}
		FlatLexerTable built = FlatLexerTableBuilder.build(dfa, startNoAscii, dfa.getClearEpoch(), 0);
		assertNull(built.directTrans);
		assertNotNull(built.trans);

		// Sealed lfLoop/crLoop, empty LexerActionExecutor, plain type 40000
		DFA dfa2 = buildLexerMatchA().modeToDFA[0];
		DFAState bs0 = new DFAState(dfa2, okSet.clone(true));
		bs0.markStaticLexerStart();
		dfa2.states.put(bs0, bs0);
		dfa2.s0.set(bs0);
		DfaStateFactory sf = new DfaStateFactory(50);
		DFAState stLf = sf.addLexerState(dfa2, 1, null, false);
		stLf.initStaticAsciiSelfLoop(1L << '\n', 0L, true);
		stLf.setTarget('\n', stLf);
		bs0.setTarget('a', stLf);
		DFAState stCr = sf.addLexerState(dfa2, 2, null, false);
		stCr.initStaticAsciiSelfLoop(1L << '\r', 0L, true);
		stCr.setTarget('\r', stCr);
		bs0.setTarget('b', stCr);
		bs0.setTarget('c', sf.addLexerState(dfa2, 3, execOf(), false));
		bs0.setTarget('d', sf.addLexerState(dfa2, 40000, null, false));
		assertTrue(FlatLexerTableBuilder.build(dfa2, bs0, dfa2.getClearEpoch(), 0).stateMeta.length >= 5);

		// ATN rule-count gate: 2 rules -> directTrans != null; 50 rules -> compressed short[]
		ATN smallAtn = buildMiniGateAtn(2);
		populateMiniAtn(smallAtn, "foo bar\n");
		assertNotNull(FlatLexerTableBuilder.build(smallAtn.modeToDFA[0], smallAtn.modeToDFA[0].s0.get(), 1, 0).directTrans);
		ATN largeAtn = buildMiniGateAtn(50);
		populateMiniAtn(largeAtn, "foo bar\n");
		FlatLexerTable largeTbl = FlatLexerTableBuilder.build(largeAtn.modeToDFA[0], largeAtn.modeToDFA[0].s0.get(), 1, 0);
		assertNull(largeTbl.directTrans);
		assertNotNull(largeTbl.trans);
	}

	@Test
	public void testFlatLexerStateBackoffProbingSaturationAndConcurrencyRaces() throws Exception {
		FlatLexerState st = new FlatLexerState();
		st.noteAsciiEdge();
		assertEquals(0, st.edgeTick);
		assertFalse(st.advanceStability(0, 10, 0));
		assertFalse(st.advanceStability(1, 10, 0));
		assertFalse(st.advanceStability(2, 0));
		assertFalse(st.advanceStability(2, -5));
		assertFalse(st.advanceStability(2, 256, 0));
		st.noteAsciiEdge();
		assertEquals(1, st.edgeTick);
		assertFalse(st.advanceStability(2, 256, 0));
		assertFalse(st.advanceStability(2, 256, 0));
		assertTrue(st.advanceStability(2, 256, 0));

		st.resetAfterInvalidate(2);
		assertStableAfter(st, 2, 256, 0, 3);
		st.noteAsciiEdge();
		assertEquals(2, st.edgeTick);

		st.resetForClear();
		assertEquals(2, st.epochStartEdgeTick);
		st.noteAsciiEdge();
		assertEquals(2, st.edgeTick);
		assertStableAfter(st, 2, 256, 1, 32);

		st.resetForClear();
		assertStableAfter(st, 2, 256, 5, 128);

		st.resetForClear();
		assertFalse(st.advanceStability(Integer.MAX_VALUE, 256, 5));
		assertFalse(st.advanceStability(Integer.MAX_VALUE, 256, 5));
		st.missesAndRebuilds = 0xFFFF << 16;
		st.resetAfterInvalidate(Integer.MAX_VALUE);
		assertEquals(0xFFFF, st.missesAndRebuilds >>> 16);

		// Tick threshold scaling (<= 128 vs 274) + scanLeadingRun packed terminating char
		for (int[] tc : new int[][] { { 80, 40, 1, 6 }, { 274, 127, 21, 16 } }) {
			FlatLexerState probe = new FlatLexerState();
			probe.edgeTick = tc[0];
			for (int i = 0; i < tc[2]; i++) {
				assertFalse(probe.advanceStability(tc[1], 256));
			}
			boolean ready = false;
			for (int i = 0; i < tc[3] && !ready; i++) {
				ready = probe.advanceStability(tc[1], 256);
			}
			assertTrue(ready);
		}

		long wsMask = (1L << ' ') | (1L << '\t') | (1L << '\r') | (1L << '\n');
		long packed = FlatLexerLineBreakWalker.scanLeadingRun("  \r\n\t  abc", 10, 0, wsMask, true);
		assertEquals(7, (int) (packed & 0xFFFFFL));
		assertEquals(1, (int) ((packed >>> 40) & 0x3FFFL));
		assertEquals(4, (int) ((packed >>> 20) & 0xFFFFFL));
		assertEquals('a', (int) (packed >>> 54));

		// armProbing before initial s0, building marker, existing table, saturation & growth miss
		DFA armDfa = createLexerDfa(128);
		assertFalse(armDfa.ensureFlatLexerReady(100));
		FlatLexerState armFs = (FlatLexerState) getField(armDfa, "flatState");
		assertTrue(armFs.missesAndRebuilds < 0);
		invoke(armFs, "activateProbing", new Class<?>[0]);
		armDfa.onLexerAsciiEdgeAdded();
		assertEquals(1, armFs.edgeTick);

		DFAState ds0 = new DFAState(armDfa.getEmptyEdgeMap(), armDfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		armDfa.s0.set(ds0);
		int ep = armDfa.getClearEpoch();
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(ep);
		assertTrue(armDfa.casFlatLexer(null, marker));
		assertNull(armFs.buildAndPublish(armDfa, ds0));
		assertFalse(armDfa.ensureFlatLexerReady(1));
		assertEquals(-1, armDfa.scanFlatStringBatch("a", 1, new long[8], 8, new int[6]));
		FlatLexerTable dummy = new FlatLexerTable(armDfa, ds0, ep, 1, 0,
			new short[128], null, null, 0, null, new int[2], new long[4],
			0L, false, false, 0L, -1, false, 0);
		assertTrue(armDfa.casFlatLexer(marker, dummy));
		assertSame(dummy, armFs.buildAndPublish(armDfa, ds0));
		assertTrue(armDfa.ensureFlatLexerReady(1));
		FlatLexerState satFs = new FlatLexerState();
		satFs.missesAndRebuilds = FlatLexerTable.REBUILD_MISS_THRESHOLD;
		satFs.recordMiss(armDfa, dummy);
		assertSame(dummy, armDfa.rawFlatLexer());
		armDfa.invalidateFlatLexerIfSame(dummy);
		assertNull(armDfa.rawFlatLexer());

		ATN matchAtn = buildLexerMatchA();
		assertEquals(1, new LexerATNSimulator(matchAtn).match(CharStreams.fromString("a"), 0));
		final DFA mDfa = matchAtn.modeToDFA[0];
		final DFAState mS0 = mDfa.s0.get();
		final FlatLexerState mFs = (FlatLexerState) getField(mDfa, "flatState");
		FlatLexerTable mBuilt = mFs.buildAndPublish(mDfa, mS0);
		assertNotNull(mBuilt);
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 5; i++) {
			mFs.recordMiss(mDfa, mBuilt);
		}
		assertNotNull(mDfa.rawFlatLexer());
		DFAState otherStart = new DFAState(mDfa, new ATNConfigSet().clone(true));
		otherStart.markStaticLexerStart();
		assertNull(mFs.buildAndPublish(mDfa, otherStart));
		mBuilt = mFs.buildAndPublish(mDfa, mS0);
		ATNConfigSet exCfg = new ATNConfigSet();
		exCfg.add(ATNConfig.create(matchAtn.ruleToStopState[0], 99, PredictionContext.EMPTY_LOCAL));
		DFAState exSt = new DFAState(mDfa, exCfg.clone(true));
		exSt.stateNumber = 99;
		mDfa.states.put(exSt, exSt);
		mFs.recordMiss(mDfa, mBuilt);

		// Concurrency race 1: 4-thread CyclicBarrier on buildAndPublish, clear, armProbing, recordMissAndShouldInvalidate
		final CyclicBarrier barrier = new CyclicBarrier(4);
		final Throwable[] errs = new Throwable[4];
		Thread[] pool = new Thread[4];
		for (int ti = 0; ti < 4; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(() -> {
				try {
					for (int round = 0; round < 60; round++) {
						if (idx == 0) {
							mDfa.casFlatLexer(mDfa.rawFlatLexer(), null);
							mDfa.s0.set(mS0);
						}
						barrier.await(10, TimeUnit.SECONDS);
						if (idx == 0 && (round & 3) == 0) {
							mFs.armProbing();
							mFs.resetAfterInvalidate(2);
						}
						else if (idx == 3 && (round & 3) == 0) {
							mDfa.clear();
							mDfa.s0.set(mS0);
						}
						else if (idx == 3) {
							for (int k = 0; k < 20; k++) {
								mFs.recordMissAndShouldInvalidate(mDfa, 1, 0);
							}
						}
						else {
							mFs.buildAndPublish(mDfa, mS0);
						}
						barrier.await(10, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) {
					errs[idx] = t;
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < 4; ti++) {
			pool[ti].join(10_000L);
			assertFalse(pool[ti].isAlive());
			if (errs[ti] != null) {
				throw new AssertionError("FlatLexerState race failed", errs[ti]);
			}
		}

		// Concurrency race 2: continuous clearer vs buildAndPublishFlatLexer (no stuck building marker)
		DfaStateFactory sf = new DfaStateFactory(800);
		final DFA raceDfa = createLexerDfa(1025);
		final DFAState rs0 = newStart(raceDfa, sf);
		DFAState rPrev = rs0;
		for (int i = 0; i < 40; i++) {
			DFAState n = sf.addLexerState(raceDfa, 1, null, false);
			rPrev.setTarget('a', n);
			rPrev = n;
		}
		rs0.setTarget(';', sf.addLexerState(raceDfa, 1, null, true));
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> clearerErr = new AtomicReference<Throwable>();
		final CountDownLatch started = new CountDownLatch(1);
		Thread clearer = new Thread(() -> {
			started.countDown();
			try {
				while (!stop.get()) {
					raceDfa.clear();
					raceDfa.s0.set(rs0);
				}
			}
			catch (Throwable t) {
				clearerErr.compareAndSet(null, t);
			}
		});
		clearer.start();
		try {
			assertTrue(started.await(10, TimeUnit.SECONDS));
			for (int i = 0; i < 400; i++) {
				raceDfa.buildAndPublishFlatLexer(rs0);
			}
		}
		finally {
			stop.set(true);
			clearer.join(10_000L);
			assertFalse(clearer.isAlive());
		}
		assertNull(clearerErr.get());
		raceDfa.s0.set(rs0);
		FlatLexerTable rebuilt = raceDfa.buildAndPublishFlatLexer(rs0);
		assertNotNull(rebuilt);
		assertSame(rs0, rebuilt.startState);

		// Deterministic FlatLexerState.buildAndPublish stale-epoch (L294-295) and swapped-s0 (L301) guards
		final DFA dclDfa = createLexerDfa(10);
		DfaStateFactory df = new DfaStateFactory(900);
		final DFAState dclS0 = newStart(dclDfa, df);
		dclS0.setTarget('a', df.addLexerState(dclDfa, 1, null, true));
		final FlatLexerTable[] lockedOut = new FlatLexerTable[1];
		final AtomicReference<Throwable> blockedErr = new AtomicReference<Throwable>();
		Thread blocked = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					lockedOut[0] = dclDfa.buildAndPublishFlatLexer(dclS0);
				}
				catch (Throwable t) {
					blockedErr.compareAndSet(null, t);
				}
			}
		});
		Object flatLock = org.antlr.v4.runtime.atn.ReflectTestSupport.getField(dclDfa, "flatState");
		synchronized (flatLock) {
			blocked.start();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15L);
			while (blocked.getState() != Thread.State.BLOCKED && blocked.isAlive() && System.nanoTime() - deadline < 0L) {
				Thread.yield();
			}
			dclDfa.clear();
		}
		blocked.join(15_000L);
		assertFalse("blocked worker must terminate", blocked.isAlive());
		assertNull(blockedErr.get());
		assertNull(lockedOut[0]);

		// Swapped s0 != ds0 after build (L301 false branch)
		DFAState otherS0 = df.addLexerState(dclDfa, 0, null, false);
		dclDfa.s0.set(otherS0);
		assertNull(dclDfa.buildAndPublishFlatLexer(dclS0));
	}

	@Test
	public void testResetAfterInvalidateCasContention() throws Exception {
		final FlatLexerState fs = new FlatLexerState();
		fs.armProbing();

		final int workers = 2;
		final CountDownLatch ready = new CountDownLatch(workers);
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		Thread[] mutators = new Thread[workers];
		int rounds = 0;
		boolean anyHung = false;
		try {
			for (int i = 0; i < workers; i++) {
				mutators[i] = new Thread(new Runnable() {
					@Override
					public void run() {
						ready.countDown();
						try {
							int n = 0;
							while (!stop.get()) {
								fs.missesAndRebuilds = (1 << 31) | ((n++ & 0x7FFF) + 1);
								if ((n & 0x3FFF) == 0) {
									Thread.yield();
								}
							}
						}
						catch (Throwable t) {
							err.compareAndSet(null, t);
						}
					}
				});
				mutators[i].start();
			}

			assertTrue(ready.await(15, TimeUnit.SECONDS));
			long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_000L);
			int overlaps = 0;
			do {
				fs.resetAfterInvalidate(10);
				rounds++;
				if ((fs.missesAndRebuilds & 0xFFFF) != 0) {
					overlaps++;
				}
			} while (overlaps < 25 && System.nanoTime() - deadline < 0L);
		}
		finally {
			stop.set(true);
			boolean interrupted = false;
			for (Thread t : mutators) {
				if (t != null) {
					try {
						t.join(15_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
					if (t.isAlive()) {
						anyHung = true;
						t.interrupt();
					}
				}
			}
			if (anyHung) {
				for (Thread t : mutators) {
					if (t != null && t.isAlive()) {
						try {
							t.join(5_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
					}
				}
			}
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
		assertFalse("mutator thread must terminate", anyHung);
		assertNull(err.get());
		assertTrue(rounds > 0);
	}

	private static ATN buildMiniGateAtn(int totalRules) {
		AtnBuilder b = AtnBuilder.lexer(totalRules);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		b.atn.defineDecisionState(ts);
		addPlusSetRule(b, ts, 0, 1, IntervalSet.of('a', 'z'), -1);
		addPlusSetRule(b, ts, 1, 2, charsOf(' ', '\t', '\r', '\n'), 0);
		for (int i = 2; i < totalRules; i++) {
			RuleStartState rk = b.lexerRule(i, i + 1);
			atom(rk, rk.stopState, 0x0100 + i);
			eps(ts, rk);
		}
		b.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		ATN atn = b.build();
		freezeOptimized(atn);
		return atn;
	}

	private static void populateMiniAtn(ATN atn, String text) {
		CommonTokenStream cts = new CommonTokenStream(newDirectLexer(atn, text, true));
		cts.fill();
		assertTrue(cts.size() >= 2 && cts.get(cts.size() - 1).getType() == Token.EOF);
	}
}
