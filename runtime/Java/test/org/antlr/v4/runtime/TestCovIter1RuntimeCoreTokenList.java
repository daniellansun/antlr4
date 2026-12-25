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
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link TokenList}, {@link TokenListSupport}, and
 * {@link TokenStreamRewriter}.
 */
public class TestCovIter1RuntimeCoreTokenList {

	private static CommonToken tok(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static Tuple2<TokenSource, CharStream> sourcePair(String text) {
		CharStream cs = CharStreams.fromString(text);
		TokenSource src = new ListTokenSource(Collections.<Token>emptyList());
		return Tuple.create(src, cs);
	}

	@Test
	public void testTokenListBatchPagesDeltaDirsAndInspectors() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		Tuple2<TokenSource, CharStream> otherSrc = sourcePair("xyz");
		TokenList list = new TokenList();

		// Empty state inspectors
		assertFalse(list.hasDeltaChunk(0));
		assertFalse(list.hasDeltaChunk(-1));
		assertFalse(list.isCompactPackedPage(0));
		assertFalse(list.isCompactPackedPage(-1));
		assertFalse(list.isCurrentPageWide());

		// Object-mode clear leaves curOffset == 0 -> prepareCompactBatchPage hits off == 0 branch (L243-248)
		list.appendFast(tok(1, 0, "a", 0));
		list.clear();
		long[] page0 = list.prepareCompactBatchPage(src);
		assertNotNull(page0);
		assertTrue(list.isCompactPackedPage(0));
		assertFalse(list.isCompactPackedPage(-1));
		assertFalse(list.isCompactPackedPage(99));
		assertFalse(list.isCompactPackedPage(1)); // packedMetaA[1] == null
		// commitBatchPage with written == 0 (L276 false)
		list.commitBatchPage(0, 0);
		assertEquals(0, list.size());

		// Write 1 compact token via batch page and commit
		page0[0] = TokenListSupport.packCompact(0, 1, 1, 0, 1, 0);
		list.commitCompactBatchPage(1);
		assertEquals(1, list.size());
		assertFalse(list.isCurrentPageWide());
		// prepareCompactBatchPage on mid-page compact page (allowWide=false, pOff!=0, curPackedB==null -> L226 false3)
		assertSame(page0, list.prepareCompactBatchPage(src));

		// Wrong source returns null from prepareBatchPage
		assertNull(list.prepareCompactBatchPage(otherSrc));

		// Promote page 0 to wide via appendPacked with charPos > 1023 -> isCurrentPageWide() == true
		list.appendPacked(src, 1, 0, 1, 1, 1, 2000, null);
		assertTrue(list.isCurrentPageWide());
		assertFalse(list.isCompactPackedPage(0));
		// prepareCompactBatchPage (allowWide=false) rejects non-empty wide page (L226),
		// while prepareBatchPage (allowWide=true) accepts it!
		assertNull(list.prepareCompactBatchPage(src));
		assertNotNull(list.prepareBatchPage(src));

		// Clear in packed mode retains page0 in packedMetaA[0] with packedMetaB[0] = null;
		// next wide append hits advancePackedPage L429 (wide && pageB == null)!
		list.clear();
		list.appendPacked(src, 1, 0, 0, 0, 1, 2000, null);
		assertTrue(list.isCurrentPageWide());
		// Append a compact token at a chunk boundary while current page is already wide:
		// first make chunk 0 mixed by appending an object token, then fill chunk 0 to 256 so chunk 1 starts at pOff != 0 on a wide page!
		for (int i = 1; i < 256; i++) {
			list.appendFast(tok(1, 0, "x", i));
		}
		// Now curOffset == 256, packedSize == 1 (pOff == 1 != 0, curPackedB != null), append compact token -> L360 (curPackedB != null && compact)!
		list.appendPacked(src, 1, 0, 1, 1, 1, 1, null);
		assertEquals(257, list.size());
		assertTrue(list.isCurrentPageWide());

		// Prepare batch page on mixed chunk (off in 1..255 && !curChunkIdentityPacked) returns null (L221)
		list.appendFast(tok(1, 0, "m", 257));
		assertNull(list.prepareBatchPage(src));
		assertTrue(list.hasDeltaChunk(0));
		assertFalse(list.hasDeltaChunk(-1));
		assertFalse(list.hasDeltaChunk(99));
		assertFalse(list.hasDeltaChunk(2)); // allocated dir, slot null

		// Grow packedDeltaChunks past INITIAL_CHUNK_DIR=4 (L400 both true and false) and test packedIndexOf with c >= deltas.length (L538)
		TokenList deltaGrow = new TokenList();
		// Chunk 0: 1 object + 1 packed -> allocates packedDeltaChunks[4] with slot 0
		deltaGrow.appendFast(tok(1, 0, "o", 0));
		deltaGrow.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		for (int i = 2; i < 256; i++) {
			deltaGrow.appendFast(tok(1, 0, "o", i));
		}
		// Chunk 1: 1 object + 1 packed -> allocateDeltaChunk(1) with 1 < dir.length (L400 false)
		deltaGrow.appendFast(tok(1, 0, "o", 256));
		deltaGrow.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		for (int i = 2; i < 256; i++) {
			deltaGrow.appendFast(tok(1, 0, "o", 256 + i));
		}
		// Chunks 2..5 (4 full chunks) pure packed -> chunk 5 has c = 5 >= deltas.length (4)!
		for (int i = 0; i < 4 * 256; i++) {
			deltaGrow.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		}
		// Materialize token in chunk 5 -> hits packedIndexOf L538 (c >= deltas.length)
		assertEquals(1, deltaGrow.get(5 * 256).getType());
		// Now in chunk 6: 1 object + 1 packed -> allocates delta chunk at index 6 >= dir.length (4) -> hits L400 true!
		deltaGrow.appendFast(tok(1, 0, "o", deltaGrow.size()));
		deltaGrow.appendPacked(src, 1, 0, 1, 1, 1, 1, null);
		assertTrue(deltaGrow.hasDeltaChunk(1));
		assertTrue(deltaGrow.hasDeltaChunk(6));
		assertEquals(1, deltaGrow.get(deltaGrow.size() - 1).getType());

		// packMaterializedToken branches (L814)
		CommonToken ct = tok(5, 0, "ok", 3);
		assertTrue(TokenList.packMaterializedToken(ct, 3) >= 0L);
		assertEquals(-2L, TokenList.packMaterializedToken(null, 3));
		assertEquals(-2L, TokenList.packMaterializedToken(ct, 4));
		CommonToken subCt = new CommonToken(5, "sub") {};
		subCt.setTokenIndex(3);
		assertEquals(-2L, TokenList.packMaterializedToken(subCt, 3));
	}

	@Test
	public void testTokenListScanAndGetPackedOnChannelCrossPageAndFallbackBranches() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		CommonTokenStream dummyCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));

		// 1. Object-mode list (bases == null) and pure-packed list with chunks == null (L700 dir == null)
		TokenList objList = new TokenList();
		objList.appendFast(tok(1, 0, "a", 0));
		assertEquals(1, objList.scanAndGetPackedOnChannel(dummyCts, 0, 1, 0).getType());

		TokenList freshPacked = new TokenList();
		freshPacked.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		freshPacked.appendPacked(src, 4, 0, 1, 1, 1, 1, null);
		assertNull(freshPacked.chunks);
		assertEquals(4, freshPacked.scanAndGetPackedOnChannel(dummyCts, 0, 2, 0).getType());

		// 2. Chunk crossing packed page boundary: page 0 compact -> page 1 compact (L714-717 false)
		//    AND page 0 compact -> page 1 wide (L714-718 break + L746)!
		TokenList crossCompact = new TokenList();
		// Chunk 0: 1 object token + 10 compact packed tokens (off-channel ch=1) + 245 object tokens -> packedSize = 10
		crossCompact.appendFast(tok(1, 1, "h", 0));
		for (int i = 0; i < 10; i++) {
			crossCompact.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		}
		for (int i = 11; i < 256; i++) {
			crossCompact.appendFast(tok(1, 1, "h", i));
		}
		// Chunk 1 starts identity-packed with base = 10:
		// off=0..245 -> page 0 (pIdx 10..255), all hidden ch=1 (compact)
		for (int i = 0; i < 246; i++) {
			crossCompact.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		}
		// off=246 -> page 1 (pIdx 256), compact, on-channel ch=0 -> crosses page 0 -> page 1 compact!
		// tokChunk for chunk 1 is null -> also hits L726-727 (ensureTokenChunk)!
		crossCompact.appendPacked(src, 7, 0, 1, 1, 1, 1, null);
		Token foundCompact = crossCompact.scanAndGetPackedOnChannel(dummyCts, 256, crossCompact.size(), 0);
		assertNotNull(foundCompact);
		assertEquals(7, foundCompact.getType());
		assertEquals(256 + 246, dummyCts.p);

		// Same setup, but page 1 is WIDE (charPos = 2000) -> hits L717 true, L718 break, L746!
		TokenList crossWide = new TokenList();
		crossWide.appendFast(tok(1, 1, "h", 0));
		for (int i = 0; i < 10; i++) {
			crossWide.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		}
		for (int i = 11; i < 256; i++) {
			crossWide.appendFast(tok(1, 1, "h", i));
		}
		for (int i = 0; i < 246; i++) {
			crossWide.appendPacked(src, 1, 1, 0, 0, 1, 0, null);
		}
		// off=246 -> pIdx=256 (page 1) is WIDE, on-channel ch=0
		crossWide.appendPacked(src, 9, 0, 1, 1, 1, 2000, null);
		Token foundWide = crossWide.scanAndGetPackedOnChannel(dummyCts, 256, crossWide.size(), 0);
		assertNotNull(foundWide);
		assertEquals(9, foundWide.getType());
		assertEquals(256 + 246, dummyCts.p);

		// 3. Materialized tokens in compact identity chunk: off-channel skipped + EOF on hidden channel matched (L704-706)
		//    plus chunk 0 all-hidden returning null (L739-743) and continuing into chunk 1 (L741 false)!
		TokenList matScan = new TokenList();
		for (int i = 0; i < 256; i++) {
			matScan.appendPacked(src, 1, 1, 0, 0, 1, 0, null); // all hidden ch=1
		}
		// Materialize slot 0 (still hidden ch=1) and verify L706 false skips it, then reaches end of chunk 0 -> returns null
		assertEquals(1, matScan.get(0).getChannel());
		assertNull(matScan.scanAndGetPackedOnChannel(dummyCts, 0, 256, 0));

		// Append chunk 1 with an on-channel token -> scanning from chunk 0 crosses chunkEnd with j < sz (L741 false)
		matScan.appendPacked(src, 11, 0, 0, 0, 1, 0, null);
		Token inChunk1 = matScan.scanAndGetPackedOnChannel(dummyCts, 0, matScan.size(), 0);
		assertEquals(11, inChunk1.getType());
		assertEquals(256, dummyCts.p);

		// Materialized EOF token on hidden channel (existing.getChannel() != targetChannel && existing.getType() == Token.EOF -> L706)
		TokenList eofScan = new TokenList();
		eofScan.appendPacked(src, Token.EOF, 1, 0, 0, 1, 0, null);
		Token matEof = eofScan.get(0);
		assertEquals(Token.EOF, matEof.getType());
		assertSame(matEof, eofScan.scanAndGetPackedOnChannel(dummyCts, 0, 1, 0));

		// 4. Chunk index >= bases.length and object-only chunk (base < 0) and deltaChunk != null (L690, L692, L694)
		TokenList mixedDirs = new TokenList();
		// Chunk 0: mixed delta chunk (deltaDir[0] != null) -> L694 false3
		mixedDirs.appendFast(tok(1, 1, "h", 0));
		mixedDirs.appendPacked(src, 2, 0, 0, 0, 1, 0, null);
		for (int i = 2; i < 256; i++) {
			mixedDirs.appendFast(tok(1, 1, "h", i));
		}
		assertEquals(2, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 0, 256, 0).getType());

		// Chunks 1..5: pure object chunks (chunk 1 has base < 0 at L692; chunk 5 has c >= bases.length at L690)
		for (int c = 1; c <= 5; c++) {
			for (int i = 0; i < 256; i++) {
				mixedDirs.appendFast(tok(c == 5 && i == 0 ? 15 : 1, c == 5 && i == 0 ? 0 : 1, "o", c * 256 + i));
			}
		}
		assertEquals(15, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 256, mixedDirs.size(), 0).getType());
		assertEquals(15, mixedDirs.scanAndGetPackedOnChannel(dummyCts, 5 * 256, mixedDirs.size(), 0).getType());

		// Also cover L694 c >= deltaDir.length and L700 c >= dir.length:
		// Chunk 6 pure packed (base >= 0, c=6 >= deltaDir.length=4, c=6 < dir.length or dir resized)
		TokenList dirBounds = new TokenList();
		dirBounds.appendFast(tok(1, 1, "h", 0));
		dirBounds.appendPacked(src, 1, 1, 0, 0, 1, 0, null); // allocates deltaDir[4], dir[4]
		for (int i = 2; i < 256; i++) {
			dirBounds.appendFast(tok(1, 1, "h", i));
		}
		// Chunks 1..5 pure packed (chunk 5 has c=5 >= deltaDir.length=4 AND c=5 >= dir.length=4!)
		for (int i = 0; i < 5 * 256; i++) {
			dirBounds.appendPacked(src, i == 4 * 256 ? 21 : 1, i == 4 * 256 ? 0 : 1, 0, 0, 1, 0, null);
		}
		assertEquals(21, dirBounds.scanAndGetPackedOnChannel(dummyCts, 5 * 256, dirBounds.size(), 0).getType());
	}

	@Test
	public void testTokenListSupportGuardsAndEdgeBranches() {
		Tuple2<TokenSource, CharStream> src = sourcePair("abcdef");
		Tuple2<TokenSource, CharStream> otherSrc = sourcePair("xyz");

		// ensurePackedDirCapacity: <= INITIAL_CHUNK_DIR early return (L148-149) and already-allocated arrays (L152, L157)
		TokenList dirList = new TokenList();
		dirList.ensurePackedDirCapacity(TokenList.INITIAL_CHUNK_DIR);
		assertNull(dirList.chunkPackedBase);
		dirList.ensurePackedDirCapacity(12);
		assertNotNull(dirList.chunkPackedBase);
		assertNotNull(dirList.packedMetaA);
		// Second call when both chunkPackedBase != null and packedMetaA != null (L152 false, L157 false)
		dirList.ensurePackedDirCapacity(20);
		assertNotNull(dirList.chunkPackedBase);

		// tryAppendCompactOverflowToken: cover all guard conditions (L114-126)
		TokenList ov = new TokenList();
		long tc = (1L << 32) | 0L;
		long ssOk = (0L << 32) | 1L;
		long lcOk = (1L << 32) | 0L;
		// 1. !packedMode
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		// Prepare a compact identity page
		long[] p0 = ov.prepareCompactBatchPage(src);
		assertNotNull(p0);
		// 2. wrong sourcePair
		assertFalse(ov.tryAppendCompactOverflowToken(otherSrc, tc, ssOk, lcOk));
		// 3. start < 0, start >= 1<<19, line < 0, line >= 1<<14
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, (((long) -1) << 32) | 0L, lcOk));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, (((long) (1 << 19)) << 32) | 0L, lcOk));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, (((long) -1) << 32) | 0L));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, (((long) (1 << 14)) << 32) | 0L));
		// 4. valid compact overflow append succeeds
		assertTrue(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		assertEquals(1, ov.size());
		// 5. curOffset >= CHUNK_SIZE
		for (int i = 1; i < 256; i++) {
			ov.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		}
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		// 6. !curChunkIdentityPacked
		ov.appendFast(tok(1, 0, "o", 256));
		assertFalse(ov.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		// 7. curPackedB != null (wide page)
		TokenList wideOv = new TokenList();
		wideOv.appendPacked(src, 1, 0, 0, 0, 1, 2000, null);
		assertFalse(wideOv.tryAppendCompactOverflowToken(src, tc, ssOk, lcOk));
		// 8. L124 metaA guards: metaA == null, page >= metaA.length, metaA[page] != curPackedA, curPackedA == null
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

		// scanObjectChunk with EOF on hidden channel (L191)
		Token[] objChunk = new Token[]{ tok(1, 1, "h", 0), tok(Token.EOF, 1, "<EOF>", 1) };
		long eofHit = TokenListSupport.scanObjectChunk(objChunk, 0, 0, 2, 0, false);
		assertEquals(1L << 32, eofHit);

		// scanPurePackedChunk with non-null deltaChunk (L222)
		long[][] metaA = new long[][]{ new long[]{ TokenListSupport.packCompact(0, 1, 1, 1, 1, 0), TokenListSupport.packCompact(1, 1, 5, 0, 1, 1) } };
		long[][] metaB = new long[][]{ null };
		byte[] delta = new byte[]{ 0, 1 };
		long pureHit = TokenListSupport.scanPurePackedChunk(delta, 0, metaA, metaB, 0, 0, 2, 0);
		assertEquals((1L << 32) | 5L, pureHit);

		// resetPackedState keepPage0 edge branches (L425, L433)
		TokenList rs1 = new TokenList();
		TokenListSupport.resetPackedState(rs1, true); // packedMetaA == null
		assertNull(rs1.packedMetaA);
		rs1.packedMetaA = new long[4][];
		TokenListSupport.resetPackedState(rs1, true); // packedMetaA[0] == null
		assertNull(rs1.packedMetaA);
		rs1.packedMetaA = new long[][]{ new long[256] };
		rs1.packedMetaB = new long[1][];
		rs1.chunkPackedBase = null;
		TokenListSupport.resetPackedState(rs1, true); // chunkPackedBase == null
		assertNotNull(rs1.packedMetaA);
		assertNull(rs1.chunkPackedBase);

		// appendFastCold branches (L501, L502):
		// - chunkIdx == 0 && packedSize != off (off=2, packedSize=1 -> L502 false2)
		// - chunkIdx != 0 (L502 false1)
		// - !curChunkIdentityPacked (L501 false)
		TokenList cold = new TokenList();
		cold.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		cold.packedSize = 5; // packedSize != off (5 != 1)
		cold.appendFast(tok(2, 0, "b", 1));
		assertEquals(2, cold.size());
		// !curChunkIdentityPacked with curChunk == EMPTY_CHUNK (L501 false)
		cold.curChunk = new Token[0];
		cold.appendFast(tok(3, 0, "c", 2));
		assertEquals(3, cold.size());
		// chunkIdx > 0 with curChunkIdentityPacked == true (L502 false1)
		TokenList coldC1 = new TokenList();
		for (int i = 0; i < 257; i++) {
			coldC1.appendPacked(src, 1, 0, 0, 0, 1, 0, null);
		}
		coldC1.appendFast(tok(2, 0, "b", 257));
		assertEquals(258, coldC1.size());
		assertTrue(coldC1.hasDeltaChunk(1));
	}

	private static final class SubclassRewriter extends TokenStreamRewriter {
		SubclassRewriter(TokenStream tokens) {
			super(tokens);
		}

		String callCatOpText(Object a, Object b) {
			return catOpText(a, b);
		}

		List<? extends RewriteOperation> callGetKindOfOps(List<RewriteOperation> list, int before) {
			return getKindOfOps(list, InsertBeforeOp.class, before);
		}
	}

	@Test
	public void testTokenStreamRewriterOpMapTrailingInsertsSubclassAndReduceBranches() {
		List<Token> raw = Arrays.<Token>asList(
			tok(1, 0, "a", 0),
			tok(1, 0, "b", 1),
			tok(1, 0, "c", 2),
			tok(Token.EOF, 0, "<EOF>", 3)
		);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(raw));
		cts.fill();

		// ReplaceOp.toString() with null text (DeleteOp, L177-179) and non-null text
		TokenStreamRewriter rw = new TokenStreamRewriter(cts);
		rw.delete(0, 1);
		List<TokenStreamRewriter.RewriteOperation> prog = rw.programs.get(TokenStreamRewriter.DEFAULT_PROGRAM_NAME);
		assertTrue(prog.get(0).toString().startsWith("<DeleteOp@"));
		rw.replace(2, 2, "Z");
		assertTrue(prog.get(1).toString().startsWith("<ReplaceOp@"));

		// rollback on unknown program (L221 false) and negative index (L222 true)
		rw.rollback("nonexistent", 0);
		rw.rollback(TokenStreamRewriter.DEFAULT_PROGRAM_NAME, -5);
		assertEquals("abc", rw.getText());

		// replace bounds validation (L292): from > to, from < 0, to >= tokens.size()
		try { rw.replace("p", 2, 1, "x"); fail(); } catch (IllegalArgumentException expected) {}
		try { rw.replace("p", -2, -1, "x"); fail(); } catch (IllegalArgumentException expected) {}
		try { rw.replace("p", 0, 99, "x"); fail(); } catch (IllegalArgumentException expected) {}

		// Direct TokenStreamRewriter trailing opMap scan (L423-431):
		// insertBefore(0, "H") + insertAfter(3, "T"), query Interval(1, 3) (stop == tokenCount - 1):
		// op at index 0 stays in opMap with op.index < lastIdx (L428 false2), op at index 4 >= lastIdx appended (L428 true)!
		TokenStreamRewriter rwTail = new TokenStreamRewriter(cts);
		rwTail.insertBefore(0, "H");
		rwTail.insertAfter(3, "T");
		assertEquals("bcT", rwTail.getText(Interval.of(1, 3)));
		// Also stop < tokenCount - 1 with opMap.size > 0 (L423 false1)
		assertEquals("b", rwTail.getText(Interval.of(1, 1)));

		// applyReplaceOverInsert: insert strictly AFTER replace range (L694 false2)
		TokenStreamRewriter rwAfter = new TokenStreamRewriter(cts);
		rwAfter.insertBefore(2, "X");
		rwAfter.replace(0, 1, "AB");
		assertEquals("ABXc", rwAfter.getText());

		// applyReplaceOverReplace (L706):
		// 1) two disjoint deletes (prevRop.text == null && rop.text == null && disjoint -> L706 false3)
		TokenStreamRewriter rwDisjointDel = new TokenStreamRewriter(cts);
		rwDisjointDel.delete(0, 0);
		rwDisjointDel.delete(2, 2);
		assertEquals("b", rwDisjointDel.getText());
		// 2) delete followed by overlapping non-null replace (prevRop.text == null && rop.text != null -> L706 false2)
		TokenStreamRewriter rwDelOverlap = new TokenStreamRewriter(cts);
		rwDelOverlap.delete(0, 1);
		rwDelOverlap.replace(1, 2, "R");
		try {
			rwDelOverlap.getText();
			fail("expected IllegalArgumentException for overlapping delete+replace");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("overlap"));
		}

		// SubclassRewriter: exercises !directScan path in reduceRewritesInPlace (L639-646),
		// getKindOfOps with null slot (L755) and before > size (L753), catOpText with nulls (L745-746),
		// and subclass getText loop with stop < tokenCount-1 (L458 false) & op.index < tokenCount-1 (L462 false)!
		SubclassRewriter sub = new SubclassRewriter(cts);
		sub.insertBefore(0, "P");
		sub.insertBefore(1, "Q");
		sub.replace(0, 0, "A"); // coalesces insertBefore(0) -> null slot at index 0!
		sub.replace(1, 2, "BC"); // sees null slot + insertBefore(1) + ReplaceOp(0..0) via getKindOfOps!
		sub.insertAfter(3, "END");
		assertEquals("PAQBCEND", sub.getText(Interval.of(0, 3)));
		// Subclass getText with stop < tokenCount - 1 (L458 false)
		SubclassRewriter sub2 = new SubclassRewriter(cts);
		sub2.insertBefore(0, "H");
		sub2.insertAfter(3, "T");
		assertEquals("b", sub2.getText(Interval.of(1, 1)));
		// Subclass getText with stop == tokenCount - 1 and leftover op at index 0 < tokenCount - 1 (L462 false)
		assertEquals("bcT", sub2.getText(Interval.of(1, 3)));

		// catOpText null branches (L745-746)
		assertEquals("b", sub.callCatOpText(null, "b"));
		assertEquals("a", sub.callCatOpText("a", null));
		assertEquals("", sub.callCatOpText(null, null));

		// getKindOfOps with before > rewrites.size() (L753) and null element (L755)
		List<TokenStreamRewriter.RewriteOperation> ops = new ArrayList<TokenStreamRewriter.RewriteOperation>();
		ops.add(null);
		assertTrue(sub.callGetKindOfOps(ops, 10).isEmpty());
	}
}
