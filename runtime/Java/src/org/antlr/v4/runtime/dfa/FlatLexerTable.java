/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Deeply immutable L1d-resident flat ASCII transition table for a warm lexer
 * mode {@link DFA}.
 *
 * <p>All instance fields are {@code final} and published safely via
 * {@link DFA} under JLS &sect;17.5 freeze semantics, keeping the table
 * permanently in MESI {@code Shared} cache state across parallel worker
 * threads. Construction is isolated in {@link FlatLexerTableBuilder}, and
 * cold mutable warmup/miss state is isolated in {@link FlatLexerState}.</p>
 *
 * <p>Hot-loop specialization:</p>
 * <ul>
 *   <li>{@link #startTrans} ({@code short[128]}) resolves 1-char
 *       {@code KIND_PLAIN} {@code ACCEPT_TERMINAL} tokens in a single load
 *       without touching {@link #stateMeta} or transition tables.</li>
 *   <li>Small lexers ({@code <= 126} reachable states) use uncompressed direct
 *       {@code byte[]} transitions ({@link #walkDirect}), eliminating the
 *       dependent equivalence-class load; larger lexers use equivalence-class
 *       {@code short[]} transitions ({@link #walkCompressed}).</li>
 *   <li>{@link #skipSpaceTab}, {@link #scanSelfLoop}, {@link #walkDirect}, and
 *       {@link #walkCompressed} are sized in {@code (35 B, 325 B]} so Tier-3 C1
 *       avoids inner-loop OSR traps while Tier-4 C2 inlines {@link #skipSpaceTab}
 *       into {@link #scanChunk} and {@link #scanSelfLoop} into both walkers.</li>
 * </ul>
 */
final class FlatLexerTable {

	/** Maximum flattened states per mode, keeping tables L1/L2 bounded. */
	static final int MAX_FLAT_STATES = 4096;

	/** Misses tolerated before invalidating the table when DFA states/edges grew. */
	static final int REBUILD_MISS_THRESHOLD = 64;

	// Edge encodings in directTrans[] / trans[]:
	//   0                 -> ATNSimulator.ERROR (terminate match)
	//  -1                 -> MISS (unbuilt / predicated / state cap -> bail)
	//   1..numStates      -> non-terminal target state id
	//  -2..-(numStates+1) -> ACCEPT_TERMINAL target state (realId = -edge - 1)
	static final short EDGE_ERROR = 0;
	static final short EDGE_MISS = -1;

	// Start-state dispatch encodings in startTrans[0..127]:
	//   -3..-1024         -> 1-char horizontal KIND_PLAIN terminal (type = -edge - 2)
	//  -1026..-2047       -> 1-char '\n' KIND_PLAIN terminal (type = -edge - 1025)
	//  -2049..-6144       -> 1-char non-plain / '\r' terminal (stateId = -edge - 2048)
	//   4097..8192        -> sealed non-LF KIND_PLAIN self-loop (stateId = edge - 4096)
	static final int START_PLAIN_HORIZ_MIN = -1024;
	static final int START_PLAIN_LF_BASE = 1025;
	static final int START_PLAIN_MIN = -2047;
	static final int TERM_NON_PLAIN_BASE = 2048;
	static final int START_SELF_LOOP_BASE = 4096;

	// Per-state packed metadata in stateMeta[stateId]:
	static final int META_TYPE_MASK = 0xFFFF;
	static final int META_KIND_SHIFT = 16;
	static final int META_KIND_MASK = 7;
	static final int META_CHANNEL_SHIFT = 20;
	static final int META_CHANNEL_MASK = 0xFF;

	static final int KIND_NONE = 0;
	static final int KIND_PLAIN = 1;
	static final int KIND_SKIP = 2;
	static final int KIND_CHANNEL = 3;
	static final int KIND_SLOW = 4;

	static final int FLAG_HAS_SELF_LOOP = 1 << 28;
	static final int FLAG_LF_SELF_LOOP = 1 << 29;
	static final int FLAG_SEALED_EXIT = 1 << 30;
	static final int FLAG_EOF_ERROR = 1 << 31;

	static final int FLAG_SKIP_ELIGIBLE = 1;
	static final int FLAG_HIDDEN_ELIGIBLE = 2;

	static final int STOP_FULL = 0;
	static final int STOP_EOF = 1;
	static final int STOP_MISS = 2;
	static final int STOP_SLOW = 3;
	static final int STOP_OVERFLOW = 4;

	// Compact 64-bit token layout (must match TokenList compact page encoding; sign bit 63 == 0):
	static final int COMPACT_START_SHIFT = 44;
	static final int COMPACT_LEN_SHIFT = 36;
	static final int COMPACT_TYPE_SHIFT = 26;
	static final int COMPACT_CHANNEL_SHIFT = 24;
	static final int COMPACT_LINE_SHIFT = 10;

	// Negative sentinel returns from walkDirect / walkCompressed / walkWithLineBreaks:
	static final long WALK_LINE_BREAK = -1L;
	static final long WALK_MISS = -2L;
	static final long WALK_SLOW = -3L;

	final DFA owner;
	final DFAState startState;
	final int buildEpoch;
	final int buildStateCount;
	final int buildEdgeTick;

	private final short[] startTrans;
	@Nullable
	final byte[] directTrans;
	@Nullable
	final byte[] charClass;
	final int classShift;
	@Nullable
	final short[] trans;
	final int[] stateMeta;
	final long[] selfMasks;

	final long fastSkipLo;
	final boolean fastSkipCrFree;
	private final boolean fastSkipSpaceTabOnly;
	final long fastHiddenLo;
	final int fastHiddenChannel;
	final boolean fastHiddenCrFree;

	FlatLexerTable(@NotNull DFA owner,
				   @NotNull DFAState startState,
				   int buildEpoch,
				   int buildStateCount,
				   int buildEdgeTick,
				   @NotNull short[] startTrans,
				   @Nullable byte[] directTrans,
				   @Nullable byte[] charClass,
				   int classShift,
				   @Nullable short[] trans,
				   @NotNull int[] stateMeta,
				   @NotNull long[] selfMasks,
				   long fastSkipLo,
				   boolean fastSkipCrFree,
				   boolean fastSkipSpaceTabOnly,
				   long fastHiddenLo,
				   int fastHiddenChannel,
				   boolean fastHiddenCrFree)
	{
		this.owner = owner;
		this.startState = startState;
		this.buildEpoch = buildEpoch;
		this.buildStateCount = buildStateCount;
		this.buildEdgeTick = buildEdgeTick;
		this.startTrans = startTrans;
		this.directTrans = directTrans;
		this.charClass = charClass;
		this.classShift = classShift;
		this.trans = trans;
		this.stateMeta = stateMeta;
		this.selfMasks = selfMasks;
		this.fastSkipLo = fastSkipLo;
		this.fastSkipCrFree = fastSkipCrFree;
		this.fastSkipSpaceTabOnly = fastSkipSpaceTabOnly;
		this.fastHiddenLo = fastHiddenLo;
		this.fastHiddenChannel = fastHiddenChannel;
		this.fastHiddenCrFree = fastHiddenCrFree;
	}

	/** Private constructor for unique per-build ABA-free CAS markers ({@code startState == null}). */
	private FlatLexerTable(int buildEpoch) {
		this.owner = null;
		this.startState = null;
		this.buildEpoch = buildEpoch;
		this.buildStateCount = 0;
		this.buildEdgeTick = 0;
		this.startTrans = null;
		this.directTrans = null;
		this.charClass = null;
		this.classShift = 0;
		this.trans = null;
		this.stateMeta = null;
		this.selfMasks = null;
		this.fastSkipLo = 0L;
		this.fastSkipCrFree = false;
		this.fastSkipSpaceTabOnly = false;
		this.fastHiddenLo = 0L;
		this.fastHiddenChannel = -1;
		this.fastHiddenCrFree = false;
	}

	@NotNull
	static FlatLexerTable newBuildingMarker(int epoch) {
		return new FlatLexerTable(epoch);
	}

	static int packPageParams(int outOff, int outLimit, int flags, int keepChannel) {
		int keepEnc = (keepChannel < -1 || keepChannel > 0) ? 0xFFF : (keepChannel + 1);
		return ((outOff & 0xFF) << 23)
			| ((outLimit & 0x1FF) << 14)
			| ((flags & 0x3) << 12)
			| keepEnc;
	}

	/**
	 * Cursor-array bridge backing {@link DFA#scanFlatStringBatch}, delegating
	 * to {@link FlatLexerTableSupport#scanBatch}.
	 */
	int scanBatch(@NotNull String data,
				  int limit,
				  @NotNull long[] outCompact,
				  int outLimit,
				  @NotNull int[] cursor)
	{
		return FlatLexerTableSupport.scanBatch(this, owner, data, limit, outCompact, outLimit, cursor);
	}

	/**
	 * Horizontal space/tab run scanner intentionally sized above C1's
	 * {@code MaxInlineSize} (35 B) and below C2's {@code FreqInlineSize}
	 * (325 B) so C1 Tier 3 never traps OSR on the inner whitespace loop while
	 * C2 Tier 4 inlines it cleanly into {@link #scanChunk}. Returns packed
	 * {@code (((long) nextChar) << 32) | nextPos}, or {@code -1L} on EOF or
	 * non-ASCII termination.
	 */
	private static long skipSpaceTab(@NotNull String data, int limit, int pos) {
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c != ' ' && c != '\t') {
				return c < 128 ? ((((long) c) << 32) | p) : -1L;
			}
			p++;
		}
		return -1L;
	}

	/**
	 * ASCII self-loop run scanner sized in {@code (35 B, 325 B]} so Tier-3 C1
	 * avoids inner-loop OSR traps while Tier-4 C2 inlines it into
	 * {@link #scanChunk}, {@link #walkDirect}, and {@link #walkCompressed}.
	 * Returns packed {@code (((long) nextChar) << 32) | (pos & 0xFFFFFFFFL)}
	 * (with {@code nextChar = -1} at EOF), eliminating redundant
	 * {@link String#charAt} lookups on loop exit.
	 */
	static long scanSelfLoop(@NotNull String data, int limit, int pos, long lo, long hi) {
		while (pos < limit) {
			int c = data.charAt(pos);
			if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}

	/**
	 * Direct 128-wide {@code byte[]} single-line multi-char DFA walk for small
	 * lexers ({@code <= 126} states, 5 GPR args, strictly {@code <= 325 B}).
	 */
	private long walkDirect(@NotNull String data, int limit, int pos, int s) {
		final byte[] btr = this.directTrans;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;
		int acceptState = 0;
		int acceptPos = pos;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoop(data, limit, pos, sm[s << 1], sm[(s << 1) | 1]);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				if ((m & FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					return WALK_LINE_BREAK;
				}
				if ((m & FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
					return (((long) pos) << 32) | s;
				}
			}
			if (t < 0) {
				if ((m & FLAG_EOF_ERROR) == 0) {
					return WALK_MISS;
				}
				break;
			}
			if (t >= 128) {
				return WALK_MISS;
			}
			int next = btr[(s << 7) | t];
			if (next == EDGE_ERROR) {
				break;
			}
			if (t == '\n' || t == '\r') {
				return WALK_LINE_BREAK;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next <= -2 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : WALK_MISS;
		}
		return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : WALK_SLOW;
	}

	/**
	 * Equivalence-class compressed {@code short[]} single-line multi-char DFA
	 * walk for larger lexers ({@code > 126} states, 5 GPR args, strictly
	 * {@code <= 325 B}).
	 */
	private long walkCompressed(@NotNull String data, int limit, int pos, int s) {
		final byte[] cc = this.charClass;
		final short[] tr = this.trans;
		final int sh = this.classShift;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;
		int acceptState = 0;
		int acceptPos = pos;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoop(data, limit, pos, sm[s << 1], sm[(s << 1) | 1]);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				if ((m & FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					return WALK_LINE_BREAK;
				}
				if ((m & FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
					return (((long) pos) << 32) | s;
				}
			}
			if (t < 0) {
				if ((m & FLAG_EOF_ERROR) == 0) {
					return WALK_MISS;
				}
				break;
			}
			if (t >= 128) {
				return WALK_MISS;
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == EDGE_ERROR) {
				break;
			}
			if (t == '\n' || t == '\r') {
				return WALK_LINE_BREAK;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next <= -2 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : WALK_MISS;
		}
		return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : WALK_SLOW;
	}

	/** Maximum tokens scanned per {@link #scanChunk} call so short-warmup files reach Tier-4 C2 quickly without OSR traps. */
	private static final int CHUNK_TOKENS = 4;

	private static final int CHUNK_SAFE_COORDS = 1 << 31;
	private static final int CHUNK_LEADING_SPACE_TAB = 1 << 10;
	private static final int CHUNK_HAS_EXT = 1 << 9;
	private static final int CHUNK_MODE_MASK = ~(CHUNK_SAFE_COORDS | CHUNK_LEADING_SPACE_TAB | CHUNK_HAS_EXT);

	/** Compact 63-bit plain-token packing ({@code <= 35 B MaxInlineSize}). */
	private static long packPlain(int start, int len, int type, int line, int col) {
		return (((long) start) << COMPACT_START_SHIFT)
			| (((long) len) << COMPACT_LEN_SHIFT)
			| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
			| (((long) line) << COMPACT_LINE_SHIFT)
			| (col & 0x3FFL);
	}

	/** Compact coordinate bounds check for {@link #scanChunk}. */
	private static boolean overflowsCompact(boolean safeCoords, int pos, int len, int line, int col) {
		return safeCoords
			? (((len >>> 8) | (col >>> 10)) != 0)
			: (((pos >>> 19) | (len >>> 8) | (line >>> 14) | (col >>> 10)) != 0);
	}

	private boolean hasExtendedLeading(boolean skipEligible, int flags, int keepChannel) {
		return (skipEligible && this.fastSkipLo != 0L)
			|| (keepChannel >= 0 && (flags & FLAG_HIDDEN_ELIGIBLE) != 0
				&& this.fastHiddenLo != 0L && this.fastHiddenChannel >= 0
				&& this.fastHiddenChannel != keepChannel);
	}

	private long activeExtendedMask(int packedParams) {
		final int flags = (packedParams >>> 12) & 0x3;
		long mask = (flags & FLAG_SKIP_ELIGIBLE) != 0 ? this.fastSkipLo : 0L;
		final int keepChannel = (packedParams & CHUNK_MODE_MASK & 0xFFF) - 1;
		if (keepChannel >= 0 && (flags & FLAG_HIDDEN_ELIGIBLE) != 0
				&& this.fastHiddenChannel >= 0 && this.fastHiddenChannel != keepChannel) {
			mask |= this.fastHiddenLo;
		}
		return mask;
	}

	/**
	 * Zero-cursor 6-GPR batch page scanner filling compact 64-bit records into
	 * {@code outCompact[outOff .. outLimit)}. Processes {@value #CHUNK_TOKENS}
	 * tokens per {@link #scanChunk} invocation so short-warmup files trigger
	 * regular non-OSR Tier-4 C2 compilation of {@link #scanChunk} swiftly.
	 */
	long scanPage(@NotNull String data,
				  @NotNull long[] outCompact,
				  int pos,
				  @NotNull LexerATNSimulator interp,
				  int packedParams)
	{
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final int keepChannel = (packedParams & 0xFFF) - 1;
		if (keepChannel > 0) {
			return (((long) pos) << 32) | (((long) STOP_SLOW) << 16);
		}
		final int flags = (packedParams >>> 12) & 0x3;
		final boolean skipEligible = (flags & FLAG_SKIP_ELIGIBLE) != 0;
		final boolean leadingSpaceTabOnly = skipEligible && this.fastSkipSpaceTabOnly;
		final boolean hasExt = !leadingSpaceTabOnly && hasExtendedLeading(skipEligible, flags, keepChannel);
		final int limit = data.length();
		final int startLine = interp.getLine();
		final boolean safeCoords = pos >= 0 && startLine >= 0
			&& limit < (1 << 19) && (startLine + (limit - pos)) < (1 << 14);
		final int modeBits = (packedParams & 0x3FFF)
			| (safeCoords ? CHUNK_SAFE_COORDS : 0)
			| (leadingSpaceTabOnly ? CHUNK_LEADING_SPACE_TAB : 0)
			| (hasExt ? CHUNK_HAS_EXT : 0);
		int outOff = startOutOff;
		int stopReason = STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + CHUNK_TOKENS, outLimit);
			int chunkParams = ((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits;
			long res = scanChunk(data, outCompact, pos, interp, chunkParams);
			int written = (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			outOff += written;
			if (stopReason != STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	/**
	 * Compact chunk scanner (up to {@value #CHUNK_TOKENS} tokens per call)
	 * handling 1-char plain tokens and 1-hop sealed self-loops with a single
	 * {@link String#charAt} site and unified emit tail, delegating multi-char
	 * walks and extended/complex tokens to {@link #scanMultiOrComplex}
	 * ({@code > 325 B}) so HotSpot C2 compiles {@code scanChunk} in milliseconds
	 * on both JDK 8 and JDK 25.
	 */
	private long scanChunk(@NotNull String data,
						   @NotNull long[] outCompact,
						   int pos,
						   @NotNull LexerATNSimulator interp,
						   int packedParams)
	{
		final int limit = data.length();
		final int startPos = pos;
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final boolean safeCoords = packedParams < 0;
		final boolean leadingSpaceTabOnly = (packedParams & CHUNK_LEADING_SPACE_TAB) != 0;
		final boolean hasExt = (packedParams & CHUNK_HAS_EXT) != 0;
		final long extMask = hasExt ? activeExtendedMask(packedParams) : 0L;

		final short[] st = this.startTrans;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;

		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int outOff = startOutOff;
		int stopReason = STOP_FULL;
		int pendingT = -1;

		while (outOff < outLimit) {
			if (pos >= limit) {
				stopReason = STOP_EOF;
				break;
			}
			int t = pendingT >= 0 ? pendingT : data.charAt(pos);
			pendingT = -1;
			if (leadingSpaceTabOnly) {
				if (t == ' ' || t == '\t') {
					long sr = skipSpaceTab(data, limit, pos);
					if (sr >= 0L) {
						pos = (int) sr;
						t = (int) (sr >>> 32);
					}
				}
			}
			else if (hasExt && t < 64 && ((extMask >>> t) & 1L) != 0L) {
				t = -1;
			}
			if (t >= 128) {
				stopReason = STOP_MISS;
				break;
			}

			int edge = t >= 0 ? st[t] : 0;
			int nextPos;
			int tokType;
			int lf = 0;
			if (edge < -1 && edge >= START_PLAIN_MIN) {
				lf = edge < START_PLAIN_HORIZ_MIN ? 1 : 0;
				tokType = -edge - 2 - (lf != 0 ? (START_PLAIN_LF_BASE - 2) : 0);
				nextPos = pos + 1;
			}
			else if (edge > START_SELF_LOOP_BASE) {
				int s = edge - START_SELF_LOOP_BASE;
				long sl = scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
				nextPos = (int) sl;
				int nextC = (int) (sl >>> 32);
				if (nextC >= 128) {
					owner.recordFlatMiss(this);
					stopReason = STOP_MISS;
					break;
				}
				tokType = metaArr[s] & META_TYPE_MASK;
				pendingT = nextC;
			}
			else {
				interp.setLine(curLine);
				interp.setCharPositionInLine(pos - lineStartPos);
				long complex = scanMultiOrComplex(data, outCompact, pos, interp,
					((outOff & 0xFF) << 23) | (packedParams & 0x7FFFFF & CHUNK_MODE_MASK));
				int complexStop = (int) ((complex >>> 16) & 0xFL);
				if (complexStop != STOP_FULL) {
					stopReason = complexStop;
					break;
				}
				outOff += (int) (complex & 1L);
				pos = (int) (complex >>> 32);
				curLine = interp.getLine();
				lineStartPos = pos - interp.getCharPositionInLine();
				continue;
			}

			int len = nextPos - pos;
			int col = pos - lineStartPos;
			if (overflowsCompact(safeCoords, pos, len, curLine, col)) {
				stopReason = STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = packPlain(pos, len, tokType, curLine, col);
			pos = nextPos;
			curLine += lf;
			lineStartPos += (pos - lineStartPos) & -lf;
		}

		int written = outOff - startOutOff;
		if (written > 0 || pos != startPos) {
			interp.setLine(curLine);
			interp.setCharPositionInLine(pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | (written & 0xFFFFL);
	}

	/**
	 * Out-of-line 6-GPR multi-char / extended-leading / complex step handler
	 * ({@code > 325 B} HotSpot {@code FreqInlineSize}) so {@link #walkDirect}
	 * and {@link #walkCompressed} compile independently instead of inflating
	 * {@link #scanChunk}'s C2 compile latency on short-warmup files.
	 */
	private long scanMultiOrComplex(@NotNull String data,
									@NotNull long[] outCompact,
									int pos,
									@NotNull LexerATNSimulator interp,
									int stepParams)
	{
		final int limit = data.length();
		final int outOff = (stepParams >>> 23) & 0xFF;
		final int flags = (stepParams >>> 12) & 0x3;
		final boolean skipEligible = (flags & FLAG_SKIP_ELIGIBLE) != 0;
		final int keepChannel = (stepParams & 0xFFF) - 1;
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		int t = data.charAt(pos);
		if (!(skipEligible && this.fastSkipSpaceTabOnly) && t < 64) {
			long r = -1L;
			if (skipEligible && this.fastSkipLo != 0L && ((this.fastSkipLo >>> t) & 1L) != 0L) {
				r = FlatLexerTableSupport.scanLeadingRun(data, limit, pos, this.fastSkipLo, this.fastSkipCrFree);
			}
			else if (keepChannel >= 0 && (flags & FLAG_HIDDEN_ELIGIBLE) != 0
					&& this.fastHiddenChannel >= 0 && this.fastHiddenChannel != keepChannel
					&& this.fastHiddenLo != 0L && ((this.fastHiddenLo >>> t) & 1L) != 0L) {
				r = FlatLexerTableSupport.scanLeadingRun(data, limit, pos, this.fastHiddenLo, this.fastHiddenCrFree);
			}
			if (r >= 0L) {
				int nextPos = (int) (r & 0xFFFFFL);
				int ld = (int) (r >>> 40);
				if (ld != 0) {
					curLine += ld;
					lineStartPos = (int) ((r >>> 20) & 0xFFFFFL);
				}
				interp.setLine(curLine);
				interp.setCharPositionInLine(nextPos - lineStartPos);
				return ((long) nextPos) << 32;
			}
		}
		int edge = this.startTrans[t];
		long walked = (edge > 0 && t != '\n' && t != '\r')
			? (this.directTrans != null ? walkDirect(data, limit, pos + 1, edge) : walkCompressed(data, limit, pos + 1, edge))
			: WALK_LINE_BREAK;
		if (walked > 0L) {
			int accMeta = this.stateMeta[(int) walked];
			int acceptPos = (int) (walked >>> 32);
			int kind = (accMeta >>> META_KIND_SHIFT) & META_KIND_MASK;
			if (kind == KIND_PLAIN) {
				int len = acceptPos - pos;
				int col = pos - lineStartPos;
				if (((pos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0) {
					return ((long) STOP_OVERFLOW) << 16;
				}
				outCompact[outOff] = packPlain(pos, len, accMeta & META_TYPE_MASK, curLine, col);
				interp.setLine(curLine);
				interp.setCharPositionInLine(acceptPos - lineStartPos);
				return (((long) acceptPos) << 32) | 1L;
			}
			if (kind == KIND_SKIP && skipEligible && acceptPos > pos && acceptPos < limit) {
				interp.setLine(curLine);
				interp.setCharPositionInLine(acceptPos - lineStartPos);
				return ((long) acceptPos) << 32;
			}
		}
		return FlatLexerTableSupport.handleComplexToken(
			this, data, outCompact, outOff, pos, edge, walked, interp, stepParams);
	}
}
