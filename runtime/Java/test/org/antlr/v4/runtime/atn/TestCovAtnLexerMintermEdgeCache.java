/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.StaticLexerDfaSupport;
import org.junit.Test;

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
}
