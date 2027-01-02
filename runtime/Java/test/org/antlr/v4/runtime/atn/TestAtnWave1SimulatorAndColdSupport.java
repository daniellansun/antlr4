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
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 white-box verification suite for package
 * {@code org.antlr.v4.runtime.atn}: {@code _syncProbeAndLl1} &amp;
 * {@code DecisionSyncTable} ({@code ATN-P1}), direct compiled
 * {@code FlatParserDfaTable} dispatch in {@code adaptivePredictAfterLl1},
 * {@code execDFASllWarm}, and {@code tryFastSll} ({@code ATN-P2a}),
 * {@code DfaEvictor} dynamic {@code lastTouchGen}/{@code modeLastTouchGen}
 * growth ({@code ATN-Q1}), {@code ColdDfaSupport} {@code S1181}-free
 * single-flight &amp; {@code Transition}/{@code ATNSerializer} hardening
 * ({@code ATN-Q2}), and {@code ATNConfigSetColdSupport} /
 * {@code ParserSimulatorColdSupport} ({@code ATN-Q3}).
 */
public class TestAtnWave1SimulatorAndColdSupport {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'" },
		new String[] { null, "A", "B", "C" });

	/**
	 * Builds a parser ATN with decision 0 being 2-token LL(2):
	 * {@code 'a' 'b' | 'a' 'c'} (non-nullable) and decision 1 being nullable
	 * {@code ('b')? 'c'}.
	 */
	private static ATN buildLl2AndNullableAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState rStart = new RuleStartState();
		rStart.ruleIndex = 0;
		RuleStopState rStop = new RuleStopState();
		rStop.ruleIndex = 0;
		rStart.stopState = rStop;
		atn.addState(rStart); // 0
		atn.addState(rStop);  // 1

		// Decision 0: 'a' 'b' | 'a' 'c'
		BasicBlockStartState d0 = new BasicBlockStartState();
		d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState();
		d0End.ruleIndex = 0;
		d0.endState = d0End;
		d0End.startState = d0;
		BasicState a1s1 = new BasicState(); a1s1.ruleIndex = 0;
		BasicState a1s2 = new BasicState(); a1s2.ruleIndex = 0;
		BasicState a2s1 = new BasicState(); a2s1.ruleIndex = 0;
		BasicState a2s2 = new BasicState(); a2s2.ruleIndex = 0;
		atn.addState(d0);    // 2
		atn.addState(a1s1);  // 3
		atn.addState(a1s2);  // 4
		atn.addState(a2s1);  // 5
		atn.addState(a2s2);  // 6
		atn.addState(d0End); // 7
		atn.defineDecisionState(d0); // decision 0

		// Decision 1: ('b')? at end of rule 0, invoked by rule 1 ('r' 'c') so 'c' is in FOLLOW(r)
		// while nextTokens(d1) = {'b', EPSILON} (genuinely nullable -> latch bit 62 == 1 on 'c' and EOF)
		BasicBlockStartState d1 = new BasicBlockStartState();
		d1.ruleIndex = 0;
		BlockEndState d1End = new BlockEndState();
		d1End.ruleIndex = 0;
		d1.endState = d1End;
		d1End.startState = d1;
		BasicState optBody = new BasicState(); optBody.ruleIndex = 0;
		atn.addState(d1);       // 8
		atn.addState(optBody);  // 9
		atn.addState(d1End);    // 10
		atn.defineDecisionState(d1); // decision 1

		// Rule 1: outer : r 'c' ;
		RuleStartState oStart = new RuleStartState(); oStart.ruleIndex = 1;
		RuleStopState oStop = new RuleStopState(); oStop.ruleIndex = 1;
		oStart.stopState = oStop;
		BasicState afterCall = new BasicState(); afterCall.ruleIndex = 1;
		BasicState afterC = new BasicState(); afterC.ruleIndex = 1;
		atn.addState(oStart);    // 11
		atn.addState(oStop);     // 12
		atn.addState(afterCall); // 13
		atn.addState(afterC);    // 14

		rStart.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1s1));
		d0.addTransition(new EpsilonTransition(a2s1));
		a1s1.addTransition(new AtomTransition(a1s2, TOK_A));
		a1s2.addTransition(new AtomTransition(d0End, TOK_B));
		a2s1.addTransition(new AtomTransition(a2s2, TOK_A));
		a2s2.addTransition(new AtomTransition(d0End, TOK_C));
		d0End.addTransition(new EpsilonTransition(d1));

		d1.addTransition(new EpsilonTransition(optBody));
		d1.addTransition(new EpsilonTransition(d1End));
		optBody.addTransition(new AtomTransition(d1End, TOK_B));
		d1End.addTransition(new EpsilonTransition(rStop));

		oStart.addTransition(new RuleTransition(rStart, 0, 0, afterCall));
		afterCall.addTransition(new AtomTransition(afterC, TOK_C));
		afterC.addTransition(new EpsilonTransition(oStop));

		atn.ruleToStartState = new RuleStartState[] { rStart, oStart };
		atn.ruleToStopState = new RuleStopState[] { rStop, oStop };
		atn.decisionToDFA = new DFA[] { new DFA(d0, 0), new DFA(d1, 1) };
		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> tokens = new ArrayList<Token>();
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], VOCAB.getDisplayName(types[i]));
			t.setTokenIndex(i);
			tokens.add(t);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		tokens.add(eof);
		return new CommonTokenStream(new ListTokenSource(tokens));
	}

	private static final class StubParser extends Parser {
		private final ATN atn;

		StubParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			this._interp = new ParserATNSimulator(this, atn);
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() { return new String[] { null, "'a'", "'b'", "'c'" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String[] getRuleNames() { return new String[] { "r" }; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void testFlatParserDfaLookupCompiledWarmMultiHitAndRawLl1Paths() {
		ATN atn = buildLl2AndNullableAtn();
		StubParser parser = new StubParser(atn, streamOf(TOK_A, TOK_B));
		ParserATNSimulator sim = parser.getInterpreter();
		DFA dfa0 = atn.decisionToDFA[0];

		// 1. FlatParserDfaTable.warmMultiHit cold counter & quiescence transition
		assertNull(atn.optRegistry);
		FlatParserDfaTable.warmMultiHit(atn, dfa0); // reg == null -> initializes optRegistry via onWarmMultiHit
		AtnOptRegistry reg = atn.optRegistry;
		assertNotNull(reg);
		assertFalse(reg.flatAtnQuiescent);
		// While !flatAtnQuiescent && flatGlobalWarmHits < GLOBAL_QUIESCENCE_HITS -> countColdHit returns true
		int before = reg.flatGlobalWarmHits;
		FlatParserDfaTable.warmMultiHit(atn, dfa0);
		assertEquals(before + 1, reg.flatGlobalWarmHits);
		// Advance right to threshold -> next warmMultiHit crosses into onWarmMultiHit & sets flatAtnQuiescent
		reg.flatGlobalWarmHits = FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS - 1;
		FlatParserDfaTable.warmMultiHit(atn, dfa0);
		assertTrue(reg.flatAtnQuiescent);
		// Post-quiescence -> countColdHit returns false, invokes onWarmMultiHit directly
		FlatParserDfaTable.warmMultiHit(atn, dfa0);

		// 2. FlatParserDfaTable.lookupCompiled boundary & SKIP cases
		assertNull(FlatParserDfaTable.lookupCompiled(reg, 0)); // flatTables == null
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A, TOK_C), 0, ParserRuleContext.emptyContext()));
		FlatParserDfaTable flat = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa0, dfa0.s0.get(), 1);
		assertNotNull(flat);
		assertSame(flat, FlatParserDfaTable.lookupCompiled(reg, 0));
		assertNull(FlatParserDfaTable.lookupCompiled(reg, -1));
		assertNull(FlatParserDfaTable.lookupCompiled(reg, 999));
		assertNull(FlatParserDfaTable.lookupCompiled(reg, 1)); // null slot
		reg.publishFlatTable(1, FlatParserDfaTable.SKIP);
		assertNull(FlatParserDfaTable.lookupCompiled(reg, 1)); // SKIP returns null

		// 3. Non-CommonTokenStream input falls through walkCompiledFlatFastSll & walkCompiledFlatWarm cleanly
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(TOK_A, "a"), new CommonToken(TOK_B, "b"), new CommonToken(Token.EOF, "<EOF>"))));
		assertEquals(0, sim.tryFastSll(bts, 0)); // non-CommonTokenStream multi-token defers to adaptivePredict
		assertEquals(1, sim.adaptivePredict(bts, 0, ParserRuleContext.emptyContext()));

		// 4. tryFastSllRawLl1 branches: high alt (>= 128), LL1_CHECK_CTX_FOLLOW, LL1_CHECK_PRECEDENCE, static reject
		ATN.Ll1Table table = atn.ll1Table;
		assertNotNull(table);
		int idx = 1 * table.stride + TOK_C;
		byte orig = table.dense[idx];
		try {
			table.dense[idx] = (byte) 130; // high alt >= 128 -> decoded > 0
			assertEquals(130, sim.tryFastSll(streamOf(TOK_C), 1));
			table.dense[idx] = (byte) ATN.LL1_CHECK_CTX_FOLLOW; // falls through -> 0 on cold/error edge
			assertEquals(0, sim.tryFastSll(streamOf(TOK_C), 1));
			table.dense[idx] = (byte) ATN.LL1_CHECK_PRECEDENCE; // no cached precedence -> 0
			assertEquals(0, sim.tryFastSll(streamOf(TOK_C), 1));
			table.dense[idx] = (byte) ATN.LL1_NO_VIABLE_ALT; // decoded < 0 -> returns 0 immediately
			assertEquals(0, sim.tryFastSll(streamOf(TOK_C), 1));
		}
		finally {
			table.dense[idx] = orig;
		}

		// 5. Cold tryFastSllCold when dfa.s0 == null
		dfa0.s0.set(null);
		reg.publishFlatTable(0, FlatParserDfaTable.SKIP);
		assertEquals(0, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
	}

	@Test
	public void testDirectFlatParserDfaDispatchAndTryFastSllPaths() {
		ATN atn = buildLl2AndNullableAtn();
		StubParser parser = new StubParser(atn, streamOf(TOK_A, TOK_B));
		ParserATNSimulator sim = parser.getInterpreter();

		// Warm up decision 0 ('a' 'b' -> alt 1, 'a' 'c' -> alt 2)
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A, TOK_C), 0, ParserRuleContext.emptyContext()));

		// Build and publish a FlatParserDfaTable for decision 0 (minNonTerm = 1)
		DFA dfa0 = atn.decisionToDFA[0];
		FlatParserDfaTable flat = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa0, dfa0.s0.get(), 1);
		assertNotNull(flat);

		// Enable evictor so DfaEvictor.touch runs on direct flat hit
		atn.setMaxDfaStates(1024);
		assertTrue(atn.evictorActive);

		// 1. Direct flat dispatch in adaptivePredictAfterLl1 (even with dfa0.s0 untouched / active)
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A, TOK_C), 0, ParserRuleContext.emptyContext()));

		// 2. Direct flat dispatch in tryFastSll + inline signed-byte LL(1) fast path
		assertEquals(1, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
		assertEquals(2, sim.tryFastSll(streamOf(TOK_A, TOK_C), 0));
		assertEquals(1, sim.tryFastSll(streamOf(TOK_B, TOK_C), 1)); // positive LL(1) hit
		assertEquals(0, sim.tryFastSll(streamOf(TOK_C), 1));        // nullable exit via ERROR edge -> 0
		assertEquals(0, sim.tryFastSll(streamOf(TOK_C), 0));        // static reject (b == -1) -> 0

		// 3. Direct flat dispatch under optimize_ll1 == false (execDFASllWarm path)
		sim.optimize_ll1 = false;
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A, TOK_C), 0, ParserRuleContext.emptyContext()));
		sim.optimize_ll1 = true;

		// 4. Flat table EDGE_MISS / EDGE_BAIL falls through cleanly to live DFA without double walk
		short[] missStart = new short[flat.startTrans.length];
		Arrays.fill(missStart, FlatParserDfaTable.EDGE_MISS);
		FlatParserDfaTable missTable = new FlatParserDfaTable(
			flat.tokenClass, missStart, flat.trans, flat.classShift, 1, flat.numClasses, false, false);
		atn.getOptRegistry().publishFlatTable(0, missTable);
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));

		// 5. Flat table WALK_SLL_CONFLICT in tryFastSll & adaptivePredictAfterLl1 (handleFlatSllConflict)
		short[] confStart = new short[flat.startTrans.length];
		confStart[TOK_A + 1] = 1;
		short[] confTrans = new short[flat.trans.length];
		Arrays.fill(confTrans, (short) -(FlatParserDfaTable.SLL_CONFLICT_BIAS + 1));
		FlatParserDfaTable confTable = new FlatParserDfaTable(
			flat.tokenClass, confStart, confTrans, flat.classShift, 1, flat.numClasses, true, false);
		atn.getOptRegistry().publishFlatTable(0, confTable);
		assertEquals(0, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));

		// 6. Cold AOT EDGE_BAIL with dfa.s0 == null skips duplicate StaticParserDfaDecoder probe cleanly
		short[] bailStart = new short[flat.startTrans.length];
		Arrays.fill(bailStart, FlatParserDfaTable.EDGE_BAIL);
		FlatParserDfaTable aotBailTable = new FlatParserDfaTable(
			flat.tokenClass, bailStart, flat.trans, flat.classShift, 1, flat.numClasses, false, true);
		dfa0.s0.set(null);
		atn.getOptRegistry().publishFlatTable(0, aotBailTable);
		assertEquals(0, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
		assertEquals(1, sim.adaptivePredict(streamOf(TOK_A, TOK_B), 0, ParserRuleContext.emptyContext()));

		// 7. Uncompiled decision (lookup == null) takes warmMultiHit in both walkFastSllMultiToken & execDFASllWarmMulti
		atn.getOptRegistry().publishFlatTable(0, null);
		assertEquals(1, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
		assertEquals(2, sim.adaptivePredict(streamOf(TOK_A, TOK_C), 0, ParserRuleContext.emptyContext()));

		// 8. enable_global_context_dfa == true bypasses direct flat dispatch
		sim.enable_global_context_dfa = true;
		assertEquals(1, sim.tryFastSll(streamOf(TOK_A, TOK_B), 0));
		sim.enable_global_context_dfa = false;

		atn.setMaxDfaStates(0);
	}

	@Test
	public void testDfaEvictorDynamicTouchGenGrowth() {
		ATN atn = buildLl2AndNullableAtn();
		DfaEvictor ev = new DfaEvictor(1000, 0L, DfaEvictionPolicy.DEFAULT, 2, 2);
		assertEquals(16, ev.lastTouchGen.length);
		assertEquals(16, ev.modeLastTouchGen.length);

		// Advance generation so touches write a non-zero generation
		ev.currentEvictGen = 7;

		// Dynamically grow beyond initial 16 slots for parser decision 25 and lexer mode 25
		ev.recordStateAdded(atn, 25);
		ev.recordStateAdded(atn, -(25 + 1));
		assertTrue(ev.lastTouchGen.length > 25);
		assertTrue(ev.modeLastTouchGen.length > 25);

		// Now record warm touches at index 25 -> must actually stamp generation 7 (not silently drop!)
		ev.recordDecisionWarmTouch(25);
		ev.recordModeWarmTouch(25);
		assertEquals(7, ev.lastTouchGen[25]);
		assertEquals(7, ev.modeLastTouchGen[25]);
	}

	@Test
	public void testColdDfaSupportS1181FreeSingleFlightAndATNSerializerLocale() throws Exception {
		// 1. Transition null check (S1695)
		try {
			new AtomTransition(null, TOK_A);
			fail("Expected NPE");
		}
		catch (NullPointerException expected) {
			assertEquals("target cannot be null.", expected.getMessage());
		}

		// 2. ColdDfaSupport.tryEnterParserStartSingleFlight: leader, raced hit, and finally release on throw
		ATN atn = buildLl2AndNullableAtn();
		StubParser parser = new StubParser(atn, streamOf(TOK_A, TOK_B));
		ParserATNSimulator sim = parser.getInterpreter();
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		final DFA dfa = new DFA(atn.decisionToState.get(0), 0);
		// Activate multi-thread mode by touching sf from a second thread
		sf.enterOrJoin(dfa, null, -1, 0);
		Thread activator = new Thread(new Runnable() {
			@Override
			public void run() {
				Object tok = sf.enterOrJoin(dfa, null, 99, 0);
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) tok, null);
				}
			}
		});
		activator.start();
		activator.join(5000L);
		assertTrue(sf.isMultiThreadActive());

		DFAState racedState = new DFAState(dfa, new ATNConfigSet());
		dfa.s0.set(racedState);
		assertSame(racedState, ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, dfa, false, -1, dfa.getClearEpoch(), null));

		// Induce exception inside try block via null edges on startSynth -> finally must release InFlight slot
		DFAState brokenSynth = new DFAState(dfa, new ATNConfigSet());
		java.lang.reflect.Field edgesField = DFAState.class.getDeclaredField("edges");
		edgesField.setAccessible(true);
		edgesField.set(brokenSynth, null);
		try {
			ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, dfa, true, 0, dfa.getClearEpoch(), brokenSynth);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}
		// InFlight slot must have been completed in finally so a subsequent caller enters cleanly without hanging
		dfa.s0.set(null);
		Object nextTok = ColdDfaSupport.tryEnterParserStartSingleFlight(sim, sf, dfa, true, 0, dfa.getClearEpoch(), new DFAState(dfa, new ATNConfigSet()));
		assertTrue(nextTok instanceof ColdEdgeSingleFlight.InFlight);
		sf.complete((ColdEdgeSingleFlight.InFlight) nextTok, null);

		// 3. ATNSerializer.getTokenName uses Locale.ROOT even under Turkish default locale
		Locale prev = Locale.getDefault();
		try {
			Locale.setDefault(Locale.forLanguageTag("tr-TR"));
			ATN lexAtn = new ATN(ATNType.LEXER, 0x10FFFF);
			ATNSerializer ser = new ATNSerializer(lexAtn, Collections.<String>emptyList());
			assertEquals("'\\u0131'", ser.getTokenName(0x0131));
			assertEquals("'\\u00FF'", ser.getTokenName(0x00FF));
		}
		finally {
			Locale.setDefault(prev);
		}
	}

	@Test
	public void testATNConfigSetColdSupportAndSimulatorColdDelegates() {
		// 1. TO_STRING_COMPARATOR overflow safety & tie-breakers + formatToString flags
		ATNConfigSet set = new ATNConfigSet();
		BasicState sMin = new BasicState();
		sMin.stateNumber = Integer.MIN_VALUE + 1;
		BasicState sMax = new BasicState();
		sMax.stateNumber = Integer.MAX_VALUE - 1;
		set.add(ATNConfig.create(sMax, 2, PredictionContext.EMPTY_LOCAL));
		set.add(ATNConfig.create(sMax, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false)));
		ATNConfig dipCfg = ATNConfig.create(sMin, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE);
		dipCfg.setOuterContextDepth(1);
		set.add(dipCfg);
		set.add(ATNConfig.create(sMax, 1, PredictionContext.EMPTY_LOCAL, SemanticContext.NONE));
		BitSet conf = new BitSet();
		conf.set(1);
		conf.set(2);
		set.setConflictInfo(new ConflictInfo(conf, false));
		String formatted = set.toString(true);
		assertTrue(formatted.indexOf(String.valueOf(sMin.stateNumber)) < formatted.indexOf(String.valueOf(sMax.stateNumber)));
		assertTrue(formatted.contains(",hasSemanticContext=true"));
		assertTrue(formatted.contains(",conflictingAlts={1, 2}*"));
		assertTrue(formatted.contains(",dipsIntoOuterContext"));

		// 2. ATNConfigSet.remove(index) delegated via ATNConfigSetColdSupport (middle, tail, unmerged, OOB)
		set.remove(0);
		set.remove(set.size() - 1);
		assertEquals(2, set.size());
		try {
			set.remove(-1);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		try {
			set.remove(5);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}
		// OrderedATNConfigSet subclass exercises !isBase + unmerged replacement & direct unmerged removal
		OrderedATNConfigSet ordered = new OrderedATNConfigSet();
		BasicState shared = new BasicState();
		shared.stateNumber = 7;
		ATNConfig c1 = ATNConfig.create(shared, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false));
		ATNConfig c2 = ATNConfig.create(shared, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 2, false));
		ordered.add(c1);
		ordered.add(c2);
		ordered.remove(0); // promotes c2 from unmerged into mergedConfigs
		assertEquals(1, ordered.size());
		ordered.add(c1);
		ordered.remove(1); // removes c1 directly from unmerged
		assertEquals(1, ordered.size());

		// 3. pruneShadowedLexerStops: <2, no-drop, shadowed stops + kept trailing config (both base & Ordered subclass)
		RuleStopState stop1 = new RuleStopState(); stop1.stateNumber = 10; stop1.freezeOptimizedTransitions();
		RuleStopState stop2 = new RuleStopState(); stop2.stateNumber = 11; stop2.freezeOptimizedTransitions();
		RuleStopState stop3 = new RuleStopState(); stop3.stateNumber = 12; stop3.freezeOptimizedTransitions();
		ATNConfigSet single = new ATNConfigSet();
		single.add(ATNConfig.create(stop1, 1, PredictionContext.EMPTY_LOCAL));
		single.pruneShadowedLexerStops();
		assertEquals(1, single.size());

		ATNConfigSet noDrop = new ATNConfigSet();
		noDrop.add(ATNConfig.create(stop1, 1, PredictionContext.EMPTY_LOCAL));
		noDrop.add(ATNConfig.create(shared, 2, PredictionContext.EMPTY_LOCAL));
		noDrop.pruneShadowedLexerStops();
		assertEquals(2, noDrop.size());

		ATNConfigSet shadowed = new ATNConfigSet();
		shadowed.add(ATNConfig.create(stop1, 1, PredictionContext.EMPTY_LOCAL));
		shadowed.add(ATNConfig.create(stop2, 2, PredictionContext.EMPTY_LOCAL));
		shadowed.add(ATNConfig.create(stop3, 3, PredictionContext.EMPTY_LOCAL));
		shadowed.add(ATNConfig.create(shared, 4, PredictionContext.EMPTY_LOCAL));
		shadowed.pruneShadowedLexerStops();
		assertEquals(2, shadowed.size());

		OrderedATNConfigSet shadowedOrd = new OrderedATNConfigSet();
		shadowedOrd.add(ATNConfig.create(stop1, 1, PredictionContext.EMPTY_LOCAL));
		shadowedOrd.add(ATNConfig.create(stop2, 2, PredictionContext.EMPTY_LOCAL));
		shadowedOrd.add(c1);
		shadowedOrd.add(c2);
		shadowedOrd.pruneShadowedLexerStops();
		assertEquals(3, shadowedOrd.size());

		// 4. ParserSimulatorColdSupport & ColdDfaSupport delegates
		ATN atn = buildLl2AndNullableAtn();
		StubParser parser = new StubParser(atn, streamOf(TOK_A, TOK_B));
		ParserATNSimulator sim = parser.getInterpreter();

		ATNConfigSet mixed = new ATNConfigSet();
		mixed.add(ATNConfig.create(atn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		mixed.add(ATNConfig.create(atn.ruleToStopState[0], 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet stopsOnly = sim.removeAllConfigsNotInRuleStopState(mixed, null);
		assertEquals(1, stopsOnly.size());
		assertEquals(2, sim.getUniqueAlt(stopsOnly));
		assertEquals(ATN.INVALID_ALT_NUMBER, sim.getUniqueAlt(mixed));
		assertTrue(sim.configWithAltAtStopState(mixed, 2));
		assertFalse(sim.configWithAltAtStopState(mixed, 1));

		DFAState.PredPrediction[] preds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.NONE, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		};
		BitSet firstOnly = sim.evalSemanticContext(preds, ParserRuleContext.emptyContext(), false);
		assertEquals(1, firstOnly.cardinality());
		BitSet allAlts = sim.evalSemanticContext(preds, ParserRuleContext.emptyContext(), true);
		assertEquals(2, allAlts.cardinality());

		SimulatorState coldStart = sim.getStartState(atn.decisionToDFA[0], streamOf(TOK_A, TOK_B), ParserRuleContext.emptyContext(), false);
		assertNull(coldStart);
		SimulatorState computed = sim.computeStartState(atn.decisionToDFA[0], ParserRuleContext.emptyContext(), false);
		assertNotNull(computed);
		assertNotNull(sim.getStartState(atn.decisionToDFA[0], streamOf(TOK_A, TOK_B), ParserRuleContext.emptyContext(), false));
	}
}
