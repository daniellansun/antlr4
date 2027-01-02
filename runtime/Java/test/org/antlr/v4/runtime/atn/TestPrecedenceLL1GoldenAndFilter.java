/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.precPred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.TestATNStaticSummaryAndPrecedenceLL1.*;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.cfgSet;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for static LL(1) callee-predicate rejection, golden
 * full-adaptivePredict agreement across grammar shapes, high-token
 * {@link ATNStaticSummary} closures, and
 * {@link ParserATNSimulator#applyPrecedenceFilter}.
 */
public class TestPrecedenceLL1GoldenAndFilter {

	@Test
	public void calleePredicatesStaticRejectExpectedTokensAndOverflowAlt255() {
		AtnBuilder b = AtnBuilder.parser(TOK_ID);
		RuleStartState s = b.rule(0), p = b.rule(1), q = b.rule(2), s2 = b.rule(3);
		BasicBlockStartState sDec = b.block(0), s2Dec = b.block(3);
		BasicState sA1 = b.basic(0), sA2 = b.basic(0), pAfter = b.basic(1), qAfter = b.basic(2), s2Pred = b.basic(3);
		eps(s, sDec);
		eps(sDec, sA1);
		eps(sDec, sA2);
		call(sA1, p, 0, sDec.endState);
		atom(sA2, sDec.endState, TOK_C);
		eps(sDec.endState, s.stopState);
		pred(p, pAfter, 1, 0, true);
		atom(pAfter, p.stopState, TOK_ID);
		atom(p, p.stopState, TOK_B);
		precPred(q, qAfter, 2);
		atom(qAfter, q.stopState, TOK_PLUS);
		eps(s2, s2Dec);
		call(s2Dec, q, 0, s2Dec.endState);
		pred(s2Dec, s2Pred, 3, 1, false);
		atom(s2Pred, s2Dec.endState, TOK_STAR);
		atom(s2Dec, s2Dec.endState, TOK_A);
		eps(s2Dec.endState, s2.stopState);

		ATN predAtn = finalizeAtn(b.buildRaw(), true);
		ATNStaticSummary sum = predAtn.getStaticSummary();
		for (int[] row : new int[][] { { sDec.decision, TOK_ID, 0 }, { sDec.decision, TOK_B, 1 },
				{ sDec.decision, TOK_C, 2 }, { s2Dec.decision, TOK_PLUS, 0 },
				{ s2Dec.decision, TOK_STAR, 0 }, { s2Dec.decision, TOK_A, 3 } }) {
			assertEquals(row[2], sum.getStaticLl1Alt(row[0], row[1]));
		}

		Parser pId = newStubParser(predAtn, TOK_ID);
		assertEquals(0, pId.getInterpreter().tryFastLl1(pId.getInputStream(), sDec.decision));
		assertTrue(sum.stateAcceptsToken(sDec.stateNumber, TOK_ID));
		pId.setState(sDec.stateNumber);
		assertTrue(pId.isExpectedToken(TOK_ID));
		List<String> syncErrors = captureErrors(pId);
		new DefaultErrorStrategy().sync(pId);
		assertTrue(syncErrors.isEmpty());

		// Static reject attaches readonly staticExpectedTokens without changing default error message
		ATN twoAlt = buildTwoAltLl1Atn(false);
		assertEquals(1, predict(newStubParser(twoAlt, TOK_A), 0));
		twoAlt.decisionToDFA[0].clear();
		assertNull(twoAlt.decisionToDFA[0].s0.get());

		Parser pC = newStubParser(twoAlt, TOK_C);
		List<String> msgs = captureErrors(pC);
		NoViableAltException ex = expectNva(pC, 0, false);
		assertEquals(IntervalSet.of(TOK_A, TOK_B), ex.getStaticExpectedTokens());
		assertTrue(ex.getStaticExpectedTokens().isReadonly());
		new DefaultErrorStrategy().reportError(pC, ex);
		assertEquals(Collections.singletonList("no viable alternative at input 'c'"), msgs);

		ATNStaticSummary savedSum = twoAlt.staticSummary;
		twoAlt.staticSummary = null;
		try {
			assertTrue(expectNva(pC, 0, false).getStaticExpectedTokens().isNil());
		} finally {
			twoAlt.staticSummary = savedSum;
		}
		Parser pDyn = newStubParser(twoAlt, TOK_C);
		pDyn.getInterpreter().optimize_ll1 = false;
		pDyn.getInputStream().LA(1);
		assertNull(expectNva(pDyn, 0, false).getStaticExpectedTokens());
		assertTrue(savedSum.getStateNextTokens(-1).isNil() && savedSum.getStateNextTokens(9999).isNil()
			&& savedSum.getStateNextTokens(twoAlt.ruleToStopState[0].stateNumber).isNil());

		// Overflow alt 255/300 & non-positive entries alongside 0xFF static reject
		ATN ov = buildTwoAltLl1Atn(false);
		ov.ensureStaticLl1Seeded();
		ov.ll1Table.dense[TOK_A] = 0;
		ov.ll1Table.dense[TOK_B] = 0;
		assertEquals(ATN.LL1_NO_VIABLE_ALT, ov.ll1Table.dense[TOK_C] & 0xFF);
		ov.learnLl1Alt(0, TOK_A, 255);
		ov.learnLl1Alt(0, TOK_B, 300);
		for (int[] pair : new int[][] { { TOK_A, 255 }, { TOK_B, 300 } }) {
			assertEquals(pair[1], ov.getLl1Overflow(0, pair[0]));
			assertEquals(pair[1], predict(newStubParser(ov, pair[0]), 0));
			assertFastAndAdapt(ov, pair[0], pair[1], pair[1]);
		}
		Parser ovC = newStubParser(ov, TOK_C);
		assertEquals(0, ovC.getInterpreter().tryFastSll(ovC.getInputStream(), 0));
		expectNva(ovC, 0, false);
		expectNva(ovC, 0, true);

		ATN nullDense = buildTwoAltLl1Atn(false);
		nullDense.ll1Table = null;
		nullDense.learnLl1Alt(0, TOK_A, 255);
		assertFastAndAdapt(nullDense, TOK_A, 255, 255);

		ATN prec255 = buildPrecStarA(false);
		prec255.ll1Table = null;
		prec255.learnLl1Alt(0, TOK_A, 255);
		assertTrue(prec255.decisionToDFA[0].isPrecedenceDfa());
		assertFastAndAdapt(prec255, TOK_A, -1, 255);

		ATN nonPos = buildTwoAltLl1Atn(false);
		nonPos.LL1Table.put(TOK_A, 0);
		nonPos.LL1Table.put(TOK_B, -5);
		assertEquals(Integer.valueOf(0), nonPos.LL1Table.get(TOK_A));
		assertEquals(Integer.valueOf(-5), nonPos.LL1Table.get(TOK_B));
		assertEquals(ATN.INVALID_ALT_NUMBER, nonPos.getLl1Overflow(0, TOK_A));
		assertEquals(ATN.INVALID_ALT_NUMBER, nonPos.getLl1Overflow(0, TOK_B));
		assertFastAndAdapt(nonPos, TOK_A, 0, 1);
		assertEquals(2, predict(newStubParser(nonPos, TOK_B), 0));

		ATN precNonPos = buildPrecStarA(false);
		precNonPos.LL1Table.put(TOK_A, -5);
		assertFastAndAdapt(precNonPos, TOK_A, 0, 1);
	}

	@Test
	public void goldenComparisonAgainstFullAdaptivePredictAcrossAllShapes() {
		int[] probe = new int[] { TOK_A, TOK_B, TOK_C, TOK_PLUS, Token.EOF };

		// 1. Start-rule nullable, 2. Intra-rule nullable, 8. 1-alt decision
		ATN startNull = buildTwoAltLl1Atn(true);
		assertEquals(0, startNull.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(startNull, 0, probe, true);

		ATN intra = buildBlockAtn(TOK_PLUS, false, true, true, false, true);
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, intra.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(intra, 0, probe, true);

		ATN oneAlt = buildBlockAtn(TOK_PLUS, false, false, false, false, false);
		assertEquals(0, oneAlt.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(oneAlt, 0, probe, true);

		// 3. Called nullable rule & 7. Nested optional + inner decision
		ATN calledNull = buildCalledRuleAtn(false);
		assertEquals(0, calledNull.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(calledNull, 0, probe, true);

		ATN nested = buildCalledRuleAtn(true);
		assertEquals(0, nested.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, nested.getStaticSummary().getStaticLl1Alt(1, TOK_C));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, nested.getStaticSummary().getStaticLl1Alt(1, TOK_PLUS));
		assertLl1MatchesFullAdaptivePredict(nested, 0, probe, true);
		assertLl1MatchesFullAdaptivePredict(nested, 1, probe, true);

		// 4. Star loop followed by B vs end-of-rule star loop
		for (boolean followedByB : new boolean[] { true, false }) {
			AtnBuilder bs = AtnBuilder.parser(TOK_PLUS);
			RuleStartState ss = bs.rule(0);
			StarLoopEntryState entry = bs.starLoop(0);
			StarBlockStartState body = (StarBlockStartState) entry.transition(0).target;
			LoopEndState exit = (LoopEndState) entry.transition(1).target;
			eps(ss, entry);
			atom(body, body.endState, TOK_A);
			if (followedByB) {
				BasicState after = bs.basic(0);
				eps(exit, after);
				atom(after, ss.stopState, TOK_B);
			} else {
				eps(exit, ss.stopState);
			}
			ATN starAtn = finalizeAtn(bs.buildRaw(), true);
			assertEquals(followedByB ? ATNStaticSummary.LL1_NO_VIABLE_ALT : 0,
				starAtn.getStaticSummary().getStaticLl1Alt(0, TOK_C));
			assertLl1MatchesFullAdaptivePredict(starAtn, 0, probe, true);
		}

		// 5. Predicate-guarded nullable alts
		for (int kind = 0; kind < 3; kind++) {
			ATN pAtn = buildBlockAtn(TOK_PLUS, true, true, true, kind == 2, kind != 0);
			assertEquals(0, pAtn.getStaticSummary().getStaticLl1Alt(0, TOK_A));
			assertEquals(kind == 1 ? 2 : 0, pAtn.getStaticSummary().getStaticLl1Alt(0, TOK_B));
			assertEquals(kind == 0 ? 0 : ATNStaticSummary.LL1_NO_VIABLE_ALT,
				pAtn.getStaticSummary().getStaticLl1Alt(0, TOK_C));
			assertLl1MatchesFullAdaptivePredict(pAtn, 0, probe, false);
		}

		// 6. Precedence rule: never emits 0xFF
		AtnBuilder b6 = AtnBuilder.parser(TOK_ID);
		addPrecLoop(b6, b6.precRule(0), TOK_ID, false, new int[][] { { 2, TOK_PLUS, 3 } });
		b6.atn.decisionToDFA = null;
		b6.atn.clearDFA();
		ATN precAtn = finalizeAtn(b6.buildRaw(), true);
		for (int tok = 1; tok <= TOK_ID; tok++) {
			assertTrue(precAtn.getStaticSummary().getStaticLl1Alt(0, tok) != ATNStaticSummary.LL1_NO_VIABLE_ALT);
			for (int p = 0; p <= 4; p++) {
				assertTrue(precAtn.getStaticSummary().getStaticPrecedenceLl1Alt(0, p, tok) != ATNStaticSummary.LL1_NO_VIABLE_ALT);
			}
		}
		assertLl1MatchesFullAdaptivePredict(precAtn, 0, probe, true);
	}

	@Test
	public void staticSummaryHighTokenClosuresEmptyReturnsAndApplyPrecedenceFilter() {
		// 1. High-token (wordStride == 2) + EOF + empty FIRST rule + subclassed simulator 0xFF
		AtnBuilder bh = AtnBuilder.parser(70);
		RuleStartState r0 = bh.rule(0), r1 = bh.rule(1);
		BasicBlockStartState hDec = bh.block(0);
		BasicState altHigh = bh.basic(0), altEof = bh.basic(0);
		eps(r0, hDec);
		eps(hDec, altHigh);
		eps(hDec, altEof);
		atom(altHigh, hDec.endState, 68);
		atom(altEof, hDec.endState, Token.EOF);
		eps(hDec.endState, r0.stopState);
		eps(r1, r1.stopState);
		ATN hi = finalizeAtn(bh.buildRaw(), true);
		ATNStaticSummary hiSum = hi.getStaticSummary();
		assertEquals(2, hiSum.getWordStride());
		assertTrue(hiSum.getStateNextTokens(hDec.stateNumber).contains(68)
			&& hiSum.getStateNextTokens(hDec.stateNumber).contains(Token.EOF));
		assertTrue(hiSum.getStateNextTokens(altHigh.stateNumber).contains(68)
			&& hiSum.getStateNextTokens(r1.stateNumber).isNil());
		long[] shortBits = new long[1], fullBits = new long[2];
		assertFalse(hiSum.orStateNextInto(-1, fullBits) || hiSum.orStateNextInto(999, fullBits)
			|| hiSum.orStateNextInto(altHigh.stateNumber, shortBits));
		assertTrue(hiSum.orStateNextInto(altHigh.stateNumber, fullBits));
		assertEquals(2, hiSum.ruleFirstSize(0));
		assertEquals(0, hiSum.ruleFirstSize(1));
		assertFalse(hiSum.isRuleFirstSubsetOf(-1, fullBits) || hiSum.isRuleFirstSubsetOf(99, fullBits)
			|| hiSum.isRuleFirstSubsetOf(0, shortBits) || hiSum.isRuleFirstSubsetOf(0, fullBits));
		hiSum.setBit(fullBits, Token.EOF);
		assertTrue(hiSum.isRuleFirstSubsetOf(0, fullBits) && !hiSum.isRuleFirstSubsetOf(1, fullBits));
		hiSum.clearRuleFirstFrom(-1, fullBits);
		hiSum.clearRuleFirstFrom(99, fullBits);
		hiSum.clearRuleFirstFrom(0, shortBits);
		hiSum.clearRuleFirstFrom(0, fullBits);
		assertFalse(hiSum.hasAnyBit(fullBits));

		for (int pass = 0; pass < 2; pass++) {
			assertNotNull(hiSum.getNoPredClosure(r0));
			assertNull(hiSum.getNoPredClosure(altHigh));
			assertNull(hiSum.getSllEmptyReturn(r0.stopState));
		}
		assertEquals(7, hiSum.mergeLl1TemplateCopy(new byte[] { 7 }, 1)[0]);
		assertFalse(hiSum.matchesLl1Dimensions(new byte[1], hiSum.ll1Stride + 1)
			|| hiSum.matchesLl1Dimensions(new byte[1], hiSum.ll1Stride));
		assertTrue(hiSum.matchesLl1Dimensions(new byte[hiSum.ll1SeedTemplate.length], hiSum.ll1Stride));
		assertEquals(1, hiSum.mergeLl1TemplateCopy(new byte[1], hiSum.ll1Stride).length);

		// 0-decision ATN + initStateNextBits double call + NoPredEpsilonSummary 0-state + null-target RuleTransition
		AtnBuilder b0 = AtnBuilder.parser(2);
		RuleStartState er0 = b0.rule(0);
		call(er0, er0, 0, er0.stopState);
		ATNStaticSummary sum0 = StaticLL1Analyzer.buildSummary(b0.buildRaw());
		assertFalse(sum0.matchesLl1Dimensions(new byte[4], 4));
		assertEquals(0, sum0.getStaticLl1Alt(0, 1));
		assertEquals(0, sum0.getStaticPrecedenceLl1Alt(0, 0, 1));
		assertEquals(2, sum0.mergeLl1TemplateCopy(new byte[] { 1, 2 }, 2).length);
		assertNotNull(invoke(sum0, "initStateNextBits", new Class<?>[0]));
		assertNotNull(invoke(sum0, "initStateNextBits", new Class<?>[0]));
		assertEquals(1, new ATNStaticSummary.NoPredEpsilonSummary(
			0, new ATNState[0], new RuleTransition[] { new RuleTransition(er0, 0, 0, er0.stopState) },
			new ATNState[0], new ATNState[0], 0, new ATNStaticSummary.MemoScratch()).ruleTargets.length);

		AtnBuilder bNullRt = AtnBuilder.parser(2);
		RuleStartState nr = bNullRt.rule(0);
		call(nr, nr, 0, nr.stopState).target = null;
		assertNotNull(StaticLL1Analyzer.buildSummary(bNullRt.buildRaw()));

		// Subclassed ParserATNSimulator hitting 0xFF routes through overridable noViableAlt()
		ATN twoAlt = buildTwoAltLl1Atn(false);
		twoAlt.ensureStaticLl1Seeded();
		Parser pSub = newStubParser(twoAlt, TOK_C);
		final boolean[] customCalled = new boolean[1];
		pSub.setInterpreter(new ParserATNSimulator(pSub, twoAlt) {
			@Override
			protected NoViableAltException noViableAlt(TokenStream in, ParserRuleContext outer, ATNConfigSet cfgs, int idx) {
				customCalled[0] = true;
				return super.noViableAlt(in, outer, cfgs, idx);
			}
		});
		pSub.getInputStream().LA(1);
		expectNva(pSub, 0, false);
		assertTrue(customCalled[0]);

		// 2. resolveDirectSingleLeaf, computeIntraRuleNoPredClosure & computeSllEmptyReturn deep branches
		AtnBuilder bc = AtnBuilder.parser(4);
		RuleStartState c0 = bc.rule(0), cPure = bc.rule(1), cUncache = bc.rule(2), cSingle = bc.rule(3);
		RuleStartState cDiamond = bc.rule(4), cPrec = bc.rule(5), cUnfrozen = bc.rule(6);
		RuleStartState cCalleeStop = bc.rule(7), cNonPrecRule = bc.rule(8), cNegCallee = bc.rule(9);
		BasicState cSingleLeaf = bc.basic(3), cDiamLeaf1 = bc.basic(4), cDiamLeaf2 = bc.basic(4);
		BasicState cUnfrozenInner = bc.basic(6), leaf = bc.basic(0), actState = bc.basic(0);
		BasicState fan18 = bc.basic(0), fan36 = bc.basic(0), singleWithStop = bc.basic(0);
		BasicState negInner = new BasicState();
		StarLoopEntryState cPrecLoop = bc.add(new StarLoopEntryState(), 5);
		cPrecLoop.precedenceRuleDecision = true;
		StarLoopEntryState cMixedPrec = bc.add(new StarLoopEntryState(), 5);
		cMixedPrec.precedenceRuleDecision = true;
		StarLoopEntryState nonPrecLoop = bc.add(new StarLoopEntryState(), 8);
		StarLoopEntryState precLoop1 = bc.add(new StarLoopEntryState(), 0);
		precLoop1.precedenceRuleDecision = true;
		StarLoopEntryState precLoop2 = bc.add(new StarLoopEntryState(), 0);
		precLoop2.precedenceRuleDecision = true;

		atom(cPure, cPure.stopState, 1);
		eps(cSingle, cSingleLeaf);
		atom(cSingleLeaf, cSingle.stopState, 1);
		addFan(bc, 4, cDiamond, cDiamLeaf1, 5);
		addFan(bc, 4, cDiamond, cDiamLeaf2, 5);
		atom(cDiamLeaf1, cDiamond.stopState, 1);
		atom(cDiamLeaf2, cDiamond.stopState, 2);
		eps(cPrec, cPrecLoop);
		eps(cPrecLoop, cPrec.stopState);
		eps(cMixedPrec, cPrec.stopState);
		atom(cMixedPrec, cPrec.stopState, 1);
		eps(cUncache, cMixedPrec);
		eps(cUnfrozen, cUnfrozenInner);
		atom(cUnfrozenInner, cUnfrozen.stopState, 1);
		atom(leaf, c0.stopState, 1);
		eps(cCalleeStop, cCalleeStop.stopState);
		eps(cNonPrecRule, nonPrecLoop);
		eps(nonPrecLoop, leaf);
		eps(precLoop1, leaf);
		eps(precLoop2, leaf);
		eps(cNegCallee, negInner);
		actState.addTransition(new Transition(leaf) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		});
		eps(singleWithStop, leaf);
		eps(singleWithStop, c0.stopState);
		addFan(bc, 0, fan18, leaf, 18);
		eps(fan18, precLoop1);
		eps(fan18, precLoop2);
		eps(fan18, nonPrecLoop);
		addFan(bc, 0, fan36, leaf, 36);
		eps(fan36, c0.stopState);
		eps(fan36, cCalleeStop.stopState);
		eps(fan36, precLoop1);
		eps(fan36, precLoop2);
		eps(fan36, nonPrecLoop);

		RuleTransition rtPure = call(c0, cPure, 0, c0.stopState);
		c0.addTransition(rtPure);
		call(c0, cPure, 0, c0.stopState);
		call(c0, cPure, 0, c0.stopState).optimizedTailCall = true;
		call(c0, cPure, 0, cSingleLeaf);
		for (RuleStartState callee : new RuleStartState[] { cUncache, cSingle, cDiamond, cPrec, cUnfrozen, cCalleeStop, cNegCallee }) {
			call(c0, callee, 0, c0.stopState);
		}
		for (ATNState badTgt : new ATNState[] { cPrecLoop, cUnfrozenInner, null, negInner, cCalleeStop.stopState, nonPrecLoop }) {
			call(c0, cCalleeStop, 0, c0.stopState).target = badTgt;
		}

		atom(cPure.stopState, c0.stopState, 1);
		eps(cPure.stopState, cSingle);
		eps(cPure.stopState, cSingle);
		eps(cPure.stopState, cPrec);
		eps(cPure.stopState, c0.stopState);
		call(cPure.stopState, cSingle, 0, c0.stopState);
		pred(cSingle.stopState, c0.stopState, 0, 0, false);
		for (int i = 0; i < 34; i++) {
			eps(cDiamond.stopState, c0.stopState);
		}
		eps(cUncache.stopState, cMixedPrec);
		eps(cUnfrozen.stopState, cUnfrozenInner);
		eps(cCalleeStop.stopState, fan36);
		eps(cNonPrecRule.stopState, actState);
		eps(cNegCallee.stopState, negInner);

		ATN complex = bc.buildRaw();
		for (ATNState st : complex.states) {
			if (st != cUnfrozenInner) {
				st.freezeOptimizedTransitions();
			}
		}
		negInner.freezeOptimizedTransitions();
		complex.freezeStatesSnapshot();
		ATNStaticSummary cSum = complex.getStaticSummary();

		// Pre-populate cUncache & cSingle BEFORE c0; query c0 BEFORE cUnfrozen so cUnfrozen walks unfrozen inner!
		assertNull(cSum.getNoPredClosure(cUncache));
		assertNotNull(cSum.getNoPredClosure(cSingle));
		for (ATNState st : new ATNState[] { c0, nonPrecLoop, fan18, singleWithStop }) {
			assertNotNull(cSum.getNoPredClosure(st));
		}
		for (ATNState st : new ATNState[] { c0.stopState, cPrecLoop, cUnfrozen, actState }) {
			assertNull(cSum.getNoPredClosure(st));
		}
		cSum.getNoPredClosure(cNegCallee);

		RuleStopState badStop = new RuleStopState();
		badStop.ruleIndex = -1;
		assertNull(cSum.getSllEmptyReturn(badStop));
		badStop.ruleIndex = 999;
		assertNull(cSum.getSllEmptyReturn(badStop));
		for (int pass = 0; pass < 2; pass++) {
			assertNotNull(cSum.getSllEmptyReturn(cPure.stopState));
			assertNull(cSum.getSllEmptyReturn(cSingle.stopState));
		}
		for (RuleStopState st : new RuleStopState[] { cDiamond.stopState, cCalleeStop.stopState }) {
			assertNotNull(cSum.getSllEmptyReturn(st));
		}
		for (RuleStopState st : new RuleStopState[] { cUncache.stopState, cUnfrozen.stopState, cNonPrecRule.stopState }) {
			assertNull(cSum.getSllEmptyReturn(st));
		}
		cSum.getSllEmptyReturn(cNegCallee.stopState);
		RuleStopState negStopStart = new RuleStopState();
		negStopStart.ruleIndex = 0;
		eps(negStopStart, leaf);
		negStopStart.freezeOptimizedTransitions();
		cSum.getSllEmptyReturn(negStopStart);

		// 3. ParserATNSimulator.applyPrecedenceFilter
		ParserATNSimulator sim = new ParserATNSimulator(new ATN(ATNType.PARSER, 0));
		PredictionContext loc = PredictionContext.EMPTY_LOCAL;
		ParserRuleContext outer = new ParserRuleContext();
		BasicState s0 = new BasicState(), s1 = new BasicState(), s7 = new BasicState();
		s0.stateNumber = 0;
		s1.stateNumber = 1;
		s7.stateNumber = 7;
		assertEquals(1, sim.applyPrecedenceFilter(cfgSet(ATNConfig.create(s7, 1, loc), ATNConfig.create(s7, 2, loc)), outer, null).size());
		ATNConfig supAlt2 = ATNConfig.create(s1, 2, loc);
		supAlt2.setPrecedenceFilterSuppressed(true);
		assertEquals(2, sim.applyPrecedenceFilter(cfgSet(ATNConfig.create(s1, 1, loc), supAlt2), outer, null).size());
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet diffCtx = new ATNConfigSet(4);
		diffCtx.add(ATNConfig.create(s0, 1, cache.getChild(loc, 1)), cache);
		diffCtx.add(ATNConfig.create(s0, 2, cache.getChild(loc, 2)), cache);
		assertEquals(2, sim.applyPrecedenceFilter(diffCtx, outer, cache).size());
		ATNConfigSet fMulti = sim.applyPrecedenceFilter(cfgSet(
			ATNConfig.create(s0, 1, loc), ATNConfig.create(s0, 2, loc),
			ATNConfig.create(s1, 1, loc), ATNConfig.create(s1, 3, loc)), outer, null);
		assertEquals(2, fMulti.size());
		assertEquals(1, fMulti.get(0).getAlt());
		assertEquals(1, fMulti.get(1).getAlt());
	}

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			st.ruleIndex = ruleIndex;
			atn.addState(st);
		}
	}

	private static RuleStartState addRule(ATN atn, int ruleIndex, boolean precedence) {
		RuleStartState rs = new RuleStartState();
		rs.isPrecedenceRule = precedence;
		RuleStopState stop = new RuleStopState();
		rs.stopState = stop;
		addStates(atn, ruleIndex, rs, stop);
		return rs;
	}

	@Test
	public void testPrecedenceLl1AnalyzerRemainingBudgetAndStructuralBranches() {
		// 1. L183: totalBytes + tableBytesL > MAX_TOTAL_STATIC_PRECEDENCE_BYTES (1 MiB)
		ATN bigPrec = new ATN(ATNType.PARSER, 3000);
		int nPrecRules = 15;
		bigPrec.ruleToStartState = new RuleStartState[nPrecRules];
		bigPrec.ruleToStopState = new RuleStopState[nPrecRules];
		for (int i = 0; i < nPrecRules; i++) {
			RuleStartState rs = addRule(bigPrec, i, true);
			StarLoopEntryState sle = new StarLoopEntryState();
			sle.precedenceRuleDecision = true;
			LoopEndState le = new LoopEndState();
			BasicState arm = new BasicState();
			StarLoopbackState slb = new StarLoopbackState();
			addStates(bigPrec, i, sle, le, arm, slb);
			bigPrec.defineDecisionState(sle);
			bigPrec.ruleToStartState[i] = rs;
			bigPrec.ruleToStopState[i] = rs.stopState;
			eps(rs, sle);
			sle.addTransition(new PrecedencePredicateTransition(arm, 25));
			sle.addTransition(new EpsilonTransition(le));
			arm.addTransition(new AtomTransition(slb, 1));
			eps(slb, sle);
			eps(le, rs.stopState);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(bigPrec);
		assertNotNull(bigPrec.staticSummary);
		assertNotNull(bigPrec.staticSummary.precedenceSeedTemplates);
		int builtPrecTables = 0;
		for (ATN.PrecedenceTable pt : bigPrec.staticSummary.precedenceSeedTemplates) {
			if (pt != null) {
				builtPrecTables++;
			}
		}
		assertTrue("expected 1 MiB budget cap to populate some but not all 15 precedence tables (got " + builtPrecTables + ")",
			builtPrecTables > 0 && builtPrecTables < nPrecRules);

		// 2. L257 (noAction == false & eStruct == false), L598 (isDirectSelfLoopback), L729, L756, L558
		ATN pAtn = new ATN(ATNType.PARSER, 8);
		RuleStartState r0 = addRule(pAtn, 0, true);
		RuleStopState s0 = r0.stopState;
		RuleStartState rNull = addRule(pAtn, 1, false);
		RuleStopState sNull = rNull.stopState;
		RuleStartState rNonNull = addRule(pAtn, 2, false);
		RuleStopState sNonNull = rNonNull.stopState;
		RuleStartState rAct = addRule(pAtn, 3, true);
		RuleStopState sAct = rAct.stopState;
		pAtn.ruleToStartState = new RuleStartState[] { r0, rNull, rNonNull, rAct };
		pAtn.ruleToStopState = new RuleStopState[] { s0, sNull, sNonNull, sAct };
		eps(rNull, sNull);
		rNonNull.addTransition(new AtomTransition(sNonNull, 4));

		StarLoopEntryState sle0 = new StarLoopEntryState();
		sle0.precedenceRuleDecision = true;
		LoopEndState le0 = new LoopEndState();
		BasicState enter0 = new BasicState();
		BasicState sharedBlocked = new BasicState();
		BasicState p1 = new BasicState();
		BasicState p2 = new BasicState();
		BasicState callNull = new BasicState();
		BasicState folNull = new BasicState();
		BasicState callNonNull = new BasicState();
		BasicState folNonNull = new BasicState();
		BasicState deadEnd = new BasicState();
		StarLoopbackState slb0 = new StarLoopbackState();
		addStates(pAtn, 0, sle0, le0, enter0, sharedBlocked, p1, p2, callNull, folNull, callNonNull, folNonNull, deadEnd, slb0);
		pAtn.defineDecisionState(sle0);
		eps(r0, sle0);
		eps(sle0, enter0);
		eps(sle0, le0);
		eps(le0, s0);
		enter0.addTransition(new PrecedencePredicateTransition(sharedBlocked, 1));
		enter0.addTransition(new PrecedencePredicateTransition(sharedBlocked, 2));
		enter0.addTransition(new PrecedencePredicateTransition(p1, 5));
		eps(p1, callNull);
		callNull.addTransition(new RuleTransition(rNull, 1, 0, folNull));
		folNull.addTransition(new AtomTransition(slb0, 1));
		eps(p1, callNonNull);
		callNonNull.addTransition(new RuleTransition(rNonNull, 2, 0, folNonNull));
		folNonNull.addTransition(new AtomTransition(slb0, 2));
		sharedBlocked.addTransition(new AtomTransition(slb0, 3));
		eps(slb0, sle0);
		eps(s0, deadEnd);
		eps(s0, sNull);

		StarLoopEntryState sleAct = new StarLoopEntryState();
		sleAct.precedenceRuleDecision = true;
		BasicState actEnter = new BasicState();
		BasicState actPost = new BasicState();
		BasicState nonLoopExit = new BasicState();
		addStates(pAtn, 3, sleAct, actEnter, actPost, nonLoopExit);
		pAtn.defineDecisionState(sleAct);
		eps(rAct, sleAct);
		eps(sleAct, actEnter);
		eps(sleAct, nonLoopExit);
		actEnter.addTransition(new ActionTransition(actPost, 3, 0, false));
		actPost.addTransition(new PrecedencePredicateTransition(actPost, 2));
		eps(nonLoopExit, sAct);

		BasicBlockStartState pureBlk = new BasicBlockStartState();
		BlockEndState pureEnd = new BlockEndState();
		pureBlk.endState = pureEnd;
		pureEnd.startState = pureBlk;
		BasicState precBranch = new BasicState();
		BasicState precTarget = new BasicState();
		addStates(pAtn, 0, pureBlk, pureEnd, precBranch, precTarget);
		pAtn.defineDecisionState(pureBlk);
		pureBlk.addTransition(new PrecedencePredicateTransition(precTarget, 3));
		precTarget.addTransition(new AtomTransition(pureEnd, 5));
		pureBlk.addTransition(new RuleTransition(rNull, 1, 0, null));
		pureBlk.addTransition(new RuleTransition(rNonNull, 2, 0, pureEnd));
		eps(pureEnd, s0);

		ATNDeserializationOptimizer.freezeAndFinalize(pAtn);
		assertNotNull(pAtn.staticSummary);
		byte[] seededTemplate = new byte[pAtn.decisionToState.size() * (pAtn.maxTokenType + 2)];
		java.util.Arrays.fill(seededTemplate, (byte) 1);
		PrecedenceLL1Analyzer precAn = new PrecedenceLL1Analyzer(
			StaticLL1Analyzer.createForSummary(pAtn.staticSummary),
			pAtn.staticSummary.ruleFirstOver,
			pAtn.staticSummary.nullableRules,
			pAtn.staticSummary.ruleFirstOver,
			pAtn.staticSummary.nullableRules,
			pAtn.staticSummary.ruleFollowOver,
			pAtn.staticSummary.ruleFollowOver,
			new boolean[pAtn.staticSummary.ruleCount],
			new boolean[pAtn.staticSummary.ruleCount]);
		ATN.PrecedenceTable[] computed = precAn.computeStaticPrecedenceTables(pAtn, pAtn.ruleToStopState,
			pAtn.staticSummary.ruleCount, pAtn.decisionToState.size(), pAtn.maxTokenType + 2, seededTemplate);
		assertNotNull(computed);
		assertNull("action-bearing non-loop-exit decision must be rejected", computed[sleAct.decision]);
		ATN.PrecedenceTable pureTbl = computed[pureBlk.decision];
		assertNotNull("pure precedence block must produce a static precedence table", pureTbl);
		assertEquals(1, pureTbl.data[0 * pureTbl.stride + 5] & 0xFF);
		assertEquals(3, pureTbl.data[4 * pureTbl.stride + 4] & 0xFF);
		assertEquals((byte) 1, seededTemplate[1]);
	}

	@Test
	public void testPrecedenceLl1TemplateCtxFollowCalleePredNullAndLoopbackStop() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = addRule(atn, 0, true);
		RuleStopState s0 = r0.stopState;
		RuleStartState r1 = addRule(atn, 1, false);
		RuleStopState s1 = r1.stopState;
		BasicState r1Pred = new BasicState();
		BasicState r1After = new BasicState();
		addStates(atn, 1, r1Pred, r1After);
		RuleStartState r2 = addRule(atn, 2, false);
		RuleStopState s2 = r2.stopState;
		BasicState r2Pred = new BasicState();
		BasicState dead2 = new BasicState();
		addStates(atn, 2, r2Pred, dead2);
		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2 };
		eps(r1, s1);
		eps(r1, r1Pred);
		r1Pred.addTransition(new PredicateTransition(r1After, 1, 0, false));
		r1After.addTransition(new AtomTransition(s1, 3));
		r2.addTransition(new PredicateTransition(r2Pred, 2, 0, false));
		r2Pred.addTransition(new AtomTransition(s2, 4));
		eps(s2, dead2);

		StarLoopEntryState sle = new StarLoopEntryState();
		sle.precedenceRuleDecision = true;
		LoopEndState le = new LoopEndState();
		StarLoopbackState slb = new StarLoopbackState();
		BasicState enter = new BasicState();
		BasicState callR1 = new BasicState();
		BasicState folR1 = new BasicState();
		BasicState callR2 = new BasicState();
		BasicState folR2 = new BasicState();
		BasicState pArm = new BasicState();
		addStates(atn, 0, sle, le, slb, enter, callR1, folR1, callR2, folR2, pArm);
		atn.defineDecisionState(sle);
		eps(r0, sle);
		eps(sle, enter);
		eps(sle, le);
		eps(le, s0);
		enter.addTransition(new PrecedencePredicateTransition(pArm, 2));
		pArm.addTransition(new AtomTransition(slb, 1));
		eps(enter, callR1);
		callR1.addTransition(new RuleTransition(r1, 1, 0, folR1));
		folR1.addTransition(new AtomTransition(slb, 2));
		eps(enter, callR2);
		callR2.addTransition(new RuleTransition(r2, 2, 0, folR2));
		folR2.addTransition(new AtomTransition(slb, 6));
		eps(slb, sle);
		eps(s0, s2);

		BasicBlockStartState blk = new BasicBlockStartState();
		BlockEndState be = new BlockEndState();
		blk.endState = be;
		be.startState = blk;
		BasicState b1 = new BasicState();
		BasicState b1Tok = new BasicState();
		BasicState b1Eof = new BasicState();
		BasicState b2 = new BasicState();
		addStates(atn, 0, blk, be, b1, b1Tok, b1Eof, b2);
		atn.defineDecisionState(blk);
		blk.addTransition(new PrecedencePredicateTransition(b1, 2));
		eps(b1, b1Tok);
		b1Tok.addTransition(new AtomTransition(be, 5));
		eps(b1, b1Eof);
		b1Eof.addTransition(new AtomTransition(be, Token.EOF));
		eps(blk, b2);
		b2.addTransition(new AtomTransition(be, 6));
		eps(be, s0);

		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		assertNotNull(atn.staticSummary);

		// L558: pre-fill ll1Template with LL1_CHECK_CTX_FOLLOW so markLl1TemplatePrecedenceSlots upgrades it to LL1_CHECK_PRECEDENCE!
		int stride = atn.maxTokenType + 2;
		byte[] ctxFollowTemplate = new byte[atn.decisionToState.size() * stride];
		java.util.Arrays.fill(ctxFollowTemplate, (byte) ATN.LL1_CHECK_CTX_FOLLOW);
		boolean[] reachesPred = new boolean[atn.staticSummary.ruleCount];
		reachesPred[1] = true;
		reachesPred[2] = true;
		PrecedenceLL1Analyzer precAn = new PrecedenceLL1Analyzer(
			StaticLL1Analyzer.createForSummary(atn.staticSummary),
			atn.staticSummary.ruleFirstOver,
			atn.staticSummary.nullableRules,
			atn.staticSummary.ruleFirstOver,
			atn.staticSummary.nullableRules,
			atn.staticSummary.ruleFollowOver,
			atn.staticSummary.ruleFollowOver,
			reachesPred,
			new boolean[atn.staticSummary.ruleCount]);
		ATN.PrecedenceTable[] tables = precAn.computeStaticPrecedenceTables(
			atn, atn.ruleToStopState, atn.staticSummary.ruleCount, atn.decisionToState.size(), stride, ctxFollowTemplate);
		assertNotNull(tables);
		assertNotNull(tables[1]);
		assertEquals((byte) ATN.LL1_CHECK_PRECEDENCE, ctxFollowTemplate[stride + 5]);
	}
}
