/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests covering ATN engine and internal collection optimizations:
 * {@link SemanticContext}, {@link PredicateTransition},
 * {@link PrecedencePredicateTransition}, {@link ClearableIntObjectHashMap},
 * {@link ClearableLongObjectHashMap}, {@link OpenAddressedHashSet},
 * {@link EpsilonClosure}, {@link ATNConfig}, {@link ATNConfigSet},
 * {@link ATN}, {@link StaticLL1Analyzer}, and {@link ParserATNSimulator}.
 */
public class TestAtnEngineAndCollectionsCoverage {

	@Test
	public void semanticContextFlyweightAndOrMergeAndEvalPrecedence() {
		// PrecedencePredicate flyweight cache [0..63] vs out-of-range
		assertSame(SemanticContext.PrecedencePredicate.of(0), SemanticContext.PrecedencePredicate.of(0));
		assertSame(SemanticContext.PrecedencePredicate.of(63), SemanticContext.PrecedencePredicate.of(63));
		assertEquals(64, SemanticContext.PrecedencePredicate.of(64).precedence);
		assertEquals(-1, SemanticContext.PrecedencePredicate.of(-1).precedence);

		// PredicateTransition & PrecedencePredicateTransition cached predicates
		BasicState target = new BasicState();
		PredicateTransition pt = new PredicateTransition(target, 1, 2, true);
		assertSame(pt.getPredicate(), pt.getPredicate());
		PrecedencePredicateTransition ppt = new PrecedencePredicateTransition(target, 5);
		assertSame(ppt.getPredicate(), ppt.getPredicate());

		// AND / OR absorption with PrecedencePredicate & reversed operand orders
		SemanticContext p2 = SemanticContext.PrecedencePredicate.of(2);
		SemanticContext p5 = SemanticContext.PrecedencePredicate.of(5);
		SemanticContext p8 = SemanticContext.PrecedencePredicate.of(8);
		SemanticContext pred1 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext pred2 = new SemanticContext.Predicate(2, 0, false);

		assertSame(p2, SemanticContext.and(p2, p5));
		assertSame(p2, SemanticContext.and(p5, p2));
		assertSame(p5, SemanticContext.or(p2, p5));
		assertSame(p5, SemanticContext.or(p5, p2));

		SemanticContext andA = SemanticContext.and(pred1, p2);
		assertSame(andA, SemanticContext.and(andA, p5)); // containsOperand PrecedencePredicate (a instanceof AND)
		assertSame(andA, SemanticContext.and(p5, andA)); // b instanceof AND
		assertSame(andA, SemanticContext.and(pred1, andA)); // b instanceof AND non-precedence
		SemanticContext andTighter = SemanticContext.and(andA, SemanticContext.PrecedencePredicate.of(1));
		assertTrue(andTighter instanceof SemanticContext.AND);

		SemanticContext orA = SemanticContext.or(pred1, p5);
		assertSame(orA, SemanticContext.or(orA, p2)); // containsOperand PrecedencePredicate (a instanceof OR)
		assertSame(orA, SemanticContext.or(p2, orA)); // b instanceof OR
		assertSame(orA, SemanticContext.or(pred1, orA)); // b instanceof OR non-precedence
		SemanticContext orLooser = SemanticContext.or(orA, p8);
		assertTrue(orLooser instanceof SemanticContext.OR);

		// containsOperand when no PrecedencePredicate exists in opnds
		SemanticContext andNoPrec = SemanticContext.and(pred1, pred2);
		assertTrue(SemanticContext.and(andNoPrec, p2) instanceof SemanticContext.AND);
		SemanticContext orNoPrec = SemanticContext.or(pred1, pred2);
		assertTrue(SemanticContext.or(orNoPrec, p2) instanceof SemanticContext.OR);

		// Large merge (> 16 operands) triggering HPPC ObjectHashSet deduplication
		SemanticContext bigAnd = SemanticContext.NONE;
		SemanticContext bigOr = new SemanticContext.Predicate(0, 0, false);
		for (int i = 0; i < 20; i++) {
			SemanticContext pi = new SemanticContext.Predicate(i, i, false);
			bigAnd = SemanticContext.and(bigAnd, pi);
			bigOr = SemanticContext.or(bigOr, pi);
		}
		// Merge with overlapping 20-operand AND/OR to hit >16 HPPC dedup path
		SemanticContext bigAnd2 = SemanticContext.and(bigAnd, SemanticContext.and(
			new SemanticContext.Predicate(0, 0, false), new SemanticContext.Predicate(25, 25, false)));
		assertEquals(21, ((SemanticContext.AND) bigAnd2).opnds.length);
		SemanticContext bigOr2 = SemanticContext.or(bigOr, SemanticContext.or(
			new SemanticContext.Predicate(0, 0, false), new SemanticContext.Predicate(25, 25, false)));
		assertEquals(21, ((SemanticContext.OR) bigOr2).opnds.length);

		// evalPrecedence for AND & OR (null short-circuit, NONE short-circuit, partial reduction, unchanged)
		Parser dummyParser = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()))) {
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "D.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 0); }
			@Override public boolean precpred(org.antlr.v4.runtime.RuleContext localctx, int precedence) {
				return precedence >= 5;
			}
		};
		assertNull(andA.evalPrecedence(dummyParser, null)); // p2 fails -> AND returns null
		assertSame(pred1, SemanticContext.and(pred1, p5).evalPrecedence(dummyParser, null)); // p5 -> NONE -> reduces to pred1
		assertSame(andNoPrec, andNoPrec.evalPrecedence(dummyParser, null)); // unchanged
		assertSame(SemanticContext.NONE, orA.evalPrecedence(dummyParser, null)); // p5 -> NONE -> OR returns NONE
		assertSame(pred1, SemanticContext.or(pred1, p2).evalPrecedence(dummyParser, null)); // p2 -> null -> reduces to pred1
		assertSame(orNoPrec, orNoPrec.evalPrecedence(dummyParser, null)); // unchanged
	}

	@Test
	public void clearableMapsAndOpenAddressedHashSetSparseAndDenseClear() {
		// ClearableIntObjectHashMap: key 0, sparse clear, dense clear (> 64 entries), indexRemove, resize, clone isolation
		ClearableIntObjectHashMap<String> imap = new ClearableIntObjectHashMap<String>(64);
		imap.put(0, "zero");
		imap.put(1, "one");
		imap.put(2, "two");
		assertEquals("zero", imap.get(0));
		assertEquals("one", imap.get(1));
		int idx = imap.indexOf(2);
		assertTrue(idx >= 0);
		assertEquals("two", imap.indexRemove(idx));
		imap.clear(); // sparse clear path (including hasEmptyKey)
		assertTrue(imap.isEmpty());
		assertNull(imap.get(0));

		// Copy isolation on ClearableIntObjectHashMap (large capacity so touchedSlots != null)
		ClearableIntObjectHashMap<String> iOrig = new ClearableIntObjectHashMap<String>(200);
		iOrig.put(7, "seven");
		ClearableIntObjectHashMap<String> iClone = iOrig.copy();
		iClone.put(8, "eight");
		iClone.clear();
		assertTrue(iClone.isEmpty());
		assertEquals("seven", iOrig.get(7));

		// Overflow trackedCount (> 64) + resize -> dense clear
		for (int i = 0; i < 200; i++) {
			imap.put(i, "v" + i);
		}
		assertEquals(200, imap.size());
		imap.clear();
		assertTrue(imap.isEmpty());
		// Clear when already empty
		imap.clear();

		// ClearableLongObjectHashMap: first-lifecycle sparse clear (>= MIN_TRACK_TABLE_LEN), key 0L, copy isolation, dense clear
		ClearableLongObjectHashMap<String> lBig = new ClearableLongObjectHashMap<String>(200);
		lBig.put(0L, "z");
		lBig.put(10L, "ten");
		ClearableLongObjectHashMap<String> lClone = lBig.copy();
		lClone.put(20L, "twenty");
		lClone.clear();
		assertTrue(lClone.isEmpty());
		assertEquals("ten", lBig.get(10L));
		lBig.clear(); // first-lifecycle sparse clear must work cleanly
		assertTrue(lBig.isEmpty());
		assertNull(lBig.get(0L));
		assertNull(lBig.get(10L));

		ClearableLongObjectHashMap<String> lmap = new ClearableLongObjectHashMap<String>(64);
		lmap.put(0L, "z");
		lmap.put(10L, "ten");
		lmap.clear();
		assertTrue(lmap.isEmpty());
		for (int i = 0; i < 200; i++) {
			lmap.put((long) i * 31L, "v" + i);
		}
		assertEquals(200, lmap.size());
		lmap.clear();
		assertTrue(lmap.isEmpty());

		// OpenAddressedHashSet: sparse clear, >64 overflow, shrink-on-clear (> 1024 table), collisions
		OpenAddressedHashSet<Integer> oset = new OpenAddressedHashSet<Integer>(64);
		assertTrue(oset.isEmpty());
		assertTrue(oset.add(1));
		assertFalse(oset.add(1));
		assertTrue(oset.contains(1));
		assertFalse(oset.contains(999));
		oset.clear(); // sparse clear
		assertTrue(oset.isEmpty());
		oset.clear(); // empty clear

		for (int i = 0; i < 1500; i++) {
			assertTrue(oset.add(i));
		}
		assertEquals(1500, oset.size());
		oset.clear(); // dense clear + shrink back down
		assertTrue(oset.isEmpty());
	}

	@Test
	public void atnConfigClampingEqualsContainsAndSubclasses() {
		BasicState s0 = new BasicState();
		s0.stateNumber = 10;
		BasicState s1 = new BasicState();
		s1.stateNumber = 11;
		DecisionState nonGreedyDec = new StarBlockStartState();
		nonGreedyDec.stateNumber = 12;
		nonGreedyDec.nonGreedy = true;

		PredictionContext c1 = PredictionContext.EMPTY_FULL.getChild(1);
		PredictionContext c2 = PredictionContext.EMPTY_FULL.getChild(2);
		ATNConfig base = ATNConfig.create(s0, 1, c1);

		// Outer context depth clamping: < 0 -> 0, > 0x7F -> 0x7F, preserving SUPPRESS_PRECEDENCE_FILTER
		base.setPrecedenceFilterSuppressed(true);
		base.setOuterContextDepth(200);
		assertEquals(0x7F, base.getOuterContextDepth());
		assertTrue(base.isPrecedenceFilterSuppressed());
		base.setOuterContextDepth(0);
		assertEquals(0, base.getOuterContextDepth());
		assertTrue(base.isPrecedenceFilterSuppressed());
		base.setPrecedenceFilterSuppressed(false);
		assertFalse(base.isPrecedenceFilterSuppressed());

		// Non-greedy & Action subclasses (including ActionATNConfig and ActionSemanticContextATNConfig)
		ATNConfig ng = base.transform(nonGreedyDec, true);
		ATNConfig ngEq = base.transform(nonGreedyDec, true);
		assertTrue(ng.hasPassedThroughNonGreedyDecision());
		assertNull(ng.getLexerActionExecutor());
		assertEquals(ng, ngEq);
		assertEquals(ng.hashCode(), ngEq.hashCode());

		SemanticContext pred = new SemanticContext.Predicate(1, 0, false);
		ATNConfig ngSem = base.transform(nonGreedyDec, pred, true);
		ATNConfig ngSemEq = base.transform(nonGreedyDec, pred, true);
		assertTrue(ngSem.hasPassedThroughNonGreedyDecision());
		assertSame(pred, ngSem.getSemanticContext());
		assertFalse(ng.equals(ngSem));
		assertEquals(ngSem, ngSemEq);
		assertEquals(ngSem.hashCode(), ngSemEq.hashCode());

		LexerActionExecutor exec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		ATNConfig act = ATNConfig.create(s0, 1, c1, SemanticContext.NONE, exec);
		ATNConfig actSem = ATNConfig.create(s0, 1, c1, pred, exec);
		assertSame(exec, act.getLexerActionExecutor());
		assertSame(exec, actSem.getLexerActionExecutor());
		assertFalse(act.equals(base));
		assertTrue(actSem.equals(actSem.clone()));
		assertEquals(actSem.hashCode(), actSem.clone().hashCode());

		// transformParser with SemanticContext.NONE and non-NONE
		ATNConfig tp1 = base.transformParser(s1, pred);
		assertSame(pred, tp1.getSemanticContext());
		ATNConfig tp2 = tp1.transformParser(s0);
		assertSame(pred, tp2.getSemanticContext());
		ATNConfig tp3 = tp1.transformParser(s0, c2);
		assertSame(c2, tp3.getContext());

		// contains() with multi-branch ArrayPredictionContext
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext joined = cache.join(c1, c2);
		ATNConfig wide = ATNConfig.create(s0, 1, joined);
		ATNConfig narrow = ATNConfig.create(s0, 1, c1);
		ATNConfig disjoint = ATNConfig.create(s0, 1, PredictionContext.EMPTY_FULL.getChild(99));
		assertTrue(wide.contains(narrow));
		assertFalse(wide.contains(disjoint));
		assertFalse(narrow.contains(wide));
		assertTrue(ATNConfig.create(s0, 1, cache.join(c1, PredictionContext.EMPTY_FULL)).contains(
			ATNConfig.create(s0, 1, PredictionContext.EMPTY_FULL)));
		assertFalse(narrow.contains(ATNConfig.create(s0, 1, PredictionContext.EMPTY_FULL)));
	}

	@Test
	public void epsilonClosureReentrancyDirectVsSubclassAndArrayRuleStop() {
		// Build a small 2-rule ATN: r0 calls r1 via RuleTransition, r1 stops at stop1
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState stop1 = new RuleStopState(); stop1.ruleIndex = 1;
		r1.stopState = stop1;
		BasicState followA = new BasicState(); followA.ruleIndex = 0;
		BasicState followB = new BasicState(); followB.ruleIndex = 0;
		BasicState afterTok = new BasicState(); afterTok.ruleIndex = 0;
		StarBlockStartState dec = new StarBlockStartState(); dec.decision = 0; dec.ruleIndex = 0;

		atn.addState(r0); atn.addState(dec); atn.addState(r1); atn.addState(stop1);
		atn.addState(followA); atn.addState(followB); atn.addState(afterTok); atn.addState(stop0);
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { stop0, stop1 };
		dec.addTransition(new RuleTransition(r1, 1, followA));
		dec.addTransition(new RuleTransition(r1, 1, followB));
		r1.addTransition(new EpsilonTransition(stop1));
		followA.addTransition(new AtomTransition(afterTok, 1));
		followB.addTransition(new AtomTransition(afterTok, 2));
		afterTok.addTransition(new EpsilonTransition(stop0));
		r0.addTransition(new EpsilonTransition(dec));
		atn.defineDecisionState(dec);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };

		// 1. Direct path: closeStartTransitions + ArrayPredictionContext at RULE_STOP (with and without EMPTY_FULL)
		ParserATNSimulator baseSim = new ParserATNSimulator(atn);
		EpsilonClosure ec = new EpsilonClosure(baseSim);
		ATNConfigSet out = new ATNConfigSet();
		ec.closeStartTransitions(dec, PredictionContext.EMPTY_FULL, out, false, new PredictionContextCache());
		assertTrue(out.size() >= 2);
		// Empty transitions state -> immediate return
		ec.closeStartTransitions(stop0, PredictionContext.EMPTY_FULL, new ATNConfigSet(), false, PredictionContextCache.UNCACHED);

		// ArrayPredictionContext at stop1 with both followA, followB, and EMPTY_FULL_STATE_KEY
		PredictionContext arrCtx = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { followA.stateNumber, followB.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });
		ATNConfigSet srcArr = new ATNConfigSet();
		srcArr.add(ATNConfig.create(stop1, 1, arrCtx));
		ATNConfigSet dstArr = new ATNConfigSet();
		ec.close(srcArr, dstArr, true, true, new PredictionContextCache(), true);
		assertTrue(dstArr.size() >= 2);

		// Also exercise collectPredicates == false (BFS bufferA / bufferB) and closeOne re-entrancy
		ATNConfigSet bfsDst = new ATNConfigSet();
		ec.close(srcArr, bfsDst, false, false, new PredictionContextCache(), false);
		assertTrue(ec.hasIntermediateBuffers());
		assertTrue(ec.isRetainedBufferAEmpty());
		assertNotNull(ec.retainedBusy());

		// Overriding subclass (isBaseSimulator == false) + re-entrant closeOne save/restore
		final int[] calls = { 0 };
		ParserATNSimulator subSim = new ParserATNSimulator(atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				calls[0]++;
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
			}
		};
		ATNConfigSet subOut = new ATNConfigSet();
		subSim.closure(srcArr, subOut, true, false, null, false);
		assertTrue(calls[0] >= 1);
		assertTrue(subOut.size() >= 2);
	}

	@Test
	public void atnLl1OverflowAndResetSimulatorScratch() {
		// Verify ATN unsigned-byte ll1Dense overflow (>= 256 alts) & ParserATNSimulator.reset()
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		StarBlockStartState dec = new StarBlockStartState(); dec.decision = 0;
		atn.addState(r0); atn.addState(dec); atn.addState(stop0);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new AtomTransition(stop0, 1));
		atn.defineDecisionState(dec);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };

		// Direct overflow write/read for alt >= 256
		atn.putLl1Overflow(0, 1, 300);
		assertEquals(300, atn.getLl1Overflow(0, 1));
		assertEquals(0, atn.getLl1Overflow(0, 2));
		atn.clearDFA();

		// Simulator reset on fresh (null scratch) and after allocation
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		sim.reset(); // null scratch path
		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(dec, 1, PredictionContext.EMPTY_FULL));
		sim.closure(src, new ATNConfigSet(), true, false, PredictionContextCache.UNCACHED, false);
		sim.reset(); // allocated scratch path
	}

	@Test
	public void staticLl1AnalyzerAllTransitionTypesAndEdgeGuards() {
		// 1. Guard returns on StaticLL1Analyzer.seed must leave dense all-zeros
		byte[] guardDense = new byte[32];
		ATN lexAtn = new ATN(ATNType.LEXER, 10);
		StaticLL1Analyzer.seed(lexAtn, guardDense, 16);

		ATN emptyParserAtn = new ATN(ATNType.PARSER, 10);
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 16); // null ruleToStartState
		emptyParserAtn.ruleToStartState = new RuleStartState[0];
		emptyParserAtn.ruleToStopState = new RuleStopState[0];
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 16); // empty ruleToStartState

		RuleStartState rs0 = new RuleStartState(); rs0.ruleIndex = 0;
		RuleStopState st0 = new RuleStopState(); st0.ruleIndex = 0;
		rs0.stopState = st0;
		emptyParserAtn.ruleToStartState = new RuleStartState[] { rs0 };
		emptyParserAtn.ruleToStopState = new RuleStopState[0];
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 16); // mismatched length

		emptyParserAtn.ruleToStopState = new RuleStopState[] { st0 };
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 16); // nDecs == 0
		BasicBlockStartState dBad = new BasicBlockStartState(); dBad.ruleIndex = 0; dBad.decision = 0;
		emptyParserAtn.decisionToState.add(dBad);
		StaticLL1Analyzer.seed(emptyParserAtn, new byte[8], 16); // dense too small
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 5); // maxTok >= stride
		StaticLL1Analyzer.seed(emptyParserAtn, guardDense, 16); // states.length == 0
		for (byte b : guardDense) {
			assertEquals("Guard early return must not write to dense table", 0, b);
		}

		// 2. Rich multi-word parser ATN (maxTok = 140 -> 3 long words) covering all transition types,
		//    transitive FOLLOW dependency growth (> 16 edges), direct RuleTransition from DecisionState,
		//    nullable/non-nullable callees, DEPTH_CALLER predicates, EOF atom, RangeTransition, Wildcard, Set(nil),
		//    NotSet (non-empty and empty), and invalid/null guards.
		int nRules = 22;
		ATN atn = new ATN(ATNType.PARSER, 140);
		RuleStartState[] starts = new RuleStartState[nRules];
		RuleStopState[] stops = new RuleStopState[nRules];
		for (int r = 0; r < nRules; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]);
			atn.addState(stops[r]);
		}
		// Leave rule 21 with null start/stop entries to test null guards in computeFirst/computeFollow
		atn.ruleToStartState = new RuleStartState[nRules + 1];
		atn.ruleToStopState = new RuleStopState[nRules + 1];
		System.arraycopy(starts, 0, atn.ruleToStartState, 0, nRules);
		System.arraycopy(stops, 0, atn.ruleToStopState, 0, nRules);

		// Chain rules 0..19 so rule r calls rule r+1 (which can reach stop) -> 19 follow dependencies (> 16 initial depCap!)
		for (int r = 0; r < 19; r++) {
			BasicState follow = new BasicState(); follow.ruleIndex = r;
			atn.addState(follow);
			starts[r].addTransition(new RuleTransition(starts[r + 1], r + 1, follow));
			follow.addTransition(new EpsilonTransition(stops[r]));
			// Also add a token at rule 0's follow so transitive follow propagates down all 19 rules
			if (r == 0) {
				follow.addTransition(new AtomTransition(stops[r], 5));
			}
			// Add caller-depth predicates on follow for rule 1 (ctx-dependent, ctx-independent, precedence)
			if (r == 1) {
				BasicState p1 = new BasicState(); p1.ruleIndex = r; atn.addState(p1);
				BasicState p2 = new BasicState(); p2.ruleIndex = r; atn.addState(p2);
				BasicState p3 = new BasicState(); p3.ruleIndex = r; atn.addState(p3);
				follow.addTransition(new PredicateTransition(p1, r, 0, true));
				p1.addTransition(new AtomTransition(stops[r], 6));
				follow.addTransition(new PredicateTransition(p2, r, 1, false));
				p2.addTransition(new AtomTransition(stops[r], 7));
				follow.addTransition(new PrecedencePredicateTransition(p3, 1));
				p3.addTransition(new AtomTransition(stops[r], 8));
			}
		}
		// Rule 19 is nullable (can go straight to stop) and also matches token 9
		starts[19].addTransition(new EpsilonTransition(stops[19]));
		starts[19].addTransition(new AtomTransition(stops[19], 9));

		// Rule 20 exercises Atom(EOF), Range (single word, multi-word, inverted, negative/EOF), Wildcard, Set(nil), NotSet
		BasicState mid20 = new BasicState(); mid20.ruleIndex = 20; atn.addState(mid20);
		starts[20].addTransition(new AtomTransition(stops[20], Token.EOF));
		starts[20].addTransition(new RangeTransition(stops[20], 10, 135)); // multi-word range spanning words 0, 1, 2
		starts[20].addTransition(new RangeTransition(stops[20], 20, 10));  // inverted range (from > to)
		starts[20].addTransition(new RangeTransition(stops[20], -5, 2));   // spans EOF
		starts[20].addTransition(new RangeTransition(stops[20], -5, -2));  // lo > hi
		starts[20].addTransition(new WildcardTransition(stops[20]));
		starts[20].addTransition(new SetTransition(stops[20], new IntervalSet())); // nil set
		starts[20].addTransition(new NotSetTransition(stops[20], IntervalSet.of(1, 5)));
		starts[20].addTransition(new NotSetTransition(stops[20], new IntervalSet())); // empty NotSet -> all [1..maxTok]
		starts[20].addTransition(new EpsilonTransition(mid20));

		// Add bad-callerFollow transitions to stops[19] (null target / out-of-range ruleIndex)
		BasicState badRuleState = new BasicState(); badRuleState.ruleIndex = 999; atn.addState(badRuleState);
		stops[19].addTransition(new EpsilonTransition(badRuleState));
		// Also test null state slot in atn.states
		atn.states.add(null);

		// Decision 0: nonGreedy -> skipped
		BasicBlockStartState dNonGreedy = new BasicBlockStartState();
		dNonGreedy.ruleIndex = 0; dNonGreedy.nonGreedy = true;
		atn.addState(dNonGreedy);
		dNonGreedy.addTransition(new AtomTransition(stops[0], 1));
		atn.defineDecisionState(dNonGreedy);

		// Decision 1: 0 transitions -> skipped
		BasicBlockStartState dZero = new BasicBlockStartState();
		dZero.ruleIndex = 0;
		atn.addState(dZero);
		atn.defineDecisionState(dZero);

		// Decision 2: direct RuleTransition (nullable rule 19 with followState) + Atom(13) + depth-0 Pred(14) + Atom(INVALID_TYPE=0)
		BasicBlockStartState dMain = new BasicBlockStartState();
		dMain.ruleIndex = 0;
		atn.addState(dMain);
		BasicState followMain = new BasicState(); followMain.ruleIndex = 0; atn.addState(followMain);
		followMain.addTransition(new AtomTransition(stops[0], 12));
		dMain.addTransition(new RuleTransition(starts[19], 19, followMain));
		dMain.addTransition(new AtomTransition(stops[0], 13));
		BasicState predTarget = new BasicState(); predTarget.ruleIndex = 0; atn.addState(predTarget);
		predTarget.addTransition(new AtomTransition(stops[0], 14));
		dMain.addTransition(new PredicateTransition(predTarget, 0, 0, false));
		dMain.addTransition(new AtomTransition(stops[0], Token.INVALID_TYPE)); // tok == 0 must not be seeded
		atn.defineDecisionState(dMain);

		// Decision 3: null entry in decisionToState -> skipped
		atn.decisionToState.add(null);

		int stride = 141;
		byte[] dense = new byte[atn.decisionToState.size() * stride];
		// First call without statesSnapshot
		StaticLL1Analyzer.seed(atn, dense, stride);
		assertEquals("Non-greedy decision must remain unseeded", 0, dense[1]);
		assertEquals("Token 13 uniquely selects alt 2", (byte) 2, dense[2 * stride + 13]);
		assertEquals("Depth-0 predicated token 14 must NOT be statically seeded", 0, dense[2 * stride + 14]);
		assertEquals("Token.INVALID_TYPE (0) must NOT be seeded", 0, dense[2 * stride]);

		// Second call with statesSnapshot populated
		atn.statesSnapshot = atn.states.toArray(new ATNState[atn.states.size()]);
		byte[] dense2 = new byte[atn.decisionToState.size() * stride];
		StaticLL1Analyzer.seed(atn, dense2, stride);
		assertEquals((byte) 2, dense2[2 * stride + 13]);
		assertEquals(0, dense2[2 * stride + 14]);
		assertEquals(0, dense2[2 * stride]);
	}

	@Test
	public void semanticContextCanonicalTieBreakingOnHashCollisions() {
		// Custom SemanticContext subclass with caller-specified hashCode to deterministically exercise
		// compareCanonical, compareArrays, and kindRank across all 5 ranks (Predicate, PrecedencePredicate, AND, OR, custom).
		class FixedHashContext extends SemanticContext {
			final int h;
			final int id;
			FixedHashContext(int h, int id) { this.h = h; this.id = id; }
			@Override public <T> boolean eval(org.antlr.v4.runtime.Recognizer<T, ?> parser, org.antlr.v4.runtime.RuleContext ctx) { return true; }
			@Override public int hashCode() { return h; }
			@Override public boolean equals(Object o) { return o instanceof FixedHashContext && ((FixedHashContext) o).id == this.id; }
		}
		class FixedHashContextB extends SemanticContext {
			final int h;
			FixedHashContextB(int h) { this.h = h; }
			@Override public <T> boolean eval(org.antlr.v4.runtime.Recognizer<T, ?> parser, org.antlr.v4.runtime.RuleContext ctx) { return true; }
			@Override public int hashCode() { return h; }
			@Override public boolean equals(Object o) { return o instanceof FixedHashContextB; }
		}

		// PrecedencePredicate(v).hashCode() == 31 + v, so we can manufacture exact hash collisions with ANY context!
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 2, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(1, 2, true);
		SemanticContext.PrecedencePredicate ppSameAsP1 = new SemanticContext.PrecedencePredicate(p1.hashCode() - 31);
		assertEquals(p1.hashCode(), ppSameAsP1.hashCode());

		// Pair sort (n == 2) with identical hashCode (Predicate vs PrecedencePredicate) in both orders
		SemanticContext andPair1 = SemanticContext.and(ppSameAsP1, p1);
		SemanticContext andPair2 = SemanticContext.and(p1, ppSameAsP1);
		assertEquals(andPair1, andPair2);

		// AND / OR hash collision with PrecedencePredicate & custom classes (exercises kindRank 0..4 and compareArrays)
		SemanticContext orInner1 = SemanticContext.or(p1, p2);
		SemanticContext orInner2 = SemanticContext.or(p1, new SemanticContext.Predicate(2, 3, false));
		SemanticContext.PrecedencePredicate ppSameAsOr = new SemanticContext.PrecedencePredicate(orInner1.hashCode() - 31);
		FixedHashContext customA = new FixedHashContext(orInner1.hashCode(), 1);
		FixedHashContextB customB = new FixedHashContextB(orInner1.hashCode());
		SemanticContext combinedAnd = SemanticContext.and(
			SemanticContext.and(orInner1, customB),
			SemanticContext.and(ppSameAsOr, customA));
		SemanticContext combinedAndRev = SemanticContext.and(
			SemanticContext.and(customA, ppSameAsOr),
			SemanticContext.and(customB, orInner1));
		assertEquals(combinedAnd, combinedAndRev);
		assertEquals(4, ((SemanticContext.AND) combinedAnd).opnds.length);

		// Also combine AND operands inside an OR (hits AND vs OR kindRank & compareArrays)
		SemanticContext andA = SemanticContext.and(p1, new SemanticContext.Predicate(3, 1, false));
		SemanticContext andB = SemanticContext.and(p1, new SemanticContext.Predicate(3, 2, false));
		FixedHashContext customSameAsAnd = new FixedHashContext(andA.hashCode(), 2);
		SemanticContext bigOr = SemanticContext.or(
			SemanticContext.or(andB, andA),
			SemanticContext.or(customSameAsAnd, orInner2));
		SemanticContext bigOrRev = SemanticContext.or(
			SemanticContext.or(orInner2, customSameAsAnd),
			SemanticContext.or(andA, andB));
		assertEquals(bigOr, bigOrRev);
		assertEquals(5, ((SemanticContext.OR) bigOr).opnds.length);

		// Force n > 16 array sort (Arrays.sort path) with deliberate hash collisions across custom contexts
		SemanticContext acc = new FixedHashContext(42, 0);
		for (int i = 1; i <= 20; i++) {
			acc = SemanticContext.and(acc, new FixedHashContext(42, i));
		}
		assertTrue(acc instanceof SemanticContext.AND);
		assertEquals(21, ((SemanticContext.AND) acc).opnds.length);
	}

	@Test
	public void clearableIntObjectHashMapSparseClearRemoveAndResize() {
		// 1. Large initial capacity (>= MIN_TRACK_TABLE_LEN = 256) so sparse clear runs directly
		ClearableIntObjectHashMap<String> big = new ClearableIntObjectHashMap<String>(200);
		big.clear(); // already-empty fast return
		big.put(0, "zero"); // hasEmptyKey = true
		big.put(7, "seven");
		big.put(13, "thirteen");
		big.clear(); // sparse O(k) clear including hasEmptyKey
		assertTrue(big.isEmpty());
		assertNull(big.get(0));
		assertNull(big.get(7));

		// 2. remove(key) disables sparse tracking -> falls back to super.clear()
		big.put(1, "one");
		big.put(2, "two");
		assertEquals("one", big.remove(1));
		big.clear();
		assertTrue(big.isEmpty());

		// 3. Small initial map that grows past MIN_TRACK_TABLE_LEN -> allocates touchedSlots on clear
		ClearableIntObjectHashMap<String> growing = new ClearableIntObjectHashMap<String>(4);
		for (int i = 1; i <= 200; i++) {
			growing.put(i, "v" + i);
		}
		growing.clear();
		assertTrue(growing.isEmpty());
		// Now sparse clear works on the grown map
		growing.put(5, "five");
		growing.clear();
		assertTrue(growing.isEmpty());
	}

	@Test
	public void epsilonClosureTrackedLongHashSetAndRuleStopSlowPaths() throws Exception {
		// 1. Exercise private EpsilonClosure.TrackedLongHashSet (0L twice, collisions, overflow > 64, resize, sparse & dense clear)
		Class<?> tlsCls = Class.forName("org.antlr.v4.runtime.atn.EpsilonClosure$TrackedLongHashSet");
		java.lang.reflect.Constructor<?> ctor = tlsCls.getDeclaredConstructor(int.class);
		ctor.setAccessible(true);
		Object set = ctor.newInstance(200);
		java.lang.reflect.Method addM = tlsCls.getMethod("add", long.class);
		java.lang.reflect.Method clearM = tlsCls.getMethod("clear");
		java.lang.reflect.Method isEmptyM = tlsCls.getMethod("isEmpty");
		clearM.invoke(set); // empty fast path
		assertEquals(Boolean.TRUE, addM.invoke(set, 0L));
		assertEquals(Boolean.FALSE, addM.invoke(set, 0L));
		for (int i = 1; i <= 10; i++) {
			assertEquals(Boolean.TRUE, addM.invoke(set, i * 1000003L));
		}
		assertEquals(Boolean.FALSE, addM.invoke(set, 1000003L));
		clearM.invoke(set); // sparse clear
		assertEquals(Boolean.TRUE, isEmptyM.invoke(set));

		// Overflow MAX_SPARSE_TRACK (64) and trigger resize (assigned == resizeAt)
		for (int i = 1; i <= 300; i++) {
			assertEquals(Boolean.TRUE, addM.invoke(set, (long) i));
		}
		clearM.invoke(set); // dense clear
		assertEquals(Boolean.TRUE, isEmptyM.invoke(set));

		// 2. Exercise walkRuleStopTransitionSlow (Epsilon, RuleTransition tailCall/non-tailCall, Action/Pred)
		//    and closeRuleStop with ArrayPredictionContext (statesSnapshot non-null vs null)
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState s0 = new RuleStopState(); s0.ruleIndex = 0; r0.stopState = s0;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState s1 = new RuleStopState(); s1.ruleIndex = 1; r1.stopState = s1;
		BasicState epsTarget = new BasicState(); epsTarget.ruleIndex = 0;
		BasicState follow1 = new BasicState(); follow1.ruleIndex = 0;
		BasicState follow2 = new BasicState(); follow2.ruleIndex = 0;
		BasicState actTarget = new BasicState(); actTarget.ruleIndex = 0;
		atn.addState(r0); atn.addState(s0); atn.addState(r1); atn.addState(s1);
		atn.addState(epsTarget); atn.addState(follow1); atn.addState(follow2); atn.addState(actTarget);
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1 };

		// Put outgoing Epsilon, RuleTransition (normal + tailCall), and ActionTransition directly on RuleStopState s0
		s0.addTransition(new EpsilonTransition(epsTarget, 0));
		epsTarget.addTransition(new AtomTransition(s0, 1));
		RuleTransition rtNormal = new RuleTransition(r1, 1, follow1);
		s0.addTransition(rtNormal);
		RuleTransition rtTail = new RuleTransition(r1, 1, follow2);
		rtTail.optimizedTailCall = true;
		s0.addTransition(rtTail);
		s0.addTransition(new ActionTransition(actTarget, 0, 0, false));
		actTarget.addTransition(new AtomTransition(s0, 2));
		r1.addTransition(new AtomTransition(s1, 3));
		follow1.addTransition(new AtomTransition(s0, 4));
		follow2.addTransition(new AtomTransition(s0, 5));

		atn.decisionToDFA = new DFA[0];
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		PredictionContextCache cache = new PredictionContextCache();

		// ArrayPredictionContext with both non-empty return states AND EMPTY_FULL_STATE_KEY
		PredictionContext apc = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { follow1.stateNumber, follow2.stateNumber, PredictionContext.EMPTY_FULL_STATE_KEY });

		// First with statesSnapshot == null
		atn.statesSnapshot = null;
		ATNConfigSet src1 = new ATNConfigSet();
		src1.add(ATNConfig.create(s0, 1, apc));
		src1.add(ATNConfig.create(s0, 2, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet dst1 = new ATNConfigSet();
		sim.closure(src1, dst1, true, false, cache, false);
		assertFalse(dst1.isEmpty());

		// Second with statesSnapshot populated AND collectPredicates = false
		atn.statesSnapshot = atn.states.toArray(new ATNState[atn.states.size()]);
		ATNConfigSet dst2 = new ATNConfigSet();
		sim.closure(src1, dst2, false, false, cache, false);
		assertFalse(dst2.isEmpty());

		// Also with explicit intermediate config set in closure(...)
		ATNConfigSet intermediate = new ATNConfigSet();
		ATNConfigSet dst3 = new ATNConfigSet();
		sim.closure(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL),
			dst3, intermediate, new HashSet<ATNConfig>(), false, true, cache, 0, false);
		assertFalse(intermediate.isEmpty());
	}

	@Test
	public void atnConfigSetPruneShadowedLexerStopsToArrayAndOptimize() {
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStopState stop1 = new RuleStopState(); stop1.ruleIndex = 0; stop1.noNonEpsilonOptimizedTransitions = true;
		RuleStopState stop2 = new RuleStopState(); stop2.ruleIndex = 1; stop2.noNonEpsilonOptimizedTransitions = true;
		RuleStopState stop3 = new RuleStopState(); stop3.ruleIndex = 2; stop3.noNonEpsilonOptimizedTransitions = true;
		BasicState b1 = new BasicState(); b1.ruleIndex = 0;
		atn.addState(stop1); atn.addState(stop2); atn.addState(stop3); atn.addState(b1);

		ATNConfigSet set = new ATNConfigSet();
		ATNConfig cStop1 = ATNConfig.create(stop1, 1, PredictionContext.EMPTY_FULL);
		ATNConfig cStop2 = ATNConfig.create(stop2, 2, PredictionContext.EMPTY_FULL);
		ATNConfig cStop3 = ATNConfig.create(stop3, 3, PredictionContext.EMPTY_FULL);
		// Add two non-stop configs with same (state, alt=1) but different SemanticContext -> populates unmerged
		ATNConfig cMid1 = ATNConfig.create(b1, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false));
		ATNConfig cMid2 = ATNConfig.create(b1, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 1, false));
		set.add(cStop1);
		set.add(cStop2);
		set.add(cMid1);
		set.add(cStop3);
		set.add(cMid2);
		assertEquals(5, set.size());
		assertEquals("Before pruning, multiple alts exist -> INVALID_ALT_NUMBER",
			ATN.INVALID_ALT_NUMBER, set.getUniqueAlt());

		// pruneShadowedLexerStops keeps stop1, cMid1, cMid2 (all alt 1) and drops stop2 (alt 2), stop3 (alt 3),
		// rebuilding mergedConfigs, unmerged, AND recomputing uniqueAlt back to 1!
		set.pruneShadowedLexerStops();
		assertEquals(3, set.size());
		assertEquals("Recomputed uniqueAlt after pruning shadowed stops must be 1", 1, set.getUniqueAlt());
		assertTrue(set.contains(cStop1));
		assertTrue(set.contains(cMid1));
		assertTrue(set.contains(cMid2));
		assertFalse(set.contains(cStop2));

		// toArray(T[]) with exact length and oversized array (sets a[n] = null)
		ATNConfig[] exact = new ATNConfig[3];
		assertSame(exact, set.toArray(exact));
		ATNConfig[] bigger = new ATNConfig[5];
		bigger[3] = cStop1;
		assertSame(bigger, set.toArray(bigger));
		assertNull(bigger[3]);

		// optimizeConfigs with n > 2 and ArrayPredictionContext (both parserSim != null and null)
		PredictionContext apc = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 10, 20 });
		ATNConfigSet optSet = new ATNConfigSet();
		optSet.add(ATNConfig.create(b1, 1, apc));
		optSet.add(ATNConfig.create(b1, 2, apc));
		optSet.add(ATNConfig.create(b1, 3, new SingletonPredictionContext(apc, 30)));
		ParserATNSimulator pSim = new ParserATNSimulator(atn);
		optSet.optimizeConfigs(pSim);
		assertEquals(3, optSet.size());
	}

	@Test
	public void lexerPredEdgeTableDeepTreesStartPredsAndPutGuards() {
		// Build a minimal Lexer ATN with 3 chained semantic predicates for edge resolution and 2 predicates for start state
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState modeStart = new TokensStartState(); modeStart.decision = 0;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0; r0.stopState = stop0;
		BasicState afterChar = new BasicState(); afterChar.ruleIndex = 0;
		BasicState p1State = new BasicState(); p1State.ruleIndex = 0;
		BasicState p2State = new BasicState(); p2State.ruleIndex = 0;
		BasicState p3State = new BasicState(); p3State.ruleIndex = 0;
		atn.addState(modeStart); atn.addState(r0); atn.addState(stop0);
		atn.addState(afterChar); atn.addState(p1State); atn.addState(p2State); atn.addState(p3State);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];

		// Mode start -> r0 -> pred(0,0) -> pred(0,1) -> 'a' -> pred(0,2) -> pred(0,3) -> pred(0,4) -> 'b' -> stop0
		BasicState sp1 = new BasicState(); sp1.ruleIndex = 0; atn.addState(sp1);
		BasicState sp2 = new BasicState(); sp2.ruleIndex = 0; atn.addState(sp2);
		modeStart.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new PredicateTransition(sp1, 0, 0, false));
		sp1.addTransition(new PredicateTransition(sp2, 0, 1, false));
		sp2.addTransition(new AtomTransition(afterChar, 'a'));
		afterChar.addTransition(new PredicateTransition(p1State, 0, 2, false));
		p1State.addTransition(new PredicateTransition(p2State, 0, 3, false));
		p2State.addTransition(new PredicateTransition(p3State, 0, 4, false));
		p3State.addTransition(new AtomTransition(stop0, 'b'));
		atn.defineDecisionState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };

		final boolean[] predVals = new boolean[] { true, true, true, true, true };
		org.antlr.v4.runtime.Lexer lex = new org.antlr.v4.runtime.Lexer(CharStreams.fromString("ab")) {
			@Override public String[] getRuleNames() { return new String[] { "T" }; }
			@Override public String getGrammarFileName() { return "PredLex.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext _localctx, int ruleIndex, int predIndex) {
				return predVals[predIndex];
			}
		};
		LexerATNSimulator sim = new LexerATNSimulator(lex, atn);
		lex.setInterpreter(sim);

		// 1. resolveFastStartState cold (records 2-deep predStartRoot) & warm hit & alternate branch replay
		DFAState startTrue = LexerPredEdgeTable.resolveFastStartState(sim, lex.getInputStream(), 0);
		assertNotNull(startTrue);
		DFAState startWarm = LexerPredEdgeTable.resolveFastStartState(sim, lex.getInputStream(), 0);
		assertSame(startTrue, startWarm);

		// Flip pred 1 to false -> replays pred 0 (true) and captures new branch at depth 2
		predVals[1] = false;
		DFAState startBranch2 = LexerPredEdgeTable.resolveFastStartState(sim, lex.getInputStream(), 0);
		assertNotNull(startBranch2);
		DFAState startBranch2Warm = LexerPredEdgeTable.resolveFastStartState(sim, lex.getInputStream(), 0);
		assertSame(startBranch2, startBranch2Warm);

		// 2. resolveFast on 'a' with 3-deep predicate tree (pred 2, 3, 4) -> cold capture, warm 3-deep hit, branch replay
		predVals[1] = true;
		DFAState tAllTrue = LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a');
		assertNotNull(tAllTrue);
		DFAState tAllTrueWarm = LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a');
		assertSame(tAllTrue, tAllTrueWarm);

		// Flip pred 4 -> replays depth 2 (preds 2, 3) and captures depth-3 false branch
		predVals[4] = false;
		DFAState tFalse4 = LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a');
		assertNotNull(tFalse4);
		DFAState tFalse4Warm = LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a');
		assertSame(tFalse4, tFalse4Warm);

		// Flip pred 3 -> replays depth 1 and captures depth-2 false branch
		predVals[3] = false;
		DFAState tFalse3 = LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a');
		assertNotNull(tFalse3);
		assertSame(tFalse3, LexerPredEdgeTable.resolveFast(sim, lex.getInputStream(), startTrue, startTrue, 'a'));

		// 3. putStart invalid-length guards (<= 0 and > MAX_PRED_DEPTH)
		LexerPredEdgeTable tbl = new LexerPredEdgeTable(null, 0);
		tbl.putStart(new int[0], new int[0], new boolean[0], 0, startTrue);
		assertNull(tbl.predStartRoot);
		tbl.putStart(new int[10], new int[10], new boolean[10], 9, startTrue);
		assertNull(tbl.predStartRoot);
	}

	@Test
	public void parserATNSimulatorAddDFAContextStateAndUseContextLl1Guard() {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState s0 = new RuleStopState(); s0.ruleIndex = 0; r0.stopState = s0;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; dec.decision = 0;
		BasicState b1 = new BasicState(); b1.ruleIndex = 0;
		atn.addState(r0); atn.addState(s0); atn.addState(dec); atn.addState(b1);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new AtomTransition(b1, 1));
		b1.addTransition(new EpsilonTransition(s0));
		atn.defineDecisionState(dec);
		DFA dfa = new DFA(dec, 0);
		atn.decisionToDFA = new DFA[] { dfa };
		atn.ensureLl1Dense(1);

		// Direct ParserATNSimulator instance (isBaseSimulator == true) exercises sc.retainedContextConfigs & localSuffix
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ATNConfigSet configs = new ATNConfigSet();
		configs.add(ATNConfig.create(b1, 1, PredictionContext.EMPTY_FULL));
		configs.add(ATNConfig.create(b1, 2, PredictionContext.EMPTY_LOCAL));
		configs.add(ATNConfig.create(b1, 3, new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7)));
		DFAState state = sim.addDFAContextState(dfa, configs, 11, new PredictionContextCache());
		assertNotNull(state);
		// Second call reuses sc.retainedContextConfigs and hits existing DFA state
		DFAState state2 = sim.addDFAContextState(dfa, configs, 11, new PredictionContextCache());
		assertSame(state, state2);

		// 4-arg adaptivePredict(..., useContext=true) must NOT short-circuit via ll1Dense
		CommonTokenStream toks = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(1, "a"))));
		final boolean[] execCalled = new boolean[1];
		ParserATNSimulator spySim = new ParserATNSimulator(atn) {
			@Override
			protected int execDFA(DFA d, TokenStream input, int startIndex, SimulatorState state) {
				execCalled[0] = true;
				return super.execDFA(d, input, startIndex, state);
			}
		};
		// Seed ll1Dense via 3-arg call first
		assertEquals(1, spySim.adaptivePredict(toks, 0, null));
		execCalled[0] = false;
		// 4-arg call with useContext=true must bypass ll1Dense and invoke execDFA
		assertEquals(1, spySim.adaptivePredict(toks, 0, null, true));
		assertTrue("4-arg adaptivePredict(useContext=true) must not short-circuit via ll1Dense", execCalled[0]);
	}

	@Test
	public void tryFastSllEvaluatesCtxIndependentPredicatesAndFallsBackSafely() {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState s0r = new RuleStopState(); s0r.ruleIndex = 0; r0.stopState = s0r;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; dec.decision = 0;
		BasicState b1 = new BasicState(); b1.ruleIndex = 0;
		atn.addState(r0); atn.addState(s0r); atn.addState(dec); atn.addState(b1);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0r };
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new AtomTransition(b1, 1));
		b1.addTransition(new EpsilonTransition(s0r));
		atn.defineDecisionState(dec);
		DFA dfa = new DFA(dec, 0);
		atn.decisionToDFA = new DFA[] { dfa };
		atn.ensureLl1Dense(1);

		final boolean[] pred0 = { false };
		final boolean[] pred1 = { true };
		final int[] ctxDepCalls = { 0 };
		final CommonTokenStream toks = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		Parser parser = new Parser(toks) {
			@Override public String[] getTokenNames() { return new String[] { "", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "T.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				if (predIndex == 0) return pred0[0];
				if (predIndex == 1) return pred1[0];
				ctxDepCalls[0]++;
				return true;
			}
		};
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.SLL);

		DFAState start = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		DFAState accept = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		accept.setAcceptState(new AcceptStateInfo(1));
		start.setTarget(1, accept);
		dfa.s0.set(start);

		// 1. Context-independent AND/OR + PrecedencePredicate in SLL mode
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext pAnd = SemanticContext.and(p0, new SemanticContext.PrecedencePredicate(0));
		SemanticContext pOr = SemanticContext.or(p0, p1);
		accept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(pAnd, 1),
			new DFAState.PredPrediction(pOr, 2),
			new DFAState.PredPrediction(SemanticContext.NONE, 3)
		};
		assertEquals(2, sim.tryFastSll(toks, 0));

		// 2. When none match (no NONE fallback), returns 0 so NoViableAltException uses authentic ctx
		pred0[0] = false; pred1[0] = false;
		accept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(p1, 2)
		};
		assertEquals(0, sim.tryFastSll(toks, 0));

		// 3. Context-dependent predicate returns 0 WITHOUT invoking sempred
		SemanticContext ctxDep = new SemanticContext.Predicate(0, 2, true);
		accept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p1, 1),
			new DFAState.PredPrediction(ctxDep, 2)
		};
		assertEquals(0, sim.tryFastSll(toks, 0));
		assertEquals(0, ctxDepCalls[0]);

		// 4. LL mode: unique match succeeds, ambiguous match (2 true) falls back to 0
		sim.setPredictionMode(PredictionMode.LL);
		accept.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(p0, 1),
			new DFAState.PredPrediction(p1, 2)
		};
		pred0[0] = false; pred1[0] = true;
		assertEquals(2, sim.tryFastSll(toks, 0));
		pred0[0] = true; pred1[0] = true;
		assertEquals(0, sim.tryFastSll(toks, 0));
	}
}
