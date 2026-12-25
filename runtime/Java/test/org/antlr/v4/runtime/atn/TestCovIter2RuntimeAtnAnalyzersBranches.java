/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 branch-focused coverage tests for {@link PrecedenceLL1Analyzer},
 * {@link StaticLL1Analyzer}, {@link LL1Analyzer}, and {@link ATNStaticSummary}.
 */
public class TestCovIter2RuntimeAtnAnalyzersBranches {

	private static final class NullLabelTransition extends Transition {
		NullLabelTransition(ATNState target) {
			super(target);
		}

		@Override
		public int getSerializationType() {
			return 0;
		}

		@Override
		public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
			return false;
		}
	}

	@Test
	public void testPrecedenceLL1AnalyzerPureBlocksAndAllGuards() throws Exception {
		// 1. Precedence ATN exercising:
		//    - ds == null (L139), non-StarLoop decision with nAlts == 0 & nAlts == 128 (L172)
		//    - StarLoopEntryState with exitTarget == null (L221)
		//    - StarLoopEntryState where anySeeded == false (L299 returns null), ruleStop == null / exitTarget not LoopEnd / 2 trans / Atom trans (L232, L539, L543)
		//    - buildPurePrecedenceBlockTable (L387 false, L393-394 ppt.target==null, L398 activeRows==0, L402 false)
		//    - RuleTransition with callee < 0, callee >= nRules, followState == null on nullable callee (L314, L319, L446, L448, L647, L698, L701, L763, L797)
		//    - tr.target == null on non-rule transition (L337, L454)
		//    - states[k] == null reachable via detached stateNumber k (L562-563, L629-630, L690, L752, L786)
		//    - isDirectSelfLoopback: nt == 0, RuleStopState, tn < 0, diamond visited (L570, L588, L591, L851, L864)
		//    - callerFollow ruleIndex < 0 & >= nRules (L617)
		//    - PrecedencePredicateTransition with prec < 0 & prec >= 64 (L836, L839)
		ATN atn = new ATN(ATNType.PARSER, 6);

		// Rule 0: precedence rule
		RuleStartState r0 = new RuleStartState(); r0.isPrecedenceRule = true; r0.ruleIndex = 0;
		StarLoopEntryState loopA = new StarLoopEntryState(); loopA.precedenceRuleDecision = true; loopA.ruleIndex = 0;
		StarBlockStartState starBlk = new StarBlockStartState(); starBlk.ruleIndex = 0;
		BasicState gate1 = new BasicState(); gate1.ruleIndex = 0;
		BasicState op1 = new BasicState(); op1.ruleIndex = 0;
		BasicState gateNeg = new BasicState(); gateNeg.ruleIndex = 0;
		BasicState opNeg = new BasicState(); opNeg.ruleIndex = 0;
		BasicState gateHi = new BasicState(); gateHi.ruleIndex = 0;
		BasicState opHi = new BasicState(); opHi.ruleIndex = 0;
		BasicState callSite = new BasicState(); callSite.ruleIndex = 0;
		BlockEndState starEnd = new BlockEndState(); starEnd.ruleIndex = 0;
		StarLoopbackState loopback = new StarLoopbackState(); loopback.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;

		// Rule 1: nullable helper rule for RuleTransition followState == null & nullOver/nullUnder checks
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1;
		r1.stopState = e1;
		r1.addTransition(new EpsilonTransition(e1));

		// States for isDirectSelfLoopback & computeExternalFollow guards:
		BasicState deadEnd = new BasicState(); deadEnd.ruleIndex = 0; // nt == 0 -> L570
		BasicState toNegState = new BasicState(); toNegState.ruleIndex = 0;
		BasicState diamondTop = new BasicState(); diamondTop.ruleIndex = 0;
		BasicState diamondL = new BasicState(); diamondL.ruleIndex = 0;
		BasicState diamondR = new BasicState(); diamondR.ruleIndex = 0;
		BasicState diamondJoin = new BasicState(); diamondJoin.ruleIndex = 0;
		BasicState nullSlotTarget = new BasicState(); nullSlotTarget.ruleIndex = 0; // will be nulled out in atn.states!
		BasicState badCallerNeg = new BasicState(); badCallerNeg.ruleIndex = -1; // L617 < 0
		BasicState badCallerHi = new BasicState(); badCallerHi.ruleIndex = 99; // L617 >= nRules

		for (ATNState st : new ATNState[] {
			r0, loopA, starBlk, gate1, op1, gateNeg, opNeg, gateHi, opHi, callSite,
			starEnd, loopback, loopEnd, e0, r1, e1,
			deadEnd, toNegState, diamondTop, diamondL, diamondR, diamondJoin,
			nullSlotTarget, badCallerNeg, badCallerHi
		}) {
			atn.addState(st);
		}
		int nullSlotIdx = nullSlotTarget.stateNumber;
		// Replace slot in atn.states with null while keeping a BasicState proxy pointing at nullSlotIdx!
		BasicState proxyToNullSlot = new BasicState();
		proxyToNullSlot.stateNumber = nullSlotIdx;
		proxyToNullSlot.ruleIndex = 0;
		atn.states.set(nullSlotIdx, null);

		BasicState negStateNum = new BasicState();
		negStateNum.stateNumber = -5;
		negStateNum.ruleIndex = 0;

		r0.stopState = e0;
		loopA.loopBackState = loopback;
		loopEnd.loopBackState = loopback;
		starBlk.endState = starEnd;
		starEnd.startState = starBlk;

		r0.addTransition(new AtomTransition(loopA, 1));
		loopA.addTransition(new EpsilonTransition(starBlk));
		loopA.addTransition(new EpsilonTransition(loopEnd));

		// Alt 1 of starBlk: prec >= 2 -> token 2
		starBlk.addTransition(new EpsilonTransition(gate1));
		gate1.addTransition(new PrecedencePredicateTransition(op1, 2));
		op1.addTransition(new AtomTransition(starEnd, 2));

		// Alt 2 of starBlk: prec = -1 (L836 false, L839 false) & prec = 65 (L839 true) -> token 3
		starBlk.addTransition(new EpsilonTransition(gateNeg));
		gateNeg.addTransition(new PrecedencePredicateTransition(opNeg, -1));
		opNeg.addTransition(new AtomTransition(starEnd, 3));
		starBlk.addTransition(new EpsilonTransition(gateHi));
		gateHi.addTransition(new PrecedencePredicateTransition(opHi, 65));
		opHi.addTransition(new AtomTransition(starEnd, 4));

		// Alt 4 of starBlk: RuleTransitions with callee < 0, callee >= nRules, nullable callee with null followState,
		// plus null-target EpsilonTransition (L337/L454) & pointer to nullSlotIdx (L629-630/L690/L752/L786)!
		starBlk.addTransition(new EpsilonTransition(callSite));
		callSite.addTransition(new RuleTransition(r1, -1, 0, starEnd)); // callee < 0
		callSite.addTransition(new RuleTransition(r1, 99, 0, starEnd)); // callee >= nRules
		RuleTransition nullFollowRt = new RuleTransition(r1, 1, 0, starEnd);
		nullFollowRt.followState = null; // nullOver[1] && followState == null -> L319, L448
		callSite.addTransition(nullFollowRt);
		EpsilonTransition nullTgtEps = new EpsilonTransition(starEnd);
		nullTgtEps.target = null; // L337, L454
		callSite.addTransition(nullTgtEps);
		callSite.addTransition(new EpsilonTransition(proxyToNullSlot)); // pushes nullSlotIdx -> states[nullSlotIdx]==null!
		callSite.addTransition(new EpsilonTransition(e0)); // hits s instanceof RuleStopState in L690/L752/L786!
		callSite.addTransition(new EpsilonTransition(starEnd));

		starEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopA));
		loopEnd.addTransition(new EpsilonTransition(e0));

		// Wire stop transitions on e0 for isDirectSelfLoopback & computeExternalFollow:
		toNegState.addTransition(new EpsilonTransition(negStateNum)); // tn < 0 -> L588!
		diamondTop.addTransition(new EpsilonTransition(diamondL));
		diamondTop.addTransition(new EpsilonTransition(diamondR));
		diamondL.addTransition(new EpsilonTransition(diamondJoin));
		diamondR.addTransition(new EpsilonTransition(diamondJoin)); // auxVisited[tn] == curStamp -> L591, L864!
		diamondJoin.addTransition(new EpsilonTransition(loopA));
		badCallerNeg.addTransition(new AtomTransition(e1, 5));
		badCallerHi.addTransition(new AtomTransition(e1, 6));
		e0.addTransition(new EpsilonTransition(deadEnd));        // nt == 0 -> L570!
		e0.addTransition(new EpsilonTransition(e1));             // RuleStopState -> L570!
		e0.addTransition(new EpsilonTransition(toNegState));     // tn < 0 -> L588!
		e0.addTransition(new EpsilonTransition(diamondTop));     // visited diamond -> L591!
		e0.addTransition(new EpsilonTransition(proxyToNullSlot));// states[s] == null -> L562-563!
		e0.addTransition(new EpsilonTransition(negStateNum));    // initAuxWalk startNum < 0 -> L851!
		e0.addTransition(new EpsilonTransition(badCallerNeg));   // callerRule < 0 -> L617!
		e0.addTransition(new EpsilonTransition(badCallerHi));    // callerRule >= nRules -> L617!

		// Pure precedence BasicBlockStartState (L387, L393-394, L398, L402):
		// Alt 1: unconditional matching token 2 (conflicts with Alt 4 -> L387 false)
		// Alt 2: PrecedencePredicateTransition with target == null (L393-394!)
		// Alt 3: PrecedencePredicateTransition with precedence = 0 -> activeRows == 0 (L398 false!)
		// Alt 4: PrecedencePredicateTransition with precedence = 2 matching token 2 (conflicts with Alt 1 -> L402 false!)
		BasicBlockStartState purePrecBlk = new BasicBlockStartState(); purePrecBlk.ruleIndex = 0;
		BasicState pp1 = new BasicState(); pp1.ruleIndex = 0;
		BasicState pp2 = new BasicState(); pp2.ruleIndex = 0;
		BasicState pp3 = new BasicState(); pp3.ruleIndex = 0;
		BasicState pp3Tok = new BasicState(); pp3Tok.ruleIndex = 0;
		BasicState pp4 = new BasicState(); pp4.ruleIndex = 0;
		BasicState pp4Tok = new BasicState(); pp4Tok.ruleIndex = 0;
		BlockEndState ppEnd = new BlockEndState(); ppEnd.ruleIndex = 0;
		purePrecBlk.endState = ppEnd; ppEnd.startState = purePrecBlk;
		for (ATNState st : new ATNState[] { purePrecBlk, pp1, pp2, pp3, pp3Tok, pp4, pp4Tok, ppEnd }) {
			atn.addState(st);
		}
		purePrecBlk.addTransition(new EpsilonTransition(pp1));
		pp1.addTransition(new AtomTransition(ppEnd, 2));
		purePrecBlk.addTransition(new EpsilonTransition(pp2));
		PrecedencePredicateTransition nullPpt = new PrecedencePredicateTransition(ppEnd, 3);
		nullPpt.target = null; // L393-394!
		pp2.addTransition(nullPpt);
		purePrecBlk.addTransition(new EpsilonTransition(pp3));
		pp3.addTransition(new PrecedencePredicateTransition(pp3Tok, 0)); // activeRows == 0 -> L398!
		pp3Tok.addTransition(new AtomTransition(ppEnd, 5));
		purePrecBlk.addTransition(new EpsilonTransition(pp4));
		pp4.addTransition(new PrecedencePredicateTransition(pp4Tok, 2)); // conflicts on token 2 -> L402!
		pp4Tok.addTransition(new AtomTransition(ppEnd, 2));

		// StarLoopEntryState with exitTarget == null (L221)
		StarLoopEntryState nullExitLoop = new StarLoopEntryState();
		nullExitLoop.precedenceRuleDecision = true; nullExitLoop.ruleIndex = 0;
		atn.addState(nullExitLoop);
		nullExitLoop.addTransition(new EpsilonTransition(starBlk));
		EpsilonTransition nullExitTr = new EpsilonTransition(loopEnd);
		nullExitTr.target = null;
		nullExitLoop.addTransition(nullExitTr);

		// StarLoopEntryState with non-LoopEnd exit (L539) & LoopEnd with 2 transitions (L539) & Atom exit (L543) & anySeeded == false (L299)
		StarLoopEntryState conflictLoop = new StarLoopEntryState();
		conflictLoop.precedenceRuleDecision = true; conflictLoop.ruleIndex = 0;
		BasicState clEnter = new BasicState(); clEnter.ruleIndex = 0;
		BasicState clExit = new BasicState(); clExit.ruleIndex = 0; // not LoopEndState -> L539!
		atn.addState(conflictLoop); atn.addState(clEnter); atn.addState(clExit);
		conflictLoop.addTransition(new EpsilonTransition(clEnter));
		conflictLoop.addTransition(new EpsilonTransition(clExit));
		clEnter.addTransition(new AtomTransition(e0, 2));
		clExit.addTransition(new AtomTransition(e0, 2)); // enter & exit both match ONLY token 2 -> anySeeded == false (L299)!

		LoopEndState badLoopEnd = new LoopEndState(); badLoopEnd.ruleIndex = 0;
		atn.addState(badLoopEnd);
		badLoopEnd.addTransition(new AtomTransition(e0, 1)); // tr != EpsilonTransition -> L543!
		StarLoopEntryState badExitLoop = new StarLoopEntryState();
		badExitLoop.precedenceRuleDecision = true; badExitLoop.ruleIndex = 0;
		atn.addState(badExitLoop);
		badExitLoop.addTransition(new EpsilonTransition(starBlk));
		badExitLoop.addTransition(new EpsilonTransition(badLoopEnd));

		// Empty decision (nAlts == 0) & >127-alt decision (L172)
		BasicBlockStartState emptyDec = new BasicBlockStartState(); emptyDec.ruleIndex = 0;
		BasicBlockStartState hugeDec = new BasicBlockStartState(); hugeDec.ruleIndex = 0;
		atn.addState(emptyDec); atn.addState(hugeDec);
		for (int i = 0; i < 128; i++) {
			hugeDec.addTransition(new EpsilonTransition(op1));
		}

		atn.defineDecisionState(loopA);
		atn.defineDecisionState(starBlk);
		atn.defineDecisionState(purePrecBlk);
		atn.defineDecisionState(nullExitLoop);
		atn.defineDecisionState(conflictLoop);
		atn.defineDecisionState(badExitLoop);
		atn.defineDecisionState(emptyDec);
		atn.defineDecisionState(hugeDec);
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { e0, e1 };
		atn.clearDFA();
		atn.decisionToState.add(null); // ds == null -> L139!

		ATNStaticSummary summary = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(summary);

		// Directly exercise PrecedenceLL1Analyzer L522-523 (short ll1Template) & L187 (null ll1Template) & L158 (tableBytes budget overflow)!
		Method isDirectM = PrecedenceLL1Analyzer.class.getDeclaredMethod("isDirectLoopEndToStop", ATNState.class, RuleStopState.class);
		isDirectM.setAccessible(true);
		assertFalse((Boolean) isDirectM.invoke(null, loopEnd, null)); // ruleStop == null -> L539
		assertFalse((Boolean) isDirectM.invoke(null, clExit, e0));    // not LoopEndState -> L539
		assertFalse((Boolean) isDirectM.invoke(null, badLoopEnd, e0));// AtomTransition -> L543
		LoopEndState twoTrLoopEnd = new LoopEndState();
		twoTrLoopEnd.addTransition(new EpsilonTransition(e0));
		twoTrLoopEnd.addTransition(new EpsilonTransition(e1));
		assertFalse((Boolean) isDirectM.invoke(null, twoTrLoopEnd, e0)); // nt != 1 -> L539
		LoopEndState wrongStopLoopEnd = new LoopEndState();
		wrongStopLoopEnd.addTransition(new EpsilonTransition(e1));
		assertFalse((Boolean) isDirectM.invoke(null, wrongStopLoopEnd, e0)); // target != ruleStop -> L543

		// Budget overflow (L158): precedence 20000 with maxTokenType 100 -> tableBytesL = 20002 * 101 > MAX_TOTAL_STATIC_PRECEDENCE_BYTES!
		ATN bigPrec = new ATN(ATNType.PARSER, 100);
		RuleStartState br0 = new RuleStartState(); br0.isPrecedenceRule = true; br0.ruleIndex = 0;
		StarLoopEntryState bLoop = new StarLoopEntryState(); bLoop.precedenceRuleDecision = true; bLoop.ruleIndex = 0;
		BasicState bGate = new BasicState(); bGate.ruleIndex = 0;
		BasicState bOp = new BasicState(); bOp.ruleIndex = 0;
		LoopEndState bEnd = new LoopEndState(); bEnd.ruleIndex = 0;
		RuleStopState be0 = new RuleStopState(); be0.ruleIndex = 0;
		for (ATNState st : new ATNState[] { br0, bLoop, bGate, bOp, bEnd, be0 }) {
			bigPrec.addState(st);
		}
		br0.stopState = be0;
		br0.addTransition(new AtomTransition(bLoop, 1));
		bLoop.addTransition(new EpsilonTransition(bGate));
		bLoop.addTransition(new EpsilonTransition(bEnd));
		bGate.addTransition(new PrecedencePredicateTransition(bOp, 20000));
		bOp.addTransition(new AtomTransition(bLoop, 2));
		bEnd.addTransition(new EpsilonTransition(be0));
		bigPrec.defineDecisionState(bLoop);
		bigPrec.ruleToStartState = new RuleStartState[] { br0 };
		bigPrec.ruleToStopState = new RuleStopState[] { be0 };
		bigPrec.clearDFA();
		assertNotNull(StaticLL1Analyzer.buildSummary(bigPrec));

		// Also invoke computeStaticPrecedenceTables with short ll1Template (L522-523) and null ll1Template (L187)!
		ATN smallPrec = new ATN(ATNType.PARSER, 4);
		RuleStartState sr0 = new RuleStartState(); sr0.isPrecedenceRule = true; sr0.ruleIndex = 0;
		StarLoopEntryState sLoop = new StarLoopEntryState(); sLoop.precedenceRuleDecision = true; sLoop.ruleIndex = 0;
		BasicState sGate = new BasicState(); sGate.ruleIndex = 0;
		BasicState sOp = new BasicState(); sOp.ruleIndex = 0;
		LoopEndState sEnd = new LoopEndState(); sEnd.ruleIndex = 0;
		RuleStopState se0 = new RuleStopState(); se0.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sr0, sLoop, sGate, sOp, sEnd, se0 }) {
			smallPrec.addState(st);
		}
		sr0.stopState = se0;
		sr0.addTransition(new AtomTransition(sLoop, 1));
		sLoop.addTransition(new EpsilonTransition(sGate));
		sLoop.addTransition(new EpsilonTransition(sEnd));
		sGate.addTransition(new PrecedencePredicateTransition(sOp, 2));
		sOp.addTransition(new AtomTransition(sLoop, 2));
		sEnd.addTransition(new EpsilonTransition(se0));
		smallPrec.defineDecisionState(sLoop);
		smallPrec.ruleToStartState = new RuleStartState[] { sr0 };
		smallPrec.ruleToStopState = new RuleStopState[] { se0 };
		smallPrec.clearDFA();
		// Instantiate StaticLL1Analyzer and PrecedenceLL1Analyzer via reflection to call computeStaticPrecedenceTables(short & null template)
		ATNStaticSummary smallSum = StaticLL1Analyzer.buildSummary(smallPrec);
		assertNotNull(smallSum);
		java.lang.reflect.Constructor<?> slCtor = StaticLL1Analyzer.class.getDeclaredConstructor(ATNState[].class, int.class);
		slCtor.setAccessible(true);
		StaticLL1Analyzer slInst = (StaticLL1Analyzer) slCtor.newInstance((Object) smallPrec.states.toArray(new ATNState[0]), 4);
		int words = 1;
		long[][] z = new long[1][words];
		boolean[] nb = new boolean[1];
		PrecedenceLL1Analyzer pla = new PrecedenceLL1Analyzer(slInst, z, nb, z, nb, z, z, nb, nb);
		assertNotNull(pla.computeStaticPrecedenceTables(smallPrec, smallPrec.ruleToStopState, 1, 1, 5, new byte[1]));
		assertNotNull(pla.computeStaticPrecedenceTables(smallPrec, smallPrec.ruleToStopState, 1, 1, 5, null));
	}

	@Test
	public void testStaticLL1AnalyzerLL1AnalyzerAndStaticSummaryBranches() throws Exception {
		// 1. StaticLL1Analyzer L265-266 (nAlts==0, nAlts>127, ruleIdx<0, ruleIdx>=nRules),
		//    L466-467 & L672-673 (states[k]==null), L557-558 (reachesPred && ruleStart==null),
		//    L655-656 (walkFresh start==null), L744 (label<0 & >maxTok), L771 (nil set), L778 (NotSet maxTok==0), L813 (Range hi=63)
		ATN atn = new ATN(ATNType.PARSER, 64);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicBlockStartState dEmpty = new BasicBlockStartState(); dEmpty.ruleIndex = 0;
		BasicBlockStartState dHuge = new BasicBlockStartState(); dHuge.ruleIndex = 0;
		BasicBlockStartState dNegRule = new BasicBlockStartState(); dNegRule.ruleIndex = -1;
		BasicBlockStartState dHiRule = new BasicBlockStartState(); dHiRule.ruleIndex = 99;
		BasicBlockStartState dValid = new BasicBlockStartState(); dValid.ruleIndex = 0;
		BasicState alt1 = new BasicState(); alt1.ruleIndex = 0;
		BasicState alt1Tok = new BasicState(); alt1Tok.ruleIndex = 0;
		BasicState alt2 = new BasicState(); alt2.ruleIndex = 0;
		BasicState alt3 = new BasicState(); alt3.ruleIndex = 0;
		BasicState nullSlot = new BasicState(); nullSlot.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;

		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		BasicState r1Pred = new BasicState(); r1Pred.ruleIndex = 1;
		RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1;
		r1.stopState = e1;
		r1.addTransition(new PredicateTransition(r1Pred, 1, 0, false));
		r1Pred.addTransition(new EpsilonTransition(e1));

		for (ATNState st : new ATNState[] { r0, dEmpty, dHuge, dNegRule, dHiRule, dValid, alt1, alt1Tok, alt2, alt3, nullSlot, bend, e0, r1, r1Pred, e1 }) {
			atn.addState(st);
		}
		int nullIdx = nullSlot.stateNumber;
		BasicState proxyNull = new BasicState(); proxyNull.stateNumber = nullIdx; proxyNull.ruleIndex = 0;
		atn.states.set(nullIdx, null);

		r0.stopState = e0;
		r0.addTransition(new EpsilonTransition(dValid));
		dValid.endState = bend; bend.startState = dValid;
		dValid.addTransition(new EpsilonTransition(alt1));
		alt1.addTransition(new EpsilonTransition(alt1Tok));
		alt1Tok.addTransition(new RangeTransition(bend, 1, 63));
		alt1Tok.addTransition(new AtomTransition(bend, -2));
		alt1Tok.addTransition(new AtomTransition(bend, 999));
		alt1Tok.addTransition(new SetTransition(bend, new IntervalSet()));
		alt1.addTransition(new EpsilonTransition(proxyNull));
		alt1.addTransition(new RuleTransition(r1, -1, 0, bend));
		alt1.addTransition(new RuleTransition(r1, 99, 0, bend));
		RuleTransition rtNullFollow = new RuleTransition(r1, 1, 0, bend);
		rtNullFollow.followState = null;
		alt1.addTransition(rtNullFollow);
		EpsilonTransition nullTgt = new EpsilonTransition(bend);
		nullTgt.target = null;
		alt1.addTransition(nullTgt);

		dValid.addTransition(new EpsilonTransition(alt2));
		alt2.addTransition(new AtomTransition(bend, 64));
		dValid.addTransition(new EpsilonTransition(alt3));
		alt3.addTransition(new EpsilonTransition(e0));
		bend.addTransition(new EpsilonTransition(e0));

		for (int i = 0; i < 128; i++) {
			dHuge.addTransition(new EpsilonTransition(alt2));
		}
		dNegRule.addTransition(new EpsilonTransition(alt2));
		dHiRule.addTransition(new EpsilonTransition(alt2));

		BasicState badCaller = new BasicState(); badCaller.ruleIndex = -1;
		BasicState badCaller2 = new BasicState(); badCaller2.ruleIndex = 99;
		atn.addState(badCaller); atn.addState(badCaller2);
		e0.addTransition(new EpsilonTransition(badCaller));
		e0.addTransition(new EpsilonTransition(badCaller2));

		atn.defineDecisionState(dEmpty);
		atn.defineDecisionState(dHuge);
		atn.defineDecisionState(dNegRule);
		atn.defineDecisionState(dHiRule);
		atn.defineDecisionState(dValid);
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { e0, e1 };
		atn.clearDFA();

		byte[] dense = new byte[5 * 65];
		StaticLL1Analyzer.seed(atn, dense, 65);
		assertEquals(2, dense[4 * 65 + 64]);

		java.lang.reflect.Constructor<?> slCtor = StaticLL1Analyzer.class.getDeclaredConstructor(ATNState[].class, int.class);
		slCtor.setAccessible(true);
		StaticLL1Analyzer slInst = (StaticLL1Analyzer) slCtor.newInstance((Object) atn.states.toArray(new ATNState[0]), 64);
		assertFalse(slInst.walkFresh(null, true, StaticLL1Analyzer.DEPTH_ZERO, new long[1][2], new boolean[1], null, new long[2], -1));
		Method firstUnderM = StaticLL1Analyzer.class.getDeclaredMethod(
			"computeFirstUnderSubset", RuleStartState[].class, boolean[].class, long[][].class, boolean[].class);
		firstUnderM.setAccessible(true);
		firstUnderM.invoke(slInst, new RuleStartState[] { null }, new boolean[] { true }, new long[1][2], new boolean[1]);

		// NotSetTransition when maxTok == 0 (Token.MIN_USER_TOKEN_TYPE > maxTok -> L778 false!)
		ATN zeroTokAtn = new ATN(ATNType.PARSER, 0);
		RuleStartState zr0 = new RuleStartState(); zr0.ruleIndex = 0;
		RuleStopState ze0 = new RuleStopState(); ze0.ruleIndex = 0;
		zr0.stopState = ze0;
		zeroTokAtn.addState(zr0); zeroTokAtn.addState(ze0);
		zr0.addTransition(new NotSetTransition(ze0, IntervalSet.of(1)));
		zeroTokAtn.ruleToStartState = new RuleStartState[] { zr0 };
		zeroTokAtn.ruleToStopState = new RuleStopState[] { ze0 };
		assertNotNull(StaticLL1Analyzer.buildSummary(zeroTokAtn));

		// 2. LL1Analyzer remaining branches (L61, L375-376, L410, L456, L505, L531)
		ATN ll1Atn = new ATN(ATNType.PARSER, 4);
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		BasicState lm1 = new BasicState(); lm1.ruleIndex = 0;
		BasicState lm = new BasicState(); lm.ruleIndex = 0;
		RuleStopState le0 = new RuleStopState(); le0.ruleIndex = 0;
		lr0.stopState = le0;
		ll1Atn.addState(lr0); ll1Atn.addState(lm1); ll1Atn.addState(lm); ll1Atn.addState(le0);
		lr0.addTransition(new EpsilonTransition(lm1));
		lm1.addTransition(new NullLabelTransition(lm)); // t.label() == null -> L505 false!
		lr0.addTransition(new PredicateTransition(lm, 0, 0, false));
		lm.addTransition(new EpsilonTransition(le0));
		ll1Atn.ruleToStartState = new RuleStartState[] { lr0 };
		ll1Atn.ruleToStopState = new RuleStopState[] { le0 };

		LL1Analyzer subLl1 = new LL1Analyzer(ll1Atn) {
		};
		assertNotNull(subLl1.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.OPAQUE, false));
		assertNotNull(subLl1.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, true));
		assertNotNull(subLl1.LOOK(le0, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false));
		// Also test SEE_THROUGH_DROPPED_CALLEE_PREDS on a custom AbstractPredicateTransition that is neither PrecedencePredicateTransition nor PredicateTransition (L61 8/8!)
		AbstractPredicateTransition customPred = new AbstractPredicateTransition(lm) {
			@Override public int getSerializationType() { return 0; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		};
		assertFalse(LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS.shouldSeeThrough(customPred, true));

		// 3. ATNStaticSummary L434 (initStateNextBits when already initialized)
		ATN emptyRulesAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState er0 = new RuleStartState(); er0.ruleIndex = 0;
		RuleStopState ee0 = new RuleStopState(); ee0.ruleIndex = 0;
		er0.stopState = ee0;
		emptyRulesAtn.addState(er0); emptyRulesAtn.addState(ee0);
		er0.addTransition(new RuleTransition(er0, 0, 0, ee0));
		emptyRulesAtn.ruleToStartState = new RuleStartState[] { er0 };
		emptyRulesAtn.ruleToStopState = new RuleStopState[] { ee0 };
		ATNStaticSummary sumEmpty = StaticLL1Analyzer.buildSummary(emptyRulesAtn);
		assertNotNull(sumEmpty);
		Method initBitsM = ATNStaticSummary.class.getDeclaredMethod("initStateNextBits");
		initBitsM.setAccessible(true);
		assertNotNull(initBitsM.invoke(sumEmpty)); // bits == null -> computes
		assertNotNull(initBitsM.invoke(sumEmpty)); // bits != null -> L434 false!
	}
}
