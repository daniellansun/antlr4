/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 surgical line and branch coverage suite built directly from
 * {@code ExactGaps} across {@link DFA}, {@link FlatLexerByteTableSupport},
 * {@link FlatLexerHopcroftMinimizer}, {@link FlatLexerTable},
 * {@link FlatLexerTableSupport}, {@link FlatLexerByteScanner},
 * {@link FlatLexerLineFreeScanner}, {@link FlatLexerByteLineFreeScanner},
 * {@link FlatLexerCharChunkScanner}, {@link FlatLexerNonAsciiWalker},
 * {@link StaticLexerDfaV2Decoder}, and {@link DfaByteEstimator}.
 */
public class TestCovDfaSurgicalScannerAndTailBranchesIter4 {

	/**
	 * Builds a lexer ATN with 10 ASCII keywords ("if", "else", "for", "while",
	 * "return", "break", "class", "void", "true", "false") and identifier rule
	 * {@code [a-z]+} so {@link LexerKeywordTable#getForModeStart} returns a
	 * real non-null keyword table for all flat scanners!
	 */
	private static ATN newKeywordLexerAtn() {
		String[] kws = new String[] {
			"if", "else", "for", "while", "return", "break", "class", "void", "true", "false",
			"public", "static", "final", "import", "package", "switch", "case", "default"
		};
		int nRules = kws.length + 1;
		ATN atn = new ATN(ATNType.LEXER, 32);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		atn.ruleToTokenType = new int[nRules];
		TokensStartState ts = new TokensStartState();
		ts.atn = atn;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		for (int r = 0; r < nRules; r++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = r;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = r;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[r] = rs;
			atn.ruleToStopState[r] = stop;
			atn.ruleToTokenType[r] = r + 1;
			ts.addTransition(new EpsilonTransition(rs));
			if (r < kws.length) {
				String w = kws[r];
				ATNState cur = rs;
				for (int i = 0; i < w.length(); i++) {
					ATNState nxt = (i + 1 == w.length()) ? stop : new BasicState();
					if (nxt != stop) { nxt.ruleIndex = r; atn.addState(nxt); }
					cur.addTransition(new AtomTransition(nxt, w.charAt(i)));
					cur = nxt;
				}
			}
			else {
				// [a-z]+ identifier rule
				BasicState mid = new BasicState(); mid.ruleIndex = r; atn.addState(mid);
				BasicState loop = new BasicState(); loop.ruleIndex = r; atn.addState(loop);
				rs.addTransition(new RangeTransition(mid, 'a', 'z'));
				mid.addTransition(new EpsilonTransition(loop));
				mid.addTransition(new EpsilonTransition(stop));
				loop.addTransition(new RangeTransition(mid, 'a', 'z'));
			}
		}
		atn.modeToDFA = new DFA[] { new DFA(ts, 0) };
		atn.getFixedLiteral(1);
		return atn;
	}

	// =========================================================================
	// 1. DFA L352 & L392 (100% LINE!), FlatLexerHopcroftMinimizer L84-85 (100% LINE!),
	//    and DfaByteEstimator L89/L95
	// =========================================================================

	@Test
	public void testDfaAotMissHopcroft5ArgAndByteEstimator() {
		// 1a. DFA L352 & L392: register a valid BlobSource with an invalid blob so hasAotLexer==true
		//     and tryAttachAotLexer returns null on BOTH scanFlatStringPage & scanFlatBytePage!
		ATN atn1 = newKeywordLexerAtn();
		StaticLexerDfaSupport.register(atn1, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; } // bad magic -> decode returns null!
		});
		DFA dfa1 = atn1.modeToDFA[0];
		LexerATNSimulator sim1 = new LexerATNSimulator(atn1);
		long[] out = new long[32];
		assertEquals(-1L, dfa1.scanFlatStringPage("a", out, 0, sim1, (16 << 14) | 1));
		// Use a fresh ATN for scanFlatBytePage so the second call also runs tryAttachAotLexer -> null (L392)!
		ATN atn2 = newKeywordLexerAtn();
		StaticLexerDfaSupport.register(atn2, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		});
		DFA dfa2 = atn2.modeToDFA[0];
		assertEquals(-1L, dfa2.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, new LexerATNSimulator(atn2), (16 << 14) | 1));

		// 1b. FlatLexerHopcroftMinimizer.Result 5-arg constructor (lines 84-85 -> 100% LINE!)
		short[] raw = new short[4 << 7];
		Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[] {
			0,
			FlatLexerTable.FLAG_EOF_ERROR,
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP),
			DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP)
		};
		long[] sm = new long[8];
		FlatLexerHopcroftMinimizer.Result minRes = new FlatLexerHopcroftMinimizer.Result(raw, meta, sm, 3, 3);
		assertEquals(3, minRes.numNonTerminal);
		assertNull(minRes.nonAsciiSelfLoops);
		assertNull(minRes.rawHi);

		// 1c. DfaByteEstimator L89/L95: state with distinct non-empty asciiEdges AND distinct non-empty fastEdges!
		DFAState sEst = new DFAState(dfa1, new ATNConfigSet());
		sEst.asciiEdges = new DFAState[128];
		sEst.fastEdges = new DFAState[16];
		assertTrue(DfaByteEstimator.estimateStateBytes(sEst) > 512L);
	}

	// =========================================================================
	// 2. All 5 flat scanners with REAL LexerKeywordTable, TFLAG_HAS_NON_ASCII
	//    (FlatLexerByteTableSupport L140-141 & L392-393 -> 100% LINE!),
	//    '\t' space-tab, '\r' after ' ', KIND_SKIP/KIND_CHANNEL at EOF,
	//    START_PLAIN_LF_BASE, and >4096-char multi-chunk CharChunkScanner!
	// =========================================================================

	@Test
	public void testAllFiveFlatScannersWithRealKeywordsNonAsciiAndChunkRefill() {
		ATN atn = newKeywordLexerAtn();
		LexerKeywordTable kwTable = LexerKeywordTable.getForModeStart(atn.modeToStartState.get(0));
		assertNotNull("Expected real keyword table registered on ATN", kwTable);
		int idType = kwTable.getIdentifierType();
		assertEquals(19, idType);

		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[128];

		// Shared state layout (states 1..7):
		//  1: start (FLAG_EOF_ERROR)
		//  2: KIND_PLAIN_KEYWORD (idType=11), self-loop [a-z], NOT sealed (so walkDirect/walkCompressed runs!)
		//  3: KIND_PLAIN_KEYWORD (idType=11), self-loop [a-z], SEALED (START_SELF_LOOP_BASE!)
		//  4: KIND_SKIP (type 12), self-loop 'k'
		//  5: KIND_CHANNEL (ch=1, type 13), self-loop 'h'
		//  6: KIND_PLAIN (type 14), non-self-loop
		//  7: KIND_CHANNEL (ch=5 > 3, type 15)
		int numStates = 8;
		int[] meta = new int[numStates];
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		meta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | idType;
		meta[3] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | idType;
		meta[4] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | 20;
		meta[5] = (1 << FlatLexerTable.META_CHANNEL_SHIFT)
			| (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_EOF_ERROR | FlatLexerTable.FLAG_HAS_SELF_LOOP | 21;
		meta[6] = DfaTestHelpers.metaPlain(22, FlatLexerTable.FLAG_EOF_ERROR);
		meta[7] = (5 << FlatLexerTable.META_CHANNEL_SHIFT)
			| (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
			| FlatLexerTable.FLAG_EOF_ERROR | 23;

		long azHi = 0L;
		for (char c = 'a'; c <= 'z'; c++) azHi |= 1L << (c - 64);
		long[] sm = new long[numStates * 2];
		sm[(2 << 1) | 1] = azHi;
		sm[(3 << 1) | 1] = azHi;
		sm[(4 << 1) | 1] = 1L << ('k' - 64);
		sm[(5 << 1) | 1] = 1L << ('h' - 64);

		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		startTrans[';'] = (short) -(22 + 2); // horizontal plain 1-char
		startTrans['\n'] = (short) -(22 + FlatLexerTable.START_PLAIN_LF_BASE); // LF plain 1-char!
		// Lowercase 'a'..'z' except 'k','h','z': 'z' -> state 3 (START_SELF_LOOP_BASE keyword!), 'a'..'j','l'..'y' -> state 2 (walk keyword!)
		for (char c = 'a'; c <= 'z'; c++) {
			startTrans[c] = 2;
		}
		startTrans['z'] = (short) (3 + FlatLexerTable.START_SELF_LOOP_BASE);
		startTrans['k'] = 4; // walk -> KIND_SKIP!
		startTrans['h'] = 5; // walk -> KIND_CHANNEL ch=1!
		startTrans['B'] = 7; // walk -> KIND_CHANNEL ch=5 (>3)!

		byte[] directTrans = new byte[numStates << 7];
		Arrays.fill(directTrans, (byte) FlatLexerTable.EDGE_ERROR);
		directTrans[(2 << 7) | '0'] = 6; // non-self-loop transition!
		byte[] charClass = new byte[128];
		for (int c = 0; c < 128; c++) charClass[c] = (byte) c;
		short[] compTrans = new short[numStates << 7];
		Arrays.fill(compTrans, FlatLexerTable.EDGE_ERROR);
		compTrans[(2 << 7) | '0'] = (short) (6 | FlatLexerTable.NEEDS_META_BIT);

		long spTab = (1L << ' ') | (1L << '\t');
		long wsExt = spTab | (1L << '\n');

		// Table A: Direct + spaceTabOnly=true + TFLAG_HAS_NON_ASCII!
		FlatLexerTable tblDirectSp = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates - 1, 0,
			startTrans, directTrans, null, 0, null, meta, sm,
			spTab, true, true, 0L, -1, false, 0, (byte) (FlatLexerTable.TFLAG_AOT | FlatLexerTable.TFLAG_HAS_NON_ASCII));
		// Table B: Direct + extMask (crFree=false) + TFLAG_HAS_NON_ASCII -> hits FlatLexerByteTableSupport L140-141!
		FlatLexerTable tblDirectExt = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates - 1, 0,
			startTrans, directTrans, null, 0, null, meta, sm,
			wsExt, false, false, wsExt, 1, false, ((21 + 1) << 2) | 1, (byte) (FlatLexerTable.TFLAG_AOT | FlatLexerTable.TFLAG_HAS_NON_ASCII));
		// Table C: Compressed + extMask (crFree=false) + TFLAG_HAS_NON_ASCII -> hits FlatLexerByteTableSupport L392-393!
		FlatLexerTable tblCompExt = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, compTrans, meta, sm,
			wsExt, false, false, 0L, -1, false, 0, (byte) (FlatLexerTable.TFLAG_AOT | FlatLexerTable.TFLAG_HAS_NON_ASCII));
		// Table D: Compressed + hiddenEmit (fastSkipLo=0, fastHiddenLo=wsExt, crFree=true) + TFLAG_HAS_NON_ASCII!
		FlatLexerTable tblCompHid = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, compTrans, meta, sm,
			0L, false, false, wsExt, 1, true, ((21 + 1) << 2) | 1, (byte) (FlatLexerTable.TFLAG_AOT | FlatLexerTable.TFLAG_HAS_NON_ASCII));
		// Table E: Compressed + spaceTabOnly=true (for spaceTab compressed branch!)
		FlatLexerTable tblCompSp = new FlatLexerTable(dfa, FlatLexerTable.AOT_START_STATE, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, compTrans, meta, sm,
			spTab, true, true, 0L, -1, false, 0, (byte) (FlatLexerTable.TFLAG_AOT | FlatLexerTable.TFLAG_HAS_NON_ASCII));

		int pSkipKeep0 = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		int pHidKeepAll = (0 << 23) | (64 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12);

		// Rich corpus hitting: '\t' leading skip, ' ' followed by '\r', '\n' plain LF, real keywords ("if","else","zz"),
		// KIND_SKIP ("kk"), KIND_CHANNEL ("hh"), non-ASCII '\u00E9' (with TFLAG_HAS_NON_ASCII -> L140-141, L392-393!),
		// and trailing KIND_SKIP / KIND_CHANNEL right at EOF!
		String corpus1 = "\t if else zz;kk;hh;\n \r;\u00E9";
		byte[] bytes1 = corpus1.getBytes(StandardCharsets.ISO_8859_1);
		String corpusSkipEof = "\t if kk";
		byte[] bytesSkipEof = corpusSkipEof.getBytes(StandardCharsets.ISO_8859_1);
		String corpusChEof = "\t if hh";
		byte[] bytesChEof = corpusChEof.getBytes(StandardCharsets.ISO_8859_1);
		String corpusNa = "\u00E9";
		byte[] bytesNa = corpusNa.getBytes(StandardCharsets.ISO_8859_1);

		FlatLexerTable[] allTables = new FlatLexerTable[] { tblDirectSp, tblDirectExt, tblCompExt, tblCompHid, tblCompSp };
		int[] modeParams = new int[] { pSkipKeep0, pHidKeepAll };
		for (FlatLexerTable t : allTables) {
			for (int mp : modeParams) {
				sim.syncFastLinePos(1, 0);
				assertTrue(t.scanPage(corpus1, out, 0, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(t.scanPage(corpusSkipEof, out, 0, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(t.scanPage(corpusChEof, out, 0, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(t.scanPage(corpusNa, out, 0, sim, mp) >= 0L);

				sim.syncFastLinePos(1, 0);
				assertTrue(FlatLexerByteScanner.scanPage(t, bytes1, ((long) bytes1.length) << 32, out, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(FlatLexerByteScanner.scanPage(t, bytesSkipEof, ((long) bytesSkipEof.length) << 32, out, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(FlatLexerByteScanner.scanPage(t, bytesChEof, ((long) bytesChEof.length) << 32, out, sim, mp) >= 0L);
				sim.syncFastLinePos(1, 0);
				assertTrue(FlatLexerByteScanner.scanPage(t, bytesNa, ((long) bytesNa.length) << 32, out, sim, mp) >= 0L);

				assertTrue(FlatLexerLineFreeScanner.scanPage(t, corpus1, out, 0, sim, mp) >= 0L);
				assertTrue(FlatLexerLineFreeScanner.scanPage(t, corpusSkipEof, out, 0, sim, mp) >= 0L);
				assertTrue(FlatLexerLineFreeScanner.scanPage(t, corpusChEof, out, 0, sim, mp) >= 0L);
				assertTrue(FlatLexerLineFreeScanner.scanPage(t, corpusNa, out, 0, sim, mp) >= 0L);

				assertTrue(FlatLexerByteLineFreeScanner.scanPage(t, bytes1, ((long) bytes1.length) << 32, out, sim, mp) >= 0L);
				assertTrue(FlatLexerByteLineFreeScanner.scanPage(t, bytesSkipEof, ((long) bytesSkipEof.length) << 32, out, sim, mp) >= 0L);
				assertTrue(FlatLexerByteLineFreeScanner.scanPage(t, bytesChEof, ((long) bytesChEof.length) << 32, out, sim, mp) >= 0L);
				assertTrue(FlatLexerByteLineFreeScanner.scanPage(t, bytesNa, ((long) bytesNa.length) << 32, out, sim, mp) >= 0L);
			}
		}

		// Multi-chunk (> CHUNK_CHARS = 4096) String sweep on FlatLexerCharChunkScanner (both eager & line-free!)
		// Exercises isFinalChunk == false across leading whitespace, keywords, skip tokens, sealed self-loop, and refill!
		StringBuilder big = new StringBuilder(6000);
		for (int i = 0; i < 420; i++) {
			big.append(" if kk hh zz \n");
		}
		String bigStr = big.toString();
		long[] bigOut = new long[256];
		int bigParams = (0 << 23) | (256 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		int pos = 0;
		sim.syncFastLinePos(1, 0);
		int pages = 0;
		while (pos < bigStr.length() && pages < 20) {
			long r = tblCompExt.scanPage(bigStr, bigOut, pos, sim, bigParams);
			int nextP = (int) (r >>> 32);
			if (nextP <= pos) break;
			pos = nextP;
			pages++;
		}
		assertTrue(pages >= 2);
		pos = 0;
		int lfPages = 0;
		while (pos < bigStr.length() && lfPages < 20) {
			long r = FlatLexerLineFreeScanner.scanPage(tblCompExt, bigStr, bigOut, pos, sim, bigParams);
			int nextP = (int) (r >>> 32);
			if (nextP <= pos) break;
			pos = nextP;
			lfPages++;
		}
		assertTrue(lfPages >= 2);
	}

	// =========================================================================
	// 3. StaticLexerDfaV2Decoder remaining EF2 (LF/CR self-loop flags!) & RLE branches
	// =========================================================================

	private static void writeUInt(ByteArrayOutputStream o, int v) {
		long u = v & 0xFFFFFFFFL;
		while ((u & ~0x7FL) != 0L) { o.write((int) ((u & 0x7FL) | 0x80L)); u >>>= 7; }
		o.write((int) u);
	}

	private static void writeSInt(ByteArrayOutputStream o, int v) { writeUInt(o, (v << 1) ^ (v >> 31)); }

	private static void writeULong(ByteArrayOutputStream o, long v) {
		while ((v & ~0x7FL) != 0L) { o.write((int) ((v & 0x7FL) | 0x80L)); v >>>= 7; }
		o.write((int) v);
	}

	@Test
	public void testStaticLexerDfaV2DecoderEf2LfCrLoopsAndRleEdgeBranches() {
		// Valid v2 table with EF2 state having BOTH FLAG_LF_SELF_LOOP and FLAG_CR_SELF_LOOP (lines 440, 441, 445!)
		// AND a second state with ONLY FLAG_LF_SELF_LOOP (lfLoop=true, crLoop=false) and ONLY FLAG_CR_SELF_LOOP!
		int[] metas = new int[] {
			0,
			FlatLexerTable.FLAG_EOF_ERROR,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP
				| FlatLexerTable.FLAG_EOF_ERROR | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
				| FlatLexerTable.FLAG_EOF_ERROR | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 2,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP
				| FlatLexerTable.FLAG_EOF_ERROR | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 3
		};
		long lo2 = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long hiAll = ~0L;
		// State 2 (lfLoop=true, crLoop=true): fullLo = lo2 | LF | CR = ~(1L << '"'), expectedStopsCrlf = false!
		long desc2 = FlatLexerExclusionScanner.extractExclusionStops(lo2 | (1L << '\n') | (1L << '\r'), hiAll);
		// State 3 (lfLoop=true, crLoop=false): fullLo = lo2 | LF = ~((1L<<'"') | (1L<<'\r')), expectedStopsCrlf = false!
		long desc3 = FlatLexerExclusionScanner.extractExclusionStops(lo2 | (1L << '\n'), hiAll);
		// State 4 (lfLoop=false, crLoop=true): fullLo = lo2 | CR = ~((1L<<'"') | (1L<<'\n')), expectedStopsCrlf = false!
		long desc4 = FlatLexerExclusionScanner.extractExclusionStops(lo2 | (1L << '\r'), hiAll);

		ByteArrayOutputStream o = new ByteArrayOutputStream();
		o.write('A'); o.write('L'); o.write(2);
		writeUInt(o, 1); // numModes
		o.write(1); // present
		writeUInt(o, 4); writeUInt(o, 4); // numNonTerm, numStates
		o.write(0); // flags
		writeSInt(o, -1); writeUInt(o, 0); writeULong(o, 0L); writeULong(o, 0L);
		for (int s = 1; s <= 4; s++) writeUInt(o, metas[s]);
		for (int s = 2; s <= 4; s++) { writeULong(o, lo2); writeULong(o, hiAll); }
		writeUInt(o, 3); // ef2Count = 3
		writeUInt(o, 2); writeULong(o, desc2);
		writeUInt(o, 3); writeULong(o, desc3);
		writeUInt(o, 4); writeULong(o, desc4);
		// startTrans: 128 run of EDGE_ERROR (-1)
		writeUInt(o, (128 - 1) << 1); writeSInt(o, -1);
		o.write(0); // useDirect=0
		writeUInt(o, 0); writeUInt(o, 1); // classShift=0, numClasses=1
		writeUInt(o, (128 - 1) << 1); o.write(0); // charClass
		writeUInt(o, 1); // numUniqueRows=1
		writeUInt(o, (4 - 1) << 1); writeSInt(o, 0); // rowOff
		writeUInt(o, 0); writeSInt(o, 1); // uniqueRows: edge=1 (state 1 has no needsMetaMask -> L251 false branch!)
		o.write(0); // hasEf8=0

		ATN atn = newKeywordLexerAtn();
		FlatLexerTable decoded = StaticLexerDfaV2Decoder.decodeAndPublishAllV2(atn.modeToDFA[0], atn, 0, o.toByteArray());
		assertNotNull(decoded);

		// RLE byte count overflow (L473) & run EOF before byte (L478) & RLE short run < Short.MIN_VALUE (L515)!
		ByteArrayOutputStream badByteRle = new ByteArrayOutputStream();
		badByteRle.write('A'); badByteRle.write('L'); badByteRle.write(2);
		writeUInt(badByteRle, 1); badByteRle.write(1);
		writeUInt(badByteRle, 1); writeUInt(badByteRle, 1); badByteRle.write(0);
		writeSInt(badByteRle, -1); writeUInt(badByteRle, 0); writeULong(badByteRle, 0L); writeULong(badByteRle, 0L);
		writeUInt(badByteRle, FlatLexerTable.FLAG_EOF_ERROR);
		writeUInt(badByteRle, 0); // ef2Count=0
		writeUInt(badByteRle, (128 - 1) << 1); writeSInt(badByteRle, -1); // startTrans
		badByteRle.write(0); writeUInt(badByteRle, 0); writeUInt(badByteRle, 1);
		writeUInt(badByteRle, (200 - 1) << 1); badByteRle.write(0); // count=200 > 128 -> L473!
		ATN a2 = newKeywordLexerAtn();
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a2.modeToDFA[0], a2, 0, badByteRle.toByteArray()));

		// Truncated right before run byte in readRleBytes (v == -1 -> L478!)
		ByteArrayOutputStream truncByte = new ByteArrayOutputStream();
		truncByte.write('A'); truncByte.write('L'); truncByte.write(2);
		writeUInt(truncByte, 1); truncByte.write(1);
		writeUInt(truncByte, 1); writeUInt(truncByte, 1); truncByte.write(0);
		writeSInt(truncByte, -1); writeUInt(truncByte, 0); writeULong(truncByte, 0L); writeULong(truncByte, 0L);
		writeUInt(truncByte, FlatLexerTable.FLAG_EOF_ERROR);
		writeUInt(truncByte, 0);
		writeUInt(truncByte, (128 - 1) << 1); writeSInt(truncByte, -1);
		truncByte.write(0); writeUInt(truncByte, 0); writeUInt(truncByte, 1);
		writeUInt(truncByte, 0); // run of 1 byte, MISSING value byte -> readByte() == -1 -> L478!
		ATN a3 = newKeywordLexerAtn();
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(a3.modeToDFA[0], a3, 0, truncByte.toByteArray()));
	}

	@Test
	public void testStaticDecodersTableBuilderAndArrayEdgeMapRemainingBranches() {
		// 1. StaticLexerDfaV2Decoder L59 (3-byte raw -> pos > raw.length),
		//    L469 (readRleBytes pos > buf.length), L506 (readRleShorts pos > buf.length)!
		ATN v2Atn = newKeywordLexerAtn();
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(v2Atn.modeToDFA[0], v2Atn, 0, new byte[] { 'A', 'L', 2 }));

		ByteArrayOutputStream truncShorts = new ByteArrayOutputStream();
		truncShorts.write('A'); truncShorts.write('L'); truncShorts.write(2);
		writeUInt(truncShorts, 1); truncShorts.write(1);
		writeUInt(truncShorts, 1); writeUInt(truncShorts, 1); truncShorts.write(0);
		writeSInt(truncShorts, -1); writeUInt(truncShorts, 0); writeULong(truncShorts, 0L); writeULong(truncShorts, 0L);
		writeUInt(truncShorts, FlatLexerTable.FLAG_EOF_ERROR);
		writeUInt(truncShorts, 0); // ef2Count=0, then EOF right before startTrans RLE shorts -> L506!
		ATN v2Atn2 = newKeywordLexerAtn();
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(v2Atn2.modeToDFA[0], v2Atn2, 0, truncShorts.toByteArray()));

		ByteArrayOutputStream truncBytes = new ByteArrayOutputStream();
		truncBytes.write(truncShorts.toByteArray(), 0, truncShorts.size());
		writeUInt(truncBytes, (128 - 1) << 1); writeSInt(truncBytes, -1); // startTrans
		truncBytes.write(0); writeUInt(truncBytes, 0); writeUInt(truncBytes, 1); // EOF right before cClass RLE bytes -> L469!
		ATN v2Atn3 = newKeywordLexerAtn();
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(v2Atn3.modeToDFA[0], v2Atn3, 0, truncBytes.toByteArray()));

		// 2. StaticLexerDfaDecoder L63 & L76 (atn.modeToDFA == null),
		//    L170 (single-seg decoded > 8 MiB), L177 (multi-seg length > MAX_SINGLE_SEGMENT_BASE64_CHARS)!
		StaticLexerDfaSupport.BlobSource dummyBlob = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		};
		ATN nullModesAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState nmTs = new TokensStartState(); nmTs.atn = nullModesAtn;
		nullModesAtn.addState(nmTs);
		nullModesAtn.modeToDFA = null;
		DFA nmDfa = new DFA(nmTs, 0);
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(nmDfa, 0, dummyBlob));
		StaticLexerDfaDecoder.publishAllAbsent(nullModesAtn, nmDfa);

		char[] overChars = new char[11_184_820];
		Arrays.fill(overChars, 'A');
		final String tooLongSeg = new String(overChars);
		final String overDecodedSeg = new String(overChars, 0, 11_184_812);
		ATN b64Atn1 = newKeywordLexerAtn();
		StaticLexerDfaSupport.BlobSource overDecodedBlob = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return overDecodedSeg; }
		};
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(b64Atn1.modeToDFA[0], 0, overDecodedBlob));
		ATN b64Atn2 = newKeywordLexerAtn();
		StaticLexerDfaSupport.BlobSource tooLongMultiBlob = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : tooLongSeg; }
		};
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(b64Atn2.modeToDFA[0], 0, tooLongMultiBlob));

		// 3. FlatLexerTableBuilder L308 (#187 numStates >= MAX_FLAT_STATES in minterm BFS)
		//    & L343 (#90 bfsId == 0 in buildRawHiTransitions)!
		ATN capAtn = newKeywordLexerAtn();
		// Add a non-ASCII transition on rule 0 so LexerMintermEdgeCache.getForRunner installs a real minterm cache
		capAtn.ruleToStartState[0].addTransition(
			new org.antlr.v4.runtime.atn.RangeTransition(capAtn.ruleToStopState[0], 0x00C0, 0x01FF));
		DFA capDfa = capAtn.modeToDFA[0];
		DfaTestHelpers.DfaStateFactory capFac = new DfaTestHelpers.DfaStateFactory(100);
		DFAState capS0 = capFac.addLexerState(capDfa, 0, null, false);
		capS0.markStaticLexerStart();
		capDfa.s0.set(capS0);
		DFAState prev = capS0;
		for (int i = 1; i < FlatLexerTable.MAX_FLAT_STATES; i++) {
			DFAState nxt = capFac.addLexerState(capDfa, 1, null, false);
			prev.setLexerAsciiTarget('a', nxt);
			prev = nxt;
		}
		DFAState overflowTarget = capFac.addLexerState(capDfa, 1, null, false);
		// Place the non-ASCII edge on the 4096th state (prev) so numStates == MAX_FLAT_STATES when BFS reaches prev -> L308 & L343!
		org.antlr.v4.runtime.atn.LexerMintermEdgeCache capCache =
			org.antlr.v4.runtime.atn.LexerMintermEdgeCache.getForRunner(new LexerATNSimulator(null, capAtn), 0, capS0);
		assertNotNull(capCache);
		int putRes = ((Integer) org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(capCache, "putStatus",
			new Class<?>[] { DFAState.class, int.class, DFAState.class }, prev, Integer.valueOf(0x0100), overflowTarget)).intValue();
		assertEquals(2, putRes); // LexerMintermEdgeCache.PUT_INSERTED == 2
		FlatLexerTableBuilder.BuildResult capRes = FlatLexerTableBuilder.buildWithSidecar(capDfa, capS0, capDfa.getClearEpoch(), 0);
		assertNotNull(capRes);

		// FlatLexerTableBuilder L495 (#164): sealed plain self-loop state tagged with EXCLUSION_TAG_BIT (~[\r\n"]+)!
		ATN exAtn = newKeywordLexerAtn();
		DFA exDfa = exAtn.modeToDFA[0];
		DfaTestHelpers.DfaStateFactory exFac = new DfaTestHelpers.DfaStateFactory(9000);
		DFAState exS0 = exFac.addLexerState(exDfa, 0, null, false);
		exS0.markStaticLexerStart();
		DFAState exLoop = exFac.addLexerState(exDfa, 1, null, false);
		exDfa.s0.set(exS0);
		exS0.setLexerAsciiTarget('a', exLoop);
		for (int c = 0; c < 128; c++) {
			if (c == '\r' || c == '\n' || c == '"') {
				exLoop.setLexerAsciiTarget(c, org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
			}
			else {
				exLoop.setLexerAsciiTarget(c, exLoop);
			}
		}
		long exclLo = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		exLoop.initStaticAsciiSelfLoop(exclLo, ~0L, true);
		FlatLexerTable exBuilt = FlatLexerTableBuilder.build(exDfa, exS0, exDfa.getClearEpoch(), 0);
		assertNotNull(exBuilt);
		// Because exLoop is tagged with EXCLUSION_TAG_BIT, startTrans['a'] stays raw state id (not START_SELF_LOOP_BASE)!
		assertTrue(exBuilt.startTrans['a'] > 0 && exBuilt.startTrans['a'] <= FlatLexerTable.START_SELF_LOOP_BASE);
	}
}
