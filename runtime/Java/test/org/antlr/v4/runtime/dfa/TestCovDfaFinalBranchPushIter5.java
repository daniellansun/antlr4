/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 final high-density branch push across
 * {@link StaticLexerDfaV2Decoder}, {@link DfaFlatSupport},
 * {@link FlatLexerTableSupport}, {@link FlatLexerCharChunkScanner},
 * {@link FlatLexerLineFreeScanner}, {@link FlatLexerByteLineFreeScanner},
 * and {@link DFAStateEdgeSupport}.
 */
public class TestCovDfaFinalBranchPushIter5 {

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		long u = v & 0xFFFFFFFFL;
		while ((u & ~0x7FL) != 0L) {
			out.write((int) ((u & 0x7FL) | 0x80L));
			u >>>= 7;
		}
		out.write((int) u);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeULong(ByteArrayOutputStream out, long v) {
		long u = v;
		while ((u & ~0x7FL) != 0L) {
			out.write((int) ((u & 0x7FL) | 0x80L));
			u >>>= 7;
		}
		out.write((int) u);
	}

	private static ATN buildSimpleLexerAtn(int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		TokensStartState m0 = new TokensStartState();
		m0.ruleIndex = -1;
		atn.addState(m0);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		r0.ruleIndex = 0;
		s0.ruleIndex = 0;
		atn.addState(r0);
		atn.addState(s0);
		m0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(s0, 'a'));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		DFA d0 = new DFA(m0, 0);
		atn.modeToDFA = new DFA[] { d0 };
		atn.decisionToDFA = new DFA[] { d0 };
		return atn;
	}

	private static void writeV2ModePrefix(ByteArrayOutputStream out, int numNonTerm, int numStates,
										  int flagsRaw, int fastHiddenChan, int fastHiddenEmit,
										  long fastSkipLo, long fastHiddenLo) {
		out.write('A'); out.write('L'); out.write(2);
		writeUInt(out, 1); // numModes = 1
		out.write(1);      // present = 1
		writeUInt(out, numNonTerm);
		writeUInt(out, numStates);
		out.write(flagsRaw);
		writeSInt(out, fastHiddenChan);
		writeUInt(out, fastHiddenEmit);
		writeULong(out, fastSkipLo);
		writeULong(out, fastHiddenLo);
	}

	private static void writeMinimalStateMetaAndStart(ByteArrayOutputStream out, int numNonTerm, int numStates, boolean hasSelfLoop) {
		// state 1 (start): KIND_NONE (0)
		int m1 = 0;
		writeUInt(out, m1);
		// remaining states: KIND_PLAIN type 1
		for (int s = 2; s <= numStates; s++) {
			int meta = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1
				| (hasSelfLoop && s <= numNonTerm ? FlatLexerTable.FLAG_HAS_SELF_LOOP : 0);
			writeUInt(out, meta);
		}
		if (hasSelfLoop) {
			for (int s = 2; s <= numNonTerm; s++) {
				// self-loop on all ASCII except '\n', '\r', and '"'
				long lo = (~((1L << '\n') | (1L << '\r') | (1L << '"')));
				long hi = -1L;
				writeULong(out, lo);
				writeULong(out, hi);
			}
		}
	}

	@Test
	public void testStaticLexerDfaV2DecoderMalformedBranchSweep() {
		ATN atn = buildSimpleLexerAtn(10);
		DFA dfa = atn.modeToDFA[0];
		ByteArrayOutputStream b = new ByteArrayOutputStream();

		// 1. L59: numModes < 0 (-1), numModes > actualModes (5), truncated varint!
		for (int badModes : new int[] { -1, 5 }) {
			b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, badModes);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, new byte[] { 'A', 'L', 2, (byte) 0x80 }));

		// 2. L146: fastHiddenLo != 0 with chan < 0, chan > 3, emitWord chan mismatch!
		int[][] badHidden = {
			{ -1, 0 },
			{ 4, 0 },
			{ 1, (2 << 2) | 2 } // emitWord channel 2 != fastHiddenChannel 1
		};
		for (int[] bh : badHidden) {
			b.reset();
			writeV2ModePrefix(b, 1, 1, 0, bh[0], bh[1], 0L, 1L << ' ');
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// 3. L333: ef2Count < 0, ef2Count > numNonTerminal, L449 bad EF2 descriptor!
		for (int badEf2 : new int[] { -1, 5 }) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, true);
			writeUInt(b, badEf2);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}
		// Bad EF2 descriptor (actualBase != expectedBase -> L449):
		b.reset();
		writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
		writeMinimalStateMetaAndStart(b, 2, 2, true);
		writeUInt(b, 1); // ef2Count = 1
		writeUInt(b, 2); // state 2
		// valid stopCount=1, stopsOnCrlf=true, stop char='X' instead of '"' -> mismatch!
		long badDesc = 1L | ((long) 'X' << 8) | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		writeULong(b, badDesc);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// 4. L181, L190, L460, L469, L473, L506, L510, L515: classShift, numClasses, numUniqueRows, RLE & trans edges!
		int[][] badGrid = {
			{ -1, 1 }, { 8, 1 }, { 0, 0 }, { 0, 2 }
		};
		for (int[] bg : badGrid) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0); // ef2Count = 0
			writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR); // startTrans
			b.write(0); // useDirect = 0
			writeUInt(b, bg[0]); writeUInt(b, bg[1]);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// Bad RLE bytes in cClass (L469 hdr < 0, L473 count > remaining):
		for (int badHdr : new int[] { -1, 200 << 1 }) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0);
			writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR);
			b.write(0);
			writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, badHdr); b.write(0);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// Bad RLE shorts in startTrans (L506 hdr < 0, L510 count > remaining, L515 v < Short.MIN_VALUE & > Short.MAX_VALUE):
		for (int badHdr : new int[] { -1, 200 << 1 }) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0);
			writeUInt(b, badHdr); writeSInt(b, -1);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}
		for (int badVal : new int[] { Short.MIN_VALUE - 5, Short.MAX_VALUE + 5 }) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0);
			writeUInt(b, 127 << 1); writeSInt(b, badVal);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// Bad numUniqueRows (L190: 0, 5) & bad trans edge tId < 1 / > numStates (L460: edge = -2? No, tId = -edge-1 -> edge=-1 is EDGE_ERROR, edge=-5 -> tId=4 > 2)!
		for (int badUr : new int[] { 0, 5 }) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0);
			writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR);
			b.write(0); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, 127 << 1); b.write(0); // cClass
			writeUInt(b, badUr);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}
		// Bad uniqueRows trans edge (-5 -> tId = 4 > numStates 2 -> L460!):
		b.reset();
		writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
		writeMinimalStateMetaAndStart(b, 2, 2, false);
		writeUInt(b, 0);
		writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR);
		b.write(0); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 127 << 1); b.write(0);
		writeUInt(b, 1); // numUniqueRows = 1
		writeUInt(b, 1 << 1); writeSInt(b, 0); // rowOffset
		writeUInt(b, 0); writeSInt(b, -5);     // uniqueRows[0] = -5 (tId = 4 > 2)!
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// 5. L365, L377, L384: EF8 section malformed guards!
		int[][] badEf8 = {
			{ 0, 128, 1, 1 },         // ef8NumMinterms < 1 (L365)
			{ 300, 128, 1, 1 },       // ef8NumMinterms > MAX_EF8_MINTERMS (L365)
			{ 2, 128, 0, 1 },         // delta < 1 (L377)
			{ 2, 128, 0x200000, 1 },  // delta > MAX_CODE_POINT - prev (L377)
			{ 1, 128, 0, 0 },         // ef8UniqueRows < 1 (L384)
			{ 1, 128, 0, 5 }          // ef8UniqueRows > numNonTerminal (L384)
		};
		for (int[] e : badEf8) {
			b.reset();
			writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
			writeMinimalStateMetaAndStart(b, 2, 2, false);
			writeUInt(b, 0);
			writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR);
			b.write(0); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, 127 << 1); b.write(0);
			writeUInt(b, 1);
			writeUInt(b, 1 << 1); writeSInt(b, 0);
			writeUInt(b, 0); writeSInt(b, FlatLexerTable.EDGE_ERROR);
			b.write(1); // hasEf8 = 1!
			writeUInt(b, e[0]);
			writeUInt(b, e[1]);
			if (e[0] == 2) {
				writeUInt(b, e[2]);
			}
			writeUInt(b, e[3]);
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// 6. Truncated-stream sweep across L181, L190, L333, L365, L377, L384, L469, L506!
		// Build a full valid V2 mode payload and test truncated prefixes at exact varint boundaries!
		b.reset();
		writeV2ModePrefix(b, 2, 2, 0, -1, 0, 0L, 0L);
		writeMinimalStateMetaAndStart(b, 2, 2, false);
		int posEf2 = b.size();
		writeUInt(b, 0); // ef2Count
		int posStartRle = b.size();
		writeUInt(b, 127 << 1); writeSInt(b, FlatLexerTable.EDGE_ERROR);
		b.write(0); // useDirect
		int posClassShift = b.size();
		writeUInt(b, 0); writeUInt(b, 1);
		int posCClass = b.size();
		writeUInt(b, 127 << 1); b.write(0);
		int posNumUnique = b.size();
		writeUInt(b, 1);
		writeUInt(b, 1 << 1); writeSInt(b, 0);
		writeUInt(b, 0); writeSInt(b, FlatLexerTable.EDGE_ERROR);
		b.write(1); // hasEf8 = 1
		int posEf8Num = b.size();
		writeUInt(b, 2); // ef8NumMinterms = 2
		writeUInt(b, 128); // first = 128
		int posEf8Delta = b.size();
		writeUInt(b, 100); // delta = 100
		int posEf8Rows = b.size();
		writeUInt(b, 1);
		byte[] fullV2 = b.toByteArray();
		int[] truncPoints = { posEf2, posStartRle, posClassShift, posCClass, posNumUnique, posEf8Num, posEf8Delta, posEf8Rows };
		for (int tp : truncPoints) {
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, Arrays.copyOf(fullV2, tp)));
		}
	}

	@Test
	public void testDfaFlatSupportAndFourScannersTargetedBranchSweep() {
		// 1. DfaFlatSupport L36, L75, L86, L92, L119, L180, L192, L205, L217!
		ATN atn = buildSimpleLexerAtn(10);
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(null, atn);
		Lexer stubLexer = new Lexer(CharStreams.fromString("a\nb ")) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "L.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		stubLexer.setInterpreter(sim);

		// Build a compressed AOT FlatLexerTable with:
		//   state 1 (start): KIND_NONE
		//   state 2: KIND_PLAIN_KEYWORD (type 1)
		//   state 3: KIND_SKIP (for '\n' / '\r' / ' ')
		//   state 4: KIND_CHANNEL (hidden channel 1, type 2)
		//   state 5: multiline walk -> state 2 after '\n'
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		startTrans['a'] = 2; // walks into compressed state 2
		startTrans['\n'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 3); // non-plain terminal skip on '\n'!
		startTrans['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 3); // non-plain terminal skip on '\r'!
		startTrans[' '] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 3);
		startTrans['h'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 4); // hidden channel 1!
		startTrans['m'] = 5; // multiline walk: 'm' -> '\n' -> state 2!

		byte[] charClass = new byte[128]; // 4 classes: 0=other, 1='a'/'b', 2='\n', 3='\r'
		charClass['a'] = 1;
		charClass['b'] = 1;
		charClass['\n'] = 2;
		charClass['\r'] = 3;
		short[] trans = new short[6 * 4]; // states 0..5, shift=2 (stride 4)
		Arrays.fill(trans, FlatLexerTable.EDGE_ERROR);
		trans[2 * 4 + 1] = 2; // state 2 loops on 'a'/'b'
		trans[5 * 4 + 2] = 2; // state 5 transitions on '\n' -> state 2 (triggers line break walker!)
		trans[5 * 4 + 3] = 2; // state 5 transitions on '\r' -> state 2!

		int[] stateMeta = new int[6];
		stateMeta[1] = 0;
		stateMeta[2] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;
		stateMeta[3] = (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | 1;
		stateMeta[4] = (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT) | (1 << FlatLexerTable.META_CHANNEL_SHIFT) | 2;
		stateMeta[5] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;

		// Register AOT blob source on atn so hasAotLexer(dfa.atnStartState) == true before testing existing.isAot() (L36)!
		StaticLexerDfaSupport.register(atn, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return ""; }
		});
		// AOT table constructed with KIND_PLAIN (hasKeywords == false), then stateMeta[2] flipped to KIND_PLAIN_KEYWORD
		// to exercise kind == KIND_PLAIN_KEYWORD && kwTable == null FALSE across all scanners!
		FlatLexerTable aotTblNoKw = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 5, 0, startTrans, null, charClass, 2, trans, stateMeta,
			new long[12], 1L << ' ', true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_AOT);
		dfa.casFlatLexer(null, aotTblNoKw);
		assertSame(aotTblNoKw, DfaFlatSupport.tryAttachAotLexer(dfa)); // L36 existing.isAot()!

		// L119 bad args: keepChannel < -1, > 0, pos < 0, limit <= pos, limit > length:
		int flagsAll = ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1; // keepChannel = 0
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "ab", 2, 0, 0 - 1));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "ab", 2, 0, 3));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "ab", 2, -1, flagsAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "ab", 1, 1, flagsAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "ab", 5, 0, flagsAll));

		// L180, L192, L205, L217: walk '\n', '\r' (followed by '\n' vs not), multiline 'm\na', and KIND_PLAIN_KEYWORD w/ kwTable==null!
		stateMeta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 1;
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "aa", 2, 0, flagsAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "\nm\nb", 4, 0, flagsAll));
		stateMeta[2] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;
		long tok1 = DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "\n\r\nhm\na ", 8, 0, flagsAll);
		assertTrue(tok1 != Long.MIN_VALUE);
		assertEquals(1, ((int) tok1) >>> 16);
		assertEquals(0, ((int) tok1) & 0xFFFF);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "h", 1, 0, flagsAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, stubLexer, "\r ", 2, 0, flagsAll));

		// Now sweep KIND_PLAIN_KEYWORD with kwTable == null + extMask + '\r' (crFree true vs false) across ALL 4 scanners!
		FlatLexerTable tblCr = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 5, 0, startTrans, null, charClass, 2, trans, stateMeta,
			new long[12], 1L << ' ', false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		FlatLexerTable tblCrFree = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 5, 0, startTrans, null, charClass, 2, trans, stateMeta,
			new long[12], 1L << ' ', true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		byte[] directTrans = new byte[6 * 128];
		Arrays.fill(directTrans, (byte) FlatLexerTable.EDGE_ERROR);
		directTrans[2 * 128 + 'a'] = 2;
		directTrans[2 * 128 + 'b'] = 2;
		FlatLexerTable directSpaceTab = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 5, 0, startTrans, directTrans, null, 0, null, stateMeta,
			new long[12], (1L << ' ') | (1L << '\t'), true, true, 0L, -1, true, 0, (byte) 0);
		FlatLexerTable directGeneral = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 5, 0, startTrans, directTrans, null, 0, null, stateMeta,
			new long[12], 1L << ' ', false, false, 0L, -1, false, 0, (byte) 0);

		// Flip stateMeta[2] to KIND_PLAIN_KEYWORD after construction so kwTable == null inside inner scan loops!
		stateMeta[2] = (FlatLexerTable.KIND_PLAIN_KEYWORD << FlatLexerTable.META_KIND_SHIFT) | 1;
		long[] out = new long[32];
		String sample = "ab \r\nab\r a ";
		byte[] sampleBytes = sample.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		long bytePosLim = (((long) sampleBytes.length) << 32);
		int pageHeader = ((0 & 0xFF) << 23) | ((32 & 0x1FF) << 14)
			| ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12)
			| 1 | FlatLexerTable.CHUNK_SAFE_COORDS;
		int packedParams = ((0 & 0xFF) << 23) | ((32 & 0x1FF) << 14)
			| ((FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12) | 1;

		// 1) FlatLexerTableSupport.scanPageCompressedExt (L507, L574, L779):
		assertTrue(FlatLexerTableSupport.scanPageCompressedExt(tblCr, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerTableSupport.scanPageCompressedExt(tblCrFree, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerTableSupport.scanPageGeneral(directGeneral, sample, out, 0, sim, pageHeader) >= 0);

		// 2) FlatLexerCharChunkScanner.scanPageCompressedExt & scanPageLineFreeCompressedExt (L311, L403, L492, L576):
		assertTrue(FlatLexerCharChunkScanner.scanPageCompressedExt(tblCr, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerCharChunkScanner.scanPageCompressedExt(tblCrFree, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tblCr, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tblCrFree, sample, out, 0, sim, pageHeader) >= 0);

		// 3) FlatLexerLineFreeScanner.scanPage (direct spaceTab, compressedExt, general) + scanPageCompressedExtDirect:
		assertTrue(FlatLexerLineFreeScanner.scanPageCompressedExtDirect(tblCr, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerLineFreeScanner.scanPageCompressedExtDirect(tblCrFree, sample, out, 0, sim, pageHeader) >= 0);
		assertTrue(FlatLexerLineFreeScanner.scanPage(tblCr, sample, out, 0, sim, packedParams) >= 0);
		assertTrue(FlatLexerLineFreeScanner.scanPage(tblCrFree, sample, out, 0, sim, packedParams) >= 0);
		assertTrue(FlatLexerLineFreeScanner.scanPage(directSpaceTab, sample, out, 0, sim, packedParams) >= 0);
		assertTrue(FlatLexerLineFreeScanner.scanPage(directGeneral, sample, out, 0, sim, packedParams) >= 0);

		// 4) FlatLexerByteLineFreeScanner.scanPage (direct spaceTab, compressedExt, general):
		assertTrue(FlatLexerByteLineFreeScanner.scanPage(tblCr, sampleBytes, bytePosLim, out, sim, packedParams) >= 0);
		assertTrue(FlatLexerByteLineFreeScanner.scanPage(tblCrFree, sampleBytes, bytePosLim, out, sim, packedParams) >= 0);
		assertTrue(FlatLexerByteLineFreeScanner.scanPage(directSpaceTab, sampleBytes, bytePosLim, out, sim, packedParams) >= 0);
		assertTrue(FlatLexerByteLineFreeScanner.scanPage(directGeneral, sampleBytes, bytePosLim, out, sim, packedParams) >= 0);
	}

	@Test
	public void testDfaStateEdgeSupportAndFlatLexerStateBranches() {
		// 1. DFAStateEdgeSupport L134 (putNonAsciiEdge: dfaBacked false, maxIndex >= limit, k >= 32, k < 16 vs >= 16)!
		ATN atn = buildSimpleLexerAtn(10);
		DFA dfa = atn.modeToDFA[0];
		DFAState target = new DFAState(dfa, new ATNConfigSet());
		// Non-dfaBacked EmptyEdgeMap with maxIndex = 64 -> L134 dfaBacked == false!
		AbstractEdgeMap<DFAState> nonDfa = new EmptyEdgeMap<DFAState>(0, 64);
		AbstractEdgeMap<DFAState> r1 = DFAStateEdgeSupport.putNonAsciiEdge(nonDfa, 5, target);
		assertTrue(r1 instanceof SingletonEdgeMap);
		// dfaBacked with maxIndex == 20 (cap 32 > maxIndex for k=20 -> next.maxIndex >= cap FALSE!)
		AbstractEdgeMap<DFAState> smallDfa = EmptyEdgeMap.forDfa(0, 20);
		AbstractEdgeMap<DFAState> r2 = DFAStateEdgeSupport.putNonAsciiEdge(smallDfa, 20, target);
		assertTrue(r2 instanceof SingletonEdgeMap);
		// dfaBacked with maxIndex == 64 and k == 40 (>= 32 -> k < 32 FALSE!)
		AbstractEdgeMap<DFAState> hiKey = EmptyEdgeMap.forDfa(0, 64);
		AbstractEdgeMap<DFAState> r3 = DFAStateEdgeSupport.putNonAsciiEdge(hiKey, 40, target);
		assertTrue(r3 instanceof SingletonEdgeMap);
		// dfaBacked with maxIndex == 64 and k == 20 (16 <= k < 32 -> cap = 32, promotes to HashEdgeMap!)
		AbstractEdgeMap<DFAState> promo = EmptyEdgeMap.forDfa(0, 64);
		AbstractEdgeMap<DFAState> r4 = DFAStateEdgeSupport.putNonAsciiEdge(promo, 20, target);
		assertTrue(r4 instanceof HashEdgeMap);
		// dfaBacked with maxIndex >= COMPACT_RANGE_PROMOTION_LIMIT (e.g. 5000):
		AbstractEdgeMap<DFAState> huge = EmptyEdgeMap.forDfa(0, (int) HashEdgeMap.COMPACT_RANGE_PROMOTION_LIMIT + 10);
		AbstractEdgeMap<DFAState> r5 = DFAStateEdgeSupport.putNonAsciiEdge(huge, 5, target);
		assertTrue(r5 instanceof SingletonEdgeMap);

		// 2. DFAStateEdgeSupport L360 (HashEdgeMap !isDirectIndex), L451, L688, L833, L890!
		DFAState owner = new DFAState(dfa, new ATNConfigSet());
		owner.setTarget(200, target);
		owner.setTarget(300, target);
		assertNotNull(owner.getTarget(200));
		assertNotNull(owner.getTarget(300));
		// Dense ASCII + non-ASCII copy-out via getEdgeMap() (hits L833/L890 hasAscii=true with ASCII & non-ASCII keys!):
		owner.setTarget('a', target);
		owner.setTarget('b', target);
		assertEquals(4, owner.getEdgeMap().size());

		// 3. FlatLexerState & DfaFlatSupport L75/L92:
		FlatLexerState fs = dfa.rawFlatState();
		assertNotNull(fs);
		fs.missesAndRebuilds = Integer.MIN_VALUE; // packed < 0!
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(dfa, owner, 1));
		// Verify getOrBuildFlatLexer with stale epoch table (DfaFlatSupport L75):
		FlatLexerTable staleTbl = new FlatLexerTable(
			dfa, owner, dfa.getClearEpoch() + 99, 1, 0, new short[128], null, new byte[128], 2, new short[8],
			new int[2], new long[4], 0L, true, false, 0L, -1, true, 0, (byte) 0);
		dfa.casFlatLexer(dfa.rawFlatLexer(), staleTbl);
		assertNull(DfaFlatSupport.getOrBuildFlatLexer(dfa, owner, 1));

		// 4. FlatLexerTableBuilder L440 (sealed/lfLoop/crLoop/hasNonSelfEdge/raw['\r']/raw['\n']), L499, L638!
		DFA bDfa = buildSimpleLexerAtn(10).modeToDFA[0];
		DFAState bs0 = new DFAState(bDfa, new ATNConfigSet().clone(true));
		bs0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		// State A: sealed self-loop on 'a' + '\n' (lfLoop=true)
		DFAState stLf = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stLf.setAcceptState(new AcceptStateInfo(1));
		stLf.setTarget('a', stLf);
		stLf.setTarget('\n', stLf);
		stLf.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('a' - 64), true, true, false, 0L, 1L << ('a' - 64));
		// State B: sealed self-loop on 'b' + '\r' (crLoop=true)
		DFAState stCr = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stCr.setAcceptState(new AcceptStateInfo(1));
		stCr.setTarget('b', stCr);
		stCr.setTarget('\r', stCr);
		stCr.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('b' - 64), true, false, true, 0L, 1L << ('b' - 64));
		// State C: sealed self-loop on 'c' + non-self edge 'x' -> stLf (hasNonSelfEdge=true)
		DFAState stNonSelf = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stNonSelf.setAcceptState(new AcceptStateInfo(1));
		stNonSelf.setTarget('c', stNonSelf);
		stNonSelf.setTarget('x', stLf);
		stNonSelf.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('c' - 64), true, false, false, 0L, 1L << ('c' - 64));
		// State D: sealed self-loop on 'd' with '\r' = ERROR but '\n' = MISS (unpopulated), and State E with '\r' = MISS!
		DFAState stMissLf = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stMissLf.setAcceptState(new AcceptStateInfo(1));
		stMissLf.setTarget('d', stMissLf);
		stMissLf.setTarget('\r', org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		stMissLf.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('d' - 64), true, false, false, 0L, 1L << ('d' - 64));
		DFAState stMissCr = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stMissCr.setAcceptState(new AcceptStateInfo(1));
		stMissCr.setTarget('e', stMissCr);
		stMissCr.setTarget('\n', org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		stMissCr.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('e' - 64), true, false, false, 0L, 1L << ('e' - 64));
		// State F: sealed self-loop on 'f' with BOTH '\r' and '\n' = ERROR -> FLAG_SEALED_EXIT + START_SELF_LOOP_BASE!
		DFAState stSealed = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stSealed.setAcceptState(new AcceptStateInfo(1));
		for (int c = 0; c < 128; c++) {
			stSealed.setTarget(c, c == 'f' ? stSealed : org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		}
		stSealed.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('f' - 64), true, false, false, 0L, 1L << ('f' - 64));
		// State G (L638: actions.length == 1 vs > 1):
		DFAState stSkip1 = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stSkip1.setAcceptState(new AcceptStateInfo(1, new org.antlr.v4.runtime.atn.LexerActionExecutor(
			new LexerAction[] { org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE })));
		DFAState stSkip2 = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stSkip2.setAcceptState(new AcceptStateInfo(1, new org.antlr.v4.runtime.atn.LexerActionExecutor(
			new LexerAction[] { org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE, org.antlr.v4.runtime.atn.LexerMoreAction.INSTANCE })));
		bs0.setTarget('a', stLf);
		bs0.setTarget('b', stCr);
		bs0.setTarget('c', stNonSelf);
		bs0.setTarget('d', stMissLf);
		bs0.setTarget('e', stMissCr);
		bs0.setTarget('f', stSealed);
		bs0.setTarget(' ', stSkip1);
		bs0.setTarget('\t', stSkip2);
		FlatLexerTable builtFlat = FlatLexerTableBuilder.build(bDfa, bs0, 0, 10);
		assertNotNull(builtFlat);
		assertTrue(builtFlat.startTransTable()['f'] > FlatLexerTable.START_SELF_LOOP_BASE);
	}

	@Test
	public void flatLexerTableBuilderAndV2DecoderEdgeBranches() throws Exception {
		DFA bDfa = buildSimpleLexerAtn(10).modeToDFA[0];
		DFAState bs0 = new DFAState(bDfa, new ATNConfigSet().clone(true));
		bs0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		DFAState stSealed = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stSealed.setAcceptState(new AcceptStateInfo(1));
		for (int c = 0; c < 128; c++) {
			stSealed.setTarget(c, c == 'f' ? stSealed : org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		}
		stSealed.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('f' - 64), true, false, false, 0L, 1L << ('f' - 64));

		// 5. FlatLexerTableBuilder additional branches: build() returning null (L80), atnRules > DIRECT_BYTE_MAX_ATN_RULES (L183),
		//    actions == null (L608), mintermCache with 0 materialized edges / > MAX_FLAT_NON_ASCII_MINTERMS (L100-102),
		//    buildRawHiTransitions returning null (L351) & bfsId == 0 (L343)
		DFAState acceptStart = new DFAState(bDfa, new ATNConfigSet().clone(true));
		acceptStart.setAcceptState(new AcceptStateInfo(1));
		assertNull(FlatLexerTableBuilder.build(bDfa, acceptStart, 0, 10)); // L80 null
		// State with LexerActionExecutor whose lexerActions == null (L608)
		org.antlr.v4.runtime.atn.LexerActionExecutor nullActsExec =
			new org.antlr.v4.runtime.atn.LexerActionExecutor(new LexerAction[0]);
		org.antlr.v4.runtime.atn.ReflectTestSupport.setField(nullActsExec, "lexerActions", null);
		DFAState stNullActs = new DFAState(bDfa, new ATNConfigSet().clone(true));
		stNullActs.setAcceptState(new AcceptStateInfo(1, nullActsExec));
		bs0.setTarget('z', stNullActs);
		// Exceed DIRECT_BYTE_MAX_ATN_RULES (128) -> compressed transitions (L183)
		ATN bigRulesAtn = buildSimpleLexerAtn(10);
		bigRulesAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[200];
		DFA bigRulesDfa = bigRulesAtn.modeToDFA[0];
		DFAState brS0 = new DFAState(bigRulesDfa, new ATNConfigSet().clone(true));
		brS0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		brS0.setTarget('a', stSealed);
		FlatLexerTable compTbl = FlatLexerTableBuilder.build(bigRulesDfa, brS0, 0, 10);
		assertNotNull(compTbl);
		assertNull(compTbl.directTrans);

		// 6. StaticLexerDfaV2Decoder edge branches: reserveExpanded(bytes < 0) (L106),
		//    isValidTransEdge tId < 1 / > numStates (L460), readRleBytes/readRleShorts hdr < 0 / count > len-i (L469,473,506,510),
		//    decodeAndPublishAllV2 numModes < 0 / pos > raw.length (L59)
		StaticLexerDfaDecoder dec = new StaticLexerDfaDecoder(new byte[] { (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x0F });
		Object v2 = org.antlr.v4.runtime.atn.ReflectTestSupport.newInstance(
			StaticLexerDfaV2Decoder.class, new Class<?>[] { StaticLexerDfaDecoder.class }, dec);
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
			v2, "reserveExpanded", new Class<?>[] { long.class }, -1L)); // L106 bytes < 0L
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			StaticLexerDfaV2Decoder.class, "isValidTransEdge", new Class<?>[] { int.class, int.class, int.class }, -10, 4, 4)); // tId == 9 > 4 (L460)
		// hdr < 0 (readUInt returns -1 on 0xFFFFFFFF varint) in readRleBytes (L469) & readRleShorts (L506)
		assertNull(org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
			v2, "readRleBytes", new Class<?>[] { int.class, int.class }, 4, 4));
		dec.pos = 0;
		assertNull(org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
			v2, "readRleShorts", new Class<?>[] { int.class }, 4));
		// count > len - i (hdr = 100 -> count = 51 > 4) in readRleBytes (L473) & readRleShorts (L510)
		StaticLexerDfaDecoder decBigCount = new StaticLexerDfaDecoder(new byte[] { 100, 0 });
		Object v2Big = org.antlr.v4.runtime.atn.ReflectTestSupport.newInstance(
			StaticLexerDfaV2Decoder.class, new Class<?>[] { StaticLexerDfaDecoder.class }, decBigCount);
		assertNull(org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
			v2Big, "readRleBytes", new Class<?>[] { int.class, int.class }, 4, 4));
		decBigCount.pos = 0;
		assertNull(org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
			v2Big, "readRleShorts", new Class<?>[] { int.class }, 4));
		// decodeAndPublishAllV2 with truncated header (base.pos > raw.length -> L59)
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(bDfa, bDfa.atnStartState.atn, 0,
			new byte[] { 'A', '4', 2, (byte) 0x80 }));

		// 7. FlatLexerTableBuilder L100-102 (unmaterialized mintermCache, mintermCount==0, > MAX_FLAT_NON_ASCII_MINTERMS),
		//    L183 (atnStates > DIRECT_BYTE_MAX_ATN_STATES), L215/343/351 (buildRawHiTransitions returning null),
		//    L495 (EXCLUSION_TAG_BIT != 0 & raw['\r'] != EDGE_ERROR on sealed plain state)
		ATN bigStatesAtn = buildSimpleLexerAtn(10);
		for (int i = 0; i < 600; i++) {
			bigStatesAtn.addState(new org.antlr.v4.runtime.atn.BasicState());
		}
		DFA bigStatesDfa = bigStatesAtn.modeToDFA[0];
		DFAState bs0Big = new DFAState(bigStatesDfa, new ATNConfigSet().clone(true));
		bs0Big.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		bs0Big.setTarget('a', stSealed);
		FlatLexerTable compStatesTbl = FlatLexerTableBuilder.build(bigStatesDfa, bs0Big, 0, 10);
		assertNotNull(compStatesTbl);
		assertNull(compStatesTbl.directTrans); // L183 atnStates > DIRECT_BYTE_MAX_ATN_STATES!

		// mintermCache published with 0 materialized edges (L100), mintermCount == 0 (L101), > MAX (L102),
		// and materialized edge targeting a predicated state -> buildRawHiTransitions returns null (L215, L343, L351)!
		ATN mtAtn = buildSimpleLexerAtn(10);
		DFA mtDfa = mtAtn.modeToDFA[0];
		DFAState mtS0 = new DFAState(mtDfa, new ATNConfigSet().clone(true));
		mtS0.stateNumber = 0;
		mtS0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		mtDfa.s0.set(mtS0);
		mtDfa.states.put(mtS0, mtS0);
		Class<?> mmCls = Class.forName("org.antlr.v4.runtime.atn.LexerModeMinterms");
		Class<?> mmbCls = Class.forName("org.antlr.v4.runtime.atn.LexerModeMintermsBuilder");
		Object mm = org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			mmbCls, "build", new Class<?>[] { ATN.class, int.class }, mtAtn, 0);
		assertNotNull(mm);
		Object reg = org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(mtAtn, "getOptRegistry", new Class<?>[0]);
		org.antlr.v4.runtime.atn.LexerMintermEdgeCache mtCache =
			(org.antlr.v4.runtime.atn.LexerMintermEdgeCache) org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(
				reg, "publishMintermEdgeCache",
				new Class<?>[] { int.class, DFA.class, DFAState.class, int.class, mmCls },
				0, mtDfa, mtS0, mtDfa.getClearEpoch(), mm);
		assertNotNull(mtCache);
		assertNotNull(FlatLexerTableBuilder.build(mtDfa, mtS0, mtDfa.getClearEpoch(), 1)); // L100 !hasMaterializedNonAsciiEdges
		// Materialize a non-ASCII edge pointing to a predicated state so bfsId==0 / skipped -> rawHi == null (L215/351)!
		DFAState predTarget = new DFAState(mtDfa, new ATNConfigSet().clone(true));
		predTarget.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(org.antlr.v4.runtime.atn.SemanticContext.NONE, 1)
		};
		org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(mtCache, "put",
			new Class<?>[] { DFAState.class, int.class, DFAState.class }, mtS0, 0x00C5, predTarget);
		assertNotNull(FlatLexerTableBuilder.build(mtDfa, mtS0, mtDfa.getClearEpoch(), 1)); // L215/351 rawHi == null
		// Set mintermCount == 0 (L101) and mintermCount == 500 > MAX (L102)
		int origMc = mtCache.getMintermCount();
		org.antlr.v4.runtime.atn.ReflectTestSupport.setField(mtCache, "mintermCount", Integer.valueOf(0));
		assertNotNull(FlatLexerTableBuilder.build(mtDfa, mtS0, mtDfa.getClearEpoch(), 1));
		org.antlr.v4.runtime.atn.ReflectTestSupport.setField(mtCache, "mintermCount", Integer.valueOf(10000));
		assertNotNull(FlatLexerTableBuilder.build(mtDfa, mtS0, mtDfa.getClearEpoch(), 1));
		org.antlr.v4.runtime.atn.ReflectTestSupport.setField(mtCache, "mintermCount", Integer.valueOf(origMc));

		// StaticLexerDfaV2Decoder L449 (isValidEf2Descriptor with expectedBase == 0L and != actualBase)
		Class<?>[] vedSig = new Class<?>[] { long.class, int.class, long.class, long.class };
		long descStop1 = 1L | (((long) 'x') << 8) | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			StaticLexerDfaV2Decoder.class, "isValidEf2Descriptor", vedSig,
			descStop1, FlatLexerTable.FLAG_HAS_SELF_LOOP, 0L, 0L)); // expectedBase == 0L
		long allButCrLf = ~((1L << '\r') | (1L << '\n'));
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic(
			StaticLexerDfaV2Decoder.class, "isValidEf2Descriptor", vedSig,
			descStop1, FlatLexerTable.FLAG_HAS_SELF_LOOP, allButCrLf, ~0L)); // expectedBase != actualBase
	}
}
