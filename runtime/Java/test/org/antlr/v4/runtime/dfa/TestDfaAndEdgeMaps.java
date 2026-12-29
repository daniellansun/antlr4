/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.dfa.DFAState.AsciiSelfLoopSnapshot;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildLexerMatchA;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildParserAorB;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.setField;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.assertThrows;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createLexerDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createParserDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createPrecedenceDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newLexerState;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newParserState;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.readonlyStopConfigs;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.setEdges;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Cohesive unit and concurrency tests for {@link DFA}, {@link DFAState},
 * {@link DFAStateEdgeSupport}, and {@link AcceptStateInfo}.
 */
public class TestDfaAndEdgeMaps {

	@Test
	@SuppressWarnings("deprecation")
	public void testDfaBasicsClearPrecedenceAndModeFlatState() {
		AcceptStateInfo info = new AcceptStateInfo(2);
		assertEquals(2, info.getPrediction());
		assertNull(info.getLexerActionExecutor());
		AcceptStateInfo withExec = new AcceptStateInfo(3, null);
		assertEquals(3, withExec.getPrediction());
		assertNull(withExec.getLexerActionExecutor());

		DFA parserDfa = createParserDfa(10);
		assertEquals(0, parserDfa.decision);
		assertEquals(Token.EOF, parserDfa.getMinDfaEdge());
		assertEquals(10, parserDfa.getMaxDfaEdge());
		assertFalse(parserDfa.isPrecedenceDfa());
		assertTrue(parserDfa.isEmpty());
		assertFalse(parserDfa.isContextSensitive());
		assertNotNull(parserDfa.getEmptyEdgeMap());
		assertNotNull(parserDfa.getEmptyContextEdgeMap());
		assertEquals("", parserDfa.toString());
		assertEquals("", parserDfa.toLexerString());

		assertThrows(IllegalStateException.class, () -> parserDfa.getPrecedenceStartState(0, false));
		assertThrows(IllegalStateException.class,
			() -> parserDfa.setPrecedenceStartState(0, false, new DFAState(parserDfa, new ATNConfigSet())));

		// Non-precedence s0 / s0full isEmpty and isContextSensitive
		DFAState pState = parserDfa.addState(new DFAState(parserDfa, new ATNConfigSet()));
		parserDfa.s0.set(pState);
		assertFalse(parserDfa.isEmpty());
		assertFalse(parserDfa.isContextSensitive());
		parserDfa.s0.set(null);
		parserDfa.s0full.set(pState);
		assertFalse(parserDfa.isEmpty());
		assertTrue(parserDfa.isContextSensitive());

		// Lexer DFA edge range and in-place DFA.clear() / ATN.clearDFA() slot reuse
		DFA lexDfa = createLexerDfa(127);
		assertEquals(LexerATNSimulator.MIN_DFA_EDGE, lexDfa.getMinDfaEdge());
		assertEquals(LexerATNSimulator.MAX_DFA_EDGE, lexDfa.getMaxDfaEdge());
		assertFalse(lexDfa.isPrecedenceDfa());
		assertTrue(lexDfa.isEmpty());
		lexDfa.s0.set(lexDfa.addState(new DFAState(lexDfa, new ATNConfigSet())));
		assertTrue(lexDfa.states.size() >= 1);
		lexDfa.clear();
		assertNull(lexDfa.s0.get());
		assertTrue(lexDfa.states.isEmpty());
		ATN lexAtn = lexDfa.atnStartState.atn;
		lexAtn.clearDFA();
		assertSame(lexDfa, lexAtn.modeToDFA[0]);
		assertNull(lexAtn.modeToDFA[0].s0.get());

		// Non-mode lexer decision DFA must NOT allocate padded FlatLexerState
		BasicBlockStartState decisionStart = new BasicBlockStartState();
		lexAtn.addState(decisionStart);
		DFA decisionDfa = new DFA(decisionStart, 1);
		assertNotNull(getField(lexDfa, "flatState"));
		assertNull(getField(decisionDfa, "flatState"));
		assertFalse(decisionDfa.ensureFlatLexerReady(100));
		decisionDfa.onLexerAsciiEdgeAdded();
		decisionDfa.clear();
		assertNull(decisionDfa.rawFlatLexer());

		// StarLoopEntryState without precedenceRuleDecision is not a precedence DFA
		ATN nonPrecAtn = new ATN(ATNType.PARSER, 5);
		StarLoopEntryState nonPrecStart = new StarLoopEntryState();
		nonPrecStart.precedenceRuleDecision = false;
		nonPrecAtn.addState(nonPrecStart);
		assertFalse(new DFA(nonPrecStart, 0).isPrecedenceDfa());

		// Precedence DFA lifecycle, zero-allocation isEmpty/isContextSensitive, idempotency, null s0/s0full
		DFA prec = createPrecedenceDfa(8);
		assertTrue(prec.isPrecedenceDfa());
		assertTrue(prec.isEmpty());
		assertFalse(prec.isContextSensitive());
		assertTrue(prec.s0.get().isEdgesEmpty());
		assertTrue(prec.s0.get().isContextEdgesEmpty());
		prec.setPrecedenceDfa(true);
		assertThrows(UnsupportedOperationException.class, () -> prec.setPrecedenceDfa(false));
		DFAState start1 = prec.addState(new DFAState(prec, new ATNConfigSet()));
		ATNConfigSet fullCfgs = new ATNConfigSet();
		fullCfgs.setOutermostConfigSet(true);
		DFAState full1 = prec.addState(new DFAState(prec, fullCfgs));

		prec.setPrecedenceStartState(-1, false, start1);
		prec.setPrecedenceStartState(1, false, start1);
		prec.setPrecedenceStartState(1, false, start1);
		assertSame(start1, prec.getPrecedenceStartState(1, false));
		assertNull(prec.getPrecedenceStartState(2, false));
		assertFalse(prec.s0.get().isEdgesEmpty());
		assertFalse(prec.isEmpty());
		assertTrue(prec.s0full.get().isEdgesEmpty());
		assertFalse(prec.isContextSensitive());
		assertEquals(1, prec.s0.get().getEdgeMap().size());

		prec.setPrecedenceStartState(1, true, full1);
		prec.setPrecedenceStartState(1, true, full1);
		assertSame(full1, prec.getPrecedenceStartState(1, true));
		assertTrue(prec.isContextSensitive());
		prec.setPrecedenceStartState(1, false, null);
		assertFalse(prec.isEmpty());
		assertTrue(prec.isContextSensitive());
		prec.setPrecedenceStartState(1, true, null);
		assertTrue(prec.isEmpty());
		assertFalse(prec.isContextSensitive());

		prec.s0.set(null);
		prec.s0full.set(null);
		assertTrue(prec.isEmpty());
		assertFalse(prec.isContextSensitive());
	}

	@Test
	public void testDfaStateLifecycleContextReadOnlyAndParserFastEdges() {
		DFA dfa = createParserDfa(10);
		dfa.atnStartState.atn.addState(new BasicState());

		// addState deduplication, equals/hashCode, accept state, toString, explicit ctor
		DFAState s0 = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		assertEquals(0, s0.stateNumber);
		assertSame(s0, dfa.addState(new DFAState(dfa, new ATNConfigSet())));
		ATNConfigSet outer = new ATNConfigSet();
		outer.setOutermostConfigSet(true);
		DFAState s1 = dfa.addState(new DFAState(dfa, outer));
		assertTrue(s0.equals(s0));
		assertTrue(s0.equals(new DFAState(dfa, new ATNConfigSet())));
		assertEquals(s0.hashCode(), new DFAState(dfa, new ATNConfigSet()).hashCode());
		assertFalse(s0.equals(null));
		assertFalse(s0.equals("not-a-state"));
		assertFalse(s0.equals(s1));
		assertTrue(dfa.states.containsKey(s1));

		assertFalse(s1.isAcceptState());
		assertNull(s1.getAcceptStateInfo());
		assertEquals(ATN.INVALID_ALT_NUMBER, s1.getPrediction());
		assertNull(s1.getLexerActionExecutor());
		s1.setAcceptState(new AcceptStateInfo(2));
		assertTrue(s1.isAcceptState());
		assertEquals(2, s1.getPrediction());
		assertEquals(2, s1.getAcceptStateInfo().getPrediction());
		s1.stateNumber = 7;
		assertTrue(s1.toString().contains("7:"));
		assertTrue(s1.toString().contains("=>2"));
		s1.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.NONE, 1) };
		assertEquals("(" + SemanticContext.NONE + ", 1)", s1.predicates[0].toString());
		assertTrue(s1.toString().contains("=>"));

		DFAState explicit = new DFAState(new EmptyEdgeMap<DFAState>(0, 10), new EmptyEdgeMap<DFAState>(-1, 5), new ATNConfigSet());
		explicit.setTarget(1, explicit);
		assertSame(explicit, explicit.getTarget(1));

		// Context sensitivity, context symbols (negative, idempotent, >64 growth, OOB), context targets & ReadOnlyContextMap
		DFAState ctx = newParserState(200);
		assertFalse(ctx.isContextSensitive());
		assertFalse(ctx.isContextSymbol(1));
		IllegalStateException ctxErr = assertThrows(IllegalStateException.class, () -> ctx.setContextTarget(0, s1));
		assertTrue(ctxErr.getMessage().contains("context sensitive"));
		ctx.setContextSensitive(new ATN(ATNType.PARSER, 200));
		ctx.setContextSensitive(new ATN(ATNType.PARSER, 200));
		assertTrue(ctx.isContextSensitive());
		assertFalse(ctx.isContextSymbol(Token.EOF - 1));
		ctx.setContextSymbol(Token.EOF - 1);
		ctx.setContextSymbol(5);
		ctx.setContextSymbol(5);
		ctx.setContextSymbol(150);
		assertTrue(ctx.isContextSymbol(5));
		assertTrue(ctx.contextSymbolAfterEdge(150));
		assertFalse(ctx.isContextSymbol(149));
		assertFalse(ctx.isContextSymbol(1000));

		ctx.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, s1);
		ctx.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, s1);
		Map<Integer, DFAState> singleCtx = ctx.getContextEdgeMap();
		assertEquals(1, singleCtx.size());
		assertSame(s1, singleCtx.get(PredictionContext.EMPTY_FULL_STATE_KEY));
		ctx.setContextTarget(7, s0);
		ctx.setContextTarget(7, s0);
		assertSame(s0, ctx.getContextTarget(7));
		Map<Integer, DFAState> multiCtx = ctx.getContextEdgeMap();
		assertEquals(2, multiCtx.size());
		assertSame(s1, multiCtx.get(PredictionContext.EMPTY_FULL_STATE_KEY));
		assertSame(s0, multiCtx.get(7));
		ctx.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, null);
		assertNull(ctx.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY));

		Map<Integer, DFAState> roBacking = new LinkedHashMap<Integer, DFAState>();
		roBacking.put(-1, s0);
		roBacking.put(2, s1);
		DFAState roHolder = new DFAState(dfa, new ATNConfigSet());
		setField(roHolder, "contextEdges", new ReadOnlyContextMap(roBacking));
		Map<Integer, DFAState> roCopied = roHolder.getContextEdgeMap();
		assertSame(s0, roCopied.get(PredictionContext.EMPTY_FULL_STATE_KEY));
		assertSame(s1, roCopied.get(2));
		assertFalse(roCopied.containsKey(-1));

		// Parser fastEdges promotion, nullable wraparound, bounds, shifted/negative minIndex, demotion
		DFAState root = newParserState(200);
		DFAState tA = newParserState(200);
		DFAState tB = newParserState(200);
		assertNull(root.fastEdges);
		for (int sym : new int[] { 0, Integer.MAX_VALUE, Integer.MIN_VALUE }) {
			assertNull(root.getTarget(sym));
		}
		root.setTarget(10, tA);
		assertNull(root.fastEdges);
		assertTrue(getField(root, "edges") instanceof SingletonEdgeMap);
		assertSame(tA, root.getTarget(10));
		assertNull(root.getTarget(6));
		assertNull(root.getTarget(-1));
		root.setTarget(10, tA);
		root.setTarget(21, tB);
		root.setTarget(49, tA);
		assertTrue(root.edges instanceof HashEdgeMap);
		root.setTarget(10, tA);
		assertSame(tA, root.getTarget(10));
		assertSame(tB, root.getTarget(21));
		assertNull(root.getTarget(100));
		assertNull(root.getTarget(Token.EOF));

		for (int sym = -1; sym <= 40; sym++) {
			root.setTarget(sym, (sym & 1) == 0 ? tA : tB);
		}
		assertNotNull(root.fastEdges);
		assertSame(tB, root.getTarget(-1));
		assertSame(tA, root.getTarget(0));
		assertSame(tA, root.getTarget(40));
		root.setTarget(40, tA);
		root.setTarget(40, tB);
		assertSame(tB, root.getTarget(40));
		for (int sym : new int[] { -2, 250, Integer.MIN_VALUE, Integer.MAX_VALUE }) {
			assertNull(root.getTarget(sym));
		}
		setEdges(root, null, 40, 190);
		assertNull(root.getTarget(40));
		root.setTarget(999, tA);

		// Shifted minIndex > 0, shifted wide (5..70000), and negative minIndex < -1
		DFAState shifted = filledRangeState(5, 20, -2, 5, 18, tA);
		shifted.setTarget(10, tA);
		assertSame(tA, shifted.getTarget(10));

		DFAState shiftedWide = new DFAState(new EmptyEdgeMap<DFAState>(5, 70000), new EmptyEdgeMap<DFAState>(-1, -2), new ATNConfigSet());
		shiftedWide.setTarget(65, tA);
		shiftedWide.setTarget(66, tB);
		assertSame(tA, shiftedWide.getTarget(65));
		assertSame(tA, shiftedWide.getLexerTarget(65));
		assertNull(shiftedWide.getTarget(4));
		assertNull(shiftedWide.getLexerTarget(64));

		DFAState negMin = filledRangeState(-5, 10, 8, -5, 8, tA);
		negMin.setTarget(0, tA);
		assertSame(tA, negMin.getTarget(0));

		// minIndex == 0 direct Hash -> 1-shifted Array -> demotion back to hashed HashEdgeMap (fastEdges == null)
		DFAState zeroMin = new DFAState(EmptyEdgeMap.forDfa(0, 64), EmptyEdgeMap.forDfa(-1, 8), new ATNConfigSet());
		setEdges(zeroMin, tA, 0, 1, 0, 8);
		assertNotNull(zeroMin.fastEdges);
		zeroMin.setTarget(8, tA);
		for (int k = 2; k <= 20; k++) {
			zeroMin.setTarget(k, tA);
		}
		zeroMin.setTarget(10, tB);
		assertSame(tB, zeroMin.getTarget(10));
		zeroMin.setTarget(50, null);
		setEdges(zeroMin, tA, -1, 100);

		DFAState demoteZero = new DFAState(new EmptyEdgeMap<DFAState>(0, 64), new EmptyEdgeMap<DFAState>(-1, 8), new ATNConfigSet());
		setEdges(demoteZero, tA, 0, 1, 0, 8);
		demoteZero.setTarget(50, tB);
		assertSame(tB, demoteZero.getTarget(50));
		assertSame(tA, demoteZero.getTarget(0));

		DFAState demotedLarge = new DFAState(EmptyEdgeMap.forDfa(0, 500), EmptyEdgeMap.forDfa(0, 200), new ATNConfigSet());
		demotedLarge.edges = HashEdgeMap.ofDirectSingle(0, 500, 3, tA, 16);
		demotedLarge.setTarget(400, tB);
		demotedLarge.setTarget(400, tB);
		assertNull(demotedLarge.fastEdges);
		assertSame(tA, demotedLarge.getTarget(3));
		assertSame(tB, demotedLarge.getTarget(400));

		// Precedence s0 direct-32 growth in putNonAsciiEdge
		DFAState precS0 = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 128), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		setEdges(precS0, tA, 0, 2);
		setEdges(precS0, tB, 1, 20);
		assertSame(tB, precS0.getTarget(20));
		DFAState precHigh = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 128), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		precHigh.setTarget(20, tB);
		assertSame(tB, precHigh.getTarget(20));
		assertTrue(precHigh.edges instanceof HashEdgeMap);
	}

	@Test
	public void testLexerAsciiEdgesSelfLoopSnapshotsAndFastSkipHiddenFlags() {
		DFA dfa = createLexerDfa(128);
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		DFAState tA = new DFAState(dfa, readonlyStopConfigs());
		DFAState tB = new DFAState(dfa, readonlyStopConfigs());
		DFAState tUni = new DFAState(dfa, readonlyStopConfigs());

		// S1: ASCII edges stay out of DFAState.edges, sorted merge, clear lifecycle
		assertTrue(s.isEdgesEmpty());
		assertNull(s.getTarget('a'));
		assertNull(s.getLexerTarget('a'));
		s.setTarget('a', tA);
		assertFalse(s.isEdgesEmpty());
		s.setTarget('b', tB);
		s.setTarget('\n', s);
		assertTrue(((AbstractEdgeMap<?>) getField(s, "edges")).isEmpty());
		assertSame(tA, s.getLexerTarget('a'));
		assertSame(tA, s.getTarget('a'));
		s.setTarget('a', tA);
		s.setTarget('\n', s);

		s.setTarget(0x0100, tUni);
		assertTrue(getField(s, "edges") instanceof HashEdgeMap);
		Map<Integer, DFAState> merged = s.getEdgeMap();
		assertTrue(merged instanceof TreeMap);
		assertEquals(4, merged.size());
		assertSame(tUni, merged.get(0x0100));
		assertSame(tA, s.getTarget('a'));
		assertNull(s.getTarget('z'));
		assertNull(s.getTarget(-1));

		setEdges(s, null, 'b', 'a', '\n');
		assertFalse(s.isEdgesEmpty());
		assertEquals(1, s.getEdgeMap().size());
		setEdges(s, null, 0x0100, 'z');
		assertTrue(s.isEdgesEmpty());

		// In-place ERROR and self-loop writes vs CoW cross-state and null removal
		DFAState cow = new DFAState(dfa, new ATNConfigSet());
		cow.setTarget('a', ATNSimulator.ERROR);
		DFAState[] arr1 = cow.asciiEdges;
		cow.setTarget('b', ATNSimulator.ERROR);
		assertSame(arr1, cow.asciiEdges);
		cow.setTarget('c', cow);
		assertSame(arr1, cow.asciiEdges);
		cow.setTarget('d', tA);
		DFAState[] arr2 = cow.asciiEdges;
		assertNotSame(arr1, arr2);
		cow.setTarget('d', null);
		assertNotSame(arr2, cow.asciiEdges);

		// Wide lexer keys 0..140, 128..385 directValues, parser getLexerTarget
		DFAState wide = new DFAState(dfa, new ATNConfigSet());
		for (int c = 0; c <= 40; c++) {
			wide.setTarget(c, tA);
		}
		wide.setTarget(3, tB);
		setEdges(wide, tA, 127, 10_000);
		wide.setTarget(128, tUni);
		assertSame(tA, wide.getLexerTarget(0));
		assertSame(tB, wide.getLexerTarget(3));
		assertSame(tUni, wide.getLexerTarget(128));
		assertSame(tA, wide.getLexerTarget(10_000));
		assertNull(wide.getLexerTarget(-1));

		DFAState dirNonAscii = new DFAState(dfa, new ATNConfigSet());
		dirNonAscii.setTarget(128, tA);
		dirNonAscii.setTarget(384, tB);
		for (int c = 129; c <= 385; c++) {
			if (c != 200 && c != 384) {
				dirNonAscii.setTarget(c, tUni);
			}
		}
		DFAState[] directTable = (DFAState[]) getField(dirNonAscii, "directValues");
		assertNotNull(directTable);
		assertTrue(directTable.length > 200);
		assertSame(tA, dirNonAscii.getLexerTarget(128));
		assertSame(tB, dirNonAscii.getLexerTarget(384));
		assertNull(dirNonAscii.getLexerTarget(200));
		assertNull(dirNonAscii.getLexerTarget(-1));
		assertNull(dirNonAscii.getLexerTarget(directTable.length));
		dirNonAscii.setTarget(128, tA);

		DFAState pState = newParserState(20);
		pState.setTarget(Token.EOF, tA);
		pState.setTarget(4, tB);
		assertSame(tA, pState.getLexerTarget(Token.EOF));
		assertSame(tB, pState.getLexerTarget(4));

		// L1a: prePubFlags, staticAcyclic, singleSkipAccept, terminal demotion, self-loop snapshots & sealing
		LexerActionExecutor skipExec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		DFAState acyc = new DFAState(dfa, readonlyStopConfigs());
		assertFalse(acyc.isStaticAcyclic());
		acyc.setAcceptState(new AcceptStateInfo(1, skipExec));
		assertTrue(acyc.isSingleSkipAccept());
		assertEquals(DFAState.ACCEPT_TERMINAL, acyc.getAcceptKind());
		assertEquals(1, acyc.getUnconflictedPrediction());
		acyc.markStaticAcyclic();
		assertTrue(acyc.isStaticAcyclic());
		acyc.setAcceptState(new AcceptStateInfo(1, null));
		assertFalse(acyc.isSingleSkipAccept());
		assertTrue(acyc.isStaticAcyclic());
		acyc.setAcceptState(null);
		assertEquals(DFAState.ACCEPT_NONE, acyc.getAcceptKind());
		assertTrue(acyc.isStaticAcyclic());
		acyc.setTarget('a', acyc);
		assertNotNull(acyc.getActiveAsciiSelfLoopSnapshot());
		assertNull(acyc.getRunnerAsciiSelfLoopSnapshot());

		long zeroBit = 1L << '0';
		long aBit = 1L << ('a' - 64);
		long bBit = 1L << ('b' - 64);
		DFAState sl = newLexerState();
		sl.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertFalse(sl.isAsciiSelfComplete());
		sl.initStaticAsciiSelfLoop(0L, 0L, false);
		sl.setAcceptState(new AcceptStateInfo(2, null));
		sl.initStaticAsciiSelfLoop((1L << '\n') | (1L << '\r'), 0L, true);
		assertFalse(sl.isAsciiSelfComplete());
		sl.setTarget('a', sl);
		assertTrue(((sl.getAsciiSelfLoopHi() >>> 'a') & 1L) != 0L);
		sl.initStaticAsciiSelfLoop(0L, bBit, true);
		assertFalse(sl.isAsciiSelfComplete());
		sl.initStaticAsciiSelfLoop(0L, 0L, false);
		sl.setTarget('0', sl);
		sl.setTarget('a', tA);
		assertEquals(0L, (sl.getAsciiSelfLoopHi() >>> 'a') & 1L);
		sl.initStaticAsciiSelfLoop(zeroBit, 0L, false);
		sl.initStaticAsciiSelfLoop(0L, 0L, false);
		sl.setTarget('0', tA);
		sl.initStaticAsciiSelfLoop(0L, aBit, false);
		sl.initStaticAsciiSelfLoop(0L, 0L, false);

		// LF & CR self-loop preservation, unsealing, explicit sealed=false, sealed ERROR/self-loop consistency
		DFAState comment = new DFAState(dfa, readonlyStopConfigs());
		comment.setAcceptState(new AcceptStateInfo(2, null));
		comment.initStaticAsciiSelfLoop(1L << ' ', aBit, true);
		comment.initStaticAsciiSelfLoop(1L << ' ', aBit, true);
		assertTrue(comment.isAsciiSelfComplete());
		comment.setTarget('a', comment);
		assertTrue(comment.getRunnerAsciiSelfLoopSnapshot().sealed);
		setEdges(comment, comment, '\n', '\n');
		assertTrue(comment.getRunnerAsciiSelfLoopSnapshot().lfSelfLoop);
		assertFalse(comment.getRunnerAsciiSelfLoopSnapshot().sealed);
		assertEquals(0L, (comment.getAsciiSelfLoopLo() >>> '\n') & 1L);
		comment.setTarget('a', null);
		comment.initStaticAsciiSelfLoop(0L, 0L, false);
		comment.initStaticAsciiSelfLoop(1L << ' ', 0L, true);
		assertFalse(comment.getAsciiSelfLoopSnapshot().sealed);
		assertFalse(comment.isSealedAsciiExit('\n'));
		comment.initStaticAsciiSelfLoop(0L, 0L, false);
		comment.setTarget('\n', ATNSimulator.ERROR);
		assertSame(AsciiSelfLoopSnapshot.EMPTY, comment.getAsciiSelfLoopSnapshot());

		DFAState crTest = newLexerState();
		crTest.setAcceptState(new AcceptStateInfo(1, null));
		setEdges(crTest, crTest, '\r', '\r');
		assertTrue(crTest.getAsciiSelfLoopSnapshot().crSelfLoop);
		assertTrue(crTest.getAsciiSelfLoopSnapshot().hasLineSelfLoop());
		crTest.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertFalse(crTest.isAsciiSelfComplete());
		crTest.setTarget('\r', null);
		assertFalse(crTest.getAsciiSelfLoopSnapshot().crSelfLoop);

		crTest.setTarget('x', tA);
		crTest.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertTrue(crTest.isAsciiSelfComplete());
		crTest.setTarget('x', tA);
		assertFalse(crTest.isAsciiSelfComplete());
		crTest.initStaticAsciiSelfLoop(0L, aBit, true);
		crTest.setTarget('\r', crTest);
		assertTrue(crTest.getAsciiSelfLoopSnapshot().crSelfLoop);

		DFAState sealedErr = newLexerState();
		sealedErr.setAcceptState(new AcceptStateInfo(1, null));
		sealedErr.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		setEdges(sealedErr, ATNSimulator.ERROR, 'z', 'z');
		setEdges(sealedErr, sealedErr, '0', '0');
		sealedErr.setTarget('0', ATNSimulator.ERROR);
		assertTrue(sealedErr.isAsciiSelfComplete());
		sealedErr.initStaticAsciiSelfLoop(zeroBit, 0L, false);
		assertFalse(sealedErr.getAsciiSelfLoopSnapshot().sealed);
		sealedErr.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		sealedErr.setAcceptState(null);
		assertFalse(sealedErr.getAsciiSelfLoopSnapshot().sealed);

		// S2/L2: fast skip & hidden flags sync, B2 negative channel, maySkipExtended, clear
		long spaceTab = (1L << ' ') | (1L << '\t');
		long wsWithLf = spaceTab | (1L << '\n');
		dfa.initStaticFastSkipLo(wsWithLf | (1L << '\r'), true);
		assertEquals(spaceTab, dfa.getFastSkipLo());
		assertEquals(wsWithLf, dfa.getFastSkipLoWithLf());
		assertTrue(!dfa.isFastSkipCrFree() && dfa.hasFastSkipCrSelfLoops());
		dfa.initStaticFastHiddenLo(spaceTab, Lexer.HIDDEN, false);
		assertEquals(spaceTab, dfa.getFastHiddenLo());
		assertEquals(Lexer.HIDDEN, dfa.getFastHiddenChannel());
		assertTrue(dfa.isFastHiddenCrFree());

		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		s0.markStaticLexerStart();
		s0.markStaticLexerStart();
		DFAState pub = dfa.addState(s0);
		dfa.s0.set(pub);
		assertTrue(pub.hasFastSkipAny() && pub.hasFastHiddenSpaceTabOnly());

		dfa.initStaticFastSkipLo(spaceTab, false);
		assertTrue(pub.hasFastSkipSpaceTabOnly());
		dfa.initStaticFastHiddenLo(wsWithLf | (1L << '\r'), 2, true);
		assertTrue(pub.hasFastHiddenAny() && !pub.hasFastHiddenSpaceTabOnly());
		dfa.initStaticFastHiddenLo(wsWithLf, -1, true);
		assertFalse(dfa.isFastHiddenCrFree() || dfa.hasFastHiddenCrSelfLoops()
			|| pub.hasFastHiddenAny() || pub.hasFastHiddenSpaceTabOnly());

		dfa.initStaticFastSkipLo(0L, true);
		assertFalse(dfa.hasFastSkipCrSelfLoops() || pub.maySkipExtended(' ', -1) || pub.maySkipExtended('#', 0));
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), false);
		assertTrue(pub.maySkipExtended(' ', -1) && pub.maySkipExtended('\n', 0));
		assertFalse(pub.maySkipExtended('(', -1) || pub.maySkipExtended('0', 0));
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '#'), false);
		assertTrue(pub.maySkipExtended('#', -1));
		dfa.initStaticFastSkipLo(0L, false);
		dfa.initStaticFastHiddenLo(spaceTab, Lexer.HIDDEN, false);
		assertTrue(!pub.maySkipExtended(' ', -1) && pub.maySkipExtended(' ', 0) && !pub.maySkipExtended('(', 0));
		dfa.initStaticFastHiddenLo((1L << ' ') | (1L << '#'), Lexer.HIDDEN, false);
		assertTrue(!pub.maySkipExtended('#', -1) && pub.maySkipExtended('#', 0));

		dfa.initStaticFastSkipLo(spaceTab, true);
		assertTrue(dfa.hasFastSkipCrSelfLoops());
		dfa.initStaticFastSkipLo(spaceTab, false);
		DFAState dup = new DFAState(dfa, new ATNConfigSet());
		dup.markStaticLexerStart();
		assertSame(pub, dfa.addState(dup));
		dfa.clear();
		assertEquals(0L, dfa.getFastSkipLoWithLf());
		assertEquals(-1, dfa.getFastHiddenChannel());
	}

	@Test
	public void testDfaStateEdgeSupportInternalsAndConcurrency() throws Exception {
		ATN lexAtn = buildLexerMatchA();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATN parseAtn = buildParserAorB();
		DFA parseDfa = parseAtn.decisionToDFA[0];
		DFAState s1 = new DFAState(lexDfa, new ATNConfigSet());
		DFAState s2 = new DFAState(lexDfa, new ATNConfigSet());

		// 4-arg updateAsciiEdgesArray
		DFAState[] updated = DFAStateEdgeSupport.updateAsciiEdgesArray(
			DFAState.EMPTY_ASCII_EDGES, DFAState.EMPTY_ASCII_EDGES, 'a', s1);
		assertSame(s1, updated['a']);

		// isNonAsciiEdgeCacheConsistent & setNonAsciiTargetLocked
		HashEdgeMap<DFAState> directLarge = HashEdgeMap.ofDirectSingle(0, Character.MAX_CODE_POINT, 5, s1, 16);
		DFAState[] directVals = directLarge.directDfaTable();
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, null, null, 5, s1));
		for (int sym : new int[] { -1, 999, 4 }) {
			assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, sym, s1));
		}
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, 5, s1));
		HashEdgeMap<DFAState> nonDirectLarge = new HashEdgeMap<DFAState>(0, Character.MAX_CODE_POINT, 8, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(nonDirectLarge, null, null, 5, s1));

		ArrayEdgeMap<DFAState> compactArr = new ArrayEdgeMap<DFAState>(-1, 10, true);
		compactArr.put(3, s1);
		DFAState[] fast = new DFAState[12];
		fast[4] = s1;
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, null, 3, s1));
		for (int sym : new int[] { -2, 50, 2 }) {
			assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, sym, s1));
		}
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, 3, s1));

		DFAState ps = new DFAState(parseDfa, new ATNConfigSet());
		ps.edges = compactArr;
		ps.fastEdges = fast;
		DFAStateEdgeSupport.setNonAsciiTargetLocked(ps, ps.edges, 3, s1);
		ps.fastEdges = null;
		ps.setTarget(3, s1);
		assertNotNull(ps.fastEdges);

		// setContextBit, unsealSnapshot, isAsciiSelfSnapshotConsistent, computeUpdatedAsciiSelfSnapshot
		long[] bits0 = DFAStateEdgeSupport.setContextBit(null, 0, 1L << 3);
		assertNull(DFAStateEdgeSupport.setContextBit(bits0, 0, 1L << 3));
		assertEquals(3, DFAStateEdgeSupport.setContextBit(bits0, 2, 1L).length);

		AsciiSelfLoopSnapshot sealedEmpty = new AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 0L);
		assertSame(AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(sealedEmpty));
		assertSame(AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(AsciiSelfLoopSnapshot.EMPTY));
		AsciiSelfLoopSnapshot sealedCr = new AsciiSelfLoopSnapshot(0L, 0L, true, false, true, 0L, 0L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(sealedCr).sealed);
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedCr, '\r', ATNSimulator.ERROR));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedCr, '\r', s1));
		AsciiSelfLoopSnapshot sealedA = new AsciiSelfLoopSnapshot(0L, 1L << ('a' - 64), true, false, false, 0L, 1L << ('a' - 64));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedA, 'a', s1));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedA, 'b', s1));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(ps, ps.getAsciiSelfLoopSnapshot(), 1, ps));
		AsciiSelfLoopSnapshot base = new AsciiSelfLoopSnapshot(1L << '0', 0L, true, false, false, 1L << '0', 0L);
		for (int ch : new int[] { '\n', '\r', '1' }) {
			assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, base, ch, s1));
		}
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, base, '0', s2));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, base, '0', s1));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, base, '1', ATNSimulator.ERROR));
		assertSame(AsciiSelfLoopSnapshot.EMPTY,
			DFAStateEdgeSupport.initStaticAsciiSelfLoop(s1, AsciiSelfLoopSnapshot.EMPTY, 0L, 0L, false));
		AsciiSelfLoopSnapshot onlyCr = new AsciiSelfLoopSnapshot(0L, 0L, false, false, true, 0L, 0L);
		assertSame(AsciiSelfLoopSnapshot.EMPTY,
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(s1, onlyCr, '\r', ATNSimulator.ERROR));

		// isAllTerminalRuleStop, collectAltSet, formatState, null configs, setLexerAsciiTarget & stale snapshot
		for (ATNConfigSet cs : new ATNConfigSet[] { null, new ATNConfigSet(), new ATNConfigSet().clone(true) }) {
			assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(cs));
		}
		RuleStopState stopTrans = new RuleStopState();
		stopTrans.addTransition(new EpsilonTransition(lexAtn.states.get(1)));
		ATNConfigSet stopTransSet = new ATNConfigSet();
		stopTransSet.add(ATNConfig.create(stopTrans, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(stopTransSet.clone(true)));
		assertNull(DFAStateEdgeSupport.collectAltSet(null));
		assertNull(DFAStateEdgeSupport.collectAltSet(new ATNConfigSet()));
		assertFalse(DFAStateEdgeSupport.formatState(new DFAState(parseDfa, new ATNConfigSet())).contains("=>"));

		DFAState nullCfgAcc = new DFAState(lexDfa, (ATNConfigSet) null);
		nullCfgAcc.setAcceptState(new AcceptStateInfo(1));
		assertEquals(ATN.INVALID_ALT_NUMBER, nullCfgAcc.unconflictedPrediction);

		ATNConfigSet termCfg = new ATNConfigSet();
		termCfg.add(ATNConfig.create(lexAtn.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState nonEmptyAcc = new DFAState(lexDfa, termCfg.clone(true));
		nonEmptyAcc.edges = new SingletonEdgeMap<DFAState>(0, Character.MAX_CODE_POINT, 200, s1);
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(nonEmptyAcc));

		DFAState termState = new DFAState(lexDfa, termCfg.clone(true));
		termState.setAcceptState(new AcceptStateInfo(1));
		assertTrue(termState.setLexerAsciiTarget('z', ATNSimulator.ERROR));
		assertFalse(termState.setLexerAsciiTarget('y', null));
		assertTrue(termState.setLexerAsciiTarget('a', s1));
		assertFalse(termState.setLexerAsciiTarget('a', s1));
		assertTrue(termState.setLexerAsciiTarget('b', s1));
		assertTrue(termState.setLexerAsciiTarget(200, s1));
		assertTrue(termState.setLexerAsciiTarget(200, s1));
		assertTrue(ps.setLexerAsciiTarget(3, s1));

		// prev['a'] == st with consistent vs stale asciiSelfSnapshot & direct HashEdgeMap lookup
		DFAState snapSt = new DFAState(lexDfa, termCfg.clone(true));
		snapSt.setTarget('a', snapSt);
		assertFalse(DFAStateEdgeSupport.setAsciiTargetLocked(snapSt, 'a', snapSt, DFAState.EMPTY_ASCII_EDGES));
		setField(snapSt, "asciiSelfSnapshot", AsciiSelfLoopSnapshot.EMPTY);
		snapSt.setTarget('a', snapSt);
		assertNotNull(snapSt.getAsciiSelfLoopSnapshot());
		setField(snapSt, "asciiSelfSnapshot", AsciiSelfLoopSnapshot.EMPTY);
		assertFalse(snapSt.setLexerAsciiTarget('a', snapSt));
		snapSt.initStaticAsciiSelfLoop(0L, 1L << ('b' - 64), false);
		snapSt.setLexerAsciiTarget('b', s2);
		assertSame(s2, snapSt.getTarget('b'));

		HashEdgeMap<DFAState> dirMap = (HashEdgeMap<DFAState>) new HashEdgeMap<DFAState>(0, 60, 2, true)
			.put(0, s1).put(1, s1).put(2, s1);
		assertTrue(dirMap.isDirectIndex());
		DFAState dirHolder = new DFAState(lexDfa, termCfg.clone(true));
		setField(dirHolder, "edges", dirMap);
		assertSame(s1, dirHolder.getTarget(2));
		HashEdgeMap<DFAState> nonDirMap = (HashEdgeMap<DFAState>) new HashEdgeMap<DFAState>(0, 200000).put(100000, s1);
		setField(s2, "edges", nonDirMap);
		assertSame(s1, s2.getTarget(100000));

		// Concurrency 1 & 2: 4-thread parser set/get & lexer ASCII edge stress
		final DFAState concParser = newParserState(128);
		final DFAState[] pTargets = new DFAState[128];
		final DFAState concLex = new DFAState(lexDfa, new ATNConfigSet());
		final DFAState[] lTargets = new DFAState[32];
		for (int i = 0; i < pTargets.length; i++) {
			pTargets[i] = newParserState(128);
			pTargets[i].stateNumber = i;
			if (i < lTargets.length) {
				lTargets[i] = new DFAState(lexDfa, new ATNConfigSet());
			}
		}
		ExecutorService pool = Executors.newFixedThreadPool(4);
		boolean poolTerminated = false;
		try {
			List<Callable<Void>> tasks = new ArrayList<Callable<Void>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				tasks.add(() -> {
					for (int r = 0; r < 3; r++) {
						for (int i = 0; i < pTargets.length; i++) {
							int sym = (i + tid * 17) & 127;
							concParser.setTarget(sym, pTargets[sym]);
							assertSame(pTargets[sym], concParser.getTarget(sym));
						}
					}
					for (int r = 0; r < 200; r++) {
						for (int c = 0; c < 128; c++) {
							int mod = c & 3;
							DFAState exp = mod == 0 ? ATNSimulator.ERROR
								: (mod == 1 ? concLex : lTargets[(c >>> 2) & 31]);
							if (((c + tid) & 1) == 0) {
								concLex.setTarget(c, exp);
							}
							DFAState obs = concLex.getLexerTarget(c);
							if (obs != null) {
								assertSame(exp, obs);
							}
						}
					}
					return null;
				});
			}
			for (Future<Void> f : pool.invokeAll(tasks, 30, java.util.concurrent.TimeUnit.SECONDS)) {
				f.get(30, java.util.concurrent.TimeUnit.SECONDS);
			}
			for (int i = 0; i < pTargets.length; i++) {
				assertSame(pTargets[i], concParser.getTarget(i));
			}
		}
		finally {
			pool.shutdownNow();
			try {
				poolTerminated = pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", poolTerminated);

		// Concurrency 3: 4-thread CyclicBarrier setContextSensitive locked double-check race
		final DFAState raceCtx = new DFAState(parseDfa, new ATNConfigSet().clone(true));
		final CyclicBarrier barrier = new CyclicBarrier(4);
		final Throwable[] errs = new Throwable[4];
		Thread[] threads = new Thread[4];
		for (int ti = 0; ti < 4; ti++) {
			final int idx = ti;
			threads[ti] = new Thread(() -> {
				try {
					for (int r = 0; r < 50; r++) {
						if (idx == 0) {
							setField(raceCtx, "contextSymbolBits", null);
						}
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						raceCtx.setContextSensitive(parseAtn);
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) {
					errs[idx] = t;
				}
			});
			threads[ti].start();
		}
		try {
			for (int ti = 0; ti < 4; ti++) {
				threads[ti].join(15_000L);
				assertFalse("setContextSensitive race thread hung", threads[ti].isAlive());
				if (errs[ti] != null) {
					throw new AssertionError("setContextSensitive race failed", errs[ti]);
				}
			}
		}
		finally {
			boolean interrupted = false;
			for (Thread t : threads) {
				if (t != null && t.isAlive()) t.interrupt();
			}
			for (Thread t : threads) {
				if (t != null) {
					try {
						t.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private static DFAState filledRangeState(int min, int max, int ctxMax, int lo, int hi, DFAState tgt) {
		DFAState s = new DFAState(new EmptyEdgeMap<DFAState>(min, max), new EmptyEdgeMap<DFAState>(-1, ctxMax), new ATNConfigSet());
		for (int k = lo; k <= hi; k++) {
			s.setTarget(k, tgt);
		}
		return s;
	}

	private static final class ReadOnlyContextMap extends AbstractEdgeMap<DFAState> {
		private final Map<Integer, DFAState> backing;

		ReadOnlyContextMap(Map<Integer, DFAState> backing) {
			super(-1, 10);
			this.backing = backing;
		}

		@Override public AbstractEdgeMap<DFAState> put(int key, DFAState value) { return this; }
		@Override public AbstractEdgeMap<DFAState> clear() { return this; }
		@Override public AbstractEdgeMap<DFAState> remove(int key) { return this; }
		@Override public int size() { return backing.size(); }
		@Override public boolean isEmpty() { return backing.isEmpty(); }
		@Override public boolean containsKey(int key) { return backing.containsKey(key); }
		@Override public DFAState get(int key) { return backing.get(key); }
		@Override public Map<Integer, DFAState> toMap() { return Collections.unmodifiableMap(backing); }
		@Override public Set<Map.Entry<Integer, DFAState>> entrySet() { return toMap().entrySet(); }
	}
}
