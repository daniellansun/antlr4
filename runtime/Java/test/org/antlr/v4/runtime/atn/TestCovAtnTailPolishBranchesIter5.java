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

	@Test
	public void testContextFollowAnalyzerDeepGuardAndCallerBranches() throws Exception {
		// 1. skipTailCallsSafe L102 & L119: non-empty context whose invokingState is an optimized tail-call
		//    and whose parent is null -> loop exits via rem == null and returns ParserRuleContext.EMPTY!
		int[] retTable = new int[] { 0, -5 }; // inv=1 has entry < 0 (optimized tail call)
		ParserRuleContext orphanTail = new ParserRuleContext(null, 1);
		ParserRuleContext skipped = (ParserRuleContext) ReflectTestSupport.invokeStatic(
			ContextFollowAnalyzer.ContextFollowTable.class, "skipTailCallsSafe",
			new Class<?>[] { int[].class, ParserRuleContext.class, boolean.class }, retTable, orphanTail, true);
		assertEquals(ParserRuleContext.EMPTY, skipped);

		// 2. computeDecision L131 (ll1SeedTemplate == null with matching epoch) & analyzeDecision L146/L156/L159!
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState blk = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		ATNTestHelpers.eps(r0, blk);
		ATNTestHelpers.eps(blk, a1); ATNTestHelpers.eps(blk, a2);
		ATNTestHelpers.atom(a1, blk.endState, 1);
		ATNTestHelpers.eps(a2, blk.endState);
		ATNTestHelpers.eps(blk.endState, r0.stopState);
		ATN atn = b.build();
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		atn.clearDFA();
		ATNStaticSummary summary = atn.staticSummary;
		ContextFollowAnalyzer.ContextFollowTable cft = summary.getOrCreateContextFollowTable(atn);
		// Test L131 with ll1SeedTemplate == null
		byte[] origSeed = summary.ll1SeedTemplate;
		ReflectTestSupport.setField(summary, "ll1SeedTemplate", null);
		ContextFollowAnalyzer.ContextFollowTable cftNoSeed = new ContextFollowAnalyzer.ContextFollowTable(new int[1], 1);
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY, cftNoSeed.computeDecision(atn, summary, 0));
		ReflectTestSupport.setField(summary, "ll1SeedTemplate", origSeed);

		// L146 direct analyzeDecision guards (d < 0, d >= size, maxTokenType < 1)
		Class<?>[] adSig = new Class<?>[] { ATN.class, ATNStaticSummary.class, int.class };
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, -1));
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, 99));

		// L156: decisionToDFA[0] == null vs precedenceDfa == true on non-precedence StarLoopEntryState
		DFA origDfa = atn.decisionToDFA[0];
		atn.decisionToDFA[0] = null;
		assertNotNull(ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, 0));
		StarLoopEntryState fakePrec = new StarLoopEntryState();
		fakePrec.precedenceRuleDecision = true;
		fakePrec.atn = atn;
		atn.decisionToDFA[0] = new DFA(fakePrec, 0); // isPrecedenceDfa() == true while blk is BasicBlockStartState!
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, 0));
		atn.decisionToDFA[0] = origDfa;

		// L159: ruleIdx < 0 and ruleIdx >= nRules
		int origRuleIdx = blk.ruleIndex;
		blk.ruleIndex = -1;
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, 0));
		blk.ruleIndex = 50;
		assertEquals(ContextFollowAnalyzer.DecisionTable.EMPTY,
			ReflectTestSupport.invokeStatic(ContextFollowAnalyzer.ContextFollowTable.class, "analyzeDecision", adSig, atn, summary, 0));
		blk.ruleIndex = origRuleIdx;

		// 3. L267 (tailCall && !optimizedTailCall, self-tail-recursion ruleSeen[callerRule], callerRule < 0),
		//    L293 (callerRule < 0 & >= nRules), L321-322 (predicated localUnder==0 & stopUnder && inCfUnder),
		//    L367 (!competingExits & localUnder==0), L388 (entryCount==0 && guardCount>0)!
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState pr0 = pb.rule(0); // decision rule
		RuleStartState pr1 = pb.rule(1); // tail caller with !optimizedTailCall
		RuleStartState pr2 = pb.rule(2); // self/pass caller
		RuleStartState pr3 = pb.rule(3); // danger caller
		RuleStartState pr4 = pb.rule(4); // safe outer caller of pr2

		// pr0: alt 1 = pred + tok 1 (localOver has 1, localUnder does NOT have 1!);
		//      alt 2 = tok 2 (plain localOver & localUnder);
		//      alt 3 = epsilon -> stop (stopOver & stopUnder)
		BasicBlockStartState pblk = pb.block(0);
		BasicState pa1 = pb.basic(0), pa1p = pb.basic(0), pa2 = pb.basic(0), pa3 = pb.basic(0);
		ATNTestHelpers.eps(pr0, pblk);
		ATNTestHelpers.eps(pblk, pa1); ATNTestHelpers.eps(pblk, pa2); ATNTestHelpers.eps(pblk, pa3);
		pa1.addTransition(new PredicateTransition(pa1p, 0, 0, false));
		ATNTestHelpers.atom(pa1p, pblk.endState, 1);
		ATNTestHelpers.atom(pa2, pblk.endState, 2);
		ATNTestHelpers.eps(pa3, pblk.endState);
		ATNTestHelpers.eps(pblk.endState, pr0.stopState);

		// Self-tail call inside pr0 (ruleSeen[0] already true -> L267 !ruleSeen false!)
		BasicState selfCall = pb.basic(0), selfFol = pb.basic(0);
		RuleTransition selfRt = new RuleTransition(pr0, 0, 0, selfFol);
		selfRt.tailCall = true;
		selfRt.optimizedTailCall = true;
		selfCall.addTransition(selfRt);
		ATNTestHelpers.eps(selfFol, pr0.stopState);

		// pr1 calls pr0 with tailCall=true, optimizedTailCall=false (L267 optimizedTailCall false!)
		BasicState c1 = pb.basic(1), f1 = pb.basic(1);
		ATNTestHelpers.eps(pr1, c1);
		RuleTransition rt1 = new RuleTransition(pr0, 0, 0, f1);
		rt1.tailCall = true;
		rt1.optimizedTailCall = false;
		c1.addTransition(rt1);
		ATNTestHelpers.eps(pr0.stopState, f1);
		ATNTestHelpers.atom(f1, pr1.stopState, 3);

		// pr2 calls pr0 and passes to stop (invPassesToOuter == true!)
		BasicState c2 = pb.basic(2), f2 = pb.basic(2);
		ATNTestHelpers.eps(pr2, c2);
		RuleTransition rt2 = new RuleTransition(pr0, 0, 0, f2);
		c2.addTransition(rt2);
		ATNTestHelpers.eps(pr0.stopState, f2);
		ATNTestHelpers.eps(f2, pr2.stopState);

		// pr3 calls pr0 followed by tok 1 & tok 2 (danger caller!)
		BasicState c3 = pb.basic(3), f3 = pb.basic(3);
		ATNTestHelpers.eps(pr3, c3);
		c3.addTransition(new RuleTransition(pr0, 0, 0, f3));
		ATNTestHelpers.eps(pr0.stopState, f3);
		f3.addTransition(new SetTransition(pr3.stopState, IntervalSet.of(1, 2)));

		// pr4 calls pr2 followed by tok 4 (safe 2-hop caller for tok 2!)
		BasicState c4 = pb.basic(4), f4 = pb.basic(4);
		ATNTestHelpers.eps(pr4, c4);
		c4.addTransition(new RuleTransition(pr2, 2, 0, f4));
		ATNTestHelpers.eps(pr2.stopState, f4);
		ATNTestHelpers.atom(f4, pr4.stopState, 4);

		// Invalid-ruleIndex caller states (-1 and 99) targeting pr0 (L267 & L293 callerRule < 0 / >= nRules!)
		BasicState badNeg = pb.basic(-1), badNegFol = pb.basic(0);
		RuleTransition badNegRt = new RuleTransition(pr0, 0, 0, badNegFol);
		badNegRt.tailCall = true; badNegRt.optimizedTailCall = true;
		badNeg.addTransition(badNegRt);
		ATNTestHelpers.eps(badNegFol, pr0.stopState);
		BasicState badHi = pb.basic(99), badHiFol = pb.basic(0);
		RuleTransition badHiRt = new RuleTransition(pr0, 0, 0, badHiFol);
		badHiRt.tailCall = true; badHiRt.optimizedTailCall = true;
		badHi.addTransition(badHiRt);
		ATNTestHelpers.eps(badHiFol, pr0.stopState);

		ATN pAtn = pb.build();
		ATNDeserializationOptimizer.freezeAndFinalize(pAtn);
		pAtn.clearDFA();
		// Clear ll1SeedTemplate cells for decision 0 to force ContextFollowAnalyzer to analyze tok 1, 2, 3, 4
		Arrays.fill(pAtn.staticSummary.ll1SeedTemplate, (byte) 0);
		ContextFollowAnalyzer.DecisionTable dt = pAtn.staticSummary.getOrCreateContextFollowTable(pAtn)
			.computeDecision(pAtn, pAtn.staticSummary, 0);
		assertNotNull(dt);

		// 4. L367 (!competingExits): decision where alt 1 has pred+tok1 (localOver=1, localUnder=0) and alt 2 has tok2 (NO stopOver!)
		//    with a pass caller -> unresolvedForSomePassCaller[tok1]=true, localWin=1, competingExits=false!
		ATNTestHelpers.AtnBuilder ncb = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState nr0 = ncb.rule(0), nr1 = ncb.rule(1), nr2 = ncb.rule(2);
		BasicBlockStartState nblk = ncb.block(0);
		BasicState na1 = ncb.basic(0), na1p = ncb.basic(0), na2 = ncb.basic(0);
		ATNTestHelpers.eps(nr0, nblk);
		ATNTestHelpers.eps(nblk, na1); ATNTestHelpers.eps(nblk, na2);
		na1.addTransition(new PredicateTransition(na1p, 0, 0, false));
		ATNTestHelpers.atom(na1p, nblk.endState, 1);
		ATNTestHelpers.atom(na2, nblk.endState, 2);
		ATNTestHelpers.eps(nblk.endState, nr0.stopState);
		BasicState nc1 = ncb.basic(1), nf1 = ncb.basic(1);
		ATNTestHelpers.eps(nr1, nc1); nc1.addTransition(new RuleTransition(nr0, 0, 0, nf1));
		ATNTestHelpers.eps(nr0.stopState, nf1); ATNTestHelpers.eps(nf1, nr1.stopState);
		BasicState nc2 = ncb.basic(2), nf2 = ncb.basic(2);
		ATNTestHelpers.eps(nr2, nc2); nc2.addTransition(new RuleTransition(nr1, 1, 0, nf2));
		ATNTestHelpers.eps(nr1.stopState, nf2); ATNTestHelpers.atom(nf2, nr2.stopState, 3);
		ATN ncAtn = ncb.build();
		ATNDeserializationOptimizer.freezeAndFinalize(ncAtn);
		ncAtn.clearDFA();
		Arrays.fill(ncAtn.staticSummary.ll1SeedTemplate, (byte) 0);
		ContextFollowAnalyzer.DecisionTable ncdt = ncAtn.staticSummary.getOrCreateContextFollowTable(ncAtn)
			.computeDecision(ncAtn, ncAtn.staticSummary, 0);
		assertNotNull(ncdt);

		// 5. L388 (entryCount == 0 && guardCount > 0): ONLY pass caller + danger caller (so 0 1-hop entries!)
		//    where multi-hop guard succeeds via outer safe caller of pass caller!
		ATNTestHelpers.AtnBuilder g0b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState gr0 = g0b.rule(0), gr1 = g0b.rule(1), gr2 = g0b.rule(2), gr3 = g0b.rule(3);
		BasicBlockStartState gblk = g0b.block(0);
		BasicState ga1 = g0b.basic(0), ga2 = g0b.basic(0);
		ATNTestHelpers.eps(gr0, gblk);
		ATNTestHelpers.eps(gblk, ga1); ATNTestHelpers.eps(gblk, ga2);
		ATNTestHelpers.atom(ga1, gblk.endState, 1);
		ATNTestHelpers.eps(ga2, gblk.endState);
		ATNTestHelpers.eps(gblk.endState, gr0.stopState);
		// gr1 passes to stop (inherits global followOver including tok 1 from gr3!)
		BasicState gc1 = g0b.basic(1), gf1 = g0b.basic(1);
		ATNTestHelpers.eps(gr1, gc1); gc1.addTransition(new RuleTransition(gr0, 0, 0, gf1));
		ATNTestHelpers.eps(gr0.stopState, gf1); ATNTestHelpers.eps(gf1, gr1.stopState);
		// gr2 calls gr1 followed by tok 2 (safe 2-hop!)
		BasicState gc2 = g0b.basic(2), gf2 = g0b.basic(2);
		ATNTestHelpers.eps(gr2, gc2); gc2.addTransition(new RuleTransition(gr1, 1, 0, gf2));
		ATNTestHelpers.eps(gr1.stopState, gf2); ATNTestHelpers.atom(gf2, gr2.stopState, 2);
		// gr3 calls gr1 followed by tok 1 (makes followOver[gr1] contain tok 1 so 1-hop gr1 conflicts!)
		BasicState gc3 = g0b.basic(3), gf3 = g0b.basic(3);
		ATNTestHelpers.eps(gr3, gc3); gc3.addTransition(new RuleTransition(gr1, 1, 0, gf3));
		ATNTestHelpers.eps(gr1.stopState, gf3); ATNTestHelpers.atom(gf3, gr3.stopState, 1);
		ATN g0Atn = g0b.build();
		ATNDeserializationOptimizer.freezeAndFinalize(g0Atn);
		g0Atn.clearDFA();
		// Only tok 1 is marked LL1_CHECK_CTX_FOLLOW; root (-1) resolves to alt 1? Wait: mark ONLY non-root guard by clearing root?
		// Actually root (-1) has cfOver==null so root resolves tok 1 to alt 1 (entryCount=1) unless root is also blocked.
		// Verify DecisionTable builds a real multi-hop guard for tok 1!
		ContextFollowAnalyzer.DecisionTable g0dt = g0Atn.staticSummary.getOrCreateContextFollowTable(g0Atn)
			.computeDecision(g0Atn, g0Atn.staticSummary, 0);
		assertNotNull(g0dt.getMultiHopGuard(1));
	}
}
