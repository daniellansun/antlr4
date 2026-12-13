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
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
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
	public void testStructuralDelimiterAndAnchorClassification() {
		String[] literals = new String[] {
			null, "'('", "')'", "'{'", "'}'", "'['", "']'", "';'",
			"'then'", "'else'", "'end'", "'catch'", "'finally'", "'if'", "'id'"
		};
		Vocabulary vocab = new VocabularyImpl(literals, new String[literals.length]);
		ATNStaticSummary.StructuralTokens st = ATNStaticSummary.fromVocabulary(vocab, literals.length - 1);

		assertTrue(st.isOpener(1));  // '('
		assertTrue(st.isCloser(2));  // ')'
		assertEquals(2, st.matchingCloser(1));
		assertEquals(1, st.matchingOpener(2));

		assertTrue(st.isOpener(3));  // '{'
		assertTrue(st.isCloser(4));  // '}'
		assertEquals(4, st.matchingCloser(3));
		assertEquals(3, st.matchingOpener(4));

		assertTrue(st.isOpener(5));  // '['
		assertTrue(st.isCloser(6));  // ']'
		assertEquals(6, st.matchingCloser(5));
		assertEquals(5, st.matchingOpener(6));

		// Closers are NOT structural anchors (protected only via unclosed-opener check in ResilientErrorStrategy)
		assertFalse(st.isAnchor(2));
		assertFalse(st.isAnchor(4));
		assertFalse(st.isAnchor(6));
		assertTrue(st.isAnchor(7));  // ';'
		assertTrue(st.isAnchor(8));  // 'then'
		assertTrue(st.isAnchor(9));  // 'else'
		assertTrue(st.isAnchor(10)); // 'end'
		assertTrue(st.isAnchor(11)); // 'catch'
		assertTrue(st.isAnchor(12)); // 'finally'
		assertFalse(st.isAnchor(13)); // 'if'
		assertFalse(st.isAnchor(14)); // 'id'

		// Out-of-bounds guards
		assertFalse(st.isOpener(0));
		assertFalse(st.isCloser(0));
		assertFalse(st.isAnchor(0));
		assertFalse(st.isAnchor(999));
		assertEquals(Token.INVALID_TYPE, st.matchingCloser(0));
		assertEquals(Token.INVALID_TYPE, st.matchingCloser(999));
		assertEquals(Token.INVALID_TYPE, st.matchingOpener(0));
		assertEquals(Token.INVALID_TYPE, st.matchingOpener(999));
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

	@Test
	public void testGetStructuralTokensConcurrentMultiVocabularyAtomicity() throws Exception {
		// P0.13: Two threads concurrently querying one shared ATNStaticSummary with two
		// Vocabularies that assign disjoint token types to delimiters/anchors must ALWAYS
		// receive StructuralTokens matching the Vocabulary they requested.
		ATN atn = buildTwoAltLl1Atn(false);
		final ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);

		final Vocabulary vocabA = new VocabularyImpl(
			new String[] { null, "'('", "')'", "'then'", "'id1'", "'id2'", "'id3'" },
			new String[] { null, "LP", "RP", "THEN", "ID1", "ID2", "ID3" });
		final Vocabulary vocabB = new VocabularyImpl(
			new String[] { null, "'id1'", "'id2'", "'id3'", "'{'", "'}'", "'end'" },
			new String[] { null, "ID1", "ID2", "ID3", "LB", "RB", "END" });

		// Single-threaded cache hit sanity
		ATNStaticSummary.StructuralTokens cachedA1 = summary.getStructuralTokens(vocabA);
		ATNStaticSummary.StructuralTokens cachedA2 = summary.getStructuralTokens(vocabA);
		assertSame(cachedA1, cachedA2);

		final int iterations = 40_000;
		final java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
		final java.util.concurrent.atomic.AtomicReference<Throwable> failure =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();

		Thread tA = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					start.await();
					for (int i = 0; i < iterations && failure.get() == null; i++) {
						ATNStaticSummary.StructuralTokens st = summary.getStructuralTokens(vocabA);
						if (!st.isOpener(1) || !st.isCloser(2) || !st.isAnchor(3)
							|| st.isAnchor(2) || st.isOpener(4) || st.isCloser(5) || st.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError(
								"vocabA received mismatched StructuralTokens at iteration " + i));
							return;
						}
					}
				}
				catch (Throwable t) {
					failure.compareAndSet(null, t);
				}
			}
		}, "p013-vocabA");

		Thread tB = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					start.await();
					for (int i = 0; i < iterations && failure.get() == null; i++) {
						ATNStaticSummary.StructuralTokens st = summary.getStructuralTokens(vocabB);
						if (st.isOpener(1) || st.isCloser(2) || st.isAnchor(3)
							|| !st.isOpener(4) || !st.isCloser(5) || st.isAnchor(5) || !st.isAnchor(6)) {
							failure.compareAndSet(null, new AssertionError(
								"vocabB received mismatched StructuralTokens at iteration " + i));
							return;
						}
					}
				}
				catch (Throwable t) {
					failure.compareAndSet(null, t);
				}
			}
		}, "p013-vocabB");

		tA.start();
		tB.start();
		tA.join(30_000L);
		tB.join(30_000L);
		assertFalse("Thread A timed out", tA.isAlive());
		assertFalse("Thread B timed out", tB.isAlive());
		if (failure.get() != null) {
			throw new AssertionError("Concurrent getStructuralTokens race detected", failure.get());
		}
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
}
