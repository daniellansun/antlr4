/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive branch and path coverage suite for {@link FlatLexerNonAsciiWalker},
 * covering sidecar hash collisions, stale-owner rejection, surrogate bailouts,
 * direct and compressed eager/line-free BMP {@code String} and Latin-1
 * {@code byte[]} walks, and {@link FlatLexerNonAsciiWalker#walkExtendedString}.
 */
public class TestCovDfaNonAsciiWalker {

	private static FlatLexerTable buildTable(DFA dfa, boolean direct, boolean withNonAsciiFlag) {
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(300).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 7; // 1..5 non-terminal, 6 terminal
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 3];

		// State 1: non-accepting start, FLAG_EOF_ERROR
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		raw[(1 << 7) | 'a'] = 2;
		raw[(1 << 7) | 'b'] = 3;
		raw[(1 << 7) | 'c'] = 4;
		raw[(1 << 7) | 'd'] = 5;
		raw[(1 << 7) | '\n'] = 2;
		raw[(1 << 7) | '\r'] = 2;

		// State 2: plain accepting + FLAG_HAS_SELF_LOOP (normal 'x', LF loop!) + FLAG_EOF_ERROR
		meta[2] = DfaTestHelpers.metaPlain(1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		sm[2 << 1] = 0L;
		sm[(2 << 1) | 1] = 1L << ('x' - 64);
		raw[(2 << 7) | 'x'] = 2;
		raw[(2 << 7) | '\n'] = 2;
		raw[(2 << 7) | '\r'] = 2;
		raw[(2 << 7) | '!'] = (short) -(6 + 1); // accept terminal state 6
		raw[(2 << 7) | '?'] = FlatLexerTable.EDGE_MISS;

		// State 3: plain accepting + exclusion self-loop (stops on '"', '\n', '\r') + FLAG_EOF_ERROR
		meta[3] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		long lo3 = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long hi3 = ~0L;
		long desc3 = FlatLexerExclusionScanner.extractExclusionStops(lo3, hi3)
			| FlatLexerExclusionScanner.DESC_NON_ASCII
			| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		sm[3 << 1] = lo3 | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[(3 << 1) | 1] = hi3;
		sm[sm.length - 1 - 3] = desc3;
		raw[(3 << 7) | '"'] = (short) -(6 + 1);

		// State 4: non-self-loop non-accepting WITHOUT FLAG_EOF_ERROR (EOF -> WALK_MISS)
		meta[4] = 0;
		raw[(4 << 7) | 'z'] = 2;
		raw[(4 << 7) | '\n'] = 2;

		// State 5: plain accepting + FLAG_HAS_SELF_LOOP + FLAG_SEALED_EXIT + FLAG_EOF_ERROR
		meta[5] = DfaTestHelpers.metaPlain(3,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[5 << 1] = 0L;
		sm[(5 << 1) | 1] = 1L << ('y' - 64);

		// State 6: terminal
		meta[6] = DfaTestHelpers.metaPlain(4, FlatLexerTable.FLAG_EOF_ERROR);

		FlatLexerTable base = DfaTestHelpers.buildFlatTable(dfa, s0, direct, numStates, startTrans, raw, meta, sm,
			0L, true, false, 0L, -1, true, 0);
		if (!withNonAsciiFlag) {
			return base;
		}
		return new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), numStates, 0,
			base.startTrans, base.directTrans, base.charClass, base.classShift, base.trans,
			base.stateMeta, base.selfMasks,
			0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
	}

	private static FlatLexerNonAsciiWalker.NonAsciiSidecar buildAndPublishSidecar(DFA dfa, FlatLexerTable tbl) {
		// Minterms: [128..199] -> class 0, [200..255] -> class 1, [256..0x10FFFF] -> class 2
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.createAotMintermCache(dfa, new int[] { 128, 200, 256 });
		int numNonTerm = 5;
		int numMinterms = 3;
		short[] rawHi = new short[(numNonTerm + 1) * numMinterms];
		// State 1: class 0 -> state 2, class 1 -> terminal 6 (-7), class 2 -> EDGE_MISS (-1)
		rawHi[1 * 3 + 0] = 2;
		rawHi[1 * 3 + 1] = (short) -(6 + 1);
		rawHi[1 * 3 + 2] = FlatLexerTable.EDGE_MISS;
		// State 2: class 0 -> state 2, class 1 -> state 3, class 2 -> EDGE_ERROR (0)
		rawHi[2 * 3 + 0] = 2;
		rawHi[2 * 3 + 1] = 3;
		rawHi[2 * 3 + 2] = FlatLexerTable.EDGE_ERROR;
		// State 3: identical to State 2 (tests row deduplication)
		rawHi[3 * 3 + 0] = 2;
		rawHi[3 * 3 + 1] = 3;
		rawHi[3 * 3 + 2] = FlatLexerTable.EDGE_ERROR;
		// State 4: class 0 -> state 2, class 1 -> EDGE_ERROR, class 2 -> EDGE_ERROR
		rawHi[4 * 3 + 0] = 2;
		// State 5: class 0 -> state 2, class 1 -> EDGE_MISS, class 2 -> EDGE_ERROR
		rawHi[5 * 3 + 0] = 2;
		rawHi[5 * 3 + 1] = FlatLexerTable.EDGE_MISS;

		FlatLexerNonAsciiWalker.NonAsciiSidecar sc =
			FlatLexerNonAsciiWalker.buildSidecar(tbl, cache, rawHi, numNonTerm, numMinterms);
		ATN atn = dfa.atnStartState.atn;
		atn.getFixedLiteral(1); // ensure optRegistry exists
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(dfa, sc));
		return sc;
	}

	@Test
	public void testBuildSidecarHashCollisionAndStaleOwnerAndSurrogateGuards() {
		DFA dfa = DfaTestHelpers.createLexerDfa(10);
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.createAotMintermCache(dfa, new int[] { 128, 200 });
		// Row 1: [1, 0], Row 2: [0, 31] -> identical polynomial hash 31*(31+1)+0 == 31*(31+0)+31 == 992, distinct content!
		// Row 3: [1, 0] -> identical to Row 1 (deduplicated)
		short[] rawHi = new short[] {
			0, 0,   // unused state 0
			1, 0,   // state 1
			0, 31,  // state 2 (hash collision with state 1!)
			1, 0    // state 3 (duplicate of state 1)
		};
		Object owner = new Object();
		FlatLexerNonAsciiWalker.NonAsciiSidecar sc =
			FlatLexerNonAsciiWalker.buildSidecar(owner, cache, rawHi, 3, 2);
		assertEquals(4, sc.hiTrans.length); // 2 unique rows x 2 minterms
		assertEquals(sc.stateHiOffset[1], sc.stateHiOffset[3]);
		assertTrue(sc.stateHiOffset[1] != sc.stateHiOffset[2]);

		// Surrogate and missing/stale sidecar guards on continueStringWalk / walkFromStartString / byte equivalents
		FlatLexerTable tbl = buildTable(dfa, true, true);
		FlatLexerTable otherTbl = buildTable(dfa, true, true);
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\uD800", 1L << 32, 1, 0L, '\uD800'));
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\uD800", 1, 0, false, '\uD800'));
		// No sidecar published yet -> WALK_MISS
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\u00A0", 1L << 32, 1, 0L, '\u00A0'));
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0", 1, 0, false, '\u00A0'));
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.continueByteWalk(tbl, new byte[] { (byte) 0xA0 }, 1L << 32, 1, 0L, 0xA0));
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, new byte[] { (byte) 0xA0 }, 1, 0, false, 0xA0));

		// Sidecar owned by otherTbl -> stale owner -> WALK_MISS for tbl
		buildAndPublishSidecar(dfa, otherTbl);
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\u00A0", 1L << 32, 1, 0L, '\u00A0'));
	}

	@Test
	public void testWalkExtendedStringDirectAndCompressedAllBranches() {
		for (boolean direct : new boolean[] { true, false }) {
			DFA dfa = DfaTestHelpers.createLexerDfa(10);
			FlatLexerTable tblNoHi = buildTable(dfa, direct, false);
			FlatLexerTable tblHi = buildTable(dfa, direct, true);
			buildAndPublishSidecar(dfa, tblHi);

			// Exclusion self-loop (state 3) hitting '"' -> terminal 6
			String q = "hello world\"";
			assertEquals((((long) q.length()) << 32) | 6L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, q, q.length(), 0, 3, false));
			// Normal self-loop (state 2) -> '!' terminal 6, '?' EDGE_MISS, EOF -> accept state 2
			assertEquals((3L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "xx!", 3, 0, 2, false));
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "xx?", 3, 0, 2, false));
			assertEquals((2L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "xx", 2, 0, 2, false));
			// Sealed exit (state 5) on ASCII stop vs non-ASCII continuation
			assertEquals((2L << 32) | 5L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "yy;", 3, 0, 5, false));
			assertEquals((3L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "yy\u00A0", 3, 0, 5, false));
			// Non-ASCII without TFLAG_HAS_NON_ASCII -> WALK_MISS
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.walkExtendedString(tblNoHi, "yy\u00A0", 3, 0, 5, false));
			// Non-self-loop state 4: EOF without FLAG_EOF_ERROR -> WALK_MISS; EDGE_ERROR with accept==0 -> WALK_SLOW;
			// '\n' eager -> WALK_LINE_BREAK; '\n' lineFree -> advances to state 2; 'z' -> state 2!
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "", 0, 0, 4, false));
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "q", 1, 0, 4, false));
			assertEquals(FlatLexerTable.WALK_LINE_BREAK,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "\n", 1, 0, 4, false));
			assertEquals((1L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "\n", 1, 0, 4, true));
			assertEquals((2L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "zx", 2, 0, 4, false));
			// Non-accepting state 1 with FLAG_EOF_ERROR at EOF -> WALK_SLOW
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "", 0, 0, 1, false));
			// '\r' in eager mode -> WALK_LINE_BREAK
			assertEquals(FlatLexerTable.WALK_LINE_BREAK,
				FlatLexerNonAsciiWalker.walkExtendedString(tblHi, "\r", 1, 0, 1, false));
		}
	}

	@Test
	public void testStringAndByteNonAsciiLoopsDirectAndCompressedEagerAndLineFree() {
		for (boolean direct : new boolean[] { true, false }) {
			DFA dfa = DfaTestHelpers.createLexerDfa(10);
			FlatLexerTable tbl = buildTable(dfa, direct, true);
			FlatLexerNonAsciiWalker.NonAsciiSidecar sc = buildAndPublishSidecar(dfa, tbl);
			assertNotNull(sc);

			// === BMP String loop ===
			// 1. Start on class 0 ('\u00A0' -> state 2) + self-loop 'xx' + EOF -> accept state 2
			assertEquals((3L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0xx", 3, 0, false, '\u00A0'));
			// 2. Start on class 1 ('\u00D0' -> terminal state 6)
			assertEquals((1L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00D0", 1, 0, false, '\u00D0'));
			// 3. Start on class 2 ('\u0110' -> EDGE_MISS)
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u0110", 1, 0, false, '\u0110'));
			// 4. Mid-walk non-ASCII -> state 3 (exclusion self-loop) -> '"' terminal 6
			assertEquals((6L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0\u00D0abc\"", 6, 0, false, '\u00A0'));
			// 5. Eager LF self-loop hit on '\n' in state 2 -> WALK_SLOW; line-free loops across '\n' and '\r'!
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0x\nx", 4, 0, false, '\u00A0'));
			assertEquals((4L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0x\nx", 4, 0, true, '\u00A0'));
			assertEquals((4L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0x\rx", 4, 0, true, '\u00A0'));
			// 6. Eager '\r' in state 2 (not LF self-loop, hits t < 128 && !lineFree && (t=='\n'||t=='\r')):
			//    on state 2 raw['\r']=2 -> WALK_SLOW; on state 5 raw['\r']=EDGE_ERROR -> breaks with accept state 5!
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0\r", 2, 0, false, '\u00A0'));
			assertEquals((1L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0!", 2, 0, false, '\u00A0') == ((2L << 32) | 6L)
					? ((1L << 32) | 2L) : -99L); // sanity: '!' hits terminal 6
			// State 3 (exclusion stops on '\r', raw['\r'] == EDGE_ERROR) -> breaks with accept state 3!
			assertEquals((3L << 32) | 3L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0\u00D0a\r", 4, 0, false, '\u00A0'));
			// 7. Mid-walk surrogate -> WALK_SLOW; mid-walk EDGE_ERROR -> accept state 2
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0x\uD800", 3, 0, false, '\u00A0'));
			assertEquals((2L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartString(tbl, "\u00A0x\u0110", 3, 0, false, '\u00A0'));
			// 8. State 4 (no FLAG_EOF_ERROR) via continueStringWalk -> EOF returns WALK_MISS; state 1 with accept==0 + EDGE_ERROR -> WALK_SLOW
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\u00A0", 1L << 32, 4, 0L, '\u00A0') == ((1L << 32) | 2L)
					? FlatLexerNonAsciiWalker.continueStringWalk(tbl, "z", 0L, 4, 0L, -1) : -99L);
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\u00D0", 1L << 32, 4, 0L, '\u00D0')); // class 1 on state 4 is EDGE_ERROR, accept==0 -> WALK_SLOW
			// 9. Out-of-bounds state s >= stateHiOff.length -> WALK_MISS
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.continueStringWalk(tbl, "\u00A0", 1L << 32, 6, 0L, '\u00A0'));

			// === Latin-1 byte[] loop ===
			byte[] bClass0 = "\u00A0xx".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals((3L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bClass0, bClass0.length, 0, false, 0xA0));
			byte[] bClass1 = "\u00D0".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals((1L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bClass1, bClass1.length, 0, false, 0xD0));
			byte[] bExcl = "\u00A0\u00D0abc\"".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals((6L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bExcl, bExcl.length, 0, false, 0xA0));
			byte[] bLf = "\u00A0x\nx".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bLf, bLf.length, 0, false, 0xA0));
			assertEquals((4L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bLf, bLf.length, 0, true, 0xA0));
			byte[] bCr = "\u00A0\r".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bCr, bCr.length, 0, false, 0xA0));
			assertEquals((2L << 32) | 2L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bCr, bCr.length, 0, true, 0xA0));
			byte[] bExclCr = "\u00A0\u00D0a\r".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals((3L << 32) | 3L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bExclCr, bExclCr.length, 0, false, 0xA0));
			byte[] bTerm = "\u00A0!".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals((2L << 32) | 6L,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bTerm, bTerm.length, 0, false, 0xA0));
			byte[] bMiss = "\u00A0?".getBytes(StandardCharsets.ISO_8859_1);
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.walkFromStartBytes(tbl, bMiss, bMiss.length, 0, false, 0xA0));
			// continueByteWalk: non-self-loop EOF with/without FLAG_EOF_ERROR, EDGE_ERROR with accept==0, state >= stateHiOff.length
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.continueByteWalk(tbl, new byte[0], 0L, 4, 0L, -1));
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.continueByteWalk(tbl, new byte[0], 0L, 1, 0L, -1));
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerNonAsciiWalker.continueByteWalk(tbl, bClass1, 1L << 32, 4, 0L, 0xD0));
			assertEquals(FlatLexerTable.WALK_MISS,
				FlatLexerNonAsciiWalker.continueByteWalk(tbl, bClass0, 1L << 32, 6, 0L, 0xA0));
		}
	}
}
