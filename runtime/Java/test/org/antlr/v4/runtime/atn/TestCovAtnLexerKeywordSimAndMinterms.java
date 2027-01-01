/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral line and branch coverage tests for {@link LexerKeywordRuleSim},
 * {@link LexerModeMinterms}, and {@link LexerModeMintermsBuilder}.
 */
public class TestCovAtnLexerKeywordSimAndMinterms {

	private static ATN newBaseLexerAtn(int nRules) {
		ATN atn = new ATN(ATNType.LEXER, 10);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
			atn.ruleToTokenType[i] = i + 1;
		}
		TokensStartState m0 = new TokensStartState();
		m0.ruleIndex = -1;
		atn.addState(m0);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);
		return atn;
	}

	private static void wireModeAndDfa(ATN atn) {
		atn.modeToDFA = new DFA[atn.modeToStartState.size()];
		for (int i = 0; i < atn.modeToStartState.size(); i++) {
			TokensStartState ts = atn.modeToStartState.get(i);
			if (ts != null) {
				atn.modeToDFA[i] = new DFA(ts, i);
			}
		}
	}

	private static ATN buildAsciiIdentWithFragment(boolean includeSelfLoop) {
		// Rule 0: IDENT -> FRAG ('a'..'z') ('0'..'9')*
		// Rule 1: FRAG  -> 'a'..'z' | '_'
		ATN atn = newBaseLexerAtn(2);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState s0 = atn.ruleToStopState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStopState s1 = atn.ruleToStopState[1];

		BasicState fragChoice = new BasicState();
		fragChoice.ruleIndex = 1;
		atn.addState(fragChoice);
		BasicState fragLetter = new BasicState();
		fragLetter.ruleIndex = 1;
		atn.addState(fragLetter);
		BasicState fragUnder = new BasicState();
		fragUnder.ruleIndex = 1;
		atn.addState(fragUnder);
		r1.addTransition(new EpsilonTransition(fragChoice));
		fragChoice.addTransition(new EpsilonTransition(fragLetter));
		fragChoice.addTransition(new EpsilonTransition(fragUnder));
		fragLetter.addTransition(new RangeTransition(s1, 'a', 'z'));
		fragUnder.addTransition(new AtomTransition(s1, '_'));

		BasicState afterFrag1 = new BasicState();
		afterFrag1.ruleIndex = 0;
		atn.addState(afterFrag1);
		BasicState afterFrag2 = new BasicState();
		afterFrag2.ruleIndex = 0;
		atn.addState(afterFrag2);

		// Two callers of fragment rule 1: one in phase 0 (at start), one in phase 1 (after consuming char).
		r0.addTransition(new RuleTransition(r1, 1, 0, afterFrag1));
		if (includeSelfLoop) {
			BasicState loopDecision = new BasicState();
			loopDecision.ruleIndex = 0;
			atn.addState(loopDecision);
			BasicState loopBody = new BasicState();
			loopBody.ruleIndex = 0;
			atn.addState(loopBody);
			afterFrag1.addTransition(new EpsilonTransition(loopDecision));
			loopDecision.addTransition(new EpsilonTransition(loopBody));
			loopDecision.addTransition(new EpsilonTransition(s0));
			// Loop body calls FRAG again (phase 1 caller of same fragment) -> exercises enqueueFollows phase 1 + dedup.
			loopBody.addTransition(new RuleTransition(r1, 1, 0, afterFrag2));
			afterFrag2.addTransition(new EpsilonTransition(loopDecision));
		}
		else {
			afterFrag1.addTransition(new EpsilonTransition(s0));
		}

		atn.modeToStartState.get(0).addTransition(new EpsilonTransition(r0));
		wireModeAndDfa(atn);
		return atn;
	}

	@Test
	public void testLexerKeywordRuleSimVerifyAndRejections() {
		// 1. Valid ASCII identifier rule with fragment called in both phase 0 and phase 1.
		ATN valid = buildAsciiIdentWithFragment(true);
		RuleStartState r0 = valid.ruleToStartState[0];
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(valid, r0, valid.states.size()));

		// 2. Invalid startSn (< 0 or >= nStates).
		RuleStartState detached = new RuleStartState();
		detached.stateNumber = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(valid, detached, valid.states.size()));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(valid, r0, 0));

		// 3. Non-greedy decision inside rule -> rejected.
		ATN ngAtn = newBaseLexerAtn(1);
		StarLoopEntryState ngDec = new StarLoopEntryState();
		ngDec.ruleIndex = 0;
		ngDec.nonGreedy = true;
		ngAtn.addState(ngDec);
		BasicState ngBody = new BasicState();
		ngBody.ruleIndex = 0;
		ngAtn.addState(ngBody);
		ngAtn.ruleToStartState[0].addTransition(new EpsilonTransition(ngDec));
		ngDec.addTransition(new EpsilonTransition(ngBody));
		ngDec.addTransition(new EpsilonTransition(ngAtn.ruleToStopState[0]));
		ngBody.addTransition(new AtomTransition(ngDec, 'a'));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(ngAtn, ngAtn.ruleToStartState[0], ngAtn.states.size()));

		// 4. Predicate / Precedence / Action transitions -> each rejected.
		int[] rejectKinds = new int[] { 0, 1, 2 };
		for (int kind : rejectKinds) {
			ATN atn = newBaseLexerAtn(1);
			BasicState mid = new BasicState();
			mid.ruleIndex = 0;
			atn.addState(mid);
			atn.ruleToStartState[0].addTransition(new EpsilonTransition(mid));
			if (kind == 0) {
				mid.addTransition(new PredicateTransition(atn.ruleToStopState[0], 0, 0, false));
			}
			else if (kind == 1) {
				mid.addTransition(new PrecedencePredicateTransition(atn.ruleToStopState[0], 1));
			}
			else {
				mid.addTransition(new ActionTransition(atn.ruleToStopState[0], 0, 0, false));
			}
			assertFalse("kind=" + kind,
				LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, atn.ruleToStartState[0], atn.states.size()));
		}

		// 5. EOF transition -> rejected.
		ATN eofAtn = newBaseLexerAtn(1);
		BasicState eofSt = new BasicState();
		eofSt.ruleIndex = 0;
		eofAtn.addState(eofSt);
		eofAtn.ruleToStartState[0].addTransition(new EpsilonTransition(eofSt));
		eofSt.addTransition(new AtomTransition(eofAtn.ruleToStopState[0], IntStream.EOF));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(eofAtn, eofAtn.ruleToStartState[0], eofAtn.states.size()));

		// 6. Non-ASCII-only transition (ATOM > 127, RANGE > 127, Wildcard) -> rejected.
		ATN nonAsciiAtn = newBaseLexerAtn(1);
		BasicState naSt = new BasicState();
		naSt.ruleIndex = 0;
		nonAsciiAtn.addState(naSt);
		nonAsciiAtn.ruleToStartState[0].addTransition(new EpsilonTransition(naSt));
		naSt.addTransition(new RangeTransition(nonAsciiAtn.ruleToStopState[0], 0x0100, 0x017F));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(nonAsciiAtn, nonAsciiAtn.ruleToStartState[0], nonAsciiAtn.states.size()));

		// 7. Mixed ASCII + non-ASCII transition (e.g. 'a'..'z' | 0x00E9) -> rejected because matchesNonAscii.
		ATN mixedAtn = newBaseLexerAtn(1);
		BasicState mxSt = new BasicState();
		mxSt.ruleIndex = 0;
		mixedAtn.addState(mxSt);
		mixedAtn.ruleToStartState[0].addTransition(new EpsilonTransition(mxSt));
		IntervalSet mixedSet = IntervalSet.of('a', 'z');
		mixedSet.add(0x00E9);
		mxSt.addTransition(new SetTransition(mixedAtn.ruleToStopState[0], mixedSet));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(mixedAtn, mixedAtn.ruleToStartState[0], mixedAtn.states.size()));

		// 8. NOT_SET (matches non-ASCII) and Wildcard (matches non-ASCII) -> rejected.
		ATN notSetAtn = newBaseLexerAtn(1);
		BasicState nsSt = new BasicState();
		nsSt.ruleIndex = 0;
		notSetAtn.addState(nsSt);
		notSetAtn.ruleToStartState[0].addTransition(new EpsilonTransition(nsSt));
		nsSt.addTransition(new NotSetTransition(notSetAtn.ruleToStopState[0], IntervalSet.of('a', 'z')));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(notSetAtn, notSetAtn.ruleToStartState[0], notSetAtn.states.size()));

		ATN wildAtn = newBaseLexerAtn(1);
		BasicState wlSt = new BasicState();
		wlSt.ruleIndex = 0;
		wildAtn.addState(wlSt);
		wildAtn.ruleToStartState[0].addTransition(new EpsilonTransition(wlSt));
		wlSt.addTransition(new WildcardTransition(wildAtn.ruleToStopState[0]));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(wildAtn, wildAtn.ruleToStartState[0], wildAtn.states.size()));

		// 9. Fragment call with invalid followState / out-of-range calleeRuleIndex / null callee start/stop -> rejected.
		ATN badFrag = newBaseLexerAtn(2);
		RuleStartState detachedCallee = new RuleStartState();
		detachedCallee.ruleIndex = 99;
		detachedCallee.stateNumber = 999;
		badFrag.ruleToStartState[0].addTransition(new RuleTransition(detachedCallee, 99, 0, badFrag.ruleToStopState[0]));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(badFrag, badFrag.ruleToStartState[0], badFrag.states.size()));

		// Valid target state in atn.states but invalid rt.ruleIndex=99 -> reaches handleFragmentCall line 125!
		ATN badRtRule = newBaseLexerAtn(2);
		badRtRule.ruleToStartState[0].addTransition(new RuleTransition(badRtRule.ruleToStartState[1], 99, 0, badRtRule.ruleToStopState[0]));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(badRtRule, badRtRule.ruleToStartState[0], badRtRule.states.size()));

		// Empty-accepting fragment called twice -> second call observes q.vis0[fStop] == true (hits line 142!)
		ATN emptyFragTwice = newBaseLexerAtn(2);
		emptyFragTwice.ruleToStartState[1].addTransition(new EpsilonTransition(emptyFragTwice.ruleToStopState[1]));
		BasicState efMid = new BasicState(); efMid.ruleIndex = 0; emptyFragTwice.addState(efMid);
		BasicState efAfter = new BasicState(); efAfter.ruleIndex = 0; emptyFragTwice.addState(efAfter);
		BasicState efChar = new BasicState(); efChar.ruleIndex = 0; emptyFragTwice.addState(efChar);
		emptyFragTwice.ruleToStartState[0].addTransition(new RuleTransition(emptyFragTwice.ruleToStartState[1], 1, 0, efMid));
		efMid.addTransition(new RuleTransition(emptyFragTwice.ruleToStartState[1], 1, 0, efAfter));
		efAfter.addTransition(new AtomTransition(efChar, 'a'));
		efChar.addTransition(new AtomTransition(emptyFragTwice.ruleToStopState[0], 'b'));
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(emptyFragTwice, emptyFragTwice.ruleToStartState[0], emptyFragTwice.states.size()));

		ATN badFollow = newBaseLexerAtn(2);
		BasicState detachedFollow = new BasicState();
		detachedFollow.stateNumber = -1;
		badFollow.ruleToStartState[0].addTransition(new RuleTransition(badFollow.ruleToStartState[1], 1, 0, detachedFollow));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(badFollow, badFollow.ruleToStartState[0], badFollow.states.size()));

		ATN nullStop = newBaseLexerAtn(2);
		nullStop.ruleToStartState[1].stopState = null;
		nullStop.ruleToStartState[0].addTransition(new RuleTransition(nullStop.ruleToStartState[1], 1, 0, nullStop.ruleToStopState[0]));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(nullStop, nullStop.ruleToStartState[0], nullStop.states.size()));

		// 10. Non-identifier ASCII char (e.g. '+' or '-' in phase 0 vs phase 1) -> rejected.
		ATN punctAtn = newBaseLexerAtn(1);
		BasicState pSt = new BasicState();
		pSt.ruleIndex = 0;
		punctAtn.addState(pSt);
		punctAtn.ruleToStartState[0].addTransition(new EpsilonTransition(pSt));
		pSt.addTransition(new AtomTransition(punctAtn.ruleToStopState[0], '+'));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(punctAtn, punctAtn.ruleToStartState[0], punctAtn.states.size()));

		// 11. Digit at phase 0 (identifier start rejects digits) vs valid after letter.
		ATN digitFirst = newBaseLexerAtn(1);
		BasicState dSt = new BasicState();
		dSt.ruleIndex = 0;
		digitFirst.addState(dSt);
		digitFirst.ruleToStartState[0].addTransition(new EpsilonTransition(dSt));
		dSt.addTransition(new RangeTransition(digitFirst.ruleToStopState[0], '0', '9'));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(digitFirst, digitFirst.ruleToStartState[0], digitFirst.states.size()));

		// 12. Rule accepting empty string (start -> stop via epsilon) -> rejected (phase 0 hits stop).
		ATN emptyAtn = newBaseLexerAtn(1);
		emptyAtn.ruleToStartState[0].addTransition(new EpsilonTransition(emptyAtn.ruleToStopState[0]));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(emptyAtn, emptyAtn.ruleToStartState[0], emptyAtn.states.size()));
	}

	@Test
	public void testLexerKeywordRuleSimFirstMaskExactPrefixAndBounds() {
		// 1. Standard fragment-based identifier rule: verify computeFirstMask, matchesRuleExact, isStrictPrefixOfRule.
		ATN atn = buildAsciiIdentWithFragment(true);
		RuleStartState r0 = atn.ruleToStartState[0];
		int nStates = atn.states.size();

		long[] firstLo = new long[1];
		long[] firstHi = new long[1];
		LexerKeywordRuleSim.computeFirstMask(atn, r0, 0, firstLo, firstHi, nStates);
		assertEquals(0L, firstLo[0]);
		assertTrue((firstHi[0] & (1L << ('a' - 64))) != 0L);
		assertTrue((firstHi[0] & (1L << ('_' - 64))) != 0L);
		assertEquals(0L, firstHi[0] & (1L << ('A' - 64)));

		assertTrue(LexerKeywordRuleSim.matchesRuleExact(atn, r0, "a", nStates));
		assertTrue(LexerKeywordRuleSim.matchesRuleExact(atn, r0, "a_b", nStates));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atn, r0, "", nStates));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atn, r0, "1", nStates));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(atn, r0, "a1", nStates));

		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(atn, r0, "a", nStates));
		assertFalse(LexerKeywordRuleSim.isStrictPrefixOfRule(atn, r0, "1", nStates));

		// Single-char non-looping fragment rule: exact match is NOT a strict prefix.
		ATN noLoop = buildAsciiIdentWithFragment(false);
		RuleStartState nr0 = noLoop.ruleToStartState[0];
		assertTrue(LexerKeywordRuleSim.matchesRuleExact(noLoop, nr0, "a", noLoop.states.size()));
		assertFalse(LexerKeywordRuleSim.isStrictPrefixOfRule(noLoop, nr0, "a", noLoop.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(noLoop, nr0, "", noLoop.states.size()));

		// 2. Hit MAX_RULE_CALL_DEPTH (16): chain of 18 nested fragment calls -> startSet == null!
		int depthRules = 20;
		ATN deepAtn = newBaseLexerAtn(depthRules);
		for (int i = 0; i < depthRules - 1; i++) {
			deepAtn.ruleToStartState[i].addTransition(
				new RuleTransition(deepAtn.ruleToStartState[i + 1], i + 1, 0, deepAtn.ruleToStopState[i]));
		}
		BasicState leaf = new BasicState();
		leaf.ruleIndex = depthRules - 1;
		deepAtn.addState(leaf);
		deepAtn.ruleToStartState[depthRules - 1].addTransition(new EpsilonTransition(leaf));
		leaf.addTransition(new AtomTransition(deepAtn.ruleToStopState[depthRules - 1], 'x'));

		long[] deepLo = new long[1];
		long[] deepHi = new long[1];
		LexerKeywordRuleSim.computeFirstMask(deepAtn, deepAtn.ruleToStartState[0], 0, deepLo, deepHi, deepAtn.states.size());
		assertEquals(-1L, deepLo[0]);
		assertEquals(-1L, deepHi[0]);
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(deepAtn, deepAtn.ruleToStartState[0], "x", deepAtn.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(deepAtn, deepAtn.ruleToStartState[0], "x", deepAtn.states.size()));

		// 3. Hit MAX_SIM_CONFIGS (256): fan-out of 270 epsilon targets from start state -> startSet == null!
		ATN wideAtn = newBaseLexerAtn(1);
		RuleStartState wr0 = wideAtn.ruleToStartState[0];
		for (int i = 0; i < 270; i++) {
			BasicState b = new BasicState();
			b.ruleIndex = 0;
			wideAtn.addState(b);
			wr0.addTransition(new EpsilonTransition(b));
			b.addTransition(new AtomTransition(wideAtn.ruleToStopState[0], 'a'));
		}
		long[] wideLo = new long[1];
		long[] wideHi = new long[1];
		LexerKeywordRuleSim.computeFirstMask(wideAtn, wr0, 0, wideLo, wideHi, wideAtn.states.size());
		assertEquals(-1L, wideLo[0]);
		assertEquals(-1L, wideHi[0]);
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(wideAtn, wr0, "a", wideAtn.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(wideAtn, wr0, "a", wideAtn.states.size()));

		// 4. Hit > 256 post-transition configs during step (simulateRulePrefix) -> post == null!
		ATN stepWide = newBaseLexerAtn(1);
		RuleStartState sr0 = stepWide.ruleToStartState[0];
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		stepWide.addState(mid);
		sr0.addTransition(new AtomTransition(mid, 'a'));
		for (int i = 0; i < 270; i++) {
			BasicState b = new BasicState();
			b.ruleIndex = 0;
			stepWide.addState(b);
			mid.addTransition(new EpsilonTransition(b));
			b.addTransition(new AtomTransition(stepWide.ruleToStopState[0], 'b'));
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(stepWide, sr0, "a", stepWide.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(stepWide, sr0, "a", stepWide.states.size()));

		// 5. Hit next.size() > MAX_SIM_CONFIGS (256) directly on character step (line 295!),
		//    duplicate config in addUnique (diamond epsilon -> line 357!), non-epsilon skip in epsilonClose (line 331!),
		//    and invalid returnState in epsilonClose (line 318!).
		ATN stepDirectWide = newBaseLexerAtn(1);
		RuleStartState sdw0 = stepDirectWide.ruleToStartState[0];
		for (int i = 0; i < 270; i++) {
			BasicState b = new BasicState();
			b.ruleIndex = 0;
			stepDirectWide.addState(b);
			sdw0.addTransition(new AtomTransition(b, 'a'));
			b.addTransition(new EpsilonTransition(stepDirectWide.ruleToStopState[0]));
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(stepDirectWide, sdw0, "a", stepDirectWide.states.size()));

		ATN diamondAtn = newBaseLexerAtn(1);
		RuleStartState dm0 = diamondAtn.ruleToStartState[0];
		BasicState dLeft = new BasicState(); dLeft.ruleIndex = 0; diamondAtn.addState(dLeft);
		BasicState dRight = new BasicState(); dRight.ruleIndex = 0; diamondAtn.addState(dRight);
		BasicState dJoin = new BasicState(); dJoin.ruleIndex = 0; diamondAtn.addState(dJoin);
		dm0.addTransition(new EpsilonTransition(dLeft));
		dm0.addTransition(new EpsilonTransition(dRight));
		dLeft.addTransition(new EpsilonTransition(dJoin));
		dRight.addTransition(new EpsilonTransition(dJoin));
		dJoin.addTransition(new AtomTransition(diamondAtn.ruleToStopState[0], 'z'));
		assertTrue(LexerKeywordRuleSim.matchesRuleExact(diamondAtn, dm0, "z", diamondAtn.states.size()));

		ATN badRetAtn = newBaseLexerAtn(2);
		BasicState badFollowSt = new BasicState();
		badFollowSt.stateNumber = 999; // >= nStates -> line 318 returns null!
		badRetAtn.ruleToStartState[0].addTransition(new RuleTransition(badRetAtn.ruleToStartState[1], 1, 0, badFollowSt));
		badRetAtn.ruleToStartState[1].addTransition(new EpsilonTransition(badRetAtn.ruleToStopState[1]));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(badRetAtn, badRetAtn.ruleToStartState[0], "", badRetAtn.states.size()));

		// 6. PhaseQueue resize (> 64 states in a linear chain inside verifyAsciiIdentifierRule).
		ATN longChain = newBaseLexerAtn(1);
		ATNState cur = longChain.ruleToStartState[0];
		for (int i = 0; i < 80; i++) {
			BasicState nxt = new BasicState();
			nxt.ruleIndex = 0;
			longChain.addState(nxt);
			if (i == 0) {
				cur.addTransition(new AtomTransition(nxt, 'a'));
			}
			else if (i == 1) {
				cur.addTransition(new AtomTransition(nxt, 'b'));
			}
			else {
				cur.addTransition(new EpsilonTransition(nxt));
			}
			cur = nxt;
		}
		cur.addTransition(new EpsilonTransition(longChain.ruleToStopState[0]));
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(longChain, longChain.ruleToStartState[0], longChain.states.size()));
	}

	@Test
	public void testLexerModeMintermsAotSmpAndEdgeCachePaths() {
		// 1. Valid AOT boundaries with MULTIPLE SMP boundaries (>= 0x10000) -> exercises lines 139..150!
		int[] smpBounds = new int[] {
			128, 0x0100, 0x0370, 0x10000, 0x10100, 0x1F600, 0x10FFFF
		};
		LexerModeMinterms mm = LexerModeMinterms.fromAotBoundaries(smpBounds);
		assertNotNull(mm);
		assertEquals(smpBounds.length, mm.mintermCount);
		// ASCII (returns minterm 0) & out-of-range (returns -1)
		assertEquals(-1, mm.mintermOf(-1));
		assertEquals(0, mm.mintermOf(65));
		assertEquals(0, mm.mintermOf(127));
		assertEquals(-1, mm.mintermOf(Character.MAX_CODE_POINT + 1));
		// BMP boundaries & interior
		assertEquals(0, mm.mintermOf(128));
		assertEquals(0, mm.mintermOf(0x00FF));
		assertEquals(1, mm.mintermOf(0x0100));
		assertEquals(2, mm.mintermOf(0x0370));
		assertEquals(2, mm.mintermOf(0xFFFF));
		// SMP boundaries & interior & exact match & top code point
		assertEquals(3, mm.mintermOf(0x10000));
		assertEquals(3, mm.mintermOf(0x10050));
		assertEquals(4, mm.mintermOf(0x10100));
		assertEquals(4, mm.mintermOf(0x1F5FF));
		assertEquals(5, mm.mintermOf(0x1F600));
		assertEquals(5, mm.mintermOf(0x10FFFE));
		assertEquals(6, mm.mintermOf(0x10FFFF));

		// 3. AOT boundaries starting directly with SMP boundary after 128 (single SMP boundary).
		LexerModeMinterms singleSmp = LexerModeMinterms.fromAotBoundaries(new int[] { 128, 0x10000 });
		assertNotNull(singleSmp);
		assertEquals(0, singleSmp.mintermOf(0xFFFF));
		assertEquals(1, singleSmp.mintermOf(0x10000));
		assertEquals(1, singleSmp.mintermOf(0x10FFFF));

		// 4. get(atn, mode) invalid & NO_MINTERMS caching.
		ATN parserAtn = new ATN(ATNType.PARSER, 5);
		assertNull(LexerModeMinterms.get(parserAtn, 0));

		ATN asciiOnly = buildAsciiIdentWithFragment(false);
		assertNull(LexerModeMinterms.get(asciiOnly, -1));
		assertNull(LexerModeMinterms.get(asciiOnly, 5));
		// ASCII-only lexer has single trivial non-ASCII interval -> check if built or NO_MINTERMS.
		// Build an ATN with empty mode (no transitions at all) to guarantee NO_MINTERMS or single minterm.
		ATN emptyMode = newBaseLexerAtn(1);
		wireModeAndDfa(emptyMode);
		LexerModeMinterms emptyMm = LexerModeMinterms.get(emptyMode, 0);
		// Second call hits cached slot (whether NO_MINTERMS or table).
		assertSame(emptyMm, LexerModeMinterms.get(emptyMode, 0));

		// Force NO_MINTERMS via > MAX_MINTERMS distinct single-char transitions (each transition creates its own equivalence class!)
		ATN overCap = newBaseLexerAtn(1);
		RuleStartState ocStart = overCap.ruleToStartState[0];
		BasicState ocHub = new BasicState();
		ocHub.ruleIndex = 0;
		overCap.addState(ocHub);
		ocStart.addTransition(new EpsilonTransition(ocHub));
		int needed = LexerModeMinterms.MAX_MINTERMS + 10;
		for (int i = 0; i < needed; i++) {
			BasicState b = new BasicState();
			b.ruleIndex = 0;
			overCap.addState(b);
			ocHub.addTransition(new EpsilonTransition(b));
			b.addTransition(new AtomTransition(overCap.ruleToStopState[0], 0x0100 + i));
		}
		overCap.modeToStartState.get(0).addTransition(new EpsilonTransition(ocStart));
		wireModeAndDfa(overCap);
		assertNull(LexerModeMinterms.get(overCap, 0));
		// Second call hits cached slot == NO_MINTERMS branch!
		assertNull(LexerModeMinterms.get(overCap, 0));
	}

	@Test
	public void testLexerModeMintermsLookupRecordAndSparseEdgePaths() {
		// Build a lexer ATN with a non-ASCII transition (0x00E9, 0x03B1..0x03C9, 0x1F600) so minterms are built.
		ATN atn = newBaseLexerAtn(1);
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(mid);
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(mid));
		IntervalSet nonAscii = new IntervalSet();
		nonAscii.add(0x00E9);
		nonAscii.add(0x03B1, 0x03C9);
		nonAscii.add(0x1F600);
		mid.addTransition(new SetTransition(atn.ruleToStopState[0], nonAscii));
		atn.modeToStartState.get(0).addTransition(new EpsilonTransition(atn.ruleToStartState[0]));
		wireModeAndDfa(atn);

		LexerModeMinterms mm = LexerModeMinterms.get(atn, 0);
		assertNotNull(mm);
		assertTrue(mm.mintermCount >= 4);

		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// Before s0 is published: lookupEdge misses, recordEdge works against null anchor, then publishing s0 invalidates old anchor.
		DFAState s0 = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		ATNConfigSet s1Cfg = new ATNConfigSet();
		s1Cfg.add(ATNConfig.create(mid, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s1 = dfa.addState(new DFAState(dfa, s1Cfg));
		assertNull(LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));
		assertTrue(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));
		assertSame(s1, LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));

		// Publish s0 -> invalidates null-anchor cache, so lookupEdge returns null until re-recorded.
		dfa.s0.set(s0);
		assertNull(LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));

		// Invalid mode, t < 128, t > MAX_CODE_POINT, unregistered stateNumber.
		sim.mode = -1;
		assertNull(LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));
		assertFalse(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));
		sim.mode = 99;
		assertNull(LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));
		assertFalse(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));
		sim.mode = 0;

		assertFalse(LexerModeMinterms.recordEdge(sim, s0, 'a', s1));
		assertFalse(LexerModeMinterms.recordEdge(sim, s0, Character.MAX_CODE_POINT + 1, s1));

		DFAState badState = new DFAState(dfa, new ATNConfigSet());
		badState.stateNumber = -1;
		assertFalse(LexerModeMinterms.recordEdge(sim, badState, 0x00E9, s1));
		badState.stateNumber = Integer.MAX_VALUE;
		assertFalse(LexerModeMinterms.recordEdge(sim, badState, 0x00E9, s1));

		// Valid recordEdge (PUT_INSERTED) -> lookupEdge hit -> duplicate recordEdge (PUT_EXISTING).
		assertTrue(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));
		assertSame(s1, LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));
		assertTrue(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));

		// SMP code point record + lookup.
		assertTrue(LexerModeMinterms.recordEdge(sim, s0, 0x1F600, s1));
		assertSame(s1, LexerModeMinterms.lookupEdge(sim, s0, 0x1F600));

		// SparseKey equals / hashCode branches.
		LexerModeMinterms.SparseKey k1 = new LexerModeMinterms.SparseKey(s0, 1);
		LexerModeMinterms.SparseKey k1Eq = new LexerModeMinterms.SparseKey(s0, 1);
		LexerModeMinterms.SparseKey kDiffM = new LexerModeMinterms.SparseKey(s0, 2);
		LexerModeMinterms.SparseKey kDiffS = new LexerModeMinterms.SparseKey(s1, 1);
		assertTrue(k1.equals(k1));
		assertTrue(k1.equals(k1Eq));
		assertEquals(k1.hashCode(), k1Eq.hashCode());
		assertFalse(k1.equals(null));
		assertFalse(k1.equals("not-a-key"));
		assertFalse(k1.equals(kDiffM));
		assertFalse(k1.equals(kDiffS));

		// Direct putSparseEdge / putSparseEdgeStatus: unregistered state, existing key, stale epoch, full cap.
		LexerMintermEdgeCache cache = LexerModeMinterms.getOrCreateEdgeCache(atn, 0, dfa, s0, dfa.getClearEpoch());
		assertNotNull(cache);
		assertTrue(LexerModeMinterms.putSparseEdge(cache, s0, 0, s1));
		assertEquals(LexerMintermEdgeCache.PUT_EXISTING,
			LexerModeMinterms.putSparseEdgeStatus(cache, s0, 0, s1));

		// Unregistered state with valid non-negative stateNumber rejected by dfa.states.get(s) != s.
		DFAState unreg = new DFAState(dfa, new ATNConfigSet());
		unreg.stateNumber = 77;
		assertEquals(LexerMintermEdgeCache.PUT_FAILED,
			LexerModeMinterms.putSparseEdgeStatus(cache, unreg, 0, s1));

		// Stale epoch after dfa.clear() rejects sparse put.
		dfa.clear();
		assertFalse(LexerModeMinterms.putSparseEdge(cache, s0, 1, s1));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED,
			LexerModeMinterms.putSparseEdgeStatus(cache, s0, 1, s1));

		// Null modeToDFA[0] guard.
		atn.modeToDFA[0] = null;
		assertNull(LexerModeMinterms.lookupEdge(sim, s0, 0x00E9));
		assertFalse(LexerModeMinterms.recordEdge(sim, s0, 0x00E9, s1));
	}

	@Test
	public void testLexerModeMintermsBuilderDeepBranches() {
		// 1. Invalid inputs: parser ATN, negative/OOB mode, empty states, null modeStart.
		ATN parserAtn = new ATN(ATNType.PARSER, 2);
		assertNull(LexerModeMintermsBuilder.build(parserAtn, 0));

		ATN emptyAtn = new ATN(ATNType.LEXER, 2);
		assertNull(LexerModeMintermsBuilder.build(emptyAtn, -1));
		assertNull(LexerModeMintermsBuilder.build(emptyAtn, 0));
		emptyAtn.modeToStartState.add(null);
		assertNull(LexerModeMintermsBuilder.build(emptyAtn, 0));
		TokensStartState dummyStart = new TokensStartState();
		emptyAtn.modeToStartState.set(0, dummyStart);
		assertNull(LexerModeMintermsBuilder.build(emptyAtn, 0)); // nStates == 0

		// 2. Build lexer ATN covering:
		//    - > 256 states chain (forces collectModeTransitionEvents stack growth)
		//    - modeStart.isOptimized() == true (exercises BOTH raw & optimized transition scans)
		//    - RuleTransition with followState
		//    - > 16 unique BMP pages (forces uniquePages array growth)
		//    - SegmentBuffer growth (> initial cap)
		//    - EventCollector: ATOM (< 0, ASCII, non-ASCII, > MAX_CODE_POINT),
		//      RANGE (full [0..MAX_CODE_POINT], ASCII-only, straddling 128, non-ASCII, inverted),
		//      SET (null set, full [0..MAX_CODE_POINT] single interval, multi-interval),
		//      NOT_SET (null set, empty set, non-ASCII leaving trailing gap to MAX_CODE_POINT, covering MAX_CODE_POINT),
		//      WildcardTransition (default case).
		ATN atn = newBaseLexerAtn(3);
		TokensStartState m0 = atn.modeToStartState.get(0);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStartState r2 = atn.ruleToStartState[2];

		// Make m0 optimized with a different optimized transition so both raw & optimized scans run.
		m0.addTransition(new EpsilonTransition(r0));
		m0.addOptimizedTransition(new EpsilonTransition(r1));
		assertTrue(m0.isOptimized());

		// Rule 0: chain of 270 BasicStates + fan-out of 270 transitions from a single hub to grow DFS stack (> 256).
		BasicState hub = new BasicState();
		hub.ruleIndex = 0;
		atn.addState(hub);
		r0.addTransition(new EpsilonTransition(hub));
		for (int i = 0; i < 270; i++) {
			BasicState branch = new BasicState();
			branch.ruleIndex = 0;
			atn.addState(branch);
			hub.addTransition(new EpsilonTransition(branch));
			if (i == 0) {
				branch.addTransition(new AtomTransition(atn.ruleToStopState[0], IntStream.EOF));
			}
			else if (i == 1) {
				branch.addTransition(new AtomTransition(atn.ruleToStopState[0], Character.MAX_CODE_POINT + 5));
			}
			else if (i == 2) {
				branch.addTransition(new AtomTransition(atn.ruleToStopState[0], 'z'));
			}
			else if (i == 3) {
				branch.addTransition(new RangeTransition(atn.ruleToStopState[0], 0, Character.MAX_CODE_POINT));
			}
			else if (i == 4) {
				branch.addTransition(new RangeTransition(atn.ruleToStopState[0], 300, 200)); // inverted
			}
			else if (i == 5) {
				branch.addTransition(new RangeTransition(atn.ruleToStopState[0], 100, 160)); // straddles 128
			}
			else if (i == 6) {
				branch.addTransition(new SetTransition(atn.ruleToStopState[0], null));
			}
			else if (i == 7) {
				branch.addTransition(new SetTransition(atn.ruleToStopState[0], IntervalSet.of(0, Character.MAX_CODE_POINT)));
			}
			else if (i == 8) {
				branch.addTransition(new NotSetTransition(atn.ruleToStopState[0], null));
			}
			else if (i == 9) {
				branch.addTransition(new NotSetTransition(atn.ruleToStopState[0], new IntervalSet()));
			}
			else if (i == 10) {
				// NOT_SET excluding [0x0100..0x0105] and [0x10FFF0..MAX_CODE_POINT]
				IntervalSet excl = new IntervalSet();
				excl.add(0x0100, 0x0105);
				excl.add(0x10FFF0, Character.MAX_CODE_POINT);
				branch.addTransition(new NotSetTransition(atn.ruleToStopState[0], excl));
			}
			else if (i == 11) {
				// NOT_SET excluding [0x0200..0x0205] -> leaves trailing gap up to MAX_CODE_POINT
				branch.addTransition(new NotSetTransition(atn.ruleToStopState[0], IntervalSet.of(0x0200, 0x0205)));
			}
			else if (i == 12) {
				branch.addTransition(new WildcardTransition(atn.ruleToStopState[0]));
			}
			else if (i == 13) {
				// RuleTransition with followState pointing to a state that emits an extra range
				BasicState afterCall = new BasicState();
				afterCall.ruleIndex = 0;
				atn.addState(afterCall);
				afterCall.addTransition(new AtomTransition(atn.ruleToStopState[0], 0x2500));
				branch.addTransition(new RuleTransition(r2, 2, 0, afterCall));
			}
			else {
				branch.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));
			}
		}

		// Rule 1 (reached via m0.optimizedTransitions): 24 distinct BMP pages with UNIQUE per-page bit patterns
		// (offset p on page p -> 24 > 16 unique pages -> grows uniquePages array lines 224..225!)
		// plus a range straddling the BMP/SMP boundary 0xFF80..0x10080 (hits firstSmp-- line 258!).
		IntervalSet multiPageSet = new IntervalSet();
		for (int p = 1; p <= 24; p++) {
			int base = (p << 8) + p;
			multiPageSet.add(base, base + 2);
		}
		multiPageSet.add(0xFF80, 0x10080);
		BasicState r1Mid = new BasicState();
		r1Mid.ruleIndex = 1;
		atn.addState(r1Mid);
		r1.addTransition(new EpsilonTransition(r1Mid));
		r1Mid.addTransition(new SetTransition(atn.ruleToStopState[1], multiPageSet));

		// Rule 2: single SMP atom so SMP table is populated too.
		BasicState r2Mid = new BasicState();
		r2Mid.ruleIndex = 2;
		atn.addState(r2Mid);
		r2.addTransition(new EpsilonTransition(r2Mid));
		r2Mid.addTransition(new AtomTransition(atn.ruleToStopState[2], 0x1F600));

		wireModeAndDfa(atn);
		LexerModeMinterms built = LexerModeMintermsBuilder.build(atn, 0);
		assertNotNull(built);
		assertTrue(built.mintermCount >= 4 && built.mintermCount <= LexerModeMinterms.MAX_MINTERMS);
		// Verify multi-page BMP lookups match exact intervals across pages (use page 3 & 24, outside NOT_SET 0x0100..0x0205).
		int inPage3 = built.mintermOf(0x0304);
		int inPage24 = built.mintermOf(0x1819);
		int outPage24 = built.mintermOf(0x1850);
		assertTrue(inPage3 >= 0);
		assertEquals(inPage3, inPage24);
		assertTrue(outPage24 >= 0 && outPage24 != inPage24);
		// Verify SMP lookup and RuleTransition followState atom (0x2500).
		int smpClass = built.mintermOf(0x1F600);
		assertTrue(smpClass >= 0 && smpClass != built.mintermOf(0x1F601));
		int followAtomClass = built.mintermOf(0x2500);
		assertTrue(followAtomClass >= 0 && followAtomClass != built.mintermOf(0x2501));

		// Also build a pure-BMP lexer ATN (no SMP transitions; single atom at 0x0100) to hit firstSmp++ / segHi < BMP_LIMIT!
		ATN pureBmp = newBaseLexerAtn(1);
		BasicState pbMid = new BasicState(); pbMid.ruleIndex = 0; pureBmp.addState(pbMid);
		pureBmp.ruleToStartState[0].addTransition(new EpsilonTransition(pbMid));
		pbMid.addTransition(new AtomTransition(pureBmp.ruleToStopState[0], 0x0100));
		pureBmp.modeToStartState.get(0).addTransition(new EpsilonTransition(pureBmp.ruleToStartState[0]));
		wireModeAndDfa(pureBmp);
		LexerModeMinterms pbMm = LexerModeMintermsBuilder.build(pureBmp, 0);
		assertNotNull(pbMm);
		assertTrue(pbMm.mintermCount >= 2);
		assertTrue(pbMm.mintermOf(0x0100) != pbMm.mintermOf(0x0101));
		assertEquals(pbMm.mintermOf(0x0200), pbMm.mintermOf(0x1F600));
	}

	@Test
	public void testSparseCacheCapBoundary() {
		// Fill LexerMintermEdgeCache sparse table past MAX_SPARSE_ENTRIES (16384) -> PUT_FAILED.
		ATN atn = newBaseLexerAtn(1);
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(mid);
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(mid));
		IntervalSet set = new IntervalSet();
		for (int i = 0; i < 32; i++) {
			set.add(0x0100 + i * 4, 0x0100 + i * 4 + 1);
		}
		mid.addTransition(new SetTransition(atn.ruleToStopState[0], set));
		atn.modeToStartState.get(0).addTransition(new EpsilonTransition(atn.ruleToStartState[0]));
		wireModeAndDfa(atn);

		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		dfa.s0.set(s0);
		LexerMintermEdgeCache cache = LexerModeMinterms.getOrCreateEdgeCache(atn, 0, dfa, s0, dfa.getClearEpoch());
		assertNotNull(cache);

		// Create 520 distinct DFAStates (each with distinct config so dfa.addState registers them)
		// and insert 32 minterms each = 16640 > MAX_SPARSE_ENTRIES (16384).
		int inserted = 0;
		int rejectedFull = 0;
		for (int i = 0; i < 520; i++) {
			BasicState bs = new BasicState();
			bs.ruleIndex = 0;
			atn.addState(bs);
			ATNConfigSet cfg = new ATNConfigSet();
			cfg.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			DFAState st = dfa.addState(new DFAState(dfa, cfg));
			for (int m = 0; m < 32; m++) {
				int status = LexerModeMinterms.putSparseEdgeStatus(cache, st, m, s0);
				if (status == LexerMintermEdgeCache.PUT_INSERTED) {
					inserted++;
				}
				else if (status == LexerMintermEdgeCache.PUT_FAILED) {
					rejectedFull++;
				}
			}
		}
		assertEquals(LexerMintermEdgeCache.MAX_SPARSE_ENTRIES, inserted);
		assertTrue("Expected PUT_FAILED after cap", rejectedFull > 0);
	}
}
