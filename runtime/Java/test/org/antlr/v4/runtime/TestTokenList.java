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

		// 3. Cross > 4 packed 128-slot pages (> 512 packed tokens) to grow packedMetaA/B directories
		TokenList densePacked = new TokenList();
		for (int i = 0; i < 600; i++) {
			densePacked.appendPacked(src, (i % 5) + 1, i % 2, 0, 4, 1, 0, null);
		}
		assertEquals(600, densePacked.size());
		for (int i = 0; i < 600; i++) {
			org.junit.Assert.assertNull(densePacked.getExistingObject(i));
			assertEquals((i % 5) + 1, densePacked.typeAtFast(i));
			assertEquals(i % 2, densePacked.channelAtFast(i));
		}
		assertEquals("alpha", densePacked.get(599).getText());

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
}
