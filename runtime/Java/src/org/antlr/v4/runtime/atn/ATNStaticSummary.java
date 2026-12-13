/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;

/**
 * Immutable grammar-level static analysis summary attached to a parser
 * {@link ATN}, unifying Vermillion-style monotone {@code FIRST}/{@code FOLLOW}
 * fixed points, bi-directional static LL(1) + precedence-LL(1) seed templates,
 * zero-volatile per-state next-token bitsets, mode-typed intra-rule
 * {@code NoPredEpsilonSummary} tables, one-hop predicate-blind SLL
 * {@code EMPTY_LOCAL} rule-stop return memos, and structural delimiter/anchor
 * metadata for resilient error recovery.
 *
 * <p><strong>Canonical bitset encoding (INV-1):</strong> Every bitset row has
 * length {@code wordStride} {@code long} words where bit {@code 0} is
 * {@code BIT_EPSILON}, bits {@code 1..maxTokenType} correspond directly to
 * user token types, and bit {@code eofBit} ({@code maxTokenType + 1}) encodes
 * {@link Token#EOF}.</p>
 *
 * <p>Exposed as {@code public final} solely so {@code org.antlr.v4.runtime}
 * components ({@link org.antlr.v4.runtime.DefaultErrorStrategy},
 * {@link org.antlr.v4.runtime.ResilientErrorStrategy},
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
							 int stateCount)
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
						ATNState leaf = resolveDirectSingleLeaf(ruleTransitions[i].target, stateCount, epoch);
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
		private static ATNState resolveDirectSingleLeaf(@Nullable ATNState target, int stateCount, int expectedEpoch) {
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
			if (target.stateType == ATNState.RULE_STOP
				|| (target.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) target).precedenceRuleDecision)
				|| target.frozenOptimizedTransitions() == null) {
				return null;
			}
			BitSet visited = new BitSet(Math.min(stateCount, 128));
			ATNState[] stack = new ATNState[8];
			int top = 0;
			stack[top++] = target;
			ATNState uniqueLeaf = null;
			while (top > 0) {
				ATNState u = stack[--top];
				int usn = u.stateNumber;
				if (usn < 0) {
					return null;
				}
				if (visited.get(usn)) {
					continue;
				}
				visited.set(usn);
				if (u.stateType == ATNState.RULE_STOP
					|| (u.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) u).precedenceRuleDecision)) {
					return null;
				}
				if (!u.epsilonOnlyTransitions) {
					if (uniqueLeaf != null) {
						return null;
					}
					uniqueLeaf = u;
				}
				Transition[] frozen = u.frozenOptimizedTransitions();
				if (frozen == null) {
					return null;
				}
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
						if (top == stack.length) {
							stack = Arrays.copyOf(stack, stack.length << 1);
						}
						stack[top++] = t.target;
						break;
					default:
						return null;
					}
				}
			}
			return uniqueLeaf;
		}
	}

	/**
	 * Structural token classification derived from {@link Vocabulary} + ATN
	 * for {@link org.antlr.v4.runtime.ResilientErrorStrategy}.
	 */
	public static final class StructuralTokens {
		private final long[] anchorBits;
		private final long[] openerBits;
		private final long[] closerBits;
		private final int[] closerForOpener;
		private final int[] openerForCloser;
		private final int maxTok;

		StructuralTokens(long[] anchorBits, long[] openerBits, long[] closerBits,
						 int[] closerForOpener, int[] openerForCloser, int maxTok) {
			this.anchorBits = anchorBits;
			this.openerBits = openerBits;
			this.closerBits = closerBits;
			this.closerForOpener = closerForOpener;
			this.openerForCloser = openerForCloser;
			this.maxTok = maxTok;
		}

		public boolean isAnchor(int tokenType) {
			return tokenType >= 1 && tokenType <= maxTok
				&& (anchorBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
		}

		public boolean isOpener(int tokenType) {
			return tokenType >= 1 && tokenType <= maxTok
				&& (openerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
		}

		public boolean isCloser(int tokenType) {
			return tokenType >= 1 && tokenType <= maxTok
				&& (closerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
		}

		public int matchingCloser(int openerType) {
			return (openerType >= 1 && openerType <= maxTok) ? closerForOpener[openerType] : Token.INVALID_TYPE;
		}

		public int matchingOpener(int closerType) {
			return (closerType >= 1 && closerType <= maxTok) ? openerForCloser[closerType] : Token.INVALID_TYPE;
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

	/** Flat {@code stateCount * wordStride} intra-rule next-token matrix (bit 0 = EPSILON, 1..maxTok, eofBit = EOF). */
	final long[] stateNextBits;
	final long[][] ruleFirstOver;
	final long[][] ruleFollowOver;
	final boolean[] nullableRules;

	/** Precomputed static LL(1) template ({@code 1..254} unique alt, {@code 0xFF} proven reject, {@code 0} dynamic). */
	@Nullable
	final byte[] ll1SeedTemplate;

	/** Precomputed static precedence-LL(1) templates per decision (indexed by decision). */
	@Nullable
	final ATN.PrecedenceTable[] precedenceSeedTemplates;

	/** Epoch-bound uncacheable sentinel shared across states for this summary. */
	final NoPredEpsilonSummary uncacheableSentinel;

	/** Lazily populated one-hop predicate-blind SLL {@code EMPTY_LOCAL} return memos indexed by {@code ruleIndex}. */
	private final NoPredEpsilonSummary[] sllEmptyReturns;

	private static final class StructuralTokensEntry {
		final Vocabulary vocab;
		final StructuralTokens tokens;

		StructuralTokensEntry(@NotNull Vocabulary vocab, @NotNull StructuralTokens tokens) {
			this.vocab = vocab;
			this.tokens = tokens;
		}
	}

	/** Lazily cached structural token classification published atomically with its Vocabulary. */
	private volatile StructuralTokensEntry cachedStructEntry;

	ATNStaticSummary(int structuralEpoch,
					 int maxTokenType,
					 int eofBit,
					 int wordStride,
					 int stateCount,
					 int ruleCount,
					 int nullableRuleCount,
					 int ll1Stride,
					 int ll1NumDecisions,
					 long[] stateNextBits,
					 long[][] ruleFirstOver,
					 long[][] ruleFollowOver,
					 boolean[] nullableRules,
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
		this.stateNextBits = stateNextBits;
		this.ruleFirstOver = ruleFirstOver;
		this.ruleFollowOver = ruleFollowOver;
		this.nullableRules = nullableRules;
		this.ll1SeedTemplate = ll1SeedTemplate;
		this.precedenceSeedTemplates = precedenceSeedTemplates;
		this.uncacheableSentinel = new NoPredEpsilonSummary(structuralEpoch);
		this.sllEmptyReturns = new NoPredEpsilonSummary[ruleCount];
	}

	/** Maps a token type into canonical bit index ({@code 1..maxTokenType}, {@code eofBit} for EOF, {@code -1} out of range). */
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

	/** Returns {@code true} iff {@code state} can directly accept {@code token} within its rule (zero volatile reads). */
	public boolean stateAcceptsToken(int stateNumber, int token) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return false;
		}
		int bit = bitForToken(token);
		if (bit < 0) {
			return false;
		}
		return (stateNextBits[stateNumber * wordStride + (bit >>> 6)] & (1L << bit)) != 0L;
	}

	/** Returns {@code true} iff {@code state} can reach its rule's {@link RuleStopState} on epsilon. */
	public boolean stateReachesEpsilon(int stateNumber) {
		if (stateNumber < 0 || stateNumber >= stateCount) {
			return false;
		}
		return (stateNextBits[stateNumber * wordStride] & 1L) != 0L;
	}

	/** ORs all non-epsilon tokens of {@code stateNextBits[stateNumber]} into {@code dstBits}. */
	public boolean orStateNextInto(int stateNumber, @NotNull long[] dstBits) {
		if (stateNumber < 0 || stateNumber >= stateCount || dstBits.length < wordStride) {
			return false;
		}
		int base = stateNumber * wordStride;
		dstBits[0] |= (stateNextBits[base] & ~1L);
		for (int w = 1; w < wordStride; w++) {
			dstBits[w] |= stateNextBits[base + w];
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
		int base = stateNumber * wordStride;
		boolean any = (stateNextBits[base] & ~1L) != 0L;
		for (int w = 1; !any && w < wordStride; w++) {
			any = stateNextBits[base + w] != 0L;
		}
		if (!any) {
			return IntervalSet.EMPTY_SET;
		}
		IntervalSet set = new IntervalSet();
		for (int w = 0; w < wordStride; w++) {
			long bits = (w == 0) ? (stateNextBits[base] & ~1L) : stateNextBits[base + w];
			while (bits != 0L) {
				int bit = Long.numberOfTrailingZeros(bits);
				bits &= bits - 1L;
				int idx = (w << 6) + bit;
				if (idx == eofBit) {
					set.add(Token.EOF);
				}
				else if (idx >= Token.MIN_USER_TOKEN_TYPE && idx <= maxTokenType) {
					set.add(idx);
				}
			}
		}
		set.setReadonly(true);
		return set;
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
	 * returns {@code 1..254} for a statically unique alternative,
	 * {@link #LL1_NO_VIABLE_ALT} ({@code -1}) for a proven reject, or {@code 0}
	 * when dynamic/multi-token resolution is required.
	 */
	public int getStaticLl1Alt(int decision, int tokenType) {
		byte[] tmpl = ll1SeedTemplate;
		if (tmpl == null || decision < 0 || decision >= ll1NumDecisions
			|| tokenType < Token.MIN_USER_TOKEN_TYPE || tokenType >= ll1Stride) {
			return 0;
		}
		int v = tmpl[decision * ll1Stride + tokenType] & 0xFF;
		if (v == ATN.LL1_NO_VIABLE_ALT) {
			return LL1_NO_VIABLE_ALT;
		}
		return v;
	}

	/**
	 * Queries the static precedence-LL(1) seed template for
	 * {@code (decision, precedence, tokenType)}: returns {@code 1..254} for a
	 * statically unique alternative, {@link #LL1_NO_VIABLE_ALT} ({@code -1}) for
	 * a proven reject, or {@code 0} when dynamic resolution is required.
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
		int v = pt.data[precedence * pt.stride + tokenType] & 0xFF;
		if (v == ATN.LL1_NO_VIABLE_ALT) {
			return LL1_NO_VIABLE_ALT;
		}
		return v;
	}

	/** Returns {@code true} iff {@code dense} and {@code stride} match the static LL(1) template dimensions. */
	boolean matchesLl1Dimensions(@NotNull byte[] dense, int stride) {
		byte[] tmpl = ll1SeedTemplate;
		return tmpl != null && stride == ll1Stride && dense.length == tmpl.length;
	}

	/**
	 * Clones {@code curDense} and merges the precomputed static LL(1) template
	 * into empty ({@code 0}) slots of the fresh copy so dynamically learned
	 * entries survive and no reader-visible array is mutated in place.
	 */
	@NotNull
	byte[] mergeLl1TemplateCopy(@NotNull byte[] curDense, int stride) {
		byte[] next = curDense.clone();
		byte[] tmpl = ll1SeedTemplate;
		if (tmpl == null || stride != ll1Stride || next.length != tmpl.length) {
			return next;
		}
		for (int i = 0, n = tmpl.length; i < n; i++) {
			byte v = tmpl[i];
			if (v != 0 && next[i] == 0) {
				next[i] = v;
			}
		}
		return next;
	}

	/** Creates a fresh mutable copy of the static precedence-LL(1) tables for {@link ATN#precedenceLL1}. */
	@Nullable
	ATN.PrecedenceTable[] copyPrecedenceTemplates() {
		ATN.PrecedenceTable[] src = precedenceSeedTemplates;
		if (src == null) {
			return null;
		}
		ATN.PrecedenceTable[] copy = new ATN.PrecedenceTable[src.length];
		for (int i = 0; i < src.length; i++) {
			ATN.PrecedenceTable t = src[i];
			if (t != null) {
				copy[i] = new ATN.PrecedenceTable(t.data.clone(), t.stride, t.rows);
			}
		}
		return copy;
	}

	/**
	 * Returns (lazily computing and caching) the mode-typed intra-rule
	 * {@link NoPredEpsilonSummary} for {@code state} at {@link #structuralEpoch},
	 * or {@code null} if the state is a leaf, {@link RuleStopState}, precedence
	 * loop, or uncacheable.
	 */
	@Nullable
	NoPredEpsilonSummary getNoPredClosure(@NotNull ATNState state) {
		NoPredEpsilonSummary cached = state.noPredClosure;
		if (cached != null && cached.epoch == structuralEpoch) {
			return cached.uncacheable ? null : cached;
		}
		NoPredEpsilonSummary computed = computeIntraRuleNoPredClosure(state, stateCount, structuralEpoch);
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
		int r = stopState.ruleIndex;
		if (r < 0 || r >= sllEmptyReturns.length) {
			return null;
		}
		NoPredEpsilonSummary cached = sllEmptyReturns[r];
		if (cached != null) {
			return cached.uncacheable ? null : cached;
		}
		NoPredEpsilonSummary computed = computeSllEmptyReturn(stopState, stateCount, structuralEpoch);
		sllEmptyReturns[r] = computed != null ? computed : uncacheableSentinel;
		return computed;
	}

	@Nullable
	private static NoPredEpsilonSummary computeIntraRuleNoPredClosure(@NotNull ATNState start, int stateCount, int epoch) {
		if (start.stateType == ATNState.RULE_STOP || start.pureLeaf) {
			return null;
		}
		if (start.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) start).precedenceRuleDecision) {
			return null;
		}
		if (start.frozenOptimizedTransitions() == null) {
			return null;
		}

		BitSet visited = new BitSet(Math.min(stateCount, 256));
		ATNState[] stack = new ATNState[16];
		int top = 0;
		stack[top++] = start;

		ArrayList<ATNState> adds = null;
		ArrayList<RuleTransition> rules = null;
		ArrayList<ATNState> precLoops = null;
		ArrayList<ATNState> stops = null;

		while (top > 0) {
			ATNState u = stack[--top];
			int usn = u.stateNumber;
			if (usn < 0) {
				return null;
			}
			if (visited.get(usn)) {
				continue;
			}
			visited.set(usn);

			if (u.stateType == ATNState.RULE_STOP) {
				if (stops == null) {
					stops = new ArrayList<>(2);
				}
				stops.add(u);
				continue;
			}
			if (u.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) u).precedenceRuleDecision) {
				if (!u.epsilonOnlyTransitions) {
					return null;
				}
				if (precLoops == null) {
					precLoops = new ArrayList<>(2);
				}
				precLoops.add(u);
				continue;
			}
			if (!u.epsilonOnlyTransitions) {
				if (adds == null) {
					adds = new ArrayList<>(4);
				}
				adds.add(u);
			}
			Transition[] frozen = u.frozenOptimizedTransitions();
			if (frozen == null) {
				return null;
			}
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
					if (top == stack.length) {
						stack = Arrays.copyOf(stack, stack.length << 1);
					}
					stack[top++] = t.target;
					break;
				case Transition.RULE:
					rules = addUniqueRuleTransition(rules, (RuleTransition) t);
					break;
				default:
					return null;
				}
			}
			for (int lo = pushStart, hi = top - 1; lo < hi; lo++, hi--) {
				ATNState tmp = stack[lo];
				stack[lo] = stack[hi];
				stack[hi] = tmp;
			}
		}

		return new NoPredEpsilonSummary(
			epoch,
			adds != null ? adds.toArray(new ATNState[adds.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			rules != null ? rules.toArray(new RuleTransition[rules.size()]) : NoPredEpsilonSummary.EMPTY_RULES,
			precLoops != null ? precLoops.toArray(new ATNState[precLoops.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			stops != null ? stops.toArray(new ATNState[stops.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			stateCount);
	}

	private static ArrayList<RuleTransition> addUniqueRuleTransition(@Nullable ArrayList<RuleTransition> rules,
																	 @NotNull RuleTransition rt) {
		if (rules == null) {
			rules = new ArrayList<>(4);
			rules.add(rt);
			return rules;
		}
		for (int k = 0, rn = rules.size(); k < rn; k++) {
			RuleTransition ex = rules.get(k);
			if (ex == rt || (ex.target == rt.target
				&& ex.followState == rt.followState
				&& ex.optimizedTailCall == rt.optimizedTailCall)) {
				return rules;
			}
		}
		rules.add(rt);
		return rules;
	}

	/**
	 * Computes the one-hop predicate-blind SLL {@code EMPTY_LOCAL} return memo
	 * starting from the outgoing caller-FOLLOW transitions of {@code stopStart}
	 * under {@code EMPTY_LOCAL}, {@code !collectPredicates},
	 * {@code !treatEofAsEpsilon}, and non-precedence (or already
	 * precedence-suppressed) decision mode.
	 */
	@Nullable
	private static NoPredEpsilonSummary computeSllEmptyReturn(@NotNull RuleStopState stopStart, int stateCount, int epoch) {
		Transition[] rootFrozen = stopStart.frozenOptimizedTransitions();
		if (rootFrozen == null || rootFrozen.length == 0) {
			return null;
		}
		BitSet visited = new BitSet(Math.min(stateCount, 256));
		ATNState[] stack = new ATNState[32];
		int top = 0;

		ArrayList<ATNState> adds = null;
		ArrayList<RuleTransition> rules = null;
		ArrayList<ATNState> precLoops = null;
		ArrayList<ATNState> stops = null;

		int rootStart = top;
		for (int i = 0; i < rootFrozen.length; i++) {
			Transition t = rootFrozen[i];
			if (!t.epsilon) {
				continue;
			}
			int st = t.serializationType;
			if (st == Transition.EPSILON) {
				if (top == stack.length) {
					stack = Arrays.copyOf(stack, stack.length << 1);
				}
				stack[top++] = t.target;
			}
			else if (st == Transition.RULE) {
				rules = addUniqueRuleTransition(rules, (RuleTransition) t);
			}
			else {
				return null;
			}
		}
		for (int lo = rootStart, hi = top - 1; lo < hi; lo++, hi--) {
			ATNState tmp = stack[lo];
			stack[lo] = stack[hi];
			stack[hi] = tmp;
		}
		if (stopStart.stateNumber >= 0) {
			visited.set(stopStart.stateNumber);
		}

		while (top > 0) {
			ATNState u = stack[--top];
			int usn = u.stateNumber;
			if (usn < 0) {
				return null;
			}
			if (visited.get(usn)) {
				continue;
			}
			visited.set(usn);

			if (u.stateType == ATNState.RULE_STOP) {
				if (stops == null) {
					stops = new ArrayList<>(2);
				}
				stops.add(u);
				continue;
			}
			if (u.stateType == ATNState.STAR_LOOP_ENTRY && ((StarLoopEntryState) u).precedenceRuleDecision) {
				if (!u.epsilonOnlyTransitions) {
					return null;
				}
				if (precLoops == null) {
					precLoops = new ArrayList<>(2);
				}
				precLoops.add(u);
				continue;
			}
			if (!u.epsilonOnlyTransitions) {
				if (adds == null) {
					adds = new ArrayList<>(8);
				}
				adds.add(u);
			}
			Transition[] frozen = u.frozenOptimizedTransitions();
			if (frozen == null) {
				return null;
			}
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
					if (top == stack.length) {
						stack = Arrays.copyOf(stack, stack.length << 1);
					}
					stack[top++] = t.target;
					break;
				case Transition.RULE:
					rules = addUniqueRuleTransition(rules, (RuleTransition) t);
					break;
				default:
					return null;
				}
			}
			for (int lo = pushStart, hi = top - 1; lo < hi; lo++, hi--) {
				ATNState tmp = stack[lo];
				stack[lo] = stack[hi];
				stack[hi] = tmp;
			}
		}

		return new NoPredEpsilonSummary(
			epoch,
			adds != null ? adds.toArray(new ATNState[adds.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			rules != null ? rules.toArray(new RuleTransition[rules.size()]) : NoPredEpsilonSummary.EMPTY_RULES,
			precLoops != null ? precLoops.toArray(new ATNState[precLoops.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			stops != null ? stops.toArray(new ATNState[stops.size()]) : NoPredEpsilonSummary.EMPTY_STATES,
			stateCount);
	}

	/**
	 * Lazily derives and caches structural delimiter pairs and keyword anchor
	 * masks from {@code vocab} for {@link org.antlr.v4.runtime.ResilientErrorStrategy},
	 * publishing {@code (vocab, tokens)} atomically via one volatile reference.
	 */
	@NotNull
	public StructuralTokens getStructuralTokens(@NotNull Vocabulary vocab) {
		StructuralTokensEntry entry = cachedStructEntry;
		if (entry != null && entry.vocab == vocab) {
			return entry.tokens;
		}
		StructuralTokens built = buildStructuralTokens(vocab, maxTokenType, wordStride);
		cachedStructEntry = new StructuralTokensEntry(vocab, built);
		return built;
	}

	/**
	 * Builds structural delimiter and anchor masks directly from {@code vocab}
	 * (fallback when an ATN was constructed manually without deserialization).
	 */
	@NotNull
	public static StructuralTokens fromVocabulary(@NotNull Vocabulary vocab, int maxTokenType) {
		int maxTok = Math.max(0, maxTokenType);
		int words = ((maxTok + 1) >>> 6) + 1;
		return buildStructuralTokens(vocab, maxTok, words);
	}

	private static StructuralTokens buildStructuralTokens(Vocabulary vocab, int maxTok, int words) {
		long[] anchors = new long[words];
		long[] openers = new long[words];
		long[] closers = new long[words];
		int[] closerFor = new int[maxTok + 1];
		int[] openerFor = new int[maxTok + 1];
		int lParen = Token.INVALID_TYPE;
		int rParen = Token.INVALID_TYPE;
		int lBrace = Token.INVALID_TYPE;
		int rBrace = Token.INVALID_TYPE;
		int lBrack = Token.INVALID_TYPE;
		int rBrack = Token.INVALID_TYPE;
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= maxTok; t++) {
			String lit = vocab.getLiteralName(t);
			if (lit == null || lit.length() < 3 || lit.charAt(0) != '\'' || lit.charAt(lit.length() - 1) != '\'') {
				continue;
			}
			int len = lit.length();
			if (len == 3) {
				char ch = lit.charAt(1);
				switch (ch) {
				case '(':
					if (lParen == Token.INVALID_TYPE) lParen = t;
					break;
				case ')':
					if (rParen == Token.INVALID_TYPE) rParen = t;
					break;
				case '{':
					if (lBrace == Token.INVALID_TYPE) lBrace = t;
					break;
				case '}':
					if (rBrace == Token.INVALID_TYPE) rBrace = t;
					break;
				case '[':
					if (lBrack == Token.INVALID_TYPE) lBrack = t;
					break;
				case ']':
					if (rBrack == Token.INVALID_TYPE) rBrack = t;
					break;
				case ';':
					anchors[t >>> 6] |= 1L << t;
					break;
				default:
					break;
				}
			}
			else if (isStructuralAnchorLiteral(lit.substring(1, len - 1))) {
				anchors[t >>> 6] |= 1L << t;
			}
		}
		pairDelimiters(lParen, rParen, openers, closers, closerFor, openerFor);
		pairDelimiters(lBrace, rBrace, openers, closers, closerFor, openerFor);
		pairDelimiters(lBrack, rBrack, openers, closers, closerFor, openerFor);
		return new StructuralTokens(anchors, openers, closers, closerFor, openerFor, maxTok);
	}

	private static void pairDelimiters(int open, int close, long[] openers, long[] closers,
									   int[] closerFor, int[] openerFor) {
		if (open > 0 && close > 0) {
			openers[open >>> 6] |= 1L << open;
			closers[close >>> 6] |= 1L << close;
			closerFor[open] = close;
			openerFor[close] = open;
		}
	}

	private static boolean isStructuralAnchorLiteral(String raw) {
		return "then".equals(raw) || "else".equals(raw)
			|| "elif".equals(raw) || "elsif".equals(raw) || "elseif".equals(raw)
			|| "end".equals(raw) || "catch".equals(raw) || "finally".equals(raw)
			|| "do".equals(raw) || "fi".equals(raw) || "done".equals(raw);
	}
}
