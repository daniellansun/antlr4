/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.misc.Utils;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.newInterpreter;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated wave edge-case tests for {@link CodePointBuffer},
 * {@link CodePointCharStream}, {@link UnbufferedCharStream},
 * {@link CodePointLexerRunner}, {@link TokenList} / {@link TokenListSupport},
 * {@link TokenStreamCursor}, {@link CommonTokenStream}, and {@link BufferedTokenStream}.
 */
public class TestStreamAndLexerWaveEdges {

	private static TestLexer quiet(TestLexer lex) {
		lex.removeErrorListeners();
		return lex;
	}

	private static List<Token> drainTokens(Lexer lex) {
		List<Token> out = new ArrayList<Token>();
		for (Token t = lex.nextToken(); t.getType() != Token.EOF; t = lex.nextToken()) {
			out.add(t);
		}
		return out;
	}

	private static List<String> drainTexts(Lexer lex) {
		List<String> out = new ArrayList<String>();
		for (Token t : drainTokens(lex)) {
			out.add(t.getText());
		}
		return out;
	}

	@Test
	public void testCodePointBufferUpgradesLeadingMaskAndUnbufferedCharset() throws Exception {
		// 1. 256-char split surrogate + read-only CharBuffer BYTE->CHAR/BYTE->INT/CHAR->INT upgrades
		String split = Utils.sequence(255, "a") + "\uD83D\uDE00tail\u00E9\u4E2D";
		CodePointBuffer.Builder b = CodePointBuffer.builder(16);
		b.append(CharBuffer.wrap(split.toCharArray()));
		CodePointCharStream cs = CodePointCharStream.fromBuffer(b.build(), "chunk-test");
		assertEquals(split, cs.getText(Interval.of(0, cs.size() - 1)));
		assertEquals(0x1F600, cs.LA(256));

		String pad300 = Utils.sequence(300, "x");
		String pad280 = Utils.sequence(280, "y");
		String[] multiChunk = {
			pad300 + "\u4E2D" + pad280,
			pad300 + "\uD83D\uDE00" + pad280,
			"\u4E2D" + Utils.sequence(300, "\u4E00") + "\uD83D\uDE80" + Utils.sequence(280, "\u4E01")
		};
		for (String sample : multiChunk) {
			CodePointBuffer.Builder ro = CodePointBuffer.builder(16);
			ro.append(CharBuffer.wrap((CharSequence) sample));
			assertEquals(sample, CodePointCharStream.fromBuffer(ro.build()).toString());
		}
		CodePointBuffer.Builder bStr = CodePointBuffer.builder(16);
		bStr.append(multiChunk[1]);
		assertEquals(multiChunk[1], CodePointCharStream.fromBuffer(bStr.build()).toString());

		// 2. CharStreams & fromStringJdk8Scan length remainders + surrogates
		assertEquals(IntStream.EOF, CharStreams.fromString("").LA(1));
		assertEquals('\u4E2D', CharStreams.fromString("abc\u4E2Ddef").LA(4));
		assertEquals(0x1F600, CharStreams.fromString("x\uD83D\uDE00y").LA(2));
		assertEquals("from-reader", CharStreams.fromReader(new StringReader("from-reader")).toString());
		assertEquals("from-stream", CharStreams.fromStream(
			new ByteArrayInputStream("from-stream".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8).toString());
		assertEquals(4, CodePointCharStream.fromString("caf\u00e9", "bmp", true).size());
		assertEquals(17, CodePointCharStream.fromString("0123456789abcdef\u00e9", "bmp8", false).size());
		assertEquals(0x1F600, CodePointCharStream.fromString("a\uD83D\uDE00b", "e", true).LA(2));
		assertEquals(0x1F600, CodePointCharStream.fromString("01234567\uD83D\uDE00z", "e8", false).LA(9));
		for (int len : new int[] { 0, 1, 2, 7, 8, 9, 15, 16, 17, 63, 64, 65 }) {
			StringBuilder sb = new StringBuilder(len);
			for (int i = 0; i < len; i++) { sb.append((char) ('a' + (i % 26))); }
			CodePointCharStream j8 = CodePointStringSupport.fromStringJdk8Scan(sb.toString(), "l" + len);
			assertEquals(len, j8.size());
			assertEquals(sb.toString(), j8.getText(0, len - 1));
		}
		assertEquals("abcdefgh\u4E2D\u00E9ijklmnop", CodePointStringSupport.fromStringJdk8Scan("abcdefgh\u4E2D\u00E9ijklmnop", "bmp").toString());
		assertEquals(0x1F600, CodePointStringSupport.fromStringJdk8Scan("01234567\uD83D\uDE0089abcdef", "supp").codePointAt(8));

		// 3. packLeadingMaskResult overflow + scanLeadingMask CRLF/CR-only/crFree parity across String/8-bit/16-bit
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 1 << 28, 0, 0));
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 10, 1 << 14, 0));
		assertEquals(-1L, CodePointCharStream.packLeadingMaskResult('a', 20000, 1, 100));
		long packed = CodePointCharStream.packLeadingMaskResult('x', 12, 2, 9);
		assertEquals('x', (int) (packed >>> 56));
		assertEquals(3, (int) ((packed >>> 42) & 0x3FFFL));
		assertEquals(2, (int) ((packed >>> 28) & 0x3FFFL));
		assertEquals(12, (int) (packed & 0x0FFFFFFFL));

		long wsCrLf = (1L << ' ') | (1L << '\t') | (1L << '\r') | (1L << '\n');
		long wsCrOnly = (1L << ' ') | (1L << '\t') | (1L << '\r');
		String sample = " \r\n\t \nx";
		long rStr = CodePointCharStream.fromString(sample, "str").scanLeadingMask(0, wsCrLf, true);
		assertEquals(rStr, bytesStream(sample).scanLeadingMask(0, wsCrLf, true));
		assertEquals(rStr, chars16Stream(sample + "\u0100").scanLeadingMask(0, wsCrLf, true));
		assertEquals('x', (int) (rStr >>> 56));
		assertEquals(6, (int) (rStr & 0x0FFFFFFFL));

		for (String crCase : new String[] { "\r\nx", "\r x" }) {
			boolean beforeLf = crCase.startsWith("\r\n");
			CodePointCharStream[] trio = {
				CodePointCharStream.fromString(crCase, "s"), bytesStream(crCase), chars16Stream(crCase + "\u0100")
			};
			for (CodePointCharStream t : trio) {
				long r = t.scanLeadingMask(0, wsCrOnly, true);
				assertEquals(beforeLf ? '\n' : 'x', (int) (r >>> 56));
				assertEquals(beforeLf ? 1 : 2, (int) (r & 0x0FFFFFFFL));
				assertEquals(beforeLf ? 0 : 1, (int) ((r >>> 28) & 0x3FFFL));
			}
		}
		long wsSpace = 1L << ' ';
		assertEquals(-1L, CodePointCharStream.fromString(" \r", "spCr").scanLeadingMask(0, wsSpace, false));
		assertTrue(CodePointCharStream.fromString(" \r", "spCr").scanLeadingMask(0, wsSpace, true) >= 0L);
		assertEquals(-1L, CodePointCharStream.fromString("   ", "eof").scanLeadingMask(0, wsSpace, true));

		// 4. UnbufferedCharStream charset ctor + null charset NPE
		byte[] utf8 = "h\u00e9llo".getBytes(StandardCharsets.UTF_8);
		UnbufferedCharStream ucs = new UnbufferedCharStream(new ByteArrayInputStream(utf8), 16, StandardCharsets.UTF_8);
		assertEquals('h', ucs.LA(1));
		ucs.consume();
		assertEquals('\u00e9', ucs.LA(1));
		assertThrows(NullPointerException.class, () -> new UnbufferedCharStream(new ByteArrayInputStream(utf8), 16, null));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testCodePointLexerRunnerMultiWidthSwapsExtendedSkipPredicatesAndFlags() {
		// 1. 8/16/32-bit/String scanning, MORE, SKIP, fallback, and mid-token swaps
		IntervalSet wsCrLf = setOf(' ', '\t', '\r', '\n');
		ATN fullAtn = new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE, new LexerCustomAction(0, 0))
			.plusRange(1, 'a', 'z')
			.plus(2, wsCrLf, 0)
			.atom(3, '#', 1)
			.set(4, setOf(0x00E9, 0x4E2D, 0x1F600))
			.build();

		List<Token> strToks = drainTokens(quiet(new TestLexer(fullAtn, CharStreams.fromString("foo   \nbar\r\nbaz\r#qux!end"))));
		assertEquals(5, strToks.size());
		assertEquals(2, strToks.get(1).getLine());
		assertEquals(3, strToks.get(2).getLine());
		assertEquals("#qux", strToks.get(3).getText());
		assertEquals(4, strToks.get(3).getLine());

		byte[] bytes = { 'a', 'b', 'c', 'd', 'e', ' ', '\n', '\r', '\n', 'c', '\r', '#', 'd', (byte) 0xE9, '!' };
		assertEquals(Arrays.asList("abcde", "c", "#d", "\u00E9"),
			drainTexts(quiet(new TestLexer(fullAtn, CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)))))));
		assertEquals(Arrays.asList("hello", "there", "#ok", "\u4E2D"),
			drainTexts(quiet(new TestLexer(fullAtn, chars16Stream("hello \n\r\n there\r#ok\u4E2D!")))));
		int[] ints = { 'x', 'y', 'z', 'w', ' ', '\n', '\r', '#', 'z', 0x1F600, '!' };
		assertEquals(Arrays.asList("xyzw", "#z", "\uD83D\uDE00"),
			drainTexts(quiet(new TestLexer(fullAtn, CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(ints)))))));

		TestLexer lexFallback = quiet(new TestLexer(fullAtn, CharStreams.fromString("   #abc!xy")));
		lexFallback.getInterpreter().optimize_tail_calls = false;
		lexFallback.setText("preset");
		assertEquals(Arrays.asList("#abc", "xy"), drainTexts(lexFallback));

		final boolean[] swapped = new boolean[2];
		TestLexer swapLex = new TestLexer(fullAtn, CharStreams.fromString("  abc")) {
			@Override public void skip() {
				super.skip();
				if (!swapped[0]) {
					swapped[0] = true;
					_input = CharStreams.fromString("#hi");
					_tokenFactorySourcePair = Tuple.create((TokenSource) this, _input);
				}
			}
			@Override public void more() {
				super.more();
				if (!swapped[1]) {
					swapped[1] = true;
					_input = CharStreams.fromString("ok");
					_tokenFactorySourcePair = Tuple.create((TokenSource) this, _input);
					_tokenStartCharIndex = 0;
				}
			}
		};
		assertEquals(Collections.singletonList("ok"), drainTexts(swapLex));
		assertTrue(swapped[0] && swapped[1]);

		final boolean[] swappedLegacy = new boolean[1];
		TestLexer legacySwap = new TestLexer(fullAtn, CharStreams.fromString("  abc")) {
			@Override public void skip() {
				super.skip();
				if (!swappedLegacy[0]) {
					swappedLegacy[0] = true;
					_input = new ANTLRInputStream("xy");
					_tokenFactorySourcePair = Tuple.create((TokenSource) this, _input);
				}
			}
		};
		assertEquals(Collections.singletonList("xy"), drainTexts(legacySwap));
		assertTrue(swappedLegacy[0]);

		// 2. Extended skip with CRLF, '#' above-space (maySkipExtended), 8/16-bit buffered, trailing SKIP->EOF, hidden keep/discard
		ATN skipAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plusRange(1, 'a', 'z').plusRange(2, '0', '9').atom(3, '(').plus(4, wsCrLf, 0).build();
		String sample = " \r\n\r\n\t(\r42\n  abc\r\n";
		CommonTokenStream tsStr = new CommonTokenStream(newInterpreter(skipAtn, CharStreams.fromString(sample)));
		tsStr.fill();
		CommonTokenStream tsBuf8 = new CommonTokenStream(newInterpreter(skipAtn, bytesStream(sample)));
		tsBuf8.fill();
		assertEquals(4, tsStr.size());
		assertEquals(tsStr.get(2).getLine(), tsBuf8.get(2).getLine());

		LexerInterpreter lexEdge = newInterpreter(skipAtn, CharStreams.fromString(" \r\n\u00e9"));
		lexEdge.removeErrorListeners();
		assertEquals(Token.EOF, lexEdge.nextToken().getType());

		ATN hashAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plusRange(1, 'a', 'z').plusRange(2, '0', '9').atom(3, '(').plus(4, setOf(' ', '#', '\n'), 0).build();
		String hashInput = "## \n( 123 #abc";
		CommonTokenStream tsHash = new CommonTokenStream(newInterpreter(hashAtn, CharStreams.fromString(hashInput)));
		tsHash.fill();
		assertEquals(4, tsHash.size());
		DFAState ds0 = hashAtn.modeToDFA[0].s0.get();
		assertTrue(ds0.maySkipExtended('#', -1) && ds0.maySkipExtended(' ', -1));
		CommonTokenStream tsHash16 = new CommonTokenStream(newInterpreter(hashAtn, chars16Stream(hashInput)));
		tsHash16.fill();
		assertEquals(4, tsHash16.size());

		ATN twoSkip = new AtnBuilder().actions(LexerSkipAction.INSTANCE).plusRange(1, 'a', 'z').plus(2, wsCrLf, 0).build();
		CommonTokenStream trailSkip = new CommonTokenStream(new TestLexer(twoSkip, CharStreams.fromString("foo bar   \r\n  \n")));
		trailSkip.fill();
		assertEquals(3, trailSkip.size());
		assertTrue(trailSkip.fastTokens.packedMode && !trailSkip.fastTokens.hasDeltaChunk(0));

		CommonTokenStream buf8Skip = new CommonTokenStream(new TestLexer(twoSkip, bytesStream("first\r\n  second\rthird\n   ")));
		assertEquals("first", buf8Skip.LT(1).getText());
		buf8Skip.consume();
		assertEquals(2, buf8Skip.LT(1).getLine());
		buf8Skip.consume();
		assertEquals(3, buf8Skip.LT(1).getLine());
		buf8Skip.consume();
		assertEquals(Token.EOF, buf8Skip.LA(1));

		ATN twoHid = new AtnBuilder().actions(new LexerChannelAction(Lexer.HIDDEN)).plusRange(1, 'a', 'z').plus(2, wsCrLf, 0).build();
		CommonTokenStream hKeep = new CommonTokenStream(new TestLexer(twoHid, CharStreams.fromString("one \r\n two \n three  ")));
		assertEquals("one", hKeep.LT(1).getText());
		hKeep.consume();
		assertEquals(2, hKeep.LT(1).getLine());
		hKeep.consume();
		assertEquals(3, hKeep.LT(1).getLine());
		hKeep.consume();
		assertEquals(Token.EOF, hKeep.LA(1));
		assertTrue(hKeep.size() > 4);

		CommonTokenStream hDisc = new CommonTokenStream(new TestLexer(twoHid, CharStreams.fromString("one \r\n two \r three\n")));
		hDisc.setDiscardOffChannelTokens(true);
		hDisc.fill();
		assertEquals(4, hDisc.size());

		CommonTokenStream hBufDisc = new CommonTokenStream(new TestLexer(twoHid, bytesStream("aa \r\n bb \n ")));
		hBufDisc.setDiscardOffChannelTokens(true);
		assertEquals("aa", hBufDisc.LT(1).getText());
		hBufDisc.consume();
		assertEquals(2, hBufDisc.LT(1).getLine());
		hBufDisc.consume();
		assertEquals(Token.EOF, hBufDisc.LA(1));

		// 3. Leading semantic predicate observes current token start line/col
		ATN predAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState pMode = addState(predAtn, new TokensStartState(), -1);
		RuleStartState pr0 = addState(predAtn, new RuleStartState(), 0);
		RuleStopState pe0 = addState(predAtn, new RuleStopState(), 0);
		pr0.stopState = pe0;
		RuleStartState pr1 = addState(predAtn, new RuleStartState(), 1);
		RuleStopState pe1 = addState(predAtn, new RuleStopState(), 1);
		pr1.stopState = pe1;
		BasicState ptgt = addState(predAtn, new BasicState(), 0);
		pMode.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(pr0));
		pMode.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(pr1));
		pr0.addTransition(new PredicateTransition(ptgt, 0, 0, false));
		ptgt.addTransition(new AtomTransition(pe0, 'a'));
		pr1.addTransition(new SetTransition(pe1, setOf('a', '\n')));
		predAtn.ruleToStartState = new RuleStartState[] { pr0, pr1 };
		predAtn.ruleToStopState = new RuleStopState[] { pe0, pe1 };
		predAtn.ruleToTokenType = new int[] { 1, 2 };
		predAtn.lexerActions = new LexerAction[0];
		predAtn.defineDecisionState(pMode);
		predAtn.modeToStartState.add(pMode);
		predAtn.modeToDFA = new DFA[] { new DFA(pMode, 0) };
		final List<Integer> obsCols = new ArrayList<Integer>();
		Lexer predLex = new TestLexer(predAtn, CharStreams.fromString("aa\na")) {
			@Override public boolean sempred(RuleContext ctx, int ri, int pi) {
				obsCols.add(_tokenStartCharPositionInLine);
				return _tokenStartCharPositionInLine == 0;
			}
		};
		List<Token> pToks = drainTokens(predLex);
		assertEquals(Arrays.asList(0, 1, 2, 0), obsCols);
		assertEquals(1, pToks.get(0).getType());
		assertEquals(2, pToks.get(1).getType());
		assertEquals(1, pToks.get(3).getType());

		// 4. Lexer ClassValue fast flags overrides & no-arg Lexer null guards
		TestLexer defLex = new TestLexer(twoSkip, CharStreams.fromString("abc"));
		assertTrue(defLex.isDefaultSkipEligible() && defLex.isDefaultChannelEligible()
			&& defLex.isDefaultPackedSubclass() && defLex.isDirectPackedRuntimeReady() && defLex.isFastHiddenChannelEligible());
		TestLexer customSkip = new TestLexer(twoSkip, CharStreams.fromString("abc")) {
			@Override public void skip() { super.skip(); }
		};
		assertFalse(customSkip.isDefaultSkipEligible());
		TestLexer customCh = new TestLexer(twoSkip, CharStreams.fromString("abc")) {
			@Override public void setChannel(int ch) { super.setChannel(ch); }
		};
		assertFalse(customCh.isDefaultChannelEligible() || customCh.isFastHiddenChannelEligible());
		TestLexer customEmit = new TestLexer(twoSkip, CharStreams.fromString("abc")) {
			@Override public Token emit() { return super.emit(); }
		};
		assertFalse(customEmit.isDefaultPackedSubclass() || customEmit.isDirectPackedTokenEligible());

		Lexer noArg = new Lexer() {
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "Minimal.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.LEXER, 0); }
		};
		assertNull(noArg.getInputStream());
		noArg.setInputStream(CharStreams.fromString("abc"));
		assertEquals("abc", noArg.getInputStream().toString());
		noArg.setInputStream(null);
		assertNull(noArg.getInputStream());
	}

	@Test
	public void testTokenListDemotionStreamingAndStreamWaveEdges() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(
			new ListTokenSource(Collections.<Token>emptyList()), cs);

		// 1. TokenListSupport empty demote, oversized reset, allChunkZeroMaterialized, streaming demotion vs hidden retention
		TokenList tl = new TokenList();
		tl.packedMode = true;
		TokenListSupport.demoteToObjectMode(tl);
		assertFalse(tl.packedMode);
		tl.packedMode = true;
		tl.packedMetaA = new long[TokenList.MAX_REUSABLE_PACKED_DIR + 4][];
		tl.packedMetaA[0] = new long[TokenList.PACKED_SIZE];
		tl.packedMetaB = new long[TokenList.MAX_REUSABLE_PACKED_DIR + 4][];
		tl.chunkPackedBase = new int[TokenList.MAX_REUSABLE_PACKED_DIR + 4];
		TokenListSupport.resetPackedState(tl, true);
		assertEquals(TokenList.MAX_REUSABLE_PACKED_DIR, tl.packedMetaA.length);
		assertNull(tl.chunkPackedBase);

		TokenList objThenPacked = new TokenList();
		objThenPacked.add(new CommonToken(1, "obj"));
		objThenPacked.clear();
		objThenPacked.appendPacked(src, 2, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null);
		assertTrue(objThenPacked.packedMode && !objThenPacked.hasDeltaChunk(0));

		TokenList big = new TokenList();
		for (int i = 0; i < (17 * TokenList.CHUNK_SIZE) + 5; i++) {
			if (i == 17 * TokenList.CHUNK_SIZE) { big.add(new CommonToken(9, "mix")); }
			else { big.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 1, 1, 0, null); }
		}
		assertTrue(big.hasDeltaChunk(17) && !big.hasDeltaChunk(0));
		big.clear();

		assertFalse(TokenListSupport.allChunkZeroMaterialized(null, 1));
		Token[][] dir = new Token[4][];
		assertFalse(TokenListSupport.allChunkZeroMaterialized(dir, 1));
		dir[0] = new Token[TokenList.CHUNK_SIZE];
		assertFalse(TokenListSupport.allChunkZeroMaterialized(dir, 1));
		dir[0][0] = new CommonToken(1, "a");
		assertTrue(TokenListSupport.allChunkZeroMaterialized(dir, 1));
		assertFalse(TokenListSupport.allChunkZeroMaterialized(dir, 2));

		ATN skipAtn = LexerTestSupport.buildDirectEligibleAtn(true);
		CommonTokenStream fetchOne = new CommonTokenStream(new TestLexer(skipAtn, CharStreams.fromString("alpha beta gamma")));
		assertEquals(1, fetchOne.LA(1));
		assertEquals(1, fetchOne.fetch(1)); // TokenStreamCursor.fetchBatch: forLA=false, n=1, packedMode=true

		CommonTokenStream streamDemote = new CommonTokenStream(new TestLexer(skipAtn, CharStreams.fromString("alpha beta gamma")));
		assertEquals(1, streamDemote.LA(1));
		assertTrue(streamDemote.fastTokens.packedMode);
		assertEquals("alpha", streamDemote.LT(1).getText());
		streamDemote.consume();
		assertFalse(streamDemote.fastTokens.packedMode || streamDemote.fastTokens.hasDeltaChunk(0));
		assertEquals(1, streamDemote.fetch(1)); // TokenStreamCursor.fetchBatch: forLA=false, n=1, packedMode=false

		CommonTokenStream packLtEof = new CommonTokenStream(new TestLexer(skipAtn, CharStreams.fromString("alpha")));
		assertEquals(1, packLtEof.LA(1));
		assertEquals(Token.EOF, packLtEof.LT(5).getType()); // CommonTokenStreamCursor.ltForwardFast packed EOF

		TokenList keepHidden = new TokenList();
		keepHidden.appendPacked(src, 2, Lexer.HIDDEN, 0, 1, 1, 0, null);
		keepHidden.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 2, 6, 1, 2, null);
		assertNotNull(keepHidden.getFast(1));
		CommonToken obj2 = new CommonToken(src, 1, Token.DEFAULT_CHANNEL, 8, 11);
		obj2.index = 2;
		keepHidden.appendFast(obj2);
		assertTrue(keepHidden.packedMode && keepHidden.hasDeltaChunk(0));

		// 2. scanAndGetPackedOnChannel compact/materialized/wide/cross-chunk
		CommonTokenStream scanCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		TokenList sl = scanCts.fastTokens;
		for (int i = 0; i < 255; i++) {
			sl.appendPacked(src, 2, Lexer.HIDDEN, i & 15, i & 15, 1, i & 15, null);
		}
		sl.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 2, 1, 0, null);
		assertNotNull(sl.getFast(254));
		CommonToken mat = new CommonToken(src, 1, Token.DEFAULT_CHANNEL, 3, 4);
		mat.index = 2;
		sl.set(2, mat);
		assertSame(mat, sl.scanAndGetPackedOnChannel(scanCts, 0, sl.size, Token.DEFAULT_CHANNEL));
		assertEquals("abc", sl.scanAndGetPackedOnChannel(scanCts, 3, sl.size, Token.DEFAULT_CHANNEL).getText());
		assertNull(sl.scanAndGetPackedOnChannel(scanCts, 3, 255, Token.DEFAULT_CHANNEL));
		sl.appendPacked(src, 2, Lexer.HIDDEN, 600_000, 600_001, 1, 0, null);
		sl.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 600_002, 600_005, 1, 2, null);
		assertEquals(600_002, sl.scanAndGetPackedOnChannel(scanCts, 256, sl.size, Token.DEFAULT_CHANNEL).getStartIndex());

		// 3. Mid-loop LexerCustomAction setTokenFactory flip + >1024 hidden scan + empty/EOF stream guards
		ATN flipAtn = new AtnBuilder().actions(new LexerCustomAction(0, 0)).atom(1, 'a', 0).atom(2, 'b').build();
		final TokenFactory customFactory = new CommonTokenFactory() {
			@Override
			public CommonToken create(Tuple2<? extends TokenSource, CharStream> s, int type, String text,
					int ch, int start, int stop, int line, int col) {
				CommonToken tok = super.create(s, type, text, ch, start, stop, line, col);
				if (type == 2) { tok.setText("customB"); }
				return tok;
			}
		};
		TestLexer flipLex = new TestLexer(flipAtn, CharStreams.fromString("aab")) {
			private int hits;
			@Override public void action(RuleContext ctx, int ri, int ai) {
				if (++hits == 2) { setTokenFactory(customFactory); }
			}
		};
		CommonTokenStream flipStream = new CommonTokenStream(flipLex);
		assertEquals(1, flipStream.LT(1).getType());
		assertEquals("customB", flipStream.LT(3).getText());
		assertFalse(flipLex.isDirectPackedTokenEligible());

		List<Token> many = new ArrayList<Token>(1060);
		for (int i = 0; i < 1050; i++) {
			CommonToken h = new CommonToken(2, " ");
			h.setChannel(Token.HIDDEN_CHANNEL);
			many.add(h);
		}
		many.add(new CommonToken(1, "id1"));
		many.add(new NonWritableToken(2, Token.HIDDEN_CHANNEL, " ", 1051));
		many.add(new NonWritableToken(3, 0, "nc", 1052));
		many.add(new NonWritableToken(Token.EOF, Token.HIDDEN_CHANNEL, "<EOF>", 1053));
		CommonTokenStream bigCts = new CommonTokenStream(new ListTokenSource(many));
		bigCts.fill();
		assertEquals("id1", bigCts.LT(1).getText());
		bigCts.consume();
		assertEquals("nc", bigCts.LT(1).getText());
		bigCts.consume();
		assertEquals(Token.EOF, bigCts.LA(1));
		bigCts.seek(bigCts.size() + 10);
		bigCts.cachedLT1 = null;
		bigCts.p = bigCts.tokenCount() + 3;
		assertEquals(Token.EOF, bigCts.LT(1).getType());

		CommonTokenStream emptyEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		emptyEof.fetchedEOF = true;
		assertThrows(IllegalStateException.class, () -> emptyEof.nextOnChannel(Integer.MAX_VALUE));
		assertThrows(IllegalStateException.class, () -> emptyEof.nextOnChannel(0));

		BufferedTokenStream btsHidEof = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		CommonToken hid0 = new CommonToken(2, " ");
		hid0.setChannel(Token.HIDDEN_CHANNEL);
		btsHidEof.tokens = new ArrayList<Token>(Collections.<Token>singletonList(hid0));
		btsHidEof.fetchedEOF = true;
		assertEquals(0, btsHidEof.nextTokenOnChannel(0, Token.DEFAULT_CHANNEL));

		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(Token.EOF, "<EOF>"))));
		bts.fill();
		BitSet types = new BitSet();
		types.set(1);
		assertEquals(1, bts.getTokens(0, 1, types).size());
		assertNull(bts.getTokens(1, 0, types));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getTokens(0, -1, types));
		assertThrows(IndexOutOfBoundsException.class, () -> bts.getTokens(5, 1, types));
	}
}
