/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.StaticLexerDfaSupport;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive branch, dense/sparse lookup, self-loop scanner, and AOT/sidecar
 * bridge coverage suite for {@link LexerMintermEdgeCache}.
 */
public class TestCovAtnLexerMintermEdgeCache {

	private static ATN buildUnicodeLexerAtn(int numModes) {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(8);
		for (int m = 0; m < numModes; m++) {
			TokensStartState ts = b.mode("M" + m);
			RuleStartState r = b.lexerRule(m, m + 1);
			ATNTestHelpers.eps(ts, r);
			ATNTestHelpers.range(r, r.stopState, '\u00A0', '\u00FF');
		}
		ATN atn = b.build();
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		return atn;
	}

	private static DFAState addStateWithNumber(DFA dfa, int id) {
		ATNConfigSet cfgs = new ATNConfigSet();
		BasicState bs = new BasicState();
		bs.stateNumber = id + 500;
		cfgs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cfgs.clone(true));
		s.stateNumber = id;
		dfa.states.put(s, s);
		return s;
	}

	private static LexerModeMinterms buildLargeMinterms(int count) {
		// Create count strictly-ascending boundaries starting at 128 so bmpPagesByte == null when count > 256
		int[] bounds = new int[count];
		bounds[0] = 128;
		for (int i = 1; i < count; i++) {
			bounds[i] = 128 + i * 2;
		}
		// Build a lexer ATN with range transitions matching those boundaries
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(2);
		TokensStartState ts = b.mode("BIG");
		RuleStartState r = b.lexerRule(0, 1);
		ATNTestHelpers.eps(ts, r);
		for (int i = 0; i < count; i++) {
			BasicState mid = b.basic(0);
			ATNTestHelpers.eps(r, mid);
			ATNTestHelpers.atom(mid, r.stopState, bounds[i]);
		}
		ATN atn = b.build();
		LexerModeMinterms mt = LexerModeMintermsBuilder.build(atn, 0);
		assertNotNull(mt);
		return mt;
	}

	@Test
	public void testGetPutDenseAndSparseAndSelfLoopScanners() {
		ATN atn = buildUnicodeLexerAtn(2);
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = addStateWithNumber(dfa, 0);
		DFAState s1 = addStateWithNumber(dfa, 1);
		DFAState s20 = addStateWithNumber(dfa, 20);
		DFAState s1023 = addStateWithNumber(dfa, 1023); // forces newLen cap at MAX_DENSE_STATES (1024)
		DFAState sSparse = addStateWithNumber(dfa, 1024); // >= MAX_DENSE_STATES -> sparse map!
		DFAState sUnreg = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		sUnreg.stateNumber = 5;
		DFAState sNeg = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		sNeg.stateNumber = -1;
		DFAState sMax = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		sMax.stateNumber = Integer.MAX_VALUE;
		dfa.s0.set(s0);

		LexerModeMinterms mt = LexerModeMintermsBuilder.build(atn, 0);
		assertNotNull(mt);
		LexerMintermEdgeCache cache = new LexerMintermEdgeCache(mt, dfa, s0, dfa.getClearEpoch());
		assertFalse(cache.hasMaterializedNonAsciiEdges());
		assertTrue(cache.getMintermCount() >= 2);

		// Empty cache reads (fast BMP + getSlow + getByMinterm)
		assertNull(cache.get(s0, 0xA0));
		assertNull(cache.get(sNeg, 0xA0));
		assertNull(cache.get(sMax, 0xA0));
		assertNull(cache.get(s0, 127));
		assertNull(cache.get(s0, Character.MAX_CODE_POINT + 1));
		assertNull(cache.get(s0, 0x1F600)); // SMP via getSlow
		assertNull(cache.get(sSparse, 0xA0)); // sparse == null
		assertNull(cache.getByMinterm(sNeg, 0));
		assertNull(cache.getByMinterm(sMax, 0));
		assertNull(cache.getByMinterm(s0, -1));
		assertNull(cache.getByMinterm(s0, cache.getMintermCount()));
		assertNull(cache.getByMinterm(s0, 0));
		assertNull(cache.getByMinterm(sSparse, 0));

		// putStatus rejection paths
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(sNeg, 0xA0, s1));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(sMax, 0xA0, s1));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(s0, 127, s1));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(s0, Character.MAX_CODE_POINT + 1, s1));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(sUnreg, 0xA0, s1)); // not in dfa.states

		// Dense puts: insert, duplicate (PUT_EXISTING), overwrite (PUT_EXISTING), row growth to 20 and 1023
		assertTrue(cache.put(s0, 0xA0, s0));
		assertTrue(cache.hasMaterializedNonAsciiEdges());
		assertEquals(LexerMintermEdgeCache.PUT_EXISTING, cache.putStatus(s0, 0xA0, s0));
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(s0, 0x1F600, s0)); // SMP on dense row
		assertEquals(LexerMintermEdgeCache.PUT_EXISTING, cache.putStatus(s0, 0x1F600, s1)); // overwrite existing slot
		assertSame(s0, cache.get(s0, 0xA0));
		assertSame(s1, cache.get(s0, 0x1F600));
		assertSame(s0, cache.getByMinterm(s0, cache.mintermOfBmp(0xA0)));
		assertEquals(mt.mintermOf(0x1F600), cache.mintermOfBmp(0x1F600));

		// Row growth & owner collision check (different DFAState instance sharing stateNumber 0)
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(s20, 0xA0, s1));
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(s1023, 0xA0, s1));
		assertSame(s1, cache.get(s1023, 0xA0));
		DFAState s0Clone = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		s0Clone.stateNumber = 0;
		assertNull(cache.get(s0Clone, 0xA0));
		assertNull(cache.get(s0Clone, 0x1F600));
		assertNull(cache.getByMinterm(s0Clone, 0));
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(s0Clone, 0xA0, s1));

		// Sparse put & lookup (sn == 1024 >= MAX_DENSE_STATES)
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(sSparse, 0xA0, s1));
		assertSame(s1, cache.get(sSparse, 0xA0));
		assertSame(s1, cache.getByMinterm(sSparse, cache.mintermOfBmp(0xA0)));

		// Self-loop scanners: BMP String, Latin-1 byte[], char[], int[] (with ASCII stop, non-self-loop stop, EOF, SMP, bad cp, collision)
		assertEquals(2, cache.scanBmpSelfLoop("\u00A0\u00A1a", 0, 3, s0));
		assertEquals(2, cache.scanBmpSelfLoop("\u00A0\u00A1\u0100", 0, 3, s0));
		assertEquals(2, cache.scanBmpSelfLoop("\u00A0\u00A1", 0, 2, s0));
		assertEquals(0, cache.scanBmpSelfLoop("\u00A0", 0, 1, s0Clone)); // owner mismatch
		assertEquals(0, cache.scanBmpSelfLoop("\u00A0", 0, 1, sNeg));    // sn < 0

		byte[] lat = new byte[] { (byte) 0xA0, (byte) 0xA1, (byte) 'a' };
		assertEquals(2, cache.scanBytesSelfLoop(lat, 0, lat.length, s0));
		assertEquals(2, cache.scanBytesSelfLoop(new byte[] { (byte) 0xA0, (byte) 0xA1 }, 0, 2, s0));
		assertEquals(0, cache.scanBytesSelfLoop(lat, 0, lat.length, s0Clone));
		assertEquals(0, cache.scanBytesSelfLoop(lat, 0, lat.length, s1)); // row == null

		char[] chs = "\u00A0\u00A1\u0100".toCharArray();
		assertEquals(2, cache.scanCharsSelfLoop(chs, 0, chs.length, s0));
		assertEquals(2, cache.scanCharsSelfLoop("\u00A0\u00A1a".toCharArray(), 0, 3, s0));
		assertEquals(2, cache.scanCharsSelfLoop("\u00A0\u00A1".toCharArray(), 0, 2, s0));
		assertEquals(0, cache.scanCharsSelfLoop(chs, 0, chs.length, s0Clone));

		// Build 3-class minterms: [128..0x9F] (other), [0xA0..0xFF] (rule 0), [0x100..0x10FFFF] (other) -> add a rule for SMP 0x1F600!
		// In buildUnicodeLexerAtn, 0x0100 and 0x1F600 share the same minterm; use 0x0080 vs 0x00A0 for distinct classes,
		// and test SMP self-loop separately with 0x1F600 mapped to s0.
		assertEquals(1, cache.scanIntsSelfLoop(new int[] { 0xA0, 0x0080 }, 0, 2, s0)); // 0x0080 != s0!
		assertEquals(LexerMintermEdgeCache.PUT_EXISTING, cache.putStatus(s0, 0x1F600, s0));
		int[] cps = new int[] { 0xA0, 0x1F600, 'a' };
		assertEquals(2, cache.scanIntsSelfLoop(cps, 0, cps.length, s0));
		assertEquals(1, cache.scanIntsSelfLoop(new int[] { 0xA0, Character.MAX_CODE_POINT + 1 }, 0, 2, s0));
		assertEquals(2, cache.scanIntsSelfLoop(new int[] { 0xA0, 0x1F600 }, 0, 2, s0)); // hits limit
		assertEquals(0, cache.scanIntsSelfLoop(cps, 0, cps.length, s0Clone));

		// Large minterms (> 256 so bmpPagesByte == null, <= 512 so still dense!)
		LexerModeMinterms bigMt = buildLargeMinterms(270);
		assertTrue(bigMt.mintermCount > 256 && bigMt.mintermCount <= LexerMintermEdgeCache.MAX_DENSE_MINTERMS);
		LexerMintermEdgeCache bigCache = new LexerMintermEdgeCache(bigMt, dfa, s0, dfa.getClearEpoch());
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, bigCache.putStatus(s0, 128, s0));
		assertSame(s0, bigCache.get(s0, 128)); // goes through getSlow because bmpPagesByte == null!
		assertEquals(bigMt.mintermOf(128), bigCache.mintermOfBmp(128));
		assertEquals(0, bigCache.scanBmpSelfLoop("\u0080", 0, 1, s0));   // bmpPagesByte == null
		assertEquals(0, bigCache.scanBytesSelfLoop(new byte[] { (byte) 0x80 }, 0, 1, s0));
		assertEquals(0, bigCache.scanCharsSelfLoop("\u0080".toCharArray(), 0, 1, s0));
		assertEquals(1, bigCache.scanIntsSelfLoop(new int[] { 128, 130 }, 0, 2, s0));

		// Stale dfaS0 and stale clearEpoch reject putStatus
		dfa.s0.set(s1);
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(s0, 0xA0, s1));
		dfa.s0.set(s0);
		dfa.clear();
		assertEquals(LexerMintermEdgeCache.PUT_FAILED, cache.putStatus(s0, 0xA0, s1));
	}

	@Test
	public void testGetForRunnerResolveModeAndAllBridgeGuards() {
		ATN atn = buildUnicodeLexerAtn(2);
		DFA dfa0 = atn.modeToDFA[0];
		DFA dfa1 = atn.modeToDFA[1];
		DFAState s0 = addStateWithNumber(dfa0, 0);
		dfa0.s0.set(s0);

		// getForRunner: non-fast sim subclass, bad mode, null modeToDFA[mode], static start mismatch, valid
		LexerATNSimulator fastSim = new LexerATNSimulator(atn);
		LexerATNSimulator customSim = new LexerATNSimulator(atn) {
			@Override
			protected DFAState getExistingTargetState(DFAState s, int t) {
				return super.getExistingTargetState(s, t);
			}
		};
		assertFalse(customSim.isFastDFAEligible());
		assertNull(LexerMintermEdgeCache.getForRunner(customSim, 0, s0));
		assertNull(LexerMintermEdgeCache.getForRunner(fastSim, -1, s0));
		assertNull(LexerMintermEdgeCache.getForRunner(fastSim, 99, s0));
		DFA saved1 = atn.modeToDFA[1];
		atn.modeToDFA[1] = null;
		assertNull(LexerMintermEdgeCache.getForRunner(fastSim, 1, s0));
		atn.modeToDFA[1] = saved1;
		// Static start mismatch vs match
		DFAState staticStart = new DFAState(dfa0.getEmptyEdgeMap(), dfa0.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
		staticStart.markStaticLexerStart();
		assertNull(LexerMintermEdgeCache.getForRunner(fastSim, 0, staticStart));
		LexerMintermEdgeCache runnerCache = LexerMintermEdgeCache.getForRunner(fastSim, 0, s0);
		assertNotNull(runnerCache);
		assertSame(runnerCache, LexerMintermEdgeCache.getForFlatBuild(dfa0, s0, dfa0.getClearEpoch()));

		// isBmpNonAsciiSelfLoop delegation
		assertFalse(LexerMintermEdgeCache.isBmpNonAsciiSelfLoop(dfa0, s0));

		// resolveMode: non-TokensStartState, null atn, parser ATN, hint miss -> linear scan, unregistered TokensStartState
		ATN pAtn = ATNTestHelpers.AtnBuilder.parser(4).build();
		BasicState parserBasic = new BasicState();
		parserBasic.atn = pAtn;
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(new DFA(parserBasic, 0)));
		TokensStartState detachedTs = new TokensStartState();
		detachedTs.atn = atn;
		DFA detachedDfa = new DFA(detachedTs, 0);
		detachedTs.atn = null;
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(detachedDfa));
		TokensStartState parserTs = new TokensStartState();
		parserTs.atn = pAtn;
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(new DFA(parserTs, 0)));
		assertEquals(1, LexerMintermEdgeCache.resolveMode(new DFA(atn.modeToStartState.get(1), 0))); // wrong hint -> linear scan!
		assertEquals(1, LexerMintermEdgeCache.resolveMode(new DFA(atn.modeToStartState.get(1), -1))); // negative hint -> linear scan!
		TokensStartState unregTs = new TokensStartState();
		unregTs.atn = atn;
		DFA unregDfa = new DFA(unregTs, 0);
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(unregDfa));
		assertNull(LexerMintermEdgeCache.getForFlatBuild(unregDfa, s0, 0));

		// Sidecar and AOT bridges with null/invalid/no-registry arguments
		ATN freshAtn = buildUnicodeLexerAtn(1);
		DFA freshDfa = freshAtn.modeToDFA[0];
		assertNull(LexerMintermEdgeCache.getForFlatBuild(freshDfa, s0, 0)); // optRegistry == null
		assertNull(LexerMintermEdgeCache.getNonAsciiSidecar(freshDfa));
		assertNull(LexerMintermEdgeCache.getNonAsciiSidecar(unregDfa));
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(freshDfa, "spoofed-sidecar"));
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(unregDfa, null));
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(freshDfa, null)); // reg == null
		LexerMintermEdgeCache.compareAndClearNonAsciiSidecar(unregDfa, new Object());
		LexerMintermEdgeCache.compareAndClearNonAsciiSidecar(freshDfa, new Object()); // reg == null
		LexerMintermEdgeCache.clearNonAsciiSidecar(unregDfa);
		LexerMintermEdgeCache.clearNonAsciiSidecar(freshDfa); // reg == null

		// AOT lexer source / table / sidecar bridges
		LexerMintermEdgeCache.registerAotLexerSource(null, new Object());
		LexerMintermEdgeCache.registerAotLexerSource(pAtn, new Object());
		LexerMintermEdgeCache.registerAotLexerSource(freshAtn, "not-blob-source");
		assertFalse(LexerMintermEdgeCache.hasAotLexer(null));
		assertFalse(LexerMintermEdgeCache.hasAotLexer(detachedTs));
		assertFalse(LexerMintermEdgeCache.hasAotLexer(freshAtn.modeToStartState.get(0)));
		assertNull(LexerMintermEdgeCache.getAotLexerSource(freshDfa));
		assertNull(LexerMintermEdgeCache.getAotLexerSource(detachedDfa));
		assertNull(LexerMintermEdgeCache.getAotLexerTable(unregDfa));
		assertNull(LexerMintermEdgeCache.getAotLexerTable(freshDfa));
		assertNull(LexerMintermEdgeCache.publishAotLexerTable(null, 0, null));
		assertNull(LexerMintermEdgeCache.publishAotLexerTable(freshDfa, 0, "spoofed-table"));
		assertNull(LexerMintermEdgeCache.publishAotLexerTable(freshDfa, 0, null)); // reg == null
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(freshDfa, 0, "spoofed-sidecar"));
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(null, 0, null));
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(freshDfa, 0, null)); // reg == null
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(null, 0, null, null));
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(freshDfa, 0, null, "spoofed-sidecar"));
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(freshDfa, 0, "spoofed-table", null));
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(freshDfa, 0, null, null)); // reg == null

		// Register real BlobSource and test positive paths
		StaticLexerDfaSupport.BlobSource src = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		};
		LexerMintermEdgeCache.registerAotLexerSource(freshAtn, src);
		assertTrue(LexerMintermEdgeCache.hasAotLexer(freshAtn.modeToStartState.get(0)));
		assertSame(src, LexerMintermEdgeCache.getAotLexerSource(freshDfa));
		Object absent = LexerMintermEdgeCache.publishAotLexerTable(freshDfa, 0, null);
		assertTrue(LexerMintermEdgeCache.isNoAotLexerTable(absent));
		assertFalse(LexerMintermEdgeCache.isNoAotLexerTable(new Object()));
		assertSame(absent, LexerMintermEdgeCache.getAotLexerTable(freshDfa));
		assertTrue(LexerMintermEdgeCache.publishAotNonAsciiSidecar(freshDfa, 0, null));
		assertSame(absent, LexerMintermEdgeCache.publishAotLexerTableAndSidecar(freshDfa, 0, null, null));
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(freshDfa, null));
		LexerMintermEdgeCache.compareAndClearNonAsciiSidecar(freshDfa, new Object());
		LexerMintermEdgeCache.clearNonAsciiSidecar(freshDfa);

		// createAotMintermCache validation
		int[][] badBounds = {
			null,
			new int[0],
			new int[257],
			new int[] { 129 },
			new int[] { 128, 128 },
			new int[] { 128, 200, 150 },
			new int[] { 128, Character.MAX_CODE_POINT + 1 }
		};
		for (int i = 0; i < badBounds.length; i++) {
			try {
				LexerMintermEdgeCache.createAotMintermCache(freshDfa, badBounds[i]);
				fail("Expected IllegalArgumentException for badBounds[" + i + "]");
			}
			catch (IllegalArgumentException expected) {
				assertNotNull(expected.getMessage());
			}
		}
		try {
			LexerMintermEdgeCache.createAotMintermCache(null, new int[] { 128 });
			fail("Expected IllegalArgumentException for null dfa");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("dfa"));
		}
		LexerMintermEdgeCache aotMt = LexerMintermEdgeCache.createAotMintermCache(freshDfa, new int[] { 128, 256, 0x10000 });
		assertEquals(3, aotMt.getMintermCount());
		assertEquals(0, aotMt.mintermOfBmp(128));
		assertEquals(1, aotMt.mintermOfBmp(256));
		assertEquals(2, aotMt.mintermOfBmp(0x10000));
	}

	@Test(timeout = 15000)
	public void testMintermsOverflowTrailingSegmentKeywordRuleSimLimitsAndGetSlow() throws Exception {
		// 1. LexerModeMintermsBuilder L81-82: hit cls == MAX_MINTERMS (65535) EXACTLY on trailing segment [0x20000..MAX_CODE_POINT]!
		//    Classes 0..2 are {}, {LF}, {CR}; 16 binary-encoded SetTransitions over [0x1001..0x1000+65532] yield
		//    65532 distinct non-zero signatures (classes 3..65534); RangeTransition(0x20000, MAX_CODE_POINT) creates
		//    class 65535 right on the trailing segment -> L82 return null!
		ATNTestHelpers.AtnBuilder mb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState mStart = mb.mode("OVER");
		RuleStartState rOver = mb.lexerRule(0, 1);
		ATNTestHelpers.eps(mStart, rOver);
		int baseCp = 0x1000;
		int limitX = LexerModeMinterms.MAX_MINTERMS - 3; // 65532 distinct non-zero signatures -> sigs.size == 65535!
		for (int bit = 0; bit < 16; bit++) {
			IntervalSet set = new IntervalSet();
			int run = 1 << bit;
			int step = run << 1;
			for (int start = run; start <= limitX; start += step) {
				int end = Math.min(limitX, start + run - 1);
				set.add(baseCp + start, baseCp + end);
			}
			rOver.addTransition(new SetTransition(rOver.stopState, set));
		}
		ATNTestHelpers.range(rOver, rOver.stopState, 0x20000, Character.MAX_CODE_POINT);
		ATN overAtn = mb.build();
		for (ATNState st : overAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertNull(LexerModeMintermsBuilder.build(overAtn, 0));

		// Also cover LexerModeMintermsBuilder L169 (RuleTransition null/oob/visited followState) & L337 (multi-interval SetTransition incl [0..MAX_CP])
		ATNTestHelpers.AtnBuilder rb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState rm = rb.mode("R");
		RuleStartState r0 = rb.lexerRule(0, 1);
		RuleStartState r1 = rb.lexerRule(1, 0);
		ATNTestHelpers.eps(rm, r0);
		BasicState oob = new BasicState();
		oob.stateNumber = 9999;
		r0.addTransition(new RuleTransition(r1, 1, 0, null));
		r0.addTransition(new RuleTransition(r1, 1, 0, oob));
		r0.addTransition(new RuleTransition(r1, 1, 0, r0)); // already visited!
		IntervalSet fullAndExtra = IntervalSet.of(0, Character.MAX_CODE_POINT);
		r1.addTransition(new SetTransition(r1.stopState, fullAndExtra));
		r1.addTransition(new RangeTransition(r1.stopState, 5, 2)); // inverted lo > hi
		ATN rAtn = rb.build();
		for (ATNState st : rAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertNotNull(LexerModeMintermsBuilder.build(rAtn, 0));

		// 2. LexerModeMinterms.getSlow & LexerKeywordTable.getSlow already-populated slot paths (L174, L209)
		AtnOptRegistry reg = rAtn.getOptRegistry();
		Method mmSlow = LexerModeMinterms.class.getDeclaredMethod("getSlow", ATN.class, AtnOptRegistry.class, int.class);
		mmSlow.setAccessible(true);
		reg.publishModeMinterms(0, null); // NO_MINTERMS
		assertNull(mmSlow.invoke(null, rAtn, reg, 0));
		rAtn.invalidateClosureTables();
		AtnOptRegistry reg2 = rAtn.getOptRegistry();
		LexerModeMinterms builtMm = LexerModeMintermsBuilder.build(rAtn, 0);
		reg2.publishModeMinterms(0, builtMm);
		assertSame(builtMm, mmSlow.invoke(null, rAtn, reg2, 0));

		Method kwSlow = LexerKeywordTable.class.getDeclaredMethod("getSlow", ATN.class, int.class);
		kwSlow.setAccessible(true);
		reg2.publishKeywordTable(0, null); // NO_KEYWORD_TABLE
		assertNull(kwSlow.invoke(null, rAtn, 0));

		// 3. LexerKeywordRuleSim: RULE_STOP pop worklist > MAX_SIM_CONFIGS (L321-322), depth >= MAX_RULE_CALL_DEPTH (L335),
		//    verifyAsciiIdentifierRule nonGreedy/bad-ruleIndex/null-followState/null-fStop (L60, L73-74, L124, L140)!
		ATNTestHelpers.AtnBuilder kb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState km = kb.mode("K");
		RuleStartState rMain = kb.lexerRule(0, 1);
		RuleStartState rFrag = kb.lexerRule(1, 0);
		ATNTestHelpers.eps(km, rMain);
		// Build a 17-level deep fragment call chain to hit cfg.depth >= MAX_RULE_CALL_DEPTH (16)
		RuleStartState[] chain = new RuleStartState[18];
		chain[0] = rMain;
		chain[1] = rFrag;
		for (int i = 2; i < chain.length; i++) {
			chain[i] = kb.lexerRule(i, 0);
		}
		for (int i = 0; i < chain.length - 1; i++) {
			chain[i].addTransition(new RuleTransition(chain[i + 1], i + 1, 0, chain[i].stopState));
		}
		ATNTestHelpers.atom(chain[chain.length - 1], chain[chain.length - 1].stopState, 'a');
		ATN deepAtn = kb.build();
		for (ATNState st : deepAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(deepAtn, rMain, "a", deepAtn.states.size()));
		assertTrue(LexerKeywordRuleSim.isStrictPrefixOfRule(deepAtn, rMain, "a", deepAtn.states.size()));

		// RULE_STOP pop crossing MAX_SIM_CONFIGS (256): rPop matches 'a' then branches to 260 distinct states each calling
		// a nullable fragment rEmpty with a unique followState (creating 260 queued configs at rEmpty.stopState)!
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState pm = pb.mode("P");
		RuleStartState rPop = pb.lexerRule(0, 1);
		RuleStartState rEmpty = pb.lexerRule(1, 0);
		ATNTestHelpers.eps(pm, rPop);
		ATNTestHelpers.eps(rEmpty, rEmpty.stopState);
		// Put 130 distinct RuleTransitions from rPop -> rEmpty with distinct followStates:
		// 1 (rPop) + 130 (rEmpty with ctx_i) + 130 (rEmpty.stopState with ctx_i) = 261 > 256 right inside RULE_STOP pop!
		//Wait: 1 + 130 = 131 at rEmpty; then rEmpty->stopState adds 130 => 261? No, 128 calls:
		// 1 (rPop) + 128 (rEmpty) + 128 (rEmpty.stopState) = 257 > 256! Wait: 127 calls gives 1 + 127 + 127 = 255 (<= 256),
		// then the 2nd RULE_STOP pop adds followState_0 (256) and followState_1 (257 > MAX_SIM_CONFIGS -> hits L321-322!!)!
		for (int i = 0; i < 127; i++) {
			BasicState fol = pb.basic(0);
			rPop.addTransition(new RuleTransition(rEmpty, 1, 0, fol));
			ATNTestHelpers.eps(fol, rPop.stopState);
		}
		ATN popAtn = pb.build();
		for (ATNState st : popAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(popAtn, rPop, "a", popAtn.states.size()));

		// verifyAsciiIdentifierRule negative checks: nonGreedy decision, null followState, bad ruleIndex, null ruleToStopState
		ATNTestHelpers.AtnBuilder vb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState vm = vb.mode("V");
		RuleStartState rNg = vb.lexerRule(0, 1);
		BasicBlockStartState ngBlk = vb.block(0);
		ngBlk.nonGreedy = true;
		ATNTestHelpers.eps(vm, rNg);
		ATNTestHelpers.eps(rNg, ngBlk);
		ATNTestHelpers.atom(ngBlk, rNg.stopState, 'a');
		ATN ngAtn = vb.build();
		for (ATNState st : ngAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(ngAtn, rNg, ngAtn.states.size()));

		ATNTestHelpers.AtnBuilder fb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState fm = fb.mode("F");
		RuleStartState rBadCall = fb.lexerRule(0, 1);
		RuleStartState rCallee = fb.lexerRule(1, 0);
		ATNTestHelpers.eps(fm, rBadCall);
		rBadCall.addTransition(new RuleTransition(rCallee, 1, 0, null)); // null followState!
		ATN fAtn = fb.build();
		for (ATNState st : fAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(fAtn, rBadCall, fAtn.states.size()));
		assertFalse(LexerKeywordRuleSim.matchesRuleExact(fAtn, rBadCall, "a", fAtn.states.size()));

		// Fragment RULE_STOP with negative ruleIndex hits L73-74
		ATNTestHelpers.AtnBuilder nb = ATNTestHelpers.AtnBuilder.lexer(8);
		TokensStartState nm = nb.mode("N");
		RuleStartState rCaller = nb.lexerRule(0, 1);
		RuleStartState rSub = nb.lexerRule(1, 0);
		BasicState afterSub = nb.basic(0);
		ATNTestHelpers.eps(nm, rCaller);
		rCaller.addTransition(new RuleTransition(rSub, 1, 0, afterSub));
		ATNTestHelpers.atom(rSub, rSub.stopState, 'a');
		ATNTestHelpers.atom(afterSub, rCaller.stopState, 'b');
		ATN nAtn = nb.build();
		for (ATNState st : nAtn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		rSub.stopState.ruleIndex = -1;
		assertFalse(LexerKeywordRuleSim.verifyAsciiIdentifierRule(nAtn, rCaller, nAtn.states.size()));
		// Restore ruleIndex, clear ruleToStopState[1] = null -> exercises fStop == null branch (L140)!
		rSub.stopState.ruleIndex = 1;
		nAtn.ruleToStopState[1] = null;
		assertTrue(LexerKeywordRuleSim.verifyAsciiIdentifierRule(nAtn, rCaller, nAtn.states.size()));
	}

	@Test
	public void mintermsBuilderSegmentsNullSetsAndEdgeCacheResizeAndBridgeGuards() throws Exception {
		// 1. LexerModeMintermsBuilder.buildTables direct segment edge cases:
		//    segHi[0] < pStart (L198-199), cur >= segCount while pos <= pEnd (L203),
		//    firstSmp < segCount with segHi < BMP_LIMIT (L260-261)
		Class<?>[] btSig = new Class<?>[] { int.class, int[].class, int[].class, int[].class, int.class };
		LexerModeMinterms mt1 = (LexerModeMinterms) ReflectTestSupport.invokeStatic(
			LexerModeMintermsBuilder.class, "buildTables", btSig,
			2, new int[] { -2, 0, 0 }, new int[] { -1, 0xFFFF, 0x100 }, new int[] { 0, 0, 1 }, 3);
		assertNotNull(mt1);
		LexerModeMinterms mtShort = (LexerModeMinterms) ReflectTestSupport.invokeStatic(
			LexerModeMintermsBuilder.class, "buildTables", btSig,
			1, new int[] { 0 }, new int[] { 100 }, new int[] { 0 }, 1);
		assertNotNull(mtShort);

		// 2. LexerModeMintermsBuilder.EventCollector: RangeTransition (from > to, full 0..MAX_CODE_POINT -> L320),
		//    SetTransition (set == null -> L327-328, full single interval -> L337), NotSetTransition (set == null -> L349-350)
		Class<?> ecCls = Class.forName("org.antlr.v4.runtime.atn.LexerModeMintermsBuilder$EventCollector");
		Object ec = ReflectTestSupport.newInstance(ecCls, new Class<?>[0]);
		Class<?>[] addSig = new Class<?>[] { Transition.class };
		BasicState tgt = new BasicState();
		ReflectTestSupport.invoke(ec, "addTransition", addSig, new RangeTransition(tgt, 20, 10)); // lo > hi
		ReflectTestSupport.invoke(ec, "addTransition", addSig, new RangeTransition(tgt, 0, LexerModeMinterms.MAX_CODE_POINT)); // full range
		SetTransition nullSet = new SetTransition(tgt, IntervalSet.of('a'));
		ReflectTestSupport.setField(nullSet, "set", null);
		ReflectTestSupport.invoke(ec, "addTransition", addSig, nullSet); // L327-328
		ReflectTestSupport.invoke(ec, "addTransition", addSig, new SetTransition(tgt, IntervalSet.of(0, LexerModeMinterms.MAX_CODE_POINT))); // L337
		NotSetTransition nullNotSet = new NotSetTransition(tgt, IntervalSet.of('a'));
		ReflectTestSupport.setField(nullNotSet, "set", null);
		ReflectTestSupport.invoke(ec, "addTransition", addSig, nullNotSet); // L349-350
		assertEquals(0, ((Integer) ReflectTestSupport.getField(ec, "eventCount")).intValue());

		// 3. LexerMintermEdgeCache: rows growth clamp to MAX_DENSE_STATES (L174-175), selfLoopRow sn < 0 / >= len (L189),
		//    scanIntsSelfLoop when mintermCount > MAX_DENSE_MINTERMS (L285), getByMinterm sn >= MAX_DENSE_STATES (L425),
		//    resolveMode non-lexer / null modeToStartState (L334), bridge null/no-reg guards (L468, L566, L604-697)
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(0x10FFFF);
		TokensStartState ms = lb.mode("M");
		RuleStartState r0 = lb.lexerRule(0, 1);
		ATNTestHelpers.eps(ms, r0);
		r0.addTransition(new RangeTransition(r0.stopState, 0x00C0, 0x00FF));
		ATN lexAtn = lb.build();
		DFA dfa = lexAtn.modeToDFA[0];
		LexerModeMinterms mm = LexerModeMintermsBuilder.build(lexAtn, 0);
		assertNotNull(mm);
		LexerMintermEdgeCache cache = new LexerMintermEdgeCache(mm, dfa, null, dfa.getClearEpoch());
		int maxDense = (Integer) ReflectTestSupport.getStaticField(LexerMintermEdgeCache.class, "MAX_DENSE_STATES");
		ReflectTestSupport.setField(cache, "rows", new DFAState[3][]); // 3 << k exceeds maxDense (4096) -> clamps at L175!
		DFAState hiState = new DFAState(dfa, new ATNConfigSet().clone(true));
		hiState.stateNumber = maxDense - 1;
		dfa.states.put(hiState, hiState);
		assertEquals(LexerMintermEdgeCache.PUT_INSERTED, cache.putStatus(hiState, 0x00C5, hiState));
		assertEquals(maxDense, ((DFAState[][]) ReflectTestSupport.getField(cache, "rows")).length);
		// selfLoopRow with sn < 0 and sn >= rows.length (L189)
		DFAState negState = new DFAState(dfa, new ATNConfigSet().clone(true));
		negState.stateNumber = -1;
		assertEquals(0, cache.scanBmpSelfLoop("\u00C5", 0, 1, negState));
		DFAState hugeState = new DFAState(dfa, new ATNConfigSet().clone(true));
		hugeState.stateNumber = maxDense + 5;
		assertEquals(0, cache.scanBmpSelfLoop("\u00C5", 0, 1, hugeState));
		assertNull(cache.getByMinterm(hugeState, 0)); // L425 sn >= MAX_DENSE_STATES

		// scanIntsSelfLoop when mintermCount > MAX_DENSE_MINTERMS (L285)
		LexerMintermEdgeCache wideCache = new LexerMintermEdgeCache(mm, dfa, null, dfa.getClearEpoch());
		ReflectTestSupport.setField(wideCache, "mintermCount", Integer.valueOf(500));
		assertEquals(0, wideCache.scanIntsSelfLoop(new int[] { 0x00C5 }, 0, 1, hiState));

		// resolveMode with non-lexer ATN and null modeToStartState (L334)
		ATN parserAtn = ATNTestHelpers.buildParserAorB();
		TokensStartState fakeTs = new TokensStartState();
		fakeTs.atn = parserAtn;
		DFA fakeParserModeDfa = new DFA(fakeTs, 0);
		assertEquals(-1, LexerMintermEdgeCache.resolveMode(fakeParserModeDfa));

		// Bridge null / dropped optRegistry guards (L468, L566, L607-608, L668, L670, L697)
		lexAtn.optRegistry = null;
		assertFalse(LexerMintermEdgeCache.publishNonAsciiSidecar(dfa, null)); // L468 reg == null
		assertNull(LexerMintermEdgeCache.publishAotLexerTable(dfa, 0, null)); // L608 reg == null
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(null, 0, null)); // L668 dfa == null
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(dfa, 0, null)); // L670 reg == null
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(dfa, 0, null, null)); // L697 reg == null

		DFA nullStartDfa = new DFA(ms, 0);
		ReflectTestSupport.setField(nullStartDfa, "atnStartState", null);
		assertNull(LexerMintermEdgeCache.getAotLexerSource(nullStartDfa)); // L566
		assertNull(LexerMintermEdgeCache.publishAotLexerTable(nullStartDfa, 0, null)); // L607
		assertFalse(LexerMintermEdgeCache.publishAotNonAsciiSidecar(nullStartDfa, 0, null)); // L668
		assertNull(LexerMintermEdgeCache.publishAotLexerTableAndSidecar(nullStartDfa, 0, null, null)); // L697
	}
}
