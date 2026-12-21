/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 5 ATN and concurrency optimizations:
 * {@link ThreadScratchPool#isCurrentThreadVirtual()} plain vs subclass thread
 * fast path and {@code clearAndTrim()}, {@link ConcurrentContextInterner}
 * empty-shard clear and {@code emptyChildrenDirty} JMM ordering,
 * {@link PrecedenceLL1Analyzer} incremental {@code blockedWalked} +
 * {@code seededTokens}, {@link LexerAcyclicRuleAnalyzer} high-alt bitmask
 * fallback and deep-stack in-place growth, {@link PredictionContext#join}
 * outlined {@code joinGeneral}/{@code insertSingletonIntoArray},
 * {@link PredictionContextCache} {@code UNCACHED} gate and probe-0/collision
 * {@code JoinContextMap}, and {@link SemanticContext} swap/equal-hash paths.
 */
public class TestWave5AtnCoverage {

	@Test
	public void testThreadScratchPoolVirtualCheckAndClearAndTrim() throws Exception {
		// Plain Thread fast path (current.getClass() == Thread.class)
		assertFalse(ThreadScratchPool.isCurrentThreadVirtual());

		// Thread subclass invokes VirtualThreadDetector lazy MethodHandle lookup
		final AtomicBoolean subIsVirtual = new AtomicBoolean(true);
		Thread sub = new Thread() {
			@Override
			public void run() {
				subIsVirtual.set(ThreadScratchPool.isCurrentThreadVirtual());
			}
		};
		sub.start();
		sub.join(5000L);
		assertFalse("Platform Thread subclass must not be classified as virtual", subIsVirtual.get());

		// Exercise ThreadScratch.clearAndTrim()
		ThreadScratchPool.ThreadScratch ts = ThreadScratchPool.acquirePlatform();
		assertNotNull(ts);
		ts.clearAndTrim();
		ThreadScratchPool.releasePlatform(ts);
	}

	@Test
	public void testConcurrentContextInternerClearAndEmptyChildrenDirty() {
		ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 64);
		interner.hintMaxState(32);
		// Clearing when emptyChildrenDirty == false and all shards have null tables must be a safe no-op
		interner.clear();
		assertEquals(0, interner.size());

		// Intern depth-1 children for both EMPTY_LOCAL and EMPTY_FULL
		PredictionContext localChild = PredictionContext.EMPTY_LOCAL.getChild(5);
		PredictionContext fullChild = PredictionContext.EMPTY_FULL.getChild(7);
		PredictionContext deepChild = localChild.getChild(9);
		assertSame(localChild, interner.intern(localChild));
		assertSame(localChild, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5)));
		assertSame(fullChild, interner.intern(fullChild));
		assertSame(fullChild, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7)));
		assertSame(deepChild, interner.intern(deepChild));
		assertEquals(3, interner.size());

		// Clear resets both occupied shards and dirty emptyChildren array
		interner.clear();
		assertEquals(0, interner.size());
		assertNull(interner.get(localChild));
		assertNull(interner.get(fullChild));
		assertNull(interner.get(deepChild));

		// Re-interning after clear must re-arm emptyChildrenDirty so a subsequent clear also wipes it
		assertSame(localChild, interner.intern(localChild));
		interner.clear();
		assertNull("Re-interned depth-1 child must be cleared on second clear()", interner.get(localChild));
	}

	@Test
	public void testLexerAcyclicRuleAnalyzerHighAltAndDeepStackGrowth() {
		// Build a 90-state acyclic chain (exceeds initial 64-slot DFS stack) + 1 cyclic state
		ATN atn = new ATN(ATNType.LEXER, 70);
		atn.ruleToStartState = new RuleStartState[70];
		atn.ruleToStopState = new RuleStopState[70];
		atn.ruleToTokenType = new int[70];
		for (int i = 0; i < 70; i++) {
			atn.ruleToTokenType[i] = i + 1;
		}
		TokensStartState modeStart = addState(atn, new TokensStartState());
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		RuleStartState deepRule = newRule(atn, 0);
		ATNState prev = deepRule;
		for (int i = 0; i < 80; i++) {
			BasicState next = addState(atn, new BasicState());
			prev.addTransition(new AtomTransition(next, 'a'));
			prev = next;
		}
		prev.addTransition(new AtomTransition(deepRule.stopState, 'b'));
		modeStart.addTransition(new EpsilonTransition(deepRule));

		RuleStartState cycRule = newRule(atn, 1);
		PlusBlockStartState cycBlk = addState(atn, new PlusBlockStartState());
		BlockEndState cycEnd = addState(atn, new BlockEndState());
		PlusLoopbackState cycLoop = addState(atn, new PlusLoopbackState());
		cycBlk.endState = cycEnd;
		cycBlk.loopBackState = cycLoop;
		atn.defineDecisionState(cycLoop);
		cycRule.addTransition(new EpsilonTransition(cycBlk));
		cycBlk.addTransition(new AtomTransition(cycEnd, 'z'));
		cycEnd.addTransition(new EpsilonTransition(cycLoop));
		cycLoop.addTransition(new EpsilonTransition(cycBlk));
		cycLoop.addTransition(new EpsilonTransition(cycRule.stopState));
		modeStart.addTransition(new EpsilonTransition(cycRule));

		for (int i = 2; i < 70; i++) {
			RuleStartState r = newRule(atn, i);
			r.addTransition(new AtomTransition(r.stopState, 'c'));
			modeStart.addTransition(new EpsilonTransition(r));
		}

		// Intentionally leave some states unoptimized to exercise u.isOptimized() false branch
		deepRule.addOptimizedTransition(deepRule.transition(0));
		deepRule.freezeOptimizedTransitions();

		boolean[] acyc = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(atn);
		assertNotNull(acyc);
		assertTrue("Deep 80-hop acyclic chain must prove acyclic with stack growth", acyc[deepRule.stateNumber]);
		assertFalse("Self-looping rule must prove cyclic", acyc[cycRule.stateNumber]);

		// High-alt (>= 64) pure acyclic alt succeeds via hasPureAcyclicHighAlt
		ATNConfigSet highPure = new ATNConfigSet();
		highPure.add(ATNConfig.create(cycLoop, 1, PredictionContext.EMPTY_LOCAL));
		highPure.add(ATNConfig.create(deepRule, 65, PredictionContext.EMPTY_LOCAL));
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(highPure, highPure.size(), acyc));

		// High-alt (>= 64) mixed acyclic + cyclic configs in same alt returns false
		ATNConfigSet highMixed = new ATNConfigSet();
		highMixed.add(ATNConfig.create(deepRule, 65, PredictionContext.EMPTY_LOCAL));
		highMixed.add(ATNConfig.create(cycLoop, 65, PredictionContext.EMPTY_LOCAL));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(highMixed, highMixed.size(), acyc));
	}

	@Test
	public void testPrecedenceLL1AnalyzerIncrementalBlockedWalkAndSeededTokens() {
		// Left-recursive rule: expr : ID ( '+' {prec>=4}? expr | '*' {prec>=5}? expr )* ;
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[1];
		atn.ruleToStopState = new RuleStopState[1];
		RuleStartState r0 = newRule(atn, 0);
		r0.isPrecedenceRule = true;

		BasicState afterId = addState(atn, new BasicState());
		StarLoopEntryState starEntry = addState(atn, new StarLoopEntryState());
		starEntry.precedenceRuleDecision = true;
		StarBlockStartState starBlk = addState(atn, new StarBlockStartState());
		BlockEndState starEnd = addState(atn, new BlockEndState());
		StarLoopbackState starLoop = addState(atn, new StarLoopbackState());
		LoopEndState loopEnd = addState(atn, new LoopEndState());
		starBlk.endState = starEnd;
		starEntry.loopBackState = starLoop;
		starLoop.ruleIndex = 0;
		loopEnd.loopBackState = starLoop;
		atn.defineDecisionState(starEntry);
		atn.defineDecisionState(starBlk);

		r0.addTransition(new AtomTransition(afterId, 1));
		afterId.addTransition(new EpsilonTransition(starEntry));
		starEntry.addTransition(new EpsilonTransition(starBlk));
		starEntry.addTransition(new EpsilonTransition(loopEnd));
		loopEnd.addTransition(new EpsilonTransition(r0.stopState));

		// Alt 1: prec >= 4, token 2 ('+'), recursive expr call
		BasicState a1Pred = addState(atn, new BasicState());
		BasicState a1Tok = addState(atn, new BasicState());
		starBlk.addTransition(new EpsilonTransition(a1Pred));
		a1Pred.addTransition(new PrecedencePredicateTransition(a1Tok, 4));
		a1Tok.addTransition(new AtomTransition(starEnd, 2));

		// Alt 2: prec >= 5, token 3 ('*'), recursive expr call
		BasicState a2Pred = addState(atn, new BasicState());
		BasicState a2Tok = addState(atn, new BasicState());
		starBlk.addTransition(new EpsilonTransition(a2Pred));
		a2Pred.addTransition(new PrecedencePredicateTransition(a2Tok, 5));
		a2Tok.addTransition(new AtomTransition(starEnd, 3));

		starEnd.addTransition(new EpsilonTransition(starLoop));
		starLoop.addTransition(new EpsilonTransition(starEntry));

		atn.decisionToDFA = new DFA[] { new DFA(starEntry, 0), new DFA(starBlk, 1) };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.ruleIndex = 0;
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}

		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();
		atn.ensureStaticLl1Seeded();
		assertNotNull("Left-recursive precedence rule must synthesize static precedence tables",
			atn.precedenceLL1);
		assertNotNull(atn.precedenceLL1[0]);
		// Precedence 0 allows entering on '+' (token 2) and '*' (token 3); prec 5 blocks '+' (exit = alt 2)
		assertEquals(1, atn.cachedPrecedenceAlt(0, 0, 2));
		assertEquals(1, atn.cachedPrecedenceAlt(0, 0, 3));
		assertEquals(2, atn.cachedPrecedenceAlt(0, 5, 2));
		assertEquals(1, atn.cachedPrecedenceAlt(0, 5, 3));
		assertEquals(2, atn.cachedPrecedenceAlt(0, 6, 3));
	}

	@Test
	public void testPredictionContextJoinCacheAndSemanticContextHashSwapAndCollision() {
		PredictionContext base = PredictionContext.EMPTY_FULL.getChild(10);
		PredictionContext s1 = base.getChild(20);
		PredictionContext s2 = base.getChild(30);
		PredictionContext s3 = base.getChild(40);
		PredictionContext s4 = base.getChild(50);
		PredictionContext s5 = base.getChild(60);
		PredictionContext s6 = base.getChild(70);

		// 1. UNCACHED join exercises PredictionContextCache.join !enableCache path + joinGeneral + insertSingletonIntoArray (len <= 4 & len > 4)
		PredictionContext u12 = PredictionContextCache.UNCACHED.join(s2, s1); // r0 > r1 branch
		assertEquals(2, u12.size());
		PredictionContext u3 = PredictionContextCache.UNCACHED.join(u12, s3);
		PredictionContext u4 = PredictionContextCache.UNCACHED.join(u3, s4);
		PredictionContext u5 = PredictionContextCache.UNCACHED.join(u4, s5); // len == 4 -> 5
		PredictionContext u6 = PredictionContextCache.UNCACHED.join(u5, s6); // len == 5 -> 6 (> 4 arraycopy branch!)
		assertEquals(6, u6.size());
		assertEquals(20, u6.getReturnState(0));
		assertEquals(70, u6.getReturnState(5));
		// Join array with existing returnState (same parent -> returns arr) & different parent (merges in place)
		assertSame(u6, PredictionContextCache.UNCACHED.join(u6, s3));
		PredictionContext altParent = PredictionContext.EMPTY_FULL.getChild(99).getChild(40);
		PredictionContext mergedArr = PredictionContextCache.UNCACHED.join(u6, altParent);
		assertEquals(6, mergedArr.size());
		// Join two distinct arrays via joinGeneral
		PredictionContext arrB = PredictionContextCache.UNCACHED.join(
			PredictionContext.EMPTY_FULL.getChild(11).getChild(25),
			PredictionContext.EMPTY_FULL.getChild(11).getChild(75));
		PredictionContext joinedArrays = PredictionContextCache.UNCACHED.join(u12, arrB);
		assertEquals(4, joinedArrays.size());

		// 2. Cached join exercises probe-0 hit AND hash-collision getProbe loop
		PredictionContextCache cache = new PredictionContextCache();
		for (int i = 0; i < 40; i++) {
			PredictionContext a = base.getChild(100 + i);
			PredictionContext b = base.getChild(200 + i);
			PredictionContext r1 = cache.join(a, b);
			PredictionContext r2 = cache.join(a, b);
			assertSame(r1, r2);
		}
		// Re-probe all 40 pairs to cover both primary slot and displaced linear-probe slots
		for (int i = 0; i < 40; i++) {
			PredictionContext a = base.getChild(100 + i);
			PredictionContext b = base.getChild(200 + i);
			assertNotNull(cache.join(a, b));
		}

		// 3. SemanticContext.and/or: ha < hb, ha > hb swap, ha == hb equal, and ha == hb distinct hash collision
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(2, 1, false);
		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext and21 = SemanticContext.and(p2, p1);
		assertEquals(and12, and21);
		SemanticContext or12 = SemanticContext.or(p1, p2);
		SemanticContext or21 = SemanticContext.or(p2, p1);
		assertEquals(or12, or21);
		assertSame(p1, SemanticContext.and(p1, new SemanticContext.Predicate(1, 0, false)));
		assertSame(p1, SemanticContext.or(p1, new SemanticContext.Predicate(1, 0, false)));

		// Deliberate equal-hash distinct SemanticContext instances exercising andEqualHash / orEqualHash
		SemanticContext colA = new FixedHashSemanticContext(777, "A");
		SemanticContext colB = new FixedHashSemanticContext(777, "B");
		SemanticContext colAnd = SemanticContext.and(colA, colB);
		assertTrue(colAnd instanceof SemanticContext.AND);
		assertEquals(2, ((SemanticContext.AND) colAnd).opnds.length);
		SemanticContext colOr = SemanticContext.or(colA, colB);
		assertTrue(colOr instanceof SemanticContext.OR);
		assertEquals(2, ((SemanticContext.OR) colOr).opnds.length);
		assertSame(colA, SemanticContext.and(colA, new FixedHashSemanticContext(777, "A")));
		assertSame(colA, SemanticContext.or(colA, new FixedHashSemanticContext(777, "A")));
	}

	private static final class FixedHashSemanticContext extends SemanticContext {
		private final int hash;
		private final String tag;

		FixedHashSemanticContext(int hash, String tag) {
			this.hash = hash;
			this.tag = tag;
		}

		@Override
		public <T> boolean eval(org.antlr.v4.runtime.Recognizer<T, ?> parser, org.antlr.v4.runtime.RuleContext parserCallStack) {
			return true;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object obj) {
			return obj instanceof FixedHashSemanticContext && tag.equals(((FixedHashSemanticContext) obj).tag);
		}
	}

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
}
