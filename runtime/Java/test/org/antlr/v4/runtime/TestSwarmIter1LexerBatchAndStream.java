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
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.nio.ByteBuffer;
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

/**
 * Unit tests for Iteration 1 batch/stream optimizations: compact overflow token
 * slots avoiding whole-page wide promotion on long hidden comments, wide-page
 * flat batch commit expansion, {@link BufferedTokenStream#fill()} directory
 * pre-sizing, and {@link CodePointCharStream} 8-bit {@code getText} and
 * {@code fromString} threshold parity.
 */
public class TestSwarmIter1LexerBatchAndStream {

	@Test
	public void testCompactOverflowPreservesCompactPageAndAllReadersAndMutations() {
		ATN atn = buildHiddenCommentAtn();
		StringBuilder bigComment = new StringBuilder("/* ");
		for (int i = 0; i < 400; i++) {
			bigComment.append('x');
		}
		bigComment.append(" */");
		StringBuilder src = new StringBuilder();
		src.append(bigComment).append("\n");
		for (int i = 0; i < 60; i++) {
			src.append("id").append(i).append(" ");
		}
		src.append(bigComment).append(" tail");
		String input = src.toString();

		// Warm flat table
		for (int i = 0; i < 10; i++) {
			CommonTokenStream w = new CommonTokenStream(newLexer(atn, CharStreams.fromString("/* ok */ abc def ")));
			w.fill();
		}
		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 64 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(256);
		}
		assertTrue(ready);

		// Reference tokens
		List<Token> ref = lexReference(atn, input);

		// String stream fill()
		CommonTokenStream strStream = new CommonTokenStream(newLexer(atn, CharStreams.fromString(input)));
		strStream.fill();
		assertTrue("Page 0 must remain compact despite >=256-char comment at slot 0",
			strStream.fastTokens.isCompactPackedPage(0));
		assertStreamMatches(ref, strStream);

		// 8-bit byte[] stream fill()
		byte[] bytes = input.getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream bcs = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)));
		CommonTokenStream byteStream = new CommonTokenStream(newLexer(atn, bcs));
		byteStream.fill();
		assertTrue("8-bit page 0 must remain compact despite >=256-char comment",
			byteStream.fastTokens.isCompactPackedPage(0));
		assertStreamMatches(ref, byteStream);

		// Verify set(0, nonNull), set(0, null), add, remove, and clear on compact-overflow chunk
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
	}

	@Test
	public void testWidePageFlatBatchExpansionAndMidPagePromotionPreservesOverflowSlot() {
		Tuple2<TokenSource, CharStream> src = dummySource();
		TokenList list = new TokenList();

		// Enter compact batch mode, store an isolated overflow token at slot 0, then promote page 0 to wide
		long[] p0 = list.prepareBatchPage(src);
		assertNotNull(p0);
		assertTrue(list.tryAppendCompactOverflowToken(src,
			(((long) 3) << 32) | 1L,
			(0L << 32) | 399L,
			(1L << 32) | 0L));
		assertTrue(list.isCompactPackedPage(0));
		// Now write 2 compact records at slots 1..2 via batch commit
		p0[1] = packCompact(400, 3, 1, 0, 2, 0);
		p0[2] = packCompact(404, 2, 2, 0, 2, 4);
		list.commitBatchPage(1, 2);
		assertTrue(list.isCompactPackedPage(0));
		// Trigger wide promotion on page 0 via start >= 1<<19
		list.appendPacked(src, 4, 0, 600_000, 600_005, 10, 0, null);
		assertFalse(list.isCompactPackedPage(0));
		// Verify slot 0 overflow object survived wide promotion untouched
		Token t0 = list.getFast(0);
		assertEquals(3, t0.getType());
		assertEquals(1, t0.getChannel());
		assertEquals(0, t0.getStartIndex());
		assertEquals(399, t0.getStopIndex());
		// Now continue flat batching directly onto the already-wide page 0 (slots 4..5)
		long[] widePage = list.prepareBatchPage(src);
		assertNotNull(widePage);
		assertEquals(4, list.currentPackedOffset());
		widePage[4] = packCompact(410, 5, 7, 1, 3, 2);
		widePage[5] = packCompact(416, 4, 8, 0, 3, 8);
		list.commitBatchPage(4, 2);

		assertEquals(6, list.size());
		assertEquals(7, list.typeAtFast(4));
		assertEquals(1, list.channelAtFast(4));
		Token t4 = list.getFast(4);
		assertEquals(410, t4.getStartIndex());
		assertEquals(414, t4.getStopIndex());
		assertEquals(3, t4.getLine());
		assertEquals(2, t4.getCharPositionInLine());
		Token t5 = list.getFast(5);
		assertEquals(8, t5.getType());
		assertEquals(416, t5.getStartIndex());
		assertEquals(419, t5.getStopIndex());
	}

	@Test
	public void testFillDirectoryPreSizingOnLargeFileAndNonLexerSource() {
		ATN atn = buildHiddenCommentAtn();
		StringBuilder large = new StringBuilder();
		for (int i = 0; i < 600; i++) {
			large.append("alpha beta gamma delta ");
		}
		String text = large.toString();
		assertTrue(text.length() > 10_000);
		CommonTokenStream cts = new CommonTokenStream(newLexer(atn, CharStreams.fromString(text)));
		cts.fill();
		assertTrue(cts.size() > 2400);
		assertEquals(Token.EOF, cts.get(cts.size() - 1).getType());

		// Non-Lexer ListTokenSource fill() must remain clean
		List<Token> raw = Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"));
		CommonTokenStream listStream = new CommonTokenStream(new ListTokenSource(raw));
		listStream.fill();
		assertEquals(3, listStream.size());
		assertEquals(1, listStream.get(0).getType());
		assertEquals(2, listStream.get(1).getType());
		assertEquals(Token.EOF, listStream.get(2).getType());
	}

	@Test
	public void testCodePoint8BitGetTextAndFromStringAcrossThreshold() {
		String mixedLatin1 = "a\u00e9\r\nhello \u00a9\u00ff world";
		byte[] bytes = mixedLatin1.getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream bcs = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)));
		assertEquals("", bcs.getText(Interval.of(2, 1)));
		assertEquals("a", bcs.getText(Interval.of(0, 0)));
		assertEquals("\u00e9", bcs.getText(Interval.of(1, 1)));
		assertEquals("\r\n", bcs.getText(Interval.of(2, 3)));
		assertEquals(mixedLatin1, bcs.getText(Interval.of(0, bytes.length - 1)));
		assertEquals("hello \u00a9\u00ff", bcs.getText(Interval.of(4, 11)));

		int[] lengths = { 255, 256, 1024, 2047, 2048, 2049, 10000 };
		for (int len : lengths) {
			StringBuilder ascii = new StringBuilder(len);
			for (int i = 0; i < len; i++) {
				ascii.append((char) ('a' + (i % 26)));
			}
			String s = ascii.toString();
			CodePointCharStream cs = CharStreams.fromString(s);
			assertEquals(len, cs.size());
			assertEquals(s.charAt(0), cs.LA(1));
			assertEquals(s.substring(len - 5), cs.getText(Interval.of(len - 5, len - 1)));
		}
		// Non-ASCII BMP at tail of >2048 string
		StringBuilder bmp = new StringBuilder(3000);
		for (int i = 0; i < 2999; i++) {
			bmp.append('x');
		}
		bmp.append('\u4e2d');
		CodePointCharStream bmpCs = CharStreams.fromString(bmp.toString());
		assertEquals(3000, bmpCs.size());
		bmpCs.seek(2999);
		assertEquals('\u4e2d', bmpCs.LA(1));
	}

	private static long packCompact(int start, int len, int type, int ch, int line, int col) {
		return (((long) start) << TokenList.COMPACT_START_SHIFT)
			| (((long) len) << TokenList.COMPACT_LEN_SHIFT)
			| (((long) (type + 1)) << TokenList.COMPACT_TYPE_SHIFT)
			| (((long) ch) << TokenList.COMPACT_CHANNEL_SHIFT)
			| (((long) line) << TokenList.COMPACT_LINE_SHIFT)
			| (col & 0x3FFL);
	}

	private static Tuple2<TokenSource, CharStream> dummySource() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		TokenSource ts = new ListTokenSource(Collections.<Token>emptyList());
		return Tuple.create(ts, cs);
	}

	private static List<Token> lexReference(ATN atn, String input) {
		List<Token> out = new ArrayList<Token>();
		LexerInterpreter lex = newLexer(atn, CharStreams.fromString(input));
		Token t;
		do {
			t = lex.nextToken();
			out.add(t);
		} while (t.getType() != Token.EOF);
		return out;
	}

	private static void assertStreamMatches(List<Token> ref, CommonTokenStream actual) {
		assertEquals(ref.size(), actual.size());
		for (int i = 0; i < ref.size(); i++) {
			Token a = ref.get(i);
			Token b = actual.get(i);
			assertEquals("type@" + i, a.getType(), b.getType());
			assertEquals("ch@" + i, a.getChannel(), b.getChannel());
			assertEquals("start@" + i, a.getStartIndex(), b.getStartIndex());
			assertEquals("stop@" + i, a.getStopIndex(), b.getStopIndex());
			assertEquals("line@" + i, a.getLine(), b.getLine());
			assertEquals("col@" + i, a.getCharPositionInLine(), b.getCharPositionInLine());
		}
	}

	private static LexerInterpreter newLexer(ATN atn, CharStream input) {
		return new LexerInterpreter("Hidden.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "COMMENT", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, input);
	}

	private static ATN buildHiddenCommentAtn() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		// Rule 0 -> ID (type 1): [a-z][a-z0-9]*
		RuleStartState idStart = new RuleStartState();
		RuleStopState idStop = new RuleStopState();
		BasicState idMid = new BasicState();
		idStart.ruleIndex = 0;
		idStop.ruleIndex = 0;
		idMid.ruleIndex = 0;
		idStart.stopState = idStop;
		atn.addState(idStart);
		atn.addState(idStop);
		atn.addState(idMid);
		start.addTransition(new EpsilonTransition(idStart));
		idStart.addTransition(new RangeTransition(idMid, 'a', 'z'));
		IntervalSet idPart = IntervalSet.of('a', 'z');
		idPart.addAll(IntervalSet.of('0', '9'));
		idMid.addTransition(new SetTransition(idMid, idPart));
		idMid.addTransition(new EpsilonTransition(idStop));

		// Rule 1 -> COMMENT (type 2): '/*' .*? '*/' -> channel(HIDDEN)
		RuleStartState bcStart = new RuleStartState();
		RuleStopState bcStop = new RuleStopState();
		BasicState bc1 = new BasicState();
		BasicState bcBody = new BasicState();
		BasicState bcStar = new BasicState();
		BasicState bcEnd = new BasicState();
		BasicState bcAct = new BasicState();
		bcStart.ruleIndex = 1;
		bcStop.ruleIndex = 1;
		bc1.ruleIndex = 1;
		bcBody.ruleIndex = 1;
		bcStar.ruleIndex = 1;
		bcEnd.ruleIndex = 1;
		bcAct.ruleIndex = 1;
		bcStart.stopState = bcStop;
		atn.addState(bcStart);
		atn.addState(bcStop);
		atn.addState(bc1);
		atn.addState(bcBody);
		atn.addState(bcStar);
		atn.addState(bcEnd);
		atn.addState(bcAct);
		start.addTransition(new EpsilonTransition(bcStart));
		bcStart.addTransition(new AtomTransition(bc1, '/'));
		bc1.addTransition(new AtomTransition(bcBody, '*'));
		bcBody.addTransition(new AtomTransition(bcStar, '*'));
		bcBody.addTransition(new org.antlr.v4.runtime.atn.NotSetTransition(bcBody, IntervalSet.of('*')));
		bcStar.addTransition(new AtomTransition(bcEnd, '/'));
		bcStar.addTransition(new AtomTransition(bcStar, '*'));
		IntervalSet starSlash = IntervalSet.of('*');
		starSlash.add('/');
		bcStar.addTransition(new org.antlr.v4.runtime.atn.NotSetTransition(bcBody, starSlash));
		bcEnd.addTransition(new ActionTransition(bcAct, 1, 0, false));
		bcAct.addTransition(new EpsilonTransition(bcStop));

		// Rule 2 -> WS (type 3): [ \t\r\n]+ -> channel(HIDDEN)
		RuleStartState wsStart = new RuleStartState();
		RuleStopState wsStop = new RuleStopState();
		BasicState wsMid = new BasicState();
		BasicState wsAct = new BasicState();
		wsStart.ruleIndex = 2;
		wsStop.ruleIndex = 2;
		wsMid.ruleIndex = 2;
		wsAct.ruleIndex = 2;
		wsStart.stopState = wsStop;
		atn.addState(wsStart);
		atn.addState(wsStop);
		atn.addState(wsMid);
		atn.addState(wsAct);
		start.addTransition(new EpsilonTransition(wsStart));
		IntervalSet ws = IntervalSet.of(' ');
		ws.add('\t');
		ws.add('\r');
		ws.add('\n');
		wsStart.addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new SetTransition(wsMid, ws));
		wsMid.addTransition(new ActionTransition(wsAct, 2, 0, false));
		wsAct.addTransition(new EpsilonTransition(wsStop));

		atn.ruleToStartState = new RuleStartState[] { idStart, bcStart, wsStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, bcStop, wsStop };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[] { new LexerChannelAction(Token.HIDDEN_CHANNEL) };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}
}
