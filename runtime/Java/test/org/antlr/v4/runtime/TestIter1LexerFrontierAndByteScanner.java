/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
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
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Iteration 1 lexer optimizations:
 * {@link DFAState.AsciiSelfLoopSnapshot#crSelfLoop}, CRLF self-loop fusion in
 * {@link CodePointLexerRunner} and {@code FlatLexerTableSupport},
 * 8-bit {@code FlatLexerByteScanner}, and JDK 8 SIMD Latin-1 {@link CharStreams#fromString}.
 */
public class TestIter1LexerFrontierAndByteScanner {

	private static final int T_SEMI = 1;
	private static final int T_ID = 2;
	private static final int T_BLOCK = 3;
	private static final int T_WS = 4;
	private static final int T_HIDDEN = 5;

	private static ATN buildTestLexerATN(boolean blockSkip, boolean wsHidden) {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		List<LexerAction> actions = new ArrayList<>();
		actions.add(LexerSkipAction.INSTANCE);
		actions.add(new LexerChannelAction(Lexer.HIDDEN));
		atn.lexerActions = actions.toArray(new LexerAction[0]);

		atn.ruleToStartState = new RuleStartState[5];
		atn.ruleToStopState = new RuleStopState[5];
		atn.ruleToTokenType = new int[] { T_SEMI, T_ID, T_BLOCK, T_WS, T_HIDDEN };

		// Rule 0: SEMI : ';' ;
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = new RuleStopState();
		r0Start.ruleIndex = 0;
		r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		atn.addState(r0Start);
		atn.addState(r0Stop);
		r0Start.addTransition(new AtomTransition(r0Stop, ';'));
		modeStart.addTransition(new EpsilonTransition(r0Start));
		atn.ruleToStartState[0] = r0Start;
		atn.ruleToStopState[0] = r0Stop;

		// Rule 1: ID : [a-zA-Z_]+ ;
		RuleStartState r1Start = new RuleStartState();
		RuleStopState r1Stop = new RuleStopState();
		r1Start.ruleIndex = 1;
		r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;
		PlusBlockStartState idBlk = new PlusBlockStartState();
		BasicState idBody = new BasicState();
		PlusLoopbackState idLoop = new PlusLoopbackState();
		idBlk.ruleIndex = 1;
		idBody.ruleIndex = 1;
		idLoop.ruleIndex = 1;
		idBlk.loopBackState = idLoop;
		atn.addState(r1Start);
		atn.addState(r1Stop);
		atn.addState(idBlk);
		atn.addState(idBody);
		atn.addState(idLoop);
		IntervalSet idChars = new IntervalSet();
		idChars.add('a', 'z');
		idChars.add('A', 'Z');
		idChars.add('0', '9');
		idChars.add('_');
		r1Start.addTransition(new EpsilonTransition(idBlk));
		idBlk.addTransition(new SetTransition(idBody, idChars));
		idBody.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idBlk));
		idLoop.addTransition(new EpsilonTransition(r1Stop));
		modeStart.addTransition(new EpsilonTransition(r1Start));
		atn.ruleToStartState[1] = r1Start;
		atn.ruleToStopState[1] = r1Stop;

		// Rule 2: BLOCK : '[' ~']'* ']' (-> skip if blockSkip)
		RuleStartState r2Start = new RuleStartState();
		RuleStopState r2Stop = new RuleStopState();
		r2Start.ruleIndex = 2;
		r2Stop.ruleIndex = 2;
		r2Start.stopState = r2Stop;
		BasicState bOpen = new BasicState();
		StarLoopEntryState bEntry = new StarLoopEntryState();
		StarBlockStartState bBlk = new StarBlockStartState();
		BasicState bBody = new BasicState();
		StarLoopbackState bLoop = new StarLoopbackState();
		BasicState bClose = new BasicState();
		BasicState bAct = new BasicState();
		for (BasicState st : new BasicState[] { bOpen, bBody, bClose, bAct }) {
			st.ruleIndex = 2;
		}
		bEntry.ruleIndex = 2;
		bBlk.ruleIndex = 2;
		bLoop.ruleIndex = 2;
		bEntry.loopBackState = bLoop;
		bLoop.addTransition(new EpsilonTransition(bEntry));
		atn.addState(r2Start);
		atn.addState(r2Stop);
		atn.addState(bOpen);
		atn.addState(bEntry);
		atn.addState(bBlk);
		atn.addState(bBody);
		atn.addState(bLoop);
		atn.addState(bClose);
		atn.addState(bAct);
		r2Start.addTransition(new AtomTransition(bOpen, '['));
		bOpen.addTransition(new EpsilonTransition(bEntry));
		bEntry.addTransition(new EpsilonTransition(bBlk));
		bEntry.addTransition(new EpsilonTransition(bClose));
		bBlk.addTransition(new NotSetTransition(bBody, IntervalSet.of(']')));
		bBody.addTransition(new EpsilonTransition(bLoop));
		if (blockSkip) {
			bClose.addTransition(new AtomTransition(bAct, ']'));
			bAct.addTransition(new ActionTransition(r2Stop, 2, 0, false));
		}
		else {
			bClose.addTransition(new AtomTransition(r2Stop, ']'));
		}
		modeStart.addTransition(new EpsilonTransition(r2Start));
		atn.ruleToStartState[2] = r2Start;
		atn.ruleToStopState[2] = r2Stop;

		// Rule 3: WS : [ \t\r\n\f]+ -> skip (or channel(HIDDEN) if wsHidden)
		RuleStartState r3Start = new RuleStartState();
		RuleStopState r3Stop = new RuleStopState();
		r3Start.ruleIndex = 3;
		r3Stop.ruleIndex = 3;
		r3Start.stopState = r3Stop;
		PlusBlockStartState wsBlk = new PlusBlockStartState();
		BasicState wsBody = new BasicState();
		PlusLoopbackState wsLoop = new PlusLoopbackState();
		BasicState wsAct = new BasicState();
		wsBlk.ruleIndex = 3;
		wsBody.ruleIndex = 3;
		wsLoop.ruleIndex = 3;
		wsAct.ruleIndex = 3;
		wsBlk.loopBackState = wsLoop;
		atn.addState(r3Start);
		atn.addState(r3Stop);
		atn.addState(wsBlk);
		atn.addState(wsBody);
		atn.addState(wsLoop);
		atn.addState(wsAct);
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		wsSet.add('\r');
		wsSet.add('\n');
		wsSet.add('\f');
		r3Start.addTransition(new EpsilonTransition(wsBlk));
		wsBlk.addTransition(new SetTransition(wsBody, wsSet));
		wsBody.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsBlk));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsAct.addTransition(new ActionTransition(r3Stop, 3, wsHidden ? 1 : 0, false));
		modeStart.addTransition(new EpsilonTransition(r3Start));
		atn.ruleToStartState[3] = r3Start;
		atn.ruleToStopState[3] = r3Stop;

		// Rule 4: HIDDEN_COMMENT : '#' ~[\r\n]* -> channel(HIDDEN)
		RuleStartState r4Start = new RuleStartState();
		RuleStopState r4Stop = new RuleStopState();
		r4Start.ruleIndex = 4;
		r4Stop.ruleIndex = 4;
		r4Start.stopState = r4Stop;
		BasicState hHash = new BasicState();
		StarLoopEntryState hEntry = new StarLoopEntryState();
		StarBlockStartState hBlk = new StarBlockStartState();
		BasicState hBody = new BasicState();
		StarLoopbackState hLoop = new StarLoopbackState();
		BasicState hAct = new BasicState();
		hHash.ruleIndex = 4;
		hEntry.ruleIndex = 4;
		hBlk.ruleIndex = 4;
		hBody.ruleIndex = 4;
		hLoop.ruleIndex = 4;
		hAct.ruleIndex = 4;
		hEntry.loopBackState = hLoop;
		hLoop.addTransition(new EpsilonTransition(hEntry));
		atn.addState(r4Start);
		atn.addState(r4Stop);
		atn.addState(hHash);
		atn.addState(hEntry);
		atn.addState(hBlk);
		atn.addState(hBody);
		atn.addState(hLoop);
		atn.addState(hAct);
		IntervalSet crlf = new IntervalSet();
		crlf.add('\r');
		crlf.add('\n');
		r4Start.addTransition(new AtomTransition(hHash, '#'));
		hHash.addTransition(new EpsilonTransition(hEntry));
		hEntry.addTransition(new EpsilonTransition(hBlk));
		hEntry.addTransition(new EpsilonTransition(hAct));
		hBlk.addTransition(new NotSetTransition(hBody, crlf));
		hBody.addTransition(new EpsilonTransition(hLoop));
		hAct.addTransition(new ActionTransition(r4Stop, 4, 1, false));
		modeStart.addTransition(new EpsilonTransition(r4Start));
		atn.ruleToStartState[4] = r4Start;
		atn.ruleToStopState[4] = r4Stop;

		atn.defineDecisionState(modeStart);
		atn.defineDecisionState(bEntry);
		atn.defineDecisionState(hEntry);
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };
		return atn;
	}

	private static final class SyntheticLexer extends Lexer {
		private final ATN atn;

		SyntheticLexer(ATN atn, CharStream input) {
			super(input);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override
		public ATN getATN() {
			return atn;
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "SEMI", "ID", "BLOCK", "WS", "HIDDEN_COMMENT" };
		}

		@Override
		public String getGrammarFileName() {
			return "Synthetic.g4";
		}

		@Override
		@Deprecated
		public String[] getTokenNames() {
			return new String[] { "<INVALID>", "SEMI", "ID", "BLOCK", "WS", "HIDDEN_COMMENT" };
		}
	}

	private static List<String> referenceTokens(ATN atn, String text, boolean discardHidden) {
		CharStream cs = CharStreams.fromString(text);
		SyntheticLexer lex = new SyntheticLexer(atn, cs);
		// Force reference LexerATNSimulator.match (bypassing fast runner by wrapping CharStream)
		LexerATNSimulator ref = new LexerATNSimulator(lex, atn);
		lex._interp = ref;
		List<String> out = new ArrayList<>();
		while (true) {
			Token t = lex.nextToken();
			if (discardHidden && t.getType() != Token.EOF && t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			out.add(formatTok(t));
			if (t.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	private static String formatTok(Token t) {
		return t.getType() + ":" + t.getChannel() + "@" + t.getStartIndex() + ".." + t.getStopIndex()
			+ "(" + t.getLine() + ":" + t.getCharPositionInLine() + ")=" + t.getText();
	}

	@Test
	public void testAsciiSelfLoopSnapshotCrSymmetry() {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		DFA dfa = new DFA(start);

		DFAState st = new DFAState(dfa, new ATNConfigSet());
		st.setAcceptState(new AcceptStateInfo(T_WS, null));
		st.setTarget(' ', st);
		assertTrue(st.getActiveAsciiSelfLoopSnapshot().isActive());
		assertFalse(st.getActiveAsciiSelfLoopSnapshot().hasLineSelfLoop());

		st.setTarget('\r', st);
		DFAState.AsciiSelfLoopSnapshot snap = st.getActiveAsciiSelfLoopSnapshot();
		assertNotNull(snap);
		assertTrue(snap.crSelfLoop);
		assertFalse(snap.lfSelfLoop);
		assertTrue(snap.hasLineSelfLoop());
		// Statically sealing must NOT seal a state that already has crSelfLoop == true
		st.initStaticAsciiSelfLoop(1L << ' ', 0L, true);
		assertFalse(st.isAsciiSelfComplete());
		assertTrue(st.getActiveAsciiSelfLoopSnapshot().crSelfLoop);
	}

	@Test
	public void testFrontierStringMatcherAndCrlfSelfLoopParity() {
		String input = "alpha ;   beta; [line1\r\nline2\r\nline3\rline4\nline5]  gamma  # comment\r\n  delta ;   ";
		ATN atnSkip = buildTestLexerATN(true, false);
		List<String> expectedAll = referenceTokens(atnSkip, input, false);
		List<String> expectedOnChannel = referenceTokens(atnSkip, input, true);

		// Pass 1 (cold) + Pass 2/3 (warm, exercises CodePointFrontierMatcher.matchFrontierString!)
		for (int pass = 0; pass < 3; pass++) {
			SyntheticLexer lex = new SyntheticLexer(atnSkip, CharStreams.fromString(input));
			CommonTokenStream cts = new CommonTokenStream(lex);
			List<String> actualOnChannel = new ArrayList<>();
			// Mix LT(1), LA(2), nextOnChannelIndexAndType, and consume()
			while (true) {
				Token lt1 = cts.LT(1);
				if (lt1.getType() != Token.EOF) {
					long packed = cts.nextOnChannelIndexAndType(lt1.getTokenIndex());
					assertTrue("expected non-negative packed lookahead", packed >= 0L);
				}
				actualOnChannel.add(formatTok(lt1));
				if (lt1.getType() == Token.EOF) {
					break;
				}
				cts.consume();
			}
			assertEquals("On-channel pass " + pass + " mismatch", expectedOnChannel, actualOnChannel);
			List<String> actualAll = new ArrayList<>();
			for (Token t : cts.getTokens()) {
				actualAll.add(formatTok(t));
			}
			assertEquals("All-channel pass " + pass + " mismatch", expectedAll, actualAll);
		}

		// Also test non-skip BLOCK token with CRLF/CR/LF inside and hidden-discard mode
		ATN atnBlock = buildTestLexerATN(false, true);
		List<String> expectedDiscard = referenceTokens(atnBlock, input, true);
		for (int pass = 0; pass < 3; pass++) {
			SyntheticLexer lex = new SyntheticLexer(atnBlock, CharStreams.fromString(input));
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.setDiscardOffChannelTokens(true);
			List<String> actual = new ArrayList<>();
			while (true) {
				Token lt1 = cts.LT(1);
				actual.add(formatTok(lt1));
				if (lt1.getType() == Token.EOF) {
					break;
				}
				cts.consume();
			}
			assertEquals("Discard pass " + pass + " mismatch", expectedDiscard, actual);
		}
	}

	@Test
	public void testFlatLexerByteScannerParityWithCrlfAndOversizedBuffer() {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			sb.append("ident").append(i).append(" ; [c1\r\nc2\rc3\nc4] # note\r\n   foo_bar ;\t\f\r\n");
		}
		// Include Latin-1 non-ASCII inside block comment near the end to exercise non-ASCII bailout & recovery
		sb.append("tail ; [caf\u00e9\r\nok] end ;");
		String text = sb.toString();

		for (boolean wsHidden : new boolean[] { false, true }) {
			for (boolean discardHidden : new boolean[] { false, true }) {
				ATN atn = buildTestLexerATN(false, wsHidden);
				List<String> expected = referenceTokens(atn, text, discardHidden);

				// Build oversized 8-bit byte[] (byteArray.length > size) to verify limit enforcement
				byte[] raw = text.getBytes(StandardCharsets.ISO_8859_1);
				byte[] padded = new byte[raw.length + 64];
				System.arraycopy(raw, 0, padded, 0, raw.length);
				for (int i = raw.length; i < padded.length; i++) {
					padded[i] = ';';
				}

				// Run enough passes to warm up and trigger FlatLexerTable + FlatLexerByteScanner!
				for (int pass = 0; pass < 6; pass++) {
					CodePointBuffer buf = CodePointBuffer.withBytes((ByteBuffer) ByteBuffer.wrap(padded).limit(raw.length));
					CodePointCharStream cs = CodePointCharStream.fromBuffer(buf, "bytes.txt");
					SyntheticLexer lex = new SyntheticLexer(atn, cs);
					CommonTokenStream cts = new CommonTokenStream(lex);
					cts.setDiscardOffChannelTokens(discardHidden);
					cts.fill();
					List<String> actual = new ArrayList<>();
					for (Token t : cts.getTokens()) {
						if (discardHidden && t.getType() != Token.EOF && t.getChannel() != Token.DEFAULT_CHANNEL) {
							continue;
						}
						actual.add(formatTok(t));
					}
					assertEquals("wsHidden=" + wsHidden + " discard=" + discardHidden + " pass=" + pass,
						expected, actual);
				}
			}
		}
	}

	@Test
	public void testJdk8SimdFromStringBoundariesAndSurrogates() {
		// 1. Lengths around 256 and 8192 chunk boundaries (ASCII + Latin-1)
		int[] lens = { 0, 1, 255, 256, 257, 8191, 8192, 8193, 17000 };
		for (int len : lens) {
			StringBuilder sb = new StringBuilder(len);
			for (int i = 0; i < len; i++) {
				sb.append((char) ((i % 255) + 1));
			}
			String s = sb.toString();
			CodePointCharStream cs = CodePointCharStream.fromString(s, "latin1", false);
			assertEquals(CodePointCharStream.CodePointStringCharStream.class, cs.getClass());
			assertEquals(len, cs.size());
			if (len > 0) {
				assertEquals(s.charAt(0), cs.LA(1));
				assertEquals(s, cs.getText(0, len - 1));
			}
		}

		// 2. BMP non-Latin-1 char at index 0, 100, 8191, 8192 -> still CodePointStringCharStream
		for (int pos : new int[] { 0, 100, 8191, 8192 }) {
			char[] chars = new char[8500];
			java.util.Arrays.fill(chars, 'a');
			chars[pos] = '\u4e2d';
			String s = new String(chars);
			CodePointCharStream cs = CodePointCharStream.fromString(s, "bmp", false);
			assertEquals(CodePointCharStream.CodePointStringCharStream.class, cs.getClass());
			assertEquals(8500, cs.size());
			assertEquals('\u4e2d', cs.codePointAt(pos));
		}

		// 3. Surrogate pair spanning chunk boundary 8191..8192 -> CodePoint32BitCharStream
		char[] sp = new char[8200];
		java.util.Arrays.fill(sp, 'x');
		sp[8191] = '\uD83D';
		sp[8192] = '\uDE00';
		CodePointCharStream csPair = CodePointCharStream.fromString(new String(sp), "pair", false);
		assertEquals(CodePointCharStream.CodePoint32BitCharStream.class, csPair.getClass());
		assertEquals(8199, csPair.size());
		assertEquals(0x1F600, csPair.codePointAt(8191));

		// 4. Lone high surrogate at index 8191 (both mid-string and exact end-of-string!)
		char[] loneMid = new char[8200];
		java.util.Arrays.fill(loneMid, 'y');
		loneMid[8191] = '\uD800';
		CodePointCharStream csLoneMid = CodePointCharStream.fromString(new String(loneMid), "loneMid", false);
		assertEquals(CodePointCharStream.CodePoint32BitCharStream.class, csLoneMid.getClass());
		assertEquals(8200, csLoneMid.size());
		assertEquals('\uD800', csLoneMid.codePointAt(8191));
		assertEquals('y', csLoneMid.codePointAt(8192));

		char[] loneEnd = new char[8192];
		java.util.Arrays.fill(loneEnd, 'z');
		loneEnd[8191] = '\uDBFF';
		CodePointCharStream csLoneEnd = CodePointCharStream.fromString(new String(loneEnd), "loneEnd", false);
		assertEquals(CodePointCharStream.CodePoint32BitCharStream.class, csLoneEnd.getClass());
		assertEquals(8192, csLoneEnd.size());
		assertEquals('\uDBFF', csLoneEnd.codePointAt(8191));
		assertNotNull(csLoneEnd.getText(8190, 8191));
	}

	@Test
	public void testFlatByteScannerCompressedTableBoundariesAndCrOnlySelfLoop() {
		// Build a 52-rule lexer ATN (> 48 rules) so FlatLexerTableBuilder selects compressed short[] table
		ATN atn = buildLargeCompressedLexerATN();
		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 270; i++) {
			longId.append('a');
		}
		StringBuilder longLine = new StringBuilder();
		for (int i = 0; i < 1040; i++) {
			longLine.append(' ');
		}
		String sample =
			"k01 k25 k45 ; \r\n"
			+ "~body\r\n"          // CR-only self-loop (~[\n]*) hitting \r\n (lfLoop=false)
			+ "~bare\rmore\n"      // CR-only self-loop hitting bare \r
			+ "\r\r\n"             // 1-char CR/LF plain/skip/channel edge cases
			+ longId.toString() + " ;\n"
			+ longLine.toString() + "k10 ;\n"
			+ "caf\u00e9 k02 ;\n"; // non-ASCII Latin-1 byte 0xE9

		StringBuilder repeated = new StringBuilder();
		for (int r = 0; r < 12; r++) {
			repeated.append(sample);
		}
		String bigInput = repeated.toString();

		// Reference: unbatched 16-bit stream
		List<String> expectedAll = new ArrayList<>();
		List<String> expectedDefault = new ArrayList<>();
		{
			char[] chars = bigInput.toCharArray();
			CodePointCharStream ref = CodePointCharStream.fromBuffer(
				CodePointBuffer.withChars(java.nio.CharBuffer.wrap(chars)), "ref16");
			SyntheticLexer lex = new SyntheticLexer(atn, ref);
			while (true) {
				Token t = lex.nextToken();
				if (t.getType() == Token.EOF) {
					break;
				}
				expectedAll.add(formatTok(t));
				if (t.getChannel() == Token.DEFAULT_CHANNEL) {
					expectedDefault.add(formatTok(t));
				}
			}
		}

		// Warm up enough passes to compile and hit compressed FlatLexerByteScanner + FlatLexerTableSupport
		byte[] latin1 = bigInput.getBytes(StandardCharsets.ISO_8859_1);
		for (int pass = 0; pass < 8; pass++) {
			CodePointCharStream cs8 = CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)), "byte8");
			SyntheticLexer lex = new SyntheticLexer(atn, cs8);
			boolean discardHidden = (pass % 2 == 0);
			BufferedTokenStream bts = discardHidden ? new CommonTokenStream(lex) : new BufferedTokenStream(lex);
			bts.fill();
			List<String> actual = new ArrayList<>();
			for (Token t : bts.getTokens()) {
				if (t.getType() == Token.EOF) {
					break;
				}
				if (discardHidden && t.getChannel() != Token.DEFAULT_CHANNEL) {
					continue;
				}
				actual.add(formatTok(t));
			}
			assertEquals("8-bit compressed pass=" + pass, discardHidden ? expectedDefault : expectedAll, actual);
		}

		// Also verify String-backed compressed path (exercises FlatLexerTableSupport.advanceLineSelfLoop)
		CodePointCharStream csStr = CharStreams.fromString(bigInput);
		SyntheticLexer strLex = new SyntheticLexer(atn, csStr);
		BufferedTokenStream strBts = new BufferedTokenStream(strLex);
		strBts.fill();
		List<String> actualStr = new ArrayList<>();
		for (Token t : strBts.getTokens()) {
			if (t.getType() == Token.EOF) {
				break;
			}
			actualStr.add(formatTok(t));
		}
		assertEquals("String compressed parity", expectedAll, actualStr);

		// Verify public DFA.scanFlatBytePage guards negative/out-of-bounds pos/limit and keepChannel > 0
		DFA modeDfa = atn.modeToDFA[0];
		CodePointCharStream tiny = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)), "tiny");
		SyntheticLexer tinyLex = new SyntheticLexer(atn, tiny);
		long[] page = new long[256];
		long negPos = modeDfa.scanFlatBytePage(latin1, (((long) latin1.length) << 32) | ((-1) & 0xFFFFFFFFL),
			page, tinyLex.getInterpreter(), (256 << 14) | 1);
		assertEquals(3L, (negPos >>> 16) & 0xFL); // STOP_SLOW
		long overLimit = modeDfa.scanFlatBytePage(latin1, ((long) (latin1.length + 10)) << 32,
			page, tinyLex.getInterpreter(), (256 << 14) | 1);
		assertEquals(3L, (overLimit >>> 16) & 0xFL); // STOP_SLOW
		long badKeep = modeDfa.scanFlatBytePage(latin1, ((long) latin1.length) << 32,
			page, tinyLex.getInterpreter(), (256 << 14) | 3); // keepEnc = 3 (> 1) -> STOP_SLOW
		assertEquals(3L, (badKeep >>> 16) & 0xFL);
	}

	private static ATN buildLargeCompressedLexerATN() {
		// 52 rules (> 48 forces compressed short[] FlatLexerTable on build #1):
		// 0..46: keywords k00..k46
		// 47: SEMI ';'
		// 48: CR_ONLY '~' ~'\n'* -> channel(HIDDEN)  (has crSelfLoop=true, lfSelfLoop=false!)
		// 49: ID [a-zA-Z0-9_\u00e9]+
		// 50: WS [ \t\r\n]+ -> skip
		// 51: NL '\n' (fallback single-char)
		final int numRules = 52;
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,
			new LexerChannelAction(Lexer.HIDDEN)
		};
		atn.ruleToStartState = new RuleStartState[numRules];
		atn.ruleToStopState = new RuleStopState[numRules];
		atn.ruleToTokenType = new int[numRules];

		for (int i = 0; i < 47; i++) {
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			BasicState s1 = new BasicState();
			BasicState s2 = new BasicState();
			rs.ruleIndex = rstop.ruleIndex = s1.ruleIndex = s2.ruleIndex = i;
			rs.stopState = rstop;
			atn.addState(rs); atn.addState(rstop); atn.addState(s1); atn.addState(s2);
			rs.addTransition(new AtomTransition(s1, 'k'));
			s1.addTransition(new AtomTransition(s2, '0' + (i / 10)));
			s2.addTransition(new AtomTransition(rstop, '0' + (i % 10)));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = rstop;
			atn.ruleToTokenType[i] = i + 1;
		}

		// 47: SEMI ';'
		{
			int i = 47;
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			rs.ruleIndex = rstop.ruleIndex = i; rs.stopState = rstop;
			atn.addState(rs); atn.addState(rstop);
			rs.addTransition(new AtomTransition(rstop, ';'));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = rstop; atn.ruleToTokenType[i] = i + 1;
		}
		// 48: CR_ONLY '~' ~'\n'* -> channel(HIDDEN)
		{
			int i = 48;
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			BasicState open = new BasicState();
			StarLoopEntryState entry = new StarLoopEntryState();
			StarBlockStartState blk = new StarBlockStartState();
			BasicState body = new BasicState();
			StarLoopbackState loop = new StarLoopbackState();
			BasicState act = new BasicState();
			rs.ruleIndex = rstop.ruleIndex = open.ruleIndex = entry.ruleIndex = blk.ruleIndex
				= body.ruleIndex = loop.ruleIndex = act.ruleIndex = i;
			rs.stopState = rstop; entry.loopBackState = loop;
			loop.addTransition(new EpsilonTransition(entry));
			atn.addState(rs); atn.addState(rstop); atn.addState(open); atn.addState(entry);
			atn.addState(blk); atn.addState(body); atn.addState(loop); atn.addState(act);
			rs.addTransition(new AtomTransition(open, '~'));
			open.addTransition(new EpsilonTransition(entry));
			entry.addTransition(new EpsilonTransition(blk));
			entry.addTransition(new EpsilonTransition(act));
			blk.addTransition(new NotSetTransition(body, IntervalSet.of('\n')));
			body.addTransition(new EpsilonTransition(loop));
			act.addTransition(new ActionTransition(rstop, i, 1, false));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.defineDecisionState(entry);
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = rstop; atn.ruleToTokenType[i] = i + 1;
		}
		// 49: ID [a-zA-Z0-9_\u00e9]+
		{
			int i = 49;
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			PlusBlockStartState blk = new PlusBlockStartState();
			BasicState body = new BasicState();
			PlusLoopbackState loop = new PlusLoopbackState();
			rs.ruleIndex = rstop.ruleIndex = blk.ruleIndex = body.ruleIndex = loop.ruleIndex = i;
			rs.stopState = rstop; blk.loopBackState = loop;
			atn.addState(rs); atn.addState(rstop); atn.addState(blk); atn.addState(body); atn.addState(loop);
			IntervalSet idChars = new IntervalSet();
			idChars.add('a', 'z'); idChars.add('A', 'Z'); idChars.add('0', '9'); idChars.add('_'); idChars.add(0xE9);
			rs.addTransition(new EpsilonTransition(blk));
			blk.addTransition(new SetTransition(body, idChars));
			body.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			loop.addTransition(new EpsilonTransition(rstop));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = rstop; atn.ruleToTokenType[i] = i + 1;
		}
		// 50: WS [ \t\r\n]+ -> skip
		{
			int i = 50;
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			PlusBlockStartState blk = new PlusBlockStartState();
			BasicState body = new BasicState();
			PlusLoopbackState loop = new PlusLoopbackState();
			BasicState act = new BasicState();
			rs.ruleIndex = rstop.ruleIndex = blk.ruleIndex = body.ruleIndex = loop.ruleIndex = act.ruleIndex = i;
			rs.stopState = rstop; blk.loopBackState = loop;
			atn.addState(rs); atn.addState(rstop); atn.addState(blk); atn.addState(body); atn.addState(loop); atn.addState(act);
			IntervalSet ws = new IntervalSet();
			ws.add(' '); ws.add('\t'); ws.add('\r'); ws.add('\n');
			rs.addTransition(new EpsilonTransition(blk));
			blk.addTransition(new SetTransition(body, ws));
			body.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			loop.addTransition(new EpsilonTransition(act));
			act.addTransition(new ActionTransition(rstop, i, 0, false));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = rstop; atn.ruleToTokenType[i] = i + 1;
		}
		// 51: BARE_CR '\r'
		{
			int i = 51;
			RuleStartState rs = new RuleStartState();
			RuleStopState rstop = new RuleStopState();
			rs.ruleIndex = rstop.ruleIndex = i; rs.stopState = rstop;
			atn.addState(rs); atn.addState(rstop);
			rs.addTransition(new AtomTransition(rstop, '\r'));
			modeStart.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = rstop; atn.ruleToTokenType[i] = i + 1;
		}

		atn.defineDecisionState(modeStart);
		atn.modeToDFA = new DFA[] { new DFA(modeStart) };
		return atn;
	}
}
