/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.ActionFn;
import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.ExplicitOptOutSim;
import static org.antlr.v4.runtime.LexerTestSupport.NON_WRITABLE_FACTORY;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.assertTokenListParity;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.LexerTestSupport.warmFlat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link CodePointTokenBatcher}, flat string/byte batch pages,
 * compact overflow preservation, mid-batch state mutations, and slow/object fallbacks.
 */
public class TestLexerBatcherAndFlatPages {

	private static ATN buildBatchAtn(boolean includeSpaceSkip, boolean includeLfSkip) {
		IntervalSet skipSet = new IntervalSet();
		if (includeSpaceSkip) skipSet.add(' ');
		if (includeLfSkip) skipSet.add('\n');
		if (skipSet.isNil()) skipSet.add('\f');
		return new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(1),
				new LexerCustomAction(3, 0), new LexerCustomAction(4, 1))
			.plus(1, IntervalSet.of('a'))
			.plus(2, skipSet, 0)
			.plus(3, IntervalSet.of('\t'), 1)
			.atom(4, 'x', 2)
			.atom(5, 'y', 3)
			.plus(6, IntervalSet.of('b'))
			.build();
	}

	private static ATN buildRunnerCoverageAtn(boolean predicatedStart) {
		AtnBuilder b = new AtnBuilder().actions(
			new LexerChannelAction(Token.HIDDEN_CHANNEL),
			new LexerTypeAction(Token.EOF),
			new LexerCustomAction(3, 0));
		b.atom(1, 'a');
		RuleStartState r1 = b.beginRule(2);
		BasicState m1 = b.add(new BasicState(), 1);
		if (predicatedStart) {
			BasicState p1 = b.add(new BasicState(), 1);
			r1.addTransition(new PredicateTransition(p1, 1, 0, false));
			p1.addTransition(new AtomTransition(m1, ' '));
		}
		else {
			r1.addTransition(new AtomTransition(m1, ' '));
		}
		m1.addTransition(new ActionTransition(r1.stopState, 1, 0, false));
		b.atom(3, '!', 0, 1);
		b.atom(4, '@', 2);
		return b.build();
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testFlatPagesLimitsMutationsAndFallbacks() {
		final ATN atn = buildBatchAtn(true, true);
		warmFlat(atn, "a b a\nb\ta ");

		// 1. Non-CodePointCharStream & non-default TokenFactory fallback in appendPackedBatch
		CommonTokenStream ctsAis = new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream("a b")));
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsAis, 10, (Lexer) ctsAis.tokenSource, ctsAis.fastTokens, false, 0));
		assertTrue(ctsAis.fetchedEOF);
		CommonTokenStream ctsAisPart = new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream("a b a")));
		assertEquals(2, CodePointTokenBatcher.appendPackedBatch(ctsAisPart, 2, (Lexer) ctsAisPart.tokenSource, ctsAisPart.fastTokens, false, 0));
		assertFalse(ctsAisPart.fetchedEOF);
		CommonTokenStream ctsAisDisc = new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream("\ta\tb")));
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsAisDisc, 10, (Lexer) ctsAisDisc.tokenSource, ctsAisDisc.fastTokens, true, 0));

		TestLexer nonDefFac = new TestLexer(atn, CharStreams.fromString("a b"));
		nonDefFac.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ctsFac = new CommonTokenStream(nonDefFac);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsFac, 10, nonDefFac, ctsFac.fastTokens, false, 0));

		// 2. Empty inputs + exact-n vs short-limit flat pages on String & byte[]
		for (CodePointCharStream emptyCs : new CodePointCharStream[] { CharStreams.fromString(""), bytesStream("") }) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atn, emptyCs));
			cts.fill();
			assertEquals(1, cts.size());
		}
		for (CodePointCharStream cs : new CodePointCharStream[] { CharStreams.fromString("a b a b a b"), bytesStream("a b a b a b") }) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atn, cs));
			assertEquals(2, CodePointTokenBatcher.appendPackedBatch(cts, 2, (Lexer) cts.tokenSource, cts.fastTokens, false, 0));
		}
		for (CodePointCharStream cs : new CodePointCharStream[] { CharStreams.fromString("a b"), bytesStream("a b") }) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atn, cs));
			assertEquals(3, CodePointTokenBatcher.appendPackedBatch(cts, 100, (Lexer) cts.tokenSource, cts.fastTokens, false, 0));
		}

		// 3. Position >= 1<<19 & crossing 1<<19, line >= 1<<14 & crossing 1<<14, keepChannel < -1, > 0, _hitEOF, non-fast interp
		char[] bigBuf = new char[(1 << 19) + 4];
		Arrays.fill(bigBuf, ' ');
		bigBuf[(1 << 19) - 2] = 'a';
		bigBuf[(1 << 19) + 1] = 'b';
		String bigStr = new String(bigBuf);
		CodePointCharStream bigByteIn = bytesStream(bigStr);
		bigByteIn.seek(1 << 19);
		CommonTokenStream ctsBigPos = new CommonTokenStream(new TestLexer(atn, bigByteIn));
		ctsBigPos.fill();
		assertEquals(2, ctsBigPos.size());
		CodePointCharStream crossPosStr = CharStreams.fromString(bigStr);
		crossPosStr.seek((1 << 19) - 2);
		CommonTokenStream ctsCrossPos = new CommonTokenStream(new TestLexer(atn, crossPosStr));
		ctsCrossPos.fill();
		assertEquals(3, ctsCrossPos.size());

		TestLexer negChLex = new TestLexer(atn, CharStreams.fromString("a b"));
		CommonTokenStream ctsNegCh = new CommonTokenStream(negChLex);
		assertTrue(CodePointTokenBatcher.appendPackedBatch(ctsNegCh, 10, negChLex, ctsNegCh.fastTokens, true, -2) >= 1);
		assertTrue(ctsNegCh.fetchedEOF);

		for (CodePointCharStream cs : new CodePointCharStream[] { CharStreams.fromString("a b"), bytesStream("a b") }) {
			TestLexer hl = new TestLexer(atn, cs);
			hl._interp.setLine(1 << 14);
			CommonTokenStream cts = new CommonTokenStream(hl);
			cts.fill();
			assertEquals(3, cts.size());
		}
		TestLexer crossLine = new TestLexer(atn, CharStreams.fromString("a\nb a"));
		crossLine._interp.setLine((1 << 14) - 1);
		CommonTokenStream ctsCrossLine = new CommonTokenStream(crossLine);
		ctsCrossLine.fill();
		assertTrue(ctsCrossLine.size() >= 3);

		CommonTokenStream ctsCustomFlat = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("a b\ta")) {
			@Override public void skip() { super.skip(); }
			@Override public void setChannel(int c) { super.setChannel(c); }
		});
		ctsCustomFlat.fill();
		assertTrue(ctsCustomFlat.size() >= 4);

		TestLexer hitEofLex = new TestLexer(atn, CharStreams.fromString("a"));
		hitEofLex._hitEOF = true;
		CommonTokenStream ctsHitEof = new CommonTokenStream(hitEofLex);
		assertEquals(1, CodePointTokenBatcher.appendPackedBatch(ctsHitEof, 4, hitEofLex, ctsHitEof.fastTokens, false, 0));

		CommonTokenStream ctsCh1 = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("\ta\tb")), 1);
		ctsCh1.setDiscardOffChannelTokens(true);
		ctsCh1.fill();
		assertEquals(3, ctsCh1.size());

		TestLexer nonFast = new TestLexer(atn, CharStreams.fromString("a b"));
		nonFast._interp = new ExplicitOptOutSim(nonFast, atn);
		CommonTokenStream ctsNonFast = new CommonTokenStream(nonFast);
		ctsNonFast.fill();
		assertEquals(3, ctsNonFast.size());

		// 4. canReenableFlat on 16-bit stream & high-line String stream (> 256 tokens)
		StringBuilder many = new StringBuilder();
		for (int i = 0; i < 270; i++) many.append("a ");
		CommonTokenStream cts16 = new CommonTokenStream(new TestLexer(atn, chars16Stream(many.toString())));
		cts16.fill();
		assertEquals(271, cts16.size());
		TestLexer hlMany = new TestLexer(atn, CharStreams.fromString(many.toString()));
		hlMany._interp.setLine(1 << 14);
		CommonTokenStream ctsHlMany = new CommonTokenStream(hlMany);
		ctsHlMany.fill();
		assertEquals(271, ctsHlMany.size());

		// 5. NEEDS_EMIT explicit EOF on hidden channel + >=256-char token with _text override
		CommonTokenStream ctsEofEmit = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("x"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) {
				l.setChannel(1);
				l.setType(Token.EOF);
			}
		}, null));
		ctsEofEmit.setDiscardOffChannelTokens(true);
		ctsEofEmit.fill();
		assertEquals(1, ctsEofEmit.size());
		assertEquals(Token.EOF, ctsEofEmit.get(0).getType());

		ATN actLongAtn = new AtnBuilder().actions(new LexerCustomAction(0, 0)).plus(1, IntervalSet.of('a'), 0).build();
		StringBuilder longTok = new StringBuilder();
		for (int i = 0; i < 260; i++) longTok.append('a');
		CommonTokenStream ctsLongAct = new CommonTokenStream(new TestLexer(actLongAtn, bytesStream(longTok.toString()), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) { l.setText("override-long"); }
		}, null));
		ctsLongAct.fill();
		assertEquals("override-long", ctsLongAct.get(0).getText());

		// 6. Mid-batch mutations: _interp swap, _factory swap (rem==0 and full fill), slow _token + _factory/_input swap
		CommonTokenStream ctsInterpSwap = new CommonTokenStream(new TestLexer(atn, bytesStream("xa"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) { l._interp = new LexerATNSimulator(l, atn); }
		}, null));
		ctsInterpSwap.fill();
		assertEquals(3, ctsInterpSwap.size());

		TestLexer rem0Lex = new TestLexer(atn, bytesStream("xa"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) { l.setTokenFactory(new CommonTokenFactory(true)); }
		}, null);
		CommonTokenStream ctsRem0 = new CommonTokenStream(rem0Lex);
		assertEquals(1, CodePointTokenBatcher.appendPackedBatch(ctsRem0, 1, rem0Lex, ctsRem0.fastTokens, false, 0));

		final TokenFactory copyFac = new CommonTokenFactory(true);
		CommonTokenStream ctsMidFac = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString("  x  a  b"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) { l.setTokenFactory(copyFac); }
		}, null));
		ctsMidFac.setDiscardOffChannelTokens(true);
		ctsMidFac.fill();
		assertEquals(4, ctsMidFac.size());
		assertEquals("a", ((CommonToken) ctsMidFac.get(1)).text);

		TestLexer slowInelig = new TestLexer(atn, bytesStream("xa"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) {
				l.setToken(new CommonToken(4, "slow-x"));
				l.setTokenFactory(new CommonTokenFactory(true));
			}
		}, null);
		CommonTokenStream ctsSlowInelig = new CommonTokenStream(slowInelig);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsSlowInelig, 10, slowInelig, ctsSlowInelig.fastTokens, false, 0));

		TestLexer slowElig = new TestLexer(atn, bytesStream("x"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) {
				l.setToken(new CommonToken(4, "slow-x2"));
				l.setInputStream(bytesStream("a"));
			}
		}, null);
		CommonTokenStream ctsSlowElig = new CommonTokenStream(slowElig);
		assertEquals(3, CodePointTokenBatcher.appendPackedBatch(ctsSlowElig, 10, slowElig, ctsSlowElig.fastTokens, false, 0));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testPackedNextTokenFrontierSlowPathsAndObjectFallbacks() {
		final ATN atn = buildBatchAtn(false, false);

		// 1. appendPackedNextToken: hidden discard with no mutation / _input / _interp / _factory mutation
		for (int mut = 0; mut < 4; mut++) {
			final int k = mut;
			TestLexer lex = new TestLexer(atn, bytesStream(k == 1 ? "x" : "xa"), new ActionFn() {
				@Override public void run(TestLexer l, int r, int a) {
					l.setChannel(1);
					if (k == 1) l._input = bytesStream("a");
					else if (k == 2) l._interp = new LexerATNSimulator(l, atn);
					else if (k == 3) l.setTokenFactory(new CommonTokenFactory(true));
				}
			}, null);
			assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(lex, new TokenList(), true, 0));
		}

		// Slow custom _token on hidden channel with no mutation & _interp mutation
		for (final boolean swapInterp : new boolean[] { false, true }) {
			TestLexer lex = new TestLexer(atn, bytesStream("xa"), new ActionFn() {
				@Override public void run(TestLexer l, int r, int a) {
					CommonToken h = new CommonToken(4, "hx");
					h.setChannel(1);
					l.setToken(h);
					if (swapInterp) l._interp = new LexerATNSimulator(l, atn);
				}
			}, null);
			assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(lex, new TokenList(), true, 0));
		}

		// 2. nextOnChannelFrontier null input throws + slow custom _token hidden + hidden EOF
		try {
			CodePointTokenBatcher.nextOnChannelFrontier(new TestLexer(atn, null), new TokenList(), 0, false);
			fail("expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("non-null"));
		}

		TestLexer frontSlow = new TestLexer(atn, bytesStream("xy"), new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) {
				CommonToken tok = (a == 0) ? new CommonToken(4, "hx") : new CommonToken(Token.EOF, "<EOF>");
				tok.setChannel(1);
				l.setToken(tok);
			}
		}, null);
		TokenList fSink = new TokenList();
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(frontSlow, fSink, 0, false).getType());
		assertEquals(2, fSink.size());

		// 3. Runner coverage ATN: fast, predicated-slow, non-CodePoint, non-WritableToken across appendPackedNextToken & nextOnChannelFrontier
		ATN fastAtn = buildRunnerCoverageAtn(false);
		ATN predAtn = buildRunnerCoverageAtn(true);
		ActionFn setOverride = new ActionFn() {
			@Override public void run(TestLexer l, int r, int a) {
				if (r == 3 && a == 0) l.setText("override");
			}
		};

		TestLexer fastLex = new TestLexer(fastAtn, CharStreams.fromString(" a !"), setOverride, null);
		TokenList sink = new TokenList();
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, false, Token.DEFAULT_CHANNEL));
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(fastLex, sink, true, Token.DEFAULT_CHANNEL));

		TestLexer predLex = new TestLexer(predAtn, CharStreams.fromString(" a !"), setOverride, null);
		predLex._interp = new ExplicitOptOutSim(predLex, predAtn);
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(predLex, new TokenList(), false, Token.DEFAULT_CHANNEL));
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(predLex, new TokenList(), true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(predLex, new TokenList(), true, Token.DEFAULT_CHANNEL));
		TestLexer predRo = new TestLexer(predAtn, CharStreams.fromString(" a"), setOverride, null);
		predRo._interp = new ExplicitOptOutSim(predRo, predAtn);
		predRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(predRo, new TokenList(), true, Token.DEFAULT_CHANNEL));

		TestLexer antlrLex = new TestLexer(fastAtn, new ANTLRInputStream(" a !"), setOverride, null);
		assertEquals(2, CodePointTokenBatcher.appendPackedNextToken(antlrLex, new TokenList(), false, Token.DEFAULT_CHANNEL));
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(antlrLex, new TokenList(), true, Token.DEFAULT_CHANNEL));
		assertEquals(Token.EOF, CodePointTokenBatcher.appendPackedNextToken(antlrLex, new TokenList(), true, Token.DEFAULT_CHANNEL));
		TestLexer antlrRo = new TestLexer(fastAtn, new ANTLRInputStream("a"), setOverride, null);
		antlrRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(antlrRo, new TokenList(), true, Token.DEFAULT_CHANNEL));

		// nextOnChannelFrontier fast hit, HIT_EOF, loop discard=false/true, slow pred, and ANTLRInputStream fallback
		TestLexer ff = new TestLexer(fastAtn, CharStreams.fromString("@a!"), setOverride, null);
		TokenList ffSink = new TokenList();
		assertEquals("override", CodePointTokenBatcher.nextOnChannelFrontier(ff, ffSink, 0, false).getText());
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(ff, ffSink, 0, false).getText());
		Token hidEof = CodePointTokenBatcher.nextOnChannelFrontier(ff, ffSink, 0, false);
		assertEquals(Token.EOF, hidEof.getType());
		assertEquals(Token.HIDDEN_CHANNEL, hidEof.getChannel());

		TestLexer feTail = new TestLexer(fastAtn, CharStreams.fromString("a"), setOverride, null);
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(feTail, new TokenList(), 0, false).getText());
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(feTail, new TokenList(), 0, false).getType());

		TestLexer loopF = new TestLexer(fastAtn, CharStreams.fromString(" @ !"), setOverride, null);
		TokenList lfSink = new TokenList();
		assertEquals("override", CodePointTokenBatcher.nextOnChannelFrontier(loopF, lfSink, 0, false).getText());
		assertEquals(2, lfSink.size());
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(loopF, lfSink, 0, false).getType());

		TestLexer loopT = new TestLexer(fastAtn, CharStreams.fromString("  a"), setOverride, null);
		TokenList ltSink = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(loopT, ltSink, 0, true).getText());
		assertEquals(1, ltSink.size());

		TestLexer fp1 = new TestLexer(predAtn, CharStreams.fromString(" a a !"), setOverride, null);
		fp1._interp = new ExplicitOptOutSim(fp1, predAtn);
		TokenList fpSink = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fp1, fpSink, 0, false).getText());
		assertEquals(2, fpSink.size());
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fp1, fpSink, 0, true).getText());
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(fp1, fpSink, 0, true).getType());

		TestLexer fpRo = new TestLexer(predAtn, CharStreams.fromString(" a"), setOverride, null);
		fpRo._interp = new ExplicitOptOutSim(fpRo, predAtn);
		fpRo.setTokenFactory(NON_WRITABLE_FACTORY);
		Token roTok = CodePointTokenBatcher.nextOnChannelFrontier(fpRo, new TokenList(), 0, false);
		assertEquals("a", roTok.getText());
		assertFalse(roTok instanceof WritableToken);

		TestLexer fb1 = new TestLexer(fastAtn, new ANTLRInputStream(" a a !"), setOverride, null);
		TokenList fbSink = new TokenList();
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, 0, false).getText());
		assertEquals(2, fbSink.size());
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, 0, true).getText());
		assertEquals(Token.EOF, CodePointTokenBatcher.nextOnChannelFrontier(fb1, fbSink, 0, true).getType());
		TestLexer fbRo = new TestLexer(fastAtn, new ANTLRInputStream(" a"), setOverride, null);
		fbRo.setTokenFactory(NON_WRITABLE_FACTORY);
		assertEquals("a", CodePointTokenBatcher.nextOnChannelFrontier(fbRo, new TokenList(), 0, false).getText());

		// Predicated start state on CommonTokenStream with discardOffChannel=true
		CommonTokenStream predCts = new CommonTokenStream(new TestLexer(predAtn, CharStreams.fromString(" a a "), setOverride, null));
		predCts.setDiscardOffChannelTokens(true);
		assertEquals("a", predCts.LT(1).getText());
		predCts.consume();
		assertEquals("a", predCts.LT(1).getText());
		predCts.consume();
		assertEquals(Token.EOF, predCts.LT(1).getType());
		assertEquals(3, predCts.size());
	}

	@Test
	public void testCompactOverflowPreservesCompactPageOnStringAndByteFlatFill() {
		IntervalSet idPart = IntervalSet.of('a', 'z');
		idPart.add('0', '9');
		ATN atn = new AtnBuilder().actions(new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.plus(1, idPart)
			.blockComment(2, 0)
			.plus(3, setOf(' ', '\t', '\r', '\n'), 0)
			.build();
		warmFlat(atn, "/* ok */ abc def ");
		assertTrue(atn.modeToDFA[0].ensureFlatLexerReady(256));

		StringBuilder bigComment = new StringBuilder("/* ");
		for (int i = 0; i < 400; i++) bigComment.append('x');
		bigComment.append(" */");
		StringBuilder src = new StringBuilder().append(bigComment).append("\n");
		for (int i = 0; i < 60; i++) src.append("id").append(i).append(" ");
		src.append(bigComment).append(" tail");
		String input = src.toString();

		List<Token> ref = new ArrayList<Token>();
		TestLexer refLex = new TestLexer(atn, CharStreams.fromString(input));
		for (Token t = refLex.nextToken(); ; t = refLex.nextToken()) {
			ref.add(t);
			if (t.getType() == Token.EOF) break;
		}

		CommonTokenStream strStream = new CommonTokenStream(new TestLexer(atn, CharStreams.fromString(input)));
		strStream.fill();
		assertTrue(strStream.fastTokens.isCompactPackedPage(0));
		assertTokenListParity(ref, strStream.getTokens());

		CommonTokenStream byteStream = new CommonTokenStream(new TestLexer(atn, bytesStream(input)));
		byteStream.fill();
		assertTrue(byteStream.fastTokens.isCompactPackedPage(0));
		assertTokenListParity(ref, byteStream.getTokens());

		// Mutations on compact-overflow chunk
		TokenList list = strStream.fastTokens;
		Token orig0 = list.get(0);
		assertEquals(bigComment.length(), orig0.getStopIndex() - orig0.getStartIndex() + 1);
		CommonToken repl = new CommonToken(99, "repl");
		assertEquals(orig0, list.set(0, repl));
		assertEquals(99, list.typeAtFast(0));
		assertEquals(repl, list.set(0, null));
		assertNull(list.get(0));
		list.add(0, orig0);
		assertEquals(orig0, list.remove(0));
		list.clear();
		assertEquals(0, list.size());

		// Exact 256-token page boundary at pos==limit with remaining=300 (String + 8-bit byte)
		ATN exactAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a')).plus(2, IntervalSet.of(' '), 0).build();
		warmFlat(exactAtn, "a a a ");
		assertTrue(exactAtn.modeToDFA[0].ensureFlatLexerReady(256));
		StringBuilder exact256 = new StringBuilder(512);
		for (int i = 0; i < 256; i++) {
			if (i > 0) exact256.append(' ');
			exact256.append('a');
		}
		String exactStr = exact256.toString();
		TestLexer strExactLex = new TestLexer(exactAtn, CharStreams.fromString(exactStr));
		CommonTokenStream ctsExactStr = new CommonTokenStream(strExactLex);
		assertEquals(257, CodePointTokenBatcher.appendPackedBatch(ctsExactStr, 300, strExactLex, ctsExactStr.fastTokens, false, 0));
		assertTrue(ctsExactStr.fetchedEOF);
		TestLexer byteExactLex = new TestLexer(exactAtn, bytesStream(exactStr));
		CommonTokenStream ctsExactByte = new CommonTokenStream(byteExactLex);
		assertEquals(257, CodePointTokenBatcher.appendPackedBatch(ctsExactByte, 300, byteExactLex, ctsExactByte.fastTokens, false, 0));
		assertTrue(ctsExactByte.fetchedEOF);

		// Large >512 KiB input crossing 1<<19 compact boundary + interp._tokenStartCharIndex sync
		StringBuilder big = new StringBuilder(560_000);
		for (int i = 0; i < 270_000; i++) big.append("a ");
		big.append("aa");
		String bigText = big.toString();
		TestLexer bigLex = new TestLexer(exactAtn, CharStreams.fromString(bigText));
		CommonTokenStream bigCts = new CommonTokenStream(bigLex);
		bigCts.fill();
		Token lastReal = bigCts.get(bigCts.size() - 2);
		assertEquals("aa", lastReal.getText());
		assertTrue(lastReal.getStartIndex() >= (1 << 19));
		assertEquals("aa", bigLex.getInterpreter().getText(bigLex._input));
	}
}
