/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * Immutable L1d-resident equivalence-class flat transition table for a warm
 * lexer mode {@link DFA}.
 *
 * <p>Compacts all reachable ASCII ({@code 0..127}) transitions of a lexer mode
 * DFA into primitive arrays ({@code byte[128] charClass}, {@code short[] trans},
 * {@code int[] stateMeta}, {@code long[] selfLo/selfHi}) published atomically
 * via {@link DFA} under JLS &sect;17.5 final-field freeze semantics.</p>
 *
 * <p>Soundness invariants:</p>
 * <ul>
 *   <li>Because lexer {@link DFA} edges are monotonically immutable until
 *       {@link DFA#clear()}, an existing transition in this snapshot can never
 *       become stale; unmaterialized edges encode {@link #EDGE_MISS} and bail
 *       cleanly back to the exact {@link DFAState} runner without advancing
 *       caller position.</li>
 *   <li>Non-ASCII characters ({@code >= 128}), predicated states, complex
 *       {@link LexerActionExecutor} actions (modes, {@code more}, {@code type},
 *       custom actions), no-viable-alt errors, EOF transitions, and compact
 *       64-bit coordinate overflows all bail cleanly before advancing caller
 *       state, preserving 100% behavioral parity with
 *       {@link org.antlr.v4.runtime.atn.LexerATNSimulator}.</li>
 * </ul>
 */
final class FlatLexerTable {

	/**
	 * Maximum flattened states per mode, keeping transition tables L1/L2 bounded
	 * and state identifiers representable in signed {@code short}.
	 */
	static final int MAX_FLAT_STATES = 4096;

	/**
	 * Number of flat-table misses tolerated before triggering a lazy rebuild
	 * when {@link DFA#states} has grown.
	 */
	static final int REBUILD_MISS_THRESHOLD = 64;

	// Edge encodings in trans[]:
	//   0                 -> ATNSimulator.ERROR (terminate match)
	//  -1                 -> MISS (edge unbuilt / predicated / state cap -> bail to exact runner)
	//   1..numStates      -> non-terminal target state id
	//  -2..-(numStates+1) -> ACCEPT_TERMINAL target state (realId = -edge - 1; immediate accept)
	private static final short EDGE_ERROR = 0;
	private static final short EDGE_MISS = -1;

	// Per-state packed metadata in stateMeta[stateId]:
	private static final int META_TYPE_MASK = 0xFFFF;
	private static final int META_KIND_SHIFT = 16;
	private static final int META_KIND_MASK = 7;
	private static final int META_CHANNEL_SHIFT = 20;
	private static final int META_CHANNEL_MASK = 0xFF;

	private static final int KIND_NONE = 0;
	private static final int KIND_PLAIN = 1;
	private static final int KIND_SKIP = 2;
	private static final int KIND_CHANNEL = 3;
	private static final int KIND_SLOW = 4;

	private static final int FLAG_HAS_SELF_LOOP = 1 << 28;
	private static final int FLAG_LF_SELF_LOOP = 1 << 29;
	private static final int FLAG_SEALED_EXIT = 1 << 30;
	private static final int FLAG_EOF_ERROR = 1 << 31;

	// Cursor array layout (caller-owned int[6]):
	//   cursor[0] = pos (in/out)
	//   cursor[1] = curLine (in/out)
	//   cursor[2] = lineStartPos (in/out)
	//   cursor[3] = keepChannel (in: -1 keep all, >= 0 discard off-channel) / stopReason (out)
	//   cursor[4] = eligibility flags (in: bit 0 = skipEligible, bit 1 = hiddenEligible)
	//   cursor[5] = outOffset (in) / lastMatchedStart (out for sync)
	static final int FLAG_SKIP_ELIGIBLE = 1;
	static final int FLAG_HIDDEN_ELIGIBLE = 2;

	static final int STOP_FULL = 0;
	static final int STOP_EOF = 1;
	static final int STOP_MISS = 2;
	static final int STOP_SLOW = 3;
	static final int STOP_OVERFLOW = 4;

	// Compact 64-bit token layout (must match TokenList compact page encoding; sign bit 63 == 0):
	//   bits 44..62 (19): start    [0..524287]
	//   bits 36..43 ( 8): len      [0..255]   (stop = start + len - 1)
	//   bits 26..35 (10): type + 1 [0..1023]  (type in [-1..1022])
	//   bits 24..25 ( 2): channel  [0..3]
	//   bits 10..23 (14): line     [0..16383]
	//   bits  0.. 9 (10): charPos  [0..1023]
	private static final int COMPACT_START_SHIFT = 44;
	private static final int COMPACT_LEN_SHIFT = 36;
	private static final int COMPACT_TYPE_SHIFT = 26;
	private static final int COMPACT_CHANNEL_SHIFT = 24;
	private static final int COMPACT_LINE_SHIFT = 10;

	final DFAState startState;
	final int buildEpoch;
	final int buildStateCount;

	private final byte[] charClass;
	private final int classShift;
	private final short[] trans;
	private final int[] stateMeta;
	private final long[] selfLo;
	private final long[] selfHi;

	private final long fastSkipLo;
	private final boolean fastSkipCrFree;
	private final boolean fastSkipSpaceTabOnly;
	private final long fastHiddenLo;
	private final int fastHiddenChannel;
	private final boolean fastHiddenCrFree;

	/** Best-effort miss counter triggering lazy rebuild once DFA mutations settle. */
	int misses;

	private FlatLexerTable(@NotNull DFAState startState,
						   int buildEpoch,
						   int buildStateCount,
						   @NotNull byte[] charClass,
						   int classShift,
						   @NotNull short[] trans,
						   @NotNull int[] stateMeta,
						   @NotNull long[] selfLo,
						   @NotNull long[] selfHi,
						   long fastSkipLo,
						   boolean fastSkipCrFree,
						   boolean fastSkipSpaceTabOnly,
						   long fastHiddenLo,
						   int fastHiddenChannel,
						   boolean fastHiddenCrFree)
	{
		this.startState = startState;
		this.buildEpoch = buildEpoch;
		this.buildStateCount = buildStateCount;
		this.charClass = charClass;
		this.classShift = classShift;
		this.trans = trans;
		this.stateMeta = stateMeta;
		this.selfLo = selfLo;
		this.selfHi = selfHi;
		this.fastSkipLo = fastSkipLo;
		this.fastSkipCrFree = fastSkipCrFree;
		this.fastSkipSpaceTabOnly = fastSkipSpaceTabOnly;
		this.fastHiddenLo = fastHiddenLo;
		this.fastHiddenChannel = fastHiddenChannel;
		this.fastHiddenCrFree = fastHiddenCrFree;
	}

	/**
	 * Snapshots all reachable ASCII states of lexer mode {@code dfa} rooted at
	 * {@code ds0} into a compact L1d-resident {@link FlatLexerTable}, or returns
	 * {@code null} when {@code ds0} is not eligible for flat execution.
	 *
	 * @param dfa lexer mode DFA being snapshotted
	 * @param ds0 start {@link DFAState} for the lexer mode
	 * @param epoch current {@link DFA#getClearEpoch()} recorded for staleness checks
	 * @return an immutable {@link FlatLexerTable}, or {@code null} if ineligible
	 */
	@Nullable
	static FlatLexerTable build(@NotNull DFA dfa, @NotNull DFAState ds0, int epoch) {
		if (ds0.isAcceptState() || ds0.predicates != null || !ds0.isStaticLexerStart()) {
			return null;
		}
		final int stateSnapshot = dfa.states.size();
		final IdentityHashMap<DFAState, Integer> idMap = new IdentityHashMap<>(
			Math.max(16, Math.min(stateSnapshot * 2, MAX_FLAT_STATES * 2)));
		final DFAState[] queue = collectReachableStates(ds0, stateSnapshot, idMap);
		final int numStates = idMap.size();

		final int[] meta = new int[numStates + 1];
		final long[] sLo = new long[numStates + 1];
		final long[] sHi = new long[numStates + 1];
		final short[] raw = buildRawTransitions(queue, numStates, idMap, meta, sLo, sHi);

		final byte[] cClass = new byte[128];
		final int[] shiftOut = new int[1];
		final short[] compactTrans = compressTransitions(raw, numStates, cClass, shiftOut);

		long skipLo = dfa.getFastSkipLoWithLf();
		if (dfa.hasFastSkipCrSelfLoops()) {
			skipLo |= (1L << '\r');
		}
		long hiddenLo = dfa.getFastHiddenLoWithLf();
		if (dfa.hasFastHiddenCrSelfLoops()) {
			hiddenLo |= (1L << '\r');
		}
		return new FlatLexerTable(
			ds0, epoch, stateSnapshot, cClass, shiftOut[0], compactTrans, meta, sLo, sHi,
			skipLo, dfa.isFastSkipCrFree(), ds0.hasFastSkipSpaceTabOnly(),
			hiddenLo, dfa.getFastHiddenChannel(), dfa.isFastHiddenCrFree());
	}

	private static DFAState[] collectReachableStates(@NotNull DFAState ds0,
													 int stateSnapshot,
													 @NotNull IdentityHashMap<DFAState, Integer> idMap)
	{
		DFAState[] queue = new DFAState[Math.min(Math.max(32, stateSnapshot + 8), MAX_FLAT_STATES + 1)];
		int numStates = 1;
		queue[1] = ds0;
		idMap.put(ds0, Integer.valueOf(1));
		for (int id = 1; id <= numStates; id++) {
			DFAState s = queue[id];
			if (s.predicates != null) {
				continue;
			}
			for (int c = 0; c < 128; c++) {
				DFAState target = s.getLexerTarget(c);
				if (target == null || target == ATNSimulator.ERROR || target.predicates != null) {
					continue;
				}
				if (!idMap.containsKey(target) && numStates < MAX_FLAT_STATES) {
					int nextId = ++numStates;
					if (nextId >= queue.length) {
						queue = Arrays.copyOf(queue, Math.min(MAX_FLAT_STATES + 1, queue.length << 1));
					}
					queue[nextId] = target;
					idMap.put(target, Integer.valueOf(nextId));
				}
			}
		}
		return queue;
	}

	private static short[] buildRawTransitions(@NotNull DFAState[] queue,
											   int numStates,
											   @NotNull IdentityHashMap<DFAState, Integer> idMap,
											   @NotNull int[] meta,
											   @NotNull long[] sLo,
											   @NotNull long[] sHi)
	{
		final boolean[] terminal = new boolean[numStates + 1];
		for (int id = 1; id <= numStates; id++) {
			DFAState s = queue[id];
			int m = classifyAcceptState(s);
			int kind = (m >>> META_KIND_SHIFT) & META_KIND_MASK;
			if (kind != KIND_NONE && kind != KIND_SLOW && s.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
				terminal[id] = true;
				m |= FLAG_EOF_ERROR;
			}
			meta[id] = m;
		}
		final short[] raw = new short[(numStates + 1) << 7];
		for (int id = 1; id <= numStates; id++) {
			DFAState s = queue[id];
			int row = id << 7;
			if (s.predicates != null) {
				Arrays.fill(raw, row, row + 128, EDGE_MISS);
				continue;
			}
			if (terminal[id]) {
				continue;
			}
			DFAState.AsciiSelfLoopSnapshot snap = s.getAsciiSelfLoopSnapshot();
			long lo = snap.lo | snap.staticLo;
			long hi = snap.hi | snap.staticHi;
			boolean lfLoop = snap.lfSelfLoop;
			boolean sealed = snap.sealed;
			boolean hasNonSelfEdge = false;
			boolean allNonSelfError = true;
			for (int c = 0; c < 128; c++) {
				DFAState target = s.getLexerTarget(c);
				if (target == ATNSimulator.ERROR) {
					raw[row | c] = EDGE_ERROR;
				}
				else if (target != null) {
					if (target == s) {
						raw[row | c] = (short) id;
						if (c == '\n') {
							lfLoop = true;
						}
						else if (c != '\r') {
							if (c < 64) {
								lo |= (1L << c);
							}
							else {
								hi |= (1L << (c - 64));
							}
						}
					}
					else {
						hasNonSelfEdge = true;
						allNonSelfError = false;
						Integer tid = idMap.get(target);
						if (tid == null) {
							raw[row | c] = EDGE_MISS;
						}
						else {
							int tId = tid.intValue();
							raw[row | c] = terminal[tId] ? (short) -(tId + 1) : (short) tId;
						}
					}
				}
				else if (isInSelfLoop(c, lo, hi, lfLoop)) {
					raw[row | c] = (short) id;
				}
				else if (sealed) {
					raw[row | c] = EDGE_ERROR;
				}
				else {
					raw[row | c] = EDGE_MISS;
					allNonSelfError = false;
				}
			}
			sLo[id] = lo;
			sHi[id] = hi;
			int m = meta[id];
			if (sealed) {
				m |= FLAG_EOF_ERROR;
			}
			if ((lo | hi) != 0L || lfLoop) {
				m |= FLAG_HAS_SELF_LOOP;
				if (lfLoop) {
					m |= FLAG_LF_SELF_LOOP;
				}
				if (sealed && allNonSelfError && !hasNonSelfEdge) {
					m |= FLAG_SEALED_EXIT;
				}
			}
			meta[id] = m;
		}
		return raw;
	}

	private static short[] compressTransitions(@NotNull short[] raw,
											   int numStates,
											   @NotNull byte[] cClass,
											   @NotNull int[] shiftOut)
	{
		final int[] repChar = new int[128];
		final int[] colHash = new int[128];
		int numClasses = 0;
		for (int c = 0; c < 128; c++) {
			int h = 1;
			for (int id = 1; id <= numStates; id++) {
				h = 31 * h + raw[(id << 7) | c];
			}
			colHash[c] = h;
			int found = -1;
			for (int cls = 0; cls < numClasses; cls++) {
				int rep = repChar[cls];
				if (colHash[rep] == h && columnsEqual(raw, numStates, rep, c)) {
					found = cls;
					break;
				}
			}
			if (found < 0) {
				found = numClasses;
				repChar[numClasses++] = c;
			}
			cClass[c] = (byte) found;
		}
		int shift = 0;
		while ((1 << shift) < numClasses) {
			shift++;
		}
		shiftOut[0] = shift;
		final short[] compactTrans = new short[(numStates + 1) << shift];
		for (int id = 1; id <= numStates; id++) {
			int dstRow = id << shift;
			int srcRow = id << 7;
			for (int cls = 0; cls < numClasses; cls++) {
				compactTrans[dstRow | cls] = raw[srcRow | repChar[cls]];
			}
		}
		return compactTrans;
	}

	private static boolean isInSelfLoop(int c, long lo, long hi, boolean lfLoop) {
		if (c == '\n') {
			return lfLoop;
		}
		if (c == '\r') {
			return false;
		}
		return ((((c < 64 ? lo : hi) >>> c) & 1L) != 0L);
	}

	private static boolean columnsEqual(short[] raw, int numStates, int c1, int c2) {
		for (int id = 1; id <= numStates; id++) {
			int row = id << 7;
			if (raw[row | c1] != raw[row | c2]) {
				return false;
			}
		}
		return true;
	}

	private static int classifyAcceptState(@NotNull DFAState s) {
		if (!s.isAcceptState()) {
			return KIND_NONE;
		}
		int pred = s.getPrediction();
		if (pred < 1 || pred > 65535) {
			return KIND_SLOW << META_KIND_SHIFT;
		}
		LexerActionExecutor exec = s.getLexerActionExecutor();
		if (exec == null) {
			return (KIND_PLAIN << META_KIND_SHIFT) | pred;
		}
		LexerAction[] actions = exec.getLexerActions();
		if (actions != null && actions.length == 1) {
			LexerAction a = actions[0];
			if (a instanceof LexerSkipAction) {
				return (KIND_SKIP << META_KIND_SHIFT) | pred;
			}
			if (a instanceof LexerChannelAction) {
				int ch = ((LexerChannelAction) a).getChannel();
				if ((ch & ~0xFF) == 0) {
					return (ch << META_CHANNEL_SHIFT) | (KIND_CHANNEL << META_KIND_SHIFT) | pred;
				}
			}
		}
		return KIND_SLOW << META_KIND_SHIFT;
	}

	private static boolean isLineBreak(@NotNull String data, int limit, int nextIdx, int ch) {
		return ch == '\n' || (ch == '\r' && (nextIdx >= limit || data.charAt(nextIdx) != '\n'));
	}

	private void recordMiss(@NotNull DFA dfa) {
		int m = misses;
		if (m < REBUILD_MISS_THRESHOLD) {
			misses = m + 1;
			return;
		}
		if (dfa.states.size() > buildStateCount) {
			dfa.invalidateFlatLexerIfSame(this);
		}
	}

	/**
	 * Scans up to {@code outLimit - cursor[5]} compact 64-bit tokens directly
	 * from BMP {@link String} {@code data} into {@code outCompact}, keeping all
	 * position/line/column state in local registers and skipping {@code -> skip}
	 * and discarded off-channel tokens in place.
	 *
	 * @param dfa owning lexer mode DFA (notified on repeated table misses)
	 * @param data BMP character source string
	 * @param limit exclusive end offset in {@code data}
	 * @param outCompact caller-owned destination array for packed 64-bit token records
	 * @param outLimit exclusive end slot in {@code outCompact}
	 * @param cursor caller-owned 6-element state vector updated on return
	 * @return number of compact token records written to {@code outCompact}
	 */
	int scanBatch(@NotNull DFA dfa,
				  @NotNull String data,
				  int limit,
				  @NotNull long[] outCompact,
				  int outLimit,
				  @NotNull int[] cursor)
	{
		final byte[] cClass = this.charClass;
		final int shift = this.classShift;
		final short[] tr = this.trans;
		final int[] metaArr = this.stateMeta;
		final long[] sLo = this.selfLo;
		final long[] sHi = this.selfHi;

		int pos = cursor[0];
		int curLine = cursor[1];
		int lineStartPos = cursor[2];
		final int keepChannel = cursor[3];
		final int flags = cursor[4];
		final boolean skipEligible = (flags & FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = (flags & FLAG_HIDDEN_ELIGIBLE) != 0;
		final int startOutOff = cursor[5];
		int outOff = startOutOff;
		int stopReason = STOP_FULL;

		final long leadingSkipMask = skipEligible ? this.fastSkipLo : 0L;
		final boolean leadingSpaceTabOnly = skipEligible && this.fastSkipSpaceTabOnly;
		final long leadingHiddenMask = (keepChannel >= 0 && hiddenEligible
			&& this.fastHiddenChannel >= 0 && this.fastHiddenChannel != keepChannel)
			? this.fastHiddenLo : 0L;

		while (outOff < outLimit) {
			if (pos >= limit) {
				stopReason = STOP_EOF;
				break;
			}
			int t = data.charAt(pos);
			if (t < 64) {
				if (leadingSpaceTabOnly && (t == ' ' || t == '\t')) {
					int p = pos + 1;
					while (p < limit) {
						int c = data.charAt(p);
						if (c != ' ' && c != '\t') {
							if (c < 128) {
								pos = p;
								t = c;
							}
							break;
						}
						p++;
					}
				}
				else if (leadingSkipMask != 0L && ((leadingSkipMask >>> t) & 1L) != 0L) {
					cursor[1] = curLine;
					cursor[2] = lineStartPos;
					int p = scanLeadingRun(data, limit, pos, leadingSkipMask, fastSkipCrFree, cursor);
					if (p >= 0) {
						pos = p;
						curLine = cursor[1];
						lineStartPos = cursor[2];
						t = data.charAt(pos);
					}
				}
				else if (leadingHiddenMask != 0L && ((leadingHiddenMask >>> t) & 1L) != 0L) {
					cursor[1] = curLine;
					cursor[2] = lineStartPos;
					int p = scanLeadingRun(data, limit, pos, leadingHiddenMask, fastHiddenCrFree, cursor);
					if (p >= 0) {
						pos = p;
						curLine = cursor[1];
						lineStartPos = cursor[2];
						t = data.charAt(pos);
					}
				}
			}
			if (t >= 128) {
				stopReason = STOP_MISS;
				break;
			}

			final int tokenStart = pos;
			final int tokenLine = curLine;
			final int tokenLineStart = lineStartPos;

			// First transition directly from start state 1.
			int edge = tr[(1 << shift) | (cClass[t] & 0xFF)];
			int acceptState;
			int acceptPos;
			int acceptLine;
			int acceptLineStart;
			if (edge <= -2) {
				// Fast path: 1-char ACCEPT_TERMINAL token (punctuation/operators).
				acceptState = -edge - 1;
				pos++;
				if (t <= '\r' && isLineBreak(data, limit, pos, t)) {
					curLine++;
					lineStartPos = pos;
				}
				acceptPos = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
			}
			else if (edge <= 0) {
				if (edge == EDGE_MISS) {
					recordMiss(dfa);
					stopReason = STOP_MISS;
				}
				else {
					stopReason = STOP_SLOW;
				}
				break;
			}
			else {
				// Multi-char DFA walk starting at state = edge.
				acceptState = 0;
				acceptPos = pos;
				acceptLine = curLine;
				acceptLineStart = lineStartPos;
				int s = edge;
				boolean bailed = false;

				while (true) {
					if (t > '\r') {
						pos++;
						int m = metaArr[s];
						if ((m & FLAG_HAS_SELF_LOOP) != 0) {
							long lo = sLo[s];
							long hi = sHi[s];
							int nextT = IntStream.EOF;
							while (pos < limit) {
								int c = data.charAt(pos);
								if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
									nextT = c;
									break;
								}
								pos++;
							}
							if ((m & FLAG_LF_SELF_LOOP) != 0 && nextT == '\n') {
								cursor[1] = curLine;
								cursor[2] = lineStartPos;
								pos = advanceLfSelfLoop(data, limit, pos, lo, hi, cursor);
								curLine = cursor[1];
								lineStartPos = cursor[2];
								nextT = pos < limit ? data.charAt(pos) : IntStream.EOF;
							}
							t = nextT;
							if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
								acceptState = s;
								acceptPos = pos;
								acceptLine = curLine;
								acceptLineStart = lineStartPos;
								if ((m & FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
									// Either non-CR ASCII exit (guaranteed ERROR) or EOF (guaranteed FLAG_EOF_ERROR).
									break;
								}
							}
						}
						else {
							if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
								acceptState = s;
								acceptPos = pos;
								acceptLine = curLine;
								acceptLineStart = lineStartPos;
							}
							t = pos < limit ? data.charAt(pos) : IntStream.EOF;
						}
					}
					else {
						pos++;
						if (isLineBreak(data, limit, pos, t)) {
							curLine++;
							lineStartPos = pos;
						}
						int m = metaArr[s];
						if ((m & (META_KIND_MASK << META_KIND_SHIFT)) != 0) {
							acceptState = s;
							acceptPos = pos;
							acceptLine = curLine;
							acceptLineStart = lineStartPos;
						}
						t = pos < limit ? data.charAt(pos) : IntStream.EOF;
					}

					if (t < 0) {
						if ((metaArr[s] & FLAG_EOF_ERROR) == 0) {
							bailed = true;
							stopReason = STOP_MISS;
						}
						break;
					}
					if (t >= 128) {
						bailed = true;
						stopReason = STOP_MISS;
						break;
					}
					int next = tr[(s << shift) | (cClass[t] & 0xFF)];
					if (next > 0) {
						s = next;
						continue;
					}
					if (next == EDGE_ERROR) {
						break;
					}
					if (next <= -2) {
						acceptState = -next - 1;
						pos++;
						if (t <= '\r' && isLineBreak(data, limit, pos, t)) {
							curLine++;
							lineStartPos = pos;
						}
						acceptPos = pos;
						acceptLine = curLine;
						acceptLineStart = lineStartPos;
						break;
					}
					recordMiss(dfa);
					bailed = true;
					stopReason = STOP_MISS;
					break;
				}

				if (bailed || acceptState == 0) {
					pos = tokenStart;
					curLine = tokenLine;
					lineStartPos = tokenLineStart;
					if (!bailed) {
						stopReason = STOP_SLOW;
					}
					break;
				}
			}

			int accMeta = metaArr[acceptState];
			int kind = (accMeta >>> META_KIND_SHIFT) & META_KIND_MASK;
			if (kind == KIND_PLAIN) {
				int type = accMeta & META_TYPE_MASK;
				int len = acceptPos - tokenStart;
				int col = tokenStart - tokenLineStart;
				if (((tokenStart >>> 19) | (len >>> 8) | ((type + 1) >>> 10) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
					pos = tokenStart;
					curLine = tokenLine;
					lineStartPos = tokenLineStart;
					stopReason = STOP_OVERFLOW;
					break;
				}
				outCompact[outOff++] = (((long) tokenStart) << COMPACT_START_SHIFT)
					| (((long) len) << COMPACT_LEN_SHIFT)
					| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
					| (((long) tokenLine) << COMPACT_LINE_SHIFT)
					| (col & 0x3FFL);
				pos = acceptPos;
				curLine = acceptLine;
				lineStartPos = acceptLineStart;
			}
			else if (kind == KIND_SKIP) {
				if (!skipEligible || acceptPos <= tokenStart || acceptPos >= limit) {
					pos = tokenStart;
					curLine = tokenLine;
					lineStartPos = tokenLineStart;
					stopReason = STOP_SLOW;
					break;
				}
				pos = acceptPos;
				curLine = acceptLine;
				lineStartPos = acceptLineStart;
			}
			else if (kind == KIND_CHANNEL) {
				long packed = tryPackChannel(accMeta, keepChannel, hiddenEligible, tokenStart, acceptPos, limit, tokenLine, tokenLineStart);
				if (packed == -2L) {
					// Discarded off-channel token in place.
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
					pos = tokenStart;
					curLine = tokenLine;
					lineStartPos = tokenLineStart;
					stopReason = (packed == -3L) ? STOP_OVERFLOW : STOP_SLOW;
					break;
				}
			}
			else {
				pos = tokenStart;
				curLine = tokenLine;
				lineStartPos = tokenLineStart;
				stopReason = STOP_SLOW;
				break;
			}
		}

		cursor[0] = pos;
		cursor[1] = curLine;
		cursor[2] = lineStartPos;
		cursor[3] = stopReason;
		cursor[5] = outOff;
		return outOff - startOutOff;
	}

	/**
	 * Outlined multi-line LF self-loop continuation keeping {@link #scanBatch}
	 * compact for HotSpot C2 register allocation.
	 */
	private static int advanceLfSelfLoop(@NotNull String data,
										 int limit,
										 int pos,
										 long lo,
										 long hi,
										 @NotNull int[] cursor)
	{
		int curLine = cursor[1];
		int lineStartPos;
		int nextT;
		do {
			pos++;
			curLine++;
			lineStartPos = pos;
			nextT = IntStream.EOF;
			while (pos < limit) {
				int c = data.charAt(pos);
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					nextT = c;
					break;
				}
				pos++;
			}
		} while (nextT == '\n');
		cursor[1] = curLine;
		cursor[2] = lineStartPos;
		return pos;
	}

	/**
	 * Outlined {@code -> channel(c)} classification: returns {@code >= 0L} compact
	 * record to emit, {@code -2L} to discard in place, {@code -3L} on compact
	 * coordinate overflow, or {@code -1L} to bail to the slow runner.
	 */
	private static long tryPackChannel(int accMeta, int keepChannel, boolean hiddenEligible,
									   int tokenStart, int acceptPos, int limit,
									   int tokenLine, int tokenLineStart)
	{
		if (!hiddenEligible) {
			return -1L;
		}
		int ch = (accMeta >>> META_CHANNEL_SHIFT) & META_CHANNEL_MASK;
		if (keepChannel >= 0 && ch != keepChannel) {
			return (acceptPos > tokenStart && acceptPos < limit) ? -2L : -1L;
		}
		int type = accMeta & META_TYPE_MASK;
		int len = acceptPos - tokenStart;
		int col = tokenStart - tokenLineStart;
		if (((tokenStart >>> 19) | (len >>> 8) | ((type + 1) >>> 10)
				| (ch >>> 2) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
			return -3L;
		}
		return (((long) tokenStart) << COMPACT_START_SHIFT)
			| (((long) len) << COMPACT_LEN_SHIFT)
			| (((long) (type + 1)) << COMPACT_TYPE_SHIFT)
			| (((long) ch) << COMPACT_CHANNEL_SHIFT)
			| (((long) tokenLine) << COMPACT_LINE_SHIFT)
			| (col & 0x3FFL);
	}

	private static int scanLeadingRun(@NotNull String data,
									  int limit,
									  int pos,
									  long maskLo,
									  boolean crFree,
									  @NotNull int[] cursor)
	{
		int t = data.charAt(pos);
		int scanLine = cursor[1];
		int scanLineStart = cursor[2];
		if (t < ' ' && isLineBreak(data, limit, pos + 1, t)) {
			scanLine++;
			scanLineStart = pos + 1;
		}
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c < 128 && (c != '\r' || crFree)) {
					cursor[1] = scanLine;
					cursor[2] = scanLineStart;
					return p;
				}
				return -1;
			}
			if (c < ' ' && isLineBreak(data, limit, p + 1, c)) {
				scanLine++;
				scanLineStart = p + 1;
			}
			p++;
		}
		return -1;
	}
}
