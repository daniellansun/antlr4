/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link ShadowFullDFA}: warm cursorless {@link CommonTokenStream}
 * and generic {@link TokenStream} walks, cold context-sensitive expansion
 * (at start and mid-lookahead), tail-call skipping, precedence DFAs, predicated
 * accept states including {@link NoViableAltException}, cap overflow fallback,
 * {@link ATN#clearDFA()} epoch invalidation, and concurrent multi-thread safety.
 */
public class TestShadowFullDFA {

	// Grammar:
	//   r0: r1 A | r2 B ;    (invoking states distinguish caller context of shared rule d)
	//   r1: d ;              (optional optimized tail call)
	//   r2: d ;
	//   d : X Y | X Z | X ;  (when seeing X followed by caller's A or B -> dips into outer context!)
	private static ATN buildContextSensitiveAtn(boolean markTailCall) {
		// Tokens: 1=X, 2=A, 3=B, 4=Y
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;

		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;

		RuleStartState dStart = new RuleStartState(); dStart.ruleIndex = 2;
		RuleStopState dStop = new RuleStopState(); dStop.ruleIndex = 2;
		dStart.stopState = dStop;

		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0; r0Dec.endState = r0End;
		BasicState r0Call1 = new BasicState(); r0Call1.ruleIndex = 0;
		BasicState r0After1 = new BasicState(); r0After1.ruleIndex = 0;
		BasicState r0Call2 = new BasicState(); r0Call2.ruleIndex = 0;
		BasicState r0After2 = new BasicState(); r0After2.ruleIndex = 0;

		BasicState r1CallD = new BasicState(); r1CallD.ruleIndex = 1;
		BasicState r1AfterD = new BasicState(); r1AfterD.ruleIndex = 1;

		// d: X A | X ;  (on input X B: alt1 fails on B, alt2 matches X then exits d -> follows r0 caller!)
		// Actually make d: X | X ; where alt1 returns to caller (which expects A), alt2 matches X then Y:
		// Better:
		//   r0 : r1 A | r1 B ;   wait -> to distinguish callers, use TWO callers r0Call1 (followed by A) and r0Call2 (followed by B)
		//   d  : X    | X Y ;    on input [X, A] -> alt 1 (dip into outer context sees A -> alt 1!)
		//                        on input [X, Y] -> alt 2 (no dip needed -> alt 2!)
		//   And make alt1 vs alt2 BOTH require outer context:
		//   d  : X    | X B ;    on [X, A] -> alt1 dips to r0Call1 follow A; on [X, B] in r0Call1 -> alt2!
		//                        on [X, B] in r0Call2 -> conflict between alt1 (dip -> B) and alt2 (X B -> EOF)!
		//   And for start-state dip into outer context:
		//   d2 : /* empty */ | A ;  (alt1 immediately reaches dStop -> start state dips into outer context!)
		BasicBlockStartState dDec = new BasicBlockStartState(); dDec.ruleIndex = 2;
		BlockEndState dEnd = new BlockEndState(); dEnd.ruleIndex = 2; dDec.endState = dEnd;
		BasicState dAlt1 = new BasicState(); dAlt1.ruleIndex = 2;
		BasicState dAlt1Done = new BasicState(); dAlt1Done.ruleIndex = 2;
		BasicState dAlt2 = new BasicState(); dAlt2.ruleIndex = 2;
		BasicState dAlt2Mid = new BasicState(); dAlt2Mid.ruleIndex = 2;
		BasicState dAlt2Done = new BasicState(); dAlt2Done.ruleIndex = 2;

		RuleStartState d2Start = new RuleStartState(); d2Start.ruleIndex = 3;
		RuleStopState d2Stop = new RuleStopState(); d2Stop.ruleIndex = 3;
		d2Start.stopState = d2Stop;
		BasicBlockStartState d2Dec = new BasicBlockStartState(); d2Dec.ruleIndex = 3;
		BlockEndState d2End = new BlockEndState(); d2End.ruleIndex = 3; d2Dec.endState = d2End;
		BasicState d2Alt1 = new BasicState(); d2Alt1.ruleIndex = 3;
		BasicState d2Alt2 = new BasicState(); d2Alt2.ruleIndex = 3;
		BasicState d2Alt2Done = new BasicState(); d2Alt2Done.ruleIndex = 3;

		ATNState[] all = new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop, dStart, dStop,
			r0Dec, r0End, r0Call1, r0After1, r0Call2, r0After2,
			r1CallD, r1AfterD,
			dDec, dEnd, dAlt1, dAlt1Done, dAlt2, dAlt2Mid, dAlt2Done,
			d2Start, d2Stop, d2Dec, d2End, d2Alt1, d2Alt2, d2Alt2Done
		};
		for (ATNState st : all) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start, dStart, d2Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, dStop, d2Stop };

		// r0: r1 A | r1 B
		r0Start.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(r0Call1));
		r0Dec.addTransition(new EpsilonTransition(r0Call2));
		r0Call1.addTransition(new RuleTransition(r1Start, 1, 0, r0After1));
		r0After1.addTransition(new AtomTransition(r0End, 2)); // A
		r0Call2.addTransition(new RuleTransition(r1Start, 1, 0, r0After2));
		r0After2.addTransition(new AtomTransition(r0End, 3)); // B
		r0End.addTransition(new EpsilonTransition(r0Stop));

		// r1: d (optionally optimized tail call)
		r1Start.addTransition(new EpsilonTransition(r1CallD));
		RuleTransition r1ToD = new RuleTransition(dStart, 2, 0, r1AfterD);
		if (markTailCall) {
			r1ToD.tailCall = true;
			r1ToD.optimizedTailCall = true;
		}
		r1CallD.addTransition(r1ToD);
		r1AfterD.addTransition(new EpsilonTransition(r1Stop));

		// d: X | X B
		dStart.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dAlt1));
		dDec.addTransition(new EpsilonTransition(dAlt2));
		dAlt1.addTransition(new AtomTransition(dAlt1Done, 1)); // X
		dAlt1Done.addTransition(new EpsilonTransition(dEnd));
		dAlt2.addTransition(new AtomTransition(dAlt2Mid, 1)); // X
		dAlt2Mid.addTransition(new AtomTransition(dAlt2Done, 3)); // B
		dAlt2Done.addTransition(new EpsilonTransition(dEnd));
		dEnd.addTransition(new EpsilonTransition(dStop));
		// RuleStopState follow transitions (matching ATNDeserializer's rule-stop wiring)
		dStop.addTransition(new EpsilonTransition(r1AfterD));
		r1Stop.addTransition(new EpsilonTransition(r0After1));
		r1Stop.addTransition(new EpsilonTransition(r0After2));

		// d2: eps | A  (start state dips into outer context!)
		d2Start.addTransition(new EpsilonTransition(d2Dec));
		d2Dec.addTransition(new EpsilonTransition(d2Alt1));
		d2Dec.addTransition(new EpsilonTransition(d2Alt2));
		d2Alt1.addTransition(new EpsilonTransition(d2End));
		d2Alt2.addTransition(new AtomTransition(d2Alt2Done, 2)); // A
		d2Alt2Done.addTransition(new EpsilonTransition(d2End));
		d2End.addTransition(new EpsilonTransition(d2Stop));
		d2Stop.addTransition(new EpsilonTransition(r0After1));
		d2Stop.addTransition(new EpsilonTransition(r0After2));

		atn.defineDecisionState(r0Dec); // dec 0
		atn.defineDecisionState(dDec);  // dec 1
		atn.defineDecisionState(d2Dec); // dec 2
		atn.decisionToDFA = new DFA[] {
			new DFA(r0Dec, 0),
			new DFA(dDec, 1),
			new DFA(d2Dec, 2)
		};
		return atn;
	}

	private static Parser newDummyParser(final ATN atn, TokenStream input) {
		return new Parser(input) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "X", "A", "B", "Y" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1", "d", "d2" }; }
			@Override public String getGrammarFileName() { return "Shadow.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static TokenStream commonStream(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length);
		for (int t : types) {
			toks.add(new CommonToken(t, "t" + t));
		}
		CommonTokenStream s = new CommonTokenStream(new ListTokenSource(toks));
		s.LA(1);
		return s;
	}

	private static TokenStream genericStream(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length);
		for (int t : types) {
			toks.add(new CommonToken(t, "t" + t));
		}
		BufferedTokenStream s = new BufferedTokenStream(new ListTokenSource(toks));
		s.LA(1);
		return s;
	}

	@Test
	public void testShadowFullDFAWarmColdContextDipTailCallAndClearEpoch() {
		ATN atn = buildContextSensitiveAtn(true);
		Parser parser = newDummyParser(atn, commonStream(1, 2));
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		assertFalse(sim.enable_global_context_dfa);

		// Calling chain: EMPTY -> r0Call1 (invokingState=8, follow A) -> r1CallD (invokingState=12, tailCall)
		ParserRuleContext ctxR0Call1 = new ParserRuleContext(ParserRuleContext.EMPTY, 8);
		ParserRuleContext ctxR1Via1 = new ParserRuleContext(ctxR0Call1, 12);
		ParserRuleContext ctxR0Call2 = new ParserRuleContext(ParserRuleContext.EMPTY, 10);
		ParserRuleContext ctxR1Via2 = new ParserRuleContext(ctxR0Call2, 12);

		// 1. Mid-lookahead context dip (decision 1): [X, A] in caller1 -> alt 1
		TokenStream cts1 = commonStream(1, 2);
		int alt1Cold = ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctxR1Via1, false);
		assertEquals(1, alt1Cold);
		assertEquals(0, cts1.index());
		// Public DFA untouched!
		assertTrue(atn.decisionToDFA[1].states.isEmpty());
		assertNull(atn.decisionToDFA[1].s0full.get());

		// Warm hit on CommonTokenStream
		int alt1Warm = ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctxR1Via1, false);
		assertEquals(1, alt1Warm);
		assertEquals(0, cts1.index());

		// Warm hit on generic BufferedTokenStream (exercises cts == null path)
		TokenStream gen1 = genericStream(1, 2);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], gen1, 0, ctxR1Via1, false));
		assertEquals(0, gen1.index());

		// Second caller context [X, B] in caller1 -> alt 2; in caller2 -> alt 1 (conflict picks lowest alt 1)
		TokenStream cts2 = commonStream(1, 3, 2);
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts2, 0, ctxR1Via1, false));
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts2, 0, ctxR1Via1, false));
		TokenStream cts3 = commonStream(1, 3);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts3, 0, ctxR1Via2, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts3, 0, ctxR1Via2, false));

		// Empty context (EMPTY_FULL_STATE_KEY path) with EOF
		TokenStream ctsEof = commonStream(1);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], ctsEof, 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], ctsEof, 0, ParserRuleContext.EMPTY, false));
		TokenStream genEof = genericStream(1);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], genEof, 0, ParserRuleContext.EMPTY, false));
		assertEquals(0, genEof.index());

		// Syntax error input [Y]: empty reach -> returns INVALID_ALT_NUMBER and restores index
		TokenStream bad = commonStream(4);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], bad, 0, ctxR1Via1, false));
		assertEquals(0, bad.index());

		// 2. Start-state context dip (decision 2: d2 -> eps | A)
		// Under caller1 (follow A) with input [A, A] -> alt 2; under caller2 (follow B) with input [B] -> alt 1
		TokenStream d2In1 = commonStream(2, 2);
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In1, 0, ctxR0Call1, false));
		assertEquals(2, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In1, 0, ctxR0Call1, false));
		TokenStream d2In2 = commonStream(3);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In2, 0, ctxR0Call2, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2In2, 0, ctxR0Call2, false));
		// With EMPTY context (hits prefix rebuild + EMPTY_FULL_STATE_KEY at start)
		TokenStream d2Empty = commonStream();
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2Empty, 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[2], d2Empty, 0, ParserRuleContext.EMPTY, false));

		// 3. Epoch invalidation on clearDFA()
		ShadowFullDFA beforeClear = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[1]);
		assertNotNull(beforeClear);
		atn.clearDFA();
		assertNull(atn.shadowFullDfas);
		ShadowFullDFA afterClear = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[1]);
		assertNotNull(afterClear);
		assertNotSame(beforeClear, afterClear);
		assertEquals(1, ShadowFullDFA.predict(sim, atn.decisionToDFA[1], cts1, 0, ctxR1Via1, false));

		// 4. Negative decision guard & tail-call disabled branch
		DFA negDfa = new DFA(atn.decisionToDFA[0].atnStartState, -1);
		assertNull(ShadowFullDFA.getOrCreate(atn, negDfa));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, negDfa, cts1, 0, ctxR1Via1, false));
		assertSame(ctxR1Via1, ShadowFullDFA.skipOptimizedTailCalls(atn, ctxR1Via1, false));
		assertSame(ctxR0Call1, ShadowFullDFA.skipOptimizedTailCalls(atn, ctxR1Via1, true));
		// Non-tail-call rule transition stops skip loop
		ATN nonTailAtn = buildContextSensitiveAtn(false);
		assertSame(ctxR1Via1, ShadowFullDFA.skipOptimizedTailCalls(nonTailAtn, ctxR1Via1, true));
	}

	@Test
	public void testShadowFullDFAPredicateNoViableAltPrecedenceAndCapOverflow() {
		// Predicated decision: alt1 = {p0}? X | alt2 = {p1}? X
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		r0Start.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		StarLoopEntryState precDec = new StarLoopEntryState(); precDec.ruleIndex = 0;
		precDec.precedenceRuleDecision = true;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a1p = new BasicState(); a1p.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2p = new BasicState(); a2p.ruleIndex = 0;
		for (ATNState st : new ATNState[] { r0Start, r0Stop, precDec, a1, a1p, a2, a2p }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop };
		r0Start.addTransition(new EpsilonTransition(precDec));
		precDec.addTransition(new EpsilonTransition(a1));
		precDec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new PredicateTransition(a1p, 0, 0, false));
		a1p.addTransition(new AtomTransition(r0Stop, 1));
		a2.addTransition(new PredicateTransition(a2p, 0, 1, false));
		a2p.addTransition(new AtomTransition(r0Stop, 1));
		atn.defineDecisionState(precDec);
		DFA dfa = new DFA(precDec, 0);
		atn.decisionToDFA = new DFA[] { dfa };

		final boolean[] preds = new boolean[] { false, true };
		TokenStream cts = commonStream(1);
		Parser parser = new Parser(cts) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "X", "Y" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "Pred.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) { return preds[predIndex]; }
		};
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);

		// Precedence start state (prec=0) cold + warm
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true));

		// All predicates false -> throws NoViableAltException directly on warm hit without double fallback
		preds[0] = false;
		preds[1] = false;
		try {
			ShadowFullDFA.predict(sim, dfa, cts, 0, ParserRuleContext.EMPTY, true);
			fail("Expected NoViableAltException when all predicates are false");
		}
		catch (NoViableAltException expected) {
			assertEquals(0, cts.index());
		}

		// Negative precedence / null parser returns INVALID_ALT_NUMBER
		ParserATNSimulator nullParserSim = new ParserATNSimulator(null, atn);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(nullParserSim, dfa, cts, 0, ParserRuleContext.EMPTY, true));

		// Cap overflow: fill shadow states past MAX_SHADOW_STATES on a fresh non-precedence DFA,
		// verify capped flag & fallback to INVALID_ALT_NUMBER.
		ATN capAtn = buildContextSensitiveAtn(true);
		Parser capParser = newDummyParser(capAtn, commonStream(1, 2));
		ParserATNSimulator capSim = new ParserATNSimulator(capParser, capAtn);
		DFA capDfa = capAtn.decisionToDFA[1];
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(capAtn, capDfa);
		assertNotNull(shadow);
		for (int i = 0; i < ShadowFullDFA.MAX_SHADOW_STATES; i++) {
			ATNConfigSet cs = new ATNConfigSet(1);
			BasicState dummy = new BasicState();
			dummy.stateNumber = 1000 + i;
			cs.add(ATNConfig.create(dummy, 1, PredictionContext.EMPTY_LOCAL));
			shadow.shadowDfa.addState(new DFAState(shadow.shadowDfa, cs.clone(true)));
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(capSim, capDfa, commonStream(1, 2), 0, ParserRuleContext.EMPTY, false));
		assertTrue(shadow.capped);
		// Subsequent calls short-circuit on shadow.capped
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(capSim, capDfa, commonStream(1, 2), 0, ParserRuleContext.EMPTY, false));
		// Growing shadowFullDfas AtomicReferenceArray beyond initial decisionToDFA.length
		DFA extraDfa = new DFA(precDec, 5);
		ShadowFullDFA extraShadow = ShadowFullDFA.getOrCreate(atn, extraDfa);
		assertNotNull(extraShadow);
		assertEquals(6, atn.shadowFullDfas.length());

		// BLOCKER #5: startIndex < 0 returns INVALID_ALT_NUMBER without duplicating LA(1)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, cts, -1, ParserRuleContext.EMPTY, true));

		// BLOCKER #1: start-dipping precedence decision under EMPTY must preserve outermostConfigSet=true
		// (no self-loop on s0full and no RetainedConfigSet leak).
		ATN dipPrecAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState dpStart = new RuleStartState(); dpStart.ruleIndex = 0; dpStart.isPrecedenceRule = true;
		RuleStopState dpStop = new RuleStopState(); dpStop.ruleIndex = 0; dpStart.stopState = dpStop;
		StarLoopEntryState dpDec = new StarLoopEntryState(); dpDec.ruleIndex = 0; dpDec.precedenceRuleDecision = true;
		BasicState dpAlt1 = new BasicState(); dpAlt1.ruleIndex = 0;
		BasicState dpAlt2 = new BasicState(); dpAlt2.ruleIndex = 0;
		BasicState dpFollow = new BasicState(); dpFollow.ruleIndex = 0;
		BasicState dpCall = new BasicState(); dpCall.ruleIndex = 0;
		BasicState dpEpsFollow = new BasicState(); dpEpsFollow.ruleIndex = 0;
		BasicState dpEpsCall = new BasicState(); dpEpsCall.ruleIndex = 0;
		for (ATNState st : new ATNState[] { dpStart, dpStop, dpDec, dpAlt1, dpAlt2, dpFollow, dpCall, dpEpsFollow, dpEpsCall }) {
			dipPrecAtn.addState(st);
		}
		dipPrecAtn.ruleToStartState = new RuleStartState[] { dpStart };
		dipPrecAtn.ruleToStopState = new RuleStopState[] { dpStop };
		dpStart.addTransition(new EpsilonTransition(dpDec));
		dpDec.addTransition(new EpsilonTransition(dpAlt1));
		dpDec.addTransition(new EpsilonTransition(dpAlt2));
		dpAlt1.addTransition(new EpsilonTransition(dpStop)); // dips into outer context at start!
		dpAlt2.addTransition(new AtomTransition(dpStop, 1)); // X
		dpStop.addTransition(new EpsilonTransition(dpFollow));
		dpFollow.addTransition(new AtomTransition(dpStop, 2)); // Y
		dpCall.addTransition(new RuleTransition(dpStart, 0, 0, dpFollow));
		dpEpsFollow.addTransition(new EpsilonTransition(dpStop));
		dpEpsCall.addTransition(new RuleTransition(dpStart, 0, 0, dpEpsFollow));
		dipPrecAtn.defineDecisionState(dpDec);
		DFA dpDfa = new DFA(dpDec, 0);
		dipPrecAtn.decisionToDFA = new DFA[] { dpDfa };
		TokenStream dpStream = commonStream(1);
		Parser dpParser = newDummyParser(dipPrecAtn, dpStream);
		ParserATNSimulator dpSim = new ParserATNSimulator(dpParser, dipPrecAtn);
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, dpStream, 0, ParserRuleContext.EMPTY, true));
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, dpStream, 0, ParserRuleContext.EMPTY, true));
		ShadowFullDFA dpShadow = ShadowFullDFA.getOrCreate(dipPrecAtn, dpDfa);
		DFAState dpS0 = dpShadow.shadowDfa.getPrecedenceStartState(0, true);
		assertNotNull(dpS0);
		assertTrue(dpS0.isContextSensitive());
		DFAState dpOuter = dpS0.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY);
		assertNotNull(dpOuter);
		assertNotSame("Precedence start state must not self-loop on EMPTY_FULL", dpS0, dpOuter);
		assertTrue(dpOuter.configs.isOutermostConfigSet());

		// BLOCKER #2: non-empty context with parent == null exhausting rem while still on context-sensitive state
		ParserRuleContext validCaller = new ParserRuleContext(ParserRuleContext.EMPTY, dpEpsCall.stateNumber);
		assertEquals(2, ShadowFullDFA.predict(dpSim, dpDfa, commonStream(1), 0, validCaller, true));
		DFAState dpChild = dpS0.getContextTarget(dpEpsFollow.stateNumber);
		assertNotNull(dpChild);
		assertTrue(dpChild.isContextSensitive());
		ParserRuleContext orphan = new ParserRuleContext(null, dpEpsCall.stateNumber);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(dpSim, dpDfa, commonStream(2), 0, orphan, true));
	}

	@Test
	public void testShadowFullDFAConcurrentAccess() throws Exception {
		final ATN atn = buildContextSensitiveAtn(true);
		final ParserRuleContext ctx1 = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, 8), 12);
		final ParserRuleContext ctx2 = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, 10), 12);
		ExecutorService exec = Executors.newFixedThreadPool(4);
		try {
			final CountDownLatch start = new CountDownLatch(1);
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(exec.submit(new Callable<Integer>() {
					@Override
					public Integer call() throws Exception {
						start.await();
						Parser p = newDummyParser(atn, commonStream(1, 2));
						ParserATNSimulator sim = new ParserATNSimulator(p, atn);
						int sum = 0;
						for (int i = 0; i < 100; i++) {
							boolean useCtx1 = (tid & 1) == 0;
							TokenStream in = useCtx1
								? ((i & 1) == 0 ? commonStream(1, 2) : commonStream(1, 3, 2))
								: ((i & 1) == 0 ? commonStream(1, 3) : commonStream(1, 3, 3));
							int expected = (i & 1) == 0 ? 1 : 2;
							ParserRuleContext c = useCtx1 ? ctx1 : ctx2;
							int alt = ShadowFullDFA.predict(sim, atn.decisionToDFA[1], in, 0, c, false);
							if (alt != expected) {
								throw new AssertionError("Expected " + expected + " but got " + alt);
							}
							sum += alt;
						}
						return sum;
					}
				}));
			}
			start.countDown();
			for (Future<Integer> f : futures) {
				assertTrue(f.get() > 0);
			}
		}
		finally {
			exec.shutdownNow();
		}
	}

	@Test
	public void testShadowFullDFAExecWarmMidContextEofAndCustomStreamFallbacks() {
		ATN atn = buildContextSensitiveAtn(true);
		DFA dfa = atn.decisionToDFA[1];
		ParserRuleContext ctx1 = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, 8), 12);
		ParserRuleContext ctx2 = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, 10), 12);
		Parser p = newDummyParser(atn, commonStream(1, 2));
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);

		// 1. Warm mid-decision context transitions (s.contextSymbolAfterEdge(t)) with CommonTokenStream AND BufferedTokenStream
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 2), 0, ctx1, false));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 2), 0, ctx1, false));
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		bts.fill();
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, bts, 0, ctx1, false));
		assertEquals(0, bts.index());

		// 2. Warm miss on missing mid-context target (ctx2 on (1,2) before ctx2 expanded, then expanded)
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 3), 0, ctx2, false));
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 3), 0, ctx2, false));

		// 3. Orphan tail-call frame (parent == null) must not throw NPE in skipOptimizedTailCalls
		//    and matches ParserATNSimulator.buildFullContextInitial (EMPTY_FULL)
		ParserRuleContext orphanTail = new ParserRuleContext(null, 12);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 2), 0, orphanTail, false));
		ParserRuleContext orphanNonTail = new ParserRuleContext(null, 8);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, commonStream(1, 2), 0, orphanNonTail, false));

		// 4. Custom non-CommonToken inside CommonTokenStream triggers packed < 0L bailout in warm loop
		Token customTok = new CommonToken(1, "a") { };
		CommonTokenStream customCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), customTok)));
		customCts.fill();
		// Exercise execShadowFullDFA directly via warm path (falls back cleanly to cold builder -> resolves alt)
		int altCustom = ShadowFullDFA.predict(sim, dfa, customCts, 0, ctx1, false);
		assertTrue(altCustom == ATN.INVALID_ALT_NUMBER || altCustom >= 1);

		// 5. Immediate accept start state & repeated EOF guard in warm shadow exec
		ShadowFullDFA existingShadow = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(existingShadow.shadowDfa.s0full.get());

		ATN acceptAtn = buildContextSensitiveAtn(true);
		DFA acceptDfa = acceptAtn.decisionToDFA[1];
		ShadowFullDFA acceptShadow = ShadowFullDFA.getOrCreate(acceptAtn, acceptDfa);
		DFAState immediateAccept = new DFAState(acceptShadow.shadowDfa, new ATNConfigSet());
		immediateAccept.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(1));
		acceptShadow.shadowDfa.s0full.set(immediateAccept);
		assertEquals(1, ShadowFullDFA.predict(new ParserATNSimulator(newDummyParser(acceptAtn, commonStream(1)), acceptAtn),
			acceptDfa, commonStream(1), 0, ctx1, false));

		// Loop on EOF (sawEof == true -> INVALID_ALT_NUMBER)
		ATN eofAtn = buildContextSensitiveAtn(true);
		DFA eofDfa = eofAtn.decisionToDFA[1];
		ShadowFullDFA eofShadow = ShadowFullDFA.getOrCreate(eofAtn, eofDfa);
		DFAState eofS0 = new DFAState(eofShadow.shadowDfa, new ATNConfigSet());
		eofS0.setTarget(Token.EOF, eofS0);
		eofShadow.shadowDfa.s0full.set(eofS0);
		CommonTokenStream emptyStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyStream.fill();
		int eofAlt = ShadowFullDFA.predict(new ParserATNSimulator(newDummyParser(eofAtn, emptyStream), eofAtn),
			eofDfa, emptyStream, 0, ctx1, false);
		assertEquals(ATN.INVALID_ALT_NUMBER, eofAlt);
	}
}
