/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.AtnRepairSearchTable.ClosureResult;
import org.antlr.v4.runtime.AtnRepairSearchTable.PrecNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SearchNode;
import org.antlr.v4.runtime.AtnRepairSearchTable.SimConfig;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link AtnRepairSearchTable},
 * {@link AtnRepairSimulator}, and {@link BoundedRepairErrorStrategy}.
 */
public class TestCovRuntimeCoreBoundedRepair {

	// Token types for mini-language: 1=A, 2=B, 3=C, 4=D, 5=SEMI, 6=LPAREN, 7=RPAREN, 8=BAD
	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_C = 3;
	private static final int T_D = 4;
	private static final int T_SEMI = 5;
	private static final int T_LP = 6;
	private static final int T_RP = 7;
	private static final int T_BAD = 8;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'d'", "';'", "'('", "')'", "'?'" },
		new String[] { null, "A", "B", "C", "D", "SEMI", "LP", "RP", "BAD" });

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			st.stateNumber = atn.states.size();
			st.ruleIndex = ruleIndex;
			atn.addState(st);
		}
	}

	/**
	 * Builds a straight-line parser ATN:
	 * rule 0: T_A T_B T_C T_D T_SEMI EOF
	 * (with optional subrule 1 for rule-call, precedence, action, and predicate transitions).
	 */
	private static ATN buildSequenceAtn(boolean withSubruleAndPreds) {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = new RuleStopState();
		r0Start.stopState = r0Stop;
		BasicState sA = new BasicState();
		BasicState sB = new BasicState();
		BasicState sC = new BasicState();
		BasicState sD = new BasicState();
		BasicState sSemi = new BasicState();
		BasicState sEof = new BasicState();
		addStates(atn, 0, r0Start, sA, sB, sC, sD, sSemi, sEof, r0Stop);
		r0Start.addTransition(new EpsilonTransition(sA));
		sA.addTransition(new AtomTransition(sB, T_A));
		sB.addTransition(new AtomTransition(sC, T_B));
		sC.addTransition(new AtomTransition(sD, T_C));
		sD.addTransition(new AtomTransition(sSemi, T_D));
		sSemi.addTransition(new AtomTransition(sEof, T_SEMI));
		sEof.addTransition(new AtomTransition(r0Stop, Token.EOF));

		if (!withSubruleAndPreds) {
			atn.ruleToStartState = new RuleStartState[] { r0Start };
			atn.ruleToStopState = new RuleStopState[] { r0Stop };
			return atn;
		}

		// Rule 1 (precedence rule): Action -> PrecedencePred(2) -> Predicate -> Atom(T_A) -> stop
		RuleStartState r1Start = new RuleStartState();
		RuleStopState r1Stop = new RuleStopState();
		r1Start.stopState = r1Stop;
		r1Start.ruleIndex = 1;
		r1Start.isPrecedenceRule = true;
		r1Stop.ruleIndex = 1;
		BasicState r1Act = new BasicState();
		BasicState r1Prec = new BasicState();
		BasicState r1Pred = new BasicState();
		BasicState r1Tok = new BasicState();
		for (ATNState st : new ATNState[] { r1Start, r1Act, r1Prec, r1Pred, r1Tok, r1Stop }) {
			st.stateNumber = atn.states.size();
			st.ruleIndex = 1;
			atn.addState(st);
		}
		r1Start.addTransition(new ActionTransition(r1Act, 1, 0, false));
		r1Act.addTransition(new PrecedencePredicateTransition(r1Prec, 2));
		r1Prec.addTransition(new PredicateTransition(r1Pred, 1, 0, false));
		r1Pred.addTransition(new EpsilonTransition(r1Tok));
		r1Tok.addTransition(new AtomTransition(r1Stop, T_A));

		// Wire rule 0 start to call rule 1 -> sB
		r0Start.removeTransition(0);
		r0Start.addTransition(new RuleTransition(r1Start, 1, 2, sB));

		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Parser makeParser(final ATN atn, List<Token> toks, final List<String> errors) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		Parser p = new Parser(cts) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
				if (errors != null) {
					addErrorListener(new BaseErrorListener() {
						@Override
						public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
							errors.add(msg);
						}
					});
				}
				_ctx = new ParserRuleContext();
			}
			@Override public String[] getTokenNames() { return new String[] { null, "'a'", "'b'", "'c'", "'d'", "';'", "'('", "')'", "'?'" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Repair.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		return p;
	}

	private static List<Token> toks(int... types) {
		List<Token> out = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String txt = VOCAB.getLiteralName(t);
			out.add(new CommonToken(t, txt != null ? txt.replace("'", "") : ("t" + t)));
		}
		out.add(new CommonToken(Token.EOF, "<EOF>"));
		return out;
	}

	@Test
	public void testAtnRepairSearchTableUtilitiesHeapVisitedAndTransitions() {
		// saturatingAddCost: normal, overflow clamp, negative clamp
		assertEquals(15, AtnRepairSearchTable.saturatingAddCost(10, 5));
		assertEquals(Integer.MAX_VALUE - 1, AtnRepairSearchTable.saturatingAddCost(Integer.MAX_VALUE, 10));
		assertEquals(0, AtnRepairSearchTable.saturatingAddCost(-5, -10));

		// snapshotPrecedence: null, empty, > 16 depth truncation
		assertNull(AtnRepairSearchTable.snapshotPrecedence(null));
		IntegerStack st = new IntegerStack();
		assertNull(AtnRepairSearchTable.snapshotPrecedence(st));
		for (int i = 0; i < 20; i++) {
			st.push(i);
		}
		PrecNode head = AtnRepairSearchTable.snapshotPrecedence(st);
		assertNotNull(head);
		assertEquals(19, head.prec);
		int depth = 0;
		for (PrecNode n = head; n != null; n = n.parent) {
			depth++;
		}
		assertEquals(AtnRepairSearchTable.MAX_PRECEDENCE_SNAPSHOT, depth);

		// isBitSet: null, tok < 1, out-of-range word, hit & miss
		long[] bits = new long[] { (1L << T_RP) };
		assertFalse(AtnRepairSearchTable.isBitSet(null, T_RP));
		assertFalse(AtnRepairSearchTable.isBitSet(bits, 0));
		assertFalse(AtnRepairSearchTable.isBitSet(bits, 100));
		assertTrue(AtnRepairSearchTable.isBitSet(bits, T_RP));
		assertFalse(AtnRepairSearchTable.isBitSet(bits, T_A));

		// addClosureVisited: duplicate returns false, full probe chain returns true
		long[] cTable = new long[16];
		assertTrue(AtnRepairSearchTable.addClosureVisited(cTable, 42L));
		assertFalse(AtnRepairSearchTable.addClosureVisited(cTable, 42L));
		Arrays.fill(cTable, 99L);
		assertTrue(AtnRepairSearchTable.addClosureVisited(cTable, 123L));

		// markVisited: INSERT, UPDATE (better score), REJECT (worse/equal), REJECT (full count), REJECT (probe exhausted)
		long[] vKeys = new long[32];
		int[] vScores = new int[32];
		Arrays.fill(vScores, Integer.MAX_VALUE);
		assertEquals(AtnRepairSearchTable.VISIT_INSERT, AtnRepairSearchTable.markVisited(vKeys, vScores, 77L, 10, 0));
		assertEquals(AtnRepairSearchTable.VISIT_REJECT, AtnRepairSearchTable.markVisited(vKeys, vScores, 77L, 10, 1));
		assertEquals(AtnRepairSearchTable.VISIT_UPDATE, AtnRepairSearchTable.markVisited(vKeys, vScores, 77L, 5, 1));
		assertEquals(AtnRepairSearchTable.VISIT_REJECT,
			AtnRepairSearchTable.markVisited(vKeys, vScores, 88L, 1, AtnRepairSearchTable.MAX_VISITED_ENTRIES));
		Arrays.fill(vKeys, 1L);
		assertEquals(AtnRepairSearchTable.VISIT_REJECT, AtnRepairSearchTable.markVisited(vKeys, vScores, 99L, 1, 0));

		// isBetter all tie-breaker tiers + heapPush growth (> 4) + heapPop ordering
		ClosureResult emptyCl = new ClosureResult(new SimConfig[0], 0, true, false, false);
		SearchNode nScore1 = new SearchNode(emptyCl, 0, 1, 0, 1, 0, 0, 0, null, 0, false, false, false, 10);
		SearchNode nScore2 = new SearchNode(emptyCl, 0, 2, 0, 1, 0, 0, 0, null, 0, false, false, false, 1);
		SearchNode nDel0 = new SearchNode(emptyCl, 0, 2, 0, 1, 0, 0, 0, null, 0, false, false, false, 9);
		SearchNode nDel1 = new SearchNode(emptyCl, 0, 2, 0, 1, 1, 0, 1, null, 0, false, false, false, 2);
		SearchNode nClose = new SearchNode(emptyCl, 0, 2, 0, 1, 0, 0, 0, null, 0, true, true, true, 8);
		SearchNode nEdit2 = new SearchNode(emptyCl, 0, 2, 0, 2, 0, 0, 0, null, 0, false, false, false, 3);
		assertTrue(AtnRepairSearchTable.isBetter(nScore1, nScore2));
		assertTrue(AtnRepairSearchTable.isBetter(nDel0, nDel1));
		assertTrue(AtnRepairSearchTable.isBetter(nClose, nDel0));
		assertTrue(AtnRepairSearchTable.isBetter(nDel0, nEdit2));
		assertTrue(AtnRepairSearchTable.isBetter(nScore2, nDel0)); // seqId tie-break
		assertTrue(AtnRepairSearchTable.stateKey(nClose) != AtnRepairSearchTable.stateKey(nDel0));

		SearchNode[] heap = new SearchNode[2];
		int sz = 0;
		for (int i = 9; i >= 0; i--) {
			SearchNode nd = new SearchNode(emptyCl, i, i, 0, 1, 0, 0, 0, null, 0, false, false, false, i);
			heap = AtnRepairSearchTable.heapPush(heap, sz++, nd);
		}
		assertEquals(10, sz);
		for (int expected = 0; expected < 10; expected++) {
			assertEquals(expected, heap[0].totalCost);
			sz = AtnRepairSearchTable.heapPop(heap, sz);
		}
		assertEquals(0, sz);

		// collectInsertCandidates across Atom, Range, Set, NotSet, and Wildcard transitions
		ATN trAtn = new ATN(ATNType.PARSER, T_BAD);
		BasicState s0 = new BasicState();
		BasicState s1 = new BasicState();
		addStates(trAtn, 0, s0, s1);
		s0.addTransition(new AtomTransition(s1, T_A));
		s0.addTransition(new RangeTransition(s1, T_B, T_C));
		s0.addTransition(new SetTransition(s1, IntervalSet.of(T_D, T_SEMI)));
		s0.addTransition(new NotSetTransition(s1, IntervalSet.of(T_A, T_SEMI)));
		s0.addTransition(new WildcardTransition(s1));
		ClosureResult cl = new ClosureResult(
			new SimConfig[] { new SimConfig(s0, PredictionContext.EMPTY_FULL, null, 0, false) },
			1, false, false, false);
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder()
			.pair(T_LP, T_RP)
			.build();
		int[] dst = new int[16];
		int cnt = AtnRepairSearchTable.collectInsertCandidates(cl, trAtn, null, bits, dt, dst);
		assertTrue("Expected candidates from all transition types", cnt >= 6);
		// Verify opener T_LP was excluded by wildcard probe while closer T_RP was prioritized
		boolean hasRp = false;
		boolean hasLp = false;
		for (int i = 0; i < cnt; i++) {
			if (dst[i] == T_RP) hasRp = true;
			if (dst[i] == T_LP) hasLp = true;
		}
		assertTrue(hasRp);
		assertFalse(hasLp);
	}

	@Test
	public void testAtnRepairSimulatorPlansGuardsSubrulesAndPredicates() {
		ATN seqAtn = buildSequenceAtn(false);
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder()
			.pair(T_LP, T_RP)
			.panicStopAnchor(T_SEMI)
			.build();
		int[] expOut = new int[1];

		// Guard checks: zero budget, invalid state, null input
		Parser pGuard = makeParser(seqAtn, toks(T_A, T_B), null);
		assertNull(AtnRepairSimulator.findRepair(pGuard, dt, false, 3, 2, 0, 100, expOut));
		assertEquals(0, expOut[0]);
		pGuard.setState(-1);
		assertNull(AtnRepairSimulator.findRepair(pGuard, dt, false, 3, 2, 64, 100, expOut));
		pGuard.setState(999);
		assertNull(AtnRepairSimulator.findRepair(pGuard, dt, false, 3, 2, 64, 100, expOut));
		pGuard.setState(1);
		pGuard._input = null;
		assertNull(AtnRepairSimulator.findRepair(pGuard, dt, false, 3, 2, 64, 100, expOut));

		// 1. Multi-delete plan: 2 extraneous BAD tokens before A B C D ;
		Parser pDel = makeParser(seqAtn, toks(T_BAD, T_BAD, T_A, T_B, T_C, T_D, T_SEMI), null);
		pDel.setState(1); // sA
		AtnRepairSimulator.RepairPlan delPlan = AtnRepairSimulator.findRepair(pDel, dt, false, 3, 3, 256, 1000, expOut);
		assertNotNull(delPlan);
		assertEquals(2, delPlan.deleteCount);
		assertEquals(0, delPlan.insertCount);
		assertTrue(expOut[0] > 0);

		// 2. Straight-line multi-insert plan: missing A and B before C D ; EOF
		Parser pIns = makeParser(seqAtn, toks(T_C, T_D, T_SEMI), null);
		pIns.setState(1);
		AtnRepairSimulator.RepairPlan insPlan = AtnRepairSimulator.findRepair(pIns, dt, false, 3, 3, 256, 1000, expOut);
		assertNotNull(insPlan);
		assertEquals(0, insPlan.deleteCount);
		assertEquals(2, insPlan.insertCount);
		assertEquals(T_A, insPlan.insertTypes[0]);
		assertEquals(T_B, insPlan.insertTypes[1]);

		// 3. Substitution plan (Delete + Insert): BAD B C D ;
		Parser pSub = makeParser(seqAtn, toks(T_BAD, T_B, T_C, T_D, T_SEMI), null);
		pSub.setState(1);
		AtnRepairSimulator.RepairPlan subPlan = AtnRepairSimulator.findRepair(pSub, dt, false, 3, 3, 256, 1000, expOut);
		assertNotNull(subPlan);
		assertEquals(1, subPlan.deleteCount);
		assertEquals(1, subPlan.insertCount);
		assertEquals(T_A, subPlan.insertTypes[0]);

		// 4. EOF acceptance horizon (fewer than shiftHorizon real tokens left: missing D before ; EOF)
		Parser pEof = makeParser(seqAtn, toks(T_SEMI), null);
		pEof.setState(4); // sD
		AtnRepairSimulator.RepairPlan eofPlan = AtnRepairSimulator.findRepair(pEof, dt, false, 2, 4, 256, 1000, expOut);
		assertNotNull(eofPlan);
		assertEquals(1, eofPlan.insertCount);
		assertEquals(T_D, eofPlan.insertTypes[0]);

		// 5. Subrule + ActionTransition + PrecedencePredicateTransition + opaque PredicateTransition + RuleStop pop
		ATN predAtn = buildSequenceAtn(true);
		Parser pPred = makeParser(predAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), null);
		pPred.setState(0); // r0Start -> RuleTransition(r1Start, prec=2)
		pPred._precedenceStack.push(1);
		AtnRepairSimulator.RepairPlan predPlan = AtnRepairSimulator.findRepair(pPred, dt, false, 2, 3, 256, 1000, expOut);
		assertNotNull(predPlan);
		assertEquals(1, predPlan.deleteCount);
		assertEquals(0, predPlan.insertCount);

		// 6. Infinite/unrepairable input exhausts budget cleanly -> null
		Parser pFail = makeParser(seqAtn, toks(T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD), null);
		pFail.setState(1);
		assertNull(AtnRepairSimulator.findRepair(pFail, dt, true, 1, 3, 16, 16, expOut));
		assertTrue(expOut[0] > 0);
	}

	@Test
	public void testBoundedRepairErrorStrategyConfigRecoverInlineAndSync() {
		// Constructors & parameter validation
		BoundedRepairErrorStrategy s0 = new BoundedRepairErrorStrategy();
		assertEquals(BoundedRepairErrorStrategy.DEFAULT_MAX_EDITS, s0.getMaxEdits());
		assertEquals(BoundedRepairErrorStrategy.DEFAULT_SHIFT_HORIZON, s0.getShiftHorizon());
		assertEquals(BoundedRepairErrorStrategy.DEFAULT_MAX_EXPANDED_NODES, s0.getMaxExpandedNodes());
		assertEquals(BoundedRepairErrorStrategy.DEFAULT_MAX_TOTAL_REPAIR_NODES_PER_PARSE, s0.getMaxTotalRepairNodesPerParse());
		BoundedRepairErrorStrategy s1 = new BoundedRepairErrorStrategy(true);
		s1.setMaxEdits(4);
		s1.setShiftHorizon(2);
		s1.setMaxExpandedNodes(512);
		s1.setMaxTotalRepairNodesPerParse(1024);
		assertEquals(4, s1.getMaxEdits());
		assertEquals(2, s1.getShiftHorizon());
		assertEquals(512, s1.getMaxExpandedNodes());
		assertEquals(1024, s1.getMaxTotalRepairNodesPerParse());

		try { s1.setMaxEdits(0); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setMaxEdits(5); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setShiftHorizon(1); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setShiftHorizon(6); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setMaxExpandedNodes(8); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setMaxExpandedNodes(5000); fail(); } catch (IllegalArgumentException expected) {}
		try { s1.setMaxTotalRepairNodesPerParse(100); fail(); } catch (IllegalArgumentException expected) {}

		ATN seqAtn = buildSequenceAtn(false);
		List<String> errors = new ArrayList<String>();
		BoundedRepairErrorStrategy strat = new BoundedRepairErrorStrategy();

		// Case A: Multi-delete + shift via recoverInline: [BAD, BAD, A, B, C, D, ;]
		Parser pDel = makeParser(seqAtn, toks(T_BAD, T_BAD, T_A, T_B, T_C, T_D, T_SEMI), errors);
		pDel.setErrorHandler(strat);
		pDel.setState(1); // sA
		Token matched = strat.recoverInline(pDel);
		assertEquals(T_A, matched.getType());
		assertFalse(strat.inErrorRecoveryMode(pDel));
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("extraneous input"));
		assertTrue(strat.getTotalNodesExpandedThisParse() > 0);
		strat.reset(pDel);
		assertEquals(0, strat.getTotalNodesExpandedThisParse());

		// Case B: Substitution [Delete(BAD), Insert(A)] via recoverInline: [BAD, B, C, D, ;]
		errors.clear();
		Parser pSub = makeParser(seqAtn, toks(T_BAD, T_B, T_C, T_D, T_SEMI), errors);
		pSub.setErrorHandler(strat);
		pSub.setState(1);
		Token subTok = strat.recoverInline(pSub);
		assertEquals(T_A, subTok.getType());
		assertTrue(subTok.getText().contains("<missing"));
		assertTrue(strat.inErrorRecoveryMode(pSub));
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("mismatched input"));
		strat.endErrorCondition(pSub);

		// Case C: Straight-line multi-insert [Insert(A), Insert(B)] latches pending slot!
		errors.clear();
		Parser pIns = makeParser(seqAtn, toks(T_C, T_D, T_SEMI), errors);
		pIns.setErrorHandler(strat);
		pIns.setState(1); // sA -> inserts A and latches B
		Token insA = strat.recoverInline(pIns);
		assertEquals(T_A, insA.getType());
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("missing"));
		// Advance state to sB at same input index -> executes latched synthetic B without re-searching!
		int nodesBefore = strat.getTotalNodesExpandedThisParse();
		pIns.setState(2); // sB
		Token insB = strat.recoverInline(pIns);
		assertEquals(T_B, insB.getType());
		assertEquals(nodesBefore, strat.getTotalNodesExpandedThisParse());

		// Case D: Synchronizing multi-delete via sync(): [BAD, BAD, A, B, C, D, ;]
		errors.clear();
		strat.reset(pDel);
		Parser pSync = makeParser(seqAtn, toks(T_BAD, T_BAD, T_A, T_B, T_C, T_D, T_SEMI), errors);
		pSync.setErrorHandler(strat);
		pSync.setState(1); // sA
		strat.sync(pSync);
		assertEquals(T_A, pSync.getInputStream().LA(1));
		assertFalse(strat.inErrorRecoveryMode(pSync));
		assertEquals(1, errors.size());
		// Calling sync() on valid lookahead LA(1) == T_A is fast no-op
		strat.sync(pSync);
		assertEquals(1, errors.size());

		// Case E: Custom ErrorMessageCatalog formatting across extraneous, substitution, and missing
		errors.clear();
		ErrorMessageCatalog cat = new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return ctx.getStateNumber() == 1 ? "cat-state-1" : null;
			}
		};
		BoundedRepairErrorStrategy catStrat = new BoundedRepairErrorStrategy(false, null, cat);
		Parser pCat1 = makeParser(seqAtn, toks(T_BAD, T_BAD, T_A, T_B, T_C, T_D, T_SEMI), errors);
		pCat1.setErrorHandler(catStrat);
		pCat1.setState(1);
		catStrat.recoverInline(pCat1);
		catStrat.reset(pCat1);

		Parser pCat2 = makeParser(seqAtn, toks(T_BAD, T_B, T_C, T_D, T_SEMI), errors);
		pCat2.setErrorHandler(catStrat);
		pCat2.setState(1);
		catStrat.recoverInline(pCat2);
		catStrat.reset(pCat2);

		Parser pCat3 = makeParser(seqAtn, toks(T_C, T_D, T_SEMI), errors);
		pCat3.setErrorHandler(catStrat);
		pCat3.setState(1);
		catStrat.recoverInline(pCat3);
		assertEquals(Arrays.asList("cat-state-1", "cat-state-1", "cat-state-1"), errors);

		// Case F: Pending plan invalidated cleanly when state does not accept planned token
		pCat3.setState(4); // expects T_D, NOT latched T_B
		Token invTok = catStrat.recoverInline(pCat3);
		assertNotNull(invTok);
		assertEquals(T_D, invTok.getType());
	}

	@Test
	public void testAtnRepairSimulatorAndBoundedStrategyDeepBranches() {
		// 1. AtnRepairSimulator deep edge paths:
		//    null/empty expandedOut, null ATN, null state slot, null _ctx, dead start state,
		//    explicit EOF AtomTransition, DecisionState (crossedDecision), allow-listed live sempred (true & false),
		//    unclosed closer & panicStopAnchor delete blocks, Integer.MAX_VALUE insert/delete costs,
		//    MAX_RULE_DEPTH cap, and EMPTY_LOCAL_STATE_KEY RuleStop pop.
		ATN seqAtn = buildSequenceAtn(false);
		DelimiterRecoveryTable dtCost = DelimiterRecoveryTable.builder()
			.pair(T_LP, T_RP)
			.panicStopAnchor(T_SEMI)
			.editCost(T_B, 5, 500000)
			.editCost(T_C, 500000, 5)
			.build();

		Parser pEdge = makeParser(seqAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), null);
		pEdge.setState(1);
		// null & 0-length expandedOut
		assertNotNull(AtnRepairSimulator.findRepair(pEdge, dtCost, false, 2, 3, 128, 500, null));
		assertNotNull(AtnRepairSimulator.findRepair(pEdge, dtCost, false, 2, 3, 128, 500, new int[0]));

		// null _ctx uses EMPTY_FULL cleanly
		pEdge._ctx = null;
		assertNotNull(AtnRepairSimulator.findRepair(pEdge, dtCost, false, 2, 3, 128, 500, new int[1]));

		// null ATN returns null
		Parser pNullAtn = new Parser(new CommonTokenStream(new ListTokenSource(toks(T_A)))) {
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Null.g4"; }
			@Override public ATN getATN() { return null; }
		};
		assertNull(AtnRepairSimulator.findRepair(pNullAtn, dtCost, false, 2, 2, 64, 100, new int[1]));

		// Null state slot & dead-end state (empty startClosure) -> null
		ATN holeAtn = new ATN(ATNType.PARSER, T_BAD);
		holeAtn.states.add(null);
		BasicState dead = new BasicState();
		dead.stateNumber = 1;
		holeAtn.addState(dead);
		Parser pHole = makeParser(holeAtn, toks(T_A), null);
		pHole.setState(0);
		assertNull(AtnRepairSimulator.findRepair(pHole, dtCost, false, 2, 2, 64, 100, new int[1]));
		pHole.setState(1);
		assertNull(AtnRepairSimulator.findRepair(pHole, dtCost, false, 2, 2, 64, 100, new int[1]));

		// Explicit EOF AtomTransition acceptance (canAcceptEof via non-epsilon EOF match)
		Parser pEofAtom = makeParser(seqAtn, toks(), null); // input is [EOF]
		pEofAtom.setState(5); // sSemi -> Atom(T_SEMI) -> sEof -> Atom(EOF)
		AtnRepairSimulator.RepairPlan eofAtomPlan = AtnRepairSimulator.findRepair(
			pEofAtom, dtCost, false, 2, 4, 128, 500, new int[1]);
		assertNotNull(eofAtomPlan);
		assertEquals(1, eofAtomPlan.insertCount);
		assertEquals(T_SEMI, eofAtomPlan.insertTypes[0]);

		// Delete blocked by panicStopAnchor (T_SEMI) & high custom edit costs
		Parser pAnchorBlock = makeParser(seqAtn, toks(T_SEMI, T_A, T_B, T_C, T_D, T_SEMI), null);
		pAnchorBlock.setState(1); // cannot delete T_SEMI (panicStopAnchor)
		assertNull(AtnRepairSimulator.findRepair(pAnchorBlock, dtCost, true, 1, 3, 64, 100, new int[1]));
		Parser pCostBlock = makeParser(seqAtn, toks(T_B, T_A, T_B, T_C, T_D, T_SEMI), null);
		pCostBlock.setState(1);
		AtnRepairSimulator.RepairPlan highDel = AtnRepairSimulator.findRepair(pCostBlock, dtCost, true, 1, 3, 64, 100, new int[1]);
		assertNotNull(highDel);
		assertEquals(500000, highDel.totalCost);
		Parser pInsCostBlock = makeParser(seqAtn, toks(T_D, T_SEMI), null);
		pInsCostBlock.setState(3);
		AtnRepairSimulator.RepairPlan highIns = AtnRepairSimulator.findRepair(pInsCostBlock, dtCost, false, 1, 2, 64, 100, new int[1]);
		assertNotNull(highIns);
		assertEquals(500000, highIns.totalCost);

		// DecisionState (>1 transition, crossedDecision=true), recursive RuleTransition (hits MAX_RULE_DEPTH),
		// and allow-listed live sempred (true & false)
		ATN branchAtn = buildBranchAtn();

		final boolean[] pred0Result = new boolean[] { true };
		CommonTokenStream brCts = new CommonTokenStream(new ListTokenSource(toks(T_C, T_D)));
		@SuppressWarnings("deprecation")
		Parser brParser = new Parser(brCts) {
			{
				setInterpreter(new ParserATNSimulator(this, branchAtn));
				removeErrorListeners();
				_ctx = new ParserRuleContext();
			}
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) {
				return predIndex == 0 && pred0Result[0];
			}
			@Override public String getSempredText(int ruleIndex, int predIndex) {
				return predIndex == 0 ? "_input.LA(1) != 99" : "_input.LA(1) == 99";
			}
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Branch.g4"; }
			@Override public ATN getATN() { return branchAtn; }
		};
		brParser.setState(0);
		AtnRepairSimulator.RepairPlan brPlan = AtnRepairSimulator.findRepair(
			brParser, dtCost, false, 2, 2, 128, 500, new int[1]);
		assertNotNull(brPlan);
		assertEquals(1, brPlan.insertCount);

		// 2. BoundedRepairErrorStrategy remaining branches:
		//    - uninitialized stream (input.index() < 0) in recoverInline
		//    - pending plan cleared when input index moved
		//    - repairsAtCurrentIndex >= maxEdits & exhausted per-parse budget falling back to super.recoverInline
		//    - sync() while already in errorRecoveryMode, nullable probe==0 latch, missing separator sync, fallback super.sync
		//    - deleteCount == 1 extraneous range, getText throwing UnsupportedOperationException
		//    - distance suppression & already-in-recovery guards, createExactMissingSymbol on EOF with lookback & throwing LT(-1)
		List<String> errs = new ArrayList<String>();
		BoundedRepairErrorStrategy strat = new BoundedRepairErrorStrategy();
		Parser pUninit = makeParser(seqAtn, toks(T_C, T_D, T_SEMI), errs);
		pUninit.setErrorHandler(strat);
		pUninit.setState(1); // input.index() is -1 before LA(1)!
		Token insFirst = strat.recoverInline(pUninit); // latches T_B at index 0
		assertEquals(T_A, insFirst.getType());
		// Move input forward so curIdx != pendingExpectedInputIndex -> clears pending plan!
		pUninit.getInputStream().consume();
		pUninit.setState(1);
		strat.setMaxEdits(1);
		// Exhaust repairsAtCurrentIndex at curIdx=1 -> falls through to super.recoverInline!
		try {
			strat.recoverInline(pUninit);
			fail("expected InputMismatchException from super.recoverInline");
		}
		catch (InputMismatchException expected) {}
		try {
			strat.recoverInline(pUninit);
			fail("expected InputMismatchException from super.recoverInline failsafe");
		}
		catch (InputMismatchException expected) {}

		// deleteCount == 1 extraneous token message + input.getText throwing UnsupportedOperationException
		errs.clear();
		BoundedRepairErrorStrategy sOneDel = new BoundedRepairErrorStrategy();
		Parser pOneDel = makeParser(seqAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), errs);
		pOneDel.setErrorHandler(sOneDel);
		pOneDel.setState(1);
		Token matchedOne = sOneDel.recoverInline(pOneDel);
		assertEquals(T_A, matchedOne.getType());
		assertTrue(errs.get(0).contains("extraneous input"));

		// UnsupportedOperationException from getText(Token, Token) & LT(-1) in createExactMissingSymbol
		errs.clear();
		CommonTokenStream throwingCts = new CommonTokenStream(new ListTokenSource(toks(T_BAD, T_BAD, T_A, T_B, T_C, T_D, T_SEMI))) {
			@Override public String getText(Object start, Object stop) { throw new UnsupportedOperationException("no text"); }
		};
		Parser pThrow = makeParser(seqAtn, toks(T_A), errs);
		pThrow.setInputStream(throwingCts);
		pThrow._ctx = new ParserRuleContext();
		BoundedRepairErrorStrategy sThrow = new BoundedRepairErrorStrategy();
		pThrow.setErrorHandler(sThrow);
		pThrow.setState(1);
		assertEquals(T_A, sThrow.recoverInline(pThrow).getType());
		assertEquals(1, errs.size());

		// createExactMissingSymbol on EOF with lookback LT(-1) AND throwing LT(-1)
		CommonTokenStream eofCts = new CommonTokenStream(new ListTokenSource(toks(T_A)));
		eofCts.consume(); // now at EOF, LT(-1) is T_A!
		Parser pAtEof = makeParser(seqAtn, toks(T_A), null);
		pAtEof.setInputStream(eofCts);
		pAtEof._ctx = new ParserRuleContext();
		BoundedRepairErrorStrategy sEof = new BoundedRepairErrorStrategy();
		pAtEof.setErrorHandler(sEof);
		pAtEof.setState(5); // expects T_SEMI before EOF -> missing T_SEMI at EOF uses lookback T_A
		Token missAtEof = sEof.recoverInline(pAtEof);
		assertEquals(T_SEMI, missAtEof.getType());

		CommonTokenStream throwLtCts = new CommonTokenStream(new ListTokenSource(toks())) {
			@Override public Token LT(int k) {
				if (k < 0) throw new UnsupportedOperationException("no lookback");
				return super.LT(k);
			}
		};
		Parser pThrowLt = makeParser(seqAtn, toks(), null);
		pThrowLt.setInputStream(throwLtCts);
		pThrowLt._ctx = new ParserRuleContext();
		BoundedRepairErrorStrategy sThrowLt = new BoundedRepairErrorStrategy();
		pThrowLt.setErrorHandler(sThrowLt);
		pThrowLt.setState(5);
		assertEquals(T_SEMI, sThrowLt.recoverInline(pThrowLt).getType());
	}

	private static ATN buildBranchAtn() {
		ATN branchAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState rs = new RuleStartState();
		RuleStopState re = new RuleStopState();
		rs.stopState = re;
		org.antlr.v4.runtime.atn.BasicBlockStartState dec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState decEnd = new org.antlr.v4.runtime.atn.BlockEndState();
		dec.endState = decEnd;
		BasicState sTrue = new BasicState();
		BasicState sFalse = new BasicState();
		BasicState sAfter = new BasicState();
		addStates(branchAtn, 0, rs, dec, sTrue, sFalse, decEnd, sAfter, re);
		dec.decision = 0;
		branchAtn.decisionToState.add(dec);
		rs.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new PredicateTransition(sTrue, 0, 0, false));
		dec.addTransition(new PredicateTransition(sFalse, 0, 1, false));
		dec.addTransition(new RuleTransition(rs, 0, 0, decEnd)); // left-recursive cycle hits MAX_RULE_DEPTH!
		sTrue.addTransition(new AtomTransition(decEnd, T_A));
		sFalse.addTransition(new AtomTransition(decEnd, T_B));
		decEnd.addTransition(new AtomTransition(sAfter, T_C));
		sAfter.addTransition(new AtomTransition(re, T_D));
		branchAtn.ruleToStartState = new RuleStartState[] { rs };
		branchAtn.ruleToStopState = new RuleStopState[] { re };
		return branchAtn;
	}

	@Test
	public void testBoundedRepairSyncSuppressionAndBudgetExhaustion() {
		ATN seqAtn = buildSequenceAtn(false);
		ATN branchAtn = buildBranchAtn();
		List<String> errs = new ArrayList<String>();
		// sync() paths: already in errorRecoveryMode, nullable probe==0 latch (first & second), fallback super.sync
		BoundedRepairErrorStrategy sSync = new BoundedRepairErrorStrategy();
		Parser pSync2 = makeParser(branchAtn, toks(T_BAD, T_BAD, T_BAD), errs);
		pSync2.setErrorHandler(sSync);
		sSync.beginErrorCondition(pSync2);
		sSync.sync(pSync2); // already in error recovery -> immediate return
		sSync.endErrorCondition(pSync2);
		// Nullable decision state for probe == 0
		ATN nullAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState nStart = new RuleStartState();
		org.antlr.v4.runtime.atn.BasicBlockStartState nBlk = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		org.antlr.v4.runtime.atn.BlockEndState nEnd = new org.antlr.v4.runtime.atn.BlockEndState();
		BasicState nA = new BasicState();
		RuleStopState nStop = new RuleStopState();
		nStart.stopState = nStop;
		nBlk.endState = nEnd;
		addStates(nullAtn, 0, nStart, nBlk, nA, nEnd, nStop);
		nBlk.decision = 0;
		nullAtn.decisionToState.add(nBlk);
		nStart.addTransition(new EpsilonTransition(nBlk));
		nBlk.addTransition(new EpsilonTransition(nA));
		nBlk.addTransition(new EpsilonTransition(nEnd));
		nA.addTransition(new AtomTransition(nEnd, T_A));
		nEnd.addTransition(new EpsilonTransition(nStop));
		nullAtn.ruleToStartState = new RuleStartState[] { nStart };
		nullAtn.ruleToStopState = new RuleStopState[] { nStop };
		nullAtn.clearDFA();
		Parser pNullSync = makeParser(nullAtn, toks(T_B), null);
		pNullSync.setErrorHandler(sSync);
		pNullSync.setState(1); // nBlk: nullable, LA(1)=T_B -> probe == 0
		sSync.sync(pNullSync); // latches nextTokensContext
		assertNotNull(sSync.nextTokensContext);
		sSync.sync(pNullSync); // already latched -> preserves
		// Unrepairable sync falls back to super.sync (state 1 is BasicState -> sync no-ops after findRepair returns null)
		Parser pFallbackSync = makeParser(seqAtn, toks(T_BAD, T_BAD, T_BAD, T_BAD, T_BAD), null);
		pFallbackSync.setErrorHandler(sSync);
		pFallbackSync.setState(1);
		sSync.reset(pFallbackSync);
		sSync.sync(pFallbackSync);
		assertEquals(T_BAD, pFallbackSync.getInputStream().LA(1));
		assertTrue(sSync.getTotalNodesExpandedThisParse() > 0);

		// Distance suppression & already-in-error-recovery guards on reportExtraneousRange/reportSubstitutionError/reportPlannedMissingToken
		List<String> supErrs = new ArrayList<String>();
		BoundedRepairErrorStrategy supStrat = new BoundedRepairErrorStrategy();
		supStrat.setMinErrorDistance(100);
		Parser pSup = makeParser(seqAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), supErrs);
		pSup.setErrorHandler(supStrat);
		pSup.setState(1);
		supStrat.recoverInline(pSup); // first error emitted at idx 0
		assertEquals(1, supErrs.size());
		// Trigger substitution right at idx 0 -> suppressed by distance!
		Parser pSupSub = makeParser(seqAtn, toks(T_BAD, T_B, T_C, T_D, T_SEMI), supErrs);
		pSupSub.setErrorHandler(supStrat);
		pSupSub.setState(1);
		assertEquals(T_A, supStrat.recoverInline(pSupSub).getType());
		assertEquals(1, supErrs.size()); // distance-suppressed!
		// Trigger missing right at idx 0 while already in error recovery -> early return in reportPlannedMissingToken!
		Parser pSupMiss = makeParser(seqAtn, toks(T_C, T_D, T_SEMI), supErrs);
		pSupMiss.setErrorHandler(supStrat);
		pSupMiss.setState(1);
		assertEquals(T_A, supStrat.recoverInline(pSupMiss).getType());
		assertEquals(1, supErrs.size());
		// Already in error recovery on reportExtraneousRange
		Parser pSupDel = makeParser(seqAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), supErrs);
		pSupDel.setErrorHandler(supStrat);
		pSupDel.setState(1);
		assertEquals(T_A, supStrat.recoverInline(pSupDel).getType());
		assertEquals(1, supErrs.size());

		// Budget exhaustion (remainingBudget <= 0) skips repair search and delegates to super.recoverInline
		BoundedRepairErrorStrategy tinyBudget = new BoundedRepairErrorStrategy();
		tinyBudget.setMaxEdits(4);
		tinyBudget.setMaxExpandedNodes(128);
		tinyBudget.setMaxTotalRepairNodesPerParse(256);
		for (int i = 0; i < 30 && tinyBudget.getTotalNodesExpandedThisParse() < 256; i++) {
			Parser pBurn = makeParser(branchAtn, toks(T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD), null);
			pBurn.getInputStream().seek(i % 4);
			pBurn.setErrorHandler(tinyBudget);
			pBurn.setState(0);
			try {
				tinyBudget.recoverInline(pBurn);
				fail("expected InputMismatchException");
			}
			catch (InputMismatchException expected) {
				assertEquals(T_BAD, expected.getOffendingToken().getType());
			}
			tinyBudget.endErrorCondition(pBurn);
		}
		assertTrue(tinyBudget.getTotalNodesExpandedThisParse() >= 256);
		Parser pAfterBudget = makeParser(seqAtn, toks(T_BAD, T_A, T_B, T_C, T_D, T_SEMI), null);
		pAfterBudget.setErrorHandler(tinyBudget);
		pAfterBudget.setState(1);
		// remainingBudget <= 0 -> falls through to super.recoverInline (single-token deletion of T_BAD -> T_A!)
		assertEquals(T_A, tinyBudget.recoverInline(pAfterBudget).getType());
	}

	@Test
	public void testRepairSimulatorEdgeBranchesAndSearchTableKeys() {
		// 1. AtnRepairSearchTable zero-key clamping (L193, L232), wildcard unclosedClosers (L395), candidate cap (L417)
		PredictionContext emptyCtx = PredictionContext.EMPTY_FULL;
		// Compute stateNum such that stateNum * 0x9E3779B9 == emptyCtx.hashCode() (mod 2^32)
		int invGolden = 0x144CBC89; // 0x9E3779B9 * 0x144CBC89 == 1 (mod 2^32)
		int zeroState = emptyCtx.hashCode() * invGolden;
		PrecNode cancelPrec = new PrecNode((zeroState << 16) - 17, null);
		assertEquals(1L, AtnRepairSearchTable.configVisitKey(zeroState, emptyCtx, cancelPrec));
		ClosureResult emptyClosure = new ClosureResult(new SimConfig[0], 0, false, false, false);
		SearchNode zeroNode = new SearchNode(emptyClosure, 0, 0, 0, 0, 0, 0, 0, null, 0, false, false, false, 0);
		assertEquals(1L, AtnRepairSearchTable.stateKey(zeroNode));

		ATN wildAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState wStart = new RuleStartState();
		RuleStopState wStop = new RuleStopState();
		wStart.stopState = wStop;
		addStates(wildAtn, 0, wStart, wStop);
		wStart.addTransition(new AtomTransition(wStop, Token.EOF)); // < MIN_USER_TOKEN_TYPE
		wStart.addTransition(new WildcardTransition(wStop));
		wildAtn.ruleToStartState = new RuleStartState[] { wStart };
		wildAtn.ruleToStopState = new RuleStopState[] { wStop };
		ClosureResult wildClosure = new ClosureResult(
			new SimConfig[] { new SimConfig(wStart, emptyCtx, null, 0, false) }, 1, false, false, false);
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		long[] unclosed = new long[] { 1L << T_RP };
		int[] dstOne = new int[1];
		assertEquals(1, AtnRepairSearchTable.collectInsertCandidates(wildClosure, wildAtn, null, unclosed, dt, dstOne));
		assertEquals(T_RP, dstOne[0]);
		int[] dstFour = new int[4];
		assertTrue(AtnRepairSearchTable.collectInsertCandidates(wildClosure, wildAtn, null, null, dt, dstFour) >= 1);

		// 2. stepToken seedCount == MAX_CONFIGS_PER_NODE (L336: 18 states x 2 T_A edges = 36 > 32)
		// & closeRuleStop work-queue saturation tail == 128 (L366) & non-RuleStartState RuleTransition target (L485)
		ATN fanAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState fStart = new RuleStartState();
		RuleStopState fStop = new RuleStopState();
		fStart.stopState = fStop;
		BasicState fAfter = new BasicState();
		addStates(fanAtn, 0, fStart, fStop, fAfter);
		fAfter.addTransition(new AtomTransition(fStop, T_B));
		for (int i = 0; i < 18; i++) {
			BasicState br = new BasicState();
			addStates(fanAtn, 0, br);
			fStart.addTransition(new EpsilonTransition(br));
			br.addTransition(new AtomTransition(fAfter, T_A));
			br.addTransition(new AtomTransition(fAfter, T_A));
		}
		fanAtn.ruleToStartState = new RuleStartState[] { fStart };
		fanAtn.ruleToStopState = new RuleStopState[] { fStop };
		Parser pFan = makeParser(fanAtn, toks(T_BAD, T_A, T_B), null);
		pFan.setState(0);
		assertEquals(1, AtnRepairSimulator.findRepair(pFan, dt, false, 1, 2, 64, 64, new int[1]).deleteCount);

		// Work queue overflow inside closeRuleStop (128 epsilon edges -> RuleStopState returning via callSite)
		ATN qAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState qr0 = new RuleStartState();
		RuleStopState qe0 = new RuleStopState();
		RuleStartState qr1 = new RuleStartState();
		RuleStopState qe1 = new RuleStopState();
		BasicState callSite = new BasicState();
		BasicState follow = new BasicState();
		BasicState nonRuleTarget = new BasicState();
		qr0.stopState = qe0;
		qr1.stopState = qe1;
		addStates(qAtn, 0, qr0, qe0, callSite, follow);
		addStates(qAtn, 1, qr1, qe1, nonRuleTarget);
		RuleTransition rtCall = new RuleTransition(qr1, 1, 0, follow);
		callSite.addTransition(rtCall);
		qr0.addTransition(new EpsilonTransition(callSite));
		for (int i = 0; i < 127; i++) {
			BasicState pad = new BasicState();
			addStates(qAtn, 1, pad);
			qr1.addTransition(new EpsilonTransition(pad));
		}
		qr1.addTransition(new EpsilonTransition(qe1));
		follow.addTransition(new AtomTransition(qe0, T_B));
		qAtn.ruleToStartState = new RuleStartState[] { qr0, qr1 };
		qAtn.ruleToStopState = new RuleStopState[] { qe0, qe1 };
		Parser pQ = makeParser(qAtn, toks(T_B), null);
		pQ._ctx = new ParserRuleContext(new ParserRuleContext(null, -1), callSite.stateNumber);
		pQ.setState(qr1.stateNumber);
		int[] qExpanded = new int[1];
		assertNull(AtnRepairSimulator.findRepair(pQ, dt, false, 1, 1, 16, 16, qExpanded));
		assertEquals(0, qExpanded[0]);
		// Non-RuleStartState target on RuleTransition (L485 false branch)
		rtCall.target = nonRuleTarget;
		nonRuleTarget.addTransition(new AtomTransition(qe1, T_A));
		pQ._ctx = new ParserRuleContext();
		pQ.setState(qr0.stateNumber);
		int[] nrExpanded = new int[1];
		AtnRepairSimulator.RepairPlan nrPlan = AtnRepairSimulator.findRepair(pQ, dt, false, 1, 1, 16, 16, nrExpanded);
		assertNotNull(nrPlan);
		assertEquals(0, nrPlan.deleteCount);
		assertEquals(1, nrPlan.insertCount);
		assertEquals(T_A, nrPlan.insertTypes[0]);
		assertTrue(nrExpanded[0] > 0);
		// Out-of-bounds returnState (L428)
		follow.stateNumber = 999;
		pQ._ctx = new ParserRuleContext(new ParserRuleContext(null, -1), callSite.stateNumber);
		pQ.setState(qe1.stateNumber);
		assertNull(AtnRepairSimulator.findRepair(pQ, dt, false, 1, 2, 16, 16, new int[1]));
		follow.stateNumber = -2;
		assertNull(AtnRepairSimulator.findRepair(pQ, dt, false, 1, 2, 16, 16, new int[1]));

		// 3. Deterministic VISIT_UPDATE (L109: two equal-editCount paths to same state, 2nd strictly cheaper!)
		// + crossedDecision & non-straight-line in expandInserts (L285) + MAX_VISITED_ENTRIES saturation (L109)
		ATN updAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState uStart = new RuleStartState();
		BasicBlockStartState uDec = new BasicBlockStartState();
		BlockEndState uEnd = new BlockEndState();
		BasicState uMid1 = new BasicState();
		BasicState uMid2 = new BasicState();
		BasicState uJoin = new BasicState();
		RuleStopState uStop = new RuleStopState();
		uStart.stopState = uStop;
		uDec.endState = uEnd;
		addStates(updAtn, 0, uStart, uDec, uMid1, uMid2, uJoin, uEnd, uStop);
		uDec.decision = 0;
		updAtn.decisionToState.add(uDec);
		// Path 1: T_B (cost 1) -> uMid1 -> T_A (cost 10) -> uJoin (total 11, editCount=2)
		// Path 2: T_C (cost 2) -> uMid2 -> T_D (cost 1) -> uJoin (total 3 < 11, editCount=2 -> VISIT_UPDATE!)
		uStart.addTransition(new EpsilonTransition(uDec));
		uDec.addTransition(new AtomTransition(uMid1, T_B));
		uDec.addTransition(new AtomTransition(uMid2, T_C));
		uMid1.addTransition(new AtomTransition(uJoin, T_A));
		uMid2.addTransition(new AtomTransition(uJoin, T_D));
		// After uJoin, loop back to uDec via multiple tokens so 4-edit search saturates >512 visited entries!
		uJoin.addTransition(new AtomTransition(uDec, T_SEMI));
		uJoin.addTransition(new AtomTransition(uDec, T_LP));
		uJoin.addTransition(new AtomTransition(uDec, T_RP));
		uJoin.addTransition(new AtomTransition(uEnd, T_BAD));
		uEnd.addTransition(new EpsilonTransition(uStop));
		updAtn.ruleToStartState = new RuleStartState[] { uStart };
		updAtn.ruleToStopState = new RuleStopState[] { uStop };
		DelimiterRecoveryTable costDt = DelimiterRecoveryTable.builder()
			.editCost(T_B, 1, 1).editCost(T_A, 10, 10).editCost(T_C, 2, 2).editCost(T_D, 1, 1).build();
		Parser pUpd = makeParser(updAtn, toks(T_SEMI, T_B, T_A, T_SEMI, T_B, T_A), null);
		pUpd.setState(uStart.stateNumber);
		assertNotNull(AtnRepairSimulator.findRepair(pUpd, costDt, false, 2, 2, 128, 128, new int[1]));
		// Saturate MAX_VISITED_ENTRIES (512) with impossible shift horizon
		Parser pSat = makeParser(updAtn, toks(T_BAD, T_BAD, T_BAD, T_BAD, T_BAD, T_BAD), null);
		pSat.setState(uStart.stateNumber);
		assertNull(AtnRepairSimulator.findRepair(pSat, costDt, false, 4, 5, 2500, 2500, new int[1]));
	}
}
