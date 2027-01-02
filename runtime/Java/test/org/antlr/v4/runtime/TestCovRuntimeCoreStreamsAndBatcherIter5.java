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
import static org.junit.Assert.assertSame;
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

	private static void addStates(ATN atn, int ruleIndex, org.antlr.v4.runtime.atn.ATNState... states) {
		for (org.antlr.v4.runtime.atn.ATNState st : states) {
			st.ruleIndex = ruleIndex;
			atn.addState(st);
		}
	}

	private static RuleStartState addPlusSetRule(ATN lexAtn, TokensStartState m0, int ruleIndex, IntervalSet set) {
		RuleStartState rs = new RuleStartState();
		org.antlr.v4.runtime.atn.PlusBlockStartState blk = new org.antlr.v4.runtime.atn.PlusBlockStartState();
		BasicState mid = new BasicState();
		org.antlr.v4.runtime.atn.BlockEndState end = new org.antlr.v4.runtime.atn.BlockEndState();
		org.antlr.v4.runtime.atn.PlusLoopbackState lb = new org.antlr.v4.runtime.atn.PlusLoopbackState();
		RuleStopState stop = new RuleStopState();
		rs.stopState = stop;
		blk.loopBackState = lb;
		blk.endState = end;
		end.startState = blk;
		addStates(lexAtn, ruleIndex, rs, blk, mid, end, lb, stop);
		lexAtn.defineDecisionState(lb);
		m0.addTransition(new EpsilonTransition(rs));
		rs.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(mid));
		mid.addTransition(new SetTransition(end, set));
		end.addTransition(new EpsilonTransition(lb));
		lb.addTransition(new EpsilonTransition(blk));
		lb.addTransition(new EpsilonTransition(stop));
		return rs;
	}

	private static class StubLexer extends Lexer {
		private final ATN atn;
		private final Vocabulary vocab;
		private final String[] ruleNames;
		private final String grammarFile;

		StubLexer(ATN atn, CharStream cs, Vocabulary vocab, String[] ruleNames, String grammarFile) {
			super(cs);
			this.atn = atn;
			this.vocab = vocab;
			this.ruleNames = ruleNames;
			this.grammarFile = grammarFile;
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override public ATN getATN() { return atn; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return grammarFile; }
	}

	private static Lexer simpleLexer(ATN atn, CharStream cs, Vocabulary vocab,
									 String[] ruleNames, String grammarFile, boolean removeListeners) {
		Lexer lex = new StubLexer(atn, cs, vocab, ruleNames, grammarFile);
		if (removeListeners) {
			lex.removeErrorListeners();
		}
		return lex;
	}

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

		// Rule 0: [\r ]+ -> T_CRWS; Rule 1: [a-z]+ -> T_WORD (proper PlusBlockStartState / PlusLoopbackState -> 0 ATN warnings!)
		IntervalSet crSpace = new IntervalSet();
		crSpace.add('\r');
		crSpace.add(' ');
		RuleStartState r0 = addPlusSetRule(lexAtn, m0, 0, crSpace);
		RuleStopState r0stop = r0.stopState;
		RuleStartState r1 = addPlusSetRule(lexAtn, m0, 1, IntervalSet.of('a', 'z'));
		RuleStopState r1stop = r1.stopState;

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
		RuleStartState r0 = new RuleStartState();
		StarLoopEntryState loop = new StarLoopEntryState();
		BasicState body = new BasicState();
		StarLoopbackState lb = new StarLoopbackState();
		RuleStopState stop0 = new RuleStopState();
		r0.stopState = stop0;
		loop.loopBackState = lb;
		addStates(atn, 0, r0, loop, body, lb, stop0);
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

	@Test
	public void testLexerLinePosEligibilityBatcherLineFreeAndCrSelfLoop() {
		// 1. Lexer.isDefaultLinePosEligible: override getLine / getCharPositionInLine / setCharPositionInLine (Lexer L81-84)
		//    + CodePointTokenBatcher line-free deactivation & eager-line overflow & EOF branches (L174/175/181/198/208/234/414/434/499)
		LexerAtnTestBuilder abB = new LexerAtnTestBuilder();
		abB.literal(1, "a");
		abB.literal(2, " ", org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE);
		final ATN abAtn = abB.build();
		Vocabulary abVocab = new VocabularyImpl(new String[] { null, "'a'", "' '" }, new String[] { null, "A", "WS" });
		String[] abRules = new String[] { "A", "WS" };

		// Subclass overriding getLine() -> !isDefaultLinePosEligible() (Lexer L81)
		Lexer customGetLine = new StubLexer(abAtn, CharStreams.fromString("a a"), abVocab, abRules, "GL.g4") {
			@Override public int getLine() { return super.getLine(); }
		};
		assertFalse(customGetLine.isDefaultLinePosEligible());
		CommonTokenStream ctsGl = new CommonTokenStream(customGetLine);
		ctsGl.fill();
		assertEquals(3, ctsGl.size());

		// Subclass overriding getCharPositionInLine() (Lexer L83) & setCharPositionInLine() (Lexer L84)
		Lexer customGetCol = new StubLexer(abAtn, CharStreams.fromString("a"), abVocab, abRules, "GC.g4") {
			@Override public int getCharPositionInLine() { return super.getCharPositionInLine(); }
		};
		assertFalse(customGetCol.isDefaultLinePosEligible());
		Lexer customSetCol = new StubLexer(abAtn, CharStreams.fromString("a"), abVocab, abRules, "SC.g4") {
			@Override public void setCharPositionInLine(int col) { super.setCharPositionInLine(col); }
		};
		assertFalse(customSetCol.isDefaultLinePosEligible());

		// CodePointTokenBatcher: input.position > 0 on first batch (L198), eager-line col >= 1024 (L208, L414)
		StringBuilder longLine = new StringBuilder(1100);
		for (int i = 0; i < 1050; i++) {
			longLine.append('a');
		}
		CodePointCharStream longCs = CharStreams.fromString(longLine.toString());
		longCs.seek(1);
		CommonTokenStream longCts = new CommonTokenStream(simpleLexer(abAtn, longCs, abVocab, abRules, "LL.g4", false));
		longCts.fill();
		assertEquals(1050, longCts.size());

		// Pure skipped whitespace in line-free mode -> finishFlatScanLineFree totalWritten==0 && stopReason==1 (L434)!
		CommonTokenStream wsOnlyCts = new CommonTokenStream(
			simpleLexer(abAtn, CharStreams.fromString("     "), abVocab, abRules, "WS.g4", false));
		wsOnlyCts.fill();
		assertEquals(1, wsOnlyCts.size()); // EOF only!

		// Line manually mutated before EOF with lineFreeState > 0 -> resolveFlatModeBits & handleBatchNonEmit HIT_EOF (L234, L499)!
		Lexer mutLineLex = simpleLexer(abAtn, CharStreams.fromString("aa"), abVocab, abRules, "ML.g4", false);
		CommonTokenStream mutCts = new CommonTokenStream(mutLineLex);
		mutCts.fastTokens.lineFreeState = 1;
		mutLineLex.setLine(5);
		mutCts.fill();
		assertEquals(3, mutCts.size());
		// Also test lineFreeState > 0 + isLineManuallyMutated == false + !isDefaultLinePosEligible() on HIT_EOF (L499)
		customGetLine.setInputStream(CharStreams.fromString(""));
		CommonTokenStream glEmptyCts = new CommonTokenStream(customGetLine);
		glEmptyCts.fastTokens.lineFreeState = 1;
		glEmptyCts.fill();
		assertEquals(1, glEmptyCts.size());

		// 2. CodePointLexerRunner L340-341: self-loop matching ' ' and '\r' (crLoop=true, lfLoop=false) on " \n" & " \r\n"!
		ATN crNoLfAtn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState m0 = new TokensStartState();
		crNoLfAtn.addState(m0);
		crNoLfAtn.defineDecisionState(m0);
		crNoLfAtn.modeToStartState.add(m0);
		RuleStartState rWs = addPlusSetRule(crNoLfAtn, m0, 0, IntervalSet.of(' ').or(IntervalSet.of('\r')));
		RuleStopState rWsStop = rWs.stopState;
		RuleStartState rNl = new RuleStartState();
		RuleStopState rNlStop = new RuleStopState();
		rNl.stopState = rNlStop;
		addStates(crNoLfAtn, 1, rNl, rNlStop);
		m0.addTransition(new EpsilonTransition(rNl));
		rNl.addTransition(new AtomTransition(rNlStop, '\n'));
		crNoLfAtn.ruleToStartState = new RuleStartState[] { rWs, rNl };
		crNoLfAtn.ruleToStopState = new RuleStopState[] { rWsStop, rNlStop };
		crNoLfAtn.ruleToTokenType = new int[] { 1, 2 };
		crNoLfAtn.clearDFA();

		Lexer crNoLfLex = simpleLexer(crNoLfAtn, CharStreams.fromString(" \r \n \r\n"),
			abVocab, new String[] { "CRWS", "NL" }, "CR.g4", false);
		assertEquals(1, crNoLfLex.nextToken().getType());
		assertEquals(2, crNoLfLex.nextToken().getType());
		assertEquals(1, crNoLfLex.nextToken().getType());
		assertEquals(2, crNoLfLex.nextToken().getType());
		assertEquals(Token.EOF, crNoLfLex.nextToken().getType());
	}

	@Test
	public void testTokenStreamCursorAndBufferedTokenStreamFallbackBranches() {
		// TokenStreamCursor (L303, L312, L316, L321, L393, L395) & BufferedTokenStream (L398, L633, L647, L904):
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(Token.EOF, "<EOF>")
		)));
		bts.fill();
		// L303: k < 0 with idx >= list.size -> s.p = 99, k = -1 -> idx = 98 >= size -> list.get(98) throws IOOBE!
		bts.p = 99;
		try {
			TokenStreamCursor.laSlow(bts, -1);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(99, bts.p);
		}
		// L316 & L395: s.p = -2, k = 1 -> target = -2 < 0
		bts.p = -2;
		try {
			TokenStreamCursor.laSlow(bts, 1);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(-2, bts.p);
		}
		try {
			TokenStreamCursor.ltSlowBuffered(bts, 1);
			fail("expected AssertionError or IndexOutOfBoundsException");
		}
		catch (AssertionError expected) {
			assertTrue(BufferedTokenStream.class.desiredAssertionStatus());
		}
		catch (IndexOutOfBoundsException expected) {
			assertFalse(BufferedTokenStream.class.desiredAssertionStatus());
		}
		// L398: LB(1) with p >= tokenCount() -> tokens.get(idx) throws IOOBE!
		bts.p = 99;
		try {
			bts.LB(1);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(99, bts.p);
		}
		// L633: nextTokenOnChannel(-1, 0) -> sync(-1) assert under -ea or tokens.get(-1) under -da!
		try {
			bts.nextTokenOnChannel(-1, 0);
			fail("expected AssertionError or IndexOutOfBoundsException");
		}
		catch (AssertionError expected) {
			assertTrue(BufferedTokenStream.class.desiredAssertionStatus());
		}
		catch (IndexOutOfBoundsException expected) {
			assertFalse(BufferedTokenStream.class.desiredAssertionStatus());
		}
		// L312, L321, L393: empty BufferedTokenStream with fetchedEOF=true (sz == 0)
		BufferedTokenStream emptyBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyBts.p = 0;
		emptyBts.fetchedEOF = true;
		try {
			TokenStreamCursor.laSlow(emptyBts, Integer.MAX_VALUE);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertTrue(emptyBts.fetchedEOF);
		}
		try {
			TokenStreamCursor.laSlow(emptyBts, 5);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertTrue(emptyBts.fetchedEOF);
		}
		try {
			TokenStreamCursor.ltSlowBuffered(emptyBts, 5);
			fail("expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			assertTrue(emptyBts.fetchedEOF);
		}
		// L904: BufferedTokenStream.getText with packed mode + non-CodePointCharStream (ANTLRInputStream)
		@SuppressWarnings("deprecation")
		ANTLRInputStream legacyCs = new ANTLRInputStream("ab");
		BufferedTokenStream legPackedBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		legPackedBts.fastTokens.appendPacked(Tuple.<TokenSource, CharStream>create(null, legacyCs), 1, 0, 0, 1, 1, 0, null);
		legPackedBts.fastTokens.appendPacked(Tuple.<TokenSource, CharStream>create(null, legacyCs), Token.EOF, 0, 2, 1, 1, 2, null);
		legPackedBts.fetchedEOF = true;
		legPackedBts.p = 0;
		assertEquals("ab", legPackedBts.getText(Interval.of(0, 0)));

		final CommonToken dummyTok = new CommonToken(1, "d");
		final CommonToken hidTok = new CommonToken(2, " ");
		hidTok.setChannel(Token.HIDDEN_CHANNEL);
		List<Token> safeFallbackList = new java.util.ArrayList<Token>() {
			private static final long serialVersionUID = 1L;
			@Override public Token get(int idx) {
				if (idx == -1) return hidTok; // hidden -> loops to idx=0 in nextTokenOnChannel!
				return (idx >= 0 && idx < size()) ? super.get(idx) : dummyTok;
			}
		};
		BufferedTokenStream safeBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public boolean sync(int i) { return false; }
		};
		safeBts.tokens = safeFallbackList;
		safeBts.fetchedEOF = true;
		safeBts.p = 5;
		assertSame(dummyTok, safeBts.LB(1));
		assertSame(hidTok, TokenStreamCursor.ltSlowBuffered(safeBts, 1));
		safeBts.p = -2;
		safeFallbackList.add(dummyTok);
		assertSame(dummyTok, TokenStreamCursor.ltSlowBuffered(safeBts, 1));
		safeFallbackList.clear();
		assertEquals(0, safeBts.nextTokenOnChannel(-1, 0));
	}

	@Test
	public void testFrontierScannersAndSlidingWindowOffChannelDiscardBranches() {
		// 1. CodePointByteFrontierScanner & CodePointFrontierScanner deep branches:
		//    8-bit Latin-1 stream with skip-any WS (' ', '\t', '\n'), hidden '#' channel, and literal tokens:
		Vocabulary abVocab = new VocabularyImpl(new String[] { null, "'a'", "' '" }, new String[] { null, "A", "WS" });
		ATN skipAtn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState sm0 = new TokensStartState();
		skipAtn.addState(sm0);
		skipAtn.defineDecisionState(sm0);
		skipAtn.modeToStartState.add(sm0);
		RuleStartState sr0 = new RuleStartState();
		RuleStopState ss0 = new RuleStopState();
		sr0.stopState = ss0;
		RuleStartState sr1 = new RuleStartState();
		RuleStopState ss1 = new RuleStopState();
		sr1.stopState = ss1;
		org.antlr.v4.runtime.atn.PlusBlockStartState spb = new org.antlr.v4.runtime.atn.PlusBlockStartState();
		BasicState sbody = new BasicState();
		org.antlr.v4.runtime.atn.BlockEndState send = new org.antlr.v4.runtime.atn.BlockEndState();
		org.antlr.v4.runtime.atn.PlusLoopbackState splb = new org.antlr.v4.runtime.atn.PlusLoopbackState();
		org.antlr.v4.runtime.atn.LoopEndState slend = new org.antlr.v4.runtime.atn.LoopEndState();
		BasicState sact = new BasicState();
		spb.endState = send;
		send.startState = spb;
		spb.loopBackState = splb;
		slend.loopBackState = splb;
		RuleStartState sr2 = new RuleStartState();
		BasicState s2a = new BasicState();
		RuleStopState ss2 = new RuleStopState();
		sr2.stopState = ss2;
		RuleStartState sr3 = new RuleStartState();
		RuleStopState ss3 = new RuleStopState();
		sr3.stopState = ss3;
		addStates(skipAtn, 0, sr0, ss0);
		addStates(skipAtn, 1, sr1, spb, sbody, send, splb, slend, sact, ss1);
		addStates(skipAtn, 2, sr2, s2a, ss2);
		addStates(skipAtn, 3, sr3, ss3);
		skipAtn.defineDecisionState(splb);
		sm0.addTransition(new EpsilonTransition(sr0));
		sm0.addTransition(new EpsilonTransition(sr1));
		sm0.addTransition(new EpsilonTransition(sr2));
		sm0.addTransition(new EpsilonTransition(sr3));
		sr0.addTransition(new AtomTransition(ss0, 'a'));
		sr1.addTransition(new EpsilonTransition(spb));
		spb.addTransition(new EpsilonTransition(sbody));
		sbody.addTransition(new SetTransition(send, IntervalSet.of(' ').or(IntervalSet.of('\t')).or(IntervalSet.of('\n'))));
		send.addTransition(new EpsilonTransition(splb));
		splb.addTransition(new EpsilonTransition(spb));
		splb.addTransition(new EpsilonTransition(slend));
		slend.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(ss1, 1, 0, false));
		sr2.addTransition(new AtomTransition(s2a, '#'));
		s2a.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(ss2, 2, 1, false));
		sr3.addTransition(new AtomTransition(ss3, '\r'));
		skipAtn.ruleToStartState = new RuleStartState[] { sr0, sr1, sr2, sr3 };
		skipAtn.ruleToStopState = new RuleStopState[] { ss0, ss1, ss2, ss3 };
		skipAtn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		skipAtn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE,
			new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL)
		};
		skipAtn.clearDFA();

		byte[] latin1 = new byte[] { 'a', ' ', 'a', ' ', '\t', '\n', 'a', ' ', '#', 'a', '\r', ' ', (byte) 0xE9, ' ' };
		CodePointCharStream byteCs = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)));
		Lexer byteLex = simpleLexer(skipAtn, byteCs, abVocab, new String[] { "A", "WS", "H", "CR" }, "B.g4", true);
		List<Integer> warmTypes = new java.util.ArrayList<Integer>();
		for (Token wt = byteLex.nextToken(); wt.getType() != Token.EOF; wt = byteLex.nextToken()) {
			warmTypes.add(wt.getType());
		}
		assertEquals(Arrays.asList(1, 1, 1, 3, 1, 4), warmTypes);

		CodePointCharStream.CodePoint8BitCharStream b8 = (CodePointCharStream.CodePoint8BitCharStream)
			CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)));
		byteLex.setInputStream(b8);
		org.antlr.v4.runtime.dfa.DFAState ds0 = skipAtn.modeToDFA[0].s0.get();
		int byteFastHits = 0;
		List<Integer> byteTypes = new java.util.ArrayList<Integer>();
		while (b8.position < b8.size) {
			Token t = CodePointByteFrontierScanner.scanAsciiBytesToken(byteLex, b8, ds0, Token.DEFAULT_CHANNEL, true);
			if (t != null) {
				byteFastHits++;
				if (t.getType() != Token.EOF) {
					byteTypes.add(t.getType());
				}
			}
			else {
				Token fb = byteLex.nextToken();
				if (fb.getType() != Token.EOF) {
					byteTypes.add(fb.getType());
				}
			}
		}
		assertEquals(b8.size, b8.position);
		assertTrue("expected warm byte frontier scanner fast hits", byteFastHits >= 4);
		assertEquals(Arrays.asList(1, 1, 1, 1, 4), byteTypes);

		CodePointCharStream.CodePointStringCharStream strCs = (CodePointCharStream.CodePointStringCharStream)
			CharStreams.fromString("a a \t\na #a\r \u00E9 ");
		byteLex.setInputStream(strCs);
		int strFastHits = 0;
		List<Integer> strTypes = new java.util.ArrayList<Integer>();
		while (strCs.position < strCs.size) {
			Token t = CodePointFrontierScanner.scanAsciiToken(byteLex, strCs, ds0, Token.DEFAULT_CHANNEL, true);
			if (t != null) {
				strFastHits++;
				if (t.getType() != Token.EOF) {
					strTypes.add(t.getType());
				}
			}
			else {
				Token fb = byteLex.nextToken();
				if (fb.getType() != Token.EOF) {
					strTypes.add(fb.getType());
				}
			}
		}
		assertEquals(strCs.size, strCs.position);
		assertTrue("expected warm string frontier scanner fast hits", strFastHits >= 4);
		assertEquals(Arrays.asList(1, 1, 1, 1, 4), strTypes);

		// 2. SlidingWindowTokenStream L318 & SlidingWindowTokenSupport L79/L84
		LexerAtnTestBuilder hidB = new LexerAtnTestBuilder();
		hidB.literal(1, "a");
		hidB.literal(2, " ", new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL));
		final ATN hidAtn = hidB.build();
		Lexer hidLex = simpleLexer(hidAtn, CharStreams.fromString("a a"), abVocab, new String[] { "A", "WS" }, "H.g4", false);
		SlidingWindowTokenStream swHid = new SlidingWindowTokenStream(hidLex, Token.DEFAULT_CHANNEL, true);
		assertEquals(1, swHid.LA(1));
		assertEquals(1, swHid.LA(2));
		assertEquals(Token.EOF, swHid.LA(3));
		assertEquals(Token.EOF, swHid.LA(10));
	}
}
