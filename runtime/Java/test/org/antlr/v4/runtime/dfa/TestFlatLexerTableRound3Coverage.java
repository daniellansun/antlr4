/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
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
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive unit tests covering compressed ({@code > 126} states) and direct
 * ({@code <= 126} states) {@link FlatLexerTable} builds and walks,
 * {@link FlatLexerTableBuilder} static EOF proofs, {@link FlatLexerTableSupport}
 * multi-line/batch bridges, {@link FlatLexerState} edge-tick invalidation,
 * {@link SingletonEdgeMap} identity returns, and {@link DFAState} locked/unlocked
 * idempotency paths.
 */
public class TestFlatLexerTableRound3Coverage {

	private int nextStateId = 100;

	private static DFA createLexerDfa() {
		ATN atn = new ATN(ATNType.LEXER, 1025);
		TokensStartState start = new TokensStartState();
		start.atn = atn;
		start.stateNumber = 0;
		atn.addState(start);
		atn.modeToStartState.add(start);
		return new DFA(start, 0);
	}

	private static DFA createParserDfa() {
		ATN atn = new ATN(ATNType.PARSER, 32);
		BasicState start = new BasicState();
		start.atn = atn;
		start.stateNumber = 0;
		atn.addState(start);
		return new DFA(start, 0);
	}

	private DFAState addLexerState(DFA dfa, int acceptType, LexerActionExecutor exec, boolean terminal) {
		ATNConfigSet cfgs = new ATNConfigSet();
		ATNState st = terminal ? new RuleStopState() : new BasicState();
		st.stateNumber = nextStateId++;
		cfgs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs.clone(true));
		if (acceptType != 0) {
			s.setAcceptState(new AcceptStateInfo(acceptType, exec));
		}
		return dfa.addState(s);
	}

	@Test
	public void testCompressedTableOver126StatesWalkAndCompression() {
		DFA dfa = createLexerDfa();
		DFAState ds0 = addLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();

		// Build a 132-state chain (> 126 states) to force equivalence-class compressed short[] table.
		// Start with 'a', walk 130 intermediate states on 'b', finish on terminal 'c' (type 10).
		DFAState cur = addLexerState(dfa, 11, null, false);
		ds0.setTarget('a', cur);
		for (int i = 0; i < 130; i++) {
			DFAState nxt = addLexerState(dfa, (i == 60) ? 12 : 0, null, false);
			cur.setTarget('b', nxt);
			cur.setTarget(';', ATNSimulator.ERROR);
			cur = nxt;
		}
		DFAState termC = addLexerState(dfa, 10, null, true);
		cur.setTarget('c', termC);
		cur.setTarget(';', ATNSimulator.ERROR);
		// Non-terminal self-loop state with LF + sealed exit on 'x' and 'y' (type 13)
		DFAState sl = addLexerState(dfa, 13, null, false);
		ds0.setTarget('x', sl);
		sl.setTarget('x', sl);
		sl.setTarget('\n', sl);
		sl.setTarget(';', ATNSimulator.ERROR);
		// Sealed ASCII self-loop state on 'z' (type 14)
		DFAState sealed = addLexerState(dfa, 14, null, false);
		ds0.setTarget('z', sealed);
		sealed.initStaticAsciiSelfLoop(0L, 1L << ('z' - 64), true);
		// State with ATN EOF transition (non-EOF-error -> WALK_MISS at EOF) on 'q'
		DFAState qState = addLexerState(dfa, 15, null, false);
		qState.configs.get(0).getState().addTransition(new AtomTransition(new RuleStopState(), IntStream.EOF));
		ds0.setTarget('q', qState);
		// Non-accepting state with explicit ERROR on ';' and EOF (WALK_SLOW) on 'k'
		DFAState kState = addLexerState(dfa, 0, null, false);
		ds0.setTarget('k', kState);
		kState.setTarget(';', ATNSimulator.ERROR);
		// Non-plain 1-char terminal (SKIP on '!' -> startTrans < START_PLAIN_MIN)
		DFAState skipBang = addLexerState(dfa, 20, new LexerActionExecutor(new LexerAction[]{LexerSkipAction.INSTANCE}), true);
		ds0.setTarget('!', skipBang);
		// Single-char terminal ';' (type 1)
		DFAState semi = addLexerState(dfa, 1, null, true);
		ds0.setTarget(';', semi);
		// Multi-line chain starting on 'm', stepping on '\r'/'\n' to terminal 'n' (type 21)
		DFAState m1 = addLexerState(dfa, 22, null, false);
		DFAState m2 = addLexerState(dfa, 0, null, false);
		DFAState mTerm = addLexerState(dfa, 21, null, true);
		ds0.setTarget('m', m1);
		m1.setTarget('\n', m2);
		m2.setTarget('\n', mTerm);
		m2.setTarget(';', ATNSimulator.ERROR);
		// Sealed self-loop that hits non-ASCII or EOF
		DFAState wLoop = addLexerState(dfa, 23, null, false);
		ds0.setTarget('w', wLoop);
		wLoop.setTarget('w', wLoop);
		wLoop.setTarget('\r', mTerm);
		wLoop.setTarget(';', ATNSimulator.ERROR);

		dfa.s0.set(ds0);
		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);
		assertNull("Table with >126 states must use compressed short[] transitions", tbl.directTrans);
		assertNotNull(tbl.trans);

		long[] out = new long[32];
		int[] cursor = new int[6];

		// 1. Walk compressed chain + terminal + self-loop + sealed exit + skipBang + multi-line terminal
		StringBuilder chain = new StringBuilder("a");
		for (int i = 0; i < 130; i++) chain.append('b');
		chain.append("c;!zzz;xxx;xx\nx;m\n\n;w\r;");
		String text = chain.toString();
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		int count = dfa.scanFlatStringBatch(text, text.length(), out, out.length, cursor);
		assertTrue(count >= 9);
		assertEquals(text.length(), cursor[0]);
		assertEquals(FlatLexerTable.STOP_EOF, cursor[3]);

		// 2. Compressed walk hitting EOF error -> accept, EOF miss -> STOP_MISS, non-ASCII -> STOP_MISS
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch("xxx", 3, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_EOF, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("q", 1, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("x\u00e9", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		// 3. Compressed walk hitting unbuilt edge ('x?') -> STOP_MISS, non-accept ERROR ('k;') -> STOP_SLOW, k at EOF -> STOP_SLOW
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("x?", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("k;", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("k", 1, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// 4. Compressed walk hitting '\r' mid-token -> walkWithLineBreaks -> terminal on '\r' followed by '\n' vs bare '\r'
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch("w\r\n", 2, out, out.length, cursor));
		assertEquals(2, cursor[1]);

		// 5. Compressed walk multi-line non-ASCII, unbuilt edge, EOF miss, non-accept slow, and sealed exit
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("m\n\u00e9", 3, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("m\n?", 3, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch("m\n;", 3, out, out.length, cursor));
	}

	@Test
	public void testSupportBatchBridgesKeepChannelGuardsAndEdgeTickInvalidation() {
		DFA dfa = createLexerDfa();
		DFAState ds0 = addLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();
		DFAState semi = addLexerState(dfa, 1, null, true);
		ds0.setTarget(';', semi);
		DFAState nlSkip = addLexerState(dfa, 2, new LexerActionExecutor(new LexerAction[]{LexerSkipAction.INSTANCE}), true);
		ds0.setTarget('\n', nlSkip);
		DFAState multiAct = addLexerState(dfa, 3, new LexerActionExecutor(new LexerAction[]{
			LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE}), false);
		ds0.setTarget('&', multiAct);
		multiAct.setTarget(';', ATNSimulator.ERROR);

		// State with PREDICATE transition and state with semantic context in configs -> isStaticEofError returns false
		DFAState predTransState = addLexerState(dfa, 4, null, false);
		predTransState.configs.get(0).getState().addTransition(new PredicateTransition(new BasicState(), 0, 0, false));
		ds0.setTarget('p', predTransState);

		ATNConfigSet semCfgs = new ATNConfigSet();
		BasicState semSt = new BasicState();
		semSt.stateNumber = nextStateId++;
		semCfgs.add(ATNConfig.create(semSt, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFAState semState = dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), semCfgs.clone(true)));
		semState.setAcceptState(new AcceptStateInfo(5));
		ds0.setTarget('s', semState);

		// State with mutable (non-readOnly) configs -> isStaticEofError returns false
		ATNConfigSet mutCfgs = new ATNConfigSet();
		BasicState mutSt = new BasicState();
		mutSt.stateNumber = nextStateId++;
		mutCfgs.add(ATNConfig.create(mutSt, 1, PredictionContext.EMPTY_LOCAL));
		DFAState mutState = dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), mutCfgs));
		mutState.setAcceptState(new AcceptStateInfo(6));
		ds0.setTarget('u', mutState);

		// Multi-line sealed self-loop with LF + non-accepting multi-line error
		DFAState lfComment = addLexerState(dfa, 7, null, false);
		ds0.setTarget('#', lfComment);
		lfComment.setTarget('a', lfComment);
		lfComment.setTarget('\n', lfComment);
		lfComment.setTarget(';', ATNSimulator.ERROR);
		DFAState badMl = addLexerState(dfa, 0, null, false);
		ds0.setTarget('~', badMl);
		badMl.setTarget('\n', badMl);
		badMl.setTarget(';', ATNSimulator.ERROR);

		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), true);
		dfa.s0.set(ds0);

		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);
		assertNotNull("<= 126 states must use direct byte[] table", tbl.directTrans);

		long[] out = new long[300];
		int[] cursor = new int[6];

		// 1. outOff >= outLimit -> STOP_FULL with 0 written
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 10;
		assertEquals(0, dfa.scanFlatStringBatch(";;;", 3, out, 10, cursor));
		assertEquals(FlatLexerTable.STOP_FULL, cursor[3]);

		// 2. keepChannel > 0 and keepChannel < -1 -> STOP_SLOW in both scanBatch and scanPage
		for (int badKeep : new int[]{-2, 1, 5}) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = badKeep; cursor[4] = 3; cursor[5] = 0;
			assertEquals(0, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
			assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);
		}
		LexerATNSimulator tmpInterp = new LexerATNSimulator(dfa.atnStartState.atn);
		long slowPage = dfa.scanFlatStringPage(";", out, 0, tmpInterp, FlatLexerTable.packPageParams(0, 16, 3, 2));
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((slowPage >>> 16) & 0xFL));

		// 3. outLimit > 256 exercises non-direct arraycopy chunk loop in scanBatch + limit < data.length()
		StringBuilder semis = new StringBuilder();
		for (int i = 0; i < 280; i++) semis.append(';');
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(270, dfa.scanFlatStringBatch(semis.toString(), 270, out, 280, cursor));
		assertEquals(FlatLexerTable.STOP_EOF, cursor[3]);

		// 4. Leading skip starting directly with '\n' exercises scanLeadingRun initial line-break path
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch("\n\n ;", 4, out, 16, cursor));
		assertEquals(3, cursor[1]);

		// 5. Multi-action state '&;' -> KIND_SLOW, bad multi-line '~ \n;' -> STOP_SLOW, EOF miss on 'p', 's', 'u'
		for (String s : new String[]{"&;", "~\n;"}) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			assertEquals(0, dfa.scanFlatStringBatch(s, s.length(), out, 16, cursor));
			assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);
		}
		for (String s : new String[]{"p", "s", "u"}) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			assertEquals(0, dfa.scanFlatStringBatch(s, s.length(), out, 16, cursor));
			assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);
		}

		// 6. Misses WITHOUT DFA state/edge growth must NOT invalidate table (hits FlatLexerState saturation lines 96-97)
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; i++) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			dfa.scanFlatStringBatch("p", 1, out, 16, cursor);
		}
		assertTrue("Table must stay active when neither states nor edgeTick grew", dfa.ensureFlatLexerReady(1));

		// 7. Adding an ASCII edge between existing states bumps edgeTick -> triggers invalidation on next miss!
		dfa.onLexerAsciiEdgeAdded();
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		dfa.scanFlatStringBatch("p", 1, out, 16, cursor);
		assertEquals(-1L, dfa.scanFlatStringPage(";", out, 0, tmpInterp, FlatLexerTable.packPageParams(0, 16, 3, -1)));

		// 8. FlatLexerState tokensHint <= 0 branch & parser DFA (flatState == null) safe no-ops
		FlatLexerState fs = new FlatLexerState();
		assertFalse(fs.advanceStability(2, 0));
		assertFalse(fs.advanceStability(2, -5));
		DFA parserDfa = createParserDfa();
		parserDfa.onLexerAsciiEdgeAdded();
		DFAState pStart = new DFAState(parserDfa.getEmptyEdgeMap(), parserDfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		parserDfa.s0.set(pStart);
		assertNull(parserDfa.buildAndPublishFlatLexer(pStart));
		assertFalse(parserDfa.ensureFlatLexerReady(1000));
	}

	@Test
	public void testBuilderStateCapAndConcurrentClearRace() throws Exception {
		// 1. > MAX_FLAT_STATES (4096) reachable states -> capped cleanly at MAX_FLAT_STATES, edge beyond cap is EDGE_MISS
		DFA bigDfa = createLexerDfa();
		DFAState s0 = addLexerState(bigDfa, 0, null, false);
		s0.markStaticLexerStart();
		DFAState prev = s0;
		for (int i = 0; i <= FlatLexerTable.MAX_FLAT_STATES + 2; i++) {
			DFAState nxt = addLexerState(bigDfa, 1, null, false);
			prev.setTarget('a', nxt);
			prev = nxt;
		}
		bigDfa.s0.set(s0);
		FlatLexerTable cappedTbl = bigDfa.buildAndPublishFlatLexer(s0);
		assertNotNull(cappedTbl);
		assertEquals(FlatLexerTable.MAX_FLAT_STATES + 1, cappedTbl.stateMeta.length);

		// 2. Concurrent buildAndPublishFlatLexer vs DFA.clear() stress (no stuck marker / ABA)
		final DFA raceDfa = createLexerDfa();
		final DFAState rs0 = addLexerState(raceDfa, 0, null, false);
		rs0.markStaticLexerStart();
		DFAState rSemi = addLexerState(raceDfa, 1, null, true);
		rs0.setTarget(';', rSemi);
		raceDfa.s0.set(rs0);

		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> clearerError = new AtomicReference<Throwable>();
		final CountDownLatch started = new CountDownLatch(1);
		Thread clearer = new Thread(new Runnable() {
			@Override
			public void run() {
				started.countDown();
				try {
					while (!stop.get()) {
						raceDfa.clear();
						raceDfa.s0.set(rs0);
					}
				}
				catch (Throwable t) {
					clearerError.compareAndSet(null, t);
				}
			}
		});
		clearer.start();
		assertTrue(started.await(10, TimeUnit.SECONDS));
		for (int i = 0; i < 400; i++) {
			raceDfa.buildAndPublishFlatLexer(rs0);
		}
		stop.set(true);
		clearer.join(10_000L);
		assertFalse("Clearer thread must terminate promptly", clearer.isAlive());
		assertNull("Clearer thread must not throw", clearerError.get());
		raceDfa.s0.set(rs0);
		FlatLexerTable rebuilt = raceDfa.buildAndPublishFlatLexer(rs0);
		assertNotNull("After contention ends, table must build cleanly (marker never leaked)", rebuilt);
		assertSame(rs0, rebuilt.startState);
	}

	@Test
	public void testSingletonEdgeMapIdentityAndDfaStateIdempotency() {
		DFA pDfa = createParserDfa();
		DFAState target = new DFAState(pDfa.getEmptyEdgeMap(), pDfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		SingletonEdgeMap<DFAState> map = new SingletonEdgeMap<DFAState>(-1, 32, 5, target);
		assertSame("Same key and value must return identical SingletonEdgeMap", map, map.put(5, target));
		assertEquals(target, map.get(5));

		// DFAState: initStaticAsciiSelfLoop unlocked no-op fast return, explicit unseal (sealed=false), & unseal on setAcceptState(null)
		DFA lDfa = createLexerDfa();
		DFAState ls = addLexerState(lDfa, 10, null, false);
		long mask = (1L << ' ') | (1L << '\t');
		ls.initStaticAsciiSelfLoop(mask, 0L, true);
		assertTrue("Sealed static self-loop must mark state complete", ls.isAsciiSelfComplete());
		assertTrue(ls.getAsciiSelfLoopSnapshot().sealed);
		// Second identical call exercises unlocked isNoOpStaticAsciiSelfLoop fast return
		ls.initStaticAsciiSelfLoop(mask, 0L, true);
		assertTrue(ls.getAsciiSelfLoopSnapshot().sealed);
		// Explicit unseal with same mask and sealed=false MUST unseal (not silently no-op!)
		ls.initStaticAsciiSelfLoop(mask, 0L, false);
		assertFalse("initStaticAsciiSelfLoop(mask, 0L, false) must unseal previously sealed state",
			ls.getAsciiSelfLoopSnapshot().sealed);
		assertFalse(ls.isAsciiSelfComplete());
		// Re-seal then clear accept state -> unseals snapshot
		ls.initStaticAsciiSelfLoop(mask, 0L, true);
		assertTrue(ls.getAsciiSelfLoopSnapshot().sealed);
		// Zero-mask no-op
		DFAState ls2 = addLexerState(lDfa, 10, null, false);
		ls2.initStaticAsciiSelfLoop(0L, 0L, false);
		// Clear accept state -> unseals snapshot
		ls.setAcceptState(null);
		assertFalse(ls.isAcceptState());
		assertFalse(ls.getAsciiSelfLoopSnapshot().sealed);

		// Context-sensitive state: setContextBit & setContextTarget idempotent repeat + null target
		DFAState cs = new DFAState(pDfa.getEmptyEdgeMap(), pDfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		cs.setContextSensitive(pDfa.atnStartState.atn);
		cs.setContextSymbol(5);
		cs.setContextSymbol(5); // idempotent hit
		cs.setContextSymbol(200); // grows word array
		cs.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, target);
		cs.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, target); // idempotent hit
		assertSame(target, cs.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY));
		cs.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, null);
		assertNull(cs.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY));

		// DFAStateEdgeSupport.unsealSnapshot with zero masks (returns EMPTY) vs non-zero masks
		DFAState.AsciiSelfLoopSnapshot zeroSealed = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 0L);
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(zeroSealed));
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(DFAState.AsciiSelfLoopSnapshot.EMPTY));
	}

	@Test
	public void testDirectWalkMultiStepLineBreaksSpaceTabSkipOverflowAndHashCollision() throws Exception {
		// 1. Direct table (<= 126 states): walkDirect multi-step next > 0, mid-token '\n' -> WALK_LINE_BREAK,
		//    skipSpaceTab (non-empty run, EOF, non-ASCII), 1-char plain overflow, 1-char non-plain '\n' & '\r\n',
		//    walkWithLineBreaks sealed exit, EOF miss, advanceLfSelfLoop & walkWithLineBreaks & scanLeadingRun overflow!
		DFA dfa = createLexerDfa();
		DFAState ds0 = addLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();

		DFAState semi = addLexerState(dfa, 1, null, true);
		ds0.setTarget(';', semi);

		// Multi-step direct walk: 'a' -> s1 -> 'b' -> s2 -> 'c' -> termC; s1 -> '\n' -> s3 (sealed 'a' self-loop)
		DFAState s1 = addLexerState(dfa, 2, null, false);
		DFAState s2 = addLexerState(dfa, 0, null, false);
		DFAState termC = addLexerState(dfa, 3, null, true);
		DFAState s3Sealed = addLexerState(dfa, 4, null, false);
		ds0.setTarget('a', s1);
		s1.setTarget('b', s2);
		s2.setTarget('c', termC);
		s2.setTarget(';', ATNSimulator.ERROR);
		s1.setTarget('\n', s3Sealed);
		s3Sealed.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), true);

		// State reached on '\n' that has ATN EOF transition -> walkWithLineBreaks EOF miss (L167)
		DFAState mlEofMiss = addLexerState(dfa, 5, null, false);
		mlEofMiss.configs.get(0).getState().addTransition(new AtomTransition(new RuleStopState(), IntStream.EOF));
		ds0.setTarget('e', mlEofMiss);
		mlEofMiss.setTarget('\n', mlEofMiss);

		// State with LF self-loop -> advanceLfSelfLoop overflow (>= 16384 newlines)
		DFAState lfLoop = addLexerState(dfa, 6, null, false);
		ds0.setTarget('#', lfLoop);
		lfLoop.setTarget('a', lfLoop);
		lfLoop.setTarget('\n', lfLoop);
		lfLoop.setTarget(';', ATNSimulator.ERROR);

		// 1-char non-plain terminal on '\n' and '\r' (channel 1 -> hits FlatLexerTable L523-525)
		DFAState nlChan = addLexerState(dfa, 7, new LexerActionExecutor(new LexerAction[]{new LexerChannelAction(1)}), true);
		ds0.setTarget('\n', nlChan);
		ds0.setTarget('\r', nlChan);

		// Direct table sealed self-loop on 'z' hitting '\r' (L269)
		DFAState zSealed = addLexerState(dfa, 8, null, false);
		ds0.setTarget('z', zSealed);
		zSealed.initStaticAsciiSelfLoop(0L, 1L << ('z' - 64), true);

		dfa.s0.set(ds0);
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'), false);
		assertTrue(ds0.hasFastSkipSpaceTabOnly());

		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);
		assertNotNull(tbl.directTrans);

		long[] out = new long[32];
		int[] cursor = new int[6];

		// 1a. Multi-step walkDirect ('abc'), skipSpaceTab ('  \t '), mid-token '\n' -> walkWithLineBreaks sealed exit ('a\naaa'),
		//     1-char non-plain '\n' and '\r\n' (keepChannel=-1), and sealed 'z' stopping on '\r'
		String s = "  \t abc;a\naaa;\n\r\nzz\r;";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		int count = dfa.scanFlatStringBatch(s, s.length(), out, out.length, cursor);
		assertTrue(count >= 7);
		assertEquals(FlatLexerTable.STOP_EOF, cursor[3]);

		// 1b. skipSpaceTab hitting EOF ("   ") and hitting non-ASCII ("  \u00e9"), plus tabbed token staying on line 1
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("   ", 3, out, out.length, cursor));
		assertEquals(0, cursor[0]);
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("  \u00e9", 3, out, out.length, cursor));
		assertEquals(0, cursor[0]);
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		// packPageParams self-defends against out-of-range keepChannel wraparound (4095/4096 -> STOP_SLOW)
		LexerATNSimulator tabInterp = new LexerATNSimulator(dfa.atnStartState.atn);
		for (int wrapKeep : new int[]{4095, 4096, -2}) {
			long wrapRes = dfa.scanFlatStringPage(";", out, 0, tabInterp, FlatLexerTable.packPageParams(0, 16, 3, wrapKeep));
			assertEquals(FlatLexerTable.STOP_SLOW, (int) ((wrapRes >>> 16) & 0xFL));
		}

		// Multi-char token containing ASCII '\t' (char 9 < '\r') stays on line 1 without misclassifying tab as newline
		DFA tabDfa = createLexerDfa();
		DFAState tds0 = addLexerState(tabDfa, 0, null, false);
		tds0.markStaticLexerStart();
		DFAState tabMid = addLexerState(tabDfa, 1, null, false);
		DFAState tabEnd = addLexerState(tabDfa, 1, null, true);
		tds0.setTarget('\t', tabMid);
		tabMid.setTarget('\t', tabMid);
		tabMid.setTarget('x', tabEnd);
		tabMid.setTarget(';', ATNSimulator.ERROR);
		tabDfa.s0.set(tds0);
		assertNotNull(tabDfa.buildAndPublishFlatLexer(tds0));
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, tabDfa.scanFlatStringBatch("\t\tx", 3, out, out.length, cursor));
		assertEquals(1, cursor[1]);
		assertEquals(0, cursor[2]);
		assertEquals(3, cursor[0]);

		// 1c. 1-char plain terminal compact overflow (line >= 16384 -> STOP_OVERFLOW at L457-458)
		cursor[0] = 0; cursor[1] = 16384; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(";", 1, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, cursor[3]);

		// 1d. walkWithLineBreaks EOF miss ('e\n' -> WALK_MISS -> STOP_MISS at Support L167)
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("e\n", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);

		// 1e. walkWithLineBreaks coordinate overflow (acceptCol >= 2048 -> WALK_SLOW at Support L202)
		StringBuilder longLine = new StringBuilder("a\n");
		for (int i = 0; i < 2100; i++) longLine.append('a');
		longLine.append(';');
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(longLine.toString(), longLine.length(), out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// 1f. advanceLfSelfLoop lineDelta >= 16384 overflow -> WALK_SLOW at Support L138 & L234
		StringBuilder manyLf = new StringBuilder("#");
		for (int i = 0; i < 16390; i++) manyLf.append('\n');
		manyLf.append(';');
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(manyLf.toString(), manyLf.length(), out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// 2. scanLeadingRun overflow (lineDelta >= 16384 -> returns -1L at Support L300)
		assertEquals(-1L, FlatLexerTableSupport.scanLeadingRun(manyLf.toString(), manyLf.length(), 1, (1L << '\n'), true));

		// 3. Leading hidden run with both ld == 0 (" ;") and ld != 0 (" \n ;")
		DFA hiddenDfa = createLexerDfa();
		DFAState hds0 = addLexerState(hiddenDfa, 0, null, false);
		hds0.markStaticLexerStart();
		DFAState hSemi = addLexerState(hiddenDfa, 1, null, true);
		hds0.setTarget(';', hSemi);
		hiddenDfa.s0.set(hds0);
		hiddenDfa.initStaticFastHiddenLo((1L << ' ') | (1L << '\n'), 1, true);
		assertNotNull(hiddenDfa.buildAndPublishFlatLexer(hds0));
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = 0; cursor[4] = 3; cursor[5] = 0;
		assertEquals(2, hiddenDfa.scanFlatStringBatch(" ; \n ;", 6, out, out.length, cursor));
		assertEquals(2, cursor[1]);

		// 4. FlatLexerTableBuilder queue resize (reachable states > initial queue capacity)
		//    and columnsEqual hash-collision false return (L339)
		DFA colDfa = createLexerDfa();
		DFAState cds0 = addLexerState(colDfa, 0, null, false); // id 1 (only state in colDfa.states -> triggers queue resize!)
		cds0.markStaticLexerStart();
		DFAState[] chain = new DFAState[132];
		for (int i = 0; i < chain.length; i++) {
			ATNConfigSet cfgs = new ATNConfigSet();
			BasicState st = new BasicState();
			st.stateNumber = nextStateId++;
			cfgs.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
			chain[i] = new DFAState(colDfa.getEmptyEdgeMap(), colDfa.getEmptyContextEdgeMap(), cfgs.clone(true));
		}
		// Chain chain[0] (id=2) -> chain[1] (id=3) -> ... -> chain[131] (id=133) via 'x'
		cds0.setTarget('x', chain[0]);
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].setTarget('x', chain[i + 1]);
		}
		// Engineer exact 32-bit polynomial hash collision between columns 'y' and 'z':
		// First 33 states are chained strictly by 'x', so BFS assigns chain[i] -> exact id = i + 2.
		// Placing 'y'/'z' edges on chain[32] (id=34) and chain[33] (id=35) targets already-numbered
		// states (chain[0]=2, chain[1]=3, chain[31]=33): 31*2 + 33 == 95 == 31*3 + 2!
		chain[32].setTarget('y', chain[0]);
		chain[32].setTarget('z', chain[1]);
		chain[33].setTarget('y', chain[31]);
		chain[33].setTarget('z', chain[0]);
		colDfa.s0.set(cds0);
		FlatLexerTable colTbl = colDfa.buildAndPublishFlatLexer(cds0);
		assertNotNull(colTbl);
		assertNull(colTbl.directTrans);
		assertTrue("Hash-colliding distinct columns 'y' and 'z' must NOT be merged into the same equivalence class",
			colTbl.charClass['y'] != colTbl.charClass['z']);

		// 5. DFA.buildAndPublishFlatLexer building marker fast-null (L419-420), stale startState/epoch checks,
		//    and multi-thread CAS contention (L425-426)
		java.lang.reflect.Field flatLexerField = DFA.class.getDeclaredField("flatLexer");
		flatLexerField.setAccessible(true);
		java.lang.reflect.Field clearEpochField = DFA.class.getDeclaredField("clearEpoch");
		clearEpochField.setAccessible(true);
		int epoch = clearEpochField.getInt(dfa);
		flatLexerField.set(dfa, FlatLexerTable.newBuildingMarker(epoch));
		assertNull(dfa.buildAndPublishFlatLexer(ds0));
		// Stale epoch marker is replaced cleanly
		flatLexerField.set(dfa, FlatLexerTable.newBuildingMarker(epoch - 1));
		FlatLexerTable builtTbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(builtTbl);
		// Mismatched startState & mismatched epoch guards on ensureFlatLexerReady / scanFlatStringPage / scanFlatStringBatch
		DFAState altStart = addLexerState(dfa, 0, null, false);
		altStart.markStaticLexerStart();
		dfa.s0.set(altStart);
		assertEquals(-1L, dfa.scanFlatStringPage(";", out, 0, new LexerATNSimulator(dfa.atnStartState.atn),
			FlatLexerTable.packPageParams(0, 16, 3, -1)));
		assertFalse(dfa.ensureFlatLexerReady(1));
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(-1, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
		dfa.s0.set(ds0);
		clearEpochField.setInt(dfa, epoch + 1);
		assertEquals(-1L, dfa.scanFlatStringPage(";", out, 0, new LexerATNSimulator(dfa.atnStartState.atn),
			FlatLexerTable.packPageParams(0, 16, 3, -1)));
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
		// Build a fresh table with 4 racing threads to exercise CAS loser path (L425-426)
		final int threads = 4;
		final java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(threads);
		final AtomicReference<Throwable> workerFailure = new AtomicReference<Throwable>();
		for (int round = 0; round < 60; round++) {
			flatLexerField.set(colDfa, null);
			Thread[] workers = new Thread[threads - 1];
			for (int t = 0; t < workers.length; t++) {
				workers[t] = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							barrier.await(10, TimeUnit.SECONDS);
							colDfa.buildAndPublishFlatLexer(cds0);
						}
						catch (Throwable ex) {
							workerFailure.compareAndSet(null, ex);
						}
					}
				});
				workers[t].start();
			}
			barrier.await(10, TimeUnit.SECONDS);
			colDfa.buildAndPublishFlatLexer(cds0);
			for (Thread w : workers) {
				w.join(10_000L);
				assertFalse("CAS worker thread must terminate promptly", w.isAlive());
			}
		}
		assertNull("CAS contention workers must not throw", workerFailure.get());
		FlatLexerTable published = (FlatLexerTable) flatLexerField.get(colDfa);
		assertNotNull(published);
		assertSame("Published flat table must point to cds0 (no leaked building marker)", cds0, published.startState);
	}
}
