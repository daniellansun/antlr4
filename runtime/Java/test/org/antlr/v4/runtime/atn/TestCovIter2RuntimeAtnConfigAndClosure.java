/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 branch-focused coverage tests for {@link ATNConfigSet},
 * {@link ATNConfig}, {@link EpsilonClosure}, {@link EpsilonClosureColdOps},
 * {@link SemanticContext}, {@link PredictionMode}, {@link ShadowFullDFA},
 * {@link ArrayPredictionContext}, and {@link PredictionContext}.
 */
public class TestCovIter2RuntimeAtnConfigAndClosure {

	private static CommonTokenStream streamOf(int... types) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	@Test
	public void testATNConfigSetAndATNConfigRemainingBranches() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = atn.states.get(0);
		ATNState s1 = atn.states.get(1);
		RuleStopState stopState = atn.ruleToStopState[0];
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p0Dup = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);

		// 1. ATNConfigSet L200 (clone empty set), L247 (empty unmerged list), L280 (setOutermostConfigSet(true) twice)
		ATNConfigSet emptyCloned = new ATNConfigSet().clone(true);
		assertTrue(emptyCloned.isEmpty());
		ATNConfigSet withEmptyUnm = new ATNConfigSet();
		Field unmF = ATNConfigSet.class.getDeclaredField("unmerged");
		unmF.setAccessible(true);
		unmF.set(withEmptyUnm, new ArrayList<ATNConfig>());
		assertFalse(withEmptyUnm.hasUnmerged());
		withEmptyUnm.clear(); // L898: n == 0 && unmerged != null && unmerged.isEmpty()
		withEmptyUnm.setOutermostConfigSet(true);
		withEmptyUnm.setOutermostConfigSet(true); // L280: outermostConfigSet == true -> false branch!
		assertTrue(withEmptyUnm.isOutermostConfigSet());

		// 2. ATNConfigSet L992-993 (rebuild index allocates unmerged when unmerged == null!),
		//    L406 (overflow bucket contains), L595 (equalsNonIdentical semCtx), L757 (contextCache == null merge),
		//    L1195/1197/1206/1207 (unmerged lookup & remove), L1244 (iterator remove when index >= size)
		ATNConfigSet semOverflow = new ATNConfigSet();
		ATNConfig cSem0 = ATNConfig.create(s0, 1, c1, p0);
		ATNConfig cSem0Dup = ATNConfig.create(s0, 1, c2, p0Dup); // non-identical equal semCtx -> L595!
		ATNConfig cSem1 = ATNConfig.create(s0, 1, c1, p1);       // same (s0,1) diff semCtx -> overflow/unmerged!
		ATNConfig cSem2 = ATNConfig.create(s0, 1, c1, p2);
		semOverflow.add(cSem0, null);
		semOverflow.add(cSem0Dup, null); // L595 + L757 (contextCache == null join!)
		semOverflow.add(cSem1, null);
		semOverflow.add(cSem2, null);
		assertTrue(semOverflow.contains(cSem1));
		assertFalse(semOverflow.contains(ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 99, false))));
		assertFalse(semOverflow.contains(new ATNConfig(s1, 2, c1)));

		// Clone readonly then clone writable -> triggers rebuild with duplicate (s0,1) when unmerged == null (L992-993!)
		ATNConfigSet roCopy = semOverflow.clone(true);
		ATNConfigSet rwRebuilt = roCopy.clone(false);
		assertEquals(semOverflow.size(), rwRebuilt.size());
		// Also test remove(index) rebuilding index when unmerged was null
		unmF.set(rwRebuilt, null);
		rwRebuilt.remove(0); // calls rebuild when unmerged == null -> L992-993!
		assertTrue(rwRebuilt.size() >= 1);

		// L330, L347: optimizeConfigs with LexerATNSimulator (parserSim == null)
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		LexerATNSimulator lexSim = new LexerATNSimulator(lexAtn);
		ATNConfigSet lexCfgSet = new ATNConfigSet();
		lexCfgSet.add(new ATNConfig(lexAtn.states.get(0), 1, c1));
		lexCfgSet.optimizeConfigs(lexSim);
		assertEquals(1, lexCfgSet.size());

		// L938, L940, L958, L960: RuleStopState with non-empty context & with outgoing transitions
		RuleStopState stopWithOut = new RuleStopState();
		stopWithOut.stateNumber = 99;
		stopWithOut.addTransition(new EpsilonTransition(s0));
		ATNConfigSet stopCheck = new ATNConfigSet();
		stopCheck.add(new ATNConfig(stopState, 1, c1)); // non-empty ctx -> L938/L958 false
		stopCheck.add(new ATNConfig(stopWithOut, 2, PredictionContext.EMPTY_LOCAL)); // transitions > 0 -> L940/L960 false
		ATNConfigSet stopReadOnly = stopCheck.clone(true);
		assertEquals(2, stopReadOnly.size());

		// L1047, L1068: equals & hashCode when elements slot is null
		ATNConfigSet nullElemA = new ATNConfigSet();
		nullElemA.add(new ATNConfig(s0, 1, c1));
		ATNConfigSet nullElemB = new ATNConfigSet();
		nullElemB.add(new ATNConfig(s0, 1, c1));
		nullElemA.elementsArray()[0] = null;
		assertFalse(nullElemA.equals(nullElemB)); // L1047 a == null!
		int nullElemHash = nullElemA.hashCode(); // L1068 c == null!
		assertEquals(nullElemHash, nullElemA.hashCode());
		nullElemB.elementsArray()[0] = null;
		assertTrue(nullElemA.equals(nullElemB));

		// L1244: Iterator.remove() after set.clear() (index >= size!)
		ATNConfigSet itSet = new ATNConfigSet();
		itSet.add(new ATNConfig(s0, 1, c1));
		itSet.add(new ATNConfig(s1, 2, c1));
		Iterator<ATNConfig> it = itSet.iterator();
		assertNotNull(it.next());
		itSet.clear();
		try {
			it.remove();
			fail("Expected IllegalStateException when index >= size");
		}
		catch (IllegalStateException expected) {
		}

		// 3. ATNConfig L383-384 (sp + 2 > stack.length inside contains()!):
		//    Top ArrayPredictionContext has rSize=2 -> initial stack = new PredictionContext[16].
		//    Each of its 2 parents is a 10-element ArrayPredictionContext -> pushes 20 pairs (>16) -> L383-384!
		int m = 10;
		PredictionContext[] subL1 = new PredictionContext[m];
		PredictionContext[] subR1 = new PredictionContext[m];
		int[] subRs = new int[m];
		for (int i = 0; i < m; i++) {
			subRs[i] = 100 + i;
			subL1[i] = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1);
			subR1[i] = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1);
		}
		PredictionContext bigL1 = new ArrayPredictionContext(subL1, subRs);
		PredictionContext bigR1 = new ArrayPredictionContext(subR1, subRs);
		PredictionContext bigL2 = new ArrayPredictionContext(subL1.clone(), subRs.clone());
		PredictionContext bigR2 = new ArrayPredictionContext(subR1.clone(), subRs.clone());
		ArrayPredictionContext topL = new ArrayPredictionContext(new PredictionContext[] { bigL1, bigL2 }, new int[] { 1, 2 });
		ArrayPredictionContext topR = new ArrayPredictionContext(new PredictionContext[] { bigR1, bigR2 }, new int[] { 1, 2 });
		assertTrue(new ATNConfig(s0, 1, topL).contains(new ATNConfig(s0, 1, topR)));

		// ATNConfig L492 (non-NONE semanticContext hashCode), L537 (DAG parent revisited in appendContext), L584/588 (toString)
		ATNConfig semHashCfg = ATNConfig.create(s0, 1, c1, p0);
		assertEquals(semHashCfg.hashCode(), semHashCfg.hashCode());
		// DAG with shared parent c1 in two branches -> visited.put returns non-null (L537!)
		ArrayPredictionContext dag = new ArrayPredictionContext(new PredictionContext[] { c1, c1 }, new int[] { 5, 6 });
		ATNConfig dagCfg = new ATNConfig(s0, 1, dag);
		assertEquals(1, dagCfg.getAlt());
		assertNotNull(dagCfg.toString(null, true));
		// Check ATNConfig.hashCode with semanticContext != NONE and toString with null context/semCtx via reflection
		ATNConfig nullCtxCfg = new ATNConfig(s0, 1, c1);
		Field ctxF = ATNConfig.class.getDeclaredField("context");
		ctxF.setAccessible(true);
		ctxF.set(nullCtxCfg, null);
		assertNotNull(nullCtxCfg.toString());
	}

	@Test
	public void testSemanticContextPredictionModeAndPredictionContextBranches() throws Exception {
		// 1. SemanticContext L691-695 (compareArrays prefix length), L284/L352 (equal-hash unequal AND/OR),
		//    L394 (null operand hash), L562/L568/L608/L615
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p0Eq = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.PrecedencePredicate pr1 = new SemanticContext.PrecedencePredicate(1);
		SemanticContext.PrecedencePredicate pr3 = new SemanticContext.PrecedencePredicate(3);
		SemanticContext.PrecedencePredicate pr5 = new SemanticContext.PrecedencePredicate(5);

		// L562 (a != b && a.equals(b))
		assertEquals(p0, SemanticContext.and(p0, p0Eq));
		assertEquals(p0, SemanticContext.or(p0, p0Eq));
		// L568, L608 (3+ operand AND/OR with PrecedencePredicates in ascending and descending order)
		SemanticContext and3a = SemanticContext.and(SemanticContext.and(p0, pr3), pr1);
		SemanticContext and3b = SemanticContext.and(SemanticContext.and(p0, pr1), pr3);
		assertEquals(and3a, and3b);
		SemanticContext or3a = SemanticContext.or(SemanticContext.or(p0, pr1), pr5);
		SemanticContext or3b = SemanticContext.or(SemanticContext.or(p0, pr5), pr1);
		assertEquals(or3a, or3b);

		// L691-695 (compareArrays with prefix arrays) & L284/L352 (equal cachedHashCode, unequal opnds)
		Method cmpArrM = SemanticContext.class.getDeclaredMethod("compareArrays", SemanticContext[].class, SemanticContext[].class);
		cmpArrM.setAccessible(true);
		assertEquals(-1, ((Integer) cmpArrM.invoke(null, new SemanticContext[] { p0, p1 }, new SemanticContext[] { p0, p1, p2 })).intValue());
		assertEquals(0, ((Integer) cmpArrM.invoke(null, new SemanticContext[] { p0 }, new SemanticContext[] { p0 })).intValue());

		SemanticContext.AND andA = (SemanticContext.AND) SemanticContext.and(p0, p1);
		SemanticContext.AND andB = (SemanticContext.AND) SemanticContext.and(p0, p2);
		Field andHashF = SemanticContext.AND.class.getDeclaredField("cachedHashCode");
		andHashF.setAccessible(true);
		int savedAndH = andHashF.getInt(andB);
		try {
			andHashF.setInt(andB, andA.hashCode());
			assertFalse(andA.equals(andB)); // L284 equal hash, unequal opnds!
		}
		finally {
			andHashF.setInt(andB, savedAndH);
		}

		SemanticContext.OR orA = (SemanticContext.OR) SemanticContext.or(p0, p1);
		SemanticContext.OR orB = (SemanticContext.OR) SemanticContext.or(p0, p2);
		Field orHashF = SemanticContext.OR.class.getDeclaredField("cachedHashCode");
		orHashF.setAccessible(true);
		int savedOrH = orHashF.getInt(orB);
		try {
			orHashF.setInt(orB, orA.hashCode());
			assertFalse(orA.equals(orB)); // L352 equal hash, unequal opnds!
		}
		finally {
			orHashF.setInt(orB, savedOrH);
		}

		// L394: opHashCode with a null operand
		assertTrue(SemanticContext.opHashCode(1, new SemanticContext[] { p0, null }) != 0);

		// 2. PredictionMode remaining branches (L228, L244, L646, L681):
		ATN atn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = atn.states.get(0);
		ATNState s1 = atn.states.get(1);
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);

		// L228: hasSLLConflictTerminatingPrediction with LL mode & hasSemanticContext == false/true
		ATNConfigSet plainConflict = new ATNConfigSet();
		plainConflict.add(new ATNConfig(s0, 1, c1));
		plainConflict.add(new ATNConfig(s0, 2, c1));
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, plainConflict));
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.LL, plainConflict));
		// L244: hasConflictingAltSet == true && hasStateAssociatedWithOneAlt == true
		ATNConfigSet conflictWithSolo = new ATNConfigSet();
		conflictWithSolo.add(new ATNConfig(s0, 1, c1));
		conflictWithSolo.add(new ATNConfig(s0, 2, c1));
		conflictWithSolo.add(new ATNConfig(s1, 1, c1)); // s1 only has alt 1 -> hasStateAssociatedWithOneAlt == true!
		assertFalse(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, conflictWithSolo));

		// L646 & L681: repeated SAME alt on same state (alts[found] == alt -> false branch!) in small & large (>16) sets!
		ATNConfigSet sameAltSmall = new ATNConfigSet();
		sameAltSmall.add(new ATNConfig(s0, 1, c1));
		sameAltSmall.add(new ATNConfig(s0, 1, c2)); // alts[found] == alt!
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(sameAltSmall));
		ATNConfigSet sameAltLarge = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			BasicState st = new BasicState(); st.stateNumber = 200 + i;
			sameAltLarge.add(new ATNConfig(st, 1, c1));
			sameAltLarge.add(new ATNConfig(st, 1, c2)); // hash table alts[slot] == alt -> L681!
		}
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(sameAltLarge));

		// 3. ArrayPredictionContext L410 (budget <= 0), L724-725 (visited hash collision), L734 (symmetric pair vx==y && vy==x),
		//    and PredictionContext L384/L461/L819/L928
		// Build a 12-layer binary DAG so structural equals exhausts fast budget (L410) & hits visited table collisions + symmetric pairs (L724-725, L734)!
		PredictionContext curA = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext curB = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		for (int depth = 0; depth < 12; depth++) {
			int r1 = 10 + depth * 2;
			int r2 = 11 + depth * 2;
			// Swap curA/curB order on alternating levels so (x,y) AND (y,x) both occur!
			PredictionContext nextA = new ArrayPredictionContext(new PredictionContext[] { curA, curB }, new int[] { r1, r2 });
			PredictionContext nextB = new ArrayPredictionContext(new PredictionContext[] { curB, curA }, new int[] { r1, r2 });
			curA = nextA;
			curB = nextB;
		}
		assertTrue(curA.equals(curB));
		// Also test PredictionContext.join(singleton, array) -> L384 (context0size == 1 && context1size != 1)!
		PredictionContext joined1N = PredictionContext.join(c1, curA, new PredictionContextCache());
		assertNotNull(joined1N);
		// PredictionContext.toStrings on EMPTY_FULL (L928 !p.isEmpty() == false)
		String[] emptyStrs = PredictionContext.EMPTY_FULL.toStrings(null, 0);
		assertEquals(1, emptyStrs.length);
	}

	@Test
	public void testEpsilonClosureTailStopCycleGuardAndShadowFullDfaBranches() {
		// 1. EpsilonClosure L840-841 (tailStop != null in one-hop SLL EMPTY_LOCAL caller-FOLLOW memo):
		//    a : b ; b : c ; c : A | /*eps*/ ; (with a2 : a C ; a3 : a D ; so cStop -> bStop -> aStop -> multi-caller!)
		ATN chainAtn = new ATN(ATNType.PARSER, 5);
		// Rule 0 (c): dec : A | eps ;
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 0;
		BasicBlockStartState cDec = new BasicBlockStartState(); cDec.ruleIndex = 0;
		BasicState cAlt1 = new BasicState(); cAlt1.ruleIndex = 0;
		BasicState cAlt2 = new BasicState(); cAlt2.ruleIndex = 0;
		BlockEndState cEnd = new BlockEndState(); cEnd.ruleIndex = 0;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 0;
		cStart.stopState = cStop; cDec.endState = cEnd; cEnd.startState = cDec;

		// Rule 1 (b): c (directly returns to bStop!)
		RuleStartState bStart = new RuleStartState(); bStart.ruleIndex = 1;
		BasicState bCall = new BasicState(); bCall.ruleIndex = 1;
		RuleStopState bStop = new RuleStopState(); bStop.ruleIndex = 1;
		bStart.stopState = bStop;

		// Rule 2 (a): b C | b D (2 callers of b -> bStop has 2 follow states!)
		RuleStartState aStart = new RuleStartState(); aStart.ruleIndex = 2;
		BasicState aCall1 = new BasicState(); aCall1.ruleIndex = 2;
		BasicState aAfter1 = new BasicState(); aAfter1.ruleIndex = 2;
		BasicState aCall2 = new BasicState(); aCall2.ruleIndex = 2;
		BasicState aAfter2 = new BasicState(); aAfter2.ruleIndex = 2;
		RuleStopState aStop = new RuleStopState(); aStop.ruleIndex = 2;
		aStart.stopState = aStop;

		for (ATNState st : new ATNState[] {
			cStart, cDec, cAlt1, cAlt2, cEnd, cStop,
			bStart, bCall, bStop,
			aStart, aCall1, aAfter1, aCall2, aAfter2, aStop
		}) {
			chainAtn.addState(st);
		}
		cStart.addTransition(new EpsilonTransition(cDec));
		cDec.addTransition(new EpsilonTransition(cAlt1));
		cAlt1.addTransition(new AtomTransition(cEnd, 1));
		cDec.addTransition(new EpsilonTransition(cAlt2));
		cAlt2.addTransition(new EpsilonTransition(cEnd));
		cEnd.addTransition(new EpsilonTransition(cStop));

		bStart.addTransition(new EpsilonTransition(bCall));
		bCall.addTransition(new RuleTransition(cStart, 0, 0, bStop));
		cStop.addTransition(new EpsilonTransition(bStop)); // cStop -> bStop (tailStop != null!)

		aStart.addTransition(new EpsilonTransition(aCall1));
		aCall1.addTransition(new RuleTransition(bStart, 1, 0, aAfter1));
		aAfter1.addTransition(new AtomTransition(aStop, 3));
		aStart.addTransition(new EpsilonTransition(aCall2));
		aCall2.addTransition(new RuleTransition(bStart, 1, 0, aAfter2));
		aAfter2.addTransition(new AtomTransition(aStop, 4));
		bStop.addTransition(new EpsilonTransition(aAfter1));
		bStop.addTransition(new EpsilonTransition(aAfter2));

		chainAtn.defineDecisionState(cDec);
		chainAtn.ruleToStartState = new RuleStartState[] { cStart, bStart, aStart };
		chainAtn.ruleToStopState = new RuleStopState[] { cStop, bStop, aStop };
		chainAtn.clearDFA();

		ParserATNSimulator chainSim = new ParserATNSimulator(chainAtn);
		chainSim.optimize_ll1 = false;
		// Triggers SLL EMPTY_LOCAL closure across cStop -> bStop -> {aAfter1, aAfter2} (hits L840-841!)
		assertEquals(2, chainSim.adaptivePredict(streamOf(3), 0, ParserRuleContext.EMPTY));
		assertEquals(2, chainSim.adaptivePredict(streamOf(4), 0, ParserRuleContext.EMPTY));

		// 2. EpsilonClosure L911/L918-919 (ArrayPredictionContext deep return chain hitting EPSILON_CYCLE_GUARD_THRESHOLD >= 8!):
		//    Create a 10-deep ArrayPredictionContext whose parents all return to cStop (RuleStopState) with duplicate paths!
		PredictionContext deepArr = PredictionContext.EMPTY_FULL;
		int cStopNum = cStop.stateNumber;
		for (int i = 0; i < 10; i++) {
			deepArr = new ArrayPredictionContext(
				new PredictionContext[] { deepArr, deepArr },
				new int[] { cStopNum, bStop.stateNumber });
		}
		ATNConfig deepStartCfg = new ATNConfig(cStop, 1, deepArr);
		ATNConfigSet deepIn = new ATNConfigSet();
		deepIn.add(deepStartCfg);
		ATNConfigSet deepOut = new ATNConfigSet();
		chainSim.epsilonClosure().close(deepIn, deepOut, false, false, new PredictionContextCache(), false);
		assertTrue(deepOut.size() >= 1);

		// 3. ShadowFullDFA L184 (sim.snapshotStartState()==true -> returns INVALID_ALT_NUMBER),
		//    L581 (precedence==true && sim.parser==null), L846/L848 (addState with existing conflictInfo / size<=1)
		ParserATNSimulator snapSim = new ParserATNSimulator(chainAtn) {
			@Override
			protected boolean snapshotStartState() {
				return true;
			}
		};
		DFA chainDfa = chainAtn.decisionToDFA[0];
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.tryWarmPredict(snapSim, chainDfa, streamOf(3), 0, ParserRuleContext.EMPTY, false));
		assertEquals(ATN.INVALID_ALT_NUMBER,
			ShadowFullDFA.predict(chainSim, chainDfa, streamOf(1), 0, ParserRuleContext.EMPTY, true));
	}
}
