/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic finite automaton cache attached to an ANTLR ATN decision or
 * lexer mode, mapping lookahead token sequences to target {@link DFAState}s.
 */
public class DFA {
	/** A set of all DFA states. Use {@link Map} so we can get old state back
	 *  ({@link Set} only allows you to see if it's there).
	 *
	 * <p>Note that this collection of states holds the DFA states for both SLL
	 * and LL prediction. Only the start state needs to be differentiated for
	 * these cases, which is tracked by the {@link #s0} and {@link #s0full}
	 * fields.</p>
     */
    @NotNull
	public final ConcurrentMap<DFAState, DFAState> states = new ConcurrentHashMap<>();

	/**
	 * This is the start state for SLL prediction.
	 *
	 * <p>When {@link #isPrecedenceDfa} is {@code true}, this state is not used
	 * directly. Rather, {@link #getPrecedenceStartState} is used to obtain the
	 * true SLL start state by traversing an outgoing edge corresponding to the
	 * current precedence level in the parser.</p>
	 */
	@NotNull
	public final AtomicReference<DFAState> s0 = new AtomicReference<>();

	/**
	 * This is the start state for full context prediction.
	 *
	 * @see #s0
	 */
	@NotNull
	public final AtomicReference<DFAState> s0full = new AtomicReference<>();

	public final int decision;

	/** From which ATN state did we create this DFA? */
	@NotNull
	public final ATNState atnStartState;

	private final AtomicInteger nextStateNumber = new AtomicInteger();

	/** Monotonic counter incremented on {@link #clear()} to invalidate auxiliary caches. */
	private final AtomicInteger clearEpoch = new AtomicInteger();

	/**
	 * This is the backing field for {@link #getMinDfaEdge()}.
	 */
	private final int minDfaEdge;

	/**
	 * This is the backing field for {@link #getMaxDfaEdge()}.
	 */
	private final int maxDfaEdge;

	/**
	 * This field initializes the outgoing edge map for the special starting DFA
	 * state created for precedence DFAs.
	 *
	 * <p>The range of allowed values assigned to this map represent the
	 * precedence levels for which an edge will be stored in the DFA. If a
	 * precedence level is encountered outside this range, the DFA will not be
	 * able to hold an edge pointing to the start state for the decision, so
	 * prediction for this precedence level will always result in recomputing
	 * the start state. Should this occur, the existing start state can still be
	 * located within {@link #states} so outgoing edges starting from the start
	 * state will not be dropped.</p>
	 */
	@NotNull
	private static final EmptyEdgeMap<DFAState> EMPTY_PRECEDENCE_EDGES =
		EmptyEdgeMap.forDfa(0, 200);

	/**
	 * This is the backing field for {@link #getEmptyEdgeMap()}.
	 */
	@NotNull
	private final EmptyEdgeMap<DFAState> emptyEdgeMap;

	/**
	 * This is the backing field for {@link #getEmptyContextEdgeMap()}.
	 */
	@NotNull
	private final EmptyEdgeMap<DFAState> emptyContextEdgeMap;

	/**
	 * {@code true} if this DFA is for a precedence decision; otherwise,
	 * {@code false}. This is the backing field for {@link #isPrecedenceDfa}.
	 */
	private final boolean precedenceDfa;

	private static final byte FLAG_CR_FREE = 1;
	private static final byte FLAG_CR_SELF_LOOPS = 2;

	/**
	 * Statically precomputed bitmask of ASCII code points {@code 0..63}
	 * (excluding {@code '\r'}) for a lexer mode whose start state ({@link #s0})
	 * deterministically transitions to a single statically sealed
	 * {@code -> skip} ASCII self-loop state. Stored per lexer-mode {@link DFA}
	 * rather than per {@link DFAState} so {@link DFAState}'s hot edge fields
	 * stay compact in cache line 0.
	 */
	private volatile long fastSkipLo;

	/** Bit-packed CR properties ({@link #FLAG_CR_FREE}, {@link #FLAG_CR_SELF_LOOPS}) for {@link #fastSkipLo}. */
	private volatile byte fastSkipFlags;

	/**
	 * Statically precomputed bitmask of ASCII code points {@code 0..63}
	 * (excluding {@code '\r'}) for a lexer mode whose start state ({@link #s0})
	 * deterministically transitions to a single statically sealed
	 * {@code -> channel(c)} ASCII self-loop state.
	 */
	private volatile long fastHiddenLo;

	/** Target channel of {@link #fastHiddenLo}, or {@code -1} when inactive. */
	private volatile int fastHiddenChannel = -1;

	/** Bit-packed CR properties ({@link #FLAG_CR_FREE}, {@link #FLAG_CR_SELF_LOOPS}) for {@link #fastHiddenLo}. */
	private volatile byte fastHiddenFlags;

	/**
	 * Constructs a {@link DFA} instance associated with a lexer mode.
	 *
	 * <p>The start state for a {@link DFA} constructed with this method should
	 * be a {@link TokensStartState}, which is the start state for a lexer mode.
	 * The prediction made by this DFA determines the lexer rule which matches
	 * the current input.</p>
	 *
	 * @param atnStartState The start state for the mode.
	 */
	public DFA(@NotNull ATNState atnStartState) {
		this(atnStartState, 0);
	}

	private static final ATNConfigSet EMPTY_READONLY_CONFIGS = new ATNConfigSet().clone(true);
	private static final EmptyEdgeMap<DFAState> EMPTY_LEXER_EDGES =
		EmptyEdgeMap.forDfa(LexerATNSimulator.MIN_DFA_EDGE, LexerATNSimulator.MAX_DFA_EDGE);

	/**
	 * Constructs a {@link DFA} instance associated with a decision.
	 *
	 * @param atnStartState The decision associated with this DFA.
	 * @param decision The decision number.
	 */
	public DFA(@NotNull ATNState atnStartState, int decision) {
		this.atnStartState = atnStartState;
		this.decision = decision;

		if (this.atnStartState.atn.grammarType == ATNType.LEXER) {
			minDfaEdge = LexerATNSimulator.MIN_DFA_EDGE;
			maxDfaEdge = LexerATNSimulator.MAX_DFA_EDGE;
			this.emptyEdgeMap = EMPTY_LEXER_EDGES;
		}
		else {
			minDfaEdge = Token.EOF;
			maxDfaEdge = atnStartState.atn.maxTokenType;
			this.emptyEdgeMap = EmptyEdgeMap.forDfa(minDfaEdge, maxDfaEdge);
		}

		this.emptyContextEdgeMap = EmptyEdgeMap.forDfa(-1, atnStartState.atn.states.size() - 1);

		// Precedence DFAs are associated with the special precedence decision
		// created for left-recursive rules which evaluate their alternatives
		// using a precedence hierarchy. When such a decision is encountered, we
		// mark this DFA instance as a precedence DFA and initialize the initial
		// states s0 and s0full to special DFAState instances which use outgoing
		// edges to link to the actual start state used for each precedence
		// level.
		boolean isPrecedenceDfa = false;
		if (atnStartState instanceof StarLoopEntryState) {
			if (((StarLoopEntryState)atnStartState).precedenceRuleDecision) {
				isPrecedenceDfa = true;
				this.s0.set(new DFAState(EMPTY_PRECEDENCE_EDGES, getEmptyContextEdgeMap(), EMPTY_READONLY_CONFIGS));
				this.s0full.set(new DFAState(EMPTY_PRECEDENCE_EDGES, getEmptyContextEdgeMap(), EMPTY_READONLY_CONFIGS));
			}
		}

		this.precedenceDfa = isPrecedenceDfa;
	}

	/**
	 * Clears all learned DFA states while reusing this {@link DFA} instance.
	 *
	 * <p>Used by {@link ATN#clearDFA()} so repeated clear/rebuild cycles (for
	 * example cold-path benchmarks or long-running services that flush
	 * prediction caches) avoid reallocating one {@link DFA} per decision and
	 * mode. Precedence DFAs re-seed their synthetic start states; other DFAs
	 * reset {@link #s0}/{@link #s0full} to {@code null}.</p>
	 */
	public final void clear() {
		clearEpoch.incrementAndGet();
		if (precedenceDfa) {
			s0.set(new DFAState(EMPTY_PRECEDENCE_EDGES, getEmptyContextEdgeMap(), EMPTY_READONLY_CONFIGS));
			s0full.set(new DFAState(EMPTY_PRECEDENCE_EDGES, getEmptyContextEdgeMap(), EMPTY_READONLY_CONFIGS));
		}
		else {
			s0.set(null);
			s0full.set(null);
		}
		fastSkipLo = 0L;
		fastHiddenLo = 0L;
		fastSkipFlags = 0;
		fastHiddenFlags = 0;
		fastHiddenChannel = -1;
		states.clear();
		nextStateNumber.set(0);
	}

	/**
	 * Returns the statically precomputed low-ASCII ({@code 0..63}, excluding
	 * {@code '\n'} and {@code '\r'}) fast-skip bitmask for this lexer mode, or
	 * {@code 0L} if none applies.
	 *
	 * @since 4.13.2.21
	 */
	public final long getFastSkipLo() {
		return fastSkipLo & ~(1L << '\n');
	}

	/**
	 * Returns the statically precomputed low-ASCII ({@code 0..63}) fast-skip
	 * bitmask for this lexer mode, retaining {@code '\n'} when statically proven
	 * so line-aware fast scanners can skip blank/indented lines safely.
	 *
	 * @since 4.13.2.21
	 */
	public final long getFastSkipLoWithLf() {
		return fastSkipLo;
	}

	/**
	 * Publishes the statically precomputed low-ASCII fast-skip bitmask for this
	 * lexer mode prior to publishing {@link #s0} (excluding {@code '\r'};
	 * setting bit {@code '\r'} in {@code lo} marks the skip rule as
	 * non-CR/LF-free so horizontal-only whitespace skipping falls back to
	 * line-aware scanning).
	 *
	 * @since 4.13.2.21
	 */
	public final void initStaticFastSkipLo(long lo) {
		initStaticFastSkipLo(lo, false);
	}

	/**
	 * Publishes the statically precomputed low-ASCII fast-skip bitmask together
	 * with whether {@code '\r'} deterministically self-loops on the skip state
	 * (enabling lossless Windows CRLF and bare-CR pre-scanning).
	 *
	 * @since 4.13.2.24
	 */
	public final void initStaticFastSkipLo(long lo, boolean crSelfLoops) {
		long masked = lo & ~(1L << '\r');
		boolean crFree = masked != 0L && !crSelfLoops && (lo & (1L << '\r')) == 0L;
		byte flags = masked == 0L ? 0 : (byte) ((crFree ? FLAG_CR_FREE : 0) | (crSelfLoops ? FLAG_CR_SELF_LOOPS : 0));
		this.fastSkipFlags = flags;
		this.fastSkipLo = masked;
		DFAState start = s0.get();
		if (start != null) {
			start.syncFastSkipFlags(masked, crFree);
		}
	}

	/**
	 * Returns {@code true} iff static fast-skip is active and was published
	 * without bit {@code '\r'} and without {@code crSelfLoops} (indicating
	 * {@code '\r'} does not participate in or compete with the skip state).
	 *
	 * @since 4.13.2.24
	 */
	public final boolean isFastSkipCrFree() {
		return (fastSkipFlags & FLAG_CR_FREE) != 0;
	}

	/**
	 * Returns {@code true} iff {@code '\r'} deterministically self-loops on the
	 * statically proven {@code -> skip} whitespace state.
	 *
	 * @since 4.13.2.24
	 */
	public final boolean hasFastSkipCrSelfLoops() {
		return (fastSkipFlags & FLAG_CR_SELF_LOOPS) != 0;
	}

	/**
	 * Returns the statically precomputed low-ASCII ({@code 0..63}, excluding
	 * {@code '\n'} and {@code '\r'}) single-channel hidden fast-skip bitmask
	 * for this lexer mode, or {@code 0L} if none applies.
	 *
	 * @since 4.13.2.24
	 */
	public final long getFastHiddenLo() {
		return fastHiddenLo & ~(1L << '\n');
	}

	/**
	 * Returns the statically precomputed low-ASCII ({@code 0..63}) single-channel
	 * hidden fast-skip bitmask, retaining {@code '\n'} when statically proven.
	 *
	 * @since 4.13.2.24
	 */
	public final long getFastHiddenLoWithLf() {
		return fastHiddenLo;
	}

	/**
	 * Returns the non-negative channel associated with {@link #getFastHiddenLo()},
	 * or {@code -1} when no static hidden fast-skip mask is active.
	 *
	 * @since 4.13.2.24
	 */
	public final int getFastHiddenChannel() {
		return fastHiddenChannel;
	}

	/**
	 * Returns {@code true} iff static hidden fast-skip is active and was
	 * published without bit {@code '\r'} and without {@code crSelfLoops}
	 * (indicating {@code '\r'} does not participate in or compete with the
	 * hidden whitespace state).
	 *
	 * @since 4.13.2.24
	 */
	public final boolean isFastHiddenCrFree() {
		return (fastHiddenFlags & FLAG_CR_FREE) != 0;
	}

	/**
	 * Returns {@code true} iff {@code '\r'} deterministically self-loops on the
	 * statically proven single-channel hidden whitespace state.
	 *
	 * @since 4.13.2.24
	 */
	public final boolean hasFastHiddenCrSelfLoops() {
		return (fastHiddenFlags & FLAG_CR_SELF_LOOPS) != 0;
	}

	/**
	 * Publishes the statically precomputed low-ASCII single-channel hidden
	 * fast-skip bitmask, target channel, and CR self-loop flag prior to
	 * publishing {@link #s0}.
	 *
	 * @since 4.13.2.24
	 */
	public final void initStaticFastHiddenLo(long lo, int channel, boolean crSelfLoops) {
		long masked = channel >= 0 ? (lo & ~(1L << '\r')) : 0L;
		int effChannel = masked != 0L ? channel : -1;
		boolean crFree = masked != 0L && !crSelfLoops && (lo & (1L << '\r')) == 0L;
		byte flags = masked == 0L ? 0 : (byte) ((crFree ? FLAG_CR_FREE : 0) | (crSelfLoops ? FLAG_CR_SELF_LOOPS : 0));
		this.fastHiddenChannel = effChannel;
		this.fastHiddenFlags = flags;
		this.fastHiddenLo = masked;
		DFAState start = s0.get();
		if (start != null) {
			start.syncFastHiddenFlags(masked, crFree);
		}
	}

	/**
	 * Returns the monotonic clear generation of this DFA (incremented by every
	 * {@link #clear()} call).
	 *
	 * @since 4.13.2.20
	 */
	public final int getClearEpoch() {
		return clearEpoch.get();
	}

	/**
	 * Gets the minimum input symbol value which can be stored in this DFA.
	 *
	 * @return The minimum input symbol which can be stored in this DFA.
	 *
	 * @see #getEmptyEdgeMap
	 */
	public final int getMinDfaEdge() {
		return minDfaEdge;
	}

	/**
	 * Gets the maximum input symbol value which can be stored in this DFA.
	 *
	 * @return The maximum input symbol which can be stored in this DFA.
	 *
	 * @see #getEmptyEdgeMap
	 */
	public final int getMaxDfaEdge() {
		return maxDfaEdge;
	}

	/**
	 * Gets an empty edge map initialized with the minimum and maximum symbol
	 * values allowed to be stored in this DFA.
	 *
	 * <p>Setting a range of allowed symbol values for a DFA bounds the memory
	 * overhead for storing the map of outgoing edges. The various
	 * implementations of {@link EdgeMap} use this range to determine the best
	 * memory savings will be obtained from sparse storage (e.g.
	 * {@link SingletonEdgeMap} or {@link SparseEdgeMap}) or dense storage
	 * ({@link ArrayEdgeMap}). Symbols values outside the range are supported
	 * during prediction, but since DFA edges are never created for these
	 * symbols they will always recompute the target state through a match and
	 * closure operation.</p>
	 *
	 * <p>Empty edge maps are immutable objects which track the allowed range of
	 * input symbols that can be stored as edges in the DFA. By storing an empty
	 * edge map instance in the DFA, new instances of {@link DFAState} created
	 * for the DFA can be initialized with a non-null outgoing edge map with the
	 * proper symbol range without incurring extra allocations.</p>
	 *
	 * @return The empty edge map used for initializing {@link DFAState}
	 * instances associated with this DFA.
	 */
	@NotNull
	public EmptyEdgeMap<DFAState> getEmptyEdgeMap() {
		return emptyEdgeMap;
	}

	/**
	 * Gets an empty edge map initialized with the minimum and maximum context
	 * values allowed to be stored in this DFA.
	 *
	 * <p>The value assigned to a context edge within the DFA is an ATN state
	 * number, so the range of allowed values for the context edge map is
	 * {@link ATNState#INVALID_STATE_NUMBER} through the number of states stored
	 * in {@link ATN#states} for the ATN.</p>
	 *
	 * <p>This empty edge map serves a purpose similar to
	 * {@link #getEmptyEdgeMap}. It is used for initializing {@link DFAState}
	 * instances without incurring memory overhead for the (especially) common
	 * case where no outgoing context edges are added to the DFA state.</p>
	 *
	 * @return The empty context edge map used for initializing {@link DFAState}
	 * instances associated with this DFA.
	 */
	@NotNull
	public EmptyEdgeMap<DFAState> getEmptyContextEdgeMap() {
		return emptyContextEdgeMap;
	}

	/**
	 * Gets whether this DFA is a precedence DFA. Precedence DFAs use a special
	 * start state {@link #s0} which is not stored in {@link #states}. The
	 * {@link DFAState#edges} array for this start state contains outgoing edges
	 * supplying individual start states corresponding to specific precedence
	 * values.
	 *
	 * @return {@code true} if this is a precedence DFA; otherwise,
	 * {@code false}.
	 * @see Parser#getPrecedence()
	 */
	public final boolean isPrecedenceDfa() {
		return precedenceDfa;
	}

	/**
	 * Returns {@code true} if {@link #atnStartState} is a {@link DecisionState}
	 * restricted to SLL prediction ({@link DecisionState#sll}).
	 *
	 * @since 4.13.2.20
	 */
	public final boolean isSllDecision() {
		return atnStartState instanceof DecisionState && ((DecisionState) atnStartState).sll;
	}

	/**
	 * Get the start state for a specific precedence value.
	 *
	 * @param precedence The current precedence.
	 * @return The start state corresponding to the specified precedence, or
	 * {@code null} if no start state exists for the specified precedence.
	 *
	 * @throws IllegalStateException if this is not a precedence DFA.
	 * @see #isPrecedenceDfa()
	 */
	@SuppressWarnings("null")
	public final DFAState getPrecedenceStartState(int precedence, boolean fullContext) {
		if (!isPrecedenceDfa()) {
			throw new IllegalStateException("Only precedence DFAs may contain a precedence start state.");
		}

		// s0.get() and s0full.get() are never null for a precedence DFA
		if (fullContext) {
			return s0full.get().getTarget(precedence);
		}
		else {
			return s0.get().getTarget(precedence);
		}
	}

	/**
	 * Set the start state for a specific precedence value.
	 *
	 * @param precedence The current precedence.
	 * @param startState The start state corresponding to the specified
	 * precedence.
	 *
	 * @throws IllegalStateException if this is not a precedence DFA.
	 * @see #isPrecedenceDfa()
	 */
	@SuppressWarnings({"SynchronizeOnNonFinalField", "null"})
	public final void setPrecedenceStartState(int precedence, boolean fullContext, DFAState startState) {
		if (!isPrecedenceDfa()) {
			throw new IllegalStateException("Only precedence DFAs may contain a precedence start state.");
		}

		if (precedence < 0) {
			return;
		}

		if (fullContext) {
			synchronized (s0full) {
				// s0full.get() is never null for a precedence DFA
				s0full.get().setTarget(precedence, startState);
			}
		}
		else {
			synchronized (s0) {
				// s0.get() is never null for a precedence DFA
				s0.get().setTarget(precedence, startState);
			}
		}
	}

	/**
	 * Sets whether this is a precedence DFA.
	 *
	 * @param precedenceDfa {@code true} if this is a precedence DFA; otherwise,
	 * {@code false}
	 *
	 * @throws UnsupportedOperationException if {@code precedenceDfa} does not
	 * match the value of {@link #isPrecedenceDfa} for the current DFA.
	 *
	 * @deprecated This method no longer performs any action.
	 */
	@Deprecated
	public final void setPrecedenceDfa(boolean precedenceDfa) {
		if (precedenceDfa != isPrecedenceDfa()) {
			throw new UnsupportedOperationException("The precedenceDfa field cannot change after a DFA is constructed.");
		}
	}

	/**
	 * Returns {@code true} if this DFA has not yet learned any useful start
	 * state information.
	 *
	 * <p>For ordinary (non-precedence) DFAs this is true when both
	 * {@link #s0} and {@link #s0full} are still {@code null}. For precedence
	 * DFAs the synthetic start states always exist, so emptiness is defined by
	 * whether those states have any outgoing symbol edges yet.</p>
	 *
	 * <p>PERF: Precedence-DFA emptiness is answered via
	 * {@link DFAState#isEdgesEmpty()} — never via
	 * {@link DFAState#getEdgeMap()}{@code .isEmpty()}, which would allocate a
	 * full boxed map on every {@link org.antlr.v4.runtime.atn.ParserATNSimulator#adaptivePredict}
	 * call for left-recursive expression decisions (the common case in
	 * languages such as Java and Groovy).</p>
	 */
	public boolean isEmpty() {
		if (isPrecedenceDfa()) {
			// Synthetic s0 / s0full are non-null for precedence DFAs; edges start empty.
			DFAState local = s0.get();
			DFAState full = s0full.get();
			return (local == null || local.isEdgesEmpty())
				&& (full == null || full.isEdgesEmpty());
		}

		return s0.get() == null && s0full.get() == null;
	}

	/**
	 * Returns {@code true} if this DFA has learned at least one full-context
	 * start path.
	 *
	 * <p>PERF: Precedence DFAs use {@link DFAState#isEdgesEmpty()} on
	 * {@link #s0full} instead of materializing {@link DFAState#getEdgeMap()}.</p>
	 */
	public boolean isContextSensitive() {
		if (precedenceDfa) {
			return isPrecedenceContextSensitive();
		}
		return s0full.get() != null;
	}

	private boolean isPrecedenceContextSensitive() {
		DFAState full = s0full.get();
		return full != null && !full.isEdgesEmpty();
	}

	public DFAState addState(DFAState state) {
		long skip = fastSkipLo;
		boolean skipCrFree = (fastSkipFlags & FLAG_CR_FREE) != 0;
		long hidden = fastHiddenLo;
		boolean hiddenCrFree = (fastHiddenFlags & FLAG_CR_FREE) != 0;
		if (state.isStaticLexerStart()) {
			if (skip != 0L) {
				state.syncFastSkipFlags(skip, skipCrFree);
			}
			if (hidden != 0L) {
				state.syncFastHiddenFlags(hidden, hiddenCrFree);
			}
		}
		state.stateNumber = nextStateNumber.getAndIncrement();
		DFAState existing = states.putIfAbsent(state, state);
		if (existing != null) {
			if (state.isStaticLexerStart()) {
				existing.markStaticLexerStart();
				if (skip != 0L) {
					existing.syncFastSkipFlags(skip, skipCrFree);
				}
				if (hidden != 0L) {
					existing.syncFastHiddenFlags(hidden, hiddenCrFree);
				}
			}
			return existing;
		}

		return state;
	}

	@Override
	public String toString() { return toString(VocabularyImpl.EMPTY_VOCABULARY); }

	/**
	 * @deprecated Use {@link #toString(Vocabulary)} instead.
	 */
	@Deprecated
	public String toString(@Nullable String[] tokenNames) {
		if ( s0.get()==null ) return "";
		DFASerializer serializer = new DFASerializer(this,tokenNames);
		return serializer.toString();
	}

	public String toString(@NotNull Vocabulary vocabulary) {
		if (s0.get() == null) {
			return "";
		}

		DFASerializer serializer = new DFASerializer(this, vocabulary);
		return serializer.toString();
	}

	/**
	 * @deprecated Use {@link #toString(Vocabulary, String[])} instead.
	 */
	@Deprecated
	public String toString(@Nullable String[] tokenNames, @Nullable String[] ruleNames) {
		if ( s0.get()==null ) return "";
		DFASerializer serializer = new DFASerializer(this,tokenNames,ruleNames,atnStartState.atn);
		return serializer.toString();
	}

	public String toString(@NotNull Vocabulary vocabulary, @Nullable String[] ruleNames) {
		if (s0.get() == null) {
			return "";
		}

		DFASerializer serializer = new DFASerializer(this, vocabulary, ruleNames, atnStartState.atn);
		return serializer.toString();
	}

	public String toLexerString() {
		if ( s0.get()==null ) return "";
		DFASerializer serializer = new LexerDFASerializer(this);
		return serializer.toString();
	}

}
