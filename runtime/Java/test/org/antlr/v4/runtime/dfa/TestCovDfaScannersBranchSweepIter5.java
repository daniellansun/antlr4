/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 comprehensive branch sweep across the flat lexer scanner family
 * ({@link FlatLexerTable}, {@link FlatLexerByteScanner},
 * {@link FlatLexerLineFreeScanner}, {@link FlatLexerByteLineFreeScanner},
 * {@link FlatLexerCharChunkScanner}, {@link FlatLexerCharChunkMultilineWalker},
 * {@link FlatLexerTableSupport}, {@link FlatLexerByteTableSupport}) and
 * {@link DfaFlatSupport}.
 */
public class TestCovDfaScannersBranchSweepIter5 {

	private static final int TYPE_ID = 1;
	private static final int TYPE_PLUS = 2;
	private static final int TYPE_NL = 3;
	private static final int TYPE_WS_SKIP = 4;
	private static final int TYPE_WS_HID = 5;
	private static final int TYPE_ML = 6;
	private static final int TYPE_EXCL = 7;

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	/**
	 * Builds a lexer ATN with 19 keywords ("aa".."as") + ID ([a-z]+) so
	 * {@code LexerKeywordTable} attaches cleanly onto mode 0.
	 */
	private static ATN buildKeywordLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 30);
		TokensStartState mode0 = new TokensStartState();
		addState(atn, mode0, -1);
		atn.modeToStartState.add(mode0);
		atn.defineDecisionState(mode0);

		int totalRules = 20;
		RuleStartState[] starts = new RuleStartState[totalRules];
		RuleStopState[] stops = new RuleStopState[totalRules];
		int[] tokTypes = new int[totalRules];

		for (int k = 0; k < 19; k++) {
			RuleStartState ks = new RuleStartState();
			RuleStopState ke = new RuleStopState();
			ks.stopState = ke;
			addState(atn, ks, k);
			addState(atn, ke, k);
			BasicState c1 = new BasicState();
			addState(atn, c1, k);
			ks.addTransition(new AtomTransition(c1, 'a'));
			c1.addTransition(new AtomTransition(ke, 'a' + k));
			starts[k] = ks;
			stops[k] = ke;
			tokTypes[k] = 10 + k;
			mode0.addTransition(new EpsilonTransition(ks));
		}

		RuleStartState idStart = new RuleStartState();
		RuleStopState idStop = new RuleStopState();
		idStart.stopState = idStop;
		addState(atn, idStart, 19);
		addState(atn, idStop, 19);
		BasicState idMid = new BasicState();
		addState(atn, idMid, 19);
		idStart.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(idStart));
		idMid.addTransition(new EpsilonTransition(idStop));
		starts[19] = idStart;
		stops[19] = idStop;
		tokTypes[19] = TYPE_ID;
		mode0.addTransition(new EpsilonTransition(idStart));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = tokTypes;
		atn.lexerActions = new LexerAction[0];
		DFA dfa0 = new DFA(mode0, 0);
		atn.modeToDFA = new DFA[] { dfa0 };
		atn.decisionToDFA = new DFA[] { dfa0 };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		return atn;
	}

	private static final class SimpleMockLexer extends Lexer {
		private final ATN atn;

		SimpleMockLexer(ATN atn, CharStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "ID" };
		}

		@Override
		public String getGrammarFileName() {
			return "SimpleMock.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	private static int packMeta(int kind, int type, int channel, int flags) {
		return (type & FlatLexerTable.META_TYPE_MASK)
			| ((kind & FlatLexerTable.META_KIND_MASK) << FlatLexerTable.META_KIND_SHIFT)
			| ((channel & FlatLexerTable.META_CHANNEL_MASK) << FlatLexerTable.META_CHANNEL_SHIFT)
			| flags;
	}

	/**
	 * Constructs a rich synthetic {@link FlatLexerTable} covering direct vs
	 * compressed layouts, keyword classification ({@code KIND_PLAIN_KEYWORD}),
	 * {@code KIND_SKIP} with/without {@code FLAG_EOF_ERROR},
	 * {@code KIND_CHANNEL} hidden tokens, single-char plain/LF/non-plain
	 * start entries, multiline LF/CR self-loop, exclusion self-loop, and
	 * configurable {@code fastSkipCrFree} / {@code fastHiddenCrFree} /
	 * {@code fastSkipSpaceTabOnly} flags.
	 */
	private static FlatLexerTable buildRichTable(DFA dfa,
												 DFAState s0,
												 boolean direct,
												 boolean skipSpaceTabOnly,
												 boolean skipCrFree,
												 boolean hiddenCrFree,
												 boolean emitHiddenWord,
												 boolean aot)
	{
		// States:
		// 1: start
		// 2: KIND_PLAIN_KEYWORD ([a-z]+, multi-char walked via edge=2)
		// 3: KIND_PLAIN_KEYWORD ([A-Z]+, sealed self-loop via startTrans = 3 + START_SELF_LOOP_BASE)
		// 4: KIND_SKIP with FLAG_EOF_ERROR ('%' + '%'* -> skip at EOF allowed when eofErr)
		// 5: KIND_SKIP WITHOUT FLAG_EOF_ERROR ('!' + '!'* -> skip at EOF bails)
		// 6: KIND_CHANNEL (channel=1, '#' + [0-9]* -> hidden)
		// 7: KIND_PLAIN multiline ('$' + [a-z\n\r]* -> LF+CR self-loop)
		// 8: KIND_PLAIN exclusion ('"' + [^"]* + '"' -> exclusion self-loop)
		// 9: KIND_PLAIN terminal accept for closing '"'
		// 10: KIND_SKIP 1-char non-plain terminal (';')
		// 11: KIND_CHANNEL 1-char non-plain terminal (',', channel=1)
		// 12: KIND_PLAIN_KEYWORD 1-char non-plain terminal ('_')
		// 13: KIND_PLAIN 1-char '\r' non-plain terminal
		final int numStates = 14;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);

		// 1-char horizontal plain '+' -> -(TYPE_PLUS + 2)
		startTrans['+'] = (short) -(TYPE_PLUS + 2);
		// 1-char '\n' plain -> -(TYPE_NL + START_PLAIN_LF_BASE)
		startTrans['\n'] = (short) -(TYPE_NL + FlatLexerTable.START_PLAIN_LF_BASE);
		// 1-char non-plain terminals (< START_PLAIN_MIN)
		startTrans[';'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 10);
		startTrans[','] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 11);
		startTrans['_'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 12);
		startTrans['\r'] = (short) -(FlatLexerTable.TERM_NON_PLAIN_BASE + 13);

		// Whitespace starts for skip/hidden mask fallback
		startTrans[' '] = 4;
		startTrans['\t'] = 4;
		startTrans['%'] = 4;
		startTrans['!'] = 5;
		startTrans['#'] = 6;
		startTrans['$'] = 7;
		startTrans['"'] = 8;
		for (int c = 'a'; c <= 'z'; c++) {
			startTrans[c] = 2;
		}
		for (int c = 'A'; c <= 'Z'; c++) {
			startTrans[c] = (short) (3 + FlatLexerTable.START_SELF_LOOP_BASE);
		}

		int[] meta = new int[numStates];
		long[] selfMasks = new long[numStates * 2];

		// State 2: KIND_PLAIN_KEYWORD [a-z]+ (non-sealed so multi-char walker handles it)
		long azLo = 0L;
		long azHi = 0L;
		for (int c = 'a'; c <= 'z'; c++) {
			azHi |= 1L << (c - 64);
		}
		selfMasks[2 << 1] = azLo;
		selfMasks[(2 << 1) | 1] = azHi;
		meta[2] = packMeta(FlatLexerTable.KIND_PLAIN_KEYWORD, TYPE_ID, 0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);

		// State 3: KIND_PLAIN_KEYWORD [A-Z]+ (sealed self-loop)
		long upperHi = 0L;
		for (int c = 'A'; c <= 'Z'; c++) {
			upperHi |= 1L << (c - 64);
		}
		selfMasks[3 << 1] = 0L;
		selfMasks[(3 << 1) | 1] = upperHi;
		meta[3] = packMeta(FlatLexerTable.KIND_PLAIN_KEYWORD, TYPE_ID, 0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);

		// State 4: KIND_SKIP with FLAG_EOF_ERROR (' ', '\t', '%')
		long s4Lo = (1L << ' ') | (1L << '\t') | (1L << '%');
		selfMasks[4 << 1] = s4Lo;
		meta[4] = packMeta(FlatLexerTable.KIND_SKIP, TYPE_WS_SKIP, 0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);

		// State 5: KIND_SKIP WITHOUT FLAG_EOF_ERROR ('!')
		selfMasks[5 << 1] = 1L << '!';
		meta[5] = packMeta(FlatLexerTable.KIND_SKIP, TYPE_WS_SKIP, 0, FlatLexerTable.FLAG_HAS_SELF_LOOP);

		// State 6: KIND_CHANNEL (channel = 1, [0-9]*) with FLAG_EOF_ERROR
		long digLo = 0L;
		for (int c = '0'; c <= '9'; c++) {
			digLo |= 1L << c;
		}
		selfMasks[6 << 1] = digLo;
		meta[6] = packMeta(FlatLexerTable.KIND_CHANNEL, TYPE_WS_HID, 1,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);

		// State 7: KIND_PLAIN multiline ('$' + [a-z\n\r]*)
		selfMasks[7 << 1] = 0L;
		selfMasks[(7 << 1) | 1] = azHi;
		meta[7] = packMeta(FlatLexerTable.KIND_PLAIN, TYPE_ML, 0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
				| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);

		// State 8: Exclusion self-loop (stops only on '"') -> transitions to terminal state 9 on '"'
		long exclLo = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long exclHi = ~0L;
		selfMasks[8 << 1] = exclLo;
		selfMasks[(8 << 1) | 1] = exclHi;
		meta[8] = packMeta(FlatLexerTable.KIND_NONE, 0, 0,
			FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP);

		// State 9: terminal accept for closing '"'
		meta[9] = packMeta(FlatLexerTable.KIND_PLAIN, TYPE_EXCL, 0, FlatLexerTable.FLAG_EOF_ERROR);

		// States 10..13: 1-char non-plain terminals
		meta[10] = packMeta(FlatLexerTable.KIND_SKIP, TYPE_WS_SKIP, 0, FlatLexerTable.FLAG_EOF_ERROR);
		meta[11] = packMeta(FlatLexerTable.KIND_CHANNEL, TYPE_WS_HID, 1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[12] = packMeta(FlatLexerTable.KIND_PLAIN_KEYWORD, TYPE_ID, 0, FlatLexerTable.FLAG_EOF_ERROR);
		meta[13] = packMeta(FlatLexerTable.KIND_PLAIN, TYPE_NL, 0, FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks = FlatLexerExclusionScanner.tagExclusionStates(numStates - 1, meta, selfMasks, null);

		byte[] directTrans = null;
		byte[] charClass = null;
		short[] trans = null;
		int classShift = 0;

		if (direct) {
			directTrans = new byte[numStates << 7];
			for (int c = 'a'; c <= 'z'; c++) {
				directTrans[(2 << 7) | c] = 2;
				directTrans[(7 << 7) | c] = 7;
			}
			directTrans[(7 << 7) | '\n'] = 7;
			directTrans[(7 << 7) | '\r'] = 7;
			for (int c = 'A'; c <= 'Z'; c++) {
				directTrans[(3 << 7) | c] = 3;
			}
			directTrans[(4 << 7) | ' '] = 4;
			directTrans[(4 << 7) | '\t'] = 4;
			directTrans[(4 << 7) | '%'] = 4;
			directTrans[(5 << 7) | '!'] = 5;
			for (int c = '0'; c <= '9'; c++) {
				directTrans[(6 << 7) | c] = 6;
			}
			for (int c = 0; c < 128; c++) {
				directTrans[(8 << 7) | c] = (c == '"') ? (byte) -(9 + 1) : (byte) 8;
			}
		}
		else {
			// Identity 128-class compressed table (classShift = 7, stride = 128).
			classShift = 7;
			charClass = new byte[128];
			for (int c = 0; c < 128; c++) {
				charClass[c] = (byte) c;
			}
			trans = new short[numStates << 7];
			for (int c = 'a'; c <= 'z'; c++) {
				trans[(2 << 7) | c] = 2;
				trans[(7 << 7) | c] = 7;
			}
			trans[(7 << 7) | '\n'] = 7;
			trans[(7 << 7) | '\r'] = 7;
			for (int c = 'A'; c <= 'Z'; c++) {
				trans[(3 << 7) | c] = 3;
			}
			trans[(4 << 7) | ' '] = 4;
			trans[(4 << 7) | '\t'] = 4;
			trans[(4 << 7) | '%'] = 4;
			trans[(5 << 7) | '!'] = 5;
			for (int c = '0'; c <= '9'; c++) {
				trans[(6 << 7) | c] = 6;
			}
			for (int c = 0; c < 128; c++) {
				trans[(8 << 7) | c] = (c == '"') ? (short) -(9 + 1) : (short) 8;
			}
		}

		long fastSkipLo = skipSpaceTabOnly
			? ((1L << ' ') | (1L << '\t'))
			: ((1L << ' ') | (1L << '\t') | (1L << '\n') | (1L << '\r'));
		long fastHiddenLo = emitHiddenWord ? ((1L << ' ') | (1L << '\t') | (1L << '\r')) : 0L;
		int fastHiddenEmitWord = emitHiddenWord ? (((TYPE_WS_HID + 1) << 2) | 1) : 0;
		byte extraFlags = (byte) (8 | (aot ? 32 : 0)); // TFLAG_HAS_KEYWORDS (8) | TFLAG_AOT (32)

		return new FlatLexerTable(
			dfa, s0, dfa.getClearEpoch(), numStates, 0,
			startTrans, directTrans, charClass, classShift, trans,
			meta, selfMasks,
			fastSkipLo, skipCrFree, skipSpaceTabOnly,
			fastHiddenLo, 1, hiddenCrFree, fastHiddenEmitWord, extraFlags);
	}

	private static int packParams(int outOff, int outLimit, int flags, int keepChannel, boolean lineFree) {
		int p = ((outOff & 0xFF) << 23)
			| ((outLimit & 0x1FF) << 14)
			| ((flags & 0x3) << 12)
			| ((keepChannel + 1) & 0xFFF);
		return lineFree ? (p | Integer.MIN_VALUE) : p;
	}

	@Test
	public void testAllFlatLexerScannersKeywordSkipHiddenCrAndSafeCoordsBranches() {
		ATN atn = buildKeywordLexerAtn();
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		dfa.s0.set(s0);
		LexerATNSimulator interp = new LexerATNSimulator(null, atn);

		// Build 4 variants covering all 3 dispatch paths (DirectSpaceTab=1, CompressedExt=2, General=0) & crFree=false/true!
		FlatLexerTable directSpaceTab = buildRichTable(dfa, s0, true, true, true, true, false, false);
		FlatLexerTable directGeneral = buildRichTable(dfa, s0, true, false, false, false, true, false);
		FlatLexerTable compExtCrFalse = buildRichTable(dfa, s0, false, false, false, false, false, false);
		FlatLexerTable compExtCrTrue = buildRichTable(dfa, s0, false, false, true, true, true, false);
		FlatLexerTable[] tables = new FlatLexerTable[] {
			directSpaceTab, directGeneral, compExtCrFalse, compExtCrTrue
		};

		// Exercise ALL token kinds: keywords ("aa"), ID ("zz"), sealed keyword ("AA"),
		// 1-char plain ('+'), 1-char LF ('\n'), 1-char non-plain skip (';'), hidden (','), kw ('_'), CR ('\r'),
		// trailing skip at EOF with FLAG_EOF_ERROR ("%%%") and without FLAG_EOF_ERROR ("!!!"),
		// hidden channel ("#12"), multiline ("$ab\ncd\r\nef"), exclusion ("\"hi\nthere\""), CR-LF leading skip ("\r\n aa").
		String[] inputs = new String[] {
			" aa + zz \n AA ; , _ \r #12 %%%\t ",
			" \r\n \r aa + !!!",
			" $ab\ncd\r\nef \"hi\nthere\" + aa",
			" \t\r\n+aa\t\r%!",
			"aa#12#34+"
		};

		long[] out = new long[128];
		int[] flagCombos = new int[] {
			FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE,
			FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, // skipEligible == false!
			FlatLexerTable.FLAG_SKIP_ELIGIBLE,   // hiddenEligible == false!
			0
		};
		int[] keepChannels = new int[] { -1, 0 };

		for (FlatLexerTable tbl : tables) {
			for (String s : inputs) {
				byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
				long posAndLimit = (((long) bytes.length) << 32);
				for (int flags : flagCombos) {
					for (int keep : keepChannels) {
						// Eager String + Eager Byte scanners
						interp.setLine(1);
						interp.setCharPositionInLine(0);
						long rStr = tbl.scanPage(s, out, 0, interp, packParams(0, 64, flags, keep, false));
						assertTrue((int) (rStr >>> 32) >= 0);

						interp.setLine(1);
						interp.setCharPositionInLine(0);
						long rByte = FlatLexerByteScanner.scanPage(tbl, bytes, posAndLimit, out, interp,
							packParams(0, 64, flags, keep, false));
						assertTrue((int) (rByte >>> 32) >= 0);

						// Line-Free String + Line-Free Byte scanners
						long rLfStr = tbl.scanPage(s, out, 0, interp, packParams(0, 64, flags, keep, true));
						assertTrue((int) (rLfStr >>> 32) >= 0);

						long rLfByte = FlatLexerByteScanner.scanPage(tbl, bytes, posAndLimit, out, interp,
							packParams(0, 64, flags, keep, true));
						assertTrue((int) (rLfByte >>> 32) >= 0);
					}
				}
			}

			// Unsafe coordinates (startLine = 1 << 14 -> safeCoords == false) across String + Byte scanners!
			String shortIn = " aa + AA ; , _ \r #12 +";
			byte[] shortBytes = shortIn.getBytes(StandardCharsets.ISO_8859_1);
			interp.setLine(1 << 14);
			interp.setCharPositionInLine(0);
			long uStr = tbl.scanPage(shortIn, out, 0, interp,
				packParams(0, 32, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false));
			assertTrue((int) (uStr >>> 32) >= 0);

			interp.setLine(1 << 14);
			interp.setCharPositionInLine(0);
			long uByte = FlatLexerByteScanner.scanPage(tbl, shortBytes, (((long) shortBytes.length) << 32), out, interp,
				packParams(0, 32, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false));
			assertTrue((int) (uByte >>> 32) >= 0);

			// Direct calls to FlatLexerCharChunkScanner (JDK 21+ gated on auto-dispatch),
			// FlatLexerTableSupport, and FlatLexerLineFreeScanner.scanPageCompressedExtDirect!
			if (tbl.trans != null) {
				for (int flags : flagCombos) {
					for (int keep : keepChannels) {
						int fm = (flags == (FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE))
							? 2 : ((flags != 0) ? 2 : 0);
						int hdrE = packParams(0, 64, flags, keep, false)
							| FlatLexerTable.CHUNK_SAFE_COORDS | (fm << 8);
						int hdrLf = packParams(0, 64, flags, keep, false)
							| FlatLexerTable.CHUNK_SAFE_COORDS | FlatLexerTable.CHUNK_LINE_FREE | (fm << 8);
						for (String s : inputs) {
							interp.setLine(1);
							interp.setCharPositionInLine(0);
							long ccE = FlatLexerCharChunkScanner.scanPageCompressedExt(tbl, s, out, 0, interp, hdrE);
							assertTrue((int) (ccE >>> 32) >= 0);
							long ccL = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tbl, s, out, 0, interp, hdrLf);
							assertTrue((int) (ccL >>> 32) >= 0);
						}
					}
				}
				int hdrEager = packParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false)
					| FlatLexerTable.CHUNK_SAFE_COORDS | (2 << 8);
				int hdrUnsafe = packParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false)
					| (2 << 8);
				interp.setLine(1);
				interp.setCharPositionInLine(0);
				assertTrue((int) (FlatLexerTableSupport.scanPageCompressedExt(tbl, inputs[0], out, 0, interp, hdrEager) >>> 32) > 0);
				assertTrue((int) (FlatLexerCharChunkScanner.scanPageCompressedExt(tbl, inputs[0], out, 0, interp, hdrUnsafe) >>> 32) > 0);
				int hdrLf = packParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false)
					| FlatLexerTable.CHUNK_SAFE_COORDS | FlatLexerTable.CHUNK_LINE_FREE | (2 << 8);
				assertTrue((int) (FlatLexerLineFreeScanner.scanPageCompressedExtDirect(tbl, inputs[0], out, 0, interp, hdrLf) >>> 32) > 0);
				assertTrue((int) (FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tbl, inputs[0], out, 0, interp, hdrUnsafe | FlatLexerTable.CHUNK_LINE_FREE) >>> 32) > 0);
			}
		}
	}

	@Test
	public void testFlatLexerCharChunkBoundaryAndMultilineWalkerBranches() {
		ATN atn = buildKeywordLexerAtn();
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		dfa.s0.set(s0);
		LexerATNSimulator interp = new LexerATNSimulator(null, atn);

		FlatLexerTable compCrFalse = buildRichTable(dfa, s0, false, false, false, false, false, false);
		FlatLexerTable compCrTrue = buildRichTable(dfa, s0, false, false, true, true, true, false);
		long[] out = new long[256];

		// 1. Construct > 4096-char inputs so tokens, leading skips, sealed self-loops, multiline loops,
		//    and exclusion loops straddle exact CHUNK_CHARS (4096) boundaries!
		StringBuilder sb1 = new StringBuilder(5000);
		for (int i = 0; i < 4094; i++) {
			sb1.append(' ');
		}
		sb1.append("\r\n"); // CR at 4094, LF at 4095, then token across boundary!
		sb1.append("AA");
		for (int i = 0; i < 100; i++) {
			sb1.append('A'); // sealed self-loop crossing 4096!
		}
		sb1.append("+");
		// Non-exclusion multiline self-loop spanning > 4096 chars (hits FlatLexerCharChunkMultilineWalker refill + L186!).
		sb1.append('$');
		for (int i = 0; i < 4150; i++) {
			sb1.append('a');
		}
		sb1.append("\n");
		for (int i = 0; i < 50; i++) {
			sb1.append('b');
		}
		sb1.append("\r\n+");
		// Exclusion self-loop spanning > 4096 chars with trailing '\r' right at chunk boundary!
		sb1.append('"');
		for (int i = 0; i < 4150; i++) {
			sb1.append('x');
		}
		sb1.append("\r\ny\"+aa");
		String chunkStr1 = sb1.toString();

		int ccHdrEager = packParams(0, 128, FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0, false)
			| FlatLexerTable.CHUNK_SAFE_COORDS | (2 << 8);
		int ccHdrLf = ccHdrEager | FlatLexerTable.CHUNK_LINE_FREE;

		for (FlatLexerTable tbl : new FlatLexerTable[] { compCrFalse, compCrTrue }) {
			interp.setLine(1);
			interp.setCharPositionInLine(0);
			long resE = FlatLexerCharChunkScanner.scanPageCompressedExt(tbl, chunkStr1, out, 0, interp, ccHdrEager);
			assertTrue((int) (resE >>> 32) > 2048);

			long resLf = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(tbl, chunkStr1, out, 0, interp, ccHdrLf);
			assertTrue((int) (resLf >>> 32) > 2048);
		}

		// 2. Tokens straddling exact CHUNK_CHARS (2048) boundary: sealed self-loop, multi-char loop, trailing '\r', skip at EOF.
		StringBuilder sb2 = new StringBuilder(2400);
		for (int line = 0; line < 10; line++) {
			for (int i = 0; i < 203; i++) {
				sb2.append(' ');
			}
			sb2.append('\n'); // 10 * 204 = 2040
		}
		sb2.append("     zzzzzzzzzz\r\n"); // col = 5, 'z' starts at 2045 and crosses 2048!
		sb2.append("%%%");
		String chunkStr2 = sb2.toString();
		interp.setLine(1);
		interp.setCharPositionInLine(0);
		long r2e = FlatLexerCharChunkScanner.scanPageCompressedExt(compCrFalse, chunkStr2, out, 0, interp, ccHdrEager);
		assertTrue((int) (r2e >>> 32) > 2048);
		long r2l = FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(compCrFalse, chunkStr2, out, 0, interp, ccHdrLf);
		assertTrue((int) (r2l >>> 32) > 2048);
		// Sealed self-loop ('A'+) straddling 2048 + bare '\r' right at index 2047 followed by '\n' at 2048!
		StringBuilder sb3 = new StringBuilder(2200);
		for (int line = 0; line < 10; line++) {
			for (int i = 0; i < 203; i++) {
				sb3.append(' ');
			}
			sb3.append('\n'); // 2040
		}
		sb3.append("    AAAAAAAAA"); // 2044..2052 crosses 2048 in sealed self-loop!
		String chunkStr3 = sb3.toString();
		interp.setLine(1);
		interp.setCharPositionInLine(0);
		assertTrue((int) (FlatLexerCharChunkScanner.scanPageCompressedExt(compCrFalse, chunkStr3, out, 0, interp, ccHdrEager) >>> 32) > 2048);
		assertTrue((int) (FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(compCrFalse, chunkStr3, out, 0, interp, ccHdrLf) >>> 32) > 2048);

		StringBuilder sb4 = new StringBuilder(2100);
		for (int line = 0; line < 10; line++) {
			for (int i = 0; i < 203; i++) {
				sb4.append(' ');
			}
			sb4.append('\n'); // 2040
		}
		sb4.append("       \r\naa+"); // '\r' right at index 2047, '\n' at 2048!
		String chunkStr4 = sb4.toString();
		interp.setLine(1);
		interp.setCharPositionInLine(0);
		assertTrue((int) (FlatLexerCharChunkScanner.scanPageCompressedExt(compCrFalse, chunkStr4, out, 0, interp, ccHdrEager) >>> 32) > 2048);
		assertTrue((int) (FlatLexerCharChunkScanner.scanPageLineFreeCompressedExt(compCrFalse, chunkStr4, out, 0, interp, ccHdrLf) >>> 32) > 2048);

		// 3. Direct FlatLexerCharChunkMultilineWalker boundary guards (L78 tokenStart out of window, L142/L199/L290).
		char[] buf = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		String shortMl = "$aa\nbb";
		shortMl.getChars(0, shortMl.length(), buf, 0);
		// tokenStart < winBase triggers refill branch on L78.
		long winBad = (((long) 2) << 32) | shortMl.length();
		long mlRes = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(compCrFalse, shortMl, buf, winBad, 0, 7);
		assertTrue(mlRes > 0L);
	}

	@Test
	public void testDfaFlatSupportTryAttachAndScanAotSingleStringTokenBranches() {
		// 1. DfaFlatSupport L50: registered AOT lexer source is not a BlobSource -> tryAttachAotLexer returns null!
		ATN badSrcAtn = buildKeywordLexerAtn();
		DFA badDfa = badSrcAtn.modeToDFA[0];
		LexerMintermEdgeCache.registerAotLexerSource(badSrcAtn, "not-a-blob-source");
		assertNull(DfaFlatSupport.tryAttachAotLexer(badDfa));

		// 2. DfaFlatSupport.scanAotSingleStringToken (L119, L123, L143, L180, L192, L205, L217, L220, L230, L231, L258).
		ATN atn = buildKeywordLexerAtn();
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		dfa.s0.set(s0);
		FlatLexerTable aotTbl = buildRichTable(dfa, s0, false, false, false, false, false, true);
		dfa.casFlatLexer(null, aotTbl);

		SimpleMockLexer lex = new SimpleMockLexer(atn, CharStreams.fromString(""));
		int bothFlags = (FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) << 12;
		int keepAll = bothFlags;       // keepChannel = -1 (flagsAndKeep & 0xFFF == 0 -> -1)
		int keepDef = bothFlags | 1;   // keepChannel = 0  (flagsAndKeep & 0xFFF == 1 -> 0)

		// Invalid args (L119): keepChannel > 0, pos < 0, limit <= pos, limit > data.length().
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa", 2, 0, bothFlags | 2));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa", 2, -1, keepAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa", 1, 1, keepAll));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa", 9, 0, keepAll));

		// Non-AOT table in dfa.rawFlatLexer() -> falls through to tryAttachAotLexer -> null (L123).
		FlatLexerTable nonAotTbl = buildRichTable(dfa, s0, false, false, false, false, false, false);
		dfa.casFlatLexer(aotTbl, nonAotTbl);
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa", 2, 0, keepAll));
		dfa.casFlatLexer(nonAotTbl, aotTbl);

		// Multi-char keyword ("aa" -> keyword type 10, L217), sealed keyword ("AA"), 1-char plain ('+'), 1-char LF ('\n').
		long kwRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "aa+", 3, 0, keepAll);
		assertEquals(10, (int) ((kwRes >>> 16) & 0xFFFFL));
		long sealedRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "AA+", 3, 0, keepAll);
		assertEquals(TYPE_ID, (int) ((sealedRes >>> 16) & 0xFFFFL));
		long plusRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "+", 1, 0, keepAll);
		assertEquals(TYPE_PLUS, (int) ((plusRes >>> 16) & 0xFFFFL));
		long nlRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\n", 1, 0, keepAll);
		assertEquals(TYPE_NL, (int) ((nlRes >>> 16) & 0xFFFFL));

		// 1-char '\r' non-plain terminal with CRLF vs bare CR (L192), 1-char skip (';') followed by '+', trailing skip at EOF (L220).
		long crRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\ra", 2, 0, keepAll);
		assertEquals(TYPE_NL, (int) ((crRes >>> 16) & 0xFFFFL));
		long crlfRes = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\r\n", 2, 0, keepAll);
		assertEquals(TYPE_NL, (int) ((crlfRes >>> 16) & 0xFFFFL));
		long skipThenPlus = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "%%+", 3, 0, keepAll);
		assertEquals(TYPE_PLUS, (int) ((skipThenPlus >>> 16) & 0xFFFFL));
		// Trailing skip right up to limit returns Long.MIN_VALUE (L220 acceptPos < limit false).
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "%%", 2, 0, keepAll));

		// Hidden channel with keepChannel == -1 (emitted) vs keepChannel == 0 (skipped when < limit, bails when == limit -> L230/L231).
		long hidKeepAll = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "#12+", 4, 0, keepAll);
		assertEquals(1, (int) (hidKeepAll & 0xFFFFL));
		long hidKeepDef = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "#12+", 4, 0, keepDef);
		assertEquals(TYPE_PLUS, (int) ((hidKeepDef >>> 16) & 0xFFFFL));
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "#12", 3, 0, keepDef));

		// Multiline token with lineDelta != 0 and lineDelta == 0 (L180, L205).
		long mlLf = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "$a\nb+", 5, 0, keepAll);
		assertEquals(TYPE_ML, (int) ((mlLf >>> 16) & 0xFFFFL));
		long mlNoLf = DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "$ab+", 4, 0, keepAll);
		assertEquals(TYPE_ML, (int) ((mlNoLf >>> 16) & 0xFFFFL));

		// Non-ASCII character bails with Long.MIN_VALUE.
		assertEquals(Long.MIN_VALUE, DfaFlatSupport.scanAotSingleStringToken(dfa, lex, "\u03B1", 1, 0, keepAll));
		// getOrBuildFlatLexer when existing is stale vs current + AOT fast path (L36, L75, L86, L92).
		StaticLexerDfaSupport.BlobSource stubBlob = new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		};
		LexerMintermEdgeCache.registerAotLexerSource(atn, stubBlob);
		assertEquals(aotTbl, DfaFlatSupport.tryAttachAotLexer(dfa));
		assertEquals(aotTbl, DfaFlatSupport.getOrBuildFlatLexer(dfa, s0, 1));
	}
}
