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

	@Test
	public void testAtnAotRegistrySupportAndOptRegistryEdgeBranches() {
		// 1. AtnAotRegistrySupport L66 & L74: mode < 0 when arr != null
		ATN lAtn = newLexerAtn(3);
		AtnOptRegistry lReg = AtnOptRegistry.getOrCreate(lAtn);
		Object tokTbl = new Object();
		Object sc0 = new Object();
		assertSame(tokTbl, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lReg, 0, tokTbl, sc0));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(lReg.aotState, -1));
		assertSame(tokTbl, AtnAotRegistrySupport.getAotLexerTable(lReg.aotState, 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(lReg.aotState, -1));
		assertSame(sc0, AtnAotRegistrySupport.getAotNonAsciiSidecar(lReg.aotState, 0));

		// L255: mode >= cur.length when cur != null
		ATN oneModeAtn = newLexerAtn(1);
		AtnOptRegistry oneReg = AtnOptRegistry.getOrCreate(oneModeAtn);
		Object tbl0 = new Object();
		Object tbl2 = new Object();
		assertSame(tbl0, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(oneReg, 0, tbl0, null));
		assertSame(tbl2, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(oneReg, 2, tbl2, null));
		assertSame(tbl2, AtnAotRegistrySupport.getAotLexerTable(oneReg.aotState, 2));

		// L236: reg.atn.modeToDFA == null in publishAotNonAsciiSidecarLocked
		ATN nullDfaAtn = newLexerAtn(1);
		nullDfaAtn.modeToDFA = null;
		AtnOptRegistry nullDfaReg = AtnOptRegistry.getOrCreate(nullDfaAtn);
		assertTrue(AtnAotRegistrySupport.publishAotNonAsciiSidecar(nullDfaReg, 0, sc0));

		// L338: clearModeDfas with prevAotLexers[0] == null (t == null) and dfas[1] == null
		ATN clearAtn = newLexerAtn(3);
		AtnOptRegistry clearReg = AtnOptRegistry.getOrCreate(clearAtn);
		clearAtn.modeToDFA[1] = null;
		assertSame(tokTbl, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(clearReg, 1, tokTbl, null));
		assertSame(tokTbl, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(clearReg, 2, tokTbl, null));
		AtnAotRegistrySupport.resetKeywordModeDfas(clearReg);
		assertTrue(clearReg.dropped);

		// L158: getOrDecodeAotPrecedenceEntry when ensureAotParserDecoded returns early (stale reg -> arr == null)
		ATN pAtn = newParserAtn(2);
		AtnOptRegistry pReg = AtnOptRegistry.getOrCreate(pAtn);
		AtnAotRegistrySupport.registerAotParserSource(pReg, "dummy");
		pAtn.bumpStructuralEpoch();
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(pReg, pReg.aotState, 0));

		// L180: !reg.isCurrent() inside ensureAotParserDecoded AFTER decode() runs
		final ATN pAtn2 = newParserAtn(2);
		AtnOptRegistry pReg2 = AtnOptRegistry.getOrCreate(pAtn2);
		StaticParserDfaSupport.BlobSource epochBumper = new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) {
				pAtn2.bumpStructuralEpoch();
				return "AAAA";
			}
		};
		AtnAotRegistrySupport.registerAotParserSource(pReg2, epochBumper);
		AtnAotRegistrySupport.ensureAotParserDecoded(pReg2);
		assertNull(((AtnAotRegistrySupport.AotState) pReg2.aotState).aotParserTables);

		// L217: seedFlatTablesFromAot with next[i] == null && aot[i] == null
		FlatParserDfaTable ft0 = new FlatParserDfaTable(
			new byte[] { 0, 1, 1 }, new short[] { 1, 1, 1 }, new short[4], 1, 1, 2, false, false);
		FlatParserDfaTable[] seeded = AtnAotRegistrySupport.seedFlatTablesFromAot(
			new FlatParserDfaTable[] { ft0, null }, new FlatParserDfaTable[] { ft0, null });
		assertSame(ft0, seeded[0]);
		assertNull(seeded[1]);

		// 2. AtnOptRegistry L545, L599, L643, L667, L677
		ATN regAtn = newParserAtn(2);
		AtnOptRegistry reg = AtnOptRegistry.getOrCreate(regAtn);
		MultiHopContextGuard.FlatGuardSet g1 = new MultiHopContextGuard.FlatGuardSet(
			ft0, new MultiHopContextGuard[0], new int[0]);
		// L545: curG != null && 0 < curG.length && curG[0] == null
		reg.publishFlatTableWithGuards(0, ft0, null);
		reg.publishFlatTableWithGuards(1, ft0, g1);
		reg.compareAndClearFlatTable(0, ft0);
		assertNull(reg.getFlatParserDfa(0));
		assertSame(g1, reg.getFlatParserGuardSet(1));

		// L599: clearNonAsciiSidecar with seed == null && mode >= cur.length
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		reg.clearNonAsciiSidecar(5);
		assertSame(sc0, reg.getNonAsciiSidecar(0));

		// L643 & L667: clearFlatParserDfa / clearAndReseedFlatTableLocked when flatTables==null, flatParserGuards==null, aotState!=null
		ATN aotOnlyAtn = newParserAtn(2);
		AtnOptRegistry aotOnlyReg = AtnOptRegistry.getOrCreate(aotOnlyAtn);
		AtnAotRegistrySupport.registerAotLexerSource(aotOnlyReg, new Object());
		assertNull(aotOnlyReg.flatTables);
		assertNull(aotOnlyReg.flatParserGuards);
		assertNotNull(aotOnlyReg.aotState);
		aotOnlyReg.clearFlatParserDfa(0);
		assertNull(aotOnlyReg.getFlatParserDfa(0));
		// Also publish a non-null table while aotState != null so clearAndReseedFlatTableLocked enters with stObj != null (L667!)
		aotOnlyReg.publishFlatTable(0, ft0);
		aotOnlyReg.clearFlatParserDfa(0);
		assertNull(aotOnlyReg.getFlatParserDfa(0));

		// L677: setDfaEvictor when dropped == true
		AtnOptRegistry.drop(aotOnlyAtn);
		aotOnlyReg.setDfaEvictor(new DfaEvictor(10, 0L, DfaEvictionPolicy.DEFAULT, 2, 0));
		assertNull(aotOnlyReg.dfaEvictor);
	}

	@Test
	public void testLexerPredEdgeTableAndLexerSimulatorRemainingBranches() {
		// Build a predicated lexer ATN with 9 chained predicates for > MAX_PRED_DEPTH (8) recordAbort tests
		ATN predAtn = new ATN(ATNType.LEXER, 5);
		RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		rs.stopState = stop;
		predAtn.addState(rs); predAtn.addState(stop);
		predAtn.ruleToStartState = new RuleStartState[] { rs };
		predAtn.ruleToStopState = new RuleStopState[] { stop };
		predAtn.ruleToTokenType = new int[] { 1 };
		ATNState cur = rs;
		for (int i = 0; i < 9; i++) {
			BasicState next = new BasicState(); next.ruleIndex = 0; predAtn.addState(next);
			cur.addTransition(new PredicateTransition(next, 0, i, false));
			cur = next;
		}
		atom(cur, stop, 'a');
		TokensStartState m0 = new TokensStartState(); m0.atn = predAtn;
		predAtn.addState(m0);
		predAtn.modeToStartState.add(m0);
		predAtn.defineDecisionState(m0);
		eps(m0, rs);
		predAtn.modeToDFA = new DFA[] { new DFA(m0, 0) };

		SimpleLexer lex = new SimpleLexer(CharStreams.fromString("aa"), predAtn);
		LexerATNSimulator sim = lex.getInterpreter();
		DFA dfa = predAtn.modeToDFA[0];
		int epoch = dfa.getClearEpoch();

		// 1. LexerPredEdgeTable L341 (table != null && predStartRoot == null) & L403 (pt.recordAbort == true: 9 preds > 8!)
		LexerPredEdgeTable startTable = predAtn.getOrCreateLexerPredEdgeTable(0, null, epoch);
		assertNull(startTable.predStartRoot);
		DFAState startRes = LexerPredEdgeTable.resolveFastStartState(sim, CharStreams.fromString("a"), 0);
		assertNotNull(startRes);
		assertNull("9-pred start closure sets recordAbort and skips putStart", startTable.predStartRoot);

		// 2. LexerPredEdgeTable L363 (replayed >= MAX_PRED_DEPTH = 8 in resolveFastStartState)
		LexerPredEdgeTable.PredNode deepStart = new LexerPredEdgeTable.PredNode(0, 0);
		LexerPredEdgeTable.PredNode node = deepStart;
		for (int i = 1; i <= 9; i++) {
			LexerPredEdgeTable.PredNode child = new LexerPredEdgeTable.PredNode(0, i);
			node.onTrue = child;
			node = child;
		}
		startTable.predStartRoot = deepStart;
		assertNotNull(LexerPredEdgeTable.resolveFastStartState(sim, CharStreams.fromString("a"), 0));

		// 3. LexerPredEdgeTable L403 (pt.step == 0 with suppressEdge == true in resolveFastStartState)
		//    and L273 (pt.step == 0 with suppressEdge == true in resolveFast)
		dfa.clear();
		LexerATNSimulator zeroStepSim = new LexerATNSimulator(lex, predAtn) {
			@Override
			protected ATNConfigSet computeStartState(CharStream input, ATNState p) {
				ATNConfigSet cs = new OrderedATNConfigSet();
				cs.add(ATNConfig.create(p, 1, PredictionContext.EMPTY_FULL));
				cs.markExplicitSemanticContext();
				return cs;
			}
			@Override
			protected void getReachableConfigSet(CharStream input, ATNConfigSet closure, ATNConfigSet reach, int t) {
				reach.add(ATNConfig.create(predAtn.ruleToStopState[0], 1, PredictionContext.EMPTY_FULL));
				reach.markExplicitSemanticContext();
			}
		};
		DFAState zs0 = LexerPredEdgeTable.resolveFastStartState(zeroStepSim, CharStreams.fromString("a"), 0);
		assertNotNull(zs0);
		dfa.s0.set(zs0);
		assertNotNull(LexerPredEdgeTable.resolveFast(zeroStepSim, CharStreams.fromString("a"), zs0, zs0, 'a'));

		// 4. LexerPredEdgeTable L162 (s.stateNumber == Integer.MAX_VALUE) & L210 (replayed >= MAX_PRED_DEPTH = 8 in resolveFast)
		DFAState maxNumState = new DFAState(dfa, new OrderedATNConfigSet().clone(true));
		maxNumState.stateNumber = Integer.MAX_VALUE;
		assertSame(ATNSimulator.ERROR, LexerPredEdgeTable.resolveFast(sim, CharStreams.fromString("a"), zs0, maxNumState, 'a'));

		int epoch2 = dfa.getClearEpoch();
		LexerPredEdgeTable edgeTable = predAtn.getOrCreateLexerPredEdgeTable(0, zs0, epoch2);
		LexerPredEdgeTable.PredNode deepEdge = new LexerPredEdgeTable.PredNode(0, 0);
		node = deepEdge;
		for (int i = 1; i <= 9; i++) {
			LexerPredEdgeTable.PredNode child = new LexerPredEdgeTable.PredNode(0, i);
			node.onTrue = child;
			node = child;
		}
		edgeTable.put(zs0.stateNumber, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { false }, 1, ATNSimulator.ERROR);
		// Install 10-node chain directly in byState row so resolveFast loop exceeds MAX_PRED_DEPTH (8) -> L210!
		@SuppressWarnings("unchecked")
		java.util.concurrent.atomic.AtomicReferenceArray<LexerPredEdgeTable.PredNode>[] rows =
			(java.util.concurrent.atomic.AtomicReferenceArray<LexerPredEdgeTable.PredNode>[]) ReflectTestSupport.getField(edgeTable, "byState");
		rows[zs0.stateNumber].set('a', deepEdge);
		assertNotNull(LexerPredEdgeTable.resolveFast(sim, CharStreams.fromString("a"), zs0, zs0, 'a'));

		// 5. LexerATNSimulator L439 (mintermCache == null on non-ASCII char in execATN when dfa.s0 != ds0),
		//    L663 (fixed == lexerActionExecutor on non-position-dependent LexerSkipAction before char match),
		//    L727 (root && closureBusy != null && closureBusy.isEmpty()),
		//    L768 (currentAltReachedAcceptState && config.hasPassedThroughNonGreedyDecision()),
		//    L937 (addDFAEdge with read-only ATNConfigSet).
		ATN lexAtn = new ATN(ATNType.LEXER, 5);
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		RuleStopState ls0 = new RuleStopState(); ls0.ruleIndex = 0;
		lr0.stopState = ls0;
		BasicState actMid = new BasicState(); actMid.ruleIndex = 0;
		lexAtn.addState(lr0); lexAtn.addState(ls0); lexAtn.addState(actMid);
		// Rule 1: non-greedy star loop (.*?) 'b' to exercise L768!
		RuleStartState lr1 = new RuleStartState(); lr1.ruleIndex = 1;
		RuleStopState ls1 = new RuleStopState(); ls1.ruleIndex = 1;
		lr1.stopState = ls1;
		StarLoopEntryState ngLoop = new StarLoopEntryState(); ngLoop.ruleIndex = 1; ngLoop.nonGreedy = true;
		StarBlockStartState ngBlk = new StarBlockStartState(); ngBlk.ruleIndex = 1;
		BlockEndState ngEnd = new BlockEndState(); ngEnd.ruleIndex = 1;
		ngBlk.endState = ngEnd; ngEnd.startState = ngBlk;
		StarLoopbackState ngBack = new StarLoopbackState(); ngBack.ruleIndex = 1;
		LoopEndState ngLoopEnd = new LoopEndState(); ngLoopEnd.ruleIndex = 1;
		ngLoop.loopBackState = ngBack; ngLoopEnd.loopBackState = ngBack;
		BasicState ngBody = new BasicState(); ngBody.ruleIndex = 1;
		for (ATNState st : new ATNState[] { lr1, ls1, ngLoop, ngBlk, ngEnd, ngBack, ngLoopEnd, ngBody }) {
			lexAtn.addState(st);
		}
		lexAtn.defineDecisionState(ngLoop);
		lexAtn.defineDecisionState(ngBlk);
		lexAtn.ruleToStartState = new RuleStartState[] { lr0, lr1 };
		lexAtn.ruleToStopState = new RuleStopState[] { ls0, ls1 };
		lexAtn.ruleToTokenType = new int[] { 1, 2 };
		lexAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		// Rule 0: non-position-dependent ActionTransition(LexerSkipAction) BEFORE atom('a') -> L663 fixed == exec!
		lr0.addTransition(new ActionTransition(actMid, 0, 0, false));
		atom(actMid, ls0, 'a');
		// Rule 1: non-greedy loop exiting to ls1 immediately (accept!), PLUS looping branch to ngBody -> atom('b')!
		eps(lr1, ngLoop);
		eps(ngLoop, ngLoopEnd);
		eps(ngLoopEnd, ls1);
		eps(ngLoop, ngBlk);
		eps(ngBlk, ngBody);
		atom(ngBody, ngEnd, 'b');
		eps(ngEnd, ngBack);
		eps(ngBack, ngLoop);
		// Deep epsilon chain on Rule 0 to allocate closureBusy (> CLOSURE_BUSY_DEPTH = 64)
		BasicState chainHead = new BasicState(); chainHead.ruleIndex = 0; lexAtn.addState(chainHead);
		ATNState chainCur = chainHead;
		for (int i = 0; i < 72; i++) {
			BasicState nxt = new BasicState(); nxt.ruleIndex = 0; lexAtn.addState(nxt);
			eps(chainCur, nxt);
			chainCur = nxt;
		}
		eps(chainCur, ls0);

		TokensStartState lts = new TokensStartState(); lts.atn = lexAtn;
		lexAtn.addState(lts);
		lexAtn.modeToStartState.add(lts);
		lexAtn.defineDecisionState(lts);
		eps(lts, lr0);
		eps(lts, lr1);
		lexAtn.modeToDFA = new DFA[] { new DFA(lts, 0) };

		SimpleLexer lex2 = new SimpleLexer(CharStreams.fromString("a"), lexAtn);
		LexerATNSimulator sim2 = lex2.getInterpreter();
		// Match 'a' (hits L663 fixed == lexerActionExecutor on LexerSkipAction!)
		assertEquals(1, sim2.match(CharStreams.fromString("a"), 0));

		// L439: execATN on non-ASCII char '\u0100' when dfa.s0 is null (ds0 != dfa.s0 -> mintermCache == null!)
		DFAState detachedStart = lexAtn.modeToDFA[0].s0.get();
		lexAtn.modeToDFA[0].s0.set(null);
		assertEquals(2, sim2.execATN(CharStreams.fromString("\u0100"), detachedStart));

		// L727: allocate closureBusy via 40-deep epsilon chain, then run TWO shallow root closures:
		// 1st shallow closure clears non-empty closureBusy; 2nd sees closureBusy != null && closureBusy.isEmpty()!
		ATNConfigSet tmpSet = new OrderedATNConfigSet();
		sim2.closure(CharStreams.fromString("a"), ATNConfig.create(chainHead, 1, PredictionContext.EMPTY_FULL), tmpSet, false, false, false);
		tmpSet.clear();
		sim2.closure(CharStreams.fromString("a"), ATNConfig.create(actMid, 1, PredictionContext.EMPTY_FULL), tmpSet, false, false, false);
		tmpSet.clear();
		sim2.closure(CharStreams.fromString("a"), ATNConfig.create(actMid, 1, PredictionContext.EMPTY_FULL), tmpSet, false, false, false);
		assertFalse(tmpSet.isEmpty());

		// L768: closure of non-greedy rule 1 reaches ls1 (currentAltReachedAcceptState = true), then visits ngBody with passedThroughNonGreedy!
		ATNConfigSet ngSet = new OrderedATNConfigSet();
		assertTrue(sim2.closure(CharStreams.fromString("b"), ATNConfig.create(lr1, 2, PredictionContext.EMPTY_FULL), ngSet, false, false, false));

		// L937: addDFAEdge with already read-only ATNConfigSet!
		ATNConfigSet roSet = new OrderedATNConfigSet();
		roSet.add(ATNConfig.create(ls0, 1, PredictionContext.EMPTY_FULL));
		assertNotNull(sim2.addDFAEdge(detachedStart, 'x', roSet.clone(true)));

		// 6. LexerAcyclicRuleAnalyzer L54 & L60 (stale structuralEpoch cache miss) & L240 (DFS stack growth > 64)!
		boolean[] ac1 = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(lexAtn);
		assertNotNull(ac1);
		lexAtn.bumpStructuralEpoch();
		boolean[] ac2 = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(lexAtn);
		assertNotNull(ac2);
		assertEquals(ac1.length, ac2.length);
	}
}
