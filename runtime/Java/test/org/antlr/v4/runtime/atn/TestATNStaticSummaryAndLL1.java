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
		// Recursive rule e: '+' and '*' are in FOLLOW(e); once p > operator precedence, EXIT (alt 2) is statically proven!
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 2, TOK_PLUS));
		assertEquals(2, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 3, TOK_PLUS));
		assertEquals(0, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 3, TOK_STAR));
		assertEquals(2, sum.getStaticPrecedenceLl1Alt(loopEntry.decision, 4, TOK_STAR));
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

		// Anchors include closers, ';', and structural keyword separators/terminators
		assertTrue(st.isAnchor(2));
		assertTrue(st.isAnchor(4));
		assertTrue(st.isAnchor(6));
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
}
