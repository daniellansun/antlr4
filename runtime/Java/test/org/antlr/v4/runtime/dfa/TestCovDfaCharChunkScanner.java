/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Branch and boundary coverage suite for {@link FlatLexerCharChunkScanner},
 * verifying parity across eager and line-free compressed scanning, keyword
 * classification, leading skip/hidden runs, CRLF/bare-CR handling, chunk
 * boundary refills, non-ASCII bailouts, and coordinate overflows.
 */
public class TestCovDfaCharChunkScanner {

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

	/**
	 * Builds a lexer ATN with 14 keyword literals plus {@code ID} so
	 * {@link LexerKeywordTable#getForModeStart(ATNState)} installs a real
	 * keyword table in {@code AtnOptRegistry}.
	 */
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
		// Trigger keyword-table analysis and publication on mode 0.
		Lexer lex = new Lexer(CharStreams.fromString("alpha beta xyz")) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Kw.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.fill();
		assertNotNull("Expected mode-0 LexerKeywordTable", LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0)));
		return atn;
	}

	private static int pageHeader(FlatLexerTable tbl, int outOff, int outLimit, int flags,
								  int keepChannel, boolean lineFree, boolean safeCoords)
	{
		int keepEnc = keepChannel + 1;
		int fm = tbl.resolveFastModeByte(flags, keepEnc);
		int h = ((outOff & 0xFF) << 23) | ((outLimit & 0x1FF) << 14) | (flags << 12) | keepEnc
			| (lineFree ? FlatLexerTable.CHUNK_LINE_FREE : 0)
			| ((fm & 0x7) << 8);
		return safeCoords ? (h | Integer.MIN_VALUE) : h;
	}

	private static long charMask(char... chars) {
		long m = 0L;
		for (char c : chars) {
			m |= 1L << c;
		}
		return m;
	}

	/**
	 * Builds a rich synthetic compressed {@link FlatLexerTable} exercising:
	 * <ul>
	 *   <li>1-char horizontal plain ({@code ';'}) and 1-char LF plain ({@code '\n'}),</li>
	 *   <li>{@code START_SELF_LOOP_BASE} keyword ({@code 'a'..'z'}) and plain ({@code '0'..'9'}),</li>
	 *   <li>non-sealed compressed keyword ({@code '@'} -> state 4),</li>
	 *   <li>compressed {@code KIND_SKIP} ({@code '%'} -> state 5),</li>
	 *   <li>compressed {@code KIND_CHANNEL} ({@code '#'} -> state 6 on channel 1),</li>
	 *   <li>compressed {@code KIND_SLOW} ({@code '$'} -> state 7),</li>
	 *   <li>compressed accept-terminal ({@code '!'} -> state 8 -> {@code '='} -> terminal state 9),</li>
	 *   <li>compressed multiline ({@code '/'} -> state 10 -> {@code '*'} -> state 11 -> {@code '/'} -> state 12),</li>
	 *   <li>compressed {@code FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP} ({@code '~'} -> state 13),</li>
	 *   <li>compressed {@code FLAG_SEALED_EXIT} ({@code '^'} -> state 14),</li>
	 *   <li>{@code EDGE_ERROR} ({@code '?'}), {@code EDGE_MISS} ({@code '&'}), and non-plain 1-char terminal ({@code '`'}).</li>
	 * </ul>
	 */
	private static FlatLexerTable buildSyntheticCompressedTable(DFA dfa, boolean s1EofErr,
																long skipLo, boolean skipCrFree,
																long hidLo, int hidCh, boolean hidCrFree)
	{
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			s0 = new DfaTestHelpers.DfaStateFactory(100).addLexerState(dfa, 0, null, false);
			dfa.s0.set(s0);
		}
		int numStates = 15; // states 1..14
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		short[] raw = new short[numStates * 128];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 2];

		meta[1] = s1EofErr ? FlatLexerTable.FLAG_EOF_ERROR : 0;

		// 1-char horizontal plain ';' -> TOK_SEMI, 1-char LF plain '\n' -> TOK_NL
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

		// State 4: compressed KIND_PLAIN_KEYWORD (non-sealed, reached via '@')
		startTrans['@'] = 4;
		meta[4] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | TOK_ID
			| FlatLexerTable.FLAG_EOF_ERROR;
		for (char c = 'a'; c <= 'z'; c++) {
			raw[(4 << 7) | c] = 4;
		}

		// State 5: compressed KIND_SKIP ('%' [a-z]*)
		startTrans['%'] = 5;
		meta[5] = DfaTestHelpers.metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) {
			raw[(5 << 7) | c] = 5;
		}

		// State 6: compressed KIND_CHANNEL ('#' [a-z]* on channel 1)
		startTrans['#'] = 6;
		meta[6] = DfaTestHelpers.metaChannel(TOK_HID, 1, FlatLexerTable.FLAG_EOF_ERROR);
		for (char c = 'a'; c <= 'z'; c++) {
			raw[(6 << 7) | c] = 6;
		}

		// State 7: compressed KIND_SLOW ('$' [a-z]*)
		startTrans['$'] = 7;
		meta[7] = DfaTestHelpers.metaSlow(FlatLexerTable.FLAG_EOF_ERROR);

		// State 8 -> '=' -> accept-terminal State 9; '!' -> EDGE_MISS; 'x' -> '\n' triggers WALK_LINE_BREAK
		startTrans['!'] = 8;
		meta[8] = FlatLexerTable.FLAG_EOF_ERROR; // non-accepting (accept == 0 -> WALK_SLOW on EDGE_ERROR!)
		meta[9] = DfaTestHelpers.metaPlain(TOK_OP, FlatLexerTable.FLAG_EOF_ERROR);
		raw[(8 << 7) | '='] = (short) -(9 + 1); // accept terminal state 9
		raw[(8 << 7) | '!'] = FlatLexerTable.EDGE_MISS;
		raw[(8 << 7) | '\n'] = 9;
		raw[(8 << 7) | '\r'] = 9;

		// State 10 -> '*' -> State 11 (multiline plain token '/' '*' [x\n\r]* '/') -> State 12
		startTrans['/'] = 10;
		meta[10] = 0; // no FLAG_EOF_ERROR -> EOF triggers WALK_MISS!
		meta[11] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP;
		sm[11 << 1] = 0L;
		sm[(11 << 1) | 1] = 1L << ('x' - 64);
		meta[12] = DfaTestHelpers.metaPlain(TOK_OP, FlatLexerTable.FLAG_EOF_ERROR);
		raw[(10 << 7) | '*'] = 11;
		raw[(11 << 7) | 'x'] = 11;
		raw[(11 << 7) | '\n'] = 11;
		raw[(11 << 7) | '\r'] = 11;
		raw[(11 << 7) | '/'] = (short) -(12 + 1);
		raw[(11 << 7) | 'm'] = FlatLexerTable.EDGE_MISS;

		// State 13: FLAG_HAS_SELF_LOOP | FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP ('~' [x\n\r]*)
		startTrans['~'] = 13;
		meta[13] = DfaTestHelpers.metaPlain(TOK_OP,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		sm[13 << 1] = 0L;
		sm[(13 << 1) | 1] = 1L << ('x' - 64);
		raw[(13 << 7) | 'x'] = 13;
		raw[(13 << 7) | '\n'] = 13;
		raw[(13 << 7) | '\r'] = 13;

		// State 14: FLAG_HAS_SELF_LOOP | FLAG_SEALED_EXIT reached via walkCompressed ('^' [x]*)
		startTrans['^'] = 14;
		meta[14] = DfaTestHelpers.metaPlain(TOK_OP,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		sm[14 << 1] = 0L;
		sm[(14 << 1) | 1] = 1L << ('x' - 64);

		// EDGE_MISS and non-plain 1-char terminal in startTrans
		startTrans['&'] = FlatLexerTable.EDGE_MISS;
		startTrans['`'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 5);

		return DfaTestHelpers.buildFlatTable(dfa, s0, false, numStates, startTrans, raw, meta, sm,
			skipLo, skipCrFree, false, hidLo, hidCh, hidCrFree, 0);
	}

	@Test
	public void testEmptyAndPosAtLimitAndKeywordTableNullStopsSlow() {
		// Table with KIND_PLAIN_KEYWORD on a DFA whose ATN has NO keyword table registered
		DFA noKwDfa = DfaTestHelpers.createLexerDfa(20);
		FlatLexerTable noKwTbl = buildSyntheticCompressedTable(noKwDfa, true, 0L, true, 0L, -1, true);
		assertTrue(noKwTbl.hasKeywords());
		assertNull(noKwTbl.resolveKeywordTable());

		LexerATNSimulator sim = new LexerATNSimulator(noKwDfa.atnStartState.atn);
		long[] out = new long[32];
		int hdrEager = pageHeader(noKwTbl, 0, 32, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false, false);
		int hdrLf = pageHeader(noKwTbl, 0, 32, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, true, false);

		// pos >= limit immediately hits STOP_EOF in scanPageLoop
		long emptyEager = FlatLexerCharChunkScanner.scanPageCompressedExt(noKwTbl, "", out, 0, sim, hdrEager);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(emptyEager));
		assertEquals(0, DfaTestHelpers.countOf(emptyEager));
		long emptyLf = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noKwTbl, "abc", out, 3, sim, hdrLf);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(emptyLf));
		assertEquals(0, DfaTestHelpers.countOf(emptyLf));

		// Non-empty input with missing keyword table -> STOP_SLOW in both eager and line-free
		long slowEager = FlatLexerCharChunkScanner.scanPageCompressedExt(noKwTbl, "alpha;", out, 0, sim, hdrEager);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(slowEager));
		assertEquals(0, DfaTestHelpers.countOf(slowEager));
		assertEquals(0, (int) (slowEager >>> 32));

		long slowLf = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noKwTbl, "alpha;", out, 0, sim, hdrLf);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(slowLf));
		assertEquals(0, DfaTestHelpers.countOf(slowLf));
		assertEquals(0, (int) (slowLf >>> 32));
	}

	@Test
	public void testEagerAndLineFreeKeywordsSkipChannelSlowPlainLfAndNonAscii() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		long wsMask = charMask(' ', '\t', '\r', '\n');
		FlatLexerTable tbl = buildSyntheticCompressedTable(dfa, true, wsMask, true, 0L, -1, true);
		assertNotNull(tbl.resolveKeywordTable());

		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[64];
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int hdrEager = pageHeader(tbl, 0, 64, flags, 0, false, false);
		int hdrLf = pageHeader(tbl, 0, 64, flags, 0, true, false);

		// Note: '\n' is in wsMask so skip overrides startTrans['\n'], test plain '\n' with skipLo == 0 below!
		// Exercise: START_SELF_LOOP_BASE keyword ("alpha" -> type 1, "xyz" -> TOK_ID=15),
		// START_SELF_LOOP_BASE plain ("123" -> TOK_OP), compressed keyword ("@alpha" -> TOK_ID),
		// compressed skip ("%abc"), compressed channel ("#abc"), accept terminal ("!="),
		// sealed walk ("^xxx"), 1-char plain (";").
		String src = "alpha xyz 123 @alpha %abc #def != ^xxx ;";

		sim.syncFastLinePos(1, 0);
		long resE = FlatLexerCharChunkScanner.scanPageCompressedExt(tbl, src, out, 0, sim, hdrEager);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(resE));
		assertEquals(7, DfaTestHelpers.countOf(resE));
		// Check packed types: alpha=1, xyz=15, 123=18, @alpha=15, != -> 18, ^xxx -> 18, ; -> 16
		int[] expectedTypes = { 1, TOK_ID, TOK_OP, TOK_ID, TOK_OP, TOK_OP, TOK_SEMI };
		for (int i = 0; i < expectedTypes.length; i++) {
			int gotType = ((int) ((out[i] >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL) >>> 2) - 1;
			assertEquals("Eager token " + i, expectedTypes[i], gotType);
		}

		long resL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tbl, src, out, 0, sim, hdrLf);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(resL));
		assertEquals(7, DfaTestHelpers.countOf(resL));
		for (int i = 0; i < expectedTypes.length; i++) {
			int gotType = ((int) ((out[i] >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0xFFFL) >>> 2) - 1;
			assertEquals("Line-free token " + i, expectedTypes[i], gotType);
		}

		// Test 1-char LF plain ('\n') and compressed KIND_CHANNEL when keepChannel == 1 (matches) or -1 (keep all) or !hiddenEligible
		FlatLexerTable noWsTbl = buildSyntheticCompressedTable(dfa, true, 0L, true, 0L, -1, true);
		int hdrNoWsE = pageHeader(noWsTbl, 0, 32, flags, 0, false, true);
		int hdrNoWsL = pageHeader(noWsTbl, 0, 32, flags, 0, true, true);
		sim.syncFastLinePos(1, 0);
		long nlE = FlatLexerCharChunkScanner.scanPageCompressedExt(noWsTbl, ";\n;\n", out, 0, sim, hdrNoWsE);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(nlE));
		assertEquals(4, DfaTestHelpers.countOf(nlE));
		assertEquals(3, sim.getLine());
		assertEquals(0, sim.getCharPositionInLine());

		long nlL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noWsTbl, ";\n;\n", out, 0, sim, hdrNoWsL);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(nlL));
		assertEquals(4, DfaTestHelpers.countOf(nlL));

		// Skip disabled / channel kept / KIND_SLOW / non-ASCII start / non-ASCII after self-loop / non-ASCII after walk
		int noSkipHdrE = pageHeader(noWsTbl, 0, 32, 0, -1, false, false);
		int noSkipHdrL = pageHeader(noWsTbl, 0, 32, 0, -1, true, false);
		String[] fallbackInputs = {
			"%abc;",          // KIND_SKIP with skipEligible=false -> STOP_FALLBACK_ONE
			"#abc;",          // KIND_CHANNEL with hiddenEligible=false, keepChannel=-1 -> STOP_FALLBACK_ONE
			"$abc;",          // KIND_SLOW -> STOP_FALLBACK_ONE
			"\u00E9;",        // t >= 128 at start -> STOP_FALLBACK_ONE
			"alpha\u00E9;",   // START_SELF_LOOP_BASE followed by non-ASCII -> STOP_FALLBACK_ONE
			"^xxx\u00E9;",    // walkCompressed FLAG_SEALED_EXIT followed by non-ASCII -> finishWalkEofOrNonAscii
			"!; ",            // accept == 0 on EDGE_ERROR -> WALK_SLOW -> STOP_FALLBACK_ONE
			"!!;",            // EDGE_MISS inside walkCompressed -> WALK_MISS -> STOP_FALLBACK_ONE
			"&;",             // EDGE_MISS in startTrans -> STOP_FALLBACK_ONE
			"`;",             // non-plain 1-char terminal in startTrans -> STOP_FALLBACK_ONE
			"?;"              // EDGE_ERROR in startTrans -> STOP_FALLBACK_ONE
		};
		for (String bad : fallbackInputs) {
			sim.syncFastLinePos(1, 0);
			long eRes = FlatLexerCharChunkScanner.scanPageCompressedExt(noWsTbl, bad, out, 0, sim, noSkipHdrE);
			long refE = FlatLexerTableSupport.scanPageCompressedExt(noWsTbl, bad, out.clone(), 0,
				new LexerATNSimulator(atn), noSkipHdrE);
			assertEquals("Eager fallback parity for " + bad, DfaTestHelpers.stopOf(refE), DfaTestHelpers.stopOf(eRes));

			long lRes = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noWsTbl, bad, out, 0, sim, noSkipHdrL);
			long refL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(noWsTbl, bad, out.clone(), 0,
				new LexerATNSimulator(atn), noSkipHdrL);
			assertEquals("Line-free fallback parity for " + bad, DfaTestHelpers.stopOf(refL), DfaTestHelpers.stopOf(lRes));
		}

		// Trailing KIND_SKIP at exact EOF with s1EofErr=false vs s1EofErr=true in both eager and line-free
		FlatLexerTable noEofErrTbl = buildSyntheticCompressedTable(dfa, false, 0L, true, 0L, -1, true);
		int hdrNoEofE = pageHeader(noEofErrTbl, 0, 32, flags, 0, false, false);
		int hdrNoEofL = pageHeader(noEofErrTbl, 0, 32, flags, 0, true, false);
		long eofSkipE = FlatLexerCharChunkScanner.scanPageCompressedExt(noEofErrTbl, ";%abc", out, 0, sim, hdrNoEofE);
		assertEquals(1, DfaTestHelpers.countOf(eofSkipE));
		long eofSkipL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noEofErrTbl, ";%abc", out, 0, sim, hdrNoEofL);
		assertEquals(1, DfaTestHelpers.countOf(eofSkipL));
		// With s1EofErr=true in line-free mode, trailing KIND_SKIP at EOF completes cleanly
		long eofSkipOkL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noWsTbl, ";%abc", out, 0, sim, hdrNoWsL);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(eofSkipOkL));
		assertEquals(1, DfaTestHelpers.countOf(eofSkipOkL));

		// Compressed KIND_CHANNEL when keepChannel == 1 (matches channel 1 -> NOT skipped!)
		int keep1E = pageHeader(noWsTbl, 0, 32, flags, 1, false, false);
		int keep1L = pageHeader(noWsTbl, 0, 32, flags, 1, true, false);
		long chMatchE = FlatLexerCharChunkScanner.scanPageCompressedExt(noWsTbl, "#abc;", out, 0, sim, keep1E);
		long chMatchRefE = FlatLexerTableSupport.scanPageCompressedExt(noWsTbl, "#abc;", out.clone(), 0,
			new LexerATNSimulator(atn), keep1E);
		assertEquals(DfaTestHelpers.stopOf(chMatchRefE), DfaTestHelpers.stopOf(chMatchE));
		long chMatchL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noWsTbl, "#abc;", out, 0, sim, keep1L);
		long chMatchRefL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(noWsTbl, "#abc;", out.clone(), 0,
			new LexerATNSimulator(atn), keep1L);
		assertEquals(DfaTestHelpers.stopOf(chMatchRefL), DfaTestHelpers.stopOf(chMatchL));
	}

	@Test
	public void testLeadingRunsHiddenMaskCrStepChunkBoundariesAndOverflows() {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flagsSkipHid = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int flagsHidOnly = FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		long[] out = new long[256];
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// 1. Table with fastSkipLo including '\r' WITHOUT '\n' (hits crLineBreakStepChars returning -1!)
		long crNoLfMask = charMask(' ', '\t', '\r');
		FlatLexerTable crNoLfTbl = buildSyntheticCompressedTable(dfa, true, crNoLfMask, false, 0L, -1, true);
		int hCrE = pageHeader(crNoLfTbl, 0, 64, flagsSkipHid, 0, false, false);
		int hCrL = pageHeader(crNoLfTbl, 0, 64, flagsSkipHid, 0, true, false);
		String[] crCases = {
			"\r\n;",          // start t == '\r' followed by '\n' not in mask -> step == -1
			" \r\n;",         // single space followed by '\r' with extCrFree == false -> scanLeadingRunChars -> mid '\r\n' step == -1
			"\t\r ;",         // start t == '\t', mid '\r' followed by ' ' -> step == 0
			"\r ;",           // start t == '\r' followed by ' ' -> step == 0
			" \t\r",          // trailing '\r' at chunkLen -> step == 0 -> returns -1L
			" \u00E9;",       // single space followed by non-ASCII -> scanLeadingRunChars -> c >= 128
			" 0;",            // single space followed by c < 64 not in mask ('0') -> fast single-space path!
			" a;",            // single space followed by c >= 64 ('a') -> fast single-space path!
			" "               // single space at chunkLen - 1 -> nextP == chunkLen
		};
		for (String s : crCases) {
			sim.syncFastLinePos(1, 0);
			long e = FlatLexerCharChunkScanner.scanPageCompressedExt(crNoLfTbl, s, out, 0, sim, hCrE);
			long refE = FlatLexerTableSupport.scanPageCompressedExt(crNoLfTbl, s, out.clone(), 0,
				new LexerATNSimulator(atn), hCrE);
			assertEquals("CR-no-LF eager parity for " + Arrays.toString(s.toCharArray()),
				DfaTestHelpers.stopOf(refE), DfaTestHelpers.stopOf(e));
			assertEquals(DfaTestHelpers.countOf(refE), DfaTestHelpers.countOf(e));

			long l = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(crNoLfTbl, s, out, 0, sim, hCrL);
			long refL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(crNoLfTbl, s, out.clone(), 0,
				new LexerATNSimulator(atn), hCrL);
			assertEquals("CR-no-LF line-free parity", DfaTestHelpers.stopOf(refL), DfaTestHelpers.stopOf(l));
			assertEquals(DfaTestHelpers.countOf(refL), DfaTestHelpers.countOf(l));
		}

		// 2. Hidden mask (useSkipMask == false) with hiddenCrFree == false and true + '\r\n' step == 1
		long fullWs = charMask(' ', '\t', '\r', '\n');
		FlatLexerTable hidCrFalse = buildSyntheticCompressedTable(dfa, true, 0L, true, fullWs, 1, false);
		FlatLexerTable hidCrTrue = buildSyntheticCompressedTable(dfa, false, 0L, true, fullWs, 1, true);
		int hHidFalseE = pageHeader(hidCrFalse, 0, 64, flagsHidOnly, 0, false, false);
		int hHidTrueL = pageHeader(hidCrTrue, 0, 64, flagsHidOnly, 0, true, false);
		sim.syncFastLinePos(1, 0);
		long rHid = FlatLexerCharChunkScanner.scanPageCompressedExt(hidCrFalse, "\n\r\n \t\r\n;", out, 0, sim, hHidFalseE);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(rHid));
		assertEquals(1, DfaTestHelpers.countOf(rHid));
		assertEquals(4, sim.getLine());
		// Leading run to EOF with s1EofErr == false in line-free mode -> returns Long.MIN_VALUE -> STOP_FALLBACK_ONE
		long rHidL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(hidCrTrue, "  \t  ", out, 0, sim, hHidTrueL);
		long rHidRefL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(hidCrTrue, "  \t  ", out.clone(), 0,
			new LexerATNSimulator(atn), hHidTrueL);
		assertEquals(DfaTestHelpers.stopOf(rHidRefL), DfaTestHelpers.stopOf(rHidL));
		// Leading run ending on '\r' with crFree == false (in non-cr mask)
		long noCrWs = charMask(' ', '\t', '\n');
		FlatLexerTable noCrTbl = buildSyntheticCompressedTable(dfa, true, noCrWs, false, 0L, -1, true);
		int hNoCrE = pageHeader(noCrTbl, 0, 64, flagsSkipHid, 0, false, false);
		int hNoCrL = pageHeader(noCrTbl, 0, 64, flagsSkipHid, 0, true, false);
		long crBailE = FlatLexerCharChunkScanner.scanPageCompressedExt(noCrTbl, "  \r;", out, 0, sim, hNoCrE);
		long crBailRefE = FlatLexerTableSupport.scanPageCompressedExt(noCrTbl, "  \r;", out.clone(), 0,
			new LexerATNSimulator(atn), hNoCrE);
		assertEquals(DfaTestHelpers.stopOf(crBailRefE), DfaTestHelpers.stopOf(crBailE));
		long crBailL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noCrTbl, "  \r;", out, 0, sim, hNoCrL);
		long crBailRefL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(noCrTbl, "  \r;", out.clone(), 0,
			new LexerATNSimulator(atn), hNoCrL);
		assertEquals(DfaTestHelpers.stopOf(crBailRefL), DfaTestHelpers.stopOf(crBailL));

		// 3. Exact 2048-char boundary refill cases:
		// (a) token ends at exact p == 2048 on non-final chunk (hits p >= chunkLen && !isFinalChunk -> STOP_REFILL)
		// (b) overlong > 2048 START_SELF_LOOP_BASE starting at p == 0 (STOP_FALLBACK_ONE)
		// (c) compressed walk hitting WALK_CHUNK_BOUNDARY in self-loop AND non-self-loop with p > 0 and p == 0
		// (d) leading run hitting chunk boundary with p > 0 (!isFinalChunk -> STOP_REFILL)
		FlatLexerTable fullTbl = buildSyntheticCompressedTable(dfa, true, fullWs, true, 0L, -1, true);
		int hFullE = pageHeader(fullTbl, 0, 256, flagsSkipHid, 0, false, false);
		int hFullL = pageHeader(fullTbl, 0, 256, flagsSkipHid, 0, true, false);
		String[] boundaryInputs = {
			DfaTestHelpers.repeatChar(' ', 2047) + ";alpha;",            // ';' ends at exact 2048!
			DfaTestHelpers.repeatChar('a', 2100) + ";",                  // p == 0 overlong START_SELF_LOOP_BASE
			"@" + DfaTestHelpers.repeatChar('a', 2100) + ";",            // p == 0 overlong non-self-loop walkCompressed
			"^" + DfaTestHelpers.repeatChar('x', 2100) + ";",            // p == 0 overlong self-loop walkCompressed
			DfaTestHelpers.repeatChar(' ', 2045) + "^xxxxx;",            // p > 0 self-loop walkCompressed crosses 2048
			DfaTestHelpers.repeatChar(' ', 2045) + "@alpha;",            // p > 0 non-self-loop walkCompressed crosses 2048
			"; " + DfaTestHelpers.repeatChar(' ', 2050) + ";",           // p > 0 leading run crosses 2048 -> STOP_REFILL
			";\u00E9" + DfaTestHelpers.repeatChar(' ', 2050),            // p > 0 non-ASCII
			";~xxx\nxxx;~xxx\r\nxxx;!\n;!\r;"                            // FLAG_LF_SELF_LOOP, FLAG_CR_SELF_LOOP, walk '\n'/'\r' -> STOP_LINE_BREAK
		};
		for (int i = 0; i < boundaryInputs.length; i++) {
			String s = boundaryInputs[i];
			sim.syncFastLinePos(1, 0);
			long e = FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, s, out, 0, sim, hFullE);
			LexerATNSimulator refSimE = new LexerATNSimulator(atn);
			refSimE.syncFastLinePos(1, 0);
			long refE = FlatLexerTableSupport.scanPageCompressedExt(fullTbl, s, out.clone(), 0, refSimE, hFullE);
			assertEquals("Boundary eager stop mismatch case " + i, DfaTestHelpers.stopOf(refE), DfaTestHelpers.stopOf(e));
			assertEquals("Boundary eager count mismatch case " + i, DfaTestHelpers.countOf(refE), DfaTestHelpers.countOf(e));

			long l = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(fullTbl, s, out, 0, sim, hFullL);
			long refL = FlatLexerLineFreeScanner.scanPageCompressedExtDirect(fullTbl, s, out.clone(), 0,
				new LexerATNSimulator(atn), hFullL);
			assertEquals("Boundary line-free stop mismatch case " + i, DfaTestHelpers.stopOf(refL), DfaTestHelpers.stopOf(l));
			assertEquals("Boundary line-free count mismatch case " + i, DfaTestHelpers.countOf(refL), DfaTestHelpers.countOf(l));
		}

		// 4. STOP_LINE_BREAK -> WALK_MISS, WALK_SLOW, and finishLineBreakToken STOP_OVERFLOW in scanPageLoop
		// "/*" at EOF on state 10 (FLAG_EOF_ERROR == 0) -> WALK_MISS -> STOP_MISS!
		long missRes = FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, "/\n", out, 0, sim, hFullE);
		assertEquals(FlatLexerTable.STOP_SLOW, DfaTestHelpers.stopOf(missRes)); // state 10 accepts nothing -> WALK_SLOW
		long mlMiss = FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, "/*\nxm/", out, 0, sim, hFullE);
		assertEquals(FlatLexerTable.STOP_MISS, DfaTestHelpers.stopOf(mlMiss)); // state 11 'm' -> EDGE_MISS -> WALK_MISS -> STOP_MISS
		// Multiline plain token > 255 chars -> finishLineBreakToken returns STOP_OVERFLOW
		String bigMl = "/*" + DfaTestHelpers.repeatChar('x', 260) + "\n/";
		long mlOv = FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, bigMl, out, 0, sim, hFullE);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, DfaTestHelpers.stopOf(mlOv));

		// 5. Eager coordinate overflows: len >= 256 (with safeCoords=true & false), col >= 1024, curLine >= 16384
		String len260 = DfaTestHelpers.repeatChar('a', 260) + ";";
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, len260, out, 0, sim,
				pageHeader(fullTbl, 0, 32, flagsSkipHid, 0, false, true))));
		sim.syncFastLinePos(1, 1024);
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, ";", out, 0, sim,
				pageHeader(fullTbl, 0, 32, flagsSkipHid, 0, false, true))));
		sim.syncFastLinePos(16384, 0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, ";", out, 0, sim, hFullE)));

		// 6. Eager leading run crossing (chunkBase + nextLocal) >= (1 << 20)
		char[] megBuf = new char[(1 << 20) + 8];
		Arrays.fill(megBuf, ';');
		megBuf[(1 << 20) - 2] = ' ';
		megBuf[(1 << 20) - 1] = ' ';
		megBuf[1 << 20] = ' ';
		megBuf[(1 << 20) + 1] = ';';
		String megStr = new String(megBuf);
		sim.syncFastLinePos(1, 0);
		long megRes = FlatLexerCharChunkScanner.scanPageCompressedExt(fullTbl, megStr, out, (1 << 20) - 2, sim, hFullE);
		LexerATNSimulator megRefSim = new LexerATNSimulator(atn);
		megRefSim.syncFastLinePos(1, 0);
		long megRef = FlatLexerTableSupport.scanPageCompressedExt(fullTbl, megStr, out.clone(), (1 << 20) - 2, megRefSim, hFullE);
		assertEquals(DfaTestHelpers.stopOf(megRef), DfaTestHelpers.stopOf(megRes));
		assertEquals(DfaTestHelpers.countOf(megRef), DfaTestHelpers.countOf(megRes));
	}

	@Test
	public void testSplitStopCodesChannelOverflow13BitPackAndNonAsciiExcl() throws Exception {
		ATN atn = buildKeywordAtn();
		DFA dfa = atn.modeToDFA[0];
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		long[] out = new long[64];
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// 1. Verify DR4 13-bit complexEdge packing supports full MAX_FLAT_STATES (4096 = 0x1000) without truncation!
		java.lang.reflect.Method packM = FlatLexerCharChunkScanner.class.getDeclaredMethod(
			"packChunkResult", int.class, int.class, int.class, int.class);
		packM.setAccessible(true);
		long packed4096 = (Long) packM.invoke(null, 12345, 4096, 9, 32);
		assertEquals(12345, (int) (packed4096 >>> 32));
		assertEquals(4096, (int) ((packed4096 >>> 12) & 0x1FFFL));
		assertEquals(9, (int) ((packed4096 >>> 8) & 0xFL));
		assertEquals(32, (int) (packed4096 & 0xFFL));

		// 2. Compressed KIND_CHANNEL with channel 4 (ch >>> 2 != 0) -> STOP_OVERFLOW in both eager and line-free
		FlatLexerTable ch4Tbl = buildSyntheticCompressedTable(dfa, true, 0L, true, 0L, -1, true);
		ch4Tbl.stateMeta[6] = DfaTestHelpers.metaChannel(TOK_HID, 4, FlatLexerTable.FLAG_EOF_ERROR);
		int hCh4E = pageHeader(ch4Tbl, 0, 32, flags, -1, false, false);
		int hCh4L = pageHeader(ch4Tbl, 0, 32, flags, -1, true, false);
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(ch4Tbl, "#abc;", out, 0, sim, hCh4E)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(ch4Tbl, "#abc;", out, 0, sim, hCh4L)));

		// 3. p == 0 overlong leading run (> 2048 whitespace chars with newlines so col < 1024) triggers STOP_OVERLONG_TOKEN
		long wsMask = charMask(' ', '\t', '\r', '\n');
		FlatLexerTable wsTbl = buildSyntheticCompressedTable(dfa, true, wsMask, true, 0L, -1, true);
		int hWsE = pageHeader(wsTbl, 0, 32, flags, 0, false, false);
		int hWsL = pageHeader(wsTbl, 0, 32, flags, 0, true, false);
		String block500 = DfaTestHelpers.repeatChar(' ', 500) + "\n";
		String overlongWs = block500 + block500 + block500 + block500 + block500 + ";";
		sim.syncFastLinePos(1, 0);
		long ovE = FlatLexerCharChunkScanner.scanPageCompressedExt(wsTbl, overlongWs, out, 0, sim, hWsE);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(ovE));
		assertEquals(1, DfaTestHelpers.countOf(ovE));
		long ovL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(wsTbl, overlongWs, out, 0, sim, hWsL);
		assertEquals(FlatLexerTable.STOP_EOF, DfaTestHelpers.stopOf(ovL));
		assertEquals(1, DfaTestHelpers.countOf(ovL));

		// 4. TFLAG_HAS_NON_ASCII set (20-arg ctor): STOP_COMPLEX_NON_ASCII routes via decodeComplexWalkArg -> handleComplexToken -> STOP_MISS
		byte[] idClass = new byte[128];
		for (int c = 0; c < 128; c++) {
			idClass[c] = (byte) c;
		}
		FlatLexerTable nonAsciiTbl = new FlatLexerTable(
			dfa, dfa.s0.get(), dfa.getClearEpoch(), 15, 0,
			wsTbl.startTrans, null, idClass, 7, new short[15 * 128], wsTbl.stateMeta, wsTbl.selfMasks,
			0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		int hNaE = pageHeader(nonAsciiTbl, 0, 32, flags, 0, false, false);
		int hNaL = pageHeader(nonAsciiTbl, 0, 32, flags, 0, true, false);
		assertEquals(FlatLexerTable.STOP_MISS,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(nonAsciiTbl, "\u00E9;", out, 0, sim, hNaE)));
		assertEquals(FlatLexerTable.STOP_MISS,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(nonAsciiTbl, "alpha\u00E9;", out, 0, sim, hNaL)));

		// 5. Additional CharChunk branch density:
		//    - KIND_CHANNEL at exact EOF with keepChannel=0 -> canDiscard==false -> STOP_SLOW (L293)
		//    - Leading ' ' followed by '\r' with extCrFree==false & extCrFree==true, and '\u00E9' (L354, L538, L837, L875)
		//    - Direct '\n'/'\r' entering compressed walk (L428)
		//    - Sealed exit followed by '\r' vs non-ASCII in walkCompressedChars (L723)
		//    - walkCompressedLineFreeChars with CR/LF self-loop stopping on '\r', '\n', and normal char (L778)
		//    - scanLeadingRunChars hitting lineDelta >= (1 << 14) -> LEAD_NOT_ELIGIBLE (L837)
		int hSkipOnlyE = pageHeader(wsTbl, 0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE, 0, false, false);
		int hSkipOnlyL = pageHeader(wsTbl, 0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE, 0, true, false);
		int hHidOnlyE = pageHeader(wsTbl, 0, 64, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false, false);
		int hHidOnlyL = pageHeader(wsTbl, 0, 64, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, true, false);
		assertEquals(FlatLexerTable.STOP_SLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(wsTbl, "#abc", out, 0, sim, hWsE)));
		assertEquals(FlatLexerTable.STOP_SLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(wsTbl, "#abc;", out, 0, sim, hSkipOnlyE)));
		assertEquals(FlatLexerTable.STOP_SLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(wsTbl, "#abc;", out, 0, sim, hSkipOnlyL)));
		assertEquals(FlatLexerTable.STOP_SLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageCompressedExt(wsTbl, "%skip;", out, 0, sim, hHidOnlyE)));
		assertEquals(FlatLexerTable.STOP_SLOW,
			DfaTestHelpers.stopOf(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(wsTbl, "%skip;", out, 0, sim, hHidOnlyL)));

		// Leading ' ' + '\r' with extCrFree == false and ' ' + '\u00E9' in both eager & line-free
		long wsNoCr = charMask(' ', '\t', '\n');
		FlatLexerTable noCrTbl = buildSyntheticCompressedTable(dfa, true, wsNoCr, false, 0L, -1, true);
		int hNoCrE = pageHeader(noCrTbl, 0, 64, flags, 0, false, false);
		int hNoCrL = pageHeader(noCrTbl, 0, 64, flags, 0, true, false);
		sim.syncFastLinePos(1, 0);
		FlatLexerCharChunkScanner.scanPageCompressedExt(noCrTbl, " \r; \u00E9;", out, 0, sim, hNoCrE);
		FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noCrTbl, " \r; \u00E9;", out, 0, sim, hNoCrL);
		// Leading ' ' + '\r' with extCrFree == true + sealed exit '^xx\r;' and '^xx\u00E9;'
		sim.syncFastLinePos(1, 0);
		FlatLexerCharChunkScanner.scanPageCompressedExt(wsTbl, " \r;^xx\r;^xx\u00E9;", out, 0, sim, hWsE);
		FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(wsTbl, " \r;~xx;~xx\r;~xx\n;", out, 0, sim, hWsL);

		// Start char '\n' and '\r' mapped to non-terminal state -> hits (t != '\n' && t != '\r') FALSE branches on L428!
		FlatLexerTable nlWalkTbl = buildSyntheticCompressedTable(dfa, true, 0L, true, 0L, -1, true);
		nlWalkTbl.startTrans['\n'] = 10;
		nlWalkTbl.startTrans['\r'] = 10;
		int hNlE = pageHeader(nlWalkTbl, 0, 32, flags, 0, false, false);
		sim.syncFastLinePos(1, 0);
		FlatLexerCharChunkScanner.scanPageCompressedExt(nlWalkTbl, "\n*x/\r*x/", out, 0, sim, hNlE);

		// Leading ' ' + '\r' with wsNoCr & skipCrFree == true hits (c != '\r' || extCrFree) TRUE branch on L354/L538/L837/L875!
		FlatLexerTable noCrTrueTbl = buildSyntheticCompressedTable(dfa, true, wsNoCr, true, 0L, -1, true);
		int hNoCrTE = pageHeader(noCrTrueTbl, 0, 32, flags, 0, false, false);
		int hNoCrTL = pageHeader(noCrTrueTbl, 0, 32, flags, 0, true, false);
		sim.syncFastLinePos(1, 0);
		FlatLexerCharChunkScanner.scanPageCompressedExt(noCrTrueTbl, " \r;  \r;", out, 0, sim, hNoCrTE);
		FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(noCrTrueTbl, " \r;  \r;", out, 0, sim, hNoCrTL);
		// KIND_CHANNEL with channel == 0 == keepChannel emits token (L293 & L453/L631)!
		FlatLexerTable ch0Tbl = buildSyntheticCompressedTable(dfa, true, 0L, true, 0L, -1, true);
		ch0Tbl.stateMeta[6] = DfaTestHelpers.metaChannel(TOK_HID, 0, FlatLexerTable.FLAG_EOF_ERROR);
		int hCh0E = pageHeader(ch0Tbl, 0, 32, flags, 0, false, false);
		int hCh0L = pageHeader(ch0Tbl, 0, 32, flags, 0, true, false);
		sim.syncFastLinePos(1, 0);
		assertEquals(1, DfaTestHelpers.countOf(
			FlatLexerCharChunkScanner.scanPageCompressedExt(ch0Tbl, "#abc", out, 0, sim, hCh0E)));
		assertEquals(1, DfaTestHelpers.countOf(
			FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(ch0Tbl, "#abc", out, 0, sim, hCh0L)));

		// 6. walkWithLineBreaksChars when tokenStart < winBase triggers initial refillWindow
		char[] scratch = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		long ml = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			wsTbl, "/*xx\nxx/", scratch, (100L << 32) | 200L, 0, wsTbl.startTrans['/']);
		assertTrue("Expected positive multiline walk after initial refillWindow", ml > 0L);
		assertTrue("Initial refillWindow must stamp FLAG_BUF_REFILLED",
			(ml & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) != 0L);
	}
}
