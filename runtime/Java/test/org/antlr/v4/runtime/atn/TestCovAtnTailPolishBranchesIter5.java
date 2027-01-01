/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 tail branch polish across {@link ATN}, {@link ATNCacheSupport},
 * {@link ATNState}, {@link StaticParserDfaSupport}, {@link FlatParserDfaTable},
 * {@link ParserSimulatorColdSupport}, {@link LexerATNSimulator},
 * {@link LexerKeywordTable}, {@link LexerActionExecutor},
 * {@link LexerStaticFastPathAnalyzer}, {@link ConflictDetector},
 * {@link PredictionMode}, and {@link LL1Analyzer}.
 */
public class TestCovAtnTailPolishBranchesIter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildSimpleParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		dec.endState = end;
		addState(atn, dec, 0);
		addState(atn, end, 0);
		atn.defineDecisionState(dec);
		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		addState(atn, a1, 0);
		addState(atn, a2, 0);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		return atn;
	}

	private static ATN buildSimpleLexerAtn(int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		TokensStartState m0 = new TokensStartState();
		addState(atn, m0, -1);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicState b0 = new BasicState();
		addState(atn, b0, 0);
		m0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new RangeTransition(b0, 'a', 'z'));
		b0.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		DFA d0 = new DFA(m0, 0);
		atn.modeToDFA = new DFA[] { d0 };
		atn.decisionToDFA = new DFA[] { d0 };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		return atn;
	}

	@Test
	public void testAtnCacheSupportStateStaticParserDfaAndFlatParserTableBranches() {
		// 1. ATN L539, L557, L574 (evictorActive && optRegistry == null), L657, L674.
		ATN pAtn = buildSimpleParserAtn();
		pAtn.evictorActive = true;
		pAtn.optRegistry = null;
		pAtn.onDfaStateAdded(0);
		pAtn.onDfaStateAdded(pAtn.decisionToDFA[0]);
		pAtn.onLexerModeAccessed(0);
		pAtn.evictorActive = false;

		ATN lAtn = buildSimpleLexerAtn(4);
		DFA lDfa = lAtn.modeToDFA[0];
		lDfa.clear(); // clearEpoch == 1 so null modeToDFA[0] (epoch 0) mismatches!
		DFAState ls0 = new DFAState(lDfa, new ATNConfigSet());
		LexerPredEdgeTable pt = lAtn.getOrCreateLexerPredEdgeTable(0, ls0, lDfa.getClearEpoch());
		assertNotNull(pt);
		assertNull(lAtn.getLexerPredEdgeTable(-1, ls0));
		assertNull(lAtn.getLexerPredEdgeTable(9, ls0));
		assertNull(lAtn.getLexerPredEdgeTable(0, new DFAState(lDfa, new ATNConfigSet()), lDfa.getClearEpoch()));
		assertNull(lAtn.getLexerPredEdgeTable(0, ls0, lDfa.getClearEpoch() + 1));
		lAtn.modeToDFA[0] = null;
		assertNull(lAtn.getLexerPredEdgeTable(0, ls0));

		// 2. ATNCacheSupport L79 (modeToDFA mismatch on clearDFA) & L169 (removeState with shorter snapshot) + ATN.getCachedState L737.
		lAtn.modeToDFA = new DFA[0];
		lAtn.clearDFA();
		assertEquals(1, lAtn.modeToDFA.length);
		assertEquals(pAtn.states.get(0), pAtn.getCachedState(0));
		ATNState[] savedSnap = pAtn.statesSnapshot;
		pAtn.statesSnapshot = new ATNState[0];
		assertEquals(pAtn.states.get(0), pAtn.getCachedState(0));
		BasicState tempSt = new BasicState();
		addState(pAtn, tempSt, 0);
		pAtn.statesSnapshot = new ATNState[0];
		pAtn.removeState(tempSt);
		assertNull(pAtn.states.get(tempSt.stateNumber));
		pAtn.statesSnapshot = savedSnap;
		try {
			pAtn.getCachedState(-1);
			fail("expected IndexOutOfBoundsException for negative stateNumber");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		pAtn.statesSnapshot = null;
		assertEquals(pAtn.states.get(0), pAtn.getCachedState(0));
		pAtn.freezeStatesSnapshot();

		// 3. StaticParserDfaSupport L77 (null atn, null source, lexer ATN).
		StaticParserDfaSupport.BlobSource dummyBlob = new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		};
		StaticParserDfaSupport.register(null, dummyBlob);
		StaticParserDfaSupport.register(pAtn, null);
		StaticParserDfaSupport.register(lAtn, dummyBlob);
		assertFalse(lAtn.getOptRegistry().isAotParserRegistered());

		// 4. ATNState L592 (RuleStopState.freezeOptimizedTransitions pureLeaf == false vs BasicState pureLeaf == true).
		RuleStopState rsEmpty = new RuleStopState();
		rsEmpty.freezeOptimizedTransitions();
		assertFalse(rsEmpty.pureLeaf);
		BasicState leaf = new BasicState();
		leaf.addTransition(new AtomTransition(rsEmpty, 1));
		leaf.freezeOptimizedTransitions();
		assertTrue(leaf.pureLeaf);

		// 5. FlatParserDfaTable L361 (st == null, dfa == null, precDfa) & L417 (tIdx < 0, >= clsLen).
		FlatParserDfaTable tbl = new FlatParserDfaTable(
			new byte[] { 0, 0, 0 }, new short[] { -1, 1, 1 }, new short[] { -1, -1 }, 0, 1, 1, false, false);
		CommonTokenStream ctsHi = new CommonTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(99, "x"))));
		assertEquals(1, ctsHi.LA(1));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(ctsHi, 1, 0, false));
		CommonTokenStream ctsNeg = new CommonTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(-5, "y"))));
		assertEquals(1, ctsNeg.LA(1));
		assertEquals(FlatParserDfaTable.EDGE_BAIL, tbl.walkMulti(ctsNeg, 1, 0, false));
		StarLoopEntryState precSt = new StarLoopEntryState();
		precSt.precedenceRuleDecision = true;
		precSt.atn = pAtn;
		DFA precDfa = new DFA(precSt, 0);
		AtnOptRegistry pReg = pAtn.getOptRegistry();
		pReg.flatAtnQuiescent = true;
		FlatParserDfaTable.onParserEdgeAdded(pReg, precDfa); // st == null
		pReg.getOrCreateFlatParserState();
		FlatParserDfaTable.onParserEdgeAdded(pReg, precDfa); // isPrecedenceDfa == true
		FlatParserDfaTable.onParserEdgeAdded(pReg, null);    // dfa == null

		// 6. ParserSimulatorColdSupport L69, L72, L73, L77, L80, L122, L128.
		ATN coldAtn = buildSimpleParserAtn();
		CommonTokenStream abCts = new CommonTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(Token.EOF, ""))));
		assertEquals(1, abCts.LA(1));
		Parser mockParser = new Parser(abCts) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "M.g4"; }
			@Override public ATN getATN() { return coldAtn; }
		};
		ParserATNSimulator sim = new ParserATNSimulator(mockParser, coldAtn);
		DFA d0 = coldAtn.decisionToDFA[0];
		// Guarded flatAlt with optRegistry == null (L77) & with mismatched ownerToken (L80) & null flat (L73).
		coldAtn.optRegistry = null;
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			sim, d0, tbl, abCts, ParserRuleContext.EMPTY, -FlatParserDfaTable.GUARD_RETURN_BASE));
		FlatParserDfaTable otherTbl = new FlatParserDfaTable(
			new byte[] { 0, 0, 0 }, new short[] { -1, -2, -3 }, new short[] { -1, -1 }, 0, 1, 1, false, false);
		MultiHopContextGuard.FlatGuardSet wrongOwnerGs = new MultiHopContextGuard.FlatGuardSet(
			otherTbl, new MultiHopContextGuard[0], new int[0]);
		coldAtn.getOptRegistry().publishFlatTableWithGuards(0, tbl, wrongOwnerGs);
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			sim, d0, tbl, abCts, ParserRuleContext.EMPTY, -FlatParserDfaTable.GUARD_RETURN_BASE));
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			sim, d0, null, abCts, ParserRuleContext.EMPTY, -FlatParserDfaTable.GUARD_RETURN_BASE));
		// Guard fallback replay with s0 != null and parser != null vs parser == null & custom subclass (L69, L72, L122, L128).
		d0.s0full.set(new DFAState(d0, new ATNConfigSet().clone(true)));
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			sim, d0, tbl, abCts, null, FlatParserDfaTable.WALK_SLL_CONFLICT));
		ParserATNSimulator noParserSim = new ParserATNSimulator(null, coldAtn);
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			noParserSim, d0, tbl, abCts, ParserRuleContext.EMPTY, FlatParserDfaTable.WALK_SLL_CONFLICT));
		ParserATNSimulator subSim = new ParserATNSimulator(mockParser, coldAtn) {};
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(
			subSim, d0, tbl, abCts, ParserRuleContext.EMPTY, FlatParserDfaTable.WALK_SLL_CONFLICT));
	}

	@Test
	public void testLexerSimulatorKeywordTableActionsConflictPredictionModeAndLl1Branches() {
		// 1. LexerATNSimulator.isLineFreeStartEligible() (L189 — 4/12 branches in 7 checks!) + L937.
		ATN lAtn = buildSimpleLexerAtn(10);
		LexerATNSimulator sim = new LexerATNSimulator(null, lAtn);
		assertTrue(sim.isLineFreeStartEligible());
		sim.setCharPositionInLine(2); // lineManuallyMutated = true!
		assertFalse(sim.isLineFreeStartEligible());
		sim.reset();
		sim.markLazyLineDirty(0, 0); // lazyLineDirty = true!
		assertFalse(sim.isLineFreeStartEligible());
		sim.reset();
		sim.line = 2;
		assertFalse(sim.isLineFreeStartEligible());
		sim.line = 1;
		sim.charPositionInLine = 1;
		assertFalse(sim.isLineFreeStartEligible());
		sim.charPositionInLine = 0;
		LexerATNSimulator subLexSim = new LexerATNSimulator(null, lAtn) {
			@Override
			public void consume(org.antlr.v4.runtime.CharStream input) {
				super.consume(input);
			}
		}; // overrides hook -> useFastExec == false!
		assertFalse(subLexSim.isLineFreeStartEligible());
		ATN highTokLex = buildSimpleLexerAtn(2000); // maxTokenType > 1022!
		assertFalse(new LexerATNSimulator(null, highTokLex).isLineFreeStartEligible());

		// 2. LexerKeywordTable L102 (tokenType <0, >Short.MAX_VALUE), L170 (dfas.length==0, dfas[0]==null), L195, L198.
		for (int badType : new int[] { -1, Short.MAX_VALUE + 1 }) {
			try {
				new LexerKeywordTable(1, new String[] { "if" }, new int[] { badType }, null);
				fail("expected IllegalArgumentException for badType=" + badType);
			}
			catch (IllegalArgumentException expected) {
				assertNotNull(expected.getMessage());
			}
		}
		ATN kwAtn = buildSimpleLexerAtn(4);
		TokensStartState ms0 = kwAtn.modeToStartState.get(0);
		assertNull(LexerKeywordTable.getForModeStart(kwAtn, -1, ms0));
		assertNull(LexerKeywordTable.getForModeStart(kwAtn, 5, ms0));
		assertNull(LexerKeywordTable.getForModeStart(kwAtn, 0, new BasicState())); // !instanceof TokensStartState (L198)
		kwAtn.modeToDFA = new DFA[0];
		assertNull(LexerKeywordTable.getForModeStart(ms0)); // dfas.length == 0 (L170)
		kwAtn.modeToDFA = new DFA[] { null };
		assertNull(LexerKeywordTable.getForModeStart(ms0)); // dfas[0] == null (L170)

		// 3. LexerActionExecutor L241 & L404 (all 8 LexerActionType kinds including CUSTOM).
		LexerAction[] allActions = new LexerAction[] {
			new LexerChannelAction(1),
			new LexerCustomAction(0, 3),
			new LexerModeAction(0),
			LexerMoreAction.INSTANCE,
			LexerPopModeAction.INSTANCE,
			new LexerPushModeAction(0),
			LexerSkipAction.INSTANCE,
			new LexerTypeAction(2)
		};
		LexerActionExecutor exec = new LexerActionExecutor(allActions);
		LexerActionExecutor fixed = exec.fixOffsetBeforeMatch(5);
		assertEquals(allActions.length, fixed.getLexerActions().length);
		assertFalse(exec.equals(fixed));
		assertEquals(fixed, fixed.fixOffsetBeforeMatch(5)); // exercises hashCode/equals over all kinds

		// 4. PredictionMode L687 & L722 (3 distinct alts in same state in both linear & hash-table paths!).
		ATN pAtn = buildSimpleParserAtn();
		ATNState st0 = pAtn.states.get(0);
		ATNConfigSet threeAlts = new ATNConfigSet();
		threeAlts.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_LOCAL));
		threeAlts.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_LOCAL));
		threeAlts.add(ATNConfig.create(st0, 3, PredictionContext.EMPTY_LOCAL));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(threeAlts));
		ATNConfigSet bigThreeAlts = new ATNConfigSet();
		bigThreeAlts.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_LOCAL));
		bigThreeAlts.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_LOCAL));
		bigThreeAlts.add(ATNConfig.create(st0, 3, PredictionContext.EMPTY_LOCAL));
		for (int i = 0; i < 16; i++) {
			BasicState extra = new BasicState();
			extra.stateNumber = 100 + i;
			bigThreeAlts.add(ATNConfig.create(extra, 1, PredictionContext.EMPTY_LOCAL));
			bigThreeAlts.add(ATNConfig.create(extra, 2, PredictionContext.EMPTY_LOCAL));
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(bigThreeAlts));
		assertTrue(PredictionMode.hasConflictingAltSet(PredictionMode.getConflictingAltSubsets(threeAlts)));
		// 5. ConflictDetector L376, L416 (overflow alt >= 64 with > 1 states in ATNConfigSet!).
		ATNConfigSet hiAltCs = new ATNConfigSet();
		ATNState st1 = pAtn.states.get(1);
		hiAltCs.add(ATNConfig.create(st0, 65, PredictionContext.EMPTY_LOCAL));
		hiAltCs.add(ATNConfig.create(st0, 66, PredictionContext.EMPTY_LOCAL));
		hiAltCs.add(ATNConfig.create(st1, 65, PredictionContext.EMPTY_LOCAL));
		hiAltCs.add(ATNConfig.create(st1, 66, PredictionContext.EMPTY_LOCAL));
		ConflictInfo ci = new ConflictDetector().detect(hiAltCs, new PredictionContextCache(), true);
		assertNotNull(ci);
		assertTrue(ci.getConflictedAlts().get(65));
		assertTrue(ci.getConflictedAlts().get(66));

		// 6. LL1Analyzer L403, L437, L483, L592 (nullable callee with invokingState >= 0 & EOF follow).
		ATN llAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState lr0 = new RuleStartState(); RuleStopState ls0 = new RuleStopState(); lr0.stopState = ls0;
		RuleStartState lr1 = new RuleStartState(); RuleStopState ls1 = new RuleStopState(); lr1.stopState = ls1;
		addState(llAtn, lr0, 0); addState(llAtn, ls0, 0);
		addState(llAtn, lr1, 1); addState(llAtn, ls1, 1);
		BasicState call1 = new BasicState(); BasicState fol1 = new BasicState();
		addState(llAtn, call1, 0); addState(llAtn, fol1, 0);
		lr0.addTransition(new EpsilonTransition(call1));
		call1.addTransition(new RuleTransition(lr1, 1, 0, fol1));
		fol1.addTransition(new EpsilonTransition(ls0));
		lr1.addTransition(new EpsilonTransition(ls1)); // nullable!
		ls1.addTransition(new EpsilonTransition(fol1));
		llAtn.ruleToStartState = new RuleStartState[] { lr0, lr1 };
		llAtn.ruleToStopState = new RuleStopState[] { ls0, ls1 };
		ParserRuleContext ctxRoot = new ParserRuleContext();
		ParserRuleContext ctxChild = new ParserRuleContext(ctxRoot, call1.stateNumber);
		PredictionContext predCtx = PredictionContext.fromRuleContext(llAtn, ctxChild);
		IntervalSet look = new LL1Analyzer(llAtn).LOOK(lr1, null, predCtx);
		assertTrue(look.contains(Token.EOF));
		IntervalSet lookWithStop = new LL1Analyzer(llAtn).LOOK(lr1, ls1, predCtx);
		assertTrue(lookWithStop.contains(Token.EOF));
		IntervalSet lookLocalStop = new LL1Analyzer(llAtn).LOOK(lr1, ls1, PredictionContext.EMPTY_LOCAL);
		assertTrue(lookLocalStop.contains(Token.EPSILON));
		LL1Analyzer subLl = new LL1Analyzer(llAtn) {};
		assertTrue(subLl.LOOK(lr1, null, predCtx, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL).contains(Token.EOF));
		assertTrue(subLl.LOOK(lr1, null, predCtx, LL1Analyzer.PredicatePolicy.OPAQUE).contains(Token.EOF));
		assertTrue(subLl.LOOK(lr1, null, predCtx, LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS).contains(Token.EOF));
	}
}
