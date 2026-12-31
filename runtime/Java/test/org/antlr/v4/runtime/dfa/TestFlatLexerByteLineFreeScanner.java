/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.SynthEnv;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.action;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.charsOf;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.countOf;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.freezeOptimized;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.repeatChar;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.stopOf;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.NL_START_PLAIN;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.NL_TO_SKIP_STATE;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.addRangeLoopRule;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.addSetActionLoopRule;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.addSlashCommentRule;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.buildSynth;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.fillDirect;
import static org.antlr.v4.runtime.dfa.TestFlatLexerByteScannerAndModes.iso;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Focused unit and end-to-end tests for {@link FlatLexerByteLineFreeScanner},
 * {@link FlatLexerByteTableSupport}, and byte-backed
 * {@link FlatLexerLineBreakWalker} parity against {@link FlatLexerTable}.
 */
public class TestFlatLexerByteLineFreeScanner {

	@Test
	public void testByteEagerAndLineFree3WayDispatchSealedCrAndMultilineExcl() {
		SynthEnv env = new SynthEnv();
		long stMask = (1L << ' ') | (1L << '\t');
		long skipCrFreeMask = stMask | (1L << '\n');
		int emitWord = ((5 + 1) << 2) | 1;

		// 3 dispatch modes: dispatch==1 (DirectSpaceTab), dispatch==2 (CompressedExt), dispatch==0 (General / EmitHidden)
		FlatLexerTable directSt = buildSynth(env, true, stMask, true, true, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compExt = buildSynth(env, false, skipCrFreeMask, true, false, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compEmit = buildSynth(env, false, 0L, true, false, (1L << ' ') | (1L << '\r'), 1, false, emitWord, NL_START_PLAIN);
		FlatLexerTable directEmit = buildSynth(env, true, 0L, true, false, (1L << ' ') | (1L << '\r'), 1, false, emitWord, NL_START_PLAIN);

		String[] samples = {
			"  pp  aa\r\nbb\r",
			" \t kk hh ss\r\np",
			"aa\rbb\ncc\r\ndd",
		};
		FlatLexerTable[] tables = { directSt, compExt, compEmit, directEmit };
		int[] keeps = { 0, 0, -1, -1 };

		for (int ti = 0; ti < tables.length; ti++) {
			FlatLexerTable tbl = tables[ti];
			int keep = keeps[ti];
			for (String s : samples) {
				byte[] bs = iso(s);
				int eagerParams = FlatLexerTable.packPageParams(0, 64,
					FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, keep);
				int lfParams = eagerParams | Integer.MIN_VALUE;

				long[] outStrEager = new long[64];
				long[] outByteEager = new long[64];
				env.resetPos(1, 0);
				long rSE = tbl.scanPage(s, outStrEager, 0, env.sim, eagerParams);
				env.resetPos(1, 0);
				long rBE = FlatLexerByteScanner.scanPage(tbl, bs, ((long) bs.length) << 32, outByteEager, env.sim, eagerParams);
				assertEquals("Eager String vs byte[] packed result mismatch on table " + ti + " sample [" + s + "]", rSE, rBE);
				int wE = countOf(rSE);
				for (int i = 0; i < wE; i++) {
					assertEquals("Eager record " + i + " mismatch on table " + ti, outStrEager[i], outByteEager[i]);
				}

				long[] outStrLf = new long[64];
				long[] outByteLf = new long[64];
				long rSL = tbl.scanPage(s, outStrLf, 0, env.sim, lfParams);
				long rBL = FlatLexerByteScanner.scanPage(tbl, bs, ((long) bs.length) << 32, outByteLf, env.sim, lfParams);
				assertEquals("Line-free String vs byte[] packed result mismatch on table " + ti + " sample [" + s + "]", rSL, rBL);
				int wL = countOf(rSL);
				for (int i = 0; i < wL; i++) {
					assertEquals("Line-free record " + i + " mismatch on table " + ti, outStrLf[i], outByteLf[i]);
				}
			}
		}

		// Line-free keepEnc > 1 -> STOP_SLOW, leading-run EOF, non-ASCII miss, and synthetic sealed-without-self-loop ('W')
		int badKeepLf = Integer.MIN_VALUE | 2;
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(directSt, iso("p"), 1L << 32, env.out, env.sim, badKeepLf)));
		int lfKeep0 = Integer.MIN_VALUE | FlatLexerTable.packPageParams(0, 64,
			FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0);
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(compExt, iso("   \n\t "), 6L << 32, env.out, env.sim, lfKeep0)));
		compExt.stateMeta[1] |= FlatLexerTable.FLAG_EOF_ERROR;
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(compExt, iso("   \n\t "), 6L << 32, env.out, env.sim, lfKeep0)));
		compExt.stateMeta[1] &= ~FlatLexerTable.FLAG_EOF_ERROR;
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(directSt, iso("\u00e9"), 1L << 32, env.out, env.sim, lfKeep0)));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(compExt, iso("\u00e9"), 1L << 32, env.out, env.sim, lfKeep0)));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(compEmit, iso("\u00e9"), 1L << 32, env.out, env.sim,
				Integer.MIN_VALUE | FlatLexerTable.packPageParams(0, 64,
					FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1))));
		// Synthetic state 15 ('W') carries FLAG_SEALED_EXIT without FLAG_HAS_SELF_LOOP: t==-2 must NOT bypass non-ASCII check
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(compExt, iso("W\u00e9"), 2L << 32, env.out, env.sim,
				FlatLexerTable.packPageParams(0, 64, FlatLexerTable.FLAG_SKIP_ELIGIBLE, 0))));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(compExt, iso("W\u00e9"), 2L << 32, env.out, env.sim, lfKeep0)));

		// End-to-end multiline exclusion comment /* ... */ and single-line //...\n over Latin-1 byte[] in eager & line-free modes
		AtnBuilder cb = AtnBuilder.lexer(4);
		TokensStartState cts = cb.mode("DEFAULT_MODE");
		addRangeLoopRule(cb, cts, 0, 1, 'a', 'z');
		addSetActionLoopRule(cb, cts, 1, 2, charsOf(' ', '\t', '\r', '\n'), 0);
		addSlashCommentRule(cb, cts, 2, 3, 1);
		// Rule 3: BLOCK = '/*' (~[*])* '*' '/' -> channel(HIDDEN)
		RuleStartState rBlk = cb.lexerRule(3, 4);
		BasicState b1 = cb.basic(3);
		BasicState b2 = cb.basic(3);
		BasicState b3 = cb.basic(3);
		BasicState bAct = cb.basic(3);
		eps(cts, rBlk);
		atom(rBlk, b1, '/');
		atom(b1, b2, '*');
		IntervalSet notStar = new IntervalSet();
		notStar.add(0, Character.MAX_CODE_POINT);
		notStar.remove('*');
		b2.addTransition(new SetTransition(b2, notStar));
		atom(b2, b3, '*');
		atom(b3, bAct, '/');
		action(bAct, rBlk.stopState, 3, 1, false);
		cb.lexerActions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		ATN cmtAtn = cb.buildRaw();
		freezeOptimized(cmtAtn);
		String cmtCorpus = "alpha // short comment\r\nbeta /* multi\r\nline \u00e9 body */ gamma\rdelta";
		fillDirect(cmtAtn, cmtCorpus);
		DFA cmtDfa = cmtAtn.modeToDFA[0];
		FlatLexerTable cmtTbl = FlatLexerTableBuilder.build(cmtDfa, cmtDfa.s0.get(), cmtDfa.getClearEpoch(), 0);
		assertNotNull(cmtTbl);
		byte[] cmtBytes = iso(cmtCorpus);
		int pEager = FlatLexerTable.packPageParams(0, 64,
			FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		int pLf = pEager | Integer.MIN_VALUE;
		long[] cSE = new long[64];
		long[] cBE = new long[64];
		LexerATNSimulator simS = new LexerATNSimulator(cmtAtn);
		LexerATNSimulator simB = new LexerATNSimulator(cmtAtn);
		long rCmtSE = cmtTbl.scanPage(cmtCorpus, cSE, 0, simS, pEager);
		long rCmtBE = FlatLexerByteScanner.scanPage(cmtTbl, cmtBytes, ((long) cmtBytes.length) << 32, cBE, simB, pEager);
		assertEquals("Multiline block + line comment eager String vs byte[] mismatch", rCmtSE, rCmtBE);
		assertEquals(simS.getLine(), simB.getLine());
		assertEquals(simS.getCharPositionInLine(), simB.getCharPositionInLine());
		for (int i = 0; i < countOf(rCmtSE); i++) {
			assertEquals("Multiline eager record " + i + " mismatch", cSE[i], cBE[i]);
		}
		long[] cSL = new long[64];
		long[] cBL = new long[64];
		long rCmtSL = cmtTbl.scanPage(cmtCorpus, cSL, 0, simS, pLf);
		long rCmtBL = FlatLexerByteScanner.scanPage(cmtTbl, cmtBytes, ((long) cmtBytes.length) << 32, cBL, simB, pLf);
		assertEquals("Multiline block + line comment line-free String vs byte[] mismatch", rCmtSL, rCmtBL);
		for (int i = 0; i < countOf(rCmtSL); i++) {
			assertEquals("Multiline line-free record " + i + " mismatch", cSL[i], cBL[i]);
		}
	}

	@Test
	public void testWalkWithLineBreaksOverloadsAndLineSelfLoopStepParity() throws Exception {
		SynthEnv env = new SynthEnv();
		long stMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable directTbl = buildSynth(env, true, stMask, true, true, 0L, -1, true, 0, NL_TO_SKIP_STATE);
		FlatLexerTable compTbl = buildSynth(env, false, stMask, true, true, 0L, -1, true, 0, NL_TO_SKIP_STATE);

		for (FlatLexerTable tbl : new FlatLexerTable[] { directTbl, compTbl }) {
			// State 5 ('l'): LF-only self-loop
			assertWalkParity(tbl, "l\nl\np", 5, 2, 0, 4, 5);
			assertWalkParity(tbl, "l\nl", 5, 1, 1, 3, 5);
			assertWalkParity(tbl, "l\rp", 5, 0, 0, 1, 5);
			assertWalkParity(tbl, "l\r\nl", 5, 0, 0, 1, 5);
			assertWalkParity(tbl, "l\n\rp", 5, 1, 0, 2, 5);

			// State 6 ('r'): CR-only self-loop (including trailing CR at EOF and CRLF without LF loop)
			assertWalkParity(tbl, "r\rr\rp", 6, 2, 0, 4, 6);
			assertWalkParity(tbl, "r\r", 6, 1, 0, 2, 6);
			assertWalkParity(tbl, "r\nr", 6, 0, 0, 1, 6);
			assertWalkParity(tbl, "r\r\nr", 6, 0, 0, 2, 6);

			// State 7 ('b'): LF + CR self-loop (LF, bare CR, CRLF, trailing CR/CRLF, and lineDelta overflow)
			assertWalkParity(tbl, "b\nb\rb\r\nbp", 7, 3, 1, 8, 7);
			assertWalkParity(tbl, "b\r", 7, 1, 0, 2, 7);
			assertWalkParity(tbl, "b\r\n", 7, 1, 0, 3, 7);

			String overflowLines = "b" + repeatChar('\n', 16390);
			byte[] overflowLineBytes = iso(overflowLines);
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, overflowLines, overflowLines.length(), 0, 7));
			assertEquals(FlatLexerTable.WALK_SLOW,
				FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, overflowLineBytes, overflowLineBytes.length, 0, 7));
		}

		// Position overflow (pos >= 1 << 20) inside unified advanceLineSelfLoop
		int base = (1 << 20) - 2;
		char[] hiChars = new char[base + 4];
		byte[] hiBytes = new byte[base + 4];
		Arrays.fill(hiChars, 0, base, ' ');
		Arrays.fill(hiBytes, 0, base, (byte) ' ');
		char[] tail = { 'b', '\n', 'b', 'p' };
		for (int i = 0; i < tail.length; i++) {
			hiChars[base + i] = tail[i];
			hiBytes[base + i] = (byte) tail[i];
		}
		String hiStr = new String(hiChars);
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerLineBreakWalker.walkWithLineBreaks(directTbl, hiStr, hiStr.length(), base, 7));
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerLineBreakWalker.walkWithLineBreaks(directTbl, hiBytes, hiBytes.length, base, 7));

		// Encapsulation: 6-arg core is private, both 5-arg overloads are package-private, byte twin deleted
		Method core = FlatLexerLineBreakWalker.class.getDeclaredMethod("walkWithLineBreaks",
			FlatLexerTable.class, String.class, byte[].class, int.class, int.class, int.class);
		assertTrue("6-arg walkWithLineBreaks must be private", Modifier.isPrivate(core.getModifiers()));
		Method strOverload = FlatLexerLineBreakWalker.class.getDeclaredMethod("walkWithLineBreaks",
			FlatLexerTable.class, String.class, int.class, int.class, int.class);
		Method byteOverload = FlatLexerLineBreakWalker.class.getDeclaredMethod("walkWithLineBreaks",
			FlatLexerTable.class, byte[].class, int.class, int.class, int.class);
		assertFalse(Modifier.isPrivate(strOverload.getModifiers()) || Modifier.isPublic(strOverload.getModifiers()));
		assertFalse(Modifier.isPrivate(byteOverload.getModifiers()) || Modifier.isPublic(byteOverload.getModifiers()));
		for (Method m : FlatLexerLineBreakWalker.class.getDeclaredMethods()) {
			assertFalse("advanceLineSelfLoopBytes twin must remain deleted",
				"advanceLineSelfLoopBytes".equals(m.getName()));
		}
	}

	private static void assertWalkParity(FlatLexerTable tbl, String input, int startEdge,
										 int expLineDelta, int expCol, int expPos, int expState) {
		long expected = (((long) expLineDelta) << 44)
			| (((long) expCol) << 33)
			| (((long) expPos) << 13)
			| (expState & 0x1FFFL);
		byte[] bytes = iso(input);
		long strRes = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, input, input.length(), 0, startEdge);
		long byteRes = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, bytes, bytes.length, 0, startEdge);
		assertEquals("String walkWithLineBreaks mismatch on [" + input + "]", expected, strRes);
		assertEquals("byte[] walkWithLineBreaks mismatch on [" + input + "]", expected, byteRes);
	}
}
