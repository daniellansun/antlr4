/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.antlr.v4.runtime.LexerTestSupport.formatTok;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.LexerTestSupport.warmDfa;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for Iteration 2 {@code R3.1} ({@link FlatCstPackedCursor}
 * active packed-page cursor invalidation across multi-page crossings,
 * {@code seek()}, materialization, {@code reset()}, wide-page promotion, and
 * recovery), {@code Micro-R4} ({@link SlidingWindowTokenStream#setMaxBufferedTokens}
 * fail-fast backpressure before page allocation and {@code byte[]} frontier
 * parity), and {@code R2.5.1} (unified CRLF leading-run parity).
 */
public class TestIter2CursorAndBackpressure {

	private static ATN buildLexerAtn() {
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		return new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN))
			.literal(1, "if")
			.literal(2, "else")
			.plus(3, idChars)
			.literal(4, ";")
			.plus(5, setOf(' ', '\t', '\r', '\n'), 0)
			.delimited(6, "/*", setOf('*'), "*/", 1)
			.build();
	}

	private static Parser buildMinimalParser(TokenStream input) {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicState mid = new BasicState();
		start.ruleIndex = 0;
		mid.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(mid);
		atn.addState(stop);
		start.addTransition(new AtomTransition(mid, 3));
		mid.addTransition(new AtomTransition(stop, 4));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		final ATN des = new ATNDeserializer().deserialize(ATNSerializer.getSerializedAsChars(atn, null));
		final Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'if'", "'else'", null, "';'" },
			new String[] { null, "IF", "ELSE", "ID", "SEMI" });
		Parser p = new Parser(input) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "IF", "ELSE", "ID", "SEMI" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "Test.g4"; }
			@Override public ATN getATN() { return des; }
			@Override public Vocabulary getVocabulary() { return vocab; }
		};
		p.setInterpreter(new ParserATNSimulator(p, des));
		return p;
	}

	@Test
	public void testFlatCstPackedCursorMultiPageSeekMaterializeResetAndRecovery() throws Exception {
		ATN lexAtn = buildLexerAtn();
		StringBuilder sb = new StringBuilder();
		// > 600 tokens crossing 3 packed 256-token pages (ID SEMI pairs)
		for (int i = 0; i < 320; i++) {
			sb.append("id").append(i).append("; ");
		}
		String input = sb.toString();
		warmDfa(lexAtn, "if else id0; /* c */\r\n ");

		CommonTokenStream cts = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString(input), true));
		cts.fill();
		Parser parser = buildMinimalParser(cts);
		FlatCstBuilder b = FlatCstBuilder.begin(parser);
		try {
			b.enterRule(0, 0, 0, -1);
			// Cross 3 packed pages using la1 / match / consume
			for (int i = 0; i < 300; i++) {
				assertEquals(3, b.la1());
				b.match(0, 3);
				assertEquals(4, b.la1());
				b.consume(1);
			}
			// External seek back to page 0 (index 0) and across to page 1 (index 260)
			cts.seek(0);
			assertEquals(3, b.la1());
			cts.seek(1);
			assertEquals(4, b.la1());
			cts.seek(600);
			assertEquals(3, b.la1());

			// Materialization mid-session (populates list.chunks & cts.cachedLT1) must not leave stale cache
			Token t = cts.LT(1);
			assertNotNull(t);
			assertEquals(3, t.getType());
			b.match(0, 3);
			assertEquals(4, b.la1());
			assertNull(cts.cachedLT1);
			b.consume(1);

			// Recovery (single-token deletion on expected SEMI at state 1 when LA(1) == ID, LA(2) == SEMI)
			// must invalidate cursor cleanly and leave LA(1) at the next ID.
			parser.removeErrorListeners();
			b.match(1, 4); // deletes extraneous ID, matches SEMI
			assertEquals(3, b.la1());
			b.match(0, 3);
			b.consume(1);

			// External reset + new token source mid-session must be detected by modCount check
			cts.setTokenSource(new TestLexer(lexAtn, CharStreams.fromString("if; else;"), true));
			assertEquals(1, b.la1());
			b.match(0, 1);
			assertEquals(4, b.la1());
			b.consume(1);
			assertEquals(2, b.la1());
			b.match(0, 2);
			b.match(1, 4);
			b.matchEOF(2);
			b.exitRule();
			FlatCst cst = b.finish();
			assertTrue(cst.getNodeCount() > 600);
		}
		finally {
			b.end();
		}
	}

	@Test
	public void testFlatCstPackedCursorDetectsWidePagePromotion() throws Exception {
		ATN lexAtn = buildLexerAtn();
		warmDfa(lexAtn, "if id0; ");
		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 300; i++) {
			longId.append('a');
		}
		// Stream with 5 short tokens followed by a 300-char token (> 255 -> promotes page 0 to wide!)
		String src = "id1; id2; " + longId + ";";
		CommonTokenStream cts = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString(src), true));
		Parser parser = buildMinimalParser(cts);
		FlatCstBuilder b = FlatCstBuilder.begin(parser);
		try {
			b.enterRule(0, 0, 0, -1);
			assertEquals(3, b.la1());
			b.match(0, 3);
			b.consume(1);
			// Now fill remaining tokens, promoting page 0 to wide format in place
			cts.fill();
			assertEquals(3, b.la1());
			b.match(0, 3);
			b.consume(1);
			assertEquals(3, b.la1());
			b.match(0, 3);
			b.consume(1);
			b.matchEOF(2);
			b.exitRule();
			assertNotNull(b.finish());
		}
		finally {
			b.end();
		}
	}

	@Test
	public void testSlidingWindowBackpressureCapAndPageAllocationGuard() {
		ATN lexAtn = buildLexerAtn();
		warmDfa(lexAtn, "if else id0; ");
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 600; i++) {
			sb.append("id").append(i).append("; ");
		}
		String src = sb.toString();

		// 1. Negative cap throws IAE; 0 means unbounded
		SlidingWindowTokenStream sw = new SlidingWindowTokenStream(
			new TestLexer(lexAtn, CharStreams.fromString(src), true));
		assertEquals(0, sw.getMaxBufferedTokens());
		try {
			sw.setMaxBufferedTokens(-1);
			fail("Expected IllegalArgumentException for negative maxBufferedTokens");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		sw.setMaxBufferedTokens(0);
		assertEquals(0, sw.getMaxBufferedTokens());

		// 2. Exact small boundary (cap = 5): 5 tokens buffered succeed, 6th fetch fails fast
		sw.setMaxBufferedTokens(5);
		assertEquals(5, sw.getMaxBufferedTokens());
		assertEquals("id0", sw.LT(1).getText());
		assertEquals("id2", sw.LT(5).getText());
		assertEquals(5, sw.getBufferedTokenCount());
		try {
			sw.LT(6);
			fail("Expected ParseCancellationException on 6th buffered token");
		}
		catch (ParseCancellationException expected) {
			assertEquals(5, sw.getBufferedTokenCount());
		}

		// 3. Exact 256-token page boundary with active mark(): must throw BEFORE allocating page 1
		SlidingWindowTokenStream pageSw = new SlidingWindowTokenStream(
			new TestLexer(lexAtn, bytesStream(src), true));
		pageSw.setMaxBufferedTokens(SlidingWindowTokenStream.PAGE_SIZE);
		int m = pageSw.mark();
		assertEquals(";", pageSw.LT(SlidingWindowTokenStream.PAGE_SIZE).getText());
		assertEquals(SlidingWindowTokenStream.PAGE_SIZE, pageSw.getBufferedTokenCount());
		assertEquals(1, pageSw.headPage);
		assertNull("Page 1 must not be allocated before overflow check", pageSw.ring[1]);
		try {
			pageSw.LT(SlidingWindowTokenStream.PAGE_SIZE + 1);
			fail("Expected ParseCancellationException at exact page boundary");
		}
		catch (ParseCancellationException expected) {
			assertEquals(1, pageSw.headPage);
			assertNull("Page 1 must remain null after fail-fast backpressure exception", pageSw.ring[1]);
			assertEquals(SlidingWindowTokenStream.PAGE_SIZE, pageSw.getBufferedTokenCount());
		}
		pageSw.release(m);

		// 4. Unmarked streaming across 1,200 tokens with cap = 512 succeeds via O(1) eviction
		SlidingWindowTokenStream streamSw = new SlidingWindowTokenStream(
			new TestLexer(lexAtn, bytesStream(src), true));
		streamSw.setMaxBufferedTokens(512);
		int count = 0;
		while (streamSw.LA(1) != Token.EOF) {
			assertTrue(streamSw.getBufferedTokenCount() <= 512);
			streamSw.consume();
			count++;
		}
		assertEquals(1200, count);
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testSlidingWindowByteFrontierAndUnifiedCrlfParity() {
		ATN lexAtn = buildLexerAtn();
		String sample = "if id1;\r\n  \t else\r\n\r\n/* comment\r\nline2 */ id2;\r id3;\n   if;";
		warmDfa(lexAtn, "if else id0; /* c */\r\n ");

		for (boolean discardOff : new boolean[] { true, false }) {
			List<String> expected = drainSliding(
				new SlidingWindowTokenStream(new TestLexer(lexAtn, new ANTLRInputStream(sample), true),
					Token.DEFAULT_CHANNEL, discardOff));
			List<String> actualStr = drainSliding(
				new SlidingWindowTokenStream(new TestLexer(lexAtn, CharStreams.fromString(sample), true),
					Token.DEFAULT_CHANNEL, discardOff));
			List<String> actualBytes = drainSliding(
				new SlidingWindowTokenStream(new TestLexer(lexAtn, bytesStream(sample), true),
					Token.DEFAULT_CHANNEL, discardOff));
			assertEquals("String parity mismatch (discardOff=" + discardOff + ")", expected, actualStr);
			assertEquals("Byte frontier parity mismatch (discardOff=" + discardOff + ")", expected, actualBytes);
		}
	}

	private static List<String> drainSliding(SlidingWindowTokenStream sw) {
		List<String> out = new ArrayList<String>();
		while (true) {
			Token t = sw.LT(1);
			out.add(formatTok(t));
			if (t.getType() == Token.EOF) {
				break;
			}
			sw.consume();
		}
		return out;
	}
}
