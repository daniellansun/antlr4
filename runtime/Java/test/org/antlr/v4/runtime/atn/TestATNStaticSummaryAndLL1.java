/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral tests for {@link ATNStaticSummary}, {@link StaticLL1Analyzer},
 * bi-directional static LL(1) certificates (positive alts and negative
 * {@link ATN#LL1_NO_VIABLE_ALT} rejection), static precedence-LL(1) seeding,
 * structural delimiter/anchor classification, and {@link ATN#clearDFA()}
 * re-seeding.
 */
public class TestATNStaticSummaryAndLL1 {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_PLUS = 4;
	private static final int TOK_STAR = 5;
	private static final int TOK_ID = 6;

	private static ATN buildTwoAltLl1Atn(boolean nullableAlt2) {
		ATN atn = new ATN(ATNType.PARSER, TOK_ID);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;

		BasicBlockStartState dec = new BasicBlockStartState();
		dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState();
		end.ruleIndex = 0;
		dec.endState = end;

		BasicState alt1 = new BasicState();
		alt1.ruleIndex = 0;
		BasicState alt2 = new BasicState();
		alt2.ruleIndex = 0;

		atn.addState(start);
		atn.addState(stop);
		atn.addState(dec);
		atn.addState(end);
		atn.addState(alt1);
		atn.addState(alt2);

		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);

		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(alt2));
		alt1.addTransition(new AtomTransition(end, TOK_A));
		if (nullableAlt2) {
			alt2.addTransition(new EpsilonTransition(end));
		}
		else {
			alt2.addTransition(new AtomTransition(end, TOK_B));
		}
		end.addTransition(new EpsilonTransition(stop));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();
		return atn;
	}

	private static Parser newStubParser(final ATN atn, List<Token> tokens) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser parser = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "+", "*", "ID" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "StaticLl1Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		parser.setInterpreter(new ParserATNSimulator(parser, atn));
		return parser;
	}

	@Test
	public void testCanonicalBitsetsAndStaticLl1PositiveAndNegativeCertificates() {
		ATN atn = buildTwoAltLl1Atn(false);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		assertEquals(TOK_ID, sum.getMaxTokenType());
		assertEquals(1, sum.getRuleCount());
		assertEquals(atn.states.size(), sum.getStateCount());
		assertTrue(sum.getWordStride() >= 1);

		// Canonical INV-1 bit mapping: 1..maxTokenType, EOF -> maxTokenType+1, out-of-range -> -1
		assertEquals(TOK_A, sum.bitForToken(TOK_A));
		assertEquals(TOK_ID + 1, sum.bitForToken(Token.EOF));
		assertEquals(-1, sum.bitForToken(0));
		assertEquals(-1, sum.bitForToken(TOK_ID + 5));

		// Decision state accepts TOK_A and TOK_B, does not reach epsilon
		DecisionState dec = atn.getDecisionState(0);
		assertTrue(sum.stateAcceptsToken(dec.stateNumber, TOK_A));
		assertTrue(sum.stateAcceptsToken(dec.stateNumber, TOK_B));
		assertFalse(sum.stateAcceptsToken(dec.stateNumber, TOK_C));
		assertFalse(sum.stateAcceptsToken(-1, TOK_A));
		assertFalse(sum.stateAcceptsToken(9999, TOK_A));
		assertFalse(sum.stateAcceptsToken(dec.stateNumber, 9999));
		assertFalse(sum.stateReachesEpsilon(dec.stateNumber));
		assertFalse(sum.stateReachesEpsilon(-1));
		assertFalse(sum.stateReachesEpsilon(9999));
		assertTrue(sum.stateReachesEpsilon(atn.ruleToStopState[0].stateNumber));

		// Positive LL(1) certificates for A -> 1, B -> 2; negative certificate for C -> -1; EOF -> 0 (dynamic)
		assertEquals(1, sum.getStaticLl1Alt(0, TOK_A));
		assertEquals(2, sum.getStaticLl1Alt(0, TOK_B));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, sum.getStaticLl1Alt(0, TOK_C));
		assertEquals(0, sum.getStaticLl1Alt(0, Token.EOF));
		assertEquals(0, sum.getStaticLl1Alt(-1, TOK_A));
		assertEquals(0, sum.getStaticLl1Alt(99, TOK_A));
		assertEquals(0, sum.getStaticLl1Alt(0, 9999));

		// Runtime adaptivePredict honors both positive and negative certificates
		Parser pA = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(1, pA.getInterpreter().adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));

		Parser pB = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_B, "b")));
		assertEquals(2, pB.getInterpreter().adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));

		Parser pC = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_C, "c")));
		try {
			pC.getInterpreter().adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException on statically rejected token C");
		}
		catch (NoViableAltException expected) {
			assertEquals(TOK_C, expected.getOffendingToken().getType());
		}

		// clearDFA preserves static summary and re-seeds ll1Dense
		atn.clearDFA();
		assertSame(sum, atn.getStaticSummary());
		Parser pAfterClear = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_B, "b")));
		assertEquals(2, pAfterClear.getInterpreter().adaptivePredict(pAfterClear.getInputStream(), 0, ParserRuleContext.emptyContext()));
	}

	@Test
	public void testNullableDecisionDoesNotRejectFollowTokensAndBitsetHelpersWork() {
		ATN atn = buildTwoAltLl1Atn(true);
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		DecisionState dec = atn.getDecisionState(0);
		assertTrue(sum.stateReachesEpsilon(dec.stateNumber));
		assertEquals(1, sum.getStaticLl1Alt(0, TOK_A));
		// Nullable decision must never emit negative reject certificates
		assertEquals(0, sum.getStaticLl1Alt(0, TOK_C));
		assertEquals(0, sum.getStaticLl1Alt(0, Token.EOF));

		// Bitset utility methods
		long[] bits = new long[sum.getWordStride()];
		assertFalse(sum.hasAnyBit(bits));
		assertTrue(sum.orStateNextInto(dec.stateNumber, bits));
		assertFalse(sum.orStateNextInto(-1, bits));
		assertFalse(sum.orStateNextInto(dec.stateNumber, new long[0]));
		assertTrue(sum.hasAnyBit(bits));
		assertTrue(sum.testBit(bits, TOK_A));
		assertFalse(sum.testBit(bits, TOK_C));
		sum.setBit(bits, TOK_C);
		assertTrue(sum.testBit(bits, TOK_C));
		sum.setBit(bits, 9999);
		assertFalse(sum.testBit(bits, 9999));

		assertEquals(1, sum.ruleFirstSize(0));
		assertEquals(0, sum.ruleFirstSize(-1));
		assertEquals(0, sum.ruleFirstSize(99));
		assertTrue(sum.isRuleFirstSubsetOf(0, bits));
		assertFalse(sum.isRuleFirstSubsetOf(-1, bits));
		assertFalse(sum.isRuleFirstSubsetOf(0, new long[0]));
		sum.clearRuleFirstFrom(0, bits);
		assertFalse(sum.testBit(bits, TOK_A));
		assertTrue(sum.testBit(bits, TOK_C));
		sum.clearRuleFirstFrom(-1, bits);
		sum.clearRuleFirstFrom(0, new long[0]);
	}

	@Test
	public void testStaticPrecedenceLl1SeedingAndMutationInvalidation() {
		// Left-recursive precedence loop: expr -> ID ( {prec>=2}? '+' ID | {prec>=3}? '*' ID )*
		ATN atn = new ATN(ATNType.PARSER, TOK_ID);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		start.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;

		BasicState afterId = new BasicState();
		afterId.ruleIndex = 0;
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.ruleIndex = 0;
		loopEntry.precedenceRuleDecision = true;
		StarBlockStartState starStart = new StarBlockStartState();
		starStart.ruleIndex = 0;
		BlockEndState starEnd = new BlockEndState();
		starEnd.ruleIndex = 0;
		starStart.endState = starEnd;
		StarLoopbackState loopback = new StarLoopbackState();
		loopback.ruleIndex = 0;
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		loopEnd.loopBackState = loopback;
		loopEntry.loopBackState = loopback;

		BasicState altPlus = new BasicState();
		altPlus.ruleIndex = 0;
		BasicState afterPrecPlus = new BasicState();
		afterPrecPlus.ruleIndex = 0;
		BasicState rhsPlus = new BasicState();
		rhsPlus.ruleIndex = 0;
		BasicState altStar = new BasicState();
		altStar.ruleIndex = 0;
		BasicState afterPrecStar = new BasicState();
		afterPrecStar.ruleIndex = 0;
		BasicState rhsStar = new BasicState();
		rhsStar.ruleIndex = 0;

		for (ATNState s : new ATNState[] {
			start, stop, afterId, loopEntry, starStart, starEnd, loopback, loopEnd,
			altPlus, afterPrecPlus, rhsPlus, altStar, afterPrecStar, rhsStar
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(loopEntry);
		atn.defineDecisionState(starStart);

		start.addTransition(new AtomTransition(afterId, TOK_ID));
		afterId.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(starStart)); // alt 1: stay in loop
		loopEntry.addTransition(new EpsilonTransition(loopEnd));   // alt 2: exit loop
		starStart.addTransition(new EpsilonTransition(altPlus));
		starStart.addTransition(new EpsilonTransition(altStar));
		altPlus.addTransition(new PrecedencePredicateTransition(afterPrecPlus, 2));
		afterPrecPlus.addTransition(new AtomTransition(rhsPlus, TOK_PLUS));
		rhsPlus.addTransition(new RuleTransition(start, 0, 3, starEnd));
		altStar.addTransition(new PrecedencePredicateTransition(afterPrecStar, 3));
		afterPrecStar.addTransition(new AtomTransition(rhsStar, TOK_STAR));
		rhsStar.addTransition(new RuleTransition(start, 0, 4, starEnd));
		starEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(stop));
		// Wire RuleStopState caller-follow transition just like ATNDeserializer does for RuleTransitions
		stop.addTransition(new EpsilonTransition(starEnd));

		// Second precedence rule (rule 1): u[p] : ID ( {2 >= p}? '(' )* ; called from caller (rule 2): c : u ';' ;
		// Since '(' is NOT in FOLLOW(u)={';', EOF}, '(' is statically proven ENTER (alt 1) for p <= 2,
		// while ';' is statically proven EXIT (alt 2) for all p.
		RuleStartState uStart = new RuleStartState(); uStart.ruleIndex = 1; uStart.isPrecedenceRule = true;
		RuleStopState uStop = new RuleStopState(); uStop.ruleIndex = 1; uStart.stopState = uStop;
		BasicState uAfterId = new BasicState(); uAfterId.ruleIndex = 1;
		StarLoopEntryState uLoopEntry = new StarLoopEntryState(); uLoopEntry.ruleIndex = 1; uLoopEntry.precedenceRuleDecision = true;
		StarBlockStartState uStarStart = new StarBlockStartState(); uStarStart.ruleIndex = 1;
		BlockEndState uStarEnd = new BlockEndState(); uStarEnd.ruleIndex = 1; uStarStart.endState = uStarEnd;
		StarLoopbackState uLoopback = new StarLoopbackState(); uLoopback.ruleIndex = 1;
		LoopEndState uLoopEnd = new LoopEndState(); uLoopEnd.ruleIndex = 1; uLoopEnd.loopBackState = uLoopback;
		uLoopEntry.loopBackState = uLoopback;
		BasicState uPrec = new BasicState(); uPrec.ruleIndex = 1;
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 2;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 2; cStart.stopState = cStop;
		BasicState cAfterU = new BasicState(); cAfterU.ruleIndex = 2;

		for (ATNState s : new ATNState[] {
			uStart, uStop, uAfterId, uLoopEntry, uStarStart, uStarEnd, uLoopback, uLoopEnd, uPrec,
			cStart, cStop, cAfterU
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { start, uStart, cStart };
		atn.ruleToStopState = new RuleStopState[] { stop, uStop, cStop };
		atn.defineDecisionState(uLoopEntry);
		atn.defineDecisionState(uStarStart);

		uStart.addTransition(new AtomTransition(uAfterId, TOK_ID));
		uAfterId.addTransition(new EpsilonTransition(uLoopEntry));
		uLoopEntry.addTransition(new EpsilonTransition(uStarStart));
		uLoopEntry.addTransition(new EpsilonTransition(uLoopEnd));
		uStarStart.addTransition(new PrecedencePredicateTransition(uPrec, 2));
		uPrec.addTransition(new AtomTransition(uStarEnd, TOK_A));
		uStarEnd.addTransition(new EpsilonTransition(uLoopback));
		uLoopback.addTransition(new EpsilonTransition(uLoopEntry));
		uLoopEnd.addTransition(new EpsilonTransition(uStop));
		cStart.addTransition(new RuleTransition(uStart, 1, 0, cAfterU));
		cAfterU.addTransition(new AtomTransition(cStop, TOK_B));
		uStop.addTransition(new EpsilonTransition(cAfterU));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();

		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		// Recursive rule e: '+' and '*' in FOLLOW(e) are only reachable via PrecedencePredicateTransitions
		// at DEPTH_CALLER, so under P0.1 followUnder[0] does not certify them statically (0 -> dynamic/runtime).
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 2, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 3, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 3, TOK_STAR));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 4, TOK_STAR));
		// Disjoint-FOLLOW rule u: TOK_A is statically proven ENTER (alt 1) for p <= 2; TOK_B is EXIT (alt 2) for all p
		assertEquals(1, sum.getStaticPrecedenceLl1Alt(uLoopEntry.decision, 0, TOK_A));
		assertEquals(1, sum.getStaticPrecedenceLl1Alt(uLoopEntry.decision, 2, TOK_A));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(uLoopEntry.decision, 3, TOK_A));
		assertEquals(2, sum.getStaticPrecedenceLl1Alt(uLoopEntry.decision, 0, TOK_B));
		assertEquals(2, sum.getStaticPrecedenceLl1Alt(uLoopEntry.decision, 3, TOK_B));
		// Boundary / out-of-range guards
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(-1, 0, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, -1, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 999, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 1, 9999));

		// Structural ATN mutation invalidates staticSummary; getStaticSummary rebuilds cleanly
		BasicState extra = new BasicState();
		atn.addState(extra);
		assertNull(atn.staticSummary);
		ATNStaticSummary rebuilt = atn.getStaticSummary();
		assertNotNull(rebuilt);
		atn.removeState(extra);
		assertNull(atn.staticSummary);
		assertNotNull(atn.getStaticSummary());

		// Lexer ATN has no parser static summary
		ATN lexAtn = new ATN(ATNType.LEXER, 10);
		assertNull(lexAtn.getStaticSummary());
	}

	@Test
	public void testLl1OverflowForLargeAlternativeNumbersAndOutOfRangeKeys() {
		ATN atn = buildTwoAltLl1Atn(false);
		// Store and read back an alternative > MAX_LL1_DENSE_ALT (254) via LL1Table view
		int highKey = (0 << 16) + TOK_C;
		assertNull(atn.LL1Table.put(highKey, 300));
		assertEquals(Integer.valueOf(300), atn.LL1Table.get(highKey));
		assertEquals(300, atn.getLl1Overflow(0, TOK_C));
		// Clearing DFA clears overflow too
		atn.clearDFA();
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.getLl1Overflow(0, TOK_C));
		assertEquals(IntervalSet.of(TOK_A, TOK_B), atn.getExpectedTokens(atn.getDecisionState(0).stateNumber, null));
	}

	@Test
	public void testP01CalleeContextDependentAndPrecedencePredicatesNotCertifiedWhileOverApproxPreserved() {
		// Grammar:
		//   s : p | C ;                                   (rule 0, decision 0)
		//   p : {ctxDep}? ID | B ;                        (rule 1: predicated ID + predicate-free B)
		//   q : {prec>=2}? PLUS ;                         (rule 2: callee precedence-only path to PLUS)
		//   s2 : q | {false}? STAR | A ;                  (rule 3, decision 1)
		ATN atn = new ATN(ATNType.PARSER, TOK_ID);
		RuleStartState sStart = new RuleStartState(); sStart.ruleIndex = 0;
		RuleStopState sStop = new RuleStopState(); sStop.ruleIndex = 0; sStart.stopState = sStop;
		BasicBlockStartState sDec = new BasicBlockStartState(); sDec.ruleIndex = 0;
		BlockEndState sEnd = new BlockEndState(); sEnd.ruleIndex = 0; sDec.endState = sEnd;
		BasicState sAlt1 = new BasicState(); sAlt1.ruleIndex = 0;
		BasicState sAlt2 = new BasicState(); sAlt2.ruleIndex = 0;

		RuleStartState pStart = new RuleStartState(); pStart.ruleIndex = 1;
		RuleStopState pStop = new RuleStopState(); pStop.ruleIndex = 1; pStart.stopState = pStop;
		BasicState pAfterPred = new BasicState(); pAfterPred.ruleIndex = 1;

		RuleStartState qStart = new RuleStartState(); qStart.ruleIndex = 2;
		RuleStopState qStop = new RuleStopState(); qStop.ruleIndex = 2; qStart.stopState = qStop;
		BasicState qAfterPrec = new BasicState(); qAfterPrec.ruleIndex = 2;

		RuleStartState s2Start = new RuleStartState(); s2Start.ruleIndex = 3;
		RuleStopState s2Stop = new RuleStopState(); s2Stop.ruleIndex = 3; s2Start.stopState = s2Stop;
		BasicBlockStartState s2Dec = new BasicBlockStartState(); s2Dec.ruleIndex = 3;
		BlockEndState s2End = new BlockEndState(); s2End.ruleIndex = 3; s2Dec.endState = s2End;
		BasicState s2Alt2AfterPred = new BasicState(); s2Alt2AfterPred.ruleIndex = 3;

		for (ATNState st : new ATNState[] {
			sStart, sStop, sDec, sEnd, sAlt1, sAlt2,
			pStart, pStop, pAfterPred,
			qStart, qStop, qAfterPrec,
			s2Start, s2Stop, s2Dec, s2End, s2Alt2AfterPred
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { sStart, pStart, qStart, s2Start };
		atn.ruleToStopState = new RuleStopState[] { sStop, pStop, qStop, s2Stop };
		atn.defineDecisionState(sDec);
		atn.defineDecisionState(s2Dec);

		sStart.addTransition(new EpsilonTransition(sDec));
		sDec.addTransition(new EpsilonTransition(sAlt1));
		sDec.addTransition(new EpsilonTransition(sAlt2));
		sAlt1.addTransition(new RuleTransition(pStart, 1, 0, sEnd));
		sAlt2.addTransition(new AtomTransition(sEnd, TOK_C));
		sEnd.addTransition(new EpsilonTransition(sStop));

		pStart.addTransition(new PredicateTransition(pAfterPred, 1, 0, true));
		pAfterPred.addTransition(new AtomTransition(pStop, TOK_ID));
		pStart.addTransition(new AtomTransition(pStop, TOK_B));

		qStart.addTransition(new PrecedencePredicateTransition(qAfterPrec, 2));
		qAfterPrec.addTransition(new AtomTransition(qStop, TOK_PLUS));

		s2Start.addTransition(new EpsilonTransition(s2Dec));
		s2Dec.addTransition(new RuleTransition(qStart, 2, 0, s2End));
		s2Dec.addTransition(new PredicateTransition(s2Alt2AfterPred, 3, 1, false));
		s2Alt2AfterPred.addTransition(new AtomTransition(s2End, TOK_STAR));
		s2Dec.addTransition(new AtomTransition(s2End, TOK_A));
		s2End.addTransition(new EpsilonTransition(s2Stop));

		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();

		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		// Callee context-dependent predicate ID must NOT be statically certified
		assertEquals(0, sum.getStaticLl1Alt(sDec.decision, TOK_ID));
		// Predicate-free sibling path through same callee (B) and sibling alt (C) stay certified
		assertEquals(1, sum.getStaticLl1Alt(sDec.decision, TOK_B));
		assertEquals(2, sum.getStaticLl1Alt(sDec.decision, TOK_C));
		// Callee precedence predicate (PLUS) and depth-0 semantic predicate (STAR) stay uncertified
		assertEquals(0, sum.getStaticLl1Alt(s2Dec.decision, TOK_PLUS));
		assertEquals(0, sum.getStaticLl1Alt(s2Dec.decision, TOK_STAR));
		assertEquals(3, sum.getStaticLl1Alt(s2Dec.decision, TOK_A));

		// On a fresh ATN (before any execATN learning), tryFastLl1 does not return alt 1 for ID
		Parser pId = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_ID, "x")));
		assertEquals(0, pId.getInterpreter().tryFastLl1(pId.getInputStream(), sDec.decision));
		// Over-approximation stateAcceptsToken and DefaultErrorStrategy.sync preserve ID as expected
		assertTrue(sum.stateAcceptsToken(sDec.stateNumber, TOK_ID));
		pId.setState(sDec.stateNumber);
		assertTrue(pId.isExpectedToken(TOK_ID));
		org.antlr.v4.runtime.DefaultErrorStrategy strategy = new org.antlr.v4.runtime.DefaultErrorStrategy();
		final int[] errors = new int[1];
		pId.removeErrorListeners();
		pId.addErrorListener(new org.antlr.v4.runtime.BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(org.antlr.v4.runtime.Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  org.antlr.v4.runtime.RecognitionException e) {
				errors[0]++;
			}
		});
		strategy.sync(pId);
		assertEquals("Over-approx predicated token must not trigger syncRecover", 0, errors[0]);
	}

	@Test
	public void testP011StaticRejectAttachesExpectedTokensWithoutChangingDefaultErrorMessage() {
		ATN atn = buildTwoAltLl1Atn(false);
		// Trigger one slow prediction on A so static LL(1) seeds (including C -> 0xFF) publish
		Parser warm = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(1, warm.getInterpreter().adaptivePredict(warm.getInputStream(), 0, ParserRuleContext.emptyContext()));
		// Clear s0 while keeping ll1Table seeded to exercise the s0 == null 0xFF throw path
		atn.decisionToDFA[0].clear();
		assertNull(atn.decisionToDFA[0].s0.get());

		Parser pC = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_C, "c")));
		final java.util.List<String> msgs = new java.util.ArrayList<String>();
		pC.removeErrorListeners();
		pC.addErrorListener(new org.antlr.v4.runtime.BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(org.antlr.v4.runtime.Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  org.antlr.v4.runtime.RecognitionException e) {
				msgs.add(msg);
			}
		});
		try {
			pC.getInterpreter().adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException for statically rejected token C");
		}
		catch (NoViableAltException ex) {
			IntervalSet staticExpected = ex.getStaticExpectedTokens();
			assertNotNull(staticExpected);
			assertEquals(IntervalSet.of(TOK_A, TOK_B), staticExpected);
			assertTrue(staticExpected.isReadonly());
			new org.antlr.v4.runtime.DefaultErrorStrategy().reportError(pC, ex);
			assertEquals(1, msgs.size());
			assertEquals("no viable alternative at input 'c'", msgs.get(0));
		}

		// When staticSummary is missing on a 0xFF throw, accessor returns empty set (not null / NPE)
		ATNStaticSummary savedSummary = atn.staticSummary;
		atn.staticSummary = null;
		try {
			pC.getInterpreter().adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException with null staticSummary");
		}
		catch (NoViableAltException ex) {
			IntervalSet empty = ex.getStaticExpectedTokens();
			assertNotNull(empty);
			assertTrue(empty.isNil());
		}
		finally {
			atn.staticSummary = savedSummary;
		}

		// Dynamic (non-static) NoViableAltException has null staticExpectedTokens
		Parser pDyn = newStubParser(atn, Collections.<Token>singletonList(new CommonToken(TOK_C, "c")));
		pDyn.getInterpreter().optimize_ll1 = false;
		pDyn.getInputStream().LA(1);
		try {
			pDyn.getInterpreter().adaptivePredict(pDyn.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected dynamic NoViableAltException");
		}
		catch (NoViableAltException ex) {
			assertNull(ex.getStaticExpectedTokens());
		}

		// getStateNextTokens bounds and empty-state checks
		assertTrue(savedSummary.getStateNextTokens(-1).isNil());
		assertTrue(savedSummary.getStateNextTokens(9999).isNil());
		assertTrue(savedSummary.getStateNextTokens(atn.ruleToStopState[0].stateNumber).isNil());
	}

	/**
	 * Runs a one-directional golden comparison between full
	 * {@code adaptivePredict(optimize_ll1 = false)} and statically-seeded
	 * {@code adaptivePredict(optimize_ll1 = true)} across every token in
	 * {@code probeTokens} (including {@link Token#EOF}).
	 */
	private static void assertLl1MatchesFullAdaptivePredict(final ATN atn,
															final int decision,
															final int[] probeTokens,
															final boolean predValue)
	{
		ATNStaticSummary sum = atn.getStaticSummary();
		assertNotNull(sum);
		atn.ensureStaticLl1Seeded();
		assertEquals("P1.4 must not change ll1Stride (no EOF column)", atn.maxTokenType + 1, atn.ll1Table.stride);
		assertEquals("EOF must never be statically certified", 0, sum.getStaticLl1Alt(decision, Token.EOF));

		for (int tok : probeTokens) {
			List<Token> toks = tok == Token.EOF
				? Collections.<Token>emptyList()
				: Collections.<Token>singletonList(new CommonToken(tok, "t" + tok));

			Parser pFull = newPredStubParser(atn, toks, predValue);
			pFull.getInterpreter().optimize_ll1 = false;
			pFull.getInputStream().LA(1);
			int fullOutcome;
			try {
				fullOutcome = pFull.getInterpreter().adaptivePredict(pFull.getInputStream(), decision, ParserRuleContext.emptyContext());
			}
			catch (NoViableAltException e) {
				fullOutcome = -1;
			}

			Parser pFast = newPredStubParser(atn, toks, predValue);
			pFast.getInterpreter().optimize_ll1 = true;
			pFast.getInputStream().LA(1);
			int fastOutcome;
			try {
				fastOutcome = pFast.getInterpreter().adaptivePredict(pFast.getInputStream(), decision, ParserRuleContext.emptyContext());
			}
			catch (NoViableAltException e) {
				fastOutcome = -1;
			}

			assertEquals("LL(1)-seeded adaptivePredict must match full adaptivePredict on decision="
				+ decision + " tok=" + tok, fullOutcome, fastOutcome);

			if (tok != Token.EOF && sum.getStaticLl1Alt(decision, tok) == ATNStaticSummary.LL1_NO_VIABLE_ALT) {
				assertEquals("Static 0xFF cell must only be emitted when full adaptivePredict throws NoViableAltException (tok="
					+ tok + ")", -1, fullOutcome);
			}
		}
	}

	private static Parser newPredStubParser(final ATN atn, List<Token> tokens, final boolean predValue) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		Parser p = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "PLUS", "STAR", "ID" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "r2" }; }
			@Override public String getGrammarFileName() { return "P14Golden.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext ctx, int ruleIndex, int predIndex) { return predValue; }
		};
		p.removeErrorListeners();
		p.setInterpreter(new ParserATNSimulator(p, atn));
		return p;
	}

	private static void finalizeAtn(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();
	}

	@Test
	public void testP14GoldenComparisonAgainstFullAdaptivePredictAcrossAllNullablePredicateAndPrecedenceShapes() {
		final int[] probe = new int[] { TOK_A, TOK_B, TOK_C, TOK_PLUS, Token.EOF };

		// 1. Start-rule nullable: r : A | ;
		//    On C outside FIRST/FOLLOW, full adaptivePredict returns alt 2 via handleNoViableAlt (outerCount > 0),
		//    so 0xFF MUST NOT be emitted (cell stays 0).
		ATN startNullable = buildTwoAltLl1Atn(true);
		assertEquals(0, startNullable.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(startNullable, 0, probe, true);

		// 2. Intra-rule nullable subrule: s : ( A | ) B ;
		//    Does NOT reach RuleStopState (anyNullable == false); on C, full adaptivePredict throws NoViableAltException,
		//    so 0xFF IS emitted and agrees with full adaptivePredict.
		ATN intraNullable = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState iStart = new RuleStartState(); iStart.ruleIndex = 0;
		RuleStopState iStop = new RuleStopState(); iStop.ruleIndex = 0; iStart.stopState = iStop;
		BasicBlockStartState iDec = new BasicBlockStartState(); iDec.ruleIndex = 0;
		BlockEndState iEnd = new BlockEndState(); iEnd.ruleIndex = 0; iDec.endState = iEnd;
		BasicState iAlt1 = new BasicState(); iAlt1.ruleIndex = 0;
		BasicState iAlt2 = new BasicState(); iAlt2.ruleIndex = 0;
		BasicState iAfter = new BasicState(); iAfter.ruleIndex = 0;
		for (ATNState st : new ATNState[] { iStart, iStop, iDec, iEnd, iAlt1, iAlt2, iAfter }) intraNullable.addState(st);
		intraNullable.ruleToStartState = new RuleStartState[] { iStart };
		intraNullable.ruleToStopState = new RuleStopState[] { iStop };
		intraNullable.defineDecisionState(iDec);
		iStart.addTransition(new EpsilonTransition(iDec));
		iDec.addTransition(new EpsilonTransition(iAlt1));
		iDec.addTransition(new EpsilonTransition(iAlt2));
		iAlt1.addTransition(new AtomTransition(iEnd, TOK_A));
		iAlt2.addTransition(new EpsilonTransition(iEnd));
		iEnd.addTransition(new EpsilonTransition(iAfter));
		iAfter.addTransition(new AtomTransition(iStop, TOK_B));
		finalizeAtn(intraNullable);
		assertEquals(1, intraNullable.getStaticSummary().getStaticLl1Alt(0, TOK_A));
		assertEquals(2, intraNullable.getStaticSummary().getStaticLl1Alt(0, TOK_B));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, intraNullable.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(intraNullable, 0, probe, true);

		// 3. Called nullable rule: s : r B ; r : A | ;
		//    On C at r's decision, full adaptivePredict returns alt 2 via handleNoViableAlt, so cell stays 0 (never 0xFF).
		ATN calledNullable = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState cSStart = new RuleStartState(); cSStart.ruleIndex = 0;
		RuleStopState cSStop = new RuleStopState(); cSStop.ruleIndex = 0; cSStart.stopState = cSStop;
		BasicState cSAfter = new BasicState(); cSAfter.ruleIndex = 0;
		RuleStartState cRStart = new RuleStartState(); cRStart.ruleIndex = 1;
		RuleStopState cRStop = new RuleStopState(); cRStop.ruleIndex = 1; cRStart.stopState = cRStop;
		BasicBlockStartState cRDec = new BasicBlockStartState(); cRDec.ruleIndex = 1;
		BlockEndState cREnd = new BlockEndState(); cREnd.ruleIndex = 1; cRDec.endState = cREnd;
		BasicState cRAlt1 = new BasicState(); cRAlt1.ruleIndex = 1;
		BasicState cRAlt2 = new BasicState(); cRAlt2.ruleIndex = 1;
		for (ATNState st : new ATNState[] { cSStart, cSStop, cSAfter, cRStart, cRStop, cRDec, cREnd, cRAlt1, cRAlt2 }) {
			calledNullable.addState(st);
		}
		calledNullable.ruleToStartState = new RuleStartState[] { cSStart, cRStart };
		calledNullable.ruleToStopState = new RuleStopState[] { cSStop, cRStop };
		calledNullable.defineDecisionState(cRDec);
		cSStart.addTransition(new RuleTransition(cRStart, 1, 0, cSAfter));
		cSAfter.addTransition(new AtomTransition(cSStop, TOK_B));
		cRStart.addTransition(new EpsilonTransition(cRDec));
		cRDec.addTransition(new EpsilonTransition(cRAlt1));
		cRDec.addTransition(new EpsilonTransition(cRAlt2));
		cRAlt1.addTransition(new AtomTransition(cREnd, TOK_A));
		cRAlt2.addTransition(new EpsilonTransition(cREnd));
		cREnd.addTransition(new EpsilonTransition(cRStop));
		cRStop.addTransition(new EpsilonTransition(cSAfter));
		finalizeAtn(calledNullable);
		assertEquals(1, calledNullable.getStaticSummary().getStaticLl1Alt(0, TOK_A));
		assertEquals(2, calledNullable.getStaticSummary().getStaticLl1Alt(0, TOK_B));
		assertEquals(0, calledNullable.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(calledNullable, 0, probe, true);

		// 4. Star loop followed by mandatory B (s : A* B ;) vs end-of-rule star loop (s : A* ;)
		ATN starThenB = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState sbStart = new RuleStartState(); sbStart.ruleIndex = 0;
		RuleStopState sbStop = new RuleStopState(); sbStop.ruleIndex = 0; sbStart.stopState = sbStop;
		StarLoopEntryState sbEntry = new StarLoopEntryState(); sbEntry.ruleIndex = 0;
		StarBlockStartState sbBody = new StarBlockStartState(); sbBody.ruleIndex = 0;
		BlockEndState sbBlkEnd = new BlockEndState(); sbBlkEnd.ruleIndex = 0; sbBody.endState = sbBlkEnd;
		StarLoopbackState sbBack = new StarLoopbackState(); sbBack.ruleIndex = 0;
		LoopEndState sbExit = new LoopEndState(); sbExit.ruleIndex = 0; sbEntry.loopBackState = sbBack; sbExit.loopBackState = sbBack;
		BasicState sbAfter = new BasicState(); sbAfter.ruleIndex = 0;
		for (ATNState st : new ATNState[] { sbStart, sbStop, sbEntry, sbBody, sbBlkEnd, sbBack, sbExit, sbAfter }) {
			starThenB.addState(st);
		}
		starThenB.ruleToStartState = new RuleStartState[] { sbStart };
		starThenB.ruleToStopState = new RuleStopState[] { sbStop };
		starThenB.defineDecisionState(sbEntry);
		sbStart.addTransition(new EpsilonTransition(sbEntry));
		sbEntry.addTransition(new EpsilonTransition(sbBody));
		sbEntry.addTransition(new EpsilonTransition(sbExit));
		sbBody.addTransition(new AtomTransition(sbBlkEnd, TOK_A));
		sbBlkEnd.addTransition(new EpsilonTransition(sbBack));
		sbBack.addTransition(new EpsilonTransition(sbEntry));
		sbExit.addTransition(new EpsilonTransition(sbAfter));
		sbAfter.addTransition(new AtomTransition(sbStop, TOK_B));
		finalizeAtn(starThenB);
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, starThenB.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(starThenB, 0, probe, true);

		ATN starEndOfRule = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState seStart = new RuleStartState(); seStart.ruleIndex = 0;
		RuleStopState seStop = new RuleStopState(); seStop.ruleIndex = 0; seStart.stopState = seStop;
		StarLoopEntryState seEntry = new StarLoopEntryState(); seEntry.ruleIndex = 0;
		StarBlockStartState seBody = new StarBlockStartState(); seBody.ruleIndex = 0;
		BlockEndState seBlkEnd = new BlockEndState(); seBlkEnd.ruleIndex = 0; seBody.endState = seBlkEnd;
		StarLoopbackState seBack = new StarLoopbackState(); seBack.ruleIndex = 0;
		LoopEndState seExit = new LoopEndState(); seExit.ruleIndex = 0; seEntry.loopBackState = seBack; seExit.loopBackState = seBack;
		for (ATNState st : new ATNState[] { seStart, seStop, seEntry, seBody, seBlkEnd, seBack, seExit }) {
			starEndOfRule.addState(st);
		}
		starEndOfRule.ruleToStartState = new RuleStartState[] { seStart };
		starEndOfRule.ruleToStopState = new RuleStopState[] { seStop };
		starEndOfRule.defineDecisionState(seEntry);
		seStart.addTransition(new EpsilonTransition(seEntry));
		seEntry.addTransition(new EpsilonTransition(seBody));
		seEntry.addTransition(new EpsilonTransition(seExit));
		seBody.addTransition(new AtomTransition(seBlkEnd, TOK_A));
		seBlkEnd.addTransition(new EpsilonTransition(seBack));
		seBack.addTransition(new EpsilonTransition(seEntry));
		seExit.addTransition(new EpsilonTransition(seStop));
		finalizeAtn(starEndOfRule);
		assertEquals(0, starEndOfRule.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(starEndOfRule, 0, probe, true);

		// 5. Predicate-guarded nullable alternatives:
		//    5a. Rule-level: s : {false}? A | ; -> cell stays 0 on A, B, C (no 0xFF).
		ATN predRuleNullable = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState prStart = new RuleStartState(); prStart.ruleIndex = 0;
		RuleStopState prStop = new RuleStopState(); prStop.ruleIndex = 0; prStart.stopState = prStop;
		BasicBlockStartState prDec = new BasicBlockStartState(); prDec.ruleIndex = 0;
		BlockEndState prEnd = new BlockEndState(); prEnd.ruleIndex = 0; prDec.endState = prEnd;
		BasicState prAlt1 = new BasicState(); prAlt1.ruleIndex = 0;
		BasicState prAlt1After = new BasicState(); prAlt1After.ruleIndex = 0;
		BasicState prAlt2 = new BasicState(); prAlt2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { prStart, prStop, prDec, prEnd, prAlt1, prAlt1After, prAlt2 }) predRuleNullable.addState(st);
		predRuleNullable.ruleToStartState = new RuleStartState[] { prStart };
		predRuleNullable.ruleToStopState = new RuleStopState[] { prStop };
		predRuleNullable.defineDecisionState(prDec);
		prStart.addTransition(new EpsilonTransition(prDec));
		prDec.addTransition(new EpsilonTransition(prAlt1));
		prDec.addTransition(new EpsilonTransition(prAlt2));
		prAlt1.addTransition(new PredicateTransition(prAlt1After, 0, 0, false));
		prAlt1After.addTransition(new AtomTransition(prEnd, TOK_A));
		prAlt2.addTransition(new EpsilonTransition(prEnd));
		prEnd.addTransition(new EpsilonTransition(prStop));
		finalizeAtn(predRuleNullable);
		assertEquals(0, predRuleNullable.getStaticSummary().getStaticLl1Alt(0, TOK_A));
		assertEquals(0, predRuleNullable.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(predRuleNullable, 0, probe, false);

		//    5b. Intra-rule: s : ({false}? A | ) B ;
		//        A is in over-approx -> cell stays 0 even when predicate fails; B -> alt 2; C -> 0xFF!
		ATN predIntraOne = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState poStart = new RuleStartState(); poStart.ruleIndex = 0;
		RuleStopState poStop = new RuleStopState(); poStop.ruleIndex = 0; poStart.stopState = poStop;
		BasicBlockStartState poDec = new BasicBlockStartState(); poDec.ruleIndex = 0;
		BlockEndState poEnd = new BlockEndState(); poEnd.ruleIndex = 0; poDec.endState = poEnd;
		BasicState poAlt1 = new BasicState(); poAlt1.ruleIndex = 0;
		BasicState poAlt1After = new BasicState(); poAlt1After.ruleIndex = 0;
		BasicState poAlt2 = new BasicState(); poAlt2.ruleIndex = 0;
		BasicState poAfter = new BasicState(); poAfter.ruleIndex = 0;
		for (ATNState st : new ATNState[] { poStart, poStop, poDec, poEnd, poAlt1, poAlt1After, poAlt2, poAfter }) {
			predIntraOne.addState(st);
		}
		predIntraOne.ruleToStartState = new RuleStartState[] { poStart };
		predIntraOne.ruleToStopState = new RuleStopState[] { poStop };
		predIntraOne.defineDecisionState(poDec);
		poStart.addTransition(new EpsilonTransition(poDec));
		poDec.addTransition(new EpsilonTransition(poAlt1));
		poDec.addTransition(new EpsilonTransition(poAlt2));
		poAlt1.addTransition(new PredicateTransition(poAlt1After, 0, 0, false));
		poAlt1After.addTransition(new AtomTransition(poEnd, TOK_A));
		poAlt2.addTransition(new EpsilonTransition(poEnd));
		poEnd.addTransition(new EpsilonTransition(poAfter));
		poAfter.addTransition(new AtomTransition(poStop, TOK_B));
		finalizeAtn(predIntraOne);
		assertEquals("Over-approx contains predicated A, so cell must stay 0 (not 0xFF)", 0, predIntraOne.getStaticSummary().getStaticLl1Alt(0, TOK_A));
		assertEquals(2, predIntraOne.getStaticSummary().getStaticLl1Alt(0, TOK_B));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, predIntraOne.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(predIntraOne, 0, probe, false);

		//    5c. Intra-rule: s : ({false}? A | {false}? ) B ;
		//        Both A and B are in over-approx -> cells stay 0; C is outside over-approx -> 0xFF!
		ATN predIntraBoth = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState piStart = new RuleStartState(); piStart.ruleIndex = 0;
		RuleStopState piStop = new RuleStopState(); piStop.ruleIndex = 0; piStart.stopState = piStop;
		BasicBlockStartState piDec = new BasicBlockStartState(); piDec.ruleIndex = 0;
		BlockEndState piEnd = new BlockEndState(); piEnd.ruleIndex = 0; piDec.endState = piEnd;
		BasicState piAlt1 = new BasicState(); piAlt1.ruleIndex = 0;
		BasicState piAlt1After = new BasicState(); piAlt1After.ruleIndex = 0;
		BasicState piAlt2 = new BasicState(); piAlt2.ruleIndex = 0;
		BasicState piAfter = new BasicState(); piAfter.ruleIndex = 0;
		for (ATNState st : new ATNState[] { piStart, piStop, piDec, piEnd, piAlt1, piAlt1After, piAlt2, piAfter }) {
			predIntraBoth.addState(st);
		}
		predIntraBoth.ruleToStartState = new RuleStartState[] { piStart };
		predIntraBoth.ruleToStopState = new RuleStopState[] { piStop };
		predIntraBoth.defineDecisionState(piDec);
		piStart.addTransition(new EpsilonTransition(piDec));
		piDec.addTransition(new EpsilonTransition(piAlt1));
		piDec.addTransition(new EpsilonTransition(piAlt2));
		piAlt1.addTransition(new PredicateTransition(piAlt1After, 0, 0, false));
		piAlt1After.addTransition(new AtomTransition(piEnd, TOK_A));
		piAlt2.addTransition(new PredicateTransition(piEnd, 0, 1, false));
		piEnd.addTransition(new EpsilonTransition(piAfter));
		piAfter.addTransition(new AtomTransition(piStop, TOK_B));
		finalizeAtn(predIntraBoth);
		assertEquals("Over-approx contains predicated A, so cell must stay 0 (not 0xFF)", 0, predIntraBoth.getStaticSummary().getStaticLl1Alt(0, TOK_A));
		assertEquals("Over-approx contains predicated FOLLOW B, so cell must stay 0 (not 0xFF)", 0, predIntraBoth.getStaticSummary().getStaticLl1Alt(0, TOK_B));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, predIntraBoth.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(predIntraBoth, 0, probe, false);

		// 6. Precedence rule: never emits 0xFF on either ll1SeedTemplate or any precedence row
		ATN precAtn = new ATN(ATNType.PARSER, TOK_ID);
		RuleStartState eStart = new RuleStartState(); eStart.ruleIndex = 0; eStart.isPrecedenceRule = true;
		RuleStopState eStop = new RuleStopState(); eStop.ruleIndex = 0; eStart.stopState = eStop;
		BasicState eAfterId = new BasicState(); eAfterId.ruleIndex = 0;
		StarLoopEntryState eLoop = new StarLoopEntryState(); eLoop.ruleIndex = 0; eLoop.precedenceRuleDecision = true;
		StarBlockStartState eStar = new StarBlockStartState(); eStar.ruleIndex = 0;
		BlockEndState eStarEnd = new BlockEndState(); eStarEnd.ruleIndex = 0; eStar.endState = eStarEnd;
		StarLoopbackState eBack = new StarLoopbackState(); eBack.ruleIndex = 0;
		LoopEndState eExit = new LoopEndState(); eExit.ruleIndex = 0; eLoop.loopBackState = eBack; eExit.loopBackState = eBack;
		BasicState ePlusPrec = new BasicState(); ePlusPrec.ruleIndex = 0;
		BasicState ePlusRhs = new BasicState(); ePlusRhs.ruleIndex = 0;
		for (ATNState st : new ATNState[] { eStart, eStop, eAfterId, eLoop, eStar, eStarEnd, eBack, eExit, ePlusPrec, ePlusRhs }) {
			precAtn.addState(st);
		}
		precAtn.ruleToStartState = new RuleStartState[] { eStart };
		precAtn.ruleToStopState = new RuleStopState[] { eStop };
		precAtn.defineDecisionState(eLoop);
		eStart.addTransition(new AtomTransition(eAfterId, TOK_ID));
		eAfterId.addTransition(new EpsilonTransition(eLoop));
		eLoop.addTransition(new EpsilonTransition(eStar));
		eLoop.addTransition(new EpsilonTransition(eExit));
		eStar.addTransition(new PrecedencePredicateTransition(ePlusPrec, 2));
		ePlusPrec.addTransition(new AtomTransition(ePlusRhs, TOK_PLUS));
		ePlusRhs.addTransition(new RuleTransition(eStart, 0, 3, eStarEnd));
		eStarEnd.addTransition(new EpsilonTransition(eBack));
		eBack.addTransition(new EpsilonTransition(eLoop));
		eExit.addTransition(new EpsilonTransition(eStop));
		eStop.addTransition(new EpsilonTransition(eStarEnd));
		finalizeAtn(precAtn);
		for (int tok = 1; tok <= TOK_ID; tok++) {
			assertTrue(precAtn.getStaticSummary().getStaticLl1Alt(0, tok) != ATNStaticSummary.LL1_NO_VIABLE_ALT);
			for (int p = 0; p <= 4; p++) {
				assertTrue(precAtn.getStaticSummary().getStaticPrecedenceLl1Alt(0, p, tok) != ATNStaticSummary.LL1_NO_VIABLE_ALT);
			}
		}
		assertLl1MatchesFullAdaptivePredict(precAtn, 0, probe, true);

		// 7. Multi-alt decision inside a nullable subrule vs caller: s : r PLUS ; r : (A | B)? ;
		//    Outer optional decision (dec 0) reaches RuleStopState(r) -> no 0xFF on C.
		//    Inner decision (dec 1: A | B) does NOT reach RuleStopState(r) -> 0xFF on C and PLUS, matching golden!
		ATN nestedAtn = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState nSStart = new RuleStartState(); nSStart.ruleIndex = 0;
		RuleStopState nSStop = new RuleStopState(); nSStop.ruleIndex = 0; nSStart.stopState = nSStop;
		BasicState nSAfter = new BasicState(); nSAfter.ruleIndex = 0;
		RuleStartState nRStart = new RuleStartState(); nRStart.ruleIndex = 1;
		RuleStopState nRStop = new RuleStopState(); nRStop.ruleIndex = 1; nRStart.stopState = nRStop;
		BasicBlockStartState nOptDec = new BasicBlockStartState(); nOptDec.ruleIndex = 1;
		BlockEndState nOptEnd = new BlockEndState(); nOptEnd.ruleIndex = 1; nOptDec.endState = nOptEnd;
		BasicBlockStartState nInnerDec = new BasicBlockStartState(); nInnerDec.ruleIndex = 1;
		BlockEndState nInnerEnd = new BlockEndState(); nInnerEnd.ruleIndex = 1; nInnerDec.endState = nInnerEnd;
		BasicState nAltA = new BasicState(); nAltA.ruleIndex = 1;
		BasicState nAltB = new BasicState(); nAltB.ruleIndex = 1;
		BasicState nOptSkip = new BasicState(); nOptSkip.ruleIndex = 1;
		for (ATNState st : new ATNState[] {
			nSStart, nSStop, nSAfter, nRStart, nRStop, nOptDec, nOptEnd, nInnerDec, nInnerEnd, nAltA, nAltB, nOptSkip
		}) {
			nestedAtn.addState(st);
		}
		nestedAtn.ruleToStartState = new RuleStartState[] { nSStart, nRStart };
		nestedAtn.ruleToStopState = new RuleStopState[] { nSStop, nRStop };
		nestedAtn.defineDecisionState(nOptDec);   // decision 0
		nestedAtn.defineDecisionState(nInnerDec); // decision 1
		nSStart.addTransition(new RuleTransition(nRStart, 1, 0, nSAfter));
		nSAfter.addTransition(new AtomTransition(nSStop, TOK_PLUS));
		nRStart.addTransition(new EpsilonTransition(nOptDec));
		nOptDec.addTransition(new EpsilonTransition(nInnerDec));
		nOptDec.addTransition(new EpsilonTransition(nOptSkip));
		nInnerDec.addTransition(new EpsilonTransition(nAltA));
		nInnerDec.addTransition(new EpsilonTransition(nAltB));
		nAltA.addTransition(new AtomTransition(nInnerEnd, TOK_A));
		nAltB.addTransition(new AtomTransition(nInnerEnd, TOK_B));
		nInnerEnd.addTransition(new EpsilonTransition(nOptEnd));
		nOptSkip.addTransition(new EpsilonTransition(nOptEnd));
		nOptEnd.addTransition(new EpsilonTransition(nRStop));
		nRStop.addTransition(new EpsilonTransition(nSAfter));
		finalizeAtn(nestedAtn);
		assertEquals(0, nestedAtn.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, nestedAtn.getStaticSummary().getStaticLl1Alt(1, TOK_C));
		assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, nestedAtn.getStaticSummary().getStaticLl1Alt(1, TOK_PLUS));
		assertLl1MatchesFullAdaptivePredict(nestedAtn, 0, probe, true);
		assertLl1MatchesFullAdaptivePredict(nestedAtn, 1, probe, true);

		// 8. Degenerate 1-alt decision (nAlts == 1): s0 accepts alt 1 immediately without throwing -> NO 0xFF!
		ATN oneAltAtn = new ATN(ATNType.PARSER, TOK_PLUS);
		RuleStartState oStart = new RuleStartState(); oStart.ruleIndex = 0;
		RuleStopState oStop = new RuleStopState(); oStop.ruleIndex = 0; oStart.stopState = oStop;
		BasicBlockStartState oDec = new BasicBlockStartState(); oDec.ruleIndex = 0;
		BlockEndState oEnd = new BlockEndState(); oEnd.ruleIndex = 0; oDec.endState = oEnd;
		BasicState oAlt1 = new BasicState(); oAlt1.ruleIndex = 0;
		for (ATNState st : new ATNState[] { oStart, oStop, oDec, oEnd, oAlt1 }) oneAltAtn.addState(st);
		oneAltAtn.ruleToStartState = new RuleStartState[] { oStart };
		oneAltAtn.ruleToStopState = new RuleStopState[] { oStop };
		oneAltAtn.defineDecisionState(oDec);
		oStart.addTransition(new EpsilonTransition(oDec));
		oDec.addTransition(new EpsilonTransition(oAlt1));
		oAlt1.addTransition(new AtomTransition(oEnd, TOK_A));
		oEnd.addTransition(new EpsilonTransition(oStop));
		finalizeAtn(oneAltAtn);
		assertEquals("1-alt decision accepts alt 1 in s0 without throwing, so must NOT emit 0xFF",
			0, oneAltAtn.getStaticSummary().getStaticLl1Alt(0, TOK_C));
		assertLl1MatchesFullAdaptivePredict(oneAltAtn, 0, probe, true);
	}

	@Test
	public void testATNStaticSummaryHighTokenEofCacheHitsAndSubclassStaticReject() {
		// 1. High-token grammar (maxTokenType = 70 -> wordStride >= 2) + explicit EOF transition
		ATN highAtn = new ATN(ATNType.PARSER, 70);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState altHigh = new BasicState(); altHigh.ruleIndex = 0;
		BasicState altEof = new BasicState(); altEof.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, altHigh, altEof }) highAtn.addState(st);
		highAtn.ruleToStartState = new RuleStartState[] { start };
		highAtn.ruleToStopState = new RuleStopState[] { stop };
		highAtn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(altHigh));
		dec.addTransition(new EpsilonTransition(altEof));
		altHigh.addTransition(new AtomTransition(end, 68));
		altEof.addTransition(new AtomTransition(end, Token.EOF));
		end.addTransition(new EpsilonTransition(stop));
		finalizeAtn(highAtn);

		ATNStaticSummary sum = highAtn.getStaticSummary();
		assertNotNull(sum);
		IntervalSet expected = sum.getStateNextTokens(dec.stateNumber);
		assertTrue("Must contain high token 68 across wordStride > 1", expected.contains(68));
		assertTrue("Must contain Token.EOF when decision accepts explicit EOF", expected.contains(Token.EOF));

		// 2. mergeLl1TemplateCopy mismatched stride/length returns an unmodified COW clone
		byte[] mismatched = new byte[] { 7 };
		byte[] mergedMismatch = sum.mergeLl1TemplateCopy(mismatched, 1);
		assertEquals(1, mergedMismatch.length);
		assertEquals(7, mergedMismatch[0]);

		// 3. Repeated getNoPredClosure & getSllEmptyReturn hit cached entries (both cacheable and uncacheable)
		assertNotNull(sum.getNoPredClosure(start));
		assertNotNull(sum.getNoPredClosure(start));
		assertNull(sum.getNoPredClosure(altHigh)); // pure leaf -> uncacheable sentinel
		assertNull(sum.getNoPredClosure(altHigh)); // cached sentinel hit
		assertNull(sum.getSllEmptyReturn(stop));   // no caller follow -> uncacheable sentinel
		assertNull(sum.getSllEmptyReturn(stop));   // cached sentinel hit

		// 4. Subclassed ParserATNSimulator (isBaseSimulator == false) hitting 0xFF invokes overridable noViableAlt()
		ATN twoAlt = buildTwoAltLl1Atn(false);
		twoAlt.ensureStaticLl1Seeded();
		Parser pSub = newStubParser(twoAlt, Collections.<Token>singletonList(new CommonToken(TOK_C, "c")));
		final boolean[] customNoViableCalled = new boolean[1];
		ParserATNSimulator subSim = new ParserATNSimulator(pSub, twoAlt) {
			@Override
			protected NoViableAltException noViableAlt(org.antlr.v4.runtime.TokenStream input,
													   ParserRuleContext outerContext,
													   ATNConfigSet configs, int startIndex) {
				customNoViableCalled[0] = true;
				return super.noViableAlt(input, outerContext, configs, startIndex);
			}
		};
		pSub.setInterpreter(subSim);
		pSub.getInputStream().LA(1);
		try {
			subSim.adaptivePredict(pSub.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException from subclassed simulator on static reject 0xFF");
		}
		catch (NoViableAltException expectedEx) {
			assertTrue("Subclassed simulator must route 0xFF static reject through overridable noViableAlt()",
				customNoViableCalled[0]);
		}
	}

	@Test
	public void testATNStaticSummaryAll3a0AndHighImpact6acBranches() {
		// 1. High-token grammar (maxTokenType = 70 -> wordStride == 2) with empty-accepting state,
		//    high-only state, empty rule FIRST, and valid rule FIRST -> hits L408, L413, L436, L499, L507, L513, L517, L526, L531!
		ATN hi = new ATN(ATNType.PARSER, 70);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		BasicState hiOnly = new BasicState(); hiOnly.ruleIndex = 0;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1; // epsilon-only rule (empty FIRST)
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1Start.stopState = r1Stop;
		for (ATNState st : new ATNState[] { r0Start, r0Stop, hiOnly, r1Start, r1Stop }) {
			hi.addState(st);
		}
		hi.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		hi.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0Start.addTransition(new EpsilonTransition(hiOnly));
		hiOnly.addTransition(new AtomTransition(r0Stop, 68));
		r1Start.addTransition(new EpsilonTransition(r1Stop));
		finalizeAtn(hi);

		ATNStaticSummary hiSum = hi.getStaticSummary();
		assertNotNull(hiSum);
		assertEquals(2, hiSum.getWordStride());
		assertTrue(hiSum.getStateNextTokens(hiOnly.stateNumber).contains(68)); // word 0 == 0, word 1 != 0 -> L436 true!
		assertTrue(hiSum.getStateNextTokens(r1Start.stateNumber).isNil());      // word 0 == 0, word 1 == 0 -> L436 false!
		long[] shortBits = new long[1];
		long[] fullBits = new long[2];
		assertFalse(hiSum.orStateNextInto(-1, fullBits));
		assertFalse(hiSum.orStateNextInto(999, fullBits));
		assertFalse(hiSum.orStateNextInto(hiOnly.stateNumber, shortBits));
		assertTrue(hiSum.orStateNextInto(hiOnly.stateNumber, fullBits));
		assertEquals(1, hiSum.ruleFirstSize(0));
		assertEquals(0, hiSum.ruleFirstSize(1));
		assertFalse(hiSum.isRuleFirstSubsetOf(-1, fullBits));
		assertFalse(hiSum.isRuleFirstSubsetOf(99, fullBits));
		assertFalse(hiSum.isRuleFirstSubsetOf(0, shortBits));
		assertTrue(hiSum.isRuleFirstSubsetOf(0, fullBits));
		assertFalse(hiSum.isRuleFirstSubsetOf(1, fullBits)); // empty FIRST -> any == false
		hiSum.clearRuleFirstFrom(-1, fullBits);
		hiSum.clearRuleFirstFrom(99, fullBits);
		hiSum.clearRuleFirstFrom(0, shortBits);
		hiSum.clearRuleFirstFrom(0, fullBits);
		assertFalse(hiSum.hasAnyBit(fullBits));

		// 2. matchesLl1Dimensions & mergeLl1TemplateCopy: tmpl == null, stride mismatch, length mismatch, match (L581, L593)
		//    hi has 0 decisions so ll1SeedTemplate == null!
		assertFalse(hiSum.matchesLl1Dimensions(new byte[4], 4));
		assertEquals(0, hiSum.getStaticLl1Alt(0, 1));
		assertEquals(0, hiSum.getStaticPrecedenceLl1Alt(0, 0, 1));
		byte[] orig = new byte[] { 1, 2 };
		byte[] copyNullTmpl = hiSum.mergeLl1TemplateCopy(orig, 2);
		assertEquals(2, copyNullTmpl.length);

		ATN twoAlt = buildTwoAltLl1Atn(false);
		ATNStaticSummary twoSum = twoAlt.getStaticSummary();
		assertNotNull(twoSum);
		assertFalse(twoSum.matchesLl1Dimensions(new byte[1], twoSum.ll1Stride + 1)); // stride mismatch
		assertFalse(twoSum.matchesLl1Dimensions(new byte[1], twoSum.ll1Stride));     // length mismatch
		assertTrue(twoSum.matchesLl1Dimensions(new byte[twoSum.ll1SeedTemplate.length], twoSum.ll1Stride));
		assertEquals(1, twoSum.mergeLl1TemplateCopy(new byte[1], twoSum.ll1Stride).length); // length mismatch
		assertEquals(0, twoSum.getStaticLl1Alt(-1, 1));
		assertEquals(0, twoSum.getStaticLl1Alt(99, 1));
		assertEquals(0, twoSum.getStaticLl1Alt(0, 0));
		assertEquals(0, twoSum.getStaticLl1Alt(0, 999));

		// 4. resolveDirectSingleLeaf (L168-233), computeIntraRuleNoPredClosure (L663-776), computeSllEmptyReturn (L649-904)!
		ATN complex = new ATN(ATNType.PARSER, 4);
		RuleStartState c0 = new RuleStartState(); c0.ruleIndex = 0;
		RuleStopState c0Stop = new RuleStopState(); c0Stop.ruleIndex = 0; c0.stopState = c0Stop;
		// Callee 1: pureLeaf RuleStartState (L171!)
		RuleStartState cPure = new RuleStartState(); cPure.ruleIndex = 1;
		RuleStopState cPureStop = new RuleStopState(); cPureStop.ruleIndex = 1; cPure.stopState = cPureStop;
		// Callee 2: cached uncacheable (RuleStopState/precLoop -> L176 cached.uncacheable == true!)
		RuleStartState cUncache = new RuleStartState(); cUncache.ruleIndex = 2;
		RuleStopState cUncacheStop = new RuleStopState(); cUncacheStop.ruleIndex = 2; cUncache.stopState = cUncacheStop;
		// Callee 3: cached singleAdd (L176 cached.uncacheable == false!)
		RuleStartState cSingle = new RuleStartState(); cSingle.ruleIndex = 3;
		RuleStopState cSingleStop = new RuleStopState(); cSingleStop.ruleIndex = 3; cSingle.stopState = cSingleStop;
		BasicState cSingleLeaf = new BasicState(); cSingleLeaf.ruleIndex = 3;
		// Callee 4: diamond + >8 stack fanout + two leaves (L194, L203, L222!)
		RuleStartState cDiamond = new RuleStartState(); cDiamond.ruleIndex = 4;
		RuleStopState cDiamondStop = new RuleStopState(); cDiamondStop.ruleIndex = 4; cDiamond.stopState = cDiamondStop;
		BasicState[] fan = new BasicState[10];
		for (int i = 0; i < fan.length; i++) {
			fan[i] = new BasicState(); fan[i].ruleIndex = 4;
		}
		BasicState cDiamLeaf1 = new BasicState(); cDiamLeaf1.ruleIndex = 4;
		BasicState cDiamLeaf2 = new BasicState(); cDiamLeaf2.ruleIndex = 4;
		// Callee 5: reaches precLoop inside callee (L198!) & non-epsilon precLoop (L702!)
		RuleStartState cPrec = new RuleStartState(); cPrec.ruleIndex = 5;
		RuleStopState cPrecStop = new RuleStopState(); cPrecStop.ruleIndex = 5; cPrec.stopState = cPrecStop;
		StarLoopEntryState cPrecLoop = new StarLoopEntryState(); cPrecLoop.ruleIndex = 5; cPrecLoop.precedenceRuleDecision = true;
		StarLoopEntryState cMixedPrecLoop = new StarLoopEntryState(); cMixedPrecLoop.ruleIndex = 5; cMixedPrecLoop.precedenceRuleDecision = true;
		// Callee 6: unfrozen state inside callee (L180, L209, L718!)
		RuleStartState cUnfrozen = new RuleStartState(); cUnfrozen.ruleIndex = 6;
		RuleStopState cUnfrozenStop = new RuleStopState(); cUnfrozenStop.ruleIndex = 6; cUnfrozen.stopState = cUnfrozenStop;
		BasicState cUnfrozenInner = new BasicState(); cUnfrozenInner.ruleIndex = 6;

		for (ATNState s : new ATNState[] {
			c0, c0Stop, cPure, cPureStop, cUncache, cUncacheStop,
			cSingle, cSingleStop, cSingleLeaf, cDiamond, cDiamondStop,
			cDiamLeaf1, cDiamLeaf2, cPrec, cPrecStop, cPrecLoop, cMixedPrecLoop,
			cUnfrozen, cUnfrozenStop, cUnfrozenInner
		}) {
			complex.addState(s);
		}
		for (BasicState fs : fan) {
			complex.addState(fs);
		}
		complex.ruleToStartState = new RuleStartState[] { c0, cPure, cUncache, cSingle, cDiamond, cPrec, cUnfrozen };
		complex.ruleToStopState = new RuleStopState[] { c0Stop, cPureStop, cUncacheStop, cSingleStop, cDiamondStop, cPrecStop, cUnfrozenStop };

		cPure.addTransition(new AtomTransition(cPureStop, 1));
		cSingle.addTransition(new EpsilonTransition(cSingleLeaf));
		cSingleLeaf.addTransition(new AtomTransition(cSingleStop, 1));
		for (int i = 0; i < fan.length; i++) {
			cDiamond.addTransition(new EpsilonTransition(fan[i]));
			fan[i].addTransition(new EpsilonTransition(i < 5 ? cDiamLeaf1 : cDiamLeaf2));
		}
		cDiamLeaf1.addTransition(new AtomTransition(cDiamondStop, 1));
		cDiamLeaf2.addTransition(new AtomTransition(cDiamondStop, 2));
		cPrec.addTransition(new EpsilonTransition(cPrecLoop));
		cPrecLoop.addTransition(new EpsilonTransition(cPrecStop));
		cMixedPrecLoop.addTransition(new EpsilonTransition(cPrecStop));
		cMixedPrecLoop.addTransition(new AtomTransition(cPrecStop, 1)); // !epsilonOnlyTransitions on precLoop!
		cUncache.addTransition(new EpsilonTransition(cMixedPrecLoop));
		cUnfrozen.addTransition(new EpsilonTransition(cUnfrozenInner));
		cUnfrozenInner.addTransition(new AtomTransition(cUnfrozenStop, 1));

		// c0 calls all callees + duplicate RuleTransitions (same ref / diff follow / diff tail -> L769!)
		RuleTransition rtPure = new RuleTransition(cPure, 1, 0, c0Stop);
		RuleTransition rtPureDiffTail = new RuleTransition(cPure, 1, 0, c0Stop);
		rtPureDiffTail.optimizedTailCall = true;
		c0.addTransition(rtPure);
		c0.addTransition(rtPure); // ex == rt
		c0.addTransition(new RuleTransition(cPure, 1, 0, c0Stop)); // same target/follow/tail
		c0.addTransition(rtPureDiffTail); // diff tail
		c0.addTransition(new RuleTransition(cPure, 1, 0, cSingleLeaf)); // diff follow
		c0.addTransition(new RuleTransition(cUncache, 2, 0, c0Stop));
		c0.addTransition(new RuleTransition(cSingle, 3, 0, c0Stop));
		c0.addTransition(new RuleTransition(cDiamond, 4, 0, c0Stop));
		c0.addTransition(new RuleTransition(cPrec, 5, 0, c0Stop));
		RuleTransition rtPrecLoop = new RuleTransition(cPrec, 5, 0, c0Stop);
		rtPrecLoop.target = cPrecLoop;
		c0.addTransition(rtPrecLoop); // target is precLoop (L178)!
		c0.addTransition(new RuleTransition(cUnfrozen, 6, 0, c0Stop)); // inner unfrozen (L209)!
		RuleTransition rtUnfrozen = new RuleTransition(cUnfrozen, 6, 0, c0Stop);
		rtUnfrozen.target = cUnfrozenInner;
		c0.addTransition(rtUnfrozen); // target unfrozen (L180)!

		// Also populate cPureStop follow transitions for computeSllEmptyReturn (L804-904):
		// include non-epsilon, EPSILON to diamond + nested RuleStopState + precLoop + RuleTransition + PredicateTransition!
		cPureStop.addTransition(new AtomTransition(c0Stop, 1)); // !t.epsilon (L804)
		cPureStop.addTransition(new EpsilonTransition(cSingle));
		cPureStop.addTransition(new EpsilonTransition(cSingle)); // duplicate -> visited.get(usn) (L836)!
		cPureStop.addTransition(new EpsilonTransition(cPrec));   // reaches precLoop (L848-852)!
		cPureStop.addTransition(new EpsilonTransition(c0Stop));  // nested RuleStop (L841-842)!
		cPureStop.addTransition(new RuleTransition(cSingle, 3, 0, c0Stop)); // RULE on stopStart (L814)!
		// cSingleStop has PredicateTransition directly on stopStart -> uncacheable (L818)!
		cSingleStop.addTransition(new PredicateTransition(c0Stop, 0, 0, false));
		// cDiamondStop has > 32 EPSILON transitions -> exercises stack growth in computeSllEmptyReturn (L809)!
		for (int i = 0; i < 34; i++) {
			cDiamondStop.addTransition(new EpsilonTransition(c0Stop));
		}
		// cUncacheStop has EPSILON -> cMixedPrecLoop (!epsilonOnlyTransitions precLoop -> L849!)
		cUncacheStop.addTransition(new EpsilonTransition(cMixedPrecLoop));
		// cUnfrozenStop has EPSILON -> cUnfrozenInner (frozen == null -> L865!)
		cUnfrozenStop.addTransition(new EpsilonTransition(cUnfrozenInner));

		for (ATNState s : complex.states) {
			if (s != cUnfrozenInner) {
				s.freezeOptimizedTransitions();
			}
		}
		complex.freezeStatesSnapshot();
		ATNStaticSummary cSum = complex.getStaticSummary();
		assertNotNull(cSum);

		// Pre-populate cUncache (uncacheable) and cSingle (cacheable singleAdd) BEFORE c0 calls resolveDirectSingleLeaf (L176)!
		assertNull(cSum.getNoPredClosure(cUncache));
		assertNotNull(cSum.getNoPredClosure(cSingle));
		assertNull(cSum.getNoPredClosure(c0Stop));   // L663 RULE_STOP
		assertNull(cSum.getNoPredClosure(cPrecLoop)); // L666 precLoop
		assertNotNull(cSum.getNoPredClosure(c0));    // invokes resolveDirectSingleLeaf on all callees!
		assertNull(cSum.getNoPredClosure(cUnfrozen)); // inner unfrozen -> L718

		// Test getSllEmptyReturn cached & uncacheable & out-of-range ruleIndex (L649, L654)
		RuleStopState badStop = new RuleStopState();
		badStop.ruleIndex = -1;
		assertNull(cSum.getSllEmptyReturn(badStop));
		badStop.ruleIndex = 999;
		assertNull(cSum.getSllEmptyReturn(badStop));
		assertNotNull(cSum.getSllEmptyReturn(cPureStop));
		assertNotNull(cSum.getSllEmptyReturn(cPureStop)); // cached hit -> L654 false!
		assertNull(cSum.getSllEmptyReturn(cSingleStop));
		assertNull(cSum.getSllEmptyReturn(cSingleStop));  // cached uncacheable hit -> L654 true!
		assertNotNull(cSum.getSllEmptyReturn(cDiamondStop));
		assertNull(cSum.getSllEmptyReturn(cUncacheStop));
		assertNull(cSum.getSllEmptyReturn(cUnfrozenStop));

		// 5. StaticLL1Analyzer edge guards (L66, L71, L76, L81, L146, L157, L341-400)
		assertNull(StaticLL1Analyzer.buildSummary(ATNTestHelpers.buildLexerMatchA()));
		ATN negTokAtn = new ATN(ATNType.PARSER, -1);
		negTokAtn.ruleToStartState = new RuleStartState[] { r0Start };
		negTokAtn.ruleToStopState = new RuleStopState[] { r0Stop };
		assertNull(StaticLL1Analyzer.buildSummary(negTokAtn));
		ATN emptyStatesAtn = new ATN(ATNType.PARSER, 2);
		emptyStatesAtn.ruleToStartState = new RuleStartState[] { r0Start };
		emptyStatesAtn.ruleToStopState = new RuleStopState[] { r0Stop };
		assertNull(StaticLL1Analyzer.buildSummary(emptyStatesAtn));
		ATN noStopsAtn = new ATN(ATNType.PARSER, 2);
		noStopsAtn.ruleToStartState = new RuleStartState[] { r0Start };
		assertNull(StaticLL1Analyzer.buildSummary(noStopsAtn));
		// Huge maxTokenType > MAX_PRECEDENCE_LL1_STRIDE -> precTemplates == null (L157)
		ATN wideTokAtn = new ATN(ATNType.PARSER, ATN.MAX_PRECEDENCE_LL1_STRIDE + 5);
		RuleStartState ws = new RuleStartState(); ws.ruleIndex = 0;
		RuleStopState we = new RuleStopState(); we.ruleIndex = 0; ws.stopState = we;
		BasicBlockStartState wd = new BasicBlockStartState(); wd.ruleIndex = 0;
		BlockEndState wbe = new BlockEndState(); wbe.ruleIndex = 0; wd.endState = wbe;
		wideTokAtn.addState(ws); wideTokAtn.addState(we); wideTokAtn.addState(wd); wideTokAtn.addState(wbe);
		wideTokAtn.ruleToStartState = new RuleStartState[] { ws };
		wideTokAtn.ruleToStopState = new RuleStopState[] { we };
		wideTokAtn.defineDecisionState(wd);
		ws.addTransition(new EpsilonTransition(wd));
		wd.addTransition(new AtomTransition(wbe, 1));
		wd.addTransition(new AtomTransition(wbe, 2));
		wbe.addTransition(new EpsilonTransition(we));
		ATNStaticSummary wideSum = StaticLL1Analyzer.buildSummary(wideTokAtn);
		assertNotNull(wideSum);
		assertNull(wideSum.precedenceSeedTemplates);
		// Precedence decision with nonGreedy / bad ruleIdx / > MAX_PRECEDENCE_LL1
		ATN weirdPrec = new ATN(ATNType.PARSER, 3);
		RuleStartState wps = new RuleStartState(); wps.ruleIndex = 0; wps.isPrecedenceRule = true;
		RuleStopState wpe = new RuleStopState(); wpe.ruleIndex = 0; wps.stopState = wpe;
		StarLoopEntryState pNonGreedy = new StarLoopEntryState(); pNonGreedy.ruleIndex = 0; pNonGreedy.precedenceRuleDecision = true; pNonGreedy.nonGreedy = true;
		StarLoopEntryState pBadRule = new StarLoopEntryState(); pBadRule.ruleIndex = -1; pBadRule.precedenceRuleDecision = true;
		StarLoopEntryState pHighPrec = new StarLoopEntryState(); pHighPrec.ruleIndex = 0; pHighPrec.precedenceRuleDecision = true;
		BasicState pHighBody = new BasicState(); pHighBody.ruleIndex = 0;
		BasicState pHighAfter = new BasicState(); pHighAfter.ruleIndex = 0;
		for (ATNState s : new ATNState[] { wps, wpe, pNonGreedy, pBadRule, pHighPrec, pHighBody, pHighAfter }) weirdPrec.addState(s);
		weirdPrec.ruleToStartState = new RuleStartState[] { wps };
		weirdPrec.ruleToStopState = new RuleStopState[] { wpe };
		weirdPrec.defineDecisionState(pNonGreedy);
		weirdPrec.defineDecisionState(pBadRule);
		weirdPrec.defineDecisionState(pHighPrec);
		pHighPrec.addTransition(new EpsilonTransition(pHighBody));
		pHighPrec.addTransition(new EpsilonTransition(wpe));
		pHighBody.addTransition(new PrecedencePredicateTransition(pHighAfter, ATN.MAX_PRECEDENCE_LL1 + 5));
		pHighAfter.addTransition(new AtomTransition(wpe, 1));
		ATNStaticSummary wpSum = StaticLL1Analyzer.buildSummary(weirdPrec);
		assertNotNull(wpSum);
	}

	@Test
	public void testRound2ATNStaticSummaryAndStaticLL1AnalyzerRemainingBranches() {
		// ATNStaticSummary resolveDirectSingleLeaf (L168, L178, L191, L198),
		//    computeIntraRuleNoPredClosure (L666, L686, L689, L701, L705, L727, L732),
		//    computeSllEmptyReturn (L826, L833, L842, L848, L852, L874, L879, L891),
		//    and singleAdd with ruleStopStates > 0 (L154)!
		ATN edge = new ATN(ATNType.PARSER, 4);
		RuleStartState e0 = new RuleStartState(); e0.ruleIndex = 0;
		RuleStopState e0Stop = new RuleStopState(); e0Stop.ruleIndex = 0; e0.stopState = e0Stop;
		RuleStartState eCalleeStop = new RuleStartState(); eCalleeStop.ruleIndex = 1; // reaches RuleStop inside callee (L198)
		RuleStopState e1Stop = new RuleStopState(); e1Stop.ruleIndex = 1; eCalleeStop.stopState = e1Stop;
		RuleStartState eNonPrecStar = new RuleStartState(); eNonPrecStar.ruleIndex = 2; // non-prec StarLoopEntryState (L178, L666, L701, L848)
		RuleStopState e2Stop = new RuleStopState(); e2Stop.ruleIndex = 2; eNonPrecStar.stopState = e2Stop;
		StarLoopEntryState nonPrecLoop = new StarLoopEntryState(); nonPrecLoop.ruleIndex = 2; nonPrecLoop.precedenceRuleDecision = false;
		StarLoopEntryState precLoop1 = new StarLoopEntryState(); precLoop1.ruleIndex = 0; precLoop1.precedenceRuleDecision = true;
		StarLoopEntryState precLoop2 = new StarLoopEntryState(); precLoop2.ruleIndex = 0; precLoop2.precedenceRuleDecision = true;
		BasicState leaf = new BasicState(); leaf.ruleIndex = 0;
		BasicState actState = new BasicState(); actState.ruleIndex = 0; // ACTION transition (switch default L727 & L874!)
		BasicState fan18 = new BasicState(); fan18.ruleIndex = 0; // >16 epsilon fanout -> stack grow L732!
		BasicState fan36 = new BasicState(); fan36.ruleIndex = 0; // >32 epsilon fanout inside sllEmptyReturn -> stack grow L879 & reverse L891!
		BasicState negInner = new BasicState(); negInner.ruleIndex = 0; // will set stateNumber = -1 (L191, L686, L833)!
		BasicState singleWithStop = new BasicState(); singleWithStop.ruleIndex = 0; // 1 addState + 1 ruleStopState -> L154!
		RuleStartState eNegCallee = new RuleStartState(); eNegCallee.ruleIndex = 3;
		RuleStopState e3Stop = new RuleStopState(); e3Stop.ruleIndex = 3; eNegCallee.stopState = e3Stop;

		for (ATNState st : new ATNState[] {
			e0, e0Stop, eCalleeStop, e1Stop, eNonPrecStar, e2Stop,
			nonPrecLoop, precLoop1, precLoop2, leaf, actState, fan18, fan36, singleWithStop, eNegCallee, e3Stop
		}) {
			edge.addState(st);
		}
		// Keep negInner detached (stateNumber == -1)!
		edge.ruleToStartState = new RuleStartState[] { e0, eCalleeStop, eNonPrecStar, eNegCallee };
		edge.ruleToStopState = new RuleStopState[] { e0Stop, e1Stop, e2Stop, e3Stop };

		leaf.addTransition(new AtomTransition(e0Stop, 1));
		eCalleeStop.addTransition(new EpsilonTransition(e1Stop));
		eNonPrecStar.addTransition(new EpsilonTransition(nonPrecLoop));
		nonPrecLoop.addTransition(new EpsilonTransition(leaf));
		precLoop1.addTransition(new EpsilonTransition(leaf));
		precLoop2.addTransition(new EpsilonTransition(leaf));
		eNegCallee.addTransition(new EpsilonTransition(negInner));
		actState.addTransition(new Transition(leaf) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return false; }
		});
		// singleWithStop: 1 leaf + 1 ruleStop -> L154 addStates.length==1 && ruleStopStates.length!=0!
		singleWithStop.addTransition(new EpsilonTransition(leaf));
		singleWithStop.addTransition(new EpsilonTransition(e0Stop));
		// fan18: 18 epsilon edges + diamond + 2 precLoops (L705 precLoops!=null!) + nonPrecLoop (L701)
		for (int i = 0; i < 18; i++) {
			BasicState b = new BasicState(); b.ruleIndex = 0;
			edge.addState(b);
			b.addTransition(new EpsilonTransition(leaf));
			b.freezeOptimizedTransitions();
			fan18.addTransition(new EpsilonTransition(b));
		}
		fan18.addTransition(new EpsilonTransition(precLoop1));
		fan18.addTransition(new EpsilonTransition(precLoop2)); // 2nd precLoop -> L705 precLoops != null!
		fan18.addTransition(new EpsilonTransition(nonPrecLoop));
		// fan36: 36 epsilon edges + 2 nested stops + 2 precLoops + nonPrecLoop!
		for (int i = 0; i < 36; i++) {
			BasicState b = new BasicState(); b.ruleIndex = 0;
			edge.addState(b);
			b.addTransition(new EpsilonTransition(leaf));
			b.freezeOptimizedTransitions();
			fan36.addTransition(new EpsilonTransition(b));
		}
		fan36.addTransition(new EpsilonTransition(e0Stop));
		fan36.addTransition(new EpsilonTransition(e1Stop));    // 2nd stop -> L842 stops != null!
		fan36.addTransition(new EpsilonTransition(precLoop1));
		fan36.addTransition(new EpsilonTransition(precLoop2)); // 2nd precLoop -> L852 precLoops != null!
		fan36.addTransition(new EpsilonTransition(nonPrecLoop));

		// e0 RuleTransitions hitting resolveDirectSingleLeaf L168 (null & stateNumber<0), L178 (RuleStop & nonPrecLoop), L191 (inner usn<0), L198 (inner RuleStop)
		RuleTransition rtNull = new RuleTransition(eCalleeStop, 1, 0, e0Stop);
		rtNull.target = null;
		RuleTransition rtNeg = new RuleTransition(eCalleeStop, 1, 0, e0Stop);
		rtNeg.target = negInner;
		RuleTransition rtStop = new RuleTransition(eCalleeStop, 1, 0, e0Stop);
		rtStop.target = e1Stop;
		RuleTransition rtNonPrec = new RuleTransition(eCalleeStop, 1, 0, e0Stop);
		rtNonPrec.target = nonPrecLoop;
		e0.addTransition(rtNull);
		e0.addTransition(rtNeg);
		e0.addTransition(rtStop);
		e0.addTransition(rtNonPrec);
		e0.addTransition(new RuleTransition(eCalleeStop, 1, 0, e0Stop));
		e0.addTransition(new RuleTransition(eNegCallee, 3, 0, e0Stop));

		// RuleStopStates for computeSllEmptyReturn:
		e1Stop.addTransition(new EpsilonTransition(fan36));     // hits L842, L848, L852, L879, L891!
		e2Stop.addTransition(new EpsilonTransition(actState));  // hits L874 switch default (ACTION)!
		e3Stop.addTransition(new EpsilonTransition(negInner));  // hits L833 usn < 0!

		for (ATNState st : edge.states) {
			st.freezeOptimizedTransitions();
		}
		negInner.freezeOptimizedTransitions();
		edge.freezeStatesSnapshot();
		ATNStaticSummary eSum = edge.getStaticSummary();
		assertNotNull(eSum);

		assertNotNull(eSum.getNoPredClosure(e0));
		assertNotNull(eSum.getNoPredClosure(nonPrecLoop));     // L666 non-prec StarLoopEntryState!
		assertNotNull(eSum.getNoPredClosure(fan18));           // L689 visited, L701, L705, L732!
		assertNotNull(eSum.getNoPredClosure(singleWithStop));  // L154 singleAdd with ruleStop!
		assertNull(eSum.getNoPredClosure(actState));           // L727 switch default!
		eSum.getNoPredClosure(eNegCallee);                     // L686 usn < 0 skipped cleanly!
		assertNotNull(eSum.getSllEmptyReturn(e1Stop));         // L842, L848, L852, L879, L891!
		assertNull(eSum.getSllEmptyReturn(e2Stop));            // L874 switch default!
		eSum.getSllEmptyReturn(e3Stop);                        // L833 usn < 0 skipped cleanly!
		// Detached RuleStopState with stateNumber == -1, valid ruleIndex == 0 -> L826 stopStart.stateNumber < 0!
		RuleStopState negStopStart = new RuleStopState();
		negStopStart.ruleIndex = 0;
		negStopStart.addTransition(new EpsilonTransition(leaf));
		negStopStart.freezeOptimizedTransitions();
		eSum.getSllEmptyReturn(negStopStart);

		// 4. StaticLL1Analyzer remaining branches (L71, L146, L266, L268, L290, L345, L381, L392, L400, L578):
		//    (a) L71: ruleStarts == null, empty ruleStarts, empty ruleStops
		ATN nullStarts = new ATN(ATNType.PARSER, 2);
		assertNull(StaticLL1Analyzer.buildSummary(nullStarts));
		ATN emptyStarts = new ATN(ATNType.PARSER, 2);
		emptyStarts.ruleToStartState = new RuleStartState[0];
		emptyStarts.ruleToStopState = new RuleStopState[0];
		assertNull(StaticLL1Analyzer.buildSummary(emptyStarts));
		ATN emptyStops = new ATN(ATNType.PARSER, 2);
		emptyStops.ruleToStartState = new RuleStartState[] { e0 };
		emptyStops.ruleToStopState = new RuleStopState[0];
		assertNull(StaticLL1Analyzer.buildSummary(emptyStops));

		//    (b) L146: needL > ATN.MAX_LL1_DENSE_SLOTS (510 decisions * 10001 stride > MAX_LL1_DENSE_SLOTS!)
		ATN hugeDense = new ATN(ATNType.PARSER, 10000);
		RuleStartState hs = new RuleStartState(); hs.ruleIndex = 0;
		RuleStopState he = new RuleStopState(); he.ruleIndex = 0; hs.stopState = he;
		hugeDense.addState(hs); hugeDense.addState(he);
		hugeDense.ruleToStartState = new RuleStartState[] { hs };
		hugeDense.ruleToStopState = new RuleStopState[] { he };
		for (int i = 0; i < 510; i++) {
			BasicBlockStartState bd = new BasicBlockStartState(); bd.ruleIndex = 0;
			BlockEndState be = new BlockEndState(); be.ruleIndex = 0; bd.endState = be;
			hugeDense.addState(bd); hugeDense.addState(be);
			hugeDense.defineDecisionState(bd);
			bd.addTransition(new AtomTransition(be, 1));
			be.addTransition(new EpsilonTransition(he));
		}
		ATNStaticSummary hugeSum = StaticLL1Analyzer.buildSummary(hugeDense);
		assertNotNull(hugeSum);
		assertNull(hugeSum.ll1SeedTemplate);

		//    (c) L266/268 (decisionToDFA == null vs non-null with precDfa & null entry), L290 (EOF & >maxTok),
		//        L345 (ruleIdx >= nRules & transitions != 2), L381/392 (EOF & >maxTok in prec alts), L400 (2 prec decisions), L578 (precPred at depth != 0)!
		ATN multiPrec = new ATN(ATNType.PARSER, 3);
		RuleStartState p0 = new RuleStartState(); p0.ruleIndex = 0; p0.isPrecedenceRule = true;
		RuleStopState p0Stop = new RuleStopState(); p0Stop.ruleIndex = 0; p0.stopState = p0Stop;
		RuleStartState p1 = new RuleStartState(); p1.ruleIndex = 1; p1.isPrecedenceRule = true;
		RuleStopState p1Stop = new RuleStopState(); p1Stop.ruleIndex = 1; p1.stopState = p1Stop;
		// Decision 0: valid prec decision 1 (with EOF & >maxTok transitions + depth!=0 PrecPred -> L381, L392, L578!)
		StarLoopEntryState pd0 = new StarLoopEntryState(); pd0.ruleIndex = 0; pd0.precedenceRuleDecision = true;
		BasicState pd0Body = new BasicState(); pd0Body.ruleIndex = 0;
		BasicState pd0After = new BasicState(); pd0After.ruleIndex = 0;
		// Decision 1: 2nd valid prec decision (hits L400 tables != null!)
		StarLoopEntryState pd1 = new StarLoopEntryState(); pd1.ruleIndex = 1; pd1.precedenceRuleDecision = true;
		BasicState pd1Body = new BasicState(); pd1Body.ruleIndex = 1;
		BasicState pd1After = new BasicState(); pd1After.ruleIndex = 1;
		// Decision 2: ruleIdx >= nRules (L345!)
		StarLoopEntryState pdOob = new StarLoopEntryState(); pdOob.ruleIndex = 9; pdOob.precedenceRuleDecision = true;
		// Decision 3: 3 transitions != 2 (L345!)
		StarLoopEntryState pdThree = new StarLoopEntryState(); pdThree.ruleIndex = 0; pdThree.precedenceRuleDecision = true;
		// Decision 4: non-prec decision with EOF & >maxTok token 99 (L290!) + rule call to p1 (depth > 0 PrecPred -> L578!)
		BasicBlockStartState dNorm = new BasicBlockStartState(); dNorm.ruleIndex = 0;
		BlockEndState dNormEnd = new BlockEndState(); dNormEnd.ruleIndex = 0; dNorm.endState = dNormEnd;
		BasicState dNormA1 = new BasicState(); dNormA1.ruleIndex = 0;
		BasicState dNormA2 = new BasicState(); dNormA2.ruleIndex = 0;
		for (ATNState st : new ATNState[] {
			p0, p0Stop, p1, p1Stop, pd0, pd0Body, pd0After, pd1, pd1Body, pd1After,
			pdOob, pdThree, dNorm, dNormEnd, dNormA1, dNormA2
		}) {
			multiPrec.addState(st);
		}
		multiPrec.ruleToStartState = new RuleStartState[] { p0, p1 };
		multiPrec.ruleToStopState = new RuleStopState[] { p0Stop, p1Stop };
		multiPrec.defineDecisionState(pd0);
		multiPrec.defineDecisionState(pd1);
		multiPrec.defineDecisionState(pdOob);
		multiPrec.defineDecisionState(pdThree);
		multiPrec.defineDecisionState(dNorm);

		pd0.addTransition(new EpsilonTransition(pd0Body));
		pd0.addTransition(new EpsilonTransition(p0Stop));
		pd0Body.addTransition(new PrecedencePredicateTransition(pd0After, 1));
		pd0After.addTransition(new AtomTransition(p0Stop, 1));
		pd0After.addTransition(new AtomTransition(p0Stop, Token.EOF)); // tok < 1 in alt1 (L381)
		pd0After.addTransition(new AtomTransition(p0Stop, 99));        // tok > maxTok in alt1 (L381)
		p0Stop.addTransition(new AtomTransition(p0Stop, 2));
		p0Stop.addTransition(new AtomTransition(p0Stop, Token.EOF));   // tok < 1 in alt2 (L392)
		p0Stop.addTransition(new AtomTransition(p0Stop, 99));          // tok > maxTok in alt2 (L392)

		pd1.addTransition(new EpsilonTransition(pd1Body));
		pd1.addTransition(new EpsilonTransition(p1Stop));
		pd1Body.addTransition(new PrecedencePredicateTransition(pd1After, 1));
		pd1After.addTransition(new AtomTransition(p1Stop, 1));
		p1.addTransition(new EpsilonTransition(pd1));

		pdThree.addTransition(new EpsilonTransition(p0Stop));
		pdThree.addTransition(new EpsilonTransition(p0Stop));
		pdThree.addTransition(new EpsilonTransition(p0Stop));

		dNorm.addTransition(new EpsilonTransition(dNormA1));
		dNorm.addTransition(new EpsilonTransition(dNormA2));
		dNormA1.addTransition(new AtomTransition(dNormEnd, 1));
		dNormA1.addTransition(new AtomTransition(dNormEnd, Token.EOF)); // L290 tok < 1
		dNormA1.addTransition(new AtomTransition(dNormEnd, 99));        // L290 tok > maxTok
		dNormA2.addTransition(new RuleTransition(p1, 1, 0, dNormEnd));  // enters pd1 at depth > 0 -> L578!
		dNormEnd.addTransition(new EpsilonTransition(p0Stop));

		// Run once with decisionToDFA == null (L266), then with decisionToDFA having null & prec entries (L266, L268)!
		multiPrec.decisionToDFA = null;
		assertNotNull(StaticLL1Analyzer.buildSummary(multiPrec));
		multiPrec.clearDFA();
		multiPrec.decisionToDFA[4] = null; // null entry on non-prec decision (L268)
		ATNStaticSummary mpSum = StaticLL1Analyzer.buildSummary(multiPrec);
		assertNotNull(mpSum);
		// Probe getStaticPrecedenceLl1Alt all guards (L563, L567, L572)
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(-1, 0, 1));   // decision < 0
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(99, 0, 1));   // decision >= tables.length
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(0, -1, 1));   // precedence < 0
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(4, 0, 1));    // pt == null (non-prec decision 4)
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(0, 99, 1));   // precedence >= pt.rows
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(0, 0, 0));    // tokenType < 1
		assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(0, 0, 99));   // tokenType >= pt.stride
		// Force a 0xFF cell in pd0's precedence template to hit L572 (v == ATN.LL1_NO_VIABLE_ALT)
		if (mpSum.precedenceSeedTemplates != null && mpSum.precedenceSeedTemplates[0] != null) {
			mpSum.precedenceSeedTemplates[0].data[3] = (byte) ATN.LL1_NO_VIABLE_ALT;
			assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, mpSum.getStaticPrecedenceLl1Alt(0, 0, 3));
		}
	}

	@Test
	public void testOverflowLl1Alt255AndNonPositiveEntriesDoNotCollideWithStaticReject() {
		// 1. Valid overflow alternatives >= 255 (including exact numeric 255 == LL1_NO_VIABLE_ALT)
		//    alongside a true 0xFF dense static-reject cell on TOK_C
		ATN denseWithOverflow = buildTwoAltLl1Atn(false);
		denseWithOverflow.ensureStaticLl1Seeded();
		// Clear TOK_A and TOK_B dense cells back to 0 so overflow lookup serves 255 / 300 while TOK_C stays 0xFF
		denseWithOverflow.ll1Table.dense[TOK_A] = 0;
		denseWithOverflow.ll1Table.dense[TOK_B] = 0;
		assertEquals(ATN.LL1_NO_VIABLE_ALT, denseWithOverflow.ll1Table.dense[TOK_C] & 0xFF);
		denseWithOverflow.learnLl1Alt(0, TOK_A, 255);
		denseWithOverflow.learnLl1Alt(0, TOK_B, 300);
		assertEquals(255, denseWithOverflow.getLl1Overflow(0, TOK_A));
		assertEquals(300, denseWithOverflow.getLl1Overflow(0, TOK_B));

		Parser pA = newStubParser(denseWithOverflow, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		ParserATNSimulator simA = pA.getInterpreter();
		assertEquals(255, simA.tryFastSll(pA.getInputStream(), 0));
		assertEquals(255, simA.adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext()));
		assertEquals(255, simA.adaptivePredict(pA.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		Parser pB = newStubParser(denseWithOverflow, Collections.<Token>singletonList(new CommonToken(TOK_B, "b")));
		ParserATNSimulator simB = pB.getInterpreter();
		assertEquals(300, simB.tryFastSll(pB.getInputStream(), 0));
		assertEquals(300, simB.adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext()));
		assertEquals(300, simB.adaptivePredict(pB.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		Parser pC = newStubParser(denseWithOverflow, Collections.<Token>singletonList(new CommonToken(TOK_C, "c")));
		ParserATNSimulator simC = pC.getInterpreter();
		assertEquals(0, simC.tryFastSll(pC.getInputStream(), 0));
		try {
			simC.adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext());
			fail("Expected NoViableAltException for 3-arg adaptivePredict on dense 0xFF reject");
		}
		catch (NoViableAltException expected) {}
		try {
			simC.adaptivePredict(pC.getInputStream(), 0, ParserRuleContext.emptyContext(), false);
			fail("Expected NoViableAltException for 4-arg adaptivePredict on dense 0xFF reject");
		}
		catch (NoViableAltException expected) {}

		// 2. Null dense ll1Table + overflow 255 + precedence decision with overflow 255
		ATN nullDenseAtn = buildTwoAltLl1Atn(false);
		nullDenseAtn.ll1Table = null;
		nullDenseAtn.learnLl1Alt(0, TOK_A, 255);
		Parser pNullDense = newStubParser(nullDenseAtn, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(255, pNullDense.getInterpreter().tryFastSll(pNullDense.getInputStream(), 0));
		assertEquals(255, pNullDense.getInterpreter().adaptivePredict(
			pNullDense.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		ATN prec255 = buildPrecOneAltAtn();
		prec255.ll1Table = null;
		prec255.learnLl1Alt(0, TOK_A, 255);
		assertTrue(prec255.decisionToDFA[0].isPrecedenceDfa());
		Parser pPrec255 = newStubParser(prec255, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(255, pPrec255.getInterpreter().adaptivePredict(
			pPrec255.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		// 3. Non-positive entries (0, -5) in LL1Table stay visible in ConcurrentMap view
		//    but return INVALID_ALT_NUMBER from getLl1Overflow and fall back cleanly to valid ATN alts.
		ATN nonPosAtn = buildTwoAltLl1Atn(false);
		nonPosAtn.LL1Table.put((0 << 16) + TOK_A, Integer.valueOf(0));
		nonPosAtn.LL1Table.put((0 << 16) + TOK_B, Integer.valueOf(-5));
		assertEquals(Integer.valueOf(0), nonPosAtn.LL1Table.get((0 << 16) + TOK_A));
		assertEquals(Integer.valueOf(-5), nonPosAtn.LL1Table.get((0 << 16) + TOK_B));
		assertEquals(ATN.INVALID_ALT_NUMBER, nonPosAtn.getLl1Overflow(0, TOK_A));
		assertEquals(ATN.INVALID_ALT_NUMBER, nonPosAtn.getLl1Overflow(0, TOK_B));

		Parser pZero = newStubParser(nonPosAtn, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(0, pZero.getInterpreter().tryFastSll(pZero.getInputStream(), 0));
		assertEquals(1, pZero.getInterpreter().adaptivePredict(
			pZero.getInputStream(), 0, ParserRuleContext.emptyContext(), false));

		Parser pNeg = newStubParser(nonPosAtn, Collections.<Token>singletonList(new CommonToken(TOK_B, "b")));
		assertEquals(2, pNeg.getInterpreter().adaptivePredict(
			pNeg.getInputStream(), 0, ParserRuleContext.emptyContext()));

		// Precedence DFA with non-positive overflow entry also falls back instead of returning negative alt
		ATN precNonPos = buildPrecOneAltAtn();
		assertTrue(precNonPos.decisionToDFA[0].isPrecedenceDfa());
		precNonPos.LL1Table.put((0 << 16) + TOK_A, Integer.valueOf(-5));
		Parser pPrecNeg = newStubParser(precNonPos, Collections.<Token>singletonList(new CommonToken(TOK_A, "a")));
		assertEquals(0, pPrecNeg.getInterpreter().tryFastSll(pPrecNeg.getInputStream(), 0));
		assertEquals(1, pPrecNeg.getInterpreter().adaptivePredict(
			pPrecNeg.getInputStream(), 0, ParserRuleContext.emptyContext(), false));
	}

	private static ATN buildPrecOneAltAtn() {
		ATN atn = new ATN(ATNType.PARSER, TOK_ID);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		start.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;

		StarLoopEntryState dec = new StarLoopEntryState();
		dec.ruleIndex = 0;
		dec.precedenceRuleDecision = true;
		StarLoopbackState back = new StarLoopbackState();
		back.ruleIndex = 0;
		dec.loopBackState = back;
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		loopEnd.loopBackState = back;

		BasicState alt1 = new BasicState();
		alt1.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, back, loopEnd, alt1 }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);

		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		dec.addTransition(new EpsilonTransition(loopEnd));
		alt1.addTransition(new AtomTransition(back, TOK_A));
		back.addTransition(new EpsilonTransition(dec));
		loopEnd.addTransition(new EpsilonTransition(stop));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		return atn;
	}
}
