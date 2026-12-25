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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 coverage tests for {@link ATNDeserializationOptimizer},
 * {@link ATNDeserializer}, {@link ATNSerializer}, {@link ATN},
 * {@link ATNCacheSupport}, {@link ATNState}, and {@link WildcardTransition}.
 */
public class TestCovIter1RuntimeAtnSerialization {

	@Test
	public void testATNDeserializationOptimizerEdgePaths() throws Exception {
		// 1. generateRuleBypassTransitions on precedence rule with non-LoopEndState -> throws UOE (L56-70)
		ATN badPrec = new ATN(ATNType.PARSER, 2);
		RuleStartState pr0 = new RuleStartState();
		pr0.isPrecedenceRule = true;
		pr0.ruleIndex = 0;
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.ruleIndex = 0;
		BasicState notLoopEnd = new BasicState();
		notLoopEnd.ruleIndex = 0;
		RuleStopState pe0 = new RuleStopState();
		pe0.ruleIndex = 0;
		pr0.stopState = pe0;
		badPrec.addState(null);
		badPrec.addState(pr0);
		badPrec.addState(sle);
		badPrec.addState(notLoopEnd);
		badPrec.addState(pe0);
		sle.addTransition(new EpsilonTransition(notLoopEnd));
		badPrec.ruleToStartState = new RuleStartState[] { pr0 };
		badPrec.ruleToStopState = new RuleStopState[] { pe0 };
		try {
			ATNDeserializationOptimizer.generateRuleBypassTransitions(badPrec);
			fail("Expected UnsupportedOperationException for malformed precedence rule");
		}
		catch (UnsupportedOperationException expected) {
		}

		// 2. inlineSetRules with Wildcard/Range/Set & non-RuleTransition prefix (L195-265)
		ATN inlineAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState cStart = new RuleStartState();
		BasicState cMulti = new BasicState();
		BasicState cAfterWild = new BasicState();
		BasicState cAfterRange = new BasicState();
		BasicState cAfterSet = new BasicState();
		RuleStopState cStop = new RuleStopState();
		for (ATNState st : new ATNState[] { cStart, cMulti, cAfterWild, cAfterRange, cAfterSet, cStop }) {
			st.ruleIndex = 0;
			inlineAtn.addState(st);
		}
		cStart.stopState = cStop;

		// Rule 1: Wildcard -> wPost -eps-> wStop (L205-208)
		RuleStartState wStart = new RuleStartState(); wStart.ruleIndex = 1;
		BasicState wPost = new BasicState(); wPost.ruleIndex = 1;
		RuleStopState wStop = new RuleStopState(); wStop.ruleIndex = 1;
		wStart.stopState = wStop;
		inlineAtn.addState(wStart); inlineAtn.addState(wPost); inlineAtn.addState(wStop);
		wStart.addTransition(new WildcardTransition(wPost));
		wPost.addTransition(new EpsilonTransition(wStop));

		// Rule 2: Range -> rgPost -eps-> rgStop (inlined L257)
		RuleStartState rgStart = new RuleStartState(); rgStart.ruleIndex = 2;
		BasicState rgPost = new BasicState(); rgPost.ruleIndex = 2;
		RuleStopState rgStop = new RuleStopState(); rgStop.ruleIndex = 2;
		rgStart.stopState = rgStop;
		inlineAtn.addState(rgStart); inlineAtn.addState(rgPost); inlineAtn.addState(rgStop);
		rgStart.addTransition(new RangeTransition(rgPost, 2, 5));
		rgPost.addTransition(new EpsilonTransition(rgStop));

		// Rule 3: Set -> stPost -eps-> stStop (inlined L261)
		RuleStartState stStart = new RuleStartState(); stStart.ruleIndex = 3;
		BasicState stPost = new BasicState(); stPost.ruleIndex = 3;
		RuleStopState stStop = new RuleStopState(); stStop.ruleIndex = 3;
		stStart.stopState = stStop;
		inlineAtn.addState(stStart); inlineAtn.addState(stPost); inlineAtn.addState(stStop);
		stStart.addTransition(new SetTransition(stPost, IntervalSet.of(6, 8)));
		stPost.addTransition(new EpsilonTransition(stStop));

		cStart.addTransition(new EpsilonTransition(cMulti));
		cMulti.addTransition(new ActionTransition(cStop, 0, 0, false));
		cMulti.addTransition(new RuleTransition(wStart, 1, 0, cAfterWild));
		cMulti.addTransition(new RuleTransition(rgStart, 2, 0, cAfterRange));
		cMulti.addTransition(new RuleTransition(stStart, 3, 0, cAfterSet));
		cAfterWild.addTransition(new EpsilonTransition(cStop));
		cAfterRange.addTransition(new EpsilonTransition(cStop));
		cAfterSet.addTransition(new EpsilonTransition(cStop));

		inlineAtn.ruleToStartState = new RuleStartState[] { cStart, wStart, rgStart, stStart };
		inlineAtn.ruleToStopState = new RuleStopState[] { cStop, wStop, rgStop, stStop };

		Method inlineM = ATNDeserializationOptimizer.class.getDeclaredMethod("inlineSetRules", ATN.class);
		inlineM.setAccessible(true);
		int inlined = ((Integer) inlineM.invoke(null, inlineAtn)).intValue();
		assertEquals(2, inlined);

		// 3. combineChainedEpsilons self-loop target skip & duplicate target dedup
		ATN epsAtn = new ATN(ATNType.PARSER, 2);
		BasicState e1 = new BasicState(); e1.ruleIndex = 0;
		BasicState e2 = new BasicState(); e2.ruleIndex = 0;
		BasicState e3 = new BasicState(); e3.ruleIndex = 0;
		epsAtn.addState(e1); epsAtn.addState(e2); epsAtn.addState(e3);
		e1.addTransition(new EpsilonTransition(e2));
		e1.addTransition(new EpsilonTransition(e3));
		e1.addTransition(new EpsilonTransition(e3));
		e2.addTransition(new EpsilonTransition(e1));
		e2.addTransition(new EpsilonTransition(e3));
		Method combineM = ATNDeserializationOptimizer.class.getDeclaredMethod("combineChainedEpsilons", ATN.class);
		combineM.setAccessible(true);
		assertTrue(((Integer) combineM.invoke(null, epsAtn)).intValue() >= 0);

		// 4. optimizeSets skips NotSetTransition alternatives cleanly
		ATN notSetAtn = new ATN(ATNType.PARSER, 4);
		BasicBlockStartState nsDec = new BasicBlockStartState(); nsDec.ruleIndex = 0;
		BasicState ns1 = new BasicState(); ns1.ruleIndex = 0;
		BasicState ns2 = new BasicState(); ns2.ruleIndex = 0;
		BlockEndState nsEnd = new BlockEndState(); nsEnd.ruleIndex = 0;
		nsDec.endState = nsEnd; nsEnd.startState = nsDec;
		notSetAtn.addState(nsDec); notSetAtn.addState(ns1); notSetAtn.addState(ns2); notSetAtn.addState(nsEnd);
		nsDec.addTransition(new EpsilonTransition(ns1));
		ns1.addTransition(new NotSetTransition(nsEnd, IntervalSet.of(1)));
		nsDec.addTransition(new EpsilonTransition(ns2));
		ns2.addTransition(new NotSetTransition(nsEnd, IntervalSet.of(2)));
		notSetAtn.defineDecisionState(nsDec);
		Method optSetsM = ATNDeserializationOptimizer.class.getDeclaredMethod("optimizeSets", ATN.class, boolean.class);
		optSetsM.setAccessible(true);
		assertEquals(0, ((Integer) optSetsM.invoke(null, notSetAtn, false)).intValue());

		// 5. TailCallScratch nextStamp wrap, markVisited growth, testTailCallDfs non-epsilon & stack growth
		Class<?> tcCls = Class.forName("org.antlr.v4.runtime.atn.ATNDeserializationOptimizer$TailCallScratch");
		Constructor<?> tcCtor = tcCls.getDeclaredConstructor(int.class);
		tcCtor.setAccessible(true);
		Object scratch = tcCtor.newInstance(4);
		Field stampF = tcCls.getDeclaredField("stamp");
		stampF.setAccessible(true);
		stampF.setInt(scratch, -1);
		Method nextStampM = tcCls.getDeclaredMethod("nextStamp");
		nextStampM.setAccessible(true);
		assertEquals(1, ((Integer) nextStampM.invoke(scratch)).intValue());

		Method markVisM = tcCls.getDeclaredMethod("markVisited", int.class, int.class);
		markVisM.setAccessible(true);
		assertTrue((Boolean) markVisM.invoke(scratch, 50, 1));
		assertFalse((Boolean) markVisM.invoke(scratch, 50, 1));

		Method testDfsM = ATNDeserializationOptimizer.class.getDeclaredMethod(
			"testTailCallDfs", ATNState.class, boolean.class, tcCls);
		testDfsM.setAccessible(true);
		BasicState fanOut = new BasicState(); fanOut.stateNumber = 0;
		RuleStopState stopOk = new RuleStopState(); stopOk.stateNumber = 1;
		for (int i = 0; i < 20; i++) {
			BasicState leaf = new BasicState();
			leaf.stateNumber = 2 + i;
			leaf.addTransition(new EpsilonTransition(stopOk));
			fanOut.addTransition(new EpsilonTransition(leaf));
		}
		assertTrue((Boolean) testDfsM.invoke(null, fanOut, false, scratch));

		BasicState nonEps = new BasicState(); nonEps.stateNumber = 30;
		nonEps.addTransition(new AtomTransition(stopOk, 1));
		assertFalse((Boolean) testDfsM.invoke(null, nonEps, false, scratch));

		Method testFastM = ATNDeserializationOptimizer.class.getDeclaredMethod("testTailCallFast", RuleTransition.class, boolean.class);
		testFastM.setAccessible(true);
		BasicState f1 = new BasicState();
		f1.addTransition(new EpsilonTransition(nonEps));
		RuleTransition rt = new RuleTransition(cStart, 0, 0, f1);
		assertEquals(0, ((Integer) testFastM.invoke(null, rt, false)).intValue());
	}

	@Test
	public void testATNDeserializerSerializerATNAndCacheSupportEdges() throws Exception {
		ATN lexAtn = ATNTestHelpers.buildLexerWithModesAndActions();
		try {
			ATNSerializer.getSerializedAsChars(lexAtn, Collections.<String>emptyList());
			fail("Expected UnsupportedOperationException for maxTokenType > 65535");
		}
		catch (UnsupportedOperationException expected) {
		}

		ATN bmpLex = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		BasicState lm = new BasicState(); lm.ruleIndex = 0;
		RuleStopState le0 = new RuleStopState(); le0.ruleIndex = 0;
		lr0.stopState = le0;
		bmpLex.addState(ts); bmpLex.addState(lr0); bmpLex.addState(lm); bmpLex.addState(le0);
		ts.addTransition(new EpsilonTransition(lr0));
		lr0.addTransition(new AtomTransition(lm, 'a'));
		lm.addTransition(new ActionTransition(le0, 0, 0, false));
		bmpLex.ruleToStartState = new RuleStartState[] { lr0 };
		bmpLex.ruleToStopState = new RuleStopState[] { le0 };
		bmpLex.ruleToTokenType = new int[] { 1 };
		bmpLex.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		bmpLex.defineMode("DEFAULT_MODE", ts);
		bmpLex.clearDFA();

		char[] serialized = ATNSerializer.getSerializedAsChars(bmpLex, Collections.<String>emptyList());
		ATNDeserializer deser = new ATNDeserializer();
		ATN verified = deser.deserialize(serialized);
		assertNotNull(verified);

		ATN nullStateAtn = ATNTestHelpers.buildParserAB();
		nullStateAtn.states.add(null);
		deser.verifyATN(nullStateAtn);

		ATN nonEpsDec = ATNTestHelpers.buildParserAorB();
		try {
			deser.verifyATN(nonEpsDec);
			fail("Expected IllegalStateException for non-epsilon decision transitions");
		}
		catch (IllegalStateException expected) {
		}

		char[] badActionSer = serialized.clone();
		badActionSer[badActionSer.length - 3] = 999;
		try {
			deser.deserialize(badActionSer);
			fail("Expected IllegalArgumentException for invalid LexerActionType ordinal");
		}
		catch (IllegalArgumentException expected) {
		}

		String decoded = ATNSerializer.getDecoded(bmpLex, null, null);
		assertNotNull(decoded);
		String decodedShort = ATNSerializer.getDecoded(bmpLex, Collections.<String>emptyList(), Collections.<String>emptyList());
		assertNotNull(decodedShort);
		WildcardTransition wt = new WildcardTransition(lexAtn.states.get(0));
		assertFalse(wt.matches(999, 1, 10));
		assertTrue(wt.matches(5, 1, 10));

		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ATNStaticSummary sum1 = pAtn.getStaticSummary();
		assertNotNull(sum1);
		pAtn.invalidateClosureTables();
		ATNStaticSummary sum2 = pAtn.getStaticSummary();
		assertNotNull(sum2);

		ContextIdentityMap visited = new ContextIdentityMap(8);
		PredictionContext sc = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext cached = pAtn.getCachedContext(sc, visited);
		assertNotNull(cached);
		assertSame(cached, pAtn.getCachedContext(sc, visited));

		assertNotNull(pAtn.getExpectedTokens(0, ParserRuleContext.EMPTY));

		// ATNCacheSupport edge paths
		assertNotNull(ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, -1, new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet()), 0));

		ATN.PrecedenceTable pt = new ATN.PrecedenceTable(new byte[10], 5, 2, true);
		ATN.PrecedenceTable[] sharedArr = new ATN.PrecedenceTable[] { pt };
		ATNStaticSummary fakeSummary = new ATNStaticSummary(
			pAtn.structuralEpoch(), 1, 0, 1, 5, 1, 0, 0, 0, null, null, null, null, false, null, sharedArr);
		pAtn.precedenceLL1 = fakeSummary.sharedPrecedenceTemplates();
		ATNCacheSupport.mergePrecedenceFromSummary(pAtn, fakeSummary);
		assertSame(pt, pAtn.precedenceLL1[0]);
		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { pt, null };
		ATNStaticSummary fakeSummary2 = new ATNStaticSummary(
			pAtn.structuralEpoch(), 1, 0, 1, 5, 1, 0, 0, 0, null, null, null, null, false, null, new ATN.PrecedenceTable[] { pt, null });
		ATNCacheSupport.mergePrecedenceFromSummary(pAtn, fakeSummary2);
		assertSame(pt, pAtn.precedenceLL1[0]);

		pt.data[1] = 2;
		ATNCacheSupport.cachePrecedenceAlt(pAtn, 0, 0, 1, 2);
		assertEquals(2, pt.data[1]);

		ATNCacheSupport.initContextCache(pAtn);
		assertNotNull(ATNCacheSupport.initContextCache(pAtn));

		for (Method m : ATNCacheSupport.class.getDeclaredMethods()) {
			if (m.getParameterTypes().length == 3 && m.getParameterTypes()[0] == IntervalSet.class) {
				m.setAccessible(true);
				long[] bits = new long[2];
				m.invoke(null, null, bits, 0);
				assertEquals(0L, bits[0]);
			}
		}

		BasicState callSt = new BasicState();
		callSt.ruleIndex = 0;
		pAtn.addState(callSt);
		callSt.addTransition(new RuleTransition(pAtn.ruleToStartState[0], 0, 0, pAtn.ruleToStopState[0]));
		ParserATNSimulator pSim = new ParserATNSimulator(pAtn);
		pSim.optimize_tail_calls = true;
		int[] retTable = new int[pAtn.states.size()];
		java.util.Arrays.fill(retTable, Integer.MIN_VALUE);
		ParserRuleContext ctxMin = new ParserRuleContext(ParserRuleContext.EMPTY, callSt.stateNumber);
		assertSame(ctxMin, ATNCacheSupport.skipOptimizedTailCallsFast(pSim, retTable, ctxMin));
	}
}
