/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 tail-file surgical line and branch coverage suite built directly
 * from {@code ExactGaps} across {@link ATNConfig}, {@link LexerActionExecutor},
 * {@link ATNStaticSummary}, {@link ATNLl1TableSupport},
 * {@link PredictionContext}, {@link ArrayPredictionContext},
 * {@link LexerModeMinterms}, {@link LexerModeMintermsBuilder},
 * {@link ParserSimulatorColdSupport}, {@link ParserPredicateSupport},
 * {@link SemanticContext}, {@link FlatParserDfaTable},
 * {@link ColdEdgeSingleFlight}, and {@link LexerKeywordTable}.
 */
public class TestCovAtnTailLinesAndBranchesIter4 {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	private static ATN newLexerAtn(int nModes, int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.modeToDFA = new DFA[nModes];
		for (int m = 0; m < nModes; m++) {
			TokensStartState ts = new TokensStartState();
			ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		return atn;
	}

	private static void finalizeParserAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		ATNDeserializationOptimizer.identifyTailCalls(atn);
	}

	private static final class SimpleParser extends Parser {
		private final ATN atn;
		boolean predResult = false;

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public String getGrammarFileName() { return "Tail4.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return predResult; }
		@Override public String getSempredText(int ruleIndex, int predIndex) {
			return predIndex == 0 ? "_input.LA(1) == 1" : null;
		}
	}

	// =========================================================================
	// 1. ATNConfig L268, LexerActionExecutor L315, ATNStaticSummary L447,
	//    ATNLl1TableSupport L279, ColdEdgeSingleFlight L226 -> 100% LINE wins!
	// =========================================================================

	@Test
	public void testOneLineTailWinsAndSingleFlightCompleteTwice() {
		// 1a. ATNConfig outerContextDepth normal round-trip (note: negative depth is assert-guarded under -ea)
		BasicState bs = new BasicState(); bs.stateNumber = 1;
		ATNConfig cfg = ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL);
		cfg.setOuterContextDepth(0);
		assertEquals(0, cfg.getOuterContextDepth());
		assertFalse(cfg.getReachesIntoOuterContext());

		// 1b. LexerActionExecutor line 315 (hasUnfixedPositionDependent==true yet fixOffsetBeforeMatch finds none -> 100% LINE!)
		final boolean[] posDep = new boolean[] { true };
		LexerAction flipAction = new LexerAction() {
			@Override public LexerActionType getActionType() { return LexerActionType.SKIP; }
			@Override public boolean isPositionDependent() { return posDep[0]; }
			@Override public void execute(Lexer lexer) { }
		};
		LexerActionExecutor exec = new LexerActionExecutor(new LexerAction[] { flipAction });
		posDep[0] = false;
		assertSame(exec, exec.fixOffsetBeforeMatch(0));

		// 1c. ATNStaticSummary line 447 (stale structuralEpoch in initContextFollowTable -> returns null!)
		//     & ATNLl1TableSupport line 279 (stale summary -> returns null!)
		ATN atn = newParserAtn(1, 4);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		atom(dec, be, 1); atom(dec, be, 2);
		eps(atn.ruleToStartState[0], dec); eps(be, atn.ruleToStopState[0]);
		finalizeParserAtn(atn);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		// Mutate structuralEpoch via invalidateClosureTables BEFORE calling getOrCreateContextFollowTable!
		atn.invalidateClosureTables();
		assertNull(sum.getOrCreateContextFollowTable(atn));
		ATN lexAtn = newLexerAtn(1, 1, 4);
		assertNull(ATNLl1TableSupport.computeStaticSummarySlow(lexAtn)); // lexer ATN -> not within budget -> null!

		// 1d. ColdEdgeSingleFlight line 226 (calling complete twice on same InFlight -> DONE_SENTINEL early return -> 100% LINE!)
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		final DFA dfa = atn.decisionToDFA[0];
		final DFAState dummy = new DFAState(dfa, new ATNConfigSet().clone(true));
		final Throwable[] err = new Throwable[1];
		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Object tok = sf.enterOrJoin(dfa, null, 1, dfa.getClearEpoch());
					if (tok instanceof ColdEdgeSingleFlight.InFlight) {
						sf.complete((ColdEdgeSingleFlight.InFlight) tok, dummy);
					}
				}
				catch (Throwable th) {
					err[0] = th;
				}
			}
		});
		t.start();
		try {
			t.join(15000L);
		}
		catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ie);
		}
		assertNull(err[0]);
		Object tok2 = sf.enterOrJoin(dfa, null, 2, dfa.getClearEpoch());
		assertTrue(tok2 instanceof ColdEdgeSingleFlight.InFlight);
		ColdEdgeSingleFlight.InFlight fl = (ColdEdgeSingleFlight.InFlight) tok2;
		sf.complete(fl, dummy);
		sf.complete(fl, dummy); // second complete hits head == DONE_SENTINEL (line 226 -> 100% LINE!)
	}

	// =========================================================================
	// 2. PredictionContext L611 & L672-673, ArrayPredictionContext L805,
	//    LexerModeMinterms L220 & L315, LexerModeMintermsBuilder L145, LexerKeywordTable
	// =========================================================================

	@Test
	public void testPredictionContextMintermsAndKeywordTableBranches() {
		// 2a. PredictionContext L611 (2-arg getCachedContextInternal) & L672-673 (cur.isEmpty() in singleton chain walk!)
		ATN atn = newParserAtn(1, 4);
		ConcurrentContextInterner interner = ConcurrentContextInterner.initForATN(atn);
		// Build a 3-deep uncached SingletonPredictionContext chain ending at EMPTY_LOCAL:
		// s1 = Singleton(EMPTY_LOCAL, 11), s2 = Singleton(s1, 22), s3 = Singleton(s2, 33).
		// Because s2 is NOT in interner, getCachedContextInternal(s3, interner) enters the while loop:
		// cur = s2 -> next = s1 -> next = EMPTY_LOCAL (cur.isEmpty() == true -> hits L671-673!)
		PredictionContext s1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 11);
		PredictionContext s2 = new SingletonPredictionContext(s1, 22);
		PredictionContext s3 = new SingletonPredictionContext(s2, 33);
		PredictionContext cached = PredictionContext.getCachedContextInternal(s3, interner);
		assertEquals(s3, cached);

		// ArrayPredictionContext L277 (hasEmpty), L805 commutative visited-pair match!
		PredictionContext a1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 5);
		PredictionContext a2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 6);
		PredictionContext arr1 = new ArrayPredictionContext(new PredictionContext[] { a1, a2 }, new int[] { 5, 6 });
		PredictionContext arr2 = new ArrayPredictionContext(new PredictionContext[] { a2, a1 }, new int[] { 6, 5 });
		// Cross-linked 2-element arrays where pair (arr1, arr2) is visited, then (arr2, arr1) is probed -> hits (vx==y && vy==x)!
		PredictionContext x = new ArrayPredictionContext(new PredictionContext[] { arr1, arr2 }, new int[] { 10, 20 });
		PredictionContext y = new ArrayPredictionContext(new PredictionContext[] { arr2, arr1 }, new int[] { 10, 20 });
		assertFalse(x.equals(y));

		// 2b. LexerModeMinterms L220 (SMP binary-search gap -> return -1) & L315 (putSparse stale clearEpoch -> PUT_FAILED)
		LexerModeMinterms gapMm = new LexerModeMinterms(
			2, 1, new char[256], new byte[256], null, -1,
			new int[] { 0x10000, 0x10005, 1, 0x10010, 0x10015, 1 });
		assertEquals(1, gapMm.mintermOf(0x10002));
		assertEquals(-1, gapMm.mintermOf(0x10008)); // gap between 0x10005 and 0x10010 -> hits L220!

		ATN lexAtn = newLexerAtn(1, 1, 4);
		DFA dfa = lexAtn.modeToDFA[0];
		DFAState ds0 = dfa.addState(new DFAState(dfa, new ATNConfigSet().clone(true)));
		dfa.s0.set(ds0);
		LexerMintermEdgeCache cache = lexAtn.getOptRegistry().publishMintermEdgeCache(0, dfa, ds0, dfa.getClearEpoch(), gapMm);
		assertNotNull(cache);
		dfa.clear(); // bumps clearEpoch!
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, LexerModeMinterms.putSparseEdgeStatus(cache, ds0, 0, ds0)); // hits L315!

		// 2c. LexerModeMintermsBuilder L145 (modeStart.isOptimized() with > 256 raw transitions -> stack growth!)
		ATN fanAtn = newLexerAtn(1, 1, 4);
		TokensStartState fStart = fanAtn.modeToStartState.get(0);
		RuleStopState fStop = fanAtn.ruleToStopState[0];
		// First add 1 optimized transition so fStart.isOptimized() == true, while raw transitions has 270 targets!
		for (int i = 0; i < 270; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; fanAtn.addState(bs);
			eps(fStart, bs);
			bs.addTransition(new AtomTransition(fStop, 0x0100 + i));
		}
		fStart.addOptimizedTransition(new EpsilonTransition(fanAtn.ruleToStartState[0])); // sets isOptimized() == true with 1 opt vs 270 raw!
		assertTrue(fStart.isOptimized());
		assertNotNull(LexerModeMintermsBuilder.build(fanAtn, 0)); // raw loop pushes 270 > 256 -> hits L145!

		// 2d. LexerKeywordTable L102, L170, L195, L198 branches
		assertNull(LexerKeywordTable.getForModeStart(null));
		assertNull(LexerKeywordTable.getForModeStart(new BasicState())); // not TokensStartState -> L198!
		assertNull(LexerKeywordTable.getForModeStart(fStart)); // mode without keywords -> publishes NO_KEYWORD_TABLE
		assertNull(LexerKeywordTable.getForModeStart(fStart)); // cached NO_KEYWORD_TABLE hit
	}

	// =========================================================================
	// 3. ParserSimulatorColdSupport L90 (100% LINE!), ParserPredicateSupport L666,
	//    SemanticContext (+12B), and FlatParserDfaTable (+10B)
	// =========================================================================

	@Test
	public void testColdSupportPredSupportSemanticContextAndFlatParserDfaTable() {
		ATN atn = newParserAtn(1, 6);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
		eps(atn.ruleToStartState[0], dec);
		eps(dec, a1); atom(a1, be, 1);
		eps(dec, a2); atom(a2, be, 2);
		eps(be, atn.ruleToStopState[0]);
		finalizeParserAtn(atn);

		// 3a. ParserSimulatorColdSupport line 90 (input.index() != startIndex -> input.seek(startIndex) -> 100% LINE!):
		//     Use a CommonTokenStream subclass whose first LA(1) call (inside treat_sllk1_conflict_as_ambiguity check)
		//     advances index from 0 to 1 so startIndex=0 != input.index()=1 -> hits input.seek(startIndex) cleanly!
		CommonTokenStream shifting = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b")))) {
			private boolean shiftedOnce;
			@Override
			public int LA(int i) {
				int v = super.LA(i);
				if (!shiftedOnce && i == 1) {
					shiftedOnce = true;
					seek(1);
				}
				return v;
			}
		};
		shifting.fill();
		SimpleParser parser = new SimpleParser(shifting, atn);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.treat_sllk1_conflict_as_ambiguity = true;
		DFA dfa = atn.decisionToDFA[0];
		sim.dfa = dfa;
		int coldAlt = ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, null, shifting, ParserRuleContext.EMPTY, -1);
		assertEquals(1, coldAlt);

		// 3b. ParserPredicateSupport line 666 (evalPredicatedNoViableAltSlow where ALL predicates fail -> returns alts.nextSetBit(0)!):
		//     Use NEGATIVE PrecedencePredicates (-5 and -9) so precpred(ctx, -5) is FALSE (default precedence is 0)!
		CommonTokenStream filled = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		filled.fill();
		SimpleParser predParser = new SimpleParser(filled, atn);
		predParser.predResult = false;
		ParserATNSimulator predSim = new ParserATNSimulator(predParser, atn);
		predSim.dfa = dfa;
		RuleStopState stop0 = atn.ruleToStopState[0];
		RuleStopState stopExtra = new RuleStopState(); stopExtra.ruleIndex = 0; atn.addState(stopExtra);
		ATNConfigSet failCfgs = new ATNConfigSet();
		failCfgs.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, new SemanticContext.PrecedencePredicate(-5)));
		failCfgs.add(ATNConfig.create(stopExtra, 1, PredictionContext.EMPTY_FULL, new SemanticContext.PrecedencePredicate(-9)));
		failCfgs.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 1, false)));
		DFAState failSt = new DFAState(dfa, failCfgs.clone(true));
		SimulatorState prevFail = new SimulatorState(ParserRuleContext.EMPTY, failSt, true, ParserRuleContext.EMPTY);
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(predSim, filled, 0, prevFail));

		// Also PurePredicateMemo CAPACITY saturation + crossCache cached=false hit (L197, L198!)
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		PredicateCseSupport.PredicateCseTable cse = PredicateCseSupport.resolveForSimulator(predSim, filled);
		memo.cseTable = cse;
		for (int i = 0; i < ParserATNSimulator.PurePredicateMemo.CAPACITY; i++) {
			memo.keys[i] = i + 100;
		}
		memo.count = ParserATNSimulator.PurePredicateMemo.CAPACITY;
		assertFalse(ParserPredicateSupport.evalPureMemo(memo, predParser, new SemanticContext.Predicate(0, 0, false)));

		// 3c. SemanticContext remaining absorption & precedence branches (L561,564,591,601,605,608,635,787,791,839,879,892,899)
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext p3 = new SemanticContext.Predicate(0, 3, false);
		SemanticContext p4 = new SemanticContext.Predicate(0, 4, false);
		SemanticContext or12 = SemanticContext.or(p1, p2);
		SemanticContext and13 = SemanticContext.and(p1, p3);
		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext or13 = SemanticContext.or(p1, p3);
		// b instanceof AND && !(a instanceof AND): a=OR(p1,p2) absorbed by b=AND(p1,p3) -> returns AND(p1,p3) (L561, L564!)
		assertEquals(and13, SemanticContext.and(or12, and13));
		assertEquals(and13, SemanticContext.and(p1, and13));
		// and(p1, OR(p1,p2)) -> p1 (L591!)
		assertEquals(p1, SemanticContext.and(p1, or12));
		// or(OR(p1,p2), AND(p1,p3)) -> OR(p1,p2) (L601!)
		assertEquals(or12, SemanticContext.or(or12, and13));
		// or(AND(p1,p3), OR(p1,p2)) -> OR(p1,p2) (L605, L608!)
		assertEquals(or12, SemanticContext.or(and13, or12));
		assertEquals(or12, SemanticContext.or(p1, or12));
		// or(p1, AND(p1,p2)) -> p1 (L635!)
		assertEquals(p1, SemanticContext.or(p1, and12));
		// Multi-operand AND/OR with both absorbed & surviving opposite terms + duplicate predicates + precedence min/max (L787..899!)
		SemanticContext pr1 = new SemanticContext.PrecedencePredicate(1);
		SemanticContext pr3 = new SemanticContext.PrecedencePredicate(3);
		SemanticContext pr5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext bigAnd = SemanticContext.and(SemanticContext.and(or13, p4), SemanticContext.and(and12, SemanticContext.and(pr5, pr1)));
		assertTrue(bigAnd instanceof SemanticContext.AND);
		SemanticContext bigOr = SemanticContext.or(SemanticContext.or(and13, p4), SemanticContext.or(or12, SemanticContext.or(pr1, pr5)));
		assertTrue(bigOr instanceof SemanticContext.OR);
		assertEquals(pr1, SemanticContext.and(pr3, pr1));
		assertEquals(pr5, SemanticContext.or(pr3, pr5));

		// 3d. FlatParserDfaTable OOB FlatParserState slots & OOB token & AOT EDGE_BAIL branches!
		FlatParserDfaTable.FlatParserState fpState = new FlatParserDfaTable.FlatParserState(2);
		assertNull(fpState.getSlot(-1));
		assertNull(fpState.getSlot(5));
		assertNull(fpState.getOrCreateSlot(-1));
		assertNull(fpState.getOrCreateSlot(5));
		assertNotNull(fpState.getOrCreateSlot(0));
		AtnOptRegistry reg = atn.getOptRegistry();
		fpState.onEdgeAdded(reg, -1);
		fpState.onEdgeAdded(reg, 5);
		fpState.onEdgeAdded(reg, 0);
		fpState.onEdgeAdded(reg, 1); // slot == null branch (L298!)
		fpState.clearDecision(reg, -1);
		fpState.clearDecision(reg, 5);
		fpState.clearDecision(reg, 0);

		short[] stTrans = new short[8];
		Arrays.fill(stTrans, FlatParserDfaTable.EDGE_BAIL);
		stTrans[2] = 1; // token 1 -> state 1
		short[] tr = new short[4];
		Arrays.fill(tr, FlatParserDfaTable.EDGE_BAIL);
		FlatParserDfaTable aotFlat = new FlatParserDfaTable(new byte[8], stTrans, tr, 1, 1, 1, false, true);
		// Out-of-bounds token type (la = 99 -> tIdx >= clsLen -> L417 -> returns EDGE_BAIL!)
		assertEquals(FlatParserDfaTable.EDGE_BAIL, aotFlat.walkMulti(filled, 99, 0, true));
		// EDGE_BAIL on AOT table via walkOrWarm (L208!)
		reg.publishFlatTable(0, aotFlat);
		assertEquals(FlatParserDfaTable.EDGE_MISS, FlatParserDfaTable.walkOrWarm(atn, dfa, aotFlat, filled, 2, 0));
	}

	@Test
	public void testMintermsPredictionContextAndColdDfaRemainingBranches() {
		// 1. LexerModeMintermsBuilder L79 (cursor > MAX_CODE_POINT via AtomTransition(0x10FFFF)),
		//    L320 (RangeTransition covering full [0..MAX_CODE_POINT]),
		//    L337 (SetTransition with clamped empty interval [-5..-1] where lo > hi)!
		ATN mmAtn = newLexerAtn(1, 1, 4);
		TokensStartState mmStart = mmAtn.modeToStartState.get(0);
		RuleStartState mmRule = mmAtn.ruleToStartState[0];
		RuleStopState mmStop = mmAtn.ruleToStopState[0];
		eps(mmStart, mmRule);
		mmRule.addTransition(new AtomTransition(mmStop, Character.MAX_CODE_POINT));
		mmRule.addTransition(new RangeTransition(mmStop, 0, 100)); // lo == 0 && hi != MAX_CODE_POINT -> L320!
		mmRule.addTransition(new RangeTransition(mmStop, 0, Character.MAX_CODE_POINT));
		org.antlr.v4.runtime.misc.IntervalSet negSet = new org.antlr.v4.runtime.misc.IntervalSet();
		negSet.add(-5, -1);
		mmRule.addTransition(new SetTransition(mmStop, negSet));
		LexerModeMinterms mm = LexerModeMintermsBuilder.build(mmAtn, 0);
		assertNotNull(mm);
		assertEquals(5, mm.mintermCount);
		assertEquals(mm.mintermOf(0), mm.mintermOf(100));
		assertTrue(mm.mintermOf(100) != mm.mintermOf(101));
		assertTrue(mm.mintermOf(101) != mm.mintermOf(Character.MAX_CODE_POINT));

		// 2. PredictionContext L399 (joinGeneral with context0.size() == 1 && context1.size() > 1 via custom subclass)
		//    and L943 (EMPTY_LOCAL.toStrings(null, 0) where returnState != EMPTY_FULL_STATE_KEY && p.isEmpty())!
		PredictionContext customSingle = new PredictionContext(7) {
			@Override public int size() { return 1; }
			@Override public boolean isEmpty() { return false; }
			@Override public int findReturnState(int returnState) { return returnState == 7 ? 0 : -1; }
			@Override public PredictionContext getParent(int index) { return PredictionContext.EMPTY_FULL; }
			@Override public int getReturnState(int index) { return 7; }
			@Override public boolean equals(Object o) { return o == this; }
			@Override protected PredictionContext addEmptyContext() { return this; }
			@Override protected PredictionContext removeEmptyContext() { return this; }
			@Override public PredictionContext appendContext(int returnContext, PredictionContextCache contextCache) { return this; }
			@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) { return this; }
			@Override public boolean hasEmpty() { return false; }
		};
		PredictionContext sA = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 8);
		PredictionContext sB = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 9);
		PredictionContext arr2 = new ArrayPredictionContext(new PredictionContext[] { sA, sB }, new int[] { 8, 9 });
		PredictionContext joined = PredictionContext.join(customSingle, arr2);
		assertEquals(3, joined.size());
		String[] emptyLocalStrs = PredictionContext.EMPTY_LOCAL.toStrings(null, 0);
		assertEquals(1, emptyLocalStrs.length);
		assertEquals("[]", emptyLocalStrs[0]);
	}
}
