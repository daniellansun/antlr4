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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Lock-step parity and branch coverage suite for
 * {@link FlatLexerByteLineFreeScanner} and {@link FlatLexerLineFreeScanner}
 * across all three dispatch tiers ({@code DirectSpaceTab},
 * {@code CompressedExt}, and {@code General}), covering exclusion self-loops
 * ({@code PEEL_LEN}, non-ASCII, LF/CR, {@code DESC_CTRL_RANGE}), keywords,
 * {@code FLAG_SEALED_EXIT}, {@code emitHidden}, non-ASCII sidecar dispatch,
 * and EOF/complex-token fallbacks.
 */
public class TestCovDfaByteAndStringLineFreeScanners {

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
			@Override public String getGrammarFileName() { return "LfKw.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		new CommonTokenStream(lex).fill();
		assertNotNull(LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static long charMask(char... chars) {
		long m = 0L;
		for (char c : chars) {
			m |= 1L << c;
		}
		return m;
	}

	private static FlatLexerTable buildRichTable(DFA dfa, boolean direct, boolean spaceTabOnly,
												 long skipLo, boolean skipCrFree,
												 long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord,
												 boolean withNonAscii, boolean s1EofErr)
	{
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(400).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 14; // 1..13
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 3];

		meta[1] = s1EofErr ? FlatLexerTable.FLAG_EOF_ERROR : 0;

		// 1-char horizontal plain ';' and 1-char LF plain '\n'
		startTrans[';'] = (short) -(TOK_SEMI + 2);
		startTrans['\n'] = (short) -(FlatLexerTable.START_PLAIN_LF_BASE + TOK_NL);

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

		// State 7: KIND_CHANNEL (ch=5 > 3!) via '$' [a-z]*
		startTrans['$'] = 7;
		meta[7] = DfaTestHelpers.metaChannel(TOK_HID, 5, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) raw[(7 << 7) | c] = 7;

		// State 8: exclusion self-loop with LF|CR self-loop (stops on '"') via '"' ... '"' -> terminal 11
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
		raw[(8 << 7) | '"'] = (short) -(11 + 1); // accept terminal 11

		// State 9: exclusion self-loop with DESC_CTRL_RANGE (stops on [0..31] + '\'') via '\'' ... '\'' -> terminal 11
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

		// State 10: non-exclusion self-loop + FLAG_SEALED_EXIT via '^' [x]*
		startTrans['^'] = 10;
		meta[10] = DfaTestHelpers.metaPlain(TOK_OP,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[10 << 1] = 0L;
		sm[(10 << 1) | 1] = 1L << ('x' - 64);

		// State 11: plain terminal
		meta[11] = DfaTestHelpers.metaPlain(TOK_STR, FlatLexerTable.FLAG_EOF_ERROR);

		// State 12: non-accepting -> '=' terminal 11, '?' EDGE_MISS, 'q' -> State 13 (non-meta non-accepting!)
		startTrans['!'] = 12;
		meta[12] = FlatLexerTable.FLAG_EOF_ERROR;
		raw[(12 << 7) | '='] = (short) -(11 + 1);
		raw[(12 << 7) | '?'] = FlatLexerTable.EDGE_MISS;
		raw[(12 << 7) | 'q'] = 13;

		// State 13: no meta kind, no self-loop (exercises NEEDS_META_BIT == 0 path in compressed walk!)
		meta[13] = 0;
		raw[(13 << 7) | '='] = (short) -(11 + 1);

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
		// Attach matching EF8 NonAsciiSidecar: [128..255] -> state 11 (terminal) from start state 1, state 10 -> terminal 11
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

	private static void assertLineFreeParity(FlatLexerTable tbl, String input, int flags, int keepChannel) {
		ATN atn = tbl.owner.atnStartState.atn;
		byte[] bytes = input.getBytes(StandardCharsets.ISO_8859_1);
		long[] outStr = new long[128];
		long[] outByte = new long[128];
		int params = FlatLexerTable.packPageParams(0, 128, flags, keepChannel) | Integer.MIN_VALUE;

		long resStr = FlatLexerLineFreeScanner.scanPage(tbl, input, outStr, 0, new LexerATNSimulator(atn), params);
		long resByte = FlatLexerByteLineFreeScanner.scanPage(tbl, bytes, (((long) bytes.length) << 32),
			outByte, new LexerATNSimulator(atn), params);

		assertEquals("Stop mismatch for input=" + Arrays.toString(input.toCharArray()),
			DfaTestHelpers.stopOf(resStr), DfaTestHelpers.stopOf(resByte));
		int cnt = DfaTestHelpers.countOf(resStr);
		assertEquals("Count mismatch for input=" + Arrays.toString(input.toCharArray()),
			cnt, DfaTestHelpers.countOf(resByte));
		assertEquals("NextPos mismatch for input=" + Arrays.toString(input.toCharArray()),
			(int) (resStr >>> 32), (int) (resByte >>> 32));
		for (int i = 0; i < cnt; i++) {
			assertEquals("Record[" + i + "] mismatch", outStr[i], outByte[i]);
		}
	}

	@Test
	public void testDirectSpaceTabCompressedExtAndGeneralLineFreeParity() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flagsAll = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int flagsHid = FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		long wsSpTab = charMask(' ', '\t');
		long wsFull = charMask(' ', '\t', '\r', '\n');
		int hidEmit = ((TOK_HID + 1) << 2) | 1;

		// 0. keepEnc > 1 -> STOP_SLOW on both String and byte line-free scanPage
		FlatLexerTable dirTbl = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		int badKeep = FlatLexerTable.packPageParams(0, 16, flagsAll, 1) | Integer.MIN_VALUE; // keepEnc == 2 > 1
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerLineFreeScanner.scanPage(dirTbl, ";", new long[16], 0, new LexerATNSimulator(atn), badKeep)));
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerByteLineFreeScanner.scanPage(dirTbl, new byte[] { ';' }, 1L << 32, new long[16], new LexerATNSimulator(atn), badKeep)));

		// 1. Dispatch 1: DirectSpaceTab (direct=true, spaceTabOnly=true, keepChannel=0)
		//    AND with TFLAG_HAS_NON_ASCII=true & false, s1EofErr=true & false!
		FlatLexerTable dirNonAscii = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, true, true);
		FlatLexerTable dirNoEofErr = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, false);
		String[] dirCases = {
			"",
			"  \t alpha xyz 123 ; \n @beta %skip #hid != !q= ^xxx ;",
			"\"" + DfaTestHelpers.repeatChar('a', 30) + "\n\r\u00E9\" ;", // exclusion peel >24 + LF/CR + non-ASCII!
			"\"a\nb\" \"c\rd\" \"\u00E9\" ;",                               // exclusion early LF, CR, non-ASCII inside peel!
			"'" + DfaTestHelpers.repeatChar('b', 30) + "' ;",              // DESC_CTRL_RANGE exclusion!
			"\u00E9 ;",                                                    // non-ASCII start
			"alpha\u00E9 ;",                                               // START_SELF_LOOP_BASE followed by non-ASCII
			"^xx\u00E9 ;",                                                 // sealed exit followed by non-ASCII
			"!? ;",                                                        // EDGE_MISS -> STOP_MISS
			"!x ;",                                                        // EDGE_ERROR accept==0 -> WALK_SLOW -> STOP_SLOW
			"; %trailing",                                                 // KIND_SKIP at exact EOF
			"   \t  "                                                      // skipSpaceTab hitting limit -> -1L
		};
		for (String s : dirCases) {
			assertLineFreeParity(dirTbl, s, flagsAll, 0);
			assertLineFreeParity(dirNonAscii, s, flagsAll, 0);
			assertLineFreeParity(dirNoEofErr, s, flagsAll, 0);
		}

		// 2. Dispatch 2: CompressedExt (direct=false, fastSkipLo != 0 & fastHiddenLo != 0, keepChannel=0)
		FlatLexerTable compSkip = buildRichTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, false, true);
		FlatLexerTable compSkipNonAscii = buildRichTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, true, true);
		FlatLexerTable compHid = buildRichTable(dfa, false, false, 0L, true, wsFull, 1, false, hidEmit, false, true);
		String[] compCases = {
			" alpha xyz 123 ; @beta %skip #hid != !q= ^xxx ;",
			"  \n\r\n  alpha ;",
			"  \t  ",                                                       // leading run to EOF -> STOP_EOF
			" \u00E9 ;",                                                    // single space before non-ASCII
			"\"" + DfaTestHelpers.repeatChar('a', 30) + "\n\u00E9\" ;",     // compressed exclusion peel >24 + LF + non-ASCII
			"\"a\nb\" \"c\rd\" \"\u00E9\" ;",                               // compressed exclusion early stops
			"'" + DfaTestHelpers.repeatChar('b', 30) + "' ;",               // compressed DESC_CTRL_RANGE
			"alpha\u00E9 ;",
			"^xx\u00E9 ;",
			"!? ;",
			"!x ;",
			"!q",                                                           // NEEDS_META_BIT==0 hitting EOF!
			"; %trailing"
		};
		for (String s : compCases) {
			assertLineFreeParity(compSkip, s, flagsAll, 0);
			assertLineFreeParity(compSkipNonAscii, s, flagsAll, 0);
			assertLineFreeParity(compHid, s, flagsHid, 0);
		}

		// 3. Dispatch 0: General (emitHidden=true with keepChannel=-1, direct & compressed, leadingSpaceTabOnly & hasExt)
		FlatLexerTable genDirectEmit = buildRichTable(dfa, true, false, 0L, true, wsFull, 1, true, hidEmit, true, true);
		FlatLexerTable genCompEmit = buildRichTable(dfa, false, false, 0L, true, wsFull, 1, false, hidEmit, false, true);
		FlatLexerTable genDirectNoSkip = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		FlatLexerTable genCompNoExt = buildRichTable(dfa, false, false, 0L, true, 0L, -1, true, 0, true, true);
		String[] genCases = {
			" alpha   xyz 123 ; \n @beta %skip #hid $ch5 != !q= ^xxx ;",
			"  \n\r\n  alpha ;",
			" \u00E9 ;",
			"   ",
			"alpha\u00E9 ;",
			"!? ;",
			"!x ;"
		};
		for (String s : genCases) {
			assertLineFreeParity(genDirectEmit, s, flagsAll, -1); // emitHidden == true, direct
			assertLineFreeParity(genCompEmit, s, flagsAll, -1);   // emitHidden == true, compressed
			assertLineFreeParity(genDirectNoSkip, s, 0, 0);       // flags == 0 -> General with direct
			assertLineFreeParity(genCompNoExt, s, flagsAll, 0);   // no fastSkip/fastHidden -> General compressed
			assertLineFreeParity(genDirectEmit, s, flagsAll, 0);  // hasExt with direct -> General!
		}

		// 4. Keyword table null -> STOP_SLOW in ALL 3 dispatch tiers on both String and byte line-free scanners
		DFA noKwDfa = DfaTestHelpers.createLexerDfa(24);
		FlatLexerTable noKwDir = buildRichTable(noKwDfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		FlatLexerTable noKwComp = buildRichTable(noKwDfa, false, false, wsFull, true, 0L, -1, true, 0, false, true);
		FlatLexerTable noKwGen = buildRichTable(noKwDfa, true, false, 0L, true, wsFull, 1, true, hidEmit, false, true);
		assertNull(noKwDir.resolveKeywordTable());
		assertLineFreeParity(noKwDir, "alpha;", flagsAll, 0);
		assertLineFreeParity(noKwComp, "alpha;", flagsAll, 0);
		assertLineFreeParity(noKwGen, "alpha;", flagsAll, -1);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerByteLineFreeScanner.scanPage(noKwDir, "alpha;".getBytes(StandardCharsets.ISO_8859_1),
				6L << 32, new long[16], new LexerATNSimulator(noKwDfa.atnStartState.atn),
				FlatLexerTable.packPageParams(0, 16, flagsAll, 0) | Integer.MIN_VALUE)));
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerByteLineFreeScanner.scanPage(noKwComp, "alpha;".getBytes(StandardCharsets.ISO_8859_1),
				6L << 32, new long[16], new LexerATNSimulator(noKwDfa.atnStartState.atn),
				FlatLexerTable.packPageParams(0, 16, flagsAll, 0) | Integer.MIN_VALUE)));
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(
			FlatLexerByteLineFreeScanner.scanPage(noKwGen, "alpha;".getBytes(StandardCharsets.ISO_8859_1),
				6L << 32, new long[16], new LexerATNSimulator(noKwDfa.atnStartState.atn),
				FlatLexerTable.packPageParams(0, 16, flagsAll, -1) | Integer.MIN_VALUE)));
	}

	@Test
	public void testLineFreeCoordinateOverflowExclusionSingleFlagAndEdgeBranches() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flagsAll = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int flagsSkip = FlatLexerTable.FLAG_SKIP_ELIGIBLE;
		long wsSpTab = charMask(' ', '\t');
		long wsNoCr = charMask(' ', '\t', '\n');
		long wsFull = charMask(' ', '\t', '\r', '\n');
		int hidEmit = ((TOK_HID + 1) << 2) | 1;

		FlatLexerTable dirTbl = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		FlatLexerTable compTbl = buildRichTable(dfa, false, false, wsNoCr, false, 0L, -1, true, 0, false, false);
		FlatLexerTable genTbl = buildRichTable(dfa, true, false, 0L, true, wsNoCr, 1, false, hidEmit, false, false);
		FlatLexerTable genSpaceTab = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);

		// 1. Line-free coordinate overflow (len >= 1 << 24 with !safeCoords because limit >= 1 << 24)
		//    across ALL 3 dispatch tiers on BOTH FlatLexerByteLineFreeScanner and FlatLexerLineFreeScanner!
		int bigLen = (1 << 24) + 2;
		byte[] bigBytes = new byte[bigLen];
		Arrays.fill(bigBytes, (byte) 'a');
		bigBytes[0] = ';'; // token 0 has len=1 with !safeCoords (FALSE branch); token 1 has len=(1<<24)+1 (STOP_OVERFLOW)!
		String bigStr = new String(bigBytes, StandardCharsets.ISO_8859_1);
		long[] out = new long[16];
		int pSkip = FlatLexerTable.packPageParams(0, 16, flagsAll, 0);
		int pEmit = FlatLexerTable.packPageParams(0, 16, flagsAll, -1);

		// DirectSpaceTab byte & String
		long bDir = FlatLexerByteLineFreeScanner.scanPage(dirTbl, bigBytes, ((long) bigLen) << 32, out, new LexerATNSimulator(atn), pSkip);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(bDir));
		assertEquals(1, DfaTestHelpers.countOf(bDir));
		long sDir = FlatLexerLineFreeScanner.scanPage(dirTbl, bigStr, out, 0, new LexerATNSimulator(atn), pSkip);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(sDir));
		assertEquals(1, DfaTestHelpers.countOf(sDir));

		// CompressedExt byte & String (direct helper exercises FlatLexerLineFreeScanner.scanChunkCompressedExt even when USE_CHAR_CHUNK == true!)
		long bComp = FlatLexerByteLineFreeScanner.scanPage(compTbl, bigBytes, ((long) bigLen) << 32, out, new LexerATNSimulator(atn), pSkip);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(bComp));
		assertEquals(1, DfaTestHelpers.countOf(bComp));
		int compHeader = (pSkip & 0x7FFFF000) | (pSkip & 0xFFF) | FlatLexerTable.CHUNK_LINE_FREE
			| ((compTbl.resolveFastModeByte(flagsAll, pSkip & 0xFFF) & 0x7) << 8);
		long sComp = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(compTbl, bigStr, out, 0, new LexerATNSimulator(atn), compHeader);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(sComp));
		assertEquals(1, DfaTestHelpers.countOf(sComp));

		// General byte & String
		long bGen = FlatLexerByteLineFreeScanner.scanPage(genTbl, bigBytes, ((long) bigLen) << 32, out, new LexerATNSimulator(atn), pEmit);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(bGen));
		assertEquals(1, DfaTestHelpers.countOf(bGen));
		long sGen = FlatLexerLineFreeScanner.scanPage(genTbl, bigStr, out, 0, new LexerATNSimulator(atn), pEmit);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(sGen));
		assertEquals(1, DfaTestHelpers.countOf(sGen));

		// Also cover FlatLexerTableSupport & FlatLexerByteScanner handleComplexToken line-free STOP_OVERFLOW (len >= 1 << 24)!
		// Token 1 is '@' + (1<<24) 'a's -> walkCompressed returns acceptPos = 1 + (1<<24) -> len >= 1<<24!
		bigBytes[0] = '@';
		String bigAtStr = new String(bigBytes, StandardCharsets.ISO_8859_1);
		long sComplexOv = FlatLexerTableSupport.handleComplexToken(
			compTbl, bigAtStr, out, new LexerATNSimulator(atn),
			(0L << 32) | FlatLexerTable.CHUNK_LINE_FREE | (flagsAll << 12) | 1,
			FlatLexerTableSupport.encodeComplexInput(compTbl.startTrans['@'], ((long) bigLen << 32) | 4L));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(sComplexOv));
		long bComplexOv = FlatLexerByteScanner.handleComplexToken(
			compTbl, bigBytes, out, new LexerATNSimulator(atn),
			((long) bigLen) << 32,
			FlatLexerTable.CHUNK_LINE_FREE | (flagsAll << 12) | 1,
			FlatLexerTableSupport.encodeComplexInput(compTbl.startTrans['@'], ((long) bigLen << 32) | 4L));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(bComplexOv));

		// 2. safeBit bounds (pos > limit), zero-capacity outLimit (outOff == outLimit), CR-not-free leading bail,
		//    KIND_CHANNEL with !hiddenEligible / matching keepChannel, and General leadingSpaceTabOnly trailing spaces to EOF!
		int zeroOut = FlatLexerTable.packPageParams(0, 0, flagsAll, 0);
		assertEquals(0, DfaTestHelpers.countOf(
			FlatLexerByteLineFreeScanner.scanPage(compTbl, new byte[] { ';' }, (1L << 32) | 5L, out, new LexerATNSimulator(atn), pSkip)));
		assertEquals(0, DfaTestHelpers.countOf(
			FlatLexerLineFreeScanner.scanPage(compTbl, ";", out, 5, new LexerATNSimulator(atn), pSkip)));
		assertEquals(0, DfaTestHelpers.countOf(
			FlatLexerByteLineFreeScanner.scanPage(compTbl, new byte[] { ';' }, 1L << 32, out, new LexerATNSimulator(atn), zeroOut)));

		// Leading ' ' followed by '\r' (extCrFree == false), '\n' at start, single ' ' at EOF, #hid with !hiddenEligible and keepChannel=0/1
		assertLineFreeParity(compTbl, " \r; \n; ", flagsSkip, 0);
		assertLineFreeParity(compTbl, "#hid;", flagsSkip, 0);
		assertLineFreeParity(compTbl, "#hid", flagsAll, 0); // acceptPos == limit && !eofErr
		assertLineFreeParity(genTbl, " \r; \n; #hid;", flagsSkip, 0);
		assertLineFreeParity(genTbl, "#hid", flagsAll, 0);
		// General leadingSpaceTabOnly (keepChannel=-1 with skip-only space/tab): trailing spaces hit skipSpaceTab < 0!
		assertLineFreeParity(genSpaceTab, "   \t  ", flagsAll, -1);

		// 3. FlatLexerLineFreeScanner exclusion self-loop with ONLY FLAG_LF_SELF_LOOP (no CR) vs ONLY FLAG_CR_SELF_LOOP (no LF)
		FlatLexerTable lfOnlyExcl = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		lfOnlyExcl.stateMeta[8] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		long lo8LfOnly = ~((1L << '"') | (1L << '\r'));
		lfOnlyExcl.selfMasks[lfOnlyExcl.selfMasks.length - 1 - 8] =
			FlatLexerExclusionScanner.extractExclusionStops(lo8LfOnly, ~0L) | FlatLexerExclusionScanner.DESC_NON_ASCII;
		assertLineFreeParity(lfOnlyExcl, "\"a\rb\" \"a\nb\";", flagsAll, 0);
		FlatLexerTable crOnlyExcl = buildRichTable(dfa, true, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		crOnlyExcl.stateMeta[8] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		long lo8CrOnly = ~((1L << '"') | (1L << '\n'));
		crOnlyExcl.selfMasks[crOnlyExcl.selfMasks.length - 1 - 8] =
			FlatLexerExclusionScanner.extractExclusionStops(lo8CrOnly, ~0L) | FlatLexerExclusionScanner.DESC_NON_ASCII;
		assertLineFreeParity(crOnlyExcl, "\"a\nb\" \"a\rb\";", flagsAll, 0);
		// General compressed with fastSkipLo != 0 & fastHiddenLo != 0
		FlatLexerTable genFull = buildRichTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, false, true);
		assertLineFreeParity(genFull, " \t; %skip", flagsSkip, -1);

		// 4. Remaining line-free precision branches:
		//    - wsNoCr with extCrFree == true + " \r;" (hits c == '\r' && extCrFree == true in Byte & String CompressedExt/General!)
		//    - KIND_CHANNEL with channel == 0 == keepChannel (hits ch != keepChannel FALSE in CompressedExt/General!)
		//    - General compressed leadingSpaceTabOnly (direct=false, spaceTabOnly=true) hits sr >= 0L TRUE & FALSE (L608!)
		//    - Negative pos with limit < pos (-2L << 32 | -1) hits pos >= 0 FALSE in ByteLineFree safeBit safely!
		FlatLexerTable compCrTrue = buildRichTable(dfa, false, false, wsNoCr, true, 0L, -1, true, 0, false, true);
		FlatLexerTable genCrTrue = buildRichTable(dfa, true, false, 0L, true, wsNoCr, 1, true, hidEmit, false, true);
		assertLineFreeParity(compCrTrue, " \r; \n;", flagsAll, 0);
		assertLineFreeParity(genCrTrue, " \r; \n;", flagsAll, 0);
		assertLineFreeParity(genCrTrue, " \r; \n;", flagsAll, -1);
		// Channel 0 token '#abc' with keepChannel == 0 -> ch == keepChannel -> falls through to complex token!
		FlatLexerTable ch0Comp = buildRichTable(dfa, false, false, wsFull, true, 0L, -1, true, 0, false, true);
		ch0Comp.stateMeta[6] = DfaTestHelpers.metaChannel(TOK_HID, 0, FlatLexerTable.FLAG_EOF_ERROR);
		assertLineFreeParity(ch0Comp, "#abc;", flagsAll, 0);
		FlatLexerTable ch0Gen = buildRichTable(dfa, true, false, 0L, true, wsFull, 1, true, hidEmit, false, true);
		ch0Gen.stateMeta[6] = DfaTestHelpers.metaChannel(TOK_HID, 0, FlatLexerTable.FLAG_EOF_ERROR);
		assertLineFreeParity(ch0Gen, "#abc;", flagsAll, 0);
		// Compressed (direct=false) + spaceTabOnly=true -> dispatches to General WITH CHUNK_LEADING_SPACE_TAB!
		FlatLexerTable compSpaceTabGen = buildRichTable(dfa, false, true, wsSpTab, true, 0L, -1, true, 0, false, true);
		assertLineFreeParity(compSpaceTabGen, "  \t ;", flagsAll, 0);
		assertLineFreeParity(compSpaceTabGen, "  \t  ", flagsAll, 0);
		// Negative pos with limit < pos (-2L << 32 | (-1 & 0xFFFFFFFFL)) -> pos >= 0 FALSE, immediate STOP_EOF!
		long negPosRes = FlatLexerByteLineFreeScanner.scanPage(dirTbl, new byte[0], (-2L << 32) | 0xFFFFFFFFL,
			out, new LexerATNSimulator(atn), pSkip);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(negPosRes));
	}
}
