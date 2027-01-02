/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.junit.Test;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deep branch and tail-line coverage tests for {@link FlatCstPackedCursor},
 * {@link FlatCstParserSupport}, {@link FlatCstRecoverySupport},
 * {@link FlatCstTriviaBridge}, and {@link SoftKeywordSupport}.
 */
public class TestCovRuntimeCoreFlatCstCursorAndBridgeBranches {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_WS = 3;
	private static final int T_LP = 4;
	private static final int T_RP = 5;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", null, "'('", "')'" },
		new String[] { null, "A", "B", "WS", "LP", "RP" }
	);

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;
		boolean returnNullAtn;

		SimpleLexer(CharStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "A", "B", "WS" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "SimpleLex.g4"; }
		@Override public ATN getATN() { return returnNullAtn ? null : atn; }
	}

	private static final class SimpleParser extends Parser {
		private final ATN atn;
		final List<String> errors = new ArrayList<String>();

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T o, int line, int col, String msg, RecognitionException e) {
					errors.add(msg);
				}
			});
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }

		@Override public String[] getRuleNames() { return new String[] { "r" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "SimpleParse.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class CustomCodePointCharStream extends CodePointCharStream {
		private final String data;

		CustomCodePointCharStream(String data) {
			super(0, data.length(), "custom-cp");
			this.data = data;
		}

		@Override
		public String getText(int start, int stop) {
			int a = Math.max(0, start);
			int b = Math.min(data.length() - 1, stop);
			return b < a ? "" : data.substring(a, b + 1);
		}

		@Override
		int codePointAt(int index) {
			return data.charAt(index);
		}

		@Override
		boolean matchesExact(int start, String expected) {
			return start >= 0 && start + expected.length() <= size && data.startsWith(expected, start);
		}

		@Override
		long hashBmpSlice(int start, int stop) {
			int h = 0;
			for (int i = start; i <= stop; i++) {
				h = 31 * h + data.charAt(i);
			}
			return h & 0xFFFFFFFFL;
		}

		@Override
		int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
			return pos;
		}

		@Override
		public int LA(int i) {
			if (i == 0) {
				return 0;
			}
			int idx = i > 0 ? position + i - 1 : position + i;
			return (idx < 0 || idx >= size) ? EOF : data.charAt(idx);
		}

		@Override
		Object getInternalStorage() {
			return data;
		}
	}

	private static ATN buildSimpleLexerAtn(boolean includeChannelAction, boolean includeNullState) {
		ATN atn = new ATN(ATNType.LEXER, 5);
		atn.ruleToTokenType = new int[] { T_A, T_B, T_WS };
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];
		if (includeChannelAction) {
			atn.lexerActions = new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) };
		}
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);

		int[] chars = { 'a', 'b', ' ' };
		for (int i = 0; i < 3; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState re = new RuleStopState();
			re.ruleIndex = i;
			rs.stopState = re;
			atn.addState(rs);
			atn.addState(re);
			if (i == 2 && includeChannelAction) {
				BasicState mid = new BasicState();
				mid.ruleIndex = i;
				atn.addState(mid);
				rs.addTransition(new AtomTransition(mid, chars[i]));
				mid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(re, i, 0, false));
			}
			else {
				rs.addTransition(new AtomTransition(re, chars[i]));
			}
			m0.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = re;
		}
		if (includeNullState) {
			atn.states.add(null);
		}
		atn.clearDFA();
		return atn;
	}

	private static ATN buildSimpleParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		r0.stopState = stop0;
		BasicState sA = new BasicState();
		sA.ruleIndex = 0;
		atn.addState(r0);
		atn.addState(sA);
		atn.addState(stop0);
		r0.addTransition(new EpsilonTransition(sA));
		sA.addTransition(new AtomTransition(stop0, T_A));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testFlatCstPackedCursorAllWarmRefreshAndInvalidationBranches() {
		// Build 262 packed compact tokens: indices 0..255 on page 0 (index 254 is hidden!),
		// indices 256..260 on page 1 (256..259 compact, then wide page on page 2).
		StringBuilder sb = new StringBuilder(300);
		for (int i = 0; i < 270; i++) {
			sb.append(i == 254 ? ' ' : (i % 2 == 0 ? 'a' : 'b'));
		}
		CharStream cs = CharStreams.fromString(sb.toString());
		SimpleLexer lex = new SimpleLexer(cs, buildSimpleLexerAtn(true, false));
		CommonTokenStream cts = new CommonTokenStream(lex);
		TokenList list = cts.fastTokens;
		Tuple2<? extends TokenSource, CharStream> pair = lex._tokenFactorySourcePair;
		for (int i = 0; i < 260; i++) {
			int type = i == 254 ? T_WS : (i % 2 == 0 ? T_A : T_B);
			int ch = i == 254 ? Lexer.HIDDEN : Token.DEFAULT_CHANNEL;
			list.appendPacked(pair, type, ch, i, i, 1, i, null);
		}
		// Page 1 (256..259) is compact; force page 1 to wide by appending token with channel 10 at 260?
		// Keep page 0 compact and promote page 1 to wide at index 260 (channel 10 -> wide!).
		list.appendPacked(pair, T_A, 10, 260, 260, 1, 260, null);
		list.appendPacked(pair, Token.EOF, 0, 270, 269, 1, 270, null);
		cts.fetchedEOF = true;
		cts.p = 0;

		SimpleParser p = new SimpleParser(cts, buildSimpleParserAtn());
		FlatCstParserSupport.SessionState state = FlatCstParserSupport.beginSession(p);

		// 1. Cold refreshAndTryMatch: mismatch (L172) THEN fast-path match (L177-178)!
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_B)); // binds page 0, sees T_A != T_B -> L172!
		FlatCstPackedCursor.invalidate(state);
		assertEquals(0, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A)); // binds page 0, matches T_A -> L177-178!

		// 2. Warm tryMatchPacked: mismatch (L79), match, then cachedLT1 / cachedLTMinus1 / next-off-channel!
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A)); // warm page 0 sees T_B != T_A -> L79!
		assertEquals(1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_B)); // warm match!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state)); // warm fastLa1!

		// Warm tryConsumePacked:
		assertEquals(2, FlatCstPackedCursor.tryConsumePacked(p, cts, state));

		// Trigger off-channel next slot (cur=253, cur+1=254 is HIDDEN) on both warm and refresh paths:
		cts.p = 253;
		assertEquals(253, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_B));
		assertEquals(255, cts.p); // skipped hidden 254!
		// At cur=255 (cur+1 == curPageLimit == 256): hits page boundary slow path -> advances to wide page 1!
		assertEquals(255, FlatCstPackedCursor.tryConsumePacked(p, cts, state));
		assertEquals(256, cts.p);
		// Page 1 is wide (packedMetaB[1] != null -> bindPage returns false, B124)!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state));
		assertEquals(256, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A));
		assertEquals(257, FlatCstPackedCursor.tryConsumePacked(p, cts, state));

		// Trigger off < 0 (state bound to page 0, then cts.p = -1 -> refreshAndLa1 / refreshAndTryMatch / refreshAndTryConsume B164/195):
		cts.p = 0;
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state)); // binds page 0
		cts.p = -1;
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A));
		assertEquals(-1, FlatCstPackedCursor.tryConsumePacked(p, cts, state));
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state)); // idx < 0 -> la1Slow (B146)

		// Trigger cachedLT1 != null & cachedLTMinus1 != null on warm & refresh:
		cts.p = 4;
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state));
		cts.cachedLT1 = new CommonToken(T_A, "a");
		assertEquals(4, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A));
		cts.cachedLTMinus1 = new CommonToken(T_A, "a");
		assertEquals(5, FlatCstPackedCursor.tryConsumePacked(p, cts, state));

		// Trigger list.packedSize changed and modCount changed and chunks != null (materialize slot 0):
		cts.p = 6;
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state));
		list.appendFast(new CommonToken(T_A, "a")); // changes modCount without changing packedSize!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state));
		cts.get(0); // list.chunks != null!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, state));
		assertEquals(6, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A));
		assertEquals(7, FlatCstPackedCursor.tryConsumePacked(p, cts, state));

		// Guard branches: ttype <= 0, errorRecoveryMode, non-default errHandler:
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, 0));
		p.errorRecoveryMode = true;
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, state, T_A));
		assertEquals(-1, FlatCstPackedCursor.tryConsumePacked(p, cts, state));
		p.errorRecoveryMode = false;

		FlatCstParserSupport.endSession(p, state);
		FlatCstPackedCursor.invalidate(null);
	}

	@Test
	public void testFlatCstParserSupportDirectPackedAndRecoveryRefillBranches() {
		// 1. Direct FlatCstParserSupport.tryConsumePacked compact fast-path (L321-322) + advancePackedAt cachedLTMinus1 (L410)!
		CharStream cs = CharStreams.fromString("ababab");
		SimpleLexer lex = new SimpleLexer(cs, buildSimpleLexerAtn(false, false));
		CommonTokenStream cts = new CommonTokenStream(lex);
		TokenList list = cts.fastTokens;
		Tuple2<? extends TokenSource, CharStream> pair = lex._tokenFactorySourcePair;
		for (int i = 0; i < 6; i++) {
			list.appendPacked(pair, i % 2 == 0 ? T_A : T_B, 0, i, i, 1, i, null);
		}
		list.appendPacked(pair, Token.EOF, 0, 6, 5, 1, 6, null);
		cts.fetchedEOF = true;
		cts.p = 0;

		SimpleParser p = new SimpleParser(cts, buildSimpleParserAtn());
		// Direct tryConsumePacked compact fast-path (L321-322)!
		assertEquals(0, FlatCstParserSupport.tryConsumePacked(p, cts));
		assertEquals(1, cts.p);
		// Direct tryMatchPacked compact fast-path!
		assertEquals(1, FlatCstParserSupport.tryMatchPacked(p, cts, T_B));
		assertEquals(2, cts.p);
		// Populate cachedLTMinus1 != null then call tryMatchSet2Packed -> hits advancePackedAt L410!
		cts.cachedLTMinus1 = new CommonToken(T_B, "b");
		assertEquals(2, FlatCstParserSupport.tryMatchSet2Packed(p, cts, T_A, T_B));
		assertEquals(3, cts.p);
		assertEquals(null, cts.cachedLTMinus1);
		// tryMatchSetMaskPacked hit and miss + out-of-range guards:
		assertEquals(3, FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, 0, (1L << T_B)));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, 0, (1L << T_LP)));
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, 0));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, cts, 0, "a"));

		// Out-of-bounds cur (-1 and size):
		cts.p = -1;
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, cts));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, cts, T_A, T_B));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, 0, 1L << T_A));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, cts, T_A, "a"));
		assertEquals(0, FlatCstParserSupport.consumePacked(cts));

		// Error recovery mode guards on try*Packed:
		p.errorRecoveryMode = true;
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, cts));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, cts, T_A, "a"));
		p.errorRecoveryMode = false;

		// 2. FlatCstRecoverySupport.advancePackedSlow (L153-154) & multi-batch hidden refill (> 260 spaces):
		StringBuilder spaces = new StringBuilder(270);
		spaces.append('a');
		for (int i = 0; i < 265; i++) {
			spaces.append(' ');
		}
		spaces.append('b');
		SimpleLexer spaceLex = new SimpleLexer(CharStreams.fromString(spaces.toString()), buildSimpleLexerAtn(true, false));
		CommonTokenStream spaceCts = new CommonTokenStream(spaceLex);
		assertEquals(T_A, spaceCts.LA(1));
		// Advance past index 0 across > 260 hidden tokens via packed frontier refill!
		int consumedIdx = FlatCstRecoverySupport.advancePackedSlow(spaceCts, spaceCts.fastTokens, 0, 1, Token.DEFAULT_CHANNEL, T_A);
		assertEquals(0, consumedIdx);
		assertEquals(T_B, spaceCts.LA(1));

		// Now trigger L153-154 (packed refill loop exits with fetchedEOF == true and scanFrom >= curSz):
		SimpleLexer tinyLex = new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(true, false));
		CommonTokenStream tinyCts = new CommonTokenStream(tinyLex);
		assertEquals(T_A, tinyCts.LA(1));
		tinyCts.fetchedEOF = false; // still un-exhausted until batch fills EOF
		// Pass next = 50 > curSz so loop fills up to EOF (curSz == 2), scanFrom=50 >= 2, loop terminates -> hits L153-154!
		int cTiny = FlatCstRecoverySupport.advancePackedSlow(tinyCts, tinyCts.fastTokens, 0, 50, Token.DEFAULT_CHANNEL, 0);
		assertEquals(0, cTiny);
		assertEquals(tinyCts.fastTokens.size - 1, tinyCts.p);
	}

	@Test
	public void testFlatCstTriviaBridgeAndSoftKeywordSupportDeepBranches() {
		// 1. Custom CodePointCharStream subclass hits FlatCstTriviaBridge L319 AND SoftKeywordSupport L93!
		CustomCodePointCharStream customCp = new CustomCodePointCharStream("ab\ncd");
		assertTrue(FlatCstTriviaBridge.charRangeContainsNewline(customCp, 0, 4));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(customCp, 0, 1));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(customCp, -1, 2));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(customCp, 0, 99));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(customCp, 3, 1));
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(customCp, 0, 1, "ab"));
		assertFalse(SoftKeywordSupport.textEqualsCodePoint(customCp, 0, 1, "xy"));
		// start < 0 hits SoftKeywordSupport L75!
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(customCp, -2, 1, "ab"));
		// stop < start - 1 (B78) and start >= n (B71)
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(customCp, 3, 1, ""));
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(customCp, 99, 99, "<EOF>"));

		// 32-bit CodePointCharStream hits B309 in FlatCstTriviaBridge & B90 in SoftKeywordSupport!
		CodePointBuffer buf32 = CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 'a', 0x1F600, '\n', 'b' }));
		CodePointCharStream cp32 = CodePointCharStream.fromBuffer(buf32);
		assertTrue(FlatCstTriviaBridge.charRangeContainsNewline(cp32, 0, 3));
		assertFalse(FlatCstTriviaBridge.charRangeContainsNewline(cp32, 0, 1));
		assertTrue(SoftKeywordSupport.textEqualsCodePoint(cp32, 0, 1, "a\uD83D\uDE00"));

		// 2. isLexerIncrementalPure: null ATN (L531) and null state slot in ATN (L543)!
		SimpleLexer nullAtnLex = new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(false, false));
		nullAtnLex.returnNullAtn = true;
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(nullAtnLex));

		SimpleLexer nullStateLex = new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(false, true));
		assertTrue(FlatCstTriviaBridge.isLexerIncrementalPure(nullStateLex));

		// 3. isLosslessSource branches (B351/354/379/384): LexerChannelAction (non-skip -> continues), gap & tail mismatch.
		SimpleLexer chLex = new SimpleLexer(CharStreams.fromString("a b"), buildSimpleLexerAtn(true, false));
		CommonTokenStream chCts = new CommonTokenStream(chLex);
		chCts.fill();
		assertTrue(FlatCstTriviaBridge.isLosslessSource(chCts, chCts.size()));
		// Gap mismatch (only inspect first 1 token -> expectedChar != totalChars, B384):
		assertFalse(FlatCstTriviaBridge.isLosslessSource(chCts, 1));

		// 4. tokenContainsNewline / visitTriviaRange / readTokenMeta4 / tokenChannelAt / rawTokenCount branches:
		TokenList packed = chCts.fastTokens;
		// packedMode with stop < start (EOF token at index 3):
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(chCts, 3));
		// Materialize token 0 -> chunks != null forces slow paths in visitTriviaRange & readTokenMeta4 (B154/201)!
		chCts.get(0);
		final int[] visited = new int[1];
		FlatCstTriviaBridge.visitTriviaRange(chCts, 0, 2, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int tokenIndex, int type, int channel, int start, int stop) {
				visited[0]++;
			}
		});
		assertEquals(2, visited[0]);
		int[] meta4 = new int[4];
		FlatCstTriviaBridge.readTokenMeta4(chCts, 0, meta4);
		assertEquals(T_A, meta4[0]);

		// packedSource == null and packedSource.getItem2() == null branches in tokenContainsNewline (B247/251):
		CommonTokenStream eagerPackedCts = new CommonTokenStream(chLex) {
			@Override
			public Token get(int index) {
				return new CommonToken(T_WS, " ");
			}
		};
		eagerPackedCts.fastTokens.appendPacked(chLex._tokenFactorySourcePair, T_A, 0, 0, 0, 1, 0, null);
		eagerPackedCts.fastTokens.appendPacked(chLex._tokenFactorySourcePair, T_WS, Lexer.HIDDEN, 1, 1, 1, 1, null);
		eagerPackedCts.fetchedEOF = true;
		Tuple2<? extends TokenSource, CharStream> savedPair = eagerPackedCts.fastTokens.packedSource;
		eagerPackedCts.fastTokens.packedSource = null;
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(eagerPackedCts, 1));
		eagerPackedCts.fastTokens.packedSource = Tuple.<TokenSource, CharStream>create(chLex, null);
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(eagerPackedCts, 1));
		// packedSource with non-CodePointCharStream (B251):
		CharStream plainCs = new CharStream() {
			private final String s = "a\nb";
			@Override public String getText(Interval interval) { return s.substring(interval.a, interval.b + 1); }
			@Override public void consume() { }
			@Override public int LA(int i) { return EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return 0; }
			@Override public void seek(int index) { }
			@Override public int size() { return s.length(); }
			@Override public String getSourceName() { return "plain"; }
		};
		eagerPackedCts.fastTokens.packedSource = Tuple.<TokenSource, CharStream>create(chLex, plainCs);
		assertTrue(FlatCstTriviaBridge.tokenContainsNewline(eagerPackedCts, 1));
		eagerPackedCts.fastTokens.packedSource = savedPair;

		// Non-BufferedTokenStream (B57) returning null token (B71/123/138/258/424):
		TokenStream nullTokenStream = new TokenStream() {
			@Override public Token LT(int k) { return null; }
			@Override public Token get(int index) { return null; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public String getText(Interval interval) { return ""; }
			@Override public String getText() { return ""; }
			@Override public String getText(RuleContext ctx) { return ""; }
			@Override public String getText(Object start, Object stop) { return ""; }
			@Override public void consume() { }
			@Override public int LA(int i) { return Token.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return 0; }
			@Override public void seek(int index) { }
			@Override public int size() { return 1; }
			@Override public String getSourceName() { return "null-stream"; }
		};
		assertEquals(1, FlatCstTriviaBridge.rawTokenCount(nullTokenStream));
		assertEquals(Lexer.DEFAULT_TOKEN_CHANNEL, FlatCstTriviaBridge.tokenChannelAt(nullTokenStream, 0));
		assertEquals(-1, FlatCstTriviaBridge.tokenStartCharIndex(nullTokenStream, 0));
		assertEquals(-1, FlatCstTriviaBridge.tokenStopCharIndex(nullTokenStream, 0));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(nullTokenStream, 0));
		// attachDelimiterOpenersToSpine when tokens.get(tokIdx) == null (B424):
		SimpleParser rp = new SimpleParser(chCts, buildSimpleParserAtn());
		rp.setErrorHandler(new ResilientErrorStrategy());
		BufferedTokenStream nullGetBts = new BufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_LP, "(")
		))) {
			@Override public Token get(int i) { return null; }
		};
		nullGetBts.fill();
		ParserRuleContext spine = new ParserRuleContext();
		int[] kp = new int[] { (FlatCst.KIND_TERMINAL << 29) | 0 };
		int[] ns = new int[] { FlatCst.NONE };
		FlatCstTriviaBridge.attachDelimiterOpenersToSpine(rp, spine, nullGetBts, kp, 0, ns);
		assertEquals(0, spine.getChildCount());

		// 5. SoftKeywordSupport branches: non-CommonToken textEquals (B161), kw with k < 0 & subclass CommonTokenStream (B174/176/204),
		//    matchKw with ResilientErrorStrategy distance-suppressed (B256), already recovering at EOF (B278), _buildParseTrees=false (B283).
		Token nonCommon = new Token() {
			@Override public String getText() { return "foo"; }
			@Override public int getType() { return T_A; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 2; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		assertTrue(SoftKeywordSupport.tokenTextEquals(nonCommon, "foo"));
		assertFalse(SoftKeywordSupport.tokenTextEquals(nonCommon, null));

		// Custom CharStream returning null from getText (B55):
		CharStream nullGetTextStream = new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() { }
			@Override public int LA(int i) { return EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) { }
			@Override public int index() { return 0; }
			@Override public void seek(int index) { }
			@Override public int size() { return 3; }
			@Override public String getSourceName() { return "null-text"; }
		};
		assertTrue(SoftKeywordSupport.textEqualsStreamRange(nullGetTextStream, 0, 1, null));

		CommonTokenStream subCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "foo"),
			new CommonToken(Token.EOF, "<EOF>")
		))) { };
		SimpleParser kwP = new SimpleParser(subCts, buildSimpleParserAtn());
		assertTrue(SoftKeywordSupport.kw(kwP, 1, "foo"));
		assertFalse(SoftKeywordSupport.kw(kwP, -1, "foo"));

		CommonTokenStream baseCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "wrong"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		SimpleParser kwP2 = new SimpleParser(baseCts, buildSimpleParserAtn());
		// kw with k=5 scanning past EOF (B204):
		assertFalse(SoftKeywordSupport.kw(kwP2, 5, "foo"));
		ResilientErrorStrategy kwRes = new ResilientErrorStrategy();
		kwRes.setMinErrorDistance(10);
		kwRes.recordReportedErrorIndex(kwP2);
		kwP2.setErrorHandler(kwRes);
		kwP2.setBuildParseTree(false);
		kwP2.setContext(new ParserRuleContext());
		// Distance-suppressed matchKw (B256) with _buildParseTrees == false (B283):
		Token mk = SoftKeywordSupport.matchKw(kwP2, 1, T_A, "want");
		assertEquals("want", mk.getText());
		assertEquals(0, kwP2.errors.size());

		// Already in error recovery at EOF with same type (EOF) -> B278 false!
		CommonTokenStream eofCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(Token.EOF, "<EOF>")
		)));
		SimpleParser kwP3 = new SimpleParser(eofCts, buildSimpleParserAtn());
		DefaultErrorStrategy kwDes = new DefaultErrorStrategy();
		kwP3.setErrorHandler(kwDes);
		kwDes.beginErrorCondition(kwP3);
		kwP3.setContext(null);
		Token mkEof = SoftKeywordSupport.matchKw(kwP3, 1, Token.EOF, "want");
		assertEquals("want", mkEof.getText());
	}

	@Test
	public void testFlatCstSupportCursorAndBridgeExhaustiveGuardBranches() {
		// Build a 2-page packed CommonTokenStream (260 tokens on page 0 compact + page 1 compact) for guard sweeps.
		StringBuilder sb = new StringBuilder(270);
		for (int i = 0; i < 265; i++) {
			sb.append(i % 2 == 0 ? 'a' : 'b');
		}
		CharStream cs = CharStreams.fromString(sb.toString());
		SimpleLexer lex = new SimpleLexer(cs, buildSimpleLexerAtn(false, false));
		CommonTokenStream cts = new CommonTokenStream(lex);
		TokenList list = cts.fastTokens;
		Tuple2<? extends TokenSource, CharStream> pair = lex._tokenFactorySourcePair;
		for (int i = 0; i < 260; i++) {
			list.appendPacked(pair, i % 2 == 0 ? T_A : T_B, 0, i, i, 1, i, null);
		}
		cts.fetchedEOF = true;
		cts.p = 0;

		SimpleParser p = new SimpleParser(cts, buildSimpleParserAtn());
		FlatCstParserSupport.SessionState st = FlatCstParserSupport.beginSession(p);

		// 1. FlatCstPackedCursor guard arms: cur >= curPageLimit while off >= 0, off < 0 on page 1,
		//    cur >= sz on fastLa1/tryMatchPacked/tryConsumePacked, non-default errHandler on tryConsumePacked,
		//    cachedLT1/cachedLTMinus1 on refreshAndTryMatch/refreshAndTryConsume!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st)); // binds page 0 (0..256)
		cts.p = 256; // off == 256 >= 0, cur >= curPageLimit (256) -> B50/73/102!
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st)); // binds page 1 (256..260)
		cts.p = 0; // off = 0 - 256 < 0 -> B50/73/102!
		assertEquals(0, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
		cts.p = 256;
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(cts, st)); // rebinds page 1
		cts.p = 0; // off < 0 on tryConsumePacked!
		assertEquals(0, FlatCstPackedCursor.tryConsumePacked(p, cts, st));

		// cur >= sz on tryMatchPacked/tryConsumePacked/fastLa1 (B146/164/195):
		cts.p = list.size;
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
		assertEquals(-1, FlatCstPackedCursor.tryConsumePacked(p, cts, st));
		// cachedLTMinus1 != null on refreshAndTryMatch & refreshAndTryConsume (B174/202):
		cts.p = 2;
		FlatCstPackedCursor.invalidate(st);
		cts.cachedLTMinus1 = new CommonToken(T_B, "b");
		assertEquals(2, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
		FlatCstPackedCursor.invalidate(st);
		cts.cachedLTMinus1 = new CommonToken(T_A, "a");
		assertEquals(3, FlatCstPackedCursor.tryConsumePacked(p, cts, st));

		// Non-default errHandler on tryConsumePacked & tryMatchPacked (Cursor B94, Support B266/306/893):
		p.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser recognizer) { }
			@Override public Token recoverInline(Parser recognizer) { return recognizer.getCurrentToken(); }
			@Override public void recover(Parser recognizer, RecognitionException e) { }
			@Override public void sync(Parser recognizer) { }
			@Override public boolean inErrorRecoveryMode(Parser recognizer) { return false; }
			@Override public void reportMatch(Parser recognizer) { }
			@Override public void reportError(Parser recognizer, RecognitionException e) { }
		});
		assertEquals(-1, FlatCstPackedCursor.tryMatchPacked(p, cts, st, T_A));
		assertEquals(-1, FlatCstPackedCursor.tryConsumePacked(p, cts, st));
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, cts));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, cts, T_A, T_B));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, 0, 1L << T_A));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, cts, T_A, "a"));
		assertFalse(FlatCstParserSupport.tryFastSyncNoOp(p, 0)); // Support B703 non-DES!
		p.setErrorHandler(new DefaultErrorStrategy());

		// 2. FlatCstParserSupport direct compact edge arms: off == 255, cur + 1 == sz, cachedLT1/LTMinus1, wide page, packedDeltaChunks, non-packed!
		cts.p = 255; // off == 255 == PACKED_MASK -> Support B283/318!
		assertEquals(255, FlatCstParserSupport.tryMatchPacked(p, cts, T_B));
		cts.p = 255;
		assertEquals(255, FlatCstParserSupport.tryConsumePacked(p, cts));
		cts.p = 259; // cur + 1 == sz -> Support B283/318!
		assertEquals(259, FlatCstParserSupport.tryMatchPacked(p, cts, T_B));
		cts.p = 259;
		assertEquals(259, FlatCstParserSupport.tryConsumePacked(p, cts));
		cts.p = 4;
		cts.cachedLT1 = new CommonToken(T_A, "a");
		assertEquals(4, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		cts.p = 4;
		cts.cachedLT1 = new CommonToken(T_A, "a");
		assertEquals(4, FlatCstParserSupport.tryConsumePacked(p, cts));
		cts.p = 4;
		cts.cachedLTMinus1 = new CommonToken(T_B, "b");
		assertEquals(4, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		cts.p = 4;
		cts.cachedLTMinus1 = new CommonToken(T_B, "b");
		assertEquals(4, FlatCstParserSupport.tryConsumePacked(p, cts));
		// cur >= sz on direct FlatCstParserSupport try* (B272/312/345/376/898):
		cts.p = list.size;
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(p, cts));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(p, cts, T_A, T_B));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(p, cts, 0, 1L << T_A));
		assertEquals(-1, FlatCstParserSupport.tryMatchKwPacked(p, cts, T_A, "a"));

		// Promote page 1 to wide (packedMetaB[1] != null -> B277/318) and test!
		list.appendPacked(pair, T_A, 10, 260, 260, 1, 260, null);
		cts.p = 256;
		assertEquals(256, FlatCstParserSupport.tryMatchPacked(p, cts, T_A));
		cts.p = 256;
		assertEquals(256, FlatCstParserSupport.tryConsumePacked(p, cts));

		// Listener, direct-prec, reportMatchRequired, canDeferSyncLa branches (B497/543/555/588/680):
		p._parseListeners = new ArrayList<org.antlr.v4.runtime.tree.ParseTreeListener>(); // empty list -> B543!
		assertFalse(FlatCstParserSupport.hasParseListeners(p));
		assertFalse(FlatCstParserSupport.isDirectPrecParserEligible(p)); // _parseListeners != null -> B555!
		p._parseListeners = null;
		p.reportMatchRequired = true;
		FlatCstParserSupport.reportMatchIfNeeded(p); // B588!
		p.reportMatchRequired = false;
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		des.nextTokensContext = new ParserRuleContext();
		assertFalse(FlatCstParserSupport.canDeferSyncLa(p)); // nextTokensContext != null -> B680!
		des.nextTokensContext = null;

		// 3. FlatCstTriviaBridge OOB, non-packed, deltaChunks, null-lexerActions, null-interp branches (B66/114/129/154/201/239/351/379/388/514):
		CommonTokenStream nonPacked = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		)));
		nonPacked.fill();
		assertEquals(0, FlatCstTriviaBridge.tokenChannelAt(nonPacked, 0));
		assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(nonPacked, 0));
		assertEquals(0, FlatCstTriviaBridge.tokenStopCharIndex(nonPacked, 0));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(nonPacked, 0));
		int[] m4 = new int[4];
		FlatCstTriviaBridge.readTokenMeta4(nonPacked, 0, m4);
		assertEquals(T_A, m4[0]);

		// packedDeltaChunks != null on visitTriviaRange & readTokenMeta4 (B154/201) + hi > list.size!
		CommonTokenStream deltaCts = new CommonTokenStream(lex);
		deltaCts.fastTokens.add(new CommonToken(T_A, "a"));
		deltaCts.fastTokens.appendPacked(pair, T_B, 0, 1, 1, 1, 1, null);
		deltaCts.fetchedEOF = true;
		final int[] vCnt = new int[1];
		FlatCstTriviaBridge.visitTriviaRange(deltaCts, 0, 2, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int ch, int s, int e) { vCnt[0]++; }
		});
		assertEquals(2, vCnt[0]);
		FlatCstTriviaBridge.readTokenMeta4(deltaCts, 1, m4);
		assertEquals(T_B, m4[0]);

		assertFalse(FlatCstTriviaBridge.isResilientErrorHandler(null)); // B388!
		assertFalse(FlatCstTriviaBridge.isResilientErrorHandler(p));
		SimpleLexer nullInterpLex = new SimpleLexer(cs, buildSimpleLexerAtn(false, false));
		nullInterpLex.setInterpreter(null);
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(nullInterpLex)); // B514!

		// isLosslessSource with atn.lexerActions == null (B351) and stop >= totalChars (B379):
		SimpleLexer noActLex = new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(false, false));
		CommonTokenStream badStopCts = new CommonTokenStream(noActLex);
		badStopCts.fastTokens.appendPacked(noActLex._tokenFactorySourcePair, T_A, 0, 0, 5, 1, 0, null);
		badStopCts.fetchedEOF = true;
		assertFalse(FlatCstTriviaBridge.isLosslessSource(badStopCts, 1)); // stop(5) >= totalChars(1) -> B379!
		FlatCstParserSupport.endSession(p, st);
	}

	@Test
	public void testFlatCstTriviaBridgeOobRecoveryAndSupportEdgeBranches() {
		// 4. FlatCstTriviaBridge OOB/null fastTokens/optOutSim + FlatCstParserSupport L197/680 + FlatCstRecoverySupport L31/63/135/142/157 + FlatCstPackedCursor L118
		SimpleLexer lex = new SimpleLexer(CharStreams.fromString("ab"), buildSimpleLexerAtn(false, false));
		CommonTokenStream deltaCts = new CommonTokenStream(lex);
		deltaCts.fastTokens.add(new CommonToken(T_A, "a"));
		deltaCts.fastTokens.appendPacked(lex._tokenFactorySourcePair, T_B, 0, 1, 1, 1, 1, null);
		deltaCts.fetchedEOF = true;
		SimpleParser p = new SimpleParser(deltaCts, buildSimpleParserAtn());
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		FlatCstParserSupport.SessionState st = FlatCstParserSupport.beginSession(p);
		int[] m4 = new int[4];
		final CommonToken dummyTok = new CommonToken(T_A, "a");
		CommonTokenStream customGetCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(dummyTok))) {
			@Override public Token get(int i) { return dummyTok; }
		};
		customGetCts.fill();
		// index < 0 and index >= list.size on FlatCstTriviaBridge L66/114/129/201/239 & FlatCstParserSupport L197
		assertEquals(0, FlatCstTriviaBridge.tokenChannelAt(customGetCts, -1));
		assertEquals(0, FlatCstTriviaBridge.tokenChannelAt(customGetCts, 99));
		assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(customGetCts, -1));
		assertEquals(0, FlatCstTriviaBridge.tokenStartCharIndex(customGetCts, 99));
		assertEquals(0, FlatCstTriviaBridge.tokenStopCharIndex(customGetCts, -1));
		assertEquals(0, FlatCstTriviaBridge.tokenStopCharIndex(customGetCts, 99));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(customGetCts, -1));
		assertFalse(FlatCstTriviaBridge.tokenContainsNewline(customGetCts, 99));
		FlatCstTriviaBridge.readTokenMeta4(customGetCts, -1, m4);
		FlatCstTriviaBridge.readTokenMeta4(customGetCts, 99, m4);
		assertEquals(T_A, FlatCstParserSupport.tokenTypeAt(customGetCts, -1));
		assertEquals(T_A, FlatCstParserSupport.tokenTypeAt(customGetCts, 99));
		// visitTriviaRange with packed mode and hi > list.size (L154)
		CommonTokenStream packedCustomGet = new CommonTokenStream(new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(false, false))) {
			@Override public Token get(int i) { return dummyTok; }
		};
		packedCustomGet.fill();
		final int[] hiOobCnt = { 0 };
		FlatCstTriviaBridge.visitTriviaRange(packedCustomGet, 0, packedCustomGet.size() + 1, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override public void visit(int i, int t, int ch, int s, int e) { hiOobCnt[0]++; }
		});
		assertEquals(packedCustomGet.size() + 1, hiOobCnt[0]);
		// isLexerIncrementalPure with !interp.isFastDFAEligible() (L473)
		SimpleLexer optOutPureLex = new SimpleLexer(CharStreams.fromString("a"), buildSimpleLexerAtn(false, false));
		optOutPureLex.setInterpreter(new LexerTestSupport.ExplicitOptOutSim(optOutPureLex, optOutPureLex.getATN()));
		assertFalse(FlatCstTriviaBridge.isLexerIncrementalPure(optOutPureLex));
		// FlatCstParserSupport.canDeferSyncLa with custom DefaultErrorStrategy subclass (L680: _errHandler != fastErrorHandler)
		p.setErrorHandler(new DefaultErrorStrategy() {});
		assertFalse(FlatCstParserSupport.canDeferSyncLa(p));
		p.setErrorHandler(des);

		// FlatCstRecoverySupport L63 (p < 0 or p >= size) & L135/142/157
		customGetCts.p = 99;
		assertEquals(Token.EOF, FlatCstRecoverySupport.la1Slow(customGetCts, customGetCts));
		// advancePackedSlow with non-packed object-mode TokenList (list.size > 0 && !list.packedMode -> L135)
		SimpleLexer objLex = new SimpleLexer(CharStreams.fromString("a b"), buildSimpleLexerAtn(false, false));
		CommonTokenStream objModeCts = new CommonTokenStream(objLex);
		objModeCts.fastTokens.add(new CommonToken(T_A, "a"));
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(objModeCts, objModeCts.fastTokens, 0, 1, 0, -1));
		// advancePackedSlow when lex is NOT direct-packed eligible (custom TokenFactory -> L135)
		SimpleLexer cfLex = new SimpleLexer(CharStreams.fromString("a b"), buildSimpleLexerAtn(false, false));
		cfLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream cfCts = new CommonTokenStream(cfLex);
		cfCts.fastTokens.add(new CommonToken(T_A, "a"));
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(cfCts, cfCts.fastTokens, 0, 1, 0, -1));
		// advancePackedSlow when batch refill yields ONLY off-channel tokens followed by EOF (L142)
		SimpleLexer eofOnlyLex = new SimpleLexer(CharStreams.fromString("   "), buildSimpleLexerAtn(true, false));
		CommonTokenStream eofOnlyCts = new CommonTokenStream(eofOnlyLex);
		eofOnlyCts.fastTokens.appendPacked(eofOnlyLex._tokenFactorySourcePair, T_A, 0, 0, 0, 1, 0, null);
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(eofOnlyCts, eofOnlyCts.fastTokens, 0, 1, 0, -1));
		// advancePackedSlow when pullNextMatchIndex returns -1 (L157)
		CommonTokenStream customNegCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public int fetch(int n) { return 0; }
		};
		customNegCts.fastTokens.add(new CommonToken(T_A, "a"));
		assertEquals(0, FlatCstRecoverySupport.advancePackedSlow(customNegCts, customNegCts.fastTokens, 0, 1, 0, -1));

		// FlatCstPackedCursor.bindPage L118 (cur < 0, cur >= sz, packedDeltaChunks != null)
		deltaCts.p = 0;
		assertEquals(T_A, FlatCstPackedCursor.fastLa1(deltaCts, st));
		packedCustomGet.p = -2;
		try {
			FlatCstPackedCursor.fastLa1(packedCustomGet, st);
			org.junit.Assert.fail("expected IndexOutOfBoundsException for negative cursor p");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(-2, packedCustomGet.p);
		}
		packedCustomGet.p = 99;
		assertEquals(Token.EOF, FlatCstPackedCursor.fastLa1(packedCustomGet, st));

		// FlatCstParserSupport L197 (fastLa1 p < 0 and p >= size) & L680 (installDeferredNextTokens with non-DES & non-null nextTokensContext)
		CommonTokenStream laCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(T_A, "a"))));
		assertEquals(T_A, FlatCstParserSupport.fastLa1(laCts)); // p == -1 < 0 -> L197!
		laCts.p = 99;
		assertEquals(Token.EOF, FlatCstParserSupport.fastLa1(laCts)); // p >= size -> L197!
		p.setErrorHandler(new BailErrorStrategy());
		FlatCstParserSupport.installDeferredNextTokens(p, 0, new ParserRuleContext()); // custom strategy -> L680!
		p.setErrorHandler(new ANTLRErrorStrategy() {
			@Override public void reset(Parser recognizer) {}
			@Override public Token recoverInline(Parser recognizer) { return new CommonToken(Token.EOF); }
			@Override public void recover(Parser recognizer, RecognitionException e) {}
			@Override public void sync(Parser recognizer) {}
			@Override public boolean inErrorRecoveryMode(Parser recognizer) { return false; }
			@Override public void reportMatch(Parser recognizer) {}
			@Override public void reportError(Parser recognizer, RecognitionException e) {}
		});
		FlatCstParserSupport.installDeferredNextTokens(p, 0, new ParserRuleContext()); // des == null -> L680!
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p)); // ParserErrorDispatchSupport L247 des != _errHandler!
		p.setErrorHandler(des);
		des.nextTokensContext = new ParserRuleContext();
		FlatCstParserSupport.installDeferredNextTokens(p, 0, new ParserRuleContext()); // nextTokensContext != null -> L680!
		assertFalse(ParserErrorDispatchSupport.syncChoiceMiss(p)); // ParserErrorDispatchSupport L247 nextTokensContext != null!
		des.nextTokensContext = null;

		FlatCstParserSupport.endSession(p, st);
	}
}
