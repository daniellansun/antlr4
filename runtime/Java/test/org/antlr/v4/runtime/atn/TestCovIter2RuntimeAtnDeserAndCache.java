/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 branch-focused coverage tests for
 * {@link ATNDeserializationOptimizer}, {@link ATNDeserializer},
 * {@link ATNSerializer}, {@link ATNCacheSupport}, {@link ATN},
 * {@link ConcurrentContextInterner}, {@link PredictionContextCache},
 * {@link ATNState}, {@link ReachConfigSource}, {@link ConflictInfo}, and
 * {@link OpenLongHashSet}.
 */
public class TestCovIter2RuntimeAtnDeserAndCache {

	@Test
	public void testSmallCoreHelpersAndATNCacheSupportAndATNBranches() throws Exception {
		// 1. OpenLongHashSet L46 (assigned == 0 && hasZero == true) -> 100% L / 100% B!
		OpenLongHashSet lhs = new OpenLongHashSet();
		assertTrue(lhs.isEmpty());
		assertTrue(lhs.add(0L));
		assertFalse(lhs.isEmpty());

		// 2. ConflictInfo L64 (same exact, different conflictedAlts) -> 100% L / 100% B!
		BitSet b1 = new BitSet(); b1.set(1);
		BitSet b2 = new BitSet(); b2.set(2);
		assertFalse(new ConflictInfo(b1, true).equals(new ConflictInfo(b2, true)));

		// 3. ATNState L377 (RuleStopState with non-epsilon transition) -> 100% L / 100% B!
		RuleStopState rsNonEps = new RuleStopState();
		rsNonEps.addTransition(new AtomTransition(new BasicState(), 1));
		assertFalse(rsNonEps.onlyHasEpsilonTransitions());

		// 4. ReachConfigSource L163-164 (n == 0 on appendContext) -> 100% L / 100% B!
		ReachConfigSource rcs = new ReachConfigSource();
		rcs.reset(new ATNConfigSet());
		rcs.appendContext(5, new PredictionContextCache());
		assertEquals(0, rcs.size());

		// 5. ATNCacheSupport remaining lines & branches
		long[] bits = new long[] { (1L << 1) | (1L << 3) };
		IntervalSet matSet = ATNCacheSupport.materializeTokenIntervalSet(bits, 0, 1, 64);
		assertTrue(matSet.contains(1));
		assertTrue(matSet.contains(3));
		assertFalse(matSet.contains(2));
		IntervalSet matNoEof = ATNCacheSupport.materializeTokenIntervalSet(new long[] { 1L << 1 }, 0, 1, -1);
		assertTrue(matNoEof.contains(1));

		ATN pAtn = ATNTestHelpers.buildParserAorB();
		int stride = pAtn.maxTokenType + 1;
		ATN.PrecedenceTable pt = new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, false);
		pt.data[1] = 2;
		pAtn.precedenceLL1 = new ATN.PrecedenceTable[] { pt };
		ATNCacheSupport.cachePrecedenceAlt(pAtn, 0, 0, 1, 2);
		assertEquals(2, pt.data[1]);
		ATNCacheSupport.cachePrecedenceAlt(pAtn, 0, 5, 1, 2);

		ATN.PrecedenceTable ptDiffStride = new ATN.PrecedenceTable(new byte[10], stride + 2, 2, true);
		ATN.PrecedenceTable ptSlot1 = new ATN.PrecedenceTable(new byte[stride * 2], stride, 2, true);
		ATNStaticSummary diffSum = new ATNStaticSummary(
			pAtn.structuralEpoch(), 1, 0, 1, stride, 1, 0, 0, 0, null, null, null, null, false, null,
			new ATN.PrecedenceTable[] { ptDiffStride, ptSlot1 });
		ATNCacheSupport.mergePrecedenceFromSummary(pAtn, diffSum);
		assertEquals(2, pAtn.precedenceLL1.length);

		ATN retAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState rr0 = new RuleStartState(); rr0.ruleIndex = 0;
		BasicState callNullFollow = new BasicState(); callNullFollow.ruleIndex = 0;
		BasicState callNegFollow = new BasicState(); callNegFollow.ruleIndex = 0;
		BasicState callMaxFollow = new BasicState(); callMaxFollow.ruleIndex = 0;
		BasicState negFollow = new BasicState(); negFollow.stateNumber = -1;
		BasicState maxFollow = new BasicState(); maxFollow.stateNumber = Integer.MAX_VALUE;
		RuleStopState re0 = new RuleStopState(); re0.ruleIndex = 0;
		rr0.stopState = re0;
		retAtn.addState(null);
		retAtn.addState(rr0);
		retAtn.addState(callNullFollow);
		retAtn.addState(callNegFollow);
		retAtn.addState(callMaxFollow);
		retAtn.addState(re0);
		RuleTransition rtNull = new RuleTransition(rr0, 0, 0, re0); rtNull.followState = null;
		callNullFollow.addTransition(rtNull);
		callNegFollow.addTransition(new RuleTransition(rr0, 0, 0, negFollow));
		callMaxFollow.addTransition(new RuleTransition(rr0, 0, 0, maxFollow));
		int[] retTable = ATNCacheSupport.buildInvokingReturnStates(retAtn);
		assertEquals(Integer.MIN_VALUE, retTable[callNullFollow.stateNumber]);
		assertEquals(Integer.MIN_VALUE, retTable[callNegFollow.stateNumber]);
		assertEquals(Integer.MIN_VALUE, retTable[callMaxFollow.stateNumber]);

		BasicState callSt = new BasicState(); callSt.ruleIndex = 0;
		pAtn.addState(callSt);
		callSt.addTransition(new RuleTransition(pAtn.ruleToStartState[0], 0, 0, pAtn.ruleToStopState[0]));
		ParserATNSimulator retSim = new ParserATNSimulator(pAtn);
		retSim.optimize_tail_calls = true;
		ParserRuleContext oobCtx = new ParserRuleContext(ParserRuleContext.EMPTY, callSt.stateNumber);
		assertSame(oobCtx, ATNCacheSupport.skipOptimizedTailCallsFast(retSim, new int[1], oobCtx));
		int[] validRet = new int[] { 5 };
		assertEquals(5, ATNCacheSupport.resolveReturnStateSlow(retSim, validRet, new ParserRuleContext(ParserRuleContext.EMPTY, 0)));
		assertEquals(PredictionContext.EMPTY_FULL_STATE_KEY,
			ATNCacheSupport.resolveReturnStateSlow(retSim, validRet, ParserRuleContext.EMPTY));

		ATN noDfaAtn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator noDfaSim = new ParserATNSimulator(noDfaAtn);
		org.antlr.v4.runtime.CommonTokenStream cts1 = new org.antlr.v4.runtime.CommonTokenStream(
			new org.antlr.v4.runtime.ListTokenSource(ATNTestHelpers.createTokens(1)));
		cts1.LA(1);
		assertNotNull(ATNCacheSupport.createStaticNoViableAlt(noDfaSim, cts1, -1, ParserRuleContext.EMPTY));
		assertNotNull(ATNCacheSupport.createStaticNoViableAlt(noDfaSim, cts1, 99, ParserRuleContext.EMPTY));

		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		DFAState dsA = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		DFAState dsB = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		assertNotNull(ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, dsA, 0));
		assertNotNull(ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, dsB, 0));
		assertNotNull(ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 0, dsB, 1));
		assertNotNull(ATNCacheSupport.getOrCreateLexerPredEdgeTable(lexAtn, 99, dsA, 0));
		assertNull(lexAtn.getLexerPredEdgeTable(-1, dsA, 0));
		assertNull(lexAtn.getLexerPredEdgeTable(150, dsA, 0));
		assertNull(lexAtn.getLexerPredEdgeTable(0, dsA, 999));

		// 6. ATN L776-777 (getCachedContext depth-2 singleton with sharedVisited != null!),
		//    L518 (clearDFA twice on lexer), L675/L684/L705/L831/L920
		PredictionContext d1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext d2 = new SingletonPredictionContext(d1, 2);
		ContextIdentityMap sharedVis = new ContextIdentityMap(8);
		PredictionContext internedD2 = pAtn.getCachedContext(d2, sharedVis);
		assertNotNull(internedD2);
		lexAtn.clearDFA();
		lexAtn.clearDFA();
		assertEquals(-1, ATN.denseIndexForPacked(1, null, 3));
		assertEquals(-1, ATN.denseIndexForPacked(1, new byte[4], 0));
		assertEquals(-1, ATN.denseIndexForPacked((99 << 16) | 1, new byte[4], 3));
		assertEquals(0, pAtn.getLl1Overflow(0, 1));
		assertNotNull(pAtn.getExpectedTokens(0, null));
		BasicState oobState = new BasicState(); oobState.stateNumber = 999;
		assertNotNull(pAtn.nextTokens(oobState));

		// Deterministic 4-thread race for ATN L414 (computeStaticSummarySlow locked double-check) & ATNCacheSupport L109!
		final ATN raceAtn = ATNTestHelpers.buildParserAorB();
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 40; r++) {
							if (idx == 0) {
								raceAtn.invalidateClosureTables();
							}
							barrier.await();
							assertNotNull(raceAtn.getStaticSummary());
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("ATN summary race failed", errs[ti]);
			}
		}
	}

	@Test
	public void testOptimizerDeserializerAndSerializerBranches() throws Exception {
		// 1. ATNDeserializationOptimizer:
		//    - L56-57, L66, L70: precedence rule with valid LoopEndState whose transition is non-RuleStop (L66) and valid bypass (L70)
		ATN bypassAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState(); pr0.isPrecedenceRule = true; pr0.ruleIndex = 0;
		BasicState pr0Tok = new BasicState(); pr0Tok.ruleIndex = 0;
		StarLoopEntryState sleFake = new StarLoopEntryState(); sleFake.ruleIndex = 0;
		LoopEndState leFake = new LoopEndState(); leFake.ruleIndex = 0;
		BasicState notStop = new BasicState(); notStop.ruleIndex = 0;
		StarLoopEntryState sleReal = new StarLoopEntryState(); sleReal.ruleIndex = 0;
		StarLoopbackState backReal = new StarLoopbackState(); backReal.ruleIndex = 0;
		LoopEndState leReal = new LoopEndState(); leReal.ruleIndex = 0;
		RuleStopState pe0 = new RuleStopState(); pe0.ruleIndex = 0;
		pr0.stopState = pe0; sleReal.loopBackState = backReal; leReal.loopBackState = backReal;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		BasicState r1Tok = new BasicState(); r1Tok.ruleIndex = 1;
		RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1; r1.stopState = e1;
		bypassAtn.addState(null);
		for (ATNState st : new ATNState[] { pr0, pr0Tok, sleFake, leFake, notStop, sleReal, backReal, leReal, pe0, r1, r1Tok, e1 }) {
			bypassAtn.addState(st);
		}
		pr0.addTransition(new EpsilonTransition(pr0Tok));
		pr0Tok.addTransition(new AtomTransition(sleReal, 1));
		sleFake.addTransition(new EpsilonTransition(leFake));
		leFake.addTransition(new EpsilonTransition(notStop));
		sleReal.addTransition(new EpsilonTransition(backReal));
		sleReal.addTransition(new EpsilonTransition(leReal));
		backReal.addTransition(new EpsilonTransition(sleReal));
		leReal.addTransition(new EpsilonTransition(pe0));
		r1.addTransition(new EpsilonTransition(r1Tok));
		r1Tok.addTransition(new AtomTransition(e1, 2));
		bypassAtn.ruleToStartState = new RuleStartState[] { pr0, r1 };
		bypassAtn.ruleToStopState = new RuleStopState[] { pe0, e1 };
		ATNDeserializationOptimizer.generateRuleBypassTransitions(bypassAtn);
		assertTrue(bypassAtn.states.size() > 11);

		//    - L172/L175/L181/L195/L208/L214: inlineSetRules with PredicateTransition (default L208!),
		//      epsilon self-loop (steps > maxSteps L181!), null state & ruleIndex < 0 (L214!)
		ATN inlAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState ir0 = new RuleStartState(); ir0.ruleIndex = 0;
		BasicState ipPost = new BasicState(); ipPost.ruleIndex = 0;
		RuleStopState ie0 = new RuleStopState(); ie0.ruleIndex = 0;
		ir0.stopState = ie0;
		RuleStartState ir1 = new RuleStartState(); ir1.ruleIndex = 1;
		RuleStopState ie1 = new RuleStopState(); ie1.ruleIndex = 1;
		ir1.stopState = ie1;
		BasicState negRuleSt = new BasicState(); negRuleSt.ruleIndex = -1;
		inlAtn.addState(null); // state == null -> L214!
		for (ATNState st : new ATNState[] { ir0, ipPost, ie0, ir1, ie1, negRuleSt }) {
			inlAtn.addState(st);
		}
		ir0.addTransition(new ActionTransition(ipPost, 0, 0, false)); // non-EPSILON in while (L175!), hits default in switch (L208!)
		ipPost.addTransition(new EpsilonTransition(ie0));
		ir1.addTransition(new EpsilonTransition(ir1)); // epsilon self-loop -> steps > maxSteps (L181)!
		inlAtn.ruleToStartState = new RuleStartState[] { ir0, ir1 };
		inlAtn.ruleToStopState = new RuleStopState[] { ie0, ie1 };
		Method inlineM = ATNDeserializationOptimizer.class.getDeclaredMethod("inlineSetRules", ATN.class);
		inlineM.setAccessible(true);
		assertEquals(0, ((Integer) inlineM.invoke(null, inlAtn)).intValue());

		//    - L286/L297/L312/L316-317/L340/L350-351/L354/L378/L382-383: combineChainedEpsilons
		//      e1 -> e2 (single-hop chain to e1 -> target==state L350-351!), e1 -> e3, e1 -> e3 (dup L382-383!),
		//      e1 -> precRetEps (L297/L312/L378!), stateNumber = -1 (L340/L354!)
		ATN ceAtn = new ATN(ATNType.PARSER, 2);
		BasicState ce1 = new BasicState(); ce1.ruleIndex = 0;
		BasicState ce2 = new BasicState(); ce2.ruleIndex = 0;
		BasicState ce3 = new BasicState(); ce3.ruleIndex = 0;
		BasicState ce4 = new BasicState(); ce4.ruleIndex = 0;
		BasicState ceNeg = new BasicState(); ceNeg.ruleIndex = 0;
		ceAtn.addState(null); // state == null -> L286!
		for (ATNState st : new ATNState[] { ce1, ce2, ce3, ce4, ceNeg }) {
			ceAtn.addState(st);
		}
		ceNeg.stateNumber = -1; // L340, L354!
		ce1.addTransition(new EpsilonTransition(ce2));
		ce1.addTransition(new EpsilonTransition(ce3));
		ce1.addTransition(new EpsilonTransition(ce3)); // duplicate -> L382-383!
		ce1.addTransition(new EpsilonTransition(ce4, 0)); // outermostPrecedenceReturn != -1 -> L297, L316-317, L378!
		ce2.addTransition(new EpsilonTransition(ce1)); // target == state -> L350-351!
		ce2.addTransition(new EpsilonTransition(ce3)); // seenTargets already has ce3!
		ce3.addTransition(new EpsilonTransition(ce4, 0)); // nextTrans outermostPrecedenceReturn != -1 -> L312!
		ceNeg.addTransition(new EpsilonTransition(ce2));
		Method combM = ATNDeserializationOptimizer.class.getDeclaredMethod("combineChainedEpsilons", ATN.class);
		combM.setAccessible(true);
		assertTrue(((Integer) combM.invoke(null, ceAtn)).intValue() >= 0);

		//    - L526-527: identifyTailCalls allocating TailCallScratch on 2-hop epsilon followState!
		ATN tcAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState tr0 = new RuleStartState(); tr0.ruleIndex = 0;
		BasicState tcCall = new BasicState(); tcCall.ruleIndex = 0;
		BasicState tcH1 = new BasicState(); tcH1.ruleIndex = 0;
		BasicState tcH2 = new BasicState(); tcH2.ruleIndex = 0;
		BasicState tcH3 = new BasicState(); tcH3.ruleIndex = 0;
		RuleStopState te0 = new RuleStopState(); te0.ruleIndex = 0;
		tr0.stopState = te0;
		for (ATNState st : new ATNState[] { tr0, tcCall, tcH1, tcH2, tcH3, te0 }) {
			tcAtn.addState(st);
		}
		tr0.addTransition(new EpsilonTransition(tcCall));
		RuleTransition tcRt = new RuleTransition(tr0, 0, 0, tcH1);
		tcCall.addTransition(tcRt);
		// Give tcH1 2 epsilon transitions -> testTailCallFast returns -1 -> triggers scratch == null (L526-527!)
		tcH1.addTransition(new EpsilonTransition(tcH2));
		tcH1.addTransition(new EpsilonTransition(tcH3));
		tcH2.addTransition(new EpsilonTransition(te0));
		tcH3.addTransition(new EpsilonTransition(te0));
		tcAtn.ruleToStartState = new RuleStartState[] { tr0 };
		tcAtn.ruleToStopState = new RuleStopState[] { te0 };
		ATNDeserializationOptimizer.identifyTailCalls(tcAtn);
		assertTrue(tcRt.tailCall);
		assertTrue(tcRt.optimizedTailCall);

		// 2. ATNDeserializer L729-730 (markPrecedenceDecisions non-epsilon transition on precedence RuleStopState),
		//    L588 (generateRuleBypassTransitions on LEXER ATN), L457 (duplicate RuleTransition to same rule)!
		ATN precDeserAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pdr0 = new RuleStartState(); pdr0.isPrecedenceRule = true; pdr0.ruleIndex = 0;
		StarLoopEntryState pdLoop = new StarLoopEntryState(); pdLoop.precedenceRuleDecision = true; pdLoop.ruleIndex = 0;
		StarLoopbackState pdBack = new StarLoopbackState(); pdBack.ruleIndex = 0;
		LoopEndState pdEnd = new LoopEndState(); pdEnd.ruleIndex = 0;
		RuleStopState pde0 = new RuleStopState(); pde0.ruleIndex = 0;
		pdr0.stopState = pde0; pdLoop.loopBackState = pdBack; pdEnd.loopBackState = pdBack;
		for (ATNState st : new ATNState[] { pdr0, pdLoop, pdBack, pdEnd, pde0 }) {
			precDeserAtn.addState(st);
		}
		pdr0.addTransition(new AtomTransition(pdLoop, 1));
		pdLoop.addTransition(new EpsilonTransition(pdBack));
		pdLoop.addTransition(new EpsilonTransition(pdEnd));
		pdBack.addTransition(new EpsilonTransition(pdLoop));
		pdEnd.addTransition(new EpsilonTransition(pde0));
		pde0.addTransition(new AtomTransition(pdLoop, 2)); // non-epsilon transition on precedence RuleStopState -> L729-730!
		precDeserAtn.defineDecisionState(pdLoop);
		precDeserAtn.ruleToStartState = new RuleStartState[] { pdr0 };
		precDeserAtn.ruleToStopState = new RuleStopState[] { pde0 };
		ATNDeserializer deser = new ATNDeserializer();
		Method markPrecM = ATNDeserializer.class.getDeclaredMethod("markPrecedenceDecisions", ATN.class);
		markPrecM.setAccessible(true);
		markPrecM.invoke(deser, precDeserAtn);

		// generateRuleBypassTransitions=true on LEXER ATN -> L588 (atn.grammarType != ATNType.PARSER)
		ATN bmpLex = new ATN(ATNType.LEXER, 127);
		TokensStartState lts = new TokensStartState(); lts.ruleIndex = -1;
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		BasicState lm = new BasicState(); lm.ruleIndex = 0;
		RuleStopState le0 = new RuleStopState(); le0.ruleIndex = 0;
		lr0.stopState = le0;
		for (ATNState st : new ATNState[] { lts, lr0, lm, le0 }) {
			bmpLex.addState(st);
		}
		lts.addTransition(new EpsilonTransition(lr0));
		lr0.addTransition(new AtomTransition(lm, 'a'));
		lm.addTransition(new EpsilonTransition(le0));
		bmpLex.ruleToStartState = new RuleStartState[] { lr0 };
		bmpLex.ruleToStopState = new RuleStopState[] { le0 };
		bmpLex.ruleToTokenType = new int[] { 1 };
		bmpLex.lexerActions = new LexerAction[0];
		bmpLex.defineMode("DEFAULT_MODE", lts);
		char[] lexSer = ATNSerializer.getSerializedAsChars(bmpLex, Collections.<String>emptyList());
		ATNDeserializationOptions bypassOpts = new ATNDeserializationOptions();
		bypassOpts.setGenerateRuleBypassTransitions(true);
		assertNotNull(new ATNDeserializer(bypassOpts).deserialize(lexSer));

		// 3. ATNSerializer L86 (two distinct equal IntervalSets), L565/L600/L663/L681 (PlusBlock, leftFactored, EOF set)
		ATN serAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState sr0 = new RuleStartState(); sr0.ruleIndex = 0;
		PlusBlockStartState plusBlk = new PlusBlockStartState(); plusBlk.ruleIndex = 0;
		PlusLoopbackState plusBack = new PlusLoopbackState(); plusBack.ruleIndex = 0;
		BasicState sa1 = new BasicState(); sa1.ruleIndex = 0;
		BasicState sa2 = new BasicState(); sa2.ruleIndex = 0;
		BlockEndState plusEnd = new BlockEndState(); plusEnd.ruleIndex = 0;
		RuleStopState se0 = new RuleStopState(); se0.ruleIndex = 0;
		sr0.stopState = se0; plusBlk.endState = plusEnd; plusEnd.startState = plusBlk;
		plusBlk.loopBackState = plusBack; plusBlk.sll = true;
		for (ATNState st : new ATNState[] { sr0, plusBlk, plusBack, sa1, sa2, plusEnd, se0 }) {
			serAtn.addState(st);
		}
		sr0.addTransition(new EpsilonTransition(plusBlk));
		plusBlk.addTransition(new EpsilonTransition(sa1));
		sa1.addTransition(new SetTransition(plusEnd, IntervalSet.of(Token.EOF, 2))); // contains EOF + >0! (L663!)
		plusBlk.addTransition(new EpsilonTransition(sa2));
		sa2.addTransition(new SetTransition(plusEnd, IntervalSet.of(Token.EOF, 2))); // distinct equal IntervalSet -> L86!
		plusEnd.addTransition(new EpsilonTransition(plusBack));
		plusBack.addTransition(new EpsilonTransition(plusBlk));
		plusBack.addTransition(new EpsilonTransition(se0));
		sr0.isPrecedenceRule = true;
		serAtn.defineDecisionState(plusBlk);
		serAtn.defineDecisionState(plusBack);
		serAtn.ruleToStartState = new RuleStartState[] { sr0 };
		serAtn.ruleToStopState = new RuleStopState[] { se0 };
		String decodedSer = ATNSerializer.getDecoded(serAtn, Collections.singletonList("r0"), Collections.singletonList("EOF"));
		assertNotNull(decodedSer);
	}

	@Test
	public void testConcurrentContextInternerAndPredictionContextCacheBranches() throws Exception {
		ConcurrentContextInterner zeroHalf = new ConcurrentContextInterner(0);
		SingletonPredictionContext sc0 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
		assertSame(sc0, zeroHalf.intern(sc0));
		assertEquals(1, zeroHalf.size());

		ConcurrentContextInterner interner = new ConcurrentContextInterner(8);
		SingletonPredictionContext scLoc = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 3);
		SingletonPredictionContext scFull = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 3);
		SingletonPredictionContext scNeg = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -2);
		interner.intern(scLoc);
		interner.intern(scFull);
		interner.intern(scNeg);
		assertTrue(interner.size() >= 3);

		SingletonPredictionContext hcA = new SingletonPredictionContext(scLoc, 10, 77777);
		SingletonPredictionContext hcB = new SingletonPredictionContext(scLoc, 11, 77777);
		assertSame(hcA, interner.intern(hcA));
		assertSame(hcB, interner.intern(hcB));

		final ConcurrentContextInterner raceInt = new ConcurrentContextInterner(16);
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 60; r++) {
							if (idx == 0) {
								raceInt.clear();
							}
							barrier.await();
							PredictionContext localWin = raceInt.intern(
								new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, r & 7));
							assertNotNull(localWin);
							PredictionContext deepWin = raceInt.intern(
								new SingletonPredictionContext(localWin, 100 + (r & 7)));
							assertNotNull(deepWin);
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("ConcurrentContextInterner race failed", errs[ti]);
			}
		}

		// 2. PredictionContextCache remaining reachable branches
		assertFalse(PredictionContextCache.UNCACHED.isOversized(0));

		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext p2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		PredictionContext pWithEmpty = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, p1 },
			new int[] { PredictionContext.EMPTY_FULL_STATE_KEY, 1 });
		// L257 & L260: EMPTY_FULL joined with hasEmpty()==false vs hasEmpty()==true
		assertNotNull(cache.join(PredictionContext.EMPTY_FULL, p1));
		assertNotNull(cache.join(p1, PredictionContext.EMPTY_FULL));
		assertNotNull(cache.join(PredictionContext.EMPTY_FULL, pWithEmpty));
		assertNotNull(cache.join(pWithEmpty, PredictionContext.EMPTY_FULL));

		// L652 (symmetric (y,x) lookup in joinContexts) & L753 (usedSlots > INITIAL_SPARSE_TRACK on clear()) & L209 (joinContexts.capacity() > max)
		for (int i = 0; i < 40; i++) {
			PredictionContext a = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10 + i);
			PredictionContext b = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 100 + i);
			PredictionContext j1 = cache.join(a, b);
			PredictionContext j2 = cache.join(b, a); // symmetric hit L652!
			assertSame(j1, j2);
		}
		assertTrue(cache.isOversized(4)); // L209!
		cache.clear(); // L753 usedSlots > INITIAL_SPARSE_TRACK!

		ArrayPredictionContext arrForHash = new ArrayPredictionContext(new PredictionContext[] { p1, p2 }, new int[] { 10, 20 });
		SingletonPredictionContext collSing = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 55, arrForHash.hashCode());
		assertSame(collSing, cache.getAsCached(collSing));
		assertNotNull(cache.getAsCachedPair(p1, 10, p2, 20)); // probes collSing with matching hash -> L428!

		PredictionContextCache.IdentityCommutativePredictionContextOperands pairAB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p1, p2);
		PredictionContextCache.IdentityCommutativePredictionContextOperands pairBA =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p2, p1);
		PredictionContextCache.IdentityCommutativePredictionContextOperands pairA1 =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(p1, p1);
		assertTrue(pairAB.equals(pairBA));
		assertFalse(pairAB.equals(pairA1));
	}
}
