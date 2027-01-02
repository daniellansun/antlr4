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
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Lexer pairing parity, constant-RAM streaming soak, and {@link ParserInterpreter}
 * integration tests for {@link SlidingWindowTokenStream} and
 * {@link SlidingWindowTokenSupport} ({@code F24b}).
 */
public class TestSlidingWindowTokenStreamLexerParity {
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
	 * T_ACT (9): '@' { custom action 0 }
	 * T_SWP (10): '$' { custom action 1 }
	 * </pre>
	 */
	private static ATN buildRichLexerAtn() {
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
		// Rule 8: ACT '@' { custom action 0 }
		actions.add(new LexerCustomAction(8, 0));
		addAtomRule(atn, tokensStart, starts, stops, types, 9, '@', actions.size() - 1);
		// Rule 9: CH2_ACT '$' -> custom action 1 (triggers factory or input swap on hidden)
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
		private final CharStream actionSwapInputOnDollar;

		RichLexer(ATN atn, CharStream input, boolean actionSetsText, boolean actionSwapsFactoryOnDollar) {
			this(atn, input, actionSetsText, actionSwapsFactoryOnDollar, null);
		}

		RichLexer(ATN atn, CharStream input, boolean actionSetsText,
				  boolean actionSwapsFactoryOnDollar, CharStream actionSwapInputOnDollar)
		{
			super(input);
			this.atn = atn;
			this.actionSetsText = actionSetsText;
			this.actionSwapsFactoryOnDollar = actionSwapsFactoryOnDollar;
			this.actionSwapInputOnDollar = actionSwapInputOnDollar;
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
			else if (actionIndex == 1 && actionSwapInputOnDollar != null) {
				setInputStream(actionSwapInputOnDollar);
				setChannel(Token.HIDDEN_CHANNEL);
			}
		}
	}

	@Test
	public void lexerPairingsParityAcrossString8BitUnbufferedAndSlowPaths() throws IOException {
		ATN atn = buildRichLexerAtn();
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

		// Mid-stream CharStream swap during discarded hidden token hits recog._input != input fallback!
		CharStream swapInBytes = CharStreams.fromStream(
			new ByteArrayInputStream("alpha $ ignored".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
		SlidingWindowTokenStream swapInStream = new SlidingWindowTokenStream(
			new RichLexer(atn, swapInBytes, false, false, CharStreams.fromString("ok;")),
			Token.DEFAULT_CHANNEL, true);
		assertEquals(Arrays.asList("1:0:alpha", "1:0:ok", "3:0:;"), drainSliding(swapInStream));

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

		// Runner NEEDS_EMIT emitting Token.EOF via -> type(EOF) + finishCodePointSlowForPacked handling hidden & EOF MORE
		ATN eofTypeAtn = new ATN(ATNType.LEXER, 5);
		TokensStartState eofTs = new TokensStartState();
		eofTs.ruleIndex = -1;
		eofTypeAtn.addState(eofTs);
		List<RuleStartState> eStarts = new ArrayList<>();
		List<RuleStopState> eStops = new ArrayList<>();
		List<Integer> eTypes = new ArrayList<>();
		List<LexerAction> eActs = new ArrayList<>();
		addAtomRule(eofTypeAtn, eofTs, eStarts, eStops, eTypes, 1, 'a', -1);
		eActs.add(new LexerTypeAction(Token.EOF));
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

		// Input "a!z" on 8-bit stream with discard=true: "!z" hits finishCodePointSlowForPacked returning Token.EOF!
		CharStream moreEofBytes = CharStreams.fromStream(
			new ByteArrayInputStream("a!z".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
		SlidingWindowTokenStream moreEofSw = new SlidingWindowTokenStream(
			new RichLexer(eofTypeAtn, moreEofBytes, false, false), Token.DEFAULT_CHANNEL, true);
		assertEquals(1, moreEofSw.LA(1));
		moreEofSw.consume();
		assertEquals(Token.EOF, moreEofSw.LA(1));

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
		// 1. Streaming UnbufferedCharStream + SlidingWindowTokenStream (~1.24 MiB source, > 300k tokens)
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

		ATN atn = buildRichLexerAtn();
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
		SlidingWindowTokenStream big = new SlidingWindowTokenStream(
			new TestSlidingWindowTokenStream.SyntheticSource(1_000_000, 0, 0, "big"));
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
		ATN lexAtn = buildRichLexerAtn();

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
