/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for compact 8-byte (1-{@code long}) packed {@link TokenList}
 * pages, seamless wide-page promotion on every coordinate overflow boundary,
 * {@link TokenListSupport} scanning/shifting across compact and wide pages, and
 * direct flat-batch reservation/commit.
 */
public class TestCompactTokenListAndFlatBatcher {

	private static Tuple2<TokenSource, CharStream> dummySource() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		TokenSource ts = new ListTokenSource(java.util.Collections.<Token>emptyList());
		return Tuple.create(ts, cs);
	}

	@Test
	public void testCompactOneLongPageAndSeamlessWidePromotionOnAllBoundaries() {
		Tuple2<TokenSource, CharStream> src = dummySource();
		TokenList list = new TokenList();

		// Page 0: compact tokens including EOF (len == 0 -> stop == start - 1) and channel 3
		list.appendPacked(src, 1, 0, 0, 4, 1, 0, null);
		list.appendPacked(src, 1022, 3, 5, 259, 16383, 1023, null); // max compact limits!
		list.appendPacked(src, Token.EOF, 0, 260, 259, 16383, 1023, null); // len == 0
		assertTrue(list.isCompactPackedPage(0));
		assertEquals(1, list.typeAtFast(0));
		assertEquals(0, list.channelAtFast(0));
		assertEquals(1022, list.typeAtFast(1));
		assertEquals(3, list.channelAtFast(1));
		assertEquals(Token.EOF, list.typeAtFast(2));

		// Materialize compact tokens and verify exact fields
		Token t0 = list.getFast(0);
		assertEquals(0, t0.getStartIndex());
		assertEquals(4, t0.getStopIndex());
		assertEquals(1, t0.getLine());
		assertEquals(0, t0.getCharPositionInLine());

		Token t1 = list.getFast(1);
		assertEquals(1022, t1.getType());
		assertEquals(3, t1.getChannel());
		assertEquals(5, t1.getStartIndex());
		assertEquals(259, t1.getStopIndex());
		assertEquals(16383, t1.getLine());
		assertEquals(1023, t1.getCharPositionInLine());

		Token t2 = list.getFast(2);
		assertEquals(Token.EOF, t2.getType());
		assertEquals(260, t2.getStartIndex());
		assertEquals(259, t2.getStopIndex());

		// Trigger mid-page promotion on page 0 via len == 256 (overflows 8-bit len)
		list.appendPacked(src, 7, 1, 300, 555, 20, 5, null);
		assertFalse(list.isCompactPackedPage(0));
		assertEquals(7, list.typeAtFast(3));
		assertEquals(1, list.channelAtFast(3));
		Token t3 = list.getFast(3);
		assertEquals(300, t3.getStartIndex());
		assertEquals(555, t3.getStopIndex());
		// Prior promoted slots still match exact coordinates
		assertEquals(1022, list.getFast(1).getType());

		// Fill to page 1 (starts at index PACKED_SIZE = 256) -> page 1 begins compact again!
		final int ps = TokenList.PACKED_SIZE;
		for (int i = 4; i < ps; i++) {
			list.appendPacked(src, 2, 1, i, i, 2, i & 127, null);
		}
		list.appendPacked(src, 9, 0, 1000, 1005, 10, 4, null); // index 256 -> page 1!
		assertTrue(list.isCompactPackedPage(1));
		assertEquals(9, list.typeAtFast(ps));
		assertEquals(0, list.channelAtFast(ps));

		// Scan across mixed/pure wide page 0 + compact page 1
		assertEquals(ps, list.scanPackedOnChannel(4, list.size, 0));
		long idxAndType = list.scanPackedOnChannelIndexAndType(4, list.size, 0);
		assertEquals(ps, (int) (idxAndType >>> 32));
		assertEquals(9, (int) idxAndType);

		// Page 2 starts directly wide (start >= 1<<19)
		for (int i = ps + 1; i < (ps << 1); i++) {
			list.appendPacked(src, 2, 1, i, i, 2, i & 127, null);
		}
		list.appendPacked(src, 42, 4, 600_000, 600_010, 20_000, 1500, null);
		assertFalse(list.isCompactPackedPage(2));
		Token tPage2 = list.getFast(ps << 1);
		assertEquals(42, tPage2.getType());
		assertEquals(4, tPage2.getChannel());
		assertEquals(600_000, tPage2.getStartIndex());
		assertEquals(600_010, tPage2.getStopIndex());
		assertEquals(20_000, tPage2.getLine());
		assertEquals(1500, tPage2.getCharPositionInLine());

		// Clear reuses page 0 and resets it back to compact mode!
		list.clear();
		list.appendPacked(src, 5, 0, 0, 1, 1, 0, null);
		assertTrue(list.isCompactPackedPage(0));
		assertEquals(5, list.getFast(0).getType());

		// Reuse page 0 directly in wide mode when first token overflows compact bounds
		list.clear();
		list.appendPacked(src, 5, 5, 0, 1, 1, 0, null);
		assertFalse(list.isCompactPackedPage(0));
		assertEquals(5, list.getFast(0).getChannel());
	}

	@Test
	public void testPrepareCommitCompactBatchPageAndMixedTransitions() {
		Tuple2<TokenSource, CharStream> src = dummySource();
		Tuple2<TokenSource, CharStream> otherSrc = dummySource();
		TokenList list = new TokenList();
		final int ps = TokenList.PACKED_SIZE;
		// First reservation enters packed mode on compact page 0
		long[] page = list.prepareCompactBatchPage(src);
		assertNotNull(page);
		assertEquals(0, list.currentPackedOffset());
		assertEquals(ps, list.compactBatchLimit(0, 1000));

		// Mismatched source returns null
		assertNull(list.prepareCompactBatchPage(otherSrc));

		// Write PACKED_SIZE (256) compact records directly and commit
		for (int i = 0; i < ps; i++) {
			page[i] = (((long) i) << TokenList.COMPACT_START_SHIFT)
				| (1L << TokenList.COMPACT_LEN_SHIFT)
				| (((long) (10 + 1)) << TokenList.COMPACT_TYPE_SHIFT)
				| (1L << TokenList.COMPACT_LINE_SHIFT)
				| (i & 0x3FFL);
		}
		list.commitCompactBatchPage(ps);
		list.commitCompactBatchPage(0); // no-op branch
		assertEquals(ps, list.size());
		assertEquals(10, list.getFast(ps - 1).getType());

		// Next reservation advances to page 1 inside chunk 1
		long[] page1 = list.prepareCompactBatchPage(src);
		assertNotNull(page1);
		assertEquals(0, list.currentPackedOffset());
		page1[0] = (((long) ps) << TokenList.COMPACT_START_SHIFT)
			| (1L << TokenList.COMPACT_LEN_SHIFT)
			| (12L << TokenList.COMPACT_TYPE_SHIFT)
			| (1L << TokenList.COMPACT_LINE_SHIFT);
		list.commitCompactBatchPage(1);
		assertEquals(ps + 1, list.size());
		assertEquals(11, list.typeAtFast(ps));

		// Promote page 1 to wide via overflowing token -> prepareCompactBatchPage returns null mid-wide-page
		list.appendPacked(src, 12, 0, 700_000, 700_002, 1, 0, null);
		assertNull(list.prepareCompactBatchPage(src));

		// Advance to chunk 2 boundary (index 512)
		for (int i = ps + 2; i < (ps << 1); i++) {
			list.appendPacked(src, 12, 0, i, i, 1, 0, null);
		}
		long[] page2 = list.prepareCompactBatchPage(src);
		assertNotNull(page2);
		assertEquals(0, list.currentPackedOffset());

		// Structural add/remove across multi-chunk boundaries exercises TokenListSupport shifts
		list.add(0, new CommonToken(99, "head"));
		assertEquals(99, list.get(0).getType());
		assertEquals((ps << 1) + 1, list.size());
		Token removed = list.remove(0);
		assertEquals(99, removed.getType());
		assertEquals(ps << 1, list.size());
	}

	@Test
	public void testScanMixedPackedChunkAcrossCompactAndWidePages() {
		Tuple2<TokenSource, CharStream> src = dummySource();
		TokenList list = new TokenList();

		// Mix object token at slot 0, then compact packed hidden tokens, then compact packed default token
		list.appendFast(new CommonToken(src, 1, 1, 0, 0));
		list.appendPacked(src, 2, 1, 1, 1, 1, 1, null);
		list.appendPacked(src, 3, 0, 2, 2, 1, 2, null);
		// Trigger mixed chunk materialization of slot 1 and verify scan finds slot 2
		assertNotNull(list.getFast(1));
		long hit = list.scanPackedOnChannelIndexAndType(0, list.size, 0);
		assertEquals(2, (int) (hit >>> 32));
		assertEquals(3, (int) hit);

		// Promote page to wide and scan across wide slot in mixed chunk
		list.appendPacked(src, 4, 1, 600_000, 600_001, 1, 0, null);
		list.appendPacked(src, 5, 0, 600_002, 600_003, 1, 0, null);
		long hitWide = list.scanPackedOnChannelIndexAndType(3, list.size, 0);
		assertEquals(4, (int) (hitWide >>> 32));
		assertEquals(5, (int) hitWide);
	}

	@Test
	public void testPrepareCompactBatchPageAtomicOnWideTailAtChunkBoundary() {
		Tuple2<TokenSource, CharStream> src = dummySource();
		TokenList list = new TokenList();
		// Add 1 object token at slot 0 so packed index pIdx lags size by 1
		list.appendFast(new CommonToken(src, 1, 0, 0, 0));
		// Fill up to chunk 0 boundary (index 256) with a wide token on the SECOND packed page (pIdx 128..254)
		for (int i = 1; i < 135; i++) {
			list.appendPacked(src, 2, 0, i, i, 1, 0, null);
		}
		list.appendPacked(src, 2, 0, 700_000, 700_005, 1, 0, null);
		for (int i = 136; i < 256; i++) {
			list.appendPacked(src, 2, 0, i, i, 1, 0, null);
		}
		assertEquals(256, list.size());
		assertTrue(list.isCurrentPageWide());
		// At off == CHUNK_SIZE with pOff != 0 and wide active page, prepareCompactBatchPage must return null atomically
		assertNull(list.prepareCompactBatchPage(src));
		// Subsequent append must still land cleanly at index 256 without corruption
		list.appendPacked(src, 3, 0, 256, 256, 1, 0, null);
		assertEquals(257, list.size());
		assertEquals(3, list.getFast(256).getType());
		assertEquals(2, list.getFast(255).getType());
	}

	private static org.antlr.v4.runtime.atn.ATN buildAsciiWordAndSpaceLexerAtn() {
		org.antlr.v4.runtime.atn.ATN atn = new org.antlr.v4.runtime.atn.ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 2);
		org.antlr.v4.runtime.atn.TokensStartState modeStart = new org.antlr.v4.runtime.atn.TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		// Rule 0 -> ID = 1: [a-z]+
		org.antlr.v4.runtime.atn.RuleStartState r0Start = new org.antlr.v4.runtime.atn.RuleStartState();
		r0Start.ruleIndex = 0;
		org.antlr.v4.runtime.atn.RuleStopState r0Stop = new org.antlr.v4.runtime.atn.RuleStopState();
		r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		org.antlr.v4.runtime.atn.BasicState r0Mid = new org.antlr.v4.runtime.atn.BasicState();
		r0Mid.ruleIndex = 0;
		atn.addState(r0Start);
		atn.addState(r0Mid);
		atn.addState(r0Stop);
		r0Start.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(r0Mid, 'a', 'z'));
		r0Mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r0Start));
		r0Mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r0Stop));
		modeStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r0Start));

		// Rule 1 -> WS = 2: ' '+ -> skip
		org.antlr.v4.runtime.atn.RuleStartState r1Start = new org.antlr.v4.runtime.atn.RuleStartState();
		r1Start.ruleIndex = 1;
		org.antlr.v4.runtime.atn.RuleStopState r1Stop = new org.antlr.v4.runtime.atn.RuleStopState();
		r1Stop.ruleIndex = 1;
		r1Start.stopState = r1Stop;
		org.antlr.v4.runtime.atn.BasicState r1Mid = new org.antlr.v4.runtime.atn.BasicState();
		r1Mid.ruleIndex = 1;
		org.antlr.v4.runtime.atn.BasicState r1Act = new org.antlr.v4.runtime.atn.BasicState();
		r1Act.ruleIndex = 1;
		atn.addState(r1Start);
		atn.addState(r1Mid);
		atn.addState(r1Act);
		atn.addState(r1Stop);
		r1Start.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(r1Mid, ' '));
		r1Mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r1Start));
		r1Mid.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(r1Act, 1, 0, false));
		r1Act.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r1Stop));
		modeStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r1Start));

		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[]{r0Start, r1Start};
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[]{r0Stop, r1Stop};
		atn.ruleToTokenType = new int[]{1, 2};
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[]{org.antlr.v4.runtime.atn.LexerSkipAction.INSTANCE};
		atn.defineDecisionState(modeStart);
		atn.modeToDFA = new org.antlr.v4.runtime.dfa.DFA[]{new org.antlr.v4.runtime.dfa.DFA(modeStart, 0)};
		return atn;
	}

	private static Lexer newWordLexer(org.antlr.v4.runtime.atn.ATN atn, String text) {
		Vocabulary vocab = new VocabularyImpl(new String[]{null, null, null}, new String[]{null, "ID", "WS"});
		return new LexerInterpreter("Word.g4", vocab,
			java.util.Arrays.asList("ID", "WS"),
			java.util.Collections.singletonList("DEFAULT_MODE"),
			atn, CharStreams.fromString(text));
	}

	@Test
	public void testFlatBatchLargeInputOverflowAndInterpStartIndexSync() {
		org.antlr.v4.runtime.atn.ATN atn = buildAsciiWordAndSpaceLexerAtn();
		// Warm up DFA across 3 files so state count stabilizes and flat lexer table builds automatically
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			sb.append("foo bar ");
		}
		String warmInput = sb.toString();
		for (int r = 0; r < 3; r++) {
			CommonTokenStream warmStream = new CommonTokenStream(newWordLexer(atn, warmInput));
			warmStream.fill();
			assertEquals(801, warmStream.size());
		}
		assertTrue(atn.modeToDFA[0].ensureFlatLexerReady(1));

		// Feed >512 KiB input (crossing 1<<19 compact start bound) through the same warmed DFA
		StringBuilder large = new StringBuilder(560_000);
		for (int i = 0; i < 70_000; i++) {
			large.append("ab cd ef");
		}
		String largeText = large.toString();
		CommonTokenStream largeStream = new CommonTokenStream(newWordLexer(atn, largeText));
		largeStream.fill();
		assertEquals(Token.EOF, largeStream.get(largeStream.size() - 1).getType());
		Token lastReal = largeStream.get(largeStream.size() - 2);
		assertEquals("ef", lastReal.getText());
		assertTrue(lastReal.getStartIndex() > (1 << 19));

		// Verify interpreter startIndex sync matches last flat-scanned token on small warmed input
		CharStream smallInput = CharStreams.fromString("alpha beta gamma");
		Lexer smallLex = new LexerInterpreter("Word.g4",
			new VocabularyImpl(new String[]{null, null, null}, new String[]{null, "ID", "WS"}),
			java.util.Arrays.asList("ID", "WS"),
			java.util.Collections.singletonList("DEFAULT_MODE"),
			atn, smallInput);
		CommonTokenStream smallStream = new CommonTokenStream(smallLex);
		smallStream.fetch(2);
		assertEquals("beta", smallLex.getInterpreter().getText(smallInput));
	}
}
