/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link AtnOptRegistry}, {@link AtnAotRegistrySupport}, {@link DfaEvictor},
 * {@link LexerATNSimulator}, {@link LexerMintermEdgeCache},
 * {@link LexerPredEdgeTable}, and {@link ConcurrentContextInterner}.
 */
public class TestCovAtnRegistryEvictorAotAndInternerIter4 {

	private static ATN newLexerAtn(int nModes) {
		ATN atn = new ATN(ATNType.LEXER, 10);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		rs.stopState = stop;
		BasicState mid = new BasicState(); mid.ruleIndex = 0;
		atn.addState(rs); atn.addState(stop); atn.addState(mid);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		eps(rs, mid);
		atom(mid, stop, 'a');
		atn.modeToDFA = new DFA[nModes];
		for (int m = 0; m < nModes; m++) {
			TokensStartState ts = new TokensStartState(); ts.atn = atn;
			atn.addState(ts);
			atn.modeToStartState.add(ts);
			atn.defineDecisionState(ts);
			eps(ts, rs);
			atn.modeToDFA[m] = new DFA(ts, m);
		}
		return atn;
	}

	private static ATN newParserAtn(int nDecs) {
		ATN atn = new ATN(ATNType.PARSER, 8);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		rs.stopState = stop;
		atn.addState(rs); atn.addState(stop);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.decisionToDFA = new DFA[nDecs];
		for (int d = 0; d < nDecs; d++) {
			BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
			BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
			dec.endState = be; be.startState = dec;
			atn.defineDecisionState(dec);
			BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
			BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
			eps(dec, a1); eps(dec, a2);
			atom(a1, be, 1); atom(a2, be, 2);
			eps(be, stop);
			atn.decisionToDFA[d] = new DFA(dec, d);
		}
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
		return atn;
	}

	private static final class SimpleLexer extends Lexer {
		boolean predResult = true;

		SimpleLexer(CharStream input, ATN atn) {
			super(input);
			setInterpreter(new LexerATNSimulator(this, atn));
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "Simple.g4"; }
		@Override public ATN getATN() { return _interp.atn; }

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			return predResult;
		}
	}

	@Test
	public void testAtnOptRegistryAndAtnAotRegistrySupportBranches() {
		// 1. AtnOptRegistry flat-table + guard + non-ASCII + AOT clear/reseed branches!
		ATN pAtn = newParserAtn(2);
		AtnOptRegistry reg = AtnOptRegistry.getOrCreate(pAtn);
		FlatParserDfaTable t0 = new FlatParserDfaTable(
			new byte[] { 0, 1, 1 }, new short[] { 1, 1, 1 }, new short[4], 1, 1, 2, false, false);
		MultiHopContextGuard.FlatGuardSet g0 = new MultiHopContextGuard.FlatGuardSet(
			t0, new MultiHopContextGuard[0], new int[0]);

		// Out-of-bounds / negative queries
		assertNull(reg.getFlatParserDfa(-1));
		assertNull(reg.getFlatParserDfa(99));
		assertNull(reg.getFlatParserGuardSet(-1));
		assertNull(reg.getFlatParserGuardSet(99));
		assertNull(reg.getNonAsciiSidecar(-1));
		assertNull(reg.getNonAsciiSidecar(99));
		reg.clearAndReseedFlatTable(-1);

		// Publish null when already null (fast-return line 520!)
		reg.publishFlatTableWithGuards(0, null, null);
		// Publish table + guard, then compareAndClearFlatTable with mismatched expected vs matching expected (line 545!)
		reg.publishFlatTableWithGuards(0, t0, g0);
		assertSame(t0, reg.getFlatParserDfa(0));
		assertSame(g0, reg.getFlatParserGuardSet(0));
		FlatParserDfaTable other = new FlatParserDfaTable(
			new byte[] { 0, 1, 1 }, new short[] { 1, 1, 1 }, new short[4], 1, 1, 2, false, false);
		reg.compareAndClearFlatTable(0, other); // mismatch -> stays
		assertSame(t0, reg.getFlatParserDfa(0));
		reg.compareAndClearFlatTable(0, t0); // match -> clears BOTH flatTables[0] and flatParserGuards[0]!
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserGuardSet(0));

		// Re-publish with guard, then clearFlatParserDfa while flatParserState == null (line 643!)
		reg.publishFlatTableWithGuards(0, t0, g0);
		reg.clearFlatParserDfa(0);
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserGuardSet(0));
		// Second clearAndReseedFlatTable when already matching seed (null) -> early return!
		reg.clearAndReseedFlatTable(0);

		// 2. AtnAotRegistrySupport: getOrDecodeAotPrecedenceEntry triggering ensureAotParserDecoded (lines 155..156!)
		//    with non-BlobSource parser source -> sets empty arrays cleanly!
		AtnAotRegistrySupport.registerAotParserSource(reg, "non-blob-parser-source");
		assertTrue(AtnAotRegistrySupport.isAotParserRegistered(reg.aotState));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, "wrong-type", 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, reg.aotState, 0)); // triggers lines 155..156!
		// Already decoded -> second call hits arr != null branch!
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, reg.aotState, 0));
		assertNull(AtnAotRegistrySupport.getAotParserTable(reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getAotParserTable(reg.aotState, 99));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(reg.aotState, 99));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(reg.aotState, -1));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(reg.aotState, 99));

		// Test AtnOptRegistry.onClearDFA with seeded nonAscii sidecars & flat tables & evictor!
		ATN lAtn = newLexerAtn(2);
		AtnOptRegistry lReg = AtnOptRegistry.getOrCreate(lAtn);
		Object fakeSidecar = new Object();
		assertTrue(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lReg, 0, fakeSidecar));
		lReg.clearNonAsciiSidecar(0); // re-seeds to fakeSidecar!
		assertSame(fakeSidecar, lReg.getNonAsciiSidecar(0));
		lReg.onClearDFA();
		assertSame(fakeSidecar, lReg.getNonAsciiSidecar(0));

		// Minterm edge cache publish/get/clear with negative/OOB mode and stale anchor/epoch!
		DFA dfa0 = lAtn.modeToDFA[0];
		DFAState s0 = dfa0.addState(new DFAState(dfa0, new ATNConfigSet()));
		dfa0.s0.set(s0);
		LexerModeMinterms mm = LexerModeMinterms.fromAotBoundaries(new int[] { 128 });
		assertNull(lReg.publishMintermEdgeCache(-1, dfa0, s0, dfa0.getClearEpoch(), mm));
		assertNull(lReg.publishMintermEdgeCache(0, dfa0, s0, dfa0.getClearEpoch() + 9, mm)); // wrong epoch
		assertNull(lReg.publishMintermEdgeCache(0, dfa0, null, dfa0.getClearEpoch(), mm)); // wrong anchor
		LexerMintermEdgeCache ec = lReg.publishMintermEdgeCache(0, dfa0, s0, dfa0.getClearEpoch(), mm);
		assertNotNull(ec);
		assertSame(ec, lReg.publishMintermEdgeCache(0, dfa0, s0, dfa0.getClearEpoch(), mm)); // duplicate hit
		assertNull(lReg.getMintermEdgeCache(0, dfa0, null, dfa0.getClearEpoch())); // anchor mismatch
		assertNull(lReg.getMintermEdgeCache(0, dfa0, s0, dfa0.getClearEpoch() + 1)); // epoch mismatch
		assertNull(lReg.getMintermEdgeCache(-1, dfa0, s0, dfa0.getClearEpoch()));
		lReg.clearMintermEdgeCache(-1);
		lReg.clearMintermEdgeCache(99);
		lReg.clearMintermEdgeCache(0);
		lReg.clearMintermEdgeCache(0); // already null fast-path!

		// Dropped registry guards in AtnAotRegistrySupport.ensureAotParserDecoded & AtnOptRegistry
		AtnOptRegistry.drop(lAtn);
		AtnAotRegistrySupport.ensureAotParserDecoded(lReg); // dropped -> immediate return (line 163!)
		assertNull(lReg.publishMintermEdgeCache(0, dfa0, s0, dfa0.getClearEpoch(), mm));
	}

	@Test
	public void testDfaEvictorShadowBytesModeTouchAndSaturatingAdd() {
		// 1. Parser ATN with ShadowFullDFA attached + byte-budget DfaEvictor -> exercises line 596 (sh.estimateRetainedBytes)!
		ATN pAtn = newParserAtn(2);
		DFA d0 = pAtn.decisionToDFA[0];
		DFA d1 = pAtn.decisionToDFA[1];
		for (int i = 0; i < 6; i++) {
			BasicState bs = new BasicState(); pAtn.addState(bs);
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			d0.addState(new DFAState(d0, cs));
		}
		for (int i = 0; i < 4; i++) {
			BasicState bs = new BasicState(); pAtn.addState(bs);
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			d1.addState(new DFAState(d1, cs));
		}
		ShadowFullDFA sh0 = ShadowFullDFA.getOrCreate(pAtn, d0);
		assertNotNull(sh0);
		// Byte-budget only evictor (maxStates=0, maxBytes=128) -> triggers byteOver path + estimateParserDecisionBytes(sh != null) line 596!
		DfaEvictor byteEv = new DfaEvictor(0, 128L, new DfaEvictionPolicy(false, 0, 0.5f), 2, 0);
		assertTrue(byteEv.tryEvict(pAtn, null));
		assertTrue(byteEv.getEvictionRounds() >= 1L);

		// Byte-over backoff when minStates exceeds all decisions -> hits line 391 !stateOver branch!
		DfaEvictor backoffByteEv = new DfaEvictor(0, 1L, new DfaEvictionPolicy(false, 50, 0.5f), 2, 0);
		assertFalse(backoffByteEv.tryEvict(pAtn, null));

		// 2. Lexer evictor: run eviction round (bumps currentEvictGen to 1), then recordModeWarmTouch(0) hits line 245!
		ATN lAtn = newLexerAtn(2);
		for (int i = 0; i < 5; i++) {
			BasicState bs = new BasicState(); lAtn.addState(bs);
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			lAtn.modeToDFA[0].addState(new DFAState(lAtn.modeToDFA[0], cs));
		}
		DfaEvictor lexEv = new DfaEvictor(2, 0L, new DfaEvictionPolicy(false, 0, 0.5f), 0, 2);
		assertTrue(lexEv.tryEvict(lAtn, null));
		lexEv.recordModeWarmTouch(-1); // OOB guard
		lexEv.recordModeWarmTouch(99); // OOB guard
		lexEv.recordModeWarmTouch(0);  // currentEvictGen == 1 != tg[0] == 0 -> hits line 245 (tg[0] = 1)!
		lexEv.recordModeWarmTouch(0);  // tg[0] == g -> no-op check-before-write!

		// 3. DfaEvictor.configureMaxDfaStates / configureMaxDfaBytes: disable when optRegistry == null, enable, update, disable!
		ATN freshP = newParserAtn(1);
		DfaEvictor.configureMaxDfaStates(freshP, 0, DfaEvictionPolicy.DEFAULT); // no-op when optRegistry == null
		DfaEvictor.configureMaxDfaBytes(freshP, 0L, DfaEvictionPolicy.DEFAULT);
		DfaEvictor.configureMaxDfaStates(freshP, 50, DfaEvictionPolicy.DEFAULT);
		assertTrue(freshP.evictorActive);
		DfaEvictor.configureMaxDfaBytes(freshP, 4096L, DfaEvictionPolicy.DEFAULT);
		assertEquals(50, freshP.getOptRegistry().dfaEvictor.getMaxDfaStates());
		assertEquals(4096L, freshP.getOptRegistry().dfaEvictor.getMaxDfaBytes());
		DfaEvictor.configureMaxDfaStates(freshP, 0, DfaEvictionPolicy.DEFAULT);
		DfaEvictor.configureMaxDfaBytes(freshP, 0L, DfaEvictionPolicy.DEFAULT);
		assertFalse(freshP.evictorActive);

		// 4. saturatingAdd overflow clamp (line 642!)
		assertEquals(Long.MAX_VALUE, DfaEvictor.saturatingAdd(Long.MAX_VALUE - 5L, 100L));
		assertEquals(15L, DfaEvictor.saturatingAdd(10L, 5L));
	}

	@Test
	public void testLexerAtnSimulatorLazyLineResyncMintermDenseCapAndPredEdgeRetainedReach() {
		// 1. LexerATNSimulator lines 324, 1012, 1019, 1041 (all 4 lazyLineDirty resync sites!)
		ATN atn = newLexerAtn(1);
		SimpleLexer lex = new SimpleLexer(CharStreams.fromString("aaa"), atn);
		LexerATNSimulator sim = lex.getInterpreter();

		sim.lazyLineDirty = true;
		assertEquals(1, sim.getLine()); // hits line 1012!
		assertFalse(sim.lazyLineDirty);

		sim.lazyLineDirty = true;
		assertEquals(0, sim.getCharPositionInLine()); // hits line 1019!
		assertFalse(sim.lazyLineDirty);

		sim.lazyLineDirty = true;
		sim.setCharPositionInLine(2); // hits line 1041!
		assertFalse(sim.lazyLineDirty);
		assertEquals(2, sim.getCharPositionInLine());

		sim.lazyLineDirty = true;
		int tok = sim.match(lex._input, 0); // hits line 324!
		assertEquals(1, tok);
		assertFalse(sim.lazyLineDirty);

		// 2. LexerMintermEdgeCache line 175 (dense array cap MAX_DENSE_STATES = 1024) + hasAotLexer null branches (line 552)!
		assertFalse(LexerMintermEdgeCache.hasAotLexer(null));
		TokensStartState detachedTs = new TokensStartState();
		detachedTs.atn = null;
		assertFalse(LexerMintermEdgeCache.hasAotLexer(detachedTs));

		ATN denseAtn = newLexerAtn(1);
		DFA denseDfa = denseAtn.modeToDFA[0];
		DFAState ds0 = denseDfa.addState(new DFAState(denseDfa, new ATNConfigSet()));
		denseDfa.s0.set(ds0);
		LexerModeMinterms mm = LexerModeMinterms.fromAotBoundaries(new int[] { 128, 0x0200 });
		LexerMintermEdgeCache denseCache = denseAtn.getOptRegistry().publishMintermEdgeCache(
			0, denseDfa, ds0, denseDfa.getClearEpoch(), mm);
		assertNotNull(denseCache);
		// Register a DFAState with stateNumber = MAX_DENSE_STATES - 1 (1023) -> dense array growth clamps to MAX_DENSE_STATES (line 175!)
		BasicState highBs = new BasicState(); denseAtn.addState(highBs);
		ATNConfigSet highCfg = new ATNConfigSet();
		highCfg.add(ATNConfig.create(highBs, 1, PredictionContext.EMPTY_LOCAL));
		DFAState highState = denseDfa.addState(new DFAState(denseDfa, highCfg));
		highState.stateNumber = LexerMintermEdgeCache.MAX_DENSE_STATES - 1;
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, denseCache.putStatus(highState, 0x0100, ds0));
		assertSame(ds0, denseCache.get(highState, 0x0100));

		// 3. LexerPredEdgeTable lines 252 & 292 (obtainRetainedReach / releaseRetainedReach when pool slot is busy!)
		ATN predAtn = new ATN(ATNType.LEXER, 5);
		RuleStartState prs = new RuleStartState(); prs.ruleIndex = 0;
		RuleStopState pstop = new RuleStopState(); pstop.ruleIndex = 0;
		prs.stopState = pstop;
		BasicState pmid = new BasicState(); pmid.ruleIndex = 0;
		predAtn.addState(prs); predAtn.addState(pstop); predAtn.addState(pmid);
		predAtn.ruleToStartState = new RuleStartState[] { prs };
		predAtn.ruleToStopState = new RuleStopState[] { pstop };
		predAtn.ruleToTokenType = new int[] { 1 };
		atom(prs, pmid, 'a');
		pmid.addTransition(new PredicateTransition(pstop, 0, 0, false));
		TokensStartState pm0 = new TokensStartState(); pm0.atn = predAtn;
		predAtn.addState(pm0);
		predAtn.modeToStartState.add(pm0);
		predAtn.defineDecisionState(pm0);
		eps(pm0, prs);
		predAtn.modeToDFA = new DFA[] { new DFA(pm0, 0) };

		SimpleLexer predLex = new SimpleLexer(CharStreams.fromString("aa"), predAtn);
		LexerATNSimulator predSim = predLex.getInterpreter();
		DFA predDfa = predAtn.modeToDFA[0];
		ATNConfigSet startCfg = predSim.computeStartState(predLex._input, pm0);
		DFAState ps0 = predDfa.addState(new DFAState(predDfa, startCfg.clone(true)));
		predDfa.s0.set(ps0);
		// Re-enter resolveFast from inside sempred so the thread-local pooled OrderedATNConfigSet is ALREADY checked out,
		// deterministically forcing obtainRetainedReach / releaseRetainedReach (lines 252 & 292)!
		final boolean[] reentered = new boolean[] { false };
		final Lexer[] reentrantHolder = new Lexer[1];
		reentrantHolder[0] = new Lexer(CharStreams.fromString("aa")) {
			{
				setInterpreter(new LexerATNSimulator(this, predAtn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "Reent.g4"; }
			@Override public ATN getATN() { return predAtn; }
			@Override
			public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				if (!reentered[0]) {
					reentered[0] = true;
					LexerATNSimulator innerSim = getInterpreter();
					DFAState innerTarget = LexerPredEdgeTable.resolveFast(
						innerSim, CharStreams.fromString("a"), ps0, ps0, 'a');
					assertNotNull(innerTarget);
				}
				return true;
			}
		};
		DFAState outerTarget = LexerPredEdgeTable.resolveFast(
			reentrantHolder[0].getInterpreter(), CharStreams.fromString("a"), ps0, ps0, 'a');
		assertNotNull(outerTarget);
		assertTrue(reentered[0]);
	}

	@Test
	public void testConcurrentContextInternerDeterministicMultiThreadPinning() throws Exception {
		// Deterministic multi-thread interning across all shards + resize + empty-child fast-path pinning
		// (eliminates concurrent timing jitter on ConcurrentContextInterner).
		final ATN atn = newParserAtn(1);
		final ConcurrentContextInterner interner = ConcurrentContextInterner.initForATN(atn);
		// Calling initForATN a second time hits existing != null fast return (line 135/fast path).
		assertSame(interner, ConcurrentContextInterner.initForATN(atn));

		// Populate > 512 distinct 2-deep contexts across 4 threads synchronized by CountDownLatch
		// so shard growth, concurrent CAS winners, and getFromShard hits execute deterministically!
		final int nThreads = 4;
		final CountDownLatch ready = new CountDownLatch(nThreads);
		final CountDownLatch go = new CountDownLatch(1);
		final Throwable[] errors = new Throwable[nThreads];
		Thread[] threads = new Thread[nThreads];
		for (int ti = 0; ti < nThreads; ti++) {
			final int tid = ti;
			threads[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					ready.countDown();
					try {
						if (!go.await(15L, TimeUnit.SECONDS)) {
							throw new AssertionError("Timed out waiting for start latch");
						}
						for (int i = 1; i <= 250; i++) {
							// Shared keys across all 4 threads force CAS contention on identical keys
							// while growing shards past initial table capacity!
							PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i);
							PredictionContext p2 = new SingletonPredictionContext(p1, (i * 31) + 7);
							PredictionContext c1 = atn.getCachedContext(p2);
							assertNotNull(c1);
							// Also insert per-thread unique keys to guarantee shard table resizing!
							PredictionContext u2 = new SingletonPredictionContext(p1, 10000 + tid * 500 + i);
							PredictionContext c2 = atn.getCachedContext(u2);
							assertSame(c2, atn.getCachedContext(new SingletonPredictionContext(p1, 10000 + tid * 500 + i)));
						}
					}
					catch (Throwable ex) {
						errors[tid] = ex;
					}
				}
			});
			threads[ti].start();
		}
		assertTrue(ready.await(15L, TimeUnit.SECONDS));
		go.countDown();
		for (int ti = 0; ti < nThreads; ti++) {
			threads[ti].join(15000L);
			assertFalse("Worker " + ti + " hung", threads[ti].isAlive());
			if (errors[ti] != null) {
				throw new AssertionError("Worker " + ti + " failed", errors[ti]);
			}
		}
		assertTrue(interner.size() >= 1000);
	}
}
