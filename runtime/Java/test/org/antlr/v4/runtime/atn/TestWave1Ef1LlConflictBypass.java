/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.BitSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Wave 1 {@code EF1}: eliminated-predicate local exact conflict
 * encoding and zero-double-walk LL {@code WALK_SLL_CONFLICT} bypass into
 * {@code ShadowFullDFA}.
 */
public class TestWave1Ef1LlConflictBypass {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;

	@Test
	public void ef1EncodeTargetEliminatedPredLocalExactAndLlConflictBypassPaths() {
		// 1. encodeTarget: eliminated-predicate local exact conflict -> unconditional accept in both LL & SLL
		ATN atn = TestF20FlatParserDfaTable.buildMultiTokenAtn();
		DFA dfa = atn.decisionToDFA[0];
		ATNConfigSet roEmpty = new ATNConfigSet().clone(true);
		DFAState s0 = new DFAState(dfa, roEmpty);
		DFAState s1 = new DFAState(dfa, roEmpty);

		// Config set with hasSemanticContext=true (so setAcceptState withheld FLAG_LOCAL_EXACT_CONFLICT),
		// but predicates == null (simplified away), !dipsIntoOuterContext, exactConflict=true
		ATNConfigSet elimPredCfg = new ATNConfigSet();
		elimPredCfg.add(ATNConfig.create(atn.decisionToState.get(0), 2, PredictionContext.EMPTY_LOCAL,
			new SemanticContext.Predicate(0, 0, false)));
		BitSet exactBits = new BitSet();
		exactBits.set(2);
		exactBits.set(3);
		elimPredCfg.setConflictInfo(new ConflictInfo(exactBits, true));
		DFAState accElimLocalExact = new DFAState(dfa, elimPredCfg.clone(true));
		accElimLocalExact.setAcceptState(new AcceptStateInfo(2));
		assertFalse("setAcceptState withholds FLAG_LOCAL_EXACT_CONFLICT when hasSemanticContext=true",
			accElimLocalExact.isLocalExactConflict());

		// Mutable config set -> EDGE_BAIL
		ATNConfigSet mutableCfg = new ATNConfigSet();
		DFAState accMutable = new DFAState(dfa, mutableCfg);
		accMutable.setAcceptState(new AcceptStateInfo(1));

		// Conflicted/invalid (unconf <= 0) with conflictInfo == null -> EDGE_BAIL
		ATNConfigSet noConflictInfoCfg = new ATNConfigSet();
		noConflictInfoCfg.add(ATNConfig.create(atn.decisionToState.get(0), 1, PredictionContext.EMPTY_LOCAL));
		noConflictInfoCfg.add(ATNConfig.create(atn.decisionToState.get(0), 2, PredictionContext.EMPTY_LOCAL));
		DFAState accNullConflictInfo = new DFAState(dfa, noConflictInfoCfg.clone(true));
		accNullConflictInfo.setAcceptState(new AcceptStateInfo(ATN.INVALID_ALT_NUMBER));

		s0.setTarget(TOK_A, s1);
		s1.setTarget(TOK_B, accElimLocalExact);
		s1.setTarget(TOK_C, accMutable);
		s1.setTarget(TOK_D, accNullConflictInfo);
		dfa.s0.set(s0);

		FlatParserDfaTable tbl = FlatParserDfaBuilder.build(atn, dfa, s0, 2);
		assertNotNull(tbl);
		assertFalse("Eliminated-pred local exact conflict must NOT set hasSllConflicts", tbl.hasSllConflicts);
		assertEquals(2, tbl.walkMulti(TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_B), TOK_A, 0, false));
		assertEquals(2, tbl.walkMulti(TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_B), TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_C), TOK_A, 0, true));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_D), TOK_A, 0, true));

		// 2. End-to-end LL mode WALK_SLL_CONFLICT bypass (cold shadow miss -> warm ShadowFullDFA hit,
		//    plus guard-failed paths: enable_global_context_dfa, custom subclass, and tryFastSll return 0)
		ATN conflictAtn = buildContextSensitiveConflictAtn();
		CommonTokenStream streamConflict = TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_B, TOK_D);
		Parser p = TestF20FlatParserDfaTable.dummyParser(conflictAtn, streamConflict);
		ParserATNSimulator sim = new ParserATNSimulator(p, conflictAtn);
		// Caller 1 invokes rule 1 (followed by TOK_C); caller 2 invokes rule 1 (followed by TOK_D)
		int inv1 = findRuleTransitionState(conflictAtn, 0, 1);
		int inv2 = findRuleTransitionState(conflictAtn, 2, 1);
		ParserRuleContext ctx1 = new ParserRuleContext(ParserRuleContext.emptyContext(), inv1);
		ParserRuleContext ctx2 = new ParserRuleContext(ParserRuleContext.emptyContext(), inv2);

		// Populate SLL DFA on conflicting input (TOK_A, TOK_B, TOK_D) -> k=3 SLL-only conflict (alt 1 vs alt 2)
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(streamConflict, 0, ctx1));
		DFA cDfa = conflictAtn.decisionToDFA[0];
		FlatParserDfaTable conflictFlat = FlatParserDfaBuilder.build(conflictAtn, cDfa, cDfa.s0.get(), 1);
		assertNotNull(conflictFlat);
		assertTrue(conflictFlat.hasSllConflicts);
		assertEquals(-FlatParserDfaTable.GUARD_RETURN_BASE, conflictFlat.walkMulti(streamConflict, TOK_A, 0, false));
		assertEquals(1, conflictFlat.walkMulti(streamConflict, TOK_A, 0, true));
		conflictAtn.getOptRegistry().publishFlatTable(0, conflictFlat);

		// Switch to LL: first call -> cold shadow miss -> builds ShadowFullDFA; second call -> warm ShadowFullDFA hit!
		// Under ctx1 (caller expects TOK_C), alt 1 dies on TOK_D -> alt 2 wins;
		// Under ctx2 (caller expects TOK_D then EOF), alt 1 matches TOK_D + EOF -> alt 1 wins!
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim.adaptivePredict(streamConflict, 0, ctx1));
		assertEquals(1, sim.adaptivePredict(streamConflict, 0, ctx2));
		assertEquals(2, sim.adaptivePredict(streamConflict, 0, ctx1));
		assertEquals(1, sim.adaptivePredict(streamConflict, 0, ctx2));
		// tryFastSll in LL mode returns 0 immediately on WALK_SLL_CONFLICT without live double-walk
		assertEquals(0, sim.tryFastSll(streamConflict, 0));

		// Guard-failed fallback: enable_global_context_dfa = true
		sim.enable_global_context_dfa = true;
		assertEquals(2, sim.adaptivePredict(streamConflict, 0, ctx1));
		assertEquals(1, sim.adaptivePredict(streamConflict, 0, ctx2));
		sim.enable_global_context_dfa = false;

		// Guard-failed fallback: custom ParserATNSimulator subclass (!isBaseSimulator)
		ParserATNSimulator subSim = new ParserATNSimulator(p, conflictAtn) { };
		subSim.setPredictionMode(PredictionMode.LL);
		assertEquals(2, subSim.adaptivePredict(streamConflict, 0, ctx1));
		assertEquals(1, subSim.adaptivePredict(streamConflict, 0, ctx2));

		// Guard-failed fallback: treat_sllk1_conflict_as_ambiguity on EOF must bypass EF1 ShadowFullDFA and delegate to execDFA
		ATN eofAtn = buildContextSensitiveConflictAtn();
		CommonTokenStream streamEof = TestF20FlatParserDfaTable.tokensOf();
		Parser pEof = TestF20FlatParserDfaTable.dummyParser(eofAtn, streamEof);
		ParserATNSimulator simEof = new ParserATNSimulator(pEof, eofAtn);
		simEof.setPredictionMode(PredictionMode.LL);
		simEof.treat_sllk1_conflict_as_ambiguity = true;
		try {
			ParserSimulatorColdSupport.handleFlatSllConflict(
				simEof, eofAtn.decisionToDFA[0], conflictFlat, streamEof, ctx1, FlatParserDfaTable.WALK_SLL_CONFLICT);
			org.junit.Assert.fail("Expected execDFA fallback to throw NoViableAltException on EOF");
		}
		catch (org.antlr.v4.runtime.NoViableAltException expected) {
			org.junit.Assert.assertNull("EF1 bypass must NOT allocate ShadowFullDFA when treat_sllk1_conflict_as_ambiguity is set on EOF",
				eofAtn.shadowFullDfas);
		}
	}

	/**
	 * Grammar with k=2 SLL conflict resolved by caller context:
	 *   r0 : r1 TOK_C ;
	 *   r2 : r1 TOK_D ;
	 *   r1 : TOK_A TOK_B           // alt 1 (exits into caller -> TOK_C)
	 *      | TOK_A TOK_B TOK_D ;   // alt 2 (consumes TOK_D locally)
	 */
	private static ATN buildContextSensitiveConflictAtn() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState r0 = b.rule(0);
		RuleStartState r1 = b.rule(1);
		RuleStartState r2 = b.rule(2);

		BasicState r0Call = b.basic(0), r0After = b.basic(0);
		ATNTestHelpers.eps(r0, r0Call);
		r0Call.addTransition(new RuleTransition(r1, 1, 0, r0After));
		ATNTestHelpers.atom(r0After, r0.stopState, TOK_C);

		BasicState r2Call = b.basic(2), r2After = b.basic(2);
		ATNTestHelpers.eps(r2, r2Call);
		r2Call.addTransition(new RuleTransition(r1, 1, 0, r2After));
		ATNTestHelpers.atom(r2After, r2.stopState, TOK_D);

		BasicBlockStartState blk = b.block(1);
		ATNTestHelpers.eps(r1, blk);
		// alt 1: TOK_A TOK_B -> stop
		BasicState a1s0 = b.basic(1), a1s1 = b.basic(1);
		ATNTestHelpers.eps(blk, a1s0);
		ATNTestHelpers.atom(a1s0, a1s1, TOK_A);
		ATNTestHelpers.atom(a1s1, blk.endState, TOK_B);
		// alt 2: TOK_A TOK_B TOK_D -> stop
		BasicState a2s0 = b.basic(1), a2s1 = b.basic(1), a2s2 = b.basic(1);
		ATNTestHelpers.eps(blk, a2s0);
		ATNTestHelpers.atom(a2s0, a2s1, TOK_A);
		ATNTestHelpers.atom(a2s1, a2s2, TOK_B);
		ATNTestHelpers.atom(a2s2, blk.endState, TOK_D);
		ATNTestHelpers.eps(blk.endState, r1.stopState);
		ATNTestHelpers.eps(r1.stopState, r0After);
		ATNTestHelpers.eps(r1.stopState, r2After);
		return b.build();
	}

	private static int findRuleTransitionState(ATN atn, int callerRule, int targetRule) {
		for (ATNState s : atn.states) {
			if (s != null && s.ruleIndex == callerRule && s.getNumberOfTransitions() > 0) {
				Transition t = s.transition(0);
				if (t instanceof RuleTransition && ((RuleTransition) t).ruleIndex == targetRule) {
					return s.stateNumber;
				}
			}
		}
		throw new AssertionError("Missing RuleTransition from " + callerRule + " to " + targetRule);
	}
}
