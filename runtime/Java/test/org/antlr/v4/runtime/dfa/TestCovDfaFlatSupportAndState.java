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
}
