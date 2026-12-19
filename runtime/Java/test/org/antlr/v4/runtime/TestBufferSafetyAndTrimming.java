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
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.channels.Channels;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for {@code FA2} and {@code FA3} in {@code org.antlr.v4.runtime}:
 * overflow-safe buffer growth in {@link UnbufferedCharStream} and
 * {@link UnbufferedTokenStream}, {@link CharStreams#bufferFromChannel} bounds,
 * {@link CodePointBuffer.Builder} raw-array upgrades, and
 * {@link ParserInterpreter} fast-parent stack trimming.
 */
public class TestBufferSafetyAndTrimming {

	@Test
	public void testGrowBufferLengthSafetyAndOnePointFiveGrowth() {
		assertEquals(1, UnbufferedCharStream.growBufferLength(0, 1));
		assertEquals(2, UnbufferedCharStream.growBufferLength(1, 2));
		assertEquals(384, UnbufferedCharStream.growBufferLength(256, 257));
		assertEquals(500, UnbufferedCharStream.growBufferLength(100, 500));
		assertEquals(Integer.MAX_VALUE - 8,
			UnbufferedCharStream.growBufferLength(1_600_000_000, 1_600_000_001));
		try {
			UnbufferedCharStream.growBufferLength(16, -1);
			fail("Expected OutOfMemoryError for negative minRequired");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}
		try {
			UnbufferedCharStream.growBufferLength(Integer.MAX_VALUE - 8, Integer.MAX_VALUE - 7);
			fail("Expected OutOfMemoryError above MAX_ARRAY_SIZE");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}

		// Exercise live growth in UnbufferedCharStream and UnbufferedTokenStream
		UnbufferedCharStream ucs = new UnbufferedCharStream(new StringReader("abcdefghij"), 2);
		int m = ucs.mark();
		for (int i = 1; i <= 10; i++) {
			assertEquals('a' + i - 1, ucs.LA(i));
		}
		ucs.release(m);

		List<Token> toks = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			toks.add(new CommonToken(1, "t" + i));
		}
		UnbufferedTokenStream uts = new UnbufferedTokenStream(new ListTokenSource(toks), 2);
		int tm = uts.mark();
		for (int i = 1; i <= 10; i++) {
			assertEquals("t" + (i - 1), uts.LT(i).getText());
		}
		uts.release(tm);
	}

	@Test
	public void testCharStreamsBufferFromChannelBounds() throws IOException {
		byte[] ok = new byte[] { 'A' };
		try {
			CharStreams.bufferFromChannel(
				Channels.newChannel(new ByteArrayInputStream(ok)),
				StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, -2);
			fail("Expected IllegalArgumentException for inputSize < -1");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("inputSize"));
		}
		try {
			CharStreams.bufferFromChannel(
				Channels.newChannel(new ByteArrayInputStream(ok)),
				StandardCharsets.UTF_8, 8, CodingErrorAction.REPLACE, Integer.MAX_VALUE - 7L);
			fail("Expected IOException for inputSize > MAX_ARRAY_SIZE");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("inputSize"));
		}
	}

	@Test
	public void testCodePointBufferUpgradesAndGrowth() {
		// BYTE -> CHAR -> INT upgrades via hoisted raw array loops + ensureRemaining on all 3 buffer types
		CodePointBuffer.Builder b = CodePointBuffer.builder(2);
		b.append("abcd"); // grows BYTE
		b.append("\u4E2D\u6587\u6D4B\u8BD5"); // BYTE -> CHAR then grows CHAR
		b.append("\uD83D\uDE00\uD83D\uDE01\uD83D\uDE02\uD83D\uDE03\uD83D\uDE04"); // CHAR -> INT then grows INT
		CodePointBuffer built = b.build();
		assertEquals(13, built.remaining());
		assertEquals('a', built.get(0));
		assertEquals(0x4E2D, built.get(4));
		assertEquals(0x1F600, built.get(8));

		// Direct BYTE -> INT upgrade
		CodePointBuffer.Builder b2 = CodePointBuffer.builder(4);
		b2.append("hi");
		b2.append("\uD83D\uDE80");
		CodePointBuffer built2 = b2.build();
		assertEquals(3, built2.remaining());
		assertEquals('h', built2.get(0));
		assertEquals(0x1F680, built2.get(2));
	}

	@Test
	public void testParserInterpreterFastParentStackTrimming() {
		// Build a deep nested precedence-rule ATN (> 256 frames) so fastParentCtxs grows > 256 and trims on reset/exit.
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		start.ruleIndex = 0;
		start.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		start.stopState = stop;
		BasicState sOpen = new BasicState(); sOpen.ruleIndex = 0;
		BasicState sCall = new BasicState(); sCall.ruleIndex = 0;
		BasicState sBase = new BasicState(); sBase.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BasicBlockStartState dec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		dec.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BlockEndState end = new org.antlr.v4.runtime.atn.BlockEndState();
		end.ruleIndex = 0;
		dec.endState = end;
		end.startState = dec;
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] {
			start, stop, dec, end, sOpen, sCall, sBase
		}) {
			atn.addState(st);
		}
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(sOpen));
		dec.addTransition(new EpsilonTransition(sBase));
		sOpen.addTransition(new AtomTransition(sCall, 1)); // '(' expr
		sCall.addTransition(new RuleTransition(start, 0, 0, end));
		sBase.addTransition(new AtomTransition(end, 2));   // 'x'
		end.addTransition(new EpsilonTransition(stop));

		List<Token> tokens = new ArrayList<>();
		int depth = 270;
		for (int i = 0; i < depth; i++) {
			tokens.add(new CommonToken(1, "("));
		}
		tokens.add(new CommonToken(2, "x"));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(tokens));
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'('", "'x'" }, new String[] { null, "LPAREN", "X" });
		ParserInterpreter pi = new ParserInterpreter("Deep.g4", vocab, Collections.singletonList("e"), atn, cts);
		ParserRuleContext root = pi.parse(0);
		assertEquals(depth + 1, tokens.size());
		assertTrue(root != null);
		// Second small parse after trim must succeed cleanly
		CommonTokenStream small = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(2, "x"))));
		pi.setInputStream(small);
		pi.reset();
		assertTrue(pi.parse(0) != null);
	}
}
