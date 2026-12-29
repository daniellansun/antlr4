/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerModeAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Soundness, rebuild-starvation, Hopcroft 16-bit CSR, Latin-1 {@code byte[]},
 * BMP {@code String}, surrogate guard, multi-mode resolution, and clear-race
 * tests for Wave 2B {@code EF8} ({@link FlatLexerNonAsciiWalker},
 * {@link FlatLexerTableBuilder}, {@link FlatLexerHopcroftMinimizer},
 * {@link FlatLexerTable}, {@link FlatLexerByteScanner}, and
 * {@link LexerMintermEdgeCache}).
 */
public class TestWave2Ef8NonAsciiFlatLexer {

	private static final int T_ID = 1;
	private static final int T_GREEK = 2;
	private static final int T_STRING = 3;
	private static final int T_WS = 4;
	private static final int T_SEMI = 5;
	private static final int T_EMOJI = 6;
	private static final int T_MODE2_WORD = 7;
	private static final int T_ENTER_M2 = 8;
	private static final int T_EXIT_M2 = 9;

	private static final class SimpleUnicodeLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final String[] modeNames;

		SimpleUnicodeLexer(ATN atn, CharStream input, String[] modeNames) {
			super(input);
			this.atn = atn;
			this.modeNames = modeNames;
			this.ruleNames = new String[atn.ruleToTokenType.length];
			for (int i = 0; i < ruleNames.length; i++) {
				ruleNames[i] = "R" + i;
			}
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String[] getModeNames() { return modeNames; }
		@Override public String getGrammarFileName() { return "Ef8Test.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static <T extends org.antlr.v4.runtime.atn.ATNState> T add(ATN atn, T st, int ruleIndex) {
		st.ruleIndex = ruleIndex;
		atn.addState(st);
		return st;
	}

	private static RuleStartState initRule(ATN atn, int ruleIndex, int tokenType) {
		RuleStartState start = add(atn, new RuleStartState(), ruleIndex);
		RuleStopState stop = add(atn, new RuleStopState(), ruleIndex);
		start.stopState = stop;
		atn.ruleToStartState[ruleIndex] = start;
		atn.ruleToStopState[ruleIndex] = stop;
		atn.ruleToTokenType[ruleIndex] = tokenType;
		return start;
	}

	private static void addPlusSetRule(ATN atn, TokensStartState mode, int ruleIndex, int tokenType,
									   IntervalSet set, int actionIndex)
	{
		RuleStartState start = initRule(atn, ruleIndex, tokenType);
		PlusBlockStartState blk = add(atn, new PlusBlockStartState(), ruleIndex);
		BlockEndState blkEnd = add(atn, new BlockEndState(), ruleIndex);
		PlusLoopbackState loop = add(atn, new PlusLoopbackState(), ruleIndex);
		LoopEndState after = add(atn, new LoopEndState(), ruleIndex);
		blk.endState = blkEnd;
		blkEnd.startState = blk;
		blk.loopBackState = loop;
		after.loopBackState = loop;
		BasicState body = add(atn, new BasicState(), ruleIndex);
		BasicState bodyEnd = add(atn, new BasicState(), ruleIndex);
		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(body));
		body.addTransition(new SetTransition(bodyEnd, set));
		bodyEnd.addTransition(new EpsilonTransition(blkEnd));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(after));
		if (actionIndex >= 0) {
			BasicState act = add(atn, new BasicState(), ruleIndex);
			after.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(act, ruleIndex, actionIndex, false));
			act.addTransition(new EpsilonTransition(start.stopState));
		}
		else {
			after.addTransition(new EpsilonTransition(start.stopState));
		}
		mode.addTransition(new EpsilonTransition(start));
	}

	private static void addAtomRule(ATN atn, TokensStartState mode, int ruleIndex, int tokenType,
									int ch, int actionIndex)
	{
		RuleStartState start = initRule(atn, ruleIndex, tokenType);
		BasicState mid = add(atn, new BasicState(), ruleIndex);
		start.addTransition(new AtomTransition(mid, ch));
		if (actionIndex >= 0) {
			BasicState act = add(atn, new BasicState(), ruleIndex);
			mid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(act, ruleIndex, actionIndex, false));
			act.addTransition(new EpsilonTransition(start.stopState));
		}
		else {
			mid.addTransition(new EpsilonTransition(start.stopState));
		}
		mode.addTransition(new EpsilonTransition(start));
	}

	private static ATN buildUnicodeLexerAtn(boolean withHiddenWs, boolean withMultiMode) {
		int numRules = withMultiMode ? 9 : 6;
		ATN atn = new ATN(ATNType.LEXER, 16);
		atn.ruleToStartState = new RuleStartState[numRules];
		atn.ruleToStopState = new RuleStopState[numRules];
		atn.ruleToTokenType = new int[numRules];
		atn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,
			new LexerChannelAction(Token.HIDDEN_CHANNEL),
			new LexerModeAction(1),
			new LexerModeAction(0)
		};
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		// R0: ID = ([a-zA-Z0-9_] | [\u00C0-\u00FF] | [\u4E00-\u9FFF])+
		IntervalSet idSet = new IntervalSet();
		idSet.add('a', 'z');
		idSet.add('A', 'Z');
		idSet.add('0', '9');
		idSet.add('_');
		idSet.add(0x00C0, 0x00FF);
		idSet.add(0x4E00, 0x9FFF);
		addPlusSetRule(atn, m0, 0, T_ID, idSet, -1);

		// R1: GREEK = [\u0370-\u03FF]+
		addPlusSetRule(atn, m0, 1, T_GREEK, IntervalSet.of(0x0370, 0x03FF), -1);

		// R2: STRING = '"' (~["\r\n])* '"'
		RuleStartState strStart = initRule(atn, 2, T_STRING);
		BasicState strOpen = add(atn, new BasicState(), 2);
		StarBlockStartState strStar = add(atn, new StarBlockStartState(), 2);
		BlockEndState strEnd = add(atn, new BlockEndState(), 2);
		StarLoopEntryState strEntry = add(atn, new StarLoopEntryState(), 2);
		StarLoopbackState strLoop = add(atn, new StarLoopbackState(), 2);
		LoopEndState strAfter = add(atn, new LoopEndState(), 2);
		strStar.endState = strEnd;
		strEnd.startState = strStar;
		strEntry.loopBackState = strLoop;
		strAfter.loopBackState = strLoop;
		BasicState strBody = add(atn, new BasicState(), 2);
		BasicState strBodyAfter = add(atn, new BasicState(), 2);
		IntervalSet notStr = new IntervalSet();
		notStr.add('"');
		notStr.add('\r');
		notStr.add('\n');
		strStart.addTransition(new AtomTransition(strOpen, '"'));
		strOpen.addTransition(new EpsilonTransition(strEntry));
		strEntry.addTransition(new EpsilonTransition(strStar));
		strEntry.addTransition(new EpsilonTransition(strAfter));
		strStar.addTransition(new EpsilonTransition(strBody));
		strBody.addTransition(new NotSetTransition(strBodyAfter, notStr));
		strBodyAfter.addTransition(new EpsilonTransition(strEnd));
		strEnd.addTransition(new EpsilonTransition(strLoop));
		strLoop.addTransition(new EpsilonTransition(strEntry));
		strAfter.addTransition(new AtomTransition(strStart.stopState, '"'));
		m0.addTransition(new EpsilonTransition(strStart));

		// R3: WS = [ \t\r\n]+ -> skip or hidden
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		wsSet.add('\r');
		wsSet.add('\n');
		addPlusSetRule(atn, m0, 3, T_WS, wsSet, withHiddenWs ? 1 : 0);

		// R4: SEMI = ';'
		addAtomRule(atn, m0, 4, T_SEMI, ';', -1);

		// R5: EMOJI = [\u1F600-\u1F64F]+
		addPlusSetRule(atn, m0, 5, T_EMOJI, IntervalSet.of(0x1F600, 0x1F64F), -1);

		if (withMultiMode) {
			TokensStartState m1 = add(atn, new TokensStartState(), -1);
			atn.defineMode("MODE2", m1);
			addAtomRule(atn, m0, 7, T_ENTER_M2, '[', 2);
			addAtomRule(atn, m1, 8, T_EXIT_M2, ']', 3);
			addPlusSetRule(atn, m1, 6, T_MODE2_WORD, IntervalSet.of(0x0400, 0x04FF), -1);
			// allow spaces in MODE2
			BasicState ws2 = add(atn, new BasicState(), 3);
			ws2.addTransition(new EpsilonTransition(atn.ruleToStartState[3]));
			m1.addTransition(new EpsilonTransition(ws2));
		}

		atn.clearDFA();
		return atn;
	}

	private static List<String> lexAllSnapshot(ATN atn, CharStream input, String[] modeNames) {
		SimpleUnicodeLexer lexer = new SimpleUnicodeLexer(atn, input, modeNames);
		CommonTokenStream ts = new CommonTokenStream(lexer);
		ts.fill();
		List<String> out = new ArrayList<String>();
		for (Token t : ts.getTokens()) {
			out.add(t.getType() + ":" + t.getChannel() + ":" + t.getLine() + ":" + t.getCharPositionInLine()
				+ ":" + t.getStartIndex() + ":" + t.getStopIndex() + ":" + t.getText());
		}
		return out;
	}

	private static List<String> lexViaSlowBaseline(String text, String[] modeNames) {
		ATN fresh = buildUnicodeLexerAtn(false, modeNames.length > 1);
		SimpleUnicodeLexer lexer = new SimpleUnicodeLexer(fresh, CharStreams.fromString(text), modeNames);
		List<String> out = new ArrayList<String>();
		while (true) {
			Token t = lexer.nextToken();
			out.add(t.getType() + ":" + t.getChannel() + ":" + t.getLine() + ":" + t.getCharPositionInLine()
				+ ":" + t.getStartIndex() + ":" + t.getStopIndex() + ":" + t.getText());
			if (t.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	@Test
	public void testBmpStringRebuildStarvationFixAndNonAsciiFlatScanning() {
		String[] modes = { "DEFAULT_MODE" };
		ATN atn = buildUnicodeLexerAtn(false, false);
		DFA dfa = atn.modeToDFA[0];

		// Phase 1: Warm exclusively on ASCII so initial FlatLexerTable builds WITHOUT TFLAG_HAS_NON_ASCII
		StringBuilder asciiWarm = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			asciiWarm.append("alpha").append(i).append(" ; \"hello\" \n");
		}
		String asciiStr = asciiWarm.toString();
		for (int r = 0; r < 12 && dfa.rawFlatLexer() == null; r++) {
			lexAllSnapshot(atn, CharStreams.fromString(asciiStr), modes);
		}
		FlatLexerTable asciiTbl = dfa.rawFlatLexer();
		assertNotNull("FlatLexerTable should be built after ASCII warmup", asciiTbl);
		assertEquals("ASCII-only table must not set TFLAG_HAS_NON_ASCII yet",
			0, asciiTbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII);

		// Phase 2: Feed non-ASCII-leading (Greek, CJK) AND mid-token non-ASCII (café, foo变量) tokens
		//          repeatedly to cross the 64-miss invalidation + rebuild threshold (verifying starvation fix!).
		StringBuilder uniBuf = new StringBuilder();
		for (int i = 0; i < 80; i++) {
			uniBuf.append("αβγ 中文变量 café foo变量 ; \"héllo世界\" \n");
		}
		String uniInput = uniBuf.toString();
		List<String> expected = lexViaSlowBaseline(uniInput, modes);
		for (int r = 0; r < 24; r++) {
			List<String> actual = lexAllSnapshot(atn, CharStreams.fromString(uniInput), modes);
			assertEquals("Unicode BMP parity on round " + r, expected, actual);
			FlatLexerTable cur = dfa.rawFlatLexer();
			if (cur != null && (cur.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0 && r >= 4) {
				break;
			}
		}

		// Verify FlatLexerTable rebuilt with TFLAG_HAS_NON_ASCII and identity-matched NonAsciiSidecar!
		FlatLexerTable nonAsciiTbl = dfa.rawFlatLexer();
		assertNotNull(nonAsciiTbl);
		assertTrue("Rebuilt FlatLexerTable must enable TFLAG_HAS_NON_ASCII after non-ASCII misses",
			(nonAsciiTbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0);
		Object sc = LexerMintermEdgeCache.getNonAsciiSidecar(dfa);
		assertNotNull("NonAsciiSidecar must be published in AtnOptRegistry", sc);
		assertTrue(sc instanceof FlatLexerNonAsciiWalker.NonAsciiSidecar);
		assertEquals(nonAsciiTbl, ((FlatLexerNonAsciiWalker.NonAsciiSidecar) sc).ownerToken);

		// Phase 3: Verify surrogate guard (SMP emoji \uD83D\uDE00) returns WALK_SLOW & lexes with 100% parity!
		String smpInput = "αβγ \uD83D\uDE00 café \uD83D\uDE01 ;";
		assertEquals(FlatLexerTable.WALK_SLOW,
			FlatLexerNonAsciiWalker.walkFromStartString(nonAsciiTbl, smpInput, smpInput.length(), 4, false, smpInput.charAt(4)));
		assertEquals(lexViaSlowBaseline(smpInput, modes),
			lexAllSnapshot(atn, CharStreams.fromString(smpInput), modes));

		// Phase 4: Verify DFA.clear() removes sidecar cleanly & stale ownerToken returns WALK_MISS
		dfa.clear();
		assertNull("DFA.clear() must remove NonAsciiSidecar from AtnOptRegistry",
			LexerMintermEdgeCache.getNonAsciiSidecar(dfa));
		assertEquals(FlatLexerTable.WALK_MISS,
			FlatLexerNonAsciiWalker.walkFromStartString(nonAsciiTbl, uniInput, uniInput.length(), 0, false, uniInput.charAt(0)));
	}

	@Test
	public void testLatin1ByteStreamNonAsciiFlatScanningAndHiddenChannel() {
		String[] modes = { "DEFAULT_MODE" };
		ATN atn = buildUnicodeLexerAtn(true, false);
		DFA dfa = atn.modeToDFA[0];

		// Warm on ASCII Latin-1 bytes
		StringBuilder ascii = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			ascii.append("var").append(i).append(" ; \"ok\"\n");
		}
		byte[] asciiRaw = ascii.toString().getBytes(StandardCharsets.ISO_8859_1);
		for (int r = 0; r < 12 && dfa.rawFlatLexer() == null; r++) {
			CodePointCharStream asciiBytes = CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(asciiRaw)));
			lexAllSnapshot(atn, asciiBytes, modes);
		}
		assertNotNull("FlatLexerTable should build after Latin-1 ASCII warmup", dfa.rawFlatLexer());

		// Now feed Latin-1 non-ASCII bytes (0xC0..0xFF: é, ü, À, ï) both token-leading and mid-token
		StringBuilder latin = new StringBuilder();
		for (int i = 0; i < 80; i++) {
			latin.append("über café ÀBC naïve ; \"résumé\"\n");
		}
		String latinStr = latin.toString();
		byte[] latinRaw = latinStr.getBytes(StandardCharsets.ISO_8859_1);

		// Build baseline from fresh ATN with hidden WS
		ATN fresh = buildUnicodeLexerAtn(true, false);
		SimpleUnicodeLexer baseLex = new SimpleUnicodeLexer(fresh,
			CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latinRaw))), modes);
		List<String> expected = new ArrayList<String>();
		while (true) {
			Token t = baseLex.nextToken();
			expected.add(t.getType() + ":" + t.getChannel() + ":" + t.getLine() + ":" + t.getCharPositionInLine()
				+ ":" + t.getStartIndex() + ":" + t.getStopIndex() + ":" + t.getText());
			if (t.getType() == Token.EOF) {
				break;
			}
		}

		for (int r = 0; r < 24; r++) {
			CodePointCharStream stream = CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(latinRaw)));
			List<String> actual = lexAllSnapshot(atn, stream, modes);
			assertEquals("Latin-1 byte[] parity on round " + r, expected, actual);
			FlatLexerTable cur = dfa.rawFlatLexer();
			if (cur != null && (cur.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0 && r >= 4) {
				break;
			}
		}
		FlatLexerTable rebuilt = dfa.rawFlatLexer();
		assertNotNull(rebuilt);
		assertTrue("Latin-1 rebuild must enable TFLAG_HAS_NON_ASCII",
			(rebuilt.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0);
	}

	@Test
	public void testMultiModeNonAsciiSidecarResolutionAndHopcroft16BitCsr() {
		String[] modes = { "DEFAULT_MODE", "MODE2" };
		ATN atn = buildUnicodeLexerAtn(false, true);

		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 120; i++) {
			sb.append("αβγ [ привет ] 中文 ; ");
		}
		String input = sb.toString();
		List<String> expected = lexViaSlowBaseline(input, modes);
		for (int r = 0; r < 6; r++) {
			assertEquals("Multi-mode Unicode parity round " + r, expected,
				lexAllSnapshot(atn, CharStreams.fromString(input), modes));
		}

		// Verify mode 0 and mode 1 resolve DISTINCT mode indices via atnStartState (despite both having decision==0!)
		assertEquals(0, atn.modeToDFA[0].decision);
		assertEquals(0, atn.modeToDFA[1].decision);
		assertEquals(0, LexerMintermEdgeCache.resolveMode(atn.modeToDFA[0]));
		assertEquals(1, LexerMintermEdgeCache.resolveMode(atn.modeToDFA[1]));

		// Verify 16-bit Hopcroft CSR directly with > 128 symbols (128 ASCII + 10 minterms = 138 symbols!)
		int numNonTerm = 20;
		int numStates = 20;
		int numMinterms = 10;
		short[] raw = new short[(numNonTerm + 1) << 7];
		short[] rawHi = new short[(numNonTerm + 1) * numMinterms];
		int[] meta = new int[numStates + 1];
		boolean[] nonAsciiLoop = new boolean[numNonTerm + 1];
		java.util.Arrays.fill(raw, FlatLexerTable.EDGE_ERROR);
		java.util.Arrays.fill(rawHi, FlatLexerTable.EDGE_ERROR);
		// Create two distinct classes of duplicate non-terminal states distinguished ONLY by hi minterm 9 (symbol 137 > 127!)
		for (int s = 1; s <= numNonTerm; s++) {
			meta[s] = (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | 1;
			raw[(s << 7) | 'a'] = (short) s;
			rawHi[s * numMinterms + 9] = (s % 2 == 0) ? (short) s : FlatLexerTable.EDGE_ERROR;
		}
		FlatLexerHopcroftMinimizer.Result res = FlatLexerHopcroftMinimizer.minimize(
			raw, meta, numNonTerm, numStates, nonAsciiLoop, rawHi, numMinterms);
		assertNotNull("Hopcroft 16-bit CSR must minimize duplicate rows while preserving symbol 137 (> 127)", res);
		assertNotNull(res.rawHi);
		// Start state 1 is odd (hi[9] == EDGE_ERROR) and even states have hi[9] == self -> must keep 2 classes (not collapse to 1!)
		assertEquals("Even and odd states distinguished by minterm 9 (sym 137) must stay distinct", 2, res.numNonTerminal);
	}
}
