/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted branch, AOT streaming, formatter, and deterministic CAS/race
 * coverage suite for {@link DfaFlatSupport} and {@link FlatLexerState}.
 */
public class TestCovDfaFlatSupportAndState {

	private static final int TOK_ID = 15;
	private static final int TOK_SEMI = 16;
	private static final int TOK_NL = 17;
	private static final int TOK_OP = 18;
	private static final int TOK_HID = 19;

	private static void addLiteralRule(ATNTestHelpers.AtnBuilder b, TokensStartState ts,
									   int ruleIdx, int tokenType, String lit)
	{
		RuleStartState r = b.lexerRule(ruleIdx, tokenType);
		eps(ts, r);
		ATNState cur = r;
		for (int i = 0; i < lit.length(); i++) {
			ATNState next = (i + 1 == lit.length()) ? r.stopState : b.basic(ruleIdx);
			atom(cur, next, lit.charAt(i));
			cur = next;
		}
	}

	private static ATN buildKeywordAtn() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(24)
			.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		TokensStartState ts = b.mode("DEFAULT_MODE");
		String[] kws = {
			"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta",
			"theta", "iota", "kappa", "lambda", "mu", "nu", "xi"
		};
		for (int i = 0; i < kws.length; i++) {
			addLiteralRule(b, ts, i, i + 1, kws[i]);
		}
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length, TOK_ID, IntervalSet.of('a', 'z'), -1);
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length + 1, TOK_HID, DfaTestHelpers.charsOf(' ', '\t', '\r', '\n'), 0);
		ATN atn = b.build();
		DfaTestHelpers.freezeOptimized(atn);
		Lexer lex = new Lexer(CharStreams.fromString("alpha beta xyz")) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "DfaFlatSup.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		new CommonTokenStream(lex).fill();
		assertNotNull(LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static FlatLexerTable buildAotTable(DFA dfa, boolean direct) {
		int numStates = 10;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 2];

		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		startTrans[';'] = (short) -(TOK_SEMI + 2);
		startTrans['\n'] = (short) -(FlatLexerTable.START_PLAIN_LF_BASE + TOK_NL);
		startTrans['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 5); // 1-char non-plain terminal '\r' (KIND_SKIP)

		// State 2: START_SELF_LOOP_BASE KIND_PLAIN_KEYWORD ('a'..'z')
		meta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
			| FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR;
		long azHi = 0L;
		for (char c = 'a'; c <= 'z'; c++) {
			azHi |= 1L << (c - 64);
			startTrans[c] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 2);
		}
		sm[2 << 1] = 0L;
		sm[(2 << 1) | 1] = azHi;

		// State 3: START_SELF_LOOP_BASE KIND_PLAIN ('0'..'9')
		meta[3] = DfaTestHelpers.metaPlain(TOK_OP,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		long digLo = 0L;
		for (char c = '0'; c <= '9'; c++) {
			digLo |= 1L << c;
			startTrans[c] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 3);
		}
		sm[3 << 1] = digLo;
		sm[(3 << 1) | 1] = 0L;

		// State 4: compressed/direct KIND_PLAIN_KEYWORD via '@' [a-z]*
		startTrans['@'] = 4;
		meta[4] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID | FlatLexerTable.FLAG_EOF_ERROR;
		for (char c = 'a'; c <= 'z'; c++) raw[(4 << 7) | c] = 4;

		// State 5: KIND_SKIP via '%' [a-z\n]*
		startTrans['%'] = 5;
		meta[5] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(5 << 7) | c] = 5;
		raw[(5 << 7) | '\n'] = 5;

		// State 6: KIND_CHANNEL (ch=1) via '#' [a-z\n]*
		startTrans['#'] = 6;
		meta[6] = DfaTestHelpers.metaChannel(TOK_HID, 1, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(6 << 7) | c] = 6;
		raw[(6 << 7) | '\n'] = 6;

		// State 7: KIND_SLOW via '$'
		startTrans['$'] = 7;
		meta[7] = DfaTestHelpers.metaSlow(FlatLexerTable.FLAG_EOF_ERROR);

		// State 8: KIND_PLAIN via '!' -> '=' terminal 9, '\n' multiline -> terminal 9, '?' -> EDGE_MISS
		startTrans['!'] = 8;
		meta[8] = 0;
		raw[(8 << 7) | '='] = (short) -(9 + 1);
		raw[(8 << 7) | '\n'] = (short) -(9 + 1);
		raw[(8 << 7) | '?'] = FlatLexerTable.EDGE_MISS;
		meta[9] = DfaTestHelpers.metaPlain(TOK_OP, FlatLexerTable.FLAG_EOF_ERROR);

		FlatLexerTable base = DfaTestHelpers.buildFlatTable(dfa, FlatLexerTable.AOT_START_STATE, direct, numStates,
			startTrans, raw, meta, sm, 0L, true, false, 0L, -1, true, 0);
		return new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates, 0,
			base.startTrans, base.directTrans, base.charClass, base.classShift, base.trans,
			base.stateMeta, base.selfMasks,
			0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_AOT);
	}

	@Test
	public void testScanAotSingleStringTokenAttachBuildAndFormatters() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flagsAll = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int keep0 = (flagsAll << 12) | 1;   // keepChannel == 0
		int keepAll = (flagsAll << 12) | 0; // keepChannel == -1

		// 1. tryAttachAotLexer: no AOT registered -> null
		assertNull(DfaFlatSupport.tryAttachAotLexer(dfa));

		// Register corrupt AOT blob -> decodes null, publishes NO_AOT_LEXER_TABLE sentinel
		StaticLexerDfaSupport.BlobSource badSrc = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		};
		LexerMintermEdgeCache.registerAotLexerSource(atn, badSrc);
		assertNull(DfaFlatSupport.tryAttachAotLexer(dfa));
		assertNull(DfaFlatSupport.tryAttachAotLexer(dfa)); // hits isNoAotLexerTable sentinel!

		// Unregistered DFA with AOT-registered ATN -> resolveMode < 0 -> null
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = atn;
		DFA orphanDfa = new DFA(orphanTs, 0);
		assertNull(DfaFlatSupport.tryAttachAotLexer(orphanDfa));

		// 2. Publish real AOT direct & compressed tables and exercise every branch of scanAotSingleStringToken
		for (boolean direct : new boolean[] { true, false }) {
			ATN a2 = buildKeywordAtn();
			DFA d2 = a2.modeToDFA[0];
			LexerMintermEdgeCache.registerAotLexerSource(a2, badSrc);
			FlatLexerTable aotTbl = buildAotTable(d2, direct);
			assertSame(aotTbl, LexerMintermEdgeCache.publishAotLexerTable(d2, 0, aotTbl));
			// First attach via tryAttachAotLexer (cached instanceof FlatLexerTable), second returns existing AOT
			assertSame(aotTbl, DfaFlatSupport.tryAttachAotLexer(d2));
			assertSame(aotTbl, DfaFlatSupport.tryAttachAotLexer(d2));
			assertSame(aotTbl, DfaFlatSupport.getOrBuildFlatLexer(d2, null, 1));

			Lexer lex = DfaTestHelpers.newDirectLexer(a2, "", true);
			lex.getInterpreter().syncFastLinePos(1, 0);

			// Invalid bounds / keepChannel -> Long.MIN_VALUE
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, ";", 1, 0, (flagsAll << 12) | 2));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, ";", 1, -1, keep0));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, ";", 0, 0, keep0));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, ";", 5, 0, keep0));

			// 1-char horiz plain (';') and 1-char LF plain ('\n')
			long rSemi = DfaFlatSupport.scanAotSingleStringToken(d2, lex, ";", 1, 0, keep0);
			assertEquals(1, (int) (rSemi >>> 32));
			assertEquals(TOK_SEMI, (int) ((rSemi >>> 16) & 0xFFFFL));
			long rNl = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "\n", 1, 0, keep0);
			assertEquals(TOK_NL, (int) ((rNl >>> 16) & 0xFFFFL));
			assertEquals(2, lex.getInterpreter().getLine());

			// START_SELF_LOOP_BASE keyword ("alpha" -> 1), plain ("123" -> TOK_OP), non-ASCII bail ("alpha\u00E9")
			long rKw = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "alpha;", 6, 0, keep0);
			assertEquals(1, (int) ((rKw >>> 16) & 0xFFFFL));
			long rNum = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "123;", 4, 0, keep0);
			assertEquals(TOK_OP, (int) ((rNum >>> 16) & 0xFFFFL));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "alpha\u00E9", 6, 0, keep0));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "\u00E9;", 2, 0, keep0));

			// Non-sealed walk: KIND_PLAIN ("!="), KIND_PLAIN_KEYWORD ("@alpha"), multiline WALK_LINE_BREAK ("!\n"),
			// WALK_LINE_BREAK ml < 0 ("!"), EDGE_MISS ("!?"), KIND_SLOW ("$")
			assertEquals(TOK_OP, (int) ((DfaFlatSupport.scanAotSingleStringToken(d2, lex, "!=", 2, 0, keep0) >>> 16) & 0xFFFFL));
			assertEquals(TOK_ID, (int) ((DfaFlatSupport.scanAotSingleStringToken(d2, lex, "@alpha", 6, 0, keep0) >>> 16) & 0xFFFFL));
			assertEquals(TOK_OP, (int) ((DfaFlatSupport.scanAotSingleStringToken(d2, lex, "!\n", 2, 0, keep0) >>> 16) & 0xFFFFL));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "!", 1, 0, keep0));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "!?", 2, 0, keep0));
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "$;", 2, 0, keep0));

			// 1-char non-plain terminal '\r' (KIND_SKIP): bare '\r' increments line & skips to ';'; '\r\n' skips '\r' without line++
			lex.getInterpreter().syncFastLinePos(1, 0);
			long rBareCr = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "\r;", 2, 0, keep0);
			assertEquals(TOK_SEMI, (int) ((rBareCr >>> 16) & 0xFFFFL));
			assertEquals(2, lex.getInterpreter().getLine());
			lex.getInterpreter().syncFastLinePos(1, 0);
			long rCrlf = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "\r\n", 2, 0, keep0);
			assertEquals(TOK_NL, (int) ((rCrlf >>> 16) & 0xFFFFL));

			// Multi-line KIND_SKIP ("%a\nb;") & KIND_CHANNEL discard ("#a\nb;" with keep0) & emit ("#ab" with keepAll)
			lex.getInterpreter().syncFastLinePos(1, 0);
			long rSkipMl = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "%a\nb;", 5, 0, keep0);
			assertEquals(TOK_SEMI, (int) ((rSkipMl >>> 16) & 0xFFFFL));
			assertEquals(2, lex.getInterpreter().getLine());
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "%ab", 3, 0, keep0)); // skip at EOF bails

			lex.getInterpreter().syncFastLinePos(1, 0);
			long rHidDiscard = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "#a\nb;", 5, 0, keep0);
			assertEquals(TOK_SEMI, (int) ((rHidDiscard >>> 16) & 0xFFFFL));
			assertEquals(2, lex.getInterpreter().getLine());
			assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(d2, lex, "#ab", 3, 0, keep0)); // discard at EOF bails
			long rHidEmit = DfaFlatSupport.scanAotSingleStringToken(d2, lex, "#ab;", 4, 0, keepAll);
			assertEquals(TOK_HID, (int) ((rHidEmit >>> 16) & 0xFFFFL));
			assertEquals(1, (int) (rHidEmit & 0xFFFFL));
		}

		// Keyword table null on AOT table -> Long.MIN_VALUE
		DFA noKwDfa = DfaTestHelpers.createLexerDfa(24);
		LexerMintermEdgeCache.registerAotLexerSource(noKwDfa.atnStartState.atn, badSrc);
		FlatLexerTable noKwAot = buildAotTable(noKwDfa, true);
		LexerMintermEdgeCache.publishAotLexerTable(noKwDfa, 0, noKwAot);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(
			noKwDfa, DfaTestHelpers.newDirectLexer(noKwDfa.atnStartState.atn, "", true), "alpha", 5, 0, keep0));

		// 3. getOrBuildFlatLexer when ds0 == null arms probing, and when marker (startState == null) is installed
		DFA freshDfa = DfaTestHelpers.createLexerDfa(8);
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(freshDfa, null, 1));
		assertTrue(freshDfa.rawFlatState().missesAndRebuilds < 0); // armed!
		DFAState liveS0 = new DfaTestHelpers.DfaStateFactory(600).addLexerState(freshDfa, 0, null, false);
		freshDfa.s0.set(liveS0);
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(freshDfa.getClearEpoch());
		assertTrue(freshDfa.casFlatLexer(null, marker));
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(freshDfa, liveS0, 1));
		freshDfa.casFlatLexer(marker, null);

		// 4. getSortedStates & formatDfa / formatLexerDfa (s0 == null and s0 != null, withRules true & false)
		DFA fmtDfa = DfaTestHelpers.createLexerDfa(4);
		assertEquals("", DfaFlatSupport.formatDfa(fmtDfa, new String[0], null, false));
		assertEquals("", DfaFlatSupport.formatDfa(fmtDfa, VocabularyImpl.EMPTY_VOCABULARY, null, false));
		assertEquals("", DfaFlatSupport.formatLexerDfa(fmtDfa));
		DfaTestHelpers.DfaStateFactory fac = new DfaTestHelpers.DfaStateFactory(700);
		DFAState fs0 = fac.addLexerState(fmtDfa, 0, null, false);
		DFAState fs1 = fac.addLexerState(fmtDfa, 1, null, true);
		fs0.setTarget('a', fs1);
		fmtDfa.s0.set(fs0);
		List<DFAState> sorted = DfaFlatSupport.getSortedStates(fmtDfa);
		assertEquals(2, sorted.size());
		assertTrue(sorted.get(0).stateNumber < sorted.get(1).stateNumber);
		assertTrue(DfaFlatSupport.formatDfa(fmtDfa, new String[] { "", "A" }, new String[] { "r0" }, true).length() > 0);
		assertTrue(DfaFlatSupport.formatDfa(fmtDfa, new String[] { "", "A" }, null, false).length() > 0);
		assertTrue(DfaFlatSupport.formatDfa(fmtDfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "r0" }, true).length() > 0);
		assertTrue(DfaFlatSupport.formatDfa(fmtDfa, VocabularyImpl.EMPTY_VOCABULARY, null, false).length() > 0);
		assertTrue(DfaFlatSupport.formatLexerDfa(fmtDfa).length() > 0);
	}

	@Test(timeout = 15000)
	public void testFlatLexerStateBoundariesSaturationAndDeterministicBuildRace() throws Exception {
		DFA dfa = DfaTestHelpers.createLexerDfa(8);
		FlatLexerState fs = dfa.rawFlatState();
		assertNotNull(fs);

		// Unarmed noteAsciiEdge is a no-op; armProbing arms once; repeated armProbing is idempotent
		int t0 = fs.edgeTick;
		fs.noteAsciiEdge();
		assertEquals(t0, fs.edgeTick);
		fs.armProbing();
		fs.armProbing();
		fs.noteAsciiEdge();
		assertEquals(t0 + 1, fs.edgeTick);

		// resetForClear(owner) resets counters cleanly
		fs.resetForClear(dfa);
		assertEquals(0, fs.missesAndRebuilds);

		// advanceStability edge cases: curStates <= 1, > STATE_MASK, tokensHint <= 0, clampedTick > 128, clearEpoch > 0
		assertFalse(fs.advanceStability(1, 100));
		assertFalse(fs.advanceStability(0, 100));
		fs.armProbing();
		for (int i = 0; i < 140; i++) {
			fs.noteAsciiEdge(); // epochEdges > 128 -> hits clampedTick > 128 branch!
		}
		assertFalse(fs.advanceStability(20000, 0, 0)); // stateKey clamped to STATE_MASK, prevStates mismatch
		assertFalse(fs.advanceStability(20000, 0, 0)); // tokensHint <= 0 -> credit 1
		assertFalse(fs.advanceStability(20000, 500, 2)); // clearEpoch > 0

		// resetAfterInvalidate: negative curStates, > STATE_MASK, rebuild saturation at 0x7FFF
		fs.resetAfterInvalidate(-5);
		assertEquals(0, fs.stateAndStable);
		fs.resetAfterInvalidate(99999);
		assertEquals(0x3FFF, fs.stateAndStable);
		fs.missesAndRebuilds = (1 << 31) | (0x7FFF << 16);
		fs.resetAfterInvalidate(4);
		assertEquals((1 << 31) | (0x7FFF << 16), fs.missesAndRebuilds);

		// recordMiss saturation & invalidation on edgeTick or stateCount growth
		fs.resetForClear();
		fs.armProbing();
		DfaTestHelpers.DfaStateFactory fac = new DfaTestHelpers.DfaStateFactory(800);
		DFAState s0 = fac.addLexerState(dfa, 0, null, false);
		s0.markStaticLexerStart();
		DFAState s1 = fac.addLexerState(dfa, 1, null, true);
		s0.setTarget('a', s1);
		dfa.s0.set(s0);
		FlatLexerTable built = FlatLexerTableBuilder.build(dfa, s0, dfa.getClearEpoch(), fs.edgeTick);
		assertNotNull(built);
		assertTrue(dfa.casFlatLexer(null, built));
		// Record REBUILD_MISS_THRESHOLD + 2 misses with unchanged DFA -> saturates without invalidating!
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 2; i++) {
			fs.recordMiss(dfa, built);
		}
		assertSame(built, dfa.rawFlatLexer());
		// Now bump edgeTick -> next recordMiss invalidates!
		fs.noteAsciiEdge();
		fs.recordMiss(dfa, built);
		assertNull(dfa.rawFlatLexer());
		// invalidateIfSame when already null is a no-op
		int beforeRebuilds = fs.missesAndRebuilds;
		fs.invalidateIfSame(dfa, built);
		assertEquals(beforeRebuilds, fs.missesAndRebuilds);

		// buildAndPublish: existing marker returns null; existing matching returns existing;
		// concurrent 2-thread buildAndPublish exercises CAS loser path deterministically!
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(dfa.getClearEpoch());
		assertTrue(dfa.casFlatLexer(null, marker));
		assertNull(fs.buildAndPublish(dfa, s0));
		assertTrue(dfa.casFlatLexer(marker, null));

		final CyclicBarrier barrier = new CyclicBarrier(2);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final FlatLexerTable[] results = new FlatLexerTable[2];
		Thread t1 = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					barrier.await(15L, TimeUnit.SECONDS);
					results[0] = fs.buildAndPublish(dfa, s0);
				}
				catch (Throwable t) {
					err.set(t);
				}
			}
		});
		Thread t2 = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					barrier.await(15L, TimeUnit.SECONDS);
					results[1] = fs.buildAndPublish(dfa, s0);
				}
				catch (Throwable t) {
					err.set(t);
				}
			}
		});
		t1.start();
		t2.start();
		boolean t1Hung = false;
		boolean t2Hung = false;
		try {
			t1.join(15_000L);
			t2.join(15_000L);
		}
		finally {
			t1Hung = t1.isAlive();
			t2Hung = t2.isAlive();
			if (t1Hung) t1.interrupt();
			if (t2Hung) t2.interrupt();
		}
		assertFalse("Worker t1 hung", t1Hung);
		assertFalse("Worker t2 hung", t2Hung);
		if (err.get() != null) {
			throw new AssertionError("Concurrent buildAndPublish failed", err.get());
		}
		assertNotNull(dfa.rawFlatLexer());
		// Calling buildAndPublish again returns the already-installed table
		assertSame(dfa.rawFlatLexer(), fs.buildAndPublish(dfa, s0));
	}

	@Test(timeout = 15000)
	public void testDfaFlatSupportScanAotEdgeBranchesAndStateConcurrency() throws Exception {
		// 1. DfaFlatSupport.tryAttachAotLexer when dynamic (non-AOT) flat lexer is already installed,
		//    getOrBuildFlatLexer with stale buildEpoch and pre-armed ds0 == null!
		DFA dfa = DfaTestHelpers.createLexerDfa(12);
		DfaTestHelpers.DfaStateFactory fac = new DfaTestHelpers.DfaStateFactory(900);
		DFAState s0 = fac.addLexerState(dfa, 0, null, false);
		s0.markStaticLexerStart();
		DFAState s1 = fac.addLexerState(dfa, 1, null, true);
		s0.setTarget('a', s1);
		dfa.s0.set(s0);
		FlatLexerTable dynTbl = FlatLexerTableBuilder.build(dfa, s0, dfa.getClearEpoch(), 0);
		assertNotNull(dynTbl);
		assertTrue(dfa.casFlatLexer(null, dynTbl));
		// Register dummy AOT source so tryAttachAotLexer inspects existing (non-AOT) table
		org.antlr.v4.runtime.atn.LexerMintermEdgeCache.registerAotLexerSource(dfa.atnStartState.atn, "non-blob");
		assertNull(DfaFlatSupport.tryAttachAotLexer(dfa));
		// Stale buildEpoch on existing dynamic table in getOrBuildFlatLexer
		dfa.clear();
		assertTrue(dfa.casFlatLexer(null, dynTbl));
		dfa.rawFlatState().armProbing(); // missesAndRebuilds < 0
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(dfa, null, 1));
		dfa.casFlatLexer(dynTbl, null);

		// 2. scanAotSingleStringToken: bounds checks, KIND_SKIP (!skipEligible, at EOF),
		//    KIND_CHANNEL (keepChannel=-1, matching channel, mismatched channel at EOF),
		//    WALK_LINE_BREAK with ld == 0 ('\r' before '\n') and direct vs compressed walks!
		ATNTestHelpers.AtnBuilder ab = ATNTestHelpers.AtnBuilder.lexer(12);
		TokensStartState ts = ab.mode("M");
		DfaTestHelpers.addPlusSetRule(ab, ts, 0, 1, DfaTestHelpers.charsOf('a', 'b'), -1);
		ATN aotAtn = ab.build();
		DfaTestHelpers.freezeOptimized(aotAtn);
		DFA aotDfa = aotAtn.modeToDFA[0];
		DFAState aotS0 = new DfaTestHelpers.DfaStateFactory(950).addLexerState(aotDfa, 0, null, false);
		short[] st = new short[128];
		Arrays.fill(st, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[6 * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[6];
		long[] sm = new long[18];
		st['%'] = 2; // KIND_SKIP [a-z]*
		meta[2] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(2 << 7) | c] = 2;
		st['#'] = 3; // KIND_CHANNEL ch=1 [a-z]*
		meta[3] = DfaTestHelpers.metaChannel(4, 1, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(3 << 7) | c] = 3;
		st['\r'] = 4; // single '\r' before '\n' -> WALK_LINE_BREAK with ld == 0!
		meta[4] = DfaTestHelpers.metaPlain(5, FlatLexerTable.FLAG_EOF_ERROR);
		st[';'] = (short) -(2 + 2);
		FlatLexerTable baseDirect = DfaTestHelpers.buildFlatTable(aotDfa, aotS0, true, 6, st, raw, meta, sm,
			0L, true, false, 0L, -1, true, 0);
		FlatLexerTable aotTbl = new FlatLexerTable(aotDfa, aotS0, aotDfa.getClearEpoch(), 6, 0,
			baseDirect.startTrans, baseDirect.directTrans, baseDirect.charClass, baseDirect.classShift, baseDirect.trans,
			baseDirect.stateMeta, baseDirect.selfMasks, 0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_AOT);
		assertTrue(aotDfa.casFlatLexer(null, aotTbl));
		Lexer lex = new Lexer(org.antlr.v4.runtime.CharStreams.fromString(";\r\n")) {
			{ setInterpreter(new LexerATNSimulator(this, aotAtn)); }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "AotSingle.g4"; }
			@Override public ATN getATN() { return aotAtn; }
		};
		int fAll = (FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12;
		// Invalid bounds: keepChannel > 0 (enc=2), pos < 0, limit <= pos, limit > length
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, ";", 1, 0, fAll | 2));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, ";", 1, -1, fAll | 1));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, ";", 1, 1, fAll | 1));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, ";", 5, 0, fAll | 1));
		// KIND_SKIP with !skipEligible -> Long.MIN_VALUE; at exact EOF -> Long.MIN_VALUE; with following token -> skips!
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "%ab;", 4, 0, 1));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "%ab", 3, 0, fAll | 1));
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "%ab;", 4, 0, fAll | 1) > 0L);
		// KIND_CHANNEL: keepChannel=-1 (enc=0) emits hidden; keepChannel=0 (enc=1) discards #ab before ';' and bails at EOF!
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "#ab;", 4, 0, fAll) > 0L);
		assertTrue(DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "#ab;", 4, 0, fAll | 1) > 0L);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "#ab", 3, 0, fAll | 1));
		// WALK_LINE_BREAK starting on '\r' followed by '\n' produces ld == 0!
		long crRes = DfaFlatSupport.scanAotSingleStringToken(aotDfa, lex, "\r\n", 2, 0, fAll | 1);
		assertEquals(1, (int) (crRes >>> 32));
		assertEquals(5, (int) ((crRes >>> 16) & 0xFFFFL));

		// 3. Concurrent FlatLexerState.recordMissAndShouldInvalidate saturation CAS contention (L330, L341-342)
		final FlatLexerState contFs = aotDfa.rawFlatState();
		contFs.resetForClear();
		contFs.armProbing();
		final CyclicBarrier missBar = new CyclicBarrier(2);
		final AtomicReference<Throwable> missErr = new AtomicReference<Throwable>();
		Thread mt = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int r = 0; r < 64; r++) {
						missBar.await(15L, TimeUnit.SECONDS);
						for (int k = 0; k < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; k++) {
							contFs.recordMissAndShouldInvalidate(aotDfa, 100, contFs.edgeTick);
						}
						missBar.await(15L, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) { missErr.set(t); }
			}
		});
		mt.start();
		boolean mtHung = false;
		try {
			for (int r = 0; r < 64; r++) {
				contFs.resetForClear();
				contFs.armProbing();
				missBar.await(15L, TimeUnit.SECONDS);
				for (int k = 0; k < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; k++) {
					contFs.recordMissAndShouldInvalidate(aotDfa, 100, contFs.edgeTick);
				}
				missBar.await(15L, TimeUnit.SECONDS);
			}
			mt.join(15_000L);
		}
		finally {
			mtHung = mt.isAlive();
			if (mtHung) mt.interrupt();
		}
		assertFalse("recordMiss race thread hung", mtHung);
		if (missErr.get() != null) throw new AssertionError(missErr.get());
	}

	@Test
	public void deterministicAotAttachDropAndFlatLexerStateCasRaces() throws Exception {
		// 1. DfaFlatSupport.tryAttachAotLexer L61-63 & L65: DFA subclass dropping optRegistry during casFlatLexer
		ATNTestHelpers.AtnBuilder ab = ATNTestHelpers.AtnBuilder.lexer(12);
		TokensStartState ms = ab.mode("M");
		DfaTestHelpers.addPlusSetRule(ab, ms, 0, 1, DfaTestHelpers.charsOf('a', 'z'), -1);
		final ATN aotAtn = ab.build();
		DfaTestHelpers.freezeOptimized(aotAtn);

		final boolean[] casResult = new boolean[] { true };
		final DFA hookDfa = new DFA(aotAtn.modeToStartState.get(0), 0) {
			@Override
			boolean casFlatLexer(FlatLexerTable expect, FlatLexerTable update) {
				if (update != null) {
					org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(aotAtn, "invalidateClosureTables", new Class<?>[0]);
					return casResult[0] && super.casFlatLexer(expect, update);
				}
				return super.casFlatLexer(expect, update);
			}
		};
		aotAtn.modeToDFA[0] = hookDfa;
		DFAState s0 = new DfaTestHelpers.DfaStateFactory(990).addLexerState(hookDfa, 0, null, false);
		short[] st = new short[128];
		Arrays.fill(st, FlatLexerTable.EDGE_ERROR);
		st['a'] = (short) -(1 + 2);
		FlatLexerTable aotTbl = new FlatLexerTable(hookDfa, s0, hookDfa.getClearEpoch(), 2, 0,
			st, null, new byte[128], 0, new short[2], new int[2], new long[6],
			0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_AOT);
		StaticLexerDfaSupport.BlobSource dummyBlob = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return null; }
		};
		LexerMintermEdgeCache.registerAotLexerSource(aotAtn, dummyBlob);
		assertSame(aotTbl, LexerMintermEdgeCache.publishAotLexerTable(hookDfa, 0, aotTbl));
		casResult[0] = true;
		assertNull(DfaFlatSupport.tryAttachAotLexer(hookDfa)); // hits L61-63 rollback

		// Case 2: casFlatLexer returns false while AOT table was dropped -> L65 false
		LexerMintermEdgeCache.registerAotLexerSource(aotAtn, dummyBlob);
		assertSame(aotTbl, LexerMintermEdgeCache.publishAotLexerTable(hookDfa, 0, aotTbl));
		casResult[0] = false;
		assertNull(DfaFlatSupport.tryAttachAotLexer(hookDfa));

		// Case 3: tryAttachAotLexer when existing table is already AOT -> L36 fast return
		DFA plainDfa = new DFA(aotAtn.modeToStartState.get(0), 0);
		aotAtn.modeToDFA[0] = plainDfa;
		LexerMintermEdgeCache.registerAotLexerSource(aotAtn, dummyBlob);
		assertTrue(plainDfa.casFlatLexer(null, aotTbl));
		assertSame(aotTbl, DfaFlatSupport.tryAttachAotLexer(plainDfa));

		// Case 4: scanAotSingleStringToken KIND_PLAIN_KEYWORD with kwTable == null (L217), keepChannel < -1 (L119)
		short[] kwSt = new short[128];
		Arrays.fill(kwSt, FlatLexerTable.EDGE_ERROR);
		kwSt['k'] = 2;
		short[] kwRaw = new short[3 * 128];
		Arrays.fill(kwRaw, FlatLexerTable.EDGE_ERROR);
		int[] kwMeta = new int[3];
		kwMeta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 1;
		FlatLexerTable kwNullBase = DfaTestHelpers.buildFlatTable(plainDfa, s0, true, 3, kwSt, kwRaw, kwMeta, new long[9],
			0L, true, false, 0L, -1, true, 0);
		FlatLexerTable kwNullAot = new FlatLexerTable(plainDfa, s0, plainDfa.getClearEpoch(), 3, 0,
			kwNullBase.startTrans, kwNullBase.directTrans, kwNullBase.charClass, kwNullBase.classShift, kwNullBase.trans,
			kwNullBase.stateMeta, kwNullBase.selfMasks, 0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_AOT);
		assertTrue(plainDfa.casFlatLexer(aotTbl, kwNullAot));
		Lexer kwLex = new LexerInterpreterStub(aotAtn, "k");
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(plainDfa, kwLex, "k", 1, 0, 0));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(plainDfa, kwLex, "k", 1, 0, 0xFFF));

		// 2. FlatLexerState.buildAndPublish L394 (4 sub-branches), L410 false, and L413-415 non-ASCII sidecar rollback
		ATNTestHelpers.AtnBuilder nb = ATNTestHelpers.AtnBuilder.lexer(0x10FFFF);
		TokensStartState nms = nb.mode("M");
		RuleStartState nr0 = nb.rule(0);
		org.antlr.v4.runtime.atn.BasicState nb1 = new org.antlr.v4.runtime.atn.BasicState();
		nb1.ruleIndex = 0; nb.atn.addState(nb1);
		eps(nms, nr0);
		nr0.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(nb1, 0x00C0, 0x00FF));
		eps(nb1, nr0.stopState);
		final ATN nonAsciiAtn = nb.build();
		nonAsciiAtn.ruleToTokenType = new int[] { 1 };
		DfaTestHelpers.freezeOptimized(nonAsciiAtn);
		final int[] casMode = new int[] { 0 };
		final DFA nonAsciiDfa = new DFA(nonAsciiAtn.modeToStartState.get(0), 0) {
			@Override
			boolean casFlatLexer(FlatLexerTable expect, FlatLexerTable update) {
				if (casMode[0] == 1 && update != null && update.startState == null) {
					return false; // marker CAS fails (L394)
				}
				if (casMode[0] == 2 && update != null && update.startState != null) {
					return false; // publish CAS fails (L410 false)
				}
				if (casMode[0] == 3 && update != null && update.startState != null) {
					boolean ok = super.casFlatLexer(expect, update);
					this.clear(); // clearEpoch bumps right after publish -> L414-415 sidecar rollback!
					return ok;
				}
				if (casMode[0] == 4 && update != null && update.startState != null) {
					boolean ok = super.casFlatLexer(expect, update);
					super.casFlatLexer(update, null); // rawFlatLexer() != built with SAME clearEpoch -> L414!
					return ok;
				}
				if (casMode[0] == 5 && update != null && update.startState != null) {
					boolean ok = super.casFlatLexer(expect, update);
					org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(nonAsciiAtn, "invalidateClosureTables", new Class<?>[0]);
					return ok; // publishNonAsciiSidecar returns false -> L413!
				}
				return super.casFlatLexer(expect, update);
			}
		};
		nonAsciiAtn.modeToDFA[0] = nonAsciiDfa;
		// Populate real lexer DFA + non-ASCII minterm edge cache so buildWithSidecar produces a non-null sidecar
		LexerInterpreterStub lexStub = new LexerInterpreterStub(nonAsciiAtn, "\u00C5");
		lexStub.nextToken();
		DFAState liveS0 = nonAsciiDfa.s0.get();
		assertNotNull(liveS0);
		FlatLexerState fs = nonAsciiDfa.rawFlatState();

		// L394: marker CAS fails when rawFlatLexer() is null, wrong startState, stale epoch, and matching table
		casMode[0] = 1;
		assertNull(fs.buildAndPublish(nonAsciiDfa, liveS0));
		DFAState otherS0 = new DFAState(nonAsciiDfa, new org.antlr.v4.runtime.atn.ATNConfigSet().clone(true));
		FlatLexerTable wrongStart = new FlatLexerTable(nonAsciiDfa, otherS0, nonAsciiDfa.getClearEpoch(), 2, 0,
			st, null, new byte[128], 0, new short[2], new int[2], new long[6], 0L, true, false, 0L, -1, true, 0);
		nonAsciiDfa.casFlatLexer(null, wrongStart);
		assertNull(fs.buildAndPublish(nonAsciiDfa, liveS0));
		FlatLexerTable staleEpoch = new FlatLexerTable(nonAsciiDfa, liveS0, nonAsciiDfa.getClearEpoch() - 1, 2, 0,
			st, null, new byte[128], 0, new short[2], new int[2], new long[6], 0L, true, false, 0L, -1, true, 0);
		nonAsciiDfa.casFlatLexer(wrongStart, staleEpoch);
		assertNull(fs.buildAndPublish(nonAsciiDfa, liveS0));
		FlatLexerTable matchingTbl = new FlatLexerTable(nonAsciiDfa, liveS0, nonAsciiDfa.getClearEpoch(), 2, 0,
			st, null, new byte[128], 0, new short[2], new int[2], new long[6], 0L, true, false, 0L, -1, true, 0);
		nonAsciiDfa.casFlatLexer(staleEpoch, matchingTbl);
		assertSame(matchingTbl, fs.buildAndPublish(nonAsciiDfa, liveS0)); // L394 matching table returns existing!
		nonAsciiDfa.casFlatLexer(matchingTbl, null);

		// L410 false: publish CAS fails after building
		casMode[0] = 2;
		assertNull(fs.buildAndPublish(nonAsciiDfa, liveS0));

		// L414: publish CAS succeeds and rawFlatLexer() != built with SAME clearEpoch!
		casMode[0] = 4;
		assertNotNull(fs.buildAndPublish(nonAsciiDfa, liveS0));

		// L413-415: publish CAS succeeds and clear() runs before sidecar check -> compareAndClearNonAsciiSidecar!
		casMode[0] = 3;
		FlatLexerTable rolled = fs.buildAndPublish(nonAsciiDfa, liveS0);
		assertNotNull(rolled);

		// L413 false: invalidateClosureTables after publish so publishNonAsciiSidecar returns false!
		nonAsciiDfa.s0.set(liveS0);
		nonAsciiDfa.casFlatLexer(nonAsciiDfa.rawFlatLexer(), null);
		// Re-seed minterm cache on new epoch after clear()
		new LexerInterpreterStub(nonAsciiAtn, "\u00C5").nextToken();
		DFAState liveS0b = nonAsciiDfa.s0.get();
		casMode[0] = 5;
		assertNotNull(fs.buildAndPublish(nonAsciiDfa, liveS0b));

		// DfaFlatSupport L36: tryAttachAotLexer when existing rawFlatLexer is NON-AOT (isAot() == false)
		DFA nonAotDfa = new DFA(aotAtn.modeToStartState.get(0), 0);
		aotAtn.modeToDFA[0] = nonAotDfa;
		FlatLexerTable nonAotTbl = new FlatLexerTable(nonAotDfa, s0, nonAotDfa.getClearEpoch(), 2, 0,
			st, null, new byte[128], 0, new short[2], new int[2], new long[6],
			0L, true, false, 0L, -1, true, 0);
		assertTrue(nonAotDfa.casFlatLexer(null, nonAotTbl));
		LexerMintermEdgeCache.registerAotLexerSource(aotAtn, dummyBlob);
		assertSame(aotTbl, LexerMintermEdgeCache.publishAotLexerTable(nonAotDfa, 0, aotTbl));
		assertSame(aotTbl, DfaFlatSupport.tryAttachAotLexer(nonAotDfa)); // existing non-AOT is replaced by AOT table!
	}

	@Test
	public void testFlatLexerTableAndTableSupportRemainingBranches() {
		ATN atn = DfaTestHelpers.createLexerDfa(16).atnStartState.atn;
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DfaTestHelpers.DfaStateFactory(700).addLexerState(dfa, 0, null, false);
		dfa.s0.set(s0);

		// 1. FlatLexerTable L330 (owner == null with TFLAG_HAS_KEYWORDS) & L358 (fastHiddenChannel < 0 and == keepChannel)
		int[] kwMeta = new int[] { 0, (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 1 };
		short[] emptySt = new short[128];
		Arrays.fill(emptySt, FlatLexerTable.EDGE_ERROR);
		FlatLexerTable nullOwnerTbl = new FlatLexerTable(null, s0, 0, 1, 0,
			emptySt, null, new byte[128], 0, new short[2], kwMeta, new long[4],
			0L, true, false, 1L << ' ', -1, true, 0);
		assertNull(nullOwnerTbl.resolveKeywordTable());
		// fastHiddenChannel == -1 -> L358 #69 false (FM_HAS_EXT bit == 2)
		assertEquals(0, nullOwnerTbl.resolveFastModeByte(FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 1) & 2);
		// fastHiddenChannel == 1 == keepChannel (keepEnc = 2 -> keepChannel = 1) -> L358 #73 false
		FlatLexerTable sameChTbl = new FlatLexerTable(dfa, s0, 0, 1, 0,
			emptySt, null, new byte[128], 0, new short[2], new int[2], new long[4],
			0L, true, false, 1L << ' ', 1, true, ((2 + 1) << 2) | 1);
		assertEquals(0, sameChTbl.resolveFastModeByte(FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 2) & 2);

		// 2. FlatLexerTable L711 (pos < 0 and pos > limit with outLimit = 0 -> safeBit = 0 without throwing!)
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[16];
		sim.syncFastLinePos(1, 0);
		int zeroLimitParams = FlatLexerTable.packPageParams(0, 0, FlatLexerTable.FLAG_SKIP_ELIGIBLE, 0);
		assertEquals(FlatLexerTable.STOP_FULL, DfaTestHelpers.stopOf(sameChTbl.scanPage("abc", out, -1, sim, zeroLimitParams)));
		assertEquals(FlatLexerTable.STOP_FULL, DfaTestHelpers.stopOf(sameChTbl.scanPage("abc", out, 5, sim, zeroLimitParams)));

		// 3. FlatLexerTable L889 (safeCoords == true && len >= 256 -> STOP_OVERFLOW in scanChunkDirectSpaceTab!)
		short[] dirSt = new short[128];
		Arrays.fill(dirSt, FlatLexerTable.EDGE_ERROR);
		int[] dirMeta = new int[3];
		dirMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		dirMeta[2] = DfaTestHelpers.metaPlain(1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		dirSt['a'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 2);
		dirSt[';'] = (short) -(2 + 2);
		long[] dirSm = new long[6];
		dirSm[(2 << 1) | 1] = 1L << ('a' - 64);
		FlatLexerTable dirSpTab = DfaTestHelpers.buildFlatTable(dfa, s0, true, 3, dirSt, new short[3 * 128], dirMeta, dirSm,
			(1L << ' ') | (1L << '\t'), true, true, 0L, -1, true, 0);
		sim.syncFastLinePos(1, 0);
		int dirParams = FlatLexerTable.packPageParams(0, 8, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(dirSpTab.scanPage(DfaTestHelpers.repeatChar('a', 260), out, 0, sim, dirParams)));

		// 4. FlatLexerTableSupport L56 (packNonPlain KIND_CHANNEL ch != keepChannel with acceptPos == tokenStart -> -STOP_SLOW)
		int ch1Meta = DfaTestHelpers.metaChannel(2, 1, FlatLexerTable.FLAG_EOF_ERROR);
		int packParams = (0 << 23) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1; // keepChannel = 0 != ch = 1
		assertEquals(-FlatLexerTable.STOP_SLOW,
			FlatLexerTableSupport.packNonPlain(out, ch1Meta, packParams, (5L << 32) | 5L, 10, 0L));

		// 5. FlatLexerTableSupport.scanChunkCompressedEmitHidden:
		//    - L507 (#225, #227): " \r" with fastHiddenCrFree = true AND false!
		//    - L556 (#497): self-loop exit on '\u0100' with TFLAG_HAS_NON_ASCII!
		//    - L563 (#525): t == '\r' with edge > 0!
		//    - L609 (#790): safeCoords == true && len >= 256 -> STOP_OVERFLOW!
		//    - L621 (#853): outOff == startOutOff && pos != startPos (first token is KIND_SKIP, then EOF/MISS)!
		short[] ehSt = new short[128];
		Arrays.fill(ehSt, FlatLexerTable.EDGE_ERROR);
		short[] ehRaw = new short[5 * 128];
		Arrays.fill(ehRaw, FlatLexerTable.EDGE_ERROR);
		int[] ehMeta = new int[5];
		long[] ehSm = new long[10];
		ehMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		ehMeta[2] = DfaTestHelpers.metaPlain(1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		ehSt['a'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 2);
		ehSm[(2 << 1) | 1] = 1L << ('a' - 64);
		ehMeta[3] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		ehSt['%'] = 3;
		ehRaw[(3 << 7) | '%'] = 3;
		ehMeta[4] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR);
		ehSt['\r'] = 4; // edge > 0 on '\r' (NOT in fastHiddenLo!)
		ehRaw[(4 << 7) | 'x'] = 4;
		ehSt[';'] = (short) -(3 + 2);
		long hidSpLf = (1L << ' ') | (1L << '\n');
		int hidWord = ((4 + 1) << 2) | 1;
		FlatLexerTable ehBaseCrFree = DfaTestHelpers.buildFlatTable(dfa, s0, false, 5, ehSt, ehRaw, ehMeta, ehSm,
			0L, true, false, hidSpLf, 1, true, hidWord);
		FlatLexerTable ehCrFreeNa = new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), 5, 0,
			ehBaseCrFree.startTrans, null, ehBaseCrFree.charClass, ehBaseCrFree.classShift, ehBaseCrFree.trans,
			ehBaseCrFree.stateMeta, ehBaseCrFree.selfMasks,
			0L, true, false, hidSpLf, 1, true, hidWord, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		FlatLexerTable ehCrNotFree = DfaTestHelpers.buildFlatTable(dfa, s0, false, 5, ehSt, ehRaw, ehMeta, ehSm,
			0L, true, false, hidSpLf, 1, false, hidWord);
		int ehHeader = (0 << 23) | (16 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS
			| FlatLexerTable.CHUNK_EMIT_HIDDEN
			| ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 0;

		sim.syncFastLinePos(1, 0);
		assertTrue(FlatLexerTableSupport.scanPageGeneral(ehCrFreeNa, " \rx;", out, 0, sim, ehHeader) >= 0L);
		sim.syncFastLinePos(1, 0);
		assertTrue(FlatLexerTableSupport.scanPageGeneral(ehCrNotFree, " \rx;", out, 0, sim, ehHeader) >= 0L);
		sim.syncFastLinePos(1, 0);
		assertEquals(FlatLexerTable.STOP_MISS,
			DfaTestHelpers.stopOf(FlatLexerTableSupport.scanPageGeneral(ehCrFreeNa, "aaa\u0100", out, 0, sim, ehHeader)));
		sim.syncFastLinePos(1, 0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerTableSupport.scanPageGeneral(ehCrNotFree, DfaTestHelpers.repeatChar('a', 260), out, 0, sim, ehHeader)));
		// First token is KIND_SKIP ("%%"), followed by invalid char '!' (STOP_SLOW) -> outOff == startOutOff && pos == 2 != startPos!
		sim.syncFastLinePos(1, 0);
		long skipOnlyRes = FlatLexerTableSupport.scanPageGeneral(ehCrNotFree, "%%!", out, 0, sim, ehHeader);
		assertEquals(0, DfaTestHelpers.countOf(skipOnlyRes));
		assertEquals(2, (int) (skipOnlyRes >>> 32));

		// FlatLexerTable L889 & FlatLexerTableSupport L609: safeCoords == false (limit == 1<<19) with NO overflow on 1st token ";"!
		char[] bigBuf = new char[1 << 19];
		Arrays.fill(bigBuf, ';');
		String bigStr = new String(bigBuf);
		sim.syncFastLinePos(1, 0);
		int oneTokDir = FlatLexerTable.packPageParams(0, 1, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0);
		assertEquals(1, DfaTestHelpers.countOf(dirSpTab.scanPage(bigStr, out, 0, sim, oneTokDir)));
		sim.syncFastLinePos(1, 0);
		int oneTokEh = (0 << 23) | (1 << 14) | FlatLexerTable.CHUNK_EMIT_HIDDEN
			| ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 0;
		assertEquals(1, DfaTestHelpers.countOf(FlatLexerTableSupport.scanPageGeneral(ehCrNotFree, bigStr, out, 0, sim, oneTokEh)));
	}

	private static final class LexerInterpreterStub extends Lexer {
		private final ATN atn;
		LexerInterpreterStub(ATN atn, String input) {
			super(CharStreams.fromString(input));
			this.atn = atn;
			setInterpreter(new LexerATNSimulator(this, atn));
		}
		@Override public String[] getRuleNames() { return new String[] { "R0" }; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return atn; }
	}
}
