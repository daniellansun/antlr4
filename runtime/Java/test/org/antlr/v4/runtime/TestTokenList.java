/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.junit.Test;

import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.RandomAccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Full {@link java.util.List} + {@link RandomAccess} contract and chunk-boundary
 * unit tests for package-private {@link TokenList}.
 */
public class TestTokenList {

	private static CommonToken tok(int type, String text) {
		return new CommonToken(type, text);
	}

	@Test
	public void testListContractChunkBoundariesAndClearModes() {
		TokenList list = new TokenList();
		assertTrue(list instanceof RandomAccess);
		assertTrue(list.isEmpty());
		assertEquals(0, list.size());
		list.clear(); // chunks == null
		assertTrue(list.isEmpty());

		try { list.get(0); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.get(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.set(0, tok(1, "x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.set(-1, tok(1, "x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.add(-1, tok(1, "x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.add(1, tok(1, "x")); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.remove(-1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.remove(0); fail(); } catch (IndexOutOfBoundsException expected) {}

		// Append across >4 chunks (>1024 elements) to grow directory
		int total = 1100;
		for (int i = 0; i < total; i++) {
			list.add(tok(i + 1, "t" + i));
		}
		assertFalse(list.isEmpty());
		assertEquals(total, list.size());
		assertEquals("t0", list.get(0).getText());
		assertEquals("t255", list.get(255).getText());
		assertEquals("t256", list.get(256).getText());
		assertEquals("t1099", list.get(1099).getText());

		// set() in place
		Token old = list.set(256, tok(999, "replaced"));
		assertEquals("t256", old.getText());
		assertEquals("replaced", list.get(256).getText());

		// add(index, element) at end, start, and middle across chunk boundaries
		list.add(list.size(), tok(2000, "tail"));
		assertEquals("tail", list.get(list.size() - 1).getText());
		list.add(0, tok(2001, "head"));
		assertEquals("head", list.get(0).getText());
		assertEquals("t0", list.get(1).getText());
		list.add(257, tok(2002, "mid"));
		assertEquals("mid", list.get(257).getText());
		assertEquals("replaced", list.get(258).getText());

		// remove(index) at start, middle, and tail
		assertEquals("head", list.remove(0).getText());
		assertEquals("mid", list.remove(256).getText());
		assertEquals("tail", list.remove(list.size() - 1).getText());
		assertEquals(total, list.size());

		// clear() when directory grew past INITIAL_CHUNK_DIR releases chunks
		list.clear();
		assertTrue(list.isEmpty());
		assertEquals(0, list.size());

		// Small multi-chunk clear (<= INITIAL_CHUNK_DIR chunks, >1 chunk)
		for (int i = 0; i < 300; i++) {
			list.appendFast(tok(1, "s" + i));
		}
		assertEquals(300, list.size());
		list.clear();
		assertTrue(list.isEmpty());

		// Single non-empty chunk clear + idempotent clear when size == 0 & chunks != null
		list.appendFast(tok(1, "only"));
		list.clear();
		list.clear();
		assertTrue(list.isEmpty());

		// Remove down to empty list
		list.appendFast(tok(1, "one"));
		assertEquals("one", list.remove(0).getText());
		assertTrue(list.isEmpty());

		// Fail-fast iterator detects appendFast structural modification
		list.appendFast(tok(1, "a"));
		Iterator<Token> it = list.iterator();
		assertEquals("a", it.next().getText());
		list.appendFast(tok(2, "b"));
		try {
			it.next();
			fail("Expected ConcurrentModificationException");
		}
		catch (ConcurrentModificationException expected) {
		}
	}

	@Test
	public void testPackedPerChunkLazyMetadataDirectoryGrowthAndNullSet() {
		CharStream cs = CharStreams.fromString("alpha beta");
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> src =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs);

		// 1. Unpackable token (textOverride != null) on an object-mode list must NOT promote to packedMode
		TokenList list = new TokenList();
		list.appendPacked(src, 1, 0, 0, 4, 1, 0, "custom");
		assertFalse("Unpackable append must keep object mode", list.packedMode);
		assertEquals("custom", list.get(0).getText());

		// 2. One packed token in chunk 0, followed by 5 full object-only chunks (> INITIAL_CHUNK_DIR=4),
		//    then another packed token in chunk 6 exercises exponential directory growth + per-chunk lazy pages
		list.appendPacked(src, 2, Token.HIDDEN_CHANNEL, 5, 5, 1, 5, null);
		assertTrue(list.packedMode);
		assertTrue(list.hasPackedChunkMetadata(0));
		org.junit.Assert.assertNull(list.getExistingObject(1));

		int objCount = TokenList.CHUNK_SIZE * 5 + 300; // pushes curChunkIndex past chunk 6
		for (int i = 0; i < objCount; i++) {
			list.appendFast(tok(10, "o" + i));
		}
		assertFalse("Object-only chunk 1 must have zero packed metadata", list.hasPackedChunkMetadata(1));
		assertFalse("Object-only chunk 5 must have zero packed metadata", list.hasPackedChunkMetadata(5));

		int latePackedIdx = list.size();
		list.appendPacked(src, 3, Token.HIDDEN_CHANNEL, 6, 9, 1, 6, null);
		assertTrue(list.hasPackedChunkMetadata(latePackedIdx >>> TokenList.CHUNK_SHIFT));
		org.junit.Assert.assertNull(list.getExistingObject(latePackedIdx));
		assertEquals(3, list.typeAtFast(latePackedIdx));
		assertEquals(Token.HIDDEN_CHANNEL, list.channelAtFast(latePackedIdx));
		assertEquals("beta", list.get(latePackedIdx).getText());

		// 3. Cross > 4 packed 256-slot pages (> 1024 packed tokens) to grow packedMetaA/B directories
		TokenList densePacked = new TokenList();
		for (int i = 0; i < 1100; i++) {
			densePacked.appendPacked(src, (i % 5) + 1, i % 2, 0, 4, 1, 0, null);
		}
		assertEquals(1100, densePacked.size());
		for (int i = 0; i < 1100; i++) {
			org.junit.Assert.assertNull(densePacked.getExistingObject(i));
			assertEquals((i % 5) + 1, densePacked.typeAtFast(i));
			assertEquals(i % 2, densePacked.channelAtFast(i));
		}
		assertEquals("alpha", densePacked.get(1099).getText());

		// 4. set(index, nonNull) on unmaterialized chunk updates slot cleanly; set(index, null) demotes cleanly
		CommonToken rep = tok(99, "rep");
		Token prev = densePacked.set(10, rep);
		assertEquals("alpha", prev.getText());
		org.junit.Assert.assertSame(rep, densePacked.get(10));
		Token prevNull = densePacked.set(11, null);
		assertEquals("alpha", prevNull.getText());
		assertFalse("set(index, null) in packed mode must demote cleanly", densePacked.packedMode);
		org.junit.Assert.assertNull(densePacked.get(11));

		// 5. MAJOR-4: add(null) and add(size, null) in packed mode must demote cleanly
		TokenList addNullList = new TokenList();
		addNullList.appendPacked(src, 1, 0, 0, 4, 1, 0, null);
		assertTrue(addNullList.packedMode);
		assertTrue(addNullList.add(null));
		assertFalse("add(null) in packed mode must demote to object mode", addNullList.packedMode);
		org.junit.Assert.assertNull(addNullList.get(1));
		assertEquals("alpha", addNullList.get(0).getText());

		TokenList addAtEndNullList = new TokenList();
		addAtEndNullList.appendPacked(src, 1, 0, 0, 4, 1, 0, null);
		assertTrue(addAtEndNullList.packedMode);
		addAtEndNullList.add(1, null);
		assertFalse("add(size, null) in packed mode must demote to object mode", addAtEndNullList.packedMode);
		org.junit.Assert.assertNull(addAtEndNullList.get(1));

		// 6. Partially filled packed chunk (curChunk == null, off < CHUNK_SIZE) -> appendFast initializes curChunk
		TokenList mixedStart = new TokenList();
		mixedStart.appendPacked(src, 1, Token.HIDDEN_CHANNEL, 0, 4, 1, 0, null);
		CommonToken second = tok(2, "second");
		mixedStart.appendFast(second);
		org.junit.Assert.assertSame(second, mixedStart.get(1));
		assertEquals("alpha", mixedStart.get(0).getText());

		// 7. >4 chunks (1280 tokens) in object mode -> first appendPacked grows ensureDeltaChunk directory
		TokenList lateDirGrow = new TokenList();
		for (int i = 0; i < TokenList.CHUNK_SIZE * 5; i++) {
			lateDirGrow.appendFast(tok(1, "t" + i));
		}
		lateDirGrow.appendPacked(src, 4, Token.HIDDEN_CHANNEL, 6, 9, 1, 6, null);
		assertTrue(lateDirGrow.packedMode);
		assertEquals("beta", lateDirGrow.get(TokenList.CHUNK_SIZE * 5).getText());

		// 8. >4 chunks (1280 tokens) in pure packed mode (chunks == null) -> get(1024) grows growTokenChunks dir, then packed clear()
		TokenList purePackedBig = new TokenList();
		for (int i = 0; i < TokenList.CHUNK_SIZE * 5; i++) {
			purePackedBig.appendPacked(src, 1, 0, 0, 4, 1, 0, null);
		}
		assertEquals("alpha", purePackedBig.get(TokenList.CHUNK_SIZE * 4).getText());
		purePackedBig.clear();
		assertFalse("clear() in packed mode must reset packedMode", purePackedBig.packedMode);
		assertEquals(0, purePackedBig.size());
		purePackedBig.appendFast(tok(7, "reused"));
		assertEquals("reused", purePackedBig.get(0).getText());
	}

	@Test
	public void testPackedOverflowBoundariesDirectoryDoublingAndRemove() {
		CharStream cs1 = CharStreams.fromString("alpha beta");
		CharStream cs2 = CharStreams.fromString("gamma delta");
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> src1 =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs1);
		org.antlr.v4.runtime.misc.Tuple2<TokenSource, CharStream> src2 =
			org.antlr.v4.runtime.misc.Tuple.<TokenSource, CharStream>create(null, cs2);

		// 1. All canPack overflow/mismatch conditions fall back to CommonToken (with & without textOverride)
		TokenList list = new TokenList();
		assertFalse(list.hasPackedChunkMetadata(0)); // packedDeltaChunks == null
		// Valid max/min packed boundaries
		list.appendPacked(src1, -1, 0, 0, 0, 0, 0, null);
		list.appendPacked(src1, 65533, 0xFFFF, 0, 4, 0xFFFFF, 0xFFF, null);
		assertTrue(list.packedMode);
		assertEquals(-1, list.typeAtFast(0));
		assertEquals(65533, list.typeAtFast(1));
		assertEquals(0xFFFF, list.channelAtFast(1));
		assertEquals(0xFFFFF, list.get(1).getLine());
		assertEquals(0xFFF, list.get(1).getCharPositionInLine());

		// Each individual canPack failure branch while packedMode == true:
		list.appendPacked(src2, 1, 0, 0, 4, 1, 0, null);            // sourcePair != packedSource, textOverride == null
		list.appendPacked(src1, -2, 0, 0, 4, 1, 0, null);           // type < -1
		list.appendPacked(src1, 65534, 0, 0, 4, 1, 0, null);        // type > 65533
		list.appendPacked(src1, 1, -1, 0, 4, 1, 0, null);           // channel < 0
		list.appendPacked(src1, 1, 0x10000, 0, 4, 1, 0, null);      // channel > 0xFFFF
		list.appendPacked(src1, 1, 0, 0, 4, -1, 0, null);           // line < 0
		list.appendPacked(src1, 1, 0, 0, 4, 0x100000, 0, null);     // line > 0xFFFFF
		list.appendPacked(src1, 1, 0, 0, 4, 1, -1, null);           // charPos < 0
		list.appendPacked(src1, 1, 0, 0, 4, 1, 0x1000, null);       // charPos > 0xFFF
		list.appendPacked(src1, 1, 0, 0, 4, 1, 0, "override");      // textOverride != null while packedMode == true
		assertEquals(12, list.size());
		assertEquals("gamma", list.get(2).getText());
		assertEquals(-2, list.get(3).getType());
		assertEquals(65534, list.get(4).getType());
		assertEquals(-1, list.get(5).getChannel());
		assertEquals(0x10000, list.get(6).getChannel());
		assertEquals(-1, list.get(7).getLine());
		assertEquals(0x100000, list.get(8).getLine());
		assertEquals(-1, list.get(9).getCharPositionInLine());
		assertEquals(0x1000, list.get(10).getCharPositionInLine());
		assertEquals("override", list.get(11).getText());

		// hasPackedChunkMetadata boundary guards
		assertFalse(list.hasPackedChunkMetadata(-1));
		assertFalse(list.hasPackedChunkMetadata(999));
		assertTrue(list.hasPackedChunkMetadata(0));
		assertFalse(list.hasPackedChunkMetadata(1));

		// 2. Exact INITIAL_CHUNK_DIR * CHUNK_SIZE (1024) object tokens followed by first packed token -> ensureDeltaChunk while loop doubles dirLen
		TokenList objThenPacked = new TokenList();
		for (int i = 0; i < TokenList.CHUNK_SIZE * 4; i++) {
			objThenPacked.appendFast(tok(1, "o" + i));
		}
		objThenPacked.appendPacked(src1, 2, 0, 0, 4, 1, 0, null);
		assertTrue(objThenPacked.packedMode);
		assertTrue(objThenPacked.hasPackedChunkMetadata(4));
		assertEquals("alpha", objThenPacked.get(TokenList.CHUNK_SIZE * 4).getText());

		// 3. Exact INITIAL_CHUNK_DIR * CHUNK_SIZE (1024) packed tokens followed by first object token -> growTokenChunks while loop doubles dirLen
		TokenList packedThenObj = new TokenList();
		for (int i = 0; i < TokenList.CHUNK_SIZE * 4; i++) {
			packedThenObj.appendPacked(src1, 1, 0, 0, 4, 1, 0, null);
		}
		CommonToken tailObj = tok(9, "tailObj");
		packedThenObj.appendFast(tailObj);
		org.junit.Assert.assertSame(tailObj, packedThenObj.get(TokenList.CHUNK_SIZE * 4));

		// 4. getExistingObject when chunks.length < chunkIndex (c >= dir.length) returns null without throwing
		TokenList sparseDir = new TokenList();
		for (int i = 0; i < TokenList.CHUNK_SIZE; i++) {
			sparseDir.appendPacked(src1, 1, 0, 0, 4, 1, 0, null);
		}
		assertEquals("alpha", sparseDir.get(0).getText()); // initializes chunks with INITIAL_CHUNK_DIR == 4
		for (int i = 0; i < TokenList.CHUNK_SIZE * 4; i++) {
			sparseDir.appendPacked(src1, 1, 0, 0, 4, 1, 0, null);
		}
		// Chunk 4 is packed, chunks directory still has length 4
		org.junit.Assert.assertNull(sparseDir.getExistingObject(TokenList.CHUNK_SIZE * 4));

		// 5. add(null) & add(size, null) in object mode (!packedMode), plus add(nonNull) & remove(0) in packed mode
		TokenList objNulls = new TokenList();
		assertTrue(objNulls.add(null));
		objNulls.add(objNulls.size(), null);
		assertFalse(objNulls.packedMode);
		assertEquals(2, objNulls.size());
		org.junit.Assert.assertNull(objNulls.get(0));
		org.junit.Assert.assertNull(objNulls.get(1));

		TokenList packedOps = new TokenList();
		packedOps.appendPacked(src1, 1, 0, 0, 4, 1, 0, null);
		assertTrue(packedOps.add(tok(2, "keepPacked1")));
		packedOps.add(packedOps.size(), tok(3, "keepPacked2"));
		assertTrue("Non-null add at tail must preserve packedMode", packedOps.packedMode);
		Token removed = packedOps.remove(0);
		assertEquals("alpha", removed.getText());
		assertFalse("remove() in packed mode must demote to object mode", packedOps.packedMode);
		assertEquals(2, packedOps.size());
		assertEquals("keepPacked1", packedOps.get(0).getText());
		assertEquals("keepPacked2", packedOps.get(1).getText());
	}
}
