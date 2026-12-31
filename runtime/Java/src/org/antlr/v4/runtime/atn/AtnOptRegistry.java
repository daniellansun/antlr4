/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Lazily created per-{@link ATN} registry of cold, optional, ATN-derived
 * optimization caches, reached through the single
 * {@link ATN#getOptRegistry()} reference so new caches never add fields to
 * {@link ATN}, {@link DFA}, or {@link org.antlr.v4.runtime.dfa.DFAState}.
 *
 * <p><strong>Lifecycle.</strong> {@link #getOrCreate(ATN)}
 * constructs and installs the registry under {@code ATN.shadowFullDfaLock};
 * {@link ATN#invalidateClosureTables()} detaches it under the same lock via
 * {@link #drop(ATN)}. Registry identity is therefore the
 * staleness token: a slot build that started before a structural mutation
 * publishes only while {@link #isCurrent()} still holds, so an invalidated
 * registry can never repopulate the live {@link ATN}.</p>
 *
 * <p><strong>Slots.</strong> Every slot is a {@code volatile} field written
 * once per registry lifetime under this registry's monitor (winner takes all)
 * and read lock-free. Slots hold only ATN-static data that survives
 * {@link ATN#clearDFA()}:</p>
 * <ul>
 *   <li>{@link #fixedLiterals}: ATN-proved fixed lexer literal texts indexed
 *       by token type ({@code F22-TEXT}).</li>
 *   <li>{@link #modeKeywordTables}: per-mode keyword tables, or
 *       {@link #NO_KEYWORD_TABLE} for ineligible modes ({@code F02-KW}).
 *       Because mode DFAs built while a keyword table is active omit the
 *       factored keyword rules, {@link #resetKeywordModeDfas()} clears those
 *       mode DFAs when the registry is dropped.</li>
 * </ul>
 *
 * <p>Future slots follow the same protocol (one {@code volatile} field, a
 * lock-free getter, and an {@link #isCurrent()}-checked publisher); slots
 * derived from DFA contents must additionally be reset by
 * {@link ATN#clearDFA()}.</p>
 *
 * <p>Package-private internal runtime support; never exposed on any public or
 * protected signature.</p>
 */
final class AtnOptRegistry {
	/** Published keyword-table slot value for modes proven ineligible. */
	static final Object NO_KEYWORD_TABLE = new Object();

	/** Published minterm-table slot value for modes proven ineligible. */
	static final Object NO_MINTERMS = new Object();

	static final Object[] EMPTY_SLOTS = new Object[0];
	static final LexerMintermEdgeCache[] EMPTY_MINTERM_EDGES = new LexerMintermEdgeCache[0];

	@NotNull
	final ATN atn;

	/** {@link ATN#structuralEpoch()} observed when this registry was installed. */
	final int structuralEpoch;

	/**
	 * Fixed literal text per token type, or {@code null} until first built.
	 * Never mutated after publication.
	 */
	@Nullable
	volatile String[] fixedLiterals;

	/**
	 * Direct mode-0 keyword-table slot mirror ({@code F02-KW}): {@code null}
	 * (not computed), {@link #NO_KEYWORD_TABLE} (ineligible), or the published
	 * {@link LexerKeywordTable}. Eliminates the {@link #modeKeywordTables}
	 * array-reference load and bounds check on default-mode ({@code mode == 0})
	 * hot lookups while staying mirrored in {@code modeKeywordTables[0]}.
	 */
	@Nullable
	volatile Object mode0KeywordTable;

	/**
	 * Copy-on-write per-mode keyword table slots: {@code null} (not computed),
	 * {@link #NO_KEYWORD_TABLE} (ineligible), or the published table.
	 */
	@NotNull
	volatile Object[] modeKeywordTables = EMPTY_SLOTS;

	/**
	 * Copy-on-write per-mode Unicode SFA minterm slots ({@code F01a}):
	 * {@code null} (not computed), {@link #NO_MINTERMS} (ineligible), or the
	 * published {@link LexerModeMinterms}. Survives {@link ATN#clearDFA()}.
	 */
	@NotNull
	volatile Object[] modeMinterms = EMPTY_SLOTS;

	/**
	 * Copy-on-write per-mode non-ASCII minterm edge caches ({@code F01a}),
	 * bound to each mode DFA's {@code (dfa, dfaS0, clearEpoch)} and cleared on
	 * {@link #onClearDFA()} and registry invalidation.
	 */
	@NotNull
	volatile LexerMintermEdgeCache[] modeMintermEdges = EMPTY_MINTERM_EDGES;

	/**
	 * Direct copy-on-write per-decision published {@link FlatParserDfaTable}
	 * array ({@code F20}), holding {@code null} (warming),
	 * {@link FlatParserDfaTable#SKIP} (ineligible/disabled), or a compiled
	 * flat table. Enables single plain-array lock-free hot reads without
	 * {@code AtomicReferenceArray} barriers; cleared to {@code null} on
	 * {@link #onClearDFA()} and registry drop.
	 */
	@Nullable
	volatile FlatParserDfaTable[] flatTables;

	/**
	 * Copy-on-write per-decision {@code EF7} {@code k >= 2} multi-hop guard
	 * sidecars, each identity-bound to its owning {@link FlatParserDfaTable}.
	 * Cleared on {@link #clearFlatParserDfa(int)}, {@link #onClearDFA()}, and
	 * registry drop.
	 */
	@Nullable
	volatile MultiHopContextGuard.FlatGuardSet[] flatParserGuards;

	/**
	 * Copy-on-write per-mode {@code EF8} non-ASCII flat-lexer sidecars indexed
	 * by lexer mode, each identity-bound to its owning {@code FlatLexerTable}.
	 * Cleared on {@link #onClearDFA()}, {@link #resetKeywordModeDfas()}, and
	 * individual lexer {@link DFA#clear()}.
	 */
	@NotNull
	volatile Object[] nonAsciiTables = EMPTY_SLOTS;

	/**
	 * Lazily allocated per-decision quiescence/miss slots ({@code F20}).
	 * Remains {@code null} until the ATN passes global cold-build quiescence
	 * ({@link #flatAtnQuiescent}); cleared per decision by
	 * {@link #clearFlatParserDfa(int)} and globally by {@link #onClearDFA()}.
	 */
	@Nullable
	volatile FlatParserDfaTable.FlatParserState flatParserState;

	/**
	 * Latched {@code true} once {@link FlatParserDfaBuilder#GLOBAL_QUIESCENCE_HITS}
	 * consecutive warm multi-token hits occur with zero new parser DFA edges on
	 * this ATN, preventing premature cold-build {@code F20} allocation/churn.
	 * Reset to {@code false} on {@link #onClearDFA()} and registry drop.
	 */
	volatile boolean flatAtnQuiescent;

	/** Heuristic warm multi-token hit streak since the last cold parser DFA edge. */
	int flatGlobalWarmHits;

	/**
	 * Opt-in whole-decision generational selective DFA evictor ({@code F25-EVICT}),
	 * or {@code null} when unbounded (default).
	 */
	@Nullable
	volatile DfaEvictor dfaEvictor;

	/**
	 * Lazily allocated contention-activated SLL-only cold-edge single-flight
	 * deduplicator ({@code F27-SF}). Dropped on {@link ATN#invalidateClosureTables()}.
	 */
	@Nullable
	volatile ColdEdgeSingleFlight singleFlight;

	/**
	 * Lazy per-mode static predicate/position-action freedom cache for lexer
	 * single-flight eligibility ({@code 0} unknown, {@code 1} eligible, {@code -1} ineligible).
	 */
	@Nullable
	volatile byte[] lexerModePredFree;

	/**
	 * Cached tri-state static proof for line-free lexer scanning across all
	 * modes ({@code 0} unknown, {@code 1} eligible, {@code -1} ineligible).
	 */
	volatile byte lexerAllModesLineFree;

	/** Sentinel stored in {@link #aotLexerTables} when a mode has no AOT table. */
	static final Object NO_AOT_LEXER_TABLE = new Object();

	/** Fast 1-byte guard: {@code true} iff an opt-in {@code EF9} AOT lexer source is registered. */
	volatile boolean aotLexerRegistered;

	/** Fast 1-byte guard: {@code true} iff an opt-in {@code EF9} AOT parser source is registered. */
	volatile boolean aotParserRegistered;

	/** Registered lazy {@code EF9} AOT lexer blob source, or {@code null} when disabled. */
	@Nullable
	volatile Object aotLexerSource;

	/**
	 * Decoded per-mode immutable {@code FlatLexerTable} instances (or
	 * {@link #NO_AOT_LEXER_TABLE}) retained across {@link ATN#clearDFA()} and
	 * released strictly on {@link ATN#invalidateClosureTables()}.
	 */
	@Nullable
	volatile Object[] aotLexerTables;

	/** Immutable per-mode AOT {@code EF8} non-ASCII sidecars retained across {@link ATN#clearDFA()}. */
	@Nullable
	volatile Object[] aotNonAsciiSidecars;

	/** Registered lazy {@code EF9} AOT parser blob source, or {@code null} when disabled. */
	@Nullable
	volatile Object aotParserSource;

	/**
	 * Decoded per-decision non-precedence AOT {@link FlatParserDfaTable}s
	 * retained across {@link ATN#clearDFA()} and released strictly on
	 * {@link ATN#invalidateClosureTables()}.
	 */
	@Nullable
	volatile FlatParserDfaTable[] aotParserTables;

	/**
	 * Decoded per-decision precedence cutoff-class AOT entries retained across
	 * {@link ATN#clearDFA()} and released strictly on
	 * {@link ATN#invalidateClosureTables()}.
	 */
	@Nullable
	volatile StaticParserDfaDecoder.PrecedenceAotEntry[] aotPrecedenceTables;

	/** Set under {@code synchronized (this)} once {@link #resetKeywordModeDfas()} has detached this registry. */
	boolean dropped;

	AtnOptRegistry(@NotNull ATN atn, int structuralEpoch) {
		this.atn = atn;
		this.structuralEpoch = structuralEpoch;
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
	static AtnOptRegistry getOrCreate(@NotNull ATN atn) {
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
	static void drop(@NotNull ATN atn) {
		AtnOptRegistry dropped;
		synchronized (atn.shadowFullDfaLock) {
			dropped = atn.optRegistry;
			atn.optRegistry = null;
		}
		if (dropped != null) {
			dropped.resetKeywordModeDfas();
		}
	}

	/**
	 * Returns whether this registry is still installed on {@link #atn} for the
	 * structural epoch it was created in.
	 *
	 * @return {@code true} if slot publication remains visible through the ATN
	 */
	boolean isCurrent() {
		return atn.optRegistry == this && atn.structuralEpoch() == structuralEpoch;
	}

	/**
	 * Returns the ATN-proved fixed literal text for {@code tokenType}, building
	 * the literal table once on first use ({@code <= 35 B MaxInlineSize}).
	 *
	 * @param tokenType the token type to look up
	 * @return the fixed literal text, or {@code null} if {@code tokenType} is
	 *         out of range or not a fixed literal
	 */
	@Nullable
	String getFixedLiteral(int tokenType) {
		String[] lits = fixedLiterals;
		if (lits == null) {
			lits = buildFixedLiterals();
		}
		return tokenType > 0 && tokenType < lits.length ? lits[tokenType] : null;
	}

	@NotNull
	private synchronized String[] buildFixedLiterals() {
		String[] cur = fixedLiterals;
		if (cur != null) {
			return cur;
		}
		String[] built = FixedLiteralAnalyzer.build(atn);
		if (isCurrent()) {
			fixedLiterals = built;
		}
		return built;
	}

	/**
	 * Returns the published keyword-table slot for {@code mode}.
	 *
	 * @param mode the lexer mode
	 * @return {@code null} if not yet computed (or {@code mode} is out of
	 *         range), {@link #NO_KEYWORD_TABLE} if the mode is ineligible, or
	 *         the published table
	 */
	@Nullable
	Object getKeywordTableSlot(int mode) {
		if (mode == 0) {
			return mode0KeywordTable;
		}
		Object[] tables = modeKeywordTables;
		return mode > 0 && mode < tables.length ? tables[mode] : null;
	}

	/**
	 * Publishes the keyword table for {@code mode} unless another thread won
	 * the race or this registry has been invalidated/dropped.
	 *
	 * @param mode the lexer mode ({@code >= 0})
	 * @param table the computed table, or {@code null} if the mode is ineligible
	 * @return the canonical slot value: {@link #NO_KEYWORD_TABLE} when this
	 *         registry is no longer {@linkplain #isCurrent() current} or has
	 *         already been dropped, the previously published value if one
	 *         exists, otherwise {@code table} (or {@link #NO_KEYWORD_TABLE} when
	 *         {@code table} is {@code null})
	 * @throws IllegalArgumentException if {@code mode < 0}
	 */
	@NotNull
	synchronized Object publishKeywordTable(int mode, @Nullable Object table) {
		if (mode < 0) {
			throw new IllegalArgumentException("mode must be non-negative");
		}
		if (dropped || !isCurrent()) {
			return NO_KEYWORD_TABLE;
		}
		if (mode == 0) {
			Object cur0 = mode0KeywordTable;
			if (cur0 != null) {
				return cur0;
			}
		}
		Object[] cur = modeKeywordTables;
		if (mode < cur.length && cur[mode] != null) {
			return cur[mode];
		}
		Object value = table != null ? table : NO_KEYWORD_TABLE;
		Object[] next = Arrays.copyOf(cur, Math.max(cur.length, Math.max(mode + 1, atn.modeToDFA.length)));
		next[mode] = value;
		modeKeywordTables = next;
		if (mode == 0) {
			mode0KeywordTable = value;
		}
		return value;
	}

	/**
	 * Returns the published Unicode minterm-table slot for {@code mode}.
	 *
	 * @param mode the lexer mode
	 * @return {@code null} if not yet computed, {@link #NO_MINTERMS} if
	 *         ineligible, or the published {@link LexerModeMinterms}
	 */
	@Nullable
	Object getModeMintermsSlot(int mode) {
		Object[] tables = modeMinterms;
		return mode >= 0 && mode < tables.length ? tables[mode] : null;
	}

	/**
	 * Publishes the static Unicode minterm partition for {@code mode} unless
	 * another thread won the race or this registry was invalidated.
	 *
	 * @param mode the lexer mode ({@code >= 0})
	 * @param table the built minterms, or {@code null} if ineligible
	 * @return canonical slot value ({@link #NO_MINTERMS} or {@link LexerModeMinterms})
	 * @throws IllegalArgumentException if {@code mode < 0}
	 */
	@NotNull
	synchronized Object publishModeMinterms(int mode, @Nullable LexerModeMinterms table) {
		if (mode < 0) {
			throw new IllegalArgumentException("mode must be non-negative");
		}
		if (dropped || !isCurrent()) {
			return NO_MINTERMS;
		}
		Object[] cur = modeMinterms;
		if (mode < cur.length && cur[mode] != null) {
			return cur[mode];
		}
		Object value = table != null ? table : NO_MINTERMS;
		Object[] next = Arrays.copyOf(cur, Math.max(cur.length, Math.max(mode + 1, atn.modeToDFA.length)));
		next[mode] = value;
		modeMinterms = next;
		return value;
	}

	/**
	 * Returns the active non-ASCII minterm edge cache for {@code mode} when
	 * bound to the exact {@code (dfa, anchor, clearEpoch)} tuple, or
	 * {@code null} on miss or staleness. Lock-free on reads.
	 */
	@Nullable
	LexerMintermEdgeCache getMintermEdgeCache(int mode, @NotNull DFA dfa, @Nullable DFAState anchor, int clearEpoch) {
		LexerMintermEdgeCache[] caches = modeMintermEdges;
		if (mode >= 0 && mode < caches.length) {
			LexerMintermEdgeCache c = caches[mode];
			if (c != null && c.dfa == dfa && c.dfaS0 == anchor && c.clearEpoch == clearEpoch) {
				return c;
			}
		}
		return null;
	}

	/**
	 * Publishes a per-mode non-ASCII minterm edge cache bound to
	 * {@code (dfa, anchor, clearEpoch)}, rechecking registry validity and DFA
	 * epoch under this registry's monitor.
	 */
	@Nullable
	synchronized LexerMintermEdgeCache publishMintermEdgeCache(int mode,
															   @NotNull DFA dfa,
															   @Nullable DFAState anchor,
															   int clearEpoch,
															   @NotNull LexerModeMinterms minterms)
	{
		if (mode < 0 || dropped || !isCurrent() || dfa.getClearEpoch() != clearEpoch || dfa.s0.get() != anchor) {
			return null;
		}
		LexerMintermEdgeCache[] cur = modeMintermEdges;
		if (mode < cur.length) {
			LexerMintermEdgeCache existing = cur[mode];
			if (existing != null && existing.dfa == dfa && existing.dfaS0 == anchor && existing.clearEpoch == clearEpoch) {
				return existing;
			}
		}
		LexerMintermEdgeCache created = new LexerMintermEdgeCache(minterms, dfa, anchor, clearEpoch);
		LexerMintermEdgeCache[] next = Arrays.copyOf(cur, Math.max(cur.length, Math.max(mode + 1, atn.modeToDFA.length)));
		next[mode] = created;
		modeMintermEdges = next;
		return created;
	}

	/**
	 * Copy-on-write removal of {@code modeMintermEdges[mode]} during lexer mode
	 * eviction ({@code NG1}), serialized with {@link #publishMintermEdgeCache}
	 * so concurrent readers never observe torn updates.
	 */
	synchronized void clearMintermEdgeCache(int mode) {
		LexerMintermEdgeCache[] cur = modeMintermEdges;
		if (mode < 0 || mode >= cur.length || cur[mode] == null) {
			return;
		}
		LexerMintermEdgeCache[] next = Arrays.copyOf(cur, cur.length);
		next[mode] = null;
		modeMintermEdges = next;
	}

	/**
	 * Returns the published {@link FlatParserDfaTable} for {@code decision},
	 * or {@code null} if not compiled or skipped (lock-free).
	 */
	@Nullable
	FlatParserDfaTable getFlatParserDfa(int decision) {
		FlatParserDfaTable[] tables = flatTables;
		FlatParserDfaTable t = (tables != null && decision >= 0 && decision < tables.length) ? tables[decision] : null;
		return t != FlatParserDfaTable.SKIP ? t : null;
	}

	/**
	 * Copy-on-write leaf publication into {@link #flatTables}, clearing any
	 * stale {@link #flatParserGuards} entry for {@code decision}. Must remain a
	 * leaf lock ({@code slot -> reg} hierarchy) and never acquire any
	 * {@link FlatParserDfaTable.DecisionSlot} monitor.
	 */
	synchronized void publishFlatTable(int decision, @Nullable FlatParserDfaTable table) {
		publishFlatTableWithGuards(decision, table, null);
	}

	/**
	 * Atomically publishes {@code table} into {@link #flatTables} together with
	 * its optional {@code EF7} {@link MultiHopContextGuard.FlatGuardSet}
	 * sidecar (publishing {@code guards} strictly before {@code table} under
	 * this monitor so readers observing {@code table} immediately observe its
	 * matching {@code guards} sidecar).
	 */
	synchronized void publishFlatTableWithGuards(int decision,
												 @Nullable FlatParserDfaTable table,
												 @Nullable MultiHopContextGuard.FlatGuardSet guards)
	{
		if (decision < 0 || dropped || !isCurrent()) {
			return;
		}
		MultiHopContextGuard.FlatGuardSet[] curG = flatParserGuards;
		if (guards != null) {
			int dfaLen = atn.decisionToDFA != null ? atn.decisionToDFA.length : 0;
			int n = Math.max(Math.max(decision + 1, dfaLen), atn.decisionToState.size());
			MultiHopContextGuard.FlatGuardSet[] nextG = curG == null
				? new MultiHopContextGuard.FlatGuardSet[n]
				: Arrays.copyOf(curG, Math.max(curG.length, n));
			nextG[decision] = guards;
			flatParserGuards = nextG;
		}
		else if (curG != null && decision < curG.length && curG[decision] != null) {
			MultiHopContextGuard.FlatGuardSet[] nextG = Arrays.copyOf(curG, curG.length);
			nextG[decision] = null;
			flatParserGuards = nextG;
		}
		FlatParserDfaTable[] cur = flatTables;
		if (table == null && (cur == null || decision >= cur.length || cur[decision] == null)) {
			return;
		}
		int dfaLen = atn.decisionToDFA != null ? atn.decisionToDFA.length : 0;
		int n = Math.max(Math.max(decision + 1, dfaLen), atn.decisionToState.size());
		FlatParserDfaTable[] next = cur == null ? new FlatParserDfaTable[n] : Arrays.copyOf(cur, Math.max(cur.length, n));
		next[decision] = table;
		flatTables = next;
	}

	/** Returns the published {@code EF7} guard sidecar for {@code decision}, or {@code null}. */
	@Nullable
	MultiHopContextGuard.FlatGuardSet getFlatParserGuardSet(int decision) {
		MultiHopContextGuard.FlatGuardSet[] gs = flatParserGuards;
		return (gs != null && decision >= 0 && decision < gs.length) ? gs[decision] : null;
	}

	/** Atomically clears {@link #flatTables} (and any matching guard set) for {@code decision} iff it equals {@code expected}. */
	synchronized void compareAndClearFlatTable(int decision, @NotNull FlatParserDfaTable expected) {
		FlatParserDfaTable[] cur = flatTables;
		if (cur != null && decision >= 0 && decision < cur.length && cur[decision] == expected) {
			FlatParserDfaTable[] next = Arrays.copyOf(cur, cur.length);
			next[decision] = null;
			flatTables = next;
			MultiHopContextGuard.FlatGuardSet[] curG = flatParserGuards;
			if (curG != null && decision < curG.length && curG[decision] != null
					&& curG[decision].ownerToken == expected) {
				MultiHopContextGuard.FlatGuardSet[] nextG = Arrays.copyOf(curG, curG.length);
				nextG[decision] = null;
				flatParserGuards = nextG;
			}
		}
	}

	/** Lock-free read of the opaque {@code EF8} non-ASCII flat-lexer sidecar for {@code mode}. */
	@Nullable
	Object getNonAsciiSidecar(int mode) {
		Object[] arr = nonAsciiTables;
		return (mode >= 0 && mode < arr.length) ? arr[mode] : null;
	}

	/** Copy-on-write publication of an {@code EF8} non-ASCII flat-lexer sidecar for {@code mode}. */
	synchronized boolean publishNonAsciiSidecar(int mode, @Nullable Object sidecar) {
		if (mode < 0 || dropped || !isCurrent()) {
			return false;
		}
		Object[] cur = nonAsciiTables;
		if (sidecar == null && (mode >= cur.length || cur[mode] == null)) {
			return true;
		}
		int n = Math.max(cur.length, Math.max(mode + 1, atn.modeToDFA != null ? atn.modeToDFA.length : 0));
		Object[] next = Arrays.copyOf(cur, n);
		next[mode] = sidecar;
		nonAsciiTables = next;
		return true;
	}

	/** Atomically clears {@code nonAsciiTables[mode]} iff it currently equals {@code expected}. */
	synchronized void compareAndClearNonAsciiSidecar(int mode, @NotNull Object expected) {
		Object[] cur = nonAsciiTables;
		if (mode >= 0 && mode < cur.length && cur[mode] == expected) {
			Object[] next = Arrays.copyOf(cur, cur.length);
			next[mode] = null;
			nonAsciiTables = next;
		}
	}

	/** Clears {@code nonAsciiTables[mode]} on direct lexer {@link DFA#clear()}, preserving any AOT {@code EF8} sidecar. */
	void clearNonAsciiSidecar(int mode) {
		Object[] cur = nonAsciiTables;
		Object[] aot = aotNonAsciiSidecars;
		Object seed = (aot != null && mode >= 0 && mode < aot.length) ? aot[mode] : null;
		if (mode < 0 || (mode >= cur.length && seed == null) || (mode < cur.length && cur[mode] == seed)) {
			return;
		}
		synchronized (this) {
			cur = nonAsciiTables;
			aot = aotNonAsciiSidecars;
			seed = (aot != null && mode < aot.length) ? aot[mode] : null;
			if (seed == null && (mode >= cur.length || cur[mode] == null)) {
				return;
			}
			Object[] next = Arrays.copyOf(cur, Math.max(cur.length, mode + 1));
			next[mode] = seed;
			nonAsciiTables = next;
		}
	}

	/**
	 * Returns or lazily allocates {@link #flatParserState} sized to
	 * {@code atn.decisionToDFA.length}.
	 */
	@NotNull
	FlatParserDfaTable.FlatParserState getOrCreateFlatParserState() {
		FlatParserDfaTable.FlatParserState st = flatParserState;
		return st != null ? st : initFlatParserState();
	}

	@NotNull
	private synchronized FlatParserDfaTable.FlatParserState initFlatParserState() {
		FlatParserDfaTable.FlatParserState cur = flatParserState;
		if (cur != null) {
			return cur;
		}
		int dfaLen = atn.decisionToDFA != null ? atn.decisionToDFA.length : 0;
		int n = Math.max(dfaLen, atn.decisionToState.size());
		FlatParserDfaTable.FlatParserState created = new FlatParserDfaTable.FlatParserState(n);
		if (!dropped && isCurrent()) {
			flatParserState = created;
		}
		return created;
	}

	/**
	 * Atomically clears the compiled {@link FlatParserDfaTable} and resets
	 * quiescence/miss counters for {@code decision} while preserving the
	 * strict {@code slot -> reg} lock order.
	 */
	void clearFlatParserDfa(int decision) {
		FlatParserDfaTable.FlatParserState st = flatParserState;
		if (st != null) {
			st.clearDecision(this, decision);
		}
		else if (flatTables != null || flatParserGuards != null || aotParserTables != null) {
			clearAndReseedFlatTable(decision);
		}
	}

	/** Leaf-locked clear + AOT re-seed for {@code decision} preserving {@code slot -> reg} order ({@code NG4}). */
	synchronized void clearAndReseedFlatTable(int decision) {
		FlatParserDfaTable[] aot = aotParserTables;
		FlatParserDfaTable seed = (aot != null && decision >= 0 && decision < aot.length) ? aot[decision] : null;
		publishFlatTableWithGuards(decision, seed, null);
	}

	/** Installs or clears the opt-in {@link DfaEvictor} ({@code F25-EVICT} / {@code NG1}). */
	synchronized boolean setDfaEvictor(@Nullable DfaEvictor evictor) {
		if (dropped || !isCurrent()) {
			return false;
		}
		boolean wasActive = dfaEvictor != null;
		dfaEvictor = evictor;
		DfaEvictor.updateActiveEvictorCount(wasActive, evictor != null);
		return true;
	}

	/** Cold-only {@code DFA.addState} hook forwarding to {@link #dfaEvictor} when configured ({@code <= 35 B}). */
	void onDfaStateAdded(int decision) {
		DfaEvictor ev = dfaEvictor;
		if (ev != null) {
			ev.recordStateAdded(atn, decision, null);
		}
	}

	/** Cold-only {@code DFA.addState} hook resolving lexer {@link TokensStartState#modeIndex} ({@code NG1}). */
	void onDfaStateAdded(@NotNull DFA dfa) {
		DfaEvictor ev = dfaEvictor;
		if (ev == null) {
			return;
		}
		int id;
		if (dfa.atnStartState instanceof TokensStartState) {
			int mode = ((TokensStartState) dfa.atnStartState).modeIndex;
			if (mode < 0) {
				mode = resolveModeFallback(dfa);
			}
			if (mode < 0) {
				return;
			}
			id = -(mode + 1);
		}
		else {
			id = dfa.decision;
		}
		ev.recordStateAdded(atn, id, null);
	}

	private int resolveModeFallback(@NotNull DFA dfa) {
		DFA[] modes = atn.modeToDFA;
		if (modes != null) {
			for (int i = 0; i < modes.length; i++) {
				if (modes[i] == dfa) {
					return i;
				}
			}
		}
		return -1;
	}

	/** Check-before-write lexer mode warm touch ({@code <= 35 B}). */
	void touchLexerMode(int mode) {
		DfaEvictor ev = dfaEvictor;
		if (ev != null) {
			ev.recordModeWarmTouch(mode);
		}
	}

	/** Returns or lazily allocates {@link #singleFlight} ({@code <= 35 B} warm fast path). */
	@NotNull
	ColdEdgeSingleFlight getOrCreateSingleFlight() {
		ColdEdgeSingleFlight sf = singleFlight;
		return sf != null ? sf : initSingleFlight();
	}

	@NotNull
	private synchronized ColdEdgeSingleFlight initSingleFlight() {
		ColdEdgeSingleFlight cur = singleFlight;
		if (cur != null) {
			return cur;
		}
		ColdEdgeSingleFlight created = new ColdEdgeSingleFlight();
		if (!dropped && isCurrent()) {
			singleFlight = created;
		}
		return created;
	}

	/**
	 * Returns whether lexer {@code mode} is statically free of predicates and
	 * position-dependent lexer actions, caching the proof once per mode.
	 */
	boolean isLexerModePredFree(int mode) {
		if (mode < 0) {
			return false;
		}
		byte[] cache = lexerModePredFree;
		if (cache != null && mode < cache.length) {
			byte v = cache[mode];
			if (v != 0) {
				return v > 0;
			}
		}
		return computeAndCacheLexerModePredFree(mode);
	}

	private synchronized boolean computeAndCacheLexerModePredFree(int mode) {
		byte[] cur = lexerModePredFree;
		if (cur != null && mode < cur.length && cur[mode] != 0) {
			return cur[mode] > 0;
		}
		boolean free = ColdDfaSupport.computeLexerModePredFree(atn, mode);
		if (!dropped && isCurrent()) {
			int len = Math.max(mode + 1, atn.modeToStartState.size());
			byte[] next = cur == null ? new byte[len] : Arrays.copyOf(cur, Math.max(len, cur.length));
			next[mode] = (byte) (free ? 1 : -1);
			lexerModePredFree = next;
		}
		return free;
	}

	/**
	 * Lock-free query for whether every mode of this lexer ATN is statically
	 * free of semantic predicates and custom/position-dependent lexer actions
	 * with {@code maxTokenType <= 1022} ({@code EF3}).
	 */
	boolean isLexerAllModesLineFree() {
		byte cached = lexerAllModesLineFree;
		if (cached != 0) {
			return cached > 0;
		}
		return computeAndCacheLexerAllModesLineFree();
	}

	private synchronized boolean computeAndCacheLexerAllModesLineFree() {
		byte cur = lexerAllModesLineFree;
		if (cur != 0) {
			return cur > 0;
		}
		boolean free = ColdDfaSupport.computeLexerAllModesLineFree(atn);
		if (!dropped && isCurrent()) {
			lexerAllModesLineFree = (byte) (free ? 1 : -1);
		}
		return free;
	}

	/**
	 * Clears DFA-derived side caches (such as {@link #modeMintermEdges},
	 * {@link #nonAsciiTables}, {@link #flatParserGuards}, and
	 * {@link #flatParserState}) when {@link ATN#clearDFA()} runs while
	 * preserving ATN-static caches ({@link #fixedLiterals},
	 * {@link #modeKeywordTables}, and {@link #modeMinterms}).
	 */
	void onClearDFA() {
		FlatParserDfaTable.FlatParserState fp;
		DfaEvictor ev;
		synchronized (this) {
			if (modeMintermEdges.length != 0) {
				modeMintermEdges = EMPTY_MINTERM_EDGES;
			}
			if (aotNonAsciiSidecars != null) {
				nonAsciiTables = AtnAotRegistrySupport.seedNonAsciiSidecarsFromAot(aotNonAsciiSidecars);
			}
			else if (nonAsciiTables.length != 0) {
				nonAsciiTables = EMPTY_SLOTS;
			}
			flatAtnQuiescent = false;
			flatGlobalWarmHits = 0;
			flatTables = aotParserTables != null
				? AtnAotRegistrySupport.seedFlatTablesFromAot(aotParserTables, null)
				: null;
			flatParserGuards = null;
			fp = flatParserState;
			ev = dfaEvictor;
		}
		if (fp != null) {
			fp.clearAll();
		}
		if (ev != null) {
			ev.onClearAll();
		}
	}

	void registerAotLexerSource(@NotNull Object source) {
		synchronized (this) {
			if (dropped || !isCurrent()) {
				return;
			}
			this.aotLexerSource = source;
			this.aotLexerTables = null;
			this.aotNonAsciiSidecars = null;
			this.aotLexerRegistered = true;
		}
	}

	@Nullable
	Object getAotLexerTable(int mode) {
		Object[] arr = this.aotLexerTables;
		return (arr != null && mode >= 0 && mode < arr.length) ? arr[mode] : null;
	}

	@Nullable
	Object publishAotLexerTable(int mode, @Nullable Object table) {
		return AtnAotRegistrySupport.publishAotLexerTableAndSidecar(this, mode, table, null);
	}

	/** Fast-gate remaining {@code false} when no grammar registered an opt-in AOT parser. */
	static volatile boolean anyAotParserRegistered;

	void registerAotParserSource(@NotNull Object source) {
		synchronized (this) {
			if (dropped || !isCurrent()) {
				return;
			}
			this.aotParserSource = source;
			this.aotParserTables = null;
			this.aotPrecedenceTables = null;
			this.aotParserRegistered = true;
			anyAotParserRegistered = true;
		}
	}

	@Nullable
	FlatParserDfaTable getOrDecodeAotParserTable(int decision) {
		if (decision < 0) {
			return null;
		}
		FlatParserDfaTable[] arr = this.aotParserTables;
		if (arr == null) {
			if (!this.aotParserRegistered) {
				return null;
			}
			ensureAotParserDecoded();
			arr = this.aotParserTables;
		}
		return (arr != null && decision < arr.length) ? arr[decision] : null;
	}

	@Nullable
	StaticParserDfaDecoder.PrecedenceAotEntry getOrDecodeAotPrecedenceEntry(int decision) {
		if (decision < 0) {
			return null;
		}
		StaticParserDfaDecoder.PrecedenceAotEntry[] arr = this.aotPrecedenceTables;
		if (arr == null) {
			if (!this.aotParserRegistered) {
				return null;
			}
			ensureAotParserDecoded();
			arr = this.aotPrecedenceTables;
		}
		return (arr != null && decision < arr.length) ? arr[decision] : null;
	}

	static void configureMaxDfaStates(@NotNull ATN atn, int maxStates, @NotNull DfaEvictionPolicy policy) {
		DfaEvictor.configureMaxDfaStates(atn, maxStates, policy);
	}
	static void configureMaxDfaBytes(@NotNull ATN atn, long maxBytes, @NotNull DfaEvictionPolicy policy) {
		DfaEvictor.configureMaxDfaBytes(atn, maxBytes, policy);
	}
	private void ensureAotParserDecoded() {
		AtnAotRegistrySupport.ensureAotParserDecoded(this);
	}

	/**
	 * Marks this registry dropped and clears every mode DFA whose keyword table
	 * or AOT lexer table was published, because such DFAs were built against
	 * this registry's ATN snapshot. Synchronized with
	 * {@link #publishKeywordTable} (and always invoked outside
	 * {@code ATN.shadowFullDfaLock}) so a concurrent publication either lands
	 * before the clear and is wiped, or observes {@code dropped == true} and
	 * returns {@link #NO_KEYWORD_TABLE}.
	 */
	void resetKeywordModeDfas() {
		AtnAotRegistrySupport.resetKeywordModeDfas(this);
	}
}
