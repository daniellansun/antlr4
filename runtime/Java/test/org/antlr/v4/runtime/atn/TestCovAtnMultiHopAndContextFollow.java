/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;
import java.util.IdentityHashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive branch, soundness, and boundary coverage suite for
 * {@link MultiHopContextGuard} and {@link ContextFollowAnalyzer}, covering
 * caller-index growth, tail-call skip limits, cyclic contexts, multi-hop
 * pass/danger/safe closure, {@code tryBuildForFlatConflict} disqualifications,
 * predicate-bearing Under analysis, and {@code DecisionTable} guard tables.
 */
public class TestCovAtnMultiHopAndContextFollow {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;

	private static void freezeAtn(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		ATNDeserializationOptimizer.optimize(atn);
	}

	/**
	 * Builds a parser ATN where rule 0 ({@code r0}) has a greedy decision
	 * {@code d0}: alt 1 consumes {@code TOK_A}, alt 2 exits to stop.
	 * Callers span 20 rules (exercising {@code CallerIndex}, {@code ruleQueue},
	 * and {@code rawKeys} array doubling past 16):
	 * <ul>
	 *   <li>Safe callers follow {@code r0} with {@code TOK_B} (no {@code TOK_A}),</li>
	 *   <li>Danger callers follow {@code r0} with {@code TOK_A},</li>
	 *   <li>Pass callers pass straight to their stop state (building a 19-hop pass chain + 1 safe root caller).</li>
	 * </ul>
	 */
	private static ATN buildDeepMultiHopAtn(boolean includePred) {
		int numRules = 22;
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState[] rules = new RuleStartState[numRules];
		for (int i = 0; i < numRules; i++) {
			rules[i] = b.rule(i);
		}
		// Rule 0: decision d0 (alt 1: TOK_A; alt 2: epsilon -> stop)
		BasicBlockStartState d0 = b.block(0);
		BasicState alt1 = b.basic(0);
		BasicState alt2 = b.basic(0);
		ATNTestHelpers.eps(rules[0], d0);
		ATNTestHelpers.eps(d0, alt1);
		ATNTestHelpers.eps(d0, alt2);
		ATNTestHelpers.atom(alt1, d0.endState, TOK_A);
		ATNTestHelpers.eps(alt2, d0.endState);
		ATNTestHelpers.eps(d0.endState, rules[0].stopState);

		// Chain of 18 pass rules: rule i (i=1..18) calls rule i-1 and passes straight to stop
		for (int i = 1; i <= 18; i++) {
			BasicState call = b.basic(i);
			BasicState fol = b.basic(i);
			ATNTestHelpers.eps(rules[i], call);
			call.addTransition(new RuleTransition(rules[i - 1], rules[i - 1].ruleIndex, 0, fol));
			ATNTestHelpers.eps(rules[i - 1].stopState, fol);
			if (includePred && i == 1) {
				// Optional predicate branch on rule 1 to trigger hasPred == true in ContextFollowAnalyzer
				BasicState predEnd = b.basic(i);
				fol.addTransition(new PredicateTransition(predEnd, i, 0, false));
				ATNTestHelpers.atom(predEnd, rules[i].stopState, TOK_D);
			}
			ATNTestHelpers.eps(fol, rules[i].stopState);
		}
		// Rule 19: safe caller calling rule 18 followed by TOK_B (blocks pass & avoids TOK_A)
		BasicState safeCall = b.basic(19);
		BasicState safeFol = b.basic(19);
		ATNTestHelpers.eps(rules[19], safeCall);
		safeCall.addTransition(new RuleTransition(rules[18], 18, 0, safeFol));
		ATNTestHelpers.eps(rules[18].stopState, safeFol);
		ATNTestHelpers.atom(safeFol, rules[19].stopState, TOK_B);

		// Rule 20: danger caller calling rule 0 followed by TOK_A
		BasicState dangerCall = b.basic(20);
		BasicState dangerFol = b.basic(20);
		ATNTestHelpers.eps(rules[20], dangerCall);
		dangerCall.addTransition(new RuleTransition(rules[0], 0, 0, dangerFol));
		ATNTestHelpers.eps(rules[0].stopState, dangerFol);
		ATNTestHelpers.atom(dangerFol, rules[20].stopState, TOK_A);

		// Rule 21: 18 direct safe callers of rule 0 (forces CallerIndex & rawKeys doubling > 16!)
		BasicBlockStartState fanBlock = b.block(21);
		ATNTestHelpers.eps(rules[21], fanBlock);
		for (int k = 0; k < 18; k++) {
			BasicState c = b.basic(21);
			BasicState f = b.basic(21);
			ATNTestHelpers.eps(fanBlock, c);
			c.addTransition(new RuleTransition(rules[0], 0, 0, f));
			ATNTestHelpers.eps(rules[0].stopState, f);
			ATNTestHelpers.atom(f, fanBlock.endState, TOK_C);
		}
		ATNTestHelpers.eps(fanBlock.endState, rules[21].stopState);

		ATN atn = b.build();
		freezeAtn(atn);
		return atn;
	}

	private static DFAState configState(DFA dfa, ATNConfig... configs) {
		ATNConfigSet set = new ATNConfigSet();
		for (ATNConfig c : configs) {
			set.add(c);
		}
		return new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), set.clone(true));
	}

	@Test
	public void testMultiHopGuardEvalTailSkipsMaxHopsCyclesAndBuildPaths() {
		ATN atn = buildDeepMultiHopAtn(false);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		StaticLL1Analyzer analyzer = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex callers =
			new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);

		// Invalid ruleIdx -> null
		assertNull(MultiHopContextGuard.buildFromExitBits(summary, analyzer, callers, -1, 1, new long[summary.wordStride], false));
		assertNull(MultiHopContextGuard.buildFromExitBits(summary, analyzer, callers, 999, 1, new long[summary.wordStride], false));

		// Build for TOK_A on rule 0: safe callers (TOK_B/TOK_C) + danger caller (TOK_A) + 18-hop pass chain!
		MultiHopContextGuard guard = MultiHopContextGuard.buildForToken(summary, analyzer, callers, 0, 1, TOK_A);
		assertNotNull(guard);
		// Build for Token.EOF (rootDanger = true)
		MultiHopContextGuard eofGuard = MultiHopContextGuard.buildForToken(summary, analyzer, callers, 0, 1, Token.EOF);
		assertNotNull(eofGuard);
		// Build when exitBits matches EVERY caller's follow (TOK_A | TOK_B | TOK_C) -> anySafe == false -> null!
		long[] allDanger = new long[summary.wordStride];
		allDanger[0] = (1L << TOK_A) | (1L << TOK_B) | (1L << TOK_C);
		assertNull(MultiHopContextGuard.buildFromExitBits(summary, analyzer, callers, 0, 1, allDanger, false));

		// Locate invoking states: direct safe caller in rule 21, danger caller in rule 20, pass callers in rules 1..18, safe caller in rule 19
		int safeInvRule19 = -1;
		int dangerInvRule20 = -1;
		int[] passInv = new int[19]; // passInv[i] = invoking state in rule i (1..18)
		Arrays.fill(passInv, -1);
		for (ATNState st : summary.statesSnapshot) {
			if (st != null && st.getNumberOfTransitions() == 1 && st.transition(0) instanceof RuleTransition) {
				if (st.ruleIndex == 19) safeInvRule19 = st.stateNumber;
				else if (st.ruleIndex == 20) dangerInvRule20 = st.stateNumber;
				else if (st.ruleIndex >= 1 && st.ruleIndex <= 18) passInv[st.ruleIndex] = st.stateNumber;
			}
		}
		assertTrue(safeInvRule19 >= 0 && dangerInvRule20 >= 0 && passInv[1] >= 0 && passInv[18] >= 0);

		CommonTokenStream ts = TestF20FlatParserDfaTable.tokensOf(TOK_A);
		Parser p = TestF20FlatParserDfaTable.dummyParser(atn, ts);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		int[] retTable = InvokingReturnStateSupport.buildInvokingReturnStates(atn);

		// Build synthetic retTable where passInv[1] is NOT tail-call (positive), and a synthetic tail-call slot is negative
		int[] customRet = Arrays.copyOf(retTable, retTable.length);
		int tailInv = passInv[1];
		customRet[tailInv] = -10; // negative -> optimized tail call!
		customRet[safeInvRule19] = 10; // positive -> non-tail safe caller
		customRet[dangerInvRule20] = 10;
		for (int i = 2; i <= 18; i++) customRet[passInv[i]] = 10;

		// 1. Safe caller -> returns localAlt (1); danger caller -> INVALID_ALT_NUMBER; root/empty -> INVALID_ALT_NUMBER
		ParserRuleContext root = ParserRuleContext.emptyContext();
		ParserRuleContext safeCtx = new ParserRuleContext(root, safeInvRule19);
		ParserRuleContext dangerCtx = new ParserRuleContext(root, dangerInvRule20);
		assertEquals(1, guard.eval(sim, customRet, safeCtx));
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, dangerCtx));
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, root));

		// 2. tail_call_preserves_sll == false -> INVALID_ALT_NUMBER
		sim.tail_call_preserves_sll = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, safeCtx));
		sim.tail_call_preserves_sll = true;

		// 3. Out-of-bounds invState & Integer.MIN_VALUE retTable entry
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, new ParserRuleContext(root, 99999)));
		int minSlot = 0;
		int savedMin = customRet[minSlot];
		customRet[minSlot] = Integer.MIN_VALUE;
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, new ParserRuleContext(root, minSlot)));
		customRet[minSlot] = savedMin;

		// 4. Tail-call skipping: optimize_tail_calls=true skips tailInv straight to safeCtx -> returns 1!
		//    optimize_tail_calls=false climbs tailInv as FLAG_PASS -> reaches safeCtx -> returns 1!
		ParserRuleContext tailOverSafe = new ParserRuleContext(safeCtx, tailInv);
		sim.optimize_tail_calls = true;
		assertEquals(1, guard.eval(sim, customRet, tailOverSafe));
		sim.optimize_tail_calls = false;
		assertEquals(1, guard.eval(sim, customRet, tailOverSafe));
		sim.optimize_tail_calls = true;

		// 5. Cyclic tail-call context hits ++tailSkips > MAX_TAIL_SKIPS -> safely returns INVALID_ALT_NUMBER!
		ParserRuleContext cyclicTail = new ParserRuleContext(root, tailInv);
		cyclicTail.parent = cyclicTail;
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, cyclicTail));

		// 6. 18 non-tail PASS frames above safeCtx exceeds MAX_GUARD_HOPS (16) -> defers (INVALID_ALT_NUMBER);
		//    3 PASS frames above safeCtx succeeds -> returns 1!
		ParserRuleContext chain = safeCtx;
		for (int i = 18; i >= 2; i--) {
			chain = new ParserRuleContext(chain, passInv[i]);
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(sim, customRet, chain));
		ParserRuleContext shortPass = new ParserRuleContext(new ParserRuleContext(safeCtx, passInv[18]), passInv[17]);
		assertEquals(1, guard.eval(sim, customRet, shortPass));
	}

	@Test
	public void testTryBuildForFlatConflictAllSoundnessDisqualificationsAndSuccess() {
		ATN atn = buildDeepMultiHopAtn(false);
		ATNStaticSummary summary = atn.getStaticSummary();
		StaticLL1Analyzer analyzer = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex callers =
			new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);
		DFA dfa = atn.decisionToDFA[0];
		ATNState sRule0 = atn.ruleToStartState[0];
		ATNState sAtomA = null;
		for (ATNState st : atn.states) {
			if (st != null && st.ruleIndex == 0 && st.getNumberOfTransitions() == 1
					&& st.transition(0) instanceof AtomTransition
					&& ((AtomTransition) st.transition(0)).label == TOK_A) {
				sAtomA = st;
				break;
			}
		}
		assertNotNull(sAtomA);

		PredictionContext localCtx = PredictionContext.EMPTY_LOCAL;
		PredictionContext outerCtx = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 0);
		ATNConfig localAlt1 = ATNConfig.create(sAtomA, 1, localCtx);
		ATNConfig localAlt2 = ATNConfig.create(sAtomA, 2, localCtx);
		ATNConfig outerAlt2 = ATNConfig.create(sRule0, 2, outerCtx);
		outerAlt2.setOuterContextDepth(1);
		ATNConfig predAlt1 = ATNConfig.create(sAtomA, 1, localCtx, new SemanticContext.Predicate(0, 0, false));
		ATNConfig hugeAlt = ATNConfig.create(sAtomA, FlatParserDfaTable.MAX_DIRECT_ALT + 1, localCtx);

		// Reusable minimal 2-non-terminal DFA graph: s1 (start) --TOK_B--> s2 --TOK_A--> target
		DFAState s1 = configState(dfa, localAlt1, localAlt2);
		DFAState s2 = configState(dfa, localAlt1, outerAlt2);
		DFAState validTarget = configState(dfa, localAlt1, outerAlt2);
		validTarget.setAcceptState(new AcceptStateInfo(1));

		DFAState[] nonTerms = new DFAState[] { null, s1, s2 };
		IdentityHashMap<DFAState, Integer> idMap = new IdentityHashMap<DFAState, Integer>();
		idMap.put(s1, 1);
		idMap.put(s2, 2);
		int[] bounds = new int[] { 0, 0, 1, 2 };
		int[] syms = new int[] { TOK_B, TOK_A };
		DFAState[] targets = new DFAState[] { s2, validTarget };

		// 1. Rejects null/mutable/empty/sempred/multi-local/no-local/huge-alt/no-competing configs
		DFAState mutableTarget = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, mutableTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState emptyTarget = configState(dfa);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, emptyTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState predTarget = configState(dfa, predAlt1, outerAlt2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, predTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState twoLocalTarget = configState(dfa, localAlt1, localAlt2, outerAlt2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, twoLocalTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState onlyOuterTarget = configState(dfa, outerAlt2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, onlyOuterTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState hugeAltTarget = configState(dfa, hugeAlt, outerAlt2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, hugeAltTarget, nonTerms, 2, idMap, bounds, syms, targets));
		DFAState onlyLocalTarget = configState(dfa, localAlt1);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, onlyLocalTarget, nonTerms, 2, idMap, bounds, syms, targets));

		// 2. bqTail == 0 (no edge targets validTarget) -> null
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget, nonTerms, 2, idMap,
			new int[] { 0, 0, 1, 1 }, new int[] { TOK_B }, new DFAState[] { s2 }));

		// 3. !canReachD[1] (s2 -> target, but s1 does NOT reach s2) -> null
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget, nonTerms, 2, idMap,
			new int[] { 0, 0, 0, 1 }, new int[] { TOK_A }, new DFAState[] { validTarget }));

		// 4. j == k disqualification: s2 has competing local alt 2 matching TOK_A on edge into target -> null!
		DFAState s2Disq = configState(dfa, localAlt1, localAlt2, outerAlt2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget,
			new DFAState[] { null, s1, s2Disq }, 2, idMap, bounds, syms, targets));

		// 5. Valid k == 2 guard where s1 has localAlt2 matching TOK_A (exit step at s2!) -> builds guard!
		DFAState s1MatchA = configState(dfa, localAlt1, localAlt2);
		idMap.clear(); idMap.put(s1MatchA, 1); idMap.put(s2, 2);
		MultiHopContextGuard gOk = MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget,
			new DFAState[] { null, s1MatchA, s2 }, 2, idMap, bounds, new int[] { TOK_A, TOK_A }, targets);
		assertNotNull(gOk);
		assertEquals(1, gOk.localAlt);

		// 6. Token.EOF on exit step sets rootDanger=true; invalid token 0 returns null!
		MultiHopContextGuard gEof = MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget,
			new DFAState[] { null, s1MatchA, s2 }, 2, idMap, bounds, new int[] { TOK_A, Token.EOF }, targets);
		assertNotNull(gEof);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget,
			new DFAState[] { null, s1MatchA, s2 }, 2, idMap, bounds, new int[] { TOK_A, Token.INVALID_TYPE }, targets));

		// 7. anyExitToken == false (s1 has no outer competing & doesn't match TOK_B into s2) -> null
		DFAState s1NoOuter = configState(dfa, localAlt1);
		idMap.clear(); idMap.put(s1NoOuter, 1); idMap.put(s2, 2);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(summary, analyzer, callers, 0, validTarget,
			new DFAState[] { null, s1NoOuter, s2 }, 2, idMap, bounds, new int[] { TOK_B, TOK_A }, targets));
	}

	@Test
	public void testContextFollowAnalyzerProbePredicateUnderAndDecisionTableGuards() {
		// 1. Predicate-bearing ATN exercises hasPred == true -> computeFirstUnderAll + probe guards
		ATN atn = buildDeepMultiHopAtn(true);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		CommonTokenStream ts = TestF20FlatParserDfaTable.tokensOf(TOK_A);
		Parser p = TestF20FlatParserDfaTable.dummyParser(atn, ts);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		ParserRuleContext root = ParserRuleContext.emptyContext();

		// probe() guard rejections: outerContext == null, predictionMode != LL, reportAmbiguities, stale summary
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, null, TOK_A));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, root, TOK_A));
		sim.setPredictionMode(PredictionMode.LL);
		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, root, TOK_A));
		sim.reportAmbiguities = false;

		// Valid probe on decision 0 lazily creates ContextFollowTable & analyzes decision 0 with predicates!
		assertEquals(1, ContextFollowAnalyzer.probe(sim, 0, root, TOK_A));
		ContextFollowAnalyzer.ContextFollowTable cft = summary.contextFollowTable;
		assertNotNull(cft);
		assertEquals(ATN.INVALID_ALT_NUMBER, cft.lookup(sim, summary, -1, root, TOK_A));
		assertEquals(ATN.INVALID_ALT_NUMBER, cft.lookup(sim, summary, 999, root, TOK_A));
		assertSame(cft.computeDecision(atn, summary, 0), cft.computeDecision(atn, summary, 0));

		// Out-of-bounds invokingState in lookup -> skipTailCallsSafe returns null -> INVALID_ALT_NUMBER
		assertEquals(ATN.INVALID_ALT_NUMBER, cft.lookup(sim, summary, 0, new ParserRuleContext(root, 99999), TOK_A));

		// 2. DecisionTable direct: count == 0 with > 4 guards (guard table growth & lookup hit/miss!)
		StaticLL1Analyzer analyzer = StaticLL1Analyzer.createForSummary(summary);
		MultiHopContextGuard.CallerIndex callers =
			new MultiHopContextGuard.CallerIndex(summary.statesSnapshot, summary.ruleCount);
		MultiHopContextGuard g = MultiHopContextGuard.buildForToken(summary, analyzer, callers, 0, 1, TOK_A);
		assertNotNull(g);
		int[] gToks = new int[] { 1, 2, 3, 4, 5 };
		MultiHopContextGuard[] gs = new MultiHopContextGuard[] { g, g, g, g, g };
		ContextFollowAnalyzer.DecisionTable dtGuardsOnly =
			new ContextFollowAnalyzer.DecisionTable(new long[0], new byte[0], 0, gToks, gs, 5);
		assertEquals(ATN.INVALID_ALT_NUMBER, dtGuardsOnly.get(0, 1));
		assertSame(g, dtGuardsOnly.getMultiHopGuard(1));
		assertSame(g, dtGuardsOnly.getMultiHopGuard(5));
		assertNull(dtGuardsOnly.getMultiHopGuard(99));

		// 3. computeLocalAltSets with AbstractPredicateTransition, RuleTransition (nullable callee), and non-epsilon transition
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		RuleStartState rNullable = b.rule(1);
		ATNTestHelpers.eps(rNullable, rNullable.stopState); // nullable callee!
		BasicBlockStartState dec = b.block(0);
		ATNTestHelpers.eps(r0, dec);
		dec.addTransition(new PredicateTransition(dec.endState, 0, 0, false)); // alt 1: AbstractPredicateTransition
		dec.addTransition(new RuleTransition(rNullable, 1, 0, dec.endState));   // alt 2: RuleTransition to nullable callee
		ATNTestHelpers.eps(dec.endState, r0.stopState);
		// Separate decision with pure non-epsilon transitions (avoids mixed epsilon/non-epsilon stderr warning)
		BasicBlockStartState decAtom = b.block(0);
		decAtom.addTransition(new AtomTransition(decAtom.endState, TOK_B));
		decAtom.addTransition(new AtomTransition(decAtom.endState, TOK_C));
		ATN mixAtn = b.build();
		freezeAtn(mixAtn);
		ATNStaticSummary mixSum = mixAtn.getStaticSummary();
		StaticLL1Analyzer mixAn = StaticLL1Analyzer.createForSummary(mixSum);
		long[][] lo = new long[2][mixSum.wordStride], lu = new long[2][mixSum.wordStride];
		boolean[] so = new boolean[2], su = new boolean[2];
		boolean anyStop = ContextFollowAnalyzer.computeLocalAltSets(mixAn, dec, 2, mixSum.ruleCount,
			mixSum.ruleFirstOver, mixSum.nullableRules, mixSum.ruleFirstOver, mixSum.nullableRules, lo, lu, so, su);
		assertEquals(true, anyStop);
		assertEquals(true, so[0]);
		assertEquals(true, so[1]);
		long[][] lo2 = new long[2][mixSum.wordStride], lu2 = new long[2][mixSum.wordStride];
		boolean[] so2 = new boolean[2], su2 = new boolean[2];
		assertEquals(false, ContextFollowAnalyzer.computeLocalAltSets(mixAn, decAtom, 2, mixSum.ruleCount,
			mixSum.ruleFirstOver, mixSum.nullableRules, mixSum.ruleFirstOver, mixSum.nullableRules, lo2, lu2, so2, su2));

		// Stale summary epoch -> probe returns INVALID_ALT_NUMBER & uncached computeDecision(1) returns EMPTY
		atn.invalidateClosureTables();
		assertEquals(ATN.INVALID_ALT_NUMBER, ContextFollowAnalyzer.probe(sim, 0, root, TOK_A));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cft.computeDecision(atn, summary, 1));

		// DecisionTable.EMPTY on nonGreedy / sll / precedence decision
		ATNTestHelpers.AtnBuilder b2 = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState rr = b2.rule(0);
		BasicBlockStartState ng = b2.block(0);
		ng.nonGreedy = true;
		ATNTestHelpers.eps(rr, ng);
		ATNTestHelpers.atom(ng, ng.endState, TOK_A);
		ATNTestHelpers.atom(ng, ng.endState, TOK_B);
		ATNTestHelpers.eps(ng.endState, rr.stopState);
		ATN ngAtn = b2.build();
		freezeAtn(ngAtn);
		ATNStaticSummary ngSum = ngAtn.getStaticSummary();
		ContextFollowAnalyzer.ContextFollowTable ngCft =
			ContextFollowAnalyzer.createLazyTable(ngAtn, ngSum);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ngCft.computeDecision(ngAtn, ngSum, 0));
	}
}
