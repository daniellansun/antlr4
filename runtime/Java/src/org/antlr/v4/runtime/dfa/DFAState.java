/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A DFA state represents a set of possible ATN configurations.
 *  As Aho, Sethi, Ullman p. 117 says "The DFA uses its state
 *  to keep track of all possible states the ATN can be in after
 *  reading each input symbol.  That is to say, after reading
 *  input a1a2..an, the DFA is in a state that represents the
 *  subset T of the states of the ATN that are reachable from the
 *  ATN's start state along some path labeled a1a2..an."
 *  In conventional NFA&rarr;DFA conversion, therefore, the subset T
 *  would be a bitset representing the set of states the
 *  ATN could be in.  We need to track the alt predicted by each
 *  state as well, however.  More importantly, we need to maintain
 *  a stack of states, tracking the closure operations as they
 *  jump from rule to rule, emulating rule invocations (method calls).
 *  I have to add a stack to simulate the proper lookahead sequences for
 *  the underlying LL grammar from which the ATN was derived.
 *
 *  <p>I use a set of ATNConfig objects not simple states.  An ATNConfig
 *  is both a state (ala normal conversion) and a RuleContext describing
 *  the chain of rules (if any) followed to arrive at that state.</p>
 *
 *  <p>A DFA state may have multiple references to a particular state,
 *  but with different ATN contexts (with same or different alts)
 *  meaning that state was reached via a different set of rule invocations.</p>
 */
public class DFAState {
	/** Shared empty sentinel marking a context-sensitive state before any context symbol bit is set. */
	private static final long[] EMPTY_CONTEXT_BITS = new long[0];

	/** Shared zero-length sentinel for {@code fastEdges} and non-lexer {@code asciiEdges} so {@link #getTarget} and {@link #getLexerTarget} omit null checks ({@code <= 35 B}). */
	private static final DFAState[] EMPTY_FAST_EDGES = new DFAState[0];

	/** Shared 128-slot all-null sentinel for unpopulated lexer states ({@code minIndex == 0 && maxIndex > 0xFFFF}); never mutated. */
	private static final DFAState[] EMPTY_ASCII_EDGES = new DFAState[128];

	private static final byte FLAG_STATIC_LEXER_START = 1;
	private static final byte FLAG_FAST_SKIP_ANY = 2;
	private static final byte FLAG_FAST_SKIP_SPACE_TAB_ONLY = 4;
	private static final long SPACE_TAB_MASK = (1L << ' ') | (1L << '\t');

	/**
	 * Accept kind: state is not an accept state.
	 *
	 * @since 4.13.2.20
	 */
	public static final byte ACCEPT_NONE = 0;

	/**
	 * Accept kind: accept state that may still have outgoing non-ERROR transitions.
	 *
	 * @since 4.13.2.20
	 */
	public static final byte ACCEPT_CONTINUE = 1;

	/**
	 * Accept kind: lexer accept state whose every configuration is a terminal
	 * {@link ATNState#RULE_STOP} with zero outgoing transitions, guaranteeing
	 * every subsequent symbol transitions to {@link ATNSimulator#ERROR}.
	 *
	 * @since 4.13.2.20
	 */
	public static final byte ACCEPT_TERMINAL = 2;

	public int stateNumber = -1;

	@NotNull
	public final ATNConfigSet configs;

	/** {@code edges.get(symbol)} points to target of symbol.
	 */
	@NotNull
	private volatile AbstractEdgeMap<DFAState> edges;

	/**
	 * Dense plain-array edge cache published copy-on-write via this volatile
	 * reference so concurrent readers observe a fully initialized snapshot with
	 * full JMM happens-before on all CPU architectures while keeping warm
	 * lookups to one volatile load plus one plain array load (zero
	 * {@code AtomicReferenceArray} indirection or {@code checkedByteOffset}
	 * calls).
	 *
	 * <p>For parser {@link ArrayEdgeMap} states ({@code minEdgeIndex} in
	 * {@code [-1, 0]} and {@code maxIndex <= 0xFFFF}) and direct-indexed parser
	 * {@link HashEdgeMap} states ({@code minEdgeIndex == 0 && maxIndex <= 0xFFFF},
	 * e.g. precedence {@link DFA#s0}), aliases or mirrors the backing
	 * {@code DFAState[]} table directly. Sparse states leave this at
	 * {@link #EMPTY_FAST_EDGES}.</p>
	 */
	@NotNull
	private volatile DFAState[] fastEdges = EMPTY_FAST_EDGES;

	/**
	 * Dedicated 128-slot ASCII lexer edge table ({@code 0..127}) for lexer
	 * states with {@code minEdgeIndex == 0 && maxIndex > 0xFFFF} (initialized
	 * to {@link #EMPTY_ASCII_EDGES} of length 128 until the first ASCII edge
	 * allocates a per-state copy-on-write array), or {@link #EMPTY_FAST_EDGES}
	 * (length 0) on non-lexer / shifted states. Initializing lexer states to a
	 * 128-slot array keeps 100% of ASCII lookups inside {@link #getLexerTarget}
	 * ({@code 25 B <= 35 B}) without ever falling out to
	 * {@link #getLexerTargetNonAscii(int)} on an unpopulated ASCII slot.
	 */
	@NotNull
	private volatile DFAState[] asciiEdges;

	/**
	 * Immutable snapshot of a lexer {@link DFAState}'s ASCII self-loop masks and
	 * sealed-exit state, published atomically through a single {@code volatile}
	 * reference under JLS &sect;17.5 final-field freeze semantics.
	 *
	 * @since 4.13.2.21
	 */
	public static final class AsciiSelfLoopSnapshot {
		static final AsciiSelfLoopSnapshot EMPTY = new AsciiSelfLoopSnapshot(0L, 0L, false, 0L, 0L);

		/** Low 64-bit mask of materialized ASCII self-loop edges ({@code 0..63}, excluding CR/LF). */
		public final long lo;
		/** High 64-bit mask of materialized ASCII self-loop edges ({@code 64..127}). */
		public final long hi;
		/** {@code true} iff this accept state is statically sealed against all non-self ASCII/EOF edges. */
		public final boolean sealed;
		/** Statically proven low ASCII self-loop mask frozen by {@link #initStaticAsciiSelfLoop}. */
		final long staticLo;
		/** Statically proven high ASCII self-loop mask frozen by {@link #initStaticAsciiSelfLoop}. */
		final long staticHi;

		AsciiSelfLoopSnapshot(long lo, long hi, boolean sealed, long staticLo, long staticHi) {
			this.lo = lo;
			this.hi = hi;
			this.sealed = sealed;
			this.staticLo = staticLo;
			this.staticHi = staticHi;
		}

		/** Returns {@code true} iff at least one materialized ASCII self-loop bit is set. */
		public boolean isActive() {
			return (lo | hi) != 0L;
		}

		/**
		 * Returns {@code true} iff {@code c} is {@code EOF} or an ASCII code point
		 * on which this statically sealed accept state is proven to reach
		 * {@code ERROR}.
		 *
		 * @param c the code point (or {@code EOF}) that ended a self-loop scan
		 * @return {@code true} if the scan may stop immediately without a DFA lookup
		 */
		public boolean isSealedExit(int c) {
			if (!sealed || c >= 128) {
				return false;
			}
			return c < 0 || (((c < 64 ? staticLo : staticHi) >>> c) & 1L) == 0L;
		}
	}

	/**
	 * Atomically published snapshot of materialized ASCII self-loop masks
	 * ({@code 0..127}, excluding {@code '\n'} and {@code '\r'}), static proof
	 * masks, and sealed-exit flag. Written as the final store inside
	 * {@code synchronized (this)} in {@link #setTarget} and
	 * {@link #initStaticAsciiSelfLoop}, eliminating 32-bit long tearing and
	 * stale-superset demotion races.
	 */
	@NotNull
	private volatile AsciiSelfLoopSnapshot asciiSelfSnapshot = AsciiSelfLoopSnapshot.EMPTY;

	/**
	 * Identity-indexed lexer edges for code points outside the ASCII table, or
	 * {@code null} when {@link #edges} is not a direct-indexed {@link HashEdgeMap}.
	 * Shares the underlying copy-on-write {@code DFAState[]} published by
	 * {@link HashEdgeMap#directDfaTable()} with zero duplication and full JMM
	 * happens-before on all CPU architectures.
	 */
	@Nullable
	private volatile DFAState[] directValues;

	/** Immutable lower bound of {@link #edges}, cached to avoid volatile loads. */
	private final int minEdgeIndex;

	private AcceptStateInfo acceptStateInfo;

	/** Inlined {@link AcceptStateInfo#getPrediction()} avoiding pointer chase on accept completion. */
	private int acceptPrediction = ATN.INVALID_ALT_NUMBER;

	/** Inlined {@link AcceptStateInfo#getLexerActionExecutor()} avoiding pointer chase on accept completion. */
	@Nullable
	private LexerActionExecutor acceptExecutor;

	/**
	 * {@link #ACCEPT_NONE}, {@link #ACCEPT_CONTINUE}, or {@link #ACCEPT_TERMINAL}.
	 * Written exclusively in {@link #setAcceptState} prior to safe DFA publication
	 * (never mutated in {@link #setTarget}), so plain reads in {@link #isAcceptState()}
	 * and non-terminal {@link #getAcceptKind()} checks are JMM race-free with zero
	 * {@code MemBarAcquire} overhead in hot lex/parse loops.
	 */
	private byte acceptKind;

	/**
	 * Volatile demotion flag set in {@link #setTarget} if a non-ERROR outgoing
	 * edge is ever added to an {@link #ACCEPT_TERMINAL} state post-publication.
	 * Read only when {@link #acceptKind} is {@link #ACCEPT_TERMINAL}, giving
	 * full ARM64/POWER visibility without penalizing continuing loop iterations.
	 */
	private volatile boolean terminalDemoted;

	/** {@code true} iff {@link #acceptExecutor} is a single built-in {@code -> skip} action. */
	private boolean singleSkipAccept;

	/**
	 * Bit-packed flags for static non-predicated lexer mode start states
	 * ({@link DFA#s0}): {@link #FLAG_STATIC_LEXER_START},
	 * {@link #FLAG_FAST_SKIP_ANY}, and {@link #FLAG_FAST_SKIP_SPACE_TAB_ONLY}.
	 * Volatile for safe lock-free publication in a single 1-byte field slot
	 * (zero JOL footprint change).
	 */
	private volatile byte staticLexerStartFlags;

	/**
	 * Cached prediction alternative when this state is an unconflicted accept
	 * state backed by a read-only {@link #configs} set, or
	 * {@link ATN#INVALID_ALT_NUMBER} otherwise. Written solely in
	 * {@link #setAcceptState} prior to safe DFA publication (via
	 * {@link java.util.concurrent.ConcurrentHashMap#putIfAbsent} and
	 * {@code volatile} {@link #edges}), so warm SLL lookups collapse
	 * {@code acceptStateInfo} and {@code configs.getConflictInfo()} into one
	 * plain field read.
	 */
	private int unconflictedPrediction;

	/** These keys for these edges are the top level element of the global context. */
	@NotNull
	private volatile AbstractEdgeMap<DFAState> contextEdges;

	/**
	 * Bit-vector of symbols requiring a global context transition before the
	 * symbol edge, indexed by {@code symbol - minEdgeIndex}. Published
	 * copy-on-write via this volatile reference so concurrent LL readers
	 * observe a fully initialized snapshot without {@code BitSet} wrapper
	 * overhead. {@code null} means the state is not context sensitive;
	 * {@link #EMPTY_CONTEXT_BITS} means context sensitive with no symbols set
	 * yet. SLL does not read this field.
	 */
	@Nullable
	private volatile long[] contextSymbolBits;

	/**
	 * This list is computed by {@link ParserATNSimulator#predicateDFAState}.
	 */
	@Nullable
	public PredPrediction[] predicates;

	/**
	 * Compiled binary decision tree for {@link #predicates} when all operands
	 * are context-independent atomic predicates (zero-allocation, at-most-once
	 * evaluation per distinct predicate).
	 */
	@Nullable
	private volatile PredDecisionTree predTree;

	/** Returns the compiled predicate decision tree, or {@code null} if not compiled. */
	@Nullable
	public final PredDecisionTree getPredTree() {
		return predTree;
	}

	/** Installs a compiled predicate decision tree (called from {@link ParserATNSimulator#predicateDFAState}). */
	public final void setPredTree(@Nullable PredDecisionTree tree) {
		this.predTree = tree;
	}

	/** Map a predicate to a predicted alternative. */
	public static class PredPrediction {
		@NotNull
		public SemanticContext pred; // never null; at least SemanticContext.NONE
		public int alt;
		public PredPrediction(@NotNull SemanticContext pred, int alt) {
			this.alt = alt;
			this.pred = pred;
		}
		@Override
		public String toString() {
			return "("+pred+", "+alt+ ")";
		}
	}

	/**
	 * Constructs a new {@link DFAState} for a DFA.
	 *
	 * <p>This constructor initializes the DFA state using empty edge maps
	 * provided by the specified DFA.</p>
	 *
	 * @param dfa The DFA.
	 * @param configs The set of ATN configurations defining this state.
	 */
	public DFAState(@NotNull DFA dfa, @NotNull ATNConfigSet configs) {
		this(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), configs);
	}

	/**
	 * Constructs a new {@link DFAState} with explicit initial values for the
	 * outgoing edge and context edge maps.
	 *
	 * <p>The empty maps provided to this constructor contain information about
	 * the range of edge values which are allowed to be stored in the map. Since
	 * edges outside the allowed range are simply dropped from the DFA, this
	 * offers several potential benefits:</p>
	 *
	 * <ul>
	 * <li>In the general case, empty edge maps are initialized to support the
	 * range of values expected to be seen during prediction, which is in turn
	 * used to minimize the memory overhead associated with a
	 * dynamically-constructed DFA.</li>
	 * <li>As a special case, empty edge maps can be intentionally constructed
	 * so the DFA will not store edges with specific values. In the limit, a
	 * range which does not contain any allowed edges can be used to prevent the
	 * DFA from storing <em>any</em> edges, forcing the prediction algorithm to
	 * recompute all transitions as they are needed.</li>
	 * </ul>
	 *
	 * @param emptyEdges The empty edge map.
	 * @param emptyContextEdges The empty context edge map.
	 * @param configs The set of ATN configurations defining this state.
	 */
	public DFAState(@NotNull EmptyEdgeMap<DFAState> emptyEdges, @NotNull EmptyEdgeMap<DFAState> emptyContextEdges, @NotNull ATNConfigSet configs) {
		this.configs = configs;
		this.edges = emptyEdges.asDfaBacked();
		this.minEdgeIndex = emptyEdges.minIndex;
		this.contextEdges = emptyContextEdges.asDfaBacked();
		this.asciiEdges = (emptyEdges.minIndex == 0 && emptyEdges.maxIndex > 0xFFFF)
			? EMPTY_ASCII_EDGES
			: EMPTY_FAST_EDGES;
	}

	public final boolean isContextSensitive() {
		return contextSymbolBits != null;
	}

	public final boolean isContextSymbol(int symbol) {
		long[] bits = contextSymbolBits;
		if (bits == null) {
			return false;
		}
		long bit = (long) symbol - (long) minEdgeIndex;
		if (bit < 0L) {
			return false;
		}
		int word = (int) (bit >>> 6);
		return word < bits.length && (bits[word] & (1L << (int) bit)) != 0L;
	}

	/**
	 * Same test as {@link #isContextSymbol} using the cached immutable
	 * {@link #minEdgeIndex} so warm LL loops avoid reloading {@link #edges}.
	 */
	public final boolean contextSymbolAfterEdge(int symbol) {
		return isContextSymbol(symbol);
	}

	public final void setContextSymbol(int symbol) {
		assert isContextSensitive();
		long bit = (long) symbol - (long) minEdgeIndex;
		if (bit < 0L) {
			return;
		}

		int word = (int) (bit >>> 6);
		long mask = 1L << (int) bit;
		synchronized (this) {
			long[] bits = contextSymbolBits;
			if (bits != null && word < bits.length && (bits[word] & mask) != 0L) {
				return;
			}
			int newLen = bits == null ? word + 1 : Math.max(bits.length, word + 1);
			long[] copy = bits == null ? new long[newLen] : Arrays.copyOf(bits, newLen);
			copy[word] |= mask;
			contextSymbolBits = copy;
		}
	}

	public void setContextSensitive(ATN atn) {
		assert !configs.isOutermostConfigSet();
		if (contextSymbolBits != null) {
			return;
		}

		synchronized (this) {
			if (contextSymbolBits == null) {
				contextSymbolBits = EMPTY_CONTEXT_BITS;
			}
		}
	}

	public final AcceptStateInfo getAcceptStateInfo() {
		return acceptStateInfo;
	}

	public final void setAcceptState(AcceptStateInfo acceptStateInfo) {
		this.acceptStateInfo = acceptStateInfo;
		if (acceptStateInfo != null) {
			int pred = acceptStateInfo.getPrediction();
			LexerActionExecutor exec = acceptStateInfo.getLexerActionExecutor();
			this.acceptPrediction = pred;
			this.acceptExecutor = exec;
			this.singleSkipAccept = exec != null && exec.isSingleSkip();
			byte kind = ACCEPT_CONTINUE;
			if (edges.minIndex == 0 && edges.maxIndex > 0xFFFF && edges.isEmpty()
				&& configs != null && configs.isReadOnly() && configs.size() > 0) {
				boolean allTerminal = true;
				for (int i = 0, n = configs.size(); i < n; i++) {
					ATNState st = configs.get(i).getState();
					if (st.getStateType() != ATNState.RULE_STOP || st.getNumberOfOptimizedTransitions() != 0) {
						allTerminal = false;
						break;
					}
				}
				if (allTerminal) {
					kind = ACCEPT_TERMINAL;
				}
			}
			this.acceptKind = kind;
			this.terminalDemoted = false;
			this.unconflictedPrediction = (configs != null
				&& configs.isReadOnly()
				&& configs.getConflictInfo() == null)
				? pred
				: ATN.INVALID_ALT_NUMBER;
		}
		else {
			this.acceptPrediction = ATN.INVALID_ALT_NUMBER;
			this.acceptExecutor = null;
			this.singleSkipAccept = false;
			this.acceptKind = ACCEPT_NONE;
			this.terminalDemoted = false;
			synchronized (this) {
				AsciiSelfLoopSnapshot cur = asciiSelfSnapshot;
				if (cur.sealed) {
					asciiSelfSnapshot = new AsciiSelfLoopSnapshot(cur.lo, cur.hi, false, cur.staticLo, cur.staticHi);
				}
			}
			this.unconflictedPrediction = ATN.INVALID_ALT_NUMBER;
		}
	}

	/**
	 * Returns the predicted alternative if this state is an unconflicted accept
	 * state backed by a read-only configuration set, or
	 * {@link ATN#INVALID_ALT_NUMBER} otherwise. Callers must still check
	 * {@link #predicates} before returning this value directly.
	 *
	 * @since 4.13.2.20
	 */
	public final int getUnconflictedPrediction() {
		return unconflictedPrediction;
	}

	public final boolean isAcceptState() {
		return acceptKind != ACCEPT_NONE;
	}

	/**
	 * Returns {@link #ACCEPT_NONE}, {@link #ACCEPT_CONTINUE}, or
	 * {@link #ACCEPT_TERMINAL} for single-load accept classification in the
	 * fast lexer runner.
	 *
	 * @since 4.13.2.20
	 */
	public final byte getAcceptKind() {
		byte k = acceptKind;
		return (k == ACCEPT_TERMINAL && terminalDemoted) ? ACCEPT_CONTINUE : k;
	}

	/**
	 * Returns {@code true} if this accept state carries a single built-in
	 * {@code -> skip} lexer action.
	 *
	 * @since 4.13.2.20
	 */
	public final boolean isSingleSkipAccept() {
		return singleSkipAccept;
	}

	/**
	 * Returns {@code true} if this state was published as a non-predicated
	 * lexer mode start state ({@link DFA#s0}).
	 *
	 * @since 4.13.2.20
	 */
	public final boolean isStaticLexerStart() {
		return (staticLexerStartFlags & FLAG_STATIC_LEXER_START) != 0;
	}

	/**
	 * Marks this state as a static non-predicated lexer mode start state prior
	 * to publishing it to {@link DFA#s0}.
	 *
	 * @since 4.13.2.20
	 */
	public final void markStaticLexerStart() {
		byte cur = staticLexerStartFlags;
		if ((cur & FLAG_STATIC_LEXER_START) == 0) {
			staticLexerStartFlags = (byte) (cur | FLAG_STATIC_LEXER_START);
		}
	}

	/**
	 * Returns {@code true} if this lexer mode start state has statically proven
	 * single-skip fast-skip eligibility exclusively for horizontal ASCII space
	 * and tab ({@code ' '} and {@code '\t'}).
	 *
	 * @since 4.13.2.21
	 */
	public final boolean hasFastSkipSpaceTabOnly() {
		return (staticLexerStartFlags & FLAG_FAST_SKIP_SPACE_TAB_ONLY) != 0;
	}

	/**
	 * Returns {@code true} if this lexer mode start state has statically proven
	 * single-skip fast-skip eligibility for a non-empty low-ASCII bitmask
	 * other than {@code {' ', '\t'}} (such as multi-line {@code '\n'} skipping).
	 *
	 * @since 4.13.2.21
	 */
	public final boolean hasFastSkipAny() {
		return (staticLexerStartFlags & FLAG_FAST_SKIP_ANY) != 0;
	}

	void syncFastSkipFlags(long fastSkipLo, boolean crFree) {
		int flags = staticLexerStartFlags & FLAG_STATIC_LEXER_START;
		if (crFree && fastSkipLo == SPACE_TAB_MASK) {
			flags |= FLAG_FAST_SKIP_SPACE_TAB_ONLY;
		}
		else if (fastSkipLo != 0L) {
			flags |= FLAG_FAST_SKIP_ANY;
		}
		staticLexerStartFlags = (byte) flags;
	}

	public final int getPrediction() {
		return acceptPrediction;
	}

	public final LexerActionExecutor getLexerActionExecutor() {
		return acceptExecutor;
	}

	/**
	 * Symbol edge lookup. Dense parser states ({@link ArrayEdgeMap} with
	 * {@code minIndex == -1}) and 1-shifted {@code minIndex == 0} dense/direct
	 * states hit {@code fastEdges[symbol + 1]} with one volatile load, zero
	 * {@code minEdgeIndex} field load, and zero {@code AtomicReferenceArray}
	 * indirection (28 bytes, strictly under HotSpot's 35-byte
	 * {@code MaxInlineSize}).
	 */
	public final DFAState getTarget(int symbol) {
		DFAState[] fast = fastEdges;
		int idx = symbol + 1;
		if (idx >= 0 && idx < fast.length) {
			return fast[idx];
		}
		return lookupEdge(symbol);
	}

	@SuppressWarnings("unchecked")
	private DFAState lookupEdge(int symbol) {
		AbstractEdgeMap<DFAState> map = edges;
		if (map instanceof SingletonEdgeMap) {
			return ((SingletonEdgeMap<DFAState>) map).getDfa(symbol);
		}
		return lookupEdgeHashOrSlow(map, symbol);
	}

	@SuppressWarnings("unchecked")
	private static DFAState lookupEdge(AbstractEdgeMap<DFAState> map, int symbol) {
		if (map instanceof SingletonEdgeMap) {
			return ((SingletonEdgeMap<DFAState>) map).getDfa(symbol);
		}
		return lookupEdgeHashOrSlow(map, symbol);
	}

	@SuppressWarnings("unchecked")
	private static DFAState lookupEdgeHashOrSlow(AbstractEdgeMap<DFAState> map, int symbol) {
		if (map instanceof HashEdgeMap) {
			return ((HashEdgeMap<DFAState>) map).get(symbol);
		}
		return map.get(symbol);
	}

	/**
	 * Lexer edge lookup. Lexer states ({@code minEdgeIndex == 0 && maxIndex > 0xFFFF})
	 * hit the dedicated 128-slot {@code asciiEdges} table ({@link #EMPTY_ASCII_EDGES}
	 * when unpopulated, or per-state {@code DFAState[128]}) with one volatile
	 * load and a single fused unsigned bounds check (25 bytes, strictly under
	 * HotSpot's {@code MaxInlineSize} = 35 bytes). Shifted wide ranges and
	 * parser states hold {@link #EMPTY_FAST_EDGES} (length 0) and fall through
	 * to {@link #getLexerTargetNonAscii(int)}.
	 */
	public final DFAState getLexerTarget(int symbol) {
		DFAState[] ascii = asciiEdges;
		if (symbol >= 0 && symbol < ascii.length) {
			return ascii[symbol];
		}
		return getLexerTargetNonAscii(symbol);
	}

	/**
	 * Returns the current immutable ASCII self-loop snapshot via a single
	 * volatile reference load. Callers scanning a self-loop load this once on
	 * state entry and copy {@code lo}/{@code hi} into locals so zero volatile
	 * reads occur inside the character loop.
	 *
	 * @since 4.13.2.21
	 */
	@NotNull
	public final AsciiSelfLoopSnapshot getAsciiSelfLoopSnapshot() {
		return asciiSelfSnapshot;
	}

	/**
	 * Returns the current {@link AsciiSelfLoopSnapshot} iff at least one
	 * materialized ASCII self-loop bit is set, or {@code null} otherwise
	 * (pointer-short-circuiting {@link AsciiSelfLoopSnapshot#EMPTY}).
	 *
	 * @since 4.13.2.21
	 */
	@Nullable
	public final AsciiSelfLoopSnapshot getActiveAsciiSelfLoopSnapshot() {
		AsciiSelfLoopSnapshot snap = asciiSelfSnapshot;
		return (snap != AsciiSelfLoopSnapshot.EMPTY && (snap.lo | snap.hi) != 0L) ? snap : null;
	}

	/**
	 * Returns the low 64-bit bitmask of ASCII code points {@code 0..63}
	 * (excluding {@code '\n'} and {@code '\r'}) whose outgoing lexer edge
	 * loops back to {@code this}.
	 *
	 * @since 4.13.2.20
	 */
	public final long getAsciiSelfLoopLo() {
		return asciiSelfSnapshot.lo;
	}

	/**
	 * Returns the high 64-bit bitmask of ASCII code points {@code 64..127} whose
	 * outgoing lexer edge loops back to {@code this}.
	 *
	 * @since 4.13.2.20
	 */
	public final long getAsciiSelfLoopHi() {
		return asciiSelfSnapshot.hi;
	}

	/**
	 * Returns {@code true} when at least one ASCII self-loop bit is set in the
	 * current {@link AsciiSelfLoopSnapshot}.
	 *
	 * @since 4.13.2.21
	 */
	public final boolean hasAsciiSelfLoop() {
		return asciiSelfSnapshot.isActive();
	}

	/**
	 * Returns {@code true} iff this accept state was statically verified prior
	 * to publication so that every outgoing non-epsilon ASCII ({@code 0..127})
	 * transition is a proven self-loop and every other ASCII or {@code EOF}
	 * input transitions to {@code ERROR}.
	 *
	 * @since 4.13.2.21
	 */
	public final boolean isAsciiSelfComplete() {
		return asciiSelfSnapshot.sealed;
	}

	/**
	 * Returns {@code true} iff {@code c} is {@code EOF} or an ASCII code point
	 * on which this statically sealed accept state is proven to reach
	 * {@code ERROR}, so a longest-match scan may stop here without consulting
	 * the DFA. Decided solely from masks frozen in the current
	 * {@link AsciiSelfLoopSnapshot}, so it never depends on which self edges
	 * other threads have materialized.
	 *
	 * @param c the code point (or {@code EOF}) that ended a self-loop scan
	 * @since 4.13.2.21
	 */
	public final boolean isSealedAsciiExit(int c) {
		return asciiSelfSnapshot.isSealedExit(c);
	}

	/**
	 * Records statically precomputed ASCII self-loop masks and the sealed-state
	 * flag prior to safe publication in {@link DFA#addState(DFAState)}.
	 *
	 * <p>Must be called exclusively before publishing {@code this} to other
	 * threads. The proof does not materialize any DFA edge: self edges are
	 * still added on first use, so {@link #getAsciiSelfLoopLo()},
	 * {@link #getAsciiSelfLoopHi()} and every DFA dump stay identical to the
	 * reference runtime.</p>
	 *
	 * @since 4.13.2.21
	 */
	public final void initStaticAsciiSelfLoop(long lo, long hi, boolean sealed) {
		long cleanLo = lo & ~((1L << '\n') | (1L << '\r'));
		synchronized (this) {
			AsciiSelfLoopSnapshot cur = asciiSelfSnapshot;
			boolean nextSealed = (cleanLo | hi) != 0L && sealed && isAcceptState()
				&& ((cur.lo & ~cleanLo) | (cur.hi & ~hi)) == 0L;
			if (cur.staticLo == cleanLo && cur.staticHi == hi && cur.sealed == nextSealed) {
				return;
			}
			asciiSelfSnapshot = (cur.lo == 0L && cur.hi == 0L && !nextSealed && cleanLo == 0L && hi == 0L)
				? AsciiSelfLoopSnapshot.EMPTY
				: new AsciiSelfLoopSnapshot(cur.lo, cur.hi, nextSealed, cleanLo, hi);
		}
	}

	private DFAState getLexerTargetNonAscii(int symbol) {
		DFAState[] direct = directValues;
		if (direct != null) {
			if (symbol >= 0 && symbol < direct.length) {
				return direct[symbol];
			}
			return null;
		}
		return lookupEdge(edges, symbol);
	}

	private boolean isAsciiSelfSnapshotConsistent(int symbol, DFAState target) {
		AsciiSelfLoopSnapshot snap = asciiSelfSnapshot;
		if (symbol != '\n' && symbol != '\r') {
			boolean hasBit = (((symbol < 64 ? snap.lo : snap.hi) >>> symbol) & 1L) != 0L;
			if (hasBit != (target == this)) {
				return false;
			}
		}
		if (snap.sealed && target != ATNSimulator.ERROR
			&& (target != this || (((symbol < 64 ? snap.staticLo : snap.staticHi) >>> symbol) & 1L) == 0L)) {
			return false;
		}
		return true;
	}

	public final void setTarget(int symbol, DFAState target) {
		if (target != null) {
			AbstractEdgeMap<DFAState> cur = edges;
			if (cur.get(symbol) == target) {
				if (cur.minIndex == 0 && cur.maxIndex > 0xFFFF) {
					if ((symbol & ~0x7F) != 0) {
						if (cur.getClass() == HashEdgeMap.class && ((HashEdgeMap<?>) cur).isDirectIndex()) {
							DFAState[] curDirect = directValues;
							if (curDirect != null && symbol >= 0 && symbol < curDirect.length && curDirect[symbol] == target) {
								return;
							}
						}
						else {
							return;
						}
					}
					else {
						if (asciiEdges[symbol] == target && isAsciiSelfSnapshotConsistent(symbol, target)) {
							return;
						}
					}
				}
				else if ((cur instanceof ArrayEdgeMap && cur.minIndex >= -1 && cur.minIndex <= 0)
					|| (cur.getClass() == HashEdgeMap.class && cur.minIndex == 0
						&& ((HashEdgeMap<?>) cur).isDirectIndex())) {
					DFAState[] curFast = fastEdges;
					int idx = symbol + 1;
					if (idx >= 0 && idx < curFast.length && curFast[idx] == target) {
						return;
					}
				}
				else {
					return;
				}
			}
		}
		// Serialize structural edge map replacements and auxiliary caches on
		// this state so concurrent builders cannot drop an edge when an edge
		// map promotes or resizes (Empty -> Singleton -> Hash -> Array).
		synchronized (this) {
			if (acceptKind == ACCEPT_TERMINAL && target != null && target != ATNSimulator.ERROR && !terminalDemoted) {
				terminalDemoted = true;
			}
			AbstractEdgeMap<DFAState> next = edges.put(symbol, target);
			AsciiSelfLoopSnapshot pendingSelfSnap = null;
			if (next.minIndex == 0 && next.maxIndex > 0xFFFF) {
				if ((symbol & ~0x7F) == 0) {
					// Track materialized self edges for the scan masks, and defend sealed
					// states if a caller manually installs a conflicting non-ERROR edge.
					AsciiSelfLoopSnapshot curSnap = asciiSelfSnapshot;
					long newLo = curSnap.lo;
					long newHi = curSnap.hi;
					if (symbol != '\n' && symbol != '\r') {
						long bit = 1L << symbol;
						if (target == this) {
							if (symbol < 64) {
								newLo |= bit;
							}
							else {
								newHi |= bit;
							}
						}
						else {
							if (symbol < 64) {
								newLo &= ~bit;
							}
							else {
								newHi &= ~bit;
							}
						}
					}
					boolean newSealed = curSnap.sealed;
					if (newSealed && target != ATNSimulator.ERROR
						&& (target != this || (((symbol < 64 ? curSnap.staticLo : curSnap.staticHi) >>> symbol) & 1L) == 0L)) {
						newSealed = false;
					}
					if (newLo != curSnap.lo || newHi != curSnap.hi || newSealed != curSnap.sealed) {
						pendingSelfSnap = (newLo == 0L && newHi == 0L && !newSealed
							&& curSnap.staticLo == 0L && curSnap.staticHi == 0L)
							? AsciiSelfLoopSnapshot.EMPTY
							: new AsciiSelfLoopSnapshot(newLo, newHi, newSealed, curSnap.staticLo, curSnap.staticHi);
					}
					DFAState[] prev = asciiEdges;
					if (prev[symbol] != target) {
						DFAState[] nextAscii = prev == EMPTY_ASCII_EDGES ? new DFAState[128] : prev.clone();
						nextAscii[symbol] = target;
						// Copy-on-write volatile publication guarantees happens-before
						// for target's fields on all architectures (including ARM64/POWER).
						asciiEdges = nextAscii;
					}
				}
			}
			else if (next instanceof ArrayEdgeMap && next.minIndex == -1) {
				DFAState[] backing = ((ArrayEdgeMap<DFAState>) next).dfaTable();
				if (fastEdges != backing) {
					fastEdges = backing;
				}
			}
			else if (next instanceof ArrayEdgeMap && next.minIndex == 0) {
				updateShiftedFastEdges((ArrayEdgeMap<DFAState>) next, symbol, target);
			}
			else if (next.getClass() == HashEdgeMap.class && next.minIndex == 0
				&& ((HashEdgeMap<?>) next).isDirectIndex()) {
				DFAState[] direct = ((HashEdgeMap<DFAState>) next).directDfaTable();
				DFAState[] shifted = new DFAState[direct.length + 1];
				System.arraycopy(direct, 0, shifted, 1, direct.length);
				fastEdges = shifted;
			}
			else if (fastEdges.length != 0) {
				fastEdges = EMPTY_FAST_EDGES;
			}
			DFAState[] nextDirect = directDfaTableOf(next);
			if (directValues != nextDirect) {
				directValues = nextDirect;
			}
			edges = next;
			if (pendingSelfSnap != null) {
				asciiSelfSnapshot = pendingSelfSnap;
			}
		}
	}

	private void updateShiftedFastEdges(ArrayEdgeMap<DFAState> map, int symbol, DFAState target) {
		DFAState[] prev = fastEdges;
		DFAState[] src = map.dfaTable();
		int targetLen = src.length + 1;
		if (prev.length != targetLen) {
			DFAState[] snapshot = new DFAState[targetLen];
			System.arraycopy(src, 0, snapshot, 1, src.length);
			fastEdges = snapshot;
			return;
		}
		int idx = symbol + 1;
		if (idx > 0 && idx < prev.length && prev[idx] != target) {
			DFAState[] nextFast = prev.clone();
			nextFast[idx] = target;
			fastEdges = nextFast;
		}
	}

	@SuppressWarnings("unchecked")
	private static DFAState[] directDfaTableOf(AbstractEdgeMap<DFAState> edgeMap) {
		if (edgeMap instanceof HashEdgeMap && edgeMap.minIndex == 0) {
			HashEdgeMap<DFAState> hm = (HashEdgeMap<DFAState>) edgeMap;
			if (hm.isDirectIndex()) {
				return hm.directDfaTable();
			}
		}
		return null;
	}

	/**
	 * Returns {@code true} if this state has no outgoing symbol edges.
	 *
	 * <p>PERF: Prefer this over {@link #getEdgeMap()}{@code .isEmpty()} on hot
	 * paths. {@link #getEdgeMap()} materializes a boxed {@link Map} (historically
	 * a {@link java.util.TreeMap} for {@link HashEdgeMap}) solely to answer a
	 * boolean question — profiled at ~17% of end-to-end Java parse CPU when
	 * {@link DFA#isEmpty()} used that pattern for every precedence-DFA
	 * prediction.</p>
	 *
	 * @return {@code true} if there are no symbol edges from this state
	 */
	public final boolean isEdgesEmpty() {
		return edges.isEmpty();
	}

	/**
	 * Returns {@code true} if this state has no context edges.
	 *
	 * <p>Same allocation-avoidance rationale as {@link #isEdgesEmpty()}.</p>
	 *
	 * @return {@code true} if there are no context edges from this state
	 */
	public final boolean isContextEdgesEmpty() {
		return contextEdges.isEmpty();
	}

	public Map<Integer, DFAState> getEdgeMap() {
		return edges.toMap();
	}

	public DFAState getContextTarget(int invokingState) {
		if (invokingState == PredictionContext.EMPTY_FULL_STATE_KEY) {
			invokingState = -1;
		}

		return lookupEdge(contextEdges, invokingState);
	}

	public void setContextTarget(int invokingState, DFAState target) {
		if (!isContextSensitive()) {
			throw new IllegalStateException("The state is not context sensitive.");
		}

		if (invokingState == PredictionContext.EMPTY_FULL_STATE_KEY) {
			invokingState = -1;
		}

		if (target != null && contextEdges.get(invokingState) == target) {
			return;
		}

		synchronized (this) {
			contextEdges = contextEdges.put(invokingState, target);
		}
	}

	public Map<Integer, DFAState> getContextEdgeMap() {
		Map<Integer, DFAState> map = contextEdges.toMap();
		if (map.containsKey(-1)) {
			if (map.size() == 1) {
				return Collections.singletonMap(PredictionContext.EMPTY_FULL_STATE_KEY, map.get(-1));
			}
			else {
				try {
					map.put(PredictionContext.EMPTY_FULL_STATE_KEY, map.remove(-1));
				} catch (UnsupportedOperationException ex) {
					// handles read only, non-singleton maps
					map = new LinkedHashMap<>(map);
					map.put(PredictionContext.EMPTY_FULL_STATE_KEY, map.remove(-1));
				}
			}
		}

		return map;
	}

	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize(7);
		hash = MurmurHash.update(hash, configs.hashCode());
		hash = MurmurHash.finish(hash, 1);
		return hash;
	}

	/**
	 * Two {@link DFAState} instances are equal if their ATN configuration sets
	 * are the same. This method is used to see if a state already exists.
	 *
	 * <p>Because the number of alternatives and number of ATN configurations are
	 * finite, there is a finite number of DFA states that can be processed.
	 * This is necessary to show that the algorithm terminates.</p>
	 *
	 * <p>Cannot test the DFA state numbers here because in
	 * {@link ParserATNSimulator#addDFAState} we need to know if any other state
	 * exists that has this exact set of ATN configurations. The
	 * {@link #stateNumber} is irrelevant.</p>
	 */
	@Override
	public boolean equals(Object o) {
		// compare set of ATN configurations in this set with other
		if ( this==o ) return true;

		if (!(o instanceof DFAState)) {
			return false;
		}

		DFAState other = (DFAState)o;
		boolean sameSet = this.configs.equals(other.configs);
//		System.out.println("DFAState.equals: "+configs+(sameSet?"==":"!=")+other.configs);
		return sameSet;
	}

	@Override
	public String toString() {
        StringBuilder buf = new StringBuilder();
        buf.append(stateNumber).append(":").append(configs);
        if ( isAcceptState() ) {
            buf.append("=>");
            if ( predicates!=null ) {
                buf.append(Arrays.toString(predicates));
            }
            else {
                buf.append(getPrediction());
            }
        }
		return buf.toString();
	}
}
