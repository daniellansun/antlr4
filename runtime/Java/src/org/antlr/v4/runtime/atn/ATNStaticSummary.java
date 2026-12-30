/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Immutable grammar-level static analysis summary attached to a parser
 * {@link ATN}, unifying Vermillion-style monotone {@code FIRST}/{@code FOLLOW}
 * fixed points, bi-directional static LL(1) + precedence-LL(1) seed templates,
 * lazily computed per-state next-token bitsets, over-approximate zero-token
 * rule-call acyclicity classification ({@link #hasZeroTokenRuleCycle}),
 * mode-typed intra-rule {@code NoPredEpsilonSummary} tables, and one-hop
 * predicate-blind SLL {@code EMPTY_LOCAL} rule-stop return memos.
 *
 * <p><strong>Canonical bitset encoding (INV-1):</strong> Every bitset row has
 * length {@code wordStride} {@code long} words where bit {@code 0} is
 * {@code BIT_EPSILON}, bits {@code 1..maxTokenType} correspond directly to
 * user token types, and bit {@code eofBit} ({@code maxTokenType + 1}) encodes
 * {@link Token#EOF}.</p>
 *
 * <p>Exposed as {@code public final} solely so {@code org.antlr.v4.runtime}
 * components ({@link org.antlr.v4.runtime.DefaultErrorStrategy},
 * {@link org.antlr.v4.runtime.ParserInterpreter}, and MSLL) can query the
 * summary without reflection; exposes zero HPPC types on any {@code public} or
 * {@code protected} signature.</p>
 */
public final class ATNStaticSummary {
	static final int BIT_EPSILON = 0;

	/**
	 * Statically precomputed epsilon closure summary valid <em>exclusively</em>
	 * under the {@code !collectPredicates && !treatEofAsEpsilon} closure regime
	 * (both intra-rule non-stop states and one-hop predicate-blind SLL
	 * {@code EMPTY_LOCAL} rule-stop continuations).
	 *
	 * <p>All fields are {@code final} (including {@link #epoch} and
	 * {@link #uncacheable}) and arrays are fully populated before construction
	 * so lock-free publication into {@link ATNState#noPredClosure} and
	 * {@link ATNStaticSummary} arrays is race-free under JLS &sect;17.5.</p>
	 */
	static final class NoPredEpsilonSummary {
		static final ATNState[] EMPTY_STATES = new ATNState[0];
		static final RuleTransition[] EMPTY_RULES = new RuleTransition[0];
		static final int[] EMPTY_INTS = new int[0];

		final int epoch;
		final boolean uncacheable;
		@Nullable
		final ATNState singleAdd;
		final ATNState[] addStates;
		final RuleTransition[] ruleTransitions;
		/**
		 * Partitioned rule targets: indices {@code [0, directRuleCount)} hold
		 * resolved single-leaf callee states that go straight into {@code configs}
		 * (bypassing intermediate BFS {@link ATNConfigSet} allocation and hashing),
		 * while {@code [directRuleCount, ruleTargets.length)} hold remaining
		 * {@link RuleStartState} targets queued for the next BFS wave.
		 */
		final ATNState[] ruleTargets;
		final int[] ruleFollowStates;
		final int directRuleCount;
		final boolean hasOptimizedTailCall;
		final ATNState[] precLoopStates;
		final ATNState[] ruleStopStates;

		/** Sentinel marking a state or rule stop uncacheable for {@code epoch}. */
		NoPredEpsilonSummary(int epoch) {
			this.epoch = epoch;
			this.uncacheable = true;
			this.singleAdd = null;
			this.addStates = EMPTY_STATES;
			this.ruleTransitions = EMPTY_RULES;
			this.ruleTargets = EMPTY_STATES;
			this.ruleFollowStates = EMPTY_INTS;
			this.directRuleCount = 0;
			this.hasOptimizedTailCall = false;
			this.precLoopStates = EMPTY_STATES;
			this.ruleStopStates = EMPTY_STATES;
		}

		NoPredEpsilonSummary(int epoch,
							 ATNState[] addStates,
							 RuleTransition[] ruleTransitions,
							 ATNState[] precLoopStates,
							 ATNState[] ruleStopStates,
							 int stateCount,
							 @NotNull MemoScratch scratch)
		{
			this.epoch = epoch;
			this.uncacheable = false;
			this.addStates = addStates;
			this.ruleTransitions = ruleTransitions;
			final int rn = ruleTransitions.length;
			if (rn == 0) {
				this.ruleTargets = EMPTY_STATES;
				this.ruleFollowStates = EMPTY_INTS;
				this.directRuleCount = 0;
				this.hasOptimizedTailCall = false;
			}
			else {
				ATNState[] resolvedLeaves = null;
				int directCount = 0;
				if (stateCount > 0) {
					for (int i = 0; i < rn; i++) {
						ATNState leaf = resolveDirectSingleLeaf(ruleTransitions[i].target, stateCount, epoch, scratch);
						if (leaf != null) {
							if (resolvedLeaves == null) {
								resolvedLeaves = new ATNState[rn];
							}
							resolvedLeaves[i] = leaf;
							directCount++;
						}
					}
				}
				ATNState[] targets = new ATNState[rn];
				int[] follows = new int[rn];
				boolean anyTail = false;
				int directPos = 0;
				int deferPos = directCount;
				for (int i = 0; i < rn; i++) {
					RuleTransition rt = ruleTransitions[i];
					ATNState leaf = resolvedLeaves != null ? resolvedLeaves[i] : null;
					int dst = leaf != null ? directPos++ : deferPos++;
					targets[dst] = leaf != null ? leaf : rt.target;
					int follow = rt.followState.stateNumber;
					if (rt.optimizedTailCall) {
						follows[dst] = ~follow;
						anyTail = true;
					}
					else {
						follows[dst] = follow;
					}
				}
				this.ruleTargets = targets;
				this.ruleFollowStates = follows;
				this.directRuleCount = directCount;
				this.hasOptimizedTailCall = anyTail;
			}
			this.precLoopStates = precLoopStates;
			this.ruleStopStates = ruleStopStates;
			this.singleAdd = (addStates.length == 1
				&& rn == 0
				&& precLoopStates.length == 0
				&& ruleStopStates.length == 0) ? addStates[0] : null;
		}

		/**
		 * Resolves {@code target} to its unique non-epsilon leaf state iff the
		 * callee's intra-rule no-predicate epsilon closure consists strictly of a
		 * single add-state with zero nested rule calls, zero {@link RuleStopState}s,
		 * and zero precedence loop entries.
		 */
		@Nullable
		private static ATNState resolveDirectSingleLeaf(@Nullable ATNState target,
														int stateCount,
														int expectedEpoch,
														@NotNull MemoScratch scratch)
		{
			if (target == null || target.stateNumber < 0) {
				return null;
			}
			if (target.pureLeaf) {
				return target;
			}
			NoPredEpsilonSummary cached = target.noPredClosure;
			if (cached != null && cached.epoch == expectedEpoch) {
				return cached.uncacheable ? null : cached.singleAdd;
			}
			if (target.frozenOptimizedTransitions() == null) {
				return null;
			}
			return walkDirectSingleLeaf(target, stateCount, scratch);
		}

		@Nullable
		private static ATNState walkDirectSingleLeaf(@NotNull ATNState target,
													 int stateCount,
													 @NotNull MemoScratch scratch)
		{
			final int curStamp = scratch.nextVisitedStamp(stateCount);
			int top = scratch.pushStack(0, target);
			ATNState uniqueLeaf = null;
			try {
				while (top > 0) {
					ATNState u = scratch.stack[--top];
					int usn = u.stateNumber;
					if (usn < 0 || isSingleLeafDisqualifying(u)) {
						return null;
					}
					if (!scratch.markVisited(usn, curStamp)) {
						continue;
					}
					if (!u.epsilonOnlyTransitions) {
						if (uniqueLeaf != null) {
							return null;
						}
						uniqueLeaf = u;
					}
					top = advanceSingleLeaf(scratch, u, top);
					if (top < 0) {
						return null;
					}
				}
				return uniqueLeaf;
			}
			finally {
				scratch.clearStack();
			}
		}

		private static int advanceSingleLeaf(@NotNull MemoScratch scratch, @NotNull ATNState u, int top) {
			Transition[] frozen = u.frozenOptimizedTransitions();
			return frozen != null ? pushSingleLeafTransitions(scratch, frozen, top) : -1;
		}

		private static boolean isSingleLeafDisqualifying(@NotNull ATNState u) {
			return u.stateType == ATNState.RULE_STOP
				|| (u.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) u).precedenceRuleDecision);
		}

		private static int pushSingleLeafTransitions(@NotNull MemoScratch scratch, @NotNull Transition[] frozen, int top) {
			for (int i = 0, n = frozen.length; i < n; i++) {
				Transition t = frozen[i];
				if (!t.epsilon) {
					continue;
				}
				switch (t.serializationType) {
				case Transition.EPSILON:
				case Transition.PREDICATE:
				case Transition.PRECEDENCE:
				case Transition.ACTION:
					top = scratch.pushStack(top, t.target);
					if (top < 0) {
						return -1;
					}
					break;
				default:
					return -1;
				}
			}
			return top;
		}
	}

	/**
	 * Reusable stamped DFS scratch owned by {@link EpsilonClosure} to eliminate
	 * per-state {@code BitSet}, stack, and {@code ArrayList} allocations when
	 * lazily populating {@link NoPredEpsilonSummary} memos during cold builds.
	 * Tracks {@link #stackPeak} internally so {@link #clearStack()} and
	 * {@link #clearAll()} always zero every written slot in {@code finally}.
	 */
	static final class MemoScratch {
		private int[] visited;
		private int stamp;
		private int stackPeak;
		ATNState[] stack = new ATNState[32];
		final ArrayList<ATNState> adds = new ArrayList<>(8);
		final ArrayList<RuleTransition> rules = new ArrayList<>(4);
		final ArrayList<ATNState> precLoops = new ArrayList<>(2);
		final ArrayList<ATNState> stops = new ArrayList<>(2);

		int nextVisitedStamp(int minStates) {
			int need = Math.max(minStates, 64);
			if (visited == null || visited.length < need) {
				visited = new int[need];
				stamp = 1;
				return 1;
			}
			int next = OpenTableBase.nextStamp(stamp, visited);
			stamp = next;
			return next;
		}

		boolean markVisited(int stateNumber, int curStamp) {
			if (stateNumber >= visited.length) {
				visited = Arrays.copyOf(visited, Math.max(stateNumber + 1, visited.length << 1));
			}
			if (visited[stateNumber] == curStamp) {
				return false;
			}
			visited[stateNumber] = curStamp;
			return true;
		}

		int pushStack(int top, @Nullable ATNState state) {
			if (state == null) {
				return -1;
			}
			if (top == stack.length) {
				stack = Arrays.copyOf(stack, top << 1);
			}
			stack[top] = state;
			int next = top + 1;
			if (next > stackPeak) {
				stackPeak = next;
			}
			return next;
		}

		void clearStack() {
			int limit = Math.min(stackPeak, stack.length);
			for (int i = 0; i < limit; i++) {
				stack[i] = null;
			}
			stackPeak = 0;
		}

		void clearAll() {
			clearStack();
			adds.clear();
			rules.clear();
			precLoops.clear();
			stops.clear();
		}

		boolean isOversized(int maxVisitedCap, int maxStackCap) {
			return (visited != null && visited.length > maxVisitedCap) || stack.length > maxStackCap;
		}
	}

	final int structuralEpoch;
	final int maxTokenType;
	final int eofBit;
	final int wordStride;
	final int stateCount;
	final int ruleCount;
	final int nullableRuleCount;
	final int ll1Stride;
	final int ll1NumDecisions;

	/**
	 * Flat {@code stateCount * wordStride} intra-rule next-token matrix
	 * (bit 0 = EPSILON, 1..maxTok, eofBit = EOF), computed lazily on first
	 * error/sync query so cold two-stage SLL parses skip walking all states.
	 */
	@Nullable
	private volatile long[] stateNextBits;
	final ATNState[] statesSnapshot;
	final long[][] ruleFirstOver;
	final long[][] ruleFollowOver;
	final boolean[] nullableRules;

	/**
	 * {@code true} iff the ATN's over-approximate zero-token rule-call graph
	 * (built over {@code optimizedTransitions} via an over-approximate
	 * nullability fixed point seeded from {@link #nullableRules}, treating all
	 * epsilon/predicate/action/precedence transitions as traversable) contains
	 * a directed cycle, any {@link RuleStopState} carrying a
	 * {@link RuleTransition}, or any unanalyzable/detached transition target.
	 * When {@code false}, no direct base-simulator BFS closure under
	 * {@code !treatEofAsEpsilon} can push the same return state twice along a
	 * single fresh push path.
	 */
	final boolean hasZeroTokenRuleCycle;

	/**
	 * Precomputed static LL(1) template ({@code 1..252} unique alt,
	 * {@code 0xFD} 1-hop caller-context {@code FOLLOW} route, {@code 0xFE}
	 * precedence-table route, {@code 0xFF} proven reject, {@code 0} dynamic).
	 */
	@Nullable
	final byte[] ll1SeedTemplate;

	/** Precomputed static precedence-LL(1) templates per decision (indexed by decision). */
	@Nullable
	final ATN.PrecedenceTable[] precedenceSeedTemplates;

	/**
	 * Lazily created 1-hop caller-context {@code FOLLOW} specialization table
	 * ({@code F07-1Hop}), populated strictly on first LL {@code 0xFD} probe so
	 * cold builds and SLL-only parses allocate {@code 0 B}.
	 */
	@Nullable
	volatile ContextFollowAnalyzer.ContextFollowTable contextFollowTable;

	/** Epoch-bound uncacheable sentinel shared across states for this summary. */
	final NoPredEpsilonSummary uncacheableSentinel;

	/** Lazily populated one-hop predicate-blind SLL {@code EMPTY_LOCAL} return memos indexed by {@code ruleIndex}. */
	private final NoPredEpsilonSummary[] sllEmptyReturns;

	ATNStaticSummary(int structuralEpoch,
					 int maxTokenType,
					 int eofBit,
					 int wordStride,
					 int stateCount,
					 int ruleCount,
					 int nullableRuleCount,
					 int ll1Stride,
					 int ll1NumDecisions,
					 @NotNull ATNState[] statesSnapshot,
					 long[][] ruleFirstOver,
					 long[][] ruleFollowOver,
					 boolean[] nullableRules,
					 boolean hasZeroTokenRuleCycle,
					 @Nullable byte[] ll1SeedTemplate,
					 @Nullable ATN.PrecedenceTable[] precedenceSeedTemplates)
	{
		this.structuralEpoch = structuralEpoch;
		this.maxTokenType = maxTokenType;
		this.eofBit = eofBit;
		this.wordStride = wordStride;
		this.stateCount = stateCount;
		this.ruleCount = ruleCount;
		this.nullableRuleCount = nullableRuleCount;
		this.ll1Stride = ll1Stride;
		this.ll1NumDecisions = ll1NumDecisions;
		this.statesSnapshot = statesSnapshot;
		this.ruleFirstOver = ruleFirstOver;
		this.ruleFollowOver = ruleFollowOver;
		this.nullableRules = nullableRules;
		this.hasZeroTokenRuleCycle = hasZeroTokenRuleCycle;
		this.ll1SeedTemplate = ll1SeedTemplate;
		this.precedenceSeedTemplates = precedenceSeedTemplates;
		this.uncacheableSentinel = new NoPredEpsilonSummary(structuralEpoch);
		this.sllEmptyReturns = new NoPredEpsilonSummary[ruleCount];
	}

	@Nullable
	ContextFollowAnalyzer.ContextFollowTable getOrCreateContextFollowTable(@NotNull ATN atn) {
		ContextFollowAnalyzer.ContextFollowTable table = contextFollowTable;
		return table != null ? table : initContextFollowTable(atn);
	}

	@Nullable
	private synchronized ContextFollowAnalyzer.ContextFollowTable initContextFollowTable(@NotNull ATN atn) {
		ContextFollowAnalyzer.ContextFollowTable table = contextFollowTable;
		if (table != null) {
			return table;
		}
		if (atn.structuralEpoch() != structuralEpoch) {
			return null;
		}
		ContextFollowAnalyzer.ContextFollowTable created = ContextFollowAnalyzer.createLazyTable(atn, this);
		if (atn.structuralEpoch() != structuralEpoch) {
			return null;
		}
		contextFollowTable = created;
		return created;
	}

	@NotNull
	private long[] ensureStateNextBits() {
		long[] bits = stateNextBits;
		if (bits != null) {
			return bits;
		}
		return initStateNextBits();
	}

	@NotNull
	private synchronized long[] initStateNextBits() {
		long[] bits = stateNextBits;
		if (bits == null) {
			bits = StaticLL1Analyzer.computeStateNextBits(statesSnapshot, maxTokenType, ruleFirstOver, nullableRules);
			stateNextBits = bits;
		}
		return bits;
	}

	/**
	 * Maps {@code token} to a bit index: the token type for an in-range user token, the EOF bit for {@link Token#EOF}, or {@code -1}.
	 * @param token token type, or {@link Token#EOF}
	 * @return that bit index, or {@code -1} when {@code token} is outside this summary
	 */
	public int bitForToken(int token) {
		if (token == Token.EOF) {
			return eofBit;
		}
		if (token >= Token.MIN_USER_TOKEN_TYPE && token <= maxTokenType) {
			return token;
		}
		return -1;
	}

	/** Returns the canonical {@code long}-word count per token bitset row. */
	public int getWordStride() {
		return wordStride;
	}

	/** Returns the maximum user token type covered by this summary. */
	public int getMaxTokenType() {
		return maxTokenType;
	}

	/** Returns the number of states covered by {@code stateNextBits}. */
	public int getStateCount() {
		return stateCount;
	}

	/** Returns {@code true} iff {@code state} can directly accept {@code token} within its rule. */
	public boolean stateAcceptsToken(int stateNumber, int token) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return false;
		}
		int bit = bitForToken(token);
		if (bit < 0) {
			return false;
		}
		return (ensureStateNextBits()[stateNumber * wordStride + (bit >>> 6)] & (1L << bit)) != 0L;
	}

	/**
	 * Returns whether {@code stateNumber} can reach its rule's {@link RuleStopState} on epsilon.
	 * @param stateNumber ATN state number
	 * @return {@code true} when that state is in range and its epsilon bit is set
	 */
	public boolean stateReachesEpsilon(int stateNumber) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return false;
		}
		return (ensureStateNextBits()[stateNumber * wordStride] & 1L) != 0L;
	}

	/**
	 * Fused single-lookup synchronization probe for {@code (stateNumber, token)},
	 * avoiding a second bounds check, volatile array load, and row multiply when
	 * {@code token} is not directly accepted by {@code stateNumber}.
	 *
	 * @param stateNumber ATN state number to probe
	 * @param token lookahead token type (or {@link Token#EOF})
	 * @return {@code 1} if {@code stateNumber} directly accepts {@code token},
	 *         {@code 0} if {@code stateNumber} reaches its {@link RuleStopState}
	 *         on epsilon, or {@code -1} otherwise
	 * @since 4.13.2.25
	 */
	public int probeStateSync(int stateNumber, int token) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return -1;
		}
		long[] bits = ensureStateNextBits();
		int row = stateNumber * wordStride;
		int bit = bitForToken(token);
		if (bit >= 0 && (bits[row + (bit >>> 6)] & (1L << bit)) != 0L) {
			return 1;
		}
		return (bits[row] & 1L) != 0L ? 0 : -1;
	}

	/** ORs all non-epsilon tokens of {@code stateNextBits[stateNumber]} into {@code dstBits}. */
	public boolean orStateNextInto(int stateNumber, @NotNull long[] dstBits) {
		if (stateNumber < 0 || stateNumber >= stateCount || dstBits.length < wordStride) {
			return false;
		}
		long[] bits = ensureStateNextBits();
		int base = stateNumber * wordStride;
		dstBits[0] |= (bits[base] & ~1L);
		for (int w = 1; w < wordStride; w++) {
			dstBits[w] |= bits[base + w];
		}
		return true;
	}

	/**
	 * Materializes a read-only {@link IntervalSet} containing the over-approximate
	 * non-epsilon next tokens recorded in {@code stateNextBits} for
	 * {@code stateNumber} (including {@link Token#EOF} if reachable).
	 *
	 * <p>Returns {@link IntervalSet#EMPTY_SET} when {@code stateNumber} is out
	 * of range or accepts no non-epsilon tokens. This reflects the static
	 * over-approximation (predicates assumed true), not {@link LL1Analyzer}.</p>
	 */
	@NotNull
	public IntervalSet getStateNextTokens(int stateNumber) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return IntervalSet.EMPTY_SET;
		}
		long[] nextBits = ensureStateNextBits();
		return ATNLl1TableSupport.materializeTokenIntervalSet(nextBits, stateNumber * wordStride, wordStride, eofBit);
	}

	/** Sentinel returned by {@link #getStaticLl1Alt} when a token is statically proven to have no viable alternative. */
	public static final int LL1_NO_VIABLE_ALT = -1;

	/** Returns the number of parser rules covered by this summary. */
	public int getRuleCount() {
		return ruleCount;
	}

	/** Sets the canonical bit for {@code token} inside {@code bits} if within range. */
	public void setBit(@NotNull long[] bits, int token) {
		int bit = bitForToken(token);
		if (bit >= 0) {
			bits[bit >>> 6] |= 1L << bit;
		}
	}

	/** Tests whether {@code token} is set in a canonical bitset {@code bits}. */
	public boolean testBit(@NotNull long[] bits, int token) {
		int bit = bitForToken(token);
		return bit >= 0 && (bits[bit >>> 6] & (1L << bit)) != 0L;
	}

	/** Returns {@code true} iff at least one bit in {@code bits[0..wordStride-1]} is set. */
	public boolean hasAnyBit(@NotNull long[] bits) {
		for (int w = 0; w < wordStride; w++) {
			if (bits[w] != 0L) {
				return true;
			}
		}
		return false;
	}

	/** Returns the number of non-epsilon tokens in rule {@code ruleIndex}'s {@code FIRST} set. */
	public int ruleFirstSize(int ruleIndex) {
		if (ruleIndex < 0 || ruleIndex >= ruleCount) {
			return 0;
		}
		long[] rf = ruleFirstOver[ruleIndex];
		int count = Long.bitCount(rf[0] & ~1L);
		for (int w = 1; w < wordStride; w++) {
			count += Long.bitCount(rf[w]);
		}
		return count;
	}

	/** Returns {@code true} iff rule {@code ruleIndex}'s {@code FIRST} set is non-empty and contained in {@code targetBits}. */
	public boolean isRuleFirstSubsetOf(int ruleIndex, @NotNull long[] targetBits) {
		if (ruleIndex < 0 || ruleIndex >= ruleCount || targetBits.length < wordStride) {
			return false;
		}
		long[] rf = ruleFirstOver[ruleIndex];
		boolean any = false;
		for (int w = 0; w < wordStride; w++) {
			long v = w == 0 ? (rf[0] & ~1L) : rf[w];
			if ((v & ~targetBits[w]) != 0L) {
				return false;
			}
			if (v != 0L) {
				any = true;
			}
		}
		return any;
	}

	/** Clears all non-epsilon tokens of rule {@code ruleIndex}'s {@code FIRST} set from {@code targetBits}. */
	public void clearRuleFirstFrom(int ruleIndex, @NotNull long[] targetBits) {
		if (ruleIndex < 0 || ruleIndex >= ruleCount || targetBits.length < wordStride) {
			return;
		}
		long[] rf = ruleFirstOver[ruleIndex];
		targetBits[0] &= ~(rf[0] & ~1L);
		for (int w = 1; w < wordStride; w++) {
			targetBits[w] &= ~rf[w];
		}
	}

	/**
	 * Queries the static LL(1) seed template for {@code (decision, tokenType)}:
	 * returns {@code 1..252} for a statically unique alternative,
	 * {@link #LL1_NO_VIABLE_ALT} ({@code -1}) for a proven reject, or {@code 0}
	 * when dynamic, caller-context, precedence, or multi-token resolution is required.
	 * @param decision decision number
	 * @param tokenType user token type
	 * @return {@code 1..252}, {@link #LL1_NO_VIABLE_ALT}, or {@code 0}
	 */
	public int getStaticLl1Alt(int decision, int tokenType) {
		byte[] tmpl = ll1SeedTemplate;
		if (tmpl == null || decision < 0 || decision >= ll1NumDecisions
			|| tokenType < Token.MIN_USER_TOKEN_TYPE || tokenType >= ll1Stride) {
			return 0;
		}
		return ATN.Ll1Table.decode(tmpl[decision * ll1Stride + tokenType] & 0xFF);
	}

	/**
	 * Queries the static precedence-LL(1) seed template for
	 * {@code (decision, precedence, tokenType)}: returns {@code 1..252} for a
	 * statically unique alternative, {@link #LL1_NO_VIABLE_ALT} ({@code -1}) for
	 * a proven reject, or {@code 0} when dynamic resolution is required.
	 *
	 * @param decision decision number
	 * @param precedence precedence level
	 * @param tokenType user token type
	 * @return {@code 1..252}, {@link #LL1_NO_VIABLE_ALT}, or {@code 0}
	 */
	public int getStaticPrecedenceLl1Alt(int decision, int precedence, int tokenType) {
		ATN.PrecedenceTable[] tables = precedenceSeedTemplates;
		if (tables == null || decision < 0 || decision >= tables.length || precedence < 0) {
			return 0;
		}
		ATN.PrecedenceTable pt = tables[decision];
		if (pt == null || precedence >= pt.rows
			|| tokenType < Token.MIN_USER_TOKEN_TYPE || tokenType >= pt.stride) {
			return 0;
		}
		return ATN.Ll1Table.decode(pt.data[precedence * pt.stride + tokenType] & 0xFF);
	}

	/** Returns the immutable static precedence template array for zero-allocation COW publication. */
	@Nullable
	ATN.PrecedenceTable[] sharedPrecedenceTemplates() {
		return precedenceSeedTemplates;
	}

	/** Returns {@code true} iff {@code dense} and {@code stride} match the static LL(1) template dimensions. */
	boolean matchesLl1Dimensions(@NotNull byte[] dense, int stride) {
		byte[] tmpl = ll1SeedTemplate;
		return tmpl != null && stride == ll1Stride && dense.length == tmpl.length;
	}

	/**
	 * Clones {@code curDense} and merges the precomputed static LL(1) template
	 * into empty ({@code 0}) slots of the fresh copy so dynamically learned
	 * entries (including any {@code overflow} keys) survive and no
	 * reader-visible array is mutated in place.
	 */
	@NotNull
	byte[] mergeLl1TemplateCopy(@NotNull byte[] curDense, int stride) {
		return mergeLl1TemplateCopy(curDense, stride, null);
	}

	@NotNull
	byte[] mergeLl1TemplateCopy(@NotNull byte[] curDense,
								int stride,
								@Nullable java.util.concurrent.ConcurrentHashMap<Long, Integer> overflow)
	{
		byte[] next = curDense.clone();
		byte[] tmpl = ll1SeedTemplate;
		if (tmpl == null || stride != ll1Stride || next.length != tmpl.length) {
			return next;
		}
		boolean checkOverflow = overflow != null && !overflow.isEmpty();
		for (int i = 0, n = tmpl.length; i < n; i++) {
			byte v = tmpl[i];
			if (v != 0 && next[i] == 0) {
				if (checkOverflow) {
					int d = i / stride;
					int tok = i - d * stride;
					if (overflow.containsKey(ATNLl1TableSupport.packLl1Key(d, tok))) {
						continue;
					}
				}
				next[i] = v;
			}
		}
		return next;
	}

	/**
	 * Returns (lazily computing and caching) the mode-typed intra-rule
	 * {@link NoPredEpsilonSummary} for {@code state} at {@link #structuralEpoch},
	 * or {@code null} if the state is a leaf, {@link RuleStopState}, precedence
	 * loop, or uncacheable.
	 */
	@Nullable
	NoPredEpsilonSummary getNoPredClosure(@NotNull ATNState state) {
		return getNoPredClosure(state, null);
	}

	@Nullable
	NoPredEpsilonSummary getNoPredClosure(@NotNull ATNState state, @Nullable MemoScratch scratch) {
		NoPredEpsilonSummary cached = state.noPredClosure;
		if (cached != null && cached.epoch == structuralEpoch) {
			return cached.uncacheable ? null : cached;
		}
		MemoScratch active = scratch != null ? scratch : new MemoScratch();
		NoPredEpsilonSummary computed = computeIntraRuleNoPredClosure(state, stateCount, structuralEpoch, active);
		state.noPredClosure = computed != null ? computed : uncacheableSentinel;
		return computed;
	}

	/**
	 * One-hop predicate-blind SLL {@code EMPTY_LOCAL} rule-stop return memo for
	 * {@code stopState}: collapses direct caller-continuation epsilon walks up
	 * to enclosing {@link RuleStopState}s for non-precedence
	 * {@code !collectPredicates && !treatEofAsEpsilon} closure. Enclosing
	 * {@link RuleStopState}s are handed back to the dynamic rule-stop walker.
	 */
	@Nullable
	NoPredEpsilonSummary getSllEmptyReturn(@NotNull RuleStopState stopState) {
		return getSllEmptyReturn(stopState, null);
	}

	@Nullable
	NoPredEpsilonSummary getSllEmptyReturn(@NotNull RuleStopState stopState, @Nullable MemoScratch scratch) {
		int r = stopState.ruleIndex;
		if (r < 0 || r >= sllEmptyReturns.length) {
			return null;
		}
		NoPredEpsilonSummary cached = sllEmptyReturns[r];
		if (cached != null) {
			return cached.uncacheable ? null : cached;
		}
		MemoScratch active = scratch != null ? scratch : new MemoScratch();
		NoPredEpsilonSummary computed = computeSllEmptyReturn(stopState, stateCount, structuralEpoch, active);
		sllEmptyReturns[r] = computed != null ? computed : uncacheableSentinel;
		return computed;
	}

	@Nullable
	private static NoPredEpsilonSummary computeIntraRuleNoPredClosure(@NotNull ATNState start,
																	  int stateCount,
																	  int epoch,
																	  @NotNull MemoScratch scratch)
	{
		if (start.stateType == ATNState.RULE_STOP || start.pureLeaf) {
			return null;
		}
		if (start.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) start).precedenceRuleDecision) {
			return null;
		}
		if (start.frozenOptimizedTransitions() == null) {
			return null;
		}
		int curStamp = scratch.nextVisitedStamp(stateCount);
		int top = scratch.pushStack(0, start);
		return runMemoDfs(scratch, top, curStamp, stateCount, epoch);
	}

	@Nullable
	private static NoPredEpsilonSummary computeSllEmptyReturn(@NotNull RuleStopState stopStart,
															  int stateCount,
															  int epoch,
															  @NotNull MemoScratch scratch)
	{
		Transition[] rootFrozen = stopStart.frozenOptimizedTransitions();
		if (rootFrozen == null || rootFrozen.length == 0) {
			return null;
		}
		int curStamp = scratch.nextVisitedStamp(stateCount);
		int top = 0;
		boolean handoff = false;
		try {
			top = pushSllReturnRoots(scratch, rootFrozen);
			if (top < 0) {
				return null;
			}
			reverseRange(scratch.stack, 0, top);
			if (stopStart.stateNumber >= 0) {
				scratch.markVisited(stopStart.stateNumber, curStamp);
			}
			handoff = true;
		}
		finally {
			if (!handoff) {
				scratch.clearAll();
			}
		}
		return runMemoDfs(scratch, top, curStamp, stateCount, epoch);
	}

	private static int pushSllReturnRoots(@NotNull MemoScratch scratch, @NotNull Transition[] rootFrozen) {
		int top = 0;
		for (int i = 0; i < rootFrozen.length; i++) {
			Transition t = rootFrozen[i];
			if (!t.epsilon) {
				continue;
			}
			int st = t.serializationType;
			if (st == Transition.EPSILON) {
				top = scratch.pushStack(top, t.target);
				if (top < 0) {
					return -1;
				}
			}
			else if (st == Transition.RULE) {
				addUniqueRuleTransition(scratch.rules, (RuleTransition) t);
			}
			else {
				return -1;
			}
		}
		return top;
	}

	@Nullable
	private static NoPredEpsilonSummary runMemoDfs(@NotNull MemoScratch scratch,
												   int initialTop,
												   int curStamp,
												   int stateCount,
												   int epoch)
	{
		int top = initialTop;
		ATNState[] addArr;
		RuleTransition[] ruleArr;
		ATNState[] precArr;
		ATNState[] stopArr;
		try {
			while (top > 0) {
				ATNState u = scratch.stack[--top];
				int usn = u.stateNumber;
				if (usn < 0) {
					return null;
				}
				if (!scratch.markVisited(usn, curStamp)) {
					continue;
				}
				int step = stepMemoState(scratch, u, top);
				if (step < 0) {
					return null;
				}
				top = step;
			}
			addArr = toStateArray(scratch.adds);
			ruleArr = scratch.rules.isEmpty() ? NoPredEpsilonSummary.EMPTY_RULES
				: scratch.rules.toArray(new RuleTransition[scratch.rules.size()]);
			precArr = toStateArray(scratch.precLoops);
			stopArr = toStateArray(scratch.stops);
		}
		finally {
			scratch.clearAll();
		}
		return new NoPredEpsilonSummary(epoch, addArr, ruleArr, precArr, stopArr, stateCount, scratch);
	}

	private static int stepMemoState(@NotNull MemoScratch scratch, @NotNull ATNState u, int top) {
		if (u.stateType == ATNState.RULE_STOP) {
			scratch.stops.add(u);
			return top;
		}
		if (u.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) u).precedenceRuleDecision) {
			if (!u.epsilonOnlyTransitions) {
				return -1;
			}
			scratch.precLoops.add(u);
			return top;
		}
		if (!u.epsilonOnlyTransitions) {
			scratch.adds.add(u);
		}
		Transition[] frozen = u.frozenOptimizedTransitions();
		return frozen != null ? pushMemoTransitions(scratch, frozen, top) : -1;
	}

	@NotNull
	private static ATNState[] toStateArray(@NotNull ArrayList<ATNState> list) {
		return list.isEmpty() ? NoPredEpsilonSummary.EMPTY_STATES : list.toArray(new ATNState[list.size()]);
	}

	private static int pushMemoTransitions(@NotNull MemoScratch scratch, @NotNull Transition[] frozen, int top) {
		int pushStart = top;
		for (int i = 0, n = frozen.length; i < n; i++) {
			Transition t = frozen[i];
			if (!t.epsilon) {
				continue;
			}
			switch (t.serializationType) {
			case Transition.EPSILON:
			case Transition.PREDICATE:
			case Transition.PRECEDENCE:
			case Transition.ACTION:
				top = scratch.pushStack(top, t.target);
				if (top < 0) {
					return -1;
				}
				break;
			case Transition.RULE:
				addUniqueRuleTransition(scratch.rules, (RuleTransition) t);
				break;
			default:
				return -1;
			}
		}
		reverseRange(scratch.stack, pushStart, top);
		return top;
	}

	private static void reverseRange(@NotNull ATNState[] stack, int fromInclusive, int toExclusive) {
		for (int lo = fromInclusive, hi = toExclusive - 1; lo < hi; lo++, hi--) {
			ATNState tmp = stack[lo];
			stack[lo] = stack[hi];
			stack[hi] = tmp;
		}
	}

	private static void addUniqueRuleTransition(@NotNull ArrayList<RuleTransition> rules, @NotNull RuleTransition rt) {
		for (int k = 0, rn = rules.size(); k < rn; k++) {
			RuleTransition ex = rules.get(k);
			if (ex == rt || (ex.target == rt.target
				&& ex.followState == rt.followState
				&& ex.optimizedTailCall == rt.optimizedTailCall)) {
				return;
			}
		}
		rules.add(rt);
	}
}
