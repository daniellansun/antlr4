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
import static org.junit.Assert.assertFalse;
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

	@Test
	public void testStaticLl1BudgetOverflowMultiHopStealthPredAndContextFollowEdges() {
		// 1. StaticLL1Analyzer over-budget rejection (isWithinBudget false on large state count * maxTok)
		//    + seed() boundary rejections (maxTok >= stride, nDecs == 0, dense too small) + pre-seeded dense cell!
		ATN overBudgetAtn = new ATN(ATNType.PARSER, StaticLL1Analyzer.MAX_STATIC_SUMMARY_TOKEN_TYPE);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		RuleStopState st = new RuleStopState();
		st.ruleIndex = 0;
		rs.stopState = st;
		overBudgetAtn.addState(rs);
		overBudgetAtn.addState(st);
		for (int i = 0; i < 2050; i++) {
			BasicState filler = new BasicState();
			filler.ruleIndex = 0;
			overBudgetAtn.addState(filler);
		}
		overBudgetAtn.ruleToStartState = new RuleStartState[] { rs };
		overBudgetAtn.ruleToStopState = new RuleStopState[] { st };
		assertFalse(StaticLL1Analyzer.isWithinBudget(overBudgetAtn));
		assertNull(StaticLL1Analyzer.buildSummary(overBudgetAtn));
		byte[] sparseDense = new byte[StaticLL1Analyzer.MAX_STATIC_SUMMARY_TOKEN_TYPE + 1];
		StaticLL1Analyzer.seed(overBudgetAtn, sparseDense, sparseDense.length);
		assertEquals(0, sparseDense[1]);

		// StaticLL1Analyzer.seed boundary rejections (maxTok >= stride, nDecs == 0, dense too small) + pre-seeded dense cell
		ATN tinyAtn = ATNTestHelpers.AtnBuilder.parser(4).build();
		StaticLL1Analyzer.seed(tinyAtn, new byte[4], 4); // maxTok == 4 >= stride 4
		ATN noDecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState nr = new RuleStartState(); nr.ruleIndex = 0;
		RuleStopState ns = new RuleStopState(); ns.ruleIndex = 0; nr.stopState = ns;
		noDecAtn.addState(nr); noDecAtn.addState(ns);
		noDecAtn.ruleToStartState = new RuleStartState[] { nr };
		noDecAtn.ruleToStopState = new RuleStopState[] { ns };
		StaticLL1Analyzer.seed(noDecAtn, new byte[10], 5); // nDecs == 0

		// StaticLL1Analyzer.seedDecisions: RuleTransition with bad callee, null followState on nullable callee, pre-filled dense, empty SetTransition
		ATNTestHelpers.AtnBuilder sb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState sr0 = sb.rule(0);
		RuleStartState srNull = sb.rule(1);
		ATNTestHelpers.eps(srNull, srNull.stopState);
		BasicBlockStartState sd = sb.block(0);
		ATNTestHelpers.eps(sr0, sd);
		sd.addTransition(new RuleTransition(srNull, 1, 0, null));  // nullable callee with null followState!
		sd.addTransition(new RuleTransition(srNull, 99, 0, sd.endState)); // callee >= nRules!
		BasicBlockStartState sdSet = sb.block(0);
		sdSet.addTransition(new SetTransition(sdSet.endState, new org.antlr.v4.runtime.misc.IntervalSet()));
		sdSet.addTransition(new AtomTransition(sdSet.endState, 1));
		ATNTestHelpers.eps(sd.endState, sr0.stopState);
		ATN sAtn = sb.build();
		freezeAtn(sAtn);
		byte[] preSeeded = new byte[2 * 5];
		preSeeded[5 + 1] = 2; // pre-populated dense cell skips overwrite!
		StaticLL1Analyzer.seed(sAtn, preSeeded, 5);
		assertEquals(2, preSeeded[5 + 1]);

		// 2. MultiHopContextGuard: cleared-flag semantic context config hits L384-385, null configs, out-of-range CallerIndex,
		//    buildForToken with EOF / out-of-range token, and eval with MAX_GUARD_HOPS depth + null parent chain!
		ATN mhAtn = buildDeepMultiHopAtn(false);
		ATNStaticSummary mhSum = mhAtn.getStaticSummary();
		assertNotNull(mhSum);
		StaticLL1Analyzer mhAn = StaticLL1Analyzer.createForSummary(mhSum);
		MultiHopContextGuard.CallerIndex mhCallers =
			new MultiHopContextGuard.CallerIndex(mhSum.statesSnapshot, mhSum.ruleCount);

		// buildForToken on EOF (rootDanger == true), tok == 0 (< MIN_USER_TOKEN_TYPE), tok == 999 (> maxTokenType)
		MultiHopContextGuard.buildForToken(mhSum, mhAn, mhCallers, 0, 1, Token.EOF);
		MultiHopContextGuard.buildForToken(mhSum, mhAn, mhCallers, 0, 1, Token.INVALID_TYPE);
		MultiHopContextGuard.buildForToken(mhSum, mhAn, mhCallers, 0, 1, 999);

		// tryBuildForFlatConflict: configs == null (L376) and stealth predicate after clearExplicitSemanticContext (L384-385)!
		DFA mhDfa = mhAtn.decisionToDFA[0];
		DFAState nullCfgTarget = new DFAState(mhDfa.getEmptyEdgeMap(), mhDfa.getEmptyContextEdgeMap(), null);
		DFAState[] dummyNt = new DFAState[] { null, nullCfgTarget };
		IdentityHashMap<DFAState, Integer> dummyMap = new IdentityHashMap<DFAState, Integer>();
		dummyMap.put(nullCfgTarget, 1);
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(mhSum, mhAn, mhCallers, 0, nullCfgTarget,
			dummyNt, 1, dummyMap, new int[] { 0, 0, 0 }, new int[0], new DFAState[0]));

		ATNConfigSet stealthPred = new ATNConfigSet();
		stealthPred.add(ATNConfig.create(mhAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL,
			new SemanticContext.Predicate(0, 0, false)));
		stealthPred.clearExplicitSemanticContext();
		DFAState stealthTarget = new DFAState(mhDfa.getEmptyEdgeMap(), mhDfa.getEmptyContextEdgeMap(), stealthPred.clone(true));
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(mhSum, mhAn, mhCallers, 0, stealthTarget,
			dummyNt, 1, dummyMap, new int[] { 0, 0, 0 }, new int[0], new DFAState[0]));

		// CallerIndex with bad callee & null followState
		ATNState[] badStates = new ATNState[2];
		BasicState badCaller = new BasicState();
		badCaller.stateNumber = 0;
		badCaller.addTransition(new RuleTransition(srNull, 99, 0, null));
		badStates[0] = badCaller;
		MultiHopContextGuard.CallerIndex badCi = new MultiHopContextGuard.CallerIndex(badStates, 1);
		assertEquals(-1, badCi.head[0]);

		// 3. ContextFollowAnalyzer: sll decision, single-alt decision, precedence decision, and skipTailCallsSafe with null parent!
		ATNTestHelpers.AtnBuilder cfB = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState cfR = cfB.rule(0);
		BasicBlockStartState sllDec = cfB.block(0);
		sllDec.sll = true;
		ATNTestHelpers.atom(sllDec, sllDec.endState, 1);
		ATNTestHelpers.atom(sllDec, sllDec.endState, 2);
		BasicBlockStartState oneAltDec = cfB.block(0);
		ATNTestHelpers.atom(oneAltDec, oneAltDec.endState, 1);
		ATNTestHelpers.eps(cfR, sllDec);
		ATNTestHelpers.eps(sllDec.endState, oneAltDec);
		ATNTestHelpers.eps(oneAltDec.endState, cfR.stopState);
		ATN cfAtn = cfB.build();
		freezeAtn(cfAtn);
		ATNStaticSummary cfSum = cfAtn.getStaticSummary();
		ContextFollowAnalyzer.ContextFollowTable cfTbl = ContextFollowAnalyzer.createLazyTable(cfAtn, cfSum);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cfTbl.computeDecision(cfAtn, cfSum, 0));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cfTbl.computeDecision(cfAtn, cfSum, 1));
		// ContextFollowAnalyzer.computeLocalAltSets with bad callee & null followState & null target
		long[][] cLo = new long[2][cfSum.wordStride], cLu = new long[2][cfSum.wordStride];
		boolean[] cSo = new boolean[2], cSu = new boolean[2];
		ContextFollowAnalyzer.computeLocalAltSets(StaticLL1Analyzer.createForSummary(cfSum), sd, 2, cfSum.ruleCount,
			cfSum.ruleFirstOver, cfSum.nullableRules, cfSum.ruleFirstOver, cfSum.nullableRules, cLo, cLu, cSo, cSu);

		// 4. ContextFollowAnalyzer deep branches:
		//    - skipTailCallsSafe reaching null parent (rem == null -> L102, L119!)
		//    - summary.ll1SeedTemplate == null (L131!)
		//    - ds == null (L151), StarLoopEntryState.precedenceRuleDecision (L154), decisionToDFA[d].isPrecedenceDfa() (L156), ruleIdx < 0 (L159)
		//    - tail-call caller chain (L267), predicate-gated localUnder miss (L322, L367), and MultiHopContextGuard eval hitting rem == null & MAX_GUARD_HOPS!
		ATNTestHelpers.AtnBuilder tcB = ATNTestHelpers.AtnBuilder.parser(6);
		RuleStartState tcR0 = tcB.rule(0);
		RuleStartState tcR1 = tcB.rule(1);
		RuleStartState tcR2 = tcB.rule(2);
		RuleStartState tcR3 = tcB.rule(3);
		// r0: alt1 = {p}? TOK_A; alt2 = eps (nullable!) -> tok A is in localOver[0] & followOver[0], NOT in localUnder[0]!
		BasicBlockStartState tcDec = tcB.block(0);
		BasicState tcPred = tcB.basic(0);
		BasicState tcAtom = tcB.basic(0);
		ATNTestHelpers.eps(tcR0, tcDec);
		ATNTestHelpers.eps(tcDec, tcPred);
		tcPred.addTransition(new PredicateTransition(tcAtom, 0, 0, false));
		ATNTestHelpers.atom(tcAtom, tcDec.endState, TOK_A);
		ATNTestHelpers.eps(tcDec, tcDec.endState);
		ATNTestHelpers.eps(tcDec.endState, tcR0.stopState);
		// r1 tail-calls r0; r2 tail-calls r1 (and r3 calls r1 followed by TOK_C; another caller in r3 calls r0 followed by TOK_B)
		BasicState invR1toR0 = tcB.basic(1);
		ATNTestHelpers.eps(tcR1, invR1toR0);
		RuleTransition rt10 = new RuleTransition(tcR0, 0, 0, tcR1.stopState);
		rt10.tailCall = true;
		rt10.optimizedTailCall = true;
		invR1toR0.addTransition(rt10);

		BasicState invR2toR1 = tcB.basic(2);
		ATNTestHelpers.eps(tcR2, invR2toR1);
		RuleTransition rt21 = new RuleTransition(tcR1, 1, 0, tcR2.stopState);
		rt21.tailCall = true;
		rt21.optimizedTailCall = true;
		invR2toR1.addTransition(rt21);

		BasicState invR3toR2 = tcB.basic(3);
		BasicState afterR2 = tcB.basic(3);
		ATNTestHelpers.eps(tcR3, invR3toR2);
		invR3toR2.addTransition(new RuleTransition(tcR2, 2, 0, afterR2));
		ATNTestHelpers.atom(afterR2, tcR3.stopState, TOK_C);

		ATN tcAtn = tcB.build();
		freezeAtn(tcAtn);
		ATNStaticSummary tcSum = tcAtn.getStaticSummary();
		assertNotNull(tcSum);
		Parser tcParser = TestF20FlatParserDfaTable.dummyParser(tcAtn, TestF20FlatParserDfaTable.tokensOf(TOK_A));
		ParserATNSimulator tcSim = new ParserATNSimulator(tcParser, tcAtn);
		// Call lookup with a tail-call context whose parent is null -> skipTailCallsSafe loops until rem == null (L102, L119)!
		ContextFollowAnalyzer.ContextFollowTable tcCft = ContextFollowAnalyzer.createLazyTable(tcAtn, tcSum);
		ParserRuleContext nullParentTail = new ParserRuleContext(null, invR1toR0.stateNumber);
		tcCft.lookup(tcSim, tcSum, 0, nullParentTail, TOK_A);

		// MultiHopContextGuard.eval with null parent after tail skip (L195, L212) and > 16 FLAG_PASS hops (MAX_GUARD_HOPS)
		MultiHopContextGuard mhGuard = MultiHopContextGuard.buildForToken(mhSum, mhAn, mhCallers, 0, 1, TOK_A);
		assertNotNull(mhGuard);
		int[] mhRet = InvokingReturnStateSupport.buildInvokingReturnStates(tcAtn);
		assertEquals(ATN.INVALID_ALT_NUMBER, mhGuard.eval(tcSim, mhRet, nullParentTail));

		// Summary with null ll1SeedTemplate (ATN with 0 decisions -> L131!)
		ATNStaticSummary noDecSum = noDecAtn.getStaticSummary();
		assertNotNull(noDecSum);
		assertNull(noDecSum.ll1SeedTemplate);
		ContextFollowAnalyzer.ContextFollowTable noDecCft = ContextFollowAnalyzer.createLazyTable(noDecAtn, noDecSum);
		assertEquals(ATN.INVALID_ALT_NUMBER, noDecCft.lookup(tcSim, noDecSum, 0, ParserRuleContext.emptyContext(), 1));

		// ContextFollowAnalyzer.computeDecision on ds == null (L151), ruleIdx < 0 (L159), and precedence StarLoopEntryState (L154)
		ATNTestHelpers.AtnBuilder edgeCf = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState ecR = edgeCf.rule(0);
		StarLoopEntryState pSle = new StarLoopEntryState();
		pSle.ruleIndex = 0;
		pSle.precedenceRuleDecision = true;
		edgeCf.atn.addState(pSle);
		edgeCf.atn.defineDecisionState(pSle);
		ATNTestHelpers.atom(pSle, ecR.stopState, 1);
		ATNTestHelpers.atom(pSle, ecR.stopState, 2);
		BasicBlockStartState negRuleDec = edgeCf.block(0);
		negRuleDec.ruleIndex = -1;
		ATNTestHelpers.atom(negRuleDec, negRuleDec.endState, 1);
		ATNTestHelpers.atom(negRuleDec, negRuleDec.endState, 2);
		BasicBlockStartState nullSlotDec = edgeCf.block(0);
		ATNTestHelpers.atom(nullSlotDec, nullSlotDec.endState, 1);
		ATNTestHelpers.atom(nullSlotDec, nullSlotDec.endState, 2);
		ATN ecAtn = edgeCf.build();
		freezeAtn(ecAtn);
		ATNStaticSummary ecSum = ecAtn.getStaticSummary();
		ecAtn.decisionToState.set(2, null); // ds == null -> L151!
		ContextFollowAnalyzer.ContextFollowTable ecCft = ContextFollowAnalyzer.createLazyTable(ecAtn, ecSum);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, ecCft.computeDecision(ecAtn, ecSum, 0)); // precedence -> L154
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, ecCft.computeDecision(ecAtn, ecSum, 1)); // ruleIdx < 0 -> L159
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, ecCft.computeDecision(ecAtn, ecSum, 2)); // ds == null -> L151
	}

	@Test
	public void multiHopEmptyGuardCallerEdgeAndContextFollowAnalyzeBranches() throws Exception {
		// 1. MultiHopContextGuard: count == 0 constructor (L126-130) + lookupFlags empty keys (L156-157)
		MultiHopContextGuard emptyGuard = ReflectTestSupport.newInstance(
			MultiHopContextGuard.class,
			new Class<?>[] { int.class, int[].class, byte[].class, int.class },
			1, new int[0], new byte[0], 0);
		ATN simpleAtn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator simpleSim = new ParserATNSimulator(simpleAtn);
		ParserRuleContext dummyCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), 0);
		assertEquals(ATN.INVALID_ALT_NUMBER, emptyGuard.eval(simpleSim, new int[] { 1 }, dummyCtx));

		// 2. MultiHopContextGuard.CallerIndex (L99 bad callee & null followState) + buildFromExitBits
		//    duplicate invSn (L295-296), rootDanger EOF match (L304), bad callerRule / repeated ruleSeen (L313)
		ATNTestHelpers.AtnBuilder mb = ATNTestHelpers.AtnBuilder.parser(70);
		RuleStartState r0 = mb.rule(0);
		RuleStartState r1 = mb.rule(1);
		RuleStartState r2 = mb.rule(2);
		BasicBlockStartState dec0 = mb.block(0);
		BasicState a0 = mb.basic(0);
		ATNTestHelpers.eps(r0, dec0);
		ATNTestHelpers.eps(dec0, a0);
		ATNTestHelpers.atom(a0, dec0.endState, 65); // token >= 64 exercises w > 0 in ContextFollowAnalyzer!
		ATNTestHelpers.eps(dec0, dec0.endState);
		ATNTestHelpers.eps(dec0.endState, r0.stopState);

		// r1 calls r0 then EOF; also r1 calls r0 with invalid ruleIndex -1 and >= nRules and null followState
		BasicState inv1 = mb.basic(1);
		BasicState fol1 = mb.basic(1);
		ATNTestHelpers.eps(r1, inv1);
		inv1.addTransition(new RuleTransition(r0, 0, 0, fol1));
		ATNTestHelpers.atom(fol1, r1.stopState, Token.EOF);

		// r2 passes straight through to stopState (FLAG_PASS) and has recursive call from r2 -> r2 (ruleSeen[2] == true)
		BasicState inv2Pass = mb.basic(2);
		ATNTestHelpers.eps(r2, inv2Pass);
		RuleTransition rt20 = new RuleTransition(r0, 0, 0, r2.stopState);
		rt20.tailCall = true;
		rt20.optimizedTailCall = false; // exercises tailCall && !optimizedTailCall in ContextFollowAnalyzer L267!
		inv2Pass.addTransition(rt20);

		BasicState inv2Self = mb.basic(2);
		ATNTestHelpers.eps(r2, inv2Self);
		inv2Self.addTransition(new RuleTransition(r2, 2, 0, r2.stopState));

		// Safe caller in r1 with bad callerRule = -1 and another with callerRule = 99
		BasicState invBadNeg = mb.basic(-1);
		BasicState folSafe = mb.basic(1);
		invBadNeg.addTransition(new RuleTransition(r0, 0, 0, r1.stopState));
		BasicState invBadHi = mb.basic(99);
		invBadHi.addTransition(new RuleTransition(r0, 0, 0, folSafe));
		ATNTestHelpers.atom(folSafe, r1.stopState, 2);

		// CallerIndex L99 guards: callee < 0, callee >= nRules, followState == null
		BasicState badCalleeLo = mb.basic(1);
		badCalleeLo.addTransition(new RuleTransition(r0, -1, 0, folSafe));
		BasicState badCalleeHi = mb.basic(1);
		badCalleeHi.addTransition(new RuleTransition(r0, 99, 0, folSafe));
		BasicState nullFollow = mb.basic(1);
		nullFollow.addTransition(new RuleTransition(r0, 0, 0, null));

		ATN mhAtn = mb.build();
		freezeAtn(mhAtn);
		ATNStaticSummary mhSum = mhAtn.getStaticSummary();
		assertNotNull(mhSum);
		StaticLL1Analyzer mhAn = StaticLL1Analyzer.createForSummary(mhSum);
		MultiHopContextGuard.CallerIndex callers = new MultiHopContextGuard.CallerIndex(mhSum.statesSnapshot, mhSum.ruleCount);
		// Inject a duplicate invSn link into callers.head[0] to exercise invSeen[invSn] dedup (L295-296)
		int origHead = callers.head[0];
		int dupIdx = callers.inv.length;
		int[] dupInv = Arrays.copyOf(callers.inv, dupIdx + 1);
		int[] dupNext = Arrays.copyOf(callers.next, dupIdx + 1);
		dupInv[dupIdx] = callers.inv[origHead];
		dupNext[dupIdx] = origHead;
		MultiHopContextGuard.CallerIndex dupCallers = new MultiHopContextGuard.CallerIndex(mhSum.statesSnapshot, mhSum.ruleCount);
		ReflectTestSupport.setField(dupCallers, "inv", dupInv);
		ReflectTestSupport.setField(dupCallers, "next", dupNext);
		dupCallers.head[0] = dupIdx;
		MultiHopContextGuard eofGuard = MultiHopContextGuard.buildForToken(mhSum, mhAn, dupCallers, 0, 1, Token.EOF);
		assertNotNull(eofGuard);

		// 3. MultiHopContextGuard.tryBuildForFlatConflict L497, L518, L528, L566
		DFA dfa0 = mhAtn.decisionToDFA[0];
		ATNConfigSet s0Cfgs = new ATNConfigSet();
		BasicState epsState = new BasicState(); epsState.stateNumber = 0;
		ATNTestHelpers.eps(epsState, r0.stopState);
		BasicState atomOnlyState = new BasicState(); atomOnlyState.stateNumber = 1;
		ATNTestHelpers.atom(atomOnlyState, r0.stopState, 2); // non-matching for sym 65
		s0Cfgs.add(ATNConfig.create(epsState, 2, PredictionContext.EMPTY_LOCAL));
		s0Cfgs.add(ATNConfig.create(atomOnlyState, 2, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = new DFAState(dfa0, s0Cfgs.clone(true));
		ATNConfigSet midCfgs = new ATNConfigSet();
		ATNConfig outerCfg = ATNConfig.create(r0.stopState, 2, PredictionContext.EMPTY_LOCAL);
		outerCfg.setOuterContextDepth(1);
		midCfgs.add(outerCfg);
		DFAState mid = new DFAState(dfa0, midCfgs.clone(true));
		DFAState dead = new DFAState(dfa0, new ATNConfigSet().clone(true)); // !canReachD
		DFAState unmapped = new DFAState(dfa0, new ATNConfigSet().clone(true)); // not in stateToId
		ATNConfigSet tgtCfgs = new ATNConfigSet();
		tgtCfgs.add(ATNConfig.create(a0, 1, PredictionContext.EMPTY_LOCAL));
		tgtCfgs.add(outerCfg);
		DFAState tgt = new DFAState(dfa0, tgtCfgs.clone(true));
		DFAState[] nonTerms = new DFAState[] { null, s0, mid, dead };
		IdentityHashMap<DFAState, Integer> stToId = new IdentityHashMap<DFAState, Integer>();
		stToId.put(s0, 1); stToId.put(mid, 2); stToId.put(dead, 3);
		// s0 -> mid (via sym=2 matching alt2 local), s0 -> mid again (via sym=65 non-matching),
		// mid -> dead (!canReachD), mid -> unmapped (dstIdObj==null), mid -> tgt (via invalid sym=0 -> L528/533 returns null)
		int[] edgeBounds = new int[] { 0, 0, 2, 5, 5 };
		int[] edgeSyms = new int[] { 2, 65, 2, 2, 0 };
		DFAState[] edgeTargets = new DFAState[] { mid, mid, dead, unmapped, tgt };
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			mhSum, mhAn, callers, 0, tgt, nonTerms, 3, stToId, edgeBounds, edgeSyms, edgeTargets));

		// 4. ContextFollowAnalyzer.analyzeDecision guards (L131, L146, L154-156, L159, L229, L234, L267, L293, L631-644)
		Class<?>[] anSig = new Class<?>[] { ATN.class, ATNStaticSummary.class, int.class };
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", anSig, mhAtn, mhSum, -1));
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", anSig, mhAtn, mhSum, 999));
		// Compute real decision 0 with maxTokenType=70 (hits L229 w>0, L234 EOF tok>maxTok, L267, L293 bad callerRule)
		ContextFollowAnalyzer.ContextFollowTable mhCft = ContextFollowAnalyzer.createLazyTable(mhAtn, mhSum);
		assertNotNull(mhCft.computeDecision(mhAtn, mhSum, 0));

		// Stale structural epoch on computeDecision (L131)
		mhAtn.bumpStructuralEpoch();
		ContextFollowAnalyzer.ContextFollowTable staleCft = ContextFollowAnalyzer.createLazyTable(mhAtn, mhSum);
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, staleCft.computeDecision(mhAtn, mhSum, 0));

		// L154-156: StarLoopEntryState with precedenceRuleDecision=false + decisionToDFA null / short / slot null / prec
		// L159: nAlts <= 1, ruleIdx >= nRules; L631/633/638/644: bad callee, null followState on nullable callee, null target eps
		ATNTestHelpers.AtnBuilder cfB = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState cfR0 = cfB.rule(0);
		RuleStartState cfNull = cfB.rule(1); // nullable rule
		ATNTestHelpers.eps(cfNull, cfNull.stopState);
		StarLoopEntryState nonPrecStar = new StarLoopEntryState();
		nonPrecStar.ruleIndex = 0;
		nonPrecStar.precedenceRuleDecision = false;
		cfB.atn.addState(nonPrecStar);
		cfB.atn.defineDecisionState(nonPrecStar);
		ATNTestHelpers.eps(cfR0, nonPrecStar);
		nonPrecStar.addTransition(new RuleTransition(cfNull, -1, 0, cfR0.stopState)); // callee < 0 (L631)
		nonPrecStar.addTransition(new RuleTransition(cfNull, 99, 0, cfR0.stopState)); // callee >= nRules (L631)
		nonPrecStar.addTransition(new RuleTransition(cfNull, 1, 0, null)); // nullOver & nullUnder with followState == null (L633, L638)
		EpsilonTransition nullEps = new EpsilonTransition(cfR0.stopState);
		nonPrecStar.addTransition(nullEps);
		BasicState atomAlt = cfB.basic(0);
		ATNTestHelpers.eps(nonPrecStar, atomAlt);
		ATNTestHelpers.atom(atomAlt, cfR0.stopState, 1);

		BasicBlockStartState oneAltDec = cfB.block(0);
		ATNTestHelpers.atom(oneAltDec, oneAltDec.endState, 1);
		BasicBlockStartState hiRuleDec = cfB.block(99);
		ATNTestHelpers.atom(hiRuleDec, hiRuleDec.endState, 1);
		ATNTestHelpers.atom(hiRuleDec, hiRuleDec.endState, 2);

		ATN cfAtn = cfB.build();
		freezeAtn(cfAtn);
		ATNStaticSummary cfSum = cfAtn.getStaticSummary();
		assertNotNull(cfSum);
		ReflectTestSupport.setField(nullEps, "target", null); // tr.target == null (L644) after freeze/summary
		ContextFollowAnalyzer.ContextFollowTable cfT = ContextFollowAnalyzer.createLazyTable(cfAtn, cfSum);
		assertNotNull(cfT.computeDecision(cfAtn, cfSum, 0)); // hits L154 nonPrecStar + L631/633/638/644!
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cfT.computeDecision(cfAtn, cfSum, 1)); // nAlts == 1 (L159)
		assertSame(ContextFollowAnalyzer.DecisionTable.EMPTY, cfT.computeDecision(cfAtn, cfSum, 2)); // ruleIdx >= nRules (L159)
		// decisionToDFA == null and slot == null (L154-156)
		DFA[] savedDfas = cfAtn.decisionToDFA;
		cfAtn.decisionToDFA = null;
		assertNotNull(ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", anSig, cfAtn, cfSum, 0));
		cfAtn.decisionToDFA = new DFA[0];
		assertNotNull(ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", anSig, cfAtn, cfSum, 0));
		cfAtn.decisionToDFA = new DFA[] { null };
		assertNotNull(ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", anSig, cfAtn, cfSum, 0));
		cfAtn.decisionToDFA = savedDfas;
	}
}
