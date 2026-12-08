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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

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

	/** Shared zero-length sentinel for {@code fastEdges} so {@link #getTarget} omits null checks ({@code <= 35 B}). */
	private static final DFAState[] EMPTY_FAST_EDGES = new DFAState[0];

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
	 * {@link AtomicReferenceArray} indirection or {@code checkedByteOffset}
	 * calls).
	 *
	 * <p>For lexer maps ({@code minEdgeIndex == 0 && maxIndex > 0xFFFF}), holds
	 * the 128-slot ASCII table ({@code 0..127}). For parser {@link ArrayEdgeMap}
	 * states ({@code minEdgeIndex} in {@code [-1, 0]} and
	 * {@code maxIndex <= 0xFFFF}), holds the full {@code [minEdgeIndex..maxIndex]}
	 * transition array indexed by {@code symbol - minEdgeIndex}. Sparse states
	 * leave this at {@link #EMPTY_FAST_EDGES}.</p>
	 */
	@NotNull
	private volatile DFAState[] fastEdges = EMPTY_FAST_EDGES;

	/**
	 * Dedicated 128-slot ASCII lexer edge table ({@code 0..127}), non-null
	 * solely for lexer states with {@code minEdgeIndex == 0 && maxIndex > 0xFFFF}.
	 * Shares the underlying {@code DFAState[128]} array with {@link #fastEdges}
	 * (zero extra array allocation) and occupies the existing 4-byte alignment
	 * padding of {@code DFAState} (+0 bytes instance size on 64-bit CompressedOops
	 * JVMs), allowing {@link #getLexerTarget(int)} to stay at 26 bytes with a
	 * single field load and no {@code minEdgeIndex}/{@code arraylength} check.
	 */
	@Nullable
	private volatile DFAState[] asciiEdges;

	/**
	 * 128-bit bitmask of ASCII code points {@code c} ({@code 0..127}, excluding
	 * {@code '\n'} and {@code '\r'}) whose lexer DFA edge targets {@code this}
	 * (self-loop). Loaded into two registers by the fast lexer runner so tight
	 * identifier/whitespace/comment/string self-loops scan characters with zero
	 * DFA memory reads.
	 */
	private volatile long asciiSelfLo;
	private volatile long asciiSelfHi;

	/**
	 * Identity-indexed lexer edges for code points outside the ASCII table, or
	 * {@code null} when {@link #edges} is not a direct-indexed {@link HashEdgeMap}.
	 */
	@Nullable
	private volatile AtomicReferenceArray<DFAState> directValues;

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
	 * {@code true} iff this state was published as a static non-predicated lexer
	 * mode start state ({@link DFA#s0}). Volatile for safe lock-free publication
	 * after {@code addDFAState}.
	 */
	private volatile boolean staticLexerStart;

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
		this.edges = emptyEdges;
		this.minEdgeIndex = emptyEdges.minIndex;
		this.contextEdges = emptyContextEdges;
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
		return staticLexerStart;
	}

	/**
	 * Marks this state as a static non-predicated lexer mode start state prior
	 * to publishing it to {@link DFA#s0}.
	 *
	 * @since 4.13.2.20
	 */
	public final void markStaticLexerStart() {
		if (!staticLexerStart) {
			staticLexerStart = true;
		}
	}

	public final int getPrediction() {
		return acceptPrediction;
	}

	public final LexerActionExecutor getLexerActionExecutor() {
		return acceptExecutor;
	}

	/**
	 * Symbol edge lookup. Dense states (parser {@link ArrayEdgeMap} with
	 * {@code minEdgeIndex} in {@code [-1, 0]} and lexer ASCII states with
	 * {@code minEdgeIndex == 0}) hit {@code fastEdges} with one volatile load
	 * plus one plain array load, keeping bytecode under HotSpot's
	 * {@code MaxInlineSize} (35 bytes) with zero {@link AtomicReferenceArray}
	 * indirection.
	 */
	public final DFAState getTarget(int symbol) {
		DFAState[] fast = fastEdges;
		int idx = symbol - minEdgeIndex;
		if (idx >= 0 && idx < fast.length) {
			return fast[idx];
		}
		return lookupSymbolEdge(symbol);
	}

	private DFAState lookupSymbolEdge(int symbol) {
		return lookupEdge(edges, symbol);
	}

	@SuppressWarnings("unchecked")
	private static DFAState lookupEdge(AbstractEdgeMap<DFAState> map, int symbol) {
		Class<?> cls = map.getClass();
		if (cls == SingletonEdgeMap.class) {
			SingletonEdgeMap<DFAState> sm = (SingletonEdgeMap<DFAState>) map;
			return sm.getKey() == symbol ? sm.getValue() : null;
		}
		if (cls == HashEdgeMap.class) {
			return ((HashEdgeMap<DFAState>) map).get(symbol);
		}
		return lookupEdgeSlow(map, symbol);
	}

	private static DFAState lookupEdgeSlow(AbstractEdgeMap<DFAState> map, int symbol) {
		return map.get(symbol);
	}

	/**
	 * Lexer edge lookup. Lexer states ({@code minEdgeIndex == 0 && maxIndex > 0xFFFF})
	 * hit the dedicated 128-slot {@code asciiEdges} table with one volatile load
	 * and zero {@code minEdgeIndex}/{@code arraylength} checks (26 bytes, strictly
	 * under HotSpot's {@code MaxInlineSize} = 35 bytes). Shifted wide ranges and
	 * parser states leave {@code asciiEdges == null} and fall through to
	 * {@link #getLexerTargetNonAscii(int)}.
	 */
	public final DFAState getLexerTarget(int symbol) {
		DFAState[] ascii = asciiEdges;
		if (ascii != null && (symbol & ~0x7F) == 0) {
			return ascii[symbol];
		}
		return getLexerTargetNonAscii(symbol);
	}

	/**
	 * Returns the low 64-bit bitmask of ASCII code points {@code 0..63}
	 * (excluding {@code '\n'} and {@code '\r'}) whose outgoing lexer edge
	 * loops back to {@code this}.
	 *
	 * @since 4.13.2.20
	 */
	public final long getAsciiSelfLoopLo() {
		return asciiSelfLo;
	}

	/**
	 * Returns the high 64-bit bitmask of ASCII code points {@code 64..127} whose
	 * outgoing lexer edge loops back to {@code this}.
	 *
	 * @since 4.13.2.20
	 */
	public final long getAsciiSelfLoopHi() {
		return asciiSelfHi;
	}

	private DFAState getLexerTargetNonAscii(int symbol) {
		AtomicReferenceArray<DFAState> direct = directValues;
		if (direct != null) {
			if (symbol >= minEdgeIndex) {
				int idx = symbol - minEdgeIndex;
				if (idx >= 0 && idx < direct.length()) {
					return direct.get(idx);
				}
			}
			return null;
		}
		return lookupEdge(edges, symbol);
	}

	public final void setTarget(int symbol, DFAState target) {
		if (target != null) {
			AbstractEdgeMap<DFAState> cur = edges;
			if (cur.get(symbol) == target) {
				if (cur.minIndex == 0 && cur.maxIndex > 0xFFFF) {
					if ((symbol & ~0x7F) != 0) {
						return;
					}
					DFAState[] curAscii = asciiEdges;
					if (curAscii != null && curAscii[symbol] == target
						&& (target != this || symbol == '\n' || symbol == '\r'
							|| ((((symbol < 64 ? asciiSelfLo : asciiSelfHi) >>> symbol) & 1L) != 0L))) {
						return;
					}
				}
				else if (!(cur instanceof ArrayEdgeMap) || cur.minIndex < -1 || cur.minIndex > 0) {
					return;
				}
				else {
					DFAState[] curFast = fastEdges;
					int idx = symbol - cur.minIndex;
					if (idx >= 0 && idx < curFast.length && curFast[idx] == target) {
						return;
					}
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
			if (next.minIndex == 0 && next.maxIndex > 0xFFFF) {
				if ((symbol & ~0x7F) == 0) {
					boolean noLineBreak = symbol != '\n' && symbol != '\r';
					boolean self = (target == this) && noLineBreak;
					if (!self && noLineBreak) {
						updateAsciiSelfBit(symbol, false);
					}
					DFAState[] prev = asciiEdges;
					if (prev == null || prev[symbol] != target) {
						DFAState[] nextAscii = prev != null ? prev.clone() : new DFAState[128];
						nextAscii[symbol] = target;
						// Copy-on-write volatile publication guarantees happens-before
						// for target's fields on all architectures (including ARM64/POWER).
						fastEdges = nextAscii;
						asciiEdges = nextAscii;
					}
					if (self) {
						updateAsciiSelfBit(symbol, true);
					}
				}
			}
			else if (next instanceof ArrayEdgeMap && next.minIndex >= -1 && next.minIndex <= 0) {
				if (asciiEdges != null) {
					asciiEdges = null;
				}
				updateParserFastEdges((ArrayEdgeMap<DFAState>) next, symbol, target);
			}
			else {
				if (asciiEdges != null) {
					asciiEdges = null;
				}
				if (fastEdges.length != 0) {
					fastEdges = EMPTY_FAST_EDGES;
				}
			}
			AtomicReferenceArray<DFAState> nextDirect = directValuesOf(next);
			if (directValues != nextDirect) {
				directValues = nextDirect;
			}
			edges = next;
		}
	}

	private void updateParserFastEdges(ArrayEdgeMap<DFAState> map, int symbol, DFAState target) {
		DFAState[] prev = fastEdges;
		if (prev.length == 0) {
			AtomicReferenceArray<DFAState> src = map.arrayData();
			int len = src.length();
			DFAState[] snapshot = new DFAState[len];
			for (int i = 0; i < len; i++) {
				snapshot[i] = src.get(i);
			}
			fastEdges = snapshot;
			return;
		}
		int idx = symbol - map.minIndex;
		if (idx >= 0 && idx < prev.length && prev[idx] != target) {
			DFAState[] nextFast = prev.clone();
			nextFast[idx] = target;
			fastEdges = nextFast;
		}
	}

	private void updateAsciiSelfBit(int symbol, boolean set) {
		long bit = 1L << symbol;
		if (symbol < 64) {
			long cur = asciiSelfLo;
			long updated = set ? (cur | bit) : (cur & ~bit);
			if (updated != cur) {
				asciiSelfLo = updated;
			}
		}
		else {
			long cur = asciiSelfHi;
			long updated = set ? (cur | bit) : (cur & ~bit);
			if (updated != cur) {
				asciiSelfHi = updated;
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static AtomicReferenceArray<DFAState> directValuesOf(AbstractEdgeMap<DFAState> edgeMap) {
		if (edgeMap.getClass() == HashEdgeMap.class && edgeMap.minIndex == 0) {
			return ((HashEdgeMap<DFAState>) edgeMap).directArray();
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
