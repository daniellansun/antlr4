/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link LineIndex},
 * {@link CodePointFrontierScanner}, {@link CodePointByteFrontierScanner},
 * {@link TokenList}, {@link CodePointBuffer}, {@link CodePointCharStream},
 * and {@link CodePointTokenBatcher}.
 */
public class TestCovRuntimeCoreFrontierLineAndTokens {

	private static final int T_KW = 1;
	private static final int T_ID = 2;
	private static final int T_WS = 3;
	private static final int T_NL = 4;
	private static final int T_HID = 5;

	private static void addSt(ATN atn, ATNState st, int rule) {
		st.stateNumber = atn.states.size();
		st.ruleIndex = rule;
		atn.addState(st);
	}

	/**
	 * Lexer ATN with:
	 * - T_KW: "if" (keyword)
	 * - T_ID: [a-z]+ (ASCII self-loop + keyword check)
	 * - T_WS: (' ' | '\t' | '\r' | '\n')+ -> skip (or hidden if hiddenMode)
	 * - T_NL: '\n' (when separateNl)
	 * - T_HID: '#' -> channel(HIDDEN)
	 */
	private static ATN buildFrontierLexerAtn(boolean wsSkip, boolean wsCrLf) {
		ATN atn = new ATN(ATNType.LEXER, T_HID);
		atn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,                  // 0
			new LexerChannelAction(Lexer.HIDDEN)       // 1
		};
		TokensStartState m0 = new TokensStartState();
		addSt(atn, m0, -1);
		m0.decision = 0;
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);

		RuleStartState[] starts = new RuleStartState[4];
		RuleStopState[] stops = new RuleStopState[4];
		for (int i = 0; i < 4; i++) {
			starts[i] = new RuleStartState();
			stops[i] = new RuleStopState();
			starts[i].stopState = stops[i];
			addSt(atn, starts[i], i);
			addSt(atn, stops[i], i);
			m0.addTransition(new EpsilonTransition(starts[i]));
		}
		// Rule 0: "if" -> T_KW
		BasicState k1 = new BasicState(); addSt(atn, k1, 0);
		starts[0].addTransition(new AtomTransition(k1, 'i'));
		k1.addTransition(new AtomTransition(stops[0], 'f'));

		// Rule 1: [a-z]+ -> T_ID (pure epsilon/non-epsilon separation -> zero stderr warnings)
		BasicState idBody = new BasicState(); addSt(atn, idBody, 1);
		BasicState idLoop = new BasicState(); addSt(atn, idLoop, 1);
		BasicState idStep = new BasicState(); addSt(atn, idStep, 1);
		starts[1].addTransition(new RangeTransition(idBody, 'a', 'z'));
		idBody.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idStep));
		idLoop.addTransition(new EpsilonTransition(stops[1]));
		idStep.addTransition(new RangeTransition(idLoop, 'a', 'z'));

		// Rule 2: WS -> skip or hidden (pure epsilon/non-epsilon separation)
		BasicState wsBody = new BasicState(); addSt(atn, wsBody, 2);
		BasicState wsLoop = new BasicState(); addSt(atn, wsLoop, 2);
		BasicState wsStep = new BasicState(); addSt(atn, wsStep, 2);
		BasicState wsAct = new BasicState(); addSt(atn, wsAct, 2);
		starts[2].addTransition(new AtomTransition(wsBody, ' '));
		starts[2].addTransition(new AtomTransition(wsBody, '\t'));
		if (wsCrLf) {
			starts[2].addTransition(new AtomTransition(wsBody, '\n'));
			starts[2].addTransition(new AtomTransition(wsBody, '\r'));
		}
		wsBody.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsStep));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsStep.addTransition(new AtomTransition(wsLoop, ' '));
		wsStep.addTransition(new AtomTransition(wsLoop, '\t'));
		if (wsCrLf) {
			wsStep.addTransition(new AtomTransition(wsLoop, '\n'));
			wsStep.addTransition(new AtomTransition(wsLoop, '\r'));
		}
		wsAct.addTransition(new ActionTransition(stops[2], 2, wsSkip ? 0 : 1, false));

		// Rule 3: '#' -> channel(HIDDEN)
		BasicState hMid = new BasicState(); addSt(atn, hMid, 3);
		starts[3].addTransition(new AtomTransition(hMid, '#'));
		hMid.addTransition(new ActionTransition(stops[3], 3, 1, false));

		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.ruleToTokenType = new int[] { T_KW, T_ID, T_WS, T_HID };
		atn.clearDFA();
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Lexer makeLexer(final ATN atn, CharStream input) {
		return new Lexer(input) {
			{
				setInterpreter(new LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "KW", "ID", "WS", "HID" }; }
			@Override public String[] getTokenNames() { return new String[] { null, "KW", "ID", "WS", "NL", "HID" }; }
			@Override public Vocabulary getVocabulary() {
				return new VocabularyImpl(new String[6], new String[] { null, "KW", "ID", "WS", "NL", "HID" });
			}
			@Override public String getGrammarFileName() { return "Front.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	@Test
	public void testLineIndexAllStreamTiersCrLfAndStatelessLookup() {
		// Build > 70 lines mixing '\n', "\r\n", bare '\r', and trailing '\r' to trigger growStarts() across ALL 4 tiers!
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 30; i++) {
			sb.append("a\nb\r\nc\r");
		}
		sb.append("tail\r"); // trailing bare '\r' at end of stream
		String mixed = sb.toString();

		// 1. CodePointStringCharStream (LF-only AND mixed CR/CRLF/LF)
		StringBuilder lfOnly = new StringBuilder();
		for (int i = 0; i < 70; i++) lfOnly.append("x\n");
		LineIndex liLf = LineIndex.build(CharStreams.fromString(lfOnly.toString()));
		assertEquals(1L << 32, liLf.lineAndCharPos(0));
		assertEquals(1L << 32, liLf.lineAndCharPos(-5));
		assertEquals(1L << 32, liLf.lineAndCharPosStateless(0));
		// Sequential same-line, next-line, skip-forward binary search, and backward binary search!
		assertEquals(1, (int) (liLf.lineAndCharPos(1) >>> 32));
		assertEquals(2, (int) (liLf.lineAndCharPos(2) >>> 32));
		assertEquals(51, (int) (liLf.lineAndCharPos(100) >>> 32));
		assertEquals(6, (int) (liLf.lineAndCharPos(10) >>> 32)); // backward binary search!
		assertEquals(51, (int) (liLf.lineAndCharPosStateless(100) >>> 32));

		// Mixed CR / CRLF / LF on String stream
		LineIndex liStr = LineIndex.build(CharStreams.fromString(mixed));
		// "a\nb\r\nc\r": line 1 starts 0 ("a\n"), line 2 starts 2 ("b\r\n"), line 3 starts 5 ("c\r"), line 4 starts 7!
		assertEquals(1, (int) (liStr.lineAndCharPos(0) >>> 32));
		assertEquals(2, (int) (liStr.lineAndCharPos(2) >>> 32));
		assertEquals(2, (int) (liStr.lineAndCharPos(3) >>> 32)); // '\r' stays on line 2
		assertEquals(2, (int) (liStr.lineAndCharPos(4) >>> 32)); // '\n' of "\r\n" stays on line 2
		assertEquals(3, (int) (liStr.lineAndCharPos(5) >>> 32));
		assertEquals(4, (int) (liStr.lineAndCharPos(7) >>> 32));

		// 2. CodePoint8BitCharStream (byte[])
		CharStream byteCs = CharStreams.fromByteBuffer(ByteBuffer.wrap(mixed.getBytes(StandardCharsets.ISO_8859_1)));
		LineIndex liBytes = LineIndex.build(byteCs);
		assertEquals(liStr.lineAndCharPosStateless(7), liBytes.lineAndCharPosStateless(7));
		assertEquals(liStr.lineAndCharPosStateless(mixed.length() - 1), liBytes.lineAndCharPosStateless(mixed.length() - 1));

		// 3. CodePoint16BitCharStream (char[] via BMP non-Latin1 char '\u03B1')
		CodePointBuffer.Builder cb16 = CodePointBuffer.builder(mixed.length() + 4);
		cb16.append(CharBuffer.wrap("\u03B1" + mixed));
		CharStream cs16 = CodePointCharStream.fromBuffer(cb16.build());
		LineIndex li16 = LineIndex.build(cs16);
		assertEquals(2, (int) (li16.lineAndCharPosStateless(3) >>> 32));
		assertEquals(4, (int) (li16.lineAndCharPosStateless(8) >>> 32));

		// 4. Generic non-CodePointCharStream (ANTLRInputStream: empty limit <= 0 AND mixed CR/CRLF/LF > 64 lines!)
		@SuppressWarnings("deprecation")
		LineIndex liEmptyGen = LineIndex.build(new ANTLRInputStream(""));
		assertEquals(1L << 32, liEmptyGen.lineAndCharPos(0));
		@SuppressWarnings("deprecation")
		LineIndex liGen = LineIndex.build(new ANTLRInputStream(mixed));
		assertEquals(liStr.lineAndCharPosStateless(7), liGen.lineAndCharPosStateless(7));
		assertEquals(liStr.lineAndCharPosStateless(mixed.length() - 1), liGen.lineAndCharPosStateless(mixed.length() - 1));

		// Large limit (> 2048 chars -> initialCapacityFor > INITIAL_CAPACITY branch)
		StringBuilder big = new StringBuilder();
		for (int i = 0; i < 3000; i++) big.append('a');
		assertEquals(1, (int) (LineIndex.build(CharStreams.fromString(big.toString())).lineAndCharPos(2999) >>> 32));

		// Sliced CodePointStringCharStream (limit < str.length() with trailing '\r' and '\n' past limit -> lines 89,100,109,112,120!)
		CodePointCharStream.CodePointStringCharStream slicedLfCr =
			new CodePointCharStream.CodePointStringCharStream(7, "sliced1", "a\nb\r\nc\r\r\n");
		LineIndex liSliced = LineIndex.build(slicedLfCr);
		assertEquals(4, (int) (liSliced.lineAndCharPosStateless(7) >>> 32));
		CodePointCharStream.CodePointStringCharStream slicedCrOnly =
			new CodePointCharStream.CodePointStringCharStream(4, "sliced2", "a\rb\rc\n");
		assertEquals(2, (int) (LineIndex.build(slicedCrOnly).lineAndCharPosStateless(3) >>> 32));

		// 32-bit CodePoint32BitCharStream with > 70 '\r' lines (hits growStarts on line 170!)
		StringBuilder cr70 = new StringBuilder("\uD83D\uDE00");
		for (int i = 0; i < 70; i++) cr70.append("x\r");
		CodePointBuffer.Builder cb32 = CodePointBuffer.builder(cr70.length());
		cb32.append(CharBuffer.wrap(cr70.toString()));
		LineIndex li32 = LineIndex.build(CodePointCharStream.fromBuffer(cb32.build()));
		assertEquals(71, (int) (li32.lineAndCharPosStateless(141) >>> 32));

		// Generic CharStream returning EOF before size() (line 193) AND generic > 70 '\r'-only lines (line 208)
		CharStream earlyEof = new CharStream() {
			int p = 0;
			@Override public String getText(Interval interval) { return ""; }
			@Override public void consume() { p++; }
			@Override public int LA(int i) { return p < 2 ? 'a' : IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return p; }
			@Override public void seek(int index) { p = index; }
			@Override public int size() { return 5; }
			@Override public String getSourceName() { return "early"; }
		};
		assertEquals(1, (int) (LineIndex.build(earlyEof).lineAndCharPos(1) >>> 32));
		@SuppressWarnings("deprecation")
		LineIndex liGenCr = LineIndex.build(new ANTLRInputStream(cr70.toString()));
		assertEquals(71, (int) (liGenCr.lineAndCharPosStateless(142) >>> 32));
	}

	@Test
	public void testCodePointBufferAndCharStreamAllTiersAndErrors() {
		// 1. CodePointBuffer BYTE / CHAR / INT direct factories, position(int), get(int), remaining, arrayOffset
		CodePointBuffer bByte = CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 'a', 'b', 'c' }));
		assertEquals(0, bByte.position());
		bByte.position(1);
		assertEquals(1, bByte.position());
		assertEquals(2, bByte.remaining());
		assertEquals('b', bByte.get(1));
		assertEquals(0, bByte.arrayOffset());

		CodePointBuffer bChar = CodePointBuffer.withChars(CharBuffer.wrap(new char[] { 'x', '\u03B1', 'z' }));
		bChar.position(1);
		assertEquals(1, bChar.position());
		assertEquals(2, bChar.remaining());
		assertEquals('\u03B1', bChar.get(1));
		assertEquals(0, bChar.arrayOffset());

		CodePointBuffer bInt = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 'p', 0x1F600, 'q' }));
		bInt.position(1);
		assertEquals(1, bInt.position());
		assertEquals(2, bInt.remaining());
		assertEquals(0x1F600, bInt.get(1));
		assertEquals(0, bInt.arrayOffset());

		// Builder.appendAsciiBytes (len <= 0, BYTE, CHAR, INT) & appendCodePoint (BYTE->CHAR, BYTE->INT, CHAR->INT, INT)
		CodePointBuffer.Builder b1 = CodePointBuffer.builder(4);
		b1.appendAsciiBytes(new byte[] { 'a' }, 0, 0); // len <= 0 no-op
		b1.appendAsciiBytes(new byte[] { 'a', 'b' }, 0, 2); // BYTE
		b1.appendCodePoint(0x03B1); // BYTE -> CHAR
		b1.appendAsciiBytes(new byte[] { 'c' }, 0, 1); // CHAR
		b1.appendCodePoint(0x1F600); // CHAR -> INT
		b1.appendAsciiBytes(new byte[] { 'd' }, 0, 1); // INT
		b1.appendCodePoint('e'); // INT
		b1.finishUtf8();
		CodePointBuffer built1 = b1.build();
		assertEquals(7, built1.remaining());

		CodePointBuffer.Builder b2 = CodePointBuffer.builder(4);
		b2.appendCodePoint('a');
		b2.appendCodePoint(0x1F600); // BYTE -> INT directly!
		assertEquals(2, b2.build().remaining());

		// 2. CodePointCharStream: consume() at EOF throws IllegalStateException; seek(<0) throws IllegalArgumentException;
		//    mark/release; getText clamped on 8-bit, 16-bit, 32-bit, and String streams
		CodePointCharStream sStr = CharStreams.fromString("ab");
		assertEquals(-1, sStr.mark());
		sStr.release(-1);
		sStr.seek(99); // clamped to size
		assertEquals(2, sStr.index());
		try { sStr.consume(); fail(); } catch (IllegalStateException expected) {}
		try { sStr.seek(-1); fail(); } catch (IllegalArgumentException expected) {}

		CodePointCharStream s8 = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { 'h', 'i' })));
		assertEquals("hi", s8.getText(Interval.of(0, 10)));
		assertEquals("", s8.getText(Interval.of(5, 6)));
		assertEquals(0, s8.LA(0));
		assertEquals('h', s8.LA(1));
		assertEquals(IntStream.EOF, s8.LA(-1));

		CodePointCharStream s16 = CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(new char[] { '\u03B1', 'b' })));
		assertEquals("\u03B1b", s16.getText(Interval.of(0, 10)));
		assertEquals("", s16.getText(Interval.of(5, 6)));
		assertEquals(0, s16.LA(0));

		CodePointCharStream s32 = CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 0x1F600, 'z' })));
		assertEquals("\uD83D\uDE00z", s32.getText(Interval.of(0, 10)));
		assertEquals("", s32.getText(Interval.of(5, 6)));
		assertEquals(0, s32.LA(0));
	}

	@Test
	public void testFrontierScannersTokenListLineFreeAndBatcher() {
		// 1. CodePointFrontierScanner (String) & CodePointByteFrontierScanner (byte[]):
		//    - space+tab-only skip vs skip-with-CRLF vs hidden-discard vs non-ASCII / bare '\r' / EOF bailouts
		//    - cold edge resolution (resolveColdEdge) + keyword check (classifyKeywordBytes)
		ATN atnCrLfSkip = buildFrontierLexerAtn(true, true);
		ATN atnSpaceTabSkip = buildFrontierLexerAtn(true, false);
		ATN atnHiddenWs = buildFrontierLexerAtn(false, true);

		String sample = "  \t\r\n\r\n\r  if  #  foo bar  #  if  \u00E9  end";
		byte[] sampleLatin1 = sample.getBytes(StandardCharsets.ISO_8859_1);

		// String frontier + Byte frontier via CommonTokenStream with discardOffChannel=true AND false!
		for (ATN atn : new ATN[] { atnCrLfSkip, atnSpaceTabSkip, atnHiddenWs }) {
			// String stream
			Lexer lStr = makeLexer(atn, CharStreams.fromString(sample));
			CommonTokenStream ctsStr = new CommonTokenStream(lStr);
			ctsStr.fill();
			assertTrue(ctsStr.size() >= 4);

			// 8-bit Latin-1 ByteBuffer stream (hits CodePointByteFrontierScanner & appendFlatBytePages!)
			CodePointCharStream bcs = CharStreams.fromByteBuffer(ByteBuffer.wrap(sampleLatin1));
			Lexer lByte = makeLexer(atn, bcs);
			CommonTokenStream ctsByte = new CommonTokenStream(lByte);
			ctsByte.setDiscardOffChannelTokens(true);
			while (ctsByte.LA(1) != Token.EOF) {
				ctsByte.consume();
			}
			assertEquals(Token.EOF, ctsByte.LA(1));

			// Direct nextStreamToken & scanAsciiBytesToken edge guards (non-default channel, _hitEOF, non-ASCII, bare '\r', trailing WS to EOF)
			CodePointCharStream.CodePoint8BitCharStream raw8 =
				(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
					CodePointBuffer.withBytes(ByteBuffer.wrap("   if  foo  \r\n  bar   ".getBytes(StandardCharsets.ISO_8859_1))));
			Lexer lb2 = makeLexer(atn, raw8);
			assertNull(CodePointFrontierScanner.nextStreamToken(lb2, raw8, Lexer.HIDDEN, true, 0, false));
			// Warm up DFA start state via one nextToken call so ds0 != null
			CommonToken first = (CommonToken) lb2.nextToken();
			assertNotNull(first);
			// Non-null recog._token guard returns null; clearing _token enables full byte frontier scan!
			assertNull(CodePointFrontierScanner.nextStreamToken(lb2, raw8, Token.DEFAULT_CHANNEL, true, 1, false));
			lb2._token = null;
			DFA dfa = atn.modeToDFA[0];
			DFAState ds0 = dfa.s0.get();
			assertNotNull(ds0);
			CommonToken t2 = CodePointFrontierScanner.nextStreamToken(lb2, raw8, Token.DEFAULT_CHANNEL, true, 1, false);
			assertNotNull(t2);
			assertEquals(atn == atnHiddenWs ? T_KW : T_ID, t2.getType());
			// emitToken == false (PACKED_PREPARED) path + trailing-WS-to-EOF bailout
			CodePointCharStream.CodePoint8BitCharStream rawTrail =
				(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
					CodePointBuffer.withBytes(ByteBuffer.wrap("   ".getBytes(StandardCharsets.ISO_8859_1))));
			Lexer lbTrail = makeLexer(atn, rawTrail);
			assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lbTrail, rawTrail, ds0, Token.DEFAULT_CHANNEL, false));
			// Non-ASCII byte (< 0) bailout
			CodePointCharStream.CodePoint8BitCharStream rawNonAscii =
				(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
					CodePointBuffer.withBytes(ByteBuffer.wrap(new byte[] { (byte) 0xE9 })));
			Lexer lbNonAscii = makeLexer(atn, rawNonAscii);
			assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lbNonAscii, rawNonAscii, ds0, -1, true));
			// resolveColdEdge guard: non-ASCII t -> null; mismatched ds0 -> null
			assertNull(CodePointFrontierScanner.resolveColdEdge(lbTrail, rawTrail, ds0, ds0, (200L << 32), 0L));
			assertNull(CodePointFrontierScanner.resolveColdEdge(lbTrail, rawTrail, org.antlr.v4.runtime.atn.ATNSimulator.ERROR, ds0, ('a' << 32), 0L));
		}

		// 2. TokenList packed / line-free / wide promotion / deltaChunk / multi-page boundary / unpackable fallback
		CharStream cs = CharStreams.fromString("abc\ndef\nghi");
		Tuple2<TokenSource, CharStream> pair1 = Tuple.create((TokenSource) new ListTokenSource(Collections.<Token>emptyList()), cs);
		Tuple2<TokenSource, CharStream> pair2 = Tuple.create((TokenSource) new ListTokenSource(Collections.<Token>emptyList()), cs);
		TokenList tl = new TokenList();
		// Add an object token first (curChunkIdentityPacked == false), then appendPackedLineFree -> allocates deltaChunk!
		tl.add(new CommonToken(T_ID, "obj0"));
		tl.appendPackedLineFree(pair1, T_ID, 0, 0, 2);
		// Trigger unpackable fallback (different sourcePair, negative start, channel > 0xFFFF)
		tl.appendPackedLineFree(pair2, T_ID, 0, 0, 2);
		tl.appendPackedLineFree(pair1, T_ID, 0, -1, 0);
		tl.appendPackedLineFree(pair1, T_ID, 0x20000, 0, 1);
		// Trigger wide line-free promotion (channel = 5 > 3 -> compact == false -> promoteCurrentPageToWide!)
		tl.appendPackedLineFree(pair1, T_ID, 5, 4, 6);
		assertEquals(T_ID, tl.get(1).getType());
		assertEquals(5, tl.get(5).getChannel());
		assertEquals(2, tl.get(5).getLine()); // lazy LineIndex resolved line 2!

		// Fresh TokenList filling > 260 compact line-free tokens (crosses 256-slot packed page boundary & chunk boundary!)
		TokenList tlBig = new TokenList();
		for (int i = 0; i < 270; i++) {
			tlBig.appendPackedLineFree(pair1, T_ID, i % 2 == 0 ? 0 : 1, 0, 2);
		}
		// Promote page 1 to wide via channel 5, then clear & reuse existing page slot as compact (advancePackedPage !wide && pageB != null!)
		tlBig.appendPackedLineFree(pair1, T_ID, 5, 4, 6);
		assertEquals(271, tlBig.size());
		assertEquals(5, tlBig.channelAtFast(270));
		tlBig.clear();
		tlBig.appendPackedLineFree(pair1, T_ID, 0, 0, 2);
		assertEquals(1, tlBig.size());

		// 3. CodePointTokenBatcher: manual line mutation clears lineFreeState, large line/col/pos returns -1 in resolveFlatModeBits
		StringBuilder bigInput = new StringBuilder();
		for (int i = 0; i < 600; i++) bigInput.append("if foo bar ");
		Lexer lBatch = makeLexer(atnCrLfSkip, CharStreams.fromString(bigInput.toString()));
		lBatch.setLine(20000); // triggers interp.isLineManuallyMutated() && line >= (1 << 14)!
		CommonTokenStream ctsBatch = new CommonTokenStream(lBatch);
		ctsBatch.fill();
		assertTrue(ctsBatch.size() > 1000);
		assertEquals(20000, ctsBatch.get(0).getLine());

		// 4. CodePointByteFrontierScanner extra paths: _hitEOF, pos >= limit, discardable HIDDEN '#' token (lines 92, 98, 288-292)
		CodePointCharStream.CodePoint8BitCharStream rawHid =
			(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap("#if".getBytes(StandardCharsets.ISO_8859_1))));
		Lexer lbHid = makeLexer(atnSpaceTabSkip, rawHid);
		DFAState ds0Space = atnSpaceTabSkip.modeToDFA[0].s0.get();
		assertNotNull(ds0Space);
		// Scan '#' (HIDDEN -> simple discardable!) then 'if' -> returns T_KW directly!
		CommonToken gotKw = CodePointByteFrontierScanner.scanAsciiBytesToken(lbHid, rawHid, ds0Space, Token.DEFAULT_CHANNEL, true);
		assertNotNull(gotKw);
		assertEquals(T_KW, gotKw.getType());
		// Now pos >= limit AND _hitEOF == true -> returns null!
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lbHid, rawHid, ds0Space, Token.DEFAULT_CHANNEL, true));
		lbHid._hitEOF = false;
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lbHid, rawHid, ds0Space, Token.DEFAULT_CHANNEL, true));

		// 5. CodePointFrontierScanner.nextAotStringToken (lines 136-158): register a minimal valid Format v2 AOT lexer blob!
		ATN aotAtn = buildFrontierLexerAtn(true, false);
		final String aotB64 = buildMinimalAotV2Base64(T_ID);
		org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.register(aotAtn, new org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return aotB64; }
		});
		// With s0 == null (fresh ATN!), nextStreamToken dispatches directly into nextAotStringToken!
		CodePointCharStream.CodePointStringCharStream aotIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("aa");
		Lexer aotLex = makeLexer(aotAtn, aotIn);
		CommonToken aotTok1 = CodePointFrontierScanner.nextStreamToken(aotLex, aotIn, Token.DEFAULT_CHANNEL, true, 7, false);
		assertNotNull(aotTok1);
		assertEquals(T_ID, aotTok1.getType());
		assertEquals(7, aotTok1.getTokenIndex());
		assertFalse(aotLex._hitEOF);
		CommonToken aotTok2 = CodePointFrontierScanner.nextStreamToken(aotLex, aotIn, Token.DEFAULT_CHANNEL, true, 8, false);
		assertNotNull(aotTok2);
		assertEquals(T_ID, aotTok2.getType());
		assertEquals(8, aotTok2.getTokenIndex());
		assertTrue(aotLex._hitEOF);
		// Third call with _hitEOF == true returns null cleanly
		assertNull(CodePointFrontierScanner.nextStreamToken(aotLex, aotIn, Token.DEFAULT_CHANNEL, true, 9, false));

		// 6. Regression: AOT clearDFA() (ds0 == null) + CommonTokenStream(discardOffChannel=false) with leading HIDDEN '#'
		//    must NEVER return the hidden token as LT(1), must buffer it on HIDDEN channel, and must keep
		//    discardOffChannel=true and SlidingWindowTokenStream(discardOffChannel=false) working via AOT!
		ATN aotHidAtn = buildFrontierLexerAtn(true, false);
		final String aotHidB64 = buildMinimalAotV2WithHiddenBase64(T_ID, T_HID);
		org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.register(aotHidAtn, new org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return aotHidB64; }
		});
		// 6a. CommonTokenStream (discardOffChannel=false): nextStreamToken(allowOffChannel=false) returns null on ds0==null
		aotHidAtn.clearDFA();
		CommonTokenStream aotCts = new CommonTokenStream(makeLexer(aotHidAtn, CharStreams.fromString("#a#a")));
		assertEquals(T_ID, aotCts.LT(1).getType());
		assertEquals(Token.DEFAULT_CHANNEL, aotCts.LT(1).getChannel());
		assertEquals(T_HID, aotCts.get(0).getType());
		assertEquals(Lexer.HIDDEN, aotCts.get(0).getChannel());
		aotCts.consume();
		assertEquals(T_ID, aotCts.LT(1).getType());
		assertEquals(Lexer.HIDDEN, aotCts.get(2).getChannel());
		aotCts.consume();
		assertEquals(Token.EOF, aotCts.LT(1).getType());

		// 6b. CommonTokenStream (discardOffChannel=true): AOT skips leading HIDDEN '#' in place with ds0 still null
		aotHidAtn.clearDFA();
		CommonTokenStream aotDiscardCts = new CommonTokenStream(makeLexer(aotHidAtn, CharStreams.fromString("#a#a")));
		aotDiscardCts.setDiscardOffChannelTokens(true);
		assertEquals(T_ID, aotDiscardCts.LT(1).getType());
		assertEquals(Token.DEFAULT_CHANNEL, aotDiscardCts.LT(1).getChannel());
		assertNull("discardOffChannel=true AOT path must not build live DFA s0", aotHidAtn.modeToDFA[0].s0.get());
		aotDiscardCts.consume();
		assertEquals(T_ID, aotDiscardCts.LT(1).getType());
		aotDiscardCts.consume();
		assertEquals(Token.EOF, aotDiscardCts.LT(1).getType());

		// 6c. SlidingWindowTokenStream (discardOffChannel=false, allowOffChannel=true): buffers HIDDEN '#' and exposes 'a'
		aotHidAtn.clearDFA();
		SlidingWindowTokenStream aotSw = new SlidingWindowTokenStream(
			makeLexer(aotHidAtn, CharStreams.fromString("#a#a")), Token.DEFAULT_CHANNEL, false);
		assertEquals(T_ID, aotSw.LT(1).getType());
		assertEquals(Lexer.HIDDEN, aotSw.get(0).getChannel());
		aotSw.consume();
		assertEquals(T_ID, aotSw.LT(1).getType());
		assertEquals(Lexer.HIDDEN, aotSw.get(2).getChannel());
		aotSw.consume();
		assertEquals(Token.EOF, aotSw.LT(1).getType());
	}

	/**
	 * Format v2 AOT lexer blob accepting 1-char {@code '#'} on {@link Lexer#HIDDEN}
	 * ({@code hidType}) and 1-char {@code 'a'} on {@link Token#DEFAULT_CHANNEL} ({@code plainType}).
	 */
	private static String buildMinimalAotV2WithHiddenBase64(int plainType, int hidType) {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		out.write('A'); out.write('L'); out.write(2);
		writeVarUInt(out, 1); // numModes = 1
		out.write(1);         // mode 0 present
		writeVarUInt(out, 1); // numNonTerminal = 1
		writeVarUInt(out, 2); // numStates = 2 (state 1 = start, state 2 = '#' HIDDEN terminal)
		out.write(0);         // flagsRaw = 0
		writeVarUInt(out, 1); // fastHiddenChannel = -1
		writeVarUInt(out, 0); // fastHiddenEmitWord = 0
		writeVarUInt(out, 0); // fastSkipLo = 0
		writeVarUInt(out, 0); // fastHiddenLo = 0
		// stateMeta[1]: start state (0); stateMeta[2]: KIND_CHANNEL (3 << 16) | (1 << 20) | hidType
		writeVarUInt(out, 0);
		writeVarUInt(out, (3 << 16) | (1 << 20) | hidType);
		writeVarUInt(out, 0); // ef2Count = 0
		// startTrans[128]: 35 zeros, '#' (35) = -(2048 + 2) = -2050, 61 zeros (36..96), 'a' (97) = -2 - plainType, 30 zeros
		int hidEdge = -(2048 + 2);
		int zzHid = (hidEdge << 1) ^ (hidEdge >> 31);
		int horizEdge = -2 - plainType;
		int zzHoriz = (horizEdge << 1) ^ (horizEdge >> 31);
		writeVarUInt(out, (34 << 1)); writeVarUInt(out, 0);          // 35 zeros (0..34)
		writeVarUInt(out, (0 << 1) | 1); writeVarUInt(out, zzHid);   // 1 literal: '#' non-plain terminal state 2
		writeVarUInt(out, (60 << 1)); writeVarUInt(out, 0);          // 61 zeros (36..96)
		writeVarUInt(out, (0 << 1) | 1); writeVarUInt(out, zzHoriz); // 1 literal: 'a' 1-char plain
		writeVarUInt(out, (29 << 1)); writeVarUInt(out, 0);          // 30 zeros (98..127)
		out.write(1);         // useDirect = 1
		writeVarUInt(out, 0); // classShift = 0
		writeVarUInt(out, 1); // numClasses = 1
		writeVarUInt(out, (127 << 1)); out.write(0);
		writeVarUInt(out, 1); // numUniqueRows = 1
		writeVarUInt(out, 0); writeVarUInt(out, 0);
		writeVarUInt(out, 0); writeVarUInt(out, 0);
		out.write(0);         // hasEf8 = 0
		return java.util.Base64.getEncoder().encodeToString(out.toByteArray());
	}

	/**
	 * Clean-room Format v2 AOT lexer blob for a 1-mode, 1-state direct DFA accepting single ASCII 'a' as {@code tokType}.
	 */
	private static String buildMinimalAotV2Base64(int tokType) {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		// Magic 'A','L', version 2
		out.write('A'); out.write('L'); out.write(2);
		writeVarUInt(out, 1); // numModes = 1
		out.write(1);         // mode 0 present
		writeVarUInt(out, 1); // numNonTerminal = 1
		writeVarUInt(out, 1); // numStates = 1
		out.write(0);         // flagsRaw = 0
		writeVarUInt(out, 1); // fastHiddenChannel = -1 (zigzag(-1) = 1)
		writeVarUInt(out, 0); // fastHiddenEmitWord = 0
		writeVarUInt(out, 0); // fastSkipLo = 0
		writeVarUInt(out, 0); // fastHiddenLo = 0
		// stateMeta[1]: KIND_PLAIN (1 << 16) | tokType
		writeVarUInt(out, (1 << 16) | tokType);
		writeVarUInt(out, 0); // ef2Count = 0
		// startTrans[128] RLE shorts: 97 zeros ('\0'..'`'), 1 literal (-2 - tokType -> 1-char horiz KIND_PLAIN), 30 zeros
		int horizEdge = -2 - tokType;
		int zzHoriz = (horizEdge << 1) ^ (horizEdge >> 31);
		writeVarUInt(out, (96 << 1)); writeVarUInt(out, 0);          // 97 copies of 0
		writeVarUInt(out, (0 << 1) | 1); writeVarUInt(out, zzHoriz); // 1 literal: 1-char horiz KIND_PLAIN
		writeVarUInt(out, (29 << 1)); writeVarUInt(out, 0);          // 30 copies of 0
		out.write(1);         // useDirect = 1
		writeVarUInt(out, 0); // classShift = 0
		writeVarUInt(out, 1); // numClasses = 1
		// cClass[128] RLE bytes: 128 zeros
		writeVarUInt(out, (127 << 1)); out.write(0);
		writeVarUInt(out, 1); // numUniqueRows = 1
		// rowOffset[1] RLE shorts: 1 zero
		writeVarUInt(out, 0); writeVarUInt(out, 0);
		// uniqueRows[1] RLE shorts: 1 EDGE_ERROR (0)
		writeVarUInt(out, 0); writeVarUInt(out, 0);
		out.write(0);         // hasEf8 = 0
		return java.util.Base64.getEncoder().encodeToString(out.toByteArray());
	}

	private static void writeVarUInt(java.io.ByteArrayOutputStream out, int v) {
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}
}
