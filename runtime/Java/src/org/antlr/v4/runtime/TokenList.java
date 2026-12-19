/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Tuple2;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.RandomAccess;

/**
 * Package-private dual-mode chunked {@link Token} list backing
 * {@link BufferedTokenStream} and {@link CommonTokenStream}.
 *
 * <p>Supports two transparent storage representations behind the standard JDK
 * {@link java.util.List}{@code <Token>} contract:</p>
 * <ul>
 *   <li><b>Object mode</b> (default for custom/overriding {@link TokenSource}
 *       implementations and {@code -> skip} streams where every fetched token
 *       is returned immediately as an object): stores {@link Token} references
 *       in fixed 256-slot {@code Token[]} chunks (1 KB per chunk on 64-bit
 *       CompressedOops), eliminating {@link java.util.ArrayList} resize copies
 *       with zero packed-metadata allocation.</li>
 *   <li><b>Packed Struct-of-Arrays (SoA) mode</b> (for standard {@link Lexer} +
 *       {@link CommonTokenFactory#DEFAULT} pipelines when hidden tokens or
 *       {@code LA}-only tokens are retained without allocating
 *       {@link CommonToken}s): stores packed token records compactly in fixed
 *       128-slot {@code long[128]} {@code packedMetaA}/{@code packedMetaB} pages
 *       (16 bytes per packed token: {@code startIndex}, {@code type},
 *       {@code channel}, {@code stopIndex}, {@code line},
 *       {@code charPositionInLine}), indexed from each 256-slot chunk via a
 *       lazily allocated 1-byte-per-slot delta array ({@code byte[256]}) plus a
 *       per-chunk base index. Object-only chunks allocate zero packed metadata
 *       and object appends never touch packed arrays. {@link #typeAtFast} and
 *       {@link #channelAtFast} read metadata directly without allocating a
 *       {@link CommonToken}; {@link #getFast}/{@link #get} lazily materialize
 *       and cache the exact {@link CommonToken} instance on first observation
 *       so identity ({@code get(i) == get(i)}) and {@link WritableToken}
 *       mutations are preserved with 100% fidelity.</li>
 * </ul>
 */
final class TokenList extends AbstractList<Token> implements RandomAccess {
	static final int CHUNK_SHIFT = 8;
	static final int CHUNK_SIZE = 1 << CHUNK_SHIFT; // 256
	static final int CHUNK_MASK = CHUNK_SIZE - 1;
	private static final int INITIAL_CHUNK_DIR = 4;

	private static final int PACKED_SHIFT = 7;
	private static final int PACKED_SIZE = 1 << PACKED_SHIFT; // 128
	private static final int PACKED_MASK = PACKED_SIZE - 1;

	private Token[][] chunks;
	private Token[] curChunk;
	private int curChunkIndex;
	private int curOffset = CHUNK_SIZE;
	int size;

	// Dual-mode SoA fields (false / null / 0 in object mode -> zero allocation cost).
	boolean packedMode;
	private Tuple2<? extends TokenSource, CharStream> packedSource;
	private byte[][] packedDeltaChunks;
	private int[] chunkPackedBase;
	private byte[] curDeltaChunk;
	private int curChunkPackedBase;
	private long[][] packedMetaA;
	private long[][] packedMetaB;
	private long[] curPackedA;
	private long[] curPackedB;
	private int packedSize;

	TokenList() {
	}

	/**
	 * Monomorphic append fast path shared by both object mode and packed mode
	 * whenever {@code curChunk} is ready and not full (255/256 tokens): zero
	 * {@code packedMode} branch and zero packed-metadata writes.
	 */
	void appendFast(Token t) {
		int off = curOffset;
		Token[] chunk = curChunk;
		if (off < CHUNK_SIZE && chunk != null) {
			chunk[off] = t;
			curOffset = off + 1;
			size++;
			modCount++;
			return;
		}
		appendFastSlow(t);
	}

	private void appendFastSlow(Token t) {
		modCount++;
		int off = curOffset;
		Token[] chunk;
		if (off == CHUNK_SIZE) {
			int nextIdx = (size == 0) ? 0 : curChunkIndex + 1;
			curChunkIndex = nextIdx;
			curDeltaChunk = null;
			chunk = ensureTokenChunk(nextIdx);
			curChunk = chunk;
			off = 0;
		}
		else {
			chunk = ensureTokenChunk(curChunkIndex);
			curChunk = chunk;
		}
		chunk[off] = t;
		curOffset = off + 1;
		size++;
	}

	/**
	 * Zero-object packed append for standard {@link Lexer} +
	 * {@link CommonTokenFactory#DEFAULT} pipelines. Checks packability before
	 * promoting to packed mode and falls back transparently to eager
	 * {@link CommonToken} storage for overflow coordinates or custom
	 * {@code textOverride}.
	 */
	void appendPacked(Tuple2<? extends TokenSource, CharStream> sourcePair,
					  int type,
					  int channel,
					  int start,
					  int stop,
					  int line,
					  int charPos,
					  String textOverride)
	{
		boolean canPack = textOverride == null
			&& (!packedMode || sourcePair == packedSource)
			&& type >= -1 && type <= 65533
			&& (channel & ~0xFFFF) == 0
			&& (line & ~0xFFFFF) == 0
			&& (charPos & ~0xFFF) == 0;
		if (!canPack) {
			appendUnpackable(sourcePair, type, channel, start, stop, line, charPos, textOverride);
			return;
		}
		int off = curOffset;
		byte[] deltaChunk = curDeltaChunk;
		int pIdx = packedSize;
		int pOff = pIdx & PACKED_MASK;
		if (off < CHUNK_SIZE && deltaChunk != null && pOff != 0) {
			modCount++;
			deltaChunk[off] = (byte) (pIdx - curChunkPackedBase);
			curPackedA[pOff] = (((long) start) << 32) | (((long) (type + 1)) << 16) | (channel & 0xFFFFL);
			curPackedB[pOff] = (((long) stop) << 32) | (((long) line) << 12) | (charPos & 0xFFFL);
			packedSize = pIdx + 1;
			curOffset = off + 1;
			size++;
			return;
		}
		appendPackedBoundary(sourcePair, type, channel, start, stop, line, charPos);
	}

	private void appendUnpackable(Tuple2<? extends TokenSource, CharStream> sourcePair,
								  int type, int channel, int start, int stop,
								  int line, int charPos, String textOverride) {
		CommonToken ct = new CommonToken(sourcePair, type, channel, start, stop, line, charPos);
		ct.index = size;
		if (textOverride != null) {
			ct.text = textOverride;
		}
		appendFast(ct);
	}

	private void appendPackedBoundary(Tuple2<? extends TokenSource, CharStream> sourcePair,
									  int type, int channel, int start, int stop,
									  int line, int charPos) {
		if (!packedMode) {
			packedMode = true;
			packedSource = sourcePair;
		}
		modCount++;
		int off = curOffset;
		if (off == CHUNK_SIZE) {
			curChunkIndex = (size == 0) ? 0 : curChunkIndex + 1;
			curChunk = null;
			curDeltaChunk = null;
			off = 0;
		}
		int pIdx = packedSize;
		byte[] deltaChunk = curDeltaChunk;
		int base;
		if (deltaChunk == null) {
			deltaChunk = ensureDeltaChunk(curChunkIndex, pIdx);
			base = pIdx;
		}
		else {
			base = curChunkPackedBase;
		}
		int pOff = pIdx & PACKED_MASK;
		long[] mA = (pOff == 0) ? advancePackedPage(pIdx >>> PACKED_SHIFT) : curPackedA;
		deltaChunk[off] = (byte) (pIdx - base);
		mA[pOff] = (((long) start) << 32) | (((long) (type + 1)) << 16) | (channel & 0xFFFFL);
		curPackedB[pOff] = (((long) stop) << 32) | (((long) line) << 12) | (charPos & 0xFFFL);
		packedSize = pIdx + 1;
		curOffset = off + 1;
		size++;
	}

	private byte[] ensureDeltaChunk(int chunkIdx, int basePackedIdx) {
		if (packedDeltaChunks == null) {
			int dirLen = Math.max(INITIAL_CHUNK_DIR, chunks != null ? chunks.length : INITIAL_CHUNK_DIR);
			while (dirLen <= chunkIdx) {
				dirLen <<= 1;
			}
			packedDeltaChunks = new byte[dirLen][];
			chunkPackedBase = new int[dirLen];
		}
		else if (chunkIdx >= packedDeltaChunks.length) {
			int newLen = packedDeltaChunks.length;
			while (newLen <= chunkIdx) {
				newLen <<= 1;
			}
			packedDeltaChunks = Arrays.copyOf(packedDeltaChunks, newLen);
			chunkPackedBase = Arrays.copyOf(chunkPackedBase, newLen);
		}
		byte[] delta = new byte[CHUNK_SIZE];
		packedDeltaChunks[chunkIdx] = delta;
		chunkPackedBase[chunkIdx] = basePackedIdx;
		curDeltaChunk = delta;
		curChunkPackedBase = basePackedIdx;
		return delta;
	}

	private long[] advancePackedPage(int pageIdx) {
		if (packedMetaA == null) {
			packedMetaA = new long[INITIAL_CHUNK_DIR][];
			packedMetaB = new long[INITIAL_CHUNK_DIR][];
		}
		else if (pageIdx >= packedMetaA.length) {
			int newLen = packedMetaA.length;
			while (newLen <= pageIdx) {
				newLen <<= 1;
			}
			packedMetaA = Arrays.copyOf(packedMetaA, newLen);
			packedMetaB = Arrays.copyOf(packedMetaB, newLen);
		}
		long[] pageA = new long[PACKED_SIZE];
		long[] pageB = new long[PACKED_SIZE];
		packedMetaA[pageIdx] = pageA;
		packedMetaB[pageIdx] = pageB;
		curPackedA = pageA;
		curPackedB = pageB;
		return pageA;
	}

	private Token[] ensureTokenChunk(int chunkIdx) {
		Token[][] dir = chunks;
		if (dir == null || chunkIdx >= dir.length) {
			dir = growTokenChunks(chunkIdx);
		}
		Token[] chunk = dir[chunkIdx];
		if (chunk == null) {
			chunk = new Token[CHUNK_SIZE];
			dir[chunkIdx] = chunk;
		}
		return chunk;
	}

	private Token[][] growTokenChunks(int chunkIdx) {
		Token[][] dir = chunks;
		if (dir == null) {
			int dirLen = Math.max(INITIAL_CHUNK_DIR, packedDeltaChunks != null ? packedDeltaChunks.length : INITIAL_CHUNK_DIR);
			while (dirLen <= chunkIdx) {
				dirLen <<= 1;
			}
			dir = new Token[dirLen][];
		}
		else {
			int newLen = dir.length;
			while (newLen <= chunkIdx) {
				newLen <<= 1;
			}
			dir = Arrays.copyOf(dir, newLen);
		}
		chunks = dir;
		return dir;
	}

	/**
	 * Returns the already-materialized {@link Token} at {@code index}, or
	 * {@code null} if the slot is still stored in packed SoA form. Never
	 * allocates. Split into a 16-byte wrapper plus 28-byte static helper so
	 * both stay within HotSpot C2's 35-byte {@code MaxInlineSize}.
	 */
	Token getExistingObject(int index) {
		Token[][] dir = chunks;
		return dir != null ? getExistingInDir(dir, index) : null;
	}

	private static Token getExistingInDir(Token[][] dir, int index) {
		int c = index >>> CHUNK_SHIFT;
		if (c < dir.length) {
			Token[] tc = dir[c];
			if (tc != null) {
				return tc[index & CHUNK_MASK];
			}
		}
		return null;
	}

	/** Visible for same-package tests verifying per-chunk lazy packed-metadata allocation. */
	boolean hasPackedChunkMetadata(int chunkIndex) {
		return packedDeltaChunks != null
			&& chunkIndex >= 0
			&& chunkIndex < packedDeltaChunks.length
			&& packedDeltaChunks[chunkIndex] != null;
	}

	/**
	 * Unchecked random access for object-mode stream hot paths where the caller
	 * has already verified {@code !packedMode && 0 <= index < size}.
	 */
	Token getObjectFast(int index) {
		return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
	}

	/**
	 * Unchecked random access for stream hot paths where {@code 0 <= index < size}
	 * has already been established. Lazily materializes and caches a
	 * {@link CommonToken} in packed SoA mode.
	 */
	Token getFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
		}
		return getPackedFast(index);
	}

	private Token getPackedFast(int index) {
		Token existing = getExistingObject(index);
		return existing != null ? existing : materializeAt(index);
	}

	private Token materializeAt(int index) {
		int c = index >>> CHUNK_SHIFT;
		int off = index & CHUNK_MASK;
		int pIdx = chunkPackedBase[c] + (packedDeltaChunks[c][off] & 0xFF);
		int page = pIdx >>> PACKED_SHIFT;
		int pOff = pIdx & PACKED_MASK;
		long mA = packedMetaA[page][pOff];
		long mB = packedMetaB[page][pOff];
		int start = (int) (mA >>> 32);
		int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
		int channel = (int) (mA & 0xFFFFL);
		int stop = (int) (mB >>> 32);
		int line = (int) ((mB >>> 12) & 0xFFFFFL);
		int charPos = (int) (mB & 0xFFFL);
		CommonToken ct = new CommonToken(packedSource, type, channel, start, stop, line, charPos);
		ct.index = index;
		Token[] tc = ensureTokenChunk(c);
		tc[off] = ct;
		if (c == curChunkIndex && curChunk == null) {
			curChunk = tc;
		}
		return ct;
	}

	/**
	 * Returns the token type at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setType} mutation if already materialized).
	 */
	int typeAtFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK].getType();
		}
		return typeAtPacked(index);
	}

	private int typeAtPacked(int index) {
		Token existing = getExistingObject(index);
		if (existing != null) {
			return existing.getType();
		}
		int c = index >>> CHUNK_SHIFT;
		int pIdx = chunkPackedBase[c] + (packedDeltaChunks[c][index & CHUNK_MASK] & 0xFF);
		return ((int) ((packedMetaA[pIdx >>> PACKED_SHIFT][pIdx & PACKED_MASK] >>> 16) & 0xFFFFL)) - 1;
	}

	/**
	 * Returns the token channel at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setChannel} mutation if already materialized).
	 */
	int channelAtFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK].getChannel();
		}
		return channelAtPacked(index);
	}

	private int channelAtPacked(int index) {
		Token existing = getExistingObject(index);
		if (existing != null) {
			return existing.getChannel();
		}
		int c = index >>> CHUNK_SHIFT;
		int pIdx = chunkPackedBase[c] + (packedDeltaChunks[c][index & CHUNK_MASK] & 0xFF);
		return (int) (packedMetaA[pIdx >>> PACKED_SHIFT][pIdx & PACKED_MASK] & 0xFFFFL);
	}

	/** Unchecked chunk array lookup for object-mode sequential scans inside {@link CommonTokenStream}. */
	Token[] chunkAt(int chunkIndex) {
		return chunks[chunkIndex];
	}

	/**
	 * Chunk-hoisted scan in packed SoA mode returning the first index in
	 * {@code [j, sz)} matching {@code targetChannel} or {@link Token#EOF}, or
	 * {@code -1} if none exists in range. Handles object-only, pure-packed, and
	 * mixed chunks while always checking materialized slots before packed deltas.
	 */
	int scanPackedOnChannel(int j, int sz, int targetChannel) {
		final Token[][] dir = chunks;
		final int dirLen = dir != null ? dir.length : 0;
		final byte[][] deltaDir = packedDeltaChunks;
		final int deltaLen = deltaDir != null ? deltaDir.length : 0;
		final int[] bases = chunkPackedBase;
		final long[][] metaA = packedMetaA;
		while (j < sz) {
			int c = j >>> CHUNK_SHIFT;
			int off = j & CHUNK_MASK;
			int chunkEnd = Math.min(sz - (c << CHUNK_SHIFT), CHUNK_SIZE);
			Token[] tokChunk = (c < dirLen) ? dir[c] : null;
			byte[] deltaChunk = (c < deltaLen) ? deltaDir[c] : null;
			int hit;
			if (deltaChunk == null) {
				hit = scanObjectChunkIndex(tokChunk, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			else if (tokChunk == null) {
				hit = scanPurePackedChunkIndex(deltaChunk, bases[c], metaA, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			else {
				hit = scanMixedPackedChunkIndex(tokChunk, deltaChunk, bases[c], metaA, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			if (hit >= 0) {
				return hit;
			}
			j = (c + 1) << CHUNK_SHIFT;
		}
		return -1;
	}

	private static int scanObjectChunkIndex(Token[] tokChunk, int baseIdx, int off, int end, int targetChannel) {
		while (off < end) {
			Token t = tokChunk[off];
			if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
				return baseIdx | off;
			}
			off++;
		}
		return -1;
	}

	private static int scanPurePackedChunkIndex(byte[] deltaChunk, int packedBase, long[][] metaA,
												int baseIdx, int off, int end, int targetChannel)
	{
		long hit = scanPurePackedChunkIndexAndType(deltaChunk, packedBase, metaA, baseIdx, off, end, targetChannel);
		return hit >= 0L ? (int) (hit >>> 32) : -1;
	}

	private static int scanMixedPackedChunkIndex(Token[] tokChunk, byte[] deltaChunk, int packedBase, long[][] metaA,
												 int baseIdx, int off, int end, int targetChannel)
	{
		int curPageIdx = -1;
		long[] pageA = null;
		while (off < end) {
			Token t = tokChunk[off];
			if (t != null) {
				if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
					return baseIdx | off;
				}
			}
			else {
				int pIdx = packedBase + (deltaChunk[off] & 0xFF);
				int pageIdx = pIdx >>> PACKED_SHIFT;
				if (pageIdx != curPageIdx) {
					curPageIdx = pageIdx;
					pageA = metaA[pageIdx];
				}
				long mA = pageA[pIdx & PACKED_MASK];
				if (((int) (mA & 0xFFFFL)) == targetChannel || ((mA >>> 16) & 0xFFFFL) == 0L) {
					return baseIdx | off;
				}
			}
			off++;
		}
		return -1;
	}

	/**
	 * Non-allocating packed lookahead scan returning
	 * {@code (((long) idx) << 32) | (type & 0xFFFFFFFFL)} ({@code >= 0L}) for
	 * the first slot in {@code [j, sz)} matching {@code targetChannel} or
	 * {@link Token#EOF}, {@code -1L} if none exists in range, or {@code -2L} if
	 * the matching slot holds a non-{@link CommonToken} or index-mismatched
	 * materialized token requiring caller fallback.
	 */
	long scanPackedOnChannelIndexAndType(int j, int sz, int targetChannel) {
		final Token[][] dir = chunks;
		final int dirLen = dir != null ? dir.length : 0;
		final byte[][] deltaDir = packedDeltaChunks;
		final int deltaLen = deltaDir != null ? deltaDir.length : 0;
		final int[] bases = chunkPackedBase;
		final long[][] metaA = packedMetaA;
		while (j < sz) {
			int c = j >>> CHUNK_SHIFT;
			int off = j & CHUNK_MASK;
			int chunkEnd = Math.min(sz - (c << CHUNK_SHIFT), CHUNK_SIZE);
			Token[] tokChunk = (c < dirLen) ? dir[c] : null;
			byte[] deltaChunk = (c < deltaLen) ? deltaDir[c] : null;
			long hit;
			if (deltaChunk == null) {
				hit = scanObjectChunkIndexAndType(tokChunk, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			else if (tokChunk == null) {
				hit = scanPurePackedChunkIndexAndType(deltaChunk, bases[c], metaA, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			else {
				hit = scanMixedPackedChunkIndexAndType(tokChunk, deltaChunk, bases[c], metaA, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
			}
			if (hit != -1L) {
				return hit;
			}
			j = (c + 1) << CHUNK_SHIFT;
		}
		return -1L;
	}

	static long packMaterializedToken(Token t, int idx) {
		if (t != null && t.getClass() == CommonToken.class && ((CommonToken) t).index == idx) {
			return (((long) idx) << 32) | (((CommonToken) t).type & 0xFFFFFFFFL);
		}
		return -2L;
	}

	private static long scanObjectChunkIndexAndType(Token[] tokChunk, int baseIdx, int off, int end, int targetChannel) {
		while (off < end) {
			Token t = tokChunk[off];
			if (t == null) {
				return -2L;
			}
			if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
				return packMaterializedToken(t, baseIdx | off);
			}
			off++;
		}
		return -1L;
	}

	private static long scanPurePackedChunkIndexAndType(byte[] deltaChunk, int packedBase, long[][] metaA,
														int baseIdx, int off, int end, int targetChannel)
	{
		int curPageIdx = -1;
		long[] pageA = null;
		while (off < end) {
			int pIdx = packedBase + (deltaChunk[off] & 0xFF);
			int pageIdx = pIdx >>> PACKED_SHIFT;
			if (pageIdx != curPageIdx) {
				curPageIdx = pageIdx;
				pageA = metaA[pageIdx];
			}
			long mA = pageA[pIdx & PACKED_MASK];
			int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
			if (((int) (mA & 0xFFFFL)) == targetChannel || type == Token.EOF) {
				return (((long) (baseIdx | off)) << 32) | (type & 0xFFFFFFFFL);
			}
			off++;
		}
		return -1L;
	}

	private static long scanMixedPackedChunkIndexAndType(Token[] tokChunk, byte[] deltaChunk, int packedBase, long[][] metaA,
														 int baseIdx, int off, int end, int targetChannel)
	{
		int curPageIdx = -1;
		long[] pageA = null;
		while (off < end) {
			Token t = tokChunk[off];
			if (t != null) {
				if (t.getChannel() == targetChannel || t.getType() == Token.EOF) {
					return packMaterializedToken(t, baseIdx | off);
				}
			}
			else {
				int pIdx = packedBase + (deltaChunk[off] & 0xFF);
				int pageIdx = pIdx >>> PACKED_SHIFT;
				if (pageIdx != curPageIdx) {
					curPageIdx = pageIdx;
					pageA = metaA[pageIdx];
				}
				long mA = pageA[pIdx & PACKED_MASK];
				int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
				if (((int) (mA & 0xFFFFL)) == targetChannel || type == Token.EOF) {
					return (((long) (baseIdx | off)) << 32) | (type & 0xFFFFFFFFL);
				}
			}
			off++;
		}
		return -1L;
	}

	private void resetPackedState() {
		packedMode = false;
		packedSource = null;
		packedDeltaChunks = null;
		chunkPackedBase = null;
		curDeltaChunk = null;
		curChunkPackedBase = 0;
		packedMetaA = null;
		packedMetaB = null;
		curPackedA = null;
		curPackedB = null;
		packedSize = 0;
	}

	/** Materializes all packed tokens and switches back to object mode prior to mid-list structural edits. */
	private void demoteToObjectMode() {
		if (size == 0) {
			resetPackedState();
			return;
		}
		int tailIndex = (size - 1) >>> CHUNK_SHIFT;
		for (int c = 0; c <= tailIndex; c++) {
			int baseIdx = c << CHUNK_SHIFT;
			int end = Math.min(size - baseIdx, CHUNK_SIZE);
			Token[] tc = ensureTokenChunk(c);
			for (int off = 0; off < end; off++) {
				if (tc[off] == null) {
					materializeAt(baseIdx | off);
				}
			}
		}
		curChunkIndex = tailIndex;
		curChunk = chunks[tailIndex];
		curOffset = ((size - 1) & CHUNK_MASK) + 1;
		resetPackedState();
	}

	@Override
	public int size() {
		return size;
	}

	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	@Override
	public Token get(int index) {
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		return getFast(index);
	}

	@Override
	public Token set(int index, Token element) {
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		int c = index >>> CHUNK_SHIFT;
		int slot = index & CHUNK_MASK;
		if (!packedMode) {
			Token[] chunk = chunks[c];
			Token old = chunk[slot];
			chunk[slot] = element;
			return old;
		}
		if (element == null) {
			demoteToObjectMode();
			Token[] chunk = chunks[c];
			Token old = chunk[slot];
			chunk[slot] = null;
			return old;
		}
		Token old = getPackedFast(index);
		chunks[c][slot] = element;
		return old;
	}

	@Override
	public boolean add(Token element) {
		if (element == null && packedMode) {
			demoteToObjectMode();
		}
		appendFast(element);
		return true;
	}

	@Override
	public void add(int index, Token element) {
		if (index < 0 || index > size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		if (index == size) {
			if (element == null && packedMode) {
				demoteToObjectMode();
			}
			appendFast(element);
			return;
		}
		if (packedMode) {
			demoteToObjectMode();
		}
		// Append dummy slot at end (which bumps modCount), then shift right from index..size-2
		appendFast(null);
		shiftRightAcrossChunks(index, size - 1);
		chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK] = element;
	}

	private void shiftRightAcrossChunks(int firstIndex, int dstLastIndex) {
		int firstChunkIdx = firstIndex >>> CHUNK_SHIFT;
		int firstOff = firstIndex & CHUNK_MASK;
		int dstChunkIdx = dstLastIndex >>> CHUNK_SHIFT;
		int dstOff = dstLastIndex & CHUNK_MASK;
		if (firstChunkIdx == dstChunkIdx) {
			Token[] chunk = chunks[firstChunkIdx];
			System.arraycopy(chunk, firstOff, chunk, firstOff + 1, dstOff - firstOff);
			return;
		}
		Token[] tail = chunks[dstChunkIdx];
		if (dstOff > 0) {
			System.arraycopy(tail, 0, tail, 1, dstOff);
		}
		tail[0] = chunks[dstChunkIdx - 1][CHUNK_SIZE - 1];
		for (int c = dstChunkIdx - 1; c > firstChunkIdx; c--) {
			Token[] cur = chunks[c];
			System.arraycopy(cur, 0, cur, 1, CHUNK_SIZE - 1);
			cur[0] = chunks[c - 1][CHUNK_SIZE - 1];
		}
		Token[] first = chunks[firstChunkIdx];
		int firstLen = CHUNK_SIZE - 1 - firstOff;
		if (firstLen > 0) {
			System.arraycopy(first, firstOff, first, firstOff + 1, firstLen);
		}
	}

	@Override
	public Token remove(int index) {
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		if (packedMode) {
			demoteToObjectMode();
		}
		modCount++;
		Token old = chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
		int last = size - 1;
		shiftLeftAcrossChunks(index, last);
		chunks[last >>> CHUNK_SHIFT][last & CHUNK_MASK] = null;
		size = last;
		if (size == 0) {
			curChunkIndex = 0;
			curChunk = chunks[0];
			curOffset = 0;
		}
		else {
			int tailIndex = (size - 1) >>> CHUNK_SHIFT;
			curChunkIndex = tailIndex;
			curChunk = chunks[tailIndex];
			curOffset = ((size - 1) & CHUNK_MASK) + 1;
		}
		return old;
	}

	private void shiftLeftAcrossChunks(int firstIndex, int lastIndex) {
		int firstChunkIdx = firstIndex >>> CHUNK_SHIFT;
		int firstOff = firstIndex & CHUNK_MASK;
		int lastChunkIdx = lastIndex >>> CHUNK_SHIFT;
		int lastOff = lastIndex & CHUNK_MASK;
		if (firstChunkIdx == lastChunkIdx) {
			int len = lastOff - firstOff;
			if (len > 0) {
				Token[] chunk = chunks[firstChunkIdx];
				System.arraycopy(chunk, firstOff + 1, chunk, firstOff, len);
			}
			return;
		}
		Token[] first = chunks[firstChunkIdx];
		int firstLen = CHUNK_SIZE - 1 - firstOff;
		if (firstLen > 0) {
			System.arraycopy(first, firstOff + 1, first, firstOff, firstLen);
		}
		first[CHUNK_SIZE - 1] = chunks[firstChunkIdx + 1][0];
		for (int c = firstChunkIdx + 1; c < lastChunkIdx; c++) {
			Token[] cur = chunks[c];
			System.arraycopy(cur, 1, cur, 0, CHUNK_SIZE - 1);
			cur[CHUNK_SIZE - 1] = chunks[c + 1][0];
		}
		if (lastOff > 0) {
			Token[] tail = chunks[lastChunkIdx];
			System.arraycopy(tail, 1, tail, 0, lastOff);
		}
	}

	@Override
	public void clear() {
		modCount++;
		if (packedMode) {
			resetPackedState();
			chunks = null;
			curChunk = null;
			curChunkIndex = 0;
			curOffset = CHUNK_SIZE;
			size = 0;
			return;
		}
		if (chunks == null) {
			size = 0;
			return;
		}
		if (chunks.length > INITIAL_CHUNK_DIR) {
			chunks = null;
			curChunk = null;
			curChunkIndex = 0;
			curOffset = CHUNK_SIZE;
			size = 0;
			return;
		}
		if (size > 0) {
			int firstClear = Math.min(size, CHUNK_SIZE);
			Arrays.fill(chunks[0], 0, firstClear, null);
			int usedChunks = (size + CHUNK_SIZE - 1) >>> CHUNK_SHIFT;
			if (usedChunks > 1) {
				Arrays.fill(chunks, 1, usedChunks, null);
			}
		}
		size = 0;
		curChunkIndex = 0;
		curChunk = chunks[0];
		curOffset = 0;
	}
}
