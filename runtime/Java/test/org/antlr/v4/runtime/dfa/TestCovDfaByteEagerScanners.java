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
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Lock-step parity and branch coverage suite for eager-line Latin-1
 * {@code byte[]} scanning in {@link FlatLexerByteScanner} and
 * {@link FlatLexerByteTableSupport}, covering {@code DirectSpaceTab},
 * {@code CompressedExt}, {@code General}, {@code handleComplexToken},
 * {@code scanSelfLoopEagerBytes}, {@code finishWalkBytes}, keywords,
 * {@code emitHidden}, non-ASCII sidecars, and coordinate overflows.
 */
public class TestCovDfaByteEagerScanners {

	private static final int TOK_ID = 15;
	private static final int TOK_SEMI = 16;
	private static final int TOK_NL = 17;
	private static final int TOK_OP = 18;
	private static final int TOK_HID = 19;
	private static final int TOK_STR = 20;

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
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length, TOK_ID, idChars, -1);
		DfaTestHelpers.addPlusSetRule(b, ts, kws.length + 1, TOK_HID, DfaTestHelpers.charsOf(' ', '\t', '\r', '\n'), 0);
		ATN atn = b.build();
		DfaTestHelpers.freezeOptimized(atn);
		Lexer lex = new Lexer(CharStreams.fromString("alpha beta xyz")) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "ByteEager.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		new CommonTokenStream(lex).fill();
		assertNotNull(LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static long charMask(char... chars) {
		long m = 0L;
		for (char c : chars) m |= 1L << c;
		return m;
	}

	private static FlatLexerTable buildEagerTable(DFA dfa, boolean direct, boolean spaceTabOnly,
												  long skipLo, boolean skipCrFree,
												  long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord,
												  boolean withNonAscii)
	{
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(500).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 14;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 3];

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

		// State 4: non-sealed KIND_PLAIN_KEYWORD via '@' [a-z]*
		startTrans['@'] = 4;
		meta[4] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
			| FlatLexerTable.FLAG_EOF_ERROR;
		for (char c = 'a'; c <= 'z'; c++) raw[(4 << 7) | c] = 4;

		// State 5: KIND_SKIP via '%' [a-z]*
		startTrans['%'] = 5;
		meta[5] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(5 << 7) | c] = 5;

		// State 6: KIND_CHANNEL (ch=1) via '#' [a-z]*
		startTrans['#'] = 6;
		meta[6] = DfaTestHelpers.metaChannel(TOK_HID, 1, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(6 << 7) | c] = 6;

		// State 7: KIND_CHANNEL (ch=5 > 3) via '$' [a-z]*
		startTrans['$'] = 7;
		meta[7] = DfaTestHelpers.metaChannel(TOK_HID, 5, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(7 << 7) | c] = 7;

		// State 8: exclusion self-loop with LF|CR self-loop via '"' ... '"' -> terminal 11
		startTrans['"'] = 8;
		meta[8] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		long lo8 = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long hi8 = ~0L;
		long desc8 = FlatLexerExclusionScanner.extractExclusionStops(lo8 | (1L << '\n') | (1L << '\r'), hi8)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		sm[8 << 1] = lo8 | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[(8 << 1) | 1] = hi8;
		sm[sm.length - 1 - 8] = desc8;
		raw[(8 << 7) | '"'] = (short) -(11 + 1);
		raw[(8 << 7) | '\n'] = 8;
		raw[(8 << 7) | '\r'] = 8;

		// State 9: exclusion self-loop with DESC_CTRL_RANGE via '\'' ... '\'' -> terminal 11
		startTrans['\''] = 9;
		meta[9] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		long lo9 = ~((1L << '\'') | ((1L << 32) - 1L));
		long hi9 = ~0L;
		long desc9 = FlatLexerExclusionScanner.extractExclusionStops(lo9, hi9)
			| FlatLexerExclusionScanner.DESC_NON_ASCII | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		sm[9 << 1] = lo9 | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT | FlatLexerExclusionScanner.EXCLUSION_CTRL_RANGE_TAG_BIT;
		sm[(9 << 1) | 1] = hi9;
		sm[sm.length - 1 - 9] = desc9;
		raw[(9 << 7) | '\''] = (short) -(11 + 1);

		// State 10: sealed non-exclusion self-loop via '^' [x]*
		startTrans['^'] = 10;
		meta[10] = DfaTestHelpers.metaPlain(TOK_OP,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[10 << 1] = 0L;
		sm[(10 << 1) | 1] = 1L << ('x' - 64);

		// State 11: plain terminal
		meta[11] = DfaTestHelpers.metaPlain(TOK_STR, FlatLexerTable.FLAG_EOF_ERROR);

		// State 12: non-accepting without FLAG_EOF_ERROR -> '=' terminal 11, '?' EDGE_MISS, '\n' multiline -> 11
		startTrans['!'] = 12;
		meta[12] = 0;
		raw[(12 << 7) | '='] = (short) -(11 + 1);
		raw[(12 << 7) | '?'] = FlatLexerTable.EDGE_MISS;
		raw[(12 << 7) | '\n'] = (short) -(11 + 1);

		// State 13: multiline keyword state via '~' [a-z\n]*
		startTrans['~'] = 13;
		meta[13] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
			| FlatLexerTable.FLAG_EOF_ERROR;
		for (char c = 'a'; c <= 'z'; c++) raw[(13 << 7) | c] = 13;
		raw[(13 << 7) | '\n'] = 13;

		FlatLexerTable base = DfaTestHelpers.buildFlatTable(dfa, s0, direct, numStates, startTrans, raw, meta, sm,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
		if (!withNonAscii) {
			return base;
		}
		FlatLexerTable tbl = new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), numStates, 0,
			base.startTrans, base.directTrans, base.charClass, base.classShift, base.trans,
			base.stateMeta, base.selfMasks,
			skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord,
			FlatLexerTable.TFLAG_HAS_NON_ASCII);
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.createAotMintermCache(dfa, new int[] { 128 });
		short[] rawHi = new short[numStates];
		rawHi[1] = (short) -(11 + 1);
		rawHi[10] = (short) -(11 + 1);
		FlatLexerNonAsciiWalker.NonAsciiSidecar sc =
			FlatLexerNonAsciiWalker.buildSidecar(tbl, cache, rawHi, numStates - 1, 1);
		dfa.atnStartState.atn.getFixedLiteral(1);
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(dfa, sc));
		return tbl;
	}

	private static void assertEagerByteParity(FlatLexerTable tbl, String input, int flags, int keepChannel,
											  int startLine, int startCol)
	{
		ATN atn = tbl.owner.atnStartState.atn;
		byte[] bytes = input.getBytes(StandardCharsets.ISO_8859_1);
		long[] outStr = new long[128];
		long[] outByte = new long[128];
		LexerATNSimulator simStr = new LexerATNSimulator(atn);
		LexerATNSimulator simByte = new LexerATNSimulator(atn);
		simStr.syncFastLinePos(startLine, startCol);
		simByte.syncFastLinePos(startLine, startCol);
		int params = FlatLexerTable.packPageParams(0, 128, flags, keepChannel);

		long resStr = tbl.scanPage(input, outStr, 0, simStr, params);
		long resByte = FlatLexerByteScanner.scanPage(tbl, bytes, (((long) bytes.length) << 32), outByte, simByte, params);

		assertEquals("Stop mismatch for " + Arrays.toString(input.toCharArray()),
			DfaTestHelpers.stopOf(resStr), DfaTestHelpers.stopOf(resByte));
		int cnt = DfaTestHelpers.countOf(resStr);
		assertEquals("Count mismatch", cnt, DfaTestHelpers.countOf(resByte));
		assertEquals("NextPos mismatch", (int) (resStr >>> 32), (int) (resByte >>> 32));
		assertEquals("Line mismatch", simStr.getLine(), simByte.getLine());
		assertEquals("Col mismatch", simStr.getCharPositionInLine(), simByte.getCharPositionInLine());
		for (int i = 0; i < cnt; i++) {
			assertEquals("Record[" + i + "] mismatch", outStr[i], outByte[i]);
		}
	}

	@Test
	public void testDirectSpaceTabCompressedExtAndGeneralEagerByteParity() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flagsAll = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int flagsHid = FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		long wsSpTab = charMask(' ', '\t');
		long wsFull = charMask(' ', '\t', '\r', '\n');
		int hidEmit = ((TOK_HID + 1) << 2) | 1;

		// 1. Dispatch 1: DirectSpaceTab (direct=true, spaceTabOnly=true) — hits FlatLexerByteScanner lines 554-610!
		FlatLexerTable dirTbl = buildEagerTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false);
		FlatLexerTable dirHi = buildEagerTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, true);
		String[] dirCases = {
			"  \t alpha xyz 123 ; \n @beta %skip #hid != ^xxx ;",
			"\"" + DfaTestHelpers.repeatChar('a', 30) + "\u00E9\" ;",   // scanSelfLoopEagerBytes peel > 24 + c < 0
			"\"\u00E9\" ;",                                             // c < 0 inside exclusion peel
			"'" + DfaTestHelpers.repeatChar('b', 30) + "' ;",           // DESC_CTRL_RANGE
			"\u00E9 ;",                                                 // non-ASCII start
			"alpha\u00E9 ;",                                            // START_SELF_LOOP_BASE + non-ASCII
			"^xx\u00E9 ;",                                              // non-exclusion self-loop c < 0 -> finishWalkBytes
			"!?",                                                       // EDGE_MISS
			"!x",                                                       // EDGE_ERROR accept==0
			"!",                                                        // EOF with FLAG_EOF_ERROR==0 -> WALK_MISS
			"!\n;",                                                     // WALK_LINE_BREAK
			"\r\n;",                                                    // non-plain 1-char terminal '\r' followed by '\n'
			"\r;",                                                      // non-plain 1-char terminal bare '\r'
			"~alpha\nbeta;",                                            // multiline KIND_PLAIN_KEYWORD in handleComplexToken
			DfaTestHelpers.repeatChar('a', 260) + ";"                   // eager len >= 256 -> STOP_OVERFLOW
		};
		for (String s : dirCases) {
			assertEagerByteParity(dirTbl, s, flagsAll, 0, 1, 0);
			assertEagerByteParity(dirHi, s, flagsAll, 0, 1, 0);
		}
		// DirectSpaceTab unsafe coords (startLine >= 16384) & col overflow (startCol == 1024)
		assertEagerByteParity(dirTbl, "alpha;", flagsAll, 0, 16384, 0);
		assertEagerByteParity(dirTbl, "alpha;", flagsAll, 0, 1, 1024);

		// 2. Dispatch 2: CompressedExt (direct=false, fastSkipLo / fastHiddenLo) — hits FlatLexerByteTableSupport lines 121-227!
		FlatLexerTable compSkip = buildEagerTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, false);
		FlatLexerTable compSkipHi = buildEagerTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, true);
		FlatLexerTable compHid = buildEagerTable(dfa, false, false, 0L, true, wsFull, 1, false, hidEmit, false);
		String[] compCases = {
			" alpha xyz 123 ; @beta %skip #hid != ^xxx ;",
			"  \n\r\n  alpha ;",
			" \u00E9 ;",
			"alpha\u00E9 ;",
			"\"" + DfaTestHelpers.repeatChar('a', 30) + "\" ;",
			"\"a\nb\" ;",
			"'" + DfaTestHelpers.repeatChar('b', 30) + "' ;",
			"!? ;",
			"!\n ;",
			DfaTestHelpers.repeatChar('a', 260) + ";"
		};
		for (String s : compCases) {
			assertEagerByteParity(compSkip, s, flagsAll, 0, 1, 0);
			assertEagerByteParity(compSkipHi, s, flagsAll, 0, 1, 0);
			assertEagerByteParity(compHid, s, flagsHid, 0, 1, 0);
		}
		assertEagerByteParity(compSkip, "alpha;", flagsAll, 0, 16384, 0);

		// 3. Dispatch 0: General (emitHidden=true, direct & compressed, leadingSpaceTabOnly) — hits FlatLexerByteTableSupport lines 313-427!
		FlatLexerTable genDirEmit = buildEagerTable(dfa, true, false, 0L, true, wsFull, 1, true, hidEmit, true);
		FlatLexerTable genCompEmit = buildEagerTable(dfa, false, false, 0L, true, wsFull, 1, false, hidEmit, false);
		FlatLexerTable genDirSpTab = buildEagerTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false);
		String[] genCases = {
			" alpha   xyz 123 ; \n @beta %skip #hid $ch5 != ^xxx ;",
			"  \n\r\n  alpha ;",
			" \u00E9 ;",
			"alpha\u00E9 ;",
			"!? ;",
			DfaTestHelpers.repeatChar('a', 260) + ";"
		};
		for (String s : genCases) {
			assertEagerByteParity(genDirEmit, s, flagsAll, -1, 1, 0);
			assertEagerByteParity(genCompEmit, s, flagsAll, -1, 1, 0);
			assertEagerByteParity(genDirEmit, s, flagsAll, 0, 1, 0);
			assertEagerByteParity(genDirSpTab, s, 0, 0, 1, 0);
		}
		assertEagerByteParity(genDirEmit, "alpha;", flagsAll, -1, 16384, 0);

		// 4. Keyword table null -> STOP_SLOW in DirectSpaceTab, CompressedExt, General, and handleComplexToken
		DFA noKwDfa = DfaTestHelpers.createLexerDfa(24);
		FlatLexerTable noKwDir = buildEagerTable(noKwDfa, true, true, wsSpTab, true, 0L, -1, true, 0, false);
		FlatLexerTable noKwComp = buildEagerTable(noKwDfa, false, false, wsFull, true, 0L, -1, true, 0, false);
		FlatLexerTable noKwGen = buildEagerTable(noKwDfa, true, false, 0L, true, wsFull, 1, true, hidEmit, false);
		assertEagerByteParity(noKwDir, "alpha;", flagsAll, 0, 1, 0);
		assertEagerByteParity(noKwComp, "alpha;", flagsAll, 0, 1, 0);
		assertEagerByteParity(noKwGen, "alpha;", flagsAll, -1, 1, 0);

		// Direct handleComplexToken edge cases: WALK_NON_ASCII_START without TFLAG_HAS_NON_ASCII,
		// KIND_PLAIN_KEYWORD with null kwTable, eager & line-free overflow, packNonPlain negative return
		byte[] bHi = "\u00E9".getBytes(StandardCharsets.ISO_8859_1);
		LexerATNSimulator sim = new LexerATNSimulator(noKwDfa.atnStartState.atn);
		long[] out = new long[8];
		int baseEager = (0 << 23) | (flagsAll << 12) | 1;
		long noHiStop = FlatLexerByteScanner.handleComplexToken(noKwDir, bHi, out, sim, 1L << 32, baseEager, FlatLexerTable.WALK_NON_ASCII_START);
		assertEquals(FlatLexerTable.STOP_MISS, DfaTestHelpers.stopOf(noHiStop));
		long kwNullStop = FlatLexerByteScanner.handleComplexToken(noKwDir, "alpha".getBytes(StandardCharsets.ISO_8859_1),
			out, sim, 5L << 32, baseEager, (5L << 32) | 4L);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(kwNullStop));
		// Multiline KIND_PLAIN overflow (len >= 256) in handleComplexToken
		byte[] bigQuote = ("\"" + DfaTestHelpers.repeatChar('a', 260) + "\"").getBytes(StandardCharsets.ISO_8859_1);
		long bigOv = FlatLexerByteScanner.handleComplexToken(dirTbl, bigQuote, out, new LexerATNSimulator(atn),
			((long) bigQuote.length) << 32, baseEager, FlatLexerTableSupport.encodeComplexInput(8, FlatLexerTable.WALK_LINE_BREAK));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(bigOv));
		// Non-plain 1-char terminal '\r' in line-free mode
		long lfNonPlain = FlatLexerByteScanner.handleComplexToken(dirTbl, "\r;".getBytes(StandardCharsets.ISO_8859_1),
			out, new LexerATNSimulator(atn), 2L << 32, baseEager | FlatLexerTable.CHUNK_LINE_FREE,
			FlatLexerTableSupport.encodeComplexInput(dirTbl.startTrans['\r'], FlatLexerTable.WALK_LINE_BREAK));
		assertEquals(1, (int) (lfNonPlain >>> 32));
		// keepEnc > 1 -> STOP_SLOW in eager FlatLexerByteScanner.scanPage
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerByteScanner.scanPage(dirTbl, ";".getBytes(StandardCharsets.ISO_8859_1), 1L << 32, out,
				new LexerATNSimulator(atn), FlatLexerTable.packPageParams(0, 8, flagsAll, 1))));
	}

	@Test
	public void testByteTableSupportAndByteScannerRemainingBranches() {
		ATN atn = DfaTestHelpers.createLexerDfa(16).atnStartState.atn;
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DfaTestHelpers.DfaStateFactory(800).addLexerState(dfa, 0, null, false);
		dfa.s0.set(s0);

		// Build a compressed table with:
		//  - fastSkipLo = ' ' (NOT '\r', NOT '\n'), skipCrFree = true -> hits L110 (trailing " "), L111 (" \r" crFree)!
		//  - startTrans['\n'] = 2 (edge > 0 on '\n' -> hits L178 in CompressedExt and L597 in DirectSpaceTab!)
		//  - state 2: plain accept on '\n'
		//  - state 3 -> state 4 (pure intermediate, NEEDS_META_BIT == 0!) -> state 5 (accept): 3-char "xyz" -> hits walkCompressed L250!
		//  - state 6: KIND_CHANNEL(ch = 0) via '#' -> matches keepChannel == 0 -> hits L193 #716 and L454 #958!
		//  - state 7: sealed self-loop 'a'+ -> 260-byte token with safeCoords == true -> hits L640!
		short[] st = new short[128];
		Arrays.fill(st, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[8 * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[8];
		long[] sm = new long[16];
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		st['\n'] = 2;
		st['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 2);
		raw[(2 << 7) | 'q'] = 2;
		// 3-char token "xyz" (state 3 -> state 4 -> state 5) where state 4 has KIND_NONE and no self-loop!
		st['x'] = 3;
		raw[(3 << 7) | 'y'] = 4;
		raw[(4 << 7) | 'z'] = 5;
		meta[5] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR);
		// KIND_CHANNEL with channel 0 (== keepChannel 0) via '#' [0-9]*
		st['#'] = 6;
		meta[6] = DfaTestHelpers.metaChannel(3, 0, FlatLexerTable.FLAG_EOF_ERROR);
		raw[(6 << 7) | '0'] = 6;
		// Sealed self-loop 'a'+
		st['a'] = (short) (FlatLexerTable.START_SELF_LOOP_BASE + 7);
		meta[7] = DfaTestHelpers.metaPlain(4,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[(7 << 1) | 1] = 1L << ('a' - 64);
		st[';'] = (short) -(5 + 2);

		long spOnly = 1L << ' ';
		FlatLexerTable compTbl = DfaTestHelpers.buildFlatTable(dfa, s0, false, 8, st, raw, meta, sm,
			spOnly, true, false, 0L, -1, true, 0);
		FlatLexerTable dirTbl = DfaTestHelpers.buildFlatTable(dfa, s0, true, 8, st, raw, meta, sm,
			(1L << ' ') | (1L << '\t'), true, true, 0L, -1, true, 0);
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[32];
		int flagsAll = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int paramsKeep0 = FlatLexerTable.packPageParams(0, 32, flagsAll, 0);

		// 1. FlatLexerByteScanner.scanPage L446 (pos < 0 and pos > limit with outLimit = 0)
		int zeroLim = FlatLexerTable.packPageParams(0, 0, flagsAll, 0);
		byte[] abc = "abc".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		assertEquals(FlatLexerTable.STOP_FULL, DfaTestHelpers.stopOf(
			FlatLexerByteScanner.scanPage(dirTbl, abc, (3L << 32) | (-1 & 0xFFFFFFFFL), out, sim, zeroLim)));
		assertEquals(FlatLexerTable.STOP_FULL, DfaTestHelpers.stopOf(
			FlatLexerByteScanner.scanPage(dirTbl, abc, (3L << 32) | 5L, out, sim, zeroLim)));

		// 2. FlatLexerByteScanner.scanChunkDirectSpaceTab L597 (t == '\n' with edge > 0) & L640 (safeCoords len >= 256)
		byte[] nlDir = "\nq;".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		assertTrue(DfaTestHelpers.countOf(
			FlatLexerByteScanner.scanPage(dirTbl, nlDir, ((long) nlDir.length) << 32, out, sim, paramsKeep0)) >= 2);
		byte[] longDir = DfaTestHelpers.repeatChar('a', 260).getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(
			FlatLexerByteScanner.scanPage(dirTbl, longDir, ((long) longDir.length) << 32, out, sim, paramsKeep0)));

		// 3. FlatLexerByteTableSupport.scanChunkCompressedExt:
		//    - L110 (trailing single space at EOF: " ")
		//    - L111 (" \r" with extCrFree == true!)
		//    - L178 ("\nq;" with st['\n'] > 0!)
		//    - L193 #716 ("#0;" KIND_CHANNEL ch=0 == keepChannel=0!)
		//    - FlatLexerByteScanner.walkCompressed L250 ("xyz;" pure intermediate state 4 with NEEDS_META_BIT == 0!)
		byte[] extCases = " \r;\nq;#0;xyz; ".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rExt = FlatLexerByteScanner.scanPage(compTbl, extCases, ((long) extCases.length) << 32, out, sim, paramsKeep0);
		assertTrue("Expected emitted tokens from compressed ext", DfaTestHelpers.countOf(rExt) >= 5);

		// 4. FlatLexerByteTableSupport.scanChunkGeneral L454 #958 ("#0;" KIND_CHANNEL ch=0 == keepChannel=0!)
		int genHdr = (0 << 23) | (32 << 14) | FlatLexerTable.CHUNK_SAFE_COORDS | (flagsAll << 12) | 1; // keepChannel = 0
		byte[] genCh0 = "#0;".getBytes(StandardCharsets.ISO_8859_1);
		sim.syncFastLinePos(1, 0);
		long rGen = FlatLexerByteTableSupport.scanPageGeneral(compTbl, genCh0, ((long) genCh0.length) << 32, out, sim, genHdr);
		assertEquals(2, DfaTestHelpers.countOf(rGen));

		// 5. FlatLexerByteScanner L640: safeCoords == false (limit == 1<<19) with NO overflow on 1st token ";"!
		byte[] bigBytes = new byte[1 << 19];
		Arrays.fill(bigBytes, (byte) ';');
		sim.syncFastLinePos(1, 0);
		int oneTokParams = FlatLexerTable.packPageParams(0, 1, flagsAll, 0);
		assertEquals(1, DfaTestHelpers.countOf(
			FlatLexerByteScanner.scanPage(dirTbl, bigBytes, ((long) bigBytes.length) << 32, out, sim, oneTokParams)));
	}
}
