/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Chunk 5 ({@code S1}, {@code L1a}, {@code S2/L2}) changes in
 * {@link DFAState}, {@link DFAStateEdgeSupport}, and {@link DFA}.
 */
public class TestChunk5DfaAndEdgeSupport {

	private static DFA newLexerDfa() {
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState start = new TokensStartState();
		start.stateNumber = 0;
		start.atn = atn;
		atn.addState(start);
		atn.modeToStartState.add(start);
		return new DFA(start, 0);
	}

	private static DFA newParserDfa(int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		BasicState start = new BasicState();
		start.stateNumber = 0;
		start.atn = atn;
		atn.addState(start);
		return new DFA(start, 0);
	}

	private static ATNConfigSet readonlyStopConfigs() {
		RuleStopState stop = new RuleStopState();
		stop.stateNumber = 1;
		stop.ruleIndex = 0;
		ATNConfigSet set = new ATNConfigSet();
		set.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL));
		return set.clone(true);
	}

	private static AbstractEdgeMap<?> getRawEdges(DFAState state) throws Exception {
		Field f = DFAState.class.getDeclaredField("edges");
		f.setAccessible(true);
		return (AbstractEdgeMap<?>) f.get(state);
	}

	@Test
	public void s1LexerAsciiEdgesStayOutOfBackingEdgeMapAndSupportFullLifecycle() throws Exception {
		DFA dfa = newLexerDfa();
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		DFAState tA = new DFAState(dfa, readonlyStopConfigs());
		DFAState tB = new DFAState(dfa, readonlyStopConfigs());
		DFAState tUni = new DFAState(dfa, readonlyStopConfigs());

		assertTrue(s.isEdgesEmpty());
		assertTrue(s.getEdgeMap().isEmpty());
		assertNull(s.getTarget('a'));
		assertNull(s.getLexerTarget('a'));

		// Add ASCII edges 0..127 — backing edges map MUST remain completely empty (S1!)
		s.setTarget('a', tA);
		s.setTarget('b', tB);
		s.setTarget('\n', s);
		assertTrue("ASCII edges must not duplicate into DFAState.edges", getRawEdges(s).isEmpty());
		assertFalse(s.isEdgesEmpty());
		assertSame(tA, s.getLexerTarget('a'));
		assertSame(tA, s.getTarget('a')); // exercises lookupEdge ASCII branch
		assertSame(tB, s.getTarget('b'));
		assertSame(s, s.getTarget('\n'));

		// Idempotent repeat hits pre-lock fast return
		s.setTarget('a', tA);
		s.setTarget('\n', s);
		assertSame(tA, s.getLexerTarget('a'));

		// Add non-ASCII edge -> goes into backing edges, merged sorted in getEdgeMap()
		s.setTarget(0x0100, tUni);
		assertFalse(getRawEdges(s).isEmpty());
		Map<Integer, DFAState> merged = s.getEdgeMap();
		assertTrue(merged instanceof TreeMap);
		assertEquals(4, merged.size());
		assertSame(s, merged.get((int) '\n'));
		assertSame(tA, merged.get((int) 'a'));
		assertSame(tB, merged.get((int) 'b'));
		assertSame(tUni, merged.get(0x0100));

		// Clear one ASCII edge -> others remain intact
		s.setTarget('b', null);
		assertNull(s.getLexerTarget('b'));
		assertSame(tA, s.getLexerTarget('a'));
		assertFalse(s.isEdgesEmpty());

		// Clear remaining ASCII edges -> asciiEdges resets to EMPTY_ASCII_EDGES sentinel
		s.setTarget('a', null);
		s.setTarget('\n', null);
		assertNull(s.getTarget('a'));
		assertFalse(s.isEdgesEmpty()); // non-ASCII edge 0x0100 still present
		assertEquals(1, s.getEdgeMap().size());
		assertSame(tUni, s.getEdgeMap().get(0x0100));

		// Clear non-ASCII edge -> completely empty again
		s.setTarget(0x0100, null);
		assertTrue(s.isEdgesEmpty());
		assertTrue(s.getEdgeMap().isEmpty());

		// Removing null on already-empty state is safe no-op
		s.setTarget('z', null);
		assertTrue(s.isEdgesEmpty());

		// Non-ASCII direct-indexed HashEdgeMap idempotent cache check (symbols 128..140)
		for (int cp = 128; cp < 140; cp++) {
			s.setTarget(cp, tUni);
		}
		s.setTarget(128, tUni);
		assertSame(tUni, s.getLexerTarget(128));
	}

	@Test
	public void s1ParserStateDualEmptySentinelsAndContextEdgeMapWorkWithoutAioobe() {
		DFA dfa = newParserDfa(10);
		DFAState parserState = new DFAState(dfa, readonlyStopConfigs());
		DFAState next = new DFAState(dfa, readonlyStopConfigs());

		// Parser state uses EMPTY_FAST_EDGES (length 0)
		assertTrue(parserState.isEdgesEmpty());
		assertTrue(parserState.getEdgeMap().isEmpty());
		assertNull(parserState.getTarget(1));

		parserState.setAcceptState(new AcceptStateInfo(1));
		assertEquals(DFAState.ACCEPT_CONTINUE, parserState.getAcceptKind());

		// Populate parser edges (Singleton -> Hash -> Array)
		for (int tok = 1; tok <= 5; tok++) {
			parserState.setTarget(tok, next);
		}
		// Idempotent repeat exercises isNonAsciiEdgeCacheConsistent
		parserState.setTarget(1, next);
		assertFalse(parserState.isEdgesEmpty());
		assertEquals(5, parserState.getEdgeMap().size());
		assertSame(next, parserState.getTarget(1));

		// Shifted minIndex==0 ArrayEdgeMap path
		EmptyEdgeMap<DFAState> shiftedEmpty = EmptyEdgeMap.forDfa(0, 8);
		EmptyEdgeMap<DFAState> ctxEmpty = EmptyEdgeMap.forDfa(-1, 8);
		DFAState shifted = new DFAState(shiftedEmpty, ctxEmpty, readonlyStopConfigs());
		for (int tok = 0; tok <= 5; tok++) {
			shifted.setTarget(tok, next);
		}
		shifted.setTarget(0, next);
		shifted.setTarget(0, parserState);
		assertSame(parserState, shifted.getTarget(0));

		// Context edge map: singleton EMPTY_FULL_STATE_KEY and multi-entry
		shifted.setContextSensitive(dfa.atnStartState.atn);
		shifted.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, next);
		Map<Integer, DFAState> singleCtx = shifted.getContextEdgeMap();
		assertEquals(1, singleCtx.size());
		assertSame(next, singleCtx.get(PredictionContext.EMPTY_FULL_STATE_KEY));
		shifted.setContextTarget(2, parserState);
		Map<Integer, DFAState> multiCtx = shifted.getContextEdgeMap();
		assertEquals(2, multiCtx.size());
		assertSame(next, multiCtx.get(PredictionContext.EMPTY_FULL_STATE_KEY));
		assertSame(parserState, multiCtx.get(2));
	}

	@Test
	public void l1aPrePubFlagsStaticAcyclicAndLfSelfLoopSnapshotPreservation() {
		DFA dfa = newLexerDfa();
		DFAState s = new DFAState(dfa, readonlyStopConfigs());
		LexerActionExecutor skipExec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });

		// prePubFlags preserves FLAG_STATIC_ACYCLIC across setAcceptState calls
		assertFalse(s.isStaticAcyclic());
		assertFalse(s.isSingleSkipAccept());
		s.setAcceptState(new AcceptStateInfo(1, skipExec));
		assertTrue(s.isSingleSkipAccept());
		assertEquals(DFAState.ACCEPT_TERMINAL, s.getAcceptKind());

		s.markStaticAcyclic();
		assertTrue(s.isStaticAcyclic());
		assertTrue(s.isSingleSkipAccept());
		s.setAcceptState(new AcceptStateInfo(1, null));
		assertFalse(s.isSingleSkipAccept());
		assertTrue(s.isStaticAcyclic());
		s.setAcceptState(null);
		assertFalse(s.isSingleSkipAccept());
		assertTrue(s.isStaticAcyclic());

		// Even if an edge is manually installed on an acyclic state, runner snapshot stays null
		s.setTarget('a', s);
		assertNotNull(s.getActiveAsciiSelfLoopSnapshot());
		assertNull(s.getRunnerAsciiSelfLoopSnapshot());

		// Non-acyclic state: lfSelfLoop lifecycle & preservation across all 3 rebuilders
		DFAState comment = new DFAState(dfa, readonlyStopConfigs());
		comment.setAcceptState(new AcceptStateInfo(2, null));
		comment.initStaticAsciiSelfLoop(1L << ' ', 1L << ('a' - 64), true);
		assertTrue(comment.isAsciiSelfComplete());
		assertFalse(comment.getAsciiSelfLoopSnapshot().lfSelfLoop);

		// Materialize 'a' self-loop
		comment.setTarget('a', comment);
		DFAState.AsciiSelfLoopSnapshot snap1 = comment.getRunnerAsciiSelfLoopSnapshot();
		assertNotNull(snap1);
		assertTrue(snap1.sealed);
		assertFalse(snap1.lfSelfLoop);

		// Materialize '\n' self-loop -> sets lfSelfLoop=true, demotes sealed (staticLo excludes '\n'),
		// and keeps getAsciiSelfLoopLo() bit '\n' == 0!
		comment.setTarget('\n', comment);
		DFAState.AsciiSelfLoopSnapshot snap2 = comment.getRunnerAsciiSelfLoopSnapshot();
		assertNotNull(snap2);
		assertTrue(snap2.lfSelfLoop);
		assertFalse(snap2.sealed);
		assertEquals(0L, (comment.getAsciiSelfLoopLo() >>> '\n') & 1L);
		// Idempotent repeat hits consistent check for '\n'
		comment.setTarget('\n', comment);
		assertTrue(comment.getRunnerAsciiSelfLoopSnapshot().lfSelfLoop);

		// Rebuilder #1: initStaticAsciiSelfLoop preserves lfSelfLoop (including when masks become 0)
		comment.setTarget('a', null); // clear 'a' so lo=0, hi=0, lfSelfLoop=true
		assertEquals(0L, comment.getAsciiSelfLoopHi());
		assertTrue(comment.getAsciiSelfLoopSnapshot().lfSelfLoop);
		comment.initStaticAsciiSelfLoop(0L, 0L, false);
		assertTrue(comment.getAsciiSelfLoopSnapshot().lfSelfLoop);

		// Rebuilder #2 (B1): initStaticAsciiSelfLoop(..., sealed=true) MUST NOT seal when lfSelfLoop==true
		// (since staticLo strips '\n', sealed && lfSelfLoop would falsely report isSealedExit('\n') == true!)
		comment.initStaticAsciiSelfLoop(1L << ' ', 0L, true);
		assertFalse(comment.getAsciiSelfLoopSnapshot().sealed);
		assertTrue(comment.getAsciiSelfLoopSnapshot().lfSelfLoop);
		assertFalse(comment.isSealedAsciiExit('\n'));

		// Separate sealed non-LF state: setAcceptState(null) clears sealed cleanly
		DFAState sealedOnly = new DFAState(dfa, readonlyStopConfigs());
		sealedOnly.setAcceptState(new AcceptStateInfo(3, null));
		sealedOnly.initStaticAsciiSelfLoop(1L << ' ', 0L, true);
		assertTrue(sealedOnly.getAsciiSelfLoopSnapshot().sealed);
		sealedOnly.setAcceptState(null);
		assertFalse(sealedOnly.getAsciiSelfLoopSnapshot().sealed);

		// Rebuilder #3: clearing '\n' restores EMPTY snapshot when all masks are 0
		comment.initStaticAsciiSelfLoop(0L, 0L, false);
		comment.setTarget('\n', ATNSimulator.ERROR);
		assertFalse(comment.getAsciiSelfLoopSnapshot().lfSelfLoop);
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY, comment.getAsciiSelfLoopSnapshot());

		// Also verify isAsciiSelfSnapshotConsistent false paths directly
		DFAState.AsciiSelfLoopSnapshot base = new DFAState.AsciiSelfLoopSnapshot(1L << '0', 0L, true, false, false, 1L << '0', 0L);
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '\n', comment));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '\r', comment));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '1', comment));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '0', s));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '0', comment));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(comment, base, '1', ATNSimulator.ERROR));
	}

	@Test
	public void s2l2DfaFastSkipAndHiddenFlagSyncClearAndBitPreservation() {
		DFA dfa = newLexerDfa();
		long spaceTab = (1L << ' ') | (1L << '\t');
		long wsWithLf = spaceTab | (1L << '\n');

		// Init before s0 exists
		dfa.initStaticFastSkipLo(wsWithLf | (1L << '\r'), true);
		assertEquals(spaceTab, dfa.getFastSkipLo());
		assertEquals(wsWithLf, dfa.getFastSkipLoWithLf());
		assertFalse(dfa.isFastSkipCrFree());
		assertTrue(dfa.hasFastSkipCrSelfLoops());

		dfa.initStaticFastHiddenLo(spaceTab, Lexer.HIDDEN, false);
		assertEquals(spaceTab, dfa.getFastHiddenLo());
		assertEquals(spaceTab, dfa.getFastHiddenLoWithLf());
		assertEquals(Lexer.HIDDEN, dfa.getFastHiddenChannel());
		assertTrue(dfa.isFastHiddenCrFree());
		assertFalse(dfa.hasFastHiddenCrSelfLoops());

		// Add static lexer start state -> receives BOTH skip and hidden bits while preserving STATIC_LEXER_START
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		s0.markStaticLexerStart();
		s0.markStaticLexerStart(); // idempotent check
		DFAState published = dfa.addState(s0);
		assertSame(s0, published);
		dfa.s0.set(published);
		assertTrue(published.isStaticLexerStart());
		assertTrue(published.hasFastSkipAny());
		assertFalse(published.hasFastSkipSpaceTabOnly());
		assertTrue(published.hasFastHiddenSpaceTabOnly());
		assertFalse(published.hasFastHiddenAny());

		// Updating skip flags preserves hidden flags and vice versa!
		dfa.initStaticFastSkipLo(spaceTab, false);
		assertTrue(published.isStaticLexerStart());
		assertTrue(published.hasFastSkipSpaceTabOnly());
		assertFalse(published.hasFastSkipAny());
		assertTrue(published.hasFastHiddenSpaceTabOnly());

		dfa.initStaticFastHiddenLo(wsWithLf | (1L << '\r'), 2, true);
		assertTrue(published.isStaticLexerStart());
		assertTrue(published.hasFastSkipSpaceTabOnly());
		assertFalse(published.hasFastHiddenSpaceTabOnly());
		assertTrue(published.hasFastHiddenAny());
		assertEquals(2, dfa.getFastHiddenChannel());
		assertFalse(dfa.isFastHiddenCrFree());
		assertTrue(dfa.hasFastHiddenCrSelfLoops());

		// Negative channel disables hidden fast-skip cleanly AND clears both CR flags (B2!)
		dfa.initStaticFastHiddenLo(wsWithLf, -1, true);
		assertEquals(0L, dfa.getFastHiddenLoWithLf());
		assertEquals(-1, dfa.getFastHiddenChannel());
		assertFalse(dfa.isFastHiddenCrFree());
		assertFalse(dfa.hasFastHiddenCrSelfLoops());
		assertFalse(published.hasFastHiddenAny());
		assertFalse(published.hasFastHiddenSpaceTabOnly());
		assertTrue(published.hasFastSkipSpaceTabOnly());

		// Zero skip mask clears both CR flags even if crSelfLoops=true; contradictory (spaceTab, crSelfLoops=true) sets crFree=false
		dfa.initStaticFastSkipLo(0L, true);
		assertEquals(0L, dfa.getFastSkipLoWithLf());
		assertFalse(dfa.isFastSkipCrFree());
		assertFalse(dfa.hasFastSkipCrSelfLoops());
		dfa.initStaticFastSkipLo(spaceTab, true);
		assertFalse(dfa.isFastSkipCrFree());
		assertTrue(dfa.hasFastSkipCrSelfLoops());
		assertFalse(published.hasFastSkipSpaceTabOnly());
		assertTrue(published.hasFastSkipAny());
		dfa.initStaticFastSkipLo(spaceTab, false);
		assertTrue(dfa.isFastSkipCrFree());
		assertFalse(dfa.hasFastSkipCrSelfLoops());
		assertTrue(published.hasFastSkipSpaceTabOnly());

		// Re-enable hidden and test addState putIfAbsent collision re-sync
		dfa.initStaticFastHiddenLo(spaceTab, Lexer.HIDDEN, false);
		DFAState duplicate = new DFAState(dfa, new ATNConfigSet());
		duplicate.markStaticLexerStart();
		assertSame(published, dfa.addState(duplicate));
		assertTrue(published.hasFastSkipSpaceTabOnly());
		assertTrue(published.hasFastHiddenSpaceTabOnly());

		// DFA.clear() resets both skip and hidden metadata cleanly
		dfa.clear();
		assertEquals(0L, dfa.getFastSkipLoWithLf());
		assertFalse(dfa.isFastSkipCrFree());
		assertFalse(dfa.hasFastSkipCrSelfLoops());
		assertEquals(0L, dfa.getFastHiddenLoWithLf());
		assertEquals(-1, dfa.getFastHiddenChannel());
		assertFalse(dfa.isFastHiddenCrFree());
		assertFalse(dfa.hasFastHiddenCrSelfLoops());
	}

	@Test
	public void testWideLexerSingleNonAsciiAvoidsSingletonAndPreservesAsciiGetTarget() throws Exception {
		DFA lexerDfa = newLexerDfa();
		DFAState state = new DFAState(lexerDfa, new ATNConfigSet());
		DFAState asciiTarget = new DFAState(lexerDfa, new ATNConfigSet());
		DFAState unicodeTarget = new DFAState(lexerDfa, new ATNConfigSet());

		state.setTarget('a', asciiTarget);
		state.setTarget(0x00E9, unicodeTarget);
		assertTrue(getRawEdges(state) instanceof HashEdgeMap);
		assertSame(asciiTarget, state.getTarget('a'));
		assertSame(unicodeTarget, state.getTarget(0x00E9));
		assertNull(state.getTarget('b'));
		assertNull(state.getTarget(0x00EA));
		assertSame(asciiTarget, state.getLexerTarget('a'));
		assertSame(unicodeTarget, state.getLexerTarget(0x00E9));
		assertEquals(2, state.getEdgeMap().size());

		// Removing the single non-ASCII edge leaves ASCII intact and returns to EmptyEdgeMap
		state.setTarget(0x00E9, null);
		assertNull(state.getTarget(0x00E9));
		assertSame(asciiTarget, state.getTarget('a'));
		assertEquals(1, state.getEdgeMap().size());

		// Also verify parser SingletonEdgeMap fast path still hits and misses cleanly
		DFA parserDfa = newParserDfa(20);
		DFAState pState = new DFAState(parserDfa, new ATNConfigSet());
		DFAState pTarget = new DFAState(parserDfa, new ATNConfigSet());
		pState.setTarget(5, pTarget);
		assertTrue(getRawEdges(pState) instanceof SingletonEdgeMap);
		assertSame(pTarget, pState.getTarget(5));
		assertNull(pState.getTarget(6));
		assertNull(pState.getTarget(-1));
	}
}
