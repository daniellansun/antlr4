/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Package-private cold cache-management helpers extracted from {@link ATN} to
 * keep {@link ATN} compact and well below the 1,000-LOC ceiling:
 * copy-on-write {@link ATN.PrecedenceTable} publication (preserving immutable
 * {@link ATNStaticSummary} templates across {@link ATN#clearDFA()}),
 * {@link LexerPredEdgeTable} publication, dense LL(1) table initialization,
 * slow-path LL(1) learning, cold expected-token computation, and
 * {@link AtnOptRegistry} install/drop.
 */
final class ATNCacheSupport {

	private ATNCacheSupport() {
	}

	@NotNull
	static NoViableAltException createStaticNoViableAlt(@NotNull ParserATNSimulator sim,
														@NotNull TokenStream input,
														int decision,
														@Nullable ParserRuleContext outerContext)
	{
		ATN atn = sim.atn;
		int idx = input.index();
		DFAState s0 = (decision >= 0 && decision < atn.decisionToDFA.length)
			? atn.decisionToDFA[decision].s0.get()
			: null;
		ATNConfigSet deadConfigs = s0 != null ? s0.configs : ATNConfigSet.EMPTY_READONLY;
		ParserRuleContext ctx = outerContext != null ? outerContext : ParserRuleContext.emptyContext();
		if (sim.isBaseSimulator) {
			ATNStaticSummary summary = atn.staticSummary;
			DecisionState ds = (summary != null && decision >= 0 && decision < atn.decisionToState.size())
				? atn.decisionToState.get(decision) : null;
			IntervalSet expected = ds != null ? summary.getStateNextTokens(ds.stateNumber) : IntervalSet.EMPTY_SET;
			return new NoViableAltException(sim.parser, input, input.get(idx), input.LT(1), deadConfigs, ctx, expected);
		}
		return sim.noViableAlt(input, ctx, deadConfigs, idx);
	}

	@NotNull
	static LexerPredEdgeTable getOrCreateLexerPredEdgeTable(@NotNull ATN atn,
															int mode,
															@Nullable DFAState ds0,
															int clearEpoch)
	{
		if (mode < 0) {
			return new LexerPredEdgeTable(ds0, clearEpoch);
		}
		synchronized (atn.modeToPredEdgesLock) {
			if (mode < atn.modeToDFA.length && atn.modeToDFA[mode] != null
					&& atn.modeToDFA[mode].getClearEpoch() != clearEpoch) {
				return new LexerPredEdgeTable(ds0, clearEpoch);
			}
			LexerPredEdgeTable[] tables = atn.modeToPredEdges;
			if (tables != null && mode < tables.length) {
				LexerPredEdgeTable current = tables[mode];
				if (current != null && current.dfaS0 == ds0 && current.clearEpoch == clearEpoch) {
					return current;
				}
			}
			int modeCount = Math.max(atn.modeToDFA.length, mode + 1);
			int nextLen = tables != null ? Math.max(tables.length, modeCount) : modeCount;
			LexerPredEdgeTable[] next = new LexerPredEdgeTable[nextLen];
			if (tables != null) {
				System.arraycopy(tables, 0, next, 0, tables.length);
			}
			LexerPredEdgeTable table = new LexerPredEdgeTable(ds0, clearEpoch);
			next[mode] = table;
			atn.modeToPredEdges = next;
			return table;
		}
	}

	/**
	 * Merges immutable static precedence templates from {@code summary} into
	 * {@link ATN#precedenceLL1} under {@link ATN#precedenceLL1Lock}. Uses
	 * zero-copy publication when {@link ATN#precedenceLL1} is empty, and merges
	 * into any already-learned dynamic table without mutating shared templates
	 * or losing prior dynamic writes.
	 */
	static void mergePrecedenceFromSummary(@NotNull ATN atn, @NotNull ATNStaticSummary summary) {
		ATN.PrecedenceTable[] precShared = summary.sharedPrecedenceTemplates();
		if (precShared == null || atn.precedenceLL1 == precShared) {
			return;
		}
		synchronized (atn.precedenceLL1Lock) {
			ATN.PrecedenceTable[] cur = atn.precedenceLL1;
			if (cur == null) {
				atn.precedenceLL1 = precShared;
				return;
			}
			if (cur == precShared) {
				return;
			}
			int len = Math.max(cur.length, precShared.length);
			ATN.PrecedenceTable[] merged = null;
			for (int d = 0; d < precShared.length; d++) {
				ATN.PrecedenceTable seed = precShared[d];
				if (seed == null) {
					continue;
				}
				ATN.PrecedenceTable existing = d < cur.length ? cur[d] : null;
				if (existing == seed) {
					continue;
				}
				if (merged == null) {
					merged = new ATN.PrecedenceTable[len];
					System.arraycopy(cur, 0, merged, 0, cur.length);
				}
				if (existing == null || existing.stride != seed.stride) {
					merged[d] = seed;
				}
				else {
					int rows = Math.max(existing.rows, seed.rows);
					byte[] nextData = new byte[rows * seed.stride];
					System.arraycopy(existing.data, 0, nextData, 0, existing.data.length);
					for (int i = 0; i < seed.data.length; i++) {
						if (nextData[i] == 0 && seed.data[i] != 0) {
							nextData[i] = seed.data[i];
						}
					}
					merged[d] = new ATN.PrecedenceTable(nextData, seed.stride, rows, false);
				}
			}
			if (merged != null) {
				atn.precedenceLL1 = merged;
			}
		}
	}

	/**
	 * Records a dynamically learned precedence-LL(1) entry under
	 * {@link ATN#precedenceLL1Lock}, performing copy-on-write cloning whenever
	 * the current slot carries {@link ATN.PrecedenceTable#sharedTemplate} so
	 * {@link ATNStaticSummary} templates remain deeply immutable regardless of
	 * {@link ATN#staticSummary} lifecycle and lock-free readers never see torn
	 * updates.
	 */
	static void cachePrecedenceAlt(@NotNull ATN atn, int decision, int precedence, int token, int alt) {
		if (decision < 0 || precedence < 0 || precedence > ATN.MAX_PRECEDENCE_LL1 || token < 0) {
			return;
		}
		if (alt <= 0 || alt > ATN.MAX_LL1_DENSE_ALT) {
			return;
		}
		ATN.Ll1Table ll1 = atn.ll1Table;
		int stride = ll1 != null ? ll1.stride : 0;
		if (stride <= 0 || stride > ATN.MAX_PRECEDENCE_LL1_STRIDE || token >= stride) {
			return;
		}
		ATN.PrecedenceTable[] curTables = atn.precedenceLL1;
		if (curTables != null && decision < curTables.length) {
			ATN.PrecedenceTable cur = curTables[decision];
			if (cur != null && cur.stride == stride && precedence < cur.rows
					&& cur.data[precedence * stride + token] != 0) {
				return;
			}
		}
		synchronized (atn.precedenceLL1Lock) {
			ATN.PrecedenceTable[] tables = atn.precedenceLL1;
			ATN.PrecedenceTable table = (tables != null && decision < tables.length) ? tables[decision] : null;
			int idx = precedence * stride + token;
			boolean fitsTable = table != null && table.stride == stride && precedence < table.rows;
			if (fitsTable) {
				if (table.data[idx] != 0) {
					return;
				}
				if (!table.sharedTemplate) {
					table.data[idx] = (byte) alt;
					return;
				}
			}
			final ATN.PrecedenceTable nextTable;
			if (fitsTable) {
				byte[] nextData = table.data.clone();
				nextData[idx] = (byte) alt;
				nextTable = new ATN.PrecedenceTable(nextData, stride, table.rows, false);
			}
			else {
				int targetRows = ATN.INITIAL_PRECEDENCE_ROWS;
				while (targetRows <= precedence) {
					targetRows <<= 1;
				}
				if (targetRows > ATN.MAX_PRECEDENCE_LL1 + 1) {
					targetRows = ATN.MAX_PRECEDENCE_LL1 + 1;
				}
				byte[] nextData = new byte[targetRows * stride];
				if (table != null && table.stride == stride) {
					System.arraycopy(table.data, 0, nextData, 0, table.data.length);
				}
				nextData[idx] = (byte) alt;
				nextTable = new ATN.PrecedenceTable(nextData, stride, targetRows, false);
			}
			int width = atn.decisionToDFA == null ? 0 : atn.decisionToDFA.length;
			ATN.PrecedenceTable[] nextTables;
			if (tables == null || decision >= tables.length) {
				int n = Math.max(decision + 1, width);
				nextTables = new ATN.PrecedenceTable[n];
				if (tables != null) {
					System.arraycopy(tables, 0, nextTables, 0, tables.length);
				}
			}
			else {
				nextTables = tables.clone();
			}
			nextTables[decision] = nextTable;
			atn.precedenceLL1 = nextTables;
		}
	}

	static void learnLl1Alt(@NotNull ATN atn, int decision, int token, int alt) {
		if (decision < 0 || token < 0 || alt <= 0) {
			return;
		}
		if (alt <= ATN.MAX_LL1_DENSE_ALT) {
			ATN.Ll1Table cur = atn.ll1Table;
			if (cur != null && decision < cur.decisionCount && token < cur.stride) {
				int idx = decision * cur.stride + token;
				if (idx >= 0 && idx < cur.dense.length && cur.dense[idx] != 0) {
					return;
				}
			}
			synchronized (atn.ll1Lock) {
				ATN.Ll1Table table = atn.ll1Table;
				if (table != null && decision < table.decisionCount && token < table.stride) {
					int idx = decision * table.stride + token;
					if (idx >= 0 && idx < table.dense.length) {
						if (table.dense[idx] == 0) {
							ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
							if (overflow == null || !overflow.containsKey((decision << 16) + token)) {
								table.dense[idx] = (byte) alt;
							}
						}
						return;
					}
				}
				putLl1OverflowIfAbsentLocked(atn, decision, token, alt);
			}
		}
		else {
			synchronized (atn.ll1Lock) {
				putLl1OverflowIfAbsentLocked(atn, decision, token, alt);
			}
		}
	}

	/**
	 * Cold miss path of {@link ATN#getStaticSummary()}: rebuilds and publishes
	 * the summary under {@code ll1Lock} when it is absent or stale.
	 *
	 * @param atn the ATN
	 * @return the current summary, or {@code null} for non-parser ATNs or when
	 *         a concurrent structural mutation invalidated the rebuilt summary
	 */
	@Nullable
	static ATNStaticSummary computeStaticSummarySlow(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.PARSER) {
			return null;
		}
		synchronized (atn.ll1Lock) {
			ATNStaticSummary summary = atn.staticSummary;
			if (summary != null && summary.structuralEpoch == atn.structuralEpoch()) {
				return summary;
			}
			summary = StaticLL1Analyzer.buildSummary(atn);
			if (summary != null && summary.structuralEpoch == atn.structuralEpoch()) {
				atn.staticSummary = summary;
				return summary;
			}
			return null;
		}
	}

	/** Cold write to {@link ATN#ll1Overflow} when a key/alt does not fit in {@link ATN#ll1Table}. */
	static void putLl1Overflow(@NotNull ATN atn, int decision, int token, int alt) {
		if (alt <= 0) {
			return;
		}
		synchronized (atn.ll1Lock) {
			ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
			if (overflow == null) {
				overflow = new ConcurrentHashMap<>();
				atn.ll1Overflow = overflow;
			}
			overflow.put((decision << 16) + token, Integer.valueOf(alt));
		}
	}

	/**
	 * Cold body of {@link ATN#getExpectedTokens(int, RuleContext)}.
	 *
	 * @param atn the ATN
	 * @param stateNumber the ATN state number
	 * @param context the full parse context, or {@code null}
	 * @return the set of potentially valid input symbols
	 * @throws IllegalArgumentException if {@code stateNumber} is invalid
	 */
	@NotNull
	static IntervalSet getExpectedTokens(@NotNull ATN atn, int stateNumber, @Nullable RuleContext context) {
		if (stateNumber < 0 || stateNumber >= atn.states.size()) {
			throw new IllegalArgumentException("Invalid state number.");
		}
		RuleContext ctx = context;
		ATNState s = atn.getCachedState(stateNumber);
		if (s == null) {
			throw new IllegalArgumentException("Invalid state number.");
		}
		IntervalSet following = atn.nextTokens(s);
		if (!following.contains(Token.EPSILON)) {
			return following;
		}
		IntervalSet expected = new IntervalSet();
		expected.addAll(following);
		while (ctx != null && ctx.invokingState >= 0 && following.contains(Token.EPSILON)) {
			if (ctx.invokingState >= atn.states.size()) {
				break;
			}
			ATNState invokingState = atn.getCachedState(ctx.invokingState);
			if (invokingState == null || invokingState.getNumberOfTransitions() == 0) {
				break;
			}
			RuleTransition rt = (RuleTransition) invokingState.transition(0);
			following = atn.nextTokens(rt.followState);
			expected.addAll(following);
			ctx = ctx.parent;
		}
		expected.remove(Token.EPSILON);
		if (following.contains(Token.EPSILON)) {
			expected.add(Token.EOF);
		}
		return expected;
	}

	/**
	 * Installs {@link ATN#optRegistry} under {@code shadowFullDfaLock} if absent
	 * or stale. Construction happens under the lock with the epoch observed
	 * there, rechecking {@link ATN#structuralEpoch()} both before and after
	 * storing against concurrent {@link ATN#invalidateClosureTables()}, so a
	 * registry is never installed twice nor survives a structural invalidation.
	 *
	 * @param atn the ATN
	 * @return the current registry (or a non-published transient instance if an
	 *         invalidation raced concurrently)
	 */
	@NotNull
	static AtnOptRegistry getOrCreateOptRegistry(@NotNull ATN atn) {
		AtnOptRegistry dropped;
		AtnOptRegistry created;
		boolean createdDetached = false;
		synchronized (atn.shadowFullDfaLock) {
			int epoch = atn.structuralEpoch();
			AtnOptRegistry cur = atn.optRegistry;
			if (cur != null && cur.structuralEpoch == epoch) {
				return cur;
			}
			dropped = cur;
			created = new AtnOptRegistry(atn, epoch);
			if (atn.structuralEpoch() == epoch) {
				atn.optRegistry = created;
				if (atn.structuralEpoch() != epoch) {
					atn.optRegistry = null;
					createdDetached = true;
				}
			}
			else {
				atn.optRegistry = null;
			}
		}
		if (dropped != null) {
			dropped.resetKeywordModeDfas();
		}
		if (createdDetached) {
			created.resetKeywordModeDfas();
		}
		return created;
	}

	/**
	 * Detaches {@link ATN#optRegistry} after a structural mutation and clears
	 * any lexer mode DFA built against one of its keyword tables.
	 *
	 * @param atn the ATN
	 */
	static void dropOptRegistry(@NotNull ATN atn) {
		AtnOptRegistry dropped;
		synchronized (atn.shadowFullDfaLock) {
			dropped = atn.optRegistry;
			atn.optRegistry = null;
		}
		if (dropped != null) {
			dropped.resetKeywordModeDfas();
		}
	}

	private static void putLl1OverflowIfAbsentLocked(@NotNull ATN atn, int decision, int token, int alt) {
		ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
		if (overflow == null) {
			overflow = new ConcurrentHashMap<>();
			atn.ll1Overflow = overflow;
		}
		overflow.putIfAbsent((decision << 16) + token, Integer.valueOf(alt));
	}

	static void ensureLl1Dense(@NotNull ATN atn, int decisionCount, boolean clearShadow) {
		int stride = atn.maxTokenType + 1;
		if (stride < 1) {
			stride = 1;
		}
		long needL = decisionCount > 0 ? (long) decisionCount * (long) stride : 0L;
		int need = (needL > 0L && needL <= ATN.MAX_LL1_DENSE_SLOTS) ? (int) needL : 0;
		if (clearShadow) {
			synchronized (atn.shadowFullDfaLock) {
				atn.shadowFullDfas = null;
			}
		}
		synchronized (atn.ll1Lock) {
			atn.staticLl1Seeded = false;
			ConcurrentHashMap<Integer, Integer> overflow = atn.ll1Overflow;
			if (overflow != null) {
				overflow.clear();
			}
			int rows = need > 0 ? decisionCount : 0;
			byte[] nextDense = need == 0 ? ATN.EMPTY_LL1_DENSE : new byte[need];
			atn.ll1Table = new ATN.Ll1Table(nextDense, stride, rows);
		}
	}

	/**
	 * Lazily creates and publishes {@link ATN#contextCache}, sizing shards and
	 * the lock-free depth-1 {@code emptyChildren} cache from the ATN's state
	 * count strictly before volatile publication so {@code Tool}-side ATNs pay
	 * zero interner allocation and deserialized ATNs avoid double allocation.
	 */
	@NotNull
	static ConcurrentContextInterner initContextCache(@NotNull ATN atn) {
		synchronized (atn.shadowFullDfaLock) {
			ConcurrentContextInterner cur = atn.contextCache;
			if (cur != null) {
				return cur;
			}
			ATNState[] snap = atn.statesSnapshot;
			int n = snap != null ? snap.length : atn.states.size();
			ConcurrentContextInterner created = ConcurrentContextInterner.forATN(atn.grammarType, n);
			if (n > 0) {
				created.hintMaxState(n);
			}
			atn.contextCache = created;
			return created;
		}
	}

	/**
	 * Materializes a read-only {@link IntervalSet} from a canonical
	 * {@link ATNStaticSummary} token bitset slice using SWAR contiguous-run
	 * extraction ({@code w1 = w | (w - 1L); w = w1 & (w1 + 1L)}) with cross-word
	 * run coalescing, emitting intervals in strictly ascending order so every
	 * {@link IntervalSet#add(int, int)} hits the O(1) tail fast path.
	 *
	 * <p>Bit {@code 0} (epsilon) is masked out; {@code eofBit} is mapped to
	 * {@link Token#EOF} ({@code -1}) via an independent check so
	 * {@code eofWord == 0} ({@code maxTokenType <= 62}) is always handled
	 * accurately.</p>
	 */
	@NotNull
	static IntervalSet materializeTokenIntervalSet(@NotNull long[] bits, int base, int wordStride, int eofBit) {
		if (wordStride <= 0) {
			return IntervalSet.EMPTY_SET;
		}
		final int eofWord = eofBit >= 0 ? (eofBit >>> 6) : -1;
		final long eofMask = eofBit >= 0 ? (1L << eofBit) : 0L;
		final boolean hasEof = eofWord >= 0 && eofWord < wordStride && (bits[base + eofWord] & eofMask) != 0L;

		IntervalSet set = null;
		if (hasEof) {
			set = new IntervalSet();
			set.add(Token.EOF);
		}

		int runStart = -1;
		int runEnd = -2;
		for (int wordIdx = 0; wordIdx < wordStride; wordIdx++) {
			long w = bits[base + wordIdx];
			if (wordIdx == 0) {
				w &= ~1L;
			}
			if (wordIdx == eofWord) {
				w &= ~eofMask;
			}
			if (w == 0L) {
				continue;
			}
			final int wordBase = wordIdx << 6;
			while (w != 0L) {
				int lo = Long.numberOfTrailingZeros(w);
				long w1 = w | (w - 1L);
				int hi;
				if (w1 == -1L) {
					hi = 63;
					w = 0L;
				}
				else {
					long next = w1 + 1L;
					hi = Long.numberOfTrailingZeros(next) - 1;
					w = w1 & next;
				}
				int a = wordBase + lo;
				int b = wordBase + hi;
				if (runStart < 0) {
					runStart = a;
					runEnd = b;
				}
				else if (a == runEnd + 1) {
					runEnd = b;
				}
				else {
					if (set == null) {
						set = new IntervalSet();
					}
					set.add(runStart, runEnd);
					runStart = a;
					runEnd = b;
				}
			}
		}

		if (runStart >= 0) {
			if (set == null) {
				set = new IntervalSet();
			}
			set.add(runStart, runEnd);
		}
		if (set == null) {
			return IntervalSet.EMPTY_SET;
		}
		set.setReadonly(true);
		return set;
	}

	/**
	 * Reuses the shared flat invoking-return-state table from any existing
	 * {@link ShadowFullDFA} in {@code tables}, or builds a fresh table once
	 * per {@link ATN} full-context cycle.
	 */
	@NotNull
	static int[] resolveInvokingReturnStates(@NotNull ATN atn,
											 @Nullable java.util.concurrent.atomic.AtomicReferenceArray<ShadowFullDFA> tables)
	{
		if (tables != null) {
			for (int i = 0, n = tables.length(); i < n; i++) {
				ShadowFullDFA existing = tables.get(i);
				if (existing != null) {
					return existing.invokingReturnStates;
				}
			}
		}
		return buildInvokingReturnStates(atn);
	}

	/**
	 * Builds a flat {@code int[]} indexed by {@code ATNState.stateNumber}:
	 * non-negative entries store {@code rt.followState.stateNumber} for
	 * non-elidable {@link RuleTransition} callers; negative entries other than
	 * {@link Integer#MIN_VALUE} store {@code ~followState.stateNumber} for
	 * optimized tail-call callers ({@code rt.tailCall && rt.optimizedTailCall});
	 * {@link Integer#MIN_VALUE} marks non-invoking or unmapped states.
	 */
	@NotNull
	static int[] buildInvokingReturnStates(@NotNull ATN atn) {
		final int n = atn.states.size();
		final int[] table = new int[n];
		for (int i = 0; i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s != null && s.getNumberOfTransitions() > 0) {
				Transition tr = s.transition(0);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					if (rt.followState != null) {
						int follow = rt.followState.stateNumber;
						if (follow >= 0 && follow < Integer.MAX_VALUE) {
							table[i] = (rt.tailCall && rt.optimizedTailCall) ? ~follow : follow;
							continue;
						}
					}
				}
			}
			table[i] = Integer.MIN_VALUE;
		}
		return table;
	}

	/**
	 * Flat-table equivalent of {@link ShadowFullDFA#skipOptimizedTailCalls}
	 * avoiding per-frame {@code ATNState}/{@code Transition} pointer chasing.
	 */
	@NotNull
	static ParserRuleContext skipOptimizedTailCallsFast(@NotNull ParserATNSimulator sim,
														@NotNull int[] retTable,
														@NotNull ParserRuleContext context)
	{
		if (!sim.optimize_tail_calls) {
			return context;
		}
		while (!context.isEmpty()) {
			int inv = context.invokingState;
			if (inv < 0 || inv >= retTable.length) {
				return ShadowFullDFA.skipOptimizedTailCalls(sim.atn, context, true);
			}
			int entry = retTable[inv];
			if (entry >= 0) {
				break;
			}
			if (entry == Integer.MIN_VALUE) {
				return ShadowFullDFA.skipOptimizedTailCalls(sim.atn, context, true);
			}
			ParserRuleContext parent = context.getParent();
			if (parent == null) {
				return ParserRuleContext.EMPTY;
			}
			context = parent;
		}
		return context;
	}

	/**
	 * Resolves the return-state key for {@code rem} after
	 * {@link #skipOptimizedTailCallsFast}, decoding {@code ~entry} when
	 * {@code optimize_tail_calls} is {@code false}.
	 */
	static int resolveReturnStateSlow(@NotNull ParserATNSimulator sim,
									  @NotNull int[] retTable,
									  @NotNull ParserRuleContext rem)
	{
		if (rem.isEmpty()) {
			return PredictionContext.EMPTY_FULL_STATE_KEY;
		}
		int inv = rem.invokingState;
		if (inv >= 0 && inv < retTable.length) {
			int entry = retTable[inv];
			if (entry >= 0) {
				return entry;
			}
			if (entry != Integer.MIN_VALUE) {
				return ~entry;
			}
		}
		return sim.getReturnState(rem);
	}

	/**
	 * Cold repeated-EOF cycle detector extracted from {@link ParserATNSimulator}.
	 */
	static boolean repeatedEof(@NotNull ArrayList<DFAState> states,
							   @Nullable ArrayList<ParserRuleContext> contexts,
							   @NotNull DFAState state,
							   @Nullable ParserRuleContext ctx,
							   boolean useContext)
	{
		for (int i = 0; i < states.size(); i++) {
			if (useContext && contexts.get(i) != ctx) {
				continue;
			}
			DFAState seen = states.get(i);
			if (seen == state) {
				return true;
			}
			if (state.stateNumber < 0 && seen.stateNumber < 0 && seen.configs.equals(state.configs)) {
				return true;
			}
		}
		states.add(state);
		if (contexts != null) {
			contexts.add(useContext ? ctx : null);
		}
		return false;
	}

	/**
	 * Cold token-name formatter extracted from {@link ParserATNSimulator#getTokenName(int)}.
	 */
	@NotNull
	static String getTokenName(@Nullable Parser parser, int t) {
		if (t == Token.EOF) {
			return "EOF";
		}
		Vocabulary vocabulary = parser != null ? parser.getVocabulary() : VocabularyImpl.EMPTY_VOCABULARY;
		String displayName = vocabulary.getDisplayName(t);
		if (displayName.equals(Integer.toString(t))) {
			return displayName;
		}
		return displayName + "<" + t + ">";
	}

	/**
	 * Cold dead-end configuration dumper extracted from {@link ParserATNSimulator#dumpDeadEndConfigs}.
	 */
	static void dumpDeadEndConfigs(@NotNull ParserATNSimulator sim, @NotNull NoViableAltException nvae) {
		System.err.println("dead end configs: ");
		for (ATNConfig c : nvae.getDeadEndConfigs()) {
			String trans = "no edges";
			if (c.getState().getNumberOfOptimizedTransitions() > 0) {
				Transition t = c.getState().getOptimizedTransition(0);
				if (t instanceof AtomTransition) {
					AtomTransition at = (AtomTransition) t;
					trans = "Atom " + sim.getTokenName(at.label);
				}
				else if (t instanceof SetTransition) {
					SetTransition st = (SetTransition) t;
					boolean not = st instanceof NotSetTransition;
					trans = (not ? "~" : "") + "Set " + st.set.toString();
				}
			}
			System.err.println(c.toString(sim.parser, true) + ":" + trans);
		}
	}

	/**
	 * Cold static-LL(1) seed merge extracted from {@link ATN#ensureStaticLl1Seeded()}.
	 */
	static void ensureStaticLl1Seeded(@NotNull ATN atn) {
		synchronized (atn.ll1Lock) {
			if (atn.staticLl1Seeded) {
				return;
			}
			ATNStaticSummary summary = !atn.states.isEmpty() && atn.ruleToStartState != null ? atn.getStaticSummary() : null;
			ATN.Ll1Table cur = atn.ll1Table;
			if (summary != null && cur != null && summary.matchesLl1Dimensions(cur.dense, cur.stride)) {
				mergePrecedenceFromSummary(atn, summary);
				byte[] merged = summary.mergeLl1TemplateCopy(cur.dense, cur.stride, atn.ll1Overflow);
				atn.ll1Table = new ATN.Ll1Table(merged, cur.stride, cur.decisionCount);
			}
			atn.staticLl1Seeded = true;
		}
	}

	/**
	 * Cold structural-mutation invalidation extracted from
	 * {@link ATN#invalidateClosureTables()}.
	 */
	static void invalidateClosureTables(@NotNull ATN atn) {
		atn.bumpStructuralEpoch();
		atn.staticSummary = null;
		if (atn.lexerModeStartSummaries != null || atn.lexerAcyclicRules != null) {
			synchronized (atn.modeToPredEdgesLock) {
				atn.lexerModeStartSummaries = null;
				atn.lexerAcyclicRules = null;
			}
		}
		if (atn.precedenceLL1 != null) {
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = null;
			}
		}
		if (atn.shadowFullDfas != null) {
			synchronized (atn.shadowFullDfaLock) {
				atn.shadowFullDfas = null;
			}
		}
		if (atn.optRegistry != null) {
			dropOptRegistry(atn);
		}
	}

	/**
	 * Cold full-DFA flush extracted from {@link ATN#clearDFA()} so
	 * {@link ATN} stays below 1,000 LOC.
	 */
	static void clearDFA(@NotNull ATN atn) {
		final int decisionCount = atn.decisionToState.size();
		if (atn.decisionToDFA != null && atn.decisionToDFA.length == decisionCount) {
			for (int i = 0; i < decisionCount; i++) {
				DFA dfa = atn.decisionToDFA[i];
				if (dfa != null) {
					dfa.clear();
				}
				else {
					atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
				}
			}
		}
		else {
			atn.decisionToDFA = new DFA[decisionCount];
			for (int i = 0; i < decisionCount; i++) {
				atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
			}
		}

		final int modeCount = atn.modeToStartState.size();
		if (atn.modeToDFA != null && atn.modeToDFA.length == modeCount) {
			for (int i = 0; i < modeCount; i++) {
				DFA dfa = atn.modeToDFA[i];
				if (dfa != null) {
					dfa.clear();
				}
				else {
					atn.modeToDFA[i] = new DFA(atn.modeToStartState.get(i));
				}
			}
		}
		else {
			atn.modeToDFA = new DFA[modeCount];
			for (int i = 0; i < modeCount; i++) {
				atn.modeToDFA[i] = new DFA(atn.modeToStartState.get(i));
			}
		}

		ConcurrentContextInterner cc = atn.contextCache;
		if (cc != null) {
			cc.clear();
		}
		if (atn.modeToPredEdges != null) {
			synchronized (atn.modeToPredEdgesLock) {
				atn.modeToPredEdges = null;
			}
		}
		AtnOptRegistry reg = atn.optRegistry;
		if (reg != null) {
			reg.onClearDFA();
		}
		ensureLl1Dense(atn, decisionCount, true);
		if (atn.grammarType == ATNType.PARSER) {
			ATNStaticSummary summary = (!atn.states.isEmpty() && atn.ruleToStartState != null) ? atn.getStaticSummary() : null;
			ATN.PrecedenceTable[] precShared = summary != null ? summary.sharedPrecedenceTemplates() : null;
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = precShared;
			}
		}
		else if (atn.precedenceLL1 != null) {
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = null;
			}
		}
	}

	/**
	 * Cold full-context DFA state construction extracted from
	 * {@link ParserATNSimulator#addDFAContextState}.
	 */
	@NotNull
	static DFAState addDFAContextState(@NotNull ParserATNSimulator sim,
									   @NotNull DFA dfa,
									   @NotNull ATNConfigSet configs,
									   int returnContext,
									   PredictionContextCache contextCache)
	{
		if (returnContext != PredictionContext.EMPTY_FULL_STATE_KEY) {
			final int n = configs.size();
			final boolean reuse = sim.isBaseSimulator;
			final ParserATNSimulator.SimulatorScratch sc = reuse ? sim.scratch() : null;
			final ATNConfigSet contextConfigs;
			if (reuse) {
				if (sc.retainedContextConfigs == null) {
					sc.retainedContextConfigs = new RetainedConfigSet(false);
				}
				contextConfigs = sc.retainedContextConfigs.obtain(n);
			}
			else {
				contextConfigs = new ATNConfigSet(n);
			}
			try {
				ShadowFullDFA.appendContextToConfigs(sim, configs, returnContext, contextCache, contextConfigs);
				return sim.addDFAState(dfa, contextConfigs, contextCache);
			}
			finally {
				if (reuse) {
					sc.retainedContextConfigs.releaseAndTrim(ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);
				}
			}
		}
		else {
			assert !configs.isOutermostConfigSet() : "Shouldn't be adding a duplicate edge.";
			configs = configs.clone(true);
			configs.setOutermostConfigSet(true);
			return sim.addDFAState(dfa, configs, contextCache);
		}
	}
}
