/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link CommonTokenStreamCursor}, {@link BufferedTokenStream},
 * {@link CommonTokenStream}, {@link TokenStreamCursor}, {@link UnbufferedTokenStream},
 * {@link UnbufferedCharStream}, {@link ANTLRInputStream}, {@link ListTokenSource},
 * {@link CommonToken}, and {@link CommonTokenFactory}.
 */
public class TestCovIter1RuntimeCoreStreams {

	private static CommonToken tok(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static final class ReadOnlyToken implements Token {
		private final int type;
		private final int channel;
		private final String text;
		private final int index;

		ReadOnlyToken(int type, int channel, String text, int index) {
			this.type = type;
			this.channel = channel;
			this.text = text;
			this.index = index;
		}

		@Override public String getText() { return text; }
		@Override public int getType() { return type; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return channel; }
		@Override public int getTokenIndex() { return index; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 0; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
	}

	/**
	 * Minimal lexer ATN with 4 rules:
	 *   rule 0 (type 1): 'a'
	 *   rule 1 (type 2): ' ' -> channel(1)
	 *   rule 2 (type 3): 'x' -> custom action 0
	 *   rule 3 (type 4): 'y' -> custom action 1
	 */
	private static ATN buildActionLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		atn.ruleToTokenType = new int[]{ 1, 2, 3, 4 };
		atn.lexerActions = new LexerAction[]{
			new LexerChannelAction(Lexer.HIDDEN),
			new LexerCustomAction(2, 0),
			new LexerCustomAction(3, 1)
		};

		char[] chars = { 'a', ' ', 'x', 'y' };
		int[] actionIdx = { -1, 0, 1, 2 };
		for (int r = 0; r < 4; r++) {
			RuleStartState start = new RuleStartState();
			start.ruleIndex = r;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = r;
			start.stopState = stop;
			BasicState mid = new BasicState();
			mid.ruleIndex = r;
			atn.addState(start);
			atn.addState(mid);
			atn.addState(stop);
			atn.ruleToStartState[r] = start;
			atn.ruleToStopState[r] = stop;
			modeStart.addTransition(new EpsilonTransition(start));
			start.addTransition(new AtomTransition(mid, chars[r]));
			if (actionIdx[r] >= 0) {
				mid.addTransition(new ActionTransition(stop, r, actionIdx[r], false));
			}
			else {
				mid.addTransition(new EpsilonTransition(stop));
			}
		}

		atn.modeToDFA = new DFA[]{ new DFA(modeStart, 0) };
		return atn;
	}

	private interface ActionCallback {
		void run(ActionLexer lex, int actionIndex);
	}

	private static final class ActionLexer extends Lexer {
		private final ATN atn;
		private final ActionCallback callback;

		ActionLexer(ATN atn, CharStream input, ActionCallback callback) {
			super(input);
			this.atn = atn;
			this.callback = callback;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[]{ "A", "WS", "X", "Y" }; }
		@Override public String getGrammarFileName() { return "Action.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
			if (callback != null) {
				callback.run(this, actionIndex);
			}
		}
	}

	private static CodePointCharStream bytesStream(String ascii) {
		byte[] bytes = ascii.getBytes(StandardCharsets.ISO_8859_1);
		CodePointBuffer buf = CodePointBuffer.withBytes(ByteBuffer.wrap(bytes));
		return CodePointCharStream.fromBuffer(buf, "bytes");
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testSmallStreamClassesCommonTokenFactoryListSourceAndUnbuffered() {
		// CommonToken.getText L203 (start < n && stop >= n)
		CharStream cs = CharStreams.fromString("abc");
		CommonToken oobStop = new CommonToken(Tuple.create((TokenSource) null, cs), 1, 0, 0, 99);
		assertEquals("<EOF>", oobStop.getText());

		// CommonTokenFactory.create L74 (copyText == true && source.getItem2() == null)
		CommonTokenFactory copyFactory = new CommonTokenFactory(true);
		CommonToken noCharTok = copyFactory.create(Tuple.create((TokenSource) null, (CharStream) null),
			1, null, 0, 0, 2, 1, 0);
		assertNull(noCharTok.getText());

		// ANTLRInputStream.getSourceName L223 (name != null && name.isEmpty())
		ANTLRInputStream ais = new ANTLRInputStream("hi");
		ais.name = "";
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, ais.getSourceName());

		// ListTokenSource L104, L129, L168 (lastToken text == null and previousStop == -1)
		CommonToken nullTextNoStop = new CommonToken(1, null);
		nullTextNoStop.setStopIndex(-1);
		ListTokenSource lts = new ListTokenSource(Collections.<Token>singletonList(nullTextNoStop));
		assertSame(nullTextNoStop, lts.nextToken());
		assertEquals(0, lts.getLine());
		assertEquals(-1, lts.getCharPositionInLine());
		Token eofTok = lts.nextToken();
		assertEquals(Token.EOF, eofTok.getType());
		assertEquals(-1, eofTok.getStartIndex());

		// UnbufferedTokenStream: L82 (i < bufferStartIndex), L134 (stop not Token), L196 (non-WritableToken), L297 (start < bufStart)
		List<Token> roTokens = Arrays.<Token>asList(
			new ReadOnlyToken(1, 0, "a", 0),
			new ReadOnlyToken(2, 0, "b", 1),
			new ReadOnlyToken(Token.EOF, 0, "<EOF>", 2)
		);
		UnbufferedTokenStream uts = new UnbufferedTokenStream(new ListTokenSource(roTokens));
		uts.consume(); // advances bufferStartIndex to 1
		try { uts.get(0); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { uts.get(99); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { uts.getText(roTokens.get(0), "notAToken"); fail(); } catch (UnsupportedOperationException expected) {}
		try { uts.getText(Interval.of(0, 1)); fail(); } catch (UnsupportedOperationException expected) {}
		try { uts.getText(Interval.of(1, 5)); fail(); } catch (UnsupportedOperationException expected) {}

		// UnbufferedCharStream: L239 (hitEOF with real U+FFFF earlier in buffer), L342-343 & L348
		UnbufferedCharStream ucs1 = new UnbufferedCharStream(new StringReader("\uFFFFa"));
		assertEquals('\uFFFF', ucs1.LA(1));
		assertEquals('a', ucs1.LA(2));
		assertEquals(IntStream.EOF, ucs1.LA(3)); // sets hitEOF = true, data[n-1] == '\uFFFF'
		assertEquals('\uFFFF', ucs1.LA(1)); // hitEOF && index != n - 1 -> returns '\uFFFF' (L239)
		assertEquals("\uFFFFa", ucs1.getText(Interval.of(0, 1))); // L342 true && L343 false
		try { ucs1.getText(Interval.of(0, 5)); fail(); } catch (IllegalArgumentException expected) {}

		// UnbufferedCharStream with real '\uFFFF' at end of buffer BEFORE EOF (hitEOF == false, data[n-1] == MAX_VALUE -> L342 false3)
		UnbufferedCharStream ucs2 = new UnbufferedCharStream(new StringReader("a\uFFFFb"));
		assertEquals('a', ucs2.LA(1));
		assertEquals('\uFFFF', ucs2.LA(2)); // n == 2, data[1] == '\uFFFF', hitEOF == false
		assertEquals("a\uFFFF", ucs2.getText(Interval.of(0, 1)));
		try { ucs2.getText(Interval.of(0, 5)); fail(); } catch (UnsupportedOperationException expected) {} // L348 b >= bufStart+n
		ucs2.consume();
		ucs2.consume(); // flushes buffer, advancing bufferStartIndex to 2
		try { ucs2.getText(Interval.of(0, 2)); fail(); } catch (UnsupportedOperationException expected) {} // L348 a < bufStart
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testBufferedTokenStreamEnsureCapacityLegacyAndHiddenTokenEdges() {
		// 1. ensureTokenCapacityFromCharStream (L422-434) with tokens = ArrayList
		// Case A: chars == null
		BufferedTokenStream bNullChars = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(Token.EOF, bNullChars.LA(1));

		// Case B: chars.size() >> 2 > 0 (estimate > tokens.size() -> ensureCapacity called!)
		ATN atn = buildActionLexerAtn();
		BufferedTokenStream bBigChars = new BufferedTokenStream(new ActionLexer(atn, CharStreams.fromString("aaaaaaaaaaaa"), null)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bBigChars.LA(1));

		// Case C: chars.size() >> 2 == 0 (estimate <= tokens.size() -> L427 false)
		BufferedTokenStream bTinyChars = new BufferedTokenStream(new ActionLexer(atn, CharStreams.fromString("a"), null)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bTinyChars.LA(1));

		// Case D: UnbufferedCharStream throws UnsupportedOperationException on size() (L431-433)
		BufferedTokenStream bUnbufChars = new BufferedTokenStream(
				new ActionLexer(atn, new UnbufferedCharStream(new StringReader("aa")), null)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, bUnbufChars.LA(1));

		// 2. BufferedTokenStream.get(start, stop), getText(Interval), getText(Object, Object), LB, laOneSlow (MODE_LEGACY)
		List<Token> raw = Arrays.<Token>asList(
			tok(1, 0, "a", 0),
			tok(2, 1, " ", 1),
			tok(1, 0, "b", 2),
			tok(Token.EOF, 1, "<EOF>", 3) // EOF on hidden channel!
		);
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(raw)) {
			@Override
			protected int adjustSeekIndex(int i) {
				return i; // forces MODE_LEGACY
			}
		};
		assertNull(bts.get(0, -1)); // L291 stop < 0
		assertEquals("", bts.getText(Interval.of(0, -1))); // L701 stop < 0
		assertEquals("", bts.getText(raw.get(0), "notAToken")); // L723 stop not Token
		assertEquals(1, bts.laOneSlow()); // L321 cursorMode == MODE_LEGACY
		assertNull(bts.LB(5)); // L329 idx < 0
		// Force idx >= tokenCount() in LB (L330 false)
		bts.p = 10;
		try { bts.LB(1); fail(); } catch (IndexOutOfBoundsException expected) {}
		bts.p = 0;

		// 3. nextTokenOnChannel & previousTokenOnChannel when tokens != fastTokens (ArrayList backing)
		BufferedTokenStream bArr = new BufferedTokenStream(new ListTokenSource(raw)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		// nextTokenOnChannel starting past current buffer (startedInRange == false, hits L541)
		assertEquals(2, bArr.nextTokenOnChannel(1, 0));
		// previousTokenOnChannel when i >= tokens.size():
		// First reset so tokens has only 1 element, then ask for i=1 (sync brings size >= 2 -> L581 false)
		BufferedTokenStream bPrev = new BufferedTokenStream(new ListTokenSource(raw)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(0, bPrev.previousTokenOnChannel(1, 0)); // sync(1) grows tokens to 2 -> L581 false
		assertEquals(3, bPrev.previousTokenOnChannel(99, 0)); // sync(99) hits EOF -> i >= size() -> L581 true, L583!
		// previousTokenOnChannel hitting EOF token on hidden channel (L589 token.getType() == EOF)
		assertEquals(3, bPrev.previousTokenOnChannel(3, 0));

		// 4. getHiddenTokensToRight / Left bounds & edge cases (L605, L614, L634, L645)
		BufferedTokenStream bHid = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(1, 0, "b", 1), tok(Token.EOF, 0, "<EOF>", 2)
		))) {
			@Override
			protected int nextTokenOnChannel(int i, int channel) {
				return -1; // triggers L614 (nextOnChannel == -1)
			}
		};
		bHid.fill();
		try { bHid.getHiddenTokensToRight(-1, -1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { bHid.getHiddenTokensToRight(99, -1); fail(); } catch (IndexOutOfBoundsException expected) {}
		assertNull(bHid.getHiddenTokensToRight(0, -1)); // hits L614
		try { bHid.getHiddenTokensToLeft(-1, -1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { bHid.getHiddenTokensToLeft(99, -1); fail(); } catch (IndexOutOfBoundsException expected) {}
		assertNull(bHid.getHiddenTokensToLeft(1, -1)); // adjacent on-channel -> hits L645

		// 5. fill() edge cases: non-CodePointCharStream lexer (L742 false), already-populated (L732),
		//    and throwing TokenSource before any token buffered (L759 fastTokens.size == 0)
		BufferedTokenStream bAisFill = new BufferedTokenStream(new ActionLexer(atn, new ANTLRInputStream("aa"), null));
		bAisFill.fill();
		assertEquals(3, bAisFill.size());
		bAisFill.fill(); // second call -> alignedBase == false (L732)

		TokenSource throwingSrc = new TokenSource() {
			@Override public Token nextToken() { throw new IllegalStateException("boom"); }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "throw"; }
			@Override public void setTokenFactory(TokenFactory factory) { }
			@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		};
		BufferedTokenStream bThrow = new BufferedTokenStream(throwingSrc);
		try {
			bThrow.fill();
			fail("expected boom");
		}
		catch (IllegalStateException expected) {
			assertEquals("boom", expected.getMessage());
			assertEquals(0, bThrow.fastTokens.size);
		}
	}

	@Test
	public void testCommonTokenStreamAndTokenStreamCursorEdges() {
		ATN atn = buildActionLexerAtn();

		// 1. CommonTokenStream.LB (L253, L258): k == 0, p - k < 0, and hitting i == 0 before n > k
		List<Token> hiddenLead = Arrays.<Token>asList(
			tok(2, 1, " ", 0),
			tok(1, 0, "a", 1),
			tok(1, 0, "b", 2),
			tok(Token.EOF, 0, "<EOF>", 3)
		);
		CommonTokenStream ctsLb = new CommonTokenStream(new ListTokenSource(hiddenLead));
		ctsLb.fill();
		ctsLb.seek(2); // at "b"
		assertNull(ctsLb.LB(0)); // k == 0
		assertNull(ctsLb.LB(5)); // p - k < 0
		// LB(2) from p=2: step 1 finds index 1 ("a"), step 2 calls previousTokenOnChannel(0, 0) -> -1, exits while via i>0 false!
		assertNull(ctsLb.LB(2));

		// 2. CommonTokenStream.ltOneSlow when tokens != fastTokens (L297) & getNumberOfOnChannelTokens without EOF (L437)
		CommonTokenStream ctsArr = new CommonTokenStream(new ListTokenSource(hiddenLead)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, ctsArr.LT(1).getType());
		ctsArr.cachedLT1 = null;
		ctsArr.p = 99; // >= tokens.size() -> L297 false2
		assertNotNull(ctsArr.ltOneSlow());
		// Custom list with no EOF -> L437 loop exits naturally
		CommonTokenStream ctsNoEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			{
				this.tokens = new ArrayList<Token>(Arrays.<Token>asList(tok(1, 0, "a", 0), tok(2, 1, " ", 1)));
				this.fetchedEOF = true;
				this.p = 0;
			}
			@Override public void fill() { }
		};
		assertEquals(1, ctsNoEof.getNumberOfOnChannelTokens());

		// 3. CommonTokenStream.nextOnChannel & nextOnChannelIndexAndType edges (L341, L390, L395, L397, L400, L406, L410-413)
		CommonTokenStream ctsHidEof = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0),
			tok(Token.EOF, 1, "<EOF>", 1) // EOF on hidden channel!
		)));
		ctsHidEof.fill();
		assertEquals(Token.EOF, ctsHidEof.nextOnChannel(0).getType()); // L341 EOF on hidden channel
		long hidEofPacked = ctsHidEof.nextOnChannelIndexAndType(0);
		assertEquals(Token.EOF, (int) hidEofPacked); // L390 EOF on hidden channel
		assertEquals(-1L, ctsHidEof.nextOnChannelIndexAndType(1)); // L395 next == sz && fetchedEOF
		assertEquals(-1L, ctsHidEof.nextOnChannelIndexAndType(5)); // L395 next > sz

		// Custom TokenFactory makes isDirectPackedRuntimeReady() == false (L397 false2)
		ActionLexer customFacLex = new ActionLexer(atn, CharStreams.fromString("aa"), null);
		customFacLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsCustomFac = new CommonTokenStream(customFacLex);
		assertEquals(1, ctsCustomFac.LT(1).getType());
		assertTrue(ctsCustomFac.nextOnChannelIndexAndType(0) >= 0L);

		// Lexer action emits non-CommonToken (ReadOnlyToken) for both non-EOF and EOF -> hits L400 false, L410-413!
		ActionLexer customTokLex = new ActionLexer(atn, bytesStream("xy"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					lex.setToken(new ReadOnlyToken(3, 0, "custom-x", 99));
				}
				else {
					lex.setToken(new ReadOnlyToken(Token.EOF, 0, "<custom-EOF>", 99));
				}
			}
		});
		CommonTokenStream ctsCustomTok = new CommonTokenStream(customTokLex);
		assertEquals(-1L, ctsCustomTok.nextOnChannelIndexAndType(-1)); // x -> non-CommonToken non-EOF (L400 false, L410 false, L413)
		assertEquals(-1L, ctsCustomTok.nextOnChannelIndexAndType(0));  // y -> non-CommonToken EOF (L400 false, L410 true, L411, L413)
		assertTrue(ctsCustomTok.fetchedEOF);

		// CommonToken with mismatched index in nextOnChannelIndexAndType (L406 ct.index != lastIdx)
		ActionLexer badIdxLex = new ActionLexer(atn, bytesStream("x"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				CommonToken bad = new CommonToken(3, "x");
				bad.setTokenIndex(777); // overwritten by nextOnChannelFrontier only if CommonToken? No, check!
				lex.setToken(bad);
			}
		});
		CommonTokenStream ctsBadIdx = new CommonTokenStream(badIdxLex);
		assertTrue(ctsBadIdx.nextOnChannelIndexAndType(-1) >= 0L);

		// LB(3) from p=4 on [hid, hid, hid, on, on]: step 1 i=3, step 2 i=-1 (n=3 <= 3 && i <= 0 -> exits via i > 0 false!)
		CommonTokenStream ctsLb2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(2, 1, " ", 0), tok(2, 1, " ", 1), tok(2, 1, " ", 2),
			tok(1, 0, "a", 3), tok(1, 0, "b", 4), tok(Token.EOF, 0, "<EOF>", 5))));
		ctsLb2.fill();
		ctsLb2.seek(4);
		assertNull(ctsLb2.LB(3));

		// BufferedTokenStream L321 (tokens != fastTokens with p in [0, fastTokens.size)) and L732 (fetchedEOF == true with p == -1)
		BufferedTokenStream bSwapList = new BufferedTokenStream(new ListTokenSource(hiddenLead));
		bSwapList.fastTokens.appendFast(tok(1, 0, "a", 0));
		bSwapList.tokens = new ArrayList<Token>(Collections.<Token>singletonList(tok(1, 0, "a", 0)));
		bSwapList.p = 0;
		assertEquals(1, bSwapList.laOneSlow());
		BufferedTokenStream bPrefetched = new BufferedTokenStream(new ListTokenSource(hiddenLead));
		bPrefetched.fetchedEOF = true;
		bPrefetched.fill(); // L732 !fetchedEOF false!

		// 4. TokenStreamCursor: fetchBatch non-WritableToken (L95 via fill), prepareConsumeUncached (L221), laSlow (L282), ltSlowBuffered (L379)
		BufferedTokenStream bRo = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new ReadOnlyToken(1, 0, "ro", 0), new ReadOnlyToken(Token.EOF, 0, "<EOF>", 1))));
		bRo.fill(); // fetchBatch L95 non-WritableToken!
		assertEquals(1, bRo.LA(1));
		assertEquals(1, TokenStreamCursor.laSlow(bRo, 1)); // L282
		assertNull(bRo.LT(-2)); // L379 k != -1
		bRo.p = 1;
		bRo.cachedLTMinus1 = null;
		assertEquals(1, bRo.LT(-1).getType()); // L379 cachedLTMinus1 == null

		// prepareConsumeUncached when fetchedEOF == true && p == sz - 1 vs fetchedEOF == false && p >= sz
		BufferedTokenStream bCons = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(Token.EOF, 0, "<EOF>", 1))));
		bCons.fill();
		bCons.p = 1; // at EOF, fetchedEOF == true, p == sz - 1
		bCons.cachedLT1 = null;
		try { bCons.consume(); fail(); } catch (IllegalStateException expected) {}

		BufferedTokenStream bEmpty = new BufferedTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		bEmpty.fetchedEOF = true;
		bEmpty.p = 0; // sz == 0
		try { TokenStreamCursor.laSlow(bEmpty, Integer.MAX_VALUE); fail(); } catch (IndexOutOfBoundsException expected) {} // L312 sz == 0
		try { TokenStreamCursor.laSlow(bEmpty, 2); fail(); } catch (IndexOutOfBoundsException expected) {} // L321 sz == 0
		try { TokenStreamCursor.ltSlowBuffered(bEmpty, 2); fail(); } catch (IndexOutOfBoundsException expected) {} // L393 sz == 0
		bEmpty.p = -2;
		try { TokenStreamCursor.laSlow(bEmpty, 2); fail(); } catch (IndexOutOfBoundsException expected) {} // L316 idx < 0
		// laSlow k < 0 with idx >= list.size (L303 false)
		bEmpty.p = 5;
		try { TokenStreamCursor.laSlow(bEmpty, -1); fail(); } catch (IndexOutOfBoundsException expected) {}

		// CommonTokenStream laSlow with empty fetchedEOF stream -> L341
		CommonTokenStream ctsEmpty = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsEmpty.fetchedEOF = true;
		ctsEmpty.p = 0;
		try { TokenStreamCursor.laSlow(ctsEmpty, 2); fail(); } catch (IndexOutOfBoundsException expected) {} // L341
		// ltOneCommonColdSlow with empty fetchedEOF stream (L404, L409, L414)
		try { ctsEmpty.LT(1); fail(); } catch (IndexOutOfBoundsException expected) {}
		ctsEmpty.p = -2;
		try { ctsEmpty.LT(1); fail(); } catch (IndexOutOfBoundsException expected) {}

		// ltSlowBuffered with k == -1, cachedLTMinus1 != null, cursorMode != MODE_BUFFERED_BASE (L379 false3)
		BufferedTokenStream bSub = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(2, 0, "b", 1), tok(Token.EOF, 0, "<EOF>", 2)
		))) {
			@Override protected int adjustSeekIndex(int i) { return i; }
		};
		bSub.consume();
		bSub.cachedLTMinus1 = tok(1, 0, "a", 0);
		assertEquals("a", bSub.LT(-1).getText());
	}

	@Test
	public void testCommonTokenStreamCursorFrontierAdvanceAndLookaheadBranches() {
		ATN atn = buildActionLexerAtn();

		// 1. advanceNonEOF (L224, L249, L253-254, L258-259):
		//    Using 8-bit CodePointCharStream skips scanAsciiToken and enters matchAndPrepare directly.
		//    Action 0 ('x') sets _text = "override"; Action 1 ('y') sets _type = Token.EOF on hidden channel 1!
		ActionLexer lexOverrideAndEof = new ActionLexer(atn, bytesStream("axy"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					lex.setText("override");
				}
				else {
					lex.setChannel(1);
					lex.setType(Token.EOF);
				}
			}
		});
		CommonTokenStream ctsAdv = new CommonTokenStream(lexOverrideAndEof);
		assertEquals(1, ctsAdv.LT(1).getType());
		ctsAdv.consume(); // advances to 'x' -> hits L253-254 (_text != null)
		assertEquals("override", ctsAdv.LT(1).getText());
		ctsAdv.consume(); // advances to 'y' -> hits L249 (tokCh != ch && type == EOF) and L258-259 (type == EOF -> fetchedEOF)
		assertEquals(Token.EOF, ctsAdv.LT(1).getType());
		assertTrue(ctsAdv.fetchedEOF);

		// Also advanceNonEOF on non-default channel (ch == 1, String stream -> L224 false1)
		ActionLexer lexCh1 = new ActionLexer(atn, CharStreams.fromString("   "), null);
		CommonTokenStream ctsCh1 = new CommonTokenStream(lexCh1, 1);
		assertEquals(2, ctsCh1.LT(1).getType());
		ctsCh1.consume();
		assertEquals(2, ctsCh1.LT(1).getType());

		// 2. advanceNonEOF & advanceNonEOFSlow (L224 rawInput==null, L281, L344-346, L357, L370):
		ActionLexer nullInAdvLex = new ActionLexer(atn, null, null);
		CommonTokenStream ctsNullInAdv = new CommonTokenStream(nullInAdvLex);
		ctsNullInAdv.p = -1;
		try {
			ctsNullInAdv.consumeNonEOF(tok(1, 0, "a", 0)); // L224 rawInput == null -> throws in nextTokenSlow!
			fail("expected IllegalStateException for null lexer input");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("non-null"));
		}

		CommonTokenStream ctsNullSlot = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(1, 0, "b", 1), tok(Token.EOF, 0, "<EOF>", 2))));
		ctsNullSlot.fill();
		ctsNullSlot.fastTokens.set(1, null); // forces object mode + null at slot 1
		ctsNullSlot.p = 0;
		ctsNullSlot.cachedLT1 = ctsNullSlot.fastTokens.get(0);
		try {
			ctsNullSlot.consumeNonEOF(ctsNullSlot.fastTokens.get(0)); // hits advanceNonEOFSlow L344-346 -> consumeSuper NPE on null slot!
			fail("expected NullPointerException on null token slot");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		// Packed-mode nextOnChannelIndexAndTypeCold with fastPackedLexer != null && !isDirectPackedRuntimeReady() (L471 false2)
		ActionLexer notReadyPackedLex = new ActionLexer(atn, bytesStream("a"), null);
		notReadyPackedLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsNotReadyPacked = new CommonTokenStream(notReadyPackedLex);
		ctsNotReadyPacked.fastTokens.appendPacked(notReadyPackedLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertTrue(ctsNotReadyPacked.nextOnChannelIndexAndType(0) >= 0L);

		// Non-CommonToken hidden followed by non-CommonToken EOF on hidden channel (L357)
		CommonTokenStream ctsRoSlow = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0),
			new ReadOnlyToken(2, 1, " ", 1),
			new ReadOnlyToken(Token.EOF, 1, "<EOF>", 2)
		)));
		ctsRoSlow.fill();
		ctsRoSlow.p = 0;
		ctsRoSlow.cachedLT1 = ctsRoSlow.fastTokens.get(0);
		ctsRoSlow.consume();
		assertEquals(Token.EOF, ctsRoSlow.LT(1).getType());

		// advanceNonEOFSlow L370: trailing buffered hidden tokens, !fetchedEOF, fastPackedLexer with custom factory (not runtimeReady)
		ActionLexer notReadyLex = new ActionLexer(atn, CharStreams.fromString("a"), null);
		notReadyLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsNotReady = new CommonTokenStream(notReadyLex);
		ctsNotReady.fastTokens.appendFast(tok(1, 0, "init", 0));
		ctsNotReady.fastTokens.appendFast(tok(2, 1, " ", 1));
		ctsNotReady.p = 0;
		ctsNotReady.cachedLT1 = ctsNotReady.fastTokens.get(0);
		ctsNotReady.consume(); // scans past hidden slot 1 -> !fetchedEOF -> L370 false2 -> pullNextOnChannelFrontierObject
		assertEquals(1, ctsNotReady.LT(1).getType());

		// 3. nextOnChannelIndexAndTypeCold (L440, L449, L455, L471-478, L485, L505):
		//    Object-mode buffered tokens all hidden (L440 exit -> L455 -> fetch), plus hidden EOF (L449)
		CommonTokenStream ctsColdObj = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(2, 1, " ", 1), tok(1, 0, "b", 2), tok(Token.EOF, 0, "<EOF>", 3))));
		ctsColdObj.fastTokens.appendFast(tok(1, 0, "a", 0));
		ctsColdObj.fastTokens.appendFast(tok(2, 1, " ", 1));
		// afterIndex = 0, next = 1, sz = 2 -> slot 1 is hidden, loop exits (L440/L455), pulls from ListTokenSource!
		assertTrue(ctsColdObj.nextOnChannelIndexAndType(0) >= 0L);

		// Object-mode buffered ReadOnlyToken EOF on hidden channel (L449, L505)
		CommonTokenStream ctsColdRo = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsColdRo.fastTokens.appendFast(tok(1, 0, "a", 0));
		ctsColdRo.fastTokens.appendFast(new ReadOnlyToken(2, 1, " ", 1));
		ctsColdRo.fastTokens.appendFast(new ReadOnlyToken(Token.EOF, 1, "<EOF>", 2));
		ctsColdRo.fetchedEOF = true;
		assertEquals(-1L, ctsColdRo.nextOnChannelIndexAndType(0)); // L449 EOF matched, packMaterializedToken -> -2L -> -1L
		assertEquals(-1L, CommonTokenStreamCursor.packSlotIfValid(ctsColdRo.fastTokens, 1)); // L505 false

		// Packed-mode nextOnChannelIndexAndTypeCold where lexer flips !isDirectPackedTokenEligible() mid-loop (L471-478):
		// iter 1 appends hidden 'x' and flips factory so iter 2 hits !isDirectPackedTokenEligible() -> returns CommonToken 'a'.
		ActionLexer flipLex2 = new ActionLexer(atn, bytesStream("xa"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				lex.setChannel(1); // hidden so loop continues to iter 2!
				lex.setTokenFactory(new CommonTokenFactory(true)); // flips isDirectPackedTokenEligible() -> false!
			}
		});
		CommonTokenStream ctsFlip2 = new CommonTokenStream(flipLex2);
		ctsFlip2.fastTokens.appendPacked(flipLex2._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		long flippedHit = ctsFlip2.nextOnChannelIndexAndType(0);
		assertTrue("Expected valid packed hit after mid-loop eligibility flip", flippedHit >= 0L);
		assertEquals(1, (int) flippedHit);

		// Same mid-loop flip returning a non-CommonToken (L478 false!)
		ActionLexer flipLexRo = new ActionLexer(atn, bytesStream("xy"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				if (actionIndex == 0) {
					lex.setChannel(1);
					lex.setTokenFactory(new CommonTokenFactory(true));
				}
				else {
					lex.setToken(new ReadOnlyToken(4, 0, "ro-y", 0));
				}
			}
		});
		CommonTokenStream ctsFlipRo = new CommonTokenStream(flipLexRo);
		ctsFlipRo.fastTokens.appendPacked(flipLexRo._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(-1L, ctsFlipRo.nextOnChannelIndexAndType(0)); // L478 packed < 0 -> -1L

		// Packed-mode nextOnChannelIndexAndTypeCold with discardOffChannelTokens=true (L485 discardOff true)
		ActionLexer discLex = new ActionLexer(atn, bytesStream(" a"), null);
		CommonTokenStream ctsDisc = new CommonTokenStream(discLex);
		ctsDisc.setDiscardOffChannelTokens(true);
		ctsDisc.fastTokens.appendPacked(discLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		assertEquals(1, (int) ctsDisc.nextOnChannelIndexAndType(0));

		// 4. pullNextMatchIndexFrontier (L112, L125, L132-135) & ltForwardFast (L555, L586-587, L593, L601, L608, L619):
		//    a) ltCommonSlow with p >= fastTokens.size (L555 false5)
		CommonTokenStream ctsPastP = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok(1, 0, "a", 0), tok(Token.EOF, 0, "<EOF>", 1))));
		ctsPastP.fill();
		ctsPastP.p = 2;
		assertNull(ctsPastP.LT(2));

		//    b) ltForwardFast L586-587 (fetchedEOF == true with only hidden tokens after p)
		CommonTokenStream ctsFwdEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsFwdEof.fastTokens.appendFast(tok(1, 0, "a", 0));
		ctsFwdEof.fastTokens.appendFast(tok(2, 1, " ", 1));
		ctsFwdEof.fetchedEOF = true;
		ctsFwdEof.p = 0;
		assertEquals("a", ctsFwdEof.LT(2).getText());

		//    c) ltForwardFast packed mode + object mode with mid-loop eligibility flip (L593, L601, L608, L619)
		ActionLexer fwdPackedLex = new ActionLexer(atn, bytesStream(" xaa"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				lex.setTokenFactory(new CommonTokenFactory(true)); // flips eligible -> false after 'x'
			}
		});
		CommonTokenStream ctsFwdPacked = new CommonTokenStream(fwdPackedLex);
		ctsFwdPacked.fastTokens.appendPacked(fwdPackedLex._tokenFactorySourcePair, 1, 0, 0, 0, 1, 0, null);
		ctsFwdPacked.p = 0;
		assertEquals(1, ctsFwdPacked.LT(4).getType()); // hits L593 exit via !eligible, L619 false!

		// Packed mode with discardOff=true & hidden tokens (L601 discardOff true and false)
		ActionLexer fwdDiscLex = new ActionLexer(atn, bytesStream(" a a a"), null);
		CommonTokenStream ctsFwdDisc = new CommonTokenStream(fwdDiscLex);
		ctsFwdDisc.setDiscardOffChannelTokens(true);
		ctsFwdDisc.fastTokens.appendPacked(fwdDiscLex._tokenFactorySourcePair, 1, 0, 0, 0, 1, 0, null);
		ctsFwdDisc.p = 0;
		assertEquals(1, ctsFwdDisc.LT(3).getType());

		// Object mode ltForwardFast mid-loop eligibility flip (L608 false2, L619 false)
		ActionLexer fwdObjLex = new ActionLexer(atn, bytesStream("xaa"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		});
		CommonTokenStream ctsFwdObj = new CommonTokenStream(fwdObjLex);
		ctsFwdObj.fastTokens.appendFast(tok(1, 0, "init", 0));
		ctsFwdObj.p = 0;
		assertEquals(1, ctsFwdObj.LT(4).getType());

		//    d) pullNextMatchIndexFrontier (L112, L125, L132-135) in packed mode & object mode
		ActionLexer pullPackedLex = new ActionLexer(atn, bytesStream("xa"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				lex.setChannel(1);
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		});
		CommonTokenStream ctsPullPacked = new CommonTokenStream(pullPackedLex);
		ctsPullPacked.fastTokens.appendPacked(pullPackedLex._tokenFactorySourcePair, 2, 1, 0, 0, 1, 0, null);
		int idxPacked = CommonTokenStreamCursor.pullNextMatchIndex(ctsPullPacked, ctsPullPacked.fastTokens, 2, 0);
		assertEquals(2, idxPacked);

		ActionLexer pullObjLex = new ActionLexer(atn, bytesStream("xaaa"), new ActionCallback() {
			@Override
			public void run(ActionLexer lex, int actionIndex) {
				lex.setTokenFactory(new CommonTokenFactory(true));
			}
		});
		CommonTokenStream ctsPullObj = new CommonTokenStream(pullObjLex);
		ctsPullObj.fastTokens.appendFast(tok(1, 0, "init", 0));
		// startIdx = 3 > list.size (1): iter 1 gets 'x' (lastIdx=1 < 3 -> L132 false!), flips eligible -> L125 exit!
		int idxObj = CommonTokenStreamCursor.pullNextMatchIndex(ctsPullObj, ctsPullObj.fastTokens, 3, 0);
		assertEquals(3, idxObj);
	}
}
