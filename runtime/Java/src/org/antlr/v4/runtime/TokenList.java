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
 *       implementations): stores {@link Token} references in fixed 256-slot
 *       {@code Token[]} chunks (1 KB per chunk on 64-bit CompressedOops),
 *       eliminating {@link java.util.ArrayList} resize copies.</li>
 *   <li><b>Packed Struct-of-Arrays (SoA) mode</b> ({@code flap}-inspired token
 *       deforestation for standard {@link Lexer} + {@link CommonTokenFactory#DEFAULT}
 *       pipelines): stores each token as 16 bytes across chunked
 *       {@code long[256]} {@code metaA}/{@code metaB} pages ({@code startIndex},
 *       {@code type}, {@code channel}, {@code stopIndex}, {@code line},
 *       {@code charPositionInLine}). {@link #typeAtFast} and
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

	/** Sentinel stored in bits 31..16 of {@code metaA} when the slot holds a pre-materialized {@link Token}. */
	private static final int PACKED_OBJECT_TYPE_CODE = 0xFFFF;
	private static final long PACKED_OBJECT_SENTINEL = ((long) PACKED_OBJECT_TYPE_CODE) << 16;

	private Token[][] chunks;
	private Token[] curChunk;
	private int curChunkIndex;
	private int curOffset = CHUNK_SIZE;
	int size;

	// Dual-mode SoA fields (null / false in object mode -> zero allocation cost).
	boolean packedMode;
	private Tuple2<? extends TokenSource, CharStream> packedSource;
	private long[][] metaAChunks;
	private long[][] metaBChunks;
	private long[] curMetaA;
	private long[] curMetaB;

	TokenList() {
	}

	/**
	 * Monomorphic object-mode append fast path for {@link BufferedTokenStream} /
	 * {@link CommonTokenStream}. Never copies prior token arrays.
	 */
	void appendFast(Token t) {
		if (packedMode) {
			appendObjectInPackedMode(t);
			return;
		}
		modCount++;
		int off = curOffset;
		Token[] chunk = curChunk;
		if (off == CHUNK_SIZE) {
			chunk = advanceObjectChunk();
			off = 0;
		}
		chunk[off] = t;
		curOffset = off + 1;
		size++;
	}

	/**
	 * Zero-object packed append for standard {@link Lexer} +
	 * {@link CommonTokenFactory#DEFAULT} pipelines. Falls back transparently to
	 * eager {@link CommonToken} storage for overflow coordinates or custom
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
		if (!packedMode) {
			promoteToPackedMode(sourcePair);
		}
		modCount++;
		int off = curOffset;
		long[] mA = curMetaA;
		if (off == CHUNK_SIZE) {
			advancePackedChunk();
			mA = curMetaA;
			off = 0;
		}
		if (textOverride == null
			&& sourcePair == packedSource
			&& type >= -1 && type <= 65533
			&& (channel & ~0xFFFF) == 0
			&& (line & ~0xFFFFF) == 0
			&& (charPos & ~0xFFF) == 0) {
			mA[off] = (((long) start) << 32) | (((long) (type + 1)) << 16) | (channel & 0xFFFFL);
			curMetaB[off] = (((long) stop) << 32) | (((long) line) << 12) | (charPos & 0xFFFL);
		}
		else {
			mA[off] = PACKED_OBJECT_SENTINEL;
			curMetaB[off] = 0L;
			CommonToken ct = new CommonToken(sourcePair, type, channel, start, stop, line, charPos);
			ct.index = size;
			if (textOverride != null) {
				ct.text = textOverride;
			}
			ensureTokenChunk(curChunkIndex)[off] = ct;
		}
		curOffset = off + 1;
		size++;
	}

	private void promoteToPackedMode(Tuple2<? extends TokenSource, CharStream> sourcePair) {
		packedMode = true;
		packedSource = sourcePair;
		if (size == 0) {
			return;
		}
		int dirLen = Math.max(INITIAL_CHUNK_DIR, chunks.length);
		metaAChunks = new long[dirLen][];
		metaBChunks = new long[dirLen][];
		if (curOffset < CHUNK_SIZE) {
			long[] curA = new long[CHUNK_SIZE];
			long[] curB = new long[CHUNK_SIZE];
			Arrays.fill(curA, 0, curOffset, PACKED_OBJECT_SENTINEL);
			metaAChunks[curChunkIndex] = curA;
			metaBChunks[curChunkIndex] = curB;
			curMetaA = curA;
			curMetaB = curB;
		}
	}

	private void appendObjectInPackedMode(Token t) {
		modCount++;
		int off = curOffset;
		if (off == CHUNK_SIZE) {
			advancePackedChunk();
			off = 0;
		}
		if (curMetaA != null) {
			curMetaA[off] = PACKED_OBJECT_SENTINEL;
			curMetaB[off] = 0L;
		}
		ensureTokenChunk(curChunkIndex)[off] = t;
		curOffset = off + 1;
		size++;
	}

	private Token[] advanceObjectChunk() {
		if (chunks == null) {
			chunks = new Token[INITIAL_CHUNK_DIR][];
			Token[] first = new Token[CHUNK_SIZE];
			chunks[0] = first;
			curChunk = first;
			curChunkIndex = 0;
			curOffset = 0;
			return first;
		}
		int nextIdx = curChunkIndex + 1;
		if (nextIdx >= chunks.length) {
			chunks = Arrays.copyOf(chunks, chunks.length * 2);
		}
		Token[] next = chunks[nextIdx];
		if (next == null) {
			next = new Token[CHUNK_SIZE];
			chunks[nextIdx] = next;
		}
		curChunk = next;
		curChunkIndex = nextIdx;
		curOffset = 0;
		return next;
	}

	private void advancePackedChunk() {
		if (metaAChunks == null) {
			metaAChunks = new long[INITIAL_CHUNK_DIR][];
			metaBChunks = new long[INITIAL_CHUNK_DIR][];
			long[] firstA = new long[CHUNK_SIZE];
			long[] firstB = new long[CHUNK_SIZE];
			metaAChunks[0] = firstA;
			metaBChunks[0] = firstB;
			curMetaA = firstA;
			curMetaB = firstB;
			curChunkIndex = 0;
			curOffset = 0;
			return;
		}
		int nextIdx = curChunkIndex + 1;
		if (nextIdx >= metaAChunks.length) {
			int newLen = metaAChunks.length * 2;
			metaAChunks = Arrays.copyOf(metaAChunks, newLen);
			metaBChunks = Arrays.copyOf(metaBChunks, newLen);
		}
		long[] nextA = metaAChunks[nextIdx];
		long[] nextB = metaBChunks[nextIdx];
		if (nextA == null) {
			nextA = new long[CHUNK_SIZE];
			nextB = new long[CHUNK_SIZE];
			metaAChunks[nextIdx] = nextA;
			metaBChunks[nextIdx] = nextB;
		}
		curMetaA = nextA;
		curMetaB = nextB;
		curChunkIndex = nextIdx;
		curOffset = 0;
	}

	private Token[] ensureTokenChunk(int chunkIdx) {
		if (chunks == null) {
			int dirLen = Math.max(INITIAL_CHUNK_DIR, metaAChunks != null ? metaAChunks.length : INITIAL_CHUNK_DIR);
			chunks = new Token[dirLen][];
		}
		if (chunkIdx >= chunks.length) {
			int newLen = chunks.length;
			while (newLen <= chunkIdx) {
				newLen <<= 1;
			}
			chunks = Arrays.copyOf(chunks, newLen);
		}
		Token[] chunk = chunks[chunkIdx];
		if (chunk == null) {
			chunk = new Token[CHUNK_SIZE];
			chunks[chunkIdx] = chunk;
		}
		return chunk;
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
		int c = index >>> CHUNK_SHIFT;
		int off = index & CHUNK_MASK;
		Token[][] dir = chunks;
		if (dir != null && c < dir.length) {
			Token[] tc = dir[c];
			if (tc != null) {
				Token existing = tc[off];
				if (existing != null) {
					return existing;
				}
			}
		}
		return materializeAt(index, c, off);
	}

	private Token materializeAt(int index, int c, int off) {
		long mA = metaAChunks[c][off];
		long mB = metaBChunks[c][off];
		int start = (int) (mA >>> 32);
		int type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
		int channel = (int) (mA & 0xFFFFL);
		int stop = (int) (mB >>> 32);
		int line = (int) ((mB >>> 12) & 0xFFFFFL);
		int charPos = (int) (mB & 0xFFFL);
		CommonToken ct = new CommonToken(packedSource, type, channel, start, stop, line, charPos);
		ct.index = index;
		ensureTokenChunk(c)[off] = ct;
		return ct;
	}

	/**
	 * Returns the token type at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setType} mutation if already materialized).
	 */
	int typeAtFast(int index) {
		int c = index >>> CHUNK_SHIFT;
		int off = index & CHUNK_MASK;
		if (!packedMode) {
			return chunks[c][off].getType();
		}
		Token[][] dir = chunks;
		if (dir != null && c < dir.length) {
			Token[] tc = dir[c];
			if (tc != null && tc[off] != null) {
				return tc[off].getType();
			}
		}
		return ((int) ((metaAChunks[c][off] >>> 16) & 0xFFFFL)) - 1;
	}

	/**
	 * Returns the token channel at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setChannel} mutation if already materialized).
	 */
	int channelAtFast(int index) {
		int c = index >>> CHUNK_SHIFT;
		int off = index & CHUNK_MASK;
		if (!packedMode) {
			return chunks[c][off].getChannel();
		}
		Token[][] dir = chunks;
		if (dir != null && c < dir.length) {
			Token[] tc = dir[c];
			if (tc != null && tc[off] != null) {
				return tc[off].getChannel();
			}
		}
		return (int) (metaAChunks[c][off] & 0xFFFFL);
	}

	/** Unchecked chunk array lookup for object-mode sequential scans inside {@link CommonTokenStream}. */
	Token[] chunkAt(int chunkIndex) {
		return chunks[chunkIndex];
	}

	/** Materializes all packed tokens and switches back to object mode prior to mid-list structural edits. */
	private void demoteToObjectMode() {
		if (!packedMode) {
			return;
		}
		for (int i = 0; i < size; i++) {
			getPackedFast(i);
		}
		if (chunks == null) {
			chunks = new Token[INITIAL_CHUNK_DIR][];
			chunks[0] = new Token[CHUNK_SIZE];
		}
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
		packedMode = false;
		packedSource = null;
		metaAChunks = null;
		metaBChunks = null;
		curMetaA = null;
		curMetaB = null;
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
		Token old = getPackedFast(index);
		if (metaAChunks != null && c < metaAChunks.length && metaAChunks[c] != null) {
			metaAChunks[c][slot] = PACKED_OBJECT_SENTINEL;
			metaBChunks[c][slot] = 0L;
		}
		ensureTokenChunk(c)[slot] = element;
		return old;
	}

	@Override
	public boolean add(Token element) {
		appendFast(element);
		return true;
	}

	@Override
	public void add(int index, Token element) {
		if (index < 0 || index > size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		if (index == size) {
			appendFast(element);
			return;
		}
		if (packedMode) {
			demoteToObjectMode();
		}
		modCount++;
		// Append dummy slot at end, then shift right from index..size-2
		appendFast(null);
		for (int i = size - 1; i > index; i--) {
			chunks[i >>> CHUNK_SHIFT][i & CHUNK_MASK] =
				chunks[(i - 1) >>> CHUNK_SHIFT][(i - 1) & CHUNK_MASK];
		}
		chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK] = element;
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
		for (int i = index; i < last; i++) {
			chunks[i >>> CHUNK_SHIFT][i & CHUNK_MASK] =
				chunks[(i + 1) >>> CHUNK_SHIFT][(i + 1) & CHUNK_MASK];
		}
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

	@Override
	public void clear() {
		modCount++;
		if (packedMode) {
			packedMode = false;
			packedSource = null;
			metaAChunks = null;
			metaBChunks = null;
			curMetaA = null;
			curMetaB = null;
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
