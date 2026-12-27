/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.msll.ConflictDeathTrace;
import org.junit.Test;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildLexerMatchA;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.buildParserAorB;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.streamOf;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.setField;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createLexerDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createParserDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newParserState;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.stopOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link DFASerializer}, {@link LexerDFASerializer},
 * {@link DfaStats}, {@link DecisionDfaStats}, {@link DfaStatsCollector},
 * {@link IdentityObjectIntMap}, {@link PredDecisionTree},
 * {@link ConflictDeathTrace}, and cross-package {@link LexerATNSimulator}
 * boundary probes.
 */
public class TestDfaStatsSerializerAndMsllEdges {

	/** Different-package subclass to exercise {@link LexerATNSimulator} cross-package hook check. */
	private static final class CrossPackageLexerSim extends LexerATNSimulator {
		CrossPackageLexerSim(ATN atn) {
			super(atn);
		}
	}

	private static final class ExposedDFASerializer extends DFASerializer {
		ExposedDFASerializer(DFA dfa, Vocabulary vocab, String[] ruleNames, ATN atn) {
			super(dfa, vocab, ruleNames, atn);
		}

		String ctxLabel(int i) { return getContextLabel(i); }
		String stateStr(DFAState s) { return getStateString(s); }
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testDfaSerializerAndLexerDfaSerializerComplete() {
		DFA emptyDfa = createParserDfa(5);
		ATN atn = emptyDfa.atnStartState.atn;
		BasicState other = new BasicState();
		other.ruleIndex = 0;
		atn.addState(other);

		assertEquals("", emptyDfa.toString(VocabularyImpl.EMPTY_VOCABULARY));
		assertEquals("", emptyDfa.toString((String[]) null));
		assertEquals("", emptyDfa.toString((String[]) null, (String[]) null));
		assertNull(new DFASerializer(emptyDfa, VocabularyImpl.EMPTY_VOCABULARY).toString());
		assertNull(new DFASerializer(emptyDfa, new String[] { null, "A", "B" }).toString());
		assertNull(new DFASerializer(emptyDfa, (Recognizer<?, ?>) null).toString());
		assertNull(new DFASerializer(emptyDfa, new String[] { null, "A" }, new String[] { "r0" }, atn).toString());

		emptyDfa.s0.set(emptyDfa.addState(new DFAState(emptyDfa, new ATNConfigSet())));
		assertNull(new DFASerializer(emptyDfa, VocabularyImpl.EMPTY_VOCABULARY).toString());

		// Populated parser DFA: toString overloads, context edges, outerContextDepth, predicates, ERROR edges
		DFA dfa = createParserDfa(5);
		ATN dfaAtn = dfa.atnStartState.atn;
		BasicState extraState = new BasicState();
		extraState.ruleIndex = 0;
		dfaAtn.addState(extraState);

		ATNConfigSet c1 = new ATNConfigSet();
		c1.setOutermostConfigSet(true);
		DFAState s0 = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		DFAState s1 = dfa.addState(new DFAState(dfa, c1));
		s0.setAcceptState(new AcceptStateInfo(1));
		s1.setAcceptState(new AcceptStateInfo(2));
		s1.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.NONE, 2) };
		s0.setTarget(1, s1);
		s0.setTarget(3, ATNSimulator.ERROR);
		s0.setContextSensitive(dfaAtn);
		s0.setContextSymbol(2);
		s0.setTarget(2, ATNSimulator.ERROR);
		s0.setContextTarget(0, s1);
		s0.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, s1);
		s0.setContextTarget(PredictionContext.EMPTY_LOCAL_STATE_KEY, s1);
		s0.setContextTarget(extraState.stateNumber, s1);
		ATNConfig outerCfg = ATNConfig.create(dfa.atnStartState, 1, PredictionContext.EMPTY_FULL);
		outerCfg.setOuterContextDepth(1);
		s0.configs.add(outerCfg);
		dfa.s0.set(s0);

		// null literalNames[1] exercises VocabularyImpl.getDisplayName -> getSymbolicName
		Vocabulary vocab = new VocabularyImpl(new String[] { null, null, "'x'" }, new String[] { null, "ID", "B" });
		assertFalse(dfa.toString(vocab).isEmpty());
		assertNotNull(dfa.toString(vocab, new String[] { "r0", "r1" }));
		assertNotNull(dfa.toString(new String[] { null, "ID" }));
		assertNotNull(dfa.toString(new String[] { null, "ID" }, new String[] { "r" }));

		DFASerializer ser = new DFASerializer(dfa, vocab, new String[] { "ruleA" }, dfaAtn);
		String dumped = ser.toString();
		assertTrue(dumped != null && dumped.contains("ctx"));
		assertTrue(ser.getStateString(ATNSimulator.ERROR).contains("ERROR"));

		// Minimal anonymous Parser exercises default precpred() and Recognizer.getVocabulary()
		final ATN serAtn = dfaAtn;
		Parser parser = new Parser(streamOf()) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return serAtn; }
		};
		parser.setInterpreter(new ParserATNSimulator(parser, serAtn));
		assertNotNull(new DFASerializer(dfa, parser).toString());

		// Exposed context labels, null/empty ruleNames, null ATN, OOB state, Integer.MAX_VALUE target, empty predicates
		ATN pAtn = buildParserAorB();
		DFA pDfa = new DFA(pAtn.decisionToState.get(0), 0);
		ATNConfigSet ps0Cfgs = new ATNConfigSet();
		ps0Cfgs.add(ATNConfig.create(pAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState ps0 = new DFAState(pDfa, ps0Cfgs.clone(true));
		ps0.stateNumber = 0;
		DFAState maxNumSt = new DFAState(pDfa, new ATNConfigSet().clone(true));
		maxNumSt.stateNumber = Integer.MAX_VALUE;
		ps0.setTarget(1, maxNumSt);
		ps0.setContextSensitive(pAtn);
		ps0.setContextSymbol(2);
		ps0.setTarget(2, ATNSimulator.ERROR);
		pDfa.s0.set(ps0);
		pDfa.states.put(ps0, ps0);

		ExposedDFASerializer exp = new ExposedDFASerializer(pDfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "s" }, pAtn);
		for (int key : new int[] { PredictionContext.EMPTY_FULL_STATE_KEY, PredictionContext.EMPTY_LOCAL_STATE_KEY, 0 }) {
			assertNotNull(exp.ctxLabel(key));
		}
		assertNotNull(exp.stateStr(ATNSimulator.ERROR));
		DFAState emptyPredState = new DFAState(pDfa, new ATNConfigSet());
		emptyPredState.setAcceptState(new AcceptStateInfo(2));
		emptyPredState.predicates = new DFAState.PredPrediction[0];
		assertNotNull(exp.stateStr(emptyPredState));

		DFASerializer serNoRules = new DFASerializer(pDfa, VocabularyImpl.EMPTY_VOCABULARY, null, pAtn);
		assertFalse(serNoRules.toString().isEmpty());
		for (int key : new int[] { -1, 9999, 0 }) {
			assertNotNull(serNoRules.getContextLabel(key));
		}
		DFASerializer serEmptyRules = new DFASerializer(pDfa, vocab, new String[0], pAtn);
		assertTrue(serEmptyRules.toString().contains("->"));
		assertNotNull(serEmptyRules.getContextLabel(0));
		assertNotNull(new DFASerializer(pDfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "r0" }, null).getContextLabel(0));

		// LexerDFASerializer
		DFA lexDfa = createLexerDfa(200);
		DFAState ls0 = lexDfa.addState(new DFAState(lexDfa, new ATNConfigSet()));
		ATNConfigSet lc1 = new ATNConfigSet();
		lc1.setOutermostConfigSet(true);
		DFAState ls1 = lexDfa.addState(new DFAState(lexDfa, lc1));
		ls1.setAcceptState(new AcceptStateInfo(1));
		ls0.setTarget('a', ls1);
		lexDfa.s0.set(ls0);
		assertFalse(lexDfa.toLexerString().isEmpty());
		assertNotNull(new LexerDFASerializer(lexDfa).toString());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testDfaStatsAndStatsCollectorComplete() {
		AtnBuilder pb = AtnBuilder.parser(32);
		pb.rule(0);
		pb.block(0);
		pb.block(0);
		ATN parseAtn = pb.build();

		DFA parseDfa0 = parseAtn.decisionToDFA[0];
		DFA parseDfa1 = parseAtn.decisionToDFA[1];
		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(parseAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState sA = new DFAState(parseDfa0, cfgA);
		DFAState sSing = new DFAState(parseDfa0, new ATNConfigSet());
		sSing.edges = new SingletonEdgeMap<DFAState>(-1, 32, 1, sA);
		sSing.fastEdges = new DFAState[4];
		parseDfa0.addState(sA);
		parseDfa0.addState(sSing);
		parseDfa1.addState(new DFAState(parseDfa1, cfgA));
		parseDfa1.addState(new DFAState(parseDfa1, new ATNConfigSet()));

		DFAState sNullCfg = new DFAState(parseDfa0, (ATNConfigSet) null);
		HashEdgeMap<DFAState> directHm = HashEdgeMap.ofDirectSingle(0, 32, 2, sNullCfg, 16);
		Class<?>[] aliasSig = new Class<?>[] { AbstractEdgeMap.class, DFAState[].class };
		assertTrue((Boolean) invokeStatic(DfaStatsCollector.class, "isAliasedFastTable", aliasSig, directHm, directHm.directTable()));
		assertFalse((Boolean) invokeStatic(DfaStatsCollector.class, "isAliasedFastTable", aliasSig, directHm, new DFAState[1]));
		assertFalse((Boolean) invokeStatic(DfaStatsCollector.class, "isAliasedFastTable", aliasSig, sSing.edges, sSing.fastEdges));

		Class<?>[] bytesSig = new Class<?>[] { AbstractEdgeMap.class };
		assertEquals(0L, ((Long) invokeStatic(DfaStatsCollector.class, "estimateEdgeMapBytes", bytesSig, new Object[] { null })).longValue());
		SparseEdgeMap<DFAState> spEdge = new SparseEdgeMap<DFAState>(0, 10, 4);
		spEdge.put(1, sA);
		assertTrue(((Long) invokeStatic(DfaStatsCollector.class, "estimateEdgeMapBytes", bytesSig, spEdge)).longValue() > 0L);

		DfaStats collected = DfaStatsCollector.collect(new DFA[] { parseDfa0, parseDfa1 }, false, new String[0], 0, 0L, 0L);
		assertEquals(2, collected.getDecisions().size());
		assertEquals(0, collected.getDecisions().get(0).getDecision());
		assertEquals(1, collected.getDecisions().get(1).getDecision());

		// Lexer DFA with null configs & parser DFA with aliased Array, 1-shifted Array, and HashEdgeMap
		ATN lexAtn = buildLexerMatchA();
		DFA lexDfa = lexAtn.modeToDFA[0];
		DFAState nullCfgSt = new DFAState(lexDfa, new ATNConfigSet());
		nullCfgSt.stateNumber = 3;
		nullCfgSt.setLexerAsciiTarget('a', nullCfgSt);
		lexDfa.states.put(nullCfgSt, nullCfgSt);
		setField(nullCfgSt, "configs", null);
		assertTrue(DfaStatsCollector.collect(lexAtn.modeToDFA, true, new String[0], 0, 0L, 0L).getTotalDfaStates() >= 1);

		DFA statDfa = createParserDfa(200);
		ATN statAtn = statDfa.atnStartState.atn;
		DFAState tA = newParserState(200);
		DFAState denseSt = newParserState(200);
		for (int i = 0; i < 40; i++) {
			denseSt.setTarget(i * 4, tA);
		}
		DFAState zeroSt = new DFAState(EmptyEdgeMap.forDfa(0, 200), EmptyEdgeMap.forDfa(0, 200), new ATNConfigSet());
		zeroSt.setTarget(3, tA);
		zeroSt.setTarget(8, tA);
		zeroSt.setTarget(150, tA);
		DFAState hashSt = new DFAState(EmptyEdgeMap.forDfa(0, 500), EmptyEdgeMap.forDfa(0, 200), new ATNConfigSet());
		hashSt.edges = HashEdgeMap.ofDirectSingle(0, 500, 3, tA, 16);
		hashSt.setTarget(400, tA);
		DFAState[] statStates = { denseSt, zeroSt, hashSt };
		for (int i = 0; i < statStates.length; i++) {
			BasicState bs = new BasicState();
			statAtn.addState(bs);
			statStates[i].configs.add(ATNConfig.create(bs, i + 1, PredictionContext.EMPTY_LOCAL));
			statDfa.states.put(statStates[i], statStates[i]);
		}
		DfaStats fromDfas = DfaStats.fromDfas(new DFA[] { statDfa }, false, null, 0, 0L, 0L);
		assertEquals(3, fromDfas.getTotalDfaStates());
		assertTrue(fromDfas.getEstimatedTotalDfaBytes() > 0L);

		DecisionDfaStats d1 = new DecisionDfaStats(5, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 100L);
		DecisionDfaStats d2 = new DecisionDfaStats(2, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 100L);
		DfaStats eqStats = new DfaStats(2, 2, 20, 0, 0, 0, 0, 0, 0, 0, 0, 200L, 0L, 0L, new DecisionDfaStats[] { d1, d2 });
		assertEquals(2, eqStats.topDecisionsByStates(2).get(0).getDecision());
		assertEquals(2, eqStats.topDecisionsByBytes(2).get(0).getDecision());
		DecisionDfaStats d3 = new DecisionDfaStats(2, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 500L);
		DfaStats diffBytes = new DfaStats(2, 2, 20, 0, 0, 0, 0, 0, 0, 0, 0, 600L, 0L, 0L, new DecisionDfaStats[] { d1, d3 });
		assertEquals(2, diffBytes.topDecisionsByStates(2).get(0).getDecision());
	}

	@Test
	public void testIdentityMapPredDecisionTreeMsllTraceAndCrossPackageGuards() {
		IdentityObjectIntMap tiny = new IdentityObjectIntMap(1);
		assertEquals(0, tiny.size());
		Object missing = new Object();
		assertEquals(0, tiny.get(missing));
		Object[] keys = new Object[100];
		for (int i = 0; i < keys.length; i++) {
			keys[i] = new Object();
			assertTrue(tiny.putIfAbsent(keys[i], i + 1));
			assertFalse(tiny.putIfAbsent(keys[i], 9999));
		}
		assertEquals(keys.length, tiny.size());
		for (int i = 0; i < keys.length; i++) {
			assertEquals(i + 1, tiny.get(keys[i]));
		}
		assertEquals(0, tiny.get(missing));
		String s1 = new String("ident");
		String s2 = new String("ident");
		assertTrue(tiny.putIfAbsent(s1, 1001));
		assertTrue(tiny.putIfAbsent(s2, 1002));
		assertEquals(1001, tiny.get(s1));
		assertEquals(1002, tiny.get(s2));
		IdentityObjectIntMap pre = new IdentityObjectIntMap(64);
		assertTrue(pre.putIfAbsent(s1, 7));
		assertEquals(7, pre.get(s1));

		// Pigeonhole principle: <=33 objects guarantee a colliding pair modulo 32 for post-rehash probe.
		Object[] byBucket = new Object[32];
		Object first = null;
		Object second = null;
		while (second == null) {
			Object cand = new Object();
			int h = System.identityHashCode(cand);
			h ^= h >>> 16;
			h *= 0x85EBCA6B;
			h ^= h >>> 13;
			int bucket = h & 31;
			if (byBucket[bucket] != null) {
				first = byBucket[bucket];
				second = cand;
			}
			else {
				byBucket[bucket] = cand;
			}
		}
		IdentityObjectIntMap rehashCollide = new IdentityObjectIntMap(1);
		assertTrue(rehashCollide.putIfAbsent(first, 1));
		for (int i = 2; i <= 8; i++) {
			assertTrue(rehashCollide.putIfAbsent(new Object(), i));
		}
		assertTrue(rehashCollide.putIfAbsent(second, 9));
		assertEquals(1, rehashCollide.get(first));
		assertEquals(9, rehashCollide.get(second));

		SemanticContext.Predicate a0 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate a1 = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate unknown = new SemanticContext.Predicate(1, 99, false);
		SemanticContext.Predicate[] atoms = new SemanticContext.Predicate[] { a0, a1 };
		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.NONE, atoms, 2, 0));
		assertTrue(PredDecisionTree.evalUnderMask(a0, atoms, 2, 0b01));
		assertTrue(PredDecisionTree.evalUnderMask(a1, atoms, 2, 0b10));
		assertFalse(PredDecisionTree.evalUnderMask(a1, atoms, 2, 0b01));
		assertFalse(PredDecisionTree.evalUnderMask(unknown, atoms, 2, 0b11));
		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.and(a0, a1), atoms, 2, 0b11));
		assertFalse(PredDecisionTree.evalUnderMask(SemanticContext.and(a0, unknown), atoms, 2, 0b11));
		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.or(a0, a1), atoms, 2, 0b10));
		assertFalse(PredDecisionTree.evalUnderMask(SemanticContext.or(a0, unknown), atoms, 2, 0b10));
		assertFalse(PredDecisionTree.evalUnderMask(new SemanticContext.PrecedencePredicate(1), atoms, 2, 0b11));

		assertTrue(new ConflictDeathTrace(0, 1, 2, 0, 1, null, "mismatch").toString().contains("<none>"));
		assertTrue(new ConflictDeathTrace(0, 1, 2, 0, 1, new CommonToken(1, "foo"), "mismatch").toString().contains("foo"));

		ATN lexAtn = buildLexerMatchA();
		CrossPackageLexerSim crossSim = new CrossPackageLexerSim(lexAtn);
		assertEquals(1, crossSim.match(CharStreams.fromString("a"), 0));
		DFA lexDfa = lexAtn.modeToDFA[0];
		long[] out = new long[8];
		int pp = FlatLexerTable.packPageParams(0, 8, 3, 0);
		for (long badPosLim : new long[] { (2L << 32) | (-1 & 0xFFFFFFFFL), (-1L << 32), (10L << 32) }) {
			assertEquals(FlatLexerTable.STOP_SLOW, stopOf(lexDfa.scanFlatBytePage(new byte[4], badPosLim, out, crossSim, pp)));
		}

		lexDfa.s0.set(null);
		assertEquals(-1L, lexDfa.scanFlatStringPage("a", out, 0, crossSim, pp));
		assertEquals(-1L, lexDfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, crossSim, pp));
		assertFalse(lexDfa.ensureFlatLexerReady(1));

		invoke(getField(lexDfa, "flatState"), "activateProbing", new Class<?>[0]);
		lexDfa.onLexerAsciiEdgeAdded();
		lexDfa.s0.set(new DFAState(lexDfa, new ATNConfigSet()));
		assertEquals(-1L, lexDfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, crossSim, pp));
		assertEquals(-1L, lexDfa.scanFlatStringPage("a", out, 0, crossSim, pp));
		assertFalse(lexDfa.ensureFlatLexerReady(1));
		assertEquals(-1, lexDfa.scanFlatStringBatch("a", 1, out, 8, new int[8]));

		DFA parseDfa = createParserDfa(10);
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(0);
		parseDfa.recordFlatMiss(marker);
		parseDfa.invalidateFlatLexerIfSame(marker);
		assertFalse(parseDfa.ensureFlatLexerReady(1));
		parseDfa.onLexerAsciiEdgeAdded();
		DFAState pStart = new DFAState(parseDfa.getEmptyEdgeMap(), parseDfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		parseDfa.s0.set(pStart);
		assertNull(parseDfa.buildAndPublishFlatLexer(pStart));
		assertEquals(-1, parseDfa.scanFlatStringBatch("a", 1, out, 8, new int[6]));
	}
}
