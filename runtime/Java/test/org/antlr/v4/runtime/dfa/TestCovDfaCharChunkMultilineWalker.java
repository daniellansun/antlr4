/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted branch, boundary, and parity coverage suite for
 * {@link FlatLexerCharChunkMultilineWalker}, covering direct and compressed
 * tables, exclusion multiline scanning, non-exclusion LF/CR self-loops,
 * {@code FLAG_SEALED_EXIT}, accept-terminal line breaks, coordinate overflows,
 * and {@link FlatLexerCharChunkMultilineWalker#finishLineBreakToken} across
 * eager and line-free plain, keyword, skip, and channel tokens.
 */
public class TestCovDfaCharChunkMultilineWalker {

	private static final int TOK_ID = 15;
	private static final int TOK_PLAIN = 16;
	private static final int TOK_CHAN = 17;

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
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.lexer(20)
			.lexerActions(LexerSkipAction.INSTANCE);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		String[] kws = {
			"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta",
			"theta", "iota", "kappa", "lambda", "mu", "nu", "xi"
		};
		for (int i = 0; i < kws.length; i++) {
			addLiteralRule(b, ts, i, i + 1, kws[i]);
		}
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length, TOK_ID, IntervalSet.of('a', 'z'), -1);
		ATN atn = b.build();
		DfaTestHelpers.freezeOptimized(atn);
		Lexer lex = new Lexer(CharStreams.fromString("alpha")) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "MlKw.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		new CommonTokenStream(lex).fill();
		assertNotNull(LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static long exclDesc(int stopCount, boolean nonAscii, boolean ctrlRange, int a, int b) {
		long d = (stopCount & 7L)
			| (nonAscii ? FlatLexerExclusionScanner.DESC_NON_ASCII : 0L)
			| (ctrlRange ? FlatLexerExclusionScanner.DESC_CTRL_RANGE : 0L)
			| (((long) (a & 0x7F)) << 8)
			| (((long) (b & 0x7F)) << 16);
		return d;
	}

	@Test
	public void testScanExclMultilineCharsAllDescriptorAndLineBreakPaths() {
		char[] buf = "ab\t\ncd\r\nef\rgh*ij".toCharArray();
		// Rejects descriptors without DESC_NON_ASCII or with DESC_CTRL_RANGE
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(1, false, false, '*', '*'), 3));
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(1, true, true, '*', '*'), 3));
		// Rejects unsupported stopCount/crLoop combinations
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(2, true, false, '\r', '*'), 3)); // stopCount==2 with crLoop==true
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(1, true, false, '*', '*'), 2)); // stopCount==1 with crLoop==false
		assertEquals(-2L, FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(2, true, false, 'x', '*'), 2)); // a != '\r' with crLoop==false

		// crLoop=true, lastWindow=true: handles '\t', '\n', '\r\n', bare '\r', stops at '*' (index 13)
		long resCr = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(1, true, false, '*', '*'), 3);
		assertEquals(13, (int) (resCr & 0x1FFFL)); // stop at '*'
		assertEquals(3, (int) ((resCr >>> 26) & 0x3FFFL)); // 3 line breaks (\n, \r\n, \r)
		assertEquals(11, (int) ((resCr >>> 13) & 0x1FFFL)); // lineStartLocal after bare '\r' at index 10
		assertEquals(0L, resCr & (1L << 40)); // no refill flag

		// crLoop=false, stopCount=2, a='\r', b='*': stops early on '\r' at index 6
		long resLfOnly = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			buf, 0, buf.length, exclDesc(2, true, false, '\r', '*'), 2);
		assertEquals(6, (int) (resLfOnly & 0x1FFFL));
		assertEquals(1, (int) ((resLfOnly >>> 26) & 0x3FFFL)); // only '\n' at index 3
		assertEquals(4, (int) ((resLfOnly >>> 13) & 0x1FFFL));
		assertEquals(0L, resLfOnly & (1L << 40));

		// Trailing '\r' at exact localEnd - 1: non-last window sets refill flag and stops at localEnd - 1;
		// last window counts it as bare CR line break without refill flag.
		char[] tailCr = "abc\r".toCharArray();
		long nonLast = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			tailCr, 0, tailCr.length, exclDesc(1, true, false, '*', '*'), 1); // crLoop=1, isLast=0
		assertEquals(3, (int) (nonLast & 0x1FFFL));
		assertEquals(0, (int) ((nonLast >>> 26) & 0x3FFFL));
		assertTrue((nonLast & (1L << 40)) != 0L);

		long lastWin = FlatLexerCharChunkMultilineWalker.scanExclMultilineChars(
			tailCr, 0, tailCr.length, exclDesc(1, true, false, '*', '*'), 3); // crLoop=1, isLast=1
		assertEquals(4, (int) (lastWin & 0x1FFFL));
		assertEquals(1, (int) ((lastWin >>> 26) & 0x3FFFL));
		assertEquals(4, (int) ((lastWin >>> 13) & 0x1FFFL));
		assertEquals(0L, lastWin & (1L << 40));
	}

	/**
	 * Builds a synthetic multiline table (direct or compressed) exercising:
	 * <ul>
	 *   <li>State 2: exclusion-tagged with {@code FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP} and valid 1-stop {@code '*'}.</li>
	 *   <li>State 3: exclusion-tagged with invalid descriptor ({@code ex == -2L} fallback to {@code !handledExcl}).</li>
	 *   <li>State 4: non-exclusion {@code FLAG_CR_SELF_LOOP} only (no LF self-loop), {@code FLAG_EOF_ERROR}.</li>
	 *   <li>State 5: non-exclusion {@code FLAG_LF_SELF_LOOP} only (no CR self-loop), {@code FLAG_SEALED_EXIT}.</li>
	 *   <li>State 6: non-exclusion {@code FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP}, accepting, {@code FLAG_EOF_ERROR}.</li>
	 *   <li>State 7: non-self-loop accepting state transitioning on {@code '\n'}, {@code '\r'}, {@code 'x'} to accept-terminal State 8, {@code 'm'} -> {@code EDGE_MISS}.</li>
	 *   <li>State 8: {@code KIND_PLAIN} terminal; State 9: {@code KIND_PLAIN_KEYWORD}; State 10: {@code KIND_SKIP}; State 11: {@code KIND_CHANNEL} (ch 1).</li>
	 * </ul>
	 */
	private static FlatLexerTable buildMultilineTable(DFA dfa, boolean direct) {
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(200).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 12;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		// Allocate tail descriptors for exclusion tagging: selfMasks[len - 1 - s]
		long[] sm = new long[numStates * 3];

		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;

		// State 2: exclusion-tagged with valid 1-stop '*' + LF|CR loop
		meta[2] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		sm[2 << 1] = (~((1L << '*') | (1L << '\n') | (1L << '\r'))) | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[(2 << 1) | 1] = ~0L;
		sm[sm.length - 1 - 2] = exclDesc(1, true, false, '*', '*');
		raw[(2 << 7) | '*'] = (short) -(8 + 1); // accept-terminal state 8

		// State 3: exclusion-tagged with CTRL_RANGE descriptor -> scanExclMultilineChars returns -2L -> !handledExcl
		meta[3] = DfaTestHelpers.metaPlain(TOK_PLAIN,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		sm[3 << 1] = (1L << ' ') | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[(3 << 1) | 1] = 1L << ('a' - 64);
		sm[sm.length - 1 - 3] = exclDesc(1, true, true, '*', '*');

		// State 4: CR-only self-loop (no LF self-loop!)
		meta[4] = DfaTestHelpers.metaPlain(TOK_PLAIN,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		sm[4 << 1] = 1L << ' ';
		sm[(4 << 1) | 1] = 1L << ('a' - 64);

		// State 5: LF-only self-loop + FLAG_SEALED_EXIT (no CR self-loop!)
		meta[5] = DfaTestHelpers.metaPlain(TOK_PLAIN,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[5 << 1] = 1L << ' ';
		sm[(5 << 1) | 1] = 1L << ('a' - 64);

		// State 6: LF|CR non-exclusion self-loop, no FLAG_EOF_ERROR on non-accepting variant? Make it accepting + EOF_ERROR
		meta[6] = DfaTestHelpers.metaPlain(TOK_PLAIN,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		sm[6 << 1] = 1L << ' ';
		sm[(6 << 1) | 1] = 1L << ('a' - 64);

		// State 7: non-self-loop accepting state with edges on '\n', '\r', 'x' -> terminal 8, 'a' -> 7, 'm' -> EDGE_MISS
		// Intentionally omit FLAG_EOF_ERROR so EOF on State 7 triggers WALK_MISS!
		meta[7] = DfaTestHelpers.metaPlain(TOK_PLAIN, 0);
		raw[(7 << 7) | 'a'] = 7;
		raw[(7 << 7) | '\n'] = (short) -(8 + 1);
		raw[(7 << 7) | '\r'] = (short) -(8 + 1);
		raw[(7 << 7) | 'x'] = (short) -(8 + 1);
		raw[(7 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;

		meta[8] = DfaTestHelpers.metaPlain(TOK_PLAIN, FlatLexerTable.FLAG_EOF_ERROR);
		meta[9] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID | FlatLexerTable.FLAG_EOF_ERROR;
		meta[10] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		meta[11] = DfaTestHelpers.metaChannel(TOK_CHAN, 1, FlatLexerTable.FLAG_EOF_ERROR);

		return DfaTestHelpers.buildFlatTable(dfa, s0, direct, numStates, startTrans, raw, meta, sm,
			0L, true, false, 0L, -1, true, 0);
	}

	private static void assertWalkParity(FlatLexerTable tbl, String data, int tokenStart, int startEdge,
										 int winBase, int winEnd)
	{
		char[] buf = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		if (winEnd > winBase) {
			data.getChars(winBase, winEnd, buf, 0);
		}
		long winCoords = (((long) winBase) << 32) | (winEnd & 0xFFFFFFFFL);
		long ref = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, data, data.length(), tokenStart, startEdge);
		long actual = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tbl, data, buf, winCoords, tokenStart, startEdge);
		long stripped = actual >= 0L ? (actual & ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) : actual;
		assertEquals("Walk parity mismatch for edge=" + startEdge + " len=" + data.length() + " start=" + tokenStart,
			ref, stripped);
	}

	@Test
	public void testWalkWithLineBreaksCharsDirectAndCompressedAllBranches() {
		DFA dfa = DfaTestHelpers.createLexerDfa(20);
		FlatLexerTable directTbl = buildMultilineTable(dfa, true);
		FlatLexerTable compTbl = buildMultilineTable(dfa, false);

		for (FlatLexerTable tbl : new FlatLexerTable[] { directTbl, compTbl }) {
			// 1. Start char '\r' (CRLF vs bare CR vs EOF vs straddling winEnd) and '\n'
			assertWalkParity(tbl, "\r", 0, 6, 0, 1);                  // '\r' at EOF (isLineBreakChars nextPos >= limit)
			assertWalkParity(tbl, "\r\na", 0, 6, 0, 1);               // '\r' at winEnd - 1 followed by '\n' outside window!
			assertWalkParity(tbl, "\rxa", 0, 6, 0, 1);                // '\r' at winEnd - 1 followed by 'x' outside window!
			assertWalkParity(tbl, "\r\na", 0, 6, 0, 3);               // '\r' followed by '\n' inside window
			assertWalkParity(tbl, "\n", 0, 6, 0, 1);                  // '\n' at EOF -> pos >= limit inside !handledExcl

			// 2. Exclusion state 2: immediate EOF, window refill before scan, >2048 refill loop,
			//    unterminated at EOF (acceptState == 0 -> WALK_SLOW), and acceptCol >= 2048 -> WALK_SLOW
			assertWalkParity(tbl, "/", 0, 2, 0, 1);                   // pos >= limit at exclusion start!
			String refillBeforeExcl = DfaTestHelpers.repeatChar('z', 2047) + "/a\nb*";
			assertWalkParity(tbl, refillBeforeExcl, 2047, 2, 0, 2048); // pos == winEnd before exclusion scan!
			String longExcl = "/" + DfaTestHelpers.repeatChar('b', 2200) + "\r\n*";
			assertWalkParity(tbl, longExcl, 0, 2, 0, 2048);
			// acceptCol >= (1 << 11) (2048 chars after last '\n') -> WALK_SLOW
			String wideLine = "/\n" + DfaTestHelpers.repeatChar('b', 2060) + "*";
			assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
				tbl, wideLine, new char[FlatLexerCharChunkScanner.CHUNK_CHARS], 0L, 0, 2));
			// Exclusion state 2 hitting > 16384 lines -> WALK_SLOW
			String hugeLinesExcl = "/" + DfaTestHelpers.repeatChar('\n', 16400) + "*";
			assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
				tbl, hugeLinesExcl, new char[FlatLexerCharChunkScanner.CHUNK_CHARS], 0L, 0, 2));

			// 3. Exclusion fallback (state 3: ex == -2L -> !handledExcl) + multi-window self-loop refill
			String fallbackExcl = "/" + DfaTestHelpers.repeatChar('a', 2100) + "\r\n" + DfaTestHelpers.repeatChar('a', 2100) + "!";
			assertWalkParity(tbl, fallbackExcl, 0, 3, 0, 2048);

			// 4. CR-only self-loop (state 4): '\n' -> step 0, '\r\n' -> step 0 (inside & across winEnd),
			//    bare '\r' -> step 1 (mid-window, across winEnd, and at EOF!)
			assertWalkParity(tbl, "a\na", 0, 4, 0, 3);
			assertWalkParity(tbl, "a\r\na", 0, 4, 0, 4);
			assertWalkParity(tbl, "a\r\na", 0, 4, 0, 2);              // '\r' at winEnd-1 followed by '\n' outside window!
			assertWalkParity(tbl, "a\r a", 0, 4, 0, 2);               // '\r' at winEnd-1 followed by ' ' outside window!
			assertWalkParity(tbl, "a\r", 0, 4, 0, 2);                 // bare '\r' at EOF -> step 1, then pos >= limit!

			// 5. LF-only + FLAG_SEALED_EXIT (state 5): '\n' loops, '\r' stops (step 0), sealed exit on ASCII vs non-ASCII
			assertWalkParity(tbl, "a\na\rb", 0, 5, 0, 5);
			assertWalkParity(tbl, "a\na\u00E9", 0, 5, 0, 4);          // sealed exit skipped on t >= 128 -> WALK_MISS!

			// 6. LF|CR non-exclusion self-loop (state 6): >2048 refill before/after line break, ending at EOF,
			//    and lineDelta >= 16384 overflow -> WALK_SLOW
			String longSelfLoop = "a" + DfaTestHelpers.repeatChar('a', 2060) + "\r\n" + DfaTestHelpers.repeatChar('a', 2060) + "\n";
			assertWalkParity(tbl, longSelfLoop, 0, 6, 0, 2048);
			String hugeLinesLoop = "a" + DfaTestHelpers.repeatChar('\n', 16400);
			assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
				tbl, hugeLinesLoop, new char[FlatLexerCharChunkScanner.CHUNK_CHARS], 0L, 0, 6));

			// 7. Non-self-loop state 7: refill across winEnd, EOF with FLAG_EOF_ERROR==0 (WALK_MISS),
			//    non-ASCII (WALK_MISS), EDGE_ERROR (break -> accept state 7), EDGE_MISS (WALK_MISS),
			//    accept-terminal on '\n', '\r' (bare CR & CRLF), and 'x'!
			String longNonLoop = "a" + DfaTestHelpers.repeatChar('a', 2055) + "x";
			assertWalkParity(tbl, longNonLoop, 0, 7, 0, 2048);        // triggers pos >= winEnd inside else branch!
			assertWalkParity(tbl, "aa", 0, 7, 0, 2);                  // EOF without FLAG_EOF_ERROR -> WALK_MISS
			assertWalkParity(tbl, "aa\u00E9", 0, 7, 0, 3);            // t >= 128 -> WALK_MISS
			assertWalkParity(tbl, "aa!", 0, 7, 0, 3);                 // EDGE_ERROR -> accept state 7
			assertWalkParity(tbl, "aam", 0, 7, 0, 3);                 // EDGE_MISS -> WALK_MISS
			assertWalkParity(tbl, "aa\n", 0, 7, 0, 3);                // accept-terminal on '\n' -> lineDelta++
			assertWalkParity(tbl, "aa\r\n", 0, 7, 0, 4);              // accept-terminal on '\r' followed by '\n' -> no lineDelta++
			assertWalkParity(tbl, "aa\rx", 0, 7, 0, 4);               // accept-terminal on bare '\r' -> lineDelta++
			assertWalkParity(tbl, "aax", 0, 7, 0, 3);                 // accept-terminal on 'x'
		}
	}

	@Test
	public void testFinishLineBreakTokenPlainKeywordSkipChannelAndOverflows() {
		// 1. Keyword-enabled table
		ATN kwAtn = buildKeywordAtn();
		DFA kwDfa = kwAtn.modeToDFA[0];
		FlatLexerTable kwTbl = buildMultilineTable(kwDfa, false);
		LexerATNSimulator sim = new LexerATNSimulator(kwAtn);
		long[] out = new long[16];
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int baseEager = (0 << 23) | (flags << 12) | 1; // keepChannel == 0
		int baseLf = baseEager | FlatLexerTable.CHUNK_LINE_FREE;

		// KIND_PLAIN eager with ld == 0 and ld == 2
		sim.syncFastLinePos(1, 0);
		long mlPlain0 = (0L << 44) | (0L << 33) | (5L << 13) | 8L;
		long rP0 = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "hello", out, sim, baseEager, mlPlain0);
		assertEquals(5, (int) (rP0 >>> 32));
		assertEquals(1, (int) (rP0 & 1L));
		assertEquals(1, sim.getLine());
		assertEquals(5, sim.getCharPositionInLine());

		sim.syncFastLinePos(2, 3);
		long mlPlain2 = (2L << 44) | (4L << 33) | (10L << 13) | 8L;
		long rP2 = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "0123456789", out, sim,
			(3L << 32) | baseEager, mlPlain2);
		assertEquals(10, (int) (rP2 >>> 32));
		assertEquals(1, (int) (rP2 & 1L));
		assertEquals(4, sim.getLine());
		assertEquals(4, sim.getCharPositionInLine());

		// KIND_PLAIN line-free normal
		long rPLf = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "hello", out, sim, baseLf, mlPlain0);
		assertEquals(5, (int) (rPLf >>> 32));
		assertEquals(1, (int) (rPLf & 1L));

		// KIND_PLAIN eager overflow: len >= 256, col >= 1024, tokenLine >= 16384
		sim.syncFastLinePos(1, 0);
		long mlLen260 = (0L << 44) | (0L << 33) | (260L << 13) | 8L;
		long rOvLen = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(
			kwTbl, DfaTestHelpers.repeatChar('a', 260), out, sim, baseEager, mlLen260);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(rOvLen));

		sim.syncFastLinePos(16384, 0);
		long rOvLine = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "hello", out, sim, baseEager, mlPlain0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(rOvLine));

		sim.syncFastLinePos(1, 1024);
		long rOvCol = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "hello", out, sim, baseEager, mlPlain0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(rOvCol));

		// KIND_PLAIN_KEYWORD with valid kwTable ("alpha" -> type 1) in eager and line-free
		sim.syncFastLinePos(1, 0);
		long mlKw = (0L << 44) | (0L << 33) | (5L << 13) | 9L;
		long rKwE = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "alpha", out, sim, baseEager, mlKw);
		assertEquals(1, (int) (rKwE & 1L));
		assertEquals(1, (((int) ((out[0] >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL)) >>> 2) - 1);

		long rKwL = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "alpha", out, sim, baseLf, mlKw);
		assertEquals(1, (int) (rKwL & 1L));
		assertEquals(1, (((int) ((out[0] >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL)) >>> 2) - 1);

		// KIND_PLAIN_KEYWORD with null kwTable -> STOP_SLOW
		DFA noKwDfa = DfaTestHelpers.createLexerDfa(20);
		FlatLexerTable noKwTbl = buildMultilineTable(noKwDfa, false);
		long rKwNull = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(noKwTbl, "alpha", out, sim, baseEager, mlKw);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(rKwNull));

		// KIND_SKIP and KIND_CHANNEL in eager (acceptPos < limit) and line-free (acceptPos == limit with eofErr)
		sim.syncFastLinePos(1, 0);
		long mlSkip = (1L << 44) | (2L << 33) | (5L << 13) | 10L;
		long rSkipE = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "ab\ncd;", out, sim, baseEager, mlSkip);
		assertEquals(5, (int) (rSkipE >>> 32));
		assertEquals(0, (int) (rSkipE & 1L)); // skipped -> wroteBit == 0
		assertEquals(2, sim.getLine());
		assertEquals(2, sim.getCharPositionInLine());
		// Eager KIND_SKIP ending at exact EOF bails with STOP_SLOW so _hitEOF is set
		long rSkipEof = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "ab\ncd", out, sim, baseEager, mlSkip);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(rSkipEof));

		long rSkipL = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "ab\ncd", out, sim, baseLf, mlSkip);
		assertEquals(5, (int) (rSkipL >>> 32));
		assertEquals(0, (int) (rSkipL & 1L));

		// KIND_CHANNEL with keepChannel == -1 (emit hidden token) and len >= 256 -> packNonPlain returns -STOP_OVERFLOW
		int keepAllEager = (0 << 23) | (flags << 12) | 0; // keepEnc == 0 -> keepChannel == -1
		long mlChanBig = (0L << 44) | (0L << 33) | (260L << 13) | 11L;
		long rChOv = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(
			kwTbl, DfaTestHelpers.repeatChar('a', 260), out, sim, keepAllEager, mlChanBig);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(rChOv));

		// Line-free KIND_PLAIN coordinate overflow (tokenStart >>> 27 != 0) hits L327-328 with zero heap allocation!
		long rLfOv = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(
			kwTbl, "hello", out, sim, (((long) (1 << 27)) << 32) | (baseLf & 0xFFFFFFFFL), mlPlain0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(rLfOv));

		// finishLineBreakToken with FLAG_EOF_ERROR == 0 on stateMeta[1] (L344 false branch)
		int savedMeta1 = kwTbl.stateMeta[1];
		kwTbl.stateMeta[1] = 0;
		try {
			long rNoEofErr = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(kwTbl, "ab\ncd", out, sim, baseLf, mlSkip);
			assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(rNoEofErr));
		}
		finally {
			kwTbl.stateMeta[1] = savedMeta1;
		}

		// walkWithLineBreaksChars additional bounds:
		// (a) EXCLUSION_TAG_BIT set WITHOUT FLAG_LF_SELF_LOOP (L113 false branch)
		// (b) acceptCol >= (1 << 11) -> WALK_SLOW (L268)
		// (c) lineSelfLoopStepChars with CR on state lacking FLAG_CR_SELF_LOOP (L470)
		// (d) pos >= (1 << 20) in exclusion and non-exclusion multiline walk -> WALK_SLOW (L140, L193, L268)
		DFA extraDfa = DfaTestHelpers.createLexerDfa(20);
		FlatLexerTable extraTbl = buildMultilineTable(extraDfa, false);
		char[] scratch = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		// (a) clear FLAG_LF_SELF_LOOP on state 2 (which has EXCLUSION_TAG_BIT)
		int savedM2 = extraTbl.stateMeta[2];
		extraTbl.stateMeta[2] = savedM2 & ~FlatLexerTable.FLAG_LF_SELF_LOOP;
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, "a\nx\"", scratch, 0L, 0, 2));
		extraTbl.stateMeta[2] = savedM2;
		// (b) acceptCol >= 2048 after newline -> WALK_SLOW
		String wideCol = "a\n" + DfaTestHelpers.repeatChar('a', 2060) + "!";
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, wideCol, scratch, 0L, 0, 6));
		// (c) pos >= (1 << 20) in both exclusion (state 2) and non-exclusion (state 6) -> WALK_SLOW
		char[] meg = new char[(1 << 20) + 16];
		Arrays.fill(meg, 'a');
		meg[(1 << 20) - 2] = 'a';
		meg[(1 << 20) - 1] = '\n';
		meg[(1 << 20) + 5] = '"';
		String megStr = new String(meg);
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, megStr, scratch, 0L, (1 << 20) - 2, 2));
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, megStr, scratch, 0L, (1 << 20) - 2, 6));

		// (e) isLineBreakChars with non-CR/LF char -> L447-448 (1 L, 1 B)
		//     lineSelfLoopStepChars with ch == 'a' -> L470 (1 B)
		Class<?>[] lbSig = new Class<?>[] { String.class, char[].class, int.class, int.class, int.class, int.class, int.class };
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			FlatLexerCharChunkMultilineWalker.class, "isLineBreakChars", lbSig, "ab", scratch, 0, 2, 2, 1, (int) 'a'));
		Class<?>[] slsSig = new Class<?>[] { String.class, char[].class, int.class, int.class, int.class, int.class, int.class, int.class };
		assertEquals(0, ((Integer) org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			FlatLexerCharChunkMultilineWalker.class, "lineSelfLoopStepChars", slsSig,
			"ab", scratch, 0, 2, 2, 0, (int) 'a', FlatLexerTable.FLAG_CR_SELF_LOOP)).intValue());

		// (f) handledExcl with exact window boundary on state 2 (stop char '*')
		String exactWinExcl = "/" + DfaTestHelpers.repeatChar('a', 1024) + "\n"
			+ DfaTestHelpers.repeatChar('a', FlatLexerCharChunkScanner.CHUNK_CHARS - 1026) + "*!";
		exactWinExcl.getChars(0, FlatLexerCharChunkScanner.CHUNK_CHARS, scratch, 0);
		long exclRes = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			extraTbl, exactWinExcl, scratch, FlatLexerCharChunkScanner.CHUNK_CHARS, 0, 2);
		assertTrue("expected valid exclusion result across exact window boundary", exclRes > 0L);

		// (g) L186 (#519): non-exclusion self-loop state WITHOUT FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP stopping at '\n'!
		int savedM6 = extraTbl.stateMeta[6];
		extraTbl.stateMeta[6] = savedM6 & ~(FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP);
		assertTrue(FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, "aa\n", scratch, 0L, 0, 6) > 0L);
		extraTbl.stateMeta[6] = savedM6;

		// (h) L268 (#843 acceptPos >= 1<<20 on non-self-loop state 7, and #846 acceptLineDelta >= 1<<14 via terminal '\n' edge!)
		meg[(1 << 20) - 1] = 'a';
		meg[(1 << 20)] = 'x';
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(extraTbl, new String(meg), scratch, 0L, (1 << 20) - 2, 7));

		// Build a 16,385-char string: start '\n' (+1), 16,382 '\n' on state 6 (lineDelta = 16,383 < 16,384),
		// then transition on 'b' -> state 7, then terminal '\n' -> lineDelta = 16,384 -> hits L268 #846!
		DFA ldDfa = DfaTestHelpers.createLexerDfa(12);
		DFAState ldS0 = new DfaTestHelpers.DfaStateFactory(760).addLexerState(ldDfa, 0, null, false);
		short[] ldSt = new short[128]; Arrays.fill(ldSt, FlatLexerTable.EDGE_ERROR);
		short[] ldRaw = new short[4 * 128]; Arrays.fill(ldRaw, FlatLexerTable.EDGE_ERROR);
		int[] ldMeta = new int[4];
		ldMeta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		ldMeta[2] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		ldMeta[3] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		ldRaw[(2 << 7) | 'b'] = (short) -(3 + 1); // terminal accept on 'b'
		ldRaw[(2 << 7) | 'c'] = 3;                // non-terminal transition to state 3
		ldRaw[(3 << 7) | '\n'] = (short) -(3 + 1); // terminal accept on '\n' bumps lineDelta to 16,384 -> L268!
		FlatLexerTable ldTbl = DfaTestHelpers.buildFlatTable(ldDfa, ldS0, true, 4, ldSt, ldRaw, ldMeta, new long[8],
			0L, true, false, 0L, -1, true, 0);
		StringBuilder ldSb = new StringBuilder(16386);
		for (int i = 0; i < 16383; i++) ldSb.append('\n'); // 1 start + 16382 loop = 16383 lines (< 16384!)
		ldSb.append('c').append('\n'); // terminal '\n' makes lineDelta == 16384 -> hits L268 #846!
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(ldTbl, ldSb.toString(), scratch, 0L, 0, 2));
	}
}
