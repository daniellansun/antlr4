/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive lifecycle, publication, eviction, and teardown coverage suite
 * for {@link AtnOptRegistry} and {@link AtnAotRegistrySupport}.
 */
public class TestCovAtnOptRegistry {

	private static ATN buildLexerAtn(int numModes) {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(8);
		for (int m = 0; m < numModes; m++) {
			TokensStartState ts = b.mode("MODE_" + m);
			RuleStartState r = b.lexerRule(m, m + 1);
			BasicState mid = b.basic(m);
			ATNTestHelpers.eps(ts, r);
			ATNTestHelpers.atom(r, mid, 'a' + m);
			ATNTestHelpers.atom(mid, r.stopState, 'a' + m);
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

	private static ATN buildParserAtn() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState d0 = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		ATNTestHelpers.eps(r0, d0);
		ATNTestHelpers.eps(d0, a1);
		ATNTestHelpers.eps(d0, a2);
		ATNTestHelpers.atom(a1, d0.endState, 1);
		ATNTestHelpers.atom(a2, d0.endState, 2);
		ATNTestHelpers.eps(d0.endState, r0.stopState);
		return b.build();
	}

	private static FlatParserDfaTable dummyFlatParserTable() {
		byte[] tc = new byte[6];
		short[] st = new short[6];
		Arrays.fill(st, FlatParserDfaTable.EDGE_BAIL);
		st[2] = -2;
		short[] tr = new short[4];
		Arrays.fill(tr, FlatParserDfaTable.EDGE_BAIL);
		return new FlatParserDfaTable(tc, st, tr, 1, 1, 2, false, false);
	}

	private static DFAState dummyDfaState(DFA dfa) {
		return new DFAState(dfa.getEmptyEdgeMap(),
			dfa.getEmptyContextEdgeMap(), new ATNConfigSet().clone(true));
	}

	@Test
	public void testKeywordsMintermsFlatTablesGuardsSidecarsAndDroppedRegistry() {
		ATN lexAtn = buildLexerAtn(3);
		AtnOptRegistry reg = lexAtn.getOptRegistry();
		assertTrue(reg.isCurrent());

		// Fixed literals: out-of-range & valid
		assertNull(reg.getFixedLiteral(0));
		assertNull(reg.getFixedLiteral(-1));
		assertNull(reg.getFixedLiteral(999));
		assertEquals("aa", reg.getFixedLiteral(1));
		assertEquals("aa", reg.getFixedLiteral(1)); // cached hit

		// Keyword table slots: negative throws, mode 0 & mode 1 winner-takes-all, null -> NO_KEYWORD_TABLE
		try {
			reg.publishKeywordTable(-1, null);
			fail("Expected IllegalArgumentException for mode < 0");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("non-negative"));
		}
		assertNull(reg.getKeywordTableSlot(-1));
		assertNull(reg.getKeywordTableSlot(0));
		assertNull(reg.getKeywordTableSlot(5));
		Object kw0 = new Object();
		assertSame(kw0, reg.publishKeywordTable(0, kw0));
		assertSame(kw0, reg.publishKeywordTable(0, new Object())); // winner-takes-all mode 0
		assertSame(kw0, reg.getKeywordTableSlot(0));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(1, null));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(1, new Object())); // winner-takes-all mode 1
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.getKeywordTableSlot(1));
		Object kw2 = new Object();
		assertSame(kw2, reg.publishKeywordTable(2, kw2));

		// Mode minterms: negative throws, null -> NO_MINTERMS, winner-takes-all
		try {
			reg.publishModeMinterms(-1, null);
			fail("Expected IllegalArgumentException for mode < 0");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("non-negative"));
		}
		assertNull(reg.getModeMintermsSlot(-1));
		assertNull(reg.getModeMintermsSlot(0));
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.publishModeMinterms(0, null));
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.publishModeMinterms(0, null));
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.getModeMintermsSlot(0));

		// Minterm edge cache: invalid args, publish, winner-takes-all, mismatch, clear
		DFA dfa0 = lexAtn.modeToDFA[0];
		DFA dfa1 = lexAtn.modeToDFA[1];
		DFAState anchor0 = dummyDfaState(dfa0);
		dfa0.s0.set(anchor0);
		int epoch0 = dfa0.getClearEpoch();
		LexerModeMinterms mt = LexerModeMintermsBuilder.build(lexAtn, 0);
		// Build a minimal real LexerModeMinterms if builder returned null for pure-ASCII ATN
		if (mt == null) {
			ATNTestHelpers.AtnBuilder ub = ATNTestHelpers.AtnBuilder.lexer(2);
			TokensStartState uts = ub.mode("U");
			RuleStartState ur = ub.lexerRule(0, 1);
			ATNTestHelpers.eps(uts, ur);
			ATNTestHelpers.atom(ur, ur.stopState, '\u00E9');
			ATN uAtn = ub.build();
			mt = LexerModeMintermsBuilder.build(uAtn, 0);
		}
		assertNotNull(mt);
		assertNull(reg.getMintermEdgeCache(-1, dfa0, anchor0, epoch0));
		assertNull(reg.publishMintermEdgeCache(-1, dfa0, anchor0, epoch0, mt));
		assertNull(reg.publishMintermEdgeCache(0, dfa0, anchor0, epoch0 + 1, mt)); // stale clearEpoch
		assertNull(reg.publishMintermEdgeCache(0, dfa0, dummyDfaState(dfa0), epoch0, mt)); // stale anchor
		LexerMintermEdgeCache c0 = reg.publishMintermEdgeCache(0, dfa0, anchor0, epoch0, mt);
		assertNotNull(c0);
		assertSame(c0, reg.publishMintermEdgeCache(0, dfa0, anchor0, epoch0, mt));
		assertSame(c0, reg.getMintermEdgeCache(0, dfa0, anchor0, epoch0));
		assertNull(reg.getMintermEdgeCache(0, dfa1, anchor0, epoch0)); // wrong dfa
		assertNull(reg.getMintermEdgeCache(0, dfa0, dummyDfaState(dfa0), epoch0)); // wrong anchor
		assertNull(reg.getMintermEdgeCache(0, dfa0, anchor0, epoch0 + 1)); // wrong epoch
		reg.clearMintermEdgeCache(-1);
		reg.clearMintermEdgeCache(99);
		reg.clearMintermEdgeCache(0);
		reg.clearMintermEdgeCache(0); // already null
		assertNull(reg.getMintermEdgeCache(0, dfa0, anchor0, epoch0));

		// Non-ASCII sidecars: publish, compareAndClear, clearNonAsciiSidecar (no-op & real)
		assertNull(reg.getNonAsciiSidecar(-1));
		assertNull(reg.getNonAsciiSidecar(0));
		assertFalse(reg.publishNonAsciiSidecar(-1, new Object()));
		assertTrue(reg.publishNonAsciiSidecar(0, null)); // no-op when already null
		Object sc0 = new Object();
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		assertSame(sc0, reg.getNonAsciiSidecar(0));
		reg.compareAndClearNonAsciiSidecar(-1, sc0);
		reg.compareAndClearNonAsciiSidecar(5, sc0);
		reg.compareAndClearNonAsciiSidecar(0, new Object()); // mismatch
		assertSame(sc0, reg.getNonAsciiSidecar(0));
		reg.compareAndClearNonAsciiSidecar(0, sc0); // match
		assertNull(reg.getNonAsciiSidecar(0));
		reg.clearNonAsciiSidecar(-1);
		reg.clearNonAsciiSidecar(5);
		assertTrue(reg.publishNonAsciiSidecar(1, sc0));
		reg.clearNonAsciiSidecar(1);
		assertNull(reg.getNonAsciiSidecar(1));

		// Pred-free and line-free lexer caches
		assertFalse(reg.isLexerModePredFree(-1));
		assertTrue(reg.isLexerModePredFree(0));
		assertTrue(reg.isLexerModePredFree(0)); // cached hit
		assertTrue(reg.isLexerAllModesLineFree());
		assertTrue(reg.isLexerAllModesLineFree()); // cached hit

		// SingleFlight & Evictor on lexer ATN (including resolveModeFallback found & not-found)
		ColdEdgeSingleFlight sf = reg.getOrCreateSingleFlight();
		assertSame(sf, reg.getOrCreateSingleFlight());
		reg.onDfaStateAdded(0); // evictor == null no-op
		reg.onDfaStateAdded(dfa0); // evictor == null no-op
		reg.touchLexerMode(0); // evictor == null no-op
		AtnOptRegistry.configureMaxDfaStates(lexAtn, 100, DfaEvictionPolicy.DEFAULT);
		assertTrue(lexAtn.evictorActive);
		reg.onDfaStateAdded(0);
		reg.onDfaStateAdded(dfa0);
		// Unregistered lexer TokensStartState DFA hits resolveModeFallback -> -1
		DFA orphanLexDfa = new DFA(lexAtn.modeToStartState.get(0), 0);
		reg.onDfaStateAdded(orphanLexDfa);
		reg.touchLexerMode(0);
		assertTrue(reg.setDfaEvictor(null));
		assertFalse(lexAtn.evictorActive);

		// Re-install evictor and exercise onClearDFA + onPostClearDFA (with flatGlobalWarmHits != 0)
		AtnOptRegistry.configureMaxDfaBytes(lexAtn, 1024 * 1024, DfaEvictionPolicy.DEFAULT);
		reg.flatGlobalWarmHits = 7;
		assertNotNull(reg.publishMintermEdgeCache(0, dfa0, anchor0, epoch0, mt));
		assertTrue(reg.publishNonAsciiSidecar(0, sc0));
		reg.onClearDFA();
		assertEquals(0, reg.flatGlobalWarmHits);
		reg.flatGlobalWarmHits = 5;
		reg.onPostClearDFA();
		assertEquals(0, reg.flatGlobalWarmHits);

		// Drop registry: verify all publishers refuse stale/dropped registry and mode DFAs cleared
		AtnOptRegistry.drop(lexAtn);
		AtnOptRegistry.drop(lexAtn); // idempotent when null
		assertTrue(reg.dropped);
		assertFalse(reg.isCurrent());
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(0, new Object()));
		assertSame(AtnOptRegistry.NO_MINTERMS, reg.publishModeMinterms(0, mt));
		assertNull(reg.publishMintermEdgeCache(0, dfa0, anchor0, dfa0.getClearEpoch(), mt));
		assertFalse(reg.publishNonAsciiSidecar(0, new Object()));
		assertFalse(reg.setDfaEvictor(null));
		assertNotNull(reg.getOrCreateFlatParserState()); // returns transient state without publishing
		assertNull(reg.flatParserState);
		assertNotNull(reg.getOrCreateSingleFlight()); // returns transient sf without publishing
		assertNull(reg.singleFlight);
		assertTrue(reg.isLexerModePredFree(1));
		assertTrue(reg.isLexerAllModesLineFree());
	}

	@Test
	public void testFlatParserTablesGuardsAndClearReseed() {
		ATN pAtn = buildParserAtn();
		AtnOptRegistry reg = pAtn.getOptRegistry();
		FlatParserDfaTable tbl1 = dummyFlatParserTable();
		FlatParserDfaTable tbl2 = dummyFlatParserTable();
		MultiHopContextGuard.FlatGuardSet g1 = new MultiHopContextGuard.FlatGuardSet(tbl1, new MultiHopContextGuard[0], new int[0]);
		MultiHopContextGuard.FlatGuardSet g2 = new MultiHopContextGuard.FlatGuardSet(tbl2, new MultiHopContextGuard[0], new int[0]);

		assertNull(reg.getFlatParserDfa(-1));
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserGuardSet(-1));
		assertNull(reg.getFlatParserGuardSet(0));
		reg.publishFlatTable(-1, tbl1); // ignored
		reg.publishFlatTable(0, null);  // no-op on null flatTables

		// Publish table + guard, verify read, replace guard with null, compareAndClear mismatch/match
		reg.publishFlatTableWithGuards(0, tbl1, g1);
		assertSame(tbl1, reg.getFlatParserDfa(0));
		assertSame(g1, reg.getFlatParserGuardSet(0));

		// compareAndClear with wrong expected is a no-op
		reg.compareAndClearFlatTable(-1, tbl1);
		reg.compareAndClearFlatTable(5, tbl1);
		reg.compareAndClearFlatTable(0, tbl2);
		assertSame(tbl1, reg.getFlatParserDfa(0));

		// Mismatched guard ownerToken stays when compareAndClear clears tbl1
		reg.publishFlatTableWithGuards(0, tbl1, g2);
		reg.compareAndClearFlatTable(0, tbl1);
		assertNull(reg.getFlatParserDfa(0));
		assertSame(g2, reg.getFlatParserGuardSet(0));

		// Matching guard ownerToken is cleared together with tbl1
		reg.publishFlatTableWithGuards(0, tbl1, g1);
		reg.compareAndClearFlatTable(0, tbl1);
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserGuardSet(0));

		// SKIP sentinel hidden by getFlatParserDfa
		reg.publishFlatTable(0, FlatParserDfaTable.SKIP);
		assertNull(reg.getFlatParserDfa(0));

		// clearFlatParserDfa when flatParserState == null vs non-null
		reg.clearFlatParserDfa(-1);
		reg.clearFlatParserDfa(0);
		assertNull(reg.flatTables[0]);
		reg.clearAndReseedFlatTable(0); // already matches null seed & null guard -> fast return

		FlatParserDfaTable.FlatParserState fpState = reg.getOrCreateFlatParserState();
		assertSame(fpState, reg.getOrCreateFlatParserState());
		reg.publishFlatTableWithGuards(0, tbl1, g1);
		reg.clearFlatParserDfa(0);
		assertNull(reg.getFlatParserDfa(0));
		assertNull(reg.getFlatParserGuardSet(0));

		// onDfaStateAdded(DFA) with parser DFA
		AtnOptRegistry.configureMaxDfaStates(pAtn, 64, DfaEvictionPolicy.DEFAULT);
		reg.onDfaStateAdded(pAtn.decisionToDFA[0]);
		reg.onClearDFA();
		assertNull(reg.flatParserState);

		// Drop registry & confirm publishFlatTableWithGuards ignored
		AtnOptRegistry.drop(pAtn);
		reg.publishFlatTableWithGuards(0, tbl1, g1);
		assertNull(reg.flatTables);
	}

	@Test
	public void testAtnAotRegistrySupportAllEdgeCasesAndTeardown() {
		// 1. Direct non-AotState sentinel queries return false / null
		Object notAot = new Object();
		assertFalse(AtnAotRegistrySupport.isAotLexerRegistered(notAot));
		assertFalse(AtnAotRegistrySupport.isAotParserRegistered(notAot));
		assertNull(AtnAotRegistrySupport.getAotLexerSource(notAot));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(notAot, 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(notAot, 0));
		assertNull(AtnAotRegistrySupport.getAotParserTable(notAot, 0));
		assertNull(AtnAotRegistrySupport.seedNonAsciiOnClear(notAot));
		assertNull(AtnAotRegistrySupport.seedFlatTablesOnClear(notAot));

		// 2. AotState with empty/null fields + bounds checks
		AtnAotRegistrySupport.AotState emptySt = new AtnAotRegistrySupport.AotState();
		assertNull(AtnAotRegistrySupport.getAotLexerTable(emptySt, -1));
		assertNull(AtnAotRegistrySupport.getAotLexerTable(emptySt, 0));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(emptySt, -1));
		assertNull(AtnAotRegistrySupport.getAotNonAsciiSidecar(emptySt, 0));
		assertNull(AtnAotRegistrySupport.getAotParserTable(emptySt, -1));
		assertNull(AtnAotRegistrySupport.getAotParserTable(emptySt, 0));
		assertNull(AtnAotRegistrySupport.seedNonAsciiOnClear(emptySt));
		assertNull(AtnAotRegistrySupport.seedFlatTablesOnClear(emptySt));
		assertSame(AtnOptRegistry.EMPTY_SLOTS, AtnAotRegistrySupport.seedNonAsciiSidecarsFromAot(null));
		assertSame(AtnOptRegistry.EMPTY_SLOTS, AtnAotRegistrySupport.seedNonAsciiSidecarsFromAot(new Object[0]));

		// 3. seedFlatTablesFromAot all branches: null, empty, all-null, existing==null, existing!=null merge
		FlatParserDfaTable t0 = dummyFlatParserTable();
		FlatParserDfaTable t1 = dummyFlatParserTable();
		FlatParserDfaTable tExisting = dummyFlatParserTable();
		FlatParserDfaTable[] existing = new FlatParserDfaTable[] { tExisting };
		assertSame(existing, AtnAotRegistrySupport.seedFlatTablesFromAot(null, existing));
		assertSame(existing, AtnAotRegistrySupport.seedFlatTablesFromAot(new FlatParserDfaTable[0], existing));
		assertSame(existing, AtnAotRegistrySupport.seedFlatTablesFromAot(new FlatParserDfaTable[] { null }, existing));
		FlatParserDfaTable[] seededNew = AtnAotRegistrySupport.seedFlatTablesFromAot(new FlatParserDfaTable[] { t0, null }, null);
		assertSame(t0, seededNew[0]);
		FlatParserDfaTable[] merged = AtnAotRegistrySupport.seedFlatTablesFromAot(new FlatParserDfaTable[] { t0, t1 }, existing);
		assertEquals(2, merged.length);
		assertSame(tExisting, merged[0]); // existing preserved
		assertSame(t1, merged[1]);        // missing slot filled from AOT

		// 4. Lexer AOT registration, sidecar publication, clear preservation, winner-takes-all, and teardown
		ATN lexAtn = buildLexerAtn(3);
		AtnOptRegistry lexReg = lexAtn.getOptRegistry();
		assertFalse(lexReg.isAotLexerRegistered());
		assertNull(lexReg.getAotLexerSource());
		assertNull(lexReg.getAotLexerTable(0));
		Object src = new Object();
		lexReg.registerAotLexerSource(src);
		assertTrue(lexReg.isAotLexerRegistered());
		assertSame(src, lexReg.getAotLexerSource());

		assertFalse(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lexReg, -1, new Object()));
		assertNull(AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lexReg, -1, new Object(), null));
		Object sc0 = new Object();
		Object lexTbl0 = new Object();
		assertSame(lexTbl0, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lexReg, 0, lexTbl0, sc0));
		assertSame(lexTbl0, AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lexReg, 0, new Object(), null)); // winner-takes-all
		assertSame(lexTbl0, lexReg.getAotLexerTable(0));
		assertSame(sc0, lexReg.getNonAsciiSidecar(0));
		assertSame(AtnOptRegistry.NO_AOT_LEXER_TABLE, lexReg.publishAotLexerTable(1, null));
		Object sc2 = new Object();
		assertTrue(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lexReg, 2, sc2));
		// Clearing mode 0 sidecar restores AOT sidecar sc0; onClearDFA re-seeds AOT sidecars!
		lexReg.publishNonAsciiSidecar(0, new Object());
		lexReg.clearNonAsciiSidecar(0);
		assertSame(sc0, lexReg.getNonAsciiSidecar(0));
		lexReg.onClearDFA();
		assertSame(sc0, lexReg.getNonAsciiSidecar(0));
		assertSame(sc2, lexReg.getNonAsciiSidecar(2));

		// Also publish keyword table on mode 0 and AOT table on mode 2, then drop -> clearModeDfas clears both!
		lexReg.publishKeywordTable(0, new Object());
		lexReg.publishAotLexerTable(2, new Object());
		AtnOptRegistry.drop(lexAtn);
		// Operations on dropped registry return null/false
		lexReg.registerAotLexerSource(new Object());
		assertFalse(AtnAotRegistrySupport.publishAotNonAsciiSidecar(lexReg, 0, new Object()));
		assertNull(AtnAotRegistrySupport.publishAotLexerTableAndSidecar(lexReg, 0, new Object(), null));

		// 5. Parser AOT decode edge cases: non-BlobSource, negative decision, unregistered,
		//    invalidation racing inside BlobSource.getSegmentCount(), and clearAndReseedFlatTable with AOT seed
		ATN pAtn = buildParserAtn();
		final AtnOptRegistry pReg = pAtn.getOptRegistry();
		assertNull(AtnAotRegistrySupport.getOrDecodeAotParserTable(pReg, notAot, 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotParserTable(pReg, emptySt, -1));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotParserTable(pReg, emptySt, 0)); // !aotParserRegistered
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(pReg, notAot, 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(pReg, emptySt, -1));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(pReg, emptySt, 0)); // !aotParserRegistered
		AtnAotRegistrySupport.ensureAotParserDecoded(pReg); // aotState == null -> immediate return

		// Register non-BlobSource object -> flips aotParserRegistered = false
		pReg.registerAotParserSource("not-a-blob-source");
		assertNull(pReg.getOrDecodeAotParserTable(0));
		assertFalse(pReg.isAotParserRegistered());
		AtnAotRegistrySupport.ensureAotParserDecoded(pReg); // aotParserTables != null -> immediate return

		// Register BlobSource that invalidates ATN mid-decode -> hits (reg.dropped || !reg.isCurrent()) post-decode guard
		final ATN raceAtn = buildParserAtn();
		raceAtn.getOptRegistry().registerAotParserSource(new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() {
				raceAtn.invalidateClosureTables();
				return 1;
			}
			@Override public String getSegment(int index) {
				ByteArrayOutputStream out = new ByteArrayOutputStream(32);
				out.write(0x41); out.write(0x50); out.write(1);
				out.write(4); out.write(1); out.write(0); out.write(0);
				return Base64.getEncoder().encodeToString(out.toByteArray());
			}
		});
		assertNull(raceAtn.getOptRegistry().getOrDecodeAotParserTable(0));

		// Dropped parser registry refuses registerAotParserSource
		AtnOptRegistry droppedP = pAtn.getOptRegistry();
		AtnOptRegistry.drop(pAtn);
		droppedP.registerAotParserSource("ignored");
		assertNull(droppedP.aotState);
	}
}
