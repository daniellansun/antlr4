/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Tuple2;

import java.util.Arrays;

/**
 * Package-private static chunk-scanning, compact/wide record conversion, and
 * structural-shift helpers for {@link TokenList}, keeping {@link TokenList}
 * compact and focused on storage lifecycle and packed SoA page transitions.
 */
final class TokenListSupport {

	private TokenListSupport() {
	}

	static int compactType(long rec) {
		return ((int) ((rec >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
	}

	static int compactChannel(long rec) {
		return (int) ((rec >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
	}

	static boolean fitsCompact(int start, int len, int type, int channel, int line, int charPos) {
		return ((start >>> 19) | (len >>> 8) | ((type + 1) >>> 10)
			| (channel >>> 2) | (line >>> 14) | (charPos >>> 10)) == 0;
	}

	static long packCompact(int start, int len, int type, int channel, int line, int charPos) {
		return (((long) start) << TokenList.COMPACT_START_SHIFT)
			| (((long) len) << TokenList.COMPACT_LEN_SHIFT)
			| (((long) (type + 1)) << TokenList.COMPACT_TYPE_SHIFT)
			| (((long) channel) << TokenList.COMPACT_CHANNEL_SHIFT)
			| (((long) line) << TokenList.COMPACT_LINE_SHIFT)
			| (charPos & 0x3FFL);
	}

	static long packCompactLineFree(int start, int len, int type, int channel) {
		return Long.MIN_VALUE
			| (((long) start) << 36)
			| (((long) (type + 1)) << TokenList.COMPACT_TYPE_SHIFT)
			| (((long) channel) << TokenList.COMPACT_CHANNEL_SHIFT)
			| (len & 0xFFFFFFL);
	}

	static int lineFreeStart(long rec) {
		return (int) ((rec >>> 36) & 0x7FFFFFFL);
	}

	static int lineFreeLen(long rec) {
		return (int) (rec & 0xFFFFFFL);
	}

	static int compactRecordStart(long rec) {
		return rec < 0L ? lineFreeStart(rec) : (int) (rec >>> TokenList.COMPACT_START_SHIFT);
	}

	static CommonToken unpackCompactToken(TokenList list, long rec, int index) {
		if (rec < 0L) {
			return unpackCompactLineFreeToken(list, rec, index);
		}
		int start = (int) (rec >>> TokenList.COMPACT_START_SHIFT);
		int len = (int) ((rec >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL);
		int type = ((int) ((rec >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
		int channel = (int) ((rec >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
		int line = (int) ((rec >>> TokenList.COMPACT_LINE_SHIFT) & 0x3FFFL);
		int charPos = (int) (rec & 0x3FFL);
		CommonToken ct = new CommonToken(list.packedSource, type, channel, start, start + len - 1, line, charPos);
		ct.index = index;
		return ct;
	}

	private static CommonToken unpackCompactLineFreeToken(TokenList list, long rec, int index) {
		int start = lineFreeStart(rec);
		int len = lineFreeLen(rec);
		int type = compactType(rec);
		int channel = compactChannel(rec);
		long lc = list.resolveLineAndCharPos(start);
		CommonToken ct = new CommonToken(list.packedSource, type, channel, start, start + len - 1,
			(int) (lc >>> 32), (int) lc);
		ct.index = index;
		return ct;
	}

	static CommonToken unpackWideToken(TokenList list, long mA, long mB, int index) {
		int start = (int) (mA >>> 32) & 0x7FFFFFFF;
		int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
		int channel = (int) (mA & 0xFFFFL);
		int stop = (int) (mB >>> 32);
		int line;
		int charPos;
		if (mA < 0L) {
			long lc = list.resolveLineAndCharPos(start);
			line = (int) (lc >>> 32);
			charPos = (int) lc;
		}
		else {
			line = (int) ((mB >>> 12) & 0xFFFFFL);
			charPos = (int) (mB & 0xFFFL);
		}
		CommonToken ct = new CommonToken(list.packedSource, type, channel, start, stop, line, charPos);
		ct.index = index;
		return ct;
	}

	static long[] promoteCompactPageToWide(long[] pageA, int filledCount) {
		long[] pageB = new long[TokenList.PACKED_SIZE];
		expandCompactRangeToWide(pageA, pageB, 0, filledCount);
		return pageB;
	}

	/**
	 * Expands {@code count} compact 1-long records in {@code pageA[from .. from + count)}
	 * in-place into wide 2-long records across {@code (pageA, pageB)}, preserving
	 * bit-63 line-free records without eager {@link LineIndex} materialization
	 * or coordinate truncation.
	 *
	 * @param pageA backing low/compact page array
	 * @param pageB backing wide-coordinate page array
	 * @param from inclusive starting slot offset
	 * @param count number of compact records to expand
	 */
	static void expandCompactRangeToWide(long[] pageA, long[] pageB, int from, int count) {
		for (int i = from, end = from + count; i < end; i++) {
			long c = pageA[i];
			int tp1 = (int) ((c >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL);
			int ch = (int) ((c >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L);
			if (c < 0L) {
				int st = lineFreeStart(c);
				int ln = lineFreeLen(c);
				pageA[i] = Long.MIN_VALUE | (((long) st) << 32) | (((long) tp1) << 16) | (ch & 0xFFFFL);
				pageB[i] = ((long) (st + ln - 1)) << 32;
			}
			else {
				int st = (int) (c >>> TokenList.COMPACT_START_SHIFT);
				int ln = (int) ((c >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL);
				int li = (int) ((c >>> TokenList.COMPACT_LINE_SHIFT) & 0x3FFFL);
				int cp = (int) (c & 0x3FFL);
				pageA[i] = (((long) st) << 32) | (((long) tp1) << 16) | (ch & 0xFFFFL);
				pageB[i] = (((long) (st + ln - 1)) << 32) | (((long) li) << 12) | (cp & 0xFFFL);
			}
		}
	}

	/**
	 * Stores a single isolated compact-overflowing token (e.g. a {@code >= 256}-char
	 * block/Javadoc comment) directly in {@code chunks[curChunkIndex][curOffset]}
	 * while advancing {@code packedSize} with a shadowed {@code 0L} placeholder
	 * on the active compact identity page, avoiding whole-page wide promotion
	 * ({@code long[256]}) and keeping flat batch scanning active on the next slot.
	 */
	static boolean tryAppendCompactOverflowToken(TokenList list,
												 Tuple2<? extends TokenSource, CharStream> sourcePair,
												 long typeAndChannel,
												 long startAndStop,
												 long lineAndCharPos)
	{
		int start = (int) (startAndStop >>> 32);
		int line = (int) (lineAndCharPos >>> 32);
		if (!list.packedMode || list.packedSource != sourcePair
				|| !list.curChunkIdentityPacked || list.curPackedB != null
				|| list.curOffset >= TokenList.CHUNK_SIZE
				|| start < 0 || start >= (1 << 19) || line < 0 || line >= (1 << 14)) {
			return false;
		}
		int pIdx = list.packedSize;
		int page = pIdx >>> TokenList.PACKED_SHIFT;
		int pOff = pIdx & TokenList.PACKED_MASK;
		long[][] metaA = list.packedMetaA;
		if (metaA == null || page >= metaA.length || metaA[page] != list.curPackedA || list.curPackedA == null) {
			return false;
		}
		int off = list.curOffset;
		CommonToken ct = new CommonToken(sourcePair,
			(int) (typeAndChannel >>> 32), (int) typeAndChannel,
			start, (int) startAndStop, line, (int) lineAndCharPos);
		ct.index = list.size;
		Token[] tc = list.ensureTokenChunk(list.curChunkIndex);
		tc[off] = ct;
		list.curPackedA[pOff] = 0L;
		list.packedSize = pIdx + 1;
		list.curOffset = off + 1;
		list.size++;
		list.bumpModCount();
		return true;
	}

	/**
	 * Pre-sizes packed chunk/page directories once at the start of
	 * {@link BufferedTokenStream#fill()} to eliminate repeated directory doubling
	 * and {@link Arrays#fill} passes on medium and large files.
	 */
	static void ensurePackedDirCapacity(TokenList list, int minDirs) {
		if (minDirs <= TokenList.INITIAL_CHUNK_DIR) {
			return;
		}
		int dirLen = nextDirLen(TokenList.INITIAL_CHUNK_DIR, minDirs - 1);
		if (list.chunkPackedBase == null) {
			int[] base = new int[dirLen];
			Arrays.fill(base, TokenList.NO_PACKED_CHUNK);
			list.chunkPackedBase = base;
		}
		if (list.packedMetaA == null) {
			list.packedMetaA = new long[dirLen][];
			list.packedMetaB = new long[dirLen][];
		}
	}

	static int nextDirLen(int curLen, int needIdx) {
		if (curLen <= 0 || needIdx >= (1 << 30)) {
			throw new OutOfMemoryError();
		}
		int len = curLen;
		while (len <= needIdx) {
			len <<= 1;
		}
		return len;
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
	 * Compares the text of the token at {@code index} against {@code expected}
	 * without materializing a {@link CommonToken} or slicing a {@link String}
	 * when the slot is stored in packed SoA form.
	 *
	 * @param list backing token list
	 * @param index valid token index in {@code [0, list.size)}
	 * @param expected expected text (may be {@code null})
	 * @return {@code true} iff the token text equals {@code expected}
	 */
	static boolean textEqualsAt(TokenList list, int index, String expected) {
		if (!list.packedMode) {
			return SoftKeywordSupport.tokenTextEquals(list.getObjectFast(index), expected);
		}
		Token existing = list.getExistingObject(index);
		if (existing != null) {
			return SoftKeywordSupport.tokenTextEquals(existing, expected);
		}
		int c = index >>> TokenList.CHUNK_SHIFT;
		int off = index & TokenList.CHUNK_MASK;
		byte[][] deltas = list.packedDeltaChunks;
		byte[] delta = (deltas != null && c < deltas.length) ? deltas[c] : null;
		int pIdx = list.chunkPackedBase[c] + (delta == null ? off : (delta[off] & 0xFF));
		int page = pIdx >>> TokenList.PACKED_SHIFT;
		int pOff = pIdx & TokenList.PACKED_MASK;
		long mA = list.packedMetaA[page][pOff];
		long[] pageB = list.packedMetaB[page];
		int start;
		int stop;
		if (pageB == null) {
			if (mA < 0L) {
				start = lineFreeStart(mA);
				stop = start + lineFreeLen(mA) - 1;
			}
			else {
				start = (int) (mA >>> TokenList.COMPACT_START_SHIFT);
				stop = start + ((int) ((mA >>> TokenList.COMPACT_LEN_SHIFT) & 0xFFL)) - 1;
			}
		}
		else {
			start = (int) (mA >>> 32) & 0x7FFFFFFF;
			stop = (int) (pageB[pOff] >>> 32);
		}
		CharStream input = list.packedSource != null ? list.packedSource.getItem2() : null;
		return SoftKeywordSupport.textEqualsStreamRange(input, start, stop, expected);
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
				type = compactType(mA);
				ch = compactChannel(mA);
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
					type = compactType(mA);
					ch = compactChannel(mA);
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

	/**
	 * Returns {@code true} iff chunk 0 already holds materialized {@link Token}
	 * objects in every slot {@code [0, count)}, allowing {@link TokenList} to
	 * demote cleanly back to pure object mode without allocating a delta array.
	 *
	 * @param chunks chunk directory (may be {@code null})
	 * @param count number of occupied slots in chunk 0
	 * @return {@code true} if all {@code count} slots in chunk 0 are non-null
	 */
	static boolean allChunkZeroMaterialized(Token[][] chunks, int count) {
		if (chunks == null) {
			return false;
		}
		Token[] chunk0 = chunks[0];
		if (chunk0 == null) {
			return false;
		}
		for (int i = 0; i < count; i++) {
			if (chunk0[i] == null) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Resets packed SoA state on {@code list}, optionally retaining reusable
	 * page-0 primitive backing arrays up to {@link TokenList#MAX_REUSABLE_PACKED_DIR}.
	 *
	 * @param list target token list
	 * @param keepPage0 {@code true} when clearing between parses to reuse page-0 primitive storage
	 */
	static void resetPackedState(TokenList list, boolean keepPage0) {
		list.packedMode = false;
		list.packedSource = null;
		list.packedDeltaChunks = null;
		list.curDeltaChunk = null;
		list.curChunkPackedBase = TokenList.NO_PACKED_CHUNK;
		list.curChunkIdentityPacked = false;
		list.curPackedA = null;
		list.curPackedB = null;
		list.packedSize = 0;
		list.lineIndex = null;
		list.lineFreeState = 0;
		if (keepPage0 && list.packedMetaA != null && list.packedMetaA[0] != null) {
			if (list.packedMetaA.length > TokenList.MAX_REUSABLE_PACKED_DIR) {
				list.packedMetaA = Arrays.copyOf(list.packedMetaA, TokenList.MAX_REUSABLE_PACKED_DIR);
				list.packedMetaB = new long[TokenList.MAX_REUSABLE_PACKED_DIR][];
			}
			else {
				Arrays.fill(list.packedMetaB, 0, list.packedMetaB.length, null);
			}
			if (list.chunkPackedBase != null && list.chunkPackedBase.length <= TokenList.MAX_REUSABLE_PACKED_DIR) {
				Arrays.fill(list.chunkPackedBase, TokenList.NO_PACKED_CHUNK);
			}
			else {
				list.chunkPackedBase = null;
			}
			return;
		}
		list.chunkPackedBase = null;
		list.packedMetaA = null;
		list.packedMetaB = null;
	}

	/**
	 * Materializes all packed tokens on {@code list} and switches back to
	 * object mode prior to mid-list structural edits.
	 *
	 * @param list target token list
	 */
	static void demoteToObjectMode(TokenList list) {
		if (list.size == 0) {
			resetPackedState(list, false);
			return;
		}
		int tailIndex = (list.size - 1) >>> TokenList.CHUNK_SHIFT;
		for (int c = 0; c <= tailIndex; c++) {
			int baseIdx = c << TokenList.CHUNK_SHIFT;
			int end = Math.min(list.size - baseIdx, TokenList.CHUNK_SIZE);
			Token[] tc = list.ensureTokenChunk(c);
			for (int off = 0; off < end; off++) {
				if (tc[off] == null) {
					list.materializeAt(baseIdx | off);
				}
			}
		}
		list.curChunkIndex = tailIndex;
		list.curChunk = list.chunks[tailIndex];
		list.curOffset = ((list.size - 1) & TokenList.CHUNK_MASK) + 1;
		resetPackedState(list, false);
	}

	/**
	 * Out-of-line 2-GPR cold continuation for {@link TokenList#appendFast(Token)}
	 * invoked once every 256 tokens (on chunk boundary rollover) or when an
	 * object append lands inside an identity-packed chunk. Intentionally sized
	 * strictly above HotSpot C2's {@code FreqInlineSize} ({@code > 325 B}) so
	 * frontier loops ({@link CommonTokenStreamCursor#advanceNonEOF},
	 * {@link CodePointTokenBatcher#finishOnChannelFrontier}) never inline chunk
	 * directory allocation, {@code Arrays.copyOf}, or delta materialization into
	 * hot L1i code.
	 *
	 * @param list target token list
	 * @param t token to append
	 */
	static void appendFastCold(TokenList list, Token t) {
		list.bumpModCount();
		int off = list.curOffset;
		int chunkIdx;
		if (off == TokenList.CHUNK_SIZE) {
			chunkIdx = (list.size == 0) ? 0 : list.curChunkIndex + 1;
			list.curChunkIndex = chunkIdx;
			list.curDeltaChunk = null;
			list.curChunkPackedBase = TokenList.NO_PACKED_CHUNK;
			list.curChunkIdentityPacked = false;
			off = 0;
		}
		else {
			chunkIdx = list.curChunkIndex;
			if (list.curChunkIdentityPacked) {
				if (chunkIdx == 0 && list.packedSize == off && allChunkZeroMaterialized(list.chunks, off)) {
					resetPackedState(list, false);
				}
				else {
					byte[][] deltaDir = list.packedDeltaChunks;
					if (deltaDir == null) {
						int baseLen = list.chunkPackedBase != null
							? list.chunkPackedBase.length
							: TokenList.INITIAL_CHUNK_DIR;
						deltaDir = new byte[nextDirLen(Math.max(TokenList.INITIAL_CHUNK_DIR, baseLen), chunkIdx)][];
						list.packedDeltaChunks = deltaDir;
					}
					else if (chunkIdx >= deltaDir.length) {
						deltaDir = Arrays.copyOf(deltaDir, nextDirLen(deltaDir.length, chunkIdx));
						list.packedDeltaChunks = deltaDir;
					}
					byte[] delta = new byte[TokenList.CHUNK_SIZE];
					for (int i = 0; i < off; i++) {
						delta[i] = (byte) i;
					}
					deltaDir[chunkIdx] = delta;
					list.curDeltaChunk = delta;
					list.curChunkIdentityPacked = false;
				}
			}
		}
		Token[][] dir = list.chunks;
		if (dir == null) {
			int baseLen = list.chunkPackedBase != null
				? list.chunkPackedBase.length
				: TokenList.INITIAL_CHUNK_DIR;
			dir = new Token[nextDirLen(Math.max(TokenList.INITIAL_CHUNK_DIR, baseLen), chunkIdx)][];
			list.chunks = dir;
		}
		else if (chunkIdx >= dir.length) {
			dir = Arrays.copyOf(dir, nextDirLen(dir.length, chunkIdx));
			list.chunks = dir;
		}
		Token[] chunk = dir[chunkIdx];
		if (chunk == null) {
			chunk = new Token[TokenList.CHUNK_SIZE];
			dir[chunkIdx] = chunk;
		}
		list.curChunk = chunk;
		chunk[off] = t;
		list.curOffset = off + 1;
		list.size++;
	}

	/**
	 * Cold {@link TokenList#set(int, Token)} implementation extracted to keep
	 * {@link TokenList} well below the 1,000-LOC ceiling.
	 */
	static Token set(TokenList list, int index, Token element) {
		if (index < 0 || index >= list.size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + list.size);
		}
		int c = index >>> TokenList.CHUNK_SHIFT;
		int slot = index & TokenList.CHUNK_MASK;
		if (!list.packedMode) {
			Token[] chunk = list.chunks[c];
			Token old = chunk[slot];
			chunk[slot] = element;
			return old;
		}
		if (element == null) {
			demoteToObjectMode(list);
			Token[] chunk = list.chunks[c];
			Token old = chunk[slot];
			chunk[slot] = null;
			return old;
		}
		Token old = list.getPackedFast(index);
		list.chunks[c][slot] = element;
		return old;
	}

	/**
	 * Cold {@link TokenList#add(int, Token)} implementation extracted to keep
	 * {@link TokenList} well below the 1,000-LOC ceiling.
	 */
	static void addAt(TokenList list, int index, Token element) {
		if (index < 0 || index > list.size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + list.size);
		}
		if (index == list.size) {
			if (element == null && list.packedMode) {
				demoteToObjectMode(list);
			}
			list.appendFast(element);
			return;
		}
		if (list.packedMode) {
			demoteToObjectMode(list);
		}
		// Append dummy slot at end (which bumps modCount), then shift right from index..size-2
		list.appendFast(null);
		shiftRightAcrossChunks(list.chunks, index, list.size - 1);
		list.chunks[index >>> TokenList.CHUNK_SHIFT][index & TokenList.CHUNK_MASK] = element;
	}

	/**
	 * Cold {@link TokenList#remove(int)} implementation extracted to keep
	 * {@link TokenList} well below the 1,000-LOC ceiling.
	 */
	static Token removeAt(TokenList list, int index) {
		if (index < 0 || index >= list.size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + list.size);
		}
		if (list.packedMode) {
			demoteToObjectMode(list);
		}
		list.bumpModCount();
		Token old = list.chunks[index >>> TokenList.CHUNK_SHIFT][index & TokenList.CHUNK_MASK];
		int last = list.size - 1;
		shiftLeftAcrossChunks(list.chunks, index, last);
		list.chunks[last >>> TokenList.CHUNK_SHIFT][last & TokenList.CHUNK_MASK] = null;
		list.size = last;
		if (list.size == 0) {
			list.curChunkIndex = 0;
			list.curChunk = list.chunks[0];
			list.curOffset = 0;
		}
		else {
			int tailIndex = (list.size - 1) >>> TokenList.CHUNK_SHIFT;
			list.curChunkIndex = tailIndex;
			list.curChunk = list.chunks[tailIndex];
			list.curOffset = ((list.size - 1) & TokenList.CHUNK_MASK) + 1;
		}
		return old;
	}

	/**
	 * Cold {@link TokenList#clear()} implementation extracted to keep
	 * {@link TokenList} well below the 1,000-LOC ceiling.
	 */
	static void clear(TokenList list) {
		list.bumpModCount();
		if (list.packedMode) {
			resetPackedState(list, true);
			list.chunks = null;
			list.curChunk = TokenList.EMPTY_CHUNK;
			list.curChunkIndex = 0;
			list.curOffset = TokenList.CHUNK_SIZE;
			list.size = 0;
			return;
		}
		if (list.chunks == null) {
			list.size = 0;
			return;
		}
		if (list.chunks.length > TokenList.INITIAL_CHUNK_DIR) {
			list.chunks = null;
			list.curChunk = TokenList.EMPTY_CHUNK;
			list.curChunkIndex = 0;
			list.curOffset = TokenList.CHUNK_SIZE;
			list.size = 0;
			return;
		}
		if (list.size > 0) {
			int firstClear = Math.min(list.size, TokenList.CHUNK_SIZE);
			Arrays.fill(list.chunks[0], 0, firstClear, null);
			int usedChunks = (list.size + TokenList.CHUNK_SIZE - 1) >>> TokenList.CHUNK_SHIFT;
			if (usedChunks > 1) {
				Arrays.fill(list.chunks, 1, usedChunks, null);
			}
		}
		list.size = 0;
		list.curChunkIndex = 0;
		list.curChunk = list.chunks[0];
		list.curOffset = 0;
	}

	/**
	 * Cold packed-mode channel scan loop extracted from {@link TokenList} to
	 * keep {@link TokenList} safely below the 1,000-LOC ceiling.
	 */
	static long scanPackedInternal(TokenList list, int j, int sz, int targetChannel, boolean requireCommonToken) {
		final Token[][] dir = list.chunks;
		final int dirLen = dir != null ? dir.length : 0;
		final int[] bases = list.chunkPackedBase;
		final int baseLen = bases != null ? bases.length : 0;
		final byte[][] deltaDir = list.packedDeltaChunks;
		final int deltaLen = deltaDir != null ? deltaDir.length : 0;
		final long[][] metaA = list.packedMetaA;
		final long[][] metaB = list.packedMetaB;
		while (j < sz) {
			int c = j >>> TokenList.CHUNK_SHIFT;
			int off = j & TokenList.CHUNK_MASK;
			int chunkEnd = Math.min(sz - (c << TokenList.CHUNK_SHIFT), TokenList.CHUNK_SIZE);
			Token[] tokChunk = (c < dirLen) ? dir[c] : null;
			int base = (c < baseLen) ? bases[c] : TokenList.NO_PACKED_CHUNK;
			long hit;
			if (base < 0) {
				hit = scanObjectChunk(tokChunk, c << TokenList.CHUNK_SHIFT, off, chunkEnd, targetChannel, requireCommonToken);
			}
			else {
				byte[] deltaChunk = (c < deltaLen) ? deltaDir[c] : null;
				if (tokChunk == null) {
					hit = scanPurePackedChunk(deltaChunk, base, metaA, metaB, c << TokenList.CHUNK_SHIFT, off, chunkEnd, targetChannel);
				}
				else {
					hit = scanMixedPackedChunk(tokChunk, deltaChunk, base, metaA, metaB, c << TokenList.CHUNK_SHIFT, off, chunkEnd, targetChannel, requireCommonToken);
				}
			}
			if (hit != -1L) {
				return hit;
			}
			j = (c + 1) << TokenList.CHUNK_SHIFT;
		}
		return -1L;
	}
}
