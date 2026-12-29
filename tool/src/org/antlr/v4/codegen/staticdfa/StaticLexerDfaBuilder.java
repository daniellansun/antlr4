/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerActionType;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.OrderedATNConfigSet;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Clean-room tool-side AOT static ASCII lexer DFA builder ({@code -static-lexer-dfa},
 * {@code EF9}).
 *
 * <p>Performs keyword factoring via {@code LexerKeywordTable} strictly before
 * subset construction, partitions ASCII {@code 0..127} by unique active
 * transition bitmask (keeping {@code '\n'} and {@code '\r'} as singletons and
 * tracking {@code Token.EOF} error safety per state), escapes predicates,
 * recursive fragments, position-dependent custom actions, and budget overflows
 * cleanly as {@code EDGE_MISS (-1)}, minimizes via
 * {@link StaticLexerDfaMinimizer}, and encodes into 4-aligned
 * {@code 65,532}-byte Base64 segments.</p>
 *
 * @since 4.13.2.25
 */
public final class StaticLexerDfaBuilder {

	private static final int ALPHA = 128;
	private static final int MAX_MODE_STATES = 4096;
	private static final int MAX_CONTEXT_DEPTH = 32;
	private static final int MAX_CLOSURE_STEPS = 500_000;

	// Constants mirroring FlatLexerTable (kept in lockstep, verified by unit tests)
	private static final short EDGE_ERROR = 0;
	private static final short EDGE_MISS = -1;
	private static final int META_TYPE_MASK = 0xFFFF;
	private static final int META_KIND_SHIFT = 16;
	private static final int META_CHANNEL_SHIFT = 20;
	private static final int META_CHANNEL_MASK = 0xFF;
	private static final int FLAG_CR_SELF_LOOP = 1 << 19;
	private static final int FLAG_HAS_SELF_LOOP = 1 << 28;
	private static final int FLAG_LF_SELF_LOOP = 1 << 29;
	private static final int FLAG_SEALED_EXIT = 1 << 30;
	private static final int FLAG_EOF_ERROR = 1 << 31;
	private static final int KIND_NONE = 0;
	private static final int KIND_PLAIN = 1;
	private static final int KIND_SKIP = 2;
	private static final int KIND_CHANNEL = 3;
	private static final int KIND_SLOW = 4;
	private static final int KIND_PLAIN_KEYWORD = 5;
	private static final int MAX_START_PLAIN_TYPE = 1022;
	private static final int START_PLAIN_LF_BASE = 1025;
	private static final int TERM_NON_PLAIN_BASE = 2048;
	private static final int START_SELF_LOOP_BASE = 4096;
	private static final int MAX_DIRECT_STATES = 126;

	private StaticLexerDfaBuilder() {
	}

	private static final class BuildState {
		final int id; // 1-based
		final ATNConfigSet configs;
		final short[] edges = new short[ALPHA];
		final int meta;
		final int actionSig;
		final boolean nonAsciiAllError;
		final boolean eofError;
		boolean terminal;

		BuildState(int id, ATNConfigSet configs, int meta, int actionSig, boolean nonAsciiAllError, boolean eofError) {
			this.id = id;
			this.configs = configs;
			this.meta = meta;
			this.actionSig = actionSig;
			this.nonAsciiAllError = nonAsciiAllError;
			this.eofError = eofError;
		}
	}

	private static final class ClosureBudget {
		int steps;
		boolean escaped;
	}

	/**
	 * Builds and Base64-encodes AOT static ASCII lexer DFA tables for all
	 * eligible modes of {@code atn}, or returns {@code null} if no mode is
	 * eligible or fits within {@link StaticDfaEncoder#MAX_BLOB_BYTES}.
	 *
	 * @param atn deserialized runtime lexer ATN
	 * @return Base64-encoded segments within {@link StaticDfaEncoder#MAX_BLOB_BYTES}, or {@code null}
	 * @since 4.13.2.25
	 */
	public static List<String> buildEncodedSegments(ATN atn) {
		if (atn == null || atn.grammarType != ATNType.LEXER
				|| atn.modeToStartState == null || atn.modeToStartState.isEmpty()
				|| atn.maxTokenType > META_TYPE_MASK) {
			return null;
		}
		int numModes = atn.modeToStartState.size();
		byte[][] modePayloads = new byte[numModes][];
		int eligibleCount = 0;
		for (int m = 0; m < numModes; m++) {
			byte[] payload = buildModePayload(atn, m);
			if (payload != null && payload.length <= StaticDfaEncoder.MAX_BLOB_BYTES) {
				modePayloads[m] = payload;
				eligibleCount++;
			}
		}
		if (eligibleCount == 0) {
			return null;
		}
		StaticDfaEncoder enc = new StaticDfaEncoder(4096);
		enc.writeByte(0x41); // 'A'
		enc.writeByte(0x4C); // 'L'
		enc.writeByte(1);    // version 1
		enc.writeUInt(numModes);
		for (int m = 0; m < numModes; m++) {
			if (modePayloads[m] == null) {
				enc.writeByte(0);
			}
			else {
				enc.writeByte(1);
				enc.writeBytes(modePayloads[m], 0, modePayloads[m].length);
			}
		}
		return StaticDfaEncoder.toBase64Segments(enc.toByteArray());
	}

	private static byte[] buildModePayload(ATN atn, int mode) {
		TokensStartState modeStart = atn.modeToStartState.get(mode);
		if (modeStart == null) {
			return null;
		}
		LexerKeywordTable kwTable = LexerKeywordTable.get(atn, mode);
		int keywordIdType = kwTable != null ? kwTable.getIdentifierType() : -1;

		ClosureBudget budget = new ClosureBudget();
		ATNConfigSet s0Configs = computeStartConfigs(atn, modeStart, kwTable, budget);
		if (s0Configs == null || s0Configs.isEmpty() || budget.escaped) {
			return null;
		}
		int s0Meta = classifyAccept(atn, s0Configs, keywordIdType, new int[1]);
		if (((s0Meta >>> META_KIND_SHIFT) & 0x7) != KIND_NONE) {
			// Start state must never be accepting
			return null;
		}

		Map<ATNConfigSet, BuildState> stateMap = new HashMap<ATNConfigSet, BuildState>(64);
		List<BuildState> stateList = new ArrayList<BuildState>(64);
		Map<LexerActionExecutor, Integer> actionSigMap = new HashMap<LexerActionExecutor, Integer>();
		int[] sigOut = new int[1];

		boolean s0NonAsciiErr = isNonAsciiAllError(s0Configs);
		boolean s0EofErr = isEofError(s0Configs);
		BuildState s0 = new BuildState(1, s0Configs, s0Meta, 0, s0NonAsciiErr, s0EofErr);
		stateMap.put(s0Configs, s0);
		stateList.add(s0);

		for (int qi = 0; qi < stateList.size(); qi++) {
			BuildState cur = stateList.get(qi);
			// Unique-mask interval partitioning over ASCII 0..127 (keep \n and \r singletons)
			int[] charClassRep = new int[ALPHA];
			int[] charToPart = new int[ALPHA];
			int numParts = partitionActiveAscii(cur.configs, charClassRep, charToPart);

			short[] partEdge = new short[numParts];
			for (int p = 0; p < numParts; p++) {
				int repChar = charClassRep[p];
				budget.escaped = false;
				ATNConfigSet reach = computeReachable(atn, cur.configs, repChar, budget);
				if (budget.escaped) {
					partEdge[p] = EDGE_MISS;
				}
				else if (reach == null || reach.isEmpty()) {
					partEdge[p] = EDGE_ERROR;
				}
				else {
					BuildState target = stateMap.get(reach);
					if (target == null) {
						if (stateList.size() >= MAX_MODE_STATES) {
							partEdge[p] = EDGE_MISS;
							continue;
						}
						int m = classifyAccept(atn, reach, keywordIdType, sigOut, actionSigMap);
						int tId = stateList.size() + 1;
						target = new BuildState(tId, reach, m, sigOut[0], isNonAsciiAllError(reach), isEofError(reach));
						stateMap.put(reach, target);
						stateList.add(target);
					}
					partEdge[p] = (short) target.id;
				}
			}
			for (int c = 0; c < ALPHA; c++) {
				cur.edges[c] = partEdge[charToPart[c]];
			}
		}

		// Partition non-terminal (1..numNonTerm) vs terminal (numNonTerm+1..numStates)
		int total = stateList.size();
		int numNonTerm = 0;
		for (int i = 0; i < total; i++) {
			BuildState st = stateList.get(i);
			int kind = (st.meta >>> META_KIND_SHIFT) & 0x7;
			boolean isTerm = (st.id != 1) && kind != KIND_NONE && kind != KIND_SLOW
				&& st.eofError && st.nonAsciiAllError && allAsciiEdgesError(st.edges);
			st.terminal = isTerm;
			if (!isTerm) {
				numNonTerm++;
			}
		}
		if (numNonTerm < 1) {
			return null;
		}
		int[] remap = new int[total + 1];
		int nextNT = 1;
		int nextT = numNonTerm + 1;
		for (int i = 0; i < total; i++) {
			BuildState st = stateList.get(i);
			remap[st.id] = st.terminal ? nextT++ : nextNT++;
		}

		short[] raw = new short[(numNonTerm + 1) << 7];
		int[] meta = new int[total + 1];
		int[] actionSigs = new int[total + 1];
		boolean[] nonAsciiAllErr = new boolean[numNonTerm + 1];
		for (int i = 0; i < total; i++) {
			BuildState st = stateList.get(i);
			int nid = remap[st.id];
			int m = st.meta;
			if (st.eofError) {
				m |= FLAG_EOF_ERROR;
			}
			meta[nid] = m;
			actionSigs[nid] = st.actionSig;
			if (!st.terminal) {
				nonAsciiAllErr[nid] = st.nonAsciiAllError;
				int dstRow = nid << 7;
				for (int c = 0; c < ALPHA; c++) {
					short e = st.edges[c];
					if (e > 0) {
						int tid = remap[e];
						raw[dstRow | c] = tid > numNonTerm ? (short) -(tid + 1) : (short) tid;
					}
					else {
						raw[dstRow | c] = e;
					}
				}
			}
		}

		// Hopcroft minimize
		StaticLexerDfaMinimizer.Result min = StaticLexerDfaMinimizer.minimize(
			raw, meta, actionSigs, nonAsciiAllErr, numNonTerm, total);
		raw = min.raw;
		meta = min.meta;
		nonAsciiAllErr = min.nonAsciiAllError;
		numNonTerm = min.numNonTerminal;
		total = min.numStates;

		// Compute self-loop masks and metadata flags
		long[] selfMasks = new long[(numNonTerm + 1) << 1];
		for (int s = 1; s <= numNonTerm; s++) {
			int row = s << 7;
			long lo = 0L;
			long hi = 0L;
			boolean lfLoop = false;
			boolean crLoop = false;
			boolean allNonSelfErr = true;
			for (int c = 0; c < ALPHA; c++) {
				short e = raw[row | c];
				if (e == s) {
					if (c == '\n') lfLoop = true;
					else if (c == '\r') crLoop = true;
					else if (c < 64) lo |= (1L << c);
					else hi |= (1L << (c - 64));
				}
				else if (e != EDGE_ERROR) {
					allNonSelfErr = false;
				}
			}
			selfMasks[s << 1] = lo;
			selfMasks[(s << 1) | 1] = hi;
			int m = meta[s];
			if ((lo | hi) != 0L || lfLoop || crLoop) {
				m |= FLAG_HAS_SELF_LOOP;
				if (lfLoop) m |= FLAG_LF_SELF_LOOP;
				if (crLoop) m |= FLAG_CR_SELF_LOOP;
				if ((m & FLAG_EOF_ERROR) != 0 && !lfLoop && !crLoop && allNonSelfErr && nonAsciiAllErr[s]
						&& raw[row | '\r'] == EDGE_ERROR && raw[row | '\n'] == EDGE_ERROR) {
					m |= FLAG_SEALED_EXIT;
				}
			}
			meta[s] = m;
		}

		// Compute fastSkipLo / fastHiddenLo directly from minimized start row 1
		long[] fastInfo = computeFastSkipAndHidden(raw, meta, nonAsciiAllErr);
		long fastSkipLo = fastInfo[0];
		boolean fastSkipCrFree = fastInfo[1] != 0L;
		boolean fastSkipSpaceTabOnly = fastSkipCrFree && fastSkipLo == ((1L << ' ') | (1L << '\t'));
		long fastHiddenLo = fastInfo[2];
		int fastHiddenChannel = (int) fastInfo[3];
		boolean fastHiddenCrFree = fastInfo[4] != 0L;
		int fastHiddenEmitWord = (int) fastInfo[5];

		short[] startTrans = buildStartDispatch(raw, meta);

		// Encode mode payload
		StaticDfaEncoder enc = new StaticDfaEncoder(1024);
		enc.writeUInt(numNonTerm);
		enc.writeUInt(total);
		int flagsByte = (fastSkipCrFree ? 1 : 0) | (fastSkipSpaceTabOnly ? 2 : 0) | (fastHiddenCrFree ? 4 : 0);
		enc.writeByte(flagsByte);
		enc.writeSInt(fastHiddenChannel);
		enc.writeUInt(fastHiddenEmitWord);
		enc.writeULong(fastSkipLo);
		enc.writeULong(fastHiddenLo);
		for (int s = 1; s <= total; s++) {
			enc.writeUInt(meta[s]);
		}
		for (int s = 1; s <= numNonTerm; s++) {
			if ((meta[s] & FLAG_HAS_SELF_LOOP) != 0) {
				enc.writeULong(selfMasks[s << 1]);
				enc.writeULong(selfMasks[(s << 1) | 1]);
			}
		}
		for (int c = 0; c < ALPHA; c++) {
			enc.writeSInt(startTrans[c]);
		}
		boolean useDirect = numNonTerm <= MAX_DIRECT_STATES && total <= MAX_DIRECT_STATES;
		if (useDirect) {
			enc.writeByte(1);
			byte[] direct = new byte[numNonTerm << 7];
			for (int s = 1; s <= numNonTerm; s++) {
				int src = s << 7;
				int dst = (s - 1) << 7;
				for (int c = 0; c < ALPHA; c++) {
					direct[dst | c] = (byte) raw[src | c];
				}
			}
			enc.writeBytes(direct, 0, direct.length);
		}
		else {
			enc.writeByte(0);
			byte[] cClass = new byte[ALPHA];
			int[] repChar = new int[ALPHA];
			int numClasses = compressColumns(raw, numNonTerm, cClass, repChar);
			int shift = 0;
			while ((1 << shift) < numClasses) {
				shift++;
			}
			enc.writeUInt(shift);
			enc.writeUInt(numClasses);
			enc.writeBytes(cClass, 0, ALPHA);
			for (int s = 1; s <= numNonTerm; s++) {
				int src = s << 7;
				for (int cls = 0; cls < numClasses; cls++) {
					enc.writeSInt(raw[src | repChar[cls]]);
				}
			}
		}
		return enc.toByteArray();
	}

	private static ATNConfigSet computeStartConfigs(ATN atn, TokensStartState start,
													LexerKeywordTable kwTable, ClosureBudget budget)
	{
		OrderedATNConfigSet configs = new OrderedATNConfigSet();
		HashSet<ATNConfig> visited = new HashSet<ATNConfig>();
		int nAlts = start.getNumberOfTransitions();
		for (int i = 0; i < nAlts; i++) {
			if (kwTable != null && kwTable.isSuppressedAlt(i)) {
				continue;
			}
			ATNState target = start.transition(i).target;
			ATNConfig c = ATNConfig.create(target, i + 1, PredictionContext.EMPTY_FULL);
			visited.clear();
			closure(atn, c, configs, visited, false, 0, budget);
			if (budget.escaped) {
				return null;
			}
		}
		return configs.clone(true);
	}

	private static ATNConfigSet computeReachable(ATN atn, ATNConfigSet source, int ch, ClosureBudget budget) {
		OrderedATNConfigSet reach = new OrderedATNConfigSet();
		HashSet<ATNConfig> visited = new HashSet<ATNConfig>();
		int skipAlt = ATN.INVALID_ALT_NUMBER;
		for (int i = 0, n = source.size(); i < n; i++) {
			ATNConfig c = source.get(i);
			boolean currentAltReachedAcceptState = (c.getAlt() == skipAlt);
			if (currentAltReachedAcceptState && c.hasPassedThroughNonGreedyDecision()) {
				continue;
			}
			int nt = c.getState().getNumberOfTransitions();
			for (int ti = 0; ti < nt; ti++) {
				Transition trans = c.getState().transition(ti);
				if (trans.isEpsilon()) {
					continue;
				}
				if (trans.matches(ch, Character.MIN_VALUE, Character.MAX_CODE_POINT)) {
					ATNConfig next = c.transform(trans.target, true);
					visited.clear();
					boolean hitAccept = closure(atn, next, reach, visited, currentAltReachedAcceptState, 0, budget);
					if (budget.escaped) {
						return null;
					}
					if (hitAccept) {
						skipAlt = c.getAlt();
						if (!currentAltReachedAcceptState) {
							break;
						}
					}
				}
			}
		}
		return reach.isEmpty() ? null : reach.clone(true);
	}

	private static boolean closure(ATN atn,
								   ATNConfig config,
								   ATNConfigSet configs,
								   HashSet<ATNConfig> visited,
								   boolean currentAltReachedAcceptState,
								   int depth,
								   ClosureBudget budget)
	{
		if (++budget.steps > MAX_CLOSURE_STEPS || depth > MAX_CONTEXT_DEPTH) {
			budget.escaped = true;
			return currentAltReachedAcceptState;
		}
		if (!visited.add(config)) {
			return currentAltReachedAcceptState;
		}
		ATNState p = config.getState();
		if (p instanceof RuleStopState) {
			PredictionContext ctx = config.getContext();
			if (ctx == null || ctx.isEmpty()) {
				configs.add(config);
				return true;
			}
			else if (ctx.hasEmpty()) {
				configs.add(config.transform(p, PredictionContext.EMPTY_FULL, true));
				currentAltReachedAcceptState = true;
			}
			for (int i = 0, sz = ctx.size(); i < sz; i++) {
				int retStateNum = ctx.getReturnState(i);
				if (retStateNum == PredictionContext.EMPTY_FULL_STATE_KEY
						|| retStateNum == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
					continue;
				}
				ATNState retState = atn.states.get(retStateNum);
				ATNConfig popped = config.transform(retState, ctx.getParent(i), false);
				currentAltReachedAcceptState = closure(atn, popped, configs, visited,
					currentAltReachedAcceptState, depth + 1, budget);
				if (budget.escaped) {
					return true;
				}
			}
			return currentAltReachedAcceptState;
		}
		if (!p.onlyHasEpsilonTransitions()) {
			if (!currentAltReachedAcceptState || !config.hasPassedThroughNonGreedyDecision()) {
				configs.add(config);
			}
		}
		int nt = p.getNumberOfTransitions();
		for (int i = 0; i < nt; i++) {
			Transition t = p.transition(i);
			ATNConfig next = getEpsilonTarget(atn, config, t, budget);
			if (budget.escaped) {
				return currentAltReachedAcceptState;
			}
			if (next != null) {
				currentAltReachedAcceptState = closure(atn, next, configs, visited,
					currentAltReachedAcceptState, depth + 1, budget);
				if (budget.escaped) {
					return currentAltReachedAcceptState;
				}
			}
		}
		return currentAltReachedAcceptState;
	}

	private static ATNConfig getEpsilonTarget(ATN atn,
											  ATNConfig config,
											  Transition t,
											  ClosureBudget budget)
	{
		switch (t.getSerializationType()) {
			case Transition.RULE: {
				RuleTransition rt = (RuleTransition) t;
				PredictionContext newCtx = config.getContext().getChild(rt.followState.stateNumber);
				return config.transform(t.target, newCtx, true);
			}
			case Transition.PREDICATE:
			case Transition.PRECEDENCE:
				budget.escaped = true;
				return null;
			case Transition.ACTION: {
				ActionTransition at = (ActionTransition) t;
				if (atn.lexerActions == null || at.actionIndex < 0 || at.actionIndex >= atn.lexerActions.length) {
					budget.escaped = true;
					return null;
				}
				LexerAction act = atn.lexerActions[at.actionIndex];
				if (act == null || act.isPositionDependent()) {
					budget.escaped = true;
					return null;
				}
				LexerActionExecutor exec = LexerActionExecutor.append(config.getLexerActionExecutor(), act);
				return config.transform(t.target, exec, true);
			}
			case Transition.EPSILON:
				return config.transform(t.target, true);
			default:
				return null;
		}
	}

	private static int partitionActiveAscii(ATNConfigSet configs, int[] repCharOut, int[] charToPartOut) {
		// Group ASCII chars 0..127 by identical active-transition signature; keep '\n' and '\r' singletons
		int nConfigs = configs.size();
		long[] sigLo = new long[ALPHA];
		long[] sigHi = new long[ALPHA];
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNState s = configs.get(ci).getState();
			int nt = s.getNumberOfTransitions();
			for (int ti = 0; ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (t.isEpsilon()) continue;
				int tag = (s.stateNumber * 31 + ti) & 127;
				long bit = 1L << (tag & 63);
				boolean hi = tag >= 64;
				for (int c = 0; c < ALPHA; c++) {
					if (t.matches(c, Character.MIN_VALUE, Character.MAX_CODE_POINT)) {
						if (hi) sigHi[c] |= bit;
						else sigLo[c] |= bit;
					}
				}
			}
		}
		int numParts = 0;
		for (int c = 0; c < ALPHA; c++) {
			if (c == '\n' || c == '\r') {
				repCharOut[numParts] = c;
				charToPartOut[c] = numParts++;
				continue;
			}
			int found = -1;
			for (int p = 0; p < numParts; p++) {
				int rc = repCharOut[p];
				if (rc == '\n' || rc == '\r') continue;
				if (sigLo[rc] == sigLo[c] && sigHi[rc] == sigHi[c] && exactMatchSame(configs, rc, c)) {
					found = p;
					break;
				}
			}
			if (found < 0) {
				found = numParts;
				repCharOut[numParts++] = c;
			}
			charToPartOut[c] = found;
		}
		return numParts;
	}

	private static boolean exactMatchSame(ATNConfigSet configs, int c1, int c2) {
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNState s = configs.get(i).getState();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (t.isEpsilon()) continue;
				boolean m1 = t.matches(c1, Character.MIN_VALUE, Character.MAX_CODE_POINT);
				boolean m2 = t.matches(c2, Character.MIN_VALUE, Character.MAX_CODE_POINT);
				if (m1 != m2) return false;
			}
		}
		return true;
	}

	private static boolean isNonAsciiAllError(ATNConfigSet configs) {
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNState s = configs.get(i).getState();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (t.isEpsilon()) continue;
				if (t.getSerializationType() == Transition.WILDCARD || t.getSerializationType() == Transition.NOT_SET) {
					return false;
				}
				IntervalSet set = t.label();
				if (set != null && set.getMaxElement() >= 128) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean isEofError(ATNConfigSet configs) {
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNState s = configs.get(i).getState();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition t = s.transition(ti);
				if (!t.isEpsilon() && t.matches(IntStream.EOF, Character.MIN_VALUE, Character.MAX_CODE_POINT)) {
					return false;
				}
			}
		}
		return true;
	}

	private static int classifyAccept(ATN atn, ATNConfigSet configs, int keywordIdType, int[] sigOut) {
		return classifyAccept(atn, configs, keywordIdType, sigOut, null);
	}

	private static int classifyAccept(ATN atn, ATNConfigSet configs, int keywordIdType,
									  int[] sigOut, Map<LexerActionExecutor, Integer> actionSigMap)
	{
		sigOut[0] = 0;
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getState() instanceof RuleStopState) {
				int ruleIdx = c.getState().ruleIndex;
				int type = atn.ruleToTokenType[ruleIdx];
				LexerActionExecutor exec = c.getLexerActionExecutor();
				if (type < 1 || type > MAX_START_PLAIN_TYPE) {
					recordActionSig(exec, sigOut, actionSigMap);
					return KIND_SLOW << META_KIND_SHIFT;
				}
				if (exec == null) {
					int kind = (keywordIdType > 0 && type == keywordIdType) ? KIND_PLAIN_KEYWORD : KIND_PLAIN;
					return (kind << META_KIND_SHIFT) | type;
				}
				LexerAction[] actions = exec.getLexerActions();
				if (actions.length == 1) {
					LexerAction a = actions[0];
					if (a == LexerSkipAction.INSTANCE || a.getActionType() == LexerActionType.SKIP) {
						return (KIND_SKIP << META_KIND_SHIFT) | type;
					}
					if (a instanceof LexerChannelAction) {
						int ch = ((LexerChannelAction) a).getChannel();
						if (ch >= 0 && ch <= META_CHANNEL_MASK) {
							return (ch << META_CHANNEL_SHIFT) | (KIND_CHANNEL << META_KIND_SHIFT) | type;
						}
					}
				}
				recordActionSig(exec, sigOut, actionSigMap);
				return KIND_SLOW << META_KIND_SHIFT;
			}
		}
		return KIND_NONE;
	}

	private static void recordActionSig(LexerActionExecutor exec,
										int[] sigOut,
										Map<LexerActionExecutor, Integer> actionSigMap)
	{
		if (exec != null && actionSigMap != null) {
			Integer id = actionSigMap.get(exec);
			if (id == null) {
				id = Integer.valueOf(actionSigMap.size() + 1);
				actionSigMap.put(exec, id);
			}
			sigOut[0] = id.intValue();
		}
	}

	private static boolean allAsciiEdgesError(short[] edges) {
		for (int c = 0; c < ALPHA; c++) {
			if (edges[c] != EDGE_ERROR) {
				return false;
			}
		}
		return true;
	}

	private static long[] computeFastSkipAndHidden(short[] raw, int[] meta, boolean[] nonAsciiAllErr) {
		long skipLo = 0L;
		boolean skipCrFree = false;
		long hiddenLo = 0L;
		int hiddenCh = -1;
		boolean hiddenCrFree = false;
		int hiddenEmitWord = 0;

		int skipState = 0;
		int hiddenState = 0;
		int row1 = 1 << 7;
		for (int c = 0; c < 64; c++) {
			if (c == '\r') continue;
			short e = raw[row1 | c];
			if (e <= 0) continue;
			int m = meta[e];
			int kind = (m >>> META_KIND_SHIFT) & 0x7;
			boolean sealedBasic = (m & FLAG_EOF_ERROR) != 0 && nonAsciiAllErr[e] && (m & FLAG_HAS_SELF_LOOP) != 0;
			if (!sealedBasic) continue;
			if (kind == KIND_SKIP) {
				if (skipState == 0 || skipState == e) {
					skipState = e;
					skipLo |= (1L << c);
				}
				else {
					skipState = -1;
				}
			}
			else if (kind == KIND_CHANNEL) {
				int ch = (m >>> META_CHANNEL_SHIFT) & META_CHANNEL_MASK;
				if (ch > 0 && ch <= 3 && (hiddenState == 0 || hiddenState == e)) {
					hiddenState = e;
					hiddenCh = ch;
					hiddenLo |= (1L << c);
				}
				else {
					hiddenState = -1;
				}
			}
		}
		if (skipState > 0 && isPureSelfLoopOverMask(raw, skipState, skipLo)) {
			skipCrFree = raw[(skipState << 7) | '\r'] == EDGE_ERROR && raw[row1 | '\r'] != skipState;
		}
		else {
			skipLo = 0L;
		}
		if (hiddenState > 0 && isPureSelfLoopOverMask(raw, hiddenState, hiddenLo)) {
			int type = meta[hiddenState] & META_TYPE_MASK;
			if (type >= 1 && type <= MAX_START_PLAIN_TYPE && hiddenCh >= 0 && hiddenCh <= 3) {
				hiddenCrFree = raw[(hiddenState << 7) | '\r'] == EDGE_ERROR && raw[row1 | '\r'] != hiddenState;
				hiddenEmitWord = ((type + 1) << 2) | hiddenCh;
			}
			else {
				hiddenLo = 0L;
				hiddenCh = -1;
			}
		}
		else {
			hiddenLo = 0L;
			hiddenCh = -1;
		}
		return new long[] { skipLo, skipCrFree ? 1L : 0L, hiddenLo, hiddenCh, hiddenCrFree ? 1L : 0L, hiddenEmitWord };
	}

	private static boolean isPureSelfLoopOverMask(short[] raw, int st, long maskLo) {
		int row = st << 7;
		for (int c = 0; c < ALPHA; c++) {
			short e = raw[row | c];
			boolean inMask = c < 64 && ((maskLo >>> c) & 1L) != 0L;
			if (inMask) {
				if (e != st) return false;
			}
			else if (c != '\r' && e != EDGE_ERROR) {
				return false;
			}
		}
		return true;
	}

	private static short[] buildStartDispatch(short[] raw, int[] meta) {
		short[] start = new short[ALPHA];
		int row = 1 << 7;
		int sealedMask = FLAG_HAS_SELF_LOOP | FLAG_LF_SELF_LOOP | FLAG_CR_SELF_LOOP | FLAG_SEALED_EXIT | FLAG_EOF_ERROR;
		int sealedWant = FLAG_HAS_SELF_LOOP | FLAG_SEALED_EXIT | FLAG_EOF_ERROR;
		for (int c = 0; c < ALPHA; c++) {
			short edge = raw[row | c];
			if (edge <= -2) {
				int tId = -edge - 1;
				int m = meta[tId];
				int kind = (m >>> META_KIND_SHIFT) & 0x7;
				if (kind == KIND_PLAIN && c != '\r') {
					int type = m & META_TYPE_MASK;
					if (type >= 1 && type <= MAX_START_PLAIN_TYPE) {
						start[c] = c == '\n' ? (short) -(type + START_PLAIN_LF_BASE) : (short) -(type + 2);
					}
					else {
						start[c] = (short) -(TERM_NON_PLAIN_BASE + tId);
					}
				}
				else {
					start[c] = (short) -(TERM_NON_PLAIN_BASE + tId);
				}
			}
			else if (edge > 0 && c != '\n' && c != '\r') {
				int m = meta[edge];
				int kind = (m >>> META_KIND_SHIFT) & 0x7;
				if ((kind == KIND_PLAIN || kind == KIND_PLAIN_KEYWORD)
						&& (m & sealedMask) == sealedWant
						&& raw[(edge << 7) | '\r'] == EDGE_ERROR) {
					start[c] = (short) (edge + START_SELF_LOOP_BASE);
				}
				else {
					start[c] = edge;
				}
			}
			else {
				start[c] = edge;
			}
		}
		return start;
	}

	private static int compressColumns(short[] raw, int numNonTerm, byte[] cClass, int[] repChar) {
		int[] colHash = new int[ALPHA];
		Arrays.fill(colHash, 1);
		for (int s = 1; s <= numNonTerm; s++) {
			int row = s << 7;
			for (int c = 0; c < ALPHA; c++) {
				colHash[c] = 31 * colHash[c] + raw[row | c];
			}
		}
		int numClasses = 0;
		for (int c = 0; c < ALPHA; c++) {
			int h = colHash[c];
			int found = -1;
			for (int cls = 0; cls < numClasses; cls++) {
				int rep = repChar[cls];
				if (colHash[rep] == h && rawColsEqual(raw, numNonTerm, rep, c)) {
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
		return numClasses;
	}

	private static boolean rawColsEqual(short[] raw, int numNonTerm, int c1, int c2) {
		for (int s = 1; s <= numNonTerm; s++) {
			int row = s << 7;
			if (raw[row | c1] != raw[row | c2]) return false;
		}
		return true;
	}
}
