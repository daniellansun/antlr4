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
 *       256-slot {@code long[256]} {@code packedMetaA}/{@code packedMetaB} pages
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
	static final int INITIAL_CHUNK_DIR = 4;

	static final int PACKED_SHIFT = 8;
	static final int PACKED_SIZE = 1 << PACKED_SHIFT; // 256
	static final int PACKED_MASK = PACKED_SIZE - 1;
	static final int MAX_REUSABLE_PACKED_DIR = 16;

	// Compact 1-long (8 B/token) layout when packedMetaB[page] == null (sign bit 63 == 0):
	//   bits 44..62 (19): start    [0..524287]
	//   bits 36..43 ( 8): len      [0..255]   (stop = start + len - 1)
	//   bits 26..35 (10): type + 1 [0..1023]  (type in [-1..1022])
	//   bits 24..25 ( 2): channel  [0..3]
	//   bits 10..23 (14): line     [0..16383]
	//   bits  0.. 9 (10): charPos  [0..1023]
	static final int COMPACT_START_SHIFT = 44;
	static final int COMPACT_LEN_SHIFT = 36;
	static final int COMPACT_TYPE_SHIFT = 26;
	static final int COMPACT_CHANNEL_SHIFT = 24;
	static final int COMPACT_LINE_SHIFT = 10;

	static final Token[] EMPTY_CHUNK = new Token[0];

	Token[][] chunks;
	Token[] curChunk = EMPTY_CHUNK;
	int curChunkIndex;
	int curOffset = CHUNK_SIZE;
	int size;

	// Dual-mode SoA fields (false / null / 0 in object mode -> zero allocation cost).
	static final int NO_PACKED_CHUNK = -1;
	boolean packedMode;
	Tuple2<? extends TokenSource, CharStream> packedSource;
	/**
	 * Per-chunk packed base index ({@code >= 0}), or {@value #NO_PACKED_CHUNK}
	 * for object-only chunks.
	 */
	int[] chunkPackedBase;
	/**
	 * Lazily allocated per-chunk delta map; {@code null} for pure-packed
	 * identity chunks ({@code pIdx == base + off}).
	 */
	byte[][] packedDeltaChunks;
	byte[] curDeltaChunk;
	int curChunkPackedBase = NO_PACKED_CHUNK;
	boolean curChunkIdentityPacked;
	long[][] packedMetaA;
	long[][] packedMetaB;
	long[] curPackedA;
	long[] curPackedB;
	int packedSize;
	LineIndex lineIndex;
	/** {@code 0} undecided, {@code 1} active line-free packed stream, {@code -1} eager-line stream ({@code EF3}). */
	byte lineFreeState;

	TokenList() {
	}

	long resolveLineAndCharPos(CharStream stream, int charIndex) {
		if (packedSource != null && stream != packedSource.getItem2()) {
			return LineIndex.build(stream).lineAndCharPos(charIndex);
		}
		LineIndex li = this.lineIndex;
		if (li == null) {
			li = LineIndex.build(stream);
			this.lineIndex = li;
		}
		return li.lineAndCharPos(charIndex);
	}

	long resolveLineAndCharPos(int charIndex) {
		return resolveLineAndCharPos(packedSource.getItem2(), charIndex);
	}

	/**
	 * Monomorphic append fast path shared by both object mode and packed mode
	 * whenever {@code curChunk} is ready and not full (255/256 tokens): zero
	 * {@code packedMode} branch and zero packed-metadata writes. Delegates
	 * 1/256 chunk boundary transitions and packed-identity demotion to
	 * {@link TokenListSupport#appendFastCold(TokenList, Token)}
	 * ({@code > 325 B FreqInlineSize}) so frontier loops stay compact in L1i.
	 *
	 * @param t token to append
	 */
	void appendFast(Token t) {
		int off = curOffset;
		Token[] chunk = curChunk;
		if (off < chunk.length) {
			chunk[off] = t;
			curOffset = off + 1;
			size++;
			modCount++;
			return;
		}
		TokenListSupport.appendFastCold(this, t);
	}

	void bumpModCount() {
		modCount++;
	}

	int modCountFast() {
		return modCount;
	}

	/**
	 * Zero-object packed append for standard {@link Lexer} +
	 * {@link CommonTokenFactory#DEFAULT} pipelines. Stores compact 8-byte
	 * records ({@code packedMetaB[page] == null}) by default and seamlessly
	 * promotes only overflowing pages to 16-byte wide records, or falls back to
	 * eager {@link CommonToken} storage for wide overflow or custom
	 * {@code textOverride}.
	 *
	 * @param sourcePair lexer/char-stream pair owning the token
	 * @param type token type ({@link Token#EOF} or grammar token type)
	 * @param channel token channel
	 * @param start inclusive start character index in the input stream
	 * @param stop inclusive stop character index in the input stream
	 * @param line 1-based line number of {@code start}
	 * @param charPos 0-based character position in line
	 * @param textOverride explicit override text, or {@code null} to derive lazily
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
			&& start >= 0
			&& type >= -1 && type <= 65533
			&& (channel & ~0xFFFF) == 0
			&& (line & ~0xFFFFF) == 0
			&& (charPos & ~0xFFF) == 0;
		if (!canPack) {
			appendUnpackable(sourcePair, type, channel, start, stop, line, charPos, textOverride);
			return;
		}
		int len = stop - start + 1;
		boolean compact = TokenListSupport.fitsCompact(start, len, type, channel, line, charPos);
		int off = curOffset;
		int pIdx = packedSize;
		int pOff = pIdx & PACKED_MASK;
		if (off < CHUNK_SIZE && curChunkIdentityPacked && pOff != 0 && curPackedB == null && compact) {
			modCount++;
			curPackedA[pOff] = TokenListSupport.packCompact(start, len, type, channel, line, charPos);
			packedSize = pIdx + 1;
			curOffset = off + 1;
			size++;
			return;
		}
		appendPackedBoundary(sourcePair, type, channel, start, stop, line, charPos, compact);
	}

	private void writeWidePackedSlot(int pIdx, int pOff, int start, int stop, int type, int channel, int line, int charPos) {
		if (curPackedB == null) {
			promoteCurrentPageToWide(pIdx >>> PACKED_SHIFT, pOff);
		}
		curPackedA[pOff] = (((long) start) << 32) | (((long) (type + 1)) << 16) | (channel & 0xFFFFL);
		curPackedB[pOff] = (((long) stop) << 32) | (((long) line) << 12) | (charPos & 0xFFFL);
	}

	/**
	 * Positions the tail on an identity-packed compact {@code long[256]} page
	 * for direct flat-lexer batch filling, or returns {@code null} without
	 * mutating state if the current tail is wide, mixed, or bound to a
	 * different token source. Callers query {@link #currentPackedOffset()} for
	 * the starting slot offset.
	 *
	 * @param sourcePair lexer/char-stream pair owning the incoming batch
	 * @return writable compact {@code long[256]} page, or {@code null} if ineligible
	 */
	long[] prepareCompactBatchPage(Tuple2<? extends TokenSource, CharStream> sourcePair) {
		return prepareBatchPageInternal(sourcePair, false);
	}

	/**
	 * Reserves the active packed page for flat batch scanning across both
	 * compact ({@code curPackedB == null}) and already-wide
	 * ({@code curPackedB != null}) identity-packed pages; callers MUST finish
	 * with {@link #commitBatchPage(int, int)} after reading any trailing compact
	 * record.
	 */
	long[] prepareBatchPage(Tuple2<? extends TokenSource, CharStream> sourcePair) {
		return prepareBatchPageInternal(sourcePair, true);
	}

	private long[] prepareBatchPageInternal(Tuple2<? extends TokenSource, CharStream> sourcePair, boolean allowWide) {
		if (packedMode && packedSource != sourcePair) {
			return null;
		}
		int off = curOffset;
		if (off != 0 && off != CHUNK_SIZE && !curChunkIdentityPacked) {
			return null;
		}
		int pIdx = packedSize;
		int pOff = pIdx & PACKED_MASK;
		if (!allowWide && pOff != 0 && curPackedB != null) {
			return null;
		}
		if (!packedMode) {
			packedMode = true;
			packedSource = sourcePair;
		}
		if (off == CHUNK_SIZE) {
			int nextIdx = (size == 0) ? 0 : curChunkIndex + 1;
			curChunkIndex = nextIdx;
			curChunk = EMPTY_CHUNK;
			curDeltaChunk = null;
			curOffset = 0;
			setChunkPackedBase(nextIdx, pIdx);
			curChunkPackedBase = pIdx;
			curChunkIdentityPacked = true;
		}
		else if (off == 0) {
			curChunk = EMPTY_CHUNK;
			curDeltaChunk = null;
			setChunkPackedBase(curChunkIndex, pIdx);
			curChunkPackedBase = pIdx;
			curChunkIdentityPacked = true;
		}
		return (pOff == 0) ? advancePackedPage(pIdx >>> PACKED_SHIFT, false) : curPackedA;
	}

	int currentPackedOffset() {
		return packedSize & PACKED_MASK;
	}

	boolean isCurrentPageWide() {
		return (packedSize & PACKED_MASK) != 0 && curPackedB != null;
	}

	int compactBatchLimit(int pOff, int remaining) {
		int room = Math.min(remaining, Math.min(PACKED_SIZE - pOff, CHUNK_SIZE - curOffset));
		return pOff + room;
	}

	void commitCompactBatchPage(int written) {
		if (written > 0) {
			packedSize += written;
			curOffset += written;
			size += written;
			modCount += written;
		}
	}

	void commitBatchPage(int pOff, int written) {
		if (written > 0) {
			if (curPackedB != null) {
				TokenListSupport.expandCompactRangeToWide(curPackedA, curPackedB, pOff, written);
			}
			packedSize += written;
			curOffset += written;
			size += written;
			modCount += written;
		}
	}

	boolean tryAppendCompactOverflowToken(Tuple2<? extends TokenSource, CharStream> sourcePair,
										  long typeAndChannel,
										  long startAndStop,
										  long lineAndCharPos)
	{
		return TokenListSupport.tryAppendCompactOverflowToken(
			this, sourcePair, typeAndChannel, startAndStop, lineAndCharPos);
	}

	void ensurePackedDirCapacity(int minDirs) {
		TokenListSupport.ensurePackedDirCapacity(this, minDirs);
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

	void appendPackedLineFree(Tuple2<? extends TokenSource, CharStream> sourcePair,
							  int type,
							  int channel,
							  int start,
							  int stop)
	{
		boolean canPack = (!packedMode || sourcePair == packedSource)
			&& start >= 0
			&& type >= -1 && type <= 65533
			&& (channel & ~0xFFFF) == 0;
		if (!canPack) {
			long lc = resolveLineAndCharPos(sourcePair.getItem2(), Math.max(0, start));
			appendUnpackable(sourcePair, type, channel, start, stop, (int) (lc >>> 32), (int) lc, null);
			return;
		}
		int len = stop - start + 1;
		boolean compact = (start >>> 27) == 0 && (len >>> 24) == 0 && type <= 1022 && (channel & ~3) == 0;
		int off = curOffset;
		int pIdx = packedSize;
		int pOff = pIdx & PACKED_MASK;
		if (off < CHUNK_SIZE && curChunkIdentityPacked && pOff != 0 && curPackedB == null && compact) {
			modCount++;
			curPackedA[pOff] = TokenListSupport.packCompactLineFree(start, len, type, channel);
			packedSize = pIdx + 1;
			curOffset = off + 1;
			size++;
			return;
		}
		int slotOff = preparePackedSlot(sourcePair, compact);
		int curPIdx = packedSize;
		int curPOff = curPIdx & PACKED_MASK;
		if (curPackedB == null && compact) {
			curPackedA[curPOff] = TokenListSupport.packCompactLineFree(start, len, type, channel);
		}
		else {
			if (curPackedB == null) {
				promoteCurrentPageToWide(curPIdx >>> PACKED_SHIFT, curPOff);
			}
			curPackedA[curPOff] = Long.MIN_VALUE | (((long) start) << 32)
				| (((long) (type + 1)) << 16) | (channel & 0xFFFFL);
			curPackedB[curPOff] = ((long) stop) << 32;
		}
		packedSize = curPIdx + 1;
		curOffset = slotOff + 1;
		size++;
	}

	private int preparePackedSlot(Tuple2<? extends TokenSource, CharStream> sourcePair, boolean compact) {
		if (!packedMode) {
			packedMode = true;
			packedSource = sourcePair;
		}
		modCount++;
		int off = curOffset;
		int pIdx = packedSize;
		if (off == CHUNK_SIZE) {
			int nextIdx = (size == 0) ? 0 : curChunkIndex + 1;
			curChunkIndex = nextIdx;
			curChunk = EMPTY_CHUNK;
			curDeltaChunk = null;
			off = 0;
			setChunkPackedBase(nextIdx, pIdx);
			curChunkPackedBase = pIdx;
			curChunkIdentityPacked = true;
		}
		else if (off == 0) {
			curChunk = EMPTY_CHUNK;
			curDeltaChunk = null;
			setChunkPackedBase(curChunkIndex, pIdx);
			curChunkPackedBase = pIdx;
			curChunkIdentityPacked = true;
		}
		else if (!curChunkIdentityPacked) {
			byte[] deltaChunk = curDeltaChunk;
			if (deltaChunk == null) {
				setChunkPackedBase(curChunkIndex, pIdx);
				curChunkPackedBase = pIdx;
				deltaChunk = allocateDeltaChunk(curChunkIndex);
				curDeltaChunk = deltaChunk;
			}
			deltaChunk[off] = (byte) (pIdx - curChunkPackedBase);
		}
		int pOff = pIdx & PACKED_MASK;
		int pageIdx = pIdx >>> PACKED_SHIFT;
		if (pOff == 0) {
			advancePackedPage(pageIdx, !compact);
		}
		else if (curPackedB == null && !compact) {
			promoteCurrentPageToWide(pageIdx, pOff);
		}
		return off;
	}

	private void appendPackedBoundary(Tuple2<? extends TokenSource, CharStream> sourcePair,
									  int type, int channel, int start, int stop,
									  int line, int charPos, boolean compact) {
		int off = preparePackedSlot(sourcePair, compact);
		int pIdx = packedSize;
		int pOff = pIdx & PACKED_MASK;
		if (curPackedB == null && compact) {
			curPackedA[pOff] = TokenListSupport.packCompact(start, stop - start + 1, type, channel, line, charPos);
		}
		else {
			writeWidePackedSlot(pIdx, pOff, start, stop, type, channel, line, charPos);
		}
		packedSize = pIdx + 1;
		curOffset = off + 1;
		size++;
	}

	private void promoteCurrentPageToWide(int pageIdx, int filledCount) {
		long[] pageB = TokenListSupport.promoteCompactPageToWide(curPackedA, filledCount);
		packedMetaB[pageIdx] = pageB;
		curPackedB = pageB;
	}

	private void setChunkPackedBase(int chunkIdx, int basePackedIdx) {
		int[] bases = chunkPackedBase;
		if (bases == null) {
			int dirLen = TokenListSupport.nextDirLen(Math.max(INITIAL_CHUNK_DIR, chunks != null ? chunks.length : INITIAL_CHUNK_DIR), chunkIdx);
			bases = new int[dirLen];
			Arrays.fill(bases, NO_PACKED_CHUNK);
			chunkPackedBase = bases;
		}
		else if (chunkIdx >= bases.length) {
			int oldLen = bases.length;
			bases = Arrays.copyOf(bases, TokenListSupport.nextDirLen(oldLen, chunkIdx));
			Arrays.fill(bases, oldLen, bases.length, NO_PACKED_CHUNK);
			chunkPackedBase = bases;
		}
		bases[chunkIdx] = basePackedIdx;
	}

	private byte[] allocateDeltaChunk(int chunkIdx) {
		byte[][] dir = packedDeltaChunks;
		if (dir == null) {
			dir = new byte[TokenListSupport.nextDirLen(Math.max(INITIAL_CHUNK_DIR, chunkPackedBase != null ? chunkPackedBase.length : INITIAL_CHUNK_DIR), chunkIdx)][];
			packedDeltaChunks = dir;
		}
		else if (chunkIdx >= dir.length) {
			dir = Arrays.copyOf(dir, TokenListSupport.nextDirLen(dir.length, chunkIdx));
			packedDeltaChunks = dir;
		}
		byte[] delta = new byte[CHUNK_SIZE];
		dir[chunkIdx] = delta;
		return delta;
	}

	private long[] advancePackedPage(int pageIdx, boolean wide) {
		if (packedMetaA == null) {
			packedMetaA = new long[INITIAL_CHUNK_DIR][];
			packedMetaB = new long[INITIAL_CHUNK_DIR][];
		}
		else if (pageIdx >= packedMetaA.length) {
			int newLen = TokenListSupport.nextDirLen(packedMetaA.length, pageIdx);
			packedMetaA = Arrays.copyOf(packedMetaA, newLen);
			packedMetaB = Arrays.copyOf(packedMetaB, newLen);
		}
		long[] pageA = packedMetaA[pageIdx];
		long[] pageB;
		if (pageA == null) {
			pageA = new long[PACKED_SIZE];
			packedMetaA[pageIdx] = pageA;
			pageB = wide ? new long[PACKED_SIZE] : null;
			packedMetaB[pageIdx] = pageB;
		}
		else {
			pageB = packedMetaB[pageIdx];
			if (wide && pageB == null) {
				pageB = new long[PACKED_SIZE];
				packedMetaB[pageIdx] = pageB;
			}
			else if (!wide && pageB != null) {
				pageB = null;
				packedMetaB[pageIdx] = null;
			}
		}
		curPackedA = pageA;
		curPackedB = pageB;
		return pageA;
	}

	Token[] ensureTokenChunk(int chunkIdx) {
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
			int initLen = Math.max(INITIAL_CHUNK_DIR, chunkPackedBase != null ? chunkPackedBase.length : INITIAL_CHUNK_DIR);
			dir = new Token[TokenListSupport.nextDirLen(initLen, chunkIdx)][];
		}
		else {
			dir = Arrays.copyOf(dir, TokenListSupport.nextDirLen(dir.length, chunkIdx));
		}
		chunks = dir;
		return dir;
	}

	/**
	 * Returns the already-materialized {@link Token} at {@code index}, or
	 * {@code null} if the slot is still stored in packed SoA form. Never
	 * allocates. Split into a 16-byte wrapper plus 28-byte static helper so
	 * both stay within HotSpot C2's 35-byte {@code MaxInlineSize}.
	 *
	 * @param index token index in {@code [0, size)}
	 * @return already-materialized {@link Token}, or {@code null} if still packed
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

	/**
	 * Visible for same-package tests verifying per-chunk packed-metadata presence.
	 *
	 * @param chunkIndex 256-slot chunk index
	 * @return {@code true} if {@code chunkIndex} has packed metadata
	 */
	boolean hasPackedChunkMetadata(int chunkIndex) {
		return chunkPackedBase != null
			&& chunkIndex >= 0
			&& chunkIndex < chunkPackedBase.length
			&& chunkPackedBase[chunkIndex] >= 0;
	}

	/**
	 * Visible for same-package tests verifying zero {@code byte[256]} delta
	 * allocation on pure-packed identity chunks.
	 *
	 * @param chunkIndex 256-slot chunk index
	 * @return {@code true} if {@code chunkIndex} has an allocated delta map
	 */
	boolean hasDeltaChunk(int chunkIndex) {
		return packedDeltaChunks != null
			&& chunkIndex >= 0
			&& chunkIndex < packedDeltaChunks.length
			&& packedDeltaChunks[chunkIndex] != null;
	}

	/**
	 * Visible for same-package tests verifying 8-byte compact versus 16-byte
	 * wide packed pages.
	 *
	 * @param pageIndex 256-slot packed page index
	 * @return {@code true} if {@code pageIndex} uses compact 8-byte records
	 */
	boolean isCompactPackedPage(int pageIndex) {
		return packedMetaA != null
			&& pageIndex >= 0
			&& pageIndex < packedMetaA.length
			&& packedMetaA[pageIndex] != null
			&& packedMetaB[pageIndex] == null;
	}

	int packedIndexOf(int c, int off) {
		byte[][] deltas = packedDeltaChunks;
		byte[] delta = (deltas != null && c < deltas.length) ? deltas[c] : null;
		return chunkPackedBase[c] + (delta == null ? off : (delta[off] & 0xFF));
	}

	/**
	 * Unchecked random access for object-mode stream hot paths where the caller
	 * has already verified {@code !packedMode && 0 <= index < size}.
	 *
	 * @param index token index in {@code [0, size)}
	 * @return token at {@code index}
	 */
	Token getObjectFast(int index) {
		return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
	}

	/**
	 * Unchecked random access for stream hot paths where {@code 0 <= index < size}
	 * has already been established. Lazily materializes and caches a
	 * {@link CommonToken} in packed SoA mode.
	 *
	 * @param index token index in {@code [0, size)}
	 * @return token at {@code index}
	 */
	Token getFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
		}
		return getPackedFast(index);
	}

	Token getPackedFast(int index) {
		Token existing = getExistingObject(index);
		return existing != null ? existing : materializeAt(index);
	}

	Token materializeAt(int index) {
		int c = index >>> CHUNK_SHIFT;
		int off = index & CHUNK_MASK;
		int pIdx = packedIndexOf(c, off);
		int page = pIdx >>> PACKED_SHIFT;
		int pOff = pIdx & PACKED_MASK;
		long mA = packedMetaA[page][pOff];
		long[] pageB = packedMetaB[page];
		CommonToken ct = pageB == null
			? TokenListSupport.unpackCompactToken(this, mA, index)
			: TokenListSupport.unpackWideToken(this, mA, pageB[pOff], index);
		Token[] tc = ensureTokenChunk(c);
		tc[off] = ct;
		if (c == curChunkIndex && curChunk == EMPTY_CHUNK && !curChunkIdentityPacked) {
			curChunk = tc;
		}
		return ct;
	}

	/**
	 * Returns the token type at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setType} mutation if already materialized).
	 *
	 * @param index token index in {@code [0, size)}
	 * @return token type at {@code index}
	 */
	int typeAtFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK].getType();
		}
		return typeAtPacked(index);
	}

	private int typeAtPacked(int index) {
		if (chunks == null && packedDeltaChunks == null && size == packedSize) {
			int page = index >>> PACKED_SHIFT;
			if (packedMetaB[page] == null) {
				return ((int) ((packedMetaA[page][index & PACKED_MASK] >>> COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
			}
		}
		return typeAtPackedSlow(index);
	}

	private int typeAtPackedSlow(int index) {
		Token existing = getExistingObject(index);
		if (existing != null) {
			return existing.getType();
		}
		int pIdx = packedIndexOf(index >>> CHUNK_SHIFT, index & CHUNK_MASK);
		int page = pIdx >>> PACKED_SHIFT;
		long mA = packedMetaA[page][pIdx & PACKED_MASK];
		return packedMetaB[page] == null ? TokenListSupport.compactType(mA) : ((int) ((mA >>> 16) & 0xFFFFL)) - 1;
	}

	/**
	 * Returns the token channel at {@code index} without allocating a
	 * {@link CommonToken} when stored in packed SoA mode (reflects any
	 * {@link WritableToken#setChannel} mutation if already materialized).
	 *
	 * @param index token index in {@code [0, size)}
	 * @return token channel at {@code index}
	 */
	int channelAtFast(int index) {
		if (!packedMode) {
			return chunks[index >>> CHUNK_SHIFT][index & CHUNK_MASK].getChannel();
		}
		return channelAtPacked(index);
	}

	private int channelAtPacked(int index) {
		if (chunks == null && packedDeltaChunks == null && size == packedSize) {
			int page = index >>> PACKED_SHIFT;
			if (packedMetaB[page] == null) {
				return (int) ((packedMetaA[page][index & PACKED_MASK] >>> COMPACT_CHANNEL_SHIFT) & 0x3L);
			}
		}
		return channelAtPackedSlow(index);
	}

	private int channelAtPackedSlow(int index) {
		Token existing = getExistingObject(index);
		if (existing != null) {
			return existing.getChannel();
		}
		int pIdx = packedIndexOf(index >>> CHUNK_SHIFT, index & CHUNK_MASK);
		int page = pIdx >>> PACKED_SHIFT;
		long mA = packedMetaA[page][pIdx & PACKED_MASK];
		return packedMetaB[page] == null ? TokenListSupport.compactChannel(mA) : (int) (mA & 0xFFFFL);
	}

	/**
	 * Unchecked chunk array lookup for object-mode sequential scans inside
	 * {@link CommonTokenStream}.
	 *
	 * @param chunkIndex 256-slot chunk index
	 * @return backing {@link Token} chunk array
	 */
	Token[] chunkAt(int chunkIndex) {
		return chunks[chunkIndex];
	}

	/**
	 * Chunk-hoisted scan in packed SoA mode returning the first index in
	 * {@code [j, sz)} matching {@code targetChannel} or {@link Token#EOF}, or
	 * {@code -1} if none exists in range.
	 *
	 * @param j inclusive start token index
	 * @param sz exclusive end token index
	 * @param targetChannel channel to match
	 * @return first matching index in {@code [j, sz)}, or {@code -1}
	 */
	int scanPackedOnChannel(int j, int sz, int targetChannel) {
		long hit = scanPackedInternal(j, sz, targetChannel, false);
		return hit >= 0L ? (int) (hit >>> 32) : -1;
	}

	/**
	 * Single-pass packed-mode scan and lazy materialization for
	 * {@link CommonTokenStreamCursor#advanceNonEOF}: locates the first slot
	 * in {@code [j, sz)} matching {@code targetChannel} or {@link Token#EOF},
	 * updates {@code cts.p} with the matched stream index, and returns the
	 * cached or newly materialized {@link Token} (or {@code null} when none
	 * exists in range), eliminating the double packed-page lookup of separate
	 * {@link #scanPackedOnChannel} and {@link #getFast} calls on compact
	 * identity chunks.
	 *
	 * @param cts owning {@link CommonTokenStream} receiving the matched index in {@code cts.p}
	 * @param j inclusive start token index
	 * @param sz exclusive end token index
	 * @param targetChannel channel to match
	 * @return matched {@link Token}, or {@code null} if no match exists in {@code [j, sz)}
	 */
	Token scanAndGetPackedOnChannel(CommonTokenStream cts, int j, int sz, int targetChannel) {
		int c = j >>> CHUNK_SHIFT;
		int off = j & CHUNK_MASK;
		int[] bases = chunkPackedBase;
		if (bases != null && c < bases.length) {
			int base = bases[c];
			if (base >= 0) {
				byte[][] deltaDir = packedDeltaChunks;
				if (deltaDir == null || c >= deltaDir.length || deltaDir[c] == null) {
					int pIdx = base + off;
					int pageIdx = pIdx >>> PACKED_SHIFT;
					long[] pageA = packedMetaA[pageIdx];
					if (packedMetaB[pageIdx] == null) {
						Token[][] dir = chunks;
						Token[] tokChunk = (dir != null && c < dir.length) ? dir[c] : null;
						int baseIdx = c << CHUNK_SHIFT;
						int chunkEnd = Math.min(sz - baseIdx, CHUNK_SIZE);
						while (off < chunkEnd) {
							Token existing = tokChunk != null ? tokChunk[off] : null;
							if (existing != null) {
								if (existing.getChannel() == targetChannel || existing.getType() == Token.EOF) {
									cts.p = baseIdx | off;
									return existing;
								}
							}
							else {
								int curPIdx = base + off;
								int curPage = curPIdx >>> PACKED_SHIFT;
								if (curPage != pageIdx) {
									pageIdx = curPage;
									pageA = packedMetaA[pageIdx];
									if (packedMetaB[pageIdx] != null) {
										break;
									}
								}
								long mA = pageA[curPIdx & PACKED_MASK];
								if (TokenListSupport.compactChannel(mA) == targetChannel
										|| TokenListSupport.compactType(mA) == Token.EOF) {
									int idx = baseIdx | off;
									CommonToken ct = TokenListSupport.unpackCompactToken(this, mA, idx);
									if (tokChunk == null) {
										tokChunk = ensureTokenChunk(c);
										if (c == curChunkIndex && curChunk == EMPTY_CHUNK && !curChunkIdentityPacked) {
											curChunk = tokChunk;
										}
									}
									tokChunk[off] = ct;
									cts.p = idx;
									return ct;
								}
							}
							off++;
						}
						if (off == chunkEnd) {
							j = (c + 1) << CHUNK_SHIFT;
							if (j >= sz) {
								return null;
							}
						}
						else {
							j = baseIdx | off;
						}
					}
				}
			}
		}
		int found = scanPackedOnChannel(j, sz, targetChannel);
		if (found >= 0) {
			cts.p = found;
			return getPackedFast(found);
		}
		return null;
	}

	/**
	 * Non-allocating packed lookahead scan returning
	 * {@code (((long) idx) << 32) | (type & 0xFFFFFFFFL)} ({@code >= 0L}) for
	 * the first slot in {@code [j, sz)} matching {@code targetChannel} or
	 * {@link Token#EOF}, {@code -1L} if none exists in range, or {@code -2L} if
	 * the matching slot holds a non-{@link CommonToken} or index-mismatched
	 * materialized token requiring caller fallback.
	 *
	 * @param j inclusive start token index
	 * @param sz exclusive end token index
	 * @param targetChannel channel to match
	 * @return packed {@code (index, type)} result, {@code -1L} if none, or {@code -2L} on fallback
	 */
	long scanPackedOnChannelIndexAndType(int j, int sz, int targetChannel) {
		return scanPackedInternal(j, sz, targetChannel, true);
	}

	private long scanPackedInternal(int j, int sz, int targetChannel, boolean requireCommonToken) {
		final Token[][] dir = chunks;
		final int dirLen = dir != null ? dir.length : 0;
		final int[] bases = chunkPackedBase;
		final int baseLen = bases != null ? bases.length : 0;
		final byte[][] deltaDir = packedDeltaChunks;
		final int deltaLen = deltaDir != null ? deltaDir.length : 0;
		final long[][] metaA = packedMetaA;
		final long[][] metaB = packedMetaB;
		while (j < sz) {
			int c = j >>> CHUNK_SHIFT;
			int off = j & CHUNK_MASK;
			int chunkEnd = Math.min(sz - (c << CHUNK_SHIFT), CHUNK_SIZE);
			Token[] tokChunk = (c < dirLen) ? dir[c] : null;
			int base = (c < baseLen) ? bases[c] : NO_PACKED_CHUNK;
			long hit;
			if (base < 0) {
				hit = TokenListSupport.scanObjectChunk(tokChunk, c << CHUNK_SHIFT, off, chunkEnd, targetChannel, requireCommonToken);
			}
			else {
				byte[] deltaChunk = (c < deltaLen) ? deltaDir[c] : null;
				if (tokChunk == null) {
					hit = TokenListSupport.scanPurePackedChunk(deltaChunk, base, metaA, metaB, c << CHUNK_SHIFT, off, chunkEnd, targetChannel);
				}
				else {
					hit = TokenListSupport.scanMixedPackedChunk(tokChunk, deltaChunk, base, metaA, metaB, c << CHUNK_SHIFT, off, chunkEnd, targetChannel, requireCommonToken);
				}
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

	/**
	 * Returns the number of tokens.
	 * @return the size
	 */
	@Override
	public int size() {
		return size;
	}

	/**
	 * Returns {@code true} when no tokens are stored.
	 * @return {@code true} when {@link #size()} is 0
	 */
	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	/**
	 * Returns the token at {@code index}.
	 * @param index token index
	 * @return the token
	 * @throws IndexOutOfBoundsException when {@code index} is out of range
	 */
	@Override
	public Token get(int index) {
		if (index < 0 || index >= size) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
		}
		return getFast(index);
	}

	/**
	 * Replaces the token at {@code index}.
	 * @param index token index
	 * @param element replacement token
	 * @return the previous token
	 */
	@Override
	public Token set(int index, Token element) {
		return TokenListSupport.set(this, index, element);
	}

	/**
	 * Appends {@code element}. A {@code null} element leaves packed mode.
	 * @param element token to append
	 * @return {@code true}
	 */
	@Override
	public boolean add(Token element) {
		if (element == null && packedMode) {
			TokenListSupport.demoteToObjectMode(this);
		}
		appendFast(element);
		return true;
	}

	/**
	 * Inserts {@code element} at {@code index}.
	 * @param index insertion index
	 * @param element token to insert
	 */
	@Override
	public void add(int index, Token element) {
		TokenListSupport.addAt(this, index, element);
	}

	/**
	 * Removes the token at {@code index}.
	 * @param index token index
	 * @return the removed token
	 */
	@Override
	public Token remove(int index) {
		return TokenListSupport.removeAt(this, index);
	}

	/**
	 * Removes every token.
	 */
	@Override
	public void clear() {
		TokenListSupport.clear(this);
	}
}
