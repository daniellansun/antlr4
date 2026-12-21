/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 4 ATN components:
 * {@link LexerAcyclicRuleAnalyzer} (real + synthetic ATNs, fragment calls,
 * cache invalidation), {@link ParserATNSimulator#isDirectPrecEligible},
 * and {@link ProfilingATNSimulator#adaptivePredict} single-token and
 * multi-token warm SLL fast paths.
 */
public class TestWave4AtnCoverage {

	private static <T extends ATNState> T addState(ATN atn, T st) {
		st.atn = atn;
		st.stateNumber = atn.states.size();
		atn.addState(st);
		return st;
	}

	private static RuleStartState newRule(ATN atn, int ruleIndex) {
		RuleStartState start = addState(atn, new RuleStartState());
		RuleStopState stop = addState(atn, new RuleStopState());
		start.ruleIndex = ruleIndex;
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		atn.ruleToStartState[ruleIndex] = start;
		atn.ruleToStopState[ruleIndex] = stop;
		return start;
	}

	private static void finalizeAtn(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
	}

	@Test
	public void testLexerAcyclicRuleAnalyzerAcyclicCyclicFragmentsAndCacheInvalidation() {
		// Non-lexer ATN returns null
		ATN parserAtn = new ATN(ATNType.PARSER, 1);
		assertNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(parserAtn));

		// Empty lexer ATN returns null
		ATN emptyLex = new ATN(ATNType.LEXER, 1);
		assertNull(LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(emptyLex));

		// Lexer ATN with:
		//  rule 0: acyclic keyword 'i' 'f'
		//  rule 1: cyclic loop [a-z]+ (intermediate states intentionally left with ruleIndex == 0!)
		//  rule 2: acyclic fragment 'x' 'y'
		//  rule 3: rule calling acyclic fragment 2
		//  rule 4: rule calling cyclic rule 1 via RuleTransition
		ATN atn = new ATN(ATNType.LEXER, 5);
		atn.ruleToStartState = new RuleStartState[5];
		atn.ruleToStopState = new RuleStopState[5];
		atn.ruleToTokenType = new int[] { 1, 2, 0, 3, 4 };

		TokensStartState modeStart = addState(atn, new TokensStartState());
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		// Rule 0: 'i' 'f'
		RuleStartState r0 = newRule(atn, 0);
		BasicState r0mid = addState(atn, new BasicState());
		r0.addTransition(new AtomTransition(r0mid, 'i'));
		r0mid.addTransition(new AtomTransition(r0.stopState, 'f'));
		modeStart.addTransition(new EpsilonTransition(r0));

		// Rule 1: [a-z]+ with synthetic unset ruleIndex == 0 on inner states
		RuleStartState r1 = newRule(atn, 1);
		PlusBlockStartState blk = addState(atn, new PlusBlockStartState());
		BlockEndState end = addState(atn, new BlockEndState());
		PlusLoopbackState loop = addState(atn, new PlusLoopbackState());
		blk.endState = end;
		blk.loopBackState = loop;
		atn.defineDecisionState(loop);
		r1.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new RangeTransition(end, 'a', 'z'));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(r1.stopState));
		modeStart.addTransition(new EpsilonTransition(r1));

		// Rule 2: acyclic fragment 'x' 'y'
		RuleStartState r2 = newRule(atn, 2);
		BasicState r2mid = addState(atn, new BasicState());
		r2.addTransition(new AtomTransition(r2mid, 'x'));
		r2mid.addTransition(new AtomTransition(r2.stopState, 'y'));

		// Rule 3: calls acyclic fragment r2 then 'z'
		RuleStartState r3 = newRule(atn, 3);
		BasicState r3follow = addState(atn, new BasicState());
		r3.addTransition(new RuleTransition(r2, 2, 0, r3follow));
		r3follow.addTransition(new AtomTransition(r3.stopState, 'z'));
		modeStart.addTransition(new EpsilonTransition(r3));

		// Rule 4: calls cyclic rule r1
		RuleStartState r4 = newRule(atn, 4);
		BasicState r4follow = addState(atn, new BasicState());
		r4.addTransition(new RuleTransition(r1, 1, 0, r4follow));
		r4follow.addTransition(new AtomTransition(r4.stopState, '!'));
		modeStart.addTransition(new EpsilonTransition(r4));

		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };
		finalizeAtn(atn);

		boolean[] acyc = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(atn);
		assertNotNull(acyc);
		assertSame("Second call at same structuralEpoch must return cached array",
			acyc, LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(atn));

		assertTrue("Keyword start state must be acyclic", acyc[r0.stateNumber]);
		assertTrue("Keyword mid state must be acyclic", acyc[r0mid.stateNumber]);
		assertTrue("Acyclic fragment start must be acyclic", acyc[r2.stateNumber]);
		assertTrue("Rule calling acyclic fragment must be acyclic", acyc[r3.stateNumber]);

		assertFalse("Cyclic loop start must NOT be acyclic", acyc[r1.stateNumber]);
		assertFalse("Cyclic inner state with ruleIndex==0 must NOT be acyclic", acyc[blk.stateNumber]);
		assertFalse("Cyclic loop back must NOT be acyclic", acyc[loop.stateNumber]);
		assertFalse("Rule calling cyclic fragment must NOT be acyclic", acyc[r4.stateNumber]);
		assertFalse("ModeStart reaching cyclic rule must NOT be acyclic", acyc[modeStart.stateNumber]);

		// Verify hasPureAcyclicAlt with pure acyclic vs mixed acyclic+cyclic configs in same alt
		ATNConfigSet pureSet = new ATNConfigSet();
		pureSet.add(ATNConfig.create(r0mid, 1, PredictionContext.EMPTY_LOCAL));
		pureSet.add(ATNConfig.create(blk, 2, PredictionContext.EMPTY_LOCAL));
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(pureSet, pureSet.size(), acyc));

		ATNConfigSet mixedSameAlt = new ATNConfigSet();
		mixedSameAlt.add(ATNConfig.create(r0mid, 1, PredictionContext.EMPTY_LOCAL));
		mixedSameAlt.add(ATNConfig.create(blk, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(mixedSameAlt, mixedSameAlt.size(), acyc));

		// Non-empty context (inside fragment call) is not root-acyclic
		ATNConfigSet nonEmptyCtx = new ATNConfigSet();
		nonEmptyCtx.add(ATNConfig.create(r2mid, 1, PredictionContext.EMPTY_LOCAL.getChild(r3follow.stateNumber)));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(nonEmptyCtx, nonEmptyCtx.size(), acyc));

		// invalidateClosureTables clears cache and recomputes cleanly
		atn.invalidateClosureTables();
		assertNull(atn.lexerAcyclicRules);
		boolean[] recomputed = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(atn);
		assertNotSame(acyc, recomputed);
		assertTrue(recomputed[r0.stateNumber]);
		assertFalse(recomputed[blk.stateNumber]);
	}

	@Test
	public void testIsDirectPrecEligibleAndProfilingWarmSllFastPath() {
		// Grammar: start : (T1 T2 | T1 T3 | T2) ;
		// Tests 1-token warm SLL (T2 -> alt 3) AND 2-token warm SLL (T1 T2 -> alt 1, T1 T3 -> alt 2)
		ATN pAtn = new ATN(ATNType.PARSER, 4);
		pAtn.ruleToStartState = new RuleStartState[1];
		pAtn.ruleToStopState = new RuleStopState[1];
		RuleStartState r0 = newRule(pAtn, 0);
		BasicBlockStartState dec = addState(pAtn, new BasicBlockStartState());
		BlockEndState end = addState(pAtn, new BlockEndState());
		dec.endState = end;
		pAtn.defineDecisionState(dec);
		r0.addTransition(new EpsilonTransition(dec));

		// Alt 1: T1 T2
		BasicState a1a = addState(pAtn, new BasicState());
		BasicState a1b = addState(pAtn, new BasicState());
		dec.addTransition(new EpsilonTransition(a1a));
		a1a.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(end, 2));

		// Alt 2: T1 T3
		BasicState a2a = addState(pAtn, new BasicState());
		BasicState a2b = addState(pAtn, new BasicState());
		dec.addTransition(new EpsilonTransition(a2a));
		a2a.addTransition(new AtomTransition(a2b, 1));
		a2b.addTransition(new AtomTransition(end, 3));

		// Alt 3: T2 (1-token accept)
		BasicState a3a = addState(pAtn, new BasicState());
		dec.addTransition(new EpsilonTransition(a3a));
		a3a.addTransition(new AtomTransition(end, 2));

		end.addTransition(new EpsilonTransition(r0.stopState));
		pAtn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		finalizeAtn(pAtn);

		// 1. ParserATNSimulator.isDirectPrecEligible under all mode & flag combinations
		ParserATNSimulator baseSim = new ParserATNSimulator(pAtn);
		assertTrue(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.SLL);
		assertTrue(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.setPredictionMode(PredictionMode.LL);
		assertTrue(baseSim.isDirectPrecEligible());
		baseSim.reportAmbiguities = true;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.reportAmbiguities = false;
		baseSim.force_global_context = true;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.force_global_context = false;
		baseSim.optimize_ll1 = false;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.optimize_ll1 = true;
		baseSim.always_try_local_context = false;
		assertFalse(baseSim.isDirectPrecEligible());
		baseSim.always_try_local_context = true;
		assertTrue(baseSim.isDirectPrecEligible());

		// 2. ProfilingATNSimulator.adaptivePredict (isDirectPrecEligible == false; warm 1-tok + multi-tok SLL)
		CommonTokenStream initStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>"))));
		Parser dummyParser = new Parser(initStream) {
			@Override public String[] getTokenNames() { return new String[] { "", "T1", "T2", "T3" }; }
			@Override public String[] getRuleNames() { return new String[] { "start" }; }
			@Override public String getGrammarFileName() { return "Test.g4"; }
			@Override public ATN getATN() { return pAtn; }
		};
		dummyParser.setInterpreter(new ParserATNSimulator(dummyParser, pAtn));
		ProfilingATNSimulator prof = new ProfilingATNSimulator(dummyParser);
		dummyParser.setInterpreter(prof);
		prof.setPredictionMode(PredictionMode.SLL);
		assertFalse("ProfilingATNSimulator must never be direct-prec eligible", prof.isDirectPrecEligible());

		// Cold-populate DFA on alt 3 (1-tok), alt 1 (2-tok), alt 2 (2-tok)
		CommonTokenStream s3 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>"))));
		s3.fill(); s3.seek(0);
		assertEquals(3, prof.adaptivePredict(s3, 0, ParserRuleContext.emptyContext()));

		CommonTokenStream s1 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>"))));
		s1.fill(); s1.seek(0);
		assertEquals(1, prof.adaptivePredict(s1, 0, ParserRuleContext.emptyContext()));

		CommonTokenStream s2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(3, "c"), new CommonToken(Token.EOF, "<EOF>"))));
		s2.fill(); s2.seek(0);
		assertEquals(2, prof.adaptivePredict(s2, 0, ParserRuleContext.emptyContext()));

		// Warm 1-token profiling hit directly inside ProfilingATNSimulator.adaptivePredict
		s3.seek(0);
		assertEquals(3, prof.adaptivePredict(s3, 0, ParserRuleContext.emptyContext()));
		assertNotNull("Lazy currentState snapshot must materialize cleanly", prof.getCurrentState());

		// Warm multi-token profiling hit via finishProfileWarmSllMulti
		s1.seek(0);
		assertEquals(1, prof.adaptivePredict(s1, 0, ParserRuleContext.emptyContext()));
		s2.seek(0);
		assertEquals(2, prof.adaptivePredict(s2, 0, ParserRuleContext.emptyContext()));

		DecisionInfo info = prof.getDecisionInfo()[0];
		assertEquals(6, info.invocations);
		assertEquals(1, info.SLL_MinLook);
		assertEquals(2, info.SLL_MaxLook);
		assertTrue(info.SLL_TotalLook >= 9);
	}
}
