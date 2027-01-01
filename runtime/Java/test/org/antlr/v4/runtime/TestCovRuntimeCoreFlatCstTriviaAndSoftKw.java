/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * High-signal behavioral coverage tests for {@link FlatCstTriviaBridge} and
 * {@link SoftKeywordSupport}.
 */
public class TestCovRuntimeCoreFlatCstTriviaAndSoftKw {

	private static Lexer makeSimpleLexer(CharStream input, final ATN atn) {
		return new Lexer(input) {
			{
				setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(this, atn));
				removeErrorListeners();
			}
			@Override public String[] getRuleNames() { return new String[] { "R0" }; }
			@Override public String getGrammarFileName() { return "Simple.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static ATN makeMinimalLexerAtn(LexerAction[] actions, boolean withPredicate) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState ts = new TokensStartState();
		ts.stateNumber = 0;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		RuleStartState rs = new RuleStartState();
		rs.stateNumber = 1;
		rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState();
		rstop.stateNumber = 2;
		rstop.ruleIndex = 0;
		rs.stopState = rstop;
		atn.addState(rs);
		atn.addState(rstop);
		if (withPredicate) {
			BasicState mid = new BasicState();
			mid.stateNumber = 3;
			atn.addState(mid);
			rs.addTransition(new PredicateTransition(mid, 0, 0, false));
		}
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { rstop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.modeToDFA = new DFA[] { new DFA(ts) };
		atn.lexerActions = actions;
		return atn;
	}

	private static CommonTokenStream makePackedStream(TokenSource src, CharStream cs, boolean lineFree, boolean wide) {
		CommonTokenStream cts = new CommonTokenStream(src);
		TokenList list = cts.fastTokens;
		list.packedMode = true;
		list.packedSource = Tuple.create((TokenSource) null, cs);
		list.packedMetaA = new long[1][];
		list.packedMetaB = new long[1][];
		long[] pageA = new long[TokenList.PACKED_SIZE];
		if (wide) {
			long[] pageB = new long[TokenList.PACKED_SIZE];
			// Wide layout: pageA = (start<<32) | ((type+1)<<16) | ch, pageB = (stop<<32) | (line<<12) | col
			pageA[0] = (0L << 32) | ((1L + 1L) << 16) | 0L;
			pageB[0] = (2L << 32) | (1L << 12) | 0L;
			pageA[1] = (3L << 32) | ((2L + 1L) << 16) | 1L;
			pageB[1] = (5L << 32) | (1L << 12) | 3L;
			pageA[2] = (6L << 32) | (0L << 16) | 0L;
			pageB[2] = (5L << 32) | (2L << 12) | 0L;
			list.packedMetaA[0] = pageA;
			list.packedMetaB[0] = pageB;
		}
		else if (lineFree) {
			// Line-free compact records have bit 63 set: start in bits 36..62, (type+1) in 26..35, ch in 24..25, len in 0..23
			pageA[0] = Long.MIN_VALUE | (0L << 36) | (2L << 26) | (0L << 24) | 3L;
			pageA[1] = Long.MIN_VALUE | (3L << 36) | (3L << 26) | (1L << 24) | 3L;
			pageA[2] = Long.MIN_VALUE | (6L << 36) | (0L << 26) | (0L << 24) | 0L;
			list.packedMetaA[0] = pageA;
			list.packedMetaB[0] = null;
		}
		else {
			// Standard compact records (sign bit 0): start<<44 | len<<36 | (type+1)<<26 | ch<<24 | line<<10 | col
			pageA[0] = (0L << 44) | (3L << 36) | (2L << 26) | (0L << 24) | (1L << 10) | 0L;
			pageA[1] = (3L << 44) | (3L << 36) | (3L << 26) | (1L << 24) | (1L << 10) | 3L;
			pageA[2] = (6L << 44) | (0L << 36) | (0L << 26) | (0L << 24) | (2L << 10) | 0L;
			list.packedMetaA[0] = pageA;
			list.packedMetaB[0] = null;
		}
		list.packedSize = 3;
		list.size = 3;
		list.chunkPackedBase = new int[] { 0 };
		cts.fetchedEOF = true;
		return cts;
	}

	@Test
	public void testFlatCstTriviaBridgePackedCompactLineFreeWideAndFallback() {
		CodePointCharStream cs = CharStreams.fromString("abc\r\n ");
		CommonToken t0 = new CommonToken(Tuple.create((TokenSource) null, cs), 1, 0, 0, 2);
		CommonToken t1 = new CommonToken(Tuple.create((TokenSource) null, cs), 2, 1, 3, 5);
		CommonToken tEof = new CommonToken(Tuple.create((TokenSource) null, cs), Token.EOF, 0, 6, 5);
		ListTokenSource lts = new ListTokenSource(Arrays.<Token>asList(t0, t1, tEof));

		// Test compact eager, compact line-free, and wide packed TokenList paths
		for (int mode = 0; mode < 3; mode++) {
			CommonTokenStream cts = makePackedStream(lts, cs, mode == 1, mode == 2);
			TokenList list = cts.fastTokens;

			assertFalse(FlatCstTriviaBridge.isDiscardOffChannelTokens(cts));
			assertEquals(Token.DEFAULT_CHANNEL, FlatCstTriviaBridge.activeChannel(cts));
			assertEquals(3, FlatCstTriviaBridge.rawTokenCount(cts));
			assertEquals(0, FlatCstTriviaBridge.tokenChannelAt(cts, 0));
			assertEquals(1, FlatCstTriviaBridge.tokenChannelAt(cts, 1));
			assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(cts, 0));
			assertEquals(2, FlatCstTriviaBridge.tokenStopCharIndex(cts, 0));
			assertEquals(3, FlatCstTriviaBridge.tokenStartCharIndex(cts, 1));
			assertEquals(5, FlatCstTriviaBridge.tokenStopCharIndex(cts, 1));
			assertFalse(FlatCstTriviaBridge.tokenContainsNewline(cts, 0));
			assertTrue(FlatCstTriviaBridge.tokenContainsNewline(cts, 1));
			assertFalse(FlatCstTriviaBridge.tokenContainsNewline(cts, 2)); // stop < start

			int[] meta = new int[4];
			FlatCstTriviaBridge.readTokenMeta4(cts, 1, meta);
			assertEquals(2, meta[0]);
			assertEquals(1, meta[1]);
			assertEquals(3, meta[2]);
			assertEquals(5, meta[3]);

			final List<String> visited = new ArrayList<String>();
			FlatCstTriviaIndex.TriviaVisitor v = new FlatCstTriviaIndex.TriviaVisitor() {
				@Override
				public void visit(int idx, int type, int ch, int s, int e) {
					visited.add(idx + ":" + type + ":" + ch + ":" + s + ".." + e);
				}
			};
			// Negative lo clamped to 0, empty range no-op
			FlatCstTriviaBridge.visitTriviaRange(cts, 2, 2, v);
			assertTrue(visited.isEmpty());
			FlatCstTriviaBridge.visitTriviaRange(cts, -3, 2, v);
			assertEquals(Arrays.asList("0:1:0:0..2", "1:2:1:3..5"), visited);

			// Materialize token 0 to hit getExistingObject != null branch
			Token mat = list.get(0);
			assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(cts, 0));
			assertEquals(2, FlatCstTriviaBridge.tokenStopCharIndex(cts, 0));
			assertFalse(FlatCstTriviaBridge.tokenContainsNewline(cts, 0));
			assertNotNull(mat);
		}

		// BufferedTokenStream (non-CommonTokenStream) fallback paths
		BufferedTokenStream bts = new BufferedTokenStream(lts);
		assertFalse(FlatCstTriviaBridge.isDiscardOffChannelTokens(bts));
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, FlatCstTriviaBridge.activeChannel(bts));
		assertEquals(3, FlatCstTriviaBridge.rawTokenCount(bts));
		assertEquals(1, FlatCstTriviaBridge.tokenChannelAt(bts, 1));
		assertEquals(3, FlatCstTriviaBridge.tokenStartCharIndex(bts, 1));
		assertEquals(5, FlatCstTriviaBridge.tokenStopCharIndex(bts, 1));
		assertTrue(FlatCstTriviaBridge.tokenContainsNewline(bts, 1));

		int[] metaBts = new int[4];
		FlatCstTriviaBridge.readTokenMeta4(bts, 0, metaBts);
		assertEquals(1, metaBts[0]);
		assertEquals(0, metaBts[1]);
		assertEquals(0, metaBts[2]);
		assertEquals(2, metaBts[3]);

		final List<Integer> btsVisited = new ArrayList<Integer>();
		FlatCstTriviaBridge.visitTriviaRange(bts, 0, 2, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override
			public void visit(int idx, int type, int ch, int s, int e) {
				btsVisited.add(idx);
			}
		});
		assertEquals(Arrays.asList(0, 1), btsVisited);

		// getExplicitTokenText across null, EOF, CommonToken (null & non-null text), custom Token
		assertNull(FlatCstTriviaBridge.getExplicitTokenText(null));
		assertNull(FlatCstTriviaBridge.getExplicitTokenText(tEof));
		assertNull(FlatCstTriviaBridge.getExplicitTokenText(t0));
		CommonToken withText = new CommonToken(1, "explicit");
		assertEquals("explicit", FlatCstTriviaBridge.getExplicitTokenText(withText));
		Token customTok = new Token() {
			@Override public String getText() { return "custom"; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 5; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		assertEquals("custom", FlatCstTriviaBridge.getExplicitTokenText(customTok));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testFlatCstTriviaBridgeNewlinesLosslessSpineLineIndexAndPurity() {
		// All 4 CodePointCharStream storage tiers + ANTLRInputStream + edge bounds
		CodePointCharStream csStr = CharStreams.fromString("ab\ncd\ref");
		CodePointCharStream cs8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap("ab\ncd\ref".getBytes(StandardCharsets.ISO_8859_1))));
		CodePointCharStream cs16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap("ab\ncd\ref".toCharArray())));
		int[] cps = { 'a', 'b', '\n', 'c', 'd', '\r', 'e', 'f' };
		CodePointCharStream cs32 = CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)));
		CharStream csLegacy = new ANTLRInputStream("ab\ncd\ref");

		for (CharStream cs : new CharStream[] { csStr, cs8, cs16, cs32, csLegacy }) {
			assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 0, 1));
			assertTrue(FlatCstTriviaBridge.charRangeContainsNewline(cs, 0, 2));
			assertTrue(FlatCstTriviaBridge.charRangeContainsNewline(cs, 3, 5));
			assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 6, 7));
			assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, -1, 2));
			assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 4, 2));
			assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cs, 0, 99));
		}
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(null, 0, 1));

		// Packed TokenList backed by legacy ANTLRInputStream hits non-CodePointCharStream branch
		CommonTokenStream legacyCts = makePackedStream(new ListTokenSource(Collections.<Token>emptyList()), csLegacy, false, false);
		assertTrue(FlatCstTriviaBridge.tokenContainsNewline(legacyCts, 0)); // "ab\n"

		// isLosslessSource branches
		ListTokenSource nonLexer = new ListTokenSource(Collections.<Token>emptyList());
		assertFalse(FlatCstTriviaBridge.isLosslessSource(new CommonTokenStream(nonLexer), 0));

		ATN cleanAtn = makeMinimalLexerAtn(null, false);
		Lexer cleanLex = makeSimpleLexer(CharStreams.fromString("abcd"), cleanAtn);
		CommonTokenStream discardCts = new CommonTokenStream(cleanLex);
		discardCts.setDiscardOffChannelTokens(true);
		assertFalse(FlatCstTriviaBridge.isLosslessSource(discardCts, 0));

		ATN skipAtn = makeMinimalLexerAtn(new LexerAction[] { LexerSkipAction.INSTANCE }, false);
		assertFalse(FlatCstTriviaBridge.isLosslessSource(new CommonTokenStream(makeSimpleLexer(CharStreams.fromString("a"), skipAtn)), 0));
		ATN customActAtn = makeMinimalLexerAtn(new LexerAction[] { new LexerCustomAction(0, 0) }, false);
		assertFalse(FlatCstTriviaBridge.isLosslessSource(new CommonTokenStream(makeSimpleLexer(CharStreams.fromString("a"), customActAtn)), 0));
		assertFalse(FlatCstTriviaBridge.isLosslessSource(new CommonTokenStream(makeSimpleLexer(null, cleanAtn)), 0));

		// Contiguous lossless vs zero-length aligned/misaligned vs gap
		CodePointCharStream abcd = CharStreams.fromString("abcd");
		Lexer lexOk = makeSimpleLexer(abcd, cleanAtn);
		CommonTokenStream ctsOk = new CommonTokenStream(lexOk);
		ctsOk.fetchedEOF = true;
		ctsOk.tokens.add(new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), 1, 0, 0, 1));
		ctsOk.tokens.add(new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), 2, 0, 2, 1)); // zero-len aligned at 2
		ctsOk.tokens.add(new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), 1, 0, 2, 3));
		ctsOk.tokens.add(new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), Token.EOF, 0, 4, 3));
		assertTrue(FlatCstTriviaBridge.isLosslessSource(ctsOk, 4));
		assertEquals(abcd, FlatCstTriviaBridge.getCharStream(ctsOk));

		// Misaligned zero-length token -> not lossless
		ctsOk.tokens.set(1, new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), 2, 0, 1, 0));
		assertFalse(FlatCstTriviaBridge.isLosslessSource(ctsOk, 4));
		// Gap -> not lossless
		ctsOk.tokens.set(1, new CommonToken(Tuple.create((TokenSource) lexOk, (CharStream) abcd), 2, 0, 3, 3));
		assertFalse(FlatCstTriviaBridge.isLosslessSource(ctsOk, 4));

		// LineIndex + virtual thread check
		Object lineIdx = FlatCstTriviaBridge.buildLineIndex(csStr);
		long lc0 = FlatCstTriviaBridge.resolveLineAndCharPosCached(lineIdx, 3);
		long lc1 = FlatCstTriviaBridge.resolveLineAndCharPos(csStr, 3);
		assertEquals(lc0, lc1);
		assertEquals(2, (int) (lc0 >>> 32));
		assertEquals(0, (int) lc0);
		assertFalse(FlatCstTriviaBridge.isCurrentThreadVirtual());
		// Subclass of Thread hits non-Thread.class fast branch cleanly
		final boolean[] subVirt = new boolean[1];
		Thread sub = new Thread() {
			@Override public void run() { subVirt[0] = FlatCstTriviaBridge.isCurrentThreadVirtual(); }
		};
		sub.start();
		try { sub.join(5000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
		assertFalse(subVirt[0]);

		// isLexerIncrementalPure: null, overridden skip(), custom action, predicate, clean pure lexer
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(null));
		Lexer overridden = new Lexer(abcd) {
			{ setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(this, cleanAtn)); }
			@Override public void skip() { super.skip(); }
			@Override public String[] getRuleNames() { return new String[] { "R0" }; }
			@Override public String getGrammarFileName() { return "O.g4"; }
			@Override public ATN getATN() { return cleanAtn; }
		};
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(overridden));
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(makeSimpleLexer(abcd, customActAtn)));
		ATN predAtn = makeMinimalLexerAtn(null, true);
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(makeSimpleLexer(abcd, predAtn)));
		assertTrue(FlatCstTriviaBridge.isLexerIncrementalPure(cleanLex));

		// Resilient spine delimiter attachment & addTerminalChildToSpine
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'('", "')'", "'x'" }, new String[] { null, "LP", "RP", "X" });
		Parser p = new Parser(ctsOk) {
			@Override public String[] getTokenNames() { return new String[] { null, "'('", "')'", "'x'" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 4); }
		};
		p.removeErrorListeners();
		ParserRuleContext spine = new ParserRuleContext();
		FlatCstTriviaBridge.addTerminalChildToSpine(spine, new CommonToken(3, "x"));
		assertEquals(1, spine.getChildCount());
		assertFalse(FlatCstTriviaBridge.isResilientErrorHandler(null));
		assertFalse(FlatCstTriviaBridge.isResilientErrorHandler(p));
		// No-op when not resilient
		FlatCstTriviaBridge.attachDelimiterOpenersToSpine(p, spine, ctsOk, new int[] { (FlatCst.KIND_TERMINAL << 29) }, 0, new int[] { -1 });
		assertEquals(1, spine.getChildCount());

		p.setErrorHandler(new ResilientErrorStrategy());
		assertTrue(FlatCstTriviaBridge.isResilientErrorHandler(p));
		// Build 70 opener/closer terminals to verify 64-terminal cap + non-delimiter skipping
		List<Token> delims = new ArrayList<Token>(72);
		int[] kp = new int[72];
		int[] nextSib = new int[72];
		for (int i = 0; i < 72; i++) {
			int tt = (i == 0) ? 3 : ((i % 2 == 1) ? 1 : 2);
			delims.add(new CommonToken(tt, tt == 1 ? "(" : (tt == 2 ? ")" : "x")));
			kp[i] = (FlatCst.KIND_TERMINAL << 29) | i;
			nextSib[i] = i + 1 < 72 ? i + 1 : FlatCst.NONE;
		}
		CommonTokenStream dCts = new CommonTokenStream(new ListTokenSource(delims));
		dCts.fill();
		ParserRuleContext spine2 = new ParserRuleContext();
		FlatCstTriviaBridge.attachDelimiterOpenersToSpine(p, spine2, dCts, kp, 0, nextSib);
		assertEquals(64, spine2.getChildCount());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testSoftKeywordSupportAllTiersLookaheadAndRecoveryModes() {
		// 1. textEqualsFromStream & textEqualsStreamRange across all CharStream tiers
		CommonToken noStream = new CommonToken(1, "foo");
		assertFalse(SoftKeywordSupport.textEqualsFromStream(noStream, "foo"));
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(null, 0, 1, null));
		assertFalse(SoftKeywordSupport.textEqualsStreamRange(null, 0, 1, "a"));

		CodePointCharStream csStr = CharStreams.fromString("hello");
		CodePointCharStream cs8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap("hello".getBytes(StandardCharsets.ISO_8859_1))));
		CodePointCharStream cs16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap("hello".toCharArray())));
		int[] cpArr = { 'h', 'e', 0x1F600, 'o' };
		CodePointCharStream cs32 = CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cpArr)));

		for (CodePointCharStream cs : new CodePointCharStream[] { csStr, cs8, cs16 }) {
			CommonToken tok = new CommonToken(Tuple.create((TokenSource) null, (CharStream) cs), 1, 0, 0, 4);
			assertTrue(SoftKeywordSupport.textEqualsFromStream(tok, "hello"));
			assertFalse(SoftKeywordSupport.textEqualsFromStream(tok, "hell"));
			assertFalse(SoftKeywordSupport.textEqualsFromStream(tok, "hellx"));
			assertFalse(SoftKeywordSupport.textEqualsStreamRange(cs, 0, 4, null));
			assertTrue(SoftKeywordSupport.textEqualsCodePoint(cs, 5, 5, "<EOF>"));
			assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs, 5, 5, "x"));
			assertTrue(SoftKeywordSupport.textEqualsCodePoint(cs, 2, 1, ""));
			assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs, 2, 1, "a"));
			try {
				SoftKeywordSupport.textEqualsCodePoint(cs, 3, 1, "");
				fail("Expected StringIndexOutOfBoundsException for stop < start - 1");
			}
			catch (StringIndexOutOfBoundsException expected) {
			}
			try {
				SoftKeywordSupport.textEqualsCodePoint(cs, -1, 1, "he");
				fail("Expected IndexOutOfBoundsException for negative start");
			}
			catch (IndexOutOfBoundsException expected) {
			}
		}
		// 32-bit supplementary code point match, length mismatch, char mismatch, extra expected chars
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 3, "he\uD83D\uDE00o"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 3, "he"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 3, "he\uD83D\uDE01o"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 3, "he\uD83D\uDE00ox"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(cs32, 0, 3, "he\uD83D\uDE00"));

		// Custom non-CodePointCharStream returning null text vs non-null text + <EOF>
		CharStream nullTextCs = new ANTLRInputStream("abc") {
			@Override public String getText(Interval interval) { return null; }
		};
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 0, 1, null));
		assertFalse(SoftKeywordSupport.textEqualsStreamRange(nullTextCs, 5, 5, null));
		CharStream legCs = new ANTLRInputStream("abc");
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(legCs, 0, 2, "abc"));
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(legCs, 3, 3, "<EOF>"));

		// tokenTextEquals across null, CommonToken, non-CommonToken
		assertFalse(SoftKeywordSupport.tokenTextEquals(null, "a"));
		assertTrue(SoftKeywordSupport.tokenTextEquals(new CommonToken(1, "async"), "async"));
		Token customNull = new Token() {
			@Override public String getText() { return null; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		assertTrue(SoftKeywordSupport.tokenTextEquals(customNull, null));
		assertFalse(SoftKeywordSupport.tokenTextEquals(customNull, "x"));

		// 2. kw() & matchKw() across all error strategies + lookahead depths
		ATN pAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState prs = new RuleStartState();
		prs.stateNumber = 0;
		RuleStopState prstop = new RuleStopState();
		prstop.stateNumber = 1;
		prs.stopState = prstop;
		pAtn.addState(prs);
		pAtn.addState(prstop);
		pAtn.ruleToStartState = new RuleStartState[] { prs };
		pAtn.ruleToStopState = new RuleStopState[] { prstop };
		pAtn.decisionToState.clear();

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(1, "async"),
			new CommonToken(1, "fn"),
			new CommonToken(2, "x"),
			new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		Parser parser = new Parser(cts) {
			{
				setInterpreter(new ParserATNSimulator(this, pAtn));
				removeErrorListeners();
				_ctx = new ParserRuleContext();
			}
			@Override public String[] getTokenNames() { return new String[] { null, "ID", "OTHER" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public Vocabulary getVocabulary() {
				return new VocabularyImpl(new String[] { null, "ID", "OTHER" }, new String[] { null, "ID", "OTHER" });
			}
			@Override public String getGrammarFileName() { return "Kw.g4"; }
			@Override public ATN getATN() { return pAtn; }
		};

		assertFalse(SoftKeywordSupport.kw(parser, 0, "async"));
		// k == 1 before setup (p == -1), then k == 2, k == 3, k == 5 (past EOF), k == -1
		assertTrue(SoftKeywordSupport.kw(parser, 1, "async"));
		assertTrue(SoftKeywordSupport.kw(parser, 2, "fn"));
		assertFalse(SoftKeywordSupport.kw(parser, 2, "other"));
		assertTrue(SoftKeywordSupport.kw(parser, 5, "<EOF>"));
		assertFalse(SoftKeywordSupport.kw(parser, -1, "async"));
		// Materialize cachedLT1 and verify k == 1 cached path
		assertEquals("async", cts.LT(1).getText());
		assertTrue(SoftKeywordSupport.kw(parser, 1, "async"));
		// Subclassed CommonTokenStream hits non-base fallback
		CommonTokenStream subCts = new CommonTokenStream(new ListTokenSource(toks)) {};
		parser.setInputStream(subCts);
		assertTrue(SoftKeywordSupport.kw(parser, 1, "async"));
		// Null input stream
		parser._input = null;
		assertFalse(SoftKeywordSupport.kw(parser, 1, "async"));

		// matchKw: happy match + error recovery modes
		final List<String> errors = new ArrayList<String>();
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
				errors.add(msg);
			}
		});
		parser.setInputStream(new CommonTokenStream(new ListTokenSource(toks)));
		parser._ctx = new ParserRuleContext();
		Token matched = SoftKeywordSupport.matchKw(parser, 0, 1, "async");
		assertEquals("async", matched.getText());
		assertTrue(errors.isEmpty());

		// Wrong soft-keyword text under DefaultErrorStrategy -> missing synthetic + error node
		Token missDefault = SoftKeywordSupport.matchKw(parser, 0, 1, "await");
		assertEquals("await", missDefault.getText());
		assertEquals(-1, missDefault.getStartIndex());
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("expecting 'await'"));

		// Already in errorRecoveryMode + non-EOF offending -> failsafe consume forward progress
		Token consumed = SoftKeywordSupport.matchKw(parser, 0, 1, "await");
		assertEquals("fn", consumed.getText());

		// Wrong soft-keyword text under BailErrorStrategy -> ParseCancellationException
		parser.setInputStream(new CommonTokenStream(new ListTokenSource(toks)));
		parser._ctx = new ParserRuleContext();
		parser.setErrorHandler(new BailErrorStrategy());
		try {
			SoftKeywordSupport.matchKw(parser, 0, 1, "await");
			fail("Expected ParseCancellationException");
		}
		catch (ParseCancellationException expected) {
			assertNotNull(parser._ctx.exception);
		}

		// Wrong soft-keyword text under ResilientErrorStrategy (default msg + catalog msg)
		errors.clear();
		parser.setInputStream(new CommonTokenStream(new ListTokenSource(toks)));
		parser._ctx = new ParserRuleContext();
		parser.setErrorHandler(new ResilientErrorStrategy());
		Token missRes = SoftKeywordSupport.matchKw(parser, 0, 1, "await");
		assertEquals("await", missRes.getText());
		assertEquals(1, errors.size());

		errors.clear();
		ErrorMessageCatalog cat = new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return ctx.getStateNumber() == 0 ? "custom-soft-kw" : null;
			}
		};
		parser.setInputStream(new CommonTokenStream(new ListTokenSource(toks)));
		parser._ctx = new ParserRuleContext();
		parser.setErrorHandler(new ResilientErrorStrategy(false, null, cat));
		SoftKeywordSupport.matchKw(parser, 0, 1, "await");
		assertEquals(Collections.singletonList("custom-soft-kw"), errors);

		// Custom non-DefaultErrorStrategy ANTLRErrorStrategy -> reportError fallback
		final int[] customCalls = new int[1];
		parser.setInputStream(new CommonTokenStream(new ListTokenSource(toks)));
		parser._ctx = new ParserRuleContext();
		parser.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser r) {}
			@Override public Token recoverInline(Parser r) { return new CommonToken(1, "rec"); }
			@Override public void recover(Parser r, RecognitionException e) {}
			@Override public void sync(Parser r) {}
			@Override public boolean inErrorRecoveryMode(Parser r) { return false; }
			@Override public void reportMatch(Parser r) {}
			@Override public void reportError(Parser r, RecognitionException e) { customCalls[0]++; }
		});
		Token missCustom = SoftKeywordSupport.matchKw(parser, 0, 1, "await");
		assertEquals("await", missCustom.getText());
		assertEquals(1, customCalls[0]);

		// Token type mismatch delegates to _matchRecover()
		Token recTypeMismatch = SoftKeywordSupport.matchKw(parser, 0, 2, "x");
		assertEquals("rec", recTypeMismatch.getText());
	}
}
