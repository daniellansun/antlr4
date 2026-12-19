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

	/**
	 * Scans an object-only {@link Token} chunk in {@code [off, end)} for the
	 * first token matching {@code targetChannel} or {@link Token#EOF}.
	 *
	 * @param tokChunk backing token array for the current chunk
	 * @param baseIdx chunk base token index ({@code chunkIdx << CHUNK_SHIFT})
	 * @param off inclusive starting offset within {@code tokChunk}
	 * @param end exclusive ending offset within {@code tokChunk}
	 * @param targetChannel channel to match
	 * @param requireCommonToken {@code true} to require an index-matched {@link CommonToken}
	 * @return packed {@code (index, type)} hit ({@code >= 0L}), {@code -1L} if none,
	 *         or {@code -2L} when caller fallback is required
	 */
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

	/**
	 * Scans a pure-packed chunk (no materialized {@link Token} objects) in
	 * {@code [off, end)} for the first slot matching {@code targetChannel} or
	 * {@link Token#EOF}.
	 *
	 * @param deltaChunk optional per-chunk delta map, or {@code null} for identity chunks
	 * @param packedBase base packed-page index for this chunk
	 * @param metaA primary packed metadata pages
	 * @param metaB secondary wide packed metadata pages ({@code null} entry indicates compact 8-byte page)
	 * @param baseIdx chunk base token index ({@code chunkIdx << CHUNK_SHIFT})
	 * @param off inclusive starting offset within the chunk
	 * @param end exclusive ending offset within the chunk
	 * @param targetChannel channel to match
	 * @return packed {@code (index, type)} hit ({@code >= 0L}), or {@code -1L} if none
	 */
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

	/**
	 * Scans a mixed chunk containing both materialized {@link Token} slots and
	 * packed metadata slots in {@code [off, end)} for the first match on
	 * {@code targetChannel} or {@link Token#EOF}, always inspecting materialized
	 * objects before packed records.
	 *
	 * @param tokChunk backing token array holding already-materialized slots
	 * @param deltaChunk optional per-chunk delta map, or {@code null} for identity chunks
	 * @param packedBase base packed-page index for this chunk
	 * @param metaA primary packed metadata pages
	 * @param metaB secondary wide packed metadata pages
	 * @param baseIdx chunk base token index ({@code chunkIdx << CHUNK_SHIFT})
	 * @param off inclusive starting offset within the chunk
	 * @param end exclusive ending offset within the chunk
	 * @param targetChannel channel to match
	 * @param requireCommonToken {@code true} to require an index-matched {@link CommonToken}
	 * @return packed {@code (index, type)} hit ({@code >= 0L}), {@code -1L} if none,
	 *         or {@code -2L} when caller fallback is required
	 */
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

	/**
	 * Shifts object-mode elements one position to the right across chunk
	 * boundaries for {@code [firstIndex, dstLastIndex)}.
	 *
	 * @param chunks chunk directory
	 * @param firstIndex inclusive insertion index
	 * @param dstLastIndex new last occupied index after the shift
	 */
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

	/**
	 * Shifts object-mode elements one position to the left across chunk
	 * boundaries for {@code (firstIndex, lastIndex]}.
	 *
	 * @param chunks chunk directory
	 * @param firstIndex index vacated by removal
	 * @param lastIndex previous last occupied index before removal
	 */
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
