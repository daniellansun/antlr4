/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.AbstractEdgeMap;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DfaEdgeConsumer;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive unit, soundness, quiescence, thrash-freedom, and concurrency tests
 * for Phase P2A {@code F20} ({@link FlatParserDfaTable} and
 * {@link FlatParserDfaBuilder}).
 */
public class TestF20FlatParserDfaTable {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;
	private static final int TOK_E = 5;
	private static final int TOK_F = 6;

	/**
	 * Builds a multi-token parser ATN with decision 0 containing at least
	 * {@link FlatParserDfaBuilder#MIN_FLAT_STATES} reachable non-terminal states
	 * (via shared prefixes {@code 10..25} plus {@code A B C | A B D | A E | A B F}).
	 */
	static ATN buildMultiTokenAtn() {
		ATN atn = new ATN(ATNType.PARSER, 28);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;

		BasicState a1_1 = new BasicState(); a1_1.ruleIndex = 0;
		BasicState a1_2 = new BasicState(); a1_2.ruleIndex = 0;
		BasicState a1_3 = new BasicState(); a1_3.ruleIndex = 0;
		BasicState a2_1 = new BasicState(); a2_1.ruleIndex = 0;
		BasicState a2_2 = new BasicState(); a2_2.ruleIndex = 0;
		BasicState a2_3 = new BasicState(); a2_3.ruleIndex = 0;
		BasicState a3_1 = new BasicState(); a3_1.ruleIndex = 0;
		BasicState a3_2 = new BasicState(); a3_2.ruleIndex = 0;
		BasicState a4_1 = new BasicState(); a4_1.ruleIndex = 0;
		BasicState a4_2 = new BasicState(); a4_2.ruleIndex = 0;
		BasicState a4_3 = new BasicState(); a4_3.ruleIndex = 0;

		for (ATNState st : new ATNState[] {
			r0Start, r0Stop, dec, end,
			a1_1, a1_2, a1_3, a2_1, a2_2, a2_3, a3_1, a3_2, a4_1, a4_2, a4_3
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop };
		atn.defineDecisionState(dec);

		r0Start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1_1));
		dec.addTransition(new EpsilonTransition(a2_1));
		dec.addTransition(new EpsilonTransition(a3_1));
		dec.addTransition(new EpsilonTransition(a4_1));

		a1_1.addTransition(new AtomTransition(a1_2, TOK_A));
		a1_2.addTransition(new AtomTransition(a1_3, TOK_B));
		a1_3.addTransition(new AtomTransition(end, TOK_C));

		a2_1.addTransition(new AtomTransition(a2_2, TOK_A));
		a2_2.addTransition(new AtomTransition(a2_3, TOK_B));
		a2_3.addTransition(new AtomTransition(end, TOK_D));

		a3_1.addTransition(new AtomTransition(a3_2, TOK_A));
		a3_2.addTransition(new AtomTransition(end, TOK_E));

		a4_1.addTransition(new AtomTransition(a4_2, TOK_A));
		a4_2.addTransition(new AtomTransition(a4_3, TOK_B));
		a4_3.addTransition(new AtomTransition(end, TOK_F));

		// 16 distinct 2-token shared prefix paths (10..25 followed by C or D) to cross MIN_FLAT_STATES = 16
		for (int t = 10; t <= 25; t++) {
			BasicState m1 = new BasicState(); m1.ruleIndex = 0;
			BasicState m2 = new BasicState(); m2.ruleIndex = 0;
			atn.addState(m1); atn.addState(m2);
			a1_1.addTransition(new AtomTransition(m1, t));
			a2_1.addTransition(new AtomTransition(m2, t));
			m1.addTransition(new AtomTransition(end, TOK_C));
			m2.addTransition(new AtomTransition(end, TOK_D));
		}

		end.addTransition(new EpsilonTransition(r0Stop));
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	private static void warmMultiStates(ParserATNSimulator sim) {
		for (int t = 10; t <= 25; t++) {
			assertEquals(1, sim.adaptivePredict(tokensOf(t, TOK_C), 0, ParserRuleContext.emptyContext()));
		}
	}

	/**
	 * Builds a cyclic multi-token parser ATN: {@code alt 1: (A B)* C | alt 2: (A B)* D}
	 * so deeper DFA states loop back to {@code s0} (flat state ID 1).
	 */
	private static ATN buildCyclicMultiTokenAtn() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState a1Loop = new BasicState(); a1Loop.ruleIndex = 0;
		BasicState a1Mid = new BasicState(); a1Mid.ruleIndex = 0;
		BasicState a2Loop = new BasicState(); a2Loop.ruleIndex = 0;
		BasicState a2Mid = new BasicState(); a2Mid.ruleIndex = 0;

		for (ATNState st : new ATNState[] { r0Start, r0Stop, dec, end, a1Loop, a1Mid, a2Loop, a2Mid }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop };
		atn.defineDecisionState(dec);

		r0Start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1Loop));
		dec.addTransition(new EpsilonTransition(a2Loop));

		a1Loop.addTransition(new AtomTransition(a1Mid, TOK_A));
		a1Loop.addTransition(new AtomTransition(end, TOK_C));
		a1Mid.addTransition(new AtomTransition(a1Loop, TOK_B));

		a2Loop.addTransition(new AtomTransition(a2Mid, TOK_A));
		a2Loop.addTransition(new AtomTransition(end, TOK_D));
		a2Mid.addTransition(new AtomTransition(a2Loop, TOK_B));

		end.addTransition(new EpsilonTransition(r0Stop));
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	static CommonTokenStream tokensOf(int... types) {
		List<Token> list = new ArrayList<Token>(types.length);
		for (int i = 0; i < types.length; i++) {
			list.add(new CommonToken(types[i], "t" + types[i]));
		}
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(list));
		cts.fill();
		return cts;
	}

	static Parser dummyParser(final ATN atn, TokenStream stream) {
		return new Parser(stream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "D", "E", "F" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "F20Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	@Test
	public void testQuiescenceGatingEdgeTickResetFlatWalkAndMissRebuildCap() {
		ATN atn = buildMultiTokenAtn();
		CommonTokenStream sABC = tokensOf(TOK_A, TOK_B, TOK_C);
		CommonTokenStream sABD = tokensOf(TOK_A, TOK_B, TOK_D);
		CommonTokenStream sAE = tokensOf(TOK_A, TOK_E);
		CommonTokenStream sABF = tokensOf(TOK_A, TOK_B, TOK_F);
		Parser parser = dummyParser(atn, sABC);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.LL);
		parser.setInterpreter(sim);

		// Warm up A B C, A B D, and >= MIN_FLAT_STATES non-terminal prefix states (A E and A B F still cold).
		warmMultiStates(sim);
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(sABD, 0, ParserRuleContext.emptyContext()));
		assertNull("FlatParserState must remain null during cold build (0 B allocated)",
			atn.optRegistry != null ? atn.optRegistry.flatParserState : null);

		// Simulate active cold build: interleaved cold edges reset flatGlobalWarmHits so FlatParserState stays null!
		for (int round = 0; round < 3; round++) {
			for (int i = 0; i < 100; i++) {
				assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
			}
			FlatParserDfaTable.onParserEdgeAdded(atn.optRegistry, atn.decisionToDFA[0]);
			assertEquals("Cold edge must reset global warm streak", 0, atn.optRegistry.flatGlobalWarmHits);
		}
		assertNull("Active cold build must never allocate FlatParserState", atn.optRegistry.flatParserState);

		// Pass global ATN quiescence (GLOBAL_QUIESCENCE_HITS) -> latches flatAtnQuiescent & lazily allocates FlatParserState!
		// Hit 1..GLOBAL_QUIESCENCE_HITS-1 stay unallocated; hit GLOBAL_QUIESCENCE_HITS latches quiescent + records per-decision hit 1.
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS - 1; i++) {
			assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("FlatParserState must stay null before GLOBAL_QUIESCENCE_HITS", atn.optRegistry.flatParserState);
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		assertTrue(atn.optRegistry.flatAtnQuiescent);
		assertNotNull(atn.optRegistry.flatParserState);

		// Now add cold edge A E to bump per-decision edgeTick and reset per-decision quiescence!
		assertEquals(3, sim.adaptivePredict(sAE, 0, ParserRuleContext.emptyContext()));
		// After edgeTick bump, QUIESCENCE_HITS - 1 more warm hits must still NOT publish yet (quiescence reset!).
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS - 1; i++) {
			assertEquals((i & 1) == 0 ? 1 : 2,
				sim.adaptivePredict((i & 1) == 0 ? sABC : sABD, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("Quiescence window must reset on edgeTick change",
			atn.optRegistry.getFlatParserDfa(0));

		// QUIESCENCE_HITS-th consecutive quiescent hit compiles and publishes FlatParserDfaTable!
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		FlatParserDfaTable flat1 = atn.optRegistry.getFlatParserDfa(0);
		assertNotNull("FlatParserDfaTable must publish at QUIESCENCE_HITS", flat1);
		assertTrue(flat1.numNonTerminal >= FlatParserDfaBuilder.MIN_FLAT_STATES);
		assertTrue(flat1.numClasses <= 24);
		assertEquals(false, flat1.hasSllConflicts);

		// Verify cursorless flat hits on BOTH adaptivePredict AND tryFastSll (walkFastSllMultiToken)!
		assertEquals(0, sABC.index());
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		assertEquals(0, sABC.index());
		assertEquals(2, sim.tryFastSll(sABD, 0));
		assertEquals(0, sABD.index());
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, sim.tryFastSll(sABD, 0));
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(3, sim.tryFastSll(sAE, 0));

		// Non-CommonTokenStream (BufferedTokenStream) bypasses flat walk cleanly
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(TOK_A, "a"), new CommonToken(TOK_B, "b"), new CommonToken(TOK_C, "c"))));
		assertEquals(1, sim.adaptivePredict(bts, 0, ParserRuleContext.emptyContext()));

		// Trigger EDGE_MISS (0) on unmaterialized A B F -> misses < 8 keep flat1 active; 8th miss invalidates!
		for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD - 1; m++) {
			assertEquals(4, sim.adaptivePredict(sABF, 0, ParserRuleContext.emptyContext()));
			assertSame(flat1, atn.optRegistry.getFlatParserDfa(0));
		}
		assertEquals(4, sim.adaptivePredict(sABF, 0, ParserRuleContext.emptyContext()));
		assertNull("8th EDGE_MISS must invalidate stale flat table for lazy rebuild",
			atn.optRegistry.getFlatParserDfa(0));

		// Re-pass exponential backoff quiescence (rebuildCount=1 -> 2 * QUIESCENCE_HITS) -> rebuilds flat2!
		assertEquals(FlatParserDfaBuilder.QUIESCENCE_HITS * 2, FlatParserDfaBuilder.quiescenceThreshold(1));
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS; i++) {
			assertEquals(4, sim.adaptivePredict(sABF, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("Exponential backoff must defer rebuild #1 past base QUIESCENCE_HITS",
			atn.optRegistry.getFlatParserDfa(0));
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS; i++) {
			assertEquals(4, sim.adaptivePredict(sABF, 0, ParserRuleContext.emptyContext()));
		}
		FlatParserDfaTable flat2 = atn.optRegistry.getFlatParserDfa(0);
		assertNotNull(flat2);
		assertNotSame(flat1, flat2);
		assertEquals(4, flat2.walkMulti(sABF, TOK_A, 0, false));

		// Exhaust MAX_REBUILDS cap -> STATE_DISABLED prevents endless thrashing until dfa.clear()!
		DFA dfa0 = atn.decisionToDFA[0];
		for (int r = 1; r < FlatParserDfaBuilder.MAX_REBUILDS; r++) {
			FlatParserDfaTable cur = atn.optRegistry.getFlatParserDfa(0);
			if (cur == null) {
				int need = FlatParserDfaBuilder.quiescenceThreshold(r);
				for (int i = 0; i < need; i++) {
					FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
				}
				cur = atn.optRegistry.getFlatParserDfa(0);
				assertNotNull(cur);
			}
			for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
				FlatParserDfaBuilder.onFlatMiss(atn, dfa0, cur);
			}
			assertNull(atn.optRegistry.getFlatParserDfa(0));
		}
		// Now at MAX_REBUILDS -> further hits stay disabled (no rebuild)
		for (int i = 0; i < FlatParserDfaBuilder.quiescenceThreshold(FlatParserDfaBuilder.MAX_REBUILDS) + 5; i++) {
			FlatParserDfaBuilder.onWarmMultiHit(atn, dfa0);
		}
		assertNull("Exceeding MAX_REBUILDS must disable flat rebuilds until DFA.clear()",
			atn.optRegistry.getFlatParserDfa(0));
		assertSame("STATE_DISABLED must publish SKIP sentinel in flatTables",
			FlatParserDfaTable.SKIP, atn.optRegistry.flatTables[0]);

		// DFA.clear() atomically clears table and resets rebuild cap!
		dfa0.clear();
		warmMultiStates(sim);
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS; i++) {
			assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		}
		assertNotNull("DFA.clear() must re-enable quiescence compilation", atn.optRegistry.getFlatParserDfa(0));

		// DFA.clear() clears flat slot directly!
		dfa0.clear();
		assertNull("DFA.clear() must atomically null flatParserDfa slot", atn.optRegistry.getFlatParserDfa(0));
		// Full ATN.clearDFA() resets flatAtnQuiescent & flatTables so next cold build incurs 0 F20 compilation!
		atn.clearDFA();
		assertEquals(false, atn.optRegistry.flatAtnQuiescent);
		assertEquals(0, atn.optRegistry.flatGlobalWarmHits);
		assertNull(atn.optRegistry.flatTables);

		// Tiny (< MIN_FLAT_STATES) decision publishes SKIP sentinel and wakes up cleanly when grown >= MIN_FLAT_STATES!
		assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(sABD, 0, ParserRuleContext.emptyContext()));
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 5; i++) {
			assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("Tiny < MIN_FLAT_STATES DFA must not publish active flat table", atn.optRegistry.getFlatParserDfa(0));
		assertSame("Tiny < MIN_FLAT_STATES DFA must publish SKIP sentinel so warm hits bypass onWarmMultiHit",
			FlatParserDfaTable.SKIP, atn.optRegistry.flatTables[0]);
		// Exercise lookup bounds (negative & >= length) and tryFastSll SKIP short-circuit
		assertNull(FlatParserDfaTable.lookup(atn, -1));
		assertNull(FlatParserDfaTable.lookup(atn, atn.optRegistry.flatTables.length + 5));
		assertEquals(1, sim.tryFastSll(sABC, 0));
		// Adding new edges wakes STATE_DEFERRED by clearing SKIP -> growing >= MIN_FLAT_STATES compiles cleanly!
		warmMultiStates(sim);
		assertNull("Cold edge on STATE_DEFERRED must clear SKIP sentinel", atn.optRegistry.flatTables[0]);
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS + 2; i++) {
			assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		}
		assertNotNull("Growing past MIN_FLAT_STATES after SKIP wake must compile FlatParserDfaTable",
			atn.optRegistry.getFlatParserDfa(0));
		// Regression test (#189): dropping optRegistry via invalidateClosureTables on an already-warm DFA
		// must still lazily re-initialize optRegistry via tryWalkMulti -> onMissingFlatTable and recompile F20!
		atn.invalidateClosureTables();
		assertNull(atn.optRegistry);
		assertNotNull("DFA s0 stays warm across invalidateClosureTables", atn.decisionToDFA[0].s0.get());
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 5; i++) {
			assertEquals(1, sim.adaptivePredict(sABC, 0, ParserRuleContext.emptyContext()));
		}
		assertNotNull("tryWalkMulti with optRegistry==null must re-initialize optRegistry", atn.optRegistry);
		assertNotNull("F20 must recompile cleanly after invalidateClosureTables on warm DFA",
			atn.optRegistry.getFlatParserDfa(0));
		// Enforce Cold Tool opt_classes = 0 invariant: AtnOptRegistry must not implement DfaEvictor.EvictionCallback
		assertEquals("AtnOptRegistry must implement 0 interfaces to avoid Cold Tool classload",
			0, AtnOptRegistry.class.getInterfaces().length);
	}

	@Test
	public void testDirectAcceptVariantsZeroThrashOnBailAndBypassGuards() {
		// Synthetic DFA covering:
		//   s0 -A-> s1 (non-terminal)
		//   s1 -B-> acceptUnconflicted (alt 1)
		//   s1 -C-> acceptLocalExactConflict (alt 2, FLAG_LOCAL_EXACT_CONFLICT)
		//   s1 -D-> acceptSllOnlyConflict (alt 3, dipsIntoOuterContext conflict)
		//   s1 -E-> acceptPredicated (predicates != null -> EDGE_BAIL)
		//   s1 -F-> ATNSimulator.ERROR (-> EDGE_BAIL)
		//   s1 -EOF-> acceptUnconflicted (alt 4)
		ATN atn = buildMultiTokenAtn();
		DFA dfa = atn.decisionToDFA[0];
		dfa.clear();

		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState s1 = new DFAState(dfa, new ATNConfigSet());

		ATNConfigSet roEmpty = new ATNConfigSet().clone(true);
		DFAState accUnconf = new DFAState(dfa, roEmpty);
		accUnconf.setAcceptState(new AcceptStateInfo(1));

		ATNConfigSet exactCfg = new ATNConfigSet();
		BitSet exactBits = new BitSet();
		exactBits.set(2);
		exactBits.set(3);
		exactCfg.setConflictInfo(new ConflictInfo(exactBits, true));
		DFAState accLocalExact = new DFAState(dfa, exactCfg.clone(true));
		accLocalExact.setAcceptState(new AcceptStateInfo(2));
		assertTrue(accLocalExact.isLocalExactConflict());

		ATNConfigSet outerCfg = new ATNConfigSet();
		BitSet outerBits = new BitSet();
		outerBits.set(3);
		outerBits.set(4);
		outerCfg.setConflictInfo(new ConflictInfo(outerBits, false));
		DFAState accOuterConflict = new DFAState(dfa, outerCfg.clone(true));
		accOuterConflict.setAcceptState(new AcceptStateInfo(3));

		DFAState accPred = new DFAState(dfa, roEmpty);
		accPred.setAcceptState(new AcceptStateInfo(1));
		accPred.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 1)
		};

		DFAState accEof = new DFAState(dfa, roEmpty);
		accEof.setAcceptState(new AcceptStateInfo(4));

		DFAState accHugeAlt = new DFAState(dfa, roEmpty);
		accHugeAlt.setAcceptState(new AcceptStateInfo(FlatParserDfaTable.MAX_DIRECT_ALT + 5));

		s0.setTarget(TOK_A, s1);
		s1.setTarget(TOK_B, accUnconf);
		s1.setTarget(TOK_C, accLocalExact);
		s1.setTarget(TOK_D, accOuterConflict);
		s1.setTarget(TOK_E, accPred);
		s1.setTarget(TOK_F, ATNSimulator.ERROR);
		s1.setTarget(Token.EOF, accEof);
		s1.setTarget(7, accHugeAlt);
		dfa.s0.set(s0);

		FlatParserDfaTable tbl = FlatParserDfaBuilder.build(atn, dfa, s0, 2);
		assertNotNull(tbl);
		assertTrue("Table with SLL-only conflict cell must set hasSllConflicts=true", tbl.hasSllConflicts);

		CommonTokenStream sAB = tokensOf(TOK_A, TOK_B);
		CommonTokenStream sAC = tokensOf(TOK_A, TOK_C);
		CommonTokenStream sAD = tokensOf(TOK_A, TOK_D);
		CommonTokenStream sAE = tokensOf(TOK_A, TOK_E);
		CommonTokenStream sAF = tokensOf(TOK_A, TOK_F);
		CommonTokenStream sAEof = tokensOf(TOK_A);
		CommonTokenStream sA7 = tokensOf(TOK_A, 7);
		CommonTokenStream sA8 = tokensOf(TOK_A, 8); // unmaterialized -> EDGE_MISS (0)

		// Unconflicted & localExactConflict accept in BOTH LL (false) and SLL (true)!
		assertEquals(1, tbl.walkMulti(sAB, TOK_A, 0, false));
		assertEquals(1, tbl.walkMulti(sAB, TOK_A, 0, true));
		assertEquals(2, tbl.walkMulti(sAC, TOK_A, 0, false));
		assertEquals(2, tbl.walkMulti(sAC, TOK_A, 0, true));
		// SLL-only conflict accepts in SLL (true) and returns WALK_SLL_CONFLICT (-2) in LL (false)!
		assertEquals(3, tbl.walkMulti(sAD, TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.WALK_SLL_CONFLICT, tbl.walkMulti(sAD, TOK_A, 0, false));
		// Predicates, ERROR, >MAX_DIRECT_ALT, out-of-range la/token -> EDGE_BAIL (-1)!
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sAE, TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sAF, TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sA7, TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sAB, -5, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sAB, 999, 0, true));
		// EOF transition accepts alt 4 directly!
		assertEquals(4, tbl.walkMulti(sAEof, TOK_A, 0, false));
		// Unmaterialized cold edge -> EDGE_MISS (0)!
		assertEquals(FlatParserDfaTable.EDGE_MISS, tbl.walkMulti(sA8, TOK_A, 0, false));
		// Non-base CommonTokenStream subclass returns packed < 0L -> EDGE_BAIL (-1)
		CommonTokenStream subStream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(TOK_A, "a"), new CommonToken(TOK_B, "b")))) { };
		subStream.fill();
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(subStream, TOK_A, 0, false));

		// Verify ZERO thrashing on repeated EDGE_BAIL and direct WALK_SLL_CONFLICT in LL when hasSllConflicts=true!
		AtnOptRegistry reg = atn.getOptRegistry();
		FlatParserDfaTable.FlatParserState fp = reg.getOrCreateFlatParserState();
		reg.publishFlatTable(0, tbl);
		for (int i = 0; i < 30; i++) {
			// LL mode (allowSllConflict=false) walks flat table directly and returns WALK_SLL_CONFLICT (-2)
			assertEquals(FlatParserDfaTable.WALK_SLL_CONFLICT, FlatParserDfaTable.tryWalkMulti(atn, dfa, sAD, TOK_A, 0, false));
			// SLL mode (allowSllConflict=true) accepts SLL conflict directly (3) and bails on pred without missCount
			assertEquals(3, FlatParserDfaTable.tryWalkMulti(atn, dfa, sAD, TOK_A, 0, true));
			assertEquals(FlatParserDfaTable.EDGE_BAIL, FlatParserDfaTable.tryWalkMulti(atn, dfa, sAE, TOK_A, 0, true));
		}
		assertSame("EDGE_BAIL and WALK_SLL_CONFLICT must NEVER invalidate flat table", tbl, reg.getFlatParserDfa(0));
		assertNull("EDGE_BAIL and WALK_SLL_CONFLICT must NEVER allocate DecisionSlot or increment missCount", fp.getSlot(0));
		// Exercise clearDecision/clearAll when flatTables[0] is non-null with null slot, and out-of-range guards
		assertNull(fp.getOrCreateSlot(-1));
		fp.clearDecision(reg, -1);
		fp.clearDecision(reg, 0);
		assertNull(reg.getFlatParserDfa(0));
		reg.publishFlatTable(0, tbl);
		reg.onClearDFA();
		assertNull(reg.getFlatParserDfa(0));

		// Verify reportAmbiguities / LL_EXACT_AMBIG_DETECTION / ProfilingATNSimulator bypass
		ATN liveAtn = buildMultiTokenAtn();
		CommonTokenStream liveStream = tokensOf(TOK_A, TOK_B, TOK_C);
		Parser liveParser = dummyParser(liveAtn, liveStream);
		liveParser.setInterpreter(new ParserATNSimulator(liveParser, liveAtn));
		ProfilingATNSimulator profSim = new ProfilingATNSimulator(liveParser);
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS + 5; i++) {
			assertEquals(1, profSim.adaptivePredict(liveStream, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("ProfilingATNSimulator must never build or use FlatParserDfaTable",
			liveAtn.optRegistry != null ? liveAtn.optRegistry.getFlatParserDfa(0) : null);

		ParserATNSimulator ambigSim = new ParserATNSimulator(liveParser, liveAtn);
		ambigSim.reportAmbiguities = true;
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS + 5; i++) {
			assertEquals(1, ambigSim.adaptivePredict(liveStream, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("reportAmbiguities=true must bypass FlatParserDfaTable",
			liveAtn.optRegistry != null ? liveAtn.optRegistry.getFlatParserDfa(0) : null);

		ambigSim.reportAmbiguities = false;
		ambigSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		for (int i = 0; i < FlatParserDfaBuilder.QUIESCENCE_HITS + 5; i++) {
			assertEquals(1, ambigSim.adaptivePredict(liveStream, 0, ParserRuleContext.emptyContext()));
		}
		assertNull("LL_EXACT_AMBIG_DETECTION must bypass FlatParserDfaTable",
			liveAtn.optRegistry != null ? liveAtn.optRegistry.getFlatParserDfa(0) : null);
	}

	@Test
	public void testBounded512BfsPrefixCyclicDfaClassOverflowAndConcurrentClearSafety() throws Exception {
		// 1. Bounded MAX_FLAT_STATES = 512 BFS prefix on a 520-state chain DFA
		ATN chainAtn = buildMultiTokenAtn();
		DFA chainDfa = chainAtn.decisionToDFA[0];
		chainDfa.clear();
		int chainLen = FlatParserDfaBuilder.MAX_FLAT_STATES + 8;
		DFAState[] chain = new DFAState[chainLen];
		for (int i = 0; i < chainLen; i++) {
			chain[i] = new DFAState(chainDfa, new ATNConfigSet());
		}
		ATNConfigSet roEmpty = new ATNConfigSet().clone(true);
		DFAState acc1 = new DFAState(chainDfa, roEmpty);
		acc1.setAcceptState(new AcceptStateInfo(1));
		DFAState acc2 = new DFAState(chainDfa, roEmpty);
		acc2.setAcceptState(new AcceptStateInfo(2));
		for (int i = 0; i < chainLen - 1; i++) {
			chain[i].setTarget(TOK_A, chain[i + 1]);
			chain[i].setTarget(TOK_B, acc1);
		}
		chain[chainLen - 1].setTarget(TOK_C, acc2);
		chainDfa.s0.set(chain[0]);

		FlatParserDfaTable chainTbl = FlatParserDfaBuilder.build(chainAtn, chainDfa, chain[0]);
		assertNotNull("Chain > 512 states must compile bounded 512-state prefix", chainTbl);
		assertEquals(FlatParserDfaBuilder.MAX_FLAT_STATES, chainTbl.numNonTerminal);
		// Prefix walk (10 A's then B) accepts directly; leaving state 512 returns EDGE_BAIL (-1)!
		int[] shortInput = new int[11];
		Arrays.fill(shortInput, 0, 10, TOK_A);
		shortInput[10] = TOK_B;
		assertEquals(1, chainTbl.walkMulti(tokensOf(shortInput), TOK_A, 0, false));
		int[] deepInput = new int[chainLen + 1];
		Arrays.fill(deepInput, 0, chainLen, TOK_A);
		deepInput[chainLen] = TOK_C;
		assertEquals("Transition leaving 512-state prefix must return EDGE_BAIL",
			FlatParserDfaTable.EDGE_BAIL, chainTbl.walkMulti(tokensOf(deepInput), TOK_A, 0, false));

		// 2. Cyclic DFA looping back to s0 (ID 1) — tiny 2-state cycle stays SKIP on default threshold,
		//    and compiles cleanly with minNonTerm=2
		ATN cycAtn = buildCyclicMultiTokenAtn();
		CommonTokenStream cycC = tokensOf(TOK_A, TOK_B, TOK_A, TOK_B, TOK_A, TOK_B, TOK_C);
		CommonTokenStream cycD = tokensOf(TOK_A, TOK_B, TOK_A, TOK_B, TOK_D);
		Parser cycParser = dummyParser(cycAtn, cycC);
		ParserATNSimulator cycSim = new ParserATNSimulator(cycParser, cycAtn);
		cycSim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, cycSim.adaptivePredict(cycC, 0, ParserRuleContext.emptyContext()));
		assertEquals(2, cycSim.adaptivePredict(cycD, 0, ParserRuleContext.emptyContext()));
		FlatParserDfaTable cycTbl = FlatParserDfaBuilder.build(cycAtn, cycAtn.decisionToDFA[0], cycAtn.decisionToDFA[0].s0.get(), 2);
		assertNotNull(cycTbl);
		assertEquals(1, cycTbl.walkMulti(cycC, TOK_A, 0, false));
		assertEquals(2, cycTbl.walkMulti(cycD, TOK_A, 0, false));
		int fullWarmup = FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 5;

		// 3. Reject ineligible DFAs: nt < 2, M > 256 classes, s0 accept, precedence DFA, huge maxTok
		ATN bigVocabAtn = new ATN(ATNType.PARSER, 270);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState re = new RuleStopState(); re.ruleIndex = 0; rs.stopState = re;
		BasicBlockStartState ds = new BasicBlockStartState(); ds.ruleIndex = 0;
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; ds.endState = be;
		bigVocabAtn.addState(rs); bigVocabAtn.addState(re); bigVocabAtn.addState(ds); bigVocabAtn.addState(be);
		bigVocabAtn.ruleToStartState = new RuleStartState[] { rs };
		bigVocabAtn.ruleToStopState = new RuleStopState[] { re };
		bigVocabAtn.defineDecisionState(ds);
		DFA bigDfa = bigVocabAtn.decisionToDFA[0];
		DFAState bs0 = new DFAState(bigDfa, new ATNConfigSet());
		DFAState bs1 = new DFAState(bigDfa, new ATNConfigSet());
		// nt == 1 -> null!
		assertNull(FlatParserDfaBuilder.build(bigVocabAtn, bigDfa, bs0));
		// > 256 distinct column targets -> null + STATE_DEFERRED!
		bs0.setTarget(1, bs1);
		for (int t = 1; t <= 265; t++) {
			DFAState acc = new DFAState(bigDfa, roEmpty);
			acc.setAcceptState(new AcceptStateInfo(t));
			bs1.setTarget(t, acc);
		}
		bigDfa.s0.set(bs0);
		assertNull("M > 256 equivalence classes must return null", FlatParserDfaBuilder.build(bigVocabAtn, bigDfa, bs0));
		for (int i = 0; i < fullWarmup; i++) {
			FlatParserDfaBuilder.onWarmMultiHit(bigVocabAtn, bigDfa);
		}
		assertNull(bigVocabAtn.optRegistry.getFlatParserDfa(0));
		// Advance edgeTick wakes STATE_DEFERRED back to warming
		FlatParserDfaTable.onParserEdgeAdded(bigVocabAtn.optRegistry, bigDfa);
		FlatParserDfaBuilder.onWarmMultiHit(bigVocabAtn, bigDfa);

		// Huge maxTokenType > 65533 -> null
		ATN hugeTokAtn = new ATN(ATNType.PARSER, 70000);
		assertNull(FlatParserDfaBuilder.build(hugeTokAtn, bigDfa, bs0));

		// Precedence DFA & accept s0 -> null; onWarmMultiHit belt-and-suspenders publishes SKIP for precedence DFAs
		StarLoopEntryState precDs = new StarLoopEntryState(); precDs.precedenceRuleDecision = true;
		precDs.atn = chainAtn;
		DFA precDfa = new DFA(precDs, 0);
		assertNull(FlatParserDfaBuilder.build(chainAtn, precDfa, bs0));
		assertNull(FlatParserDfaBuilder.build(chainAtn, bigDfa, acc1));
		ATN precAtn = buildMultiTokenAtn();
		precAtn.invalidateClosureTables();
		assertNull(precAtn.optRegistry);
		DFA precTestDfa = new DFA(precDs, 0);
		FlatParserDfaBuilder.onWarmMultiHit(precAtn, precTestDfa);
		assertNotNull("onWarmMultiHit on precedence DFA must initialize registry and publish SKIP", precAtn.optRegistry);
		assertNotNull(precAtn.optRegistry.flatTables);
		assertSame("Precedence DFA must publish FlatParserDfaTable.SKIP so tables[d] never stays null",
			FlatParserDfaTable.SKIP, precAtn.optRegistry.flatTables[0]);
		assertNull("getFlatParserDfa must hide SKIP sentinel", precAtn.optRegistry.getFlatParserDfa(0));
		assertEquals("tryWalkMulti on SKIPped precedence DFA must immediately return 0",
			0, FlatParserDfaTable.tryWalkMulti(precAtn, precTestDfa, tokensOf(TOK_A, TOK_B), TOK_A, 0, true));
		// Negative decision ID is a safe no-op
		FlatParserDfaBuilder.onWarmMultiHit(precAtn, new DFA(precDs, -1));

		// 4. Multi-threaded race safety: 4 readers + 1 clearer on shared ATN
		final ATN raceAtn = buildMultiTokenAtn();
		final AtomicBoolean stop = new AtomicBoolean(false);
		ExecutorService pool = Executors.newFixedThreadPool(5);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						CommonTokenStream st1 = tokensOf(TOK_A, TOK_B, TOK_C);
						CommonTokenStream st2 = tokensOf(TOK_A, TOK_B, TOK_D);
						Parser p = dummyParser(raceAtn, st1);
						ParserATNSimulator s = new ParserATNSimulator(p, raceAtn);
						s.setPredictionMode(PredictionMode.LL);
						int ok = 0;
						for (int iter = 0; iter < 400; iter++) {
							int want = ((iter + tid) & 1) == 0 ? 1 : 2;
							int got = s.adaptivePredict(want == 1 ? st1 : st2, 0, ParserRuleContext.emptyContext());
							assertEquals(want, got);
							ok++;
						}
						return Integer.valueOf(ok);
					}
				}));
			}
			Future<?> clearer = pool.submit(new Runnable() {
				@Override
				public void run() {
					while (!stop.get()) {
						raceAtn.decisionToDFA[0].clear();
						Thread.yield();
					}
				}
			});
			for (Future<Integer> f : futures) {
				assertEquals(Integer.valueOf(400), f.get(30, java.util.concurrent.TimeUnit.SECONDS));
			}
			stop.set(true);
			clearer.get(10, java.util.concurrent.TimeUnit.SECONDS);
		}
		finally {
			stop.set(true);
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
		}
		// Verify invalidateClosureTables clears flatParserState cleanly
		raceAtn.invalidateClosureTables();
		assertNull(raceAtn.optRegistry);
	}

	@Test
	public void testConcurrentClearBuildMissAndEdgeTickStress() throws Exception {
		// Explicitly stress-test JMM races A/B/C: concurrent DFA.clear(), onWarmMultiHit/tryBuildAndPublish,
		// onFlatMiss (pushing toward MAX_REBUILDS), onParserEdgeAdded, and lock-free tryWalkMulti.
		final ATN atn = buildMultiTokenAtn();
		final DFA dfa = atn.decisionToDFA[0];
		CommonTokenStream warmABC = tokensOf(TOK_A, TOK_B, TOK_C);
		CommonTokenStream warmABD = tokensOf(TOK_A, TOK_B, TOK_D);
		Parser initParser = dummyParser(atn, warmABC);
		ParserATNSimulator initSim = new ParserATNSimulator(initParser, atn);
		initSim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, initSim.adaptivePredict(warmABC, 0, ParserRuleContext.emptyContext()));
		assertEquals(2, initSim.adaptivePredict(warmABD, 0, ParserRuleContext.emptyContext()));

		final AtomicBoolean stop = new AtomicBoolean(false);
		ExecutorService pool = Executors.newFixedThreadPool(6);
		try {
			List<Future<?>> tasks = new ArrayList<Future<?>>();
			// 2 builder/reader workers exercising onWarmMultiHit + tryWalkMulti
			for (int t = 0; t < 2; t++) {
				tasks.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						CommonTokenStream st1 = tokensOf(TOK_A, TOK_B, TOK_C);
						CommonTokenStream st2 = tokensOf(TOK_A, TOK_B, TOK_D);
						Parser p = dummyParser(atn, st1);
						ParserATNSimulator s = new ParserATNSimulator(p, atn);
						s.setPredictionMode(PredictionMode.LL);
						int ok = 0;
						for (int i = 0; i < 600; i++) {
							int want = (i & 1) == 0 ? 1 : 2;
							CommonTokenStream st = want == 1 ? st1 : st2;
							assertEquals(want, s.adaptivePredict(st, 0, ParserRuleContext.emptyContext()));
							FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
							int res = FlatParserDfaTable.tryWalkMulti(atn, dfa, st, TOK_A, 0, false);
							assertTrue("tryWalkMulti returned unexpected alt: " + res,
								res == want || res == FlatParserDfaTable.EDGE_MISS || res == FlatParserDfaTable.EDGE_BAIL);
							ok++;
						}
						return Integer.valueOf(ok);
					}
				}));
			}
			// 2 miss-hammer workers pushing onFlatMiss concurrently with DFA.clear() (Race B!)
			for (int t = 0; t < 2; t++) {
				tasks.add(pool.submit(new Runnable() {
					@Override
					public void run() {
						while (!stop.get()) {
							AtnOptRegistry reg = atn.optRegistry;
							FlatParserDfaTable tbl = reg != null ? reg.getFlatParserDfa(0) : null;
							if (tbl != null) {
								for (int m = 0; m < FlatParserDfaBuilder.MISS_REBUILD_THRESHOLD; m++) {
									FlatParserDfaBuilder.onFlatMiss(atn, dfa, tbl);
								}
							}
							else {
								Thread.yield();
							}
						}
					}
				}));
			}
			// 1 edge-tick mutator (Race C!)
			tasks.add(pool.submit(new Runnable() {
				@Override
				public void run() {
					while (!stop.get()) {
						AtnOptRegistry reg = atn.optRegistry;
						if (reg != null) {
							FlatParserDfaTable.onParserEdgeAdded(reg, dfa);
						}
						Thread.yield();
					}
				}
			}));
			// 1 DFA.clear() worker (Race A + Race B!)
			tasks.add(pool.submit(new Runnable() {
				@Override
				public void run() {
					while (!stop.get()) {
						dfa.clear();
						Thread.yield();
					}
				}
			}));

			// Wait for the 2 finite reader/builder workers, then stop background stress threads.
			assertEquals(Integer.valueOf(600), tasks.get(0).get(30, java.util.concurrent.TimeUnit.SECONDS));
			assertEquals(Integer.valueOf(600), tasks.get(1).get(30, java.util.concurrent.TimeUnit.SECONDS));
			stop.set(true);
			for (int i = 2; i < tasks.size(); i++) {
				tasks.get(i).get(10, java.util.concurrent.TimeUnit.SECONDS);
			}
		}
		finally {
			stop.set(true);
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
		}

		// After final DFA.clear(), state must NOT be stuck in STATE_BUILDING or STATE_DISABLED!
		dfa.clear();
		assertNull(atn.optRegistry.getFlatParserDfa(0));
		warmMultiStates(initSim);
		assertEquals(1, initSim.adaptivePredict(warmABC, 0, ParserRuleContext.emptyContext()));
		int needRewarm = FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 2;
		for (int i = 0; i < needRewarm; i++) {
			assertEquals(1, initSim.adaptivePredict(warmABC, 0, ParserRuleContext.emptyContext()));
		}
		FlatParserDfaTable rebuilt = atn.optRegistry.getFlatParserDfa(0);
		assertNotNull("Post-stress DFA.clear() must cleanly allow fresh flat compilation", rebuilt);
		assertEquals(1, rebuilt.walkMulti(warmABC, TOK_A, 0, false));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testZeroBoxingForEachEdgeAcrossAllEdgeMapVariants() {
		ATN atn = buildMultiTokenAtn();
		DFA dfa = atn.decisionToDFA[0];
		ATNConfigSet ro = new ATNConfigSet().clone(true);
		DFAState target1 = new DFAState(dfa, ro);
		DFAState target2 = new DFAState(dfa, ro);

		// EmptyEdgeMap + inverted range
		DFAState emptySt = new DFAState(dfa, ro);
		final Map<Integer, DFAState> seen = new HashMap<Integer, DFAState>();
		DfaEdgeConsumer collector = new DfaEdgeConsumer() {
			@Override
			public void accept(int symbol, DFAState target) {
				seen.put(Integer.valueOf(symbol), target);
			}
		};
		emptySt.forEachEdge(1, 0, collector);
		emptySt.forEachEdge(-1, 10, collector);
		assertTrue(seen.isEmpty());

		// SingletonEdgeMap -> HashEdgeMap (hashed) -> ArrayEdgeMap (compact promotion)
		DFAState poly = new DFAState(dfa, ro);
		poly.setTarget(TOK_A, target1); // SingletonEdgeMap
		poly.forEachEdge(Token.EOF, 8, collector);
		assertEquals(poly.getEdgeMap(), seen);

		seen.clear();
		poly.setTarget(TOK_B, target2); // HashEdgeMap (hashed)
		poly.setTarget(TOK_C, target1);
		poly.forEachEdge(Token.EOF, 8, collector);
		assertEquals(poly.getEdgeMap(), seen);

		seen.clear();
		for (int t = 1; t <= 8; t++) {
			poly.setTarget(t, (t & 1) == 0 ? target2 : target1); // promotes to ArrayEdgeMap
		}
		poly.forEachEdge(Token.EOF, 8, collector);
		assertEquals(poly.getEdgeMap(), seen);

		// Extreme int bounds [MIN_VALUE, MAX_VALUE] on parser ArrayEdgeMap (base == -1) & positive-base ArrayEdgeMap must not overflow
		seen.clear();
		poly.forEachEdge(Integer.MIN_VALUE, Integer.MAX_VALUE, collector);
		assertEquals(poly.getEdgeMap(), seen);
		DFAState posBase = new DFAState(new EmptyEdgeMap<DFAState>(10, 20), new EmptyEdgeMap<DFAState>(-1, 16), ro);
		for (int t = 10; t <= 18; t++) {
			posBase.setTarget(t, (t & 1) == 0 ? target1 : target2); // promotes to ArrayEdgeMap(minIndex=10)
		}
		seen.clear();
		posBase.forEachEdge(Integer.MIN_VALUE, Integer.MAX_VALUE, collector);
		assertEquals(posBase.getEdgeMap(), seen);
		// Disjoint high/low ranges on ArrayEdgeMap must visit 0 edges cleanly
		seen.clear();
		posBase.forEachEdge(Integer.MIN_VALUE, 9, collector);
		posBase.forEachEdge(21, Integer.MAX_VALUE, collector);
		assertTrue(seen.isEmpty());

		// Direct-indexed HashEdgeMap (minIndex == 0, like precedence start state)
		DFAState direct = new DFAState(new EmptyEdgeMap<DFAState>(0, 64), new EmptyEdgeMap<DFAState>(-1, 16), ro);
		direct.setTarget(0, target1);
		direct.setTarget(3, target2);
		seen.clear();
		direct.forEachEdge(0, 64, collector);
		assertEquals(direct.getEdgeMap(), seen);

		// SparseEdgeMap (deprecated fallback)
		org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState> sp = new org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>(-1, 16);
		sp = (org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>) sp.put(2, target1);
		sp = (org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>) sp.put(5, target2);
		DFAState sparseSt = new DFAState(dfa, ro);
		try {
			java.lang.reflect.Field ef = DFAState.class.getDeclaredField("edges");
			ef.setAccessible(true);
			ef.set(sparseSt, sp);
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}
		seen.clear();
		sparseSt.forEachEdge(-1, 16, collector);
		assertEquals(sparseSt.getEdgeMap(), seen);

		// Custom AbstractEdgeMap fallback (non-standard EdgeMap implementation)
		final Map<Integer, DFAState> customData = new HashMap<Integer, DFAState>();
		customData.put(Integer.valueOf(1), target1);
		customData.put(Integer.valueOf(4), target2);
		AbstractEdgeMap<DFAState> customMap = new AbstractEdgeMap<DFAState>(-1, 16) {
			@Override public int size() { return customData.size(); }
			@Override public boolean isEmpty() { return customData.isEmpty(); }
			@Override public boolean containsKey(int key) { return customData.containsKey(key); }
			@Override public DFAState get(int key) { return customData.get(key); }
			@Override public AbstractEdgeMap<DFAState> put(int key, DFAState value) { return this; }
			@Override public AbstractEdgeMap<DFAState> remove(int key) { return this; }
			@Override public AbstractEdgeMap<DFAState> clear() { return this; }
			@Override public Map<Integer, DFAState> toMap() { return customData; }
			@Override public Set<Map.Entry<Integer, DFAState>> entrySet() { return customData.entrySet(); }
		};
		DFAState customSt = new DFAState(dfa, ro);
		try {
			java.lang.reflect.Field ef = DFAState.class.getDeclaredField("edges");
			ef.setAccessible(true);
			ef.set(customSt, customMap);
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}
		seen.clear();
		customSt.forEachEdge(-1, 16, collector);
		assertEquals(customData, seen);

		// Lexer asciiEdges + non-ASCII edges
		DFAState lexSt = new DFAState(new EmptyEdgeMap<DFAState>(0, 0x10FFFF), new EmptyEdgeMap<DFAState>(-1, 16), ro);
		lexSt.setLexerAsciiTarget('a', target1);
		lexSt.setTarget(0x03B1, target2);
		seen.clear();
		lexSt.forEachEdge(0, 0xFFFF, collector);
		assertEquals(lexSt.getEdgeMap(), seen);
	}

	@Test
	public void testWalkMultiDecodesOneTokenStartTransAcceptsAndSllConflicts() {
		ATN atn = buildMultiTokenAtn();
		DFA dfa = atn.decisionToDFA[0];
		dfa.clear();

		ATNConfigSet roEmpty = new ATNConfigSet().clone(true);
		DFAState s0 = new DFAState(dfa, roEmpty);
		DFAState s1 = new DFAState(dfa, roEmpty);

		DFAState accPlain = new DFAState(dfa, roEmpty);
		accPlain.setAcceptState(new AcceptStateInfo(1));

		ATNConfigSet localExactCfg = new ATNConfigSet();
		BitSet exactBits = new BitSet();
		exactBits.set(2);
		exactBits.set(4);
		localExactCfg.setConflictInfo(new ConflictInfo(exactBits, true));
		DFAState accLocalExact = new DFAState(dfa, localExactCfg.clone(true));
		accLocalExact.setAcceptState(new AcceptStateInfo(2));
		assertTrue(accLocalExact.isLocalExactConflict());

		ATNConfigSet outerConflictCfg = new ATNConfigSet();
		BitSet outerBits = new BitSet();
		outerBits.set(3);
		outerBits.set(5);
		outerConflictCfg.setConflictInfo(new ConflictInfo(outerBits, false));
		DFAState accSllConflict = new DFAState(dfa, outerConflictCfg.clone(true));
		accSllConflict.setAcceptState(new AcceptStateInfo(3));

		DFAState accPred = new DFAState(dfa, roEmpty);
		accPred.setAcceptState(new AcceptStateInfo(1));
		accPred.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 1)
		};

		// s0 has BOTH multi-token edge (TOK_A -> s1 -> accPlain) and 1-token accepts directly in startTrans!
		s0.setTarget(TOK_A, s1);
		s1.setTarget(TOK_B, accPlain);
		s0.setTarget(TOK_B, accPlain);       // 1-token unconditional accept (alt 1)
		s0.setTarget(TOK_C, accLocalExact);  // 1-token local-exact-conflict accept (alt 2)
		s0.setTarget(TOK_D, accSllConflict); // 1-token SLL-only conflict accept (alt 3)
		s0.setTarget(TOK_E, accPred);        // 1-token predicated accept -> EDGE_BAIL
		dfa.s0.set(s0);

		FlatParserDfaTable tbl = FlatParserDfaBuilder.build(atn, dfa, s0, 2);
		assertNotNull(tbl);
		assertTrue("1-token SLL conflict in startTrans must set hasSllConflicts=true", tbl.hasSllConflicts);

		CommonTokenStream sB = tokensOf(TOK_B);
		CommonTokenStream sC = tokensOf(TOK_C);
		CommonTokenStream sD = tokensOf(TOK_D);
		CommonTokenStream sE = tokensOf(TOK_E);
		CommonTokenStream sF = tokensOf(TOK_F);

		// Plain 1-token accept & local-exact-conflict accept decode cleanly in BOTH SLL and LL
		assertEquals(1, tbl.walkMulti(sB, TOK_B, 0, true));
		assertEquals(1, tbl.walkMulti(sB, TOK_B, 0, false));
		assertEquals(2, tbl.walkMulti(sC, TOK_C, 0, true));
		assertEquals(2, tbl.walkMulti(sC, TOK_C, 0, false));
		// SLL-conflict 1-token accept decodes to alt 3 in SLL (true) and EDGE_BAIL (-1) in LL (false)
		assertEquals(3, tbl.walkMulti(sD, TOK_D, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sD, TOK_D, 0, false));
		// 1-token predicated accept -> EDGE_BAIL; unmaterialized edge -> EDGE_MISS
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(sE, TOK_E, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_MISS, tbl.walkMulti(sF, TOK_F, 0, true));
	}
}
