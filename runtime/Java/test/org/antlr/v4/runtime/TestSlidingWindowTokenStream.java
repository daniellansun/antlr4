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
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive tests for {@link SlidingWindowTokenStream} and
 * {@link SlidingWindowTokenSupport} ({@code F24b}).
 */
public class TestSlidingWindowTokenStream {
	/** Synthetic streaming TokenSource with configurable hidden-channel density. */
	private static final class SyntheticSource implements TokenSource {
		private final int total;
		private final int hiddenPeriod;
		private final int customChannelPeriod;
		private final String sourceName;
		private int next;

		SyntheticSource(int total, int hiddenPeriod, int customChannelPeriod, String sourceName) {
			this.total = total;
			this.hiddenPeriod = hiddenPeriod;
			this.customChannelPeriod = customChannelPeriod;
			this.sourceName = sourceName;
		}

		@Override
		public Token nextToken() {
			if (next >= total) {
				return new CommonToken(Token.EOF, "<EOF>");
			}
			int i = next++;
			int ch = Token.DEFAULT_CHANNEL;
			if (hiddenPeriod > 0 && (i % hiddenPeriod) == 0) {
				ch = Token.HIDDEN_CHANNEL;
			}
			else if (customChannelPeriod > 0 && (i % customChannelPeriod) == 0) {
				ch = 2;
			}
			CommonToken t = new CommonToken((i % 7) + 1, "t" + i);
			t.setChannel(ch);
			return t;
		}

		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public CharStream getInputStream() { return null; }
		@Override public String getSourceName() { return sourceName; }
		@Override public TokenFactory getTokenFactory() { return CommonTokenFactory.DEFAULT; }
		@Override public void setTokenFactory(TokenFactory factory) { }
	}

	private static Token[] makeTokens(int count, int channel) {
		Token[] arr = new Token[count];
		for (int i = 0; i < count; i++) {
			CommonToken t = new CommonToken((i % 5) + 1, "k" + i);
			t.setChannel(channel);
			arr[i] = t;
		}
		return arr;
	}

	private static void consume(TokenStream s, int count) {
		for (int i = 0; i < count; i++) {
			s.consume();
		}
	}

	/**
	 * Minimal real-world-style lexer ATN with:
	 * <pre>
	 * T_ID (1): [a-z]+
	 * T_NUM (2): [0-9]+
	 * T_SEMI (3): ';'
	 * T_EQ (4): '='
	 * T_WS (5): ' ' -> skip
	 * T_HID (6): '#' -> channel(HIDDEN)
	 * T_NL (7): '\n' -> channel(2)
	 * T_MORE (8): '!' -> more
	 * T_ACT (9): '@' { action } -> channel(HIDDEN) (or custom)
	 * </pre>
	 */
	private static ATN buildRichLexerAtn(boolean actionOnHidden, boolean actionOverridesText) {
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState tokensStart = new TokensStartState();
		tokensStart.ruleIndex = -1;
		atn.addState(tokensStart);

		List<RuleStartState> starts = new ArrayList<>();
		List<RuleStopState> stops = new ArrayList<>();
		List<Integer> types = new ArrayList<>();
		List<LexerAction> actions = new ArrayList<>();

		// Rule 0: ID [a-z]+
		addPlusRangeRule(atn, tokensStart, starts, stops, types, 1, 'a', 'z');
		// Rule 1: NUM [0-9]+
		addPlusRangeRule(atn, tokensStart, starts, stops, types, 2, '0', '9');
		// Rule 2: SEMI ';'
		addAtomRule(atn, tokensStart, starts, stops, types, 3, ';', -1);
		// Rule 3: EQ '='
		addAtomRule(atn, tokensStart, starts, stops, types, 4, '=', -1);
		// Rule 4: WS ' ' -> skip
		actions.add(LexerSkipAction.INSTANCE);
		addAtomRule(atn, tokensStart, starts, stops, types, 5, ' ', actions.size() - 1);
		// Rule 5: HID '#' -> channel(HIDDEN)
		actions.add(new LexerChannelAction(Token.HIDDEN_CHANNEL));
		addAtomRule(atn, tokensStart, starts, stops, types, 6, '#', actions.size() - 1);
		// Rule 6: NL '\n' -> channel(2)
		actions.add(new LexerChannelAction(2));
		addAtomRule(atn, tokensStart, starts, stops, types, 7, '\n', actions.size() - 1);
		// Rule 7: MORE '!' -> more
		actions.add(LexerMoreAction.INSTANCE);
		addAtomRule(atn, tokensStart, starts, stops, types, 8, '!', actions.size() - 1);
		// Rule 8: ACT '@' { custom action }
		actions.add(new LexerCustomAction(8, 0));
		addAtomRule(atn, tokensStart, starts, stops, types, 9, '@', actions.size() - 1);
		// Rule 9: CH2_ACT '$' -> custom action 1 (triggers factory swap on hidden)
		actions.add(new LexerCustomAction(9, 1));
		addAtomRule(atn, tokensStart, starts, stops, types, 10, '$', actions.size() - 1);

		atn.ruleToStartState = starts.toArray(new RuleStartState[0]);
		atn.ruleToStopState = stops.toArray(new RuleStopState[0]);
		atn.ruleToTokenType = new int[types.size()];
		for (int i = 0; i < types.size(); i++) {
			atn.ruleToTokenType[i] = types.get(i);
		}
		atn.lexerActions = actions.toArray(new LexerAction[0]);
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}

	private static void addPlusRangeRule(ATN atn, TokensStartState ts, List<RuleStartState> starts,
										 List<RuleStopState> stops, List<Integer> types, int type, int lo, int hi)
	{
		int r = starts.size();
		RuleStartState start = new RuleStartState();
		PlusBlockStartState blk = new PlusBlockStartState();
		BasicState mid = new BasicState();
		BlockEndState blkEnd = new BlockEndState();
		PlusLoopbackState loop = new PlusLoopbackState();
		LoopEndState end = new LoopEndState();
		RuleStopState stop = new RuleStopState();
		ATNState[] all = { start, blk, mid, blkEnd, loop, end, stop };
		for (ATNState s : all) {
			s.ruleIndex = r;
			atn.addState(s);
		}
		start.stopState = stop;
		blk.loopBackState = loop;
		blk.endState = blkEnd;
		blkEnd.startState = blk;
		end.loopBackState = loop;
		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new RangeTransition(mid, lo, hi));
		mid.addTransition(new EpsilonTransition(blkEnd));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(stop));
		ts.addTransition(new EpsilonTransition(start));
		starts.add(start);
		stops.add(stop);
		types.add(type);
	}

	private static void addAtomRule(ATN atn, TokensStartState ts, List<RuleStartState> starts,
									List<RuleStopState> stops, List<Integer> types, int type, int ch, int actionIdx)
	{
		int r = starts.size();
		RuleStartState start = new RuleStartState();
		BasicState mid = new BasicState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = r;
		mid.ruleIndex = r;
		stop.ruleIndex = r;
		atn.addState(start);
		atn.addState(mid);
		atn.addState(stop);
		start.stopState = stop;
		start.addTransition(new AtomTransition(mid, ch));
		if (actionIdx >= 0) {
			BasicState afterAct = new BasicState();
			afterAct.ruleIndex = r;
			atn.addState(afterAct);
			mid.addTransition(new ActionTransition(afterAct, r, actionIdx, false));
			afterAct.addTransition(new EpsilonTransition(stop));
		}
		else {
			mid.addTransition(new EpsilonTransition(stop));
		}
		ts.addTransition(new EpsilonTransition(start));
		starts.add(start);
		stops.add(stop);
		types.add(type);
	}

	/** Test lexer using {@link #buildRichLexerAtn} without overriding nextToken/emit lifecycle. */
	private static final class RichLexer extends Lexer {
		private final ATN atn;
		private final boolean actionSetsText;
		private final boolean actionSwapsFactoryOnDollar;

		RichLexer(ATN atn, CharStream input, boolean actionSetsText, boolean actionSwapsFactoryOnDollar) {
			super(input);
			this.atn = atn;
			this.actionSetsText = actionSetsText;
			this.actionSwapsFactoryOnDollar = actionSwapsFactoryOnDollar;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[] { "ID","NUM","SEMI","EQ","WS","HID","NL","MORE","ACT","SWP" }; }
		@Override public String getGrammarFileName() { return "Rich.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
			if (actionIndex == 0 && actionSetsText) {
				setText("CUSTOM_AT");
			}
			else if (actionIndex == 1 && actionSwapsFactoryOnDollar) {
				setChannel(Token.HIDDEN_CHANNEL);
				setTokenFactory(new CommonTokenFactory(true));
			}
		}
	}

	@Test
	public void constructorsGettersSettersAndValidation() {
		try {
			new SlidingWindowTokenStream(null);
			fail("null tokenSource must throw NPE");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		TokenSource named = new SyntheticSource(5, 0, 0, "file.java");
		SlidingWindowTokenStream s1 = new SlidingWindowTokenStream(named);
		assertSame(named, s1.getTokenSource());
		assertEquals("file.java", s1.getSourceName());
		assertEquals(Token.DEFAULT_CHANNEL, s1.getChannel());
		assertTrue(s1.isDiscardOffChannelTokens());
		assertEquals(0, s1.index());
		assertEquals(0, s1.getBaseIndex());
		assertEquals(0, s1.getBufferedTokenCount());

		s1.setDiscardOffChannelTokens(false);
		assertFalse(s1.isDiscardOffChannelTokens());
		assertEquals(1, s1.LA(1));
		try {
			s1.setDiscardOffChannelTokens(true);
			fail("setDiscardOffChannelTokens after fetch must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}

		SlidingWindowTokenStream s2 = new SlidingWindowTokenStream(new SyntheticSource(2, 0, 0, ""), 2);
		assertEquals(2, s2.getChannel());
		assertTrue(s2.isDiscardOffChannelTokens());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s2.getSourceName());

		SlidingWindowTokenStream s3 = new SlidingWindowTokenStream(new SyntheticSource(2, 0, 0, null), 1, false);
		assertEquals(1, s3.getChannel());
		assertFalse(s3.isDiscardOffChannelTokens());
		assertEquals(IntStream.UNKNOWN_SOURCE_NAME, s3.getSourceName());

		try {
			s1.size();
			fail("size() must throw UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void multiPageWraparoundEvictionGrowAndShrink() {
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(5000, 0, 0, "soak"));
		// Stream 2000 tokens without marks: ring stays at initial capacity 4 and wraps around repeatedly
		for (int i = 0; i < 2000; i++) {
			Token t = s.LT(1);
			assertEquals("t" + i, t.getText());
			assertEquals(i, t.getTokenIndex());
			assertEquals(i, s.index());
			s.consume();
			assertTrue("buffered count must stay <= 256 without marks", s.getBufferedTokenCount() <= 256);
			assertEquals(4, s.ringCapacity());
			assertEquals((i + 1) & ~255, s.getBaseIndex());
		}
		assertEquals("t1999", s.LT(-1).getText());

		// Pin at 2000 with mark(), consume 2100 tokens -> 10 pages -> ring grows 4 -> 8 -> 16
		int baseBeforeMark = s.getBaseIndex();
		int m = s.mark();
		consume(s, 2100);
		assertEquals(baseBeforeMark, s.getBaseIndex());
		assertTrue("ring must have grown to >= 16", s.ringCapacity() >= 16);
		assertEquals("t2000", s.get(2000).getText());

		// Release mark -> immediate eviction & shrink straight back to 4
		s.release(m);
		assertEquals(4100 & ~255, s.getBaseIndex());
		assertEquals(4, s.ringCapacity());
		assertTrue(s.getBufferedTokenCount() <= 256);
		assertEquals("t4100", s.LT(1).getText());
		assertEquals("t4099", s.LT(-1).getText());

		// Partial shrink: grow to 32 (17 pages), release with 5 live pages -> shrinks 32 -> 16
		SlidingWindowTokenStream s2 = new SlidingWindowTokenStream(new SyntheticSource(5000, 0, 0, "shrink"));
		int mOuter = s2.mark();
		s2.LT(17 * 256);
		assertEquals(32, s2.ringCapacity());
		consume(s2, 12 * 256); // 5 pages remaining ahead of currentIndex
		s2.release(mOuter);
		assertEquals(16, s2.ringCapacity());

		// doubledCapacity boundary & overflow checks
		assertEquals(8, SlidingWindowTokenSupport.doubledCapacity(4, 16));
		assertEquals(15, SlidingWindowTokenSupport.doubledCapacity(10, 15));
		try {
			SlidingWindowTokenSupport.doubledCapacity(16, 16);
			fail("expected OutOfMemoryError on capacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void nestedMarksSeekAndLtMinus1RecoveryAcrossEvictions() {
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(2000, 0, 0, "marks"));
		// Advance right onto page 1 boundary (index 256): page 0 [0..255] is evicted!
		consume(s, 256);
		assertEquals(256, s.getBaseIndex());
		assertEquals("t255", s.LT(-1).getText());

		// Mark at evicted page boundary 256, consume across page 2, seek back to 256 -> LT(-1) == t255!
		int m1 = s.mark();
		consume(s, 300); // index 556
		assertEquals(256, s.getBaseIndex());
		assertEquals("t555", s.LT(-1).getText());

		int m2 = s.mark(); // at 556
		consume(s, 20); // index 576
		// Seek to outer mark (non-top markStack entry) while m2 is still active!
		s.seek(256);
		assertEquals("t256", s.LT(1).getText());
		assertEquals("t255", s.LT(-1).getText());
		// Seek to inner mark 556
		s.seek(556);
		assertEquals("t556", s.LT(1).getText());
		assertEquals("t555", s.LT(-1).getText());
		// Seek to non-mark index > base (560)
		s.seek(560);
		assertEquals("t560", s.LT(1).getText());
		assertEquals("t559", s.LT(-1).getText());
		// Seek back to 256 and release both marks
		s.seek(256);
		s.release(m2);
		s.release(m1);
		assertEquals("t255", s.LT(-1).getText());

		// With markDepth == 0, consume to 260 (still in page 1, base==256), seek back to 256 -> lastTokenAtBase!
		consume(s, 4);
		assertEquals(256, s.getBaseIndex());
		s.seek(256);
		assertEquals("t256", s.LT(1).getText());
		assertEquals("t255", s.LT(-1).getText());

		// Seek to same index when cachedLT1 is null (right after consume at frontier)
		consume(s, 512); // now at 768, base=768, size=768, cachedLT1==null
		s.seek(768);
		assertEquals("t768", s.LT(1).getText());
		s.seek(768); // same index when cachedLT1 != null

		// Forward seek past current size & past EOF
		s.seek(1500);
		assertEquals("t1500", s.LT(1).getText());
		assertEquals("t1499", s.LT(-1).getText());
		assertEquals(1500 & ~255, s.getBaseIndex());
		s.seek(99999);
		assertEquals(Token.EOF, s.LA(1));
		assertEquals("t1999", s.LT(-1).getText());

		// Non-monotone nested marks: mOuter at 300, seek backward to 100, mInner at 100, consume to 400
		SlidingWindowTokenStream nm = new SlidingWindowTokenStream(new SyntheticSource(600, 0, 0, "nm"));
		int keep0 = nm.mark(); // pin 0
		consume(nm, 300);
		int mOuter = nm.mark(); // at 300
		nm.seek(100);
		int mInner = nm.mark(); // at 100 (< mOuter!)
		nm.release(mInner);
		nm.release(mOuter);
		nm.release(keep0);

		// Deep nested marks (> 16) grow markStack & markLastToken cleanly
		SlidingWindowTokenStream deep = new SlidingWindowTokenStream(new SyntheticSource(100, 0, 0, "deep"));
		int[] markers = new int[20];
		for (int i = 0; i < markers.length; i++) {
			markers[i] = deep.mark();
			deep.consume();
		}
		deep.seek(0);
		assertNull(deep.LT(-1));
		assertEquals("t0", deep.LT(1).getText());
		for (int i = markers.length - 1; i >= 0; i--) {
			deep.release(markers[i]);
		}

		// Invalid release markers
		try {
			deep.release(-1);
			fail("release with no active marks must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}
		int m = deep.mark();
		try {
			deep.release(m - 1);
			fail("release with wrong marker must throw");
		}
		catch (IllegalStateException expected) {
			assertNotNull(expected);
		}
		deep.release(m);
	}

	@Test
	public void hiddenChannelDiscardVsKeepAndLookbehindEdgeCases() {
		// Hidden-channel retain mode (discardOffChannelTokens == false):
		// leading 300 hidden tokens -> page 0 evicted with lastTokenAtBase == null!
		List<Token> toks = new ArrayList<>();
		toks.addAll(Arrays.asList(makeTokens(300, Token.HIDDEN_CHANNEL)));
		CommonToken on0 = new CommonToken(1, "ON0");
		toks.add(on0);
		toks.addAll(Arrays.asList(makeTokens(300, Token.HIDDEN_CHANNEL))); // hidden-only page 1!
		CommonToken on1 = new CommonToken(2, "ON1");
		toks.add(on1);
		toks.add(new CommonToken(3, "ON2"));
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(
			new ListTokenSource(toks), Token.DEFAULT_CHANNEL, false);

		assertSame(on0, s.LT(1));
		assertEquals(300, s.index());
		assertEquals(256, s.getBaseIndex());
		assertNull(s.LT(-1));
		assertNull(s.LT(-2)); // lastTokenAtBase == null proves no on-channel token before base!
		assertNull(s.LT(0));
		try {
			s.LA(0);
			fail("LA(0) must throw NPE like CommonTokenStream");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		assertSame(on1, s.LT(2));
		assertEquals("ON2", s.LT(3).getText());
		assertEquals(Token.EOF, s.LT(4).getType());
		assertEquals(Token.EOF, s.LT(99).getType());

		// Advance past ON0 across 300 hidden tokens -> page 1 evicted (has ON0 at idx 300), page 2 has hidden only
		s.consume();
		assertSame(on1, s.LT(1));
		assertSame(on0, s.LT(-1));
		assertEquals(601, s.index());
		assertEquals(512, s.getBaseIndex());
		// Seek to a hidden index 550 (in window >= 512) -> adjusts forward to 601 == currentIndex!
		s.seek(550);
		assertEquals(601, s.index());
		assertSame(on0, s.LT(-1));

		// Consume ON1 -> at ON2 (idx 602), LT(-1) == ON1, LT(-2) crosses evicted base -> UOE!
		s.consume();
		assertEquals("ON2", s.LT(1).getText());
		assertSame(on1, s.LT(-1));
		try {
			s.LT(-2);
			fail("lookbehind across evicted non-empty base must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// Seek to 601 -> recovers lastTokenAtBase (ON0) scanning past hidden indices 600..512!
		s.seek(601);
		assertSame(on1, s.LT(1));
		assertSame(on0, s.LT(-1));

		// Retain mode starting at base==0: backward lookbehind before start returns null, in-window succeeds
		SlidingWindowTokenStream sSmall = new SlidingWindowTokenStream(
			new ListTokenSource(Arrays.<Token>asList(
				new CommonToken(1, "A"),
				hiddenToken("H1"),
				new CommonToken(2, "B"),
				hiddenToken("H2"),
				new CommonToken(3, "C"))),
			Token.DEFAULT_CHANNEL, false);
		assertEquals("A", sSmall.LT(1).getText());
		sSmall.consume();
		sSmall.consume();
		assertEquals("C", sSmall.LT(1).getText());
		assertEquals("B", sSmall.LT(-1).getText());
		assertEquals("A", sSmall.LT(-2).getText());
		assertNull(sSmall.LT(-3));
		// Seek back to 2 (B) -> scans past H1 and recovers A
		sSmall.seek(2);
		assertEquals("B", sSmall.LT(1).getText());
		assertEquals("A", sSmall.LT(-1).getText());
		// Seek to 0 -> recovers null
		sSmall.seek(0);
		assertEquals("A", sSmall.LT(1).getText());
		assertNull(sSmall.LT(-1));
		// Seek past EOF -> clamps to EOF and recovers C
		sSmall.seek(50);
		assertEquals(Token.EOF, sSmall.LA(1));
		assertEquals("C", sSmall.LT(-1).getText());
		assertEquals(Token.EOF, sSmall.LT(2).getType());

		// Discard mode lookbehind edge cases (including Integer.MIN_VALUE and evicted target)
		SlidingWindowTokenStream d = new SlidingWindowTokenStream(new SyntheticSource(400, 0, 0, "d"));
		assertEquals("t0", d.LT(1).getText());
		assertNull(d.LT(-1));
		assertNull(d.LT(-5));
		assertNull(d.LT(Integer.MIN_VALUE));
		consume(d, 260);
		assertEquals("t258", d.LT(-2).getText());
		try {
			d.LT(-5); // target = 255 < base = 256
			fail("evicted lookbehind in discard mode must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
	}

	private static CommonToken hiddenToken(String text) {
		CommonToken t = new CommonToken(9, text);
		t.setChannel(Token.HIDDEN_CHANNEL);
		return t;
	}

	@Test
	public void emptyStreamEofGetAndGetTextContracts() {
		// Empty stream in both discard=true and discard=false
		for (boolean discard : new boolean[] { true, false }) {
			SlidingWindowTokenStream empty = new SlidingWindowTokenStream(new ListTokenSource(Collections.<Token>emptyList()), 0, discard);
			assertEquals(Token.EOF, empty.LA(1));
			assertEquals(Token.EOF, empty.LT(5).getType());
			assertNull(empty.LT(-1));
			try {
				empty.consume();
				fail("consume at EOF must throw");
			}
			catch (IllegalStateException expected) {
				assertNotNull(expected);
			}
			empty.seek(0);
			empty.seek(10);
			assertEquals(Token.EOF, empty.LA(1));
		}

		// Explicit lazyInit via LT(2), seek(), and mark() on fresh streams
		SlidingWindowTokenStream freshLt2 = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fl2"));
		assertEquals("t1", freshLt2.LT(2).getText());
		assertEquals(Token.EOF, freshLt2.LT(10).getType());
		assertEquals(Token.EOF, freshLt2.LT(20).getType()); // target >= size with fetchedEOF == true
		SlidingWindowTokenStream freshSeek = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fs"));
		freshSeek.seek(2);
		assertEquals("t2", freshSeek.LT(1).getText());
		SlidingWindowTokenStream freshMark = new SlidingWindowTokenStream(new SyntheticSource(5, 0, 0, "fm"));
		int fm = freshMark.mark();
		assertEquals("t0", freshMark.LT(1).getText());
		freshMark.release(fm);

		// get() and seek() exceptions
		SlidingWindowTokenStream s = new SlidingWindowTokenStream(new SyntheticSource(300, 0, 0, "g"));
		try {
			s.get(-1);
			fail("negative get must throw IAE");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		try {
			s.get(0); // size == 0 before init
			fail("unfetched get must throw IOOBE");
		}
		catch (IndexOutOfBoundsException expected) {
			assertNotNull(expected);
		}
		try {
			s.seek(-1);
			fail("negative seek must throw IAE");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		consume(s, 260);
		assertEquals("t260", s.LT(1).getText());
		assertEquals("t260", s.get(260).getText());
		try {
			s.get(0);
			fail("evicted get must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.seek(0);
			fail("evicted seek must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// getText overloads
		assertEquals("", s.getText());
		s.LT(50); // fetch through EOF (total 300 + EOF at 300)
		assertEquals("t260t261", s.getText(Interval.of(260, 261)));
		assertEquals("t299", s.getText(Interval.of(299, 300))); // stops before EOF
		assertEquals("", s.getText(Interval.of(-1, 260)));
		assertEquals("", s.getText(Interval.of(260, -1)));
		assertEquals("", s.getText(Interval.of(262, 261)));
		ParserRuleContext ctx = new ParserRuleContext();
		ctx.start = s.get(260);
		ctx.stop = s.get(261);
		assertEquals("t260t261", s.getText(ctx));
		assertEquals("t260t261", s.getText(s.get(260), s.get(261)));
		try {
			s.getText(s.get(260), "not-token");
			fail("non-token stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText("not", "tokens");
			fail("non-token start/stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText(Interval.of(0, 260));
			fail("evicted interval start must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
		try {
			s.getText(Interval.of(260, 999));
			fail("oob interval stop must throw UOE");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}

		// Non-WritableToken Token implementation
		final Token nonWritable = new Token() {
			@Override public String getText() { return "ro"; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return 0; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 1; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		SlidingWindowTokenStream ro = new SlidingWindowTokenStream(new ListTokenSource(Collections.singletonList(nonWritable)));
		assertSame(nonWritable, ro.LT(1));
		ro.consume();
		assertEquals(Token.EOF, ro.LA(1));
	}

	@Test
	public void lexerPairingsParityAcrossString8BitUnbufferedAndSlowPaths() throws IOException {
		ATN atn = buildRichLexerAtn(false, true);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 120; i++) {
			sb.append("foo = ").append(i).append("; # !x @ \n");
		}
		String sample = sb.toString();

		// Reference: CommonTokenStream (both discard=true and discard=false, channel=0 and channel=2)
		for (int channel : new int[] { Token.DEFAULT_CHANNEL, 2 }) {
			for (boolean discard : new boolean[] { true, false }) {
				List<String> expected = drainAll(
					new CommonTokenStream(new RichLexer(atn, CharStreams.fromString(sample), true, false), channel),
					discard);

				// 1. CodePointStringCharStream (CodePointFrontierScanner + runner)
				List<String> actualString = drainSliding(
					new SlidingWindowTokenStream(
						new RichLexer(atn, CharStreams.fromString(sample), true, false), channel, discard));
				assertEquals("String ch=" + channel + " discard=" + discard, expected, actualString);

				// 2. CodePoint8BitCharStream (CodePointLexerRunner)
				CharStream byteCs = CharStreams.fromStream(
					new ByteArrayInputStream(sample.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
				assertEquals(CodePointCharStream.CodePoint8BitCharStream.class, byteCs.getClass());
				List<String> actualBytes = drainSliding(
					new SlidingWindowTokenStream(new RichLexer(atn, byteCs, true, false), channel, discard));
				assertEquals("8Bit ch=" + channel + " discard=" + discard, expected, actualBytes);

				// 3. UnbufferedCharStream + CommonTokenFactory(true)
				RichLexer unbufLex = new RichLexer(atn, new UnbufferedCharStream(new StringReader(sample)), true, false);
				unbufLex.setTokenFactory(new CommonTokenFactory(true));
				List<String> actualUnbuf = drainSliding(
					new SlidingWindowTokenStream(unbufLex, channel, discard));
				assertEquals("Unbuffered ch=" + channel + " discard=" + discard, expected, actualUnbuf);
			}
		}

		// Mid-stream factory swap during hidden token triggers runner -> source fallback cleanly!
		String swapInput = "alpha $ beta ;";
		CharStream byteCs = CharStreams.fromStream(
			new ByteArrayInputStream(swapInput.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
		SlidingWindowTokenStream swapStream = new SlidingWindowTokenStream(
			new RichLexer(atn, byteCs, false, true), Token.DEFAULT_CHANNEL, true);
		List<String> swapActual = drainSliding(swapStream);
		assertEquals(Arrays.asList("1:0:alpha", "1:0:beta", "3:0:;"), swapActual);

		// Subclassed Lexer overriding nextToken (isDefaultPackedSubclass == false)
		Lexer customSub = new Lexer(CharStreams.fromString("abc ;")) {
			private final RichLexer delegate = new RichLexer(atn, CharStreams.fromString("abc ;"), false, false);
			@Override public Token nextToken() { return delegate.nextToken(); }
			@Override public String[] getRuleNames() { return delegate.getRuleNames(); }
			@Override public String getGrammarFileName() { return delegate.getGrammarFileName(); }
			@Override public ATN getATN() { return atn; }
		};
		assertEquals(Arrays.asList("1:0:abc", "3:0:;"), drainSliding(new SlidingWindowTokenStream(customSub)));

		// UnbufferedCharStream with default CommonTokenFactory (isDirectPackedRuntimeReady==true, !CodePointCharStream)
		RichLexer unbufDefaultLex = new RichLexer(atn, new UnbufferedCharStream(new StringReader("abc ;")), false, false);
		SlidingWindowTokenStream unbufDefaultSw = new SlidingWindowTokenStream(unbufDefaultLex);
		assertEquals(1, unbufDefaultSw.LA(1));
		unbufDefaultSw.consume();
		assertEquals(3, unbufDefaultSw.LA(1));
		unbufDefaultSw.consume();
		assertEquals(Token.EOF, unbufDefaultSw.LA(1));

		// Runner NEEDS_EMIT emitting Token.EOF via -> type(EOF) + finishCodePointSlowForPacked discarding hidden MORE
		ATN eofTypeAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState eofTs = new TokensStartState();
		eofTs.ruleIndex = -1;
		eofTypeAtn.addState(eofTs);
		List<RuleStartState> eStarts = new ArrayList<>();
		List<RuleStopState> eStops = new ArrayList<>();
		List<Integer> eTypes = new ArrayList<>();
		List<LexerAction> eActs = new ArrayList<>();
		addAtomRule(eofTypeAtn, eofTs, eStarts, eStops, eTypes, 1, 'a', -1);
		eActs.add(new org.antlr.v4.runtime.atn.LexerTypeAction(Token.EOF));
		addAtomRule(eofTypeAtn, eofTs, eStarts, eStops, eTypes, 2, 'z', eActs.size() - 1);
		eActs.add(LexerMoreAction.INSTANCE);
		addAtomRule(eofTypeAtn, eofTs, eStarts, eStops, eTypes, 3, '!', eActs.size() - 1);
		eActs.add(new LexerChannelAction(Token.HIDDEN_CHANNEL));
		addAtomRule(eofTypeAtn, eofTs, eStarts, eStops, eTypes, 4, '#', eActs.size() - 1);
		eofTypeAtn.ruleToStartState = eStarts.toArray(new RuleStartState[0]);
		eofTypeAtn.ruleToStopState = eStops.toArray(new RuleStopState[0]);
		eofTypeAtn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		eofTypeAtn.lexerActions = eActs.toArray(new LexerAction[0]);
		eofTypeAtn.defineMode("DEFAULT_MODE", eofTs);
		eofTypeAtn.clearDFA();
		// Input "!#az" on 8-bit stream: "!#" hits MORE->HIDDEN discarded via finishCodePointSlowForPacked, "a" emits 1, "z" emits EOF via NEEDS_EMIT
		CharStream eofBytes = CharStreams.fromStream(
			new ByteArrayInputStream("!#az".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
		SlidingWindowTokenStream eofSw = new SlidingWindowTokenStream(
			new RichLexer(eofTypeAtn, eofBytes, false, false), Token.DEFAULT_CHANNEL, true);
		assertEquals(1, eofSw.LA(1));
		eofSw.consume();
		assertEquals(Token.EOF, eofSw.LA(1));

		// Evict boundary where basePage == headPage on release()
		SlidingWindowTokenStream emptyPageRel = new SlidingWindowTokenStream(new SyntheticSource(300, 0, 0, "epr"));
		consume(emptyPageRel, 256); // basePage==1, headPage==1
		assertEquals(256, emptyPageRel.getBaseIndex());
		int mk = emptyPageRel.mark();
		emptyPageRel.release(mk);

		// Subclassed Lexer (non-default packed) + custom factory
		RichLexer customFactoryLex = new RichLexer(atn, CharStreams.fromString("abc ;"), false, false);
		customFactoryLex.setTokenFactory(new CommonTokenFactory(true));
		assertEquals(Arrays.asList("1:0:abc", "3:0:;"), drainSliding(new SlidingWindowTokenStream(customFactoryLex)));
	}

	private static List<String> drainAll(CommonTokenStream cts, boolean discard) {
		cts.setDiscardOffChannelTokens(discard);
		List<String> out = new ArrayList<>();
		while (cts.LA(1) != Token.EOF) {
			Token t = cts.LT(1);
			out.add(t.getType() + ":" + t.getChannel() + ":" + t.getText());
			cts.consume();
		}
		return out;
	}

	private static List<String> drainSliding(SlidingWindowTokenStream sw) {
		List<String> out = new ArrayList<>();
		while (sw.LA(1) != Token.EOF) {
			Token t = sw.LT(1);
			out.add(t.getType() + ":" + t.getChannel() + ":" + t.getText());
			sw.consume();
		}
		return out;
	}

	@Test
	public void constantRamMultiMegabyteStreamingSoak() {
		// 1. Streaming UnbufferedCharStream + SlidingWindowTokenStream (~4 MiB source, > 300k tokens)
		final String line = "alpha = 12345; # beta = 67890;\n"; // 31 bytes, 8 default-channel tokens
		final int repeatLines = 40_000; // ~1.24 MiB, 320,000 retained tokens = 1,250 pages!
		Reader repeatingReader = new Reader() {
			private int lineIdx;
			private int charIdx;

			@Override
			public int read(char[] cbuf, int off, int len) {
				if (lineIdx >= repeatLines) {
					return -1;
				}
				int written = 0;
				while (written < len && lineIdx < repeatLines) {
					int avail = line.length() - charIdx;
					int n = Math.min(avail, len - written);
					line.getChars(charIdx, charIdx + n, cbuf, off + written);
					written += n;
					charIdx += n;
					if (charIdx == line.length()) {
						charIdx = 0;
						lineIdx++;
					}
				}
				return written;
			}

			@Override public void close() { }
		};

		ATN atn = buildRichLexerAtn(false, false);
		RichLexer lex = new RichLexer(atn, new UnbufferedCharStream(repeatingReader), false, false);
		lex.setTokenFactory(new CommonTokenFactory(true));
		SlidingWindowTokenStream sw = new SlidingWindowTokenStream(lex);

		int count = 0;
		int maxBuffered = 0;
		int maxRing = 0;
		while (sw.LA(1) != Token.EOF) {
			// Periodically exercise mark/lookahead/seek/release mimicking parser adaptivePredict
			if ((count & 0x3FF) == 0) {
				int idx = sw.index();
				int m = sw.mark();
				sw.LA(3);
				sw.seek(idx);
				sw.release(m);
			}
			sw.consume();
			count++;
			int buf = sw.getBufferedTokenCount();
			if (buf > maxBuffered) {
				maxBuffered = buf;
			}
			int cap = sw.ringCapacity();
			if (cap > maxRing) {
				maxRing = cap;
			}
		}
		assertEquals(repeatLines * 8, count);
		assertTrue("peak buffered tokens must stay <= 512, was " + maxBuffered, maxBuffered <= 512);
		assertEquals("ring capacity must stay at initial 4 pages", 4, maxRing);
		assertTrue("baseIndex must advance to final page", sw.getBaseIndex() >= count - 256);

		// 2. 1,000,000-token synthetic soak verifying O(1) eviction over 3,906 pages
		SlidingWindowTokenStream big = new SlidingWindowTokenStream(new SyntheticSource(1_000_000, 0, 0, "big"));
		int seen = 0;
		while (big.LA(1) != Token.EOF) {
			big.consume();
			seen++;
		}
		assertEquals(1_000_000, seen);
		assertTrue(big.getBufferedTokenCount() <= 256);
		assertEquals(4, big.ringCapacity());
		assertEquals(1_000_000 & ~255, big.getBaseIndex());
	}

	@Test
	public void parserInterpreterParityWithBuildParseTreeFalse() {
		// Grammar:
		// prog : stmt* EOF ;
		// stmt : ID '=' NUM ';' | ID ';' ;  (requires 2-token lookahead -> mark/seek/release!)
		ATN lexAtn = buildRichLexerAtn(false, false);

		ATN parseAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState progStart = new RuleStartState();
		RuleStopState progStop = new RuleStopState();
		StarLoopEntryState starEntry = new StarLoopEntryState();
		StarBlockStartState starBlock = new StarBlockStartState();
		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		BasicState a1Eq = new BasicState();
		BasicState a1Num = new BasicState();
		BasicState a1Semi = new BasicState();
		BasicState a2Semi = new BasicState();
		BlockEndState blockEnd = new BlockEndState();
		StarLoopbackState starBack = new StarLoopbackState();
		LoopEndState loopEnd = new LoopEndState();
		BasicState beforeEof = new BasicState();

		ATNState[] states = {
			progStart, starEntry, starBlock, alt1, a1Eq, a1Num, a1Semi,
			alt2, a2Semi, blockEnd, starBack, loopEnd, beforeEof, progStop
		};
		for (ATNState st : states) {
			st.ruleIndex = 0;
			parseAtn.addState(st);
		}
		progStart.stopState = progStop;
		starEntry.loopBackState = starBack;
		starBlock.endState = blockEnd;
		blockEnd.startState = starBlock;
		loopEnd.loopBackState = starBack;
		parseAtn.defineDecisionState(starEntry);
		parseAtn.defineDecisionState(starBlock);

		progStart.addTransition(new EpsilonTransition(starEntry));
		starEntry.addTransition(new EpsilonTransition(starBlock));
		starEntry.addTransition(new EpsilonTransition(loopEnd));
		// Alt 1: ID '=' NUM ';'
		starBlock.addTransition(new EpsilonTransition(alt1));
		alt1.addTransition(new AtomTransition(a1Eq, 1));
		a1Eq.addTransition(new AtomTransition(a1Num, 4));
		a1Num.addTransition(new AtomTransition(a1Semi, 2));
		a1Semi.addTransition(new AtomTransition(blockEnd, 3));
		// Alt 2: ID ';'
		starBlock.addTransition(new EpsilonTransition(alt2));
		alt2.addTransition(new AtomTransition(a2Semi, 1));
		a2Semi.addTransition(new AtomTransition(blockEnd, 3));

		blockEnd.addTransition(new EpsilonTransition(starBack));
		starBack.addTransition(new EpsilonTransition(starEntry));
		loopEnd.addTransition(new EpsilonTransition(beforeEof));
		beforeEof.addTransition(new AtomTransition(progStop, Token.EOF));

		parseAtn.ruleToStartState = new RuleStartState[] { progStart };
		parseAtn.ruleToStopState = new RuleStopState[] { progStop };
		parseAtn.clearDFA();

		StringBuilder src = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			if ((i & 1) == 0) {
				src.append("var = ").append(i).append("; #\n");
			}
			else {
				src.append("flag; #\n");
			}
		}
		String input = src.toString();

		// Reference parse with CommonTokenStream
		CommonTokenStream refTokens = new CommonTokenStream(new RichLexer(lexAtn, CharStreams.fromString(input), false, false));
		List<Integer> refTypes = parseAndRecordTokens(parseAtn, refTokens);

		// SlidingWindowTokenStream over CodePointStringCharStream
		SlidingWindowTokenStream swStr = new SlidingWindowTokenStream(
			new RichLexer(lexAtn, CharStreams.fromString(input), false, false));
		List<Integer> swStrTypes = parseAndRecordTokens(parseAtn, swStr);
		assertEquals(refTypes, swStrTypes);
		assertTrue("eviction must advance baseIndex during parse", swStr.getBaseIndex() >= 1024);

		// SlidingWindowTokenStream over UnbufferedCharStream + CommonTokenFactory(true)
		RichLexer unbufLex = new RichLexer(lexAtn, new UnbufferedCharStream(new StringReader(input)), false, false);
		unbufLex.setTokenFactory(new CommonTokenFactory(true));
		SlidingWindowTokenStream swUnbuf = new SlidingWindowTokenStream(unbufLex);
		List<Integer> swUnbufTypes = parseAndRecordTokens(parseAtn, swUnbuf);
		assertEquals(refTypes, swUnbufTypes);
		assertTrue(swUnbuf.getBaseIndex() >= 1024);
		assertTrue(swUnbuf.getBufferedTokenCount() <= 256);
	}

	private static List<Integer> parseAndRecordTokens(ATN parseAtn, TokenStream tokens) {
		final List<Integer> visited = new ArrayList<>();
		ParserInterpreter parser = new ParserInterpreter(
			"P.g4", VocabularyImpl.EMPTY_VOCABULARY, Collections.singletonList("prog"), parseAtn, tokens);
		parser.setBuildParseTree(false);
		parser.addParseListener(new org.antlr.v4.runtime.tree.ParseTreeListener() {
			@Override public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode node) {
				visited.add(node.getSymbol().getType());
			}
			@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) {
				fail("unexpected error node: " + node);
			}
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		});
		parser.parse(0);
		assertEquals(0, parser.getNumberOfSyntaxErrors());
		return visited;
	}
}
