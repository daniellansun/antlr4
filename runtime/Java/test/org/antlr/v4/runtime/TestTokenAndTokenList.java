/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.StubRecognizer;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.tok;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link CommonToken}, {@link CommonTokenFactory},
 * {@link ListTokenSource}, {@link TokenList}, and {@link TokenListSupport},
 * covering compact 8-byte pages, 16-byte wide pages, chunk directory growth,
 * batch page commit/overflow, channel scans, and full {@link List} contracts.
 */
public class TestTokenAndTokenList {

	private static Tuple2<TokenSource, CharStream> sourcePair(String text) {
		CharStream cs = CharStreams.fromString(text);
		TokenSource src = new ListTokenSource(Collections.<Token>emptyList());
		return Tuple.create(src, cs);
	}

	private static CommonToken ct(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	@Test
	public void testCommonTokenFactoryAndListTokenSourceContracts() {
		// CommonToken constructors, mutators, getText fallback/OOB, and toString formatting
		CommonToken t1 = new CommonToken(5);
		assertEquals(5, t1.getType());
		assertEquals(Token.DEFAULT_CHANNEL, t1.getChannel());
		assertEquals(-1, t1.getCharPositionInLine());
		assertEquals(-1, t1.getTokenIndex());
		assertNull(t1.getText());
		assertNull(t1.getTokenSource());
		assertNull(t1.getInputStream());

		CommonToken t2 = new CommonToken(3, "hello");
		t2.setLine(4);
		t2.setCharPositionInLine(9);
		t2.setChannel(Token.HIDDEN_CHANNEL);
		t2.setStartIndex(10);
		t2.setStopIndex(14);
		t2.setTokenIndex(2);
		assertEquals(4, t2.getLine());
		assertEquals(9, t2.getCharPositionInLine());
		assertEquals(Token.HIDDEN_CHANNEL, t2.getChannel());
		assertEquals(10, t2.getStartIndex());
		assertEquals(14, t2.getStopIndex());
		assertEquals(2, t2.getTokenIndex());
		assertEquals("hello", t2.getText());

		CommonToken copy = new CommonToken(t2);
		assertEquals(t2.getType(), copy.getType());
		assertEquals(t2.getText(), copy.getText());
		assertEquals(t2.getChannel(), copy.getChannel());
		assertEquals(t2.getStartIndex(), copy.getStartIndex());
		assertEquals(t2.getStopIndex(), copy.getStopIndex());
		assertEquals(t2.getTokenIndex(), copy.getTokenIndex());

		// Copy from non-CommonToken
		Token nonCommon = new LexerTestSupport.NonWritableToken(7, 2, "custom", 4);
		CommonToken fromNonCommon = new CommonToken(nonCommon);
		assertEquals(7, fromNonCommon.getType());
		assertEquals(2, fromNonCommon.getChannel());
		assertEquals("custom", fromNonCommon.getText());

		// Source-backed getText, OOB bounds, null input, and toString variants
		CharStream cs = CharStreams.fromString("abcdef");
		Tuple2<TokenSource, CharStream> pair = Tuple.create((TokenSource) null, cs);
		CommonToken fromSrc = new CommonToken(pair, 1, Token.DEFAULT_CHANNEL, 1, 3);
		assertEquals("bcd", fromSrc.getText());
		fromSrc.setText("override");
		assertEquals("override", fromSrc.getText());
		assertEquals("<EOF>", new CommonToken(pair, 1, 0, 0, 99).getText());
		assertEquals("<EOF>", new CommonToken(pair, 1, 0, 99, 100).getText());
		assertNull(new CommonToken(Tuple.create((TokenSource) null, (CharStream) null), 1, 0, 0, 2).getText());
		assertNull(new CommonToken(Token.EOF).getText());

		CommonToken esc = new CommonToken(1, "a\nb\rc\td");
		esc.setChannel(1);
		String sEsc = esc.toString();
		assertTrue(sEsc.contains("\\n"));
		assertTrue(sEsc.contains("\\r"));
		assertTrue(sEsc.contains("\\t"));
		assertTrue(sEsc.contains("channel=1"));
		assertTrue(new CommonToken(1).toString().contains("<no text>"));

		StubRecognizer rec = new StubRecognizer("T.g4", "r") {
			@Override public Vocabulary getVocabulary() {
				return new VocabularyImpl(new String[] { null, "'id'" }, new String[] { null, "ID" });
			}
		};
		assertTrue(t2.toString(rec).contains("3") || t2.toString(rec).contains("hello"));
		assertTrue(fromSrc.toString(rec).contains("'id'"));

		// CommonTokenFactory: DEFAULT vs copyText=true (with/without input, explicit text, 2-arg create)
		TokenFactory def = CommonTokenFactory.DEFAULT;
		Token defTok = def.create(pair, 1, null, 0, 0, 2, 1, 0);
		assertEquals("abc", defTok.getText());
		assertEquals("explicit", def.create(pair, 1, "explicit", 0, 0, 2, 1, 0).getText());
		assertEquals("two", def.create(2, "two").getText());

		CommonTokenFactory copyFac = new CommonTokenFactory(true);
		CommonToken copied = copyFac.create(pair, 1, null, 0, 1, 3, 2, 1);
		assertEquals("bcd", copied.getText());
		assertEquals("bcd", copied.text);
		assertNull(copyFac.create(Tuple.create((TokenSource) null, (CharStream) null), 1, null, 0, 0, 2, 1, 0).getText());
		assertEquals("keep", copyFac.create(pair, 1, "keep", 0, 0, 2, 1, 0).getText());

		// ListTokenSource: null check, empty, multi-line/newline coords, null-text/stop=-1, sourceName, factory
		assertThrows(NullPointerException.class, () -> new ListTokenSource(null));
		ListTokenSource empty = new ListTokenSource(Collections.<Token>emptyList());
		assertEquals(1, empty.getLine());
		assertEquals(0, empty.getCharPositionInLine());
		assertNull(empty.getInputStream());
		assertEquals("List", empty.getSourceName());
		assertEquals(Token.EOF, empty.nextToken().getType());
		assertEquals(Token.EOF, empty.nextToken().getType());

		CommonToken a = new CommonToken(pair, 1, 0, 0, 1);
		a.setLine(1);
		a.setCharPositionInLine(0);
		a.setText("a\nb");
		CommonToken b = new CommonToken(2, "xy");
		b.setLine(2);
		b.setCharPositionInLine(1);
		b.setStartIndex(3);
		b.setStopIndex(4);
		ListTokenSource lts = new ListTokenSource(Arrays.<Token>asList(a, b), "custom-src");
		assertEquals("custom-src", lts.getSourceName());
		assertSame(cs, lts.getInputStream());
		assertEquals(1, lts.getLine());
		assertEquals(0, lts.getCharPositionInLine());
		assertSame(a, lts.nextToken());
		assertEquals(2, lts.getLine());
		assertEquals(1, lts.getCharPositionInLine());
		assertSame(b, lts.nextToken());
		assertEquals(2, lts.getLine());
		assertEquals(3, lts.getCharPositionInLine());
		Token eof1 = lts.nextToken();
		assertEquals(Token.EOF, eof1.getType());
		assertEquals(5, eof1.getStartIndex());
		assertSame(eof1, lts.nextToken());
		assertEquals(2, lts.getLine());
		assertEquals(3, lts.getCharPositionInLine());

		// Trailing newline in last token updates line/col; null text + stopIndex=-1
		CommonToken nlTok = new CommonToken(1, "ab\n");
		nlTok.setLine(3);
		nlTok.setCharPositionInLine(2);
		ListTokenSource nlSrc = new ListTokenSource(Collections.<Token>singletonList(nlTok));
		nlSrc.nextToken();
		assertEquals(4, nlSrc.getLine());
		assertEquals(0, nlSrc.getCharPositionInLine());

		CommonToken nullTextNoStop = new CommonToken(1, null);
		nullTextNoStop.setStopIndex(-1);
		ListTokenSource nullSrc = new ListTokenSource(Collections.<Token>singletonList(nullTextNoStop));
		assertSame(nullTextNoStop, nullSrc.nextToken());
		assertEquals(0, nullSrc.getLine());
		assertEquals(-1, nullSrc.getCharPositionInLine());
		Token nullEof = nullSrc.nextToken();
		assertEquals(Token.EOF, nullEof.getType());
		assertEquals(-1, nullEof.getStartIndex());
		nullSrc.setTokenFactory(copyFac);
		assertSame(copyFac, nullSrc.getTokenFactory());

		// Source name derived from token's CharStream when explicit name is null
		CommonToken fromNamedCs = new CommonToken(Tuple.create((TokenSource) null, CharStreams.fromString("z", "from-cs")), 1, 0, 0, 0);
		assertEquals("from-cs", new ListTokenSource(Collections.<Token>singletonList(fromNamedCs)).getSourceName());
	}

	@Test
	public void testTokenListContractsChunkBoundariesClearModesAndEdits() {
		final TokenList list = new TokenList();
		assertEquals(0, list.size());
		assertTrue(list.isEmpty());
		assertThrows(IndexOutOfBoundsException.class, () -> list.get(0));
		assertThrows(IndexOutOfBoundsException.class, () -> list.get(-1));

		// Grow across >4 chunks (>1024 tokens) exercising directory doubling
		int total = 1100;
		for (int i = 0; i < total; i++) {
			list.appendFast(ct(i % 7 + 1, i % 2, "t" + i, i));
		}
		assertEquals(total, list.size());
		assertEquals("t0", list.get(0).getText());
		assertEquals("t255", list.get(255).getText());
		assertEquals("t256", list.get(256).getText());
		assertEquals("t1099", list.get(1099).getText());
		assertEquals(list.get(512).getType(), list.typeAtFast(512));

		// set, add(index, elem), remove(index), toArray, iterator, listIterator
		CommonToken repl = ct(99, 0, "repl", 300);
		Token old = list.set(300, repl);
		assertEquals("t300", old.getText());
		assertSame(repl, list.get(300));
		list.add(0, ct(88, 0, "head", 0));
		assertEquals(total + 1, list.size());
		assertEquals("head", list.get(0).getText());
		assertEquals("head", list.remove(0).getText());
		assertEquals(total, list.size());

		// add/remove at tail, middle across chunk boundary, and out-of-bounds
		list.add(list.size(), ct(77, 0, "tail", total));
		assertEquals("tail", list.remove(list.size() - 1).getText());
		assertThrows(IndexOutOfBoundsException.class, () -> list.set(list.size(), ct(1, 0, "x", 0)));
		assertThrows(IndexOutOfBoundsException.class, () -> list.add(-1, ct(1, 0, "x", 0)));
		assertThrows(IndexOutOfBoundsException.class, () -> list.add(list.size() + 1, ct(1, 0, "x", 0)));
		assertThrows(IndexOutOfBoundsException.class, () -> list.remove(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> list.remove(list.size()));

		// clear retains chunk 0 for small lists, releases extra directory for multi-chunk lists
		list.clear();
		assertEquals(0, list.size());
		list.appendFast(ct(1, 0, "a", 0));
		list.appendFast(ct(2, 0, "b", 1));
		Object[] arr = list.toArray();
		assertEquals(2, arr.length);
		Token[] typed = list.toArray(new Token[0]);
		assertEquals(2, typed.length);
		Token[] exact = new Token[4];
		assertSame(exact, list.toArray(exact));
		assertNull(exact[2]);
		assertTrue(list.contains(list.get(0)));
		assertEquals(1, list.indexOf(list.get(1)));
		assertEquals(1, list.lastIndexOf(list.get(1)));
		Iterator<Token> it = list.iterator();
		assertTrue(it.hasNext());
		assertEquals("a", it.next().getText());
		ListIterator<Token> lit = list.listIterator(2);
		assertTrue(lit.hasPrevious());
		assertEquals("b", lit.previous().getText());
		list.clear();
		assertTrue(list.isEmpty());
	}

	@Test
	public void testCompactAndWidePackedPagesPromotionBatchCommitAndOverflow() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		Tuple2<TokenSource, CharStream> otherSrc = sourcePair("xyz");
		TokenList list = new TokenList();

		// Empty state inspectors
		assertFalse(list.hasDeltaChunk(0));
		assertFalse(list.hasDeltaChunk(-1));
		assertFalse(list.isCompactPackedPage(0));
		assertFalse(list.isCompactPackedPage(-1));
		assertFalse(list.isCurrentPageWide());

		// Object-mode clear -> prepareCompactBatchPage at off==0
		list.appendFast(ct(1, 0, "a", 0));
		list.clear();
		long[] page0 = list.prepareCompactBatchPage(src);
		assertNotNull(page0);
		assertTrue(list.isCompactPackedPage(0));
		assertFalse(list.isCompactPackedPage(-1));
		assertFalse(list.isCompactPackedPage(99));
		assertFalse(list.isCompactPackedPage(1));
		list.commitBatchPage(0, 0);
		assertEquals(0, list.size());

		// Write 1 compact token via batch page and commit
		page0[0] = TokenListSupport.packCompact(0, 1, 1, 0, 1, 0);
		list.commitCompactBatchPage(1);
		assertEquals(1, list.size());
		assertFalse(list.isCurrentPageWide());
		assertSame(page0, list.prepareCompactBatchPage(src));
		assertNull(list.prepareCompactBatchPage(otherSrc));
		assertEquals(1, list.typeAtFast(0));
		assertEquals(0, list.channelAtFast(0));

		// Promote page 0 to wide via charPos > 1023
		list.appendPacked(src, 1, 0, 1, 1, 1, 2000, null);
		assertTrue(list.isCurrentPageWide());
		assertFalse(list.isCompactPackedPage(0));
		assertNull(list.prepareCompactBatchPage(src));
		assertNotNull(list.prepareBatchPage(src));
		Token w1 = list.get(1);
		assertEquals(2000, w1.getCharPositionInLine());

		// Clear in packed mode retains page0; next wide append allocates pageB; mixed chunk boundary on wide page
		list.clear();
		list.appendPacked(src, 1, 0, 0, 0, 1, 2000, null);
		assertTrue(list.isCurrentPageWide());
		for (int i = 1; i < 256; i++) {
			list.appendFast(ct(1, 0, "x", i));
		}
		list.appendPacked(src, 1, 0, 1, 1, 1, 1, null);
		assertEquals(257, list.size());
		assertTrue(list.isCurrentPageWide());

		// Mixed chunk rejects prepareBatchPage
		list.appendFast(ct(1, 0, "m", 257));
		assertNull(list.prepareBatchPage(src));
		assertTrue(list.hasDeltaChunk(0));
		assertFalse(list.hasDeltaChunk(-1));
		assertFalse(list.hasDeltaChunk(99));
		assertFalse(list.hasDeltaChunk(2));

		// Seamless wide promotion on every compact bit-width boundary
		int[][] wideCases = {
			{ 1, 0, 1 << 19, (1 << 19) + 1, 1, 0 },
			{ 1, 0, 0, 300, 1, 0 },
			{ 1023, 0, 0, 1, 1, 0 },
			{ 1, 4, 0, 1, 1, 0 },
			{ 1, 0, 0, 1, 1 << 14, 0 },
			{ 1, 0, 0, 1, 1, 1 << 10 }
		};
		for (int[] c : wideCases) {
			TokenList tl = new TokenList();
			tl.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
			assertTrue(tl.isCompactPackedPage(0));
			tl.appendPacked(src, c[0], c[1], c[2], c[3], c[4], c[5], null);
			assertFalse(tl.isCompactPackedPage(0));
			assertTrue(tl.isCurrentPageWide());
			assertEquals(c[0], tl.typeAtFast(1));
			assertEquals(c[1], tl.channelAtFast(1));
			Token mat = tl.get(1);
			assertEquals(c[0], mat.getType());
			assertEquals(c[1], mat.getChannel());
			assertEquals(c[2], mat.getStartIndex());
			assertEquals(c[3], mat.getStopIndex());
			assertEquals(c[4], mat.getLine());
			assertEquals(c[5], mat.getCharPositionInLine());
		}
		// Unpackable values (type < -1, channel < 0) store an object slot while keeping page 0 compact
		int[][] unpackableCases = { { -2, 0 }, { 1, -1 } };
		for (int[] u : unpackableCases) {
			TokenList tl = new TokenList();
			tl.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
			tl.appendPacked(src, u[0], u[1], 0, 1, 1, 0, null);
			assertEquals(u[0], tl.get(1).getType());
			assertEquals(u[1], tl.get(1).getChannel());
		}

		// Explicit non-null text forces wide page (or object slot) and preserves text
		TokenList textOverride = new TokenList();
		textOverride.appendPacked(src, 1, 0, 0, 0, 1, 0, "explicit-text");
		assertEquals("explicit-text", textOverride.get(0).getText());

		// Atomic prepareCompactBatchPage at chunk boundary when previous tail is wide
		TokenList atomic = new TokenList();
		for (int i = 0; i < 255; i++) {
			atomic.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		}
		atomic.appendPacked(src, 1, 0, 0, 0, 1, 2000, null); // promotes page 0 to wide at index 255
		assertEquals(256, atomic.size());
		long[] page1 = atomic.prepareCompactBatchPage(src);
		assertNotNull(page1);
		assertTrue(atomic.isCompactPackedPage(1));
		page1[0] = TokenListSupport.packCompact(0, 1, 5, 0, 1, 0);
		atomic.commitCompactBatchPage(1);
		assertEquals(5, atomic.typeAtFast(256));
		assertEquals(257, atomic.size());

		// Null set + packed directory doubling past INITIAL_CHUNK_DIR (>1200 packed tokens) + mid-list edits
		TokenList bigPacked = new TokenList();
		for (int i = 0; i < 1200; i++) {
			bigPacked.appendPacked(src, (i % 5) + 1, i % 2, 0, 0, 1, 0, null);
		}
		assertEquals(1200, bigPacked.size());
		assertEquals(bigPacked.typeAtFast(1024), bigPacked.get(1024).getType());
		bigPacked.set(10, null);
		assertNull(bigPacked.get(10));
		bigPacked.add(5, ct(42, 0, "ins", 5));
		assertEquals(42, bigPacked.get(5).getType());
		assertEquals(42, bigPacked.remove(5).getType());
		assertEquals(1200, bigPacked.size());

		// Delta directory growth past INITIAL_CHUNK_DIR=4 & packedIndexOf with c >= deltas.length
		TokenList deltaGrow = new TokenList();
		for (int c = 0; c < 2; c++) {
			deltaGrow.appendFast(ct(1, 0, "o", c * 256));
			deltaGrow.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
			for (int i = 2; i < 256; i++) deltaGrow.appendFast(ct(1, 0, "o", c * 256 + i));
		}
		for (int i = 0; i < 4 * 256; i++) deltaGrow.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertEquals(1, deltaGrow.get(5 * 256).getType());
		deltaGrow.appendFast(ct(1, 0, "o", deltaGrow.size()));
		deltaGrow.appendPacked(src, 1, 0, 1, 1, 1, 1, null);
		assertTrue(deltaGrow.hasDeltaChunk(1));
		assertTrue(deltaGrow.hasDeltaChunk(6));
		assertEquals(1, deltaGrow.get(deltaGrow.size() - 1).getType());

		// packMaterializedToken guards
		CommonToken ok = ct(5, 0, "ok", 3);
		assertTrue(TokenList.packMaterializedToken(ok, 3) >= 0L);
		assertEquals(-2L, TokenList.packMaterializedToken(null, 3));
		assertEquals(-2L, TokenList.packMaterializedToken(ok, 4));
		CommonToken subCt = new CommonToken(5, "sub") {};
		subCt.setTokenIndex(3);
		assertEquals(-2L, TokenList.packMaterializedToken(subCt, 3));
	}

	@Test
	public void testTokenListScanOnChannelCrossPageAndSupportGuards() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		Tuple2<TokenSource, CharStream> otherSrc = sourcePair("xyz");
		CommonTokenStream dummyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));

		// 1. Object-mode list & fresh pure-packed list with chunks == null
		TokenList objList = new TokenList();
		objList.appendFast(ct(1, 0, "a", 0));
		assertEquals(1, objList.scanAndGetPackedOnChannel(dummyCts, 0, 1, 0).getType());

		TokenList freshPacked = new TokenList();
		freshPacked.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		freshPacked.appendPacked(src, 4, 0, 1, 1, 1, 1, null);
		assertNull(freshPacked.chunks);
		assertEquals(4, freshPacked.scanAndGetPackedOnChannel(dummyCts, 0, 2, 0).getType());

		// 2. Chunk crossing packed page boundary: compact->compact AND compact->wide
		for (boolean wideSecond : new boolean[] { false, true }) {
			TokenList cross = new TokenList();
			cross.appendFast(ct(1, 1, "h", 0));
			for (int i = 0; i < 10; i++) cross.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
			for (int i = 11; i < 256; i++) cross.appendFast(ct(1, 1, "h", i));
			for (int i = 0; i < 246; i++) cross.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
			cross.appendPacked(src, wideSecond ? 9 : 7, 0, 1, 1, 1, wideSecond ? 2000 : 1, null);
			Token found = cross.scanAndGetPackedOnChannel(dummyCts, 256, cross.size(), 0);
			assertNotNull(found);
			assertEquals(wideSecond ? 9 : 7, found.getType());
			assertEquals(256 + 246, dummyCts.p);
		}

		// 3. Materialized hidden token skipped, cross-chunk continuation, and materialized EOF on hidden channel
		TokenList matScan = new TokenList();
		for (int i = 0; i < 256; i++) matScan.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		assertEquals(1, matScan.get(0).getChannel());
		assertNull(matScan.scanAndGetPackedOnChannel(dummyCts, 0, 256, 0));
		matScan.appendPacked(src, 11, 0, 0, 0, 1, 0, null);
		assertEquals(11, matScan.scanAndGetPackedOnChannel(dummyCts, 0, matScan.size(), 0).getType());
		assertEquals(256, dummyCts.p);

		TokenList eofScan = new TokenList();
		eofScan.appendPacked(src, Token.EOF, 1, 0, 0, 1, 0, null);
		Token matEof = eofScan.get(0);
		assertSame(matEof, eofScan.scanAndGetPackedOnChannel(dummyCts, 0, 1, 0));

		// 4. Mixed delta chunk, pure object chunks past bases.length, and pure packed chunks past deltaDir/dir length
		TokenList mixedDirs = new TokenList();
		mixedDirs.appendFast(ct(1, 1, "h", 0));
		mixedDirs.appendPacked(src, 2, 0, 0, 0, 1, 0, null);
		for (int i = 2; i < 256; i++) mixedDirs.appendFast(ct(1, 1, "h", i));
		assertEquals(2, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 0, 256, 0).getType());
		for (int c = 1; c <= 5; c++) {
			for (int i = 0; i < 256; i++) {
				mixedDirs.appendFast(ct(c == 5 && i == 0 ? 15 : 1, c == 5 && i == 0 ? 0 : 1, "o", c * 256 + i));
			}
		}
		assertEquals(15, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 256, mixedDirs.size(), 0).getType());
		assertEquals(15, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 5 * 256, mixedDirs.size(), 0).getType());

		TokenList dirBounds = new TokenList();
		dirBounds.appendFast(ct(1, 1, "h", 0));
		dirBounds.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		for (int i = 2; i < 256; i++) dirBounds.appendFast(ct(1, 1, "h", i));
		for (int i = 0; i < 5 * 256; i++) {
			dirBounds.appendPacked(src, i == 4 * 256 ? 21 : 1, i == 4 * 256 ? 0 : 1, 0, 0, 1, 0, null);
		}
		assertEquals(21, dirBounds.scanAndGetPackedOnChannel(dummyCts, 5 * 256, dirBounds.size(), 0).getType());

		// 5. scanPackedOnChannel & scanPackedOnChannelIndexAndType across compact, wide, mixed, and EOF
		TokenList scanList = new TokenList();
		scanList.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		scanList.appendPacked(src, 2, 1, 1, 1, 1, 1, null);
		scanList.appendPacked(src, 3, 0, 2, 2, 1, 2000, null); // promotes page 0 to wide
		scanList.appendFast(ct(4, 1, "obj-h", 3));
		scanList.appendFast(ct(5, 0, "obj-on", 4));
		scanList.appendPacked(src, Token.EOF, 1, 5, 4, 1, 5, null);
		assertEquals(2, scanList.scanPackedOnChannel(1, scanList.size(), 0));
		assertEquals(4, scanList.scanPackedOnChannel(3, scanList.size(), 0));
		assertEquals(5, scanList.scanPackedOnChannel(5, scanList.size(), 0));
		long packedHit = scanList.scanPackedOnChannelIndexAndType(1, scanList.size(), 0);
		assertEquals(2, (int) (packedHit >>> 32));
		assertEquals(3, (int) packedHit);
		long objHit = scanList.scanPackedOnChannelIndexAndType(3, scanList.size(), 0);
		assertEquals(4, (int) (objHit >>> 32));
		assertEquals(5, (int) objHit);

		// 6. TokenListSupport guards: ensurePackedDirCapacity, tryAppendCompactOverflowToken, resetPackedState, appendFastCold
		TokenList dirList = new TokenList();
		dirList.ensurePackedDirCapacity(TokenList.INITIAL_CHUNK_DIR);
		assertNull(dirList.chunkPackedBase);
		dirList.ensurePackedDirCapacity(12);
		assertNotNull(dirList.chunkPackedBase);
		assertNotNull(dirList.packedMetaA);
		dirList.ensurePackedDirCapacity(20);

		TokenList ov = new TokenList();
		long tc = (1L << 32) | 0L;
		long ssOk = (0L << 32) | 1L;
		long lcOk = (1L << 32) | 0L;
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		assertNotNull(ov.prepareCompactBatchPage(src));
		assertFalse(ov.tryAppendCompactOverflowToken(otherSrc, tc, ssOk, lcOk));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, (((long) -1) << 32), lcOk));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, (((long) (1 << 19)) << 32), lcOk));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, (((long) -1) << 32)));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, (((long) (1 << 14)) << 32)));
		assertTrue(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		for (int i = 1; i < 256; i++) ov.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		ov.appendFast(ct(1, 0, "o", 256));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));

		TokenList wideOv = new TokenList();
		wideOv.appendPacked(src, 1, 0, 0, 0, 1, 2000, null);
		assertFalse(wideOv.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));

		TokenList metaGuard = new TokenList();
		metaGuard.prepareCompactBatchPage(src);
		long[][] savedMetaA = metaGuard.packedMetaA;
		long[] savedCurA = metaGuard.curPackedA;
		metaGuard.packedMetaA = null;
		assertFalse(metaGuard.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		metaGuard.packedMetaA = new long[0][];
		assertFalse(metaGuard.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		metaGuard.packedMetaA = savedMetaA;
		metaGuard.curPackedA = new long[256];
		assertFalse(metaGuard.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		metaGuard.curPackedA = null;
		metaGuard.packedMetaA[0] = null;
		assertFalse(metaGuard.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		metaGuard.packedMetaA[0] = savedCurA;
		metaGuard.curPackedA = savedCurA;

		// scanObjectChunk & scanPurePackedChunk direct checks
		Token[] objChunk = { ct(1, 1, "h", 0), ct(Token.EOF, 1, "<EOF>", 1) };
		assertEquals(1L << 32, TokenListSupport.scanObjectChunk(objChunk, 0, 0, 2, 0, false));
		long[][] metaA = { { TokenListSupport.packCompact(0, 1, 1, 1, 1, 0), TokenListSupport.packCompact(1, 1, 5, 0, 1, 1) } };
		long[][] metaB = { null };
		assertEquals((1L << 32) | 5L, TokenListSupport.scanPurePackedChunk(new byte[] { 0, 1 }, 0, metaA, metaB, 0, 0, 2, 0));

		// resetPackedState keepPage0 edge branches
		TokenList rs1 = new TokenList();
		TokenListSupport.resetPackedState(rs1, true);
		assertNull(rs1.packedMetaA);
		rs1.packedMetaA = new long[4][];
		TokenListSupport.resetPackedState(rs1, true);
		assertNull(rs1.packedMetaA);
		rs1.packedMetaA = new long[][] { new long[256] };
		rs1.packedMetaB = new long[1][];
		rs1.chunkPackedBase = null;
		TokenListSupport.resetPackedState(rs1, true);
		assertNotNull(rs1.packedMetaA);
		assertNull(rs1.chunkPackedBase);

		// appendFastCold branches
		TokenList cold = new TokenList();
		cold.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		cold.packedSize = 5;
		cold.appendFast(ct(2, 0, "b", 1));
		cold.curChunk = new Token[0];
		cold.appendFast(ct(3, 0, "c", 2));
		assertEquals(3, cold.size());
		TokenList coldC1 = new TokenList();
		for (int i = 0; i < 257; i++) coldC1.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		coldC1.appendFast(ct(2, 0, "b", 257));
		assertEquals(258, coldC1.size());
		assertTrue(coldC1.hasDeltaChunk(1));
	}

	@Test
	public void testTokenListBoundaryMetadataDemotionAndShifts() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		CommonTokenStream dummyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));

		// CommonToken.setType + TokenList & TokenListSupport remaining boundary branches
		CommonToken mutTok = new CommonToken(1, "x");
		mutTok.setType(7);
		assertEquals(7, mutTok.getType());

		TokenList freshClear = new TokenList();
		assertTrue(freshClear.isEmpty());
		freshClear.clear(); // chunks == null early return
		freshClear.appendFast(ct(1, 0, "a", 0));
		assertFalse(freshClear.isEmpty());
		freshClear.clear(); // size > 0, usedChunks == 1
		freshClear.clear(); // size == 0 with allocated chunks
		for (int i = 0; i < 300; i++) freshClear.appendFast(ct(1, 0, "t" + i, i));
		freshClear.clear(); // usedChunks > 1 clears chunks[1..usedChunks)
		assertEquals(0, freshClear.size());

		// isCompactPackedPage guards + get(OOB) + finishDirectCompactBatch(0) + appendPacked canPack false arms
		TokenList edgeList = new TokenList();
		assertFalse(edgeList.isCompactPackedPage(0)); // chunkPackedBase == null
		edgeList.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertFalse(edgeList.isCompactPackedPage(-1));
		assertFalse(edgeList.isCompactPackedPage(999));
		assertThrows(IndexOutOfBoundsException.class, () -> edgeList.get(-1));
		assertThrows(IndexOutOfBoundsException.class, () -> edgeList.get(99));
		edgeList.commitCompactBatchPage(0); // written == 0 no-op
		edgeList.appendPacked(src, 1, 0, -1, 0, 1, 0, null); // start < 0 -> unpackable
		edgeList.appendPacked(src, 1, 0, 5, 3, 1, 0, null);  // stop < start - 1 -> unpackable
		edgeList.appendPacked(src, 1, 0, 0, 0, -1, 0, null); // line < 0 -> unpackable
		edgeList.appendPacked(src, 1, 0, 0, 0, 1, -1, null); // charPos < 0 -> unpackable
		edgeList.appendPacked(src, -2, 0, 0, 0, 1, 0, null); // type < -1
		edgeList.appendPacked(src, 70000, 0, 0, 0, 1, 0, null); // type > 65533
		edgeList.appendPacked(src, 1, 0x10000, 0, 0, 1, 0, null); // channel > 0xFFFF
		edgeList.appendPacked(src, 1, 0, 0, 0, 1, 0, "override"); // textOverride != null
		edgeList.appendPacked(Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("z")), 1, 0, 0, 0, 1, 0, null); // sourcePair != packedSource

		// hasPackedChunkMetadata all 4 guard arms + set OOB
		TokenList metaCheck = new TokenList();
		assertFalse(metaCheck.hasPackedChunkMetadata(0)); // chunkPackedBase == null
		metaCheck.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertTrue(metaCheck.hasPackedChunkMetadata(0));
		assertFalse(metaCheck.hasPackedChunkMetadata(-1));
		assertFalse(metaCheck.hasPackedChunkMetadata(999));
		assertThrows(IndexOutOfBoundsException.class, () -> metaCheck.set(-1, ct(1, 0, "a", 0)));
		assertThrows(IndexOutOfBoundsException.class, () -> metaCheck.set(99, ct(1, 0, "a", 0)));
		TokenList objMeta = new TokenList();
		objMeta.appendFast(ct(1, 0, "a", 0));
		objMeta.chunkPackedBase = new int[] { -1 };
		assertFalse(objMeta.hasPackedChunkMetadata(0));

		// Packed-mode demotion via set(i, null), add(null), add(size, null), add(i, e), and remove(0) emptying to size==0
		TokenList dem1 = new TokenList();
		dem1.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		dem1.set(0, null);
		assertFalse(dem1.packedMode);
		TokenList dem2 = new TokenList();
		dem2.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		dem2.add(null);
		assertFalse(dem2.packedMode);
		TokenList demTailNull = new TokenList();
		demTailNull.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		demTailNull.add(1, null);
		assertFalse(demTailNull.packedMode);
		TokenList dem3 = new TokenList();
		dem3.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		dem3.add(0, ct(2, 0, "ins", 0));
		assertFalse(dem3.packedMode);
		TokenList demRem = new TokenList();
		demRem.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		demRem.remove(0); // packed demote + size == 0 curChunk reset
		assertFalse(demRem.packedMode);
		assertEquals(0, demRem.size());
		demRem.add(null);
		demRem.add(demRem.size(), null);
		assertEquals(2, demRem.size());

		// scanPackedOnChannel / scanAndGetPackedOnChannel / scanPackedOnChannelIndexAndType misses & TokenListSupport direct checks
		TokenList hidOnly = new TokenList();
		hidOnly.appendPacked(src, 2, 1, 0, 0, 1, 0, null);
		hidOnly.appendPacked(src, 2, 1, 600_000, 600_001, 1, 0, null); // wide page 0, all hidden
		assertEquals(-1, hidOnly.scanPackedOnChannel(0, hidOnly.size, 0));
		assertEquals(-1L, hidOnly.scanPackedOnChannelIndexAndType(0, hidOnly.size, 0));
		assertEquals(-1L, hidOnly.scanPackedOnChannelIndexAndType(hidOnly.size, hidOnly.size, 0));
		CommonTokenStream hidCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		assertNull(hidOnly.scanAndGetPackedOnChannel(hidCts, 0, hidOnly.size, 0));

		TokenList compactMiss = new TokenList();
		compactMiss.appendPacked(src, 2, 1, 0, 0, 1, 0, null);
		assertEquals(-1, compactMiss.scanPackedOnChannel(0, compactMiss.size, 0));
		assertEquals(-1L, compactMiss.scanPackedOnChannelIndexAndType(0, compactMiss.size, 0));
		assertEquals(-2L, TokenListSupport.scanObjectChunk(new Token[] { null }, 0, 0, 1, 0, false));
		assertEquals(0L, TokenListSupport.scanObjectChunk(new Token[] { ct(1, 0, "a", 0) }, 0, 0, 1, 0, false));
		assertTrue(TokenListSupport.scanObjectChunk(new Token[] { ct(1, 0, "a", 0) }, 0, 0, 1, 0, true) >= 0L);
		assertEquals(-1L, TokenListSupport.scanMixedPackedChunk(new Token[1], null, 0, null, null, 0, 0, 0, 0, false));

		// TokenListSupport.shiftRightAcrossChunks (dstOff==0 & firstLen==0) and shiftLeftAcrossChunks (firstLen==0 & lastOff==0)
		TokenList insBound = new TokenList();
		for (int i = 0; i < 512; i++) insBound.appendFast(ct(1, 0, "b" + i, i));
		insBound.add(255, ct(2, 0, "ins255", 255)); // size==512 -> dstOff==0, firstOff==255 -> firstLen==0
		assertEquals("ins255", insBound.get(255).getText());

		TokenList remBound = new TokenList();
		for (int i = 0; i < 257; i++) remBound.appendFast(ct(1, 0, "r" + i, i));
		remBound.remove(255); // last==256 -> lastOff==0, firstOff==255 -> firstLen==0
		assertEquals(256, remBound.size());
	}

	@Test
	public void testTokenListLineFreeWidePageReuseDeltaTextEqualsAndCommonTokenLiterals() {
		CodePointCharStream cs = CharStreams.fromString("ab\ncd\nef");
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(null, cs);
		Tuple2<TokenSource, CharStream> otherSrc = Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("xy\nzw"));

		// 1. TokenList.resolveLineAndCharPos with packedSource == null & mismatched CharStream (L108)
		TokenList lf = new TokenList();
		assertEquals((2L << 32) | 0L, lf.resolveLineAndCharPos(otherSrc.getItem2(), 3)); // packedSource == null!
		lf.appendPackedLineFree(src, 1, 0, 0, 1);
		assertEquals((2L << 32) | 0L, lf.resolveLineAndCharPos(otherSrc.getItem2(), 3));

		// 2. TokenList.appendPackedLineFree all canPack false arms (L341) & non-compact / wide-page / boundary arms (L355, L366, L434):
		lf.appendPackedLineFree(otherSrc, 1, 0, 0, 1);       // sourcePair != packedSource
		lf.appendPackedLineFree(src, 1, 0, -1, 0);           // start < 0
		lf.appendPackedLineFree(src, -2, 0, 0, 0);           // type < -1
		lf.appendPackedLineFree(src, 65534, 0, 0, 0);        // type > 65533
		lf.appendPackedLineFree(src, 1, 0x10000, 0, 0);      // channel out of 16-bit
		assertEquals(6, lf.size());

		// Promote page 0 to wide via non-compact line-free append (type=2000 > 1022), then append compact onto wide page (L355/L366)
		// and eager compact onto wide page (L434)!
		TokenList wideLf = new TokenList();
		wideLf.appendPackedLineFree(src, 1, 0, 0, 0);        // slot 0 compact
		wideLf.appendPackedLineFree(src, 2000, 0, 1, 1);     // promotes page 0 to wide (curPackedB != null)
		wideLf.appendPackedLineFree(src, 1, 0, 2, 2);        // compact token onto wide page -> L355 & L366 false!
		wideLf.appendPacked(src, 1, 0, 3, 3, 1, 3, null);    // compact eager token onto wide page -> L434 false!
		// Fill to chunk/page boundary (256) with line-free tokens -> L355 pOff==0 & off==CHUNK_SIZE
		for (int i = 4; i < 260; i++) {
			wideLf.appendPackedLineFree(src, 1, 0, 0, 0);
		}
		assertEquals(260, wideLf.size());

		// 3. TokenList.advancePackedPage reusing pre-existing pageA (L503 wide && pageB==null; L507-509 !wide && pageB!=null):
		TokenList reusePage = new TokenList();
		reusePage.appendPacked(src, 1, 0, 0, 0, 1, 0, null); // creates pageA[0] != null, pageB[0] == null
		// Rewind cursors to slot 0 while retaining packedMetaA[0], then append wide -> L503 (wide && pageB == null)!
		reusePage.size = 0;
		reusePage.packedSize = 0;
		reusePage.curOffset = 0;
		reusePage.appendPacked(src, 2000, 0, 0, 0, 1, 0, null); // creates pageB[0] != null
		assertNotNull(reusePage.packedMetaB[0]);
		// Rewind again and append wide onto existing wide page -> L503 (wide && pageB != null)!
		reusePage.size = 0; reusePage.packedSize = 0; reusePage.curOffset = 0;
		reusePage.appendPacked(src, 2000, 0, 0, 0, 1, 0, null);
		assertNotNull(reusePage.packedMetaB[0]);
		// Rewind again and append compact -> L507-509 (!wide && pageB != null clears pageB[0]!)
		reusePage.size = 0; reusePage.packedSize = 0; reusePage.curOffset = 0;
		reusePage.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertNull(reusePage.packedMetaB[0]);
		// Rewind again and append compact onto existing compact page -> L507 (!wide && pageB == null)!
		reusePage.size = 0; reusePage.packedSize = 0; reusePage.curOffset = 0;
		reusePage.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		assertNull(reusePage.packedMetaB[0]);

		// 4. TokenList.scanAndGetPackedOnChannel L822-823:
		//    (a) c == curChunkIndex && curChunk == EMPTY_CHUNK && !curChunkIdentityPacked
		//    (b) c != curChunkIndex (2 chunks, scanning chunk 0 while curChunkIndex == 1!)
		TokenList scanFix = new TokenList();
		scanFix.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		scanFix.curChunkIdentityPacked = false; // curChunk is still EMPTY_CHUNK!
		CommonTokenStream dummyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		Token hit = scanFix.scanAndGetPackedOnChannel(dummyCts, 0, scanFix.size, 0);
		assertNotNull(hit);
		assertEquals(1, hit.getType());

		TokenList twoChunkScan = new TokenList();
		for (int i = 0; i < 260; i++) {
			twoChunkScan.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		}
		assertEquals(1, twoChunkScan.scanAndGetPackedOnChannel(dummyCts, 0, twoChunkScan.size, 0).getType()); // c=0 != curChunkIndex=1!

		// 5. TokenListSupport.textEqualsAt with delta chunk (L277-278), c >= deltas.length, and packedSource == null (L299)
		TokenList deltaText = new TokenList();
		deltaText.appendPacked(src, 1, 0, 0, 0, 1, 0, null); // "a"
		deltaText.appendFast(ct(2, 0, "obj", 1));             // creates packedDeltaChunks[0] != null!
		assertTrue(TokenListSupport.textEqualsAt(deltaText, 0, "a"));
		// Append into chunk 1 (index 256) with packed token so deltaDir exists while deltaDir[1] == null
		for (int i = 2; i < 256; i++) {
			deltaText.appendFast(ct(2, 0, "x", i));
		}
		deltaText.appendPacked(src, 1, 0, 1, 1, 1, 1, null); // index 256: "b", chunk 1 has delta==null
		assertTrue(TokenListSupport.textEqualsAt(deltaText, 256, "b"));
		// Shrink packedDeltaChunks to length 1 so c=1 >= deltas.length (L277)!
		deltaText.packedDeltaChunks = new byte[][] { deltaText.packedDeltaChunks[0] };
		assertTrue(TokenListSupport.textEqualsAt(deltaText, 256, "b"));
		// packedSource == null -> L299!
		deltaText.packedSource = null;
		assertFalse(TokenListSupport.textEqualsAt(deltaText, 256, "b"));

		// 6. CommonToken.textEquals(null) on generic CharStream returning null & non-null (L271) + fixedLiteral mismatch arms (L460)
		CharStream nullGetCs = new CharStream() {
			@Override public String getText(org.antlr.v4.runtime.misc.Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 4; }
			@Override public String getSourceName() { return "nullcs"; }
		};
		CommonToken nullGenTok = new CommonToken(Tuple.<TokenSource, CharStream>create(null, nullGetCs), 1, 0, 0, 0);
		assertTrue(nullGenTok.textEquals(null));
		@SuppressWarnings("deprecation")
		CommonToken nonNullGenTok = new CommonToken(Tuple.<TokenSource, CharStream>create(null, new ANTLRInputStream("ab")), 1, 0, 0, 0);
		assertFalse(nonNullGenTok.textEquals(null));

		LexerAtnTestBuilder litB = new LexerAtnTestBuilder();
		litB.literal(1, "while");
		final org.antlr.v4.runtime.atn.ATN litAtn = litB.build();
		Lexer litLex = new Lexer(CharStreams.fromString("xxxxx")) {
			{ setInterpreter(new org.antlr.v4.runtime.atn.LexerATNSimulator(this, litAtn)); }
			@Override public org.antlr.v4.runtime.atn.ATN getATN() { return litAtn; }
			@Override public String[] getRuleNames() { return new String[] { "WHILE" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return new VocabularyImpl(new String[] { null, "'while'" }, new String[] { null, "WHILE" }); }
			@Override public String getGrammarFileName() { return "L.g4"; }
		};
		CodePointCharStream wrongCs = CharStreams.fromString("xxxxx");
		assertNull(CommonToken.fixedLiteral(litLex, 1, wrongCs, 0, 2)); // len 3 != 5 (L460)!
		assertNull(CommonToken.fixedLiteral(litLex, 1, wrongCs, 0, 4)); // len 5 == 5, text "xxxxx" != "while" (L460)!
	}
}
