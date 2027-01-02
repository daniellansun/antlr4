/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.FlatCstParserSupport;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;
import org.antlr.v4.runtime.tree.flat.FlatCstTriviaIndex;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Targeted tests for Iteration 1 stream-domain slices {@code RS-4}
 * ({@code FlatCstTriviaBridge} per-chunk packed fast paths &amp;
 * {@code cts.tokens == list} guards, {@code FlatCstPackedCursor} in-page
 * hidden-channel skip, {@code FlatCstBuilderOps} pool sizing,
 * {@code GreenCstBuilderScratch} {@code SoftReference} reuse,
 * {@code GreenCstBuilderOps} stack reuse &amp; exact sizing,
 * {@code GreenCstDriverSupport} pool-safe {@code 3x} cap clamping,
 * {@code GreenTriviaPacker} zero-alloc trivia paths) and {@code CQ-S2}
 * ({@link GreenCstParserDriver} constructor {@code finally} cleanup without
 * {@code catch (Throwable)} and {@code ClassValue} lexer-override cache).
 */
public class TestStreamWaveCstAndTrivia {

	private static ATN buildSimpleLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		atn.modeToStartState.add(start);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0; atn.addState(r0);
		RuleStopState s0 = new RuleStopState(); s0.ruleIndex = 0; atn.addState(s0);
		r0.stopState = s0;
		r0.addTransition(new AtomTransition(s0, 'a'));
		start.addTransition(new EpsilonTransition(r0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.modeToDFA = new DFA[] { new DFA(start) };
		return atn;
	}

	private static final class PureTestLexer extends Lexer {
		private final ATN atn;
		PureTestLexer(ATN atn, CharStream in) {
			super(in);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}
		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "Pure.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class ImpureOverrideLexer extends Lexer {
		private final ATN atn;
		ImpureOverrideLexer(ATN atn, CharStream in) {
			super(in);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}
		@Override public Token nextToken() { return super.nextToken(); }
		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "Impure.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class SwappedListStream extends CommonTokenStream {
		SwappedListStream(TokenSource src, List<Token> replacement) {
			super(src);
			this.tokens = replacement;
		}
	}

	public static final class MissingParamMarker {
	}

	public static final class BrokenSigLexer extends Lexer {
		private final ATN atn;
		public BrokenSigLexer(ATN atn, CharStream in) {
			super(in);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}
		@SuppressWarnings("unused")
		public void usesMissing(MissingParamMarker m) { }
		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "Broken.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class StubParser extends Parser {
		private final ATN atn;
		StubParser(TokenStream input) {
			super(input);
			this.atn = new ATN(ATNType.PARSER, 10);
			this._interp = new ParserATNSimulator(this, atn);
		}
		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() { return new String[] { "", "A", "WS" }; }
		@Override public String[] getRuleNames() { return new String[] { "root", "expr" }; }
		@Override public String getGrammarFileName() { return "Stub.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void testFlatCstTriviaBridgePerChunkPackedSwappedListAndClassValuePurity() {
		ATN atn = buildSimpleLexerAtn();
		// 1. Packed CommonTokenStream with partial materialization (chunks != null, slot 0 materialized, slots 1..300 packed)
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 300; i++) {
			sb.append('a');
		}
		PureTestLexer lex = new PureTestLexer(atn, CharStreams.fromString(sb.toString()));
		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.fill();
		// Materialize token 0 so list.chunks != null while chunk 1 (indices 256..299) stays null!
		Token t0 = cts.get(0);
		assertEquals(1, t0.getType());

		int[] meta = new int[4];
		RuntimeTreeSupport.readTokenMeta4(cts, 0, meta);
		assertArrayEquals(new int[] { 1, 0, 0, 0 }, meta);
		RuntimeTreeSupport.readTokenMeta4(cts, 260, meta);
		assertArrayEquals(new int[] { 1, 0, 260, 260 }, meta);

		final int[] visited = new int[1];
		RuntimeTreeSupport.visitTriviaRange(cts, 0, 270, new FlatCstTriviaIndex.TriviaVisitor() {
			@Override
			public void visit(int index, int type, int channel, int start, int stop) {
				assertEquals(1, type);
				assertEquals(0, channel);
				assertEquals(index, start);
				assertEquals(index, stop);
				visited[0]++;
			}
		});
		assertEquals(270, visited[0]);

		// 2. Swapped this.tokens != fastTokens must NOT read stale fastTokens!
		CommonToken customTok = new CommonToken(42, "custom");
		customTok.setChannel(2);
		customTok.setStartIndex(10);
		customTok.setStopIndex(15);
		SwappedListStream swapped = new SwappedListStream(
			new PureTestLexer(atn, CharStreams.fromString("a")),
			new ArrayList<Token>(Collections.<Token>singletonList(customTok)));
		RuntimeTreeSupport.readTokenMeta4(swapped, 0, meta);
		assertArrayEquals(new int[] { 42, 2, 10, 15 }, meta);
		assertEquals(2, RuntimeTreeSupport.tokenChannelAt(swapped, 0));
		assertEquals(10, RuntimeTreeSupport.tokenStartCharIndex(swapped, 0));
		assertEquals(15, RuntimeTreeSupport.tokenStopCharIndex(swapped, 0));

		// 3. ClassValue purity cache MUST stay instance-sensitive to interp.isFastDFAEligible()!
		PureTestLexer fastLex = new PureTestLexer(atn, CharStreams.fromString("a"));
		assertTrue(RuntimeTreeSupport.isLexerIncrementalPure(fastLex));
		// Same concrete class, non-fast interpreter -> MUST return false!
		PureTestLexer slowLex = new PureTestLexer(atn, CharStreams.fromString("a"));
		slowLex.setInterpreter(new LexerATNSimulator(slowLex, atn) {
			@Override
			protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return null; }
		});
		assertFalse("Per-instance non-fast interpreter must not be masked by ClassValue",
			RuntimeTreeSupport.isLexerIncrementalPure(slowLex));
		// Overriding nextToken -> cached false
		ImpureOverrideLexer impure = new ImpureOverrideLexer(atn, CharStreams.fromString("a"));
		assertFalse(RuntimeTreeSupport.isLexerIncrementalPure(impure));
		assertFalse(RuntimeTreeSupport.isLexerIncrementalPure(impure));
	}

	@Test
	public void testFlatCstPackedCursorOffChannelSkipAndBuilderPoolSizing() {
		// Build a lexer producing token 1 ('a', channel 0) and token 2 (' ', channel 1 HIDDEN)
		ATN atn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		atn.modeToStartState.add(start);
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL)
		};
		RuleStartState rA = new RuleStartState(); rA.ruleIndex = 0; atn.addState(rA);
		RuleStopState sA = new RuleStopState(); sA.ruleIndex = 0; atn.addState(sA);
		rA.stopState = sA;
		rA.addTransition(new AtomTransition(sA, 'a'));
		start.addTransition(new EpsilonTransition(rA));

		RuleStartState rWs = new RuleStartState(); rWs.ruleIndex = 1; atn.addState(rWs);
		RuleStopState sWs = new RuleStopState(); sWs.ruleIndex = 1; atn.addState(sWs);
		rWs.stopState = sWs;
		org.antlr.v4.runtime.atn.BasicState wsMid = new org.antlr.v4.runtime.atn.BasicState();
		wsMid.ruleIndex = 1;
		atn.addState(wsMid);
		rWs.addTransition(new AtomTransition(wsMid, ' '));
		wsMid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(sWs, 1, 0, false));
		start.addTransition(new EpsilonTransition(rWs));

		atn.ruleToStartState = new RuleStartState[] { rA, rWs };
		atn.ruleToStopState = new RuleStopState[] { sA, sWs };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.modeToDFA = new DFA[] { new DFA(start) };

		// Small file then large file to exercise FlatCstBuilderOps.initBuffers pool sizing + FlatCstPackedCursor off-channel skip
		String smallSrc = "a  a   a";
		CommonTokenStream smallCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString(smallSrc)));
		smallCts.fill();
		StubParser smallParser = new StubParser(smallCts);
		FlatCstBuilder bSmall = FlatCstBuilder.begin(smallParser);
		try {
			bSmall.enterRule(0, 1, 0, -1);
			bSmall.match(1);
			bSmall.match(1);
			bSmall.consume(0);
			bSmall.exitRule();
			FlatCst cstSmall = bSmall.finish();
			assertEquals(4, cstSmall.getNodeCount());
		}
		finally {
			bSmall.end();
		}

		// Larger stream (> 256 tokens, crossing packed page boundary with consecutive hidden spaces)
		StringBuilder bigSrc = new StringBuilder();
		for (int i = 0; i < 200; i++) {
			bigSrc.append("a  ");
		}
		CommonTokenStream bigCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString(bigSrc.toString())));
		bigCts.fill();
		StubParser bigParser = new StubParser(bigCts);
		FlatCstBuilder bBig = FlatCstBuilder.begin(bigParser);
		try {
			bBig.enterRule(0, 1, 0, -1);
			for (int i = 0; i < 199; i++) {
				bBig.match(1);
			}
			bBig.consume(0);
			bBig.exitRule();
			FlatCst cstBig = bBig.finish();
			assertEquals(201, cstBig.getNodeCount());
		}
		finally {
			bBig.end();
		}
	}

	@Test
	public void testGreenCstInitCapClampingLinearizeScratchAndTriviaPacker() {
		// 1. GreenCstDriverSupport.prepareTokensAndInitCap across all ranges including 10,923..16,384 pool clamp
		Token[] dummy = new Token[0];
		assertEquals(64, GreenCstDriverSupport.prepareTokensAndInitCap(
			new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())), null, null));

		// Synthetic TokenStream reporting specific sizes to test exact clamping boundaries
		assertEquals(300, GreenCstDriverSupport.prepareTokensAndInitCap(sizedStream(100), null, null));
		assertEquals(32_768, GreenCstDriverSupport.prepareTokensAndInitCap(sizedStream(12_000), null, null));
		assertEquals(32_768, GreenCstDriverSupport.prepareTokensAndInitCap(sizedStream(16_384), null, null));
		assertEquals(60_000, GreenCstDriverSupport.prepareTokensAndInitCap(sizedStream(20_000), null, null));
		assertEquals(1 << 20, GreenCstDriverSupport.prepareTokensAndInitCap(sizedStream(500_000), null, null));

		// 2. GreenCstBuilder linearization: small (< 8 nodes), deep (> 64 depth), left-rec, and SoftReference pool reuse
		CharStream cs = CharStreams.fromString("abc");
		GreenCstBuilder b1 = new GreenCstBuilder(64);
		b1.enterRule(0, 1, 0);
		b1.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		b1.exitRule(0);
		GreenCst g1 = b1.finish(cs, new String[] { "r0" });
		assertEquals(2L, g1.getLiveNodeCount());

		// Deep tree (> 64 nesting) forces LinearizeState local stack growth while preserving builder frame uniformity
		GreenCstBuilder b2 = new GreenCstBuilder(256);
		for (int d = 0; d < 75; d++) {
			b2.enterRule(0, 1, 0);
		}
		b2.appendToken(1, 0, 3, 1, false, null, 0, 0, 0);
		for (int d = 0; d < 75; d++) {
			b2.exitRule(d == 0 ? 500 : 0); // triggers overflow lookahead on deepest rule too
		}
		GreenCst g2 = b2.finish(cs, new String[] { "r0" });
		assertEquals(76L, g2.getLiveNodeCount());

		// 3. GreenTriviaPacker: zero-trivia fast path + multi-trivia + >16 scratch overflow + unpackable channel
		CommonToken t0 = new CommonToken(1, "a"); t0.setStartIndex(0); t0.setStopIndex(0); t0.setChannel(0);
		CommonToken t1 = new CommonToken(1, "b"); t1.setStartIndex(1); t1.setStopIndex(1); t1.setChannel(0);
		CommonToken tEof = new CommonToken(Token.EOF, "<EOF>"); tEof.setStartIndex(2); tEof.setStopIndex(1); tEof.setChannel(0);
		List<Token> zeroTriviaList = Arrays.<Token>asList(t0, t1, tEof);
		CommonTokenStream zts = new CommonTokenStream(new ListTokenSource(zeroTriviaList));
		zts.fill();

		GreenCstBuilder bz = new GreenCstBuilder(64);
		bz.enterRule(0, 1, 0);
		long[] scratch = new long[16];
		int[] meta4 = new int[4];
		int next = GreenTriviaPacker.appendGenericToken(bz, zts, CharStreams.fromString("ab"), 0, 0, false, 0, scratch, meta4);
		assertEquals(1, next);
		next = GreenTriviaPacker.appendGenericToken(bz, zts, CharStreams.fromString("ab"), 1, 0, false, next, scratch, meta4);
		assertEquals(2, next);
		bz.exitRule(2);
		GreenCst gz = bz.finish(CharStreams.fromString("ab"), new String[] { "r" });
		assertEquals(3L, gz.getLiveNodeCount());

		// Multi-trivia (> 16 hidden tokens -> allocates larger buf) + bad channel (> 255 -> packOk=false)
		List<Token> richList = new ArrayList<Token>();
		StringBuilder richText = new StringBuilder();
		for (int i = 0; i < 18; i++) {
			CommonToken sp = new CommonToken(2, " ");
			sp.setChannel(Token.HIDDEN_CHANNEL);
			sp.setStartIndex(i);
			sp.setStopIndex(i);
			richList.add(sp);
			richText.append(' ');
		}
		CommonToken mainTok = new CommonToken(1, "x");
		mainTok.setChannel(0);
		mainTok.setStartIndex(18);
		mainTok.setStopIndex(18);
		richList.add(mainTok);
		richText.append('x');
		CommonToken nlTok = new CommonToken(2, "\n");
		nlTok.setChannel(Token.HIDDEN_CHANNEL);
		nlTok.setStartIndex(19);
		nlTok.setStopIndex(19);
		richList.add(nlTok);
		richText.append('\n');
		CommonToken badChan = new CommonToken(2, " ");
		badChan.setChannel(300); // > 0xFF -> unpackable trivia
		badChan.setStartIndex(20);
		badChan.setStopIndex(20);
		richList.add(badChan);
		richText.append(' ');
		CommonToken mainTok2 = new CommonToken(1, "y");
		mainTok2.setChannel(0);
		mainTok2.setStartIndex(21);
		mainTok2.setStopIndex(21);
		richList.add(mainTok2);
		richText.append('y');
		CommonToken eofRich = new CommonToken(Token.EOF, "<EOF>");
		eofRich.setStartIndex(22);
		eofRich.setStopIndex(21);
		richList.add(eofRich);

		CommonTokenStream rts = new CommonTokenStream(new ListTokenSource(richList));
		rts.fill();
		CharStream rcs = CharStreams.fromString(richText.toString());
		GreenCstBuilder br = new GreenCstBuilder(64);
		br.enterRule(0, 1, 0);
		int rn = GreenTriviaPacker.appendGenericToken(br, rts, rcs, 18, 0, false, 0, scratch, meta4);
		assertEquals(20, rn);
		rn = GreenTriviaPacker.appendGenericToken(br, rts, rcs, 21, 0, false, rn, scratch, meta4);
		assertEquals(22, rn);
		br.exitRule(22);
		GreenCst gr = br.finish(rcs, new String[] { "r" });
		assertEquals(22, gr.getRootSlab().getCharWidth(0));

		// 4. CQ-S2: GreenCstParserDriver ctor finally cleanup on Error/RuntimeException
		final TokenStream throwingStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public void fill() { throw new AssertionError("boom-during-init"); }
		};
		StubParser errParser = new StubParser(throwingStream);
		errParser.setBuildParseTree(true);
		try {
			GreenCstParserDriver.begin(errParser, null);
			fail("Expected AssertionError");
		}
		catch (AssertionError expected) {
			assertEquals("boom-during-init", expected.getMessage());
			assertTrue("SessionState must be restored in finally even on Error", errParser.getBuildParseTree());
		}
	}

	private static TokenStream sizedStream(final int reportedSize) {
		return new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			@Override public void fill() { }
			@Override public int size() { return reportedSize; }
		};
	}

	@Test
	public void testRsCst1NextOnChannelPackedCursorBoundaryAndBridgeLinkageError() throws Exception {
		// Build lexer with 'a' (type 1, channel 0), ' ' (type 2, channel 1 HIDDEN), and 'w' (type 3, channel 5 WIDE)
		ATN atn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
		TokensStartState start = new TokensStartState();
		atn.addState(start);
		atn.modeToStartState.add(start);
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL),
			new org.antlr.v4.runtime.atn.LexerChannelAction(5)
		};
		RuleStartState rA = new RuleStartState(); rA.ruleIndex = 0; atn.addState(rA);
		RuleStopState sA = new RuleStopState(); sA.ruleIndex = 0; atn.addState(sA);
		rA.stopState = sA;
		rA.addTransition(new AtomTransition(sA, 'a'));
		start.addTransition(new EpsilonTransition(rA));

		RuleStartState rWs = new RuleStartState(); rWs.ruleIndex = 1; atn.addState(rWs);
		RuleStopState sWs = new RuleStopState(); sWs.ruleIndex = 1; atn.addState(sWs);
		rWs.stopState = sWs;
		org.antlr.v4.runtime.atn.BasicState wsMid = new org.antlr.v4.runtime.atn.BasicState();
		wsMid.ruleIndex = 1;
		atn.addState(wsMid);
		rWs.addTransition(new AtomTransition(wsMid, ' '));
		wsMid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(sWs, 1, 0, false));
		start.addTransition(new EpsilonTransition(rWs));

		RuleStartState rWide = new RuleStartState(); rWide.ruleIndex = 2; atn.addState(rWide);
		RuleStopState sWide = new RuleStopState(); sWide.ruleIndex = 2; atn.addState(sWide);
		rWide.stopState = sWide;
		org.antlr.v4.runtime.atn.BasicState wideMid = new org.antlr.v4.runtime.atn.BasicState();
		wideMid.ruleIndex = 2;
		atn.addState(wideMid);
		rWide.addTransition(new AtomTransition(wideMid, 'w'));
		wideMid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(sWide, 2, 1, false));
		start.addTransition(new EpsilonTransition(rWide));

		atn.ruleToStartState = new RuleStartState[] { rA, rWs, rWide };
		atn.ruleToStopState = new RuleStopState[] { sA, sWs, sWide };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.modeToDFA = new DFA[] { new DFA(start) };

		// 1. CommonTokenStream.nextOnChannelIndexAndType packed in-page scan:
		//    - direct syntax hit, skipping hidden spaces in-page, crossing page 0->1 boundary (slot 255->256),
		//    - non-default channel EOF hit (channel != ch && type == EOF), materialized chunks != null, and wide page
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 254; i++) {
			sb.append('a');
		}
		sb.append("  a   "); // indices 254,255 are hidden ' ' -> crosses page 0 into page 1 (256='a', 257..259=' ', 260=EOF)
		CommonTokenStream packedCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString(sb.toString())));
		packedCts.fill();
		long h0 = packedCts.nextOnChannelIndexAndType(-1);
		assertEquals(0, (int) (h0 >>> 32));
		assertEquals(1, (int) h0);
		long hCross = packedCts.nextOnChannelIndexAndType(253);
		assertEquals(256, (int) (hCross >>> 32));
		assertEquals(1, (int) hCross);
		long hEof = packedCts.nextOnChannelIndexAndType(256);
		assertEquals(260, (int) (hEof >>> 32));
		assertEquals(Token.EOF, (int) hEof);
		// Fast readTokenMeta4 (chunks == null) on compact packed token
		int[] meta = new int[4];
		RuntimeTreeSupport.readTokenMeta4(packedCts, 256, meta);
		assertArrayEquals(new int[] { 1, 0, 256, 256 }, meta);
		// Materialize slot 0 (chunks != null) -> nextOnChannelIndexAndType falls back cleanly
		assertEquals(1, packedCts.get(0).getType());
		assertEquals(256, (int) (packedCts.nextOnChannelIndexAndType(253) >>> 32));
		// Non-default channel stream hitting EOF (channel 0 != 1, type == EOF)
		CommonTokenStream hiddenChCts = new CommonTokenStream(
			new PureTestLexer(atn, CharStreams.fromString(" a")), Token.HIDDEN_CHANNEL);
		hiddenChCts.fill();
		long hidEof = hiddenChCts.nextOnChannelIndexAndType(0);
		assertEquals(2, (int) (hidEof >>> 32));
		assertEquals(Token.EOF, (int) hidEof);
		// Wide page (channel 5 promotes page to packedMetaB != null) -> fallback cleanly
		CommonTokenStream wideCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString("wa")));
		wideCts.fill();
		long wideHit = wideCts.nextOnChannelIndexAndType(-1);
		assertEquals(1, (int) (wideHit >>> 32));
		assertEquals(1, (int) wideHit);

		// 2. FlatCstPackedCursor.refreshAndTryMatch & refreshAndTryConsume page-boundary handoff + mismatch immutability
		StringBuilder boundary = new StringBuilder();
		for (int i = 0; i < 256; i++) {
			boundary.append('a');
		}
		boundary.append("a a"); // 256='a', 257=' ' (hidden), 258='a', 259=EOF
		CommonTokenStream bCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString(boundary.toString())));
		bCts.fill();
		StubParser bParser = new StubParser(bCts);
		FlatCstParserSupport.SessionState st = FlatCstParserSupport.beginSession(bParser);
		try {
			// Position at index 255 (last slot of page 0): mismatch MUST return -1 WITHOUT mutating cts.p or curPageA!
			bCts.seek(255);
			Field curPageF = FlatCstParserSupport.SessionState.class.getDeclaredField("curPageA");
			curPageF.setAccessible(true);
			assertNull(curPageF.get(st));
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(bParser, bCts, st, 99));
			assertEquals(255, bCts.index());
			assertNull("Mismatch in refreshAndTryMatch must not mutate curPageA", curPageF.get(st));

			// Match at 255 -> hands off directly to page 1 (256) in a single bindCompactPage!
			assertEquals(255, FlatCstParserSupport.tryMatchPacked(bParser, bCts, st, 1));
			assertEquals(256, bCts.index());
			assertNotNull(curPageF.get(st));

			// Match at 256 where next (257) is HIDDEN ' ' -> refreshAndTryMatch falls through to advancePackedSlow -> 258
			FlatCstParserSupport.invalidateCursor(st);
			assertEquals(256, FlatCstParserSupport.tryMatchPacked(bParser, bCts, st, 1));
			assertEquals(258, bCts.index());

			// Reset to 255 and invalidate cursor -> exercise refreshAndTryConsume page-boundary handoff (255 -> 256)
			bCts.seek(255);
			FlatCstParserSupport.invalidateCursor(st);
			assertEquals(255, FlatCstParserSupport.tryConsumePacked(bParser, bCts, st));
			assertEquals(256, bCts.index());

			// Consume at 256 where next (257) is HIDDEN ' ' -> refreshAndTryConsume falls through -> 258
			FlatCstParserSupport.invalidateCursor(st);
			assertEquals(256, FlatCstParserSupport.tryConsumePacked(bParser, bCts, st));
			assertEquals(258, bCts.index());

			// Cached LT(1) populated -> refreshAndTryConsume takes slow path and clears cache
			assertEquals(1, bCts.LT(1).getType());
			FlatCstParserSupport.invalidateCursor(st);
			assertEquals(258, FlatCstParserSupport.tryConsumePacked(bParser, bCts, st));
			assertEquals(259, bCts.index());

			// At EOF (next == sz) -> refreshAndTryConsume handles frontier cleanly
			FlatCstParserSupport.invalidateCursor(st);
			assertEquals(259, FlatCstParserSupport.tryConsumePacked(bParser, bCts, st));
			assertEquals(259, bCts.index());
		}
		finally {
			FlatCstParserSupport.endSession(bParser, st);
		}

		// Cross from compact page 0 (slot 255) into wide page 1 (slot 256='w' channel 5) -> fallback cleanly
		StringBuilder crossWide = new StringBuilder();
		for (int i = 0; i < 256; i++) {
			crossWide.append('a');
		}
		crossWide.append("wa"); // 256='w' (wide page 1), 257='a'
		CommonTokenStream cwCts = new CommonTokenStream(new PureTestLexer(atn, CharStreams.fromString(crossWide.toString())));
		cwCts.fill();
		StubParser cwParser = new StubParser(cwCts);
		FlatCstParserSupport.SessionState cwSt = FlatCstParserSupport.beginSession(cwParser);
		try {
			cwCts.seek(255);
			assertEquals(255, FlatCstParserSupport.tryMatchPacked(cwParser, cwCts, cwSt, 1));
			assertEquals(257, cwCts.index());
			cwCts.seek(255);
			FlatCstParserSupport.invalidateCursor(cwSt);
			assertEquals(255, FlatCstParserSupport.tryConsumePacked(cwParser, cwCts, cwSt));
			assertEquals(257, cwCts.index());
		}
		finally {
			FlatCstParserSupport.endSession(cwParser, cwSt);
		}

		// Non-default channel (HIDDEN) cursor handoff directly to EOF (channel 0 != 1, type == EOF)
		StubParser hParser = new StubParser(hiddenChCts);
		FlatCstParserSupport.SessionState hSt = FlatCstParserSupport.beginSession(hParser);
		try {
			hiddenChCts.seek(0);
			assertEquals(0, FlatCstParserSupport.tryMatchPacked(hParser, hiddenChCts, hSt, 2));
			assertEquals(2, hiddenChCts.index()); // wait: slot 1 is 'a' (channel 0), slot 2 is EOF!
		}
		finally {
			FlatCstParserSupport.endSession(hParser, hSt);
		}
		CommonTokenStream hidDirectEof = new CommonTokenStream(
			new PureTestLexer(atn, CharStreams.fromString(" ")), Token.HIDDEN_CHANNEL);
		hidDirectEof.fill();
		StubParser hdParser = new StubParser(hidDirectEof);
		FlatCstParserSupport.SessionState hdSt = FlatCstParserSupport.beginSession(hdParser);
		try {
			hidDirectEof.seek(0);
			assertEquals(0, FlatCstParserSupport.tryMatchPacked(hdParser, hidDirectEof, hdSt, 2));
			assertEquals(1, hidDirectEof.index());
			hidDirectEof.seek(0);
			FlatCstParserSupport.invalidateCursor(hdSt);
			assertEquals(0, FlatCstParserSupport.tryConsumePacked(hdParser, hidDirectEof, hdSt));
			assertEquals(1, hidDirectEof.index());
		}
		finally {
			FlatCstParserSupport.endSession(hdParser, hdSt);
		}

		// 3. FlatCstTriviaBridge:59-60 LinkageError catch inside NO_PURE_LEXER_METHOD_OVERRIDES
		final String brokenName = BrokenSigLexer.class.getName();
		final String markerName = MissingParamMarker.class.getName();
		final byte[] brokenBytes = loadClassBytes(BrokenSigLexer.class);
		ClassLoader hidingLoader = new ClassLoader(BrokenSigLexer.class.getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (markerName.equals(name)) {
					throw new ClassNotFoundException(name);
				}
				if (brokenName.equals(name)) {
					Class<?> c = defineClass(name, brokenBytes, 0, brokenBytes.length);
					if (resolve) {
						resolveClass(c);
					}
					return c;
				}
				return super.loadClass(name, resolve);
			}
		};
		Class<?> brokenCls = hidingLoader.loadClass(brokenName);
		Lexer brokenLex = (Lexer) brokenCls.getConstructor(ATN.class, CharStream.class)
			.newInstance(buildSimpleLexerAtn(), CharStreams.fromString("a"));
		assertFalse("LinkageError during getDeclaredMethods() must safely classify lexer as impure",
			RuntimeTreeSupport.isLexerIncrementalPure(brokenLex));
	}

	private static byte[] loadClassBytes(Class<?> cls) throws Exception {
		String res = cls.getName().replace('.', '/') + ".class";
		InputStream in = cls.getClassLoader().getResourceAsStream(res);
		assertNotNull(in);
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) >= 0) {
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		}
		finally {
			in.close();
		}
	}
}
