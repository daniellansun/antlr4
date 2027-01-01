/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.SingletonPredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.Channels;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link TokenList},
 * {@link TokenListSupport}, {@link CharStreams}, {@link CodePointUtf8ChunkDecoder},
 * {@link CodePointLexerRunner}, {@link CodePointTokenBatcher},
 * {@link SlidingWindowTokenStream}, {@link SlidingWindowTokenSupport},
 * {@link TokenStreamCursor}, {@link CommonTokenStreamCursor},
 * {@link BufferedTokenStream}, {@link ParserDiagnostics},
 * {@link ErrorMessageContext}, {@link CommonToken}, and {@link TokenStreamRewriter}.
 */
public class TestCovRuntimeCoreStreamsAndBatcherIter5 {

	private static final int T_CRWS = 1;
	private static final int T_WORD = 2;
	private static final int T_NL = 3;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'\\r'", "'w'", "'\\n'" },
		new String[] { null, "CRWS", "WORD", "NL" }
	);

	/** Custom Charset allowing deterministic decodeLoop/implFlush OVERFLOW and REPORT error tests. */
	private static final class SyntheticTestCharset extends Charset {
		final boolean overflowDecodeOnce;
		final boolean overflowFlushOnce;
		final boolean errorOnFlush;

		SyntheticTestCharset(boolean overflowDecodeOnce, boolean overflowFlushOnce, boolean errorOnFlush) {
			super("X-ANTLR-SYNTH", null);
			this.overflowDecodeOnce = overflowDecodeOnce;
			this.overflowFlushOnce = overflowFlushOnce;
			this.errorOnFlush = errorOnFlush;
		}

		@Override public boolean contains(Charset cs) { return false; }
		@Override public CharsetEncoder newEncoder() { throw new UnsupportedOperationException(); }

		@Override
		public CharsetDecoder newDecoder() {
			return new CharsetDecoder(this, 1.0f, 1.0f) {
				boolean didDecodeOverflow;
				boolean didFlushOverflow;

				@Override
				protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
					if (overflowDecodeOnce && !didDecodeOverflow && in.hasRemaining()) {
						didDecodeOverflow = true;
						if (out.hasRemaining()) {
							out.put((char) (in.get() & 0xFF));
						}
						return CoderResult.OVERFLOW;
					}
					while (in.hasRemaining() && out.hasRemaining()) {
						out.put((char) (in.get() & 0xFF));
					}
					return in.hasRemaining() ? CoderResult.OVERFLOW : CoderResult.UNDERFLOW;
				}

				@Override
				protected CoderResult implFlush(CharBuffer out) {
					if (errorOnFlush) {
						return CoderResult.malformedForLength(1);
					}
					if (overflowFlushOnce && !didFlushOverflow) {
						didFlushOverflow = true;
						if (out.hasRemaining()) {
							out.put('!');
						}
						return CoderResult.OVERFLOW;
					}
					return CoderResult.UNDERFLOW;
				}
			};
		}
	}

	@Test
	public void testCharStreamsNonUtf8ReportAndFlushAndUtf8EmptyChunk() throws IOException {
		// 1. CharStreams.fromChannel with non-UTF-8 (US_ASCII) + CodingErrorAction.REPORT on malformed byte -> L849!
		try {
			CharStreams.fromChannel(
				Channels.newChannel(new ByteArrayInputStream(new byte[] { (byte) 0xFF })),
				StandardCharsets.US_ASCII, 16, CodingErrorAction.REPORT, "malformed", 1);
			fail("expected MalformedInputException");
		}
		catch (MalformedInputException expected) {
			assertEquals(1, expected.getInputLength());
		}

		// 2. CharStreams.fromChannel with decode OVERFLOW + flush OVERFLOW -> hits L631 & L638!
		CharStream csOverflow = CharStreams.fromChannel(
			Channels.newChannel(new ByteArrayInputStream(new byte[] { 'a', 'b', 'c' })),
			new SyntheticTestCharset(true, true, false), 16, CodingErrorAction.REPLACE, "ovf", 3);
		assertEquals("abc!", csOverflow.getText(Interval.of(0, csOverflow.size() - 1)));

		// 3. CharStreams.fromChannel with flushResult.isError() && CodingErrorAction.REPORT -> hits L863!
		try {
			CharStreams.fromChannel(
				Channels.newChannel(new ByteArrayInputStream(new byte[] { 'a' })),
				new SyntheticTestCharset(false, false, true), 16, CodingErrorAction.REPORT, "flushErr", 1);
			fail("expected MalformedInputException on flush");
		}
		catch (MalformedInputException expected) {
			assertEquals(1, expected.getInputLength());
		}

		// 4. CodePointUtf8ChunkDecoder L279 & L356: pending incomplete UTF-8 byte followed by 0-length chunk!
		CodePointBuffer.Builder cpb = CodePointBuffer.builder(8);
		CodePointUtf8ChunkDecoder.appendUtf8(cpb, ByteBuffer.wrap(new byte[] { (byte) 0xE2 })); // sets utf8Pending != 0
		CodePointUtf8ChunkDecoder.appendUtf8(cpb, ByteBuffer.wrap(new byte[0])); // i == lim on entry -> hits L279 false & L356!
		CodePointUtf8ChunkDecoder.appendUtf8(cpb, ByteBuffer.wrap(new byte[] { (byte) 0x82, (byte) 0xAC })); // finishes U+20AC
		CodePointBuffer buf = cpb.build();
		assertEquals(1, buf.remaining());
	}

	@Test
	public void testCodePointLexerRunnerCrSelfLoopWithoutLfAndTokenBatcherBranches() {
		// Build a Lexer ATN where rule 0 matches [\r ]+ (CR self-loops, LF does NOT -> hits CodePointLexerRunner L344!),
		// rule 1 matches [a-z]+, rule 2 matches \n.
		final ATN lexAtn = new ATN(ATNType.LEXER, 10);
		TokensStartState m0 = new TokensStartState();
		lexAtn.addState(m0);
		lexAtn.defineDecisionState(m0);
		lexAtn.modeToStartState.add(m0);

		// Rule 0: [\r ]+ -> T_CRWS (proper PlusBlockStartState / PlusLoopbackState -> 0 ATN warnings!)
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		org.antlr.v4.runtime.atn.PlusBlockStartState r0blk = new org.antlr.v4.runtime.atn.PlusBlockStartState(); r0blk.ruleIndex = 0;
		BasicState r0mid = new BasicState(); r0mid.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BlockEndState r0end = new org.antlr.v4.runtime.atn.BlockEndState(); r0end.ruleIndex = 0;
		org.antlr.v4.runtime.atn.PlusLoopbackState r0lb = new org.antlr.v4.runtime.atn.PlusLoopbackState(); r0lb.ruleIndex = 0;
		RuleStopState r0stop = new RuleStopState(); r0stop.ruleIndex = 0;
		r0.stopState = r0stop;
		r0blk.loopBackState = r0lb;
		r0blk.endState = r0end;
		r0end.startState = r0blk;
		lexAtn.addState(r0); lexAtn.addState(r0blk); lexAtn.addState(r0mid); lexAtn.addState(r0end); lexAtn.addState(r0lb); lexAtn.addState(r0stop);
		lexAtn.defineDecisionState(r0lb);
		m0.addTransition(new EpsilonTransition(r0));
		IntervalSet crSpace = new IntervalSet();
		crSpace.add('\r');
		crSpace.add(' ');
		r0.addTransition(new EpsilonTransition(r0blk));
		r0blk.addTransition(new EpsilonTransition(r0mid));
		r0mid.addTransition(new SetTransition(r0end, crSpace));
		r0end.addTransition(new EpsilonTransition(r0lb));
		r0lb.addTransition(new EpsilonTransition(r0blk));
		r0lb.addTransition(new EpsilonTransition(r0stop));

		// Rule 1: [a-z]+ -> T_WORD (proper PlusBlockStartState / PlusLoopbackState -> 0 ATN warnings!)
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		org.antlr.v4.runtime.atn.PlusBlockStartState r1blk = new org.antlr.v4.runtime.atn.PlusBlockStartState(); r1blk.ruleIndex = 1;
		BasicState r1mid = new BasicState(); r1mid.ruleIndex = 1;
		org.antlr.v4.runtime.atn.BlockEndState r1end = new org.antlr.v4.runtime.atn.BlockEndState(); r1end.ruleIndex = 1;
		org.antlr.v4.runtime.atn.PlusLoopbackState r1lb = new org.antlr.v4.runtime.atn.PlusLoopbackState(); r1lb.ruleIndex = 1;
		RuleStopState r1stop = new RuleStopState(); r1stop.ruleIndex = 1;
		r1.stopState = r1stop;
		r1blk.loopBackState = r1lb;
		r1blk.endState = r1end;
		r1end.startState = r1blk;
		lexAtn.addState(r1); lexAtn.addState(r1blk); lexAtn.addState(r1mid); lexAtn.addState(r1end); lexAtn.addState(r1lb); lexAtn.addState(r1stop);
		lexAtn.defineDecisionState(r1lb);
		m0.addTransition(new EpsilonTransition(r1));
		r1.addTransition(new EpsilonTransition(r1blk));
		r1blk.addTransition(new EpsilonTransition(r1mid));
		r1mid.addTransition(new SetTransition(r1end, IntervalSet.of('a', 'z')));
		r1end.addTransition(new EpsilonTransition(r1lb));
		r1lb.addTransition(new EpsilonTransition(r1blk));
		r1lb.addTransition(new EpsilonTransition(r1stop));

		// Rule 2: '\n' -> T_NL
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2stop = new RuleStopState(); r2stop.ruleIndex = 2;
		r2.stopState = r2stop;
		lexAtn.addState(r2); lexAtn.addState(r2stop);
		m0.addTransition(new EpsilonTransition(r2));
		r2.addTransition(new AtomTransition(r2stop, '\n'));

		lexAtn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		lexAtn.ruleToStopState = new RuleStopState[] { r0stop, r1stop, r2stop };
		lexAtn.ruleToTokenType = new int[] { T_CRWS, T_WORD, T_NL };
		lexAtn.modeToDFA = new DFA[] { new DFA(m0, 0) };

		final String[] rnames = new String[] { "CRWS", "WORD", "NL" };
		final String[] mnames = new String[] { "DEFAULT_MODE" };
		Lexer crLexer = new Lexer(CharStreams.fromString(" \r\nword")) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return rnames; }
			@Override public String[] getModeNames() { return mnames; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Cr.g4"; }
		};
		crLexer.setInterpreter(new LexerATNSimulator(crLexer, lexAtn));
		crLexer.removeErrorListeners();

		// Warm up DFA so CRWS self-loop (' ' -> ' ' and '\r' -> '\r') snapshot is populated (crSelfLoop=true, lfSelfLoop=false),
		// then run direct crLexer.nextToken() on "  \r\r\nword" -> enters CodePointLexerRunner.advanceLineSelfLoopString -> hits L343-344!
		crLexer.setInputStream(CharStreams.fromString("  \r\r word"));
		while (crLexer.nextToken().getType() != Token.EOF) {
			// populate self-loop transitions on ds1
		}
		crLexer.setInputStream(CharStreams.fromString("  \r\nword  \r\n"));
		Token t0 = crLexer.nextToken();
		Token t1 = crLexer.nextToken();
		Token t2 = crLexer.nextToken();
		assertEquals(T_CRWS, t0.getType());
		assertEquals(T_NL, t1.getType());
		assertEquals(T_WORD, t2.getType());

		// Also scan 8-bit Latin-1 byte[] CodePointCharStream through CommonTokenStream -> hits CodePointByteFrontierScanner branches!
		try {
			CharStream byteCs = CharStreams.fromChannel(
				Channels.newChannel(new ByteArrayInputStream("  \r\nword   abc \r\ndef  ".getBytes(StandardCharsets.ISO_8859_1))),
				StandardCharsets.ISO_8859_1, 64, CodingErrorAction.REPLACE, "latin1", 22);
			crLexer.setInputStream(byteCs);
			CommonTokenStream byteCts = new CommonTokenStream(crLexer);
			byteCts.fill();
			assertTrue(byteCts.size() >= 6);
		}
		catch (IOException ex) {
			throw new AssertionError(ex);
		}

		// Also CodePointTokenBatcher branches: setText("custom") (text != null -> L174, L181) & CodePoint16BitCharStream (!supportsFlatScan -> L208)!
		CharStream utf16Cs = CharStreams.fromString("word\u0100abc def");
		crLexer.setInputStream(utf16Cs);
		CommonTokenStream u16Cts = new CommonTokenStream(crLexer);
		u16Cts.fill();
		assertTrue(u16Cts.size() >= 2);

		// Also exercise CodePointTokenBatcher branches:
		// - custom getLine/setLine (!isDefaultLinePosEligible() -> L175, L199, L234, L499)
		// - manual setCharPositionInLine(2000) exceeding compact 10-bit col (L181, L182, L208, L242, L414)
		// - input.position > 0 before batch (L198)
		// - recog._input != input / !isDirectPackedTokenEligible (L554)
		Lexer customLineLex = new Lexer(CharStreams.fromString("abc def ghi")) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return rnames; }
			@Override public String[] getModeNames() { return mnames; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "CL.g4"; }
			@Override public void setLine(int line) { super.setLine(line); }
		};
		customLineLex.setInterpreter(new LexerATNSimulator(customLineLex, lexAtn));
		customLineLex.setCharPositionInLine(2048); // >= (1 << 10) -> overflows compact col!
		CommonTokenStream customCts = new CommonTokenStream(customLineLex);
		customCts.fill();
		assertTrue(customCts.size() >= 3);

		// CodePointTokenBatcher with input.position > 0 and non-default _interp
		CodePointCharStream cpIn = CharStreams.fromString("abc def");
		cpIn.consume(); // position == 1 -> L198 false!
		crLexer.setInputStream(cpIn);
		CommonTokenStream posCts = new CommonTokenStream(crLexer);
		posCts.fill();
		assertEquals("bc", posCts.get(0).getText());

		// Also direct appendPackedBatch fallback when !isDirectPackedTokenEligible (L554)!
		Lexer nonDirectLex = new Lexer(CharStreams.fromString("abc")) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return rnames; }
			@Override public String[] getModeNames() { return mnames; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "ND.g4"; }
			@Override public Token emit() { return super.emit(); }
		};
		nonDirectLex.setInterpreter(new LexerATNSimulator(nonDirectLex, lexAtn));
		CommonTokenStream nonDirectCts = new CommonTokenStream(nonDirectLex);
		assertTrue(CodePointTokenBatcher.appendPackedBatch(nonDirectCts, 8, nonDirectLex, nonDirectCts.fastTokens, false, 0) > 0);
	}

	@Test
	public void testTokenListWideClearCompactAndCursorStreamsEdgeLines() {
		CharStream cs = CharStreams.fromString("abcdefghij");
		Tuple2<TokenSource, CharStream> pair1 = Tuple.<TokenSource, CharStream>create(null, cs);
		Tuple2<TokenSource, CharStream> pair2 = Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("xyz"));

		// 1. TokenList L508-509: write a WIDE token on page 0 -> clear() -> write a COMPACT token on page 0!
		TokenList list = new TokenList();
		list.appendPacked(pair1, 2000, 0, 0, 1, 1, 0, null); // type 2000 > 1022 -> wide page (packedMetaB[0] != null)
		assertNotNull(list.packedMetaB[0]);
		list.clear();
		list.appendPacked(pair1, 1, 0, 0, 1, 1, 0, null); // compact on reused page 0 -> clears packedMetaB[0] (L508-509)!
		assertEquals(1, list.size);
		assertEquals(null, list.packedMetaB[0]);

		// TokenList L108 (stream != packedSource.getItem2()), L341/351 (appendPackedLineFree EVERY overflow arm!),
		// L682/718 (typeAtFast/channelAtFast with chunks==null && packedDeltaChunks!=null AND size!=packedSize!)
		list.resolveLineAndCharPos(CharStreams.fromString("other"), 0); // L108!
		list.appendPackedLineFree(pair2, 1, 0, 0, 1); // different sourcePair -> unpackable (L341)!
		list.appendPackedLineFree(pair1, 1, 5, 0, 1); // channel 5 > 3 -> wide line-free (L351)!
		list.appendPackedLineFree(pair1, 1, 0, (1 << 27), (1 << 27) + 1); // start >= 1<<27 (L351)!
		list.appendPackedLineFree(pair1, 1, 0, 0, (1 << 24) + 1); // len >= 1<<24 (L351)!
		list.appendPackedLineFree(pair1, 2000, 0, 0, 1); // type > 1022 (L351)!
		list.appendPackedLineFree(pair1, 1, 0, 0, 1); // compact line-free on wide page
		assertEquals(7, list.size);
		// Test typeAtFast/channelAtFast short-circuit arms independently on a clean packed TokenList!
		TokenList cleanPacked = new TokenList();
		cleanPacked.appendPacked(pair1, 1, 0, 0, 0, 1, 0, null);
		cleanPacked.packedDeltaChunks = new byte[1][];
		assertEquals(1, cleanPacked.typeAtFast(0)); // chunks==null, packedDeltaChunks!=null (L682)!
		assertEquals(0, cleanPacked.channelAtFast(0)); // L718!
		cleanPacked.packedDeltaChunks = null;
		cleanPacked.packedSize = 0;
		assertEquals(1, cleanPacked.typeAtFast(0)); // chunks==null, packedDeltaChunks==null, size!=packedSize (L682)!
		assertEquals(0, cleanPacked.channelAtFast(0)); // L718!

		// 2. SlidingWindowTokenStream.reserveSlot() enforcing maxBufferedTokens before token consumption/page alloc
		ListTokenSource src = new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>")
		));
		SlidingWindowTokenStream sw = new SlidingWindowTokenStream(src, Token.DEFAULT_CHANNEL, false);
		sw.setMaxBufferedTokens(2);
		assertEquals(1, sw.LA(1));
		assertEquals(2, sw.LA(2));
		try {
			sw.reserveSlot();
			fail("expected ParseCancellationException");
		}
		catch (ParseCancellationException expected) {
			assertTrue(expected.getMessage().contains("maxBufferedTokens"));
		}

		// 3. TokenStreamCursor L316 (laSlow on BufferedTokenStream with s.p < 0 -> idx < 0 -> list.get(idx).getType())
		//    AND L303, L312, L321, L393, L395 (empty BufferedTokenStream edge cases)!
		BufferedTokenStream emptyBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyBts.fetchedEOF = true;
		emptyBts.p = -5;
		try {
			TokenStreamCursor.laSlow(emptyBts, 2); // target = -4 -> idx < 0 -> hits L316!
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		emptyBts.p = 0;
		try {
			TokenStreamCursor.laSlow(emptyBts, Integer.MAX_VALUE); // sz == 0 -> L312 false arm!
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			TokenStreamCursor.laSlow(emptyBts, 5); // idx >= sz, sz == 0 -> L321 false arm!
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			TokenStreamCursor.ltSlowBuffered(emptyBts, 5); // sz == 0 -> L393 false arm!
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		emptyBts.p = 5;
		try {
			TokenStreamCursor.laSlow(emptyBts, -1); // idx = 4 >= list.size -> L303 false arm!
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}

		// 4. CommonTokenStreamCursor L497, L499, L527, L536:
		//    wide packedMetaB page & packedDeltaChunks & pullNextMatchIndex when no more tokens exist!
		CommonTokenStream wideCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		wideCts.fastTokens.appendPacked(pair1, 2000, 0, 0, 1, 1, 0, null); // wide page (packedMetaB[0] != null -> L499!)
		wideCts.fastTokens.appendPacked(pair1, 1, 0, 1, 2, 1, 1, null);
		wideCts.fetchedEOF = true;
		long packedNext = CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(wideCts, wideCts.fastTokens, 0, 1, 2);
		assertEquals(1, (int) packedNext);
		// Add delta chunk -> hits L497!
		wideCts.fastTokens.add(0, new CommonToken(3, "d"));
		long deltaNext = CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(wideCts, wideCts.fastTokens, 0, 1, 3);
		assertEquals(-1L, deltaNext);

		// 5. BufferedTokenStream L398, L633, L647, L904 & CommonToken L271, L460 & TokenStreamRewriter L427, L622, L653
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"), new CommonToken(Token.EOF, "<EOF>")
		)));
		cts.fill();
		TokenStreamRewriter rw = new TokenStreamRewriter(cts);
		assertEquals("", rw.getText(Interval.of(2, 1)));
		assertEquals("", rw.getText(Interval.of(-1, 1)));
		assertEquals("", rw.getText(Interval.of(0, -1)));
		assertEquals("ab", rw.getText(Interval.of(0, 10)));
		// CommonToken.fixedLiteral (L460) and null stream text (L271)
		CommonToken ct = new CommonToken(pair1, 1, 0, 0, 1);
		assertEquals("ab", ct.getText());
		assertEquals(null, CommonToken.fixedLiteral(null, 1, (CodePointCharStream) cs, 0, 1));
	}

	@Test
	public void testParserDiagnosticsEmptyLocalAndErrorMessageContextBranches() {
		// 1. ParserDiagnostics L624 (reachesEmptyLocal with cur.getReturnState(i) == EMPTY_LOCAL_STATE_KEY)
		//    and L778/L810 (detectMissingSeparator with EOF separator & multi-transition state)!
		final ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		StarLoopEntryState loop = new StarLoopEntryState(); loop.ruleIndex = 0;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		StarLoopbackState lb = new StarLoopbackState(); lb.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		loop.loopBackState = lb;
		atn.addState(r0); atn.addState(loop); atn.addState(body); atn.addState(lb); atn.addState(stop0);
		atn.defineDecisionState(loop);
		r0.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(body));
		loop.addTransition(new EpsilonTransition(stop0));
		body.addTransition(new AtomTransition(lb, Token.EOF)); // sep.label == Token.EOF -> L778!
		lb.addTransition(new EpsilonTransition(loop));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };

		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(Token.EOF, "<EOF>")
		)));
		cts.fill();
		Parser p = new Parser(cts) {
			@Override public ATN getATN() { return atn; }
			@Override public String[] getRuleNames() { return new String[] { "r0", null }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String getGrammarFileName() { return "PD.g4"; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		p._ctx = new ParserRuleContext();

		// Build non-empty ArrayPredictionContext containing EMPTY_LOCAL_STATE_KEY via PredictionContext.join!
		PredictionContext localCtx = PredictionContext.join(
			PredictionContext.EMPTY_LOCAL,
			PredictionContext.EMPTY_FULL.getChild(stop0.stateNumber));
		ATNConfigSet deadEnds = new ATNConfigSet();
		deadEnds.setOutermostConfigSet(false);
		// Use RuleStopState (canUseSummaryNextTokens == false) so collectDeadEndContinuations calls resolveContinuationContext -> reachesEmptyLocal -> L624!
		deadEnds.add(ATNConfig.create(stop0, 1, localCtx));
		NoViableAltException nvae = new NoViableAltException(p, cts, cts.get(0), cts.get(0), deadEnds, p._ctx);
		IntervalSet cont = ParserDiagnostics.getExpectedContinuationTokens(nvae);
		assertNotNull(cont);

		// detectMissingSeparator with sep.label == Token.EOF (L778)
		assertEquals(Token.INVALID_TYPE, ParserDiagnostics.detectMissingSeparator(p, loop));

		// 2. ErrorMessageContext L279 (vocab == null), L321 (names[index] == null), L379 (unpaired high surrogate at end of string)
		ErrorMessageContext emc = new ErrorMessageContext(
			p, 1, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH,
			1, 1, IntervalSet.of(1), null, new CommonToken(1, "a"));
		assertEquals("1", emc.formatExpected()); // vocab == null -> L279!
		assertEquals("", emc.formatRule()); // names[1] == null -> L321!
		// Unpaired high surrogate at final index (i + 1 == len -> L379!)
		String san = ErrorMessageContext.sanitize("abc\uD83D", 16);
		assertTrue(san.contains("\\uD83D") || san.contains("\\ud83d"));
	}

	@Test
	public void testSlidingWindowReserveSlotEvictsAndFailsBeforeNextToken() {
		final int[] nextTokenCalls = { 0 };
		TokenSource countingSource = new TokenSource() {
			@Override
			public Token nextToken() {
				int id = nextTokenCalls[0]++;
				CommonToken tok = new CommonToken(1, "t" + id);
				tok.setTokenIndex(id);
				return tok;
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "cnt"; }
			@Override public void setTokenFactory(TokenFactory factory) { }
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		SlidingWindowTokenStream sw = new SlidingWindowTokenStream(countingSource);
		sw.setMaxBufferedTokens(256);
		int pin = sw.mark();
		// Fill exactly 256 tokens (pinned so none can be evicted)
		assertEquals(1, sw.LA(256));
		assertEquals(256, nextTokenCalls[0]);
		// 257th token MUST fail in reserveSlot() BEFORE calling tokenSource.nextToken()!
		try {
			sw.LA(257);
			fail("Expected IllegalStateException when pinned window hits maxBufferedTokens");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("maxBufferedTokens"));
		}
		assertEquals("reserveSlot() must throw strictly before invoking nextToken()", 256, nextTokenCalls[0]);

		// Advance cursor across full page and release pin: reserveSlot() now evicts page 0 before fetching!
		for (int i = 0; i < 256; i++) {
			sw.consume();
		}
		sw.release(pin);
		assertEquals(1, sw.LA(1));
		assertEquals(257, nextTokenCalls[0]);
		assertEquals(256, sw.getBaseIndex());

		// Also exercise reserveSlotSlow succeeding after evictIfReady() frees a full page!
		SlidingWindowTokenStream sw2 = new SlidingWindowTokenStream(countingSource);
		sw2.setMaxBufferedTokens(256);
		assertEquals(1, sw2.LA(256));
		sw2.currentIndex = 256;
		sw2.reserveSlot();
		assertEquals(256, sw2.getBaseIndex());
	}
}
