/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 deep branch sweep across {@link LexerKeywordRuleSim},
 * {@link LexerKeywordAnalyzer}, {@link LexerModeMintermsBuilder}, and
 * {@link MultiHopContextGuard}.
 */
public class TestCovAtnKeywordMintermGuardBranchesIter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildBaseLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 5);
		TokensStartState m0 = new TokensStartState();
		addState(atn, m0, -1);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicState rangeSt = new BasicState();
		BasicState b0 = new BasicState();
		addState(atn, rangeSt, 0);
		addState(atn, b0, 0);
		m0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new EpsilonTransition(rangeSt));
		rangeSt.addTransition(new RangeTransition(b0, 'a', 'z'));
		b0.addTransition(new EpsilonTransition(r0));
		b0.addTransition(new EpsilonTransition(s0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		DFA d0 = new DFA(m0, 0);
		atn.modeToDFA = new DFA[] { d0 };
		atn.decisionToDFA = new DFA[] { d0 };
		return atn;
	}

	@Test
	public void testLexerKeywordRuleSimExhaustiveValidationBranches() {
		// 1. L45: startSn < 0, >= nStates, atn.states.get(startSn) != rsI.
		ATN atn = buildBaseLexerAtn();
		RuleStartState rs = atn.ruleToStartState[0];
		int nStates = atn.states.size();
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, rs, nStates));

		int origSn = rs.stateNumber;
		rs.stateNumber = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, rs, nStates));
		rs.stateNumber = nStates + 5;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, rs, nStates));
		rs.stateNumber = origSn;
		RuleStartState strayRs = new RuleStartState();
		strayRs.stateNumber = origSn;
		strayRs.stopState = rs.stopState;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, strayRs, nStates));

		// 2. L60: null state in atn.states, mismatched stateNumber, nonGreedy DecisionState.
		ATN atnNg = buildBaseLexerAtn();
		BasicBlockStartState ng = new BasicBlockStartState();
		ng.nonGreedy = true;
		addState(atnNg, ng, 0);
		atnNg.ruleToStartState[0].addTransition(new EpsilonTransition(ng));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atnNg, atnNg.ruleToStartState[0], atnNg.states.size()));

		ATN atnMis = buildBaseLexerAtn();
		BasicState mis = new BasicState();
		addState(atnMis, mis, 0);
		atnMis.ruleToStartState[0].addTransition(new EpsilonTransition(mis));
		mis.stateNumber = 999; // triggers L86 tSn >= nStates!
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atnMis, atnMis.ruleToStartState[0], atnMis.states.size()));
		mis.stateNumber = -1; // triggers L86 tSn < 0!
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atnMis, atnMis.ruleToStartState[0], atnMis.states.size()));
		BasicState other = new BasicState();
		other.stateNumber = atnMis.ruleToStartState[0].stateNumber;
		atnMis.ruleToStartState[0].setTransition(atnMis.ruleToStartState[0].getNumberOfTransitions() - 1,
			new EpsilonTransition(other)); // triggers L86 atn.states.get(tSn) != tr.target!
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atnMis, atnMis.ruleToStartState[0], atnMis.states.size()));

		// 3. L82 (tr == null via custom ATNState) & L116 (stopState bad sn, nullable, len-1-only, unmatchable).
		ATN atnNullTr = buildBaseLexerAtn();
		ATNState nullTrHost = new ATNState() {
			@Override public int getStateType() { return BASIC; }
			@Override public int getNumberOfOptimizedTransitions() { return 1; }
			@Override public Transition getOptimizedTransition(int i) { return null; }
		};
		addState(atnNullTr, nullTrHost, 0);
		atnNullTr.ruleToStartState[0].addTransition(new EpsilonTransition(nullTrHost));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(atnNullTr, atnNullTr.ruleToStartState[0], atnNullTr.states.size()));
		// computeFirstMask & matchesRuleExact hitting tr == null (L196, L251, L291, L330)!
		long[] fl = new long[1];
		long[] fh = new long[1];
		LexerKeywordRuleSim.computeFirstMask(atnNullTr, atnNullTr.ruleToStartState[0], 0, fl, fh, atnNullTr.states.size());
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atnNullTr, atnNullTr.ruleToStartState[0], "!", atnNullTr.states.size()));

		// Length-1-only rule (canMatchLen2 == false -> L116) & bad stopSn (<0, >=nStates -> L116).
		ATN len1Atn = new ATN(ATNType.LEXER, 2);
		RuleStartState l1r = new RuleStartState();
		RuleStopState l1s = new RuleStopState();
		l1r.stopState = l1s;
		addState(len1Atn, l1r, 0);
		addState(len1Atn, l1s, 0);
		l1r.addTransition(new AtomTransition(l1s, 'a'));
		len1Atn.ruleToStartState = new RuleStartState[] { l1r };
		len1Atn.ruleToStopState = new RuleStopState[] { l1s };
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(len1Atn, l1r, len1Atn.states.size()));
		l1s.stateNumber = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(len1Atn, l1r, len1Atn.states.size()));

		// 4. L72, L124, L128, L140: Fragment RuleTransition with invalid ruleIndex, followState, and fStop!
		ATN fragAtn = new ATN(ATNType.LEXER, 2);
		RuleStartState fr0 = new RuleStartState();
		RuleStopState fs0 = new RuleStopState();
		fr0.stopState = fs0;
		RuleStartState fr1 = new RuleStartState();
		RuleStopState fs1 = new RuleStopState();
		fr1.stopState = fs1;
		addState(fragAtn, fr0, 0); addState(fragAtn, fs0, 0);
		addState(fragAtn, fr1, 1); addState(fragAtn, fs1, 1);
		BasicState fFol = new BasicState();
		BasicState fFolRange = new BasicState();
		addState(fragAtn, fFol, 0);
		addState(fragAtn, fFolRange, 0);
		fr1.addTransition(new RangeTransition(fs1, 'a', 'z'));
		fFol.addTransition(new EpsilonTransition(fFolRange));
		fFolRange.addTransition(new RangeTransition(fs0, 'a', 'z'));
		fragAtn.ruleToStartState = new RuleStartState[] { fr0, fr1 };
		fragAtn.ruleToStopState = new RuleStopState[] { fs0, fs1 };

		// Valid fragment call first, plus second call to same fragment after fStop already visited (hits L140 vis1)!
		BasicState fFol2 = new BasicState();
		addState(fragAtn, fFol2, 0);
		fFol2.addTransition(new EpsilonTransition(fs0));
		fr0.addTransition(new RuleTransition(fr1, 1, 0, fFol));
		fFol.addTransition(new RuleTransition(fr1, 1, 0, fFol2));
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));

		// Fragment stopState with negative/OOB ruleIndex (L72) & null/bad ruleToStopState[1] (L140).
		fs1.ruleIndex = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		fs1.ruleIndex = 99;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		fs1.ruleIndex = 1;

		// Bad RuleTransition ruleIndex (< 0, >= nRules -> L124) & bad followState sn (< 0, >= nStates, mismatched -> L128).
		fr0.setTransition(0, new RuleTransition(fr1, -1, 0, fFol));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		fr0.setTransition(0, new RuleTransition(fr1, 99, 0, fFol));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		BasicState badFol = new BasicState();
		badFol.stateNumber = -1;
		fr0.setTransition(0, new RuleTransition(fr1, 1, 0, badFol));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		badFol.stateNumber = 999;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));
		badFol.stateNumber = fr0.stateNumber; // mismatched states.get(fsn) != followState
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fragAtn, fr0, fragAtn.states.size()));

		// 5. L317 & L335: epsilonClose retSn < 0, atn.states.get(retSn) == null, depth >= MAX_RULE_CALL_DEPTH (16).
		ATN deepAtn = new ATN(ATNType.LEXER, 2);
		RuleStartState dr = new RuleStartState();
		RuleStopState ds = new RuleStopState();
		dr.stopState = ds;
		addState(deepAtn, dr, 0); addState(deepAtn, ds, 0);
		dr.addTransition(new RuleTransition(dr, 0, 0, ds)); // infinite left recursion -> depth >= 16 (L335)!
		deepAtn.ruleToStartState = new RuleStartState[] { dr };
		deepAtn.ruleToStopState = new RuleStopState[] { ds };
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(deepAtn, dr, "a", deepAtn.states.size()));

		ATN nullRetAtn = new ATN(ATNType.LEXER, 2);
		RuleStartState nr0 = new RuleStartState(); RuleStopState ns0 = new RuleStopState(); nr0.stopState = ns0;
		RuleStartState nr1 = new RuleStartState(); RuleStopState ns1 = new RuleStopState(); nr1.stopState = ns1;
		addState(nullRetAtn, nr0, 0); addState(nullRetAtn, ns0, 0);
		addState(nullRetAtn, nr1, 1); addState(nullRetAtn, ns1, 1);
		BasicState nullSlotFol = new BasicState();
		addState(nullRetAtn, nullSlotFol, 0);
		int nullSlotIdx = nullSlotFol.stateNumber;
		nullRetAtn.states.set(nullSlotIdx, null);
		nr0.addTransition(new RuleTransition(nr1, 1, 0, nullSlotFol));
		nr1.addTransition(new EpsilonTransition(ns1));
		nullRetAtn.ruleToStartState = new RuleStartState[] { nr0, nr1 };
		nullRetAtn.ruleToStopState = new RuleStopState[] { ns0, ns1 };
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(nullRetAtn, nr0, "a", nullRetAtn.states.size()));
	}

	@Test
	public void testLexerKeywordAnalyzerExhaustiveGuardBranches() {
		// 1. L65: parser ATN, mode < 0, mode >= size, null ruleToStartState, null ruleToTokenType.
		ATN pAtn = new ATN(ATNType.PARSER, 2);
		assertNull(LexerKeywordAnalyzer.analyze(pAtn, 0));
		ATN lAtn = buildBaseLexerAtn();
		assertNull(LexerKeywordAnalyzer.analyze(lAtn, -1));
		assertNull(LexerKeywordAnalyzer.analyze(lAtn, 5));
		ATN nullArr = buildBaseLexerAtn();
		nullArr.ruleToStartState = null;
		assertNull(LexerKeywordAnalyzer.analyze(nullArr, 0));
		ATN nullTok = buildBaseLexerAtn();
		nullTok.ruleToTokenType = null;
		assertNull(LexerKeywordAnalyzer.analyze(nullTok, 0));

		// 2. L74: modeStart == null, < 2 transitions, empty atn.states.
		ATN nullMode = buildBaseLexerAtn();
		nullMode.modeToStartState.set(0, null);
		assertNull(LexerKeywordAnalyzer.analyze(nullMode, 0));
		ATN oneTrans = buildBaseLexerAtn();
		assertNull(LexerKeywordAnalyzer.analyze(oneTrans, 0));
		ATN emptyStates = buildBaseLexerAtn();
		emptyStates.states.clear();
		assertNull(LexerKeywordAnalyzer.analyze(emptyStates, 0));

		// 3. L150, L156, L161: non-epsilon transition on modeStart, precedence rule, bad ruleIndex, mismatched optTr.
		ATN badRaw = buildBaseLexerAtn();
		BasicState badRawHost = new BasicState();
		addState(badRaw, badRawHost, 0);
		badRaw.modeToStartState.get(0).setTransition(0, new AtomTransition(badRaw.ruleToStopState[0], 'z'));
		assertNull(LexerKeywordAnalyzer.analyze(badRaw, 0));

		ATN precRule = buildBaseLexerAtn();
		precRule.ruleToStartState[0].isPrecedenceRule = true;
		precRule.modeToStartState.get(0).addTransition(new EpsilonTransition(precRule.ruleToStartState[0]));
		assertNull(LexerKeywordAnalyzer.analyze(precRule, 0));

		// 4. L112 (idTokenType > Short.MAX_VALUE), L127 (2 disjoint candidate ID rules tie-break on chars),
		//    L194/L215/L219 (cycle in extractDfs, nullable keyword depth==0).
		ATN twoIds = new ATN(ATNType.LEXER, 60);
		TokensStartState m = new TokensStartState();
		addState(twoIds, m, -1);
		twoIds.modeToStartState.add(m);
		int nRules = 41;
		RuleStartState[] starts = new RuleStartState[nRules];
		RuleStopState[] stops = new RuleStopState[nRules];
		int[] types = new int[nRules];

		// Rule 0: cyclic keyword (hits inPath[sn] on L215!).
		RuleStartState cycS = new RuleStartState(); RuleStopState cycE = new RuleStopState(); cycS.stopState = cycE;
		addState(twoIds, cycS, 0); addState(twoIds, cycE, 0);
		cycS.addTransition(new EpsilonTransition(cycS));
		starts[0] = cycS; stops[0] = cycE; types[0] = 2; m.addTransition(new EpsilonTransition(cycS));

		// Rule 1: nullable keyword (depth == 0 at stopState -> L219!).
		RuleStartState nulS = new RuleStartState(); RuleStopState nulE = new RuleStopState(); nulS.stopState = nulE;
		addState(twoIds, nulS, 1); addState(twoIds, nulE, 1);
		nulS.addTransition(new EpsilonTransition(nulE));
		starts[1] = nulS; stops[1] = nulE; types[1] = 3; m.addTransition(new EpsilonTransition(nulS));

		// Rules 2..19: 18 lowercase 2-char keywords "aa".."ar" (36 total chars).
		for (int k = 2; k < 20; k++) {
			RuleStartState ks = new RuleStartState(); RuleStopState ke = new RuleStopState(); ks.stopState = ke;
			addState(twoIds, ks, k); addState(twoIds, ke, k);
			BasicState c1 = new BasicState();
			addState(twoIds, c1, k);
			ks.addTransition(new AtomTransition(c1, 'a'));
			c1.addTransition(new AtomTransition(ke, 'a' + (k - 2)));
			starts[k] = ks; stops[k] = ke; types[k] = 10 + k; m.addTransition(new EpsilonTransition(ks));
		}

		// Rules 20..37: 18 uppercase 3-char keywords "AAA".."AAR" (54 total chars > 36 -> wins L127 chars > bestChars tie-break!).
		for (int k = 20; k < 38; k++) {
			RuleStartState ks = new RuleStartState(); RuleStopState ke = new RuleStopState(); ks.stopState = ke;
			addState(twoIds, ks, k); addState(twoIds, ke, k);
			BasicState c1 = new BasicState(); BasicState c2 = new BasicState();
			addState(twoIds, c1, k); addState(twoIds, c2, k);
			ks.addTransition(new AtomTransition(c1, 'A'));
			c1.addTransition(new AtomTransition(c2, 'A'));
			c2.addTransition(new AtomTransition(ke, 'A' + (k - 20)));
			starts[k] = ks; stops[k] = ke; types[k] = 20 + k; m.addTransition(new EpsilonTransition(ks));
		}

		// Rule 38: ID candidate [0-9]+ with out-of-range tokenType (> Short.MAX_VALUE -> L112!).
		RuleStartState idBad = new RuleStartState(); RuleStopState idBadE = new RuleStopState(); idBad.stopState = idBadE;
		BasicState idBadM = new BasicState();
		addState(twoIds, idBad, 38); addState(twoIds, idBadE, 38); addState(twoIds, idBadM, 38);
		idBad.addTransition(new RangeTransition(idBadM, '0', '9'));
		idBadM.addTransition(new EpsilonTransition(idBad));
		idBadM.addTransition(new EpsilonTransition(idBadE));
		starts[38] = idBad; stops[38] = idBadE; types[38] = Short.MAX_VALUE + 5; m.addTransition(new EpsilonTransition(idBad));

		// Rule 39: lowercase ID [a-z]+ (18 keywords, 36 chars); Rule 40: uppercase ID [A-Z]+ (18 keywords, 54 chars -> wins tie-break!).
		RuleStartState idLo = new RuleStartState(); RuleStopState idLoE = new RuleStopState(); idLo.stopState = idLoE;
		BasicState idLoM = new BasicState();
		addState(twoIds, idLo, 39); addState(twoIds, idLoE, 39); addState(twoIds, idLoM, 39);
		idLo.addTransition(new RangeTransition(idLoM, 'a', 'z'));
		idLoM.addTransition(new EpsilonTransition(idLo));
		idLoM.addTransition(new EpsilonTransition(idLoE));
		starts[39] = idLo; stops[39] = idLoE; types[39] = 1; m.addTransition(new EpsilonTransition(idLo));

		RuleStartState idHi = new RuleStartState(); RuleStopState idHiE = new RuleStopState(); idHi.stopState = idHiE;
		BasicState idHiM = new BasicState();
		addState(twoIds, idHi, 40); addState(twoIds, idHiE, 40); addState(twoIds, idHiM, 40);
		idHi.addTransition(new RangeTransition(idHiM, 'A', 'Z'));
		idHiM.addTransition(new EpsilonTransition(idHi));
		idHiM.addTransition(new EpsilonTransition(idHiE));
		starts[40] = idHi; stops[40] = idHiE; types[40] = 59; m.addTransition(new EpsilonTransition(idHi));

		twoIds.ruleToStartState = starts;
		twoIds.ruleToStopState = stops;
		twoIds.ruleToTokenType = types;
		twoIds.lexerActions = new LexerAction[0];
		twoIds.modeToDFA = new DFA[] { new DFA(m, 0) };
		twoIds.decisionToDFA = twoIds.modeToDFA;
		LexerKeywordTable kw = LexerKeywordAnalyzer.analyze(twoIds, 0);
		assertNotNull(kw);
		assertEquals(59, kw.getIdentifierType());
	}

	@Test
	public void testLexerModeMintermsBuilderAndMultiHopGuardBranches() {
		// 1. LexerModeMintermsBuilder L127, L163, L169, L320, L337.
		ATN badStartAtn = buildBaseLexerAtn();
		TokensStartState ms = badStartAtn.modeToStartState.get(0);
		int origSn = ms.stateNumber;
		ms.stateNumber = -1;
		assertNotNull(LexerModeMintermsBuilder.build(badStartAtn, 0));
		ms.stateNumber = badStartAtn.states.size() + 5;
		assertNotNull(LexerModeMintermsBuilder.build(badStartAtn, 0));
		ms.stateNumber = origSn;

		// Target & RuleTransition followState with null / <0 / >=nStates / already visited (L163, L169).
		ATN trAtn = buildBaseLexerAtn();
		RuleStartState trRs = trAtn.ruleToStartState[0];
		BasicState negSt = new BasicState(); negSt.stateNumber = -1;
		BasicState oobSt = new BasicState(); oobSt.stateNumber = 999;
		Transition nullT = new EpsilonTransition(trRs);
		nullT.target = null;
		trRs.addTransition(nullT);
		trRs.addTransition(new EpsilonTransition(negSt));
		trRs.addTransition(new EpsilonTransition(oobSt));
		trRs.addTransition(new RuleTransition(trRs, 0, 0, negSt));
		trRs.addTransition(new RuleTransition(trRs, 0, 0, oobSt));
		trRs.addTransition(new RuleTransition(trRs, 0, 0, trRs.stopState)); // already visited followState!
		// Full-range SetTransition & NotSetTransition on separate non-epsilon host states (no mixed eps/non-eps!).
		BasicState setHost = new BasicState();
		addState(trAtn, setHost, 0);
		trRs.addTransition(new EpsilonTransition(setHost));
		setHost.addTransition(new SetTransition(trRs.stopState, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT)));
		setHost.addTransition(new NotSetTransition(trRs.stopState, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT)));
		assertNotNull(LexerModeMintermsBuilder.build(trAtn, 0));

		// 2. MultiHopContextGuard L92, L99, L195, L212, L244, L304, L313, L376.
		ATN gAtn = new ATN(ATNType.PARSER, 6);
		RuleStartState gr0 = new RuleStartState(); RuleStopState gs0 = new RuleStopState(); gr0.stopState = gs0;
		RuleStartState gr1 = new RuleStartState(); RuleStopState gs1 = new RuleStopState(); gr1.stopState = gs1;
		addState(gAtn, gr0, 0); addState(gAtn, gs0, 0);
		addState(gAtn, gr1, 1); addState(gAtn, gs1, 1);
		BasicState caller0 = new BasicState();
		BasicState fol0 = new BasicState();
		BasicState callerBadCallee = new BasicState();
		BasicState callerNegCallee = new BasicState();
		BasicState callerBadRule = new BasicState();
		addState(gAtn, caller0, 0);
		addState(gAtn, fol0, 0);
		addState(gAtn, callerBadCallee, 0);
		addState(gAtn, callerNegCallee, 0);
		addState(gAtn, callerBadRule, 99); // callerRule >= nRules (L313)
		gr0.addTransition(new EpsilonTransition(caller0));
		caller0.addTransition(new RuleTransition(gr1, 1, 0, fol0));
		fol0.addTransition(new AtomTransition(gs0, 3));
		gs1.addTransition(new EpsilonTransition(fol0));
		callerBadCallee.addTransition(new RuleTransition(gr1, 99, 0, fol0)); // callee >= nRules (L99)
		callerNegCallee.addTransition(new RuleTransition(gr1, -1, 0, fol0)); // callee < 0 (L99)
		callerBadRule.addTransition(new RuleTransition(gr1, 1, 0, gs0));     // pass caller with ruleIndex >= nRules (L313)

		BasicState nullSlot = new BasicState();
		addState(gAtn, nullSlot, 0);
		BasicState mismatchSt = new BasicState();
		addState(gAtn, mismatchSt, 0);
		gr1.addTransition(new AtomTransition(gs1, 1));
		gAtn.ruleToStartState = new RuleStartState[] { gr0, gr1 };
		gAtn.ruleToStopState = new RuleStopState[] { gs0, gs1 };
		gAtn.decisionToDFA = new DFA[0];
		gAtn.freezeStatesSnapshot();

		ATNStaticSummary gSum = gAtn.getStaticSummary();
		assertNotNull(gSum);
		// Corrupt snapshot copy to exercise L92 (null state & mismatched stateNumber) in CallerIndex!
		ATNState[] customSnap = gSum.statesSnapshot.clone();
		customSnap[nullSlot.stateNumber] = null;
		mismatchSt.stateNumber = 9999;
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(customSnap, gSum.ruleCount);
		StaticLL1Analyzer an = StaticLL1Analyzer.createForSummary(gSum);

		// buildForToken with tok out of range (L244) & rootDanger = true (L304).
		assertNotNull(MultiHopContextGuard.buildForToken(gSum, an, ci, 1, 1, 1));
		assertNotNull(MultiHopContextGuard.buildForToken(gSum, an, ci, 1, 1, -1));
		assertNotNull(MultiHopContextGuard.buildForToken(gSum, an, ci, 1, 1, 999));
		MultiHopContextGuard guard = MultiHopContextGuard.buildForToken(gSum, an, ci, 1, 1, 1);
		assertNotNull(guard);

		// eval() branches: tail_call_preserves_sll=false, optimize_tail_calls=false, EMPTY context, OOB inv, tail-skip loop (L195, L212).
		ParserATNSimulator gSim = new ParserATNSimulator(null, gAtn);
		int[] retTable = InvokingReturnStateSupport.buildInvokingReturnStates(gAtn);
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(gSim, retTable, ParserRuleContext.EMPTY));
		gSim.tail_call_preserves_sll = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(gSim, retTable, new ParserRuleContext(new ParserRuleContext(), caller0.stateNumber)));
		gSim.tail_call_preserves_sll = true;
		gSim.optimize_tail_calls = false;
		assertEquals(1, guard.eval(gSim, retTable, new ParserRuleContext(new ParserRuleContext(), caller0.stateNumber)));
		gSim.optimize_tail_calls = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, guard.eval(gSim, retTable, new ParserRuleContext(new ParserRuleContext(), -1)));

		// tryBuildForFlatConflict guard branches (L376): non-readonly configs, empty configs, semanticContext configs.
		BasicBlockStartState dfaDec = new BasicBlockStartState();
		addState(gAtn, dfaDec, 0);
		DFA dummyDfa = new DFA(dfaDec, 0);
		DFAState mutState = new DFAState(dummyDfa, new ATNConfigSet());
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			gSum, an, ci, 1, mutState, new DFAState[2], 1, new java.util.IdentityHashMap<DFAState, Integer>(),
			new int[3], new int[0], new DFAState[0]));
		DFAState emptyRo = new DFAState(dummyDfa, new ATNConfigSet().clone(true));
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			gSum, an, ci, 1, emptyRo, new DFAState[2], 1, new java.util.IdentityHashMap<DFAState, Integer>(),
			new int[3], new int[0], new DFAState[0]));
		ATNConfigSet predCs = new ATNConfigSet();
		predCs.add(ATNConfig.create(gr1, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFAState predState = new DFAState(dummyDfa, predCs.clone(true));
		assertNull(MultiHopContextGuard.tryBuildForFlatConflict(
			gSum, an, ci, 1, predState, new DFAState[2], 1, new java.util.IdentityHashMap<DFAState, Integer>(),
			new int[3], new int[0], new DFAState[0]));
	}

	@Test
	public void testLexerKeywordAnalyzerDeepBranches() throws Exception {
		// 1. LexerKeywordAnalyzer L74 (atn.states.isEmpty()), L150 (null/non-eps rawTr), L156 (optTr null/non-eps/mismatch),
		//    L161 (isPrecedenceRule, ruleIndex >= ruleCount, stopState == null), L194 (out.isEmpty() on 0-transition rule),
		//    L215 (sn < 0, sn >= nStates, states.get(sn) != st, inPath[sn]), L219 (wrong stopState, depth == 0, optTrans != 0)!
		ATN emptyStatesAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState detachedMs = new TokensStartState();
		detachedMs.addTransition(new EpsilonTransition(new RuleStartState()));
		detachedMs.addTransition(new EpsilonTransition(new RuleStartState()));
		emptyStatesAtn.modeToStartState.add(detachedMs);
		emptyStatesAtn.ruleToStartState = new RuleStartState[2];
		emptyStatesAtn.ruleToTokenType = new int[] { 1, 2 };
		assertNull(LexerKeywordAnalyzer.analyze(emptyStatesAtn, 0, 1)); // atn.states.isEmpty() (L74)

		// L150/L156/L161: resolveModeRuleStarts branches
		ATN badTrAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState bms = new TokensStartState(); addState(badTrAtn, bms, -1);
		badTrAtn.modeToStartState.add(bms);
		RuleStartState br0 = new RuleStartState(); RuleStopState bs0 = new RuleStopState(); br0.stopState = bs0;
		RuleStartState br1 = new RuleStartState(); RuleStopState bs1 = new RuleStopState(); br1.stopState = bs1;
		addState(badTrAtn, br0, 0); addState(badTrAtn, bs0, 0);
		addState(badTrAtn, br1, 1); addState(badTrAtn, bs1, 1);
		badTrAtn.ruleToStartState = new RuleStartState[] { br0, br1 };
		badTrAtn.ruleToStopState = new RuleStopState[] { bs0, bs1 };
		badTrAtn.ruleToTokenType = new int[] { 1, 2 };
		bms.addTransition(new EpsilonTransition(br0));
		bms.addTransition(new EpsilonTransition(br1));
		// optTr mismatch (L156): modeStart optimized with wrong target, non-epsilon, and null!
		bms.addOptimizedTransition(new EpsilonTransition(br1)); // target != rawTr.target!
		bms.addOptimizedTransition(new EpsilonTransition(br1));
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		bms.setOptimizedTransition(0, new AtomTransition(br0, 'a')); // optTr non-EPSILON!
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		bms.optimizedTransitions.set(0, null); // optTr == null!
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		bms.optimizedTransitions.set(0, new EpsilonTransition(br0));
		// L161: isPrecedenceRule, ruleIndex >= ruleCount, stopState == null
		br0.isPrecedenceRule = true;
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		br0.isPrecedenceRule = false;
		br1.ruleIndex = 99;
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		br1.ruleIndex = 1;
		br1.stopState = null;
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));
		br1.stopState = bs1;
		// L150: rawTr == null
		bms.transitions.set(0, null);
		assertNull(LexerKeywordAnalyzer.analyze(badTrAtn, 0, 1));

		// L112 (idTokenType > MAX_COMPACT_TYPE) & L127 (two candidate ID rules with equal surviving rules, different chars!)
		// & L194 (0-transition rule -> out.isEmpty()) & L215/L219 (extractDfs guard branches)!
		ATN cmpAtn = new ATN(ATNType.LEXER, 40000);
		TokensStartState cms = new TokensStartState(); addState(cmpAtn, cms, -1);
		cmpAtn.modeToStartState.add(cms);
		int nRules = 8;
		cmpAtn.ruleToStartState = new RuleStartState[nRules];
		cmpAtn.ruleToStopState = new RuleStopState[nRules];
		cmpAtn.ruleToTokenType = new int[] { 1, 2, 3, 4, 5, 6, 35000, 7 }; // rule 6 has tokenType > MAX_COMPACT_TYPE!
		RuleStartState[] crs = new RuleStartState[nRules];
		for (int i = 0; i < nRules; i++) {
			crs[i] = new RuleStartState();
			RuleStopState st = new RuleStopState();
			crs[i].stopState = st;
			addState(cmpAtn, crs[i], i);
			addState(cmpAtn, st, i);
			cmpAtn.ruleToStartState[i] = crs[i];
			cmpAtn.ruleToStopState[i] = st;
			cms.addTransition(new EpsilonTransition(crs[i]));
		}
		// Rule 0: 0 transitions -> extractDfs returns true with out.isEmpty() (L194!)
		// Rule 1: literal "ab" (length 2, [a-z])
		BasicState k1a = new BasicState(); addState(cmpAtn, k1a, 1);
		crs[1].addTransition(new AtomTransition(k1a, 'a'));
		k1a.addTransition(new AtomTransition(crs[1].stopState, 'b'));
		// Rule 2: literal "12345" (length 5, [0-9])
		ATNState curD = crs[2];
		for (int c = 0; c < 5; c++) {
			ATNState nxt = (c == 4) ? crs[2].stopState : new BasicState();
			if (nxt != crs[2].stopState) addState(cmpAtn, nxt, 2);
			curD.addTransition(new AtomTransition(nxt, '1' + c));
			curD = nxt;
		}
		// Rule 3: ID1 -> [a-z]+ (factors 1 rule "ab", chars = 2 -> sets bestRules=1, bestChars=2)
		BasicState id1b = new BasicState(); addState(cmpAtn, id1b, 3);
		crs[3].addTransition(new RangeTransition(id1b, 'a', 'z'));
		id1b.addTransition(new EpsilonTransition(crs[3]));
		id1b.addTransition(new EpsilonTransition(crs[3].stopState));
		// Rule 4: ID2 -> [0-9]+ (factors 1 rule "12345", surviving == bestRules (1) && chars (5) > bestChars (2) -> L127 true!)
		BasicState id2b = new BasicState(); addState(cmpAtn, id2b, 4);
		crs[4].addTransition(new RangeTransition(id2b, '0', '9'));
		id2b.addTransition(new EpsilonTransition(crs[4]));
		id2b.addTransition(new EpsilonTransition(crs[4].stopState));
		// Rule 5: ID3 -> [a-z]+ again (surviving == bestRules (1) && chars (2) <= bestChars (5) -> L127 false!)
		BasicState id3b = new BasicState(); addState(cmpAtn, id3b, 5);
		crs[5].addTransition(new RangeTransition(id3b, 'a', 'z'));
		id3b.addTransition(new EpsilonTransition(crs[5]));
		id3b.addTransition(new EpsilonTransition(crs[5].stopState));
		// Rule 6: ID with tokenType = 35000 > MAX_COMPACT_TYPE (L112!)
		BasicState id4b = new BasicState(); addState(cmpAtn, id4b, 6);
		crs[6].addTransition(new RangeTransition(id4b, 'a', 'z'));
		id4b.addTransition(new EpsilonTransition(crs[6]));
		id4b.addTransition(new EpsilonTransition(crs[6].stopState));
		// Rule 7: epsilon straight to stop (depth == 0 -> L219!)
		crs[7].addTransition(new EpsilonTransition(crs[7].stopState));
		LexerKeywordTable kwTbl = LexerKeywordAnalyzer.analyze(cmpAtn, 0, 1);
		assertNotNull(kwTbl);
		assertEquals(5, kwTbl.identifierType); // ID2 (tokenType 5) won tie-break by chars (5 > 2)!

		// Direct extractDfs checks for L215 (sn < 0, sn >= nStates, states.get(sn) != st, inPath[sn]) & L219 (wrong stop, optTrans != 0)
		Class<?>[] dfsSig = new Class<?>[] {
			ATN.class, ATNState.class, RuleStopState.class, int.class, boolean[].class, char[].class, int.class,
			java.util.List.class, int[].class
		};
		BasicState negSt = new BasicState(); negSt.stateNumber = -1;
		BasicState oobSt = new BasicState(); oobSt.stateNumber = 9999;
		BasicState imposter = new BasicState(); imposter.stateNumber = 0; // states.get(0) != imposter
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", dfsSig,
			cmpAtn, negSt, crs[1].stopState, cmpAtn.states.size(), new boolean[cmpAtn.states.size()], new char[32], 0,
			new java.util.ArrayList<String>(), new int[1]));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", dfsSig,
			cmpAtn, oobSt, crs[1].stopState, cmpAtn.states.size(), new boolean[cmpAtn.states.size()], new char[32], 0,
			new java.util.ArrayList<String>(), new int[1]));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", dfsSig,
			cmpAtn, imposter, crs[1].stopState, cmpAtn.states.size(), new boolean[cmpAtn.states.size()], new char[32], 0,
			new java.util.ArrayList<String>(), new int[1]));
		// Wrong stopState (crs[2].stopState != crs[1].stopState) at depth 1 -> L219!
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", dfsSig,
			cmpAtn, crs[2].stopState, crs[1].stopState, cmpAtn.states.size(), new boolean[cmpAtn.states.size()], new char[32], 1,
			new java.util.ArrayList<String>(), new int[1]));
		// stopState with optimizedTransition != 0 -> L219!
		crs[1].stopState.addTransition(new EpsilonTransition(k1a));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(LexerKeywordAnalyzer.class, "extractDfs", dfsSig,
			cmpAtn, crs[1].stopState, crs[1].stopState, cmpAtn.states.size(), new boolean[cmpAtn.states.size()], new char[32], 1,
			new java.util.ArrayList<String>(), new int[1]));
	}

	@Test
	public void testLexerKeywordRuleSimAndMintermCacheDeepBranches() {
		// 2. LexerKeywordRuleSim L60 (st==null, stateNumber!=sn, nonGreedy), L73-74 (!enqueueFollows), L116, L140, L227!
		ATN simAtn = new ATN(ATNType.LEXER, 4);
		RuleStartState sr0 = new RuleStartState(); RuleStopState ss0 = new RuleStopState(); sr0.stopState = ss0;
		RuleStartState sr1 = new RuleStartState(); RuleStopState ss1 = new RuleStopState(); sr1.stopState = ss1;
		addState(simAtn, sr0, 0); addState(simAtn, ss0, 0);
		addState(simAtn, sr1, 1); addState(simAtn, ss1, 1);
		simAtn.ruleToStartState = new RuleStartState[] { sr0, sr1 };
		simAtn.ruleToStopState = new RuleStopState[] { ss0, ss1 };
		// Non-greedy decision inside ID rule -> L60 nonGreedy!
		BasicBlockStartState ngBlk = new BasicBlockStartState(); ngBlk.nonGreedy = true;
		addState(simAtn, ngBlk, 0);
		sr0.addTransition(new EpsilonTransition(ngBlk));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ngBlk.nonGreedy = false;
		// Mismatched stateNumber on visited state -> L60 st.stateNumber != sn!
		int origSn = ngBlk.stateNumber;
		ngBlk.stateNumber = 999;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ngBlk.stateNumber = origSn;
		// Null slot in atn.states reached -> L60 st == null!
		simAtn.states.set(origSn, null);
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		simAtn.states.set(origSn, ngBlk);
		// Fragment call with fStop == null / fStop.stateNumber < 0 / >= nStates (L140!) and followState invalid -> L73-74!
		BasicState fragFol = new BasicState(); addState(simAtn, fragFol, 0);
		ngBlk.addTransition(new RuleTransition(sr1, 1, 0, fragFol));
		sr1.addTransition(new AtomTransition(ss1, 'a'));
		fragFol.addTransition(new EpsilonTransition(ss0));
		simAtn.ruleToStopState[1] = null; // fStop == null (L140)
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		simAtn.ruleToStopState[1] = ss1;
		int origStop1 = ss1.stateNumber;
		ss1.stateNumber = -1; // fStop.stateNumber < 0 (L140)
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ss1.stateNumber = 9999; // fStop.stateNumber >= nStates (L140)
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ss1.stateNumber = origStop1;
		// stopSn < 0, >= nStates, vis0[stopSn] (matches empty string!), !vis1[stopSn], !canMatchLen2 (L116!)
		int origStop0 = ss0.stateNumber;
		ss0.stateNumber = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ss0.stateNumber = 9999;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		ss0.stateNumber = origStop0;
		// Only matches 1 char 'a' -> !canMatchLen2 (L116)
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));
		// Epsilon straight to stop -> vis0[stopSn] == true (L116)
		sr0.addTransition(new EpsilonTransition(ss0));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, sr0, simAtn.states.size()));

		// L227: matchesRuleExact reaching rs.stopState with non-empty ctx (right-recursive rule calling itself after 'a'!)
		ATN recAtn = new ATN(ATNType.LEXER, 4);
		RuleStartState rec0 = new RuleStartState(); RuleStopState recStop = new RuleStopState(); rec0.stopState = recStop;
		BasicState recBody = new BasicState(); BasicState recAfterA = new BasicState();
		BasicState recCall = new BasicState(); BasicState recAfterCall = new BasicState();
		addState(recAtn, rec0, 0); addState(recAtn, recStop, 0);
		addState(recAtn, recBody, 0); addState(recAtn, recAfterA, 0);
		addState(recAtn, recCall, 0); addState(recAtn, recAfterCall, 0);
		recAtn.ruleToStartState = new RuleStartState[] { rec0 };
		recAtn.ruleToStopState = new RuleStopState[] { recStop };
		// rec0 -> 'a' -> recAfterA -> (eps -> recStop | eps -> recCall(RuleTransition rec0 -> recAfterCall -> 'b' -> recStop))
		rec0.addTransition(new EpsilonTransition(recBody));
		recBody.addTransition(new AtomTransition(recAfterA, 'a'));
		recAfterA.addTransition(new EpsilonTransition(recStop));
		recAfterA.addTransition(new EpsilonTransition(recCall));
		recCall.addTransition(new RuleTransition(rec0, 0, 0, recAfterCall));
		recAfterCall.addTransition(new AtomTransition(recStop, 'b'));
		// On "aab": matches rec0('a') -> rec0('a') -> 'b' -> stop (empty ctx = true);
		// On "aa": inner rec0 reaches recStop with non-empty ctx [recAfterCall] -> L227 cfg.ctx.isEmpty() false!
		assertTrue(LexerKeywordRuleSim.matchesRuleExact(recAtn, rec0, "aab", recAtn.states.size()));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(recAtn, rec0, "aa", recAtn.states.size()));

		// 3. LexerMintermEdgeCache L285 & L425 (mintermCount > MAX_DENSE_MINTERMS = 256 -> sparse path!),
		//    L334 (modeToStartState == null), L468 & L670 (optRegistry == null)!
		ATN noModeAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState nmTs = new TokensStartState(); nmTs.atn = noModeAtn; noModeAtn.addState(nmTs);
		ReflectTestSupport.setField(noModeAtn, "modeToStartState", null);
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(new DFA(nmTs, 0)));
		// optRegistry == null -> publishNonAsciiSidecar & publishAotNonAsciiSidecar return false (L468, L670)!
		ATN noRegAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState nrTs = new TokensStartState(); nrTs.atn = noRegAtn; noRegAtn.addState(nrTs);
		noRegAtn.modeToStartState.add(nrTs);
		DFA nrDfa = new DFA(nrTs, 0);
		noRegAtn.modeToDFA = new DFA[] { nrDfa };
		noRegAtn.optRegistry = null;
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(nrDfa, null));
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(nrDfa, 0, null));
		// Dense vs >MAX_DENSE_MINTERMS (520 non-ASCII single-char rules -> 521 > 512 minterms) on scanIntsSelfLoop (L285) & getByMinterm (L425)!
		int nWideRules = 520;
		ATN wideMtAtn = new ATN(ATNType.LEXER, nWideRules);
		TokensStartState wmTs = new TokensStartState(); wmTs.atn = wideMtAtn; wideMtAtn.addState(wmTs);
		wideMtAtn.modeToStartState.add(wmTs);
		wideMtAtn.ruleToStartState = new RuleStartState[nWideRules];
		wideMtAtn.ruleToStopState = new RuleStopState[nWideRules];
		wideMtAtn.ruleToTokenType = new int[nWideRules];
		for (int i = 0; i < nWideRules; i++) {
			RuleStartState wrs = new RuleStartState(); RuleStopState wst = new RuleStopState(); wrs.stopState = wst;
			addState(wideMtAtn, wrs, i); addState(wideMtAtn, wst, i);
			wideMtAtn.ruleToStartState[i] = wrs; wideMtAtn.ruleToStopState[i] = wst; wideMtAtn.ruleToTokenType[i] = i + 1;
			wmTs.addTransition(new EpsilonTransition(wrs));
			wrs.addTransition(new AtomTransition(wst, 0x0100 + i * 2));
		}
		DFA wmDfa = new DFA(wmTs, 0);
		wideMtAtn.modeToDFA = new DFA[] { wmDfa };
		LexerModeMinterms wideMm = LexerModeMintermsBuilder.build(wideMtAtn, 0);
		assertNotNull(wideMm);
		assertTrue(wideMm.mintermCount > LexerMintermEdgeCache.MAX_DENSE_MINTERMS);
		DFAState wideSt = wmDfa.addState(new DFAState(wmDfa, new ATNConfigSet().clone(true)));
		wmDfa.s0.set(wideSt);
		LexerMintermEdgeCache wideCache = new LexerMintermEdgeCache(wideMm, wmDfa, wideSt, wmDfa.getClearEpoch());
		assertEquals(0, wideCache.scanIntsSelfLoop(new int[] { 0x0100, 0x0102 }, 0, 2, wideSt)); // L285 false!
		assertNull(wideCache.getByMinterm(wideSt, 0)); // L425 mintermCount > MAX_DENSE_MINTERMS -> sparse path!
		assertTrue(wideCache.put(wideSt, 0x0100, wideSt));
		org.junit.Assert.assertSame(wideSt, wideCache.getByMinterm(wideSt, wideCache.mintermOfBmp(0x0100)));
		// Dense cache with sn >= MAX_DENSE_STATES (1024) -> L425 second condition false!
		LexerMintermEdgeCache denseCache = LexerMintermEdgeCache.createAotMintermCache(nrDfa, new int[] { 128, 200 });
		DFAState highSnSt = new DFAState(nrDfa, new ATNConfigSet().clone(true));
		highSnSt.stateNumber = 2000;
		assertNull(denseCache.getByMinterm(highSnSt, 0));
	}
}
