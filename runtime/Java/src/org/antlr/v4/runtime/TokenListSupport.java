/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

/**
 * Package-private static chunk-scanning and structural-shift helpers for
 * {@link TokenList}, keeping {@link TokenList} compact and focused on storage
 * lifecycle and packed SoA page transitions.
 */
final class TokenListSupport {

	private TokenListSupport() {
	}

	static long scanObjectChunk(Token[] tokChunk, int baseIdx, int off, int end,
								int targetChannel, boolean requireCommonToken) {
		while (off < end) {
			Token t = tokChunk[off];
			if (t == null) {
				return -2L;
			}
			if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
				int idx = baseIdx | off;
				return requireCommonToken ? TokenList.packMaterializedToken(t, idx) : (((long) idx) << 32);
			}
			off++;
		}
		return -1L;
	}

	static long scanPurePackedChunk(byte[] deltaChunk, int packedBase, long[][] metaA, long[][] metaB,
									int baseIdx, int off, int end, int targetChannel)
	{
		int curPageIdx = -1;
		long[] pageA = null;
		boolean compact = false;
		while (off < end) {
			int pIdx = packedBase + (deltaChunk == null ? off : (deltaChunk[off] & 0xFF));
			int pageIdx = pIdx >>> TokenList.PACKED_SHIFT;
			if (pageIdx != curPageIdx) {
				curPageIdx = pageIdx;
				pageA = metaA[pageIdx];
				compact = metaB[pageIdx] == null;
			}
			long mA = pageA[pIdx & TokenList.PACKED_MASK];
			int type;
			int ch;
			if (compact) {
				type = TokenList.compactType(mA);
				ch = TokenList.compactChannel(mA);
			}
			else {
				type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
				ch = (int) (mA & 0xFFFFL);
			}
			if (ch == targetChannel || type == Token.EOF) {
				return (((long) (baseIdx | off)) << 32) | (type & 0xFFFFFFFFL);
			}
			off++;
		}
		return -1L;
	}

	static long scanMixedPackedChunk(Token[] tokChunk, byte[] deltaChunk, int packedBase,
									 long[][] metaA, long[][] metaB,
									 int baseIdx, int off, int end, int targetChannel, boolean requireCommonToken)
	{
		int curPageIdx = -1;
		long[] pageA = null;
		boolean compact = false;
		while (off < end) {
			Token t = tokChunk[off];
			if (t != null) {
				if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
					int idx = baseIdx | off;
					return requireCommonToken ? TokenList.packMaterializedToken(t, idx) : (((long) idx) << 32);
				}
			}
			else {
				int pIdx = packedBase + (deltaChunk == null ? off : (deltaChunk[off] & 0xFF));
				int pageIdx = pIdx >>> TokenList.PACKED_SHIFT;
				if (pageIdx != curPageIdx) {
					curPageIdx = pageIdx;
					pageA = metaA[pageIdx];
					compact = metaB[pageIdx] == null;
				}
				long mA = pageA[pIdx & TokenList.PACKED_MASK];
				int type;
				int ch;
				if (compact) {
					type = TokenList.compactType(mA);
					ch = TokenList.compactChannel(mA);
				}
				else {
					type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
					ch = (int) (mA & 0xFFFFL);
				}
				if (ch == targetChannel || type == Token.EOF) {
					return (((long) (baseIdx | off)) << 32) | (type & 0xFFFFFFFFL);
				}
			}
			off++;
		}
		return -1L;
	}

	static void shiftRightAcrossChunks(Token[][] chunks, int firstIndex, int dstLastIndex) {
		int firstChunkIdx = firstIndex >>> TokenList.CHUNK_SHIFT;
		int firstOff = firstIndex & TokenList.CHUNK_MASK;
		int dstChunkIdx = dstLastIndex >>> TokenList.CHUNK_SHIFT;
		int dstOff = dstLastIndex & TokenList.CHUNK_MASK;
		if (firstChunkIdx == dstChunkIdx) {
			Token[] chunk = chunks[firstChunkIdx];
			System.arraycopy(chunk, firstOff, chunk, firstOff + 1, dstOff - firstOff);
			return;
		}
		Token[] tail = chunks[dstChunkIdx];
		if (dstOff > 0) {
			System.arraycopy(tail, 0, tail, 1, dstOff);
		}
		tail[0] = chunks[dstChunkIdx - 1][TokenList.CHUNK_SIZE - 1];
		for (int c = dstChunkIdx - 1; c > firstChunkIdx; c--) {
			Token[] cur = chunks[c];
			System.arraycopy(cur, 0, cur, 1, TokenList.CHUNK_SIZE - 1);
			cur[0] = chunks[c - 1][TokenList.CHUNK_SIZE - 1];
		}
		Token[] first = chunks[firstChunkIdx];
		int firstLen = TokenList.CHUNK_SIZE - 1 - firstOff;
		if (firstLen > 0) {
			System.arraycopy(first, firstOff, first, firstOff + 1, firstLen);
		}
	}

	static void shiftLeftAcrossChunks(Token[][] chunks, int firstIndex, int lastIndex) {
		int firstChunkIdx = firstIndex >>> TokenList.CHUNK_SHIFT;
		int firstOff = firstIndex & TokenList.CHUNK_MASK;
		int lastChunkIdx = lastIndex >>> TokenList.CHUNK_SHIFT;
		int lastOff = lastIndex & TokenList.CHUNK_MASK;
		if (firstChunkIdx == lastChunkIdx) {
			int len = lastOff - firstOff;
			if (len > 0) {
				Token[] chunk = chunks[firstChunkIdx];
				System.arraycopy(chunk, firstOff + 1, chunk, firstOff, len);
			}
			return;
		}
		Token[] first = chunks[firstChunkIdx];
		int firstLen = TokenList.CHUNK_SIZE - 1 - firstOff;
		if (firstLen > 0) {
			System.arraycopy(first, firstOff + 1, first, firstOff, firstLen);
		}
		first[TokenList.CHUNK_SIZE - 1] = chunks[firstChunkIdx + 1][0];
		for (int c = firstChunkIdx + 1; c < lastChunkIdx; c++) {
			Token[] cur = chunks[c];
			System.arraycopy(cur, 1, cur, 0, TokenList.CHUNK_SIZE - 1);
			cur[TokenList.CHUNK_SIZE - 1] = chunks[c + 1][0];
		}
		if (lastOff > 0) {
			Token[] tail = chunks[lastChunkIdx];
			System.arraycopy(tail, 1, tail, 0, lastOff);
		}
	}
}
