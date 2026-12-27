/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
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
 *   <li>Small lexers ({@code <= 126} reachable states and compact ATNs) use
 *       uncompressed direct {@code byte[]} transitions ({@link #walkDirect}),
 *       eliminating the dependent equivalence-class load; larger lexers use
 *       equivalence-class {@code short[]} transitions ({@link #walkCompressed}).</li>
 *   <li>{@link #skipSpaceTab}, {@link #scanSelfLoop}, {@link #walkDirect}, and
 *       {@link #walkCompressed} are sized in {@code (35 B, 325 B]} so Tier-3 C1
 *       avoids inner-loop OSR traps while Tier-4 C2 inlines them cleanly.</li>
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
	static final int KIND_PLAIN_KEYWORD = 5;

	static final int FLAG_CR_SELF_LOOP = 1 << 19;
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

	// Encodings packed into walkedOrEdge for 6-GPR FlatLexerTableSupport.handleComplexToken:
	static final long COMPLEX_LINE_BREAK_OFFSET = 16L;
	static final long COMPLEX_NON_PLAIN_TERM_OFFSET = 16384L;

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
	@Nullable
	final short[] trans;
	final int[] stateMeta;
	final long[] selfMasks;

	final long fastSkipLo;
	final long fastHiddenLo;
	final int fastHiddenChannel;
	/**
	 * Pre-packed {@code ((type + 1) << 2) | channel} word for single-state
	 * sealed hidden whitespace emission when {@code keepChannel == -1}, or
	 * {@code 0} when unavailable.
	 */
	final int fastHiddenEmitWord;
	final byte classShift;
	private final byte tableFlags;
	/**
	 * Packed precomputed mode bytes for standard eligible lexers:
	 * bits {@code 0..7} hold {@code keepChannel == -1} ({@code keepEnc == 0})
	 * and bits {@code 8..15} hold {@code keepChannel == 0} ({@code keepEnc == 1}),
	 * enabling branchless {@code (fastModes >>> (keepEnc << 3)) & 0xFF} lookup
	 * without {@code keepEnc} profile-switching uncommon traps.
	 */
	private final short fastModes;

	private static final byte TFLAG_SKIP_CR_FREE = 1;
	private static final byte TFLAG_SKIP_SPACE_TAB_ONLY = 2;
	private static final byte TFLAG_HIDDEN_CR_FREE = 4;
	private static final byte TFLAG_HAS_KEYWORDS = 8;

	private static final int FM_EMIT_HIDDEN = 1;
	private static final int FM_HAS_EXT = 2;
	private static final int FM_LEADING_SPACE_TAB = 4;
	static final int FM_DISPATCH_SHIFT = 3;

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
				   boolean fastHiddenCrFree,
				   int fastHiddenEmitWord)
	{
		this.owner = owner;
		this.startState = startState;
		this.buildEpoch = buildEpoch;
		this.buildStateCount = buildStateCount;
		this.buildEdgeTick = buildEdgeTick;
		this.startTrans = startTrans;
		this.directTrans = directTrans;
		this.charClass = charClass;
		this.classShift = (byte) classShift;
		this.trans = trans;
		this.stateMeta = stateMeta;
		this.selfMasks = selfMasks;
		this.fastSkipLo = fastSkipLo;
		this.fastHiddenLo = fastHiddenLo;
		this.fastHiddenChannel = fastHiddenChannel;
		this.fastHiddenEmitWord = fastHiddenEmitWord;
		boolean hasKw = false;
		for (int i = 1; i < stateMeta.length; i++) {
			if (((stateMeta[i] >>> META_KIND_SHIFT) & META_KIND_MASK) == KIND_PLAIN_KEYWORD) {
				hasKw = true;
				break;
			}
		}
		this.tableFlags = (byte) ((fastSkipCrFree ? TFLAG_SKIP_CR_FREE : 0)
			| (fastSkipSpaceTabOnly ? TFLAG_SKIP_SPACE_TAB_ONLY : 0)
			| (fastHiddenCrFree ? TFLAG_HIDDEN_CR_FREE : 0)
			| (hasKw ? TFLAG_HAS_KEYWORDS : 0));
		int mAll = precomputeModeByte(FLAG_SKIP_ELIGIBLE | FLAG_HIDDEN_ELIGIBLE, -1) & 0xFF;
		int m0 = precomputeModeByte(FLAG_SKIP_ELIGIBLE | FLAG_HIDDEN_ELIGIBLE, 0) & 0xFF;
		this.fastModes = (short) ((m0 << 8) | mAll);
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
		this.fastHiddenLo = 0L;
		this.fastHiddenChannel = -1;
		this.fastHiddenEmitWord = 0;
		this.tableFlags = 0;
		this.fastModes = 0;
	}

	/**
	 * Returns whether skip edges were recorded as CR-free.
	 *
	 * @return {@code true} when the skip CR-free flag is set
	 */
	final boolean isFastSkipCrFree() {
		return (tableFlags & TFLAG_SKIP_CR_FREE) != 0;
	}

	/**
	 * Returns whether hidden-channel edges were recorded as CR-free.
	 *
	 * @return {@code true} when the hidden CR-free flag is set
	 */
	final boolean isFastHiddenCrFree() {
		return (tableFlags & TFLAG_HIDDEN_CR_FREE) != 0;
	}

	/**
	 * Returns whether any state uses {@link #KIND_PLAIN_KEYWORD}.
	 *
	 * @return {@code true} when a keyword state was present at construction
	 * @since 4.13.2.25
	 */
	final boolean hasKeywords() {
		return (tableFlags & TFLAG_HAS_KEYWORDS) != 0;
	}

	/**
	 * Returns the mode keyword table when this table has keyword states
	 * and its owner is still in {@code buildEpoch}.
	 *
	 * @return the keyword table, or {@code null} for a marker, a table
	 * without keywords, or a stale clear epoch
	 * @since 4.13.2.25
	 */
	@Nullable
	final LexerKeywordTable resolveKeywordTable() {
		return (tableFlags & TFLAG_HAS_KEYWORDS) != 0 ? resolveKeywordTableSlow() : null;
	}

	@Nullable
	private LexerKeywordTable resolveKeywordTableSlow() {
		if (owner == null || buildEpoch != owner.getClearEpoch()) {
			return null;
		}
		return LexerKeywordTable.getForModeStart(owner.atnStartState);
	}

	/**
	 * Returns the fast-mode byte for {@code keepEnc}.
	 *
	 * <p>When {@code flags} has both skip and hidden eligibility, the byte
	 * is selected from the precomputed mode word. Any other flags value is
	 * computed from those flags and {@code keepEnc - 1}.</p>
	 *
	 * @param flags eligibility bits
	 * @param keepEnc encoded keep channel, {@code keepChannel + 1}
	 * @return the mode byte in the low eight bits
	 * @since 4.13.2.25
	 */
	final int resolveFastModeByte(int flags, int keepEnc) {
		return (flags == (FLAG_SKIP_ELIGIBLE | FLAG_HIDDEN_ELIGIBLE))
			? ((fastModes >>> (keepEnc << 3)) & 0xFF)
			: (precomputeModeByte(flags, keepEnc - 1) & 0xFF);
	}

	private byte precomputeModeByte(int flags, int keepChannel) {
		final boolean skipEligible = (flags & FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = (flags & FLAG_HIDDEN_ELIGIBLE) != 0;
		final boolean leadingSpaceTabOnly = skipEligible && (tableFlags & TFLAG_SKIP_SPACE_TAB_ONLY) != 0;
		final boolean hasExt = !leadingSpaceTabOnly
			&& ((skipEligible && this.fastSkipLo != 0L)
				|| (keepChannel >= 0 && hiddenEligible
					&& this.fastHiddenLo != 0L && this.fastHiddenChannel >= 0
					&& this.fastHiddenChannel != keepChannel));
		final boolean emitHidden = !leadingSpaceTabOnly && !hasExt
			&& keepChannel == -1 && hiddenEligible
			&& this.fastHiddenLo != 0L && this.fastHiddenEmitWord != 0;
		final int dispatch = (this.directTrans != null && leadingSpaceTabOnly)
			? 1
			: ((this.directTrans == null && hasExt) ? 2 : 0);
		return (byte) ((dispatch << FM_DISPATCH_SHIFT)
			| (leadingSpaceTabOnly ? FM_LEADING_SPACE_TAB : 0)
			| (hasExt ? FM_HAS_EXT : 0)
			| (emitHidden ? FM_EMIT_HIDDEN : 0));
	}

	/**
	 * Returns a placeholder table for {@code epoch} whose start state is
	 * null.
	 *
	 * <p>The placeholder is the compare-and-set marker installed while a
	 * flat table is built.</p>
	 *
	 * @param epoch clear epoch stored on the marker
	 * @return a marker with a null start state
	 */
	@NotNull
	static FlatLexerTable newBuildingMarker(int epoch) {
		return new FlatLexerTable(epoch);
	}

	/**
	 * Packs a page window: {@code outOff} in 8 bits at bit 23,
	 * {@code outLimit} in 9 bits at bit 14, {@code flags} in 2 bits at bit
	 * 12, and {@code keepChannel + 1} when the channel is {@code -1} or
	 * {@code 0}, otherwise {@code 0xFFF}.
	 *
	 * @param outOff first output slot
	 * @param outLimit exclusive output limit
	 * @param flags eligibility bits
	 * @param keepChannel channel to keep, or {@code -1}
	 * @return the packed page parameters
	 */
	static int packPageParams(int outOff, int outLimit, int flags, int keepChannel) {
		int keepEnc = (keepChannel < -1 || keepChannel > 0) ? 0xFFF : (keepChannel + 1);
		return ((outOff & 0xFF) << 23)
			| ((outLimit & 0x1FF) << 14)
			| ((flags & 0x3) << 12)
			| keepEnc;
	}

	/**
	 * Packs {@code pos}, {@code len}, {@code typePlus1AndCh}, and
	 * {@code line} at {@link #COMPACT_START_SHIFT},
	 * {@link #COMPACT_LEN_SHIFT}, {@link #COMPACT_CHANNEL_SHIFT}, and
	 * {@link #COMPACT_LINE_SHIFT}, plus the low 10 bits of {@code col}.
	 *
	 * @param pos token start index
	 * @param len token length
	 * @param typePlus1AndCh packed type-plus-one and channel
	 * @param line token line
	 * @param col token column
	 * @return the packed record
	 */
	static long packCompactRecord(int pos, int len, int typePlus1AndCh, int line, int col) {
		return (((long) pos) << COMPACT_START_SHIFT)
			| (((long) len) << COMPACT_LEN_SHIFT)
			| (((long) typePlus1AndCh) << COMPACT_CHANNEL_SHIFT)
			| (((long) line) << COMPACT_LINE_SHIFT)
			| (col & 0x3FFL);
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
	 * C2 Tier 4 inlines it cleanly into {@link #scanChunkDirectSpaceTab} and
	 * {@link FlatLexerTableSupport#scanChunkGeneral}. Returns packed
	 * {@code (((long) nextChar) << 32) | nextPos}, or {@code -1L} on EOF or
	 * non-ASCII termination.
	 */
	static long skipSpaceTab(@NotNull String data, int limit, int pos) {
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
	 * avoids inner-loop OSR traps while Tier-4 C2 inlines it into the chunk
	 * scanners, {@link #walkDirect}, and {@link #walkCompressed}.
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
	 * lexers (5 GPR args, strictly {@code <= 325 B}).
	 */
	long walkDirect(@NotNull String data, int limit, int pos, int s) {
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
				if ((m & FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					return WALK_LINE_BREAK;
				}
				if ((m & FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
					return (((long) pos) << 32) | s;
				}
			}
			else {
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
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
	 * walk for larger lexers (5 GPR args, strictly {@code <= 325 B}).
	 */
	long walkCompressed(@NotNull String data, int limit, int pos, int s) {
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
				if ((m & FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					return WALK_LINE_BREAK;
				}
				if ((m & FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
					return (((long) pos) << 32) | s;
				}
			}
			else {
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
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

	/**
	 * Maximum tokens scanned per chunk call for compressed/general lexers:
	 * reaches HotSpot {@code Tier4MinInvocationThreshold} early while amortizing
	 * chunk setup across 32 tokens.
	 */
	static final int CHUNK_TOKENS = 32;

	/**
	 * Smaller chunk size for compact direct {@code byte[]} lexers so short
	 * single-file warmups cross {@code Tier4InvocationThreshold} well before
	 * measured iterations begin.
	 */
	static final int CHUNK_TOKENS_DIRECT = 16;

	static final int KEEP_ENC_MASK = 0x3;
	static final int CHUNK_BASE_MASK = 0x3003;
	static final int CHUNK_SAFE_COORDS = 1 << 31;
	static final int CHUNK_LEADING_SPACE_TAB = 1 << 10;
	static final int CHUNK_HAS_EXT = 1 << 9;
	static final int CHUNK_EMIT_HIDDEN = 1 << 8;

	/**
	 * Returns the one-character start dispatch table.
	 *
	 * @return {@code startTrans}, or {@code null} on a build marker
	 */
	final short[] startTransTable() {
		return startTrans;
	}

	/**
	 * Walks one single-line match from state {@code s}.
	 *
	 * @param direct {@code true} to call {@link #walkDirect}, {@code false}
	 * to call {@link #walkCompressed}
	 * @param data input text; not {@code null}
	 * @param limit exclusive end index
	 * @param pos start index
	 * @param s start state id
	 * @return the selected walker's result
	 */
	long walkFast(boolean direct, @NotNull String data, int limit, int pos, int s) {
		return direct ? walkDirect(data, limit, pos, s) : walkCompressed(data, limit, pos, s);
	}

	/**
	 * Zero-cursor 6-GPR batch page scanner filling compact 64-bit records into
	 * {@code outCompact[outOff .. outLimit)}. Uses branchless precomputed
	 * {@link #fastModes} lookup (zero per-page mode recomputation and zero
	 * {@code keepEnc} profile-switching traps on standard lexers) and hoists
	 * 3-way dispatch strictly outside the chunk loop into monomorphic
	 * {@code <= 160 B} page loops.
	 */
	long scanPage(@NotNull String data,
				  @NotNull long[] outCompact,
				  int pos,
				  @NotNull LexerATNSimulator interp,
				  int packedParams)
	{
		final int keepEnc = packedParams & 0xFFF;
		if (keepEnc > 1) {
			return (((long) pos) << 32) | (((long) STOP_SLOW) << 16);
		}
		final int flags = (packedParams >>> 12) & 0x3;
		final int fm = (flags == (FLAG_SKIP_ELIGIBLE | FLAG_HIDDEN_ELIGIBLE))
			? ((fastModes >>> (keepEnc << 3)) & 0xFF)
			: precomputeModeByte(flags, keepEnc - 1);
		final int limit = data.length();
		final int startLine = interp.getLine();
		final int safeBit = (pos >= 0 && startLine >= 0 && limit < (1 << 19) && (startLine + (limit - pos)) < (1 << 14))
			? CHUNK_SAFE_COORDS
			: 0;
		final int pageHeader = (packedParams & 0x7FFFF000)
			| keepEnc
			| safeBit
			| ((fm & 0x7) << 8);
		final int dispatch = fm >>> FM_DISPATCH_SHIFT;
		if (dispatch == 1) {
			return scanPageDirectSpaceTab(data, outCompact, pos, interp, pageHeader);
		}
		if (dispatch == 2) {
			return scanPageCompressedExt(data, outCompact, pos, interp, pageHeader);
		}
		return FlatLexerTableSupport.scanPageGeneral(this, data, outCompact, pos, interp, pageHeader);
	}

	private long scanPageDirectSpaceTab(@NotNull String data,
										@NotNull long[] outCompact,
										int pos,
										@NotNull LexerATNSimulator interp,
										int pageHeader)
	{
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		int outOff = startOutOff;
		int stopReason = STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + CHUNK_TOKENS_DIRECT, outLimit);
			long res = scanChunkDirectSpaceTab(data, outCompact, pos, interp,
				((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits);
			outOff += (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason != STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private long scanPageCompressedExt(@NotNull String data,
									   @NotNull long[] outCompact,
									   int pos,
									   @NotNull LexerATNSimulator interp,
									   int pageHeader)
	{
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		int outOff = startOutOff;
		int stopReason = STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + CHUNK_TOKENS, outLimit);
			long res = scanChunkCompressedExt(data, outCompact, pos, interp,
				((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits);
			outOff += (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason != STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	/**
	 * Specialized chunk scanner for compact direct {@code byte[]} lexers with
	 * horizontal space/tab skipping (e.g., {@code GroovyLikeLexer}): omits
	 * extended-skip, hidden-emit, and compressed-table branches so C2 compiles
	 * the hot loop swiftly with branchless line updates and direct 6-GPR
	 * complex-token handling.
	 */
	private long scanChunkDirectSpaceTab(@NotNull String data,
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
		final short[] st = this.startTrans;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;
		final LexerKeywordTable kwTable = resolveKeywordTable();
		if (kwTable == null && hasKeywords()) {
			return (((long) pos) << 32) | (((long) STOP_SLOW) << 16);
		}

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
			if (t == ' ' || t == '\t') {
				long sr = skipSpaceTab(data, limit, pos);
				if (sr >= 0L) {
					pos = (int) sr;
					t = (int) (sr >>> 32);
				}
			}
			if (t >= 128) {
				stopReason = STOP_MISS;
				break;
			}
			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int edge = st[t];
			if (edge < -1 && edge >= START_PLAIN_MIN) {
				ld = edge < START_PLAIN_HORIZ_MIN ? 1 : 0;
				typePlus1AndCh = (-edge - 1 - (ld != 0 ? (START_PLAIN_LF_BASE - 2) : 0)) << 2;
				nextPos = pos + 1;
			}
			else if (edge > START_SELF_LOOP_BASE) {
				int s = edge - START_SELF_LOOP_BASE;
				long sl = scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
				int nextC = (int) (sl >>> 32);
				if (nextC >= 128) {
					owner.recordFlatMiss(this);
					stopReason = STOP_MISS;
					break;
				}
				nextPos = (int) sl;
				int sMeta = metaArr[s];
				int type = sMeta & META_TYPE_MASK;
				if (kwTable != null && ((sMeta >>> META_KIND_SHIFT) & META_KIND_MASK) == KIND_PLAIN_KEYWORD) {
					type = kwTable.classify(data, pos, nextPos);
				}
				typePlus1AndCh = (type + 1) << 2;
				pendingT = nextC;
			}
			else {
				long walked = (edge > 0 && t != '\n' && t != '\r')
					? walkDirect(data, limit, pos + 1, edge)
					: WALK_LINE_BREAK;
				if (walked > 0L) {
					int accMeta = metaArr[(int) walked];
					int kind = (accMeta >>> META_KIND_SHIFT) & META_KIND_MASK;
					int acceptPos = (int) (walked >>> 32);
					if (kind == KIND_PLAIN) {
						nextPos = acceptPos;
						typePlus1AndCh = ((accMeta & META_TYPE_MASK) + 1) << 2;
					}
					else if (kind == KIND_PLAIN_KEYWORD && kwTable != null) {
						nextPos = acceptPos;
						typePlus1AndCh = (kwTable.classify(data, pos, acceptPos) + 1) << 2;
					}
					else if (kind == KIND_SKIP && acceptPos > pos && acceptPos < limit) {
						pos = acceptPos;
						continue;
					}
				}
				if (nextPos < 0) {
					interp.setLine(curLine);
					interp.setCharPositionInLine(pos - lineStartPos);
					long complex = FlatLexerTableSupport.handleComplexToken(
						this, data, outCompact, interp,
						(((long) pos) << 32) | ((outOff & 0xFF) << 23) | (packedParams & CHUNK_BASE_MASK),
						FlatLexerTableSupport.encodeComplexInput(edge, walked));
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
			}

			int len = nextPos - pos;
			int col = pos - lineStartPos;
			if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
					: (((pos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0)) {
				stopReason = STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = (((long) pos) << COMPACT_START_SHIFT)
				| (((long) len) << COMPACT_LEN_SHIFT)
				| (((long) typePlus1AndCh) << COMPACT_CHANNEL_SHIFT)
				| (((long) curLine) << COMPACT_LINE_SHIFT)
				| (col & 0x3FFL);
			pos = nextPos;
			curLine += ld;
			lineStartPos += (nextPos - lineStartPos) & -ld;
		}

		if (outOff != startOutOff || pos != startPos) {
			interp.setLine(curLine);
			interp.setCharPositionInLine(pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	/**
	 * Specialized chunk scanner for compressed {@code short[]} lexers with
	 * extended leading whitespace/hidden-discard skipping (e.g.,
	 * {@code JavaLexer} and {@code JavaHiddenLexer} in discard mode): omits
	 * direct-table, space/tab-only, and hidden-emit branches, uses branchless
	 * line updates, and invokes 6-GPR complex-token handling directly.
	 */
	private long scanChunkCompressedExt(@NotNull String data,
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
		final int keepChannel = (packedParams & KEEP_ENC_MASK) - 1;
		final boolean skipEligible = ((packedParams >>> 12) & FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = ((packedParams >>> 12) & FLAG_HIDDEN_ELIGIBLE) != 0;
		final boolean useSkipMask = skipEligible && this.fastSkipLo != 0L;
		final long extMask = useSkipMask ? this.fastSkipLo : this.fastHiddenLo;
		final boolean extCrFree = useSkipMask ? isFastSkipCrFree() : isFastHiddenCrFree();

		final short[] st = this.startTrans;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;
		final LexerKeywordTable kwTable = resolveKeywordTable();
		if (kwTable == null && hasKeywords()) {
			return (((long) pos) << 32) | (((long) STOP_SLOW) << 16);
		}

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

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data.charAt(nextP) : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
					pos = nextP;
					t = c;
				}
				else {
					long r = FlatLexerTableSupport.scanLeadingRun(data, limit, pos, extMask, extCrFree);
					if (r >= 0L) {
						pos = (int) (r & 0xFFFFFL);
						int runLd = (int) ((r >>> 40) & 0x3FFFL);
						if (runLd != 0) {
							curLine += runLd;
							lineStartPos = (int) ((r >>> 20) & 0xFFFFFL);
						}
						t = (int) (r >>> 54);
					}
				}
			}

			if (t >= 128) {
				stopReason = STOP_MISS;
				break;
			}
			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int edge = st[t];
			if (edge < -1 && edge >= START_PLAIN_MIN) {
				ld = edge < START_PLAIN_HORIZ_MIN ? 1 : 0;
				typePlus1AndCh = (-edge - 1 - (ld != 0 ? (START_PLAIN_LF_BASE - 2) : 0)) << 2;
				nextPos = pos + 1;
			}
			else if (edge > START_SELF_LOOP_BASE) {
				int s = edge - START_SELF_LOOP_BASE;
				long sl = scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
				int nextC = (int) (sl >>> 32);
				if (nextC >= 128) {
					owner.recordFlatMiss(this);
					stopReason = STOP_MISS;
					break;
				}
				nextPos = (int) sl;
				int sMeta = metaArr[s];
				int type = sMeta & META_TYPE_MASK;
				if (kwTable != null && ((sMeta >>> META_KIND_SHIFT) & META_KIND_MASK) == KIND_PLAIN_KEYWORD) {
					type = kwTable.classify(data, pos, nextPos);
				}
				typePlus1AndCh = (type + 1) << 2;
				pendingT = nextC;
			}
			else {
				long walked = (edge > 0 && t != '\n' && t != '\r')
					? walkCompressed(data, limit, pos + 1, edge)
					: WALK_LINE_BREAK;
				if (walked > 0L) {
					int accMeta = metaArr[(int) walked];
					int kind = (accMeta >>> META_KIND_SHIFT) & META_KIND_MASK;
					int acceptPos = (int) (walked >>> 32);
					if (kind == KIND_PLAIN) {
						nextPos = acceptPos;
						typePlus1AndCh = ((accMeta & META_TYPE_MASK) + 1) << 2;
					}
					else if (kind == KIND_PLAIN_KEYWORD && kwTable != null) {
						nextPos = acceptPos;
						typePlus1AndCh = (kwTable.classify(data, pos, acceptPos) + 1) << 2;
					}
					else if (acceptPos > pos && acceptPos < limit
							&& ((kind == KIND_SKIP && skipEligible)
								|| (kind == KIND_CHANNEL && hiddenEligible && keepChannel >= 0
									&& ((accMeta >>> META_CHANNEL_SHIFT) & META_CHANNEL_MASK) != keepChannel))) {
						pos = acceptPos;
						continue;
					}
				}
				if (nextPos < 0) {
					interp.setLine(curLine);
					interp.setCharPositionInLine(pos - lineStartPos);
					long complex = FlatLexerTableSupport.handleComplexToken(
						this, data, outCompact, interp,
						(((long) pos) << 32) | ((outOff & 0xFF) << 23) | (packedParams & CHUNK_BASE_MASK),
						FlatLexerTableSupport.encodeComplexInput(edge, walked));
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
			}

			int len = nextPos - pos;
			int col = pos - lineStartPos;
			if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
					: (((pos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0)) {
				stopReason = STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = (((long) pos) << COMPACT_START_SHIFT)
				| (((long) len) << COMPACT_LEN_SHIFT)
				| (((long) typePlus1AndCh) << COMPACT_CHANNEL_SHIFT)
				| (((long) curLine) << COMPACT_LINE_SHIFT)
				| (col & 0x3FFL);
			pos = nextPos;
			curLine += ld;
			lineStartPos += (nextPos - lineStartPos) & -ld;
		}

		if (outOff != startOutOff || pos != startPos) {
			interp.setLine(curLine);
			interp.setCharPositionInLine(pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}
}
