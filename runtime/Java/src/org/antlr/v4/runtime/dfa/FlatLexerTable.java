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
 *       into {@link #scanPage} and {@link #scanSelfLoop} into both walkers.</li>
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

	private final DFA owner;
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

	private final long fastSkipLo;
	private final boolean fastSkipCrFree;
	private final boolean fastSkipSpaceTabOnly;
	private final long fastHiddenLo;
	private final int fastHiddenChannel;
	private final boolean fastHiddenCrFree;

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
	 * C2 Tier 4 inlines it cleanly into {@link #scanPage}. Returns packed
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
	 * {@link #walkDirect} and {@link #walkCompressed}, keeping both walkers
	 * strictly below C2's {@code FreqInlineSize} (325 B).
	 */
	static int scanSelfLoop(@NotNull String data, int limit, int pos, long lo, long hi) {
		while (pos < limit) {
			int c = data.charAt(pos);
			if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return pos;
			}
			pos++;
		}
		return pos;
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
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				pos = scanSelfLoop(data, limit, pos, sm[s << 1], sm[(s << 1) | 1]);
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			int t = pos < limit ? data.charAt(pos) : IntStream.EOF;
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
			if ((m & FLAG_HAS_SELF_LOOP) != 0) {
				pos = scanSelfLoop(data, limit, pos, sm[s << 1], sm[(s << 1) | 1]);
			}
			if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			int t = pos < limit ? data.charAt(pos) : IntStream.EOF;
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

	/**
	 * Zero-cursor 6-GPR batch page scanner filling compact 64-bit records into
	 * {@code outCompact[outOff .. outLimit)}. Returns
	 * {@code (endPos << 32) | ((stopReason & 0xF) << 16) | (written & 0xFFFF)}.
	 */
	long scanPage(@NotNull String data,
				  @NotNull long[] outCompact,
				  int pos,
				  @NotNull LexerATNSimulator interp,
				  int packedParams)
	{
		final int limit = data.length();
		final int startPos = pos;
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final int flags = (packedParams >>> 12) & 0x3;
		final int keepChannel = (packedParams & 0xFFF) - 1;
		if (keepChannel > 0) {
			return (((long) pos) << 32) | (((long) STOP_SLOW) << 16);
		}
		final boolean skipEligible = (flags & FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = (flags & FLAG_HIDDEN_ELIGIBLE) != 0;
		final boolean leadingSpaceTabOnly = skipEligible && this.fastSkipSpaceTabOnly;
		final long leadingSkipMask = (skipEligible && !leadingSpaceTabOnly) ? this.fastSkipLo : 0L;
		final long leadingHiddenMask = (keepChannel >= 0 && hiddenEligible
			&& this.fastHiddenChannel >= 0 && this.fastHiddenChannel != keepChannel)
			? this.fastHiddenLo : 0L;

		final short[] st = this.startTrans;
		final int[] metaArr = this.stateMeta;
		final long[] sm = this.selfMasks;
		final boolean direct = this.directTrans != null;

		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
		final boolean safeCoords = pos >= 0 && curLine >= 0
			&& limit < (1 << 19) && (curLine + (limit - pos)) < (1 << 14);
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
					int p = pos + 1;
					if (p < limit) {
						int c = data.charAt(p);
						if (c != ' ' && c != '\t') {
							if (c < 128) {
								pos = p;
								t = c;
							}
						}
						else {
							long sr = skipSpaceTab(data, limit, p);
							if (sr >= 0L) {
								pos = (int) sr;
								t = (int) (sr >>> 32);
							}
						}
					}
				}
			}
			else if (t < 64) {
				if (leadingSkipMask != 0L && ((leadingSkipMask >>> t) & 1L) != 0L) {
					long r = FlatLexerTableSupport.scanLeadingRun(data, limit, pos, leadingSkipMask, fastSkipCrFree);
					if (r >= 0L) {
						pos = (int) (r & 0xFFFFFL);
						int ld = (int) (r >>> 40);
						if (ld != 0) {
							curLine += ld;
							lineStartPos = (int) ((r >>> 20) & 0xFFFFFL);
						}
						t = data.charAt(pos);
					}
				}
				else if (leadingHiddenMask != 0L && ((leadingHiddenMask >>> t) & 1L) != 0L) {
					long r = FlatLexerTableSupport.scanLeadingRun(data, limit, pos, leadingHiddenMask, fastHiddenCrFree);
					if (r >= 0L) {
						pos = (int) (r & 0xFFFFFL);
						int ld = (int) (r >>> 40);
						if (ld != 0) {
							curLine += ld;
							lineStartPos = (int) ((r >>> 20) & 0xFFFFFL);
						}
						t = data.charAt(pos);
					}
				}
			}
			if (t >= 128) {
				stopReason = STOP_MISS;
				break;
			}

			int edge = st[t];
			if (edge < -1 && edge >= START_PLAIN_MIN) {
				int col = pos - lineStartPos;
				if (safeCoords ? ((col >>> 10) != 0)
						: (((pos >>> 19) | (curLine >>> 14) | (col >>> 10)) != 0)) {
					stopReason = STOP_OVERFLOW;
					break;
				}
				int lf = edge < START_PLAIN_HORIZ_MIN ? 1 : 0;
				int type = -edge - 2 - (lf != 0 ? (START_PLAIN_LF_BASE - 2) : 0);
				outCompact[outOff++] = (((long) pos) << COMPACT_START_SHIFT)
					| (1L << COMPACT_LEN_SHIFT)
					| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
					| (((long) curLine) << COMPACT_LINE_SHIFT)
					| (col & 0x3FFL);
				pos++;
				curLine += lf;
				lineStartPos += (pos - lineStartPos) & -lf;
				continue;
			}
			if (edge > START_SELF_LOOP_BASE) {
				int s = edge - START_SELF_LOOP_BASE;
				int end = scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
				int nextC = end < limit ? data.charAt(end) : -1;
				if (nextC >= 128) {
					owner.recordFlatMiss(this);
					stopReason = STOP_MISS;
					break;
				}
				int len = end - pos;
				int col = pos - lineStartPos;
				if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
						: (((pos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0)) {
					stopReason = STOP_OVERFLOW;
					break;
				}
				int type = metaArr[s] & META_TYPE_MASK;
				outCompact[outOff++] = (((long) pos) << COMPACT_START_SHIFT)
					| (((long) len) << COMPACT_LEN_SHIFT)
					| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
					| (((long) curLine) << COMPACT_LINE_SHIFT)
					| (col & 0x3FFL);
				pos = end;
				pendingT = nextC;
				continue;
			}

			final int tokenStart = pos;
			final int tokenLine = curLine;
			final int tokenLineStart = lineStartPos;
			int acceptState;
			int acceptPos;
			int acceptLine = curLine;
			int acceptLineStart = lineStartPos;
			if (edge > 0) {
				long walked = (t != '\n' && t != '\r')
					? (direct ? walkDirect(data, limit, pos + 1, edge) : walkCompressed(data, limit, pos + 1, edge))
					: WALK_LINE_BREAK;
				if (walked > 0L) {
					acceptState = (int) walked;
					acceptPos = (int) (walked >>> 32);
				}
				else if (walked == WALK_LINE_BREAK) {
					long ml = FlatLexerTableSupport.walkWithLineBreaks(this, data, limit, tokenStart, edge);
					if (ml < 0L) {
						if (ml == WALK_MISS) {
							owner.recordFlatMiss(this);
							stopReason = STOP_MISS;
						}
						else {
							stopReason = STOP_SLOW;
						}
						break;
					}
					acceptState = (int) (ml & 0x1FFFL);
					acceptPos = (int) ((ml >>> 13) & 0xFFFFFL);
					int ld = (int) (ml >>> 44);
					if (ld != 0) {
						acceptLine = tokenLine + ld;
						acceptLineStart = acceptPos - (int) ((ml >>> 33) & 0x7FFL);
					}
				}
				else {
					if (walked == WALK_MISS) {
						owner.recordFlatMiss(this);
						stopReason = STOP_MISS;
					}
					else {
						stopReason = STOP_SLOW;
					}
					break;
				}
			}
			else if (edge < START_PLAIN_MIN) {
				acceptState = -edge - TERM_NON_PLAIN_BASE;
				acceptPos = pos + 1;
				if ((t == '\n' || t == '\r') && FlatLexerTableSupport.isLineBreak(data, limit, acceptPos, t)) {
					acceptLine = tokenLine + 1;
					acceptLineStart = acceptPos;
				}
			}
			else {
				if (edge == EDGE_MISS) {
					owner.recordFlatMiss(this);
					stopReason = STOP_MISS;
				}
				else {
					stopReason = STOP_SLOW;
				}
				break;
			}

			int accMeta = metaArr[acceptState];
			int kind = (accMeta >>> META_KIND_SHIFT) & META_KIND_MASK;
			if (kind == KIND_PLAIN) {
				int len = acceptPos - tokenStart;
				int col = tokenStart - tokenLineStart;
				if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
						: (((tokenStart >>> 19) | (len >>> 8) | (tokenLine >>> 14) | (col >>> 10)) != 0)) {
					stopReason = STOP_OVERFLOW;
					break;
				}
				int type = accMeta & META_TYPE_MASK;
				outCompact[outOff++] = (((long) tokenStart) << COMPACT_START_SHIFT)
					| (((long) len) << COMPACT_LEN_SHIFT)
					| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
					| (((long) tokenLine) << COMPACT_LINE_SHIFT)
					| (col & 0x3FFL);
				pos = acceptPos;
				curLine = acceptLine;
				lineStartPos = acceptLineStart;
			}
			else {
				long packed = FlatLexerTableSupport.packNonPlain(accMeta, packedParams,
					tokenStart, acceptPos, limit, (((long) tokenLine) << 32) | (tokenLineStart & 0xFFFFFFFFL));
				if (packed == -2L) {
					pos = acceptPos;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
				}
				else if (packed >= 0L) {
					outCompact[outOff++] = packed;
					pos = acceptPos;
					curLine = acceptLine;
					lineStartPos = acceptLineStart;
				}
				else {
					stopReason = (packed == -3L) ? STOP_OVERFLOW : STOP_SLOW;
					break;
				}
			}
		}

		int written = outOff - startOutOff;
		if (written > 0 || pos != startPos) {
			interp.setLine(curLine);
			interp.setCharPositionInLine(pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | (written & 0xFFFFL);
	}
}
