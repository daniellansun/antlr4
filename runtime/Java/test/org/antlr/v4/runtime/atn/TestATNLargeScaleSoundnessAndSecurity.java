/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.msll.MSLLParserInterpreter;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNDeserializerAndLegacyUuids.opts;
import static org.junit.Assert.*;

/**
 * Verification of large-ATN runtime soundness ({@code L5}–{@code L9}),
 * reverse-epsilon BFS tail-call parity, adversarial untrusted-wire security
 * &amp; 10,000-mutation fuzzing, and isolated child-JVM {@code -verbose:class}
 * zero-extra-classload guarantees on legacy ATN v3.
 */
public class TestATNLargeScaleSoundnessAndSecurity {

	@Test
	public void ll1Overflow64BitKeysAndConcurrentIntIntMapViewFilteringAndEnsureLl1Dense() throws Exception {
		// 1. No aliasing between (0, 70_000) and (1, 4464) in ll1Overflow
		ATN atn = new ATN(ATNType.PARSER, 100_000);
		atn.ensureLl1Dense(10); // 10 * 100,001 = 1,000,010 <= 4 MiB -> dense array allocated!
		assertEquals(10 * 100_001, atn.ll1Table.dense.length);

		// Put dense entries for both legacy (0, 5) and >65535 (0, 70_000) & (1, 4464)
		atn.learnLl1Alt(0, 5, 1);
		atn.learnLl1Alt(0, 70_000, 2);
		atn.learnLl1Alt(1, 4464, 3);
		assertEquals(1, atn.ll1Table.probe(0, 5));
		assertEquals(2, atn.ll1Table.probe(0, 70_000));
		assertEquals(3, atn.ll1Table.probe(1, 4464));

		// Put overflow entries for both legacy (2, 10) and >65535 (70_000, 1) and (0, 70_001)
		atn.putLl1Overflow(2, 10, 4);
		atn.putLl1Overflow(70_000, 1, 5);
		atn.putLl1Overflow(0, 70_001, 6);
		atn.putLl1Overflow(1, 4465, 7);
		assertEquals(4, atn.getLl1Overflow(2, 10));
		assertEquals(5, atn.getLl1Overflow(70_000, 1));
		assertEquals(6, atn.getLl1Overflow(0, 70_001));
		assertEquals(7, atn.getLl1Overflow(1, 4465));

		// Legacy 16+16 ConcurrentIntIntMapView (protected ATN.LL1Table) stays 100% consistent
		assertEquals(Integer.valueOf(1), atn.LL1Table.get(5));
		assertEquals(Integer.valueOf(3), atn.LL1Table.get((1 << 16) | 4464));
		assertEquals(Integer.valueOf(4), atn.LL1Table.get((2 << 16) | 10));
		assertEquals(Integer.valueOf(7), atn.LL1Table.get((1 << 16) | 4465));
		// Legacy entries visible: (0,5)=1, (1,4464)=3, (2,10)=4, (1,4465)=7 -> size 4 (none of the >65535 keys!)
		assertEquals(4, atn.LL1Table.size());
		assertEquals(4, atn.LL1Table.entrySet().size());
		assertFalse(atn.LL1Table.isEmpty());
		assertTrue(atn.LL1Table.containsValue(1));
		assertTrue(atn.LL1Table.containsValue(3));
		assertTrue(atn.LL1Table.containsValue(4));
		assertTrue(atn.LL1Table.containsValue(7));
		assertFalse(atn.LL1Table.containsValue(2)); // dense (0, 70_000) filtered out of legacy view
		assertFalse(atn.LL1Table.containsValue(5)); // overflow (70_000, 1) filtered out
		assertFalse(atn.LL1Table.containsValue(6)); // overflow (0, 70_001) filtered out
		for (Map.Entry<Integer, Integer> e : atn.LL1Table.entrySet()) {
			assertEquals(e.getValue(), atn.LL1Table.get(e.getKey()));
		}

		// ConcurrentIntIntMapView mutation methods backed by 64-bit ll1Overflow
		Integer ovKey = Integer.valueOf((2 << 16) | 10);
		Integer newOvKey = Integer.valueOf((3 << 16) | 12);
		assertEquals(Integer.valueOf(4), atn.LL1Table.put(ovKey, Integer.valueOf(300)));
		assertEquals(300, atn.getLl1Overflow(2, 10));
		assertEquals(Integer.valueOf(300), atn.LL1Table.putIfAbsent(ovKey, Integer.valueOf(301)));
		assertNull(atn.LL1Table.putIfAbsent(newOvKey, Integer.valueOf(302)));
		assertEquals(302, atn.getLl1Overflow(3, 12));
		assertTrue(atn.LL1Table.replace(newOvKey, Integer.valueOf(302), Integer.valueOf(303)));
		assertFalse(atn.LL1Table.replace(newOvKey, Integer.valueOf(302), Integer.valueOf(304)));
		assertEquals(Integer.valueOf(303), atn.LL1Table.replace(newOvKey, Integer.valueOf(305)));
		assertEquals(Integer.valueOf(305), atn.LL1Table.remove(newOvKey));
		assertTrue(atn.LL1Table.remove(ovKey, Integer.valueOf(300)));
		assertEquals(5, atn.getLl1Overflow(70_000, 1)); // >65535 overflow survives legacy removals
		atn.LL1Table.clear();
		assertTrue(atn.LL1Table.isEmpty());
		assertEquals(0, atn.LL1Table.size());
		assertEquals(0, atn.getLl1Overflow(70_000, 1));

		// Non-legacy-fit dense table (decisionCount > 65,536) filters >65,535 decision rows cleanly
		ATN manyDecs = new ATN(ATNType.PARSER, 1);
		manyDecs.ensureLl1Dense(70_000); // 70,000 * 2 = 140,000 <= 4 MiB -> dense allocated
		assertEquals(70_000 * 2, manyDecs.ll1Table.dense.length);
		manyDecs.learnLl1Alt(66_000, 1, 2);
		assertEquals(2, manyDecs.ll1Table.probe(66_000, 1));
		assertTrue(manyDecs.LL1Table.isEmpty());
		assertEquals(0, manyDecs.LL1Table.size());
		assertFalse(manyDecs.LL1Table.containsValue(2));
		assertTrue(manyDecs.LL1Table.entrySet().isEmpty());
		manyDecs.learnLl1Alt(5, 1, 3);
		assertFalse(manyDecs.LL1Table.isEmpty());
		assertEquals(1, manyDecs.LL1Table.size());
		assertTrue(manyDecs.LL1Table.containsValue(3));
		assertEquals(1, manyDecs.LL1Table.entrySet().size());
		assertEquals(Integer.valueOf(3), manyDecs.LL1Table.get((5 << 16) | 1));

		// Overflow-only >65535 entries -> legacy view reports isEmpty() == true & size() == 0
		ATN bigOnly = new ATN(ATNType.PARSER, 100_000);
		bigOnly.ensureLl1Dense(100);
		bigOnly.putLl1Overflow(80_000, 90_000, 9);
		assertTrue(bigOnly.LL1Table.isEmpty());
		assertEquals(0, bigOnly.LL1Table.size());
		assertFalse(bigOnly.LL1Table.containsValue(9));
		assertEquals(9, bigOnly.getLl1Overflow(80_000, 90_000));

		// ensureLl1Dense at maxTokenType == Integer.MAX_VALUE must not overflow stride to 1!
		ATN maxTokAtn = new ATN(ATNType.PARSER, Integer.MAX_VALUE);
		maxTokAtn.ensureLl1Dense(5);
		assertEquals(0, maxTokAtn.ll1Table.stride);
		assertEquals(0, maxTokAtn.ll1Table.dense.length);
		assertEquals(0, maxTokAtn.ll1Table.decisionCount);

		// Multi-threaded concurrency verification on ConcurrentContextInterner, computeStaticSummarySlow,
		// and ll1Overflow / ConcurrentIntIntMapView
		final ATN concAtn = buildParserAPlus();
		concAtn.ensureLl1Dense(16);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Void>> futs = new ArrayList<>();
			for (int tid = 0; tid < 4; tid++) {
				final int worker = tid;
				futs.add(pool.submit(new Callable<Void>() {
					@Override
					public Void call() {
						for (int k = 0; k < 200; k++) {
							assertNotNull(ConcurrentContextInterner.initForATN(concAtn));
							assertNotNull(ATNLl1TableSupport.computeStaticSummarySlow(concAtn));
							concAtn.putLl1Overflow(70_000 + worker, k + 1, (k % 5) + 1);
							Integer lk = Integer.valueOf((worker << 16) | (k + 1));
							concAtn.LL1Table.putIfAbsent(lk, Integer.valueOf(300 + worker));
							concAtn.LL1Table.replace(lk, Integer.valueOf(300 + worker), Integer.valueOf(310 + worker));
							assertTrue(concAtn.LL1Table.size() >= 0);
							assertNotNull(concAtn.LL1Table.entrySet());
						}
						return null;
					}
				}));
			}
			for (Future<Void> f : futs) {
				f.get();
			}
			assertEquals(800, concAtn.LL1Table.size());
			assertEquals(1, concAtn.getLl1Overflow(70_000, 1));
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void staticLl1AnalyzerBudgetAndColdInitAndUtilsJoinAndSecondaryCeilings() throws Exception {
		// L6: StaticLL1Analyzer budget boundaries, lock-free rejection & crafted wire heap-amplification payload
		assertTrue(StaticLL1Analyzer.isWithinBudgetCounts(100, 3_000, 150));
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 10, 65_536)); // > MAX_STATIC_SUMMARY_TOKEN_TYPE
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(8_183, 1, 65_535)); // crafted 67 MiB rule-table payload
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(10_000, 10_000, 65_535)); // > 4 MiB rule cap
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(1, 10_000, 65_535)); // > 16 MiB stateNext cap
		assertFalse(StaticLL1Analyzer.isWithinBudgetCounts(512, 1_000, 65_535)); // > 24 MiB combined cap

		AtnBuilder bigTokParser = AtnBuilder.parser(65_536);
		RuleStartState bp0 = bigTokParser.rule(0);
		atom(bp0, bp0.stopState, 1);
		ATN overBudgetAtn = bigTokParser.build();
		assertFalse(StaticLL1Analyzer.isWithinBudget(overBudgetAtn));
		assertNull(StaticLL1Analyzer.buildSummary(overBudgetAtn));
		assertNull(ATNLl1TableSupport.computeStaticSummarySlow(overBudgetAtn));
		byte[] seedBuf = new byte[16];
		StaticLL1Analyzer.seed(overBudgetAtn, seedBuf, 16); // void early return, no OOM
		assertThrows(IllegalArgumentException.class,
			() -> StaticLL1Analyzer.computeStateNextBits(new ATNState[3_000], 65_535, new long[1][], new boolean[1]));

		// Crafted over-budget ATN with maxTokenType=65,535 and 8,183 rules rejected without OOM
		ATN craftedRulesAtn = new ATN(ATNType.PARSER, 65_535);
		craftedRulesAtn.ruleToStartState = new RuleStartState[8_183];
		assertFalse(StaticLL1Analyzer.isWithinBudget(craftedRulesAtn));
		assertNull(StaticLL1Analyzer.buildSummary(craftedRulesAtn));
		assertNull(ATNLl1TableSupport.computeStaticSummarySlow(craftedRulesAtn));

		// L7: ConcurrentContextInterner.initForATN on 100,000-state ATN bounds emptyHalfLen to 65,536
		ATN hugeAtn = new ATN(ATNType.PARSER, 10);
		for (int i = 0; i < 100_000; i++) {
			hugeAtn.addState(new BasicState());
		}
		ConcurrentContextInterner interner = ConcurrentContextInterner.initForATN(hugeAtn);
		int maxCache = ((Integer) ReflectTestSupport.getStaticField(ConcurrentContextInterner.class, "MAX_EMPTY_CHILDREN_CACHE")).intValue();
		int emptyHalf = ((Integer) ReflectTestSupport.getField(interner, "emptyHalfLen")).intValue();
		assertEquals(maxCache, emptyHalf);

		// L8: Utils.join fast paths & null parity
		assertEquals("", Utils.join(new String[0], ","));
		assertEquals("only", Utils.join(new String[] { "only" }, ","));
		assertEquals("null", Utils.join(new String[] { null }, ","));
		assertEquals("a,null,c", Utils.join(new String[] { "a", null, "c" }, ","));
		assertEquals("anullb", Utils.join(new String[] { "a", "b" }, null));
		String[] segs = new String[23];
		Arrays.fill(segs, "xy");
		assertEquals(46, Utils.join(segs, "").length());
		assertEquals("1-2-null", Utils.join(new Integer[] { 1, 2, null }, "-"));

		// L9: ParserInterpreter & MSLLParserInterpreter synthetic maxTokenType==0 match token 70,000
		AtnBuilder synB = AtnBuilder.parser(0);
		RuleStartState synR = synB.rule(0);
		notSet(synR, synR.stopState, IntervalSet.of(1));
		ATN synAtn = synB.build();
		VocabularyImpl emptyVocab = new VocabularyImpl(new String[0], new String[0]);
		CommonTokenStream ts70k = new CommonTokenStream(
			new ListTokenSource(Collections.singletonList(new CommonToken(70_000, "big"))));
		ParserInterpreter pi = new ParserInterpreter("S.g4", emptyVocab, Collections.singletonList("s"), synAtn, ts70k);
		ParserRuleContext ctx = pi.parse(0);
		assertEquals(0, pi.getNumberOfSyntaxErrors());
		assertEquals(70_000, ctx.getStart().getType());
		ts70k.seek(0);
		MSLLParserInterpreter msll = new MSLLParserInterpreter("S.g4", emptyVocab, Collections.singletonList("s"), synAtn, ts70k);
		org.antlr.v4.runtime.msll.MSLLResult<Void> msllRes = msll.parse(0);
		assertTrue(msllRes.isSuccess() && !msllRes.getTrees().isEmpty());
		assertEquals(70_000, msllRes.getTrees().get(0).getStart().getType());

		// L9: LexerInterpreter, ParserInterpreter, Recognizer.getTokenTypeMap, PredicateRuntimeSymbolResolver &
		// StructuralTokens at maxTokenType == Integer.MAX_VALUE (and Vocabulary.getMaxTokenType == Integer.MAX_VALUE)
		ATN maxTokParserAtn = new ATN(ATNType.PARSER, Integer.MAX_VALUE);
		Vocabulary smallVocab = new VocabularyImpl(new String[] { null, "'('", "')'" }, new String[] { null, "LP", "RP" });
		Vocabulary maxVocab = new Vocabulary() {
			@Override public int getMaxTokenType() { return Integer.MAX_VALUE; }
			@Override public String getLiteralName(int tokenType) { return tokenType == 1 ? "'('" : null; }
			@Override public String getSymbolicName(int tokenType) { return tokenType == 1 ? "LP" : null; }
			@Override public String getDisplayName(int tokenType) { return String.valueOf(tokenType); }
		};
		Recognizer<?, ?> synthRec = new ParserInterpreter("M.g4", smallVocab, Collections.<String>emptyList(), maxTokParserAtn, ts70k);
		Map<String, Integer> tokTypeMap = synthRec.getTokenTypeMap();
		assertEquals(Integer.valueOf(1), tokTypeMap.get("LP"));
		assertEquals(Integer.valueOf(Token.EOF), tokTypeMap.get("EOF"));
		// Custom Vocabulary reporting Integer.MAX_VALUE must clamp cleanly without NegativeArraySizeException
		ParserInterpreter maxVocabPi = new ParserInterpreter("MV.g4", maxVocab, Collections.<String>emptyList(), maxTokParserAtn, ts70k);
		assertNotNull(maxVocabPi.getTokenTypeMap());
		AtnBuilder maxLexB = AtnBuilder.lexer(Integer.MAX_VALUE);
		TokensStartState maxLexTs = maxLexB.mode("DEFAULT_MODE");
		RuleStartState maxLexR0 = maxLexB.lexerRule(0, 1);
		eps(maxLexTs, maxLexR0);
		atom(maxLexR0, maxLexR0.stopState, 'a');
		LexerInterpreter maxVocabLi = new LexerInterpreter(
			"ML.g4", maxVocab, Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_TOKEN_CHANNEL"), Collections.singletonList("DEFAULT_MODE"),
			maxLexB.build(), CharStreams.fromString("a"));
		assertEquals(1, maxVocabLi.nextToken().getType());

		PredicateRuntimeSymbolResolver resolver = new PredicateRuntimeSymbolResolver(synthRec, null, null);
		assertEquals(Integer.valueOf(1), resolver.resolveToken(null, "LP"));
		assertEquals(Integer.valueOf(Token.EOF), resolver.resolveToken(null, "EOF"));
		// StructuralTokens via ResilientErrorStrategy on Integer.MAX_VALUE maxTokenType finishes instantly
		ResilientErrorStrategy resStrat = new ResilientErrorStrategy();
		assertNotNull(resStrat);
		Class<?> stCls = Class.forName("org.antlr.v4.runtime.StructuralTokens");
		Object stObj = ReflectTestSupport.invokeStatic(
			stCls, "fromVocabulary", new Class<?>[] { Vocabulary.class, int.class }, smallVocab, Integer.MAX_VALUE);
		assertNotNull(stObj);

		// L9: MsllEventArena 28-bit payload check
		Class<?> arenaCls = Class.forName("org.antlr.v4.runtime.msll.MsllEventArena");
		Object arena = ReflectTestSupport.newInstance(arenaCls, new Class<?>[0]);
		assertThrows(IllegalArgumentException.class, () -> {
			try {
				ReflectTestSupport.invoke(arena, "appendTreeEvent",
					new Class<?>[] { int.class, int.class, int.class, int.class }, 0, 1, 1 << 28, 0);
			}
			catch (RuntimeException ex) {
				if (ex.getCause() instanceof IllegalArgumentException) {
					throw (IllegalArgumentException) ex.getCause();
				}
				throw ex;
			}
		});

		// L9: LexerKeywordTable ctor Short.MAX_VALUE check
		assertThrows(IllegalArgumentException.class,
			() -> new LexerKeywordTable(1, new String[] { "if" }, new int[] { 40_000 }, new long[2]));

		// L9: LexerPredEdgeTable dense state cap
		LexerPredEdgeTable predTable = new LexerPredEdgeTable(ATNSimulator.ERROR);
		predTable.put(LexerPredEdgeTable.MAX_DENSE_STATES, 'a',
			new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, ATNSimulator.ERROR);
		Object[] byStateArr = (Object[]) ReflectTestSupport.getField(predTable, "byState");
		assertTrue(byStateArr.length < LexerPredEdgeTable.MAX_DENSE_STATES);
	}

	@Test
	public void reverseEpsilonBfsMatchesDfsParityAndDefeatsQuadraticTailCallDos() {
		// 1. Parity on RuleStopState return edge + raw-vs-optimized divergence + epsilon cycle + diamond
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		RuleStartState r1 = b.rule(1);
		BasicState afterCall0 = b.basic(0);
		BasicState afterCall1 = b.basic(1);
		BasicState cycA = b.basic(1);
		BasicState cycB = b.basic(1);
		BasicState badLeaf = b.basic(0);
		// Rule 0 calls Rule 1, then matches atom (NOT tail call)
		RuleTransition callFromR0 = call(r0, r1, 0, afterCall0);
		atom(afterCall0, r0.stopState, 1);
		// Add derived RuleStopState return edge r1.stopState -> afterCall0 (non-tail caller!)
		eps(r1.stopState, afterCall0);
		// Rule 1 calls Rule 1 recursively; raw follow reaches r1.stopState via cycle (tail!),
		// while optimized follow reaches badLeaf (not tail!)
		RuleTransition callFromR1 = call(r1, r1, 0, afterCall1);
		eps(afterCall1, cycA);
		eps(cycA, cycB);
		eps(cycB, cycA);
		eps(cycB, r1.stopState);
		afterCall1.addOptimizedTransition(new EpsilonTransition(badLeaf));
		atom(badLeaf, r1.stopState, 2);

		ATN atn = b.buildRaw();
		// Reverse BFS MUST NOT traverse through r1.stopState into afterCall0!
		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(atn);
		assertFalse(callFromR0.tailCall);
		assertFalse(callFromR0.optimizedTailCall);
		assertTrue("Must stop at RuleStopState and ignore derived return edge", callFromR1.tailCall);
		assertFalse("Optimized path diverges to non-epsilon badLeaf", callFromR1.optimizedTailCall);

		// 2. Adversarial deep epsilon-chain triggering stepBudget -> reverse BFS in linear time
		int chainLen = 2_000;
		AtnBuilder dos = AtnBuilder.parser(2);
		RuleStartState dr0 = dos.rule(0);
		BasicState[] chain = new BasicState[chainLen];
		for (int i = 0; i < chainLen; i++) {
			chain[i] = dos.basic(0);
		}
		for (int i = 0; i < chainLen - 1; i++) {
			eps(chain[i], chain[i + 1]);
		}
		eps(chain[chainLen - 1], dr0.stopState);
		// Attach 100 RuleTransitions all following into chain[0..99] -> naive DFS would take ~200,000 steps > 2*2000
		RuleTransition[] rts = new RuleTransition[100];
		for (int i = 0; i < rts.length; i++) {
			rts[i] = call(dr0, dr0, 0, chain[i]);
		}
		long t0 = System.nanoTime();
		ATNDeserializationOptimizer.identifyTailCalls(dos.buildRaw());
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		assertTrue("Expected fast reverse-BFS completion, took " + elapsedMs + " ms", elapsedMs < 2_000L);
		for (RuleTransition rt : rts) {
			assertTrue(rt.tailCall && rt.optimizedTailCall);
		}

		// 3. Detached state with negative stateNumber: reachable throws IAE, unreachable does NOT
		AtnBuilder det = AtnBuilder.parser(2);
		RuleStartState dStart = det.rule(0);
		BasicState reachableFollow = det.basic(0);
		BasicState badDetached = new BasicState();
		badDetached.stateNumber = -1;
		eps(reachableFollow, badDetached);
		call(dStart, dStart, 0, reachableFollow);
		assertThrows(IllegalArgumentException.class,
			() -> ATNDeserializationColdSupport.identifyTailCallsReverseBfs(det.buildRaw()));

		AtnBuilder unreachDet = AtnBuilder.parser(2);
		RuleStartState uStart = unreachDet.rule(0);
		BasicState uDead = unreachDet.basic(0);
		BasicState unreachBad = new BasicState();
		unreachBad.stateNumber = -1;
		eps(uDead, unreachBad);
		RuleTransition uCall = call(uStart, uStart, 0, uStart.stopState);
		ATNDeserializationColdSupport.identifyTailCallsReverseBfs(unreachDet.buildRaw());
		assertTrue("Unreachable detached negative state must not throw", uCall.tailCall && uCall.optimizedTailCall);

		// 4. High-fanout DecisionState tail-call DoS: 50,000 RuleTransitions -> 50,000-edge BasicBlockStartState
		//    -> AtomTransition through default new ATNDeserializer() (verifyATN=true, optimize=true) in < 2s
		AtnBuilder fan = AtnBuilder.parser(2);
		RuleStartState fr0 = fan.rule(0);
		RuleStartState fr1 = fan.rule(1);
		atom(fr1, fr1.stopState, 1);
		BasicBlockStartState callerHub = fan.block(0);
		BasicBlockStartState fHub = fan.block(0);
		BasicState fMid = fan.basic(0);
		eps(fr0, callerHub);
		eps(callerHub.endState, fr0.stopState);
		atom(fMid, fr0.stopState, 1);
		eps(fHub.endState, fr0.stopState);
		for (int i = 0; i < 50_000; i++) {
			eps(fHub, fMid);
			call(callerHub, fr1, 0, fHub);
		}
		char[] fanWire = ATNSerializer.getSerializedAsChars(fan.buildRaw(), Arrays.asList("r0", "r1"));
		long tFan0 = System.nanoTime();
		ATN fanDeser = new ATNDeserializer().deserialize(fanWire);
		long fanMs = (System.nanoTime() - tFan0) / 1_000_000L;
		assertTrue("High-fanout tail-call DoS must finish linearly in < 2000 ms, took " + fanMs + " ms", fanMs < 2_000L);
		RuleTransition sampleRt = (RuleTransition) fanDeser.states.get(callerHub.stateNumber).transition(0);
		assertFalse("High-fanout follow goes to AtomTransition, not RuleStopState", sampleRt.tailCall);
		assertFalse(sampleRt.optimizedTailCall);
	}

	@Test
	public void adversarialWireSecurityAnd10000MutationFuzzSuite() {
		ATNDeserializer des = new ATNDeserializer();
		ATNSerializer ser = new ATNSerializer(buildParserAorB(), Collections.singletonList("s"));

		// Exact exception-order checks
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(new char[0]));
		assertThrows(UnsupportedOperationException.class, () -> des.deserialize(new char[] { 4 }));
		assertThrows(UnsupportedOperationException.class, () -> des.deserialize(new String(new char[] { (char) 99 })));
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(new char[] { 3 }));
		assertThrows(IllegalArgumentException.class, () -> ser.decode(new char[0]));
		assertThrows(UnsupportedOperationException.class, () -> ser.decode(new char[] { 4 }));
		assertThrows(IllegalArgumentException.class, () -> ser.decode(new char[] { 3 }));
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(new int[0]));
		assertThrows(UnsupportedOperationException.class, () -> des.deserialize(new int[] { 3 }));
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(new int[] { 4 }));
		assertThrows(NullPointerException.class, () -> des.deserialize((int[]) null));
		assertThrows(NullPointerException.class, () -> ATNDeserializer.decodeIntsEncodedAs16BitWords(null));
		assertThrows(NullPointerException.class, () -> ATNDeserializer.encodeIntsWith16BitWords(null));
		assertThrows(IllegalArgumentException.class,
			() -> ATNDeserializer.decodeIntsEncodedAs16BitWords(new char[] { 0x8000 }));
		IntegerList badNeg2 = new IntegerList(1);
		badNeg2.add(-2);
		assertThrows(UnsupportedOperationException.class,
			() -> ATNDeserializer.encodeIntsWith16BitWords(badNeg2));
		IntegerList badMaxInt = new IntegerList(1);
		badMaxInt.add(Integer.MAX_VALUE);
		assertThrows(UnsupportedOperationException.class,
			() -> ATNDeserializer.encodeIntsWith16BitWords(badMaxInt));

		// ATNSerializer.decode rejects BASE_SERIALIZED_UUID (UOE) and never mutates caller array on legacy v3
		IntegerList baseUuidWire = new IntegerList(16);
		baseUuidWire.add(ATNDeserializer.SERIALIZED_VERSION);
		ATNSerializer.serializeUUID(baseUuidWire,
			(java.util.UUID) ReflectTestSupport.getStaticField(ATNDeserializer.class, "BASE_SERIALIZED_UUID"));
		baseUuidWire.add(ATNType.PARSER.ordinal());
		baseUuidWire.add(1);
		baseUuidWire.add(0);
		for (int i = 1; i < baseUuidWire.size(); i++) {
			baseUuidWire.set(i, (baseUuidWire.get(i) + 2) & 0xFFFF);
		}
		assertThrows(UnsupportedOperationException.class, () -> ser.decode(Utils.toCharArray(baseUuidWire)));

		char[] legacyNoMut = ATNSerializer.getSerializedAsChars(buildParserAorB(), Collections.singletonList("s"));
		char[] legacySnap = legacyNoMut.clone();
		assertTrue(ser.decode(legacyNoMut).contains("max type"));
		assertArrayEquals("ATNSerializer.decode must not mutate caller array on legacy v3", legacySnap, legacyNoMut);

		// Legacy v3 SMP inverted & negative set intervals rejected cleanly
		IntegerList badLegacySmp = new IntegerList(32);
		badLegacySmp.add(ATNDeserializer.SERIALIZED_VERSION);
		ATNSerializer.serializeUUID(badLegacySmp, ATNDeserializer.SERIALIZED_UUID);
		badLegacySmp.add(ATNType.LEXER.ordinal());
		badLegacySmp.add(1); // maxTokenType
		badLegacySmp.add(0); // nstates
		badLegacySmp.add(0); // nonGreedy
		badLegacySmp.add(0); // sll
		badLegacySmp.add(0); // precedence
		badLegacySmp.add(0); // nrules
		badLegacySmp.add(0); // nmodes
		badLegacySmp.add(0); // nbmpSets
		badLegacySmp.add(1); // nsmpSets
		badLegacySmp.add(1); // nintervals
		badLegacySmp.add(0); // containsEof
		badLegacySmp.add(100_000 & 0xFFFF);
		badLegacySmp.add(100_000 >>> 16);
		badLegacySmp.add(70_000 & 0xFFFF);
		badLegacySmp.add(70_000 >>> 16);
		badLegacySmp.add(0); // nedges
		badLegacySmp.add(0); // ndecisions
		badLegacySmp.add(0); // nlexerActions
		IntegerList badLegacySmpNeg = new IntegerList(badLegacySmp);
		badLegacySmpNeg.set(badLegacySmpNeg.size() - 7, (-5) & 0xFFFF);
		badLegacySmpNeg.set(badLegacySmpNeg.size() - 6, (-5) >>> 16);
		for (int i = 1; i < badLegacySmp.size(); i++) {
			badLegacySmp.set(i, (badLegacySmp.get(i) + 2) & 0xFFFF);
			badLegacySmpNeg.set(i, (badLegacySmpNeg.get(i) + 2) & 0xFFFF);
		}
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(Utils.toCharArray(badLegacySmp)));
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(Utils.toCharArray(badLegacySmpNeg)));

		// Crafted varint32 header + adversarial counts (OOM / int-overflow / trailing garbage)
		IntegerList v32Hdr = new IntegerList();
		v32Hdr.add(3);
		ATNSerializer.serializeUUID(v32Hdr, ATNDeserializer.ADDED_VARINT32_ENCODING);
		for (int i = 1; i < 9; i++) {
			v32Hdr.set(i, (v32Hdr.get(i) + 2) & 0xFFFF);
		}
		ATNVarint32Serializer.writeNonNegativeVarint32(v32Hdr, ATNType.PARSER.ordinal());
		ATNVarint32Serializer.writeNonNegativeVarint32(v32Hdr, 1);
		ATNVarint32Serializer.writeNonNegativeVarint32(v32Hdr, 1_000_000_000); // nstates DoS
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(Utils.toCharArray(v32Hdr)));

		// Trailing garbage on valid varint32 payload rejected by both deserialize and decode
		AtnBuilder bigP = AtnBuilder.parser(70_000);
		RuleStartState bpr = bigP.rule(0);
		atom(bpr, bpr.stopState, 1);
		char[] validVarint = ATNSerializer.getSerializedAsChars(bigP.buildRaw(), Collections.singletonList("s"));
		char[] withTrailing = Arrays.copyOf(validVarint, validVarint.length + 1);
		withTrailing[validVarint.length] = 0x0002;
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(withTrailing));
		assertThrows(IllegalArgumentException.class, () -> ser.decode(withTrailing));

		// ATN v4 adversarial payloads: nstates=1e9, nedges=357_913_942 (int*6 overflow), nlexerActions=715_827_883, inverted set
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(new int[] { 4, 1, 1, 1_000_000_000 }));
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(new int[] { 4, 1, 1, 0, 0, 0, 0, 0, 0, 357_913_942 }));
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(new int[] { 4, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 715_827_883 }));
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(new int[] { 4, 1, 1, 0, 0, 0, 0, 0, 1, 1, 0, 5, 2 })); // inverted [5..2]

		// Self-cyclic LoopEndState, duplicate decision, duplicate RuleStopState, out-of-range lexer ActionTransition
		AtnBuilder cycLoop = AtnBuilder.parser(2);
		RuleStartState cl0 = cycLoop.rule(0);
		LoopEndState le = cycLoop.add(new LoopEndState(), 0);
		le.loopBackState = le; // invalid: not Plus/StarLoopbackState
		eps(cl0, cl0.stopState);
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(ATNSerializer.getSerializedAsChars(cycLoop.buildRaw(), Collections.singletonList("s"))));

		AtnBuilder dupDec = AtnBuilder.parser(2);
		RuleStartState dd0 = dupDec.rule(0);
		BasicBlockStartState dblk = dupDec.block(0);
		eps(dd0, dblk);
		atom(dblk, dblk.endState, 1);
		eps(dblk.endState, dd0.stopState);
		dupDec.atn.decisionToState.add(dblk); // duplicate!
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(ATNSerializer.getSerializedAsChars(dupDec.buildRaw(), Collections.singletonList("s"))));

		AtnBuilder dupStop = AtnBuilder.parser(2);
		RuleStartState ds0 = dupStop.rule(0);
		dupStop.add(new RuleStopState(), 0); // second RuleStopState for rule 0!
		atom(ds0, ds0.stopState, 1);
		assertThrows(IllegalArgumentException.class,
			() -> des.deserialize(ATNSerializer.getSerializedAsChars(dupStop.buildRaw(), Collections.singletonList("s"))));

		// 24-bit alt ceiling (MAX_DECISION_TRANSITIONS) enforced by both verifyATN (ISE) and freezeAndFinalize (IAE)
		ATN wideDecAtn = new ATN(ATNType.PARSER, 2);
		BlockStartState wideDec = new BlockStartState() {
			@Override
			public int getStateType() {
				return BLOCK_START;
			}

			@Override
			public int getNumberOfTransitions() {
				return ATNDeserializationOptimizer.MAX_DECISION_TRANSITIONS + 1;
			}
		};
		wideDec.decision = 0;
		wideDec.endState = new BlockEndState();
		wideDec.endState.startState = wideDec;
		wideDecAtn.addState(wideDec);
		wideDecAtn.addState(wideDec.endState);
		wideDecAtn.decisionToState.add(wideDec);
		assertThrows(IllegalStateException.class, () -> des.verifyATN(wideDecAtn));
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializationOptimizer.freezeAndFinalize(wideDecAtn));

		AtnBuilder badLexAct = AtnBuilder.lexer(127);
		TokensStartState blTs = badLexAct.mode("DEFAULT_MODE");
		RuleStartState blR0 = badLexAct.lexerRule(0, 1);
		BasicState blMid = badLexAct.basic(0);
		eps(blTs, blR0);
		atom(blR0, blMid, 'a');
		action(blMid, blR0.stopState, 0, 5, false); // out of range: lexerActions.length == 0!
		assertThrows(IllegalStateException.class,
			() -> new ATNDeserializer(opts(true, false, false))
				.deserialize(ATNSerializer.getSerializedAsChars(badLexAct.buildRaw(), Collections.singletonList("A"))));

		// Duplicate precedence StarLoopEntryState rejected
		AtnBuilder dupPrec = AtnBuilder.parser(2);
		RuleStartState dpr = dupPrec.precRule(0);
		StarLoopEntryState s1 = dupPrec.starLoop(0);
		StarLoopEntryState s2 = dupPrec.starLoop(0);
		eps(dpr, s1);
		eps(s1.transition(1).target, dpr.stopState);
		eps(s2.transition(1).target, dpr.stopState);
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(dupPrec.buildRaw()));

		// Quadratic precedence BitSet heap-amplification DoS & maxState == Integer.MAX_VALUE cap
		AtnBuilder precAmp = AtnBuilder.parser(2);
		BasicState hiTarget = new BasicState();
		hiTarget.stateNumber = 100_000_000;
		for (int r = 0; r < 2; r++) {
			RuleStartState pr = precAmp.precRule(r);
			StarLoopEntryState sl = precAmp.starLoop(r);
			eps(pr, sl);
			eps(sl.transition(1).target, pr.stopState);
			eps(pr.stopState, hiTarget); // 2 rules * (100_000_000 >>> 6 + 1) > MAX_PRECEDENCE_LOOPBACK_WORDS (2M)
		}
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(precAmp.buildRaw()));

		AtnBuilder precMaxInt = AtnBuilder.parser(2);
		RuleStartState pmr = precMaxInt.precRule(0);
		StarLoopEntryState pmsl = precMaxInt.starLoop(0);
		eps(pmr, pmsl);
		eps(pmsl.transition(1).target, pmr.stopState);
		BasicState maxIntTarget = new BasicState();
		maxIntTarget.stateNumber = Integer.MAX_VALUE;
		eps(pmr.stopState, maxIntTarget);
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(precMaxInt.buildRaw()));

		// Missing stop state & maxTokenType overflow with generateRuleBypassTransitions=true, verifyATN=false
		ATN noStop = buildParserAorB();
		noStop.ruleToStopState[0] = null;
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializationOptimizer.generateRuleBypassTransitions(noStop));
		AtnBuilder maxByp = AtnBuilder.parser(Integer.MAX_VALUE);
		RuleStartState mbr = maxByp.rule(0);
		atom(mbr, mbr.stopState, 1);
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializationOptimizer.generateRuleBypassTransitions(maxByp.buildRaw()));

		// 10,000 deterministic seeded mutations across default ATNDeserializer (verifyATN=true, optimize=true)
		// with rich multi-section parser & lexer seeds across legacy v3, varint32 v3, ATN v4, and decode()
		AtnBuilder richParser = AtnBuilder.parser(5);
		RuleStartState rp0 = richParser.precRule(0);
		StarLoopEntryState rpsl = richParser.starLoop(0);
		BasicBlockStartState rpBlk = richParser.block(0);
		rpBlk.nonGreedy = true;
		eps(rp0, rpBlk);
		set(rpBlk, rpBlk.endState, IntervalSet.of(1, 3));
		eps(rpBlk.endState, rpsl);
		atom(rpsl.transition(0).target, rpsl.loopBackState, 4);
		eps(rpsl.transition(1).target, rp0.stopState);
		char[] legacyParserSeed = ATNSerializer.getSerializedAsChars(richParser.buildRaw(), Collections.singletonList("expr"));

		AtnBuilder richLexer = AtnBuilder.lexer(0x10FFFF);
		TokensStartState rlTs = richLexer.mode("DEFAULT_MODE");
		RuleStartState rlR0 = richLexer.lexerRule(0, 1);
		BasicState rlMid = richLexer.basic(0);
		eps(rlTs, rlR0);
		set(rlR0, rlMid, IntervalSet.of('a', 'z').or(IntervalSet.of(0x1F600, 0x1F602)));
		action(rlMid, rlR0.stopState, 0, 0, false);
		richLexer.lexerActions(new LexerTypeAction(1), LexerSkipAction.INSTANCE);
		char[] varintLexerSeed = ATNSerializer.getSerializedAsChars(richLexer.buildRaw(), Collections.singletonList("ID"));

		int[] v4Seed = new int[] {
			4, 0, 2, 4, 6, -1, 2, 0, 7, 0, 1, 0, 0, 0, 1, 1, 1, 1, 0, 1, 1, 0, 'a', 'z',
			3, 0, 1, 1, 0, 0, 0, 1, 3, 7, 0, 0, 0, 3, 2, 6, 0, 0, 0, 1, 0, 1, 6, -1, -1
		};
		Random rng = new Random(0x5EED4132L);
		for (int iter = 0; iter < 10_000; iter++) {
			int mode = iter & 3;
			try {
				if (mode == 0) {
					des.deserialize(mutateChars(legacyParserSeed, rng));
				}
				else if (mode == 1) {
					des.deserialize(mutateChars((iter & 4) == 0 ? varintLexerSeed : validVarint, rng));
				}
				else if (mode == 2) {
					des.deserialize(mutateInts(v4Seed, rng));
				}
				else {
					ser.decode(mutateChars((iter & 4) == 0 ? legacyParserSeed : varintLexerSeed, rng));
				}
			}
			catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException expected) {
				// Expected deterministic rejection
			}
		}
	}

	private static char[] mutateChars(char[] base, Random rng) {
		int action = rng.nextInt(5);
		if (action == 0) {
			return Arrays.copyOf(base, rng.nextInt(base.length + 1));
		}
		char[] out = base.clone();
		int idx = 9 + rng.nextInt(Math.max(1, out.length - 9));
		if (idx < out.length) {
			if (action == 1) {
				out[idx] = 0;
			}
			else if (action == 2) {
				out[idx] = (char) (0xFFFE + rng.nextInt(2));
			}
			else if (action == 3) {
				out[idx] = (char) rng.nextInt(65536);
			}
			else {
				out[rng.nextInt(out.length)] ^= (char) (1 << rng.nextInt(16));
			}
		}
		return out;
	}

	private static int[] mutateInts(int[] base, Random rng) {
		if (rng.nextInt(4) == 0) {
			return Arrays.copyOf(base, rng.nextInt(base.length + 1));
		}
		int[] out = base.clone();
		int idx = rng.nextInt(out.length);
		int kind = rng.nextInt(4);
		if (kind == 0) {
			out[idx] = -rng.nextInt(100);
		}
		else if (kind == 1) {
			out[idx] = Integer.MAX_VALUE - rng.nextInt(4);
		}
		else if (kind == 2) {
			out[idx] = Integer.MIN_VALUE;
		}
		else {
			out[idx] = rng.nextInt(1000);
		}
		return out;
	}

	/** Child-JVM entry point used by {@link #legacyV3LoadsZeroColdClassesAndZeroSwitchMaps()}. */
	public static void main(String[] args) {
		ATN parser = buildParserAPlus();
		char[] pWire = ATNSerializer.getSerializedAsChars(parser, Collections.singletonList("s"));
		new ATNDeserializer().deserialize(pWire);
		new ATNSerializer(parser, Collections.singletonList("s")).decode(pWire);

		AtnBuilder lb = AtnBuilder.lexer(127);
		TokensStartState ts = lb.mode("DEFAULT_MODE");
		RuleStartState r0 = lb.lexerRule(0, 1);
		BasicState mid = lb.basic(0);
		eps(ts, r0);
		atom(r0, mid, 'a');
		action(mid, r0.stopState, 0, 0, false);
		lb.lexerActions(LexerSkipAction.INSTANCE, new LexerTypeAction(1), new LexerChannelAction(1));
		ATN lex = lb.buildRaw();
		char[] lWire = ATNSerializer.getSerializedAsChars(lex, Collections.singletonList("A"));
		new ATNDeserializer().deserialize(lWire);
		new ATNSerializer(lex, Collections.singletonList("A")).decode(lWire);
	}

	@Test
	public void legacyV3LoadsZeroColdClassesAndZeroSwitchMaps() throws Exception {
		String javaBin = System.getProperty("java.home") + "/bin/java";
		String cp = System.getProperty("java.class.path");
		ProcessBuilder pb = new ProcessBuilder(
			javaBin, "-verbose:class", "-cp", cp, TestATNLargeScaleSoundnessAndSecurity.class.getName());
		pb.redirectErrorStream(true);
		Process proc = pb.start();
		StringBuilder out = new StringBuilder();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				out.append(line).append('\n');
			}
		}
		int exit = proc.waitFor();
		String log = out.toString();
		assertEquals("Child JVM failed:\n" + log, 0, exit);
		assertTrue("Expected ATNDeserializer load in -verbose:class output", log.contains("ATNDeserializer"));
		for (String forbidden : new String[] {
			"ATNDeserializationColdSupport",
			"ATNVarint32Deserializer",
			"ATNVarint32Serializer",
			"ATNv4Deserializer",
			"ATNDeserializer$3",
			"ATNSerializer$3"
		}) {
			assertFalse("Cold or removed class must NOT load on legacy v3: " + forbidden, log.contains(forbidden));
		}
	}
}
