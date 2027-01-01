/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link AtnOptRegistry}, {@link LexerKeywordRuleSim},
 * {@link LexerKeywordAnalyzer}, {@link ColdDfaSupport}, and
 * {@link LexerModeMintermsBuilder}.
 */
public class TestCovAtnRegistryKeywordColdMintermsIter4 {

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

	/** Helper wiring a pure ASCII literal chain into {@code rs -> ... -> stop}. */
	private static void wireLiteral(ATN atn, ATNState from, ATNState to, int ruleIdx, String lit) {
		ATNState cur = from;
		for (int i = 0; i < lit.length(); i++) {
			ATNState next = (i + 1 == lit.length()) ? to : new BasicState();
			if (next != to) {
				next.ruleIndex = ruleIdx;
				atn.addState(next);
			}
			atom(cur, next, lit.charAt(i));
			cur = next;
		}
	}

		/** Helper wiring a standard greedy ASCII identifier rule {@code [a-z]+}. */
	private static void wireAsciiIdRule(ATN atn, int ruleIdx) {
		RuleStartState rs = atn.ruleToStartState[ruleIdx];
		RuleStopState stop = atn.ruleToStopState[ruleIdx];
		BasicState mid = new BasicState(); mid.ruleIndex = ruleIdx; atn.addState(mid);
		BasicState loop = new BasicState(); loop.ruleIndex = ruleIdx; atn.addState(loop);
		rs.addTransition(new RangeTransition(mid, 'a', 'z'));
		eps(mid, loop);
		eps(mid, stop);
		loop.addTransition(new RangeTransition(mid, 'a', 'z'));
	}

	// =========================================================================
	// 1. AtnOptRegistry: sidecar/flat/evictor/predFree/lineFree/clear branches
	// =========================================================================

	@Test
	public void testAtnOptRegistrySidecarsFlatEvictorAndClearBranches() {
		ATN lexAtn = newLexerAtn(2, 2, 16);
		eps(lexAtn.modeToStartState.get(0), lexAtn.ruleToStartState[0]);
		atom(lexAtn.ruleToStartState[0], lexAtn.ruleToStopState[0], 'a');
		eps(lexAtn.modeToStartState.get(1), lexAtn.ruleToStartState[1]);
		atom(lexAtn.ruleToStartState[1], lexAtn.ruleToStopState[1], 'b');
		AtnOptRegistry reg = lexAtn.getOptRegistry();

		// publishNonAsciiSidecar: mode < 0 -> false; sidecar == null when empty -> true; publish non-null -> clear with null!
		assertFalse(reg.publishNonAsciiSidecar(-1, "sc"));
		assertTrue(reg.publishNonAsciiSidecar(0, null));
		Object sc0 = new Object();
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		assertSame(sc0, reg.getNonAsciiSidecar(0));
		assertNull(reg.getNonAsciiSidecar(-1));
		assertNull(reg.getNonAsciiSidecar(99));
		// compareAndClearNonAsciiSidecar: mismatched expected (no-op) vs matched expected (clears!)
		reg.compareAndClearNonAsciiSidecar(0, new Object());
		assertSame(sc0, reg.getNonAsciiSidecar(0));
		reg.compareAndClearNonAsciiSidecar(0, sc0);
		assertNull(reg.getNonAsciiSidecar(0));
		// clearNonAsciiSidecar: mode < 0, already null, non-null cleared!
		reg.clearNonAsciiSidecar(-1);
		reg.clearNonAsciiSidecar(0);
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		reg.clearNonAsciiSidecar(0);
		assertNull(reg.getNonAsciiSidecar(0));
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		assertTrue(reg.publishNonAsciiSidecar(0, null)); // clears via null sidecar!
		assertNull(reg.getNonAsciiSidecar(0));

		// isLexerModePredFree & isLexerAllModesLineFree: negative mode, positive cache miss & hit
		assertFalse(reg.isLexerModePredFree(-1));
		assertTrue(reg.isLexerModePredFree(0));
		assertTrue(reg.isLexerModePredFree(0)); // cached hit
		assertTrue(reg.isLexerAllModesLineFree());
		assertTrue(reg.isLexerAllModesLineFree()); // cached hit

		// DfaEvictor wiring: onDfaStateAdded(DFA) with lexer mode in modeToDFA, detached lexer DFA (mode == -1),
		// null modeToDFA, touchLexerMode with null & active evictor, onClearDFA & onPostClearDFA!
		reg.touchLexerMode(0); // ev == null
		reg.onDfaStateAdded(lexAtn.modeToDFA[0]); // ev == null
		DfaEvictor.configureMaxDfaStates(lexAtn, 64, DfaEvictionPolicy.DEFAULT);
		assertTrue(lexAtn.evictorActive);
		reg.touchLexerMode(0);
		reg.onDfaStateAdded(lexAtn.modeToDFA[0]);
		TokensStartState detachedTs = new TokensStartState();
		detachedTs.atn = lexAtn;
		DFA detachedLexDfa = new DFA(detachedTs, 0);
		reg.onDfaStateAdded(detachedLexDfa); // resolveModeFallback returns -1
		DFA[] savedModes = lexAtn.modeToDFA;
		lexAtn.modeToDFA = null;
		reg.onDfaStateAdded(detachedLexDfa); // modes == null branch!
		lexAtn.modeToDFA = savedModes;

		// Populate sidecar & minterm edges & flatGlobalWarmHits, then exercise onClearDFA & onPostClearDFA!
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		LexerModeMinterms mm = LexerModeMintermsBuilder.build(lexAtn, 0);
		assertNotNull(mm);
		DFA d0 = lexAtn.modeToDFA[0];
		DFAState s0 = d0.addState(new DFAState(d0, new ATNConfigSet().clone(true)));
		d0.s0.set(s0);
		assertNotNull(reg.publishMintermEdgeCache(0, d0, s0, d0.getClearEpoch(), mm));
		reg.flatGlobalWarmHits = 17;
		reg.onClearDFA();
		assertNull(reg.getNonAsciiSidecar(0));
		reg.flatGlobalWarmHits = 5;
		reg.onPostClearDFA();
		assertEquals(0, reg.flatGlobalWarmHits);

		// Parser ATN: initFlatParserState when decisionToDFA == null, clearFlatParserDfa with & without flatParserState,
		// clearAndReseedFlatTable (<0, matching, mismatching with guard), onDfaStateAdded(parserDfa), setDfaEvictor(null),
		// and dropped registry rejection paths!
		ATN pAtn = newParserAtn(1, 8);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; pAtn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; pAtn.addState(be);
		dec.endState = be; be.startState = dec; pAtn.defineDecisionState(dec);
		atom(dec, be, 1); atom(dec, be, 2);
		AtnOptRegistry pReg = pAtn.getOptRegistry();
		// clearFlatParserDfa when everything null -> no-op
		pReg.clearFlatParserDfa(0);
		FlatParserDfaTable dummyFlat = new FlatParserDfaTable(new byte[10], new short[10], new short[4], 1, 1, 1, false);
		pReg.publishFlatTable(0, dummyFlat);
		assertSame(dummyFlat, pReg.getFlatParserDfa(0));
		// clearFlatParserDfa when flatParserState == null && flatTables != null -> calls clearAndReseedFlatTable!
		pReg.clearFlatParserDfa(0);
		assertNull(pReg.getFlatParserDfa(0));
		pReg.clearAndReseedFlatTable(-1);
		pReg.clearAndReseedFlatTable(0); // curVal == seed && curGuard == null early return
		// Publish with guard, then compareAndClearFlatTable (mismatched vs matched)
		MultiHopContextGuard.FlatGuardSet fgs = new MultiHopContextGuard.FlatGuardSet(
			dummyFlat, new MultiHopContextGuard[0], new int[1]);
		pReg.publishFlatTableWithGuards(0, dummyFlat, fgs);
		assertSame(fgs, pReg.getFlatParserGuardSet(0));
		pReg.compareAndClearFlatTable(0, new FlatParserDfaTable(new byte[10], new short[10], new short[4], 1, 1, 1, false));
		assertSame(dummyFlat, pReg.getFlatParserDfa(0));
		pReg.compareAndClearFlatTable(0, dummyFlat);
		assertNull(pReg.getFlatParserDfa(0));
		assertNull(pReg.getFlatParserGuardSet(0));
		// initFlatParserState with decisionToDFA == null
		assertNotNull(pReg.getOrCreateFlatParserState());
		pReg.clearFlatParserDfa(0);
		pAtn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		DfaEvictor.configureMaxDfaStates(pAtn, 32, DfaEvictionPolicy.DEFAULT);
		pReg.onDfaStateAdded(pAtn.decisionToDFA[0]);
		pReg.onDfaStateAdded(0);
		assertTrue(pReg.setDfaEvictor(null));
		assertFalse(pAtn.evictorActive);

		// Drop registry & verify dropped-registry branches (setDfaEvictor, publishNonAsciiSidecar, publishFlatTable, isLexer*!)
		pReg.resetKeywordModeDfas();
		assertFalse(pReg.setDfaEvictor(null)); // hits line 678 (dropped == true -> return false)!
		assertFalse(pReg.publishNonAsciiSidecar(0, sc0));
		pReg.publishFlatTable(0, dummyFlat);
		assertFalse(pReg.isLexerModePredFree(0));
		assertFalse(pReg.isLexerAllModesLineFree());
	}

	// =========================================================================
	// 2. LexerKeywordRuleSim & LexerKeywordAnalyzer deep edge branches
	// =========================================================================

	@Test
	public void testLexerKeywordRuleSimAndAnalyzerBranches() {
		// 2a. LexerKeywordRuleSim.verifyAsciiIdentifierRule rejection & fragment-call branches:
		//     - out-of-range startSn, nonGreedy decision, fragment rule (called in phase 0 & phase 1, duplicate call,
		//       bad ruleIndex on fragment stop), predicate/action/EOF/non-ASCII transitions, nullable id rule!
		ATN simAtn = newLexerAtn(1, 10, 20);
		// Rule 0: valid fragment [a-z]
		simAtn.ruleToStartState[0].addTransition(new RangeTransition(simAtn.ruleToStopState[0], 'a', 'z'));
		// Rule 1: valid ASCII identifier using fragment rule 0 in BOTH phase 0 and phase 1 (plus duplicate followState!)
		RuleStartState rs1 = simAtn.ruleToStartState[1];
		RuleStopState st1 = simAtn.ruleToStopState[1];
		BasicState after0 = new BasicState(); after0.ruleIndex = 1; simAtn.addState(after0);
		BasicState after1 = new BasicState(); after1.ruleIndex = 1; simAtn.addState(after1);
		BasicState naBranch = new BasicState(); naBranch.ruleIndex = 1; simAtn.addState(naBranch);
		rs1.addTransition(new RuleTransition(simAtn.ruleToStartState[0], 0, 0, after0));
		after0.addTransition(new RuleTransition(simAtn.ruleToStartState[0], 0, 0, after1));
		after1.addTransition(new RuleTransition(simAtn.ruleToStartState[0], 0, 0, after1)); // duplicate followState!
		// Also non-ASCII branch in rule 1 (separate state so epsilon & non-epsilon never mix!) -> matchesAnyAscii == false (line 161!)
		eps(after1, naBranch);
		naBranch.addTransition(new AtomTransition(st1, 0x03B1));
		eps(after1, st1);
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, rs1, simAtn.states.size()));

		// Bad startSn (>= nStates)
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, rs1, 1));
		// Rule 2: nonGreedy decision -> false
		BasicBlockStartState ng = new BasicBlockStartState(); ng.ruleIndex = 2; ng.nonGreedy = true; simAtn.addState(ng);
		eps(simAtn.ruleToStartState[2], ng);
		ng.addTransition(new RangeTransition(simAtn.ruleToStopState[2], 'a', 'z'));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[2], simAtn.states.size()));
		// Rule 3: nullable (phase 0 reaches rs.stopState -> false)
		eps(simAtn.ruleToStartState[3], simAtn.ruleToStopState[3]);
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[3], simAtn.states.size()));
		// Rule 4: predicate transition -> false
		simAtn.ruleToStartState[4].addTransition(new PredicateTransition(simAtn.ruleToStopState[4], 4, 0, false));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[4], simAtn.states.size()));
		// Rule 5: action transition -> false
		simAtn.ruleToStartState[5].addTransition(new ActionTransition(simAtn.ruleToStopState[5], 5, 0, false));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[5], simAtn.states.size()));
		// Rule 6: EOF-matching transition -> false
		simAtn.ruleToStartState[6].addTransition(new AtomTransition(simAtn.ruleToStopState[6], IntStream.EOF));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[6], simAtn.states.size()));
		// Rule 7: fragment call with invalid ruleIndex (99 >= nRules -> handleFragmentCall returns false!)
		BasicState f7 = new BasicState(); f7.ruleIndex = 7; simAtn.addState(f7);
		simAtn.ruleToStartState[7].addTransition(new RuleTransition(simAtn.ruleToStartState[0], 99, 0, f7));
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[7], simAtn.states.size()));
		// Rule 8: fragment stop with invalid ruleIndex (-1) reached via epsilon -> line 75 returns false!
		RuleStopState badStop = new RuleStopState(); badStop.ruleIndex = -1; simAtn.addState(badStop);
		eps(simAtn.ruleToStartState[8], badStop);
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(simAtn, simAtn.ruleToStartState[8], simAtn.states.size()));
		// Rule 9: recursive fragment exceeding MAX_RULE_CALL_DEPTH (16) -> epsilonClose returns null!
		// Exercises computeFirstMask (lines 180-182), matchesRuleExact (line 227), isStrictPrefixOfRule (line 251), epsilonClose (line 331)!
		BasicState recFol = new BasicState(); recFol.ruleIndex = 9; simAtn.addState(recFol);
		simAtn.ruleToStartState[9].addTransition(new RuleTransition(simAtn.ruleToStartState[9], 9, 0, recFol));
		eps(recFol, simAtn.ruleToStopState[9]);
		long[] fLo = new long[1], fHi = new long[1];
		LexerKeywordRuleSim.computeFirstMask(simAtn, simAtn.ruleToStartState[9], 0, fLo, fHi, simAtn.states.size());
		assertEquals(-1L, fLo[0]);
		assertEquals(-1L, fHi[0]);
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(simAtn, simAtn.ruleToStartState[9], "a", simAtn.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(simAtn, simAtn.ruleToStartState[9], "a", simAtn.states.size()));

		// Also exercise > MAX_SIM_CONFIGS (256) in epsilonClose (line 335) & stepAndClose (line 291) & bad retSn (line 315)!
		ATN wideSim = newLexerAtn(1, 2, 5);
		for (int i = 0; i < 270; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; wideSim.addState(bs);
			eps(wideSim.ruleToStartState[0], bs);
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(wideSim, wideSim.ruleToStartState[0], "a", wideSim.states.size()));
		// stepAndClose > 256 configs on char 'a'
		for (int i = 0; i < 270; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 1; wideSim.addState(bs);
			atom(wideSim.ruleToStartState[1], bs, 'a');
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(wideSim, wideSim.ruleToStartState[1], "a", wideSim.states.size()));

		// 2b. LexerKeywordAnalyzer validation, extractDfs rejection, dedup, and refineDisjointFixedPoint branches!
		ATN parserAtn = newParserAtn(1, 4);
		assertNull(LexerKeywordAnalyzer.analyze(parserAtn, 0, 1)); // non-lexer (line 65)

		ATN kwAtn = newLexerAtn(2, 12, 20);
		assertNull(LexerKeywordAnalyzer.analyze(kwAtn, -1, 1)); // mode < 0
		assertNull(LexerKeywordAnalyzer.analyze(kwAtn, 5, 1)); // mode >= size
		assertNull(LexerKeywordAnalyzer.analyze(kwAtn, 0, 1)); // < 2 transitions

		// Mode 0: mix of:
		//  - rule 0: valid keyword "if" (plus duplicate epsilon path yielding "if" again -> dedup.contains!)
		//  - rule 1: valid keyword "else"
		//  - rule 2: nullable rule (depth == 0 -> rejected by extractDfs)
		//  - rule 3: cyclic rule (inPath[sn] == true -> rejected by extractDfs)
		//  - rule 4: > MAX_KEYWORD_LEN (35-char literal -> rejected)
		//  - rule 5: non-ASCII atom literal (label >= 128 -> rejected)
		//  - rule 6: dead state (n == 0 -> rejected)
		//  - rule 7: > MAX_LITERALS_PER_RULE (34 literals -> rejected)
		//  - rule 8: tokenType > MAX_COMPACT_TYPE (rejected)
		//  - rule 9: RangeTransition (non-epsilon/non-atom -> rejected)
		//  - rule 10: valid ASCII identifier [a-z]+ (wins!)
		//  - rule 11: second valid ASCII identifier [a-z]+ with SAME tokenType as rule 10? No, distinct rule 11 also valid so tie-break / bestRules runs!
		TokensStartState m0 = kwAtn.modeToStartState.get(0);
		BasicState r0a = new BasicState(); r0a.ruleIndex = 0; kwAtn.addState(r0a);
		BasicState r0b = new BasicState(); r0b.ruleIndex = 0; kwAtn.addState(r0b);
		eps(kwAtn.ruleToStartState[0], r0a); wireLiteral(kwAtn, r0a, kwAtn.ruleToStopState[0], 0, "if");
		eps(kwAtn.ruleToStartState[0], r0b); wireLiteral(kwAtn, r0b, kwAtn.ruleToStopState[0], 0, "if"); // duplicate literal!
		wireLiteral(kwAtn, kwAtn.ruleToStartState[1], kwAtn.ruleToStopState[1], 1, "else");
		eps(kwAtn.ruleToStartState[2], kwAtn.ruleToStopState[2]); // nullable
		BasicState cyc = new BasicState(); cyc.ruleIndex = 3; kwAtn.addState(cyc);
		eps(kwAtn.ruleToStartState[3], cyc); eps(cyc, kwAtn.ruleToStartState[3]); // cycle
		wireLiteral(kwAtn, kwAtn.ruleToStartState[4], kwAtn.ruleToStopState[4], 4, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
		atom(kwAtn.ruleToStartState[5], kwAtn.ruleToStopState[5], 0x0100); // non-ASCII
		// rule 6 left with 0 transitions (dead state)
		for (int i = 0; i < 34; i++) {
			BasicState alt = new BasicState(); alt.ruleIndex = 7; kwAtn.addState(alt);
			eps(kwAtn.ruleToStartState[7], alt);
			wireLiteral(kwAtn, alt, kwAtn.ruleToStopState[7], 7, "k" + (char) ('a' + (i % 26)) + (char) ('0' + (i / 26)));
		}
		kwAtn.ruleToTokenType[8] = 5000; // > MAX_COMPACT_TYPE
		wireLiteral(kwAtn, kwAtn.ruleToStartState[8], kwAtn.ruleToStopState[8], 8, "big");
		kwAtn.ruleToStartState[9].addTransition(new RangeTransition(kwAtn.ruleToStopState[9], '0', '9'));
		wireAsciiIdRule(kwAtn, 10);
		// Rule 11: [A-Z]+ (disjoint from lowercase "if"/"else" so rule 10 factors them cleanly!)
		BasicState mid11 = new BasicState(); mid11.ruleIndex = 11; kwAtn.addState(mid11);
		BasicState loop11 = new BasicState(); loop11.ruleIndex = 11; kwAtn.addState(loop11);
		kwAtn.ruleToStartState[11].addTransition(new RangeTransition(mid11, 'A', 'Z'));
		eps(mid11, loop11); eps(mid11, kwAtn.ruleToStopState[11]);
		loop11.addTransition(new RangeTransition(mid11, 'A', 'Z'));
		for (int i = 0; i < 12; i++) {
			eps(m0, kwAtn.ruleToStartState[i]);
		}
		LexerKeywordTable kwTbl = LexerKeywordAnalyzer.analyze(kwAtn, 0, 2);
		assertNotNull(kwTbl);
		assertEquals(kwAtn.ruleToTokenType[0], kwTbl.classify("if", 0, 2));
		assertEquals(kwAtn.ruleToTokenType[1], kwTbl.classify("else", 0, 4));
		assertEquals(kwAtn.ruleToTokenType[10], kwTbl.classify("foo", 0, 3));

		// Mode 1: collectModeRuleStarts rejections (non-epsilon transition, precedence rule, out-of-order ruleIndex, null stopState)
		TokensStartState m1 = kwAtn.modeToStartState.get(1);
		atom(m1, kwAtn.ruleToStartState[0], 'x');
		atom(m1, kwAtn.ruleToStartState[1], 'y');
		assertNull(LexerKeywordAnalyzer.analyze(kwAtn, 1, 1));
	}

	// =========================================================================
	// 3. ColdDfaSupport: predFree, lineFree, isStaticEofError, isBmpNonAsciiSelfLoop,
	//    publishPrecedenceStartState, tryEnterParserStartSingleFlight, addDFAContextState
	// =========================================================================

	@Test
	public void testColdDfaSupportAllReachableBranches() {
		// 3a. computeLexerModePredFree & computeLexerAllModesLineFree:
		ATN pAtn = newParserAtn(1, 5);
		assertFalse(ColdDfaSupport.computeLexerModePredFree(pAtn, 0));
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(pAtn));

		ATN lAtn = newLexerAtn(4, 5, 10);
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, -1));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 9));
		// Mode 0: clean with non-position-dependent LexerSkipAction + RuleTransition + > 260 states (stack growth!)
		lAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerCustomAction(0, 0) };
		ATNState chainPrev = lAtn.modeToStartState.get(0);
		for (int i = 0; i < 265; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; lAtn.addState(bs);
			eps(chainPrev, bs);
			chainPrev = bs;
		}
		BasicState afterAct = new BasicState(); afterAct.ruleIndex = 0; lAtn.addState(afterAct);
		chainPrev.addTransition(new ActionTransition(afterAct, 0, 0, false)); // LexerSkipAction (not position dependent)
		BasicState fol = new BasicState(); fol.ruleIndex = 0; lAtn.addState(fol);
		afterAct.addTransition(new RuleTransition(lAtn.ruleToStartState[0], 0, 0, fol));
		assertTrue(ColdDfaSupport.computeLexerModePredFree(lAtn, 0));
		// Mode 1: PredicateTransition -> false
		lAtn.modeToStartState.get(1).addTransition(new PredicateTransition(lAtn.ruleToStopState[1], 1, 0, false));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 1));
		// Mode 2: ActionTransition with out-of-bounds actionIndex (-1) -> false
		lAtn.modeToStartState.get(2).addTransition(new ActionTransition(lAtn.ruleToStopState[2], 2, -1, false));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 2));
		// Mode 3: ActionTransition with position-dependent LexerCustomAction (index 1) -> false
		lAtn.modeToStartState.get(3).addTransition(new ActionTransition(lAtn.ruleToStopState[3], 3, 1, false));
		assertFalse(ColdDfaSupport.computeLexerModePredFree(lAtn, 3));
		// computeLexerAllModesLineFree: fails on LexerCustomAction, maxTokenType > 1022, and custom LexerIndexedCustomAction
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(lAtn));
		ATN bigTokLex = newLexerAtn(1, 1, 2000);
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(bigTokLex));
		ATN idxCustLex = newLexerAtn(1, 1, 10);
		idxCustLex.lexerActions = new LexerAction[] { new LexerIndexedCustomAction(0, LexerSkipAction.INSTANCE) };
		assertFalse(ColdDfaSupport.computeLexerAllModesLineFree(idxCustLex));

		// 3b. isStaticEofError & isBmpNonAsciiSelfLoop branches:
		DFA dfa = lAtn.modeToDFA[0];
		DFAState emptyMut = new DFAState(dfa, new ATNConfigSet());
		assertFalse(ColdDfaSupport.isStaticEofError(emptyMut)); // !isReadOnly
		DFAState emptyRo = new DFAState(dfa, new ATNConfigSet().clone(true));
		assertFalse(ColdDfaSupport.isStaticEofError(emptyRo)); // isEmpty
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, emptyRo));
		// State with semantic context -> false
		ATNConfigSet semSet = new ATNConfigSet();
		semSet.add(ATNConfig.create(lAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL,
			new SemanticContext.Predicate(0, 0, false)));
		DFAState semState = new DFAState(dfa, semSet.clone(true));
		assertFalse(ColdDfaSupport.isStaticEofError(semState));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, semState));
		// State with position-dependent LexerActionExecutor -> isBmpNonAsciiSelfLoop line 317!
		ATNConfigSet posDepSet = new ATNConfigSet();
		LexerActionExecutor customExec = new LexerActionExecutor(new LexerAction[] { new LexerCustomAction(0, 0) });
		posDepSet.add(ATNConfig.create(lAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL,
			SemanticContext.NONE, customExec));
		DFAState posDepState = new DFAState(dfa, posDepSet.clone(true));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, posDepState));
		// State with > 128 BMP split points (lines 412 & 375!) + SET with supplementary interval (iv.a > 0xFFFF -> line 394!)
		// + WILDCARD + RANGE + ATOM + NOT_SET!
		BasicState bmpSt = new BasicState(); bmpSt.ruleIndex = 0; lAtn.addState(bmpSt);
		IntervalSet supSet = new IntervalSet();
		supSet.add(0x0100, 0x0102);
		supSet.add(0x10000, 0x10010); // iv.a > 0xFFFF -> breaks at line 394!
		bmpSt.addTransition(new SetTransition(bmpSt, supSet));
		bmpSt.addTransition(new WildcardTransition(bmpSt));
		bmpSt.addTransition(new RangeTransition(bmpSt, 0x0200, 0x0210));
		bmpSt.addTransition(new AtomTransition(bmpSt, 0x0300));
		bmpSt.addTransition(new NotSetTransition(bmpSt, IntervalSet.of('a', 'b')));
		ATNConfigSet bmpCfg = new ATNConfigSet();
		bmpCfg.add(ATNConfig.create(bmpSt, 1, PredictionContext.EMPTY_LOCAL));
		DFAState bmpDfaSt = new DFAState(dfa, bmpCfg.clone(true));
		assertTrue(ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, bmpDfaSt));
		// Overflow MAX_BMP_SPLIT_POINTS (128): add 70 disjoint BMP intervals -> 140 split points -> line 412 returns false!
		BasicState manySplits = new BasicState(); manySplits.ruleIndex = 0; lAtn.addState(manySplits);
		IntervalSet manyIv = new IntervalSet();
		for (int i = 0; i < 70; i++) {
			manyIv.add(0x0100 + i * 4, 0x0100 + i * 4 + 1);
		}
		manySplits.addTransition(new SetTransition(manySplits, manyIv));
		ATNConfigSet manyCfg = new ATNConfigSet();
		manyCfg.add(ATNConfig.create(manySplits, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(ColdDfaSupport.isBmpNonAsciiSelfLoop(dfa, new DFAState(dfa, manyCfg.clone(true))));

		// 3c. publishStartState race, publishPrecedenceStartState guards, tryEnterParserStartSingleFlight (null parser & raced hit),
		//     and addDFAContextState (non-base simulator & EMPTY_FULL_STATE_KEY)!
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; sle.precedenceRuleDecision = true;
		pAtn.addState(sle); pAtn.defineDecisionState(sle);
		pAtn.decisionToDFA = new DFA[] { new DFA(sle, 0) };
		DFA precDfa = pAtn.decisionToDFA[0];
		DFAState synth = precDfa.s0.get();
		DFAState target = precDfa.addState(new DFAState(precDfa, new ATNConfigSet().clone(true)));
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, -1, target, precDfa.getClearEpoch(), synth);
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 0, target, precDfa.getClearEpoch(), null);
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 0, target, precDfa.getClearEpoch() + 99, synth);
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 0, target, precDfa.getClearEpoch(), target); // ref.get() != expectedSynth
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 0, target, precDfa.getClearEpoch(), synth); // publishes!
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 0, target, precDfa.getClearEpoch(), synth); // already == next!
		assertSame(target, synth.getTarget(0));

		// Activate multi-thread mode on ColdEdgeSingleFlight deterministically using a single joined worker thread!
		final ColdEdgeSingleFlight sf = pAtn.getOptRegistry().getOrCreateSingleFlight();
		BasicBlockStartState npDec = new BasicBlockStartState(); npDec.ruleIndex = 0; pAtn.addState(npDec);
		final DFA nonPrecDfa = new DFA(npDec, 0);
		final DFAState s0np = nonPrecDfa.addState(new DFAState(nonPrecDfa, new ATNConfigSet().clone(true)));
		nonPrecDfa.s0.set(s0np);
		final Throwable[] sfErr = new Throwable[1];
		Thread sfHelper = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Object tok = sf.enterOrJoin(nonPrecDfa, null, 777, nonPrecDfa.getClearEpoch());
					if (tok instanceof ColdEdgeSingleFlight.InFlight) {
						sf.complete((ColdEdgeSingleFlight.InFlight) tok, s0np);
					}
				}
				catch (Throwable t) {
					sfErr[0] = t;
				}
			}
		});
		sfHelper.start();
		try {
			sfHelper.join(15000L);
		}
		catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ie);
		}
		assertNull(sfErr[0]);
		// tryEnterParserStartSingleFlight: precDfa with sim.parser == null -> null; non-prec raced hit!
		ParserATNSimulator baseSim = new ParserATNSimulator(pAtn);
		assertNull(ColdDfaSupport.tryEnterParserStartSingleFlight(baseSim, sf, precDfa, true, 0, precDfa.getClearEpoch(), synth));
		assertSame(s0np, ColdDfaSupport.tryEnterParserStartSingleFlight(baseSim, sf, nonPrecDfa, false, 0, nonPrecDfa.getClearEpoch(), null));

		// addDFAContextState with non-base subclass (sim.isBaseSimulator == false) AND EMPTY_FULL_STATE_KEY!
		ParserATNSimulator customSim = new ParserATNSimulator(pAtn) { };
		ATNConfigSet ctxCfgs = new ATNConfigSet();
		ctxCfgs.add(ATNConfig.create(pAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		assertNotNull(ColdDfaSupport.addDFAContextState(customSim, nonPrecDfa, ctxCfgs, 1, new PredictionContextCache()));
		assertNotNull(ColdDfaSupport.addDFAContextState(baseSim, nonPrecDfa, ctxCfgs, PredictionContext.EMPTY_FULL_STATE_KEY, new PredictionContextCache()));
	}

	// =========================================================================
	// 4. LexerModeMintermsBuilder: >256 minterms (pagesShort!), SMP intervals,
	//    >256 states stack growth, duplicate ASCII atom, full-range skip,
	//    NOT_SET & tail-segment >512 overflow!
	// =========================================================================

	@Test
	public void testLexerModeMintermsBuilderDeepBranches() {
		// 4a. 280 distinct non-ASCII code points + 3 SMP intervals + >260 states + RuleTransition + Range(0..MAX)
		//     + Set(0..MAX) + NotSet(0..10) + NotSet(0..MAX) + duplicate ASCII atom + out-of-range atom (-1)!
		ATN atn = newLexerAtn(1, 2, 10);
		TokensStartState m0 = atn.modeToStartState.get(0);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState st0 = atn.ruleToStopState[0];
		eps(m0, r0);
		ATNState cur = r0;
		for (int i = 0; i < 270; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; atn.addState(bs);
			BasicState atomHolder = new BasicState(); atomHolder.ruleIndex = 0; atn.addState(atomHolder);
			eps(cur, bs);
			eps(bs, atomHolder);
			atomHolder.addTransition(new AtomTransition(st0, 0x0100 + i * 2));
			cur = bs;
		}
		// Separate non-epsilon holder state for ranges/sets/atoms, and epsilon state for RuleTransition!
		BasicState trHolder = new BasicState(); trHolder.ruleIndex = 0; atn.addState(trHolder);
		eps(cur, trHolder);
		// Supplementary code points -> smpCount > 1 (smpSingle == -1!)
		trHolder.addTransition(new RangeTransition(st0, 0x10000, 0x10005));
		trHolder.addTransition(new RangeTransition(st0, 0x10010, 0x10015));
		// Duplicate ASCII atom, invalid atom (-1), full-range [0..MAX_CODE_POINT], full-set, NotSet variants!
		trHolder.addTransition(new AtomTransition(st0, 'a'));
		trHolder.addTransition(new AtomTransition(st0, 'a')); // duplicate ASCII atom!
		trHolder.addTransition(new AtomTransition(st0, -1)); // c < 0 -> line 328!
		trHolder.addTransition(new RangeTransition(st0, 0, LexerModeMinterms.MAX_CODE_POINT)); // full range skipped
		trHolder.addTransition(new SetTransition(st0, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT))); // full set skipped
		trHolder.addTransition(new NotSetTransition(st0, IntervalSet.of(0, 10))); // cursor starts at 0 -> emits 11..MAX
		trHolder.addTransition(new NotSetTransition(st0, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT))); // nothing emitted
		BasicState fol = new BasicState(); fol.ruleIndex = 0; atn.addState(fol);
		cur.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, fol));
		eps(fol, st0);

		LexerModeMinterms mm = LexerModeMintermsBuilder.build(atn, 0);
		assertNotNull(mm);
		assertTrue("Expected > 256 minterms (pagesShort path!)", mm.mintermCount > 256);
		// Verify distinct minterms for BMP and SMP intervals!
		assertTrue(mm.mintermOf(0x0100) != mm.mintermOf(0x0102));
		assertTrue(mm.mintermOf(0x10002) != mm.mintermOf(0x10012));

		// 4b. Mode with optimized TokensStartState (> 260 raw transitions -> lines 155-165!) and null set guards!
		ATN optAtn = newLexerAtn(1, 1, 10);
		TokensStartState om0 = optAtn.modeToStartState.get(0);
		RuleStopState ost0 = optAtn.ruleToStopState[0];
		for (int i = 0; i < 270; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0; optAtn.addState(bs);
			eps(om0, bs);
			bs.addTransition(new AtomTransition(ost0, 0x0100 + i * 2));
		}
		ATNDeserializationOptimizer.freezeAndFinalize(optAtn);
		LexerModeMinterms optMm = LexerModeMintermsBuilder.build(optAtn, 0);
		assertNotNull(optMm);
		assertTrue(optMm.mintermCount > 256);
		// Invalid ATN / mode guards (non-lexer, mode < 0, mode >= size)
		assertNull(LexerModeMintermsBuilder.build(newParserAtn(1, 4), 0));
		assertNull(LexerModeMintermsBuilder.build(optAtn, -1));
		assertNull(LexerModeMintermsBuilder.build(optAtn, 5));
	}
}
